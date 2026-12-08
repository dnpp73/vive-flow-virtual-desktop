package org.dnpp.viveflowdesktop.config

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SettingsStoreTest {
    @Test
    fun fullRoundtripPersistenceAndRangeClamping() {
        val store = SettingsStore(InMemoryKeyValueBackend())
        val custom =
            AppSettings(
                distanceMeters = 9.5f, // out of range -> must clamp to 3.80f
                widthMeters = 0.2f, // out of range -> must clamp to 0.80f
                cylinderRadius = 2.1f,
                useCylinder = true,
                bgPreset = BackgroundPresetId.HORIZON_TWILIGHT,
                use3DoF = true,
                layerFilterMode = LayerFilterModeId.FIXED_1600,
                directTouchpadResize = true,
                workspacePresetIndex = WorkspacePresetId.WIDE,
                preferredBitrateMbps = 38, // snaps to 40 Mbps
                preferredCaptureScale = 1,
                sendMacAudio = false,
                localAudioMuted = true,
            )
        store.save(custom)

        val loaded = store.load()
        assertEquals(AppSettings.MAX_DISTANCE_METERS, loaded.distanceMeters)
        assertEquals(AppSettings.MIN_WIDTH_METERS, loaded.widthMeters)
        assertEquals(2.1f, loaded.cylinderRadius)
        assertTrue(loaded.useCylinder)
        assertEquals(BackgroundPresetId.HORIZON_TWILIGHT, loaded.bgPreset)
        assertTrue(loaded.use3DoF)
        assertEquals(LayerFilterModeId.FIXED_1600, loaded.layerFilterMode)
        assertTrue(loaded.directTouchpadResize)
        assertEquals(WorkspacePresetId.WIDE, loaded.workspacePresetIndex)
        assertEquals(40, loaded.preferredBitrateMbps)
        assertEquals(1, loaded.preferredCaptureScale)
        assertFalse(loaded.sendMacAudio)
        assertTrue(loaded.localAudioMuted)

        val reset = store.reset()
        assertEquals(AppSettings(), reset)
        assertEquals(AppSettings(), store.load())
    }
}
