package org.dnpp.viveflowdesktop.video

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class FrameBufferPoolTest {
    @Test
    fun idrKeyframeRecyclesStaleQueuedFramesWithoutBrokenReferences() {
        val pool = FrameBufferPool(maxPooledBuffers = 8, initialBufferCapacity = 1024)
        val queue = ReferenceSafeFrameQueue(pool, maxQueuedFrames = 4)

        val f1 = pool.acquire(100).apply { isKeyframe = true }
        val f2 = pool.acquire(100).apply { isKeyframe = false }
        val f3 = pool.acquire(100).apply { isKeyframe = false }
        assertEquals(EnqueueOutcome(0, false), queue.offerFrame(f1))
        assertEquals(EnqueueOutcome(0, false), queue.offerFrame(f2))
        assertEquals(EnqueueOutcome(0, false), queue.offerFrame(f3))

        // Fresh IDR arrives while 3 older frames are still queued -> all 3 recycled to pool!
        val freshIdr = pool.acquire(200).apply { isKeyframe = true }
        val outcome = queue.offerFrame(freshIdr)
        assertEquals(3, outcome.droppedFrames)
        assertFalse(outcome.needsKeyframeRequest)
        assertEquals(3, pool.pooledCount())

        val item = queue.poll(10L) as? DecoderWorkItem.Frame
        assertNotNull(item)
        assertTrue(item.pooled.isKeyframe)
        assertEquals(200, item.pooled.length)
        pool.release(item.pooled)
    }

    @Test
    fun pFrameOverflowFlushesAndGatesUntilNextIdrKeyframe() {
        val pool = FrameBufferPool(maxPooledBuffers = 8, initialBufferCapacity = 512)
        val queue = ReferenceSafeFrameQueue(pool, maxQueuedFrames = 3)

        queue.offerFrame(pool.acquire(64).apply { isKeyframe = true })
        queue.offerFrame(pool.acquire(64).apply { isKeyframe = false })
        queue.offerFrame(pool.acquire(64).apply { isKeyframe = false })

        // 4th P-frame overflows capacity=3 -> flushes all 3 + current (4 dropped) & demands IDR
        val overflowOut = queue.offerFrame(pool.acquire(64).apply { isKeyframe = false })
        assertEquals(4, overflowOut.droppedFrames)
        assertTrue(overflowOut.needsKeyframeRequest)

        // Subsequent P-frame while waiting for IDR is rejected so decoder never sees broken refs
        val orphanOut = queue.offerFrame(pool.acquire(64).apply { isKeyframe = false })
        assertEquals(1, orphanOut.droppedFrames)
        assertTrue(orphanOut.needsKeyframeRequest)

        // Next IDR cleanly unlocks the queue
        val recoveryOut = queue.offerFrame(pool.acquire(128).apply { isKeyframe = true })
        assertEquals(0, recoveryOut.droppedFrames)
        assertFalse(recoveryOut.needsKeyframeRequest)
    }
}
