import { cfg, presets, updateCfg, applyLensPreset } from './state.js';

export class VoiceAndCapture {
  constructor({ engine, cinema, onToast, onCommand }) {
    this.engine = engine;
    this.cinema = cinema;
    this.onToast = onToast || (() => {});
    this.onCommand = onCommand || (() => {});

    this.sfxCtx = null;
    this.recognition = null;
    this.listening = false;
    this.dictateTarget = null;
    this.onListenChange = null;

    // Recorder state
    this.mediaRecorder = null;
    this.recChunks = [];
    this.recording = false;
    this.recStartMs = 0;
    this.recTimer = 0;

    // Snapshot state
    this.snapPending = false;
    this.snapCanvas = document.createElement('canvas');
    this.snapCtx = this.snapCanvas.getContext('2d');
    this.lastSnapBlob = null;
    this.lastSnapUrl = null;
  }

  _ensureSfx() {
    if (!this.sfxCtx) {
      const AC = window.AudioContext || window.webkitAudioContext;
      if (AC) this.sfxCtx = new AC();
    }
    if (this.sfxCtx && this.sfxCtx.state === 'suspended') {
      this.sfxCtx.resume().catch(() => {});
    }
    return this.sfxCtx;
  }

  // 400ms 660Hz Web Audio sine beep
  playSoundTest() {
    const ctx = this._ensureSfx();
    if (!ctx) return;
    const now = ctx.currentTime;
    const osc = ctx.createOscillator();
    const gain = ctx.createGain();
    osc.type = 'sine';
    osc.frequency.setValueAtTime(660, now);
    gain.gain.setValueAtTime(0.001, now);
    gain.gain.exponentialRampToValueAtTime(0.28, now + 0.025);
    gain.gain.exponentialRampToValueAtTime(0.001, now + 0.4);
    osc.connect(gain);
    gain.connect(ctx.destination);
    osc.start(now);
    osc.stop(now + 0.41);
    this.onToast('Sound Test: 660Hz beep');
  }

  playKeyClick() {
    const ctx = this._ensureSfx();
    if (!ctx) return;
    const now = ctx.currentTime;
    const osc = ctx.createOscillator();
    const gain = ctx.createGain();
    osc.type = 'triangle';
    osc.frequency.setValueAtTime(920, now);
    osc.frequency.exponentialRampToValueAtTime(340, now + 0.028);
    gain.gain.setValueAtTime(0.08, now);
    gain.gain.exponentialRampToValueAtTime(0.001, now + 0.03);
    osc.connect(gain);
    gain.connect(ctx.destination);
    osc.start(now);
    osc.stop(now + 0.032);
  }

  playPopSound() {
    const ctx = this._ensureSfx();
    if (!ctx) return;
    const now = ctx.currentTime;
    const osc = ctx.createOscillator();
    const gain = ctx.createGain();
    osc.type = 'sine';
    osc.frequency.setValueAtTime(480, now);
    osc.frequency.exponentialRampToValueAtTime(140, now + 0.09);
    gain.gain.setValueAtTime(0.24, now);
    gain.gain.exponentialRampToValueAtTime(0.001, now + 0.095);
    osc.connect(gain);
    gain.connect(ctx.destination);
    osc.start(now);
    osc.stop(now + 0.1);
  }

  playChime() {
    const ctx = this._ensureSfx();
    if (!ctx) return;
    const notes = [523.25, 659.25, 783.99, 1046.5];
    notes.forEach((freq, i) => {
      const now = ctx.currentTime + i * 0.14;
      const osc = ctx.createOscillator();
      const gain = ctx.createGain();
      osc.type = 'sine';
      osc.frequency.setValueAtTime(freq, now);
      gain.gain.setValueAtTime(0.001, now);
      gain.gain.exponentialRampToValueAtTime(0.2, now + 0.02);
      gain.gain.exponentialRampToValueAtTime(0.001, now + 0.45);
      osc.connect(gain);
      gain.connect(ctx.destination);
      osc.start(now);
      osc.stop(now + 0.46);
    });
  }

