#pragma once

#include <GLES3/gl3.h>

#include <cstdint>

namespace vfd {

/**
 * Composites the minimal VR HUD (Micro-Toast, Connection Status Card, and Quick Settings Tray)
 * directly inside the 2D Desktop Overlay FBO as a single premultiplied-alpha OpenGL quad pass.
 *
 * Why composite inside the 2D Desktop layer instead of submitting a 4th Wave Overlay layer:
 * Wave Runtime 4.5.0 on VIVE Flow (Adreno 615) runs single-buffer front-buffer-racing ATW with a
 * strict 6.67ms half-frame budget. Submitting a 2nd translucent Wave Overlay layer (4 total layers)
 * pushes ATW warp time to 7-8ms every frame, starving the VSync checkpoint and hanging
 * WVR_SubmitFrameLayers until VRWatchDog kills the process. Compositing into the already-bound 2D
 * desktop FBO adds zero ATW overhead and executes on-chip in Adreno GMEM.
 */
class HudRenderer {
public:
    static constexpr uint32_t kDefaultWidth = 1024;
    static constexpr uint32_t kDefaultHeight = 384;

    bool init(uint32_t width = kDefaultWidth, uint32_t height = kDefaultHeight) noexcept;
    void shutdown() noexcept;

    bool uploadPixels(const uint8_t* rgbaPixels, uint32_t width, uint32_t height) noexcept;

    /**
     * Composites the HUD onto the currently bound desktop FBO (premultiplied alpha, preserving
     * FBO alpha = 1.0 for Wave's WVR_TextureOption_Opaque desktop layer).
     */
    void compositeIntoCurrentFbo(uint32_t targetWidth,
                                 uint32_t targetHeight,
                                 bool compactMode) const noexcept;

    bool hasValidTexture() const noexcept { return mHasValidTex; }
    uint32_t width() const noexcept { return mWidth; }
    uint32_t height() const noexcept { return mHeight; }

private:
    bool createProgram() noexcept;
    bool allocateTexture(uint32_t width, uint32_t height) noexcept;

    GLuint mHudTex = 0;
    GLuint mVao = 0;
    GLuint mProgram = 0;
    GLint mLocRect = -1;
    uint32_t mWidth = 0;
    uint32_t mHeight = 0;
    bool mHasValidTex = false;
};

}  // namespace vfd
