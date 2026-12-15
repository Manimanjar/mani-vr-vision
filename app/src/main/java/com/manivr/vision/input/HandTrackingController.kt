package com.manivr.vision.input

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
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
import com.google.mediapipe.tasks.components.containers.NormalizedLandmark
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.core.Delegate
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarker
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarkerResult
import com.manivr.vision.engine.EnvironmentMode
import com.manivr.vision.engine.PassthroughController
import com.manivr.vision.engine.SpatialRenderer
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sqrt

class HandTrackingController(
    private val context: Context,
    private val lifecycleOwner: LifecycleOwner,
    private val renderer: SpatialRenderer,
    private val passthroughController: PassthroughController,
    private val isVideoPlaying: () -> Boolean,
    private val onPointerUpdate: (yawOffsetDeg: Float, pitchOffsetDeg: Float, pinching: Boolean, handDetected: Boolean) -> Unit,
    private val onTwoHandScale: (scaleDelta: Float) -> Unit,
    private val onOpenPalmRing: (palmWorldX: Float, palmWorldY: Float, palmWorldZ: Float) -> Unit,
    private val onFistClose: () -> Unit,
    private val onHudState: (handCount: Int, fps: Int, status: String) -> Unit
) {
    enum class MicrogestureDir {
        NONE,
        LEFT,
        RIGHT,
        UP,
        DOWN
    }

    @Volatile
    var onPalmQuickTap: (() -> Unit)? = null

    @Volatile
    var onPalmRecenter: (() -> Unit)? = null

    @Volatile
    var onMicrogesture: ((MicrogestureDir) -> Unit)? = null

    private val mainHandler = Handler(Looper.getMainLooper())
    private val mlExecutor: ExecutorService = Executors.newSingleThreadExecutor { r ->
        Thread(r, "HandML-Thread")
    }

    private var handLandmarker: HandLandmarker? = null
    private var cameraProvider: ProcessCameraProvider? = null
    private var rawBitmap: Bitmap? = null
    private var uprightBitmap: Bitmap? = null
    private var uprightCanvas: Canvas? = null
    private var argbPixels: IntArray = IntArray(0)
    private val rotMatrix = Matrix()

    private val filter2D = OneEuroFilter2D(minCutoff = 1.35f, beta = 0.11f)
    private val filteredOut = FloatArray(2)
    private val jointsScratch0 = FloatArray(63)
    private val jointsScratch1 = FloatArray(63)

    private val isProcessingFrame = AtomicBoolean(false)

    @Volatile
    var displayRotation: Int = Surface.ROTATION_90

    @Volatile
    var isEnabled: Boolean = false
        private set

    @Volatile
    var isSleeping: Boolean = false
        private set

    private var currentStatus: String = "Initializing"
    private var fpsFrameCount: Int = 0
    private var fpsWindowStartMs: Long = System.currentTimeMillis()
    private var currentFps: Int = 0

    private var isPinching = false
    private var isPrePinchFreeze = false
    private var pinchEngageTimeMs = 0L
    private var pinchEngageRawX = 0f
    private var pinchEngageRawY = 0f

    private var prevTwoHandDist = -1f
    private var openPalmStartMs = 0L
    private var openPalmAnchorX = -1f
    private var openPalmAnchorY = -1f
    private var fistStartMs = 0L
    private var fistCooldownUntilMs = 0L
    private var lastGestureTimeMs = System.currentTimeMillis()
    private val palmWorldScratch = FloatArray(3)
    private val tipWorldScratch = FloatArray(3)
    private val nonDomPalmWorldScratch = FloatArray(3)

    // Confidence & missing-frame coasting state (up to 120ms)
    private var smoothedConf0 = 0.85f
    private var smoothedConf1 = 0.85f
    private var lastConfidentFrameMs = 0L
    private var lastConfidentCount = 0
    private var lastConfidentIsRight0 = true
    private var lastConfidentIsRight1 = false
    private var lastConfidentPinchRatio = 1.0f
    private var lastConfidentYawDeg = 0f
    private var lastConfidentPitchDeg = 0f
    private var lastConfidentPinching = false

    // Look-at-palm + pinch state (non-dominant hand)
    private var palmPinchActive = false
    private var palmPinchStartMs = 0L
    private var palmRecenterFired = false

    // Fist microgesture state
    private var fistArmed = false
    private var thumbAnchorX = 0f
    private var thumbAnchorY = 0f
    private var microCooldownUntilMs = 0L
    private var microSwipedInFist = false

    @Volatile
    var lastPalmSizeNorm: Float = 0f
        private set
    @Volatile
    private var cameraPreviewBound = false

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
            updateHud(0, 0, "Cam denied")
            return
        }
        isEnabled = true
        isSleeping = false
        lastGestureTimeMs = System.currentTimeMillis()
        updateHud(0, 0, "Starting...")

        mlExecutor.execute {
            if (ensureLandmarker()) {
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
        lastConfidentFrameMs = 0L
        renderer.showHandRay = false
        renderer.clearHandSkeleton()
        renderer.updatePalmRecenterHud(false, 0f, 0f, 0f, 0f)
        renderer.updateMicrogestureHud(false, 0, 0f, 0f, 0f)
        renderer.isCameraXPassthroughActive = false
        mainHandler.removeCallbacks(sleepCheckRunnable)
        mainHandler.post {
            cameraProvider?.unbindAll()
            renderer.syncPassthroughPowerState()
            updateHud(0, 0, "Sleep (Cinema)")
        }
    }

    fun stop() {
        isEnabled = false
        isSleeping = false
        lastConfidentFrameMs = 0L
        renderer.showHandRay = false
        renderer.clearHandSkeleton()
        renderer.updatePalmRecenterHud(false, 0f, 0f, 0f, 0f)
        renderer.updateMicrogestureHud(false, 0, 0f, 0f, 0f)
        renderer.isCameraXPassthroughActive = false
        mainHandler.removeCallbacks(sleepCheckRunnable)
        mainHandler.post {
            cameraProvider?.unbindAll()
            renderer.syncPassthroughPowerState()
            updateHud(0, 0, "Off")
        }
    }

    fun onEnvironmentModeChanged() {
        if (!isEnabled || isSleeping) return
        val needsPreview = renderer.isPassthroughFeedNeeded()
        if (needsPreview != cameraPreviewBound) {
            mainHandler.post { bindCameraX() }
        }
    }

    fun release() {
        stop()
        mlExecutor.execute {
            handLandmarker?.close()
            handLandmarker = null
            rawBitmap?.recycle()
            rawBitmap = null
            uprightBitmap?.recycle()
            uprightBitmap = null
            uprightCanvas = null
            argbPixels = IntArray(0)
        }
        mlExecutor.shutdown()
    }

    private fun updateHud(count: Int, fps: Int, status: String) {
        currentStatus = status
        mainHandler.post { onHudState(count, fps, status) }
    }

    private fun ensureLandmarker(): Boolean {
        if (handLandmarker != null) return true
        return try {
            handLandmarker = buildLandmarker(Delegate.GPU)
            updateHud(0, 0, "Ready (GPU)")
            true
        } catch (gpuErr: Throwable) {
            try {
                handLandmarker = buildLandmarker(Delegate.CPU)
                updateHud(0, 0, "Ready (CPU)")
                true
            } catch (cpuErr: Throwable) {
                isEnabled = false
                val msg = cpuErr.message?.take(36) ?: gpuErr.message?.take(36) ?: "Init failed"
                updateHud(0, 0, "Err: $msg")
                false
            }
        }
    }

    private fun buildLandmarker(delegate: Delegate): HandLandmarker {
        val baseOptions = BaseOptions.builder()
            .setModelAssetPath(MODEL_ASSET_PATH)
            .setDelegate(delegate)
            .build()
        val options = HandLandmarker.HandLandmarkerOptions.builder()
            .setBaseOptions(baseOptions)
            .setRunningMode(RunningMode.LIVE_STREAM)
            .setNumHands(2)
            .setMinHandDetectionConfidence(0.35f)
            .setMinHandPresenceConfidence(0.35f)
            .setMinTrackingConfidence(0.35f)
            .setResultListener { result, _ -> processLandmarks(result) }
            .setErrorListener { err -> updateHud(0, currentFps, "ML Err: ${err.message?.take(24)}") }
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
                passthroughController.pause()
                provider.unbindAll()

                val selector = selectWidestBackCamera(provider)
                val rot = displayRotation

                val analysis = ImageAnalysis.Builder()
                    .setTargetResolution(Size(640, 480))
                    .setTargetRotation(rot)
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_YUV_420_888)
                    .build()

                analysis.setAnalyzer(mlExecutor) { image ->
                    analyzeYuvImage(image)
                }

                val passthroughSt: SurfaceTexture? = renderer.getPassthroughSurfaceTexture()
                if (renderer.isPassthroughFeedNeeded() && passthroughSt != null) {
                    val preview = Preview.Builder()
                        .setTargetResolution(Size(1280, 720))
                        .setTargetRotation(rot)
                        .build()
                    preview.setSurfaceProvider { req ->
                        passthroughSt.setDefaultBufferSize(req.resolution.width, req.resolution.height)
                        val surf = Surface(passthroughSt)
                        req.provideSurface(surf, mlExecutor) { surf.release() }
                    }
                    renderer.isCameraXPassthroughActive = true
                    cameraPreviewBound = true
                    provider.bindToLifecycle(lifecycleOwner, selector, preview, analysis)
                } else {
                    renderer.isCameraXPassthroughActive = false
                    cameraPreviewBound = false
                    provider.bindToLifecycle(lifecycleOwner, selector, analysis)
                }

                mainHandler.removeCallbacks(sleepCheckRunnable)
                mainHandler.postDelayed(sleepCheckRunnable, 1000L)
            } catch (e: Exception) {
                renderer.isCameraXPassthroughActive = false
                updateHud(0, 0, "CamX Err: ${e.message?.take(24)}")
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

    private fun analyzeYuvImage(image: ImageProxy) {
        val landmarker = handLandmarker
        if (landmarker == null || !isEnabled || isSleeping || !isProcessingFrame.compareAndSet(false, true)) {
            image.close()
            return
        }
        try {
            val w = image.width
            val h = image.height
            val rotDeg = image.imageInfo.rotationDegrees

            val pixelCount = w * h
            if (argbPixels.size != pixelCount) {
                argbPixels = IntArray(pixelCount)
            }
            yuv420ToArgb(image, w, h, argbPixels)

            var rBmp = rawBitmap
            if (rBmp == null || rBmp.width != w || rBmp.height != h) {
                rBmp?.recycle()
                rBmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                rawBitmap = rBmp
            }
            rBmp.setPixels(argbPixels, 0, w, 0, 0, w, h)

            val outW = if (rotDeg == 90 || rotDeg == 270) h else w
            val outH = if (rotDeg == 90 || rotDeg == 270) w else h
            var uBmp = uprightBitmap
            if (uBmp == null || uBmp.width != outW || uBmp.height != outH) {
                uBmp?.recycle()
                uBmp = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
                uprightBitmap = uBmp
                uprightCanvas = Canvas(uBmp)
            }

            if (rotDeg == 0) {
                uprightCanvas?.drawBitmap(rBmp, 0f, 0f, null)
            } else {
                rotMatrix.reset()
                rotMatrix.postTranslate(-w * 0.5f, -h * 0.5f)
                rotMatrix.postRotate(rotDeg.toFloat())
                rotMatrix.postTranslate(outW * 0.5f, outH * 0.5f)
                uprightCanvas?.drawBitmap(rBmp, rotMatrix, null)
            }

            val mpImage = BitmapImageBuilder(uBmp).build()
            landmarker.detectAsync(mpImage, System.currentTimeMillis())
        } catch (e: Exception) {
            isProcessingFrame.set(false)
            updateHud(0, currentFps, "Frame Err: ${e.message?.take(20)}")
        } finally {
            image.close()
        }
    }

    private fun yuv420ToArgb(image: ImageProxy, width: Int, height: Int, outArgb: IntArray) {
        val yPlane = image.planes[0]
        val uPlane = image.planes[1]
        val vPlane = image.planes[2]

        val yBuf = yPlane.buffer
        val uBuf = uPlane.buffer
        val vBuf = vPlane.buffer

        val yRowStride = yPlane.rowStride
        val yPixelStride = yPlane.pixelStride
        val uvRowStride = uPlane.rowStride
        val uvPixelStride = uPlane.pixelStride

        var outIdx = 0
        for (row in 0 until height) {
            val yRowOffset = row * yRowStride
            val uvRowOffset = (row shr 1) * uvRowStride
            for (col in 0 until width) {
                val y = yBuf.get(yRowOffset + col * yPixelStride).toInt() and 0xFF
                val uvOff = uvRowOffset + (col shr 1) * uvPixelStride
                val u = (uBuf.get(uvOff).toInt() and 0xFF) - 128
                val v = (vBuf.get(uvOff).toInt() and 0xFF) - 128

                val r = (y + (1436 * v shr 10)).coerceIn(0, 255)
                val g = (y - ((352 * u + 731 * v) shr 10)).coerceIn(0, 255)
                val b = (y + (1815 * u shr 10)).coerceIn(0, 255)
                outArgb[outIdx++] = -0x1000000 or (r shl 16) or (g shl 8) or b
            }
        }
    }

    private fun processLandmarks(result: HandLandmarkerResult) {
        isProcessingFrame.set(false)
        val now = System.currentTimeMillis()
        fpsFrameCount++
        val fpsElapsed = now - fpsWindowStartMs
        if (fpsElapsed >= 1000L) {
            currentFps = ((fpsFrameCount * 1000L) / fpsElapsed).toInt()
            fpsFrameCount = 0
            fpsWindowStartMs = now
        }

        val hands = result.landmarks()
        val handedness = result.handedness()

        if (hands.isEmpty()) {
            val coastElapsed = now - lastConfidentFrameMs
            if (lastConfidentFrameMs > 0L && coastElapsed <= MISSING_FRAME_COAST_MS && lastConfidentCount > 0) {
                // Missing-frame coasting (up to 120ms): hold last confident pose & prevent pinch drop
                val fade = (1f - 0.45f * (coastElapsed.toFloat() / MISSING_FRAME_COAST_MS)).coerceIn(0.35f, 1f)
                renderer.showHandRay = true
                renderer.handPinchRatio = lastConfidentPinchRatio
                renderer.updateHandSkeleton(
                    count = lastConfidentCount,
                    joints0 = jointsScratch0,
                    isRight0 = lastConfidentIsRight0,
                    joints1 = if (lastConfidentCount >= 2) jointsScratch1 else null,
                    isRight1 = lastConfidentIsRight1,
                    confidence0 = smoothedConf0 * fade,
                    confidence1 = smoothedConf1 * fade
                )
                onPointerUpdate(lastConfidentYawDeg, lastConfidentPitchDeg, lastConfidentPinching, true)
                return
            }

            isPinching = false
            isPrePinchFreeze = false
            palmPinchActive = false
            fistArmed = false
            lastPalmSizeNorm = 0f
            lastConfidentFrameMs = 0L
            onPointerUpdate(0f, 0f, false, false)
            prevTwoHandDist = -1f
            openPalmStartMs = 0L
            openPalmAnchorX = -1f
            fistStartMs = 0L
            renderer.showHandRay = false
            renderer.handPinchRatio = 1.0f
            renderer.clearHandSkeleton()
            renderer.updatePalmRecenterHud(false, 0f, 0f, 0f, 0f)
            renderer.updateMicrogestureHud(false, 0, 0f, 0f, 0f)
            updateHud(0, currentFps, "Ready")
            return
        }

        lastGestureTimeMs = now
        renderer.showHandRay = true
        renderer.radialAppRing.notifyHandPresent()

        val swapHands = renderer.config.swapHands
        // On un-mirrored back camera, MediaPipe outputs "Left" for user's real Right hand.
        val dominantMpRight = swapHands
        var primaryIdx = 0
        var secondaryIdx = if (hands.size >= 2) 1 else -1
        if (hands.size >= 2) {
            val mp0Right = handedness.getOrNull(0)?.firstOrNull()?.categoryName()
                ?.equals("Right", ignoreCase = true) ?: false
            val mp1Right = handedness.getOrNull(1)?.firstOrNull()?.categoryName()
                ?.equals("Right", ignoreCase = true) ?: true
            if (mp1Right == dominantMpRight && mp0Right != dominantMpRight) {
                primaryIdx = 1
                secondaryIdx = 0
            }
        }

        // Copy up to 2 hands into OpenGL skeleton buffers + compute confidence & chirality
        var isRight0 = true
        var isRight1 = false
        var conf0 = 0.85f
        var conf1 = 0.85f
        var mpRight0 = false
        var mpRight1 = true

        for (i in 0 until minOf(hands.size, 2)) {
            val srcIdx = if (i == 0) primaryIdx else secondaryIdx
            val lmList = hands[srcIdx]
            val dst = if (i == 0) jointsScratch0 else jointsScratch1
            for (j in 0 until 21) {
                val lm = lmList[j]
                dst[j * 3] = lm.x()
                dst[j * 3 + 1] = lm.y()
                dst[j * 3 + 2] = lm.z()
            }
            val cat = handedness.getOrNull(srcIdx)?.firstOrNull()
            val mpRight = cat?.categoryName()?.equals("Right", ignoreCase = true) ?: (i != 0)
            val rawScore = (cat?.score() ?: 0.85f).coerceIn(0.35f, 1.0f)
            var realRight = !mpRight
            if (swapHands) realRight = !realRight
            if (i == 0) {
                isRight0 = realRight
                mpRight0 = mpRight
                smoothedConf0 = smoothedConf0 * 0.65f + rawScore * 0.35f
                conf0 = smoothedConf0
            } else {
                isRight1 = realRight
                mpRight1 = mpRight
                smoothedConf1 = smoothedConf1 * 0.65f + rawScore * 0.35f
                conf1 = smoothedConf1
            }
        }

        val handCount = minOf(hands.size, 2)
        renderer.updateHandSkeleton(
            count = handCount,
            joints0 = jointsScratch0,
            isRight0 = isRight0,
            joints1 = if (handCount >= 2) jointsScratch1 else null,
            isRight1 = isRight1,
            confidence0 = conf0,
            confidence1 = conf1
        )
        updateHud(hands.size, currentFps, "Ready")

        // Check Non-Dominant Hand Look-at-Palm + Pinch (works with 1 or 2 hands)
        var nonDomIdx = -1
        var nonDomMpRight = !dominantMpRight
        if (handCount >= 2 && mpRight1 != dominantMpRight) {
            nonDomIdx = secondaryIdx
            nonDomMpRight = mpRight1
        } else if (handCount == 1 && mpRight0 != dominantMpRight) {
            nonDomIdx = primaryIdx
            nonDomMpRight = mpRight0
        }

        var suppressPrimaryForPalmPinch = false
        if (nonDomIdx >= 0) {
            val ndLm = hands[nonDomIdx]
            val ndPalmFacing = isPalmFacingUser(ndLm, nonDomMpRight)
            val ndPalmSize = hypot(ndLm[0].x() - ndLm[9].x(), ndLm[0].y() - ndLm[9].y()).coerceAtLeast(0.04f)
            val ndPinchRatio = hypot(ndLm[8].x() - ndLm[4].x(), ndLm[8].y() - ndLm[4].y()) / ndPalmSize

            if (ndPalmFacing) {
                if (!palmPinchActive && ndPinchRatio < PINCH_RATIO_ENGAGE) {
                    palmPinchActive = true
                    palmPinchStartMs = now
                    palmRecenterFired = false
                } else if (palmPinchActive && ndPinchRatio > PINCH_RATIO_RELEASE) {
                    palmPinchActive = false
                    renderer.updatePalmRecenterHud(false, 0f, 0f, 0f, 0f)
                    if (!palmRecenterFired && (now - palmPinchStartMs) < PALM_QUICK_TAP_MAX_MS) {
                        mainHandler.post { onPalmQuickTap?.invoke() }
                    }
                    palmRecenterFired = false
                } else if (palmPinchActive) {
                    val holdMs = now - palmPinchStartMs
                    if (holdMs >= PALM_RECENTER_RING_START_MS && !palmRecenterFired) {
                        val prog = ((holdMs - PALM_RECENTER_RING_START_MS).toFloat() /
                            (PALM_RECENTER_HOLD_MS - PALM_RECENTER_RING_START_MS)).coerceIn(0f, 1f)
                        renderer.normalizedHandToWorldPoint(
                            ndLm[9].x(), ndLm[9].y(), ndLm[9].z(), nonDomPalmWorldScratch
                        )
                        renderer.updatePalmRecenterHud(
                            true, prog,
                            nonDomPalmWorldScratch[0], nonDomPalmWorldScratch[1], nonDomPalmWorldScratch[2]
                        )
                    }
                    if (holdMs >= PALM_RECENTER_HOLD_MS && !palmRecenterFired) {
                        palmRecenterFired = true
                        renderer.updatePalmRecenterHud(false, 0f, 0f, 0f, 0f)
                        mainHandler.post { onPalmRecenter?.invoke() }
                    }
                }
                if (palmPinchActive && handCount == 1) {
                    suppressPrimaryForPalmPinch = true
                }
            } else if (palmPinchActive) {
                palmPinchActive = false
                palmRecenterFired = false
                renderer.updatePalmRecenterHud(false, 0f, 0f, 0f, 0f)
            }
        } else if (palmPinchActive) {
            palmPinchActive = false
            palmRecenterFired = false
            renderer.updatePalmRecenterHud(false, 0f, 0f, 0f, 0f)
        }

        // Primary hand pointer, pinch-drop freeze, and gestures
        val h0 = hands[primaryIdx]
        val indexTip = h0[8]
        val thumbTip = h0[4]
        val palmSize = hypot(h0[0].x() - h0[9].x(), h0[0].y() - h0[9].y()).coerceAtLeast(0.04f)
        lastPalmSizeNorm = palmSize
        val pinchRatio = hypot(indexTip.x() - thumbTip.x(), indexTip.y() - thumbTip.y()) / palmSize
        renderer.handPinchRatio = pinchRatio

        if (renderer.interactionMode == SpatialRenderer.InteractionMode.GAME) {
            renderer.normalizedHandToWorldPoint(indexTip.x(), indexTip.y(), indexTip.z(), tipWorldScratch)
            renderer.balloonPopGame?.checkFingertipProximity(
                tipWorldScratch[0], tipWorldScratch[1], tipWorldScratch[2]
            )
        }

        if (suppressPrimaryForPalmPinch) {
            isPinching = false
            isPrePinchFreeze = false
        } else {
            // Pre-pinch cursor freeze (< 0.48f) before click (< 0.36f), release (> 0.54f)
            if (!isPrePinchFreeze && pinchRatio < PINCH_RATIO_PRE_FREEZE) {
                isPrePinchFreeze = true
            } else if (isPrePinchFreeze && !isPinching && pinchRatio > PINCH_RATIO_RELEASE) {
                isPrePinchFreeze = false
            }

            if (!isPinching && pinchRatio < PINCH_RATIO_ENGAGE) {
                isPinching = true
                pinchEngageTimeMs = now
                pinchEngageRawX = indexTip.x()
                pinchEngageRawY = indexTip.y()
            } else if (isPinching && pinchRatio > PINCH_RATIO_RELEASE) {
                isPinching = false
                isPrePinchFreeze = false
            }
        }

        val holdAfterEngage = if (isPinching) now - pinchEngageTimeMs else 0L
        val dragMovedSinceEngage = if (isPinching) {
            hypot(indexTip.x() - pinchEngageRawX, indexTip.y() - pinchEngageRawY) > 0.024f
        } else {
            false
        }
        val applyFreezeDamping = isPrePinchFreeze && (!isPinching || (holdAfterEngage < 150L && !dragMovedSinceEngage))

        if (applyFreezeDamping) {
            filter2D.filter(
                indexTip.x(), indexTip.y(), System.nanoTime(), filteredOut,
                minCutoffOverride = 0.28f, betaOverride = PINCH_FREEZE_BETA
            )
        } else {
            filter2D.filter(indexTip.x(), indexTip.y(), System.nanoTime(), filteredOut)
        }

        val yawDeg = (filteredOut[0] - 0.5f) * 62f
        val pitchDeg = (0.5f - filteredOut[1]) * 42f
        onPointerUpdate(yawDeg, pitchDeg, isPinching, true)

        // Update missing-frame coast snapshot
        lastConfidentFrameMs = now
        lastConfidentCount = handCount
        lastConfidentIsRight0 = isRight0
        lastConfidentIsRight1 = isRight1
        lastConfidentPinchRatio = pinchRatio
        lastConfidentYawDeg = yawDeg
        lastConfidentPitchDeg = pitchDeg
        lastConfidentPinching = isPinching

        // Two-hand pinch pull/push resize
        if (hands.size >= 2 && !palmPinchActive) {
            val h1 = hands[secondaryIdx]
            val palm1 = hypot(h1[0].x() - h1[9].x(), h1[0].y() - h1[9].y()).coerceAtLeast(0.04f)
            val ratio1 = hypot(h1[8].x() - h1[4].x(), h1[8].y() - h1[4].y()) / palm1
            if (isPinching && ratio1 < PINCH_RATIO_RELEASE) {
                val span = hypot(h0[8].x() - h1[8].x(), h0[8].y() - h1[8].y())
                if (prevTwoHandDist > 0f) {
                    val delta = (span - prevTwoHandDist) * 2.2f
                    if (abs(delta) > 0.01f) {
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

        fun dist(aIdx: Int, bIdx: Int): Float =
            hypot(h0[aIdx].x() - h0[bIdx].x(), h0[aIdx].y() - h0[bIdx].y())

        // Open palm held steady 0.45s -> summon & smoothly track Radial App Ring
        val isOpenPalm = !isPinching && !suppressPrimaryForPalmPinch &&
            dist(8, 0) > dist(6, 0) * 1.15f &&
            dist(12, 0) > dist(10, 0) * 1.15f &&
            dist(16, 0) > dist(14, 0) * 1.15f &&
            dist(20, 0) > dist(18, 0) * 1.15f

        val palmX = h0[9].x()
        val palmY = h0[9].y()
        if (isOpenPalm) {
            if (openPalmStartMs == 0L) {
                openPalmStartMs = now
                openPalmAnchorX = palmX
                openPalmAnchorY = palmY
            } else {
                val move = hypot(palmX - openPalmAnchorX, palmY - openPalmAnchorY)
                if (move > 0.06f && !renderer.radialAppRing.visible) {
                    openPalmStartMs = now
                    openPalmAnchorX = palmX
                    openPalmAnchorY = palmY
                } else if (now - openPalmStartMs >= OPEN_PALM_HOLD_MS) {
                    renderer.normalizedHandToWorldPoint(palmX, palmY, h0[9].z(), palmWorldScratch)
                    onOpenPalmRing(palmWorldScratch[0], palmWorldScratch[1], palmWorldScratch[2])
                }
            }
        } else {
            openPalmStartMs = 0L
            openPalmAnchorX = -1f
        }

        // Fist Gesture: One-hand microgestures (thumb swipe L/R/U/D) + legacy ring/dock close
        val isFist = dist(8, 0) < dist(6, 0) * 1.08f &&
            dist(12, 0) < dist(10, 0) * 1.08f &&
            dist(16, 0) < dist(14, 0) * 1.08f &&
            dist(20, 0) < dist(18, 0) * 1.08f &&
            dist(8, 5) < palmSize * 0.74f &&
            dist(12, 9) < palmSize * 0.74f &&
            dist(16, 13) < palmSize * 0.74f &&
            dist(20, 17) < palmSize * 0.74f

        val microEnabled = renderer.config.microgesturesEnabled
        if (isFist && microEnabled) {
            renderer.normalizedHandToWorldPoint(palmX, palmY, h0[9].z(), palmWorldScratch)
            if (!fistArmed) {
                fistArmed = true
                thumbAnchorX = thumbTip.x()
                thumbAnchorY = thumbTip.y()
                microSwipedInFist = false
            }
            val dx = (thumbTip.x() - thumbAnchorX) / palmSize
            val dy = (thumbTip.y() - thumbAnchorY) / palmSize
            val dir = when {
                abs(dx) >= abs(dy) && dx < -THUMB_PREVIEW_THRESHOLD -> MicrogestureDir.LEFT
                abs(dx) >= abs(dy) && dx > THUMB_PREVIEW_THRESHOLD -> MicrogestureDir.RIGHT
                abs(dy) > abs(dx) && dy < -THUMB_PREVIEW_THRESHOLD -> MicrogestureDir.UP
                abs(dy) > abs(dx) && dy > THUMB_PREVIEW_THRESHOLD -> MicrogestureDir.DOWN
                else -> MicrogestureDir.NONE
            }
            renderer.updateMicrogestureHud(
                true, dir.ordinal,
                palmWorldScratch[0], palmWorldScratch[1], palmWorldScratch[2]
            )
            if (dir != MicrogestureDir.NONE &&
                maxOf(abs(dx), abs(dy)) >= THUMB_SWIPE_THRESHOLD &&
                now > microCooldownUntilMs
            ) {
                microCooldownUntilMs = now + 420L
                microSwipedInFist = true
                thumbAnchorX = thumbTip.x()
                thumbAnchorY = thumbTip.y()
                mainHandler.post { onMicrogesture?.invoke(dir) }
            }
        } else {
            if (fistArmed) {
                fistArmed = false
                renderer.updateMicrogestureHud(false, 0, 0f, 0f, 0f)
            }
        }

        if (isFist && !microSwipedInFist && now > fistCooldownUntilMs &&
            (!microEnabled || renderer.radialAppRing.visible)
        ) {
            if (fistStartMs == 0L) {
                fistStartMs = now
            } else if (now - fistStartMs >= FIST_HOLD_MS) {
                fistStartMs = 0L
                fistCooldownUntilMs = now + 1200L
                mainHandler.post { onFistClose() }
            }
        } else {
            fistStartMs = 0L
        }
    }

    private fun isPalmFacingUser(lm: List<NormalizedLandmark>, mpIsRight: Boolean): Boolean {
        val v1x = lm[5].x() - lm[0].x()
        val v1y = lm[5].y() - lm[0].y()
        val v1z = lm[5].z() - lm[0].z()
        val v2x = lm[17].x() - lm[0].x()
        val v2y = lm[17].y() - lm[0].y()
        val v2z = lm[17].z() - lm[0].z()

        val nx = v1y * v2z - v1z * v2y
        val ny = v1z * v2x - v1x * v2z
        val nz = v1x * v2y - v1y * v2x
        val len = sqrt(nx * nx + ny * ny + nz * nz).coerceAtLeast(1e-6f)
        val nzNorm = nz / len
        // Back camera is un-mirrored: MediaPipe "Left" (!mpIsRight) = user's real Right hand (palm faces user when nz < 0)
        return if (!mpIsRight) nzNorm < -0.35f else nzNorm > 0.35f
    }

    companion object {
        private const val MODEL_ASSET_PATH = "hand_landmarker.task"
        private const val PINCH_RATIO_PRE_FREEZE = 0.48f
        private const val PINCH_RATIO_ENGAGE = 0.36f
        private const val PINCH_RATIO_RELEASE = 0.54f
        private const val PINCH_FREEZE_BETA = 0.01f
        private const val MISSING_FRAME_COAST_MS = 120L
        private const val PALM_QUICK_TAP_MAX_MS = 400L
        private const val PALM_RECENTER_RING_START_MS = 350L
        private const val PALM_RECENTER_HOLD_MS = 1500L
        private const val THUMB_PREVIEW_THRESHOLD = 0.16f
        private const val THUMB_SWIPE_THRESHOLD = 0.36f
        private const val OPEN_PALM_HOLD_MS = 450L
        private const val FIST_HOLD_MS = 320L
        private const val AUTO_SLEEP_IDLE_MS = 6000L
    }
}
