package com.manivr.vision.engine

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.view.Surface
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

class OrientationTracker(context: Context) : SensorEventListener {

    private val sensorManager =
        context.getSystemService(Context.SENSOR_SERVICE) as SensorManager

    private val rotationSensor: Sensor? =
        sensorManager.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)
            ?: sensorManager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)

    private val lock = Any()

    // Current raw head orientation in OpenGL world space (camera-to-world): [w, x, y, z]
    private val qHead = floatArrayOf(1f, 0f, 0f, 0f)
    // Reference offset applied on the left: qEffective = qRef * qHead
    private val qRef = floatArrayOf(1f, 0f, 0f, 0f)

    // Pre-allocated scratch buffers (never allocate in onSensorChanged or render loop)
    private val sensorQuat = FloatArray(4)
    private val qTempA = FloatArray(4)
    private val qTempB = FloatArray(4)
    private val qEffective = FloatArray(4)
    private val qView = FloatArray(4)

    @Volatile
    private var displayRotation: Int = Surface.ROTATION_90

    @Volatile
    private var hasFirstSample: Boolean = false

    @Volatile
    private var running: Boolean = false

    fun setDisplayRotation(rotation: Int) {
        displayRotation = rotation
    }

    fun start() {
        if (running || rotationSensor == null) return
        running = true
        hasFirstSample = false
        sensorManager.registerListener(this, rotationSensor, SensorManager.SENSOR_DELAY_FASTEST)
    }

    fun stop() {
        if (!running) return
        running = false
        sensorManager.unregisterListener(this)
    }

    override fun onSensorChanged(event: SensorEvent) {
        val type = event.sensor.type
        if (type != Sensor.TYPE_GAME_ROTATION_VECTOR && type != Sensor.TYPE_ROTATION_VECTOR) return

        SensorManager.getQuaternionFromVector(sensorQuat, event.values)
        normalizeQuat(sensorQuat)

        // Device-to-camera rotation for landscape orientation
        // ROTATION_90 (standard landscape): -90 deg around Z -> (c, 0, 0, -c)
        // ROTATION_270 (reverse landscape): +90 deg around Z -> (c, 0, 0, +c)
        val zSign = if (displayRotation == Surface.ROTATION_270) INV_SQRT2 else -INV_SQRT2
        // qTempA = qWorldFromDev * qDevFromCam
        mulQuat(
            sensorQuat[0], sensorQuat[1], sensorQuat[2], sensorQuat[3],
            INV_SQRT2, 0f, 0f, zSign,
            qTempA
        )

        // Android ENU -> OpenGL world (+Y up, -Z forward, +X right): -90 deg around X -> (c, -c, 0, 0)
        mulQuat(
            INV_SQRT2, -INV_SQRT2, 0f, 0f,
            qTempA[0], qTempA[1], qTempA[2], qTempA[3],
            qTempB
        )
        normalizeQuat(qTempB)

        synchronized(lock) {
            qHead[0] = qTempB[0]
            qHead[1] = qTempB[1]
            qHead[2] = qTempB[2]
            qHead[3] = qTempB[3]
            if (!hasFirstSample) {
                hasFirstSample = true
                recenterYawLocked()
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    fun recenterYaw() {
        synchronized(lock) {
            recenterYawLocked()
        }
    }

    fun recenterFullLyingDown() {
        synchronized(lock) {
            // Capture full pitch + yaw + roll into qRef = conjugate(qHead)
            // so current gaze (e.g. straight at ceiling) becomes identity forward (-Z)
            qRef[0] = qHead[0]
            qRef[1] = -qHead[1]
            qRef[2] = -qHead[2]
            qRef[3] = -qHead[3]
            normalizeQuat(qRef)
        }
    }

    fun resetHorizon() {
        synchronized(lock) {
            recenterYawLocked()
        }
    }

    private fun recenterYawLocked() {
        // Compute current world-space forward vector: qHead * (0, 0, -1) * conj(qHead)
        val w = qHead[0]
        val x = qHead[1]
        val y = qHead[2]
        val z = qHead[3]

        val fx = -2f * (x * z + w * y)
        val fz = -(1f - 2f * (x * x + y * y))

        val horizLenSq = fx * fx + fz * fz
        val yawRad = if (horizLenSq > 1e-4f) {
            atan2(-fx, -fz)
        } else {
            // Looking nearly straight up/down: derive yaw from device up vector projected onto XZ
            val ux = 2f * (x * y - w * z)
            val uz = 2f * (y * z + w * x)
            if (ux * ux + uz * uz > 1e-4f) atan2(-ux, -uz) else 0f
        }

        val halfYaw = -yawRad * 0.5f
        qRef[0] = cos(halfYaw)
        qRef[1] = 0f
        qRef[2] = sin(halfYaw)
        qRef[3] = 0f
    }

    /**
     * Writes a 4x4 column-major OpenGL view matrix (world-to-head) into [outMatrix].
     */
    fun getHeadMatrix(outMatrix: FloatArray) {
        synchronized(lock) {
            mulQuat(
                qRef[0], qRef[1], qRef[2], qRef[3],
                qHead[0], qHead[1], qHead[2], qHead[3],
                qEffective
            )
        }
        // View matrix is inverse of camera-to-world orientation -> conjugate(qEffective)
        qView[0] = qEffective[0]
        qView[1] = -qEffective[1]
        qView[2] = -qEffective[2]
        qView[3] = -qEffective[3]
        quatToColumnMajorMatrix(qView, outMatrix)
    }

    /**
     * Writes the unit forward gaze direction vector (x, y, z) in OpenGL world space into [outDir].
     */
    fun getForwardRay(outDir: FloatArray) {
        synchronized(lock) {
            mulQuat(
                qRef[0], qRef[1], qRef[2], qRef[3],
                qHead[0], qHead[1], qHead[2], qHead[3],
                qEffective
            )
        }
        val w = qEffective[0]
        val x = qEffective[1]
        val y = qEffective[2]
        val z = qEffective[3]

        val fx = -2f * (x * z + w * y)
        val fy = -2f * (y * z - w * x)
        val fz = -(1f - 2f * (x * x + y * y))
        val invLen = 1f / sqrt(fx * fx + fy * fy + fz * fz).coerceAtLeast(1e-6f)
        outDir[0] = fx * invLen
        outDir[1] = fy * invLen
        outDir[2] = fz * invLen
    }

    private fun mulQuat(
        aw: Float, ax: Float, ay: Float, az: Float,
        bw: Float, bx: Float, by: Float, bz: Float,
        out: FloatArray
    ) {
        out[0] = aw * bw - ax * bx - ay * by - az * bz
        out[1] = aw * bx + ax * bw + ay * bz - az * by
        out[2] = aw * by - ax * bz + ay * bw + az * bx
        out[3] = aw * bz + ax * by - ay * bx + az * bw
    }

    private fun normalizeQuat(q: FloatArray) {
        val norm = sqrt(q[0] * q[0] + q[1] * q[1] + q[2] * q[2] + q[3] * q[3])
        if (norm > 1e-6f) {
            val inv = 1f / norm
            q[0] *= inv
            q[1] *= inv
            q[2] *= inv
            q[3] *= inv
        } else {
            q[0] = 1f
            q[1] = 0f
            q[2] = 0f
            q[3] = 0f
        }
    }

    private fun quatToColumnMajorMatrix(q: FloatArray, m: FloatArray) {
        val w = q[0]
        val x = q[1]
        val y = q[2]
        val z = q[3]

        val xx = x * x
        val yy = y * y
        val zz = z * z
        val xy = x * y
        val xz = x * z
        val yz = y * z
        val wx = w * x
        val wy = w * y
        val wz = w * z

        m[0] = 1f - 2f * (yy + zz)
        m[1] = 2f * (xy + wz)
        m[2] = 2f * (xz - wy)
        m[3] = 0f

        m[4] = 2f * (xy - wz)
        m[5] = 1f - 2f * (xx + zz)
        m[6] = 2f * (yz + wx)
        m[7] = 0f

        m[8] = 2f * (xz + wy)
        m[9] = 2f * (yz - wx)
        m[10] = 1f - 2f * (xx + yy)
        m[11] = 0f

        m[12] = 0f
        m[13] = 0f
        m[14] = 0f
        m[15] = 1f
    }

    companion object {
        private const val INV_SQRT2 = 0.70710677f
    }
}
