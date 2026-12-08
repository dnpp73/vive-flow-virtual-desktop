#include "core/frame_pacer.h"
#include "tests/test_harness.h"

namespace {

using namespace vfd;

void testColdStartAndVsyncProtectionHysteresis() {
    FramePacer pacer;
    double now = 0.0;

    // Frame 0: initial boot asserts max performance
    const FrameTickDecision d0 = pacer.onFrameBegin(now, 0.0f);
    EXPECT_TRUE(d0.shouldReassertMaxPerf);
    EXPECT_FALSE(d0.vsyncProtectMode);

    // Normal 75Hz tick (13.33ms)
    now += 0.01333;
    const FrameTickDecision d1 = pacer.onFrameBegin(now, 0.01333f);
    EXPECT_FALSE(d1.vsyncProtectMode);
    EXPECT_TRUE(pacer.shouldAllowDesktopBlit(true, true, false));

    // Spike to 18.0ms (> 15.2ms) -> immediately enters VSync protection mode
    now += 0.018;
    const FrameTickDecision dSpike = pacer.onFrameBegin(now, 0.018f);
    EXPECT_TRUE(dSpike.vsyncProtectMode);
    // Paces desktop blits to every 2nd frame while blittedPrevFrame && hasValidDesktopTex
    EXPECT_FALSE(pacer.shouldAllowDesktopBlit(true, true, false));
    EXPECT_TRUE(pacer.shouldAllowDesktopBlit(false, true, false));

    // 19 clean frames are not yet enough to exit protection
    for (int i = 0; i < 19; ++i) {
        now += 0.01333;
        const FrameTickDecision d = pacer.onFrameBegin(now, 0.01333f);
        EXPECT_TRUE(d.vsyncProtectMode);
    }

    // 20th consecutive clean frame exits VSync protection cleanly
    now += 0.01333;
    const FrameTickDecision dExit = pacer.onFrameBegin(now, 0.01333f);
    EXPECT_FALSE(dExit.vsyncProtectMode);
}

void testOffHeadWakeDetectionAndTelemetryWindow() {
    FramePacer pacer;
    double now = 0.0;
    pacer.onFrameBegin(now, 0.0f);

    // Simulate 150 frames at 75Hz (2.0 seconds)
    RenderTelemetrySnapshot snap{};
    bool emitted = false;
    for (int i = 0; i < 150; ++i) {
        now += 1.0 / 75.0;
        pacer.onFrameBegin(now, 1.0f / 75.0f);
        if (i % 5 == 0) {
            pacer.recordVideoUpdate();
        }
        pacer.recordFrameWorkMs(1.7f);
        if (pacer.onFrameSubmitted(now, 1600, 900, true, true, 92, 85, &snap)) {
            emitted = true;
        }
    }
    EXPECT_TRUE(emitted);
    EXPECT_NEAR(snap.vrFps, 75.0f, 1.0f);
    EXPECT_EQ(snap.miss75Count, 0u);
    EXPECT_NEAR(snap.maxWorkMs, 1.7f, 1e-4f);
    EXPECT_EQ(snap.layerWidth, 1600u);

    // Simulate 1.5s off-head pause -> wakes up without counting as a VSync miss
    now += 1.5;
    const FrameTickDecision wake = pacer.onFrameBegin(now, 1.5f);
    EXPECT_TRUE(wake.wokeFromPause);
    EXPECT_TRUE(wake.shouldReassertMaxPerf);
    EXPECT_FALSE(wake.vsyncProtectMode);
}

void runAll() {
    testColdStartAndVsyncProtectionHysteresis();
    testOffHeadWakeDetectionAndTelemetryWindow();
}

}  // namespace

VFD_TEST_MAIN("test_frame_pacer", runAll)
