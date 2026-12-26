package com.gcs.shimeji.handmouse

import kotlin.math.abs
import kotlin.math.exp

/**
 * Frame-rate independent cursor interpolator.
 *
 * Hand tracking updates the cursor 18–45 times per second, while the display refreshes at
 * 60–120 Hz. Without interpolation the pointer visibly "steps". This animator advances the
 * drawn position towards the latest tracked target on every display frame, so the cursor keeps
 * up with the hand while staying perfectly smooth.
 */
class CursorAnimator(
    private val responseHz: Float = 26f,
) {
    var x: Float = 0f
        private set
    var y: Float = 0f
        private set

    private var targetX: Float = 0f
    private var targetY: Float = 0f
    private var initialized: Boolean = false

    val isInitialized: Boolean
        get() = initialized

    fun snapTo(px: Float, py: Float) {
        x = px
        y = py
        targetX = px
        targetY = py
        initialized = true
    }

    fun setTarget(px: Float, py: Float) {
        targetX = px
        targetY = py
        if (!initialized) snapTo(px, py)
    }

    /**
     * Advance one display frame.
     * @return true when the drawn position changed (so the overlay should be invalidated).
     */
    fun step(dtSec: Float): Boolean {
        if (!initialized) return false
        val dt = dtSec.coerceIn(0.001f, 0.05f)
        val dx = targetX - x
        val dy = targetY - y
        if (abs(dx) < 0.05f && abs(dy) < 0.05f) {
            if (x != targetX || y != targetY) {
                x = targetX
                y = targetY
                return true
            }
            return false
        }
        val alpha = 1f - exp(-responseHz * dt)
        x += dx * alpha
        y += dy * alpha
        return true
    }
}
