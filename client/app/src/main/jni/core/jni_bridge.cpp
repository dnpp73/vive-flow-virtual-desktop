#include "core/jni_bridge.h"

#include <wvr/wvr.h>

#include <atomic>
#include <chrono>
#include <cstdint>

#include "common/log.h"
#include "core/shared_state.h"
#include "core/vr_engine.h"
#include "input/desktop_workspace.h"

namespace {

JavaVM* gJavaVM = nullptr;
vfd::SharedVrState gSharedState{};

class JniHostCallbacks final : public vfd::HostCallbacks {
public:
    void bind(JNIEnv* env, jobject callbackHost) noexcept {
        release(env);
        mHostRef = env->NewGlobalRef(callbackHost);
        jclass cls = env->GetObjectClass(callbackHost);
        mMidOnGlReady = env->GetMethodID(cls, "onGlReady", "(I)V");
        mMidUpdateVideoTexture = env->GetMethodID(cls, "updateVideoTexture", "([F)Z");
        mMidOnHeadsetActiveChanged = env->GetMethodID(cls, "onHeadsetActiveChanged", "(Z)V");
        env->DeleteLocalRef(cls);
        mActive.store(true, std::memory_order_release);
    }

    void deactivate() noexcept { mActive.store(false, std::memory_order_release); }

    void release(JNIEnv* env) noexcept {
        mActive.store(false, std::memory_order_release);
        if (env != nullptr && mHostRef != nullptr) {
            env->DeleteGlobalRef(mHostRef);
            mHostRef = nullptr;
        }
        mMidOnGlReady = nullptr;
        mMidUpdateVideoTexture = nullptr;
        mMidOnHeadsetActiveChanged = nullptr;
    }

    void bindHudBuffers(
        JNIEnv* env, jobject buf0, jobject buf1, uint32_t width, uint32_t height) noexcept {
        releaseHudBuffers(env);
        if (buf0 == nullptr || buf1 == nullptr || width == 0 || height == 0) {
            return;
        }
        const auto* addr0 = static_cast<const uint8_t*>(env->GetDirectBufferAddress(buf0));
        const auto* addr1 = static_cast<const uint8_t*>(env->GetDirectBufferAddress(buf1));
        const jlong cap0 = env->GetDirectBufferCapacity(buf0);
        const jlong cap1 = env->GetDirectBufferCapacity(buf1);
        const jlong required = static_cast<jlong>(width) * static_cast<jlong>(height) * 4;
        if (addr0 == nullptr || addr1 == nullptr || cap0 < required || cap1 < required) {
            LOGE("Invalid HUD direct buffers: cap0=%lld cap1=%lld need=%lld",
                 static_cast<long long>(cap0), static_cast<long long>(cap1),
                 static_cast<long long>(required));
            return;
        }
        mHudBufRef[0] = env->NewGlobalRef(buf0);
        mHudBufRef[1] = env->NewGlobalRef(buf1);
        gSharedState.hudDirectBuffers[0] = addr0;
        gSharedState.hudDirectBuffers[1] = addr1;
        gSharedState.hudBufferWidth = width;
        gSharedState.hudBufferHeight = height;
    }

    void releaseHudBuffers(JNIEnv* env) noexcept {
        gSharedState.hudFrameState.store(0, std::memory_order_release);
        gSharedState.hudDirectBuffers[0] = nullptr;
        gSharedState.hudDirectBuffers[1] = nullptr;
        gSharedState.hudBufferWidth = 0;
        gSharedState.hudBufferHeight = 0;
        if (env != nullptr) {
            for (auto& ref : mHudBufRef) {
                if (ref != nullptr) {
                    env->DeleteGlobalRef(ref);
                    ref = nullptr;
                }
            }
        }
    }

    void onRenderThreadStart() noexcept override {
        if (gJavaVM == nullptr) {
            return;
        }
        const jint res = gJavaVM->GetEnv(reinterpret_cast<void**>(&mRenderEnv), JNI_VERSION_1_6);
        if (res == JNI_EDETACHED) {
            if (gJavaVM->AttachCurrentThread(&mRenderEnv, nullptr) == JNI_OK) {
                mRenderAttached = true;
            }
        }
        if (mRenderEnv != nullptr) {
            jfloatArray localArr = mRenderEnv->NewFloatArray(16);
            if (localArr != nullptr) {
                mTexMatrixArrayRef = static_cast<jfloatArray>(mRenderEnv->NewGlobalRef(localArr));
                mRenderEnv->DeleteLocalRef(localArr);
            }
        }
    }

