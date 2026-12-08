# セットアップ・運用ガイド

Android VR クライアントのビルド、`SillHost` バイナリのコンパイル、macOS 権限設定、および日常運用の詳細手順です。

[English](setup.md) | **日本語**

---

## 1. 前提条件

### ハードウェア
- **HTC VIVE Flow**（Android 9 / API 28, Wave Runtime 4.5.0 以上、USB デバッグ有効化済み）
- **macOS 14.0 以上** 搭載の Mac（ScreenCaptureKit + VideoToolbox HEVC のため Apple Silicon 推奨）
- **データ転送対応 USB-C ケーブル**（Mac と VIVE Flow を接続）

### ソフトウェア
- **Xcode Command Line Tools**（`swift` 5.9 以上）: `xcode-select --install`
- **JDK 17 以上**（Android Studio 同梱 JBR または OpenJDK 17+）
- **Android SDK & NDK**（`compileSdk 36`, `platform-tools` / `adb`, CMake `3.22+` / `3.31+`）
- **HTC Wave Native SDK `5.6.0`**（プロプライエタリ SDK のため別途入手）
- *（任意・`make check` / `make format` 実行時）*: `cmake`, `clang-format`, `llvm` (`clang-tidy`), `shfmt`, `shellcheck`

---

## 2. HTC Wave Native SDK 5.6.0 の入手と設定

HTC Wave Native SDK は HTC のライセンス下で配布されているため、本リポジトリにはヘッダやバイナリを再配布していません。

