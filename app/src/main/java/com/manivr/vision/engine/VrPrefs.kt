package com.manivr.vision.engine

import android.content.Context
import android.content.SharedPreferences

data class PanelLayoutState(
    val yawDeg: Float,
    val pitchDeg: Float,
    val distanceM: Float,
    val widthM: Float,
    val heightM: Float,
    val visible: Boolean,
    val isLocked: Boolean = false,
    val followHead: Boolean = false,
    val opacity: Float = 1.0f
)

class VrPrefs(context: Context) {

    private val prefs: SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun load(): VrConfig {
        val defaults = VrConfig()
        return VrConfig(
            lensPreset = readEnum(KEY_LENS_PRESET, defaults.lensPreset),
            environmentMode = readEnum(KEY_ENV_MODE, defaults.environmentMode),
            projectionMode = readEnum(KEY_PROJ_MODE, defaults.projectionMode),
            inputMode = readEnum(KEY_INPUT_MODE, defaults.inputMode),
            ipdMm = prefs.getFloat(KEY_IPD_MM, defaults.ipdMm),
            fovDeg = prefs.getFloat(KEY_FOV_DEG, defaults.fovDeg),
            screenDistanceM = prefs.getFloat(KEY_SCREEN_DIST, defaults.screenDistanceM),
            screenScale = prefs.getFloat(KEY_SCREEN_SCALE, defaults.screenScale),
            barrelK1 = prefs.getFloat(KEY_BARREL_K1, defaults.barrelK1),
            barrelK2 = prefs.getFloat(KEY_BARREL_K2, defaults.barrelK2),
            lock120Hz = prefs.getBoolean(KEY_LOCK_120HZ, defaults.lock120Hz),
            sbsEnabled = prefs.getBoolean(KEY_SBS_ENABLED, defaults.sbsEnabled),
            passthroughDimmer = prefs.getFloat(KEY_PASSTHROUGH_DIMMER, defaults.passthroughDimmer),
            passthroughOverlayOpacity = prefs.getFloat(KEY_PASSTHROUGH_OVERLAY, defaults.passthroughOverlayOpacity).coerceIn(0f, 1f),
            renderScale = prefs.getFloat(KEY_RENDER_SCALE, defaults.renderScale),
            swapHands = prefs.getBoolean(KEY_SWAP_HANDS, defaults.swapHands),
            showHandSkeleton = prefs.getBoolean(KEY_SHOW_SKELETON, defaults.showHandSkeleton),
            screenWarmth = prefs.getFloat(KEY_SCREEN_WARMTH, defaults.screenWarmth).coerceIn(0f, 1f),
            screenBrightness = prefs.getFloat(KEY_SCREEN_BRIGHTNESS, defaults.screenBrightness).coerceIn(0.3f, 1.2f),
            autoNextVideo = prefs.getBoolean(KEY_AUTO_NEXT_VIDEO, defaults.autoNextVideo),
            microgesturesEnabled = prefs.getBoolean(KEY_MICROGESTURES_ENABLED, defaults.microgesturesEnabled),
            workspaceLayoutMode = readEnum(KEY_WORKSPACE_LAYOUT, defaults.workspaceLayoutMode)
        )
    }

    fun save(config: VrConfig) {
        prefs.edit()
            .putString(KEY_LENS_PRESET, config.lensPreset.name)
            .putString(KEY_ENV_MODE, config.environmentMode.name)
            .putString(KEY_PROJ_MODE, config.projectionMode.name)
            .putString(KEY_INPUT_MODE, config.inputMode.name)
            .putFloat(KEY_IPD_MM, config.ipdMm)
            .putFloat(KEY_FOV_DEG, config.fovDeg)
            .putFloat(KEY_SCREEN_DIST, config.screenDistanceM)
            .putFloat(KEY_SCREEN_SCALE, config.screenScale)
            .putFloat(KEY_BARREL_K1, config.barrelK1)
            .putFloat(KEY_BARREL_K2, config.barrelK2)
            .putBoolean(KEY_LOCK_120HZ, config.lock120Hz)
            .putBoolean(KEY_SBS_ENABLED, config.sbsEnabled)
            .putFloat(KEY_PASSTHROUGH_DIMMER, config.passthroughDimmer)
            .putFloat(KEY_PASSTHROUGH_OVERLAY, config.passthroughOverlayOpacity.coerceIn(0f, 1f))
            .putFloat(KEY_RENDER_SCALE, config.renderScale)
            .putBoolean(KEY_SWAP_HANDS, config.swapHands)
            .putBoolean(KEY_SHOW_SKELETON, config.showHandSkeleton)
            .putFloat(KEY_SCREEN_WARMTH, config.screenWarmth.coerceIn(0f, 1f))
            .putFloat(KEY_SCREEN_BRIGHTNESS, config.screenBrightness.coerceIn(0.3f, 1.2f))
            .putBoolean(KEY_AUTO_NEXT_VIDEO, config.autoNextVideo)
            .putBoolean(KEY_MICROGESTURES_ENABLED, config.microgesturesEnabled)
            .putString(KEY_WORKSPACE_LAYOUT, config.workspaceLayoutMode.name)
            .apply()
    }

