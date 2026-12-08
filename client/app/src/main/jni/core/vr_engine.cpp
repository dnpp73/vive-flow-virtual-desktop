#include "core/vr_engine.h"

#include <GLES3/gl3.h>
#include <sys/resource.h>
#include <wvr/wvr.h>
#include <wvr/wvr_device.h>
#include <wvr/wvr_events.h>
#include <wvr/wvr_projection.h>
#include <wvr/wvr_render.h>
#include <wvr/wvr_system.h>

#include <algorithm>
#include <chrono>
#include <cstdint>
#include <vector>

#include "common/log.h"
#include "core/frame_pacer.h"
#include "input/controller_logic.h"
#include "input/desktop_workspace.h"
#include "input/wvr_controller.h"
#include "render/desktop_renderer.h"
#include "render/gl_shader_utils.h"
#include "render/horizon_renderer.h"
#include "render/hud_renderer.h"

namespace vfd {
namespace {

int64_t monotonicMs() noexcept {
    using namespace std::chrono;
    return duration_cast<milliseconds>(steady_clock::now().time_since_epoch()).count();
}

void applyMaxVrPerformance() noexcept {
    WVR_SetPerformanceLevels(WVR_PerfLevel_Maximum, WVR_PerfLevel_Maximum);
    WVR_EnableTimeWarpStabilizedMode(WVR_TimeWarpStabilizedMode_Off);
}

WVR_Pose_t toWvrPose(const Pose3D& p) noexcept {
    WVR_Pose_t out{};
    out.position.v[0] = p.position.x;
    out.position.v[1] = p.position.y;
    out.position.v[2] = p.position.z;
    out.rotation.w = p.rotation.w;
    out.rotation.x = p.rotation.x;
    out.rotation.y = p.rotation.y;
    out.rotation.z = p.rotation.z;
    return out;
}

WVR_Vector3f_t toWvrVec3(const Vec3& v) noexcept {
    return WVR_Vector3f_t{{v.x, v.y, v.z}};
}

WorkspaceLayout loadLayoutSnapshot(const SharedVrState& shared) noexcept {
    WorkspaceLayout l{};
    l.distanceMeters = shared.distanceMeters.load(std::memory_order_relaxed);
    l.widthMeters = shared.widthMeters.load(std::memory_order_relaxed);
    l.cylinderRadius = shared.cylinderRadius.load(std::memory_order_relaxed);
    l.useCylinder = shared.useCylinder.load(std::memory_order_relaxed);
    l.use3DoF = shared.use3DoF.load(std::memory_order_relaxed);
    l.bgPreset = static_cast<BackgroundPreset>(shared.bgPreset.load(std::memory_order_relaxed));
    l.filterMode =
        static_cast<LayerFilterMode>(shared.layerFilterMode.load(std::memory_order_relaxed));
    l.clamp();
    return l;
}

void storeLayoutSnapshot(SharedVrState* shared, const WorkspaceLayout& l) noexcept {
    shared->distanceMeters.store(l.distanceMeters, std::memory_order_relaxed);
    shared->widthMeters.store(l.widthMeters, std::memory_order_relaxed);
    shared->cylinderRadius.store(l.cylinderRadius, std::memory_order_relaxed);
    shared->useCylinder.store(l.useCylinder, std::memory_order_relaxed);
    shared->use3DoF.store(l.use3DoF, std::memory_order_relaxed);
    shared->bgPreset.store(static_cast<int32_t>(l.bgPreset), std::memory_order_relaxed);
    shared->layerFilterMode.store(static_cast<int32_t>(l.filterMode), std::memory_order_relaxed);
}

}  // namespace

VrEngine::VrEngine(SharedVrState* sharedState, HostCallbacks* callbacks) noexcept
    : mShared(sharedState), mCallbacks(callbacks) {}

int VrEngine::run() noexcept {
    if (mShared == nullptr || mCallbacks == nullptr) {
        return 1;
    }

    const int prioErr = setpriority(PRIO_PROCESS, 0, -8);
    LOGI("=== VrEngine start (setpriority(-8) res=%d) ===", prioErr);

    const WVR_InitError initErr = WVR_Init(WVR_AppType_VRContent);
    if (initErr != WVR_InitError_None) {
        LOGE("WVR_Init failed: %d (%s)", initErr, WVR_GetInitErrorString(initErr));
        return 1;
    }

    WvrControllerAdapter ctrlHw;
    ctrlHw.registerInputs();

    uint32_t renderW = 0;
    uint32_t renderH = 0;
    WVR_GetRenderTargetSize(&renderW, &renderH);

    WVR_RenderInitParams_t renderParams{};
    renderParams.graphicsApi = WVR_GraphicsApiType_OpenGL;
    renderParams.renderConfig = WVR_RenderConfig_Default | WVR_RenderConfig_GL_No_Error;
    WVR_RenderError renderErr = WVR_RenderInit(&renderParams);
    if (renderErr != WVR_RenderError_None) {
        LOGW("WVR_RenderInit with GL_No_Error failed (%d); retrying Default", renderErr);
        renderParams.renderConfig = WVR_RenderConfig_Default;
        renderErr = WVR_RenderInit(&renderParams);
    }
    if (renderErr != WVR_RenderError_None) {
        LOGE("WVR_RenderInit failed: %d", renderErr);
        WVR_Quit();
        return 1;
    }

    WVR_RenderProps_t props{};
    WVR_GetRenderProps(&props);
    const uint32_t maxLayers = WVR_GetMaxFrameLayerCount();
    const bool perfOk = WVR_SetPerformanceLevels(WVR_PerfLevel_Maximum, WVR_PerfLevel_Maximum);
    const WVR_Result twsRes = WVR_EnableTimeWarpStabilizedMode(WVR_TimeWarpStabilizedMode_Off);
    LOGI(
        "Wave ready: runtime=%u renderTarget=%ux%u refresh=%.2fHz maxLayers=%u perfMax=%d "
        "twsOff=%d",
        WVR_GetWaveRuntimeVersion(), renderW, renderH, props.refreshRate, maxLayers, perfOk ? 1 : 0,
        static_cast<int>(twsRes));

    const WorkspaceLayout initialLayout = loadLayoutSnapshot(*mShared);
    const uint32_t initialLayerMaxW = computeRecommendedLayerWidth(
        initialLayout.distanceMeters, initialLayout.widthMeters, initialLayout.filterMode, 1920);
    DesktopRenderer desktop;
    if (!desktop.init(1920, 1080, initialLayerMaxW)) {
        LOGE("DesktopRenderer init failed");
        WVR_Quit();
        return 1;
    }

    HorizonRenderer horizon;
    if (!horizon.init()) {
        LOGW("HorizonRenderer init failed; falling back to solid clear");
    }

    HudRenderer hud;
    if (!hud.init(HudRenderer::kDefaultWidth, HudRenderer::kDefaultHeight)) {
        LOGW("HudRenderer init failed; HUD overlay disabled");
    }

    mCallbacks->onRenderThreadStart();
    mCallbacks->onGlReady(desktop.oesTextureId());

    const uint32_t bgW = std::min<uint32_t>(renderW > 0 ? renderW : 1440u, 256u);
    const uint32_t bgH = std::min<uint32_t>(renderH > 0 ? renderH : 1440u, 256u);
    WVR_TextureQueueHandle_t leftQ = WVR_ObtainTextureQueue(
        WVR_TextureTarget_2D, WVR_TextureFormat_RGBA, WVR_TextureType_UnsignedByte, bgW, bgH, 0);
    WVR_TextureQueueHandle_t rightQ = WVR_ObtainTextureQueue(
        WVR_TextureTarget_2D, WVR_TextureFormat_RGBA, WVR_TextureType_UnsignedByte, bgW, bgH, 0);
    LOGI("Background eye TextureQueue created: %ux%u (renderTarget=%ux%u)", bgW, bgH, renderW,
         renderH);

    std::vector<GLuint> leftFbos = createFbosForWaveQueue(leftQ);
    std::vector<GLuint> rightFbos = createFbosForWaveQueue(rightQ);

    WVR_DevicePosePair_t poses[WVR_DEVICE_COUNT_LEVEL_1]{};
    float texMatrix[16] = {
        1.0f, 0.0f, 0.0f, 0.0f, 0.0f, 1.0f, 0.0f, 0.0f,
        0.0f, 0.0f, 1.0f, 0.0f, 0.0f, 0.0f, 0.0f, 1.0f,
    };

    FramePacer pacer;
    ControllerLogic ctrlLogic;
    BorderFeedback border;
    ScreenAnchor anchor{};

    bool hasVideo = false;
    bool layerDirty = true;
    bool hasValidDesktopTex = false;
    bool alwaysBlit = false;
    bool blittedPrevFrame = false;
    bool lastContinuousHighlight = false;
    bool initialCentered = false;
    bool isInteractingWithLayout = false;
    double lastLayoutInteractionSec = -10.0;

    uint32_t appliedVideoSizeGen = 0;
    uint32_t appliedPointerGen = 0;
    uint32_t uploadedHudRevision = 0;
    bool hudVisible = false;
    bool hudCompact = false;

    WVR_TextureParams_t lastDesktopTex{};
    int32_t cachedHmdBattery = -1;
    int32_t cachedCtrlBattery = -1;
    double lastBatteryPollSec = -10.0;

    const auto tBoot = std::chrono::steady_clock::now();
    auto tPrevFrame = tBoot;
    bool quit = false;

    while (!quit) {
        const auto tNow = std::chrono::steady_clock::now();
        mShared->lastRenderMonoMs.store(monotonicMs(), std::memory_order_relaxed);
        const double nowSec = std::chrono::duration<double>(tNow - tBoot).count();
        const float rawDtSec = std::chrono::duration<float>(tNow - tPrevFrame).count();
        tPrevFrame = tNow;

        const FrameTickDecision tick = pacer.onFrameBegin(nowSec, rawDtSec);
        if (tick.wokeFromPause) {
            LOGI("VSync wake-up after %.0fms pause -> re-asserting PerfLevel Maximum",
                 tick.rawDtMs);
        }
        if (tick.shouldReassertMaxPerf) {
            applyMaxVrPerformance();
        }

        // Poll Wave runtime events
        WVR_Event_t event{};
        while (WVR_PollEventQueue(&event)) {
            switch (event.common.type) {
                case WVR_EventType_Quit:
                    quit = true;
                    break;
                case WVR_EventType_RenderingToBePaused:
                    LOGI("EVENT RenderingToBePaused (off-head) -> pausing stream/audio");
                    mCallbacks->onHeadsetActiveChanged(false);
                    break;
                case WVR_EventType_RenderingToBeResumed:
                    LOGI("EVENT RenderingToBeResumed (on-head) -> resuming stream/audio");
                    applyMaxVrPerformance();
                    mCallbacks->onHeadsetActiveChanged(true);
                    break;
                case WVR_EventType_DeviceConnected:
                    if (event.device.deviceType != WVR_DeviceType_Invalid) {
                        LOGI("EVENT DeviceConnected: %s",
                             WvrControllerAdapter::deviceTypeName(event.device.deviceType));
                        if (event.device.deviceType == WVR_DeviceType_Controller_Right ||
                            event.device.deviceType == WVR_DeviceType_Controller_Left) {
                            ctrlHw.logCapabilities(event.device.deviceType);
                        }
                    }
                    break;
                case WVR_EventType_DeviceDisconnected:
                    if (event.device.deviceType != WVR_DeviceType_Invalid) {
                        LOGI("EVENT DeviceDisconnected: %s",
                             WvrControllerAdapter::deviceTypeName(event.device.deviceType));
                        ctrlLogic.reset();
                    }
                    break;
                case WVR_EventType_DeviceRoleChanged:
                    ctrlHw.onRoleChanged();
                    break;
                case WVR_EventType_InputDevMappingChanged:
                    ctrlHw.logCapabilities(event.device.deviceType);
                    break;
                case WVR_EventType_RecenterSuccess:
                case WVR_EventType_RecenterSuccess3DoF:
                    mShared->recenterRequested.store(true, std::memory_order_relaxed);
                    break;
                default:
                    break;
            }
        }
        if (quit) {
            break;
        }

        if (mShared->streamDisconnectedNotify.exchange(false, std::memory_order_relaxed)) {
            if (hasVideo) {
                hasVideo = false;
                layerDirty = true;
            }
        }

        // Load latest workspace layout atomically
        WorkspaceLayout layout = loadLayoutSnapshot(*mShared);

        // Apply pending video stream resolution change
        const uint32_t vidGen = mShared->videoSizeGeneration.load(std::memory_order_acquire);
        if (vidGen != appliedVideoSizeGen) {
            appliedVideoSizeGen = vidGen;
            uint32_t newW = 0;
            uint32_t newH = 0;
            unpackVideoSize(mShared->videoSizePacked.load(std::memory_order_relaxed), &newW, &newH);
            if (newW > 0 && newH > 0) {
                desktop.updateSourceSize(newW, newH);
                hasValidDesktopTex = false;
                layerDirty = true;
            }
        }

        // Debounced view-adaptive layer resolution update (0.35s after layout drag settles)
        if (!isInteractingWithLayout && (nowSec - lastLayoutInteractionSec) >= 0.35) {
            const uint32_t targetLayerW =
                computeRecommendedLayerWidth(layout.distanceMeters, layout.widthMeters,
                                             layout.filterMode, desktop.sourceWidth());
            if (targetLayerW != desktop.targetMaxLayerWidth()) {
                if (desktop.setTargetMaxLayerWidth(targetLayerW)) {
                    hasValidDesktopTex = false;
                    layerDirty = true;
                }
            }
        }

        // Pull decoded video frame onto OES texture
        if (mShared->frameAvailable.exchange(false, std::memory_order_acquire)) {
            if (mCallbacks->updateVideoTexture(texMatrix)) {
                if (!hasVideo) {
                    LOGI("FIRST LIVE VIDEO FRAME RECEIVED ON GL THREAD!");
                }
                hasVideo = true;
                layerDirty = true;
                pacer.recordVideoUpdate();
            }
        }

        // Unpack tear-free 64-bit pointer state
        const UnpackedPointer ptr =
            unpackPointerState(mShared->pointerPacked.load(std::memory_order_relaxed));
        if (ptr.generation != appliedPointerGen) {
            appliedPointerGen = ptr.generation;
            layerDirty = true;
        }

        if (border.update(nowSec, lastContinuousHighlight, 0.25f, 0.80f, 0.95f)) {
            layerDirty = true;
        }

        // --- STAGE 1 (Pre-Pose): Upload dirty HUD & blit 2D Desktop (+ HUD) BEFORE WVR_GetSyncPose
        // ---
        bool didFlushStage1 = false;
        const UnpackedHudState hudState =
            unpackHudState(mShared->hudFrameState.load(std::memory_order_acquire));
        if (hudState.visible != hudVisible || hudState.compact != hudCompact) {
            hudVisible = hudState.visible;
            hudCompact = hudState.compact;
            layerDirty = true;
        }
        if (hudVisible && hudState.revision != uploadedHudRevision) {
            const uint8_t* pixels = mShared->hudDirectBuffers[hudState.slot];
            if (pixels != nullptr &&
                hud.uploadPixels(pixels, mShared->hudBufferWidth, mShared->hudBufferHeight)) {
                uploadedHudRevision = hudState.revision;
                layerDirty = true;
                didFlushStage1 = true;
            }
        }

        const bool allowBlit =
            pacer.shouldAllowDesktopBlit(blittedPrevFrame, hasValidDesktopTex, alwaysBlit);
        blittedPrevFrame = false;
        if (allowBlit && (alwaysBlit || layerDirty || !hasValidDesktopTex)) {
            const HudRenderer* activeHud = (hudVisible && hud.hasValidTexture()) ? &hud : nullptr;
            WVR_TextureParams_t nextTex{};
            if (desktop.renderToNextLayerTexture(hasVideo, texMatrix, ptr.inside, ptr.x, ptr.y,
                                                 border.alpha(), border.color(), activeHud,
                                                 hudCompact, &nextTex)) {
                lastDesktopTex = nextTex;
                hasValidDesktopTex = true;
                layerDirty = false;
                blittedPrevFrame = true;
                didFlushStage1 = true;
            }
        }
        if (didFlushStage1) {
            glFlush();
        }

        // --- STAGE 2 (Late-Latch Pose & Controller State Machine) ---
        const WVR_PoseOriginModel originModel = layout.use3DoF
                                                    ? WVR_PoseOriginModel_OriginOnHead_3DoF
                                                    : WVR_PoseOriginModel_OriginOnHead;
        WVR_GetSyncPose(originModel, poses, WVR_DEVICE_COUNT_LEVEL_1);

        const WVR_PoseState_t* hmdPose = nullptr;
        WVR_DeviceType activeCtrl = WVR_DeviceType_Invalid;
        const ControllerSample sample = ctrlHw.pollSample(
            nowSec, tick.clampedDtSec, poses, WVR_DEVICE_COUNT_LEVEL_1,
            mShared->directTouchpadResize.load(std::memory_order_relaxed), &hmdPose, &activeCtrl);

        if ((!initialCentered && hmdPose != nullptr && hmdPose->isValidPose) ||
            mShared->recenterRequested.exchange(false, std::memory_order_relaxed)) {
            const Mat4 hmdMat =
                (hmdPose != nullptr) ? WvrControllerAdapter::toMat4(hmdPose->poseMatrix) : Mat4{};
            anchor = computeAnchorFromHead(hmdMat, hmdPose != nullptr && hmdPose->isValidPose,
                                           initialCentered);
            initialCentered = true;
            border.flash(nowSec, 0.45f, 0.25f, 0.88f, 0.58f);
        }

        bool hudOpen = mShared->hudTrayOpen.load(std::memory_order_relaxed);
        int32_t hudIdx = mShared->hudSelectedIndex.load(std::memory_order_relaxed);
        const ControllerStepOutput stepOut =
            ctrlLogic.step(sample, &anchor, &layout, &hudOpen, &hudIdx);

        mShared->hudTrayOpen.store(hudOpen, std::memory_order_relaxed);
        mShared->hudSelectedIndex.store(hudIdx, std::memory_order_relaxed);

        if (stepOut.requestRecenter && hmdPose != nullptr && hmdPose->isValidPose) {
            anchor = computeAnchorFromHead(WvrControllerAdapter::toMat4(hmdPose->poseMatrix), true,
                                           true);
        }
        if (stepOut.flashBorder) {
            border.flash(nowSec, stepOut.flashDurationSec, stepOut.flashColor[0],
                         stepOut.flashColor[1], stepOut.flashColor[2]);
        }
        if (stepOut.hapticDurationUs > 0) {
            ctrlHw.triggerHaptic(activeCtrl, stepOut.hapticDurationUs, stepOut.hapticStrength);
        }
        if (stepOut.isInteractingWithLayout) {
            lastLayoutInteractionSec = nowSec;
        }
        isInteractingWithLayout = stepOut.isInteractingWithLayout;

        if (stepOut.isInteractingWithLayout || stepOut.requestPersist) {
            storeLayoutSnapshot(mShared, layout);
        }
        if (stepOut.requestPersist) {
            mShared->settingsPersistSeq.fetch_add(1u, std::memory_order_release);
        }
        for (int i = 0; i < stepOut.eventCount; ++i) {
            mShared->uiEvents.push(stepOut.events[i]);
        }
        lastContinuousHighlight = stepOut.continuousHighlight;

        if (mShared->statusLogRequested.exchange(false, std::memory_order_relaxed)) {
            LOGI(
                "STATUS shape=%s dist=%.2fm width=%.2fm radius=%.2fm bg=%s tracking=%s "
                "filter=%s(%ux%u) hud=%d ctrl=%s",
                layout.useCylinder ? "Cylinder" : "Quad", layout.distanceMeters, layout.widthMeters,
                layout.cylinderRadius, backgroundPresetName(layout.bgPreset),
                layout.use3DoF ? "3DoF" : "6DoF", layerFilterModeName(layout.filterMode),
                desktop.width(), desktop.height(), hudOpen ? 1 : 0,
                WvrControllerAdapter::deviceTypeName(activeCtrl));
            ctrlHw.logCapabilities(WVR_DeviceType_Controller_Right);
            ctrlHw.logCapabilities(WVR_DeviceType_Controller_Left);
        }

        // Poll batteries once every 5 seconds (outside fast path)
        if ((nowSec - lastBatteryPollSec) >= 5.0) {
            lastBatteryPollSec = nowSec;
            cachedHmdBattery = WvrControllerAdapter::readBatteryPercent(WVR_DeviceType_HMD);
            cachedCtrlBattery = (activeCtrl != WVR_DeviceType_Invalid)
                                    ? WvrControllerAdapter::readBatteryPercent(activeCtrl)
                                    : -1;
        }

        // --- STAGE 3 (Eye Render + VSync Submit with identical Late-Latched hmdPose) ---
        const int32_t leftIdx = WVR_GetAvailableTextureIndex(leftQ);
        const int32_t rightIdx = WVR_GetAvailableTextureIndex(rightQ);
        if (leftIdx >= 0 && rightIdx >= 0) {
            glBindFramebuffer(GL_FRAMEBUFFER, leftFbos[static_cast<std::size_t>(leftIdx)]);
            horizon.renderEye(WVR_Eye_Left, bgW, bgH, hmdPose, layout.bgPreset);

            glBindFramebuffer(GL_FRAMEBUFFER, rightFbos[static_cast<std::size_t>(rightIdx)]);
            horizon.renderEye(WVR_Eye_Right, bgW, bgH, hmdPose, layout.bgPreset);
            glBindFramebuffer(GL_FRAMEBUFFER, 0);

            const WVR_TextureParams_t leftTex = WVR_GetTexture(leftQ, leftIdx);
            const WVR_TextureParams_t rightTex = WVR_GetTexture(rightQ, rightIdx);

            bool submittedLayers = false;
            if (maxLayers >= 3 && hasValidDesktopTex) {
                const DesktopLayerGeometry deskGeom =
                    computeDesktopLayerGeometry(anchor, layout, desktop.width(), desktop.height());
                WVR_Pose_t deskPose = toWvrPose(deskGeom.poseTransform);
                WVR_Vector3f_t deskSize = toWvrVec3(deskGeom.size);

                WVR_LayerParams_t layers[3]{};
                layers[0].eye = WVR_Eye_Left;
                layers[0].id = leftTex.id;
                layers[0].target = WVR_TextureTarget_2D;
                layers[0].layout = {{0.0f, 0.0f}, {1.0f, 1.0f}};
                layers[0].opts = WVR_TextureOption_None;
                layers[0].shape = WVR_TextureShape_Quad;
                layers[0].type = WVR_TextureLayerType_Content;
                layers[0].compositionDepth = 0;
                layers[0].pose = const_cast<WVR_PoseState_t*>(hmdPose);
                layers[0].width = bgW;
                layers[0].height = bgH;

                layers[1] = layers[0];
                layers[1].eye = WVR_Eye_Right;
                layers[1].id = rightTex.id;

                layers[2].eye = WVR_Eye_Both;
                layers[2].id = lastDesktopTex.id;
                layers[2].target = WVR_TextureTarget_2D;
                layers[2].layout = {{0.0f, 0.0f}, {1.0f, 1.0f}};
                layers[2].opts = WVR_TextureOption_Opaque;
                layers[2].shape =
                    deskGeom.isCylinder ? WVR_TextureShape_Cylinder : WVR_TextureShape_Quad;
                layers[2].type = WVR_TextureLayerType_Overlay;
                layers[2].compositionDepth = 1;
                layers[2].pose = const_cast<WVR_PoseState_t*>(hmdPose);
                layers[2].poseTransform = &deskPose;
                layers[2].size = &deskSize;
                layers[2].width = desktop.width();
                layers[2].height = desktop.height();
                layers[2].cylinderRadius = deskGeom.effectiveCylinderRadius;

                glFlush();
                const float workMs =
                    std::chrono::duration<float>(std::chrono::steady_clock::now() - tNow).count() *
                    1000.0f;
                pacer.recordFrameWorkMs(workMs);

                const WVR_SubmitError err =
                    WVR_SubmitFrameLayers(layers, 3, WVR_SubmitExtend_Default);
                submittedLayers = (err == WVR_SubmitError_None);
                if (!submittedLayers) {
                    LOGW("WVR_SubmitFrameLayers failed: %d (switching to alwaysBlit)", err);
                    alwaysBlit = true;
                }
            }

            if (!submittedLayers) {
                WVR_SubmitFrame(WVR_Eye_Left, &leftTex, hmdPose, WVR_SubmitExtend_Default);
                WVR_SubmitFrame(WVR_Eye_Right, &rightTex, hmdPose, WVR_SubmitExtend_Default);
            }

            RenderTelemetrySnapshot snap{};
            if (pacer.onFrameSubmitted(nowSec, desktop.width(), desktop.height(), hasVideo,
                                       sample.connected, cachedHmdBattery, cachedCtrlBattery,
                                       &snap)) {
                mShared->publishTelemetry(snap);
                LOGI(
                    "RENDER vrFps=%.1f miss75=%u maxDt=%.1fms work=%.1fms vidUpd=%.1ffps "
                    "skipBlit=%u tex=%ux%u prefilter=%d shape=%s bg=%s dof=%s hud=%d ctrl=%s",
                    snap.vrFps, snap.miss75Count, snap.maxDtMs, snap.maxWorkMs, snap.videoUpdateFps,
                    snap.skippedBlits, snap.layerWidth, snap.layerHeight,
                    desktop.isPrefilterActive() ? 1 : 0, layout.useCylinder ? "Cylinder" : "Quad",
                    backgroundPresetName(layout.bgPreset), layout.use3DoF ? "3DoF" : "6DoF",
                    hudVisible ? 1 : 0, WvrControllerAdapter::deviceTypeName(activeCtrl));
            }
        }
    }

    mCallbacks->onRenderThreadStop();

    hud.shutdown();
    horizon.shutdown();
    desktop.shutdown();
    if (!leftFbos.empty()) {
        glDeleteFramebuffers(static_cast<GLsizei>(leftFbos.size()), leftFbos.data());
    }
    if (!rightFbos.empty()) {
        glDeleteFramebuffers(static_cast<GLsizei>(rightFbos.size()), rightFbos.data());
    }
    if (leftQ != nullptr) {
        WVR_ReleaseTextureQueue(leftQ);
    }
    if (rightQ != nullptr) {
        WVR_ReleaseTextureQueue(rightQ);
    }
    WVR_Quit();
    LOGI("=== VrEngine exit ===");
    return 0;
}

}  // namespace vfd
