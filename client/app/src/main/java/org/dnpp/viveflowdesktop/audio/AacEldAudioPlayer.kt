package org.dnpp.viveflowdesktop.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.util.Log
import org.dnpp.viveflowdesktop.protocol.AacEsdsParser
import org.dnpp.viveflowdesktop.protocol.AudioFormatData
import org.dnpp.viveflowdesktop.protocol.AudioPacketsData
import java.nio.ByteBuffer
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Decodes Sill's AAC-ELD (kind=43) audio packets using Android's FDK-AAC MediaCodec
 * (`OMX.google.aac.decoder`) into a 48kHz stereo low-latency `AudioTrack`.
 *
 * Holds the active `AudioTrack` in an `AtomicReference` so off-head detection (`setPaused(true)`)
 * and user mute (`setMuted(true)`) silence hardware output instantaneously (0ms) without waiting
 * for a blocking `AudioTrack.write` or worker queue item.
 */
class AacEldAudioPlayer {
    companion object {
        private const val TAG = "ViveFlowDesktop"
        private const val MAX_QUEUED_PACKETS = 12
        private const val TARGET_QUEUED_PACKETS = 3
    }

    private sealed interface WorkItem {
        data class Configure(
            val format: AudioFormatData,
        ) : WorkItem

        data class Packet(
            val epoch: Int,
            val segmentStart: Boolean,
            val bytes: ByteArray,
        ) : WorkItem

        data object Reset : WorkItem
    }

    private val running = AtomicBoolean(false)
    private val muted = AtomicBoolean(false)
    private val paused = AtomicBoolean(false)
    private val activeTrackRef = AtomicReference<AudioTrack?>(null)
    private val trackOpLock = Any()
    private val queue = LinkedBlockingQueue<WorkItem>(64)
    private var workerThread: Thread? = null

    private val rxPackets = AtomicInteger(0)
    private val decPackets = AtomicInteger(0)
    private val droppedPackets = AtomicInteger(0)
    private val intervalDroppedPackets = AtomicInteger(0)
    private val lastStatsLogMs = AtomicLong(0L)

    fun start() {
        if (!running.compareAndSet(false, true)) return
        workerThread =
            Thread(::workerLoop, "SillAudioPlayer").apply {
                priority = Thread.NORM_PRIORITY + 1
                isDaemon = true
                start()
            }
    }

    fun stop() {
        running.set(false)
        queue.clear()
        silenceActiveTrackImmediately()
        workerThread?.interrupt()
        workerThread = null
    }

    fun setMuted(isMuted: Boolean) {
        muted.set(isMuted)
        synchronized(trackOpLock) {
            val track = activeTrackRef.get()
            if (track != null) {
                try {
                    track.setVolume(if (isMuted) 0.0f else 1.0f)
                } catch (_: IllegalStateException) {
                }
            }
        }
        Log.i(TAG, "Audio muted=$isMuted")
    }

    fun isMuted(): Boolean = muted.get()

    fun setPaused(isPaused: Boolean) {
        val prev = paused.getAndSet(isPaused)
        if (prev != isPaused) {
            Log.i(TAG, "Audio paused=$isPaused")
            if (isPaused) {
                silenceActiveTrackImmediately()
                queue.clear()
                queue.offer(WorkItem.Reset)
            }
        }
    }

    fun resetForReconnect() {
        silenceActiveTrackImmediately()
        queue.clear()
        queue.offer(WorkItem.Reset)
    }

    fun drainIntervalDrops(): Int = intervalDroppedPackets.getAndSet(0)

    fun onFormat(format: AudioFormatData) {
        if (paused.get()) return
        if (!running.get()) start()
        queue.clear()
        queue.offer(WorkItem.Configure(format))
    }

    fun onPackets(batch: AudioPacketsData) {
        if (!running.get() || paused.get()) return
        for (i in batch.packets.indices) {
            rxPackets.incrementAndGet()
            if (queue.size >= MAX_QUEUED_PACKETS) {
                while (queue.size > TARGET_QUEUED_PACKETS) {
                    val dropped = queue.poll()
                    if (dropped is WorkItem.Packet) {
                        droppedPackets.incrementAndGet()
                        intervalDroppedPackets.incrementAndGet()
                    } else if (dropped != null) {
                        queue.offer(dropped)
                        break
                    }
                }
            }
            val segStart = batch.segmentStart && i == 0
            queue.offer(WorkItem.Packet(batch.epoch, segStart, batch.packets[i]))
        }
    }

    private fun silenceActiveTrackImmediately() {
        synchronized(trackOpLock) {
            val track = activeTrackRef.get() ?: return
            try {
                track.pause()
                track.flush()
            } catch (_: IllegalStateException) {
            }
        }
    }