1. [HTC Developer Portal](https://developer.vive.com/resources/vive-wave/) から **VIVE Wave Native SDK `5.6.0`** をダウンロードして展開します。
2. 展開先から `com/htc/vr/wvr_client/5.6.0/wvr_client-5.6.0.aar` を含むローカル Maven リポジトリディレクトリ（通常 `wave_5.6.0_native/repo`）を確認します。
3. 次の **いずれか 1 つ** の方法でパスを指定します。

   - **方法 A（`client/local.properties`・推奨）**:
     ```bash
     cp client/local.properties.example client/local.properties
     ```
     `client/local.properties` を開き、以下を記入します。
     ```properties
     sdk.dir=/path/to/Android/sdk
     wave.sdk.repo=/path/to/wave_5.6.0_native/repo
     ```
   - **方法 B（環境変数）**:
     ```bash
     export WAVE_SDK_REPO=/path/to/wave_5.6.0_native/repo
     ```
   - **方法 C（リポジトリ内配置・`.gitignore` 対象）**:
     `repo/` ディレクトリを `third_party/wave_sdk/repo/` へ配置またはシンボリックリンクします。

ビルド時に Gradle が `wvr_client-5.6.0.aar` から C ヘッダ（`include/`）と `arm64-v8a` 共有ライブラリ（`libwvr_api.so`）を自動展開します。

---

## 3. Mac ホスト（`SillHost`）のビルド

Mac 側ホストサーバには、バージョン固定のサブモジュール `third_party/sill`（[Sill](https://github.com/Saffsanity/sill), Apache-2.0）を使用します。

```bash
# --recursive なしでクローンした場合:
git submodule update --init -- third_party/sill

# Release 構成で SillHost をビルドし bin/SillHost (gitignored) へ配置
make build-sill
```

`scripts/build-sill.sh` はビルド時のコミットハッシュを `bin/.sill-build-rev` に記録するため、同一バージョンがビルド済みなら再ビルドをスキップします。

```bash
./scripts/build-sill.sh --release     # Release ビルド（デフォルト）
./scripts/build-sill.sh --debug       # Debug ビルド
./scripts/build-sill.sh --force       # 最新でも強制再ビルド
./scripts/build-sill.sh --clean       # third_party/sill/.build と bin/SillHost を削除して再ビルド
./scripts/build-sill.sh --clean-only  # ビルド成果物の削除のみ
```

### macOS の権限設定
初回起動時、以下の権限許可が必要です。
1. **画面収録とシステムオーディオ録音**: ScreenCaptureKit によるデスクトップおよびシステム音声のキャプチャに必要です。`start-host-usb.sh` を実行するターミナルアプリ（Terminal, iTerm2, Ghostty 等）へ許可してください。
2. **アクセシビリティ**: 任意（macOS 側へポインタ／キーボード入力を転送する場合のみ必要）。

---

## 4. VIVE Flow クライアントのビルドとインストール

1. VIVE Flow で **開発者オプション / USB デバッグ** を有効にし、Mac と USB-C で接続します。
2. `adb devices` でデバイスが `device` として認識されていることを確認します。
3. R8 最適化済み Release APK をビルド＆インストールします。
   ```bash
   make deploy-release
   ```
   インストールせずビルドのみ行う場合:
   ```bash
   make build
   ```

### Release 署名（任意）
デフォルトではサイドロード用にローカルのデバッグキーストアで署名されます。独自のリリースキーストアを使う場合は `client/local.properties` または環境変数で指定します。

```properties
release.storeFile=/path/to/release.keystore
release.storePassword=...
release.keyAlias=...
release.keyPassword=...
```

環境変数: `VFD_KEYSTORE_FILE`, `VFD_KEYSTORE_PASSWORD`, `VFD_KEY_ALIAS`, `VFD_KEY_PASSWORD`

---

## 5. USB セッションの起動

```bash
# 推奨の balanced プロファイル (1440x900 @2x = 2880x1800 60fps + AAC-ELD 音声)
make host
```

`scripts/start-host-usb.sh` は以下を自動で行います。
1. `bin/SillHost` が `third_party/sill` の固定コミットと一致しているか確認（未ビルド・古い場合は自動ビルド）
2. 指定プロファイルの仮想ディスプレイ付きで `SillHost` を起動
3. `adb reverse tcp:17455 tcp:<host_port>` を張り、USB ケーブルを抜き差ししても自動で再接続

### ディスプレイプロファイル

| プロファイル | 仮想ディスプレイ指定 | 出力解像度 | 用途 |
|---|---|---|---|
| `reading` | `1280x720@2:60` | `2560×1440` | 文字を大きくくっきり表示（コード・文書・ターミナル） |
| `balanced` *（既定）* | `1440x900@2:60` | `2880×1800` | 日常作業向け標準 |
| `wide` | `1600x900@2:60` | `3200×1800` | エディタ＋ブラウザ並置 |
| `ultrawide` | `1920x800@2:60` | `3840×1600` | 曲面 2 ウィンドウ構成 |
| `native` | 物理ディスプレイ | Mac 実画面 | 既存モニタの直接ミラーリング |

その他のオプション:
```bash
./scripts/start-host-usb.sh --profile reading --auto-launch
./scripts/start-host-usb.sh --no-audio         # 映像のみ（音声無効）
./scripts/start-host-usb.sh --synthetic        # 内蔵 60fps テストパターン＆トーン（画面収録権限不要）
./scripts/start-host-usb.sh --serial <id>      # ADB シリアルを明示指定
./scripts/start-host-usb.sh --no-build         # scripts/build-sill.sh によるビルドチェックをスキップ
```

---

## 6. ADB 制御 CLI とベンチマーク

通常設定はすべて VR 内 HUD（`Menu` 短押し）から操作できますが、スクリプト制御や検証用に `scripts/control-flow.sh` でも同じ操作を行えます。

```bash
./scripts/control-flow.sh status
./scripts/control-flow.sh recenter
./scripts/control-flow.sh hud [open|close|toggle]
./scripts/control-flow.sh preset [reading|balanced|wide]
./scripts/control-flow.sh shape [quad|cylinder|toggle]
./scripts/control-flow.sh layout <dist_m> <width_m> [radius_m]
./scripts/control-flow.sh filter [auto|2560|2048|1600]
./scripts/control-flow.sh bg [dark|twilight|black|next]
./scripts/control-flow.sh tracking [6dof|3dof|toggle]
./scripts/control-flow.sh direct-pad [on|off|toggle]
./scripts/control-flow.sh lang [en|ja|auto]
./scripts/control-flow.sh next-display
./scripts/control-flow.sh scale [1|2]
./scripts/control-flow.sh bitrate [4|8|15|25|40|80|150]
./scripts/control-flow.sh audio [on|off|mute|unmute|cycle]
./scripts/control-flow.sh reset
```

### 品質チェック・実機ベンチマーク

```bash
make format    # Shell (shfmt), C++ (clang-format), Kotlin (ktlintFormat) の自動整形
make test      # C++ ASan/UBSan ホスト単体テスト + Kotlin 純粋 JVM 単体テスト
make check     # 全 7 品質ゲート一括実行 (format, lint, 静的解析, テスト, Debug & Release APK)
make bench     # Release APK を実機デプロイして 75.0 Hz (miss75=0) を検証
```

---

## 7. トラブルシューティング

- **USB 接続待機カードのまま変わらない**:
  - `adb devices` の状態が `device`（`unauthorized` や空ではないこと）を確認してください。
  - `start-host-usb.sh` が `USB tunnel ready: VIVE Flow 127.0.0.1:17455 -> Mac 127.0.0.1:<port>` を出力しているか確認してください。
  - `./scripts/start-host-usb.sh --synthetic` を試すと、ScreenCaptureKit 権限の問題と USB/デコードの問題を切り分けられます。
- **5K Retina 画面で解像度が自動縮小される**:
  - VIVE Flow の HEVC ハードウェアデコーダ（`OMX.qcom.video.decoder.hevc`）の上限は `4096×2304` です。5K 物理画面を `@2x` で送ろうとした場合はクライアントが自動で `captureScale=1`（`@1x`）へ切り替えます。高精細で使うには `--profile balanced` の仮想ディスプレイ（`2880×1800`）を推奨します。
- **ヘッドセットから音が出ない**:
  - 実行元ターミナルに macOS の **画面収録とシステムオーディオ録音** 権限があること、`--no-audio` が付いていないことを確認してください。
  - VR 内 HUD（`Menu` 短押し）の **サウンド** タイルが `ON (AAC-ELD)` になっているか確認してください。
- **ヘッドセットを外すと止まる**:
  - 仕様です。Activity ライフサイクル・Wave `RenderingToBePaused`・75 Hz レンダー心拍の 3 系統で未装着を検知し、音声と通信を即時停止します。再装着すると自動で再開します。