  toggleVoice(dictateInput = null) {
    const SR = window.SpeechRecognition || window.webkitSpeechRecognition;
    if (!SR) {
      this.onToast('SpeechRecognition unavailable in this browser');
      return;
    }
    if (this.listening && this.recognition) {
      this.recognition.stop();
      return;
    }
    this.dictateTarget = dictateInput;
    this.recognition = new SR();
    this.recognition.continuous = !dictateInput;
    this.recognition.interimResults = false;
    this.recognition.lang = 'en-US';

    this.recognition.onresult = (ev) => {
      const last = ev.results[ev.results.length - 1];
      if (!last?.isFinal) return;
      const transcript = last[0].transcript.trim();
      if (this.dictateTarget) {
        const el = this.dictateTarget;
        const val = el.value || '';
        el.value = val ? `${val} ${transcript}` : transcript;
        el.dispatchEvent(new Event('input', { bubbles: true }));
        this.onToast(`Dictated: "${transcript}"`);
      } else {
        this._handleCommandTranscript(transcript);
      }
    };

    this.recognition.onend = () => {
      this.listening = false;
      this.dictateTarget = null;
      this.onListenChange?.(false);
    };

    this.recognition.onerror = () => {
      this.listening = false;
      this.dictateTarget = null;
      this.onListenChange?.(false);
    };

    this.recognition.start();
    this.listening = true;
    this.onListenChange?.(true);
    this.onToast(dictateInput ? 'Speak to dictate...' : 'Voice commands listening...');
  }

  _handleCommandTranscript(text) {
    const t = text.toLowerCase();
    for (const [cmd, phrases] of Object.entries(presets.voiceCommands || {})) {
      if (phrases.some((p) => t.includes(p))) {
        this.onCommand(cmd);
        return;
      }
    }
    // Extended panel voice shortcuts
    const panelMatches = [
      ['youtube', 'youtube'],
      ['browser', 'browser'],
      ['spotify', 'spotify'],
      ['markets', 'markets'],
      ['stocks', 'markets'],
      ['keyboard', 'keyboard'],
      ['notes', 'notes'],
      ['sticky', 'notes'],
      ['weather', 'weather'],
      ['clock', 'clock'],
      ['photos', 'photos'],
      ['draw', 'draw'],
      ['balloon', 'game'],
      ['pop game', 'game'],
      ['settings', 'menu']
    ];
    for (const [kw, act] of panelMatches) {
      if (t.includes(kw)) {
        this.onCommand(act);
        return;
      }
    }
    this.onToast(`Heard: "${text}"`);
  }

  // Composite Snapshot (Camera + WebGL + Active Spatial Panels + Watermark)
  requestSnapshot(panelsMgr) {
    this.snapPending = true;
    this._snapPanelsMgr = panelsMgr;
  }

