import * as THREE from 'three';
import { FilesetResolver, HandLandmarker } from '@mediapipe/tasks-vision';
import { cfg, updateCfg } from './state.js';

const HAND_CONNECTIONS = [
  [0, 1], [1, 2], [2, 3], [3, 4],
  [0, 5], [5, 6], [6, 7], [7, 8],
  [5, 9], [9, 10], [10, 11], [11, 12],
  [9, 13], [13, 14], [14, 15], [15, 16],
  [13, 17], [17, 18], [18, 19], [19, 20],
  [0, 17]
];

const MODEL_URL =
  'https://storage.googleapis.com/mediapipe-models/hand_landmarker/hand_landmarker/float16/1/hand_landmarker.task';
const WASM_ROOT = 'https://cdn.jsdelivr.net/npm/@mediapipe/tasks-vision@0.10.14/wasm';

const _raycaster = new THREE.Raycaster();
const _ndc = new THREE.Vector2(0, 0);

class OneEuroFilter {
  constructor(minCutoff = 1.8, beta = 0.07, dCutoff = 1.0) {
    this.minCutoff = minCutoff;
    this.beta = beta;
    this.dCutoff = dCutoff;
    this.xPrev = null;
    this.dxPrev = 0;
    this.tPrev = 0;
  }

  _alpha(dt, cutoff) {
    const tau = 1.0 / (2 * Math.PI * cutoff);
    return 1.0 / (1.0 + tau / Math.max(dt, 1e-4));
  }

  filter(x, nowSec) {
    if (this.xPrev === null) {
      this.xPrev = x;
      this.tPrev = nowSec;
      return x;
    }
    const dt = Math.max(1e-4, nowSec - this.tPrev);
    this.tPrev = nowSec;
    const dx = (x - this.xPrev) / dt;
    const aD = this._alpha(dt, this.dCutoff);
    const dxHat = aD * dx + (1 - aD) * this.dxPrev;
    this.dxPrev = dxHat;
    const cutoff = this.minCutoff + this.beta * Math.abs(dxHat);
    const a = this._alpha(dt, cutoff);
    const xHat = a * x + (1 - a) * this.xPrev;
    this.xPrev = xHat;
    return xHat;
  }

  reset() {
    this.xPrev = null;
    this.dxPrev = 0;
  }
}

function dist2D(a, b) {
  const dx = a.x - b.x;
  const dy = a.y - b.y;
  return Math.hypot(dx, dy);
}

function isInteractive(el) {
  if (!el || !el.closest) return null;
  return el.closest('button, a, input, select, [data-xr-click], .card-tile, .tab-btn, .pill-btn, .radial-orb, .radial-pill, .radial-center-close');
}

function isTransparentWrapper(el) {
  if (!el) return true;
  const id = el.id;
  if (
    id === 'cam' ||
    id === 'gl-canvas' ||
    id === 'hand-canvas' ||
    id === 'eye-comfort-overlay' ||
    id === 'vignette-overlay' ||
    id === 'gaze-layer' ||
    id === 'css3d-stage' ||
    id === 'hud-diag' ||
    id === 'hud-top-right' ||
    id === 'radial-ring' ||
    id === 'radial-orbs'
  ) {
    return true;
  }
  if (el.classList?.contains('radial-backdrop') || el.classList?.contains('radial-arc-svg')) {
    return true;
  }
  const p = el.parentElement;
  if (p && (p.id === 'css3d-stage' || p.parentElement?.id === 'css3d-stage') && !el.classList?.contains('xr-panel')) {
    return true;
  }
  return false;
}

export class HandsController {
  constructor({ camVideo, handCanvas, gazeLayer, engine, cinema, actions }) {
    this.camVideo = camVideo;
    this.canvas = handCanvas;
    this.ctx = handCanvas.getContext('2d');
    this.gazeLayer = gazeLayer;
    this.gazeFillEls = gazeLayer.querySelectorAll('.gaze-fill');
    this.gazeRightEl = document.getElementById('gaze-reticle-r');
    this.engine = engine;
    this.cinema = cinema;
    this.actions = actions;

    this.landmarker = null;
    this.initializing = false;
    this.ready = false;
    this.sleeping = false;
    this.lastVideoTime = -1;
    this.lastDetectMs = 0;

    // FPS tracking
    this.mlFps = 0;
    this._mlCount = 0;
    this._mlWindowStart = performance.now();

    // Filters & 60fps interpolated cursor state
    this.filterX = new OneEuroFilter(1.8, 0.07);
    this.filterY = new OneEuroFilter(1.8, 0.07);
    this.cursorX = 0;
    this.cursorY = 0;
    this.targetCursorX = 0;
    this.targetCursorY = 0;
    this.snapCursorX = null;
    this.snapCursorY = null;
    this.hasCursor = false;
    this.activeHandCount = 0;
    this.lastValidHandMs = 0;
    this.lastSeenHandMs = performance.now();

    // Pinch & freeze state
    this.pinching = false;
    this.prevNormDist = 1.0;
    this.lastPinchDist = 1.0;
    this.freezeUntilMs = 0;
    this.pinchStartMs = 0;
    this.lastPinchUpMs = 0;
    this.pinchStartX = 0;
    this.pinchStartY = 0;
    this.pinchMode = 'none'; // 'none' | 'grabPanel' | 'panelPending' | 'resizePanel' | 'dragPanel' | 'dimmer' | 'ui' | 'ui-bg' | 'ring-bg' | 'world' | 'cinema'
    this.dragPanelEl = null;
    this.dragPanelId = null;
    this.dragPanelStartLeft = 0;
    this.dragPanelStartTop = 0;
    this.dimmerStartAlpha = cfg.passthroughAlpha;
    this.recenterFiredInPinch = false;
    this.lastPalmSize = 0.14;

    // Two-hand scale state
    this.twoHandBaseDist = 0;
    this.twoHandBaseSize = cfg.screenSize;
    this.twoHandScalingPanel = false;

    // Claw & Fist posture timers
    this.clawStartMs = 0;
    this.clawFired = false;
    this.clawX = 0;
    this.clawY = 0;
    this.fistStartMs = 0;
    this.fistFired = false;

    // Microgesture swipe inside fist
    this.fistThumbAnchorX = 0;
    this.fistThumbAnchorY = 0;
    this.fistHasAnchor = false;
    this.lastMicroMs = 0;

    // Point Dwell & Hover state
    this.hoverEl = null;
    this.hoverPanelEl = null;
    this.hoverHandleEl = null;
    this.hoverGrabEl = null;
    this.hoverIsRing = false;
    this.dwellStartMs = 0;
    this.dwellFired = false;

    // Gaze Dwell state
    this.gazeEl = null;
    this.gazeStartMs = 0;
    this.gazeFired = false;

    // Gamepad edge state
    this.prevGamepadButtons = new Uint8Array(18);
    this.prevAxisCooldownMs = 0;

    // Cached screen coordinates array (pre-allocated for 21 landmarks * 2 hands)
    this.scrPts = [
      Array.from({ length: 21 }, () => ({ x: 0, y: 0 })),
      Array.from({ length: 21 }, () => ({ x: 0, y: 0 }))
    ];

    this._resize();
    window.addEventListener('resize', () => this._resize());
    this._bindKeyboard();
  }

