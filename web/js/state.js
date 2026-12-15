const STORAGE_KEY = 'manivr-web-v1';

export const FALLBACK_PRESETS = {
  appVersion: '1.1.0',
  repoUrl: 'https://github.com/Manimanjar/mani-vr-vision',
  lensPresets: {
    VR_BOX_2: { id: 'VR_BOX_2', label: 'VR Box 2.0', ipd: 0.063, vrScale: 0.92, fov: 96, vignette: 0.28 },
    IRUSU: { id: 'IRUSU', label: 'Irusu Play VR', ipd: 0.064, vrScale: 0.96, fov: 100, vignette: 0.24 },
    JIODIVE: { id: 'JIODIVE', label: 'JioDive', ipd: 0.063, vrScale: 0.88, fov: 92, vignette: 0.30 },
    PROCUS: { id: 'PROCUS', label: 'Procus ONE', ipd: 0.0645, vrScale: 0.95, fov: 98, vignette: 0.25 },
    CUSTOM: { id: 'CUSTOM', label: 'Custom', ipd: 0.064, vrScale: 0.92, fov: 96, vignette: 0.25 }
  },
  worlds: [
    { id: 'room', name: 'MR Room', desc: 'Mixed reality passthrough space', defaultPassthrough: 0.78 },
    { id: 'cinema', name: 'IMAX Hall', desc: '3D theater seats with live Ambilight glow', defaultPassthrough: 0.0 },
    { id: 'amoled', name: 'AMOLED Void', desc: 'Pure #000000 zero-light immersion', defaultPassthrough: 0.0 },
    { id: 'space', name: 'Space Nebula', desc: 'GPU starfield & drifting cosmic nebula', defaultPassthrough: 0.0 },
    { id: 'moon', name: 'Moon Surface', desc: 'Cratered lunar horizon & Earthrise', defaultPassthrough: 0.0 },
    { id: 'ocean', name: 'Starry Ocean', desc: 'Shimmering night water reflecting Ambilight', defaultPassthrough: 0.0 },
    { id: 'rain', name: 'Rainy Night', desc: 'Cozy dark rain streaks & distant bokeh', defaultPassthrough: 0.0 }
  ],
  bookmarks: [
    { id: 'youtube', name: 'YouTube', url: 'https://www.youtube.com', icon: 'YT' },
    { id: 'wikipedia', name: 'Wikipedia', url: 'https://en.wikipedia.org', icon: 'W' },
    { id: 'maps', name: 'Google Maps', url: 'https://maps.google.com', icon: 'M' },
    { id: 'hn', name: 'Hacker News', url: 'https://news.ycombinator.com', icon: 'Y' },
    { id: 'spotify', name: 'Spotify Web', url: 'https://open.spotify.com', icon: 'S' },
    { id: 'tradingview', name: 'TradingView', url: 'https://www.tradingview.com', icon: 'TV' }
  ],
  voiceCommands: {
    play: ['play', 'resume', 'start video'],
    pause: ['pause', 'stop', 'hold'],
    forward: ['forward', 'skip', 'ahead', 'next 10'],
    back: ['back', 'rewind', 'previous 10'],
    recenter: ['recenter', 'center', 'reset view'],
    'lying down': ['lying down', 'ceiling', 'bed mode', 'lie down'],
    theater: ['theater', 'theater mode', 'cinema mode'],
    peek: ['peek', 'quick peek', 'look outside'],
    room: ['room', 'passthrough', 'mixed reality'],
    cinema: ['cinema', 'imax', 'hall'],
    space: ['space', 'nebula', 'stars'],
    black: ['black', 'amoled', 'void', 'dark'],
    'vr mode': ['vr mode', 'stereo', 'sbs', 'cardboard', 'mono']
  }
};

