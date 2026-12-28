// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 Lewewe (HyperMusicCover-Enhanced, https://github.com/Lewewe/HyperMusicCover-Enhanced)
package com.os4.musiccover

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Starts an extension's process without root: HyperOS's AutoStart check rejects a cold start of
 * its provider from this app, but lets the foreground app open its (invisible, self-closing)
 * [activity], asking the user once. False from an extension without one.
 */
internal fun wakeExtension(context: Context, pkg: String, activity: String): Boolean = runCatching {
    context.startActivity(Intent().setClassName(pkg, activity).newTaskOutsideActivity(context))
}.isSuccess

/** Its app info page, where HyperOS has the Autostart switch that lets this app start it. */
internal fun openExtensionAppInfo(context: Context, pkg: String): Boolean = runCatching {
    context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$pkg"))
        .newTaskOutsideActivity(context))
}.isSuccess

private fun Intent.newTaskOutsideActivity(context: Context) =
    if (context is Activity) this else addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

internal val extensionUser get() = android.os.Process.myUid() / 100000

/** Root shell: true only when [command] exits 0 within [seconds] and its output passes [check]. Blocks. */
internal fun suBlocking(command: String, seconds: Long = 10, check: (String) -> Boolean = { true }): Boolean = runCatching {
    val process = ProcessBuilder("su", "-c", command).redirectErrorStream(true).start()
    if (!process.waitFor(seconds, TimeUnit.SECONDS)) {
        process.destroyForcibly()
        false
    } else process.exitValue() == 0 && check(process.inputStream.bufferedReader().readText())
}.getOrDefault(false)

internal suspend fun su(command: String, seconds: Long = 10) = withContext(Dispatchers.IO) { suBlocking(command, seconds) }

/** Root: 2 when [pkg] is gone and [restart] dropped its hook, 1 if only the first, 0 otherwise. */
internal fun uninstallExtension(context: Context, pkg: String, restart: () -> Boolean): Int {
    if (!suBlocking("pm uninstall $pkg", 30) { "Success" in it }) return 0
    context.getSharedPreferences("extension_downloads", 0).edit().remove(pkg).commit()
    return if (runCatching(restart).getOrDefault(false)) 2 else 1
}
