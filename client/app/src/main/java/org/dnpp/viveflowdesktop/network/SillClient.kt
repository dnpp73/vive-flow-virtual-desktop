package org.dnpp.viveflowdesktop.network

import android.util.Log
import org.dnpp.viveflowdesktop.protocol.AudioFormatData
import org.dnpp.viveflowdesktop.protocol.AudioPacketsData
import org.dnpp.viveflowdesktop.protocol.GoodbyeMessage
import org.dnpp.viveflowdesktop.protocol.HostSettingsSnapshot
import org.dnpp.viveflowdesktop.protocol.MacPointerEvent
import org.dnpp.viveflowdesktop.protocol.ParameterSetsData
import org.dnpp.viveflowdesktop.protocol.ParsedAudioMessage
import org.dnpp.viveflowdesktop.protocol.SillMessageKind
import org.dnpp.viveflowdesktop.protocol.SillWire
import org.dnpp.viveflowdesktop.protocol.WindowListSnapshot
import org.dnpp.viveflowdesktop.session.ReconnectBackoff
import org.dnpp.viveflowdesktop.video.FrameBufferPool
import org.dnpp.viveflowdesktop.video.PooledEncodedFrame
import java.io.DataInputStream
import java.io.EOFException
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Production Sill streaming client with zero-GC pooled video frame reads, 1Hz RTT + ClientStats
 * telemetry reporting, automatic 5K HEVC ceiling guard, and exponential reconnect backoff.
 */
