package com.manivr.vision.engine

import android.content.Context
import android.content.SharedPreferences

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
            renderScale = prefs.getFloat(KEY_RENDER_SCALE, defaults.renderScale)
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
            .putFloat(KEY_RENDER_SCALE, config.renderScale)
            .apply()
    }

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
        private const val KEY_RENDER_SCALE = "render_scale"
    }
}
