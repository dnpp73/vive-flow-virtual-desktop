package org.dnpp.viveflowdesktop.session

sealed interface SessionPhase {
    data object Idle : SessionPhase

    data object PausedOffHead : SessionPhase

    data class Connecting(
        val endpoint: String,
    ) : SessionPhase

    data class Handshaking(
        val transport: String,
        val endpoint: String,
    ) : SessionPhase

    data class Streaming(
        val transport: String,
        val width: Int,
        val height: Int,
        val bitrateMbps: Int,
    ) : SessionPhase

    data class OversizedStream(
        val width: Int,
        val height: Int,
        val autoAdjusting: Boolean,
    ) : SessionPhase

    data class Reconnecting(
        val reason: String,
    ) : SessionPhase

    data class RefusedByHost(
        val reason: String,
        val message: String,
    ) : SessionPhase
}

/**
 * Pure deterministic state machine reconciling headset wear state (triple detection: Activity
 * lifecycle, Wave RenderingToBePaused event, and 75Hz render heartbeat) with network stream events.
 */
class SessionStateMachine {
    var activityResumed: Boolean = false
        private set
    var waveRenderActive: Boolean = true
        private set
    var heartbeatAlive: Boolean = false
        private set

    var phase: SessionPhase = SessionPhase.Idle
        private set

    private var connectedTransport: String = "USB"
    private var streamWidth: Int = 0
    private var streamHeight: Int = 0
    private var bitrateMbps: Int = 40

    val isHeadsetActive: Boolean
        get() = activityResumed && waveRenderActive && heartbeatAlive

    fun updateLifecycle(
        activityResumed: Boolean = this.activityResumed,
        waveRenderActive: Boolean = this.waveRenderActive,
        heartbeatAlive: Boolean = this.heartbeatAlive,
    ): Boolean {
        val wasActive = isHeadsetActive
        this.activityResumed = activityResumed
        this.waveRenderActive = waveRenderActive
        this.heartbeatAlive = if (!waveRenderActive) false else heartbeatAlive

        val nowActive = isHeadsetActive
        if (!nowActive) {
            phase =
                if (!this.activityResumed && !this.heartbeatAlive && phase == SessionPhase.Idle) {
                    SessionPhase.Idle
                } else {
                    SessionPhase.PausedOffHead
                }
        } else if (!wasActive && (phase is SessionPhase.PausedOffHead || phase is SessionPhase.Idle)) {
            phase = SessionPhase.Connecting(connectedTransport)
        }
        return wasActive != nowActive
    }

    fun onConnecting(endpoint: String) {
        if (!isHeadsetActive) return
        phase = SessionPhase.Connecting(endpoint)
    }

    fun onConnected(
        transport: String,
        endpoint: String,
    ) {
        connectedTransport = transport
        streamWidth = 0
        streamHeight = 0
        if (!isHeadsetActive) return
        phase = SessionPhase.Handshaking(transport, endpoint)
    }

    fun onVideoStreaming(
        width: Int,
        height: Int,
        bitrateMbps: Int = this.bitrateMbps,
    ) {
        if (width > 0) this.streamWidth = width
        if (height > 0) this.streamHeight = height
        if (bitrateMbps > 0) this.bitrateMbps = bitrateMbps
        if (!isHeadsetActive) return
        if (this.streamWidth > 0 && this.streamHeight > 0) {
            phase =
                SessionPhase.Streaming(
                    transport = connectedTransport,
                    width = this.streamWidth,
                    height = this.streamHeight,
                    bitrateMbps = this.bitrateMbps,
                )
        }
    }

    fun onOversized(
        width: Int,
        height: Int,
        autoAdjusting: Boolean,
    ) {
        if (!isHeadsetActive) return
        phase = SessionPhase.OversizedStream(width, height, autoAdjusting)
    }

    fun onDisconnected(reason: String) {
        if (!isHeadsetActive) {
            phase = SessionPhase.PausedOffHead
            return
        }
        if (phase !is SessionPhase.RefusedByHost) {
            phase = SessionPhase.Reconnecting(reason)
        }
    }

    fun onRefused(
        reason: String,
        message: String,
    ) {
        phase = SessionPhase.RefusedByHost(reason, message)
    }
}

class ReconnectBackoff(
    private val initialMs: Long = 400L,
    private val maxMs: Long = 3_000L,
) {
    private var currentMs: Long = initialMs

    fun nextDelayMs(): Long {
        val delay = currentMs
        currentMs = (currentMs * 2).coerceAtMost(maxMs)
        return delay
    }

    fun reset() {
        currentMs = initialMs
    }
}
