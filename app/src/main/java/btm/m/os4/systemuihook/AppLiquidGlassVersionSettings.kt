// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.os4.systemuihook

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import io.github.libxposed.service.XposedService
import org.json.JSONObject

internal enum class AppLiquidGlassVersion(val id: String, val labelKey: String) {
    V26("26", "app_liquid_glass_26"),
    V27("27", "app_liquid_glass_27"),
}

internal object AppLiquidGlassVersionSettings {
    const val KEY = "app_liquid_glass_version"

    fun load(prefs: SharedPreferences): AppLiquidGlassVersion =
        AppLiquidGlassVersion.entries.firstOrNull { it.id == prefs.getString(KEY, null) }
            ?: AppLiquidGlassVersion.V26

    fun save(prefs: SharedPreferences, service: XposedService?, version: AppLiquidGlassVersion) {
        write(prefs, version)
        service?.getRemotePreferences(REMOTE_PREFERENCE_GROUP)?.let { write(it, version) }
    }

    fun sync(local: SharedPreferences, remote: SharedPreferences) {
        val version = load(if (local.contains(KEY)) local else remote)
        write(local, version)
        write(remote, version)
    }

    private fun write(prefs: SharedPreferences, version: AppLiquidGlassVersion) {
        prefs.edit().putString(KEY, version.id).apply()
    }

    fun completePreset(values: JSONObject) {
        if (!values.has(KEY)) {
            values.put(KEY, JSONObject().put("type", "string").put("value", AppLiquidGlassVersion.V26.id))
        } else {
            val encoded = values.getJSONObject(KEY)
            require(encoded.getString("type") == "string" &&
                AppLiquidGlassVersion.entries.any { it.id == encoded.get("value") })
        }
    }
}

internal val LocalAppLiquidGlassVersion = staticCompositionLocalOf { AppLiquidGlassVersion.V26 }

@Composable
internal fun appLiquidGlassVersion(): AppLiquidGlassVersion {
    val context = LocalContext.current
    val prefs = remember(context) { context.getSharedPreferences(REMOTE_PREFERENCE_GROUP, Context.MODE_PRIVATE) }
    var version by remember(prefs) { mutableStateOf(AppLiquidGlassVersionSettings.load(prefs)) }
    DisposableEffect(prefs) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == null || key == AppLiquidGlassVersionSettings.KEY) {
                version = AppLiquidGlassVersionSettings.load(prefs)
            }
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        version = AppLiquidGlassVersionSettings.load(prefs)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    return version
}
