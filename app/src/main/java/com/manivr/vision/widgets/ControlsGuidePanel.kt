package com.manivr.vision.widgets

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.manivr.vision.engine.SpatialPanel
import com.manivr.vision.engine.SpatialRenderer
import com.manivr.vision.ui.SpatialUiStyle
import com.manivr.vision.ui.VirtualPanelHost

class ControlsGuidePanel(
    private val context: Context,
    private val renderer: SpatialRenderer,
    private val onLayoutChanged: () -> Unit
) {
    val panel = SpatialPanel(
        id = PANEL_ID,
        yawDeg = 0f,
        pitchDeg = 4f,
        distanceM = 2.15f,
        widthM = 1.65f,
        heightM = 1.05f,
        curvatureDeg = 16f,
        visible = false,
        isTransparent = true
    )

    val host: VirtualPanelHost

    init {
        renderer.addSecondaryPanel(panel)
        host = VirtualPanelHost(
            appContext = context,
            panel = panel,
            virtualWidth = 1040,
            virtualHeight = 680,
            densityDpi = 210,
            transparentBackground = true
        ) { ctx, _ -> buildView(ctx) }
    }

    fun attachIfReady() {
        if (panel.surface != null) {
            host.attach()
        }
    }

    fun toggleVisibility(): Boolean {
        panel.visible = !panel.visible
        if (panel.visible) attachIfReady()
        onLayoutChanged()
        return panel.visible
    }

    fun show() {
        panel.visible = true
        attachIfReady()
        onLayoutChanged()
    }

    fun release() {
        host.release()
    }

    private fun buildView(ctx: Context): View {
        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = SpatialUiStyle.glassPanelDrawable(
                fillColor = Color.argb(236, 11, 16, 28),
                strokeColor = Color.argb(150, 94, 224, 255),
                radiusPx = 22f
            )
        }

        root.addView(
            SpatialUiStyle.buildWindowManipulationBar(
                ctx = ctx,
                title = "Gestures & Shortcuts Guide",
                panel = panel,
                renderer = renderer,
                onLayoutChanged = onLayoutChanged,
                onClose = {
                    panel.visible = false
                    onLayoutChanged()
                }
            )
        )

        val scroll = ScrollView(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }
        val list = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(20, 12, 20, 18)
        }

        val entries = listOf(
            "Point + Dwell" to "Aim index ray or gaze at any button/ring slice and hold steady (0.6s hand / 0.9s gaze) to click.",
            "Pinch Click / Drag" to "Pinch thumb + index to click buttons, scroll lists, or draw in Air Draw mode.",
            "Tap Video to Play/Pause" to "Quick single-tap or quick single-pinch (without drag) on Cinema toggles Play/Pause immediately.",
            "Double-Pinch / Double-Tap Focus" to "Double-pinch or double-tap any panel within 450ms to bring it front-and-center; repeat to restore its previous 3D pose.",
            "2-Hand Resize" to "Pinch with both hands and spread/bring hands together to scale the theater screen smoothly.",
            "Open Palm Ring" to "Hold an open palm steady for 0.45s to summon the 3D palm-anchored Radial App Ring.",
            "Fist Close" to "Close all 4 fingers into a fist for 0.25s to close both the Radial Ring and Spatial Dock.",
            "Volume / Bluetooth Shortcuts" to "Vol Up / Gamepad A: Click  •  Vol Down / B: Back  •  Hold Vol Down: Toggle Dock  •  D-Pad L/R: ±10s Seek.",
            "Quick Peek (5s Passthrough)" to "Double-press Vol Down or tap Quick Peek on Dock/Ring to fade real-world camera to 100% for 5 seconds."
        )

        for ((title, desc) in entries) {
            val card = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                background = SpatialUiStyle.glassPanelDrawable(
                    fillColor = Color.argb(180, 20, 28, 46),
                    strokeColor = Color.argb(85, 94, 224, 255),
                    radiusPx = 14f
                )
                setPadding(14, 10, 14, 10)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { setMargins(0, 5, 0, 5) }
            }
            card.addView(TextView(ctx).apply {
                text = title
                textSize = 15f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(Color.rgb(94, 224, 255))
            })
            card.addView(TextView(ctx).apply {
                text = desc
                textSize = 13f
                setTextColor(Color.rgb(225, 236, 248))
                setPadding(0, 2, 0, 0)
            })
            list.addView(card)
        }

        scroll.addView(list)
        root.addView(scroll)
        return root
    }

    companion object {
        const val PANEL_ID = "widget_controls_guide"
    }
}
