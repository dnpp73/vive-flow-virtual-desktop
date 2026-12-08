#pragma once

#include <GLES3/gl3.h>
#include <wvr/wvr_types.h>

#include <cstdint>

#include "common/types.h"

namespace vfd {

/**
 * Renders an optical-infinity (rotation-only, zero translation parallax) horizon gradient
 * into a 256x256 eye buffer using a pre-baked 1x512 LUT and zero spatial dither noise.
 */
class HorizonRenderer {
public:
    bool init() noexcept;
    void shutdown() noexcept;

    void renderEye(WVR_Eye eye,
                   uint32_t width,
                   uint32_t height,
                   const WVR_PoseState_t* hmdPose,
                   BackgroundPreset preset) noexcept;

private:
    struct FrustumScale {
        float invM00 = 1.0f;
        float m02 = 0.0f;
        float invM11 = 1.0f;
        float m12 = 0.0f;
    };

    void cacheEyeFrustums() noexcept;
    void createGradientLuts() noexcept;

    GLuint mProgram = 0;
    GLuint mVao = 0;
    GLuint mLutTex[2] = {0, 0};

    GLint mLocFrustum = -1;
    GLint mLocHmdRot = -1;

    FrustumScale mFrustum[2]{};
    bool mFrustumCached = false;
};

}  // namespace vfd
