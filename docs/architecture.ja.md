# アーキテクチャ

**VIVE Flow Virtual Desktop** の実行時構成、スレッドモデル、レンダリングパイプライン、および各モジュールの責務をまとめています。

[English](architecture.md) | **日本語**

- **クライアント対象**: HTC VIVE Flow (`htc_hue`, Android 9 / API 28, Snapdragon XR1 / Adreno 615, `1600×1600`/眼 75 Hz LCD, Wave Runtime `4.5.0`, Wave Native SDK `5.6.0`)
- **ホスト対象**: macOS 14 以上（Apple Silicon 推奨）+ バージョン固定 [Sill](https://github.com/Saffsanity/sill)（`SillHost`, Apache-2.0, USB `adb reverse` 接続）

---

## 1. 設計方針

1. **ランタイム依存の最小化**
   - Android クライアントの外部依存は必須のハードウェア SDK（`com.htc.vr:wvr_client:5.6.0`）のみです。AndroidX、Compose、DI フレームワーク、外部 JSON/HTTP ライブラリは導入していません。
   - 制御用 JSON パーサ、Sill 14 バイトワイヤフレーム、MP4 `esds` からの AAC-ELD 抽出、フレームバッファプール、状態機械をプレーンな Kotlin / C++17 で実装しているため、ホスト単体テストを高速に実行できます。
2. **75 Hz レンダースレッドのロックフリー化**
   - Wave のレンダースレッド（`vrMain`, `nice = -8`）では、Java のモニターロックを伴う処理（`Handler.post` / `MessageQueue` 等）やフレームごとのヒープ確保を行いません。
   - スレッド間通信には 64-bit アトミックパッキング（ポインタ座標・映像解像度・HUD リビジョン）、wait-free SPSC リングバッファ（コントローラー UI イベント）、Direct `ByteBuffer` ダブルバッファ（HUD RGBA ピクセル）を使用します。
3. **参照フレームを壊さない映像バッファリングとナイキスト制約内の縮小**
   - 低遅延 VideoToolbox HEVC はフレーム間参照（P スライス連鎖）を持つため、デコード前に単発の P フレームを間引くと次の IDR まで画面が崩れます。`ReferenceSafeFrameQueue` では新着 IDR 到着時のみ先行キューをスキップし、溢れた場合は全破棄＋IDR 要求ゲートで整合性を保ちます。
   - Adreno 615 の 75 Hz 予算を超過する後処理シャープフィルタの代わりに、視野角に応じたレイヤー解像度制御＋4-tap RGSS プレフィルタ＋`4×` 異方性フィルタで細字の滲みを抑えています。
4. **純粋ドメインロジックとハードウェア層の分離**
   - C++ の空間幾何・VSync ペーサ・コントローラー状態機械は Wave / OpenGL / JNI へ依存せず、macOS ホスト上で AddressSanitizer + UndefinedBehaviorSanitizer 付きネイティブテストを実行できます。

---

## 2. システム全体構成

```mermaid
flowchart TB
    subgraph Mac["macOS Host (SillHost + USB Tunnel Supervisor)"]
        SUP["scripts/start-host-usb.sh\n(HiDPI Profile Picker + USB Hotplug Watchdog)"]
        SILL["bin/SillHost (from third_party/sill)\n(ScreenCaptureKit + VideoToolbox HEVC + AAC-ELD + CGVirtualDisplay)"]
        SUP -->|"spawns & monitors"| SILL
        SUP -->|"maintains adb reverse tcp:17455"| ADB["ADB USB Tunnel (127.0.0.1:17455)"]
    end

    subgraph Flow["HTC VIVE Flow Client (Android 9 / API 28, Wave SDK 5.6.0)"]
        subgraph Kotlin["Kotlin Session, Media & HUD Plane"]
            COORD["SessionCoordinator & SessionStateMachine\n(3-Way Off-Head Guard + Adaptive 16ms/150ms Watchdog)"]
            STORE["SettingsStore & AppSettings\n(Schema v2, 13 Validated Fields)"]
            CLIENT["SillClient + PlainTcpTransport\n(Exponential Backoff, 1Hz Ping + ClientStats, 5K Guard)"]
            WIRE["SillWire + MiniJson + AacEsdsParser\n(Pure Kotlin, In-Place 4B hvcC->AnnexB)"]
            POOL["FrameBufferPool + ReferenceSafeFrameQueue\n(Zero-GC Buffers, IDR Fast-Forward & Overflow Gate)"]
            VDEC["HevcDecoder\n(HevcInputFeeder + Latest-Wins HevcOutputDrain + Auto-Recovery)"]
            ADEC["AacEldAudioPlayer\n(AtomicReference AudioTrack 0ms Silence + FDK-AAC)"]
            HUD_KT["HudPresenter + HudBitmapRenderer\n(Dirty-Checked 1024x384 Canvas -> Double Direct ByteBuffers)"]

            COORD --> STORE
            COORD --> CLIENT --> WIRE
            CLIENT --> POOL --> VDEC
            CLIENT --> ADEC
            COORD --> HUD_KT
        end

        subgraph Native["C++17 Real-Time VR Plane (-Wall -Wextra -Wpedantic -Werror -fno-exceptions -fno-rtti)"]
            BRIDGE["NativeBridge / JniBridge\n(64-bit Packed Atomics + SPSC UiEvent Ring + Direct Buffer Refs)"]
            PACER["FramePacer\n(nice=-8, >15.2ms Protect Hysteresis, >200ms Wake Guard)"]
            INPUT["WvrControllerAdapter + ControllerLogic + DesktopWorkspace\n(Zero-Roll Spherical Anchor, Trigger-Guarded Resize, 2x5 HUD Nav)"]
            DESK_R["DesktopRenderer\n(OES->2D, View-Adaptive Sizing + 4-Tap RGSS + 4x Aniso)"]
            HUD_R["HudRenderer\n(In-FBO Premultiplied Alpha Quad, Dirty-Only glTexSubImage2D)"]
            HORIZ_R["HorizonRenderer\n(256x256 Eye FBOs + 1x512 LUT + glInvalidateFramebuffer)"]
            WVR["Wave Compositor\n(Fixed 3 Layers: Left Eye + Right Eye + Opaque Desktop Overlay)"]

            VDEC -->|"SurfaceTexture OES"| DESK_R
            HUD_KT -->|"Direct ByteBuffer"| BRIDGE
            BRIDGE <--> INPUT
            HUD_R -->|"On-Chip GMEM Pass"| DESK_R
            PACER --> DESK_R --> WVR
            INPUT --> HORIZ_R --> WVR
        end
    end

    ADB <--> CLIENT
```

---

## 3. モジュール構成

### 3.1 C++17 リアルタイム VR 層（`client/app/src/main/jni/`）

| モジュール | ファイル | 依存 | 責務と不変条件 |
|---|---|---|---|
| **共通型・ログ** | [`common/types.h`](../client/app/src/main/jni/common/types.h), [`common/log.h`](../client/app/src/main/jni/common/log.h) | 純粋 C++17 | `Vec3`, `Quat`, `Pose3D`, `Mat4`、プリセット列挙体、`UiEvent`, `RenderTelemetrySnapshot`、Android/macOS 共通ログマクロ。 |
| **共有状態** | [`core/shared_state.h`](../client/app/src/main/jni/core/shared_state.h) | 純粋 C++17 | 2 の冪固定長 `SpscRing<T, N>`、64-bit アトミックパッカー（`packPointerState`, `packVideoSize`, `packHudState`）、テレメトリ 2 面スナップショット。 |
| **フレームペーサ** | [`core/frame_pacer.h`](../client/app/src/main/jni/core/frame_pacer.h), [`core/frame_pacer.cpp`](../client/app/src/main/jni/core/frame_pacer.cpp) | 純粋 C++17 | `>15.2 ms` 検知時の `vsyncProtectMode`（37.5 Hz ブリット間引き）と 20 フレーム連続安定での解除、`>200 ms` 停止復帰時の `PerfLevel Maximum` 再設定、2 秒窓テレメトリ集計。 |
| **空間幾何** | [`input/desktop_workspace.h`](../client/app/src/main/jni/input/desktop_workspace.h), [`input/desktop_workspace.cpp`](../client/app/src/main/jni/input/desktop_workspace.cpp) | 純粋 C++17 | ロール 0° を保証する球面 `ScreenAnchor`、リセンター仰俯角デッドゾーン（`0.17 rad`）とクランプ（`±0.40 rad`）、Wave `Cylinder` 中心軸計算（`dist - radius`, `size.z = 1.0f`, 弧角 `<= 2.6 rad`）、視野角からの推奨レイヤー幅算出。 |
| **コントローラー状態機械** | [`input/controller_logic.h`](../client/app/src/main/jni/input/controller_logic.h), [`input/controller_logic.cpp`](../client/app/src/main/jni/input/controller_logic.cpp) | 純粋 C++17 | 通常空間操作モードと 2×5 HUD グリッド操作モードの分離、`Menu` 短押し／長押し、`Trigger` 保護タッチパッドスライド（`0.06f` デッドゾーン＋`>=0.55f` スパイク除去）、15 秒無操作での HUD 自動クローズ。 |
| **Wave 入力アダプタ** | [`input/wvr_controller.h`](../client/app/src/main/jni/input/wvr_controller.h), [`input/wvr_controller.cpp`](../client/app/src/main/jni/input/wvr_controller.cpp) | Wave SDK | 実機確認済みの物理入力（`Trigger`, `Touchpad`, `Menu`, `DPad_*`）の登録・ポーリング、ハプティクス、バッテリー残量取得。 |
| **GL ユーティリティ** | [`render/gl_shader_utils.h`](../client/app/src/main/jni/render/gl_shader_utils.h), [`render/gl_shader_utils.cpp`](../client/app/src/main/jni/render/gl_shader_utils.cpp) | GLES 3.0 / Wave | シェーダーコンパイル／リンク、`GL_EXT_texture_filter_anisotropic` 検出、Wave `TextureQueue` 用 FBO 構築。 |
| **デスクトップ描画** | [`render/desktop_renderer.h`](../client/app/src/main/jni/render/desktop_renderer.h), [`render/desktop_renderer.cpp`](../client/app/src/main/jni/render/desktop_renderer.cpp) | GLES 3.0 / Wave | `OES → 2D` ブリット、縮小時の 4-tap RGSS プレフィルタ、`4×` 異方性フィルタ、カーソル・待機グリッド・外周枠描画、`glInvalidateFramebuffer`、キュー解放前の `glFinish()` 同期。 |
| **HUD 合成** | [`render/hud_renderer.h`](../client/app/src/main/jni/render/hud_renderer.h), [`render/hud_renderer.cpp`](../client/app/src/main/jni/render/hud_renderer.cpp) | GLES 3.0 | `1024×384` RGBA8 `GL_TEXTURE_2D` をリビジョン変更時のみ `glTexSubImage2D` で更新し、バインド済み Desktop FBO 内で Premultiplied Alpha（`GL_ONE, GL_ONE_MINUS_SRC_ALPHA`, FBO α=1.0 維持）合成。 |
| **水平線背景描画** | [`render/horizon_renderer.h`](../client/app/src/main/jni/render/horizon_renderer.h), [`render/horizon_renderer.cpp`](../client/app/src/main/jni/render/horizon_renderer.cpp) | GLES 3.0 / Wave | `256×256` アイバッファへ並進成分ゼロの回転レイ変換＋`1×512` 事前計算 LUT で光学無限遠の水平線を描画。 |
| **VR エンジン & JNI** | [`core/vr_engine.cpp`](../client/app/src/main/jni/core/vr_engine.cpp), [`core/jni_bridge.cpp`](../client/app/src/main/jni/core/jni_bridge.cpp) | Wave / GLES / JNI | Late-Latching Stage 1→2→3 ループ、操作終了 0.35 秒デバウンス付きレイヤー幅更新、常時 3 レイヤー固定提出、`nativeShutdown()` での `GlobalRef` 確実解放。 |

### 3.2 Kotlin セッション・メディア・HUD 層（`client/app/src/main/java/org/dnpp/viveflowdesktop/`）

| パッケージ / ファイル | Android 依存 | 責務 |
|---|---|---|
| [`MainActivity.kt`](../client/app/src/main/java/org/dnpp/viveflowdesktop/MainActivity.kt), [`NativeBridge.kt`](../client/app/src/main/java/org/dnpp/viveflowdesktop/NativeBridge.kt), [`KeepForJni.kt`](../client/app/src/main/java/org/dnpp/viveflowdesktop/KeepForJni.kt) | Android / Wave | 薄いライフサイクル委譲 Activity と `@KeepForJni` 付きの単一 JNI 境界。 |
| [`config/AppSettings.kt`](../client/app/src/main/java/org/dnpp/viveflowdesktop/config/AppSettings.kt), [`config/SettingsStore.kt`](../client/app/src/main/java/org/dnpp/viveflowdesktop/config/SettingsStore.kt) | 純粋 Kotlin (+ 薄い `SharedPreferences` アダプタ) | 全 13 項目の不変設定モデルと範囲クランプ。テスト時は `InMemoryKeyValueBackend` で検証。 |
| [`protocol/MiniJson.kt`](../client/app/src/main/java/org/dnpp/viveflowdesktop/protocol/MiniJson.kt), [`protocol/SillProtocol.kt`](../client/app/src/main/java/org/dnpp/viveflowdesktop/protocol/SillProtocol.kt), [`protocol/AacEsdsParser.kt`](../client/app/src/main/java/org/dnpp/viveflowdesktop/protocol/AacEsdsParser.kt) | なし（純粋 Kotlin） | RFC-8259 JSON パーサ／シリアライザ、14 バイト Sill フレーミング、4B `hvcC → Annex-B` インプレース変換、Apple 41B `esds` からの `AudioSpecificConfig` 抽出。 |
| [`network/SillTransport.kt`](../client/app/src/main/java/org/dnpp/viveflowdesktop/network/SillTransport.kt), [`network/SillClient.kt`](../client/app/src/main/java/org/dnpp/viveflowdesktop/network/SillClient.kt) | 最小限（`android.util.Log`） | トランスポート抽象化（`PlainTcpTransport`）、プール直読み、指数バックオフ（`400 ms → 3000 ms`）、1 Hz `PING` + `CLIENT_STATS`、`Goodbye` 制御、5K 上限時の自動縮小要求。 |
| [`video/FrameBufferPool.kt`](../client/app/src/main/java/org/dnpp/viveflowdesktop/video/FrameBufferPool.kt), [`video/HevcDecoder.kt`](../client/app/src/main/java/org/dnpp/viveflowdesktop/video/HevcDecoder.kt), [`video/SurfaceBridge.kt`](../client/app/src/main/java/org/dnpp/viveflowdesktop/video/SurfaceBridge.kt) | `MediaCodec` / `SurfaceTexture` | `HevcInputFeeder` と最新フレーム優先の `HevcOutputDrain` スレッド分離、Qualcomm 低遅延ヒント、`HevcOutputDrain` 障害時の自動再構成。 |
| [`audio/AacEldAudioPlayer.kt`](../client/app/src/main/java/org/dnpp/viveflowdesktop/audio/AacEldAudioPlayer.kt) | `MediaCodec` / `AudioTrack` | 48 kHz AAC-ELD ステレオ再生。`AtomicReference<AudioTrack?>` により未装着停止・ミュート時に即座にハードウェア消音。 |
| [`session/SessionState.kt`](../client/app/src/main/java/org/dnpp/viveflowdesktop/session/SessionState.kt), [`session/SessionCoordinator.kt`](../client/app/src/main/java/org/dnpp/viveflowdesktop/session/SessionCoordinator.kt), [`session/DebugBroadcastController.kt`](../client/app/src/main/java/org/dnpp/viveflowdesktop/session/DebugBroadcastController.kt) | Android | 決定論的 `SessionStateMachine`、三重オフヘッド検知、HUD 開閉に応じて `16 ms`/`150 ms` に変速する `SessionWatchdog`、ADB ブロードキャスト受信の分離。 |
| [`ui/HudModel.kt`](../client/app/src/main/java/org/dnpp/viveflowdesktop/ui/HudModel.kt), [`ui/HudBitmapRenderer.kt`](../client/app/src/main/java/org/dnpp/viveflowdesktop/ui/HudBitmapRenderer.kt) | `HudModel` 純粋 Kotlin / `Renderer` Android `Canvas` | 等値比較による dirty 判定と、Y 軸を事前反転して Direct `ByteBuffer` へ書き出す `1024×384` Canvas レンダラー。 |

---

## 4. Late-Latching 75 Hz レンダリングパイプライン

`VrEngine::run()` の各フレームは次の 3 段階で実行されます。

1. **Stage 1（ポーズ取得前の GPU 処理）**
   - HUD 状態を確認し、表示中かつリビジョンが更新されていれば `glTexSubImage2D` で転送してデスクトップレイヤーを dirty 化します。
   - 映像フレーム更新・カーソル移動・枠ハイライト・HUD 変更のいずれかがあり、`FramePacer` が許可すれば `OES → 2D` デスクトップ描画（HUD 表示時は同一 FBO 内で 1 ドローコール合成）を実行し、`glFlush()` で GPU 処理を開始します。
2. **Stage 2（提出直前のポーズ取得と入力処理）**
   - できる限り遅いタイミングで `WVR_GetSyncPose` を呼び出します。
   - 最新の HMD / コントローラー姿勢で `ControllerLogic` を更新し、レイアウトの変更と離散 UI イベントをロックフリー構造へ書き出します。
3. **Stage 3（背景描画と 3 レイヤー固定提出）**
   - Stage 2 と同一の `hmdPose` で左右の `256×256` 水平線バッファを描画します。
   - 左眼 Content・右眼 Content・Opaque Desktop Overlay の **3 レイヤー固定** で `WVR_SubmitFrameLayers` を提出します。

### HUD を第 4 Wave レイヤーにしない理由

VIVE Flow の `WVR_GetMaxFrameLayerCount()` は `4` を返しますが、Wave Runtime 4.5.0 は片眼 `6.67 ms` 予算の単一バッファ ATW で動作しています。透過の 2 枚目 Overlay（計 4 レイヤー）を提出すると Adreno 615 の片眼ワープが毎フレーム `7–8 ms` へ超過し、VSync チェックポイント飢餓で `WVR_SubmitFrameLayers` が応答不能になり、`VRWatchDog` によりプロセスが終了します。Desktop FBO 内でオンチップ（Adreno GMEM）合成することで ATW 負荷増を `0.00 ms` に抑えています。実測制約は [hardware-notes.ja.md](hardware-notes.ja.md) を参照してください。

---

## 5. 文字視認性パイプライン

標準的な配置（距離 `1.5 m`・幅 `1.6 m`・水平視野角 約 `56°`）では、VIVE Flow の片眼 `1600 px`（視野角 約 `100°`）のうち画面に割り当てられる横画素数は **約 `900 px`** です。ミップマップのない `2880×1800` テクスチャを Wave ATW の 1 回限りの `GL_LINEAR` でそのまま `900 px` へ縮小（約 `3.2×` 縮小）すると、2×2 バイリニアのナイキスト上限（`2×`）を超え、頭をゆっくり動かした際に細い文字ストロークが明滅・滲みやすくなります。

Adreno 615 のフレーム予算内でこれを解消するため、次の 3 つを組み合わせています。

1. **視野角連動レイヤー幅（`computeRecommendedLayerWidth`）**
   - $\theta = 2 \arctan(W / 2D)$ と実効パネル画素数 $P_{\text{panel}} = 1600 \cdot (\theta / 100^\circ)$ から、中間 2D レイヤー幅を $1.55 \cdot P_{\text{panel}}$ 付近の段階値（`1600` / `2048` / `2560`、レイアウト操作終了 `0.35 秒` 後に適用）へ自動調整します。
   - 最終段の Wave ATW 縮小倍率を `1.5–1.7×`（`< 2.0×`）に収めつつ、標準距離での FBO / ATW メモリ帯域を 40–60% 削減します。
2. **4-Tap Rotated-Grid Supersampling (RGSS) プレフィルタ**
   - 入力映像が中間レイヤーより `8%` 以上大きい場合、出力 1 テクセル内の回転グリッド 4 点 $(\pm 0.125, \pm 0.375)$ と $(\mp 0.375, \pm 0.125)$（CPU 側で `uTexMatrix` 変換済み）を平均化し、縦横 4 種のサブピクセル位置を均等に積分します。
3. **4× 異方性フィルタリング**
   - `GL_EXT_texture_filter_anisotropic` を Desktop 2D `TextureQueue` に有効化し、曲面端や斜め視線での文字ボケを軽減します。

---

## 6. 品質ゲート

`make check`（[`scripts/check.sh`](../scripts/check.sh)）で以下の 7 項目を一括検証します。

| ゲート | ツール | 対象 |
|---|---|---|
| 1. Shell | `shfmt -d -i 2 -ci` + `shellcheck -x` | `scripts/*.sh` 全体 |
| 2. C++ フォーマット | `clang-format --dry-run --Werror` | JNI 配下の全 `.h` / `.cpp`（`.clang-format`, C++17, 100 列） |
| 3. C++ 単体テスト | `CMake` + `CTest`（`-Werror` + **ASan / UBSan**） | 純粋 C++17 の 4 スイート（`desktop_workspace`, `frame_pacer`, `controller_logic`, `shared_state`） |
| 4. C++ 静的解析 | `clang-tidy`（`.clang-tidy`） | `bugprone-*`, `performance-*`, `modernize-*` をエラー扱い |
| 5. Kotlin フォーマット | `./gradlew ktlintCheck` | 全 `.kt` / `.kts`（`.editorconfig`） |
| 6. Kotlin テスト & Lint | `./gradlew testDebugUnitTest lintRelease` | 純粋 JVM 単体テスト 5 スイート＋`allWarningsAsErrors`＋厳格 Android Lint |
| 7. APK ビルド | `./gradlew assembleDebug assembleRelease` | Debug APK および R8 難読化・リソース縮小済み Release APK |

---

## 7. 今後の拡張案

- **macOS メニューバー常駐アプリ**: 上流 `Sill` の `SillHostCore` は Swift `package` スコープのため、署名済み `SillHost` と `adb` をバンドルして子プロセス監視する軽量な SwiftUI `MenuBarExtra` ラッパーを追加する。
- **ローカル 5 GHz Wi-Fi 接続（mTLS 1.3）**: `SillTransport` の別実装として `Conscrypt`（TLS 1.3 + ALPN `sill/1`）と `NsdManager`（`_sill._tcp`）を追加し、Sill の 12 桁 `PairingOffer` フローに対応する。
- **配信中の Mac 本体スピーカー自動ミュート**: macOS 14.2+ の Core Audio Process Tap（`CATapMutedWhenTapped`）を使い、VR 接続中のみ Mac 本体の音をミュートする。
- **Bluetooth キーボード／マウス転送**: VIVE Flow に接続した HID デバイスの入力を Sill `kind 8 (InputEvent)` で Mac へ転送する。
