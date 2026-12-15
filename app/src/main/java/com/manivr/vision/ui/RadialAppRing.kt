package com.manivr.vision.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.opengl.GLES30
import android.opengl.GLUtils
import android.opengl.Matrix
import com.manivr.vision.engine.GlMesh
import com.manivr.vision.engine.GlMeshes
import com.manivr.vision.engine.GlShaders
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

class RadialAppRing {

    enum class RingAction(val label: String, val icon: String) {
        CINEMA("Cinema", "🎬"),
        YOUTUBE("YouTube", "▶"),
        BROWSER("Browser", "🌐"),
        APPS("Apps", "⊞"),
        AIR_DRAW("Air Draw", "✏"),
        OBJECTS_3D("3D Objects", "◈"),
        POP_GAME("Pop Game", "◎"),
        SPACE_ROOM("Space/Room", "✦"),
        WEATHER("Weather", "⛅"),
        CLOCK("Clock", "🕒"),
        STICKY_NOTES("Notes", "📝"),
        UTILITIES("Calc/Timer", "🧮"),
        RECORD("Record", "⏺"),
        SNAPSHOT("Snapshot", "📷"),
        THEATER_MODE("Theater", "🎭"),
        QUICK_PEEK("Quick Peek", "👁"),
        GUIDE("Guide", "?"),
        SETTINGS("Settings", "⚙"),
        CLOSE_CENTER("Close", "✕")
    }

    private val lock = Any()

    @Volatile
    var visible: Boolean = false
        private set

    @Volatile
    var hoveredIndex: Int = HOVER_NONE // -2 = none, -1 = center close, 0..14 = outer actions

    @Volatile
    var dwellProgress: Float = 0f

    private val anchorWorldPos = floatArrayOf(0f, -0.1f, -1.25f)
    private val targetWorldPos = floatArrayOf(0f, -0.1f, -1.25f)
    private var lastHandSeenMs: Long = 0L

    private var shader: GlShaders.RadialRingShader? = null
    private var quadMesh: GlMesh? = null
    private var textureId: Int = 0

    private val modelMatrix = FloatArray(16)
    private val tempMatrix = FloatArray(16)
    private val mvpMatrix = FloatArray(16)

    private val outerActions = RingAction.entries.filter { it != RingAction.CLOSE_CENTER }

    fun initGl() {
        shader = GlShaders.RadialRingShader()
        quadMesh = GlMeshes.createFlatQuadMesh(widthM = RING_DIAMETER_M, heightM = RING_DIAMETER_M)
        textureId = uploadRingAtlasTexture()
    }

    fun releaseGl() {
        shader?.release(); shader = null
        quadMesh?.release(); quadMesh = null
        if (textureId != 0) {
            GLES30.glDeleteTextures(1, intArrayOf(textureId), 0)
            textureId = 0
        }
    }

    fun showOrTrackPalmWorld(wx: Float, wy: Float, wz: Float) {
        synchronized(lock) {
            val now = System.currentTimeMillis()
            lastHandSeenMs = now
            targetWorldPos[0] = wx
            targetWorldPos[1] = wy
            targetWorldPos[2] = wz
            if (!visible) {
                anchorWorldPos[0] = wx
                anchorWorldPos[1] = wy
                anchorWorldPos[2] = wz
                hoveredIndex = HOVER_NONE
                dwellProgress = 0f
                visible = true
            } else {
                // Smoothly track palm position when open palm is held steady
                val lerp = 0.16f
                anchorWorldPos[0] += (wx - anchorWorldPos[0]) * lerp
                anchorWorldPos[1] += (wy - anchorWorldPos[1]) * lerp
                anchorWorldPos[2] += (wz - anchorWorldPos[2]) * lerp
            }
        }
    }

    fun notifyHandPresent() {
        synchronized(lock) {
            lastHandSeenMs = System.currentTimeMillis()
        }
    }

    fun hide() {
        synchronized(lock) {
            visible = false
            hoveredIndex = HOVER_NONE
            dwellProgress = 0f
        }
    }

