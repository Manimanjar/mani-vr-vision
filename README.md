<div align="center">
  <img src="shared/icon.svg" alt="Mani VR Vision" width="96" height="96" />
  <h1>Mani VR Vision</h1>
  <p><strong>Dual-Platform Spatial Computing &amp; VR Cinema Engine for Android + VR Box</strong></p>

  <p>
    <a href="https://manimanjar.github.io/mani-vr-vision/"><img src="https://img.shields.io/badge/Live%20Web%20PWA-Launch%20Now-5EE0FF?style=for-the-badge&logo=googlechrome&logoColor=080C18" alt="Live Web PWA" /></a>
    <a href="https://github.com/Manimanjar/mani-vr-vision/actions/workflows/build-apk.yml"><img src="https://img.shields.io/badge/Android%20APK-v1.1.0%20arm64-7DFF6A?style=for-the-badge&logo=android&logoColor=080C18" alt="Android APK" /></a>
    <a href="https://github.com/Manimanjar/mani-vr-vision/actions/workflows/deploy-pages.yml"><img src="https://img.shields.io/github/actions/workflow/status/Manimanjar/mani-vr-vision/deploy-pages.yml?branch=main&style=for-the-badge&label=Pages%20Deploy" alt="Pages Deploy" /></a>
  </p>

  <p>
    <a href="https://manimanjar.github.io/mani-vr-vision/"><strong>Live Web App</strong></a> ·
    <a href="https://github.com/Manimanjar/mani-vr-vision/actions/workflows/build-apk.yml"><strong>Download Android APK</strong></a> ·
    <a href="PROJECT_LOG.md"><strong>Engineering Log (PROJECT_LOG.md)</strong></a>
  </p>
</div>

---

## Monorepo Architecture

**Mani VR Vision** unites a **zero-build WebXR/WebGL2 PWA** (`web/`) and a **native Android Kotlin OpenGL ES + Media3 + Shizuku APK** (`app/`) around a single source of truth (`shared/`) for lens presets, 3D worlds, and spatial bookmarks.

```mermaid
flowchart TB
    SHARED["shared/ (Single Source of Truth)<br/>icon.svg · vr-presets.json (5 Lenses, 7 Worlds, Bookmarks)"]
    WEB["web/ (Zero-Build WebGL2 + CSS3D PWA)<br/>Three.js r160 · MediaPipe Tasks Vision 0.10.14<br/>GitHub Pages -> manimanjar.github.io/mani-vr-vision"]
    APP["app/ (Native Android Kotlin APK v1.1.0)<br/>OpenGL ES + GLSurfaceView (120Hz) · Media3 1.4.1<br/>CameraX 1.3.4 · MediaPipe 0.10.14 · Shizuku 13.1.5"]
    SHARED -->|deploy-pages.yml copies to web/shared| WEB
    SHARED -->|Shared presets & brand identity| APP
```

### Repository Layout

| Path | Purpose | Deployment / Build |
| :--- | :--- | :--- |
| [`web/`](web/) | Zero-build ES module WebXR/WebGL2 + CSS3D Spatial OS & Cinema PWA | Auto-deployed via [`.github/workflows/deploy-pages.yml`](.github/workflows/deploy-pages.yml) |
| [`app/`](app/) | Native Android Kotlin APK (`minSdk 26`, `targetSdk 34`, `arm64-v8a`) | Signed Release & Debug APKs via [`.github/workflows/build-apk.yml`](.github/workflows/build-apk.yml) |
| [`shared/`](shared/) | Shared brand icon ([`icon.svg`](shared/icon.svg)) and [`vr-presets.json`](shared/vr-presets.json) | Bundled into `web/shared/` during Pages deploy |
| [`PROJECT_LOG.md`](PROJECT_LOG.md) | Complete chronological engineering log & module inventory | Tracked in repo |

---

## 3-Way Feature Comparison

