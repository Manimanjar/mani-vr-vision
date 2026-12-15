import * as THREE from 'three';
import { CSS3DRenderer, CSS3DObject } from 'three/addons/renderers/CSS3DRenderer.js';
import { cfg, updateCfg } from './state.js';

// Pre-allocated scratch math objects (ZERO allocations inside requestAnimationFrame)
const _v1 = new THREE.Vector3();
const _v2 = new THREE.Vector3();
const _xAxis = new THREE.Vector3(1, 0, 0);
const _yAxis = new THREE.Vector3(0, 1, 0);
const _zAxis = new THREE.Vector3(0, 0, 1);
const _eDevice = new THREE.Euler(0, 0, 0, 'YXZ');
const _eManual = new THREE.Euler(0, 0, 0, 'YXZ');
const _qDevice = new THREE.Quaternion();
const _qOrient = new THREE.Quaternion();
const _qScreenMinus90 = new THREE.Quaternion().setFromAxisAngle(_xAxis, -Math.PI / 2);
const _qYawOffset = new THREE.Quaternion();
const _qLyingBaseInv = new THREE.Quaternion();
const _qManual = new THREE.Quaternion();
const _qTarget = new THREE.Quaternion();
const _colAmbilight = new THREE.Color(0.18, 0.42, 0.65);
const _colTarget = new THREE.Color(0.18, 0.42, 0.65);
const _ambilightBuf = new Uint8Array(4 * 4 * 4);

const DEG2RAD = Math.PI / 180;

export class XREngine {
  constructor({ glCanvas, css3dStage, camVideo, comfortEl, vignetteEl }) {
    this.glCanvas = glCanvas;
    this.css3dStage = css3dStage;
    this.camVideo = camVideo;
    this.comfortEl = comfortEl;
    this.vignetteEl = vignetteEl;

    this.width = window.innerWidth;
    this.height = window.innerHeight;
    this.dpr = Math.min(window.devicePixelRatio || 1, 1.25);

    this.renderer = new THREE.WebGLRenderer({
      canvas: glCanvas,
      alpha: true,
      antialias: true,
      powerPreference: 'high-performance'
    });
    this.renderer.setPixelRatio(this.dpr);
    this.renderer.setSize(this.width, this.height, false);
    this.renderer.outputColorSpace = THREE.SRGBColorSpace;
    this.renderer.setClearColor(0x000000, 0);

    this.cssRenderer = new CSS3DRenderer();
    this.cssRenderer.setSize(this.width, this.height);
    this.css3dStage.appendChild(this.cssRenderer.domElement);

    this.scene = new THREE.Scene();
    this.cssScene = new THREE.Scene();
    this.camera = new THREE.PerspectiveCamera(cfg.fov, this.width / this.height, 0.05, 220);
    this.scene.add(this.camera);

    this.stereoCam = new THREE.StereoCamera();
    this.stereoCam.eyeSep = cfg.ipd;

    // Passthrough VideoTexture for Stereo SBS background
    this.camTexture = null;
    this.camBgScene = new THREE.Scene();
    this.camBgCam = new THREE.OrthographicCamera(-1, 1, 1, -1, 0, 1);
    this.camBgMat = new THREE.ShaderMaterial({
      uniforms: {
        uTex: { value: null },
        uAlpha: { value: 0 },
        uTexAspect: { value: 16 / 9 },
        uViewAspect: { value: 1 }
      },
      vertexShader: `
        varying vec2 vUv;
        void main() {
          vUv = uv;
          gl_Position = vec4(position.xy, 0.0, 1.0);
        }
      `,
      fragmentShader: `
        uniform sampler2D uTex;
        uniform float uAlpha;
        uniform float uTexAspect;
        uniform float uViewAspect;
        varying vec2 vUv;
        void main() {
          vec2 uv = vUv - 0.5;
          if (uViewAspect > uTexAspect) {
            uv.y *= uTexAspect / uViewAspect;
          } else {
            uv.x *= uViewAspect / uTexAspect;
          }
          vec4 col = texture2D(uTex, uv + 0.5);
          gl_FragColor = vec4(col.rgb * uAlpha, 1.0);
        }
      `,
      depthTest: false,
      depthWrite: false
    });
    const bgQuad = new THREE.Mesh(new THREE.PlaneGeometry(2, 2), this.camBgMat);
    this.camBgScene.add(bgQuad);

    // Sensor / Orientation state
    this.hasGyro = false;
    this.lyingDown = false;
    this.gyroAlpha = 0;
    this.gyroBeta = 90;
    this.gyroGamma = 0;
    this.screenAngle = 0;
    this.manualYaw = 0;
    this.manualPitch = 0;
    this.draggingLook = false;
    this.lastTouchX = 0;
    this.lastTouchY = 0;

    // Quick Peek & Passthrough state
    this.peekEndMs = 0;
    this.effectivePassthrough = cfg.passthroughAlpha;
    this.camActive = false;
    this._lastCamOpacity = '';
    this.wakeLock = null;

    // Ambilight sampling state (2fps)
    this.ambilightCanvas = document.createElement('canvas');
    this.ambilightCanvas.width = 4;
    this.ambilightCanvas.height = 4;
    this.ambilightCtx = this.ambilightCanvas.getContext('2d', { willReadFrequently: true });
    this.lastAmbilightMs = 0;
    this.cinemaVideoEl = null;

    // External per-frame / per-eye hooks
    this.onBeforeEyeRender = null;
    this.onFrameCallback = null;
    this.onAfterRender = null;
    this.homeYaw = 0;

    // World groups & GPU shader uniforms
    this.worldsGroup = new THREE.Group();
    this.scene.add(this.worldsGroup);
    this.worldNodes = {};
    this.worldUniforms = {
      uTime: { value: 0 },
      uAmbilight: { value: _colAmbilight },
      uPassFade: { value: 1.0 }
    };

    this._buildAllWorlds();
    this._bindEvents();
    this.syncConfig();
    this._running = false;
    this._lastTime = 0;
  }

