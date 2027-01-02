// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.os4.systemuihook

import android.util.Log
import io.github.libxposed.api.XposedInterface

/**
 * HyperOverlayAnim port: restores the native open/close transition animation for
 * 负一屏 (com.miui.personalassistant) and 全局搜索 (com.android.quicksearchbox).
 *
 * The original hook implementation (dev.paanimprobe.HookV14E + its libxposed-102 compat
 * layer) is kept as-is; this object only fans out per-process installation.
 * Scope: system_server ("android"), SystemUI, PersonalAssistant, QuickSearchBox.
 */
internal object OverlayAnimHooks {
    const val KEY_OVERLAY_ANIM_ENABLED = "overlay_anim_enabled"
    private const val TAG = "HyperChanger-OverlayAnim"
    private val installed = HashSet<String>()

    @Synchronized
    fun install(module: XposedInterface, packageName: String, classLoader: ClassLoader?) {
        if (classLoader == null) return
        val pkg = when (packageName) {
            "system", "system_server" -> "android"
            else -> packageName
        }
        if (pkg != "android" && pkg != "com.android.systemui" &&
            pkg != "com.miui.personalassistant" && pkg != "com.android.quicksearchbox"
        ) return
        if (!installed.add(pkg)) return
        try {
            dev.paanimprobe.compat.XposedBridge.install(module)
            dev.paanimprobe.HookV14E().handleLoadPackage(
                dev.paanimprobe.compat.XC_LoadPackage.LoadPackageParam(pkg, classLoader),
            )
            Log.i(TAG, "OverlayAnim installed for $pkg hooks=" + dev.paanimprobe.compat.XposedBridge.hookCount())
        } catch (t: Throwable) {
            installed.remove(pkg)
            Log.e(TAG, "OverlayAnim install failed for $pkg", t)
        }
    }
}
