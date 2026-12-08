package org.dnpp.viveflowdesktop.video

/**
 * Pooled HEVC access unit container + reference-safe bounded decoder inbox.
 *
 * Codec Reference Integrity Rule:
 *  - An IDR keyframe resets the HEVC Decoded Picture Buffer (DPB), so any older frames still
 *    waiting in the inbox when a fresh IDR arrives are safely recycled immediately (zero lag).
 *  - Inter-predicted P-frames CANNOT be selectively dropped mid-GOP without corrupting subsequent
 *    reference pictures. If the bounded queue ever overflows during a transient stall, the entire
 *    stale backlog is recycled and `needsKeyframeRequest` is raised so decoding resumes cleanly on
 *    the next IDR without macroblock smearing.
 */
class PooledEncodedFrame internal constructor(
    var data: ByteArray,
    var length: Int = 0,
    var isKeyframe: Boolean = false,
    var enqueueNanoTime: Long = 0L,
)

class FrameBufferPool(
    private val maxPooledBuffers: Int = 10,
    private val initialBufferCapacity: Int = 256 * 1024,
) {
    private val lock = Any()
    private val freeList = ArrayDeque<PooledEncodedFrame>(maxPooledBuffers)

    fun acquire(requiredSize: Int): PooledEncodedFrame {
        synchronized(lock) {
            val existing = freeList.removeLastOrNull()
            if (existing != null) {
                if (existing.data.size < requiredSize) {
                    val grown = maxOf(requiredSize, existing.data.size * 2)
                    existing.data = ByteArray(grown)
                }
                existing.length = requiredSize
                existing.isKeyframe = false
                return existing
            }
        }
        val allocSize = maxOf(initialBufferCapacity, requiredSize)
        return PooledEncodedFrame(data = ByteArray(allocSize), length = requiredSize)
    }

    fun release(frame: PooledEncodedFrame) {
        synchronized(lock) {
            if (freeList.size < maxPooledBuffers) {
                frame.length = 0
                freeList.addLast(frame)
            }
        }
    }

    fun pooledCount(): Int = synchronized(lock) { freeList.size }
}

sealed interface DecoderWorkItem {
    data class Params(
        val nalLengthSize: Int,
        val annexBCsd0: ByteArray,
    ) : DecoderWorkItem

    data class Frame(
        val pooled: PooledEncodedFrame,
    ) : DecoderWorkItem

    data object Reset : DecoderWorkItem
}

data class EnqueueOutcome(
    val droppedFrames: Int,
    val needsKeyframeRequest: Boolean,
)

class ReferenceSafeFrameQueue(
    private val pool: FrameBufferPool,
    private val maxQueuedFrames: Int = 8,
) {
    private val lock = Object()
    private val items = ArrayDeque<DecoderWorkItem>(maxQueuedFrames + 4)
    private var queuedFrameCount = 0
    private var closed = false
    private var overflowWaitingForIdr = false

    fun offerParameterSets(
        nalLengthSize: Int,
        annexBCsd0: ByteArray,
    ) {
        synchronized(lock) {
            if (closed) return
            items.addLast(DecoderWorkItem.Params(nalLengthSize, annexBCsd0))
            lock.notifyAll()
        }
    }

    fun offerReset() {
        synchronized(lock) {
            if (closed) return
            recyclePendingFramesLocked()
            items.clear()
            overflowWaitingForIdr = false
            items.addLast(DecoderWorkItem.Reset)
            lock.notifyAll()
        }
    }

    fun offerFrame(frame: PooledEncodedFrame): EnqueueOutcome {
        synchronized(lock) {
            if (closed) {
                pool.release(frame)
                return EnqueueOutcome(droppedFrames = 0, needsKeyframeRequest = false)
            }

            if (frame.isKeyframe) {
                // Fresh IDR resets DPB -> discard any older queued frames before this IDR
                val dropped = recyclePendingFramesLocked()
                overflowWaitingForIdr = false
                items.addLast(DecoderWorkItem.Frame(frame))
                queuedFrameCount = 1
                lock.notifyAll()
                return EnqueueOutcome(droppedFrames = dropped, needsKeyframeRequest = false)
            }

            if (overflowWaitingForIdr) {
                pool.release(frame)
                return EnqueueOutcome(droppedFrames = 1, needsKeyframeRequest = true)
            }

            if (queuedFrameCount >= maxQueuedFrames) {
                val dropped = recyclePendingFramesLocked() + 1
                pool.release(frame)
                overflowWaitingForIdr = true
                return EnqueueOutcome(droppedFrames = dropped, needsKeyframeRequest = true)
            }

            items.addLast(DecoderWorkItem.Frame(frame))
            queuedFrameCount++
            lock.notifyAll()
            return EnqueueOutcome(droppedFrames = 0, needsKeyframeRequest = false)
        }
    }

    @Throws(InterruptedException::class)
    fun poll(timeoutMs: Long): DecoderWorkItem? {
        synchronized(lock) {
            if (items.isEmpty() && !closed && timeoutMs > 0L) {
                lock.wait(timeoutMs)
            }
            val head = items.removeFirstOrNull() ?: return null
            if (head is DecoderWorkItem.Frame) {
                queuedFrameCount = (queuedFrameCount - 1).coerceAtLeast(0)
            }
            return head
        }
    }

    fun close() {
        synchronized(lock) {
            closed = true
            recyclePendingFramesLocked()
            items.clear()
            lock.notifyAll()
        }
    }

    private fun recyclePendingFramesLocked(): Int {
        if (queuedFrameCount == 0) return 0
        var dropped = 0
        val iter = items.iterator()
        while (iter.hasNext()) {
            val item = iter.next()
            if (item is DecoderWorkItem.Frame) {
                pool.release(item.pooled)
                iter.remove()
                dropped++
            }
        }
        queuedFrameCount = 0
        return dropped
    }
}
