import * as THREE from 'three';
import {
  cfg,
  presets,
  loadPresets,
  subscribe,
  updateCfg,
  applyLensPreset,
  applyWorld
} from './state.js';
import { XREngine } from './engine.js';
import { CinemaPlayer } from './cinema.js';
import { HandsController } from './hands.js';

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

// Battery helper (throttled / event-driven)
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

// Engine + Cinema + Hands
const engine = new XREngine({
  glCanvas: $('gl-canvas'),
  css3dStage: $('css3d-stage'),
  camVideo: $('cam'),
  comfortEl: $('eye-comfort-overlay'),
  vignetteEl: $('vignette-overlay')
});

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
  openRadialMenu: (x, y) => {
    const ring = $('radial-ring');
    const padX = Math.max(120, Math.min(window.innerWidth - 120, x));
    const padY = Math.max(120, Math.min(window.innerHeight - 120, y));
    ring.style.left = `${padX}px`;
    ring.style.top = `${padY}px`;
    ring.classList.remove('hidden');
  },
  closeMenus: () => {
    $('radial-ring').classList.add('hidden');
    $('menu-panel').classList.add('hidden');
  },
  onSleepChange: (sleeping) => {
    $('btn-wake-hands').classList.toggle('hidden', !sleeping);
  }
};

const hands = new HandsController({
  camVideo: $('cam'),
  handCanvas: $('hand-canvas'),
  gazeLayer: $('gaze-layer'),
  engine,
  cinema,
  actions
});

engine.onBeforeEyeRender = (eye) => cinema.setEye(eye);
engine.onFrameCallback = (nowMs) => {
  cinema.update(nowMs);
  hands.update(nowMs);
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

// Render dynamic preset UI (Worlds, Lens Presets, Bookmarks)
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

  const bGrid = $('bookmarks-grid');
  bGrid.innerHTML = '';
  for (const b of presets.bookmarks) {
    const btn = document.createElement('button');
    btn.className = 'card-tile';
    btn.setAttribute('data-xr-click', '');
    btn.innerHTML = `<strong>[${b.icon}] ${b.name}</strong><span>${b.url.replace('https://', '')}</span>`;
    btn.addEventListener('click', () => {
      $('b-url').value = b.url;
      if (cfg.sbsMode) {
        showToast('Switch to Mono AR for spatial browser card');
      } else {
        engine.openArWebCard(b.url, b.name);
        $('menu-panel').classList.add('hidden');
      }
    });
    bGrid.appendChild(btn);
  }
}

// Sync UI values from cfg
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
  $('chk-micro').checked = cfg.microgestures;
  $('chk-autosleep').checked = cfg.autoSleepHands;
  $('chk-gazedwell').checked = cfg.gazeDwell;

  $('rng-warmth').value = cfg.warmth;
  $('val-warmth').textContent = `${Math.round(cfg.warmth * 100)}%`;
  $('rng-brightness').value = cfg.brightness;
  $('val-brightness').textContent = `${Math.round(cfg.brightness * 100)}%`;

  document.querySelectorAll('#speed-pills .pill-btn').forEach((b) => {
    b.classList.toggle('active', parseFloat(b.dataset.speed) === cfg.playbackRate);
  });
  document.querySelectorAll('#worlds-grid .card-tile').forEach((t) => {
    t.classList.toggle('active', t.dataset.world === cfg.world);
  });
  renderDynamicLists();
}

