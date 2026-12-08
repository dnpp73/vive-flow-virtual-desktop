package org.dnpp.viveflowdesktop.session

import android.util.Log
import org.dnpp.viveflowdesktop.KeepForJni
import org.dnpp.viveflowdesktop.NativeBridge
import org.dnpp.viveflowdesktop.NativeTelemetry
import org.dnpp.viveflowdesktop.NativeUiEventType
import org.dnpp.viveflowdesktop.audio.AacEldAudioPlayer
import org.dnpp.viveflowdesktop.config.AppSettings
import org.dnpp.viveflowdesktop.config.BackgroundPresetId
import org.dnpp.viveflowdesktop.config.LayerFilterModeId
import org.dnpp.viveflowdesktop.config.SettingsStore
import org.dnpp.viveflowdesktop.config.WorkspacePresetId
import org.dnpp.viveflowdesktop.network.PlainTcpTransport
import org.dnpp.viveflowdesktop.network.SillClient
import org.dnpp.viveflowdesktop.protocol.AudioFormatData
import org.dnpp.viveflowdesktop.protocol.AudioPacketsData
import org.dnpp.viveflowdesktop.protocol.GoodbyeMessage
import org.dnpp.viveflowdesktop.protocol.HostSettingsSnapshot
import org.dnpp.viveflowdesktop.protocol.MacPointerEvent
import org.dnpp.viveflowdesktop.protocol.ParameterSetsData
import org.dnpp.viveflowdesktop.protocol.WindowListSnapshot
import org.dnpp.viveflowdesktop.ui.HudBitmapRenderer
import org.dnpp.viveflowdesktop.ui.HudPresenter
import org.dnpp.viveflowdesktop.ui.HudRenderState
import org.dnpp.viveflowdesktop.ui.HudTileAction
import org.dnpp.viveflowdesktop.ui.UiLanguage
import org.dnpp.viveflowdesktop.ui.UiStrings
import org.dnpp.viveflowdesktop.video.FrameBufferPool
import org.dnpp.viveflowdesktop.video.HevcDecoder
import org.dnpp.viveflowdesktop.video.PooledEncodedFrame
import org.dnpp.viveflowdesktop.video.SurfaceBridge
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Central coordinator owning session lifecycle, triple-redundant off-head detection, media
 * pipeline components (`SurfaceBridge`, `HevcDecoder`, `AacEldAudioPlayer`, `SillClient`),
 * full settings persistence, and dirty-checked in-FBO VR HUD updates.
 */