| Capability | Legacy SK Vision (Web) | Mani VR Vision (Web PWA) | Mani VR Vision (Native Android APK) |
| :--- | :--- | :--- | :--- |
| **Install Footprint** | Browser URL | **Zero-install PWA** (instant load + offline shell) | Signed `arm64-v8a` APK (`v1.1.0`) |
| **Stereo Rendering** | Basic split | **Dual-Eye WebGL2 Stereo SBS** + Mono AR CSS3D | **Native OpenGL ES `GLSurfaceView`** (120Hz lock) |
| **Media & Codecs** | Basic HTML5 `<video>` | HTML5 + **Curved/Flat/180°/360°** + **2D/SBS/OU** + **Ambilight** + SRT/VTT + A-B Loop | **Media3 ExoPlayer 1.4.1** (MKV/HEVC/HLS/DASH), **Air-Stream Wi-Fi Server**, **Private Vault** |
| **Hand Tracking** | None / Experimental | **MediaPipe 0.10.14** (GPU/CPU, 1€ filter, 55ms pinch-freeze, auto-sleep) | **MediaPipe 0.10.14** + **CameraX 1.3.4** (`hand_landmarker.task` bundled) |
| **Passthrough & Peek** | Static camera | Live rear camera in Mono & Stereo SBS + **5s Quick Peek** | **CameraX** passthrough + **5s Quick Peek** + orientation/crop calibration |
| **3D Environments** | Static dark | **7 GPU Worlds** (MR Room, IMAX Hall, AMOLED Void, Space, Moon, Ocean, Rain) | **GPU Worlds** (IMAX Hall, AMOLED Void, Space, Moon, Ocean, Rain) + Room MR |
| **Spatial Apps & OS** | Single page | **10 Floating Spatial Panels** (YouTube, Browser, Spotify, Markets, Notes, Calc/Timer, Photos, Weather, Clock, Guide) | **Spatial Dock, Radial Ring, App Library, Pro Virtual Keyboard** |
| **Any-App VR Launch** | Not possible | Sandboxed `<iframe>` + Flat Touch Mode | **Shizuku 13.1.5** (`IShellService.aidl`) native Android app projection |
| **3D Sandbox** | None | **Air Draw** (4 colors, undo, Free/Shape), **Interactive 3D Objects**, **Balloon Pop Game** | **AirDrawingSystem**, **Interactive3DObjects**, **BalloonPopGame** |
| **Capture & Voice** | None | Canvas+Audio **WebM Recorder**, PNG **Snapshot**, **Web Speech** voice commands | **InVrScreenRecorder** + `RecordingForegroundService`, **SnapshotManager**, **VoiceCommandController** |
| **Comfort & Optics** | Fixed | **5 Lens Presets** (VR Box 2.0, Irusu, JioDive, Procus ONE, Custom), IPD/Scale/FOV/Vignette, Lying-Down Mode, AMOLED Dimmer/Warmth | Same **5 Lens Presets**, IPD/Scale/FOV/Vignette, Lying-Down Mode, **Onboarding & Calibration Dialog** |

---

## Quick Start Guide (Chrome Android + VR Box)

### Target Hardware Tips (Poco X4 Pro 5G & Similar Android Phones)
- **Display:** 2400×1080 120Hz AMOLED — enable **AMOLED Void** or **Night Dimmer + Warmth** for zero light-bleed in dark rooms.
- **Rear Camera:** Single usable wide camera in browser/CameraX — avoid covering the top-left lens bay inside your VR Box faceplate if using Passthrough or Hand Tracking.
- **Orientation:** Lock landscape or let **Enter VR (SBS)** request fullscreen + landscape + WakeLock automatically.
- **VR Box Lens Preset:** Start with **VR Box 2.0** (`IPD 63mm`, `Scale 0.92`, `FOV 96°`) in **Settings → Optics**, or pick **Irusu Play VR**, **JioDive**, **Procus ONE**, or **Custom**.