subscribe((_cfg, changed) => {
  if (changed.includes('presets')) {
    renderDynamicLists();
  }
  engine.syncConfig();
  if (
    changed.some((k) =>
      ['projection', 'aspect', 'distance', 'screenSize', 'curve', 'subOffsetY'].includes(k)
    )
  ) {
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

// Tap on 3D canvas: wake sleeping hands or toggle Play/Pause if tapping cinema surface
const _tapRay = new THREE.Raycaster();
const _tapNdc = new THREE.Vector2();
let downX = 0;
let downY = 0;
$('gl-canvas').addEventListener('pointerdown', (e) => {
  downX = e.clientX;
  downY = e.clientY;
  hands.wakeHands();
});
$('gl-canvas').addEventListener('pointerup', (e) => {
  if (Math.hypot(e.clientX - downX, e.clientY - downY) > 10) return;
  _tapNdc.x = (e.clientX / Math.max(1, window.innerWidth)) * 2 - 1;
  _tapNdc.y = -(e.clientY / Math.max(1, window.innerHeight)) * 2 + 1;
  _tapRay.setFromCamera(_tapNdc, engine.camera);
  if (cinema.hitTestCinema(_tapRay)) {
    cinema.togglePlayPause();
  }
});

// Wire HUD & Menu buttons
$('btn-menu').addEventListener('click', actions.toggleMenu);
$('btn-close-menu').addEventListener('click', () => $('menu-panel').classList.add('hidden'));
$('btn-sbs').addEventListener('click', actions.toggleSbs);
$('m-toggle-sbs').addEventListener('click', actions.toggleSbs);
$('btn-peek').addEventListener('click', actions.quickPeek);
$('m-quick-peek').addEventListener('click', actions.quickPeek);
$('btn-recenter').addEventListener('click', actions.recenter);
$('m-recenter').addEventListener('click', actions.recenter);
$('btn-lying').addEventListener('click', actions.lyingDown);
$('m-lying').addEventListener('click', actions.lyingDown);
$('m-reset-horizon').addEventListener('click', () => {
  engine.resetHorizon();
  showToast('Horizon Reset');
});
$('btn-theater-exit').addEventListener('click', actions.toggleTheater);
$('c-theater').addEventListener('click', actions.toggleTheater);
$('m-toggle-theater').addEventListener('click', actions.toggleTheater);
$('btn-wake-hands').addEventListener('click', () => hands.wakeHands());

// Radial menu clicks
document.querySelectorAll('#radial-ring .radial-item').forEach((btn) => {
  btn.addEventListener('click', () => {
    const act = btn.dataset.action;
    $('radial-ring').classList.add('hidden');
    if (act === 'playpause') cinema.togglePlayPause();
    else if (act === 'theater') actions.toggleTheater();
    else if (act === 'peek') actions.quickPeek();
    else if (act === 'sbs') actions.toggleSbs();
    else if (act === 'recenter') actions.recenter();
    else if (act === 'menu') $('menu-panel').classList.remove('hidden');
  });
});

// Tabs
document.querySelectorAll('.tab-btn').forEach((btn) => {
  btn.addEventListener('click', () => {
    const tab = btn.dataset.tab;
    document.querySelectorAll('.tab-btn').forEach((b) => b.classList.toggle('active', b === btn));
    document.querySelectorAll('.tab-pane').forEach((p) => p.classList.toggle('active', p.dataset.pane === tab));
  });
});

// File Loaders
const openVideoPicker = () => $('file-video').click();
const openSubPicker = () => $('file-sub').click();
$('btn-load-movie').addEventListener('click', openVideoPicker);
$('m-open-file').addEventListener('click', openVideoPicker);
$('m-open-sub').addEventListener('click', openSubPicker);
$('m-load-sub-2').addEventListener('click', openSubPicker);
$('m-clear-sub').addEventListener('click', () => {
  cinema.clearSubtitles();
  showToast('Subtitles Cleared');
});

$('file-video').addEventListener('change', (e) => {
  const file = e.target.files?.[0];
  if (file) {
    cinema.loadLocalFile(file);
    $('menu-panel').classList.add('hidden');
  }
  e.target.value = '';
});

$('file-sub').addEventListener('change', async (e) => {
  const file = e.target.files?.[0];
  if (file) {
    const text = await file.text();
    cinema.loadSubtitlesText(text, file.name);
  }
  e.target.value = '';
});

$('m-load-url').addEventListener('click', () => {
  const url = $('m-stream-url').value;
  if (url) {
    cinema.loadStreamUrl(url);
    $('menu-panel').classList.add('hidden');
  }
});

$('m-resume-yes').addEventListener('click', () => {
  if (pendingResumeSec > 0) {
    cinema.video.currentTime = pendingResumeSec;
  }
  $('m-resume-banner').classList.add('hidden');
});
$('m-resume-no').addEventListener('click', () => {
  $('m-resume-banner').classList.add('hidden');
});

// Cinema Transport Bar
$('c-play').addEventListener('click', () => cinema.togglePlayPause());
$('c-back').addEventListener('click', () => cinema.seekBy(-10));
$('c-fwd').addEventListener('click', () => cinema.seekBy(10));
$('c-seek').addEventListener('pointerdown', () => { seekingDrag = true; });
$('c-seek').addEventListener('pointerup', () => { seekingDrag = false; });
$('c-seek').addEventListener('input', (e) => {
  cinema.seekToFraction(parseFloat(e.target.value) / 1000);
});

// Cinema Sliders & Selects
$('sel-projection').addEventListener('change', (e) => updateCfg({ projection: e.target.value }));
$('sel-aspect').addEventListener('change', (e) => updateCfg({ aspect: e.target.value }));
$('chk-eyeswap').addEventListener('change', (e) => updateCfg({ eyeSwap: e.target.checked }));
$('chk-force2d').addEventListener('change', (e) => updateCfg({ force2D: e.target.checked }));

document.querySelectorAll('#speed-pills .pill-btn').forEach((btn) => {
  btn.addEventListener('click', () => updateCfg({ playbackRate: parseFloat(btn.dataset.speed) }));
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

// A-B Loop & Sleep Timer
function refreshAbLabel() {
  const a = cinema.loopA;
  const b = cinema.loopB;
  if (a === null && b === null) $('val-ab').textContent = 'Inactive';
  else if (b === null) $('val-ab').textContent = `A=${fmtTime(a)} (Set B)`;
  else $('val-ab').textContent = `${fmtTime(a)} -> ${fmtTime(b)}`;
}
$('btn-ab-a').addEventListener('click', () => { cinema.setLoopPoint('A'); refreshAbLabel(); });
$('btn-ab-b').addEventListener('click', () => { cinema.setLoopPoint('B'); refreshAbLabel(); });
$('btn-ab-clear').addEventListener('click', () => { cinema.setLoopPoint('clear'); refreshAbLabel(); });

$('sel-sleep').addEventListener('change', (e) => {
  const val = e.target.value;
  cinema.setSleepTimer(val);
  $('val-sleep').textContent = val === '0' ? 'Off' : val === 'end' ? 'End of Video' : `${val} min`;
});

// Audio & Subtitles
$('sel-eq').addEventListener('change', (e) => updateCfg({ eqPreset: e.target.value }));
bindSlider('rng-volboost', 'volumeBoost');
bindSlider('rng-bass', 'bassBoost');
bindSlider('rng-bt', 'btLatencyMs', (v) => parseInt(v, 10));
bindSlider('rng-subsize', 'subFontSize', (v) => parseInt(v, 10));
bindSlider('rng-suby', 'subOffsetY');
bindSlider('rng-subbg', 'subBoxOpacity');
bindSlider('rng-subsync', 'subSyncSec');

// Input & Comfort
$('chk-hands').addEventListener('change', (e) => updateCfg({ handTracking: e.target.checked }));
$('chk-twohands').addEventListener('change', (e) => updateCfg({ numHands: e.target.checked ? 2 : 1 }));
$('chk-skeleton').addEventListener('change', (e) => updateCfg({ showSkeleton: e.target.checked }));
$('chk-micro').addEventListener('change', (e) => updateCfg({ microgestures: e.target.checked }));
$('chk-autosleep').addEventListener('change', (e) => updateCfg({ autoSleepHands: e.target.checked }));
$('chk-gazedwell').addEventListener('change', (e) => updateCfg({ gazeDwell: e.target.checked }));
bindSlider('rng-warmth', 'warmth');
bindSlider('rng-brightness', 'brightness');

// Spatial AR Browser
$('b-open-ar').addEventListener('click', () => {
  const url = $('b-url').value.trim();
  if (!url) return;
  if (cfg.sbsMode) {
    showToast('AR Browser card is Mono mode only');
    return;
  }
  engine.openArWebCard(url, 'AR Web');
  $('menu-panel').classList.add('hidden');
});
$('b-close-ar').addEventListener('click', () => engine.closeArWebCard());

// Voice Command Recognition (mapped to shared/vr-presets.json voiceCommands)
let recognition = null;
let listeningVoice = false;
function handleVoiceTranscript(text) {
  const t = text.toLowerCase().trim();
  for (const [cmd, phrases] of Object.entries(presets.voiceCommands || {})) {
    if (phrases.some((p) => t.includes(p))) {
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
      showToast(`Voice: ${cmd}`);
      return;
    }
  }
}

$('btn-voice').addEventListener('click', () => {
  const SR = window.SpeechRecognition || window.webkitSpeechRecognition;
  if (!SR) {
    showToast('SpeechRecognition unavailable in this browser');
    return;
  }
  if (listeningVoice && recognition) {
    recognition.stop();
    return;
  }
  recognition = new SR();
  recognition.continuous = true;
  recognition.interimResults = false;
  recognition.lang = 'en-US';
  recognition.onresult = (ev) => {
    const last = ev.results[ev.results.length - 1];
    if (last?.isFinal) {
      handleVoiceTranscript(last[0].transcript);
    }
  };
  recognition.onend = () => {
    listeningVoice = false;
    $('btn-voice').classList.remove('active');
    $('btn-voice').textContent = 'Mic';
  };
  recognition.start();
  listeningVoice = true;
  $('btn-voice').classList.add('active');
  $('btn-voice').textContent = 'Listening';
  showToast('Voice commands listening');
});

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
  }
}

$('btn-start-xr').addEventListener('click', () => launchXR(false));
$('btn-start-movie').addEventListener('click', () => launchXR(true));

// Boot presets & initial UI
await loadPresets();
renderDynamicLists();
syncUiFromCfg();
engine.start();
