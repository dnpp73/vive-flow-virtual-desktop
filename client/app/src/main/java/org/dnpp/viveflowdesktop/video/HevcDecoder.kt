package org.dnpp.viveflowdesktop.video

import android.media.MediaCodec
import android.media.MediaCodecList
import android.media.MediaFormat
import android.util.Log
import android.view.Surface
import org.dnpp.viveflowdesktop.protocol.ParameterSetsData
import org.dnpp.viveflowdesktop.protocol.SillWire
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Low-latency Qualcomm hardware HEVC decoder (`OMX.qcom.video.decoder.hevc`).
 *
 * Threading invariant:
 *  - `onParameterSets` and `submitFrame` are wait-free/microsecond enqueues so the TCP reader
 *    thread never blocks behind `MediaCodec.dequeueInputBuffer` or codec reconfiguration.
 *  - Dedicated `HevcInputFeeder` owns `MediaCodec` input & lifecycle.
 *  - Dedicated `HevcOutputDrain` drains decoded buffers and always renders only the freshest frame.
 */
class HevcDecoder(
    private val surface: Surface,
    val bufferPool: FrameBufferPool = FrameBufferPool(),
    private val onVideoSizeChanged: (Int, Int) -> Unit,
    private val onRequestKeyframe: () -> Unit,
) {
    companion object {
        private const val TAG = "ViveFlowDesktop"
        private const val MIME_HEVC = "video/hevc"
        private const val PREFERRED_QCOM_DECODER = "OMX.qcom.video.decoder.hevc"
    }

    private val workQueue = ReferenceSafeFrameQueue(bufferPool, maxQueuedFrames = 8)
    private val running = AtomicBoolean(true)
    private val outputRunning = AtomicBoolean(false)
    private val outputFaulted = AtomicBoolean(false)

    private var codec: MediaCodec? = null
    private var outputThread: Thread? = null
    private var currentNalLen = 4
    private var currentCsd0: ByteArray? = null
    private var waitingForKeyframe = true
    private var codecNameInUse: String = "none"

    val receivedFrames = AtomicInteger(0)
    val decodedFrames = AtomicInteger(0)
    val droppedOutputFrames = AtomicInteger(0)
    val droppedInputFrames = AtomicInteger(0)
    val lastDecodeLatencyUs = AtomicLong(0L)
    val lastVideoWidth = AtomicInteger(0)
    val lastVideoHeight = AtomicInteger(0)

    private val feederThread =
        Thread(::feederLoop, "HevcInputFeeder").apply {
            priority = Thread.NORM_PRIORITY + 1
            isDaemon = true
            start()
        }

    fun onParameterSets(params: ParameterSetsData) {
        workQueue.offerParameterSets(params.nalUnitHeaderLength, params.annexBBytes.copyOf())
    }

    fun submitFrame(frame: PooledEncodedFrame) {
        receivedFrames.incrementAndGet()
        frame.enqueueNanoTime = System.nanoTime()
        val outcome = workQueue.offerFrame(frame)
        if (outcome.droppedFrames > 0) {
            droppedInputFrames.addAndGet(outcome.droppedFrames)
        }
        if (outcome.needsKeyframeRequest) {
            onRequestKeyframe()
        }
    }

    fun resetForReconnect() {
        workQueue.offerReset()
    }

    fun release() {
        if (!running.compareAndSet(true, false)) return
        workQueue.close()
        feederThread.interrupt()
        try {
            feederThread.join(300L)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }

    private fun feederLoop() {
        try {
            while (running.get()) {
                if (outputFaulted.compareAndSet(true, false)) {
                    Log.w(TAG, "Recovering HevcDecoder after output drain fault")
                    recoverFromCodecFailure()
                }
                val item = workQueue.poll(100L) ?: continue
                if (outputFaulted.compareAndSet(true, false)) {
                    Log.w(TAG, "Recovering HevcDecoder after output drain fault")
                    recoverFromCodecFailure()
                }
                when (item) {
                    is DecoderWorkItem.Reset -> {
                        waitingForKeyframe = true
                        releaseCodecInternal()
                        currentCsd0 = null
                    }
                    is DecoderWorkItem.Params -> {
                        currentNalLen = item.nalLengthSize
                        val prev = currentCsd0
                        if (codec == null || prev == null || !prev.contentEquals(item.annexBCsd0)) {
                            currentCsd0 = item.annexBCsd0
                            waitingForKeyframe = true
                            reconfigureInternal(item.annexBCsd0)
                        }
                    }
                    is DecoderWorkItem.Frame -> {
                        try {
                            feedFrameInternal(item.pooled)
                        } finally {
                            bufferPool.release(item.pooled)
                        }
                    }
                }
            }
        } catch (_: InterruptedException) {
            // Normal shutdown
        } finally {
            releaseCodecInternal()
            currentCsd0 = null
        }
    }

    private fun feedFrameInternal(frame: PooledEncodedFrame) {
        val activeCodec =
            codec ?: run {
                onRequestKeyframe()
                return
            }
        if (waitingForKeyframe) {
            if (!frame.isKeyframe) {
                onRequestKeyframe()
                return
            }
            waitingForKeyframe = false
        }

        val converted = SillWire.convertHvccToAnnexB(frame.data, frame.length, currentNalLen)
        if (converted == null) {
            Log.w(TAG, "Failed to convert hvcC->AnnexB (${frame.length}B, nalLen=$currentNalLen)")
            waitingForKeyframe = true
            onRequestKeyframe()
            return
        }
        val (annexBBytes, annexBLen) = converted
        val csd0 = if (frame.isKeyframe) currentCsd0 else null
        val totalBytes = (csd0?.size ?: 0) + annexBLen

        try {
            val inIdx = activeCodec.dequeueInputBuffer(30_000L)
            if (inIdx < 0) {
                droppedInputFrames.incrementAndGet()
                waitingForKeyframe = true
                onRequestKeyframe()
                return
            }
            val inBuf = activeCodec.getInputBuffer(inIdx) ?: return
            inBuf.clear()
            if (inBuf.capacity() < totalBytes) {
                Log.e(TAG, "Input buffer too small: cap=${inBuf.capacity()} need=$totalBytes")
                activeCodec.queueInputBuffer(inIdx, 0, 0, 0L, 0)
                return
            }
            if (csd0 != null) {
                inBuf.put(csd0)
            }
            inBuf.put(annexBBytes, 0, annexBLen)
            val ptsUs = frame.enqueueNanoTime / 1_000L
            val flags = if (frame.isKeyframe) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
            activeCodec.queueInputBuffer(inIdx, 0, totalBytes, ptsUs, flags)
        } catch (e: MediaCodec.CodecException) {
            Log.e(
                TAG,
                "HevcDecoder CodecException: code=${e.errorCode} " +
                    "transient=${e.isTransient} recoverable=${e.isRecoverable}",
            )
            recoverFromCodecFailure()
        } catch (e: Exception) {
            Log.e(TAG, "HevcDecoder queueInput error: ${e.javaClass.simpleName}: ${e.message}")
            recoverFromCodecFailure()
        }
    }

    private fun recoverFromCodecFailure() {
        val savedCsd = currentCsd0
        waitingForKeyframe = true
        if (savedCsd != null && running.get()) {
            reconfigureInternal(savedCsd)
        }
        onRequestKeyframe()
    }

    private fun reconfigureInternal(csd0: ByteArray) {
        releaseCodecInternal()
        try {
            val chosenName = findPreferredHevcDecoder()
            val newCodec =
                if (chosenName != null) {
                    codecNameInUse = chosenName
                    MediaCodec.createByCodecName(chosenName)
                } else {
                    codecNameInUse = "default-hevc"
                    MediaCodec.createDecoderByType(MIME_HEVC)
                }

            val format =
                MediaFormat.createVideoFormat(MIME_HEVC, 1920, 1080).apply {
                    setByteBuffer("csd-0", ByteBuffer.wrap(csd0))
                    setInteger(MediaFormat.KEY_PRIORITY, 0)
                    setInteger(MediaFormat.KEY_OPERATING_RATE, Short.MAX_VALUE.toInt())
                    setInteger("vendor.qti-ext-dec-low-latency.enable", 1)
                }

            newCodec.configure(format, surface, null, 0)
            newCodec.start()
            codec = newCodec
            outputFaulted.set(false)
            outputRunning.set(true)
            outputThread =
                Thread({ drainOutputLoop(newCodec) }, "HevcOutputDrain").apply {
                    priority = Thread.NORM_PRIORITY + 1
                    isDaemon = true
                    start()
                }
            Log.i(TAG, "HevcDecoder started ($codecNameInUse), csd0=${csd0.size}B")
        } catch (e: Exception) {
            Log.e(TAG, "HevcDecoder reconfigure failed: ${e.javaClass.simpleName}: ${e.message}")
            releaseCodecInternal()
        }
    }

    private fun drainOutputLoop(targetCodec: MediaCodec) {
        val info = MediaCodec.BufferInfo()
        val peekInfo = MediaCodec.BufferInfo()
        while (outputRunning.get()) {
            try {
                val outIdx = targetCodec.dequeueOutputBuffer(info, 10_000L)
                if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    notifyOutputFormatChanged(targetCodec.outputFormat)
                    continue
                }
                if (outIdx < 0) continue

                var latestIdx = outIdx
                var latestPtsUs = info.presentationTimeUs
                while (true) {
                    val nextIdx = targetCodec.dequeueOutputBuffer(peekInfo, 0L)
                    if (nextIdx >= 0) {
                        targetCodec.releaseOutputBuffer(latestIdx, false)
                        droppedOutputFrames.incrementAndGet()
                        latestIdx = nextIdx
                        latestPtsUs = peekInfo.presentationTimeUs
                    } else if (nextIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        notifyOutputFormatChanged(targetCodec.outputFormat)
                    } else {
                        break
                    }
                }

                targetCodec.releaseOutputBuffer(latestIdx, true)
                decodedFrames.incrementAndGet()
                val latUs = (System.nanoTime() / 1_000L) - latestPtsUs
                if (latUs in 0L..1_000_000L) {
                    lastDecodeLatencyUs.set(latUs)
                }
            } catch (e: MediaCodec.CodecException) {
                if (outputRunning.get()) {
                    Log.w(
                        TAG,
                        "HevcOutputDrain CodecException: code=${e.errorCode} " +
                            "transient=${e.isTransient} recoverable=${e.isRecoverable}",
                    )
                    outputFaulted.set(true)
                }
                break
            } catch (e: IllegalStateException) {
                if (outputRunning.get()) {
                    Log.w(TAG, "HevcOutputDrain stopped: ${e.javaClass.simpleName}: ${e.message}")
                    outputFaulted.set(true)
                }
                break
            } catch (e: Exception) {
                if (outputRunning.get()) {
                    Log.w(TAG, "HevcOutputDrain error: ${e.javaClass.simpleName}: ${e.message}")
                    outputFaulted.set(true)
                }
                break
            }
        }
    }

    private fun notifyOutputFormatChanged(fmt: MediaFormat) {
        val w = extractActualWidth(fmt)
        val h = extractActualHeight(fmt)
        Log.i(TAG, "HevcDecoder output format changed: ${w}x$h ($fmt)")
        if (w > 0 && h > 0) {
            lastVideoWidth.set(w)
            lastVideoHeight.set(h)
            onVideoSizeChanged(w, h)
        }
    }

    private fun extractActualWidth(fmt: MediaFormat): Int {
        if (fmt.containsKey("crop-left") && fmt.containsKey("crop-right")) {
            return fmt.getInteger("crop-right") - fmt.getInteger("crop-left") + 1
        }
        return if (fmt.containsKey(MediaFormat.KEY_WIDTH)) {
            fmt.getInteger(MediaFormat.KEY_WIDTH)
        } else {
            0
        }
    }

    private fun extractActualHeight(fmt: MediaFormat): Int {
        if (fmt.containsKey("crop-top") && fmt.containsKey("crop-bottom")) {
            return fmt.getInteger("crop-bottom") - fmt.getInteger("crop-top") + 1
        }
        return if (fmt.containsKey(MediaFormat.KEY_HEIGHT)) {
            fmt.getInteger(MediaFormat.KEY_HEIGHT)
        } else {
            0
        }
    }

    private fun findPreferredHevcDecoder(): String? {
        val list = MediaCodecList(MediaCodecList.ALL_CODECS)
        for (info in list.codecInfos) {
            if (!info.isEncoder && info.name == PREFERRED_QCOM_DECODER) {
                return info.name
            }
        }
        return null
    }

    private fun releaseCodecInternal() {
        outputRunning.set(false)
        val oldCodec = codec
        codec = null
        if (oldCodec != null) {
            try {
                oldCodec.stop()
            } catch (_: Exception) {
            }
            try {
                oldCodec.release()
            } catch (_: Exception) {
            }
        }
        val t = outputThread
        outputThread = null
        if (t != null && t !== Thread.currentThread()) {
            try {
                t.join(200L)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }
    }
}
