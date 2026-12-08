#include "render/horizon_renderer.h"

#include <wvr/wvr_projection.h>

#include <cmath>
#include <vector>

#include "common/log.h"
#include "input/desktop_workspace.h"
#include "render/gl_shader_utils.h"

namespace vfd {
namespace {

const char* kHorizonVertShader = R"GLSL(#version 300 es
uniform vec4 uFrustum;
uniform mat3 uHmdRot;
out vec3 vRayWorld;
void main() {
    vec2 pos = vec2((gl_VertexID == 1) ? 3.0 : -1.0,
                    (gl_VertexID == 2) ? 3.0 : -1.0);
    vec3 rayEye = vec3(
        (pos.x + uFrustum.y) * uFrustum.x,
        (pos.y + uFrustum.w) * uFrustum.z,
        -1.0
    );
    vRayWorld = uHmdRot * rayEye;
    gl_Position = vec4(pos, 0.0, 1.0);
}
)GLSL";

const char* kHorizonFragShader = R"GLSL(#version 300 es
precision mediump float;
in vec3 vRayWorld;
out vec4 fragColor;
uniform sampler2D uLutTex;
void main() {
    float y = vRayWorld.y * inversesqrt(dot(vRayWorld, vRayWorld));
    fragColor = texture(uLutTex, vec2(0.5, y * 0.5 + 0.5));
}
)GLSL";

float smoothstep01(float edge0, float edge1, float x) noexcept {
    const float t = clampf((x - edge0) / (edge1 - edge0), 0.0f, 1.0f);
    return t * t * (3.0f - 2.0f * t);
}

struct Rgb {
    float r;
    float g;
    float b;
};

Rgb mixRgb(Rgb a, Rgb b, float t) noexcept {
    return {a.r + (b.r - a.r) * t, a.g + (b.g - a.g) * t, a.b + (b.b - a.b) * t};
}

Rgb evalPresetColor(int preset, float y) noexcept {
    if (preset == 1) {
        const Rgb zenithCol = {0.022f, 0.030f, 0.062f};
        const Rgb midSkyCol = {0.060f, 0.074f, 0.125f};
        const Rgb glowCol = {0.195f, 0.128f, 0.132f};
        const Rgb groundTop = {0.044f, 0.040f, 0.056f};
        const Rgb nadirCol = {0.016f, 0.018f, 0.028f};

        Rgb col = (y >= 0.0f)
                      ? mixRgb(midSkyCol, zenithCol, std::pow(clampf(y, 0.0f, 1.0f), 0.55f))
                      : mixRgb(groundTop, nadirCol, std::pow(clampf(-y, 0.0f, 1.0f), 0.50f));

        const float band = std::exp(-std::fabs(y) * 9.5f);
        col = mixRgb(col, glowCol, band * 0.70f);

        const float line = smoothstep01(0.016f, 0.0f, std::fabs(y));
        col.r += 0.065f * line;
        col.g += 0.050f * line;
        col.b += 0.046f * line;
        return col;
    }

    const Rgb zenithCol = {0.014f, 0.024f, 0.044f};
    const Rgb midSkyCol = {0.038f, 0.062f, 0.100f};
    const Rgb glowCol = {0.082f, 0.126f, 0.175f};
    const Rgb groundTop = {0.024f, 0.036f, 0.056f};
    const Rgb nadirCol = {0.010f, 0.014f, 0.022f};

    Rgb col = (y >= 0.0f) ? mixRgb(midSkyCol, zenithCol, std::pow(clampf(y, 0.0f, 1.0f), 0.52f))
                          : mixRgb(groundTop, nadirCol, std::pow(clampf(-y, 0.0f, 1.0f), 0.48f));

    const float band = std::exp(-std::fabs(y) * 11.5f);
    col = mixRgb(col, glowCol, band * 0.65f);

    const float line = smoothstep01(0.015f, 0.0f, std::fabs(y));
    col.r += 0.045f * line;
    col.g += 0.072f * line;
    col.b += 0.098f * line;
    return col;
}

}  // namespace

bool HorizonRenderer::init() noexcept {
    mProgram = linkGlProgram("HorizonRenderer", kHorizonVertShader, kHorizonFragShader);
    if (!mProgram) {
        return false;
    }

    glGenVertexArrays(1, &mVao);
    glUseProgram(mProgram);
    glUniform1i(glGetUniformLocation(mProgram, "uLutTex"), 0);
    mLocFrustum = glGetUniformLocation(mProgram, "uFrustum");
    mLocHmdRot = glGetUniformLocation(mProgram, "uHmdRot");
    glUseProgram(0);

    createGradientLuts();
    cacheEyeFrustums();
    LOGI("HorizonRenderer initialized (1x512 LUT mode)");
    return true;
}

void HorizonRenderer::shutdown() noexcept {
    if (mLutTex[0] || mLutTex[1]) {
        glDeleteTextures(2, mLutTex);
        mLutTex[0] = 0;
        mLutTex[1] = 0;
    }
    if (mProgram) {
        glDeleteProgram(mProgram);
        mProgram = 0;
    }
    if (mVao) {
        glDeleteVertexArrays(1, &mVao);
        mVao = 0;
    }
    mFrustumCached = false;
}

