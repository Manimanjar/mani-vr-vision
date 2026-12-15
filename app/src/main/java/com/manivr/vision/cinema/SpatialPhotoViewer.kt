package com.manivr.vision.cinema

import android.content.ContentUris
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.opengl.GLES30
import android.opengl.GLUtils
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import java.util.concurrent.Executors
import kotlin.math.max
import kotlin.math.roundToInt

data class LocalPhotoItem(
    val uri: Uri,
    val title: String,
    val folder: String,
    val width: Int,
    val height: Int
)

/**
 * 360° & 3D SBS Spatial Photo Viewer.
 * Queries MediaStore.Images.Media grouped by folder, downsamples safely to <=4096px,
 * and uploads to an OpenGL GL_TEXTURE_2D for curved gallery, 3D SBS, VR180, or 360° dome rendering.
 */
class SpatialPhotoViewer(private val context: Context) {

    enum class PhotoViewMode(val label: String) {
        CURVED_2D("2D Curved"),
        SBS_3D("3D SBS"),
        VR_180("VR180"),
        PANORAMA_360("360° Dome")
    }

    private val decodeExecutor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile
    var isPhotoActive: Boolean = false
        private set

    @Volatile
    var viewMode: PhotoViewMode = PhotoViewMode.CURVED_2D
        private set

    @Volatile
    var zoom: Float = 1.0f
        private set

    @Volatile
    var panX: Float = 0.0f
        private set

    @Volatile
    var panY: Float = 0.0f
        private set

    @Volatile
    var photoAspectRatio: Float = 16f / 9f
        private set

    @Volatile
    var slideshowSec: Int = 0
        private set

    @Volatile
    var currentPhotos: List<LocalPhotoItem> = emptyList()
        private set

    @Volatile
    var currentIndex: Int = -1
        private set

    @Volatile
    var glTextureId: Int = 0
        private set

    private val pendingLock = Any()
    private var pendingBitmap: Bitmap? = null
    private var pendingReleaseTexture = false
    private var loadGeneration: Int = 0

    var onBeforePhotoOpen: (() -> Unit)? = null
    var onPhotoStateChanged: (() -> Unit)? = null
    var onError: ((String) -> Unit)? = null

    private val slideshowRunnable = object : Runnable {
        override fun run() {
            if (isPhotoActive && slideshowSec > 0 && currentPhotos.size > 1) {
                nextPhoto()
                mainHandler.postDelayed(this, slideshowSec * 1000L)
            }
        }
    }

    fun queryPhotosGroupedByFolder(): Map<String, List<LocalPhotoItem>> {
        val list = queryAllPhotos()
        return list.groupBy { it.folder }
    }

