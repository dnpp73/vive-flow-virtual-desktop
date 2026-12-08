#include "core/frame_pacer.h"

#include <algorithm>

namespace vfd {

FrameTickDecision FramePacer::onFrameBegin(double nowSec, float rawDtSec) noexcept {
    FrameTickDecision d{};
    if (!mInitialized) {
        mInitialized = true;
        mWindowStartSec = nowSec;
        mPerfReassertUntilSec = nowSec + kInitialPerfGuardSec;
        mLastPerfReassertSec = nowSec;
        d.rawDtMs = 13.333f;
        d.clampedDtSec = 0.013333f;
        d.shouldReassertMaxPerf = true;
        return d;
    }

    const float rawDtMs = rawDtSec * 1000.0f;
    d.rawDtMs = rawDtMs;
    d.clampedDtSec = std::max(0.001f, std::min(0.050f, rawDtSec));

    if (rawDtMs > kPauseWakeThresholdMs) {
        d.wokeFromPause = true;
        d.shouldReassertMaxPerf = true;
        mPerfReassertUntilSec = nowSec + kWakePerfGuardSec;
        mLastPerfReassertSec = nowSec;
        mVsyncProtectMode = false;
        mClean75Streak = 0;
    } else {
        if (rawDtMs > mMaxDtMs) {
            mMaxDtMs = rawDtMs;
        }
        if (rawDtMs > kTargetMissThresholdMs) {
            ++mMiss75Count;
            mVsyncProtectMode = true;
            mClean75Streak = 0;
        } else if (mVsyncProtectMode) {
            ++mClean75Streak;
            if (mClean75Streak >= kCleanFramesToExitProtect) {
                mVsyncProtectMode = false;
            }
        }
    }

    if (!d.shouldReassertMaxPerf && nowSec < mPerfReassertUntilSec &&
        (nowSec - mLastPerfReassertSec) >= kPerfReassertIntervalSec) {
        d.shouldReassertMaxPerf = true;
        mLastPerfReassertSec = nowSec;
    }

    d.vsyncProtectMode = mVsyncProtectMode;
    return d;
}

bool FramePacer::shouldAllowDesktopBlit(bool blittedPrevFrame,
                                        bool hasValidDesktopTex,
                                        bool alwaysBlit) noexcept {
    if (mVsyncProtectMode && blittedPrevFrame && hasValidDesktopTex && !alwaysBlit) {
        ++mSkippedBlits;
        return false;
    }
    return true;
}

void FramePacer::recordFrameWorkMs(float workMs) noexcept {
    if (workMs > mMaxWorkMs) {
        mMaxWorkMs = workMs;
    }
}

bool FramePacer::onFrameSubmitted(double nowSec,
                                  uint32_t layerWidth,
                                  uint32_t layerHeight,
                                  bool hasVideo,
                                  bool controllerConnected,
                                  int32_t hmdBatteryPct,
                                  int32_t ctrlBatteryPct,
                                  RenderTelemetrySnapshot* outSnapshot) noexcept {
    ++mRenderFrames;
    const double elapsed = nowSec - mWindowStartSec;
    if (elapsed < kTelemetryWindowSec) {
        return false;
    }

    if (outSnapshot != nullptr && elapsed > 0.0) {
        RenderTelemetrySnapshot s{};
        s.vrFps = static_cast<float>(static_cast<double>(mRenderFrames) / elapsed);
        s.maxDtMs = mMaxDtMs;
        s.maxWorkMs = mMaxWorkMs;
        s.videoUpdateFps = static_cast<float>(static_cast<double>(mVideoUpdates) / elapsed);
        s.miss75Count = mMiss75Count;
        s.skippedBlits = mSkippedBlits;
        s.layerWidth = layerWidth;
        s.layerHeight = layerHeight;
        s.hmdBatteryPct = hmdBatteryPct;
        s.ctrlBatteryPct = ctrlBatteryPct;
        s.controllerConnected = controllerConnected;
        s.vsyncProtectActive = mVsyncProtectMode;
        s.hasVideo = hasVideo;
        *outSnapshot = s;
    }

    mWindowStartSec = nowSec;
    mRenderFrames = 0;
    mVideoUpdates = 0;
    mSkippedBlits = 0;
    mMiss75Count = 0;
    mMaxDtMs = 0.0f;
    mMaxWorkMs = 0.0f;
    return true;
}

}  // namespace vfd