  _bindEvents() {
    window.addEventListener('resize', () => this.resize());
    window.addEventListener('orientationchange', () => {
      this.screenAngle = (window.screen.orientation?.angle ?? window.orientation ?? 0) * DEG2RAD;
      this.resize();
    });
    this.screenAngle = (window.screen.orientation?.angle ?? window.orientation ?? 0) * DEG2RAD;

    this._onDeviceOrientation = (ev) => {
      if (ev.alpha === null || ev.beta === null || ev.gamma === null) return;
      this.hasGyro = true;
      this.gyroAlpha = ev.alpha;
      this.gyroBeta = ev.beta;
      this.gyroGamma = ev.gamma;
    };
    window.addEventListener('deviceorientation', this._onDeviceOrientation, true);

    // Touch / Mouse fallback drag look when gyro not active or for fine adjustment
    // (#gl-canvas has pointer-events: none so panels/HUD sit cleanly above it)
    const isUiTarget = (el) =>
      el &&
      el.closest &&
      el.closest(
        'button, a, input, select, textarea, .xr-panel, #menu-panel, #radial-ring, #hud-bottom, #hud-top-right, #cinema-bar, #draw-bar, #objects-bar, #game-bar, #start-overlay, .modal-backdrop, #flat-panel-stage'
      );
    window.addEventListener('pointerdown', (e) => {
      if (isUiTarget(e.target)) return;
      this.draggingLook = true;
      this.lastTouchX = e.clientX;
      this.lastTouchY = e.clientY;
    });
    window.addEventListener('pointermove', (e) => {
      if (!this.draggingLook) return;
      const dx = e.clientX - this.lastTouchX;
      const dy = e.clientY - this.lastTouchY;
      this.lastTouchX = e.clientX;
      this.lastTouchY = e.clientY;
      this.manualYaw += dx * 0.0032;
      this.manualPitch = Math.max(-1.35, Math.min(1.35, this.manualPitch + dy * 0.0032));
    });
    window.addEventListener('pointerup', () => {
      this.draggingLook = false;
    });
  }

  async requestGyroPermission() {
    if (typeof DeviceOrientationEvent !== 'undefined' && typeof DeviceOrientationEvent.requestPermission === 'function') {
      try {
        const res = await DeviceOrientationEvent.requestPermission();
        return res === 'granted';
      } catch {
        return false;
      }
    }
    return true;
  }

  _syncCamTexture() {
    if (cfg.sbsMode && this.camActive) {
      if (!this.camTexture) {
        this.camTexture = new THREE.VideoTexture(this.camVideo);
        this.camTexture.colorSpace = THREE.SRGBColorSpace;
        this.camTexture.minFilter = THREE.LinearFilter;
        this.camTexture.magFilter = THREE.LinearFilter;
        this.camBgMat.uniforms.uTex.value = this.camTexture;
      }
    } else if (this.camTexture) {
      this.camBgMat.uniforms.uTex.value = null;
      this.camTexture.dispose();
      this.camTexture = null;
    }
  }

  async startCamera() {
    if (!navigator.mediaDevices?.getUserMedia) return false;
    try {
      const stream = await navigator.mediaDevices.getUserMedia({
        video: {
          facingMode: { ideal: 'environment' },
          width: { ideal: 640 },
          height: { ideal: 480 },
          frameRate: { ideal: 30 }
        },
        audio: false
      });
      this.camVideo.srcObject = stream;
      await this.camVideo.play();
      this.camActive = true;
      this.syncConfig();
      return true;
    } catch {
      this.camActive = false;
      return false;
    }
  }

