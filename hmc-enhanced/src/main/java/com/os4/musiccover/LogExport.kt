// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 Lewewe (HyperMusicCover-Enhanced, https://github.com/Lewewe/HyperMusicCover-Enhanced)
package com.os4.musiccover

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.os4.musiccover.ui.screen.home.SystemVersion
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * One file a user can attach to a report, so nobody has to find LSPosed's log directory.
 *
 * Module output reaches LSPosed's own files, not logcat (logd keeps nothing under error on these
 * phones), so the module log is read from there, previous boot first. Only lines from our own
 * packages are kept: other modules' lines in the same file can carry the user's private data.
 * Of those modules only the names go in, as one hooking the same process can be the cause.
 * The crash buffer is taken whole, since a SystemUI or app crash is what most reports need.
 * The saved settings go in too, with API keys hidden, so a report says which features were on.
 */
object LogExport {
    /**
     * The relay (tools/log-relay) that hands a log to the maintainer's Telegram bot. The bot token
     * lives only in the relay: anyone can pull a token out of this public APK.
     */
    const val RELAY = "https://log.yzc26623.top"

    private val SCRIPT = """
        echo "== device"
        for k in ro.product.marketname ro.product.model ro.product.device ro.mi.os.version.incremental \
          ro.build.version.incremental ro.build.version.release ro.build.version.sdk ro.build.characteristics \
          ro.build.fingerprint persist.sys.locale ro.product.locale; do
          echo "${'$'}k=${'$'}(getprop ${'$'}k)"
        done
        wm size; wm density
        echo "uptime=${'$'}(uptime)"
        for f in /data/adb/modules/*/module.prop; do
          grep -q -i lsposed "${'$'}f" && echo "lsposed ${'$'}(grep -m1 '^version=' "${'$'}f")"
        done
        echo "== packages"
        for p in com.yzc26623.HyperMusicCoverEnhanced top.yzc26623.HMCEnhanced com.yzc26623.HyperImmersive com.yzc26623.HyperCanvas com.yzc26623.HyperRear \
          com.android.systemui miui.systemui.plugin com.miui.miwallpaper com.miui.aod com.xiaomi.subscreencenter; do
          echo "${'$'}p ${'$'}(dumpsys package ${'$'}p 2>/dev/null | grep -m1 versionName)"
        done
        echo "== settings"
        # Every saved setting, as SystemUI loads it at start; API keys are hidden.
        # Through init's root: su started from this app keeps its mount namespace, where app data
        # isolation hides every other app's data directory.
        R=/proc/1/root
        sed -E 's/^([A-Za-z]*key)=.*/\1=<hidden>/' ${'$'}R/data/user_de/0/com.android.systemui/files/mc_cover_state 2>/dev/null
        echo "== extensions"
        # Each extension's settings (keys, tokens and cities hidden) and its own trace and crash files.
        for p in com.yzc26623.HyperImmersive com.yzc26623.HyperCanvas com.yzc26623.HyperRear top.yzc26623.HyperRearCalibrator; do
          pm path ${'$'}p >/dev/null 2>&1 || continue
          d=${'$'}R/data/user/0/${'$'}p
          echo "-- ${'$'}p"
          for f in ${'$'}d/shared_prefs/*.xml; do
            [ -f "${'$'}f" ] || continue
            echo "[${'$'}{f##*/}]"
            sed -E '/name="[^"]*([Kk]ey|[Tt]oken|[Ss]ecret|[Pp]assword|city|[Ll]ocation)/{s/>[^<]*</>hidden</;s/value="[^"]*"/value="hidden"/;}' "${'$'}f"
          done
          for f in ${'$'}d/files/*.txt; do
            [ -f "${'$'}f" ] && { echo "[${'$'}{f##*/}]"; tail -n 300 "${'$'}f"; }
          done
        done
        echo "== modules in the same processes"
        # Names, line counts and times only. One that logs nothing does not show up here.
        cat /data/adb/lspd/log.old/modules_* /data/adb/lspd/log/modules_* 2>/dev/null | awk '
          match(${'$'}0, /\] \((com\.android\.systemui|miui\.systemui\.plugin|com\.miui\.miwallpaper|com\.miui\.aod|com\.miui\.home|system)(:[A-Za-z0-9_.]+)?\)\[[A-Za-z0-9_.]+,/) {
            k = substr(${'$'}0, RSTART + 2, RLENGTH - 3); t = ${'$'}2; n[k]++
            if (!(k in first) || t < first[k]) first[k] = t
            if (t > last[k]) last[k] = t
          }
          END { for (k in n) print k "] " n[k] " lines, " first[k] " to " last[k] }' | sort
        echo "== app crashes"
        # Kept across reboots, unlike the crash buffer, and with ANRs: ours and the processes we hook.
        for f in ${'$'}(ls -t /data/system/dropbox/*app_crash* /data/system/dropbox/*app_anr* 2>/dev/null | head -n 40); do
          case "${'$'}f" in *.gz) t="zcat";; *) t="cat";; esac
          ${'$'}t "${'$'}f" 2>/dev/null | head -n 5 | grep -q -e yzc26623 -e com.android.systemui -e miui.systemui.plugin \
            -e com.miui.miwallpaper -e com.miui.aod -e com.xiaomi.subscreencenter || continue
          echo "-- ${'$'}{f##*/}"
          ${'$'}t "${'$'}f" 2>/dev/null | head -n 150
          # An ANR opens with pages of statistics: the stack that was stuck comes long after them.
          case "${'$'}f" in *anr*) ${'$'}t "${'$'}f" 2>/dev/null | awk '/^"main" /{p=1} p{print} p&&/^${'$'}/{exit}' | head -n 120;; esac
        done
        echo "== module log"
        for f in ${'$'}(ls -tr /data/adb/lspd/log.old/modules_* /data/adb/lspd/log/modules_* 2>/dev/null); do
          grep -F -e com.yzc26623.Hyper -e top.yzc26623.HMCEnhanced "${'$'}f"
        done | tail -n 20000
        echo "== crash"
        logcat -d -b crash
        exit 0
    """.trimIndent()

