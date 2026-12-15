// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 btm_m
package btm.m.os4.systemuihook

import android.content.Context
import android.content.SharedPreferences
import io.github.libxposed.service.XposedService
import org.json.JSONObject

internal const val SOGOU_IME_XIAOMI_PACKAGE = "com.sohu.inputmethod.sogou.xiaomi"
internal const val SOGOU_IME_XIAOMI_PREFIX = "sogou_ime_xiaomi_"

internal const val KEY_SOGOU_IME_APPEARANCE_ENABLED = "sogou_ime_xiaomi_appearance_enabled"
internal const val KEY_SOGOU_IME_CORNER_RADIUS = "sogou_ime_xiaomi_corner_radius"
internal const val KEY_SOGOU_IME_BLUR_ENABLED = "sogou_ime_xiaomi_blur_enabled"
internal const val KEY_SOGOU_IME_BLUR_RADIUS = "sogou_ime_xiaomi_blur_radius"
internal const val KEY_SOGOU_IME_BACKGROUND_OPACITY = "sogou_ime_xiaomi_background_opacity"
internal const val KEY_SOGOU_IME_HIGHLIGHT_ENABLED = "sogou_ime_xiaomi_highlight_enabled"
internal const val KEY_SOGOU_IME_STROKE_WIDTH = "sogou_ime_xiaomi_stroke_width"
internal const val KEY_SOGOU_IME_SHADOW_INTENSITY = "sogou_ime_xiaomi_shadow_intensity"
internal const val KEY_SOGOU_IME_KEYCAP_OPACITY_ENABLED = "sogou_ime_xiaomi_keycap_opacity_enabled"
internal const val KEY_SOGOU_IME_KEYCAP_OPACITY = "sogou_ime_xiaomi_keycap_opacity"
internal const val KEY_SOGOU_IME_DISABLE_MONITORS = "sogou_ime_xiaomi_disable_monitors"
internal const val KEY_SOGOU_IME_DISABLE_TELEMETRY = "sogou_ime_xiaomi_disable_telemetry"
internal const val KEY_SOGOU_IME_DISABLE_ACTIVITY_REMINDERS = "sogou_ime_xiaomi_disable_activity_reminders"
internal const val KEY_SOGOU_IME_SETTINGS_TITLE_BAR_BLUR = "sogou_ime_xiaomi_settings_title_bar_blur"

internal data class SogouImeXiaomiSettings(
    val keyboardAppearanceEnabled: Boolean = false,
    val keyboardCornerRadius: Float = 24f,
    val keyboardBlurEnabled: Boolean = true,
    val keyboardBlurRadius: Float = 18f,
    val keyboardBackgroundOpacity: Int = 65,
    val keyboardHighlightEnabled: Boolean = true,
    val keyboardStrokeWidth: Float = 1.5f,
    val keyboardShadowIntensity: Int = 20,
    val keyboardKeycapOpacityEnabled: Boolean = false,
    val keyboardKeycapOpacity: Int = 80,
    val disablePerformanceMonitors: Boolean = false,
    val disableTelemetryUpload: Boolean = false,
    val disableActivityReminders: Boolean = false,
    val settingsTitleBarBlur: Boolean = false,
) {
    fun normalized() = copy(
        keyboardCornerRadius = keyboardCornerRadius.coerceIn(0f, 48f),
        keyboardBlurRadius = keyboardBlurRadius.coerceIn(0f, 45f),
        keyboardBackgroundOpacity = keyboardBackgroundOpacity.coerceIn(0, 100),
        keyboardStrokeWidth = keyboardStrokeWidth.coerceIn(0f, 4f),
        keyboardShadowIntensity = keyboardShadowIntensity.coerceIn(0, 100),
        keyboardKeycapOpacity = keyboardKeycapOpacity.coerceIn(10, 100),
    )

    fun hasAnyFeatureEnabled(): Boolean =
        keyboardAppearanceEnabled ||
            disablePerformanceMonitors ||
            disableTelemetryUpload ||
            disableActivityReminders ||
            settingsTitleBarBlur
}

