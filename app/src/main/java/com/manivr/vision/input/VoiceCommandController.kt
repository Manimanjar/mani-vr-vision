package com.manivr.vision.input

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.core.content.ContextCompat
import java.util.Locale

class VoiceCommandController(
    private val context: Context,
    private val onCommand: (VoiceAction) -> Unit,
    private val onStatus: (String) -> Unit
) {
    enum class VoiceAction {
        PLAY,
        PAUSE,
        FORWARD,
        BACK,
        RECENTER,
        LYING_DOWN,
        ENV_CINEMA,
        ENV_SPACE,
        ENV_BLACK,
        ENV_PASSTHROUGH,
        DIM_PASSTHROUGH,
        BRIGHT_PASSTHROUGH,
        OPEN_BROWSER,
        OPEN_FILES,
        HIDE_HANDS,
        SHOW_HANDS
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private var listening = false
    private var dictationCallback: ((String) -> Unit)? = null

    fun startDictation(onResult: (String) -> Unit) {
        mainHandler.post {
            dictationCallback = onResult
            if (listening) {
                recognizer?.stopListening()
                listening = false
            }
            startInternal()
        }
    }

    fun startListening() {
        mainHandler.post {
            dictationCallback = null
            startInternal()
        }
    }

    private fun startInternal() {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            onStatus("Mic permission needed")
            dictationCallback = null
            return
        }
        if (!SpeechRecognizer.isRecognitionAvailable(context)) {
            onStatus("Speech recognition unavailable")
            dictationCallback = null
            return
        }
        if (listening) {
            stopListening()
            return
        }

        ensureRecognizer()
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(
                RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                RecognizerIntent.LANGUAGE_MODEL_FREE_FORM
            )
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault())
            putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
        }
        listening = true
        onStatus(if (dictationCallback != null) "Dictating..." else "Listening...")
        recognizer?.startListening(intent)
    }

    fun stopListening() {
        mainHandler.post {
            listening = false
            recognizer?.stopListening()
        }
    }

    fun release() {
        mainHandler.post {
            listening = false
            recognizer?.destroy()
            recognizer = null
        }
    }

    private fun ensureRecognizer() {
        if (recognizer != null) return
        recognizer = SpeechRecognizer.createSpeechRecognizer(context).apply {
            setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) = Unit
                override fun onBeginningOfSpeech() = Unit
                override fun onRmsChanged(rmsdB: Float) = Unit
                override fun onBufferReceived(buffer: ByteArray?) = Unit
                override fun onEndOfSpeech() {
                    listening = false
                }

                override fun onError(error: Int) {
                    listening = false
                    dictationCallback = null
                    onStatus("Voice idle")
                }

                override fun onResults(results: Bundle?) {
                    listening = false
                    val matches = results
                        ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        .orEmpty()
                    val dictCb = dictationCallback
                    dictationCallback = null
                    if (dictCb != null) {
                        val spoken = matches.firstOrNull().orEmpty().trim()
                        if (spoken.isNotEmpty()) {
                            onStatus("Dictated: $spoken")
                            dictCb(spoken)
                        } else {
                            onStatus("No speech recognized")
                        }
                        return
                    }
                    val matchedAction = matches.firstNotNullOfOrNull { parsePhrase(it) }
                    if (matchedAction != null) {
                        onStatus("Voice: ${matches.firstOrNull()}")
                        onCommand(matchedAction)
                    } else {
                        onStatus("Unrecognized: ${matches.firstOrNull().orEmpty()}")
                    }
                }

                override fun onPartialResults(partialResults: Bundle?) = Unit
                override fun onEvent(eventType: Int, params: Bundle?) = Unit
            })
        }
    }

    private fun parsePhrase(raw: String): VoiceAction? {
        val text = raw.lowercase(Locale.US).trim()
        return when {
            "lying" in text || "ceiling" in text -> VoiceAction.LYING_DOWN
            "recenter" in text || "center" in text -> VoiceAction.RECENTER
            "hide hand" in text -> VoiceAction.HIDE_HANDS
            "show hand" in text -> VoiceAction.SHOW_HANDS
            "open browser" in text || "browser" in text -> VoiceAction.OPEN_BROWSER
            "open file" in text || "files" in text -> VoiceAction.OPEN_FILES
            "passthrough" in text || "camera" in text -> VoiceAction.ENV_PASSTHROUGH
            "cinema" in text || "theater" in text -> VoiceAction.ENV_CINEMA
            "space" in text || "nebula" in text -> VoiceAction.ENV_SPACE
            "black" in text || "void" in text -> VoiceAction.ENV_BLACK
            "dim" in text || "darker" in text -> VoiceAction.DIM_PASSTHROUGH
            "bright" in text || "brighter" in text -> VoiceAction.BRIGHT_PASSTHROUGH
            "forward" in text || "skip" in text -> VoiceAction.FORWARD
            "back" in text || "rewind" in text -> VoiceAction.BACK
            "pause" in text || "stop" in text -> VoiceAction.PAUSE
            "play" in text || "resume" in text -> VoiceAction.PLAY
            else -> null
        }
    }
}
