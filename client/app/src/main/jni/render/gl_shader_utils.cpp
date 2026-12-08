#include "render/gl_shader_utils.h"

#include <GLES2/gl2ext.h>

#include <algorithm>
#include <cstdint>
#include <cstring>

#include "common/log.h"

#ifndef GL_TEXTURE_MAX_ANISOTROPY_EXT
#define GL_TEXTURE_MAX_ANISOTROPY_EXT 0x84FE
#endif
#ifndef GL_MAX_TEXTURE_MAX_ANISOTROPY_EXT
#define GL_MAX_TEXTURE_MAX_ANISOTROPY_EXT 0x84FF
#endif

namespace vfd {

GLuint compileGlShader(const char* label, GLenum type, const char* src) noexcept {
    const GLuint shader = glCreateShader(type);
    glShaderSource(shader, 1, &src, nullptr);
    glCompileShader(shader);
    GLint ok = 0;
    glGetShaderiv(shader, GL_COMPILE_STATUS, &ok);
    if (!ok) {
        char buf[1024];
        glGetShaderInfoLog(shader, sizeof(buf), nullptr, buf);
        LOGE("%s shader compile error (0x%x): %s", label, type, buf);
        glDeleteShader(shader);
        return 0;
    }
    return shader;
}

GLuint linkGlProgram(const char* label, const char* vertSrc, const char* fragSrc) noexcept {
    const GLuint vs = compileGlShader(label, GL_VERTEX_SHADER, vertSrc);
    const GLuint fs = compileGlShader(label, GL_FRAGMENT_SHADER, fragSrc);
    if (!vs || !fs) {
        if (vs) {
            glDeleteShader(vs);
        }
        if (fs) {
            glDeleteShader(fs);
        }
        return 0;
    }

    const GLuint prog = glCreateProgram();
    glAttachShader(prog, vs);
    glAttachShader(prog, fs);
    glLinkProgram(prog);
    glDeleteShader(vs);
    glDeleteShader(fs);

    GLint ok = 0;
    glGetProgramiv(prog, GL_LINK_STATUS, &ok);
    if (!ok) {
        char buf[1024];
        glGetProgramInfoLog(prog, sizeof(buf), nullptr, buf);
        LOGE("%s program link error: %s", label, buf);
        glDeleteProgram(prog);
        return 0;
    }
    return prog;
}

bool hasGlExtension(const char* extName) noexcept {
    if (extName == nullptr) {
        return false;
    }
    GLint numExts = 0;
    glGetIntegerv(GL_NUM_EXTENSIONS, &numExts);
    for (GLint i = 0; i < numExts; ++i) {
        const auto* ext = reinterpret_cast<const char*>(glGetStringi(GL_EXTENSIONS, i));
        if (ext != nullptr && std::strcmp(ext, extName) == 0) {
            return true;
        }
    }
    return false;
}

float queryMaxAnisotropy(float desiredCap) noexcept {
    if (desiredCap <= 1.0f || !hasGlExtension("GL_EXT_texture_filter_anisotropic")) {
        return 1.0f;
    }
    GLfloat hwMax = 1.0f;
    glGetFloatv(GL_MAX_TEXTURE_MAX_ANISOTROPY_EXT, &hwMax);
    return std::max(1.0f, std::min(desiredCap, hwMax));
}

std::vector<GLuint> createFbosForWaveQueue(WVR_TextureQueueHandle_t queue,
                                           float maxAnisotropy) noexcept {
    if (queue == nullptr) {
        return {};
    }
    const uint32_t len = WVR_GetTextureQueueLength(queue);
    std::vector<GLuint> fbos(len, 0);
    glGenFramebuffers(static_cast<GLsizei>(len), fbos.data());
    for (uint32_t i = 0; i < len; ++i) {
        const WVR_TextureParams_t tp = WVR_GetTexture(queue, static_cast<int32_t>(i));
        const auto texId = static_cast<GLuint>(reinterpret_cast<uintptr_t>(tp.id));
        glBindTexture(GL_TEXTURE_2D, texId);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
        if (maxAnisotropy > 1.0f) {
            glTexParameterf(GL_TEXTURE_2D, GL_TEXTURE_MAX_ANISOTROPY_EXT, maxAnisotropy);
        }
        glBindTexture(GL_TEXTURE_2D, 0);

        glBindFramebuffer(GL_FRAMEBUFFER, fbos[i]);
        glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, texId, 0);
    }
    glBindFramebuffer(GL_FRAMEBUFFER, 0);
    return fbos;
}

}  // namespace vfd
