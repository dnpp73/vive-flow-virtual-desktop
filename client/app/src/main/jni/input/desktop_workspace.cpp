#include "input/desktop_workspace.h"

#include <algorithm>
#include <cmath>

namespace vfd {

const char* backgroundPresetName(BackgroundPreset preset) {
    switch (preset) {
        case BackgroundPreset::HorizonDark:
            return "horizon-dark";
        case BackgroundPreset::HorizonTwilight:
            return "horizon-twilight";
        case BackgroundPreset::PitchBlack:
            return "black";
        default:
            return "horizon-dark";
    }
}

const char* layerFilterModeName(LayerFilterMode mode) {
    switch (mode) {
        case LayerFilterMode::AdaptivePrefilter:
            return "adaptive";
        case LayerFilterMode::Fixed2560:
            return "2560";
        case LayerFilterMode::Fixed2048:
            return "2048";
        case LayerFilterMode::Fixed1600:
            return "1600";
        default:
            return "adaptive";
    }
}

const char* workspacePresetName(WorkspacePreset preset) {
    switch (preset) {
        case WorkspacePreset::Reading:
            return "reading";
        case WorkspacePreset::Balanced:
            return "balanced";
        case WorkspacePreset::Wide:
            return "wide";
        default:
            return "balanced";
    }
}

float clampf(float v, float lo, float hi) noexcept {
    return std::max(lo, std::min(hi, v));
}

float wrapAngleRad(float angle) noexcept {
    while (angle > kPi) {
        angle -= 2.0f * kPi;
    }
    while (angle < -kPi) {
        angle += 2.0f * kPi;
    }
    return angle;
}

void WorkspaceLayout::clamp() noexcept {
    distanceMeters = clampf(distanceMeters, WorkspaceBounds::kMinDist, WorkspaceBounds::kMaxDist);
    widthMeters = clampf(widthMeters, WorkspaceBounds::kMinWidth, WorkspaceBounds::kMaxWidth);
    cylinderRadius =
        clampf(cylinderRadius, WorkspaceBounds::kMinRadius, WorkspaceBounds::kMaxRadius);
    const auto bgInt = static_cast<int32_t>(bgPreset);
    if (bgInt < 0 || bgInt >= static_cast<int32_t>(BackgroundPreset::Count)) {
        bgPreset = BackgroundPreset::HorizonDark;
    }
    const auto filterInt = static_cast<int32_t>(filterMode);
    if (filterInt < 0 || filterInt >= static_cast<int32_t>(LayerFilterMode::Count)) {
        filterMode = LayerFilterMode::AdaptivePrefilter;
    }
}

void extractYawPitchFromPoseMatrix(const Mat4& matrix,
                                   bool isValidPose,
                                   float* outYaw,
                                   float* outPitch) noexcept {
    if (!isValidPose) {
        *outYaw = 0.0f;
        *outPitch = 0.0f;
        return;
    }

    // Wave poseMatrix is row-major 4x4; camera/controller forward (-Z) is (-m[0][2], -m[1][2],
    // -m[2][2]).
    float fwdX = -matrix.m[0][2];
    float fwdY = -matrix.m[1][2];
    float fwdZ = -matrix.m[2][2];
    const float len = std::sqrt(fwdX * fwdX + fwdY * fwdY + fwdZ * fwdZ);
    if (len > 1e-4f) {
        fwdX /= len;
        fwdY /= len;
        fwdZ /= len;
    } else {
        fwdX = 0.0f;
        fwdY = 0.0f;
        fwdZ = -1.0f;
    }

    const float horizLen = std::sqrt(fwdX * fwdX + fwdZ * fwdZ);
    *outYaw = (horizLen > 1e-4f) ? std::atan2(-fwdX, -fwdZ) : 0.0f;
    *outPitch = std::asin(clampf(fwdY, -0.98f, 0.98f));
}

ScreenAnchor computeAnchorFromHead(const Mat4& hmdMatrix,
                                   bool isValidPose,
                                   bool followPitch) noexcept {
    ScreenAnchor anchor{};
    if (!isValidPose) {
        return anchor;
    }

    anchor.headPos = {hmdMatrix.m[0][3], hmdMatrix.m[1][3], hmdMatrix.m[2][3]};
    float yaw = 0.0f;
    float pitch = 0.0f;
    extractYawPitchFromPoseMatrix(hmdMatrix, true, &yaw, &pitch);
    anchor.yaw = yaw;
    if (followPitch) {
        if (std::fabs(pitch) < WorkspaceBounds::kRecenterPitchDeadzoneRad) {
            anchor.pitch = 0.0f;
        } else {
            anchor.pitch = clampf(pitch, -WorkspaceBounds::kRecenterPitchClampRad,
                                  WorkspaceBounds::kRecenterPitchClampRad);
        }
    } else {
        anchor.pitch = 0.0f;
    }
    return anchor;
}

Pose3D poseAtOffset(const ScreenAnchor& anchor, float forwardOffsetMeters) noexcept {
    const float cp = std::cos(anchor.pitch);
    const float sp = std::sin(anchor.pitch);
    const float cy = std::cos(anchor.yaw);
    const float sy = std::sin(anchor.yaw);
    const float fwdX = -cp * sy;
    const float fwdY = sp;
    const float fwdZ = -cp * cy;

    // Quaternion q = q_yaw(Y) * q_pitch(X) guarantees strictly zero roll (horizon-level monitor).
    const float hcy = std::cos(anchor.yaw * 0.5f);
    const float hsy = std::sin(anchor.yaw * 0.5f);
    const float hcp = std::cos(anchor.pitch * 0.5f);
    const float hsp = std::sin(anchor.pitch * 0.5f);

    Pose3D pose{};
    pose.position = {
        anchor.headPos.x + fwdX * forwardOffsetMeters,
        anchor.headPos.y + fwdY * forwardOffsetMeters,
        anchor.headPos.z + fwdZ * forwardOffsetMeters,
    };
    pose.rotation = {
        hcy * hcp,
        hcy * hsp,
        hsy * hcp,
        -hsy * hsp,
    };
    return pose;
}

DesktopLayerGeometry computeDesktopLayerGeometry(const ScreenAnchor& anchor,
                                                 const WorkspaceLayout& layout,
                                                 uint32_t texWidth,
                                                 uint32_t texHeight) noexcept {
    WorkspaceLayout clamped = layout;
    clamped.clamp();

    const float safeW = (texWidth > 0) ? static_cast<float>(texWidth) : 16.0f;
    const float safeH = (texHeight > 0) ? static_cast<float>(texHeight) : 9.0f;
    const float aspect = safeW / safeH;
    const float heightMeters = clamped.widthMeters / aspect;
    const float effRadius = std::max(clamped.cylinderRadius,
                                     clamped.widthMeters / WorkspaceBounds::kMaxCylinderArcRadians);

    DesktopLayerGeometry geom{};
    geom.isCylinder = clamped.useCylinder;
    geom.effectiveCylinderRadius = effRadius;
    // Wave Cylinder Overlay expects poseTransform on the cylinder center axis and size.z = 1.0f.
    geom.poseTransform = clamped.useCylinder
                             ? poseAtOffset(anchor, clamped.distanceMeters - effRadius)
                             : poseAtOffset(anchor, clamped.distanceMeters);
    geom.size = {clamped.widthMeters, heightMeters, clamped.useCylinder ? 1.0f : 0.0f};
    return geom;
}

HudLayerGeometry computeHudLayerGeometry(const ScreenAnchor& anchor,
                                         float desktopDistanceMeters,
                                         bool compactMode) noexcept {
    // Place HUD slightly closer than the desktop so it sits cleanly in front of Quad & Cylinder
    // without stereo vergence discomfort.
    const float hudDist = clampf(desktopDistanceMeters * 0.86f, 0.68f, 2.40f);
    ScreenAnchor hudAnchor = anchor;
    const float pitchOffset = compactMode ? -0.24f : -0.17f;
    hudAnchor.pitch = clampf(anchor.pitch + pitchOffset, -WorkspaceBounds::kMaxPitchRad,
                             WorkspaceBounds::kMaxPitchRad);

    HudLayerGeometry g{};
    g.poseTransform = poseAtOffset(hudAnchor, hudDist);
    // 1024x384 aspect ratio = 8:3 (2.6667:1). Scale physical width proportionally to distance
    // so angular size (~34 deg wide) stays consistent regardless of monitor depth.
    const float hudWidth = hudDist * 0.62f;
    const float hudHeight = hudWidth * (384.0f / 1024.0f);
    g.size = {hudWidth, hudHeight, 0.0f};
    return g;
}

uint32_t computeRecommendedLayerWidth(float distanceMeters,
                                      float widthMeters,
                                      LayerFilterMode mode,
                                      uint32_t sourceWidth) noexcept {
    switch (mode) {
        case LayerFilterMode::Fixed2560:
            return 2560;
        case LayerFilterMode::Fixed2048:
            return 2048;
        case LayerFilterMode::Fixed1600:
            return 1600;
        case LayerFilterMode::AdaptivePrefilter:
        default:
            break;
    }

    const float safeDist = std::max(WorkspaceBounds::kMinDist, distanceMeters);
    const float safeWidth = std::max(WorkspaceBounds::kMinWidth, widthMeters);
    // Horizontal angular subtense (radians) vs VIVE Flow ~100 deg (1.7453 rad) 1600px/eye LCD.
    const float fovRad = 2.0f * std::atan(safeWidth / (2.0f * safeDist));
    constexpr float kEyeFovRad = 100.0f * (kPi / 180.0f);
    const float panelPixels = 1600.0f * (fovRad / kEyeFovRad);
    // Keep intermediate 2D layer ~1.45x-1.65x panel pixels so ATW's final GL_LINEAR warp
    // minifies by < 1.7x (strictly inside 2x2 bilinear Nyquist window).
    const float idealWidth = panelPixels * 1.55f;

    uint32_t chosen = 2560;
    if (idealWidth <= 1680.0f) {
        chosen = 1600;
    } else if (idealWidth <= 2160.0f) {
        chosen = 2048;
    } else {
        chosen = 2560;
    }
    if (sourceWidth > 0 && sourceWidth < chosen) {
        // Never upscale above native video stream resolution; keep at least 1280 floor.
        return std::max<uint32_t>(1280u, (sourceWidth + 1u) & ~1u);
    }
    return chosen;
}

void applyWorkspacePreset(WorkspacePreset preset, WorkspaceLayout* layout) noexcept {
    if (layout == nullptr) {
        return;
    }
    switch (preset) {
        case WorkspacePreset::Reading:
            layout->distanceMeters = 1.30f;
            layout->widthMeters = 1.50f;
            layout->cylinderRadius = 1.80f;
            layout->useCylinder = false;
            break;
        case WorkspacePreset::Balanced:
            layout->distanceMeters = 1.50f;
            layout->widthMeters = 1.80f;
            layout->cylinderRadius = 1.80f;
            layout->useCylinder = true;
            break;
        case WorkspacePreset::Wide:
            layout->distanceMeters = 1.40f;
            layout->widthMeters = 2.20f;
            layout->cylinderRadius = 1.65f;
            layout->useCylinder = true;
            break;
        default:
            break;
    }
    layout->clamp();
}

void BorderFeedback::flash(double nowSec, float durationSec, float r, float g, float b) noexcept {
    mColor[0] = r;
    mColor[1] = g;
    mColor[2] = b;
    mFlashUntilSec = std::max(mFlashUntilSec, nowSec + static_cast<double>(durationSec));
}

bool BorderFeedback::update(
    double nowSec, bool continuousActive, float activeR, float activeG, float activeB) noexcept {
    const float prevAlpha = mAlpha;
    const float prevR = mColor[0];
    const float prevG = mColor[1];
    const float prevB = mColor[2];

    if (continuousActive) {
        mColor[0] = activeR;
        mColor[1] = activeG;
        mColor[2] = activeB;
        mAlpha = 0.85f;
    } else if (nowSec < mFlashUntilSec) {
        const double rem = mFlashUntilSec - nowSec;
        mAlpha = clampf(static_cast<float>(rem / 0.35), 0.0f, 1.0f);
    } else {
        mAlpha = 0.0f;
    }

    return std::fabs(mAlpha - prevAlpha) > 0.01f || std::fabs(mColor[0] - prevR) > 0.01f ||
           std::fabs(mColor[1] - prevG) > 0.01f || std::fabs(mColor[2] - prevB) > 0.01f;
}

}  // namespace vfd