    void onRenderThreadStop() noexcept override {
        if (mRenderEnv != nullptr) {
            if (mTexMatrixArrayRef != nullptr) {
                mRenderEnv->DeleteGlobalRef(mTexMatrixArrayRef);
                mTexMatrixArrayRef = nullptr;
            }
            releaseHudBuffers(mRenderEnv);
            release(mRenderEnv);
        }
        if (mRenderAttached && gJavaVM != nullptr) {
            gJavaVM->DetachCurrentThread();
            mRenderAttached = false;
        }
        mRenderEnv = nullptr;
    }

    void onGlReady(uint32_t oesTexId) noexcept override {
        if (!mActive.load(std::memory_order_acquire) || mRenderEnv == nullptr ||
            mHostRef == nullptr || mMidOnGlReady == nullptr) {
            return;
        }
        mRenderEnv->CallVoidMethod(mHostRef, mMidOnGlReady, static_cast<jint>(oesTexId));
        clearExceptionIfAny();
    }

    bool updateVideoTexture(float outTexMatrix[16]) noexcept override {
        if (!mActive.load(std::memory_order_acquire) || mRenderEnv == nullptr ||
            mHostRef == nullptr || mMidUpdateVideoTexture == nullptr ||
            mTexMatrixArrayRef == nullptr) {
            return false;
        }
        const jboolean updated =
            mRenderEnv->CallBooleanMethod(mHostRef, mMidUpdateVideoTexture, mTexMatrixArrayRef);
        if (clearExceptionIfAny()) {
            return false;
        }
        if (updated == JNI_TRUE) {
            mRenderEnv->GetFloatArrayRegion(mTexMatrixArrayRef, 0, 16, outTexMatrix);
            return true;
        }
        return false;
    }

    void onHeadsetActiveChanged(bool active) noexcept override {
        if (!mActive.load(std::memory_order_acquire) || mRenderEnv == nullptr ||
            mHostRef == nullptr || mMidOnHeadsetActiveChanged == nullptr) {
            return;
        }
        mRenderEnv->CallVoidMethod(mHostRef, mMidOnHeadsetActiveChanged,
                                   static_cast<jboolean>(active ? JNI_TRUE : JNI_FALSE));
        clearExceptionIfAny();
    }

private:
    bool clearExceptionIfAny() noexcept {
        if (mRenderEnv != nullptr && mRenderEnv->ExceptionCheck()) {
            mRenderEnv->ExceptionDescribe();
            mRenderEnv->ExceptionClear();
            return true;
        }
        return false;
    }

    std::atomic<bool> mActive{false};
    jobject mHostRef = nullptr;
    jmethodID mMidOnGlReady = nullptr;
    jmethodID mMidUpdateVideoTexture = nullptr;
    jmethodID mMidOnHeadsetActiveChanged = nullptr;

    jobject mHudBufRef[2] = {nullptr, nullptr};
    JNIEnv* mRenderEnv = nullptr;
    bool mRenderAttached = false;
    jfloatArray mTexMatrixArrayRef = nullptr;
};

JniHostCallbacks gCallbacks{};

int64_t monotonicMs() noexcept {
    using namespace std::chrono;
    return duration_cast<milliseconds>(steady_clock::now().time_since_epoch()).count();
}

int vrMainEntry(int argc, char* argv[]) {
    (void)argc;
    (void)argv;
    vfd::VrEngine engine(&gSharedState, &gCallbacks);
    return engine.run();
}

}  // namespace

extern "C" JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM* vm, void* reserved) {
    (void)reserved;
    gJavaVM = vm;
    return JNI_VERSION_1_6;
}