### Launching the Web PWA
1. Open **[https://manimanjar.github.io/mani-vr-vision/](https://manimanjar.github.io/mani-vr-vision/)** in Chrome on Android.
2. Allow **Camera** (for Passthrough & Hand Tracking) and **Motion/Orientation** when prompted (all features degrade gracefully if denied).
3. Tap **Enter VR (SBS)** in the bottom dock and place your phone into the VR Box.
4. *(Optional)* Tap **Install / Add to Home Screen** in Chrome for a standalone fullscreen PWA experience.

### Installing the Native Android APK
1. Download the latest signed release or debug APK from **[GitHub Actions (`build-apk.yml`)](https://github.com/Manimanjar/mani-vr-vision/actions/workflows/build-apk.yml)** or the repository **Releases** page.
2. Install on Android 8.0+ (`arm64-v8a`).
3. *(Optional for Any-App VR)* Install & start **Shizuku**, then grant permission inside Mani VR Vision.

---

## Gesture Cheat-Sheet

| Gesture | Action |
| :--- | :--- |
| **Index Point + Dwell (0.5s)** | Click hovered button / UI tile (with radial fill ring) |
| **Pinch & Release** | Click UI, toggle playback, or drag floating spatial panels / Menu header |
| **Double Pinch** | Focus / Center a spatial panel toward you |
| **Pinch & Hold (0.45s)** | Vertical Passthrough Dimmer (drag up/down to fade real world) |
| **Pinch & Hold (2.2s)** | Recenter horizon yaw |
| **Open Palm (0.45s)** | Open palm-anchored **2-Ring Radial App Menu** |
| **Closed Fist (0.28s)** | Close Radial Menu & active overlays |
| **Fist + Thumb Swipe** | Left/Right: Seek ±10s · Up/Down: Volume Boost (when Microgestures enabled) |
| **Two-Hand Pinch** | Resize Cinema screen or selected 3D object |
| **Gaze Dwell (0.8s)** | Hands-free click in Stereo SBS mode when Gaze Dwell is enabled |

---

## Bluetooth Gamepad & Keyboard Hotkeys

| Input | Action |
| :--- | :--- |
| `Space` / Gamepad `A` | Click hovered/gaze target or Play/Pause |
| `Arrow Left` / `Arrow Right` / D-Pad `L/R` | Seek `-10s` / `+10s` |
| `Arrow Up` / `Arrow Down` / D-Pad `U/D` | Passthrough opacity `+10%` / `-10%` |
| `R` / Gamepad `X` | Recenter Yaw |
| `L` | Lying-Down Mode (zenith recenter for bed viewing) |
| `V` / Gamepad `Y` | Toggle Stereo SBS / Mono AR |
| `T` | Toggle Theater Mode (hides HUD chrome) |
| `P` | Trigger 5-second Quick Peek passthrough |
| `M` / Gamepad `B` | Toggle 4-Tab Settings Hub |
| `B` | Toggle Voice Commands |

---

## Building & Deploying

- **Web PWA (GitHub Pages):** Any push to `main` touching `web/**` or `shared/**` runs [`.github/workflows/deploy-pages.yml`](.github/workflows/deploy-pages.yml), copies `shared/` into `web/shared/`, and publishes `web/` to GitHub Pages.
- **Native Android APK:** Any push to `main` touching `app/**`, `gradle/**`, `*.gradle*`, or `shared/**` runs [`.github/workflows/build-apk.yml`](.github/workflows/build-apk.yml) with JDK 17 + Gradle 8.7, downloads `hand_landmarker.task` into `app/src/main/assets/`, builds signed `app-release.apk` & `app-debug.apk`, verifies with `apksigner`, and publishes to GitHub Releases.
  - Local build: `./gradlew assembleDebug` (or `gradle assembleDebug` on Termux/CI).

---

For the complete engineering history, hardware findings, and module-by-module inventory, see **[`PROJECT_LOG.md`](PROJECT_LOG.md)**.
