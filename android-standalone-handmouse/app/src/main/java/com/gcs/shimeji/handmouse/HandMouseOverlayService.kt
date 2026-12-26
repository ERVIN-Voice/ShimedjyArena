package com.gcs.shimeji.handmouse

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Choreographer
import android.view.Gravity
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService

/**
 * Foreground service that owns the camera, the two-hand controller and the floating cursor.
 * Every recognized action is forwarded to [HandMouseAccessibilityService], which injects the
 * real touch / navigation events into whichever app is in the foreground.
 */
class HandMouseOverlayService : LifecycleService() {

    private lateinit var prefs: HandMousePreferences
    private var settings: HandMouseSettings = HandMouseSettings()
    private lateinit var windowManager: WindowManager
    private val mainHandler = Handler(Looper.getMainLooper())

    private var overlayView: CursorOverlayView? = null
    private var overlayParams: WindowManager.LayoutParams? = null
    private var tracker: HandTracker? = null
    private var controller = TwoHandPhoneController()
    private var viewAttached: Boolean = false
    private var warnedAboutAccessibility: Boolean = false

    private val cursorAnimator = CursorAnimator()
    private var choreographer: Choreographer? = null
    private var cursorFrameCallback: Choreographer.FrameCallback? = null
    private var lastFrameNanos: Long = 0L

    override fun onCreate() {
        super.onCreate()
        prefs = HandMousePreferences(this)
        settings = prefs.load()
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        applySettings()
        createNotificationChannel()
        startForeground(NOTIFICATION_ID, buildNotification())
        attachOverlay()
        startCursorLoop()
        startTracking()
        HandMouseRuntimeState.setRunning(true)
        HandMouseRuntimeState.setAccessibilityConnected(HandMouseAccessibilityService.isEnabled(this))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        when (intent?.action) {
            ACTION_STOP -> {
                stopSelf()
                return START_NOT_STICKY
            }

            ACTION_RELOAD_SETTINGS -> {
                settings = prefs.load()
                applySettings()
                overlayView?.showHud = settings.showHud
                overlayView?.showSkeleton = settings.showSkeleton
                startTracking()
            }
        }
        return START_STICKY
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        applySettings()
    }

    override fun onDestroy() {
        HandMouseRuntimeState.setRunning(false)
        HandMouseRuntimeState.setCursorLabel("Остановлено")
        HandMouseRuntimeState.clearHands()
        HandMouseRuntimeState.setCameraStatus("Остановлена")
        stopCursorLoop()
        runCatching { tracker?.stop() }
        tracker = null
        HandMouseAccessibilityService.instance?.cancelDrag()
        if (viewAttached) {
            runCatching { windowManager.removeView(overlayView) }
            viewAttached = false
        }
        overlayView = null
        super.onDestroy()
    }

    // ------------------------------------------------------------------ internals

    private fun applySettings() {
        val metrics = resources.displayMetrics
        controller.config = settings.toConfig(
            screenWidth = metrics.widthPixels.toFloat(),
            screenHeight = metrics.heightPixels.toFloat(),
        )
    }

    private fun startTracking() {
        if (!hasCameraPermission()) {
            HandMouseRuntimeState.setCameraStatus("Нет разрешения на камеру")
            HandMouseRuntimeState.setCursorLabel("Дайте доступ к камере")
            HandMouseRuntimeState.clearHands()
            return
        }
        val tracker = tracker ?: HandTracker(
            context = this,
            lifecycleOwner = this,
            onHands = { pair -> mainHandler.post { handleHands(pair) } },
            onStatus = { status -> HandMouseRuntimeState.setCameraStatus(status) },
        ).also { this.tracker = it }

        tracker.start(
            frontCamera = settings.useFrontCamera,
            mirrorLandmarks = settings.mirrorX && settings.useFrontCamera,
            targetFps = settings.targetFps,
            width = settings.captureWidth,
            height = settings.captureHeight,
        )
    }

    private fun handleHands(pair: HandPair) {
        val state = controller.update(pair)
        // Hand the tracked position to the display-rate animator, then draw its current frame
        cursorAnimator.setTarget(state.cursorX, state.cursorY)
        val shown = state.copy(cursorX = cursorAnimator.x, cursorY = cursorAnimator.y)
        overlayView?.update(shown, settings.showHud)
        overlayView?.setHandSkeletons(
            left = pair.left?.landmarks ?: emptyList(),
            right = pair.right?.landmarks ?: emptyList(),
            enabled = settings.showSkeleton,
        )
        HandMouseRuntimeState.setCursorLabel(state.label)
        HandMouseRuntimeState.setHands(
            detected = pair.count,
            left = describeHand(pair.left),
            right = describeHand(pair.right),
        )
        execute(state.command)
    }

