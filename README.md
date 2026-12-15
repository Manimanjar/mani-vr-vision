# Mani VR Vision

Native Android Kotlin VR media & passthrough engine targeting Poco X4 Pro 5G (Snapdragon 695, 2400x1080 120Hz AMOLED, Android 13/14) inside a VR Box.

## Stack
- **Gradle 8.7** / **AGP 8.5.2** / **Kotlin 1.9.24** / **JDK 17**
- **Media3 ExoPlayer 1.4.1** (HLS, DASH, local playback)
- **CameraX 1.3.4** + **MediaPipe Tasks Vision 0.10.14** (passthrough & hand tracking)
- **Shizuku 13.1.5** (system-level integration)
- **OpenGL ES** (`GLSurfaceView`) with 120Hz display mode locking
