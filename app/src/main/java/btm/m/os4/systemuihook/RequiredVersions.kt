// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.os4.systemuihook

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager

internal object RequiredVersions {
    const val DESKTOP_VERSION_NAME = "RELEASE-8.01.02.9239-261013-11081915-R"
    const val CAMERA_VERSION_NAME = "6.8.002090.2"
    const val CAMERA_VERSION_CODE = 680020902L
}

internal data class AppVersion(val name: String, val code: Long) {
    override fun toString() = "$name ($code)"
}

internal enum class RequiredVersion(val scope: ScopeApplication, val key: String, val version: AppVersion) {
    RECORDER(ScopeApplication.SCREEN_RECORDER, KEY_OS4100_SCREEN_RECORDER_ISLAND, AppVersion("4.16.3.9.1", 41603091L)),
    SIDEBAR(ScopeApplication.SECURITY_CENTER, KEY_SIDEBAR_TOOLBOX_GLASS, AppVersion("14.2.1-261211.0.1", 40001421L));

    private fun read(info: PackageInfo?): AppVersion? {
        if (info == null || info.packageName != scope.packageName) return null
        return info.versionName?.let { AppVersion(it, info.longVersionCode) }
    }

    fun installed(pm: PackageManager): AppVersion? = runCatching {
        read(pm.getPackageInfo(scope.packageName, 0))
    }.getOrNull()

    fun matches(info: PackageInfo?) = read(info) == version

    // PackageLoaded precedes Application creation. Check the actual APK supplied to this process.
    fun matchesApk(info: ApplicationInfo): Boolean = info.packageName == scope.packageName && runCatching {
        matches(systemPackageManager().getPackageArchiveInfo(info.sourceDir, 0))
    }.getOrDefault(false)

    companion object {
        fun systemPackageManager(): PackageManager {
            val type = Class.forName("android.app.ActivityThread")
            val thread = type.getMethod("currentActivityThread").invoke(null)
            return (type.getMethod("getSystemContext").invoke(thread) as Context).packageManager
        }
    }
}
