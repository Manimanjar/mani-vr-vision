package com.manivr.vision.ui

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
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
import com.manivr.vision.cinema.CinemaPlayerManager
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
    private val browserPanel: SpatialBrowserPanel,
    private val shizukuAppRunner: ShizukuAppRunner,
    private val onPickSafVideo: () -> Unit,
    private val onPickSafSubtitle: () -> Unit,
    private val onVoiceMicClick: () -> Unit,
    private val onToggleHands: () -> Boolean,
    private val onSyncPrimaryInteractive: (Boolean) -> Unit,
    private val onQuickPeek: () -> Unit,
    private val onSnapshot: () -> Unit,
    private val onToggleClock: () -> Unit,
    private val onToggleWeather: () -> Unit,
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
    private var videoListContainer: LinearLayout? = null
    private var homeVideosContainer: LinearLayout? = null
    private var recentStreamsContainer: LinearLayout? = null
    private var tracksContainer: LinearLayout? = null
    private var dockWorldsBtn: Button? = null
    private var dockSbsBtn: Button? = null
    private var dockHandsBtn: Button? = null
    private var dockStatusLabel: TextView? = null
    private var settingsHubView: SettingsHubPanel? = null
    private var appLibraryView: AppLibraryPanel? = null
    private var autoHideDuringMovie: Boolean = false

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
        cinemaManager.onError = { err ->
            showStatusToast(err)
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
        if (!cinemaManager.isVideoActive && primary.surface != null) {
            cinemaHomeHost?.attach()
            onSyncPrimaryInteractive(true)
            refreshHomeVideos()
        }
    }

    fun refreshHomeIfIdle() {
        if (!cinemaManager.isVideoActive) {
            refreshHomeVideos()
        }
    }

    fun refreshDockStates(handsActive: Boolean) {
        uiHandler.post {
            dockSbsBtn?.text = if (renderer.config.sbsEnabled) "VR: SBS" else "VR: Mono"
            dockWorldsBtn?.text = "Worlds: ${shortEnv(renderer.config.environmentMode)}"
            dockHandsBtn?.text = if (handsActive) "Hands: ON" else "Hands: OFF"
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

    fun showCinemaControls() {
        appsDrawerPanel.visible = false
        cinemaControlsPanel.visible = true
        renderer.getPrimaryPanel()?.let {
            SpatialSnapper.snapSecondaryPanel(it, cinemaControlsPanel, SpatialSnapper.SnapSide.LEFT, gapDeg = 4f)
        }
        if (cinemaControlsPanel.surface != null) cinemaControlsHost.attach()
        refreshLocalVideos()
        refreshRecentStreams()
        refreshTracksUi()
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
                title = "IMAX Cinema & Media3 Player",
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

        val scroll = ScrollView(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }
        val body = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(16, 10, 16, 16)
        }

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

        // 3. Projection Mode + Screen Geometry Sliders
        body.addView(SpatialUiStyle.sectionTitle(ctx, "Projection & Theater Screen"))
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
                val next = renderer.config.copy(projectionMode = mode)
                renderer.updateConfig(next)
                vrPrefs.save(next)
                cinemaManager.syncSubtitlePanelPlacement()
            })
        }
        body.addView(projRow)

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

        // 4. Audio & Subtitle Tracks + External Subtitle Picker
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

        // 5. Direct Stream URL / LAN HTTP / Jellyfin / Plex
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

        // 6. Local Storage Video Browser + SAF Picker
        body.addView(SpatialUiStyle.sectionTitle(ctx, "Local Storage Videos"))
        val localActions = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        localActions.addView(SpatialUiStyle.pillButton(ctx, "Scan Storage", accent = true) {
            refreshLocalVideos()
        })
        localActions.addView(SpatialUiStyle.pillButton(ctx, "SAF File Picker") {
            onPickSafVideo()
        })
        body.addView(localActions)

        val videosBox = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        videoListContainer = videosBox
        body.addView(videosBox)

        scroll.addView(body)
        root.addView(scroll)
        return root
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
            val dur = formatMs(item.durationMs)
            val res = if (item.width > 0) "${item.width}x${item.height}" else ""
            val label = "${item.title}  [${item.folder} • $res • $dur]"
            box.addView(SpatialUiStyle.pillButton(ctx, label) {
                onVideoSourceStarted?.invoke(item.uri.toString())
                cinemaManager.playUri(item.uri)
            })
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
        EnvironmentMode.PASSTHROUGH -> "Pass"
    }

    companion object {
        const val DOCK_PANEL_ID = "spatial_dock"
        const val CINEMA_CONTROLS_PANEL_ID = "cinema_controls"
        const val CALIBRATION_PANEL_ID = "lens_calibration"
        const val APPS_DRAWER_PANEL_ID = "android_apps_drawer"
    }
}