void HorizonRenderer::createGradientLuts() noexcept {
    constexpr int kLutHeight = 512;
    glGenTextures(2, mLutTex);
    std::vector<uint8_t> pixels(static_cast<std::size_t>(kLutHeight) * 4);

    for (int preset = 0; preset < 2; ++preset) {
        for (int row = 0; row < kLutHeight; ++row) {
            const float v = (static_cast<float>(row) + 0.5f) / static_cast<float>(kLutHeight);
            const float y = v * 2.0f - 1.0f;
            const Rgb c = evalPresetColor(preset, y);
            const auto base = static_cast<std::size_t>(row) * 4;
            pixels[base + 0] = static_cast<uint8_t>(std::lround(clampf(c.r, 0.0f, 1.0f) * 255.0f));
            pixels[base + 1] = static_cast<uint8_t>(std::lround(clampf(c.g, 0.0f, 1.0f) * 255.0f));
            pixels[base + 2] = static_cast<uint8_t>(std::lround(clampf(c.b, 0.0f, 1.0f) * 255.0f));
            pixels[base + 3] = 255;
        }
        glBindTexture(GL_TEXTURE_2D, mLutTex[preset]);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
        glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, 1, kLutHeight, 0, GL_RGBA, GL_UNSIGNED_BYTE,
                     pixels.data());
    }
    glBindTexture(GL_TEXTURE_2D, 0);
}

void HorizonRenderer::cacheEyeFrustums() noexcept {
    for (int i = 0; i < 2; ++i) {
        const WVR_Eye eye = (i == 0) ? WVR_Eye_Left : WVR_Eye_Right;
        const WVR_Matrix4f_t p = WVR_GetProjection(eye, 0.1f, 100.0f);
        FrustumScale f{};
        if (std::fabs(p.m[0][0]) > 1e-4f && std::fabs(p.m[1][1]) > 1e-4f) {
            f.invM00 = 1.0f / p.m[0][0];
            f.m02 = p.m[0][2];
            f.invM11 = 1.0f / p.m[1][1];
            f.m12 = p.m[1][2];
        }
        mFrustum[i] = f;
        LOGI("Eye %d projection frustum: m00=%.4f m02=%.4f m11=%.4f m12=%.4f", i, p.m[0][0],
             p.m[0][2], p.m[1][1], p.m[1][2]);
    }
    mFrustumCached = true;
}

void HorizonRenderer::renderEye(WVR_Eye eye,
                                uint32_t width,
                                uint32_t height,
                                const WVR_PoseState_t* hmdPose,
                                BackgroundPreset preset) noexcept {
    glViewport(0, 0, static_cast<GLsizei>(width), static_cast<GLsizei>(height));

    const GLenum att = GL_COLOR_ATTACHMENT0;
    glInvalidateFramebuffer(GL_FRAMEBUFFER, 1, &att);

    if (preset == BackgroundPreset::PitchBlack || !mProgram) {
        glClearColor(0.0f, 0.0f, 0.0f, 1.0f);
        glClear(GL_COLOR_BUFFER_BIT);
        return;
    }

    if (!mFrustumCached) {
        cacheEyeFrustums();
    }

    float rotCol[9] = {
        1.0f, 0.0f, 0.0f, 0.0f, 1.0f, 0.0f, 0.0f, 0.0f, 1.0f,
    };
    if (hmdPose != nullptr && hmdPose->isValidPose) {
        const auto& m = hmdPose->poseMatrix.m;
        rotCol[0] = m[0][0];
        rotCol[1] = m[1][0];
        rotCol[2] = m[2][0];
        rotCol[3] = m[0][1];
        rotCol[4] = m[1][1];
        rotCol[5] = m[2][1];
        rotCol[6] = m[0][2];
        rotCol[7] = m[1][2];
        rotCol[8] = m[2][2];
    }

    const int eyeIdx = (eye == WVR_Eye_Right) ? 1 : 0;
    const auto& f = mFrustum[eyeIdx];
    const GLuint lut = (preset == BackgroundPreset::HorizonTwilight) ? mLutTex[1] : mLutTex[0];

    glDisable(GL_DEPTH_TEST);
    glDisable(GL_CULL_FACE);
    glDisable(GL_BLEND);

    glUseProgram(mProgram);
    glUniform4f(mLocFrustum, f.invM00, f.m02, f.invM11, f.m12);
    glUniformMatrix3fv(mLocHmdRot, 1, GL_FALSE, rotCol);

    glActiveTexture(GL_TEXTURE0);
    glBindTexture(GL_TEXTURE_2D, lut);
    glBindVertexArray(mVao);
    glDrawArrays(GL_TRIANGLES, 0, 3);
    glBindVertexArray(0);
    glBindTexture(GL_TEXTURE_2D, 0);
    glUseProgram(0);
}

}  // namespace vfd
