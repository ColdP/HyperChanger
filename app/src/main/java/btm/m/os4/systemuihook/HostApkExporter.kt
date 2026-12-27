// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.os4.systemuihook

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.io.FileInputStream
import java.io.OutputStream
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * One-shot copy of the host SecurityCenter APK into the public Downloads directory.
 *
 * Tablet builds ship an independent, differently-obfuscated MIUISecurityCenterPad APK whose
 * glass/background methods do not match any phone mapping. Reverse-engineering that exact file
 * is the reliable way to add a tablet mapping, and users cannot easily browse /product/priv-app
 * or use adb. The hook process already has read access to its own sourceDir, so we copy it here
 * without root or MT Manager.
 *
 * Best-effort only: runs on a daemon thread, idempotent by display name + size, never throws
 * into a hook and never blocks the caller.
 */
internal object HostApkExporter {
    private const val DIR = "Download"
    private const val MIME_APK = "application/vnd.android.package-archive"

    private val running = AtomicBoolean(false)
    private val io = Executors.newSingleThreadExecutor { r ->
        Thread(r, "hc-host-apk-export").apply { isDaemon = true }
    }

    fun exportIfNeeded(
        sourceDir: String?,
        versionName: String?,
        versionCode: Long,
        versionMatched: Boolean,
        log: (String, Throwable?) -> Unit,
    ) {
        if (sourceDir.isNullOrBlank()) return
        val isPad = isTabletBuild(sourceDir, versionName)
        // Phone builds that match a known mapping do not need a 100MB copy.
        if (versionMatched && !isPad) return
        if (!running.compareAndSet(false, true)) return

        val src = File(sourceDir)
        if (!src.isFile) {
            log("Host APK export skipped: source is not a file: $sourceDir", null)
            running.set(false)
            return
        }

        val base = sanitize(
            when {
                sourceDir.contains("MIUISecurityCenterPad", ignoreCase = true) -> "MIUISecurityCenterPad"
                sourceDir.contains("MIUISecurityCenter", ignoreCase = true) -> "MIUISecurityCenter"
                else -> src.nameWithoutExtension
            },
        )
        val vn = sanitize(versionName ?: "unknown")
        val fileName = "$base-$vn-$versionCode.apk"

        io.execute {
            var target: Uri? = null
            try {
                val ctx = waitContext()
                if (ctx == null) {
                    log("Host APK export failed: no application context", null)
                    return@execute
                }
                target = prepareTarget(ctx, fileName, src.length(), log)
                if (target == null) return@execute // already complete, or preparation failed (logged)
                val copied = copy(ctx, src, target)
                if (copied == src.length()) {
                    log("Host APK exported: $fileName (${copied} bytes) -> Download/", null)
                } else {
                    log("Host APK export incomplete: $fileName copied=$copied/${src.length()}", null)
                    runCatching { ctx.contentResolver.delete(target, null, null) }
                }
            } catch (t: Throwable) {
                log("Host APK export error: ${t.javaClass.simpleName}: ${t.message}", t)
                target?.let { runCatching { waitContext()?.contentResolver?.delete(it, null, null) } }
            } finally {
                running.set(false)
            }
        }
    }

    /** Returns the pending-content uri to copy into, or null when nothing should be copied. */
    private fun prepareTarget(
        ctx: Context,
        fileName: String,
        sourceSize: Long,
        log: (String, Throwable?) -> Unit,
    ): Uri? {
        // Reuse an existing complete file across process restarts.
        runCatching {
            val projection = arrayOf(MediaStore.Downloads._ID, MediaStore.MediaColumns.SIZE)
            ctx.contentResolver.query(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                projection,
                "${MediaStore.Downloads.DISPLAY_NAME}=?",
                arrayOf(fileName),
                null,
            )?.use { c ->
                if (c.moveToFirst()) {
                    val id = c.getLong(0)
                    val size = if (c.columnCount > 1 && !c.isNull(1)) c.getLong(1) else -1L
                    val existing = ContentUris.withAppendedId(
                        MediaStore.Downloads.EXTERNAL_CONTENT_URI, id,
                    )
                    if (size == sourceSize && sourceSize > 0) {
                        log("Host APK already exported: $fileName ($size bytes)", null)
                        return null
                    }
                    ctx.contentResolver.delete(existing, null, null)
                }
            }
        }.onFailure { log("Host APK export query failed", it) }

        return runCatching {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                put(MediaStore.Downloads.MIME_TYPE, MIME_APK)
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = ctx.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            if (uri == null) log("Host APK export insert returned null: $fileName", null)
            uri
        }.getOrElse {
            log("Host APK export insert failed: ${it.javaClass.simpleName}: ${it.message}", it)
            null
        }
    }

    private fun copy(ctx: Context, src: File, uri: Uri): Long {
        var total = 0L
        val output: OutputStream = ctx.contentResolver.openOutputStream(uri, "w")
            ?: error("openOutputStream returned null")
        output.use { out ->
            FileInputStream(src).use { input ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(buffer)
                    if (n <= 0) break
                    out.write(buffer, 0, n)
                    total += n
                }
                out.flush()
            }
        }
        runCatching {
            val done = ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }
            ctx.contentResolver.update(uri, done, null, null)
        }
        return total
    }

    private fun isTabletBuild(sourceDir: String?, versionName: String?): Boolean {
        if (sourceDir?.contains("Pad", ignoreCase = true) == true) return true
        if (versionName?.contains("pad", ignoreCase = true) == true) return true
        val ctx = currentContext() ?: return false
        return runCatching {
            ctx.resources.configuration.smallestScreenWidthDp >= 600
        }.getOrDefault(false)
    }

    private fun sanitize(value: String): String =
        value.replace(Regex("[\\\\/:*?\"<>|\\s]+"), "_").trim('_').ifBlank { "unknown" }

    private fun currentContext(): Context? = runCatching {
        val at = Class.forName("android.app.ActivityThread")
            .getMethod("currentActivityThread").invoke(null)
        (at?.javaClass?.getMethod("currentApplication")?.invoke(at) as? Context)
            ?: (at?.javaClass?.getMethod("getSystemContext")?.invoke(at) as? Context)
    }.getOrNull()

    private fun waitContext(): Context? {
        var ctx = currentContext()
        var tries = 0
        while (ctx == null && tries < 12) {
            Thread.sleep(250)
            ctx = currentContext()
            tries++
        }
        return ctx
    }
}