  _resize() {
    // Strictly 1x DPR for fast 2D canvas drawing on mobile Chrome
    this.canvas.width = window.innerWidth;
    this.canvas.height = window.innerHeight;
  }

  async init() {
    if (this.ready || this.initializing) return;
    this.initializing = true;
    try {
      const vision = await FilesetResolver.forVisionTasks(WASM_ROOT);
      try {
        this.landmarker = await HandLandmarker.createFromOptions(vision, {
          baseOptions: { modelAssetPath: MODEL_URL, delegate: 'GPU' },
          runningMode: 'VIDEO',
          numHands: cfg.numHands
        });
      } catch {
        this.landmarker = await HandLandmarker.createFromOptions(vision, {
          baseOptions: { modelAssetPath: MODEL_URL, delegate: 'CPU' },
          runningMode: 'VIDEO',
          numHands: cfg.numHands
        });
      }
      this.ready = true;
    } catch {
      this.ready = false;
    } finally {
      this.initializing = false;
    }
  }

  setNumHands(n) {
    if (!this.landmarker) return;
    try {
      this.landmarker.setOptions({ numHands: n });
    } catch {}
  }

  wakeHands() {
    this.sleeping = false;
    this.lastSeenHandMs = performance.now();
    this.actions.onSleepChange?.(false);
  }

  // Exact object-fit: cover mapping matching #cam
  toScr(lm, out) {
    const vw = this.camVideo.videoWidth || 640;
    const vh = this.camVideo.videoHeight || 480;
    const sw = this.canvas.width;
    const sh = this.canvas.height;
    const scale = Math.max(sw / vw, sh / vh);
    const drawW = vw * scale;
    const drawH = vh * scale;
    const offX = (sw - drawW) * 0.5;
    const offY = (sh - drawH) * 0.5;
    out.x = lm.x * drawW + offX;
    out.y = lm.y * drawH + offY;
  }

  _bindKeyboard() {
    window.addEventListener('keydown', (e) => {
      if (e.target && (e.target.tagName === 'INPUT' || e.target.tagName === 'SELECT')) return;
      this.wakeHands();
      const k = e.key.toLowerCase();
      if (e.code === 'Space') {
        e.preventDefault();
        this._triggerClickOrPlay();
      } else if (e.key === 'ArrowLeft') {
        this.cinema.seekBy(-10);
      } else if (e.key === 'ArrowRight') {
        this.cinema.seekBy(10);
      } else if (e.key === 'ArrowUp') {
        updateCfg({ passthroughAlpha: Math.min(1, +(cfg.passthroughAlpha + 0.1).toFixed(2)) });
      } else if (e.key === 'ArrowDown') {
        updateCfg({ passthroughAlpha: Math.max(0, +(cfg.passthroughAlpha - 0.1).toFixed(2)) });
      } else if (k === 'r') {
        this.actions.recenter();
      } else if (k === 'l') {
        this.actions.lyingDown();
      } else if (k === 'v') {
        this.actions.toggleSbs();
      } else if (k === 't') {
        this.actions.toggleTheater();
      } else if (k === 'p') {
        this.actions.quickPeek();
      } else if (k === 'm') {
        this.actions.toggleMenu();
      } else if (k === 'b') {
        this.actions.toggleVoice?.();
      }
    });
  }