export const DEFAULT_CFG = {
  sbsMode: false,
  lensPreset: 'VR_BOX_2',
  ipd: 0.063,
  vrScale: 0.92,
  fov: 96,
  vignette: 0.28,

  world: 'room',
  passthroughAlpha: 0.78,
  warmth: 0.0,
  brightness: 1.0,
  theaterMode: false,

  projection: 'CURVED_IMAX',
  aspect: 'AUTO',
  eyeSwap: false,
  force2D: false,
  distance: 3.4,
  screenSize: 1.0,
  curve: 0.42,
  contrast: 1.0,
  saturation: 1.0,
  gamma: 1.0,
  playbackRate: 1.0,

  volumeBoost: 1.0,
  eqPreset: 'cinema',
  bassBoost: 0,
  btLatencyMs: 0,

  subFontSize: 28,
  subOffsetY: 0.0,
  subBoxOpacity: 0.55,
  subSyncSec: 0.0,

  handTracking: true,
  numHands: 1,
  showSkeleton: true,
  swapHands: false,
  microgestures: true,
  autoSleepHands: true,
  gazeDwell: false,

  workspaceLayout: 'free',
  keepDrawings: true,
  tutorialDone: false,
  popBestScore: 0,

  panelLayouts: {},
  stickyNotes: [],
  sandboxObjects: [],
  drawStrokes: [],
  resumeTimes: {}
};

function loadSavedCfg() {
  try {
    const raw = localStorage.getItem(STORAGE_KEY);
    if (!raw) return structuredClone(DEFAULT_CFG);
    const parsed = JSON.parse(raw);
    return {
      ...structuredClone(DEFAULT_CFG),
      ...parsed,
      panelLayouts: { ...(parsed.panelLayouts || {}) },
      stickyNotes: Array.isArray(parsed.stickyNotes) ? parsed.stickyNotes : [],
      sandboxObjects: Array.isArray(parsed.sandboxObjects) ? parsed.sandboxObjects : [],
      drawStrokes: Array.isArray(parsed.drawStrokes) ? parsed.drawStrokes : [],
      resumeTimes: { ...(parsed.resumeTimes || {}) }
    };
  } catch {
    return structuredClone(DEFAULT_CFG);
  }
}

export const presets = structuredClone(FALLBACK_PRESETS);
export const cfg = loadSavedCfg();

const listeners = new Set();

export function subscribe(fn) {
  listeners.add(fn);
  return () => listeners.delete(fn);
}

function emit(changedKeys) {
  for (const fn of listeners) {
    fn(cfg, changedKeys);
  }
}

export function persistState() {
  try {
    localStorage.setItem(STORAGE_KEY, JSON.stringify(cfg));
  } catch {
    // Ignore storage quota or private-mode errors cleanly
  }
}

export function updateCfg(patch, persist = true) {
  const changed = [];
  for (const [k, v] of Object.entries(patch)) {
    if (cfg[k] !== v) {
      cfg[k] = v;
      changed.push(k);
    }
  }
  if (changed.length > 0) {
    if (persist) persistState();
    emit(changed);
  }
  return changed;
}

export function resetAllSettings() {
  try {
    localStorage.removeItem(STORAGE_KEY);
  } catch {}
  const fresh = structuredClone(DEFAULT_CFG);
  const changed = Object.keys(fresh);
  Object.assign(cfg, fresh);
  persistState();
  emit(changed);
}

export function applyLensPreset(presetId) {
  const p = presets.lensPresets[presetId];
  if (!p) return;
  updateCfg({
    lensPreset: p.id,
    ipd: p.ipd,
    vrScale: p.vrScale,
    fov: p.fov,
    vignette: p.vignette
  });
}

export function applyWorld(worldId) {
  const w = presets.worlds.find((item) => item.id === worldId);
  if (!w) return;
  updateCfg({
    world: w.id,
    passthroughAlpha: w.defaultPassthrough
  });
}

export function saveResumeTime(mediaKey, timeSec) {
  if (!mediaKey || !Number.isFinite(timeSec) || timeSec < 2) return;
  const entries = Object.entries(cfg.resumeTimes || {});
  const next = {};
  const trimmed = entries.filter(([k]) => k !== mediaKey).slice(-29);
  for (const [k, v] of trimmed) next[k] = v;
  next[mediaKey] = Math.floor(timeSec);
  cfg.resumeTimes = next;
  persistState();
}

export function getResumeTime(mediaKey) {
  if (!mediaKey || !cfg.resumeTimes) return 0;
  return cfg.resumeTimes[mediaKey] || 0;
}

export async function loadPresets() {
  const candidates = ['./shared/vr-presets.json', '../shared/vr-presets.json'];
  for (const url of candidates) {
    try {
      const res = await fetch(url, { cache: 'no-cache' });
      if (!res.ok) continue;
      const data = await res.json();
      if (data && data.lensPresets && data.worlds) {
        Object.assign(presets, data);
        emit(['presets']);
        return presets;
      }
    } catch {
      // Offline or file:// fallback handled seamlessly
    }
  }
  return presets;
}
