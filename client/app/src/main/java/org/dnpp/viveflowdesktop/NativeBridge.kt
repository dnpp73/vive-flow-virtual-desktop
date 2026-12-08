package org.dnpp.viveflowdesktop

import org.dnpp.viveflowdesktop.config.AppSettings
import org.dnpp.viveflowdesktop.config.BackgroundPresetId
import org.dnpp.viveflowdesktop.config.LayerFilterModeId
import java.nio.ByteBuffer

data class NativeTelemetry(
    val vrFps: Float = 0f,
    val maxDtMs: Float = 0f,
    val maxWorkMs: Float = 0f,
    val videoUpdateFps: Float = 0f,
    val miss75Count: Int = 0,
    val skippedBlits: Int = 0,
    val layerWidth: Int = 0,
    val layerHeight: Int = 0,
    val hmdBatteryPct: Int = -1,
    val ctrlBatteryPct: Int = -1,
    val controllerConnected: Boolean = false,
    val vsyncProtectActive: Boolean = false,
    val hasVideo: Boolean = false,
)

enum class NativeUiEventType(
    val code: Int,
) {
    NONE(0),
    HUD_TOGGLED(1),
    HUD_SELECTION_CHANGED(2),
    HUD_TILE_ACTIVATED(3),
    RECENTERED(4),
    TRACKING_TOGGLED(5),
    SHAPE_TOGGLED(6),
    LAYOUT_CHANGED(7),
    ;

    companion object {
        fun fromCode(code: Int): NativeUiEventType = entries.firstOrNull { it.code == code } ?: NONE
    }
}

data class NativeUiEvent(
    val type: NativeUiEventType,
    val arg: Int,
)

/**
 * Single typed JNI boundary to `libviveflowdesktop.so`.
 */
@KeepForJni
object NativeBridge {
    init {
        System.loadLibrary("viveflowdesktop")
    }

    @KeepForJni
    interface Callbacks {
        @KeepForJni
        fun onGlReady(oesTexId: Int)

        @KeepForJni
        fun updateVideoTexture(outMatrix: FloatArray): Boolean

        @KeepForJni
        fun onHeadsetActiveChanged(active: Boolean)
    }

    private val spatialFloatBuf = FloatArray(3)
    private val spatialIntBuf = IntArray(5)
    private val telemetryFloatBuf = FloatArray(4)
    private val telemetryIntBuf = IntArray(9)

    @KeepForJni
    external fun nativeInit(callbackHost: Callbacks)

    @KeepForJni
    external fun nativeShutdown()

    @KeepForJni
    external fun nativeRegisterHudBuffers(
        buf0: ByteBuffer,
        buf1: ByteBuffer,
        width: Int,
        height: Int,
    )

    @KeepForJni
    external fun nativePublishHudFrame(
        slot: Int,
        visible: Boolean,
        compactMode: Boolean,
    )

    @KeepForJni
    external fun nativeApplySpatialSettings(
        dist: Float,
        width: Float,
        radius: Float,
        useCylinder: Boolean,
        bgPreset: Int,
        use3DoF: Boolean,
        filterMode: Int,
        directTouchpadResize: Boolean,
    )

    @KeepForJni
    external fun nativeApplyWorkspacePreset(preset: Int)

    @KeepForJni
    external fun nativeOnFrameAvailable()

    @KeepForJni
    external fun nativeOnVideoSizeChanged(
        width: Int,
        height: Int,
    )

    @KeepForJni
    external fun nativeOnStreamDisconnected()

    @KeepForJni
    external fun nativeOnMacPointer(
        inside: Boolean,
        x: Float,
        y: Float,
    )

    @KeepForJni
    external fun nativeRecenter()

    @KeepForJni
    external fun nativeSetHudOpen(open: Boolean)

    @KeepForJni
    external fun nativeGetHudOpen(): Boolean

    @KeepForJni
    external fun nativeGetHudSelectedIndex(): Int

    @KeepForJni
    external fun nativePollUiEvent(): Long

    @KeepForJni
    external fun nativeGetLastRenderAgeMs(): Long

    @KeepForJni
    external fun nativeGetSettingsPersistSeq(): Int

    @KeepForJni
    external fun nativeReadSpatialSettings(
        outFloats: FloatArray,
        outInts: IntArray,
    )

    @KeepForJni
    external fun nativeReadTelemetry(
        outFloats: FloatArray,
        outInts: IntArray,
    )

    @KeepForJni
    external fun nativeLogStatus()

    fun pushSettingsToNative(s: AppSettings) {
        nativeApplySpatialSettings(
            dist = s.distanceMeters,
            width = s.widthMeters,
            radius = s.cylinderRadius,
            useCylinder = s.useCylinder,
            bgPreset = s.bgPreset.code,
            use3DoF = s.use3DoF,
            filterMode = s.layerFilterMode.code,
            directTouchpadResize = s.directTouchpadResize,
        )
    }

    @Synchronized
    fun pullSpatialSettingsInto(base: AppSettings): AppSettings {
        nativeReadSpatialSettings(spatialFloatBuf, spatialIntBuf)
        return base
            .copy(
                distanceMeters = spatialFloatBuf[0],
                widthMeters = spatialFloatBuf[1],
                cylinderRadius = spatialFloatBuf[2],
                useCylinder = spatialIntBuf[0] != 0,
                bgPreset = BackgroundPresetId.fromCode(spatialIntBuf[1]),
                use3DoF = spatialIntBuf[2] != 0,
                layerFilterMode = LayerFilterModeId.fromCode(spatialIntBuf[3]),
                directTouchpadResize = spatialIntBuf[4] != 0,
            ).validated()
    }

    @Synchronized
    fun readTelemetrySnapshot(): NativeTelemetry {
        nativeReadTelemetry(telemetryFloatBuf, telemetryIntBuf)
        return NativeTelemetry(
            vrFps = telemetryFloatBuf[0],
            maxDtMs = telemetryFloatBuf[1],
            maxWorkMs = telemetryFloatBuf[2],
            videoUpdateFps = telemetryFloatBuf[3],
            miss75Count = telemetryIntBuf[0],
            skippedBlits = telemetryIntBuf[1],
            layerWidth = telemetryIntBuf[2],
            layerHeight = telemetryIntBuf[3],
            hmdBatteryPct = telemetryIntBuf[4],
            ctrlBatteryPct = telemetryIntBuf[5],
            controllerConnected = telemetryIntBuf[6] != 0,
            vsyncProtectActive = telemetryIntBuf[7] != 0,
            hasVideo = telemetryIntBuf[8] != 0,
        )
    }

    fun pollNextUiEvent(): NativeUiEvent? {
        val packed = nativePollUiEvent()
        if (packed == 0L) return null
        val typeCode = ((packed ushr 32) and 0xFFL).toInt()
        val arg = (packed and 0xFFFFFFFFL).toInt()
        return NativeUiEvent(NativeUiEventType.fromCode(typeCode), arg)
    }
}
