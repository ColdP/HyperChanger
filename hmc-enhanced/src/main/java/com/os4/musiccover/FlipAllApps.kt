// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 Lewewe (HyperMusicCover-Enhanced, https://github.com/Lewewe/HyperMusicCover-Enhanced)
package com.os4.musiccover

import android.content.ComponentName
import android.content.Context
import android.provider.Settings

/**
 * Every app on the MIX Flip's outer screen. Folded, HyperOS turns away apps that are not on its
 * outer-screen list (InterceptActivityController.isInterceptListUnCheckFold); with [KEY] on, none
 * is turned away. The outer launcher already lists every app to add, so only the start is held.
 *
 * In system_server, with the system scope: a throw out of here is a reboot, so nothing leaves.
 */
internal object FlipAllApps {
    /** Settings.Global: 1 while every app may start on the outer screen. SystemUI writes it. */
    const val KEY = "hmce_flip_all_apps"
    /** Settings.Global: the boot count of the boot this hook ran in, for the Extras page. */
    const val HOOKED_KEY = "hmce_flip_apps_hook"
    private const val TAG = "[FlipAllApps] "

    @Volatile private var context: Context? = null

    @Volatile private var hooked = false

    /**
     * The policy lives in a jar system_server adds to its own loader later (MiuiAppContinuityLoader,
     * through MiuiStubRegistry.loadJar, which the boot image inlines, so it cannot be caught). So it
     * is looked for at the first activity start, which comes well after, and hooked then.
     */
    fun install(loader: ClassLoader) {
        try {
            val starter = Xp.findClass("com.android.server.wm.ActivityStarter", loader)
            var first: List<io.github.libxposed.api.XposedInterface.HookHandle> = emptyList()
            first = Xp.hookAll(starter, "startActivityInner") { chain ->
                if (!hooked && hookPolicy(loader)) {
                    hooked = true
                    first.forEach { runCatching { it.unhook() } }
                }
                chain.proceed()
            }
        } catch (t: Throwable) {
            Xp.w(TAG + "not installed: $t")
        }
    }

    /** False while the policy's jar is not loaded yet: the next start tries again. */
    private fun hookPolicy(loader: ClassLoader): Boolean = try {
        val c = Xp.findClass("com.android.server.wm.InterceptActivityController", loader)
        val m = Xp.findMethodExact(c, "isInterceptListUnCheckFold", ComponentName::class.java)
        Xp.hook(m) { chain -> if (allowed()) false else chain.proceed() }
        Xp.log(TAG + "installed")
        true
    } catch (t: Throwable) {
        Xp.w(TAG + "policy not hooked yet: $t")
        false
    }

    private fun allowed(): Boolean = try {
        val c = context ?: systemContext().also { c ->
            context = c
            Settings.Global.putInt(c.contentResolver, HOOKED_KEY, Settings.Global.getInt(c.contentResolver, Settings.Global.BOOT_COUNT, 0))
        }
        Settings.Global.getInt(c.contentResolver, KEY, 0) == 1
    } catch (t: Throwable) {
        Xp.w(TAG + "allowed: $t")
        false
    }

    private fun systemContext(): Context {
        val at = Class.forName("android.app.ActivityThread")
        return at.getMethod("getSystemContext").invoke(at.getMethod("currentActivityThread").invoke(null)) as Context
    }
}
