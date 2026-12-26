package com.gcs.shimeji.handmouse

import kotlin.math.hypot

/** Single normalized (0..1) hand landmark in camera space. */
data class Landmark2D(val x: Float, val y: Float)

/** Stable hand pose recognized from 21 MediaPipe landmarks. */
enum class HandPose(val badge: String) {
    NONE("—"),
    OPEN_PALM("✋"),
    PINCH("🤏"),
    POINT("☝️"),
    PEACE("✌️"),
    FIST("✊"),
}

/** One-hand reading used by the phone controller. */
data class HandSample(
    val pose: HandPose = HandPose.NONE,
    val palmX: Float = 0.5f,
    val palmY: Float = 0.5f,
    val pinchRatio: Float = 1f,
    /** Mirrored normalized landmarks (21) used by the on-screen skeleton debug view. */
    val landmarks: List<Landmark2D> = emptyList(),
)

/** Both hands for a single camera frame (already mirrored for a front camera). */
data class HandPair(
    val left: HandSample? = null,
    val right: HandSample? = null,
    val timestampMs: Long = 0L,
) {
    val count: Int
        get() = (if (left != null) 1 else 0) + (if (right != null) 1 else 0)
}

/** Pure-Kotlin geometry and pose classification for 21-point MediaPipe hands. */
object HandGeometry {

    fun mirror(landmarks: List<Landmark2D>): List<Landmark2D> =
        landmarks.map { Landmark2D(1f - it.x, it.y) }

    /** Palm center = average of wrist + four knuckles (stable even in a pinch). */
    fun palmCenter(pts: List<Landmark2D>): Pair<Float, Float> {
        if (pts.size < 21) return 0.5f to 0.5f
        val x = (pts[0].x + pts[5].x + pts[9].x + pts[13].x + pts[17].x) / 5f
        val y = (pts[0].y + pts[5].y + pts[9].y + pts[13].y + pts[17].y) / 5f
        return x.coerceIn(0f, 1f) to y.coerceIn(0f, 1f)
    }

    /**
     * Classify a hand pose and report the thumb/index pinch ratio.
     * FIST is checked before PINCH because a closed fist also has a small
     * thumb-to-index distance.
     */
    fun read(pts: List<Landmark2D>): HandSample {
        if (pts.size < 21) return HandSample()
        val wrist = pts[0]
        fun dist(a: Landmark2D, b: Landmark2D): Float = hypot(a.x - b.x, a.y - b.y)

        val palmScale = dist(pts[9], wrist).coerceAtLeast(0.03f)

        val indexExt = dist(pts[8], wrist) > dist(pts[6], wrist) * 1.12f
        val middleExt = dist(pts[12], wrist) > dist(pts[10], wrist) * 1.12f
        val ringExt = dist(pts[16], wrist) > dist(pts[14], wrist) * 1.12f
        val pinkyExt = dist(pts[20], wrist) > dist(pts[18], wrist) * 1.12f

        val fourExtended = listOf(indexExt, middleExt, ringExt, pinkyExt).count { it }
        val pinchRatio = dist(pts[4], pts[8]) / palmScale
        val avgTipDist = (
            dist(pts[8], wrist) +
                dist(pts[12], wrist) +
                dist(pts[16], wrist) +
                dist(pts[20], wrist)
            ) / (4f * palmScale)

        val pose = when {
            fourExtended == 0 && avgTipDist < 1.38f -> HandPose.FIST
            pinchRatio < 0.44f -> HandPose.PINCH
            indexExt && middleExt && !ringExt && !pinkyExt -> HandPose.PEACE
            indexExt && !middleExt && !ringExt && !pinkyExt -> HandPose.POINT
            fourExtended >= 3 && avgTipDist >= 1.45f -> HandPose.OPEN_PALM
            else -> HandPose.NONE
        }

        val (cx, cy) = palmCenter(pts)
        return HandSample(pose = pose, palmX = cx, palmY = cy, pinchRatio = pinchRatio)
    }
}

/** Temporal debounce + EMA smoothing for one hand role. */
class HandSideFilter(
    private val holdFrames: Int = 2,
    private val smoothAlpha: Float = 0.45f,
    /** Poses that must react on the very first frame (no debounce) to cut click latency. */
    private val instantPoses: Set<HandPose> = setOf(HandPose.PINCH),
) {
    private var smoothX: Float? = null
    private var smoothY: Float? = null
    private var candidate: HandPose = HandPose.NONE
    private var candidateCount = 0
    private var stable: HandPose = HandPose.NONE

    fun reset() {
        smoothX = null
        smoothY = null
        candidate = HandPose.NONE
        candidateCount = 0
        stable = HandPose.NONE
    }

    fun process(landmarks: List<Landmark2D>?, mirrorX: Boolean): HandSample? {
        if (landmarks == null || landmarks.size < 21) {
            reset()
            return null
        }
        val pts = if (mirrorX) HandGeometry.mirror(landmarks) else landmarks
        val reading = HandGeometry.read(pts)

        val prevX = smoothX
        val prevY = smoothY
        val cx = if (prevX == null) reading.palmX else prevX + (reading.palmX - prevX) * smoothAlpha
        val cy = if (prevY == null) reading.palmY else prevY + (reading.palmY - prevY) * smoothAlpha
        smoothX = cx
        smoothY = cy

        if (reading.pose == candidate) {
            candidateCount += 1
        } else {
            candidate = reading.pose
            candidateCount = 1
        }
        stable = when {
            candidate in instantPoses -> candidate
            candidateCount >= holdFrames -> candidate
            else -> stable
        }

        return HandSample(
            pose = stable,
            palmX = cx,
            palmY = cy,
            pinchRatio = reading.pinchRatio,
            landmarks = pts,
        )
    }
}
