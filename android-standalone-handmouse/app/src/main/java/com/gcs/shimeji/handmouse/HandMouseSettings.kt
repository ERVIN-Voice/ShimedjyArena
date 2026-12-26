package com.gcs.shimeji.handmouse

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Live state shared between the overlay service and the Compose UI. */
object HandMouseRuntimeState {
    private val _isRunning = MutableStateFlow(false)
    val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

    private val _accessibilityConnected = MutableStateFlow(false)
    val accessibilityConnected: StateFlow<Boolean> = _accessibilityConnected.asStateFlow()

    private val _cameraStatus = MutableStateFlow("Остановлена")
    val cameraStatus: StateFlow<String> = _cameraStatus.asStateFlow()

    private val _cursorLabel = MutableStateFlow("Руки не в кадре")
    val cursorLabel: StateFlow<String> = _cursorLabel.asStateFlow()

    private val _actionsCount = MutableStateFlow(0)
    val actionsCount: StateFlow<Int> = _actionsCount.asStateFlow()

    private val _handsDetected = MutableStateFlow(0)
    val handsDetected: StateFlow<Int> = _handsDetected.asStateFlow()

    private val _leftHand = MutableStateFlow("—")
    val leftHand: StateFlow<String> = _leftHand.asStateFlow()

    private val _rightHand = MutableStateFlow("—")
    val rightHand: StateFlow<String> = _rightHand.asStateFlow()

    fun setHands(detected: Int, left: String, right: String) {
        _handsDetected.value = detected
        if (_leftHand.value != left) _leftHand.value = left
        if (_rightHand.value != right) _rightHand.value = right
    }

    fun setRunning(value: Boolean) {
        _isRunning.value = value
    }

    fun setAccessibilityConnected(value: Boolean) {
        _accessibilityConnected.value = value
    }

    fun setCameraStatus(value: String) {
        if (_cameraStatus.value != value) _cameraStatus.value = value
    }

    fun setCursorLabel(value: String) {
        if (_cursorLabel.value != value) _cursorLabel.value = value
    }

    fun bumpActions() {
        _actionsCount.value = _actionsCount.value + 1
    }

    fun resetActions() {
        _actionsCount.value = 0
    }

    fun clearHands() {
        setHands(0, "—", "—")
    }
}

class HandMousePreferences(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun load(): HandMouseSettings = HandMouseSettings(
        sensitivity = prefs.getFloat(KEY_SENSITIVITY, 1.35f).coerceIn(1f, 2.2f),
        tapConfirmSec = prefs.getFloat(KEY_TAP_CONFIRM, 0.12f).coerceIn(0f, 0.4f),
        dragHoldSec = prefs.getFloat(KEY_DRAG_HOLD, 0.34f).coerceIn(0.15f, 0.9f),
        scrollSensitivity = prefs.getFloat(KEY_SCROLL, 22f).coerceIn(6f, 60f),
        mirrorX = prefs.getBoolean(KEY_MIRROR, true),
        showHud = prefs.getBoolean(KEY_SHOW_HUD, true),
        useFrontCamera = prefs.getBoolean(KEY_FRONT_CAMERA, true),
        freezeOnPrePinch = prefs.getBoolean(KEY_FREEZE, true),
        showSkeleton = prefs.getBoolean(KEY_SHOW_SKELETON, true),
        speedProfile = prefs.getInt(KEY_SPEED_PROFILE, SpeedProfile.MAXIMUM).coerceIn(0, SpeedProfile.MAXIMUM),
    )

    fun save(settings: HandMouseSettings) {
        prefs.edit()
            .putFloat(KEY_SENSITIVITY, settings.sensitivity.coerceIn(1f, 2.2f))
            .putFloat(KEY_TAP_CONFIRM, settings.tapConfirmSec.coerceIn(0f, 0.4f))
            .putFloat(KEY_DRAG_HOLD, settings.dragHoldSec.coerceIn(0.15f, 0.9f))
            .putFloat(KEY_SCROLL, settings.scrollSensitivity.coerceIn(6f, 60f))
            .putBoolean(KEY_MIRROR, settings.mirrorX)
            .putBoolean(KEY_SHOW_HUD, settings.showHud)
            .putBoolean(KEY_FRONT_CAMERA, settings.useFrontCamera)
            .putBoolean(KEY_FREEZE, settings.freezeOnPrePinch)
            .putBoolean(KEY_SHOW_SKELETON, settings.showSkeleton)
            .putInt(KEY_SPEED_PROFILE, settings.speedProfile.coerceIn(0, SpeedProfile.MAXIMUM))
            .apply()
    }

    companion object {
        private const val PREFS_NAME = "hand_mouse_phone_prefs"
        private const val KEY_SENSITIVITY = "sensitivity"
        private const val KEY_TAP_CONFIRM = "tap_confirm"
        private const val KEY_DRAG_HOLD = "drag_hold"
        private const val KEY_SCROLL = "scroll_sensitivity"
        private const val KEY_MIRROR = "mirror_x"
        private const val KEY_SHOW_HUD = "show_hud"
        private const val KEY_FRONT_CAMERA = "front_camera"
        private const val KEY_FREEZE = "freeze_pre_pinch"
        private const val KEY_SPEED_PROFILE = "speed_profile"
        private const val KEY_SHOW_SKELETON = "show_skeleton"
    }
}
