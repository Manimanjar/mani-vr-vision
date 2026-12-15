package com.manivr.vision.cinema

import android.media.audiofx.BassBoost
import android.media.audiofx.Equalizer
import android.media.audiofx.LoudnessEnhancer
import kotlin.math.roundToInt

/**
 * Pure Android AudioFX controller attaching 5-band Equalizer, BassBoost, and
 * LoudnessEnhancer (0%..+200%) to ExoPlayer's audioSessionId.
 */
class AudioEnhancerController {

    enum class EqPreset(val label: String) {
        FLAT("Flat"),
        CINEMA("Cinema"),
        VOICE("Voice/Dialogue"),
        BASS("Bass")
    }

    private var equalizer: Equalizer? = null
    private var bassBoost: BassBoost? = null
    private var loudnessEnhancer: LoudnessEnhancer? = null
    private var attachedSessionId: Int = 0

    @Volatile
    var currentPreset: EqPreset = EqPreset.FLAT
        private set

    @Volatile
    var bassBoostPercent: Int = 0
        private set

    @Volatile
    var loudnessBoostPercent: Int = 0
        private set

    // Normalized band gains in millibels (or -1500..+1500 mB fallback)
    private val bandOffsetsMb = IntArray(5) { 0 }
    private var numBands: Int = 5
    private var minLevelMb: Short = -1500
    private var maxLevelMb: Short = 1500

    fun attachToSession(audioSessionId: Int) {
        if (audioSessionId <= 0) return
        if (attachedSessionId == audioSessionId && equalizer != null) {
            applyAllSettings()
            return
        }
        releaseEffects()
        attachedSessionId = audioSessionId

        try {
            val eq = Equalizer(0, audioSessionId).apply {
                enabled = true
            }
            numBands = eq.numberOfBands.toInt().coerceIn(1, 5)
            val range = eq.bandLevelRange
            if (range != null && range.size >= 2) {
                minLevelMb = range[0]
                maxLevelMb = range[1]
            }
            equalizer = eq
        } catch (_: Throwable) {
            equalizer = null
        }

        try {
            bassBoost = BassBoost(0, audioSessionId).apply {
                enabled = bassBoostPercent > 0
            }
        } catch (_: Throwable) {
            bassBoost = null
        }

        try {
            loudnessEnhancer = LoudnessEnhancer(audioSessionId).apply {
                enabled = loudnessBoostPercent > 0
            }
        } catch (_: Throwable) {
            loudnessEnhancer = null
        }

        applyAllSettings()
    }

    fun applyPreset(preset: EqPreset) {
        currentPreset = preset
        val target = when (preset) {
            EqPreset.FLAT -> intArrayOf(0, 0, 0, 0, 0)
            EqPreset.CINEMA -> intArrayOf(450, 200, -100, 300, 450)
            EqPreset.VOICE -> intArrayOf(-350, -100, 550, 600, 250)
            EqPreset.BASS -> intArrayOf(750, 450, 50, -100, 100)
        }
        for (i in 0 until 5) {
            bandOffsetsMb[i] = target[i].coerceIn(minLevelMb.toInt(), maxLevelMb.toInt())
        }
        applyEqualizerBands()
    }

    fun setBandGainDb(bandIndex: Int, gainDb: Float) {
        if (bandIndex !in 0 until 5) return
        val mb = (gainDb * 100f).roundToInt().coerceIn(minLevelMb.toInt(), maxLevelMb.toInt())
        bandOffsetsMb[bandIndex] = mb
        applyEqualizerBands()
    }

    fun getBandGainDb(bandIndex: Int): Float {
        if (bandIndex !in 0 until 5) return 0f
        return bandOffsetsMb[bandIndex] / 100f
    }

    fun getBandLabel(bandIndex: Int): String {
        val eq = equalizer
        if (eq != null && bandIndex < eq.numberOfBands.toInt()) {
            try {
                val hz = eq.getCenterFreq(bandIndex.toShort()) / 1000
                return if (hz >= 1000) "${hz / 1000}k" else "${hz}Hz"
            } catch (_: Throwable) {
            }
        }
        return when (bandIndex) {
            0 -> "60Hz"
            1 -> "230Hz"
            2 -> "910Hz"
            3 -> "3.6k"
            else -> "14k"
        }
    }

    fun getActiveBandCount(): Int = numBands.coerceIn(1, 5)

    fun setBassBoostPercent(percent: Int) {
        bassBoostPercent = percent.coerceIn(0, 100)
        try {
            bassBoost?.let { bb ->
                bb.enabled = bassBoostPercent > 0
                if (bb.strengthSupported) {
                    val strength = ((bassBoostPercent / 100f) * 1000f).roundToInt().toShort()
                    bb.setStrength(strength)
                }
            }
        } catch (_: Throwable) {
        }
    }

    /**
     * Quiet-MKV boost: 0% to +200% mapped to 0 mB .. +2000 mB (+20 dB).
     */
    fun setLoudnessPercent(percent: Int) {
        loudnessBoostPercent = percent.coerceIn(0, 200)
        try {
            loudnessEnhancer?.let { le ->
                le.enabled = loudnessBoostPercent > 0
                le.setTargetGain(loudnessBoostPercent * 10)
            }
        } catch (_: Throwable) {
        }
    }

    private fun applyAllSettings() {
        applyEqualizerBands()
        setBassBoostPercent(bassBoostPercent)
        setLoudnessPercent(loudnessBoostPercent)
    }

    private fun applyEqualizerBands() {
        val eq = equalizer ?: return
        try {
            val count = eq.numberOfBands.toInt().coerceAtMost(5)
            for (b in 0 until count) {
                val clamped = bandOffsetsMb[b].coerceIn(minLevelMb.toInt(), maxLevelMb.toInt()).toShort()
                eq.setBandLevel(b.toShort(), clamped)
            }
        } catch (_: Throwable) {
        }
    }

    private fun releaseEffects() {
        try { equalizer?.release() } catch (_: Throwable) {}
        try { bassBoost?.release() } catch (_: Throwable) {}
        try { loudnessEnhancer?.release() } catch (_: Throwable) {}
        equalizer = null
        bassBoost = null
        loudnessEnhancer = null
        attachedSessionId = 0
    }

    fun release() {
        releaseEffects()
    }
}
