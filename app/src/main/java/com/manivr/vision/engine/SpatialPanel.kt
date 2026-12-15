package com.manivr.vision.engine

import android.graphics.SurfaceTexture
import android.opengl.GLES30
import android.opengl.Matrix
import android.view.Surface
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

class SpatialPanel(
    val id: String,
    @Volatile var yawDeg: Float = 0f,
    @Volatile var pitchDeg: Float = 0f,
    @Volatile var distanceM: Float = 3.0f,
    @Volatile var widthM: Float = 3.2f,
    @Volatile var heightM: Float = 1.8f,
    @Volatile var curvatureDeg: Float = 0f,
    @Volatile var visible: Boolean = true,
    @Volatile var stereoMode: Int = GlShaders.ExternalOESVideoShader.STEREO_MONO,
    @Volatile var brightness: Float = 1.0f,
    @Volatile var borderHighlight: Float = 0.0f,
    @Volatile var isTransparent: Boolean = false,
    @Volatile var isLocked: Boolean = false,
    @Volatile var followHead: Boolean = false,
    @Volatile var opacity: Float = 1.0f,
    @Volatile var isResizing: Boolean = false,
    @Volatile var hoveredChrome: ChromeZone = ChromeZone.NONE
) {
    enum class ChromeZone {
        NONE,
        GRAB_BAR,
        CORNER_TL,
        CORNER_TR,
        CORNER_BL,
        CORNER_BR,
        ACTION_LOCK,
        ACTION_FOLLOW,
        ACTION_OPACITY,
        ACTION_THEATER,
        ACTION_LAYOUT,
        ACTION_CLOSE
    }

    val defaultYawDeg: Float = yawDeg
    val defaultPitchDeg: Float = pitchDeg
    val defaultDistanceM: Float = distanceM
    val defaultWidthM: Float = widthM
    val defaultHeightM: Float = heightM
    val defaultCurvatureDeg: Float = curvatureDeg
    val defaultVisible: Boolean = visible

    fun resizeBy(factor: Float) {
        val f = factor.coerceIn(0.5f, 1.8f)
        val aspect = if (heightM > 0.01f) widthM / heightM else 16f / 9f
        val newW = (widthM * f).coerceIn(0.45f, 4.2f)
        widthM = newW
        heightM = (newW / aspect).coerceIn(0.24f, 2.8f)
    }

    fun resetToDefaults() {
        yawDeg = defaultYawDeg
        pitchDeg = defaultPitchDeg
        distanceM = defaultDistanceM
        widthM = defaultWidthM
        heightM = defaultHeightM
        curvatureDeg = defaultCurvatureDeg
        visible = defaultVisible
        isLocked = false
        followHead = false
        opacity = 1.0f
        isResizing = false
        hoveredChrome = ChromeZone.NONE
    }
    var oesTextureId: Int = 0
        private set
    var surfaceTexture: SurfaceTexture? = null
        private set
    var surface: Surface? = null
        private set

    val frameAvailable = AtomicBoolean(false)
    val texMatrix = FloatArray(16).apply { Matrix.setIdentityM(this, 0) }

    private var mesh: GlMesh? = null
    private var builtWidth = -1f
    private var builtHeight = -1f
    private var builtCurvature = -1f
    private var builtFlatUnit = false

    private val modelMatrix = FloatArray(16)
    private val invModelMatrix = FloatArray(16)
    private val localOrigin = FloatArray(4)
    private val localDir = FloatArray(4)
    private val tmpOrigin4 = FloatArray(4)
    private val tmpDir4 = FloatArray(4)

    fun resetGlStateOnContextLost() {
        mesh = null
        builtWidth = -1f
        builtHeight = -1f
        builtCurvature = -1f
        builtFlatUnit = false
        oesTextureId = 0
        frameAvailable.set(false)
        surface?.release()
        surface = null
        surfaceTexture?.release()
        surfaceTexture = null
    }

    fun initGl(bufferWidth: Int = 1920, bufferHeight: Int = 1080) {
        if (oesTextureId != 0) return
        oesTextureId = GlShaders.createExternalOesTexture()
        val st = SurfaceTexture(oesTextureId).apply {
            setDefaultBufferSize(bufferWidth, bufferHeight)
            setOnFrameAvailableListener { frameAvailable.set(true) }
        }
        surfaceTexture = st
        surface = Surface(st)
        rebuildMeshIfNeeded()
    }

    fun updateTextureOnGlThread() {
        val st = surfaceTexture ?: return
        if (frameAvailable.compareAndSet(true, false)) {
            st.updateTexImage()
            st.getTransformMatrix(texMatrix)
        }
    }

    fun getOrUpdateMesh(): GlMesh {
        rebuildMeshIfNeeded()
        return mesh!!
    }

    private fun rebuildMeshIfNeeded() {
        val w = widthM
        val h = heightM
        val c = curvatureDeg
        if (c <= 1f) {
            if (mesh != null && builtFlatUnit) return
            mesh?.release()
            mesh = GlMeshes.createFlatQuadMesh(widthM = 1.0f, heightM = 1.0f)
            builtWidth = 1.0f
            builtHeight = 1.0f
            builtCurvature = 0f
            builtFlatUnit = true
            return
        }
        if (mesh != null && !builtFlatUnit) {
            if (isResizing || (w == builtWidth && h == builtHeight && c == builtCurvature)) {
                return
            }
        }
        mesh?.release()
        mesh = GlMeshes.createCurvedCylinderMesh(arcAngleDeg = c, widthM = w, heightM = h)
        builtWidth = w
        builtHeight = h
        builtCurvature = c
        builtFlatUnit = false
    }

    fun computeModelMatrix(outMatrix: FloatArray) {
        Matrix.setIdentityM(outMatrix, 0)
        Matrix.rotateM(outMatrix, 0, -yawDeg, 0f, 1f, 0f)
        Matrix.rotateM(outMatrix, 0, pitchDeg, 1f, 0f, 0f)
        Matrix.translateM(outMatrix, 0, 0f, 0f, -distanceM)
    }

    fun computeRenderMatrix(outMatrix: FloatArray) {
        computeModelMatrix(outMatrix)
        if (curvatureDeg <= 1f) {
            Matrix.scaleM(outMatrix, 0, widthM, heightM, 1f)
        } else if (isResizing && builtWidth > 0.05f && builtHeight > 0.05f) {
            Matrix.scaleM(outMatrix, 0, widthM / builtWidth, heightM / builtHeight, 1f)
        }
    }

    fun localArcTo3D(arcX: Float, y: Float, out3: FloatArray) {
        if (curvatureDeg <= 1f) {
            out3[0] = arcX
            out3[1] = y
            out3[2] = 0f
            return
        }
        val arcRad = Math.toRadians(curvatureDeg.toDouble()).toFloat().coerceAtLeast(0.05f)
        val radius = widthM / arcRad
        val theta = (arcX / radius).coerceIn(-1.4f, 1.4f)
        out3[0] = radius * sin(theta)
        out3[1] = y
        out3[2] = radius * (1f - cos(theta))
    }

    fun actionStripMetrics(outMetrics: FloatArray) {
        // [0] = btnW, [1] = gap, [2] = startX (center of btn 0), [3] = centerY
        val btnW = minOf(0.125f, (widthM * 0.90f) / 6.8f).coerceAtLeast(0.075f)
        val gap = btnW * 0.16f
        val totalSpan = 6f * btnW + 5f * gap
        outMetrics[0] = btnW
        outMetrics[1] = gap
        outMetrics[2] = -totalSpan * 0.5f + btnW * 0.5f
        outMetrics[3] = heightM * 0.5f + 0.078f
    }

    fun projectRayToLocalArcXY(rayOrigin: FloatArray, rayDir: FloatArray, outXy: FloatArray): Boolean {
        computeModelMatrix(modelMatrix)
        if (!Matrix.invertM(invModelMatrix, 0, modelMatrix, 0)) return false

        tmpOrigin4[0] = rayOrigin[0]
        tmpOrigin4[1] = rayOrigin[1]
        tmpOrigin4[2] = rayOrigin[2]
        tmpOrigin4[3] = 1f
        tmpDir4[0] = rayDir[0]
        tmpDir4[1] = rayDir[1]
        tmpDir4[2] = rayDir[2]
        tmpDir4[3] = 0f

        Matrix.multiplyMV(localOrigin, 0, invModelMatrix, 0, tmpOrigin4, 0)
        Matrix.multiplyMV(localDir, 0, invModelMatrix, 0, tmpDir4, 0)

        val ox = localOrigin[0]
        val oy = localOrigin[1]
        val oz = localOrigin[2]
        val dx = localDir[0]
        val dy = localDir[1]
        val dz = localDir[2]

        if (curvatureDeg <= 1f) {
            if (abs(dz) < 1e-5f) return false
            val t = -oz / dz
            if (t <= 0.05f) return false
            outXy[0] = ox + t * dx
            outXy[1] = oy + t * dy
            return true
        }

        val arcRad = Math.toRadians(curvatureDeg.toDouble()).toFloat().coerceAtLeast(0.05f)
        val radius = widthM / arcRad
        val cz = oz - radius
        val a = dx * dx + dz * dz
        if (a < 1e-6f) return false
        val b = 2f * (ox * dx + cz * dz)
        val c = ox * ox + cz * cz - radius * radius
        val disc = b * b - 4f * a * c
        if (disc >= 0f) {
            val sqrtDisc = sqrt(disc)
            val t1 = (-b - sqrtDisc) / (2f * a)
            val t2 = (-b + sqrtDisc) / (2f * a)
            val t = if (t2 > 0.05f) t2 else t1
            if (t > 0.05f) {
                val hx = ox + t * dx
                val hy = oy + t * dy
                val hz = oz + t * dz
                val theta = atan2(hx, radius - hz)
                outXy[0] = theta * radius
                outXy[1] = hy
                return true
            }
        }
        // Fallback to z=0 plane for far corners outside cylinder radius
        if (abs(dz) < 1e-5f) return false
        val tPlane = -oz / dz
        if (tPlane <= 0.05f) return false
        outXy[0] = ox + tPlane * dx
        outXy[1] = oy + tPlane * dy
        return true
    }

    fun intersectChromeRay(
        rayOrigin: FloatArray,
        rayDir: FloatArray,
        xyScratch: FloatArray = FloatArray(2)
    ): ChromeZone {
        if (!visible) return ChromeZone.NONE
        if (!projectRayToLocalArcXY(rayOrigin, rayDir, xyScratch)) return ChromeZone.NONE
        val hx = xyScratch[0]
        val hy = xyScratch[1]
        val halfW = widthM * 0.5f
        val halfH = heightM * 0.5f

        // 1. Bottom grab bar
        val barHalfW = minOf(halfW * 0.70f, 0.36f).coerceAtLeast(0.15f)
        if (hy in (-halfH - 0.145f)..(-halfH - 0.015f) && abs(hx) <= barHalfW + 0.03f) {
            return ChromeZone.GRAB_BAR
        }

        // 2. Top action strip (6 buttons)
        val metrics = FloatArray(4)
        actionStripMetrics(metrics)
        val btnW = metrics[0]
        val gap = metrics[1]
        val startX = metrics[2]
        val centerY = metrics[3]
        val btnHalfH = 0.058f
        if (abs(hy - centerY) <= btnHalfH) {
            val step = btnW + gap
            for (i in 0 until 6) {
                val cx = startX + i * step
                if (abs(hx - cx) <= btnW * 0.55f) {
                    return when (i) {
                        0 -> ChromeZone.ACTION_LOCK
                        1 -> ChromeZone.ACTION_FOLLOW
                        2 -> ChromeZone.ACTION_OPACITY
                        3 -> ChromeZone.ACTION_THEATER
                        4 -> ChromeZone.ACTION_LAYOUT
                        else -> ChromeZone.ACTION_CLOSE
                    }
                }
            }
        }

        // 3. 4 corner resize handles (slightly outside corners so inner panel buttons remain unobstructed)
        val outerPad = 0.125f
        val innerPad = 0.045f
        val nearLeft = hx in (-halfW - outerPad)..(-halfW + innerPad)
        val nearRight = hx in (halfW - innerPad)..(halfW + outerPad)
        val nearTop = hy in (halfH - innerPad)..(halfH + outerPad)
        val nearBottom = hy in (-halfH - outerPad)..(-halfH + innerPad)

        if (nearLeft && nearTop) return ChromeZone.CORNER_TL
        if (nearRight && nearTop) return ChromeZone.CORNER_TR
        if (nearLeft && nearBottom) return ChromeZone.CORNER_BL
        if (nearRight && nearBottom) return ChromeZone.CORNER_BR

        return ChromeZone.NONE
    }

    /**
     * Intersects a world-space ray (rayOrigin, rayDir) against this panel.
     * Returns true and writes normalized [u, v] in [0..1, 0..1] into [outUv] if hit.
     */
    fun intersectRay(rayOrigin: FloatArray, rayDir: FloatArray, outUv: FloatArray): Boolean {
        if (!visible) return false
        computeModelMatrix(modelMatrix)
        if (!Matrix.invertM(invModelMatrix, 0, modelMatrix, 0)) return false

        tmpOrigin4[0] = rayOrigin[0]
        tmpOrigin4[1] = rayOrigin[1]
        tmpOrigin4[2] = rayOrigin[2]
        tmpOrigin4[3] = 1f
        tmpDir4[0] = rayDir[0]
        tmpDir4[1] = rayDir[1]
        tmpDir4[2] = rayDir[2]
        tmpDir4[3] = 0f

        Matrix.multiplyMV(localOrigin, 0, invModelMatrix, 0, tmpOrigin4, 0)
        Matrix.multiplyMV(localDir, 0, invModelMatrix, 0, tmpDir4, 0)

        val ox = localOrigin[0]
        val oy = localOrigin[1]
        val oz = localOrigin[2]
        val dx = localDir[0]
        val dy = localDir[1]
        val dz = localDir[2]

        val halfH = heightM * 0.5f

        if (curvatureDeg <= 1f) {
            if (abs(dz) < 1e-5f) return false
            val t = -oz / dz
            if (t <= 0.05f) return false
            val hx = ox + t * dx
            val hy = oy + t * dy
            val halfW = widthM * 0.5f
            if (abs(hx) > halfW || abs(hy) > halfH) return false
            outUv[0] = (hx / widthM + 0.5f).coerceIn(0f, 1f)
            outUv[1] = (hy / heightM + 0.5f).coerceIn(0f, 1f)
            return true
        }

        // Ray vs cylinder centered at (0, y, R) with radius R: x^2 + (z - R)^2 = R^2
        val arcRad = Math.toRadians(curvatureDeg.toDouble()).toFloat().coerceAtLeast(0.05f)
        val radius = widthM / arcRad
        val cz = oz - radius

        val a = dx * dx + dz * dz
        if (a < 1e-6f) return false
        val b = 2f * (ox * dx + cz * dz)
        val c = ox * ox + cz * cz - radius * radius
        val disc = b * b - 4f * a * c
        if (disc < 0f) return false

        val sqrtDisc = sqrt(disc)
        val t1 = (-b - sqrtDisc) / (2f * a)
        val t2 = (-b + sqrtDisc) / (2f * a)

        // Check both intersections (concave inner surface is typically the farther positive root t2)
        val tFirst = if (t2 > t1) t2 else t1
        val tSecond = if (t2 > t1) t1 else t2
        val halfArc = arcRad * 0.5f
        for (pass in 0..1) {
            val t = if (pass == 0) tFirst else tSecond
            if (t <= 0.05f) continue
            val hx = ox + t * dx
            val hy = oy + t * dy
            val hz = oz + t * dz
            if (abs(hy) > halfH) continue
            val theta = atan2(hx, radius - hz)
            if (abs(theta) <= halfArc) {
                outUv[0] = (theta / arcRad + 0.5f).coerceIn(0f, 1f)
                outUv[1] = (hy / heightM + 0.5f).coerceIn(0f, 1f)
                return true
            }
        }
        return false
    }

    fun release() {
        mesh?.release()
        mesh = null
        surface?.release()
        surface = null
        surfaceTexture?.release()
        surfaceTexture = null
        if (oesTextureId != 0) {
            GLES30.glDeleteTextures(1, intArrayOf(oesTextureId), 0)
            oesTextureId = 0
        }
    }
}

