#pragma once

#include <algorithm>
#include <array>
#include <atomic>
#include <cmath>
#include <cstddef>
#include <cstdint>

#include "common/types.h"

namespace vfd {

/**
 * Fixed-capacity lock-free Single-Producer Single-Consumer (SPSC) ring buffer.
 * Capacity must be a power of two. Zero heap allocations, wait-free push and pop.
 */
template <typename T, std::size_t Capacity>
class SpscRing {
    static_assert((Capacity & (Capacity - 1)) == 0, "Capacity must be a power of two");

public:
    bool push(const T& item) noexcept {
        const std::size_t head = mHead.load(std::memory_order_relaxed);
        const std::size_t next = (head + 1) & (Capacity - 1);
        if (next == mTail.load(std::memory_order_acquire)) {
            return false;
        }
        mSlots[head] = item;
        mHead.store(next, std::memory_order_release);
        return true;
    }

    bool pop(T* out) noexcept {
        const std::size_t tail = mTail.load(std::memory_order_relaxed);
        if (tail == mHead.load(std::memory_order_acquire)) {
            return false;
        }
        *out = mSlots[tail];
        mTail.store((tail + 1) & (Capacity - 1), std::memory_order_release);
        return true;
    }

    void clearConsumer() noexcept {
        mTail.store(mHead.load(std::memory_order_acquire), std::memory_order_release);
    }

private:
    std::array<T, Capacity> mSlots{};
    std::atomic<std::size_t> mHead{0};
    std::atomic<std::size_t> mTail{0};
};

struct UnpackedPointer {
    bool inside = false;
    float x = 0.5f;
    float y = 0.5f;
    uint32_t generation = 0;
};

/**
 * Packs normalized pointer coordinates [0, 1] + inside flag + 31-bit generation counter
 * into a single 64-bit word so 75Hz VR reads never tear X and Y across updates.
 */
inline uint64_t packPointerState(bool inside, float x, float y, uint32_t generation) noexcept {
    const float cx = std::max(0.0f, std::min(1.0f, std::isnan(x) ? 0.0f : x));
    const float cy = std::max(0.0f, std::min(1.0f, std::isnan(y) ? 0.0f : y));
    const auto qx = static_cast<uint64_t>(std::lround(cx * 65535.0f)) & 0xFFFFULL;
    const auto qy = static_cast<uint64_t>(std::lround(cy * 65535.0f)) & 0xFFFFULL;
    const uint64_t insideBit = inside ? (1ULL << 63) : 0ULL;
    const uint64_t genBits = (static_cast<uint64_t>(generation) & 0x7FFFFFFFULL) << 32;
    return insideBit | genBits | (qx << 16) | qy;
}

inline UnpackedPointer unpackPointerState(uint64_t packed) noexcept {
    UnpackedPointer out{};
    out.inside = ((packed >> 63) & 1ULL) != 0ULL;
    out.generation = static_cast<uint32_t>((packed >> 32) & 0x7FFFFFFFULL);
    const auto qx = static_cast<uint32_t>((packed >> 16) & 0xFFFFULL);
    const auto qy = static_cast<uint32_t>(packed & 0xFFFFULL);
    out.x = static_cast<float>(qx) / 65535.0f;
    out.y = static_cast<float>(qy) / 65535.0f;
    return out;
}

inline uint64_t packVideoSize(uint32_t width, uint32_t height) noexcept {
    return (static_cast<uint64_t>(width) << 32) | static_cast<uint64_t>(height);
}

inline void unpackVideoSize(uint64_t packed, uint32_t* outWidth, uint32_t* outHeight) noexcept {
    *outWidth = static_cast<uint32_t>((packed >> 32) & 0xFFFFFFFFULL);
    *outHeight = static_cast<uint32_t>(packed & 0xFFFFFFFFULL);
}

struct UnpackedHudState {
    uint32_t revision = 0;
    int slot = 0;
    bool visible = false;
    bool compact = false;
};

inline uint64_t packHudState(uint32_t revision, int slot, bool visible, bool compact) noexcept {
    const uint64_t revBits = static_cast<uint64_t>(revision) << 32;
    const uint64_t slotBit = (slot != 0) ? (1ULL << 2) : 0ULL;
    const uint64_t visBit = visible ? (1ULL << 1) : 0ULL;
    const uint64_t compBit = compact ? 1ULL : 0ULL;
    return revBits | slotBit | visBit | compBit;
}

inline UnpackedHudState unpackHudState(uint64_t packed) noexcept {
    UnpackedHudState s{};
    s.revision = static_cast<uint32_t>((packed >> 32) & 0xFFFFFFFFULL);
    s.slot = ((packed >> 2) & 1ULL) != 0ULL ? 1 : 0;
    s.visible = ((packed >> 1) & 1ULL) != 0ULL;
    s.compact = (packed & 1ULL) != 0ULL;
    return s;
}

/**
 * Lock-free bridge owning all state exchanged between Kotlin threads and the 75Hz VR thread.
 * No mutexes are ever acquired on vrMain.
 */
struct SharedVrState {
    // Heartbeat written by vrMain every frame; read by Kotlin RenderWatchdog.
    std::atomic<int64_t> lastRenderMonoMs{0};

