import * as THREE from 'three';
import { CSS3DObject } from 'three/addons/renderers/CSS3DRenderer.js';
import { cfg, presets, updateCfg } from './state.js';

const _v1 = new THREE.Vector3();
const _v2 = new THREE.Vector3();
const _q1 = new THREE.Quaternion();
const _e1 = new THREE.Euler(0, 0, 0, 'YXZ');
const _plane = new THREE.Plane();
const _ray = new THREE.Raycaster();
const _ndc = new THREE.Vector2();

const DEFAULT_SLOTS = {
  youtube: { yawOff: 0, pitch: 0.04, dist: 2.5, scale: 1.0, opacity: 0.96 },
  browser: { yawOff: -0.58, pitch: 0.02, dist: 2.55, scale: 1.0, opacity: 0.96 },
  spotify: { yawOff: 0.58, pitch: 0.0, dist: 2.5, scale: 0.95, opacity: 0.96 },
  markets: { yawOff: 0.62, pitch: -0.04, dist: 2.55, scale: 1.0, opacity: 0.96 },
  keyboard: { yawOff: 0, pitch: -0.34, dist: 1.95, scale: 0.95, opacity: 0.98 },
  clock: { yawOff: -0.68, pitch: 0.28, dist: 2.35, scale: 0.85, opacity: 0.94 },
  weather: { yawOff: 0.68, pitch: 0.28, dist: 2.35, scale: 0.88, opacity: 0.94 },
  guide: { yawOff: -0.45, pitch: -0.06, dist: 2.45, scale: 0.92, opacity: 0.96 },
  utility: { yawOff: 0.45, pitch: -0.06, dist: 2.35, scale: 0.92, opacity: 0.96 },
  photos: { yawOff: 0, pitch: 0.08, dist: 2.3, scale: 0.95, opacity: 0.96 }
};

const SPOTIFY_PLAYLISTS = [
  { label: 'Top Hits', uri: 'spotify:playlist:37i9dQZF1DXcBWIGoYBM5M', id: '37i9dQZF1DXcBWIGoYBM5M' },
  { label: 'Top 50 India', uri: 'spotify:playlist:37i9dQZEVXbLZ52XmnySJg', id: '37i9dQZEVXbLZ52XmnySJg' },
  { label: 'Top 50 Global', uri: 'spotify:playlist:37i9dQZEVXbMDoHDwVN2tF', id: '37i9dQZEVXbMDoHDwVN2tF' },
  { label: 'Lofi Beats', uri: 'spotify:playlist:37i9dQZF1DWWQRwui0ExPn', id: '37i9dQZF1DWWQRwui0ExPn' }
];

const WMO_MAP = {
  0: 'Clear Sky',
  1: 'Mainly Clear',
  2: 'Partly Cloudy',
  3: 'Overcast',
  45: 'Foggy',
  48: 'Rime Fog',
  51: 'Light Drizzle',
  61: 'Light Rain',
  63: 'Moderate Rain',
  65: 'Heavy Rain',
  71: 'Snowfall',
  80: 'Rain Showers',
  95: 'Thunderstorm'
};

