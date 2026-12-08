#include "render/desktop_renderer.h"

#include <GLES2/gl2ext.h>

#include <algorithm>

#include "common/log.h"
#include "render/gl_shader_utils.h"
#include "render/hud_renderer.h"

namespace vfd {
namespace {

const char* kVertShader = R"GLSL(#version 300 es
out vec2 vUv;
void main() {
    vec2 pos = vec2((gl_VertexID & 1) * 2 - 1, (gl_VertexID >> 1) * 2 - 1);
    vUv = pos * 0.5 + 0.5;
    gl_Position = vec4(pos, 0.0, 1.0);
}
)GLSL";

const char* kFragShader = R"GLSL(#version 300 es
#extension GL_OES_EGL_image_external_essl3 : require
precision mediump float;

in highp vec2 vUv;
out vec4 fragColor;

uniform samplerExternalOES uVideoTex;
uniform highp mat4 uTexMatrix;
uniform highp vec4 uRgssOffsets;
uniform int uUsePrefilter;
uniform int uHasVideo;
uniform float uAspect;
uniform int uCursorInside;
uniform highp vec2 uCursorPos;
uniform float uBorderAlpha;
uniform vec3 uBorderColor;

void main() {
    vec4 color;
    if (uHasVideo == 1) {
        highp vec2 sampleUv = (uTexMatrix * vec4(vUv, 0.0, 1.0)).xy;
        vec3 rgb;
        if (uUsePrefilter == 1) {
            // Point-symmetric 4-tap Rotated-Grid Supersampling (4 unique X & Y subpixel positions)
            rgb = (
                texture(uVideoTex, sampleUv + uRgssOffsets.xy).rgb +
                texture(uVideoTex, sampleUv - uRgssOffsets.xy).rgb +
                texture(uVideoTex, sampleUv + uRgssOffsets.zw).rgb +
                texture(uVideoTex, sampleUv - uRgssOffsets.zw).rgb
            ) * 0.25;
        } else {
            rgb = texture(uVideoTex, sampleUv).rgb;
        }
        color = vec4(rgb, 1.0);

        if (uCursorInside == 1) {
            vec2 cUv = vec2(uCursorPos.x, 1.0 - uCursorPos.y);
            vec2 d = vUv - cUv;
            d.x *= uAspect;
            float dist = length(d);
            if (dist < 0.0045) {
                color = vec4(1.0, 1.0, 1.0, 1.0);
            } else if (dist < 0.0070) {
                color = vec4(0.0, 0.0, 0.0, 1.0);
            }
        }
    } else {
        vec2 grid = fract(vUv * vec2(16.0 * uAspect, 16.0));
        float line = (grid.x < 0.025 || grid.y < 0.025) ? 1.0 : 0.0;
        float border = (vUv.x < 0.007 || vUv.x > 0.993 || vUv.y < 0.011 || vUv.y > 0.989) ? 1.0 : 0.0;
        vec3 bg = mix(vec3(0.05, 0.09, 0.14), vec3(0.08, 0.15, 0.22), line);
        bg = mix(bg, vec3(0.22, 0.72, 0.64), border);
        color = vec4(bg, 1.0);
    }

    if (uBorderAlpha > 0.001) {
        float edgeX = min(vUv.x, 1.0 - vUv.x) * uAspect;
        float edgeY = min(vUv.y, 1.0 - vUv.y);
        float edge = min(edgeX, edgeY);
        float frame = 1.0 - smoothstep(0.007, 0.014, edge);
        float glow = (1.0 - smoothstep(0.010, 0.042, edge)) * 0.25;
        float mixAmt = clamp((frame * 0.85 + glow) * uBorderAlpha, 0.0, 0.9);
        color.rgb = mix(color.rgb, uBorderColor, mixAmt);
    }

    fragColor = color;
}
)GLSL";

}  // namespace

