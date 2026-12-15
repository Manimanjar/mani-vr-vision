package com.manivr.vision.ui

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.view.Gravity
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.manivr.vision.engine.VrPrefs
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin

class ProVirtualKeyboard(
    private val appContext: Context,
    private val uiContext: Context,
    private val vrPrefs: VrPrefs,
    private val onDispatchKeyEvent: (KeyEvent) -> Unit,
    private val onSubmitText: (String) -> Unit,
    private val onPlayYouTubeId: (String) -> Unit,
    private val onHideRequested: () -> Unit,
    private val onFallbackMicRequest: (((String) -> Unit) -> Unit)? = null
) {
    enum class Layer {
        LETTERS,
        SYMBOLS,
        URL_BAR
    }

    enum class ShiftState {
        OFF,
        ONCE,
        CAPS_LOCK
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val audioExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "KbClickAudio-Thread")
    }

    private var currentLayer: Layer = Layer.LETTERS
    private var shiftState: ShiftState = ShiftState.OFF
    private var lastShiftTapMs: Long = 0L
    private var soundEnabled: Boolean = vrPrefs.isKeyboardSoundEnabled()

    var activeInputTarget: EditText? = null
    var onKeyboardSubmit: ((String) -> Unit)? = null

    private var statusBanner: TextView? = null
    private var soundBtn: Button? = null
    private var layerTabLetters: Button? = null
    private var layerTabSymbols: Button? = null
    private var layerTabUrl: Button? = null
    private var keyRowsHost: LinearLayout? = null
    private var speechRecognizer: SpeechRecognizer? = null
    private var isDictating: Boolean = false

    private val clickPcm: ShortArray = synthesizeClickPcm()
    private var backspaceRepeating: Boolean = false
    private val backspaceRepeatRunnable = object : Runnable {
        override fun run() {
            if (!backspaceRepeating) return
            performBackspace()
            mainHandler.postDelayed(this, 65L)
        }
    }

    val rootView: LinearLayout = buildView()

    fun setVisibleTarget(target: EditText?, onSubmit: ((String) -> Unit)?) {
        activeInputTarget = target
        onKeyboardSubmit = onSubmit
        soundEnabled = vrPrefs.isKeyboardSoundEnabled()
        updateSoundButtonUi()
        setStatus("Ready • ${layerLabel(currentLayer)}")
    }

    fun release() {
        stopBackspaceRepeat()
        mainHandler.post {
            runCatching {
                speechRecognizer?.destroy()
                speechRecognizer = null
            }
        }
        audioExecutor.shutdownNow()
    }

    private fun buildView(): LinearLayout {
        val root = LinearLayout(uiContext).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(Color.argb(246, 12, 18, 30))
                cornerRadius = 18f
                setStroke(2, Color.argb(145, 92, 206, 255))
            }
            setPadding(12, 8, 12, 10)
        }

        // Top bar: Layer switchers + Quick URL chips + Sound toggle + Status
        val topBar = LinearLayout(uiContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(0, 0, 0, 5) }
        }

        layerTabLetters = makeTopButton("ABC", accent = true) {
            currentLayer = Layer.LETTERS
            rebuildKeyRows()
        }
        layerTabSymbols = makeTopButton("123#") {
            currentLayer = Layer.SYMBOLS
            rebuildKeyRows()
        }
        layerTabUrl = makeTopButton("URL") {
            currentLayer = Layer.URL_BAR
            rebuildKeyRows()
        }
        topBar.addView(layerTabLetters)
        topBar.addView(layerTabSymbols)
        topBar.addView(layerTabUrl)

        val quickChips = listOf(".com", ".in", ".org", "https://", "www.", "youtube.com")
        for (chip in quickChips) {
            topBar.addView(makeKeyButton(chip, Color.rgb(28, 50, 74), 1.0f) {
                insertText(chip)
            })
        }

        soundBtn = makeTopButton(if (soundEnabled) "Click: ON" else "Click: OFF") {
            soundEnabled = !soundEnabled
            vrPrefs.setKeyboardSoundEnabled(soundEnabled)
            updateSoundButtonUi()
        }
        topBar.addView(soundBtn)
        root.addView(topBar)

        val st = TextView(uiContext).apply {
            text = "Pro Virtual Keyboard"
            textSize = 11f
            setTextColor(Color.rgb(128, 212, 255))
            setPadding(4, 0, 4, 4)
        }
        statusBanner = st
        root.addView(st)

        val rowsHost = LinearLayout(uiContext).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        keyRowsHost = rowsHost
        root.addView(rowsHost)

        // Bottom universal Action Row
        val actionRow = LinearLayout(uiContext).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(0, 5, 0, 0) }
        }
        actionRow.addView(makeKeyButton("◀", Color.rgb(40, 50, 70), 0.75f) { moveCursor(-1) })
        actionRow.addView(makeKeyButton("▶", Color.rgb(40, 50, 70), 0.75f) { moveCursor(1) })
        actionRow.addView(makeKeyButton("Copy", Color.rgb(42, 62, 86), 0.9f) { copyActiveText() })
        actionRow.addView(makeKeyButton("Paste", Color.rgb(42, 62, 86), 0.9f) { pasteFromClipboard() })
        actionRow.addView(makeKeyButton("SPACE", Color.rgb(44, 54, 76), 2.3f) { insertText(" ") })
        actionRow.addView(makeKeyButton("Clear", Color.rgb(122, 46, 54), 0.9f) { clearActiveText() })
        actionRow.addView(makeKeyButton("Mic", Color.rgb(22, 134, 122), 1.0f) { startOfflineDictation() })
        actionRow.addView(makeKeyButton("Search / Go", Color.rgb(28, 118, 216), 1.45f) { submitSearchOrGo() })
        actionRow.addView(makeKeyButton("Play YT Link", Color.rgb(180, 34, 46), 1.45f) { triggerPlayYouTube() })
        actionRow.addView(makeKeyButton("Done", Color.rgb(66, 74, 92), 0.95f) {
            stopBackspaceRepeat()
            onHideRequested()
        })
        root.addView(actionRow)

        rebuildKeyRows()
        return root
    }

    private fun rebuildKeyRows() {
        val host = keyRowsHost ?: return
        host.removeAllViews()
        updateLayerTabsUi()

        when (currentLayer) {
            Layer.LETTERS -> {
                val r1 = listOf("q", "w", "e", "r", "t", "y", "u", "i", "o", "p")
                val r2 = listOf("a", "s", "d", "f", "g", "h", "j", "k", "l")
                val r3 = listOf("z", "x", "c", "v", "b", "n", "m")

                host.addView(buildCharRow(r1.map { applyCase(it) }))
                host.addView(buildCharRow(r2.map { applyCase(it) }, horizontalPadWeights = 0.45f))

                val row3 = createRowContainer()
                val shiftLabel = when (shiftState) {
                    ShiftState.OFF -> "⇧ Shift"
                    ShiftState.ONCE -> "⇧ SHIFT"
                    ShiftState.CAPS_LOCK -> "⇪ CAPS"
                }
                val shiftColor = when (shiftState) {
                    ShiftState.OFF -> Color.rgb(44, 54, 76)
                    ShiftState.ONCE -> Color.rgb(34, 118, 206)
                    ShiftState.CAPS_LOCK -> Color.rgb(22, 152, 118)
                }
                row3.addView(makeKeyButton(shiftLabel, shiftColor, 1.5f) {
                    handleShiftToggle()
                })
                for (ch in r3) {
                    val out = applyCase(ch)
                    row3.addView(makeKeyButton(out, Color.rgb(34, 42, 60), 1f) {
                        insertText(out)
                        if (shiftState == ShiftState.ONCE) {
                            shiftState = ShiftState.OFF
                            rebuildKeyRows()
                        }
                    })
                }
                row3.addView(makeBackspaceButton(1.5f))
                host.addView(row3)
            }

            Layer.SYMBOLS -> {
                val r1 = listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0")
                val r2 = listOf("@", "#", "$", "%", "&", "*", "(", ")", "-", "_")
                val r3 = listOf("=", "+", "/", ":", ";", "?", "!", ".", ",")

                host.addView(buildCharRow(r1))
                host.addView(buildCharRow(r2))
                val row3 = createRowContainer()
                for (sym in r3) {
                    row3.addView(makeKeyButton(sym, Color.rgb(34, 42, 60), 1f) {
                        insertText(sym)
                    })
                }
                row3.addView(makeBackspaceButton(1.3f))
                host.addView(row3)
            }

            Layer.URL_BAR -> {
                val r1 = listOf("https://", "http://", "www.", ".com", ".in", ".org")
                val r2 = listOf("youtube.com", "m.youtube.com", "192.168.", ":8096", ".m3u8", "/watch?v=")
                val r3 = listOf("google.com", "github.com", "?q=", "/", ":", "-")

                host.addView(buildCharRow(r1, Color.rgb(28, 48, 72)))
                host.addView(buildCharRow(r2, Color.rgb(28, 48, 72)))
                val row3 = createRowContainer()
                for (tok in r3) {
                    row3.addView(makeKeyButton(tok, Color.rgb(34, 42, 60), 1f) {
                        insertText(tok)
                    })
                }
                row3.addView(makeBackspaceButton(1.25f))
                host.addView(row3)
            }
        }
    }

    private fun buildCharRow(
        keys: List<String>,
        baseColor: Int = Color.rgb(34, 42, 60),
        horizontalPadWeights: Float = 0f
    ): LinearLayout {
        val row = createRowContainer()
        if (horizontalPadWeights > 0f) {
            row.addView(View(uiContext).apply {
                layoutParams = LinearLayout.LayoutParams(0, 1, horizontalPadWeights)
            })
        }
        for (k in keys) {
            row.addView(makeKeyButton(k, baseColor, 1f) {
                insertText(k)
                if (currentLayer == Layer.LETTERS && shiftState == ShiftState.ONCE) {
                    shiftState = ShiftState.OFF
                    rebuildKeyRows()
                }
            })
        }
        if (horizontalPadWeights > 0f) {
            row.addView(View(uiContext).apply {
                layoutParams = LinearLayout.LayoutParams(0, 1, horizontalPadWeights)
            })
        }
        return row
    }

    private fun createRowContainer(): LinearLayout = LinearLayout(uiContext).apply {
        orientation = LinearLayout.HORIZONTAL
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { setMargins(0, 3, 0, 3) }
    }

    private fun makeTopButton(label: String, accent: Boolean = false, onClick: () -> Unit): Button {
        val bgColor = if (accent) Color.rgb(28, 118, 212) else Color.rgb(34, 44, 66)
        return Button(uiContext).apply {
            text = label
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
            isAllCaps = false
            setTextColor(Color.WHITE)
            background = keyDrawable(bgColor)
            setPadding(10, 6, 10, 6)
            minHeight = 0
            minimumHeight = 0
            minWidth = 0
            minimumWidth = 0
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(3, 0, 3, 0) }
            setOnClickListener {
                flashAndClick(this, bgColor)
                onClick()
            }
        }
    }

    private fun makeKeyButton(
        label: String,
        baseColor: Int,
        weight: Float,
        onClick: () -> Unit
    ): Button = Button(uiContext).apply {
        text = label
        textSize = if (label.length > 5) 11f else 13f
        typeface = Typeface.DEFAULT_BOLD
        isAllCaps = false
        setTextColor(Color.WHITE)
        background = keyDrawable(baseColor)
        setPadding(4, 10, 4, 10)
        minHeight = 0
        minimumHeight = 0
        minWidth = 0
        minimumWidth = 0
        layoutParams = LinearLayout.LayoutParams(
            0,
            LinearLayout.LayoutParams.WRAP_CONTENT,
            weight
        ).apply { setMargins(3, 0, 3, 0) }
        setOnClickListener {
            flashAndClick(this, baseColor)
            onClick()
        }
    }

    private fun makeBackspaceButton(weight: Float): Button {
        val baseColor = Color.rgb(138, 46, 56)
        return Button(uiContext).apply {
            text = "⌫"
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            isAllCaps = false
            setTextColor(Color.WHITE)
            background = keyDrawable(baseColor)
            setPadding(4, 10, 4, 10)
            minHeight = 0
            minimumHeight = 0
            minWidth = 0
            minimumWidth = 0
            layoutParams = LinearLayout.LayoutParams(
                0,
                LinearLayout.LayoutParams.WRAP_CONTENT,
                weight
            ).apply { setMargins(3, 0, 3, 0) }
            setOnTouchListener { v, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        flashAndClick(v as Button, baseColor)
                        performBackspace()
                        startBackspaceRepeat()
                        true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        stopBackspaceRepeat()
                        true
                    }
                    else -> false
                }
            }
        }
    }

    private fun startBackspaceRepeat() {
        stopBackspaceRepeat()
        backspaceRepeating = true
        mainHandler.postDelayed(backspaceRepeatRunnable, 380L)
    }

    private fun stopBackspaceRepeat() {
        backspaceRepeating = false
        mainHandler.removeCallbacks(backspaceRepeatRunnable)
    }

    private fun handleShiftToggle() {
        val now = System.currentTimeMillis()
        shiftState = when (shiftState) {
            ShiftState.OFF -> ShiftState.ONCE
            ShiftState.ONCE -> if (now - lastShiftTapMs < 550L) ShiftState.CAPS_LOCK else ShiftState.CAPS_LOCK
            ShiftState.CAPS_LOCK -> ShiftState.OFF
        }
        lastShiftTapMs = now
        rebuildKeyRows()
    }

    private fun applyCase(ch: String): String =
        if (shiftState == ShiftState.OFF) ch else ch.uppercase(Locale.US)

    private fun updateLayerTabsUi() {
        styleTabBtn(layerTabLetters, currentLayer == Layer.LETTERS)
        styleTabBtn(layerTabSymbols, currentLayer == Layer.SYMBOLS)
        styleTabBtn(layerTabUrl, currentLayer == Layer.URL_BAR)
    }

    private fun styleTabBtn(btn: Button?, active: Boolean) {
        btn ?: return
        val c = if (active) Color.rgb(28, 124, 224) else Color.rgb(34, 44, 66)
        btn.background = keyDrawable(c)
    }

    private fun updateSoundButtonUi() {
        soundBtn?.text = if (soundEnabled) "Click: ON" else "Click: OFF"
        soundBtn?.background = keyDrawable(
            if (soundEnabled) Color.rgb(26, 120, 112) else Color.rgb(54, 60, 74)
        )
    }

    private fun keyDrawable(fillColor: Int): GradientDrawable = GradientDrawable().apply {
        setColor(fillColor)
        cornerRadius = 10f
        setStroke(1, Color.argb(95, 130, 214, 255))
    }

    private fun flashAndClick(btn: Button, restoreColor: Int) {
        btn.background = keyDrawable(Color.rgb(66, 178, 255))
        mainHandler.postDelayed({
            btn.background = keyDrawable(restoreColor)
        }, 115L)
        if (soundEnabled) {
            playClickSound()
        }
    }

    private fun insertText(txt: String) {
        val target = activeInputTarget
        if (target != null) {
            val len = target.text?.length ?: 0
            val start = target.selectionStart.let { if (it in 0..len) it else len }
            val end = target.selectionEnd.let { if (it in 0..len) it else start }
            val minPos = minOf(start, end)
            val maxPos = maxOf(start, end)
            target.text?.replace(minPos, maxPos, txt)
        } else {
            val events = KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD).getEvents(txt.toCharArray())
            events?.forEach { onDispatchKeyEvent(it) }
        }
    }

    private fun performBackspace() {
        val target = activeInputTarget
        if (target != null) {
            val editable = target.text ?: return
            val len = editable.length
            if (len == 0) return
            val start = target.selectionStart.coerceIn(0, len)
            val end = target.selectionEnd.coerceIn(0, len)
            if (start != end) {
                editable.delete(minOf(start, end), maxOf(start, end))
            } else if (start > 0) {
                editable.delete(start - 1, start)
            } else {
                editable.delete(len - 1, len)
            }
        } else {
            onDispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DEL))
            onDispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DEL))
        }
    }

    private fun moveCursor(delta: Int) {
        val target = activeInputTarget
        if (target != null) {
            val len = target.text?.length ?: 0
            val cur = target.selectionStart.let { if (it in 0..len) it else len }
            val next = (cur + delta).coerceIn(0, len)
            target.setSelection(next)
        } else {
            val code = if (delta < 0) KeyEvent.KEYCODE_DPAD_LEFT else KeyEvent.KEYCODE_DPAD_RIGHT
            onDispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
            onDispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
        }
    }

    private fun clearActiveText() {
        activeInputTarget?.setText("")
        setStatus("Cleared")
    }

    private fun copyActiveText() {
        val target = activeInputTarget ?: return
        val full = target.text?.toString().orEmpty()
        val s = target.selectionStart.coerceIn(0, full.length)
        val e = target.selectionEnd.coerceIn(0, full.length)
        val toCopy = if (s != e) full.substring(minOf(s, e), maxOf(s, e)) else full
        if (toCopy.isEmpty()) {
            setStatus("Nothing to copy")
            return
        }
        val cm = appContext.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        cm?.setPrimaryClip(ClipData.newPlainText("ManiVR", toCopy))
        setStatus("Copied ${toCopy.length} chars")
    }

    private fun pasteFromClipboard() {
        val cm = appContext.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        val clip = cm.primaryClip ?: run {
            setStatus("Clipboard empty")
            return
        }
        if (clip.itemCount <= 0) {
            setStatus("Clipboard empty")
            return
        }
        val text = clip.getItemAt(0)?.coerceToText(appContext)?.toString().orEmpty()
        if (text.isNotEmpty()) {
            insertText(text)
            setStatus("Pasted ${text.length} chars")
        } else {
            setStatus("Clipboard empty")
        }
    }

    private fun submitSearchOrGo() {
        val text = activeInputTarget?.text?.toString().orEmpty()
        val customCb = onKeyboardSubmit
        if (customCb != null) {
            customCb.invoke(text)
        } else {
            onSubmitText(text)
        }
        if (activeInputTarget == null) {
            onDispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER))
            onDispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER))
        }
        onHideRequested()
    }

    private fun triggerPlayYouTube() {
        val raw = activeInputTarget?.text?.toString().orEmpty().trim()
        val ytId = VirtualPanelHost.extractYouTubeVideoId(raw)
        if (ytId != null) {
            onPlayYouTubeId(ytId)
            onHideRequested()
        } else if (raw.isNotEmpty()) {
            val customCb = onKeyboardSubmit
            if (customCb != null) customCb.invoke(raw) else onSubmitText(raw)
            onHideRequested()
        } else {
            setStatus("Enter a YouTube URL or 11-char ID")
        }
    }

    private fun startOfflineDictation() {
        val hasMic = ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasMic) {
            setStatus("Mic permission required")
            return
        }
        if (!SpeechRecognizer.isRecognitionAvailable(appContext)) {
            onFallbackMicRequest?.invoke { spoken ->
                mainHandler.post { insertText(spoken) }
            }
            return
        }

        mainHandler.post {
            if (isDictating) {
                runCatching { speechRecognizer?.stopListening() }
                isDictating = false
                setStatus("Voice dictation stopped")
                return@post
            }

            runCatching { speechRecognizer?.destroy() }
            val sr = SpeechRecognizer.createSpeechRecognizer(appContext)
            speechRecognizer = sr
            sr.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    isDictating = true
                    setStatus("Listening (Offline-first)...")
                }
                override fun onBeginningOfSpeech() = Unit
                override fun onRmsChanged(rmsdB: Float) = Unit
                override fun onBufferReceived(buffer: ByteArray?) = Unit
                override fun onEndOfSpeech() {
                    isDictating = false
                }
                override fun onError(error: Int) {
                    isDictating = false
                    if (error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY ||
                        error == SpeechRecognizer.ERROR_CLIENT
                    ) {
                        onFallbackMicRequest?.invoke { spoken ->
                            mainHandler.post { insertText(spoken) }
                        }
                    } else {
                        setStatus("Voice error ($error) — tap Mic to retry")
                    }
                }
                override fun onResults(results: Bundle?) {
                    isDictating = false
                    val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    val spoken = matches?.firstOrNull().orEmpty()
                    if (spoken.isNotBlank()) {
                        insertText(spoken)
                        setStatus("Dictated: $spoken")
                    } else {
                        setStatus("No speech recognized")
                    }
                }
                override fun onPartialResults(partialResults: Bundle?) = Unit
                override fun onEvent(eventType: Int, params: Bundle?) = Unit
            })

            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(
                    RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                    RecognizerIntent.LANGUAGE_MODEL_FREE_FORM
                )
                putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag())
            }
            sr.startListening(intent)
        }
    }

    private fun setStatus(msg: String) {
        mainHandler.post { statusBanner?.text = msg }
    }

    private fun layerLabel(layer: Layer): String = when (layer) {
        Layer.LETTERS -> "Letters"
        Layer.SYMBOLS -> "Numbers & Symbols"
        Layer.URL_BAR -> "Quick URL"
    }

    private fun playClickSound() {
        audioExecutor.execute {
            runCatching {
                val track = AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                            .build()
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(CLICK_SAMPLE_RATE)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build()
                    )
                    .setBufferSizeInBytes(clickPcm.size * 2)
                    .setTransferMode(AudioTrack.MODE_STATIC)
                    .build()
                track.write(clickPcm, 0, clickPcm.size)
                track.play()
                Thread.sleep(24L)
                track.stop()
                track.release()
            }
        }
    }

    companion object {
        private const val CLICK_SAMPLE_RATE = 44100

        private fun synthesizeClickPcm(): ShortArray {
            val numSamples = (CLICK_SAMPLE_RATE * 11) / 1000
            val out = ShortArray(numSamples)
            for (i in 0 until numSamples) {
                val t = i.toDouble() / CLICK_SAMPLE_RATE
                val env = exp(-t * 480.0)
                val wave = sin(2.0 * PI * 1450.0 * t) * 0.6 + sin(2.0 * PI * 2900.0 * t) * 0.4
                val v = (wave * env * 0.25 * Short.MAX_VALUE).toInt()
                    .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                out[i] = v.toShort()
            }
            return out
        }
    }
}
