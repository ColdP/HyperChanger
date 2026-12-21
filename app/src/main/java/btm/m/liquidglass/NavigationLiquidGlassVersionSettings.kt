// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.liquidglass

import android.content.SharedPreferences
import btm.m.os4.systemuihook.AppLiquidGlassVersion
import btm.m.os4.systemuihook.REMOTE_PREFERENCE_GROUP
import io.github.libxposed.service.XposedService
import org.json.JSONObject

/** Per-app Liquid Glass version for custom bottom navigation (26 or 27), stored outside HookSettings. */
internal object NavigationLiquidGlassVersionSettings {
    const val KEY = "navigation_liquid_glass_version"

    fun key(packageName: String): String = ScopedSettings.key(packageName, KEY)

    fun isPreference(key: String): Boolean =
        key.startsWith("scope.") && key.substringAfterLast('.') == KEY

    fun read(prefs: SharedPreferences?, packageName: String): AppLiquidGlassVersion =
        AppLiquidGlassVersion.entries.firstOrNull { it.id == prefs?.getString(key(packageName), null) }
            ?: AppLiquidGlassVersion.V26

    fun isV27(prefs: SharedPreferences?, packageName: String): Boolean =
        read(prefs, packageName) == AppLiquidGlassVersion.V27

    fun save(
        prefs: SharedPreferences,
        service: XposedService?,
        packageName: String,
        version: AppLiquidGlassVersion,
    ) {
        val scopedKey = key(packageName)
        prefs.edit().putString(scopedKey, version.id).apply()
        service?.getRemotePreferences(REMOTE_PREFERENCE_GROUP)?.edit()?.putString(scopedKey, version.id)?.apply()
    }

    fun syncPreferences(local: SharedPreferences, remote: SharedPreferences) {
        val values = remote.all.filterKeys(::isPreference) + local.all.filterKeys(::isPreference)
        for (target in listOf(local, remote)) {
            target.edit().apply {
                values.forEach { (k, v) -> if (v is String) putString(k, v) }
            }.apply()
        }
    }

    fun completePreset(values: JSONObject) {
        for (app in ScopedSettings.apps) {
            val k = key(app.packageName)
            if (!values.has(k)) {
                values.put(k, JSONObject().put("type", "string").put("value", AppLiquidGlassVersion.V26.id))
            } else {
                val encoded = values.getJSONObject(k)
                require(
                    encoded.getString("type") == "string" &&
                        AppLiquidGlassVersion.entries.any { it.id == encoded.get("value") },
                )
            }
        }
    }
}
