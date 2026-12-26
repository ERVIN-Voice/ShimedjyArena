package com.gcs.shimeji.handcam

import kotlin.math.hypot

/** Stable role of a tracked hand inside the two-hand pipeline. */
enum class HandRole {
    LEFT,
    RIGHT,
}

/**
 * Gestures that require BOTH hands in the same camera frame.
 * Every action degrades gracefully: if only one hand is visible the classic
 * single-hand [HandGesture] mapping keeps working exactly as before.
 */
enum class TwoHandAction(val russianLabel: String, val badge: String) {
    NONE("", ""),
    CARRY("🤝 Держу двумя руками", "🤝"),
    HUG("🫶 Обнимашки!", "🫶"),
    CELEBRATE("🙌 Двойное веселье!", "🙌"),
    LULLABY("😴 Колыбельная", "😴");

    /** Event actions fire once on transition; CARRY is continuous every frame. */
    val isEvent: Boolean
        get() = this == HUG || this == CELEBRATE || this == LULLABY
}

/** A single tracked hand with a stable role and its current stable gesture. */
data class TrackedHand(
    val role: HandRole,
    val gesture: HandGesture,
    val palmX: Float,
    val palmY: Float,
    val velocityX: Float = 0f,
    val velocityY: Float = 0f,
) {
    /** Higher wins when a single hand has to drive classic one-hand control. */
    internal val gesturePriority: Int
        get() = when (gesture) {
            HandGesture.PINCH -> 5
            HandGesture.OPEN_PALM -> 4
            HandGesture.POINT -> 3
            HandGesture.PEACE -> 2
            HandGesture.FIST -> 1
            HandGesture.NONE -> 0
        }
}

/**
 * Result of the two-hand pipeline for one camera frame.
 *
 * Normalized coordinates live in `[0, 1]` camera space (already mirrored for a
 * front camera), so [centerX]/[centerY] can be fed straight into
 * [EmotionalPetPhysics.mapHandToScreen].
 */
data class TwoHandFrame(
    val handsDetected: Int = 0,
    val action: TwoHandAction = TwoHandAction.NONE,
    val actionJustTriggered: Boolean = false,
    val centerX: Float = 0.5f,
    val centerY: Float = 0.5f,
    val spanX: Float = 0f,
    val spanY: Float = 0f,
    val spanNorm: Float = 0f,
    val spanRatio: Float = 1f,
    val hands: List<TrackedHand> = emptyList(),
    val timestampMs: Long = 0L,
) {
    val isTwoHanded: Boolean
        get() = handsDetected >= 2

    val leftGesture: HandGesture
        get() = hand(HandRole.LEFT)?.gesture ?: HandGesture.NONE

    val rightGesture: HandGesture
        get() = hand(HandRole.RIGHT)?.gesture ?: HandGesture.NONE

    fun hand(role: HandRole): TrackedHand? = hands.firstOrNull { it.role == role }

    /** Hand that should drive classic single-hand control (PINCH > PALM > POINT > PEACE > FIST). */
    fun dominantHand(): TrackedHand? = hands
        .filter { it.gesture != HandGesture.NONE }
        .maxByOrNull { it.gesturePriority }

    /** Compatibility bridge: reuse the existing one-hand gesture pipeline. */
    fun toSingleHandFrame(): HandGestureFrame? {
        val hand = dominantHand() ?: hands.firstOrNull() ?: return null
        return HandGestureFrame(
            detected = handsDetected > 0,
            gesture = hand.gesture,
            palmX = hand.palmX,
            palmY = hand.palmY,
            velocityX = hand.velocityX,
            velocityY = hand.velocityY,
            timestampMs = timestampMs,
        )
    }
}

/**
 * Pure-Kotlin two-hand gesture engine with per-pair temporal debounce, an
 * event cooldown and a calibrated "hand span" so the pet can be stretched by
 * spreading both hands apart.
 *
 * Pair map:
 * - 🤏 PINCH + PINCH   -> [TwoHandAction.CARRY]     (hold pet between both hands, span = squash/stretch)
 * - ✋ PALM + PALM     -> [TwoHandAction.HUG]       (love + pixel hearts, pet magnetically pulled to center)
 * - ✌️ PEACE + PEACE   -> [TwoHandAction.CELEBRATE] (big jump with hearts)
 * - ✊ FIST + FIST     -> [TwoHandAction.LULLABY]   (put to sleep)
 *
 * Asymmetric pairs (e.g. PINCH + PALM) stay [TwoHandAction.NONE] so the
 * dominant hand keeps its classic one-hand behavior.
 */
