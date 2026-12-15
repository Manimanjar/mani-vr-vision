package com.manivr.vision.engine

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.os.Handler
import android.os.HandlerThread
import android.util.Range
import android.util.Size
import android.view.Surface
import androidx.core.content.ContextCompat
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

class PassthroughController(private val context: Context) {

    private val cameraManager =
        context.getSystemService(Context.CAMERA_SERVICE) as CameraManager

    private val lock = Any()
    private var thread: HandlerThread? = null
    private var handler: Handler? = null

    private var cameraDevice: CameraDevice? = null
    private var captureSession: CameraCaptureSession? = null
    private var previewSurface: Surface? = null
    private var targetSurfaceTexture: SurfaceTexture? = null
    private var selectedSize: Size = Size(1280, 720)

    @Volatile
    var sensorOrientationDeg: Int = 90
        private set

    @Volatile
    var displayRotation: Int = Surface.ROTATION_90

    @Volatile
    var dimmerAlpha: Float = 0.85f
        set(value) {
            field = value.coerceIn(0f, 1f)
        }

    @Volatile
    private var activeDesired: Boolean = false
    private val opening = AtomicBoolean(false)
    private var autoSleepRunnable: Runnable? = null

    fun setVisibilityAndPower(alpha: Float, shouldKeepAwake: Boolean, autoSleepDelayMs: Long = 1200L) {
        dimmerAlpha = alpha.coerceIn(0f, 1f)
        synchronized(lock) {
            ensureThreadLocked()
            val h = handler
            autoSleepRunnable?.let { h?.removeCallbacks(it) }
            autoSleepRunnable = null
            if (shouldKeepAwake && dimmerAlpha > 0.005f) {
                activeDesired = true
                if (targetSurfaceTexture != null && cameraDevice == null) {
                    openCameraLocked()
                }
            } else if (!shouldKeepAwake || dimmerAlpha <= 0.005f) {
                if (!shouldKeepAwake) {
                    activeDesired = false
                    closeCameraLocked()
                } else {
                    val r = Runnable {
                        synchronized(lock) {
                            if (dimmerAlpha <= 0.005f) {
                                activeDesired = false
                                closeCameraLocked()
                            }
                        }
                    }
                    autoSleepRunnable = r
                    h?.postDelayed(r, autoSleepDelayMs)
                }
            }
        }
    }

    val aspectRatio: Float
        get() {
            val w = selectedSize.width.toFloat().coerceAtLeast(1f)
            val h = selectedSize.height.toFloat().coerceAtLeast(1f)
            return maxOf(w, h) / minOf(w, h)
        }

    fun attachSurfaceTexture(surfaceTexture: SurfaceTexture) {
        synchronized(lock) {
            targetSurfaceTexture = surfaceTexture
            if (activeDesired && cameraDevice == null) {
                openCameraLocked()
            }
        }
    }

    fun resume() {
        synchronized(lock) {
            activeDesired = true
            ensureThreadLocked()
            autoSleepRunnable?.let { handler?.removeCallbacks(it) }
            autoSleepRunnable = null
            if (targetSurfaceTexture != null && cameraDevice == null) {
                openCameraLocked()
            }
        }
    }

    fun pause() {
        synchronized(lock) {
            activeDesired = false
            autoSleepRunnable?.let { handler?.removeCallbacks(it) }
            autoSleepRunnable = null
            closeCameraLocked()
        }
    }

    fun release() {
        synchronized(lock) {
            activeDesired = false
            autoSleepRunnable?.let { handler?.removeCallbacks(it) }
            autoSleepRunnable = null
            closeCameraLocked()
            targetSurfaceTexture = null
            thread?.quitSafely()
            thread = null
            handler = null
        }
    }

    private fun ensureThreadLocked() {
        if (thread == null) {
            thread = HandlerThread("PassthroughCamera").apply { start() }
            handler = Handler(thread!!.looper)
        }
    }

    @SuppressLint("MissingPermission")
    private fun openCameraLocked() {
        if (opening.get()) return
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA)
            != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        val st = targetSurfaceTexture ?: return
        val cameraId = selectWidestBackCameraId() ?: return
        val chars = cameraManager.getCameraCharacteristics(cameraId)
        sensorOrientationDeg = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
        selectedSize = selectBestSize(chars, 1280, 720)
        st.setDefaultBufferSize(selectedSize.width, selectedSize.height)