extern "C" JNIEXPORT void JNICALL Java_org_dnpp_viveflowdesktop_NativeBridge_nativeInit(
    JNIEnv* env, jobject thiz, jobject callbackHost) {
    (void)thiz;
    gSharedState.uiEvents.clearConsumer();
    gCallbacks.bind(env, callbackHost);
    LOGI("NativeBridge.nativeInit: callbacks bound, registering vrMainEntry");
    WVR_RegisterMain(vrMainEntry);
}

extern "C" JNIEXPORT void JNICALL
Java_org_dnpp_viveflowdesktop_NativeBridge_nativeShutdown(JNIEnv* env, jobject thiz) {
    (void)env;
    (void)thiz;
    // Mark callbacks inactive immediately; actual GlobalRef deletion completes safely on
    // vrMain exit (or next bind) so vrMain never dereferences a deleted GlobalRef mid-frame.
    gCallbacks.deactivate();
}

extern "C" JNIEXPORT void JNICALL
Java_org_dnpp_viveflowdesktop_NativeBridge_nativeRegisterHudBuffers(
    JNIEnv* env, jobject thiz, jobject buf0, jobject buf1, jint width, jint height) {
    (void)thiz;
    if (width > 0 && height > 0) {
        gCallbacks.bindHudBuffers(env, buf0, buf1, static_cast<uint32_t>(width),
                                  static_cast<uint32_t>(height));
    }
}

extern "C" JNIEXPORT void JNICALL Java_org_dnpp_viveflowdesktop_NativeBridge_nativePublishHudFrame(
    JNIEnv* env, jobject thiz, jint slot, jboolean visible, jboolean compactMode) {
    (void)env;
    (void)thiz;
    const uint32_t rev = gSharedState.hudFrameCounter.fetch_add(1u, std::memory_order_relaxed) + 1u;
    const uint64_t packed =
        vfd::packHudState(rev, slot == 1 ? 1 : 0, visible == JNI_TRUE, compactMode == JNI_TRUE);
    gSharedState.hudFrameState.store(packed, std::memory_order_release);
}

extern "C" JNIEXPORT void JNICALL
Java_org_dnpp_viveflowdesktop_NativeBridge_nativeApplySpatialSettings(
    JNIEnv* env,
    jobject thiz,
    jfloat dist,
    jfloat width,
    jfloat radius,
    jboolean useCylinder,
    jint bgPreset,
    jboolean use3DoF,
    jint filterMode,
    jboolean directTouchpadResize) {
    (void)env;
    (void)thiz;
    vfd::WorkspaceLayout l{};
    l.distanceMeters = dist;
    l.widthMeters = width;
    l.cylinderRadius = radius;
    l.useCylinder = (useCylinder == JNI_TRUE);
    l.bgPreset = static_cast<vfd::BackgroundPreset>(bgPreset);
    l.use3DoF = (use3DoF == JNI_TRUE);
    l.filterMode = static_cast<vfd::LayerFilterMode>(filterMode);
    l.clamp();

    gSharedState.distanceMeters.store(l.distanceMeters, std::memory_order_relaxed);
    gSharedState.widthMeters.store(l.widthMeters, std::memory_order_relaxed);
    gSharedState.cylinderRadius.store(l.cylinderRadius, std::memory_order_relaxed);
    gSharedState.useCylinder.store(l.useCylinder, std::memory_order_relaxed);
    gSharedState.bgPreset.store(static_cast<int32_t>(l.bgPreset), std::memory_order_relaxed);
    gSharedState.use3DoF.store(l.use3DoF, std::memory_order_relaxed);
    gSharedState.layerFilterMode.store(static_cast<int32_t>(l.filterMode),
                                       std::memory_order_relaxed);
    gSharedState.directTouchpadResize.store(directTouchpadResize == JNI_TRUE,
                                            std::memory_order_relaxed);
}

