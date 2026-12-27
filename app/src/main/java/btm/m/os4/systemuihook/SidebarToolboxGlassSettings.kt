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

internal class SidebarToolboxGlassSettingsStore(
    private val local: SharedPreferences,
    private val versions: FeatureVersionChecks,
) {
    constructor(context: Context) : this(
        context.getSharedPreferences(REMOTE_PREFERENCE_GROUP, Context.MODE_PRIVATE),
        context.featureVersions,
    )
    var settings = readSidebarToolboxGlassSettings(local)
        private set

    fun syncRemote(service: XposedService) {
        syncPreferences(service.getRemotePreferences(REMOTE_PREFERENCE_GROUP))
    }

    internal fun syncPreferences(remote: SharedPreferences) {
        val source = if (local.contains(KEY_SIDEBAR_TOOLBOX_GLASS)) local else remote
        settings = constrain(readSidebarToolboxGlassSettings(source))
        write(local, settings)
        write(remote, settings)
    }

    fun update(service: XposedService?, transform: (SidebarToolboxGlassSettings) -> SidebarToolboxGlassSettings) {
        val previous = readSidebarToolboxGlassSettings(local)
        val next = transform(previous)
        settings = if (previous.enabled) next else constrain(next)
        if (settings == previous) return
        write(local, settings)
        service?.getRemotePreferences(REMOTE_PREFERENCE_GROUP)?.let { write(it, settings) }
    }

    private fun constrain(value: SidebarToolboxGlassSettings): SidebarToolboxGlassSettings {
        // The exact-version gate only proves the phone V14_2_1 obfuscation mapping. Tablets
        // or other channels may report the same SecurityCenter version while shipping a
        // different gamebooster/dock component, so forcing the switch off here makes the
        // feature impossible to even try. Allow it and let SidebarHooks' reflection resolve
        // and runtime checks decide whether it applies; every failure is caught and logged.
        return value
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
