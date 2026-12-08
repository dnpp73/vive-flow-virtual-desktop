#pragma once

#include <cstdint>

#include "common/types.h"

namespace vfd {

struct WorkspaceBounds {
    static constexpr float kMinDist = 0.70f;
    static constexpr float kMaxDist = 3.80f;
    static constexpr float kMinWidth = 0.80f;
    static constexpr float kMaxWidth = 3.80f;
    static constexpr float kMinRadius = 1.00f;
    static constexpr float kMaxRadius = 4.50f;
    static constexpr float kMaxPitchRad = 1.05f;
    static constexpr float kRecenterPitchDeadzoneRad = 0.17f;
    static constexpr float kRecenterPitchClampRad = 0.40f;
    static constexpr float kMaxCylinderArcRadians = 2.60f;

    static constexpr float kDefaultDist = 1.50f;
    static constexpr float kDefaultWidth = 1.60f;
    static constexpr float kDefaultRadius = 1.80f;
};

struct WorkspaceLayout {
    float distanceMeters = WorkspaceBounds::kDefaultDist;
    float widthMeters = WorkspaceBounds::kDefaultWidth;
    float cylinderRadius = WorkspaceBounds::kDefaultRadius;
    bool useCylinder = false;
    bool use3DoF = false;
    BackgroundPreset bgPreset = BackgroundPreset::HorizonDark;
    LayerFilterMode filterMode = LayerFilterMode::AdaptivePrefilter;

    void clamp() noexcept;
};

struct ScreenAnchor {
    Vec3 headPos{};
    float yaw = 0.0f;
    float pitch = 0.0f;
};

struct DesktopLayerGeometry {
    Pose3D poseTransform{};
    Vec3 size{};
    float effectiveCylinderRadius = WorkspaceBounds::kDefaultRadius;
    bool isCylinder = false;
};

struct HudLayerGeometry {
    Pose3D poseTransform{};
    Vec3 size{};
};

class BorderFeedback {
public:
    void flash(double nowSec, float durationSec, float r, float g, float b) noexcept;
    bool update(
        double nowSec, bool continuousActive, float activeR, float activeG, float activeB) noexcept;

    float alpha() const noexcept { return mAlpha; }
    const float* color() const noexcept { return mColor; }

private:
    float mAlpha = 0.0f;
    float mColor[3] = {0.25f, 0.80f, 0.95f};
    double mFlashUntilSec = 0.0;
};

float clampf(float v, float lo, float hi) noexcept;
float wrapAngleRad(float angle) noexcept;

void extractYawPitchFromPoseMatrix(const Mat4& matrix,
                                   bool isValidPose,
                                   float* outYaw,
                                   float* outPitch) noexcept;

ScreenAnchor computeAnchorFromHead(const Mat4& hmdMatrix,
                                   bool isValidPose,
                                   bool followPitch) noexcept;

Pose3D poseAtOffset(const ScreenAnchor& anchor, float forwardOffsetMeters) noexcept;

DesktopLayerGeometry computeDesktopLayerGeometry(const ScreenAnchor& anchor,
                                                 const WorkspaceLayout& layout,
                                                 uint32_t texWidth,
                                                 uint32_t texHeight) noexcept;

HudLayerGeometry computeHudLayerGeometry(const ScreenAnchor& anchor,
                                         float desktopDistanceMeters,
                                         bool compactMode) noexcept;

/**
 * Selects optimal 2D Overlay TextureQueue width so Wave ATW distortion sampling stays within
 * Nyquist bounds (< 2x minification) for the current horizontal viewing angle, saving memory
 * bandwidth while eliminating thin-font shimmer during slow head motion.
 */
uint32_t computeRecommendedLayerWidth(float distanceMeters,
                                      float widthMeters,
                                      LayerFilterMode mode,
                                      uint32_t sourceWidth) noexcept;

void applyWorkspacePreset(WorkspacePreset preset, WorkspaceLayout* layout) noexcept;

}  // namespace vfd
