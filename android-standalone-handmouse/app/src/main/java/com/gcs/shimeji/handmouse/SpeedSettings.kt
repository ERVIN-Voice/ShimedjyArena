package com.gcs.shimeji.handmouse

/** Tracking speed profile: trade hand-tracking smoothness for latency. */
object SpeedProfile {
    const val SMOOTH = 0
    const val FAST = 1
    const val TURBO = 2

    fun label(profile: Int): String = when (profile.coerceIn(0, 2)) {
        SMOOTH -> "Плавно"
        FAST -> "Быстро"
        else -> "Турбо"
    }

    fun targetFps(profile: Int): Float = when (profile.coerceIn(0, 2)) {
        SMOOTH -> 18f
        FAST -> 30f
        else -> 45f
    }

    fun captureWidth(profile: Int): Int = when (profile.coerceIn(0, 2)) {
        SMOOTH -> 320
        FAST -> 288
        else -> 256
    }

    fun captureHeight(profile: Int): Int = when (profile.coerceIn(0, 2)) {
        SMOOTH -> 240
        FAST -> 216
        else -> 192
    }

    /** Multiplier applied to the user's click/drag/scroll sliders. */
    fun latencyScale(profile: Int): Float = when (profile.coerceIn(0, 2)) {
        SMOOTH -> 1f
        FAST -> 0.85f
        else -> 0.65f
    }

    fun smoothingAlpha(profile: Int): Float = when (profile.coerceIn(0, 2)) {
        SMOOTH -> 0.30f
        FAST -> 0.55f
        else -> 0.72f
    }

    fun lookAheadSec(profile: Int): Float = when (profile.coerceIn(0, 2)) {
        SMOOTH -> 0.012f
        FAST -> 0.035f
        else -> 0.055f
    }

    fun smoothingBoost(profile: Int): Float = when (profile.coerceIn(0, 2)) {
        SMOOTH -> 1.5f
        FAST -> 1.8f
        else -> 2.6f
    }

    fun scrollBoost(profile: Int): Float = when (profile.coerceIn(0, 2)) {
        SMOOTH -> 1f
        FAST -> 1.15f
        else -> 1.4f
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
    /** [SpeedProfile.SMOOTH] / [SpeedProfile.FAST] / [SpeedProfile.TURBO]. */
    val speedProfile: Int = SpeedProfile.TURBO,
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
