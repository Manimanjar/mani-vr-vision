import * as THREE from 'three';
import {
  cfg,
  presets,
  loadPresets,
  subscribe,
  updateCfg,
  applyLensPreset,
  applyWorld,
  resetAllSettings
} from './state.js';
import { XREngine } from './engine.js';
import { CinemaPlayer } from './cinema.js';
import { HandsController } from './hands.js';
import { VoiceAndCapture } from './voice.js';
import { PanelsManager } from './panels.js';
import { SandboxManager } from './sandbox.js';

const $ = (id) => document.getElementById(id);

function fmtTime(sec) {
  if (!Number.isFinite(sec) || sec < 0) return '00:00';
  const s = Math.floor(sec);
  const h = Math.floor(s / 3600);
  const m = Math.floor((s % 3600) / 60);
  const rem = s % 60;
  const mm = String(m).padStart(2, '0');
  const ss = String(rem).padStart(2, '0');
  return h > 0 ? `${h}:${mm}:${ss}` : `${mm}:${ss}`;
}

let toastTimer = 0;
function showToast(msg) {
  const el = $('toast-bar');
  el.textContent = msg;
  el.classList.remove('hidden');
  clearTimeout(toastTimer);
  toastTimer = setTimeout(() => el.classList.add('hidden'), 2400);
}

// Battery helper (event-driven)
let batteryPct = '--';
if (navigator.getBattery) {
  navigator.getBattery().then((bat) => {
    const read = () => {
      batteryPct = `${Math.round(bat.level * 100)}%`;
    };
    read();
    bat.addEventListener('levelchange', read);
  }).catch(() => {});
}

// 1. Engine
const engine = new XREngine({
  glCanvas: $('gl-canvas'),
  css3dStage: $('css3d-stage'),
  camVideo: $('cam'),
  comfortEl: $('eye-comfort-overlay'),
  vignetteEl: $('vignette-overlay')
});

// 2. Cinema
let pendingResumeSec = 0;
let seekingDrag = false;

const cinema = new CinemaPlayer({
  engine,
  videoEl: $('cinema-video'),
  onToast: showToast,
  onMediaLoaded: ({ duration, savedPos }) => {
    $('cinema-bar').classList.remove('hidden');
    $('c-time').textContent = `00:00 / ${fmtTime(duration)}`;
    if (savedPos > 10 && savedPos < duration - 10) {
      pendingResumeSec = savedPos;
      $('m-resume-text').textContent = `Resume from ${fmtTime(savedPos)}?`;
      $('m-resume-banner').classList.remove('hidden');
    } else {
      $('m-resume-banner').classList.add('hidden');
    }
  },
  onTimeUpdate: (cur, dur) => {
    if (!seekingDrag && dur > 0) {
      $('c-seek').value = Math.round((cur / dur) * 1000);
    }
    $('c-time').textContent = `${fmtTime(cur)} / ${fmtTime(dur)}`;
  },
  onPlayStateChange: (playing) => {
    $('c-play').textContent = playing ? 'Pause' : 'Play';
  },
  onSleepTrigger: () => {
    $('val-sleep').textContent = 'Done (AMOLED 0%)';
    $('sel-sleep').value = '0';
    showToast('Sleep timer triggered: paused & dimmed to 0%');
  }
});

// 3. Voice, Audio SFX, Capture & Tutorial
let panels;
let sandbox;

const voice = new VoiceAndCapture({
  engine,
  cinema,
  onToast: showToast,
  onCommand: (cmd) => handleCommand(cmd)
});

voice.onListenChange = (listening) => {
  $('btn-voice').classList.toggle('active', listening);
  $('btn-voice').textContent = listening ? 'Listening' : 'Mic';
};

// 4. Panels Manager (11 CSS3D AR Panels + 360/3D Photo Viewer)
let pendingMonoPanelId = null;
panels = new PanelsManager({
  engine,
  voice,
  onToast: showToast,
  onPromptMono: (panelId) => {
    pendingMonoPanelId = panelId;
    $('mono-prompt-modal').classList.remove('hidden');
  },
  onRequestCinema: () => $('file-video').click(),
  onOpenMenu: () => openSettingsTab('display')
});

$('mono-yes').onclick = async () => {
  $('mono-prompt-modal').classList.add('hidden');
  await engine.setSbsMode(false);
  if (pendingMonoPanelId) {
    panels.openPanel(pendingMonoPanelId);
    pendingMonoPanelId = null;
  }
};
$('mono-no').onclick = () => {
  pendingMonoPanelId = null;
  $('mono-prompt-modal').classList.add('hidden');
};

