// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.os4.systemuihook

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import io.github.libxposed.service.XposedService
import org.json.JSONObject

internal enum class ModuleHomeIconStyle(val preferenceValue: String, val label: String) {
    HYPER("hyper", "Hyper"),
    COLOR("color", "Color");

    companion object {
        fun fromPreference(value: String?) = entries.firstOrNull { it.preferenceValue == value } ?: HYPER
    }
}

internal object ModuleHomeIconStyleSettings {
    private const val KEY = "module_home_icon_style"

    fun load(preferences: SharedPreferences): ModuleHomeIconStyle =
        ModuleHomeIconStyle.fromPreference(preferences.getString(KEY, null))

    fun observe(preferences: SharedPreferences, onChange: (ModuleHomeIconStyle) -> Unit): () -> Unit {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == null || key == KEY) onChange(load(preferences))
        }
        preferences.registerOnSharedPreferenceChangeListener(listener)
        onChange(load(preferences))
        return { preferences.unregisterOnSharedPreferenceChangeListener(listener) }
    }

    @Synchronized
    fun save(context: Context, service: XposedService?, style: ModuleHomeIconStyle) {
        write(preferences(context), style)
        service?.getRemotePreferences(REMOTE_PREFERENCE_GROUP)?.let { write(it, style) }
    }

    @Synchronized
    fun syncRemote(context: Context, service: XposedService) {
        val local = preferences(context)
        val remote = service.getRemotePreferences(REMOTE_PREFERENCE_GROUP)
        val style = load(if (local.contains(KEY)) local else remote)
        write(local, style)
        write(remote, style)
    }

    fun completePreset(values: JSONObject) {
        if (!values.has(KEY)) {
            values.put(KEY, JSONObject().put("type", "string")
                .put("value", ModuleHomeIconStyle.HYPER.preferenceValue))
            return
        }

        val encoded = values.getJSONObject(KEY)
        val value = encoded.get("value")
        require(encoded.getString("type") == "string" && value is String &&
            ModuleHomeIconStyle.entries.any { it.preferenceValue == value })
    }

    fun preferences(context: Context): SharedPreferences =
        context.getSharedPreferences(REMOTE_PREFERENCE_GROUP, Context.MODE_PRIVATE)

    private fun write(preferences: SharedPreferences, style: ModuleHomeIconStyle) {
        preferences.edit().putString(KEY, style.preferenceValue).apply()
    }
}

@Composable
internal fun rememberModuleHomeIconStyle(): ModuleHomeIconStyle {
    val context = LocalContext.current
    val preferences = remember(context) { ModuleHomeIconStyleSettings.preferences(context) }
    var style by remember(preferences) { mutableStateOf(ModuleHomeIconStyleSettings.load(preferences)) }
    DisposableEffect(preferences) {
        val stopObserving = ModuleHomeIconStyleSettings.observe(preferences) { style = it }
        onDispose { stopObserving() }
    }
    return style
}
