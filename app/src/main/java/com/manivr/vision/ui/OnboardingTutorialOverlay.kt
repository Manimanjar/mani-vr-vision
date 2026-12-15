package com.manivr.vision.ui

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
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
import com.manivr.vision.engine.VrPrefs
import kotlin.math.roundToInt

class OnboardingTutorialOverlay(
    private val appContext: Context,
    private val renderer: SpatialRenderer,
    private val vrPrefs: VrPrefs,
    private val onOpenPalmRingTest: () -> Unit,
    private val onStatusToast: (String) -> Unit,
    private val onCompleted: () -> Unit
) {
    val panel = SpatialPanel(
        id = PANEL_ID,
        yawDeg = 0f,
        pitchDeg = 0f,
        distanceM = 2.05f,
        widthM = 1.68f,
        heightM = 1.06f,
        curvatureDeg = 16f,
        visible = false
    )

    val host: VirtualPanelHost

    private var currentStep = 0
    private var stepHeaderTv: TextView? = null
    private var stepContentBox: LinearLayout? = null
    private var prevBtn: Button? = null
    private var nextBtn: Button? = null

    private var pinchHitA = false
    private var pinchHitB = false
    private var scrollTested = false
    private var ringTested = false

    init {
        renderer.addSecondaryPanel(panel)
        host = VirtualPanelHost(
            appContext = appContext,
            panel = panel,
            virtualWidth = 1120,
            virtualHeight = 720,
            densityDpi = 220,
            transparentBackground = false
        ) { ctx, _ -> buildRootView(ctx) }
    }

    fun attachIfReady() {
        if (panel.surface != null) {
            host.attach()
        }
    }

    fun show(resetProgress: Boolean = true) {
        if (resetProgress) {
            currentStep = 0
            pinchHitA = false
            pinchHitB = false
            scrollTested = false
            ringTested = false
        }
        panel.yawDeg = 0f
        panel.pitchDeg = 0f
        panel.distanceM = 2.05f
        panel.visible = true
        if (panel.surface != null) {
            host.attach()
        }
        renderCurrentStep()
    }

    fun hideAndFinish() {
        vrPrefs.setOnboardingCompleted(true)
        panel.visible = false
        onCompleted()
    }

    fun release() {
        host.release()
    }

    private fun buildRootView(ctx: Context): View {
        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = SpatialUiStyle.glassPanelDrawable(
                fillColor = Color.argb(242, 11, 17, 28),
                strokeColor = Color.argb(170, 92, 214, 255),
                radiusPx = 24f
            )
            setPadding(22, 18, 22, 18)
        }

        val topBar = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, 12)
        }
        val titleTv = TextView(ctx).apply {
            text = "MANI VR VISION  •  30s Quick Calibration"
            textSize = 18f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.rgb(94, 224, 255))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        topBar.addView(titleTv)
        topBar.addView(SpatialUiStyle.pillButton(ctx, "Skip Tutorial") {
            hideAndFinish()
            onStatusToast("Onboarding skipped — launch anytime in Settings")
        })
        root.addView(topBar)

        val stepTv = TextView(ctx).apply {
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            setPadding(4, 0, 4, 10)
        }
        stepHeaderTv = stepTv
        root.addView(stepTv)

        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = SpatialUiStyle.glassPanelDrawable(
                fillColor = Color.rgb(18, 25, 40),
                strokeColor = Color.argb(85, 92, 200, 255),
                radiusPx = 16f
            )
            setPadding(18, 16, 18, 16)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }
        stepContentBox = box
        root.addView(box)

        val navBar = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 12, 0, 0)
        }
        val back = SpatialUiStyle.pillButton(ctx, "← Back") {
            if (currentStep > 0) {
                currentStep--
                renderCurrentStep()
            }
        }
        prevBtn = back
        navBar.addView(back)

        navBar.addView(View(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
        })

        val next = SpatialUiStyle.pillButton(ctx, "Next →", accent = true) {
            if (currentStep < 3) {
                currentStep++
                renderCurrentStep()
            } else {
                hideAndFinish()
                onStatusToast("Calibration complete! Welcome to Mani VR Vision")
            }
        }
        nextBtn = next
        navBar.addView(next)
        root.addView(navBar)

        renderCurrentStep()
        return root
    }

    private fun renderCurrentStep() {
        val box = stepContentBox ?: return
        val ctx = box.context
        box.post {
            box.removeAllViews()
            prevBtn?.visibility = if (currentStep == 0) View.INVISIBLE else View.VISIBLE
            nextBtn?.text = if (currentStep == 3) "Finish & Enter VR ✓" else "Next →"

            when (currentStep) {
                0 -> {
                    stepHeaderTv?.text = "Step 1 of 4  •  Pick VR Headset Preset & Stereo Mode (~8s)"
                    box.addView(
                        SpatialUiStyle.labelText(
                            ctx,
                            "Select the VR viewer matching your lenses, or switch between SBS Stereo and Mono mode:",
                            14f
                        )
                    )
                    val presetRow = LinearLayout(ctx).apply {
                        orientation = LinearLayout.HORIZONTAL
                        setPadding(0, 14, 0, 10)
                    }
                    val presets = listOf(
                        Triple("VR Box 2.0", LensPreset.VR_BOX_2, floatArrayOf(63f, 0.22f, 0.06f, 96f)),
                        Triple("Irusu", LensPreset.IRUSU, floatArrayOf(64f, 0.26f, 0.08f, 100f)),
                        Triple("JioDive", LensPreset.JIODIVE, floatArrayOf(63f, 0.18f, 0.04f, 92f)),
                        Triple("Procus", LensPreset.PROCUS, floatArrayOf(64.5f, 0.24f, 0.07f, 98f))
                    )
                    for ((label, preset, vals) in presets) {
                        presetRow.addView(
                            SpatialUiStyle.pillButton(
                                ctx,
                                label,
                                accent = renderer.config.lensPreset == preset
                            ) {
                                val next = renderer.config.copy(
                                    lensPreset = preset,
                                    ipdMm = vals[0],
                                    barrelK1 = vals[1],
                                    barrelK2 = vals[2],
                                    fovDeg = vals[3]
                                )
                                renderer.updateConfig(next)
                                vrPrefs.save(next)
                                renderCurrentStep()
                            }
                        )
                    }
                    box.addView(presetRow)

                    val modeRow = LinearLayout(ctx).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding(0, 8, 0, 0)
                    }
                    val sbs = renderer.config.sbsEnabled
                    modeRow.addView(
                        SpatialUiStyle.pillButton(
                            ctx,
                            if (sbs) "Display Mode: SBS Stereo (VR Headset)" else "Display Mode: Mono (Handheld)",
                            accent = true
                        ) {
                            renderer.toggleSbsMode()
                            vrPrefs.save(renderer.config)
                            renderCurrentStep()
                        }
                    )
                    box.addView(modeRow)
                }

                1 -> {
                    stepHeaderTv?.text = "Step 2 of 4  •  Look & Pinch Target Test (~7s)"
                    box.addView(
                        SpatialUiStyle.labelText(
                            ctx,
                            "Aim your gaze or hand ray at both pads below and pinch (or tap / press Volume Down) to verify accuracy:",
                            14f
                        )
                    )
                    val targetsRow = LinearLayout(ctx).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER
                        setPadding(0, 24, 0, 16)
                    }
                    targetsRow.addView(
                        SpatialUiStyle.pillButton(
                            ctx,
                            if (pinchHitA) "✓ Target A Verified" else "◎ Pinch / Tap Target A",
                            accent = pinchHitA
                        ) {
                            pinchHitA = true
                            renderCurrentStep()
                        }
                    )
                    targetsRow.addView(
                        SpatialUiStyle.pillButton(
                            ctx,
                            if (pinchHitB) "✓ Target B Verified" else "◎ Pinch / Tap Target B",
                            accent = pinchHitB
                        ) {
                            pinchHitB = true
                            renderCurrentStep()
                        }
                    )
                    box.addView(targetsRow)
                    val summary = if (pinchHitA && pinchHitB) {
                        "✓ Pointer & Pinch accuracy verified!"
                    } else {
                        "Tip: You can also use Gaze Dwell-Click or Bluetooth remote in Settings → Hands & Input."
                    }
                    box.addView(SpatialUiStyle.labelText(ctx, summary, 13f))
                }

                2 -> {
                    stepHeaderTv?.text = "Step 3 of 4  •  Vertical Scroll & Passthrough Dimmer Test (~8s)"
                    box.addView(
                        SpatialUiStyle.labelText(
                            ctx,
                            "Adjust Passthrough Dimmer below and pinch-drag vertically inside the scroll box:",
                            14f
                        )
                    )
                    val dimPct = (renderer.config.passthroughDimmer * 100f).roundToInt()
                    val dimTv = SpatialUiStyle.labelText(ctx, "Passthrough Dimmer: $dimPct%", 13f).apply {
                        setPadding(0, 10, 0, 4)
                    }
                    box.addView(dimTv)

                    box.addView(SeekBar(ctx).apply {
                        max = 100
                        progress = dimPct
                        setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                            override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                                if (fromUser) {
                                    renderer.setPassthroughDimmer(p / 100f)
                                    vrPrefs.save(renderer.config)
                                    dimTv.text = "Passthrough Dimmer: $p%"
                                }
                            }
                            override fun onStartTrackingTouch(sb: SeekBar?) = Unit
                            override fun onStopTrackingTouch(sb: SeekBar?) = Unit
                        })
                    })

                    val scrollTest = ScrollView(ctx).apply {
                        layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            0,
                            1f
                        ).apply { setMargins(0, 10, 0, 0) }
                        setBackgroundColor(Color.rgb(14, 20, 32))
                        setOnScrollChangeListener { _, _, scrollY, _, _ ->
                            if (scrollY > 20 && !scrollTested) {
                                scrollTested = true
                            }
                        }
                    }
                    val list = LinearLayout(ctx).apply {
                        orientation = LinearLayout.VERTICAL
                        setPadding(12, 8, 12, 8)
                    }
                    for (i in 1..10) {
                        list.addView(
                            SpatialUiStyle.labelText(
                                ctx,
                                "• Scroll Item #$i — Pinch & drag vertically to test kinetic inertial scrolling",
                                13f
                            ).apply { setPadding(0, 8, 0, 8) }
                        )
                    }
                    scrollTest.addView(list)
                    box.addView(scrollTest)
                }

                3 -> {
                    stepHeaderTv?.text = "Step 4 of 4  •  Open Palm Ring & Recenter Test (~7s)"
                    box.addView(
                        SpatialUiStyle.labelText(
                            ctx,
                            "Show your open palm to summon the Radial App Ring anytime, or make a fist to hide it. Test Recenter & Ring below:",
                            14f
                        )
                    )
                    val row = LinearLayout(ctx).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER
                        setPadding(0, 22, 0, 16)
                    }
                    row.addView(SpatialUiStyle.pillButton(ctx, "Test Recenter View", accent = true) {
                        renderer.recenterYaw()
                        onStatusToast("View recentered")
                    })
                    row.addView(SpatialUiStyle.pillButton(ctx, "Test Lying-Down Mode") {
                        renderer.recenterLyingDown()
                        onStatusToast("Lying-down mode pitch calibrated")
                    })
                    row.addView(
                        SpatialUiStyle.pillButton(
                            ctx,
                            if (ringTested) "✓ Palm Ring Tested" else "Open Palm Ring",
                            accent = ringTested
                        ) {
                            ringTested = true
                            onOpenPalmRingTest()
                            renderCurrentStep()
                        }
                    )
                    box.addView(row)
                    box.addView(
                        SpatialUiStyle.labelText(
                            ctx,
                            "All set! You can re-run this walkthrough anytime from Settings → Audio & System.",
                            13f
                        )
                    )
                }
            }
        }
    }

    companion object {
        const val PANEL_ID = "onboarding_tutorial"
    }
}
