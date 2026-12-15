package com.manivr.vision.input

import kotlin.math.PI
import kotlin.math.abs

class OneEuroFilter(
    private val minCutoff: Float = 1.2f,
    private val beta: Float = 0.08f,
    private val dCutoff: Float = 1.0f
) {
    private var xPrev: Float = 0f
    private var dxPrev: Float = 0f
    private var tPrevNs: Long = 0L
    private var initialized: Boolean = false

    fun reset() {
        initialized = false
        xPrev = 0f
        dxPrev = 0f
        tPrevNs = 0L
    }

    fun filter(
        value: Float,
        timestampNs: Long = System.nanoTime(),
        minCutoffOverride: Float = -1f,
        betaOverride: Float = -1f
    ): Float {
        if (!initialized) {
            initialized = true
            xPrev = value
            dxPrev = 0f
            tPrevNs = timestampNs
            return value
        }

        val dt = ((timestampNs - tPrevNs) * 1e-9f).coerceIn(1e-4f, 0.25f)
        tPrevNs = timestampNs

        val dx = (value - xPrev) / dt
        val aD = smoothingFactor(dt, dCutoff)
        val dxHat = exponentialSmoothing(aD, dx, dxPrev)
        dxPrev = dxHat

        val baseMinCutoff = if (minCutoffOverride >= 0f) minCutoffOverride else minCutoff
        val activeBeta = if (betaOverride >= 0f) betaOverride else beta

        // Velocity-adaptive cutoff: extra jitter suppression when near-still, faster response on quick motion
        val speed = abs(dxHat)
        val adaptiveCutoff = if (betaOverride in 0f..0.02f) {
            baseMinCutoff + activeBeta * speed
        } else {
            val stillnessBlend = (speed / 0.12f).coerceIn(0f, 1f)
            val lowJitterMin = baseMinCutoff * (0.58f + 0.42f * stillnessBlend)
            lowJitterMin + activeBeta * speed * (1f + 0.35f * stillnessBlend)
        }

        val a = smoothingFactor(dt, adaptiveCutoff)
        val xHat = exponentialSmoothing(a, value, xPrev)
        xPrev = xHat
        return xHat
    }

    private fun smoothingFactor(dt: Float, cutoff: Float): Float {
        val r = 2f * PI.toFloat() * cutoff * dt
        return r / (r + 1f)
    }

    private fun exponentialSmoothing(alpha: Float, x: Float, xPrev: Float): Float =
        alpha * x + (1f - alpha) * xPrev
}

class OneEuroFilter2D(
    minCutoff: Float = 1.2f,
    beta: Float = 0.08f,
    dCutoff: Float = 1.0f
) {
    private val fx = OneEuroFilter(minCutoff, beta, dCutoff)
    private val fy = OneEuroFilter(minCutoff, beta, dCutoff)

    fun reset() {
        fx.reset()
        fy.reset()
    }

    fun filter(
        x: Float,
        y: Float,
        timestampNs: Long,
        out: FloatArray,
        minCutoffOverride: Float = -1f,
        betaOverride: Float = -1f
    ) {
        out[0] = fx.filter(x, timestampNs, minCutoffOverride, betaOverride)
        out[1] = fy.filter(y, timestampNs, minCutoffOverride, betaOverride)
    }
}

class OneEuroFilter3D(
    minCutoff: Float = 1.2f,
    beta: Float = 0.08f,
    dCutoff: Float = 1.0f
) {
    private val fx = OneEuroFilter(minCutoff, beta, dCutoff)
    private val fy = OneEuroFilter(minCutoff, beta, dCutoff)
    private val fz = OneEuroFilter(minCutoff, beta, dCutoff)

    fun reset() {
        fx.reset()
        fy.reset()
        fz.reset()
    }

    fun filter(
        x: Float,
        y: Float,
        z: Float,
        timestampNs: Long,
        out: FloatArray,
        minCutoffOverride: Float = -1f,
        betaOverride: Float = -1f
    ) {
        out[0] = fx.filter(x, timestampNs, minCutoffOverride, betaOverride)
        out[1] = fy.filter(y, timestampNs, minCutoffOverride, betaOverride)
        out[2] = fz.filter(z, timestampNs, minCutoffOverride, betaOverride)
    }
}