class SillClient(
    private val transport: SillTransport = PlainTcpTransport(),
    private val framePool: FrameBufferPool,
    private val appVersion: String = "1.0.0",
    private val buildNumber: String = "1",
    private val targetFps: Int = 60,
    private val statsProvider: () -> ClientTelemetrySample,
    private val listener: Listener,
) {
    data class ClientTelemetrySample(
        val decodedFps: Int,
        val frameAgeMs: Int,
        val audioLatePackets: Int,
    )

    interface Listener {
        fun onConnecting(endpoint: String)

        fun onConnected(
            transportName: String,
            endpoint: String,
        )

        fun onDisconnected(
            reason: String,
            willRetry: Boolean,
        )

        fun onRefusedByHost(goodbye: GoodbyeMessage)

        fun onStreamOversized(
            width: Int,
            height: Int,
            autoScalingDown: Boolean,
        )

        fun onHostSettingsChanged(snapshot: HostSettingsSnapshot)

        fun onWindowListChanged(snapshot: WindowListSnapshot)

        fun onParameterSets(params: ParameterSetsData)

        fun onVideoFrame(
            frame: PooledEncodedFrame,
            hostTimestampSec: Double,
        )

        fun onMacPointer(event: MacPointerEvent)

        fun onRttMeasured(rttMs: Double)

        fun onAudioFormat(format: AudioFormatData)

        fun onAudioPackets(packets: AudioPacketsData)
    }

    companion object {
        private const val TAG = "ViveFlowDesktop"
    }

    private val running = AtomicBoolean(false)
    private val paused = AtomicBoolean(false)
    private val refusedStop = AtomicBoolean(false)
    private val currentConnection = AtomicReference<SillConnection?>(null)
    private val currentOutput = AtomicReference<OutputStream?>(null)

    private val lastKeyframeReqMs = AtomicLong(0L)
    private val settingsToken = AtomicInteger(0)
    private val streamOversized = AtomicBoolean(false)
    private val desiredBitrateBps = AtomicInteger(SillWire.DEFAULT_USB_BITRATE_BPS)
    private val desiredCaptureScale = AtomicInteger(2)
    private val desiredAudioEnabled = AtomicBoolean(true)

    @Volatile
    private var latestRttMs: Double = -1.0

    private val sendExecutor =
        Executors.newSingleThreadExecutor { r ->
            Thread(r, "SillTcpSender").apply { isDaemon = true }
        }
    private var readerThread: Thread? = null
    private var heartbeatThread: Thread? = null

    fun configureDesiredPreferences(
        bitrateMbps: Int,
        captureScale: Int,
        sendAudio: Boolean,
    ) {
        desiredBitrateBps.set(SillWire.snapBitrateBps(bitrateMbps))
        desiredCaptureScale.set(captureScale.coerceIn(1, 2))
        desiredAudioEnabled.set(sendAudio)
    }

    fun start() {
        if (!running.compareAndSet(false, true)) return
        readerThread =
            Thread(::runLoop, "SillTcpReader").apply {
                isDaemon = true
                start()
            }
        heartbeatThread =
            Thread(::heartbeatLoop, "SillTcpHeartbeat").apply {
                isDaemon = true
                start()
            }
    }

    fun stop() {
        running.set(false)
        paused.set(false)
        closeActiveConnection()
        readerThread?.interrupt()
        heartbeatThread?.interrupt()
        sendExecutor.shutdownNow()
    }

    fun setPaused(isPaused: Boolean) {
        val prev = paused.getAndSet(isPaused)
        if (prev == isPaused) return
        Log.i(TAG, "SillClient paused=$isPaused")
        if (isPaused) {
            closeActiveConnection()
        } else {
            refusedStop.set(false)
            readerThread?.interrupt()
        }
    }

    fun requestKeyframe() {
        if (streamOversized.get()) return
        val now = System.currentTimeMillis()
        val prev = lastKeyframeReqMs.get()
        if (now - prev < 1000L) return
        if (!lastKeyframeReqMs.compareAndSet(prev, now)) return
        enqueueSend("keyframeRequest") { out ->
            SillWire.writeMessage(out, SillMessageKind.KEYFRAME_REQUEST)
        }
    }

    fun sendNextDisplay() {
        enqueueSend("nextDisplay") { out ->
            SillWire.writeMessage(out, SillMessageKind.NEXT_DISPLAY)
        }
    }

    fun sendCaptureScale(scale: Int) {
        val clamped = scale.coerceIn(1, 2)
        desiredCaptureScale.set(clamped)
        val payload =
            SillWire.buildChangeSettingsJson(
                token = settingsToken.incrementAndGet(),
                captureScale = clamped,
            )
        sendChangeSettingsPayload(payload)
    }

    fun sendBitrateMbps(mbps: Int) {
        val snappedBps = SillWire.snapBitrateBps(mbps)
        desiredBitrateBps.set(snappedBps)
        val payload =
            SillWire.buildChangeSettingsJson(
                token = settingsToken.incrementAndGet(),
                bitrateBps = snappedBps,
            )
        sendChangeSettingsPayload(payload)
    }

    fun sendAudioEnabled(enabled: Boolean) {
        desiredAudioEnabled.set(enabled)
        val payload =
            SillWire.buildChangeSettingsJson(
                token = settingsToken.incrementAndGet(),
                sendAudio = enabled,
            )
        sendChangeSettingsPayload(payload)
    }

    private fun sendChangeSettingsPayload(payload: ByteArray) {
        enqueueSend("changeSettings") { out ->
            SillWire.writeMessage(out, SillMessageKind.CHANGE_SETTINGS, payload)
            Log.i(TAG, "Sent changeSettings: ${String(payload, Charsets.UTF_8)}")
        }
    }

    private fun enqueueSend(
        label: String,
        action: (OutputStream) -> Unit,
    ) {
        if (!running.get()) return
        try {
            sendExecutor.execute {
                val out = currentOutput.get() ?: return@execute
                try {
                    action(out)
                } catch (e: Exception) {
                    Log.w(TAG, "Failed to send $label: ${e.javaClass.simpleName}: ${e.message}")
                }
            }
        } catch (_: Exception) {
        }
    }

    private fun closeActiveConnection() {
        currentOutput.set(null)
        currentConnection.getAndSet(null)?.close()
    }

    private fun runLoop() {
        val backoff = ReconnectBackoff(initialMs = 400L, maxMs = 3_000L)
        val headerScratch = ByteArray(SillWire.HEADER_LENGTH)

        while (running.get()) {
            if (paused.get() || refusedStop.get()) {
                try {
                    Thread.sleep(250L)
                } catch (_: InterruptedException) {
                    // Woken by setPaused(false) or stop()
                }
                backoff.reset()
                continue
            }

            var conn: SillConnection? = null
            try {
                listener.onConnecting(transport.transportName)
                conn = transport.connect()
                currentConnection.set(conn)
                currentOutput.set(conn.output)
                backoff.reset()

                Log.i(TAG, "Connected to SillHost via ${transport.transportName} (${conn.endpointLabel})")
                streamOversized.set(false)
                latestRttMs = -1.0
                listener.onConnected(transport.transportName, conn.endpointLabel)

                // Session handshake: Hello -> Select Desktop -> Viewport
                SillWire.writeMessage(
                    conn.output,
                    SillMessageKind.HELLO,
                    SillWire.buildHelloJson(appVersion, buildNumber),
                )
                SillWire.writeMessage(
                    conn.output,
                    SillMessageKind.SELECT_SOURCE,
                    SillWire.buildSelectDesktopJson(),
                )
                SillWire.writeMessage(
                    conn.output,
                    SillMessageKind.VIEWPORT,
                    SillWire.buildViewportJson(widthPt = 1440, heightPt = 900, targetFps = targetFps),
                )

                val shouldRetry = readMessages(conn.input, headerScratch)
                if (!shouldRetry) {
                    refusedStop.set(true)
                }
            } catch (e: Exception) {
                if (running.get() && !paused.get() && !refusedStop.get()) {
                    val msg = e.message ?: e.javaClass.simpleName
                    Log.w(TAG, "Sill session ended: ${e.javaClass.simpleName}: $msg")
                    listener.onDisconnected(msg, willRetry = true)
                } else if (paused.get()) {
                    listener.onDisconnected("headset off-head", willRetry = false)
                }
            } finally {
                closeActiveConnection()
                conn?.close()
            }

            if (running.get() && !paused.get() && !refusedStop.get()) {
                val sleepMs = backoff.nextDelayMs()
                try {
                    Thread.sleep(sleepMs)
                } catch (_: InterruptedException) {
                    if (!running.get()) break
                }
            }
        }
    }

    private fun readMessages(
        input: DataInputStream,
        headerScratch: ByteArray,
    ): Boolean {
        var steppedToVirtual = false
        var syncedInitialBitrate = false
        var syncedInitialAudio = false

        while (running.get() && !paused.get()) {
            val header = SillWire.readHeader(input, headerScratch)
            if (!SillWire.isValidPayloadLength(header.kind, header.payloadLength)) {
                throw IllegalStateException(
                    "Invalid payloadLength=${header.payloadLength} for kind=${header.kind}",
                )
            }

            if (header.kind == SillMessageKind.FRAME) {
                if (streamOversized.get() || header.payloadLength == 0) {
                    skipFully(input, header.payloadLength)
                } else {
                    val pooled = framePool.acquire(header.payloadLength)
                    pooled.isKeyframe = header.isKeyframe
                    try {
                        input.readFully(pooled.data, 0, header.payloadLength)
                    } catch (e: Exception) {
                        framePool.release(pooled)
                        throw e
                    }
                    listener.onVideoFrame(pooled, header.timestamp)
                }
                continue
            }

            if (!isHandledControlKind(header.kind)) {
                skipFully(input, header.payloadLength)
                continue
            }

            val payload = ByteArray(header.payloadLength)
            if (header.payloadLength > 0) {
                input.readFully(payload)
            }

            when (header.kind) {
                SillMessageKind.PARAMETER_SETS -> {
                    if (!streamOversized.get()) {
                        val parsed = SillWire.parseParameterSets(payload)
                        if (parsed != null) {
                            Log.i(
                                TAG,
                                "Received ParameterSets: nalLen=${parsed.nalUnitHeaderLength} " +
                                    "annexB=${parsed.annexBBytes.size}B",
                            )
                            listener.onParameterSets(parsed)
                        } else {
                            Log.w(TAG, "Failed to parse ParameterSets (${payload.size}B)")
                        }
                    }
                }
                SillMessageKind.PONG -> {
                    if (payload.size == 8) {
                        val sentSec = ByteBuffer.wrap(payload).order(ByteOrder.BIG_ENDIAN).double
                        val nowSec = System.nanoTime() / 1_000_000_000.0
                        val rttMs = (nowSec - sentSec) * 1000.0
                        if (rttMs in 0.0..5000.0) {
                            latestRttMs = rttMs
                            listener.onRttMeasured(rttMs)
                        }
                    }
                }
                SillMessageKind.MAC_POINTER -> {
                    val evt = SillWire.parseMacPointer(payload)
                    if (evt != null) {
                        listener.onMacPointer(evt)
                    }
                }
                SillMessageKind.WINDOW_LIST -> {
                    val snap = SillWire.parseWindowList(payload)
                    if (snap != null) {
                        Log.i(
                            TAG,
                            "WindowList mac=${snap.macName} displays=${snap.desktopDisplays} " +
                                "current=${snap.desktopDisplay} virtual=${snap.desktopVirtual}",
                        )
                        listener.onWindowListChanged(snap)
                        if (!steppedToVirtual &&
                            snap.desktopVirtual > 0 &&
                            snap.desktopDisplay > 0 &&
                            snap.desktopDisplay != snap.desktopVirtual
                        ) {
                            steppedToVirtual = true
                            sendNextDisplay()
                        }
                    }
                }
                SillMessageKind.HOST_SETTINGS -> {
                    val hs = SillWire.parseHostSettings(payload)
                    if (hs != null) {
                        Log.i(
                            TAG,
                            "HostSettings: scale=${hs.captureScale} " +
                                "bitrate=${hs.bitrateBps / 1_000_000}Mbps " +
                                "sendAudio=${hs.sendAudio} " +
                                "stream=${hs.streamWidth}x${hs.streamHeight}@${hs.streamFps}fps",
                        )
                        listener.onHostSettingsChanged(hs)
                        handleHostSettingsPolicy(
                            hs = hs,
                            syncedInitialBitrate = syncedInitialBitrate,
                            syncedInitialAudio = syncedInitialAudio,
                            markBitrateSynced = { syncedInitialBitrate = true },
                            markAudioSynced = { syncedInitialAudio = true },
                        )
                    }
                }
                SillMessageKind.AUDIO -> {
                    when (val msg = SillWire.parseAudioMessage(payload)) {
                        is ParsedAudioMessage.Format -> listener.onAudioFormat(msg.format)
                        is ParsedAudioMessage.Packets -> listener.onAudioPackets(msg.batch)
                        null -> Unit
                    }
                }
                SillMessageKind.GOODBYE -> {
                    val goodbye = SillWire.parseGoodbye(payload)
                    Log.w(
                        TAG,
                        "Host Goodbye: reason=${goodbye.reason} " +
                            "reconnect=${goodbye.shouldReconnect} msg=${goodbye.message}",
                    )
                    if (!goodbye.shouldReconnect) {
                        listener.onRefusedByHost(goodbye)
                        return false
                    }
                    listener.onDisconnected(
                        goodbye.message.ifEmpty { "host ${goodbye.reason}" },
                        willRetry = true,
                    )
                    return true
                }
            }
        }
        return true
    }

    private fun handleHostSettingsPolicy(
        hs: HostSettingsSnapshot,
        syncedInitialBitrate: Boolean,
        syncedInitialAudio: Boolean,
        markBitrateSynced: () -> Unit,
        markAudioSynced: () -> Unit,
    ) {
        if (hs.streamWidth > SillWire.MAX_XR1_DECODER_WIDTH ||
            hs.streamHeight > SillWire.MAX_XR1_DECODER_HEIGHT
        ) {
            streamOversized.set(true)
            val canDownscale = hs.captureScale > 1.0
            listener.onStreamOversized(hs.streamWidth, hs.streamHeight, canDownscale)
            if (canDownscale) {
                Log.w(
                    TAG,
                    "Stream ${hs.streamWidth}x${hs.streamHeight} exceeds XR1 ceiling; " +
                        "requesting captureScale=1",
                )
                val payload =
                    SillWire.buildChangeSettingsJson(
                        token = settingsToken.incrementAndGet(),
                        captureScale = 1,
                    )
                sendChangeSettingsPayload(payload)
            }
            return
        }

        if (hs.streamWidth > 0 && hs.streamHeight > 0) {
            streamOversized.set(false)
            val targetBps = desiredBitrateBps.get()
            if (!syncedInitialBitrate && hs.bitrateBps in 1..200_000_000) {
                markBitrateSynced()
                if (hs.bitrateBps != targetBps) {
                    sendBitrateMbps(targetBps / 1_000_000)
                }
            }
            val wantAudio = desiredAudioEnabled.get()
            if (!syncedInitialAudio && hs.hasSendAudio) {
                markAudioSynced()
                if (hs.sendAudio != wantAudio) {
                    sendAudioEnabled(wantAudio)
                }
            }
        }
    }

    private fun isHandledControlKind(kind: Int): Boolean =
        when (kind) {
            SillMessageKind.PARAMETER_SETS,
            SillMessageKind.WINDOW_LIST,
            SillMessageKind.PONG,
            SillMessageKind.HOST_SETTINGS,
            SillMessageKind.GOODBYE,
            SillMessageKind.MAC_POINTER,
            SillMessageKind.AUDIO,
            -> true
            else -> false
        }

    private fun skipFully(
        input: DataInputStream,
        count: Int,
    ) {
        var remaining = count
        while (remaining > 0) {
            val skipped = input.skipBytes(remaining)
            if (skipped <= 0) {
                if (input.read() < 0) {
                    throw EOFException("EOF while skipping $count bytes")
                }
                remaining -= 1
            } else {
                remaining -= skipped
            }
        }
    }

    private fun heartbeatLoop() {
        val pingPayload = ByteArray(8)
        val bb = ByteBuffer.wrap(pingPayload).order(ByteOrder.BIG_ENDIAN)
        while (running.get()) {
            try {
                Thread.sleep(1000L)
                val out = currentOutput.get() ?: continue
                bb.clear()
                bb.putDouble(System.nanoTime() / 1_000_000_000.0)
                SillWire.writeMessage(out, SillMessageKind.PING, pingPayload)

                val sample = statsProvider()
                val rttInt = if (latestRttMs >= 0.0) latestRttMs.toInt() else -1
                val statsJson =
                    SillWire.buildClientStatsJson(
                        fps = sample.decodedFps,
                        frameAgeMs = sample.frameAgeMs,
                        rttMs = rttInt,
                        audioLate = sample.audioLatePackets,
                    )
                SillWire.writeMessage(out, SillMessageKind.CLIENT_STATS, statsJson)
            } catch (_: InterruptedException) {
                break
            } catch (_: Exception) {
            }
        }
    }
}
