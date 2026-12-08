package org.dnpp.viveflowdesktop.ui

import org.dnpp.viveflowdesktop.config.AppSettings
import org.dnpp.viveflowdesktop.session.SessionPhase
import java.util.Locale

enum class HudTileAction(
    val index: Int,
) {
    RECENTER(0),
    TRACKING(1),
    SHAPE(2),
    WORKSPACE(3),
    NEXT_DISPLAY(4),
    CAPTURE_SCALE(5),
    BITRATE(6),
    FILTER_MODE(7),
    AUDIO(8),
    BACKGROUND(9),
    ;

    companion object {
        fun fromIndex(index: Int): HudTileAction = entries.firstOrNull { it.index == index } ?: RECENTER
    }
}

data class HudTileView(
    val action: HudTileAction,
    val title: String,
    val valueText: String,
    val highlighted: Boolean,
    val activeAccent: Boolean,
)

data class HudRenderState(
    val visible: Boolean,
    val compactMode: Boolean,
    val headerText: String,
    val controlHintText: String,
    val statusBannerTitle: String?,
    val statusBannerSub: String?,
    val toastText: String?,
    val tiles: List<HudTileView>,
)

/**
 * Pure Kotlin presentation builder for the in-FBO VR HUD:
 *  1. Full Quick Settings Tray (2x5 tiles + telemetry header) when opened via Menu button.
 *  2. Micro-Toast pill (2.2s auto-dismiss) on discrete actions.
 *  3. Connection Status Card when waiting for USB/Mac stream or recovering from errors.
 */
object HudPresenter {
    const val TOAST_DURATION_MS = 2_200L

    fun build(
        nowMs: Long,
        trayOpen: Boolean,
        selectedTileIndex: Int,
        toastMessage: String?,
        toastExpiresAtMs: Long,
        phase: SessionPhase,
        settings: AppSettings,
        vrFps: Float,
        rttMs: Double,
        streamWidth: Int,
        streamHeight: Int,
        layerWidth: Int,
        layerHeight: Int,
        ctrlBatteryPct: Int,
        strings: UiStrings = UiStrings.forLocale(),
    ): HudRenderState {
        val activeToast =
            if (toastMessage != null && nowMs < toastExpiresAtMs) {
                toastMessage
            } else {
                null
            }

        val statusCard = buildConnectionBanner(phase, strings)
        val header =
            buildHeaderLine(
                phase = phase,
                vrFps = vrFps,
                rttMs = rttMs,
                streamWidth = streamWidth,
                streamHeight = streamHeight,
                layerWidth = layerWidth,
                layerHeight = layerHeight,
                bitrateMbps = settings.preferredBitrateMbps,
                ctrlBatteryPct = ctrlBatteryPct,
                strings = strings,
            )

        if (trayOpen) {
            val clampedIdx = selectedTileIndex.coerceIn(0, HudTileAction.entries.size - 1)
            val tiles =
                HudTileAction.entries.map { action ->
                    val (valText, accent) = describeTileValue(action, settings, strings)
                    HudTileView(
                        action = action,
                        title = strings.tileTitle(action),
                        valueText = valText,
                        highlighted = (action.index == clampedIdx),
                        activeAccent = accent,
                    )
                }
            return HudRenderState(
                visible = true,
                compactMode = false,
                headerText = header,
                controlHintText = strings.trayControlHint,
                statusBannerTitle = statusCard?.first,
                statusBannerSub = statusCard?.second,
                toastText = activeToast,
                tiles = tiles,
            )
        }

        if (activeToast != null || statusCard != null) {
            return HudRenderState(
                visible = true,
                compactMode = true,
                headerText = header,
                controlHintText = strings.trayControlHint,
                statusBannerTitle = statusCard?.first,
                statusBannerSub = statusCard?.second,
                toastText = activeToast,
                tiles = emptyList(),
            )
        }

        return HudRenderState(
            visible = false,
            compactMode = true,
            headerText = "",
            controlHintText = "",
            statusBannerTitle = null,
            statusBannerSub = null,
            toastText = null,
            tiles = emptyList(),
        )
    }

