package com.manivr.vision.engine

import android.opengl.GLES30
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

class GlMesh(
    vertices: FloatArray,
    indices: ShortArray,
    private val attribStrides: IntArray,
    private val drawMode: Int = GLES30.GL_TRIANGLES
) {
    private val vaoId: Int
    private val vboId: Int
    private val eboId: Int
    private val indexCount: Int = indices.size

    init {
        val vaos = IntArray(1)
        val bufs = IntArray(2)
        GLES30.glGenVertexArrays(1, vaos, 0)
        GLES30.glGenBuffers(2, bufs, 0)
        vaoId = vaos[0]
        vboId = bufs[0]
        eboId = bufs[1]

        val vBuf = ByteBuffer.allocateDirect(vertices.size * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
            .put(vertices)
        vBuf.position(0)

        val iBuf = ByteBuffer.allocateDirect(indices.size * 2)
            .order(ByteOrder.nativeOrder())
            .asShortBuffer()
            .put(indices)
        iBuf.position(0)

        GLES30.glBindVertexArray(vaoId)

        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vboId)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, vertices.size * 4, vBuf, GLES30.GL_STATIC_DRAW)

        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, eboId)
        GLES30.glBufferData(GLES30.GL_ELEMENT_ARRAY_BUFFER, indices.size * 2, iBuf, GLES30.GL_STATIC_DRAW)

        val totalFloats = attribStrides.sum()
        val byteStride = totalFloats * 4
        var offsetBytes = 0
        for (loc in attribStrides.indices) {
            val count = attribStrides[loc]
            GLES30.glEnableVertexAttribArray(loc)
            GLES30.glVertexAttribPointer(loc, count, GLES30.GL_FLOAT, false, byteStride, offsetBytes)
            offsetBytes += count * 4
        }

        GLES30.glBindVertexArray(0)
        GlShaders.checkGlError("GlMesh init")
    }

    fun draw() {
        GLES30.glBindVertexArray(vaoId)
        GLES30.glDrawElements(drawMode, indexCount, GLES30.GL_UNSIGNED_SHORT, 0)
        GLES30.glBindVertexArray(0)
    }

    fun release() {
        GLES30.glDeleteVertexArrays(1, intArrayOf(vaoId), 0)
        GLES30.glDeleteBuffers(2, intArrayOf(vboId, eboId), 0)
    }
}

object GlMeshes {

    /**
     * Curved cylindrical arc centered around (0, 0, +radius) so the center of the screen
     * sits at (0, 0, 0) in local panel space and curves gently toward +Z (toward viewer).
     */
    fun createCurvedCylinderMesh(
        arcAngleDeg: Float = 56f,
        widthM: Float = 3.2f,
        heightM: Float = 1.8f,
        columns: Int = 40,
        rows: Int = 2
    ): GlMesh {
        val arcRad = Math.toRadians(arcAngleDeg.toDouble()).toFloat().coerceAtLeast(0.05f)
        val radius = widthM / arcRad
        val halfArc = arcRad * 0.5f
        val halfH = heightM * 0.5f

        val vertCount = (columns + 1) * (rows + 1)
        val vertices = FloatArray(vertCount * 5)
        var vIdx = 0
        for (r in 0..rows) {
            val v = r.toFloat() / rows
            val y = -halfH + v * heightM
            for (c in 0..columns) {
                val u = c.toFloat() / columns
                val theta = -halfArc + u * arcRad
                val x = radius * sin(theta)
                val z = radius * (1f - cos(theta))
                vertices[vIdx++] = x
                vertices[vIdx++] = y
                vertices[vIdx++] = z
                vertices[vIdx++] = u
                vertices[vIdx++] = v
            }
        }

        val indices = ShortArray(columns * rows * 6)
        var iIdx = 0
        val stride = columns + 1
        for (r in 0 until rows) {
            for (c in 0 until columns) {
                val i0 = (r * stride + c).toShort()
                val i1 = (i0 + 1).toShort()
                val i2 = ((r + 1) * stride + c).toShort()
                val i3 = (i2 + 1).toShort()
                indices[iIdx++] = i0
                indices[iIdx++] = i1
                indices[iIdx++] = i2
                indices[iIdx++] = i1
                indices[iIdx++] = i3
                indices[iIdx++] = i2
            }
        }
        return GlMesh(vertices, indices, intArrayOf(3, 2))
    }

