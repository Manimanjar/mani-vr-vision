package com.manivr.vision.engine

import android.opengl.GLES30
import android.opengl.Matrix
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Interactive 3D OpenGL toys:
 * - Air Draw: 3D spatial neon strokes
 * - 3D Objects: Floating holographic geometry (Cube, Pyramid, Diamond) that can be grabbed/re-centered
 * - Pop Game: Floating target orbs you pop by pointing + pinching/clicking
 */
class SpatialSandboxManager {

    private data class SpatialObject3D(
        val id: Int,
        var x: Float,
        var y: Float,
        var z: Float,
        var radius: Float,
        var r: Float,
        var g: Float,
        var b: Float,
        var speed: Float,
        val shape: Int // 0 = diamond/octahedron, 1 = cube, 2 = pyramid
    )

    private data class PopOrb(
        var x: Float,
        var y: Float,
        var z: Float,
        var radius: Float,
        var phase: Float,
        var r: Float,
        var g: Float,
        var b: Float
    )

    private val lock = Any()

    @Volatile
    var airDrawEnabled: Boolean = false
        private set

    @Volatile
    var objectsVisible: Boolean = false
        private set

    @Volatile
    var popGameActive: Boolean = false
        private set

    var popScore: Int = 0
        private set

    private val strokes = ArrayList<FloatArray>()
    private var currentStrokePoints = ArrayList<Float>()
    private var isDrawingStroke = false
    private var grabbedObjectId: Int = -1

    private val objects = ArrayList<SpatialObject3D>()
    private val popOrbs = ArrayList<PopOrb>()
    private var orbSeed = 1

    // GL resources (GL thread only)
    private var toyShader: GlShaders.SpatialToyShader? = null
    private var lineVao = 0
    private var lineVbo = 0
    private var octMesh: GlMesh? = null
    private var cubeMesh: GlMesh? = null
    private var pyrMesh: GlMesh? = null
    private val lineVertArray = FloatArray(MAX_STROKE_FLOATS)
    private val lineBuffer: FloatBuffer = ByteBuffer
        .allocateDirect(MAX_STROKE_FLOATS * 4)
        .order(ByteOrder.nativeOrder())
        .asFloatBuffer()
    private val objModelMatrix = FloatArray(16)
    private val objTempMatrix = FloatArray(16)
    private val objMvpMatrix = FloatArray(16)