    fun queryAllPhotos(): List<LocalPhotoItem> {
        val items = ArrayList<LocalPhotoItem>()
        val projection = arrayOf(
            MediaStore.Images.Media._ID,
            MediaStore.Images.Media.DISPLAY_NAME,
            MediaStore.Images.Media.BUCKET_DISPLAY_NAME,
            MediaStore.Images.Media.WIDTH,
            MediaStore.Images.Media.HEIGHT
        )
        val sortOrder = "${MediaStore.Images.Media.DATE_MODIFIED} DESC"
        try {
            context.contentResolver.query(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                projection,
                null,
                null,
                sortOrder
            )?.use { c ->
                val idCol = c.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
                val nameCol = c.getColumnIndexOrThrow(MediaStore.Images.Media.DISPLAY_NAME)
                val bucketCol = c.getColumnIndexOrThrow(MediaStore.Images.Media.BUCKET_DISPLAY_NAME)
                val wCol = c.getColumnIndexOrThrow(MediaStore.Images.Media.WIDTH)
                val hCol = c.getColumnIndexOrThrow(MediaStore.Images.Media.HEIGHT)
                while (c.moveToNext()) {
                    val id = c.getLong(idCol)
                    val uri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id)
                    items.add(
                        LocalPhotoItem(
                            uri = uri,
                            title = c.getString(nameCol) ?: "Photo $id",
                            folder = c.getString(bucketCol) ?: "Photos",
                            width = c.getInt(wCol),
                            height = c.getInt(hCol)
                        )
                    )
                }
            }
        } catch (_: SecurityException) {
        }
        return items
    }

    fun openPhotoList(photos: List<LocalPhotoItem>, startIndex: Int) {
        if (photos.isEmpty()) return
        currentPhotos = photos
        val idx = startIndex.coerceIn(0, photos.lastIndex)
        openPhotoAt(idx)
    }

    fun openPhotoAt(index: Int) {
        val list = currentPhotos
        if (list.isEmpty()) return
        val clamped = ((index % list.size) + list.size) % list.size
        currentIndex = clamped
        val item = list[clamped]

        onBeforePhotoOpen?.invoke()
        isPhotoActive = true
        resetZoomAndPan()
        autoDetectModeForPhoto(item)
        decodeAndQueuePhoto(item.uri)
        rescheduleSlideshow()
        onPhotoStateChanged?.invoke()
    }

    fun nextPhoto() {
        if (currentPhotos.isEmpty()) return
        openPhotoAt(currentIndex + 1)
    }

    fun prevPhoto() {
        if (currentPhotos.isEmpty()) return
        openPhotoAt(currentIndex - 1)
    }

    fun setViewMode(mode: PhotoViewMode) {
        viewMode = mode
        onPhotoStateChanged?.invoke()
    }

    fun adjustZoom(scaleFactor: Float) {
        setZoom(zoom * scaleFactor)
    }

    fun setZoom(newZoom: Float) {
        zoom = newZoom.coerceIn(1.0f, 4.0f)
        clampPan()
        onPhotoStateChanged?.invoke()
    }

    fun panBy(deltaU: Float, deltaV: Float) {
        if (zoom <= 1.01f) return
        panX += deltaU / zoom
        panY += deltaV / zoom
        clampPan()
    }

    fun resetZoomAndPan() {
        zoom = 1.0f
        panX = 0f
        panY = 0f
    }

    fun setSlideshowInterval(seconds: Int) {
        slideshowSec = seconds.coerceAtLeast(0)
        rescheduleSlideshow()
        onPhotoStateChanged?.invoke()
    }

    fun closePhotoMode() {
        isPhotoActive = false
        slideshowSec = 0
        mainHandler.removeCallbacks(slideshowRunnable)
        synchronized(pendingLock) {
            pendingBitmap?.recycle()
            pendingBitmap = null
            pendingReleaseTexture = true
        }
        onPhotoStateChanged?.invoke()
    }

    fun currentPhotoTitle(): String? =
        currentPhotos.getOrNull(currentIndex)?.title

    private fun rescheduleSlideshow() {
        mainHandler.removeCallbacks(slideshowRunnable)
        if (isPhotoActive && slideshowSec > 0 && currentPhotos.size > 1) {
            mainHandler.postDelayed(slideshowRunnable, slideshowSec * 1000L)
        }
    }

    private fun clampPan() {
        val maxPan = ((zoom - 1f) / (2f * zoom)).coerceAtLeast(0f)
        panX = panX.coerceIn(-maxPan, maxPan)
        panY = panY.coerceIn(-maxPan, maxPan)
    }

    private fun autoDetectModeForPhoto(item: LocalPhotoItem) {
        val low = item.title.lowercase()
        viewMode = when {
            low.contains("vr360") || low.contains("360") || low.contains("pano") ||
                (item.width > 0 && item.height > 0 && item.width >= item.height * 2 && low.contains("equi")) ->
                PhotoViewMode.PANORAMA_360
            low.contains("vr180") || low.contains("180x180") ->
                PhotoViewMode.VR_180
            low.contains("3d-sbs") || low.contains("hsbs") || low.contains("sbs") ->
                PhotoViewMode.SBS_3D
            else -> PhotoViewMode.CURVED_2D
        }
    }

    private fun decodeAndQueuePhoto(uri: Uri) {
        val gen = synchronized(pendingLock) { ++loadGeneration }
        decodeExecutor.execute {
            try {
                val bmp = decodeDownsampledBitmap(uri, MAX_TEXTURE_DIM) ?: return@execute
                val aspect = (bmp.width.toFloat() / bmp.height.coerceAtLeast(1)).coerceIn(0.4f, 3.2f)
                synchronized(pendingLock) {
                    if (gen != loadGeneration || !isPhotoActive) {
                        bmp.recycle()
                        return@execute
                    }
                    pendingBitmap?.recycle()
                    pendingBitmap = bmp
                    photoAspectRatio = aspect
                }
            } catch (e: Exception) {
                mainHandler.post {
                    onError?.invoke("Photo load error: ${e.message ?: "decode failed"}")
                }
            }
        }
    }

    private fun decodeDownsampledBitmap(uri: Uri, maxDim: Int): Bitmap? {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use { stream ->
            BitmapFactory.decodeStream(stream, null, opts)
        }
        val rawW = opts.outWidth
        val rawH = opts.outHeight
        if (rawW <= 0 || rawH <= 0) return null

        var sample = 1
        while (max(rawW / sample, rawH / sample) > maxDim) {
            sample *= 2
        }

        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        var decoded = context.contentResolver.openInputStream(uri)?.use { stream ->
            BitmapFactory.decodeStream(stream, null, decodeOpts)
        } ?: return null

        // Enforce strict <= 4096px cap to prevent Adreno 619 OOM
        val maxEdge = max(decoded.width, decoded.height)
        if (maxEdge > maxDim) {
            val scale = maxDim.toFloat() / maxEdge.toFloat()
            val nw = (decoded.width * scale).roundToInt().coerceAtLeast(1)
            val nh = (decoded.height * scale).roundToInt().coerceAtLeast(1)
            val scaled = Bitmap.createScaledBitmap(decoded, nw, nh, true)
            if (scaled !== decoded) {
                decoded.recycle()
                decoded = scaled
            }
        }

        val rotDeg = readExifRotationDeg(uri)
        if (rotDeg != 0f) {
            val mat = Matrix().apply { postRotate(rotDeg) }
            val rotated = Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, mat, true)
            if (rotated !== decoded) {
                decoded.recycle()
                decoded = rotated
            }
        }
        return decoded
    }

    private fun readExifRotationDeg(uri: Uri): Float {
        return try {
            context.contentResolver.openInputStream(uri)?.use { stream ->
                val exif = ExifInterface(stream)
                when (exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                    ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                    ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                    ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                    else -> 0f
                }
            } ?: 0f
        } catch (_: Exception) {
            0f
        }
    }

    /**
     * Must be called on the OpenGL thread before drawing the photo texture.
     */
    fun syncTextureOnGlThread(): Int {
        var bmpToUpload: Bitmap? = null
        var shouldDelete = false
        synchronized(pendingLock) {
            if (pendingReleaseTexture) {
                shouldDelete = true
                pendingReleaseTexture = false
            }
            if (pendingBitmap != null) {
                bmpToUpload = pendingBitmap
                pendingBitmap = null
            }
        }

        if (shouldDelete && glTextureId != 0) {
            GLES30.glDeleteTextures(1, intArrayOf(glTextureId), 0)
            glTextureId = 0
        }

        val bmp = bmpToUpload
        if (bmp != null) {
            if (glTextureId == 0) {
                val ids = IntArray(1)
                GLES30.glGenTextures(1, ids, 0)
                glTextureId = ids[0]
            }
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, glTextureId)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR_MIPMAP_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
            GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, bmp, 0)
            GLES30.glGenerateMipmap(GLES30.GL_TEXTURE_2D)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
            bmp.recycle()
        }

        return glTextureId
    }

    fun releaseGl() {
        if (glTextureId != 0) {
            GLES30.glDeleteTextures(1, intArrayOf(glTextureId), 0)
            glTextureId = 0
        }
        synchronized(pendingLock) {
            pendingBitmap?.recycle()
            pendingBitmap = null
        }
    }

    fun release() {
        mainHandler.removeCallbacks(slideshowRunnable)
        decodeExecutor.shutdownNow()
        synchronized(pendingLock) {
            pendingBitmap?.recycle()
            pendingBitmap = null
        }
    }

    companion object {
        private const val MAX_TEXTURE_DIM = 4096
    }
}
