// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 btm_m
package btm.m.os4.systemuihook

import android.content.Context
import android.content.SharedPreferences
import io.github.libxposed.service.XposedService
import org.json.JSONObject

internal object PowerMenuSettings {
    private const val KEY_MULTI_FUNCTION_ENABLED = "power_menu_multi_function_enabled"
    private const val DEFAULT_MULTI_FUNCTION_ENABLED = false

    fun isMultiFunctionEnabled(preferences: SharedPreferences): Boolean =
        preferences.getBoolean(KEY_MULTI_FUNCTION_ENABLED, DEFAULT_MULTI_FUNCTION_ENABLED)

    fun completePreset(values: JSONObject) {
        if (!values.has(KEY_MULTI_FUNCTION_ENABLED)) {
            values.put(
                KEY_MULTI_FUNCTION_ENABLED,
                JSONObject().put("type", "boolean").put("value", DEFAULT_MULTI_FUNCTION_ENABLED),
            )
        }
    }

    class Store(context: Context) {
        private val local = context.getSharedPreferences(REMOTE_PREFERENCE_GROUP, Context.MODE_PRIVATE)
        val multiFunctionEnabled: Boolean get() = isMultiFunctionEnabled(local)

        fun syncRemote(service: XposedService) {
            write(service.getRemotePreferences(REMOTE_PREFERENCE_GROUP), multiFunctionEnabled)
        }

        fun update(service: XposedService?, enabled: Boolean) {
            write(local, enabled)
            service?.getRemotePreferences(REMOTE_PREFERENCE_GROUP)?.let { write(it, enabled) }
        }

        private fun write(preferences: SharedPreferences, enabled: Boolean) {
            preferences.edit().putBoolean(KEY_MULTI_FUNCTION_ENABLED, enabled).apply()
        }
    }
}
