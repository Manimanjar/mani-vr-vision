package com.manivr.vision.cinema

import android.content.ContentUris
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.RectF
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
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
import java.io.BufferedReader
import java.io.InputStreamReader
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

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

data class TimedSubtitleCue(
    val startMs: Long,
    var endMs: Long,
    val text: String
)

enum class SleepTimerOption(val label: String, val minutes: Int) {
    OFF("Off", 0),
    MIN_15("15m", 15),
    MIN_30("30m", 30),
    MIN_45("45m", 45),
    MIN_60("60m", 60),
    END_OF_VIDEO("End of Video", -1)
}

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

    val audioEnhancer = AudioEnhancerController()

    private val resumeSaveTicker = object : Runnable {
        override fun run() {
            if (isVideoActive && isPlaying()) {
                saveCurrentPlaybackPosition()
            }
            mainHandler.postDelayed(this, 5000L)
        }
    }

    private val fastLoopAndSubTicker = object : Runnable {
        override fun run() {
            if (isVideoActive) {
                val exo = player
                if (exo != null && exo.isPlaying) {
                    val pos = exo.currentPosition
                    if (loopAMs >= 0L && loopBMs > loopAMs + 200L && pos >= loopBMs) {
                        exo.seekTo(loopAMs)
                        btSyncProcessor.onSeekOrOffsetChanged()
                    }
                }
                val syncSec = renderer.config.subtitleSyncSec
                if (!subtitlesDisabled && (abs(syncSec) > 0.01f || externalParsedCues.isNotEmpty())) {
                    updateSyncedSubtitleDisplay()
                }
                checkSleepTimerDeadline()
            }
            mainHandler.postDelayed(this, 80L)
        }
    }

    val subtitlePanel = SpatialPanel(
        id = SUBTITLE_PANEL_ID,
        yawDeg = 0f,
        pitchDeg = -13f,
        distanceM = 2.94f,
        widthM = 2.5f,
        heightM = 0.48f,
        curvatureDeg = 46f,
        visible = true,
        isTransparent = true
    )

    private var player: ExoPlayer? = null
    private var currentMediaUri: Uri? = null
    private var currentSubtitleUri: Uri? = null
    private var isPlayerInitialized = false
    private var lastAutoDetectedMode: ProjectionMode? = null

    // Subtitle timing sync state
    private val externalParsedCues = ArrayList<TimedSubtitleCue>()
    private val recordedEmbeddedCues = ArrayList<TimedSubtitleCue>()
    private var lastDisplayedSubText: String = ""
    private var subtitlesDisabled: Boolean = false

    // A-B Loop state
    @Volatile
    var loopAMs: Long = -1L
        private set

    @Volatile
    var loopBMs: Long = -1L
        private set

    // Sleep timer state
    @Volatile
    var sleepTimerOption: SleepTimerOption = SleepTimerOption.OFF
        private set

    @Volatile
    var sleepDeadlineMs: Long = 0L
        private set

    @Volatile
    var isSleepingDimmed: Boolean = false
        private set

    private var sleepFadeStep: Int = 0
    private val sleepFadeRunnable = object : Runnable {
        override fun run() {
            sleepFadeStep++
            val t = (sleepFadeStep / 30f).coerceIn(0f, 1f)
            renderer.sleepDimFactor = 1f - t
            if (t < 1f && isSleepingDimmed) {
                mainHandler.postDelayed(this, 50L)
            }
        }
    }

    @Volatile
    var btAudioSyncMs: Int = 0
        private set

    var onPlaybackStateChanged: (() -> Unit)? = null
    var onTracksChanged: (() -> Unit)? = null
    var onError: ((String) -> Unit)? = null
    var onBeforeVideoAttach: (() -> Unit)? = null
    var onReturnedToHome: (() -> Unit)? = null
    var onProjectionAutoDetected: ((ProjectionMode) -> Unit)? = null
    var onSleepWakeLockChanged: ((releaseWakeLock: Boolean) -> Unit)? = null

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
                override fun onAudioSessionIdChanged(audioSessionId: Int) {
                    audioEnhancer.attachToSession(audioSessionId)
                }

                override fun onVideoSizeChanged(videoSize: VideoSize) {
                    if (videoSize.width > 0 && videoSize.height > 0) {
                        val ratio = (videoSize.width * videoSize.pixelWidthHeightRatio) / videoSize.height
                        renderer.videoAspectRatio = ratio.coerceIn(0.4f, 3.0f)
                    }
                }

                override fun onCues(cueGroup: CueGroup) {
                    if (subtitlesDisabled) return
                    val text = cueGroup.cues
                        .mapNotNull { it.text?.toString()?.trim() }
                        .filter { it.isNotEmpty() }
                        .joinToString("\n")

                    val posMs = player?.currentPosition ?: 0L
                    recordEmbeddedCue(posMs, text)

                    if (externalParsedCues.isEmpty() && abs(renderer.config.subtitleSyncSec) <= 0.01f) {
                        drawSubtitleText(text)
                    }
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
                        }
                        if (sleepTimerOption == SleepTimerOption.END_OF_VIDEO) {
                            triggerSleepFadeOut()
                            onPlaybackStateChanged?.invoke()
                            return
                        }
                        if (endedUri != null && renderer.config.autoNextVideo) {
                            playNextInFolder(endedUri)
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
        if (exo.audioSessionId != C.AUDIO_SESSION_ID_UNSET && exo.audioSessionId != 0) {
            audioEnhancer.attachToSession(exo.audioSessionId)
        }
        attachVideoSurface()
        isPlayerInitialized = true
        return exo
    }

    fun attachVideoSurface() {
        if (!isVideoActive) return
        val primary = renderer.getPrimaryPanel() ?: return
        val surf = primary.surface ?: return
        player?.setVideoSurface(surf)
        subtitlePanel.surfaceTexture?.setDefaultBufferSize(1280, 260)
        syncSubtitlePanelPlacement()
    }

    fun syncSubtitlePanelPlacement() {
        val primary = renderer.getPrimaryPanel() ?: return
        subtitlePanel.yawDeg = primary.yawDeg
        subtitlePanel.distanceM = (primary.distanceM - 0.06f).coerceAtLeast(0.8f)
        subtitlePanel.pitchDeg = renderer.primaryTiltDeg - 12.5f * renderer.config.screenScale +
            renderer.config.subtitleOffsetPitchDeg
        subtitlePanel.widthM = 2.6f * renderer.config.screenScale
        subtitlePanel.heightM = 0.48f * renderer.config.screenScale
        subtitlePanel.curvatureDeg = if (renderer.config.projectionMode == ProjectionMode.FLAT_2D) 0f else 44f
    }

    fun playUri(uri: Uri, saveToRecents: Boolean = false, explicitTitle: String? = null) {
        wakeFromSleep()
        saveCurrentPlaybackPosition()
        onBeforeVideoAttach?.invoke()
        isVideoActive = true
        clearABLoop()
        externalParsedCues.clear()
        recordedEmbeddedCues.clear()
        subtitlesDisabled = false
        renderer.videoAspectRatio = 16f / 9f

        val labelForDetection = explicitTitle ?: resolveDisplayName(uri) ?: uri.toString()
        applyAutoStereoDetection(labelForDetection, uri.toString())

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
        mainHandler.removeCallbacks(fastLoopAndSubTicker)
        mainHandler.postDelayed(fastLoopAndSubTicker, 80L)
    }

    fun stopToHome() {
        wakeFromSleep()
        saveCurrentPlaybackPosition()
        clearABLoop()
        mainHandler.removeCallbacks(resumeSaveTicker)
        mainHandler.removeCallbacks(fastLoopAndSubTicker)
        isVideoActive = false
        player?.stop()
        player?.clearVideoSurface()
        drawSubtitleText("")
        onReturnedToHome?.invoke()
    }

    // --- Auto Stereo Format Detection ---

    fun detectProjectionMode(nameOrUrl: String): ProjectionMode? {
        val low = nameOrUrl.lowercase()
        return when {
            Regex("(^|[._\\-/\\s\\[\\(])(vr360|360)([._\\-/\\s\\]\\)]|$)").containsMatchIn(low) ->
                ProjectionMode.VR_360
            Regex("(^|[._\\-/\\s\\[\\(])(vr180|180x180)([._\\-/\\s\\]\\)]|$)").containsMatchIn(low) ->
                ProjectionMode.VR_180
            Regex("(^|[._\\-/\\s\\[\\(])(3d-sbs|hsbs|sbs|lr)([._\\-/\\s\\]\\)]|$)").containsMatchIn(low) ->
                ProjectionMode.SBS_3D
            Regex("(^|[._\\-/\\s\\[\\(])(ou|tb|tab)([._\\-/\\s\\]\\)]|$)").containsMatchIn(low) ->
                ProjectionMode.OU_3D
            else -> null
        }
    }

    private fun applyAutoStereoDetection(title: String, rawUri: String) {
        val detected = detectProjectionMode(title) ?: detectProjectionMode(rawUri)
        if (detected != null) {
            lastAutoDetectedMode = detected
            if (renderer.config.projectionMode != detected) {
                val updated = renderer.config.copy(projectionMode = detected)
                renderer.updateConfig(updated)
                vrPrefs.save(updated)
                syncSubtitlePanelPlacement()
                onProjectionAutoDetected?.invoke(detected)
            }
        } else if (lastAutoDetectedMode != null) {
            lastAutoDetectedMode = null
            if (renderer.config.projectionMode != ProjectionMode.CURVED_IMAX) {
                val updated = renderer.config.copy(projectionMode = ProjectionMode.CURVED_IMAX)
                renderer.updateConfig(updated)
                vrPrefs.save(updated)
                syncSubtitlePanelPlacement()
                onProjectionAutoDetected?.invoke(ProjectionMode.CURVED_IMAX)
            }
        }
    }

    fun setManualProjectionMode(mode: ProjectionMode) {
        lastAutoDetectedMode = null
        val next = renderer.config.copy(projectionMode = mode)
        renderer.updateConfig(next)
        vrPrefs.save(next)
        syncSubtitlePanelPlacement()
    }

    // --- A-B Loop Controls ---

    fun setLoopA(): Long {
        val pos = getCurrentPositionMs()
        loopAMs = pos
        if (loopBMs in 0L..pos) {
            loopBMs = -1L
        }
        return loopAMs
    }

    fun setLoopB(): Long {
        val pos = getCurrentPositionMs()
        if (loopAMs < 0L) {
            loopAMs = 0L
        }
        if (pos > loopAMs + 200L) {
            loopBMs = pos
        }
        return loopBMs
    }

    fun clearABLoop() {
        loopAMs = -1L
        loopBMs = -1L
    }

    // --- Sleep Timer Controls ---

    fun setSleepTimer(option: SleepTimerOption) {
        sleepTimerOption = option
        sleepDeadlineMs = if (option.minutes > 0) {
            System.currentTimeMillis() + option.minutes * 60_000L
        } else {
            0L
        }
        if (option == SleepTimerOption.OFF) {
            wakeFromSleep()
        }
    }

    fun getSleepRemainingSec(): Long {
        if (sleepTimerOption.minutes <= 0 || sleepDeadlineMs <= 0L) return 0L
        return ((sleepDeadlineMs - System.currentTimeMillis()) / 1000L).coerceAtLeast(0L)
    }

    private fun checkSleepTimerDeadline() {
        if (sleepTimerOption.minutes > 0 && sleepDeadlineMs > 0L && !isSleepingDimmed) {
            if (System.currentTimeMillis() >= sleepDeadlineMs) {
                triggerSleepFadeOut()
            }
        }
    }

    private fun triggerSleepFadeOut() {
        isSleepingDimmed = true
        sleepTimerOption = SleepTimerOption.OFF
        sleepDeadlineMs = 0L
        pausePlayback()
        sleepFadeStep = 0
        mainHandler.removeCallbacks(sleepFadeRunnable)
        mainHandler.post(sleepFadeRunnable)
        onSleepWakeLockChanged?.invoke(true)
    }

    fun wakeFromSleep() {
        if (isSleepingDimmed || renderer.sleepDimFactor < 0.99f) {
            isSleepingDimmed = false
            mainHandler.removeCallbacks(sleepFadeRunnable)
            renderer.sleepDimFactor = 1.0f
            onSleepWakeLockChanged?.invoke(false)
        }
    }

    // --- Pro Subtitle Controls & Timing Sync ---

    fun setSubtitleSyncSec(sec: Float): Float {
        val snapped = ((sec.coerceIn(-10f, 10f) * 4f).roundToInt() / 4f).coerceIn(-10f, 10f)
        val updated = renderer.config.copy(subtitleSyncSec = snapped)
        renderer.updateConfig(updated)
        vrPrefs.save(updated)
        updateSyncedSubtitleDisplay(forceRedraw = true)
        return snapped
    }

    fun refreshSubtitleStyle() {
        syncSubtitlePanelPlacement()
        drawSubtitleText(lastDisplayedSubText, forceRedraw = true)
    }

    private fun recordEmbeddedCue(posMs: Long, text: String) {
        if (recordedEmbeddedCues.isNotEmpty()) {
            val prev = recordedEmbeddedCues.last()
            if (prev.endMs == Long.MAX_VALUE) {
                prev.endMs = max(prev.startMs + 200L, posMs)
            }
        }
        if (text.isNotEmpty()) {
            if (recordedEmbeddedCues.size >= 600) {
                recordedEmbeddedCues.removeAt(0)
            }
            recordedEmbeddedCues.add(TimedSubtitleCue(posMs, Long.MAX_VALUE, text))
        }
    }

    private fun updateSyncedSubtitleDisplay(forceRedraw: Boolean = false) {
        val exo = player ?: return
        val syncMs = (renderer.config.subtitleSyncSec * 1000f).roundToInt().toLong()
        val lookupMs = exo.currentPosition - syncMs
        val source = if (externalParsedCues.isNotEmpty()) externalParsedCues else recordedEmbeddedCues
        val matched = source.lastOrNull { lookupMs in it.startMs..it.endMs }?.text ?: ""
        if (forceRedraw || matched != lastDisplayedSubText) {
            drawSubtitleText(matched, forceRedraw = forceRedraw)
        }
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
            mainHandler.post { playUri(next.uri, explicitTitle = next.title) }
        }
    }

    fun playUrl(url: String) {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) return
        playUri(Uri.parse(trimmed), saveToRecents = true, explicitTitle = trimmed)
    }

    fun attachExternalSubtitle(subUri: Uri) {
        val mediaUri = currentMediaUri ?: return
        val exo = ensurePlayer()
        val pos = exo.currentPosition
        val wasPlaying = exo.playWhenReady
        currentSubtitleUri = subUri
        subtitlesDisabled = false

        parseExternalSubtitleCues(subUri)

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

    private fun parseExternalSubtitleCues(subUri: Uri) {
        externalParsedCues.clear()
        try {
            context.contentResolver.openInputStream(subUri)?.use { stream ->
                val lines = BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).readLines()
                val timeRegex = Regex(
                    "(\\d{1,2}:)?\\d{2}:\\d{2}[,.]\\d{3}\\s*-->\\s*(\\d{1,2}:)?\\d{2}:\\d{2}[,.]\\d{3}"
                )
                var i = 0
                while (i < lines.size) {
                    val line = lines[i].trim()
                    if (timeRegex.containsMatchIn(line)) {
                        val parts = line.split("-->")
                        if (parts.size == 2) {
                            val start = parseTimestampMs(parts[0].trim())
                            val end = parseTimestampMs(parts[1].trim().substringBefore(' '))
                            val textLines = ArrayList<String>()
                            i++
                            while (i < lines.size && lines[i].trim().isNotEmpty()) {
                                val cleaned = lines[i].replace(Regex("<[^>]+>"), "").trim()
                                if (cleaned.isNotEmpty()) textLines.add(cleaned)
                                i++
                            }
                            if (start >= 0L && end > start && textLines.isNotEmpty()) {
                                externalParsedCues.add(
                                    TimedSubtitleCue(start, end, textLines.joinToString("\n"))
                                )
                            }
                        }
                    }
                    i++
                }
            }
        } catch (_: Exception) {
            externalParsedCues.clear()
        }
    }

    private fun parseTimestampMs(raw: String): Long {
        val norm = raw.replace(',', '.').trim()
        val secAndMs = norm.split('.')
        val hms = secAndMs[0].split(':')
        val ms = secAndMs.getOrNull(1)?.take(3)?.padEnd(3, '0')?.toLongOrNull() ?: 0L
        return when (hms.size) {
            3 -> {
                val h = hms[0].toLongOrNull() ?: return -1L
                val m = hms[1].toLongOrNull() ?: return -1L
                val s = hms[2].toLongOrNull() ?: return -1L
                ((h * 3600L) + (m * 60L) + s) * 1000L + ms
            }
            2 -> {
                val m = hms[0].toLongOrNull() ?: return -1L
                val s = hms[1].toLongOrNull() ?: return -1L
                ((m * 60L) + s) * 1000L + ms
            }
            else -> -1L
        }
    }

    fun togglePlayPause(): Boolean {
        wakeFromSleep()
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
        if (trackType == C.TRACK_TYPE_TEXT) {
            subtitlesDisabled = false
        }
        val group = groups[groupIndex].mediaTrackGroup
        exo.trackSelectionParameters = exo.trackSelectionParameters
            .buildUpon()
            .setTrackTypeDisabled(trackType, false)
            .setOverrideForType(TrackSelectionOverride(group, 0))
            .build()
    }

    fun disableSubtitles() {
        subtitlesDisabled = true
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

    /**
     * Pure Android SDK DocumentsContract query for USB OTG / SAF folders.
     */
    fun querySafTreeVideos(treeUri: Uri): List<LocalVideoItem> {
        val items = ArrayList<LocalVideoItem>()
        try {
            val rootDocId = DocumentsContract.getTreeDocumentId(treeUri)
            collectSafTreeVideos(treeUri, rootDocId, items, depth = 0)
        } catch (_: Exception) {
        }
        return items
    }

    private fun collectSafTreeVideos(
        treeUri: Uri,
        parentDocId: String,
        out: MutableList<LocalVideoItem>,
        depth: Int
    ) {
        if (depth > 3 || out.size >= 120) return
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE
        )
        context.contentResolver.query(childrenUri, projection, null, null, null)?.use { c ->
            val idIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
            val nameIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
            val mimeIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
            while (c.moveToNext() && out.size < 120) {
                val docId = if (idIdx >= 0) c.getString(idIdx) ?: continue else continue
                val name = if (nameIdx >= 0) c.getString(nameIdx) ?: "File" else "File"
                val mime = if (mimeIdx >= 0) c.getString(mimeIdx) ?: "" else ""
                if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                    collectSafTreeVideos(treeUri, docId, out, depth + 1)
                } else if (mime.startsWith("video/") || isVideoExtension(name)) {
                    val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
                    out.add(
                        LocalVideoItem(
                            uri = docUri,
                            title = name,
                            folder = "USB OTG / SAF",
                            durationMs = 0L,
                            width = 0,
                            height = 0
                        )
                    )
                }
            }
        }
    }

    private fun isVideoExtension(name: String): Boolean {
        val low = name.lowercase()
        return low.endsWith(".mp4") || low.endsWith(".mkv") || low.endsWith(".webm") ||
            low.endsWith(".mov") || low.endsWith(".avi") || low.endsWith(".m4v") ||
            low.endsWith(".ts") || low.endsWith(".m3u8")
    }

    private fun resolveDisplayName(uri: Uri): String? {
        if (uri.scheme == "file") return uri.lastPathSegment
        if (uri.scheme != "content") return uri.lastPathSegment
        return try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        } catch (_: Exception) {
            uri.lastPathSegment
        }
    }

    fun getRecentStreams(): List<String> {
        val raw = prefs.getString(KEY_RECENT_STREAMS, "") ?: ""
        return raw.split("\n").map { it.trim() }.filter { it.isNotEmpty() }
    }

    private fun saveRecentStream(url: String) {
        val updated = (listOf(url) + getRecentStreams().filter { it != url }).take(12)
        prefs.edit().putString(KEY_RECENT_STREAMS, updated.joinToString("\n")).apply()
    }

    private fun drawSubtitleText(text: String, forceRedraw: Boolean = false) {
        if (!forceRedraw && text == lastDisplayedSubText && text.isNotEmpty()) return
        lastDisplayedSubText = text
        mainHandler.post {
            val surf = subtitlePanel.surface ?: return@post
            try {
                val cfg = renderer.config
                val fontSizePx = (cfg.subtitleFontSizeSp.coerceIn(14f, 42f) * 1.65f)
                val boxOpacity = cfg.subtitleBoxOpacity.coerceIn(0f, 0.85f)

                val canvas: Canvas = surf.lockCanvas(null)
                canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
                if (text.isNotEmpty()) {
                    val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = Color.BLACK
                        style = Paint.Style.STROKE
                        strokeWidth = (fontSizePx * 0.16f).coerceIn(4f, 10f)
                        textSize = fontSizePx
                        textAlign = Paint.Align.CENTER
                    }
                    val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = Color.WHITE
                        style = Paint.Style.FILL
                        textSize = fontSizePx
                        textAlign = Paint.Align.CENTER
                    }
                    val lines = text.split("\n").take(3)
                    val lineH = fontSizePx * 1.20f
                    val totalH = lines.size * lineH
                    val startY = (canvas.height - 20f - (lines.size - 1) * lineH).coerceAtLeast(fontSizePx + 8f)

                    if (boxOpacity > 0.01f) {
                        var maxW = 0f
                        for (ln in lines) {
                            maxW = max(maxW, fillPaint.measureText(ln))
                        }
                        val padX = 28f
                        val padY = 14f
                        val rect = RectF(
                            canvas.width * 0.5f - maxW * 0.5f - padX,
                            startY - fontSizePx - padY * 0.5f,
                            canvas.width * 0.5f + maxW * 0.5f + padX,
                            startY - fontSizePx + totalH + padY
                        )
                        val boxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                            color = Color.argb((boxOpacity * 255f).roundToInt().coerceIn(0, 220), 6, 8, 14)
                            style = Paint.Style.FILL
                        }
                        canvas.drawRoundRect(rect, 18f, 18f, boxPaint)
                    }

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
        mainHandler.removeCallbacks(fastLoopAndSubTicker)
        mainHandler.removeCallbacks(sleepFadeRunnable)
        audioEnhancer.release()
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

            val dSize = delaySizeBytes
            if (dSize <= 0) {
                val out = replaceOutputBuffer(remaining)
                out.put(inputBuffer)
                out.flip()
                return
            }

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