    fun updateAutoHide() {
        synchronized(lock) {
            if (visible && System.currentTimeMillis() - lastHandSeenMs >= AUTO_HIDE_MS) {
                visible = false
                hoveredIndex = HOVER_NONE
                dwellProgress = 0f
            }
        }
    }

    /**
     * Intersects a world-space ray from origin (0,0,0) with the 3D billboard ring.
     * Returns hovered index: -1 (center X), 0..14 (outer action), or HOVER_NONE (-2).
     */
    fun intersectRay(rayDir: FloatArray): Int {
        val ax: Float
        val ay: Float
        val az: Float
        synchronized(lock) {
            if (!visible) return HOVER_NONE
            ax = anchorWorldPos[0]
            ay = anchorWorldPos[1]
            az = anchorWorldPos[2]
        }

        val dist = sqrt(ax * ax + ay * ay + az * az).coerceAtLeast(0.3f)
        // Normal points from anchor back toward origin (0,0,0)
        val nx = -ax / dist
        val ny = -ay / dist
        val nz = -az / dist

        val denom = rayDir[0] * nx + rayDir[1] * ny + rayDir[2] * nz
        if (kotlin.math.abs(denom) < 1e-4f) return HOVER_NONE
        val t = (ax * nx + ay * ny + az * nz) / denom
        if (t <= 0.1f) return HOVER_NONE

        val hx = rayDir[0] * t - ax
        val hy = rayDir[1] * t - ay
        val hz = rayDir[2] * t - az

        // Local right = normalize(cross(worldUp(0,1,0), normal))
        var rx = nz
        var ry = 0f
        var rz = -nx
        val rLen = sqrt(rx * rx + rz * rz).coerceAtLeast(1e-5f)
        rx /= rLen
        rz /= rLen

        // Local up = cross(normal, right)
        val ux = ny * rz - nz * ry
        val uy = nz * rx - nx * rz
        val uz = nx * ry - ny * rx

        val lx = hx * rx + hy * ry + hz * rz
        val ly = hx * ux + hy * uy + hz * uz

        val halfR = RING_DIAMETER_M * 0.5f
        val normR = sqrt(lx * lx + ly * ly) / halfR
        if (normR > 0.98f) return HOVER_NONE
        if (normR < 0.25f) return HOVER_CENTER_CLOSE

        var ang = atan2(ly.toDouble(), lx.toDouble()).toFloat()
        if (ang < 0f) ang += (2.0 * PI).toFloat()
        val sectorSpan = (2.0 * PI).toFloat() / outerActions.size
        val sector = (ang / sectorSpan).toInt().coerceIn(0, outerActions.size - 1)
        return sector
    }

    fun actionForIndex(index: Int): RingAction? = when {
        index == HOVER_CENTER_CLOSE -> RingAction.CLOSE_CENTER
        index in outerActions.indices -> outerActions[index]
        else -> null
    }

    fun render(eyeViewMatrix: FloatArray, projMatrix: FloatArray) {
        updateAutoHide()
        val ax: Float
        val ay: Float
        val az: Float
        synchronized(lock) {
            if (!visible) return
            ax = anchorWorldPos[0]
            ay = anchorWorldPos[1]
            az = anchorWorldPos[2]
        }

        val s = shader ?: return
        val mesh = quadMesh ?: return
        if (textureId == 0) return

        // Billboard rotation facing origin (0, 0, 0)
        val dist = sqrt(ax * ax + ay * ay + az * az).coerceAtLeast(0.3f)
        val yawRad = atan2(-ax.toDouble(), -az.toDouble())
        val yawDeg = Math.toDegrees(yawRad).toFloat()
        val pitchDeg = Math.toDegrees(kotlin.math.asin((ay / dist).coerceIn(-0.95f, 0.95f).toDouble())).toFloat()

        Matrix.setIdentityM(modelMatrix, 0)
        Matrix.translateM(modelMatrix, 0, ax, ay, az)
        Matrix.rotateM(modelMatrix, 0, yawDeg, 0f, 1f, 0f)
        Matrix.rotateM(modelMatrix, 0, pitchDeg, 1f, 0f, 0f)

        Matrix.multiplyMM(tempMatrix, 0, eyeViewMatrix, 0, modelMatrix, 0)
        Matrix.multiplyMM(mvpMatrix, 0, projMatrix, 0, tempMatrix, 0)

        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)