private fun SharedPreferences.getSogouFloatCompat(key: String, default: Float): Float =
    runCatching { getFloat(key, default) }.getOrElse {
        runCatching { getInt(key, default.toInt()).toFloat() }.getOrDefault(default)
    }

internal fun readSogouImeXiaomiSettings(p: SharedPreferences): SogouImeXiaomiSettings =
    SogouImeXiaomiSettings(
        keyboardAppearanceEnabled = p.getBoolean(KEY_SOGOU_IME_APPEARANCE_ENABLED, false),
        keyboardCornerRadius = p.getSogouFloatCompat(KEY_SOGOU_IME_CORNER_RADIUS, 24f),
        keyboardBlurEnabled = p.getBoolean(KEY_SOGOU_IME_BLUR_ENABLED, true),
        keyboardBlurRadius = p.getSogouFloatCompat(KEY_SOGOU_IME_BLUR_RADIUS, 18f),
        keyboardBackgroundOpacity = p.getInt(KEY_SOGOU_IME_BACKGROUND_OPACITY, 65),
        keyboardHighlightEnabled = p.getBoolean(KEY_SOGOU_IME_HIGHLIGHT_ENABLED, true),
        keyboardStrokeWidth = p.getSogouFloatCompat(KEY_SOGOU_IME_STROKE_WIDTH, 1.5f),
        keyboardShadowIntensity = p.getInt(KEY_SOGOU_IME_SHADOW_INTENSITY, 20),
        keyboardKeycapOpacityEnabled = p.getBoolean(KEY_SOGOU_IME_KEYCAP_OPACITY_ENABLED, false),
        keyboardKeycapOpacity = p.getInt(KEY_SOGOU_IME_KEYCAP_OPACITY, 80),
        disablePerformanceMonitors = p.getBoolean(KEY_SOGOU_IME_DISABLE_MONITORS, false),
        disableTelemetryUpload = p.getBoolean(KEY_SOGOU_IME_DISABLE_TELEMETRY, false),
        disableActivityReminders = p.getBoolean(KEY_SOGOU_IME_DISABLE_ACTIVITY_REMINDERS, false),
        settingsTitleBarBlur = p.getBoolean(KEY_SOGOU_IME_SETTINGS_TITLE_BAR_BLUR, false),
    ).normalized()

internal class SogouImeXiaomiSettingsStore(context: Context) {
    private val local = context.getSharedPreferences(REMOTE_PREFERENCE_GROUP, Context.MODE_PRIVATE)
    var settings = readSogouImeXiaomiSettings(local)
        private set

    fun syncRemote(service: XposedService) {
        val remote = service.getRemotePreferences(REMOTE_PREFERENCE_GROUP)
        settings = readSogouImeXiaomiSettings(if (hasAnyKey(local)) local else remote)
        write(local, settings)
        write(remote, settings)
    }

    fun update(service: XposedService?, transform: (SogouImeXiaomiSettings) -> SogouImeXiaomiSettings) {
        settings = transform(settings).normalized()
        write(local, settings)
        service?.getRemotePreferences(REMOTE_PREFERENCE_GROUP)?.let { write(it, settings) }
    }

    private fun hasAnyKey(p: SharedPreferences): Boolean =
        p.contains(KEY_SOGOU_IME_APPEARANCE_ENABLED) ||
            p.contains(KEY_SOGOU_IME_DISABLE_MONITORS) ||
            p.contains(KEY_SOGOU_IME_DISABLE_TELEMETRY) ||
            p.contains(KEY_SOGOU_IME_DISABLE_ACTIVITY_REMINDERS) ||
            p.contains(KEY_SOGOU_IME_SETTINGS_TITLE_BAR_BLUR)

