package com.manivr.vision.engine

import android.Manifest
import android.app.Activity
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class InVrScreenRecorder(
    private val context: Context,
    private val vrPrefs: VrPrefs,
    private val onStatusToast: (String) -> Unit
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val projectionManager =
        context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager

    @Volatile
    var isRecording: Boolean = false
        private set

    @Volatile
    var elapsedSeconds: Int = 0
        private set

    var onStateChanged: ((Boolean) -> Unit)? = null

    private var mediaProjection: MediaProjection? = null
    private var mediaRecorder: MediaRecorder? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var outputUri: Uri? = null
    private var outputPfd: ParcelFileDescriptor? = null
    private var legacyOutputFile: File? = null

    private val tickerRunnable = object : Runnable {
        override fun run() {
            if (!isRecording) return
            elapsedSeconds++
            onStateChanged?.invoke(true)
            mainHandler.postDelayed(this, 1000L)
        }
    }

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            mainHandler.post {
                if (isRecording) {
                    stopRecording()
                }
            }
        }
    }

    fun isMicAudioEnabled(): Boolean = vrPrefs.isRecorderMicEnabled()

    fun toggleMicAudio(): Boolean {
        val next = !vrPrefs.isRecorderMicEnabled()
        vrPrefs.setRecorderMicEnabled(next)
        onStatusToast(if (next) "Recorder Audio: Mic ON" else "Recorder Audio: Silent")
        return next
    }

    fun createCaptureIntent(): Intent = projectionManager.createScreenCaptureIntent()

    fun startWithProjectionResult(resultCode: Int, data: Intent) {
        if (resultCode != Activity.RESULT_OK) {
            onStatusToast("Screen recording permission cancelled")
            return
        }
        if (isRecording) return

        RecordingForegroundService.onForegroundReady = {
            mainHandler.post {
                beginProjectionSession(resultCode, data)
            }
        }
        val svcIntent = Intent(context, RecordingForegroundService::class.java)
        ContextCompat.startForegroundService(context, svcIntent)
    }

    private fun beginProjectionSession(resultCode: Int, data: Intent) {
        val started = runCatching {
            val projection = projectionManager.getMediaProjection(resultCode, data)
                ?: throw IllegalStateException("MediaProjection unavailable")
            mediaProjection = projection
            projection.registerCallback(projectionCallback, mainHandler)

            val width = 1920
            val height = 1080
            val densityDpi = context.resources.displayMetrics.densityDpi.coerceAtLeast(160)

            val hasMicPerm = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.RECORD_AUDIO
            ) == PackageManager.PERMISSION_GRANTED
            val recordMic = vrPrefs.isRecorderMicEnabled() && hasMicPerm

            val recorder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                MediaRecorder(context)
            } else {
                @Suppress("DEPRECATION")
                MediaRecorder()
            }
            mediaRecorder = recorder

            if (recordMic) {
                recorder.setAudioSource(MediaRecorder.AudioSource.MIC)
            }
            recorder.setVideoSource(MediaRecorder.VideoSource.SURFACE)
            recorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)

            prepareOutputTarget(recorder)

            recorder.setVideoEncoder(MediaRecorder.VideoEncoder.H264)
            recorder.setVideoSize(width, height)
            recorder.setVideoFrameRate(30)
            recorder.setVideoEncodingBitRate(12_000_000)

            if (recordMic) {
                recorder.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                recorder.setAudioSamplingRate(44100)
                recorder.setAudioEncodingBitRate(128_000)
            }

            recorder.prepare()

            virtualDisplay = projection.createVirtualDisplay(
                "ManiVR_Recorder",
                width,
                height,
                densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                recorder.surface,
                null,
                mainHandler
            )

            recorder.start()
            isRecording = true
            elapsedSeconds = 0
            mainHandler.removeCallbacks(tickerRunnable)
            mainHandler.postDelayed(tickerRunnable, 1000L)
            onStateChanged?.invoke(true)
            val audioTag = if (recordMic) "Mic" else "Video-only"
            onStatusToast("Recording 1080p30 ($audioTag) -> Movies/ManiVRVision")
        }

        if (started.isFailure) {
            cleanupResources(deletePending = true)
            stopForegroundService()
            onStatusToast("Screen recording failed to start")
        }
    }

    private fun prepareOutputTarget(recorder: MediaRecorder) {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val fileName = "ManiVR_$stamp.mp4"

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, fileName)
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                put(
                    MediaStore.Video.Media.RELATIVE_PATH,
                    "${Environment.DIRECTORY_MOVIES}/ManiVRVision"
                )
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
            val uri = context.contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
                ?: throw IllegalStateException("MediaStore insert failed")
            outputUri = uri
            val pfd = context.contentResolver.openFileDescriptor(uri, "w")
                ?: throw IllegalStateException("Cannot open MediaStore descriptor")
            outputPfd = pfd
            recorder.setOutputFile(pfd.fileDescriptor)
        } else {
            @Suppress("DEPRECATION")
            val dir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES),
                "ManiVRVision"
            )
            if (!dir.exists()) dir.mkdirs()
            val file = File(dir, fileName)
            legacyOutputFile = file
            recorder.setOutputFile(file.absolutePath)
        }
    }

    fun stopRecording() {
        if (!isRecording && mediaProjection == null && mediaRecorder == null) return
        isRecording = false
        mainHandler.removeCallbacks(tickerRunnable)

        runCatching { mediaRecorder?.stop() }
        cleanupResources(deletePending = false)
        finalizeMediaStoreEntry()
        stopForegroundService()

        elapsedSeconds = 0
        onStateChanged?.invoke(false)
        onStatusToast("Saved MP4 to Movies/ManiVRVision")
    }

    private fun finalizeMediaStoreEntry() {
        val uri = outputUri ?: return
        outputUri = null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            runCatching {
                val values = ContentValues().apply {
                    put(MediaStore.Video.Media.IS_PENDING, 0)
                }
                context.contentResolver.update(uri, values, null, null)
            }
        }
    }

    private fun cleanupResources(deletePending: Boolean) {
        runCatching { mediaRecorder?.reset() }
        runCatching { mediaRecorder?.release() }
        mediaRecorder = null

        runCatching { virtualDisplay?.release() }
        virtualDisplay = null

        runCatching { mediaProjection?.unregisterCallback(projectionCallback) }
        runCatching { mediaProjection?.stop() }
        mediaProjection = null

        runCatching { outputPfd?.close() }
        outputPfd = null

        if (deletePending) {
            outputUri?.let { uri ->
                runCatching { context.contentResolver.delete(uri, null, null) }
            }
            outputUri = null
            legacyOutputFile?.let { file ->
                if (file.exists()) file.delete()
            }
        }
        legacyOutputFile = null
    }

    private fun stopForegroundService() {
        val stopIntent = Intent(context, RecordingForegroundService::class.java).apply {
            action = RecordingForegroundService.ACTION_STOP
        }
        runCatching { context.startService(stopIntent) }
    }

    fun formattedElapsed(): String {
        val mins = elapsedSeconds / 60
        val secs = elapsedSeconds % 60
        return String.format(Locale.US, "%02d:%02d", mins, secs)
    }

    fun release() {
        RecordingForegroundService.onForegroundReady = null
        if (isRecording) {
            stopRecording()
        } else {
            cleanupResources(deletePending = true)
            stopForegroundService()
        }
    }
}
