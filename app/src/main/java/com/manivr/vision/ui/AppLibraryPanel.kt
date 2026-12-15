package com.manivr.vision.ui

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.manivr.vision.apps.LaunchableAppInfo
import com.manivr.vision.apps.ShizukuAppRunner
import com.manivr.vision.browser.SpatialBrowserPanel
import com.manivr.vision.engine.SpatialPanel
import com.manivr.vision.engine.SpatialRenderer
import com.manivr.vision.engine.VrPrefs
import org.json.JSONArray
import org.json.JSONObject

class AppLibraryPanel(
    private val uiContext: Context,
    private val panel: SpatialPanel,
    private val host: VirtualPanelHost,
    private val renderer: SpatialRenderer,
    private val vrPrefs: VrPrefs,
    private val shizukuAppRunner: ShizukuAppRunner,
    private val browserPanel: SpatialBrowserPanel,
    private val onLaunchNativeModule: (String) -> Unit,
    private val onToggleTheater: (String) -> Unit,
    private val onLayoutChanged: () -> Unit,
    private val onClose: () -> Unit
) : LinearLayout(uiContext) {

    enum class AppKind(val badge: String) {
        VR_NATIVE("VR"),
        ANDROID_APP("Android"),
        WEB_APP("Web")
    }

    enum class SortMode(val label: String) {
        RECENT("Recent"),
        AZ("A-Z"),
        CUSTOM("Custom")
    }

    data class CustomFolder(
        val id: String,
        var name: String,
        val appIds: MutableList<String> = mutableListOf()
    )

    data class LibraryEntry(
        val id: String,
        val label: String,
        val subtitle: String,
        val kind: AppKind,
        val icon: Drawable? = null,
        val androidInfo: LaunchableAppInfo? = null,
        val webUrl: String? = null
    )

    private val mainHandler = Handler(Looper.getMainLooper())

    private var sortMode: SortMode = loadSortMode()
    private var selectedCategory: String = CAT_ALL
    private var searchQuery: String = ""
    private var assigningEntryId: String? = null
    private var showFolderEditor: Boolean = false
    private var renamingFolderId: String? = null

    private val favorites = HashSet<String>(vrPrefs.getAppFavorites())
    private val recentsMap = loadRecentsMap()
    private val customOrder = loadCustomOrder()
    private val folders = loadFolders()

    private var cachedEntries: List<LibraryEntry> = emptyList()

    private lateinit var shizukuStatusTv: TextView
    private lateinit var sortBtn: Button
    private lateinit var searchInput: EditText
    private lateinit var filterTabsRow: LinearLayout
    private lateinit var folderControlBar: LinearLayout
    private lateinit var folderEditorBox: LinearLayout
    private lateinit var folderNameInput: EditText
    private lateinit var appsListContainer: LinearLayout

    init {
        orientation = VERTICAL
        background = SpatialUiStyle.glassPanelDrawable()

        addView(
            SpatialUiStyle.buildWindowManipulationBar(
                ctx = uiContext,
                title = "App Library  •  Horizon Spatial Drawer",
                panel = panel,
                renderer = renderer,
                onTheaterClick = {
                    val targetId = if (shizukuAppRunner.appPanel.visible) {
                        ShizukuAppRunner.PANEL_ID
                    } else {
                        panel.id
                    }
                    onToggleTheater(targetId)
                },
                onLayoutChanged = onLayoutChanged,
                onClose = onClose
            )
        )

        addView(buildShizukuBar())
        addView(buildSearchAndSortBar())
        addView(buildFilterTabsBar())
        addView(buildFolderControlBar())
        addView(buildFolderEditorBar())

        val scroll = ScrollView(uiContext).apply {
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f)
        }
        appsListContainer = LinearLayout(uiContext).apply {
            orientation = VERTICAL
            setPadding(14, 8, 14, 14)
        }
        scroll.addView(appsListContainer)
        addView(scroll)

        refresh()
    }

    private fun buildShizukuBar(): LinearLayout {
        val bar = LinearLayout(uiContext).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.rgb(18, 25, 39))
            setPadding(14, 6, 14, 6)
        }
        shizukuStatusTv = SpatialUiStyle.labelText(uiContext, "Shizuku: ${shizukuAppRunner.getStatusText()}").apply {
            layoutParams = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
        }
        bar.addView(shizukuStatusTv)
        bar.addView(SpatialUiStyle.pillButton(uiContext, "Connect / Guide", accent = true) {
            shizukuAppRunner.checkAndBind()
            shizukuStatusTv.text = "Shizuku: ${shizukuAppRunner.getStatusText()} — Enable Wireless Debugging -> Start in Shizuku"
        })
        bar.addView(SpatialUiStyle.pillButton(uiContext, "App Back") {
            shizukuAppRunner.sendBackKey()
        })
        bar.addView(SpatialUiStyle.pillButton(uiContext, "Refresh") {
            refresh()
        })
        return bar
    }

    private fun buildSearchAndSortBar(): LinearLayout {
        val row = LinearLayout(uiContext).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(14, 8, 14, 4)
        }

        searchInput = EditText(uiContext).apply {
            hint = "Search VR, Android & Web apps..."
            setTextColor(Color.WHITE)
            setHintTextColor(Color.rgb(150, 166, 194))
            textSize = 13f
            setBackgroundColor(Color.rgb(24, 33, 52))
            setPadding(14, 10, 14, 10)
            layoutParams = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener {
                host.showSoftKeyboard(this) { q ->
                    searchQuery = q
                    renderFilteredList()
                }
            }
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: Editable?) {
                    searchQuery = s?.toString().orEmpty()
                    renderFilteredList()
                }
            })
        }
        row.addView(searchInput)

        row.addView(SpatialUiStyle.pillButton(uiContext, "Keys") {
            host.showSoftKeyboard(searchInput) { q ->
                searchQuery = q
                renderFilteredList()
            }
        })
        row.addView(SpatialUiStyle.pillButton(uiContext, "Clear") {
            searchInput.setText("")
            searchQuery = ""
            renderFilteredList()
        })

        sortBtn = SpatialUiStyle.pillButton(uiContext, "Sort: ${sortMode.label}", accent = true) {
            sortMode = when (sortMode) {
                SortMode.RECENT -> SortMode.AZ
                SortMode.AZ -> SortMode.CUSTOM
                SortMode.CUSTOM -> SortMode.RECENT
            }
            vrPrefs.saveAppSortMode(sortMode.name)
            sortBtn.text = "Sort: ${sortMode.label}"
            renderFilteredList()
        }
        row.addView(sortBtn)

        row.addView(SpatialUiStyle.pillButton(uiContext, "+ Folder") {
            renamingFolderId = null
            showFolderEditor = !showFolderEditor
            folderNameInput.setText("")
            folderEditorBox.visibility = if (showFolderEditor) View.VISIBLE else View.GONE
            if (showFolderEditor) {
                host.showSoftKeyboard(folderNameInput) { name ->
                    commitFolderName(name)
                }
            }
        })
        return row
    }

    private fun buildFilterTabsBar(): LinearLayout {
        val bar = LinearLayout(uiContext).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(12, 2, 12, 4)
        }
        filterTabsRow = bar
        return bar
    }

    private fun buildFolderControlBar(): LinearLayout {
        val bar = LinearLayout(uiContext).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.rgb(22, 32, 50))
            setPadding(14, 4, 14, 4)
            visibility = View.GONE
        }
        folderControlBar = bar
        return bar
    }

    private fun buildFolderEditorBar(): LinearLayout {
        val box = LinearLayout(uiContext).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.rgb(26, 38, 60))
            setPadding(14, 6, 14, 6)
            visibility = View.GONE
        }
        folderNameInput = EditText(uiContext).apply {
            hint = "Folder name (e.g. Media, Games, Work)..."
            setTextColor(Color.WHITE)
            setHintTextColor(Color.GRAY)
            textSize = 12f
            setBackgroundColor(Color.rgb(18, 24, 38))
            setPadding(10, 8, 10, 8)
            layoutParams = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener {
                host.showSoftKeyboard(this) { name -> commitFolderName(name) }
            }
        }
        box.addView(folderNameInput)
        box.addView(SpatialUiStyle.pillButton(uiContext, "Save Folder", accent = true) {
            commitFolderName(folderNameInput.text.toString())
        })
        box.addView(SpatialUiStyle.pillButton(uiContext, "Cancel") {
            showFolderEditor = false
            renamingFolderId = null
            folderEditorBox.visibility = View.GONE
        })
        folderEditorBox = box
        return box
    }

    private fun commitFolderName(rawName: String) {
        val name = rawName.trim()
        if (name.isEmpty()) return
        val targetId = renamingFolderId
        if (targetId != null) {
            folders.firstOrNull { it.id == targetId }?.name = name
        } else {
            val id = "folder_${System.currentTimeMillis()}"
            folders.add(CustomFolder(id = id, name = name))
            selectedCategory = id
        }
        saveFolders()
        showFolderEditor = false
        renamingFolderId = null
        folderEditorBox.visibility = View.GONE
        rebuildFilterTabs()
        renderFilteredList()
    }

    fun refresh() {
        mainHandler.post {
            shizukuStatusTv.text = "Shizuku: ${shizukuAppRunner.getStatusText()}"
            cachedEntries = buildAllEntries()
            ensureCustomOrderContainsAll(cachedEntries)
            rebuildFilterTabs()
            renderFilteredList()
        }
    }

    fun resetOrderAndRefresh() {
        vrPrefs.resetAppLibraryOrder()
        recentsMap.clear()
        customOrder.clear()
        sortMode = SortMode.AZ
        mainHandler.post {
            sortBtn.text = "Sort: ${sortMode.label}"
            refresh()
        }
    }

    private fun buildAllEntries(): List<LibraryEntry> {
        val out = ArrayList<LibraryEntry>()

        // 1. Native VR Modules
        out += listOf(
            LibraryEntry("vr:cinema", "IMAX Cinema", "Native VR • Media3 Player", AppKind.VR_NATIVE),
            LibraryEntry("vr:browser", "Spatial Browser", "Native VR • WebView Panel", AppKind.VR_NATIVE),
            LibraryEntry("vr:youtube", "YouTube VR", "Native VR • Quick Launch", AppKind.VR_NATIVE),
            LibraryEntry("vr:draw", "Air Drawing", "Native VR • 3D Spatial Brush", AppKind.VR_NATIVE),
            LibraryEntry("vr:objects3d", "3D Objects Sandbox", "Native VR • Interactive 3D", AppKind.VR_NATIVE),
            LibraryEntry("vr:popgame", "Balloon Pop Game", "Native VR • 60s Arcade", AppKind.VR_NATIVE),
            LibraryEntry("vr:clock", "Clock Widget", "Native VR • Floating Widget", AppKind.VR_NATIVE),
            LibraryEntry("vr:weather", "Weather Widget", "Native VR • Floating Widget", AppKind.VR_NATIVE),
            LibraryEntry("vr:sticky", "Sticky Notes", "Native VR • 3D Notes (Up to 6)", AppKind.VR_NATIVE),
            LibraryEntry("vr:utilities", "Calculator & Timer", "Native VR • Pomodoro & Calc", AppKind.VR_NATIVE),
            LibraryEntry("vr:record", "In-VR Screen Recorder", "Native VR • 1080p MP4 Capture", AppKind.VR_NATIVE),
            LibraryEntry("vr:guide", "Controls Guide", "Native VR • Quick Reference", AppKind.VR_NATIVE),
            LibraryEntry("vr:settings", "Settings Hub", "Native VR • Optics & System", AppKind.VR_NATIVE),
            LibraryEntry("vr:tutorial", "30s Calibration Tutorial", "Native VR • Walkthrough", AppKind.VR_NATIVE)
        )

        // 2. Curated Spatial Web Apps
        out += listOf(
            LibraryEntry("web:youtube", "YouTube Web", "Web App • m.youtube.com", AppKind.WEB_APP, webUrl = "https://m.youtube.com"),
            LibraryEntry("web:google", "Google Search", "Web App • google.com", AppKind.WEB_APP, webUrl = "https://www.google.com"),
            LibraryEntry("web:github", "GitHub", "Web App • github.com", AppKind.WEB_APP, webUrl = "https://github.com"),
            LibraryEntry("web:wikipedia", "Wikipedia", "Web App • wikipedia.org", AppKind.WEB_APP, webUrl = "https://en.m.wikipedia.org"),
            LibraryEntry("web:reddit", "Reddit", "Web App • reddit.com", AppKind.WEB_APP, webUrl = "https://www.reddit.com"),
            LibraryEntry("web:twitch", "Twitch", "Web App • m.twitch.tv", AppKind.WEB_APP, webUrl = "https://m.twitch.tv"),
            LibraryEntry("web:vimeo", "Vimeo", "Web App • vimeo.com", AppKind.WEB_APP, webUrl = "https://vimeo.com"),
            LibraryEntry("web:archive", "Internet Archive", "Web App • archive.org", AppKind.WEB_APP, webUrl = "https://archive.org")
        )

        // 3. Shizuku Android Apps
        val androidApps = runCatching { shizukuAppRunner.queryLaunchableApps() }.getOrDefault(emptyList())
        for (app in androidApps) {
            out.add(
                LibraryEntry(
                    id = "pkg:${app.packageName}",
                    label = app.label,
                    subtitle = "Android • ${app.packageName}",
                    kind = AppKind.ANDROID_APP,
                    icon = app.icon,
                    androidInfo = app
                )
            )
        }
        return out
    }

    private fun rebuildFilterTabs() {
        filterTabsRow.removeAllViews()
        val builtIn = listOf(
            CAT_ALL to "All",
            CAT_VR to "VR",
            CAT_ANDROID to "Android",
            CAT_WEB to "Web",
            CAT_FAVORITES to "★ Favorites"
        )
        for ((catId, label) in builtIn) {
            filterTabsRow.addView(SpatialUiStyle.pillButton(uiContext, label, accent = selectedCategory == catId) {
                selectedCategory = catId
                rebuildFilterTabs()
                renderFilteredList()
            })
        }
        for (folder in folders) {
            filterTabsRow.addView(
                SpatialUiStyle.pillButton(
                    uiContext,
                    "📁 ${folder.name} (${folder.appIds.size})",
                    accent = selectedCategory == folder.id
                ) {
                    selectedCategory = folder.id
                    rebuildFilterTabs()
                    renderFilteredList()
                }
            )
        }

        val activeFolder = folders.firstOrNull { it.id == selectedCategory }
        folderControlBar.removeAllViews()
        if (activeFolder != null) {
            folderControlBar.visibility = View.VISIBLE
            folderControlBar.addView(
                SpatialUiStyle.labelText(uiContext, "Folder: ${activeFolder.name}").apply {
                    layoutParams = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
                }
            )
            folderControlBar.addView(SpatialUiStyle.pillButton(uiContext, "Rename") {
                renamingFolderId = activeFolder.id
                showFolderEditor = true
                folderNameInput.setText(activeFolder.name)
                folderEditorBox.visibility = View.VISIBLE
                host.showSoftKeyboard(folderNameInput) { name -> commitFolderName(name) }
            })
            folderControlBar.addView(SpatialUiStyle.pillButton(uiContext, "Delete Folder") {
                folders.removeAll { it.id == activeFolder.id }
                saveFolders()
                selectedCategory = CAT_ALL
                rebuildFilterTabs()
                renderFilteredList()
            })
        } else {
            folderControlBar.visibility = View.GONE
        }
    }

    private fun renderFilteredList() {
        appsListContainer.removeAllViews()
        val q = searchQuery.trim().lowercase()
        val activeFolder = folders.firstOrNull { it.id == selectedCategory }

        val filtered = cachedEntries.filter { entry ->
            val catOk = when (selectedCategory) {
                CAT_ALL -> true
                CAT_VR -> entry.kind == AppKind.VR_NATIVE
                CAT_ANDROID -> entry.kind == AppKind.ANDROID_APP
                CAT_WEB -> entry.kind == AppKind.WEB_APP
                CAT_FAVORITES -> favorites.contains(entry.id)
                else -> activeFolder?.appIds?.contains(entry.id) ?: true
            }
            val queryOk = q.isEmpty() ||
                entry.label.lowercase().contains(q) ||
                entry.subtitle.lowercase().contains(q)
            catOk && queryOk
        }

        val sorted = filtered.sortedWith { a, b ->
            val aFav = favorites.contains(a.id)
            val bFav = favorites.contains(b.id)
            if (aFav != bFav) {
                return@sortedWith if (aFav) -1 else 1
            }
            when (sortMode) {
                SortMode.RECENT -> {
                    val ta = recentsMap[a.id] ?: 0L
                    val tb = recentsMap[b.id] ?: 0L
                    if (ta != tb) tb.compareTo(ta) else a.label.lowercase().compareTo(b.label.lowercase())
                }
                SortMode.AZ -> a.label.lowercase().compareTo(b.label.lowercase())
                SortMode.CUSTOM -> {
                    val ia = customOrder.indexOf(a.id).let { if (it < 0) Int.MAX_VALUE else it }
                    val ib = customOrder.indexOf(b.id).let { if (it < 0) Int.MAX_VALUE else it }
                    if (ia != ib) ia.compareTo(ib) else a.label.lowercase().compareTo(b.label.lowercase())
                }
            }
        }

        if (sorted.isEmpty()) {
            appsListContainer.addView(
                SpatialUiStyle.labelText(uiContext, "No matching apps in this view.", 14f).apply {
                    setPadding(10, 18, 10, 18)
                }
            )
            return
        }

        for (entry in sorted) {
            appsListContainer.addView(buildEntryRow(entry, activeFolder))
        }
    }

    private fun buildEntryRow(entry: LibraryEntry, activeFolder: CustomFolder?): LinearLayout {
        val wrapper = LinearLayout(uiContext).apply {
            orientation = VERTICAL
            background = SpatialUiStyle.glassPanelDrawable(
                fillColor = Color.rgb(19, 26, 42),
                strokeColor = Color.argb(80, 94, 210, 255),
                radiusPx = 14f
            )
            setPadding(10, 8, 10, 8)
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                setMargins(0, 4, 0, 4)
            }
        }

        val row = LinearLayout(uiContext).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        if (entry.icon != null) {
            row.addView(ImageView(uiContext).apply {
                setImageDrawable(entry.icon)
                layoutParams = LayoutParams(44, 44).apply { setMargins(0, 0, 12, 0) }
            })
        } else {
            val badgeTv = TextView(uiContext).apply {
                text = entry.kind.badge
                textSize = 11f
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                setTextColor(Color.WHITE)
                background = SpatialUiStyle.glassPanelDrawable(
                    fillColor = if (entry.kind == AppKind.VR_NATIVE) Color.rgb(28, 102, 186) else Color.rgb(26, 126, 114),
                    strokeColor = Color.argb(120, 140, 224, 255),
                    radiusPx = 10f
                )
                layoutParams = LayoutParams(62, 42).apply { setMargins(0, 0, 12, 0) }
            }
            row.addView(badgeTv)
        }

        val info = LinearLayout(uiContext).apply {
            orientation = VERTICAL
            layoutParams = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
        }
        info.addView(TextView(uiContext).apply {
            text = entry.label
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
        })
        info.addView(TextView(uiContext).apply {
            text = entry.subtitle
            textSize = 11f
            setTextColor(Color.rgb(162, 186, 220))
        })
        row.addView(info)

        val isFav = favorites.contains(entry.id)
        row.addView(SpatialUiStyle.pillButton(uiContext, if (isFav) "★" else "☆", accent = isFav) {
            if (favorites.contains(entry.id)) {
                favorites.remove(entry.id)
            } else {
                favorites.add(entry.id)
            }
            vrPrefs.setAppFavorites(favorites)
            renderFilteredList()
        })

        if (sortMode == SortMode.CUSTOM) {
            row.addView(SpatialUiStyle.pillButton(uiContext, "↑") { moveCustomOrder(entry.id, -1) })
            row.addView(SpatialUiStyle.pillButton(uiContext, "↓") { moveCustomOrder(entry.id, 1) })
        }

        if (activeFolder != null) {
            row.addView(SpatialUiStyle.pillButton(uiContext, "Remove") {
                activeFolder.appIds.remove(entry.id)
                saveFolders()
                rebuildFilterTabs()
                renderFilteredList()
            })
        } else if (folders.isNotEmpty()) {
            row.addView(SpatialUiStyle.pillButton(uiContext, "Folder") {
                assigningEntryId = if (assigningEntryId == entry.id) null else entry.id
                renderFilteredList()
            })
        }

        row.addView(SpatialUiStyle.pillButton(uiContext, "Launch", accent = true) {
            launchEntry(entry)
        })

        wrapper.addView(row)

        if (assigningEntryId == entry.id && folders.isNotEmpty()) {
            val assignRow = LinearLayout(uiContext).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(4, 6, 4, 2)
            }
            assignRow.addView(SpatialUiStyle.labelText(uiContext, "Folders: ", 11f))
            for (folder in folders) {
                val member = folder.appIds.contains(entry.id)
                assignRow.addView(
                    SpatialUiStyle.pillButton(uiContext, "${if (member) "✓ " else "+ "}${folder.name}", accent = member) {
                        if (member) folder.appIds.remove(entry.id) else folder.appIds.add(entry.id)
                        saveFolders()
                        rebuildFilterTabs()
                        renderFilteredList()
                    }
                )
            }
            wrapper.addView(assignRow)
        }

        return wrapper
    }

    private fun moveCustomOrder(id: String, delta: Int) {
        ensureCustomOrderContainsAll(cachedEntries)
        val idx = customOrder.indexOf(id)
        if (idx < 0) return
        val next = (idx + delta).coerceIn(0, customOrder.lastIndex)
        if (next == idx) return
        customOrder.removeAt(idx)
        customOrder.add(next, id)
        saveCustomOrder()
        renderFilteredList()
    }

    private fun launchEntry(entry: LibraryEntry) {
        recentsMap[entry.id] = System.currentTimeMillis()
        saveRecentsMap()
        when (entry.kind) {
            AppKind.VR_NATIVE -> onLaunchNativeModule(entry.id)
            AppKind.WEB_APP -> entry.webUrl?.let { browserPanel.openUrl(it, sideBySide = false) }
            AppKind.ANDROID_APP -> entry.androidInfo?.let { shizukuAppRunner.launchApp(it, sideBySide = true) }
        }
        if (sortMode == SortMode.RECENT) {
            renderFilteredList()
        }
    }

    private fun ensureCustomOrderContainsAll(entries: List<LibraryEntry>) {
        var changed = false
        for (e in entries) {
            if (!customOrder.contains(e.id)) {
                customOrder.add(e.id)
                changed = true
            }
        }
        if (changed) saveCustomOrder()
    }

    private fun loadSortMode(): SortMode =
        runCatching { SortMode.valueOf(vrPrefs.getAppSortMode()) }.getOrDefault(SortMode.AZ)

    private fun loadRecentsMap(): MutableMap<String, Long> {
        val map = HashMap<String, Long>()
        val raw = vrPrefs.getAppRecentsJson() ?: return map
        runCatching {
            val obj = JSONObject(raw)
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                map[k] = obj.optLong(k, 0L)
            }
        }
        return map
    }

    private fun saveRecentsMap() {
        val obj = JSONObject()
        for ((k, v) in recentsMap) obj.put(k, v)
        vrPrefs.saveAppRecentsJson(obj.toString())
    }

    private fun loadCustomOrder(): MutableList<String> {
        val out = ArrayList<String>()
        val raw = vrPrefs.getAppCustomOrderJson() ?: return out
        runCatching {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val id = arr.optString(i)
                if (id.isNotBlank()) out.add(id)
            }
        }
        return out
    }

    private fun saveCustomOrder() {
        val arr = JSONArray()
        for (id in customOrder) arr.put(id)
        vrPrefs.saveAppCustomOrderJson(arr.toString())
    }

    private fun loadFolders(): MutableList<CustomFolder> {
        val out = ArrayList<CustomFolder>()
        val raw = vrPrefs.getAppFoldersJson() ?: return out
        runCatching {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val id = o.optString("id")
                val name = o.optString("name")
                val appsArr = o.optJSONArray("apps") ?: JSONArray()
                val ids = ArrayList<String>()
                for (j in 0 until appsArr.length()) {
                    val a = appsArr.optString(j)
                    if (a.isNotBlank()) ids.add(a)
                }
                if (id.isNotBlank() && name.isNotBlank()) {
                    out.add(CustomFolder(id = id, name = name, appIds = ids))
                }
            }
        }
        return out
    }

    private fun saveFolders() {
        val arr = JSONArray()
        for (f in folders) {
            val o = JSONObject()
            o.put("id", f.id)
            o.put("name", f.name)
            val appsArr = JSONArray()
            for (id in f.appIds) appsArr.put(id)
            o.put("apps", appsArr)
            arr.put(o)
        }
        vrPrefs.saveAppFoldersJson(arr.toString())
    }

    companion object {
        private const val CAT_ALL = "all"
        private const val CAT_VR = "vr"
        private const val CAT_ANDROID = "android"
        private const val CAT_WEB = "web"
        private const val CAT_FAVORITES = "fav"
    }
}