    fun createFlatQuadMesh(widthM: Float = 1f, heightM: Float = 1f): GlMesh {
        val hw = widthM * 0.5f
        val hh = heightM * 0.5f
        val vertices = floatArrayOf(
            -hw, -hh, 0f, 0f, 0f,
            hw, -hh, 0f, 1f, 0f,
            hw, hh, 0f, 1f, 1f,
            -hw, hh, 0f, 0f, 1f
        )
        val indices = shortArrayOf(0, 1, 2, 0, 2, 3)
        return GlMesh(vertices, indices, intArrayOf(3, 2))
    }

    fun createFullscreenQuadMesh(): GlMesh {
        val vertices = floatArrayOf(
            -1f, -1f, 0f, 0f,
            1f, -1f, 1f, 0f,
            1f, 1f, 1f, 1f,
            -1f, 1f, 0f, 1f
        )
        val indices = shortArrayOf(0, 1, 2, 0, 2, 3)
        return GlMesh(vertices, indices, intArrayOf(2, 2))
    }

    /**
     * Inside-out sphere or hemisphere dome for VR180, VR360, and GPU skyboxes.
     * Center of horizontal arc faces -Z.
     */
    fun createSphereMesh(
        radius: Float = 12f,
        arcHorizontalDeg: Float = 360f,
        arcVerticalDeg: Float = 180f,
        rings: Int = 40,
        sectors: Int = 64
    ): GlMesh {
        val hArc = Math.toRadians(arcHorizontalDeg.toDouble()).toFloat()
        val vArc = Math.toRadians(arcVerticalDeg.toDouble()).toFloat()
        val phiStart = (PI.toFloat() - vArc) * 0.5f
        // Center theta around -PI/2 so u=0.5 faces -Z
        val thetaCenter = -PI.toFloat() * 0.5f
        val thetaStart = thetaCenter - hArc * 0.5f

        val vertices = FloatArray((rings + 1) * (sectors + 1) * 5)
        var vIdx = 0
        for (r in 0..rings) {
            val v = r.toFloat() / rings
            val phi = phiStart + (1f - v) * vArc // bottom (v=0) -> phiStart+vArc, top (v=1) -> phiStart
            val sinPhi = sin(phi)
            val cosPhi = cos(phi)
            for (s in 0..sectors) {
                val u = s.toFloat() / sectors
                val theta = thetaStart + u * hArc
                val x = radius * sinPhi * cos(theta)
                val y = radius * cosPhi
                val z = radius * sinPhi * sin(theta)
                vertices[vIdx++] = x
                vertices[vIdx++] = y
                vertices[vIdx++] = z
                vertices[vIdx++] = u
                vertices[vIdx++] = v
            }
        }

        val indices = ShortArray(rings * sectors * 6)
        var iIdx = 0
        val stride = sectors + 1
        for (r in 0 until rings) {
            for (s in 0 until sectors) {
                val i0 = (r * stride + s).toShort()
                val i1 = (i0 + 1).toShort()
                val i2 = ((r + 1) * stride + s).toShort()
                val i3 = (i2 + 1).toShort()
                // Inverted winding for interior viewing
                indices[iIdx++] = i0
                indices[iIdx++] = i2
                indices[iIdx++] = i1
                indices[iIdx++] = i1
                indices[iIdx++] = i2
                indices[iIdx++] = i3
            }
        }
        return GlMesh(vertices, indices, intArrayOf(3, 2))
    }

