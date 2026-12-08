package org.dnpp.viveflowdesktop.config

import android.content.SharedPreferences

/**
 * Minimal key-value storage abstraction so SettingsStore runs identically over Android
 * SharedPreferences in production and InMemoryKeyValueBackend in pure JVM unit tests.
 */
interface KeyValueBackend {
    fun getInt(
        key: String,
        defaultValue: Int,
    ): Int

    fun getFloat(
        key: String,
        defaultValue: Float,
    ): Float

    fun getBoolean(
        key: String,
        defaultValue: Boolean,
    ): Boolean

    fun edit(block: Editor.() -> Unit)

    interface Editor {
        fun putInt(
            key: String,
            value: Int,
        )

        fun putFloat(
            key: String,
            value: Float,
        )

        fun putBoolean(
            key: String,
            value: Boolean,
        )

        fun clear()
    }
}

class InMemoryKeyValueBackend : KeyValueBackend {
    private val map = HashMap<String, Any>()

    override fun getInt(
        key: String,
        defaultValue: Int,
    ): Int = map[key] as? Int ?: defaultValue

    override fun getFloat(
        key: String,
        defaultValue: Float,
    ): Float = map[key] as? Float ?: defaultValue

    override fun getBoolean(
        key: String,
        defaultValue: Boolean,
    ): Boolean = map[key] as? Boolean ?: defaultValue

    override fun edit(block: KeyValueBackend.Editor.() -> Unit) {
        val editor =
            object : KeyValueBackend.Editor {
                override fun putInt(
                    key: String,
                    value: Int,
                ) {
                    map[key] = value
                }

                override fun putFloat(
                    key: String,
                    value: Float,
                ) {
                    map[key] = value
                }

                override fun putBoolean(
                    key: String,
                    value: Boolean,
                ) {
                    map[key] = value
                }

                override fun clear() {
                    map.clear()
                }
            }
        editor.block()
    }
}

class SharedPreferencesBackend(
    private val prefs: SharedPreferences,
) : KeyValueBackend {
    override fun getInt(
        key: String,
        defaultValue: Int,
    ): Int = prefs.getInt(key, defaultValue)

    override fun getFloat(
        key: String,
        defaultValue: Float,
    ): Float = prefs.getFloat(key, defaultValue)

    override fun getBoolean(
        key: String,
        defaultValue: Boolean,
    ): Boolean = prefs.getBoolean(key, defaultValue)

    override fun edit(block: KeyValueBackend.Editor.() -> Unit) {
        val spEditor = prefs.edit()
        val adapter =
            object : KeyValueBackend.Editor {
                override fun putInt(
                    key: String,
                    value: Int,
                ) {
                    spEditor.putInt(key, value)
                }

                override fun putFloat(
                    key: String,
                    value: Float,
                ) {
                    spEditor.putFloat(key, value)
                }

                override fun putBoolean(
                    key: String,
                    value: Boolean,
                ) {
                    spEditor.putBoolean(key, value)
                }

                override fun clear() {
                    spEditor.clear()
                }
            }
        adapter.block()
        spEditor.apply()
    }
}

class SettingsStore(
    private val backend: KeyValueBackend,
) {
    companion object {
        const val PREFS_NAME = "viveflow_desktop_prefs"
        private const val SCHEMA_VERSION = 2

        private const val KEY_SCHEMA = "schemaVersion"
        private const val KEY_DIST = "dist"
        private const val KEY_WIDTH = "width"
        private const val KEY_RADIUS = "radius"
        private const val KEY_USE_CYLINDER = "useCylinder"
        private const val KEY_BG_PRESET = "bgPreset"
        private const val KEY_USE_3DOF = "use3DoF"
        private const val KEY_FILTER_MODE = "layerFilterMode"
        private const val KEY_DIRECT_PAD_RESIZE = "directTouchpadResize"
        private const val KEY_WORKSPACE_PRESET = "workspacePreset"
        private const val KEY_BITRATE_MBPS = "preferredBitrateMbps"
        private const val KEY_CAPTURE_SCALE = "preferredCaptureScale"
        private const val KEY_SEND_MAC_AUDIO = "sendMacAudio"
        private const val KEY_LOCAL_AUDIO_MUTED = "localAudioMuted"
    }

    fun load(): AppSettings {
        val defaults = AppSettings()
        return AppSettings(
            distanceMeters = backend.getFloat(KEY_DIST, defaults.distanceMeters),
            widthMeters = backend.getFloat(KEY_WIDTH, defaults.widthMeters),
            cylinderRadius = backend.getFloat(KEY_RADIUS, defaults.cylinderRadius),
            useCylinder = backend.getBoolean(KEY_USE_CYLINDER, defaults.useCylinder),
            bgPreset =
                BackgroundPresetId.fromCode(
                    backend.getInt(KEY_BG_PRESET, defaults.bgPreset.code),
                ),
            use3DoF = backend.getBoolean(KEY_USE_3DOF, defaults.use3DoF),
            layerFilterMode =
                LayerFilterModeId.fromCode(
                    backend.getInt(KEY_FILTER_MODE, defaults.layerFilterMode.code),
                ),
            directTouchpadResize =
                backend.getBoolean(
                    KEY_DIRECT_PAD_RESIZE,
                    defaults.directTouchpadResize,
                ),
            workspacePresetIndex =
                WorkspacePresetId.fromCode(
                    backend.getInt(KEY_WORKSPACE_PRESET, defaults.workspacePresetIndex.code),
                ),
            preferredBitrateMbps = backend.getInt(KEY_BITRATE_MBPS, defaults.preferredBitrateMbps),
            preferredCaptureScale =
                backend.getInt(
                    KEY_CAPTURE_SCALE,
                    defaults.preferredCaptureScale,
                ),
            sendMacAudio = backend.getBoolean(KEY_SEND_MAC_AUDIO, defaults.sendMacAudio),
            localAudioMuted = backend.getBoolean(KEY_LOCAL_AUDIO_MUTED, defaults.localAudioMuted),
        ).validated()
    }

    fun save(settings: AppSettings) {
        val s = settings.validated()
        backend.edit {
            putInt(KEY_SCHEMA, SCHEMA_VERSION)
            putFloat(KEY_DIST, s.distanceMeters)
            putFloat(KEY_WIDTH, s.widthMeters)
            putFloat(KEY_RADIUS, s.cylinderRadius)
            putBoolean(KEY_USE_CYLINDER, s.useCylinder)
            putInt(KEY_BG_PRESET, s.bgPreset.code)
            putBoolean(KEY_USE_3DOF, s.use3DoF)
            putInt(KEY_FILTER_MODE, s.layerFilterMode.code)
            putBoolean(KEY_DIRECT_PAD_RESIZE, s.directTouchpadResize)
            putInt(KEY_WORKSPACE_PRESET, s.workspacePresetIndex.code)
            putInt(KEY_BITRATE_MBPS, s.preferredBitrateMbps)
            putInt(KEY_CAPTURE_SCALE, s.preferredCaptureScale)
            putBoolean(KEY_SEND_MAC_AUDIO, s.sendMacAudio)
            putBoolean(KEY_LOCAL_AUDIO_MUTED, s.localAudioMuted)
        }
    }

    fun reset(): AppSettings {
        val defaults = AppSettings()
        backend.edit { clear() }
        save(defaults)
        return defaults
    }
}