// 5. 3D Sandbox (5 Lit 3D Objects, Neon Air Drawing, 60s Balloon Pop)
sandbox = new SandboxManager({
  engine,
  voice,
  panelsMgr: panels,
  onToast: showToast
});

function openSettingsTab(tabName) {
  $('menu-panel').classList.remove('hidden');
  document.querySelectorAll('.tab-btn').forEach((b) => b.classList.toggle('active', b.dataset.tab === tabName));
  document.querySelectorAll('.tab-pane').forEach((p) => p.classList.toggle('active', p.dataset.pane === tabName));
}

function handleCommand(cmd) {
  if (cmd === 'play') cinema.play();
  else if (cmd === 'pause') cinema.pause();
  else if (cmd === 'forward') cinema.seekBy(10);
  else if (cmd === 'back') cinema.seekBy(-10);
  else if (cmd === 'recenter') actions.recenter();
  else if (cmd === 'lying down') actions.lyingDown();
  else if (cmd === 'theater') actions.toggleTheater();
  else if (cmd === 'peek') actions.quickPeek();
  else if (cmd === 'room') applyWorld('room');
  else if (cmd === 'cinema') applyWorld('cinema');
  else if (cmd === 'space') applyWorld('space');
  else if (cmd === 'black') applyWorld('amoled');
  else if (cmd === 'vr mode') actions.toggleSbs();
  else if (cmd === 'draw') sandbox.setDrawMode(true);
  else if (cmd === 'game') sandbox.startBalloonGame();
  else if (cmd === 'menu') $('menu-panel').classList.remove('hidden');
  else if (['youtube', 'browser', 'spotify', 'markets', 'keyboard', 'weather', 'clock', 'photos'].includes(cmd)) {
    panels.openPanel(cmd);
  } else if (cmd === 'notes') {
    panels.spawnStickyNote();
  }
  showToast(`Voice: ${cmd}`);
}

const RADIAL_PAGES = {
  1: [
    { action: 'cinema', label: 'Cinema', icon: '▶' },
    { action: 'youtube', label: 'YouTube', icon: '▷' },
    { action: 'browser', label: 'Browser', icon: '⊕' },
    { action: 'worlds', label: 'Worlds', icon: '✦' },
    { action: 'draw', label: 'Air Draw', icon: '✎' },
    { action: 'objects', label: '3D Objects', icon: '❖' },
    { action: 'menu', label: 'Settings', icon: '⚙' },
    { action: 'page2', label: 'More ▸', icon: '•••' }
  ],
  2: [
    { action: 'keyboard', label: 'Keyboard', icon: '⌨' },
    { action: 'weather', label: 'Weather', icon: '☁' },
    { action: 'clock', label: 'Clock', icon: '◷' },
    { action: 'photos', label: 'Photos', icon: '▣' },
    { action: 'notes', label: 'Sticky Notes', icon: '▤' },
    { action: 'utility', label: 'Calc/Timer', icon: '±' },
    { action: 'game', label: 'Pop Game', icon: '◎' },
    { action: 'snapshot', label: 'Snapshot', icon: '◉' }
  ]
};

let ringLastHoverMs = 0;

function updateRadialSector(orbEl) {
  const sector = $('radial-sector');
  if (!sector) return;
  const angStr = orbEl?.dataset?.angle;
  if (angStr === undefined) {
    sector.classList.add('hidden');
    return;
  }
  const rad = (parseFloat(angStr) * Math.PI) / 180;
  const half = (20 * Math.PI) / 180;
  const rIn = 34;
  const rOut = 132;
  const a1 = rad - half;
  const a2 = rad + half;
  const x1 = 160 + Math.cos(a1) * rIn;
  const y1 = 160 + Math.sin(a1) * rIn;
  const x2 = 160 + Math.cos(a1) * rOut;
  const y2 = 160 + Math.sin(a1) * rOut;
  const x3 = 160 + Math.cos(a2) * rOut;
  const y3 = 160 + Math.sin(a2) * rOut;
  const x4 = 160 + Math.cos(a2) * rIn;
  const y4 = 160 + Math.sin(a2) * rIn;
  sector.setAttribute(
    'd',
    `M ${x1.toFixed(1)} ${y1.toFixed(1)} L ${x2.toFixed(1)} ${y2.toFixed(1)} A ${rOut} ${rOut} 0 0 1 ${x3.toFixed(1)} ${y3.toFixed(1)} L ${x4.toFixed(1)} ${y4.toFixed(1)} A ${rIn} ${rIn} 0 0 0 ${x1.toFixed(1)} ${y1.toFixed(1)} Z`
  );
  sector.classList.remove('hidden');
}

