# VIVE Flow Hardware, Wave Runtime & Sill Protocol Notes

**English** | [日本語](hardware-notes.ja.md)

Measured device characteristics, Wave SDK caveats, and wire-protocol details verified directly on **HTC VIVE Flow** (`htc_hue`, Android 9 / API 28, Snapdragon XR1 / Adreno 615, Wave Runtime `4.5.0`, Wave Native SDK `5.6.0`).

---

## 1. Display, GPU & Video Decoder Limits

| Property | Measured Value | Practical Impact |
|---|---|---|
| Physical panel | `1600×1600` per eye, `75.00 Hz` LCD (~100° FoV, ~16 PPD) | Frame budget `13.333 ms`; single-buffer ATW half-frame budget `6.667 ms`/eye. |
| Default Wave render target | `WVR_GetRenderTargetSize()` → `1440×1440` | Background eye buffers are sized at `256×256` since the horizon LUT has no high-frequency geometry; full sharpness is carried by the Desktop Overlay layer. |
| Hardware HEVC decoder | `OMX.qcom.video.decoder.hevc` | Max supported size **`4096×2304`**; measured throughput: `1920×1080 @ 254 fps`, `2560×1440 @ 144 fps`, `2880×1800 @ 101 fps`. 5K Retina streams (`5120×2880`) exceed the decoder ceiling and trigger automatic `captureScale=1` fallback. |
| Hardware AAC-ELD decoder | `OMX.google.aac.decoder` (FDK-AAC) | Decodes 48 kHz stereo AAC-ELD cleanly once raw `AudioSpecificConfig` (`F8E65000`) is extracted from Apple's 41-byte `esds` cookie. |
| Anisotropic filtering | `GL_EXT_texture_filter_anisotropic` up to `4.0×` | Enabled on the Desktop 2D `WVR_TextureQueue`. |

---

## 2. Wave Runtime 4.5.0 Specifics

### 2.1 `WVR_SubmitFrameLayers` Constraints
- **2D texture requirement**: `WVR_TextureLayerType_Overlay` requires `WVR_TextureTarget_2D` (cannot pass `GL_TEXTURE_EXTERNAL_OES` directly from `SurfaceTexture`). A single `OES → 2D` pass into a `WVR_TextureQueue` is mandatory.
- **Cylinder geometry convention**:
  - `poseTransform` specifies the **cylinder center axis**, not the screen surface. To place the curved surface at `distanceMeters` in front of the user, position the center axis at `distanceMeters - effectiveRadius`.
  - `size.z` must be set to **`1.0f`** (leaving `size.z = 0.0f` collapses the cylinder).
  - Clamp the horizontal arc angle (`width / radius <= 2.6 rad`) to keep the projection well-behaved.
- **Layer count limit in practice**: `WVR_GetMaxFrameLayerCount()` reports `4`, but submitting a 4th translucent Overlay layer pushes Adreno 615's single-buffer ATW pass to `7–8 ms` (over the `6.67 ms` per-eye budget), starving the VSync checkpoint and hanging `WVR_SubmitFrameLayers` until `VRWatchDog` kills the app (without returning an error code). Keep submissions fixed at **3 layers** (`Left Eye`, `Right Eye`, `Opaque Desktop Overlay`) and composite UI inside the Desktop FBO.

### 2.2 VSync, Performance Levels & ATW Tuning
- **Disable TimeWarp Stabilized Mode (`TWS`)**: Calling `WVR_EnableTimeWarpStabilizedMode(WVR_TimeWarpStabilizedMode_Off)` prevents the runtime from throttling below 75 Hz or adding extra frame-pacing latency.
- **Re-assert `PerfLevel Maximum` after off-head wake**: When the headset resumes from standby (`dt > 200 ms`), Wave resets GPU/CPU clocks unless `WVR_SetPerformanceLevels(WVR_PerfLevel_Maximum, WVR_PerfLevel_Maximum)` is re-invoked.
- **Render thread priority**: Elevating `vrMain` via `setpriority(PRIO_PROCESS, 0, -8)` (`URGENT_DISPLAY`) eliminates scheduling jitter against background MediaCodec and network threads.
- **Startup shader compilation protection**: Wave's internal `RENDER_RMGL` compiles distortion/overlay shader permutations asynchronously during the first ~2 s after launch. `FramePacer` detects `>15.2 ms` frames and temporarily throttles desktop blits to 37.5 Hz until 20 consecutive frames finish cleanly, preserving 75 Hz head tracking throughout startup.

