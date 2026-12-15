package com.manivr.vision.widgets

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import com.manivr.vision.engine.SpatialPanel
import com.manivr.vision.engine.SpatialRenderer
import com.manivr.vision.ui.SpatialUiStyle
import com.manivr.vision.ui.VirtualPanelHost
import java.util.Locale
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin

class UtilityWidgetsPanel(
    private val context: Context,
    private val renderer: SpatialRenderer,
    private val onStatusToast: (String) -> Unit,
    private val onLayoutChanged: () -> Unit
) {
    val panel = SpatialPanel(
        id = PANEL_ID,
        yawDeg = 22f,
        pitchDeg = 14f,
        distanceM = 2.15f,
        widthM = 0.94f,
        heightM = 0.78f,
        curvatureDeg = 10f,
        visible = false,
        isTransparent = true
    )

    val host: VirtualPanelHost
    private val mainHandler = Handler(Looper.getMainLooper())

    private var activeTab = 0 // 0 = Calc, 1 = Timer
    private var calcTabBtn: Button? = null
    private var timerTabBtn: Button? = null
    private var calcBody: LinearLayout? = null
    private var timerBody: LinearLayout? = null

    // Calculator state
    private var calcDisplayTv: TextView? = null
    private var calcExprTv: TextView? = null
    private var currentInput: String = "0"
    private var pendingOp: String? = null
    private var accumulator: Double = 0.0
    private var clearOnNextDigit: Boolean = false

    // Timer state
    private var timerDisplayTv: TextView? = null
    private var timerStatusTv: TextView? = null
    private var timerStartBtn: Button? = null
    private var presetMinutes: Int = 25
    private var remainingSeconds: Int = 25 * 60
    private var timerRunning: Boolean = false

    private val timerTicker = object : Runnable {
        override fun run() {
            if (!timerRunning) return
            if (remainingSeconds > 0) {
                remainingSeconds--
                updateTimerUi()
                if (remainingSeconds == 0) {
                    timerRunning = false
                    timerStatusTv?.text = "DONE!"
                    timerStartBtn?.text = "Start"
                    playCompletionChime()
                    onStatusToast("Timer complete!")
                    return
                }
                mainHandler.postDelayed(this, 1000L)
            }
        }
    }

    init {
        renderer.addSecondaryPanel(panel)
        host = VirtualPanelHost(
            appContext = context,
            panel = panel,
            virtualWidth = 580,
            virtualHeight = 490,
            densityDpi = 200,
            transparentBackground = true
        ) { ctx, _ -> buildView(ctx) }
    }

    fun attachIfReady() {
        if (panel.surface != null) {
            host.attach()
        }
    }

    fun toggleVisibility(): Boolean {
        panel.visible = !panel.visible
        if (panel.visible) {
            attachIfReady()
        }
        onLayoutChanged()
        return panel.visible
    }

    fun release() {
        timerRunning = false
        mainHandler.removeCallbacks(timerTicker)
        host.release()
    }

    private fun buildView(ctx: Context): View {
        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = SpatialUiStyle.glassPanelDrawable(
                fillColor = Color.argb(232, 11, 16, 28),
                strokeColor = Color.argb(160, 94, 224, 255),
                radiusPx = 24f
            )
            setPadding(16, 12, 16, 14)
        }

        // Top bar
        val topBar = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        topBar.addView(TextView(ctx).apply {
            text = "UTILITIES"
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.rgb(94, 224, 255))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })

        val cBtn = SpatialUiStyle.pillButton(ctx, "Calc") { selectTab(0) }
        val tBtn = SpatialUiStyle.pillButton(ctx, "Timer") { selectTab(1) }
        calcTabBtn = cBtn
        timerTabBtn = tBtn
        topBar.addView(cBtn)
        topBar.addView(tBtn)

        topBar.addView(SpatialUiStyle.pillButton(ctx, "−") {
            panel.resizeBy(0.90f)
            onLayoutChanged()
        })
        topBar.addView(SpatialUiStyle.pillButton(ctx, "+") {
            panel.resizeBy(1.12f)
            onLayoutChanged()
        })
        topBar.addView(SpatialUiStyle.pillButton(ctx, "✕") {
            panel.visible = false
            onLayoutChanged()
        })
        root.addView(topBar)

        val calc = buildCalculatorBody(ctx)
        val timer = buildTimerBody(ctx)
        calcBody = calc
        timerBody = timer
        root.addView(calc)
        root.addView(timer)

        selectTab(activeTab)
        return root
    }

    private fun selectTab(tab: Int) {
        activeTab = tab
        calcBody?.visibility = if (tab == 0) View.VISIBLE else View.GONE
        timerBody?.visibility = if (tab == 1) View.VISIBLE else View.GONE
        calcTabBtn?.setTextColor(if (tab == 0) Color.rgb(94, 224, 255) else Color.WHITE)
        timerTabBtn?.setTextColor(if (tab == 1) Color.rgb(94, 224, 255) else Color.WHITE)
    }

    private fun buildCalculatorBody(ctx: Context): LinearLayout {
        val body = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
            setPadding(4, 8, 4, 2)
        }

        val displayBox = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(Color.argb(200, 18, 26, 44))
                cornerRadius = 16f
                setStroke(2, Color.argb(95, 94, 224, 255))
            }
            setPadding(14, 10, 14, 10)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = 8 }
        }

        val exprTv = TextView(ctx).apply {
            text = ""
            textSize = 13f
            setTextColor(Color.rgb(160, 195, 225))
            gravity = Gravity.END
            maxLines = 1
        }
        calcExprTv = exprTv
        displayBox.addView(exprTv)

        val mainTv = TextView(ctx).apply {
            text = currentInput
            textSize = 32f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            gravity = Gravity.END
            maxLines = 1
        }
        calcDisplayTv = mainTv
        displayBox.addView(mainTv)
        body.addView(displayBox)

        val rows = arrayOf(
            arrayOf("C", "⌫", "%", "÷"),
            arrayOf("7", "8", "9", "×"),
            arrayOf("4", "5", "6", "−"),
            arrayOf("1", "2", "3", "+"),
            arrayOf("±", "0", ".", "=")
        )
        for (row in rows) {
            val rowLayout = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    0,
                    1f
                )
            }
            for (label in row) {
                val isOp = label in setOf("÷", "×", "−", "+", "=")
                val isFn = label in setOf("C", "⌫", "%")
                val bgCol = when {
                    label == "=" -> Color.rgb(34, 134, 168)
                    isOp -> Color.rgb(38, 62, 104)
                    isFn -> Color.rgb(52, 44, 68)
                    else -> Color.rgb(26, 36, 56)
                }
                val btn = Button(ctx).apply {
                    text = label
                    textSize = 18f
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(Color.WHITE)
                    isAllCaps = false
                    background = GradientDrawable().apply {
                        setColor(bgCol)
                        cornerRadius = 12f
                    }
                    setPadding(0, 0, 0, 0)
                    minHeight = 0
                    minimumHeight = 0
                    layoutParams = LinearLayout.LayoutParams(
                        0,
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        1f
                    ).apply { setMargins(4, 4, 4, 4) }
                    setOnClickListener { onCalcButton(label) }
                }
                rowLayout.addView(btn)
            }
            body.addView(rowLayout)
        }
        return body
    }

    private fun onCalcButton(label: String) {
        when (label) {
            "C" -> {
                currentInput = "0"
                pendingOp = null
                accumulator = 0.0
                clearOnNextDigit = false
                calcExprTv?.text = ""
            }
            "⌫" -> {
                if (clearOnNextDigit) {
                    currentInput = "0"
                    clearOnNextDigit = false
                } else {
                    currentInput = if (currentInput.length <= 1 || (currentInput.length == 2 && currentInput.startsWith("-"))) {
                        "0"
                    } else {
                        currentInput.dropLast(1)
                    }
                }
            }
            "±" -> {
                if (currentInput != "0" && currentInput != "Error") {
                    currentInput = if (currentInput.startsWith("-")) currentInput.drop(1) else "-$currentInput"
                }
            }
            "%" -> {
                val v = currentInput.toDoubleOrNull() ?: 0.0
                currentInput = formatCalcNumber(v / 100.0)
                clearOnNextDigit = true
            }
            "." -> {
                if (clearOnNextDigit) {
                    currentInput = "0."
                    clearOnNextDigit = false
                } else if (!currentInput.contains(".")) {
                    currentInput += "."
                }
            }
            "÷", "×", "−", "+" -> {
                val v = currentInput.toDoubleOrNull() ?: 0.0
                if (pendingOp != null && !clearOnNextDigit) {
                    accumulator = evalCalc(accumulator, v, pendingOp!!)
                    currentInput = if (accumulator.isNaN()) "Error" else formatCalcNumber(accumulator)
                } else {
                    accumulator = v
                }
                pendingOp = label
                clearOnNextDigit = true
                calcExprTv?.text = "${formatCalcNumber(accumulator)} $label"
            }
            "=" -> {
                val op = pendingOp
                if (op != null) {
                    val v = currentInput.toDoubleOrNull() ?: 0.0
                    val res = evalCalc(accumulator, v, op)
                    calcExprTv?.text = "${formatCalcNumber(accumulator)} $op ${formatCalcNumber(v)} ="
                    currentInput = if (res.isNaN()) "Error" else formatCalcNumber(res)
                    accumulator = if (res.isNaN()) 0.0 else res
                    pendingOp = null
                    clearOnNextDigit = true
                }
            }
            else -> { // Digits 0-9
                if (clearOnNextDigit || currentInput == "0" || currentInput == "Error") {
                    currentInput = label
                    clearOnNextDigit = false
                } else if (currentInput.length < 14) {
                    currentInput += label
                }
            }
        }
        calcDisplayTv?.text = currentInput
    }

    private fun evalCalc(a: Double, b: Double, op: String): Double = when (op) {
        "+" -> a + b
        "−" -> a - b
        "×" -> a * b
        "÷" -> if (b == 0.0) Double.NaN else a / b
        else -> b
    }

    private fun formatCalcNumber(value: Double): String {
        if (value.isNaN() || value.isInfinite()) return "Error"
        val longVal = value.toLong()
        return if (value == longVal.toDouble()) {
            longVal.toString()
        } else {
            String.format(Locale.US, "%.6f", value).trimEnd('0').trimEnd('.')
        }
    }

    private fun buildTimerBody(ctx: Context): LinearLayout {
        val body = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
            setPadding(8, 14, 8, 8)
        }

        val statusTv = TextView(ctx).apply {
            text = "POMODORO / COUNTDOWN"
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.rgb(138, 224, 255))
            gravity = Gravity.CENTER
        }
        timerStatusTv = statusTv
        body.addView(statusTv)

        val timeTv = TextView(ctx).apply {
            textSize = 62f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(0, 12, 0, 12)
        }
        timerDisplayTv = timeTv
        body.addView(timeTv)

        // Presets row: 25m, 15m, 5m, -1m, +1m
        val presetRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, 4, 0, 14)
        }
        presetRow.addView(timerChipBtn(ctx, "25m") { setTimerMinutes(25) })
        presetRow.addView(timerChipBtn(ctx, "15m") { setTimerMinutes(15) })
        presetRow.addView(timerChipBtn(ctx, "5m") { setTimerMinutes(5) })
        presetRow.addView(timerChipBtn(ctx, "-1m") { adjustTimerMinutes(-1) })
        presetRow.addView(timerChipBtn(ctx, "+1m") { adjustTimerMinutes(1) })
        body.addView(presetRow)

        // Controls row: Start/Pause, Reset
        val ctrlRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        val startBtn = Button(ctx).apply {
            text = "Start"
            textSize = 17f
            typeface = Typeface.DEFAULT_BOLD
            isAllCaps = false
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply {
                setColor(Color.rgb(34, 144, 110))
                cornerRadius = 16f
            }
            setPadding(36, 14, 36, 14)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { rightMargin = 14 }
            setOnClickListener { toggleTimerRunning() }
        }
        timerStartBtn = startBtn
        ctrlRow.addView(startBtn)

        val resetBtn = Button(ctx).apply {
            text = "Reset"
            textSize = 17f
            typeface = Typeface.DEFAULT_BOLD
            isAllCaps = false
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply {
                setColor(Color.rgb(52, 66, 94))
                cornerRadius = 16f
            }
            setPadding(32, 14, 32, 14)
            setOnClickListener { resetTimer() }
        }
        ctrlRow.addView(resetBtn)
        body.addView(ctrlRow)

        updateTimerUi()
        return body
    }

    private fun timerChipBtn(ctx: Context, label: String, onClick: () -> Unit): Button {
        return Button(ctx).apply {
            text = label
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            isAllCaps = false
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply {
                setColor(Color.rgb(30, 44, 70))
                cornerRadius = 12f
                setStroke(1, Color.argb(120, 94, 224, 255))
            }
            setPadding(16, 8, 16, 8)
            minHeight = 0
            minimumHeight = 0
            minWidth = 0
            minimumWidth = 0
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(5, 0, 5, 0) }
            setOnClickListener { onClick() }
        }
    }

    private fun setTimerMinutes(mins: Int) {
        timerRunning = false
        mainHandler.removeCallbacks(timerTicker)
        presetMinutes = mins.coerceIn(1, 180)
        remainingSeconds = presetMinutes * 60
        timerStartBtn?.text = "Start"
        timerStatusTv?.text = if (presetMinutes >= 15) "FOCUS SESSION" else "BREAK TIMER"
        updateTimerUi()
    }

    private fun adjustTimerMinutes(delta: Int) {
        val currentMins = (remainingSeconds / 60).coerceAtLeast(1)
        setTimerMinutes((currentMins + delta).coerceIn(1, 180))
    }

    private fun toggleTimerRunning() {
        if (timerRunning) {
            timerRunning = false
            mainHandler.removeCallbacks(timerTicker)
            timerStartBtn?.text = "Resume"
            timerStatusTv?.text = "PAUSED"
        } else {
            if (remainingSeconds <= 0) {
                remainingSeconds = presetMinutes * 60
            }
            timerRunning = true
            timerStartBtn?.text = "Pause"
            timerStatusTv?.text = "RUNNING..."
            mainHandler.removeCallbacks(timerTicker)
            mainHandler.postDelayed(timerTicker, 1000L)
        }
    }

    private fun resetTimer() {
        timerRunning = false
        mainHandler.removeCallbacks(timerTicker)
        remainingSeconds = presetMinutes * 60
        timerStartBtn?.text = "Start"
        timerStatusTv?.text = "POMODORO / COUNTDOWN"
        updateTimerUi()
    }

    private fun updateTimerUi() {
        val mins = remainingSeconds / 60
        val secs = remainingSeconds % 60
        timerDisplayTv?.text = String.format(Locale.US, "%02d:%02d", mins, secs)
    }

    private fun playCompletionChime() {
        Thread {
            runCatching {
                val sampleRate = 44100
                val durationSec = 0.85
                val numSamples = (sampleRate * durationSec).toInt()
                val pcm = ShortArray(numSamples)
                val freqs = doubleArrayOf(523.25, 659.25, 783.99) // C5, E5, G5
                for (i in 0 until numSamples) {
                    val t = i.toDouble() / sampleRate
                    val env = exp(-t * 4.2)
                    var sample = 0.0
                    for (f in freqs) {
                        sample += sin(2.0 * PI * f * t)
                    }
                    pcm[i] = (sample / freqs.size * env * 22000.0).toInt()
                        .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
                }
                val track = AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_NOTIFICATION_EVENT)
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
                Thread.sleep(900L)
                track.stop()
                track.release()
            }
        }.start()
    }

    companion object {
        const val PANEL_ID = "utility_widgets_panel"
    }
}