  resize() {
    this.width = window.innerWidth;
    this.height = window.innerHeight;
    this.dpr = Math.min(window.devicePixelRatio || 1, 1.25);
    this.renderer.setPixelRatio(this.dpr);
    this.renderer.setSize(this.width, this.height, false);
    this.cssRenderer.setSize(this.width, this.height);
    this.camera.aspect = this.width / Math.max(1, this.height);
    this.camera.updateProjectionMatrix();
    this._updateVignette();
  }

  syncConfig() {
    this.camera.fov = cfg.fov;
    this.camera.updateProjectionMatrix();
    this.stereoCam.eyeSep = cfg.ipd;

    // CSS3D only active in Mono AR mode
    this.css3dStage.style.display = cfg.sbsMode ? 'none' : 'block';
    this._syncCamTexture();

    // Select active world node
    for (const [id, node] of Object.entries(this.worldNodes)) {
      node.visible = id === cfg.world;
    }

    if (cfg.world === 'amoled') {
      this.renderer.setClearColor(0x000000, cfg.sbsMode ? 1 : 1 - this.effectivePassthrough);
    } else {
      this.renderer.setClearColor(0x000000, 0);
    }

    this._updateVignette();
    this.applyEyeComfort();
  }

  applyEyeComfort(brightnessOverride = null) {
    const b = brightnessOverride !== null ? brightnessOverride : cfg.brightness;
    const darkAlpha = Math.max(0, Math.min(1, 1 - b));
    const warmAlpha = cfg.warmth;
    if (darkAlpha > 0.98) {
      this.comfortEl.style.background = `rgba(0, 0, 0, ${darkAlpha.toFixed(3)})`;
    } else if (warmAlpha > 0.01) {
      this.comfortEl.style.background =
        `linear-gradient(rgba(255, 138, 36, ${(warmAlpha * 0.42).toFixed(3)}), rgba(255, 118, 20, ${(warmAlpha * 0.42).toFixed(3)})), rgba(0, 0, 0, ${darkAlpha.toFixed(3)})`;
    } else {
      this.comfortEl.style.background = darkAlpha > 0.005 ? `rgba(0, 0, 0, ${darkAlpha.toFixed(3)})` : 'transparent';
    }
  }

  _updateVignette() {
    const v = cfg.vignette;
    if (!cfg.sbsMode && v <= 0.02) {
      this.vignetteEl.style.background = 'transparent';
      return;
    }
    if (cfg.sbsMode) {
      const stopIn = Math.max(32, 62 - v * 36);
      const stopOut = Math.max(54, 78 - v * 28);
      this.vignetteEl.style.background =
        `radial-gradient(circle at 25% 50%, transparent ${stopIn}%, rgba(0,0,0,0.96) ${stopOut}%), ` +
        `radial-gradient(circle at 75% 50%, transparent ${stopIn}%, rgba(0,0,0,0.96) ${stopOut}%)`;
    } else {
      const stopIn = Math.max(45, 76 - v * 35);
      this.vignetteEl.style.background = `radial-gradient(circle at 50% 50%, transparent ${stopIn}%, rgba(0,0,0,${(v * 0.85).toFixed(2)}) 100%)`;
    }
  }

  async setSbsMode(enabled) {
    updateCfg({ sbsMode: enabled });
    this.syncConfig();
    if (enabled) {
      try {
        if (!document.fullscreenElement && document.documentElement.requestFullscreen) {
          await document.documentElement.requestFullscreen();
        }
      } catch {}
      try {
        if (screen.orientation?.lock) {
          await screen.orientation.lock('landscape');
        }
      } catch {}
      try {
        if ('wakeLock' in navigator && !this.wakeLock) {
          this.wakeLock = await navigator.wakeLock.request('screen');
        }
      } catch {}
    } else {
      try {
        if (this.wakeLock) {
          await this.wakeLock.release();
          this.wakeLock = null;
        }
      } catch {}
    }
  }

  triggerQuickPeek(durationMs = 5000) {
    this.peekEndMs = performance.now() + durationMs;
  }

  _computeRawDeviceQuaternion(outQuat) {
    _eDevice.set(
      this.gyroBeta * DEG2RAD,
      this.gyroAlpha * DEG2RAD,
      -this.gyroGamma * DEG2RAD,
      'YXZ'
    );
    outQuat.setFromEuler(_eDevice);
    outQuat.multiply(_qScreenMinus90);
    _qOrient.setFromAxisAngle(_zAxis, -this.screenAngle);
    outQuat.multiply(_qOrient);
    return outQuat;
  }