    fun initGl() {
        toyShader = GlShaders.SpatialToyShader()
        val vaos = IntArray(1)
        val vbos = IntArray(1)
        GLES30.glGenVertexArrays(1, vaos, 0)
        GLES30.glGenBuffers(1, vbos, 0)
        lineVao = vaos[0]
        lineVbo = vbos[0]
        GLES30.glBindVertexArray(lineVao)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, lineVbo)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, MAX_STROKE_FLOATS * 4, null, GLES30.GL_DYNAMIC_DRAW)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, 12, 0)
        GLES30.glBindVertexArray(0)

        octMesh = buildOctahedronWireMesh()
        cubeMesh = buildCubeWireMesh()
        pyrMesh = buildPyramidWireMesh()
    }

    fun releaseGl() {
        toyShader?.release(); toyShader = null
        octMesh?.release(); octMesh = null
        cubeMesh?.release(); cubeMesh = null
        pyrMesh?.release(); pyrMesh = null
        if (lineVao != 0) GLES30.glDeleteVertexArrays(1, intArrayOf(lineVao), 0)
        if (lineVbo != 0) GLES30.glDeleteBuffers(1, intArrayOf(lineVbo), 0)
        lineVao = 0
        lineVbo = 0
    }

    fun toggleAirDraw(): Boolean {
        synchronized(lock) {
            airDrawEnabled = !airDrawEnabled
            if (!airDrawEnabled) {
                isDrawingStroke = false
                currentStrokePoints.clear()
                strokes.clear()
            }
            return airDrawEnabled
        }
    }

    fun toggle3DObjects(forwardDir: FloatArray): Boolean {
        synchronized(lock) {
            objectsVisible = !objectsVisible
            if (objectsVisible && objects.isEmpty()) {
                spawnDefaultObjects(forwardDir)
            } else if (!objectsVisible) {
                grabbedObjectId = -1
            }
            return objectsVisible
        }
    }

    fun togglePopGame(forwardDir: FloatArray): Boolean {
        synchronized(lock) {
            popGameActive = !popGameActive
            if (popGameActive) {
                popScore = 0
                popOrbs.clear()
                repeat(5) { spawnPopOrb(forwardDir) }
            } else {
                popOrbs.clear()
            }
            return popGameActive
        }
    }

    fun recenterAllObjects(forwardDir: FloatArray) {
        synchronized(lock) {
            if (objectsVisible) {
                spawnDefaultObjects(forwardDir)
            }
            if (popGameActive) {
                popOrbs.clear()
                repeat(5) { spawnPopOrb(forwardDir) }
            }
        }
    }

    fun resetAll() {
        synchronized(lock) {
            airDrawEnabled = false
            isDrawingStroke = false
            currentStrokePoints.clear()
            strokes.clear()
            objectsVisible = false
            objects.clear()
            grabbedObjectId = -1
            popGameActive = false
            popOrbs.clear()
            popScore = 0
        }
    }

    /**
     * Handles empty-space pointer interactions for Air Draw, Pop Game, and 3D Objects.
     * Returns a status message if an event occurred (e.g., orb popped), else null.
     */
    fun onPointerInteraction(
        rayDir: FloatArray,
        isDown: Boolean,
        isPressed: Boolean,
        isUp: Boolean
    ): String? {
        synchronized(lock) {
            // 1. Pop Game hit check on press
            if (popGameActive && isDown) {
                var hitIdx = -1
                var bestDist = Float.MAX_VALUE
                for (i in popOrbs.indices) {
                    val o = popOrbs[i]
                    val dist = raySphereHitDist(rayDir, o.x, o.y, o.z, o.radius * 1.35f)
                    if (dist > 0f && dist < bestDist) {
                        bestDist = dist
                        hitIdx = i
                    }
                }
                if (hitIdx >= 0) {
                    popOrbs.removeAt(hitIdx)
                    popScore += 10
                    spawnPopOrb(rayDir)
                    return "Pop! Score: $popScore"
                }
            }

            // 2. 3D Object grab / move
            if (objectsVisible) {
                if (isDown) {
                    for (o in objects) {
                        if (raySphereHitDist(rayDir, o.x, o.y, o.z, o.radius * 1.35f) > 0f) {
                            grabbedObjectId = o.id
                            break
                        }
                    }
                } else if (isPressed && grabbedObjectId >= 0) {
                    val obj = objects.firstOrNull { it.id == grabbedObjectId }
                    if (obj != null) {
                        val dist = sqrt(obj.x * obj.x + obj.y * obj.y + obj.z * obj.z).coerceIn(1.2f, 3.2f)
                        obj.x = rayDir[0] * dist
                        obj.y = rayDir[1] * dist
                        obj.z = rayDir[2] * dist
                    }
                } else if (isUp) {
                    grabbedObjectId = -1
                }
            }

            // 3. Air Draw stroke append
            if (airDrawEnabled) {
                val depth = 1.45f
                val px = rayDir[0] * depth
                val py = rayDir[1] * depth
                val pz = rayDir[2] * depth
                if (isDown) {
                    isDrawingStroke = true
                    currentStrokePoints.clear()
                    currentStrokePoints.add(px)
                    currentStrokePoints.add(py)
                    currentStrokePoints.add(pz)
                } else if (isPressed && isDrawingStroke) {
                    val n = currentStrokePoints.size
                    if (n >= 3) {
                        val dx = px - currentStrokePoints[n - 3]
                        val dy = py - currentStrokePoints[n - 2]
                        val dz = pz - currentStrokePoints[n - 1]
                        if (dx * dx + dy * dy + dz * dz >= 0.0004f && n + 3 <= MAX_STROKE_FLOATS) {
                            currentStrokePoints.add(px)
                            currentStrokePoints.add(py)
                            currentStrokePoints.add(pz)
                        }
                    }
                } else if (isUp && isDrawingStroke) {
                    isDrawingStroke = false
                    if (currentStrokePoints.size >= 6) {
                        if (strokes.size >= 24) strokes.removeAt(0)
                        strokes.add(currentStrokePoints.toFloatArray())
                    }
                    currentStrokePoints.clear()
                }
            }
            return null
        }
    }

    fun render(eyeViewMatrix: FloatArray, projMatrix: FloatArray, elapsedSec: Float) {
        val shader = toyShader ?: return
        if (!airDrawEnabled && !objectsVisible && !popGameActive) return

        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        GLES30.glUseProgram(shader.program)
        GLES30.glUniform1f(shader.uTime, elapsedSec)

        // Draw Air Draw strokes
        if (airDrawEnabled) {
            drawStrokes(shader, eyeViewMatrix, projMatrix)
        }

        // Draw 3D Objects
        if (objectsVisible) {
            synchronized(lock) {
                for (o in objects) {
                    val mesh = when (o.shape) {
                        1 -> cubeMesh
                        2 -> pyrMesh
                        else -> octMesh
                    } ?: continue
                    Matrix.setIdentityM(objModelMatrix, 0)
                    Matrix.translateM(objModelMatrix, 0, o.x, o.y, o.z)
                    Matrix.rotateM(objModelMatrix, 0, elapsedSec * 38f * o.speed, 0.35f, 1f, 0.2f)
                    Matrix.scaleM(objModelMatrix, 0, o.radius, o.radius, o.radius)
                    Matrix.multiplyMM(objTempMatrix, 0, eyeViewMatrix, 0, objModelMatrix, 0)
                    Matrix.multiplyMM(objMvpMatrix, 0, projMatrix, 0, objTempMatrix, 0)
                    GLES30.glUniformMatrix4fv(shader.uMvpMatrix, 1, false, objMvpMatrix, 0)
                    GLES30.glUniform4f(shader.uColor, o.r, o.g, o.b, 0.92f)
                    GLES30.glLineWidth(4f)
                    mesh.draw()
                }
            }
        }

        // Draw Pop Game orbs
        if (popGameActive) {
            val mesh = octMesh
            if (mesh != null) {
                synchronized(lock) {
                    for (orb in popOrbs) {
                        val bobY = sin(elapsedSec * 2.4f + orb.phase) * 0.08f
                        Matrix.setIdentityM(objModelMatrix, 0)
                        Matrix.translateM(objModelMatrix, 0, orb.x, orb.y + bobY, orb.z)
                        Matrix.rotateM(objModelMatrix, 0, elapsedSec * 55f, 0f, 1f, 0.4f)
                        Matrix.scaleM(objModelMatrix, 0, orb.radius, orb.radius, orb.radius)
                        Matrix.multiplyMM(objTempMatrix, 0, eyeViewMatrix, 0, objModelMatrix, 0)
                        Matrix.multiplyMM(objMvpMatrix, 0, projMatrix, 0, objTempMatrix, 0)
                        GLES30.glUniformMatrix4fv(shader.uMvpMatrix, 1, false, objMvpMatrix, 0)
                        GLES30.glUniform4f(shader.uColor, orb.r, orb.g, orb.b, 0.95f)
                        GLES30.glLineWidth(5f)
                        mesh.draw()
                    }
                }
            }
        }

        GLES30.glDisable(GLES30.GL_BLEND)
    }

    private fun drawStrokes(
        shader: GlShaders.SpatialToyShader,
        eyeViewMatrix: FloatArray,
        projMatrix: FloatArray
    ) {
        if (lineVao == 0 || lineVbo == 0) return
        Matrix.multiplyMM(objMvpMatrix, 0, projMatrix, 0, eyeViewMatrix, 0)
        GLES30.glUniformMatrix4fv(shader.uMvpMatrix, 1, false, objMvpMatrix, 0)
        GLES30.glLineWidth(6f)
        GLES30.glBindVertexArray(lineVao)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, lineVbo)

        synchronized(lock) {
            val palette = arrayOf(
                floatArrayOf(0.25f, 0.92f, 1.0f),
                floatArrayOf(1.0f, 0.35f, 0.85f),
                floatArrayOf(0.45f, 1.0f, 0.52f),
                floatArrayOf(1.0f, 0.82f, 0.25f)
            )
            strokes.forEachIndexed { idx, pts ->
                val count = minOf(pts.size, MAX_STROKE_FLOATS) / 3
                if (count >= 2) {
                    val col = palette[idx % palette.size]
                    GLES30.glUniform4f(shader.uColor, col[0], col[1], col[2], 0.95f)
                    lineBuffer.clear()
                    lineBuffer.put(pts, 0, count * 3)
                    lineBuffer.flip()
                    GLES30.glBufferSubData(GLES30.GL_ARRAY_BUFFER, 0, count * 12, lineBuffer)
                    GLES30.glDrawArrays(GLES30.GL_LINE_STRIP, 0, count)
                }
            }
            val curCount = minOf(currentStrokePoints.size, MAX_STROKE_FLOATS) / 3
            if (curCount >= 2) {
                for (i in 0 until curCount * 3) {
                    lineVertArray[i] = currentStrokePoints[i]
                }
                GLES30.glUniform4f(shader.uColor, 0.35f, 0.95f, 1.0f, 1.0f)
                lineBuffer.clear()
                lineBuffer.put(lineVertArray, 0, curCount * 3)
                lineBuffer.flip()
                GLES30.glBufferSubData(GLES30.GL_ARRAY_BUFFER, 0, curCount * 12, lineBuffer)
                GLES30.glDrawArrays(GLES30.GL_LINE_STRIP, 0, curCount)
            }
        }
        GLES30.glBindVertexArray(0)
    }

    private fun spawnDefaultObjects(forwardDir: FloatArray) {
        objects.clear()
        val baseYaw = Math.toDegrees(kotlin.math.atan2(forwardDir[0].toDouble(), -forwardDir[2].toDouble())).toFloat()
        val offsets = floatArrayOf(-26f, 0f, 26f)
        val colors = arrayOf(
            floatArrayOf(0.25f, 0.92f, 1.0f),
            floatArrayOf(1.0f, 0.42f, 0.85f),
            floatArrayOf(0.45f, 1.0f, 0.55f)
        )
        for (i in 0 until 3) {
            val rad = Math.toRadians((baseYaw + offsets[i]).toDouble())
            val dist = 2.0f
            val x = (sin(rad) * dist).toFloat()
            val z = (-cos(rad) * dist).toFloat()
            objects.add(
                SpatialObject3D(
                    id = i,
                    x = x,
                    y = 0.25f,
                    z = z,
                    radius = 0.22f,
                    r = colors[i][0],
                    g = colors[i][1],
                    b = colors[i][2],
                    speed = 0.8f + i * 0.25f,
                    shape = i
                )
            )
        }
    }

    private fun spawnPopOrb(forwardDir: FloatArray) {
        orbSeed++
        val baseYaw = Math.toDegrees(kotlin.math.atan2(forwardDir[0].toDouble(), -forwardDir[2].toDouble())).toFloat()
        val yawOff = ((orbSeed * 37) % 54) - 27f
        val pitchOff = (((orbSeed * 23) % 28) - 10f)
        val dist = 1.75f + ((orbSeed * 13) % 8) * 0.1f
        val yawRad = Math.toRadians((baseYaw + yawOff).toDouble())
        val pitchRad = Math.toRadians(pitchOff.toDouble())
        val x = (sin(yawRad) * cos(pitchRad) * dist).toFloat()
        val y = (sin(pitchRad) * dist).toFloat()
        val z = (-cos(yawRad) * cos(pitchRad) * dist).toFloat()
        val colors = arrayOf(
            floatArrayOf(0.28f, 0.92f, 1.0f),
            floatArrayOf(1.0f, 0.36f, 0.78f),
            floatArrayOf(0.42f, 1.0f, 0.56f),
            floatArrayOf(1.0f, 0.78f, 0.28f)
        )
        val c = colors[orbSeed % colors.size]
        popOrbs.add(PopOrb(x, y, z, 0.16f, (orbSeed % 6).toFloat(), c[0], c[1], c[2]))
    }

    private fun raySphereHitDist(rayDir: FloatArray, cx: Float, cy: Float, cz: Float, r: Float): Float {
        val b = -(rayDir[0] * cx + rayDir[1] * cy + rayDir[2] * cz)
        val c = cx * cx + cy * cy + cz * cz - r * r
        val disc = b * b - c
        if (disc < 0f) return -1f
        val t = -b - sqrt(disc)
        return if (t > 0.1f) t else -1f
    }

    private fun buildOctahedronWireMesh(): GlMesh {
        val v = floatArrayOf(
            0f, 1f, 0f, 1f, 0f, 0f,
            0f, 1f, 0f, 0f, 0f, 1f,
            0f, 1f, 0f, -1f, 0f, 0f,
            0f, 1f, 0f, 0f, 0f, -1f,
            0f, -1f, 0f, 1f, 0f, 0f,
            0f, -1f, 0f, 0f, 0f, 1f,
            0f, -1f, 0f, -1f, 0f, 0f,
            0f, -1f, 0f, 0f, 0f, -1f,
            1f, 0f, 0f, 0f, 0f, 1f,
            0f, 0f, 1f, -1f, 0f, 0f,
            -1f, 0f, 0f, 0f, 0f, -1f,
            0f, 0f, -1f, 1f, 0f, 0f
        )
        return createLineMesh(v)
    }

    private fun buildCubeWireMesh(): GlMesh {
        val v = floatArrayOf(
            -1f, -1f, -1f, 1f, -1f, -1f, 1f, -1f, -1f, 1f, 1f, -1f,
            1f, 1f, -1f, -1f, 1f, -1f, -1f, 1f, -1f, -1f, -1f, -1f,
            -1f, -1f, 1f, 1f, -1f, 1f, 1f, -1f, 1f, 1f, 1f, 1f,
            1f, 1f, 1f, -1f, 1f, 1f, -1f, 1f, 1f, -1f, -1f, 1f,
            -1f, -1f, -1f, -1f, -1f, 1f, 1f, -1f, -1f, 1f, -1f, 1f,
            1f, 1f, -1f, 1f, 1f, 1f, -1f, 1f, -1f, -1f, 1f, 1f
        )
        return createLineMesh(v)
    }

    private fun buildPyramidWireMesh(): GlMesh {
        val v = floatArrayOf(
            0f, 1f, 0f, -1f, -1f, -1f,
            0f, 1f, 0f, 1f, -1f, -1f,
            0f, 1f, 0f, 1f, -1f, 1f,
            0f, 1f, 0f, -1f, -1f, 1f,
            -1f, -1f, -1f, 1f, -1f, -1f,
            1f, -1f, -1f, 1f, -1f, 1f,
            1f, -1f, 1f, -1f, -1f, 1f,
            -1f, -1f, 1f, -1f, -1f, -1f
        )
        return createLineMesh(v)
    }

    private fun createLineMesh(verts: FloatArray): GlMesh {
        val stride = 12
        val count = verts.size / 3
        val vaos = IntArray(1)
        val vbos = IntArray(1)
        GLES30.glGenVertexArrays(1, vaos, 0)
        GLES30.glGenBuffers(1, vbos, 0)
        val buf = ByteBuffer.allocateDirect(verts.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        buf.put(verts).flip()

        GLES30.glBindVertexArray(vaos[0])
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbos[0])
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, verts.size * 4, buf, GLES30.GL_STATIC_DRAW)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, stride, 0)
        GLES30.glBindVertexArray(0)
        return GlMesh(vaos[0], vbos[0], 0, count, GLES30.GL_LINES)
    }

    companion object {
        private const val MAX_STROKE_FLOATS = 1200 * 3
    }
}