function handleRadialAction(act) {
  ringLastHoverMs = performance.now();
  if (act === 'page2') {
    renderRadialPage(2);
    return;
  }
  if (act === 'page1') {
    renderRadialPage(1);
    return;
  }
  $('radial-ring').classList.add('hidden');
  updateRadialSector(null);
  if (act === 'close') return;
  if (act === 'cinema') {
    if (cinema.hasMedia) cinema.togglePlayPause();
    else $('file-video').click();
  } else if (act === 'notes') panels.spawnStickyNote();
  else if (act === 'draw') sandbox.setDrawMode(true);
  else if (act === 'objects') $('objects-bar').classList.toggle('hidden');
  else if (act === 'game') sandbox.startBalloonGame();
  else if (act === 'worlds') openSettingsTab('display');
  else if (act === 'theater') actions.toggleTheater();
  else if (act === 'peek') actions.quickPeek();
  else if (act === 'snapshot') voice.requestSnapshot(panels);
  else if (act === 'record') voice.toggleRecording();
  else if (act === 'menu') $('menu-panel').classList.remove('hidden');
  else panels.openPanel(act);
}

function renderRadialPage(page) {
  const ring = $('radial-ring');
  const orbs = $('radial-orbs');
  ring.dataset.page = String(page);
  $('ring-back-pill').classList.toggle('hidden', page === 1);
  orbs.innerHTML = '';
  const items = RADIAL_PAGES[page] || RADIAL_PAGES[1];
  items.forEach((item, idx) => {
    const angle = -90 + idx * 45;
    const btn = document.createElement('button');
    btn.className = 'radial-orb';
    btn.dataset.action = item.action;
    btn.dataset.angle = String(angle);
    btn.style.setProperty('--a', `${angle}deg`);
    btn.setAttribute('data-xr-click', '');
    btn.innerHTML = `<span class="orb-icon">${item.icon}</span><span class="orb-label">${item.label}</span>`;
    btn.onclick = () => handleRadialAction(item.action);
    btn.addEventListener('pointerenter', () => {
      ringLastHoverMs = performance.now();
      updateRadialSector(btn);
    });
    orbs.appendChild(btn);
  });
  updateRadialSector(null);
}

const actions = {
  recenter: () => {
    engine.recenterYaw();
    showToast('View Recentered');
  },
  lyingDown: () => {
    if (engine.lyingDown) {
      engine.resetHorizon();
      showToast('Normal Horizon Restored');
    } else {
      engine.recenterLyingDown();
      showToast('Lying-Down Ceiling Mode Active');
    }
  },
  toggleSbs: async () => {
    await engine.setSbsMode(!cfg.sbsMode);
    showToast(cfg.sbsMode ? 'VR Stereo SBS Enabled' : 'Mono AR Mode');
  },
  toggleTheater: () => {
    const next = !cfg.theaterMode;
    updateCfg({
      theaterMode: next,
      world: next ? 'cinema' : cfg.world,
      passthroughAlpha: next ? 0.0 : cfg.passthroughAlpha
    });
    showToast(next ? 'Theater Mode On' : 'Theater Mode Off');
  },
  quickPeek: () => {
    engine.triggerQuickPeek(5000);
    showToast('5s Quick Peek');
  },
  toggleMenu: () => {
    $('menu-panel').classList.toggle('hidden');
  },
  toggleVoice: () => voice.toggleVoice(null),
  openRadialMenu: (x, y) => {
    const ring = $('radial-ring');
    const padX = Math.min(Math.max(175, x), Math.max(175, window.innerWidth - 175));
    const padY = Math.min(Math.max(210, y), Math.max(210, window.innerHeight - 185));
    ring.style.left = `${padX}px`;
    ring.style.top = `${padY}px`;
    renderRadialPage(1);
    ring.classList.remove('hidden');
    ringLastHoverMs = performance.now();
  },
  onRadialHover: (orbEl, inRing) => {
    updateRadialSector(orbEl);
    if (inRing) ringLastHoverMs = performance.now();
  },
  closeMenus: () => {
    $('radial-ring').classList.add('hidden');
    updateRadialSector(null);
    $('menu-panel').classList.add('hidden');
  },
  onSleepChange: (sleeping) => {
    $('btn-wake-hands').classList.toggle('hidden', !sleeping);
  },
  panelAt: (x, y) => panels.panelAt(x, y),
  onPanelFocus: (id) => {
    panels.focusedPanelId = id;
  },
  onDoublePinch: (panelEl) => panels.onDoublePinch(panelEl),
  onPanelGrabStart: (id, x, y) => panels.onPanelGrabStart(id, x, y),
  onPanelGrabMove: (id, x, y) => panels.onPanelGrabMove(id, x, y),
  onPanelGrabEnd: (id) => panels.onPanelGrabEnd(id),
  onPanelResizeStart: (id, x, y) => panels.onPanelResizeStart(id, x, y),
  onPanelResizeMove: (id, x, y) => panels.onPanelResizeMove(id, x, y),
  onPanelResizeEnd: (id) => panels.onPanelResizeEnd(id),
  onFingertipMove: (nx, ny) => sandbox.onFingertipMove(nx, ny),
  onWorldPinchStart: (nx, ny, palmSize, cx, cy) => sandbox.onPinchStart(nx, ny, palmSize, cx, cy),
  onWorldPinchMove: (nx, ny, palmSize, cx, cy) => sandbox.onPinchMove(nx, ny, palmSize, cx, cy),
  onWorldPinchEnd: () => sandbox.onPinchEnd(),
  onTwoHandScaleStart: (x0, y0, x1, y1) => {
    sandbox.onTwoHandScaleStart();
    return panels.onTwoHandScaleStart(x0, y0, x1, y1);
  },
  onTwoHandScale: (factor) => {
    if (panels._twoHandTargetId) return panels.onTwoHandScale(factor);
    return sandbox.onTwoHandScale(factor);
  },
  onTwoHandScaleEnd: () => panels.onTwoHandScaleEnd()
};

