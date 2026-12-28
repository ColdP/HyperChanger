// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 zyl6932 (HyperMusicCover, https://github.com/zyl6932/HyperMusicCover)
// Modifications Copyright (C) 2026 Lewewe (HyperMusicCover-Enhanced, https://github.com/Lewewe/HyperMusicCover-Enhanced)
package com.os4.musiccover.updater

import android.content.ActivityNotFoundException
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.MediaStore
import android.util.Log
import androidx.core.content.FileProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Getting the downloaded release installed.
 *
 * If root is granted, the verified APK is installed directly. Otherwise it is handed to an installer app
 * any other app does it: an implicit `ACTION_VIEW` with the APK mime type and a `content://` URI,
 * resolved by the system against the device's own "default app for APKs". Nothing here names an
 * installer - whatever the user has chosen is what runs, and its own root or Shizuku setup stays
 * its business.
 *
 * This is a deliberate step back from committing a `PackageInstaller` session ourselves. That
 * API talks to `PackageInstallerService` directly: no intent is resolved, no chooser appears, and
 * whatever the device installs APKs with is not consulted at all. Built from an unprivileged app
 * it can only ever produce the system's own "update this app?" screen, and on the MIUI this was
 * built against it produced nothing whatsoever - the system installer read the APK, then dropped
 * the session (`set session <id> to reject due to released`) and no package was ever replaced.
 * REQUEST_INSTALL_PACKAGES allows the system installer fallback to accept requests from this app.
 */

sealed interface InstallOutcome {
    data object Installed : InstallOutcome

    /** An installer app took the APK; whether it lands is that app's to report. */
    data object HandedOff : InstallOutcome

    /** Nothing on the device would open an APK. */
    data object NoInstaller : InstallOutcome

    /**
     * Nothing would open it, so it was put in Downloads under [name] for the user to install by
     * hand - the copy in this app's cache is out of a file manager's reach.
     */
    data class SavedToDownloads(val name: String) : InstallOutcome

    /**
     * The download came back signed by something that is not this project.
     *
     * Its own outcome rather than a [Failed] with a message: that one carries whatever an
     * exception said, and this is a decision - there is no exception, and the sentence the user
     * needs is a different sentence.
     */
    data object NotOurs : InstallOutcome

    data class Failed(val message: String) : InstallOutcome

    /** The user cancelled the download; nothing was handed off and nothing went wrong. */
    data object Cancelled : InstallOutcome
}

object UpdateInstaller {

    private const val TAG = "HyperMusicCover.Update"

    private const val MIME_APK = "application/vnd.android.package-archive"

    /** Cleared and rewritten on each attempt, so at most one APK is ever held. */
    private const val DOWNLOAD_DIR = "updates"

    private const val ROOT_CONFIRMED = "HMC_E_ROOT_INSTALL"

    /**
     * Process-scoped, deliberately not the composition's.
     *
     * This app sets no `android:configChanges`, so rotating the device destroys the composition
     * and would cancel a `rememberCoroutineScope` download halfway through, leaving a truncated
     * APK behind for the installer to reject.
     */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    var inFlight: Boolean = false
        private set

    @Volatile
    var lastOutcome: InstallOutcome? = null
        private set

    /**
     * How far the current download has got, in 0..1, or null while nothing is downloading or the
     * total is unknown. Fed to the About page's progress bar; the bar renders null as its
     * indeterminate form rather than as "no progress".
     */
    @Volatile
    var progress: Float? = null
        private set

    /** The in-flight request, so [cancel] can abort it mid-download. */
    @Volatile
    private var currentCall: HttpCall? = null

    /** Set by [cancel] so the coroutine reports [InstallOutcome.Cancelled] rather than a failure. */
    @Volatile
    private var cancelled = false