  _pollGamepad(nowMs) {
    const pads = navigator.getGamepads ? navigator.getGamepads() : null;
    if (!pads) return;
    let pad = null;
    for (let i = 0; i < pads.length; i++) {
      if (pads[i] && pads[i].connected) {
        pad = pads[i];
        break;
      }
    }
    if (!pad) return;

    const btnCount = Math.min(pad.buttons.length, this.prevGamepadButtons.length);
    for (let b = 0; b < btnCount; b++) {
      const pressed = pad.buttons[b].pressed ? 1 : 0;
      if (pressed && !this.prevGamepadButtons[b]) {
        this.wakeHands();
        if (b === 0) this._triggerClickOrPlay(); // A
        else if (b === 1) this.actions.toggleMenu(); // B
        else if (b === 2) this.actions.recenter(); // X
        else if (b === 3) this.actions.toggleSbs(); // Y
        else if (b === 12) updateCfg({ passthroughAlpha: Math.min(1, +(cfg.passthroughAlpha + 0.1).toFixed(2)) });
        else if (b === 13) updateCfg({ passthroughAlpha: Math.max(0, +(cfg.passthroughAlpha - 0.1).toFixed(2)) });
        else if (b === 14) this.cinema.seekBy(-10);
        else if (b === 15) this.cinema.seekBy(10);
      }
      this.prevGamepadButtons[b] = pressed;
    }

    if (pad.axes.length >= 2 && nowMs - this.prevAxisCooldownMs > 280) {
      const ax = pad.axes[0];
      const ay = pad.axes[1];
      if (Math.abs(ax) > 0.65) {
        this.cinema.seekBy(ax > 0 ? 10 : -10);
        this.prevAxisCooldownMs = nowMs;
      } else if (Math.abs(ay) > 0.65) {
        const delta = ay < 0 ? 0.08 : -0.08;
        updateCfg({ passthroughAlpha: Math.max(0, Math.min(1, +(cfg.passthroughAlpha + delta).toFixed(2))) });
        this.prevAxisCooldownMs = nowMs;
      }
    }
  }

  _triggerClickOrPlay() {
    if (this.hoverEl) {
      this.hoverEl.click();
      return;
    }
    if (this.gazeEl) {
      this.gazeEl.click();
      return;
    }
    this.cinema.togglePlayPause();
  }

  _updateGaze(nowMs) {
    const showGaze = cfg.sbsMode || cfg.gazeDwell;
    this.gazeLayer.classList.toggle('hidden', !showGaze);
    this.gazeLayer.classList.toggle('sbs', cfg.sbsMode);
    this.gazeRightEl.classList.toggle('hidden', !cfg.sbsMode);

    if (!showGaze) {
      this._setGazeProgress(0);
      return;
    }

    const cx = cfg.sbsMode ? window.innerWidth * 0.25 : window.innerWidth * 0.5;
    const cy = window.innerHeight * 0.5;
    const hit = isInteractive(document.elementFromPoint(cx, cy));

    if (hit !== this.gazeEl) {
      this.gazeEl = hit;
      this.gazeStartMs = nowMs;
      this.gazeFired = false;
    }

    if (cfg.gazeDwell && this.gazeEl && !this.gazeFired) {
      const elapsed = (nowMs - this.gazeStartMs) / 800;
      this._setGazeProgress(Math.min(1, elapsed));
      if (elapsed >= 1) {
        this.gazeFired = true;
        this.gazeEl.click();
      }
    } else {
      this._setGazeProgress(0);
    }
  }

  _setGazeProgress(p) {
    const offset = 88 * (1 - p);
    for (let i = 0; i < this.gazeFillEls.length; i++) {
      this.gazeFillEls[i].style.strokeDashoffset = offset.toFixed(1);
    }
  }

  isClaw(P) {
    const palm = Math.max(0.03, dist2D(P[0], P[9]));
    const spreadOk =
      dist2D(P[8], P[12]) > palm * 0.23 &&
      dist2D(P[12], P[16]) > palm * 0.19 &&
      dist2D(P[16], P[20]) > palm * 0.19 &&
      dist2D(P[8], P[20]) > palm * 0.84;
    if (!spreadOk) return false;

    const fingers = [
      [5, 6, 8],
      [9, 10, 12],
      [13, 14, 16],
      [17, 18, 20]
    ];
    let curved = 0;
    for (let i = 0; i < 4; i++) {
      const [m, p, t] = fingers[i];
      const seg = dist2D(P[m], P[p]) + dist2D(P[p], P[t]);
      const r = seg > 1e-5 ? dist2D(P[m], P[t]) / seg : 0;
      const ext = dist2D(P[0], P[t]) > dist2D(P[0], P[m]) * 1.22;
      if (ext && r >= 0.56 && r <= 0.90) curved++;
    }
    return curved >= 3;
  }

  _classifyHand(lm) {
    const palmSize = Math.max(0.03, dist2D(lm[0], lm[9]));
    const pinchDist = dist2D(lm[4], lm[8]) / palmSize;
    const indexExt = dist2D(lm[8], lm[0]) / palmSize;
    const midExt = dist2D(lm[12], lm[0]) / palmSize;
    const ringExt = dist2D(lm[16], lm[0]) / palmSize;
    const pinkyExt = dist2D(lm[20], lm[0]) / palmSize;

    const isClaw = this.isClaw(lm);
    const isFist = !isClaw && indexExt < 1.08 && midExt < 1.05 && ringExt < 1.00 && pinkyExt < 0.98;
    const isPointing = !isClaw && indexExt > 1.35 && midExt < 1.22 && ringExt < 1.20;

    return { palmSize, pinchDist, isClaw, isFist, isPointing };
  }

