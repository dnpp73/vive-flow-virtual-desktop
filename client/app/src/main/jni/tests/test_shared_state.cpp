#include "core/shared_state.h"
#include "tests/test_harness.h"

namespace {

using namespace vfd;

void testPackedPointerRoundtrip() {
    const uint64_t p1 = packPointerState(true, 0.3456f, 0.7891f, 42u);
    const UnpackedPointer u1 = unpackPointerState(p1);
    EXPECT_TRUE(u1.inside);
    EXPECT_EQ(u1.generation, 42u);
    EXPECT_NEAR(u1.x, 0.3456f, 1.0f / 32768.0f);
    EXPECT_NEAR(u1.y, 0.7891f, 1.0f / 32768.0f);

    // Out-of-bounds & NaN clamping
    const uint64_t p2 = packPointerState(false, -0.5f, 2.5f, 99u);
    const UnpackedPointer u2 = unpackPointerState(p2);
    EXPECT_FALSE(u2.inside);
    EXPECT_EQ(u2.generation, 99u);
    EXPECT_NEAR(u2.x, 0.0f, 1e-6f);
    EXPECT_NEAR(u2.y, 1.0f, 1e-6f);
}

void testPackedVideoSizeAndHudState() {
    uint32_t w = 0;
    uint32_t h = 0;
    unpackVideoSize(packVideoSize(2880u, 1800u), &w, &h);
    EXPECT_EQ(w, 2880u);
    EXPECT_EQ(h, 1800u);

    const UnpackedHudState hs = unpackHudState(packHudState(12345u, 1, true, false));
    EXPECT_EQ(hs.revision, 12345u);
    EXPECT_EQ(hs.slot, 1);
    EXPECT_TRUE(hs.visible);
    EXPECT_FALSE(hs.compact);
}

void testSpscRingCapacityAndOrder() {
    SpscRing<UiEvent, 8> ring;
    // Capacity 8 ring holds up to 7 elements before full
    for (int i = 0; i < 7; ++i) {
        EXPECT_TRUE(ring.push(UiEvent{UiEventType::HudTileActivated, i}));
    }
    EXPECT_FALSE(ring.push(UiEvent{UiEventType::Recentered, 99}));

    for (int i = 0; i < 7; ++i) {
        UiEvent out{};
        EXPECT_TRUE(ring.pop(&out));
        EXPECT_EQ(out.type, UiEventType::HudTileActivated);
        EXPECT_EQ(out.arg, i);
    }
    UiEvent empty{};
    EXPECT_FALSE(ring.pop(&empty));
}

void runAll() {
    testPackedPointerRoundtrip();
    testPackedVideoSizeAndHudState();
    testSpscRingCapacityAndOrder();
}

}  // namespace

VFD_TEST_MAIN("test_shared_state", runAll)
