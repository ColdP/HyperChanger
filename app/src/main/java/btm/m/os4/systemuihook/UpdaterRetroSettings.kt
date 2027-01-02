// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.os4.systemuihook

import android.content.Context
import android.content.SharedPreferences
import io.github.libxposed.service.XposedService
import org.json.JSONObject

internal const val KEY_UPDATER_RETRO = "system_update_retro_v1"

internal const val RETRO_HYPER_OS = 3

internal data class UpdaterRetroSettings(
    val enabled: Boolean = false,
    val style: Int = 0,
    val size: Int = 128,
    val wordmark: Boolean = true,
    val gap: Int = 28,
    val details: Boolean = true,
) {
    fun encode() = JSONObject()
        .put("enabled", enabled).put("style", style).put("size", size)
        .put("wordmark", wordmark).put("gap", gap).put("details", details).toString()

    companion object {
        fun decode(raw: String?): UpdaterRetroSettings {
            val obj = runCatching { JSONObject(raw ?: "{}") }.getOrNull() ?: return UpdaterRetroSettings()
            return UpdaterRetroSettings(
                enabled = obj.optBoolean("enabled", false),
                style = obj.optInt("style", 0).coerceIn(0, 3),
                size = obj.optInt("size", 128).coerceIn(72, 176),
                wordmark = obj.optBoolean("wordmark", true),
                gap = obj.optInt("gap", 28).coerceIn(0, 48),
                details = obj.optBoolean("details", true),
            )
        }
    }
}

internal fun readUpdaterRetro(p: SharedPreferences) =
    UpdaterRetroSettings.decode(p.getString(KEY_UPDATER_RETRO, null))

internal class UpdaterRetroStore(context: Context) {
    private val local = context.getSharedPreferences(REMOTE_PREFERENCE_GROUP, Context.MODE_PRIVATE)
    val settings get() = readUpdaterRetro(local)

    fun syncRemote(service: XposedService) {
        val remote = service.getRemotePreferences(REMOTE_PREFERENCE_GROUP)
        save(service, if (local.contains(KEY_UPDATER_RETRO)) settings else readUpdaterRetro(remote))
    }

    fun save(service: XposedService?, value: UpdaterRetroSettings) {
        val raw = value.encode()
        local.edit().putString(KEY_UPDATER_RETRO, raw).apply()
        service?.getRemotePreferences(REMOTE_PREFERENCE_GROUP)?.edit()?.putString(KEY_UPDATER_RETRO, raw)?.apply()
    }
}

internal fun completeUpdaterRetroPreset(values: JSONObject) {
    val settings = UpdaterRetroSettings.decode(values.optJSONObject(KEY_UPDATER_RETRO)?.optString("value"))
    values.put(KEY_UPDATER_RETRO, JSONObject().put("type", "string").put("value", settings.encode()))
}