        GLES30.glUseProgram(s.program)
        GLES30.glUniformMatrix4fv(s.uMvpMatrix, 1, false, mvpMatrix, 0)
        GLES30.glUniform1i(s.uHoveredIndex, hoveredIndex)
        GLES30.glUniform1i(s.uItemCount, outerActions.size)
        GLES30.glUniform1f(s.uDwellProgress, dwellProgress)
        GLES30.glUniform1f(s.uAlpha, 0.96f)

        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, textureId)
        GLES30.glUniform1i(s.uTexture, 0)
        mesh.draw()

        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        GLES30.glDisable(GLES30.GL_BLEND)
    }

    private fun uploadRingAtlasTexture(): Int {
        val size = 1024
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(Color.TRANSPARENT)

        val cx = size * 0.5f
        val cy = size * 0.5f
        val outerR = size * 0.48f
        val innerR = size * 0.135f
        val count = outerActions.size
        val spanDeg = 360f / count

        val sectorBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(220, 14, 21, 36)
            style = Paint.Style.FILL
        }
        val ringStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(170, 88, 200, 255)
            style = Paint.Style.STROKE
            strokeWidth = 3.5f
        }
        val dividerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(120, 94, 224, 255)
            strokeWidth = 2.5f
        }
        val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 36f
            textAlign = Paint.Align.CENTER
        }
        val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(225, 242, 255)
            textSize = 21f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            textAlign = Paint.Align.CENTER
        }

        // Draw outer dark-glass disc
        canvas.drawCircle(cx, cy, outerR, sectorBgPaint)
        canvas.drawCircle(cx, cy, outerR, ringStrokePaint)
        canvas.drawCircle(cx, cy, innerR, ringStrokePaint)

        // Note: GL texture v=1-y maps top of bitmap to +Y (ly > 0) and right of bitmap to +X (lx > 0).
        // Android Canvas y grows downward, so angle in Canvas for GL (lx, ly) has y negated:
        // Sector i spans GL angles [i*span .. (i+1)*span], which in Canvas is [-((i+1)*span) .. -(i*span)].
        for (i in 0 until count) {
            val glStartDeg = i * spanDeg
            val glMidDeg = (i + 0.5f) * spanDeg
            val glRad = Math.toRadians(glStartDeg.toDouble())
            val x1 = cx + (innerR * cos(glRad)).toFloat()
            val y1 = cy - (innerR * sin(glRad)).toFloat()
            val x2 = cx + (outerR * cos(glRad)).toFloat()
            val y2 = cy - (outerR * sin(glRad)).toFloat()
            canvas.drawLine(x1, y1, x2, y2, dividerPaint)

            val midRad = Math.toRadians(glMidDeg.toDouble())
            val iconR = (innerR + outerR) * 0.53f
            val ix = cx + (iconR * cos(midRad)).toFloat()
            val iy = cy - (iconR * sin(midRad)).toFloat()

            val item = outerActions[i]
            canvas.drawText(item.icon, ix, iy - 6f, iconPaint)
            canvas.drawText(item.label, ix, iy + 24f, labelPaint)
        }

        // Center Close (X) disc
        val closeFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(235, 130, 32, 46)
            style = Paint.Style.FILL
        }
        val closeRect = RectF(cx - innerR, cy - innerR, cx + innerR, cy + innerR)
        canvas.drawOval(closeRect, closeFill)
        canvas.drawOval(closeRect, ringStrokePaint)
        val closeText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 48f
            typeface = Typeface.DEFAULT_BOLD
            textAlign = Paint.Align.CENTER
        }
        canvas.drawText("✕", cx, cy + 16f, closeText)

        val texIds = IntArray(1)
        GLES30.glGenTextures(1, texIds, 0)
        val tid = texIds[0]
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tid)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, bmp, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        bmp.recycle()
        return tid
    }

    companion object {
        const val HOVER_NONE = -2
        const val HOVER_CENTER_CLOSE = -1
        private const val RING_DIAMETER_M = 0.88f
        private const val AUTO_HIDE_MS = 3500L
    }
}
