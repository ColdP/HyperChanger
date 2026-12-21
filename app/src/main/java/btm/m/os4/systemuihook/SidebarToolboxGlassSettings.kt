// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.os4.systemuihook

import android.content.Context
import android.content.SharedPreferences
import io.github.libxposed.service.XposedService
import org.json.JSONObject

internal const val SIDEBAR_TOOLBOX_GLASS_PREFIX = "sidebar_toolbox_glass_v1_"
internal const val KEY_SIDEBAR_TOOLBOX_GLASS = SIDEBAR_TOOLBOX_GLASS_PREFIX + "enabled"

internal data class SidebarToolboxGlassSettings(val enabled: Boolean = false)

internal fun readSidebarToolboxGlassSettings(p: SharedPreferences) = SidebarToolboxGlassSettings(
    enabled = p.getBoolean(KEY_SIDEBAR_TOOLBOX_GLASS, false),
)

private fun SidebarToolboxGlassSettings.values(): Map<String, Boolean> = mapOf(
    KEY_SIDEBAR_TOOLBOX_GLASS to enabled,
)

internal class SidebarToolboxGlassSettingsStore(private val local: SharedPreferences) {
    constructor(context: Context) : this(context.getSharedPreferences(REMOTE_PREFERENCE_GROUP, Context.MODE_PRIVATE))
    var settings = readSidebarToolboxGlassSettings(local)
        private set

    fun syncRemote(service: XposedService) {
        syncPreferences(service.getRemotePreferences(REMOTE_PREFERENCE_GROUP))
    }

    internal fun syncPreferences(remote: SharedPreferences) {
        local.edit().apply {
            SidebarToolboxGlassSettings().values().forEach { (key, default) ->
                if (!local.contains(key)) putBoolean(key, remote.getBoolean(key, default))
            }
        }.apply()
        settings = readSidebarToolboxGlassSettings(local)
        write(local, settings)
        write(remote, settings)
    }

    fun update(service: XposedService?, transform: (SidebarToolboxGlassSettings) -> SidebarToolboxGlassSettings) {
        settings = transform(readSidebarToolboxGlassSettings(local))
        write(local, settings)
        service?.getRemotePreferences(REMOTE_PREFERENCE_GROUP)?.let { write(it, settings) }
    }

    private fun write(p: SharedPreferences, value: SidebarToolboxGlassSettings) {
        p.edit().apply {
            value.values().forEach { (key, item) -> putBoolean(key, item) }
        }.apply()
    }
}

internal fun completeSidebarToolboxGlassPreset(values: JSONObject) {
    SidebarToolboxGlassSettings().values().forEach { (key, value) ->
        if (!values.has(key)) values.put(key, JSONObject().put("type", "boolean").put("value", value))
    }
}
