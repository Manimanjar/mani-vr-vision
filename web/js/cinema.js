import * as THREE from 'three';
import { cfg, updateCfg, saveResumeTime, getResumeTime } from './state.js';

const EQ_FREQS = [60, 230, 910, 3600, 14000];
const EQ_PRESETS = {
  cinema: [3.5, 1.5, 0.0, 2.5, 3.0],
  voice: [-3.0, -1.0, 4.5, 4.0, 1.0],
  bass: [7.0, 4.5, 0.0, 0.5, 1.0],
  flat: [0.0, 0.0, 0.0, 0.0, 0.0]
};

const PROJECTION_MODE_INT = {
  CURVED_IMAX: 0,
  FLAT_2D: 0,
  SBS_3D: 1,
  OU_3D: 2,
  VR_180: 3,
  VR_360: 4
};

function parseTimestamp(str) {
  const clean = str.trim().replace(',', '.');
  const parts = clean.split(':');
  if (parts.length === 3) {
    return parseFloat(parts[0]) * 3600 + parseFloat(parts[1]) * 60 + parseFloat(parts[2]);
  }
  if (parts.length === 2) {
    return parseFloat(parts[0]) * 60 + parseFloat(parts[1]);
  }
  return parseFloat(clean) || 0;
}

export function parseSubtitles(rawText) {
  const text = rawText.replace(/\r\n/g, '\n').replace(/\r/g, '\n').replace(/^\uFEFF/, '');
  const blocks = text.split(/\n{2,}/);
  const cues = [];
  for (const block of blocks) {
    const lines = block.trim().split('\n');
    if (!lines.length) continue;
    const timeLineIdx = lines.findIndex((l) => l.includes('-->'));
    if (timeLineIdx === -1) continue;
    const [startStr, endStrRaw] = lines[timeLineIdx].split('-->');
    const endStr = endStrRaw.trim().split(/\s+/)[0];
    const start = parseTimestamp(startStr);
    const end = parseTimestamp(endStr);
    const cueText = lines
      .slice(timeLineIdx + 1)
      .join('\n')
      .replace(/<[^>]+>/g, '')
      .trim();
    if (cueText && Number.isFinite(start) && Number.isFinite(end)) {
      cues.push({ start, end, text: cueText });
    }
  }
  cues.sort((a, b) => a.start - b.start);
  return cues;
}

export function detect3DFormat(nameOrUrl) {
  const s = (nameOrUrl || '').toLowerCase();
  if (/(^|[\W_])(360|equirect|vr360)([\W_]|$)/.test(s)) return 'VR_360';
  if (/(^|[\W_])(180|vr180|lr180)([\W_]|$)/.test(s)) return 'VR_180';
  if (/(^|[\W_])(hsbs|sbs|3d[-_]?sbs|half[-_]?sbs|lr)([\W_]|$)/.test(s)) return 'SBS_3D';
  if (/(^|[\W_])(ou|hou|tb|tab|top[-_]?bottom|over[-_]?under)([\W_]|$)/.test(s)) return 'OU_3D';
  return 'CURVED_IMAX';
}

