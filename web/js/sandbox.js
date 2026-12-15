import * as THREE from 'three';
import { cfg, updateCfg } from './state.js';

const _ray = new THREE.Raycaster();
const _ndc = new THREE.Vector2();
const _v1 = new THREE.Vector3();
const _v2 = new THREE.Vector3();
const _v3 = new THREE.Vector3();
const _vSide = new THREE.Vector3();
const _vUp = new THREE.Vector3();
const _q1 = new THREE.Quaternion();

const NEON_COLORS = ['#5EE0FF', '#FF4F9A', '#FFD23F', '#7DFF6A'];

export class SandboxManager {
  constructor({ engine, voice, panelsMgr, onToast }) {
    this.engine = engine;
    this.voice = voice;
    this.panelsMgr = panelsMgr;
    this.onToast = onToast || (() => {});

    this.group = new THREE.Group();
    this.engine.scene.add(this.group);

    // Dedicated lighting for crisp 3D objects & balloons
    this.ambient = new THREE.AmbientLight(0xd8e8ff, 0.75);
    this.dirLight = new THREE.DirectionalLight(0xffffff, 1.35);
    this.dirLight.position.set(3, 5, 4);
    this.rimLight = new THREE.PointLight(0x5ee0ff, 1.2, 18);
    this.rimLight.position.set(-3, 2, -1);
    this.group.add(this.ambient, this.dirLight, this.rimLight);

    // 3D Objects state
    this.objectsGroup = new THREE.Group();
    this.group.add(this.objectsGroup);
    this.objects = []; // { type, mesh, spinGroup, moonOrbit, flameMesh, manualUntilMs, baseScale }
    this.activeObj = null;
    this.draggingObj = null;
    this.dragLastNdcX = 0;
    this.dragLastNdcY = 0;

    // Neon Air Drawing state
    this.drawGroup = new THREE.Group();
    this.group.add(this.drawGroup);
    this.drawActive = false;
    this.drawColor = NEON_COLORS[0];
    this.drawLineMode = false; // false = Free, true = Straight Line
    this.strokes = []; // { color, pts: number[], panelId: string|null, mesh }
    this.currentStroke = null;
    this.drawDepth = 2.0;
    this.drawAnchorPanelId = null;

    // Balloon Pop Game state
    this.gameGroup = new THREE.Group();
    this.group.add(this.gameGroup);
    this.gameRunning = false;
    this.gameEndMs = 0;
    this.gameStartMs = 0;
    this.lastSpawnMs = 0;
    this.score = 0;
    this.balloons = []; // { group, hitMesh, vy, swayPhase, bonus }

    // Pre-allocated Particle Burst Pool (Zero GC)
    this.burstPool = [];
    const shardGeo = new THREE.OctahedronGeometry(0.032, 0);
    for (let i = 0; i < 24; i++) {
      const mat = new THREE.MeshBasicMaterial({ color: 0x5ee0ff, transparent: true, opacity: 0 });
      const m = new THREE.Mesh(shardGeo, mat);
      m.visible = false;
      this.gameGroup.add(m);
      this.burstPool.push({ mesh: m, vel: new THREE.Vector3(), life: 0 });
    }

    this._restoreObjects();
    this._restoreStrokes();
    this._bindPointerFallback();
  }

