package org.dnpp.viveflowdesktop.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.RectF
import android.graphics.Typeface
import java.nio.ByteBuffer

/**
 * Renders `HudRenderState` onto a reusable `1024x384` RGBA8 Bitmap and copies pixels into
 * double-buffered Direct ByteBuffers shared with C++ `HudRenderer` (zero per-frame heap allocation,
 * zero C++ font dependencies).
 */
class HudBitmapRenderer {
    companion object {
        const val WIDTH = 1024
        const val HEIGHT = 384
        private const val MIN_FITTED_TEXT_SIZE = 13f
    }

    val directBuffers: Array<ByteBuffer> =
        arrayOf(
            ByteBuffer.allocateDirect(WIDTH * HEIGHT * 4),
            ByteBuffer.allocateDirect(WIDTH * HEIGHT * 4),
        )

    private val bitmap: Bitmap = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
    private val canvas: Canvas = Canvas(bitmap)
    private var nextSlot: Int = 0

    private val cardFillPaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.argb(236, 13, 21, 33)
        }
    private val cardBorderPaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2.0f
            color = Color.argb(120, 72, 196, 228)
        }
    private val tileFillPaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }
    private val tileBorderPaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
        }
    private val headerPaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(235, 176, 216, 236)
            textSize = 20f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }
    private val hintPaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(180, 138, 168, 190)
            textSize = 16f
            textAlign = Paint.Align.RIGHT
            typeface = Typeface.SANS_SERIF
        }
    private val tileTitlePaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(200, 166, 192, 212)
            textSize = 17f
            typeface = Typeface.SANS_SERIF
        }
    private val tileValuePaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = 21f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }
    private val bannerTitlePaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(255, 236, 246, 255)
            textSize = 26f
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }
    private val bannerSubPaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(215, 160, 204, 226)
            textSize = 19f
            textAlign = Paint.Align.CENTER
            typeface = Typeface.SANS_SERIF
        }
    private val toastTextPaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(255, 240, 250, 255)
            textSize = 23f
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }

    private val tmpRect = RectF()

    @Volatile
    var lastMinTextScaleRatio: Float = 1.0f
        private set

    @Volatile
    var lastTightestText: String = ""
        private set

    private var currentTightestScale: Float = 1.0f
    private var currentTightestText: String = ""

    @Synchronized
    fun renderToNextBuffer(state: HudRenderState): Int {
        canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
        currentTightestScale = 1.0f
        currentTightestText = ""
        var minScale = 1.0f

        if (state.visible) {
            canvas.save()
            // Flip Y once on CPU so row 0 in OpenGL glTexSubImage2D matches UV bottom-left.
            canvas.translate(0f, HEIGHT.toFloat())
            canvas.scale(1f, -1f)

            minScale =
                if (!state.compactMode) {
                    drawFullTray(state)
                } else {
                    drawCompactOverlay(state)
                }

            canvas.restore()
        }
        lastMinTextScaleRatio = minScale
        lastTightestText = currentTightestText

        val slot = nextSlot
        nextSlot = 1 - nextSlot
        val outBuf = directBuffers[slot]
        outBuf.clear()
        bitmap.copyPixelsToBuffer(outBuf)
        outBuf.rewind()
        return slot
    }

    private fun drawFullTray(state: HudRenderState): Float {
        var minScale = 1.0f
        tmpRect.set(16f, 12f, WIDTH - 16f, HEIGHT - 12f)
        canvas.drawRoundRect(tmpRect, 24f, 24f, cardFillPaint)
        canvas.drawRoundRect(tmpRect, 24f, 24f, cardBorderPaint)

        // Reserve non-overlapping left telemetry (456px) and right hint/toast (464px) spans.
        minScale = minOf(minScale, drawFittedText(state.headerText, 40f, 48f, 456f, headerPaint))
        val rightLabel = state.toastText ?: state.controlHintText
        minScale = minOf(minScale, drawFittedText(rightLabel, WIDTH - 40f, 48f, 464f, hintPaint))

        val gridLeft = 34f
        val gridTop = 72f
        val gapX = 12f
        val gapY = 14f
        val cols = 5
        val tileW = (WIDTH - gridLeft * 2f - gapX * (cols - 1)) / cols
        val tileH = 132f
        val tileTextMaxW = tileW - 32f

        for (tile in state.tiles) {
            val col = tile.action.index % cols
            val row = tile.action.index / cols
            val x0 = gridLeft + col * (tileW + gapX)
            val y0 = gridTop + row * (tileH + gapY)
            tmpRect.set(x0, y0, x0 + tileW, y0 + tileH)

            tileFillPaint.color =
                when {
                    tile.highlighted -> Color.argb(245, 28, 54, 78)
                    tile.activeAccent -> Color.argb(225, 20, 38, 56)
                    else -> Color.argb(210, 18, 28, 42)
                }
            canvas.drawRoundRect(tmpRect, 16f, 16f, tileFillPaint)

            tileBorderPaint.strokeWidth = if (tile.highlighted) 3.0f else 1.4f
            tileBorderPaint.color =
                when {
                    tile.highlighted -> Color.argb(255, 64, 220, 255)
                    tile.activeAccent -> Color.argb(150, 58, 196, 164)
                    else -> Color.argb(80, 96, 132, 160)
                }
            canvas.drawRoundRect(tmpRect, 16f, 16f, tileBorderPaint)

            minScale =
                minOf(minScale, drawFittedText(tile.title, x0 + 16f, y0 + 44f, tileTextMaxW, tileTitlePaint))

            tileValuePaint.color =
                when {
                    tile.highlighted -> Color.argb(255, 255, 255, 255)
                    tile.activeAccent -> Color.argb(255, 108, 240, 204)
                    else -> Color.argb(235, 220, 234, 246)
                }
            minScale =
                minOf(minScale, drawFittedText(tile.valueText, x0 + 16f, y0 + 92f, tileTextMaxW, tileValuePaint))
        }
        return minScale
    }

    private fun drawCompactOverlay(state: HudRenderState): Float {
        var minScale = 1.0f
        val bannerTitle = state.statusBannerTitle
        if (bannerTitle != null) {
            tmpRect.set(64f, 68f, WIDTH - 64f, 252f)
            canvas.drawRoundRect(tmpRect, 24f, 24f, cardFillPaint)
            canvas.drawRoundRect(tmpRect, 24f, 24f, cardBorderPaint)

            canvas.save()
            canvas.clipRect(tmpRect)
            val cx = WIDTH * 0.5f
            val cardTextMaxW = tmpRect.width() - 64f
            minScale = minOf(minScale, drawFittedText(bannerTitle, cx, 130f, cardTextMaxW, bannerTitlePaint))
            val sub = state.statusBannerSub
            if (!sub.isNullOrEmpty()) {
                minScale = minOf(minScale, drawFittedText(sub, cx, 174f, cardTextMaxW, bannerSubPaint))
            }
            minScale = minOf(minScale, drawFittedText(state.headerText, cx, 218f, cardTextMaxW, bannerSubPaint))
            canvas.restore()
        }

        val toast = state.toastText
        if (toast != null) {
            val textWidth = toastTextPaint.measureText(toast)
            val pillW = (textWidth + 88f).coerceIn(280f, WIDTH - 80f)
            val x0 = (WIDTH - pillW) * 0.5f
            val y0 = if (bannerTitle != null) 276f else 256f
            tmpRect.set(x0, y0, x0 + pillW, y0 + 68f)
            canvas.drawRoundRect(tmpRect, 34f, 34f, cardFillPaint)
            canvas.drawRoundRect(tmpRect, 34f, 34f, cardBorderPaint)
            canvas.save()
            canvas.clipRect(tmpRect)
            minScale =
                minOf(
                    minScale,
                    drawFittedText(toast, WIDTH * 0.5f, y0 + 43f, pillW - 56f, toastTextPaint),
                )
            canvas.restore()
        }
        return minScale
    }

    private fun drawFittedText(
        text: String,
        x: Float,
        y: Float,
        maxWidth: Float,
        paint: Paint,
    ): Float {
        if (text.isEmpty() || maxWidth <= 0f) return 1.0f
        val origSize = paint.textSize
        val measured = paint.measureText(text)
        var scale = 1.0f
        var drawText = text
        if (measured > maxWidth) {
            scale = (maxWidth / measured).coerceAtLeast(MIN_FITTED_TEXT_SIZE / origSize)
            paint.textSize = origSize * scale
            if (scale < currentTightestScale) {
                currentTightestScale = scale
                currentTightestText = text
            }
            if (paint.measureText(drawText) > maxWidth) {
                val ellipsis = "…"
                val ellipsisW = paint.measureText(ellipsis)
                val avail = (maxWidth - ellipsisW).coerceAtLeast(0f)
                val count = paint.breakText(drawText, true, avail, null)
                drawText = if (count > 0) drawText.substring(0, count) + ellipsis else ellipsis
            }
        }
        canvas.drawText(drawText, x, y, paint)
        paint.textSize = origSize
        return scale
    }
}
