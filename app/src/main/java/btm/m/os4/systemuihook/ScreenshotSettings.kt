// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.os4.systemuihook

import android.content.Context
import android.content.SharedPreferences
import io.github.libxposed.service.XposedService
import org.json.JSONObject

internal object ScreenshotSettings {
    private const val KEY_HIDE_STATUS_BAR = "screenshot_hide_status_bar"
    private const val KEY_HIDE_DYNAMIC_ISLAND = "screenshot_hide_dynamic_island"

    data class Options(
        val hideStatusBar: Boolean,
        val hideDynamicIsland: Boolean,
    )

    fun read(preferences: SharedPreferences): Options = Options(
        hideStatusBar = preferences.getBoolean(KEY_HIDE_STATUS_BAR, false),
        hideDynamicIsland = preferences.getBoolean(KEY_HIDE_DYNAMIC_ISLAND, false),
    )

    fun read(context: Context): Options = read(localPreferences(context))

    @Synchronized
    fun update(context: Context, service: XposedService?, transform: (Options) -> Options): Options {
        val local = localPreferences(context)
        val options = transform(read(local))
        write(local, options)
        service?.getRemotePreferences(REMOTE_PREFERENCE_GROUP)?.let { write(it, options) }
        return options
    }

    @Synchronized
    fun syncRemote(context: Context, service: XposedService) {
        write(service.getRemotePreferences(REMOTE_PREFERENCE_GROUP), read(context))
    }

    fun completePreset(values: JSONObject) {
        for (key in listOf(KEY_HIDE_STATUS_BAR, KEY_HIDE_DYNAMIC_ISLAND)) {
            val enabled = values.optJSONObject(key)?.optBoolean("value", false) ?: false
            values.put(key, JSONObject().put("type", "boolean").put("value", enabled))
        }
    }

    private fun localPreferences(context: Context): SharedPreferences =
        context.getSharedPreferences(REMOTE_PREFERENCE_GROUP, Context.MODE_PRIVATE)

    private fun write(preferences: SharedPreferences, options: Options) {
        preferences.edit()
            .putBoolean(KEY_HIDE_STATUS_BAR, options.hideStatusBar)
            .putBoolean(KEY_HIDE_DYNAMIC_ISLAND, options.hideDynamicIsland)
            .apply()
    }
}
