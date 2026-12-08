package org.dnpp.viveflowdesktop.session

import org.dnpp.viveflowdesktop.config.AppSettings
import org.dnpp.viveflowdesktop.ui.HudPresenter
import org.dnpp.viveflowdesktop.ui.UiLanguage
import org.dnpp.viveflowdesktop.ui.UiStrings
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class SessionStateAndHudTest {
    @Test
    fun tripleOffHeadLifecycleAndStreamingTransitions() {
        val sm = SessionStateMachine()
        assertFalse(sm.isHeadsetActive)

        // Activity resumed + Wave active + render heartbeat alive -> active & Connecting
        assertTrue(sm.updateLifecycle(activityResumed = true, waveRenderActive = true, heartbeatAlive = true))
        assertTrue(sm.isHeadsetActive)
        assertTrue(sm.phase is SessionPhase.Connecting)

        sm.onConnected("USB", "127.0.0.1:17455")
        assertTrue(sm.phase is SessionPhase.Handshaking)

        sm.onVideoStreaming(2880, 1800, 40)
        assertEquals(SessionPhase.Streaming("USB", 2880, 1800, 40), sm.phase)

        // Taking headset off (heartbeat goes stale) -> immediately enters PausedOffHead
        assertTrue(sm.updateLifecycle(heartbeatAlive = false))
        assertFalse(sm.isHeadsetActive)
        assertEquals(SessionPhase.PausedOffHead, sm.phase)

        // Putting headset back on -> transitions back to Connecting
        assertTrue(sm.updateLifecycle(heartbeatAlive = true))
        assertTrue(sm.isHeadsetActive)
        assertTrue(sm.phase is SessionPhase.Connecting)
    }

    @Test
    fun hudPresenterZeroCostWhenIdleAndShowsToastOrTrayWhenActive() {
        val settings = AppSettings()
        val streaming = SessionPhase.Streaming("USB", 2560, 1440, 40)

        // Steady-state streaming with tray closed and expired toast -> visible == false
        val idleHud =
            HudPresenter.build(
                nowMs = 5_000L,
                trayOpen = false,
                selectedTileIndex = 0,
                toastMessage = UiStrings.ENGLISH.toastRecentered,
                toastExpiresAtMs = 4_000L,
                phase = streaming,
                settings = settings,
                vrFps = 75.0f,
                rttMs = 2.0,
                streamWidth = 2560,
                streamHeight = 1440,
                layerWidth = 1600,
                layerHeight = 900,
                ctrlBatteryPct = 90,
                strings = UiStrings.ENGLISH,
            )
        assertFalse(idleHud.visible)

        // Active toast -> compact visible mode
        val toastHud =
            HudPresenter.build(
                nowMs = 3_000L,
                trayOpen = false,
                selectedTileIndex = 0,
                toastMessage = UiStrings.ENGLISH.toastTracking3DoF,
                toastExpiresAtMs = 4_000L,
                phase = streaming,
                settings = settings,
                vrFps = 75.0f,
                rttMs = 2.0,
                streamWidth = 2560,
                streamHeight = 1440,
                layerWidth = 1600,
                layerHeight = 900,
                ctrlBatteryPct = 90,
                strings = UiStrings.ENGLISH,
            )
        assertTrue(toastHud.visible)
        assertTrue(toastHud.compactMode)
        assertEquals("Tracking: 3DoF (Seated)", toastHud.toastText)

        // Tray open -> full 10-tile grid with highlighted selection
        val trayHud =
            HudPresenter.build(
                nowMs = 5_000L,
                trayOpen = true,
                selectedTileIndex = 3,
                toastMessage = null,
                toastExpiresAtMs = 0L,
                phase = streaming,
                settings = settings,
                vrFps = 75.0f,
                rttMs = 2.0,
                streamWidth = 2560,
                streamHeight = 1440,
                layerWidth = 1600,
                layerHeight = 900,
                ctrlBatteryPct = 90,
                strings = UiStrings.ENGLISH,
            )
        assertTrue(trayHud.visible)
        assertFalse(trayHud.compactMode)
        assertEquals(10, trayHud.tiles.size)
        assertTrue(trayHud.tiles[3].highlighted)
        assertEquals("Recenter", trayHud.tiles[0].title)
        assertEquals("Preset", trayHud.tiles[3].title)
    }

    @Test
    fun uiStringsResolveLocaleAndLocalizeBothEnglishAndJapanese() {
        assertEquals(UiLanguage.EN, UiLanguage.fromLocale(Locale.US))
        assertEquals(UiLanguage.EN, UiLanguage.fromLocale(Locale.GERMANY))
        assertEquals(UiLanguage.JA, UiLanguage.fromLocale(Locale.JAPAN))
        assertEquals(UiLanguage.EN, UiLanguage.fromTag("en"))
        assertEquals(UiLanguage.JA, UiLanguage.fromTag("ja-JP"))
        assertEquals(null, UiLanguage.fromTag("auto"))

        val settings = AppSettings(useCylinder = true, use3DoF = true)
        val connecting = SessionPhase.Connecting("127.0.0.1:17455")

        val enTray =
            HudPresenter.build(
                nowMs = 1_000L,
                trayOpen = true,
                selectedTileIndex = 0,
                toastMessage = null,
                toastExpiresAtMs = 0L,
                phase = connecting,
                settings = settings,
                vrFps = 75.0f,
                rttMs = -1.0,
                streamWidth = 0,
                streamHeight = 0,
                layerWidth = 1600,
                layerHeight = 900,
                ctrlBatteryPct = 90,
                strings = UiStrings.ENGLISH,
            )
        val jaTray =
            HudPresenter.build(
                nowMs = 1_000L,
                trayOpen = true,
                selectedTileIndex = 0,
                toastMessage = null,
                toastExpiresAtMs = 0L,
                phase = connecting,
                settings = settings,
                vrFps = 75.0f,
                rttMs = -1.0,
                streamWidth = 0,
                streamHeight = 0,
                layerWidth = 1600,
                layerHeight = 900,
                ctrlBatteryPct = 90,
                strings = UiStrings.JAPANESE,
            )

        assertEquals("Waiting for Mac USB Connection", enTray.statusBannerTitle)
        assertEquals("Mac ホストへの USB 接続待機中", jaTray.statusBannerTitle)
        assertEquals("3DoF (Seated)", enTray.tiles[1].valueText)
        assertEquals("3DoF (着席)", jaTray.tiles[1].valueText)
        assertEquals("Cylinder", enTray.tiles[2].valueText)
        assertEquals("曲面 Cylinder", jaTray.tiles[2].valueText)
        assertNotEquals(enTray.controlHintText, jaTray.controlHintText)
        assertTrue(enTray.headerText.startsWith("Standby"))
        assertTrue(jaTray.headerText.startsWith("待機中"))

        // Verbose Android ConnectException strings must be condensed cleanly for HUD display
        val rawConnectErr =
            "failed to connect to /127.0.0.1 (port 17455) from /127.0.0.1 (port 40920) " +
                "after 3000ms: isConnected failed: ECONNREFUSED (Connection refused)"
        assertEquals(
            "Mac host offline (waiting for USB) — retrying automatically",
            UiStrings.ENGLISH.bannerReconnectingSub(rawConnectErr),
        )
        assertEquals(
            "Mac ホスト未起動 (USB 待機中)（自動で再接続します）",
            UiStrings.JAPANESE.bannerReconnectingSub(rawConnectErr),
        )
        assertTrue(UiStrings.ENGLISH.formatDisconnectReason("x".repeat(120)).length <= 44)
    }
}