  // ---------------- 5 INTERACTIVE LIT 3D OBJECTS ----------------
  spawnObject(type, savedData = null) {
    const root = new THREE.Group();
    let moonOrbit = null;
    let flameMesh = null;

    if (type === 'planet') {
      const core = new THREE.Mesh(
        new THREE.SphereGeometry(0.24, 28, 20),
        new THREE.MeshStandardMaterial({ color: 0x3b82f6, roughness: 0.45, metalness: 0.15 })
      );
      const ring = new THREE.Mesh(
        new THREE.RingGeometry(0.32, 0.46, 36),
        new THREE.MeshStandardMaterial({ color: 0xf6c453, roughness: 0.35, metalness: 0.6, side: THREE.DoubleSide })
      );
      ring.rotation.x = Math.PI * 0.42;
      ring.rotation.y = 0.25;
      moonOrbit = new THREE.Group();
      const moon = new THREE.Mesh(
        new THREE.SphereGeometry(0.055, 16, 12),
        new THREE.MeshStandardMaterial({ color: 0xdbeafe, roughness: 0.7 })
      );
      moon.position.set(0.54, 0.04, 0);
      moonOrbit.add(moon);
      root.add(core, ring, moonOrbit);
    } else if (type === 'rocket') {
      const body = new THREE.Mesh(
        new THREE.CylinderGeometry(0.09, 0.11, 0.38, 20),
        new THREE.MeshStandardMaterial({ color: 0xe2e8f0, metalness: 0.7, roughness: 0.25 })
      );
      const nose = new THREE.Mesh(
        new THREE.ConeGeometry(0.09, 0.16, 20),
        new THREE.MeshStandardMaterial({ color: 0xff4f6d, roughness: 0.3 })
      );
      nose.position.y = 0.27;
      const finMat = new THREE.MeshStandardMaterial({ color: 0x5ee0ff, roughness: 0.35 });
      for (let i = 0; i < 3; i++) {
        const fin = new THREE.Mesh(new THREE.BoxGeometry(0.02, 0.14, 0.12), finMat);
        const a = (i * Math.PI * 2) / 3;
        fin.position.set(Math.sin(a) * 0.11, -0.14, Math.cos(a) * 0.11);
        fin.rotation.y = a;
        root.add(fin);
      }
      flameMesh = new THREE.Mesh(
        new THREE.ConeGeometry(0.075, 0.22, 16),
        new THREE.MeshBasicMaterial({ color: 0xff9f1c, transparent: true, opacity: 0.9 })
      );
      flameMesh.rotation.x = Math.PI;
      flameMesh.position.y = -0.3;
      root.add(body, nose, flameMesh);
    } else if (type === 'torus') {
      const knot = new THREE.Mesh(
        new THREE.TorusKnotGeometry(0.18, 0.058, 84, 16),
        new THREE.MeshStandardMaterial({ color: 0x5ee0ff, metalness: 0.65, roughness: 0.18 })
      );
      root.add(knot);
    } else if (type === 'crystal') {
      const geo = new THREE.OctahedronGeometry(0.24, 0);
      geo.scale(0.65, 1.35, 0.65);
      const crystal = new THREE.Mesh(
        geo,
        new THREE.MeshStandardMaterial({
          color: 0xa855f7,
          emissive: 0x2a0f4a,
          roughness: 0.15,
          metalness: 0.25,
          flatShading: true,
          transparent: true,
          opacity: 0.82
        })
      );
      root.add(crystal);
    } else {
      // Baked Donut with Pink Icing + Sprinkles
      const dough = new THREE.Mesh(
        new THREE.TorusGeometry(0.19, 0.085, 18, 32),
        new THREE.MeshStandardMaterial({ color: 0xd99b52, roughness: 0.72 })
      );
      const icing = new THREE.Mesh(
        new THREE.TorusGeometry(0.192, 0.078, 16, 32),
        new THREE.MeshStandardMaterial({ color: 0xff5ca8, roughness: 0.22, metalness: 0.1 })
      );
      icing.position.z = 0.022;
      root.add(dough, icing);
    }

    if (savedData) {
      root.position.fromArray(savedData.pos);
      root.rotation.fromArray(savedData.rot);
      root.scale.setScalar(savedData.scale || 1);
    } else {
      const offsetAngle = (this.objects.length % 5 - 2) * 0.24;
      _v1.set(Math.sin(offsetAngle) * 1.9, (Math.random() - 0.5) * 0.35, -Math.cos(offsetAngle) * 1.9);
      _v1.applyQuaternion(this.engine.camera.quaternion);
      root.position.copy(_v1);
    }

    // Tag all child meshes for raycast lookup
    const item = {
      type,
      mesh: root,
      moonOrbit,
      flameMesh,
      manualUntilMs: 0,
      baseScale: root.scale.x
    };
    root.traverse((ch) => {
      if (ch.isMesh) ch.userData.sandboxItem = item;
    });

    this.objectsGroup.add(root);
    this.objects.push(item);
    this.activeObj = item;
    if (!savedData) {
      this._saveObjects();
      this.onToast(`Spawned ${type}`);
    }
    return item;
  }

  _saveObjects() {
    updateCfg({
      sandboxObjects: this.objects.map((o) => ({
        type: o.type,
        pos: o.mesh.position.toArray(),
        rot: [o.mesh.rotation.x, o.mesh.rotation.y, o.mesh.rotation.z],
        scale: +o.mesh.scale.x.toFixed(3)
      }))
    });
  }

