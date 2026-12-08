#include <cmath>

#include "input/desktop_workspace.h"
#include "tests/test_harness.h"

namespace {

using namespace vfd;

// Converts quaternion to local +X right vector's Y component (zero iff roll == 0).
float computeLocalRightY(const Quat& q) {
    return 2.0f * (q.x * q.y + q.w * q.z);
}

Mat4 makeLookMatrix(float yawRad, float pitchRad, Vec3 pos = {}) {
    const float cp = std::cos(pitchRad);
    const float sp = std::sin(pitchRad);
    const float cy = std::cos(yawRad);
    const float sy = std::sin(yawRad);
    // Forward (-Z) = (-cp*sy, sp, -cp*cy), so +Z column is (+cp*sy, -sp, +cp*cy)
    Mat4 m{};
    m.m[0][2] = cp * sy;
    m.m[1][2] = -sp;
    m.m[2][2] = cp * cy;
    m.m[0][3] = pos.x;
    m.m[1][3] = pos.y;
    m.m[2][3] = pos.z;
    return m;
}

void testZeroRollInvariant() {
    for (float yaw = -2.8f; yaw <= 2.8f; yaw += 0.45f) {
        for (float pitch = -0.9f; pitch <= 0.9f; pitch += 0.30f) {
            ScreenAnchor a{};
            a.yaw = yaw;
            a.pitch = pitch;
            const Pose3D p = poseAtOffset(a, 1.5f);
            // Local right vector (+X rotated by q) must lie strictly in the horizontal XZ plane.
            EXPECT_NEAR(computeLocalRightY(p.rotation), 0.0f, 1e-5f);
            // Unit quaternion check
            const float normSq = p.rotation.w * p.rotation.w + p.rotation.x * p.rotation.x +
                                 p.rotation.y * p.rotation.y + p.rotation.z * p.rotation.z;
            EXPECT_NEAR(normSq, 1.0f, 1e-5f);
        }
    }
}

void testRecenterPitchDeadzoneAndClamp() {
    // Within 0.17 rad (~9.7 deg) deadzone -> snaps strictly to level (pitch == 0)
    const Mat4 slightTilt = makeLookMatrix(0.5f, 0.12f, {0.1f, 1.6f, -0.2f});
    const ScreenAnchor a1 = computeAnchorFromHead(slightTilt, true, true);
    EXPECT_NEAR(a1.yaw, 0.5f, 1e-4f);
    EXPECT_NEAR(a1.pitch, 0.0f, 1e-6f);
    EXPECT_NEAR(a1.headPos.y, 1.6f, 1e-6f);

    // Reclined gaze (0.30 rad) -> preserved
    const Mat4 reclined = makeLookMatrix(-0.4f, 0.30f);
    const ScreenAnchor a2 = computeAnchorFromHead(reclined, true, true);
    EXPECT_NEAR(a2.yaw, -0.4f, 1e-4f);
    EXPECT_NEAR(a2.pitch, 0.30f, 1e-4f);

    // Extreme upward gaze (0.85 rad) -> clamped to kRecenterPitchClampRad (0.40 rad)
    const Mat4 extreme = makeLookMatrix(0.0f, 0.85f);
    const ScreenAnchor a3 = computeAnchorFromHead(extreme, true, true);
    EXPECT_NEAR(a3.pitch, WorkspaceBounds::kRecenterPitchClampRad, 1e-5f);

    // Initial boot recenter (followPitch == false) -> always pitch == 0
    const ScreenAnchor aBoot = computeAnchorFromHead(extreme, true, false);
    EXPECT_NEAR(aBoot.pitch, 0.0f, 1e-6f);
}

void testCylinderGeometryAndArcClamp() {
    ScreenAnchor anchor{};
    WorkspaceLayout layout{};
    layout.distanceMeters = 1.5f;
    layout.widthMeters = 3.2f;
    layout.cylinderRadius = 1.0f;  // Too tight for 3.2m width; must clamp >= 3.2 / 2.6 = 1.2308m
    layout.useCylinder = true;

    const DesktopLayerGeometry g = computeDesktopLayerGeometry(anchor, layout, 2560, 1440);
    EXPECT_TRUE(g.isCylinder);
    EXPECT_NEAR(g.size.x, 3.2f, 1e-5f);
    EXPECT_NEAR(g.size.y, 1.8f, 1e-4f);
    EXPECT_NEAR(g.size.z, 1.0f, 1e-6f);
    EXPECT_TRUE(g.effectiveCylinderRadius >=
                3.2f / WorkspaceBounds::kMaxCylinderArcRadians - 1e-5f);
    // Cylinder center axis sits at -(distance - radius) along -Z when yaw=0, pitch=0
    EXPECT_NEAR(g.poseTransform.position.z, -(1.5f - g.effectiveCylinderRadius), 1e-4f);
}

void testAdaptiveLayerWidthSelection() {
    // Reading preset (~60 deg FoV -> ~960 panel px) -> recommends 1600px layer width
    const uint32_t wRead =
        computeRecommendedLayerWidth(1.30f, 1.50f, LayerFilterMode::AdaptivePrefilter, 2880);
    EXPECT_EQ(wRead, 1600u);

    // Wide preset (~76 deg FoV -> ~1220 panel px * 1.55 = ~1890) -> recommends 2048px
    const uint32_t wWide =
        computeRecommendedLayerWidth(1.40f, 2.20f, LayerFilterMode::AdaptivePrefilter, 3200);
    EXPECT_EQ(wWide, 2048u);

    // Very close / ultra-wide (> 90 deg FoV) -> steps up to 2560px
    const uint32_t wClose =
        computeRecommendedLayerWidth(0.85f, 2.40f, LayerFilterMode::AdaptivePrefilter, 3840);
    EXPECT_EQ(wClose, 2560u);

    // Never upscales past source stream width
    const uint32_t wSmallSrc =
        computeRecommendedLayerWidth(0.85f, 2.40f, LayerFilterMode::AdaptivePrefilter, 1440);
    EXPECT_EQ(wSmallSrc, 1440u);
}

void testPresetsAndBorderFeedback() {
    WorkspaceLayout l{};
    applyWorkspacePreset(WorkspacePreset::Balanced, &l);
    EXPECT_TRUE(l.useCylinder);
    EXPECT_NEAR(l.distanceMeters, 1.50f, 1e-5f);
    EXPECT_NEAR(l.widthMeters, 1.80f, 1e-5f);

    BorderFeedback bf;
    EXPECT_FALSE(bf.update(1.0, false, 0.2f, 0.8f, 0.9f));
    bf.flash(1.0, 0.4f, 0.2f, 0.9f, 0.5f);
    EXPECT_TRUE(bf.update(1.1, false, 0.2f, 0.8f, 0.9f));
    EXPECT_TRUE(bf.alpha() > 0.5f);
    bf.update(2.0, false, 0.2f, 0.8f, 0.9f);
    EXPECT_NEAR(bf.alpha(), 0.0f, 1e-6f);
}

void runAll() {
    testZeroRollInvariant();
    testRecenterPitchDeadzoneAndClamp();
    testCylinderGeometryAndArcClamp();
    testAdaptiveLayerWidthSelection();
    testPresetsAndBorderFeedback();
}

}  // namespace

VFD_TEST_MAIN("test_desktop_workspace", runAll)