  update(nowMs) {
    this._pollGamepad(nowMs);
    this._updateGaze(nowMs);

    const ctx = this.ctx;
    ctx.clearRect(0, 0, this.canvas.width, this.canvas.height);

    // Auto-sleep ML in Cinema when video plays & hands absent for 6s
    const videoPlaying = this.cinema.hasMedia && !this.cinema.video.paused;
    if (cfg.autoSleepHands && videoPlaying && !this.sleeping && nowMs - this.lastSeenHandMs > 6000) {
      this.sleeping = true;
      this.actions.onSleepChange?.(true);
    }

    if (!cfg.handTracking || !this.ready || !this.engine.camActive || this.sleeping) {
      this.mlFps = 0;
      this.activeHandCount = 0;
      return;
    }

    // Decouple MediaPipe (~22Hz max, 45ms interval) from 60fps render loop
    const canDetect =
      nowMs - this.lastDetectMs >= 45 &&
      this.camVideo.readyState >= 2 &&
      this.camVideo.currentTime !== this.lastVideoTime;

    if (!canDetect) {
      this._renderInterpolatedFrame(nowMs);
      return;
    }

    this.lastDetectMs = nowMs;
    this.lastVideoTime = this.camVideo.currentTime;
    const t0 = performance.now();
    let res = null;
    try {
      res = this.landmarker.detectForVideo(this.camVideo, t0);
    } catch {
      this._renderInterpolatedFrame(nowMs);
      return;
    }

    // Update ML FPS meter
    this._mlCount++;
    if (nowMs - this._mlWindowStart >= 1000) {
      this.mlFps = Math.round((this._mlCount * 1000) / (nowMs - this._mlWindowStart));
      this._mlCount = 0;
      this._mlWindowStart = nowMs;
    }

    const hands = res?.landmarks || [];
    if (!hands.length) {
      this.clawStartMs = 0;
      this.clawFired = false;
      this.fistStartMs = 0;
      this.fistHasAnchor = false;
      if (nowMs - this.lastValidHandMs > 140) {
        this.hasCursor = false;
        this.activeHandCount = 0;
        this._clearHover();
        if (this.pinching) {
          this._onPinchEnd();
        }
        if (this.twoHandBaseDist > 0) {
          this.twoHandBaseDist = 0;
          this.actions.onTwoHandScaleEnd?.();
        }
      } else {
        this._renderInterpolatedFrame(nowMs);
      }
      return;
    }

    this.lastSeenHandMs = nowMs;
    this.lastValidHandMs = nowMs;
    this.activeHandCount = Math.min(hands.length, 2);

    // Map landmarks to exact cover screen coordinates
    for (let h = 0; h < this.activeHandCount; h++) {
      const lm = hands[h];
      const pts = this.scrPts[h];
      for (let i = 0; i < 21; i++) {
        this.toScr(lm[i], pts[i]);
      }
      if (cfg.showSkeleton) {
        this._drawSkeleton(pts);
      }
    }

    // Two-Hand Pinch Scale
    if (cfg.numHands === 2 && hands.length === 2) {
      const c0 = this._classifyHand(hands[0]);
      const c1 = this._classifyHand(hands[1]);
      if (c0.pinchDist < 0.42 && c1.pinchDist < 0.42) {
        const x0 = (this.scrPts[0][4].x + this.scrPts[0][8].x) * 0.5;
        const y0 = (this.scrPts[0][4].y + this.scrPts[0][8].y) * 0.5;
        const x1 = (this.scrPts[1][4].x + this.scrPts[1][8].x) * 0.5;
        const y1 = (this.scrPts[1][4].y + this.scrPts[1][8].y) * 0.5;
        const d = Math.hypot(x0 - x1, y0 - y1);
        if (this.twoHandBaseDist === 0) {
          this.twoHandBaseDist = Math.max(40, d);
          this.twoHandBaseSize = cfg.screenSize;
          this.twoHandScalingPanel = Boolean(this.actions.onTwoHandScaleStart?.(x0, y0, x1, y1));
        } else {
          const factor = d / this.twoHandBaseDist;
          if (!this.actions.onTwoHandScale?.(factor)) {
            const nextSize = Math.max(0.5, Math.min(2.2, +(this.twoHandBaseSize * factor).toFixed(2)));
            updateCfg({ screenSize: nextSize });
            this.cinema.rebuildGeometry();
          }
        }
      } else if (this.twoHandBaseDist > 0) {
        this.twoHandBaseDist = 0;
        this.twoHandScalingPanel = false;
        this.actions.onTwoHandScaleEnd?.();
      }
    } else if (this.twoHandBaseDist > 0) {
      this.twoHandBaseDist = 0;
      this.twoHandScalingPanel = false;
      this.actions.onTwoHandScaleEnd?.();
    }

    // Primary Hand Interaction (respects Swap L/R Hands)
    const primaryIdx = cfg.swapHands && hands.length > 1 ? 1 : 0;
    const lm = hands[primaryIdx];
    const pts = this.scrPts[primaryIdx];
    const info = this._classifyHand(lm);
    this.lastPalmSize = info.palmSize;
    this.lastPinchDist = info.pinchDist;

    // Cursor anchor (midpoint of thumb & index when pinching/closing, else index tip)
    const rawX = info.pinchDist < 0.48 ? (pts[4].x + pts[8].x) * 0.5 : pts[8].x;
    const rawY = info.pinchDist < 0.48 ? (pts[4].y + pts[8].y) * 0.5 : pts[8].y;

    // 65ms Precision Pinch-Drop Lock when pinch ratio crosses < 0.46 downward toward < 0.35
    if (!this.pinching && this.prevNormDist >= 0.46 && info.pinchDist < 0.46) {
      this.freezeUntilMs = nowMs + 65;
    }
    this.prevNormDist = info.pinchDist;

    if (nowMs >= this.freezeUntilMs) {
      this.targetCursorX = this.filterX.filter(rawX, nowMs * 0.001);
      this.targetCursorY = this.filterY.filter(rawY, nowMs * 0.001);
      if (!this.hasCursor) {
        this.cursorX = this.targetCursorX;
        this.cursorY = this.targetCursorY;
      } else {
        this.cursorX += (this.targetCursorX - this.cursorX) * 0.55;
        this.cursorY += (this.targetCursorY - this.cursorY) * 0.55;
      }
    }
    this.hasCursor = true;
    this.actions.onFingertipMove?.(
      (this.cursorX / Math.max(1, window.innerWidth)) * 2 - 1,
      -(this.cursorY / Math.max(1, window.innerHeight)) * 2 + 1
    );

    // Claw-Only Radial Ring Trigger (held steady 0.35s, anchored in place on open)
    if (info.isClaw && !this.pinching) {
      this.clawX = pts[9].x;
      this.clawY = pts[9].y;
      if (!this.clawStartMs) this.clawStartMs = nowMs;
      if (!this.clawFired && nowMs - this.clawStartMs >= 350) {
        this.clawFired = true;
        this.actions.openRadialMenu(this.clawX, this.clawY);
      }
    } else {
      this.clawStartMs = 0;
      this.clawFired = false;
    }

    // Fist held 0.28s -> Close Radial Ring & Menus + Optional Microgestures
    if (info.isFist && !this.pinching) {
      if (!this.fistStartMs) this.fistStartMs = nowMs;
      if (!this.fistFired && nowMs - this.fistStartMs >= 280) {
        this.fistFired = true;
        this.actions.closeMenus();
      }
      if (cfg.microgestures) {
        if (!this.fistHasAnchor) {
          this.fistThumbAnchorX = pts[4].x;
          this.fistThumbAnchorY = pts[4].y;
          this.fistHasAnchor = true;
        } else if (nowMs - this.lastMicroMs > 520) {
          const dx = pts[4].x - this.fistThumbAnchorX;
          const dy = pts[4].y - this.fistThumbAnchorY;
          if (Math.abs(dx) > 46 && Math.abs(dx) > Math.abs(dy)) {
            this.cinema.seekBy(dx > 0 ? 10 : -10);
            this.lastMicroMs = nowMs;
            this.fistThumbAnchorX = pts[4].x;
          } else if (Math.abs(dy) > 46 && Math.abs(dy) > Math.abs(dx)) {
            const nextVol = Math.max(0, Math.min(2, +(cfg.volumeBoost + (dy < 0 ? 0.15 : -0.15)).toFixed(2)));
            updateCfg({ volumeBoost: nextVol });
            this.cinema.syncAudioConfig();
            this.lastMicroMs = nowMs;
            this.fistThumbAnchorY = pts[4].y;
          }
        }
      }
    } else {
      this.fistStartMs = 0;
      this.fistFired = false;
      this.fistHasAnchor = false;
    }

    // Pinch Start (< 0.35) / Hold / Release (> 0.49) — suppressed during 2-hand resize
    if (this.twoHandBaseDist > 0) {
      if (this.pinching) this._onPinchEnd();
    } else if (!this.pinching && info.pinchDist < 0.35) {
      this._onPinchStart(nowMs);
    } else if (this.pinching && info.pinchDist > 0.49) {
      this._onPinchEnd(nowMs);
    } else if (this.pinching) {
      this._onPinchHold(nowMs);
    }

    // Point + Dwell (0.42s in Radial Ring, 0.50s elsewhere)
    if (!this.pinching && info.isPointing) {
      this._updateDwell(nowMs);
    } else if (!this.pinching) {
      this._updateHoverOnly();
      this.dwellStartMs = 0;
    }

    this._drawCursorAndHud(nowMs);
  }

