package org.dnpp.viveflowdesktop.ui

import java.util.Locale

enum class UiLanguage {
    EN,
    JA,
    ;

    companion object {
        fun fromLocale(locale: Locale = Locale.getDefault()): UiLanguage =
            if (locale.language.equals("ja", ignoreCase = true)) JA else EN

        fun fromTag(tag: String?): UiLanguage? =
            when (tag?.trim()?.lowercase(Locale.US)) {
                "en", "en-us", "english" -> EN
                "ja", "ja-jp", "jp", "japanese" -> JA
                else -> null
            }
    }
}

/**
 * Localized UI copy for the in-VR HUD, connection status cards, and micro-toasts.
 * Kept pure-Kotlin (no Android Context dependency) so HUD presentation stays testable on the JVM.
 */
data class UiStrings(
    val language: UiLanguage,
    val tileRecenter: String,
    val tileTracking: String,
    val tileShape: String,
    val tileWorkspace: String,
    val tileNextDisplay: String,
    val tileCaptureScale: String,
    val tileBitrate: String,
    val tileFilterMode: String,
    val tileAudio: String,
    val tileBackground: String,
    val valueTracking3DoF: String,
    val valueTracking6DoF: String,
    val valueShapeCylinder: String,
    val valueShapeQuad: String,
    val valueNextDisplay: String,
    val valueScaleRetina: String,
    val valueScaleStandard: String,
    val valueAudioHostOff: String,
    val valueAudioMuted: String,
    val valueAudioOn: String,
    val headerIdle: String,
    val trayControlHint: String,
    val bannerWaitingTitle: String,
    val bannerWaitingSub: String,
    val bannerHandshakingSub: String,
    val bannerReconnectingTitle: String,
    val bannerOversizedAutoSub: String,
    val bannerOversizedManualSub: String,
    val bannerRefusedDefaultSub: String,
    val toastRecentered: String,
    val toastShapeCylinder: String,
    val toastShapeQuad: String,
    val toastTracking3DoF: String,
    val toastTracking6DoF: String,
    val toastDirectPadOn: String,
    val toastDirectPadOff: String,
    val toastNextDisplay: String,
    val toastScaleRetina: String,
    val toastScaleStandard: String,
    val toastAudioOn: String,
    val toastAudioHostOff: String,
    val toastAudioMuted: String,
    val toastAudioUnmuted: String,
    val toastSettingsReset: String,
) {
    fun tileTitle(action: HudTileAction): String =
        when (action) {
            HudTileAction.RECENTER -> tileRecenter
            HudTileAction.TRACKING -> tileTracking
            HudTileAction.SHAPE -> tileShape
            HudTileAction.WORKSPACE -> tileWorkspace
            HudTileAction.NEXT_DISPLAY -> tileNextDisplay
            HudTileAction.CAPTURE_SCALE -> tileCaptureScale
            HudTileAction.BITRATE -> tileBitrate
            HudTileAction.FILTER_MODE -> tileFilterMode
            HudTileAction.AUDIO -> tileAudio
            HudTileAction.BACKGROUND -> tileBackground
        }

    fun bannerHandshakingTitle(endpoint: String): String =
        when (language) {
            UiLanguage.EN -> "Handshaking with Mac ($endpoint)..."
            UiLanguage.JA -> "Mac ($endpoint) とハンドシェイク中..."
        }

    fun bannerReconnectingSub(rawReason: String): String {
        val summary = formatDisconnectReason(rawReason)
        return when (language) {
            UiLanguage.EN -> "$summary — retrying automatically"
            UiLanguage.JA -> "$summary（自動で再接続します）"
        }
    }

    fun formatDisconnectReason(rawReason: String): String {
        val lower = rawReason.lowercase(Locale.US)
        return when {
            lower.contains("econnrefused") || lower.contains("connection refused") ->
                if (language == UiLanguage.JA) "Mac ホスト未起動 (USB 待機中)" else "Mac host offline (waiting for USB)"
            lower.contains("timed out") || lower.contains("timeout") ->
                if (language == UiLanguage.JA) "接続タイムアウト" else "Connection timed out"
            lower.contains("econnreset") ||
                lower.contains("broken pipe") ||
                lower.contains("eof") ||
                lower.contains("socket closed") ||
                lower.contains("connection reset") ->
                if (language == UiLanguage.JA) "Mac ホストが切断されました" else "Host disconnected"
            lower.contains("unreachable") ->
                if (language == UiLanguage.JA) "ネットワーク未接続" else "Network unreachable"
            else -> {
                val clean = rawReason.trim().replace('\n', ' ')
                if (clean.length <= 44) clean else clean.take(43) + "…"
            }
        }
    }

    fun bannerOversizedTitle(
        width: Int,
        height: Int,
    ): String =
        when (language) {
            UiLanguage.EN -> "Resolution Over Limit ($width×$height)"
            UiLanguage.JA -> "解像度上限超過 ($width×$height)"
        }

    fun bannerRefusedTitle(reason: String): String =
        when (language) {
            UiLanguage.EN -> "Connection Refused by Host ($reason)"
            UiLanguage.JA -> "Mac ホストから接続が拒否されました ($reason)"
        }

    fun toastLayout(
        distMeters: Float,
        widthMeters: Float,
    ): String =
        when (language) {
            UiLanguage.EN -> String.format(Locale.US, "Layout: %.2fm / Width %.2fm", distMeters, widthMeters)
            UiLanguage.JA -> String.format(Locale.US, "配置: %.2fm / 幅 %.2fm", distMeters, widthMeters)
        }

    fun toastWorkspacePreset(label: String): String =
        when (language) {
            UiLanguage.EN -> "Preset: $label"
            UiLanguage.JA -> "空間プリセット: $label"
        }

    fun toastBackground(label: String): String =
        when (language) {
            UiLanguage.EN -> "Background: $label"
            UiLanguage.JA -> "背景: $label"
        }

    fun toastFilterMode(label: String): String =
        when (language) {
            UiLanguage.EN -> "Text Filter: $label"
            UiLanguage.JA -> "文字フィルタ: $label"
        }

    fun toastBitrate(mbps: Int): String =
        when (language) {
            UiLanguage.EN -> "Bitrate: $mbps Mbps"
            UiLanguage.JA -> "ビットレート: $mbps Mbps"
        }

    companion object {
        val ENGLISH =
            UiStrings(
                language = UiLanguage.EN,
                tileRecenter = "Recenter",
                tileTracking = "Tracking",
                tileShape = "Screen Shape",
                tileWorkspace = "Preset",
                tileNextDisplay = "Mac Display",
                tileCaptureScale = "Mac Scale",
                tileBitrate = "Bitrate",
                tileFilterMode = "Text Filter",
                tileAudio = "Audio",
                tileBackground = "Background",
                valueTracking3DoF = "3DoF (Seated)",
                valueTracking6DoF = "6DoF (Room)",
                valueShapeCylinder = "Cylinder",
                valueShapeQuad = "Flat Quad",
                valueNextDisplay = "Next Screen",
                valueScaleRetina = "Retina @2x",
                valueScaleStandard = "Standard @1x",
                valueAudioHostOff = "Host OFF",
                valueAudioMuted = "Muted",
                valueAudioOn = "ON (AAC-ELD)",
                headerIdle = "Standby",
                trayControlHint = "D-Pad/Swipe: Select  •  Click/Trigger: Apply  •  Menu: Close",
                bannerWaitingTitle = "Waiting for Mac USB Connection",
                bannerWaitingSub = "Run ./scripts/start-host-usb.sh on Mac  •  Menu: Settings",
                bannerHandshakingSub = "Waiting for HEVC video stream...",
                bannerReconnectingTitle = "Reconnecting...",
                bannerOversizedAutoSub = "Requesting auto-downscale within VIVE Flow limit (4096×2304)...",
                bannerOversizedManualSub = "Use --profile balanced (1440x900@2) on Mac",
                bannerRefusedDefaultSub = "Check host version or pairing settings",
                toastRecentered = "Recentered",
                toastShapeCylinder = "Shape: Curved Cylinder",
                toastShapeQuad = "Shape: Flat Quad",
                toastTracking3DoF = "Tracking: 3DoF (Seated)",
                toastTracking6DoF = "Tracking: 6DoF",
                toastDirectPadOn = "Direct Touchpad Resize: ON",
                toastDirectPadOff = "Trigger-Guarded Resize: ON",
                toastNextDisplay = "Switched Mac Display",
                toastScaleRetina = "Mac Scale: Retina @2x",
                toastScaleStandard = "Mac Scale: Standard @1x",
                toastAudioOn = "Audio: ON",
                toastAudioHostOff = "Mac Audio Stream: OFF",
                toastAudioMuted = "Audio: Local Mute",
                toastAudioUnmuted = "Audio: Unmuted",
                toastSettingsReset = "All settings reset to defaults",
            )

        val JAPANESE =
            UiStrings(
                language = UiLanguage.JA,
                tileRecenter = "リセンター",
                tileTracking = "トラッキング",
                tileShape = "スクリーン形状",
                tileWorkspace = "空間プリセット",
                tileNextDisplay = "Mac 画面切替",
                tileCaptureScale = "Mac 解像度倍率",
                tileBitrate = "ビットレート",
                tileFilterMode = "文字フィルタ",
                tileAudio = "サウンド",
                tileBackground = "背景テーマ",
                valueTracking3DoF = "3DoF (着席)",
                valueTracking6DoF = "6DoF (空間)",
                valueShapeCylinder = "曲面 Cylinder",
                valueShapeQuad = "平面 Quad",
                valueNextDisplay = "次の画面へ",
                valueScaleRetina = "Retina @2x",
                valueScaleStandard = "Standard @1x",
                valueAudioHostOff = "Mac音声 OFF",
                valueAudioMuted = "ローカル消音",
                valueAudioOn = "ON (AAC-ELD)",
                headerIdle = "待機中",
                trayControlHint = "D-Pad/Swipe: 選択  •  Click/Trigger: 変更  •  Menu: 閉じる",
                bannerWaitingTitle = "Mac ホストへの USB 接続待機中",
                bannerWaitingSub = "Mac で ./scripts/start-host-usb.sh を起動  •  Menu: 設定",
                bannerHandshakingSub = "映像ストリームの初期化を待機しています",
                bannerReconnectingTitle = "再接続しています...",
                bannerOversizedAutoSub = "VIVE Flow デコーダ上限 (4096×2304) 内に自動縮小を要求中...",
                bannerOversizedManualSub = "Mac 側で --profile balanced (1440x900@2) を指定してください",
                bannerRefusedDefaultSub = "ホストのバージョンまたはペアリング設定を確認してください",
                toastRecentered = "正面へリセンター",
                toastShapeCylinder = "形状: 曲面 Cylinder",
                toastShapeQuad = "形状: 平面 Quad",
                toastTracking3DoF = "トラッキング: 3DoF (着席)",
                toastTracking6DoF = "トラッキング: 6DoF",
                toastDirectPadOn = "単体タッチパッド拡縮: ON",
                toastDirectPadOff = "Trigger保護拡縮: ON",
                toastNextDisplay = "Mac ディスプレイ切替",
                toastScaleRetina = "Mac 解像度: Retina @2x",
                toastScaleStandard = "Mac 解像度: Standard @1x",
                toastAudioOn = "サウンド: ON",
                toastAudioHostOff = "Mac 音声送信: OFF",
                toastAudioMuted = "サウンド: ローカル消音",
                toastAudioUnmuted = "サウンド: 消音解除",
                toastSettingsReset = "全設定を初期値にリセット",
            )

        fun forLanguage(language: UiLanguage): UiStrings =
            when (language) {
                UiLanguage.EN -> ENGLISH
                UiLanguage.JA -> JAPANESE
            }

        fun forLocale(locale: Locale = Locale.getDefault()): UiStrings = forLanguage(UiLanguage.fromLocale(locale))
    }
}
