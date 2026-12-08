#pragma once

#include <wvr/wvr_device.h>
#include <wvr/wvr_types.h>

#include <cstdint>

#include "common/types.h"
#include "input/controller_logic.h"

namespace vfd {

/**
 * Thin hardware adapter between HTC Wave SDK 5.6.0 device APIs and pure ControllerLogic.
 */
class WvrControllerAdapter {
public:
    void registerInputs() noexcept;
    void onRoleChanged() noexcept;
    void logCapabilities(WVR_DeviceType type) const noexcept;

    ControllerSample pollSample(double nowSec,
                                float dtSec,
                                const WVR_DevicePosePair_t* poses,
                                uint32_t poseCount,
                                bool directTouchpadResize,
                                const WVR_PoseState_t** outHmdPose,
                                WVR_DeviceType* outActiveCtrl) noexcept;

    void triggerHaptic(WVR_DeviceType ctrl,
                       uint32_t durationUs,
                       HapticStrength strength) const noexcept;

    static int32_t readBatteryPercent(WVR_DeviceType type) noexcept;
    static const char* deviceTypeName(WVR_DeviceType type) noexcept;
    static Mat4 toMat4(const WVR_Matrix4f_t& wm) noexcept;

private:
    WVR_DeviceType mPrimaryRole = WVR_DeviceType_Controller_Right;
};

}  // namespace vfd