  _restoreObjects() {
    for (const s of cfg.sandboxObjects || []) {
      this.spawnObject(s.type, s);
    }
  }

  clearObjects() {
    for (const o of this.objects) {
      this.objectsGroup.remove(o.mesh);
    }
    this.objects = [];
    this.activeObj = null;
    updateCfg({ sandboxObjects: [] });
    this.onToast('Cleared 3D Objects');
  }

  // ---------------- 3D & ON-PANEL NEON AIR DRAWING ----------------
  setDrawMode(enabled) {
    this.drawActive = enabled;
    document.getElementById('draw-bar').classList.toggle('hidden', !enabled);
    if (enabled) {
      this.onToast('Air Draw Active: Pinch or drag to draw');
    }
  }

  setDrawColor(hex) {
    this.drawColor = hex;
  }

  setDrawLineMode(isLine) {
    this.drawLineMode = isLine;
  }

  undoStroke() {
    const last = this.strokes.pop();
    if (!last) return;
    last.mesh.parent?.remove(last.mesh);
    last.mesh.geometry.dispose();
    last.mesh.material.dispose();
    this._saveStrokes();
  }

  clearDrawings() {
    for (const s of this.strokes) {
      s.mesh.parent?.remove(s.mesh);
      s.mesh.geometry.dispose();
      s.mesh.material.dispose();
    }
    this.strokes = [];
    updateCfg({ drawStrokes: [] });
    this.onToast('Cleared Drawings');
  }

  _buildRibbonGeometry(pts, width = 0.018) {
    const count = pts.length / 3;
    const positions = new Float32Array(Math.max(2, count) * 2 * 3);
    const indices = [];

    for (let i = 0; i < count; i++) {
      _v1.set(pts[i * 3], pts[i * 3 + 1], pts[i * 3 + 2]);
      if (i < count - 1) {
        _v2.set(pts[(i + 1) * 3] - _v1.x, pts[(i + 1) * 3 + 1] - _v1.y, pts[(i + 1) * 3 + 2] - _v1.z);
      } else if (i > 0) {
        _v2.set(_v1.x - pts[(i - 1) * 3], _v1.y - pts[(i - 1) * 3 + 1], _v1.z - pts[(i - 1) * 3 + 2]);
      } else {
        _v2.set(1, 0, 0);
      }
      if (_v2.lengthSq() < 1e-8) _v2.set(1, 0, 0);
      _v2.normalize();

      _vUp.set(0, 0, 1);
      if (Math.abs(_v2.z) > 0.92) _vUp.set(0, 1, 0);
      _vSide.crossVectors(_v2, _vUp).normalize().multiplyScalar(width * 0.5);

      const base = i * 6;
      positions[base] = _v1.x - _vSide.x;
      positions[base + 1] = _v1.y - _vSide.y;
      positions[base + 2] = _v1.z - _vSide.z;
      positions[base + 3] = _v1.x + _vSide.x;
      positions[base + 4] = _v1.y + _vSide.y;
      positions[base + 5] = _v1.z + _vSide.z;

      if (i < count - 1) {
        const a = i * 2;
        const b = a + 1;
        const c = a + 2;
        const d = a + 3;
        indices.push(a, b, c, b, d, c);
      }
    }

    const geo = new THREE.BufferGeometry();
    geo.setAttribute('position', new THREE.BufferAttribute(positions, 3));
    geo.setIndex(indices);
    return geo;
  }

  _updateStrokeMesh(stroke) {
    if (stroke.pts.length < 6) return;
    stroke.mesh.geometry.dispose();
    stroke.mesh.geometry = this._buildRibbonGeometry(stroke.pts, stroke.panelId ? 0.012 : 0.018);
  }

  _saveStrokes() {
    if (!cfg.keepDrawings) {
      updateCfg({ drawStrokes: [] });
      return;
    }
    const capped = this.strokes.slice(-80).map((s) => ({
      color: s.color,
      panelId: s.panelId,
      pts: s.pts.map((n) => +n.toFixed(3))
    }));
    updateCfg({ drawStrokes: capped });
  }