    /** The report, or null when root was refused or nothing came back. */
    private fun collect(): ByteArray? = runCatching {
        val process = ProcessBuilder("su").redirectErrorStream(true).start()
        process.outputStream.use { it.write((SCRIPT + "\n").toByteArray()) }
        val bytes = process.inputStream.use { it.readBytes() }
        bytes.takeIf { process.waitFor() == 0 && it.isNotEmpty() }
    }.getOrNull()

    /** False when root was refused or nothing was written. */
    suspend fun write(context: Context, uri: Uri): Boolean = withContext(Dispatchers.IO) {
        val bytes = collect() ?: return@withContext false
        runCatching {
            context.contentResolver.openOutputStream(uri)?.use { it.write(bytes) } != null
        }.getOrDefault(false)
    }

    /** The report off the main thread, or null when root was refused. */
    suspend fun collectAsync(): ByteArray? = withContext(Dispatchers.IO) { collect() }

    /**
     * Most photos and videos one report takes, all together: Telegram's bots upload up to 50 MB a
     * file, and the relay holds the whole form in its 128 MB of memory.
     */
    const val MAX_MEDIA = 45L * 1024 * 1024

    /** "Xiaomi 17 Pro (2509FPN0BC)": the name people know it by, and the model the logs go by. */
    private fun deviceName(): String {
        val market = SystemVersion.prop("ro.product.marketname")
        return if (market.isEmpty()) android.os.Build.MODEL else "$market (${android.os.Build.MODEL})"
    }

