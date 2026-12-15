package com.manivr.vision

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.opengl.GLSurfaceView
import android.os.BatteryManager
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
import com.manivr.vision.engine.SnapshotManager
import com.manivr.vision.engine.SpatialPanel
import com.manivr.vision.engine.SpatialRenderer
import com.manivr.vision.engine.VrConfig
import com.manivr.vision.engine.VrPrefs
import com.manivr.vision.input.HandTrackingController
import com.manivr.vision.input.HybridInputManager
import com.manivr.vision.input.VoiceCommandController
import com.manivr.vision.sandbox.AirDrawingSystem
import com.manivr.vision.sandbox.BalloonPopGame
import com.manivr.vision.ui.RadialAppRing
import com.manivr.vision.ui.SpatialDockPanel
import com.manivr.vision.ui.VirtualPanelHost
import com.manivr.vision.widgets.ClockWidgetPanel
import com.manivr.vision.widgets.ControlsGuidePanel
import com.manivr.vision.widgets.WeatherWidgetPanel
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

class MainActivity : AppCompatActivity() {

    private lateinit var glSurfaceView: GLSurfaceView
    private lateinit var vrPrefs: VrPrefs
    private lateinit var vrConfig: VrConfig
    private lateinit var orientationTracker: OrientationTracker
    private lateinit var passthroughController: PassthroughController
    private lateinit var spatialRenderer: SpatialRenderer
    private lateinit var snapshotManager: SnapshotManager
    private lateinit var cinemaManager: CinemaPlayerManager
    private lateinit var browserPanel: SpatialBrowserPanel
    private lateinit var shizukuAppRunner: ShizukuAppRunner
    private lateinit var dockPanel: SpatialDockPanel
    private lateinit var clockWidget: ClockWidgetPanel
    private lateinit var weatherWidget: WeatherWidgetPanel
    private lateinit var controlsGuide: ControlsGuidePanel
    private lateinit var airDrawingSystem: AirDrawingSystem
    private lateinit var balloonPopGame: BalloonPopGame
    private lateinit var hybridInputManager: HybridInputManager
    private lateinit var handTrackingController: HandTrackingController
    private lateinit var voiceCommandController: VoiceCommandController

    private lateinit var overlayBar: LinearLayout
    private lateinit var btnSbsMono: Button
    private lateinit var btnEnv: Button
    private lateinit var hudStatusPillLeft: TextView
    private lateinit var hudStatusPillRight: TextView

    private var lastHandCount: Int = 0
    private var lastHandFps: Int = 0
    private var lastHandStatus: String = "Idle"
    private var batteryPct: Int = 100
    private var batteryTempTenthsC: Int = 300

    private val rayOrigin = floatArrayOf(0f, 0f, 0f)
    private val rayDir = floatArrayOf(0f, 0f, -1f)
    private val hitUv = FloatArray(2)
    private var activeTouchPanelId: String? = null
    private var touchDownX: Float = 0f
    private var touchDownY: Float = 0f
    private var prevTouchX: Float = 0f
    private var prevTouchY: Float = 0f
    private var touchDownMs: Long = 0L
    private var touchMoved: Boolean = false
    private var isTouchDrawing: Boolean = false
    private var isTouchRotatingObj: Boolean = false

