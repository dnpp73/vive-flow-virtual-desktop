package org.dnpp.viveflowdesktop.session

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.util.Log
import org.dnpp.viveflowdesktop.config.BackgroundPresetId
import org.dnpp.viveflowdesktop.config.LayerFilterModeId
import org.dnpp.viveflowdesktop.config.WorkspacePresetId
import org.dnpp.viveflowdesktop.ui.UiLanguage
import java.util.Locale

/**
 * Isolates optional `adb shell am broadcast` developer/automation commands (`scripts/control-flow.sh`
 * and `scripts/bench-flow.sh`) cleanly outside `MainActivity`.
 */
class DebugBroadcastController(
    private val coordinator: SessionCoordinator,
) {
    companion object {
        private const val TAG = "ViveFlowDesktop"

        const val ACTION_RECENTER = "org.dnpp.viveflowdesktop.ACTION_RECENTER"
        const val ACTION_TOGGLE_SHAPE = "org.dnpp.viveflowdesktop.ACTION_TOGGLE_SHAPE"
        const val ACTION_SET_SHAPE = "org.dnpp.viveflowdesktop.ACTION_SET_SHAPE"
        const val ACTION_NEXT_DISPLAY = "org.dnpp.viveflowdesktop.ACTION_NEXT_DISPLAY"
        const val ACTION_SET_LAYOUT = "org.dnpp.viveflowdesktop.ACTION_SET_LAYOUT"
        const val ACTION_SET_PRESET = "org.dnpp.viveflowdesktop.ACTION_SET_PRESET"
        const val ACTION_SET_SCALE = "org.dnpp.viveflowdesktop.ACTION_SET_SCALE"
        const val ACTION_SET_BITRATE = "org.dnpp.viveflowdesktop.ACTION_SET_BITRATE"
        const val ACTION_SET_AUDIO = "org.dnpp.viveflowdesktop.ACTION_SET_AUDIO"
        const val ACTION_SET_RES = "org.dnpp.viveflowdesktop.ACTION_SET_RES"
        const val ACTION_SET_FILTER = "org.dnpp.viveflowdesktop.ACTION_SET_FILTER"
        const val ACTION_SET_BG = "org.dnpp.viveflowdesktop.ACTION_SET_BG"
        const val ACTION_SET_TRACKING = "org.dnpp.viveflowdesktop.ACTION_SET_TRACKING"
        const val ACTION_SET_HUD = "org.dnpp.viveflowdesktop.ACTION_SET_HUD"
        const val ACTION_SET_DIRECT_PAD = "org.dnpp.viveflowdesktop.ACTION_SET_DIRECT_PAD"
        const val ACTION_SET_LANG = "org.dnpp.viveflowdesktop.ACTION_SET_LANG"
        const val ACTION_RESET = "org.dnpp.viveflowdesktop.ACTION_RESET"
        const val ACTION_STATUS = "org.dnpp.viveflowdesktop.ACTION_STATUS"
    }

    private var registered = false

    private val receiver =
        object : BroadcastReceiver() {
            override fun onReceive(
                context: Context,
                intent: Intent,
            ) {
                val action = intent.action ?: return
                Log.i(TAG, "Broadcast received: $action")
                when (action) {
                    ACTION_RECENTER -> coordinator.recenter()
                    ACTION_TOGGLE_SHAPE -> coordinator.setShape(null)
                    ACTION_SET_SHAPE -> {
                        when (intent.getStringExtra("mode")?.lowercase(Locale.US)) {
                            "quad", "flat" -> coordinator.setShape(false)
                            "cylinder", "curved", "curve" -> coordinator.setShape(true)
                            else -> coordinator.setShape(null)
                        }
                    }
                    ACTION_NEXT_DISPLAY -> coordinator.nextMacDisplay()
                    ACTION_SET_LAYOUT -> {
                        val dist = intent.getFloatExtra("dist", -1f)
                        val width = intent.getFloatExtra("width", -1f)
                        val radius = intent.getFloatExtra("radius", -1f)
                        coordinator.setLayout(dist, width, radius)
                    }
                    ACTION_SET_PRESET -> {
                        val preset =
                            when (intent.getStringExtra("name")?.lowercase(Locale.US)) {
                                "reading", "0" -> WorkspacePresetId.READING
                                "balanced", "1" -> WorkspacePresetId.BALANCED
                                "wide", "2" -> WorkspacePresetId.WIDE
                                else -> null
                            }
                        coordinator.applyWorkspacePreset(preset)
                    }
                    ACTION_SET_SCALE -> {
                        val scale = intent.getIntExtra("scale", 2)
                        coordinator.setCaptureScale(scale)
                    }
                    ACTION_SET_BITRATE -> {
                        val str = intent.getStringExtra("mbps")?.lowercase(Locale.US)
                        val mbps =
                            when (str) {
                                "low" -> 4
                                "efficient" -> 8
                                "balanced" -> 15
                                "high" -> 25
                                "pro" -> 40
                                "ultra" -> 80
                                "extreme" -> 150
                                "next", "cycle" -> null
                                else -> str?.toIntOrNull() ?: intent.getIntExtra("mbps", 40)
                            }
                        coordinator.setBitrateMbps(mbps)
                    }
                    ACTION_SET_AUDIO -> {
                        val mode = intent.getStringExtra("mode") ?: "toggle"
                        coordinator.setAudioMode(mode)
                    }
                    ACTION_SET_RES -> {
                        val w = intent.getIntExtra("width", 0)
                        val mode =
                            if (w <= 0) {
                                LayerFilterModeId.ADAPTIVE_PREFILTER
                            } else {
                                LayerFilterModeId.fromWidth(w)
                            }
                        coordinator.setLayerFilterMode(mode)
                    }
                    ACTION_SET_FILTER -> {
                        val mode =
                            when (intent.getStringExtra("mode")?.lowercase(Locale.US)) {
                                "auto", "adaptive", "rgss", "0" -> LayerFilterModeId.ADAPTIVE_PREFILTER
                                "2560", "1" -> LayerFilterModeId.FIXED_2560
                                "2048", "2" -> LayerFilterModeId.FIXED_2048
                                "1600", "3" -> LayerFilterModeId.FIXED_1600
                                else -> null
                            }
                        coordinator.setLayerFilterMode(mode)
                    }
                    ACTION_SET_BG -> {
                        val preset =
                            when (intent.getStringExtra("preset")?.lowercase(Locale.US)) {
                                "dark", "horizon-dark", "horizon", "0" -> BackgroundPresetId.HORIZON_DARK
                                "twilight", "horizon-twilight", "dusk", "1" ->
                                    BackgroundPresetId.HORIZON_TWILIGHT
                                "black", "pitch-black", "off", "2" -> BackgroundPresetId.PITCH_BLACK
                                else -> null
                            }
                        coordinator.setBackground(preset)
                    }
                    ACTION_SET_TRACKING -> {
                        val use3DoF =
                            when (intent.getStringExtra("mode")?.lowercase(Locale.US)) {
                                "6dof", "6" -> false
                                "3dof", "3", "seated" -> true
                                else -> null
                            }
                        coordinator.setTracking3DoF(use3DoF)
                    }
                    ACTION_SET_HUD -> {
                        when (intent.getStringExtra("mode")?.lowercase(Locale.US)) {
                            "open", "on", "show", "1" -> coordinator.setHudOpen(true)
                            "close", "off", "hide", "0" -> coordinator.setHudOpen(false)
                            else -> coordinator.toggleHudOpen()
                        }
                    }
                    ACTION_SET_DIRECT_PAD -> {
                        val enabled =
                            when (intent.getStringExtra("mode")?.lowercase(Locale.US)) {
                                "on", "true", "1" -> true
                                "off", "false", "0" -> false
                                else -> null
                            }
                        coordinator.setDirectTouchpadResize(enabled)
                    }
                    ACTION_SET_LANG -> {
                        val tag = intent.getStringExtra("lang")
                        coordinator.setUiLanguage(UiLanguage.fromTag(tag))
                    }
                    ACTION_RESET -> coordinator.resetSettings()
                    ACTION_STATUS -> coordinator.logStatus()
                }
            }
        }

    @SuppressLint("UnspecifiedRegisterReceiverFlag")
    fun register(context: Context) {
        if (registered) return
        val filter =
            IntentFilter().apply {
                addAction(ACTION_RECENTER)
                addAction(ACTION_TOGGLE_SHAPE)
                addAction(ACTION_SET_SHAPE)
                addAction(ACTION_NEXT_DISPLAY)
                addAction(ACTION_SET_LAYOUT)
                addAction(ACTION_SET_PRESET)
                addAction(ACTION_SET_SCALE)
                addAction(ACTION_SET_BITRATE)
                addAction(ACTION_SET_AUDIO)
                addAction(ACTION_SET_RES)
                addAction(ACTION_SET_FILTER)
                addAction(ACTION_SET_BG)
                addAction(ACTION_SET_TRACKING)
                addAction(ACTION_SET_HUD)
                addAction(ACTION_SET_DIRECT_PAD)
                addAction(ACTION_SET_LANG)
                addAction(ACTION_RESET)
                addAction(ACTION_STATUS)
            }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
        } else {
            context.registerReceiver(receiver, filter)
        }
        registered = true
    }

    fun unregister(context: Context) {
        if (!registered) return
        try {
            context.unregisterReceiver(receiver)
        } catch (_: IllegalArgumentException) {
        }
        registered = false
    }
}