// 6. Hands Controller
const hands = new HandsController({
  camVideo: $('cam'),
  handCanvas: $('hand-canvas'),
  gazeLayer: $('gaze-layer'),
  engine,
  cinema,
  actions
});

engine.onBeforeEyeRender = (eye) => {
  cinema.setEye(eye);
  panels.setPhotoEye(eye);
};
engine.onFrameCallback = (nowMs) => {
  cinema.update(nowMs);
  sandbox.update(nowMs);
  panels.update(nowMs);
  hands.update(nowMs);
  const ring = $('radial-ring');
  if (!ring.classList.contains('hidden') && nowMs - ringLastHoverMs > 6000) {
    ring.classList.add('hidden');
    updateRadialSector(null);
  }
};
engine.onAfterRender = () => {
  voice.captureIfPending();
};

// Diagnostic chip updated at 1Hz
setInterval(() => {
  const d = new Date();
  const hh = String(d.getHours()).padStart(2, '0');
  const mm = String(d.getMinutes()).padStart(2, '0');
  const modeStr = cfg.sbsMode ? 'SBS' : 'Mono';
  const handStr = hands.sleeping ? 'Sleep' : `${hands.mlFps}fps`;
  $('diag-text').textContent = `Hands: ${handStr} | ${modeStr} | ${batteryPct} | ${hh}:${mm}`;
}, 1000);

// Render dynamic preset UI (Worlds & Lens Presets)
function renderDynamicLists() {
  $('menu-version').textContent = `v${presets.appVersion} WebXR`;

  const wGrid = $('worlds-grid');
  wGrid.innerHTML = '';
  for (const w of presets.worlds) {
    const btn = document.createElement('button');
    btn.className = `card-tile${cfg.world === w.id ? ' active' : ''}`;
    btn.dataset.world = w.id;
    btn.setAttribute('data-xr-click', '');
    btn.innerHTML = `<strong>${w.name}</strong><span>${w.desc}</span>`;
    btn.addEventListener('click', () => applyWorld(w.id));
    wGrid.appendChild(btn);
  }

  const lRow = $('lens-preset-row');
  lRow.innerHTML = '';
  for (const p of Object.values(presets.lensPresets)) {
    const btn = document.createElement('button');
    btn.className = `hud-btn${cfg.lensPreset === p.id ? ' active' : ''}`;
    btn.textContent = p.label;
    btn.setAttribute('data-xr-click', '');
    btn.addEventListener('click', () => applyLensPreset(p.id));
    lRow.appendChild(btn);
  }
}

