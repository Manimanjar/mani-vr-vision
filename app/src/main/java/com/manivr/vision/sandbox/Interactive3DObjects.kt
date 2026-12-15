package com.manivr.vision.sandbox

import android.opengl.GLES30
import android.opengl.Matrix
import com.manivr.vision.engine.GlMesh
import com.manivr.vision.engine.GlMeshes
import com.manivr.vision.engine.GlShaders
import com.manivr.vision.engine.VrPrefs
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

class Interactive3DObjects(private val vrPrefs: VrPrefs) {

    enum class ObjectType(val displayName: String) {
        PLANET("Planet"),
        ROCKET("Rocket"),
        TORUS_KNOT("Torus Knot"),
        CRYSTAL("Crystal"),
        DONUT("Donut")
    }

    private data class SpawnedObject(
        val id: Int,
        val type: ObjectType,
        var x: Float,
        var y: Float,
        var z: Float,
        var rotX: Float,
        var rotY: Float,
        var scale: Float,
        var lastManualInteractMs: Long
    )

    private val lock = Any()
    private val objects = ArrayList<SpawnedObject>()
    private var nextTypeOrdinal = 0
    private var nextId = 1
    private var activeRotateId = -1
    private var lastSelectedId = -1

    // Pre-allocated GL resources & matrices (zero per-frame allocations)
    private var shader: GlShaders.BlinnPhong3DShader? = null
    private var planetMesh: GlMesh? = null
    private var planetMoonMesh: GlMesh? = null
    private var rocketBodyMesh: GlMesh? = null
    private var rocketFlameMesh: GlMesh? = null
    private var torusKnotMesh: GlMesh? = null
    private var crystalMesh: GlMesh? = null
    private var donutMesh: GlMesh? = null

    private val modelMatrix = FloatArray(16)
    private val subModelMatrix = FloatArray(16)
    private val tempMatrix = FloatArray(16)
    private val mvpMatrix = FloatArray(16)
    private var lastFrameNs: Long = 0L

    init {
        restoreFromPrefs()
    }

    fun initGl() {
        shader = GlShaders.BlinnPhong3DShader()
        planetMesh = GlMeshes.createPlanetBodyAndRingMesh()
        planetMoonMesh = GlMeshes.createPlanetMoonMesh()
        rocketBodyMesh = GlMeshes.createRocketBodyMesh()
        rocketFlameMesh = GlMeshes.createRocketFlameMesh()
        torusKnotMesh = GlMeshes.createTorusKnotMesh()
        crystalMesh = GlMeshes.createCrystalMesh()
        donutMesh = GlMeshes.createDonutMesh()
        lastFrameNs = System.nanoTime()
    }

    fun releaseGl() {
        shader?.release(); shader = null
        planetMesh?.release(); planetMesh = null
        planetMoonMesh?.release(); planetMoonMesh = null
        rocketBodyMesh?.release(); rocketBodyMesh = null
        rocketFlameMesh?.release(); rocketFlameMesh = null
        torusKnotMesh?.release(); torusKnotMesh = null
        crystalMesh?.release(); crystalMesh = null
        donutMesh?.release(); donutMesh = null
    }

    fun hasObjects(): Boolean = synchronized(lock) { objects.isNotEmpty() }

    fun spawnNextInFront(forwardDir: FloatArray): ObjectType {
        val type = ObjectType.entries[nextTypeOrdinal % ObjectType.entries.size]
        nextTypeOrdinal++

        val baseYaw = Math.toDegrees(atan2(forwardDir[0].toDouble(), -forwardDir[2].toDouble())).toFloat()
        val countOffset = synchronized(lock) {
            if (objects.size >= MAX_OBJECTS) objects.removeAt(0)
            ((objects.size % 3) - 1) * 16f
        }
        val yawRad = Math.toRadians((baseYaw + countOffset).toDouble())
        val dist = 1.95f
        val x = (sin(yawRad) * dist).toFloat()
        val y = (forwardDir[1] * dist + 0.08f).coerceIn(-0.8f, 1.0f)
        val z = (-cos(yawRad) * dist).toFloat()

        synchronized(lock) {
            val id = nextId++
            objects.add(
                SpawnedObject(
                    id = id,
                    type = type,
                    x = x,
                    y = y,
                    z = z,
                    rotX = 10f,
                    rotY = 0f,
                    scale = 1.0f,
                    lastManualInteractMs = 0L
                )
            )
            lastSelectedId = id
        }
        saveToPrefs()
        return type
    }