  captureIfPending() {
    if (!this.snapPending) return;
    this.snapPending = false;

    const w = this.engine.glCanvas.width || window.innerWidth;
    const h = this.engine.glCanvas.height || window.innerHeight;
    this.snapCanvas.width = w;
    this.snapCanvas.height = h;
    const ctx = this.snapCtx;

    ctx.fillStyle = '#000000';
    ctx.fillRect(0, 0, w, h);

    // 1. Passthrough Camera (cover cropped)
    const cam = this.engine.camVideo;
    if (this.engine.camActive && cam.readyState >= 2 && this.engine.effectivePassthrough > 0.02) {
      const vw = cam.videoWidth || 1280;
      const vh = cam.videoHeight || 720;
      const scale = Math.max(w / vw, h / vh);
      const dw = vw * scale;
      const dh = vh * scale;
      ctx.save();
      ctx.globalAlpha = this.engine.effectivePassthrough;
      ctx.drawImage(cam, (w - dw) * 0.5, (h - dh) * 0.5, dw, dh);
      ctx.restore();
    }

    // 2. WebGL Canvas (worlds, cinema, 3D objects, drawings, balloons, 360 photos)
    ctx.drawImage(this.engine.glCanvas, 0, 0, w, h);

    // 3. Open CSS3D Spatial Panels representation
    if (this._snapPanelsMgr && !cfg.sbsMode) {
      const openList = this._snapPanelsMgr.getOpenPanelsSummary();
      openList.forEach((p, idx) => {
        const bx = 28 + (idx % 3) * 210;
        const by = 64 + Math.floor(idx / 3) * 68;
        ctx.fillStyle = 'rgba(10, 17, 36, 0.82)';
        ctx.strokeStyle = '#5ee0ff';
        ctx.lineWidth = 2;
        ctx.beginPath();
        ctx.roundRect(bx, by, 196, 52, 10);
        ctx.fill();
        ctx.stroke();
        ctx.fillStyle = '#eef6ff';
        ctx.font = '700 15px system-ui, sans-serif';
        ctx.fillText(p.title, bx + 12, by + 24);
        ctx.fillStyle = '#8ea7c9';
        ctx.font = '12px system-ui, sans-serif';
        ctx.fillText(p.subtitle || 'Spatial AR Window', bx + 12, by + 42);
      });
    }

    // 4. Watermark
    ctx.fillStyle = 'rgba(8, 12, 24, 0.78)';
    ctx.beginPath();
    ctx.roundRect(w - 220, h - 46, 204, 32, 999);
    ctx.fill();
    ctx.strokeStyle = 'rgba(94, 224, 255, 0.6)';
    ctx.lineWidth = 1.5;
    ctx.stroke();
    ctx.fillStyle = '#5ee0ff';
    ctx.font = '700 14px system-ui, sans-serif';
    ctx.textAlign = 'right';
    ctx.fillText('Mani VR Vision', w - 28, h - 25);
    ctx.textAlign = 'left';

    this.snapCanvas.toBlob((blob) => {
      if (!blob) return;
      if (this.lastSnapUrl) URL.revokeObjectURL(this.lastSnapUrl);
      this.lastSnapBlob = blob;
      this.lastSnapUrl = URL.createObjectURL(blob);
      this._showSnapshotModal(this.lastSnapUrl, blob);
    }, 'image/jpeg', 0.92);
  }

  _showSnapshotModal(url, blob) {
    const modal = document.getElementById('snapshot-modal');
    const img = document.getElementById('snap-preview');
    const dl = document.getElementById('snap-download');
    const shareBtn = document.getElementById('snap-share');
    img.src = url;
    dl.href = url;
    dl.download = `mani-vr-${Date.now()}.jpg`;
    shareBtn.classList.toggle('hidden', !navigator.share);
    shareBtn.onclick = async () => {
      try {
        const file = new File([blob], `mani-vr-${Date.now()}.jpg`, { type: 'image/jpeg' });
        if (navigator.canShare && navigator.canShare({ files: [file] })) {
          await navigator.share({ title: 'Mani VR Vision', files: [file] });
        } else {
          await navigator.share({ title: 'Mani VR Vision', text: 'Captured in Mani VR Vision' });
        }
      } catch {}
    };
    modal.classList.remove('hidden');
  }

  // In-VR WebM Screen Recorder
  toggleRecording() {
    if (this.recording) {
      this.stopRecording();
    } else {
      this.startRecording();
    }
  }

  startRecording() {
    if (this.recording) return;
    if (!this.engine.glCanvas.captureStream || typeof MediaRecorder === 'undefined') {
      this.onToast('MediaRecorder unavailable on this browser');
      return;
    }
    try {
      const stream = this.engine.glCanvas.captureStream(30);
      const mime = MediaRecorder.isTypeSupported('video/webm;codecs=vp9')
        ? 'video/webm;codecs=vp9'
        : 'video/webm';
      this.recChunks = [];
      this.mediaRecorder = new MediaRecorder(stream, { mimeType: mime });
      this.mediaRecorder.ondataavailable = (ev) => {
        if (ev.data && ev.data.size > 0) this.recChunks.push(ev.data);
      };
      this.mediaRecorder.onstop = () => {
        const blob = new Blob(this.recChunks, { type: 'video/webm' });
        const url = URL.createObjectURL(blob);
        const a = document.createElement('a');
        a.href = url;
        a.download = `mani-vr-rec-${Date.now()}.webm`;
        a.click();
        setTimeout(() => URL.revokeObjectURL(url), 4000);
        this.onToast('Saved .webm VR recording');
      };
      this.mediaRecorder.start(400);
      this.recording = true;
      this.recStartMs = performance.now();
      const badge = document.getElementById('rec-badge');
      badge.classList.remove('hidden');
      this.recTimer = setInterval(() => {
        const s = Math.floor((performance.now() - this.recStartMs) / 1000);
        const mm = String(Math.floor(s / 60)).padStart(2, '0');
        const ss = String(s % 60).padStart(2, '0');
        badge.textContent = `● REC ${mm}:${ss}`;
      }, 500);
      this.onToast('Recording WebGL VR session...');
    } catch {
      this.onToast('Failed to start screen recorder');
    }
  }

