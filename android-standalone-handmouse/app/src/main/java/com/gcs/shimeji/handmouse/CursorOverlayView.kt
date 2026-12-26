package com.gcs.shimeji.handmouse

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.View

/**
 * Full-screen, non-touchable overlay that paints the pixel crosshair cursor and a HUD pill.
 * It never intercepts input: all real touches are injected by the accessibility service.
 */
class CursorOverlayView(context: Context) : View(context) {

    var cursorX: Float = 0f
    var cursorY: Float = 0f
    var cursorVisible: Boolean = false
    var confirmProgress: Float = 0f
    var label: String = ""
    var mode: CursorMode = CursorMode.IDLE
    var showHud: Boolean = true
    var showSkeleton: Boolean = false

    private var leftSkeleton: List<Landmark2D> = emptyList()
    private var rightSkeleton: List<Landmark2D> = emptyList()

    private val crossPaint = Paint().apply {
        isAntiAlias = false
        color = Color.rgb(102, 252, 241)
        style = Paint.Style.FILL
    }

    private val centerPaint = Paint().apply {
        isAntiAlias = false
        color = Color.rgb(255, 255, 255)
        style = Paint.Style.FILL
    }

    private val ringPaint = Paint().apply {
        isAntiAlias = true
        color = Color.rgb(255, 178, 92)
        style = Paint.Style.STROKE
        strokeWidth = 4f
    }

    private val dragPaint = Paint().apply {
        isAntiAlias = false
        color = Color.rgb(255, 107, 168)
        style = Paint.Style.FILL
    }

    private val hudBgPaint = Paint().apply {
        isAntiAlias = true
        color = Color.argb(215, 8, 16, 28)
        style = Paint.Style.FILL
    }

    private val hudBorderPaint = Paint().apply {
        isAntiAlias = true
        color = Color.rgb(38, 53, 77)
        style = Paint.Style.STROKE
        strokeWidth = 2f
    }

    private val hudTextPaint = Paint().apply {
        isAntiAlias = true
        color = Color.rgb(238, 243, 255)
        textSize = 34f
        textAlign = Paint.Align.CENTER
    }

    private val leadingBonePaint = Paint().apply {
        isAntiAlias = true
        color = Color.argb(210, 77, 224, 157)
        style = Paint.Style.STROKE
        strokeWidth = 5f
    }

    private val leadingJointPaint = Paint().apply {
        isAntiAlias = false
        color = Color.rgb(77, 224, 157)
        style = Paint.Style.FILL
    }

    private val secondBonePaint = Paint().apply {
        isAntiAlias = true
        color = Color.argb(200, 255, 178, 92)
        style = Paint.Style.STROKE
        strokeWidth = 4f
    }

    private val secondJointPaint = Paint().apply {
        isAntiAlias = false
        color = Color.rgb(255, 178, 92)
        style = Paint.Style.FILL
    }

    private val ringRect = RectF()

    /** Called from the display-rate animator: mutates only the position and repaints. */
    fun moveCursor(px: Float, py: Float) {
        cursorX = px
        cursorY = py
        invalidate()
    }

    /** Feed the mirrored 21-point landmarks of both hands for the tracking debug view. */
    fun setHandSkeletons(left: List<Landmark2D>, right: List<Landmark2D>, enabled: Boolean) {
        leftSkeleton = left
        rightSkeleton = right
        showSkeleton = enabled
        invalidate()
    }

    fun update(state: PhoneControlState, hudEnabled: Boolean) {
        cursorX = state.cursorX
        cursorY = state.cursorY
        cursorVisible = state.cursorVisible
        confirmProgress = state.confirmProgress
        label = state.label
        mode = state.mode
        showHud = hudEnabled
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val density = resources.displayMetrics.density
        val unit = (3f * density).coerceAtLeast(2f)

        if (cursorVisible) {
            val x = cursorX.coerceIn(unit * 3f, width - unit * 3f)
            val y = cursorY.coerceIn(unit * 3f, height - unit * 3f)
            val accent = when (mode) {
                CursorMode.DRAG -> dragPaint
                CursorMode.CLICK, CursorMode.PRE_CLICK_LOCK -> ringPaint
                CursorMode.PAUSED -> dragPaint
                else -> crossPaint
            }
            // Pixel crosshair (no anti-aliasing anywhere = crisp retro look)
            canvas.drawRect(x - 5f * unit, y - unit * 0.6f, x - unit * 1.6f, y + unit * 0.6f, accent)
            canvas.drawRect(x + unit * 1.6f, y - unit * 0.6f, x + 5f * unit, y + unit * 0.6f, accent)
            canvas.drawRect(x - unit * 0.6f, y - 5f * unit, x + unit * 0.6f, y - unit * 1.6f, accent)
            canvas.drawRect(x - unit * 0.6f, y + unit * 1.6f, x + unit * 0.6f, y + 5f * unit, accent)
            canvas.drawRect(x - unit, y - unit, x + unit, y + unit, centerPaint)

            if (confirmProgress > 0f) {
                val radius = 9f * unit
                ringRect.set(x - radius, y - radius, x + radius, y + radius)
                canvas.drawArc(ringRect, -90f, 360f * confirmProgress.coerceIn(0f, 1f), false, ringPaint)
            }
        }

        if (showSkeleton) {
            drawSkeleton(canvas, leftSkeleton, secondBonePaint, secondJointPaint, unit)
            drawSkeleton(canvas, rightSkeleton, leadingBonePaint, leadingJointPaint, unit)
        }

        if (showHud && label.isNotEmpty()) {
            val text = label
            val textWidth = hudTextPaint.measureText(text)
            val padH = 16f * density
            val height = 52f * density
            val left = (width - textWidth) / 2f - padH
            val right = (width + textWidth) / 2f + padH
            val bottom = height - 14f * density
            val top = bottom - height
            canvas.drawRoundRect(RectF(left, top, right, bottom), 14f * density, 14f * density, hudBgPaint)
            canvas.drawRoundRect(RectF(left, top, right, bottom), 14f * density, 14f * density, hudBorderPaint)
            val baseline = bottom - height * 0.30f
            canvas.drawText(text, width / 2f, baseline, hudTextPaint)
        }
    }

    private fun drawSkeleton(
        canvas: Canvas,
        pts: List<Landmark2D>,
        bonePaint: Paint,
        jointPaint: Paint,
        unit: Float,
    ) {
        if (pts.size < 21 || width == 0 || height == 0) return
        val w = width.toFloat()
        val h = height.toFloat()
        for (connection in HAND_CONNECTIONS) {
            canvas.drawLine(
                pts[connection.first].x * w,
                pts[connection.first].y * h,
                pts[connection.second].x * w,
                pts[connection.second].y * h,
                bonePaint,
            )
        }
        for (i in 0 until 21) {
            val x = pts[i].x * w
            val y = pts[i].y * h
            canvas.drawRect(x - 2.4f * unit, y - 2.4f * unit, x + 2.4f * unit, y + 2.4f * unit, jointPaint)
        }
    }

    companion object {
        /** MediaPipe hand bones: wrist -> fingers (21 landmarks). */
        private val HAND_CONNECTIONS: List<Pair<Int, Int>> = listOf(
            0 to 1, 1 to 2, 2 to 3, 3 to 4,
            0 to 5, 5 to 6, 6 to 7, 7 to 8,
            5 to 9, 9 to 10, 10 to 11, 11 to 12,
            9 to 13, 13 to 14, 14 to 15, 15 to 16,
            13 to 17, 17 to 18, 18 to 19, 19 to 20,
            0 to 17,
        )
    }
}
