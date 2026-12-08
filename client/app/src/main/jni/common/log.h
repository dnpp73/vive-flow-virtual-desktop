#pragma once

#if defined(__ANDROID__)
#include <android/log.h>
#define VFD_LOG_TAG "ViveFlowDesktop"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, VFD_LOG_TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, VFD_LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, VFD_LOG_TAG, __VA_ARGS__)
#else
#include <cstdio>
#define LOGI(...)                 \
    do {                          \
        std::printf("[INFO] ");   \
        std::printf(__VA_ARGS__); \
        std::printf("\n");        \
    } while (0)
#define LOGW(...)                 \
    do {                          \
        std::printf("[WARN] ");   \
        std::printf(__VA_ARGS__); \
        std::printf("\n");        \
    } while (0)
#define LOGE(...)                          \
    do {                                   \
        std::fprintf(stderr, "[ERR] ");    \
        std::fprintf(stderr, __VA_ARGS__); \
        std::fprintf(stderr, "\n");        \
    } while (0)
#endif
