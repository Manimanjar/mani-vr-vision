package com.manivr.vision.ui

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.graphics.Typeface
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Build
import android.view.Gravity
import android.view.View
import android.webkit.WebStorage
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import com.manivr.vision.apps.ShizukuAppRunner
import com.manivr.vision.cinema.CinemaPlayerManager
import com.manivr.vision.engine.EnvironmentMode
import com.manivr.vision.engine.LensPreset
import com.manivr.vision.engine.SpatialPanel
import com.manivr.vision.engine.SpatialRenderer
import com.manivr.vision.engine.VrConfig
import com.manivr.vision.engine.VrPrefs
import com.manivr.vision.engine.WorkspaceLayoutMode
import java.io.File
import java.util.Locale
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

class SettingsHubPanel(
    private val appContext: Context,
    private val uiContext: Context,
    private val panel: SpatialPanel,
    private val renderer: SpatialRenderer,
    private val vrPrefs: VrPrefs,
    private val cinemaManager: CinemaPlayerManager,
    private val shizukuAppRunner: ShizukuAppRunner,
    private val onApplyRefreshRate: (Int) -> Unit,
    private val onSetHandTrackingEnabled: (Boolean) -> Unit,
    private val onEnvironmentChanged: (EnvironmentMode) -> Unit,
    private val onWorkspaceLayoutModeChanged: (WorkspaceLayoutMode) -> Unit,
    private val onClearDrawings: () -> Unit,
    private val onResetAppOrder: () -> Unit,
    private val onResetLayout: () -> Unit,
    private val onBringAllHere: () -> Unit,
    private val onLaunchTutorial: () -> Unit,
    private val onHudPreferenceChanged: () -> Unit,
    private val onLayoutChanged: () -> Unit,
    private val onStatusToast: (String) -> Unit,
    private val onClose: () -> Unit
) : LinearLayout(uiContext) {

    enum class Tab(val label: String) {
        DISPLAY_OPTICS("1. Display & Optics"),
        HANDS_INPUT("2. Hands & Input"),
        WORKSPACE_WORLDS("3. Workspace & Worlds"),
        AUDIO_SYSTEM("4. Audio & System")
    }

    private var currentTab: Tab = Tab.DISPLAY_OPTICS
    private var config: VrConfig = renderer.config

    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    // Quick Controls Header refs
    private var qcWifiBatteryTv: TextView? = null
    private var qcVolumeSeek: SeekBar? = null
    private var qcVolumeVal: TextView? = null
    private var qcBrightSeek: SeekBar? = null
    private var qcBrightVal: TextView? = null
    private var qcDimSeek: SeekBar? = null
    private var qcDimVal: TextView? = null
    private var qcSbsBtn: Button? = null
    private var qcDndBtn: Button? = null

    private var tabButtons = LinkedHashMap<Tab, Button>()
    private lateinit var tabContentContainer: LinearLayout
    private var shizukuGuideExpanded: Boolean = false
    private var cacheStatusNote: String = ""

    init {
        orientation = VERTICAL
        background = SpatialUiStyle.glassPanelDrawable()

        addView(
            SpatialUiStyle.buildWindowManipulationBar(
                ctx = uiContext,
                title = "Quest Quick Controls & Settings Hub",
                panel = panel,
                renderer = renderer,
                onLayoutChanged = onLayoutChanged,
                onClose = onClose
            )
        )

        addView(buildQuickControlsHeader())
        addView(buildTabBar())

        val scroll = ScrollView(uiContext).apply {
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f)
        }
        tabContentContainer = LinearLayout(uiContext).apply {
            orientation = VERTICAL
            setPadding(18, 10, 18, 18)
        }
        scroll.addView(tabContentContainer)
        addView(scroll)

        renderTab()
        refreshQuickControls()
    }

    fun refreshLiveStates() {
        config = renderer.config
        post {
            refreshQuickControls()
            renderTab()
        }
    }

    private fun buildQuickControlsHeader(): LinearLayout {
        val header = LinearLayout(uiContext).apply {
            orientation = VERTICAL
            background = SpatialUiStyle.glassPanelDrawable(
                fillColor = Color.rgb(17, 24, 39),
                strokeColor = Color.argb(100, 90, 200, 255),
                radiusPx = 14f
            )
            setPadding(14, 10, 14, 10)
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                setMargins(12, 8, 12, 4)
            }
        }

        // Top info + quick action buttons
        val topRow = LinearLayout(uiContext).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        qcWifiBatteryTv = SpatialUiStyle.labelText(uiContext, "", 12f).apply {
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.rgb(130, 224, 255))
            layoutParams = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
        }
        topRow.addView(qcWifiBatteryTv)

        qcSbsBtn = SpatialUiStyle.pillButton(uiContext, "", accent = true) {
            val sbs = renderer.toggleSbsMode()
            config = renderer.config
            vrPrefs.save(config)
            qcSbsBtn?.text = if (sbs) "SBS Stereo" else "Mono"
            onHudPreferenceChanged()
        }
        topRow.addView(qcSbsBtn)

        topRow.addView(SpatialUiStyle.pillButton(uiContext, "Recenter") {
            renderer.recenterYaw()
            onStatusToast("View recentered")
        })
        topRow.addView(SpatialUiStyle.pillButton(uiContext, "Lying-Down") {
            renderer.recenterLyingDown()
            onStatusToast("Lying-down mode enabled")
        })
        qcDndBtn = SpatialUiStyle.pillButton(uiContext, "") {
            val next = !renderer.config.dndHideNotifications
            updateConfigLive(renderer.config.copy(dndHideNotifications = next))
            qcDndBtn?.text = if (next) "DND: ON" else "DND: OFF"
            onHudPreferenceChanged()
        }
        topRow.addView(qcDndBtn)

        topRow.addView(SpatialUiStyle.pillButton(uiContext, "Quick Peek") {
            renderer.triggerQuickPeek()
            onStatusToast("Quick Peek: 5s Passthrough")
        })
        header.addView(topRow)

        // Compact 3-column sliders for Volume, Brightness, Passthrough Dimmer
        val slidersRow = LinearLayout(uiContext).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 6, 0, 0)
        }

        // Volume
        val maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val curVol = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC).coerceIn(0, maxVol)
        val volCol = buildCompactSlider("Vol", maxVol, curVol) { p ->
            audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, p, 0)
            val pct = (p * 100f / maxVol).roundToInt()
            qcVolumeVal?.text = "$pct%"
        }
        qcVolumeVal = volCol.second
        qcVolumeSeek = volCol.third
        qcVolumeVal?.text = "${(curVol * 100f / maxVol).roundToInt()}%"
        slidersRow.addView(volCol.first)

        // Brightness
        val brightCol = buildCompactSlider(
            "Bright",
            90,
            ((config.screenBrightness - 0.3f) * 100f).roundToInt()
        ) { p ->
            val v = (0.3f + p * 0.01f).coerceIn(0.3f, 1.2f)
            updateConfigLive(renderer.config.copy(screenBrightness = v))
            qcBrightVal?.text = "${(v * 100f).roundToInt()}%"
        }
        qcBrightVal = brightCol.second
        qcBrightSeek = brightCol.third
        qcBrightVal?.text = "${(config.screenBrightness * 100f).roundToInt()}%"
        slidersRow.addView(brightCol.first)

        // Passthrough Dimmer
        val dimCol = buildCompactSlider(
            "Dimmer",
            100,
            (config.passthroughDimmer * 100f).roundToInt()
        ) { p ->
            val alpha = p / 100f
            renderer.setPassthroughDimmer(alpha)
            config = renderer.config
            vrPrefs.save(config)
            qcDimVal?.text = "$p%"
            onHudPreferenceChanged()
        }
        qcDimVal = dimCol.second
        qcDimSeek = dimCol.third
        qcDimVal?.text = "${(config.passthroughDimmer * 100f).roundToInt()}%"
        slidersRow.addView(dimCol.first)

        header.addView(slidersRow)
        return header
    }

    private fun buildCompactSlider(
        title: String,
        max: Int,
        initial: Int,
        onChange: (Int) -> Unit
    ): Triple<LinearLayout, TextView, SeekBar> {
        val col = LinearLayout(uiContext).apply {
            orientation = VERTICAL
            layoutParams = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
                setMargins(6, 0, 6, 0)
            }
        }
        val row = LinearLayout(uiContext).apply { orientation = HORIZONTAL }
        val lbl = SpatialUiStyle.labelText(uiContext, title, 11f).apply {
            layoutParams = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
        }
        val valTv = SpatialUiStyle.labelText(uiContext, "", 11f).apply {
            setTextColor(Color.rgb(120, 204, 255))
        }
        row.addView(lbl)
        row.addView(valTv)
        col.addView(row)

        val seek = SeekBar(uiContext).apply {
            this.max = max
            progress = initial.coerceIn(0, max)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    if (fromUser) onChange(p)
                }
                override fun onStartTrackingTouch(sb: SeekBar?) = Unit
                override fun onStopTrackingTouch(sb: SeekBar?) = Unit
            })
        }
        col.addView(seek)
        return Triple(col, valTv, seek)
    }

    private fun refreshQuickControls() {
        val wifiConnected = isWifiConnected()
        val batPct = readBatteryPct()
        qcWifiBatteryTv?.text = "${if (wifiConnected) "📶 Wi-Fi Connected" else "⊘ Wi-Fi Off"}   •   🔋 $batPct%"
        qcSbsBtn?.text = if (renderer.config.sbsEnabled) "SBS Stereo" else "Mono"
        qcDndBtn?.text = if (renderer.config.dndHideNotifications) "DND: ON" else "DND: OFF"

        val maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val curVol = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC).coerceIn(0, maxVol)
        qcVolumeSeek?.progress = curVol
        qcVolumeVal?.text = "${(curVol * 100f / maxVol).roundToInt()}%"

        qcBrightSeek?.progress = ((renderer.config.screenBrightness - 0.3f) * 100f).roundToInt().coerceIn(0, 90)
        qcBrightVal?.text = "${(renderer.config.screenBrightness * 100f).roundToInt()}%"

        val dimPct = (renderer.config.passthroughDimmer * 100f).roundToInt().coerceIn(0, 100)
        qcDimSeek?.progress = dimPct
        qcDimVal?.text = "$dimPct%"
    }

    private fun buildTabBar(): LinearLayout {
        val bar = LinearLayout(uiContext).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(12, 4, 12, 4)
        }
        tabButtons.clear()
        for (tab in Tab.values()) {
            val btn = SpatialUiStyle.pillButton(uiContext, tab.label, accent = tab == currentTab) {
                currentTab = tab
                refreshQuickControls()
                renderTab()
            }
            tabButtons[tab] = btn
            bar.addView(btn)
        }
        return bar
    }

    private fun updateTabButtonHighlights() {
        for ((tab, btn) in tabButtons) {
            val active = tab == currentTab
            btn.background = SpatialUiStyle.glassPanelDrawable(
                fillColor = if (active) Color.rgb(30, 118, 210) else Color.rgb(34, 43, 64),
                strokeColor = if (active) Color.rgb(120, 214, 255) else Color.argb(60, 90, 160, 220),
                radiusPx = 14f
            )
        }
    }

    private fun renderTab() {
        updateTabButtonHighlights()
        config = renderer.config
        tabContentContainer.removeAllViews()
        when (currentTab) {
            Tab.DISPLAY_OPTICS -> renderDisplayOpticsTab()
            Tab.HANDS_INPUT -> renderHandsInputTab()
            Tab.WORKSPACE_WORLDS -> renderWorkspaceWorldsTab()
            Tab.AUDIO_SYSTEM -> renderAudioSystemTab()
        }
    }

    private fun renderDisplayOpticsTab() {
        val body = tabContentContainer

        body.addView(SpatialUiStyle.sectionTitle(uiContext, "Headset Lens Presets"))
        val presetRow = LinearLayout(uiContext).apply { orientation = HORIZONTAL }
        val presets = listOf(
            "VR Box 2.0" to LensPreset.VR_BOX_2,
            "Irusu" to LensPreset.IRUSU,
            "JioDive" to LensPreset.JIODIVE,
            "Procus" to LensPreset.PROCUS,
            "Custom" to LensPreset.CUSTOM
        )
        for ((label, preset) in presets) {
            presetRow.addView(
                SpatialUiStyle.pillButton(uiContext, label, accent = config.lensPreset == preset) {
                    when (preset) {
                        LensPreset.VR_BOX_2 -> applyPreset(preset, 63f, 0.22f, 0.06f, 96f)
                        LensPreset.IRUSU -> applyPreset(preset, 64f, 0.26f, 0.08f, 100f)
                        LensPreset.JIODIVE -> applyPreset(preset, 63f, 0.18f, 0.04f, 92f)
                        LensPreset.PROCUS -> applyPreset(preset, 64.5f, 0.24f, 0.07f, 98f)
                        LensPreset.CUSTOM -> {
                            updateConfigLive(renderer.config.copy(lensPreset = LensPreset.CUSTOM))
                            renderTab()
                        }
                    }
                }
            )
        }
        body.addView(presetRow)

        body.addView(SpatialUiStyle.sectionTitle(uiContext, "Optics & Geometry (Live)"))

        addSliderRow(
            "IPD (Interpupillary Distance, 50–76 mm)",
            260,
            ((config.ipdMm - 50f) * 10f).roundToInt(),
            "${"%.1f".format(Locale.US, config.ipdMm)} mm"
        ) { p, valTv ->
            val v = 50f + p * 0.1f
            valTv.text = "${"%.1f".format(Locale.US, v)} mm"
            updateConfigLive(renderer.config.copy(lensPreset = LensPreset.CUSTOM, ipdMm = v))
        }

        addSliderRow(
            "Barrel Distortion k1 (-0.20..0.60)",
            80,
            ((config.barrelK1 + 0.20f) * 100f).roundToInt(),
            "%.2f".format(Locale.US, config.barrelK1)
        ) { p, valTv ->
            val v = -0.20f + p * 0.01f
            valTv.text = "%.2f".format(Locale.US, v)
            updateConfigLive(renderer.config.copy(lensPreset = LensPreset.CUSTOM, barrelK1 = v))
        }

        addSliderRow(
            "Barrel Distortion k2 (-0.10..0.30)",
            40,
            ((config.barrelK2 + 0.10f) * 100f).roundToInt(),
            "%.2f".format(Locale.US, config.barrelK2)
        ) { p, valTv ->
            val v = -0.10f + p * 0.01f
            valTv.text = "%.2f".format(Locale.US, v)
            updateConfigLive(renderer.config.copy(lensPreset = LensPreset.CUSTOM, barrelK2 = v))
        }

        addSliderRow(
            "Screen Scale / Zoom (0.60x..1.50x)",
            90,
            ((config.screenScale - 0.60f) * 100f).roundToInt(),
            "${"%.2f".format(Locale.US, config.screenScale)}x"
        ) { p, valTv ->
            val v = 0.60f + p * 0.01f
            valTv.text = "${"%.2f".format(Locale.US, v)}x"
            updateConfigLive(renderer.config.copy(screenScale = v))
            cinemaManager.syncSubtitlePanelPlacement()
        }

        addSliderRow(
            "Render Resolution Scale (0.75x–1.00x SD695 Perf vs Sharpness)",
            25,
            ((config.renderScale - 0.75f) * 100f).roundToInt(),
            "${"%.2f".format(Locale.US, config.renderScale)}x"
        ) { p, valTv ->
            val v = (0.75f + p * 0.01f).coerceIn(0.75f, 1.0f)
            valTv.text = "${"%.2f".format(Locale.US, v)}x"
            updateConfigLive(renderer.config.copy(renderScale = v))
        }

        addSliderRow(
            "Warm Night Filter (Blue-Light Comfort)",
            100,
            (config.screenWarmth * 100f).roundToInt(),
            "${(config.screenWarmth * 100f).roundToInt()}%"
        ) { p, valTv ->
            valTv.text = "$p%"
            updateConfigLive(renderer.config.copy(screenWarmth = p / 100f))
        }

        body.addView(SpatialUiStyle.sectionTitle(uiContext, "Display Refresh Rate & Telemetry"))
        val hzRow = LinearLayout(uiContext).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        hzRow.addView(SpatialUiStyle.labelText(uiContext, "Refresh Rate: "))
        for (hz in intArrayOf(60, 90, 120)) {
            hzRow.addView(
                SpatialUiStyle.pillButton(uiContext, "${hz}Hz", accent = config.refreshRateHz == hz) {
                    updateConfigLive(renderer.config.copy(refreshRateHz = hz, lock120Hz = hz == 120))
                    onApplyRefreshRate(hz)
                    onStatusToast("Display target: ${hz}Hz")
                    renderTab()
                }
            )
        }
        hzRow.addView(
            SpatialUiStyle.pillButton(
                uiContext,
                "FPS & Thermal HUD: ${if (config.showFpsThermalHud) "ON" else "OFF"}",
                accent = config.showFpsThermalHud
            ) {
                val next = !renderer.config.showFpsThermalHud
                updateConfigLive(renderer.config.copy(showFpsThermalHud = next))
                onHudPreferenceChanged()
                renderTab()
            }
        )
        body.addView(hzRow)
    }

    private fun renderHandsInputTab() {
        val body = tabContentContainer

        body.addView(SpatialUiStyle.sectionTitle(uiContext, "Hand Tracking & Gestures"))
        val handToggles = LinearLayout(uiContext).apply { orientation = HORIZONTAL }
        handToggles.addView(
            SpatialUiStyle.pillButton(
                uiContext,
                "Hand Tracking: ${if (config.handTrackingEnabled) "ON" else "OFF"}",
                accent = config.handTrackingEnabled
            ) {
                val next = !renderer.config.handTrackingEnabled
                updateConfigLive(renderer.config.copy(handTrackingEnabled = next))
                onSetHandTrackingEnabled(next)
                renderTab()
            }
        )
        handToggles.addView(
            SpatialUiStyle.pillButton(
                uiContext,
                "Show Hand Skeleton: ${if (config.showHandSkeleton) "ON" else "OFF"}",
                accent = config.showHandSkeleton
            ) {
                updateConfigLive(renderer.config.copy(showHandSkeleton = !renderer.config.showHandSkeleton))
                renderTab()
            }
        )
        handToggles.addView(
            SpatialUiStyle.pillButton(
                uiContext,
                "Swap L/R Hand: ${if (config.swapHands) "ON" else "OFF"}",
                accent = config.swapHands
            ) {
                updateConfigLive(renderer.config.copy(swapHands = !renderer.config.swapHands))
                renderTab()
            }
        )
        body.addView(handToggles)

        val handToggles2 = LinearLayout(uiContext).apply { orientation = HORIZONTAL }
        handToggles2.addView(
            SpatialUiStyle.pillButton(
                uiContext,
                "One-Hand Microgestures: ${if (config.microgesturesEnabled) "ON" else "OFF"}",
                accent = config.microgesturesEnabled
            ) {
                updateConfigLive(renderer.config.copy(microgesturesEnabled = !renderer.config.microgesturesEnabled))
                renderTab()
            }
        )
        handToggles2.addView(
            SpatialUiStyle.pillButton(
                uiContext,
                "Auto-Hide Hands in Video: ${if (config.autoHideHandsInVideo) "ON" else "OFF"}",
                accent = config.autoHideHandsInVideo
            ) {
                updateConfigLive(renderer.config.copy(autoHideHandsInVideo = !renderer.config.autoHideHandsInVideo))
                renderTab()
            }
        )
        body.addView(handToggles2)

        addSliderRow(
            "Pinch Sensitivity (10%–100%)",
            90,
            ((config.pinchSensitivity - 0.10f) * 100f).roundToInt(),
            "${(config.pinchSensitivity * 100f).roundToInt()}%"
        ) { p, valTv ->
            val v = (0.10f + p * 0.01f).coerceIn(0.10f, 1.0f)
            valTv.text = "${(v * 100f).roundToInt()}%"
            updateConfigLive(renderer.config.copy(pinchSensitivity = v))
        }

        body.addView(SpatialUiStyle.sectionTitle(uiContext, "Gaze Dwell-Click"))
        val dwellRow = LinearLayout(uiContext).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        dwellRow.addView(
            SpatialUiStyle.pillButton(
                uiContext,
                "Gaze Dwell-Click: ${if (config.gazeDwellClickEnabled) "ON" else "OFF"}",
                accent = config.gazeDwellClickEnabled
            ) {
                updateConfigLive(renderer.config.copy(gazeDwellClickEnabled = !renderer.config.gazeDwellClickEnabled))
                renderTab()
            }
        )
        body.addView(dwellRow)

        addSliderRow(
            "Gaze Dwell Duration (0.4s–1.5s)",
            11,
            ((config.gazeDwellDurationSec - 0.4f) * 10f).roundToInt(),
            "${"%.1f".format(Locale.US, config.gazeDwellDurationSec)}s"
        ) { p, valTv ->
            val v = (0.4f + p * 0.1f).coerceIn(0.4f, 1.5f)
            valTv.text = "${"%.1f".format(Locale.US, v)}s"
            updateConfigLive(renderer.config.copy(gazeDwellDurationSec = v))
        }

        body.addView(SpatialUiStyle.sectionTitle(uiContext, "Bluetooth Remote / Gamepad Keymap Preview"))
        val keymapBox = LinearLayout(uiContext).apply {
            orientation = VERTICAL
            background = SpatialUiStyle.glassPanelDrawable(
                fillColor = Color.rgb(20, 27, 43),
                strokeColor = Color.argb(90, 94, 210, 255),
                radiusPx = 12f
            )
            setPadding(14, 10, 14, 10)
        }
        val mappings = listOf(
            "• A / Enter / D-Pad Center  →  Click / Tap focused VR panel or button",
            "• B / Back / Escape  →  WebView Back / Android App Back / Close ring",
            "• D-Pad Up / Down / Left / Right  →  Scroll active panel & scrub seekbar",
            "• Volume Down (Short) / Volume Up  →  Gaze Click / Toggle Dock",
            "• Media Play / Pause / Next / Prev  →  IMAX Cinema playback transport",
            "• Analog Stick / Mouse  →  Smooth spatial pointer & inertial scroll"
        )
        for (line in mappings) {
            keymapBox.addView(SpatialUiStyle.labelText(uiContext, line, 12f).apply {
                setPadding(0, 2, 0, 2)
            })
        }
        body.addView(keymapBox)
    }

    private fun renderWorkspaceWorldsTab() {
        val body = tabContentContainer

        body.addView(SpatialUiStyle.sectionTitle(uiContext, "Spatial Environment (Worlds)"))
        val envRow1 = LinearLayout(uiContext).apply { orientation = HORIZONTAL }
        val envRow2 = LinearLayout(uiContext).apply { orientation = HORIZONTAL }
        val worlds = listOf(
            "AMOLED Void" to EnvironmentMode.AMOLED_VOID,
            "Cinema Hall" to EnvironmentMode.CINEMA_HALL,
            "Space Nebula" to EnvironmentMode.SPACE_NEBULA,
            "Moon Surface" to EnvironmentMode.MOON_SURFACE,
            "Starry Ocean" to EnvironmentMode.STARRY_OCEAN,
            "Rainy Night" to EnvironmentMode.COZY_RAINY_NIGHT,
            "Passthrough" to EnvironmentMode.PASSTHROUGH
        )
        worlds.forEachIndexed { idx, (label, mode) ->
            val targetRow = if (idx < 4) envRow1 else envRow2
            targetRow.addView(
                SpatialUiStyle.pillButton(uiContext, label, accent = config.environmentMode == mode) {
                    updateConfigLive(renderer.config.copy(environmentMode = mode))
                    renderer.syncPassthroughPowerState()
                    onEnvironmentChanged(mode)
                    renderTab()
                }
            )
        }
        body.addView(envRow1)
        body.addView(envRow2)

        body.addView(SpatialUiStyle.sectionTitle(uiContext, "Workspace Layout & Session"))
        val layoutRow = LinearLayout(uiContext).apply { orientation = HORIZONTAL }
        layoutRow.addView(
            SpatialUiStyle.pillButton(
                uiContext,
                "Free-Float Mode",
                accent = config.workspaceLayoutMode == WorkspaceLayoutMode.FREE_FLOAT
            ) {
                updateConfigLive(renderer.config.copy(workspaceLayoutMode = WorkspaceLayoutMode.FREE_FLOAT))
                onWorkspaceLayoutModeChanged(WorkspaceLayoutMode.FREE_FLOAT)
                renderTab()
            }
        )
        layoutRow.addView(
            SpatialUiStyle.pillButton(
                uiContext,
                "Curved Carousel Mode",
                accent = config.workspaceLayoutMode == WorkspaceLayoutMode.CURVED_CAROUSEL
            ) {
                updateConfigLive(renderer.config.copy(workspaceLayoutMode = WorkspaceLayoutMode.CURVED_CAROUSEL))
                onWorkspaceLayoutModeChanged(WorkspaceLayoutMode.CURVED_CAROUSEL)
                renderTab()
            }
        )
        layoutRow.addView(SpatialUiStyle.pillButton(uiContext, "Bring All Here") {
            onBringAllHere()
            onStatusToast("Brought panels & objects in front")
        })
        layoutRow.addView(SpatialUiStyle.pillButton(uiContext, "Reset Layout") {
            onResetLayout()
            onStatusToast("Workspace layout reset")
            refreshLiveStates()
        })
        body.addView(layoutRow)

        body.addView(SpatialUiStyle.sectionTitle(uiContext, "3D Sandbox, Air Drawings & Recovery"))
        val toolsRow = LinearLayout(uiContext).apply { orientation = HORIZONTAL }
        toolsRow.addView(SpatialUiStyle.pillButton(uiContext, "Clear 3D Objects") {
            renderer.interactive3DObjects.clearAll()
            vrPrefs.clear3DObjectsJson()
            onStatusToast("Cleared all 3D Objects")
        })
        toolsRow.addView(SpatialUiStyle.pillButton(uiContext, "Clear Drawings") {
            vrPrefs.clearAirDrawingsJson()
            onClearDrawings()
            onStatusToast("Cleared saved air drawings")
        })
        val keepDraw = vrPrefs.isKeepDrawingsEnabled()
        toolsRow.addView(
            SpatialUiStyle.pillButton(
                uiContext,
                "Keep Drawings: ${if (keepDraw) "ON" else "OFF"}",
                accent = keepDraw
            ) {
                vrPrefs.setKeepDrawingsEnabled(!keepDraw)
                renderTab()
            }
        )
        body.addView(toolsRow)

        val sessionRow = LinearLayout(uiContext).apply {
            orientation = HORIZONTAL
            setPadding(0, 6, 0, 0)
        }
        sessionRow.addView(
            SpatialUiStyle.pillButton(
                uiContext,
                "Restore Previous Session on Launch: ${if (config.restoreSessionOnLaunch) "ON" else "OFF"}",
                accent = config.restoreSessionOnLaunch
            ) {
                val next = !renderer.config.restoreSessionOnLaunch
                updateConfigLive(renderer.config.copy(restoreSessionOnLaunch = next))
                if (!next) vrPrefs.clearSessionRecoveryJson()
                renderTab()
            }
        )
        sessionRow.addView(SpatialUiStyle.pillButton(uiContext, "Reset App Order") {
            onResetAppOrder()
            onStatusToast("App Library order reset to A-Z")
        })
        body.addView(sessionRow)
    }

    private fun renderAudioSystemTab() {
        val body = tabContentContainer

        body.addView(SpatialUiStyle.sectionTitle(uiContext, "Audio & Bluetooth A/V Sync"))
        val audioRow = LinearLayout(uiContext).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        audioRow.addView(SpatialUiStyle.pillButton(uiContext, "Sound Test (660Hz)", accent = true) {
            playSoundTest660Hz()
            onStatusToast("Playing 660Hz spatial audio test...")
        })
        audioRow.addView(
            SpatialUiStyle.labelText(
                uiContext,
                "  Default BT A/V Sync: ${config.defaultBtAvSyncMs} ms  ",
                12f
            )
        )
        audioRow.addView(SpatialUiStyle.pillButton(uiContext, "-25ms") {
            val next = (renderer.config.defaultBtAvSyncMs - 25).coerceIn(-300, 300)
            updateConfigLive(renderer.config.copy(defaultBtAvSyncMs = next))
            cinemaManager.setBtAudioSyncMs(next)
            renderTab()
        })
        audioRow.addView(SpatialUiStyle.pillButton(uiContext, "0ms") {
            updateConfigLive(renderer.config.copy(defaultBtAvSyncMs = 0))
            cinemaManager.setBtAudioSyncMs(0)
            renderTab()
        })
        audioRow.addView(SpatialUiStyle.pillButton(uiContext, "+25ms") {
            val next = (renderer.config.defaultBtAvSyncMs + 25).coerceIn(-300, 300)
            updateConfigLive(renderer.config.copy(defaultBtAvSyncMs = next))
            cinemaManager.setBtAudioSyncMs(next)
            renderTab()
        })
        body.addView(audioRow)

        body.addView(SpatialUiStyle.sectionTitle(uiContext, "Storage, Shizuku & Tutorial"))
        val sysRow = LinearLayout(uiContext).apply { orientation = HORIZONTAL }
        sysRow.addView(SpatialUiStyle.pillButton(uiContext, "Clean WebView & App Cache") {
            val freed = clearAppAndWebCache()
            cacheStatusNote = "Freed $freed"
            onStatusToast("Cache cleaned ($freed)")
            renderTab()
        })
        sysRow.addView(SpatialUiStyle.pillButton(uiContext, "Launch 30s Calibration Tutorial", accent = true) {
            onLaunchTutorial()
        })
        sysRow.addView(SpatialUiStyle.pillButton(uiContext, "Reset App Order") {
            onResetAppOrder()
            onStatusToast("App Library order reset")
        })
        body.addView(sysRow)
        if (cacheStatusNote.isNotEmpty()) {
            body.addView(SpatialUiStyle.labelText(uiContext, "Cache cleaner: $cacheStatusNote", 11f))
        }

        // Shizuku status + 1-tap setup guide
        val shizukuCard = LinearLayout(uiContext).apply {
            orientation = VERTICAL
            background = SpatialUiStyle.glassPanelDrawable(
                fillColor = Color.rgb(19, 26, 42),
                strokeColor = Color.argb(95, 92, 200, 255),
                radiusPx = 12f
            )
            setPadding(12, 10, 12, 10)
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                setMargins(0, 8, 0, 8)
            }
        }
        val shizRow = LinearLayout(uiContext).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        shizRow.addView(
            SpatialUiStyle.labelText(uiContext, "Shizuku: ${shizukuAppRunner.getStatusText()}", 12f).apply {
                layoutParams = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
            }
        )
        shizRow.addView(SpatialUiStyle.pillButton(uiContext, "Connect", accent = true) {
            shizukuAppRunner.checkAndBind()
            renderTab()
        })
        shizRow.addView(SpatialUiStyle.pillButton(uiContext, if (shizukuGuideExpanded) "Hide Guide" else "1-Tap Setup Guide") {
            shizukuGuideExpanded = !shizukuGuideExpanded
            renderTab()
        })
        shizRow.addView(SpatialUiStyle.pillButton(uiContext, "Open Shizuku") {
            val launch = appContext.packageManager.getLaunchIntentForPackage("moe.shizuku.privileged.api")
            if (launch != null) {
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                appContext.startActivity(launch)
            } else {
                onStatusToast("Shizuku app not installed (moe.shizuku.privileged.api)")
            }
        })
        shizukuCard.addView(shizRow)
        if (shizukuGuideExpanded) {
            shizukuCard.addView(
                SpatialUiStyle.labelText(
                    uiContext,
                    "1. Android Settings → Developer Options → Enable Wireless Debugging\n" +
                        "2. Open Shizuku → Start via Wireless Debugging (pair once)\n" +
                        "3. Return here and tap Connect → Grant Shizuku permission",
                    11f
                ).apply { setPadding(0, 6, 0, 0) }
            )
        }
        body.addView(shizukuCard)

        body.addView(SpatialUiStyle.sectionTitle(uiContext, "About Mani VR Vision"))
        val aboutCard = LinearLayout(uiContext).apply {
            orientation = VERTICAL
            background = SpatialUiStyle.glassPanelDrawable(
                fillColor = Color.rgb(18, 24, 38),
                strokeColor = Color.argb(80, 90, 190, 255),
                radiusPx = 12f
            )
            setPadding(12, 10, 12, 10)
        }
        aboutCard.addView(SpatialUiStyle.labelText(uiContext, buildHardwareAndAboutText(), 12f))
        body.addView(aboutCard)
    }

    private fun applyPreset(preset: LensPreset, ipd: Float, k1: Float, k2: Float, fov: Float) {
        updateConfigLive(
            renderer.config.copy(
                lensPreset = preset,
                ipdMm = ipd,
                barrelK1 = k1,
                barrelK2 = k2,
                fovDeg = fov
            )
        )
        renderTab()
    }

    private fun updateConfigLive(next: VrConfig) {
        config = next
        renderer.updateConfig(next)
        vrPrefs.save(next)
    }

    private fun addSliderRow(
        label: String,
        max: Int,
        initial: Int,
        initialValText: String,
        onChange: (Int, TextView) -> Unit
    ) {
        val header = LinearLayout(uiContext).apply {
            orientation = HORIZONTAL
            setPadding(0, 8, 0, 2)
        }
        val lbl = SpatialUiStyle.labelText(uiContext, label).apply {
            layoutParams = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
        }
        val valTv = SpatialUiStyle.labelText(uiContext, initialValText).apply {
            setTextColor(Color.rgb(120, 204, 255))
        }
        header.addView(lbl)
        header.addView(valTv)
        tabContentContainer.addView(header)

        val seek = SeekBar(uiContext).apply {
            this.max = max
            progress = initial.coerceIn(0, max)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    if (fromUser) onChange(p, valTv)
                }
                override fun onStartTrackingTouch(sb: SeekBar?) = Unit
                override fun onStopTrackingTouch(sb: SeekBar?) = Unit
            })
        }
        tabContentContainer.addView(seek)
    }

    private fun clearAppAndWebCache(): String {
        var bytesFreed = 0L
        runCatching { WebStorage.getInstance().deleteAllData() }
        bytesFreed += deleteChildren(appContext.cacheDir)
        appContext.codeCacheDir?.let { bytesFreed += deleteChildren(it) }
        appContext.externalCacheDir?.let { bytesFreed += deleteChildren(it) }
        val kb = bytesFreed / 1024L
        return if (kb >= 1024L) "${"%.1f".format(Locale.US, kb / 1024.0)} MB" else "$kb KB"
    }

    private fun deleteChildren(dir: File?): Long {
        if (dir == null || !dir.exists()) return 0L
        var sum = 0L
        val files = dir.listFiles() ?: return 0L
        for (f in files) {
            if (f.isDirectory) {
                sum += deleteChildren(f)
                runCatching { f.delete() }
            } else {
                val len = f.length()
                if (runCatching { f.delete() }.getOrDefault(false)) {
                    sum += len
                }
            }
        }
        return sum
    }

    private fun buildHardwareAndAboutText(): String {
        val pkgInfo = runCatching {
            appContext.packageManager.getPackageInfo(appContext.packageName, 0)
        }.getOrNull()
        val versionName = pkgInfo?.versionName ?: "1.0"
        val versionCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            pkgInfo?.longVersionCode ?: 1L
        } else {
            @Suppress("DEPRECATION")
            (pkgInfo?.versionCode ?: 1).toLong()
        }
        val am = appContext.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val memInfo = ActivityManager.MemoryInfo()
        am?.getMemoryInfo(memInfo)
        val totalRamGb = memInfo.totalMem / (1024.0 * 1024.0 * 1024.0)
        val soc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) Build.SOC_MODEL else Build.HARDWARE
        return "Mani VR Vision  v$versionName ($versionCode)\n" +
            "Device: ${Build.MANUFACTURER} ${Build.MODEL}  •  Board: ${Build.BOARD}\n" +
            "SoC / Platform: $soc (Target: Poco X4 Pro / Snapdragon 695 5G)\n" +
            "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})  •  RAM: ${"%.1f".format(Locale.US, totalRamGb)} GB  •  Render: ${"%.2f".format(Locale.US, config.renderScale)}x @ ${config.refreshRateHz}Hz"
    }

    private fun isWifiConnected(): Boolean {
        val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
        val net = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(net) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
    }

    private fun readBatteryPct(): Int {
        val bm = appContext.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
        val cap = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1
        if (cap in 0..100) return cap
        val sticky = appContext.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = sticky?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = sticky?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        return if (level >= 0 && scale > 0) (level * 100) / scale else 100
    }

    private fun playSoundTest660Hz() {
        Thread({
            val sampleRate = 48000
            val durationMs = 400
            val numSamples = (sampleRate * durationMs) / 1000
            val pcm = ShortArray(numSamples)
            val fadeSamples = (sampleRate * 12) / 1000
            val freq = 660.0
            for (i in 0 until numSamples) {
                val env = when {
                    i < fadeSamples -> i.toDouble() / fadeSamples
                    i > numSamples - fadeSamples -> (numSamples - i).toDouble() / fadeSamples
                    else -> 1.0
                }
                val sample = sin(2.0 * PI * freq * i / sampleRate) * env * 0.45
                pcm[i] = (sample * Short.MAX_VALUE).toInt()
                    .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                    .toShort()
            }
            runCatching {
                val track = AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                            .build()
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(sampleRate)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build()
                    )
                    .setBufferSizeInBytes(pcm.size * 2)
                    .setTransferMode(AudioTrack.MODE_STATIC)
                    .build()
                track.write(pcm, 0, pcm.size)
                track.play()
                Thread.sleep(durationMs + 80L)
                track.stop()
                track.release()
            }
        }, "SoundTest660Hz").start()
    }
}