    // High-frequency video & pointer signals (Kotlin -> vrMain).
    std::atomic<bool> frameAvailable{false};
    std::atomic<uint64_t> videoSizePacked{packVideoSize(1920, 1080)};
    std::atomic<uint32_t> videoSizeGeneration{0};
    std::atomic<uint64_t> pointerPacked{packPointerState(false, 0.5f, 0.5f, 0)};
    std::atomic<uint32_t> pointerSeqCounter{0};

    // Commands & spatial configuration (read/modified atomically; revision tracked for
    // persistence).
    std::atomic<bool> recenterRequested{false};
    std::atomic<bool> statusLogRequested{false};
    std::atomic<bool> streamDisconnectedNotify{false};

    std::atomic<float> distanceMeters{1.5f};
    std::atomic<float> widthMeters{1.6f};
    std::atomic<float> cylinderRadius{1.8f};
    std::atomic<bool> useCylinder{false};
    std::atomic<int32_t> bgPreset{static_cast<int32_t>(BackgroundPreset::HorizonDark)};
    std::atomic<bool> use3DoF{false};
    std::atomic<int32_t> layerFilterMode{static_cast<int32_t>(LayerFilterMode::AdaptivePrefilter)};
    std::atomic<bool> directTouchpadResize{false};

    // Bumped whenever vrMain changes a persisted spatial setting so Kotlin saves off-thread.
    std::atomic<uint32_t> settingsPersistSeq{0};

    // HUD state & double-buffered Direct ByteBuffer pointers.
    static constexpr int kHudTileCount = 10;
    std::atomic<bool> hudTrayOpen{false};
    std::atomic<int32_t> hudSelectedIndex{0};
    std::atomic<uint64_t> hudFrameState{0};
    std::atomic<uint32_t> hudFrameCounter{0};
    const uint8_t* hudDirectBuffers[2] = {nullptr, nullptr};
    uint32_t hudBufferWidth = 0;
    uint32_t hudBufferHeight = 0;

    // Wait-free UI event queue (vrMain -> Kotlin UiPoller).
    SpscRing<UiEvent, 32> uiEvents{};

    // Telemetry snapshot double-buffer (vrMain writes inactive slot & flips active index).
    RenderTelemetrySnapshot telemetrySlots[2]{};
    std::atomic<int> activeTelemetrySlot{0};

    void publishTelemetry(const RenderTelemetrySnapshot& snap) noexcept {
        const int next = 1 - activeTelemetrySlot.load(std::memory_order_relaxed);
        telemetrySlots[next] = snap;
        activeTelemetrySlot.store(next, std::memory_order_release);
    }

    RenderTelemetrySnapshot readTelemetry() const noexcept {
        const int idx = activeTelemetrySlot.load(std::memory_order_acquire);
        return telemetrySlots[idx];
    }
};

}  // namespace vfd
