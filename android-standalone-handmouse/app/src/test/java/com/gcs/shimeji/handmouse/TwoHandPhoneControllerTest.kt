package com.gcs.shimeji.handmouse

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TwoHandPhoneControllerTest {

    private fun config(
        tapConfirmSec: Float = 0.12f,
        dragHoldSec: Float = 0.34f,
        dragStartPx: Float = 26f,
        commandCooldownSec: Float = 0.9f,
        scrollSensitivity: Float = 22f,
    ): PhoneControlConfig = PhoneControlConfig(
        screenWidth = 1000f,
        screenHeight = 2000f,
        activeZoneX0 = 0.2f,
        activeZoneX1 = 0.8f,
        activeZoneY0 = 0.2f,
        activeZoneY1 = 0.8f,
        sensitivity = 1f,
        smoothingAlpha = 1f,
        deadzonePx = 0f,
        tapConfirmSec = tapConfirmSec,
        dragHoldSec = dragHoldSec,
        dragStartPx = dragStartPx,
        commandCooldownSec = commandCooldownSec,
        scrollSensitivity = scrollSensitivity,
    )

    private fun hand(
        pose: HandPose,
        x: Float = 0.5f,
        y: Float = 0.5f,
        pinchRatio: Float = if (pose == HandPose.PINCH) 0.3f else 1f,
    ) = HandSample(pose = pose, palmX = x, palmY = y, pinchRatio = pinchRatio)

    private fun pair(
        t: Long,
        left: HandSample? = null,
        right: HandSample? = null,
    ) = HandPair(left = left, right = right, timestampMs = t)

    @Test
    fun leadingHandMovesCursorAcrossFullScreen() {
        val c = TwoHandPhoneController(config())
        val start = c.update(pair(0, right = hand(HandPose.POINT, x = 0.5f)))
        assertTrue(start.cursorVisible)
        assertEquals(499.5f, start.cursorX, 1f)
        assertEquals(999f, start.cursorY, 2f)

        val right = c.update(pair(100, right = hand(HandPose.POINT, x = 0.8f)))
        assertEquals(999f, right.cursorX, 1f)

        val left = c.update(pair(200, right = hand(HandPose.POINT, x = 0.2f)))
        assertEquals(0f, left.cursorX, 1f)
    }

    @Test
    fun pinchTapsExactlyOnceAfterConfirmation() {
        val c = TwoHandPhoneController(config(dragHoldSec = 10f, dragStartPx = 10_000f))
        c.update(pair(0, right = hand(HandPose.POINT, x = 0.5f)))

        val frame1 = c.update(pair(100, right = hand(HandPose.PINCH, x = 0.5f)))
        assertNull(frame1.command)
        assertEquals(CursorMode.PRE_CLICK_LOCK, frame1.mode)

        val frame2 = c.update(pair(200, right = hand(HandPose.PINCH, x = 0.5f)))
        assertNull("0.1 s < 0.12 s confirmation", frame2.command)

        val frame3 = c.update(pair(300, right = hand(HandPose.PINCH, x = 0.5f)))
        assertNotNull(frame3.command)
        assertEquals(PhoneCommandType.TAP, frame3.command?.type)

        val frame4 = c.update(pair(400, right = hand(HandPose.PINCH, x = 0.5f)))
        assertNull("tap must not repeat while the pinch is held", frame4.command)
    }

    @Test
    fun pinchHoldStartsDragAndReleaseEndsIt() {
        val c = TwoHandPhoneController(config(tapConfirmSec = 0.05f, dragHoldSec = 0.3f))
        c.update(pair(0, right = hand(HandPose.POINT, x = 0.5f)))

        c.update(pair(100, right = hand(HandPose.PINCH, x = 0.5f)))
        val tap = c.update(pair(200, right = hand(HandPose.PINCH, x = 0.5f)))
        assertEquals(PhoneCommandType.TAP, tap.command?.type)

        val dragStart = c.update(pair(400, right = hand(HandPose.PINCH, x = 0.5f)))
        assertEquals(PhoneCommandType.DRAG_START, dragStart.command?.type)
        assertEquals(CursorMode.DRAG, dragStart.mode)

        val dragMove = c.update(pair(500, right = hand(HandPose.PINCH, x = 0.6f)))
        assertEquals(PhoneCommandType.DRAG_MOVE, dragMove.command?.type)
        assertTrue("cursor follows the hand while dragging", dragMove.cursorX > 500f)

        val release = c.update(pair(600, right = hand(HandPose.POINT, x = 0.6f)))
        assertEquals(PhoneCommandType.DRAG_END, release.command?.type)
        assertFalse(release.mode == CursorMode.DRAG)
    }

    @Test
    fun secondHandPinchClicksWithoutMovingTheCursor() {
        val c = TwoHandPhoneController(config())
        val aim = c.update(pair(0, right = hand(HandPose.POINT, x = 0.4f)))
        val aimedX = aim.cursorX

        c.update(pair(100, left = hand(HandPose.PINCH, x = 0.8f), right = hand(HandPose.POINT, x = 0.8f)))
        val click = c.update(pair(300, left = hand(HandPose.PINCH, x = 0.8f), right = hand(HandPose.POINT, x = 0.8f)))

        assertEquals(PhoneCommandType.TAP, click.command?.type)
        assertEquals(aimedX, click.cursorX, 0.5f)
        assertEquals(aimedX, click.command?.x ?: -1f, 0.5f)
    }

    @Test
    fun secondHandPeaceGoesBackWithCooldown() {
        val c = TwoHandPhoneController(config(commandCooldownSec = 0.9f))
        c.update(pair(0, right = hand(HandPose.POINT)))

        val back = c.update(pair(100, left = hand(HandPose.PEACE), right = hand(HandPose.POINT)))
        assertEquals(PhoneCommandType.BACK, back.command?.type)

        val blocked = c.update(pair(200, left = hand(HandPose.PEACE), right = hand(HandPose.POINT)))
        assertNull("cooldown must block the repeated Back", blocked.command)

        val again = c.update(pair(1200, left = hand(HandPose.PEACE), right = hand(HandPose.POINT)))
        assertEquals(PhoneCommandType.BACK, again.command?.type)
    }

    @Test
    fun secondHandPalmScrollsVertically() {
        val c = TwoHandPhoneController(config())
        c.update(pair(0, left = hand(HandPose.OPEN_PALM, y = 0.5f), right = hand(HandPose.POINT)))

        val scroll = c.update(pair(100, left = hand(HandPose.OPEN_PALM, y = 0.4f), right = hand(HandPose.POINT)))
        assertEquals(PhoneCommandType.SCROLL, scroll.command?.type)
        assertTrue("palm up = positive scroll", (scroll.command?.dy ?: 0f) > 0f)
        assertEquals(CursorMode.SCROLL, scroll.mode)
    }

    @Test
    fun bothFistsPauseEverythingUntilReleased() {
        val c = TwoHandPhoneController(config())
        c.update(pair(0, right = hand(HandPose.POINT)))

        val paused = c.update(
            pair(100, left = hand(HandPose.FIST, x = 0.3f), right = hand(HandPose.FIST, x = 0.7f)),
        )
        assertEquals(CursorMode.PAUSED, paused.mode)
        assertTrue(paused.paused)
        assertNull("stop-cran must not click or navigate", paused.command)

        val stillPaused = c.update(
            pair(200, left = hand(HandPose.FIST, x = 0.3f), right = hand(HandPose.FIST, x = 0.7f)),
        )
        assertTrue(stillPaused.paused)

        val resumed = c.update(
            pair(300, left = hand(HandPose.POINT, x = 0.3f), right = hand(HandPose.POINT, x = 0.7f)),
        )
        assertFalse(resumed.paused)
        assertEquals(CursorMode.AIM, resumed.mode)
    }

    @Test
    fun losingHandsHidesCursorAndEndsActiveDrag() {
        val c = TwoHandPhoneController(config(tapConfirmSec = 0.05f, dragHoldSec = 0.1f))
        c.update(pair(0, right = hand(HandPose.POINT)))
        c.update(pair(100, right = hand(HandPose.PINCH)))
        c.update(pair(300, right = hand(HandPose.PINCH)))

        val lost = c.update(pair(400))
        assertEquals(CursorMode.IDLE, lost.mode)
        assertEquals(PhoneCommandType.DRAG_END, lost.command?.type)

        val stillLost = c.update(pair(500))
        assertTrue(stillLost.handsDetected == 0)
        assertNull("nothing to release twice", stillLost.command)
    }

    @Test
    fun leadingFistIsAClutchThatFreezesTheCursor() {
        val c = TwoHandPhoneController(config())
        val first = c.update(pair(0, right = hand(HandPose.FIST, x = 0.8f)))
        val frozenAt = first.cursorX
        assertEquals(CursorMode.PAUSED, first.mode)

        val moved = c.update(pair(100, right = hand(HandPose.FIST, x = 0.2f)))
        assertEquals(frozenAt, moved.cursorX, 0.5f)

        val aimed = c.update(pair(200, right = hand(HandPose.POINT, x = 0.2f)))
        assertEquals(0f, aimed.cursorX, 1f)
        assertEquals(CursorMode.AIM, aimed.mode)
    }

    @Test
    fun bothPalmsOpenNotificationShadeOnce() {
        val c = TwoHandPhoneController(config())
        val first = c.update(
            pair(0, left = hand(HandPose.OPEN_PALM, x = 0.3f), right = hand(HandPose.OPEN_PALM, x = 0.7f)),
        )
        assertEquals(PhoneCommandType.NOTIFICATIONS, first.command?.type)

        val blocked = c.update(
            pair(100, left = hand(HandPose.OPEN_PALM, x = 0.3f), right = hand(HandPose.OPEN_PALM, x = 0.7f)),
        )
        assertNull(blocked.command)
    }

    @Test
    fun cursorAnimatorConvergesSmoothlyAndFrameRateIndependently() {
        val animator = CursorAnimator(responseHz = 26f)
        animator.snapTo(0f, 0f)
        animator.setTarget(1000f, 500f)

        var frames = 0
        while (animator.step(1f / 60f)) {
            frames += 1
            if (frames > 2000) break
        }
        assertEquals(1000f, animator.x, 1f)
        assertEquals(500f, animator.y, 1f)
        assertTrue("should converge in a handful of frames, was $frames", frames < 200)

        val at60 = CursorAnimator(responseHz = 26f).apply {
            snapTo(0f, 0f)
            setTarget(1000f, 0f)
            repeat(6) { step(1f / 60f) }
        }
        val at30 = CursorAnimator(responseHz = 26f).apply {
            snapTo(0f, 0f)
            setTarget(1000f, 0f)
            repeat(3) { step(1f / 30f) }
        }
        assertEquals(at60.x, at30.x, 15f)
    }

    @Test
    fun speedProfilesGetMonotonicallyFaster() {
        val smooth = HandMouseSettings(speedProfile = SpeedProfile.SMOOTH).toConfig(1000f, 2000f)
        val turbo = HandMouseSettings(speedProfile = SpeedProfile.TURBO).toConfig(1000f, 2000f)
        val maximum = HandMouseSettings(speedProfile = SpeedProfile.MAXIMUM).toConfig(1000f, 2000f)

        assertTrue(turbo.tapConfirmSec < smooth.tapConfirmSec)
        assertTrue(maximum.tapConfirmSec < turbo.tapConfirmSec)
        assertTrue(maximum.dragHoldSec < turbo.dragHoldSec)
        assertTrue(maximum.predictiveLookAheadSec > turbo.predictiveLookAheadSec)
        assertTrue(maximum.scrollSensitivity > turbo.scrollSensitivity)

        assertTrue(SpeedProfile.targetFps(SpeedProfile.SMOOTH) < SpeedProfile.targetFps(SpeedProfile.TURBO))
        assertTrue(SpeedProfile.targetFps(SpeedProfile.MAXIMUM) >= 60f)
        assertTrue(SpeedProfile.captureWidth(SpeedProfile.MAXIMUM) < SpeedProfile.captureWidth(SpeedProfile.TURBO))
        assertTrue(SpeedProfile.captureHeight(SpeedProfile.MAXIMUM) < SpeedProfile.captureHeight(SpeedProfile.SMOOTH))

        // Default profile is the fastest one
        assertEquals(SpeedProfile.MAXIMUM, HandMouseSettings().speedProfile)
    }

    @Test
    fun handFilterExposes21LandmarksForSkeletonView() {
        val filter = HandSideFilter(holdFrames = 1)
        val landmarks = (0 until 21).map { i -> Landmark2D(0.30f + i * 0.01f, 0.5f) }

        val sample = filter.process(landmarks, mirrorX = true)
        assertNotNull(sample)
        assertEquals(21, sample?.landmarks?.size)
        // Landmarks are mirrored for a selfie camera -> 0.30 becomes 0.70
        assertTrue((sample?.landmarks?.first()?.x ?: 0f) > 0.6f)
        assertTrue(sample?.landmarks?.all { it.x in 0f..1f } == true)
    }

    @Test
    fun previewMappingPlacesLandmarksInsideCroppedPreview() {
        // 240x320 portrait frame into a 1080x2400 view -> scale 7.5x, horizontal crop of 360px per side
        val center = PreviewMapping.fillCenter(0.5f, 0.5f, 240, 320, 1080f, 2400f)
        assertEquals(540f, center.first, 0.01f)
        assertEquals(1200f, center.second, 0.01f)

        val leftEdge = PreviewMapping.fillCenter(0f, 0.5f, 240, 320, 1080f, 2400f)
        assertEquals(-360f, leftEdge.first, 0.01f)

        val topEdge = PreviewMapping.fillCenter(0.5f, 0f, 240, 320, 1080f, 2400f)
        assertEquals(0f, topEdge.second, 0.01f)

        // Degenerate sizes must never produce NaN / crash (0,0 -> 0,0)
        assertEquals(0f to 0f, PreviewMapping.fillCenter(0.5f, 0.5f, 0, 0, 100f, 100f))
        assertEquals(0f to 0f, PreviewMapping.fillCenter(0.5f, 0.5f, 240, 320, 0f, 0f))
    }
}
