package com.manivr.vision.browser

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.PermissionRequest
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.Toast
import com.manivr.vision.engine.SpatialPanel
import com.manivr.vision.engine.SpatialRenderer
import com.manivr.vision.engine.SpatialSnapper
import com.manivr.vision.engine.VrPrefs
import com.manivr.vision.ui.SpatialUiStyle
import com.manivr.vision.ui.VirtualPanelHost
import java.io.ByteArrayInputStream

class SpatialBrowserPanel(
    private val context: Context,
    private val renderer: SpatialRenderer,
    private val vrPrefs: VrPrefs = VrPrefs(context)
) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    var onLayoutChanged: (() -> Unit)? = null
    var onToggleTheater: (() -> Unit)? = null

    val panel = SpatialPanel(
        id = PANEL_ID,
        yawDeg = 38f,
        pitchDeg = 0f,
        distanceM = 2.6f,
        widthM = 2.15f,
        heightM = 1.35f,
        curvatureDeg = 22f,
        visible = false
    )

    lateinit var host: VirtualPanelHost
        private set

    private var webView: WebView? = null
    private var urlBar: EditText? = null
    private var initialLoadUrl: String = vrPrefs.getLastBrowserUrl()
    private var desktopMode: Boolean = true
    private var adBlockEnabled: Boolean = true
    private var fullscreenContainer: FrameLayout? = null
    private var customView: View? = null
    private var customViewCallback: WebChromeClient.CustomViewCallback? = null
    private var bookmarksRow: LinearLayout? = null

    init {
        renderer.addSecondaryPanel(panel)
        host = VirtualPanelHost(
            appContext = context,
            panel = panel,
            virtualWidth = 1280,
            virtualHeight = 800,
            densityDpi = 220,
            transparentBackground = false
        ) { ctx, panelHost ->
            buildBrowserUi(ctx, panelHost)
        }
    }

    fun attachIfReady() {
        if (panel.surface != null) {
            host.attach()
        }
    }

    fun showFrontOrSide(sideBySide: Boolean = true) {
        panel.visible = true
        if (sideBySide) {
            renderer.getPrimaryPanel()?.let {
                SpatialSnapper.snapSecondaryPanel(it, panel, SpatialSnapper.SnapSide.RIGHT, gapDeg = 4f)
            }
        } else {
            panel.yawDeg = 0f
            panel.pitchDeg = 0f
            panel.distanceM = 2.35f
        }
        attachIfReady()
        onLayoutChanged?.invoke()
    }

    fun openUrl(url: String, sideBySide: Boolean = false) {
        showFrontOrSide(sideBySide = sideBySide)
        vrPrefs.saveLastBrowserUrl(url)
        urlBar?.post {
            loadUrlOrSearch(url)
        }
        if (webView == null) {
            initialLoadUrl = url
        }
    }

    fun playYouTubeId(videoId: String) {
        openUrl("https://m.youtube.com/watch?v=$videoId", sideBySide = false)
    }

    fun hide() {
        panel.visible = false
        onLayoutChanged?.invoke()
    }

    fun toggleVisibility(): Boolean {
        if (panel.visible) {
            hide()
        } else {
            showFrontOrSide(sideBySide = true)
        }
        return panel.visible
    }

    fun release() {
        webView?.destroy()
        webView = null
        host.release()
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun buildBrowserUi(ctx: Context, panelHost: VirtualPanelHost): View {
        val root = FrameLayout(ctx).apply {
            setBackgroundColor(Color.rgb(12, 16, 26))
        }

        val mainCol = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }

        mainCol.addView(
            SpatialUiStyle.buildWindowManipulationBar(
                ctx = ctx,
                title = "Spatial Chromium (Ad-Blocked)",
                panel = panel,
                renderer = renderer,
                onTheaterClick = { onToggleTheater?.invoke() },
                onLayoutChanged = { onLayoutChanged?.invoke() },
                onClose = { hide() }
            )
        )

        // Navigation + URL + UA + AdBlock Bar
        val navBar = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.rgb(20, 27, 42))
            setPadding(10, 6, 10, 6)
        }
        navBar.addView(SpatialUiStyle.pillButton(ctx, "<") { webView?.goBack() })
        navBar.addView(SpatialUiStyle.pillButton(ctx, ">") { webView?.goForward() })
        navBar.addView(SpatialUiStyle.pillButton(ctx, "Reload") { webView?.reload() })

        val urlInput = EditText(ctx).apply {
            setText(initialLoadUrl)
            setTextColor(Color.WHITE)
            setHintTextColor(Color.GRAY)
            hint = "Enter URL or search..."
            textSize = 13f
            setSingleLine(true)
            setBackgroundColor(Color.rgb(32, 40, 60))
            setPadding(14, 8, 14, 8)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                .apply { setMargins(8, 0, 8, 0) }
            setOnClickListener {
                panelHost.showSoftKeyboard(this) { entered -> loadUrlOrSearch(entered) }
            }
        }
        urlBar = urlInput
        navBar.addView(urlInput)

        navBar.addView(SpatialUiStyle.pillButton(ctx, "Keys", accent = true) {
            panelHost.showSoftKeyboard(urlInput) { entered -> loadUrlOrSearch(entered) }
        })

        lateinit var uaBtn: Button
        uaBtn = SpatialUiStyle.pillButton(ctx, "Desktop UA", accent = true) {
            desktopMode = !desktopMode
            uaBtn.text = if (desktopMode) "Desktop UA" else "Mobile UA"
            webView?.settings?.userAgentString = if (desktopMode) DESKTOP_UA else MOBILE_UA
            webView?.reload()
        }
        navBar.addView(uaBtn)

        lateinit var adBtn: Button
        adBtn = SpatialUiStyle.pillButton(ctx, "AdBlock: ON") {
            adBlockEnabled = !adBlockEnabled
            adBtn.text = if (adBlockEnabled) "AdBlock: ON" else "AdBlock: OFF"
        }
        navBar.addView(adBtn)

        navBar.addView(SpatialUiStyle.pillButton(ctx, "External") {
            val currentUrl = webView?.url ?: urlBar?.text?.toString().orEmpty().ifBlank { initialLoadUrl }
            val safeUrl = if (currentUrl.startsWith("http")) currentUrl else "https://$currentUrl"
            runCatching {
                val intent = Intent(Intent.ACTION_VIEW, Uri.parse(safeUrl)).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
            }.onFailure {
                Toast.makeText(context, "No external browser found", Toast.LENGTH_SHORT).show()
            }
        })
        mainCol.addView(navBar)

        // Bookmarks bar
        val bmScroll = HorizontalScrollView(ctx).apply {
            setBackgroundColor(Color.rgb(16, 22, 34))
            isHorizontalScrollBarEnabled = false
        }
        val bmRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(10, 4, 10, 4)
        }
        bookmarksRow = bmRow
        populateBookmarks(ctx, bmRow)
        bmScroll.addView(bmRow)
        mainCol.addView(bmScroll)

        // WebView + Fullscreen container
        val webHolder = FrameLayout(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }
        val fsContainer = FrameLayout(ctx).apply {
            visibility = View.GONE
            setBackgroundColor(Color.BLACK)
        }
        fullscreenContainer = fsContainer

        val wv = WebView(ctx).apply {
            setLayerType(View.LAYER_TYPE_HARDWARE, null)
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                databaseEnabled = true
                mediaPlaybackRequiresUserGesture = false
                allowFileAccess = true
                useWideViewPort = true
                loadWithOverviewMode = true
                builtInZoomControls = true
                displayZoomControls = false
                mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                userAgentString = DESKTOP_UA
            }
            webViewClient = object : WebViewClient() {
                override fun shouldInterceptRequest(
                    view: WebView?,
                    request: WebResourceRequest?
                ): WebResourceResponse? {
                    if (adBlockEnabled) {
                        val host = request?.url?.host?.lowercase()
                        if (host != null && isBlockedAdHost(host)) {
                            return WebResourceResponse(
                                "text/plain",
                                "utf-8",
                                ByteArrayInputStream(ByteArray(0))
                            )
                        }
                    }
                    return super.shouldInterceptRequest(view, request)
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    if (!url.isNullOrBlank()) {
                        urlBar?.setText(url)
                        vrPrefs.saveLastBrowserUrl(url)
                    }
                }
            }
            webChromeClient = object : WebChromeClient() {
                override fun onPermissionRequest(request: PermissionRequest?) {
                    request ?: return
                    val allowed = request.resources.filter {
                        it == PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID ||
                            it == PermissionRequest.RESOURCE_VIDEO_CAPTURE ||
                            it == PermissionRequest.RESOURCE_AUDIO_CAPTURE
                    }.toTypedArray()
                    if (allowed.isNotEmpty()) {
                        request.grant(allowed)
                    } else {
                        request.deny()
                    }
                }

                override fun onShowCustomView(view: View?, callback: CustomViewCallback?) {
                    if (view == null) return
                    customView?.let { fsContainer.removeView(it) }
                    customView = view
                    customViewCallback = callback
                    fsContainer.addView(
                        view,
                        FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT
                        )
                    )
                    fsContainer.visibility = View.VISIBLE
                }

                override fun onHideCustomView() {
                    customView?.let { fsContainer.removeView(it) }
                    customView = null
                    customViewCallback?.onCustomViewHidden()
                    customViewCallback = null
                    fsContainer.visibility = View.GONE
                }
            }
            loadUrl(initialLoadUrl)
        }
        webView = wv

        webHolder.addView(
            wv,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
        webHolder.addView(
            fsContainer,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
        mainCol.addView(webHolder)
        root.addView(mainCol)
        return root
    }

    private fun populateBookmarks(ctx: Context, row: LinearLayout) {
        row.removeAllViews()
        val allBookmarks = DEFAULT_BOOKMARKS + loadCustomBookmarks()
        for ((title, url) in allBookmarks) {
            row.addView(SpatialUiStyle.pillButton(ctx, title) {
                loadUrlOrSearch(url)
            })
        }
        row.addView(SpatialUiStyle.pillButton(ctx, "+ Bookmark", accent = true) {
            val currentUrl = webView?.url ?: urlBar?.text?.toString().orEmpty()
            if (currentUrl.startsWith("http")) {
                val hostLabel = Uri.parse(currentUrl).host?.removePrefix("www.") ?: "Saved"
                saveCustomBookmark(hostLabel, currentUrl)
                populateBookmarks(ctx, row)
            }
        })
    }

    private fun loadUrlOrSearch(input: String) {
        val raw = input.trim()
        if (raw.isEmpty()) return
        val targetUrl = when {
            raw.startsWith("http://") || raw.startsWith("https://") -> raw
            raw.contains(".") && !raw.contains(" ") -> "https://$raw"
            else -> "https://www.google.com/search?q=${Uri.encode(raw)}"
        }
        urlBar?.setText(targetUrl)
        vrPrefs.saveLastBrowserUrl(targetUrl)
        webView?.loadUrl(targetUrl)
    }

    private fun loadCustomBookmarks(): List<Pair<String, String>> {
        val raw = prefs.getString(KEY_BOOKMARKS, "") ?: ""
        return raw.split("\n").mapNotNull { line ->
            val parts = line.split("|", limit = 2)
            if (parts.size == 2 && parts[1].startsWith("http")) parts[0] to parts[1] else null
        }
    }

    private fun saveCustomBookmark(label: String, url: String) {
        val existing = loadCustomBookmarks().filter { it.second != url }
        val updated = (existing + (label to url)).takeLast(12)
        val serialized = updated.joinToString("\n") { "${it.first}|${it.second}" }
        prefs.edit().putString(KEY_BOOKMARKS, serialized).apply()
    }

    private fun isBlockedAdHost(host: String): Boolean {
        if (AD_DOMAINS.contains(host)) return true
        var idx = host.indexOf('.')
        while (idx != -1) {
            val parent = host.substring(idx + 1)
            if (AD_DOMAINS.contains(parent)) return true
            idx = host.indexOf('.', idx + 1)
        }
        return false
    }

    companion object {
        const val PANEL_ID = "spatial_browser"
        private const val PREFS_NAME = "mani_vr_browser_prefs"
        private const val KEY_BOOKMARKS = "custom_bookmarks"

        private const val DESKTOP_UA =
            "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"
        private const val MOBILE_UA =
            "Mozilla/5.0 (Linux; Android 14; Poco X4 Pro 5G) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"

        private val DEFAULT_BOOKMARKS = listOf(
            "YouTube" to "https://www.youtube.com",
            "Wikipedia" to "https://en.wikipedia.org",
            "Maps" to "https://www.google.com/maps",
            "Hacker News" to "https://news.ycombinator.com",
            "Spotify Web" to "https://open.spotify.com",
            "TradingView" to "https://www.tradingview.com",
            "JioHotstar" to "https://www.hotstar.com",
            "Netflix" to "https://www.netflix.com",
            "Prime Video" to "https://www.primevideo.com",
            "Google" to "https://www.google.com"
        )

        private val AD_DOMAINS = hashSetOf(
            "doubleclick.net",
            "googlesyndication.com",
            "googleadservices.com",
            "adservice.google.com",
            "pagead2.googlesyndication.com",
            "ads.youtube.com",
            "taboola.com",
            "outbrain.com",
            "criteo.com",
            "pubmatic.com",
            "rubiconproject.com",
            "openx.net",
            "adnxs.com",
            "moatads.com",
            "scorecardresearch.com",
            "quantserve.com",
            "amazon-adsystem.com",
            "analytics.twitter.com",
            "ads.yahoo.com",
            "adcolony.com",
            "applovin.com",
            "unityads.unity3d.com",
            "branch.io",
            "adjust.com",
            "appsflyer.com",
            "chartbeat.com",
            "hotjar.com",
            "mixpanel.com",
            "omtrdc.net"
        )
    }
}