extern "C" JNIEXPORT void JNICALL
Java_org_dnpp_viveflowdesktop_NativeBridge_nativeApplyWorkspacePreset(JNIEnv* env,
                                                                      jobject thiz,
                                                                      jint preset) {
    (void)env;
    (void)thiz;
    vfd::WorkspaceLayout l{};
    l.distanceMeters = gSharedState.distanceMeters.load(std::memory_order_relaxed);
    l.widthMeters = gSharedState.widthMeters.load(std::memory_order_relaxed);
    l.cylinderRadius = gSharedState.cylinderRadius.load(std::memory_order_relaxed);
    l.useCylinder = gSharedState.useCylinder.load(std::memory_order_relaxed);
    vfd::applyWorkspacePreset(static_cast<vfd::WorkspacePreset>(preset), &l);
    gSharedState.distanceMeters.store(l.distanceMeters, std::memory_order_relaxed);
    gSharedState.widthMeters.store(l.widthMeters, std::memory_order_relaxed);
    gSharedState.cylinderRadius.store(l.cylinderRadius, std::memory_order_relaxed);
    gSharedState.useCylinder.store(l.useCylinder, std::memory_order_relaxed);
    gSharedState.settingsPersistSeq.fetch_add(1u, std::memory_order_release);
}

extern "C" JNIEXPORT void JNICALL
Java_org_dnpp_viveflowdesktop_NativeBridge_nativeOnFrameAvailable(JNIEnv* env, jobject thiz) {
    (void)env;
    (void)thiz;
    gSharedState.frameAvailable.store(true, std::memory_order_release);
}

extern "C" JNIEXPORT void JNICALL
Java_org_dnpp_viveflowdesktop_NativeBridge_nativeOnVideoSizeChanged(JNIEnv* env,
                                                                    jobject thiz,
                                                                    jint width,
                                                                    jint height) {
    (void)env;
    (void)thiz;
    if (width > 0 && height > 0) {
        gSharedState.videoSizePacked.store(
            vfd::packVideoSize(static_cast<uint32_t>(width), static_cast<uint32_t>(height)),
            std::memory_order_relaxed);
        gSharedState.videoSizeGeneration.fetch_add(1u, std::memory_order_release);
    }
}

extern "C" JNIEXPORT void JNICALL
Java_org_dnpp_viveflowdesktop_NativeBridge_nativeOnStreamDisconnected(JNIEnv* env, jobject thiz) {
    (void)env;
    (void)thiz;
    gSharedState.streamDisconnectedNotify.store(true, std::memory_order_release);
}

extern "C" JNIEXPORT void JNICALL Java_org_dnpp_viveflowdesktop_NativeBridge_nativeOnMacPointer(
    JNIEnv* env, jobject thiz, jboolean inside, jfloat x, jfloat y) {
    (void)env;
    (void)thiz;
    const uint32_t seq =
        gSharedState.pointerSeqCounter.fetch_add(1u, std::memory_order_relaxed) + 1u;
    gSharedState.pointerPacked.store(vfd::packPointerState(inside == JNI_TRUE, x, y, seq),
                                     std::memory_order_release);
}

extern "C" JNIEXPORT void JNICALL
Java_org_dnpp_viveflowdesktop_NativeBridge_nativeRecenter(JNIEnv* env, jobject thiz) {
    (void)env;
    (void)thiz;
    gSharedState.recenterRequested.store(true, std::memory_order_release);
}

extern "C" JNIEXPORT void JNICALL Java_org_dnpp_viveflowdesktop_NativeBridge_nativeSetHudOpen(
    JNIEnv* env, jobject thiz, jboolean open) {
    (void)env;
    (void)thiz;
    gSharedState.hudTrayOpen.store(open == JNI_TRUE, std::memory_order_release);
}

