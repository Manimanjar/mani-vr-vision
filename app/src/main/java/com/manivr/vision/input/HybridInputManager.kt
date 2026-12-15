package com.manivr.vision.input

import android.opengl.Matrix
import android.os.Handler
import android.os.Looper
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import com.manivr.vision.apps.ShizukuAppRunner
import com.manivr.vision.browser.SpatialBrowserPanel
import com.manivr.vision.cinema.CinemaPlayerManager
import com.manivr.vision.engine.EnvironmentMode
import com.manivr.vision.engine.InputMode
import com.manivr.vision.engine.OrientationTracker
import com.manivr.vision.engine.SpatialPanel
import com.manivr.vision.engine.SpatialRenderer
import com.manivr.vision.engine.VrPrefs
import com.manivr.vision.engine.WorkspaceLayoutMode
import com.manivr.vision.ui.RadialAppRing
import com.manivr.vision.ui.SpatialDockPanel
import com.manivr.vision.ui.VirtualPanelHost
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.hypot

class HybridInputManager(
    private val renderer: SpatialRenderer,
    private val vrPrefs: VrPrefs,
    private val orientationTracker: OrientationTracker,
    private val cinemaManager: CinemaPlayerManager,
    private val browserPanel: SpatialBrowserPanel,
    private val dockPanel: SpatialDockPanel,
    private val shizukuAppRunner: ShizukuAppRunner,
    private val onRingAction: (RadialAppRing.RingAction) -> Unit,
    private val onLayoutChanged: () -> Unit,
    private val onShowToast: (String) -> Unit
) {
    private val mainHandler = Handler(Looper.getMainLooper())

    var handTrackingController: HandTrackingController? = null
        set(value) {
            field = value
            value?.onPalmQuickTap = { onPalmQuickTap() }
            value?.onPalmRecenter = { onPalmRecenter() }
            value?.onMicrogesture = { dir -> onMicrogesture(dir) }
            renderer.onPassthroughFeedRequirementChanged = { value?.onEnvironmentModeChanged() }
        }
    var voiceCommandController: VoiceCommandController? = null

    @Volatile
    var dwellEnabled: Boolean = false

    @Volatile
    var gazeDwellDurationMs: Long = 900L

    @Volatile
    var handDwellDurationMs: Long = 600L

    @Volatile
    var isPrimaryInteractive: Boolean = true

    private val rayOrigin = floatArrayOf(0f, 0f, 0f)
    private val baseRayDir = floatArrayOf(0f, 0f, -1f)
    private val tmpBaseDir4 = FloatArray(4)
    private val offsetRayDir = FloatArray(4)
    private val outPointerDir3 = FloatArray(3)
    private val pointerRotMatrix = FloatArray(16)
    private val hitUv = FloatArray(2)

    // Dedicated scratch buffers for HandML-Thread (zero contention with Main thread)
    private val handBaseRayDir = floatArrayOf(0f, 0f, -1f)
    private val handTmpDir4 = FloatArray(4)
    private val handOffsetDir4 = FloatArray(4)
    private val handOutDir3 = FloatArray(3)
    private val handRotMatrix = FloatArray(16)
    private val handHitUv = FloatArray(2)

    private data class SavedPanelPose(
        val yawDeg: Float,
        val pitchDeg: Float,
        val distanceM: Float
    )

    private var activePinchPanelId: String? = null
    private var pinchStartU: Float = 0f
    private var pinchStartV: Float = 0f
    private var pinchMoved: Boolean = false
    private var pinchDownMs: Long = 0L
    private var lastQuickTapPanelId: String? = null
    private var lastQuickTapMs: Long = 0L
    private val savedFocusPoses = HashMap<String, SavedPanelPose>()

    private var wasPinching: Boolean = false
    private var handActive: Boolean = false
    private var handDwellPanelId: String? = null
    private var handDwellStartMs: Long = 0L
    private var handDwellTriggered: Boolean = false
    private var ringDwellIndex: Int = RadialAppRing.HOVER_NONE
    private var ringDwellStartMs: Long = 0L
    private var ringDwellTriggered: Boolean = false
    private var volumeDownDownTimeMs: Long = 0L
    private var lastVolDownPressMs: Long = 0L
    private var volumeDownLongHandled: Boolean = false
    private var prevHandYawDeg: Float = 0f
    private var prevHandPitchDeg: Float = 0f
    private var isRotatingObject: Boolean = false
    private var isHandDrawing: Boolean = false
    private var isTriggerDrawing: Boolean = false

    // Pro window chrome manipulation + kinetic scroll + empty-space passthrough dial state
    private var activeChromePanel: SpatialPanel? = null
    private var activeChromeZone: SpatialPanel.ChromeZone = SpatialPanel.ChromeZone.NONE
    private var grabOffsetYawDeg: Float = 0f
    private var grabOffsetPitchDeg: Float = 0f
    private var grabStartPalmSize: Float = 0.1f
    private var grabStartDistM: Float = 2.2f
    private var resizeStartWidthM: Float = 1.6f
    private var resizeAspect: Float = 1.6f
    private var resizeStartR: Float = 0.5f
    private val tmpLocalXy = FloatArray(2)

    private var pinchPrevU: Float = 0f
    private var pinchPrevV: Float = 0f
    private var isKineticScrolling: Boolean = false
    private var activeKineticHost: VirtualPanelHost? = null

    private var emptySpacePinchArmed: Boolean = false
    private var isPassthroughDialDragging: Boolean = false
    private var emptyPinchStartPitchDeg: Float = 0f
    private var lastEmptyPinchPitchDeg: Float = 0f

    private var isLeftTriggerKeyHeld: Boolean = false
    private var isLeftTriggerAxisHeld: Boolean = false
    private var stickDialActive: Boolean = false

    // Dwell tracking
    private var dwellPanelId: String? = null
    private var dwellStartMs: Long = 0L
    private var dwellTriggered: Boolean = false
    private var mouseButtonsDown: Int = 0

    private val dwellTicker = object : Runnable {
        override fun run() {
            updateDwell()
            mainHandler.postDelayed(this, 50L)
        }
    }

    fun start() {
        mainHandler.removeCallbacks(dwellTicker)
        mainHandler.post(dwellTicker)
    }

    fun stop() {
        mainHandler.removeCallbacks(dwellTicker)
    }

    fun onHandPointerUpdate(
        yawOffsetDeg: Float,
        pitchOffsetDeg: Float,
        pinching: Boolean,
        handDetected: Boolean
    ) {
        handActive = handDetected
        if (!handDetected) {
            renderer.cursorYawOffsetDeg = 0f
            renderer.cursorPitchOffsetDeg = 0f
            renderer.radialAppRing.hoveredIndex = RadialAppRing.HOVER_NONE
            renderer.radialAppRing.dwellProgress = 0f
            handDwellPanelId = null
            handDwellTriggered = false
            ringDwellIndex = RadialAppRing.HOVER_NONE
            ringDwellTriggered = false
            if (wasPinching) {
                activeChromePanel?.let { cp ->
                    cp.isResizing = false
                    if (activeChromeZone == SpatialPanel.ChromeZone.GRAB_BAR ||
                        activeChromeZone.name.startsWith("CORNER_")
                    ) {
                        vrPrefs.save(renderer.config)
                        onLayoutChanged()
                    }
                }
                activeChromePanel = null
                activeChromeZone = SpatialPanel.ChromeZone.NONE
                if (isKineticScrolling) {
                    activeKineticHost?.endKineticDrag()
                    isKineticScrolling = false
                    activeKineticHost = null
                }
                if (isPassthroughDialDragging) {
                    renderer.setPassthroughDialHolding(false)
                    vrPrefs.save(renderer.config)
                }
                isPassthroughDialDragging = false
                emptySpacePinchArmed = false

                val target = activePinchPanelId?.let { renderer.getPanel(it) }
                if (target != null) {
                    target.intersectRay(rayOrigin, getHandPointerDir3(), handHitUv)
                    dispatchPanelTouch(target, handHitUv[0], handHitUv[1], MotionEvent.ACTION_UP)
                }
                if (isHandDrawing) {
                    renderer.airDrawingSystem?.onStrokeEnd()
                    isHandDrawing = false
                }
                if (isRotatingObject) {
                    renderer.interactive3DObjects.endManualRotate()
                    isRotatingObject = false
                }
                activePinchPanelId = null
            }
            wasPinching = false
            return
        }

        val deltaYaw = yawOffsetDeg - prevHandYawDeg
        val deltaPitch = pitchOffsetDeg - prevHandPitchDeg
        prevHandYawDeg = yawOffsetDeg
        prevHandPitchDeg = pitchOffsetDeg

        renderer.cursorYawOffsetDeg = yawOffsetDeg.coerceIn(-35f, 35f)
        renderer.cursorPitchOffsetDeg = pitchOffsetDeg.coerceIn(-25f, 25f)

        val handDir = getHandPointerDir3()
        val now = System.currentTimeMillis()
        val mode = renderer.interactionMode

        // 1. Check Palm-Anchored Radial App Ring first when visible
        if (renderer.radialAppRing.visible) {
            val ringHover = renderer.radialAppRing.intersectRay(handDir)
            renderer.radialAppRing.hoveredIndex = ringHover
            if (ringHover != RadialAppRing.HOVER_NONE) {
                handDwellPanelId = null
                renderer.gazeDwellProgress = 0f
                if (pinching && !wasPinching) {
                    ringDwellIndex = RadialAppRing.HOVER_NONE
                    renderer.radialAppRing.dwellProgress = 0f
                    pinchDownMs = now
                } else if (!pinching && wasPinching && now - pinchDownMs < 600L) {
                    triggerRingItem(ringHover)
                } else if (!pinching) {
                    if (ringHover != ringDwellIndex) {
                        ringDwellIndex = ringHover
                        ringDwellStartMs = now
                        ringDwellTriggered = false
                        renderer.radialAppRing.dwellProgress = 0f
                    } else if (!ringDwellTriggered) {
                        val prog = ((now - ringDwellStartMs).toFloat() / handDwellDurationMs).coerceIn(0f, 1f)
                        renderer.radialAppRing.dwellProgress = prog
                        if (prog >= 1f) {
                            ringDwellTriggered = true
                            renderer.radialAppRing.dwellProgress = 0f
                            triggerRingItem(ringHover)
                        }
                    }
                }
                wasPinching = pinching
                return
            } else {
                ringDwellIndex = RadialAppRing.HOVER_NONE
                ringDwellTriggered = false
                renderer.radialAppRing.dwellProgress = 0f
            }
        }

        val chromeHit = if (mode == SpatialRenderer.InteractionMode.UI) {
            renderer.raycastChrome(rayOrigin, handDir, tmpLocalXy)
        } else {
            null
        }
        val secondaryOrInteractiveHit = renderer.raycastClosestPanel(
            rayOrigin, handDir, handHitUv, includePrimary = isPrimaryInteractive
        )
        val primaryCinemaHit = if (mode == SpatialRenderer.InteractionMode.UI &&
            secondaryOrInteractiveHit == null &&
            !isPrimaryInteractive &&
            cinemaManager.isVideoActive
        ) {
            val primary = renderer.getPrimaryPanel()
            if (primary != null && primary.visible && primary.intersectRay(rayOrigin, handDir, handHitUv)) primary else null
        } else {
            null
        }
        val panel = secondaryOrInteractiveHit ?: primaryCinemaHit
        val palmNorm = handTrackingController?.lastPalmSizeNorm ?: 0f

        if (pinching && !wasPinching) {
            handDwellPanelId = null
            renderer.gazeDwellProgress = 0f
            pinchDownMs = now
            pinchMoved = false
            isKineticScrolling = false
            activeKineticHost = null
            emptySpacePinchArmed = false
            isPassthroughDialDragging = false

            if (chromeHit != null) {
                val cPanel = chromeHit.first
                val cZone = chromeHit.second
                activeChromePanel = cPanel
                activeChromeZone = cZone
                activePinchPanelId = null
                if (cZone == SpatialPanel.ChromeZone.GRAB_BAR) {
                    if (cPanel.isLocked) {
                        onShowToast("Panel Locked")
                    } else {
                        val rayYaw = Math.toDegrees(atan2(handDir[0].toDouble(), -handDir[2].toDouble())).toFloat()
                        val rayPitch = Math.toDegrees(asin(handDir[1].coerceIn(-0.95f, 0.95f).toDouble())).toFloat()
                        grabOffsetYawDeg = cPanel.yawDeg - rayYaw
                        grabOffsetPitchDeg = cPanel.pitchDeg - rayPitch
                        grabStartPalmSize = palmNorm.coerceAtLeast(0.04f)
                        grabStartDistM = cPanel.distanceM
                    }
                } else if (cZone == SpatialPanel.ChromeZone.CORNER_TL ||
                    cZone == SpatialPanel.ChromeZone.CORNER_TR ||
                    cZone == SpatialPanel.ChromeZone.CORNER_BL ||
                    cZone == SpatialPanel.ChromeZone.CORNER_BR
                ) {
                    if (cPanel.isLocked) {
                        onShowToast("Panel Locked")
                    } else if (cPanel.projectRayToLocalArcXY(rayOrigin, handDir, tmpLocalXy)) {
                        cPanel.isResizing = true
                        resizeStartWidthM = cPanel.widthM
                        resizeAspect = if (cPanel.heightM > 0.05f) cPanel.widthM / cPanel.heightM else 16f / 9f
                        resizeStartR = hypot(tmpLocalXy[0], tmpLocalXy[1]).coerceAtLeast(0.14f)
                    }
                }
            } else {
                activeChromePanel = null
                activeChromeZone = SpatialPanel.ChromeZone.NONE
                activePinchPanelId = panel?.id
                pinchStartU = handHitUv[0]
                pinchStartV = handHitUv[1]
                pinchPrevU = handHitUv[0]
                pinchPrevV = handHitUv[1]
                if (panel != null && (panel.id != SpatialRenderer.PRIMARY_PANEL_ID || isPrimaryInteractive)) {
                    dispatchPanelTouch(panel, handHitUv[0], handHitUv[1], MotionEvent.ACTION_DOWN)
                } else if (panel == null) {
                    when (mode) {
                        SpatialRenderer.InteractionMode.DRAW -> {
                            isHandDrawing = true
                            renderer.airDrawingSystem?.onStrokeStart(handDir, palmNorm)
                        }
                        SpatialRenderer.InteractionMode.GAME -> {
                            renderer.balloonPopGame?.popAtRay(handDir)
                        }
                        SpatialRenderer.InteractionMode.UI -> {
                            isRotatingObject = renderer.interactive3DObjects.startManualRotate(handDir)
                            if (!isRotatingObject) {
                                emptySpacePinchArmed = true
                                emptyPinchStartPitchDeg = pitchOffsetDeg
                                lastEmptyPinchPitchDeg = pitchOffsetDeg
                            }
                        }
                    }
                }
            }
        } else if (pinching && wasPinching) {
            val cPanel = activeChromePanel
            if (cPanel != null) {
                if (!cPanel.isLocked) {
                    when (activeChromeZone) {
                        SpatialPanel.ChromeZone.GRAB_BAR -> {
                            val rayYaw = Math.toDegrees(atan2(handDir[0].toDouble(), -handDir[2].toDouble())).toFloat()
                            val rayPitch = Math.toDegrees(asin(handDir[1].coerceIn(-0.95f, 0.95f).toDouble())).toFloat()
                            cPanel.yawDeg = rayYaw + grabOffsetYawDeg
                            cPanel.pitchDeg = (rayPitch + grabOffsetPitchDeg).coerceIn(-68f, 68f)
                            if (palmNorm > 0.03f && grabStartPalmSize > 0.03f) {
                                val depthRatio = (grabStartPalmSize / palmNorm).coerceIn(0.48f, 2.1f)
                                val targetDist = (grabStartDistM * depthRatio).coerceIn(0.85f, 5.5f)
                                cPanel.distanceM = cPanel.distanceM + (targetDist - cPanel.distanceM) * 0.25f
                            }
                            if (cPanel.id == SpatialRenderer.PRIMARY_PANEL_ID) {
                                renderer.primaryTiltDeg = cPanel.pitchDeg
                                val next = renderer.config.copy(screenDistanceM = cPanel.distanceM)
                                renderer.updateConfig(next)
                            }
                        }
                        SpatialPanel.ChromeZone.CORNER_TL,
                        SpatialPanel.ChromeZone.CORNER_TR,
                        SpatialPanel.ChromeZone.CORNER_BL,
                        SpatialPanel.ChromeZone.CORNER_BR -> {
                            if (cPanel.isResizing && cPanel.projectRayToLocalArcXY(rayOrigin, handDir, tmpLocalXy)) {
                                val currR = hypot(tmpLocalXy[0], tmpLocalXy[1]).coerceAtLeast(0.08f)
                                val scale = (currR / resizeStartR).coerceIn(0.35f, 3.0f)
                                val newW = (resizeStartWidthM * scale).coerceIn(0.55f, 4.6f)
                                val newH = (newW / resizeAspect).coerceIn(0.30f, 2.8f)
                                cPanel.widthM = newW
                                cPanel.heightM = newH
                                if (cPanel.id == SpatialRenderer.PRIMARY_PANEL_ID) {
                                    val nextScale = (newW / 3.2f).coerceIn(0.55f, 1.65f)
                                    renderer.updateConfig(renderer.config.copy(screenScale = nextScale))
                                    cinemaManager.syncSubtitlePanelPlacement()
                                }
                            }
                        }
                        else -> Unit
                    }
                }
            } else {
                val target = activePinchPanelId?.let { renderer.getPanel(it) }
                if (target != null && target.intersectRay(rayOrigin, handDir, handHitUv)) {
                    val movedDist = hypot(handHitUv[0] - pinchStartU, handHitUv[1] - pinchStartV)
                    if (movedDist > 0.025f) {
                        pinchMoved = true
                    }
                    if (target.id != SpatialRenderer.PRIMARY_PANEL_ID || isPrimaryInteractive) {
                        val host = dockPanel.findHostForPanel(target.id)
                        if (isScrollablePanelId(target.id) && host != null && movedDist > 0.024f && !host.lastTouchWasSlider) {
                            if (!isKineticScrolling) {
                                isKineticScrolling = true
                                activeKineticHost = host
                                dispatchPanelTouch(target, handHitUv[0], handHitUv[1], MotionEvent.ACTION_CANCEL)
                            }
                            val du = handHitUv[0] - pinchPrevU
                            val dv = handHitUv[1] - pinchPrevV
                            host.onKineticDragMove(handHitUv[0], handHitUv[1], du, dv)
                        } else if (!isKineticScrolling) {
                            dispatchPanelTouch(target, handHitUv[0], handHitUv[1], MotionEvent.ACTION_MOVE)
                        }
                    }
                    pinchPrevU = handHitUv[0]
                    pinchPrevV = handHitUv[1]
                } else if (activePinchPanelId == null) {
                    if (isHandDrawing && mode == SpatialRenderer.InteractionMode.DRAW) {
                        renderer.airDrawingSystem?.onStrokeMove(handDir, palmNorm)
                    } else if (isRotatingObject && mode == SpatialRenderer.InteractionMode.UI) {
                        renderer.interactive3DObjects.dragManualRotate(deltaYaw, deltaPitch)
                    } else if (emptySpacePinchArmed && mode == SpatialRenderer.InteractionMode.UI) {
                        if (!isPassthroughDialDragging && abs(pitchOffsetDeg - emptyPinchStartPitchDeg) > 1.2f) {
                            isPassthroughDialDragging = true
                        }
                        if (isPassthroughDialDragging) {
                            val dPitch = pitchOffsetDeg - lastEmptyPinchPitchDeg
                            renderer.adjustPassthroughVisibility(dPitch * 0.032f, holding = true)
                        }
                        lastEmptyPinchPitchDeg = pitchOffsetDeg
                    }
                }
            }
        } else if (!pinching && wasPinching) {
            val cPanel = activeChromePanel
            if (cPanel != null) {
                if (cPanel.isResizing) {
                    cPanel.isResizing = false
                }
                when (activeChromeZone) {
                    SpatialPanel.ChromeZone.GRAB_BAR,
                    SpatialPanel.ChromeZone.CORNER_TL,
                    SpatialPanel.ChromeZone.CORNER_TR,
                    SpatialPanel.ChromeZone.CORNER_BL,
                    SpatialPanel.ChromeZone.CORNER_BR -> {
                        if (!cPanel.isLocked) {
                            vrPrefs.save(renderer.config)
                            onLayoutChanged()
                        }
                    }
                    SpatialPanel.ChromeZone.ACTION_LOCK,
                    SpatialPanel.ChromeZone.ACTION_FOLLOW,
                    SpatialPanel.ChromeZone.ACTION_OPACITY,
                    SpatialPanel.ChromeZone.ACTION_THEATER,
                    SpatialPanel.ChromeZone.ACTION_LAYOUT,
                    SpatialPanel.ChromeZone.ACTION_CLOSE -> {
                        if (now - pinchDownMs <= 650L) {
                            executeChromeAction(cPanel, activeChromeZone)
                        }
                    }
                    SpatialPanel.ChromeZone.NONE -> Unit
                }
                activeChromePanel = null
                activeChromeZone = SpatialPanel.ChromeZone.NONE
            } else if (isKineticScrolling) {
                activeKineticHost?.endKineticDrag()
                isKineticScrolling = false
                activeKineticHost = null
            } else if (isPassthroughDialDragging) {
                renderer.setPassthroughDialHolding(false)
                vrPrefs.save(renderer.config)
                isPassthroughDialDragging = false
                emptySpacePinchArmed = false
            } else {
                emptySpacePinchArmed = false
                val target = activePinchPanelId?.let { renderer.getPanel(it) }
                val wasQuickTap = !pinchMoved && (now - pinchDownMs <= 420L)
                if (target != null) {
                    target.intersectRay(rayOrigin, handDir, handHitUv)
                    if (target.id != SpatialRenderer.PRIMARY_PANEL_ID || isPrimaryInteractive) {
                        dispatchPanelTouch(target, handHitUv[0], handHitUv[1], MotionEvent.ACTION_UP)
                    }
                    if (wasQuickTap && mode == SpatialRenderer.InteractionMode.UI) {
                        mainHandler.post { handleQuickTapOnPanel(target) }
                    }
                } else {
                    if (isHandDrawing) {
                        renderer.airDrawingSystem?.onStrokeEnd()
                        isHandDrawing = false
                    }
                    if (isRotatingObject) {
                        renderer.interactive3DObjects.endManualRotate()
                        isRotatingObject = false
                    }
                }
            }
            activePinchPanelId = null
        } else if (!pinching) {
            // Point-and-Dwell (0.6s radial progress ring on cursor to click panel or action strip button)
            val dwellAction = chromeHit?.takeIf {
                it.second.name.startsWith("ACTION_")
            }
            if (dwellAction != null) {
                val key = "${dwellAction.first.id}:${dwellAction.second.name}"
                if (key != handDwellPanelId) {
                    handDwellPanelId = key
                    handDwellStartMs = now
                    handDwellTriggered = false
                    renderer.gazeDwellProgress = 0f
                } else if (!handDwellTriggered) {
                    val progress = ((now - handDwellStartMs).toFloat() / handDwellDurationMs).coerceIn(0f, 1f)
                    renderer.gazeDwellProgress = progress
                    if (progress >= 1f) {
                        handDwellTriggered = true
                        renderer.gazeDwellProgress = 0f
                        executeChromeAction(dwellAction.first, dwellAction.second)
                    }
                }
            } else {
                val dwellPanel = secondaryOrInteractiveHit
                if (dwellPanel == null) {
                    handDwellPanelId = null
                    handDwellTriggered = false
                    renderer.gazeDwellProgress = 0f
                } else {
                    if (dwellPanel.id != handDwellPanelId) {
                        handDwellPanelId = dwellPanel.id
                        handDwellStartMs = now
                        handDwellTriggered = false
                        renderer.gazeDwellProgress = 0f
                    } else if (!handDwellTriggered) {
                        val progress = ((now - handDwellStartMs).toFloat() / handDwellDurationMs).coerceIn(0f, 1f)
                        renderer.gazeDwellProgress = progress
                        if (progress >= 1f) {
                            handDwellTriggered = true
                            renderer.gazeDwellProgress = 0f
                            dispatchPanelTap(dwellPanel, handHitUv[0], handHitUv[1])
                        }
                    }
                }
            }
        }
        wasPinching = pinching
    }

    private fun isScrollablePanelId(id: String): Boolean =
        id == SpatialBrowserPanel.PANEL_ID ||
            id == SpatialDockPanel.CINEMA_CONTROLS_PANEL_ID ||
            id == SpatialDockPanel.APPS_DRAWER_PANEL_ID ||
            id == "cinema_home"

    private fun executeChromeAction(panel: SpatialPanel, zone: SpatialPanel.ChromeZone) {
        when (zone) {
            SpatialPanel.ChromeZone.ACTION_LOCK -> {
                panel.isLocked = !panel.isLocked
                mainHandler.post {
                    onLayoutChanged()
                    onShowToast(if (panel.isLocked) "Window Locked" else "Window Unlocked")
                }
            }
            SpatialPanel.ChromeZone.ACTION_FOLLOW -> {
                panel.followHead = !panel.followHead
                mainHandler.post {
                    onLayoutChanged()
                    onShowToast(if (panel.followHead) "Follow Head: ON" else "Follow Head: OFF")
                }
            }
            SpatialPanel.ChromeZone.ACTION_OPACITY -> {
                val nextOpacity = when {
                    panel.opacity > 0.90f -> 0.80f
                    panel.opacity > 0.70f -> 0.60f
                    panel.opacity > 0.50f -> 0.40f
                    else -> 1.0f
                }
                panel.opacity = nextOpacity
                mainHandler.post {
                    onLayoutChanged()
                    onShowToast("Opacity: ${(nextOpacity * 100).toInt()}%")
                }
            }
            SpatialPanel.ChromeZone.ACTION_THEATER -> {
                mainHandler.post {
                    val active = renderer.toggleTheaterMode(panel.id, dockPanel.dockPanel) {
                        onLayoutChanged()
                    }
                    onShowToast(if (active) "Theater Mode: ON" else "Theater Mode: OFF")
                }
            }
            SpatialPanel.ChromeZone.ACTION_LAYOUT -> {
                mainHandler.post {
                    val mode = renderer.toggleWorkspaceLayoutMode()
                    vrPrefs.save(renderer.config)
                    onLayoutChanged()
                    onShowToast(
                        if (mode == WorkspaceLayoutMode.CURVED_CAROUSEL) "Layout: Curved Carousel"
                        else "Layout: Free Float"
                    )
                }
            }
            SpatialPanel.ChromeZone.ACTION_CLOSE -> {
                if (panel.id == SpatialRenderer.PRIMARY_PANEL_ID) {
                    if (cinemaManager.isVideoActive) {
                        cinemaManager.stopToHome()
                    } else {
                        panel.visible = false
                    }
                } else {
                    panel.visible = false
                }
                mainHandler.post {
                    onLayoutChanged()
                    onShowToast("Window Closed")
                }
            }
            else -> Unit
        }
    }

    private fun onPalmQuickTap() {
        val visible = dockPanel.toggleDockVisibility()
        onShowToast(if (visible) "Quick Controls" else "Dock Hidden")
    }

    private fun onPalmRecenter() {
        renderer.recenterYaw()
        renderer.cursorYawOffsetDeg = 0f
        renderer.cursorPitchOffsetDeg = 0f
        onShowToast("View Recentered")
    }

    private fun onMicrogesture(dir: HandTrackingController.MicrogestureDir) {
        val ptrDir = getPointerDir3()
        when (dir) {
            HandTrackingController.MicrogestureDir.LEFT,
            HandTrackingController.MicrogestureDir.RIGHT -> {
                val forward = dir == HandTrackingController.MicrogestureDir.RIGHT
                val chromeHit = renderer.raycastChrome(rayOrigin, getPointerDir3(), tmpLocalXy)
            ?.takeIf { it.second.name.startsWith("ACTION_") }
        if (chromeHit != null) {
            val key = "${chromeHit.first.id}:${chromeHit.second.name}"
            if (key != dwellPanelId) {
                dwellPanelId = key
                dwellStartMs = now
                dwellTriggered = false
                renderer.gazeDwellProgress = 0f
                return
            }
            if (!dwellTriggered) {
                val elapsed = now - dwellStartMs
                val progress = (elapsed.toFloat() / gazeDwellDurationMs).coerceIn(0f, 1f)
                renderer.gazeDwellProgress = progress
                if (progress >= 1f) {
                    dwellTriggered = true
                    renderer.gazeDwellProgress = 0f
                    executeChromeAction(chromeHit.first, chromeHit.second)
                }
            }
            return
        }

        val hit = raycastActivePointer(hitUv)
                val overBrowser = hit?.id == SpatialBrowserPanel.PANEL_ID ||
                    (browserPanel.panel.visible && !cinemaManager.isVideoActive)
                if (overBrowser) {
                    dockPanel.findHostForPanel(SpatialBrowserPanel.PANEL_ID)
                        ?.navigateWebView(forward) { handled ->
                            onShowToast(
                                if (handled) (if (forward) "Browser: Forward" else "Browser: Back")
                                else (if (forward) "No Forward Page" else "No Back Page")
                            )
                        }
                } else {
                    cinemaManager.seekByMs(if (forward) 10_000L else -10_000L)
                    onShowToast(if (forward) "Seek +10s" else "Seek -10s")
                }
            }
            HandTrackingController.MicrogestureDir.UP,
            HandTrackingController.MicrogestureDir.DOWN -> {
                val isUp = dir == HandTrackingController.MicrogestureDir.UP
                val hitPanel = raycastActivePointer(hitUv)
                val hitChrome = renderer.raycastChrome(rayOrigin, ptrDir, tmpLocalXy)
                if (hitPanel == null && hitChrome == null) {
                    val next = renderer.adjustPassthroughVisibility(if (isUp) 0.12f else -0.12f, holding = false)
                    vrPrefs.save(renderer.config)
                    onShowToast("Passthrough: ${(next * 100).toInt()}%")
                } else {
                    renderer.adjustMusicVolume(raise = isUp)
                    onShowToast(if (isUp) "Volume +" else "Volume -")
                }
            }
            HandTrackingController.MicrogestureDir.NONE -> Unit
        }
    }

    private fun triggerRingItem(hoverIdx: Int) {
        val action = renderer.radialAppRing.actionForIndex(hoverIdx) ?: return
        renderer.radialAppRing.hide()
        mainHandler.post { onRingAction(action) }
    }

    fun handleQuickTapOnPanel(panel: SpatialPanel) {
        if (panel.id == SpatialRenderer.PRIMARY_PANEL_ID && cinemaManager.isVideoActive) {
            val playing = cinemaManager.togglePlayPause()
            onShowToast(if (playing) "Cinema: Playing" else "Cinema: Paused")
        }
        val now = System.currentTimeMillis()
        if (lastQuickTapPanelId == panel.id && now - lastQuickTapMs <= 450L) {
            lastQuickTapPanelId = null
            lastQuickTapMs = 0L
            togglePanelFocus(panel)
        } else {
            lastQuickTapPanelId = panel.id
            lastQuickTapMs = now
        }
    }

    fun togglePanelFocus(panel: SpatialPanel) {
        if (panel.id == SpatialDockPanel.DOCK_PANEL_ID || panel.id == CinemaPlayerManager.SUBTITLE_PANEL_ID) return
        val existing = savedFocusPoses.remove(panel.id)
        if (existing != null) {
            panel.yawDeg = existing.yawDeg
            panel.pitchDeg = existing.pitchDeg
            panel.distanceM = existing.distanceM
            if (panel.id == SpatialRenderer.PRIMARY_PANEL_ID) {
                renderer.primaryTiltDeg = existing.pitchDeg
                val next = renderer.config.copy(screenDistanceM = existing.distanceM)
                renderer.updateConfig(next)
                vrPrefs.save(next)
            }
            onShowToast("Focus restored")
        } else {
            savedFocusPoses[panel.id] = SavedPanelPose(panel.yawDeg, panel.pitchDeg, panel.distanceM)
            val dir = FloatArray(3)
            orientationTracker.getForwardRay(dir)
            val headYaw = Math.toDegrees(atan2(dir[0].toDouble(), -dir[2].toDouble())).toFloat()
            val headPitch = Math.toDegrees(asin(dir[1].coerceIn(-0.95f, 0.95f).toDouble())).toFloat()
            panel.yawDeg = headYaw
            panel.pitchDeg = headPitch
            if (panel.id == SpatialRenderer.PRIMARY_PANEL_ID) {
                renderer.primaryTiltDeg = headPitch
                val next = renderer.config.copy(screenDistanceM = 2.35f)
                renderer.updateConfig(next)
                vrPrefs.save(next)
            } else {
                panel.distanceM = 1.85f
            }
            onShowToast("Focus: Front & Center")
        }
        onLayoutChanged()
    }

    private fun getHandPointerDir3(): FloatArray {
        orientationTracker.getForwardRay(handBaseRayDir)
        val yawOff = renderer.cursorYawOffsetDeg
        val pitchOff = renderer.cursorPitchOffsetDeg
        if (abs(yawOff) < 0.05f && abs(pitchOff) < 0.05f) {
            return handBaseRayDir
        }
        Matrix.setIdentityM(handRotMatrix, 0)
        Matrix.rotateM(handRotMatrix, 0, -yawOff, 0f, 1f, 0f)
        Matrix.rotateM(handRotMatrix, 0, pitchOff, 1f, 0f, 0f)
        handTmpDir4[0] = handBaseRayDir[0]
        handTmpDir4[1] = handBaseRayDir[1]
        handTmpDir4[2] = handBaseRayDir[2]
        handTmpDir4[3] = 0f
        Matrix.multiplyMV(handOffsetDir4, 0, handRotMatrix, 0, handTmpDir4, 0)
        handOutDir3[0] = handOffsetDir4[0]
        handOutDir3[1] = handOffsetDir4[1]
        handOutDir3[2] = handOffsetDir4[2]
        return handOutDir3
    }

    fun onTwoHandScale(scaleDelta: Float) {
        if (renderer.interactionMode == SpatialRenderer.InteractionMode.UI &&
            renderer.interactive3DObjects.hasObjects() &&
            activePinchPanelId == null
        ) {
            if (renderer.interactive3DObjects.scaleActiveBy(scaleDelta * 1.6f)) {
                return
            }
        }
        val nextScale = (renderer.config.screenScale + scaleDelta).coerceIn(0.60f, 1.50f)
        val cfg = renderer.config.copy(screenScale = nextScale)
        renderer.updateConfig(cfg)
        vrPrefs.save(cfg)
        cinemaManager.syncSubtitlePanelPlacement()
    }

    fun handleKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (event?.repeatCount ?: 0 > 0) {
            if (keyCode == KeyEvent.KEYCODE_VOLUME_DOWN && !volumeDownLongHandled) {
                if (System.currentTimeMillis() - volumeDownDownTimeMs >= 550L) {
                    volumeDownLongHandled = true
                    dockPanel.toggleDockVisibility()
                    return true
                }
            }
            return keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN
        }

        when (keyCode) {
            KeyEvent.KEYCODE_VOLUME_UP -> {
                handTrackingController?.wakeHands()
                triggerPrimaryClick()
                return true
            }
            KeyEvent.KEYCODE_VOLUME_DOWN -> {
                handTrackingController?.wakeHands()
                val now = System.currentTimeMillis()
                volumeDownDownTimeMs = now
                if (now - lastVolDownPressMs <= 420L) {
                    lastVolDownPressMs = 0L
                    volumeDownLongHandled = true
                    renderer.triggerQuickPeek()
                    onShowToast("Quick Peek: 5s Passthrough")
                } else {
                    lastVolDownPressMs = now
                    volumeDownLongHandled = false
                }
                return true
            }
            KeyEvent.KEYCODE_BUTTON_A,
            KeyEvent.KEYCODE_ENTER,
            KeyEvent.KEYCODE_DPAD_CENTER -> {
                handTrackingController?.wakeHands()
                triggerPrimaryClick()
                return true
            }
            KeyEvent.KEYCODE_BUTTON_B,
            KeyEvent.KEYCODE_ESCAPE -> {
                handleBackAction()
                return true
            }
            KeyEvent.KEYCODE_BUTTON_L1,
            KeyEvent.KEYCODE_DPAD_LEFT -> {
                cinemaManager.seekByMs(-10_000L)
                return true
            }
            KeyEvent.KEYCODE_BUTTON_R1,
            KeyEvent.KEYCODE_DPAD_RIGHT -> {
                cinemaManager.seekByMs(10_000L)
                return true
            }
            KeyEvent.KEYCODE_BUTTON_START,
            KeyEvent.KEYCODE_MENU -> {
                dockPanel.toggleDockVisibility()
                return true
            }
            KeyEvent.KEYCODE_BUTTON_SELECT -> {
                renderer.recenterYaw()
                renderer.cursorYawOffsetDeg = 0f
                renderer.cursorPitchOffsetDeg = 0f
                return true
            }
            KeyEvent.KEYCODE_BUTTON_L2 -> {
                isLeftTriggerKeyHeld = true
                return true
            }
            KeyEvent.KEYCODE_BUTTON_Y -> {
                val mode = renderer.toggleWorkspaceLayoutMode()
                vrPrefs.save(renderer.config)
                onLayoutChanged()
                onShowToast(
                    if (mode == WorkspaceLayoutMode.CURVED_CAROUSEL) "Layout: Curved Carousel"
                    else "Layout: Free Float"
                )
                return true
            }
            KeyEvent.KEYCODE_BUTTON_X -> {
                val enabled = renderer.toggleMicrogestures()
                vrPrefs.save(renderer.config)
                onShowToast(if (enabled) "Microgestures: ON" else "Microgestures: OFF")
                return true
            }
        }
        return false
    }

    fun handleKeyUp(keyCode: Int): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BUTTON_L2) {
            isLeftTriggerKeyHeld = false
            if (stickDialActive) {
                stickDialActive = false
                renderer.setPassthroughDialHolding(false)
                vrPrefs.save(renderer.config)
            }
            return true
        }
        if (keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) {
            if (!volumeDownLongHandled) {
                handleBackAction()
            }
            volumeDownLongHandled = false
            return true
        }
        return false
    }

    fun handleGenericMotionEvent(event: MotionEvent): Boolean {
        val isJoystick = (event.source and InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK
        val isMouse = (event.source and InputDevice.SOURCE_MOUSE) == InputDevice.SOURCE_MOUSE
        if (!isJoystick && !isMouse) return false

        if (isJoystick) {
            val lTrig = maxOf(
                event.getAxisValue(MotionEvent.AXIS_LTRIGGER),
                event.getAxisValue(MotionEvent.AXIS_BRAKE)
            )
            isLeftTriggerAxisHeld = lTrig > 0.35f
            val triggerHeld = isLeftTriggerKeyHeld || isLeftTriggerAxisHeld

            val rx = event.getAxisValue(MotionEvent.AXIS_Z).let {
                if (abs(it) > 0.15f) it else event.getAxisValue(MotionEvent.AXIS_X)
            }
            val ry = event.getAxisValue(MotionEvent.AXIS_RZ).let {
                if (abs(it) > 0.15f) it else event.getAxisValue(MotionEvent.AXIS_Y)
            }
            if (triggerHeld && abs(ry) > 0.15f) {
                stickDialActive = true
                renderer.adjustPassthroughVisibility(-ry * 0.032f, holding = true)
            } else {
                if (stickDialActive) {
                    stickDialActive = false
                    renderer.setPassthroughDialHolding(false)
                    vrPrefs.save(renderer.config)
                }
                if (abs(rx) > 0.15f || abs(ry) > 0.15f) {
                    renderer.cursorYawOffsetDeg = (renderer.cursorYawOffsetDeg + rx * 2.2f).coerceIn(-35f, 35f)
                    renderer.cursorPitchOffsetDeg = (renderer.cursorPitchOffsetDeg - ry * 2.2f).coerceIn(-25f, 25f)
                }
            }
        }

        if (isMouse) {
            val vScroll = event.getAxisValue(MotionEvent.AXIS_VSCROLL)
            if (abs(vScroll) > 0.01f) {
                val panel = raycastActivePointer(hitUv)
                if (panel != null && !isLeftTriggerKeyHeld && !isLeftTriggerAxisHeld) {
                    dockPanel.findHostForPanel(panel.id)
                        ?.dispatchScrollUV(hitUv[0], hitUv[1], vScroll)
                } else {
                    renderer.adjustPassthroughVisibility(vScroll * 0.075f, holding = false)
                    vrPrefs.save(renderer.config)
                }
            }
            val buttons = event.buttonState
            val leftDown = (buttons and MotionEvent.BUTTON_PRIMARY) != 0
            val wasLeftDown = (mouseButtonsDown and MotionEvent.BUTTON_PRIMARY) != 0
            if (leftDown && !wasLeftDown) {
                val panel = raycastActivePointer(hitUv)
                if (panel != null) {
                    dispatchPanelTouch(panel, hitUv[0], hitUv[1], MotionEvent.ACTION_DOWN)
                }
            } else if (!leftDown && wasLeftDown) {
                val panel = raycastActivePointer(hitUv)
                if (panel != null) {
                    dispatchPanelTouch(panel, hitUv[0], hitUv[1], MotionEvent.ACTION_UP)
                }
            }
            mouseButtonsDown = buttons
        }
        return true
    }

    fun handleVoiceCommand(action: VoiceCommandController.VoiceAction) {
        when (action) {
            VoiceCommandController.VoiceAction.PLAY -> {
                if (!cinemaManager.isPlaying()) cinemaManager.togglePlayPause()
            }
            VoiceCommandController.VoiceAction.PAUSE -> {
                if (cinemaManager.isPlaying()) cinemaManager.togglePlayPause()
            }
            VoiceCommandController.VoiceAction.FORWARD -> cinemaManager.seekByMs(10_000L)
            VoiceCommandController.VoiceAction.BACK -> cinemaManager.seekByMs(-10_000L)
            VoiceCommandController.VoiceAction.RECENTER -> {
                renderer.recenterYaw()
                renderer.cursorYawOffsetDeg = 0f
                renderer.cursorPitchOffsetDeg = 0f
            }
            VoiceCommandController.VoiceAction.LYING_DOWN -> renderer.recenterLyingDown()
            VoiceCommandController.VoiceAction.ENV_CINEMA -> {
                renderer.setEnvironment(EnvironmentMode.CINEMA_HALL)
                vrPrefs.save(renderer.config)
            }
            VoiceCommandController.VoiceAction.ENV_SPACE -> {
                renderer.setEnvironment(EnvironmentMode.SPACE_NEBULA)
                vrPrefs.save(renderer.config)
            }
            VoiceCommandController.VoiceAction.ENV_BLACK -> {
                renderer.setEnvironment(EnvironmentMode.AMOLED_VOID)
                vrPrefs.save(renderer.config)
            }
            VoiceCommandController.VoiceAction.ENV_PASSTHROUGH -> {
                renderer.setEnvironment(EnvironmentMode.PASSTHROUGH)
                vrPrefs.save(renderer.config)
            }
            VoiceCommandController.VoiceAction.DIM_PASSTHROUGH -> {
                renderer.setPassthroughDimmer(renderer.config.passthroughDimmer - 0.2f)
                vrPrefs.save(renderer.config)
            }
            VoiceCommandController.VoiceAction.BRIGHT_PASSTHROUGH -> {
                renderer.setPassthroughDimmer(renderer.config.passthroughDimmer + 0.2f)
                vrPrefs.save(renderer.config)
            }
            VoiceCommandController.VoiceAction.OPEN_BROWSER -> browserPanel.showFrontOrSide(true)
            VoiceCommandController.VoiceAction.OPEN_FILES -> dockPanel.showCinemaControls()
            VoiceCommandController.VoiceAction.HIDE_HANDS -> handTrackingController?.sleepHands()
            VoiceCommandController.VoiceAction.SHOW_HANDS -> handTrackingController?.wakeHands()
        }
        onShowToast("Voice: ${action.name}")
    }

    private fun triggerPrimaryClick() {
        val dir = getPointerDir3()
        if (renderer.radialAppRing.visible) {
            val hover = renderer.radialAppRing.intersectRay(dir)
            if (hover != RadialAppRing.HOVER_NONE) {
                triggerRingItem(hover)
                return
            }
        }
        val chromeHit = renderer.raycastChrome(rayOrigin, dir, tmpLocalXy)
        if (chromeHit != null && chromeHit.second.name.startsWith("ACTION_")) {
            executeChromeAction(chromeHit.first, chromeHit.second)
            return
        }
        val panel = raycastActivePointer(hitUv)
        if (panel != null) {
            dispatchPanelTap(panel, hitUv[0], hitUv[1])
            if (renderer.interactionMode == SpatialRenderer.InteractionMode.UI) {
                handleQuickTapOnPanel(panel)
            }
            return
        }
        when (renderer.interactionMode) {
            SpatialRenderer.InteractionMode.DRAW -> {
                if (!isTriggerDrawing) {
                    isTriggerDrawing = true
                    renderer.airDrawingSystem?.onStrokeStart(dir, 0f)
                    onShowToast("Draw: Stroke started (click again to end)")
                } else {
                    renderer.airDrawingSystem?.onStrokeMove(dir, 0f)
                    renderer.airDrawingSystem?.onStrokeEnd()
                    isTriggerDrawing = false
                }
            }
            SpatialRenderer.InteractionMode.GAME -> {
                renderer.balloonPopGame?.popAtRay(dir)
            }
            SpatialRenderer.InteractionMode.UI -> {
                cinemaManager.togglePlayPause()
            }
        }
    }

    private fun handleBackAction() {
        if (isTriggerDrawing) {
            renderer.airDrawingSystem?.onStrokeEnd()
            isTriggerDrawing = false
        }
        if (renderer.interactionMode == SpatialRenderer.InteractionMode.DRAW) {
            renderer.airDrawingSystem?.exitDrawMode()
        } else if (renderer.interactionMode == SpatialRenderer.InteractionMode.GAME) {
            renderer.balloonPopGame?.stopGame()
        } else if (shizukuAppRunner.appPanel.visible) {
            shizukuAppRunner.sendBackKey()
        } else if (dockPanel.calibrationPanel.visible) {
            dockPanel.calibrationPanel.visible = false
        } else if (dockPanel.cinemaControlsPanel.visible) {
            dockPanel.cinemaControlsPanel.visible = false
        } else if (browserPanel.panel.visible) {
            browserPanel.hide()
        } else {
            renderer.recenterYaw()
        }
    }

    private fun updateDwell() {
        if (isTriggerDrawing && renderer.interactionMode == SpatialRenderer.InteractionMode.DRAW) {
            renderer.airDrawingSystem?.onStrokeMove(getPointerDir3(), 0f)
        }
        val mode = renderer.config.inputMode
        val allowDwell = dwellEnabled || mode == InputMode.GAZE_VOLUME
        if (!allowDwell || handActive || renderer.showHandRay) {
            if (!handActive) {
                renderer.gazeDwellProgress = 0f
            }
            dwellPanelId = null
            return
        }

        val now = System.currentTimeMillis()
        if (renderer.radialAppRing.visible) {
            val ringHover = renderer.radialAppRing.intersectRay(getPointerDir3())
            renderer.radialAppRing.hoveredIndex = ringHover
            if (ringHover != RadialAppRing.HOVER_NONE) {
                if (ringHover != ringDwellIndex) {
                    ringDwellIndex = ringHover
                    ringDwellStartMs = now
                    ringDwellTriggered = false
                    renderer.radialAppRing.dwellProgress = 0f
                } else if (!ringDwellTriggered) {
                    val prog = ((now - ringDwellStartMs).toFloat() / gazeDwellDurationMs).coerceIn(0f, 1f)
                    renderer.radialAppRing.dwellProgress = prog
                    if (prog >= 1f) {
                        ringDwellTriggered = true
                        renderer.radialAppRing.dwellProgress = 0f
                        triggerRingItem(ringHover)
                    }
                }
                return
            }
        }

        val chromeHit = renderer.raycastChrome(rayOrigin, getPointerDir3(), tmpLocalXy)
            ?.takeIf { it.second.name.startsWith("ACTION_") }
        if (chromeHit != null) {
            val key = "${chromeHit.first.id}:${chromeHit.second.name}"
            if (key != dwellPanelId) {
                dwellPanelId = key
                dwellStartMs = now
                dwellTriggered = false
                renderer.gazeDwellProgress = 0f
                return
            }
            if (!dwellTriggered) {
                val elapsed = now - dwellStartMs
                val progress = (elapsed.toFloat() / gazeDwellDurationMs).coerceIn(0f, 1f)
                renderer.gazeDwellProgress = progress
                if (progress >= 1f) {
                    dwellTriggered = true
                    renderer.gazeDwellProgress = 0f
                    executeChromeAction(chromeHit.first, chromeHit.second)
                }
            }
            return
        }

        val hit = raycastActivePointer(hitUv)
        if (hit == null) {
            renderer.gazeDwellProgress = 0f
            dwellPanelId = null
            dwellTriggered = false
            return
        }

        if (hit.id != dwellPanelId) {
            dwellPanelId = hit.id
            dwellStartMs = now
            dwellTriggered = false
            renderer.gazeDwellProgress = 0f
            return
        }

        if (!dwellTriggered) {
            val elapsed = now - dwellStartMs
            val progress = (elapsed.toFloat() / gazeDwellDurationMs).coerceIn(0f, 1f)
            renderer.gazeDwellProgress = progress
            if (progress >= 1f) {
                dwellTriggered = true
                renderer.gazeDwellProgress = 0f
                dispatchPanelTap(hit, hitUv[0], hitUv[1])
            }
        }
    }

    private fun dispatchPanelTap(panel: SpatialPanel, u: Float, v: Float) {
        if (panel.id == ShizukuAppRunner.PANEL_ID) {
            shizukuAppRunner.handlePanelTouchUV(u, v, MotionEvent.ACTION_DOWN)
            shizukuAppRunner.handlePanelTouchUV(u, v, MotionEvent.ACTION_UP)
        } else {
            dockPanel.findHostForPanel(panel.id)?.dispatchTapUV(u, v)
        }
    }

    private fun dispatchPanelTouch(panel: SpatialPanel, u: Float, v: Float, action: Int) {
        if (panel.id == ShizukuAppRunner.PANEL_ID) {
            shizukuAppRunner.handlePanelTouchUV(u, v, action)
        } else {
            dockPanel.findHostForPanel(panel.id)?.dispatchTouchUV(u, v, action)
        }
    }

    private fun raycastActivePointer(outUv: FloatArray): SpatialPanel? {
        return renderer.raycastClosestPanel(
            rayOrigin,
            getPointerDir3(),
            outUv,
            includePrimary = isPrimaryInteractive
        )
    }

    private fun getPointerDir3(): FloatArray {
        orientationTracker.getForwardRay(baseRayDir)
        val yawOff = renderer.cursorYawOffsetDeg
        val pitchOff = renderer.cursorPitchOffsetDeg
        if (abs(yawOff) < 0.05f && abs(pitchOff) < 0.05f) {
            return baseRayDir
        }
        Matrix.setIdentityM(pointerRotMatrix, 0)
        Matrix.rotateM(pointerRotMatrix, 0, -yawOff, 0f, 1f, 0f)
        Matrix.rotateM(pointerRotMatrix, 0, pitchOff, 1f, 0f, 0f)
        tmpBaseDir4[0] = baseRayDir[0]
        tmpBaseDir4[1] = baseRayDir[1]
        tmpBaseDir4[2] = baseRayDir[2]
        tmpBaseDir4[3] = 0f
        Matrix.multiplyMV(offsetRayDir, 0, pointerRotMatrix, 0, tmpBaseDir4, 0)
        outPointerDir3[0] = offsetRayDir[0]
        outPointerDir3[1] = offsetRayDir[1]
        outPointerDir3[2] = offsetRayDir[2]
        return outPointerDir3
    }
}
