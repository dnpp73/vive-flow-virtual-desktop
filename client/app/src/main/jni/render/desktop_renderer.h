#pragma once

#include <GLES3/gl3.h>
#include <wvr/wvr_render.h>

#include <cstdint>
#include <vector>

namespace vfd {

class HudRenderer;

/**
 * Renders the decoded HEVC OES SurfaceTexture into a Wave 2D Overlay TextureQueue.
 *
 * When downscaling a high-DPI Mac stream (e.g. 2560x1440 or 2880x1800 -> 1600x900 / 2048x1152),
 * applies a zero-branch 4-tap Rotated-Grid Supersampling (RGSS) prefilter so Wave ATW's final
 * GL_LINEAR distortion warp stays inside Nyquist bounds (< 2x minification) with zero hairline
 * font shimmer and ~40-60% lower LPDDR4X memory bandwidth.
 */
class DesktopRenderer {
public:
    bool init(uint32_t initialWidth,
              uint32_t initialHeight,
              uint32_t initialMaxLayerWidth = 2048) noexcept;
    void shutdown() noexcept;

    bool updateSourceSize(uint32_t sourceWidth, uint32_t sourceHeight) noexcept;
    bool setTargetMaxLayerWidth(uint32_t maxWidth) noexcept;

    GLuint oesTextureId() const noexcept { return mOesTex; }
    uint32_t width() const noexcept { return mWidth; }
    uint32_t height() const noexcept { return mHeight; }
    uint32_t sourceWidth() const noexcept { return mSourceWidth; }
    uint32_t sourceHeight() const noexcept { return mSourceHeight; }
    uint32_t targetMaxLayerWidth() const noexcept { return mMaxLayerWidth; }
    bool isPrefilterActive() const noexcept { return mUsePrefilter; }

    bool renderToNextLayerTexture(bool hasVideo,
                                  const float texMatrix[16],
                                  bool cursorInside,
                                  float cursorX,
                                  float cursorY,
                                  float borderAlpha,
                                  const float borderColor[3],
                                  const HudRenderer* hudOverlay,
                                  bool hudCompact,
                                  WVR_TextureParams_t* outTexParams) noexcept;

private:
    bool createProgram() noexcept;
    bool rebuildTextureQueue() noexcept;
    void releaseTextureQueue() noexcept;

    GLuint mOesTex = 0;
    GLuint mVao = 0;
    GLuint mProgram = 0;
    float mMaxAnisotropy = 1.0f;

    GLint mLocTexMatrix = -1;
    GLint mLocRgssOffsets = -1;
    GLint mLocUsePrefilter = -1;
    GLint mLocHasVideo = -1;
    GLint mLocAspect = -1;
    GLint mLocCursorInside = -1;
    GLint mLocCursorPos = -1;
    GLint mLocBorderAlpha = -1;
    GLint mLocBorderColor = -1;

    WVR_TextureQueueHandle_t mDesktopQ = nullptr;
    std::vector<GLuint> mDesktopFbos;
    uint32_t mWidth = 0;
    uint32_t mHeight = 0;
    uint32_t mSourceWidth = 1920;
    uint32_t mSourceHeight = 1080;
    uint32_t mMaxLayerWidth = 2048;
    bool mUsePrefilter = false;
};

}  // namespace vfd