    /**
     * Procedural 3D Cinema Hall: sloped dark floor, subtle side walls, and tiered seat-row
     * silhouettes with per-vertex base tint and ambilight glow weight.
     * Vertex format: pos(3), normal(3), colorGlow(4: rgb base, a = glow weight).
     */
    fun createCinemaHallMesh(): GlMesh {
        val verts = ArrayList<Float>(1024)
        val inds = ArrayList<Short>(512)

        fun addQuad(
            x0: Float, y0: Float, z0: Float,
            x1: Float, y1: Float, z1: Float,
            x2: Float, y2: Float, z2: Float,
            x3: Float, y3: Float, z3: Float,
            nx: Float, ny: Float, nz: Float,
            r: Float, g: Float, b: Float, glow: Float
        ) {
            val base = (verts.size / 10).toShort()
            fun push(x: Float, y: Float, z: Float) {
                verts.add(x); verts.add(y); verts.add(z)
                verts.add(nx); verts.add(ny); verts.add(nz)
                verts.add(r); verts.add(g); verts.add(b); verts.add(glow)
            }
            push(x0, y0, z0)
            push(x1, y1, z1)
            push(x2, y2, z2)
            push(x3, y3, z3)
            inds.add(base); inds.add((base + 1).toShort()); inds.add((base + 2).toShort())
            inds.add(base); inds.add((base + 2).toShort()); inds.add((base + 3).toShort())
        }

        // Sloped theater floor (from z = -5.5 in front of screen to z = +4.5 behind viewer)
        addQuad(
            -5.2f, -1.65f, -5.5f,
            5.2f, -1.65f, -5.5f,
            5.2f, -0.95f, 4.5f,
            -5.2f, -0.95f, 4.5f,
            0f, 0.997f, -0.07f,
            0.014f, 0.014f, 0.018f, 0.55f
        )

        // Left & Right side walls
        addQuad(
            -5.2f, -1.65f, -5.5f,
            -5.2f, -0.95f, 4.5f,
            -5.2f, 3.6f, 4.5f,
            -5.2f, 3.6f, -5.5f,
            1f, 0f, 0f,
            0.010f, 0.010f, 0.014f, 0.42f
        )
        addQuad(
            5.2f, -0.95f, 4.5f,
            5.2f, -1.65f, -5.5f,
            5.2f, 3.6f, -5.5f,
            5.2f, 3.6f, 4.5f,
            -1f, 0f, 0f,
            0.010f, 0.010f, 0.014f, 0.42f
        )

        // Subtle acoustic ribs along side walls
        for (i in 0..4) {
            val z = -4.2f + i * 1.8f
            addQuad(
                -5.15f, -1.5f, z - 0.08f,
                -5.15f, -1.5f, z + 0.08f,
                -5.15f, 3.3f, z + 0.08f,
                -5.15f, 3.3f, z - 0.08f,
                1f, 0f, 0f,
                0.018f, 0.018f, 0.025f, 0.70f
            )
            addQuad(
                5.15f, -1.5f, z + 0.08f,
                5.15f, -1.5f, z - 0.08f,
                5.15f, 3.3f, z - 0.08f,
                5.15f, 3.3f, z + 0.08f,
                -1f, 0f, 0f,
                0.018f, 0.018f, 0.025f, 0.70f
            )
        }

        // Seat-row silhouettes (4 rows in front of user, 2 rows behind)
        val rowZs = floatArrayOf(-2.5f, -1.4f, -0.4f, 0.8f, 2.0f)
        for (rz in rowZs) {
            val t = (rz + 5.5f) / 10.0f
            val floorY = -1.65f + t * 0.70f
            val topY = floorY + 0.62f
            // Left aisle block & right aisle block (leaving center aisle)
            for (side in floatArrayOf(-1f, 1f)) {
                val xInner = side * 0.55f
                val xOuter = side * 4.2f
                val xMin = minOf(xInner, xOuter)
                val xMax = maxOf(xInner, xOuter)
                // Seat back facing screen (-Z)
                addQuad(
                    xMin, floorY, rz,
                    xMax, floorY, rz,
                    xMax, topY, rz,
                    xMin, topY, rz,
                    0f, 0.2f, -0.98f,
                    0.008f, 0.008f, 0.011f, 0.25f
                )
                // Seat top rim catching ambilight from screen
                addQuad(
                    xMin, topY, rz,
                    xMax, topY, rz,
                    xMax, topY, rz + 0.14f,
                    xMin, topY, rz + 0.14f,
                    0f, 1f, 0f,
                    0.016f, 0.014f, 0.020f, 0.85f
                )
            }
        }

        return GlMesh(verts.toFloatArray(), inds.toShortArray(), intArrayOf(3, 3, 4))
    }

    fun createRayLineMesh(): GlMesh {
        val vertices = floatArrayOf(
            0f, -0.003f, 0f, 0f, 0f,
            0f, -0.003f, -1f, 1f, 0f,
            0f, 0.003f, -1f, 1f, 1f,
            0f, 0.003f, 0f, 0f, 1f
        )
        val indices = shortArrayOf(0, 1, 2, 0, 2, 3)
        return GlMesh(vertices, indices, intArrayOf(3, 2))
    }
}
