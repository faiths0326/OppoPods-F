package moe.chenxy.oppopods.artwork

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import kotlin.math.roundToInt


//耳机图标拼接

internal object EarbudPairLayout {
    const val CANVAS_SIZE = 512
    const val LAYOUT_VERSION = 2

    data class Box(val left: Float, val top: Float, val right: Float, val bottom: Float) {
        val width: Float get() = right - left
        val height: Float get() = bottom - top
    }

    data class Placement(val left: Box, val right: Box)

    fun compute(
        leftWidth: Int,
        leftHeight: Int,
        rightWidth: Int,
        rightHeight: Int,
        canvasSize: Int = CANVAS_SIZE,
    ): Placement? {
        if (leftWidth <= 0 || leftHeight <= 0 || rightWidth <= 0 || rightHeight <= 0 || canvasSize <= 0) {
            return null
        }
        val size = canvasSize.toFloat()
        val padX = size * 0.19f
        val padY = size * 0.20f
        val availWidth = size - 2f * padX
        val availHeight = size - 2f * padY
        val gap = size * 0.03f
        val stagger = size * 0.055f
        val leftAspect = leftWidth.toFloat() / leftHeight.toFloat()
        val rightAspect = rightWidth.toFloat() / rightHeight.toFloat()
        val scale = minOf(availHeight - stagger, (availWidth - gap) / (leftAspect + rightAspect))
        if (scale <= 0f) return null
        val targetLeftW = leftAspect * scale
        val targetRightW = rightAspect * scale
        val totalWidth = targetLeftW + gap + targetRightW
        val startX = (size - totalWidth) / 2f
        val baseY = (size - scale) / 2f
        val leftTop = baseY + stagger / 2f
        val rightTop = baseY - stagger / 2f
        return Placement(
            left = Box(startX, leftTop, startX + targetLeftW, leftTop + scale),
            right = Box(startX + targetLeftW + gap, rightTop, startX + totalWidth, rightTop + scale),
        )
    }
}

internal object EarbudPairComposer {
    private const val ALPHA_TRIM_THRESHOLD = 8

    fun compose(left: Bitmap, right: Bitmap, canvasSize: Int = EarbudPairLayout.CANVAS_SIZE): Bitmap? {
        val leftBounds = opaqueBounds(left)
        val rightBounds = opaqueBounds(right)
        val placement = EarbudPairLayout.compute(
            leftWidth = leftBounds.width(),
            leftHeight = leftBounds.height(),
            rightWidth = rightBounds.width(),
            rightHeight = rightBounds.height(),
            canvasSize = canvasSize,
        ) ?: return null

        val output = Bitmap.createBitmap(canvasSize, canvasSize, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(output)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        canvas.drawBitmap(left, leftBounds, placement.left.toRectF(), paint)
        canvas.drawBitmap(right, rightBounds, placement.right.toRectF(), paint)
        return output
    }

    private fun opaqueBounds(bitmap: Bitmap): Rect {
        val width = bitmap.width
        val height = bitmap.height
        if (width <= 0 || height <= 0) return Rect(0, 0, width, height)
        val pixels = IntArray(width * height)
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
        var minX = width
        var minY = height
        var maxX = -1
        var maxY = -1
        for (y in 0 until height) {
            val rowOffset = y * width
            for (x in 0 until width) {
                val alpha = (pixels[rowOffset + x] ushr 24) and 0xFF
                if (alpha > ALPHA_TRIM_THRESHOLD) {
                    if (x < minX) minX = x
                    if (x > maxX) maxX = x
                    if (y < minY) minY = y
                    if (y > maxY) maxY = y
                }
            }
        }
        return if (maxX < minX || maxY < minY) {
            Rect(0, 0, width, height)
        } else {
            Rect(minX, minY, maxX + 1, maxY + 1)
        }
    }

    private fun EarbudPairLayout.Box.toRectF(): RectF = RectF(
        left.roundToInt().toFloat(),
        top.roundToInt().toFloat(),
        right.roundToInt().toFloat(),
        bottom.roundToInt().toFloat(),
    )
}