    /** [uri]'s size in bytes, or -1 when the provider does not say. */
    fun mediaSize(context: Context, uri: Uri): Long = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use {
            if (it.moveToFirst() && !it.isNull(0)) it.getLong(0) else -1L
        } ?: -1L
    }.getOrDefault(-1L)

    /**
     * Sends [log] (null: a feature request, which has none), [reason] and any photos or videos through [RELAY] as one multipart form,
     * calling [onProgress] (0 to 99, off the main thread) as it goes. Null on no network or a
     * refused upload, else the relay's id for what was sent (empty if it gave none) and its number.
     */
    suspend fun send(context: Context, log: ByteArray?, reason: String, name: String, contact: String, media: List<Uri>,
                     onProgress: (Int) -> Unit): Pair<String, Int>? = withContext(Dispatchers.IO) {
        runCatching {
            val cr = context.contentResolver
            val boundary = "hmce${System.nanoTime()}"
            fun head(name: String, file: String?, type: String) = buildString {
                append("--").append(boundary).append("\r\nContent-Disposition: form-data; name=\"").append(name).append('"')
                if (file != null) append("; filename=\"").append(file.replace(Regex("[\"\\r\\n\\\\]"), "_")).append('"')
                append("\r\nContent-Type: ").append(type).append("\r\n\r\n")
            }.toByteArray()
            val total = ((log?.size ?: 0) + reason.length).coerceAtLeast(1) + media.sumOf { mediaSize(context, it).coerceAtLeast(0L) }
            var sent = 0L
            val conn = java.net.URL(RELAY).openConnection() as java.net.HttpURLConnection
            try {
                conn.requestMethod = "POST"
                conn.connectTimeout = 15_000
                conn.readTimeout = 120_000
                conn.doOutput = true
                conn.setChunkedStreamingMode(64 * 1024)
                conn.setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
                conn.setRequestProperty("X-HMC-Version", BuildConfig.VERSION_NAME)
                conn.setRequestProperty("X-HMC-Install", LogSender.installation(context))
                conn.setRequestProperty("X-HMC-Device", android.os.Build.MODEL)
                conn.outputStream.use { out ->
                    fun pipe(input: java.io.InputStream) {
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            sent += n
                            onProgress((sent * 99 / total).toInt().coerceIn(0, 99))
                        }
                    }
                    // As form fields, not headers: a market name can be 小米17 Pro, and headers are ASCII.
                    val fields = listOf("type" to if (log == null) "request" else "report",
                        "reason" to reason, "name" to name, "contact" to contact, "device" to deviceName(),
                        "os" to "${SystemVersion.hyperOs(android.os.Build.DISPLAY)} · Android ${android.os.Build.VERSION.RELEASE}",
                        "time" to java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss 'UTC'XXX", java.util.Locale.US)
                            .format(java.util.Date()))
                    for ((k, v) in fields) {
                        out.write(head(k, null, "text/plain; charset=utf-8"))
                        out.write(v.toByteArray())
                        out.write("\r\n".toByteArray())
                    }
                    // Every part above and below ends its own line.
                    if (log != null) {
                        out.write(head("log", "log.txt", "text/plain; charset=utf-8"))
                        pipe(log.inputStream())
                        out.write("\r\n".toByteArray())
                    }
                    for (uri in media) {
                        out.write(head("media", mediaName(context, uri), cr.getType(uri) ?: "application/octet-stream"))
                        cr.openInputStream(uri)!!.use(::pipe)
                        out.write("\r\n".toByteArray())
                    }
                    out.write("--$boundary--\r\n".toByteArray())
                }
                if (conn.responseCode == 429) {
                    LogSender.waitForSend(context, conn.getHeaderFieldInt("Retry-After", 60))
                    null
                } else if (conn.responseCode != 200) null else conn.getHeaderField("X-HMC-Id").orEmpty() to
                    (Regex("\\d+").find(conn.inputStream.bufferedReader().readText())?.value?.toInt() ?: 0)
            } finally {
                conn.disconnect()
            }
        }.getOrNull()
    }

    fun mediaName(context: Context, uri: Uri): String = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        }
    }.getOrNull() ?: "media"
}
