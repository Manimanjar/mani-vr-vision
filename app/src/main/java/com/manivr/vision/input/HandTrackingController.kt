package com.manivr.vision.input

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCharacteristics
import android.os.Handler
import android.os.Looper
import android.util.Size
import android.view.Surface
import androidx.annotation.OptIn
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.core.Delegate
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarker
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarkerResult
import com.manivr.vision.engine.EnvironmentMode
import com.manivr.vision.engine.PassthroughController
import com.manivr.vision.engine.SpatialRenderer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.hypot

class HandTrackingController(
    private val context: Context,
    private val lifecycleOwner: LifecycleOwner,
    private val renderer: SpatialRenderer,
    private val passthroughController: PassthroughController,
    private val isVideoPlaying: () -> Boolean,
    private val onPointerUpdate: (yawOffsetDeg: Float, pitchOffsetDeg: Float, pinching: Boolean) -> Unit,
    private val onTwoHandScale: (scaleDelta: Float) -> Unit,
    private val onOpenPalmDockToggle: () -> Unit,
    private val onStatusChanged: (String) -> Unit
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val mlExecutor: ExecutorService = Executors.newSingleThreadExecutor { r ->
        Thread(r, "HandML-Thread")
    }
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var handLandmarker: HandLandmarker? = null
    private var cameraProvider: ProcessCameraProvider? = null
    private var reusableBitmap: Bitmap? = null
    private var tightRgbaBuffer: java.nio.ByteBuffer? = null

    private val filter2D = OneEuroFilter2D(minCutoff = 1.3f, beta = 0.09f)
    private val filteredOut = FloatArray(2)

    private val isDownloading = AtomicBoolean(false)
    private val isProcessingFrame = AtomicBoolean(false)

    @Volatile
    var isEnabled: Boolean = false
        private set

    @Volatile
    var isSleeping: Boolean = false
        private set

    private var isPinching = false
    private var prevTwoHandDist = -1f
    private var openPalmStartMs = 0L
    private var openPalmCooldownUntilMs = 0L
    private var lastGestureTimeMs = System.currentTimeMillis()

    private val sleepCheckRunnable = object : Runnable {
        override fun run() {
            if (isEnabled && !isSleeping && isVideoPlaying()) {
                val idleMs = System.currentTimeMillis() - lastGestureTimeMs
                if (idleMs >= AUTO_SLEEP_IDLE_MS) {
                    sleepHands()
                    return
                }
            }
            if (isEnabled && !isSleeping) {
                mainHandler.postDelayed(this, 1000L)
            }
        }
    }

    fun start() {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA)
            != PackageManager.PERMISSION_GRANTED
        ) {
            onStatusChanged("Camera permission needed for hands")
            return
        }
        isEnabled = true
        isSleeping = false
        lastGestureTimeMs = System.currentTimeMillis()

        val modelFile = File(context.filesDir, MODEL_FILENAME)
        if (!modelFile.exists() || modelFile.length() < 100_000L) {
            downloadModelAsync(modelFile)
            return
        }

        mlExecutor.execute {
            if (ensureLandmarker(modelFile)) {
                mainHandler.post { bindCameraX() }
            }
        }
    }

    fun wakeHands() {
        if (!isEnabled) {
            start()
            return
        }
        if (isSleeping) {
            isSleeping = false
            lastGestureTimeMs = System.currentTimeMillis()
            start()
        }
    }

    fun sleepHands() {
        isSleeping = true
        renderer.showHandRay = false
        mainHandler.removeCallbacks(sleepCheckRunnable)
        mainHandler.post {
            cameraProvider?.unbindAll()
            // Restore standalone Camera2 passthrough if user is in Passthrough mode
            if (renderer.config.environmentMode == EnvironmentMode.PASSTHROUGH) {
                passthroughController.resume()
            }
            onStatusChanged("Hands asleep (Cinema power save)")
        }
    }

    fun stop() {
        isEnabled = false
        isSleeping = false
        renderer.showHandRay = false
        mainHandler.removeCallbacks(sleepCheckRunnable)
        mainHandler.post {
            cameraProvider?.unbindAll()
            if (renderer.config.environmentMode == EnvironmentMode.PASSTHROUGH) {
                passthroughController.resume()
            }
        }
    }

    fun release() {
        stop()
        ioScope.cancel()
        mlExecutor.execute {
            handLandmarker?.close()
            handLandmarker = null
            reusableBitmap?.recycle()
            reusableBitmap = null
        }
        mlExecutor.shutdown()
    }

    private fun downloadModelAsync(targetFile: File) {
        if (!isDownloading.compareAndSet(false, true)) return
        onStatusChanged("Downloading Hand Model 0%...")
        ioScope.launch {
            val tmpFile = File(context.filesDir, "$MODEL_FILENAME.tmp")
            try {
                val conn = (URL(MODEL_URL).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 10_000
                    readTimeout = 15_000
                }
                conn.connect()
                val total = conn.contentLength.coerceAtLeast(1)
                var downloaded = 0L
                var lastPct = -1
                conn.inputStream.use { input ->
                    FileOutputStream(tmpFile).use { output ->
                        val buf = ByteArray(16 * 1024)
                        while (true) {
                            val n = input.read(buf)
                            if (n <= 0) break
                            output.write(buf, 0, n)
                            downloaded += n
                            val pct = ((downloaded * 100L) / total).toInt().coerceIn(0, 100)
                            if (pct >= lastPct + 10) {
                                lastPct = pct
                                mainHandler.post {
                                    onStatusChanged("Downloading Hand Model $pct%...")
                                }
                            }
                        }
                    }
                }
                if (tmpFile.renameTo(targetFile)) {
                    mainHandler.post {
                        onStatusChanged("Hand Model ready")
                        if (isEnabled && !isSleeping) start()
                    }
                } else {
                    tmpFile.delete()
                    mainHandler.post { onStatusChanged("Model save failed (Gaze/BT active)") }
                }
            } catch (_: Exception) {
                tmpFile.delete()
                mainHandler.post {
                    onStatusChanged("Offline: Hand model unavailable (Gaze/BT active)")
                }
            } finally {
                isDownloading.set(false)
            }
        }
    }

    private fun ensureLandmarker(modelFile: File): Boolean {
        if (handLandmarker != null) return true
        return try {
            handLandmarker = buildLandmarker(modelFile, Delegate.GPU)
            mainHandler.post { onStatusChanged("Hands: GPU Active") }
            true
        } catch (_: Throwable) {
            try {
                handLandmarker = buildLandmarker(modelFile, Delegate.CPU)
                mainHandler.post { onStatusChanged("Hands: CPU Active") }
                true
            } catch (_: Throwable) {
                mainHandler.post { onStatusChanged("Hands init failed (Gaze/BT active)") }
                false
            }
        }
    }

    private fun buildLandmarker(modelFile: File, delegate: Delegate): HandLandmarker {
        val baseOptions = BaseOptions.builder()
            .setModelAssetPath(modelFile.absolutePath)
            .setDelegate(delegate)
            .build()
        val options = HandLandmarkerOptions.builder()
            .setBaseOptions(baseOptions)
            .setRunningMode(RunningMode.LIVE_STREAM)
            .setNumHands(2)
            .setMinHandDetectionConfidence(0.55f)
            .setMinHandPresenceConfidence(0.55f)
            .setMinTrackingConfidence(0.55f)
            .setResultListener { result, _ -> processLandmarks(result) }
            .setErrorListener { _ -> }
            .build()
        return HandLandmarker.createFromOptions(context, options)
    }

    @Suppress("DEPRECATION")
    private fun bindCameraX() {
        if (!isEnabled || isSleeping) return
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener({
            if (!isEnabled || isSleeping) return@addListener
            try {
                val provider = future.get()
                cameraProvider = provider
                // Pause standalone Camera2 passthrough so CameraX owns the single physical camera
                passthroughController.pause()
                provider.unbindAll()

                val selector = selectWidestBackCamera(provider)

                val analysis = ImageAnalysis.Builder()
                    .setTargetResolution(Size(640, 480))
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                    .build()

                analysis.setAnalyzer(mlExecutor) { image ->
                    analyzeImage(image)
                }

                val passthroughSt: SurfaceTexture? = renderer.getPassthroughSurfaceTexture()
                if (renderer.config.environmentMode == EnvironmentMode.PASSTHROUGH && passthroughSt != null) {
                    val preview = Preview.Builder()
                        .setTargetResolution(Size(1280, 720))
                        .build()
                    preview.setSurfaceProvider { req ->
                        passthroughSt.setDefaultBufferSize(req.resolution.width, req.resolution.height)
                        val surf = Surface(passthroughSt)
                        req.provideSurface(surf, mlExecutor) { surf.release() }
                    }
                    provider.bindToLifecycle(lifecycleOwner, selector, preview, analysis)
                } else {
                    provider.bindToLifecycle(lifecycleOwner, selector, analysis)
                }

                mainHandler.removeCallbacks(sleepCheckRunnable)
                mainHandler.postDelayed(sleepCheckRunnable, 1000L)
            } catch (_: Exception) {
                onStatusChanged("CameraX bind error (Gaze/BT active)")
            }
        }, ContextCompat.getMainExecutor(context))
    }

    @OptIn(ExperimentalCamera2Interop::class)
    private fun selectWidestBackCamera(provider: ProcessCameraProvider): CameraSelector {
        return try {
            var bestId: String? = null
            var minFocal = Float.MAX_VALUE
            for (info in provider.availableCameraInfos) {
                val c2 = Camera2CameraInfo.from(info)
                val facing = c2.getCameraCharacteristic(CameraCharacteristics.LENS_FACING)
                if (facing != CameraCharacteristics.LENS_FACING_BACK) continue
                val focals = c2.getCameraCharacteristic(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)
                val minF = focals?.minOrNull() ?: continue
                if (minF < minFocal) {
                    minFocal = minF
                    bestId = c2.cameraId
                }
            }
            if (bestId != null) {
                CameraSelector.Builder()
                    .addCameraFilter { infos ->
                        infos.filter { Camera2CameraInfo.from(it).cameraId == bestId }
                    }
                    .build()
            } else {
                CameraSelector.DEFAULT_BACK_CAMERA
            }
        } catch (_: Exception) {
            CameraSelector.DEFAULT_BACK_CAMERA
        }
    }

    private fun analyzeImage(image: ImageProxy) {
        val landmarker = handLandmarker
        if (landmarker == null || !isEnabled || isSleeping || !isProcessingFrame.compareAndSet(false, true)) {
            image.close()
            return
        }
        try {
            val w = image.width
            val h = image.height
            var bmp = reusableBitmap
            if (bmp == null || bmp.width != w || bmp.height != h) {
                bmp?.recycle()
                bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                reusableBitmap = bmp
            }
            val plane = image.planes[0]
            val buf = plane.buffer
            buf.rewind()
            val rowStride = plane.rowStride
            val rowBytes = w * 4
            if (rowStride == rowBytes) {
                bmp.copyPixelsFromBuffer(buf)
            } else {
                val needed = rowBytes * h
                var tight = tightRgbaBuffer
                if (tight == null || tight.capacity() < needed) {
                    tight = java.nio.ByteBuffer.allocateDirect(needed)
                    tightRgbaBuffer = tight
                }
                tight.clear()
                val rowScratch = ByteArray(rowBytes)
                for (row in 0 until h) {
                    buf.position(row * rowStride)
                    buf.get(rowScratch, 0, rowBytes)
                    tight.put(rowScratch, 0, rowBytes)
                }
                tight.rewind()
                bmp.copyPixelsFromBuffer(tight)
            }
            val mpImage = BitmapImageBuilder(bmp).build()
            landmarker.detectAsync(mpImage, System.currentTimeMillis())
        } catch (_: Exception) {
            isProcessingFrame.set(false)
        } finally {
            image.close()
        }
    }

    private fun processLandmarks(result: HandLandmarkerResult) {
        isProcessingFrame.set(false)
        val hands = result.landmarks()
        if (hands.isEmpty()) {
            if (isPinching) {
                isPinching = false
                onPointerUpdate(0f, 0f, false)
            }
            prevTwoHandDist = -1f
            openPalmStartMs = 0L
            renderer.showHandRay = false
            return
        }

        val now = System.currentTimeMillis()
        lastGestureTimeMs = now
        renderer.showHandRay = true

        // Primary hand pointer (Index tip #8, Thumb tip #4)
        val h0 = hands[0]
        val indexTip = h0[8]
        val thumbTip = h0[4]

        val pinchDist = hypot(indexTip.x() - thumbTip.x(), indexTip.y() - thumbTip.y())
        if (!isPinching && pinchDist < PINCH_ENGAGE_THRESHOLD) {
            isPinching = true
        } else if (isPinching && pinchDist > PINCH_RELEASE_THRESHOLD) {
            isPinching = false
        }

        filter2D.filter(indexTip.x(), indexTip.y(), System.nanoTime(), filteredOut)
        val yawDeg = (filteredOut[0] - 0.5f) * 62f
        val pitchDeg = (0.5f - filteredOut[1]) * 42f
        onPointerUpdate(yawDeg, pitchDeg, isPinching)

        // Two-hand pinch pull/push resize
        if (hands.size >= 2) {
            val h1 = hands[1]
            val d1 = hypot(h1[8].x() - h1[4].x(), h1[8].y() - h1[4].y())
            if (isPinching && d1 < PINCH_RELEASE_THRESHOLD) {
                val span = hypot(h0[8].x() - h1[8].x(), h0[8].y() - h1[8].y())
                if (prevTwoHandDist > 0f) {
                    val delta = (span - prevTwoHandDist) * 2.2f
                    if (kotlin.math.abs(delta) > 0.01f) {
                        onTwoHandScale(delta)
                    }
                }
                prevTwoHandDist = span
            } else {
                prevTwoHandDist = -1f
            }
        } else {
            prevTwoHandDist = -1f
        }

        // Open palm held 0.5s -> toggle Spatial Dock
        val isOpenPalm = !isPinching &&
            h0[8].y() < h0[6].y() &&
            h0[12].y() < h0[10].y() &&
            h0[16].y() < h0[14].y() &&
            h0[20].y() < h0[18].y()

        if (isOpenPalm && now > openPalmCooldownUntilMs) {
            if (openPalmStartMs == 0L) {
                openPalmStartMs = now
            } else if (now - openPalmStartMs >= OPEN_PALM_HOLD_MS) {
                openPalmStartMs = 0L
                openPalmCooldownUntilMs = now + 1500L
                mainHandler.post { onOpenPalmDockToggle() }
            }
        } else {
            openPalmStartMs = 0L
        }
    }

    companion object {
        private const val MODEL_FILENAME = "hand_landmarker.task"
        private const val MODEL_URL =
            "https://storage.googleapis.com/mediapipe-models/hand_landmarker/hand_landmarker/float16/1/hand_landmarker.task"
        private const val PINCH_ENGAGE_THRESHOLD = 0.055f
        private const val PINCH_RELEASE_THRESHOLD = 0.080f
        private const val OPEN_PALM_HOLD_MS = 500L
        private const val AUTO_SLEEP_IDLE_MS = 6000L
    }
}