    /** [apkUrl] is the release asset's own URL; the hosts to try it through are worked out here. */
    fun start(context: Context, apkUrl: String, fileName: String, expectedPackage: String = context.packageName, reuseCached: Boolean = false, pinnedSigner: String? = null): Job? {
        // Merged HyperChanger build: updates ship with the host APK. Never download or install the
        // standalone HMCE APK from inside the embedded settings page.
        if (!UpdateApi.enabled(context)) {
            lastOutcome = InstallOutcome.Failed("updates are bundled with HyperChanger; update the host app instead")
            return null
        }
        // Locked like migrationDownload: the UI and UpdateJob can call this at the same moment.
        synchronized(UpdateInstaller) {
            if (inFlight || PackageMigration.state.value.running) return null
            inFlight = true
        }
        lastOutcome = null
        progress = null
        cancelled = false
        val app = context.applicationContext
        return scope.launch {
            val outcome = try {
                val cached = File(File(app.cacheDir, DOWNLOAD_DIR), fileName)
                val file = if (reuseCached && cached.isFile
                        && UpdateApi.isOurs(app, cached, expectedPackage, pinnedSigner)) {
                    cached
                } else unwrapArtifact(download(app, apkUrl, fileName))
                if (!UpdateApi.isOurs(app, file, expectedPackage, pinnedSigner)) {
                    file.delete()
                    InstallOutcome.NotOurs
                } else {
                    val extension = expectedPackage != app.packageName
                    if (extension) {
                        val version = app.packageManager.getPackageArchiveInfo(file.absolutePath, 0)?.versionName
                        app.getSharedPreferences("extension_downloads", 0).edit()
                            .putString(expectedPackage, version)
                            .putString("${expectedPackage}.file", file.name).apply()
                    }
                    val user = if (extension) android.os.Process.myUid() / 100000 else null
                    val rootOutcome = rootInstall(file, user)
                    when {
                        rootOutcome == InstallOutcome.Installed -> rootOutcome
                        extension && rootOutcome != null -> rootOutcome
                        handOff(app, file) -> InstallOutcome.HandedOff
                        else -> saveToDownloads(app, file)?.let { InstallOutcome.SavedToDownloads(it) }
                            ?: InstallOutcome.NoInstaller
                    }
                }
            } catch (t: Throwable) {
                if (cancelled) {
                    InstallOutcome.Cancelled
                } else {
                    Log.w(TAG, "self-update failed", t)
                    InstallOutcome.Failed(t.message ?: t::class.java.simpleName)
                }
            }
            Log.i(TAG, "self-update outcome: $outcome")
            lastOutcome = outcome
            inFlight = false
        }
    }

    /**
     * Aborts the download in flight, if any.
     *
     * The coroutine reports [InstallOutcome.Cancelled] rather than a failure; calling this while
     * nothing is downloading is a no-op.
     */
    fun cancel() {
        cancelled = true
        currentCall?.cancel()
    }

    /**
     * Fetches the APK, trying each host for [apkUrl], the one that worked last time first.
     *
     * The order is not a preference: the release lives on `github.com`, which is not reachable on
     * every network this app runs on - measured on the project's own test device, a direct
     * connection to `github.com:443` aborts after the 15 second connect timeout while a proxy in
     * front of the same URL returns all 2.9MB in under two seconds.
     */
    private fun download(context: Context, apkUrl: String, fileName: String): File {
        val apkUrls = UpdateApi.orderedCandidates(context, apkUrl)
        val dir = File(context.cacheDir, DOWNLOAD_DIR)
        // An extension's cached APK stays for its retry (HyperCanvasRelease.downloadedVersion).
        val kept = context.getSharedPreferences("extension_downloads", 0).all
            .filterKeys { it.endsWith(".file") }.values.toSet()
        dir.listFiles()?.forEach { if (it.name == fileName || it.name !in kept) it.delete() }
        dir.mkdirs()
        val target = File(dir, fileName)

        var lastFailure: Throwable? = null
        for (url in apkUrls) {
            if (cancelled) throw IOException("cancelled")
            // A mirror that does not answer has no progress to show; reset so the bar starts at
            // zero (or indeterminate) again on the next candidate rather than carrying a stale
            // fraction over from the previous one.
            progress = null
            try {
                val call = UpdateApi.newApkCall(url)
                currentCall = call
                if (cancelled) call.cancel()
                val connection = call.open()
                try {
                    val code = connection.responseCode
                    if (code !in 200..299) throw IOException("HTTP $code")
                    val total = connection.contentLengthLong
                    connection.inputStream.use { input ->
                        target.outputStream().use { output ->
                            val buffer = ByteArray(8 * 1024)
                            var written = 0L
                            while (true) {
                                if (System.nanoTime() > call.deadline) throw IOException("timed out")
                                val read = input.read(buffer)
                                if (read < 0) break
                                output.write(buffer, 0, read)
                                written += read
                                progress = if (total > 0) {
                                    (written.toFloat() / total).coerceIn(0f, 1f)
                                } else {
                                    null
                                }
                            }
                        }
                    }
                } finally {
                    connection.disconnect()
                }
                // Against the asset's own URL, not the first of the list: that is whichever host
                // worked last time, and the proxy's address taken as the original read back as
                // "direct" - so every other update paid the direct host's timeout again.
                UpdateApi.rememberSource(context, apkUrl, url)
                return target
            } catch (t: Throwable) {
                if (cancelled) throw t
                Log.w(TAG, "self-update could not fetch $url", t)
                lastFailure = t
                target.delete()
            }
        }
        throw lastFailure ?: IOException("no download source could be reached")
    }

    /**
     * A nightly comes from nightly.link as the Actions artifact, a zip with the APK inside; the APK
     * replaces it under the same name. An APK is a zip too, told apart by its manifest entry.
     */
    internal fun unwrapArtifact(file: File): File {
        val inner = try {
            java.util.zip.ZipFile(file).use { zip ->
                if (zip.getEntry("AndroidManifest.xml") != null) return file
                val entry = zip.entries().asSequence().firstOrNull { it.name.endsWith(".apk") } ?: return file
                File(file.parentFile, file.name + ".part").also { out ->
                    zip.getInputStream(entry).use { input -> out.outputStream().use { input.copyTo(it) } }
                }
            }
        } catch (_: java.util.zip.ZipException) {
            return file
        }
        file.delete()
        if (!inner.renameTo(file)) throw IOException("could not unpack ${file.name}")
        return file
    }