object SpatialSnapper {

    enum class SnapSide {
        LEFT,
        RIGHT
    }

    /**
     * Snaps [secondary] cleanly adjacent to the left or right edge of [primary]
     * without overlapping, preserving matching pitch and viewing distance.
     */
    fun snapSecondaryPanel(
        primary: SpatialPanel,
        secondary: SpatialPanel,
        side: SnapSide,
        gapDeg: Float = 4.0f
    ) {
        secondary.distanceM = primary.distanceM
        secondary.pitchDeg = primary.pitchDeg

        val primaryHalfDeg = halfAngularWidthDeg(primary)
        val secondaryHalfDeg = halfAngularWidthDeg(secondary)
        val sign = if (side == SnapSide.RIGHT) 1f else -1f

        secondary.yawDeg = primary.yawDeg + sign * (primaryHalfDeg + secondaryHalfDeg + gapDeg)
    }

    private fun halfAngularWidthDeg(panel: SpatialPanel): Float {
        val halfSpanRad = atan2(panel.widthM * 0.5f, panel.distanceM.coerceAtLeast(0.5f))
        return (halfSpanRad * 180f / PI.toFloat()).coerceAtLeast(1f)
    }

    fun recommendedFovHeightM(fovDeg: Float, distanceM: Float, aspect: Float = 16f / 9f): Float {
        val halfFovRad = Math.toRadians((fovDeg * 0.5f).toDouble()).toFloat()
        val width = 2f * distanceM * tan(halfFovRad * 0.6f)
        return width / aspect
    }
}
