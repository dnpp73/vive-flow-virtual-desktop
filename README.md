<div align="center">
  <img src="assets/app-icon.png" alt="VIVE Flow Desktop Icon" width="96" height="96" />
  <h1>VIVE Flow Virtual Desktop</h1>
  <p>
    USB-tethered macOS virtual desktop client for <strong>HTC VIVE Flow</strong> — native 75 Hz rendering, hardware HEVC streaming, AAC-ELD stereo audio, and zero third-party runtime dependencies.
  </p>
  <p>
    <strong>English</strong> | <a href="README.ja.md">日本語</a>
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

## Overview

**VIVE Flow Virtual Desktop** streams a dedicated HiDPI macOS virtual display (or your physical Mac screen) and system audio to **HTC VIVE Flow** over a single USB-C cable (`adb reverse`), using [Sill](https://github.com/Saffsanity/sill) (`SillHost`, Apache-2.0) on the Mac side and a native OpenGL ES 3.0 / Wave SDK client on the headset.

It is built specifically around VIVE Flow's hardware characteristics — Snapdragon XR1 / Adreno 615, `1600×1600` per-eye 75 Hz LCD (~16 PPD), and Wave Runtime's single-buffer ATW — prioritizing steady frame pacing, crisp text legibility, and comfortable long coding/reading sessions.

### Key Capabilities

- **75.0 Hz frame pacing (`miss75 = 0`)**:
  - Late-latching 3-stage render loop: pose-independent 2D video blit first, `WVR_GetSyncPose` immediately before submission, and fixed 3-layer submission (`256×256` optical-infinity horizon background + `Opaque` Desktop Overlay) to stay strictly inside Adreno 615's `6.67 ms` per-eye ATW budget.
  - Lock-free Kotlin ↔ C++17 IPC via 64-bit packed atomics, wait-free SPSC event ring, and double-buffered Direct `ByteBuffer` shared memory.
- **Readable text at ~16 PPD**:
  - Dynamically picks the intermediate 2D layer width (`1600` / `2048` / `2560`) from the current viewing angle so Wave ATW stays inside its `< 2×` bilinear window, paired with a 4-tap Rotated-Grid Supersampling (RGSS) prefilter and `4×` anisotropic filtering.
  - Supports both flat (`Quad`) and curved (`Cylinder`) screens with zero-roll spherical positioning and three built-in workspace presets (`Reading`, `Balanced`, `Wide`).
- **Low-latency HEVC video & 48 kHz AAC-ELD audio**:
  - Hardware `OMX.qcom.video.decoder.hevc` decoding with a pooled, reference-safe frame queue and automatic recovery on codec errors.
  - Low-latency 48 kHz stereo audio decoded from Sill's AAC-ELD stream (`esds` cookie parser + FDK-AAC) with instant hardware silence on mute or headset removal.
- **Self-contained VR HUD & 3DoF controller UX**:
  - Connection status card, 2.2 s micro-toasts, and a 10-tile Quick Settings tray composited directly inside the Desktop FBO (zero extra Wave compositor layers).
  - Trigger-guarded spatial resizing to prevent accidental touchpad gestures, plus instant `6DoF ⇔ 3DoF (Seated)` switching.
- **Automatic off-head pause**:
  - Detects headset removal via Activity lifecycle, Wave `RenderingToBePaused`, and 75 Hz render heartbeat monitoring; pauses audio and USB streaming immediately and resumes on re-wear.
- **Minimal dependencies**:
  - The Android APK depends solely on HTC's Wave Native SDK (`wvr_client:5.6.0`) — no AndroidX, Compose, DI, or third-party JSON/HTTP libraries.

---

## Quick Start

> For full prerequisites, macOS permissions, signing, and troubleshooting, see [docs/setup.md](docs/setup.md).

### 1. Clone with the pinned Sill submodule

```bash
git clone --recursive <repository-url>
cd vive-flow-virtual-desktop
```

### 2. Configure HTC Wave Native SDK 5.6.0

Download **VIVE Wave Native SDK 5.6.0** from the [HTC Developer Portal](https://developer.vive.com/resources/vive-wave/) (proprietary; not bundled in this repo), then copy the template and set the path to its local Maven `repo/` directory:

```bash
cp client/local.properties.example client/local.properties
# Edit client/local.properties:
#   sdk.dir=/path/to/Android/sdk
#   wave.sdk.repo=/path/to/wave_5.6.0_native/repo
```

### 3. Build & install the VR client on VIVE Flow

Connect VIVE Flow over USB-C with Developer Mode enabled:

```bash
make deploy-release
```

### 4. Start the Mac host over USB

```bash
# Automatically builds bin/SillHost from third_party/sill if needed,
# starts a 1440x900@2x (2880x1800) 60fps virtual display + audio,
# and maintains adb reverse across USB unplug/replug.
make host
```

Switch display profiles as needed:

```bash
./scripts/start-host-usb.sh --profile reading --auto-launch    # 1280x720@2x (largest text)
./scripts/start-host-usb.sh --profile wide --auto-launch       # 1600x900@2x (multi-pane)
./scripts/start-host-usb.sh --profile ultrawide --auto-launch  # 1920x800@2x (curved dual-window)
./scripts/start-host-usb.sh --profile native --auto-launch     # Mirror physical Mac display
```

---

## Controller Controls

Designed for VIVE Flow's official 3DoF controller:

| Input | HUD Closed (Desktop Mode) | HUD Open (Quick Settings Tray) |
|---|---|---|
| **Menu short press** (`< 0.55 s`) | Open Quick Settings HUD | Close HUD (also auto-closes after 15 s idle) |
| **Menu long press** (`≥ 0.55 s`) or **Trigger + Menu** | Toggle **6DoF ⇔ 3DoF (Seated)** + recenter | Close HUD, toggle 6DoF ⇔ 3DoF + recenter |
| **Hold Trigger + move wrist** | Reposition screen (zero-roll yaw/pitch) | — |
| **Hold Trigger + Touchpad slide** | Up/Down: distance (`0.75–3.20 m`) · Left/Right: width (`0.80–3.40 m`) | — |
| **Hold Trigger + D-Pad** | Step distance / width by `±0.15 m` | — |
| **D-Pad / Touchpad swipe** | Disabled by default (`direct-pad on` enables standalone resize) | Move focus across 2×5 tiles |
| **Touchpad center click** | **Recenter** screen in front of view | Activate / cycle selected tile |
| **Trigger click** | — | Activate / cycle selected tile |

**Quick Settings Tray tiles (2×5)**:
- **Row 1**: `Recenter` · `Tracking (6DoF / 3DoF)` · `Shape (Cylinder / Quad)` · `Workspace Preset (Reading / Balanced / Wide)` · `Next Mac Display`
- **Row 2**: `Mac Scale (@2x / @1x)` · `Bitrate (15 / 25 / 40 / 80 Mbps)` · `Text Filter (Auto RGSS / 2560 / 2048 / 1600)` · `Audio (ON / Mute / Host OFF)` · `Background (Horizon Dark / Twilight / Black)`

---

## Documentation

Technical internals are separated into focused documents under `docs/`:

| Document | Contents |
|---|---|
| [docs/setup.md](docs/setup.md) ([日本語](docs/setup.ja.md)) | Prerequisites, Wave SDK setup, macOS permissions, display profiles, ADB CLI, troubleshooting |
| [docs/architecture.md](docs/architecture.md) ([日本語](docs/architecture.ja.md)) | System diagram, C++17 & Kotlin module layout, lock-free IPC, RGSS text filtering, quality gates |
| [docs/hardware-notes.md](docs/hardware-notes.md) ([日本語](docs/hardware-notes.ja.md)) | Measured VIVE Flow / Adreno 615 / Wave Runtime 4.5.0 constraints, Cylinder math, Sill wire & AAC-ELD `esds` notes |

---

## Development & Verification

```bash
make format      # Format Shell (shfmt), C++ (clang-format), Kotlin (ktlint)
make test        # Run C++ ASan/UBSan host unit tests + Kotlin pure-JVM unit tests
make check       # Run all 7 quality gates (format, shellcheck, clang-tidy, tests, Android Lint, Debug & Release APKs)
make build-sill  # Build SillHost from pinned third_party/sill into bin/SillHost
make bench       # Deploy Release APK and verify steady 75.0 Hz (miss75=0) on a connected headset
```

---

## License & Third-Party Components

- **This repository**: Licensed under the [MIT License](LICENSE).
- **[Sill](https://github.com/Saffsanity/sill)** (`third_party/sill`, Apache License 2.0): macOS capture, virtual display, VideoToolbox HEVC, AAC-ELD audio, and streaming server (`SillHost`).
- **HTC Wave Native SDK `5.6.0`**: Proprietary SDK provided separately by HTC; required at build time and not redistributed in this repository.
