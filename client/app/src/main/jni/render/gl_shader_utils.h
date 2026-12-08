#pragma once

#include <GLES3/gl3.h>
#include <wvr/wvr_render.h>

#include <vector>

namespace vfd {

GLuint compileGlShader(const char* label, GLenum type, const char* src) noexcept;
GLuint linkGlProgram(const char* label, const char* vertSrc, const char* fragSrc) noexcept;
bool hasGlExtension(const char* extName) noexcept;
float queryMaxAnisotropy(float desiredCap) noexcept;

std::vector<GLuint> createFbosForWaveQueue(WVR_TextureQueueHandle_t queue,
                                           float maxAnisotropy = 1.0f) noexcept;

}  // namespace vfd
