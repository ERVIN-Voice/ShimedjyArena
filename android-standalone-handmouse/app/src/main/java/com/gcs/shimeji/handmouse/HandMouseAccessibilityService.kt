package com.gcs.shimeji.handmouse

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Path
import android.os.Build
import android.provider.Settings
import android.util.Log
import android.view.accessibility.AccessibilityEvent

/**
 * Accessibility service that turns controller commands into real system-wide touch
 * events. It is the only component that can inject taps / drags / swipes into other apps.
 */
class HandMouseAccessibilityService : AccessibilityService() {

    private var dragStroke: GestureDescription.StrokeDescription? = null
    private var dragActive: Boolean = false

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        dragStroke = null
        dragActive = false
        HandMouseRuntimeState.setAccessibilityConnected(true)
        Log.i(TAG, "Accessibility service connected")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

    override fun onInterrupt() {
        cancelDrag()
    }

    override fun onUnbind(intent: Intent?): Boolean {
        instance = null
        dragStroke = null
        dragActive = false
        HandMouseRuntimeState.setAccessibilityConnected(false)
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        instance = null
        HandMouseRuntimeState.setAccessibilityConnected(false)
        super.onDestroy()
    }

    // ---------------------------------------------------------------- gestures

    fun performTap(x: Float, y: Float) {
        val path = Path().apply { moveTo(x, y) }
        dispatchStroke(GestureDescription.StrokeDescription(path, 0L, TAP_DURATION_MS))
    }

    fun performDragStart(x: Float, y: Float) {
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, CONTINUATION_MS, true)
        dragStroke = stroke
        dragActive = true
        dispatchStroke(stroke)
    }

    fun performDragMove(x: Float, y: Float) {
        val previous = dragStroke ?: return
        val path = Path().apply { moveTo(x, y) }
        runCatching {
            val continued = previous.continueStroke(path, 0L, CONTINUATION_MS, true)
            dragStroke = continued
            dispatchStroke(continued)
        }.onFailure { Log.w(TAG, "Drag continuation failed", it) }
    }

    fun performDragEnd(x: Float, y: Float) {
        val previous = dragStroke
        dragStroke = null
        dragActive = false
        if (previous == null) return
        val path = Path().apply { moveTo(x, y) }
        runCatching {
            val last = previous.continueStroke(path, 0L, END_MS, false)
            dispatchStroke(last)
        }.onFailure { Log.w(TAG, "Drag end failed", it) }
    }

    fun performScroll(x: Float, y: Float, dy: Float) {
        val metrics = resources.displayMetrics
        val maxY = metrics.heightPixels.toFloat()
        val distance = (dy.coerceIn(-6f, 6f) * PIXELS_PER_NOTCH)
        val startY = (y + distance * 0.5f).coerceIn(distance.coerceAtLeast(0f) + 24f, maxY - 24f)
        val endY = (startY - distance).coerceIn(24f, maxY - 24f)
        val path = Path().apply {
            moveTo(x.coerceIn(24f, metrics.widthPixels - 24f), startY)
            lineTo(x.coerceIn(24f, metrics.widthPixels - 24f), endY)
        }
        dispatchStroke(GestureDescription.StrokeDescription(path, 0L, SCROLL_DURATION_MS))
    }

    fun performBack(): Boolean = performGlobalAction(GLOBAL_ACTION_BACK)

    fun performHome(): Boolean = performGlobalAction(GLOBAL_ACTION_HOME)

    fun performRecents(): Boolean = performGlobalAction(GLOBAL_ACTION_RECENTS)

    fun performNotifications(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)) return true
        }
        // Fallback: pull the shade down with a swipe from the top edge
        val metrics = resources.displayMetrics
        val path = Path().apply {
            moveTo(metrics.widthPixels * 0.5f, 4f)
            lineTo(metrics.widthPixels * 0.5f, metrics.heightPixels * 0.65f)
        }
        dispatchStroke(GestureDescription.StrokeDescription(path, 0L, 220L))
        return true
    }

    fun cancelDrag() {
        val previous = dragStroke
        dragStroke = null
        dragActive = false
        if (previous == null) return
        runCatching {
            val path = Path()
            dispatchStroke(previous.continueStroke(path, 0L, END_MS, false))
        }
    }

    private fun dispatchStroke(stroke: GestureDescription.StrokeDescription) {
        runCatching {
            val gesture = GestureDescription.Builder().addStroke(stroke).build()
            dispatchGesture(gesture, null, null)
        }.onFailure { Log.w(TAG, "Gesture dispatch failed", it) }
    }

    companion object {
        private const val TAG = "HandMouseA11y"
        private const val TAP_DURATION_MS = 60L
        private const val CONTINUATION_MS = 55L
        private const val END_MS = 16L
        private const val SCROLL_DURATION_MS = 90L
        private const val PIXELS_PER_NOTCH = 90f

        @Volatile
        var instance: HandMouseAccessibilityService? = null
            private set

        /** True when the user enabled this service in system Accessibility settings. */
        fun isEnabled(context: Context): Boolean {
            if (instance != null) return true
            val expected = ComponentName(context, HandMouseAccessibilityService::class.java)
            val enabled = Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            ) ?: return false
            return enabled.split(':').any { flat ->
                ComponentName.unflattenFromString(flat) == expected
            }
        }
    }
}