bool DesktopRenderer::init(uint32_t initialWidth,
                           uint32_t initialHeight,
                           uint32_t initialMaxLayerWidth) noexcept {
    mMaxAnisotropy = queryMaxAnisotropy(4.0f);
    LOGI("DesktopRenderer: anisotropic filter cap=%.1fx", mMaxAnisotropy);
    mMaxLayerWidth = std::max<uint32_t>(1280u, std::min<uint32_t>(2560u, initialMaxLayerWidth));

    glGenTextures(1, &mOesTex);
    glBindTexture(GL_TEXTURE_EXTERNAL_OES, mOesTex);
    glTexParameteri(GL_TEXTURE_EXTERNAL_OES, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
    glTexParameteri(GL_TEXTURE_EXTERNAL_OES, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
    glTexParameteri(GL_TEXTURE_EXTERNAL_OES, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
    glTexParameteri(GL_TEXTURE_EXTERNAL_OES, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
    glBindTexture(GL_TEXTURE_EXTERNAL_OES, 0);

    glGenVertexArrays(1, &mVao);

    if (!createProgram()) {
        return false;
    }
    mSourceWidth = initialWidth;
    mSourceHeight = initialHeight;
    return rebuildTextureQueue();
}

void DesktopRenderer::shutdown() noexcept {
    releaseTextureQueue();
    if (mProgram) {
        glDeleteProgram(mProgram);
        mProgram = 0;
    }
    if (mVao) {
        glDeleteVertexArrays(1, &mVao);
        mVao = 0;
    }
    if (mOesTex) {
        glDeleteTextures(1, &mOesTex);
        mOesTex = 0;
    }
}

bool DesktopRenderer::createProgram() noexcept {
    mProgram = linkGlProgram("DesktopRenderer", kVertShader, kFragShader);
    if (!mProgram) {
        return false;
    }

    glUseProgram(mProgram);
    glUniform1i(glGetUniformLocation(mProgram, "uVideoTex"), 0);
    mLocTexMatrix = glGetUniformLocation(mProgram, "uTexMatrix");
    mLocRgssOffsets = glGetUniformLocation(mProgram, "uRgssOffsets");
    mLocUsePrefilter = glGetUniformLocation(mProgram, "uUsePrefilter");
    mLocHasVideo = glGetUniformLocation(mProgram, "uHasVideo");
    mLocAspect = glGetUniformLocation(mProgram, "uAspect");
    mLocCursorInside = glGetUniformLocation(mProgram, "uCursorInside");
    mLocCursorPos = glGetUniformLocation(mProgram, "uCursorPos");
    mLocBorderAlpha = glGetUniformLocation(mProgram, "uBorderAlpha");
    mLocBorderColor = glGetUniformLocation(mProgram, "uBorderColor");
    glUseProgram(0);
    return true;
}

bool DesktopRenderer::rebuildTextureQueue() noexcept {
    if (mSourceWidth == 0 || mSourceHeight == 0) {
        return false;
    }

    uint32_t targetW = mSourceWidth;
    uint32_t targetH = mSourceHeight;
    if (targetW > mMaxLayerWidth) {
        targetH =
            static_cast<uint32_t>((static_cast<uint64_t>(targetH) * mMaxLayerWidth) / targetW);
        targetW = mMaxLayerWidth;
        targetW &= ~1u;
        targetH = std::max<uint32_t>(2u, targetH & ~1u);
    }

    if (mDesktopQ != nullptr && targetW == mWidth && targetH == mHeight) {
        mUsePrefilter =
            (mSourceWidth * 100u > mWidth * 108u) || (mSourceHeight * 100u > mHeight * 108u);
        return true;
    }

    releaseTextureQueue();

    WVR_TextureQueueHandle_t q =
        WVR_ObtainTextureQueue(WVR_TextureTarget_2D, WVR_TextureFormat_RGBA,
                               WVR_TextureType_UnsignedByte, targetW, targetH, 0);
    if (q == nullptr && targetW > 1920) {
        LOGW("WVR_ObtainTextureQueue failed for %ux%u; falling back to half resolution", targetW,
             targetH);
        targetW = (targetW / 2) & ~1u;
        targetH = std::max<uint32_t>(2u, (targetH / 2) & ~1u);
        q = WVR_ObtainTextureQueue(WVR_TextureTarget_2D, WVR_TextureFormat_RGBA,
                                   WVR_TextureType_UnsignedByte, targetW, targetH, 0);
    }
    if (q == nullptr) {
        LOGE("WVR_ObtainTextureQueue failed for %ux%u", targetW, targetH);
        return false;
    }

    mDesktopFbos = createFbosForWaveQueue(q, mMaxAnisotropy);
    mDesktopQ = q;
    mWidth = targetW;
    mHeight = targetH;
    mUsePrefilter =
        (mSourceWidth * 100u > mWidth * 108u) || (mSourceHeight * 100u > mHeight * 108u);

    LOGI("Desktop TextureQueue ready: layer=%ux%u source=%ux%u prefilter=%d aniso=%.1fx len=%zu",
         mWidth, mHeight, mSourceWidth, mSourceHeight, mUsePrefilter ? 1 : 0, mMaxAnisotropy,
         mDesktopFbos.size());
    return true;
}

void DesktopRenderer::releaseTextureQueue() noexcept {
    if (mDesktopQ != nullptr || !mDesktopFbos.empty()) {
        // Ensure Adreno finishes any in-flight draw into this queue before releasing it.
        glFinish();
    }
    if (!mDesktopFbos.empty()) {
        glDeleteFramebuffers(static_cast<GLsizei>(mDesktopFbos.size()), mDesktopFbos.data());
        mDesktopFbos.clear();
    }
    if (mDesktopQ != nullptr) {
        WVR_ReleaseTextureQueue(mDesktopQ);
        mDesktopQ = nullptr;
    }
    mWidth = 0;
    mHeight = 0;
}

bool DesktopRenderer::updateSourceSize(uint32_t sourceWidth, uint32_t sourceHeight) noexcept {
    if (sourceWidth == 0 || sourceHeight == 0) {
        return false;
    }
    if (sourceWidth == mSourceWidth && sourceHeight == mSourceHeight && mDesktopQ != nullptr) {
        return true;
    }
    mSourceWidth = sourceWidth;
    mSourceHeight = sourceHeight;
    return rebuildTextureQueue();
}

bool DesktopRenderer::setTargetMaxLayerWidth(uint32_t maxWidth) noexcept {
    maxWidth = std::max<uint32_t>(1280u, std::min<uint32_t>(2560u, maxWidth));
    if (maxWidth == mMaxLayerWidth && mDesktopQ != nullptr) {
        return false;
    }
    mMaxLayerWidth = maxWidth;
    return rebuildTextureQueue();
}

bool DesktopRenderer::renderToNextLayerTexture(bool hasVideo,
                                               const float texMatrix[16],
                                               bool cursorInside,
                                               float cursorX,
                                               float cursorY,
                                               float borderAlpha,
                                               const float borderColor[3],
                                               const HudRenderer* hudOverlay,
                                               bool hudCompact,
                                               WVR_TextureParams_t* outTexParams) noexcept {
    if (mDesktopQ == nullptr || mProgram == 0 || mWidth == 0 || mHeight == 0) {
        return false;
    }

    const int32_t idx = WVR_GetAvailableTextureIndex(mDesktopQ);
    if (idx < 0 || static_cast<std::size_t>(idx) >= mDesktopFbos.size()) {
        return false;
    }

    glBindFramebuffer(GL_FRAMEBUFFER, mDesktopFbos[static_cast<std::size_t>(idx)]);
    glViewport(0, 0, static_cast<GLsizei>(mWidth), static_cast<GLsizei>(mHeight));
    const GLenum att = GL_COLOR_ATTACHMENT0;
    glInvalidateFramebuffer(GL_FRAMEBUFFER, 1, &att);
    glDisable(GL_DEPTH_TEST);
    glDisable(GL_CULL_FACE);
    glDisable(GL_BLEND);

    const float invW = 1.0f / static_cast<float>(mWidth);
    const float invH = 1.0f / static_cast<float>(mHeight);
    const float duA = 0.125f * invW;
    const float dvA = 0.375f * invH;
    const float duB = -0.375f * invW;
    const float dvB = 0.125f * invH;

    const float oesAx = texMatrix[0] * duA + texMatrix[4] * dvA;
    const float oesAy = texMatrix[1] * duA + texMatrix[5] * dvA;
    const float oesBx = texMatrix[0] * duB + texMatrix[4] * dvB;
    const float oesBy = texMatrix[1] * duB + texMatrix[5] * dvB;

    glUseProgram(mProgram);
    glUniformMatrix4fv(mLocTexMatrix, 1, GL_FALSE, texMatrix);
    glUniform4f(mLocRgssOffsets, oesAx, oesAy, oesBx, oesBy);
    glUniform1i(mLocUsePrefilter, mUsePrefilter ? 1 : 0);
    glUniform1i(mLocHasVideo, hasVideo ? 1 : 0);
    glUniform1f(mLocAspect, static_cast<float>(mWidth) / static_cast<float>(mHeight));
    glUniform1i(mLocCursorInside, cursorInside ? 1 : 0);
    glUniform2f(mLocCursorPos, cursorX, cursorY);
    glUniform1f(mLocBorderAlpha, borderAlpha);
    glUniform3fv(mLocBorderColor, 1, borderColor);

    glActiveTexture(GL_TEXTURE0);
    glBindTexture(GL_TEXTURE_EXTERNAL_OES, mOesTex);
    glBindVertexArray(mVao);
    glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);
    glBindVertexArray(0);
    glBindTexture(GL_TEXTURE_EXTERNAL_OES, 0);
    glUseProgram(0);

    if (hudOverlay != nullptr) {
        hudOverlay->compositeIntoCurrentFbo(mWidth, mHeight, hudCompact);
    }

    glBindFramebuffer(GL_FRAMEBUFFER, 0);

    *outTexParams = WVR_GetTexture(mDesktopQ, idx);
    return true;
}

}  // namespace vfd