    fun savePanelLayouts(panels: Collection<SpatialPanel>) {
        val editor = prefs.edit()
        val ids = mutableSetOf<String>()
        for (p in panels) {
            ids.add(p.id)
            val prefix = "$PANEL_PREFIX${p.id}_"
            editor.putFloat("${prefix}yaw", p.yawDeg)
            editor.putFloat("${prefix}pitch", p.pitchDeg)
            editor.putFloat("${prefix}dist", p.distanceM)
            editor.putFloat("${prefix}w", p.widthM)
            editor.putFloat("${prefix}h", p.heightM)
            editor.putBoolean("${prefix}vis", p.visible)
            editor.putBoolean("${prefix}locked", p.isLocked)
            editor.putBoolean("${prefix}follow", p.followHead)
            editor.putFloat("${prefix}opacity", p.opacity)
        }
        editor.putStringSet(KEY_SAVED_PANEL_IDS, ids)
        editor.apply()
    }

    fun loadPanelLayout(panelId: String): PanelLayoutState? {
        val prefix = "$PANEL_PREFIX${panelId}_"
        if (!prefs.contains("${prefix}yaw")) return null
        return PanelLayoutState(
            yawDeg = prefs.getFloat("${prefix}yaw", 0f),
            pitchDeg = prefs.getFloat("${prefix}pitch", 0f),
            distanceM = prefs.getFloat("${prefix}dist", 2.4f).coerceIn(0.8f, 6.5f),
            widthM = prefs.getFloat("${prefix}w", 1.6f).coerceIn(0.3f, 6.0f),
            heightM = prefs.getFloat("${prefix}h", 1.0f).coerceIn(0.2f, 4.0f),
            visible = prefs.getBoolean("${prefix}vis", false),
            isLocked = prefs.getBoolean("${prefix}locked", false),
            followHead = prefs.getBoolean("${prefix}follow", false),
            opacity = prefs.getFloat("${prefix}opacity", 1.0f).coerceIn(0.4f, 1.0f)
        )
    }

    fun clearPanelLayouts() {
        val editor = prefs.edit()
        val ids = prefs.getStringSet(KEY_SAVED_PANEL_IDS, emptySet()).orEmpty()
        for (id in ids) {
            val prefix = "$PANEL_PREFIX${id}_"
            editor.remove("${prefix}yaw")
            editor.remove("${prefix}pitch")
            editor.remove("${prefix}dist")
            editor.remove("${prefix}w")
            editor.remove("${prefix}h")
            editor.remove("${prefix}vis")
            editor.remove("${prefix}locked")
            editor.remove("${prefix}follow")
            editor.remove("${prefix}opacity")
        }
        editor.remove(KEY_SAVED_PANEL_IDS)
        editor.apply()
    }

    fun getLastBrowserUrl(): String =
        prefs.getString(KEY_LAST_BROWSER_URL, "https://m.youtube.com") ?: "https://m.youtube.com"

    fun saveLastBrowserUrl(url: String) {
        if (url.isNotBlank()) {
            prefs.edit().putString(KEY_LAST_BROWSER_URL, url).apply()
        }
    }

    fun getVideoResumePosition(uriKey: String): Long =
        prefs.getLong(resumeKey(uriKey), 0L)

