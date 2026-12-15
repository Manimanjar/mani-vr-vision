package com.manivr.vision.widgets

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.graphics.Typeface
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import com.manivr.vision.engine.SpatialPanel
import com.manivr.vision.engine.SpatialRenderer
import com.manivr.vision.ui.SpatialUiStyle
import com.manivr.vision.ui.VirtualPanelHost
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class ClockWidgetPanel(
    private val context: Context,
    private val renderer: SpatialRenderer,
    private val onLayoutChanged: () -> Unit
) {
    val panel = SpatialPanel(
        id = PANEL_ID,
        yawDeg = -22f,
        pitchDeg = 16f,
        distanceM = 2.2f,
        widthM = 0.88f,
        heightM = 0.44f,
        curvatureDeg = 10f,
        visible = false,
        isTransparent = true
    )

    val host: VirtualPanelHost
    private val mainHandler = Handler(Looper.getMainLooper())

    private var timeView: TextView? = null
    private var dateView: TextView? = null
    private var batteryView: TextView? = null

    private val timeFmt = SimpleDateFormat("HH:mm", Locale.getDefault())
    private val weekdayFmt = SimpleDateFormat("EEEE", Locale.getDefault())
    private val dateFmt = SimpleDateFormat("MMM dd, yyyy", Locale.getDefault())

    private val ticker = object : Runnable {
        override fun run() {
            updateClockUi()
            mainHandler.postDelayed(this, UPDATE_INTERVAL_MS)
        }
    }

    init {
        renderer.addSecondaryPanel(panel)
        host = VirtualPanelHost(
            appContext = context,
            panel = panel,
            virtualWidth = 560,
            virtualHeight = 280,
            densityDpi = 200,
            transparentBackground = true
        ) { ctx, _ -> buildView(ctx) }
    }

    fun attachIfReady() {
        if (panel.surface != null) {
            host.attach()
        }
        mainHandler.removeCallbacks(ticker)
        mainHandler.post(ticker)
    }

    fun toggleVisibility(): Boolean {
        panel.visible = !panel.visible
        if (panel.visible) {
            attachIfReady()
            updateClockUi()
        }
        onLayoutChanged()
        return panel.visible
    }

    fun show() {
        panel.visible = true
        attachIfReady()
        updateClockUi()
        onLayoutChanged()
    }

    fun release() {
        mainHandler.removeCallbacks(ticker)
        host.release()
    }

    private fun buildView(ctx: Context): View {
        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            background = SpatialUiStyle.glassPanelDrawable(
                fillColor = Color.argb(226, 11, 16, 28),
                strokeColor = Color.argb(145, 94, 224, 255),
                radiusPx = 24f
            )
            setPadding(18, 12, 18, 14)
        }

        // Corner -, +, X controls
        val topBar = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        topBar.addView(TextView(ctx).apply {
            text = "CLOCK"
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.rgb(94, 224, 255))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        topBar.addView(SpatialUiStyle.pillButton(ctx, "−") {
            panel.resizeBy(0.88f)
            onLayoutChanged()
        })
        topBar.addView(SpatialUiStyle.pillButton(ctx, "+") {
            panel.resizeBy(1.14f)
            onLayoutChanged()
        })
        topBar.addView(SpatialUiStyle.pillButton(ctx, "✕") {
            panel.visible = false
            onLayoutChanged()
        })
        root.addView(topBar)

        val timeTv = TextView(ctx).apply {
            textSize = 52f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
        }
        timeView = timeTv
        root.addView(timeTv)

        val dateTv = TextView(ctx).apply {
            textSize = 15f
            setTextColor(Color.rgb(188, 215, 245))
            gravity = Gravity.CENTER
            setPadding(0, 2, 0, 6)
        }
        dateView = dateTv
        root.addView(dateTv)

        val battTv = TextView(ctx).apply {
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.rgb(112, 240, 178))
            gravity = Gravity.CENTER
        }
        batteryView = battTv
        root.addView(battTv)

        updateClockUi()
        return root
    }

    private fun updateClockUi() {
        val now = Date()
        val timeText = timeFmt.format(now)
        val weekday = weekdayFmt.format(now)
        val dateText = dateFmt.format(now)
        val pct = readBatteryPercent()

        timeView?.text = timeText
        dateView?.text = "$weekday  •  $dateText"
        batteryView?.text = "🔋 Battery $pct%"
    }

    private fun readBatteryPercent(): Int {
        val bm = context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
        val direct = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1
        if (direct in 0..100) return direct
        val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        return if (level >= 0 && scale > 0) (level * 100) / scale else 100
    }

    companion object {
        const val PANEL_ID = "widget_clock"
        private const val UPDATE_INTERVAL_MS = 15_000L
    }
}