    private fun write(p: SharedPreferences, value: SogouImeXiaomiSettings) {
        p.edit()
            .putBoolean(KEY_SOGOU_IME_APPEARANCE_ENABLED, value.keyboardAppearanceEnabled)
            .putFloat(KEY_SOGOU_IME_CORNER_RADIUS, value.keyboardCornerRadius)
            .putBoolean(KEY_SOGOU_IME_BLUR_ENABLED, value.keyboardBlurEnabled)
            .putFloat(KEY_SOGOU_IME_BLUR_RADIUS, value.keyboardBlurRadius)
            .putInt(KEY_SOGOU_IME_BACKGROUND_OPACITY, value.keyboardBackgroundOpacity)
            .putBoolean(KEY_SOGOU_IME_HIGHLIGHT_ENABLED, value.keyboardHighlightEnabled)
            .putFloat(KEY_SOGOU_IME_STROKE_WIDTH, value.keyboardStrokeWidth)
            .putInt(KEY_SOGOU_IME_SHADOW_INTENSITY, value.keyboardShadowIntensity)
            .putBoolean(KEY_SOGOU_IME_KEYCAP_OPACITY_ENABLED, value.keyboardKeycapOpacityEnabled)
            .putInt(KEY_SOGOU_IME_KEYCAP_OPACITY, value.keyboardKeycapOpacity)
            .putBoolean(KEY_SOGOU_IME_DISABLE_MONITORS, value.disablePerformanceMonitors)
            .putBoolean(KEY_SOGOU_IME_DISABLE_TELEMETRY, value.disableTelemetryUpload)
            .putBoolean(KEY_SOGOU_IME_DISABLE_ACTIVITY_REMINDERS, value.disableActivityReminders)
            .putBoolean(KEY_SOGOU_IME_SETTINGS_TITLE_BAR_BLUR, value.settingsTitleBarBlur)
            .apply()
    }
}

internal fun completeSogouImeXiaomiPreset(values: JSONObject) {
    fun putDefaultBoolean(key: String, default: Boolean) {
        if (!values.has(key)) values.put(key, JSONObject().put("type", "boolean").put("value", default))
    }
    fun putDefaultFloat(key: String, default: Float) {
        if (!values.has(key)) values.put(key, JSONObject().put("type", "float").put("value", default.toDouble()))
    }
    fun putDefaultInt(key: String, default: Int) {
        if (!values.has(key)) values.put(key, JSONObject().put("type", "int").put("value", default))
    }
    putDefaultBoolean(KEY_SOGOU_IME_APPEARANCE_ENABLED, false)
    putDefaultFloat(KEY_SOGOU_IME_CORNER_RADIUS, 24f)
    putDefaultBoolean(KEY_SOGOU_IME_BLUR_ENABLED, true)
    putDefaultFloat(KEY_SOGOU_IME_BLUR_RADIUS, 18f)
    putDefaultInt(KEY_SOGOU_IME_BACKGROUND_OPACITY, 65)
    putDefaultBoolean(KEY_SOGOU_IME_HIGHLIGHT_ENABLED, true)
    putDefaultFloat(KEY_SOGOU_IME_STROKE_WIDTH, 1.5f)
    putDefaultInt(KEY_SOGOU_IME_SHADOW_INTENSITY, 20)
    putDefaultBoolean(KEY_SOGOU_IME_KEYCAP_OPACITY_ENABLED, false)
    putDefaultInt(KEY_SOGOU_IME_KEYCAP_OPACITY, 80)
    putDefaultBoolean(KEY_SOGOU_IME_DISABLE_MONITORS, false)
    putDefaultBoolean(KEY_SOGOU_IME_DISABLE_TELEMETRY, false)
    putDefaultBoolean(KEY_SOGOU_IME_DISABLE_ACTIVITY_REMINDERS, false)
    putDefaultBoolean(KEY_SOGOU_IME_SETTINGS_TITLE_BAR_BLUR, false)
}