  stopRecording() {
    if (!this.recording) return;
    this.recording = false;
    clearInterval(this.recTimer);
    document.getElementById('rec-badge').classList.add('hidden');
    if (this.mediaRecorder && this.mediaRecorder.state !== 'inactive') {
      this.mediaRecorder.stop();
    }
  }

  // 30-Second Interactive 4-Step First-Run Tutorial
  launchTutorial(openPalmCallback) {
    const modal = document.getElementById('tutorial-modal');
    const stepEl = document.getElementById('tut-step-title');
    const descEl = document.getElementById('tut-step-desc');
    const actionArea = document.getElementById('tut-action-area');
    const progEl = document.getElementById('tut-progress');
    let step = 0;

    const renderStep = () => {
      progEl.textContent = `Step ${step + 1} / 4`;
      actionArea.innerHTML = '';

      if (step === 0) {
        stepEl.textContent = '1. Choose View Mode & Headset';
        descEl.textContent = 'Pick Mono AR (camera passthrough) or Dual-Eye VR SBS + your lens preset.';
        const row = document.createElement('div');
        row.className = 'btn-row';
        const bMono = document.createElement('button');
        bMono.className = 'hud-btn primary';
        bMono.textContent = 'Mono AR';
        bMono.onclick = () => { this.engine.setSbsMode(false); step = 1; renderStep(); };
        const bSbs = document.createElement('button');
        bSbs.className = 'hud-btn';
        bSbs.textContent = 'VR SBS (VR Box 2.0)';
        bSbs.onclick = () => { applyLensPreset('VR_BOX_2'); this.engine.setSbsMode(true); step = 1; renderStep(); };
        row.append(bMono, bSbs);
        actionArea.appendChild(row);
      } else if (step === 1) {
        stepEl.textContent = '2. Pinch Click Test';
        descEl.textContent = 'Pinch your thumb & index finger (or tap) the glowing button below.';
        const btn = document.createElement('button');
        btn.className = 'hud-btn primary large';
        btn.setAttribute('data-xr-click', '');
        btn.textContent = 'Pinch / Tap Me!';
        btn.onclick = () => {
          this.playKeyClick();
          step = 2;
          renderStep();
        };
        actionArea.appendChild(btn);
      } else if (step === 2) {
        stepEl.textContent = '3. Passthrough Dimmer Scroll Test';
        descEl.textContent = 'Pinch empty space and drag up/down, or slide below to dim reality.';
        const slider = document.createElement('input');
        slider.type = 'range';
        slider.min = '0';
        slider.max = '1';
        slider.step = '0.05';
        slider.value = String(cfg.passthroughAlpha);
        slider.oninput = (e) => updateCfg({ passthroughAlpha: parseFloat(e.target.value) });
        const nextBtn = document.createElement('button');
        nextBtn.className = 'hud-btn primary';
        nextBtn.textContent = 'Looks Great →';
        nextBtn.onclick = () => { step = 3; renderStep(); };
        actionArea.append(slider, nextBtn);
      } else {
        stepEl.textContent = '4. Open Palm Radial Ring';
        descEl.textContent = 'Hold an open palm for 0.45s anytime to open the app wheel, or test it now!';
        const testBtn = document.createElement('button');
        testBtn.className = 'hud-btn primary';
        testBtn.textContent = 'Preview Palm Ring & Finish';
        testBtn.onclick = () => {
          updateCfg({ tutorialDone: true });
          modal.classList.add('hidden');
          openPalmCallback?.();
        };
        actionArea.appendChild(testBtn);
      }
    };

    document.getElementById('tut-skip').onclick = () => {
      updateCfg({ tutorialDone: true });
      modal.classList.add('hidden');
    };
    renderStep();
    modal.classList.remove('hidden');
  }
}
