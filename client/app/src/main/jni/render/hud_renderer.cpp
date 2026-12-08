#include "render/hud_renderer.h"

#include <algorithm>
#include <cstdint>

#include "common/log.h"
#include "render/gl_shader_utils.h"

namespace vfd {
namespace {

const char* kHudVertShader = R"GLSL(#version 300 es
uniform vec4 uRect;
out vec2 vUv;
void main() {
    vec2 uv = vec2(float(gl_VertexID & 1), float(gl_VertexID >> 1));
    vUv = uv;
    vec2 pos = mix(uRect.xy, uRect.zw, uv);
    gl_Position = vec4(pos, 0.0, 1.0);
}
)GLSL";

const char* kHudFragShader = R"GLSL(#version 300 es
precision mediump float;
in vec2 vUv;
out vec4 fragColor;
uniform sampler2D uHudTex;
void main() {
    fragColor = texture(uHudTex, vUv);
}
)GLSL";

}  // namespace

bool HudRenderer::init(uint32_t width, uint32_t height) noexcept {
    shutdown();
    if (width == 0 || height == 0) {
        return false;
    }

    glGenVertexArrays(1, &mVao);
    if (!createProgram()) {
        shutdown();
        return false;
    }
    if (!allocateTexture(width, height)) {
        shutdown();
        return false;
    }

    LOGI("HudRenderer initialized (%ux%u in-FBO overlay)", mWidth, mHeight);
    return true;
}

void HudRenderer::shutdown() noexcept {
    if (mHudTex != 0) {
        glDeleteTextures(1, &mHudTex);
        mHudTex = 0;
    }
    if (mProgram != 0) {
        glDeleteProgram(mProgram);
        mProgram = 0;
    }
    if (mVao != 0) {
        glDeleteVertexArrays(1, &mVao);
        mVao = 0;
    }
    mLocRect = -1;
    mWidth = 0;
    mHeight = 0;
    mHasValidTex = false;
}

bool HudRenderer::createProgram() noexcept {
    mProgram = linkGlProgram("HudRenderer", kHudVertShader, kHudFragShader);
    if (mProgram == 0) {
        return false;
    }
    glUseProgram(mProgram);
    glUniform1i(glGetUniformLocation(mProgram, "uHudTex"), 0);
    mLocRect = glGetUniformLocation(mProgram, "uRect");
    glUseProgram(0);
    return true;
}

bool HudRenderer::allocateTexture(uint32_t width, uint32_t height) noexcept {
    if (mHudTex == 0) {
        glGenTextures(1, &mHudTex);
    }
    if (mHudTex == 0) {
        return false;
    }

    glBindTexture(GL_TEXTURE_2D, mHudTex);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
    glPixelStorei(GL_UNPACK_ALIGNMENT, 4);
    glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, static_cast<GLsizei>(width),
                 static_cast<GLsizei>(height), 0, GL_RGBA, GL_UNSIGNED_BYTE, nullptr);
    glBindTexture(GL_TEXTURE_2D, 0);

    mWidth = width;
    mHeight = height;
    mHasValidTex = false;
    return true;
}

bool HudRenderer::uploadPixels(const uint8_t* rgbaPixels,
                               uint32_t width,
                               uint32_t height) noexcept {
    if (rgbaPixels == nullptr || width == 0 || height == 0) {
        return false;
    }
    if (mProgram == 0 || mVao == 0) {
        if (!init(width, height)) {
            return false;
        }
    } else if (mHudTex == 0 || width != mWidth || height != mHeight) {
        if (!allocateTexture(width, height)) {
            return false;
        }
    }

    glBindTexture(GL_TEXTURE_2D, mHudTex);
    glPixelStorei(GL_UNPACK_ALIGNMENT, 4);
    glTexSubImage2D(GL_TEXTURE_2D, 0, 0, 0, static_cast<GLsizei>(mWidth),
                    static_cast<GLsizei>(mHeight), GL_RGBA, GL_UNSIGNED_BYTE, rgbaPixels);
    glBindTexture(GL_TEXTURE_2D, 0);

    mHasValidTex = true;
    return true;
}

void HudRenderer::compositeIntoCurrentFbo(uint32_t targetWidth,
                                          uint32_t targetHeight,
                                          bool compactMode) const noexcept {
    if (!mHasValidTex || mHudTex == 0 || mProgram == 0 || mVao == 0 || targetWidth == 0 ||
        targetHeight == 0 || mWidth == 0 || mHeight == 0) {
        return;
    }

    const float tgtW = static_cast<float>(targetWidth);
    const float tgtH = static_cast<float>(targetHeight);
    const float hudAspect = static_cast<float>(mWidth) / static_cast<float>(mHeight);

    const float desiredWidthFrac = compactMode ? 0.68f : 0.78f;
    const float maxHeightFrac = compactMode ? 0.46f : 0.54f;

    float hudPxW = tgtW * desiredWidthFrac;
    float hudPxH = hudPxW / hudAspect;
    if (hudPxH > tgtH * maxHeightFrac) {
        hudPxH = tgtH * maxHeightFrac;
        hudPxW = hudPxH * hudAspect;
    }

    const float halfNdcW = hudPxW / tgtW;
    const float ndcH = (hudPxH / tgtH) * 2.0f;
    const float bottomMarginNdc = 0.08f;  // 4% margin from bottom edge
    const float x0 = -halfNdcW;
    const float x1 = halfNdcW;
    const float y0 = -1.0f + bottomMarginNdc;
    const float y1 = std::min(1.0f, y0 + ndcH);

    glEnable(GL_BLEND);
    // Android Bitmap ARGB_8888 is premultiplied alpha; keep FBO alpha = 1.0 for Opaque layer.
    glBlendFuncSeparate(GL_ONE, GL_ONE_MINUS_SRC_ALPHA, GL_ZERO, GL_ONE);

    glUseProgram(mProgram);
    glUniform4f(mLocRect, x0, y0, x1, y1);
    glActiveTexture(GL_TEXTURE0);
    glBindTexture(GL_TEXTURE_2D, mHudTex);
    glBindVertexArray(mVao);
    glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);
    glBindVertexArray(0);
    glBindTexture(GL_TEXTURE_2D, 0);
    glUseProgram(0);

    glDisable(GL_BLEND);
}

}  // namespace vfd
