package com.manivr.vision.ui

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import com.manivr.vision.engine.LensPreset
import com.manivr.vision.engine.SpatialPanel
import com.manivr.vision.engine.SpatialRenderer
import com.manivr.vision.engine.SpatialSnapper
import com.manivr.vision.engine.VrConfig
import com.manivr.vision.engine.VrPrefs
import kotlin.math.roundToInt

object SpatialUiStyle {

    fun glassPanelDrawable(
        fillColor: Int = Color.argb(232, 13, 18, 29),
        strokeColor: Int = Color.argb(110, 82, 178, 255),
        radiusPx: Float = 20f
    ): GradientDrawable = GradientDrawable().apply {
        setColor(fillColor)
        cornerRadius = radiusPx
        setStroke(2, strokeColor)
    }

    fun pillButton(
        ctx: Context,
        label: String,
        accent: Boolean = false,
        onClick: () -> Unit
    ): Button = Button(ctx).apply {
        text = label
        textSize = 12f
        isAllCaps = false
        setTextColor(Color.WHITE)
        background = GradientDrawable().apply {
            setColor(if (accent) Color.rgb(30, 118, 210) else Color.rgb(34, 43, 64))
            cornerRadius = 14f
        }
        setPadding(18, 10, 18, 10)
        minHeight = 0
        minimumHeight = 0
        minWidth = 0
        minimumWidth = 0
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { setMargins(5, 3, 5, 3) }
        setOnClickListener { onClick() }
    }

    fun sectionTitle(ctx: Context, text: String): TextView = TextView(ctx).apply {
        this.text = text
        textSize = 13f
        setTextColor(Color.rgb(120, 204, 255))
        setPadding(4, 10, 4, 4)
    }

    fun labelText(ctx: Context, text: String, sizeSp: Float = 12f): TextView = TextView(ctx).apply {
        this.text = text
        textSize = sizeSp
        setTextColor(Color.rgb(228, 236, 248))
    }

    fun buildWindowManipulationBar(
        ctx: Context,
        title: String,
        panel: SpatialPanel,
        renderer: SpatialRenderer,
        onGrabToggled: ((Boolean) -> Unit)? = null,
        onClose: () -> Unit
    ): LinearLayout {
        var grabbing = false
        return LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.rgb(19, 26, 42))
            setPadding(12, 6, 12, 6)

            val titleTv = TextView(ctx).apply {
                text = title
                textSize = 14f
                setTextColor(Color.WHITE)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            addView(titleTv)

            lateinit var grabBtn: Button
            grabBtn = pillButton(ctx, "Grab") {
                grabbing = !grabbing
                renderer.grabbedPanel = if (grabbing) panel else null
                grabBtn.text = if (grabbing) "Drop" else "Grab"
                onGrabToggled?.invoke(grabbing)
            }
            addView(grabBtn)

            addView(pillButton(ctx, "Closer") {
                panel.distanceM = (panel.distanceM - 0.35f).coerceIn(1.1f, 6.0f)
            })
            addView(pillButton(ctx, "Farther") {
                panel.distanceM = (panel.distanceM + 0.35f).coerceIn(1.1f, 6.0f)
            })
            addView(pillButton(ctx, "Snap L") {
                renderer.getPrimaryPanel()?.let {
                    SpatialSnapper.snapSecondaryPanel(it, panel, SpatialSnapper.SnapSide.LEFT)
                }
            })
            addView(pillButton(ctx, "Center") {
                panel.yawDeg = 0f
                panel.pitchDeg = 0f
            })
            addView(pillButton(ctx, "Snap R") {
                renderer.getPrimaryPanel()?.let {
                    SpatialSnapper.snapSecondaryPanel(it, panel, SpatialSnapper.SnapSide.RIGHT)
                }
            })
            addView(pillButton(ctx, "Close", accent = false) {
                panel.visible = false
                onClose()
            })
        }
    }
}