    private fun describeHand(hand: HandSample?): String {
        if (hand == null) return "не в кадре"
        return "${hand.pose.badge} ${"%.2f".format(hand.pinchRatio)}"
    }

    /** Repaint the cursor at display rate (60-120 Hz) between camera frames. */
    private fun startCursorLoop() {
        if (cursorFrameCallback != null) return
        val choreographer = Choreographer.getInstance()
        this.choreographer = choreographer
        lastFrameNanos = 0L
        val callback = object : Choreographer.FrameCallback {
            override fun doFrame(frameTimeNanos: Long) {
                val dt = if (lastFrameNanos == 0L) {
                    0.016f
                } else {
                    ((frameTimeNanos - lastFrameNanos) / 1_000_000_000f).coerceIn(0.001f, 0.05f)
                }
                lastFrameNanos = frameTimeNanos
                if (cursorAnimator.step(dt)) {
                    overlayView?.moveCursor(cursorAnimator.x, cursorAnimator.y)
                }
                choreographer.postFrameCallback(this)
            }
        }
        cursorFrameCallback = callback
        choreographer.postFrameCallback(callback)
    }

    private fun stopCursorLoop() {
        val callback = cursorFrameCallback ?: return
        choreographer?.removeFrameCallback(callback)
        cursorFrameCallback = null
        choreographer = null
    }

    private fun execute(command: PhoneCommand?) {
        if (command == null) return
        val service = HandMouseAccessibilityService.instance
        if (service == null) {
            if (!warnedAboutAccessibility) {
                warnedAboutAccessibility = true
                HandMouseRuntimeState.setCameraStatus("Включите службу доступности HandMouse Phone")
            }
            return
        }
        when (command.type) {
            PhoneCommandType.TAP -> {
                service.performTap(command.x, command.y)
                HandMouseRuntimeState.bumpActions()
            }

            PhoneCommandType.DRAG_START -> service.performDragStart(command.x, command.y)
            PhoneCommandType.DRAG_MOVE -> service.performDragMove(command.x, command.y)
            PhoneCommandType.DRAG_END -> service.performDragEnd(command.x, command.y)
            PhoneCommandType.SCROLL -> {
                service.performScroll(command.x, command.y, command.dy)
                HandMouseRuntimeState.bumpActions()
            }

            PhoneCommandType.BACK -> {
                service.performBack()
                HandMouseRuntimeState.bumpActions()
            }

            PhoneCommandType.HOME -> {
                service.performHome()
                HandMouseRuntimeState.bumpActions()
            }

            PhoneCommandType.RECENTS -> {
                service.performRecents()
                HandMouseRuntimeState.bumpActions()
            }

            PhoneCommandType.NOTIFICATIONS -> {
                service.performNotifications()
                HandMouseRuntimeState.bumpActions()
            }
        }
    }

    private fun attachOverlay() {
        if (!canDrawOverlays()) {
            HandMouseRuntimeState.setCameraStatus("Разрешите «Поверх других приложений»")
            return
        }
        val view = CursorOverlayView(this).apply { showHud = settings.showHud }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
        }
        runCatching {
            windowManager.addView(view, params)
            overlayView = view
            overlayParams = params
            viewAttached = true
        }.onFailure { err ->
            Log.e(TAG, "Overlay attach failed", err)
            HandMouseRuntimeState.setCameraStatus("Не удалось показать курсор поверх окон")
        }
    }

    private fun canDrawOverlays(): Boolean = android.provider.Settings.canDrawOverlays(this)

    private fun hasCameraPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    private fun createNotificationChannel() {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(
            CHANNEL_ID,
            "HandMouse Phone",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "Управление телефоном двумя руками через камеру"
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification(): android.app.Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            1,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stopIntent = PendingIntent.getService(
            this,
            2,
            Intent(this, HandMouseOverlayService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("HandMouse Phone активен")
            .setContentText("Две руки: курсор, тапы, драг, скролл и навигация")
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setOngoing(true)
            .setContentIntent(openIntent)
            .addAction(0, "Остановить", stopIntent)
            .build()
    }

    companion object {
        private const val TAG = "HandMouseOverlay"
        private const val CHANNEL_ID = "handmouse_phone"
        private const val NOTIFICATION_ID = 4207
        const val ACTION_STOP = "com.gcs.shimeji.handmouse.action.STOP"
        const val ACTION_RELOAD_SETTINGS = "com.gcs.shimeji.handmouse.action.RELOAD_SETTINGS"

        fun start(context: Context) {
            val intent = Intent(context, HandMouseOverlayService::class.java)
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, HandMouseOverlayService::class.java))
        }

        fun reloadSettings(context: Context) {
            val intent = Intent(context, HandMouseOverlayService::class.java).setAction(ACTION_RELOAD_SETTINGS)
            ContextCompat.startForegroundService(context, intent)
        }
    }
}