function syncUiFromCfg() {
  $('btn-sbs').classList.toggle('active', cfg.sbsMode);
  $('btn-sbs').textContent = cfg.sbsMode ? 'Exit VR' : 'VR SBS';
  document.body.classList.toggle('theater-active', cfg.theaterMode);
  $('btn-theater-exit').classList.toggle('hidden', !cfg.theaterMode);
  $('btn-lying').classList.toggle('active', engine.lyingDown);

  $('sel-projection').value = cfg.projection;
  $('sel-aspect').value = cfg.aspect;
  $('chk-eyeswap').checked = cfg.eyeSwap;
  $('chk-force2d').checked = cfg.force2D;

  $('rng-distance').value = cfg.distance;
  $('val-distance').textContent = `${cfg.distance.toFixed(1)}m`;
  $('rng-size').value = cfg.screenSize;
  $('val-size').textContent = `${cfg.screenSize.toFixed(2)}x`;
  $('rng-curve').value = cfg.curve;
  $('val-curve').textContent = `${Math.round(cfg.curve * 100)}%`;

  $('rng-contrast').value = cfg.contrast;
  $('val-contrast').textContent = cfg.contrast.toFixed(2);
  $('rng-saturation').value = cfg.saturation;
  $('val-saturation').textContent = cfg.saturation.toFixed(2);
  $('rng-gamma').value = cfg.gamma;
  $('val-gamma').textContent = cfg.gamma.toFixed(2);

  $('rng-passthrough').value = cfg.passthroughAlpha;
  $('val-passthrough').textContent = `${Math.round(cfg.passthroughAlpha * 100)}%`;

  $('rng-ipd').value = cfg.ipd;
  $('val-ipd').textContent = `${Math.round(cfg.ipd * 1000)} mm`;
  $('rng-vrscale').value = cfg.vrScale;
  $('val-vrscale').textContent = cfg.vrScale.toFixed(2);
  $('rng-fov').value = cfg.fov;
  $('val-fov').textContent = `${cfg.fov}°`;
  $('rng-vignette').value = cfg.vignette;
  $('val-vignette').textContent = `${Math.round(cfg.vignette * 100)}%`;

  $('sel-eq').value = cfg.eqPreset;
  $('rng-volboost').value = cfg.volumeBoost;
  $('val-volboost').textContent = `${Math.round(cfg.volumeBoost * 100)}%`;
  $('rng-bass').value = cfg.bassBoost;
  $('val-bass').textContent = `${cfg.bassBoost} dB`;
  $('rng-bt').value = cfg.btLatencyMs;
  $('val-bt').textContent = `${cfg.btLatencyMs} ms`;

  $('rng-subsize').value = cfg.subFontSize;
  $('val-subsize').textContent = `${cfg.subFontSize}px`;
  $('rng-suby').value = cfg.subOffsetY;
  $('val-suby').textContent = cfg.subOffsetY.toFixed(2);
  $('rng-subbg').value = cfg.subBoxOpacity;
  $('val-subbg').textContent = `${Math.round(cfg.subBoxOpacity * 100)}%`;
  $('rng-subsync').value = cfg.subSyncSec;
  $('val-subsync').textContent = `${cfg.subSyncSec.toFixed(1)}s`;

  $('chk-hands').checked = cfg.handTracking;
  $('chk-twohands').checked = cfg.numHands === 2;
  $('chk-skeleton').checked = cfg.showSkeleton;
  $('chk-swaphands').checked = cfg.swapHands;
  $('chk-micro').checked = cfg.microgestures;
  $('chk-autosleep').checked = cfg.autoSleepHands;
  $('chk-gazedwell').checked = cfg.gazeDwell;

  $('chk-keepdraw').checked = cfg.keepDrawings;
  $('d-keep').textContent = `Keep: ${cfg.keepDrawings ? 'On' : 'Off'}`;
  $('d-keep').classList.toggle('active', cfg.keepDrawings);
  $('w-layout-free').classList.toggle('active', cfg.workspaceLayout === 'free');
  $('w-layout-car').classList.toggle('active', cfg.workspaceLayout === 'carousel');

  $('rng-warmth').value = cfg.warmth;
  $('val-warmth').textContent = `${Math.round(cfg.warmth * 100)}%`;
  $('rng-brightness').value = cfg.brightness;
  $('val-brightness').textContent = `${Math.round(cfg.brightness * 100)}%`;

  document.querySelectorAll('#speed-pills .pill-btn').forEach((b) => {
    b.classList.toggle('active', parseFloat(b.dataset.speed) === cfg.playbackRate);
  });
  renderDynamicLists();
}

subscribe((_cfg, changed) => {
  if (changed.includes('presets')) renderDynamicLists();
  engine.syncConfig();
  if (changed.some((k) => ['projection', 'aspect', 'distance', 'screenSize', 'curve', 'subOffsetY'].includes(k))) {
    cinema.rebuildGeometry();
  } else {
    cinema.syncUniforms();
  }
  if (changed.some((k) => ['eqPreset', 'bassBoost', 'volumeBoost'].includes(k))) {
    cinema.syncAudioConfig();
  }
  if (changed.includes('numHands')) {
    hands.setNumHands(cfg.numHands);
  }
  syncUiFromCfg();
});

