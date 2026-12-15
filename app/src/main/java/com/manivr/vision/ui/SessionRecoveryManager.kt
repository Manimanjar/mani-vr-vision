package com.manivr.vision.ui

import android.net.Uri
import android.os.Handler
import android.os.Looper
import com.manivr.vision.browser.SpatialBrowserPanel
import com.manivr.vision.cinema.CinemaPlayerManager
import com.manivr.vision.engine.SpatialRenderer
import com.manivr.vision.engine.VrPrefs
import org.json.JSONArray
import org.json.JSONObject

class SessionRecoveryManager(
    private val renderer: SpatialRenderer,
    private val vrPrefs: VrPrefs,
    private val cinemaManager: CinemaPlayerManager,
    private val browserPanel: SpatialBrowserPanel
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val trackedBrowserTabs = ArrayList<String>()

    @Volatile
    var activeVideoUri: String? = null
        private set

    fun trackVideoUri(uriOrUrl: String?) {
        activeVideoUri = uriOrUrl?.takeIf { it.isNotBlank() }
    }

    fun clearActiveVideo() {
        activeVideoUri = null
    }

    fun recordBrowserTab(url: String?) {
        val clean = url?.trim().orEmpty()
        if (clean.isEmpty() || clean == "about:blank") return
        synchronized(trackedBrowserTabs) {
            trackedBrowserTabs.remove(clean)
            trackedBrowserTabs.add(0, clean)
            while (trackedBrowserTabs.size > MAX_TABS) {
                trackedBrowserTabs.removeAt(trackedBrowserTabs.lastIndex)
            }
        }
    }

    fun saveSnapshot() {
        val openPanels = JSONArray()
        for (p in renderer.getAllPanels()) {
            if (p.visible && p.id != OnboardingTutorialOverlay.PANEL_ID) {
                openPanels.put(p.id)
            }
        }

        val liveBrowserUrl = browserPanel.host.getWebViewUrlSync()
            ?.takeIf { it.isNotBlank() && it != "about:blank" }
            ?: vrPrefs.getLastBrowserUrl()
        if (browserPanel.panel.visible) {
            recordBrowserTab(liveBrowserUrl)
        }

        val tabsArr = JSONArray()
        synchronized(trackedBrowserTabs) {
            for (t in trackedBrowserTabs) tabsArr.put(t)
        }

        val videoUri = if (cinemaManager.isVideoActive) activeVideoUri else null
        val videoPos = if (cinemaManager.isVideoActive) cinemaManager.getCurrentPositionMs() else 0L

        val obj = JSONObject().apply {
            put("openPanels", openPanels)
            put("browserUrl", liveBrowserUrl)
            put("browserTabs", tabsArr)
            put("browserVisible", browserPanel.panel.visible)
            put("videoUri", videoUri ?: "")
            put("videoPosMs", videoPos.coerceAtLeast(0L))
            put("savedAtMs", System.currentTimeMillis())
        }
        vrPrefs.saveSessionRecoveryJson(obj.toString())
    }

    fun getSavedTabs(): List<String> {
        val raw = vrPrefs.loadSessionRecoveryJson() ?: return emptyList()
        val out = ArrayList<String>()
        runCatching {
            val arr = JSONObject(raw).optJSONArray("browserTabs") ?: return@runCatching
            for (i in 0 until arr.length()) {
                val u = arr.optString(i)
                if (u.isNotBlank()) out.add(u)
            }
        }
        return out
    }

    fun restoreIfEnabled(
        onAttachKnownPanels: () -> Unit,
        onStatusToast: (String) -> Unit
    ) {
        if (!renderer.config.restoreSessionOnLaunch) return
        val raw = vrPrefs.loadSessionRecoveryJson() ?: return

        val json = runCatching { JSONObject(raw) }.getOrNull() ?: return
        val panelsArr = json.optJSONArray("openPanels")
        var restoredSomething = false

        if (panelsArr != null) {
            val visibleSet = HashSet<String>()
            for (i in 0 until panelsArr.length()) {
                val id = panelsArr.optString(i)
                if (id.isNotBlank()) visibleSet.add(id)
            }
            for (p in renderer.getAllPanels()) {
                if (visibleSet.contains(p.id)) {
                    p.visible = true
                    restoredSomething = true
                }
            }
            onAttachKnownPanels()
        }

        val tabsArr = json.optJSONArray("browserTabs")
        if (tabsArr != null) {
            synchronized(trackedBrowserTabs) {
                trackedBrowserTabs.clear()
                for (i in 0 until tabsArr.length()) {
                    val t = tabsArr.optString(i)
                    if (t.isNotBlank()) trackedBrowserTabs.add(t)
                }
            }
        }

        val browserVisible = json.optBoolean("browserVisible", false)
        val browserUrl = json.optString("browserUrl", "")
        if (browserVisible && browserUrl.isNotBlank()) {
            restoredSomething = true
            mainHandler.postDelayed({
                browserPanel.openUrl(browserUrl, sideBySide = false)
            }, 250L)
        }

        val videoUri = json.optString("videoUri", "").trim()
        val videoPosMs = json.optLong("videoPosMs", 0L).coerceAtLeast(0L)
        if (videoUri.isNotEmpty()) {
            restoredSomething = true
            activeVideoUri = videoUri
            mainHandler.postDelayed({
                runCatching {
                    val lower = videoUri.lowercase()
                    if (lower.startsWith("http://") || lower.startsWith("https://") || lower.startsWith("rtsp://")) {
                        cinemaManager.playUrl(videoUri)
                    } else {
                        cinemaManager.playUri(Uri.parse(videoUri))
                    }
                    if (videoPosMs > 1500L) {
                        mainHandler.postDelayed({
                            if (cinemaManager.isVideoActive) {
                                cinemaManager.seekToMs(videoPosMs)
                            }
                        }, 900L)
                    }
                }.onFailure {
                    clearActiveVideo()
                    onStatusToast("Could not restore previous local video (permission expired)")
                }
            }, 350L)
        }

        if (restoredSomething) {
            onStatusToast("Restored previous VR session")
        }
    }

    companion object {
        private const val MAX_TABS = 8
    }
}
