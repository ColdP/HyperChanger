// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.os4.systemuihook

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONObject

internal val Context.featureVersions: FeatureVersionChecks
    get() = (applicationContext as HookApplication).versionChecks

internal class FeatureVersionChecks(
    private val lookup: (RequiredVersion) -> AppVersion?,
    private val report: (RequiredVersion, AppVersion?) -> Unit,
) {
    fun allows(target: RequiredVersion): Boolean {
        val installed = lookup(target)
        if (installed == target.version) return true
        report(target, installed)
        return false
    }

    // Leave missing local keys alone until the service supplies its fallback values.
    fun recheck(local: SharedPreferences, disableRemote: (String) -> Unit) {
        for (target in RequiredVersion.entries) {
            // The toolbox sidebar glass uses reflection-based compatibility attempts instead
            // of a hard version gate (tablet / channel component builds differ); never auto-off.
            if (target == RequiredVersion.SIDEBAR) continue
            if (!local.getBoolean(target.key, false) || allows(target)) continue
            local.edit().putBoolean(target.key, false).apply()
            disableRemote(target.key)
        }
    }

    fun constrainPreset(values: JSONObject) {
        for (target in RequiredVersion.entries) {
            val entry = values.getJSONObject(target.key)
            require(entry.getString("type") == "boolean")
            if (target == RequiredVersion.SIDEBAR) continue
            if (entry.getBoolean("value") && !allows(target)) entry.put("value", false)
        }
    }
}
