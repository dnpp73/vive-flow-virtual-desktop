# Architecture

**English** | [日本語](architecture.ja.md)

This document describes the runtime architecture, threading model, rendering pipeline, and module boundaries of **VIVE Flow Virtual Desktop**.

- **Client target**: HTC VIVE Flow (`htc_hue`, Android 9 / API 28, Snapdragon XR1 / Adreno 615, `1600×1600`/eye 75 Hz LCD, Wave Runtime `4.5.0`, Wave Native SDK `5.6.0`)
- **Host target**: macOS 14+ (Apple Silicon recommended) running pinned [Sill](https://github.com/Saffsanity/sill) (`SillHost`, Apache-2.0) over USB (`adb reverse`)

---

## 1. Design Principles

1. **Minimal runtime footprint**:
   - The Android client depends solely on `com.htc.vr:wvr_client:5.6.0`. No AndroidX, Compose, DI frameworks, or third-party JSON/HTTP libraries are bundled.
   - Control JSON, Sill 14-byte wire framing, MP4 `esds` AAC-ELD extraction, pooled video buffering, and state machines are written in plain Kotlin and C++17 so core logic builds and runs cleanly in fast host/JVM unit tests.
2. **Lock-free 75 Hz render thread**:
   - The Wave render thread (`vrMain`, `nice = -8`) never acquires Java monitor locks (such as `Handler.post` / `MessageQueue`) and never allocates heap memory per frame.
   - Cross-thread state uses 64-bit packed atomics (pointer state, video size, HUD revision), a wait-free SPSC ring buffer (controller UI events), and double-buffered Direct `ByteBuffer` shared memory (HUD RGBA pixels).
3. **Reference-safe video buffering & Nyquist-bounded scaling**:
   - Low-latency VideoToolbox HEVC chains inter-frame P-slices; dropping individual P-frames before decoding corrupts the DPB until the next IDR. `ReferenceSafeFrameQueue` only fast-forwards on newly arrived IDR frames and flushes + requests a fresh IDR on overflow.
   - Instead of post-process sharpening shaders that exceed Adreno 615's 75 Hz budget, text clarity is solved via view-adaptive layer sizing combined with a 4-tap Rotated-Grid Supersampling (RGSS) prefilter and `4×` anisotropic filtering.
4. **Pure domain logic separated from hardware APIs**:
   - C++ spatial math, VSync pacing, and controller state transitions have zero Wave/GLES/JNI includes and are tested natively on macOS with AddressSanitizer and UndefinedBehaviorSanitizer.

---

## 2. System Overview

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

## 3. Module Layout

### 3.1 C++17 Real-Time VR Layer (`client/app/src/main/jni/`)

| Module | Files | Dependencies | Responsibilities & Invariants |
|---|---|---|---|
| **Common** | [`common/types.h`](../client/app/src/main/jni/common/types.h), [`common/log.h`](../client/app/src/main/jni/common/log.h) | Pure C++17 | Math types (`Vec3`, `Quat`, `Pose3D`, `Mat4`), preset enums, `UiEvent`, `RenderTelemetrySnapshot`, portable logging. |
| **Shared State** | [`core/shared_state.h`](../client/app/src/main/jni/core/shared_state.h) | Pure C++17 | Power-of-two wait-free `SpscRing<T, N>`, 64-bit tear-free atomic packers (`packPointerState`, `packVideoSize`, `packHudState`), double-buffered telemetry snapshot. |
| **Frame Pacer** | [`core/frame_pacer.h`](../client/app/src/main/jni/core/frame_pacer.h), [`core/frame_pacer.cpp`](../client/app/src/main/jni/core/frame_pacer.cpp) | Pure C++17 | Enters `vsyncProtectMode` (37.5 Hz desktop blit) on `>15.2 ms` frames with 20-frame clean hysteresis exit; detects `>200 ms` off-head pauses to re-assert `PerfLevel Maximum`; computes 2 s telemetry windows. |
| **Workspace Geometry** | [`input/desktop_workspace.h`](../client/app/src/main/jni/input/desktop_workspace.h), [`input/desktop_workspace.cpp`](../client/app/src/main/jni/input/desktop_workspace.cpp) | Pure C++17 | Zero-roll spherical `ScreenAnchor`, recenter pitch deadzone (`0.17 rad`) and clamp (`±0.40 rad`), Wave `Cylinder` center-axis offset (`dist - radius`, `size.z = 1.0f`, arc `<= 2.6 rad`), FoV-based layer width calculator. |
| **Controller Logic** | [`input/controller_logic.h`](../client/app/src/main/jni/input/controller_logic.h), [`input/controller_logic.cpp`](../client/app/src/main/jni/input/controller_logic.cpp) | Pure C++17 | Separates Desktop spatial mode from 2×5 HUD grid mode; handles `Menu` short/long press, Trigger-guarded touchpad slide (`0.06f` deadzone + `>=0.55f` spike rejection), and 15 s idle HUD auto-close. |
| **Wave Input Adapter** | [`input/wvr_controller.h`](../client/app/src/main/jni/input/wvr_controller.h), [`input/wvr_controller.cpp`](../client/app/src/main/jni/input/wvr_controller.cpp) | Wave SDK | Registers and polls VIVE Flow's verified physical inputs (`Trigger`, `Touchpad`, `Menu`, `DPad_*`), haptics, and battery percentage. |
| **GL Utilities** | [`render/gl_shader_utils.h`](../client/app/src/main/jni/render/gl_shader_utils.h), [`render/gl_shader_utils.cpp`](../client/app/src/main/jni/render/gl_shader_utils.cpp) | GLES 3.0 / Wave | Shader compilation/linking, `GL_EXT_texture_filter_anisotropic` capability query, Wave `TextureQueue` FBO creation. |
| **Desktop Renderer** | [`render/desktop_renderer.h`](../client/app/src/main/jni/render/desktop_renderer.h), [`render/desktop_renderer.cpp`](../client/app/src/main/jni/render/desktop_renderer.cpp) | GLES 3.0 / Wave | `OES → 2D` blit, 4-tap RGSS downscale prefilter, `4×` anisotropic filtering, cursor/grid/border glow, `glInvalidateFramebuffer`, `glFinish()` synchronization prior to queue release. |
| **HUD Renderer** | [`render/hud_renderer.h`](../client/app/src/main/jni/render/hud_renderer.h), [`render/hud_renderer.cpp`](../client/app/src/main/jni/render/hud_renderer.cpp) | GLES 3.0 | Maintains a `1024×384` RGBA8 `GL_TEXTURE_2D` uploaded via `glTexSubImage2D` only when dirty, composited inside the active Desktop FBO with premultiplied alpha (`GL_ONE, GL_ONE_MINUS_SRC_ALPHA`, FBO α=1.0). |
| **Horizon Renderer** | [`render/horizon_renderer.h`](../client/app/src/main/jni/render/horizon_renderer.h), [`render/horizon_renderer.cpp`](../client/app/src/main/jni/render/horizon_renderer.cpp) | GLES 3.0 / Wave | Renders translation-free optical-infinity horizon gradients into `256×256` eye buffers using a pre-baked `1×512` 1D LUT. |
| **VR Engine & JNI** | [`core/vr_engine.cpp`](../client/app/src/main/jni/core/vr_engine.cpp), [`core/jni_bridge.cpp`](../client/app/src/main/jni/core/jni_bridge.cpp) | Wave / GLES / JNI | Late-latching Stage 1→2→3 loop, 0.35 s debounced layer resize, fixed 3-layer submission, leak-free `GlobalRef` lifecycle (`nativeShutdown()`). |

### 3.2 Kotlin Session, Media & HUD Layer (`client/app/src/main/java/org/dnpp/viveflowdesktop/`)

| Package / Files | Android Dependencies | Responsibilities |
|---|---|---|
| [`MainActivity.kt`](../client/app/src/main/java/org/dnpp/viveflowdesktop/MainActivity.kt), [`NativeBridge.kt`](../client/app/src/main/java/org/dnpp/viveflowdesktop/NativeBridge.kt), [`KeepForJni.kt`](../client/app/src/main/java/org/dnpp/viveflowdesktop/KeepForJni.kt) | Android / Wave | Thin Activity lifecycle wrapper and single `@KeepForJni`-annotated JNI boundary. |
| [`config/AppSettings.kt`](../client/app/src/main/java/org/dnpp/viveflowdesktop/config/AppSettings.kt), [`config/SettingsStore.kt`](../client/app/src/main/java/org/dnpp/viveflowdesktop/config/SettingsStore.kt) | Pure Kotlin (+ thin `SharedPreferences` adapter) | Immutable validated settings across all 13 persisted options; testable via `InMemoryKeyValueBackend`. |
| [`protocol/MiniJson.kt`](../client/app/src/main/java/org/dnpp/viveflowdesktop/protocol/MiniJson.kt), [`protocol/SillProtocol.kt`](../client/app/src/main/java/org/dnpp/viveflowdesktop/protocol/SillProtocol.kt), [`protocol/AacEsdsParser.kt`](../client/app/src/main/java/org/dnpp/viveflowdesktop/protocol/AacEsdsParser.kt) | None (Pure Kotlin) | RFC-8259 JSON parser/serializer, 14-byte Sill framing, in-place 4B `hvcC → Annex-B` conversion, Apple 41-byte `esds` `AudioSpecificConfig` extraction. |
| [`network/SillTransport.kt`](../client/app/src/main/java/org/dnpp/viveflowdesktop/network/SillTransport.kt), [`network/SillClient.kt`](../client/app/src/main/java/org/dnpp/viveflowdesktop/network/SillClient.kt) | Minimal (`android.util.Log`) | Pluggable transport (`PlainTcpTransport`), pooled frame reads, exponential reconnect backoff (`400 ms → 3000 ms`), 1 Hz `PING` + `CLIENT_STATS`, `Goodbye` handling, 5K ceiling downscale request. |
| [`video/FrameBufferPool.kt`](../client/app/src/main/java/org/dnpp/viveflowdesktop/video/FrameBufferPool.kt), [`video/HevcDecoder.kt`](../client/app/src/main/java/org/dnpp/viveflowdesktop/video/HevcDecoder.kt), [`video/SurfaceBridge.kt`](../client/app/src/main/java/org/dnpp/viveflowdesktop/video/SurfaceBridge.kt) | `MediaCodec` / `SurfaceTexture` | Decoupled `HevcInputFeeder` and `HevcOutputDrain` threads (latest-frame-wins), Qualcomm low-latency hints, and automatic recovery if `HevcOutputDrain` faults. |
| [`audio/AacEldAudioPlayer.kt`](../client/app/src/main/java/org/dnpp/viveflowdesktop/audio/AacEldAudioPlayer.kt) | `MediaCodec` / `AudioTrack` | Decodes 48 kHz AAC-ELD stereo packets; holds `AudioTrack` in `AtomicReference` for 0 ms off-head pause/flush and instant mute. |
| [`session/SessionState.kt`](../client/app/src/main/java/org/dnpp/viveflowdesktop/session/SessionState.kt), [`session/SessionCoordinator.kt`](../client/app/src/main/java/org/dnpp/viveflowdesktop/session/SessionCoordinator.kt), [`session/DebugBroadcastController.kt`](../client/app/src/main/java/org/dnpp/viveflowdesktop/session/DebugBroadcastController.kt) | Android | Deterministic `SessionStateMachine`, three-way off-head guard, adaptive `16 ms`/`150 ms` watchdog, isolated ADB broadcast receiver. |
| [`ui/HudModel.kt`](../client/app/src/main/java/org/dnpp/viveflowdesktop/ui/HudModel.kt), [`ui/HudBitmapRenderer.kt`](../client/app/src/main/java/org/dnpp/viveflowdesktop/ui/HudBitmapRenderer.kt) | `HudModel` pure Kotlin / `Renderer` Android `Canvas` | Dirty-checked HUD state builder and pre-Y-flipped `1024×384` Canvas renderer writing into double-buffered Direct `ByteBuffer`s. |

---

## 4. Late-Latching 75 Hz Render Pipeline

Each iteration of `VrEngine::run()` executes three strictly ordered stages:

1. **Stage 1 (Pre-Pose GPU Work)**:
   - Poll HUD state; if visible and revision changed, upload `1024×384` RGBA pixels via `glTexSubImage2D` and mark the desktop layer dirty.
   - If a new video frame, pointer update, border highlight, or HUD update arrived (and `FramePacer` permits a blit), render `OES → 2D` Desktop Overlay (plus the 1-draw-call in-FBO HUD pass when visible) and call `glFlush()` so Adreno begins rasterizing immediately.
2. **Stage 2 (Late-Latch Pose & Input)**:
   - Call `WVR_GetSyncPose` as late as possible in the frame.
   - Step `ControllerLogic` with the fresh HMD and controller poses, updating atomic layout snapshots and pushing discrete UI events to the lock-free SPSC ring.
3. **Stage 3 (Eye Horizon + Fixed 3-Layer Submit)**:
   - Render both `256×256` eye horizon buffers using the exact same late-latched `hmdPose`.
   - Submit 3 layers (`Left Eye Content`, `Right Eye Content`, `Opaque Desktop Overlay`) to `WVR_SubmitFrameLayers`.

### Why In-FBO HUD Compositing Instead of a 4th Wave Layer

Although `WVR_GetMaxFrameLayerCount()` returns `4` on VIVE Flow, Wave Runtime 4.5.0 runs single-buffer front-buffer-racing ATW with a `6.67 ms` half-frame budget. Submitting a second translucent Overlay layer pushes per-eye ATW warp time to `7–8 ms`, starving the VSync checkpoint and hanging `WVR_SubmitFrameLayers` until `VRWatchDog` terminates the process. Compositing the HUD inside the already-bound Desktop FBO adds `0.00 ms` to ATW and completes on-chip in Adreno GMEM. See [hardware-notes.md](hardware-notes.md) for measured device limits.

---

## 5. Text Legibility Pipeline

At a typical virtual monitor distance of `1.5 m` and width of `1.6 m` (~56° horizontal FoV), VIVE Flow's `1600 px` per-eye panel (~100° FoV) allocates roughly `900 px` across the monitor. Sampling an un-mipmapped `2880×1800` texture directly in Wave ATW's single-tap `GL_LINEAR` pass minifies by `~3.2×` — well past the `2×` bilinear Nyquist limit — causing thin font strokes to shimmer during slow head motion.

To stay inside Nyquist without exceeding Adreno 615's frame budget:

1. **FoV-Adaptive Layer Width (`computeRecommendedLayerWidth`)**:
   - Computes $\theta = 2 \arctan(W / 2D)$ and $P_{\text{panel}} = 1600 \cdot (\theta / 100^\circ)$, selecting an intermediate 2D layer width near $1.55 \cdot P_{\text{panel}}$ (`1600`, `2048`, or `2560`, debounced `0.35 s` after layout drags finish).
   - Keeps Wave ATW's final `GL_LINEAR` minification within `1.5–1.7×` while cutting FBO/ATW memory bandwidth by 40–60% at standard viewing distances.
2. **4-Tap Rotated-Grid Supersampling (RGSS) Prefilter**:
   - When the incoming stream exceeds the intermediate layer by `> 8%`, `DesktopRenderer` averages four point-symmetric subpixel offsets $(\pm 0.125, \pm 0.375)$ and $(\mp 0.375, \pm 0.125)$ (pre-transformed by `uTexMatrix` on CPU) covering four distinct X and Y subpixel positions per output texel.
3. **4× Anisotropic Filtering**:
   - Enabled via `GL_EXT_texture_filter_anisotropic` on the 2D Desktop `TextureQueue` to preserve sharpness at oblique viewing angles and curved Cylinder edges.

---

## 6. Quality Gates

`make check` ([`scripts/check.sh`](../scripts/check.sh)) enforces seven automated checks:

| Gate | Tooling | Scope |
|---|---|---|
| 1. Shell | `shfmt -d -i 2 -ci` + `shellcheck -x` | All `scripts/*.sh` |
| 2. C++ Format | `clang-format --dry-run --Werror` | All JNI `.h` / `.cpp` (`.clang-format`, C++17, 100 cols) |
| 3. C++ Unit Tests | `CMake` + `CTest` (`-Werror` + **ASan / UBSan**) | 4 pure C++17 suites (`desktop_workspace`, `frame_pacer`, `controller_logic`, `shared_state`) |
| 4. C++ Static Analysis | `clang-tidy` (`.clang-tidy`) | `bugprone-*`, `performance-*`, `modernize-*` as errors |
| 5. Kotlin Format | `./gradlew ktlintCheck` | All `.kt` and `.kts` files (`.editorconfig`) |
| 6. Kotlin Tests & Lint | `./gradlew testDebugUnitTest lintRelease` | 5 pure-JVM unit test suites + `allWarningsAsErrors` + strict Android Lint |
| 7. Production Builds | `./gradlew assembleDebug assembleRelease` | Debug APK + R8-minified/shrunk Release APK (`proguard-rules.pro` + `@KeepForJni`) |

---

## 7. Future Directions

- **macOS Menu Bar Companion App**: Supervise the bundled `SillHost` binary and `adb` from a lightweight SwiftUI `MenuBarExtra` app (avoiding upstream `Sill` forks, since `SillHostCore` uses Swift `package` access).
- **Local 5 GHz Wi-Fi (`SillTransport` mTLS 1.3)**: Add a `Conscrypt` TLS 1.3 + ALPN `sill/1` transport and `NsdManager` (`_sill._tcp`) discovery, paired via Sill's 12-digit `PairingOffer` flow.
- **Per-session Mac speaker mute**: Use macOS 14.2+ Core Audio Process Tap (`CATapMutedWhenTapped`) to mute local Mac speakers only while streaming to VR.
- **Bluetooth keyboard/mouse forwarding**: Forward HID input from peripherals paired to VIVE Flow via Sill `kind 8 (InputEvent)`.