    fun saveVideoResumePosition(uriKey: String, posMs: Long) {
        prefs.edit().putLong(resumeKey(uriKey), posMs.coerceAtLeast(0L)).apply()
    }

    fun getBalloonBestScore(): Int =
        prefs.getInt(KEY_BALLOON_BEST_SCORE, 0)

    fun saveBalloonBestScore(score: Int) {
        if (score > getBalloonBestScore()) {
            prefs.edit().putInt(KEY_BALLOON_BEST_SCORE, score).apply()
        }
    }

    fun isKeepDrawingsEnabled(): Boolean =
        prefs.getBoolean(KEY_KEEP_DRAWINGS, true)

    fun setKeepDrawingsEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_KEEP_DRAWINGS, enabled).apply()
    }

    fun saveAirDrawingsJson(json: String) {
        prefs.edit().putString(KEY_AIR_DRAWINGS_JSON, json).apply()
    }

    fun loadAirDrawingsJson(): String? =
        prefs.getString(KEY_AIR_DRAWINGS_JSON, null)

    fun clearAirDrawingsJson() {
        prefs.edit().remove(KEY_AIR_DRAWINGS_JSON).apply()
    }

    fun save3DObjectsJson(json: String) {
        prefs.edit().putString(KEY_OBJECTS_3D_JSON, json).apply()
    }

    fun load3DObjectsJson(): String? =
        prefs.getString(KEY_OBJECTS_3D_JSON, null)

    fun clear3DObjectsJson() {
        prefs.edit().remove(KEY_OBJECTS_3D_JSON).apply()
    }

    private fun resumeKey(uriKey: String): String =
        "$RESUME_PREFIX${uriKey.hashCode()}_${uriKey.length}"

    private inline fun <reified T : Enum<T>> readEnum(key: String, fallback: T): T {
        val raw = prefs.getString(key, null) ?: return fallback
        return runCatching { enumValueOf<T>(raw) }.getOrDefault(fallback)
    }

    companion object {
        private const val PREFS_NAME = "mani_vr_vision_prefs"
        private const val KEY_LENS_PRESET = "lens_preset"
        private const val KEY_ENV_MODE = "environment_mode"
        private const val KEY_PROJ_MODE = "projection_mode"
        private const val KEY_INPUT_MODE = "input_mode"
        private const val KEY_IPD_MM = "ipd_mm"
        private const val KEY_FOV_DEG = "fov_deg"
        private const val KEY_SCREEN_DIST = "screen_distance_m"
        private const val KEY_SCREEN_SCALE = "screen_scale"
        private const val KEY_BARREL_K1 = "barrel_k1"
        private const val KEY_BARREL_K2 = "barrel_k2"
        private const val KEY_LOCK_120HZ = "lock_120hz"
        private const val KEY_SBS_ENABLED = "sbs_enabled"
        private const val KEY_PASSTHROUGH_DIMMER = "passthrough_dimmer"
        private const val KEY_PASSTHROUGH_OVERLAY = "passthrough_overlay_opacity"
        private const val KEY_RENDER_SCALE = "render_scale"
        private const val KEY_SWAP_HANDS = "swap_hands"
        private const val KEY_SHOW_SKELETON = "show_hand_skeleton"
        private const val KEY_SCREEN_WARMTH = "screen_warmth"
        private const val KEY_SCREEN_BRIGHTNESS = "screen_brightness"
        private const val KEY_AUTO_NEXT_VIDEO = "auto_next_video"
        private const val KEY_MICROGESTURES_ENABLED = "microgestures_enabled"
        private const val KEY_WORKSPACE_LAYOUT = "workspace_layout_mode"
        private const val KEY_LAST_BROWSER_URL = "last_browser_url"
        private const val KEY_SAVED_PANEL_IDS = "saved_panel_ids"
        private const val PANEL_PREFIX = "panel_layout_"
        private const val RESUME_PREFIX = "video_resume_"
        private const val KEY_BALLOON_BEST_SCORE = "balloon_pop_best_score"
        private const val KEY_KEEP_DRAWINGS = "air_draw_keep_drawings"
        private const val KEY_AIR_DRAWINGS_JSON = "air_draw_strokes_json"
        private const val KEY_OBJECTS_3D_JSON = "sandbox_3d_objects_json"
    }
}
