package com.aliceincradle.launcher.display

import kotlin.math.min

data class DisplayViewportRect(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float
) {
    val width: Float get() = (right - left).coerceAtLeast(0f)
    val height: Float get() = (bottom - top).coerceAtLeast(0f)
}

data class NormalizedTouchPoint(
    val normX: Float,
    val normY: Float,
    val insideViewport: Boolean
)

/**
 * Computes aspect-fit viewports inside a SurfaceView and converts raw touch coordinates
 * to normalized [0, 1] coordinates after deducting letterbox/pillarbox black bars.
 */
object DisplayViewportMapper {

    fun computeAspectFitViewport(
        surfaceWidth: Float,
        surfaceHeight: Float,
        frameWidth: Float,
        frameHeight: Float
    ): DisplayViewportRect {
        if (surfaceWidth <= 0f || surfaceHeight <= 0f || frameWidth <= 0f || frameHeight <= 0f) {
            return DisplayViewportRect(0f, 0f, surfaceWidth.coerceAtLeast(0f), surfaceHeight.coerceAtLeast(0f))
        }
        val scale = min(surfaceWidth / frameWidth, surfaceHeight / frameHeight)
        val scaledW = frameWidth * scale
        val scaledH = frameHeight * scale
        val left = (surfaceWidth - scaledW) * 0.5f
        val top = (surfaceHeight - scaledH) * 0.5f
        return DisplayViewportRect(
            left = left,
            top = top,
            right = left + scaledW,
            bottom = top + scaledH
        )
    }

    fun mapTouchToNormalized(
        rawX: Float,
        rawY: Float,
        viewport: DisplayViewportRect,
        clampOutside: Boolean = true
    ): NormalizedTouchPoint {
        val vpW = viewport.width
        val vpH = viewport.height
        if (vpW <= 0f || vpH <= 0f || !rawX.isFinite() || !rawY.isFinite()) {
            return NormalizedTouchPoint(normX = 0f, normY = 0f, insideViewport = false)
        }
        val inside = rawX >= viewport.left && rawX <= viewport.right &&
            rawY >= viewport.top && rawY <= viewport.bottom
        val nx = (rawX - viewport.left) / vpW
        val ny = (rawY - viewport.top) / vpH
        return if (clampOutside) {
            NormalizedTouchPoint(
                normX = nx.coerceIn(0f, 1f),
                normY = ny.coerceIn(0f, 1f),
                insideViewport = inside
            )
        } else {
            NormalizedTouchPoint(
                normX = nx,
                normY = ny,
                insideViewport = inside
            )
        }
    }
}