  recenterYaw() {
    this.lyingDown = false;
    this.manualYaw = 0;
    this.manualPitch = 0;
    if (this.hasGyro) {
      this._computeRawDeviceQuaternion(_qDevice);
      _v1.set(0, 0, -1).applyQuaternion(_qDevice);
      const yaw = Math.atan2(-_v1.x, -_v1.z);
      _qYawOffset.setFromAxisAngle(_yAxis, -yaw);
      this.homeYaw = 0;
    } else {
      _qYawOffset.identity();
      this.homeYaw = 0;
    }
  }

  getCameraYaw() {
    _v1.set(0, 0, -1).applyQuaternion(this.camera.quaternion);
    return Math.atan2(-_v1.x, -_v1.z);
  }

  recenterLyingDown() {
    this.lyingDown = true;
    this.manualYaw = 0;
    this.manualPitch = 0;
    if (this.hasGyro) {
      this._computeRawDeviceQuaternion(_qDevice);
      _qLyingBaseInv.copy(_qDevice).invert();
    } else {
      _qLyingBaseInv.identity();
    }
  }

  resetHorizon() {
    this.lyingDown = false;
    this.recenterYaw();
  }

  setCinemaVideoElement(videoEl) {
    this.cinemaVideoEl = videoEl;
  }

  _sampleAmbilight(nowMs) {
    if (nowMs - this.lastAmbilightMs < 500) return;
    this.lastAmbilightMs = nowMs;
    const vid = this.cinemaVideoEl;
    if (!vid || vid.readyState < 2 || vid.paused) return;
    try {
      this.ambilightCtx.drawImage(vid, 0, 0, 4, 4);
      const data = this.ambilightCtx.getImageData(0, 0, 4, 4).data;
      let r = 0, g = 0, b = 0;
      for (let i = 0; i < data.length; i += 4) {
        r += data[i];
        g += data[i + 1];
        b += data[i + 2];
      }
      const n = data.length / 4;
      _colTarget.setRGB((r / n) / 255, (g / n) / 255, (b / n) / 255);
    } catch {
      // CORS-restricted external stream without ACAO falls back gracefully to cyan glow
      _colTarget.setRGB(0.22, 0.58, 0.85);
    }
  }

