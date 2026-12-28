// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 Lewewe (HyperMusicCover-Enhanced, https://github.com/Lewewe/HyperMusicCover-Enhanced)
package com.os4.musiccover

import android.content.Context
import android.net.Uri
import android.os.Bundle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The optional StandBy extension (HyperImmersive), which has no screen of its own: its settings
 * live on the Extensions page and reach it through its provider. An empty bundle means it is not
 * installed, or not signed like this app.
 */
internal object HyperImmersiveBridge {
    const val PACKAGE = "com.yzc26623.HyperImmersive"
    private val uri = Uri.parse("content://$PACKAGE.bridge")

    private suspend fun call(context: Context, method: String, extras: Bundle? = null): Bundle =
        withContext(Dispatchers.IO) {
            runCatching { context.contentResolver.call(uri, method, null, extras) }.getOrNull() ?: Bundle()
        }

    suspend fun query(context: Context) = call(context, "query")
    suspend fun requestScope(context: Context) = call(context, "requestScopes")
    suspend fun configure(context: Context, key: String, on: Boolean) =
        call(context, "configure", Bundle().apply { putBoolean(key, on) })
    suspend fun configure(context: Context, key: String, value: Int) =
        call(context, "configure", Bundle().apply { putInt(key, value) })
    /** A provider method a schema action names (say `preview`). */
    suspend fun action(context: Context, method: String) = call(context, method)
    /** Its settings page as data (ExtensionSchema.kt), in [locale]; empty from a HyperImmersive older than this. */
    suspend fun schema(context: Context, locale: String) =
        call(context, "schema", Bundle().apply { putString("locale", locale) })

    fun wakeWithoutRoot(context: Context) = wakeExtension(context, PACKAGE, "com.os4.immersive.Wake")
    fun openAppInfo(context: Context) = openExtensionAppInfo(context, PACKAGE)

    /** Let root start its provider when HyperOS blocks an ordinary cross-app cold start. */
    suspend fun wake() = su("content call --user $extensionUser --uri $uri --method wake")

    /** Reopen the extension process so LSPosed can deliver its service after activation. */
    suspend fun refreshActivation() = su("am force-stop --user $extensionUser $PACKAGE") && wake()

    /** Root: 2 when it is gone and System UI has dropped its hook, 1 if only the first, 0 otherwise. */
    fun uninstall(context: Context) = uninstallExtension(context, PACKAGE, ModuleBridge::restartSystemUi)

    /**
     * What StandBy needs and cannot ask for without a screen: notification access (the
     * artwork), opening from the background, its watcher's notification, the calendar (its 4x2
     * widget's events), the photos (its photo widgets), and taking the lock screen. HyperOS can
     * set that last one to ignore when an update adds a permission; 10020 and 10021 are its own
     * show-when-locked and background-start ops. 10008 is its autostart: without it, the system
     * may not bind the artwork's listener again once the extension's process has died. Root only.
     */
    suspend fun grant(): Boolean {
        val user = extensionUser
        return su(
            "cmd notification allow_listener $PACKAGE/com.os4.immersive.MediaListener $user && " +
            "appops set --user $user $PACKAGE SYSTEM_ALERT_WINDOW allow && " +
            "appops set --user $user --uid $PACKAGE USE_FULL_SCREEN_INTENT allow && " +
            "appops set --user $user $PACKAGE USE_FULL_SCREEN_INTENT allow && " +
            "appops set --user $user $PACKAGE 10020 allow && " +
            "appops set --user $user $PACKAGE 10021 allow && " +
            "appops set --user $user $PACKAGE 10008 allow || exit 1; " +
            "pm grant --user $user $PACKAGE android.permission.POST_NOTIFICATIONS; " +
            "pm grant --user $user $PACKAGE android.permission.READ_CALENDAR; " +
            "pm grant --user $user $PACKAGE android.permission.READ_MEDIA_IMAGES; exit 0", 15)
    }
}