    private val uiHandler = Handler(Looper.getMainLooper())
    private val hideOverlayRunnable = Runnable { hideOverlayNow() }
    private val hudTimeFmt = SimpleDateFormat("HH:mm", Locale.getDefault())
    private val hudTickerRunnable = object : Runnable {
        override fun run() {
            updateHudPillText()
            uiHandler.postDelayed(this, 10_000L)
        }
    }

    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent == null) return
            val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
            if (level >= 0 && scale > 0) {
                batteryPct = (level * 100) / scale
            }
            batteryTempTenthsC = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 300)
            updateHudPillText()
        }
    }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { _ ->
        spatialRenderer.syncPassthroughPowerState()
        if (shouldAutoStartHands()) {
            handTrackingController.start()
        }
        dockPanel.refreshHomeIfIdle()
        weatherWidget.onPermissionResult()
    }

    private val locationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { _ ->
        weatherWidget.onPermissionResult()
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
        snapshotManager = SnapshotManager(this) { msg ->
            dockPanel.showStatusToast(msg)
        }
        spatialRenderer.snapshotManager = snapshotManager

        cinemaManager = CinemaPlayerManager(this, spatialRenderer, vrPrefs)
        browserPanel = SpatialBrowserPanel(this, spatialRenderer, vrPrefs)
        shizukuAppRunner = ShizukuAppRunner(this, spatialRenderer)

        clockWidget = ClockWidgetPanel(this, spatialRenderer) { saveAllLayouts() }
        weatherWidget = WeatherWidgetPanel(
            context = this,
            renderer = spatialRenderer,
            onRequestLocationPermission = {
                locationPermissionLauncher.launch(
                    arrayOf(
                        Manifest.permission.ACCESS_COARSE_LOCATION,
                        Manifest.permission.ACCESS_FINE_LOCATION
                    )
                )
            },
            onLayoutChanged = { saveAllLayouts() }
        )
        controlsGuide = ControlsGuidePanel(this, spatialRenderer) { saveAllLayouts() }

        airDrawingSystem = AirDrawingSystem(this, spatialRenderer, vrPrefs) { entering ->
            if (entering) {
                if (balloonPopGame.isGameActive) balloonPopGame.stopGame()
                spatialRenderer.interactionMode = SpatialRenderer.InteractionMode.DRAW
                dockPanel.showStatusToast("Draw Mode: Pinch/Drag to draw (UI isolated)")
            } else if (spatialRenderer.interactionMode == SpatialRenderer.InteractionMode.DRAW) {
                spatialRenderer.interactionMode = SpatialRenderer.InteractionMode.UI
                dockPanel.showStatusToast("Draw Mode: Exited")
            }
        }
        spatialRenderer.airDrawingSystem = airDrawingSystem

        balloonPopGame = BalloonPopGame(this, spatialRenderer, vrPrefs) { entering ->
            if (entering) {
                if (airDrawingSystem.isDrawMode) airDrawingSystem.exitDrawMode()
                spatialRenderer.interactionMode = SpatialRenderer.InteractionMode.GAME
                dockPanel.showStatusToast("Pop Game: 60s! Pinch/Tap balloons!")
            } else if (spatialRenderer.interactionMode == SpatialRenderer.InteractionMode.GAME) {
                spatialRenderer.interactionMode = SpatialRenderer.InteractionMode.UI
                dockPanel.showStatusToast("Pop Game: Exited")
            }
        }
        spatialRenderer.balloonPopGame = balloonPopGame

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
            },
            onQuickPeek = {
                spatialRenderer.triggerQuickPeek()
                dockPanel.showStatusToast("Quick Peek: 5s Passthrough")
            },
            onSnapshot = {
                spatialRenderer.requestSnapshot()
                dockPanel.showStatusToast("Capturing VR Snapshot...")
            },
            onToggleClock = { clockWidget.toggleVisibility() },
            onToggleWeather = { weatherWidget.toggleVisibility() },
            onToggleGuide = { controlsGuide.toggleVisibility() },
            onToggleDrawMode = {
                val fwd = FloatArray(3)
                orientationTracker.getForwardRay(fwd)
                airDrawingSystem.toggleDrawMode(fwd)
            },
            onSpawn3DObject = {
                val fwd = FloatArray(3)
                orientationTracker.getForwardRay(fwd)
                val spawned = spatialRenderer.interactive3DObjects.spawnNextInFront(fwd)
                dockPanel.showStatusToast("Spawned 3D ${spawned.displayName} (Drag to spin, 2-hand pinch to scale)")
            },
            onTogglePopGame = {
                val fwd = FloatArray(3)
                orientationTracker.getForwardRay(fwd)
                balloonPopGame.toggleGame(fwd)
            },
            onToggleTheater = { panelId -> toggleTheaterModeForPanel(panelId) },
            onBringAllHere = {
                spatialRenderer.bringAllHere()
                saveAllLayouts()
            },
            onResetLayout = {
                spatialRenderer.resetLayout(vrPrefs)
                vrConfig = spatialRenderer.config
                updateHudPillText()
                dockPanel.refreshDockStates(handTrackingController.isEnabled && !handTrackingController.isSleeping)
            },
            onLayoutChanged = { saveAllLayouts() }
        )
        dockPanel.registerExtraHost(clockWidget.host)
        dockPanel.registerExtraHost(weatherWidget.host)
        dockPanel.registerExtraHost(controlsGuide.host)
        dockPanel.registerExtraHost(airDrawingSystem.toolbarHost)
        dockPanel.registerExtraHost(balloonPopGame.hudHost)

        browserPanel.onLayoutChanged = { saveAllLayouts() }
        browserPanel.onToggleTheater = { toggleTheaterModeForPanel(SpatialBrowserPanel.PANEL_ID) }

        hybridInputManager = HybridInputManager(
            renderer = spatialRenderer,
            vrPrefs = vrPrefs,
            orientationTracker = orientationTracker,
            cinemaManager = cinemaManager,
            browserPanel = browserPanel,
            dockPanel = dockPanel,
            shizukuAppRunner = shizukuAppRunner,
            onRingAction = { action -> handleRingAction(action) },
            onLayoutChanged = { saveAllLayouts() },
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
            onOpenPalmRing = { wx, wy, wz ->
                spatialRenderer.radialAppRing.showOrTrackPalmWorld(wx, wy, wz)
            },
            onFistClose = {
                spatialRenderer.radialAppRing.hide()
                dockPanel.dockPanel.visible = false
                saveAllLayouts()
                dockPanel.showStatusToast("Closed Ring & Dock")
            },
            onHudState = { count, fps, status ->
                lastHandCount = count
                lastHandFps = fps
                lastHandStatus = status
                updateHudPillText()
            }
        )
        hybridInputManager.handTrackingController = handTrackingController

        spatialRenderer.onEnvironmentChanged = { _ ->
            handTrackingController.onEnvironmentModeChanged()
            uiHandler.post {
                vrConfig = spatialRenderer.config
                btnEnv.text = shortEnvLabel(vrConfig.environmentMode)
                dockPanel.refreshDockStates(handTrackingController.isEnabled && !handTrackingController.isSleeping)
            }
        }

        voiceCommandController = VoiceCommandController(
            context = this,
            onCommand = { action -> hybridInputManager.handleVoiceCommand(action) },
            onStatus = { msg -> dockPanel.showStatusToast(msg) }
        )
        hybridInputManager.voiceCommandController = voiceCommandController

        VirtualPanelHost.globalMicDictationHandler = { onText ->
            voiceCommandController.startDictation(onText)
        }
        VirtualPanelHost.globalPlayYouTubeIdHandler = { videoId ->
            browserPanel.playYouTubeId(videoId)
            dockPanel.showStatusToast("Playing YouTube: $videoId")
        }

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
                restoreAllLayouts()
                dockPanel.attachAllIfReady()
                clockWidget.attachIfReady()
                weatherWidget.attachIfReady()
                controlsGuide.attachIfReady()
                airDrawingSystem.attachIfReady()
                balloonPopGame.attachIfReady()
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

            // Top-edge Smart Peripheral Status Pill (mirrored in SBS, centered in Mono)
            val topHudContainer = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_HORIZONTAL
                val m = dp(8)
                setPadding(m, m, m, 0)
            }
            hudStatusPillLeft = buildHudStatusPill()
            hudStatusPillRight = buildHudStatusPill()
            val leftWrap = FrameLayout(this@MainActivity).apply {
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                addView(
                    hudStatusPillLeft,
                    FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.WRAP_CONTENT,
                        FrameLayout.LayoutParams.WRAP_CONTENT,
                        Gravity.CENTER_HORIZONTAL
                    )
                )
            }
            val rightWrap = FrameLayout(this@MainActivity).apply {
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                addView(
                    hudStatusPillRight,
                    FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.WRAP_CONTENT,
                        FrameLayout.LayoutParams.WRAP_CONTENT,
                        Gravity.CENTER_HORIZONTAL
                    )
                )
            }
            topHudContainer.addView(leftWrap)
            topHudContainer.addView(rightWrap)
            addView(
                topHudContainer,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    Gravity.TOP
                )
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

    private fun handleRingAction(action: RadialAppRing.RingAction) {
        val forward = FloatArray(3)
        orientationTracker.getForwardRay(forward)
        when (action) {
            RadialAppRing.RingAction.CINEMA -> dockPanel.showCinemaControls()
            RadialAppRing.RingAction.YOUTUBE -> browserPanel.openUrl("https://m.youtube.com", sideBySide = false)
            RadialAppRing.RingAction.BROWSER -> browserPanel.toggleVisibility()
            RadialAppRing.RingAction.APPS -> dockPanel.showAppsDrawer()
            RadialAppRing.RingAction.AIR_DRAW -> {
                airDrawingSystem.toggleDrawMode(forward)
            }
            RadialAppRing.RingAction.OBJECTS_3D -> {
                val spawned = spatialRenderer.interactive3DObjects.spawnNextInFront(forward)
                dockPanel.showStatusToast("Spawned 3D ${spawned.displayName}")
            }
            RadialAppRing.RingAction.POP_GAME -> {
                balloonPopGame.toggleGame(forward)
            }
            RadialAppRing.RingAction.SPACE_ROOM -> {
                val next = spatialRenderer.cycleEnvironment()
                vrConfig = spatialRenderer.config
                vrPrefs.save(vrConfig)
                btnEnv.text = shortEnvLabel(next)
                dockPanel.refreshDockStates(handTrackingController.isEnabled && !handTrackingController.isSleeping)
                dockPanel.showStatusToast("World: ${shortEnvLabel(next)}")
            }
            RadialAppRing.RingAction.WEATHER -> weatherWidget.toggleVisibility()
            RadialAppRing.RingAction.CLOCK -> clockWidget.toggleVisibility()
            RadialAppRing.RingAction.SNAPSHOT -> {
                spatialRenderer.requestSnapshot()
                dockPanel.showStatusToast("Capturing VR Snapshot...")
            }
            RadialAppRing.RingAction.THEATER_MODE -> toggleTheaterModeForPanel(SpatialRenderer.PRIMARY_PANEL_ID)
            RadialAppRing.RingAction.QUICK_PEEK -> {
                spatialRenderer.triggerQuickPeek()
                dockPanel.showStatusToast("Quick Peek: 5s Passthrough")
            }
            RadialAppRing.RingAction.GUIDE -> controlsGuide.toggleVisibility()
            RadialAppRing.RingAction.SETTINGS -> {
                dockPanel.calibrationPanel.visible = !dockPanel.calibrationPanel.visible
                if (dockPanel.calibrationPanel.visible && dockPanel.calibrationPanel.surface != null) {
                    dockPanel.calibrationHost.attach()
                }
                saveAllLayouts()
            }
            RadialAppRing.RingAction.CLOSE_CENTER -> spatialRenderer.radialAppRing.hide()
        }
    }

    private fun toggleTheaterModeForPanel(panelId: String) {
        val active = spatialRenderer.toggleTheaterMode(panelId, dockPanel.dockPanel) {
            vrConfig = spatialRenderer.config
            vrPrefs.save(vrConfig)
            saveAllLayouts()
            uiHandler.post {
                btnEnv.text = shortEnvLabel(vrConfig.environmentMode)
                dockPanel.refreshDockStates(handTrackingController.isEnabled && !handTrackingController.isSleeping)
                dockPanel.showStatusToast(if (spatialRenderer.isTheaterModeActive) "Theater Mode: ON" else "Theater Mode: OFF")
            }
        }
        if (active) {
            dockPanel.showStatusToast("Theater Mode: ON")
        }
    }

    private fun saveAllLayouts() {
        vrPrefs.savePanelLayouts(spatialRenderer.getAllPanels())
    }

    private fun restoreAllLayouts() {
        val all = spatialRenderer.getAllPanels()
        for (p in all) {
            val saved = vrPrefs.loadPanelLayout(p.id) ?: continue
            p.yawDeg = saved.yawDeg
            p.pitchDeg = saved.pitchDeg
            p.distanceM = saved.distanceM
            p.visible = saved.visible
            if (p.id != SpatialRenderer.PRIMARY_PANEL_ID) {
                p.widthM = saved.widthM
                p.heightM = saved.heightM
            } else {
                spatialRenderer.primaryTiltDeg = saved.pitchDeg
            }
        }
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
                touchDownX = event.x
                touchDownY = event.y
                prevTouchX = event.x
                prevTouchY = event.y
                touchDownMs = System.currentTimeMillis()
                touchMoved = false
                computeTouchOrGazeRay(event)

                if (spatialRenderer.radialAppRing.visible) {
                    val ringHover = spatialRenderer.radialAppRing.intersectRay(rayDir)
                    if (ringHover != RadialAppRing.HOVER_NONE) {
                        val action = spatialRenderer.radialAppRing.actionForIndex(ringHover)
                        spatialRenderer.radialAppRing.hide()
                        if (action != null) handleRingAction(action)
                        return true
                    }
                }

                val mode = spatialRenderer.interactionMode
                val secondaryOrInteractiveHit = spatialRenderer.raycastClosestPanel(
                    rayOrigin,
                    rayDir,
                    hitUv,
                    includePrimary = hybridInputManager.isPrimaryInteractive
                )
                val primaryCinemaHit = if (mode == SpatialRenderer.InteractionMode.UI &&
                    secondaryOrInteractiveHit == null &&
                    !hybridInputManager.isPrimaryInteractive &&
                    cinemaManager.isVideoActive
                ) {
                    val primary = spatialRenderer.getPrimaryPanel()
                    if (primary != null && primary.visible && primary.intersectRay(rayOrigin, rayDir, hitUv)) primary else null
                } else {
                    null
                }
                val hitPanel = secondaryOrInteractiveHit ?: primaryCinemaHit
                activeTouchPanelId = hitPanel?.id
                if (hitPanel != null) {
                    if (hitPanel.id != SpatialRenderer.PRIMARY_PANEL_ID || hybridInputManager.isPrimaryInteractive) {
                        dispatchTouchToPanel(hitPanel.id, hitUv[0], hitUv[1], MotionEvent.ACTION_DOWN)
                    }
                } else {
                    when (mode) {
                        SpatialRenderer.InteractionMode.DRAW -> {
                            isTouchDrawing = true
                            airDrawingSystem.onStrokeStart(rayDir, handTrackingController.lastPalmSizeNorm)
                        }
                        SpatialRenderer.InteractionMode.GAME -> {
                            balloonPopGame.popAtRay(rayDir)
                        }
                        SpatialRenderer.InteractionMode.UI -> {
                            isTouchRotatingObj = spatialRenderer.interactive3DObjects.startManualRotate(rayDir)
                        }
                    }
                }
            }
            MotionEvent.ACTION_MOVE -> {
                val dxPx = event.x - prevTouchX
                val dyPx = event.y - prevTouchY
                prevTouchX = event.x
                prevTouchY = event.y
                if (abs(event.x - touchDownX) > dp(10) || abs(event.y - touchDownY) > dp(10)) {
                    touchMoved = true
                }
                val targetId = activeTouchPanelId
                computeTouchOrGazeRay(event)
                if (targetId != null) {
                    val panel = spatialRenderer.getPanel(targetId)
                    if (panel != null && panel.intersectRay(rayOrigin, rayDir, hitUv)) {
                        if (targetId != SpatialRenderer.PRIMARY_PANEL_ID || hybridInputManager.isPrimaryInteractive) {
                            dispatchTouchToPanel(targetId, hitUv[0], hitUv[1], MotionEvent.ACTION_MOVE)
                        }
                    }
                } else if (isTouchDrawing && spatialRenderer.interactionMode == SpatialRenderer.InteractionMode.DRAW) {
                    airDrawingSystem.onStrokeMove(rayDir, handTrackingController.lastPalmSizeNorm)
                } else if (isTouchRotatingObj && spatialRenderer.interactionMode == SpatialRenderer.InteractionMode.UI) {
                    val scale = 0.08f
                    spatialRenderer.interactive3DObjects.dragManualRotate(dxPx * scale, -dyPx * scale)
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val targetId = activeTouchPanelId
                activeTouchPanelId = null
                val wasQuickTap = event.actionMasked == MotionEvent.ACTION_UP &&
                    !touchMoved &&
                    (System.currentTimeMillis() - touchDownMs <= 420L)
                computeTouchOrGazeRay(event)
                if (targetId != null) {
                    val panel = spatialRenderer.getPanel(targetId)
                    panel?.intersectRay(rayOrigin, rayDir, hitUv)
                    if (targetId != SpatialRenderer.PRIMARY_PANEL_ID || hybridInputManager.isPrimaryInteractive) {
                        dispatchTouchToPanel(targetId, hitUv[0], hitUv[1], event.actionMasked)
                    }
                    if (wasQuickTap && panel != null && spatialRenderer.interactionMode == SpatialRenderer.InteractionMode.UI) {
                        hybridInputManager.handleQuickTapOnPanel(panel)
                    }
                } else {
                    if (isTouchDrawing) {
                        airDrawingSystem.onStrokeEnd()
                        isTouchDrawing = false
                    }
                    if (isTouchRotatingObj) {
                        spatialRenderer.interactive3DObjects.endManualRotate()
                        isTouchRotatingObj = false
                    }
                    if (event.actionMasked == MotionEvent.ACTION_UP && !touchMoved &&
                        spatialRenderer.interactionMode == SpatialRenderer.InteractionMode.UI
                    ) {
                        if (overlayBar.visibility == View.VISIBLE) {
                            hideOverlayNow()
                        } else {
                            showOverlayTemporarily()
                        }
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
            setColor(Color.argb(175, 10, 14, 24))
            cornerRadius = dp(12).toFloat()
            setStroke(dp(1), Color.argb(115, 94, 224, 255))
        }
        return TextView(this).apply {
            background = bg
            setTextColor(Color.rgb(215, 245, 255))
            textSize = 11f
            val ph = dp(10)
            val pv = dp(4)
            setPadding(ph, pv, ph, pv)
        }
    }

    private fun isWifiConnected(): Boolean {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
        val net = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(net) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
    }

    private fun updateHudPillText() {
        val sbs = spatialRenderer.config.sbsEnabled
        val modeLabel = if (sbs) "SBS" else "Mono"
        val timeStr = hudTimeFmt.format(Date())
        val wifiStr = if (isWifiConnected()) "📶 Wi-Fi" else "⊘ No Wi-Fi"
        val tempC = batteryTempTenthsC / 10f
        val thermalBadge = if (tempC > 43.0f) "  |  🔥 ${"%.1f".format(Locale.US, tempC)}°C" else ""
        val text = "🕒 $timeStr  |  🔋 $batteryPct%  |  $wifiStr$thermalBadge  |  $modeLabel ($lastHandStatus:$lastHandCount)"

        val pillBgColor = if (tempC > 43.0f) Color.argb(195, 76, 22, 16) else Color.argb(175, 10, 14, 24)
        (hudStatusPillLeft.background as? GradientDrawable)?.setColor(pillBgColor)
        (hudStatusPillRight.background as? GradientDrawable)?.setColor(pillBgColor)

        hudStatusPillLeft.text = text
        hudStatusPillRight.text = text
        (hudStatusPillRight.parent as? View)?.visibility = if (sbs) View.VISIBLE else View.GONE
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
            saveAllLayouts()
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
        registerReceiver(batteryReceiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        uiHandler.removeCallbacks(hudTickerRunnable)
        uiHandler.post(hudTickerRunnable)
        orientationTracker.start()
        spatialRenderer.syncPassthroughPowerState()
        hybridInputManager.start()
        if (shouldAutoStartHands()) {
            handTrackingController.start()
        }
        glSurfaceView.onResume()
        dockPanel.attachAllIfReady()
        clockWidget.attachIfReady()
        weatherWidget.attachIfReady()
        controlsGuide.attachIfReady()
        airDrawingSystem.attachIfReady()
        balloonPopGame.attachIfReady()
    }

    override fun onPause() {
        uiHandler.removeCallbacks(hideOverlayRunnable)
        uiHandler.removeCallbacks(hudTickerRunnable)
        runCatching { unregisterReceiver(batteryReceiver) }
        saveAllLayouts()
        vrPrefs.save(spatialRenderer.config)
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
        uiHandler.removeCallbacks(hudTickerRunnable)
        hybridInputManager.stop()
        handTrackingController.release()
        voiceCommandController.release()
        shizukuAppRunner.release()
        clockWidget.release()
        weatherWidget.release()
        controlsGuide.release()
        airDrawingSystem.release()
        balloonPopGame.release()
        dockPanel.release()
        browserPanel.release()
        cinemaManager.release()
        snapshotManager.release()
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
            add(Manifest.permission.ACCESS_COARSE_LOCATION)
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