        val fpsRange = selectTargetFpsRange(chars)
        opening.set(true)

        try {
            cameraManager.openCamera(
                cameraId,
                object : CameraDevice.StateCallback() {
                    override fun onOpened(camera: CameraDevice) {
                        synchronized(lock) {
                            opening.set(false)
                            if (!activeDesired) {
                                camera.close()
                                return
                            }
                            cameraDevice = camera
                            startCaptureSessionLocked(camera, st, fpsRange)
                        }
                    }

                    override fun onDisconnected(camera: CameraDevice) {
                        synchronized(lock) {
                            opening.set(false)
                            camera.close()
                            if (cameraDevice === camera) cameraDevice = null
                        }
                    }

                    override fun onError(camera: CameraDevice, error: Int) {
                        synchronized(lock) {
                            opening.set(false)
                            camera.close()
                            if (cameraDevice === camera) cameraDevice = null
                        }
                    }
                },
                handler
            )
        } catch (_: Exception) {
            opening.set(false)
        }
    }

    @Suppress("DEPRECATION")
    private fun startCaptureSessionLocked(
        camera: CameraDevice,
        surfaceTexture: SurfaceTexture,
        fpsRange: Range<Int>?
    ) {
        previewSurface?.release()
        val surface = Surface(surfaceTexture)
        previewSurface = surface

        try {
            camera.createCaptureSession(
                listOf(surface),
                object : CameraCaptureSession.StateCallback() {
                    override fun onConfigured(session: CameraCaptureSession) {
                        synchronized(lock) {
                            if (!activeDesired || cameraDevice !== camera) {
                                session.close()
                                return
                            }
                            captureSession = session
                            try {
                                val builder =
                                    camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW)
                                builder.addTarget(surface)
                                builder.set(
                                    CaptureRequest.CONTROL_AF_MODE,
                                    CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO
                                )
                                if (fpsRange != null) {
                                    builder.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, fpsRange)
                                }
                                session.setRepeatingRequest(builder.build(), null, handler)
                            } catch (_: Exception) {
                                // Session closed concurrently
                            }
                        }
                    }

                    override fun onConfigureFailed(session: CameraCaptureSession) {
                        session.close()
                    }
                },
                handler
            )
        } catch (_: Exception) {
            closeCameraLocked()
        }
    }

    private fun closeCameraLocked() {
        opening.set(false)
        try {
            captureSession?.stopRepeating()
        } catch (_: Exception) {
        }
        try {
            captureSession?.close()
        } catch (_: Exception) {
        }
        captureSession = null

        try {
            cameraDevice?.close()
        } catch (_: Exception) {
        }
        cameraDevice = null

        previewSurface?.release()
        previewSurface = null
    }

    private fun selectWidestBackCameraId(): String? {
        var bestId: String? = null
        var minFocal = Float.MAX_VALUE
        var fallbackBackId: String? = null

        for (id in cameraManager.cameraIdList) {
            val chars = cameraManager.getCameraCharacteristics(id)
            val facing = chars.get(CameraCharacteristics.LENS_FACING) ?: continue
            if (facing != CameraCharacteristics.LENS_FACING_BACK) continue

            if (fallbackBackId == null) fallbackBackId = id
            val focalLengths = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)
            val smallestFocal = focalLengths?.minOrNull() ?: continue
            if (smallestFocal < minFocal) {
                minFocal = smallestFocal
                bestId = id
            }
        }
        return bestId ?: fallbackBackId
    }

    private fun selectBestSize(
        chars: CameraCharacteristics,
        targetW: Int,
        targetH: Int
    ): Size {
        val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            ?: return Size(targetW, targetH)
        val sizes = map.getOutputSizes(SurfaceTexture::class.java)
            ?: return Size(targetW, targetH)

        return sizes.minByOrNull { size ->
            val dw = abs(size.width - targetW)
            val dh = abs(size.height - targetH)
            dw * dw + dh * dh
        } ?: Size(targetW, targetH)
    }

    private fun selectTargetFpsRange(chars: CameraCharacteristics): Range<Int>? {
        val ranges = chars.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
            ?: return null
        return ranges
            .filter { it.upper <= 30 && it.upper >= 24 }
            .minByOrNull { abs(30 - it.upper) * 10 + (it.upper - it.lower) }
            ?: ranges.firstOrNull { it.upper >= 30 }
    }
}
