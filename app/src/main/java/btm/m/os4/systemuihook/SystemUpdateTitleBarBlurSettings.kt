// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 btm_m
package btm.m.os4.systemuihook

import android.content.Context
import android.content.SharedPreferences
import io.github.libxposed.service.XposedService
import org.json.JSONObject

internal const val KEY_SYSTEM_UPDATE_TITLE_BAR_BLUR = "system_update_title_bar_gradient_blur"

internal data class SystemUpdateTitleBarBlurSettings(val enabled: Boolean = false)

internal fun readSystemUpdateTitleBarBlurSettings(p: SharedPreferences) =
    SystemUpdateTitleBarBlurSettings(p.getBoolean(KEY_SYSTEM_UPDATE_TITLE_BAR_BLUR, false))

internal class SystemUpdateTitleBarBlurSettingsStore(context: Context) {
    private val local = context.getSharedPreferences(REMOTE_PREFERENCE_GROUP, Context.MODE_PRIVATE)
    var settings = readSystemUpdateTitleBarBlurSettings(local)
        private set

    fun reload() {
        settings = readSystemUpdateTitleBarBlurSettings(local)
    }

    fun syncRemote(service: XposedService) {
        val remote = service.getRemotePreferences(REMOTE_PREFERENCE_GROUP)
        settings = readSystemUpdateTitleBarBlurSettings(
            if (local.contains(KEY_SYSTEM_UPDATE_TITLE_BAR_BLUR)) local else remote,
        )
        write(local, settings)
        write(remote, settings)
    }

    fun update(service: XposedService?, transform: (SystemUpdateTitleBarBlurSettings) -> SystemUpdateTitleBarBlurSettings) {
        settings = transform(settings)
        write(local, settings)
        service?.getRemotePreferences(REMOTE_PREFERENCE_GROUP)?.let { write(it, settings) }
    }

    private fun write(p: SharedPreferences, value: SystemUpdateTitleBarBlurSettings) {
        p.edit().putBoolean(KEY_SYSTEM_UPDATE_TITLE_BAR_BLUR, value.enabled).apply()
    }
}

internal fun completeSystemUpdateTitleBarBlurPreset(values: JSONObject) {
    if (!values.has(KEY_SYSTEM_UPDATE_TITLE_BAR_BLUR)) {
        values.put(KEY_SYSTEM_UPDATE_TITLE_BAR_BLUR, JSONObject().put("type", "boolean").put("value", false))
    }
}
