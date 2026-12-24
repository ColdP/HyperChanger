// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 btm_m
package btm.m.os4.systemuihook

import android.content.Context
import android.content.SharedPreferences
import io.github.libxposed.service.XposedService
import org.json.JSONObject

private const val KEY_ENABLED = "gesture_handle_material_enabled"
private const val KEY_OPACITY = "gesture_handle_material_opacity"
private const val KEY_BLUR = "gesture_handle_material_blur_percent"
internal const val GESTURE_MATERIAL_OPACITY_DEFAULT = 35
internal const val GESTURE_MATERIAL_BLUR_DEFAULT = 40

internal data class GestureHandleBlurSettings(
    val enabled: Boolean = false,
    val opacity: Int = GESTURE_MATERIAL_OPACITY_DEFAULT,
    val blur: Int = GESTURE_MATERIAL_BLUR_DEFAULT,
) {
    fun bounded() = copy(opacity = opacity.coerceIn(0, 100), blur = blur.coerceIn(0, 100))

    fun write(preferences: SharedPreferences) {
        preferences.edit()
            .putBoolean(KEY_ENABLED, enabled)
            .putInt(KEY_OPACITY, opacity)
            .putInt(KEY_BLUR, blur)
            .apply()
    }

    companion object {
        private val disabled = GestureHandleBlurSettings()

        fun forDraw(preferences: SharedPreferences): GestureHandleBlurSettings =
            if (preferences.getBoolean(KEY_ENABLED, false)) read(preferences) else disabled

        fun read(preferences: SharedPreferences) = GestureHandleBlurSettings(
            enabled = preferences.getBoolean(KEY_ENABLED, false),
            opacity = preferences.getInt(KEY_OPACITY, GESTURE_MATERIAL_OPACITY_DEFAULT),
            blur = preferences.getInt(KEY_BLUR, GESTURE_MATERIAL_BLUR_DEFAULT),
        ).bounded()
    }
}

internal class GestureHandleBlurSettingsStore(context: Context) {
    private val local = context.getSharedPreferences(REMOTE_PREFERENCE_GROUP, Context.MODE_PRIVATE)
    var settings = GestureHandleBlurSettings.read(local)
        private set

    fun syncRemote(service: XposedService) {
        settings = GestureHandleBlurSettings.read(local)
        settings.write(service.getRemotePreferences(REMOTE_PREFERENCE_GROUP))
    }

    fun update(service: XposedService?, value: GestureHandleBlurSettings) {
        settings = value.bounded()
        settings.write(local)
        service?.getRemotePreferences(REMOTE_PREFERENCE_GROUP)?.let(settings::write)
    }
}

internal fun completeGestureHandleBlurPreset(values: JSONObject) {
    val settings = GestureHandleBlurSettings(
        enabled = values.optJSONObject(KEY_ENABLED)?.optBoolean("value", false) ?: false,
        opacity = values.optJSONObject(KEY_OPACITY)?.optInt("value", GESTURE_MATERIAL_OPACITY_DEFAULT)
            ?: GESTURE_MATERIAL_OPACITY_DEFAULT,
        blur = values.optJSONObject(KEY_BLUR)?.optInt("value", GESTURE_MATERIAL_BLUR_DEFAULT)
            ?: GESTURE_MATERIAL_BLUR_DEFAULT,
    ).bounded()
    values.put(KEY_ENABLED, JSONObject().put("type", "boolean").put("value", settings.enabled))
    values.put(KEY_OPACITY, JSONObject().put("type", "int").put("value", settings.opacity))
    values.put(KEY_BLUR, JSONObject().put("type", "int").put("value", settings.blur))
}
