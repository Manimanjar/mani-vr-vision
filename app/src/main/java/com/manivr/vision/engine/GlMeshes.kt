package com.manivr.vision.engine

import android.opengl.GLES30
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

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

    // --- Procedural Lit 3D Meshes (pos:3, normal:3, color:4) ---

    private class LitMeshBuilder {
        val verts = ArrayList<Float>(2048)
        val inds = ArrayList<Short>(2048)

        fun addVert(x: Float, y: Float, z: Float, nx: Float, ny: Float, nz: Float, r: Float, g: Float, b: Float, a: Float = 1f): Short {
            val idx = (verts.size / 10).toShort()
            verts.add(x); verts.add(y); verts.add(z)
            val len = sqrt(nx * nx + ny * ny + nz * nz).coerceAtLeast(1e-5f)
            verts.add(nx / len); verts.add(ny / len); verts.add(nz / len)
            verts.add(r); verts.add(g); verts.add(b); verts.add(a)
            return idx
        }

        fun addTri(a: Short, b: Short, c: Short) {
            inds.add(a); inds.add(b); inds.add(c)
        }

        fun addSphere(
            cx: Float, cy: Float, cz: Float,
            radius: Float,
            rings: Int, sectors: Int,
            colorFn: (u: Float, v: Float) -> FloatArray
        ) {
            val base = (verts.size / 10)
            for (r in 0..rings) {
                val v = r.toFloat() / rings
                val phi = PI.toFloat() * v
                val sp = sin(phi)
                val cp = cos(phi)
                for (s in 0..sectors) {
                    val u = s.toFloat() / sectors
                    val theta = 2f * PI.toFloat() * u
                    val nx = sp * cos(theta)
                    val ny = cp
                    val nz = sp * sin(theta)
                    val col = colorFn(u, v)
                    addVert(
                        cx + radius * nx, cy + radius * ny, cz + radius * nz,
                        nx, ny, nz,
                        col[0], col[1], col[2], if (col.size > 3) col[3] else 1f
                    )
                }
            }
            val stride = sectors + 1
            for (r in 0 until rings) {
                for (s in 0 until sectors) {
                    val i0 = (base + r * stride + s).toShort()
                    val i1 = (i0 + 1).toShort()
                    val i2 = (base + (r + 1) * stride + s).toShort()
                    val i3 = (i2 + 1).toShort()
                    addTri(i0, i2, i1)
                    addTri(i1, i2, i3)
                }
            }
        }

        fun addCylinder(
            yBottom: Float, yTop: Float,
            rBottom: Float, rTop: Float,
            sectors: Int,
            r: Float, g: Float, b: Float,
            capTop: Boolean = true, capBottom: Boolean = true
        ) {
            val base = verts.size / 10
            val dy = yTop - yBottom
            val dr = rBottom - rTop
            val slopeLen = sqrt(dy * dy + dr * dr).coerceAtLeast(1e-5f)
            val nySlope = dr / slopeLen
            val nrSlope = dy / slopeLen

            for (i in 0..sectors) {
                val theta = (2f * PI.toFloat() * i) / sectors
                val ct = cos(theta)
                val st = sin(theta)
                addVert(rBottom * ct, yBottom, rBottom * st, nrSlope * ct, nySlope, nrSlope * st, r, g, b)
                addVert(rTop * ct, yTop, rTop * st, nrSlope * ct, nySlope, nrSlope * st, r, g, b)
            }
            for (i in 0 until sectors) {
                val i0 = (base + i * 2).toShort()
                val i1 = (i0 + 1).toShort()
                val i2 = (i0 + 2).toShort()
                val i3 = (i0 + 3).toShort()
                addTri(i0, i1, i2)
                addTri(i1, i3, i2)
            }
            if (capBottom && rBottom > 0.001f) {
                val c = addVert(0f, yBottom, 0f, 0f, -1f, 0f, r * 0.8f, g * 0.8f, b * 0.8f)
                for (i in 0 until sectors) {
                    val t0 = (2f * PI.toFloat() * i) / sectors
                    val t1 = (2f * PI.toFloat() * (i + 1)) / sectors
                    val a = addVert(rBottom * cos(t0), yBottom, rBottom * sin(t0), 0f, -1f, 0f, r * 0.8f, g * 0.8f, b * 0.8f)
                    val bIdx = addVert(rBottom * cos(t1), yBottom, rBottom * sin(t1), 0f, -1f, 0f, r * 0.8f, g * 0.8f, b * 0.8f)
                    addTri(c, a, bIdx)
                }
            }
            if (capTop && rTop > 0.001f) {
                val c = addVert(0f, yTop, 0f, 0f, 1f, 0f, r, g, b)
                for (i in 0 until sectors) {
                    val t0 = (2f * PI.toFloat() * i) / sectors
                    val t1 = (2f * PI.toFloat() * (i + 1)) / sectors
                    val a = addVert(rTop * cos(t0), yTop, rTop * sin(t0), 0f, 1f, 0f, r, g, b)
                    val bIdx = addVert(rTop * cos(t1), yTop, rTop * sin(t1), 0f, 1f, 0f, r, g, b)
                    addTri(c, bIdx, a)
                }
            }
        }

        fun build(): GlMesh = GlMesh(verts.toFloatArray(), inds.toShortArray(), intArrayOf(3, 3, 4))
    }

    fun createPlanetBodyAndRingMesh(): GlMesh {
        val mb = LitMeshBuilder()
        mb.addSphere(0f, 0f, 0f, radius = 0.21f, rings = 20, sectors = 28) { _, v ->
            val band = 0.5f + 0.5f * sin(v * 18f)
            floatArrayOf(0.18f + 0.14f * band, 0.54f + 0.26f * band, 0.92f)
        }
        // Tilted golden ring (annulus with thickness)
        val tilt = Math.toRadians(24.0).toFloat()
        val ct = cos(tilt)
        val st = sin(tilt)
        val sectors = 44
        val innerR = 0.28f
        val outerR = 0.42f
        val ringHalfH = 0.012f
        val base = mb.verts.size / 10
        for (i in 0..sectors) {
            val a = (2f * PI.toFloat() * i) / sectors
            val ca = cos(a)
            val sa = sin(a)
            val xi = innerR * ca; val zi = innerR * sa
            val xo = outerR * ca; val zo = outerR * sa
            fun pushTilted(x: Float, y: Float, z: Float, nx: Float, ny: Float, nz: Float, r: Float, g: Float, b: Float) {
                val ry = y * ct - z * st
                val rz = y * st + z * ct
                val rny = ny * ct - nz * st
                val rnz = ny * st + nz * ct
                mb.addVert(x, ry, rz, nx, rny, rnz, r, g, b)
            }
            pushTilted(xi, ringHalfH, zi, 0f, 1f, 0f, 0.98f, 0.80f, 0.34f)
            pushTilted(xo, ringHalfH, zo, 0f, 1f, 0f, 0.92f, 0.66f, 0.22f)
            pushTilted(xi, -ringHalfH, zi, 0f, -1f, 0f, 0.82f, 0.58f, 0.18f)
            pushTilted(xo, -ringHalfH, zo, 0f, -1f, 0f, 0.78f, 0.54f, 0.16f)
        }
        for (i in 0 until sectors) {
            val b0 = base + i * 4
            val b1 = b0 + 4
            mb.addTri(b0.toShort(), (b0 + 1).toShort(), b1.toShort())
            mb.addTri((b0 + 1).toShort(), (b1 + 1).toShort(), b1.toShort())
            mb.addTri((b0 + 2).toShort(), (b1 + 2).toShort(), (b0 + 3).toShort())
            mb.addTri((b0 + 3).toShort(), (b1 + 2).toShort(), (b1 + 3).toShort())
        }
        return mb.build()
    }

    fun createPlanetMoonMesh(): GlMesh {
        val mb = LitMeshBuilder()
        mb.addSphere(0f, 0f, 0f, radius = 0.058f, rings = 12, sectors = 16) { u, v ->
            val crater = 0.86f + 0.14f * sin(u * 14f) * cos(v * 10f)
            floatArrayOf(0.84f * crater, 0.86f * crater, 0.92f * crater)
        }
        return mb.build()
    }

    fun createRocketBodyMesh(): GlMesh {
        val mb = LitMeshBuilder()
        // Fuselage cylinder
        mb.addCylinder(yBottom = -0.18f, yTop = 0.14f, rBottom = 0.095f, rTop = 0.095f, sectors = 24, r = 0.92f, g = 0.94f, b = 0.98f)
        // Red nose cone
        mb.addCylinder(yBottom = 0.14f, yTop = 0.34f, rBottom = 0.098f, rTop = 0.002f, sectors = 24, r = 0.95f, g = 0.22f, b = 0.25f, capTop = false)
        // Cyan porthole window on +Z side
        mb.addSphere(0f, 0.03f, 0.088f, radius = 0.036f, rings = 10, sectors = 14) { _, _ ->
            floatArrayOf(0.28f, 0.92f, 1.0f)
        }
        // 3 radial fins (120 deg apart)
        for (k in 0 until 3) {
            val ang = (2f * PI.toFloat() * k) / 3f
            val ca = cos(ang); val sa = sin(ang)
            val tx = -sa * 0.01f; val tz = ca * 0.01f
            fun addFinFace(nx: Float, ny: Float, nz: Float, sign: Float) {
                val p0 = mb.addVert(0.085f * ca + tx * sign, -0.18f, 0.085f * sa + tz * sign, nx, ny, nz, 0.92f, 0.20f, 0.24f)
                val p1 = mb.addVert(0.20f * ca + tx * sign, -0.24f, 0.20f * sa + tz * sign, nx, ny, nz, 0.92f, 0.20f, 0.24f)
                val p2 = mb.addVert(0.085f * ca + tx * sign, -0.02f, 0.085f * sa + tz * sign, nx, ny, nz, 0.92f, 0.20f, 0.24f)
                if (sign > 0f) mb.addTri(p0, p1, p2) else mb.addTri(p0, p2, p1)
            }
            addFinFace(-sa, 0.1f, ca, 1f)
            addFinFace(sa, 0.1f, -ca, -1f)
        }
        return mb.build()
    }

    fun createRocketFlameMesh(): GlMesh {
        val mb = LitMeshBuilder()
        mb.addCylinder(yBottom = -0.14f, yTop = 0.0f, rBottom = 0.002f, rTop = 0.068f, sectors = 16, r = 1.0f, g = 0.62f, b = 0.12f, capBottom = false)
        return mb.build()
    }

    fun createTorusKnotMesh(): GlMesh {
        val mb = LitMeshBuilder()
        val p = 2
        val q = 3
        val steps = 110
        val tubeSides = 12
        val tubeR = 0.052f
        val scale = 0.135f

        fun knotPos(t: Float): FloatArray {
            val r = 1.15f + 0.48f * cos(q * t)
            return floatArrayOf(
                r * cos(p * t) * scale,
                0.55f * sin(q * t) * scale,
                r * sin(p * t) * scale
            )
        }

        val base = mb.verts.size / 10
        for (i in 0..steps) {
            val t = (2f * PI.toFloat() * i) / steps
            val c = knotPos(t)
            val nxt = knotPos(t + 0.01f)
            var tx = nxt[0] - c[0]; var ty = nxt[1] - c[1]; var tz = nxt[2] - c[2]
            val tLen = sqrt(tx * tx + ty * ty + tz * tz).coerceAtLeast(1e-5f)
            tx /= tLen; ty /= tLen; tz /= tLen

            // Arbitrary normal perpendicular to tangent
            var ux = 0f; var uy = 1f; var uz = 0f
            if (kotlin.math.abs(ty) > 0.9f) { ux = 1f; uy = 0f }
            var bx = ty * uz - tz * uy
            var by = tz * ux - tx * uz
            var bz = tx * uy - ty * ux
            val bLen = sqrt(bx * bx + by * by + bz * bz).coerceAtLeast(1e-5f)
            bx /= bLen; by /= bLen; bz /= bLen
            val nx = by * tz - bz * ty
            val ny = bz * tx - bx * tz
            val nz = bx * ty - by * tx

            val colShift = 0.5f + 0.5f * sin(t * 3f)
            for (s in 0..tubeSides) {
                val a = (2f * PI.toFloat() * s) / tubeSides
                val ca = cos(a); val sa = sin(a)
                val vnx = nx * ca + bx * sa
                val vny = ny * ca + by * sa
                val vnz = nz * ca + bz * sa
                mb.addVert(
                    c[0] + vnx * tubeR, c[1] + vny * tubeR, c[2] + vnz * tubeR,
                    vnx, vny, vnz,
                    0.96f, 0.16f + 0.16f * colShift, 0.68f + 0.25f * (1f - colShift)
                )
            }
        }
        val stride = tubeSides + 1
        for (i in 0 until steps) {
            for (s in 0 until tubeSides) {
                val i0 = (base + i * stride + s).toShort()
                val i1 = (i0 + 1).toShort()
                val i2 = (base + (i + 1) * stride + s).toShort()
                val i3 = (i2 + 1).toShort()
                mb.addTri(i0, i2, i1)
                mb.addTri(i1, i2, i3)
            }
        }
        return mb.build()
    }

    fun createCrystalMesh(): GlMesh {
        val mb = LitMeshBuilder()
        val phi = (1f + sqrt(5f)) * 0.5f
        val rawVerts = arrayOf(
            floatArrayOf(-1f, phi, 0f), floatArrayOf(1f, phi, 0f), floatArrayOf(-1f, -phi, 0f), floatArrayOf(1f, -phi, 0f),
            floatArrayOf(0f, -1f, phi), floatArrayOf(0f, 1f, phi), floatArrayOf(0f, -1f, -phi), floatArrayOf(0f, 1f, -phi),
            floatArrayOf(phi, 0f, -1f), floatArrayOf(phi, 0f, 1f), floatArrayOf(-phi, 0f, -1f), floatArrayOf(-phi, 0f, 1f)
        )
        val scale = 0.16f
        for (v in rawVerts) {
            val l = sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2])
            v[0] = (v[0] / l) * scale
            v[1] = (v[1] / l) * scale * 1.35f // elongated crystal proportion
            v[2] = (v[2] / l) * scale
        }
        val faces = arrayOf(
            intArrayOf(0, 11, 5), intArrayOf(0, 5, 1), intArrayOf(0, 1, 7), intArrayOf(0, 7, 10), intArrayOf(0, 10, 11),
            intArrayOf(1, 5, 9), intArrayOf(5, 11, 4), intArrayOf(11, 10, 2), intArrayOf(10, 7, 6), intArrayOf(7, 1, 8),
            intArrayOf(3, 9, 4), intArrayOf(3, 4, 2), intArrayOf(3, 2, 6), intArrayOf(3, 6, 8), intArrayOf(3, 8, 9),
            intArrayOf(4, 9, 5), intArrayOf(2, 4, 11), intArrayOf(6, 2, 10), intArrayOf(8, 6, 7), intArrayOf(9, 8, 1)
        )
        for (f in faces) {
            val p0 = rawVerts[f[0]]
            val p1 = rawVerts[f[1]]
            val p2 = rawVerts[f[2]]
            val ux = p1[0] - p0[0]; val uy = p1[1] - p0[1]; val uz = p1[2] - p0[2]
            val vx = p2[0] - p0[0]; val vy = p2[1] - p0[1]; val vz = p2[2] - p0[2]
            val nx = uy * vz - uz * vy
            val ny = uz * vx - ux * vz
            val nz = ux * vy - uy * vx
            val i0 = mb.addVert(p0[0], p0[1], p0[2], nx, ny, nz, 0.25f, 0.92f, 1.0f, 0.72f)
            val i1 = mb.addVert(p1[0], p1[1], p1[2], nx, ny, nz, 0.35f, 0.96f, 1.0f, 0.72f)
            val i2 = mb.addVert(p2[0], p2[1], p2[2], nx, ny, nz, 0.18f, 0.84f, 0.98f, 0.72f)
            mb.addTri(i0, i1, i2)
        }
        return mb.build()
    }

    fun createDonutMesh(): GlMesh {
        val mb = LitMeshBuilder()
        val majorR = 0.20f
        val minorR = 0.088f
        val uSteps = 34
        val vSteps = 18

        fun addTorusLayer(rMinor: Float, yOff: Float, topHalfOnly: Boolean, colorFn: (u: Float, v: Float) -> FloatArray) {
            val base = mb.verts.size / 10
            for (i in 0..uSteps) {
                val uFrac = i.toFloat() / uSteps
                val u = 2f * PI.toFloat() * uFrac
                val cu = cos(u); val su = sin(u)
                for (j in 0..vSteps) {
                    val vFrac = j.toFloat() / vSteps
                    val v = if (topHalfOnly) (-0.15f + vFrac * 1.3f) * PI.toFloat() else 2f * PI.toFloat() * vFrac
                    val cv = cos(v); val sv = sin(v)
                    val ringR = majorR + rMinor * cv
                    val x = ringR * cu
                    val y = rMinor * sv + yOff
                    val z = ringR * su
                    val nx = cv * cu
                    val ny = sv
                    val nz = cv * su
                    val col = colorFn(uFrac, vFrac)
                    mb.addVert(x, y, z, nx, ny, nz, col[0], col[1], col[2])
                }
            }
            val stride = vSteps + 1
            for (i in 0 until uSteps) {
                for (j in 0 until vSteps) {
                    val i0 = (base + i * stride + j).toShort()
                    val i1 = (i0 + 1).toShort()
                    val i2 = (base + (i + 1) * stride + j).toShort()
                    val i3 = (i2 + 1).toShort()
                    mb.addTri(i0, i1, i2)
                    mb.addTri(i1, i3, i2)
                }
            }
        }

        // Baked dough torus
        addTorusLayer(minorR, 0f, false) { _, _ -> floatArrayOf(0.84f, 0.58f, 0.30f) }
        // Pink icing on upper half
        addTorusLayer(minorR + 0.008f, 0.006f, true) { u, v ->
            val sprinkle = ((u * 29f).toInt() + (v * 17f).toInt()) % 11 == 0
            if (sprinkle) floatArrayOf(0.36f, 0.94f, 1.0f) else floatArrayOf(0.98f, 0.38f, 0.72f)
        }
        return mb.build()
    }

    fun createBalloonMesh(): GlMesh {
        val mb = LitMeshBuilder()
        // Teardrop ellipsoid body
        val rings = 18
        val sectors = 24
        val base = mb.verts.size / 10
        for (r in 0..rings) {
            val v = r.toFloat() / rings
            val phi = PI.toFloat() * v
            val sp = sin(phi)
            val cp = cos(phi)
            // Taper bottom half slightly for realistic balloon silhouette
            val taper = if (cp < 0f) 1.0f + 0.22f * cp else 1.0f
            val rx = 0.145f * taper
            val ry = 0.185f
            for (s in 0..sectors) {
                val u = s.toFloat() / sectors
                val theta = 2f * PI.toFloat() * u
                val x = rx * sp * cos(theta)
                val y = ry * cp
                val z = rx * sp * sin(theta)
                mb.addVert(x, y, z, sp * cos(theta), cp, sp * sin(theta), 1f, 1f, 1f)
            }
        }
        val stride = sectors + 1
        for (r in 0 until rings) {
            for (s in 0 until sectors) {
                val i0 = (base + r * stride + s).toShort()
                val i1 = (i0 + 1).toShort()
                val i2 = (base + (r + 1) * stride + s).toShort()
                val i3 = (i2 + 1).toShort()
                mb.addTri(i0, i2, i1)
                mb.addTri(i1, i2, i3)
            }
        }
        // Balloon knot at bottom
        mb.addCylinder(yBottom = -0.215f, yTop = -0.18f, rBottom = 0.022f, rTop = 0.008f, sectors = 10, r = 0.95f, g = 0.95f, b = 0.95f)
        return mb.build()
    }

    fun createBalloonStringMesh(): GlMesh {
        val verts = FloatArray(10 * 7) // 10 points along wavy string: pos(3), color(4)
        var idx = 0
        for (i in 0 until 10) {
            val t = i / 9f
            val y = -0.215f - t * 0.28f
            val x = sin(t * 7f) * 0.018f
            val z = cos(t * 5f) * 0.012f
            verts[idx++] = x; verts[idx++] = y; verts[idx++] = z
            verts[idx++] = 0.88f; verts[idx++] = 0.92f; verts[idx++] = 0.98f; verts[idx++] = 0.78f * (1f - t * 0.5f)
        }
        val indices = ShortArray(18)
        for (i in 0 until 9) {
            indices[i * 2] = i.toShort()
            indices[i * 2 + 1] = (i + 1).toShort()
        }
        return GlMesh(verts, indices, intArrayOf(3, 4), GLES30.GL_LINES)
    }
}
