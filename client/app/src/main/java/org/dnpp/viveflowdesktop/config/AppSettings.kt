package org.dnpp.viveflowdesktop.config

enum class BackgroundPresetId(
    val code: Int,
    val label: String,
) {
    HORIZON_DARK(0, "Horizon Dark"),
    HORIZON_TWILIGHT(1, "Twilight"),
    PITCH_BLACK(2, "Pitch Black"),
    ;

    fun next(): BackgroundPresetId = fromCode((code + 1) % entries.size)

    companion object {
        fun fromCode(code: Int): BackgroundPresetId = entries.firstOrNull { it.code == code } ?: HORIZON_DARK
    }
}

enum class LayerFilterModeId(
    val code: Int,
    val label: String,
) {
    ADAPTIVE_PREFILTER(0, "Auto RGSS"),
    FIXED_2560(1, "2560px"),
    FIXED_2048(2, "2048px"),
    FIXED_1600(3, "1600px"),
    ;

    fun next(): LayerFilterModeId = fromCode((code + 1) % entries.size)

    companion object {
        fun fromCode(code: Int): LayerFilterModeId = entries.firstOrNull { it.code == code } ?: ADAPTIVE_PREFILTER

        fun fromWidth(maxWidth: Int): LayerFilterModeId =
            when {
                maxWidth <= 1700 -> FIXED_1600
                maxWidth <= 2200 -> FIXED_2048
                else -> FIXED_2560
            }
    }
}

enum class WorkspacePresetId(
    val code: Int,
    val label: String,
    val distanceMeters: Float,
    val widthMeters: Float,
    val cylinderRadius: Float,
    val useCylinder: Boolean,
) {
    READING(0, "Reading", 1.30f, 1.50f, 1.80f, false),
    BALANCED(1, "Balanced", 1.50f, 1.80f, 1.80f, true),
    WIDE(2, "Wide", 1.40f, 2.20f, 1.65f, true),
    ;

    fun next(): WorkspacePresetId = fromCode((code + 1) % entries.size)

    companion object {
        fun fromCode(code: Int): WorkspacePresetId = entries.firstOrNull { it.code == code } ?: BALANCED
    }
}

/**
 * Immutable, range-validated user settings covering spatial layout, filtering, bitrate, and audio.
 */
data class AppSettings(
    val distanceMeters: Float = DEFAULT_DISTANCE_METERS,
    val widthMeters: Float = DEFAULT_WIDTH_METERS,
    val cylinderRadius: Float = DEFAULT_CYLINDER_RADIUS,
    val useCylinder: Boolean = false,
    val bgPreset: BackgroundPresetId = BackgroundPresetId.HORIZON_DARK,
    val use3DoF: Boolean = false,
    val layerFilterMode: LayerFilterModeId = LayerFilterModeId.ADAPTIVE_PREFILTER,
    val directTouchpadResize: Boolean = false,
    val workspacePresetIndex: WorkspacePresetId = WorkspacePresetId.READING,
    val preferredBitrateMbps: Int = DEFAULT_BITRATE_MBPS,
    val preferredCaptureScale: Int = DEFAULT_CAPTURE_SCALE,
    val sendMacAudio: Boolean = true,
    val localAudioMuted: Boolean = false,
) {
    fun validated(): AppSettings =
        copy(
            distanceMeters =
                distanceMeters
                    .takeIf { it.isFinite() }
                    ?.coerceIn(MIN_DISTANCE_METERS, MAX_DISTANCE_METERS)
                    ?: DEFAULT_DISTANCE_METERS,
            widthMeters =
                widthMeters
                    .takeIf { it.isFinite() }
                    ?.coerceIn(MIN_WIDTH_METERS, MAX_WIDTH_METERS)
                    ?: DEFAULT_WIDTH_METERS,
            cylinderRadius =
                cylinderRadius
                    .takeIf { it.isFinite() }
                    ?.coerceIn(MIN_CYLINDER_RADIUS, MAX_CYLINDER_RADIUS)
                    ?: DEFAULT_CYLINDER_RADIUS,
            preferredBitrateMbps = snapHudBitrateMbps(preferredBitrateMbps),
            preferredCaptureScale = preferredCaptureScale.coerceIn(1, 2),
        )

    fun withWorkspacePreset(preset: WorkspacePresetId): AppSettings =
        copy(
            distanceMeters = preset.distanceMeters,
            widthMeters = preset.widthMeters,
            cylinderRadius = preset.cylinderRadius,
            useCylinder = preset.useCylinder,
            workspacePresetIndex = preset,
        ).validated()

    companion object {
        const val MIN_DISTANCE_METERS = 0.70f
        const val MAX_DISTANCE_METERS = 3.80f
        const val MIN_WIDTH_METERS = 0.80f
        const val MAX_WIDTH_METERS = 3.80f
        const val MIN_CYLINDER_RADIUS = 1.00f
        const val MAX_CYLINDER_RADIUS = 4.50f

        const val DEFAULT_DISTANCE_METERS = 1.50f
        const val DEFAULT_WIDTH_METERS = 1.60f
        const val DEFAULT_CYLINDER_RADIUS = 1.80f
        const val DEFAULT_BITRATE_MBPS = 40
        const val DEFAULT_CAPTURE_SCALE = 2

        val ALL_BITRATE_MBPS = intArrayOf(4, 8, 15, 25, 40, 80, 150)
        val HUD_BITRATE_CYCLE_MBPS = intArrayOf(15, 25, 40, 80)

        fun snapHudBitrateMbps(mbps: Int): Int =
            ALL_BITRATE_MBPS.minByOrNull { kotlin.math.abs(it - mbps) } ?: DEFAULT_BITRATE_MBPS

        fun nextHudBitrateMbps(currentMbps: Int): Int {
            val idx = HUD_BITRATE_CYCLE_MBPS.indexOfFirst { it >= currentMbps }
            return if (idx < 0 || idx + 1 >= HUD_BITRATE_CYCLE_MBPS.size) {
                HUD_BITRATE_CYCLE_MBPS[0]
            } else if (HUD_BITRATE_CYCLE_MBPS[idx] == currentMbps) {
                HUD_BITRATE_CYCLE_MBPS[(idx + 1) % HUD_BITRATE_CYCLE_MBPS.size]
            } else {
                HUD_BITRATE_CYCLE_MBPS[idx]
            }
        }
    }
}
