#include "input/wvr_controller.h"

#include <wvr/wvr_system.h>

#include <cmath>
#include <cstdio>
#include <cstring>

#include "common/log.h"
#include "input/desktop_workspace.h"

namespace vfd {

const char* WvrControllerAdapter::deviceTypeName(WVR_DeviceType type) noexcept {
    switch (type) {
        case WVR_DeviceType_HMD:
            return "HMD";
        case WVR_DeviceType_Controller_Right:
            return "Controller_Right";
        case WVR_DeviceType_Controller_Left:
            return "Controller_Left";
        default:
            return "None";
    }
}

Mat4 WvrControllerAdapter::toMat4(const WVR_Matrix4f_t& wm) noexcept {
    Mat4 out{};
    std::memcpy(out.m, wm.m, sizeof(out.m));
    return out;
}

int32_t WvrControllerAdapter::readBatteryPercent(WVR_DeviceType type) noexcept {
    if (!WVR_IsDeviceConnected(type)) {
        return -1;
    }
    const float pct = WVR_GetDeviceBatteryPercentage(type);
    if (pct < 0.0f || std::isnan(pct)) {
        return -1;
    }
    return static_cast<int32_t>(std::lround(clampf(pct, 0.0f, 1.0f) * 100.0f));
}

void WvrControllerAdapter::registerInputs() noexcept {
    WVR_SetArmModel(WVR_SimulationType_Auto);

    // Register only physical inputs verified on VIVE Flow official 3DoF controller.
    const WVR_InputAttribute_t attrs[] = {
        {WVR_InputId_Alias1_Trigger, WVR_InputType_Button | WVR_InputType_Touch,
         WVR_AnalogType_None},
        {WVR_InputId_Alias1_Touchpad,
         WVR_InputType_Button | WVR_InputType_Touch | WVR_InputType_Analog, WVR_AnalogType_2D},
        {WVR_InputId_Alias1_Menu, WVR_InputType_Button, WVR_AnalogType_None},
        {WVR_InputId_Alias1_DPad_Up, WVR_InputType_Button, WVR_AnalogType_None},
        {WVR_InputId_Alias1_DPad_Down, WVR_InputType_Button, WVR_AnalogType_None},
        {WVR_InputId_Alias1_DPad_Left, WVR_InputType_Button, WVR_AnalogType_None},
        {WVR_InputId_Alias1_DPad_Right, WVR_InputType_Button, WVR_AnalogType_None},
    };
    constexpr auto kAttrCount = static_cast<uint32_t>(sizeof(attrs) / sizeof(attrs[0]));
    const bool okR = WVR_SetInputRequest(WVR_DeviceType_Controller_Right, attrs, kAttrCount);
    const bool okL = WVR_SetInputRequest(WVR_DeviceType_Controller_Left, attrs, kAttrCount);
    mPrimaryRole = WVR_GetDefaultControllerRole();
    if (mPrimaryRole != WVR_DeviceType_Controller_Left &&
        mPrimaryRole != WVR_DeviceType_Controller_Right) {
        mPrimaryRole = WVR_DeviceType_Controller_Right;
    }
    LOGI("WVR_SetInputRequest: Right=%d Left=%d defaultRole=%s", okR ? 1 : 0, okL ? 1 : 0,
         deviceTypeName(mPrimaryRole));

    logCapabilities(WVR_DeviceType_Controller_Right);
    logCapabilities(WVR_DeviceType_Controller_Left);
}

void WvrControllerAdapter::onRoleChanged() noexcept {
    const WVR_DeviceType role = WVR_GetDefaultControllerRole();
    if (role == WVR_DeviceType_Controller_Left || role == WVR_DeviceType_Controller_Right) {
        mPrimaryRole = role;
    }
    LOGI("EVENT DeviceRoleChanged: primary=%s", deviceTypeName(mPrimaryRole));
}

void WvrControllerAdapter::logCapabilities(WVR_DeviceType type) const noexcept {
    if (!WVR_IsDeviceConnected(type)) {
        LOGI("CTRL_PROBE %s: disconnected", deviceTypeName(type));
        return;
    }
    const WVR_NumDoF dof = WVR_GetDegreeOfFreedom(type);
    const int32_t batt = readBatteryPercent(type);
    const int32_t capBtn = WVR_GetInputDeviceCapability(type, WVR_InputType_Button);
    const int32_t capTouch = WVR_GetInputDeviceCapability(type, WVR_InputType_Touch);
    const int32_t capAnalog = WVR_GetInputDeviceCapability(type, WVR_InputType_Analog);

    WVR_InputMappingPair_t table[32]{};
    const uint32_t count = WVR_GetInputMappingTable(type, table, 32);
    char mapBuf[512];
    std::size_t pos = 0;
    mapBuf[0] = '\0';
    for (uint32_t i = 0; i < count && i < 32; ++i) {
        const int written = std::snprintf(
            mapBuf + pos, sizeof(mapBuf) - pos, "%d<-%d(cap=%d,ax=%d) ",
            static_cast<int>(table[i].destination.id), static_cast<int>(table[i].source.id),
            table[i].source.capability, static_cast<int>(table[i].source.axis_type));
        if (written <= 0 || pos + static_cast<std::size_t>(written) >= sizeof(mapBuf)) {
            break;
        }
        pos += static_cast<std::size_t>(written);
    }

    LOGI(
        "CTRL_PROBE %s: connected dof=%s batt=%d%% capBtn=0x%x capTouch=0x%x capAnalog=0x%x "
        "map[%u]=[%s]",
        deviceTypeName(type), dof == WVR_NumDoF_6DoF ? "6DoF" : "3DoF", batt, capBtn, capTouch,
        capAnalog, count, mapBuf);
}

ControllerSample WvrControllerAdapter::pollSample(double nowSec,
                                                  float dtSec,
                                                  const WVR_DevicePosePair_t* poses,
                                                  uint32_t poseCount,
                                                  bool directTouchpadResize,
                                                  const WVR_PoseState_t** outHmdPose,
                                                  WVR_DeviceType* outActiveCtrl) noexcept {
    const WVR_PoseState_t* hmdPose = nullptr;
    const WVR_PoseState_t* rightPose = nullptr;
    const WVR_PoseState_t* leftPose = nullptr;

    for (uint32_t i = 0; i < poseCount; ++i) {
        if (!poses[i].pose.isValidPose) {
            continue;
        }
        if (poses[i].type == WVR_DeviceType_HMD) {
            hmdPose = &poses[i].pose;
        } else if (poses[i].type == WVR_DeviceType_Controller_Right) {
            rightPose = &poses[i].pose;
        } else if (poses[i].type == WVR_DeviceType_Controller_Left) {
            leftPose = &poses[i].pose;
        }
    }
    if (outHmdPose != nullptr) {
        *outHmdPose = hmdPose;
    }

    const WVR_DeviceType secondaryRole = (mPrimaryRole == WVR_DeviceType_Controller_Left)
                                             ? WVR_DeviceType_Controller_Right
                                             : WVR_DeviceType_Controller_Left;

    WVR_DeviceType activeCtrl = WVR_DeviceType_Invalid;
    const WVR_PoseState_t* activePose = nullptr;
    if (WVR_IsDeviceConnected(mPrimaryRole)) {
        activeCtrl = mPrimaryRole;
        activePose = (mPrimaryRole == WVR_DeviceType_Controller_Left) ? leftPose : rightPose;
    } else if (WVR_IsDeviceConnected(secondaryRole)) {
        activeCtrl = secondaryRole;
        activePose = (secondaryRole == WVR_DeviceType_Controller_Left) ? leftPose : rightPose;
    }
    if (outActiveCtrl != nullptr) {
        *outActiveCtrl = activeCtrl;
    }

    ControllerSample s{};
    s.nowSec = nowSec;
    s.dtSec = dtSec;
    s.directTouchpadResize = directTouchpadResize;
    s.connected = (activeCtrl != WVR_DeviceType_Invalid);
    s.systemCaptured = WVR_IsInputFocusCapturedBySystem();

    if (!s.connected || s.systemCaptured) {
        return s;
    }

    if (activePose != nullptr && activePose->isValidPose) {
        s.poseValid = true;
        const Mat4 m = toMat4(activePose->poseMatrix);
        extractYawPitchFromPoseMatrix(m, true, &s.ctrlYaw, &s.ctrlPitch);
    }

    s.triggerPressed = WVR_GetInputButtonState(activeCtrl, WVR_InputId_Alias1_Trigger);
    s.menuPressed = WVR_GetInputButtonState(activeCtrl, WVR_InputId_Alias1_Menu);
    s.padClicked = WVR_GetInputButtonState(activeCtrl, WVR_InputId_Alias1_Touchpad);
    s.padTouched = WVR_GetInputTouchState(activeCtrl, WVR_InputId_Alias1_Touchpad);
    const WVR_Axis_t padAxis = WVR_GetInputAnalogAxis(activeCtrl, WVR_InputId_Alias1_Touchpad);
    s.padX = padAxis.x;
    s.padY = padAxis.y;

    s.dpadUp = WVR_GetInputButtonState(activeCtrl, WVR_InputId_Alias1_DPad_Up);
    s.dpadDown = WVR_GetInputButtonState(activeCtrl, WVR_InputId_Alias1_DPad_Down);
    s.dpadLeft = WVR_GetInputButtonState(activeCtrl, WVR_InputId_Alias1_DPad_Left);
    s.dpadRight = WVR_GetInputButtonState(activeCtrl, WVR_InputId_Alias1_DPad_Right);
    return s;
}

void WvrControllerAdapter::triggerHaptic(WVR_DeviceType ctrl,
                                         uint32_t durationUs,
                                         HapticStrength strength) const noexcept {
    if (durationUs == 0 || strength == HapticStrength::None) {
        return;
    }
    if (ctrl != WVR_DeviceType_Controller_Right && ctrl != WVR_DeviceType_Controller_Left) {
        return;
    }
    WVR_Intensity intensity = WVR_Intensity_Light;
    switch (strength) {
        case HapticStrength::Weak:
            intensity = WVR_Intensity_Weak;
            break;
        case HapticStrength::Light:
            intensity = WVR_Intensity_Light;
            break;
        case HapticStrength::Normal:
            intensity = WVR_Intensity_Normal;
            break;
        case HapticStrength::None:
        default:
            return;
    }
    WVR_TriggerVibration(ctrl, WVR_InputId_Max, durationUs, 1, intensity);
}

}  // namespace vfd
