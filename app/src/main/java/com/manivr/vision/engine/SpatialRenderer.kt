package com.manivr.vision.engine

import android.content.Context
import android.graphics.SurfaceTexture
import android.opengl.GLES11Ext
import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.opengl.Matrix
import android.view.Surface
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.sqrt
import kotlin.math.tan
import com.manivr.vision.sandbox.AirDrawingSystem
import com.manivr.vision.sandbox.BalloonPopGame
import com.manivr.vision.sandbox.Interactive3DObjects
import com.manivr.vision.ui.RadialAppRing

class SpatialRenderer(
    private val context: Context,
    val orientationTracker: OrientationTracker,
    val passthroughController: PassthroughController,
    initialConfig: VrConfig
) : GLSurfaceView.Renderer {

    @Volatile
    var config: VrConfig = initialConfig
        private set

    private val panels = CopyOnWriteArrayList<SpatialPanel>()
    private lateinit var primaryPanel: SpatialPanel

    // Shaders
    private var videoShader: GlShaders.ExternalOESVideoShader? = null
    private var nebulaShader: GlShaders.SpaceNebulaShader? = null
    private var cinemaShader: GlShaders.CinemaHallShader? = null
    private var barrelShader: GlShaders.BarrelDistortionShader? = null
    private var reticleShader: GlShaders.ReticleAndRayShader? = null
    private var handSkeletonShader: GlShaders.HandSkeletonShader? = null

    // Shared Meshes
    private var fullscreenQuad: GlMesh? = null
    private var passthroughQuad: GlMesh? = null
    private var skyboxSphere: GlMesh? = null
    private var vr180Dome: GlMesh? = null
    private var vr360Sphere: GlMesh? = null
    private var cinemaHallMesh: GlMesh? = null
    private var reticleQuad: GlMesh? = null
    private var rayMesh: GlMesh? = null

    // Passthrough OES texture
    private var passthroughTexId: Int = 0
    private var passthroughSurfaceTexture: SurfaceTexture? = null
    private val passthroughFrameAvailable = AtomicBoolean(false)
    private val passthroughTexMatrix = FloatArray(16).apply { Matrix.setIdentityM(this, 0) }

    // Offscreen Eye FBOs
    private var leftEyeFbo: EyeFbo? = null
    private var rightEyeFbo: EyeFbo? = null
    private var surfaceWidth: Int = 1920
    private var surfaceHeight: Int = 1080
    private var builtRenderScale: Float = -1f
    private var builtSbsMode: Boolean = true

    // Ambilight downsampler (4x4 offscreen FBO)
    private var ambilightFbo: EyeFbo? = null
    private val ambilightBuffer = ByteBuffer.allocateDirect(4 * 4 * 4).order(ByteOrder.nativeOrder())
    private val ambilightColor = floatArrayOf(0.10f, 0.14f, 0.22f)
    private var frameCounter: Int = 0

    // Pre-allocated matrices & vectors (zero allocations per frame)
    private val headViewMatrix = FloatArray(16)
    private val eyeViewMatrix = FloatArray(16)
    private val projMatrix = FloatArray(16)
    private val modelMatrix = FloatArray(16)
    private val mvpMatrix = FloatArray(16)
    private val tempMatrix = FloatArray(16)
    private val uvAdjustMatrix = FloatArray(16)
    private val effectivePassthroughMatrix = FloatArray(16)
    private val identityMatrix = FloatArray(16).apply { Matrix.setIdentityM(this, 0) }
    private val forwardRay = FloatArray(3)
    private val rayOriginZero = floatArrayOf(0f, 0f, 0f)
    private val hitUv = FloatArray(2)

    // Snapshot for Mono touch unprojection (guarded by raySnapshotLock)
    private val raySnapshotLock = Any()
    private val snapshotHeadView = FloatArray(16).apply { Matrix.setIdentityM(this, 0) }
    private val snapshotProj = FloatArray(16).apply { Matrix.setIdentityM(this, 0) }

    // Live hand skeleton buffers (max 2 hands * 21 joints, zero per-frame allocations)
    private val handLock = Any()
    private var handCount: Int = 0
    private val handJoints = Array(2) { FloatArray(63) }
    private val handIsRight = BooleanArray(2)
    private val handVertArray = FloatArray(65 * 3) // 42 bone verts + 21 joint verts + 2 laser verts
    private val handVertBuffer: FloatBuffer = ByteBuffer
        .allocateDirect(handVertArray.size * 4)
        .order(ByteOrder.nativeOrder())
        .asFloatBuffer()
    private var handVaoId: Int = 0
    private var handVboId: Int = 0

    @Volatile
    var isCameraXPassthroughActive: Boolean = false

    @Volatile
    var gazeDwellProgress: Float = 0f

    @Volatile
    var showHandRay: Boolean = false

    @Volatile
    var cursorYawOffsetDeg: Float = 0f

    @Volatile
    var cursorPitchOffsetDeg: Float = 0f

    @Volatile
    var ambilightIntensity: Float = 1.0f

    @Volatile
    var primaryTiltDeg: Float = 0f

    @Volatile
    var primaryCurvatureDeg: Float = 56f

    @Volatile
    var onGlSurfaceReady: (() -> Unit)? = null

    @Volatile
    var onEnvironmentChanged: ((EnvironmentMode) -> Unit)? = null

    @Volatile
    var grabbedPanel: SpatialPanel? = null

    enum class InteractionMode {
        UI,
        DRAW,
        GAME
    }

    @Volatile
    var interactionMode: InteractionMode = InteractionMode.UI

    val radialAppRing = RadialAppRing()
    val interactive3DObjects = Interactive3DObjects(VrPrefs(context))
    @Volatile
    var airDrawingSystem: AirDrawingSystem? = null
    @Volatile
    var balloonPopGame: BalloonPopGame? = null
    var snapshotManager: SnapshotManager? = null
    private val pendingSnapshot = AtomicBoolean(false)

    // Quick Peek 5s passthrough state
    private val quickPeekLock = Any()
    @Volatile
    var isQuickPeekActive: Boolean = false
        private set
    private var quickPeekStartMs: Long = 0L
    private var quickPeekPrevEnv: EnvironmentMode = EnvironmentMode.AMOLED_VOID
    private var quickPeekPrevDimmer: Float = 0.85f

    // Theater Mode restore state
    private data class TheaterRestoreState(
        val panelId: String,
        val yawDeg: Float,
        val pitchDeg: Float,
        val distanceM: Float,
        val curvatureDeg: Float,
        val envMode: EnvironmentMode,
        val dimmer: Float,
        val dockVisible: Boolean,
        val showSkeleton: Boolean,
        val primaryCurvatureDeg: Float,
        val projectionMode: ProjectionMode
    )

    @Volatile
    var isTheaterModeActive: Boolean = false
        private set
    private var theaterRestoreState: TheaterRestoreState? = null

    private var startTimeNs: Long = 0L

    override fun onSurfaceCreated(gl: GL10?, eglConfig: EGLConfig?) {
        startTimeNs = System.nanoTime()
        leftEyeFbo = null
        rightEyeFbo = null
        ambilightFbo = null
        builtRenderScale = -1f
        passthroughFrameAvailable.set(false)
        passthroughSurfaceTexture?.release()
        passthroughSurfaceTexture = null
        passthroughTexId = 0
        handVaoId = 0
        handVboId = 0

        GLES30.glClearColor(0f, 0f, 0f, 1f)
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        GLES30.glDepthFunc(GLES30.GL_LEQUAL)

        videoShader = GlShaders.ExternalOESVideoShader()
        nebulaShader = GlShaders.SpaceNebulaShader()
        cinemaShader = GlShaders.CinemaHallShader()
        barrelShader = GlShaders.BarrelDistortionShader()
        reticleShader = GlShaders.ReticleAndRayShader()
        handSkeletonShader = GlShaders.HandSkeletonShader()
        initHandSkeletonGlBuffers()
        radialAppRing.initGl()
        interactive3DObjects.initGl()
        airDrawingSystem?.initGl()
        balloonPopGame?.initGl()

        fullscreenQuad = GlMeshes.createFullscreenQuadMesh()
        passthroughQuad = GlMeshes.createFlatQuadMesh(widthM = 2.0f, heightM = 2.0f)
        skyboxSphere = GlMeshes.createSphereMesh(radius = 20f, arcHorizontalDeg = 360f, arcVerticalDeg = 180f, rings = 24, sectors = 36)
        vr180Dome = GlMeshes.createSphereMesh(radius = 8f, arcHorizontalDeg = 180f, arcVerticalDeg = 180f, rings = 36, sectors = 48)
        vr360Sphere = GlMeshes.createSphereMesh(radius = 8f, arcHorizontalDeg = 360f, arcVerticalDeg = 180f, rings = 36, sectors = 64)
        cinemaHallMesh = GlMeshes.createCinemaHallMesh()
        reticleQuad = GlMeshes.createFlatQuadMesh(widthM = 0.055f, heightM = 0.055f)
        rayMesh = GlMeshes.createRayLineMesh()

        // Initialize Passthrough OES texture
        passthroughTexId = GlShaders.createExternalOesTexture()
        passthroughSurfaceTexture = SurfaceTexture(passthroughTexId).apply {
            setOnFrameAvailableListener { passthroughFrameAvailable.set(true) }
        }
        passthroughController.attachSurfaceTexture(passthroughSurfaceTexture!!)

        // Initialize primary theater screen panel + default standby visual
        if (!::primaryPanel.isInitialized) {
            primaryPanel = SpatialPanel(
                id = PRIMARY_PANEL_ID,
                yawDeg = 0f,
                pitchDeg = 0f,
                distanceM = config.screenDistanceM,
                widthM = 3.2f * config.screenScale,
                heightM = 1.8f * config.screenScale,
                curvatureDeg = 56f,
                visible = true
            )
            panels.add(primaryPanel)
        }
        for (panel in panels) {
            panel.resetGlStateOnContextLost()
            panel.initGl()
        }

        ambilightFbo = createFbo(4, 4, withDepth = false)
        syncPassthroughPowerState()
        onGlSurfaceReady?.invoke()
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        surfaceWidth = width.coerceAtLeast(1)
        surfaceHeight = height.coerceAtLeast(1)
        recreateEyeFbosIfNeeded()
    }

    override fun onDrawFrame(gl: GL10?) {
        val cfg = config
        recreateEyeFbosIfNeeded()

        // Strictly update all SurfaceTextures on GL thread guarded by AtomicBoolean
        if (passthroughFrameAvailable.compareAndSet(true, false)) {
            passthroughSurfaceTexture?.let {
                it.updateTexImage()
                it.getTransformMatrix(passthroughTexMatrix)
            }
        }
        for (panel in panels) {
            if (panel.oesTextureId == 0) {
                panel.initGl()
            }
            panel.updateTextureOnGlThread()
        }

        // Periodic Ambilight color update in Cinema Hall mode
        frameCounter++
        if (cfg.environmentMode == EnvironmentMode.CINEMA_HALL && frameCounter % 6 == 0) {
            sampleAmbilightFromPrimary()
        }

        orientationTracker.getHeadMatrix(headViewMatrix)
        orientationTracker.getForwardRay(forwardRay)
        updateQuickPeekIfActive()

        grabbedPanel?.let { grabbed ->
            if (grabbed.visible) {
                val targetYaw = Math.toDegrees(
                    atan2(forwardRay[0].toDouble(), -forwardRay[2].toDouble())
                ).toFloat()
                val targetPitch = Math.toDegrees(
                    asin(forwardRay[1].coerceIn(-0.95f, 0.95f).toDouble())
                ).toFloat()
                grabbed.yawDeg = targetYaw
                grabbed.pitchDeg = targetPitch
            } else {
                grabbedPanel = null
            }
        }

        // Update panel hover highlights
        for (panel in panels) {
            val hit = panel.intersectRay(rayOriginZero, forwardRay, hitUv)
            panel.borderHighlight = if (hit && panel.id != PRIMARY_PANEL_ID) 0.9f else 0f
        }

        val elapsedSec = (System.nanoTime() - startTimeNs) * 1e-9f

        if (cfg.sbsEnabled) {
            val ipdMeters = cfg.ipdMm * 0.001f
            renderEyeToFbo(leftEyeFbo!!, eyeIndex = 0, ipdOffset = -ipdMeters * 0.5f, elapsedSec = elapsedSec, cfg = cfg)
            renderEyeToFbo(rightEyeFbo!!, eyeIndex = 1, ipdOffset = +ipdMeters * 0.5f, elapsedSec = elapsedSec, cfg = cfg)
            presentBarrelDistorted(cfg)
        } else {
            renderEyeToFbo(leftEyeFbo!!, eyeIndex = 0, ipdOffset = 0f, elapsedSec = elapsedSec, cfg = cfg)
            presentMonoFullscreen(cfg)
        }

        if (pendingSnapshot.compareAndSet(true, false)) {
            snapshotManager?.captureFromGlFramebuffer(surfaceWidth, surfaceHeight)
        }
    }

    private fun renderEyeToFbo(
        fbo: EyeFbo,
        eyeIndex: Int,
        ipdOffset: Float,
        elapsedSec: Float,
        cfg: VrConfig
    ) {
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbo.fboId)
        GLES30.glViewport(0, 0, fbo.width, fbo.height)
        GLES30.glClearColor(0f, 0f, 0f, 1f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT or GLES30.GL_DEPTH_BUFFER_BIT)

        val aspect = fbo.width.toFloat() / fbo.height.toFloat()
        val fovRad = Math.toRadians(cfg.fovDeg.toDouble())
        val near = 0.05f
        val far = 60f
        val top = (near * tan(fovRad * 0.5)).toFloat()
        val right = top * aspect
        Matrix.frustumM(projMatrix, 0, -right, right, -top, top, near, far)

        // Apply IPD eye translation in head space: E_view = Translate(-ipdOffset, 0, 0) * HeadView
        Matrix.setIdentityM(tempMatrix, 0)
        Matrix.translateM(tempMatrix, 0, -ipdOffset, 0f, 0f)
        Matrix.multiplyMM(eyeViewMatrix, 0, tempMatrix, 0, headViewMatrix, 0)

        if (eyeIndex == 0) {
            synchronized(raySnapshotLock) {
                System.arraycopy(headViewMatrix, 0, snapshotHeadView, 0, 16)
                System.arraycopy(projMatrix, 0, snapshotProj, 0, 16)
            }
        }

        // 1. Environment layer
        when (cfg.environmentMode) {
            EnvironmentMode.AMOLED_VOID -> {
                // Pure #000000 AMOLED void already cleared
            }
            EnvironmentMode.SPACE_NEBULA -> {
                renderSpaceNebula(elapsedSec)
            }
            EnvironmentMode.CINEMA_HALL -> {
                renderCinemaHall()
            }
            EnvironmentMode.PASSTHROUGH -> {
                renderPassthroughBackground(aspect)
            }
        }

        // 2. Spatial Panels / VR180 / VR360 Screen
        renderSpatialPanels(eyeIndex, cfg)

        // 2b. Interactive 3D Objects, Air Drawing, Balloon Pop Game & Radial App Ring
        interactive3DObjects.render(eyeViewMatrix, projMatrix, elapsedSec)
        airDrawingSystem?.render(eyeViewMatrix, projMatrix)
        balloonPopGame?.render(eyeViewMatrix, projMatrix, elapsedSec)
        radialAppRing.render(eyeViewMatrix, projMatrix)

        // 3. Live Hand Skeletons + Laser + Gaze Reticle
        renderHandSkeletons(aspect, cfg)
        renderReticleAndRay()

        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
    }

    private fun renderSpaceNebula(elapsedSec: Float) {
        val shader = nebulaShader ?: return
        val mesh = skyboxSphere ?: return
        GLES30.glDepthMask(false)
        GLES30.glUseProgram(shader.program)
        // Strip translation so skybox follows head rotation cleanly
        System.arraycopy(headViewMatrix, 0, modelMatrix, 0, 16)
        Matrix.multiplyMM(mvpMatrix, 0, projMatrix, 0, modelMatrix, 0)
        GLES30.glUniformMatrix4fv(shader.uMvpMatrix, 1, false, mvpMatrix, 0)
        GLES30.glUniform1f(shader.uTime, elapsedSec)
        mesh.draw()
        GLES30.glDepthMask(true)
    }

    private fun renderCinemaHall() {
        val shader = cinemaShader ?: return
        val mesh = cinemaHallMesh ?: return
        GLES30.glUseProgram(shader.program)
        Matrix.multiplyMM(mvpMatrix, 0, projMatrix, 0, eyeViewMatrix, 0)
        GLES30.glUniformMatrix4fv(shader.uMvpMatrix, 1, false, mvpMatrix, 0)
        GLES30.glUniform3f(
            shader.uAmbilightColor,
            ambilightColor[0] * ambilightIntensity,
            ambilightColor[1] * ambilightIntensity,
            ambilightColor[2] * ambilightIntensity
        )
        mesh.draw()
    }

    private fun renderPassthroughBackground(eyeAspect: Float) {
        val shader = videoShader ?: return
        val quad = passthroughQuad ?: return
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glUseProgram(shader.program)

        Matrix.setIdentityM(modelMatrix, 0)

        // Compute upright rotation + aspect-ratio center-crop around UV (0.5, 0.5)
        val camAspect = passthroughController.aspectRatio
        val cropX = if (eyeAspect < camAspect) eyeAspect / camAspect else 1f
        val cropY = if (eyeAspect > camAspect) camAspect / eyeAspect else 1f

        val rotDeg = computePassthroughUvCompensationDeg()

        Matrix.setIdentityM(uvAdjustMatrix, 0)
        Matrix.translateM(uvAdjustMatrix, 0, 0.5f, 0.5f, 0f)
        if (rotDeg != 0f) {
            Matrix.rotateM(uvAdjustMatrix, 0, rotDeg, 0f, 0f, 1f)
        }
        Matrix.scaleM(uvAdjustMatrix, 0, cropX, cropY, 1f)
        Matrix.translateM(uvAdjustMatrix, 0, -0.5f, -0.5f, 0f)
        Matrix.multiplyMM(effectivePassthroughMatrix, 0, passthroughTexMatrix, 0, uvAdjustMatrix, 0)

        GLES30.glUniformMatrix4fv(shader.uMvpMatrix, 1, false, modelMatrix, 0)
        GLES30.glUniformMatrix4fv(shader.uTexMatrix, 1, false, effectivePassthroughMatrix, 0)
        GLES30.glUniform1i(shader.uEyeIndex, 0)
        GLES30.glUniform1i(shader.uStereoMode, GlShaders.ExternalOESVideoShader.STEREO_MONO)
        GLES30.glUniform1f(shader.uBrightness, passthroughController.dimmerAlpha)
        GLES30.glUniform1f(shader.uBorderHighlight, 0f)

        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, passthroughTexId)
        GLES30.glUniform1i(shader.uTexture, 0)
        quad.draw()
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
    }

    private fun computePassthroughUvCompensationDeg(): Float {
        val rot = passthroughController.displayRotation
        val is90RotatedInSt = abs(passthroughTexMatrix[0]) < 0.5f
        if (is90RotatedInSt) {
            // SurfaceTexture baked portrait 90/270 transform; cancel it to match landscape display
            return if (rot == Surface.ROTATION_270) {
                if (passthroughTexMatrix[4] >= 0f) -90f else 90f
            } else {
                if (passthroughTexMatrix[4] >= 0f) 90f else -90f
            }
        }
        // Buffer is already landscape-aligned; flip 180 if Camera2 is used in reverse landscape
        if (!isCameraXPassthroughActive && rot == Surface.ROTATION_270 && passthroughTexMatrix[0] > 0.5f) {
            return 180f
        }
        return 0f
    }

    private fun initHandSkeletonGlBuffers() {
        val vaos = IntArray(1)
        val vbos = IntArray(1)
        GLES30.glGenVertexArrays(1, vaos, 0)
        GLES30.glGenBuffers(1, vbos, 0)
        handVaoId = vaos[0]
        handVboId = vbos[0]

        GLES30.glBindVertexArray(handVaoId)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, handVboId)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, handVertArray.size * 4, null, GLES30.GL_DYNAMIC_DRAW)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, 12, 0)
        GLES30.glBindVertexArray(0)
    }

    private fun renderHandSkeletons(eyeAspect: Float, cfg: VrConfig) {
        if (!cfg.showHandSkeleton) return
        val shader = handSkeletonShader ?: return
        if (handVaoId == 0 || handVboId == 0) return

        val count: Int
        synchronized(handLock) {
            count = handCount
            if (count <= 0) return
        }

        val tanHalfFov = tan(Math.toRadians(cfg.fovDeg * 0.5)).toFloat()
        val depth = -1.45f
        val halfH = (-depth) * tanHalfFov
        val halfW = halfH * maxOf(eyeAspect, passthroughController.aspectRatio)

        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glLineWidth(5f)

        GLES30.glUseProgram(shader.program)
        GLES30.glUniformMatrix4fv(shader.uMvpMatrix, 1, false, projMatrix, 0)
        GLES30.glBindVertexArray(handVaoId)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, handVboId)

        for (h in 0 until count) {
            var joints: FloatArray? = null
            var isRight = true
            synchronized(handLock) {
                if (h < handCount) {
                    joints = handJoints[h]
                    isRight = handIsRight[h]
                }
            }
            val handPts = joints ?: continue

            var vIdx = 0
            // 42 vertices for 21 bone segments
            for (b in HAND_BONES.indices step 2) {
                val a = HAND_BONES[b] * 3
                val bIdx = HAND_BONES[b + 1] * 3
                handVertArray[vIdx++] = (handPts[a] - 0.5f) * 2f * halfW
                handVertArray[vIdx++] = (0.5f - handPts[a + 1]) * 2f * halfH
                handVertArray[vIdx++] = depth + handPts[a + 2] * 0.3f

                handVertArray[vIdx++] = (handPts[bIdx] - 0.5f) * 2f * halfW
                handVertArray[vIdx++] = (0.5f - handPts[bIdx + 1]) * 2f * halfH
                handVertArray[vIdx++] = depth + handPts[bIdx + 2] * 0.3f
            }
            // 21 vertices for joint dots
            for (j in 0 until 21) {
                val jIdx = j * 3
                handVertArray[vIdx++] = (handPts[jIdx] - 0.5f) * 2f * halfW
                handVertArray[vIdx++] = (0.5f - handPts[jIdx + 1]) * 2f * halfH
                handVertArray[vIdx++] = depth + handPts[jIdx + 2] * 0.3f
            }
            // 2 vertices for hand laser from index tip (#8) to pointer cursor
            val idx8 = 8 * 3
            val ix = (handPts[idx8] - 0.5f) * 2f * halfW
            val iy = (0.5f - handPts[idx8 + 1]) * 2f * halfH
            val iz = depth + handPts[idx8 + 2] * 0.3f
            val cursorDist = 2.2f
            val targetX = cursorDist * tan(Math.toRadians(cursorYawOffsetDeg.toDouble())).toFloat()
            val targetY = cursorDist * tan(Math.toRadians(cursorPitchOffsetDeg.toDouble())).toFloat()
            handVertArray[vIdx++] = ix
            handVertArray[vIdx++] = iy
            handVertArray[vIdx++] = iz
            handVertArray[vIdx++] = targetX
            handVertArray[vIdx++] = targetY
            handVertArray[vIdx++] = -cursorDist

            handVertBuffer.clear()
            handVertBuffer.put(handVertArray, 0, vIdx)
            handVertBuffer.flip()
            GLES30.glBufferSubData(GLES30.GL_ARRAY_BUFFER, 0, vIdx * 4, handVertBuffer)

            // Cyan for right hand, Magenta for left hand
            val r = if (isRight) 0.0f else 1.0f
            val g = if (isRight) 0.90f else 0.25f
            val bCol = if (isRight) 1.0f else 0.90f

            // Draw bones
            GLES30.glUniform1i(shader.uIsPoint, 0)
            GLES30.glUniform4f(shader.uColor, r, g, bCol, 0.85f)
            GLES30.glDrawArrays(GLES30.GL_LINES, 0, 42)

            // Draw joints
            GLES30.glUniform1i(shader.uIsPoint, 1)
            GLES30.glUniform1f(shader.uPointSize, 16f)
            GLES30.glUniform4f(shader.uColor, r, g, bCol, 0.98f)
            GLES30.glDrawArrays(GLES30.GL_POINTS, 42, 21)

            // Draw laser ray from primary hand (#0)
            if (h == 0) {
                GLES30.glUniform1i(shader.uIsPoint, 0)
                GLES30.glUniform4f(shader.uColor, 0.35f, 0.94f, 1.0f, 0.72f)
                GLES30.glDrawArrays(GLES30.GL_LINES, 63, 2)
            }
        }

        GLES30.glBindVertexArray(0)
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        GLES30.glDisable(GLES30.GL_BLEND)
    }

    private fun renderSpatialPanels(eyeIndex: Int, cfg: VrConfig) {
        val shader = videoShader ?: return
        GLES30.glUseProgram(shader.program)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glUniform1i(shader.uTexture, 0)
        GLES30.glUniform1i(shader.uEyeIndex, eyeIndex)

        // Pass 1: Opaque panels
        for (panel in panels) {
            if (!panel.visible || panel.oesTextureId == 0 || panel.isTransparent) continue
            drawSinglePanel(shader, panel, cfg)
        }

        // Pass 2: Transparent panels (subtitles, glass UI)
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        GLES30.glDepthMask(false)
        for (panel in panels) {
            if (!panel.visible || panel.oesTextureId == 0 || !panel.isTransparent) continue
            drawSinglePanel(shader, panel, cfg)
        }
        GLES30.glDepthMask(true)
        GLES30.glDisable(GLES30.GL_BLEND)
    }

    private fun drawSinglePanel(
        shader: GlShaders.ExternalOESVideoShader,
        panel: SpatialPanel,
        cfg: VrConfig
    ) {
        val isPrimary = panel.id == PRIMARY_PANEL_ID
        val mesh: GlMesh
        val effectiveStereoMode: Int

        if (isPrimary && (cfg.projectionMode == ProjectionMode.VR_180 || cfg.projectionMode == ProjectionMode.VR_360)) {
            Matrix.setIdentityM(modelMatrix, 0)
            mesh = if (cfg.projectionMode == ProjectionMode.VR_180) vr180Dome!! else vr360Sphere!!
            effectiveStereoMode = if (panel.stereoMode == GlShaders.ExternalOESVideoShader.STEREO_MONO) {
                GlShaders.ExternalOESVideoShader.STEREO_SBS
            } else {
                panel.stereoMode
            }
        } else {
            if (isPrimary) {
                panel.distanceM = cfg.screenDistanceM
                panel.pitchDeg = primaryTiltDeg
                panel.widthM = 3.2f * cfg.screenScale
                panel.heightM = 1.8f * cfg.screenScale
                panel.curvatureDeg = if (cfg.projectionMode == ProjectionMode.FLAT_2D) 0f else primaryCurvatureDeg
                effectiveStereoMode = when (cfg.projectionMode) {
                    ProjectionMode.SBS_3D -> GlShaders.ExternalOESVideoShader.STEREO_SBS
                    ProjectionMode.OU_3D -> GlShaders.ExternalOESVideoShader.STEREO_OU
                    else -> panel.stereoMode
                }
            } else {
                effectiveStereoMode = panel.stereoMode
            }
            panel.computeModelMatrix(modelMatrix)
            mesh = panel.getOrUpdateMesh()
        }

        Matrix.multiplyMM(tempMatrix, 0, eyeViewMatrix, 0, modelMatrix, 0)
        Matrix.multiplyMM(mvpMatrix, 0, projMatrix, 0, tempMatrix, 0)

        GLES30.glUniformMatrix4fv(shader.uMvpMatrix, 1, false, mvpMatrix, 0)
        GLES30.glUniformMatrix4fv(shader.uTexMatrix, 1, false, panel.texMatrix, 0)
        GLES30.glUniform1i(shader.uStereoMode, effectiveStereoMode)
        GLES30.glUniform1f(shader.uBrightness, panel.brightness)
        GLES30.glUniform1f(shader.uBorderHighlight, panel.borderHighlight)

        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, panel.oesTextureId)
        mesh.draw()
    }

    private fun renderReticleAndRay() {
        val shader = reticleShader ?: return
        val rQuad = reticleQuad ?: return
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)

        GLES30.glUseProgram(shader.program)

        if (showHandRay && rayMesh != null) {
            Matrix.setIdentityM(modelMatrix, 0)
            Matrix.translateM(modelMatrix, 0, 0f, -0.18f, 0f)
            Matrix.scaleM(modelMatrix, 0, 1f, 1f, 2.4f)
            Matrix.multiplyMM(mvpMatrix, 0, projMatrix, 0, modelMatrix, 0)
            GLES30.glUniformMatrix4fv(shader.uMvpMatrix, 1, false, mvpMatrix, 0)
            GLES30.glUniform1i(shader.uIsRay, 1)
            GLES30.glUniform1f(shader.uProgress, 0f)
            GLES30.glUniform4f(shader.uColor, 0.35f, 0.85f, 1.0f, 0.8f)
            rayMesh!!.draw()
        }

        // Reticle at active pointer ray in head space
        Matrix.setIdentityM(modelMatrix, 0)
        Matrix.rotateM(modelMatrix, 0, -cursorYawOffsetDeg, 0f, 1f, 0f)
        Matrix.rotateM(modelMatrix, 0, cursorPitchOffsetDeg, 1f, 0f, 0f)
        Matrix.translateM(modelMatrix, 0, 0f, 0f, -2.0f)
        Matrix.multiplyMM(mvpMatrix, 0, projMatrix, 0, modelMatrix, 0)
        GLES30.glUniformMatrix4fv(shader.uMvpMatrix, 1, false, mvpMatrix, 0)
        GLES30.glUniform1i(shader.uIsRay, 0)
        GLES30.glUniform1f(shader.uProgress, gazeDwellProgress)
        GLES30.glUniform4f(shader.uColor, 0.35f, 0.94f, 1.0f, 0.95f)
        rQuad.draw()

        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        GLES30.glDisable(GLES30.GL_BLEND)
    }

    private fun presentBarrelDistorted(cfg: VrConfig) {
        val shader = barrelShader ?: return
        val quad = fullscreenQuad ?: return
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glClearColor(0f, 0f, 0f, 1f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)

        GLES30.glUseProgram(shader.program)
        val halfW = surfaceWidth / 2
        val eyeAspect = halfW.toFloat() / surfaceHeight.toFloat()
        val ipdShift = ((cfg.ipdMm - 63f) / 100f) * 0.25f

        GLES30.glUniform1f(shader.uK1, cfg.barrelK1)
        GLES30.glUniform1f(shader.uK2, cfg.barrelK2)
        GLES30.glUniform1f(shader.uScale, 0.92f)
        GLES30.glUniform1f(shader.uAspect, eyeAspect)
        GLES30.glUniform1i(shader.uIsSbs, 1)
        GLES30.glUniform3f(shader.uChromaticAberration, 0.992f, 1.0f, 1.008f)
        GLES30.glUniform1f(shader.uWarmth, cfg.screenWarmth)
        GLES30.glUniform1f(shader.uBrightness, cfg.screenBrightness)
        GLES30.glUniform1i(shader.uTexture, 0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)

        // Left eye
        GLES30.glViewport(0, 0, halfW, surfaceHeight)
        GLES30.glUniform1f(shader.uIpdShift, -ipdShift)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, leftEyeFbo!!.colorTexId)
        quad.draw()

        // Right eye
        GLES30.glViewport(halfW, 0, surfaceWidth - halfW, surfaceHeight)
        GLES30.glUniform1f(shader.uIpdShift, +ipdShift)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, rightEyeFbo!!.colorTexId)
        quad.draw()

        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
    }

    private fun presentMonoFullscreen(cfg: VrConfig) {
        val shader = barrelShader ?: return
        val quad = fullscreenQuad ?: return
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glViewport(0, 0, surfaceWidth, surfaceHeight)
        GLES30.glClearColor(0f, 0f, 0f, 1f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)

        GLES30.glUseProgram(shader.program)
        GLES30.glUniform1i(shader.uIsSbs, 0)
        GLES30.glUniform1f(shader.uWarmth, cfg.screenWarmth)
        GLES30.glUniform1f(shader.uBrightness, cfg.screenBrightness)
        GLES30.glUniform1i(shader.uTexture, 0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, leftEyeFbo!!.colorTexId)
        quad.draw()

        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
    }

    private fun sampleAmbilightFromPrimary() {
        val fbo = ambilightFbo ?: return
        val shader = videoShader ?: return
        val quad = fullscreenQuad ?: return
        if (!::primaryPanel.isInitialized || primaryPanel.oesTextureId == 0) return

        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbo.fboId)
        GLES30.glViewport(0, 0, 4, 4)
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)

        GLES30.glUseProgram(shader.program)
        GLES30.glUniformMatrix4fv(shader.uMvpMatrix, 1, false, identityMatrix, 0)
        GLES30.glUniformMatrix4fv(shader.uTexMatrix, 1, false, primaryPanel.texMatrix, 0)
        GLES30.glUniform1i(shader.uEyeIndex, 0)
        GLES30.glUniform1i(shader.uStereoMode, GlShaders.ExternalOESVideoShader.STEREO_MONO)
        GLES30.glUniform1f(shader.uBrightness, 1.0f)
        GLES30.glUniform1f(shader.uBorderHighlight, 0.0f)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, primaryPanel.oesTextureId)
        GLES30.glUniform1i(shader.uTexture, 0)
        quad.draw()

        ambilightBuffer.position(0)
        GLES30.glReadPixels(0, 0, 4, 4, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, ambilightBuffer)
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)

        var rSum = 0f
        var gSum = 0f
        var bSum = 0f
        for (i in 0 until 16) {
            val idx = i * 4
            rSum += (ambilightBuffer.get(idx).toInt() and 0xFF) / 255f
            gSum += (ambilightBuffer.get(idx + 1).toInt() and 0xFF) / 255f
            bSum += (ambilightBuffer.get(idx + 2).toInt() and 0xFF) / 255f
        }
        val inv = 1f / 16f
        val lerp = 0.14f
        ambilightColor[0] += (rSum * inv - ambilightColor[0]) * lerp
        ambilightColor[1] += (gSum * inv - ambilightColor[1]) * lerp
        ambilightColor[2] += (bSum * inv - ambilightColor[2]) * lerp
    }

    private fun recreateEyeFbosIfNeeded() {
        val cfg = config
        val scale = cfg.renderScale.coerceIn(0.6f, 1.0f)
        val eyeW = ((if (cfg.sbsEnabled) surfaceWidth / 2 else surfaceWidth) * scale).toInt().coerceAtLeast(64)
        val eyeH = (surfaceHeight * scale).toInt().coerceAtLeast(64)

        if (leftEyeFbo != null &&
            leftEyeFbo!!.width == eyeW &&
            leftEyeFbo!!.height == eyeH &&
            builtRenderScale == scale &&
            builtSbsMode == cfg.sbsEnabled
        ) {
            return
        }

        leftEyeFbo?.release()
        rightEyeFbo?.release()
        leftEyeFbo = createFbo(eyeW, eyeH, withDepth = true)
        rightEyeFbo = if (cfg.sbsEnabled) createFbo(eyeW, eyeH, withDepth = true) else null
        builtRenderScale = scale
        builtSbsMode = cfg.sbsEnabled
    }

    private fun createFbo(width: Int, height: Int, withDepth: Boolean): EyeFbo {
        val fbos = IntArray(1)
        val texs = IntArray(1)
        GLES30.glGenFramebuffers(1, fbos, 0)
        GLES30.glGenTextures(1, texs, 0)

        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texs[0])
        GLES30.glTexImage2D(
            GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8,
            width, height, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null
        )
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)

        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbos[0])
        GLES30.glFramebufferTexture2D(
            GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0,
            GLES30.GL_TEXTURE_2D, texs[0], 0
        )

        var depthRb = 0
        if (withDepth) {
            val rbs = IntArray(1)
            GLES30.glGenRenderbuffers(1, rbs, 0)
            depthRb = rbs[0]
            GLES30.glBindRenderbuffer(GLES30.GL_RENDERBUFFER, depthRb)
            GLES30.glRenderbufferStorage(GLES30.GL_RENDERBUFFER, GLES30.GL_DEPTH_COMPONENT16, width, height)
            GLES30.glFramebufferRenderbuffer(
                GLES30.GL_FRAMEBUFFER, GLES30.GL_DEPTH_ATTACHMENT,
                GLES30.GL_RENDERBUFFER, depthRb
            )
        }

        val status = GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER)
        if (status != GLES30.GL_FRAMEBUFFER_COMPLETE) {
            throw IllegalStateException("Framebuffer incomplete: 0x${Integer.toHexString(status)}")
        }
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        return EyeFbo(fbos[0], texs[0], depthRb, width, height)
    }

    // --- Public Spatial Controls ---

    fun unprojectScreenTouchToRay(
        touchX: Float,
        touchY: Float,
        viewW: Int,
        viewH: Int,
        outOrigin: FloatArray,
        outDir: FloatArray
    ) {
        outOrigin[0] = 0f
        outOrigin[1] = 0f
        outOrigin[2] = 0f

        val ndcX = (2f * touchX / viewW.coerceAtLeast(1)) - 1f
        val ndcY = 1f - (2f * touchY / viewH.coerceAtLeast(1))

        val p0: Float
        val p5: Float
        val hv = tempMatrix
        synchronized(raySnapshotLock) {
            p0 = snapshotProj[0].let { if (abs(it) < 1e-4f) 1f else it }
            p5 = snapshotProj[5].let { if (abs(it) < 1e-4f) 1f else it }
            System.arraycopy(snapshotHeadView, 0, hv, 0, 16)
        }

        val cx = ndcX / p0
        val cy = ndcY / p5
        val cz = -1f

        // headView is orthonormal world->camera; transpose transforms camera->world
        val wx = hv[0] * cx + hv[1] * cy + hv[2] * cz
        val wy = hv[4] * cx + hv[5] * cy + hv[6] * cz
        val wz = hv[8] * cx + hv[9] * cy + hv[10] * cz
        val invLen = 1f / sqrt(wx * wx + wy * wy + wz * wz).coerceAtLeast(1e-6f)
        outDir[0] = wx * invLen
        outDir[1] = wy * invLen
        outDir[2] = wz * invLen
    }

    fun updateHandSkeleton(
        count: Int,
        joints0: FloatArray?,
        isRight0: Boolean,
        joints1: FloatArray?,
        isRight1: Boolean
    ) {
        synchronized(handLock) {
            handCount = count.coerceIn(0, 2)
            if (handCount >= 1 && joints0 != null) {
                System.arraycopy(joints0, 0, handJoints[0], 0, 63)
                handIsRight[0] = isRight0
            }
            if (handCount >= 2 && joints1 != null) {
                System.arraycopy(joints1, 0, handJoints[1], 0, 63)
                handIsRight[1] = isRight1
            }
        }
    }

    fun clearHandSkeleton() {
        synchronized(handLock) {
            handCount = 0
        }
    }

    fun getAllPanels(): List<SpatialPanel> = panels.toList()

    fun getPrimaryPanel(): SpatialPanel? = if (::primaryPanel.isInitialized) primaryPanel else null

    fun getPassthroughSurfaceTexture(): SurfaceTexture? = passthroughSurfaceTexture

    fun requestSnapshot() {
        pendingSnapshot.set(true)
    }

    fun normalizedHandToWorldPoint(normX: Float, normY: Float, normZ: Float, outWorld: FloatArray) {
        val cfg = config
        val aspect = if (cfg.sbsEnabled) {
            ((surfaceWidth / 2f) / surfaceHeight.coerceAtLeast(1)).coerceAtLeast(0.5f)
        } else {
            (surfaceWidth.toFloat() / surfaceHeight.coerceAtLeast(1)).coerceAtLeast(0.5f)
        }
        val tanHalfFov = tan(Math.toRadians(cfg.fovDeg * 0.5)).toFloat()
        val depth = -1.25f
        val halfH = (-depth) * tanHalfFov
        val halfW = halfH * maxOf(aspect, passthroughController.aspectRatio)

        val cx = (normX - 0.5f) * 2f * halfW
        val cy = (0.5f - normY) * 2f * halfH
        val cz = depth + normZ * 0.25f

        val hv = FloatArray(16)
        synchronized(raySnapshotLock) {
            System.arraycopy(snapshotHeadView, 0, hv, 0, 16)
        }
        // headView is orthonormal world->camera; transpose transforms camera->world
        outWorld[0] = hv[0] * cx + hv[1] * cy + hv[2] * cz
        outWorld[1] = hv[4] * cx + hv[5] * cy + hv[6] * cz
        outWorld[2] = hv[8] * cx + hv[9] * cy + hv[10] * cz
    }

    fun triggerQuickPeek() {
        val changedEnv: EnvironmentMode?
        synchronized(quickPeekLock) {
            val now = System.currentTimeMillis()
            if (!isQuickPeekActive) {
                quickPeekPrevEnv = config.environmentMode
                quickPeekPrevDimmer = config.passthroughDimmer
                isQuickPeekActive = true
            }
            quickPeekStartMs = now
            val next = config.copy(environmentMode = EnvironmentMode.PASSTHROUGH, passthroughDimmer = 0f)
            changedEnv = if (config.environmentMode != EnvironmentMode.PASSTHROUGH) EnvironmentMode.PASSTHROUGH else null
            config = next
            passthroughController.dimmerAlpha = 0f
            syncPassthroughPowerState()
        }
        changedEnv?.let { onEnvironmentChanged?.invoke(it) }
    }

    private fun updateQuickPeekIfActive() {
        var restoreEnv: EnvironmentMode? = null
        synchronized(quickPeekLock) {
            if (!isQuickPeekActive) return
            val elapsed = System.currentTimeMillis() - quickPeekStartMs
            val targetAlpha: Float
            if (elapsed < 350L) {
                val t = (elapsed / 350f).coerceIn(0f, 1f)
                val base = if (quickPeekPrevEnv == EnvironmentMode.PASSTHROUGH) quickPeekPrevDimmer else 0f
                targetAlpha = base + (1.0f - base) * t
            } else if (elapsed < 4650L) {
                targetAlpha = 1.0f
            } else if (elapsed < 5000L) {
                val t = ((elapsed - 4650L) / 350f).coerceIn(0f, 1f)
                val end = if (quickPeekPrevEnv == EnvironmentMode.PASSTHROUGH) quickPeekPrevDimmer else 0f
                targetAlpha = 1.0f + (end - 1.0f) * t
            } else {
                isQuickPeekActive = false
                val restored = config.copy(
                    environmentMode = quickPeekPrevEnv,
                    passthroughDimmer = quickPeekPrevDimmer
                )
                val oldEnv = config.environmentMode
                config = restored
                passthroughController.dimmerAlpha = quickPeekPrevDimmer
                syncPassthroughPowerState()
                if (oldEnv != quickPeekPrevEnv) {
                    restoreEnv = quickPeekPrevEnv
                }
                targetAlpha = quickPeekPrevDimmer
            }
            passthroughController.dimmerAlpha = targetAlpha
        }
        restoreEnv?.let { onEnvironmentChanged?.invoke(it) }
    }

    fun toggleTheaterMode(
        activePanelId: String,
        dockPanel: SpatialPanel?,
        onStateChanged: () -> Unit
    ): Boolean {
        val target = getPanel(activePanelId) ?: getPrimaryPanel() ?: return false
        if (!isTheaterModeActive) {
            val dir = FloatArray(3)
            orientationTracker.getForwardRay(dir)
            val headYaw = Math.toDegrees(atan2(dir[0].toDouble(), -dir[2].toDouble())).toFloat()
            val headPitch = Math.toDegrees(asin(dir[1].coerceIn(-0.95f, 0.95f).toDouble())).toFloat()

            theaterRestoreState = TheaterRestoreState(
                panelId = target.id,
                yawDeg = target.yawDeg,
                pitchDeg = target.pitchDeg,
                distanceM = target.distanceM,
                curvatureDeg = target.curvatureDeg,
                envMode = config.environmentMode,
                dimmer = config.passthroughDimmer,
                dockVisible = dockPanel?.visible ?: true,
                showSkeleton = config.showHandSkeleton,
                primaryCurvatureDeg = primaryCurvatureDeg,
                projectionMode = config.projectionMode
            )
            isTheaterModeActive = true

            target.visible = true
            target.yawDeg = headYaw
            if (target.id == PRIMARY_PANEL_ID) {
                primaryTiltDeg = headPitch
                primaryCurvatureDeg = 56f
                updateConfig(
                    config.copy(
                        environmentMode = EnvironmentMode.AMOLED_VOID,
                        passthroughDimmer = 0f,
                        showHandSkeleton = false,
                        projectionMode = if (config.projectionMode == ProjectionMode.FLAT_2D) {
                            ProjectionMode.CURVED_IMAX
                        } else {
                            config.projectionMode
                        }
                    )
                )
            } else {
                target.pitchDeg = headPitch
                target.distanceM = 2.1f
                target.curvatureDeg = 52f
                updateConfig(
                    config.copy(
                        environmentMode = EnvironmentMode.AMOLED_VOID,
                        passthroughDimmer = 0f,
                        showHandSkeleton = false
                    )
                )
            }
            dockPanel?.visible = false
        } else {
            val saved = theaterRestoreState
            isTheaterModeActive = false
            theaterRestoreState = null
            if (saved != null) {
                val restoredPanel = getPanel(saved.panelId)
                if (restoredPanel != null) {
                    restoredPanel.yawDeg = saved.yawDeg
                    restoredPanel.pitchDeg = saved.pitchDeg
                    restoredPanel.distanceM = saved.distanceM
                    restoredPanel.curvatureDeg = saved.curvatureDeg
                }
                if (saved.panelId == PRIMARY_PANEL_ID) {
                    primaryTiltDeg = saved.pitchDeg
                    primaryCurvatureDeg = saved.primaryCurvatureDeg
                }
                dockPanel?.visible = saved.dockVisible
                updateConfig(
                    config.copy(
                        environmentMode = saved.envMode,
                        passthroughDimmer = saved.dimmer,
                        showHandSkeleton = saved.showSkeleton,
                        projectionMode = saved.projectionMode
                    )
                )
            }
        }
        onStateChanged()
        return isTheaterModeActive
    }

    fun bringAllHere() {
        val dir = FloatArray(3)
        orientationTracker.getForwardRay(dir)
        val headYaw = Math.toDegrees(atan2(dir[0].toDouble(), -dir[2].toDouble())).toFloat()
        val headPitch = Math.toDegrees(asin(dir[1].coerceIn(-0.95f, 0.95f).toDouble())).toFloat()

        primaryPanel.yawDeg = headYaw
        primaryTiltDeg = headPitch

        val visibleSecondaries = panels.filter {
            it.visible &&
                it.id != PRIMARY_PANEL_ID &&
                it.id != "spatial_dock" &&
                it.id != "cinema_subtitles"
        }
        val dock = getPanel("spatial_dock")
        if (dock != null && dock.visible) {
            dock.yawDeg = headYaw
            dock.pitchDeg = (headPitch - 18f).coerceIn(-60f, 60f)
        }

        val count = visibleSecondaries.size
        val stepDeg = 34f
        visibleSecondaries.forEachIndexed { idx, p ->
            val offset = (idx - (count - 1) * 0.5f) * stepDeg
            p.yawDeg = headYaw + offset
            p.pitchDeg = headPitch
        }
        interactive3DObjects.bringAllHere(dir)
    }

    fun resetLayout(vrPrefs: VrPrefs) {
        isTheaterModeActive = false
        theaterRestoreState = null
        for (panel in panels) {
            panel.resetToDefaults()
        }
        primaryTiltDeg = 0f
        primaryCurvatureDeg = 56f
        val next = config.copy(
            screenScale = 1.0f,
            screenDistanceM = 3.0f,
            showHandSkeleton = true
        )
        updateConfig(next)
        vrPrefs.clearPanelLayouts()
        vrPrefs.save(next)
        interactive3DObjects.clearAll()
        airDrawingSystem?.exitDrawMode()
        balloonPopGame?.stopGame()
        interactionMode = InteractionMode.UI
    }

    fun addSecondaryPanel(panel: SpatialPanel) {
        if (panels.none { it.id == panel.id }) {
            panels.add(panel)
        }
    }

    fun getPanel(id: String): SpatialPanel? = panels.firstOrNull { it.id == id }

    fun raycastClosestPanel(
        rayOrigin: FloatArray,
        rayDir: FloatArray,
        outUv: FloatArray,
        includePrimary: Boolean = false
    ): SpatialPanel? {
        var bestPanel: SpatialPanel? = null
        var bestDist = Float.MAX_VALUE
        val tmpUv = FloatArray(2)
        for (panel in panels) {
            if (!panel.visible) continue
            when (interactionMode) {
                InteractionMode.DRAW -> if (panel.id != AirDrawingSystem.TOOLBAR_PANEL_ID) continue
                InteractionMode.GAME -> if (panel.id != BalloonPopGame.HUD_PANEL_ID) continue
                InteractionMode.UI -> if (!includePrimary && panel.id == PRIMARY_PANEL_ID) continue
            }
            if (panel.intersectRay(rayOrigin, rayDir, tmpUv) && panel.distanceM < bestDist) {
                bestDist = panel.distanceM
                bestPanel = panel
                outUv[0] = tmpUv[0]
                outUv[1] = tmpUv[1]
            }
        }
        return bestPanel
    }

    fun updateConfig(newConfig: VrConfig) {
        val prevEnv = config.environmentMode
        config = newConfig
        if (!isQuickPeekActive) {
            passthroughController.dimmerAlpha = newConfig.passthroughDimmer
        }
        syncPassthroughPowerState()
        if (prevEnv != newConfig.environmentMode) {
            onEnvironmentChanged?.invoke(newConfig.environmentMode)
        }
    }

    fun toggleSbsMode(): Boolean {
        val next = !config.sbsEnabled
        updateConfig(config.copy(sbsEnabled = next))
        return next
    }

    fun recenterYaw() {
        orientationTracker.recenterYaw()
    }

    fun recenterLyingDown() {
        orientationTracker.recenterFullLyingDown()
    }

    fun resetHorizon() {
        orientationTracker.resetHorizon()
    }

    fun cycleEnvironment(): EnvironmentMode {
        val modes = EnvironmentMode.entries
        val next = modes[(config.environmentMode.ordinal + 1) % modes.size]
        setEnvironment(next)
        return next
    }

    fun setEnvironment(mode: EnvironmentMode) {
        updateConfig(config.copy(environmentMode = mode))
    }

    fun setPassthroughDimmer(alpha: Float) {
        updateConfig(config.copy(passthroughDimmer = alpha.coerceIn(0f, 1f)))
    }

    fun syncPassthroughPowerState() {
        if (config.environmentMode == EnvironmentMode.PASSTHROUGH) {
            passthroughController.resume()
        } else {
            passthroughController.pause()
        }
    }

    fun releaseGl() {
        leftEyeFbo?.release(); leftEyeFbo = null
        rightEyeFbo?.release(); rightEyeFbo = null
        ambilightFbo?.release(); ambilightFbo = null

        for (panel in panels) panel.release()
        panels.clear()

        passthroughSurfaceTexture?.release()
        passthroughSurfaceTexture = null
        if (passthroughTexId != 0) {
            GLES30.glDeleteTextures(1, intArrayOf(passthroughTexId), 0)
            passthroughTexId = 0
        }

        fullscreenQuad?.release(); fullscreenQuad = null
        passthroughQuad?.release(); passthroughQuad = null
        skyboxSphere?.release(); skyboxSphere = null
        vr180Dome?.release(); vr180Dome = null
        vr360Sphere?.release(); vr360Sphere = null
        cinemaHallMesh?.release(); cinemaHallMesh = null
        reticleQuad?.release(); reticleQuad = null
        rayMesh?.release(); rayMesh = null

        radialAppRing.releaseGl()
        interactive3DObjects.releaseGl()
        airDrawingSystem?.releaseGl()
        balloonPopGame?.releaseGl()

        videoShader?.release(); videoShader = null
        nebulaShader?.release(); nebulaShader = null
        cinemaShader?.release(); cinemaShader = null
        barrelShader?.release(); barrelShader = null
        reticleShader?.release(); reticleShader = null
        handSkeletonShader?.release(); handSkeletonShader = null
        if (handVaoId != 0) GLES30.glDeleteVertexArrays(1, intArrayOf(handVaoId), 0)
        if (handVboId != 0) GLES30.glDeleteBuffers(1, intArrayOf(handVboId), 0)
        handVaoId = 0
        handVboId = 0
    }

    private class EyeFbo(
        val fboId: Int,
        val colorTexId: Int,
        val depthRbId: Int,
        val width: Int,
        val height: Int
    ) {
        fun release() {
            GLES30.glDeleteFramebuffers(1, intArrayOf(fboId), 0)
            GLES30.glDeleteTextures(1, intArrayOf(colorTexId), 0)
            if (depthRbId != 0) {
                GLES30.glDeleteRenderbuffers(1, intArrayOf(depthRbId), 0)
            }
        }
    }

    companion object {
        const val PRIMARY_PANEL_ID = "primary_theater"
        private val HAND_BONES = intArrayOf(
            0, 1, 1, 2, 2, 3, 3, 4,
            0, 5, 5, 6, 6, 7, 7, 8,
            5, 9, 9, 10, 10, 11, 11, 12,
            9, 13, 13, 14, 14, 15, 15, 16,
            13, 17, 17, 18, 18, 19, 19, 20,
            0, 17
        )
    }
}
