package com.manivr.vision

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.opengl.GLSurfaceView
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.manivr.vision.apps.ShizukuAppRunner
import com.manivr.vision.browser.SpatialBrowserPanel
import com.manivr.vision.cinema.CinemaPlayerManager
import com.manivr.vision.engine.EnvironmentMode
import com.manivr.vision.engine.InputMode
import com.manivr.vision.engine.OrientationTracker
import com.manivr.vision.engine.PassthroughController
import com.manivr.vision.engine.SpatialRenderer
import com.manivr.vision.engine.VrConfig
import com.manivr.vision.engine.VrPrefs
import com.manivr.vision.input.HandTrackingController
import com.manivr.vision.input.HybridInputManager
import com.manivr.vision.input.VoiceCommandController
import com.manivr.vision.ui.SpatialDockPanel

class MainActivity : AppCompatActivity() {

    private lateinit var glSurfaceView: GLSurfaceView
    private lateinit var vrPrefs: VrPrefs
    private lateinit var vrConfig: VrConfig
    private lateinit var orientationTracker: OrientationTracker
    private lateinit var passthroughController: PassthroughController
    private lateinit var spatialRenderer: SpatialRenderer
    private lateinit var cinemaManager: CinemaPlayerManager
    private lateinit var browserPanel: SpatialBrowserPanel
    private lateinit var shizukuAppRunner: ShizukuAppRunner
    private lateinit var dockPanel: SpatialDockPanel
    private lateinit var hybridInputManager: HybridInputManager
    private lateinit var handTrackingController: HandTrackingController
    private lateinit var voiceCommandController: VoiceCommandController

    private lateinit var overlayBar: LinearLayout
    private lateinit var btnSbsMono: Button
    private lateinit var btnEnv: Button
    private lateinit var hudStatusPill: TextView

    private var lastHandCount: Int = 0
    private var lastHandFps: Int = 0
    private var lastHandStatus: String = "Idle"

    private val rayOrigin = floatArrayOf(0f, 0f, 0f)
    private val rayDir = floatArrayOf(0f, 0f, -1f)
    private val hitUv = FloatArray(2)
    private var activeTouchPanelId: String? = null

    private val uiHandler = Handler(Looper.getMainLooper())
    private val hideOverlayRunnable = Runnable { hideOverlayNow() }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { _ ->
        spatialRenderer.syncPassthroughPowerState()
        if (shouldAutoStartHands()) {
            handTrackingController.start()
        }
        dockPanel.refreshHomeIfIdle()
    }

