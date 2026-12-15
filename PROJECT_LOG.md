# Mani VR Vision — Engineering & Build Log

A chronological engineering record of **Mani VR Vision**, from initial WebXR prototype audit through native Android OpenGL ES 3D development, real-world Poco X4 Pro 5G hardware calibration, and the final dual-platform monorepo uniting the **Native Android APK (`v1.1.0`)** and **Zero-Build Flagship Web PWA**.

---

## 1. Chronological Engineering Journey

### Phase 1 — Initial Audit & Native Android Foundation (`cef6ece`)
- Audited early single-file WebXR cinema prototypes (`index.html` / `cast.html`) to identify bottlenecks: uncalibrated lens optics, jittery hand cursors, lack of native MKV/HEVC playback, and inability to launch arbitrary Android apps inside VR.
- Architected **Mani VR Vision** as a native Android Kotlin application (`com.manivr.vision`, `minSdk 26`, `targetSdk 34`) built on:
  - **OpenGL ES (`GLSurfaceView`)** with custom `GlShaders` & `GlMeshes` and 120Hz display mode locking.
  - **Media3 ExoPlayer 1.4.1** (`exoplayer`, `hls`, `dash`, `datasource`, `ui`) for hardware-accelerated local and network video playback.
  - **CameraX 1.3.4** + **MediaPipe Tasks Vision 0.10.14** for rear-camera passthrough and 21-landmark hand tracking.
  - **Shizuku 13.1.5** (`IShellService.aidl` + `ShellUserService`) for privileged system-level app launching and window projection.

### Phase 2 — Hardware Realities & CI/CD Optimization (`8a8c137` – `200dd9f`)
- **Target Device Profile:** Poco X4 Pro 5G (Snapdragon 695, 2400×1080 120Hz AMOLED, Android 13/14) mounted inside a standard smartphone VR Box.
- **Camera & NDK Findings:**
  - Restricted NDK ABI filter to `arm64-v8a` (`app/build.gradle.kts`) to cut APK size and speed up CI builds.
  - Bundled `hand_landmarker.task` directly into `app/src/main/assets/` during CI (`build-apk.yml`) instead of relying on runtime network downloads.
  - **Real-World Device Test Fixes (`200dd9f`):**
    - Fixed rear camera passthrough 90° orientation rotation and aspect-ratio center-cropping so the passthrough feed matches natural eye perspective.
    - Fixed live hand skeleton overlay alignment (`toScr` cover mapping) and `ByteBuffer` smart-cast issues in `HandTrackingController`.
    - Added **Mono Direct Touch** mode, Quest-scale **Spatial Dock**, **Cinema Home**, and adaptive launcher icon (`ic_launcher.xml`).

### Phase 3 — Spatial OS, Hand Tracking V2 & Pro Cinema (`b9a3b46` – `5e34ac8`)
- **Hand Tracking V2 & Microgestures (`e5209d4`, `c823ddc`):**
  - Integrated `OneEuroFilter` for adaptive cursor smoothing without lag, plus a **55ms pinch-drop cursor freeze** to prevent target drift when closing fingers.
  - Added **Passthrough Dial** (vertical pinch-drag), **Two-Hand Pinch Scale**, **Fist Thumb-Swipe Microgestures**, and **5-second Quick Peek**.
- **3D Sandbox (`b66dc52`):**
  - Built stereoscopic `Interactive3DObjects`, `AirDrawingSystem`, and `BalloonPopGame` with clean mode isolation.
- **Pro Cinema V2 & GPU Worlds (`c39d478`):**
  - Added `WifiMediaServer` (Air-Stream), `PrivateVaultManager`, `SpatialPhotoViewer` (360°/3D photos), `AudioEnhancerController`, and 3+ GPU shader worlds.
- **Spatial OS & Capture (`cea6b7f`, `5e34ac8`, `b246bed`):**
  - Implemented 4-tab `SettingsHubPanel`, `ProVirtualKeyboard`, `AppLibraryPanel`, `RadialAppRing`, `OnboardingTutorialOverlay`, `CalibrationDialogView`, `SessionRecoveryManager`, `SpatialStickyNotes` (with `headYaw`/`headPitch` from `OrientationTracker`), `UtilityWidgetsPanel`, `InVrScreenRecorder` + `RecordingForegroundService`, and `SnapshotManager`.
  - Configured signed `v1.1.0` (`versionCode 2`) release pipeline with `apksigner` verification and GitHub Releases publishing.

