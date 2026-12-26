package com.gcs.shimeji.handmouse

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.os.SystemClock
import android.util.Log
import android.util.Size
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.lifecycle.ProcessCameraProvider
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
import java.util.concurrent.atomic.AtomicLong

/**
 * Offline two-hand tracker: CameraX ImageAnalysis + MediaPipe HandLandmarker with
 * `num_hands = 2`. Each hand keeps its own debounce/EMA filter, so a pinch of one
 * hand never leaks into the other hand's state.
 */
class HandTracker(
    private val context: Context,
    private val lifecycleOwner: LifecycleOwner,
    private val onHands: (HandPair) -> Unit,
    private val onStatus: (String) -> Unit,
) {
    private val leftFilter = HandSideFilter()
    private val rightFilter = HandSideFilter()

    private var cameraProvider: ProcessCameraProvider? = null
    private var handLandmarker: HandLandmarker? = null
    private var analysisExecutor: ExecutorService? = null

    private val isRunning = AtomicBoolean(false)
    private val lastFrameMs = AtomicLong(0L)

    @Volatile
    private var useFrontCamera: Boolean = true

    @Volatile
    private var mirrorX: Boolean = true

    @Volatile
    private var frameIntervalMs: Long = 33L

    @Volatile
    private var captureWidth: Int = 288

    @Volatile
    private var captureHeight: Int = 216

    fun start(
        frontCamera: Boolean,
        mirrorLandmarks: Boolean,
        targetFps: Float = 45f,
        width: Int = 288,
        height: Int = 216,
    ) {
        val interval = (1000f / targetFps.coerceIn(12f, 60f)).toLong().coerceIn(15L, 90L)
        val safeWidth = width.coerceIn(160, 480)
        val safeHeight = height.coerceIn(120, 360)
        if (isRunning.get() && useFrontCamera == frontCamera && mirrorX == mirrorLandmarks &&
            frameIntervalMs == interval && captureWidth == safeWidth && captureHeight == safeHeight
        ) {
            return
        }
        stop()
        useFrontCamera = frontCamera
        mirrorX = mirrorLandmarks
        frameIntervalMs = interval
        captureWidth = safeWidth
        captureHeight = safeHeight
        leftFilter.reset()
        rightFilter.reset()

        val landmarker = createLandmarker() ?: return
        handLandmarker = landmarker
        analysisExecutor = Executors.newSingleThreadExecutor()
        isRunning.set(true)
        onStatus("Запуск камеры...")

        val providerFuture = ProcessCameraProvider.getInstance(context)
        providerFuture.addListener(
            {
                if (!isRunning.get()) return@addListener
                runCatching {
                    val provider = providerFuture.get()
                    cameraProvider = provider
                    bindCamera(provider)
                }.onFailure { err ->
                    Log.e(TAG, "CameraX bind failed", err)
                    onStatus("Ошибка камеры: ${err.localizedMessage ?: "недоступна"}")
                    stop()
                }
            },
            ContextCompat.getMainExecutor(context),
        )
    }

    fun stop() {
        isRunning.set(false)
        runCatching { cameraProvider?.unbindAll() }
        cameraProvider = null
        runCatching { handLandmarker?.close() }
        handLandmarker = null
        runCatching { analysisExecutor?.shutdownNow() }
        analysisExecutor = null
        leftFilter.reset()
        rightFilter.reset()
        onHands(HandPair(timestampMs = SystemClock.uptimeMillis()))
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
            .setErrorListener { err -> Log.w(TAG, "MediaPipe runtime error", err) }
            .build()
        HandLandmarker.createFromOptions(context, options)
    }.onFailure { err ->
        Log.e(TAG, "Failed to initialize MediaPipe HandLandmarker", err)
        onStatus("AI-модель ладони недоступна: ${err.localizedMessage ?: "нет файла"}")
    }.getOrNull()

    private fun bindCamera(provider: ProcessCameraProvider) {
        val preferredSelector = if (useFrontCamera) {
            CameraSelector.DEFAULT_FRONT_CAMERA
        } else {
            CameraSelector.DEFAULT_BACK_CAMERA
        }
        val selector = when {
            provider.hasCamera(preferredSelector) -> preferredSelector
            provider.hasCamera(CameraSelector.DEFAULT_FRONT_CAMERA) -> {
                useFrontCamera = true
                CameraSelector.DEFAULT_FRONT_CAMERA
            }
            provider.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA) -> {
                useFrontCamera = false
                CameraSelector.DEFAULT_BACK_CAMERA
            }
            else -> {
                onStatus("Камера не найдена на устройстве")
                return
            }
        }

        val executor = analysisExecutor ?: return
        @Suppress("DEPRECATION")
        val imageAnalysis = ImageAnalysis.Builder()
            .setTargetResolution(Size(captureWidth, captureHeight))
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
            .build()

        imageAnalysis.setAnalyzer(executor) { imageProxy -> analyzeImage(imageProxy) }

        provider.unbindAll()
        provider.bindToLifecycle(lifecycleOwner, selector, imageAnalysis)
        val camName = if (useFrontCamera) "Фронтальная" else "Основная"
        onStatus("Две руки · AI 21 точка ($camName · ${1000L / frameIntervalMs.coerceAtLeast(1L)} FPS)")
    }

    private fun analyzeImage(imageProxy: ImageProxy) {
        try {
            if (!isRunning.get()) return
            val landmarker = handLandmarker ?: return
            val now = SystemClock.uptimeMillis()
            // 18 FPS in "smooth" mode, up to 30 FPS in "fast response" mode
            if (now - lastFrameMs.get() < frameIntervalMs) return
            lastFrameMs.set(now)

            val rawBitmap = imageProxy.toBitmap()
            val rotDeg = imageProxy.imageInfo.rotationDegrees
            val uprightBitmap: Bitmap = if (rotDeg != 0) {
                val matrix = Matrix().apply { postRotate(rotDeg.toFloat()) }
                val rotated = Bitmap.createBitmap(rawBitmap, 0, 0, rawBitmap.width, rawBitmap.height, matrix, false)
                if (rotated != rawBitmap) rawBitmap.recycle()
                rotated
            } else {
                rawBitmap
            }

            val mpImage = BitmapImageBuilder(uprightBitmap).build()
            landmarker.detectAsync(mpImage, now)
        } catch (err: Exception) {
            Log.w(TAG, "Frame analysis skipped: ${err.message}")
        } finally {
            imageProxy.close()
        }
    }

    private fun handleResult(result: HandLandmarkerResult) {
        if (!isRunning.get()) return
        val now = SystemClock.uptimeMillis()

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

        val left = leftFilter.process(leftPoints, mirrorX)
        val right = rightFilter.process(rightPoints, mirrorX)
        onHands(HandPair(left = left, right = right, timestampMs = now))
    }

    /** Palm X in mirrored (selfie) space — used only to assign LEFT / RIGHT roles. */
    private fun palmX(points: List<Landmark2D>): Float {
        val raw = (points[0].x + points[5].x + points[9].x + points[13].x + points[17].x) / 5f
        return if (mirrorX) 1f - raw else raw
    }

    companion object {
        private const val TAG = "HandTracker"
        private const val MODEL_ASSET_NAME = "hand_landmarker.task"
    }
}