  _renderInterpolatedFrame(nowMs) {
    if (!this.hasCursor || nowMs - this.lastValidHandMs > 160) return;
    if (cfg.showSkeleton) {
      for (let h = 0; h < this.activeHandCount; h++) {
        this._drawSkeleton(this.scrPts[h]);
      }
    }
    if (nowMs >= this.freezeUntilMs) {
      this.cursorX += (this.targetCursorX - this.cursorX) * 0.45;
      this.cursorY += (this.targetCursorY - this.cursorY) * 0.45;
    }
    if (this.pinching) {
      this._onPinchHold(nowMs);
    } else if (this.dwellStartMs > 0) {
      this._updateDwell(nowMs);
    } else {
      this._updateHoverOnly();
    }
    this._drawCursorAndHud(nowMs);
  }

  _resolveTarget(x, y) {
    this.snapCursorX = null;
    this.snapCursorY = null;

    // 1. Highest Priority: Radial Ring buttons + 46px magnetic snap when open
    const ring = document.getElementById('radial-ring');
    if (ring && !ring.classList.contains('hidden')) {
      const rRect = ring.getBoundingClientRect();
      const rCx = rRect.left + rRect.width * 0.5;
      const rCy = rRect.top + rRect.height * 0.5;
      const inRing = Math.hypot(x - rCx, y - rCy) <= 195;

      let bestBtn = null;
      let bestDist = Infinity;
      let bestCx = 0;
      let bestCy = 0;
      const ringBtns = ring.querySelectorAll('button');
      for (let i = 0; i < ringBtns.length; i++) {
        const b = ringBtns[i];
        if (b.classList.contains('hidden')) continue;
        const br = b.getBoundingClientRect();
        if (br.width < 2 || br.height < 2) continue;
        const bcx = br.left + br.width * 0.5;
        const bcy = br.top + br.height * 0.5;
        const d = Math.hypot(x - bcx, y - bcy);
        const isOrb = b.classList.contains('radial-orb') || b.classList.contains('radial-center-close');
        const snapRad = isOrb ? 46 : 30;
        const insidePill = !isOrb && x >= br.left - 8 && x <= br.right + 8 && y >= br.top - 8 && y <= br.bottom + 8;
        if ((d <= snapRad || insidePill) && d < bestDist) {
          bestDist = d;
          bestBtn = b;
          bestCx = bcx;
          bestCy = bcy;
        }
      }

      if (bestBtn) {
        this.snapCursorX = bestCx;
        this.snapCursorY = bestCy;
        this.actions.onRadialHover?.(bestBtn, true);
        return { kind: 'ring', el: bestBtn, isRing: true };
      }
      this.actions.onRadialHover?.(null, inRing);
      if (inRing) {
        return { kind: 'ring-bg', el: null, isRing: true };
      }
    }

    // 2. Multi-element hit-test filtering out transparent wrappers
    const els = document.elementsFromPoint(x, y);
    for (let i = 0; i < els.length; i++) {
      const el = els[i];
      if (isTransparentWrapper(el)) continue;

      // Active spatial panel controls & shell
      const panelEl = el.closest?.('.xr-panel');
      if (panelEl) {
        const panelHit = this.actions.panelAt?.(x, y);
        if (panelHit) {
          if (panelHit.part === 'button') return { kind: 'ui', el: panelHit.el, panelRec: panelHit.rec };
          if (panelHit.part === 'resize') return { kind: 'resizePanel', el: panelHit.el, panelRec: panelHit.rec };
          if (panelHit.part === 'grab') return { kind: 'grabPanel', el: panelHit.el, panelRec: panelHit.rec };
          return { kind: 'panelBody', el: panelHit.el, panelRec: panelHit.rec };
        }
      }

      // HUD / Settings Menu / Floating bars / Modals
      const interactive = isInteractive(el);
      if (interactive) {
        return { kind: 'ui', el: interactive };
      }
      const header = el.closest?.('.menu-header');
      if (header) {
        return { kind: 'menu-header', el: header };
      }
      if (el.closest?.('#menu-panel, #hud-bottom, #cinema-bar, #draw-bar, #objects-bar, #game-bar, .modal-card, .start-card, #flat-panel-stage')) {
        return { kind: 'ui-bg', el };
      }
    }

    // 3. Fallback: projected 3D quad hit-test for strongly tilted panels
    const quadHit = this.actions.panelAt?.(x, y);
    if (quadHit) {
      if (quadHit.part === 'button') return { kind: 'ui', el: quadHit.el, panelRec: quadHit.rec };
      if (quadHit.part === 'resize') return { kind: 'resizePanel', el: quadHit.el, panelRec: quadHit.rec };
      if (quadHit.part === 'grab') return { kind: 'grabPanel', el: quadHit.el, panelRec: quadHit.rec };
      return { kind: 'panelBody', el: quadHit.el, panelRec: quadHit.rec };
    }

    return { kind: 'empty', el: null };
  }

