package com.manivr.vision.ui

import android.app.Presentation
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.WebView
import android.widget.AbsSeekBar
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import com.manivr.vision.engine.SpatialPanel
import kotlin.math.hypot

class VirtualPanelHost(
    private val appContext: Context,
    val panel: SpatialPanel,
    val virtualWidth: Int = 1280,
    val virtualHeight: Int = 720,
    private val densityDpi: Int = 240,
    private val transparentBackground: Boolean = false,
    private val contentFactory: (Context, VirtualPanelHost) -> View
) {
    private val displayManager =
        appContext.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
    private val mainHandler = Handler(Looper.getMainLooper())

    private var virtualDisplay: VirtualDisplay? = null
    private var presentation: Presentation? = null
    private var attachedSurface: Surface? = null
    private var rootContainer: FrameLayout? = null
    private var keyboardContainer: LinearLayout? = null
    private var activeInputTarget: EditText? = null
    private var onKeyboardSubmit: ((String) -> Unit)? = null

    private var activeDownTime: Long = 0L

    @Volatile
    var lastTouchWasSlider: Boolean = false
        private set

    // Kinetic inertial scroll state (main-thread driven decay)
    private var kineticVelVScroll: Float = 0f
    private var kineticVelHScroll: Float = 0f
    private var kineticLastU: Float = 0.5f
    private var kineticLastV: Float = 0.5f
    private var kineticLastEventMs: Long = 0L
    private var kineticActive: Boolean = false
    private val kineticRunnable = object : Runnable {
        override fun run() {
            if (!kineticActive) return
            val speed = hypot(kineticVelVScroll, kineticVelHScroll)
            if (speed < 0.015f) {
                kineticActive = false
                kineticVelVScroll = 0f
                kineticVelHScroll = 0f
                return
            }
            dispatchScrollUVInternal(kineticLastU, kineticLastV, kineticVelVScroll, kineticVelHScroll)
            kineticVelVScroll *= 0.91f
            kineticVelHScroll *= 0.91f
            mainHandler.postDelayed(this, 16L)
        }
    }

    fun attach() {
        runOnMain {
            val surface = panel.surface ?: return@runOnMain
            if (attachedSurface === surface && presentation != null) return@runOnMain

            releaseInternal()

            panel.surfaceTexture?.setDefaultBufferSize(virtualWidth, virtualHeight)
            val flags = DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY or
                DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION

            val vd = displayManager.createVirtualDisplay(
                "ManiVR_${panel.id}",
                virtualWidth,
                virtualHeight,
                densityDpi,
                surface,
                flags
            )
            virtualDisplay = vd
            attachedSurface = surface

            val pres = object : Presentation(appContext, vd.display) {
                override fun onCreate(savedInstanceState: android.os.Bundle?) {
                    super.onCreate(savedInstanceState)
                    window?.apply {
                        setBackgroundDrawable(
                            ColorDrawable(
                                if (transparentBackground) Color.TRANSPARENT else Color.rgb(12, 16, 26)
                            )
                        )
                        clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
                        addFlags(WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED)
                    }

                    val root = FrameLayout(context)
                    rootContainer = root
                    val content = contentFactory(context, this@VirtualPanelHost)
                    root.addView(
                        content,
                        FrameLayout.LayoutParams(
                            FrameLayout.LayoutParams.MATCH_PARENT,
                            FrameLayout.LayoutParams.MATCH_PARENT
                        )
                    )
                    val kb = buildSoftKeyboard(context)
                    kb.visibility = View.GONE
                    keyboardContainer = kb
                    root.addView(
                        kb,
                        FrameLayout.LayoutParams(
                            FrameLayout.LayoutParams.MATCH_PARENT,
                            FrameLayout.LayoutParams.WRAP_CONTENT,
                            Gravity.BOTTOM
                        )
                    )
                    setContentView(root)
                }
            }
            presentation = pres
            pres.show()
        }
    }

    fun release() {
        runOnMain {
            releaseInternal()
        }
    }

    private fun releaseInternal() {
        kineticActive = false
        mainHandler.removeCallbacks(kineticRunnable)
        presentation?.dismiss()
        presentation = null
        virtualDisplay?.release()
        virtualDisplay = null
        attachedSurface = null
        rootContainer = null
        keyboardContainer = null
    }

    fun dispatchTouchUV(u: Float, v: Float, action: Int) {
        val px = u.coerceIn(0f, 1f) * virtualWidth
        val py = (1f - v.coerceIn(0f, 1f)) * virtualHeight
        runOnMain {
            if (action == MotionEvent.ACTION_DOWN) {
                cancelKineticScrollInternal()
                lastTouchWasSlider = hitTestSlider(rootContainer, px, py)
            }
            val pres = presentation ?: return@runOnMain
            val now = SystemClock.uptimeMillis()
            if (action == MotionEvent.ACTION_DOWN) {
                activeDownTime = now
            }
            val downTime = if (activeDownTime > 0L) activeDownTime else now
            val event = MotionEvent.obtain(downTime, now, action, px, py, 0)
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            pres.dispatchTouchEvent(event)
            event.recycle()
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                activeDownTime = 0L
            }
        }
    }

    fun dispatchTapUV(u: Float, v: Float) {
        dispatchTouchUV(u, v, MotionEvent.ACTION_DOWN)
        mainHandler.postDelayed({
            dispatchTouchUV(u, v, MotionEvent.ACTION_UP)
        }, 45L)
    }

    fun onKineticDragMove(u: Float, v: Float, du: Float, dv: Float) {
        runOnMain {
            val now = SystemClock.uptimeMillis()
            val dtMs = (now - kineticLastEventMs).coerceIn(8L, 100L)
            kineticLastEventMs = now
            kineticLastU = u.coerceIn(0f, 1f)
            kineticLastV = v.coerceIn(0f, 1f)

            val vStep = -dv * 18.0f
            val hStep = -du * 18.0f
            dispatchScrollUVInternal(kineticLastU, kineticLastV, vStep, hStep)

            val frameScale = 16f / dtMs.toFloat()
            val instV = (vStep * frameScale).coerceIn(-6.0f, 6.0f)
            val instH = (hStep * frameScale).coerceIn(-6.0f, 6.0f)
            kineticVelVScroll = kineticVelVScroll * 0.45f + instV * 0.55f
            kineticVelHScroll = kineticVelHScroll * 0.45f + instH * 0.55f
        }
    }

    fun endKineticDrag() {
        runOnMain {
            val now = SystemClock.uptimeMillis()
            if (now - kineticLastEventMs > 140L) {
                kineticVelVScroll = 0f
                kineticVelHScroll = 0f
                return@runOnMain
            }
            if (hypot(kineticVelVScroll, kineticVelHScroll) >= 0.04f) {
                kineticActive = true
                mainHandler.removeCallbacks(kineticRunnable)
                mainHandler.postDelayed(kineticRunnable, 16L)
            }
        }
    }

    fun cancelKineticScroll() {
        runOnMain { cancelKineticScrollInternal() }
    }

    private fun cancelKineticScrollInternal() {
        kineticActive = false
        kineticVelVScroll = 0f
        kineticVelHScroll = 0f
        mainHandler.removeCallbacks(kineticRunnable)
    }

    fun navigateWebView(forward: Boolean, onResult: ((Boolean) -> Unit)? = null) {
        runOnMain {
            val wv = findWebView(rootContainer)
            val handled = if (wv != null) {
                if (forward && wv.canGoForward()) {
                    wv.goForward()
                    true
                } else if (!forward && wv.canGoBack()) {
                    wv.goBack()
                    true
                } else {
                    false
                }
            } else {
                false
            }
            onResult?.invoke(handled)
        }
    }

    fun dispatchScrollUV(u: Float, v: Float, vScroll: Float, hScroll: Float = 0f) {
        runOnMain {
            dispatchScrollUVInternal(u, v, vScroll, hScroll)
        }
    }

    private fun dispatchScrollUVInternal(u: Float, v: Float, vScroll: Float, hScroll: Float) {
        val px = u.coerceIn(0f, 1f) * virtualWidth
        val py = (1f - v.coerceIn(0f, 1f)) * virtualHeight
        val pres = presentation ?: return
        val now = SystemClock.uptimeMillis()
        val props = arrayOf(MotionEvent.PointerProperties().apply {
            id = 0
            toolType = MotionEvent.TOOL_TYPE_MOUSE
        })
        val coords = arrayOf(MotionEvent.PointerCoords().apply {
            x = px
            y = py
            setAxisValue(MotionEvent.AXIS_VSCROLL, vScroll)
            setAxisValue(MotionEvent.AXIS_HSCROLL, hScroll)
        })
        val event = MotionEvent.obtain(
            now, now, MotionEvent.ACTION_SCROLL,
            1, props, coords, 0, 0, 1f, 1f, 0, 0,
            InputDevice.SOURCE_MOUSE, 0
        )
        pres.dispatchGenericMotionEvent(event)
        event.recycle()
    }

    private fun findWebView(view: View?): WebView? {
        if (view == null) return null
        if (view is WebView) return view
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                findWebView(view.getChildAt(i))?.let { return it }
            }
        }
        return null
    }

    private fun hitTestSlider(view: View?, x: Float, y: Float): Boolean {
        if (view == null || view.visibility != View.VISIBLE) return false
        if (x < view.left || x > view.right || y < view.top || y > view.bottom) return false
        if (view is AbsSeekBar) return true
        if (view is ViewGroup) {
            val localX = x - view.left + view.scrollX
            val localY = y - view.top + view.scrollY
            for (i in view.childCount - 1 downTo 0) {
                if (hitTestSlider(view.getChildAt(i), localX, localY)) return true
            }
        }
        return false
    }

    fun showSoftKeyboard(target: EditText?, onSubmit: ((String) -> Unit)? = null) {
        runOnMain {
            activeInputTarget = target
            onKeyboardSubmit = onSubmit
            keyboardContainer?.visibility = View.VISIBLE
        }
    }

    fun hideSoftKeyboard() {
        runOnMain {
            keyboardContainer?.visibility = View.GONE
        }
    }

    private fun buildSoftKeyboard(ctx: Context): LinearLayout {
        val bg = GradientDrawable().apply {
            setColor(Color.argb(242, 16, 22, 34))
            setStroke(2, Color.argb(120, 90, 190, 255))
        }
        val kb = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = bg
            setPadding(12, 10, 12, 10)
        }

        val rows = listOf(
            listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0", "-", "/"),
            listOf("q", "w", "e", "r", "t", "y", "u", "i", "o", "p", ":", "."),
            listOf("a", "s", "d", "f", "g", "h", "j", "k", "l", "?", "=", "&"),
            listOf("z", "x", "c", "v", "b", "n", "m", ".com", "SPACE", "⌫"),
            listOf("Mic", "Search / Go", "Play YT Link", "Clear", "HIDE")
        )

        for (rowKeys in rows) {
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { setMargins(0, 3, 0, 3) }
            }
            for (key in rowKeys) {
                val weight = when (key) {
                    "SPACE" -> 2.2f
                    "Search / Go", "Play YT Link" -> 1.8f
                    "Mic", "Clear", "HIDE", ".com", "⌫" -> 1.25f
                    else -> 1f
                }
                val btn = Button(ctx).apply {
                    text = key
                    textSize = 12f
                    isAllCaps = false
                    setTextColor(Color.WHITE)
                    setBackgroundColor(
                        when (key) {
                            "Search / Go" -> Color.rgb(34, 128, 220)
                            "Play YT Link" -> Color.rgb(184, 34, 46)
                            "Mic" -> Color.rgb(26, 138, 126)
                            "Clear", "⌫" -> Color.rgb(140, 48, 56)
                            "HIDE" -> Color.rgb(60, 68, 84)
                            else -> Color.rgb(36, 44, 62)
                        }
                    )
                    setPadding(4, 6, 4, 6)
                    minHeight = 0
                    minimumHeight = 0
                    minWidth = 0
                    minimumWidth = 0
                    layoutParams = LinearLayout.LayoutParams(
                        0,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        weight
                    ).apply { setMargins(3, 0, 3, 0) }
                    setOnClickListener { handleKeyPress(key) }
                }
                row.addView(btn)
            }
            kb.addView(row)
        }
        return kb
    }

    private fun handleKeyPress(key: String) {
        val target = activeInputTarget
        when (key) {
            "HIDE" -> hideSoftKeyboard()
            "Mic" -> {
                globalMicDictationHandler?.invoke { spoken ->
                    runOnMain { insertText(spoken) }
                }
            }
            "Search / Go" -> {
                val text = target?.text?.toString().orEmpty()
                onKeyboardSubmit?.invoke(text)
                if (target == null) {
                    presentation?.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER))
                    presentation?.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER))
                }
                hideSoftKeyboard()
            }
            "Play YT Link" -> {
                val raw = target?.text?.toString().orEmpty().trim()
                val ytId = extractYouTubeVideoId(raw)
                if (ytId != null) {
                    globalPlayYouTubeIdHandler?.invoke(ytId)
                    hideSoftKeyboard()
                } else if (raw.isNotEmpty()) {
                    onKeyboardSubmit?.invoke(raw)
                    hideSoftKeyboard()
                }
            }
            "Clear" -> {
                if (target != null) {
                    target.setText("")
                }
            }
            "⌫" -> {
                if (target != null) {
                    val text = target.text
                    val pos = target.selectionStart.coerceIn(0, text?.length ?: 0)
                    if (pos > 0) {
                        text?.delete(pos - 1, pos)
                    } else if ((text?.length ?: 0) > 0) {
                        val len = text!!.length
                        text.delete(len - 1, len)
                    }
                } else {
                    presentation?.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DEL))
                    presentation?.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DEL))
                }
            }
            "SPACE" -> insertText(" ")
            else -> insertText(key)
        }
    }

    private fun insertText(txt: String) {
        val target = activeInputTarget
        if (target != null) {
            val len = target.text?.length ?: 0
            val pos = target.selectionStart.let { if (it in 0..len) it else len }
            target.text?.insert(pos, txt)
        } else {
            val events = android.view.KeyCharacterMap.load(android.view.KeyCharacterMap.VIRTUAL_KEYBOARD)
                .getEvents(txt.toCharArray())
            events?.forEach { presentation?.dispatchKeyEvent(it) }
        }
    }

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post(block)
        }
    }

    companion object {
        var globalMicDictationHandler: (((String) -> Unit) -> Unit)? = null
        var globalPlayYouTubeIdHandler: ((String) -> Unit)? = null

        private val YT_URL_REGEX = Regex(
            """(?:youtube\.com/(?:watch\?(?:.*&)?v=|shorts/|live/|embed/)|youtu\.be/)([A-Za-z0-9_-]{11})"""
        )
        private val YT_RAW_ID_REGEX = Regex("""^[A-Za-z0-9_-]{11}$""")

        fun extractYouTubeVideoId(input: String): String? {
            val trimmed = input.trim()
            if (trimmed.isEmpty()) return null
            YT_URL_REGEX.find(trimmed)?.groupValues?.getOrNull(1)?.let { return it }
            if (YT_RAW_ID_REGEX.matches(trimmed)) return trimmed
            return null
        }
    }
}
