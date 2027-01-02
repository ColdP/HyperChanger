// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.os4.systemuihook

import android.content.Context
import android.content.SharedPreferences
import io.github.libxposed.service.XposedService
import org.json.JSONObject

private const val KEY_SETTINGS_GLASS = "settings_soft_glass"

internal fun readSettingsGlass(prefs: SharedPreferences) = prefs.getBoolean(KEY_SETTINGS_GLASS, false)

internal class SettingsGlassStore(context: Context) {
    private val local = context.getSharedPreferences(REMOTE_PREFERENCE_GROUP, Context.MODE_PRIVATE)
    val enabled get() = readSettingsGlass(local)

    fun syncRemote(service: XposedService) {
        val remote = service.getRemotePreferences(REMOTE_PREFERENCE_GROUP)
        save(service, if (local.contains(KEY_SETTINGS_GLASS)) enabled else readSettingsGlass(remote))
    }

    fun save(service: XposedService?, enabled: Boolean) {
        local.edit().putBoolean(KEY_SETTINGS_GLASS, enabled).apply()
        service?.getRemotePreferences(REMOTE_PREFERENCE_GROUP)?.edit()?.putBoolean(KEY_SETTINGS_GLASS, enabled)?.apply()
    }
}

internal fun completeSettingsGlassPreset(values: JSONObject) {
    if (!values.has(KEY_SETTINGS_GLASS)) {
        values.put(KEY_SETTINGS_GLASS, JSONObject().put("type", "boolean").put("value", false))
    }
}