  _restoreStrokes() {
    if (!cfg.keepDrawings) return;
    for (const s of cfg.drawStrokes || []) {
      if (!s.pts || s.pts.length < 6) continue;
      const mat = new THREE.MeshBasicMaterial({ color: s.color, side: THREE.DoubleSide });
      const mesh = new THREE.Mesh(this._buildRibbonGeometry(s.pts, s.panelId ? 0.012 : 0.018), mat);
      const stroke = { color: s.color, pts: s.pts, panelId: s.panelId || null, mesh };
      if (stroke.panelId && this.panelsMgr) {
        const parent = this.panelsMgr.getPanelAnchorGroup(stroke.panelId);
        (parent || this.drawGroup).add(mesh);
      } else {
        this.drawGroup.add(mesh);
      }
      this.strokes.push(stroke);
    }
  }

  _computeDrawPoint(ndcX, ndcY, palmSize, clientX, clientY, outVec) {
    if (this.drawAnchorPanelId && this.panelsMgr) {
      const hit = this.panelsMgr.screenToPanelLocal(this.drawAnchorPanelId, clientX, clientY, outVec);
      if (hit) return;
    }
    _ndc.set(ndcX, ndcY);
    _ray.setFromCamera(_ndc, this.engine.camera);
    const depth = palmSize ? Math.max(1.2, Math.min(3.4, 3.2 - palmSize * 8.5)) : 2.0;
    outVec.copy(_ray.origin).addScaledVector(_ray.direction, depth);
  }

  // ---------------- 60-SECOND BALLOON POP VR GAME ----------------
  startBalloonGame() {
    this.stopBalloonGame(false);
    this.gameRunning = true;
    this.score = 0;
    this.gameStartMs = performance.now();
    this.gameEndMs = this.gameStartMs + 60000;
    this.lastSpawnMs = 0;
    document.getElementById('game-bar').classList.remove('hidden');
    this._updateGameHud(60);
    this.onToast('Pop Balloons for 60s!');
  }

  stopBalloonGame(showFinal = true) {
    this.gameRunning = false;
    for (const b of this.balloons) {
      this.gameGroup.remove(b.group);
    }
    this.balloons = [];
    document.getElementById('game-bar').classList.add('hidden');
    if (showFinal && this.score > 0) {
      if (this.score > cfg.popBestScore) {
        updateCfg({ popBestScore: this.score });
      }
      this.onToast(`Game Over! Score: ${this.score} (Best: ${cfg.popBestScore})`);
    }
  }

  _spawnBalloon(nowMs) {
    const bonus = Math.random() < 0.16;
    const palette = [0x5ee0ff, 0xff4f9a, 0x7dff6a, 0xa855f7, 0xff7b39];
    const color = bonus ? 0xffd23f : palette[Math.floor(Math.random() * palette.length)];

    const g = new THREE.Group();
    const sphereGeo = new THREE.SphereGeometry(0.18, 20, 16);
    sphereGeo.scale(1.0, 1.24, 1.0);
    const mat = new THREE.MeshStandardMaterial({
      color,
      roughness: 0.18,
      metalness: 0.15,
      emissive: bonus ? 0x553b00 : 0x000000
    });
    const body = new THREE.Mesh(sphereGeo, mat);
    const knot = new THREE.Mesh(new THREE.ConeGeometry(0.035, 0.05, 8), mat);
    knot.position.y = -0.22;

    const strPts = [new THREE.Vector3(0, -0.24, 0), new THREE.Vector3(0.02, -0.58, 0)];
    const strGeo = new THREE.BufferGeometry().setFromPoints(strPts);
    const strLine = new THREE.Line(strGeo, new THREE.LineBasicMaterial({ color: 0xcbd5e1 }));

    g.add(body, knot, strLine);

    const yaw = (Math.random() - 0.5) * 1.5;
    const dist = 2.0 + Math.random() * 1.4;
    _v1.set(Math.sin(yaw) * dist, -1.6, -Math.cos(yaw) * dist);
    _v1.applyAxisAngle(_vUp.set(0, 1, 0), this.engine.getCameraYaw());
    g.position.copy(_v1);

    const bObj = {
      group: g,
      hitMesh: body,
      vy: 0.45 + Math.random() * 0.42,
      swayPhase: Math.random() * Math.PI * 2,
      bonus,
      color
    };
    body.userData.balloon = bObj;
    this.gameGroup.add(g);
    this.balloons.push(bObj);
    this.lastSpawnMs = nowMs;
  }