  _buildAllWorlds() {
    // 1. ROOM: Subtle MR Horizon Reference Grid
    const roomGroup = new THREE.Group();
    const roomGridMat = new THREE.ShaderMaterial({
      uniforms: {
        uTime: this.worldUniforms.uTime,
        uPassFade: this.worldUniforms.uPassFade
      },
      vertexShader: `
        varying vec3 vPos;
        void main() {
          vPos = position;
          gl_Position = projectionMatrix * modelViewMatrix * vec4(position, 1.0);
        }
      `,
      fragmentShader: `
        varying vec3 vPos;
        uniform float uTime;
        uniform float uPassFade;
        void main() {
          vec2 g = abs(fract(vPos.xz * 1.2 - 0.5) - 0.5) / fwidth(vPos.xz * 1.2);
          float line = 1.0 - min(min(g.x, g.y), 1.0);
          float dist = length(vPos.xz);
          float fade = smoothstep(14.0, 2.0, dist);
          float pulse = 0.75 + 0.25 * sin(uTime * 1.5 - dist * 0.6);
          vec3 col = vec3(0.37, 0.88, 1.0) * line * fade * pulse;
          gl_FragColor = vec4(col, line * fade * 0.35 * uPassFade);
        }
      `,
      transparent: true,
      depthWrite: false
    });
    const roomFloor = new THREE.Mesh(new THREE.PlaneGeometry(32, 32), roomGridMat);
    roomFloor.rotation.x = -Math.PI / 2;
    roomFloor.position.y = -1.6;
    roomGroup.add(roomFloor);
    this.worldNodes.room = roomGroup;
    this.worldsGroup.add(roomGroup);

    // 2. CINEMA: 3D IMAX Cinema Hall with Instanced Tiered Seats + Ambilight Shader Walls
    const cinemaGroup = new THREE.Group();
    const seatGeo = new THREE.BoxGeometry(0.56, 0.58, 0.48);
    const seatMat = new THREE.ShaderMaterial({
      uniforms: { uAmbilight: this.worldUniforms.uAmbilight },
      vertexShader: `
        varying vec3 vNorm;
        void main() {
          vNorm = normalize(normalMatrix * normal);
          gl_Position = projectionMatrix * modelViewMatrix * instanceMatrix * vec4(position, 1.0);
        }
      `,
      fragmentShader: `
        uniform vec3 uAmbilight;
        varying vec3 vNorm;
        void main() {
          float rim = max(0.0, vNorm.y) * 0.38 + max(0.0, -vNorm.z) * 0.55;
          vec3 base = vec3(0.03, 0.035, 0.055);
          vec3 glow = uAmbilight * rim * 0.42;
          gl_FragColor = vec4(base + glow, 1.0);
        }
      `
    });
    const rows = 5;
    const cols = 11;
    const seats = new THREE.InstancedMesh(seatGeo, seatMat, rows * cols);
    const dummy = new THREE.Object3D();
    let idx = 0;
    for (let r = 0; r < rows; r++) {
      for (let c = 0; c < cols; c++) {
        const angle = (c - (cols - 1) / 2) * 0.14;
        const rad = 2.2 + r * 1.1;
        dummy.position.set(Math.sin(angle) * rad * 1.4, -1.35 + r * 0.24, -Math.cos(angle) * rad + 2.6);
        dummy.rotation.set(0, -angle * 0.5, 0);
        dummy.updateMatrix();
        seats.setMatrixAt(idx++, dummy.matrix);
      }
    }
    seats.instanceMatrix.needsUpdate = true;
    cinemaGroup.add(seats);

    const hallMat = new THREE.ShaderMaterial({
      uniforms: { uAmbilight: this.worldUniforms.uAmbilight },
      vertexShader: `
        varying vec3 vWorld;
        void main() {
          vec4 wp = modelMatrix * vec4(position, 1.0);
          vWorld = wp.xyz;
          gl_Position = projectionMatrix * viewMatrix * wp;
        }
      `,
      fragmentShader: `
        uniform vec3 uAmbilight;
        varying vec3 vWorld;
        void main() {
          float ribs = 0.5 + 0.5 * sin(vWorld.z * 3.5);
          float screenProximity = smoothstep(8.0, -4.0, vWorld.z);
          float floorFade = smoothstep(-2.0, 2.5, vWorld.y);
          vec3 col = vec3(0.015, 0.02, 0.035) + uAmbilight * screenProximity * (0.14 + 0.10 * ribs) * (1.0 - floorFade * 0.4);
          gl_FragColor = vec4(col, 1.0);
        }
      `,
      side: THREE.BackSide
    });
    const hallDome = new THREE.Mesh(new THREE.BoxGeometry(16, 9, 18), hallMat);
    hallDome.position.set(0, 1.2, -1);
    cinemaGroup.add(hallDome);
    this.worldNodes.cinema = cinemaGroup;
    this.worldsGroup.add(cinemaGroup);

    // 3. AMOLED: Pure Black Void (empty group, clear color #000000)
    const amoledGroup = new THREE.Group();
    this.worldNodes.amoled = amoledGroup;
    this.worldsGroup.add(amoledGroup);

    // 4. SPACE: GPU Points Starfield + Procedural fBm Nebula Dome
    const spaceGroup = new THREE.Group();
    const starCount = 1800;
    const starPos = new Float32Array(starCount * 3);
    for (let i = 0; i < starCount; i++) {
      const u = Math.random();
      const v = Math.random();
      const theta = 2 * Math.PI * u;
      const phi = Math.acos(2 * v - 1);
      const r = 45 + Math.random() * 40;
      starPos[i * 3] = r * Math.sin(phi) * Math.cos(theta);
      starPos[i * 3 + 1] = r * Math.cos(phi);
      starPos[i * 3 + 2] = r * Math.sin(phi) * Math.sin(theta);
    }
    const starGeo = new THREE.BufferGeometry();
    starGeo.setAttribute('position', new THREE.BufferAttribute(starPos, 3));
    const starMat = new THREE.PointsMaterial({ color: 0xdff6ff, size: 0.35, sizeAttenuation: true });
    spaceGroup.add(new THREE.Points(starGeo, starMat));

    const nebulaMat = new THREE.ShaderMaterial({
      uniforms: { uTime: this.worldUniforms.uTime },
      vertexShader: `
        varying vec3 vDir;
        void main() {
          vDir = normalize(position);
          gl_Position = projectionMatrix * modelViewMatrix * vec4(position, 1.0);
        }
      `,
      fragmentShader: `
        uniform float uTime;
        varying vec3 vDir;
        float hash(vec3 p) {
          p = fract(p * 0.3183099 + 0.1);
          p *= 17.0;
          return fract(p.x * p.y * p.z * (p.x + p.y + p.z));
        }
        float noise(vec3 x) {
          vec3 i = floor(x);
          vec3 f = fract(x);
          f = f * f * (3.0 - 2.0 * f);
          return mix(
            mix(mix(hash(i + vec3(0,0,0)), hash(i + vec3(1,0,0)), f.x),
                mix(hash(i + vec3(0,1,0)), hash(i + vec3(1,1,0)), f.x), f.y),
            mix(mix(hash(i + vec3(0,0,1)), hash(i + vec3(1,0,1)), f.x),
                mix(hash(i + vec3(0,1,1)), hash(i + vec3(1,1,1)), f.x), f.y), f.z);
        }
        void main() {
          vec3 p = vDir * 3.2 + vec3(uTime * 0.015, -uTime * 0.01, 0.0);
          float n = noise(p) * 0.6 + noise(p * 2.2) * 0.4;
          vec3 col = mix(vec3(0.01, 0.015, 0.04), vec3(0.08, 0.28, 0.45), smoothstep(0.38, 0.85, n));
          col += vec3(0.24, 0.07, 0.36) * smoothstep(0.58, 0.92, n);
          gl_FragColor = vec4(col, 1.0);
        }
      `,
      side: THREE.BackSide,
      depthWrite: false
    });
    spaceGroup.add(new THREE.Mesh(new THREE.SphereGeometry(95, 24, 16), nebulaMat));
    this.worldNodes.space = spaceGroup;
    this.worldsGroup.add(spaceGroup);

    // 5. MOON: Cratered Lunar Horizon + Earthrise Shader
    const moonGroup = new THREE.Group();
    moonGroup.add(new THREE.Points(starGeo, starMat));
    const lunarFloorMat = new THREE.ShaderMaterial({
      vertexShader: `
        varying vec3 vPos;
        void main() {
          vPos = position;
          gl_Position = projectionMatrix * modelViewMatrix * vec4(position, 1.0);
        }
      `,
      fragmentShader: `
        varying vec3 vPos;
        void main() {
          float r = length(vPos.xz);
          float c1 = smoothstep(2.4, 1.8, length(vPos.xz - vec2(4.5, -6.0)));
          float c2 = smoothstep(3.6, 2.8, length(vPos.xz - vec2(-6.5, -9.0)));
          float grain = fract(sin(dot(floor(vPos.xz * 6.0), vec2(12.9898, 78.233))) * 43758.5453);
          float shade = (0.14 + 0.05 * grain - 0.06 * (c1 + c2)) * smoothstep(42.0, 4.0, r);
          gl_FragColor = vec4(vec3(shade, shade * 1.03, shade * 1.08), 1.0);
        }
      `
    });
    const lunarFloor = new THREE.Mesh(new THREE.CircleGeometry(46, 48), lunarFloorMat);
    lunarFloor.rotation.x = -Math.PI / 2;
    lunarFloor.position.y = -1.7;
    moonGroup.add(lunarFloor);

    const earthMat = new THREE.ShaderMaterial({
      uniforms: { uTime: this.worldUniforms.uTime },
      vertexShader: `
        varying vec3 vNorm;
        varying vec2 vUv;
        void main() {
          vNorm = normalize(normalMatrix * normal);
          vUv = uv;
          gl_Position = projectionMatrix * modelViewMatrix * vec4(position, 1.0);
        }
      `,
      fragmentShader: `
        uniform float uTime;
        varying vec3 vNorm;
        varying vec2 vUv;
        void main() {
          float light = max(0.05, dot(vNorm, normalize(vec3(0.6, 0.4, 0.7))));
          float swirl = sin(vUv.x * 16.0 + uTime * 0.08) * cos(vUv.y * 12.0);
          vec3 ocean = vec3(0.06, 0.34, 0.78);
          vec3 cloud = vec3(0.85, 0.94, 1.0);
          vec3 base = mix(ocean, cloud, smoothstep(0.15, 0.75, swirl));
          float rim = pow(1.0 - max(0.0, vNorm.z), 2.5);
          gl_FragColor = vec4(base * light + vec3(0.25, 0.65, 1.0) * rim * 0.55, 1.0);
        }
      `
    });
    const earth = new THREE.Mesh(new THREE.SphereGeometry(4.5, 28, 20), earthMat);
    earth.position.set(14, 12, -38);
    moonGroup.add(earth);
    this.worldNodes.moon = moonGroup;
    this.worldsGroup.add(moonGroup);

    // 6. OCEAN: Animated Shimmering Night Water Reflecting Ambilight
    const oceanGroup = new THREE.Group();
    oceanGroup.add(new THREE.Points(starGeo, starMat));
    const oceanMat = new THREE.ShaderMaterial({
      uniforms: {
        uTime: this.worldUniforms.uTime,
        uAmbilight: this.worldUniforms.uAmbilight
      },
      vertexShader: `
        varying vec3 vPos;
        void main() {
          vPos = position;
          gl_Position = projectionMatrix * modelViewMatrix * vec4(position, 1.0);
        }
      `,
      fragmentShader: `
        uniform float uTime;
        uniform vec3 uAmbilight;
        varying vec3 vPos;
        void main() {
          float w1 = sin(vPos.x * 1.7 + uTime * 1.4) * cos(vPos.z * 1.3 - uTime * 1.1);
          float w2 = sin(vPos.x * 3.9 - uTime * 2.1 + vPos.z * 2.4);
          float spec = smoothstep(0.55, 0.98, 0.5 + 0.35 * w1 + 0.2 * w2);
          float centerStreak = exp(-abs(vPos.x) * 0.22) * smoothstep(2.0, -30.0, vPos.z);
          float distFade = smoothstep(48.0, 4.0, length(vPos.xz));
          vec3 water = vec3(0.01, 0.025, 0.055) + uAmbilight * (centerStreak * 0.45 + spec * 0.25);
          gl_FragColor = vec4(water * distFade, 1.0);
        }
      `
    });
    const oceanPlane = new THREE.Mesh(new THREE.PlaneGeometry(96, 96), oceanMat);
    oceanPlane.rotation.x = -Math.PI / 2;
    oceanPlane.position.y = -1.7;
    oceanGroup.add(oceanPlane);
    this.worldNodes.ocean = oceanGroup;
    this.worldsGroup.add(oceanGroup);

    // 7. RAIN: GPU-Animated Dark Rain Streaks + Distant Bokeh Horizon
    const rainGroup = new THREE.Group();
    const dropCount = 700;
    const rainPos = new Float32Array(dropCount * 2 * 3);
    const rainPhase = new Float32Array(dropCount * 2);
    for (let i = 0; i < dropCount; i++) {
      const rx = (Math.random() - 0.5) * 18;
      const ry = Math.random() * 12;
      const rz = (Math.random() - 0.5) * 18;
      const ph = Math.random();
      rainPos[i * 6] = rx;
      rainPos[i * 6 + 1] = ry;
      rainPos[i * 6 + 2] = rz;
      rainPos[i * 6 + 3] = rx - 0.03;
      rainPos[i * 6 + 4] = ry - 0.45;
      rainPos[i * 6 + 5] = rz;
      rainPhase[i * 2] = ph;
      rainPhase[i * 2 + 1] = ph;
    }
    const rainGeo = new THREE.BufferGeometry();
    rainGeo.setAttribute('position', new THREE.BufferAttribute(rainPos, 3));
    rainGeo.setAttribute('aPhase', new THREE.BufferAttribute(rainPhase, 1));
    const rainMat = new THREE.ShaderMaterial({
      uniforms: { uTime: this.worldUniforms.uTime },
      vertexShader: `
        attribute float aPhase;
        uniform float uTime;
        varying float vAlpha;
        void main() {
          vec3 p = position;
          p.y = mod(p.y - uTime * 9.5 + aPhase * 12.0, 12.0) - 3.0;
          vAlpha = 0.28;
          gl_Position = projectionMatrix * modelViewMatrix * vec4(p, 1.0);
        }
      `,
      fragmentShader: `
        varying float vAlpha;
        void main() {
          gl_FragColor = vec4(0.42, 0.78, 0.95, vAlpha);
        }
      `,
      transparent: true,
      depthWrite: false
    });
    rainGroup.add(new THREE.LineSegments(rainGeo, rainMat));

    const bokehMat = new THREE.ShaderMaterial({
      uniforms: { uTime: this.worldUniforms.uTime },
      vertexShader: `
        varying vec3 vDir;
        void main() {
          vDir = normalize(position);
          gl_Position = projectionMatrix * modelViewMatrix * vec4(position, 1.0);
        }
      `,
      fragmentShader: `
        uniform float uTime;
        varying vec3 vDir;
        void main() {
          float horizon = exp(-abs(vDir.y + 0.05) * 12.0);
          float lights = smoothstep(0.65, 0.95, sin(vDir.x * 26.0) * sin(vDir.z * 26.0 + 1.2));
          float shimmer = 0.75 + 0.25 * sin(uTime * 2.0 + vDir.x * 15.0);
          vec3 sky = mix(vec3(0.01, 0.015, 0.03), vec3(0.04, 0.07, 0.14), horizon);
          sky += vec3(0.95, 0.62, 0.28) * lights * horizon * shimmer * 0.45;
          gl_FragColor = vec4(sky, 1.0);
        }
      `,
      side: THREE.BackSide,
      depthWrite: false
    });
    rainGroup.add(new THREE.Mesh(new THREE.SphereGeometry(70, 20, 14), bokehMat));
    this.worldNodes.rain = rainGroup;
    this.worldsGroup.add(rainGroup);
  }