### 2.3 Off-Head Detection
Relying solely on `WVR_EventType_RenderingToBePaused` misses certain sleep transitions. Combining three signals provides reliable immediate pause and wake:
1. Android `Activity.onPause` / `onResume`
2. Wave `WVR_EventType_RenderingToBePaused` / `RenderingToBeResumed`
3. 75 Hz render thread heartbeat watchdog (`>1200 ms` stale → pause; `<1000 ms` alive → resume)

---

## 3. Official 3DoF Controller Hardware Mapping

Probing `WVR_GetInputMappingTable` on VIVE Flow's bundled 3DoF controller reveals:
- **DoF**: `3DoF` (orientation + Wave `ArmModel` synthetic elbow/wrist position).
- **Verified physical inputs**: `Trigger` (button + touch), `Touchpad` (2D analog + button + touch), `Menu` (button), and `DPad_Up` / `Down` / `Left` / `Right` (buttons). Physical `Grip`, `Bumper`, and `Thumbstick` do not exist on this controller.
- **Capacitive touchpad quirks**: Touch liftoff occasionally emits large single-frame coordinate jumps (`|Δ| >= 0.55`). `ControllerLogic` filters spikes (`>= 0.55`) and requires a `0.06` slide deadzone plus Trigger-held gating by default.
- **Hand tracking**: Intentionally not requested in `AndroidManifest.xml` (`wave.feature.handtracking` omitted) to avoid spurious hand gestures during keyboard typing.

---

## 4. Sill Wire Protocol & Audio Notes

### 4.1 Framing & Handshake (`third_party/sill`)
- **Frame header**: 14 bytes big-endian (`uint32` payload length, `uint8` `StreamMessageKind`, `uint8` flags, `double` host timestamp in seconds).
- **Plaintext USB session (`adb reverse tcp:17455`)**:
  1. Client sends `kind 3 (Hello)` JSON (`appVersion`, `build`, `clientType`, `protocolVersion`) and `kind 11 (Viewport)` JSON (`width`, `height`, `scale`, `fps`).
  2. Host sends `kind 2 (WindowList)`, `kind 16 (HostSettings)`, `kind 0 (ParameterSets)` (VPS/SPS/PPS), `kind 27 (AudioFormat)`, then continuous `kind 1 (VideoFrame)`, `kind 28 (AudioPackets)`, and `kind 26 (MacPointer)` messages.
  3. Client sends `kind 47 (SelectDisplay)` when a virtual display is present, `kind 17 (ChangeSettings)` for bitrate/scale/audio preferences, `kind 44 (KeyframeRequest)` on decoder recovery, and 1 Hz `kind 4 (Ping)` + `kind 12 (ClientStats)`.
  4. `kind 1 (VideoFrame)` uses `hvcC` length-prefixed NAL units (`nalLen = 4`); `SillWire.convertHvccToAnnexB` rewrites the 4-byte lengths to `00 00 00 01` in place with zero extra allocation.

### 4.2 Apple 41-Byte `esds` Cookie → Android AAC-ELD `csd-0`
- macOS `AudioConverter` emits a 41-byte MP4 `esds` magic cookie in `kind 27 (AudioFormat)`.
- Android's `OMX.google.aac.decoder` expects only the raw `AudioSpecificConfig` payload inside `DecoderSpecificInfo` (tag `0x05`) — for 48 kHz stereo AAC-ELD, the 4 bytes **`F8 E6 50 00`** (Audio Object Type `39` = AAC-ELD, 48 kHz, 2 ch, 480 samples/frame).
- `AacEsdsParser.extractAudioSpecificConfig()` traverses the ISO 14496-1 descriptor tree (`0x03 ES_Descr` → `0x04 DecoderConfigDescr` → `0x05 DecSpecificInfo`) cleanly in pure Kotlin.

---

## 5. Evaluated & Rejected Techniques

- **5-Tap FidelityFX CAS Post-Sharpening**: Tested in `DesktopRenderer` to crisp up text, but added enough fragment cost on Adreno 615 to cause periodic VSync misses and subtle ringing artifacts without solving the root cause (nyquist aliasing from `>2×` ATW downscaling). Replaced with FoV-adaptive layer sizing + 4-tap RGSS prefilter.
- **4th Wave Overlay Layer for HUD**: Exceeded Adreno 615's `6.67 ms` single-buffer ATW budget and caused `WVR_SubmitFrameLayers` deadlocks. Replaced with in-FBO premultiplied-alpha compositing.
- **Input-Queue Single P-Frame Dropping**: Dropping individual queued P-frames before `MediaCodec` input broke HEVC inter-frame DPB references and caused macroblock corruption until the next IDR. Replaced with IDR fast-forward + overflow IDR gating (`ReferenceSafeFrameQueue`) and output-side latest-frame draining.
