// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.os4.systemuihook

import android.content.Context
import android.content.SharedPreferences
import io.github.libxposed.service.XposedService
import org.json.JSONObject

internal const val KEY_GLASS_CLOCK_WALLPAPER_EFFECTS = "lockscreen_glass_clock_wallpaper_effects"
internal const val KEY_EXTEND_WALLPAPER = "lockscreen_extend_wallpaper"
internal const val KEY_WALLPAPER_DEPTH_BACKGROUND_ONLY = "lockscreen_wallpaper_depth_background_only"
internal const val KEY_WALLPAPER_BLUR_STRENGTH = "lockscreen_wallpaper_blur_strength"
internal const val KEY_CLOCK_BLEND_TUNING = "lockscreen_clock_blend_tuning"

internal val LOCKSCREEN_WALLPAPER_EFFECTS_KEYS = setOf(
    KEY_GLASS_CLOCK_WALLPAPER_EFFECTS,
    KEY_EXTEND_WALLPAPER,
    KEY_WALLPAPER_DEPTH_BACKGROUND_ONLY,
    KEY_WALLPAPER_BLUR_STRENGTH,
    KEY_CLOCK_BLEND_TUNING,
)

internal data class LockscreenWallpaperEffects(
    val glass: Boolean = false,
    val extend: Boolean = false,
    val depthBackgroundOnly: Boolean = false,
    val wallpaperBlurStrength: Boolean = false,
    val clockBlendTuning: Boolean = false,
)

internal fun readLockscreenWallpaperEffects(prefs: SharedPreferences) = LockscreenWallpaperEffects(
    glass = prefs.getBoolean(KEY_GLASS_CLOCK_WALLPAPER_EFFECTS, false),
    extend = prefs.getBoolean(KEY_EXTEND_WALLPAPER, false),
    depthBackgroundOnly = prefs.getBoolean(KEY_WALLPAPER_DEPTH_BACKGROUND_ONLY, false),
    wallpaperBlurStrength = prefs.getBoolean(KEY_WALLPAPER_BLUR_STRENGTH, false),
    clockBlendTuning = prefs.getBoolean(KEY_CLOCK_BLEND_TUNING, false),
)

internal class LockscreenWallpaperEffectsStore(context: Context) {
    private val local = context.getSharedPreferences(REMOTE_PREFERENCE_GROUP, Context.MODE_PRIVATE)
    val settings get() = readLockscreenWallpaperEffects(local)

    fun syncRemote(service: XposedService) {
        val remote = service.getRemotePreferences(REMOTE_PREFERENCE_GROUP)
        fun read(key: String) = (if (local.contains(key)) local else remote).getBoolean(key, false)
        save(
            service,
            LockscreenWallpaperEffects(
                glass = read(KEY_GLASS_CLOCK_WALLPAPER_EFFECTS),
                extend = read(KEY_EXTEND_WALLPAPER),
                depthBackgroundOnly = read(KEY_WALLPAPER_DEPTH_BACKGROUND_ONLY),
                wallpaperBlurStrength = read(KEY_WALLPAPER_BLUR_STRENGTH),
                clockBlendTuning = read(KEY_CLOCK_BLEND_TUNING),
            ),
        )
    }

    fun save(service: XposedService?, value: LockscreenWallpaperEffects) {
        fun write(prefs: SharedPreferences) {
            prefs.edit()
                .putBoolean(KEY_GLASS_CLOCK_WALLPAPER_EFFECTS, value.glass)
                .putBoolean(KEY_EXTEND_WALLPAPER, value.extend)
                .putBoolean(KEY_WALLPAPER_DEPTH_BACKGROUND_ONLY, value.depthBackgroundOnly)
                .putBoolean(KEY_WALLPAPER_BLUR_STRENGTH, value.wallpaperBlurStrength)
                .putBoolean(KEY_CLOCK_BLEND_TUNING, value.clockBlendTuning)
                .apply()
        }
        write(local)
        service?.getRemotePreferences(REMOTE_PREFERENCE_GROUP)?.let(::write)
    }
}

internal fun completeLockscreenWallpaperEffectsPreset(values: JSONObject) {
    for (key in LOCKSCREEN_WALLPAPER_EFFECTS_KEYS) {
        if (!values.has(key)) values.put(key, JSONObject().put("type", "boolean").put("value", false))
    }
}
