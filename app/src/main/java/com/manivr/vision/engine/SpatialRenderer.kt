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
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sin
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
    private var photoShader: GlShaders.Photo2DShader? = null
    private var nebulaShader: GlShaders.SpaceNebulaShader? = null
    private var moonShader: GlShaders.MoonSurfaceShader? = null
    private var oceanShader: GlShaders.StarryOceanShader? = null
    private var rainShader: GlShaders.CozyRainyNightShader? = null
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
    private val handConfidence = floatArrayOf(1.0f, 1.0f)
    private val handVertArray = FloatArray(128 * 3) // 42 bone + 21 joint + 2 laser + up to 36 pinch ring verts
    private val handVertBuffer: FloatBuffer = ByteBuffer
        .allocateDirect(handVertArray.size * 4)
        .order(ByteOrder.nativeOrder())
        .asFloatBuffer()
    private var handVaoId: Int = 0
    private var handVboId: Int = 0

    // Reusable dynamic buffer for 3D HUD overlays (Panel Chrome, Passthrough Dial, Microgesture Arrows)
    private val hudVertArray = FloatArray(600 * 3)
    private val hudVertBuffer: FloatBuffer = ByteBuffer
        .allocateDirect(hudVertArray.size * 4)
        .order(ByteOrder.nativeOrder())
        .asFloatBuffer()
    private var hudVaoId: Int = 0
    private var hudVboId: Int = 0

    @Volatile
    var isCameraXPassthroughActive: Boolean = false

    @Volatile
    var handPinchRatio: Float = 1.0f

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
    var sleepDimFactor: Float = 1.0f

    @Volatile
    var videoAspectRatio: Float = 16f / 9f

    @Volatile
    var photoViewer: com.manivr.vision.cinema.SpatialPhotoViewer? = null

    @Volatile
    var onGlSurfaceReady: (() -> Unit)? = null

    @Volatile
    var onEnvironmentChanged: ((EnvironmentMode) -> Unit)? = null

    @Volatile
    var onPassthroughFeedRequirementChanged: (() -> Unit)? = null

    @Volatile
    var grabbedPanel: SpatialPanel? = null

    private var lastPassthroughFeedNeeded: Boolean = false
    private var lastFrameNs: Long = 0L

    // Passthrough 3D Dial HUD state
    @Volatile
    private var passthroughDialValue: Float = 0f
    @Volatile
    private var passthroughDialLastUpdateMs: Long = 0L
    @Volatile
    private var passthroughDialHolding: Boolean = false

    // Palm recenter fill ring HUD state
    private val overlayLock = Any()
    private var palmRecenterActive: Boolean = false
    private var palmRecenterProgress: Float = 0f
    private val palmRecenterPos = FloatArray(3)

    // Microgesture directional indicator HUD state
    private var microHudActive: Boolean = false
    private var microHudDir: Int = 0
    private val microHudPos = FloatArray(3)
    private val tmpArcPt = FloatArray(3)
    private val tmpLocalMat = FloatArray(16)
    private val billboardMatrix = FloatArray(16)
    private val tmpVec4In = FloatArray(4)
    private val tmpVec4Out = FloatArray(4)
    private val tmpChromeXy = FloatArray(2)
    private val tmpChromeMetrics = FloatArray(4)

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
        hudVaoId = 0
        hudVboId = 0
        lastFrameNs = System.nanoTime()

        GLES30.glClearColor(0f, 0f, 0f, 1f)
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        GLES30.glDepthFunc(GLES30.GL_LEQUAL)

        videoShader = GlShaders.ExternalOESVideoShader()
        photoShader = GlShaders.Photo2DShader()
        nebulaShader = GlShaders.SpaceNebulaShader()
        moonShader = GlShaders.MoonSurfaceShader()
        oceanShader = GlShaders.StarryOceanShader()
        rainShader = GlShaders.CozyRainyNightShader()
        cinemaShader = GlShaders.CinemaHallShader()
        barrelShader = GlShaders.BarrelDistortionShader()
        reticleShader = GlShaders.ReticleAndRayShader()
        handSkeletonShader = GlShaders.HandSkeletonShader()
        initHandSkeletonGlBuffers()
        initHudGlBuffers()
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
        photoViewer?.syncTextureOnGlThread()

        // Periodic Ambilight color update in Ambilight-reactive worlds
        frameCounter++
        val needsAmbilight = cfg.environmentMode == EnvironmentMode.CINEMA_HALL ||
            cfg.environmentMode == EnvironmentMode.MOON_SURFACE ||
            cfg.environmentMode == EnvironmentMode.STARRY_OCEAN ||
            cfg.environmentMode == EnvironmentMode.COZY_RAINY_NIGHT
        if (needsAmbilight && frameCounter % 6 == 0) {
            sampleAmbilightFromPrimary()
        }

        orientationTracker.getHeadMatrix(headViewMatrix)
        orientationTracker.getForwardRay(forwardRay)
        updateQuickPeekIfActive()

        val nowNs = System.nanoTime()
        val dtSec = if (lastFrameNs == 0L) 0.016f else ((nowNs - lastFrameNs) * 1e-9f).coerceIn(0.001f, 0.05f)
        lastFrameNs = nowNs

        val headYaw = Math.toDegrees(atan2(forwardRay[0].toDouble(), -forwardRay[2].toDouble())).toFloat()
        val headPitch = Math.toDegrees(asin(forwardRay[1].coerceIn(-0.95f, 0.95f).toDouble())).toFloat()

        grabbedPanel?.let { grabbed ->
            if (grabbed.visible && !grabbed.isLocked) {
                grabbed.yawDeg = headYaw
                grabbed.pitchDeg = headPitch
            } else {
                grabbedPanel = null
            }
        }

        // Smooth lazy-follow head slerp for panels with [Follow Head] enabled
        val followAlpha = 1f - exp(-dtSec * 3.8f)
        for (panel in panels) {
            if (!panel.visible || !panel.followHead || panel.isLocked || grabbedPanel === panel) continue
            val dYaw = shortestAngleDeltaDeg(panel.yawDeg, headYaw)
            val dPitch = headPitch - panel.pitchDeg
            if (abs(dYaw) > 4.5f || abs(dPitch) > 3.5f) {
                panel.yawDeg = normalizeAngleDeg(panel.yawDeg + dYaw * followAlpha)
                panel.pitchDeg = (panel.pitchDeg + dPitch * followAlpha).coerceIn(-68f, 68f)
                if (panel.id == PRIMARY_PANEL_ID) {
                    primaryTiltDeg = panel.pitchDeg
                }
            }
        }

        // Update panel hover highlights (use active pointer ray if hand ray active, else head forward ray)
        computeActivePointerRay(forwardRay, tmpArcPt)
        for (panel in panels) {
            val hitContent = panel.intersectRay(rayOriginZero, tmpArcPt, hitUv)
            val hitChrome = if (panel.id != "cinema_subtitles") {
                panel.intersectChromeRay(rayOriginZero, tmpArcPt, tmpChromeXy)
            } else {
                SpatialPanel.ChromeZone.NONE
            }
            panel.hoveredChrome = hitChrome
            panel.borderHighlight = if ((hitContent || hitChrome != SpatialPanel.ChromeZone.NONE) && panel.id != PRIMARY_PANEL_ID) {
                0.9f
            } else if (hitChrome != SpatialPanel.ChromeZone.NONE && panel.id == PRIMARY_PANEL_ID) {
                0.7f
            } else {
                0f
            }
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
            EnvironmentMode.MOON_SURFACE -> {
                moonShader?.let { s ->
                    renderAmbilightSkybox(s.program, s.uMvpMatrix, s.uTime, s.uAmbilightColor, elapsedSec)
                }
            }
            EnvironmentMode.STARRY_OCEAN -> {
                oceanShader?.let { s ->
                    renderAmbilightSkybox(s.program, s.uMvpMatrix, s.uTime, s.uAmbilightColor, elapsedSec)
                }
            }
            EnvironmentMode.COZY_RAINY_NIGHT -> {
                rainShader?.let { s ->
                    renderAmbilightSkybox(s.program, s.uMvpMatrix, s.uTime, s.uAmbilightColor, elapsedSec)
                }
            }
            EnvironmentMode.PASSTHROUGH -> {
                // Rendered below via effectivePassthroughOpacity()
            }
        }
        val ptOpacity = effectivePassthroughOpacity()
        if (ptOpacity > 0.005f) {
            renderPassthroughBackground(
                eyeAspect = aspect,
                opacity = ptOpacity,
                blendWithEnv = cfg.environmentMode != EnvironmentMode.PASSTHROUGH
            )
        }

        // 2. Spatial Panels / VR180 / VR360 Screen
        renderSpatialPanels(eyeIndex, cfg)
        renderPanelChrome(cfg)

        // 2b. Interactive 3D Objects, Air Drawing, Balloon Pop Game & Radial App Ring
        interactive3DObjects.render(eyeViewMatrix, projMatrix, elapsedSec)
        airDrawingSystem?.render(eyeViewMatrix, projMatrix)
        balloonPopGame?.render(eyeViewMatrix, projMatrix, elapsedSec)
        radialAppRing.render(eyeViewMatrix, projMatrix)

        // 3. Live Hand Skeletons + Laser + Gaze Reticle + Spatial HUDs
        renderHandSkeletons(aspect, cfg)
        renderReticleAndRay()
        renderPassthroughDialHud()
        renderPalmRecenterHud()
        renderMicrogestureHud()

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

    private fun renderAmbilightSkybox(
        program: Int,
        uMvpMatrix: Int,
        uTime: Int,
        uAmbilightColor: Int,
        elapsedSec: Float
    ) {
        val mesh = skyboxSphere ?: return
        GLES30.glDepthMask(false)
        GLES30.glUseProgram(program)
        System.arraycopy(headViewMatrix, 0, modelMatrix, 0, 16)
        Matrix.multiplyMM(mvpMatrix, 0, projMatrix, 0, modelMatrix, 0)
        GLES30.glUniformMatrix4fv(uMvpMatrix, 1, false, mvpMatrix, 0)
        GLES30.glUniform1f(uTime, elapsedSec)
        GLES30.glUniform3f(
            uAmbilightColor,
            ambilightColor[0] * ambilightIntensity,
            ambilightColor[1] * ambilightIntensity,
            ambilightColor[2] * ambilightIntensity
        )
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

    private fun renderPassthroughBackground(
        eyeAspect: Float,
        opacity: Float,
        blendWithEnv: Boolean
    ) {
        val shader = videoShader ?: return
        val quad = passthroughQuad ?: return
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        if (blendWithEnv) {
            GLES30.glEnable(GLES30.GL_BLEND)
            GLES30.glBlendColor(0f, 0f, 0f, opacity.coerceIn(0f, 1f))
            GLES30.glBlendFunc(GLES30.GL_CONSTANT_ALPHA, GLES30.GL_ONE_MINUS_CONSTANT_ALPHA)
        }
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
        GLES30.glUniform1i(shader.uEyeSwap, 0)
        GLES30.glUniform1i(shader.uForce2D, 0)
        GLES30.glUniform2f(shader.uUvCropScale, 1f, 1f)
        GLES30.glUniform1f(shader.uContrast, 1f)
        GLES30.glUniform1f(shader.uSaturation, 1f)
        GLES30.glUniform1f(shader.uGamma, 1f)
        GLES30.glUniform1f(shader.uBrightness, if (blendWithEnv) 1.0f else opacity.coerceIn(0f, 1f))
        GLES30.glUniform1f(shader.uBorderHighlight, 0f)

        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, passthroughTexId)
        GLES30.glUniform1i(shader.uTexture, 0)
        quad.draw()
        if (blendWithEnv) {
            GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
            GLES30.glDisable(GLES30.GL_BLEND)
        }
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

    private fun initHudGlBuffers() {
        val vaos = IntArray(1)
        val vbos = IntArray(1)
        GLES30.glGenVertexArrays(1, vaos, 0)
        GLES30.glGenBuffers(1, vbos, 0)
        hudVaoId = vaos[0]
        hudVboId = vbos[0]

        GLES30.glBindVertexArray(hudVaoId)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, hudVboId)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, hudVertArray.size * 4, null, GLES30.GL_DYNAMIC_DRAW)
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
            var conf = 1.0f
            synchronized(handLock) {
                if (h < handCount) {
                    joints = handJoints[h]
                    isRight = handIsRight[h]
                    conf = handConfidence[h]
                }
            }
            val handPts = joints ?: continue
            val confAlpha = ((conf - 0.30f) / 0.58f).coerceIn(0.25f, 1.0f)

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
            val idx4 = 4 * 3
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

            // 24 vertices (GL_LINE_LOOP) for pinch-distance closing ring at thumb-index midpoint
            val pinchRatio = handPinchRatio
            val showPinchRing = h == 0 && pinchRatio < 0.90f
            val ringSegs = 24
            if (showPinchRing) {
                val tx = (handPts[idx4] - 0.5f) * 2f * halfW
                val ty = (0.5f - handPts[idx4 + 1]) * 2f * halfH
                val tz = depth + handPts[idx4 + 2] * 0.3f
                val mx = (ix + tx) * 0.5f
                val my = (iy + ty) * 0.5f
                val mz = (iz + tz) * 0.5f
                val tClose = ((pinchRatio - 0.36f) / (0.90f - 0.36f)).coerceIn(0f, 1f)
                val ringRadius = 0.011f + tClose * 0.046f
                for (s in 0 until ringSegs) {
                    val ang = (2.0 * Math.PI * s / ringSegs).toFloat()
                    handVertArray[vIdx++] = mx + cos(ang) * ringRadius
                    handVertArray[vIdx++] = my + sin(ang) * ringRadius
                    handVertArray[vIdx++] = mz
                }
            }

            handVertBuffer.clear()
            handVertBuffer.put(handVertArray, 0, vIdx)
            handVertBuffer.flip()
            GLES30.glBufferSubData(GLES30.GL_ARRAY_BUFFER, 0, vIdx * 4, handVertBuffer)

            // Cyan for right hand, Magenta for left hand
            val r = if (isRight) 0.0f else 1.0f
            val g = if (isRight) 0.90f else 0.25f
            val bCol = if (isRight) 1.0f else 0.90f

            // Draw bones (confidence-interpolated opacity)
            GLES30.glUniform1i(shader.uIsPoint, 0)
            GLES30.glUniform4f(shader.uColor, r, g, bCol, 0.85f * confAlpha)
            GLES30.glDrawArrays(GLES30.GL_LINES, 0, 42)

            // Draw joints (confidence-interpolated opacity)
            GLES30.glUniform1i(shader.uIsPoint, 1)
            GLES30.glUniform1f(shader.uPointSize, 16f)
            GLES30.glUniform4f(shader.uColor, r, g, bCol, 0.98f * confAlpha)
            GLES30.glDrawArrays(GLES30.GL_POINTS, 42, 21)

            // Draw laser ray + pinch closing ring from primary hand (#0)
            if (h == 0) {
                GLES30.glUniform1i(shader.uIsPoint, 0)
                GLES30.glUniform4f(shader.uColor, 0.35f, 0.94f, 1.0f, 0.72f * confAlpha)
                GLES30.glDrawArrays(GLES30.GL_LINES, 63, 2)

                if (showPinchRing) {
                    val closeProgress = (1f - ((pinchRatio - 0.36f) / (0.90f - 0.36f)).coerceIn(0f, 1f))
                    val pr = 0.35f + 0.65f * closeProgress
                    val pg = 0.92f + 0.08f * closeProgress
                    val pb = 1.0f
                    GLES30.glUniform4f(shader.uColor, pr, pg, pb, (0.35f + 0.60f * closeProgress) * confAlpha)
                    GLES30.glDrawArrays(GLES30.GL_LINE_LOOP, 65, ringSegs)
                }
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
            if (!panel.visible || panel.oesTextureId == 0 || panel.isTransparent || panel.opacity < 0.99f) continue
            drawSinglePanel(shader, panel, cfg, eyeIndex)
        }

        // Pass 2: Transparent / semi-transparent panels (subtitles, glass UI, per-panel opacity 40%-99%)
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glDepthMask(false)
        for (panel in panels) {
            if (!panel.visible || panel.oesTextureId == 0) continue
            if (!panel.isTransparent && panel.opacity >= 0.99f) continue
            if (!panel.isTransparent) {
                GLES30.glBlendColor(0f, 0f, 0f, panel.opacity.coerceIn(0.4f, 1.0f))
                GLES30.glBlendFunc(GLES30.GL_CONSTANT_ALPHA, GLES30.GL_ONE_MINUS_CONSTANT_ALPHA)
            } else {
                GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
            }
            drawSinglePanel(shader, panel, cfg, eyeIndex)
        }
        GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        GLES30.glDepthMask(true)
        GLES30.glDisable(GLES30.GL_BLEND)
    }

    private fun drawSinglePanel(
        shader: GlShaders.ExternalOESVideoShader,
        panel: SpatialPanel,
        cfg: VrConfig,
        eyeIndex: Int
    ) {
        val isPrimary = panel.id == PRIMARY_PANEL_ID
        val pv = photoViewer
        if (isPrimary && pv != null && pv.isPhotoActive && pv.glTextureId != 0) {
            drawPhotoOnPrimaryPanel(panel, pv, cfg, eyeIndex)
            GLES30.glUseProgram(shader.program)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glUniform1i(shader.uTexture, 0)
            GLES30.glUniform1i(shader.uEyeIndex, eyeIndex)
            return
        }

        val mesh: GlMesh
        val effectiveStereoMode: Int
        var cropX = 1f
        var cropY = 1f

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
                val baseW = 3.2f * cfg.screenScale
                val srcAspect = videoAspectRatio.coerceIn(0.5f, 2.8f)
                val targetAspect = when (cfg.aspectRatioMode) {
                    AspectRatioMode.AUTO -> srcAspect
                    AspectRatioMode.STRETCH_FILL -> 16f / 9f
                    AspectRatioMode.RATIO_16_9,
                    AspectRatioMode.CINEMASCOPE_21_9,
                    AspectRatioMode.RATIO_4_3 -> cfg.aspectRatioMode.ratio
                }
                if (cfg.aspectRatioMode != AspectRatioMode.AUTO &&
                    cfg.aspectRatioMode != AspectRatioMode.STRETCH_FILL &&
                    abs(srcAspect - targetAspect) > 0.02f
                ) {
                    if (srcAspect < targetAspect) {
                        cropY = (srcAspect / targetAspect).coerceIn(0.4f, 1.0f)
                    } else {
                        cropX = (targetAspect / srcAspect).coerceIn(0.4f, 1.0f)
                    }
                }
                panel.distanceM = cfg.screenDistanceM
                panel.pitchDeg = primaryTiltDeg
                panel.widthM = baseW
                panel.heightM = (baseW / targetAspect).coerceIn(0.8f, 3.8f)
                panel.curvatureDeg = if (cfg.projectionMode == ProjectionMode.FLAT_2D) 0f else primaryCurvatureDeg
                effectiveStereoMode = when (cfg.projectionMode) {
                    ProjectionMode.SBS_3D -> GlShaders.ExternalOESVideoShader.STEREO_SBS
                    ProjectionMode.OU_3D -> GlShaders.ExternalOESVideoShader.STEREO_OU
                    else -> panel.stereoMode
                }
            } else {
                effectiveStereoMode = panel.stereoMode
            }
            mesh = panel.getOrUpdateMesh()
            panel.computeRenderMatrix(modelMatrix)
        }

        Matrix.multiplyMM(tempMatrix, 0, eyeViewMatrix, 0, modelMatrix, 0)
        Matrix.multiplyMM(mvpMatrix, 0, projMatrix, 0, tempMatrix, 0)

        GLES30.glUniformMatrix4fv(shader.uMvpMatrix, 1, false, mvpMatrix, 0)
        GLES30.glUniformMatrix4fv(shader.uTexMatrix, 1, false, panel.texMatrix, 0)
        GLES30.glUniform1i(shader.uStereoMode, effectiveStereoMode)
        GLES30.glUniform1i(shader.uEyeSwap, if (isPrimary && cfg.eyeSwap) 1 else 0)
        GLES30.glUniform1i(shader.uForce2D, if (isPrimary && cfg.force2D) 1 else 0)
        GLES30.glUniform2f(shader.uUvCropScale, cropX, cropY)
        GLES30.glUniform1f(shader.uContrast, if (isPrimary) cfg.cinemaContrast else 1f)
        GLES30.glUniform1f(shader.uSaturation, if (isPrimary) cfg.cinemaSaturation else 1f)
        GLES30.glUniform1f(shader.uGamma, if (isPrimary) cfg.cinemaGamma else 1f)
        GLES30.glUniform1f(shader.uBrightness, panel.brightness)
        GLES30.glUniform1f(shader.uBorderHighlight, panel.borderHighlight)

        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, panel.oesTextureId)
        mesh.draw()
    }

    private fun drawPhotoOnPrimaryPanel(
        panel: SpatialPanel,
        pv: com.manivr.vision.cinema.SpatialPhotoViewer,
        cfg: VrConfig,
        eyeIndex: Int
    ) {
        val pShader = photoShader ?: return
        val mode = pv.viewMode
        val mesh: GlMesh
        val stereoMode: Int

        if (mode == com.manivr.vision.cinema.SpatialPhotoViewer.PhotoViewMode.VR_180 ||
            mode == com.manivr.vision.cinema.SpatialPhotoViewer.PhotoViewMode.PANORAMA_360
        ) {
            Matrix.setIdentityM(modelMatrix, 0)
            mesh = if (mode == com.manivr.vision.cinema.SpatialPhotoViewer.PhotoViewMode.VR_180) vr180Dome!! else vr360Sphere!!
            stereoMode = if (mode == com.manivr.vision.cinema.SpatialPhotoViewer.PhotoViewMode.VR_180) {
                GlShaders.ExternalOESVideoShader.STEREO_SBS
            } else {
                GlShaders.ExternalOESVideoShader.STEREO_MONO
            }
        } else {
            val baseW = 3.2f * cfg.screenScale
            val pAspect = pv.photoAspectRatio.coerceIn(0.45f, 2.8f)
            panel.distanceM = cfg.screenDistanceM
            panel.pitchDeg = primaryTiltDeg
            panel.widthM = baseW
            panel.heightM = (baseW / pAspect).coerceIn(0.9f, 3.6f)
            panel.curvatureDeg = primaryCurvatureDeg.coerceAtLeast(28f)
            mesh = panel.getOrUpdateMesh()
            panel.computeRenderMatrix(modelMatrix)
            stereoMode = if (mode == com.manivr.vision.cinema.SpatialPhotoViewer.PhotoViewMode.SBS_3D) {
                GlShaders.ExternalOESVideoShader.STEREO_SBS
            } else {
                GlShaders.ExternalOESVideoShader.STEREO_MONO
            }
        }

        Matrix.multiplyMM(tempMatrix, 0, eyeViewMatrix, 0, modelMatrix, 0)
        Matrix.multiplyMM(mvpMatrix, 0, projMatrix, 0, tempMatrix, 0)

        GLES30.glUseProgram(pShader.program)
        GLES30.glUniformMatrix4fv(pShader.uMvpMatrix, 1, false, mvpMatrix, 0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, pv.glTextureId)
        GLES30.glUniform1i(pShader.uTexture, 0)
        GLES30.glUniform1i(pShader.uEyeIndex, eyeIndex)
        GLES30.glUniform1i(pShader.uStereoMode, stereoMode)
        GLES30.glUniform1i(pShader.uEyeSwap, if (cfg.eyeSwap) 1 else 0)
        GLES30.glUniform1i(pShader.uForce2D, if (cfg.force2D) 1 else 0)
        GLES30.glUniform1f(pShader.uZoom, pv.zoom)
        GLES30.glUniform2f(pShader.uPanOffset, pv.panX, pv.panY)
        GLES30.glUniform1f(pShader.uBrightness, panel.brightness)
        GLES30.glUniform1f(pShader.uBorderHighlight, panel.borderHighlight)
        mesh.draw()
    }

    private fun renderPanelChrome(cfg: VrConfig) {
        val shader = handSkeletonShader ?: return
        if (hudVaoId == 0 || hudVboId == 0) return

        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glUseProgram(shader.program)
        GLES30.glUniform1i(shader.uIsPoint, 0)
        GLES30.glBindVertexArray(hudVaoId)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, hudVboId)

        val metrics = tmpChromeMetrics
        for (panel in panels) {
            if (!panel.visible) continue
            if (panel.id == "cinema_subtitles") continue
            if (panel.id == PRIMARY_PANEL_ID &&
                (cfg.projectionMode == ProjectionMode.VR_180 || cfg.projectionMode == ProjectionMode.VR_360)
            ) continue

            panel.computeModelMatrix(tmpLocalMat)
            Matrix.multiplyMM(tempMatrix, 0, eyeViewMatrix, 0, tmpLocalMat, 0)
            Matrix.multiplyMM(mvpMatrix, 0, projMatrix, 0, tempMatrix, 0)
            GLES30.glUniformMatrix4fv(shader.uMvpMatrix, 1, false, mvpMatrix, 0)

            val halfW = panel.widthM * 0.5f
            val halfH = panel.heightM * 0.5f
            val hovered = panel.hoveredChrome
            val isPanelHovered = panel.borderHighlight > 0.05f || hovered != SpatialPanel.ChromeZone.NONE || grabbedPanel === panel

            // 1. Bottom Grab Bar (glowing pill below every active panel)
            val barHalfW = minOf(halfW * 0.65f, 0.34f).coerceAtLeast(0.14f)
            val barY = -halfH - 0.075f
            val barHalfH = 0.022f
            val barSegs = if (panel.curvatureDeg > 1f) 8 else 1
            var vIdx = 0
            // Pill quad strip (2 triangles per segment)
            for (s in 0 until barSegs) {
                val x0 = -barHalfW + (2f * barHalfW * s / barSegs)
                val x1 = -barHalfW + (2f * barHalfW * (s + 1) / barSegs)
                vIdx = emitArcQuad(panel, x0, x1, barY - barHalfH, barY + barHalfH, vIdx)
            }
            val barVertCount = vIdx / 3
            uploadHudVerts(vIdx)
            val grabActive = hovered == SpatialPanel.ChromeZone.GRAB_BAR || grabbedPanel === panel
            when {
                panel.isLocked -> GLES30.glUniform4f(shader.uColor, 1.0f, 0.72f, 0.22f, if (grabActive) 0.90f else 0.48f)
                grabActive -> GLES30.glUniform4f(shader.uColor, 0.55f, 0.97f, 1.0f, 0.95f)
                isPanelHovered -> GLES30.glUniform4f(shader.uColor, 0.35f, 0.85f, 1.0f, 0.72f)
                else -> GLES30.glUniform4f(shader.uColor, 0.35f, 0.78f, 0.96f, 0.38f)
            }
            GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, barVertCount)

            // 2. 4 Corner L-Brackets on hovered panels
            if (isPanelHovered || panel.isResizing) {
                val pad = 0.026f
                val arm = minOf(0.11f, minOf(halfW, halfH) * 0.35f).coerceAtLeast(0.055f)
                val corners = arrayOf(
                    Triple(-halfW - pad, halfH + pad, SpatialPanel.ChromeZone.CORNER_TL),
                    Triple(halfW + pad, halfH + pad, SpatialPanel.ChromeZone.CORNER_TR),
                    Triple(-halfW - pad, -halfH - pad, SpatialPanel.ChromeZone.CORNER_BL),
                    Triple(halfW + pad, -halfH - pad, SpatialPanel.ChromeZone.CORNER_BR)
                )
                GLES30.glLineWidth(6f)
                for ((cx, cy, zone) in corners) {
                    val sx = if (cx < 0f) 1f else -1f
                    val sy = if (cy < 0f) 1f else -1f
                    var cIdx = 0
                    cIdx = emitArcLine(panel, cx, cy, cx + sx * arm, cy, cIdx)
                    cIdx = emitArcLine(panel, cx, cy, cx, cy + sy * arm, cIdx)
                    uploadHudVerts(cIdx)
                    val activeCorner = hovered == zone || panel.isResizing
                    if (activeCorner) {
                        GLES30.glUniform4f(shader.uColor, 0.85f, 0.98f, 1.0f, 0.98f)
                    } else {
                        GLES30.glUniform4f(shader.uColor, 0.35f, 0.88f, 1.0f, 0.72f)
                    }
                    GLES30.glDrawArrays(GLES30.GL_LINES, 0, cIdx / 3)
                }
            }

            // 3. Per-Panel Top Action Strip ([Lock], [Follow], [Opacity], [Theater], [Layout], [Close])
            if (isPanelHovered || panel.isLocked || panel.followHead) {
                panel.actionStripMetrics(metrics)
                val btnW = metrics[0]
                val gap = metrics[1]
                val startX = metrics[2]
                val centerY = metrics[3]
                val btnHalfW = btnW * 0.48f
                val btnHalfH = 0.044f
                val step = btnW + gap

                val zones = arrayOf(
                    SpatialPanel.ChromeZone.ACTION_LOCK,
                    SpatialPanel.ChromeZone.ACTION_FOLLOW,
                    SpatialPanel.ChromeZone.ACTION_OPACITY,
                    SpatialPanel.ChromeZone.ACTION_THEATER,
                    SpatialPanel.ChromeZone.ACTION_LAYOUT,
                    SpatialPanel.ChromeZone.ACTION_CLOSE
                )

                for (i in zones.indices) {
                    val bx = startX + i * step
                    val zone = zones[i]
                    val isBtnHovered = hovered == zone

                    // Button pill background
                    var qIdx = emitArcQuad(panel, bx - btnHalfW, bx + btnHalfW, centerY - btnHalfH, centerY + btnHalfH, 0)
                    uploadHudVerts(qIdx)
                    when (zone) {
                        SpatialPanel.ChromeZone.ACTION_LOCK -> {
                            if (panel.isLocked) GLES30.glUniform4f(shader.uColor, 0.95f, 0.65f, 0.15f, if (isBtnHovered) 0.92f else 0.72f)
                            else GLES30.glUniform4f(shader.uColor, 0.14f, 0.22f, 0.34f, if (isBtnHovered) 0.88f else 0.62f)
                        }
                        SpatialPanel.ChromeZone.ACTION_FOLLOW -> {
                            if (panel.followHead) GLES30.glUniform4f(shader.uColor, 0.16f, 0.76f, 0.86f, if (isBtnHovered) 0.92f else 0.72f)
                            else GLES30.glUniform4f(shader.uColor, 0.14f, 0.22f, 0.34f, if (isBtnHovered) 0.88f else 0.62f)
                        }
                        SpatialPanel.ChromeZone.ACTION_THEATER -> {
                            if (isTheaterModeActive) GLES30.glUniform4f(shader.uColor, 0.52f, 0.34f, 0.92f, if (isBtnHovered) 0.92f else 0.75f)
                            else GLES30.glUniform4f(shader.uColor, 0.14f, 0.22f, 0.34f, if (isBtnHovered) 0.88f else 0.62f)
                        }
                        SpatialPanel.ChromeZone.ACTION_LAYOUT -> {
                            if (cfg.workspaceLayoutMode == WorkspaceLayoutMode.CURVED_CAROUSEL) {
                                GLES30.glUniform4f(shader.uColor, 0.20f, 0.68f, 0.94f, if (isBtnHovered) 0.92f else 0.72f)
                            } else {
                                GLES30.glUniform4f(shader.uColor, 0.14f, 0.22f, 0.34f, if (isBtnHovered) 0.88f else 0.62f)
                            }
                        }
                        SpatialPanel.ChromeZone.ACTION_CLOSE -> {
                            GLES30.glUniform4f(shader.uColor, 0.78f, 0.22f, 0.26f, if (isBtnHovered) 0.95f else 0.68f)
                        }
                        else -> {
                            GLES30.glUniform4f(shader.uColor, 0.14f, 0.22f, 0.34f, if (isBtnHovered) 0.88f else 0.62f)
                        }
                    }
                    GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, qIdx / 3)

                    // Vector icon inside button
                    val rIcon = minOf(btnHalfW, btnHalfH) * 0.56f
                    var lIdx = 0
                    when (zone) {
                        SpatialPanel.ChromeZone.ACTION_LOCK -> {
                            // Padlock body + shackle
                            lIdx = emitArcBox(panel, bx, centerY - rIcon * 0.25f, rIcon * 0.75f, rIcon * 0.55f, lIdx)
                            lIdx = emitArcLine(panel, bx - rIcon * 0.45f, centerY + rIcon * 0.3f, bx - rIcon * 0.45f, centerY + rIcon * 0.85f, lIdx)
                            lIdx = emitArcLine(panel, bx - rIcon * 0.45f, centerY + rIcon * 0.85f, bx + rIcon * 0.45f, centerY + rIcon * 0.85f, lIdx)
                            lIdx = emitArcLine(panel, bx + rIcon * 0.45f, centerY + rIcon * 0.85f, bx + rIcon * 0.45f, centerY + rIcon * 0.3f, lIdx)
                        }
                        SpatialPanel.ChromeZone.ACTION_FOLLOW -> {
                            // Target / Gaze crosshair + diamond
                            lIdx = emitArcLine(panel, bx - rIcon, centerY, bx + rIcon, centerY, lIdx)
                            lIdx = emitArcLine(panel, bx, centerY - rIcon, bx, centerY + rIcon, lIdx)
                            lIdx = emitArcBox(panel, bx, centerY, rIcon * 0.55f, rIcon * 0.55f, lIdx)
                        }
                        SpatialPanel.ChromeZone.ACTION_OPACITY -> {
                            // Outer box + fill proportional to panel.opacity (40%..100%)
                            lIdx = emitArcBox(panel, bx, centerY, rIcon * 0.85f, rIcon * 0.70f, lIdx)
                            val fillW = rIcon * 1.50f * panel.opacity.coerceIn(0.4f, 1.0f)
                            val xLeft = bx - rIcon * 0.75f
                            lIdx = emitArcLine(panel, xLeft, centerY, xLeft + fillW, centerY, lIdx)
                            lIdx = emitArcLine(panel, xLeft, centerY + rIcon * 0.3f, xLeft + fillW, centerY + rIcon * 0.3f, lIdx)
                            lIdx = emitArcLine(panel, xLeft, centerY - rIcon * 0.3f, xLeft + fillW, centerY - rIcon * 0.3f, lIdx)
                        }
                        SpatialPanel.ChromeZone.ACTION_THEATER -> {
                            // Widescreen cinema frame
                            lIdx = emitArcBox(panel, bx, centerY, rIcon * 1.05f, rIcon * 0.65f, lIdx)
                            lIdx = emitArcLine(panel, bx - rIcon * 0.45f, centerY, bx + rIcon * 0.45f, centerY, lIdx)
                        }
                        SpatialPanel.ChromeZone.ACTION_LAYOUT -> {
                            // 3-panel carousel / float icon
                            lIdx = emitArcBox(panel, bx, centerY, rIcon * 0.32f, rIcon * 0.68f, lIdx)
                            lIdx = emitArcLine(panel, bx - rIcon * 0.85f, centerY - rIcon * 0.55f, bx - rIcon * 0.85f, centerY + rIcon * 0.55f, lIdx)
                            lIdx = emitArcLine(panel, bx + rIcon * 0.85f, centerY - rIcon * 0.55f, bx + rIcon * 0.85f, centerY + rIcon * 0.55f, lIdx)
                        }
                        SpatialPanel.ChromeZone.ACTION_CLOSE -> {
                            // X mark
                            lIdx = emitArcLine(panel, bx - rIcon * 0.65f, centerY - rIcon * 0.65f, bx + rIcon * 0.65f, centerY + rIcon * 0.65f, lIdx)
                            lIdx = emitArcLine(panel, bx - rIcon * 0.65f, centerY + rIcon * 0.65f, bx + rIcon * 0.65f, centerY - rIcon * 0.65f, lIdx)
                        }
                        else -> Unit
                    }
                    if (lIdx > 0) {
                        uploadHudVerts(lIdx)
                        GLES30.glLineWidth(4.5f)
                        GLES30.glUniform4f(shader.uColor, 0.96f, 0.99f, 1.0f, if (isBtnHovered) 1.0f else 0.88f)
                        GLES30.glDrawArrays(GLES30.GL_LINES, 0, lIdx / 3)
                    }
                }
            }
        }

        GLES30.glBindVertexArray(0)
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        GLES30.glDisable(GLES30.GL_BLEND)
    }

    private fun renderPassthroughDialHud() {
        val now = System.currentTimeMillis()
        val elapsed = now - passthroughDialLastUpdateMs
        if (!passthroughDialHolding && (passthroughDialLastUpdateMs == 0L || elapsed > 1200L)) return

        val fadeAlpha = if (passthroughDialHolding || elapsed < 800L) {
            1.0f
        } else {
            (1.0f - (elapsed - 800L) / 400f).coerceIn(0f, 1f)
        }
        if (fadeAlpha <= 0.02f) return

        val rShader = reticleShader ?: return
        val rQuad = reticleQuad ?: return
        val hShader = handSkeletonShader ?: return

        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)

        // 1. Circular arc ring in head space
        GLES30.glUseProgram(rShader.program)
        Matrix.setIdentityM(modelMatrix, 0)
        Matrix.translateM(modelMatrix, 0, 0f, -0.09f, -1.42f)
        Matrix.scaleM(modelMatrix, 0, 4.4f, 4.4f, 1f)
        Matrix.multiplyMM(mvpMatrix, 0, projMatrix, 0, modelMatrix, 0)
        GLES30.glUniformMatrix4fv(rShader.uMvpMatrix, 1, false, mvpMatrix, 0)
        GLES30.glUniform1i(rShader.uIsRay, 0)
        GLES30.glUniform1f(rShader.uProgress, passthroughDialValue.coerceIn(0f, 1f))
        GLES30.glUniform4f(rShader.uColor, 0.30f, 0.92f, 1.0f, 0.92f * fadeAlpha)
        rQuad.draw()

        // 2. Percentage 7-segment digits + outer dial ticks
        if (hudVaoId != 0 && hudVboId != 0) {
            GLES30.glUseProgram(hShader.program)
            Matrix.setIdentityM(modelMatrix, 0)
            Matrix.translateM(modelMatrix, 0, 0f, -0.09f, -1.41f)
            Matrix.multiplyMM(mvpMatrix, 0, projMatrix, 0, modelMatrix, 0)
            GLES30.glUniformMatrix4fv(hShader.uMvpMatrix, 1, false, mvpMatrix, 0)
            GLES30.glUniform1i(hShader.uIsPoint, 0)
            GLES30.glBindVertexArray(hudVaoId)
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, hudVboId)

            var idx = 0
            // 10 dial tick marks around ring
            val tickR1 = 0.118f
            val tickR2 = 0.132f
            for (t in 0 until 10) {
                val ang = (Math.PI * 0.5 - (2.0 * Math.PI * t / 10.0)).toFloat()
                val ca = cos(ang)
                val sa = sin(ang)
                idx = emitHudLine(ca * tickR1, sa * tickR1, 0f, ca * tickR2, sa * tickR2, 0f, idx)
            }
            // Percentage integer digits (0..100%)
            val pct = (passthroughDialValue * 100f).roundToInt().coerceIn(0, 100)
            val text = "$pct%"
            val charW = 0.024f
            val charH = 0.040f
            val spacing = 0.032f
            val startX = -((text.length - 1) * spacing) * 0.5f
            for (ci in text.indices) {
                val cx = startX + ci * spacing
                idx = emitVectorChar(text[ci], cx, 0f, charW, charH, idx)
            }
            uploadHudVerts(idx)
            GLES30.glLineWidth(4.5f)
            GLES30.glUniform4f(hShader.uColor, 0.94f, 0.99f, 1.0f, 0.95f * fadeAlpha)
            GLES30.glDrawArrays(GLES30.GL_LINES, 0, idx / 3)
            GLES30.glBindVertexArray(0)
        }

        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        GLES30.glDisable(GLES30.GL_BLEND)
    }

    private fun renderPalmRecenterHud() {
        val active: Boolean
        val prog: Float
        val px: Float
        val py: Float
        val pz: Float
        synchronized(overlayLock) {
            active = palmRecenterActive
            prog = palmRecenterProgress
            px = palmRecenterPos[0]
            py = palmRecenterPos[1]
            pz = palmRecenterPos[2]
        }
        if (!active) return
        val shader = reticleShader ?: return
        val quad = reticleQuad ?: return

        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glUseProgram(shader.program)

        Matrix.setIdentityM(modelMatrix, 0)
        Matrix.translateM(modelMatrix, 0, px, py, pz)
        // Cancel head rotation so ring billboards cleanly toward user
        val hv = headViewMatrix
        tempMatrix[0] = hv[0]; tempMatrix[1] = hv[4]; tempMatrix[2] = hv[8]; tempMatrix[3] = 0f
        tempMatrix[4] = hv[1]; tempMatrix[5] = hv[5]; tempMatrix[6] = hv[9]; tempMatrix[7] = 0f
        tempMatrix[8] = hv[2]; tempMatrix[9] = hv[6]; tempMatrix[10] = hv[10]; tempMatrix[11] = 0f
        tempMatrix[12] = 0f; tempMatrix[13] = 0f; tempMatrix[14] = 0f; tempMatrix[15] = 1f
        Matrix.multiplyMM(billboardMatrix, 0, modelMatrix, 0, tempMatrix, 0)
        Matrix.scaleM(billboardMatrix, 0, 3.6f, 3.6f, 1f)
        Matrix.multiplyMM(tempMatrix, 0, eyeViewMatrix, 0, billboardMatrix, 0)
        Matrix.multiplyMM(mvpMatrix, 0, projMatrix, 0, tempMatrix, 0)

        GLES30.glUniformMatrix4fv(shader.uMvpMatrix, 1, false, mvpMatrix, 0)
        GLES30.glUniform1i(shader.uIsRay, 0)
        GLES30.glUniform1f(shader.uProgress, prog)
        GLES30.glUniform4f(shader.uColor, 0.25f, 0.96f, 0.72f, 0.96f)
        quad.draw()

        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        GLES30.glDisable(GLES30.GL_BLEND)
    }

    private fun renderMicrogestureHud() {
        val active: Boolean
        val dirOrd: Int
        val px: Float
        val py: Float
        val pz: Float
        synchronized(overlayLock) {
            active = microHudActive
            dirOrd = microHudDir
            px = microHudPos[0]
            py = microHudPos[1]
            pz = microHudPos[2]
        }
        if (!active || hudVaoId == 0 || hudVboId == 0) return
        val shader = handSkeletonShader ?: return

        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glUseProgram(shader.program)
        GLES30.glUniform1i(shader.uIsPoint, 0)
        GLES30.glBindVertexArray(hudVaoId)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, hudVboId)

        Matrix.setIdentityM(modelMatrix, 0)
        Matrix.translateM(modelMatrix, 0, px, py + 0.08f, pz)
        Matrix.multiplyMM(tempMatrix, 0, eyeViewMatrix, 0, modelMatrix, 0)
        Matrix.multiplyMM(mvpMatrix, 0, projMatrix, 0, tempMatrix, 0)
        GLES30.glUniformMatrix4fv(shader.uMvpMatrix, 1, false, mvpMatrix, 0)

        // Draw 4 subtle directional chevrons (1=LEFT, 2=RIGHT, 3=UP, 4=DOWN)
        val r = 0.055f
        val chev = 0.018f
        val dirs = arrayOf(
            floatArrayOf(-r, 0f, -r + chev, chev, -r + chev, -chev), // LEFT
            floatArrayOf(r, 0f, r - chev, chev, r - chev, -chev),     // RIGHT
            floatArrayOf(0f, r, -chev, r - chev, chev, r - chev),     // UP
            floatArrayOf(0f, -r, -chev, -r + chev, chev, -r + chev)   // DOWN
        )
        GLES30.glLineWidth(5f)
        for (i in dirs.indices) {
            val d = dirs[i]
            var idx = 0
            idx = emitHudLine(d[0], d[1], 0f, d[2], d[3], 0f, idx)
            idx = emitHudLine(d[0], d[1], 0f, d[4], d[5], 0f, idx)
            uploadHudVerts(idx)
            val isHighlighted = (dirOrd == i + 1)
            if (isHighlighted) {
                GLES30.glUniform4f(shader.uColor, 1.0f, 0.88f, 0.25f, 0.98f)
            } else {
                GLES30.glUniform4f(shader.uColor, 0.35f, 0.90f, 1.0f, 0.52f)
            }
            GLES30.glDrawArrays(GLES30.GL_LINES, 0, idx / 3)
        }

        GLES30.glBindVertexArray(0)
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        GLES30.glDisable(GLES30.GL_BLEND)
    }

    private fun emitArcQuad(panel: SpatialPanel, x0: Float, x1: Float, y0: Float, y1: Float, startIdx: Int): Int {
        var idx = startIdx
        panel.localArcTo3D(x0, y0, tmpArcPt); val x00 = tmpArcPt[0]; val y00 = tmpArcPt[1]; val z00 = tmpArcPt[2]
        panel.localArcTo3D(x1, y0, tmpArcPt); val x10 = tmpArcPt[0]; val y10 = tmpArcPt[1]; val z10 = tmpArcPt[2]
        panel.localArcTo3D(x1, y1, tmpArcPt); val x11 = tmpArcPt[0]; val y11 = tmpArcPt[1]; val z11 = tmpArcPt[2]
        panel.localArcTo3D(x0, y1, tmpArcPt); val x01 = tmpArcPt[0]; val y01 = tmpArcPt[1]; val z01 = tmpArcPt[2]
        hudVertArray[idx++] = x00; hudVertArray[idx++] = y00; hudVertArray[idx++] = z00
        hudVertArray[idx++] = x10; hudVertArray[idx++] = y10; hudVertArray[idx++] = z10
        hudVertArray[idx++] = x11; hudVertArray[idx++] = y11; hudVertArray[idx++] = z11
        hudVertArray[idx++] = x00; hudVertArray[idx++] = y00; hudVertArray[idx++] = z00
        hudVertArray[idx++] = x11; hudVertArray[idx++] = y11; hudVertArray[idx++] = z11
        hudVertArray[idx++] = x01; hudVertArray[idx++] = y01; hudVertArray[idx++] = z01
        return idx
    }

    private fun emitArcLine(panel: SpatialPanel, x0: Float, y0: Float, x1: Float, y1: Float, startIdx: Int): Int {
        var idx = startIdx
        panel.localArcTo3D(x0, y0, tmpArcPt)
        hudVertArray[idx++] = tmpArcPt[0]; hudVertArray[idx++] = tmpArcPt[1]; hudVertArray[idx++] = tmpArcPt[2]
        panel.localArcTo3D(x1, y1, tmpArcPt)
        hudVertArray[idx++] = tmpArcPt[0]; hudVertArray[idx++] = tmpArcPt[1]; hudVertArray[idx++] = tmpArcPt[2]
        return idx
    }

    private fun emitArcBox(panel: SpatialPanel, cx: Float, cy: Float, rx: Float, ry: Float, startIdx: Int): Int {
        var idx = startIdx
        idx = emitArcLine(panel, cx - rx, cy - ry, cx + rx, cy - ry, idx)
        idx = emitArcLine(panel, cx + rx, cy - ry, cx + rx, cy + ry, idx)
        idx = emitArcLine(panel, cx + rx, cy + ry, cx - rx, cy + ry, idx)
        idx = emitArcLine(panel, cx - rx, cy + ry, cx - rx, cy - ry, idx)
        return idx
    }

    private fun emitHudLine(x0: Float, y0: Float, z0: Float, x1: Float, y1: Float, z1: Float, startIdx: Int): Int {
        var idx = startIdx
        hudVertArray[idx++] = x0; hudVertArray[idx++] = y0; hudVertArray[idx++] = z0
        hudVertArray[idx++] = x1; hudVertArray[idx++] = y1; hudVertArray[idx++] = z1
        return idx
    }

    private fun emitVectorChar(ch: Char, cx: Float, cy: Float, w: Float, h: Float, startIdx: Int): Int {
        var idx = startIdx
        val hw = w * 0.5f
        val hh = h * 0.5f
        if (ch == '%') {
            idx = emitHudLine(cx - hw, cy - hh, 0f, cx + hw, cy + hh, 0f, idx)
            idx = emitHudLine(cx - hw, cy + hh, 0f, cx - hw * 0.3f, cy + hh * 0.5f, 0f, idx)
            idx = emitHudLine(cx + hw * 0.3f, cy - hh * 0.5f, 0f, cx + hw, cy - hh, 0f, idx)
            return idx
        }
        // 7-segment bitmask: a(top)=1, b(tr)=2, c(br)=4, d(bot)=8, e(bl)=16, f(tl)=32, g(mid)=64
        val mask = when (ch) {
            '0' -> 0b0111111
            '1' -> 0b0000110
            '2' -> 0b1011011
            '3' -> 0b1001111
            '4' -> 0b1100110
            '5' -> 0b1101101
            '6' -> 0b1111101
            '7' -> 0b0000111
            '8' -> 0b1111111
            '9' -> 0b1101111
            else -> 0
        }
        if ((mask and 1) != 0) idx = emitHudLine(cx - hw, cy + hh, 0f, cx + hw, cy + hh, 0f, idx)
        if ((mask and 2) != 0) idx = emitHudLine(cx + hw, cy + hh, 0f, cx + hw, cy, 0f, idx)
        if ((mask and 4) != 0) idx = emitHudLine(cx + hw, cy, 0f, cx + hw, cy - hh, 0f, idx)
        if ((mask and 8) != 0) idx = emitHudLine(cx - hw, cy - hh, 0f, cx + hw, cy - hh, 0f, idx)
        if ((mask and 16) != 0) idx = emitHudLine(cx - hw, cy, 0f, cx - hw, cy - hh, 0f, idx)
        if ((mask and 32) != 0) idx = emitHudLine(cx - hw, cy + hh, 0f, cx - hw, cy, 0f, idx)
        if ((mask and 64) != 0) idx = emitHudLine(cx - hw, cy, 0f, cx + hw, cy, 0f, idx)
        return idx
    }

    private fun uploadHudVerts(floatCount: Int) {
        if (floatCount <= 0) return
        hudVertBuffer.clear()
        hudVertBuffer.put(hudVertArray, 0, floatCount)
        hudVertBuffer.flip()
        GLES30.glBufferSubData(GLES30.GL_ARRAY_BUFFER, 0, floatCount * 4, hudVertBuffer)
    }

    private fun renderReticleAndRay() {
        val shader = reticleShader ?: return
        val rQuad = reticleQuad ?: return
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)

        GLES30.glUseProgram(shader.program)
        val primaryConfAlpha = if (showHandRay) {
            synchronized(handLock) { ((handConfidence[0] - 0.30f) / 0.58f).coerceIn(0.28f, 1.0f) }
        } else 1.0f

        if (showHandRay && rayMesh != null) {
            Matrix.setIdentityM(modelMatrix, 0)
            Matrix.translateM(modelMatrix, 0, 0f, -0.18f, 0f)
            Matrix.scaleM(modelMatrix, 0, 1f, 1f, 2.4f)
            Matrix.multiplyMM(mvpMatrix, 0, projMatrix, 0, modelMatrix, 0)
            GLES30.glUniformMatrix4fv(shader.uMvpMatrix, 1, false, mvpMatrix, 0)
            GLES30.glUniform1i(shader.uIsRay, 1)
            GLES30.glUniform1f(shader.uProgress, 0f)
            GLES30.glUniform4f(shader.uColor, 0.35f, 0.85f, 1.0f, 0.8f * primaryConfAlpha)
            rayMesh!!.draw()
        }

        // Reticle at active pointer ray in head space (pinch-proximity glow)
        val prePinchBoost = if (showHandRay && handPinchRatio < 0.48f) 1f else 0f
        Matrix.setIdentityM(modelMatrix, 0)
        Matrix.rotateM(modelMatrix, 0, -cursorYawOffsetDeg, 0f, 1f, 0f)
        Matrix.rotateM(modelMatrix, 0, cursorPitchOffsetDeg, 1f, 0f, 0f)
        Matrix.translateM(modelMatrix, 0, 0f, 0f, -2.0f)
        Matrix.scaleM(modelMatrix, 0, 1f - 0.18f * prePinchBoost, 1f - 0.18f * prePinchBoost, 1f)
        Matrix.multiplyMM(mvpMatrix, 0, projMatrix, 0, modelMatrix, 0)
        GLES30.glUniformMatrix4fv(shader.uMvpMatrix, 1, false, mvpMatrix, 0)
        GLES30.glUniform1i(shader.uIsRay, 0)
        GLES30.glUniform1f(shader.uProgress, gazeDwellProgress)
        GLES30.glUniform4f(
            shader.uColor,
            0.35f + 0.55f * prePinchBoost,
            0.94f + 0.06f * prePinchBoost,
            1.0f,
            0.95f * primaryConfAlpha
        )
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
        GLES30.glUniform1f(shader.uBrightness, cfg.screenBrightness * sleepDimFactor.coerceIn(0f, 1f))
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
        GLES30.glUniform1f(shader.uBrightness, cfg.screenBrightness * sleepDimFactor.coerceIn(0f, 1f))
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
        GLES30.glUniform1i(shader.uEyeSwap, 0)
        GLES30.glUniform1i(shader.uForce2D, 0)
        GLES30.glUniform2f(shader.uUvCropScale, 1f, 1f)
        GLES30.glUniform1f(shader.uContrast, 1f)
        GLES30.glUniform1f(shader.uSaturation, 1f)
        GLES30.glUniform1f(shader.uGamma, 1f)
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
        isRight1: Boolean,
        confidence0: Float = 1.0f,
        confidence1: Float = 1.0f
    ) {
        synchronized(handLock) {
            handCount = count.coerceIn(0, 2)
            if (handCount >= 1 && joints0 != null) {
                System.arraycopy(joints0, 0, handJoints[0], 0, 63)
                handIsRight[0] = isRight0
                handConfidence[0] = confidence0.coerceIn(0.1f, 1.0f)
            }
            if (handCount >= 2 && joints1 != null) {
                System.arraycopy(joints1, 0, handJoints[1], 0, 63)
                handIsRight[1] = isRight1
                handConfidence[1] = confidence1.coerceIn(0.1f, 1.0f)
            }
        }
    }

    fun clearHandSkeleton() {
        synchronized(handLock) {
            handCount = 0
        }
    }

    fun updatePalmRecenterHud(active: Boolean, progress: Float, wx: Float, wy: Float, wz: Float) {
        synchronized(overlayLock) {
            palmRecenterActive = active
            palmRecenterProgress = progress.coerceIn(0f, 1f)
            palmRecenterPos[0] = wx
            palmRecenterPos[1] = wy
            palmRecenterPos[2] = wz
        }
    }

    fun updateMicrogestureHud(active: Boolean, dirOrdinal: Int, wx: Float, wy: Float, wz: Float) {
        synchronized(overlayLock) {
            microHudActive = active
            microHudDir = dirOrdinal
            microHudPos[0] = wx
            microHudPos[1] = wy
            microHudPos[2] = wz
        }
    }

    fun effectivePassthroughOpacity(): Float {
        val dim = sleepDimFactor.coerceIn(0f, 1f)
        if (isQuickPeekActive) return passthroughController.dimmerAlpha * dim
        val raw = if (config.environmentMode == EnvironmentMode.PASSTHROUGH) {
            config.passthroughDimmer
        } else {
            config.passthroughOverlayOpacity
        }
        return raw * dim
    }

    fun isPassthroughFeedNeeded(): Boolean =
        isQuickPeekActive || effectivePassthroughOpacity() > 0.005f

    fun adjustPassthroughVisibility(delta: Float, holding: Boolean = false): Float {
        val current = effectivePassthroughOpacity()
        val next = (current + delta).coerceIn(0f, 1f)
        val nextCfg = if (config.environmentMode == EnvironmentMode.PASSTHROUGH) {
            config.copy(passthroughDimmer = next)
        } else {
            config.copy(passthroughOverlayOpacity = next)
        }
        updateConfig(nextCfg)
        passthroughDialValue = next
        passthroughDialLastUpdateMs = System.currentTimeMillis()
        passthroughDialHolding = holding
        return next
    }

    fun setPassthroughDialHolding(holding: Boolean) {
        passthroughDialHolding = holding
        if (!holding) {
            passthroughDialLastUpdateMs = System.currentTimeMillis()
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

    fun adjustMusicVolume(raise: Boolean) {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? android.media.AudioManager ?: return
        am.adjustStreamVolume(
            android.media.AudioManager.STREAM_MUSIC,
            if (raise) android.media.AudioManager.ADJUST_RAISE else android.media.AudioManager.ADJUST_LOWER,
            android.media.AudioManager.FLAG_SHOW_UI
        )
    }

    fun toggleMicrogestures(): Boolean {
        val next = !config.microgesturesEnabled
        updateConfig(config.copy(microgesturesEnabled = next))
        return next
    }

    fun raycastChrome(
        rayOrigin: FloatArray,
        rayDir: FloatArray,
        xyScratch: FloatArray = FloatArray(2)
    ): Pair<SpatialPanel, SpatialPanel.ChromeZone>? {
        if (interactionMode != InteractionMode.UI) return null
        var bestPanel: SpatialPanel? = null
        var bestZone = SpatialPanel.ChromeZone.NONE
        var bestDist = Float.MAX_VALUE
        for (panel in panels) {
            if (!panel.visible || panel.id == "cinema_subtitles") continue
            if (panel.id == PRIMARY_PANEL_ID &&
                (config.projectionMode == ProjectionMode.VR_180 || config.projectionMode == ProjectionMode.VR_360)
            ) continue
            val zone = panel.intersectChromeRay(rayOrigin, rayDir, xyScratch)
            if (zone != SpatialPanel.ChromeZone.NONE && panel.distanceM < bestDist) {
                bestDist = panel.distanceM
                bestPanel = panel
                bestZone = zone
            }
        }
        return if (bestPanel != null) bestPanel to bestZone else null
    }

    fun toggleWorkspaceLayoutMode(): WorkspaceLayoutMode {
        val nextMode = if (config.workspaceLayoutMode == WorkspaceLayoutMode.CURVED_CAROUSEL) {
            WorkspaceLayoutMode.FREE_FLOAT
        } else {
            WorkspaceLayoutMode.CURVED_CAROUSEL
        }
        updateConfig(config.copy(workspaceLayoutMode = nextMode))
        if (nextMode == WorkspaceLayoutMode.CURVED_CAROUSEL) {
            applyCurvedCarouselLayout(centerAroundHead = true)
        }
        return nextMode
    }

    fun applyCurvedCarouselLayout(centerAroundHead: Boolean = false) {
        val movable = panels.filter {
            it.visible &&
                !it.isLocked &&
                it.id != "spatial_dock" &&
                it.id != "cinema_subtitles" &&
                it.id != AirDrawingSystem.TOOLBAR_PANEL_ID &&
                it.id != BalloonPopGame.HUD_PANEL_ID
        }.take(4)
        if (movable.isEmpty()) return

        val dir = FloatArray(3)
        orientationTracker.getForwardRay(dir)
        val centerYaw = if (centerAroundHead) {
            Math.toDegrees(atan2(dir[0].toDouble(), -dir[2].toDouble())).toFloat()
        } else {
            movable.map { it.yawDeg }.average().toFloat()
        }
        val centerPitch = Math.toDegrees(asin(dir[1].coerceIn(-0.95f, 0.95f).toDouble())).toFloat()
            .coerceIn(-35f, 35f)

        val sorted = movable.sortedBy {
            if (it.id == PRIMARY_PANEL_ID) -1000f else it.yawDeg
        }
        val arcDist = sorted.firstOrNull { it.id == PRIMARY_PANEL_ID }?.distanceM ?: 2.35f
        val gapDeg = 5.0f
        val halfAngles = sorted.map { p ->
            val halfSpan = atan2(p.widthM * 0.5f, arcDist.coerceAtLeast(0.8f))
            (halfSpan * 180f / Math.PI.toFloat()).coerceAtLeast(4f)
        }
        val totalDeg = halfAngles.sum() * 2f + gapDeg * (sorted.size - 1).coerceAtLeast(0)
        var cursorYaw = centerYaw - totalDeg * 0.5f

        for (i in sorted.indices) {
            val p = sorted[i]
            val ha = halfAngles[i]
            p.yawDeg = cursorYaw + ha
            p.pitchDeg = centerPitch
            if (p.id == PRIMARY_PANEL_ID) {
                primaryTiltDeg = centerPitch
            } else {
                p.distanceM = arcDist
                p.curvatureDeg = 28f
            }
            cursorYaw += ha * 2f + gapDeg
        }
    }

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
        val needed = isPassthroughFeedNeeded()
        val alpha = effectivePassthroughOpacity()
        if (!isCameraXPassthroughActive) {
            passthroughController.setVisibilityAndPower(
                alpha = alpha,
                shouldKeepAwake = needed,
                autoSleepDelayMs = 1200L
            )
        }
        if (needed != lastPassthroughFeedNeeded) {
            lastPassthroughFeedNeeded = needed
            onPassthroughFeedRequirementChanged?.invoke()
        }
    }

    private fun computeActivePointerRay(baseDir: FloatArray, outDir: FloatArray) {
        val yawOff = cursorYawOffsetDeg
        val pitchOff = cursorPitchOffsetDeg
        if (abs(yawOff) < 0.05f && abs(pitchOff) < 0.05f) {
            outDir[0] = baseDir[0]; outDir[1] = baseDir[1]; outDir[2] = baseDir[2]
            return
        }
        val rot = tmpLocalMat
        Matrix.setIdentityM(rot, 0)
        Matrix.rotateM(rot, 0, -yawOff, 0f, 1f, 0f)
        Matrix.rotateM(rot, 0, pitchOff, 1f, 0f, 0f)
        tmpVec4In[0] = baseDir[0]; tmpVec4In[1] = baseDir[1]; tmpVec4In[2] = baseDir[2]; tmpVec4In[3] = 0f
        Matrix.multiplyMV(tmpVec4Out, 0, rot, 0, tmpVec4In, 0)
        outDir[0] = tmpVec4Out[0]; outDir[1] = tmpVec4Out[1]; outDir[2] = tmpVec4Out[2]
    }

    private fun shortestAngleDeltaDeg(fromDeg: Float, toDeg: Float): Float {
        var d = (toDeg - fromDeg) % 360f
        if (d > 180f) d -= 360f
        if (d < -180f) d += 360f
        return d
    }

    private fun normalizeAngleDeg(deg: Float): Float {
        var a = deg % 360f
        if (a > 180f) a -= 360f
        if (a < -180f) a += 360f
        return a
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
        photoShader?.release(); photoShader = null
        nebulaShader?.release(); nebulaShader = null
        moonShader?.release(); moonShader = null
        oceanShader?.release(); oceanShader = null
        rainShader?.release(); rainShader = null
        cinemaShader?.release(); cinemaShader = null
        barrelShader?.release(); barrelShader = null
        reticleShader?.release(); reticleShader = null
        handSkeletonShader?.release(); handSkeletonShader = null
        photoViewer?.releaseGl()
        if (handVaoId != 0) GLES30.glDeleteVertexArrays(1, intArrayOf(handVaoId), 0)
        if (handVboId != 0) GLES30.glDeleteBuffers(1, intArrayOf(handVboId), 0)
        if (hudVaoId != 0) GLES30.glDeleteVertexArrays(1, intArrayOf(hudVaoId), 0)
        if (hudVboId != 0) GLES30.glDeleteBuffers(1, intArrayOf(hudVboId), 0)
        handVaoId = 0
        handVboId = 0
        hudVaoId = 0
        hudVboId = 0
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
