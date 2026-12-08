#pragma once

#include <cstdint>

#include "core/shared_state.h"

namespace vfd {

class HostCallbacks {
public:
    virtual ~HostCallbacks() = default;
    virtual void onRenderThreadStart() noexcept = 0;
    virtual void onRenderThreadStop() noexcept = 0;
    virtual void onGlReady(uint32_t oesTexId) noexcept = 0;
    virtual bool updateVideoTexture(float outTexMatrix[16]) noexcept = 0;
    virtual void onHeadsetActiveChanged(bool active) noexcept = 0;
};

class VrEngine {
public:
    VrEngine(SharedVrState* sharedState, HostCallbacks* callbacks) noexcept;

    int run() noexcept;

private:
    SharedVrState* mShared = nullptr;
    HostCallbacks* mCallbacks = nullptr;
};

}  // namespace vfd