    /**
     * Streams the APK from this app's private cache. Null means root was unavailable.
     *
     * A successful self-update kills this process. [UpdateReceiver] handles its scope restart.
     */
    internal fun rootInstall(file: File, user: Int?): InstallOutcome? {
        val apk = file.absolutePath.replace("'", "'\"'\"'")
        val userArg = user?.let { " --user $it" }.orEmpty()
        val script = "if [ \"\$(id -u)\" != 0 ]; then exit 77; fi; printf '%s\\n' '$ROOT_CONFIRMED'; " +
            "pm install -r$userArg -S ${file.length()} < '$apk'"
        val process = try {
            ProcessBuilder("su", "-c", script).redirectErrorStream(true).start()
        } catch (e: IOException) {
            Log.i(TAG, "No root shell for package installation", e)
            return null
        }
        if (!process.waitFor(90, TimeUnit.SECONDS)) {
            process.destroyForcibly()
            return InstallOutcome.Failed("Root installation timed out")
        }
        val lines = runCatching { process.inputStream.bufferedReader().use { it.readLines() } }.getOrDefault(emptyList())
        if (ROOT_CONFIRMED !in lines) return null
        if (process.exitValue() == 0) return InstallOutcome.Installed
        return InstallOutcome.Failed(lines.lastOrNull { it != ROOT_CONFIRMED } ?: "Root installation failed")
    }

    /** Download and verify without handing this cross-package migration to an installer UI. */
    internal suspend fun migrationDownload(context: Context, asset: GithubAsset): File = withContext(Dispatchers.IO) {
        synchronized(UpdateInstaller) {
            check(!inFlight) { "Another download is running" }
            inFlight = true
            progress = null
            cancelled = false
        }
        try {
            val file = download(context, asset.url, asset.name)
            if (!UpdateApi.isOurs(context, file, PackageMigrationPolicy.CURRENT)) {
                file.delete()
                error("Migration APK package or signature does not match")
            }
            val archive = context.packageManager.getPackageArchiveInfo(file.absolutePath, 0)
            check(archive != null && archive.longVersionCode >= com.os4.musiccover.BuildConfig.VERSION_CODE) {
                "Migration APK is older than this app"
            }
            file
        } finally {
            currentCall = null
            inFlight = false
        }
    }

    /**
     * Opens the APK in whatever installs APKs on this device.
     *
     * Every part of this is the shape the platform documents. The URI has to come from this app's
     * FileProvider and be `content://` - a `file://` path throws `FileUriExposedException` the
     * moment it leaves the process - and it has to carry `FLAG_GRANT_READ_URI_PERMISSION`, since
     * the receiving app has no access to this app's cache directory of its own accord.
     * `FLAG_ACTIVITY_NEW_TASK` is only there because this runs on the application context.
     *
     * No installer is named, deliberately. Picking one would override the user's own default and
     * break for any build shipped under a different id; the intent is left for the system to
     * resolve.
     *
     * Started and caught rather than probed first. resolveActivity said yes on some phones and
     * startActivity then threw "No Activity found to handle Intent" (reported 2026-10-07), which
     * reached the user as the update failing: the probe and the start do not match intents the
     * same way. `ACTION_INSTALL_PACKAGE` is the second try - the system installer's own action,
     * which an APK handler that only half-declares VIEW does not stand in front of.
     */
    private fun handOff(context: Context, file: File): Boolean {
        val uri: Uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            file,
        )
        @Suppress("DEPRECATION")
        for (action in listOf(Intent.ACTION_VIEW, Intent.ACTION_INSTALL_PACKAGE)) {
            val intent = Intent(action)
                .setDataAndType(uri, MIME_APK)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            try {
                context.startActivity(intent)
                return true
            } catch (e: ActivityNotFoundException) {
                Log.w(TAG, "self-update: nothing took $action", e)
            }
        }
        return false
    }

    /**
     * The APK copied into the public Downloads, for a phone where nothing would take it. Returns
     * the name it was saved under, which MediaStore may have numbered, or null if it could not be.
     */
    private fun saveToDownloads(context: Context, file: File): String? = try {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, file.name)
            put(MediaStore.Downloads.MIME_TYPE, MIME_APK)
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw IOException("MediaStore refused the entry")
        resolver.openOutputStream(uri)!!.use { out -> file.inputStream().use { it.copyTo(out) } }
        resolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) },
            null, null)
        resolver.query(uri, arrayOf(MediaStore.Downloads.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        } ?: file.name
    } catch (t: Throwable) {
        Log.w(TAG, "self-update: could not save to Downloads", t)
        null
    }
}
