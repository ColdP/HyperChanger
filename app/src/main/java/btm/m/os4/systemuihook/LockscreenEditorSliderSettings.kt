// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.os4.systemuihook

import android.content.Context
import android.content.SharedPreferences
import android.provider.Settings
import org.json.JSONObject

internal enum class LockscreenEditorSlider(
    val key: String,
    val labelKey: String,
    val label: String,
) {
    WALLPAPER_BLUR("lockscreen_editor_wallpaper_blur", "wallpaperBlurAmount", "模糊度"),
    CLOCK_TRANSPARENCY("lockscreen_editor_blend_transparency", "clockBlendTransparency", "透明度"),
    CLOCK_BLUR("lockscreen_editor_blend_blur", "clockBlendBlurAmount", "模糊度");

    fun defaultValue(): Int = if (this == CLOCK_TRANSPARENCY) 0 else 100

    fun systemValue(context: Context): Int? = runCatching {
        Settings.System.getInt(context.contentResolver, key, -1).takeIf { it in 0..100 }
    }.getOrNull()

    fun read(context: Context, prefs: SharedPreferences): Int =
        systemValue(context) ?: prefs.getInt(key, defaultValue()).coerceIn(0, 100)

    fun save(context: Context, value: Int, allowRootFallback: Boolean = false): Boolean =
        writeLockscreenClockGlassIntSystem(context, key, value.coerceIn(0, 100), allowRootFallback = allowRootFallback)
}

internal fun completeLockscreenEditorSliderPreset(values: JSONObject, context: Context? = null) {
    for (slider in LockscreenEditorSlider.entries) {
        val live = context?.let(slider::systemValue)
        if (live != null || !values.has(slider.key)) {
            val value = live ?: slider.defaultValue()
            values.put(slider.key, JSONObject().put("type", "int").put("value", value))
        }
    }
}

internal fun restoreLockscreenEditorSliderSettings(context: Context, prefs: SharedPreferences? = null) {
    for (slider in LockscreenEditorSlider.entries) {
        val default = slider.defaultValue()
        writeLockscreenClockGlassIntSystem(context, slider.key, prefs?.getInt(slider.key, default) ?: default)
    }
}
