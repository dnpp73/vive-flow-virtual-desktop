package org.dnpp.viveflowdesktop.video

import android.graphics.SurfaceTexture
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import java.util.concurrent.atomic.AtomicBoolean

class SurfaceBridge(
    oesTexId: Int,
    private val onFrameAvailable: () -> Unit,
) {
    private val callbackThread = HandlerThread("SurfaceTexCallback").apply { start() }
    private val callbackHandler = Handler(callbackThread.looper)
    val surfaceTexture = SurfaceTexture(oesTexId)
    val surface = Surface(surfaceTexture)
    private val hasNewFrame = AtomicBoolean(false)

    init {
        surfaceTexture.setOnFrameAvailableListener({
            hasNewFrame.set(true)
            onFrameAvailable()
        }, callbackHandler)
    }

    /**
     * MUST be called on the Wave OpenGL ES render thread.
     */
    fun updateTexImageIfNeeded(outMatrix: FloatArray): Boolean {
        if (!hasNewFrame.compareAndSet(true, false)) {
            return false
        }
        surfaceTexture.updateTexImage()
        surfaceTexture.getTransformMatrix(outMatrix)
        return true
    }

    fun release() {
        surfaceTexture.setOnFrameAvailableListener(null)
        surface.release()
        surfaceTexture.release()
        callbackThread.quitSafely()
    }
}