// Tap on empty 3D viewport: wake sleeping hands or toggle Play/Pause on cinema screen
const _tapRay = new THREE.Raycaster();
const _tapNdc = new THREE.Vector2();
let downX = 0;
let downY = 0;
const isViewportBackground = (el) =>
  !el?.closest?.(
    'button, a, input, select, textarea, .xr-panel, #menu-panel, #radial-ring, #hud-bottom, #hud-top-right, #cinema-bar, #draw-bar, #objects-bar, #game-bar, #start-overlay, .modal-backdrop, #flat-panel-stage'
  );
window.addEventListener('pointerdown', (e) => {
  hands.wakeHands();
  if (!isViewportBackground(e.target)) {
    downX = -9999;
    return;
  }
  downX = e.clientX;
  downY = e.clientY;
});
window.addEventListener('pointerup', (e) => {
  if (downX === -9999) return;
  if (Math.hypot(e.clientX - downX, e.clientY - downY) > 10) return;
  if (!isViewportBackground(e.target)) return;
  _tapNdc.x = (e.clientX / Math.max(1, window.innerWidth)) * 2 - 1;
  _tapNdc.y = -(e.clientY / Math.max(1, window.innerHeight)) * 2 + 1;
  _tapRay.setFromCamera(_tapNdc, engine.camera);
  if (cinema.hitTestCinema(_tapRay)) {
    cinema.togglePlayPause();
  }
});

// HUD & Menu Buttons
$('btn-menu').onclick = actions.toggleMenu;
$('btn-close-menu').onclick = () => $('menu-panel').classList.add('hidden');
$('btn-apps').onclick = () => {
  const ring = $('radial-ring');
  if (ring.classList.contains('hidden')) {
    actions.openRadialMenu(window.innerWidth * 0.5, window.innerHeight * 0.5);
  } else {
    ring.classList.add('hidden');
  }
};
$('btn-sbs').onclick = actions.toggleSbs;
$('m-toggle-sbs').onclick = actions.toggleSbs;
$('btn-peek').onclick = actions.quickPeek;
$('m-quick-peek').onclick = actions.quickPeek;
$('btn-recenter').onclick = actions.recenter;
$('m-recenter').onclick = actions.recenter;
$('btn-lying').onclick = actions.lyingDown;
$('m-lying').onclick = actions.lyingDown;
$('m-reset-horizon').onclick = () => { engine.resetHorizon(); showToast('Horizon Reset'); };
$('btn-theater-exit').onclick = actions.toggleTheater;
$('c-theater').onclick = actions.toggleTheater;
$('m-toggle-theater').onclick = actions.toggleTheater;
$('btn-wake-hands').onclick = () => hands.wakeHands();
$('btn-voice').onclick = actions.toggleVoice;

// Precision 2-Page Radial Ring Static Controls (Center Close & Quick Pills)
document.querySelectorAll('#radial-ring .radial-pill, #radial-ring .radial-center-close').forEach((btn) => {
  btn.onclick = () => handleRadialAction(btn.dataset.action);
  btn.addEventListener('pointerenter', () => {
    ringLastHoverMs = performance.now();
    updateRadialSector(null);
  });
});
$('radial-ring').addEventListener('pointermove', () => {
  ringLastHoverMs = performance.now();
});

// Settings Tabs
document.querySelectorAll('.tab-btn').forEach((btn) => {
  btn.onclick = () => openSettingsTab(btn.dataset.tab);
});

// File Loaders
const openVideoPicker = () => $('file-video').click();
const openSubPicker = () => $('file-sub').click();
$('btn-load-movie').onclick = openVideoPicker;
$('m-open-file').onclick = openVideoPicker;
$('m-open-sub').onclick = openSubPicker;
$('m-load-sub-2').onclick = openSubPicker;
$('m-open-photos').onclick = () => {
  $('menu-panel').classList.add('hidden');
  panels.openPanel('photos');
};
$('m-clear-sub').onclick = () => { cinema.clearSubtitles(); showToast('Subtitles Cleared'); };

$('file-video').onchange = (e) => {
  const file = e.target.files?.[0];
  if (file) {
    cinema.loadLocalFile(file);
    $('menu-panel').classList.add('hidden');
  }
  e.target.value = '';
};

$('file-sub').onchange = async (e) => {
  const file = e.target.files?.[0];
  if (file) {
    const text = await file.text();
    cinema.loadSubtitlesText(text, file.name);
  }
  e.target.value = '';
};

$('m-load-url').onclick = () => {
  const url = $('m-stream-url').value;
  if (url) {
    cinema.loadStreamUrl(url);
    $('menu-panel').classList.add('hidden');
  }
};

