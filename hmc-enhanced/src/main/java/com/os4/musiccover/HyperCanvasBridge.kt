// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 Lewewe (HyperMusicCover-Enhanced, https://github.com/Lewewe/HyperMusicCover-Enhanced)
package com.os4.musiccover

import android.content.Context
import android.net.Uri
import android.os.Bundle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Optional extension IPC; no Canvas implementation is loaded into the host app. */
internal object HyperCanvasBridge {
    /** Fixed package only; a failed uninstall must never restart the user's players. */
    fun uninstall(context: Context) =
        uninstallExtension(context, "com.yzc26623.HyperCanvas", ModuleBridge::restartCanvasScopes)

    /**
     * LSPosed supplies its service when the module app starts, so rebind after enabling it. A
     * broadcast, not an activity, starts it: HyperOS then needs no cross-app launch approval.
     */
    suspend fun refreshActivation(): Boolean =
        // 10008 is HyperOS autostart: without it every cold start of the bridge provider is rejected.
        su("appops set --user $extensionUser com.yzc26623.HyperCanvas 10008 allow; " +
            "am force-stop --user $extensionUser com.yzc26623.HyperCanvas") &&
            su("am broadcast --user $extensionUser --include-stopped-packages " +
                "-n com.yzc26623.HyperCanvas/com.os4.canvas.BridgeReceiver -a com.os4.canvas.REQUEST_BRIDGE")

    /** Open LSPosed without changing module activation or scopes. */
    suspend fun openLsposed(context: Context, pkg: String = "com.yzc26623.HyperCanvas"): Boolean = withContext(Dispatchers.IO) {
        val user = extensionUser
        val data = "module://$pkg:$user"
        val standalone = context.packageManager.getLaunchIntentForPackage("org.lsposed.manager")
        if (standalone != null && runCatching {
            context.startActivity(standalone.setData(Uri.parse(data))
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
        }.isSuccess) return@withContext true
        // Use LSPosed's own module-action entry point. Starting a shell activity directly
        // can open Android's bug-report dialog when the manager is not injected yet.
        suBlocking("am broadcast --user $user -a android.telephony.action.SECRET_CODE " +
            "-d android_secret_code://5776733 android") { "Error" !in it && "Exception" !in it }
    }

    private val uri = Uri.parse("content://com.yzc26623.HyperCanvas.bridge")
    suspend fun query(context: Context): Bundle = withContext(Dispatchers.IO) {
        runCatching { context.contentResolver.call(uri, "query", null, null) }
            .onFailure { android.util.Log.w("HyperCanvasBridge", "Extension query failed", it) }.getOrNull() ?: Bundle()
    }
    suspend fun requestScopes(context: Context): Bundle = withContext(Dispatchers.IO) {
        runCatching { context.contentResolver.call(uri, "requestScopes", null, null) }.getOrNull() ?: query(context)
    }

    suspend fun prepareRestart(context: Context): Bundle = withContext(Dispatchers.IO) {
        runCatching { context.contentResolver.call(uri, "prepareRestart", null, null) }.getOrNull() ?: Bundle()
    }

    /** No provider or restart is needed on devices without the optional APK. */
    suspend fun synchronizeBlock(context: Context, blocked: Boolean): Bundle = withContext(Dispatchers.IO) {
        val current = query(context)
        if (!current.getBoolean("installed") || current.getBoolean("hostBlocked") == blocked)
            return@withContext current
        val result = runCatching {
            context.contentResolver.call(uri, "block", null, Bundle().apply { putBoolean("hostBlocked", blocked) })
        }.getOrNull() ?: return@withContext current
        // With its backgrounds off, nothing of it runs in Spotify or System UI to pick the change up.
        if (result.getBoolean("hostBlocked") == blocked && current.getBoolean("enabled")) ModuleBridge.restartCanvasScopes()
        result
    }
    /** Its settings page as data (ExtensionSchema.kt), in [locale]; empty from a HyperCanvas older than this. */
    suspend fun schema(context: Context, locale: String): Bundle = withContext(Dispatchers.IO) {
        runCatching { context.contentResolver.call(uri, "schema", null, Bundle().apply { putString("locale", locale) }) }
            .getOrNull() ?: Bundle()
    }
    suspend fun configure(context: Context, data: Bundle): Bundle = withContext(Dispatchers.IO) {
        runCatching { context.contentResolver.call(uri, "configure", null, data) }.getOrNull() ?: Bundle()
    }
}
