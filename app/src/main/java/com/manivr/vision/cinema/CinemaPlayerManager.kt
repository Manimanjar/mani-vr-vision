package com.manivr.vision.cinema

import android.content.ContentUris
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.text.CueGroup
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import com.manivr.vision.engine.ProjectionMode
import com.manivr.vision.engine.SpatialPanel
import com.manivr.vision.engine.SpatialRenderer
import com.manivr.vision.engine.VrPrefs
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.min

data class LocalVideoItem(
    val uri: Uri,
    val title: String,
    val folder: String,
    val durationMs: Long,
    val width: Int,
    val height: Int
)

data class MediaTrackInfo(
    val groupIndex: Int,
    val label: String,
    val selected: Boolean
)

@OptIn(UnstableApi::class)
class CinemaPlayerManager(
    private val context: Context,
    private val renderer: SpatialRenderer,
    private val vrPrefs: VrPrefs = VrPrefs(context)
) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val btSyncProcessor = BtSyncAudioProcessor()
    private var pendingResumeCheck = false

    private val resumeSaveTicker = object : Runnable {
        override fun run() {
            if (isVideoActive && isPlaying()) {
                saveCurrentPlaybackPosition()
            }
            mainHandler.postDelayed(this, 5000L)
        }
    }

    val subtitlePanel = SpatialPanel(
        id = SUBTITLE_PANEL_ID,
        yawDeg = 0f,
        pitchDeg = -13f,
        distanceM = 2.94f,
        widthM = 2.5f,
        heightM = 0.42f,
        curvatureDeg = 46f,
        visible = true,
        isTransparent = true
    )

    private var player: ExoPlayer? = null
    private var currentMediaUri: Uri? = null
    private var currentSubtitleUri: Uri? = null
    private var isPlayerInitialized = false

    @Volatile
    var btAudioSyncMs: Int = 0
        private set

    var onPlaybackStateChanged: (() -> Unit)? = null
    var onTracksChanged: (() -> Unit)? = null
    var onError: ((String) -> Unit)? = null
    var onBeforeVideoAttach: (() -> Unit)? = null
    var onReturnedToHome: (() -> Unit)? = null

    @Volatile
    var isVideoActive: Boolean = false
        private set

    init {
        renderer.addSecondaryPanel(subtitlePanel)
    }

    fun ensurePlayer(): ExoPlayer {
        player?.let { return it }

        val renderersFactory = object : DefaultRenderersFactory(context) {
            override fun buildAudioSink(
                context: Context,
                enableFloatOutput: Boolean,
                enableAudioTrackPlaybackParams: Boolean
            ): AudioSink {
                return DefaultAudioSink.Builder(context)
                    .setAudioProcessors(arrayOf(btSyncProcessor))
                    .build()
            }
        }

        val exo = ExoPlayer.Builder(context, renderersFactory).build().apply {
            addListener(object : Player.Listener {
                override fun onCues(cueGroup: CueGroup) {
                    val text = cueGroup.cues
                        .mapNotNull { it.text?.toString()?.trim() }
                        .filter { it.isNotEmpty() }
                        .joinToString("\n")
                    drawSubtitleText(text)
                }

                override fun onTracksChanged(tracks: Tracks) {
                    onTracksChanged?.invoke()
                }

                override fun onPlaybackStateChanged(playbackState: Int) {
                    if (playbackState == Player.STATE_READY && pendingResumeCheck) {
                        pendingResumeCheck = false
                        val uri = currentMediaUri
                        val dur = getDurationMs()
                        if (uri != null && dur > 0L) {
                            val saved = vrPrefs.getVideoResumePosition(uri.toString())
                            if (saved > 5000L && saved < (dur * 95L) / 100L) {
                                player?.seekTo(saved)
                            }
                        }
                    } else if (playbackState == Player.STATE_ENDED) {
                        val endedUri = currentMediaUri
                        if (endedUri != null) {
                            vrPrefs.saveVideoResumePosition(endedUri.toString(), 0L)
                            if (renderer.config.autoNextVideo) {
                                playNextInFolder(endedUri)
                            }
                        }
                    }
                    onPlaybackStateChanged?.invoke()
                }

                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    onPlaybackStateChanged?.invoke()
                }

                override fun onPlayerError(error: PlaybackException) {
                    mainHandler.post {
                        onError?.invoke("Playback error: ${error.errorCodeName}")
                    }
                }
            })
        }
        player = exo
        attachVideoSurface()
        isPlayerInitialized = true
        return exo
    }

    fun attachVideoSurface() {
        if (!isVideoActive) return
        val primary = renderer.getPrimaryPanel() ?: return
        val surf = primary.surface ?: return
        player?.setVideoSurface(surf)
        subtitlePanel.surfaceTexture?.setDefaultBufferSize(1280, 220)
        syncSubtitlePanelPlacement()
    }

    fun syncSubtitlePanelPlacement() {
        val primary = renderer.getPrimaryPanel() ?: return
        subtitlePanel.yawDeg = primary.yawDeg
        subtitlePanel.distanceM = (primary.distanceM - 0.06f).coerceAtLeast(0.8f)
        subtitlePanel.pitchDeg = renderer.primaryTiltDeg - 12.5f * renderer.config.screenScale
        subtitlePanel.widthM = 2.5f * renderer.config.screenScale
        subtitlePanel.heightM = 0.42f * renderer.config.screenScale
        subtitlePanel.curvatureDeg = if (renderer.config.projectionMode == ProjectionMode.FLAT_2D) 0f else 44f
    }

    fun playUri(uri: Uri, saveToRecents: Boolean = false) {
        saveCurrentPlaybackPosition()
        onBeforeVideoAttach?.invoke()
        isVideoActive = true
        val exo = ensurePlayer()
        attachVideoSurface()
        currentMediaUri = uri
        currentSubtitleUri = null
        pendingResumeCheck = true
        if (saveToRecents) {
            saveRecentStream(uri.toString())
        }
        val item = MediaItem.fromUri(uri)
        exo.setMediaItem(item)
        exo.prepare()
        exo.playWhenReady = true
        drawSubtitleText("")
        mainHandler.removeCallbacks(resumeSaveTicker)
        mainHandler.postDelayed(resumeSaveTicker, 5000L)
    }

    fun stopToHome() {
        saveCurrentPlaybackPosition()
        mainHandler.removeCallbacks(resumeSaveTicker)
        isVideoActive = false
        player?.stop()
        player?.clearVideoSurface()
        drawSubtitleText("")
        onReturnedToHome?.invoke()
    }

    fun saveCurrentPlaybackPosition() {
        val uri = currentMediaUri ?: return
        val exo = player ?: return
        val pos = exo.currentPosition
        val dur = exo.duration
        if (pos > 0L && (dur <= 0L || pos < (dur * 95L) / 100L)) {
            vrPrefs.saveVideoResumePosition(uri.toString(), pos)
        } else if (dur > 0L && pos >= (dur * 95L) / 100L) {
            vrPrefs.saveVideoResumePosition(uri.toString(), 0L)
        }
    }

    private fun playNextInFolder(endedUri: Uri) {
        val items = queryLocalVideos()
        val cur = items.firstOrNull { it.uri == endedUri } ?: return
        val folderItems = items.filter { it.folder == cur.folder }
        val idx = folderItems.indexOfFirst { it.uri == endedUri }
        if (idx >= 0 && idx + 1 < folderItems.size) {
            val next = folderItems[idx + 1]
            mainHandler.post { playUri(next.uri) }
        }
    }

    fun playUrl(url: String) {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) return
        playUri(Uri.parse(trimmed), saveToRecents = true)
    }

    fun attachExternalSubtitle(subUri: Uri) {
        val mediaUri = currentMediaUri ?: return
        val exo = ensurePlayer()
        val pos = exo.currentPosition
        val wasPlaying = exo.playWhenReady
        currentSubtitleUri = subUri

        val lower = subUri.toString().lowercase()
        val mime = when {
            lower.endsWith(".vtt") -> MimeTypes.TEXT_VTT
            lower.endsWith(".ass") || lower.endsWith(".ssa") -> MimeTypes.TEXT_SSA
            else -> MimeTypes.APPLICATION_SUBRIP
        }

        val subConfig = MediaItem.SubtitleConfiguration.Builder(subUri)
            .setMimeType(mime)
            .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
            .setLanguage("en")
            .build()

        val item = MediaItem.Builder()
            .setUri(mediaUri)
            .setSubtitleConfigurations(listOf(subConfig))
            .build()

        exo.setMediaItem(item, pos)
        exo.prepare()
        exo.playWhenReady = wasPlaying
    }

    fun togglePlayPause(): Boolean {
        val exo = ensurePlayer()
        val next = !exo.isPlaying
        exo.playWhenReady = next
        return next
    }

    fun seekByMs(deltaMs: Long) {
        val exo = player ?: return
        val target = (exo.currentPosition + deltaMs).coerceIn(0L, exo.duration.coerceAtLeast(0L))
        exo.seekTo(target)
        btSyncProcessor.onSeekOrOffsetChanged()
    }

    fun seekToMs(positionMs: Long) {
        val exo = player ?: return
        exo.seekTo(positionMs.coerceIn(0L, exo.duration.coerceAtLeast(0L)))
        btSyncProcessor.onSeekOrOffsetChanged()
    }

    fun setPlaybackSpeed(speed: Float) {
        val exo = ensurePlayer()
        exo.playbackParameters = PlaybackParameters(speed.coerceIn(0.5f, 2.0f))
    }

    fun setBtAudioSyncMs(offsetMs: Int): Int {
        val clamped = ((offsetMs.coerceIn(-500, 500) + if (offsetMs >= 0) 12 else -12) / 25) * 25
        btAudioSyncMs = clamped.coerceIn(-500, 500)
        btSyncProcessor.setOffsetMs(btAudioSyncMs)
        return btAudioSyncMs
    }

    fun isPlaying(): Boolean = player?.isPlaying == true
    fun getCurrentPositionMs(): Long = player?.currentPosition ?: 0L
    fun getDurationMs(): Long = player?.duration?.takeIf { it != C.TIME_UNSET } ?: 0L
    fun getPlaybackSpeed(): Float = player?.playbackParameters?.speed ?: 1.0f

    fun getAudioTracks(): List<MediaTrackInfo> = listTracksOfType(C.TRACK_TYPE_AUDIO)
    fun getSubtitleTracks(): List<MediaTrackInfo> = listTracksOfType(C.TRACK_TYPE_TEXT)

    private fun listTracksOfType(trackType: Int): List<MediaTrackInfo> {
        val tracks = player?.currentTracks ?: return emptyList()
        val list = ArrayList<MediaTrackInfo>()
        tracks.groups.forEachIndexed { idx, group ->
            if (group.type == trackType) {
                val fmt = group.getTrackFormat(0)
                val lang = fmt.language ?: "und"
                val label = fmt.label ?: "${lang.uppercase()} #${list.size + 1}"
                list.add(MediaTrackInfo(idx, label, group.isSelected))
            }
        }
        return list
    }

    fun selectTrack(groupIndex: Int, trackType: Int) {
        val exo = player ?: return
        val groups = exo.currentTracks.groups
        if (groupIndex < 0 || groupIndex >= groups.size) return
        val group = groups[groupIndex].mediaTrackGroup
        exo.trackSelectionParameters = exo.trackSelectionParameters
            .buildUpon()
            .setTrackTypeDisabled(trackType, false)
            .setOverrideForType(TrackSelectionOverride(group, 0))
            .build()
    }

    fun disableSubtitles() {
        val exo = player ?: return
        exo.trackSelectionParameters = exo.trackSelectionParameters
            .buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
            .build()
        drawSubtitleText("")
    }

    fun queryLocalVideos(): List<LocalVideoItem> {
        val items = ArrayList<LocalVideoItem>()
        val projection = arrayOf(
            MediaStore.Video.Media._ID,
            MediaStore.Video.Media.DISPLAY_NAME,
            MediaStore.Video.Media.BUCKET_DISPLAY_NAME,
            MediaStore.Video.Media.DURATION,
            MediaStore.Video.Media.WIDTH,
            MediaStore.Video.Media.HEIGHT
        )
        val sortOrder = "${MediaStore.Video.Media.DATE_MODIFIED} DESC"
        try {
            context.contentResolver.query(
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                projection,
                null,
                null,
                sortOrder
            )?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media._ID)
                val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DISPLAY_NAME)
                val bucketCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.BUCKET_DISPLAY_NAME)
                val durCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DURATION)
                val wCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.WIDTH)
                val hCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.HEIGHT)

                while (cursor.moveToNext()) {
                    val id = cursor.getLong(idCol)
                    val uri = ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, id)
                    items.add(
                        LocalVideoItem(
                            uri = uri,
                            title = cursor.getString(nameCol) ?: "Video $id",
                            folder = cursor.getString(bucketCol) ?: "Storage",
                            durationMs = cursor.getLong(durCol),
                            width = cursor.getInt(wCol),
                            height = cursor.getInt(hCol)
                        )
                    )
                }
            }
        } catch (_: SecurityException) {
            // Permission not granted yet
        }
        return items
    }

    fun getRecentStreams(): List<String> {
        val raw = prefs.getString(KEY_RECENT_STREAMS, "") ?: ""
        return raw.split("\n").map { it.trim() }.filter { it.isNotEmpty() }
    }

    private fun saveRecentStream(url: String) {
        val updated = (listOf(url) + getRecentStreams().filter { it != url }).take(12)
        prefs.edit().putString(KEY_RECENT_STREAMS, updated.joinToString("\n")).apply()
    }

    private fun drawSubtitleText(text: String) {
        mainHandler.post {
            val surf = subtitlePanel.surface ?: return@post
            try {
                val canvas: Canvas = surf.lockCanvas(null)
                canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
                if (text.isNotEmpty()) {
                    val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = Color.BLACK
                        style = Paint.Style.STROKE
                        strokeWidth = 8f
                        textSize = 44f
                        textAlign = Paint.Align.CENTER
                    }
                    val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = Color.WHITE
                        style = Paint.Style.FILL
                        textSize = 44f
                        textAlign = Paint.Align.CENTER
                    }
                    val lines = text.split("\n").take(3)
                    val lineH = 52f
                    val startY = canvas.height - 28f - (lines.size - 1) * lineH
                    lines.forEachIndexed { idx, line ->
                        val y = startY + idx * lineH
                        canvas.drawText(line, canvas.width * 0.5f, y, strokePaint)
                        canvas.drawText(line, canvas.width * 0.5f, y, fillPaint)
                    }
                }
                surf.unlockCanvasAndPost(canvas)
            } catch (_: Exception) {
            }
        }
    }

    fun pausePlayback() {
        saveCurrentPlaybackPosition()
        player?.pause()
    }

    fun release() {
        saveCurrentPlaybackPosition()
        mainHandler.removeCallbacks(resumeSaveTicker)
        player?.release()
        player = null
        isPlayerInitialized = false
    }

    /**
     * AudioProcessor implementing -500ms..+500ms Bluetooth A/V sync offset.
     */
    private class BtSyncAudioProcessor : BaseAudioProcessor() {
        @Volatile
        private var offsetMs: Int = 0

        private var bytesPerFrame: Int = 4
        private var configuredSampleRate: Int = 48000
        private var delayBuffer: ByteArray = ByteArray(0)
        private var delayWritePos: Int = 0
        private var delaySizeBytes: Int = 0
        private var pendingDropBytes: Int = 0

        fun setOffsetMs(ms: Int) {
            offsetMs = ms
            recalculateBuffers()
        }

        fun onSeekOrOffsetChanged() {
            recalculateBuffers()
        }

        private fun recalculateBuffers() {
            val ms = offsetMs
            if (ms > 0) {
                val frames = (configuredSampleRate.toLong() * ms / 1000L).toInt().coerceAtLeast(0)
                val targetBytes = frames * bytesPerFrame
                if (delayBuffer.size < targetBytes) {
                    delayBuffer = ByteArray(targetBytes)
                } else {
                    delayBuffer.fill(0)
                }
                delaySizeBytes = targetBytes
                delayWritePos = 0
                pendingDropBytes = 0
            } else if (ms < 0) {
                delaySizeBytes = 0
                delayWritePos = 0
                val frames = (configuredSampleRate.toLong() * (-ms) / 1000L).toInt().coerceAtLeast(0)
                pendingDropBytes = frames * bytesPerFrame
            } else {
                delaySizeBytes = 0
                delayWritePos = 0
                pendingDropBytes = 0
            }
        }

        override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
            if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT) {
                return AudioProcessor.AudioFormat.NOT_SET
            }
            bytesPerFrame = (inputAudioFormat.channelCount * 2).coerceAtLeast(2)
            configuredSampleRate = inputAudioFormat.sampleRate.coerceAtLeast(8000)
            recalculateBuffers()
            return inputAudioFormat
        }

        override fun queueInput(inputBuffer: ByteBuffer) {
            var remaining = inputBuffer.remaining()
            if (remaining == 0) return

            // Negative offset: drop initial audio samples on frame boundaries to advance audio
            if (pendingDropBytes > 0) {
                val drop = min(remaining, pendingDropBytes)
                val alignedDrop = (drop / bytesPerFrame) * bytesPerFrame
                if (alignedDrop > 0) {
                    inputBuffer.position(inputBuffer.position() + alignedDrop)
                    pendingDropBytes -= alignedDrop
                    remaining = inputBuffer.remaining()
                    if (remaining == 0) return
                }
            }

            // Zero offset: pass through directly
            val dSize = delaySizeBytes
            if (dSize <= 0) {
                val out = replaceOutputBuffer(remaining)
                out.put(inputBuffer)
                out.flip()
                return
            }

            // Positive offset: ring-buffer delay
            val out = replaceOutputBuffer(remaining)
            while (inputBuffer.hasRemaining()) {
                val oldByte = delayBuffer[delayWritePos]
                delayBuffer[delayWritePos] = inputBuffer.get()
                out.put(oldByte)
                delayWritePos++
                if (delayWritePos >= dSize) delayWritePos = 0
            }
            out.flip()
        }

        override fun onFlush() {
            recalculateBuffers()
        }

        override fun onReset() {
            delayBuffer = ByteArray(0)
            delaySizeBytes = 0
            delayWritePos = 0
            pendingDropBytes = 0
        }
    }

    companion object {
        const val SUBTITLE_PANEL_ID = "cinema_subtitles"
        private const val PREFS_NAME = "mani_vr_cinema_prefs"
        private const val KEY_RECENT_STREAMS = "cinema_recent_streams"
    }
}
