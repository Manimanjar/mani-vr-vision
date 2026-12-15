package com.manivr.vision.engine

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Typeface
import android.opengl.GLES30
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

class SnapshotManager(
    private val context: Context,
    private val onStatus: (String) -> Unit
) {
    private val ioExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "SnapshotIO")
    }
    private val mainHandler = Handler(Looper.getMainLooper())

    fun captureFromGlFramebuffer(width: Int, height: Int) {
        if (width <= 0 || height <= 0) return
        val pixelBuf = ByteBuffer.allocateDirect(width * height * 4)
            .order(ByteOrder.nativeOrder())
        GLES30.glPixelStorei(GLES30.GL_PACK_ALIGNMENT, 1)
        GLES30.glReadPixels(0, 0, width, height, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, pixelBuf)
        pixelBuf.rewind()

        ioExecutor.execute {
            processAndShareSnapshot(pixelBuf, width, height)
        }
    }

    private fun processAndShareSnapshot(pixelBuf: ByteBuffer, width: Int, height: Int) {
        try {
            val rawBmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            rawBmp.copyPixelsFromBuffer(pixelBuf)

            val flipMatrix = Matrix().apply { setScale(1f, -1f) }
            val flipped = Bitmap.createBitmap(rawBmp, 0, 0, width, height, flipMatrix, false)
            rawBmp.recycle()

            val mutable = flipped.copy(Bitmap.Config.ARGB_8888, true)
            flipped.recycle()

            drawWatermark(mutable, width, height)

            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            val fileName = "ManiVR_$stamp.jpg"

            saveToMediaStore(mutable, fileName)

            val cacheDir = File(context.cacheDir, "snapshots").apply { mkdirs() }
            cleanupOldCacheFiles(cacheDir)
            val shareFile = File(cacheDir, fileName)
            FileOutputStream(shareFile).use { out ->
                mutable.compress(Bitmap.CompressFormat.JPEG, 92, out)
            }
            mutable.recycle()

            val shareUri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                shareFile
            )

            mainHandler.post {
                onStatus("Snapshot saved: Pictures/ManiVRVision/$fileName")
                val shareIntent = Intent(Intent.ACTION_SEND).apply {
                    type = "image/jpeg"
                    putExtra(Intent.EXTRA_STREAM, shareUri)
                    putExtra(Intent.EXTRA_TEXT, "Captured in Mani VR Vision")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                val chooser = Intent.createChooser(shareIntent, "Share VR Snapshot").apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                runCatching { context.startActivity(chooser) }
            }
        } catch (e: Exception) {
            mainHandler.post {
                onStatus("Snapshot failed: ${e.message?.take(32)}")
            }
        }
    }

    private fun drawWatermark(bmp: Bitmap, width: Int, height: Int) {
        val canvas = Canvas(bmp)
        val textSizePx = (height * 0.026f).coerceIn(18f, 44f)
        val pad = textSizePx * 0.9f
        val text = "Mani VR Vision"

        val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(150, 0, 0, 0)
            textSize = textSizePx
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            textAlign = Paint.Align.RIGHT
        }
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(190, 220, 245, 255)
            textSize = textSizePx
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            textAlign = Paint.Align.RIGHT
        }

        val x = width - pad
        val y = height - pad
        canvas.drawText(text, x + 2f, y + 2f, shadowPaint)
        canvas.drawText(text, x, y, textPaint)
    }

    private fun saveToMediaStore(bmp: Bitmap, fileName: String) {
        val resolver = context.contentResolver
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
                put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/ManiVRVision")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return
            resolver.openOutputStream(uri)?.use { out ->
                bmp.compress(Bitmap.CompressFormat.JPEG, 92, out)
            }
            values.clear()
            values.put(MediaStore.Images.Media.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
        } else {
            @Suppress("DEPRECATION")
            val dir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES),
                "ManiVRVision"
            ).apply { mkdirs() }
            val file = File(dir, fileName)
            FileOutputStream(file).use { out ->
                bmp.compress(Bitmap.CompressFormat.JPEG, 92, out)
            }
        }
    }

    private fun cleanupOldCacheFiles(dir: File) {
        val files = dir.listFiles()?.sortedByDescending { it.lastModified() } ?: return
        files.drop(6).forEach { it.delete() }
    }

    fun release() {
        ioExecutor.shutdown()
    }
}
