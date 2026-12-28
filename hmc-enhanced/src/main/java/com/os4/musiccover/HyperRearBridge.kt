// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 Lewewe (HyperMusicCover-Enhanced, https://github.com/Lewewe/HyperMusicCover-Enhanced)
package com.os4.musiccover

import android.content.Context
import android.net.Uri
import android.os.Bundle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The optional rear screen extension (HyperRear), an LSPosed module in the rear screen's launcher
 * with no screen of its own: its settings live on the Extensions page and reach it through its
 * provider. An empty bundle means it is not installed, or not signed like this app.
 */
internal object HyperRearBridge {
    const val PACKAGE = "com.yzc26623.HyperRear"
    const val HOST = "com.xiaomi.subscreencenter"
    private val uri = Uri.parse("content://$PACKAGE.bridge")

    private suspend fun call(context: Context, method: String, extras: Bundle? = null): Bundle =
        withContext(Dispatchers.IO) {
            runCatching { context.contentResolver.call(uri, method, null, extras) }.getOrNull() ?: Bundle()
        }

    suspend fun query(context: Context) = call(context, "query")
    suspend fun requestScope(context: Context) = call(context, "requestScopes")
    suspend fun configure(context: Context, values: Bundle) = call(context, "configure", values)
    /** Its settings page as data (ExtensionSchema.kt), in [locale]; empty from a HyperRear older than this. */
    suspend fun schema(context: Context, locale: String) =
        call(context, "schema", Bundle().apply { putString("locale", locale) })

    fun wakeWithoutRoot(context: Context) = wakeExtension(context, PACKAGE, "com.os4.rear.Wake")
    fun openAppInfo(context: Context) = openExtensionAppInfo(context, PACKAGE)

    /** Let root start its provider when HyperOS blocks an ordinary cross-app cold start. */
    suspend fun wake() = su("content call --user $extensionUser --uri $uri --method wake")

    /** Reopen the extension process so LSPosed can deliver its service after activation. */
    suspend fun refreshActivation() = su("am force-stop --user $extensionUser $PACKAGE") && wake()

    /** The rear screen's launcher comes straight back, with the hook LSPosed now gives it. */
    suspend fun restartHost() = su("killall $HOST")

    /** Root: 2 when it is gone and the rear launcher has dropped its hook, 1 if only the first, 0 otherwise. */
    fun uninstall(context: Context) = uninstallExtension(context, PACKAGE) { suBlocking("killall $HOST") }
}
