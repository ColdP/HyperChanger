// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.os4.systemuihook

import android.content.Context
import android.content.SharedPreferences
import io.github.libxposed.service.XposedService
import org.json.JSONObject

private const val PREFIX = "lockscreen_widget_glass_v1_"
private const val USE_GLOBAL = "${PREFIX}use_global"

internal data class LockscreenWidgetGlassSettings(
    val useGlobal: Boolean = false,
    val glass: SoftGlassSettings = SoftGlassSettings().resetParameters(),
)

internal fun readLockscreenWidgetGlassSettings(preferences: SharedPreferences) = LockscreenWidgetGlassSettings(
    useGlobal = preferences.getBoolean(USE_GLOBAL, false),
    glass = readSoftGlassSettings(preferences, PREFIX),
)

private fun LockscreenWidgetGlassSettings.parameterValues(): Map<String, Int> = buildMap {
    put("${PREFIX}refraction_blur", glass.refractionBlur)
    softGlassParameters.forEach { definition ->
        val suffix = if (definition.key == "edge_feather") "edge_feather_inverse" else definition.key
        put(PREFIX + suffix, glass.adjustments.getValue(definition.key))
    }
}

internal fun isLockscreenWidgetSurfacePreference(key: String): Boolean =
    key == KEY_LOCKSCREEN_WIDGET_BACKGROUND_MODE || key == KEY_LOCKSCREEN_WIDGET_PURE_COLOR ||
        key.startsWith("lockscreen_widget_advanced_material_") || key.startsWith(PREFIX) ||
        key.startsWith("lockscreen_shortcut_") || key.startsWith("shortcut_") ||
        key.startsWith("soft_glass_parameters_v3_")

internal fun completeLockscreenWidgetGlassPreset(values: JSONObject) {
    val defaults = LockscreenWidgetGlassSettings()
    if (!values.has(USE_GLOBAL)) {
        values.put(USE_GLOBAL, JSONObject().put("type", "boolean").put("value", defaults.useGlobal))
    }
    defaults.parameterValues().forEach { (key, value) ->
        if (!values.has(key)) values.put(key, JSONObject().put("type", "int").put("value", value))
    }
}

internal class LockscreenWidgetGlassSettingsStore(private val local: SharedPreferences) {
    constructor(context: Context) : this(context.getSharedPreferences(REMOTE_PREFERENCE_GROUP, Context.MODE_PRIVATE))

    fun syncRemote(service: XposedService) {
        val remote = service.getRemotePreferences(REMOTE_PREFERENCE_GROUP)
        local.edit().apply {
            remote.all.forEach { (key, value) ->
                if (key.startsWith(PREFIX) && !local.contains(key)) {
                    when (value) {
                        is Boolean -> putBoolean(key, value)
                        is Int -> putInt(key, value)
                    }
                }
            }
        }.apply()
        val settings = readLockscreenWidgetGlassSettings(local)
        write(local, settings)
        write(remote, settings)
    }

    fun read() = readLockscreenWidgetGlassSettings(local)

    fun update(
        service: XposedService?,
        transform: (LockscreenWidgetGlassSettings) -> LockscreenWidgetGlassSettings,
    ): LockscreenWidgetGlassSettings {
        val updated = transform(read())
        val settings = updated.copy(glass = updated.glass.normalized())
        write(local, settings)
        service?.getRemotePreferences(REMOTE_PREFERENCE_GROUP)?.let { write(it, settings) }
        return settings
    }

    private fun write(preferences: SharedPreferences, settings: LockscreenWidgetGlassSettings) {
        preferences.edit().apply {
            putBoolean(USE_GLOBAL, settings.useGlobal)
            settings.parameterValues().forEach { (key, value) -> putInt(key, value) }
        }.apply()
    }
}