extern "C" JNIEXPORT jboolean JNICALL
Java_org_dnpp_viveflowdesktop_NativeBridge_nativeGetHudOpen(JNIEnv* env, jobject thiz) {
    (void)env;
    (void)thiz;
    return gSharedState.hudTrayOpen.load(std::memory_order_acquire) ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jint JNICALL
Java_org_dnpp_viveflowdesktop_NativeBridge_nativeGetHudSelectedIndex(JNIEnv* env, jobject thiz) {
    (void)env;
    (void)thiz;
    return static_cast<jint>(gSharedState.hudSelectedIndex.load(std::memory_order_acquire));
}

extern "C" JNIEXPORT jlong JNICALL
Java_org_dnpp_viveflowdesktop_NativeBridge_nativePollUiEvent(JNIEnv* env, jobject thiz) {
    (void)env;
    (void)thiz;
    vfd::UiEvent ev{};
    if (!gSharedState.uiEvents.pop(&ev)) {
        return 0L;
    }
    const uint64_t typeBits = static_cast<uint64_t>(static_cast<uint8_t>(ev.type)) << 32;
    const uint64_t argBits = static_cast<uint64_t>(static_cast<uint32_t>(ev.arg));
    return static_cast<jlong>(typeBits | argBits);
}

extern "C" JNIEXPORT jlong JNICALL
Java_org_dnpp_viveflowdesktop_NativeBridge_nativeGetLastRenderAgeMs(JNIEnv* env, jobject thiz) {
    (void)env;
    (void)thiz;
    const int64_t last = gSharedState.lastRenderMonoMs.load(std::memory_order_relaxed);
    if (last <= 0) {
        return -1L;
    }
    const int64_t age = monotonicMs() - last;
    return age < 0 ? 0L : static_cast<jlong>(age);
}

extern "C" JNIEXPORT jint JNICALL
Java_org_dnpp_viveflowdesktop_NativeBridge_nativeGetSettingsPersistSeq(JNIEnv* env, jobject thiz) {
    (void)env;
    (void)thiz;
    return static_cast<jint>(gSharedState.settingsPersistSeq.load(std::memory_order_acquire));
}

extern "C" JNIEXPORT void JNICALL
Java_org_dnpp_viveflowdesktop_NativeBridge_nativeReadSpatialSettings(JNIEnv* env,
                                                                     jobject thiz,
                                                                     jfloatArray outFloats,
                                                                     jintArray outInts) {
    (void)thiz;
    if (outFloats != nullptr && env->GetArrayLength(outFloats) >= 3) {
        const jfloat floats[3] = {
            gSharedState.distanceMeters.load(std::memory_order_relaxed),
            gSharedState.widthMeters.load(std::memory_order_relaxed),
            gSharedState.cylinderRadius.load(std::memory_order_relaxed),
        };
        env->SetFloatArrayRegion(outFloats, 0, 3, floats);
    }
    if (outInts != nullptr && env->GetArrayLength(outInts) >= 5) {
        const jint ints[5] = {
            gSharedState.useCylinder.load(std::memory_order_relaxed) ? 1 : 0,
            gSharedState.bgPreset.load(std::memory_order_relaxed),
            gSharedState.use3DoF.load(std::memory_order_relaxed) ? 1 : 0,
            gSharedState.layerFilterMode.load(std::memory_order_relaxed),
            gSharedState.directTouchpadResize.load(std::memory_order_relaxed) ? 1 : 0,
        };
        env->SetIntArrayRegion(outInts, 0, 5, ints);
    }
}

extern "C" JNIEXPORT void JNICALL Java_org_dnpp_viveflowdesktop_NativeBridge_nativeReadTelemetry(
    JNIEnv* env, jobject thiz, jfloatArray outFloats, jintArray outInts) {
    (void)thiz;
    const vfd::RenderTelemetrySnapshot snap = gSharedState.readTelemetry();
    if (outFloats != nullptr && env->GetArrayLength(outFloats) >= 4) {
        const jfloat floats[4] = {
            snap.vrFps,
            snap.maxDtMs,
            snap.maxWorkMs,
            snap.videoUpdateFps,
        };
        env->SetFloatArrayRegion(outFloats, 0, 4, floats);
    }
    if (outInts != nullptr && env->GetArrayLength(outInts) >= 9) {
        const jint ints[9] = {
            static_cast<jint>(snap.miss75Count),
            static_cast<jint>(snap.skippedBlits),
            static_cast<jint>(snap.layerWidth),
            static_cast<jint>(snap.layerHeight),
            snap.hmdBatteryPct,
            snap.ctrlBatteryPct,
            snap.controllerConnected ? 1 : 0,
            snap.vsyncProtectActive ? 1 : 0,
            snap.hasVideo ? 1 : 0,
        };
        env->SetIntArrayRegion(outInts, 0, 9, ints);
    }
}

extern "C" JNIEXPORT void JNICALL
Java_org_dnpp_viveflowdesktop_NativeBridge_nativeLogStatus(JNIEnv* env, jobject thiz) {
    (void)env;
    (void)thiz;
    gSharedState.statusLogRequested.store(true, std::memory_order_release);
}
