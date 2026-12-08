cmake_minimum_required(VERSION 3.22.1)
project(viveflowdesktop LANGUAGES CXX)

if(NOT DEFINED VR_SDK_ROOT)
    message(FATAL_ERROR "VR_SDK_ROOT must be set to extracted wvr_client AAR directory")
endif()

add_library(wvr_api SHARED IMPORTED)
set_target_properties(wvr_api PROPERTIES
    IMPORTED_LOCATION "${VR_SDK_ROOT}/jni/${ANDROID_ABI}/libwvr_api.so"
)

add_library(viveflowdesktop SHARED
    core/frame_pacer.cpp
    core/jni_bridge.cpp
    core/vr_engine.cpp
    input/controller_logic.cpp
    input/desktop_workspace.cpp
    input/wvr_controller.cpp
    render/desktop_renderer.cpp
    render/gl_shader_utils.cpp
    render/horizon_renderer.cpp
    render/hud_renderer.cpp
)

target_compile_features(viveflowdesktop PRIVATE cxx_std_17)

target_compile_options(viveflowdesktop PRIVATE
    -Wall
    -Wextra
    -Wpedantic
    -Werror
    -fno-exceptions
    -fno-rtti
)

target_include_directories(viveflowdesktop PRIVATE
    "${CMAKE_CURRENT_SOURCE_DIR}"
)

# Treat external HTC Wave SDK headers as SYSTEM includes so third-party C headers
# do not trigger -Wpedantic warnings in our strict -Werror build.
target_include_directories(viveflowdesktop SYSTEM PRIVATE
    "${VR_SDK_ROOT}/include"
)

target_link_libraries(viveflowdesktop
    wvr_api
    GLESv3
    EGL
    android
    log
)
