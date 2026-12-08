# Setup & Operations Guide

**English** | [日本語](setup.ja.md)

Detailed instructions for building the Android VR client, compiling the pinned `SillHost` binary, configuring macOS permissions, and operating VIVE Flow Virtual Desktop.

---

## 1. Prerequisites

### Hardware
- **HTC VIVE Flow** (Android 9 / API 28, Wave Runtime 4.5.0+) with USB Developer Mode enabled
- **Mac** running **macOS 14.0+** (Apple Silicon recommended for ScreenCaptureKit + VideoToolbox HEVC)
- **USB-C data cable** connecting the Mac and VIVE Flow (USB 2.0 / 3.0 data-capable)

### Software
- **Xcode Command Line Tools** (`swift` 5.9+): `xcode-select --install`
- **JDK 17+** (Android Studio bundled JBR or OpenJDK 17+)
- **Android SDK & NDK** (`compileSdk 36`, `platform-tools` / `adb`, CMake `3.22+` / `3.31+`)
- **HTC Wave Native SDK `5.6.0`** (proprietary SDK; not bundled in this repository)
- *(Optional, for `make check` / `make format`)*: `cmake`, `clang-format`, `llvm` (`clang-tidy`), `shfmt`, `shellcheck`

---

## 2. Obtaining & Configuring HTC Wave Native SDK 5.6.0

Because HTC's Wave Native SDK is distributed under HTC's SDK license, this repository does not redistribute its headers or binaries.

