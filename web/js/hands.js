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
  if (!el) return null;
  return el.closest('button, a, input, select, [data-xr-click], .card-tile, .tab-btn, .pill-btn, .radial-item');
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
    this.skipNextFrame = false;

    // FPS tracking
    this.mlFps = 0;
    this._mlCount = 0;
    this._mlWindowStart = performance.now();

    // Filters & cursor state
    this.filterX = new OneEuroFilter(1.8, 0.07);
    this.filterY = new OneEuroFilter(1.8, 0.07);
    this.cursorX = 0;
    this.cursorY = 0;
    this.hasCursor = false;
    this.lastValidHandMs = 0;
    this.lastSeenHandMs = performance.now();

    // Pinch & freeze state
    this.pinching = false;
    this.prevNormDist = 1.0;
    this.freezeUntilMs = 0;
    this.pinchStartMs = 0;
    this.lastPinchUpMs = 0;
    this.pinchStartX = 0;
    this.pinchStartY = 0;
    this.pinchMode = 'none'; // 'none' | 'dragPanel' | 'dimmer' | 'ui' | 'world'
    this.dragPanelEl = null;
    this.dragPanelStartLeft = 0;
    this.dragPanelStartTop = 0;
    this.dimmerStartAlpha = cfg.passthroughAlpha;
    this.recenterFiredInPinch = false;
    this.lastPalmSize = 0.14;

    // Two-hand scale state
    this.twoHandBaseDist = 0;
    this.twoHandBaseSize = cfg.screenSize;

    // Posture timers
    this.palmStartMs = 0;
    this.palmFired = false;
    this.fistStartMs = 0;
    this.fistFired = false;

    // Microgesture swipe inside fist
    this.fistThumbAnchorX = 0;
    this.fistThumbAnchorY = 0;
    this.fistHasAnchor = false;
    this.lastMicroMs = 0;

    // Point Dwell state
    this.hoverEl = null;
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
    const vw = this.camVideo.videoWidth || 1280;
    const vh = this.camVideo.videoHeight || 720;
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

  _classifyHand(lm) {
    const palmSize = Math.max(0.03, dist2D(lm[0], lm[9]));
    const pinchDist = dist2D(lm[4], lm[8]) / palmSize;
    const indexExt = dist2D(lm[8], lm[0]) / palmSize;
    const midExt = dist2D(lm[12], lm[0]) / palmSize;
    const ringExt = dist2D(lm[16], lm[0]) / palmSize;
    const pinkyExt = dist2D(lm[20], lm[0]) / palmSize;

    const isOpenPalm = indexExt > 1.55 && midExt > 1.55 && ringExt > 1.45 && pinkyExt > 1.35 && pinchDist > 0.5;
    const isFist = indexExt < 1.05 && midExt < 1.02 && ringExt < 0.98 && pinkyExt < 0.95;
    const isPointing = indexExt > 1.45 && midExt < 1.1 && ringExt < 1.05;

    return { palmSize, pinchDist, isOpenPalm, isFist, isPointing };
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
      return;
    }

    if (this.camVideo.readyState < 2 || this.camVideo.currentTime === this.lastVideoTime) {
      this._renderCoastingOrVisuals(nowMs);
      return;
    }

    if (this.skipNextFrame) {
      this.skipNextFrame = false;
      this._renderCoastingOrVisuals(nowMs);
      return;
    }

    this.lastVideoTime = this.camVideo.currentTime;
    const t0 = performance.now();
    let res = null;
    try {
      res = this.landmarker.detectForVideo(this.camVideo, t0);
    } catch {
      return;
    }
    const inferMs = performance.now() - t0;
    if (inferMs > 32) {
      this.skipNextFrame = true;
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
      this.palmStartMs = 0;
      this.fistStartMs = 0;
      this.fistHasAnchor = false;
      if (nowMs - this.lastValidHandMs > 100) {
        this.hasCursor = false;
        this._clearHover();
        if (this.pinching) {
          this.pinching = false;
          this.pinchMode = 'none';
        }
      } else {
        this._renderCoastingOrVisuals(nowMs);
      }
      return;
    }

    this.lastSeenHandMs = nowMs;
    this.lastValidHandMs = nowMs;

    // Map landmarks to exact cover screen coordinates
    for (let h = 0; h < Math.min(hands.length, 2); h++) {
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
      if (c0.pinchDist < 0.4 && c1.pinchDist < 0.4) {
        const d = Math.hypot(
          this.scrPts[0][8].x - this.scrPts[1][8].x,
          this.scrPts[0][8].y - this.scrPts[1][8].y
        );
        if (this.twoHandBaseDist === 0) {
          this.twoHandBaseDist = Math.max(40, d);
          this.twoHandBaseSize = cfg.screenSize;
          this.actions.onTwoHandScaleStart?.();
        } else {
          const factor = d / this.twoHandBaseDist;
          if (!this.actions.onTwoHandScale?.(factor)) {
            const nextSize = Math.max(0.5, Math.min(2.2, +(this.twoHandBaseSize * factor).toFixed(2)));
            updateCfg({ screenSize: nextSize });
            this.cinema.rebuildGeometry();
          }
        }
      } else {
        this.twoHandBaseDist = 0;
      }
    } else {
      this.twoHandBaseDist = 0;
    }

    // Primary Hand Interaction (respects Swap L/R Hands)
    const primaryIdx = cfg.swapHands && hands.length > 1 ? 1 : 0;
    const lm = hands[primaryIdx];
    const pts = this.scrPts[primaryIdx];
    const info = this._classifyHand(lm);
    this.lastPalmSize = info.palmSize;

    // Cursor anchor (midpoint of thumb & index when pinching/closing, else index tip)
    const rawX = info.pinchDist < 0.48 ? (pts[4].x + pts[8].x) * 0.5 : pts[8].x;
    const rawY = info.pinchDist < 0.48 ? (pts[4].y + pts[8].y) * 0.5 : pts[8].y;

    // 55ms Pinch-Drop Cursor Freeze when fingers start closing fast
    const closingDelta = info.pinchDist - this.prevNormDist;
    this.prevNormDist = info.pinchDist;
    if (!this.pinching && info.pinchDist < 0.48 && closingDelta < -0.025) {
      this.freezeUntilMs = nowMs + 55;
    }

    if (nowMs >= this.freezeUntilMs) {
      this.cursorX = this.filterX.filter(rawX, nowMs * 0.001);
      this.cursorY = this.filterY.filter(rawY, nowMs * 0.001);
    }
    this.hasCursor = true;
    this.actions.onFingertipMove?.(
      (this.cursorX / Math.max(1, window.innerWidth)) * 2 - 1,
      -(this.cursorY / Math.max(1, window.innerHeight)) * 2 + 1
    );

    // Open Palm held 0.45s -> Palm-Anchored Radial Ring (follows palm smoothly)
    if (info.isOpenPalm && !this.pinching) {
      if (!this.palmStartMs) this.palmStartMs = nowMs;
      if (!this.palmFired && nowMs - this.palmStartMs >= 450) {
        this.palmFired = true;
        this.actions.openRadialMenu(pts[9].x, pts[9].y);
      } else if (this.palmFired) {
        this.actions.updateRadialMenu?.(pts[9].x, pts[9].y);
      }
    } else {
      this.palmStartMs = 0;
      this.palmFired = false;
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

    // Pinch Start / Hold / Release
    if (!this.pinching && info.pinchDist < 0.34) {
      this._onPinchStart(nowMs);
    } else if (this.pinching && info.pinchDist > 0.48) {
      this._onPinchEnd(nowMs);
    } else if (this.pinching) {
      this._onPinchHold(nowMs);
    }

    // Point + Dwell (0.50s)
    if (!this.pinching && info.isPointing) {
      this._updateDwell(nowMs);
    } else if (!this.pinching) {
      this._updateHoverOnly();
      this.dwellStartMs = 0;
    }

    this._drawCursorAndHud(nowMs);
  }

  _onPinchStart(nowMs) {
    this.pinching = true;
    const isDouble = nowMs - this.lastPinchUpMs < 360;
    this.pinchStartMs = nowMs;
    this.pinchStartX = this.cursorX;
    this.pinchStartY = this.cursorY;
    this.recenterFiredInPinch = false;

    const el = document.elementFromPoint(this.cursorX, this.cursorY);
    const header = el?.closest('.menu-header');
    const panelGrab = el?.closest('.panel-grab');
    const interactive = isInteractive(el);

    if (isDouble && el?.closest('.xr-panel')) {
      this.actions.onDoublePinch?.(el.closest('.xr-panel'));
    }

    if (panelGrab) {
      this.pinchMode = 'grabPanel';
      this.dragPanelEl = panelGrab.closest('.xr-panel');
      this.actions.onPanelGrabStart?.(this.dragPanelEl.dataset.panelId, this.cursorX, this.cursorY);
    } else if (header) {
      this.pinchMode = 'dragPanel';
      this.dragPanelEl = header.closest('#menu-panel');
      const rect = this.dragPanelEl.getBoundingClientRect();
      this.dragPanelEl.style.transform = 'none';
      this.dragPanelEl.style.left = `${rect.left}px`;
      this.dragPanelEl.style.top = `${rect.top}px`;
      this.dragPanelStartLeft = rect.left;
      this.dragPanelStartTop = rect.top;
    } else if (interactive) {
      this.pinchMode = 'ui';
      interactive.click();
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
    if (this.pinchMode === 'grabPanel' && this.dragPanelEl) {
      this.actions.onPanelGrabMove?.(this.dragPanelEl.dataset.panelId, this.cursorX, this.cursorY);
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
      if (Math.abs(dy) > 12) {
        const nextAlpha = Math.max(0, Math.min(1, +(this.dimmerStartAlpha + dy / 260).toFixed(2)));
        updateCfg({ passthroughAlpha: nextAlpha });
      } else if (!this.recenterFiredInPinch && nowMs - this.pinchStartMs >= 1400) {
        // Hold Palm-Pinch 1.4s -> Hands-Free Recenter View
        this.recenterFiredInPinch = true;
        this.actions.recenter();
      }
    }
  }

  _onPinchEnd() {
    if (this.pinchMode === 'world') {
      this.actions.onWorldPinchEnd?.();
    } else if (this.pinchMode === 'grabPanel' && this.dragPanelEl) {
      this.actions.onPanelGrabEnd?.(this.dragPanelEl.dataset.panelId);
    }
    this.lastPinchUpMs = performance.now();
    this.pinching = false;
    this.pinchMode = 'none';
    this.dragPanelEl = null;
  }

  _clearHover() {
    if (this.hoverEl) {
      this.hoverEl.classList.remove('xr-hover');
      this.hoverEl = null;
    }
    this.dwellStartMs = 0;
    this.dwellFired = false;
  }

  _updateHoverOnly() {
    const el = isInteractive(document.elementFromPoint(this.cursorX, this.cursorY));
    if (el !== this.hoverEl) {
      this._clearHover();
      this.hoverEl = el;
      if (this.hoverEl) this.hoverEl.classList.add('xr-hover');
    }
  }

  _updateDwell(nowMs) {
    this._updateHoverOnly();
    if (!this.hoverEl) {
      this.dwellStartMs = 0;
      this.dwellFired = false;
      return;
    }
    if (!this.dwellStartMs) {
      this.dwellStartMs = nowMs;
      this.dwellFired = false;
    }
    if (!this.dwellFired && nowMs - this.dwellStartMs >= 500) {
      this.dwellFired = true;
      this.hoverEl.click();
    }
  }

  _renderCoastingOrVisuals(nowMs) {
    if (this.hasCursor && nowMs - this.lastValidHandMs <= 100) {
      this._drawCursorAndHud(nowMs);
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
    const x = this.cursorX;
    const y = this.cursorY;

    // Cursor Dot
    ctx.beginPath();
    ctx.arc(x, y, this.pinching ? 9 : 7, 0, Math.PI * 2);
    ctx.fillStyle = this.pinching ? '#5ee0ff' : 'rgba(94, 224, 255, 0.35)';
    ctx.fill();
    ctx.lineWidth = 2;
    ctx.strokeStyle = '#5ee0ff';
    ctx.stroke();

    // Point Dwell Ring (0.50s)
    if (this.hoverEl && this.dwellStartMs > 0 && !this.dwellFired) {
      const prog = Math.min(1, (nowMs - this.dwellStartMs) / 500);
      ctx.beginPath();
      ctx.arc(x, y, 20, -Math.PI / 2, -Math.PI / 2 + Math.PI * 2 * prog);
      ctx.strokeStyle = '#5ee0ff';
      ctx.lineWidth = 3.5;
      ctx.stroke();
    }

    // Hold Pinch Recenter Ring (1.4s)
    if (this.pinching && this.pinchMode === 'dimmer' && !this.recenterFiredInPinch && Math.abs(this.pinchStartY - y) <= 12) {
      const prog = Math.min(1, (nowMs - this.pinchStartMs) / 1400);
      if (prog > 0.15) {
        ctx.beginPath();
        ctx.arc(x, y, 26, -Math.PI / 2, -Math.PI / 2 + Math.PI * 2 * prog);
        ctx.strokeStyle = '#ffffff';
        ctx.lineWidth = 3;
        ctx.stroke();
      }
    }

    // Vertical Empty-Space Pinch Drag -> Sleek Circular Passthrough Dimmer Dial HUD
    if (this.pinching && this.pinchMode === 'dimmer' && Math.abs(this.pinchStartY - y) > 12) {
      const dx = x + 56;
      const dy = y;
      const pct = Math.round(cfg.passthroughAlpha * 100);
      ctx.beginPath();
      ctx.arc(dx, dy, 28, 0, Math.PI * 2);
      ctx.fillStyle = 'rgba(8, 12, 24, 0.86)';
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
