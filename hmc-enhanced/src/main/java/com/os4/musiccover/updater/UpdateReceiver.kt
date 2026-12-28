// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 Lewewe (HyperMusicCover-Enhanced, https://github.com/Lewewe/HyperMusicCover-Enhanced)
package com.os4.musiccover.updater

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import com.os4.musiccover.ModuleBridge
import kotlin.concurrent.thread

/**
 * Restarts the fixed scopes (ModuleBridge.restartScope) after every package replacement, regardless of installer; also takes
 * the update notification's Update button.
 */
class UpdateReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == UpdateJob.ACTION_INSTALL) {
            UpdateJob.install(context, intent.getStringExtra(UpdateJob.EXTRA_URL) ?: return,
                intent.getStringExtra(UpdateJob.EXTRA_VERSION) ?: return)
            return
        }
        if (intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val pending = goAsync()
        val app = context.applicationContext
        thread {
            try {
                // LSPosed re-reads the new APK for ~12s after a replace; a scope started in that
                // window hangs, and a wallpaper that misses its 10s start is reset to the default.
                val before = systemUiPid()
                val since = SystemClock.elapsedRealtime()
                Thread.sleep(ModuleBridge.UPDATE_RESTART_DELAY_MS)
                // HyperOS can freeze this app through the wait. The scopes have then restarted on
                // their own (Main.registerModuleUpdateReceiver), and this would be a second time.
                if (SystemClock.elapsedRealtime() - since > ModuleBridge.UPDATE_RESTART_DELAY_MS + 5000L &&
                    before.isNotEmpty() && systemUiPid() != before) return@thread
                // The fixed scopes only: never system_server, whatever else is in scope.
                ModuleBridge.restartScope(app)
            } finally {
                pending.finish()
            }
        }
    }

    private fun systemUiPid(): String = try {
        Runtime.getRuntime().exec(arrayOf("su", "-c", "pidof com.android.systemui"))
            .inputStream.bufferedReader().readText().trim()
    } catch (_: Throwable) {
        ""
    }
}
