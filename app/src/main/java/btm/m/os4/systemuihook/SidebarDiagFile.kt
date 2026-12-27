// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.os4.systemuihook

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * Zero-effort on-device diagnostics for the tablet toolbox sidebar.
 *
 * The hook process runs inside SecurityCenter and users cannot easily export LSPosed logs.
 * Every SidebarHooks line is mirrored to a per-process text file in the public Downloads
 * directory (MediaStore on API 29+, direct File fallback for privileged system apps).
 * Best-effort only: never throws into a hook, never blocks the caller, bounded buffer.
 */
internal object SidebarDiagFile {
    private const val DIR = "Download"
    private const val PREFIX = "HyperChanger-sidebar-diag"
    private const val MAX_BUFFER = 400
    private const val REMOTE_AUTHORITY = "btm.m.os4.systemuihook.remotediag"

    @Volatile private var relayCooldownUntil = 0L

    private val io = Executors.newSingleThreadExecutor { r ->
        Thread(r, "hc-sidebar-diag-file").apply { isDaemon = true }
    }
    private val buffer = LinkedBlockingQueue<String>()

    @Volatile private var uri: Uri? = null
    @Volatile private var fileName: String? = null
    @Volatile private var headerDone = false

    fun append(tag: String, message: String, error: Throwable? = null) {
        val ts = SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(Date())
        val line = buildString {
            append(ts).append(" [").append(tag).append("] ").append(message)
            if (error != null) append('\n').append(android.util.Log.getStackTraceString(error))
        }
        if (!buffer.offer(line)) {
            buffer.poll()
            buffer.offer(line)
        }
        io.execute { runCatching { flush() } }
    }

    private fun context(): Context? {
        runCatching {
            val at = Class.forName("android.app.ActivityThread")
                .getMethod("currentActivityThread").invoke(null)
            (at?.javaClass?.getMethod("currentApplication")?.invoke(at) as? Context)?.let { return it }
            (at?.javaClass?.getMethod("getSystemContext")?.invoke(at) as? Context)?.let { return it }
        }
        return null
    }

    private fun flush() {
        var ctx = context()
        var tries = 0
        while (ctx == null && tries < 12) {
            Thread.sleep(250)
            ctx = context()
            tries++
        }
        if (ctx == null) return // keep buffered lines for a later attempt

        val proc = runCatching { android.app.Application.getProcessName() }.getOrNull() ?: "unknown"
        val name = fileName ?: (PREFIX + "-" + proc.replace(':', '_').replace('/', '_') + ".txt")
            .also { fileName = it }

        if (uri == null) uri = ensureFile(ctx, name)
        val target = uri ?: return

        val sb = StringBuilder()
        while (true) {
            val line = buffer.poll() ?: break
            sb.append(line).append('\n')
        }
        if (sb.isEmpty()) return

        val batch = sb.toString()
        relay(ctx, proc, batch)
        val bytes = batch.toByteArray(Charsets.UTF_8)
        val ok = runCatching {
            ctx.contentResolver.openOutputStream(target, "wa")?.use { it.write(bytes) }
            true
        }.getOrDefault(false)
        if (!ok) {
            // Fallback for privileged system apps that can write the public directory directly.
            runCatching {
                val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                File(dir, name).appendBytes(bytes)
            }
        }
    }

    /**
     * 把本批诊断镜像到模块 App 的 RemoteDiagProvider（跨进程回收），
     * 这样用户无需在公共 Download 里按进程找文件。失败时退避 60s，避免反复拉起模块进程。
     */
    private fun relay(ctx: Context, proc: String, text: String) {
        val now = System.currentTimeMillis()
        if (now < relayCooldownUntil) return
        val ok = runCatching {
            val uri = Uri.parse("content://$REMOTE_AUTHORITY/")
            val bundle = android.os.Bundle().apply {
                putString("proc", proc)
                putString("lines", text)
            }
            ctx.contentResolver.call(uri, "append", null, bundle)
                ?.getBoolean("ok") ?: false
        }.getOrDefault(false)
        relayCooldownUntil = if (ok) 0L else now + 60_000L
    }

    private fun ensureFile(ctx: Context, name: String): Uri? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            return runCatching {
                val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                if (!dir.exists()) dir.mkdirs()
                val f = File(dir, name)
                f.writeText(header(ctx, name))
                Uri.fromFile(f)
            }.getOrNull()
        }

        // Reuse the file from a previous process start and truncate it for the current session.
        runCatching {
            val projection = arrayOf(MediaStore.Downloads._ID)
            ctx.contentResolver.query(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                projection,
                "${MediaStore.Downloads.DISPLAY_NAME}=?",
                arrayOf(name),
                null,
            )?.use { c ->
                if (c.moveToFirst()) {
                    val existing = ContentUris.withAppendedId(
                        MediaStore.Downloads.EXTERNAL_CONTENT_URI, c.getLong(0),
                    )
                    ctx.contentResolver.openOutputStream(existing, "w")?.use {
                        it.write(header(ctx, name).toByteArray(Charsets.UTF_8))
                    }
                    headerDone = true
                    return existing
                }
            }
        }

        return runCatching {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, name)
                put(MediaStore.Downloads.MIME_TYPE, "text/plain")
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val created = ctx.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: return@runCatching null
            ctx.contentResolver.openOutputStream(created)?.use {
                it.write(header(ctx, name).toByteArray(Charsets.UTF_8))
            }
            val done = ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }
            ctx.contentResolver.update(created, done, null, null)
            headerDone = true
            created
        }.getOrNull()
    }

    private fun header(ctx: Context, name: String): String = buildString {
        append("HyperChanger sidebar diagnostic\n")
        append("file=").append(name).append('\n')
        append("time=").append(SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())).append('\n')
        append("process=").append(runCatching { android.app.Application.getProcessName() }.getOrNull()).append('\n')
        append("hostContextPkg=").append(ctx.packageName).append('\n')
        append("device=").append(Build.MANUFACTURER).append(' ').append(Build.MODEL).append('\n')
        append("android=").append(Build.VERSION.RELEASE).append(" sdk=").append(Build.VERSION.SDK_INT).append('\n')
        append("fingerprint=").append(Build.FINGERPRINT).append('\n')
        append("------------------------------------------------\n")
    }
}
