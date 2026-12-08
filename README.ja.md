<div align="center">
  <img src="assets/app-icon.png" alt="VIVE Flow Desktop Icon" width="96" height="96" />
  <h1>VIVE Flow Virtual Desktop</h1>
  <p>
    <strong>HTC VIVE Flow</strong> 向けの USB 接続 macOS 仮想デスクトップクライアント。ネイティブ 75 Hz 描画、ハードウェア HEVC デコード、AAC-ELD ステレオ音声、外部ランタイム依存ゼロで動作します。
  </p>
  <p>
    <a href="README.md">English</a> | <strong>日本語</strong>
  </p>
  <p>
    <img src="https://img.shields.io/badge/Device-HTC%20VIVE%20Flow-0F1E2E?style=flat-square" alt="HTC VIVE Flow" />
    <img src="https://img.shields.io/badge/Host-macOS%2014%2B-0F1E2E?style=flat-square" alt="macOS 14+" />
    <img src="https://img.shields.io/badge/Refresh-75%20Hz%20Native-176B5E?style=flat-square" alt="75 Hz Native" />
    <img src="https://img.shields.io/badge/Client-C%2B%2B17%20%2F%20Kotlin-1A4E7A?style=flat-square" alt="C++17 / Kotlin" />
    <img src="https://img.shields.io/badge/License-MIT-176B5E?style=flat-square" alt="MIT License" />
  </p>
</div>

<p align="center">
  <img src="assets/hero-banner.png" alt="VIVE Flow Virtual Desktop curved display over infinite horizon" width="100%" />
</p>

---

## 概要