class CalibrationDialogView(
    ctx: Context,
    panel: SpatialPanel,
    private val renderer: SpatialRenderer,
    private val vrPrefs: VrPrefs,
    onClose: () -> Unit
) : LinearLayout(ctx) {

    private var config: VrConfig = renderer.config

    private lateinit var ipdVal: TextView
    private lateinit var k1Val: TextView
    private lateinit var k2Val: TextView
    private lateinit var scaleVal: TextView
    private lateinit var sbsBtn: Button

    private lateinit var ipdSeek: SeekBar
    private lateinit var k1Seek: SeekBar
    private lateinit var k2Seek: SeekBar
    private lateinit var scaleSeek: SeekBar

    init {
        orientation = LinearLayout.VERTICAL
        background = SpatialUiStyle.glassPanelDrawable()

        addView(
            SpatialUiStyle.buildWindowManipulationBar(
                ctx = ctx,
                title = "Lens & Optics Calibration",
                panel = panel,
                renderer = renderer,
                onClose = onClose
            )
        )

        val scroll = ScrollView(ctx).apply {
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f)
        }
        val body = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(20, 14, 20, 20)
        }

        body.addView(SpatialUiStyle.sectionTitle(ctx, "Headset Lens Presets"))
        val presetRow = LinearLayout(ctx).apply { orientation = HORIZONTAL }
        presetRow.addView(SpatialUiStyle.pillButton(ctx, "VR Box 2.0", accent = true) {
            applyPreset(LensPreset.VR_BOX_2, ipd = 63f, k1 = 0.22f, k2 = 0.06f, fov = 96f)
        })
        presetRow.addView(SpatialUiStyle.pillButton(ctx, "Irusu") {
            applyPreset(LensPreset.IRUSU, ipd = 64f, k1 = 0.26f, k2 = 0.08f, fov = 100f)
        })
        presetRow.addView(SpatialUiStyle.pillButton(ctx, "JioDive") {
            applyPreset(LensPreset.JIODIVE, ipd = 63f, k1 = 0.18f, k2 = 0.04f, fov = 92f)
        })
        presetRow.addView(SpatialUiStyle.pillButton(ctx, "Procus") {
            applyPreset(LensPreset.PROCUS, ipd = 64.5f, k1 = 0.24f, k2 = 0.07f, fov = 98f)
        })
        sbsBtn = SpatialUiStyle.pillButton(ctx, if (config.sbsEnabled) "Mode: SBS Stereo" else "Mode: Mono") {
            val sbs = renderer.toggleSbsMode()
            config = renderer.config
            vrPrefs.save(config)
            sbsBtn.text = if (sbs) "Mode: SBS Stereo" else "Mode: Mono"
        }
        presetRow.addView(sbsBtn)
        body.addView(presetRow)

        body.addView(SpatialUiStyle.sectionTitle(ctx, "Fine Optical Tuning (Live)"))

        val ipdRow = addSliderRow(ctx, body, "IPD Offset (50–76 mm)", 260, ((config.ipdMm - 50f) * 10f).roundToInt()) { p ->
            val v = 50f + p * 0.1f
            ipdVal.text = "${"%.1f".format(v)} mm"
            updateOptics(config.copy(lensPreset = LensPreset.CUSTOM, ipdMm = v))
        }
        ipdVal = ipdRow.first
        ipdSeek = ipdRow.second
        ipdVal.text = "${"%.1f".format(config.ipdMm)} mm"

        val k1Row = addSliderRow(ctx, body, "Barrel Distortion k1 (-0.20..0.60)", 80, ((config.barrelK1 + 0.20f) * 100f).roundToInt()) { p ->
            val v = -0.20f + p * 0.01f
            k1Val.text = "%.2f".format(v)
            updateOptics(config.copy(lensPreset = LensPreset.CUSTOM, barrelK1 = v))
        }
        k1Val = k1Row.first
        k1Seek = k1Row.second
        k1Val.text = "%.2f".format(config.barrelK1)

        val k2Row = addSliderRow(ctx, body, "Edge Distortion k2 (-0.10..0.30)", 40, ((config.barrelK2 + 0.10f) * 100f).roundToInt()) { p ->
            val v = -0.10f + p * 0.01f
            k2Val.text = "%.2f".format(v)
            updateOptics(config.copy(lensPreset = LensPreset.CUSTOM, barrelK2 = v))
        }
        k2Val = k2Row.first
        k2Seek = k2Row.second
        k2Val.text = "%.2f".format(config.barrelK2)

        val scaleRow = addSliderRow(ctx, body, "Screen Scale / Zoom (0.60..1.50)", 90, ((config.screenScale - 0.60f) * 100f).roundToInt()) { p ->
            val v = 0.60f + p * 0.01f
            scaleVal.text = "${"%.2f".format(v)}x"
            updateOptics(config.copy(screenScale = v))
        }
        scaleVal = scaleRow.first
        scaleSeek = scaleRow.second
        scaleVal.text = "${"%.2f".format(config.screenScale)}x"

        scroll.addView(body)
        addView(scroll)
    }

    private fun applyPreset(preset: LensPreset, ipd: Float, k1: Float, k2: Float, fov: Float) {
        val next = config.copy(
            lensPreset = preset,
            ipdMm = ipd,
            barrelK1 = k1,
            barrelK2 = k2,
            fovDeg = fov
        )
        updateOptics(next)
        ipdSeek.progress = ((ipd - 50f) * 10f).roundToInt()
        k1Seek.progress = ((k1 + 0.20f) * 100f).roundToInt()
        k2Seek.progress = ((k2 + 0.10f) * 100f).roundToInt()
        ipdVal.text = "${"%.1f".format(ipd)} mm"
        k1Val.text = "%.2f".format(k1)
        k2Val.text = "%.2f".format(k2)
    }

    private fun updateOptics(next: VrConfig) {
        config = next
        renderer.updateConfig(next)
        vrPrefs.save(next)
    }

    private fun addSliderRow(
        ctx: Context,
        parent: LinearLayout,
        label: String,
        max: Int,
        initial: Int,
        onChange: (Int) -> Unit
    ): Pair<TextView, SeekBar> {
        val header = LinearLayout(ctx).apply {
            orientation = HORIZONTAL
            setPadding(0, 10, 0, 2)
        }
        val lbl = SpatialUiStyle.labelText(ctx, label).apply {
            layoutParams = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
        }
        val valTv = SpatialUiStyle.labelText(ctx, "").apply {
            setTextColor(Color.rgb(120, 204, 255))
        }
        header.addView(lbl)
        header.addView(valTv)
        parent.addView(header)

        val seek = SeekBar(ctx).apply {
            this.max = max
            progress = initial.coerceIn(0, max)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    if (fromUser) onChange(p)
                }
                override fun onStartTrackingTouch(sb: SeekBar?) = Unit
                override fun onStopTrackingTouch(sb: SeekBar?) = Unit
            })
        }
        parent.addView(seek)
        return valTv to seek
    }
}
