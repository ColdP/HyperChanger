// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 Lewewe (HyperMusicCover-Enhanced, https://github.com/Lewewe/HyperMusicCover-Enhanced)
package com.os4.musiccover

import android.content.Context
import android.net.Uri
import android.os.Bundle
import com.os4.musiccover.aliveapi.AlivePreview
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The optional alive-lyrics extension (HyperStanza); its settings live in its provider. */
internal object HyperStanzaBridge {
    const val PACKAGE = "com.puhboo.hyperstanza"
    private val uri = Uri.parse("content://$PACKAGE.bridge")

    private suspend fun call(context: Context, method: String, extras: Bundle? = null): Bundle =
        withContext(Dispatchers.IO) {
            runCatching { context.contentResolver.call(uri, method, null, extras) }.getOrNull() ?: Bundle()
        }

    suspend fun query(context: Context) = call(context, "query")
    suspend fun schema(context: Context, locale: String) =
        call(context, "schema", Bundle().apply { putString("locale", locale) })
    suspend fun configure(context: Context, values: Bundle) = call(context, "configure", values)
    fun wakeWithoutRoot(context: Context) = wakeExtension(context, PACKAGE, "com.os4.alive.Wake")
    fun openAppInfo(context: Context) = openExtensionAppInfo(context, PACKAGE)
    suspend fun wake() = su("content call --user $extensionUser --uri $uri --method wake")
    fun uninstall(context: Context) = uninstallExtension(context, PACKAGE) { true }

    /** True when SystemUI has an older HyperStanza loaded than the package installed now. */
    fun needsSystemUiRestart(context: Context, state: ModuleBridge.State): Boolean {
        if (!state.alive) return false
        val info = runCatching { context.packageManager.getPackageInfo(PACKAGE, 0) }.getOrNull()
            ?: return false
        return state.stanzaVersionCode != info.versionCode
            || state.stanzaUpdateTime != info.lastUpdateTime
            || state.stanzaVersion != (info.versionName ?: "")
    }

    /** A looping preview of [mode], rendered by the extension's own code. */
    fun preview(context: Context, density: Float, mode: Int): AlivePreview? {
        return runCatching {
            AliveExtension.refresh(context)
            AliveExtension.preview(context, density, mode)
        }.getOrNull()
    }
}