  _onPinchStart(nowMs) {
    this.pinching = true;
    const isDouble = nowMs - this.lastPinchUpMs < 360;
    this.pinchStartMs = nowMs;
    this.pinchStartX = this.cursorX;
    this.pinchStartY = this.cursorY;
    this.recenterFiredInPinch = false;

    const target = this._resolveTarget(this.cursorX, this.cursorY);

    if (isDouble && target.panelRec && target.kind === 'panelBody') {
      this.actions.onDoublePinch?.(target.panelRec.root);
    }

    if (target.kind === 'ring' || target.kind === 'ui') {
      this.pinchMode = 'ui';
      target.el.click();
    } else if (target.kind === 'ring-bg' || target.kind === 'ui-bg') {
      this.pinchMode = target.kind;
    } else if (target.kind === 'resizePanel' && target.panelRec) {
      this.pinchMode = 'resizePanel';
      this.dragPanelId = target.panelRec.id;
      this.dragPanelEl = target.panelRec.root;
      this.actions.onPanelResizeStart?.(this.dragPanelId, this.cursorX, this.cursorY);
    } else if (target.kind === 'grabPanel' && target.panelRec) {
      this.pinchMode = 'grabPanel';
      this.dragPanelId = target.panelRec.id;
      this.dragPanelEl = target.panelRec.root;
      this.actions.onPanelGrabStart?.(this.dragPanelId, this.cursorX, this.cursorY);
    } else if (target.kind === 'panelBody' && target.panelRec) {
      this.pinchMode = 'panelPending';
      this.dragPanelId = target.panelRec.id;
      this.dragPanelEl = target.panelRec.root;
    } else if (target.kind === 'menu-header') {
      this.pinchMode = 'dragPanel';
      this.dragPanelEl = target.el.closest('#menu-panel');
      const rect = this.dragPanelEl.getBoundingClientRect();
      this.dragPanelEl.style.transform = 'none';
      this.dragPanelEl.style.left = `${rect.left}px`;
      this.dragPanelEl.style.top = `${rect.top}px`;
      this.dragPanelStartLeft = rect.left;
      this.dragPanelStartTop = rect.top;
    } else {
      const nx = (this.cursorX / Math.max(1, window.innerWidth)) * 2 - 1;
      const ny = -(this.cursorY / Math.max(1, window.innerHeight)) * 2 + 1;
      if (this.actions.onWorldPinchStart?.(nx, ny, this.lastPalmSize, this.cursorX, this.cursorY)) {
        this.pinchMode = 'world';
        return;
      }
      // Check 3D Cinema Screen raycast
      _ndc.x = nx;
      _ndc.y = ny;
      _raycaster.setFromCamera(_ndc, this.engine.camera);
      if (this.cinema.hitTestCinema(_raycaster)) {
        this.pinchMode = 'cinema';
        this.cinema.togglePlayPause();
      } else {
        this.pinchMode = 'dimmer';
        this.dimmerStartAlpha = cfg.passthroughAlpha;
      }
    }
  }

