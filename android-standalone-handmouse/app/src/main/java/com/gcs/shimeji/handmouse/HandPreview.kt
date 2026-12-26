package com.gcs.shimeji.handmouse

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.os.SystemClock
import android.util.Log
import android.util.Size
import android.view.View
import android.widget.FrameLayout
import androidx.camera.core.AspectRatio
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarker
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarkerResult
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** Live numbers shown under the in-app camera preview. */
data class HandPreviewStats(
    val status: String = "Запуск камеры…",
    val fps: Int = 0,
    val handCount: Int = 0,
    val leftLabel: String = "не в кадре",
    val rightLabel: String = "не в кадре",
    val resolution: String = "",
)

/** One detected hand drawn on the camera preview. */
data class PreviewHand(
    val points: List<Landmark2D>,
    val label: String,
    val leading: Boolean,
)

/**
 * Draws 21-point hand skeletons on top of the camera preview.
 * Landmarks arrive already mirrored, exactly as the user sees themselves.
 */
class HandSkeletonView(context: Context) : View(context) {

    private var frameWidth = 0
    private var frameHeight = 0
    private var hands: List<PreviewHand> = emptyList()

    private val density = resources.displayMetrics.density

    private val leadingBonePaint = Paint().apply {
        isAntiAlias = true
        color = Color.rgb(77, 224, 157)
        style = Paint.Style.STROKE
        strokeWidth = 4f * density
    }
    private val leadingJointPaint = Paint().apply {
        isAntiAlias = true
        color = Color.rgb(77, 224, 157)
        style = Paint.Style.FILL
    }
    private val secondBonePaint = Paint().apply {
        isAntiAlias = true
        color = Color.rgb(255, 178, 92)
        style = Paint.Style.STROKE
        strokeWidth = 3.5f * density
    }
    private val secondJointPaint = Paint().apply {
        isAntiAlias = true
        color = Color.rgb(255, 178, 92)
        style = Paint.Style.FILL
    }
    private val labelPaint = Paint().apply {
        isAntiAlias = true
        color = Color.WHITE
        textSize = 13f * density
        setShadowLayer(4f * density, 0f, 1f * density, Color.BLACK)
    }

    fun setSourceSize(width: Int, height: Int) {
        if (frameWidth != width || frameHeight != height) {
            frameWidth = width
            frameHeight = height
            invalidate()
        }
    }

    fun setHands(detected: List<PreviewHand>) {
        hands = detected
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (frameWidth <= 0 || frameHeight <= 0) return
        for (hand in hands) {
            if (hand.points.size < 21) continue
            val bonePaint = if (hand.leading) leadingBonePaint else secondBonePaint
            val jointPaint = if (hand.leading) leadingJointPaint else secondJointPaint
            val mapped = hand.points.map { point ->
                PreviewMapping.fillCenter(
                    normalizedX = point.x,
                    normalizedY = point.y,
                    frameWidth = frameWidth,
                    frameHeight = frameHeight,
                    viewWidth = width.toFloat(),
                    viewHeight = height.toFloat(),
                )
            }
            for (connection in HAND_CONNECTIONS) {
                val (ax, ay) = mapped[connection.first]
                val (bx, by) = mapped[connection.second]
                canvas.drawLine(ax, ay, bx, by, bonePaint)
            }
            for ((x, y) in mapped) {
                canvas.drawCircle(x, y, 3f * density, jointPaint)
            }
            val (wristX, wristY) = mapped[0]
            canvas.drawText(hand.label, wristX + 8f * density, wristY - 10f * density, labelPaint)
        }
    }

    private companion object {
        /** MediaPipe hand bones: wrist -> fingers (21 landmarks). */
        val HAND_CONNECTIONS: List<Pair<Int, Int>> = listOf(
            0 to 1, 1 to 2, 2 to 3, 3 to 4,
            0 to 5, 5 to 6, 6 to 7, 7 to 8,
            5 to 9, 9 to 10, 10 to 11, 11 to 12,
            9 to 13, 13 to 14, 14 to 15, 15 to 16,
            13 to 17, 17 to 18, 18 to 19, 19 to 20,
            0 to 17,
        )
    }
}

/**
 * Self-contained camera preview + MediaPipe pipeline used by the in-app
 * "как регистрируются руки" screen. It mirrors the tracking settings of the
 * main service (front camera, 21 landmarks, num_hands = 2) but never injects touches.
 */
