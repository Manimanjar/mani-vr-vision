package com.manivr.vision.sandbox

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.opengl.GLES30
import android.opengl.Matrix
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import com.manivr.vision.engine.GlShaders
import com.manivr.vision.engine.SpatialPanel
import com.manivr.vision.engine.SpatialRenderer
import com.manivr.vision.engine.VrPrefs
import com.manivr.vision.ui.SpatialUiStyle
import com.manivr.vision.ui.VirtualPanelHost
import org.json.JSONArray
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

class AirDrawingSystem(
    private val context: Context,
    private val renderer: SpatialRenderer,
    private val vrPrefs: VrPrefs,
    private val onModeChanged: (Boolean) -> Unit
) {
    private data class Stroke3D(
        val r: Float,
        val g: Float,
        val b: Float,
        val panelId: String?, // null = Free-Space 3D; non-null = On-Panel UV coords
        val points: FloatArray // [x0,y0,z0, ...] for free-space OR [u0,v0,0f, ...] for on-panel
    )

    val toolbarPanel = SpatialPanel(
        id = TOOLBAR_PANEL_ID,
        yawDeg = 0f,
        pitchDeg = -14f,
        distanceM = 1.55f,
        widthM = 1.85f,
        heightM = 0.34f,
        curvatureDeg = 16f,
        visible = false,
        isTransparent = true
    )

    val toolbarHost: VirtualPanelHost

    private val lock = Any()
    private val strokes = ArrayList<Stroke3D>(MAX_STROKES)
    private val activePoints = ArrayList<Float>(512)
    private var activePanelId: String? = null
    private var isDrawing = false

    @Volatile
    var isDrawMode: Boolean = false
        private set

    @Volatile
    var isLineMode: Boolean = false
        private set

    @Volatile
    var keepDrawings: Boolean = vrPrefs.isKeepDrawingsEnabled()
        private set

    private var selectedColorIdx: Int = 0
    private var lineStartX = 0f
    private var lineStartY = 0f
    private var lineStartZ = 0f

    // Pre-allocated GL resources (zero allocations in onDrawFrame)
    private var ribbonShader: GlShaders.NeonRibbonShader? = null
    private var vaoId = 0
    private var vboId = 0
    private val vertScratch = FloatArray(MAX_RIBBON_FLOATS)
    private val vertBuffer: FloatBuffer = ByteBuffer
        .allocateDirect(MAX_RIBBON_FLOATS * 4)
        .order(ByteOrder.nativeOrder())
        .asFloatBuffer()
    private val panelModelMatrix = FloatArray(16)
    private val tempMatrix = FloatArray(16)
    private val mvpMatrix = FloatArray(16)
    private val hitUv = FloatArray(2)
    private val rayOriginZero = floatArrayOf(0f, 0f, 0f)

    private var modeBtn: Button? = null
    private var keepBtn: Button? = null
    private val colorBtns = ArrayList<Button>()

    init {
        renderer.addSecondaryPanel(toolbarPanel)
        toolbarHost = VirtualPanelHost(
            appContext = context,
            panel = toolbarPanel,
            virtualWidth = 1280,
            virtualHeight = 220,
            densityDpi = 200,
            transparentBackground = true
        ) { ctx, _ -> buildToolbarView(ctx) }
        restoreStrokesIfEnabled()
    }

    fun attachIfReady() {
        if (toolbarPanel.surface != null) {
            toolbarHost.attach()
        }
    }

    fun initGl() {
        ribbonShader = GlShaders.NeonRibbonShader()
        val vaos = IntArray(1)
        val vbos = IntArray(1)
        GLES30.glGenVertexArrays(1, vaos, 0)
        GLES30.glGenBuffers(1, vbos, 0)
        vaoId = vaos[0]
        vboId = vbos[0]

        GLES30.glBindVertexArray(vaoId)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vboId)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, MAX_RIBBON_FLOATS * 4, null, GLES30.GL_DYNAMIC_DRAW)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, 28, 0)
        GLES30.glEnableVertexAttribArray(1)
        GLES30.glVertexAttribPointer(1, 4, GLES30.GL_FLOAT, false, 28, 12)
        GLES30.glBindVertexArray(0)
    }

    fun releaseGl() {
        ribbonShader?.release(); ribbonShader = null
        if (vaoId != 0) GLES30.glDeleteVertexArrays(1, intArrayOf(vaoId), 0)
        if (vboId != 0) GLES30.glDeleteBuffers(1, intArrayOf(vboId), 0)
        vaoId = 0
        vboId = 0
    }

    fun enterDrawMode(forwardDir: FloatArray? = null) {
        isDrawMode = true
        if (forwardDir != null) {
            val yaw = Math.toDegrees(kotlin.math.atan2(forwardDir[0].toDouble(), -forwardDir[2].toDouble())).toFloat()
            val pitch = Math.toDegrees(kotlin.math.asin(forwardDir[1].coerceIn(-0.95f, 0.95f).toDouble())).toFloat()
            toolbarPanel.yawDeg = yaw
            toolbarPanel.pitchDeg = (pitch - 16f).coerceIn(-65f, 45f)
        }
        toolbarPanel.visible = true
        attachIfReady()
        onModeChanged(true)
    }

    fun exitDrawMode() {
        synchronized(lock) {
            isDrawing = false
            activePoints.clear()
            activePanelId = null
        }
        isDrawMode = false
        toolbarPanel.visible = false
        if (!keepDrawings) {
            synchronized(lock) { strokes.clear() }
        } else {
            persistStrokesIfEnabled()
        }
        onModeChanged(false)
    }

    fun toggleDrawMode(forwardDir: FloatArray? = null): Boolean {
        if (isDrawMode) exitDrawMode() else enterDrawMode(forwardDir)
        return isDrawMode
    }

    fun onStrokeStart(rayDir: FloatArray, palmSizeNorm: Float) {
        val hitPanel = findDrawablePanel(rayDir, hitUv)
        synchronized(lock) {
            isDrawing = true
            activePoints.clear()
            if (hitPanel != null) {
                activePanelId = hitPanel.id
                lineStartX = hitUv[0]
                lineStartY = hitUv[1]
                lineStartZ = 0f
                activePoints.add(hitUv[0]); activePoints.add(hitUv[1]); activePoints.add(0f)
            } else {
                activePanelId = null
                val depth = computeDrawDepth(palmSizeNorm)
                val px = rayDir[0] * depth
                val py = rayDir[1] * depth
                val pz = rayDir[2] * depth
                lineStartX = px; lineStartY = py; lineStartZ = pz
                activePoints.add(px); activePoints.add(py); activePoints.add(pz)
            }
        }
    }

    fun onStrokeMove(rayDir: FloatArray, palmSizeNorm: Float) {
        synchronized(lock) {
            if (!isDrawing) return
            val targetPanelId = activePanelId
            val px: Float
            val py: Float
            val pz: Float
            if (targetPanelId != null) {
                val p = renderer.getPanel(targetPanelId) ?: return
                if (!p.intersectRay(rayOriginZero, rayDir, hitUv)) return
                px = hitUv[0]; py = hitUv[1]; pz = 0f
            } else {
                val depth = computeDrawDepth(palmSizeNorm)
                px = rayDir[0] * depth
                py = rayDir[1] * depth
                pz = rayDir[2] * depth
            }

            if (isLineMode) {
                activePoints.clear()
                activePoints.add(lineStartX); activePoints.add(lineStartY); activePoints.add(lineStartZ)
                activePoints.add(px); activePoints.add(py); activePoints.add(pz)
                return
            }

            val n = activePoints.size
            if (n >= 3) {
                val dx = px - activePoints[n - 3]
                val dy = py - activePoints[n - 2]
                val dz = pz - activePoints[n - 1]
                val minSq = if (targetPanelId != null) 0.00008f else 0.00035f
                if (dx * dx + dy * dy + dz * dz >= minSq && n + 3 <= MAX_POINTS_PER_STROKE * 3) {
                    activePoints.add(px); activePoints.add(py); activePoints.add(pz)
                }
            }
        }
    }

    fun onStrokeEnd() {
        var added = false
        synchronized(lock) {
            if (!isDrawing) return
            isDrawing = false
            if (activePoints.size >= 6) {
                val rgb = NEON_RGB[selectedColorIdx]
                if (strokes.size >= MAX_STROKES) strokes.removeAt(0)
                strokes.add(
                    Stroke3D(
                        r = rgb[0],
                        g = rgb[1],
                        b = rgb[2],
                        panelId = activePanelId,
                        points = activePoints.toFloatArray()
                    )
                )
                added = true
            }
            activePoints.clear()
            activePanelId = null
        }
        if (added) persistStrokesIfEnabled()
    }

    fun undo() {
        synchronized(lock) {
            if (strokes.isNotEmpty()) {
                strokes.removeAt(strokes.size - 1)
            }
        }
        persistStrokesIfEnabled()
    }

    fun clearAll() {
        synchronized(lock) {
            strokes.clear()
            activePoints.clear()
            isDrawing = false
        }
        vrPrefs.clearAirDrawingsJson()
    }

    fun render(eyeViewMatrix: FloatArray, projMatrix: FloatArray) {
        val shader = ribbonShader ?: return
        if (vaoId == 0 || vboId == 0) return

        synchronized(lock) {
            if (strokes.isEmpty() && activePoints.size < 6) return

            GLES30.glEnable(GLES30.GL_BLEND)
            GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
            GLES30.glDepthMask(false)
            GLES30.glUseProgram(shader.program)
            GLES30.glUniform1f(shader.uGlowBoost, 1.25f)

            GLES30.glBindVertexArray(vaoId)
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vboId)

            // 1. Free-Space 3D strokes
            Matrix.multiplyMM(mvpMatrix, 0, projMatrix, 0, eyeViewMatrix, 0)
            GLES30.glUniformMatrix4fv(shader.uMvpMatrix, 1, false, mvpMatrix, 0)
            for (s in strokes) {
                if (s.panelId == null) {
                    drawRibbonPoints(s.points, s.points.size / 3, s.r, s.g, s.b, halfWidth = 0.011f)
                }
            }
            if (isDrawing && activePanelId == null && activePoints.size >= 6) {
                val rgb = NEON_RGB[selectedColorIdx]
                drawActiveRibbonPoints(rgb[0], rgb[1], rgb[2], panel = null, halfWidth = 0.011f)
            }

            // 2. On-Panel locked strokes (move/resize/hide with host panel)
            for (s in strokes) {
                val pid = s.panelId ?: continue
                val panel = renderer.getPanel(pid) ?: continue
                if (!panel.visible) continue
                panel.computeModelMatrix(panelModelMatrix)
                Matrix.multiplyMM(tempMatrix, 0, eyeViewMatrix, 0, panelModelMatrix, 0)
                Matrix.multiplyMM(mvpMatrix, 0, projMatrix, 0, tempMatrix, 0)
                GLES30.glUniformMatrix4fv(shader.uMvpMatrix, 1, false, mvpMatrix, 0)
                drawPanelRibbonPoints(s.points, s.points.size / 3, panel, s.r, s.g, s.b, halfWidth = 0.010f)
            }
            if (isDrawing && activePanelId != null && activePoints.size >= 6) {
                val panel = renderer.getPanel(activePanelId!!)
                if (panel != null && panel.visible) {
                    panel.computeModelMatrix(panelModelMatrix)
                    Matrix.multiplyMM(tempMatrix, 0, eyeViewMatrix, 0, panelModelMatrix, 0)
                    Matrix.multiplyMM(mvpMatrix, 0, projMatrix, 0, tempMatrix, 0)
                    GLES30.glUniformMatrix4fv(shader.uMvpMatrix, 1, false, mvpMatrix, 0)
                    val rgb = NEON_RGB[selectedColorIdx]
                    drawActiveRibbonPoints(rgb[0], rgb[1], rgb[2], panel = panel, halfWidth = 0.010f)
                }
            }

            GLES30.glBindVertexArray(0)
            GLES30.glDepthMask(true)
            GLES30.glDisable(GLES30.GL_BLEND)
        }
    }

    private fun drawRibbonPoints(
        pts: FloatArray,
        pointCount: Int,
        r: Float, g: Float, b: Float,
        halfWidth: Float
    ) {
        if (pointCount < 2) return
        val maxPts = minOf(pointCount, MAX_RIBBON_FLOATS / 14)
        var outIdx = 0
        for (i in 0 until maxPts) {
            val px = pts[i * 3]; val py = pts[i * 3 + 1]; val pz = pts[i * 3 + 2]
            val nxIdx = minOf(i + 1, maxPts - 1) * 3
            val pvIdx = maxOf(i - 1, 0) * 3
            val dx = pts[nxIdx] - pts[pvIdx]
            val dy = pts[nxIdx + 1] - pts[pvIdx + 1]
            val dz = pts[nxIdx + 2] - pts[pvIdx + 2]

            // Cross tangent with view dir (~ -px, -py, -pz) to orient ribbon toward viewer
            var sx = dy * (-pz) - dz * (-py)
            var sy = dz * (-px) - dx * (-pz)
            var sz = dx * (-py) - dy * (-px)
            val sLen = sqrt(sx * sx + sy * sy + sz * sz).coerceAtLeast(1e-5f)
            sx = (sx / sLen) * halfWidth
            sy = (sy / sLen) * halfWidth
            sz = (sz / sLen) * halfWidth

            vertScratch[outIdx++] = px - sx; vertScratch[outIdx++] = py - sy; vertScratch[outIdx++] = pz - sz
            vertScratch[outIdx++] = r; vertScratch[outIdx++] = g; vertScratch[outIdx++] = b; vertScratch[outIdx++] = 0.96f

            vertScratch[outIdx++] = px + sx; vertScratch[outIdx++] = py + sy; vertScratch[outIdx++] = pz + sz
            vertScratch[outIdx++] = r; vertScratch[outIdx++] = g; vertScratch[outIdx++] = b; vertScratch[outIdx++] = 0.96f
        }
        uploadAndDrawStrip(outIdx)
    }

    private fun drawPanelRibbonPoints(
        uvPts: FloatArray,
        pointCount: Int,
        panel: SpatialPanel,
        r: Float, g: Float, b: Float,
        halfWidth: Float
    ) {
        if (pointCount < 2) return
        val maxPts = minOf(pointCount, MAX_RIBBON_FLOATS / 14)
        val zOff = 0.018f
        var outIdx = 0
        for (i in 0 until maxPts) {
            val u = uvPts[i * 3]; val v = uvPts[i * 3 + 1]
            val px = localPanelX(panel, u)
            val py = (v - 0.5f) * panel.heightM
            val pz = localPanelZ(panel, u) + zOff

            val nu = uvPts[minOf(i + 1, maxPts - 1) * 3]
            val nv = uvPts[minOf(i + 1, maxPts - 1) * 3 + 1]
            val pu = uvPts[maxOf(i - 1, 0) * 3]
            val pv = uvPts[maxOf(i - 1, 0) * 3 + 1]
            val dx = (nu - pu) * panel.widthM
            val dy = (nv - pv) * panel.heightM
            val dLen = sqrt(dx * dx + dy * dy).coerceAtLeast(1e-5f)
            val sx = (-dy / dLen) * halfWidth
            val sy = (dx / dLen) * halfWidth

            vertScratch[outIdx++] = px - sx; vertScratch[outIdx++] = py - sy; vertScratch[outIdx++] = pz
            vertScratch[outIdx++] = r; vertScratch[outIdx++] = g; vertScratch[outIdx++] = b; vertScratch[outIdx++] = 0.98f

            vertScratch[outIdx++] = px + sx; vertScratch[outIdx++] = py + sy; vertScratch[outIdx++] = pz
            vertScratch[outIdx++] = r; vertScratch[outIdx++] = g; vertScratch[outIdx++] = b; vertScratch[outIdx++] = 0.98f
        }
        uploadAndDrawStrip(outIdx)
    }

    private fun drawActiveRibbonPoints(r: Float, g: Float, b: Float, panel: SpatialPanel?, halfWidth: Float) {
        val count = activePoints.size / 3
        if (count < 2) return
        val tmp = FloatArray(count * 3)
        for (i in 0 until count * 3) tmp[i] = activePoints[i]
        if (panel == null) {
            drawRibbonPoints(tmp, count, r, g, b, halfWidth)
        } else {
            drawPanelRibbonPoints(tmp, count, panel, r, g, b, halfWidth)
        }
    }

    private fun uploadAndDrawStrip(floatCount: Int) {
        val vertCount = floatCount / 7
        if (vertCount < 4) return
        vertBuffer.clear()
        vertBuffer.put(vertScratch, 0, floatCount)
        vertBuffer.flip()
        GLES30.glBufferSubData(GLES30.GL_ARRAY_BUFFER, 0, floatCount * 4, vertBuffer)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, vertCount)
    }

    private fun localPanelX(panel: SpatialPanel, u: Float): Float {
        if (panel.curvatureDeg <= 1f) return (u - 0.5f) * panel.widthM
        val arcRad = Math.toRadians(panel.curvatureDeg.toDouble()).toFloat().coerceAtLeast(0.05f)
        val radius = panel.widthM / arcRad
        val theta = (u - 0.5f) * arcRad
        return radius * sin(theta)
    }

    private fun localPanelZ(panel: SpatialPanel, u: Float): Float {
        if (panel.curvatureDeg <= 1f) return 0f
        val arcRad = Math.toRadians(panel.curvatureDeg.toDouble()).toFloat().coerceAtLeast(0.05f)
        val radius = panel.widthM / arcRad
        val theta = (u - 0.5f) * arcRad
        return radius * (1f - cos(theta))
    }

    private fun findDrawablePanel(rayDir: FloatArray, outUv: FloatArray): SpatialPanel? {
        var best: SpatialPanel? = null
        var bestDist = Float.MAX_VALUE
        val tmpUv = FloatArray(2)
        for (panel in renderer.getAllPanels()) {
            if (!panel.visible || panel.id == TOOLBAR_PANEL_ID || panel.id == "cinema_subtitles") continue
            if (panel.intersectRay(rayOriginZero, rayDir, tmpUv) && panel.distanceM < bestDist) {
                bestDist = panel.distanceM
                best = panel
                outUv[0] = tmpUv[0]
                outUv[1] = tmpUv[1]
            }
        }
        return best
    }

    private fun computeDrawDepth(palmSizeNorm: Float): Float {
        if (palmSizeNorm <= 0.01f) return 1.45f // Gaze / Touch / Bluetooth fallback
        val t = ((palmSizeNorm - 0.06f) / (0.26f - 0.06f)).coerceIn(0f, 1f)
        return (2.2f - t * (2.2f - 0.7f)).coerceIn(0.7f, 2.2f)
    }

    private fun buildToolbarView(ctx: Context): View {
        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            background = SpatialUiStyle.glassPanelDrawable(
                fillColor = Color.argb(236, 12, 17, 30),
                strokeColor = Color.argb(165, 94, 224, 255),
                radiusPx = 22f
            )
            setPadding(16, 10, 16, 10)
        }

        colorBtns.clear()
        NEON_HEX.forEachIndexed { idx, hex ->
            val col = Color.parseColor(hex)
            val btn = Button(ctx).apply {
                text = if (idx == selectedColorIdx) "●" else " "
                textSize = 18f
                setTextColor(Color.BLACK)
                background = GradientDrawable().apply {
                    setColor(col)
                    cornerRadius = 18f
                    setStroke(if (idx == selectedColorIdx) 4 else 1, Color.WHITE)
                }
                minHeight = 0; minimumHeight = 0; minWidth = 0; minimumWidth = 0
                layoutParams = LinearLayout.LayoutParams(62, 54).apply { setMargins(6, 0, 6, 0) }
                setOnClickListener {
                    selectedColorIdx = idx
                    refreshToolbarColors()
                }
            }
            colorBtns.add(btn)
            root.addView(btn)
        }

        val mBtn = SpatialUiStyle.pillButton(ctx, if (isLineMode) "Mode: Line" else "Mode: Free", accent = true) {
            isLineMode = !isLineMode
            modeBtn?.text = if (isLineMode) "Mode: Line" else "Mode: Free"
        }
        modeBtn = mBtn
        root.addView(mBtn)

        root.addView(SpatialUiStyle.pillButton(ctx, "Undo") { undo() })
        root.addView(SpatialUiStyle.pillButton(ctx, "Clear") { clearAll() })

        val kBtn = SpatialUiStyle.pillButton(ctx, "Keep Drawings: ${if (keepDrawings) "ON" else "OFF"}") {
            keepDrawings = !keepDrawings
            vrPrefs.setKeepDrawingsEnabled(keepDrawings)
            if (keepDrawings) persistStrokesIfEnabled() else vrPrefs.clearAirDrawingsJson()
            keepBtn?.text = "Keep Drawings: ${if (keepDrawings) "ON" else "OFF"}"
        }
        keepBtn = kBtn
        root.addView(kBtn)

        root.addView(SpatialUiStyle.pillButton(ctx, "Done", accent = true) {
            exitDrawMode()
        })

        return root
    }

    private fun refreshToolbarColors() {
        colorBtns.forEachIndexed { idx, btn ->
            btn.text = if (idx == selectedColorIdx) "●" else " "
            (btn.background as? GradientDrawable)?.setStroke(if (idx == selectedColorIdx) 4 else 1, Color.WHITE)
        }
    }

    private fun persistStrokesIfEnabled() {
        if (!keepDrawings) return
        val arr = JSONArray()
        synchronized(lock) {
            val start = (strokes.size - MAX_STROKES).coerceAtLeast(0)
            for (i in start until strokes.size) {
                val s = strokes[i]
                val ptsArr = JSONArray()
                for (f in s.points) ptsArr.put(f.toDouble())
                arr.put(
                    JSONObject().apply {
                        put("r", s.r.toDouble())
                        put("g", s.g.toDouble())
                        put("b", s.b.toDouble())
                        if (s.panelId != null) put("panel", s.panelId)
                        put("pts", ptsArr)
                    }
                )
            }
        }
        vrPrefs.saveAirDrawingsJson(arr.toString())
    }

    private fun restoreStrokesIfEnabled() {
        if (!keepDrawings) return
        val raw = vrPrefs.loadAirDrawingsJson() ?: return
        runCatching {
            val arr = JSONArray(raw)
            synchronized(lock) {
                strokes.clear()
                val limit = minOf(arr.length(), MAX_STROKES)
                for (i in 0 until limit) {
                    val o = arr.getJSONObject(i)
                    val ptsArr = o.getJSONArray("pts")
                    val pts = FloatArray(ptsArr.length()) { k -> ptsArr.getDouble(k).toFloat() }
                    if (pts.size >= 6) {
                        strokes.add(
                            Stroke3D(
                                r = o.getDouble("r").toFloat(),
                                g = o.getDouble("g").toFloat(),
                                b = o.getDouble("b").toFloat(),
                                panelId = if (o.has("panel")) o.getString("panel") else null,
                                points = pts
                            )
                        )
                    }
                }
            }
        }
    }

    fun release() {
        toolbarHost.release()
    }

    companion object {
        const val TOOLBAR_PANEL_ID = "air_draw_toolbar"
        private const val MAX_STROKES = 80
        private const val MAX_POINTS_PER_STROKE = 260
        private const val MAX_RIBBON_FLOATS = 260 * 2 * 7
        private val NEON_HEX = arrayOf("#5EE0FF", "#FF4F9A", "#FFD23F", "#7DFF6A")
        private val NEON_RGB = arrayOf(
            floatArrayOf(0.369f, 0.878f, 1.0f),
            floatArrayOf(1.0f, 0.310f, 0.604f),
            floatArrayOf(1.0f, 0.824f, 0.247f),
            floatArrayOf(0.490f, 1.0f, 0.416f)
        )
    }
}