  _popBalloon(bObj) {
    const idx = this.balloons.indexOf(bObj);
    if (idx === -1) return;
    this.balloons.splice(idx, 1);
    this.gameGroup.remove(bObj.group);

    this.score += bObj.bonus ? 25 : 10;
    if (this.score > cfg.popBestScore) {
      updateCfg({ popBestScore: this.score });
    }
    this.voice.playPopSound();

    // Emit from pre-allocated burst pool
    let spawned = 0;
    for (let i = 0; i < this.burstPool.length && spawned < 8; i++) {
      const p = this.burstPool[i];
      if (p.life <= 0) {
        p.mesh.position.copy(bObj.group.position);
        p.mesh.material.color.setHex(bObj.color);
        p.mesh.material.opacity = 1;
        p.mesh.visible = true;
        p.vel.set((Math.random() - 0.5) * 2.6, (Math.random() - 0.3) * 2.6, (Math.random() - 0.5) * 2.6);
        p.life = 0.48;
        spawned++;
      }
    }
  }

  _updateGameHud(secLeft) {
    document.getElementById('game-stats').textContent =
      `Score: ${this.score} | ${secLeft}s | Best: ${cfg.popBestScore}`;
  }

  // ---------------- INPUT HOOKS (HANDS + POINTER) ----------------
  _bindPointerFallback() {
    const canvas = this.engine.glCanvas;
    canvas.addEventListener('pointerdown', (e) => {
      if (e.target !== canvas) return;
      const nx = (e.clientX / Math.max(1, window.innerWidth)) * 2 - 1;
      const ny = -(e.clientY / Math.max(1, window.innerHeight)) * 2 + 1;
      this.onPinchStart(nx, ny, 0.14, e.clientX, e.clientY);
    });
    window.addEventListener('pointermove', (e) => {
      if (!this.draggingObj && !this.currentStroke) return;
      const nx = (e.clientX / Math.max(1, window.innerWidth)) * 2 - 1;
      const ny = -(e.clientY / Math.max(1, window.innerHeight)) * 2 + 1;
      this.onPinchMove(nx, ny, 0.14, e.clientX, e.clientY);
    });
    window.addEventListener('pointerup', () => {
      this.onPinchEnd();
    });
  }

  onFingertipMove(nx, ny) {
    if (!this.gameRunning || !this.balloons.length) return;
    _ndc.set(nx, ny);
    _ray.setFromCamera(_ndc, this.engine.camera);
    for (let i = this.balloons.length - 1; i >= 0; i--) {
      const hits = _ray.intersectObject(this.balloons[i].hitMesh, false);
      if (hits.length > 0) {
        this._popBalloon(this.balloons[i]);
        break;
      }
    }
  }

  onPinchStart(nx, ny, palmSize, clientX, clientY) {
    _ndc.set(nx, ny);
    _ray.setFromCamera(_ndc, this.engine.camera);

    // 1. Check Balloon Pop first if game running
    if (this.gameRunning && this.balloons.length) {
      for (let i = this.balloons.length - 1; i >= 0; i--) {
        if (_ray.intersectObject(this.balloons[i].hitMesh, false).length > 0) {
          this._popBalloon(this.balloons[i]);
          return true;
        }
      }
    }

    // 2. Check Air Drawing if active
    if (this.drawActive) {
      this.drawAnchorPanelId = this.panelsMgr?.hitTestPanel(clientX, clientY) || null;
      this._computeDrawPoint(nx, ny, palmSize, clientX, clientY, _v1);
      const mat = new THREE.MeshBasicMaterial({ color: this.drawColor, side: THREE.DoubleSide });
      const mesh = new THREE.Mesh(new THREE.BufferGeometry(), mat);
      const pts = [_v1.x, _v1.y, _v1.z, _v1.x + 0.005, _v1.y, _v1.z];
      const stroke = { color: this.drawColor, pts, panelId: this.drawAnchorPanelId, mesh };

      if (this.drawAnchorPanelId && this.panelsMgr) {
        const parent = this.panelsMgr.getPanelAnchorGroup(this.drawAnchorPanelId);
        (parent || this.drawGroup).add(mesh);
      } else {
        this.drawGroup.add(mesh);
      }
      this.strokes.push(stroke);
      this.currentStroke = stroke;
      this._updateStrokeMesh(stroke);
      return true;
    }

    // 3. Check 3D Objects Raycast
    if (this.objects.length) {
      const hits = _ray.intersectObjects(this.objectsGroup.children, true);
      if (hits.length > 0) {
        const item = hits[0].object.userData.sandboxItem;
        if (item) {
          this.draggingObj = item;
          this.activeObj = item;
          item.manualUntilMs = performance.now() + 2500;
          this.dragLastNdcX = nx;
          this.dragLastNdcY = ny;
          return true;
        }
      }
    }
    return false;
  }