    fun clearAll() {
        synchronized(lock) {
            objects.clear()
            activeRotateId = -1
            lastSelectedId = -1
        }
        vrPrefs.clear3DObjectsJson()
    }

    fun bringAllHere(forwardDir: FloatArray) {
        synchronized(lock) {
            if (objects.isEmpty()) return
            val baseYaw = Math.toDegrees(atan2(forwardDir[0].toDouble(), -forwardDir[2].toDouble())).toFloat()
            val count = objects.size
            val step = 22f
            objects.forEachIndexed { idx, obj ->
                val off = (idx - (count - 1) * 0.5f) * step
                val rad = Math.toRadians((baseYaw + off).toDouble())
                val dist = 1.95f
                obj.x = (sin(rad) * dist).toFloat()
                obj.y = (forwardDir[1] * dist + 0.05f).coerceIn(-0.8f, 1.0f)
                obj.z = (-cos(rad) * dist).toFloat()
            }
        }
        saveToPrefs()
    }

    fun hitTestRay(rayDir: FloatArray): Boolean = findHitId(rayDir) >= 0

    private fun findHitId(rayDir: FloatArray): Int {
        synchronized(lock) {
            var bestId = -1
            var bestDist = Float.MAX_VALUE
            for (o in objects) {
                val r = 0.34f * o.scale
                val b = -(rayDir[0] * o.x + rayDir[1] * o.y + rayDir[2] * o.z)
                val c = o.x * o.x + o.y * o.y + o.z * o.z - r * r
                val disc = b * b - c
                if (disc >= 0f) {
                    val t = -b - sqrt(disc)
                    if (t > 0.1f && t < bestDist) {
                        bestDist = t
                        bestId = o.id
                    }
                }
            }
            return bestId
        }
    }

    fun startManualRotate(rayDir: FloatArray): Boolean {
        val hit = findHitId(rayDir)
        if (hit < 0) return false
        synchronized(lock) {
            activeRotateId = hit
            lastSelectedId = hit
            objects.firstOrNull { it.id == hit }?.lastManualInteractMs = System.currentTimeMillis()
        }
        return true
    }

    fun dragManualRotate(deltaYawDeg: Float, deltaPitchDeg: Float) {
        synchronized(lock) {
            val obj = objects.firstOrNull { it.id == activeRotateId } ?: return
            obj.rotY += deltaYawDeg * 2.2f
            obj.rotX = (obj.rotX - deltaPitchDeg * 2.2f).coerceIn(-85f, 85f)
            obj.lastManualInteractMs = System.currentTimeMillis()
        }
    }

    fun endManualRotate() {
        val changed: Boolean
        synchronized(lock) {
            changed = activeRotateId >= 0
            objects.firstOrNull { it.id == activeRotateId }?.lastManualInteractMs = System.currentTimeMillis()
            activeRotateId = -1
        }
        if (changed) saveToPrefs()
    }

    fun scaleActiveBy(delta: Float): Boolean {
        var scaled = false
        synchronized(lock) {
            val obj = objects.firstOrNull { it.id == lastSelectedId } ?: objects.lastOrNull() ?: return false
            obj.scale = (obj.scale + delta).coerceIn(0.3f, 3.5f)
            scaled = true
        }
        if (scaled) saveToPrefs()
        return scaled
    }

