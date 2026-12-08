#pragma once

#include <cstdint>

#include "common/types.h"
#include "input/desktop_workspace.h"

namespace vfd {

enum class HapticStrength : uint8_t {
    None = 0,
    Weak = 1,
    Light = 2,
    Normal = 3,
};

struct ControllerSample {
    double nowSec = 0.0;
    float dtSec = 0.013333f;
    bool connected = false;
    bool systemCaptured = false;
    bool poseValid = false;
    float ctrlYaw = 0.0f;
    float ctrlPitch = 0.0f;

    bool triggerPressed = false;
    bool menuPressed = false;
    bool padClicked = false;
    bool padTouched = false;
    float padX = 0.0f;
    float padY = 0.0f;

    bool dpadUp = false;
    bool dpadDown = false;
    bool dpadLeft = false;
    bool dpadRight = false;

    bool directTouchpadResize = false;
};

struct ControllerStepOutput {
    bool continuousHighlight = false;
    bool flashBorder = false;
    float flashDurationSec = 0.0f;
    float flashColor[3] = {0.25f, 0.80f, 0.95f};

    uint32_t hapticDurationUs = 0;
    HapticStrength hapticStrength = HapticStrength::None;

    bool requestRecenter = false;
    bool requestPersist = false;
    bool isInteractingWithLayout = false;

    UiEvent events[4]{};
    int eventCount = 0;

    void pushEvent(UiEventType type, int32_t arg = 0) noexcept {
        if (eventCount < 4) {
            events[eventCount++] = UiEvent{type, arg};
        }
    }
};

/**
 * Pure C++17 state machine for the official VIVE Flow 3DoF controller.
 * Hardware-independent so every edge trigger, deadzone, spike filter, and HUD grid navigation
 * rule can be deterministically verified on host unit tests.
 */
class ControllerLogic {
public:
    static constexpr int kHudColumns = 5;
    static constexpr int kHudRows = 2;
    static constexpr int kHudTileCount = kHudColumns * kHudRows;

    static constexpr double kMenuLongPressSec = 0.55;
    static constexpr double kHudAutoCloseIdleSec = 15.0;
    static constexpr float kTouchpadSlideDeadzone = 0.06f;
    static constexpr float kTouchpadSpikeLimit = 0.55f;
    static constexpr float kHudSwipeStep = 0.36f;

    void reset() noexcept;

    ControllerStepOutput step(const ControllerSample& sample,
                              ScreenAnchor* anchor,
                              WorkspaceLayout* layout,
                              bool* hudOpen,
                              int32_t* hudSelectedIndex) noexcept;

private:
    void moveHudSelection(int dCol,
                          int dRow,
                          int32_t* hudSelectedIndex,
                          ControllerStepOutput* out) noexcept;

    bool mPrevTrigger = false;
    bool mPrevMenu = false;
    bool mPrevPadClick = false;
    bool mPrevPadTouch = false;
    bool mPrevDpadUp = false;
    bool mPrevDpadDown = false;
    bool mPrevDpadLeft = false;
    bool mPrevDpadRight = false;

    bool mDragging = false;
    float mDragStartAnchorYaw = 0.0f;
    float mDragStartAnchorPitch = 0.0f;
    float mDragStartCtrlYaw = 0.0f;
    float mDragStartCtrlPitch = 0.0f;

    double mMenuPressSec = 0.0;
    bool mMenuLongHandled = false;

    float mPadDownX = 0.0f;
    float mPadDownY = 0.0f;
    float mPadPrevX = 0.0f;
    float mPadPrevY = 0.0f;
    bool mPadSlideActive = false;
    bool mPadModifiedLayout = false;
    bool mPadSwipedInHud = false;

    double mLastHudActivitySec = 0.0;
};

}  // namespace vfd