class TwoHandGestureEngine(
    private val holdFrames: Int = 2,
    private val triggerCooldownMs: Long = 1100L,
    private val baselineAlpha: Float = 0.12f,
) {
    private var candidateAction: TwoHandAction = TwoHandAction.NONE
    private var candidateCount: Int = 0
    private var stableAction: TwoHandAction = TwoHandAction.NONE
    private var lastStableAction: TwoHandAction = TwoHandAction.NONE
    private var baselineSpan: Float? = null
    private val lastTriggerMsByAction = HashMap<TwoHandAction, Long>()

    fun reset() {
        candidateAction = TwoHandAction.NONE
        candidateCount = 0
        stableAction = TwoHandAction.NONE
        lastStableAction = TwoHandAction.NONE
        baselineSpan = null
        lastTriggerMsByAction.clear()
    }

    fun process(hands: List<TrackedHand>, timestampMs: Long): TwoHandFrame {
        val left = hands.firstOrNull { it.role == HandRole.LEFT }
        val right = hands.firstOrNull { it.role == HandRole.RIGHT }
        val detectedRoles = hands.map { it.role }.distinct().size

        if (left == null || right == null) {
            candidateAction = TwoHandAction.NONE
            candidateCount = 0
            stableAction = TwoHandAction.NONE
            lastStableAction = TwoHandAction.NONE
            baselineSpan = null
            val only = left ?: right
            return TwoHandFrame(
                handsDetected = detectedRoles,
                hands = hands,
                centerX = only?.palmX ?: 0.5f,
                centerY = only?.palmY ?: 0.5f,
                timestampMs = timestampMs,
            )
        }

        val spanX = right.palmX - left.palmX
        val spanY = right.palmY - left.palmY
        val spanNorm = hypot(spanX, spanY)

        val pair = pairAction(left.gesture, right.gesture)
        if (pair == candidateAction) {
            candidateCount += 1
        } else {
            candidateAction = pair
            candidateCount = 1
        }

        val previousStable = stableAction
        stableAction = when {
            pair == TwoHandAction.NONE -> TwoHandAction.NONE
            candidateCount >= holdFrames -> pair
            else -> previousStable
        }

        val spanRatio = if (stableAction == TwoHandAction.CARRY) {
            updateSpanRatio(spanNorm)
        } else {
            baselineSpan = null
            1f
        }

        var justTriggered = false
        if (stableAction != lastStableAction) {
            // Cooldown is per action: celebrate right after a hug is never blocked
            val lastTrigger = lastTriggerMsByAction[stableAction]
            val cooldownElapsed = lastTrigger == null || (timestampMs - lastTrigger) >= triggerCooldownMs
            if (stableAction.isEvent && cooldownElapsed) {
                justTriggered = true
                lastTriggerMsByAction[stableAction] = timestampMs
            }
            lastStableAction = stableAction
        }

        return TwoHandFrame(
            handsDetected = 2,
            action = stableAction,
            actionJustTriggered = justTriggered,
            centerX = (left.palmX + right.palmX) * 0.5f,
            centerY = (left.palmY + right.palmY) * 0.5f,
            spanX = spanX,
            spanY = spanY,
            spanNorm = spanNorm,
            spanRatio = spanRatio,
            hands = hands,
            timestampMs = timestampMs,
        )
    }

    private fun updateSpanRatio(spanNorm: Float): Float {
        val base = baselineSpan
        if (base == null || base <= 0.001f) {
            baselineSpan = spanNorm.coerceAtLeast(0.02f)
            return 1f
        }
        val ratio = (spanNorm / base).coerceIn(0.55f, 1.8f)
        baselineSpan = (base + (spanNorm - base) * baselineAlpha).coerceAtLeast(0.02f)
        return ratio
    }

    companion object {
        /** Pure pair-gesture mapping, exposed for tests and documentation. */
        fun pairAction(a: HandGesture, b: HandGesture): TwoHandAction = when {
            a == HandGesture.PINCH && b == HandGesture.PINCH -> TwoHandAction.CARRY
            a == HandGesture.OPEN_PALM && b == HandGesture.OPEN_PALM -> TwoHandAction.HUG
            a == HandGesture.PEACE && b == HandGesture.PEACE -> TwoHandAction.CELEBRATE
            a == HandGesture.FIST && b == HandGesture.FIST -> TwoHandAction.LULLABY
            else -> TwoHandAction.NONE
        }
    }
}