    private fun describeTileValue(
        action: HudTileAction,
        s: AppSettings,
        strings: UiStrings,
    ): Pair<String, Boolean> =
        when (action) {
            HudTileAction.RECENTER ->
                String.format(Locale.US, "%.1fm / %.1fm", s.distanceMeters, s.widthMeters) to false
            HudTileAction.TRACKING ->
                if (s.use3DoF) strings.valueTracking3DoF to true else strings.valueTracking6DoF to false
            HudTileAction.SHAPE ->
                if (s.useCylinder) strings.valueShapeCylinder to true else strings.valueShapeQuad to false
            HudTileAction.WORKSPACE ->
                s.workspacePresetIndex.label to true
            HudTileAction.NEXT_DISPLAY ->
                strings.valueNextDisplay to false
            HudTileAction.CAPTURE_SCALE ->
                if (s.preferredCaptureScale >= 2) {
                    strings.valueScaleRetina to true
                } else {
                    strings.valueScaleStandard to false
                }
            HudTileAction.BITRATE ->
                "${s.preferredBitrateMbps} Mbps" to (s.preferredBitrateMbps == 40)
            HudTileAction.FILTER_MODE ->
                s.layerFilterMode.label to (s.layerFilterMode.code == 0)
            HudTileAction.AUDIO ->
                when {
                    !s.sendMacAudio -> strings.valueAudioHostOff to false
                    s.localAudioMuted -> strings.valueAudioMuted to false
                    else -> strings.valueAudioOn to true
                }
            HudTileAction.BACKGROUND ->
                s.bgPreset.label to false
        }

    private fun buildConnectionBanner(
        phase: SessionPhase,
        strings: UiStrings,
    ): Pair<String, String>? =
        when (phase) {
            is SessionPhase.Streaming, is SessionPhase.PausedOffHead -> null
            is SessionPhase.Idle, is SessionPhase.Connecting ->
                strings.bannerWaitingTitle to strings.bannerWaitingSub
            is SessionPhase.Handshaking ->
                strings.bannerHandshakingTitle(phase.endpoint) to strings.bannerHandshakingSub
            is SessionPhase.Reconnecting ->
                strings.bannerReconnectingTitle to strings.bannerReconnectingSub(phase.reason)
            is SessionPhase.OversizedStream ->
                strings.bannerOversizedTitle(phase.width, phase.height) to
                    if (phase.autoAdjusting) {
                        strings.bannerOversizedAutoSub
                    } else {
                        strings.bannerOversizedManualSub
                    }
            is SessionPhase.RefusedByHost ->
                strings.bannerRefusedTitle(phase.reason) to
                    phase.message.ifEmpty { strings.bannerRefusedDefaultSub }
        }

    private fun buildHeaderLine(
        phase: SessionPhase,
        vrFps: Float,
        rttMs: Double,
        streamWidth: Int,
        streamHeight: Int,
        layerWidth: Int,
        layerHeight: Int,
        bitrateMbps: Int,
        ctrlBatteryPct: Int,
        strings: UiStrings,
    ): String {
        val parts = ArrayList<String>(6)
        when (phase) {
            is SessionPhase.Streaming -> parts.add(phase.transport)
            is SessionPhase.Handshaking -> parts.add("${phase.transport}...")
            else -> parts.add(strings.headerIdle)
        }
        if (streamWidth > 0 && streamHeight > 0) {
            parts.add("$streamWidth×$streamHeight → $layerWidth×$layerHeight")
        }
        parts.add("${bitrateMbps}Mbps")
        if (vrFps > 1f) {
            parts.add(String.format(Locale.US, "VR %.1fHz", vrFps))
        }
        if (rttMs >= 0.0) {
            parts.add(String.format(Locale.US, "RTT %.1fms", rttMs))
        }
        if (ctrlBatteryPct >= 0) {
            parts.add("Ctrl $ctrlBatteryPct%")
        }
        return parts.joinToString("  •  ")
    }
}
