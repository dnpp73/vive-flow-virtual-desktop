#pragma once

#include <cstdint>

#include "common/types.h"

namespace vfd {

struct FrameTickDecision {
    float rawDtMs = 0.0f;
    float clampedDtSec = 0.013333f;
    bool wokeFromPause = false;
    bool shouldReassertMaxPerf = false;
    bool vsyncProtectMode = false;
};

/**
 * Deterministic 75.0 Hz VSync frame pacer and telemetry aggregator.
 *
 * Responsibilities:
 *  - Detects wake-up gaps (> 200ms) from off-head pause and schedules max-clock re-assertion.
 *  - Activates VSync protection (> 15.2ms frame interval) during cold-start shader compilation
 *    (Wave RENDER_RMGL) so 2D desktop blits pace to 37.5Hz while head-tracking stays locked at
 * 75Hz.
 *  - Exits VSync protection only after 20 consecutive clean 75Hz frames (<= 15.2ms).
 *  - Produces 2-second window RenderTelemetrySnapshots without heap allocations.
 */
class FramePacer {
public:
    static constexpr float kTargetMissThresholdMs = 15.2f;
    static constexpr float kPauseWakeThresholdMs = 200.0f;
    static constexpr int kCleanFramesToExitProtect = 20;
    static constexpr double kInitialPerfGuardSec = 3.0;
    static constexpr double kWakePerfGuardSec = 2.0;
    static constexpr double kPerfReassertIntervalSec = 0.8;
    static constexpr double kTelemetryWindowSec = 2.0;

    FramePacer() = default;

    FrameTickDecision onFrameBegin(double nowSec, float rawDtSec) noexcept;

    bool shouldAllowDesktopBlit(bool blittedPrevFrame,
                                bool hasValidDesktopTex,
                                bool alwaysBlit) noexcept;

    void recordVideoUpdate() noexcept { ++mVideoUpdates; }
    void recordFrameWorkMs(float workMs) noexcept;

    /**
     * Records a submitted VR frame. When the 2.0s window completes, populates outSnapshot and
     * returns true; otherwise returns false.
     */
    bool onFrameSubmitted(double nowSec,
                          uint32_t layerWidth,
                          uint32_t layerHeight,
                          bool hasVideo,
                          bool controllerConnected,
                          int32_t hmdBatteryPct,
                          int32_t ctrlBatteryPct,
                          RenderTelemetrySnapshot* outSnapshot) noexcept;

    bool isVsyncProtectActive() const noexcept { return mVsyncProtectMode; }

private:
    bool mInitialized = false;
    bool mVsyncProtectMode = false;
    int mClean75Streak = 0;

    double mPerfReassertUntilSec = kInitialPerfGuardSec;
    double mLastPerfReassertSec = 0.0;
    double mWindowStartSec = 0.0;

    uint32_t mRenderFrames = 0;
    uint32_t mVideoUpdates = 0;
    uint32_t mSkippedBlits = 0;
    uint32_t mMiss75Count = 0;
    float mMaxDtMs = 0.0f;
    float mMaxWorkMs = 0.0f;
};

}  // namespace vfd