  start() {
    if (this._running) return;
    this._running = true;
    const tick = (nowMs) => {
      if (!this._running) return;
      requestAnimationFrame(tick);
      this._renderFrame(nowMs);
    };
    requestAnimationFrame(tick);
  }

  _renderFrame(nowMs) {
    const tSec = nowMs * 0.001;
    this.worldUniforms.uTime.value = tSec;

    // 1. Update passthrough & 5-second quick peek smoothly
    const targetPass = nowMs < this.peekEndMs ? 1.0 : cfg.passthroughAlpha;
    this.effectivePassthrough += (targetPass - this.effectivePassthrough) * 0.18;
    const passVal = this.camActive ? this.effectivePassthrough : 0.0;
    this.worldUniforms.uPassFade.value = 1.0 - passVal * 0.45;
    const camOp = cfg.sbsMode ? '0' : passVal.toFixed(2);
    if (camOp !== this._lastCamOpacity) {
      this._lastCamOpacity = camOp;
      this.camVideo.style.opacity = camOp;
    }

    // 2. Sample Ambilight ONLY when Cinema video is actively playing AND world is cinema or ocean
    const vid = this.cinemaVideoEl;
    if ((cfg.world === 'cinema' || cfg.world === 'ocean') && vid && vid.readyState >= 2 && !vid.paused && !vid.ended) {
      this._sampleAmbilight(nowMs);
      _colAmbilight.lerp(_colTarget, 0.08);
    }

    // 3. Low-Latency 3DoF Gyro + Lying-Down / Manual Look
    _eManual.set(this.manualPitch, this.manualYaw, 0, 'YXZ');
    _qManual.setFromEuler(_eManual);

    if (this.hasGyro) {
      this._computeRawDeviceQuaternion(_qDevice);
      if (this.lyingDown) {
        _qTarget.copy(_qLyingBaseInv).multiply(_qDevice).multiply(_qManual);
      } else {
        _qTarget.copy(_qYawOffset).multiply(_qDevice).multiply(_qManual);
      }
      this.camera.quaternion.slerp(_qTarget, 0.85);
    } else {
      this.camera.quaternion.slerp(_qManual, 0.85);
    }

    // 4. External frame update (cinema A-B loop, subs, hands, gamepad)
    if (this.onFrameCallback) {
      this.onFrameCallback(nowMs);
    }

    // 5. Render Mono or True Dual-Eye Stereo SBS
    const w = this.width;
    const h = this.height;

    if (cfg.sbsMode) {
      const halfW = Math.floor(w * 0.5);
      const scale = Math.max(0.65, Math.min(1.15, cfg.vrScale));
      const eyeW = Math.floor(halfW * scale);
      const eyeH = Math.floor(h * scale);
      const padX = Math.floor((halfW - eyeW) * 0.5);
      const padY = Math.floor((h - eyeH) * 0.5);

      this.camera.aspect = eyeW / Math.max(1, eyeH);
      this.stereoCam.aspect = this.camera.aspect;
      this.stereoCam.eyeSep = cfg.ipd;
      this.stereoCam.update(this.camera);

      this.renderer.setScissorTest(true);

      // Left Eye
      if (this.onBeforeEyeRender) this.onBeforeEyeRender(0);
      this.renderer.setViewport(padX, padY, eyeW, eyeH);
      this.renderer.setScissor(0, 0, halfW, h);
      this.renderer.clear();
      this._renderStereoCameraBg(eyeW, eyeH, passVal);
      this.renderer.render(this.scene, this.stereoCam.cameraL);

      // Right Eye
      if (this.onBeforeEyeRender) this.onBeforeEyeRender(1);
      this.renderer.setViewport(halfW + padX, padY, eyeW, eyeH);
      this.renderer.setScissor(halfW, 0, halfW, h);
      this.renderer.clear();
      this._renderStereoCameraBg(eyeW, eyeH, passVal);
      this.renderer.render(this.scene, this.stereoCam.cameraR);

      this.renderer.setScissorTest(false);
    } else {
      if (this.onBeforeEyeRender) this.onBeforeEyeRender(0);
      this.renderer.setViewport(0, 0, w, h);
      this.renderer.render(this.scene, this.camera);
      this.cssRenderer.render(this.cssScene, this.camera);
    }

    if (this.onAfterRender) {
      this.onAfterRender();
    }
  }

  _renderStereoCameraBg(eyeW, eyeH, passVal) {
    if (!this.camActive || !this.camTexture || passVal <= 0.01) return;
    const vw = this.camVideo.videoWidth || 640;
    const vh = this.camVideo.videoHeight || 480;
    this.camBgMat.uniforms.uAlpha.value = passVal;
    this.camBgMat.uniforms.uTexAspect.value = vw / Math.max(1, vh);
    this.camBgMat.uniforms.uViewAspect.value = eyeW / Math.max(1, eyeH);
    const prevAutoClear = this.renderer.autoClear;
    this.renderer.autoClear = false;
    this.renderer.render(this.camBgScene, this.camBgCam);
    this.renderer.clearDepth();
    this.renderer.autoClear = prevAutoClear;
  }
}