$('m-resume-yes').onclick = () => {
  if (pendingResumeSec > 0) cinema.video.currentTime = pendingResumeSec;
  $('m-resume-banner').classList.add('hidden');
};
$('m-resume-no').onclick = () => $('m-resume-banner').classList.add('hidden');

// Cinema Transport Bar
$('c-play').onclick = () => cinema.togglePlayPause();
$('c-back').onclick = () => cinema.seekBy(-10);
$('c-fwd').onclick = () => cinema.seekBy(10);
$('c-seek').onpointerdown = () => { seekingDrag = true; };
$('c-seek').onpointerup = () => { seekingDrag = false; };
$('c-seek').oninput = (e) => cinema.seekToFraction(parseFloat(e.target.value) / 1000);

// Cinema & Optics Bindings
$('sel-projection').onchange = (e) => updateCfg({ projection: e.target.value });
$('sel-aspect').onchange = (e) => updateCfg({ aspect: e.target.value });
$('chk-eyeswap').onchange = (e) => updateCfg({ eyeSwap: e.target.checked });
$('chk-force2d').onchange = (e) => updateCfg({ force2D: e.target.checked });
document.querySelectorAll('#speed-pills .pill-btn').forEach((btn) => {
  btn.onclick = () => updateCfg({ playbackRate: parseFloat(btn.dataset.speed) });
});

const bindSlider = (id, key, parseFn = parseFloat) => {
  $(id).addEventListener('input', (e) => updateCfg({ [key]: parseFn(e.target.value) }));
};
bindSlider('rng-distance', 'distance');
bindSlider('rng-size', 'screenSize');
bindSlider('rng-curve', 'curve');
bindSlider('rng-contrast', 'contrast');
bindSlider('rng-saturation', 'saturation');
bindSlider('rng-gamma', 'gamma');
bindSlider('rng-passthrough', 'passthroughAlpha');
bindSlider('rng-ipd', 'ipd');
bindSlider('rng-vrscale', 'vrScale');
bindSlider('rng-fov', 'fov');
bindSlider('rng-vignette', 'vignette');
$('rng-ipd').addEventListener('input', () => updateCfg({ lensPreset: 'CUSTOM' }));
$('rng-vrscale').addEventListener('input', () => updateCfg({ lensPreset: 'CUSTOM' }));
$('rng-fov').addEventListener('input', () => updateCfg({ lensPreset: 'CUSTOM' }));

function refreshAbLabel() {
  const a = cinema.loopA;
  const b = cinema.loopB;
  if (a === null && b === null) $('val-ab').textContent = 'A-B Loop: Inactive';
  else if (b === null) $('val-ab').textContent = `A=${fmtTime(a)} (Set B)`;
  else $('val-ab').textContent = `${fmtTime(a)} -> ${fmtTime(b)}`;
}
$('btn-ab-a').onclick = () => { cinema.setLoopPoint('A'); refreshAbLabel(); };
$('btn-ab-b').onclick = () => { cinema.setLoopPoint('B'); refreshAbLabel(); };
$('btn-ab-clear').onclick = () => { cinema.setLoopPoint('clear'); refreshAbLabel(); };
$('sel-sleep').onchange = (e) => {
  const val = e.target.value;
  cinema.setSleepTimer(val);
  $('val-sleep').textContent = val === '0' ? 'Off' : val === 'end' ? 'End of Video' : `${val} min`;
};

// Audio & Subtitles
$('sel-eq').onchange = (e) => updateCfg({ eqPreset: e.target.value });
bindSlider('rng-volboost', 'volumeBoost');
bindSlider('rng-bass', 'bassBoost');
bindSlider('rng-bt', 'btLatencyMs', (v) => parseInt(v, 10));
bindSlider('rng-subsize', 'subFontSize', (v) => parseInt(v, 10));
bindSlider('rng-suby', 'subOffsetY');
bindSlider('rng-subbg', 'subBoxOpacity');
bindSlider('rng-subsync', 'subSyncSec');

// Hands & Input Tab
$('chk-hands').onchange = (e) => updateCfg({ handTracking: e.target.checked });
$('chk-twohands').onchange = (e) => updateCfg({ numHands: e.target.checked ? 2 : 1 });
$('chk-skeleton').onchange = (e) => updateCfg({ showSkeleton: e.target.checked });
$('chk-swaphands').onchange = (e) => updateCfg({ swapHands: e.target.checked });
$('chk-micro').onchange = (e) => updateCfg({ microgestures: e.target.checked });
$('chk-autosleep').onchange = (e) => updateCfg({ autoSleepHands: e.target.checked });
$('chk-gazedwell').onchange = (e) => updateCfg({ gazeDwell: e.target.checked });
bindSlider('rng-warmth', 'warmth');
bindSlider('rng-brightness', 'brightness');

