#pragma once

#include <cstdint>

namespace vfd {

constexpr float kPi = 3.14159265358979323846f;

struct Vec3 {
    float x = 0.0f;
    float y = 0.0f;
    float z = 0.0f;
};

struct Quat {
    float w = 1.0f;
    float x = 0.0f;
    float y = 0.0f;
    float z = 0.0f;
};

struct Pose3D {
    Vec3 position{};
    Quat rotation{};
};

// Row-major 4x4 pose matrix matching WVR_Matrix4f_t layout.
struct Mat4 {
    float m[4][4] = {
        {1.0f, 0.0f, 0.0f, 0.0f},
        {0.0f, 1.0f, 0.0f, 0.0f},
        {0.0f, 0.0f, 1.0f, 0.0f},
        {0.0f, 0.0f, 0.0f, 1.0f},
    };
};

enum class BackgroundPreset : int32_t {
    HorizonDark = 0,
    HorizonTwilight = 1,
    PitchBlack = 2,
    Count = 3,
};

const char* backgroundPresetName(BackgroundPreset preset);

enum class LayerFilterMode : int32_t {
    AdaptivePrefilter = 0,
    Fixed2560 = 1,
    Fixed2048 = 2,
    Fixed1600 = 3,
    Count = 4,
};

const char* layerFilterModeName(LayerFilterMode mode);

enum class WorkspacePreset : int32_t {
    Reading = 0,
    Balanced = 1,
    Wide = 2,
    Count = 3,
};

const char* workspacePresetName(WorkspacePreset preset);

enum class UiEventType : uint8_t {
    None = 0,
    HudToggled = 1,
    HudSelectionChanged = 2,
    HudTileActivated = 3,
    Recentered = 4,
    TrackingToggled = 5,
    ShapeToggled = 6,
    LayoutChanged = 7,
};

struct UiEvent {
    UiEventType type = UiEventType::None;
    int32_t arg = 0;
};

struct RenderTelemetrySnapshot {
    float vrFps = 0.0f;
    float maxDtMs = 0.0f;
    float maxWorkMs = 0.0f;
    float videoUpdateFps = 0.0f;
    uint32_t miss75Count = 0;
    uint32_t skippedBlits = 0;
    uint32_t layerWidth = 0;
    uint32_t layerHeight = 0;
    int32_t hmdBatteryPct = -1;
    int32_t ctrlBatteryPct = -1;
    bool controllerConnected = false;
    bool vsyncProtectActive = false;
    bool hasVideo = false;
};

}  // namespace vfd
