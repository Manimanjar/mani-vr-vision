package com.manivr.vision.engine

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.SurfaceTexture
import android.opengl.GLES11Ext
import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.opengl.Matrix
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.tan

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
    private val identityMatrix = FloatArray(16).apply { Matrix.setIdentityM(this, 0) }
    private val forwardRay = FloatArray(3)
    private val rayOriginZero = floatArrayOf(0f, 0f, 0f)
    private val hitUv = FloatArray(2)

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
    var grabbedPanel: SpatialPanel? = null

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

        GLES30.glClearColor(0f, 0f, 0f, 1f)
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        GLES30.glDepthFunc(GLES30.GL_LEQUAL)

        videoShader = GlShaders.ExternalOESVideoShader()
        nebulaShader = GlShaders.SpaceNebulaShader()
        cinemaShader = GlShaders.CinemaHallShader()
        barrelShader = GlShaders.BarrelDistortionShader()
        reticleShader = GlShaders.ReticleAndRayShader()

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
        drawStandbySlate(primaryPanel)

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

        grabbedPanel?.let { grabbed ->
            if (grabbed.visible) {
                val targetYaw = Math.toDegrees(
                    kotlin.math.atan2(forwardRay[0].toDouble(), -forwardRay[2].toDouble())
                ).toFloat()
                val targetPitch = Math.toDegrees(
                    kotlin.math.asin(forwardRay[1].coerceIn(-0.95f, 0.95f).toDouble())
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
            presentMonoFullscreen()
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
                renderPassthroughBackground()
            }
        }

        // 2. Spatial Panels / VR180 / VR360 Screen
        renderSpatialPanels(eyeIndex, cfg)

        // 3. Gaze Reticle & Optional Hand Ray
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

    private fun renderPassthroughBackground() {
        val shader = videoShader ?: return
        val quad = passthroughQuad ?: return
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glUseProgram(shader.program)

        Matrix.setIdentityM(modelMatrix, 0)

        GLES30.glUniformMatrix4fv(shader.uMvpMatrix, 1, false, modelMatrix, 0)
        GLES30.glUniformMatrix4fv(shader.uTexMatrix, 1, false, passthroughTexMatrix, 0)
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
        GLES30.glUniform4f(shader.uColor, 1.0f, 1.0f, 1.0f, 0.90f)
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

    private fun presentMonoFullscreen() {
        val shader = barrelShader ?: return
        val quad = fullscreenQuad ?: return
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glViewport(0, 0, surfaceWidth, surfaceHeight)
        GLES30.glClearColor(0f, 0f, 0f, 1f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)

        GLES30.glUseProgram(shader.program)
        GLES30.glUniform1i(shader.uIsSbs, 0)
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

    private fun drawStandbySlate(panel: SpatialPanel) {
        val surf = panel.surface ?: return
        try {
            val canvas: Canvas = surf.lockCanvas(null)
            canvas.drawColor(Color.rgb(10, 14, 24))
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(90, 200, 255)
                textAlign = Paint.Align.CENTER
                textSize = 92f
            }
            canvas.drawText("MANI VR VISION", canvas.width * 0.5f, canvas.height * 0.44f, paint)
            paint.color = Color.rgb(180, 200, 225)
            paint.textSize = 44f
            canvas.drawText(
                "3DoF Spatial Theater Ready  •  120Hz AMOLED",
                canvas.width * 0.5f,
                canvas.height * 0.54f,
                paint
            )
            surf.unlockCanvasAndPost(canvas)
        } catch (_: Exception) {
        }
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

    fun getPrimaryPanel(): SpatialPanel? = if (::primaryPanel.isInitialized) primaryPanel else null

    fun getPassthroughSurfaceTexture(): SurfaceTexture? = passthroughSurfaceTexture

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
            if (!includePrimary && panel.id == PRIMARY_PANEL_ID) continue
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
        config = newConfig
        passthroughController.dimmerAlpha = newConfig.passthroughDimmer
        syncPassthroughPowerState()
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

        videoShader?.release(); videoShader = null
        nebulaShader?.release(); nebulaShader = null
        cinemaShader?.release(); cinemaShader = null
        barrelShader?.release(); barrelShader = null
        reticleShader?.release(); reticleShader = null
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
    }
}