  _onPinchHold(nowMs) {
    if (this.pinchMode === 'panelPending' && this.dragPanelId) {
      const moved = Math.hypot(this.cursorX - this.pinchStartX, this.cursorY - this.pinchStartY);
      if (nowMs - this.pinchStartMs > 160 || moved > 12) {
        this.pinchMode = 'grabPanel';
        this.actions.onPanelGrabStart?.(this.dragPanelId, this.cursorX, this.cursorY);
      }
    } else if (this.pinchMode === 'grabPanel' && this.dragPanelId) {
      this.actions.onPanelGrabMove?.(this.dragPanelId, this.cursorX, this.cursorY);
    } else if (this.pinchMode === 'resizePanel' && this.dragPanelId) {
      this.actions.onPanelResizeMove?.(this.dragPanelId, this.cursorX, this.cursorY);
    } else if (this.pinchMode === 'dragPanel' && this.dragPanelEl) {
      const dx = this.cursorX - this.pinchStartX;
      const dy = this.cursorY - this.pinchStartY;
      this.dragPanelEl.style.left = `${this.dragPanelStartLeft + dx}px`;
      this.dragPanelEl.style.top = `${this.dragPanelStartTop + dy}px`;
    } else if (this.pinchMode === 'world') {
      const nx = (this.cursorX / Math.max(1, window.innerWidth)) * 2 - 1;
      const ny = -(this.cursorY / Math.max(1, window.innerHeight)) * 2 + 1;
      this.actions.onWorldPinchMove?.(nx, ny, this.lastPalmSize, this.cursorX, this.cursorY);
    } else if (this.pinchMode === 'dimmer') {
      const dy = this.pinchStartY - this.cursorY;
      // Only activate passthrough scroll when dragging vertically > 28px in empty space
      if (Math.abs(dy) > 28) {
        const effDy = dy - Math.sign(dy) * 28;
        const nextAlpha = Math.max(0, Math.min(1, +(this.dimmerStartAlpha + effDy / 240).toFixed(2)));
        updateCfg({ passthroughAlpha: nextAlpha });
      } else if (!this.recenterFiredInPinch && nowMs - this.pinchStartMs >= 1400 && Math.abs(dy) <= 18) {
        // Hold Palm-Pinch 1.4s -> Hands-Free Recenter View
        this.recenterFiredInPinch = true;
        this.actions.recenter();
      }
    }
  }

  _onPinchEnd() {
    if (this.pinchMode === 'world') {
      this.actions.onWorldPinchEnd?.();
    } else if (this.pinchMode === 'grabPanel' && this.dragPanelId) {
      this.actions.onPanelGrabEnd?.(this.dragPanelId);
    } else if (this.pinchMode === 'resizePanel' && this.dragPanelId) {
      this.actions.onPanelResizeEnd?.(this.dragPanelId);
    } else if (this.pinchMode === 'panelPending' && this.dragPanelId) {
      this.actions.onPanelFocus?.(this.dragPanelId);
    }
    this.lastPinchUpMs = performance.now();
    this.pinching = false;
    this.pinchMode = 'none';
    this.dragPanelEl = null;
    this.dragPanelId = null;
  }

  _clearHover() {
    if (this.hoverEl) {
      this.hoverEl.classList.remove('xr-hover');
      this.hoverEl = null;
    }
    if (this.hoverPanelEl) {
      this.hoverPanelEl.classList.remove('xr-panel-hover');
      this.hoverPanelEl = null;
    }
    if (this.hoverHandleEl) {
      this.hoverHandleEl.classList.remove('xr-handle-hover');
      this.hoverHandleEl = null;
    }
    if (this.hoverGrabEl) {
      this.hoverGrabEl.classList.remove('xr-grab-hover');
      this.hoverGrabEl = null;
    }
    this.hoverIsRing = false;
    this.dwellStartMs = 0;
    this.dwellFired = false;
  }

  _updateHoverOnly() {
    const target = this._resolveTarget(this.cursorX, this.cursorY);
    const nextHoverEl = target.kind === 'ring' || target.kind === 'ui' ? target.el : null;
    const nextPanelEl = target.panelRec?.root || null;
    const nextHandleEl = target.kind === 'resizePanel' ? target.el : null;
    const nextGrabEl = target.kind === 'grabPanel' ? target.el : null;

    if (nextHoverEl !== this.hoverEl) {
      if (this.hoverEl) this.hoverEl.classList.remove('xr-hover');
      this.hoverEl = nextHoverEl;
      if (this.hoverEl) this.hoverEl.classList.add('xr-hover');
      this.dwellStartMs = 0;
      this.dwellFired = false;
    }
    this.hoverIsRing = Boolean(target.isRing);

    if (nextPanelEl !== this.hoverPanelEl) {
      if (this.hoverPanelEl) this.hoverPanelEl.classList.remove('xr-panel-hover');
      this.hoverPanelEl = nextPanelEl;
      if (this.hoverPanelEl) this.hoverPanelEl.classList.add('xr-panel-hover');
    }
    if (nextHandleEl !== this.hoverHandleEl) {
      if (this.hoverHandleEl) this.hoverHandleEl.classList.remove('xr-handle-hover');
      this.hoverHandleEl = nextHandleEl;
      if (this.hoverHandleEl) this.hoverHandleEl.classList.add('xr-handle-hover');
    }
    if (nextGrabEl !== this.hoverGrabEl) {
      if (this.hoverGrabEl) this.hoverGrabEl.classList.remove('xr-grab-hover');
      this.hoverGrabEl = nextGrabEl;
      if (this.hoverGrabEl) this.hoverGrabEl.classList.add('xr-grab-hover');
    }
  }

  _updateDwell(nowMs) {
    this._updateHoverOnly();
    if (!this.hoverEl) {
      this.dwellStartMs = 0;
      this.dwellFired = false;
      return;
    }
    const dwellMs = this.hoverIsRing ? 420 : 500;
    if (!this.dwellStartMs) {
      this.dwellStartMs = nowMs;
      this.dwellFired = false;
    }
    if (!this.dwellFired && nowMs - this.dwellStartMs >= dwellMs) {
      this.dwellFired = true;
      this.hoverEl.click();
    }
  }