export function parseYouTubeId(input) {
  const s = (input || '').trim();
  if (!s) return null;
  if (/^[A-Za-z0-9_-]{11}$/.test(s)) return s;
  try {
    const u = new URL(s.startsWith('http') ? s : `https://${s}`);
    if (u.hostname.includes('youtu.be')) {
      return u.pathname.replace(/^\//, '').split('/')[0] || null;
    }
    if (u.searchParams.get('v')) {
      return u.searchParams.get('v');
    }
    const m = u.pathname.match(/\/(shorts|live|embed)\/([A-Za-z0-9_-]{6,})/);
    if (m) return m[2];
  } catch {}
  return null;
}

export class PanelsManager {
  constructor({ engine, voice, onToast, onPromptMono, onRequestCinema, onOpenMenu }) {
    this.engine = engine;
    this.voice = voice;
    this.onToast = onToast || (() => {});
    this.onPromptMono = onPromptMono || (() => {});
    this.onRequestCinema = onRequestCinema || (() => {});
    this.onOpenMenu = onOpenMenu || (() => {});

    this.panels = new Map(); // id -> panelRecord
    this.activeInput = null;
    this.focusedPanelId = null;
    this.grabDrag = null;
    this.resizeDrag = null;
    this._twoHandTargetId = null;
    this._sizeBadgeTimer = 0;

    // Flat Touch Overlay Container
    this.flatStage = document.getElementById('flat-panel-stage');

    // WebGL Anchor Group for On-Panel Air Drawings
    this.anchorsGroup = new THREE.Group();
    this.engine.scene.add(this.anchorsGroup);

    // 360 & 3D SBS Photo Viewer WebGL Stage (Works in BOTH Mono & Stereo SBS!)
    this._initPhotoStage();

    // Restore previously open panels & sticky notes
    this._restoreAll();
    document.addEventListener('focusin', (e) => {
      if (e.target && (e.target.tagName === 'INPUT' || e.target.tagName === 'TEXTAREA')) {
        if (e.target.type !== 'range' && e.target.type !== 'checkbox') {
          this.activeInput = e.target;
        }
      }
    });
  }

  _getLayout(id) {
    const base = DEFAULT_SLOTS[id] || { yawOff: 0, pitch: 0, dist: 2.4, scale: 1.0, opacity: 0.96 };
    const saved = cfg.panelLayouts?.[id];
    return {
      yawOff: saved?.yawOff ?? base.yawOff,
      pitch: saved?.pitch ?? base.pitch,
      dist: saved?.dist ?? base.dist,
      scale: saved?.scale ?? base.scale,
      opacity: saved?.opacity ?? base.opacity,
      pinned: saved?.pinned ?? false,
      lazyFollow: saved?.lazyFollow ?? false,
      open: saved?.open ?? false
    };
  }

  _persistPanelLayout(id) {
    const p = this.panels.get(id);
    if (!p) return;
    if (id.startsWith('note-')) {
      const idx = cfg.stickyNotes.findIndex((n) => n.id === id);
      if (idx !== -1) {
        const next = cfg.stickyNotes.slice();
        next[idx] = {
          ...next[idx],
          yawOff: +p.layout.yawOff.toFixed(3),
          pitch: +p.layout.pitch.toFixed(3),
          dist: +p.layout.dist.toFixed(2),
          scale: +p.layout.scale.toFixed(2)
        };
        updateCfg({ stickyNotes: next });
      }
      return;
    }
    const nextLayouts = { ...(cfg.panelLayouts || {}) };
    nextLayouts[id] = {
      yawOff: +p.layout.yawOff.toFixed(3),
      pitch: +p.layout.pitch.toFixed(3),
      dist: +p.layout.dist.toFixed(2),
      scale: +p.layout.scale.toFixed(2),
      opacity: +p.layout.opacity.toFixed(2),
      pinned: p.layout.pinned,
      lazyFollow: p.layout.lazyFollow,
      open: p.open
    };
    updateCfg({ panelLayouts: nextLayouts });
  }

  _createWindowShell(id, title, widthPx, heightPx, bodyEl, extraLayout = null) {
    const layout = extraLayout ? { ...extraLayout } : this._getLayout(id);

    const root = document.createElement('div');
    root.className = 'xr-panel glass-panel';
    root.dataset.panelId = id;
    root.style.width = `${widthPx}px`;
    root.style.height = `${heightPx}px`;
    root.style.opacity = String(layout.opacity);

    const hdr = document.createElement('div');
    hdr.className = 'xr-panel-hdr';
    hdr.innerHTML = `
      <span class="xr-panel-title">${title}</span>
      <div class="xr-panel-actions">
        <button class="mini-btn pSmall" data-act="smaller" title="Smaller" data-xr-click>−</button>
        <button class="mini-btn pBig" data-act="bigger" title="Bigger" data-xr-click>+</button>
        <button class="mini-btn ${layout.pinned ? 'active' : ''}" data-act="pin" title="Pin/Lock" data-xr-click>Pin</button>
        <button class="mini-btn ${layout.lazyFollow ? 'active' : ''}" data-act="follow" title="Lazy Follow" data-xr-click>Follow</button>
        <button class="mini-btn" data-act="focus" title="Focus / Double-Tap" data-xr-click>Focus</button>
        <button class="mini-btn danger" data-act="close" title="Close" data-xr-click>×</button>
      </div>
    `;

    const content = document.createElement('div');
    content.className = 'xr-panel-body';
    content.appendChild(bodyEl);

    const footer = document.createElement('div');
    footer.className = 'xr-panel-ftr';
    footer.innerHTML = `
      <input class="panel-op-rng" type="range" min="0.4" max="1" step="0.05" value="${layout.opacity}" title="Opacity" />
      <div class="panel-grab" title="Drag to orbit · Wheel for depth">::: Drag / Depth :::</div>
      <div class="depth-btns">
        <button class="mini-btn" data-act="near" title="Pull Closer" data-xr-click>Near</button>
        <button class="mini-btn" data-act="far" title="Push Further" data-xr-click>Far</button>
      </div>
    `;

    const resizeHandle = document.createElement('div');
    resizeHandle.className = 'resize-handle';
    resizeHandle.title = 'Drag to Resize';
    resizeHandle.textContent = '⤡';

    const sizeBadge = document.createElement('span');
    sizeBadge.className = 'panel-size-badge hidden';
    sizeBadge.textContent = `${layout.scale.toFixed(2)}x`;

    root.append(hdr, content, footer, resizeHandle, sizeBadge);

    const cssObj = new CSS3DObject(root);
    cssObj.visible = false;
    this.engine.cssScene.add(cssObj);

    const anchorGroup = new THREE.Group();
    anchorGroup.visible = false;
    this.anchorsGroup.add(anchorGroup);

    const rec = {
      id,
      title,
      subtitle: '',
      root,
      cssObj,
      anchorGroup,
      widthPx,
      heightPx,
      layout,
      open: false,
      focused: false,
      flatOn: false,
      savedPreFocus: null
    };

    // Wire shell buttons
    hdr.querySelector('[data-act="smaller"]').onclick = () => this._adjustScale(rec, -0.1);
    hdr.querySelector('[data-act="bigger"]').onclick = () => this._adjustScale(rec, 0.1);
    hdr.querySelector('[data-act="pin"]').onclick = (e) => {
      rec.layout.pinned = !rec.layout.pinned;
      e.currentTarget.classList.toggle('active', rec.layout.pinned);
      this._persistPanelLayout(id);
    };
    hdr.querySelector('[data-act="follow"]').onclick = (e) => {
      rec.layout.lazyFollow = !rec.layout.lazyFollow;
      e.currentTarget.classList.toggle('active', rec.layout.lazyFollow);
      this._persistPanelLayout(id);
    };
    hdr.querySelector('[data-act="focus"]').onclick = () => this.toggleFocus(id);
    hdr.querySelector('[data-act="close"]').onclick = () => this.closePanel(id);

    footer.querySelector('.panel-op-rng').oninput = (e) => {
      rec.layout.opacity = parseFloat(e.target.value);
      rec.root.style.opacity = String(rec.layout.opacity);
      this._persistPanelLayout(id);
    };
    footer.querySelector('[data-act="near"]').onclick = () => this._adjustDepth(rec, -0.35);
    footer.querySelector('[data-act="far"]').onclick = () => this._adjustDepth(rec, 0.35);

    // Double-tap focus
    let lastTap = 0;
    hdr.addEventListener('pointerup', () => {
      const now = performance.now();
      if (now - lastTap < 340) this.toggleFocus(id);
      lastTap = now;
    });

    // Bottom grab handle & bottom-right resize handle pointer drag + wheel depth
    const grab = footer.querySelector('.panel-grab');
    grab.addEventListener('pointerdown', (e) => {
      e.stopPropagation();
      this.onPanelGrabStart(id, e.clientX, e.clientY);
      const onMove = (ev) => this.onPanelGrabMove(id, ev.clientX, ev.clientY);
      const onUp = () => {
        this.onPanelGrabEnd(id);
        window.removeEventListener('pointermove', onMove);
        window.removeEventListener('pointerup', onUp);
      };
      window.addEventListener('pointermove', onMove);
      window.addEventListener('pointerup', onUp);
    });
    resizeHandle.addEventListener('pointerdown', (e) => {
      e.stopPropagation();
      this.onPanelResizeStart(id, e.clientX, e.clientY);
      const onMove = (ev) => this.onPanelResizeMove(id, ev.clientX, ev.clientY);
      const onUp = () => {
        this.onPanelResizeEnd(id);
        window.removeEventListener('pointermove', onMove);
        window.removeEventListener('pointerup', onUp);
      };
      window.addEventListener('pointermove', onMove);
      window.addEventListener('pointerup', onUp);
    });
    root.addEventListener('wheel', (e) => {
      if (rec.layout.pinned || rec.flatOn) return;
      this._adjustDepth(rec, e.deltaY > 0 ? 0.2 : -0.2);
    }, { passive: true });

    this.panels.set(id, rec);
    this._applyTransform(rec);
    return rec;
  }

  _showSizeBadge(rec, persistent = false) {
    const badge = rec.root.querySelector('.panel-size-badge');
    if (!badge) return;
    badge.textContent = `${rec.layout.scale.toFixed(2)}x`;
    badge.classList.remove('hidden');
    clearTimeout(this._sizeBadgeTimer);
    if (!persistent) {
      this._sizeBadgeTimer = setTimeout(() => badge.classList.add('hidden'), 900);
    }
  }

  _adjustScale(rec, delta) {
    rec.layout.scale = Math.max(0.55, Math.min(2.0, +(rec.layout.scale + delta).toFixed(2)));
    this._applyTransform(rec);
    this._showSizeBadge(rec, false);
    this._persistPanelLayout(rec.id);
  }

  _adjustDepth(rec, delta) {
    if (rec.layout.pinned) return;
    rec.layout.dist = Math.max(1.2, Math.min(5.2, +(rec.layout.dist + delta).toFixed(2)));
    this._applyTransform(rec);
    this._persistPanelLayout(rec.id);
  }

  _screenToRayAngles(clientX, clientY) {
    _ndc.x = (clientX / Math.max(1, window.innerWidth)) * 2 - 1;
    _ndc.y = -(clientY / Math.max(1, window.innerHeight)) * 2 + 1;
    _ray.setFromCamera(_ndc, this.engine.camera);
    const d = _ray.ray.direction;
    const rayYaw = Math.atan2(d.x, -d.z);
    return {
      yawOff: this.engine.homeYaw - rayYaw,
      pitch: Math.asin(Math.max(-0.95, Math.min(0.95, d.y)))
    };
  }

  onPanelGrabStart(id, clientX, clientY) {
    const rec = this.panels.get(id);
    if (!rec || rec.layout.pinned || rec.flatOn) return;
    this.focusedPanelId = id;
    const rayAng = this._screenToRayAngles(clientX, clientY);
    this.grabDrag = {
      id,
      startRayYaw: rayAng.yawOff,
      startRayPitch: rayAng.pitch,
      startYaw: rec.layout.yawOff,
      startPitch: rec.layout.pitch
    };
    rec.root.classList.add('xr-panel-moving');
    const grabEl = rec.root.querySelector('.panel-grab');
    if (grabEl) grabEl.textContent = 'Moving';
  }

  onPanelGrabMove(id, clientX, clientY) {
    if (!this.grabDrag || this.grabDrag.id !== id) return;
    const rec = this.panels.get(id);
    if (!rec) return;
    const cur = this._screenToRayAngles(clientX, clientY);
    let dYaw = cur.yawOff - this.grabDrag.startRayYaw;
    while (dYaw > Math.PI) dYaw -= Math.PI * 2;
    while (dYaw < -Math.PI) dYaw += Math.PI * 2;
    rec.layout.yawOff = this.grabDrag.startYaw + dYaw;
    rec.layout.pitch = Math.max(-0.95, Math.min(0.95, this.grabDrag.startPitch + (cur.pitch - this.grabDrag.startRayPitch)));
    this._applyTransform(rec);
  }

  onPanelGrabEnd(id) {
    if (this.grabDrag && this.grabDrag.id === id) {
      const rec = this.panels.get(id);
      if (rec) {
        rec.root.classList.remove('xr-panel-moving');
        const grabEl = rec.root.querySelector('.panel-grab');
        if (grabEl) grabEl.textContent = '::: Drag / Depth :::';
      }
      this.grabDrag = null;
      this._persistPanelLayout(id);
    }
  }

  onPanelResizeStart(id, clientX, clientY) {
    const rec = this.panels.get(id);
    if (!rec || rec.layout.pinned || rec.flatOn) return;
    this.focusedPanelId = id;
    const rect = rec.root.getBoundingClientRect();
    const cx = rect.left + rect.width * 0.5;
    const cy = rect.top + rect.height * 0.5;
    const baseR = Math.max(55, Math.hypot(clientX - cx, clientY - cy));
    this.resizeDrag = {
      id,
      cx,
      cy,
      baseR,
      startScale: rec.layout.scale
    };
    rec.root.classList.add('xr-panel-resizing');
    this._showSizeBadge(rec, true);
  }

  onPanelResizeMove(id, clientX, clientY) {
    if (!this.resizeDrag || this.resizeDrag.id !== id) return;
    const rec = this.panels.get(id);
    if (!rec) return;
    const r = Math.hypot(clientX - this.resizeDrag.cx, clientY - this.resizeDrag.cy);
    const ratio = r / this.resizeDrag.baseR;
    rec.layout.scale = Math.max(0.55, Math.min(2.0, +(this.resizeDrag.startScale * ratio).toFixed(2)));
    this._applyTransform(rec);
    this._showSizeBadge(rec, true);
  }

  onPanelResizeEnd(id) {
    if (this.resizeDrag && this.resizeDrag.id === id) {
      const rec = this.panels.get(id);
      if (rec) {
        rec.root.classList.remove('xr-panel-resizing');
        this._showSizeBadge(rec, false);
      }
      this.resizeDrag = null;
      this._persistPanelLayout(id);
    }
  }

  toggleFocus(id) {
    const rec = this.panels.get(id);
    if (!rec) return;
    this.focusedPanelId = id;
    if (!rec.focused) {
      rec.savedPreFocus = { ...rec.layout };
      rec.layout.yawOff = -this.engine.getCameraYaw();
      rec.layout.pitch = 0;
      rec.layout.dist = 1.75;
      rec.layout.scale = Math.min(1.5, rec.layout.scale * 1.22);
      rec.focused = true;
    } else if (rec.savedPreFocus) {
      Object.assign(rec.layout, rec.savedPreFocus);
      rec.focused = false;
    }
    this._applyTransform(rec);
    this._persistPanelLayout(id);
  }

  setFlatTouchMode(id, flat) {
    const rec = this.panels.get(id);
    if (!rec) return;
    rec.flatOn = flat;
    if (flat) {
      rec.cssObj.visible = false;
      rec.root.classList.add('flat-touch-panel');
      this.flatStage.classList.remove('hidden');
      this.flatStage.appendChild(rec.root);
      this.onToast('Touch Mode: Tap directly, click Return to 3D when done');
    } else {
      rec.root.classList.remove('flat-touch-panel');
      rec.cssObj.element = rec.root;
      if (this.flatStage.children.length === 0) {
        this.flatStage.classList.add('hidden');
      }
      rec.cssObj.visible = rec.open && !cfg.sbsMode;
    }
  }

  openPanel(id) {
    if (cfg.sbsMode && id !== 'photos') {
      this.onPromptMono(id);
      return;
    }
    if (!this.panels.has(id)) {
      this._buildBuiltinPanel(id);
    }
    const rec = this.panels.get(id);
    if (!rec) return;
    rec.open = true;
    rec.cssObj.visible = !rec.flatOn && !cfg.sbsMode;
    rec.anchorGroup.visible = true;
    this.focusedPanelId = id;
    if (cfg.workspaceLayout === 'carousel') {
      this._reflowCarousel();
    } else {
      this._applyTransform(rec);
    }
    this._persistPanelLayout(id);
  }

  closePanel(id) {
    const rec = this.panels.get(id);
    if (!rec) return;
    if (rec.flatOn) this.setFlatTouchMode(id, false);
    rec.open = false;
    rec.cssObj.visible = false;
    rec.anchorGroup.visible = false;
    if (id.startsWith('note-')) {
      this.engine.cssScene.remove(rec.cssObj);
      this.anchorsGroup.remove(rec.anchorGroup);
      this.panels.delete(id);
      updateCfg({ stickyNotes: cfg.stickyNotes.filter((n) => n.id !== id) });
      return;
    }
    if (cfg.workspaceLayout === 'carousel') {
      this._reflowCarousel();
    }
    this._persistPanelLayout(id);
  }

  togglePanel(id) {
    const rec = this.panels.get(id);
    if (rec && rec.open) {
      this.closePanel(id);
    } else {
      this.openPanel(id);
    }
  }

  bringAllHere() {
    const camYaw = this.engine.getCameraYaw();
    const openRecs = Array.from(this.panels.values()).filter((p) => p.open);
    const n = openRecs.length;
    openRecs.forEach((rec, i) => {
      const spread = n > 1 ? (i - (n - 1) * 0.5) * 0.45 : 0;
      rec.layout.yawOff = -camYaw + spread;
      rec.layout.pitch = 0;
      this._applyTransform(rec);
      this._persistPanelLayout(rec.id);
    });
    this.onToast('Brought all panels to view');
  }

  resetLayout() {
    updateCfg({ panelLayouts: {} });
    for (const [id, rec] of this.panels.entries()) {
      const def = DEFAULT_SLOTS[id];
      if (def) {
        Object.assign(rec.layout, def, { pinned: false, lazyFollow: false });
        this._applyTransform(rec);
      }
    }
    this.onToast('Reset panel layout');
  }

  _reflowCarousel() {
    const openRecs = Array.from(this.panels.values()).filter((p) => p.open && !p.layout.pinned);
    const n = openRecs.length;
    openRecs.forEach((rec, idx) => {
      rec.layout.yawOff = (idx - (n - 1) * 0.5) * 0.52;
      rec.layout.pitch = rec.id === 'keyboard' ? -0.34 : 0.02;
      this._applyTransform(rec);
    });
  }

  _applyTransform(rec) {
    if (rec.flatOn) return;
    const totalYaw = this.engine.homeYaw - rec.layout.yawOff;
    const d = rec.layout.dist;
    const cp = Math.cos(rec.layout.pitch);
    const sp = Math.sin(rec.layout.pitch);

    const x = Math.sin(totalYaw) * cp * d;
    const y = sp * d;
    const z = -Math.cos(totalYaw) * cp * d;

    rec.cssObj.position.set(x, y, z);
    rec.anchorGroup.position.set(x, y, z);

    _v1.set(0, 0, 0);
    rec.cssObj.lookAt(_v1);
    rec.anchorGroup.lookAt(_v1);

    const baseCssScale = 0.0024 * rec.layout.scale;
    rec.cssObj.scale.setScalar(baseCssScale);
    rec.anchorGroup.scale.setScalar(rec.layout.scale);
  }

  // On-Panel Air Drawing & 2-Hand Scale Hooks
  getPanelAnchorGroup(id) {
    return this.panels.get(id)?.anchorGroup || null;
  }

  panelAt(clientX, clientY) {
    const els = document.elementsFromPoint(clientX, clientY);
    for (let i = 0; i < els.length; i++) {
      const el = els[i];
      if (!el) continue;
      const panelEl = el.closest?.('.xr-panel');
      if (!panelEl) continue;
      const id = panelEl.dataset.panelId;
      const rec = this.panels.get(id);
      if (!rec || !rec.open) continue;
      const actBtn = el.closest('[data-act], button, a, input, select, textarea');
      if (actBtn && panelEl.contains(actBtn)) {
        return { id, rec, part: 'button', el: actBtn };
      }
      const resEl = el.closest('.resize-handle');
      if (resEl && panelEl.contains(resEl)) {
        return { id, rec, part: 'resize', el: resEl };
      }
      const grabEl = el.closest('.panel-grab');
      if (grabEl && panelEl.contains(grabEl)) {
        return { id, rec, part: 'grab', el: grabEl };
      }
      return { id, rec, part: 'body', el: panelEl };
    }

    // Fallback: projected 3D quad raycast for strongly tilted panels
    _ndc.x = (clientX / Math.max(1, window.innerWidth)) * 2 - 1;
    _ndc.y = -(clientY / Math.max(1, window.innerHeight)) * 2 + 1;
    _ray.setFromCamera(_ndc, this.engine.camera);
    let best = null;
    let bestDist = Infinity;
    for (const rec of this.panels.values()) {
      if (!rec.open || rec.flatOn) continue;
      _v1.set(0, 0, 1).applyQuaternion(rec.anchorGroup.quaternion);
      _plane.setFromNormalAndCoplanarPoint(_v1, rec.anchorGroup.position);
      if (!_ray.ray.intersectPlane(_plane, _v2)) continue;
      const dist = _ray.ray.origin.distanceTo(_v2);
      if (dist >= bestDist) continue;
      rec.anchorGroup.worldToLocal(_v2);
      const pxX = _v2.x / 0.0024;
      const pxY = -_v2.y / 0.0024;
      const halfW = rec.widthPx * 0.5;
      const halfH = rec.heightPx * 0.5;
      if (Math.abs(pxX) <= halfW && Math.abs(pxY) <= halfH) {
        bestDist = dist;
        let part = 'body';
        let targetEl = rec.root;
        if (pxX >= halfW - 64 && pxY >= halfH - 64) {
          part = 'resize';
          targetEl = rec.root.querySelector('.resize-handle') || rec.root;
        } else if (pxY >= halfH - 44) {
          part = 'grab';
          targetEl = rec.root.querySelector('.panel-grab') || rec.root;
        }
        best = { id: rec.id, rec, part, el: targetEl };
      }
    }
    return best;
  }

  hitTestPanel(clientX, clientY) {
    return this.panelAt(clientX, clientY)?.id || null;
  }

  screenToPanelLocal(panelId, clientX, clientY, outVec) {
    const rec = this.panels.get(panelId);
    if (!rec || rec.flatOn) return false;
    _ndc.x = (clientX / Math.max(1, window.innerWidth)) * 2 - 1;
    _ndc.y = -(clientY / Math.max(1, window.innerHeight)) * 2 + 1;
    _ray.setFromCamera(_ndc, this.engine.camera);
    _v1.set(0, 0, 1).applyQuaternion(rec.anchorGroup.quaternion);
    _plane.setFromNormalAndCoplanarPoint(_v1, rec.anchorGroup.position);
    if (!_ray.ray.intersectPlane(_plane, _v2)) return false;
    rec.anchorGroup.worldToLocal(_v2);
    outVec.copy(_v2);
    outVec.z = 0.02;
    return true;
  }

  _findPanelNearPoints(x0, y0, x1, y1) {
    const mx = (x0 + x1) * 0.5;
    const my = (y0 + y1) * 0.5;
    const direct = this.panelAt(mx, my) || this.panelAt(x0, y0) || this.panelAt(x1, y1);
    if (direct) return direct.id;
    // Generous proximity check near open panels
    let bestId = null;
    let bestDist = 140;
    for (const rec of this.panels.values()) {
      if (!rec.open || rec.flatOn) continue;
      const r = rec.root.getBoundingClientRect();
      if (r.width < 10) continue;
      const dx = Math.max(r.left - mx, 0, mx - r.right);
      const dy = Math.max(r.top - my, 0, my - r.bottom);
      const d = Math.hypot(dx, dy);
      if (d < bestDist) {
        bestDist = d;
        bestId = rec.id;
      }
    }
    return bestId;
  }

  onTwoHandScaleStart(x0, y0, x1, y1) {
    const nearId =
      x0 !== undefined ? this._findPanelNearPoints(x0, y0, x1, y1) : this.focusedPanelId;
    const id = nearId || this.focusedPanelId;
    const rec = id ? this.panels.get(id) : null;
    if (rec && rec.open && !rec.layout.pinned) {
      this._twoHandTargetId = id;
      this.focusedPanelId = id;
      rec._baseScale = rec.layout.scale;
      rec.root.classList.add('xr-panel-resizing');
      this._showSizeBadge(rec, true);
    } else {
      this._twoHandTargetId = null;
    }
    return this._twoHandTargetId;
  }

  onTwoHandScale(factor) {
    const rec = this._twoHandTargetId ? this.panels.get(this._twoHandTargetId) : null;
    if (!rec || !rec.open || rec.layout.pinned) return false;
    rec.layout.scale = Math.max(0.55, Math.min(2.0, +((rec._baseScale || 1) * factor).toFixed(2)));
    this._applyTransform(rec);
    this._showSizeBadge(rec, true);
    return true;
  }

  onTwoHandScaleEnd() {
    if (!this._twoHandTargetId) return;
    const rec = this.panels.get(this._twoHandTargetId);
    if (rec) {
      rec.root.classList.remove('xr-panel-resizing');
      this._showSizeBadge(rec, false);
      this._persistPanelLayout(rec.id);
    }
    this._twoHandTargetId = null;
  }

  onDoublePinch(panelEl) {
    const id = panelEl?.dataset?.panelId;
    if (id) this.toggleFocus(id);
  }

  getOpenPanelsSummary() {
    return Array.from(this.panels.values())
      .filter((p) => p.open)
      .map((p) => ({ id: p.id, title: p.title, subtitle: p.subtitle }));
  }

  update(nowMs) {
    // Update Lazy Head-Follow & SBS Visibility
    const camYaw = -this.engine.getCameraYaw();
    for (const rec of this.panels.values()) {
      if (!rec.open) continue;
      if (!rec.flatOn) {
        rec.cssObj.visible = !cfg.sbsMode;
      }
      if (rec.layout.lazyFollow && !rec.layout.pinned && !rec.flatOn) {
        const diff = camYaw - rec.layout.yawOff;
        if (Math.abs(diff) > 0.32) {
          rec.layout.yawOff += diff * 0.04;
          this._applyTransform(rec);
        }
      }
    }
    this._updatePhotoSlideshow(nowMs);
  }

  _restoreAll() {
    const saved = cfg.panelLayouts || {};
    for (const [id, st] of Object.entries(saved)) {
      if (st?.open) {
        this._buildBuiltinPanel(id);
        const rec = this.panels.get(id);
        if (rec) {
          rec.open = true;
          rec.cssObj.visible = !cfg.sbsMode;
          rec.anchorGroup.visible = true;
        }
      }
    }
    for (const note of cfg.stickyNotes || []) {
      this._createStickyNoteWindow(note);
    }
  }

  _buildBuiltinPanel(id) {
    if (id === 'youtube') return this._buildYouTubePanel();
    if (id === 'browser') return this._buildBrowserPanel();
    if (id === 'spotify') return this._buildSpotifyPanel();
    if (id === 'markets') return this._buildMarketsPanel();
    if (id === 'keyboard') return this._buildKeyboardPanel();
    if (id === 'clock') return this._buildClockPanel();
    if (id === 'weather') return this._buildWeatherPanel();
    if (id === 'guide') return this._buildGuidePanel();
    if (id === 'utility') return this._buildUtilityPanel();
    if (id === 'photos') return this._buildPhotoPanel();
  }

  // ---------------- 1. YOUTUBE PANEL ----------------
  _buildYouTubePanel(initialUrl = 'https://www.youtube.com/watch?v=aqz-KE-bpKQ') {
    const body = document.createElement('div');
    body.className = 'panel-col';
    body.innerHTML = `
      <div class="url-row">
        <input type="url" class="yt-input" placeholder="YouTube URL or Video ID..." value="${initialUrl}" />
        <button class="hud-btn primary yt-go" data-xr-click>Load</button>
      </div>
      <div class="btn-row compact">
        <button class="pill-btn yt-back" data-xr-click>-10s</button>
        <button class="pill-btn yt-play" data-xr-click>Play/Pause</button>
        <button class="pill-btn yt-fwd" data-xr-click>+10s</button>
        <button class="pill-btn yt-sound" data-xr-click>Sound On</button>
        <button class="pill-btn yt-touch" data-xr-click>Touch Mode</button>
        <button class="pill-btn yt-smaller" data-xr-click>Small</button>
        <button class="pill-btn yt-bigger" data-xr-click>Big</button>
      </div>
      <iframe class="yt-frame panel-iframe" allow="autoplay; encrypted-media; picture-in-picture" allowfullscreen></iframe>
    `;
    const rec = this._createWindowShell('youtube', 'YouTube Spatial', 620, 440, body);
    const frame = body.querySelector('.yt-frame');
    const inp = body.querySelector('.yt-input');
    let playing = true;

    const loadYt = (val) => {
      const vid = parseYouTubeId(val) || 'aqz-KE-bpKQ';
      frame.src = `https://www.youtube-nocookie.com/embed/${vid}?enablejsapi=1&autoplay=1&rel=0`;
      rec.subtitle = `Video: ${vid}`;
    };
    const sendCmd = (func, args = []) => {
      frame.contentWindow?.postMessage(JSON.stringify({ event: 'command', func, args }), '*');
    };

    body.querySelector('.yt-go').onclick = () => loadYt(inp.value);
    body.querySelector('.yt-play').onclick = () => {
      playing = !playing;
      sendCmd(playing ? 'playVideo' : 'pauseVideo');
    };
    body.querySelector('.yt-back').onclick = () => sendCmd('seekTo', [0, true]);
    body.querySelector('.yt-fwd').onclick = () => sendCmd('nextVideo');
    body.querySelector('.yt-sound').onclick = () => {
      sendCmd('unMute');
      sendCmd('setVolume', [100]);
      sendCmd('playVideo');
      this.onToast('YouTube unmuted (use Touch Mode if Android requires tap)');
    };
    body.querySelector('.yt-touch').onclick = (e) => {
      this.setFlatTouchMode('youtube', !rec.flatOn);
      e.currentTarget.textContent = rec.flatOn ? 'Return to 3D' : 'Touch Mode';
    };
    body.querySelector('.yt-smaller').onclick = () => this._adjustScale(rec, -0.14);
    body.querySelector('.yt-bigger').onclick = () => this._adjustScale(rec, 0.14);

    loadYt(initialUrl);
    return rec;
  }

  openYouTubeUrl(url) {
    if (!this.panels.has('youtube')) this._buildYouTubePanel(url);
    else {
      const rec = this.panels.get('youtube');
      rec.root.querySelector('.yt-input').value = url;
      rec.root.querySelector('.yt-go').click();
    }
    this.openPanel('youtube');
  }

  // ---------------- 2. SPATIAL BROWSER PANEL ----------------
  _buildBrowserPanel() {
    const body = document.createElement('div');
    body.className = 'panel-col';
    body.innerHTML = `
      <div class="btn-row compact">
        <button class="pill-btn br-back" data-xr-click>Back</button>
        <button class="pill-btn br-reload" data-xr-click>Reload</button>
        <button class="pill-btn br-touch" data-xr-click>Touch</button>
        <a class="pill-btn br-ext" target="_blank" rel="noopener" style="text-decoration:none;">Open in Chrome</a>
      </div>
      <div class="url-row">
        <input type="url" class="br-url" value="https://en.wikipedia.org" />
        <button class="hud-btn primary br-go" data-xr-click>Go</button>
      </div>
      <div class="btn-row compact br-presets"></div>
      <iframe class="br-frame panel-iframe" sandbox="allow-scripts allow-same-origin allow-forms allow-popups"></iframe>
    `;
    const rec = this._createWindowShell('browser', 'Spatial Browser', 680, 470, body);
    const frame = body.querySelector('.br-frame');
    const urlInp = body.querySelector('.br-url');
    const extA = body.querySelector('.br-ext');
    const historyList = [];

    const nav = (raw) => {
      let u = (raw || '').trim();
      if (!u) return;
      if (!/^https?:\/\//i.test(u)) {
        u = u.includes('.') ? `https://${u}` : `https://www.google.com/search?igu=1&q=${encodeURIComponent(u)}`;
      }
      urlInp.value = u;
      extA.href = u;
      frame.src = u;
      historyList.push(u);
      rec.subtitle = u.replace(/^https?:\/\//, '').slice(0, 26);
    };

    const presetRow = body.querySelector('.br-presets');
    for (const b of presets.bookmarks) {
      const btn = document.createElement('button');
      btn.className = 'pill-btn';
      btn.textContent = b.name;
      btn.setAttribute('data-xr-click', '');
      btn.onclick = () => nav(b.url);
      presetRow.appendChild(btn);
    }

    body.querySelector('.br-go').onclick = () => nav(urlInp.value);
    body.querySelector('.br-reload').onclick = () => { frame.src = urlInp.value; };
    body.querySelector('.br-back').onclick = () => {
      if (historyList.length > 1) {
        historyList.pop();
        const prev = historyList[historyList.length - 1];
        urlInp.value = prev;
        extA.href = prev;
        frame.src = prev;
      }
    };
    body.querySelector('.br-touch').onclick = (e) => {
      this.setFlatTouchMode('browser', !rec.flatOn);
      e.currentTarget.textContent = rec.flatOn ? 'Return 3D' : 'Touch';
    };

    nav('https://en.wikipedia.org');
    return rec;
  }

  openBrowserUrl(url) {
    if (!this.panels.has('browser')) this._buildBrowserPanel();
    const rec = this.panels.get('browser');
    rec.root.querySelector('.br-url').value = url;
    rec.root.querySelector('.br-go').click();
    this.openPanel('browser');
  }

  // ---------------- 3. SPOTIFY EMBED PANEL ----------------
  _buildSpotifyPanel() {
    const body = document.createElement('div');
    body.className = 'panel-col';
    body.innerHTML = `
      <div class="btn-row compact sp-playlists"></div>
      <div class="btn-row compact">
        <button class="pill-btn sp-back" data-xr-click>-15s</button>
        <button class="pill-btn sp-toggle" data-xr-click>Play / Pause</button>
        <button class="pill-btn sp-fwd" data-xr-click>+15s</button>
        <button class="pill-btn sp-touch" data-xr-click>Touch</button>
      </div>
      <div id="sp-embed-mount" class="panel-iframe"></div>
    `;
    const rec = this._createWindowShell('spotify', 'Spotify Spatial', 480, 420, body);
    const mount = body.querySelector('#sp-embed-mount');
    let spController = null;
    let curId = SPOTIFY_PLAYLISTS[0].id;

    const loadFallbackIframe = (plId) => {
      mount.innerHTML = `<iframe style="border-radius:12px;width:100%;height:100%;border:0;" src="https://open.spotify.com/embed/playlist/${plId}?theme=0" allow="autoplay; clipboard-write; encrypted-media; fullscreen; picture-in-picture"></iframe>`;
    };
    loadFallbackIframe(curId);

    // Load Official Spotify Iframe API dynamically when online
    if (!window.onSpotifyIframeApiReady) {
      window.onSpotifyIframeApiReady = (IFrameAPI) => {
        IFrameAPI.createController(mount, { uri: `spotify:playlist:${curId}`, width: '100%', height: '100%' }, (ctrl) => {
          spController = ctrl;
        });
      };
      const s = document.createElement('script');
      s.src = 'https://open.spotify.com/embed/iframe-api/v1';
      s.async = true;
      document.head.appendChild(s);
    }

    const row = body.querySelector('.sp-playlists');
    SPOTIFY_PLAYLISTS.forEach((pl) => {
      const btn = document.createElement('button');
      btn.className = 'pill-btn';
      btn.textContent = pl.label;
      btn.setAttribute('data-xr-click', '');
      btn.onclick = () => {
        curId = pl.id;
        rec.subtitle = pl.label;
        if (spController) spController.loadUri(pl.uri);
        else loadFallbackIframe(pl.id);
      };
      row.appendChild(btn);
    });

    body.querySelector('.sp-toggle').onclick = () => spController?.togglePlay?.();
    body.querySelector('.sp-back').onclick = () => spController?.seek?.(0);
    body.querySelector('.sp-fwd').onclick = () => spController?.nextTrack?.();
    body.querySelector('.sp-touch').onclick = (e) => {
      this.setFlatTouchMode('spotify', !rec.flatOn);
      e.currentTarget.textContent = rec.flatOn ? 'Return 3D' : 'Touch';
    };
    return rec;
  }

  // ---------------- 4. MARKETS / STOCKS PANEL ----------------
  _buildMarketsPanel(initialSymbol = 'BINANCE:BTCUSDT') {
    const body = document.createElement('div');
    body.className = 'panel-col';
    body.innerHTML = `
      <div class="btn-row compact mk-chips">
        <button class="pill-btn" data-sym="NASDAQ:NVDA" data-xr-click>US (NVDA)</button>
        <button class="pill-btn" data-sym="BINANCE:BTCUSDT" data-xr-click>Crypto (BTC)</button>
        <button class="pill-btn" data-sym="FX:EURUSD" data-xr-click>Forex (EUR/USD)</button>
        <button class="pill-btn" data-sym="OANDA:XAUUSD" data-xr-click>Gold (XAU)</button>
        <a class="pill-btn" href="https://www.tradingview.com/chart/?symbol=NSE%3ANIFTY" target="_blank" rel="noopener" style="text-decoration:none;">NSE Nifty ↗</a>
        <a class="pill-btn" href="https://www.tradingview.com/chart/?symbol=BSE%3ASENSEX" target="_blank" rel="noopener" style="text-decoration:none;">BSE Sensex ↗</a>
      </div>
      <div class="url-row">
        <input type="text" class="mk-sym" value="${initialSymbol}" placeholder="Symbol e.g. NASDAQ:AAPL" />
        <button class="hud-btn primary mk-go" data-xr-click>Chart</button>
      </div>
      <iframe class="mk-frame panel-iframe"></iframe>
    `;
    const rec = this._createWindowShell('markets', 'Markets & Charts', 620, 440, body);
    const frame = body.querySelector('.mk-frame');
    const symInp = body.querySelector('.mk-sym');

    const loadChart = (sym) => {
      const s = (sym || 'BINANCE:BTCUSDT').trim().toUpperCase();
      symInp.value = s;
      rec.subtitle = s;
      frame.src = `https://s.tradingview.com/widgetembed/?symbol=${encodeURIComponent(s)}&interval=15&theme=dark&style=1&locale=en`;
    };

    body.querySelectorAll('.mk-chips [data-sym]').forEach((b) => {
      b.onclick = () => loadChart(b.dataset.sym);
    });
    body.querySelector('.mk-go').onclick = () => loadChart(symInp.value);
    loadChart(initialSymbol);
    return rec;
  }

  openMarketSymbol(sym) {
    if (!this.panels.has('markets')) this._buildMarketsPanel(sym);
    else {
      const rec = this.panels.get('markets');
      rec.root.querySelector('.mk-sym').value = sym;
      rec.root.querySelector('.mk-go').click();
    }
    this.openPanel('markets');
  }

  // ---------------- 5. PRO 3-LAYER 3D VIRTUAL KEYBOARD ----------------
  _buildKeyboardPanel() {
    const body = document.createElement('div');
    body.className = 'panel-col kb-wrap';

    const urlBar = document.createElement('div');
    urlBar.className = 'btn-row compact';
    ['.com', '.in', 'https://', 'youtube.com', 'www.'].forEach((tok) => {
      const b = document.createElement('button');
      b.className = 'pill-btn';
      b.textContent = tok;
      b.setAttribute('data-xr-click', '');
      b.onclick = () => insertText(tok);
      urlBar.appendChild(b);
    });

    const preview = document.createElement('input');
    preview.type = 'text';
    preview.className = 'kb-preview';
    preview.placeholder = 'Tap any field or type here...';

    const grid = document.createElement('div');
    grid.className = 'kb-grid';

    const actionBar = document.createElement('div');
    actionBar.className = 'btn-row compact';
    actionBar.innerHTML = `
      <button class="pill-btn kb-left" data-xr-click>←</button>
      <button class="pill-btn kb-right" data-xr-click>→</button>
      <button class="pill-btn kb-copy" data-xr-click>Copy</button>
      <button class="pill-btn kb-paste" data-xr-click>Paste</button>
      <button class="pill-btn kb-mic" data-xr-click>Mic</button>
      <button class="pill-btn kb-clear" data-xr-click>Clear</button>
      <button class="hud-btn primary kb-go" data-xr-click>Search/Go</button>
      <button class="hud-btn kb-yt" data-xr-click>Play YT</button>
      <button class="hud-btn kb-stk" data-xr-click>Stock</button>
    `;

    body.append(urlBar, preview, grid, actionBar);
    const rec = this._createWindowShell('keyboard', 'Pro 3D Keyboard', 650, 355, body);

    let layer = 'alpha'; // 'alpha' | 'sym'
    let shift = false;
    let caps = false;

    const targetEl = () => (this.activeInput && document.contains(this.activeInput) ? this.activeInput : preview);

    const insertText = (txt) => {
      this.voice.playKeyClick();
      const el = targetEl();
      const start = el.selectionStart ?? el.value.length;
      const end = el.selectionEnd ?? el.value.length;
      el.value = el.value.slice(0, start) + txt + el.value.slice(end);
      const nextPos = start + txt.length;
      el.setSelectionRange?.(nextPos, nextPos);
      el.dispatchEvent(new Event('input', { bubbles: true }));
      if (el !== preview) preview.value = el.value;
    };

    const backspace = () => {
      this.voice.playKeyClick();
      const el = targetEl();
      const start = el.selectionStart ?? el.value.length;
      const end = el.selectionEnd ?? el.value.length;
      if (start !== end) {
        el.value = el.value.slice(0, start) + el.value.slice(end);
        el.setSelectionRange?.(start, start);
      } else if (start > 0) {
        el.value = el.value.slice(0, start - 1) + el.value.slice(start);
        el.setSelectionRange?.(start - 1, start - 1);
      }
      el.dispatchEvent(new Event('input', { bubbles: true }));
      if (el !== preview) preview.value = el.value;
    };

    const ALPHA_ROWS = [
      ['q', 'w', 'e', 'r', 't', 'y', 'u', 'i', 'o', 'p'],
      ['a', 's', 'd', 'f', 'g', 'h', 'j', 'k', 'l', '@'],
      ['SHIFT', 'z', 'x', 'c', 'v', 'b', 'n', 'm', '.', 'BKSP'],
      ['?123', 'CAPS', 'SPACE', '/', '-', 'ENTER']
    ];
    const SYM_ROWS = [
      ['1', '2', '3', '4', '5', '6', '7', '8', '9', '0'],
      ['!', '#', '$', '%', '&', '*', '(', ')', '_', '+'],
      ['=', ':', ';', '"', "'", '?', ',', '.', '/', 'BKSP'],
      ['ABC', '[', 'SPACE', ']', '\\', 'ENTER']
    ];

    const renderKeys = () => {
      grid.innerHTML = '';
      const rows = layer === 'alpha' ? ALPHA_ROWS : SYM_ROWS;
      rows.forEach((row) => {
        const rEl = document.createElement('div');
        rEl.className = 'kb-row';
        row.forEach((k) => {
          const btn = document.createElement('button');
          btn.className = 'kb-key';
          btn.setAttribute('data-xr-click', '');
          let label = k;
          if (k.length === 1 && layer === 'alpha') {
            label = shift || caps ? k.toUpperCase() : k;
          }
          if (k === 'SPACE') {
            btn.classList.add('wide');
            label = 'Space';
          } else if (k === 'SHIFT' && shift) {
            btn.classList.add('active');
          } else if (k === 'CAPS' && caps) {
            btn.classList.add('active');
          }
          btn.textContent = label;
          btn.onclick = () => {
            if (k === 'SHIFT') { shift = !shift; renderKeys(); }
            else if (k === 'CAPS') { caps = !caps; renderKeys(); }
            else if (k === '?123') { layer = 'sym'; renderKeys(); }
            else if (k === 'ABC') { layer = 'alpha'; renderKeys(); }
            else if (k === 'BKSP') backspace();
            else if (k === 'SPACE') insertText(' ');
            else if (k === 'ENTER') actionBar.querySelector('.kb-go').click();
            else {
              insertText(label);
              if (shift) { shift = false; renderKeys(); }
            }
          };
          rEl.appendChild(btn);
        });
        grid.appendChild(rEl);
      });
    };

    actionBar.querySelector('.kb-left').onclick = () => {
      const el = targetEl();
      const pos = Math.max(0, (el.selectionStart ?? 0) - 1);
      el.setSelectionRange?.(pos, pos);
    };
    actionBar.querySelector('.kb-right').onclick = () => {
      const el = targetEl();
      const pos = Math.min(el.value.length, (el.selectionStart ?? 0) + 1);
      el.setSelectionRange?.(pos, pos);
    };
    actionBar.querySelector('.kb-copy').onclick = () => {
      navigator.clipboard?.writeText(targetEl().value).catch(() => {});
      this.onToast('Copied text');
    };
    actionBar.querySelector('.kb-paste').onclick = async () => {
      try {
        const txt = await navigator.clipboard.readText();
        insertText(txt);
      } catch {
        this.onToast('Clipboard paste blocked by browser');
      }
    };
    actionBar.querySelector('.kb-mic').onclick = () => this.voice.toggleVoice(targetEl());
    actionBar.querySelector('.kb-clear').onclick = () => {
      const el = targetEl();
      el.value = '';
      preview.value = '';
      el.dispatchEvent(new Event('input', { bubbles: true }));
    };
    actionBar.querySelector('.kb-go').onclick = () => this.openBrowserUrl(targetEl().value);
    actionBar.querySelector('.kb-yt').onclick = () => this.openYouTubeUrl(targetEl().value);
    actionBar.querySelector('.kb-stk').onclick = () => this.openMarketSymbol(targetEl().value || 'NASDAQ:AAPL');

    renderKeys();
    return rec;
  }

  // ---------------- 6. CLOCK & BATTERY PANEL ----------------
  _buildClockPanel() {
    const body = document.createElement('div');
    body.className = 'panel-col center-col';
    body.innerHTML = `
      <div class="big-clock" id="p-clock-time">--:--:--</div>
      <div class="sub-label" id="p-clock-date">---</div>
      <div class="stat-pill" id="p-clock-bat">Battery: --%</div>
    `;
    const rec = this._createWindowShell('clock', 'Clock & Battery', 310, 210, body);
    const tEl = body.querySelector('#p-clock-time');
    const dEl = body.querySelector('#p-clock-date');
    const bEl = body.querySelector('#p-clock-bat');

    const refresh = () => {
      const now = new Date();
      tEl.textContent = now.toLocaleTimeString([], { hour: '2-digit', minute: '2-digit', second: '2-digit' });
      dEl.textContent = now.toLocaleDateString([], { weekday: 'short', month: 'short', day: 'numeric', year: 'numeric' });
    };
    refresh();
    setInterval(refresh, 1000);

    if (navigator.getBattery) {
      navigator.getBattery().then((bat) => {
        const upd = () => {
          bEl.textContent = `Battery: ${Math.round(bat.level * 100)}%${bat.charging ? ' (Charging)' : ''}`;
        };
        upd();
        bat.addEventListener('levelchange', upd);
        bat.addEventListener('chargingchange', upd);
      }).catch(() => {});
    }
    return rec;
  }

  // ---------------- 7. LIVE GEOLOCATION WEATHER PANEL ----------------
  _buildWeatherPanel() {
    const body = document.createElement('div');
    body.className = 'panel-col center-col';
    body.innerHTML = `
      <div class="wx-city">Location Needed</div>
      <div class="big-clock wx-temp">--°C</div>
      <div class="sub-label wx-desc">Tap Allow Location for live weather</div>
      <div class="stat-pill wx-extra">Wind: -- | Humidity: --</div>
      <button class="hud-btn primary wx-btn" data-xr-click>Allow Location</button>
    `;
    const rec = this._createWindowShell('weather', 'Live Weather', 330, 250, body);
    const cityEl = body.querySelector('.wx-city');
    const tempEl = body.querySelector('.wx-temp');
    const descEl = body.querySelector('.wx-desc');
    const extEl = body.querySelector('.wx-extra');

    const fetchWeather = () => {
      if (!navigator.geolocation) {
        descEl.textContent = 'Geolocation unavailable';
        return;
      }
      descEl.textContent = 'Locating...';
      navigator.geolocation.getCurrentPosition(
        async (pos) => {
          const { latitude: lat, longitude: lon } = pos.coords;
          try {
            const [wRes, gRes] = await Promise.all([
              fetch(`https://api.open-meteo.com/v1/forecast?latitude=${lat}&longitude=${lon}&current=temperature_2m,relative_humidity_2m,wind_speed_10m,weather_code`),
              fetch(`https://api.bigdata-cloud.net/data/reverse-geocode-client?latitude=${lat}&longitude=${lon}&localityLanguage=en`)
            ]);
            const wData = await wRes.json();
            const gData = await gRes.json();
            const c = wData.current || {};
            cityEl.textContent = gData.city || gData.locality || gData.principalSubdivision || 'Current Location';
            tempEl.textContent = `${Math.round(c.temperature_2m ?? 0)}°C`;
            descEl.textContent = WMO_MAP[c.weather_code] || 'Local Forecast';
            extEl.textContent = `Wind: ${c.wind_speed_10m ?? '--'} km/h · Hum: ${c.relative_humidity_2m ?? '--'}%`;
          } catch {
            cityEl.textContent = 'Offline / Error';
            descEl.textContent = 'Could not reach weather API';
          }
        },
        () => {
          cityEl.textContent = 'Permission Denied';
          descEl.textContent = 'Allow location in browser settings & retry';
        },
        { enableHighAccuracy: false, timeout: 8000 }
      );
    };

    body.querySelector('.wx-btn').onclick = fetchWeather;
    fetchWeather();
    return rec;
  }

  // ---------------- 8. HAND CONTROLS GUIDE PANEL ----------------
  _buildGuidePanel() {
    const body = document.createElement('div');
    body.className = 'panel-col guide-list';
    body.innerHTML = `
      <div><strong>Claw Hand (0.35s):</strong> Summon Anchored Radial Menu</div>
      <div><strong>Pinch (&lt;0.35):</strong> Click UI / Drag Frame / Resize Corner (⤡)</div>
      <div><strong>Point + Dwell (0.42s):</strong> Magnetic Radial Orb Selection</div>
      <div><strong>Empty Space Pinch + Vertical Drag (&gt;28px):</strong> Passthrough Dimmer</div>
      <div><strong>Hold Pinch (1.4s):</strong> Hands-Free Recenter View</div>
      <div><strong>Fist (0.28s):</strong> Close Radial Ring &amp; Menus</div>
      <div><strong>Fist + Thumb Swipe:</strong> Seek ±10s (L/R) or Volume (U/D)</div>
      <div><strong>1-Hand Corner / 2-Hand Spread:</strong> Resize Window / Cinema / 3D Object</div>
      <div><strong>Double-Pinch Panel:</strong> Focus / Unfocus Window</div>
      <div><strong>Hotkeys:</strong> Space Play · R Recenter · L Bed · V VR · T Theater · P Peek · B Voice</div>
    `;
    return this._createWindowShell('guide', 'XR Controls Guide', 440, 350, body);
  }

  // ---------------- 9. SPATIAL STICKY NOTES (UP TO 6) ----------------
  spawnStickyNote(saved = null) {
    const count = cfg.stickyNotes.length;
    if (!saved && count >= 6) {
      this.onToast('Max 6 sticky notes reached');
      return;
    }
    const colors = [
      { name: 'Yellow', bg: 'rgba(255, 224, 92, 0.92)', fg: '#1e1b08' },
      { name: 'Cyan', bg: 'rgba(94, 224, 255, 0.9)', fg: '#061a24' },
      { name: 'Pink', bg: 'rgba(255, 132, 188, 0.92)', fg: '#260616' },
      { name: 'Green', bg: 'rgba(125, 255, 138, 0.9)', fg: '#06210c' }
    ];
    const id = saved?.id || `note-${Date.now()}`;
    const colorIdx = saved?.colorIdx ?? (count % colors.length);
    const c = colors[colorIdx % colors.length];
    const layout = {
      yawOff: saved?.yawOff ?? ((count - 1) * 0.28),
      pitch: saved?.pitch ?? 0.12,
      dist: saved?.dist ?? 2.2,
      scale: saved?.scale ?? 0.85,
      opacity: 0.96,
      pinned: false,
      lazyFollow: false
    };

    if (!saved) {
      updateCfg({
        stickyNotes: [
          ...cfg.stickyNotes,
          { id, colorIdx, text: '', yawOff: layout.yawOff, pitch: layout.pitch, dist: layout.dist, scale: layout.scale }
        ]
      });
    }
    const rec = this._createStickyNoteWindow({ id, colorIdx, text: saved?.text || '', ...layout }, c);
    rec.open = true;
    rec.cssObj.visible = !cfg.sbsMode;
    rec.anchorGroup.visible = true;
  }

  _createStickyNoteWindow(noteData, palette = null) {
    const colors = [
      { bg: 'rgba(255, 224, 92, 0.92)', fg: '#1e1b08' },
      { bg: 'rgba(94, 224, 255, 0.9)', fg: '#061a24' },
      { bg: 'rgba(255, 132, 188, 0.92)', fg: '#260616' },
      { bg: 'rgba(125, 255, 138, 0.9)', fg: '#06210c' }
    ];
    const pal = palette || colors[(noteData.colorIdx || 0) % colors.length];

    const body = document.createElement('div');
    body.className = 'panel-col';
    body.innerHTML = `
      <textarea class="sticky-ta" style="background:${pal.bg};color:${pal.fg};" placeholder="Write or dictate note...">${noteData.text || ''}</textarea>
      <div class="btn-row compact">
        <button class="pill-btn st-kb" data-xr-click>Keyboard</button>
        <button class="pill-btn st-mic" data-xr-click>Voice Mic</button>
      </div>
    `;
    const rec = this._createWindowShell(noteData.id, 'Sticky Note', 280, 250, body, noteData);
    const ta = body.querySelector('.sticky-ta');
    ta.oninput = () => {
      const next = cfg.stickyNotes.map((n) => (n.id === noteData.id ? { ...n, text: ta.value } : n));
      updateCfg({ stickyNotes: next });
    };
    body.querySelector('.st-kb').onclick = () => {
      this.activeInput = ta;
      this.openPanel('keyboard');
    };
    body.querySelector('.st-mic').onclick = () => this.voice.toggleVoice(ta);
    return rec;
  }

  // ---------------- 10. UTILITY WIDGET (CALCULATOR + POMODORO TIMER) ----------------
  _buildUtilityPanel() {
    const body = document.createElement('div');
    body.className = 'panel-col';
    body.innerHTML = `
      <div class="util-tabs btn-row compact">
        <button class="pill-btn active" data-u="calc" data-xr-click>Calculator</button>
        <button class="pill-btn" data-u="timer" data-xr-click>Pomodoro / Timer</button>
      </div>
      <div class="u-calc">
        <input type="text" class="calc-disp" value="0" readonly />
        <div class="calc-grid"></div>
      </div>
      <div class="u-timer hidden center-col">
        <div class="big-clock tm-disp">25:00</div>
        <div class="btn-row compact">
          <button class="pill-btn tm-preset" data-m="25" data-xr-click>25m</button>
          <button class="pill-btn tm-preset" data-m="15" data-xr-click>15m</button>
          <button class="pill-btn tm-preset" data-m="5" data-xr-click>5m</button>
          <button class="pill-btn tm-add" data-xr-click>+1m</button>
        </div>
        <div class="btn-row">
          <button class="hud-btn primary tm-start" data-xr-click>Start</button>
          <button class="hud-btn tm-reset" data-xr-click>Reset</button>
        </div>
      </div>
    `;
    const rec = this._createWindowShell('utility', 'Calc & Timer', 320, 355, body);

    const calcPane = body.querySelector('.u-calc');
    const timerPane = body.querySelector('.u-timer');
    body.querySelectorAll('.util-tabs .pill-btn').forEach((b) => {
      b.onclick = () => {
        body.querySelectorAll('.util-tabs .pill-btn').forEach((x) => x.classList.toggle('active', x === b));
        calcPane.classList.toggle('hidden', b.dataset.u !== 'calc');
        timerPane.classList.toggle('hidden', b.dataset.u !== 'timer');
      };
    });

    // Safe Calculator Evaluator (no eval)
    const disp = body.querySelector('.calc-disp');
    let expr = '';
    const keys = ['7', '8', '9', '/', '4', '5', '6', '*', '1', '2', '3', '-', '0', '.', '=', '+', 'C', '⌫'];
    const cGrid = body.querySelector('.calc-grid');
    keys.forEach((k) => {
      const btn = document.createElement('button');
      btn.className = 'kb-key';
      btn.textContent = k;
      btn.setAttribute('data-xr-click', '');
      btn.onclick = () => {
        this.voice.playKeyClick();
        if (k === 'C') { expr = ''; disp.value = '0'; }
        else if (k === '⌫') { expr = expr.slice(0, -1); disp.value = expr || '0'; }
        else if (k === '=') {
          try {
            const tokens = expr.match(/(\d+\.?\d*|\.\d+|[+\-*/])/g) || [];
            if (tokens.length) {
              // Shunting-free simple left-to-right MDAS precedence
              const vals = [];
              const ops = [];
              const applyOp = () => {
                const b = vals.pop();
                const a = vals.pop();
                const op = ops.pop();
                if (op === '+') vals.push(a + b);
                else if (op === '-') vals.push(a - b);
                else if (op === '*') vals.push(a * b);
                else if (op === '/') vals.push(b === 0 ? 0 : a / b);
              };
              const prec = (o) => (o === '*' || o === '/' ? 2 : 1);
              for (const tk of tokens) {
                if ('+-*/'.includes(tk)) {
                  while (ops.length && prec(ops[ops.length - 1]) >= prec(tk)) applyOp();
                  ops.push(tk);
                } else {
                  vals.push(parseFloat(tk));
                }
              }
              while (ops.length) applyOp();
              expr = String(+(vals[0] ?? 0).toFixed(6));
              disp.value = expr;
            }
          } catch { disp.value = 'Err'; expr = ''; }
        } else {
          expr += k;
          disp.value = expr;
        }
      };
      cGrid.appendChild(btn);
    });

    // Pomodoro / Countdown Timer
    let remSec = 25 * 60;
    let running = false;
    let timerIv = 0;
    const tmDisp = body.querySelector('.tm-disp');
    const tmStart = body.querySelector('.tm-start');
    const drawTimer = () => {
      const m = String(Math.floor(remSec / 60)).padStart(2, '0');
      const s = String(remSec % 60).padStart(2, '0');
      tmDisp.textContent = `${m}:${s}`;
    };
    body.querySelectorAll('.tm-preset').forEach((b) => {
      b.onclick = () => {
        running = false;
        clearInterval(timerIv);
        tmStart.textContent = 'Start';
        remSec = parseInt(b.dataset.m, 10) * 60;
        drawTimer();
      };
    });
    body.querySelector('.tm-add').onclick = () => { remSec += 60; drawTimer(); };
    tmStart.onclick = () => {
      if (running) {
        running = false;
        clearInterval(timerIv);
        tmStart.textContent = 'Start';
      } else {
        running = true;
        tmStart.textContent = 'Pause';
        timerIv = setInterval(() => {
          if (remSec > 0) {
            remSec--;
            drawTimer();
          } else {
            running = false;
            clearInterval(timerIv);
            tmStart.textContent = 'Start';
            this.voice.playChime();
            this.onToast('Timer Complete!');
          }
        }, 1000);
      }
    };
    body.querySelector('.tm-reset').onclick = () => {
      running = false;
      clearInterval(timerIv);
      tmStart.textContent = 'Start';
      remSec = 25 * 60;
      drawTimer();
    };
    return rec;
  }

  // ---------------- 11. 360° & 3D SBS PHOTO VIEWER (WEBGL + PANEL) ----------------
  _initPhotoStage() {
    this.photoList = []; // { name, url }
    this.photoIdx = 0;
    this.photoMode = '2D'; // '2D' | 'SBS' | '360'
    this.photoZoom = 1.0;
    this.photoSlideshow = false;
    this.lastSlideMs = 0;
    this.photoTex = null;

    this.photoMat = new THREE.ShaderMaterial({
      uniforms: {
        uMap: { value: null },
        uEye: { value: 0 },
        uSbs: { value: 0 }
      },
      vertexShader: `
        varying vec2 vUv;
        void main() {
          vUv = uv;
          gl_Position = projectionMatrix * modelViewMatrix * vec4(position, 1.0);
        }
      `,
      fragmentShader: `
        uniform sampler2D uMap;
        uniform float uEye;
        uniform float uSbs;
        varying vec2 vUv;
        void main() {
          vec2 uv = vUv;
          if (uSbs > 0.5) {
            uv.x = uv.x * 0.5 + uEye * 0.5;
          }
          gl_FragColor = texture2D(uMap, uv);
        }
      `,
      side: THREE.DoubleSide
    });
    this.photoMesh = new THREE.Mesh(new THREE.PlaneGeometry(1, 1), this.photoMat);
    this.photoMesh.visible = false;
    this.engine.scene.add(this.photoMesh);
  }

  setPhotoEye(eyeIdx) {
    if (this.photoMesh.visible) {
      this.photoMat.uniforms.uEye.value = eyeIdx;
    }
  }

  _showPhotoIndex(idx) {
    if (!this.photoList.length) return;
    this.photoIdx = (idx + this.photoList.length) % this.photoList.length;
    const item = this.photoList[this.photoIdx];
    const loader = new THREE.TextureLoader();
    loader.load(item.url, (tex) => {
      if (this.photoTex) this.photoTex.dispose();
      tex.colorSpace = THREE.SRGBColorSpace;
      this.photoTex = tex;
      this.photoMat.uniforms.uMap.value = tex;
      this._rebuildPhotoMesh();
      this.onToast(`Photo ${this.photoIdx + 1}/${this.photoList.length}: ${item.name}`);
    });
  }

  _rebuildPhotoMesh() {
    if (!this.photoTex) return;
    this.photoMesh.geometry.dispose();
    this.photoMat.uniforms.uSbs.value = this.photoMode === 'SBS' ? 1.0 : 0.0;

    if (this.photoMode === '360') {
      const geo = new THREE.SphereGeometry(22, 42, 28);
      geo.scale(-1, 1, 1);
      this.photoMesh.geometry = geo;
      this.photoMesh.position.set(0, 0, 0);
      this.photoMesh.scale.setScalar(1);
    } else {
      const img = this.photoTex.image;
      let aspect = (img?.width || 16) / Math.max(1, img?.height || 9);
      if (this.photoMode === 'SBS') aspect *= 0.5;
      const h = 1.9 * this.photoZoom;
      const w = h * aspect;
      const radius = 3.2;
      const theta = Math.min(Math.PI * 0.8, w / radius);
      const geo = new THREE.CylinderGeometry(radius, radius, h, 32, 1, true, Math.PI - theta * 0.5, theta);
      geo.scale(-1, 1, 1);
      this.photoMesh.geometry = geo;
      this.photoMesh.position.set(0, 0, -3.2 + radius);
      this.photoMesh.scale.setScalar(1);
    }
    this.photoMesh.visible = true;
  }

  _updatePhotoSlideshow(nowMs) {
    if (!this.photoSlideshow || !this.photoMesh.visible || this.photoList.length < 2) return;
    if (nowMs - this.lastSlideMs > 4000) {
      this.lastSlideMs = nowMs;
      this._showPhotoIndex(this.photoIdx + 1);
    }
  }

  _buildPhotoPanel() {
    const body = document.createElement('div');
    body.className = 'panel-col';
    body.innerHTML = `
      <div class="btn-row">
        <button class="hud-btn primary ph-pick" data-xr-click>Open Photos (Multi)</button>
        <button class="hud-btn ph-prev" data-xr-click>Prev</button>
        <button class="hud-btn ph-next" data-xr-click>Next</button>
      </div>
      <div class="btn-row compact">
        <button class="pill-btn active ph-mode" data-m="2D" data-xr-click>2D Curved</button>
        <button class="pill-btn ph-mode" data-m="SBS" data-xr-click>3D SBS</button>
        <button class="pill-btn ph-mode" data-m="360" data-xr-click>360° Dome</button>
        <button class="pill-btn ph-slide" data-xr-click>Slideshow</button>
        <button class="pill-btn ph-hide" data-xr-click>Hide Stage</button>
      </div>
      <label class="slider-lbl">Zoom <span class="ph-zval">1.0x</span>
        <input class="ph-zoom" type="range" min="0.6" max="2.5" step="0.1" value="1.0" />
      </label>
    `;
    const rec = this._createWindowShell('photos', '360° & 3D Photo Viewer', 430, 240, body);
    const fileInp = document.getElementById('file-photos');

    body.querySelector('.ph-pick').onclick = () => fileInp.click();
    fileInp.onchange = (e) => {
      const files = Array.from(e.target.files || []);
      if (!files.length) return;
      this.photoList.forEach((p) => URL.revokeObjectURL(p.url));
      this.photoList = files.map((f) => ({ name: f.name, url: URL.createObjectURL(f) }));
      if (/360|equi/i.test(files[0].name)) this.photoMode = '360';
      else if (/sbs|3d/i.test(files[0].name)) this.photoMode = 'SBS';
      this._showPhotoIndex(0);
      e.target.value = '';
    };

    body.querySelector('.ph-prev').onclick = () => this._showPhotoIndex(this.photoIdx - 1);
    body.querySelector('.ph-next').onclick = () => this._showPhotoIndex(this.photoIdx + 1);
    body.querySelectorAll('.ph-mode').forEach((b) => {
      b.onclick = () => {
        body.querySelectorAll('.ph-mode').forEach((x) => x.classList.toggle('active', x === b));
        this.photoMode = b.dataset.m;
        this._rebuildPhotoMesh();
      };
    });
    body.querySelector('.ph-slide').onclick = (e) => {
      this.photoSlideshow = !this.photoSlideshow;
      this.lastSlideMs = performance.now();
      e.currentTarget.classList.toggle('active', this.photoSlideshow);
    };
    body.querySelector('.ph-hide').onclick = () => {
      this.photoMesh.visible = false;
      this.photoSlideshow = false;
    };
    body.querySelector('.ph-zoom').oninput = (e) => {
      this.photoZoom = parseFloat(e.target.value);
      body.querySelector('.ph-zval').textContent = `${this.photoZoom.toFixed(1)}x`;
      this._rebuildPhotoMesh();
    };
    return rec;
  }
}
