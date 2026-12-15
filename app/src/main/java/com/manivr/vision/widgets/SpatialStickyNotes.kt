package com.manivr.vision.widgets

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import com.manivr.vision.engine.SpatialPanel
import com.manivr.vision.engine.SpatialRenderer
import com.manivr.vision.engine.VrPrefs
import com.manivr.vision.ui.SpatialUiStyle
import com.manivr.vision.ui.VirtualPanelHost
import org.json.JSONArray
import org.json.JSONObject

class SpatialStickyNotes(
    private val context: Context,
    private val renderer: SpatialRenderer,
    private val vrPrefs: VrPrefs,
    private val onStatusToast: (String) -> Unit,
    private val onLayoutChanged: () -> Unit
) {
    enum class NoteColor(
        val label: String,
        val bgColor: Int,
        val headerColor: Int,
        val borderColor: Int,
        val textColor: Int,
        val dotColor: Int
    ) {
        YELLOW(
            label = "Yellow",
            bgColor = Color.argb(238, 56, 48, 16),
            headerColor = Color.argb(240, 84, 70, 20),
            borderColor = Color.argb(210, 255, 224, 92),
            textColor = Color.rgb(255, 248, 210),
            dotColor = Color.rgb(255, 224, 92)
        ),
        CYAN(
            label = "Cyan",
            bgColor = Color.argb(238, 14, 46, 58),
            headerColor = Color.argb(240, 20, 68, 86),
            borderColor = Color.argb(210, 94, 224, 255),
            textColor = Color.rgb(224, 250, 255),
            dotColor = Color.rgb(94, 224, 255)
        ),
        PINK(
            label = "Pink",
            bgColor = Color.argb(238, 58, 20, 44),
            headerColor = Color.argb(240, 88, 28, 66),
            borderColor = Color.argb(210, 255, 128, 200),
            textColor = Color.rgb(255, 228, 244),
            dotColor = Color.rgb(255, 128, 200)
        ),
        GREEN(
            label = "Green",
            bgColor = Color.argb(238, 18, 52, 32),
            headerColor = Color.argb(240, 26, 76, 46),
            borderColor = Color.argb(210, 110, 238, 152),
            textColor = Color.rgb(225, 255, 235),
            dotColor = Color.rgb(110, 238, 152)
        );

        fun next(): NoteColor {
            val all = entries
            return all[(ordinal + 1) % all.size]
        }
    }

    private data class NoteState(
        var text: String = "",
        var color: NoteColor = NoteColor.YELLOW
    )

    private data class NoteSlot(
        val index: Int,
        val panel: SpatialPanel,
        val host: VirtualPanelHost,
        val state: NoteState,
        var rootLayout: LinearLayout? = null,
        var headerLayout: LinearLayout? = null,
        var colorBtn: Button? = null,
        var pinBtn: Button? = null,
        var editText: EditText? = null,
        var suppressWatcher: Boolean = false
    )

    private val slots = ArrayList<NoteSlot>(MAX_NOTES)

    init {
        val defaultYaws = floatArrayOf(-28f, 28f, -44f, 44f, -14f, 14f)
        val defaultPitches = floatArrayOf(14f, 14f, -2f, -2f, 22f, 22f)
        val defaultColors = arrayOf(
            NoteColor.YELLOW,
            NoteColor.CYAN,
            NoteColor.PINK,
            NoteColor.GREEN,
            NoteColor.YELLOW,
            NoteColor.CYAN
        )

        for (i in 0 until MAX_NOTES) {
            val panel = SpatialPanel(
                id = "$PANEL_ID_PREFIX$i",
                yawDeg = defaultYaws[i],
                pitchDeg = defaultPitches[i],
                distanceM = 2.05f,
                widthM = 0.78f,
                heightM = 0.68f,
                curvatureDeg = 8f,
                visible = false,
                isTransparent = true
            )
            renderer.addSecondaryPanel(panel)

            val state = NoteState(
                text = "",
                color = defaultColors[i]
            )
            lateinit var slotRef: NoteSlot
            val host = VirtualPanelHost(
                appContext = context,
                panel = panel,
                virtualWidth = 520,
                virtualHeight = 460,
                densityDpi = 200,
                transparentBackground = true
            ) { ctx, h -> buildNoteView(ctx, h, slotRef) }

            slotRef = NoteSlot(index = i, panel = panel, host = host, state = state)
            slots.add(slotRef)
        }

        loadNotesFromPrefs()
    }

    fun getAllHosts(): List<VirtualPanelHost> = slots.map { it.host }

    fun attachIfReady() {
        for (slot in slots) {
            if (slot.panel.visible && slot.panel.surface != null) {
                slot.host.attach()
                applyNoteTheme(slot)
            }
        }
    }

    fun spawnOrToggleFromMenu() {
        val activeCount = slots.count { it.panel.visible }
        if (activeCount == 0) {
            spawnNoteInFront(slots[0])
            onStatusToast("Sticky Note #1 opened")
        } else {
            val hidden = slots.firstOrNull { !it.panel.visible }
            if (hidden != null) {
                spawnNoteInFront(hidden)
                onStatusToast("Sticky Note #${hidden.index + 1} (${activeCount + 1}/$MAX_NOTES)")
            } else {
                // All 6 are active: hide all or inform user
                onStatusToast("All $MAX_NOTES sticky notes active (close one with ✕)")
            }
        }
    }

    private fun spawnNoteInFront(slot: NoteSlot) {
        val dir = FloatArray(3)
        renderer.orientationTracker.getForwardRay(dir)
        val headYaw = Math.toDegrees(kotlin.math.atan2(dir[0].toDouble(), -dir[2].toDouble())).toFloat()
        val headPitch = Math.toDegrees(kotlin.math.asin(dir[1].coerceIn(-0.95f, 0.95f).toDouble())).toFloat()
        val offsetYaw = ((slot.index % 3) - 1) * 14f
        val offsetPitch = if (slot.index >= 3) -8f else 8f
        slot.panel.yawDeg = headYaw + offsetYaw
        slot.panel.pitchDeg = (headPitch + offsetPitch).coerceIn(-45f, 45f)
        slot.panel.distanceM = 1.95f
        slot.panel.visible = true
        if (slot.panel.surface != null) {
            slot.host.attach()
        }
        applyNoteTheme(slot)
        saveNotesToPrefs()
        onLayoutChanged()
    }

    fun release() {
        saveNotesToPrefs()
        for (slot in slots) {
            slot.host.release()
        }
    }

    private fun buildNoteView(ctx: Context, host: VirtualPanelHost, slot: NoteSlot): View {
        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(12, 10, 12, 12)
        }
        slot.rootLayout = root

        val header = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(10, 6, 10, 6)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        slot.headerLayout = header

        val titleTv = TextView(ctx).apply {
            text = "NOTE ${slot.index + 1}"
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        header.addView(titleTv)

        val colorBtn = SpatialUiStyle.pillButton(ctx, "●") {
            slot.state.color = slot.state.color.next()
            applyNoteTheme(slot)
            saveNotesToPrefs()
        }
        slot.colorBtn = colorBtn
        header.addView(colorBtn)

        header.addView(SpatialUiStyle.pillButton(ctx, "⌨") {
            slot.editText?.let { et ->
                et.requestFocus()
                host.showSoftKeyboard(et) {
                    saveNotesToPrefs()
                    host.hideSoftKeyboard()
                }
            }
        })

        header.addView(SpatialUiStyle.pillButton(ctx, "🎤") {
            val handler = VirtualPanelHost.globalMicDictationHandler
            if (handler == null) {
                onStatusToast("Voice dictation unavailable")
            } else {
                handler.invoke { dictated ->
                    val clean = dictated.trim()
                    if (clean.isNotEmpty()) {
                        val current = slot.state.text
                        val updated = if (current.isBlank()) clean else "$current\n$clean"
                        slot.state.text = updated
                        slot.suppressWatcher = true
                        slot.editText?.setText(updated)
                        slot.editText?.setSelection(updated.length)
                        slot.suppressWatcher = false
                        saveNotesToPrefs()
                    }
                }
            }
        })

        val pinBtn = SpatialUiStyle.pillButton(ctx, if (slot.panel.isLocked) "🔒" else "📌") {
            slot.panel.isLocked = !slot.panel.isLocked
            slot.pinBtn?.text = if (slot.panel.isLocked) "🔒" else "📌"
            onStatusToast(if (slot.panel.isLocked) "Note pinned" else "Note unlocked")
            onLayoutChanged()
        }
        slot.pinBtn = pinBtn
        header.addView(pinBtn)

        header.addView(SpatialUiStyle.pillButton(ctx, "−") {
            slot.panel.resizeBy(0.88f)
            onLayoutChanged()
        })
        header.addView(SpatialUiStyle.pillButton(ctx, "+") {
            slot.panel.resizeBy(1.12f)
            onLayoutChanged()
        })
        header.addView(SpatialUiStyle.pillButton(ctx, "+N") {
            val nextHidden = slots.firstOrNull { !it.panel.visible }
            if (nextHidden != null) {
                spawnNoteInFront(nextHidden)
                onStatusToast("Spawned Note #${nextHidden.index + 1}")
            } else {
                onStatusToast("Max $MAX_NOTES sticky notes reached")
            }
        })
        header.addView(SpatialUiStyle.pillButton(ctx, "✕") {
            slot.panel.visible = false
            host.hideSoftKeyboard()
            saveNotesToPrefs()
            onLayoutChanged()
        })
        root.addView(header)

        val edit = EditText(ctx).apply {
            hint = "Tap ⌨ to type or 🎤 to dictate..."
            setHintTextColor(Color.argb(140, 230, 235, 245))
            textSize = 17f
            gravity = Gravity.TOP or Gravity.START
            setBackgroundColor(Color.TRANSPARENT)
            setPadding(10, 12, 10, 10)
            isSingleLine = false
            setText(slot.state.text)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
            setOnClickListener {
                requestFocus()
                host.showSoftKeyboard(this) {
                    saveNotesToPrefs()
                    host.hideSoftKeyboard()
                }
            }
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: Editable?) {
                    if (!slot.suppressWatcher) {
                        slot.state.text = s?.toString().orEmpty()
                        saveNotesToPrefs()
                    }
                }
            })
        }
        slot.editText = edit
        root.addView(edit)

        applyNoteTheme(slot)
        return root
    }

    private fun applyNoteTheme(slot: NoteSlot) {
        val c = slot.state.color
        slot.rootLayout?.background = GradientDrawable().apply {
            setColor(c.bgColor)
            cornerRadius = 22f
            setStroke(3, c.borderColor)
        }
        slot.headerLayout?.background = GradientDrawable().apply {
            setColor(c.headerColor)
            cornerRadius = 14f
        }
        slot.colorBtn?.setTextColor(c.dotColor)
        slot.editText?.setTextColor(c.textColor)
        slot.pinBtn?.text = if (slot.panel.isLocked) "🔒" else "📌"
    }

    private fun saveNotesToPrefs() {
        val arr = JSONArray()
        for (slot in slots) {
            val obj = JSONObject().apply {
                put("idx", slot.index)
                put("text", slot.state.text)
                put("color", slot.state.color.name)
                put("visible", slot.panel.visible)
            }
            arr.put(obj)
        }
        vrPrefs.saveStickyNotesJson(arr.toString())
    }

    private fun loadNotesFromPrefs() {
        val raw = vrPrefs.loadStickyNotesJson() ?: return
        runCatching {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val idx = obj.optInt("idx", -1)
                if (idx !in slots.indices) continue
                val slot = slots[idx]
                slot.state.text = obj.optString("text", "")
                val colorName = obj.optString("color", NoteColor.YELLOW.name)
                slot.state.color = runCatching { NoteColor.valueOf(colorName) }.getOrDefault(NoteColor.YELLOW)
                slot.panel.visible = obj.optBoolean("visible", false)
            }
        }
    }

    companion object {
        const val MAX_NOTES = 6
        const val PANEL_ID_PREFIX = "sticky_note_"
    }
}
