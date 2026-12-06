// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 btm_m
package btm.m.os4.systemuihook

import android.content.Context
import android.content.SharedPreferences
import io.github.libxposed.service.XposedService
import org.json.JSONObject

internal object MultiSmallIslandSettings {
    private const val KEY_ENABLED = "island_multiple_small_enabled"
    private const val DEFAULT_ENABLED = false

    fun isEnabled(preferences: SharedPreferences): Boolean =
        preferences.getBoolean(KEY_ENABLED, DEFAULT_ENABLED)

    fun completePreset(values: JSONObject) {
        if (!values.has(KEY_ENABLED)) {
            values.put(KEY_ENABLED, JSONObject().put("type", "boolean").put("value", DEFAULT_ENABLED))
        }
    }

    class Store(context: Context) {
        private val local = context.getSharedPreferences(REMOTE_PREFERENCE_GROUP, Context.MODE_PRIVATE)
        val enabled: Boolean get() = isEnabled(local)

        fun syncRemote(service: XposedService) {
            write(service.getRemotePreferences(REMOTE_PREFERENCE_GROUP), enabled)
        }

        fun update(service: XposedService?, enabled: Boolean) {
            write(local, enabled)
            service?.getRemotePreferences(REMOTE_PREFERENCE_GROUP)?.let { write(it, enabled) }
        }

        private fun write(preferences: SharedPreferences, enabled: Boolean) {
            preferences.edit().putBoolean(KEY_ENABLED, enabled).apply()
        }
    }
}
