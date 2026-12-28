// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 Lewewe (HyperMusicCover-Enhanced, https://github.com/Lewewe/HyperMusicCover-Enhanced)
package com.os4.musiccover

import android.content.Context
import android.content.ServiceConnection
import android.os.Handler

/**
 * Keeps SystemUI linked to the rear screen after its launcher restarts.
 *
 * When com.xiaomi.subscreencenter dies, SystemUI's rear controller binds again with the same
 * connection without unbinding the dead one. The bind call succeeds but onServiceConnected never
 * comes, so no music card reaches the rear until SystemUI restarts (17 Pro, OS4.0.6, measured
 * 2026-12-07 with one killall). Unbinding first makes each retry a fresh binding.
 *
 * A fresh binding alone leaves the rear without a music card until the media next changes, so
 * the last card SystemUI sent is sent again once the launcher is back.
 */
internal object SubScreenRebind {
    private const val TAG = "MCSubScreen: "

    fun install(cl: ClassLoader) {
        val controller = runCatching {
            Xp.findClass("com.miui.systemui.subscreen.SubScreenNotificationController", cl)
        }.getOrElse { return } // No rear screen controller on this build.
        val helper = runCatching {
            Xp.findClass("com.miui.systemui.notification.NotificationSettingsHelper", cl)
        }.getOrElse { Xp.log(TAG + "no user context helper: $it"); return }
        runCatching {
            Xp.hookAll(controller, "bindService") { chain ->
                runCatching {
                    val self = chain.thisObject
                    if (Xp.getObjectField(self, "serviceConnected") != true) {
                        // The same context the controller binds with, or the unbind misses.
                        val context = helper.getMethod("getUserContext").invoke(null) as Context
                        context.unbindService(Xp.getObjectField(self, "connection") as ServiceConnection)
                        Xp.log(TAG + "dropped the stale binding before rebinding")
                    }
                } // IllegalArgumentException when nothing was bound: the first bind.
                chain.proceed()
            }
        }.onFailure { Xp.log(TAG + "unhookable: $it") }
        runCatching { resend(cl) }.onFailure { Xp.log(TAG + "no card resend: $it") }
    }

    /** SystemUI's own "top media changed" task, which reads the media it was made with. */
    private var lastMedia: Runnable? = null

    private fun resend(cl: ClassLoader) {
        val send = Xp.findClass("com.android.systemui.statusbar.notification.mediacontrol." +
            "MiuiMediaNotificationControllerImpl\$topMediaData\$2", cl)
        val connection = Xp.findClass("com.miui.systemui.subscreen.SubScreenNotificationController\$connection\$1", cl)
        Xp.hookAll(send, "run") { chain ->
            lastMedia = chain.thisObject as Runnable
            chain.proceed()
        }
        Xp.hookAll(connection, "onServiceConnected") { chain ->
            val result = chain.proceed()
            runCatching {
                lastMedia?.let {
                    // The thread SystemUI sends it from.
                    (Xp.getObjectField(Xp.getObjectField(it, "this\$0"), "bgHandler") as Handler).post(it)
                    Xp.log(TAG + "sent the music card again")
                }
            }.onFailure { Xp.log(TAG + "card not resent: $it") }
            result
        }
    }
}