### Phase 4 — Dual-Platform Pivot: Zero-Build Web PWA + Unified Monorepo (`4ec30d7` – `dbe510d`)
- Recognized that a zero-install **WebGL2 + CSS3D PWA** unlocks instant access on any Android phone with Chrome (no sideloading or Shizuku required), while the **Native APK** remains essential for Media3 MKV/HEVC playback, Air-Stream, Private Vault, and Shizuku Any-App projection.
- Created `shared/` (`icon.svg`, `vr-presets.json`) as the single source of truth for both platforms.
- Built the modular ES6 WebXR/WebGL2 engine under `web/` using Three.js `r160` + MediaPipe `0.10.14`:
  - `engine.js` (zero-allocation `_renderFrame`, Dual-Eye Stereo SBS, 7 GPU shader worlds, 2fps Ambilight, 3DoF gyro + Lying-Down mode).
  - `hands.js` (1€ filter, 55ms pinch-freeze, auto-sleep after 6s, open-palm radial menu, fist microgestures, gamepad & keyboard).
  - `cinema.js` (curved/flat/180°/360° screens, 2D/SBS/OU stereo, SRT/VTT subtitles, A-B loop, WebAudio gain boost).
  - `panels.js`, `sandbox.js`, `voice.js`, `state.js`, `main.js`.
- Added `.github/workflows/deploy-pages.yml` to automatically bundle `shared/` into `web/shared/` and deploy to GitHub Pages.

---

## 2. Complete Module-by-Module Inventory

### `shared/` — Cross-Platform Single Source of Truth
| File | Role |
| :--- | :--- |
| `shared/icon.svg` | Vector brand icon used as Web favicon/PWA icon and Android adaptive icon reference |
| `shared/vr-presets.json` | Canonical `appVersion` (`1.1.0`), 5 lens presets (`VR_BOX_2`, `IRUSU`, `JIODIVE`, `PROCUS`, `CUSTOM`), 7 worlds, and default spatial bookmarks |

### `web/` — Zero-Build WebGL2 + CSS3D PWA
| File | Role |
| :--- | :--- |
| `web/index.html` | App shell, importmap (`three@0.160.0`, `@mediapipe/tasks-vision@0.10.14`), HUD, 2-ring Radial Menu, Dock, 4-tab Settings Hub |
| `web/styles.css` | Glassmorphic spatial UI, Stereo SBS split-screen layout, gaze reticle, and floating panel styling |
| `web/manifest.json` | PWA manifest for standalone fullscreen Android installation |
| `web/js/state.js` | Persistent `localStorage` config (`cfg`), preset hydration from `vr-presets.json`, world & lens definitions |
| `web/js/engine.js` | `XREngine`: Three.js WebGL2 + CSS3DRenderer, Mono AR & Dual-Eye Stereo SBS, 7 GPU shader worlds, 3DoF gyro, Lying-Down mode, 2fps Ambilight, AMOLED comfort overlay |
| `web/js/hands.js` | `HandsController`: MediaPipe HandLandmarker (GPU/CPU fallback), `OneEuroFilter`, 55ms pinch-freeze, auto-sleep, open-palm radial ring, fist microgestures, gaze dwell, gamepad & keyboard |
| `web/js/cinema.js` | `CinemaController`: Local/URL video, Curved/Flat/180°/360° geometry, 2D/SBS/OU UV mapping, SRT/VTT parser, A-B loop, WebAudio gain boost |
| `web/js/panels.js` | `SpatialPanelManager`: 10 floating CSS3D/Flat-Touch panels (YouTube, Browser, Spotify, Markets, Keyboard, Notes, Calc/Timer, Photos, Weather, Clock, Guide) with pin/follow/focus/depth |
| `web/js/sandbox.js` | `SandboxController`: 3D Air Draw (4 colors, undo, Free/Shape), Interactive 3D Objects (Planet, Rocket, Torus), Balloon Pop Game |
| `web/js/voice.js` | `VoiceAndCaptureController`: Web Speech API voice commands, PNG Snapshot capture, Canvas+Audio WebM screen recorder |
| `web/js/main.js` | Bootstraps all controllers, binds HUD/Dock/Radial/Settings UI, runs diagnostic telemetry & permission flows |

