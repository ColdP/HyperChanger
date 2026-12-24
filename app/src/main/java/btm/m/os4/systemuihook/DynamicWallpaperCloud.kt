// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 btm_m
package btm.m.os4.systemuihook

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

internal const val DYN_WP_CLOUD_REPO_URL = "https://github.com/ColdP/HyperChanger-Wallpaper-Library"

internal enum class DynamicWallpaperCloudMirror(
    val id: String,
    val labelKey: String,
    val defaultLabel: String,
    val subtitleKey: String,
    val defaultSubtitle: String,
    val baseUrl: String,
) {
    GITHUB_DIRECT(
        id = DYN_WP_MIRROR_GITHUB,
        labelKey = "dyn_wp_mirror_github",
        defaultLabel = "GitHub 直连",
        subtitleKey = "dyn_wp_mirror_github_sub",
        defaultSubtitle = "raw.githubusercontent.com · 官方源",
        baseUrl = "https://raw.githubusercontent.com/ColdP/HyperChanger-Wallpaper-Library/main/",
    ),
    CN_GHFAST(
        id = DYN_WP_MIRROR_GHFAST,
        labelKey = "dyn_wp_mirror_ghfast",
        defaultLabel = "国内镜像（ghfast）",
        subtitleKey = "dyn_wp_mirror_ghfast_sub",
        defaultSubtitle = "ghfast.top · 中国大陆加速镜像",
        baseUrl = "https://ghfast.top/https://raw.githubusercontent.com/ColdP/HyperChanger-Wallpaper-Library/main/",
    ),
    CN_GHPROXY(
        id = DYN_WP_MIRROR_GHPROXY,
        labelKey = "dyn_wp_mirror_ghproxy",
        defaultLabel = "国内镜像（gh-proxy）",
        subtitleKey = "dyn_wp_mirror_ghproxy_sub",
        defaultSubtitle = "gh-proxy.org · 中国大陆备用镜像",
        baseUrl = "https://gh-proxy.org/https://raw.githubusercontent.com/ColdP/HyperChanger-Wallpaper-Library/main/",
    ),
    CDN_JSDELIVR(
        id = DYN_WP_MIRROR_JSDELIVR,
        labelKey = "dyn_wp_mirror_jsdelivr",
        defaultLabel = "CDN 镜像（jsDelivr）",
        subtitleKey = "dyn_wp_mirror_jsdelivr_sub",
        defaultSubtitle = "cdn.jsdelivr.net · 全球 CDN 节点",
        baseUrl = "https://cdn.jsdelivr.net/gh/ColdP/HyperChanger-Wallpaper-Library@main/",
    );

    fun label(): String = tr(labelKey, defaultLabel)

    fun subtitle(): String = tr(subtitleKey, defaultSubtitle)

    fun resolve(relativePath: String): String {
        val clean = relativePath.trim().removePrefix("/")
        require(clean.isNotEmpty() && !clean.contains("..") && !clean.contains('\\')) {
            "invalid cloud wallpaper path: $relativePath"
        }
        return baseUrl + clean
    }

    companion object {
        fun fromId(id: String): DynamicWallpaperCloudMirror =
            entries.firstOrNull { it.id == id } ?: GITHUB_DIRECT
    }
}

internal data class CloudDynamicWallpaperItem(
    val categoryId: String,
    val key: String,
    val title: String,
    val titleEn: String,
    val titleJa: String,
    val cmf: String,
    val accentHex: String,
    val videoPath: String,
    val previewPath: String,
    val sha1: String,
    val allKeyFrame: Boolean,
    val supportFullScreenAod: Boolean,
    val width: Int,
    val height: Int,
    val fps: Int,
    val durationMs: Long,
    val sizeBytes: Long,
    val isInteractive: Boolean,
) {
    val uniqueId: String get() = "$categoryId:$key"

    fun localizedTitle(langTag: String): String = when (langTag) {
        "en" -> titleEn.ifBlank { title }
        "ja" -> titleJa.ifBlank { titleEn.ifBlank { title } }
        else -> title
    }
}

internal data class CloudDynamicWallpaperCategory(
    val id: String,
    val title: String,
    val titleEn: String,
    val titleJa: String,
    val subtitle: String,
    val subtitleEn: String,
    val subtitleJa: String,
    val sourceDevice: String,
    val isCmfDynamic: Boolean,
    val defaultCmfColor: String,
    val supportFullScreenAod: Boolean,
    val items: List<CloudDynamicWallpaperItem>,
) {
    fun localizedTitle(langTag: String): String = when (langTag) {
        "en" -> titleEn.ifBlank { title }
        "ja" -> titleJa.ifBlank { titleEn.ifBlank { title } }
        else -> title
    }

    fun localizedSubtitle(langTag: String): String = when (langTag) {
        "en" -> subtitleEn.ifBlank { subtitle }
        "ja" -> subtitleJa.ifBlank { subtitleEn.ifBlank { subtitle } }
        else -> subtitle
    }
}