  onPinchMove(nx, ny, palmSize, clientX, clientY) {
    if (this.currentStroke) {
      this._computeDrawPoint(nx, ny, palmSize, clientX, clientY, _v1);
      const pts = this.currentStroke.pts;
      if (this.drawLineMode) {
        pts[3] = _v1.x;
        pts[4] = _v1.y;
        pts[5] = _v1.z;
      } else {
        const lx = pts[pts.length - 3];
        const ly = pts[pts.length - 2];
        const lz = pts[pts.length - 1];
        const d2 = (lx - _v1.x) ** 2 + (ly - _v1.y) ** 2 + (lz - _v1.z) ** 2;
        if (d2 > 0.00045) {
          pts.push(_v1.x, _v1.y, _v1.z);
        }
      }
      this._updateStrokeMesh(this.currentStroke);
      return true;
    }

    if (this.draggingObj) {
      const dx = nx - this.dragLastNdcX;
      const dy = ny - this.dragLastNdcY;
      this.dragLastNdcX = nx;
      this.dragLastNdcY = ny;
      this.draggingObj.mesh.rotation.y += dx * 2.6;
      this.draggingObj.mesh.rotation.x -= dy * 2.6;
      this.draggingObj.manualUntilMs = performance.now() + 2500;
      return true;
    }
    return false;
  }

  onPinchEnd() {
    if (this.currentStroke) {
      this.currentStroke = null;
      this.drawAnchorPanelId = null;
      this._saveStrokes();
    }
    if (this.draggingObj) {
      this._saveObjects();
      this.draggingObj = null;
    }
  }

  onTwoHandScaleStart() {
    if (this.activeObj) {
      this.activeObj.baseScale = this.activeObj.mesh.scale.x;
    }
  }

  onTwoHandScale(factor) {
    if (!this.activeObj) return false;
    const s = Math.max(0.35, Math.min(3.0, this.activeObj.baseScale * factor));
    this.activeObj.mesh.scale.setScalar(s);
    this.activeObj.manualUntilMs = performance.now() + 2500;
    return true;
  }

  // ---------------- ZERO-GC FRAME UPDATE ----------------
  update(nowMs) {
    const dt = 0.016;
    const tSec = nowMs * 0.001;

    // 1. Update 3D Objects (auto-spin resumes after 2.5s manual hold)
    for (let i = 0; i < this.objects.length; i++) {
      const o = this.objects[i];
      if (nowMs > o.manualUntilMs) {
        o.mesh.rotation.y += 0.009;
      }
      if (o.moonOrbit) {
        o.moonOrbit.rotation.y = tSec * 1.4;
      }
      if (o.flameMesh) {
        const flicker = 0.8 + 0.35 * Math.sin(tSec * 28.0 + i);
        o.flameMesh.scale.set(1, flicker, 1);
      }
    }

    // 2. Update Balloon Pop Game
    if (this.gameRunning) {
      const remMs = this.gameEndMs - nowMs;
      if (remMs <= 0) {
        this.stopBalloonGame(true);
      } else {
        this._updateGameHud(Math.ceil(remMs / 1000));
        const elapsedFrac = Math.min(1, (nowMs - this.gameStartMs) / 60000);
        const interval = 1350 - elapsedFrac * 900;
        if (nowMs - this.lastSpawnMs >= interval) {
          this._spawnBalloon(nowMs);
        }
        for (let i = this.balloons.length - 1; i >= 0; i--) {
          const b = this.balloons[i];
          b.group.position.y += b.vy * dt;
          b.group.position.x += Math.sin(tSec * 2.2 + b.swayPhase) * 0.003;
          if (b.group.position.y > 3.2) {
            this.gameGroup.remove(b.group);
            this.balloons.splice(i, 1);
          }
        }
      }
    }

    // 3. Update Pooled Burst Particles
    for (let i = 0; i < this.burstPool.length; i++) {
      const p = this.burstPool[i];
      if (p.life > 0) {
        p.life -= dt;
        p.mesh.position.addScaledVector(p.vel, dt);
        p.vel.y -= 3.5 * dt;
        p.mesh.material.opacity = Math.max(0, p.life * 2);
        if (p.life <= 0) {
          p.mesh.visible = false;
        }
      }
    }
  }
}
