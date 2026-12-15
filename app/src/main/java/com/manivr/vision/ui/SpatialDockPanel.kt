package com.manivr.vision.ui

import android.content.Context
import android.graphics.Color
import android.os.Handler
import android.os.Looper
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
import com.manivr.vision.engine.InputMode
import com.manivr.vision.engine.ProjectionMode
import com.manivr.vision.engine.SpatialPanel
import com.manivr.vision.engine.SpatialRenderer
import com.manivr.vision.engine.SpatialSnapper
import com.manivr.vision.engine.VrPrefs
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
    private val onToggleHands: () -> Unit
) {
    private val uiHandler = Handler(Looper.getMainLooper())

    val dockPanel = SpatialPanel(
        id = DOCK_PANEL_ID,
        yawDeg = 0f,
        pitchDeg = -22f,
        distanceM = 2.1f,
        widthM = 1.72f,
        heightM = 0.36f,
        curvatureDeg = 28f,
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
        distanceM = 2.35f,
        widthM = 1.75f,
        heightM = 1.10f,
        curvatureDeg = 18f,
        visible = false
    )

    val appsDrawerPanel = SpatialPanel(
        id = APPS_DRAWER_PANEL_ID,
        yawDeg = -36f,
        pitchDeg = 0f,
        distanceM = 2.45f,
        widthM = 1.95f,
        heightM = 1.25f,
        curvatureDeg = 20f,
        visible = false
    )

    val dockHost: VirtualPanelHost
    val cinemaControlsHost: VirtualPanelHost
    val calibrationHost: VirtualPanelHost
    val appsDrawerHost: VirtualPanelHost

    private val allHosts: List<VirtualPanelHost>

    private var playPauseBtn: Button? = null
    private var timeLabel: TextView? = null
    private var seekBar: SeekBar? = null
    private var btSyncLabel: TextView? = null
    private var videoListContainer: LinearLayout? = null
    private var recentStreamsContainer: LinearLayout? = null
    private var tracksContainer: LinearLayout? = null
    private var dockEnvBtn: Button? = null
    private var dockInputBtn: Button? = null
    private var dockStatusLabel: TextView? = null
    private var shizukuStatusLabel: TextView? = null
    private var shizukuAppsList: LinearLayout? = null
    private var autoHideDuringMovie: Boolean = false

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
            virtualWidth = 1440,
            virtualHeight = 320,
            densityDpi = 220,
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
            virtualWidth = 1120,
            virtualHeight = 720,
            densityDpi = 220,
            transparentBackground = false
        ) { ctx, _ ->
            CalibrationDialogView(ctx, calibrationPanel, renderer, vrPrefs) {
                calibrationPanel.visible = false
            }
        }

        appsDrawerHost = VirtualPanelHost(
            appContext = context,
            panel = appsDrawerPanel,
            virtualWidth = 1200,
            virtualHeight = 780,
            densityDpi = 220,
            transparentBackground = false
        ) { ctx, _ -> buildAppsDrawerView(ctx) }

        allHosts = listOf(dockHost, cinemaControlsHost, calibrationHost, appsDrawerHost, browserPanel.host)

        cinemaManager.onPlaybackStateChanged = {
            uiHandler.post {
                playPauseBtn?.text = if (cinemaManager.isPlaying()) "Pause" else "Play"
                if (autoHideDuringMovie && cinemaManager.isPlaying()) {
                    dockPanel.visible = false
                }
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
        if (dockPanel.surface != null) dockHost.attach()
        if (cinemaControlsPanel.surface != null) cinemaControlsHost.attach()
        if (calibrationPanel.surface != null) calibrationHost.attach()
        if (appsDrawerPanel.surface != null) appsDrawerHost.attach()
        browserPanel.attachIfReady()
        shizukuAppRunner.attachVirtualDisplayIfReady()
        cinemaManager.attachVideoSurface()
        uiHandler.removeCallbacks(progressTicker)
        uiHandler.post(progressTicker)
    }

    fun showStatusToast(message: String) {
        uiHandler.post {
            dockStatusLabel?.text = message
        }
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
        dockHost.release()
        cinemaControlsHost.release()
        calibrationHost.release()
        appsDrawerHost.release()
    }

    private fun buildDockView(ctx: Context): View {
        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            background = SpatialUiStyle.glassPanelDrawable(
                fillColor = Color.argb(215, 14, 19, 32),
                strokeColor = Color.argb(135, 90, 185, 255),
                radiusPx = 28f
            )
            setPadding(16, 12, 16, 12)
        }

        val tilesRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        tilesRow.addView(SpatialUiStyle.pillButton(ctx, "Cinema / Files", accent = true) {
            if (cinemaControlsPanel.visible) {
                cinemaControlsPanel.visible = false
            } else {
                showCinemaControls()
            }
        })

        tilesRow.addView(SpatialUiStyle.pillButton(ctx, "Browser") {
            browserPanel.toggleVisibility()
        })

        tilesRow.addView(SpatialUiStyle.pillButton(ctx, "Android Apps") {
            if (appsDrawerPanel.visible) {
                appsDrawerPanel.visible = false
            } else {
                showAppsDrawer()
            }
        })

        val envBtn = SpatialUiStyle.pillButton(ctx, "Env: ${renderer.config.environmentMode.name}") {
            val next = renderer.cycleEnvironment()
            vrPrefs.save(renderer.config)
            dockEnvBtn?.text = "Env: ${shortEnv(next)}"
        }
        envBtn.text = "Env: ${shortEnv(renderer.config.environmentMode)}"
        dockEnvBtn = envBtn
        tilesRow.addView(envBtn)

        tilesRow.addView(SpatialUiStyle.pillButton(ctx, "Recenter") {
            renderer.recenterYaw()
        })

        tilesRow.addView(SpatialUiStyle.pillButton(ctx, "Lying Down") {
            renderer.recenterLyingDown()
        })

        tilesRow.addView(SpatialUiStyle.pillButton(ctx, "Lens Calib") {
            calibrationPanel.visible = !calibrationPanel.visible
            if (calibrationPanel.visible && calibrationPanel.surface != null) {
                calibrationHost.attach()
            }
        })

        val inBtn = SpatialUiStyle.pillButton(ctx, "Input: ${shortInput(renderer.config.inputMode)}") {
            val modes = InputMode.entries
            val next = modes[(renderer.config.inputMode.ordinal + 1) % modes.size]
            val cfg = renderer.config.copy(inputMode = next)
            renderer.updateConfig(cfg)
            vrPrefs.save(cfg)
            dockInputBtn?.text = "Input: ${shortInput(next)}"
        }
        dockInputBtn = inBtn
        tilesRow.addView(inBtn)

        lateinit var autoHideBtn: Button
        autoHideBtn = SpatialUiStyle.pillButton(ctx, "AutoHide: OFF") {
            autoHideDuringMovie = !autoHideDuringMovie
            autoHideBtn.text = if (autoHideDuringMovie) "AutoHide: ON" else "AutoHide: OFF"
        }
        tilesRow.addView(autoHideBtn)

        root.addView(tilesRow)

        // Passthrough + Dimmer Slider row
        val dimmerRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(12, 8, 12, 2)
        }
        dimmerRow.addView(SpatialUiStyle.pillButton(ctx, "Passthrough") {
            val next = if (renderer.config.environmentMode == EnvironmentMode.PASSTHROUGH) {
                EnvironmentMode.AMOLED_VOID
            } else {
                EnvironmentMode.PASSTHROUGH
            }
            renderer.setEnvironment(next)
            vrPrefs.save(renderer.config)
            dockEnvBtn?.text = "Env: ${shortEnv(next)}"
        })

        val dimLabel = SpatialUiStyle.labelText(
            ctx,
            "Dimmer: ${(renderer.config.passthroughDimmer * 100).roundToInt()}%"
        ).apply { setPadding(10, 0, 10, 0) }
        dimmerRow.addView(dimLabel)

        val dimSeek = SeekBar(ctx).apply {
            max = 100
            progress = (renderer.config.passthroughDimmer * 100).roundToInt()
            layoutParams = LinearLayout.LayoutParams(420, LinearLayout.LayoutParams.WRAP_CONTENT)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    if (fromUser) {
                        val alpha = p / 100f
                        renderer.setPassthroughDimmer(alpha)
                        vrPrefs.save(renderer.config)
                        dimLabel.text = "Dimmer: $p%"
                    }
                }
                override fun onStartTrackingTouch(sb: SeekBar?) = Unit
                override fun onStopTrackingTouch(sb: SeekBar?) = Unit
            })
        }
        dimmerRow.addView(dimSeek)
        dimmerRow.addView(SpatialUiStyle.pillButton(ctx, "Voice Mic", accent = true) {
            onVoiceMicClick()
        })
        dimmerRow.addView(SpatialUiStyle.pillButton(ctx, "Hands") {
            onToggleHands()
        })
        val statusTv = SpatialUiStyle.labelText(ctx, "Ready", sizeSp = 11f).apply {
            setTextColor(Color.rgb(120, 204, 255))
            setPadding(12, 0, 8, 0)
        }
        dockStatusLabel = statusTv
        dimmerRow.addView(statusTv)
        root.addView(dimmerRow)

        return root
    }

    private fun buildAppsDrawerView(ctx: Context): View {
        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = SpatialUiStyle.glassPanelDrawable()
        }

        root.addView(
            SpatialUiStyle.buildWindowManipulationBar(
                ctx = ctx,
                title = "Android Apps (Shizuku Floating Display)",
                panel = appsDrawerPanel,
                renderer = renderer,
                onClose = { appsDrawerPanel.visible = false }
            )
        )

        val statusBar = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.rgb(20, 26, 40))
            setPadding(14, 8, 14, 8)
        }
        val stTv = SpatialUiStyle.labelText(ctx, "Shizuku: ${shizukuAppRunner.getStatusText()}").apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        shizukuStatusLabel = stTv
        statusBar.addView(stTv)

        statusBar.addView(SpatialUiStyle.pillButton(ctx, "Connect / Guide", accent = true) {
            shizukuAppRunner.checkAndBind()
            stTv.text = "Shizuku: ${shizukuAppRunner.getStatusText()} — Enable Wireless Debugging -> Start in Shizuku app"
        })
        statusBar.addView(SpatialUiStyle.pillButton(ctx, "App Back") {
            shizukuAppRunner.sendBackKey()
        })
        statusBar.addView(SpatialUiStyle.pillButton(ctx, "Refresh") {
            refreshAppsDrawerUi()
        })
        root.addView(statusBar)

        val scroll = ScrollView(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }
        val list = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(14, 10, 14, 14)
        }
        shizukuAppsList = list
        scroll.addView(list)
        root.addView(scroll)
        return root
    }

    fun refreshAppsDrawerUi() {
        val list = shizukuAppsList ?: return
        val ctx = list.context
        uiHandler.post {
            shizukuStatusLabel?.text = "Shizuku: ${shizukuAppRunner.getStatusText()}"
            list.removeAllViews()
            val apps = shizukuAppRunner.queryLaunchableApps()
            for (app in apps) {
                val row = LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(8, 6, 8, 6)
                }
                val iconView = ImageView(ctx).apply {
                    setImageDrawable(app.icon)
                    layoutParams = LinearLayout.LayoutParams(44, 44).apply { setMargins(0, 0, 14, 0) }
                }
                row.addView(iconView)
                row.addView(
                    SpatialUiStyle.pillButton(ctx, "${app.label} (${app.packageName})") {
                        shizukuAppRunner.launchApp(app, sideBySide = true)
                    }
                )
                list.addView(row)
            }
        }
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
                onClose = { cinemaControlsPanel.visible = false }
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
        val btLbl = SpatialUiStyle.labelText(ctx, "BT Audio Sync: 0 ms").apply {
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
                    cinemaManager.playUrl(url)
                    refreshRecentStreams()
                }
            }
        }
        urlRow.addView(streamInput)
        urlRow.addView(SpatialUiStyle.pillButton(ctx, "Keys") {
            host.showSoftKeyboard(streamInput) { url ->
                cinemaManager.playUrl(url)
                refreshRecentStreams()
            }
        })
        urlRow.addView(SpatialUiStyle.pillButton(ctx, "Play URL", accent = true) {
            cinemaManager.playUrl(streamInput.text.toString())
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

    private fun shortInput(mode: InputMode): String = when (mode) {
        InputMode.HYBRID_AUTO -> "Hybrid"
        InputMode.HAND_TRACKING -> "Hands"
        InputMode.GAZE_VOLUME -> "Gaze"
        InputMode.BLUETOOTH_HID -> "BT HID"
    }

    companion object {
        const val DOCK_PANEL_ID = "spatial_dock"
        const val CINEMA_CONTROLS_PANEL_ID = "cinema_controls"
        const val CALIBRATION_PANEL_ID = "lens_calibration"
        const val APPS_DRAWER_PANEL_ID = "android_apps_drawer"
    }
}