### `app/` — Native Android Kotlin APK (`com.manivr.vision`)
| Package / File | Role |
| :--- | :--- |
| `MainActivity.kt` | Entry point, permission orchestration, lifecycle, 120Hz display mode lock, and host coordination |
| `engine/SpatialRenderer.kt` | OpenGL ES `GLSurfaceView.Renderer` driving Mono/Stereo SBS rendering and virtual worlds |
| `engine/GlShaders.kt`, `GlMeshes.kt` | GLSL shaders and 3D mesh builders (curved screens, spheres, worlds, UI quads) |
| `engine/OrientationTracker.kt` | Android rotation vector / gyro sensor fusion with yaw recentering & lying-down zenith offset |
| `engine/PassthroughController.kt` | CameraX rear-camera feed bound to OpenGL external OES texture with orientation/crop correction |
| `engine/SpatialPanel.kt`, `VrConfig.kt`, `VrPrefs.kt` | Spatial window transforms, configuration model, and `SharedPreferences` persistence |
| `engine/InVrScreenRecorder.kt`, `RecordingForegroundService.kt`, `SnapshotManager.kt` | In-VR MediaProjection/GL video recording foreground service and PNG snapshot capture |
| `cinema/CinemaPlayerManager.kt` | Media3 ExoPlayer 1.4.1 playback (local/HLS/DASH, 2D/SBS/OU, 180°/360°) |
| `cinema/AudioEnhancerController.kt` | Android `LoudnessEnhancer` / audio boost & spatialization |
| `cinema/WifiMediaServer.kt` | Embedded Air-Stream HTTP server for wireless phone/PC media streaming |
| `cinema/PrivateVaultManager.kt`, `SpatialPhotoViewer.kt` | PIN/biometric-protected media vault and 360°/3D photo viewer |
| `input/HandTrackingController.kt` | CameraX analyzer + MediaPipe `hand_landmarker.task` inference |
| `input/HybridInputManager.kt`, `OneEuroFilter.kt`, `VoiceCommandController.kt` | Unified pinch/dwell/microgesture/gaze/gamepad/voice input router |
| `apps/ShizukuAppRunner.kt`, `ShellUserService.kt`, `IShellService.aidl` | Shizuku privileged binder service for launching & projecting native Android apps |
| `browser/SpatialBrowserPanel.kt` | Native Android `WebView` spatial browser panel |
| `sandbox/AirDrawingSystem.kt`, `Interactive3DObjects.kt`, `BalloonPopGame.kt` | Stereoscopic 3D drawing, interactive meshes, and spatial mini-game |
| `ui/SpatialDockPanel.kt`, `RadialAppRing.kt`, `AppLibraryPanel.kt` | Spatial launcher dock, 2-ring radial menu, and installed app library |
| `ui/SettingsHubPanel.kt`, `ProVirtualKeyboard.kt`, `VirtualPanelHost.kt` | 4-tab Quest-style settings hub, virtual keyboard, and Android View-to-GL texture host |
| `ui/CalibrationDialogView.kt`, `OnboardingTutorialOverlay.kt`, `SessionRecoveryManager.kt` | IPD/FOV calibration wizard, first-run tutorial, and crash/session state recovery |
| `widgets/ClockWidgetPanel.kt`, `WeatherWidgetPanel.kt`, `UtilityWidgetsPanel.kt`, `SpatialStickyNotes.kt`, `ControlsGuidePanel.kt` | Floating spatial utility widgets, sticky notes, and controls cheat-sheet |

### `.github/workflows/` — CI/CD Automation
| Workflow | Trigger | Output |
| :--- | :--- | :--- |
| `deploy-pages.yml` | Push to `main` (`web/**`, `shared/**`, workflow) | Copies `shared/` into `web/shared/` and deploys to GitHub Pages |
| `build-apk.yml` | Push to `main` (`app/**`, `gradle/**`, `shared/**`, workflow) | Downloads MediaPipe model, builds & verifies signed `v1.1.0` `arm64-v8a` APKs, publishes to GitHub Releases |