**VIVE Flow Virtual Desktop** は、Mac 側に専用の HiDPI 仮想ディスプレイ（または物理ディスプレイ）を作成し、USB-C ケーブル 1 本（`adb reverse`）で **HTC VIVE Flow** へ映像と音声を転送する仮想デスクトップクライアントです。Mac 側ホストには [Sill](https://github.com/Saffsanity/sill)（`SillHost`, Apache-2.0）、ヘッドセット側には OpenGL ES 3.0 と Wave Native SDK で組んだネイティブクライアントを使います。

VIVE Flow のハードウェア特性（Snapdragon XR1 / Adreno 615、片眼 `1600×1600` 75 Hz LCD・約 16 PPD、単一バッファ ATW）に合わせて設計しており、75 Hz のフレーム維持と細字の読みやすさを優先しています。

### 主な特徴

- **75.0 Hz の安定したフレーム維持（`miss75 = 0`）**
  - Late-Latching の 3 段階レンダリング（ポーズ非依存の 2D 映像ブリットを先行実行 → 提出直前に `WVR_GetSyncPose` → 3 レイヤー固定提出）により、Adreno 615 の片眼 `6.67 ms` ATW 予算内に収めます。
  - Kotlin と C++17 間のデータ受け渡しは 64-bit アトミックパッキング、wait-free SPSC リングバッファ、Direct `ByteBuffer` ダブルバッファで行い、75 Hz スレッド上のロック競合とフレームごとの動的確保を避けています。
- **約 16 PPD 環境での文字の読みやすさ**
  - 現在の視野角から中間 2D レイヤー幅（`1600` / `2048` / `2560`）を自動選択し、4-tap Rotated-Grid Supersampling（RGSS）プレフィルタと `4×` 異方性フィルタを組み合わせて、頭をゆっくり動かしたときの細字の滲み・明滅を抑えます。
  - 平面（`Quad`）と曲面（`Cylinder`）の両方に対応し、ロール 0° を保った球面配置と 3 種類の空間プリセット（`Reading` / `Balanced` / `Wide`）を備えています。
- **低遅延 HEVC 映像と 48 kHz AAC-ELD 音声**
  - `OMX.qcom.video.decoder.hevc` によるハードウェアデコードに加え、フレームバッファプール、参照フレームを壊さない入力キュー、デコーダ異常時の自動復帰を実装しています。
  - Sill の AAC-ELD ストリーム（41B `esds` クッキーから `AudioSpecificConfig` を抽出）を 48 kHz ステレオで低遅延再生し、消音やヘッドセット取り外し時には即座に無音化します。
- **VR 内で完結する HUD と 3DoF コントローラー操作**
  - 接続ステータスカード、操作トースト（2.2 秒自動消滅）、10 項目のクイック設定トレイを Desktop FBO 内で合成して描画します（Wave コンポジタへの追加レイヤーなし）。
  - タッチパッドの誤接触を防ぐ `Trigger` 保護操作と、`6DoF ⇔ 3DoF（着席）` の即時切替に対応しています。
- **未装着時の自動一時停止**
  - Activity ライフサイクル、Wave `RenderingToBePaused`、75 Hz レンダー心拍の 3 系統で脱着を検知し、外した瞬間に音声と USB 通信を停止、再装着で自動復帰します。
- **最小限の依存構成**
  - Android APK の外部依存は HTC Wave Native SDK（`wvr_client:5.6.0`）のみです。AndroidX、Compose、DI、外部 JSON/HTTP ライブラリは使っていません。

---

## クイックスタート

> 前提環境、macOS 権限、Release 署名、トラブルシューティングの詳細は [docs/setup.ja.md](docs/setup.ja.md) を参照してください。

### 1. サブモジュール込みでクローン

```bash
git clone --recursive <repository-url>
cd vive-flow-virtual-desktop
```

### 2. HTC Wave Native SDK 5.6.0 の設定

[HTC Developer Portal](https://developer.vive.com/resources/vive-wave/) から **VIVE Wave Native SDK 5.6.0** を入手し（プロプライエタリ SDK のため本リポジトリには同梱していません）、テンプレートをコピーして展開済み `repo/` のパスを指定します。

```bash
cp client/local.properties.example client/local.properties
# client/local.properties を編集:
#   sdk.dir=/path/to/Android/sdk
#   wave.sdk.repo=/path/to/wave_5.6.0_native/repo
```

### 3. クライアント APK のビルドとインストール

開発者モード（USB デバッグ）を有効にした VIVE Flow を Mac に USB-C で接続して実行します。

```bash
make deploy-release
```

### 4. Mac 側ホストの起動

```bash
# 未ビルド時は third_party/sill から bin/SillHost を自動ビルドし、
# 1440x900@2x (2880x1800) 60fps 仮想ディスプレイ + 音声を起動します。
# USB ケーブルの抜き差し時も adb reverse を自動で張り直します。
make host
```

用途に応じてディスプレイプロファイルを切り替えられます。

```bash
./scripts/start-host-usb.sh --profile reading --auto-launch    # 1280x720@2x (文字サイズ優先)
./scripts/start-host-usb.sh --profile wide --auto-launch       # 1600x900@2x (複数ペイン向け)
./scripts/start-host-usb.sh --profile ultrawide --auto-launch  # 1920x800@2x (曲面 2 ウィンドウ)
./scripts/start-host-usb.sh --profile native --auto-launch     # Mac 物理ディスプレイを直接ミラーリング
```

---

## コントローラー操作

VIVE Flow 純正 3DoF コントローラー向けの操作体系です。

| 操作 | HUD 閉（通常時） | HUD 開（クイック設定トレイ） |
|---|---|---|
| **Menu 短押し**（`< 0.55 秒`） | クイック設定トレイを開く | トレイを閉じる（15 秒無操作でも自動クローズ） |
| **Menu 長押し**（`≥ 0.55 秒`） / **Trigger + Menu** | **6DoF ⇔ 3DoF（着席）切替** ＋ リセンター | トレイを閉じて 6DoF ⇔ 3DoF 切替 ＋ リセンター |
| **Trigger 長押し ＋ 手首移動** | 画面の球面移動（Yaw / Pitch、ロール常に 0°） | — |
| **Trigger 長押し ＋ タッチパッドスライド** | 上下: 距離（`0.75–3.20 m`） / 左右: 幅（`0.80–3.40 m`） | — |
| **Trigger 長押し ＋ D-Pad** | 距離 / 幅を `±0.15 m` ずつ段階調整 | — |
| **D-Pad / タッチパッドスワイプ（単体）** | 誤操作防止のため無効（`direct-pad on` で有効化可） | 2×5 タイルのフォーカス移動 |
| **タッチパッド中央クリック** | **正面へリセンター** | 選択中タイルの実行 / 値切替 |
| **Trigger クリック（単押し）** | — | 選択中タイルの実行 / 値切替 |

**クイック設定トレイの 10 タイル（2×5）**:
- **上段**: `リセンター` · `トラッキング (6DoF / 3DoF)` · `スクリーン形状 (曲面 / 平面)` · `空間プリセット (Reading / Balanced / Wide)` · `Mac 画面切替`
- **下段**: `Mac 解像度倍率 (@2x / @1x)` · `ビットレート (15 / 25 / 40 / 80 Mbps)` · `文字フィルタ (Auto RGSS / 2560 / 2048 / 1600)` · `サウンド (ON / 消音 / Mac送信OFF)` · `背景テーマ (Horizon Dark / Twilight / Pitch Black)`

---

## ドキュメント

技術的な詳細は `docs/` 以下に分離しています。

| ドキュメント | 内容 |
|---|---|
| [docs/setup.ja.md](docs/setup.ja.md) ([English](docs/setup.md)) | 前提環境、Wave SDK 設定、macOS 権限、プロファイル一覧、ADB CLI、トラブルシューティング |
| [docs/architecture.ja.md](docs/architecture.ja.md) ([English](docs/architecture.md)) | システム構成図、C++17 / Kotlin モジュール構成、ロックフリー IPC、RGSS フィルタ、品質ゲート |
| [docs/hardware-notes.ja.md](docs/hardware-notes.ja.md) ([English](docs/hardware-notes.md)) | VIVE Flow / Adreno 615 / Wave Runtime 4.5.0 の実測制約、Cylinder 幾何仕様、Sill プロトコルと AAC-ELD `esds` |

---

## 開発・検証コマンド

```bash
make format      # Shell (shfmt), C++ (clang-format), Kotlin (ktlint) を一括整形
make test        # C++ ホスト単体テスト (ASan/UBSan) + Kotlin 純粋 JVM 単体テスト
make check       # 全 7 品質ゲート実行 (format, shellcheck, clang-tidy, tests, Android Lint, Debug & Release APK)
make build-sill  # third_party/sill から SillHost をビルドして bin/SillHost へ配置
make bench       # Release APK を実機へデプロイし 75.0 Hz (miss75=0) を計測
```

---

## ライセンス・サードパーティコンポーネント

- **本リポジトリ**: [MIT License](LICENSE)
- **[Sill](https://github.com/Saffsanity/sill)** (`third_party/sill`, Apache License 2.0): macOS 画面キャプチャ、仮想ディスプレイ生成、VideoToolbox HEVC、AAC-ELD 音声、ホストサーバ (`SillHost`)。
- **HTC Wave Native SDK `5.6.0`**: HTC が別途配布しているプロプライエタリ SDK。ビルド時に必要で、本リポジトリには含まれません。