1. Download **VIVE Wave Native SDK `5.6.0`** from the [HTC Developer Portal](https://developer.vive.com/resources/vive-wave/).
2. Extract the archive and locate the local Maven repository directory containing `com/htc/vr/wvr_client/5.6.0/wvr_client-5.6.0.aar` (typically `wave_5.6.0_native/repo`).
3. Configure the repository path using **any one** of the following three methods:

   - **Option A (`client/local.properties`, recommended)**:
     ```bash
     cp client/local.properties.example client/local.properties
     ```
     Edit `client/local.properties` and set:
     ```properties
     sdk.dir=/path/to/Android/sdk
     wave.sdk.repo=/path/to/wave_5.6.0_native/repo
     ```
   - **Option B (Environment variable)**:
     ```bash
     export WAVE_SDK_REPO=/path/to/wave_5.6.0_native/repo
     ```
   - **Option C (Local directory inside the workspace, gitignored)**:
     Copy or symlink the `repo/` directory to `third_party/wave_sdk/repo/`.

Gradle automatically extracts the C headers (`include/`) and `arm64-v8a` shared library (`libwvr_api.so`) from `wvr_client-5.6.0.aar` during the build.

---

## 3. Building the Mac Host (`SillHost`)

The Mac streaming server is [Sill](https://github.com/Saffsanity/sill) (Apache-2.0), pinned to a tested commit under `third_party/sill`.

```bash
# If you did not clone with --recursive:
git submodule update --init -- third_party/sill

# Build Release SillHost and install to bin/SillHost (gitignored)
make build-sill
```

`scripts/build-sill.sh` records the pinned commit hash in `bin/.sill-build-rev` and skips rebuilding when already up to date. Available options:

```bash
./scripts/build-sill.sh --release     # Default Release build
./scripts/build-sill.sh --debug       # Debug build
./scripts/build-sill.sh --force       # Rebuild even if up to date
./scripts/build-sill.sh --clean       # Clean third_party/sill/.build and rebuild
./scripts/build-sill.sh --clean-only  # Remove build artifacts only
```

### macOS Permissions for `SillHost`
On first run, macOS will prompt for:
1. **Screen & System Audio Recording** — required by ScreenCaptureKit to capture your desktop (or virtual display) and system audio. Grant permission to the terminal app launching `start-host-usb.sh` (e.g. Terminal, iTerm2, Ghostty).
2. **Accessibility** — optional, only needed if forwarding pointer/keyboard input to macOS.

---

## 4. Building & Installing the VIVE Flow Client

1. Enable **Developer Options / USB Debugging** on VIVE Flow and connect it to your Mac via USB-C.
2. Verify ADB detects the headset:
   ```bash
   adb devices
   ```
3. Build and install the R8-minified Release APK:
   ```bash
   make deploy-release
   ```
   Or build without installing:
   ```bash
   make build
   ```

### Release Signing (Optional)
By default, `assembleRelease` signs with the local debug keystore for sideloading convenience. To sign with your own release keystore, configure either `client/local.properties` or environment variables:

```properties
release.storeFile=/path/to/release.keystore
release.storePassword=...
release.keyAlias=...
release.keyPassword=...
```

Environment variable equivalents: `VFD_KEYSTORE_FILE`, `VFD_KEYSTORE_PASSWORD`, `VFD_KEY_ALIAS`, `VFD_KEY_PASSWORD`.

---

## 5. Starting a USB Session

```bash
# Recommended balanced profile (1440x900 @2x = 2880x1800 60fps + AAC-ELD audio)
make host
```

`scripts/start-host-usb.sh` automatically:
1. Verifies `bin/SillHost` matches `third_party/sill` (building it if missing or stale)
2. Starts `SillHost` with a VIVE Flow-tuned virtual display profile
3. Establishes `adb reverse tcp:17455 tcp:<host_port>` and continuously restores the tunnel if the USB cable is unplugged and reconnected

### Display Profiles

| Profile | Virtual Display | Output Resolution | Best For |
|---|---|---|---|
| `reading` | `1280x720@2:60` | `2560×1440` | Largest, sharpest text (code, docs, terminals) |
| `balanced` *(default)* | `1440x900@2:60` | `2880×1800` | General daily work |
| `wide` | `1600x900@2:60` | `3200×1800` | Side-by-side editor + browser |
| `ultrawide` | `1920x800@2:60` | `3840×1600` | Curved dual-window layout |
| `native` | Physical display | Mac screen | Mirroring an existing physical monitor |

Additional flags:
```bash
./scripts/start-host-usb.sh --profile reading --auto-launch
./scripts/start-host-usb.sh --no-audio         # Video only
./scripts/start-host-usb.sh --synthetic        # Built-in 60fps test pattern & tone (no screen capture permission needed)
./scripts/start-host-usb.sh --serial <id>      # Target a specific ADB serial
./scripts/start-host-usb.sh --no-build         # Skip scripts/build-sill.sh check
```

---

## 6. ADB Control CLI & Benchmarks

All settings are accessible inside VR via the Quick Settings HUD (`Menu` short press). For scripting or debugging from macOS, `scripts/control-flow.sh` exposes the same controls over ADB broadcasts:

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

### Quality Gates & Device Benchmark

```bash
make format    # Auto-format Shell (shfmt), C++ (clang-format), Kotlin (ktlintFormat)
make test      # Run C++ ASan/UBSan host unit tests + Kotlin pure-JVM unit tests
make check     # Run all 7 quality gates (format, lint, static analysis, tests, Debug & Release APKs)
make bench     # Deploy Release APK and verify 75.0 Hz (miss75=0) on a connected VIVE Flow
```

---

## 7. Troubleshooting

- **Stuck on the USB waiting status card**:
  - Confirm `adb devices` shows `device` (not `unauthorized` or empty).
  - Confirm `start-host-usb.sh` printed `USB tunnel ready: VIVE Flow 127.0.0.1:17455 -> Mac 127.0.0.1:<port>`.
  - Try `./scripts/start-host-usb.sh --synthetic` to isolate ScreenCaptureKit permission issues from USB/decoding issues.
- **5K Retina resolution rejected / auto-downscaled**:
  - VIVE Flow's hardware HEVC decoder (`OMX.qcom.video.decoder.hevc`) caps at `4096×2304`. When streaming a 5K physical display at `@2x`, the client automatically requests `captureScale=1` (`@1x`) or you can launch with `--profile balanced` to create a dedicated `2880×1800` virtual display.
- **No audio in headset**:
  - Verify macOS **Screen & System Audio Recording** permission is granted to your terminal app and `--no-audio` is not set.
  - Open the VR HUD (`Menu` short press) and confirm the audio tile shows `ON (AAC-ELD)`.
- **App pauses when taking off the headset**:
  - Intentional. The client uses three-way off-head detection (Activity lifecycle, Wave `RenderingToBePaused`, and 75Hz render heartbeat) to pause audio and TCP streaming immediately when removed, and resumes automatically when put back on.
