package com.gcs.shimeji.handmouse

/**
 * Pure-Kotlin geometry used by the in-app camera preview to place normalized
 * MediaPipe landmarks on top of a `PreviewView` that uses FILL_CENTER scaling.
 */
object PreviewMapping {

    /**
     * Map a normalized landmark (0..1 of the camera frame) to view pixels for a
     * FILL_CENTER preview: the frame is scaled by `max(viewW/frameW, viewH/frameH)`
     * and the overflow is cropped evenly on both sides.
     */
    fun fillCenter(
        normalizedX: Float,
        normalizedY: Float,
        frameWidth: Int,
        frameHeight: Int,
        viewWidth: Float,
        viewHeight: Float,
    ): Pair<Float, Float> {
        if (frameWidth <= 0 || frameHeight <= 0 || viewWidth <= 0f || viewHeight <= 0f) {
            return 0f to 0f
        }
        val scale = maxOf(viewWidth / frameWidth, viewHeight / frameHeight)
        val drawnWidth = frameWidth * scale
        val drawnHeight = frameHeight * scale
        val offsetX = (viewWidth - drawnWidth) / 2f
        val offsetY = (viewHeight - drawnHeight) / 2f
        return (offsetX + normalizedX * drawnWidth) to (offsetY + normalizedY * drawnHeight)
    }
}
