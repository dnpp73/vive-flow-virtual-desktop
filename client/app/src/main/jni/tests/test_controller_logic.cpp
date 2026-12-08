#include "input/controller_logic.h"
#include "tests/test_harness.h"

namespace {

using namespace vfd;

ControllerSample baseSample(double nowSec) {
    ControllerSample s{};
    s.nowSec = nowSec;
    s.dtSec = 0.01333f;
    s.connected = true;
    s.systemCaptured = false;
    s.poseValid = true;
    return s;
}

void testMenuShortOpensHudAndLongToggles3DoF() {
    ControllerLogic logic;
    ScreenAnchor anchor{};
    WorkspaceLayout layout{};
    bool hudOpen = false;
    int32_t selected = 0;

    // Menu short press (0.15s) -> toggles HUD open
    ControllerSample s1 = baseSample(1.0);
    s1.menuPressed = true;
    logic.step(s1, &anchor, &layout, &hudOpen, &selected);
    EXPECT_FALSE(hudOpen);

    ControllerSample s2 = baseSample(1.15);
    s2.menuPressed = false;
    const ControllerStepOutput oShort = logic.step(s2, &anchor, &layout, &hudOpen, &selected);
    EXPECT_TRUE(hudOpen);
    EXPECT_EQ(oShort.eventCount, 1);
    EXPECT_EQ(oShort.events[0].type, UiEventType::HudToggled);
    EXPECT_EQ(oShort.events[0].arg, 1);

    // Menu long press (>= 0.55s) while HUD is open -> closes HUD and toggles 3DoF
    ControllerSample s3 = baseSample(2.0);
    s3.menuPressed = true;
    logic.step(s3, &anchor, &layout, &hudOpen, &selected);

    ControllerSample s4 = baseSample(2.60);
    s4.menuPressed = true;
    const ControllerStepOutput oLong = logic.step(s4, &anchor, &layout, &hudOpen, &selected);
    EXPECT_FALSE(hudOpen);
    EXPECT_TRUE(layout.use3DoF);
    EXPECT_TRUE(oLong.requestRecenter);
    EXPECT_TRUE(oLong.requestPersist);

    // Releasing after long press must NOT re-open HUD
    ControllerSample s5 = baseSample(2.70);
    s5.menuPressed = false;
    logic.step(s5, &anchor, &layout, &hudOpen, &selected);
    EXPECT_FALSE(hudOpen);
}

void testHudGridNavigationAndActivation() {
    ControllerLogic logic;
    ScreenAnchor anchor{};
    WorkspaceLayout layout{};
    bool hudOpen = true;
    int32_t selected = 0;

    // DPad Right -> index 1; DPad Down -> index 6 (2x5 grid)
    ControllerSample sRight = baseSample(1.0);
    sRight.dpadRight = true;
    logic.step(sRight, &anchor, &layout, &hudOpen, &selected);
    EXPECT_EQ(selected, 1);

    ControllerSample sRel = baseSample(1.05);
    logic.step(sRel, &anchor, &layout, &hudOpen, &selected);

    ControllerSample sDown = baseSample(1.10);
    sDown.dpadDown = true;
    logic.step(sDown, &anchor, &layout, &hudOpen, &selected);
    EXPECT_EQ(selected, 6);

    logic.step(baseSample(1.15), &anchor, &layout, &hudOpen, &selected);

    // Trigger press activates tile 6
    ControllerSample sAct = baseSample(1.20);
    sAct.triggerPressed = true;
    const ControllerStepOutput out = logic.step(sAct, &anchor, &layout, &hudOpen, &selected);
    EXPECT_EQ(out.eventCount, 1);
    EXPECT_EQ(out.events[0].type, UiEventType::HudTileActivated);
    EXPECT_EQ(out.events[0].arg, 6);
}

void testTriggerProtectedTouchpadResizeAndLiftOffSpikeFilter() {
    ControllerLogic logic;
    ScreenAnchor anchor{};
    WorkspaceLayout layout{};
    layout.distanceMeters = 1.50f;
    layout.widthMeters = 1.60f;
    bool hudOpen = false;
    int32_t selected = 0;

    // Accidental touchpad slide WITHOUT Trigger (and directTouchpadResize == false) -> ignored!
    ControllerSample t0 = baseSample(1.0);
    t0.padTouched = true;
    t0.padX = 0.0f;
    t0.padY = 0.0f;
    logic.step(t0, &anchor, &layout, &hudOpen, &selected);

    ControllerSample t1 = baseSample(1.02);
    t1.padTouched = true;
    t1.padX = 0.25f;
    t1.padY = 0.25f;
    logic.step(t1, &anchor, &layout, &hudOpen, &selected);
    EXPECT_NEAR(layout.distanceMeters, 1.50f, 1e-6f);
    EXPECT_NEAR(layout.widthMeters, 1.60f, 1e-6f);

    // Holding Trigger + sliding touchpad smoothly adjusts distance & width
    ControllerSample t2 = baseSample(1.04);
    t2.triggerPressed = true;
    t2.padTouched = true;
    t2.padX = 0.35f;
    t2.padY = 0.45f;
    logic.step(t2, &anchor, &layout, &hudOpen, &selected);
    const float updatedDist = layout.distanceMeters;
    const float updatedWidth = layout.widthMeters;
    EXPECT_TRUE(updatedDist > 1.50f);
    EXPECT_TRUE(updatedWidth > 1.60f);

    // Capacitive lift-off spike (dy = -0.80 >= 0.55 limit) -> rejected!
    ControllerSample tSpike = baseSample(1.06);
    tSpike.triggerPressed = true;
    tSpike.padTouched = true;
    tSpike.padX = 0.35f;
    tSpike.padY = -0.35f;
    logic.step(tSpike, &anchor, &layout, &hudOpen, &selected);
    EXPECT_NEAR(layout.distanceMeters, updatedDist, 1e-6f);
}

void runAll() {
    testMenuShortOpensHudAndLongToggles3DoF();
    testHudGridNavigationAndActivation();
    testTriggerProtectedTouchpadResizeAndLiftOffSpikeFilter();
}

}  // namespace

VFD_TEST_MAIN("test_controller_logic", runAll)