    fun render(eyeViewMatrix: FloatArray, projMatrix: FloatArray, elapsedSec: Float) {
        val s = shader ?: return
        val nowNs = System.nanoTime()
        val dt = ((nowNs - lastFrameNs) * 1e-9f).coerceIn(0f, 0.1f)
        lastFrameNs = nowNs
        val nowMs = System.currentTimeMillis()

        synchronized(lock) {
            if (objects.isEmpty()) return

            GLES30.glUseProgram(s.program)
            GLES30.glUniform3f(s.uLightDir, 0.45f, 0.85f, 0.55f)
            GLES30.glUniform3f(s.uViewPos, 0f, 0f, 0f)
            GLES30.glUniform4f(s.uTint, 1f, 1f, 1f, 1f)

            // Pass 1: Opaque objects
            for (o in objects) {
                if (o.id != activeRotateId && nowMs - o.lastManualInteractMs >= RESUME_SPIN_DELAY_MS) {
                    o.rotY = (o.rotY + dt * 28f) % 360f
                }
                if (o.type == ObjectType.CRYSTAL) continue
                drawSingleObject(s, o, eyeViewMatrix, projMatrix, elapsedSec)
            }

            // Pass 2: Translucent Crystal
            val hasCrystal = objects.any { it.type == ObjectType.CRYSTAL }
            if (hasCrystal) {
                GLES30.glEnable(GLES30.GL_BLEND)
                GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
                GLES30.glDepthMask(false)
                for (o in objects) {
                    if (o.type == ObjectType.CRYSTAL) {
                        drawSingleObject(s, o, eyeViewMatrix, projMatrix, elapsedSec)
                    }
                }
                GLES30.glDepthMask(true)
                GLES30.glDisable(GLES30.GL_BLEND)
            }
        }
    }