    private val safVideoPicker = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            cinemaManager.playUri(uri)
        }
    }

    private val safSubtitlePicker = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            cinemaManager.attachExternalSubtitle(uri)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        vrPrefs = VrPrefs(this)
        vrConfig = vrPrefs.load()

        orientationTracker = OrientationTracker(this)
        passthroughController = PassthroughController(this).apply {
            dimmerAlpha = vrConfig.passthroughDimmer
        }
        spatialRenderer = SpatialRenderer(
            context = this,
            orientationTracker = orientationTracker,
            passthroughController = passthroughController,
            initialConfig = vrConfig
        )
        cinemaManager = CinemaPlayerManager(this, spatialRenderer)
        browserPanel = SpatialBrowserPanel(this, spatialRenderer)
        shizukuAppRunner = ShizukuAppRunner(this, spatialRenderer)

        dockPanel = SpatialDockPanel(
            context = this,
            renderer = spatialRenderer,
            vrPrefs = vrPrefs,
            cinemaManager = cinemaManager,
            browserPanel = browserPanel,
            shizukuAppRunner = shizukuAppRunner,
            onPickSafVideo = { safVideoPicker.launch(arrayOf("video/*", "application/octet-stream")) },
            onPickSafSubtitle = { safSubtitlePicker.launch(arrayOf("*/*")) },
            onVoiceMicClick = { voiceCommandController.startListening() },
            onToggleHands = { toggleHandTracking() },
            onSyncPrimaryInteractive = { interactive ->
                hybridInputManager.isPrimaryInteractive = interactive
            }
        )

        hybridInputManager = HybridInputManager(
            renderer = spatialRenderer,
            vrPrefs = vrPrefs,
            orientationTracker = orientationTracker,
            cinemaManager = cinemaManager,
            browserPanel = browserPanel,
            dockPanel = dockPanel,
            shizukuAppRunner = shizukuAppRunner,
            onShowToast = { msg -> dockPanel.showStatusToast(msg) }
        )

        handTrackingController = HandTrackingController(
            context = this,
            lifecycleOwner = this,
            renderer = spatialRenderer,
            passthroughController = passthroughController,
            isVideoPlaying = { cinemaManager.isPlaying() },
            onPointerUpdate = { yawOff, pitchOff, pinching, detected ->
                hybridInputManager.onHandPointerUpdate(yawOff, pitchOff, pinching, detected)
            },
            onTwoHandScale = { delta -> hybridInputManager.onTwoHandScale(delta) },
            onOpenPalmDockToggle = { dockPanel.toggleDockVisibility() },
            onHudState = { count, fps, status ->
                lastHandCount = count
                lastHandFps = fps
                lastHandStatus = status
                updateHudPillText()
                dockPanel.showStatusToast("Hands: $status ($count) · ${fps}fps")
            }
        )
        hybridInputManager.handTrackingController = handTrackingController

        voiceCommandController = VoiceCommandController(
            context = this,
            onCommand = { action -> hybridInputManager.handleVoiceCommand(action) },
            onStatus = { msg -> dockPanel.showStatusToast(msg) }
        )
        hybridInputManager.voiceCommandController = voiceCommandController

        shizukuAppRunner.onStatusChanged = { _ ->
            dockPanel.refreshAppsDrawerUi()
        }
        shizukuAppRunner.onDrmNotice = { notice ->
            uiHandler.post {
                Toast.makeText(this, notice, Toast.LENGTH_LONG).show()
                dockPanel.showStatusToast(notice)
            }
        }

        spatialRenderer.onGlSurfaceReady = {
            uiHandler.post {
                dockPanel.attachAllIfReady()
                dockPanel.refreshDockStates(handTrackingController.isEnabled && !handTrackingController.isSleeping)
            }
        }

        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        hideSystemBars()
        if (vrConfig.lock120Hz) {
            lockPreferred120HzDisplayMode()
        }

        glSurfaceView = GLSurfaceView(this).apply {
            setEGLContextClientVersion(3)
            preserveEGLContextOnPause = true
            setRenderer(spatialRenderer)
            renderMode = GLSurfaceView.RENDERMODE_CONTINUOUSLY
            setOnTouchListener { _, event -> handleSurfaceTouch(event) }
        }

        val root = FrameLayout(this).apply {
            addView(
                glSurfaceView,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
            )

            hudStatusPill = buildHudStatusPill()
            addView(
                hudStatusPill,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    Gravity.TOP or Gravity.START
                ).apply {
                    val m = dp(10)
                    setMargins(m, m, m, m)
                }
            )

            overlayBar = buildCornerOverlay()
            addView(
                overlayBar,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    Gravity.BOTTOM or Gravity.END
                ).apply {
                    val m = dp(12)
                    setMargins(m, m, m, m)
                }
            )
        }
        setContentView(root)

        updateDisplayRotation()
        updateHudPillText()
        showOverlayTemporarily()
        requestRequiredPermissions()
    }

    private fun shouldAutoStartHands(): Boolean {
        val mode = vrConfig.inputMode
        return mode == InputMode.HAND_TRACKING || mode == InputMode.HYBRID_AUTO
    }

    private fun toggleHandTracking(): Boolean {
        return if (handTrackingController.isEnabled && !handTrackingController.isSleeping) {
            handTrackingController.stop()
            dockPanel.showStatusToast("Hands: Off")
            false
        } else {
            handTrackingController.wakeHands()
            true
        }
    }

    private fun computeTouchOrGazeRay(event: MotionEvent) {
        if (!spatialRenderer.config.sbsEnabled && glSurfaceView.width > 0 && glSurfaceView.height > 0) {
            spatialRenderer.unprojectScreenTouchToRay(
                touchX = event.x,
                touchY = event.y,
                viewW = glSurfaceView.width,
                viewH = glSurfaceView.height,
                outOrigin = rayOrigin,
                outDir = rayDir
            )
        } else {
            rayOrigin[0] = 0f
            rayOrigin[1] = 0f
            rayOrigin[2] = 0f
            orientationTracker.getForwardRay(rayDir)
        }
    }

    private fun handleSurfaceTouch(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                computeTouchOrGazeRay(event)
                val hitPanel = spatialRenderer.raycastClosestPanel(
                    rayOrigin,
                    rayDir,
                    hitUv,
                    includePrimary = hybridInputManager.isPrimaryInteractive
                )
                activeTouchPanelId = hitPanel?.id
                if (hitPanel != null) {
                    dispatchTouchToPanel(hitPanel.id, hitUv[0], hitUv[1], MotionEvent.ACTION_DOWN)
                }
            }
            MotionEvent.ACTION_MOVE -> {
                val targetId = activeTouchPanelId
                if (targetId != null) {
                    val panel = spatialRenderer.getPanel(targetId)
                    computeTouchOrGazeRay(event)
                    if (panel != null && panel.intersectRay(rayOrigin, rayDir, hitUv)) {
                        dispatchTouchToPanel(targetId, hitUv[0], hitUv[1], MotionEvent.ACTION_MOVE)
                    }
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val targetId = activeTouchPanelId
                activeTouchPanelId = null
                if (targetId != null) {
                    val panel = spatialRenderer.getPanel(targetId)
                    computeTouchOrGazeRay(event)
                    panel?.intersectRay(rayOrigin, rayDir, hitUv)
                    dispatchTouchToPanel(targetId, hitUv[0], hitUv[1], event.actionMasked)
                } else if (event.actionMasked == MotionEvent.ACTION_UP) {
                    if (overlayBar.visibility == View.VISIBLE) {
                        hideOverlayNow()
                    } else {
                        showOverlayTemporarily()
                    }
                }
            }
        }
        return true
    }

    private fun dispatchTouchToPanel(panelId: String, u: Float, v: Float, action: Int) {
        if (panelId == ShizukuAppRunner.PANEL_ID) {
            shizukuAppRunner.handlePanelTouchUV(u, v, action)
        } else {
            dockPanel.findHostForPanel(panelId)?.dispatchTouchUV(u, v, action)
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (hybridInputManager.handleKeyDown(keyCode, event)) {
            updateHudPillText()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent?): Boolean {
        if (hybridInputManager.handleKeyUp(keyCode)) return true
        return super.onKeyUp(keyCode, event)
    }

    override fun dispatchGenericMotionEvent(ev: MotionEvent?): Boolean {
        if (ev != null && hybridInputManager.handleGenericMotionEvent(ev)) return true
        return super.dispatchGenericMotionEvent(ev)
    }

    private fun buildHudStatusPill(): TextView {
        val bg = GradientDrawable().apply {
            setColor(Color.argb(165, 10, 14, 24))
            cornerRadius = dp(10).toFloat()
            setStroke(dp(1), Color.argb(110, 94, 224, 255))
        }
        return TextView(this).apply {
            background = bg
            setTextColor(Color.rgb(215, 245, 255))
            textSize = 11f
            val ph = dp(10)
            val pv = dp(5)
            setPadding(ph, pv, ph, pv)
        }
    }

    private fun updateHudPillText() {
        val modeLabel = if (spatialRenderer.config.sbsEnabled) "SBS" else "Mono"
        hudStatusPill.text = "Hands: $lastHandStatus ($lastHandCount) · ${lastHandFps}fps | Mode: $modeLabel"
    }

    private fun buildCornerOverlay(): LinearLayout {
        val bg = GradientDrawable().apply {
            setColor(Color.argb(175, 16, 20, 30))
            cornerRadius = dp(12).toFloat()
            setStroke(dp(1), Color.argb(90, 120, 200, 255))
        }

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = bg
            val p = dp(6)
            setPadding(p, p, p, p)
        }

        btnSbsMono = createOverlayButton(if (vrConfig.sbsEnabled) "SBS" else "Mono") {
            val sbs = spatialRenderer.toggleSbsMode()
            vrConfig = spatialRenderer.config
            vrPrefs.save(vrConfig)
            btnSbsMono.text = if (sbs) "SBS" else "Mono"
            updateHudPillText()
            dockPanel.refreshDockStates(handTrackingController.isEnabled && !handTrackingController.isSleeping)
            scheduleOverlayHide()
        }

        val btnRecenter = createOverlayButton("Recenter") {
            spatialRenderer.recenterYaw()
            scheduleOverlayHide()
        }

        val btnLying = createOverlayButton("Lying Down") {
            spatialRenderer.recenterLyingDown()
            scheduleOverlayHide()
        }

        btnEnv = createOverlayButton(shortEnvLabel(vrConfig.environmentMode)) {
            val next = spatialRenderer.cycleEnvironment()
            vrConfig = spatialRenderer.config
            vrPrefs.save(vrConfig)
            btnEnv.text = shortEnvLabel(next)
            dockPanel.refreshDockStates(handTrackingController.isEnabled && !handTrackingController.isSleeping)
            scheduleOverlayHide()
        }

        val btnDock = createOverlayButton("Dock") {
            dockPanel.toggleDockVisibility()
            scheduleOverlayHide()
        }

        container.addView(btnSbsMono)
        container.addView(btnRecenter)
        container.addView(btnLying)
        container.addView(btnEnv)
        container.addView(btnDock)
        return container
    }

    private fun createOverlayButton(label: String, onClick: () -> Unit): Button {
        return Button(this).apply {
            text = label
            textSize = 11f
            isAllCaps = false
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.argb(120, 42, 54, 78))
            val padH = dp(10)
            val padV = dp(4)
            setPadding(padH, padV, padH, padV)
            minHeight = 0
            minimumHeight = 0
            minWidth = 0
            minimumWidth = 0
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                val m = dp(4)
                setMargins(m, 0, m, 0)
            }
            setOnClickListener { onClick() }
        }
    }

    private fun shortEnvLabel(mode: EnvironmentMode): String = when (mode) {
        EnvironmentMode.AMOLED_VOID -> "Void"
        EnvironmentMode.CINEMA_HALL -> "Cinema"
        EnvironmentMode.SPACE_NEBULA -> "Nebula"
        EnvironmentMode.PASSTHROUGH -> "Passthrough"
    }

    private fun showOverlayTemporarily() {
        overlayBar.animate().cancel()
        overlayBar.alpha = 1f
        overlayBar.visibility = View.VISIBLE
        scheduleOverlayHide()
    }

    private fun hideOverlayNow() {
        uiHandler.removeCallbacks(hideOverlayRunnable)
        overlayBar.animate().alpha(0f).setDuration(200).withEndAction {
            overlayBar.visibility = View.GONE
        }.start()
    }

    private fun scheduleOverlayHide() {
        uiHandler.removeCallbacks(hideOverlayRunnable)
        uiHandler.postDelayed(hideOverlayRunnable, OVERLAY_AUTO_HIDE_MS)
    }

    private fun updateDisplayRotation() {
        val rotation = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            display?.rotation ?: Surface.ROTATION_90
        } else {
            @Suppress("DEPRECATION")
            windowManager.defaultDisplay.rotation
        }
        orientationTracker.setDisplayRotation(rotation)
        passthroughController.displayRotation = rotation
        handTrackingController.displayRotation = rotation
    }

    override fun onResume() {
        super.onResume()
        hideSystemBars()
        updateDisplayRotation()
        orientationTracker.start()
        spatialRenderer.syncPassthroughPowerState()
        hybridInputManager.start()
        if (shouldAutoStartHands()) {
            handTrackingController.start()
        }
        glSurfaceView.onResume()
        dockPanel.attachAllIfReady()
    }

    override fun onPause() {
        uiHandler.removeCallbacks(hideOverlayRunnable)
        hybridInputManager.stop()
        handTrackingController.stop()
        cinemaManager.pausePlayback()
        glSurfaceView.onPause()
        orientationTracker.stop()
        passthroughController.pause()
        super.onPause()
    }

    override fun onDestroy() {
        uiHandler.removeCallbacks(hideOverlayRunnable)
        hybridInputManager.stop()
        handTrackingController.release()
        voiceCommandController.release()
        shizukuAppRunner.release()
        dockPanel.release()
        browserPanel.release()
        cinemaManager.release()
        passthroughController.release()
        glSurfaceView.queueEvent { spatialRenderer.releaseGl() }
        super.onDestroy()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            hideSystemBars()
        }
    }

    private fun hideSystemBars() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())
    }

    private fun lockPreferred120HzDisplayMode() {
        val currentDisplay = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            display
        } else {
            @Suppress("DEPRECATION")
            windowManager.defaultDisplay
        } ?: return

        val mode120 = currentDisplay.supportedModes
            .filter { it.refreshRate >= 119.0f }
            .maxByOrNull { it.refreshRate }
            ?: return

        window.attributes = window.attributes.apply {
            preferredDisplayModeId = mode120.modeId
        }
    }

    private fun requestRequiredPermissions() {
        val required = buildList {
            add(Manifest.permission.CAMERA)
            add(Manifest.permission.RECORD_AUDIO)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                add(Manifest.permission.READ_MEDIA_VIDEO)
            } else {
                add(Manifest.permission.READ_EXTERNAL_STORAGE)
            }
        }

        val missing = required.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isNotEmpty()) {
            permissionLauncher.launch(missing.toTypedArray())
        }
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()

    companion object {
        private const val OVERLAY_AUTO_HIDE_MS = 4000L
    }
}