internal object DynamicWallpaperCloudClient {
    private const val MAX_INDEX_BYTES = 2 * 1024 * 1024
    private const val MAX_VIDEO_BYTES = 128L * 1024L * 1024L
    private const val THUMB_CACHE_DIR = "dyn_wp_cloud_thumbs"

    fun fetchCatalog(mirror: DynamicWallpaperCloudMirror): List<CloudDynamicWallpaperCategory> {
        val raw = fetchText(mirror.resolve("index.json"))
        val root = JSONObject(raw)
        require(root.optInt("schemaVersion", 0) == 1) { "unsupported cloud catalog schemaVersion" }
        val arr = root.optJSONArray("categories") ?: JSONArray()
        return buildList {
            for (i in 0 until arr.length()) {
                val co = arr.optJSONObject(i) ?: continue
                val id = co.optString("id").trim()
                if (id.isEmpty()) continue
                val itemsArr = co.optJSONArray("items") ?: JSONArray()
                val items = buildList {
                    for (j in 0 until itemsArr.length()) {
                        val io = itemsArr.optJSONObject(j) ?: continue
                        val key = io.optString("key").trim()
                        val video = io.optString("video").trim()
                        val preview = io.optString("preview").trim()
                        if (key.isEmpty() || video.isEmpty() || preview.isEmpty()) continue
                        if (!isSafeRelativePath(video) || !isSafeRelativePath(preview)) continue
                        add(
                            CloudDynamicWallpaperItem(
                                categoryId = id,
                                isInteractive = io.optString("interactiveType") == PersonaBundle.TYPE,
                                key = key,
                                title = io.optString("title", key),
                                titleEn = io.optString("titleEn", ""),
                                titleJa = io.optString("titleJa", ""),
                                cmf = io.optString("cmf", ""),
                                accentHex = io.optString("accentHex", "#5C63E5"),
                                videoPath = video,
                                previewPath = preview,
                                sha1 = io.optString("sha1", "").trim().lowercase(),
                                allKeyFrame = io.optBoolean("allKeyFrame", true),
                                supportFullScreenAod = io.optBoolean("supportFullScreenAod", true),
                                width = io.optInt("width", 0),
                                height = io.optInt("height", 0),
                                fps = io.optInt("fps", 60),
                                durationMs = io.optLong("durationMs", 0L),
                                sizeBytes = io.optLong("sizeBytes", 0L),
                            ),
                        )
                    }
                }
                if (items.isNotEmpty()) {
                    add(
                        CloudDynamicWallpaperCategory(
                            id = id,
                            title = co.optString("title", id),
                            titleEn = co.optString("titleEn", ""),
                            titleJa = co.optString("titleJa", ""),
                            subtitle = co.optString("subtitle", ""),
                            subtitleEn = co.optString("subtitleEn", ""),
                            subtitleJa = co.optString("subtitleJa", ""),
                            sourceDevice = co.optString("sourceDevice", ""),
                            isCmfDynamic = co.optBoolean("isCmfDynamic", false),
                            defaultCmfColor = co.optString("defaultCmfColor", ""),
                            supportFullScreenAod = co.optBoolean("supportFullScreenAod", true),
                            items = items,
                        ),
                    )
                }
            }
        }
    }

    fun loadThumbnail(
        context: Context,
        mirror: DynamicWallpaperCloudMirror,
        item: CloudDynamicWallpaperItem,
        maxSide: Int = 480,
    ): Bitmap? {
        val cacheDir = File(context.cacheDir, THUMB_CACHE_DIR).apply { mkdirs() }
        val cacheName = "${sanitizeCloudCacheKey(item.categoryId)}_${sanitizeCloudCacheKey(item.key)}_${item.sha1.take(8).ifBlank { "v1" }}.jpg"
        val cacheFile = File(cacheDir, cacheName)
        if (!cacheFile.isFile || cacheFile.length() < 64L) {
            runCatching {
                downloadToFile(
                    mirror = mirror,
                    relativePath = item.previewPath,
                    destFile = cacheFile,
                    expectedSha1 = "",
                    connectTimeoutMs = 12_000,
                    readTimeoutMs = 15_000,
                )
            }
        }
        if (!cacheFile.isFile || cacheFile.length() < 64L) return null
        return runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(cacheFile.absolutePath, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runCatching null
            var sample = 1
            while (bounds.outWidth / sample > maxSide * 2 || bounds.outHeight / sample > maxSide * 2) {
                sample *= 2
            }
            BitmapFactory.decodeFile(cacheFile.absolutePath, BitmapFactory.Options().apply { inSampleSize = sample })
        }.getOrNull()
    }

