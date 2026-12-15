package com.manivr.vision.engine

enum class LensPreset {
    VR_BOX_2,
    IRUSU,
    JIODIVE,
    PROCUS,
    CUSTOM
}

enum class EnvironmentMode {
    AMOLED_VOID,
    CINEMA_HALL,
    SPACE_NEBULA,
    MOON_SURFACE,
    STARRY_OCEAN,
    COZY_RAINY_NIGHT,
    PASSTHROUGH
}

enum class AspectRatioMode(val label: String, val ratio: Float) {
    AUTO("Auto", 0f),
    RATIO_16_9("16:9", 16f / 9f),
    CINEMASCOPE_21_9("21:9", 21f / 9f),
    RATIO_4_3("4:3", 4f / 3f),
    STRETCH_FILL("Stretch", 16f / 9f)
}

enum class ProjectionMode {
    FLAT_2D,
    CURVED_IMAX,
    SBS_3D,
    OU_3D,
    VR_180,
    VR_360
}

enum class InputMode {
    HYBRID_AUTO,
    HAND_TRACKING,
    GAZE_VOLUME,
    BLUETOOTH_HID
}

enum class WorkspaceLayoutMode {
    FREE_FLOAT,
    CURVED_CAROUSEL
}

data class VrConfig(
    val lensPreset: LensPreset = LensPreset.VR_BOX_2,
    val environmentMode: EnvironmentMode = EnvironmentMode.AMOLED_VOID,
    val projectionMode: ProjectionMode = ProjectionMode.CURVED_IMAX,
    val inputMode: InputMode = InputMode.HYBRID_AUTO,
    val ipdMm: Float = 63.0f,
    val fovDeg: Float = 96.0f,
    val screenDistanceM: Float = 3.0f,
    val screenScale: Float = 1.0f,
    val barrelK1: Float = 0.22f,
    val barrelK2: Float = 0.06f,
    val lock120Hz: Boolean = true,
    val sbsEnabled: Boolean = true,
    val passthroughDimmer: Float = 0.85f,
    val passthroughOverlayOpacity: Float = 0.0f,
    val renderScale: Float = 0.90f,
    val swapHands: Boolean = false,
    val showHandSkeleton: Boolean = true,
    val screenWarmth: Float = 0.0f,
    val screenBrightness: Float = 1.0f,
    val autoNextVideo: Boolean = true,
    val microgesturesEnabled: Boolean = true,
    val workspaceLayoutMode: WorkspaceLayoutMode = WorkspaceLayoutMode.FREE_FLOAT,
    val refreshRateHz: Int = 120,
    val showFpsThermalHud: Boolean = true,
    val dndHideNotifications: Boolean = false,
    val handTrackingEnabled: Boolean = true,
    val pinchSensitivity: Float = 0.50f,
    val gazeDwellClickEnabled: Boolean = false,
    val gazeDwellDurationSec: Float = 0.80f,
    val autoHideHandsInVideo: Boolean = true,
    val restoreSessionOnLaunch: Boolean = true,
    val defaultBtAvSyncMs: Int = 0,
    val keyboardSoundEnabled: Boolean = true,
    val eyeSwap: Boolean = false,
    val force2D: Boolean = false,
    val cinemaContrast: Float = 1.0f,
    val cinemaSaturation: Float = 1.0f,
    val cinemaGamma: Float = 1.0f,
    val aspectRatioMode: AspectRatioMode = AspectRatioMode.AUTO,
    val subtitleFontSizeSp: Float = 24f,
    val subtitleOffsetPitchDeg: Float = 0f,
    val subtitleBoxOpacity: Float = 0.45f,
    val subtitleSyncSec: Float = 0f
)
