package com.manivr.vision.ui

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Size
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import androidx.media3.common.C
import com.manivr.vision.apps.ShizukuAppRunner
import com.manivr.vision.browser.SpatialBrowserPanel
import com.manivr.vision.cinema.AudioEnhancerController
import com.manivr.vision.cinema.CinemaPlayerManager
import com.manivr.vision.cinema.PrivateVaultManager
import com.manivr.vision.cinema.SleepTimerOption
import com.manivr.vision.cinema.SpatialPhotoViewer
import com.manivr.vision.cinema.WifiMediaServer
import com.manivr.vision.engine.AspectRatioMode
import com.manivr.vision.engine.EnvironmentMode
import com.manivr.vision.engine.ProjectionMode
import com.manivr.vision.engine.SpatialPanel
import com.manivr.vision.engine.SpatialRenderer
import com.manivr.vision.engine.SpatialSnapper
import com.manivr.vision.engine.VrPrefs
import com.manivr.vision.engine.WorkspaceLayoutMode
import kotlin.math.roundToInt

class SpatialDockPanel(
    private val context: Context,
    private val renderer: SpatialRenderer,
    private val vrPrefs: VrPrefs,
    private val cinemaManager: CinemaPlayerManager,
    private val photoViewer: SpatialPhotoViewer,
    private val wifiMediaServer: WifiMediaServer,
    private val privateVaultManager: PrivateVaultManager,
    private val browserPanel: SpatialBrowserPanel,
    private val shizukuAppRunner: ShizukuAppRunner,
    private val onPickSafVideo: () -> Unit,
    private val onPickSafSubtitle: () -> Unit,
    private val onPickSafOtgFolder: () -> Unit,
    private val onPickSafVaultVideo: () -> Unit,
    private val onVoiceMicClick: () -> Unit,
    private val onToggleHands: () -> Boolean,
    private val onSyncPrimaryInteractive: (Boolean) -> Unit,
    private val onQuickPeek: () -> Unit,
    private val onSnapshot: () -> Unit,
    private val onToggleClock: () -> Unit,
    private val onToggleWeather: () -> Unit,
    private val onToggleStickyNotes: () -> Unit,
    private val onToggleUtilities: () -> Unit,
    private val onToggleRecord: () -> Unit,
    private val onToggleRecordAudio: () -> Boolean,
    private val isRecordingProvider: () -> Boolean,
    private val onToggleGuide: () -> Unit,
    private val onToggleDrawMode: () -> Unit,
    private val onSpawn3DObject: () -> Unit,
    private val onTogglePopGame: () -> Unit,
    private val onToggleTheater: (String) -> Unit,
    private val onBringAllHere: () -> Unit,
    private val onResetLayout: () -> Unit,
    private val onApplyRefreshRate: (Int) -> Unit,
    private val onSetHandTrackingEnabled: (Boolean) -> Unit,
    private val onEnvironmentChanged: (EnvironmentMode) -> Unit,
    private val onWorkspaceLayoutModeChanged: (WorkspaceLayoutMode) -> Unit,
    private val onClearDrawings: () -> Unit,
    private val onLaunchTutorial: () -> Unit,
    private val onHudPreferenceChanged: () -> Unit,
    private val onLayoutChanged: () -> Unit
) {
    private val uiHandler = Handler(Looper.getMainLooper())

    val dockPanel = SpatialPanel(
        id = DOCK_PANEL_ID,
        yawDeg = 0f,
        pitchDeg = -18f,
        distanceM = 1.6f,
        widthM = 2.0f,
        heightM = 0.62f,
        curvatureDeg = 24f,
        visible = true,
        isTransparent = true
    )

    val cinemaControlsPanel = SpatialPanel(
        id = CINEMA_CONTROLS_PANEL_ID,
        yawDeg = -36f,
        pitchDeg = -4f,
        distanceM = 2.55f,
        widthM = 2.05f,
        heightM = 1.32f,
        curvatureDeg = 22f,
        visible = false
    )

    val calibrationPanel = SpatialPanel(
        id = CALIBRATION_PANEL_ID,
        yawDeg = 0f,
        pitchDeg = 0f,
        distanceM = 2.30f,
        widthM = 1.98f,
        heightM = 1.28f,
        curvatureDeg = 18f,
        visible = false
    )

    val appsDrawerPanel = SpatialPanel(
        id = APPS_DRAWER_PANEL_ID,
        yawDeg = -36f,
        pitchDeg = 0f,
        distanceM = 2.40f,
        widthM = 2.02f,
        heightM = 1.30f,
        curvatureDeg = 20f,
        visible = false
    )

    val dockHost: VirtualPanelHost
    val cinemaControlsHost: VirtualPanelHost
    val calibrationHost: VirtualPanelHost
    val appsDrawerHost: VirtualPanelHost
    private var cinemaHomeHost: VirtualPanelHost? = null

    private val extraHosts = ArrayList<VirtualPanelHost>()
    private var allHosts: List<VirtualPanelHost> = emptyList()

    fun registerExtraHost(host: VirtualPanelHost) {
        if (extraHosts.none { it.panel.id == host.panel.id }) {
            extraHosts.add(host)
            rebuildAllHosts()
        }
    }

    private fun rebuildAllHosts() {
        val list = ArrayList<VirtualPanelHost>()
        cinemaHomeHost?.let { list.add(it) }
        list.addAll(listOf(dockHost, cinemaControlsHost, calibrationHost, appsDrawerHost, browserPanel.host))
        list.addAll(extraHosts)
        allHosts = list
    }

    private var playPauseBtn: Button? = null
    private var timeLabel: TextView? = null
    private var seekBar: SeekBar? = null
    private var btSyncLabel: TextView? = null
    private var abLoopLabel: TextView? = null
    private var sleepTimerLabel: TextView? = null
    private var projStatusLabel: TextView? = null
    private var subSyncLabel: TextView? = null
    private var airStreamStatusLabel: TextView? = null
    private var airStreamToggleBtn: Button? = null
    private var airStreamFilesContainer: LinearLayout? = null
    private var otgFilesContainer: LinearLayout? = null
    private var vaultContainer: LinearLayout? = null
    private var vaultPinDisplay: TextView? = null
    private var vaultPinBuffer: String = ""
    private var photoStatusLabel: TextView? = null
    private var photoFoldersContainer: LinearLayout? = null
    private var photoListContainer: LinearLayout? = null
    private var selectedPhotoFolder: String? = null
    private var activeCinemaTab: Int = 0
    private val cinemaTabButtons = ArrayList<Button>()
    private val cinemaTabBodies = ArrayList<LinearLayout>()
    private var videoListContainer: LinearLayout? = null
    private var homeVideosContainer: LinearLayout? = null
    private var recentStreamsContainer: LinearLayout? = null
    private var tracksContainer: LinearLayout? = null
    private var dockWorldsBtn: Button? = null
    private var dockSbsBtn: Button? = null
    private var dockHandsBtn: Button? = null
    private var dockRecBtn: Button? = null
    private var dockStatusLabel: TextView? = null
    private var settingsHubView: SettingsHubPanel? = null
    private var appLibraryView: AppLibraryPanel? = null
    private var autoHideDuringMovie: Boolean = false
    private var otgTreeUri: Uri? = null

    var onVideoSourceStarted: ((String) -> Unit)? = null
    var onVideoStoppedToHome: (() -> Unit)? = null
    var onPlaybackActiveChanged: ((Boolean) -> Unit)? = null

    private val progressTicker = object : Runnable {
        override fun run() {
            updatePlaybackProgressUi()
            uiHandler.postDelayed(this, 500L)
        }
    }

    init {
        renderer.addSecondaryPanel(dockPanel)
        renderer.addSecondaryPanel(cinemaControlsPanel)
        renderer.addSecondaryPanel(calibrationPanel)
        renderer.addSecondaryPanel(appsDrawerPanel)

        dockHost = VirtualPanelHost(
            appContext = context,
            panel = dockPanel,
            virtualWidth = 1280,
            virtualHeight = 400,
            densityDpi = 200,
            transparentBackground = true
        ) { ctx, _ -> buildDockView(ctx) }

        cinemaControlsHost = VirtualPanelHost(
            appContext = context,
            panel = cinemaControlsPanel,
            virtualWidth = 1280,
            virtualHeight = 820,
            densityDpi = 220,
            transparentBackground = false
        ) { ctx, host -> buildCinemaControlsView(ctx, host) }

        calibrationHost = VirtualPanelHost(
            appContext = context,
            panel = calibrationPanel,
            virtualWidth = 1240,
            virtualHeight = 820,
            densityDpi = 220,
            transparentBackground = false
        ) { ctx, _ ->
            SettingsHubPanel(
                appContext = context,
                uiContext = ctx,
                panel = calibrationPanel,
                renderer = renderer,
                vrPrefs = vrPrefs,
                cinemaManager = cinemaManager,
                shizukuAppRunner = shizukuAppRunner,
                onApplyRefreshRate = onApplyRefreshRate,
                onSetHandTrackingEnabled = onSetHandTrackingEnabled,
                onEnvironmentChanged = onEnvironmentChanged,
                onWorkspaceLayoutModeChanged = onWorkspaceLayoutModeChanged,
                onClearDrawings = onClearDrawings,
                onResetAppOrder = { appLibraryView?.resetOrderAndRefresh() },
                onResetLayout = onResetLayout,
                onBringAllHere = onBringAllHere,
                onLaunchTutorial = onLaunchTutorial,
                onHudPreferenceChanged = onHudPreferenceChanged,
                onLayoutChanged = onLayoutChanged,
                onStatusToast = { msg -> showStatusToast(msg) },
                onClose = {
                    calibrationPanel.visible = false
                    onLayoutChanged()
                }
            ).also { settingsHubView = it }
        }

        appsDrawerHost = VirtualPanelHost(
            appContext = context,
            panel = appsDrawerPanel,
            virtualWidth = 1240,
            virtualHeight = 820,
            densityDpi = 220,
            transparentBackground = false
        ) { ctx, host ->
            AppLibraryPanel(
                uiContext = ctx,
                panel = appsDrawerPanel,
                host = host,
                renderer = renderer,
                vrPrefs = vrPrefs,
                shizukuAppRunner = shizukuAppRunner,
                browserPanel = browserPanel,
                onLaunchNativeModule = { moduleId -> launchNativeVrModule(moduleId) },
                onToggleTheater = onToggleTheater,
                onLayoutChanged = onLayoutChanged,
                onClose = {
                    appsDrawerPanel.visible = false
                    onLayoutChanged()
                }
            ).also { appLibraryView = it }
        }

        rebuildAllHosts()

        cinemaManager.onBeforeVideoAttach = {
            photoViewer.closePhotoMode()
            cinemaHomeHost?.release()
            onSyncPrimaryInteractive(false)
        }
        cinemaManager.onReturnedToHome = {
            uiHandler.post {
                attachCinemaHomeIfIdle()
                onVideoStoppedToHome?.invoke()
            }
        }
        cinemaManager.onPlaybackStateChanged = {
            uiHandler.post {
                val playing = cinemaManager.isPlaying()
                playPauseBtn?.text = if (playing) "Pause" else "Play"
                if (autoHideDuringMovie && playing) {
                    dockPanel.visible = false
                }
                onPlaybackActiveChanged?.invoke(playing)
            }
        }
        cinemaManager.onTracksChanged = {
            uiHandler.post { refreshTracksUi() }
        }
        cinemaManager.onProjectionAutoDetected = { detected ->
            uiHandler.post {
                projStatusLabel?.text = "Projection: ${detected.name} (Auto)"
                showStatusToast("Auto 3D/VR: ${detected.name}")
            }
        }
        cinemaManager.onError = { err ->
            showStatusToast(err)
        }

        photoViewer.onBeforePhotoOpen = {
            uiHandler.post {
                if (cinemaManager.isVideoActive) {
                    cinemaManager.pausePlayback()
                }
                cinemaHomeHost?.release()
                onSyncPrimaryInteractive(false)
            }
        }
        photoViewer.onPhotoStateChanged = {
            uiHandler.post {
                refreshPhotoStatusUi()
                if (!photoViewer.isPhotoActive && !cinemaManager.isVideoActive) {
                    attachCinemaHomeIfIdle()
                }
            }
        }
        photoViewer.onError = { err -> showStatusToast(err) }

        wifiMediaServer.onUrlPushed = { url ->
            uiHandler.post {
                onVideoSourceStarted?.invoke(url)
                cinemaManager.playUrl(url)
                refreshRecentStreams()
                showStatusToast("Air-Stream URL: $url")
            }
        }
        wifiMediaServer.onPlayFileRequested = { file ->
            uiHandler.post {
                onVideoSourceStarted?.invoke(file.uri.toString())
                cinemaManager.playUri(file.uri, explicitTitle = file.name)
                showStatusToast("Air-Stream: ${file.name}")
            }
        }
        wifiMediaServer.onUploadProgress = { st ->
            uiHandler.post {
                airStreamStatusLabel?.text = if (st.active) {
                    "Uploading ${st.fileName}: ${st.progressPercent}%"
                } else {
                    wifiMediaServer.getServerUrl()?.let { "Server ON: $it" } ?: "Server ON (no Wi-Fi IP)"
                }
            }
        }
        wifiMediaServer.onLibraryChanged = {
            uiHandler.post { refreshAirStreamFiles() }
        }
        vrPrefs.getLastSafTreeUri()?.let { raw ->
            runCatching { otgTreeUri = Uri.parse(raw) }
        }
    }

    fun attachAllIfReady() {
        ensureCinemaHomeHost()
        if (dockPanel.surface != null) dockHost.attach()
        if (cinemaControlsPanel.surface != null) cinemaControlsHost.attach()
        if (calibrationPanel.surface != null) calibrationHost.attach()
        if (appsDrawerPanel.surface != null) appsDrawerHost.attach()
        browserPanel.attachIfReady()
        shizukuAppRunner.attachVirtualDisplayIfReady()
        if (cinemaManager.isVideoActive) {
            cinemaHomeHost?.release()
            onSyncPrimaryInteractive(false)
            cinemaManager.attachVideoSurface()
        } else {
            attachCinemaHomeIfIdle()
        }
        uiHandler.removeCallbacks(progressTicker)
        uiHandler.post(progressTicker)
    }

    private fun ensureCinemaHomeHost() {
        if (cinemaHomeHost != null) return
        val primary = renderer.getPrimaryPanel() ?: return
        val homeHost = VirtualPanelHost(
            appContext = context,
            panel = primary,
            virtualWidth = 1280,
            virtualHeight = 720,
            densityDpi = 200,
            transparentBackground = false
        ) { ctx, host -> buildCinemaHomeView(ctx, host) }
        cinemaHomeHost = homeHost
        rebuildAllHosts()
    }

    private fun attachCinemaHomeIfIdle() {
        ensureCinemaHomeHost()
        val primary = renderer.getPrimaryPanel() ?: return
        if (!cinemaManager.isVideoActive && !photoViewer.isPhotoActive && primary.surface != null) {
            cinemaHomeHost?.attach()
            onSyncPrimaryInteractive(true)
            refreshHomeVideos()
        }
    }

    fun refreshHomeIfIdle() {
        if (!cinemaManager.isVideoActive && !photoViewer.isPhotoActive) {
            refreshHomeVideos()
        }
    }

    fun onSafOtgFolderPicked(treeUri: Uri) {
        otgTreeUri = treeUri
        showCinemaControls(initialTab = 3)
        refreshOtgVideos()
        showStatusToast("USB OTG / SAF folder loaded")
    }

    fun refreshVaultUi() {
        uiHandler.post { rebuildVaultSection() }
    }

    fun refreshDockStates(handsActive: Boolean) {
        uiHandler.post {
            dockSbsBtn?.text = if (renderer.config.sbsEnabled) "VR: SBS" else "VR: Mono"
            dockWorldsBtn?.text = "Worlds: ${shortEnv(renderer.config.environmentMode)}"
            dockHandsBtn?.text = if (handsActive) "Hands: ON" else "Hands: OFF"
            val rec = isRecordingProvider()
            dockRecBtn?.text = if (rec) "⏹ Stop" else "⏺ Rec"
            dockRecBtn?.setBackgroundColor(if (rec) Color.rgb(176, 36, 46) else Color.rgb(38, 50, 76))
        }
    }

    fun showStatusToast(message: String) {
        uiHandler.post {
            if (renderer.config.dndHideNotifications) {
                dockStatusLabel?.text = "DND"
            } else {
                dockStatusLabel?.text = message
            }
        }
    }

    fun openSettingsHub() {
        calibrationPanel.visible = true
        if (calibrationPanel.surface != null) calibrationHost.attach()
        settingsHubView?.refreshLiveStates()
        onLayoutChanged()
    }

    fun refreshSettingsHub() {
        settingsHubView?.refreshLiveStates()
    }

    fun showAppsDrawer() {
        cinemaControlsPanel.visible = false
        appsDrawerPanel.visible = true
        renderer.getPrimaryPanel()?.let {
            SpatialSnapper.snapSecondaryPanel(it, appsDrawerPanel, SpatialSnapper.SnapSide.LEFT, gapDeg = 4f)
        }
        if (appsDrawerPanel.surface != null) appsDrawerHost.attach()
        shizukuAppRunner.checkAndBind()
        refreshAppsDrawerUi()
    }

    private fun launchNativeVrModule(moduleId: String) {
        when (moduleId) {
            "vr:cinema" -> showCinemaControls()
            "vr:browser" -> browserPanel.showFrontOrSide(sideBySide = false)
            "vr:youtube" -> browserPanel.openUrl("https://m.youtube.com", sideBySide = false)
            "vr:draw" -> onToggleDrawMode()
            "vr:objects3d" -> onSpawn3DObject()
            "vr:popgame" -> onTogglePopGame()
            "vr:clock" -> onToggleClock()
            "vr:weather" -> onToggleWeather()
            "vr:sticky" -> onToggleStickyNotes()
            "vr:utilities" -> onToggleUtilities()
            "vr:record" -> onToggleRecord()
            "vr:guide" -> onToggleGuide()
            "vr:settings" -> openSettingsHub()
            "vr:tutorial" -> onLaunchTutorial()
        }
        onLayoutChanged()
    }

    fun findHostForPanel(panelId: String): VirtualPanelHost? =
        allHosts.firstOrNull { it.panel.id == panelId }

    fun toggleDockVisibility(): Boolean {
        dockPanel.visible = !dockPanel.visible
        return dockPanel.visible
    }

    fun showCinemaControls(initialTab: Int? = null) {
        appsDrawerPanel.visible = false
        cinemaControlsPanel.visible = true
        renderer.getPrimaryPanel()?.let {
            SpatialSnapper.snapSecondaryPanel(it, cinemaControlsPanel, SpatialSnapper.SnapSide.LEFT, gapDeg = 4f)
        }
        if (cinemaControlsPanel.surface != null) cinemaControlsHost.attach()
        if (initialTab != null) {
            selectCinemaTab(initialTab)
        }
        refreshLocalVideos()
        refreshRecentStreams()
        refreshTracksUi()
        refreshAirStreamFiles()
        refreshOtgVideos()
        rebuildVaultSection()
        refreshPhotosBrowser()
    }

    fun release() {
        uiHandler.removeCallbacks(progressTicker)
        cinemaHomeHost?.release()
        dockHost.release()
        cinemaControlsHost.release()
        calibrationHost.release()
        appsDrawerHost.release()
    }

    private fun dockTileButton(
        ctx: Context,
        label: String,
        accent: Boolean = false,
        fillColor: Int? = null,
        onClick: () -> Unit
    ): Button {
        val density = ctx.resources.displayMetrics.density
        val minH = (56f * density).roundToInt()
        return Button(ctx).apply {
            text = label
            textSize = 18f
            typeface = Typeface.DEFAULT_BOLD
            isAllCaps = false
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply {
                setColor(fillColor ?: if (accent) Color.rgb(24, 128, 224) else Color.rgb(34, 44, 68))
                cornerRadius = 18f
                setStroke(2, Color.argb(120, 94, 224, 255))
            }
            setPadding(20, 12, 20, 12)
            minimumHeight = minH
            minHeight = minH
            minWidth = 0
            minimumWidth = 0
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(6, 4, 6, 4) }
            setOnClickListener { onClick() }
        }
    }

    private fun buildDockView(ctx: Context): View {
        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            background = SpatialUiStyle.glassPanelDrawable(
                fillColor = Color.argb(230, 12, 17, 30),
                strokeColor = Color.argb(160, 94, 224, 255),
                radiusPx = 28f
            )
            setPadding(18, 14, 18, 14)
        }

        // Row 1 (Big Quest-scale launcher tiles)
        val row1 = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }

        row1.addView(dockTileButton(ctx, "Cinema", accent = true) {
            if (cinemaControlsPanel.visible) {
                cinemaControlsPanel.visible = false
            } else {
                showCinemaControls()
            }
            onLayoutChanged()
        })

        row1.addView(dockTileButton(ctx, "YouTube", fillColor = Color.rgb(176, 32, 42)) {
            browserPanel.openUrl("https://m.youtube.com", sideBySide = false)
        })

        row1.addView(dockTileButton(ctx, "Browser") {
            browserPanel.toggleVisibility()
        })

        row1.addView(dockTileButton(ctx, "Apps") {
            if (appsDrawerPanel.visible) {
                appsDrawerPanel.visible = false
            } else {
                showAppsDrawer()
            }
            onLayoutChanged()
        })

        val worldsBtn = dockTileButton(ctx, "Worlds: ${shortEnv(renderer.config.environmentMode)}") {
            val next = renderer.cycleEnvironment()
            vrPrefs.save(renderer.config)
            dockWorldsBtn?.text = "Worlds: ${shortEnv(next)}"
        }
        dockWorldsBtn = worldsBtn
        row1.addView(worldsBtn)

        row1.addView(dockTileButton(ctx, "Clock") { onToggleClock() })
        row1.addView(dockTileButton(ctx, "Weather") { onToggleWeather() })
        row1.addView(dockTileButton(ctx, "Notes", fillColor = Color.rgb(118, 92, 24)) { onToggleStickyNotes() })
        row1.addView(dockTileButton(ctx, "Calc/Timer", fillColor = Color.rgb(34, 96, 114)) { onToggleUtilities() })
        row1.addView(dockTileButton(ctx, "Draw", fillColor = Color.rgb(42, 92, 138)) { onToggleDrawMode() })
        row1.addView(dockTileButton(ctx, "3D Obj", fillColor = Color.rgb(92, 54, 148)) { onSpawn3DObject() })
        row1.addView(dockTileButton(ctx, "Pop Game", fillColor = Color.rgb(154, 48, 108)) { onTogglePopGame() })
        row1.addView(dockTileButton(ctx, "Guide") { onToggleGuide() })

        row1.addView(dockTileButton(ctx, "Settings") {
            calibrationPanel.visible = !calibrationPanel.visible
            if (calibrationPanel.visible) {
                if (calibrationPanel.surface != null) calibrationHost.attach()
                settingsHubView?.refreshLiveStates()
            }
            onLayoutChanged()
        })
        root.addView(row1)

        // Row 2 (Controls)
        val row2 = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(8, 10, 8, 2)
        }

        val dimLabel = SpatialUiStyle.labelText(
            ctx,
            "Dim ${(renderer.config.passthroughDimmer * 100).roundToInt()}%",
            sizeSp = 16f
        ).apply {
            typeface = Typeface.DEFAULT_BOLD
            setPadding(6, 0, 6, 0)
        }
        row2.addView(dimLabel)

        val dimSeek = SeekBar(ctx).apply {
            max = 100
            progress = (renderer.config.passthroughDimmer * 100).roundToInt()
            layoutParams = LinearLayout.LayoutParams(190, LinearLayout.LayoutParams.WRAP_CONTENT)
                .apply { setMargins(4, 0, 8, 0) }
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    if (fromUser) {
                        val alpha = p / 100f
                        renderer.setPassthroughDimmer(alpha)
                        vrPrefs.save(renderer.config)
                        dimLabel.text = "Dim $p%"
                    }
                }
                override fun onStartTrackingTouch(sb: SeekBar?) = Unit
                override fun onStopTrackingTouch(sb: SeekBar?) = Unit
            })
        }
        row2.addView(dimSeek)

        val sbsBtn = dockTileButton(ctx, if (renderer.config.sbsEnabled) "VR: SBS" else "VR: Mono") {
            val sbs = renderer.toggleSbsMode()
            vrPrefs.save(renderer.config)
            dockSbsBtn?.text = if (sbs) "VR: SBS" else "VR: Mono"
        }
        dockSbsBtn = sbsBtn
        row2.addView(sbsBtn)

        row2.addView(dockTileButton(ctx, "Recenter") {
            renderer.recenterYaw()
        })

        row2.addView(dockTileButton(ctx, "Bed Mode") {
            renderer.recenterLyingDown()
        })

        row2.addView(dockTileButton(ctx, "Peek", fillColor = Color.rgb(32, 118, 132)) {
            onQuickPeek()
        })

        row2.addView(dockTileButton(ctx, "Snap") {
            onSnapshot()
        })

        val recBtn = dockTileButton(ctx, if (isRecordingProvider()) "⏹ Stop" else "⏺ Rec") {
            onToggleRecord()
        }
        dockRecBtn = recBtn
        row2.addView(recBtn)

        var recMicBtn: Button? = null
        recMicBtn = dockTileButton(ctx, if (vrPrefs.isRecorderMicEnabled()) "Rec: Mic" else "Rec: Mute") {
            val micOn = onToggleRecordAudio()
            recMicBtn?.text = if (micOn) "Rec: Mic" else "Rec: Mute"
        }
        row2.addView(recMicBtn)

        val handsBtn = dockTileButton(ctx, "Hands: ON", accent = true) {
            val active = onToggleHands()
            dockHandsBtn?.text = if (active) "Hands: ON" else "Hands: OFF"
        }
        dockHandsBtn = handsBtn
        row2.addView(handsBtn)

        row2.addView(dockTileButton(ctx, "Mic") {
            onVoiceMicClick()
        })

        row2.addView(SpatialUiStyle.pillButton(ctx, "−") {
            dockPanel.resizeBy(0.90f)
            onLayoutChanged()
        })
        row2.addView(SpatialUiStyle.pillButton(ctx, "+") {
            dockPanel.resizeBy(1.12f)
            onLayoutChanged()
        })

        root.addView(row2)

        val statusTv = SpatialUiStyle.labelText(ctx, "Ready", sizeSp = 13f).apply {
            setTextColor(Color.rgb(94, 224, 255))
            gravity = Gravity.CENTER
            setPadding(0, 4, 0, 0)
        }
        dockStatusLabel = statusTv
        root.addView(statusTv)

        return root
    }

    private fun buildCinemaHomeView(ctx: Context, host: VirtualPanelHost): View {
        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(10, 14, 24))
            setPadding(28, 22, 28, 22)
        }

        val header = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, 14)
        }
        val titleTv = TextView(ctx).apply {
            text = "MANI VR VISION  •  Spatial IMAX Home"
            textSize = 24f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.rgb(94, 224, 255))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        header.addView(titleTv)
        header.addView(dockTileButton(ctx, "Theater") {
            onToggleTheater(SpatialRenderer.PRIMARY_PANEL_ID)
        })
        header.addView(dockTileButton(ctx, "Open YouTube", fillColor = Color.rgb(176, 32, 42)) {
            browserPanel.openUrl("https://m.youtube.com", sideBySide = false)
        })
        header.addView(dockTileButton(ctx, "Open Browser", accent = true) {
            browserPanel.showFrontOrSide(sideBySide = false)
        })
        header.addView(dockTileButton(ctx, "Photos 360") {
            showCinemaControls(initialTab = 4)
            onLayoutChanged()
        })
        header.addView(dockTileButton(ctx, "Pick Video File") {
            onPickSafVideo()
        })
        root.addView(header)

        // Direct Stream URL row
        val urlRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 4, 0, 14)
        }
        val urlInput = EditText(ctx).apply {
            hint = "Stream URL (.m3u8 / LAN HTTP / Jellyfin / Plex)..."
            setTextColor(Color.WHITE)
            setHintTextColor(Color.GRAY)
            textSize = 17f
            setBackgroundColor(Color.rgb(24, 32, 50))
            setPadding(16, 14, 16, 14)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener {
                host.showSoftKeyboard(this) { url ->
                    onVideoSourceStarted?.invoke(url)
                    cinemaManager.playUrl(url)
                }
            }
        }
        urlRow.addView(urlInput)
        urlRow.addView(dockTileButton(ctx, "Keyboard") {
            host.showSoftKeyboard(urlInput) { url ->
                onVideoSourceStarted?.invoke(url)
                cinemaManager.playUrl(url)
            }
        })
        urlRow.addView(dockTileButton(ctx, "Play Stream URL", accent = true) {
            val u = urlInput.text.toString()
            onVideoSourceStarted?.invoke(u)
            cinemaManager.playUrl(u)
        })
        root.addView(urlRow)

        val secRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        secRow.addView(TextView(ctx).apply {
            text = "Local Videos (MediaStore)"
            textSize = 18f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        secRow.addView(dockTileButton(ctx, "Refresh Videos") {
            refreshHomeVideos()
        })
        root.addView(secRow)

        val scroll = ScrollView(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }
        val list = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 8, 0, 8)
        }
        homeVideosContainer = list
        scroll.addView(list)
        root.addView(scroll)

        refreshHomeVideos()
        return root
    }

    private fun refreshHomeVideos() {
        val box = homeVideosContainer ?: return
        val ctx = box.context
        uiHandler.post {
            box.removeAllViews()
            val items = cinemaManager.queryLocalVideos()
            if (items.isEmpty()) {
                box.addView(TextView(ctx).apply {
                    text = "No local videos found yet. Tap 'Pick Video File', 'Open YouTube', or enter a Stream URL above."
                    textSize = 16f
                    setTextColor(Color.rgb(185, 200, 224))
                    setPadding(8, 16, 8, 16)
                })
                return@post
            }
            for (item in items.take(24)) {
                val row = LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    background = SpatialUiStyle.glassPanelDrawable(
                        fillColor = Color.rgb(20, 27, 44),
                        strokeColor = Color.argb(80, 94, 224, 255),
                        radiusPx = 14f
                    )
                    setPadding(12, 10, 12, 10)
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { setMargins(0, 6, 0, 6) }
                }

                val thumb = ImageView(ctx).apply {
                    layoutParams = LinearLayout.LayoutParams(128, 72).apply { setMargins(0, 0, 16, 0) }
                    setBackgroundColor(Color.rgb(12, 16, 26))
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        runCatching {
                            setImageBitmap(context.contentResolver.loadThumbnail(item.uri, Size(256, 144), null))
                        }
                    }
                }
                row.addView(thumb)

                val dur = formatMs(item.durationMs)
                val res = if (item.width > 0) "${item.width}x${item.height}" else "Video"
                val info = TextView(ctx).apply {
                    text = "${item.title}\n${item.folder}  •  $res  •  $dur"
                    textSize = 16f
                    setTextColor(Color.WHITE)
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                }
                row.addView(info)

                row.addView(dockTileButton(ctx, "Play", accent = true) {
                    onVideoSourceStarted?.invoke(item.uri.toString())
                    cinemaManager.playUri(item.uri)
                })
                box.addView(row)
            }
        }
    }

    fun refreshAppsDrawerUi() {
        appLibraryView?.refresh()
    }

    private fun buildCinemaControlsView(ctx: Context, host: VirtualPanelHost): View {
        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = SpatialUiStyle.glassPanelDrawable()
        }

        root.addView(
            SpatialUiStyle.buildWindowManipulationBar(
                ctx = ctx,
                title = "IMAX Cinema Pro V2  •  Media3 & Spatial Photos",
                panel = cinemaControlsPanel,
                renderer = renderer,
                onTheaterClick = { onToggleTheater(SpatialRenderer.PRIMARY_PANEL_ID) },
                onLayoutChanged = onLayoutChanged,
                onClose = {
                    cinemaControlsPanel.visible = false
                    onLayoutChanged()
                }
            )
        )

        // Sub-navigation tabs
        cinemaTabButtons.clear()
        cinemaTabBodies.clear()
        val tabBar = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.rgb(16, 22, 36))
            setPadding(12, 6, 12, 6)
        }
        val tabTitles = listOf("Player", "Image & Subs", "Audio FX", "Sources & Vault", "Photos 360/3D")
        tabTitles.forEachIndexed { idx, label ->
            val btn = SpatialUiStyle.pillButton(ctx, label, accent = idx == activeCinemaTab) {
                selectCinemaTab(idx)
            }
            cinemaTabButtons.add(btn)
            tabBar.addView(btn)
        }
        root.addView(tabBar)

        val scroll = ScrollView(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }
        val container = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(16, 10, 16, 16)
        }

        val playerTab = buildCinemaPlayerTab(ctx)
        val imageSubsTab = buildCinemaImageSubsTab(ctx)
        val audioFxTab = buildCinemaAudioFxTab(ctx)
        val sourcesVaultTab = buildCinemaSourcesVaultTab(ctx, host)
        val photosTab = buildCinemaPhotosTab(ctx)

        listOf(playerTab, imageSubsTab, audioFxTab, sourcesVaultTab, photosTab).forEach { tab ->
            cinemaTabBodies.add(tab)
            container.addView(tab)
        }
        selectCinemaTab(activeCinemaTab)

        scroll.addView(container)
        root.addView(scroll)
        return root
    }

    private fun selectCinemaTab(index: Int) {
        activeCinemaTab = index.coerceIn(0, 4)
        cinemaTabBodies.forEachIndexed { i, v ->
            v.visibility = if (i == activeCinemaTab) View.VISIBLE else View.GONE
        }
        cinemaTabButtons.forEachIndexed { i, b ->
            val bg = GradientDrawable().apply {
                setColor(if (i == activeCinemaTab) Color.rgb(30, 118, 210) else Color.rgb(34, 43, 64))
                cornerRadius = 14f
            }
            b.background = bg
        }
        if (activeCinemaTab == 4) {
            refreshPhotosBrowser()
        }
    }

    private fun buildCinemaPlayerTab(ctx: Context): LinearLayout {
        val body = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }

        // 1. Transport + Seekbar
        val transport = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val pp = SpatialUiStyle.pillButton(ctx, "Play", accent = true) {
            val playing = cinemaManager.togglePlayPause()
            playPauseBtn?.text = if (playing) "Pause" else "Play"
        }
        playPauseBtn = pp
        transport.addView(pp)
        transport.addView(SpatialUiStyle.pillButton(ctx, "-10s") { cinemaManager.seekByMs(-10_000L) })
        transport.addView(SpatialUiStyle.pillButton(ctx, "+10s") { cinemaManager.seekByMs(10_000L) })
        transport.addView(SpatialUiStyle.pillButton(ctx, "+30s") { cinemaManager.seekByMs(30_000L) })
        transport.addView(SpatialUiStyle.pillButton(ctx, "Home") { cinemaManager.stopToHome() })
        lateinit var autoNextBtn: Button
        autoNextBtn = SpatialUiStyle.pillButton(
            ctx,
            "Auto-Next: ${if (renderer.config.autoNextVideo) "ON" else "OFF"}",
            accent = renderer.config.autoNextVideo
        ) {
            val nextVal = !renderer.config.autoNextVideo
            val updated = renderer.config.copy(autoNextVideo = nextVal)
            renderer.updateConfig(updated)
            vrPrefs.save(updated)
            autoNextBtn.text = "Auto-Next: ${if (nextVal) "ON" else "OFF"}"
        }
        transport.addView(autoNextBtn)

        val tLabel = SpatialUiStyle.labelText(ctx, "00:00 / 00:00").apply {
            setPadding(12, 0, 12, 0)
        }
        timeLabel = tLabel
        transport.addView(tLabel)
        body.addView(transport)

        val seek = SeekBar(ctx).apply {
            max = 1000
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    if (fromUser) {
                        val dur = cinemaManager.getDurationMs()
                        if (dur > 0) cinemaManager.seekToMs((dur * p) / 1000L)
                    }
                }
                override fun onStartTrackingTouch(sb: SeekBar?) = Unit
                override fun onStopTrackingTouch(sb: SeekBar?) = Unit
            })
        }
        seekBar = seek
        body.addView(seek)

        // 2. Speed + BT Audio Sync
        val speedRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        speedRow.addView(SpatialUiStyle.labelText(ctx, "Speed: "))
        for (spd in floatArrayOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f)) {
            speedRow.addView(SpatialUiStyle.pillButton(ctx, "${spd}x") {
                cinemaManager.setPlaybackSpeed(spd)
            })
        }
        body.addView(speedRow)

        val btRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 6, 0, 4)
        }
        val btLbl = SpatialUiStyle.labelText(ctx, "BT Audio Sync: ${cinemaManager.btAudioSyncMs} ms").apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        btSyncLabel = btLbl
        btRow.addView(btLbl)
        btRow.addView(SpatialUiStyle.pillButton(ctx, "-25ms") {
            val v = cinemaManager.setBtAudioSyncMs(cinemaManager.btAudioSyncMs - 25)
            btSyncLabel?.text = "BT Audio Sync: $v ms"
        })
        btRow.addView(SpatialUiStyle.pillButton(ctx, "0ms") {
            val v = cinemaManager.setBtAudioSyncMs(0)
            btSyncLabel?.text = "BT Audio Sync: $v ms"
        })
        btRow.addView(SpatialUiStyle.pillButton(ctx, "+25ms") {
            val v = cinemaManager.setBtAudioSyncMs(cinemaManager.btAudioSyncMs + 25)
            btSyncLabel?.text = "BT Audio Sync: $v ms"
        })
        body.addView(btRow)

        // 3. A-B Loop & Sleep Timer
        val abRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 4, 0, 4)
        }
        val abLbl = SpatialUiStyle.labelText(ctx, "A-B Loop: Off").apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        abLoopLabel = abLbl
        abRow.addView(abLbl)
        abRow.addView(SpatialUiStyle.pillButton(ctx, "Set A") {
            cinemaManager.setLoopA()
            refreshAbLoopLabel()
        })
        abRow.addView(SpatialUiStyle.pillButton(ctx, "Set B") {
            cinemaManager.setLoopB()
            refreshAbLoopLabel()
        })
        abRow.addView(SpatialUiStyle.pillButton(ctx, "Clear") {
            cinemaManager.clearABLoop()
            refreshAbLoopLabel()
        })
        body.addView(abRow)

        val sleepLbl = SpatialUiStyle.labelText(ctx, "Sleep Timer: Off")
        sleepTimerLabel = sleepLbl
        body.addView(sleepLbl)
        val sleepRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        for (opt in SleepTimerOption.entries) {
            sleepRow.addView(SpatialUiStyle.pillButton(ctx, opt.label) {
                cinemaManager.setSleepTimer(opt)
                refreshSleepTimerLabel()
                showStatusToast("Sleep Timer: ${opt.label}")
            })
        }
        body.addView(sleepRow)

        // 4. Stereo / VR Projection + Eye-Swap & Force 2D
        val pStatus = SpatialUiStyle.labelText(ctx, "Projection: ${renderer.config.projectionMode.name}")
        projStatusLabel = pStatus
        body.addView(pStatus)
        val projRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        val projModes = listOf(
            "IMAX" to ProjectionMode.CURVED_IMAX,
            "Flat 2D" to ProjectionMode.FLAT_2D,
            "3D SBS" to ProjectionMode.SBS_3D,
            "3D OU" to ProjectionMode.OU_3D,
            "VR180" to ProjectionMode.VR_180,
            "VR360" to ProjectionMode.VR_360
        )
        for ((lbl, mode) in projModes) {
            projRow.addView(SpatialUiStyle.pillButton(ctx, lbl) {
                cinemaManager.setManualProjectionMode(mode)
                projStatusLabel?.text = "Projection: ${mode.name}"
            })
        }
        body.addView(projRow)

        val eyeRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        lateinit var swapBtn: Button
        swapBtn = SpatialUiStyle.pillButton(
            ctx,
            "Eye-Swap: ${if (renderer.config.eyeSwap) "ON" else "OFF"}",
            accent = renderer.config.eyeSwap
        ) {
            val next = !renderer.config.eyeSwap
            val updated = renderer.config.copy(eyeSwap = next)
            renderer.updateConfig(updated)
            vrPrefs.save(updated)
            swapBtn.text = "Eye-Swap: ${if (next) "ON" else "OFF"}"
        }
        lateinit var force2DBtn: Button
        force2DBtn = SpatialUiStyle.pillButton(
            ctx,
            "Force 2D: ${if (renderer.config.force2D) "ON" else "OFF"}",
            accent = renderer.config.force2D
        ) {
            val next = !renderer.config.force2D
            val updated = renderer.config.copy(force2D = next)
            renderer.updateConfig(updated)
            vrPrefs.save(updated)
            force2DBtn.text = "Force 2D: ${if (next) "ON" else "OFF"}"
        }
        eyeRow.addView(swapBtn)
        eyeRow.addView(force2DBtn)
        body.addView(eyeRow)

        // 5. Screen Geometry Sliders
        body.addView(SpatialUiStyle.sectionTitle(ctx, "Screen Geometry & Ambilight"))
        addSlider(ctx, body, "Screen Size", 90, ((renderer.config.screenScale - 0.6f) * 100f).roundToInt()) { p ->
            val next = renderer.config.copy(screenScale = 0.6f + p * 0.01f)
            renderer.updateConfig(next)
            vrPrefs.save(next)
            cinemaManager.syncSubtitlePanelPlacement()
        }
        addSlider(ctx, body, "Screen Distance", 45, ((renderer.config.screenDistanceM - 1.5f) * 10f).roundToInt()) { p ->
            val next = renderer.config.copy(screenDistanceM = 1.5f + p * 0.1f)
            renderer.updateConfig(next)
            vrPrefs.save(next)
            cinemaManager.syncSubtitlePanelPlacement()
        }
        addSlider(ctx, body, "Curve Angle", 90, renderer.primaryCurvatureDeg.roundToInt()) { p ->
            renderer.primaryCurvatureDeg = p.toFloat()
        }
        addSlider(ctx, body, "Screen Tilt", 60, (renderer.primaryTiltDeg + 30f).roundToInt()) { p ->
            renderer.primaryTiltDeg = p - 30f
            cinemaManager.syncSubtitlePanelPlacement()
        }
        addSlider(ctx, body, "Ambilight Intensity", 150, (renderer.ambilightIntensity * 100f).roundToInt()) { p ->
            renderer.ambilightIntensity = p / 100f
        }
        return body
    }

    private fun buildCinemaImageSubsTab(ctx: Context): LinearLayout {
        val body = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }

        // Aspect Ratio / Crop Override
        body.addView(SpatialUiStyle.sectionTitle(ctx, "Aspect Ratio & Crop Override"))
        val arRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        for (ar in AspectRatioMode.entries) {
            arRow.addView(SpatialUiStyle.pillButton(ctx, ar.label, accent = renderer.config.aspectRatioMode == ar) {
                val updated = renderer.config.copy(aspectRatioMode = ar)
                renderer.updateConfig(updated)
                vrPrefs.save(updated)
                showStatusToast("Aspect: ${ar.label}")
            })
        }
        body.addView(arRow)

        // Live Image Controls (Contrast, Saturation, Gamma)
        body.addView(SpatialUiStyle.sectionTitle(ctx, "Live Picture Controls"))
        val contrastLbl = SpatialUiStyle.labelText(ctx, "Contrast: ${"%.2f".format(renderer.config.cinemaContrast)}")
        body.addView(contrastLbl)
        body.addView(SeekBar(ctx).apply {
            max = 100 // 0.50 .. 1.50
            progress = ((renderer.config.cinemaContrast - 0.5f) * 100f).roundToInt().coerceIn(0, 100)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    if (fromUser) {
                        val v = 0.5f + p * 0.01f
                        val next = renderer.config.copy(cinemaContrast = v)
                        renderer.updateConfig(next)
                        vrPrefs.save(next)
                        contrastLbl.text = "Contrast: ${"%.2f".format(v)}"
                    }
                }
                override fun onStartTrackingTouch(sb: SeekBar?) = Unit
                override fun onStopTrackingTouch(sb: SeekBar?) = Unit
            })
        })

        val satLbl = SpatialUiStyle.labelText(ctx, "Saturation: ${"%.2f".format(renderer.config.cinemaSaturation)}")
        body.addView(satLbl)
        body.addView(SeekBar(ctx).apply {
            max = 180 // 0.00 .. 1.80
            progress = (renderer.config.cinemaSaturation * 100f).roundToInt().coerceIn(0, 180)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    if (fromUser) {
                        val v = p * 0.01f
                        val next = renderer.config.copy(cinemaSaturation = v)
                        renderer.updateConfig(next)
                        vrPrefs.save(next)
                        satLbl.text = "Saturation: ${"%.2f".format(v)}"
                    }
                }
                override fun onStartTrackingTouch(sb: SeekBar?) = Unit
                override fun onStopTrackingTouch(sb: SeekBar?) = Unit
            })
        })

        val gammaLbl = SpatialUiStyle.labelText(ctx, "Gamma: ${"%.2f".format(renderer.config.cinemaGamma)}")
        body.addView(gammaLbl)
        body.addView(SeekBar(ctx).apply {
            max = 100 // 0.60 .. 1.60
            progress = ((renderer.config.cinemaGamma - 0.6f) * 100f).roundToInt().coerceIn(0, 100)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    if (fromUser) {
                        val v = 0.6f + p * 0.01f
                        val next = renderer.config.copy(cinemaGamma = v)
                        renderer.updateConfig(next)
                        vrPrefs.save(next)
                        gammaLbl.text = "Gamma: ${"%.2f".format(v)}"
                    }
                }
                override fun onStartTrackingTouch(sb: SeekBar?) = Unit
                override fun onStopTrackingTouch(sb: SeekBar?) = Unit
            })
        })

        body.addView(SpatialUiStyle.pillButton(ctx, "Reset Picture") {
            val next = renderer.config.copy(cinemaContrast = 1f, cinemaSaturation = 1f, cinemaGamma = 1f)
            renderer.updateConfig(next)
            vrPrefs.save(next)
            contrastLbl.text = "Contrast: 1.00"
            satLbl.text = "Saturation: 1.00"
            gammaLbl.text = "Gamma: 1.00"
        })

        // Audio & Subtitle Tracks
        body.addView(SpatialUiStyle.sectionTitle(ctx, "Audio & Subtitle Tracks"))
        val trackActions = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        trackActions.addView(SpatialUiStyle.pillButton(ctx, "Load .SRT / .VTT", accent = true) {
            onPickSafSubtitle()
        })
        trackActions.addView(SpatialUiStyle.pillButton(ctx, "Disable Subs") {
            cinemaManager.disableSubtitles()
        })
        trackActions.addView(SpatialUiStyle.pillButton(ctx, "Refresh Tracks") {
            refreshTracksUi()
        })
        body.addView(trackActions)

        val tracksBox = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        tracksContainer = tracksBox
        body.addView(tracksBox)

        // Pro Subtitle Controls
        body.addView(SpatialUiStyle.sectionTitle(ctx, "Pro Subtitle Controls"))
        val subFontLbl = SpatialUiStyle.labelText(ctx, "Font Size: ${renderer.config.subtitleFontSizeSp.roundToInt()} sp")
        body.addView(subFontLbl)
        body.addView(SeekBar(ctx).apply {
            max = 28 // 14..42sp
            progress = (renderer.config.subtitleFontSizeSp - 14f).roundToInt().coerceIn(0, 28)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    if (fromUser) {
                        val sp = 14f + p
                        val next = renderer.config.copy(subtitleFontSizeSp = sp)
                        renderer.updateConfig(next)
                        vrPrefs.save(next)
                        cinemaManager.refreshSubtitleStyle()
                        subFontLbl.text = "Font Size: ${sp.roundToInt()} sp"
                    }
                }
                override fun onStartTrackingTouch(sb: SeekBar?) = Unit
                override fun onStopTrackingTouch(sb: SeekBar?) = Unit
            })
        })

        val subOffsetLbl = SpatialUiStyle.labelText(ctx, "Vertical Offset: ${"%.1f".format(renderer.config.subtitleOffsetPitchDeg)}°")
        body.addView(subOffsetLbl)
        body.addView(SeekBar(ctx).apply {
            max = 24 // -12..+12 deg
            progress = (renderer.config.subtitleOffsetPitchDeg + 12f).roundToInt().coerceIn(0, 24)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    if (fromUser) {
                        val deg = p - 12f
                        val next = renderer.config.copy(subtitleOffsetPitchDeg = deg)
                        renderer.updateConfig(next)
                        vrPrefs.save(next)
                        cinemaManager.refreshSubtitleStyle()
                        subOffsetLbl.text = "Vertical Offset: ${"%.1f".format(deg)}°"
                    }
                }
                override fun onStartTrackingTouch(sb: SeekBar?) = Unit
                override fun onStopTrackingTouch(sb: SeekBar?) = Unit
            })
        })

        val subBoxLbl = SpatialUiStyle.labelText(ctx, "Box Opacity: ${(renderer.config.subtitleBoxOpacity * 100f).roundToInt()}%")
        body.addView(subBoxLbl)
        body.addView(SeekBar(ctx).apply {
            max = 85 // 0%..85%
            progress = (renderer.config.subtitleBoxOpacity * 100f).roundToInt().coerceIn(0, 85)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    if (fromUser) {
                        val op = p / 100f
                        val next = renderer.config.copy(subtitleBoxOpacity = op)
                        renderer.updateConfig(next)
                        vrPrefs.save(next)
                        cinemaManager.refreshSubtitleStyle()
                        subBoxLbl.text = "Box Opacity: $p%"
                    }
                }
                override fun onStartTrackingTouch(sb: SeekBar?) = Unit
                override fun onStopTrackingTouch(sb: SeekBar?) = Unit
            })
        })

        val syncRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 6, 0, 4)
        }
        val syncLbl = SpatialUiStyle.labelText(ctx, "Sub Sync: ${"%.2f".format(renderer.config.subtitleSyncSec)}s").apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        subSyncLabel = syncLbl
        syncRow.addView(syncLbl)
        for ((lbl, delta) in listOf("-1s" to -1.0f, "-0.25s" to -0.25f, "0s" to 0f, "+0.25s" to 0.25f, "+1s" to 1.0f)) {
            syncRow.addView(SpatialUiStyle.pillButton(ctx, lbl) {
                val target = if (delta == 0f) 0f else renderer.config.subtitleSyncSec + delta
                val applied = cinemaManager.setSubtitleSyncSec(target)
                subSyncLabel?.text = "Sub Sync: ${"%.2f".format(applied)}s"
            })
        }
        body.addView(syncRow)

        return body
    }

    private fun buildCinemaAudioFxTab(ctx: Context): LinearLayout {
        val body = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val fx = cinemaManager.audioEnhancer

        body.addView(SpatialUiStyle.sectionTitle(ctx, "5-Band Equalizer Presets"))
        val bandSliders = ArrayList<SeekBar>()
        val bandLabels = ArrayList<TextView>()

        val presetRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        for (preset in AudioEnhancerController.EqPreset.entries) {
            presetRow.addView(SpatialUiStyle.pillButton(ctx, preset.label, accent = fx.currentPreset == preset) {
                fx.applyPreset(preset)
                for (b in 0 until bandSliders.size) {
                    val db = fx.getBandGainDb(b)
                    bandSliders[b].progress = ((db + 12f) * 10f).roundToInt().coerceIn(0, 240)
                    bandLabels[b].text = "${fx.getBandLabel(b)}: ${"%.1f".format(db)} dB"
                }
                showStatusToast("EQ Preset: ${preset.label}")
            })
        }
        body.addView(presetRow)

        for (b in 0 until fx.getActiveBandCount()) {
            val lbl = SpatialUiStyle.labelText(ctx, "${fx.getBandLabel(b)}: ${"%.1f".format(fx.getBandGainDb(b))} dB")
            bandLabels.add(lbl)
            body.addView(lbl)
            val sb = SeekBar(ctx).apply {
                max = 240 // -12.0 .. +12.0 dB
                progress = ((fx.getBandGainDb(b) + 12f) * 10f).roundToInt().coerceIn(0, 240)
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(seekBar: SeekBar?, p: Int, fromUser: Boolean) {
                        if (fromUser) {
                            val db = (p - 120) / 10f
                            fx.setBandGainDb(b, db)
                            lbl.text = "${fx.getBandLabel(b)}: ${"%.1f".format(db)} dB"
                        }
                    }
                    override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
                    override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
                })
            }
            bandSliders.add(sb)
            body.addView(sb)
        }

        body.addView(SpatialUiStyle.sectionTitle(ctx, "Bass Boost & Quiet-MKV Loudness"))
        val bassLbl = SpatialUiStyle.labelText(ctx, "Bass Boost: ${fx.bassBoostPercent}%")
        body.addView(bassLbl)
        body.addView(SeekBar(ctx).apply {
            max = 100
            progress = fx.bassBoostPercent
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    if (fromUser) {
                        fx.setBassBoostPercent(p)
                        bassLbl.text = "Bass Boost: $p%"
                    }
                }
                override fun onStartTrackingTouch(sb: SeekBar?) = Unit
                override fun onStopTrackingTouch(sb: SeekBar?) = Unit
            })
        })

        val loudLbl = SpatialUiStyle.labelText(ctx, "Loudness Enhancer: +${fx.loudnessBoostPercent}%")
        body.addView(loudLbl)
        body.addView(SeekBar(ctx).apply {
            max = 200
            progress = fx.loudnessBoostPercent
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    if (fromUser) {
                        fx.setLoudnessPercent(p)
                        loudLbl.text = "Loudness Enhancer: +$p%"
                    }
                }
                override fun onStartTrackingTouch(sb: SeekBar?) = Unit
                override fun onStopTrackingTouch(sb: SeekBar?) = Unit
            })
        })

        return body
    }

    private fun buildCinemaSourcesVaultTab(ctx: Context, host: VirtualPanelHost): LinearLayout {
        val body = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }

        // 1. Direct Stream URL / LAN HTTP / Jellyfin / Plex
        body.addView(SpatialUiStyle.sectionTitle(ctx, "Direct Stream URL (M3U8 / LAN / Jellyfin / Plex)"))
        val urlRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        val streamInput = EditText(ctx).apply {
            hint = "http://192.168.1.10:8096/... or .m3u8"
            setTextColor(Color.WHITE)
            setHintTextColor(Color.GRAY)
            textSize = 12f
            setBackgroundColor(Color.rgb(32, 40, 60))
            setPadding(12, 8, 12, 8)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener {
                host.showSoftKeyboard(this) { url ->
                    onVideoSourceStarted?.invoke(url)
                    cinemaManager.playUrl(url)
                    refreshRecentStreams()
                }
            }
        }
        urlRow.addView(streamInput)
        urlRow.addView(SpatialUiStyle.pillButton(ctx, "Keys") {
            host.showSoftKeyboard(streamInput) { url ->
                onVideoSourceStarted?.invoke(url)
                cinemaManager.playUrl(url)
                refreshRecentStreams()
            }
        })
        urlRow.addView(SpatialUiStyle.pillButton(ctx, "Play URL", accent = true) {
            val u = streamInput.text.toString()
            onVideoSourceStarted?.invoke(u)
            cinemaManager.playUrl(u)
            refreshRecentStreams()
        })
        body.addView(urlRow)

        val recentBox = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        recentStreamsContainer = recentBox
        body.addView(recentBox)

        // 2. Wi-Fi Air-Stream Server
        body.addView(SpatialUiStyle.sectionTitle(ctx, "Wi-Fi Air-Stream Server (PC/Phone Upload & Push)"))
        val airRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val airLbl = SpatialUiStyle.labelText(ctx, "Server OFF").apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        airStreamStatusLabel = airLbl
        lateinit var airToggle: Button
        airToggle = SpatialUiStyle.pillButton(ctx, if (wifiMediaServer.isRunning) "Stop Server" else "Start Air-Stream", accent = true) {
            if (wifiMediaServer.isRunning) {
                wifiMediaServer.stop()
                airToggle.text = "Start Air-Stream"
                airStreamStatusLabel?.text = "Server OFF"
            } else {
                val ok = wifiMediaServer.start()
                if (ok) {
                    val url = wifiMediaServer.getServerUrl()
                    airToggle.text = "Stop Server"
                    airStreamStatusLabel?.text = url?.let { "Open on PC/Phone: $it" } ?: "Running on :8765 (connect Wi-Fi)"
                    showStatusToast(url ?: "Air-Stream active on port 8765")
                } else {
                    airStreamStatusLabel?.text = "Failed to bind port 8765"
                }
            }
        }
        airStreamToggleBtn = airToggle
        airRow.addView(airLbl)
        airRow.addView(airToggle)
        body.addView(airRow)

        val airBox = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        airStreamFilesContainer = airBox
        body.addView(airBox)

        // 3. Local Storage & USB OTG (SAF)
        body.addView(SpatialUiStyle.sectionTitle(ctx, "Local Storage & USB OTG Flash Drive"))
        val localActions = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        localActions.addView(SpatialUiStyle.pillButton(ctx, "Scan Storage", accent = true) {
            refreshLocalVideos()
        })
        localActions.addView(SpatialUiStyle.pillButton(ctx, "SAF File Picker") {
            onPickSafVideo()
        })
        localActions.addView(SpatialUiStyle.pillButton(ctx, "USB OTG Folder (SAF)") {
            onPickSafOtgFolder()
        })
        body.addView(localActions)

        val otgBox = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        otgFilesContainer = otgBox
        body.addView(otgBox)

        val videosBox = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        videoListContainer = videosBox
        body.addView(videosBox)

        // 4. PIN-Protected Private Vault
        body.addView(SpatialUiStyle.sectionTitle(ctx, "Private Vault (PIN-Protected Hidden Storage)"))
        val vBox = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        vaultContainer = vBox
        body.addView(vBox)

        return body
    }

    private fun buildCinemaPhotosTab(ctx: Context): LinearLayout {
        val body = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }

        val status = SpatialUiStyle.labelText(ctx, "No photo active. Select a photo below to view in VR.")
        photoStatusLabel = status
        body.addView(status)

        val navRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        navRow.addView(SpatialUiStyle.pillButton(ctx, "Prev") { photoViewer.prevPhoto() })
        navRow.addView(SpatialUiStyle.pillButton(ctx, "Next", accent = true) { photoViewer.nextPhoto() })
        navRow.addView(SpatialUiStyle.pillButton(ctx, "Zoom -") { photoViewer.adjustZoom(0.8f) })
        navRow.addView(SpatialUiStyle.pillButton(ctx, "1x") { photoViewer.resetZoomAndPan() })
        navRow.addView(SpatialUiStyle.pillButton(ctx, "Zoom +") { photoViewer.adjustZoom(1.25f) })
        navRow.addView(SpatialUiStyle.pillButton(ctx, "Close Photo") { photoViewer.closePhotoMode() })
        body.addView(navRow)

        val modeRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        for (mode in SpatialPhotoViewer.PhotoViewMode.entries) {
            modeRow.addView(SpatialUiStyle.pillButton(ctx, mode.label) {
                photoViewer.setViewMode(mode)
            })
        }
        body.addView(modeRow)

        val slideRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        slideRow.addView(SpatialUiStyle.labelText(ctx, "Slideshow: "))
        for ((lbl, sec) in listOf("Off" to 0, "3s" to 3, "5s" to 5, "10s" to 10)) {
            slideRow.addView(SpatialUiStyle.pillButton(ctx, lbl) {
                photoViewer.setSlideshowInterval(sec)
            })
        }
        slideRow.addView(SpatialUiStyle.pillButton(ctx, "Refresh Photos", accent = true) {
            refreshPhotosBrowser()
        })
        body.addView(slideRow)

        body.addView(SpatialUiStyle.sectionTitle(ctx, "Photo Folders"))
        val fBox = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        photoFoldersContainer = fBox
        body.addView(fBox)

        val pBox = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        photoListContainer = pBox
        body.addView(pBox)

        return body
    }

    private fun refreshAbLoopLabel() {
        val a = cinemaManager.loopAMs
        val b = cinemaManager.loopBMs
        abLoopLabel?.text = when {
            a >= 0L && b > a -> "A-B Loop: ${formatMs(a)} -> ${formatMs(b)}"
            a >= 0L -> "A-B Loop: A=${formatMs(a)} (Set B)"
            else -> "A-B Loop: Off"
        }
    }

    private fun refreshSleepTimerLabel() {
        val opt = cinemaManager.sleepTimerOption
        sleepTimerLabel?.text = when {
            opt == SleepTimerOption.OFF -> "Sleep Timer: Off"
            opt == SleepTimerOption.END_OF_VIDEO -> "Sleep Timer: End of Video"
            else -> {
                val rem = cinemaManager.getSleepRemainingSec()
                "Sleep Timer: ${opt.label} (${rem / 60}m ${rem % 60}s left)"
            }
        }
    }

    private fun refreshAirStreamFiles() {
        val box = airStreamFilesContainer ?: return
        val ctx = box.context
        box.removeAllViews()
        val files = wifiMediaServer.listAirStreamFiles()
        if (files.isEmpty()) return
        for (item in files.take(20)) {
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val mb = item.sizeBytes / (1024f * 1024f)
            row.addView(SpatialUiStyle.pillButton(ctx, "Air: ${item.name} (${"%.1f".format(mb)} MB)", accent = true) {
                onVideoSourceStarted?.invoke(item.uri.toString())
                cinemaManager.playUri(item.uri, explicitTitle = item.name)
            })
            row.addView(SpatialUiStyle.pillButton(ctx, "Del") {
                wifiMediaServer.deleteAirStreamFile(item.name)
                refreshAirStreamFiles()
            })
            box.addView(row)
        }
    }

    private fun refreshOtgVideos() {
        val box = otgFilesContainer ?: return
        val ctx = box.context
        box.removeAllViews()
        val tree = otgTreeUri ?: return
        val items = cinemaManager.querySafTreeVideos(tree)
        if (items.isEmpty()) {
            box.addView(SpatialUiStyle.labelText(ctx, "USB OTG folder selected, no video files found."))
            return
        }
        box.addView(SpatialUiStyle.labelText(ctx, "USB OTG / SAF Videos (${items.size}):"))
        for (item in items.take(30)) {
            box.addView(SpatialUiStyle.pillButton(ctx, "OTG: ${item.title}") {
                onVideoSourceStarted?.invoke(item.uri.toString())
                cinemaManager.playUri(item.uri, explicitTitle = item.title)
            })
        }
    }

    private fun rebuildVaultSection() {
        val box = vaultContainer ?: return
        val ctx = box.context
        box.removeAllViews()

        if (!privateVaultManager.isUnlocked) {
            val hasPin = privateVaultManager.hasPin()
            val promptText = if (hasPin) "Enter 4-Digit PIN to Unlock Vault" else "Create 4-Digit Vault PIN"
            box.addView(SpatialUiStyle.labelText(ctx, promptText))
            val pinTv = SpatialUiStyle.labelText(ctx, formatPinDots(vaultPinBuffer), sizeSp = 18f).apply {
                setPadding(4, 6, 4, 6)
            }
            vaultPinDisplay = pinTv
            box.addView(pinTv)

            val pad1 = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
            val pad2 = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
            for (d in 0..9) {
                val targetRow = if (d < 5) pad1 else pad2
                targetRow.addView(SpatialUiStyle.pillButton(ctx, d.toString()) {
                    if (vaultPinBuffer.length < 4) {
                        vaultPinBuffer += d.toString()
                        vaultPinDisplay?.text = formatPinDots(vaultPinBuffer)
                    }
                })
            }
            box.addView(pad1)
            box.addView(pad2)

            val actions = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
            actions.addView(SpatialUiStyle.pillButton(ctx, "Backspace") {
                if (vaultPinBuffer.isNotEmpty()) {
                    vaultPinBuffer = vaultPinBuffer.dropLast(1)
                    vaultPinDisplay?.text = formatPinDots(vaultPinBuffer)
                }
            })
            actions.addView(SpatialUiStyle.pillButton(ctx, if (hasPin) "Unlock" else "Set PIN", accent = true) {
                if (vaultPinBuffer.length != 4) {
                    showStatusToast("Enter 4 digits")
                    return@pillButton
                }
                val ok = if (hasPin) privateVaultManager.verifyPin(vaultPinBuffer) else privateVaultManager.setPin(vaultPinBuffer)
                vaultPinBuffer = ""
                if (ok) {
                    showStatusToast("Private Vault Unlocked")
                    rebuildVaultSection()
                } else {
                    vaultPinDisplay?.text = "Wrong PIN"
                }
            })
            box.addView(actions)
            return
        }

        val topRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        topRow.addView(SpatialUiStyle.pillButton(ctx, "Import to Vault (SAF)", accent = true) {
            onPickSafVaultVideo()
        })
        topRow.addView(SpatialUiStyle.pillButton(ctx, "Lock Vault") {
            privateVaultManager.lock()
            rebuildVaultSection()
        })
        box.addView(topRow)

        val vaultVideos = privateVaultManager.listVaultVideos()
        if (vaultVideos.isEmpty()) {
            box.addView(SpatialUiStyle.labelText(ctx, "Vault is empty. Import a video or tap 'To Vault' on a local video."))
            return
        }
        for (item in vaultVideos) {
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val mb = item.sizeBytes / (1024f * 1024f)
            row.addView(SpatialUiStyle.pillButton(ctx, "Play: ${item.title} (${"%.1f".format(mb)} MB)", accent = true) {
                onVideoSourceStarted?.invoke(item.uri.toString())
                cinemaManager.playUri(item.uri, explicitTitle = item.title)
            })
            row.addView(SpatialUiStyle.pillButton(ctx, "Move Out") {
                if (privateVaultManager.exportVideoOut(item)) {
                    showStatusToast("Moved out to Movies")
                    rebuildVaultSection()
                    refreshLocalVideos()
                }
            })
            row.addView(SpatialUiStyle.pillButton(ctx, "Delete") {
                privateVaultManager.deleteVaultVideo(item)
                rebuildVaultSection()
            })
            box.addView(row)
        }
    }

    private fun formatPinDots(buf: String): String =
        (0 until 4).joinToString(" ") { idx -> if (idx < buf.length) "●" else "○" }

    private fun refreshPhotoStatusUi() {
        val title = photoViewer.currentPhotoTitle()
        photoStatusLabel?.text = if (photoViewer.isPhotoActive && title != null) {
            "$title • ${photoViewer.viewMode.label} • ${"%.1f".format(photoViewer.zoom)}x" +
                if (photoViewer.slideshowSec > 0) " • Slide ${photoViewer.slideshowSec}s" else ""
        } else {
            "No photo active. Select a photo below to view in VR."
        }
    }

    private fun refreshPhotosBrowser() {
        val fBox = photoFoldersContainer ?: return
        val pBox = photoListContainer ?: return
        val ctx = pBox.context
        val grouped = photoViewer.queryPhotosGroupedByFolder()

        fBox.removeAllViews()
        pBox.removeAllViews()
        if (grouped.isEmpty()) {
            pBox.addView(SpatialUiStyle.labelText(ctx, "No photos found or permission pending."))
            return
        }

        val folderNames = grouped.keys.toList()
        if (selectedPhotoFolder == null || !grouped.containsKey(selectedPhotoFolder)) {
            selectedPhotoFolder = folderNames.first()
        }
        for (folder in folderNames.take(8)) {
            fBox.addView(SpatialUiStyle.pillButton(ctx, "$folder (${grouped[folder]?.size ?: 0})", accent = folder == selectedPhotoFolder) {
                selectedPhotoFolder = folder
                refreshPhotosBrowser()
            })
        }

        val photos = grouped[selectedPhotoFolder].orEmpty()
        photos.take(30).forEachIndexed { idx, photo ->
            val res = if (photo.width > 0) "${photo.width}x${photo.height}" else "Image"
            pBox.addView(SpatialUiStyle.pillButton(ctx, "${photo.title} [$res]") {
                photoViewer.openPhotoList(photos, idx)
                refreshPhotoStatusUi()
            })
        }
    }

    private fun refreshLocalVideos() {
        val box = videoListContainer ?: return
        val ctx = box.context
        box.removeAllViews()
        val items = cinemaManager.queryLocalVideos()
        if (items.isEmpty()) {
            box.addView(SpatialUiStyle.labelText(ctx, "No videos found or permission pending. Use SAF File Picker."))
            return
        }
        for (item in items.take(40)) {
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val dur = formatMs(item.durationMs)
            val res = if (item.width > 0) "${item.width}x${item.height}" else ""
            val label = "${item.title} [${item.folder} • $res • $dur]"
            row.addView(SpatialUiStyle.pillButton(ctx, label) {
                onVideoSourceStarted?.invoke(item.uri.toString())
                cinemaManager.playUri(item.uri, explicitTitle = item.title)
            })
            if (privateVaultManager.isUnlocked) {
                row.addView(SpatialUiStyle.pillButton(ctx, "To Vault") {
                    if (privateVaultManager.importVideoFromUri(item.uri, explicitName = item.title) != null) {
                        showStatusToast("Copied to Vault: ${item.title}")
                        rebuildVaultSection()
                    }
                })
            }
            box.addView(row)
        }
    }

    private fun refreshRecentStreams() {
        val box = recentStreamsContainer ?: return
        val ctx = box.context
        box.removeAllViews()
        for (url in cinemaManager.getRecentStreams()) {
            box.addView(SpatialUiStyle.pillButton(ctx, "Recent: $url") {
                onVideoSourceStarted?.invoke(url)
                cinemaManager.playUrl(url)
            })
        }
    }

    private fun refreshTracksUi() {
        val box = tracksContainer ?: return
        val ctx = box.context
        box.removeAllViews()

        val audioTracks = cinemaManager.getAudioTracks()
        if (audioTracks.isNotEmpty()) {
            val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
            row.addView(SpatialUiStyle.labelText(ctx, "Audio: "))
            for (t in audioTracks) {
                row.addView(SpatialUiStyle.pillButton(ctx, t.label, accent = t.selected) {
                    cinemaManager.selectTrack(t.groupIndex, C.TRACK_TYPE_AUDIO)
                })
            }
            box.addView(row)
        }

        val subTracks = cinemaManager.getSubtitleTracks()
        if (subTracks.isNotEmpty()) {
            val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
            row.addView(SpatialUiStyle.labelText(ctx, "Subs: "))
            for (t in subTracks) {
                row.addView(SpatialUiStyle.pillButton(ctx, t.label, accent = t.selected) {
                    cinemaManager.selectTrack(t.groupIndex, C.TRACK_TYPE_TEXT)
                })
            }
            box.addView(row)
        }
    }

    private fun updatePlaybackProgressUi() {
        if (!cinemaControlsPanel.visible) return
        val dur = cinemaManager.getDurationMs()
        val pos = cinemaManager.getCurrentPositionMs()
        timeLabel?.text = "${formatMs(pos)} / ${formatMs(dur)}"
        if (dur > 0) {
            seekBar?.progress = ((pos * 1000L) / dur).toInt().coerceIn(0, 1000)
        }
        refreshSleepTimerLabel()
        refreshAbLoopLabel()
    }

    private fun addSlider(
        ctx: Context,
        parent: LinearLayout,
        label: String,
        max: Int,
        initial: Int,
        onChanged: (Int) -> Unit
    ) {
        parent.addView(SpatialUiStyle.labelText(ctx, label))
        parent.addView(SeekBar(ctx).apply {
            this.max = max
            progress = initial.coerceIn(0, max)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    if (fromUser) onChanged(p)
                }
                override fun onStartTrackingTouch(sb: SeekBar?) = Unit
                override fun onStopTrackingTouch(sb: SeekBar?) = Unit
            })
        })
    }

    private fun formatMs(ms: Long): String {
        val totalSec = (ms / 1000L).coerceAtLeast(0L)
        val h = totalSec / 3600L
        val m = (totalSec % 3600L) / 60L
        val s = totalSec % 60L
        return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%02d:%02d".format(m, s)
    }

    private fun shortEnv(mode: EnvironmentMode): String = when (mode) {
        EnvironmentMode.AMOLED_VOID -> "Void"
        EnvironmentMode.CINEMA_HALL -> "Cinema"
        EnvironmentMode.SPACE_NEBULA -> "Nebula"
        EnvironmentMode.MOON_SURFACE -> "Moon"
        EnvironmentMode.STARRY_OCEAN -> "Ocean"
        EnvironmentMode.COZY_RAINY_NIGHT -> "Rain"
        EnvironmentMode.PASSTHROUGH -> "Pass"
    }

    companion object {
        const val DOCK_PANEL_ID = "spatial_dock"
        const val CINEMA_CONTROLS_PANEL_ID = "cinema_controls"
        const val CALIBRATION_PANEL_ID = "lens_calibration"
        const val APPS_DRAWER_PANEL_ID = "android_apps_drawer"
    }
}