export class CinemaPlayer {
  constructor({ engine, videoEl, onToast, onMediaLoaded, onTimeUpdate, onPlayStateChange, onSleepTrigger }) {
    this.engine = engine;
    this.video = videoEl;
    this.onToast = onToast || (() => {});
    this.onMediaLoaded = onMediaLoaded || (() => {});
    this.onTimeUpdate = onTimeUpdate || (() => {});
    this.onPlayStateChange = onPlayStateChange || (() => {});
    this.onSleepTrigger = onSleepTrigger || (() => {});

    this.engine.setCinemaVideoElement(this.video);

    this.group = new THREE.Group();
    this.engine.scene.add(this.group);

    this.videoTexture = new THREE.VideoTexture(this.video);
    this.videoTexture.colorSpace = THREE.SRGBColorSpace;
    this.videoTexture.minFilter = THREE.LinearFilter;
    this.videoTexture.magFilter = THREE.LinearFilter;

    this.shaderMat = new THREE.ShaderMaterial({
      uniforms: {
        uMap: { value: this.videoTexture },
        uEye: { value: 0.0 },
        uMode: { value: 0 },
        uEyeSwap: { value: 0.0 },
        uForce2D: { value: 0.0 },
        uContrast: { value: cfg.contrast },
        uSaturation: { value: cfg.saturation },
        uGamma: { value: cfg.gamma },
        uUvScale: { value: new THREE.Vector2(1, 1) },
        uUvOffset: { value: new THREE.Vector2(0, 0) }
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
        uniform int uMode;
        uniform float uEyeSwap;
        uniform float uForce2D;
        uniform float uContrast;
        uniform float uSaturation;
        uniform float uGamma;
        uniform vec2 uUvScale;
        uniform vec2 uUvOffset;
        varying vec2 vUv;

        void main() {
          vec2 uv = vUv * uUvScale + uUvOffset;
          float eye = uForce2D > 0.5 ? 0.0 : abs(uEye - uEyeSwap);

          if (uMode == 1 || uMode == 3) {
            // SBS 3D or VR180 SBS
            uv.x = uv.x * 0.5 + eye * 0.5;
          } else if (uMode == 2) {
            // Over-Under 3D
            uv.y = uv.y * 0.5 + (1.0 - eye) * 0.5;
          }

          vec4 tex = texture2D(uMap, clamp(uv, 0.001, 0.999));
          vec3 col = pow(max(tex.rgb, vec3(0.0)), vec3(1.0 / max(0.2, uGamma)));
          col = (col - 0.5) * uContrast + 0.5;
          float luma = dot(col, vec3(0.2126, 0.7152, 0.0722));
          col = mix(vec3(luma), col, uSaturation);
          gl_FragColor = vec4(clamp(col, 0.0, 1.0), 1.0);
        }
      `,
      side: THREE.DoubleSide
    });

    this.screenMesh = new THREE.Mesh(new THREE.PlaneGeometry(1, 1), this.shaderMat);
    this.screenMesh.visible = false;
    this.group.add(this.screenMesh);

    // Subtle dark backing bezel for curved/flat screen
    this.backdropMesh = new THREE.Mesh(
      new THREE.PlaneGeometry(1, 1),
      new THREE.MeshBasicMaterial({ color: 0x02040a, side: THREE.DoubleSide })
    );
    this.backdropMesh.visible = false;
    this.group.add(this.backdropMesh);

    // Subtitle canvas + mesh
    this.subCanvas = document.createElement('canvas');
    this.subCanvas.width = 1024;
    this.subCanvas.height = 256;
    this.subCtx = this.subCanvas.getContext('2d');
    this.subTexture = new THREE.CanvasTexture(this.subCanvas);
    this.subTexture.colorSpace = THREE.SRGBColorSpace;
    this.subMesh = new THREE.Mesh(
      new THREE.PlaneGeometry(2.8, 0.7),
      new THREE.MeshBasicMaterial({ map: this.subTexture, transparent: true, depthWrite: false })
    );
    this.subMesh.visible = false;
    this.group.add(this.subMesh);

    // Playback, Resume, A-B Loop & Sleep State
    this.mediaKey = '';
    this.hasMedia = false;
    this.objectUrl = null;
    this.hlsInstance = null;
    this.lastResumeSaveMs = 0;

    this.loopA = null;
    this.loopB = null;
    this.sleepMode = '0'; // '0' | minutes string | 'end'
    this.sleepDeadlineMs = 0;
    this.sleepingFade = false;
    this.sleepFadeStartMs = 0;

    // Subtitles state
    this.cues = [];
    this.lastSubText = null;
    this.lastSubStyleKey = '';

    // Web Audio Pro Engine
    this.audioCtx = null;
    this.audioSource = null;
    this.eqNodes = [];
    this.bassNode = null;
    this.gainNode = null;
    this.audioConnected = false;

    this._bindVideoEvents();
  }

  _bindVideoEvents() {
    this.video.addEventListener('loadedmetadata', () => {
      this.hasMedia = true;
      this.screenMesh.visible = true;
      this.rebuildGeometry();
      this.video.playbackRate = cfg.playbackRate;
      const savedPos = getResumeTime(this.mediaKey);
      this.onMediaLoaded({
        mediaKey: this.mediaKey,
        duration: this.video.duration || 0,
        savedPos
      });
    });

    this.video.addEventListener('play', () => {
      this.ensureAudioContext();
      this.onPlayStateChange(true);
    });

    this.video.addEventListener('pause', () => {
      if (this.mediaKey && this.video.currentTime > 2) {
        saveResumeTime(this.mediaKey, this.video.currentTime);
      }
      this.onPlayStateChange(false);
    });

    this.video.addEventListener('ended', () => {
      if (this.sleepMode === 'end') {
        this._triggerSleep();
      }
      this.onPlayStateChange(false);
    });
  }

  ensureAudioContext() {
    try {
      if (!this.audioCtx) {
        const AC = window.AudioContext || window.webkitAudioContext;
        if (!AC) return;
        this.audioCtx = new AC();
        this.audioSource = this.audioCtx.createMediaElementSource(this.video);

        this.eqNodes = EQ_FREQS.map((freq, idx) => {
          const f = this.audioCtx.createBiquadFilter();
          f.type = idx === 0 ? 'lowshelf' : idx === EQ_FREQS.length - 1 ? 'highshelf' : 'peaking';
          f.frequency.value = freq;
          f.Q.value = 1.1;
          return f;
        });

        this.bassNode = this.audioCtx.createBiquadFilter();
        this.bassNode.type = 'lowshelf';
        this.bassNode.frequency.value = 80;

        this.gainNode = this.audioCtx.createGain();

        let chain = this.audioSource;
        for (const node of this.eqNodes) {
          chain.connect(node);
          chain = node;
        }
        chain.connect(this.bassNode);
        this.bassNode.connect(this.gainNode);
        this.gainNode.connect(this.audioCtx.destination);
        this.audioConnected = true;
        this.syncAudioConfig();
      }
      if (this.audioCtx.state === 'suspended') {
        this.audioCtx.resume();
      }
    } catch {
      // Fallback gracefully to native element audio
    }
  }

  syncAudioConfig() {
    if (!this.audioConnected) return;
    const gains = EQ_PRESETS[cfg.eqPreset] || EQ_PRESETS.flat;
    for (let i = 0; i < this.eqNodes.length; i++) {
      this.eqNodes[i].gain.value = gains[i];
    }
    this.bassNode.gain.value = cfg.bassBoost;
    this.gainNode.gain.value = cfg.volumeBoost;
  }

  async loadLocalFile(file) {
    if (!file) return;
    this._cleanupSource();
    this.mediaKey = `file:${file.name}:${file.size}`;
    this.objectUrl = URL.createObjectURL(file);
    this.video.crossOrigin = 'anonymous';
    this.video.src = this.objectUrl;

    const detected = detect3DFormat(file.name);
    updateCfg({ projection: detected });
    this.onToast(`Loaded ${file.name} (${detected.replace('_', ' ')})`);

    this.ensureAudioContext();
    try {
      await this.video.play();
    } catch {
      this.onToast('Tap Play to start video');
    }
  }

  async loadStreamUrl(url) {
    const clean = (url || '').trim();
    if (!clean) return;
    this._cleanupSource();
    this.mediaKey = `url:${clean}`;
    const detected = detect3DFormat(clean);
    updateCfg({ projection: detected });

    const isHls = /\.m3u8(\?|$)/i.test(clean);
    if (isHls && !this.video.canPlayType('application/vnd.apple.mpegurl')) {
      try {
        const mod = await import('https://cdn.jsdelivr.net/npm/hls.js@1.5.15/dist/hls.mjs');
        const Hls = mod.default;
        if (Hls && Hls.isSupported()) {
          this.hlsInstance = new Hls({ enableWorker: true });
          this.hlsInstance.loadSource(clean);
          this.hlsInstance.attachMedia(this.video);
          this.ensureAudioContext();
          this.hlsInstance.on(Hls.Events.MANIFEST_PARSED, () => {
            this.video.play().catch(() => {});
          });
          this.onToast('Streaming HLS feed');
          return;
        }
      } catch {
        this.onToast('HLS loader failed; trying native playback');
      }
    }

    this.video.crossOrigin = 'anonymous';
    this.video.src = clean;
    this.ensureAudioContext();
    try {
      await this.video.play();
    } catch {
      // Retry without CORS attribute if remote server omits ACAO headers
      this.video.removeAttribute('crossorigin');
      this.video.src = clean;
      this.video.play().catch(() => this.onToast('Tap Play to start stream'));
    }
  }

  _cleanupSource() {
    this.loopA = null;
    this.loopB = null;
    if (this.hlsInstance) {
      this.hlsInstance.destroy();
      this.hlsInstance = null;
    }
    if (this.objectUrl) {
      URL.revokeObjectURL(this.objectUrl);
      this.objectUrl = null;
    }
  }

  loadSubtitlesText(text, label = 'Subtitles') {
    this.cues = parseSubtitles(text);
    this.lastSubText = null;
    this.onToast(`Loaded ${this.cues.length} cues (${label})`);
  }

  clearSubtitles() {
    this.cues = [];
    this.lastSubText = null;
    this.subMesh.visible = false;
  }

  togglePlayPause() {
    if (!this.hasMedia) return false;
    this.ensureAudioContext();
    if (this.video.paused) {
      this.video.play().catch(() => {});
      return true;
    }
    this.video.pause();
    return false;
  }

  play() {
    if (!this.hasMedia) return;
    this.ensureAudioContext();
    this.video.play().catch(() => {});
  }

  pause() {
    if (!this.hasMedia) return;
    this.video.pause();
  }

  seekBy(deltaSec) {
    if (!this.hasMedia || !Number.isFinite(this.video.duration)) return;
    this.video.currentTime = Math.max(0, Math.min(this.video.duration, this.video.currentTime + deltaSec));
  }

  seekToFraction(frac) {
    if (!this.hasMedia || !Number.isFinite(this.video.duration)) return;
    this.video.currentTime = Math.max(0, Math.min(this.video.duration, frac * this.video.duration));
  }

  setLoopPoint(which) {
    if (!this.hasMedia) return;
    const t = this.video.currentTime;
    if (which === 'A') {
      this.loopA = t;
      if (this.loopB !== null && this.loopB <= this.loopA) this.loopB = null;
    } else if (which === 'B') {
      this.loopB = t;
      if (this.loopA === null || this.loopB <= this.loopA) {
        this.loopA = Math.max(0, this.loopB - 5);
      }
    } else {
      this.loopA = null;
      this.loopB = null;
    }
  }

  setSleepTimer(mode) {
    this.sleepMode = String(mode);
    this.sleepingFade = false;
    if (mode === '0' || mode === 'end') {
      this.sleepDeadlineMs = 0;
    } else {
      const mins = parseFloat(mode);
      this.sleepDeadlineMs = performance.now() + mins * 60 * 1000;
    }
  }

  _triggerSleep() {
    this.pause();
    this.sleepingFade = true;
    this.sleepFadeStartMs = performance.now();
    this.sleepDeadlineMs = 0;
    this.sleepMode = '0';
    this.onSleepTrigger();
  }

  syncUniforms() {
    const u = this.shaderMat.uniforms;
    u.uMode.value = PROJECTION_MODE_INT[cfg.projection] ?? 0;
    u.uEyeSwap.value = cfg.eyeSwap ? 1.0 : 0.0;
    u.uForce2D.value = cfg.force2D ? 1.0 : 0.0;
    u.uContrast.value = cfg.contrast;
    u.uSaturation.value = cfg.saturation;
    u.uGamma.value = cfg.gamma;
    this.video.playbackRate = cfg.playbackRate;
    this._updateAspectUv();
  }

  setEye(eyeIndex) {
    this.shaderMat.uniforms.uEye.value = eyeIndex;
  }

  _updateAspectUv() {
    const u = this.shaderMat.uniforms;
    const vw = this.video.videoWidth || 16;
    const vh = this.video.videoHeight || 9;
    let srcRatio = vw / Math.max(1, vh);
    if (cfg.projection === 'SBS_3D') srcRatio *= 0.5;
    if (cfg.projection === 'OU_3D') srcRatio *= 2.0;

    let targetRatio = srcRatio;
    if (cfg.aspect === '16:9') targetRatio = 16 / 9;
    else if (cfg.aspect === '21:9') targetRatio = 21 / 9;
    else if (cfg.aspect === '4:3') targetRatio = 4 / 3;
    else if (cfg.aspect === 'FILL') targetRatio = 2.0;

    u.uUvScale.value.set(1, 1);
    u.uUvOffset.value.set(0, 0);
    if (cfg.aspect !== 'AUTO' && cfg.aspect !== 'FILL') {
      if (srcRatio > targetRatio) {
        const s = targetRatio / srcRatio;
        u.uUvScale.value.set(s, 1);
        u.uUvOffset.value.set((1 - s) * 0.5, 0);
      } else {
        const s = srcRatio / targetRatio;
        u.uUvScale.value.set(1, s);
        u.uUvOffset.value.set(0, (1 - s) * 0.5);
      }
    }
    return targetRatio;
  }

  rebuildGeometry() {
    const proj = cfg.projection;
    const aspect = this._updateAspectUv();
    this.screenMesh.geometry.dispose();
    this.backdropMesh.geometry.dispose();

    if (proj === 'VR_360' || proj === 'VR_180') {
      const is180 = proj === 'VR_180';
      const phiStart = is180 ? Math.PI : 0;
      const phiLength = is180 ? Math.PI : Math.PI * 2;
      const geo = new THREE.SphereGeometry(24, 48, 32, phiStart, phiLength, 0, Math.PI);
      geo.scale(-1, 1, 1);
      this.screenMesh.geometry = geo;
      this.screenMesh.position.set(0, 0, 0);
      this.screenMesh.scale.set(1, 1, 1);
      this.backdropMesh.visible = false;
    } else {
      const baseHeight = 2.05 * cfg.screenSize;
      const width = baseHeight * aspect;
      const useCurve = proj === 'FLAT_2D' ? 0 : cfg.curve;

      if (useCurve < 0.03) {
        this.screenMesh.geometry = new THREE.PlaneGeometry(width, baseHeight, 1, 1);
        this.backdropMesh.geometry = new THREE.PlaneGeometry(width + 0.14, baseHeight + 0.14, 1, 1);
        this.screenMesh.position.set(0, 0, -cfg.distance);
        this.backdropMesh.position.set(0, 0, -cfg.distance - 0.03);
      } else {
        const radius = Math.max(1.8, (width / (useCurve * 1.45)));
        const thetaLen = width / radius;
        const geo = new THREE.CylinderGeometry(
          radius,
          radius,
          baseHeight,
          36,
          1,
          true,
          Math.PI - thetaLen * 0.5,
          thetaLen
        );
        geo.scale(-1, 1, 1);
        this.screenMesh.geometry = geo;
        const centerZ = -cfg.distance + radius;
        this.screenMesh.position.set(0, 0, centerZ);

        const bgGeo = new THREE.CylinderGeometry(
          radius + 0.05,
          radius + 0.05,
          baseHeight + 0.12,
          36,
          1,
          true,
          Math.PI - (thetaLen + 0.05) * 0.5,
          thetaLen + 0.05
        );
        bgGeo.scale(-1, 1, 1);
        this.backdropMesh.geometry = bgGeo;
        this.backdropMesh.position.set(0, 0, centerZ);
      }
      this.screenMesh.scale.set(1, 1, 1);
      this.backdropMesh.visible = this.hasMedia;
    }

    // Position subtitle plane cleanly beneath screen bottom
    const subY = -1.15 * cfg.screenSize + cfg.subOffsetY * 1.4;
    this.subMesh.position.set(0, subY, -Math.max(1.4, cfg.distance - 0.18));
    this.syncUniforms();
  }

  hitTestCinema(raycaster) {
    if (!this.hasMedia || !this.screenMesh.visible) return false;
    if (cfg.projection === 'VR_360' || cfg.projection === 'VR_180') return false;
    const hits = raycaster.intersectObject(this.screenMesh, false);
    return hits.length > 0;
  }

  _updateSubtitles(t) {
    if (!this.cues.length || !this.hasMedia) {
      this.subMesh.visible = false;
      return;
    }
    const syncTime = t + cfg.subSyncSec + cfg.btLatencyMs * 0.001;
    let activeText = '';
    for (let i = 0; i < this.cues.length; i++) {
      const c = this.cues[i];
      if (syncTime >= c.start && syncTime <= c.end) {
        activeText = c.text;
        break;
      }
      if (c.start > syncTime) break;
    }

    const styleKey = `${cfg.subFontSize}|${cfg.subBoxOpacity}`;
    if (activeText === this.lastSubText && styleKey === this.lastSubStyleKey) {
      this.subMesh.visible = Boolean(activeText);
      return;
    }

    this.lastSubText = activeText;
    this.lastSubStyleKey = styleKey;

    if (!activeText) {
      this.subMesh.visible = false;
      return;
    }

    const ctx = this.subCtx;
    const W = this.subCanvas.width;
    const H = this.subCanvas.height;
    ctx.clearRect(0, 0, W, H);

    const fontPx = Math.round(cfg.subFontSize * 1.45);
    ctx.font = `700 ${fontPx}px system-ui, -apple-system, sans-serif`;
    ctx.textAlign = 'center';
    ctx.textBaseline = 'middle';

    const lines = activeText.split('\n').slice(0, 3);
    const lineH = fontPx * 1.25;
    let maxW = 0;
    for (const ln of lines) {
      maxW = Math.max(maxW, ctx.measureText(ln).width);
    }

    const boxW = Math.min(W - 40, maxW + 48);
    const boxH = lines.length * lineH + 26;
    const bx = (W - boxW) * 0.5;
    const by = (H - boxH) * 0.5;

    if (cfg.subBoxOpacity > 0.01) {
      ctx.fillStyle = `rgba(4, 8, 18, ${cfg.subBoxOpacity.toFixed(2)})`;
      ctx.beginPath();
      ctx.roundRect(bx, by, boxW, boxH, 16);
      ctx.fill();
    }

    ctx.lineWidth = 6;
    ctx.strokeStyle = 'rgba(0, 0, 0, 0.92)';
    ctx.fillStyle = '#ffffff';

    const startY = H * 0.5 - ((lines.length - 1) * lineH) * 0.5;
    for (let i = 0; i < lines.length; i++) {
      const ly = startY + i * lineH;
      ctx.strokeText(lines[i], W * 0.5, ly);
      ctx.fillText(lines[i], W * 0.5, ly);
    }

    this.subTexture.needsUpdate = true;
    this.subMesh.visible = true;
  }

  update(nowMs) {
    if (!this.hasMedia) return;
    const cur = this.video.currentTime;
    const dur = this.video.duration || 0;

    // A-B Loop
    if (this.loopA !== null && this.loopB !== null && cur >= this.loopB) {
      this.video.currentTime = this.loopA;
    }

    // Periodic resume save (every 5s while playing)
    if (!this.video.paused && nowMs - this.lastResumeSaveMs > 5000 && cur > 2) {
      this.lastResumeSaveMs = nowMs;
      saveResumeTime(this.mediaKey, cur);
    }

    // Sleep timer countdown
    if (this.sleepDeadlineMs > 0 && nowMs >= this.sleepDeadlineMs) {
      this._triggerSleep();
    }

    // Smooth fade to 0% AMOLED black on sleep trigger
    if (this.sleepingFade) {
      const p = Math.min(1, (nowMs - this.sleepFadeStartMs) / 2500);
      this.engine.applyEyeComfort(cfg.brightness * (1 - p));
      if (p >= 1) this.sleepingFade = false;
    }

    this._updateSubtitles(cur);
    this.onTimeUpdate(cur, dur);
  }
}