    fun downloadToFile(
        mirror: DynamicWallpaperCloudMirror,
        relativePath: String,
        destFile: File,
        expectedSha1: String = "",
        connectTimeoutMs: Int = 15_000,
        readTimeoutMs: Int = 45_000,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit = { _, _ -> },
    ) {
        val url = mirror.resolve(relativePath)
        val conn = openGetConnection(url, connectTimeoutMs, readTimeoutMs)
        val tmpFile = File(destFile.parentFile ?: destFile.absoluteFile.parentFile, "${destFile.name}.part_${System.nanoTime()}")
        try {
            val code = conn.responseCode
            check(code == HttpURLConnection.HTTP_OK) { "HTTP $code" }
            val total = conn.contentLengthLong
            val digest = if (expectedSha1.isNotBlank()) MessageDigest.getInstance("SHA-1") else null
            var downloaded = 0L
            destFile.parentFile?.mkdirs()
            conn.inputStream.use { input ->
                FileOutputStream(tmpFile).use { output ->
                    val buf = ByteArray(32 * 1024)
                    var lastReport = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        if (n == 0) continue
                        downloaded += n
                        require(downloaded <= MAX_VIDEO_BYTES) { "remote file exceeds size limit" }
                        output.write(buf, 0, n)
                        digest?.update(buf, 0, n)
                        val now = System.currentTimeMillis()
                        if (now - lastReport >= 120L || (total > 0L && downloaded >= total)) {
                            lastReport = now
                            onProgress(downloaded, total)
                        }
                    }
                }
            }
            require(downloaded > 0L) { "empty response" }
            if (digest != null) {
                val actual = digest.digest().joinToString("") { "%02x".format(it) }
                require(actual.equals(expectedSha1, ignoreCase = true)) {
                    "SHA-1 mismatch (expected ${expectedSha1.take(8)}, got ${actual.take(8)})"
                }
            }
            if (destFile.exists()) destFile.delete()
            if (!tmpFile.renameTo(destFile)) {
                tmpFile.copyTo(destFile, overwrite = true)
                tmpFile.delete()
            }
            onProgress(downloaded, if (total > 0L) total else downloaded)
        } catch (t: Throwable) {
            tmpFile.delete()
            throw t
        } finally {
            conn.disconnect()
        }
    }

    private fun fetchText(url: String): String {
        val conn = openGetConnection(url, connectTimeoutMs = 15_000, readTimeoutMs = 20_000)
        try {
            val code = conn.responseCode
            check(code == HttpURLConnection.HTTP_OK) { "HTTP $code" }
            return conn.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                val sb = StringBuilder()
                val buf = CharArray(4096)
                while (true) {
                    val n = reader.read(buf)
                    if (n < 0) break
                    require(sb.length + n <= MAX_INDEX_BYTES) { "index too large" }
                    sb.append(buf, 0, n)
                }
                sb.toString()
            }
        } finally {
            conn.disconnect()
        }
    }

    private fun openGetConnection(url: String, connectTimeoutMs: Int, readTimeoutMs: Int): HttpURLConnection {
        var current = url
        repeat(5) {
            val conn = (URL(current).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = connectTimeoutMs
                readTimeout = readTimeoutMs
                setRequestProperty("User-Agent", "HyperChanger")
                setRequestProperty("Accept", "*/*")
            }
            val code = conn.responseCode
            if (code in 301..308) {
                val loc = conn.getHeaderField("Location")
                conn.disconnect()
                if (loc.isNullOrBlank()) error("HTTP $code without Location")
                current = URL(URL(current), loc).toString()
            } else {
                return conn
            }
        }
        error("too many redirects")
    }

    private fun isSafeRelativePath(path: String): Boolean {
        if (path.isBlank() || path.startsWith('/') || path.contains('\\')) return false
        return path.split('/').none { it == ".." || it.isEmpty() }
    }

    private fun sanitizeCloudCacheKey(raw: String): String =
        raw.lowercase().replace(Regex("[^a-z0-9._-]+"), "_").take(40)
}