@KeepForJni
class SessionCoordinator(
    private val settingsStore: SettingsStore,
    private val appVersion: String = "1.0.0",
    private val buildNumber: String = "1",
) : NativeBridge.Callbacks {
    companion object {
        private const val TAG = "ViveFlowDesktop"
    }

    private val stateLock = Any()
    private val stateMachine = SessionStateMachine()
    private val framePool = FrameBufferPool()
    private val hudRenderer = HudBitmapRenderer()

    @Volatile
    private var settings: AppSettings = settingsStore.load()

    @Volatile
    private var surfaceBridge: SurfaceBridge? = null

    @Volatile
    private var decoder: HevcDecoder? = null

    @Volatile
    private var audioPlayer: AacEldAudioPlayer? = null

    @Volatile
    private var sillClient: SillClient? = null

    @Volatile
    private var watchdogThread: Thread? = null

    @Volatile
    private var lastRttMs: Double = -1.0

    @Volatile
    private var streamWidth: Int = 0

    @Volatile
    private var streamHeight: Int = 0

    @Volatile
    private var toastMessage: String? = null

    @Volatile
    private var toastExpiresAtMs: Long = 0L

    @Volatile
    private var languageOverride: UiLanguage? = null

    private var lastPublishedHudState: HudRenderState? = null
    private var lastPersistedNativeSeq: Int = 0

    private val lastStreamStatsLogMs = AtomicLong(0L)
    private val recentDecodedFps = AtomicInteger(0)

    fun initializeNative() {
        settings = settingsStore.load()
        NativeBridge.pushSettingsToNative(settings)
        NativeBridge.nativeRegisterHudBuffers(
            hudRenderer.directBuffers[0],
            hudRenderer.directBuffers[1],
            HudBitmapRenderer.WIDTH,
            HudBitmapRenderer.HEIGHT,
        )
        lastPersistedNativeSeq = NativeBridge.nativeGetSettingsPersistSeq()
        NativeBridge.nativeInit(this)
        startWatchdogThread()
    }

    fun onActivityResume() {
        Log.i(TAG, "SessionCoordinator.onActivityResume")
        val changed =
            synchronized(stateLock) {
                stateMachine.updateLifecycle(
                    activityResumed = true,
                    waveRenderActive = true,
                )
            }
        if (changed) {
            applyHeadsetActiveTransition()
        }
    }

    fun onActivityPause() {
        Log.i(TAG, "SessionCoordinator.onActivityPause")
        val changed =
            synchronized(stateLock) {
                stateMachine.updateLifecycle(activityResumed = false)
            }
        if (changed) {
            applyHeadsetActiveTransition()
        }
    }

    fun shutdown() {
        watchdogThread?.interrupt()
        watchdogThread = null
        NativeBridge.nativeShutdown()
        sillClient?.stop()
        sillClient = null
        audioPlayer?.stop()
        audioPlayer = null
        decoder?.release()
        decoder = null
        surfaceBridge?.release()
        surfaceBridge = null
    }

    // --- NativeBridge.Callbacks (invoked from Wave 75Hz GL thread) ---

    @KeepForJni
    override fun onGlReady(oesTexId: Int) {
        Log.i(TAG, "onGlReady: oesTexId=$oesTexId -> initializing media & Sill transport")
        val bridge =
            SurfaceBridge(oesTexId) {
                NativeBridge.nativeOnFrameAvailable()
            }
        surfaceBridge = bridge

        val dec =
            HevcDecoder(
                surface = bridge.surface,
                bufferPool = framePool,
                onVideoSizeChanged = { w, h ->
                    streamWidth = w
                    streamHeight = h
                    NativeBridge.nativeOnVideoSizeChanged(w, h)
                    synchronized(stateLock) {
                        stateMachine.onVideoStreaming(w, h, settings.preferredBitrateMbps)
                    }
                },
                onRequestKeyframe = {
                    sillClient?.requestKeyframe()
                },
            )
        decoder = dec

        val activeNow = synchronized(stateLock) { stateMachine.isHeadsetActive }
        val audio =
            AacEldAudioPlayer().apply {
                setMuted(settings.localAudioMuted)
                setPaused(!activeNow)
                start()
            }
        audioPlayer = audio

        val client =
            SillClient(
                transport = PlainTcpTransport(),
                framePool = framePool,
                appVersion = appVersion,
                buildNumber = buildNumber,
                targetFps = 60,
                statsProvider = {
                    val latMs = (dec.lastDecodeLatencyUs.get() / 1000L).toInt().coerceAtLeast(0)
                    SillClient.ClientTelemetrySample(
                        decodedFps = recentDecodedFps.get(),
                        frameAgeMs = if (latMs > 0) latMs else -1,
                        audioLatePackets = audio.drainIntervalDrops(),
                    )
                },
                listener = createSillListener(dec, audio),
            )
        client.configureDesiredPreferences(
            bitrateMbps = settings.preferredBitrateMbps,
            captureScale = settings.preferredCaptureScale,
            sendAudio = settings.sendMacAudio,
        )
        sillClient = client
        client.setPaused(!activeNow)
        client.start()
    }

    @KeepForJni
    override fun updateVideoTexture(outMatrix: FloatArray): Boolean =
        surfaceBridge?.updateTexImageIfNeeded(outMatrix) ?: false

    @KeepForJni
    override fun onHeadsetActiveChanged(active: Boolean) {
        Log.i(TAG, "onHeadsetActiveChanged: active=$active")
        val changed =
            synchronized(stateLock) {
                stateMachine.updateLifecycle(
                    waveRenderActive = active,
                    heartbeatAlive = if (!active) false else stateMachine.heartbeatAlive,
                )
            }
        if (changed || !active) {
            applyHeadsetActiveTransition()
        }
    }

    // --- User / HUD / Broadcast Actions ---

    private fun currentStrings(): UiStrings =
        languageOverride?.let { UiStrings.forLanguage(it) } ?: UiStrings.forLocale()

    fun setUiLanguage(language: UiLanguage?) {
        languageOverride = language
        val strings = currentStrings()
        Log.i(TAG, "UI language set: ${language?.name ?: "AUTO"} (active=${strings.language.name})")
        showToast(
            when (strings.language) {
                UiLanguage.EN -> "Language: English"
                UiLanguage.JA -> "言語: 日本語"
            },
        )
    }

    fun recenter() {
        NativeBridge.nativeRecenter()
        showToast(currentStrings().toastRecentered)
    }

    fun setHudOpen(open: Boolean) {
        NativeBridge.nativeSetHudOpen(open)
    }

    fun toggleHudOpen() {
        NativeBridge.nativeSetHudOpen(!NativeBridge.nativeGetHudOpen())
    }

    fun setShape(useCylinder: Boolean?) {
        val next = useCylinder ?: !settings.useCylinder
        updateAndSaveSettings(settings.copy(useCylinder = next))
        val s = currentStrings()
        showToast(if (next) s.toastShapeCylinder else s.toastShapeQuad)
    }

    fun setLayout(
        dist: Float,
        width: Float,
        radius: Float,
    ) {
        val next =
            settings
                .copy(
                    distanceMeters = if (dist > 0.3f) dist else settings.distanceMeters,
                    widthMeters = if (width > 0.3f) width else settings.widthMeters,
                    cylinderRadius = if (radius > 0.5f) radius else settings.cylinderRadius,
                ).validated()
        updateAndSaveSettings(next)
        showToast(currentStrings().toastLayout(next.distanceMeters, next.widthMeters))
    }

    fun applyWorkspacePreset(preset: WorkspacePresetId?) {
        val target = preset ?: settings.workspacePresetIndex.next()
        val next = settings.withWorkspacePreset(target)
        updateAndSaveSettings(next)
        showToast(currentStrings().toastWorkspacePreset(target.label))
    }

    fun setBackground(preset: BackgroundPresetId?) {
        val target = preset ?: settings.bgPreset.next()
        updateAndSaveSettings(settings.copy(bgPreset = target))
        showToast(currentStrings().toastBackground(target.label))
    }

    fun setTracking3DoF(use3DoF: Boolean?) {
        val target = use3DoF ?: !settings.use3DoF
        updateAndSaveSettings(settings.copy(use3DoF = target))
        NativeBridge.nativeRecenter()
        val s = currentStrings()
        showToast(if (target) s.toastTracking3DoF else s.toastTracking6DoF)
    }

    fun setLayerFilterMode(mode: LayerFilterModeId?) {
        val target = mode ?: settings.layerFilterMode.next()
        updateAndSaveSettings(settings.copy(layerFilterMode = target))
        showToast(currentStrings().toastFilterMode(target.label))
    }

    fun setDirectTouchpadResize(enabled: Boolean?) {
        val target = enabled ?: !settings.directTouchpadResize
        updateAndSaveSettings(settings.copy(directTouchpadResize = target))
        val s = currentStrings()
        showToast(if (target) s.toastDirectPadOn else s.toastDirectPadOff)
    }

    fun nextMacDisplay() {
        sillClient?.sendNextDisplay()
        showToast(currentStrings().toastNextDisplay)
    }

    fun setCaptureScale(scale: Int?) {
        val target = scale?.coerceIn(1, 2) ?: if (settings.preferredCaptureScale >= 2) 1 else 2
        updateAndSaveSettings(settings.copy(preferredCaptureScale = target), pushToNative = false)
        sillClient?.sendCaptureScale(target)
        val s = currentStrings()
        showToast(if (target == 2) s.toastScaleRetina else s.toastScaleStandard)
    }

    fun setBitrateMbps(mbps: Int?) {
        val target =
            if (mbps != null) {
                AppSettings.snapHudBitrateMbps(mbps)
            } else {
                AppSettings.nextHudBitrateMbps(settings.preferredBitrateMbps)
            }
        updateAndSaveSettings(settings.copy(preferredBitrateMbps = target), pushToNative = false)
        sillClient?.sendBitrateMbps(target)
        showToast(currentStrings().toastBitrate(target))
    }

    fun setAudioMode(mode: String) {
        val s = currentStrings()
        when (mode.lowercase(Locale.US)) {
            "on" -> {
                updateAndSaveSettings(
                    settings.copy(sendMacAudio = true, localAudioMuted = false),
                    pushToNative = false,
                )
                audioPlayer?.setMuted(false)
                sillClient?.sendAudioEnabled(true)
                showToast(s.toastAudioOn)
            }
            "off" -> {
                updateAndSaveSettings(
                    settings.copy(sendMacAudio = false),
                    pushToNative = false,
                )
                sillClient?.sendAudioEnabled(false)
                showToast(s.toastAudioHostOff)
            }
            "mute" -> {
                updateAndSaveSettings(
                    settings.copy(localAudioMuted = true),
                    pushToNative = false,
                )
                audioPlayer?.setMuted(true)
                showToast(s.toastAudioMuted)
            }
            "unmute" -> {
                updateAndSaveSettings(
                    settings.copy(localAudioMuted = false),
                    pushToNative = false,
                )
                audioPlayer?.setMuted(false)
                showToast(s.toastAudioUnmuted)
            }
            "cycle" -> {
                when {
                    !settings.sendMacAudio -> setAudioMode("on")
                    !settings.localAudioMuted -> setAudioMode("mute")
                    else -> setAudioMode("off")
                }
            }
            else -> {
                if (settings.localAudioMuted) setAudioMode("unmute") else setAudioMode("mute")
            }
        }
    }

    fun resetSettings() {
        val defaults = settingsStore.reset()
        settings = defaults
        NativeBridge.pushSettingsToNative(defaults)
        NativeBridge.nativeRecenter()
        audioPlayer?.setMuted(defaults.localAudioMuted)
        sillClient?.configureDesiredPreferences(
            bitrateMbps = defaults.preferredBitrateMbps,
            captureScale = defaults.preferredCaptureScale,
            sendAudio = defaults.sendMacAudio,
        )
        showToast(currentStrings().toastSettingsReset)
    }

    fun logStatus() {
        val s = currentStrings()
        Log.i(
            TAG,
            String.format(
                Locale.US,
                "HUD_STATUS lang=%s override=%s minTextScale=%.3f tightest='%s' trayOpen=%b",
                s.language.name,
                languageOverride?.name ?: "AUTO",
                hudRenderer.lastMinTextScaleRatio,
                hudRenderer.lastTightestText,
                NativeBridge.nativeGetHudOpen(),
            ),
        )
        NativeBridge.nativeLogStatus()
    }

    private fun showToast(message: String) {
        toastMessage = message
        toastExpiresAtMs = System.currentTimeMillis() + HudPresenter.TOAST_DURATION_MS
    }

    private fun updateAndSaveSettings(
        next: AppSettings,
        pushToNative: Boolean = true,
    ) {
        val validated = next.validated()
        settings = validated
        if (pushToNative) {
            NativeBridge.pushSettingsToNative(validated)
        }
        settingsStore.save(validated)
    }

    private fun applyHeadsetActiveTransition() {
        val active = synchronized(stateLock) { stateMachine.isHeadsetActive }
        audioPlayer?.setPaused(!active)
        sillClient?.setPaused(!active)
        if (!active) {
            decoder?.resetForReconnect()
            NativeBridge.nativeOnStreamDisconnected()
        }
    }

    private fun startWatchdogThread() {
        val thread =
            Thread({
                var lastHudRefreshMs = 0L
                while (!Thread.currentThread().isInterrupted) {
                    val trayOpenNow = NativeBridge.nativeGetHudOpen()
                    val sleepMs = if (trayOpenNow) 16L else 150L
                    try {
                        Thread.sleep(sleepMs)
                    } catch (_: InterruptedException) {
                        break
                    }

                    // 1. Check 75Hz render thread heartbeat for off-head detection
                    val ageMs = NativeBridge.nativeGetLastRenderAgeMs()
                    if (ageMs in 0..1000L) {
                        val changed =
                            synchronized(stateLock) {
                                if (!stateMachine.heartbeatAlive) {
                                    Log.i(TAG, "Render heartbeat alive (${ageMs}ms) -> activating session")
                                    stateMachine.updateLifecycle(
                                        waveRenderActive = true,
                                        heartbeatAlive = true,
                                    )
                                } else {
                                    false
                                }
                            }
                        if (changed) applyHeadsetActiveTransition()
                    } else if (ageMs > 1200L) {
                        val changed =
                            synchronized(stateLock) {
                                if (stateMachine.heartbeatAlive) {
                                    Log.i(TAG, "Render heartbeat stale (${ageMs}ms) -> pausing off-head")
                                    stateMachine.updateLifecycle(heartbeatAlive = false)
                                } else {
                                    false
                                }
                            }
                        if (changed) applyHeadsetActiveTransition()
                    }

                    // 2. Drain lock-free controller UI events from vrMain
                    var hadUiEvent = false
                    while (true) {
                        val ev = NativeBridge.pollNextUiEvent() ?: break
                        hadUiEvent = true
                        handleNativeUiEvent(ev.type, ev.arg)
                    }

                    // 3. Persist any spatial layout changes initiated on vrMain
                    val nativeSeq = NativeBridge.nativeGetSettingsPersistSeq()
                    if (nativeSeq != lastPersistedNativeSeq) {
                        lastPersistedNativeSeq = nativeSeq
                        val merged = NativeBridge.pullSpatialSettingsInto(settings)
                        settings = merged
                        settingsStore.save(merged)
                    }

                    // 4. Refresh HUD bitmap only when visible content changes
                    val nowMs = System.currentTimeMillis()
                    if (hadUiEvent || (nowMs - lastHudRefreshMs) >= 150L) {
                        lastHudRefreshMs = nowMs
                        refreshHudIfDirty(nowMs)
                    }
                }
            }, "SessionWatchdog").apply {
                isDaemon = true
                start()
            }
        watchdogThread = thread
    }

    private fun handleNativeUiEvent(
        type: NativeUiEventType,
        arg: Int,
    ) {
        when (type) {
            NativeUiEventType.HUD_TOGGLED -> Unit
            NativeUiEventType.HUD_SELECTION_CHANGED -> Unit
            NativeUiEventType.HUD_TILE_ACTIVATED -> {
                when (HudTileAction.fromIndex(arg)) {
                    HudTileAction.RECENTER -> recenter()
                    HudTileAction.TRACKING -> setTracking3DoF(null)
                    HudTileAction.SHAPE -> setShape(null)
                    HudTileAction.WORKSPACE -> applyWorkspacePreset(null)
                    HudTileAction.NEXT_DISPLAY -> nextMacDisplay()
                    HudTileAction.CAPTURE_SCALE -> setCaptureScale(null)
                    HudTileAction.BITRATE -> setBitrateMbps(null)
                    HudTileAction.FILTER_MODE -> setLayerFilterMode(null)
                    HudTileAction.AUDIO -> setAudioMode("cycle")
                    HudTileAction.BACKGROUND -> setBackground(null)
                }
            }
            NativeUiEventType.RECENTERED -> showToast(currentStrings().toastRecentered)
            NativeUiEventType.TRACKING_TOGGLED -> {
                val merged = NativeBridge.pullSpatialSettingsInto(settings)
                settings = merged
                settingsStore.save(merged)
                val s = currentStrings()
                showToast(if (arg != 0) s.toastTracking3DoF else s.toastTracking6DoF)
            }
            NativeUiEventType.SHAPE_TOGGLED, NativeUiEventType.LAYOUT_CHANGED -> {
                val merged = NativeBridge.pullSpatialSettingsInto(settings)
                settings = merged
                settingsStore.save(merged)
            }
            NativeUiEventType.NONE -> Unit
        }
    }

    private fun refreshHudIfDirty(nowMs: Long) {
        val trayOpen = NativeBridge.nativeGetHudOpen()
        val selectedIdx = NativeBridge.nativeGetHudSelectedIndex()
        val telemetry: NativeTelemetry = NativeBridge.readTelemetrySnapshot()
        val phase = synchronized(stateLock) { stateMachine.phase }

        // Throttle dynamic telemetry text when tray is closed and no banner is shown
        val roundedVrFps = (telemetry.vrFps * 2f).toInt() / 2f
        val roundedRtt = if (lastRttMs >= 0.0) ((lastRttMs * 2.0).toInt() / 2.0) else -1.0

        val nextState =
            HudPresenter.build(
                nowMs = nowMs,
                trayOpen = trayOpen,
                selectedTileIndex = selectedIdx,
                toastMessage = toastMessage,
                toastExpiresAtMs = toastExpiresAtMs,
                phase = phase,
                settings = settings,
                vrFps = roundedVrFps,
                rttMs = roundedRtt,
                streamWidth = streamWidth,
                streamHeight = streamHeight,
                layerWidth = telemetry.layerWidth,
                layerHeight = telemetry.layerHeight,
                ctrlBatteryPct = telemetry.ctrlBatteryPct,
                strings = currentStrings(),
            )

        if (nextState == lastPublishedHudState) {
            return
        }
        lastPublishedHudState = nextState

        if (!nextState.visible) {
            NativeBridge.nativePublishHudFrame(
                slot = 0,
                visible = false,
                compactMode = true,
            )
            return
        }

        val slot = hudRenderer.renderToNextBuffer(nextState)
        NativeBridge.nativePublishHudFrame(
            slot = slot,
            visible = true,
            compactMode = nextState.compactMode,
        )
    }

    private fun createSillListener(
        dec: HevcDecoder,
        audio: AacEldAudioPlayer,
    ): SillClient.Listener =
        object : SillClient.Listener {
            override fun onConnecting(endpoint: String) {
                synchronized(stateLock) {
                    stateMachine.onConnecting(endpoint)
                }
            }

            override fun onConnected(
                transportName: String,
                endpoint: String,
            ) {
                synchronized(stateLock) {
                    stateMachine.onConnected(transportName, endpoint)
                }
            }

            override fun onDisconnected(
                reason: String,
                willRetry: Boolean,
            ) {
                dec.resetForReconnect()
                audio.resetForReconnect()
                NativeBridge.nativeOnStreamDisconnected()
                synchronized(stateLock) {
                    stateMachine.onDisconnected(reason)
                }
            }

            override fun onRefusedByHost(goodbye: GoodbyeMessage) {
                dec.resetForReconnect()
                audio.resetForReconnect()
                NativeBridge.nativeOnStreamDisconnected()
                synchronized(stateLock) {
                    stateMachine.onRefused(goodbye.reason, goodbye.message)
                }
            }

            override fun onStreamOversized(
                width: Int,
                height: Int,
                autoScalingDown: Boolean,
            ) {
                synchronized(stateLock) {
                    stateMachine.onOversized(width, height, autoScalingDown)
                }
            }

            override fun onHostSettingsChanged(snapshot: HostSettingsSnapshot) {
                if (snapshot.streamWidth in 1..4096 && snapshot.streamHeight in 1..2304) {
                    streamWidth = snapshot.streamWidth
                    streamHeight = snapshot.streamHeight
                    val mbps =
                        if (snapshot.bitrateBps > 0) {
                            snapshot.bitrateBps / 1_000_000
                        } else {
                            settings.preferredBitrateMbps
                        }
                    synchronized(stateLock) {
                        stateMachine.onVideoStreaming(snapshot.streamWidth, snapshot.streamHeight, mbps)
                    }
                }
            }

            override fun onWindowListChanged(snapshot: WindowListSnapshot) = Unit

            override fun onParameterSets(params: ParameterSetsData) {
                dec.onParameterSets(params)
            }

            override fun onVideoFrame(
                frame: PooledEncodedFrame,
                hostTimestampSec: Double,
            ) {
                dec.submitFrame(frame)
                maybeLogStreamStats(dec)
            }

            override fun onMacPointer(event: MacPointerEvent) {
                NativeBridge.nativeOnMacPointer(event.inside, event.x, event.y)
            }

            override fun onRttMeasured(rttMs: Double) {
                lastRttMs = rttMs
            }

            override fun onAudioFormat(format: AudioFormatData) {
                audio.onFormat(format)
            }

            override fun onAudioPackets(packets: AudioPacketsData) {
                audio.onPackets(packets)
            }
        }

    private fun maybeLogStreamStats(dec: HevcDecoder) {
        val now = System.currentTimeMillis()
        val prev = lastStreamStatsLogMs.get()
        if (now - prev < 2000L) return
        if (!lastStreamStatsLogMs.compareAndSet(prev, now)) return
        val rx = dec.receivedFrames.getAndSet(0)
        val dx = dec.decodedFrames.getAndSet(0)
        val dropOut = dec.droppedOutputFrames.getAndSet(0)
        val dropIn = dec.droppedInputFrames.getAndSet(0)
        val decLatMs = dec.lastDecodeLatencyUs.get() / 1000.0
        val secs = if (prev == 0L) 2.0 else (now - prev) / 1000.0
        val decFps = dx / secs
        recentDecodedFps.set(decFps.toInt())
        Log.i(
            TAG,
            String.format(
                Locale.US,
                "STREAM rx=%.1ffps dec=%.1ffps drop=%d(in=%d) decLat=%.2fms rtt=%.2fms pool=%d",
                rx / secs,
                decFps,
                dropOut,
                dropIn,
                decLatMs,
                lastRttMs,
                framePool.pooledCount(),
            ),
        )
    }
}
