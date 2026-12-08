#include "input/controller_logic.h"

#include <cmath>

namespace vfd {

void ControllerLogic::reset() noexcept {
    mPrevTrigger = false;
    mPrevMenu = false;
    mPrevPadClick = false;
    mPrevPadTouch = false;
    mPrevDpadUp = false;
    mPrevDpadDown = false;
    mPrevDpadLeft = false;
    mPrevDpadRight = false;
    mDragging = false;
    mMenuLongHandled = false;
    mPadSlideActive = false;
    mPadModifiedLayout = false;
    mPadSwipedInHud = false;
}

void ControllerLogic::moveHudSelection(int dCol,
                                       int dRow,
                                       int32_t* hudSelectedIndex,
                                       ControllerStepOutput* out) noexcept {
    int idx = *hudSelectedIndex;
    if (idx < 0 || idx >= kHudTileCount) {
        idx = 0;
    }
    int col = (idx % kHudColumns + dCol + kHudColumns) % kHudColumns;
    int row = (idx / kHudColumns + dRow + kHudRows) % kHudRows;
    const int nextIdx = row * kHudColumns + col;
    if (nextIdx != *hudSelectedIndex) {
        *hudSelectedIndex = nextIdx;
        out->hapticDurationUs = 14000;
        out->hapticStrength = HapticStrength::Weak;
        out->pushEvent(UiEventType::HudSelectionChanged, nextIdx);
    }
}

ControllerStepOutput ControllerLogic::step(const ControllerSample& s,
                                           ScreenAnchor* anchor,
                                           WorkspaceLayout* layout,
                                           bool* hudOpen,
                                           int32_t* hudSelectedIndex) noexcept {
    ControllerStepOutput out{};

    if (!s.connected || s.systemCaptured || anchor == nullptr || layout == nullptr ||
        hudOpen == nullptr || hudSelectedIndex == nullptr) {
        if (mDragging) {
            out.requestPersist = true;
        }
        reset();
        return out;
    }

    // Auto-close HUD tray after idle timeout so setting the controller down clears the view.
    if (*hudOpen && mLastHudActivitySec > 0.0 &&
        (s.nowSec - mLastHudActivitySec) >= kHudAutoCloseIdleSec) {
        *hudOpen = false;
        out.pushEvent(UiEventType::HudToggled, 0);
    }

    // Menu button works identically across both modes:
    //  - Trigger + Menu or Menu Long Press (>=0.55s): toggle 6DoF <-> 3DoF Seated + recenter.
    //  - Menu Short Press (<0.55s): open/close HUD Quick Settings Tray.
    if (s.menuPressed && !mPrevMenu) {
        mMenuPressSec = s.nowSec;
        mMenuLongHandled = false;
        mLastHudActivitySec = s.nowSec;
        if (s.triggerPressed) {
            layout->use3DoF = !layout->use3DoF;
            mDragging = false;
            mMenuLongHandled = true;
            out.requestRecenter = true;
            out.requestPersist = true;
            out.flashBorder = true;
            out.flashDurationSec = 0.55f;
            out.flashColor[0] = 0.95f;
            out.flashColor[1] = 0.72f;
            out.flashColor[2] = 0.28f;
            out.hapticDurationUs = 45000;
            out.hapticStrength = HapticStrength::Normal;
            out.pushEvent(UiEventType::TrackingToggled, layout->use3DoF ? 1 : 0);
        }
    } else if (s.menuPressed && !mMenuLongHandled &&
               (s.nowSec - mMenuPressSec) >= kMenuLongPressSec) {
        layout->use3DoF = !layout->use3DoF;
        mMenuLongHandled = true;
        if (*hudOpen) {
            *hudOpen = false;
            out.pushEvent(UiEventType::HudToggled, 0);
        }
        out.requestRecenter = true;
        out.requestPersist = true;
        out.flashBorder = true;
        out.flashDurationSec = 0.55f;
        out.flashColor[0] = 0.95f;
        out.flashColor[1] = 0.72f;
        out.flashColor[2] = 0.28f;
        out.hapticDurationUs = 45000;
        out.hapticStrength = HapticStrength::Normal;
        out.pushEvent(UiEventType::TrackingToggled, layout->use3DoF ? 1 : 0);
    } else if (!s.menuPressed && mPrevMenu && !mMenuLongHandled) {
        *hudOpen = !(*hudOpen);
        mDragging = false;
        mPadSlideActive = false;
        mLastHudActivitySec = s.nowSec;
        out.hapticDurationUs = 24000;
        out.hapticStrength = HapticStrength::Light;
        out.pushEvent(UiEventType::HudToggled, *hudOpen ? 1 : 0);
    }

    if (*hudOpen) {
        // --- HUD Quick Settings Tray Navigation Mode ---
        mDragging = false;

        bool dpadMoved = false;
        if (s.dpadLeft && !mPrevDpadLeft) {
            moveHudSelection(-1, 0, hudSelectedIndex, &out);
            dpadMoved = true;
        } else if (s.dpadRight && !mPrevDpadRight) {
            moveHudSelection(1, 0, hudSelectedIndex, &out);
            dpadMoved = true;
        } else if (s.dpadUp && !mPrevDpadUp) {
            moveHudSelection(0, -1, hudSelectedIndex, &out);
            dpadMoved = true;
        } else if (s.dpadDown && !mPrevDpadDown) {
            moveHudSelection(0, 1, hudSelectedIndex, &out);
            dpadMoved = true;
        }
        if (dpadMoved) {
            mLastHudActivitySec = s.nowSec;
        }

        // Discrete touchpad swipe stepping in HUD grid
        if (s.padTouched && !mPrevPadTouch) {
            mPadPrevX = s.padX;
            mPadPrevY = s.padY;
            mPadSwipedInHud = false;
        } else if (s.padTouched && mPrevPadTouch) {
            const float dx = s.padX - mPadPrevX;
            const float dy = s.padY - mPadPrevY;
            if (std::fabs(dx) < 0.85f && std::fabs(dy) < 0.85f) {
                if (std::fabs(dx) >= kHudSwipeStep && std::fabs(dx) >= std::fabs(dy)) {
                    moveHudSelection(dx > 0.0f ? 1 : -1, 0, hudSelectedIndex, &out);
                    mPadPrevX = s.padX;
                    mPadPrevY = s.padY;
                    mPadSwipedInHud = true;
                    mLastHudActivitySec = s.nowSec;
                } else if (std::fabs(dy) >= kHudSwipeStep) {
                    // Touchpad Y: +1 is up, -1 is down
                    moveHudSelection(0, dy > 0.0f ? -1 : 1, hudSelectedIndex, &out);
                    mPadPrevX = s.padX;
                    mPadPrevY = s.padY;
                    mPadSwipedInHud = true;
                    mLastHudActivitySec = s.nowSec;
                }
            } else {
                mPadPrevX = s.padX;
                mPadPrevY = s.padY;
            }
        }

        const bool triggerClicked = s.triggerPressed && !mPrevTrigger && !s.menuPressed;
        const bool padCenterClicked =
            s.padClicked && !mPrevPadClick && !dpadMoved && !mPadSwipedInHud;
        if (triggerClicked || padCenterClicked) {
            mLastHudActivitySec = s.nowSec;
            out.hapticDurationUs = 26000;
            out.hapticStrength = HapticStrength::Normal;
            out.pushEvent(UiEventType::HudTileActivated, *hudSelectedIndex);
        }

        if (!s.padTouched && mPrevPadTouch) {
            mPadSwipedInHud = false;
        }
    } else {
        // --- Normal Desktop Spatial Manipulation Mode ---
        if (s.triggerPressed && !mPrevTrigger && !s.menuPressed) {
            if (s.poseValid) {
                mDragging = true;
                mDragStartAnchorYaw = anchor->yaw;
                mDragStartAnchorPitch = anchor->pitch;
                mDragStartCtrlYaw = s.ctrlYaw;
                mDragStartCtrlPitch = s.ctrlPitch;
                out.hapticDurationUs = 18000;
                out.hapticStrength = HapticStrength::Light;
            }
        } else if (!s.triggerPressed && mPrevTrigger) {
            if (mDragging) {
                mDragging = false;
                out.requestPersist = true;
                out.pushEvent(UiEventType::LayoutChanged, 0);
            }
        }

        if (mDragging && s.poseValid) {
            const float dYaw = wrapAngleRad(s.ctrlYaw - mDragStartCtrlYaw);
            const float dPitch = s.ctrlPitch - mDragStartCtrlPitch;
            anchor->yaw = wrapAngleRad(mDragStartAnchorYaw + dYaw);
            anchor->pitch = clampf(mDragStartAnchorPitch + dPitch, -WorkspaceBounds::kMaxPitchRad,
                                   WorkspaceBounds::kMaxPitchRad);
            out.continuousHighlight = true;
            out.isInteractingWithLayout = true;
        }

        // Touchpad 2D relative slide: active when holding Trigger (misfire-proof default)
        // or when user explicitly enables directTouchpadResize.
        const bool allowResize = s.triggerPressed || s.directTouchpadResize;
        if (s.padTouched && !mPrevPadTouch) {
            mPadDownX = s.padX;
            mPadDownY = s.padY;
            mPadPrevX = s.padX;
            mPadPrevY = s.padY;
            mPadSlideActive = false;
            mPadModifiedLayout = false;
        } else if (s.padTouched && mPrevPadTouch) {
            if (!mPadSlideActive) {
                const float moveLen = std::hypot(s.padX - mPadDownX, s.padY - mPadDownY);
                if (moveLen > kTouchpadSlideDeadzone) {
                    mPadSlideActive = true;
                    mPadPrevX = s.padX;
                    mPadPrevY = s.padY;
                }
            }
            if (mPadSlideActive && allowResize) {
                const float dx = s.padX - mPadPrevX;
                const float dy = s.padY - mPadPrevY;
                mPadPrevX = s.padX;
                mPadPrevY = s.padY;

                if (std::fabs(dx) < kTouchpadSpikeLimit && std::fabs(dy) < kTouchpadSpikeLimit &&
                    (std::fabs(dx) > 0.001f || std::fabs(dy) > 0.001f)) {
                    if (s.triggerPressed) {
                        layout->distanceMeters += dy * 1.6f;
                        layout->widthMeters += dx * 1.4f;
                    } else {
                        layout->widthMeters += dy * 1.6f;
                        if (layout->useCylinder) {
                            layout->cylinderRadius += dx * 2.0f;
                        } else {
                            layout->distanceMeters += dx * 1.2f;
                        }
                    }
                    layout->clamp();
                    mPadModifiedLayout = true;
                    out.continuousHighlight = true;
                    out.isInteractingWithLayout = true;
                }
            } else if (mPadSlideActive) {
                mPadPrevX = s.padX;
                mPadPrevY = s.padY;
            }
        } else if (!s.padTouched && mPrevPadTouch) {
            if (mPadModifiedLayout) {
                out.requestPersist = true;
                out.pushEvent(UiEventType::LayoutChanged, 0);
            }
            mPadSlideActive = false;
            mPadModifiedLayout = false;
        }

        // DPad discrete adjustment when holding Trigger (or when directTouchpadResize is on)
        bool dpadChanged = false;
        const bool anyDpadEdge = (s.dpadUp && !mPrevDpadUp) || (s.dpadDown && !mPrevDpadDown) ||
                                 (s.dpadLeft && !mPrevDpadLeft) || (s.dpadRight && !mPrevDpadRight);
        if (!mPadSlideActive && allowResize && anyDpadEdge) {
            if (s.dpadUp && !mPrevDpadUp) {
                if (s.triggerPressed) {
                    layout->distanceMeters += 0.15f;
                } else {
                    layout->widthMeters += 0.15f;
                }
                dpadChanged = true;
            } else if (s.dpadDown && !mPrevDpadDown) {
                if (s.triggerPressed) {
                    layout->distanceMeters -= 0.15f;
                } else {
                    layout->widthMeters -= 0.15f;
                }
                dpadChanged = true;
            } else if (s.dpadRight && !mPrevDpadRight) {
                if (s.triggerPressed) {
                    layout->widthMeters += 0.15f;
                } else if (layout->useCylinder) {
                    layout->cylinderRadius += 0.25f;
                } else {
                    layout->distanceMeters += 0.15f;
                }
                dpadChanged = true;
            } else if (s.dpadLeft && !mPrevDpadLeft) {
                if (s.triggerPressed) {
                    layout->widthMeters -= 0.15f;
                } else if (layout->useCylinder) {
                    layout->cylinderRadius -= 0.25f;
                } else {
                    layout->distanceMeters -= 0.15f;
                }
                dpadChanged = true;
            }
            if (dpadChanged) {
                layout->clamp();
                out.flashBorder = true;
                out.flashDurationSec = 0.30f;
                out.hapticDurationUs = 16000;
                out.hapticStrength = HapticStrength::Weak;
                out.requestPersist = true;
                out.pushEvent(UiEventType::LayoutChanged, 0);
            }
        }

        // Touchpad center click = Recenter (suppressed if used as a DPad edge press or layout
        // slide)
        if (s.padClicked && !mPrevPadClick && !anyDpadEdge && !mPadModifiedLayout) {
            out.requestRecenter = true;
            out.flashBorder = true;
            out.flashDurationSec = 0.45f;
            out.flashColor[0] = 0.25f;
            out.flashColor[1] = 0.88f;
            out.flashColor[2] = 0.58f;
            out.hapticDurationUs = 30000;
            out.hapticStrength = HapticStrength::Normal;
            out.pushEvent(UiEventType::Recentered, 0);
        }
    }

    mPrevTrigger = s.triggerPressed;
    mPrevMenu = s.menuPressed;
    mPrevPadClick = s.padClicked;
    mPrevPadTouch = s.padTouched;
    mPrevDpadUp = s.dpadUp;
    mPrevDpadDown = s.dpadDown;
    mPrevDpadLeft = s.dpadLeft;
    mPrevDpadRight = s.dpadRight;
    return out;
}

}  // namespace vfd