$('m-voice-mic').onclick = actions.toggleVoice;
$('m-sound-test').onclick = () => voice.playSoundTest();
$('m-open-guide').onclick = () => {
  $('menu-panel').classList.add('hidden');
  panels.openPanel('guide');
};
$('m-launch-tut').onclick = () => {
  $('menu-panel').classList.add('hidden');
  voice.launchTutorial(() => actions.openRadialMenu(window.innerWidth * 0.5, window.innerHeight * 0.5));
};

// Workspace & Capture Tab + Floating Sandbox Bars
$('w-layout-free').onclick = () => {
  updateCfg({ workspaceLayout: 'free' });
  showToast('Free-Float Layout');
};
$('w-layout-car').onclick = () => {
  updateCfg({ workspaceLayout: 'carousel' });
  panels._reflowCarousel();
  showToast('Carousel Auto-Snap');
};
$('w-bring-all').onclick = () => panels.bringAllHere();
$('w-reset-layout').onclick = () => panels.resetLayout();
$('w-add-note').onclick = () => {
  $('menu-panel').classList.add('hidden');
  panels.spawnStickyNote();
};
document.querySelectorAll('.w-open').forEach((b) => {
  b.onclick = () => {
    $('menu-panel').classList.add('hidden');
    panels.openPanel(b.dataset.panel);
  };
});

document.querySelectorAll('.obj-spawn').forEach((b) => {
  b.onclick = () => sandbox.spawnObject(b.dataset.obj);
});
$('w-clear-obj').onclick = () => sandbox.clearObjects();
$('o-clear').onclick = () => sandbox.clearObjects();
$('o-done').onclick = () => $('objects-bar').classList.add('hidden');

$('w-open-draw').onclick = () => {
  $('menu-panel').classList.add('hidden');
  sandbox.setDrawMode(true);
};
$('w-clear-draw').onclick = () => sandbox.clearDrawings();
$('chk-keepdraw').onchange = (e) => updateCfg({ keepDrawings: e.target.checked });

document.querySelectorAll('#draw-bar .swatch').forEach((sw) => {
  sw.onclick = () => {
    document.querySelectorAll('#draw-bar .swatch').forEach((s) => s.classList.toggle('active', s === sw));
    sandbox.setDrawColor(sw.dataset.col);
  };
});
$('d-mode').onclick = (e) => {
  const next = !sandbox.drawLineMode;
  sandbox.setDrawLineMode(next);
  e.currentTarget.textContent = `Mode: ${next ? 'Line' : 'Free'}`;
};
$('d-undo').onclick = () => sandbox.undoStroke();
$('d-clear').onclick = () => sandbox.clearDrawings();
$('d-keep').onclick = () => updateCfg({ keepDrawings: !cfg.keepDrawings });
$('d-done').onclick = () => sandbox.setDrawMode(false);

$('w-pop-game').onclick = () => {
  $('menu-panel').classList.add('hidden');
  sandbox.startBalloonGame();
};
$('g-stop').onclick = () => sandbox.stopBalloonGame(true);

$('w-snapshot').onclick = () => {
  $('menu-panel').classList.add('hidden');
  requestAnimationFrame(() => voice.requestSnapshot(panels));
};
$('snap-close').onclick = () => $('snapshot-modal').classList.add('hidden');
$('w-record').onclick = () => {
  $('menu-panel').classList.add('hidden');
  voice.toggleRecording();
};
$('w-reset-all').onclick = () => {
  sandbox.clearObjects();
  sandbox.clearDrawings();
  resetAllSettings();
  showToast('All settings reset to default');
};

// Launch Sequence
async function launchXR(openMoviePicker = false) {
  $('start-overlay').classList.add('hidden');
  cinema.ensureAudioContext();
  await engine.requestGyroPermission();
  const camOk = await engine.startCamera();
  if (!camOk) {
    showToast('Camera unavailable: running in 3D Worlds mode');
    if (cfg.world === 'room') applyWorld('cinema');
  }
  engine.recenterYaw();
  engine.start();
  if (camOk && cfg.handTracking) {
    hands.init();
  }
  if (openMoviePicker) {
    openVideoPicker();
  } else if (!cfg.tutorialDone) {
    voice.launchTutorial(() => actions.openRadialMenu(window.innerWidth * 0.5, window.innerHeight * 0.5));
  }
}

$('btn-start-xr').onclick = () => launchXR(false);
$('btn-start-movie').onclick = () => launchXR(true);

// Boot
await loadPresets();
renderDynamicLists();
syncUiFromCfg();
engine.start();