    private fun workerLoop() {
        var codec: MediaCodec? = null
        var audioTrack: AudioTrack? = null
        var currentEpoch = -1
        var currentSampleRate = 48000
        var currentChannels = 2
        var currentPrimingFrames = 240
        var skipFramesRemaining = 0
        var ptsUs = 0L
        var framesPerPacket = 480
        val bufferInfo = MediaCodec.BufferInfo()
        var pcmScratch = ByteArray(4096)

        fun releaseResources() {
            synchronized(trackOpLock) {
                activeTrackRef.set(null)
                try {
                    audioTrack?.pause()
                    audioTrack?.flush()
                    audioTrack?.release()
                } catch (_: Exception) {
                }
                audioTrack = null
            }
            try {
                codec?.stop()
            } catch (_: Exception) {
            }
            try {
                codec?.release()
            } catch (_: Exception) {
            }
            codec = null
            currentEpoch = -1
        }

        try {
            while (running.get()) {
                val item = queue.poll(200, TimeUnit.MILLISECONDS) ?: continue
                when (item) {
                    is WorkItem.Reset -> releaseResources()
                    is WorkItem.Configure -> {
                        if (paused.get()) continue
                        val fmt = item.format
                        if (fmt.codec != "aac-eld") {
                            Log.w(TAG, "Unsupported Sill audio codec: ${fmt.codec}")
                            continue
                        }
                        releaseResources()
                        currentSampleRate = if (fmt.sampleRate > 0) fmt.sampleRate else 48000
                        currentChannels = if (fmt.channels in 1..2) fmt.channels else 2
                        framesPerPacket = if (fmt.framesPerPacket > 0) fmt.framesPerPacket else 480
                        currentPrimingFrames = fmt.primingFrames.coerceAtLeast(0)
                        currentEpoch = fmt.epoch
                        skipFramesRemaining = currentPrimingFrames
                        ptsUs = 0L

                        val asc =
                            AacEsdsParser.extractAudioSpecificConfig(
                                fmt.cookie,
                                currentSampleRate,
                                currentChannels,
                                framesPerPacket,
                            )
                        Log.i(
                            TAG,
                            "AudioFormat epoch=${fmt.epoch} ${currentSampleRate}Hz " +
                                "${currentChannels}ch fpp=$framesPerPacket " +
                                "priming=$currentPrimingFrames csd0=${toHex(asc, 16)}",
                        )

                        codec = createAacEldDecoder(currentSampleRate, currentChannels, asc)
                        val newTrack = createLowLatencyTrack(currentSampleRate, currentChannels)
                        synchronized(trackOpLock) {
                            if (!paused.get()) {
                                newTrack.setVolume(if (muted.get()) 0.0f else 1.0f)
                                newTrack.play()
                                audioTrack = newTrack
                                activeTrackRef.set(newTrack)
                            } else {
                                newTrack.release()
                            }
                        }
                    }
                    is WorkItem.Packet -> {
                        if (paused.get()) continue
                        val c = codec ?: continue
                        val track = audioTrack ?: continue
                        if (item.epoch != currentEpoch) continue

                        if (item.segmentStart) {
                            try {
                                c.flush()
                            } catch (_: Exception) {
                            }
                            skipFramesRemaining = currentPrimingFrames
                        }

                        val inIdx =
                            try {
                                c.dequeueInputBuffer(10_000L)
                            } catch (e: Exception) {
                                Log.w(TAG, "Audio dequeueInputBuffer failed: ${e.message}")
                                -1
                            }
                        if (inIdx >= 0) {
                            val inBuf = c.getInputBuffer(inIdx)
                            if (inBuf != null) {
                                inBuf.clear()
                                inBuf.put(item.bytes)
                                c.queueInputBuffer(inIdx, 0, item.bytes.size, ptsUs, 0)
                                ptsUs += (framesPerPacket * 1_000_000L) / currentSampleRate
                            }
                        }

                        while (!paused.get()) {
                            val outIdx =
                                try {
                                    c.dequeueOutputBuffer(bufferInfo, 2_000L)
                                } catch (e: Exception) {
                                    Log.w(TAG, "Audio dequeueOutputBuffer failed: ${e.message}")
                                    break
                                }
                            if (outIdx == MediaCodec.INFO_TRY_AGAIN_LATER) {
                                break
                            } else if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                                Log.i(TAG, "AudioDecoder output format: ${c.outputFormat}")
                            } else if (outIdx >= 0) {
                                val outBuf = c.getOutputBuffer(outIdx)
                                val size = bufferInfo.size
                                if (outBuf != null && size > 0) {
                                    decPackets.incrementAndGet()
                                    if (!muted.get() && !paused.get()) {
                                        val bytesPerFrame = currentChannels * 2
                                        var offset = bufferInfo.offset
                                        var remaining = size
                                        if (skipFramesRemaining > 0 && bytesPerFrame > 0) {
                                            val availFrames = remaining / bytesPerFrame
                                            val toSkip = minOf(skipFramesRemaining, availFrames)
                                            offset += toSkip * bytesPerFrame
                                            remaining -= toSkip * bytesPerFrame
                                            skipFramesRemaining -= toSkip
                                        }
                                        if (remaining > 0) {
                                            if (pcmScratch.size < remaining) {
                                                pcmScratch = ByteArray(remaining)
                                            }
                                            outBuf.position(offset)
                                            outBuf.get(pcmScratch, 0, remaining)
                                            track.write(
                                                pcmScratch,
                                                0,
                                                remaining,
                                                AudioTrack.WRITE_BLOCKING,
                                            )
                                        }
                                    }
                                }
                                c.releaseOutputBuffer(outIdx, false)
                            }
                        }
                        maybeLogStats()
                    }
                }
            }
        } catch (_: InterruptedException) {
            // Normal shutdown
        } catch (e: Exception) {
            Log.e(TAG, "Audio worker crashed: ${e.javaClass.simpleName}: ${e.message}", e)
        } finally {
            releaseResources()
        }
    }

    private fun createAacEldDecoder(
        sampleRate: Int,
        channels: Int,
        asc: ByteArray,
    ): MediaCodec? {
        val format =
            MediaFormat
                .createAudioFormat(
                    MediaFormat.MIMETYPE_AUDIO_AAC,
                    sampleRate,
                    channels,
                ).apply {
                    setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectELD)
                    setInteger(MediaFormat.KEY_IS_ADTS, 0)
                    setByteBuffer("csd-0", ByteBuffer.wrap(asc))
                }
        for (name in listOf("OMX.google.aac.decoder", null)) {
            try {
                val c =
                    if (name != null) {
                        MediaCodec.createByCodecName(name)
                    } else {
                        MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
                    }
                c.configure(format, null, null, 0)
                c.start()
                Log.i(TAG, "AudioDecoder started (${c.name})")
                return c
            } catch (e: Exception) {
                Log.w(TAG, "AudioDecoder init failed for ${name ?: "default"}: ${e.message}")
            }
        }
        return null
    }

    private fun createLowLatencyTrack(
        sampleRate: Int,
        channels: Int,
    ): AudioTrack {
        val channelMask =
            if (channels == 1) {
                AudioFormat.CHANNEL_OUT_MONO
            } else {
                AudioFormat.CHANNEL_OUT_STEREO
            }
        val minBuf =
            AudioTrack
                .getMinBufferSize(
                    sampleRate,
                    channelMask,
                    AudioFormat.ENCODING_PCM_16BIT,
                ).coerceAtLeast(1920)
        val targetBuf = maxOf(minBuf, sampleRate * channels * 2 * 40 / 1000)

        val attrs =
            AudioAttributes
                .Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                .build()
        val fmt =
            AudioFormat
                .Builder()
                .setSampleRate(sampleRate)
                .setChannelMask(channelMask)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .build()
        return AudioTrack
            .Builder()
            .setAudioAttributes(attrs)
            .setAudioFormat(fmt)
            .setBufferSizeInBytes(targetBuf)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
            .build()
    }

    private fun toHex(
        bytes: ByteArray,
        maxBytes: Int,
    ): String {
        val n = minOf(bytes.size, maxBytes)
        val sb = StringBuilder(n * 2)
        for (i in 0 until n) {
            val v = bytes[i].toInt() and 0xFF
            sb.append("0123456789ABCDEF"[v ushr 4])
            sb.append("0123456789ABCDEF"[v and 0x0F])
        }
        if (bytes.size > maxBytes) sb.append("...")
        return sb.toString()
    }

    private fun maybeLogStats() {
        val now = System.currentTimeMillis()
        val prev = lastStatsLogMs.get()
        if (now - prev < 4000L) return
        if (!lastStatsLogMs.compareAndSet(prev, now)) return
        val rx = rxPackets.getAndSet(0)
        val dec = decPackets.getAndSet(0)
        val drop = droppedPackets.getAndSet(0)
        Log.i(TAG, "AUDIO rx=$rx dec=$dec drop=$drop q=${queue.size} muted=${muted.get()}")
    }
}
