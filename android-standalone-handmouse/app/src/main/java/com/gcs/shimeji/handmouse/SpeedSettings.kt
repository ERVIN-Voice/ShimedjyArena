package com.gcs.shimeji.handmouse

/** Tracking speed profile: trade hand-tracking smoothness for latency. */
object SpeedProfile {
    const val SMOOTH = 0
    const val FAST = 1
    const val TURBO = 2
    const val MAXIMUM = 3

    fun label(profile: Int): String = when (profile.coerceIn(0, MAXIMUM)) {
        SMOOTH -> "Плавно"
        FAST -> "Быстро"
        TURBO -> "Турбо"
        else -> "Максимум"
    }

    fun targetFps(profile: Int): Float = when (profile.coerceIn(0, MAXIMUM)) {
        SMOOTH -> 18f
        FAST -> 30f
        TURBO -> 45f
        else -> 60f
    }

    fun captureWidth(profile: Int): Int = when (profile.coerceIn(0, MAXIMUM)) {
        SMOOTH -> 320
        FAST -> 288
        TURBO -> 256
        else -> 192
    }

    fun captureHeight(profile: Int): Int = when (profile.coerceIn(0, MAXIMUM)) {
        SMOOTH -> 240
        FAST -> 216
        TURBO -> 192
        else -> 144
    }

    /** Multiplier applied to the user's click/drag/scroll sliders. */
    fun latencyScale(profile: Int): Float = when (profile.coerceIn(0, MAXIMUM)) {
        SMOOTH -> 1f
        FAST -> 0.85f
        TURBO -> 0.65f
        else -> 0.45f
    }

    fun smoothingAlpha(profile: Int): Float = when (profile.coerceIn(0, MAXIMUM)) {
        SMOOTH -> 0.30f
        FAST -> 0.55f
        TURBO -> 0.72f
        else -> 0.9f
    }

    fun lookAheadSec(profile: Int): Float = when (profile.coerceIn(0, MAXIMUM)) {
        SMOOTH -> 0.012f
        FAST -> 0.035f
        TURBO -> 0.055f
        else -> 0.075f
    }

    fun smoothingBoost(profile: Int): Float = when (profile.coerceIn(0, MAXIMUM)) {
        SMOOTH -> 1.5f
        FAST -> 1.8f
        TURBO -> 2.6f
        else -> 3.2f
    }

    fun scrollBoost(profile: Int): Float = when (profile.coerceIn(0, MAXIMUM)) {
        SMOOTH -> 1f
        FAST -> 1.15f
        TURBO -> 1.4f
        else -> 1.6f
    }
}

/** Persisted user settings for the phone gesture mouse. */
data class HandMouseSettings(
    val sensitivity: Float = 1.35f,
    val tapConfirmSec: Float = 0.12f,
    val dragHoldSec: Float = 0.34f,
    val scrollSensitivity: Float = 22f,
    val mirrorX: Boolean = true,
    val showHud: Boolean = true,
    val useFrontCamera: Boolean = true,
    val freezeOnPrePinch: Boolean = true,
    /** Draw the 21-point hand skeletons on the floating overlay (tracking debug view). */
    val showSkeleton: Boolean = true,
    /** [SpeedProfile.SMOOTH] / .FAST / .TURBO / .MAXIMUM. */
    val speedProfile: Int = SpeedProfile.MAXIMUM,
) {
    val targetFps: Float get() = SpeedProfile.targetFps(speedProfile)
    val captureWidth: Int get() = SpeedProfile.captureWidth(speedProfile)
    val captureHeight: Int get() = SpeedProfile.captureHeight(speedProfile)

    fun toConfig(screenWidth: Float, screenHeight: Float): PhoneControlConfig {
        val scale = SpeedProfile.latencyScale(speedProfile)
        return PhoneControlConfig(
            screenWidth = screenWidth,
            screenHeight = screenHeight,
            sensitivity = sensitivity.coerceIn(1f, 2.2f),
            tapConfirmSec = (tapConfirmSec * scale).coerceIn(0.03f, 0.4f),
            dragHoldSec = (dragHoldSec * scale).coerceIn(0.12f, 0.9f),
            scrollSensitivity = (scrollSensitivity * SpeedProfile.scrollBoost(speedProfile)).coerceIn(6f, 80f),
            freezeOnPrePinch = freezeOnPrePinch,
            smoothingAlpha = SpeedProfile.smoothingAlpha(speedProfile),
            predictiveLookAheadSec = SpeedProfile.lookAheadSec(speedProfile),
            adaptiveSmoothingBoost = SpeedProfile.smoothingBoost(speedProfile),
        )
    }
}
