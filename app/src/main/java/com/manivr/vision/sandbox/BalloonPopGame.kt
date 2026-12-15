package com.manivr.vision.sandbox

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.opengl.GLES30
import android.opengl.Matrix
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import com.manivr.vision.engine.GlMesh
import com.manivr.vision.engine.GlMeshes
import com.manivr.vision.engine.GlShaders
import com.manivr.vision.engine.SpatialPanel
import com.manivr.vision.engine.SpatialRenderer
import com.manivr.vision.engine.VrPrefs
import com.manivr.vision.ui.SpatialUiStyle
import com.manivr.vision.ui.VirtualPanelHost
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.Executors
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

class BalloonPopGame(
    private val context: Context,
    private val renderer: SpatialRenderer,
    private val vrPrefs: VrPrefs,
    private val onModeChanged: (Boolean) -> Unit
) {
    private data class Balloon(
        var x: Float,
        var y: Float,
        var z: Float,
        var speedY: Float,
        var swayPhase: Float,
        var scale: Float,
        var r: Float,
        var g: Float,
        var b: Float,
        var points: Int
    )

    private data class Particle(
        var active: Boolean = false,
        var x: Float = 0f,
        var y: Float = 0f,
        var z: Float = 0f,
        var vx: Float = 0f,
        var vy: Float = 0f,
        var vz: Float = 0f,
        var life: Float = 0f,
        var r: Float = 1f,
        var g: Float = 1f,
        var b: Float = 1f
    )

    val hudPanel = SpatialPanel(
        id = HUD_PANEL_ID,
        yawDeg = 0f,
        pitchDeg = 22f,
        distanceM = 1.95f,
        widthM = 1.32f,
        heightM = 0.28f,
        curvatureDeg = 14f,
        visible = false,
        isTransparent = true
    )

    val hudHost: VirtualPanelHost
    private val mainHandler = Handler(Looper.getMainLooper())
    private val audioExecutor = Executors.newSingleThreadExecutor { r -> Thread(r, "PopSound") }
    private val lock = Any()

    @Volatile
    var isGameActive: Boolean = false
        private set

    private var roundRunning: Boolean = false
    private var score: Int = 0
    private var bestScore: Int = vrPrefs.getBalloonBestScore()
    private var timeLeftSec: Int = ROUND_DURATION_SEC
    private var gameStartMs: Long = 0L
    private var lastSpawnMs: Long = 0L
    private var baseYawDeg: Float = 0f
    private var rngSeed: Int = 17

    private val balloons = ArrayList<Balloon>(24)
    private val particles = Array(MAX_PARTICLES) { Particle() }

    private var hudStatusLabel: TextView? = null
    private var playAgainBtn: Button? = null

    // Pre-allocated GL resources (zero per-frame allocations)
    private var balloonShader: GlShaders.BlinnPhong3DShader? = null
    private var particleShader: GlShaders.ParticleShader? = null
    private var balloonMesh: GlMesh? = null
    private var stringMesh: GlMesh? = null
    private var particleVao = 0
    private var particleVbo = 0
    private val particleScratch = FloatArray(MAX_PARTICLES * 7)
    private val particleBuffer: FloatBuffer = ByteBuffer
        .allocateDirect(MAX_PARTICLES * 7 * 4)
        .order(ByteOrder.nativeOrder())
        .asFloatBuffer()
    private val modelMatrix = FloatArray(16)
    private val tempMatrix = FloatArray(16)
    private val mvpMatrix = FloatArray(16)
    private var lastFrameNs: Long = 0L
    private var lastHudTickSec: Int = -1

    private val prebuiltPopPcm: ShortArray = buildPopSoundPcm()

    init {
        renderer.addSecondaryPanel(hudPanel)
        hudHost = VirtualPanelHost(
            appContext = context,
            panel = hudPanel,
            virtualWidth = 900,
            virtualHeight = 180,
            densityDpi = 200,
            transparentBackground = true
        ) { ctx, _ -> buildHudView(ctx) }
    }

    fun attachIfReady() {
        if (hudPanel.surface != null) {
            hudHost.attach()
        }
    }

    fun initGl() {
        balloonShader = GlShaders.BlinnPhong3DShader()
        particleShader = GlShaders.ParticleShader()
        balloonMesh = GlMeshes.createBalloonMesh()
        stringMesh = GlMeshes.createBalloonStringMesh()

        val vaos = IntArray(1)
        val vbos = IntArray(1)
        GLES30.glGenVertexArrays(1, vaos, 0)
        GLES30.glGenBuffers(1, vbos, 0)
        particleVao = vaos[0]
        particleVbo = vbos[0]

        GLES30.glBindVertexArray(particleVao)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, particleVbo)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, MAX_PARTICLES * 7 * 4, null, GLES30.GL_DYNAMIC_DRAW)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, 28, 0)
        GLES30.glEnableVertexAttribArray(1)
        GLES30.glVertexAttribPointer(1, 4, GLES30.GL_FLOAT, false, 28, 12)
        GLES30.glBindVertexArray(0)
        lastFrameNs = System.nanoTime()
    }

    fun releaseGl() {
        balloonShader?.release(); balloonShader = null
        particleShader?.release(); particleShader = null
        balloonMesh?.release(); balloonMesh = null
        stringMesh?.release(); stringMesh = null
        if (particleVao != 0) GLES30.glDeleteVertexArrays(1, intArrayOf(particleVao), 0)
        if (particleVbo != 0) GLES30.glDeleteBuffers(1, intArrayOf(particleVbo), 0)
        particleVao = 0
        particleVbo = 0
    }

    fun startGame(forwardDir: FloatArray) {
        baseYawDeg = Math.toDegrees(atan2(forwardDir[0].toDouble(), -forwardDir[2].toDouble())).toFloat()
        val pitch = Math.toDegrees(kotlin.math.asin(forwardDir[1].coerceIn(-0.95f, 0.95f).toDouble())).toFloat()
        hudPanel.yawDeg = baseYawDeg
        hudPanel.pitchDeg = (pitch + 20f).coerceIn(-20f, 55f)
        hudPanel.visible = true
        attachIfReady()

        synchronized(lock) {
            isGameActive = true
            roundRunning = true
            score = 0
            bestScore = vrPrefs.getBalloonBestScore()
            timeLeftSec = ROUND_DURATION_SEC
            lastHudTickSec = -1
            gameStartMs = System.currentTimeMillis()
            lastSpawnMs = 0L
            balloons.clear()
            for (p in particles) p.active = false
            repeat(5) { spawnBalloonLocked(0f) }
        }
        lastFrameNs = System.nanoTime()
        refreshHudUi()
        onModeChanged(true)
    }

    fun stopGame() {
        synchronized(lock) {
            isGameActive = false
            roundRunning = false
            balloons.clear()
            for (p in particles) p.active = false
        }
        hudPanel.visible = false
        onModeChanged(false)
    }

    fun toggleGame(forwardDir: FloatArray): Boolean {
        if (isGameActive) stopGame() else startGame(forwardDir)
        return isGameActive
    }

    /**
     * Pop attempt via pointer ray (Pinch / Gaze+Trigger / Bluetooth / Mono touch).
     */
    fun popAtRay(rayDir: FloatArray): Boolean {
        var poppedScore = -1
        synchronized(lock) {
            if (!isGameActive || !roundRunning) return false
            var hitIdx = -1
            var bestDist = Float.MAX_VALUE
            for (i in balloons.indices) {
                val b = balloons[i]
                val r = 0.24f * b.scale
                val bb = -(rayDir[0] * b.x + rayDir[1] * b.y + rayDir[2] * b.z)
                val cc = b.x * b.x + b.y * b.y + b.z * b.z - r * r
                val disc = bb * bb - cc
                if (disc >= 0f) {
                    val t = -bb - sqrt(disc)
                    if (t > 0.1f && t < bestDist) {
                        bestDist = t
                        hitIdx = i
                    }
                }
            }
            if (hitIdx >= 0) {
                poppedScore = popBalloonAtIndexLocked(hitIdx)
            }
        }
        if (poppedScore >= 0) {
            playPopSound()
            refreshHudUi()
            return true
        }
        return false
    }

    /**
     * Pop via 3D fingertip world proximity when hand index tip touches a balloon.
     */
    fun checkFingertipProximity(fx: Float, fy: Float, fz: Float): Boolean {
        var popped = false
        synchronized(lock) {
            if (!isGameActive || !roundRunning) return false
            for (i in balloons.indices.reversed()) {
                val b = balloons[i]
                val dx = fx - b.x
                val dy = fy - b.y
                val dz = fz - b.z
                val hitR = 0.26f * b.scale
                if (dx * dx + dy * dy + dz * dz <= hitR * hitR) {
                    popBalloonAtIndexLocked(i)
                    popped = true
                    break
                }
            }
        }
        if (popped) {
            playPopSound()
            refreshHudUi()
        }
        return popped
    }

    private fun popBalloonAtIndexLocked(idx: Int): Int {
        val b = balloons.removeAt(idx)
        score += b.points
        if (score > bestScore) {
            bestScore = score
            vrPrefs.saveBalloonBestScore(bestScore)
        }
        spawnBurstParticlesLocked(b.x, b.y, b.z, b.r, b.g, b.b)
        return score
    }

    fun render(eyeViewMatrix: FloatArray, projMatrix: FloatArray, elapsedSec: Float) {
        if (!isGameActive) return
        val nowNs = System.nanoTime()
        val dt = ((nowNs - lastFrameNs) * 1e-9f).coerceIn(0f, 0.1f)
        lastFrameNs = nowNs

        // Update simulation once per frame (safe for both left & right eye passes via small dt or eye-agnostic time)
        updateSimulation(dt)

        val bShader = balloonShader ?: return
        val pShader = particleShader ?: return
        val bMesh = balloonMesh ?: return
        val sMesh = stringMesh ?: return

        synchronized(lock) {
            // 1. Render glossy 3D balloons
            GLES30.glUseProgram(bShader.program)
            GLES30.glUniform3f(bShader.uLightDir, 0.4f, 0.88f, 0.52f)
            GLES30.glUniform3f(bShader.uViewPos, 0f, 0f, 0f)
            GLES30.glUniform1f(bShader.uShininess, 56f)
            GLES30.glUniform1f(bShader.uAlpha, 1.0f)

            for (b in balloons) {
                val swayX = sin(elapsedSec * 2.2f + b.swayPhase) * 0.06f
                Matrix.setIdentityM(modelMatrix, 0)
                Matrix.translateM(modelMatrix, 0, b.x + swayX, b.y, b.z)
                Matrix.scaleM(modelMatrix, 0, b.scale, b.scale, b.scale)
                Matrix.multiplyMM(tempMatrix, 0, eyeViewMatrix, 0, modelMatrix, 0)
                Matrix.multiplyMM(mvpMatrix, 0, projMatrix, 0, tempMatrix, 0)

                GLES30.glUniformMatrix4fv(bShader.uMvpMatrix, 1, false, mvpMatrix, 0)
                GLES30.glUniformMatrix4fv(bShader.uModelMatrix, 1, false, modelMatrix, 0)
                GLES30.glUniform4f(bShader.uTint, b.r, b.g, b.b, 1f)
                bMesh.draw()
            }

            // 2. Render balloon strings & particle burst
            GLES30.glEnable(GLES30.GL_BLEND)
            GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
            GLES30.glUseProgram(pShader.program)

            // Strings
            GLES30.glUniform1i(pShader.uIsPoint, 0)
            GLES30.glLineWidth(2.5f)
            for (b in balloons) {
                val swayX = sin(elapsedSec * 2.2f + b.swayPhase) * 0.06f
                Matrix.setIdentityM(modelMatrix, 0)
                Matrix.translateM(modelMatrix, 0, b.x + swayX, b.y, b.z)
                Matrix.scaleM(modelMatrix, 0, b.scale, b.scale, b.scale)
                Matrix.multiplyMM(tempMatrix, 0, eyeViewMatrix, 0, modelMatrix, 0)
                Matrix.multiplyMM(mvpMatrix, 0, projMatrix, 0, tempMatrix, 0)
                GLES30.glUniformMatrix4fv(pShader.uMvpMatrix, 1, false, mvpMatrix, 0)
                sMesh.draw()
            }

            // Particle bursts
            var pFloats = 0
            for (p in particles) {
                if (!p.active) continue
                particleScratch[pFloats++] = p.x
                particleScratch[pFloats++] = p.y
                particleScratch[pFloats++] = p.z
                particleScratch[pFloats++] = p.r
                particleScratch[pFloats++] = p.g
                particleScratch[pFloats++] = p.b
                particleScratch[pFloats++] = p.life.coerceIn(0f, 1f)
            }
            if (pFloats > 0 && particleVao != 0 && particleVbo != 0) {
                Matrix.multiplyMM(mvpMatrix, 0, projMatrix, 0, eyeViewMatrix, 0)
                GLES30.glUniformMatrix4fv(pShader.uMvpMatrix, 1, false, mvpMatrix, 0)
                GLES30.glUniform1i(pShader.uIsPoint, 1)
                GLES30.glUniform1f(pShader.uPointSize, 22f)
                particleBuffer.clear()
                particleBuffer.put(particleScratch, 0, pFloats)
                particleBuffer.flip()
                GLES30.glBindVertexArray(particleVao)
                GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, particleVbo)
                GLES30.glBufferSubData(GLES30.GL_ARRAY_BUFFER, 0, pFloats * 4, particleBuffer)
                GLES30.glDrawArrays(GLES30.GL_POINTS, 0, pFloats / 7)
                GLES30.glBindVertexArray(0)
            }

            GLES30.glDisable(GLES30.GL_BLEND)
        }
    }

    private fun updateSimulation(dt: Float) {
        if (dt <= 0f) return
        val nowMs = System.currentTimeMillis()
        var needHudRefresh = false

        synchronized(lock) {
            if (!isGameActive) return

            if (roundRunning) {
                val elapsedMs = nowMs - gameStartMs
                val remSec = (ROUND_DURATION_SEC - (elapsedMs / 1000L).toInt()).coerceAtLeast(0)
                if (remSec != timeLeftSec) {
                    timeLeftSec = remSec
                    needHudRefresh = true
                }
                if (remSec <= 0) {
                    roundRunning = false
                    vrPrefs.saveBalloonBestScore(score)
                    bestScore = vrPrefs.getBalloonBestScore()
                    needHudRefresh = true
                } else {
                    val progress = (elapsedMs / (ROUND_DURATION_SEC * 1000f)).coerceIn(0f, 1f)
                    val spawnIntervalMs = (1250L - (progress * 870f).toLong()).coerceAtLeast(380L)
                    if (nowMs - lastSpawnMs >= spawnIntervalMs && balloons.size < 16) {
                        lastSpawnMs = nowMs
                        spawnBalloonLocked(progress)
                    }
                }
            }

            // Rise balloons
            for (i in balloons.indices.reversed()) {
                val b = balloons[i]
                b.y += b.speedY * dt
                if (b.y > 1.75f) {
                    balloons.removeAt(i)
                }
            }

            // Update burst particles
            for (p in particles) {
                if (!p.active) continue
                p.life -= dt * 1.45f
                if (p.life <= 0f) {
                    p.active = false
                    continue
                }
                p.vy -= 1.6f * dt
                p.x += p.vx * dt
                p.y += p.vy * dt
                p.z += p.vz * dt
            }
        }

        if (needHudRefresh) {
            refreshHudUi()
        }
    }

    private fun nextRand(): Float {
        rngSeed = (rngSeed * 1103515245 + 12345) and 0x7fffffff
        return (rngSeed % 10000) / 10000f
    }

    private fun spawnBalloonLocked(roundProgress: Float) {
        // 140-deg front arc (-70..+70 deg around baseYawDeg)
        val yawOff = (nextRand() - 0.5f) * 140f
        val yawRad = Math.toRadians((baseYawDeg + yawOff).toDouble())
        val dist = 1.65f + nextRand() * 1.15f
        val x = (sin(yawRad) * dist).toFloat()
        val z = (-cos(yawRad) * dist).toFloat()
        val y = -0.95f - nextRand() * 0.25f

        val palette = BALLOON_COLORS[(nextRand() * BALLOON_COLORS.size).toInt().coerceIn(0, BALLOON_COLORS.lastIndex)]
        val isBonus = nextRand() > 0.78f
        val speed = (0.34f + nextRand() * 0.28f + roundProgress * 0.22f) * if (isBonus) 1.25f else 1.0f
        val scale = if (isBonus) 0.85f else (0.95f + nextRand() * 0.25f)

        balloons.add(
            Balloon(
                x = x, y = y, z = z,
                speedY = speed,
                swayPhase = nextRand() * 6.28f,
                scale = scale,
                r = palette[0], g = palette[1], b = palette[2],
                points = if (isBonus) 20 else 10
            )
        )
    }

    private fun spawnBurstParticlesLocked(x: Float, y: Float, z: Float, r: Float, g: Float, b: Float) {
        var spawned = 0
        for (p in particles) {
            if (p.active) continue
            val theta = nextRand() * 2f * PI.toFloat()
            val phi = (nextRand() - 0.5f) * PI.toFloat()
            val spd = 0.8f + nextRand() * 1.3f
            p.active = true
            p.x = x; p.y = y; p.z = z
            p.vx = cos(phi) * cos(theta) * spd
            p.vy = sin(phi) * spd + 0.45f
            p.vz = cos(phi) * sin(theta) * spd
            p.life = 1.0f
            p.r = r; p.g = g; p.b = b
            spawned++
            if (spawned >= 22) break
        }
    }

    private fun buildHudView(ctx: Context): View {
        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            background = SpatialUiStyle.glassPanelDrawable(
                fillColor = Color.argb(232, 12, 18, 32),
                strokeColor = Color.argb(165, 94, 224, 255),
                radiusPx = 22f
            )
            setPadding(20, 12, 20, 12)
        }

        val lbl = TextView(ctx).apply {
            text = "Score: 0  •  Best: $bestScore  •  60s"
            textSize = 22f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        hudStatusLabel = lbl
        root.addView(lbl)

        val againBtn = SpatialUiStyle.pillButton(ctx, "Play Again", accent = true) {
            val fwd = FloatArray(3)
            renderer.orientationTracker.getForwardRay(fwd)
            startGame(fwd)
        }.apply {
            visibility = View.GONE
        }
        playAgainBtn = againBtn
        root.addView(againBtn)

        root.addView(SpatialUiStyle.pillButton(ctx, "Exit") {
            stopGame()
        })

        return root
    }

    private fun refreshHudUi() {
        mainHandler.post {
            val s = score
            val b = bestScore
            val t = timeLeftSec
            val running = roundRunning
            hudStatusLabel?.text = if (running) {
                "Score: $s  •  Best: $b  •  ${t}s"
            } else {
                "Time Up!  Score: $s  •  Best: $b"
            }
            playAgainBtn?.visibility = if (running) View.GONE else View.VISIBLE
        }
    }

    private fun playPopSound() {
        audioExecutor.execute {
            runCatching {
                val track = AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_GAME)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                            .build()
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(44100)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build()
                    )
                    .setBufferSizeInBytes(prebuiltPopPcm.size * 2)
                    .setTransferMode(AudioTrack.MODE_STATIC)
                    .build()
                track.write(prebuiltPopPcm, 0, prebuiltPopPcm.size)
                track.play()
                Thread.sleep(95L)
                track.stop()
                track.release()
            }
        }
    }

    private fun buildPopSoundPcm(): ShortArray {
        val sr = 44100
        val count = (sr * 75) / 1000
        val pcm = ShortArray(count)
        for (i in 0 until count) {
            val t = i.toDouble() / count
            val freq = 720.0 * (1.0 - 0.72 * t)
            val env = (1.0 - t) * (1.0 - t)
            val sample = sin(2.0 * PI * freq * i / sr) * env * 0.75
            pcm[i] = (sample * Short.MAX_VALUE).toInt().coerceIn(-32767, 32767).toShort()
        }
        return pcm
    }

    fun release() {
        audioExecutor.shutdown()
        hudHost.release()
    }

    companion object {
        const val HUD_PANEL_ID = "balloon_game_hud"
        private const val ROUND_DURATION_SEC = 60
        private const val MAX_PARTICLES = 180
        private val BALLOON_COLORS = arrayOf(
            floatArrayOf(0.98f, 0.28f, 0.44f), // Coral Red
            floatArrayOf(0.28f, 0.88f, 1.00f), // Electric Cyan
            floatArrayOf(1.00f, 0.82f, 0.24f), // Sunny Gold
            floatArrayOf(0.45f, 0.98f, 0.48f), // Neon Lime
            floatArrayOf(0.95f, 0.34f, 0.92f)  // Vivid Magenta
        )
    }
}
