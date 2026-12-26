package com.gcs.shimeji.handmouse

import kotlin.math.abs
import kotlin.math.hypot

/** Visual/behavioral mode reported to the floating cursor HUD. */
enum class CursorMode(val russianLabel: String) {
    IDLE("Нет рук"),
    PAUSED("Пауза"),
    AIM("Наведение"),
    PRE_CLICK_LOCK("Фиксация цели"),
    CLICK("Клик"),
    DRAG("Перетаскивание"),
    SCROLL("Прокрутка"),
}

/** System actions the accessibility service performs. */
enum class PhoneCommandType { TAP, DRAG_START, DRAG_MOVE, DRAG_END, SCROLL, BACK, HOME, RECENTS, NOTIFICATIONS }

data class PhoneCommand(
    val type: PhoneCommandType,
    val x: Float = 0f,
    val y: Float = 0f,
    /** Positive = content scrolls down (palm moved up), negative = up. */
    val dy: Float = 0f,
)

/** User-tunable behavior of the phone gesture controller. */
data class PhoneControlConfig(
    val screenWidth: Float = 1080f,
    val screenHeight: Float = 1920f,
    // Comfortable camera zone that is stretched across the whole screen
    val activeZoneX0: Float = 0.16f,
    val activeZoneX1: Float = 0.84f,
    val activeZoneY0: Float = 0.16f,
    val activeZoneY1: Float = 0.82f,
    val sensitivity: Float = 1.35f,
    val smoothingAlpha: Float = 0.34f,
    val deadzonePx: Float = 3.5f,
    /** Lead the cursor by this many seconds of hand velocity (cuts perceived lag). */
    val predictiveLookAheadSec: Float = 0.03f,
    /** Multiply smoothing when the hand moves fast, so the pointer keeps up with sweeps. */
    val adaptiveSmoothingBoost: Float = 1.8f,
    // Anti-misclick: freeze the cursor the moment fingers start converging
    val freezeOnPrePinch: Boolean = true,
    val prePinchFreezeRatio: Float = 0.56f,
    val tapConfirmSec: Float = 0.12f,
    val dragHoldSec: Float = 0.34f,
    val dragStartPx: Float = 26f,
    val scrollDeadzoneNorm: Float = 0.022f,
    val scrollSensitivity: Float = 22f,
    val commandCooldownSec: Float = 0.9f,
)

data class PhoneControlState(
    val handsDetected: Int = 0,
    val cursorVisible: Boolean = false,
    val cursorX: Float = 0f,
    val cursorY: Float = 0f,
    val mode: CursorMode = CursorMode.IDLE,
    val label: String = "Руки не в кадре",
    val confirmProgress: Float = 0f,
    val command: PhoneCommand? = null,
    val paused: Boolean = false,
)

/**
 * Pure-Kotlin two-hand phone controller.
 *
 * Two-hand scheme (phone as the controlled device, camera as the sensor):
 * - Leading (right) hand moves the cursor — `POINT`, `OPEN_PALM` or open fist-free pose.
 * - Leading hand `FIST` = clutch: cursor freezes so the hand can be repositioned.
 * - Leading hand `PINCH` = LMB: short 0.12 s confirmation = tap, hold/move = drag.
 * - Second (left) hand `PINCH` = "second finger": taps at the frozen cursor without aiming jitter.
 * - Second hand `PEACE` = Back, `FIST` = Home, `OPEN_PALM` = vertical scroll.
 * - Both `FIST` = emergency pause (stop-cran) until the pose is released.
 * - Both `PEACE` = Recents, both `OPEN_PALM` = notification shade.
 *
 * Nothing here touches Android APIs, so the whole gesture state machine is unit-tested
 * on the JVM and reused as-is by the overlay service.
 */