    private fun drawSingleObject(
        s: GlShaders.BlinnPhong3DShader,
        o: SpawnedObject,
        eyeViewMatrix: FloatArray,
        projMatrix: FloatArray,
        elapsedSec: Float
    ) {
        val mesh = when (o.type) {
            ObjectType.PLANET -> planetMesh
            ObjectType.ROCKET -> rocketBodyMesh
            ObjectType.TORUS_KNOT -> torusKnotMesh
            ObjectType.CRYSTAL -> crystalMesh
            ObjectType.DONUT -> donutMesh
        } ?: return

        Matrix.setIdentityM(modelMatrix, 0)
        Matrix.translateM(modelMatrix, 0, o.x, o.y, o.z)
        Matrix.rotateM(modelMatrix, 0, o.rotY, 0f, 1f, 0f)
        Matrix.rotateM(modelMatrix, 0, o.rotX, 1f, 0f, 0f)
        Matrix.scaleM(modelMatrix, 0, o.scale, o.scale, o.scale)

        Matrix.multiplyMM(tempMatrix, 0, eyeViewMatrix, 0, modelMatrix, 0)
        Matrix.multiplyMM(mvpMatrix, 0, projMatrix, 0, tempMatrix, 0)

        GLES30.glUniformMatrix4fv(s.uMvpMatrix, 1, false, mvpMatrix, 0)
        GLES30.glUniformMatrix4fv(s.uModelMatrix, 1, false, modelMatrix, 0)
        GLES30.glUniform1f(s.uShininess, if (o.type == ObjectType.TORUS_KNOT || o.type == ObjectType.CRYSTAL) 64f else 28f)
        GLES30.glUniform1f(s.uAlpha, if (o.type == ObjectType.CRYSTAL) 0.78f else 1.0f)
        mesh.draw()

        // Sub-parts: Planet's orbiting Moon & Rocket's animated exhaust flame
        if (o.type == ObjectType.PLANET && planetMoonMesh != null) {
            val orbitAngle = elapsedSec * 1.45f
            val orbitR = 0.49f
            Matrix.setIdentityM(subModelMatrix, 0)
            Matrix.translateM(subModelMatrix, 0, o.x, o.y, o.z)
            Matrix.rotateM(subModelMatrix, 0, 22f, 1f, 0f, 0.3f)
            Matrix.scaleM(subModelMatrix, 0, o.scale, o.scale, o.scale)
            Matrix.translateM(subModelMatrix, 0, cos(orbitAngle) * orbitR, 0f, sin(orbitAngle) * orbitR)
            Matrix.multiplyMM(tempMatrix, 0, eyeViewMatrix, 0, subModelMatrix, 0)
            Matrix.multiplyMM(mvpMatrix, 0, projMatrix, 0, tempMatrix, 0)
            GLES30.glUniformMatrix4fv(s.uMvpMatrix, 1, false, mvpMatrix, 0)
            GLES30.glUniformMatrix4fv(s.uModelMatrix, 1, false, subModelMatrix, 0)
            GLES30.glUniform1f(s.uShininess, 14f)
            GLES30.glUniform1f(s.uAlpha, 1.0f)
            planetMoonMesh!!.draw()
        } else if (o.type == ObjectType.ROCKET && rocketFlameMesh != null) {
            val pulse = 0.85f + 0.38f * sin(elapsedSec * 24f)
            System.arraycopy(modelMatrix, 0, subModelMatrix, 0, 16)
            Matrix.translateM(subModelMatrix, 0, 0f, -0.18f, 0f)
            Matrix.scaleM(subModelMatrix, 0, 1f, pulse, 1f)
            Matrix.multiplyMM(tempMatrix, 0, eyeViewMatrix, 0, subModelMatrix, 0)
            Matrix.multiplyMM(mvpMatrix, 0, projMatrix, 0, tempMatrix, 0)
            GLES30.glUniformMatrix4fv(s.uMvpMatrix, 1, false, mvpMatrix, 0)
            GLES30.glUniformMatrix4fv(s.uModelMatrix, 1, false, subModelMatrix, 0)
            GLES30.glUniform1f(s.uShininess, 8f)
            GLES30.glUniform1f(s.uAlpha, 0.95f)
            rocketFlameMesh!!.draw()
        }
    }

    private fun saveToPrefs() {
        val arr = JSONArray()
        synchronized(lock) {
            for (o in objects) {
                arr.put(
                    JSONObject().apply {
                        put("type", o.type.name)
                        put("x", o.x.toDouble())
                        put("y", o.y.toDouble())
                        put("z", o.z.toDouble())
                        put("rx", o.rotX.toDouble())
                        put("ry", o.rotY.toDouble())
                        put("s", o.scale.toDouble())
                    }
                )
            }
        }
        vrPrefs.save3DObjectsJson(arr.toString())
    }

    private fun restoreFromPrefs() {
        val raw = vrPrefs.load3DObjectsJson() ?: return
        runCatching {
            val arr = JSONArray(raw)
            synchronized(lock) {
                objects.clear()
                for (i in 0 until arr.length()) {
                    val obj = arr.getJSONObject(i)
                    val type = runCatching { ObjectType.valueOf(obj.getString("type")) }
                        .getOrNull() ?: continue
                    objects.add(
                        SpawnedObject(
                            id = nextId++,
                            type = type,
                            x = obj.getDouble("x").toFloat(),
                            y = obj.getDouble("y").toFloat(),
                            z = obj.getDouble("z").toFloat(),
                            rotX = obj.getDouble("rx").toFloat(),
                            rotY = obj.getDouble("ry").toFloat(),
                            scale = obj.getDouble("s").toFloat().coerceIn(0.3f, 3.5f),
                            lastManualInteractMs = 0L
                        )
                    )
                }
                lastSelectedId = objects.lastOrNull()?.id ?: -1
            }
        }
    }

    companion object {
        private const val MAX_OBJECTS = 10
        private const val RESUME_SPIN_DELAY_MS = 2500L
    }
}