class HandPreviewController(
    private val context: Context,
    private val lifecycleOwner: LifecycleOwner,
    private val frontCamera: Boolean = true,
) {
    val rootView: FrameLayout = FrameLayout(context).apply { setBackgroundColor(Color.BLACK) }

    private val previewView = PreviewView(context).apply {
        scaleType = PreviewView.ScaleType.FILL_CENTER
        implementationMode = PreviewView.ImplementationMode.COMPATIBLE
    }
    private val skeletonView = HandSkeletonView(context)

    var onStats: ((HandPreviewStats) -> Unit)? = null

    private val leftFilter = HandSideFilter()
    private val rightFilter = HandSideFilter()

    private var landmarker: HandLandmarker? = null
    private var cameraProvider: ProcessCameraProvider? = null
    private var executor: ExecutorService? = null

    private val running = AtomicBoolean(false)
    private var lastFrameMs = 0L
    private var windowStartMs = 0L
    private var framesInWindow = 0
    private var currentFps = 0
    private var lastStatsMs = 0L
    private var status = "Запуск камеры…"
    private var resolution = ""
    private var bindAttempts = 0

    init {
        rootView.addView(
            previewView,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            ),
        )
        rootView.addView(
            skeletonView,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            ),
        )
    }

    fun start() {
        if (!running.compareAndSet(false, true)) return
        bindAttempts = 0
        leftFilter.reset()
        rightFilter.reset()
        val created = createLandmarker() ?: run {
            running.set(false)
            pushStats(status = "AI-модель недоступна")
            return
        }
        landmarker = created
        executor = Executors.newSingleThreadExecutor()
        bindCamera()
    }

    fun stop() {
        running.set(false)
        runCatching { cameraProvider?.unbindAll() }
        cameraProvider = null
        runCatching { landmarker?.close() }
        landmarker = null
        runCatching { executor?.shutdownNow() }
        executor = null
        leftFilter.reset()
        rightFilter.reset()
        skeletonView.setHands(emptyList())
    }

    private fun createLandmarker(): HandLandmarker? = runCatching {
        val baseOptions = BaseOptions.builder()
            .setModelAssetPath(MODEL_ASSET_NAME)
            .build()
        val options = HandLandmarker.HandLandmarkerOptions.builder()
            .setBaseOptions(baseOptions)
            .setRunningMode(RunningMode.LIVE_STREAM)
            .setNumHands(2)
            .setMinHandDetectionConfidence(0.45f)
            .setMinHandPresenceConfidence(0.45f)
            .setMinTrackingConfidence(0.45f)
            .setResultListener { result, _ -> handleResult(result) }
            .setErrorListener { err -> Log.w(TAG, "MediaPipe preview error", err) }
            .build()
        HandLandmarker.createFromOptions(context, options)
    }.onFailure { err ->
        Log.e(TAG, "Failed to create preview hand landmarker", err)
        status = "AI-модель недоступна: ${err.localizedMessage ?: "нет файла"}"
    }.getOrNull()

    private fun bindCamera() {
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener(
            {
                if (!running.get()) return@addListener
                runCatching {
                    val provider = future.get()
                    cameraProvider = provider
                    val selector = when {
                        frontCamera && provider.hasCamera(CameraSelector.DEFAULT_FRONT_CAMERA) ->
                            CameraSelector.DEFAULT_FRONT_CAMERA
                        provider.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA) ->
                            CameraSelector.DEFAULT_BACK_CAMERA
                        else -> CameraSelector.DEFAULT_FRONT_CAMERA
                    }
                    val preview = Preview.Builder()
                        .setTargetAspectRatio(AspectRatio.RATIO_4_3)
                        .build()
                    preview.setSurfaceProvider(previewView.surfaceProvider)

                    @Suppress("DEPRECATION")
                    val analysis = ImageAnalysis.Builder()
                        .setTargetResolution(Size(ANALYSIS_WIDTH, ANALYSIS_HEIGHT))
                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                        .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                        .build()
                    val exec = executor ?: return@addListener
                    analysis.setAnalyzer(exec) { proxy -> analyze(proxy) }

                    provider.unbindAll()
                    provider.bindToLifecycle(lifecycleOwner, selector, preview, analysis)
                    status = if (selector == CameraSelector.DEFAULT_FRONT_CAMERA) {
                        "Фронтальная камера · зеркально"
                    } else {
                        "Основная камера"
                    }
                    pushStats()
                }.onFailure { err ->
                    Log.e(TAG, "Preview camera bind failed", err)
                    // The overlay tracking service may still hold the camera: retry shortly.
                    if (bindAttempts < 2 && running.get()) {
                        bindAttempts += 1
                        status = "Камера занята, повторная попытка…"
                        pushStats()
                        previewView.postDelayed({ if (running.get()) bindCamera() }, 900L)
                    } else {
                        status = "Камера недоступна: ${err.localizedMessage ?: "занята другим приложением"}"
                        pushStats()
                    }
                }
            },
            ContextCompat.getMainExecutor(context),
        )
    }

    private fun analyze(imageProxy: ImageProxy) {
        try {
            if (!running.get()) return
            val lm = landmarker ?: return
            val now = SystemClock.uptimeMillis()
            if (now - lastFrameMs < FRAME_INTERVAL_MS) return
            lastFrameMs = now

            val raw = imageProxy.toBitmap()
            val rotation = imageProxy.imageInfo.rotationDegrees
            val upright: Bitmap = if (rotation != 0) {
                val matrix = Matrix().apply { postRotate(rotation.toFloat()) }
                val rotated = Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, matrix, false)
                if (rotated != raw) raw.recycle()
                rotated
            } else {
                raw
            }
            val frameWidth = upright.width
            val frameHeight = upright.height
            if (resolution != "${frameWidth}×$frameHeight") {
                resolution = "${frameWidth}×$frameHeight"
                skeletonView.post { skeletonView.setSourceSize(frameWidth, frameHeight) }
            }
            lm.detectAsync(BitmapImageBuilder(upright).build(), now)
        } catch (err: Exception) {
            Log.w(TAG, "Preview frame skipped: ${err.message}")
        } finally {
            imageProxy.close()
        }
    }

    private fun handleResult(result: HandLandmarkerResult) {
        if (!running.get()) return
        val now = SystemClock.uptimeMillis()
        framesInWindow += 1
        if (now - windowStartMs >= 1000L) {
            currentFps = framesInWindow
            framesInWindow = 0
            windowStartMs = now
        }

        val hands = result.landmarks()
            .asSequence()
            .filter { it.size >= 21 }
            .map { hand -> hand.map { Landmark2D(it.x(), it.y()) } }
            .sortedBy { palmX(it) }
            .toList()

        val leftPoints: List<Landmark2D>?
        val rightPoints: List<Landmark2D>?
        if (hands.size >= 2) {
            leftPoints = hands[0]
            rightPoints = hands[1]
        } else {
            val only = hands.firstOrNull()
            val isLeftSide = only != null && palmX(only) < 0.5f
            leftPoints = if (isLeftSide) only else null
            rightPoints = if (isLeftSide) null else only
        }

        val left = leftFilter.process(leftPoints, mirrorX = frontCamera)
        val right = rightFilter.process(rightPoints, mirrorX = frontCamera)

        val previewHands = ArrayList<PreviewHand>(2)
        right?.let { previewHands.add(PreviewHand(it.landmarks, describe(it), leading = true)) }
        left?.let { previewHands.add(PreviewHand(it.landmarks, describe(it), leading = false)) }

        skeletonView.post { skeletonView.setHands(previewHands) }
        if (now - lastStatsMs >= STATS_INTERVAL_MS) {
            lastStatsMs = now
            pushStats(
                handCount = previewHands.size,
                leftLabel = left?.let { describe(it) } ?: "не в кадре",
                rightLabel = right?.let { describe(it) } ?: "не в кадре",
            )
        }
    }

    private fun describe(hand: HandSample): String =
        "${hand.pose.badge} ${"%.2f".format(hand.pinchRatio)}"

    /** Palm X in mirrored (selfie) space — used only to assign LEFT / RIGHT roles. */
    private fun palmX(points: List<Landmark2D>): Float {
        val raw = (points[0].x + points[5].x + points[9].x + points[13].x + points[17].x) / 5f
        return if (frontCamera) 1f - raw else raw
    }

    private fun pushStats(
        handCount: Int = 0,
        leftLabel: String = "не в кадре",
        rightLabel: String = "не в кадре",
        status: String = this.status,
    ) {
        val snapshot = HandPreviewStats(
            status = status,
            fps = currentFps,
            handCount = handCount,
            leftLabel = leftLabel,
            rightLabel = rightLabel,
            resolution = resolution,
        )
        skeletonView.post { onStats?.invoke(snapshot) }
    }

    private companion object {
        const val TAG = "HandPreview"
        const val MODEL_ASSET_NAME = "hand_landmarker.task"
        const val ANALYSIS_WIDTH = 320
        const val ANALYSIS_HEIGHT = 240
        const val FRAME_INTERVAL_MS = 33L
        const val STATS_INTERVAL_MS = 250L
    }
}
