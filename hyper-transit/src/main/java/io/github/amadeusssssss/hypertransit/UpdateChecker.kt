package io.github.amadeusssssss.hypertransit

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL

/** Checks GitHub Releases for newer Hyper Transit Island versions. */
object UpdateChecker {

    const val LATEST_RELEASE_API =
        "https://api.github.com/repos/Amadeusssssss/HyperTransitIsland/releases/latest"
    const val RELEASES_PAGE =
        "https://github.com/Amadeusssssss/HyperTransitIsland/releases"
    const val AUTO_CHECK_INTERVAL_MS = 6L * 60L * 60L * 1000L

    internal fun shouldAutoCheck(
        enabled: Boolean,
        lastCheckedMs: Long,
        nowMs: Long = System.currentTimeMillis(),
        intervalMs: Long = AUTO_CHECK_INTERVAL_MS,
    ): Boolean {
        if (!enabled) return false
        if (lastCheckedMs <= 0L) return true
        return nowMs - lastCheckedMs >= intervalMs
    }

    data class ReleaseInfo(
        val tagName: String,
        val version: String,
        val htmlUrl: String,
        val apkUrl: String?,
        val body: String,
        val posterUrl: String? = null,
    )

    sealed interface Result {
        data class UpdateAvailable(val release: ReleaseInfo) : Result
        data class UpToDate(val currentVersion: String) : Result
        data class Error(val message: String) : Result
    }

    internal fun isNewerVersion(remote: String, current: String): Boolean {
        val rClean = remote.trim().removePrefix("v").removePrefix("V")
        val cClean = current.trim().removePrefix("v").removePrefix("V")
        val (rCore, rPre) = rClean.split('-', limit = 2).let { it[0] to it.getOrElse(1) { "" } }
        val (cCore, cPre) = cClean.split('-', limit = 2).let { it[0] to it.getOrElse(1) { "" } }
        val rParts = rCore.split('.').map { it.toIntOrNull() ?: 0 }
        val cParts = cCore.split('.').map { it.toIntOrNull() ?: 0 }
        val len = maxOf(rParts.size, cParts.size)
        for (i in 0 until len) {
            val rv = rParts.getOrElse(i) { 0 }
            val cv = cParts.getOrElse(i) { 0 }
            if (rv != cv) return rv > cv
        }
        return rPre.isEmpty() && cPre.isNotEmpty()
    }

    internal fun parseReleaseJson(jsonText: String): ReleaseInfo? = runCatching {
        val obj = JSONObject(jsonText)
        val tagName = obj.optString("tag_name").trim()
        val version = tagName.removePrefix("v").removePrefix("V")
        if (tagName.isBlank() || version.isBlank()) return null
        val htmlUrl = obj.optString("html_url").trim().ifEmpty { RELEASES_PAGE }
        val body = obj.optString("body").trim()
        val assets = obj.optJSONArray("assets")
        var apkUrl: String? = null
        var posterUrl: String? = null
        var posterPreferred = false
        if (assets != null) {
            for (i in 0 until assets.length()) {
                val asset = assets.optJSONObject(i) ?: continue
                val name = asset.optString("name").trim()
                val downloadUrl = asset.optString("browser_download_url").trim().ifEmpty { null } ?: continue
                if (apkUrl == null && name.endsWith(".apk", ignoreCase = true)) {
                    apkUrl = downloadUrl
                } else if (isImageAsset(name)) {
                    val preferred = name.contains("update", ignoreCase = true) ||
                        name.contains("poster", ignoreCase = true)
                    if (posterUrl == null || (preferred && !posterPreferred)) {
                        posterUrl = downloadUrl
                        posterPreferred = preferred
                    }
                }
            }
        }
        if (posterUrl == null) {
            posterUrl = MD_IMAGE_URL.find(body)?.groupValues?.getOrNull(1)
        }
        ReleaseInfo(
            tagName = tagName,
            version = version,
            htmlUrl = htmlUrl,
            apkUrl = apkUrl,
            body = body,
            posterUrl = posterUrl,
        )
    }.getOrNull()

    /** Cleans GitHub Release Markdown into readable plain text for the in-app update dialog. */
    internal fun formatReleaseNotes(raw: String): String {
        if (raw.isBlank()) return ""
        val lines = raw.replace("\r\n", "\n").lines()
        val kept = ArrayList<String>(lines.size)
        for (line in lines) {
            val trimmed = line.trim()
            if (trimmed.startsWith("**Full Changelog**") || trimmed.startsWith("Full Changelog:")) continue
            if (MD_IMAGE_LINE.matches(trimmed)) continue
            var cleaned = line
                .replace(Regex("^#{1,6}\\s+"), "")
                .replace(Regex("^\\s*[-*]\\s+"), "• ")
                .replace("**", "")
                .replace("`", "")
            if (cleaned.isBlank()) cleaned = ""
            kept.add(cleaned)
        }
        return kept.joinToString("\n")
            .replace(Regex("\n{3,}"), "\n\n")
            .trim()
    }

    suspend fun fetchPoster(url: String, maxWidthPx: Int = 1080): Bitmap? = withContext(Dispatchers.IO) {
        runCatching {
            var currentUrl = url
            var conn: HttpURLConnection? = null
            try {
                for (hop in 0..4) {
                    conn?.disconnect()
                    conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                        requestMethod = "GET"
                        instanceFollowRedirects = false
                        connectTimeout = 8_000
                        readTimeout = 12_000
                        setRequestProperty("User-Agent", "HyperTransitIsland")
                    }
                    val code = conn.responseCode
                    if (code in setOf(301, 302, 303, 307, 308)) {
                        val next = conn.getHeaderField("Location")?.trim().orEmpty()
                        if (next.isEmpty()) return@withContext null
                        currentUrl = URL(URL(currentUrl), next).toString()
                        continue
                    }
                    if (code != HttpURLConnection.HTTP_OK) return@withContext null
                    val bytes = conn.inputStream.use { input ->
                        val out = ByteArrayOutputStream()
                        val buf = ByteArray(8192)
                        var total = 0
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            total += n
                            if (total > MAX_POSTER_BYTES) return@withContext null
                            out.write(buf, 0, n)
                        }
                        out.toByteArray()
                    }
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@withContext null
                    var sample = 1
                    while (bounds.outWidth / sample > maxWidthPx) {
                        sample *= 2
                    }
                    val opts = BitmapFactory.Options().apply { inSampleSize = sample }
                    return@withContext BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
                }
                null
            } finally {
                conn?.disconnect()
            }
        }.getOrNull()
    }

    private fun isImageAsset(name: String): Boolean =
        name.endsWith(".png", ignoreCase = true) ||
            name.endsWith(".jpg", ignoreCase = true) ||
            name.endsWith(".jpeg", ignoreCase = true) ||
            name.endsWith(".webp", ignoreCase = true)

    private const val MAX_POSTER_BYTES = 8 * 1024 * 1024
    private val MD_IMAGE_LINE = Regex("^!\\[[^\\]]*]\\([^)]+\\)$")
    private val MD_IMAGE_URL = Regex("!\\[[^\\]]*]\\((https?://[^)\\s]+)\\)")

    suspend fun check(currentVersion: String): Result {
        // Merged into HyperChanger: the host APK owns distribution, so the standalone
        // HyperTransitIsland GitHub release checker is disabled (no network call / update prompt).
        return Result.Error("updates disabled in merged HyperChanger build")
    }
}