class TwoHandPhoneController(
    var config: PhoneControlConfig = PhoneControlConfig(),
) {
    private var cursorX: Float = config.screenWidth * 0.5f
    private var cursorY: Float = config.screenHeight * 0.5f
    private var cursorInitialized: Boolean = false

    private var lastTimestampMs: Long = 0L

    private var pinchActive: Boolean = false
    private var pinchHeldSec: Float = 0f
    private var pinchOriginX: Float = 0f
    private var pinchOriginY: Float = 0f
    private var tapped: Boolean = false
    private var dragging: Boolean = false
    private var paused: Boolean = false

    private var lastScrollY: Float? = null
    private var scrollAccum: Float = 0f

    private var prevAimTargetX: Float? = null
    private var prevAimTargetY: Float? = null
    private var prevAimTargetMs: Long = 0L

    private val lastCommandAtMs = HashMap<PhoneCommandType, Long>()

    fun reset() {
        lastTimestampMs = 0L
        pinchActive = false
        pinchHeldSec = 0f
        tapped = false
        dragging = false
        paused = false
        lastScrollY = null
        scrollAccum = 0f
        prevAimTargetX = null
        prevAimTargetY = null
        prevAimTargetMs = 0L
        lastCommandAtMs.clear()
    }

    /** Map normalized camera coordinates into screen pixels with a comfort zone + sensitivity. */
    fun mapToScreen(normX: Float, normY: Float): Pair<Float, Float> {
        val zoneW = (config.activeZoneX1 - config.activeZoneX0).coerceAtLeast(0.05f)
        val zoneH = (config.activeZoneY1 - config.activeZoneY0).coerceAtLeast(0.05f)
        val nx = ((normX - config.activeZoneX0) / zoneW).coerceIn(0f, 1f)
        val ny = ((normY - config.activeZoneY0) / zoneH).coerceIn(0f, 1f)
        val sensitivity = config.sensitivity.coerceIn(1f, 2.2f)
        val sx = (0.5f + (nx - 0.5f) * sensitivity).coerceIn(0f, 1f)
        val sy = (0.5f + (ny - 0.5f) * sensitivity).coerceIn(0f, 1f)
        return (sx * (config.screenWidth - 1f)) to (sy * (config.screenHeight - 1f))
    }

    fun update(pair: HandPair): PhoneControlState {
        val dt = if (lastTimestampMs == 0L) {
            0.016f
        } else {
            ((pair.timestampMs - lastTimestampMs) / 1000f).coerceIn(0.005f, 0.25f)
        }
        lastTimestampMs = pair.timestampMs

        val left = pair.left
        val right = pair.right
        val pointer = right ?: left
        val secondary = if (pointer != null && pointer === right) left else right

        if (pointer == null) {
            val release = releaseInteraction()
            return PhoneControlState(
                handsDetected = 0,
                cursorVisible = cursorInitialized,
                cursorX = cursorX,
                cursorY = cursorY,
                mode = CursorMode.IDLE,
                label = "Руки не в кадре",
                command = release,
            )
        }

        val bothFists = left?.pose == HandPose.FIST && right?.pose == HandPose.FIST
        paused = bothFists
        if (paused) {
            val release = releaseInteraction()
            return PhoneControlState(
                handsDetected = pair.count,
                cursorVisible = true,
                cursorX = cursorX,
                cursorY = cursorY,
                mode = CursorMode.PAUSED,
                label = "✊✊ Стоп-кран",
                command = release,
                paused = true,
            )
        }

        // Both-hand shortcuts (edge triggered with cooldown)
        val bothPeace = left?.pose == HandPose.PEACE && right?.pose == HandPose.PEACE
        val bothPalms = left?.pose == HandPose.OPEN_PALM && right?.pose == HandPose.OPEN_PALM
        if (bothPeace) {
            val cmd = edgeCommand(PhoneCommandType.RECENTS, pair.timestampMs, cursorX, cursorY)
            if (cmd != null) return hud(pair, CursorMode.AIM, "✌️✌️ Обзор приложений", cmd)
        }
        if (bothPalms) {
            val cmd = edgeCommand(PhoneCommandType.NOTIFICATIONS, pair.timestampMs, cursorX, cursorY)
            if (cmd != null) return hud(pair, CursorMode.AIM, "✋✋ Шторка уведомлений", cmd)
        }

        // Cursor movement (frozen during clutch, pinch intent and any click)
        val clutch = pointer.pose == HandPose.FIST
        val preClickLock = config.freezeOnPrePinch && pointer.pinchRatio < config.prePinchFreezeRatio
        val pointerPinch = pointer.pose == HandPose.PINCH
        val secondaryPinch = secondary?.pose == HandPose.PINCH
        val pinching = pointerPinch || secondaryPinch

        val (rawTargetX, rawTargetY) = mapToScreen(pointer.palmX, pointer.palmY)
        // Velocity prediction: aim slightly ahead of the hand to hide camera + filter latency
        val lookAhead = config.predictiveLookAheadSec.coerceIn(0f, 0.12f)
        var targetX = rawTargetX
        var targetY = rawTargetY
        val previousTargetX = prevAimTargetX
        val previousTargetY = prevAimTargetY
        if (lookAhead > 0f && previousTargetX != null && previousTargetY != null && pair.timestampMs > prevAimTargetMs) {
            val dtSec = ((pair.timestampMs - prevAimTargetMs) / 1000f).coerceIn(0.01f, 0.2f)
            val vxPx = (rawTargetX - previousTargetX) / dtSec
            val vyPx = (rawTargetY - previousTargetY) / dtSec
            targetX = (rawTargetX + vxPx * lookAhead).coerceIn(0f, config.screenWidth - 1f)
            targetY = (rawTargetY + vyPx * lookAhead).coerceIn(0f, config.screenHeight - 1f)
        }
        prevAimTargetX = rawTargetX
        prevAimTargetY = rawTargetY
        prevAimTargetMs = pair.timestampMs

        if (!cursorInitialized) {
            cursorX = targetX
            cursorY = targetY
            cursorInitialized = true
        }
        // Cursor is frozen for aiming stability, but an active drag must follow the hand
        val frozen = clutch || ((preClickLock || pinching) && !dragging)
        if (!frozen) {
            val dx = targetX - cursorX
            val dy = targetY - cursorY
            val fastSweep = abs(dx) > config.deadzonePx * 12f || abs(dy) > config.deadzonePx * 12f
            val alpha = if (fastSweep) {
                (config.smoothingAlpha * config.adaptiveSmoothingBoost).coerceIn(0.05f, 1f)
            } else {
                config.smoothingAlpha.coerceIn(0.05f, 1f)
            }
            if (abs(dx) > config.deadzonePx) cursorX += dx * alpha
            if (abs(dy) > config.deadzonePx) cursorY += dy * alpha
            cursorX = cursorX.coerceIn(0f, config.screenWidth - 1f)
            cursorY = cursorY.coerceIn(0f, config.screenHeight - 1f)
        }

        // ---- Pinch = click / drag (leading or second hand) ----
        if (pinching) {
            if (!pinchActive) {
                pinchActive = true
                pinchHeldSec = 0f
                tapped = false
                dragging = false
                // Aim origin is the *target*, so a hand sweep can start a drag even while the cursor is frozen
                pinchOriginX = targetX
                pinchOriginY = targetY
            } else {
                pinchHeldSec += dt
            }

            val confirm = config.tapConfirmSec.coerceAtLeast(0.01f)
            val progress = (pinchHeldSec / confirm).coerceIn(0f, 1f)

            var command: PhoneCommand? = null
            var startedDragNow = false
            if (!tapped && pinchHeldSec >= confirm) {
                tapped = true
                command = PhoneCommand(PhoneCommandType.TAP, cursorX, cursorY)
            }
            if (tapped && !dragging) {
                // Only the leading hand may turn a pinch into a drag by moving;
                // a second-hand pinch is a pure "second finger" click.
                val moved = if (pointerPinch) {
                    hypot(targetX - pinchOriginX, targetY - pinchOriginY)
                } else {
                    0f
                }
                if (pinchHeldSec >= config.dragHoldSec || moved > config.dragStartPx) {
                    dragging = true
                    startedDragNow = true
                    command = PhoneCommand(PhoneCommandType.DRAG_START, cursorX, cursorY)
                }
            }
            if (dragging && !startedDragNow) {
                command = PhoneCommand(PhoneCommandType.DRAG_MOVE, cursorX, cursorY)
            }

            val mode = when {
                dragging -> CursorMode.DRAG
                tapped -> CursorMode.CLICK
                else -> CursorMode.PRE_CLICK_LOCK
            }
            val label = when {
                dragging -> "🤏→ Перетаскивание"
                tapped -> "🤏 Клик"
                else -> "🤏 Щипок…"
            }
            return PhoneControlState(
                handsDetected = pair.count,
                cursorVisible = true,
                cursorX = cursorX,
                cursorY = cursorY,
                mode = mode,
                label = label,
                confirmProgress = progress,
                command = command,
            )
        }

        // Pinch released -> finish a drag
        if (pinchActive) {
            pinchActive = false
            pinchHeldSec = 0f
            tapped = false
            val wasDragging = dragging
            dragging = false
            if (wasDragging) {
                // Drag is over: back to plain aiming, while still lifting the injected touch
                return hud(pair, CursorMode.AIM, "🤏↺ Отпустил", PhoneCommand(PhoneCommandType.DRAG_END, cursorX, cursorY))
            }
        }

        // ---- Second hand: scroll / back / home ----
        if (secondary != null) {
            when (secondary.pose) {
                HandPose.OPEN_PALM -> {
                    val previousY = lastScrollY
                    lastScrollY = secondary.palmY
                    if (previousY != null) {
                        val dy = previousY - secondary.palmY
                        if (abs(dy) >= config.scrollDeadzoneNorm) {
                            scrollAccum += dy * config.scrollSensitivity
                            if (abs(scrollAccum) >= 1f) {
                                val step = scrollAccum
                                scrollAccum = 0f
                                return hud(
                                    pair,
                                    CursorMode.SCROLL,
                                    if (step > 0f) "✋ Скролл ▼" else "✋ Скролл ▲",
                                    PhoneCommand(PhoneCommandType.SCROLL, cursorX, cursorY, dy = step),
                                )
                            }
                        }
                    }
                    return hud(pair, CursorMode.SCROLL, "✋ Скролл", null)
                }

                HandPose.PEACE -> {
                    val cmd = edgeCommand(PhoneCommandType.BACK, pair.timestampMs, cursorX, cursorY)
                    if (cmd != null) return hud(pair, CursorMode.AIM, "✌️ Назад", cmd)
                }

                HandPose.FIST -> {
                    val cmd = edgeCommand(PhoneCommandType.HOME, pair.timestampMs, cursorX, cursorY)
                    if (cmd != null) return hud(pair, CursorMode.AIM, "✊ Домой", cmd)
                }

                else -> Unit
            }
        } else {
            lastScrollY = null
            scrollAccum = 0f
        }

        val mode = when {
            clutch -> CursorMode.PAUSED
            preClickLock -> CursorMode.PRE_CLICK_LOCK
            else -> CursorMode.AIM
        }
        val label = when {
            clutch -> "✊ Сцепление"
            preClickLock -> "🤏 Фиксация"
            secondaryPinch -> "🤏 Клик второй рукой"
            else -> "☝️ Наведение"
        }
        return PhoneControlState(
            handsDetected = pair.count,
            cursorVisible = true,
            cursorX = cursorX,
            cursorY = cursorY,
            mode = mode,
            label = label,
        )
    }

    /** Release a pending touch/drag so nothing stays "held" when the hand disappears. */
    private fun releaseInteraction(): PhoneCommand? {
        pinchActive = false
        pinchHeldSec = 0f
        tapped = false
        lastScrollY = null
        scrollAccum = 0f
        if (!dragging) return null
        dragging = false
        return PhoneCommand(PhoneCommandType.DRAG_END, cursorX, cursorY)
    }

    private fun hud(pair: HandPair, mode: CursorMode, label: String, command: PhoneCommand?): PhoneControlState =
        PhoneControlState(
            handsDetected = pair.count,
            cursorVisible = true,
            cursorX = cursorX,
            cursorY = cursorY,
            mode = mode,
            label = label,
            command = command,
        )

    private fun edgeCommand(type: PhoneCommandType, nowMs: Long, x: Float, y: Float): PhoneCommand? {
        val last = lastCommandAtMs[type]
        val cooldownMs = (config.commandCooldownSec.coerceAtLeast(0.1f) * 1000f).toLong()
        if (last != null && nowMs - last < cooldownMs) return null
        lastCommandAtMs[type] = nowMs
        return PhoneCommand(type, x, y)
    }
}