  _drawSkeleton(pts) {
    const ctx = this.ctx;
    ctx.strokeStyle = 'rgba(94, 224, 255, 0.72)';
    ctx.lineWidth = 2;
    ctx.beginPath();
    for (let i = 0; i < HAND_CONNECTIONS.length; i++) {
      const [a, b] = HAND_CONNECTIONS[i];
      ctx.moveTo(pts[a].x, pts[a].y);
      ctx.lineTo(pts[b].x, pts[b].y);
    }
    ctx.stroke();

    ctx.fillStyle = '#eef6ff';
    for (let i = 0; i < 21; i++) {
      ctx.beginPath();
      ctx.arc(pts[i].x, pts[i].y, i === 4 || i === 8 ? 4.5 : 2.5, 0, Math.PI * 2);
      ctx.fill();
    }
  }

  _drawCursorAndHud(nowMs) {
    if (!this.hasCursor) return;
    const ctx = this.ctx;
    const x = this.snapCursorX !== null && !this.pinching ? this.snapCursorX : this.cursorX;
    const y = this.snapCursorY !== null && !this.pinching ? this.snapCursorY : this.cursorY;

    // 1. Claw Charge Arc around Palm (0.35s)
    if (this.clawStartMs > 0 && !this.clawFired) {
      const prog = Math.min(1, (nowMs - this.clawStartMs) / 350);
      ctx.beginPath();
      ctx.arc(this.clawX, this.clawY, 34, 0, Math.PI * 2);
      ctx.strokeStyle = 'rgba(94, 224, 255, 0.22)';
      ctx.lineWidth = 4;
      ctx.stroke();

      ctx.beginPath();
      ctx.arc(this.clawX, this.clawY, 34, -Math.PI / 2, -Math.PI / 2 + Math.PI * 2 * prog);
      ctx.strokeStyle = '#5ee0ff';
      ctx.lineWidth = 4.5;
      ctx.lineCap = 'round';
      ctx.stroke();
      ctx.lineCap = 'butt';
    }

    // 2. Precision Cursor (tiny inner dot + outer ring shrinking toward pinch, solid cyan on pinch)
    const norm = Math.max(0.35, Math.min(0.95, this.lastPinchDist));
    const outerR = this.pinching ? 9 : 8 + ((norm - 0.35) / 0.6) * 14;

    ctx.beginPath();
    ctx.arc(x, y, outerR, 0, Math.PI * 2);
    if (this.pinching) {
      ctx.fillStyle = 'rgba(94, 224, 255, 0.92)';
      ctx.fill();
      ctx.lineWidth = 2;
      ctx.strokeStyle = '#ffffff';
      ctx.stroke();
    } else {
      ctx.fillStyle = this.snapCursorX !== null ? 'rgba(94, 224, 255, 0.18)' : 'rgba(94, 224, 255, 0.08)';
      ctx.fill();
      ctx.lineWidth = 2;
      ctx.strokeStyle = '#5ee0ff';
      ctx.stroke();
    }

    ctx.beginPath();
    ctx.arc(x, y, 2.5, 0, Math.PI * 2);
    ctx.fillStyle = '#ffffff';
    ctx.fill();

    // 3. Point Dwell Ring (0.42s in Radial Ring, 0.50s elsewhere)
    if (this.hoverEl && this.dwellStartMs > 0 && !this.dwellFired) {
      const dwellMs = this.hoverIsRing ? 420 : 500;
      const prog = Math.min(1, (nowMs - this.dwellStartMs) / dwellMs);
      ctx.beginPath();
      ctx.arc(x, y, 24, -Math.PI / 2, -Math.PI / 2 + Math.PI * 2 * prog);
      ctx.strokeStyle = '#5ee0ff';
      ctx.lineWidth = 3.5;
      ctx.stroke();
    }

    // 4. Hold Pinch Recenter Ring (1.4s)
    if (this.pinching && this.pinchMode === 'dimmer' && !this.recenterFiredInPinch && Math.abs(this.pinchStartY - y) <= 18) {
      const prog = Math.min(1, (nowMs - this.pinchStartMs) / 1400);
      if (prog > 0.15) {
        ctx.beginPath();
        ctx.arc(x, y, 26, -Math.PI / 2, -Math.PI / 2 + Math.PI * 2 * prog);
        ctx.strokeStyle = '#ffffff';
        ctx.lineWidth = 3;
        ctx.stroke();
      }
    }

    // 5. Vertical Empty-Space Pinch Drag (>28px) -> Passthrough Dimmer Dial HUD
    if (this.pinching && this.pinchMode === 'dimmer' && Math.abs(this.pinchStartY - y) > 28) {
      const dx = x + 56;
      const dy = y;
      const pct = Math.round(cfg.passthroughAlpha * 100);
      ctx.beginPath();
      ctx.arc(dx, dy, 28, 0, Math.PI * 2);
      ctx.fillStyle = 'rgba(8, 12, 24, 0.9)';
      ctx.fill();
      ctx.strokeStyle = 'rgba(94, 224, 255, 0.25)';
      ctx.lineWidth = 4;
      ctx.stroke();

      ctx.beginPath();
      ctx.arc(dx, dy, 28, -Math.PI / 2, -Math.PI / 2 + Math.PI * 2 * cfg.passthroughAlpha);
      ctx.strokeStyle = '#5ee0ff';
      ctx.lineWidth = 4;
      ctx.stroke();

      ctx.fillStyle = '#eef6ff';
      ctx.font = '700 12px system-ui, sans-serif';
      ctx.textAlign = 'center';
      ctx.textBaseline = 'middle';
      ctx.fillText(`${pct}%`, dx, dy);
    }
  }
}
