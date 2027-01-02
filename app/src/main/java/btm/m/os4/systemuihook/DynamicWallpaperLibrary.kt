// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 btm_m
package btm.m.os4.systemuihook

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import io.github.libxposed.service.XposedService
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

private const val BUILTIN_ASSETS_ROOT = "dynamic_wallpapers/builtin"
private const val BUILTIN_CATALOG_ASSET = "$BUILTIN_ASSETS_ROOT/catalog.json"
private const val LIBRARY_ROOT_DIR = "dynamic_wallpaper_library"
private const val IMPORTED_PACKS_DIR = "imported"
private const val STAGE_CACHE_DIR = "stage_cache"
private const val PACK_META_FILE = "pack_meta.json"
private const val WALLPAPER_CONFIG_FILE = "wallpaper_config.json"
private const val STAGE_FINGERPRINT_FILE = ".hc_dyn_wp_stage_v2"

internal sealed class DynamicWallpaperAssetSource {
    data class Asset(val assetPath: String) : DynamicWallpaperAssetSource()
    data class LocalFile(val file: File) : DynamicWallpaperAssetSource()
}

internal data class DynamicWallpaperEntry(
    val id: String,
    val packId: String,
    val entryKey: String,
    val titleKey: String?,
    val defaultTitle: String,
    val cmfCode: String,
    val accentHex: String,
    val videoFileName: String,
    val previewFileName: String,
    val videoSource: DynamicWallpaperAssetSource,
    val previewSource: DynamicWallpaperAssetSource,
    val allKeyFrame: Boolean,
    val supportFullScreenAod: Boolean,
    val width: Int,
    val height: Int,
    val fps: Int,
    val durationMs: Long,
    val sizeBytes: Long,
    val sha1: String,
    val isBuiltIn: Boolean,
    val colorFamily: String? = null,
    val isInteractive: Boolean = videoSource is DynamicWallpaperAssetSource.LocalFile &&
        PersonaBundle.recognizes(videoSource.file),
) {
    val interactiveType: String get() = PersonaBundle.type((videoSource as DynamicWallpaperAssetSource.LocalFile).file)

    fun displayTitle(): String =
        if (colorFamily != null) when (defaultTitle) {
            "Green" -> tr("dyn_wp_tendies_green", "绿色")
            "Blue" -> tr("dyn_wp_tendies_blue", "蓝色")
            "Yellow" -> tr("dyn_wp_tendies_yellow", "黄色")
            "Pink" -> tr("dyn_wp_tendies_pink", "粉色")
            "Black" -> tr("dyn_wp_tendies_black", "黑色")
            "White" -> tr("dyn_wp_tendies_white", "白色")
            "Natural" -> tr("dyn_wp_tendies_natural", "原色")
            else -> defaultTitle
        } else if (!titleKey.isNullOrBlank()) tr(titleKey, defaultTitle) else defaultTitle
}

internal data class DynamicWallpaperPack(
    val id: String,
    val titleKey: String?,
    val defaultTitle: String,
    val subtitleKey: String?,
    val defaultSubtitle: String,
    val sourceDevice: String,
    val isBuiltIn: Boolean,
    val isCmfDynamic: Boolean,
    val defaultCmfColor: String,
    val supportFullScreenAod: Boolean = true,
    val entries: List<DynamicWallpaperEntry>,
    val rootDir: File? = null,
) {
    fun displayTitle(): String =
        if (!titleKey.isNullOrBlank()) tr(titleKey, defaultTitle) else defaultTitle

    fun displaySubtitle(): String =
        if (!subtitleKey.isNullOrBlank()) tr(subtitleKey, defaultSubtitle) else defaultSubtitle
}

/**
 * Extension point for future wallpaper pack providers (built-in OEM ports, local imports,
 * or future downloadable packs).
 */
internal interface DynamicWallpaperPackSource {
    fun loadPacks(context: Context): List<DynamicWallpaperPack>
}

internal data class DynamicWallpaperVideoProbe(
    val width: Int,
    val height: Int,
    val fps: Int,
    val durationMs: Long,
    val sizeBytes: Long,
    val previewBitmap: Bitmap?,
)

internal data class DynamicWallpaperStageResult(
    val themeRoot: String,
    val cmfConfigPath: String,
    val miRoot: String,
    val stagedCount: Int,
    val stagedGroupCount: Int,
)

internal object BuiltInDynamicWallpaperSource : DynamicWallpaperPackSource {
    override fun loadPacks(context: Context): List<DynamicWallpaperPack> {
        val raw = runCatching {
            context.assets.open(BUILTIN_CATALOG_ASSET).bufferedReader(Charsets.UTF_8).use { it.readText() }
        }.getOrNull() ?: return emptyList()
        val root = runCatching { JSONObject(raw) }.getOrNull() ?: return emptyList()
        val packsArray = root.optJSONArray("packs") ?: return emptyList()
        return buildList {
            for (i in 0 until packsArray.length()) {
                val po = packsArray.optJSONObject(i) ?: continue
                val packId = po.optString("id").trim()
                if (packId.isEmpty()) continue
                val entriesArr = po.optJSONArray("entries") ?: JSONArray()
                val entries = buildList {
                    for (j in 0 until entriesArr.length()) {
                        val eo = entriesArr.optJSONObject(j) ?: continue
                        val key = eo.optString("key").trim()
                        val videoFile = eo.optString("videoFile").trim()
                        val previewFile = eo.optString("previewFile").trim()
                        if (key.isEmpty() || videoFile.isEmpty() || previewFile.isEmpty()) continue
                        add(
                            DynamicWallpaperEntry(
                                id = "$packId:$key",
                                packId = packId,
                                entryKey = key,
                                titleKey = eo.optString("titleKey").takeIf { it.isNotBlank() },
                                defaultTitle = eo.optString("defaultTitle", key),
                                cmfCode = eo.optString("cmf", ""),
                                accentHex = eo.optString("accentHex", "#5C63E5"),
                                videoFileName = videoFile,
                                previewFileName = previewFile,
                                videoSource = DynamicWallpaperAssetSource.Asset("$BUILTIN_ASSETS_ROOT/$packId/$videoFile"),
                                previewSource = DynamicWallpaperAssetSource.Asset("$BUILTIN_ASSETS_ROOT/$packId/$previewFile"),
                                allKeyFrame = eo.optBoolean("allKeyFrame", true),
                                supportFullScreenAod = eo.optBoolean("supportFullScreenAod", true),
                                width = eo.optInt("width", 1120),
                                height = eo.optInt("height", 2436),
                                fps = eo.optInt("fps", 60),
                                durationMs = eo.optLong("durationMs", 2000L),
                                sizeBytes = eo.optLong("sizeBytes", 0L),
                                sha1 = eo.optString("sha1", ""),
                                isBuiltIn = true,
                            ),
                        )
                    }
                }
                if (entries.isNotEmpty()) {
                    add(
                        DynamicWallpaperPack(
                            id = packId,
                            titleKey = po.optString("titleKey").takeIf { it.isNotBlank() },
                            defaultTitle = po.optString("defaultTitle", packId),
                            subtitleKey = po.optString("subtitleKey").takeIf { it.isNotBlank() },
                            defaultSubtitle = po.optString("defaultSubtitle", ""),
                            sourceDevice = po.optString("sourceDevice", "Xiaomi 18 Pro Max"),
                            isBuiltIn = true,
                            isCmfDynamic = po.optBoolean("isCmfDynamic", false),
                            defaultCmfColor = po.optString("defaultCmfColor", ""),
                            supportFullScreenAod = true,
                            entries = entries,
                            rootDir = null,
                        ),
                    )
                }
            }
        }
    }
}

internal object ImportedDynamicWallpaperSource : DynamicWallpaperPackSource {
    override fun loadPacks(context: Context): List<DynamicWallpaperPack> {
        val root = importedRootDir(context)
        if (!root.isDirectory) return emptyList()
        val dirs = root.listFiles { f -> f.isDirectory }
            ?.sortedWith(compareBy<File> { readCreatedAt(it) }.thenBy { it.name })
            .orEmpty()
        return dirs.mapNotNull { dir -> loadPackFromDir(dir) }
    }

    internal fun importedRootDir(context: Context): File =
        File(File(context.filesDir, LIBRARY_ROOT_DIR), IMPORTED_PACKS_DIR)

    private fun readCreatedAt(dir: File): Long = runCatching {
        val meta = File(dir, PACK_META_FILE)
        if (meta.isFile) JSONObject(meta.readText(Charsets.UTF_8)).optLong("createdAt", dir.lastModified())
        else dir.lastModified()
    }.getOrDefault(dir.lastModified())

    internal fun loadPackFromDir(dir: File): DynamicWallpaperPack? {
        val metaFile = File(dir, PACK_META_FILE)
        val meta = runCatching {
            if (metaFile.isFile) JSONObject(metaFile.readText(Charsets.UTF_8)) else null
        }.getOrNull() ?: return null
        val packId = meta.optString("id", dir.name).trim()
        if (packId.isEmpty()) return null
        val arr = meta.optJSONArray("entries") ?: JSONArray()
        val entries = buildList {
            for (i in 0 until arr.length()) {
                val eo = arr.optJSONObject(i) ?: continue
                val key = eo.optString("key").trim()
                val videoFileName = eo.optString("videoFile").trim()
                val previewFileName = eo.optString("previewFile").trim()
                if (key.isEmpty() || videoFileName.isEmpty()) continue
                val vf = File(dir, videoFileName)
                if (!vf.isFile) continue
                val pf = File(dir, previewFileName.ifBlank { videoFileName })
                add(
                    DynamicWallpaperEntry(
                        id = "$packId:$key",
                        packId = packId,
                        entryKey = key,
                        titleKey = null,
                        defaultTitle = eo.optString("defaultTitle", key),
                        cmfCode = eo.optString("cmf", ""),
                        colorFamily = eo.optString("colorFamily").takeIf { it.matches(Regex("[a-f0-9]{32}")) },
                        accentHex = eo.optString("accentHex", "#64748B"),
                        videoFileName = videoFileName,
                        previewFileName = pf.name,
                        videoSource = DynamicWallpaperAssetSource.LocalFile(vf),
                        previewSource = DynamicWallpaperAssetSource.LocalFile(pf),
                        allKeyFrame = eo.optBoolean("allKeyFrame", false),
                        supportFullScreenAod = eo.optBoolean("supportFullScreenAod", true),
                        width = eo.optInt("width", 0),
                        height = eo.optInt("height", 0),
                        fps = eo.optInt("fps", 60),
                        durationMs = eo.optLong("durationMs", 0L),
                        sizeBytes = vf.length(),
                        sha1 = eo.optString("sha1", ""),
                        isBuiltIn = false,
                    ),
                )
            }
        }
        // Empty custom groups are valid and remain visible in the library chip bar so users
        // can create groups first and populate them later.
        return DynamicWallpaperPack(
            id = packId,
            titleKey = null,
            defaultTitle = meta.optString("defaultTitle", packId),
            subtitleKey = null,
            defaultSubtitle = meta.optString("defaultSubtitle", ""),
            sourceDevice = meta.optString("sourceDevice", "Local"),
            isBuiltIn = false,
            isCmfDynamic = meta.optBoolean("isCmfDynamic", false),
            defaultCmfColor = meta.optString("defaultCmfColor", ""),
            supportFullScreenAod = meta.optBoolean("supportFullScreenAod", true),
            entries = entries,
            rootDir = dir,
        )
    }
}

internal class DynamicWallpaperLibrary(
    private val context: Context,
    private val sources: List<DynamicWallpaperPackSource> = listOf(
        BuiltInDynamicWallpaperSource,
        ImportedDynamicWallpaperSource,
    ),
) {
    fun listPacks(): List<DynamicWallpaperPack> = sources.flatMap { it.loadPacks(context) }

    fun listCustomGroups(): List<DynamicWallpaperPack> = ImportedDynamicWallpaperSource.loadPacks(context)

    fun findPack(packId: String): DynamicWallpaperPack? = listPacks().firstOrNull { it.id == packId }

    fun findEntry(entryId: String): DynamicWallpaperEntry? =
        listPacks().asSequence().flatMap { it.entries.asSequence() }.firstOrNull { it.id == entryId }

    fun decodeThumbnail(entry: DynamicWallpaperEntry, maxSide: Int = 540): Bitmap? {
        return runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            openSource(entry.previewSource)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            var sample = 1
            while (bounds.outWidth / sample > maxSide * 2 || bounds.outHeight / sample > maxSide * 2) {
                sample *= 2
            }
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            openSource(entry.previewSource)?.use { BitmapFactory.decodeStream(it, null, opts) }
        }.getOrNull()
    }

    fun probeVideoUri(uri: Uri): DynamicWallpaperVideoProbe {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(context, uri)
            val width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            val height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            val rotation = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            val frameCount = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT)?.toIntOrNull() ?: 0
            val captureFps = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_CAPTURE_FRAMERATE)?.toFloatOrNull()
            val fps = when {
                captureFps != null && captureFps > 1f -> captureFps.toInt()
                frameCount > 0 && durationMs > 0 -> ((frameCount * 1000f) / durationMs).toInt().coerceIn(1, 240)
                else -> 60
            }
            val rawFrame = retriever.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            val sizeBytes = runCatching {
                context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length }.takeIf { (it ?: -1L) > 0L } ?: 0L
            }.getOrDefault(0L)
            val finalW = if (rotation == 90 || rotation == 270) height else width
            val finalH = if (rotation == 90 || rotation == 270) width else height
            DynamicWallpaperVideoProbe(finalW, finalH, fps, durationMs, sizeBytes, rawFrame)
        } finally {
            runCatching { retriever.release() }
        }
    }

    /** Creates a new custom wallpaper group (persisted even while empty). */
    fun createCustomGroup(
        title: String,
        subtitle: String = "",
        supportFullScreenAod: Boolean = true,
    ): DynamicWallpaperPack {
        val cleanTitle = title.trim().take(48)
        require(cleanTitle.isNotEmpty()) { "group name cannot be empty" }
        val existingNames = listCustomGroups().map { it.defaultTitle.trim().lowercase(Locale.ROOT) }.toSet()
        require(cleanTitle.lowercase(Locale.ROOT) !in existingNames) { "group name already exists" }
        val packId = "grp_${sanitizeId(cleanTitle).ifBlank { "custom" }}_${System.currentTimeMillis() % 100000}"
        val dir = File(ImportedDynamicWallpaperSource.importedRootDir(context), packId).apply { mkdirs() }
        writePackMetadata(
            packDir = dir,
            packId = packId,
            title = cleanTitle,
            subtitle = subtitle.trim().ifBlank { tr("dyn_wp_source_local", "自定义动态壁纸分组") },
            sourceDevice = "Local",
            isCmfDynamic = false,
            defaultCmfColor = "",
            supportFullScreenAod = supportFullScreenAod,
            entries = emptyList(),
            createdAt = System.currentTimeMillis(),
        )
        return ImportedDynamicWallpaperSource.loadPackFromDir(dir) ?: error("failed to create group")
    }

    fun renameCustomGroup(packId: String, newTitle: String): DynamicWallpaperPack? {
        val pack = listCustomGroups().firstOrNull { it.id == packId } ?: return null
        val dir = pack.rootDir ?: return null
        val clean = newTitle.trim().take(48)
        require(clean.isNotEmpty()) { "group name cannot be empty" }
        writePackMetadata(
            packDir = dir,
            packId = pack.id,
            title = clean,
            subtitle = pack.defaultSubtitle,
            sourceDevice = pack.sourceDevice,
            isCmfDynamic = pack.isCmfDynamic,
            defaultCmfColor = pack.defaultCmfColor,
            supportFullScreenAod = pack.supportFullScreenAod,
            entries = pack.entries,
        )
        return ImportedDynamicWallpaperSource.loadPackFromDir(dir)
    }

    fun updateCustomGroupAodSupport(packId: String, supportFullScreenAod: Boolean): DynamicWallpaperPack? {
        val pack = listCustomGroups().firstOrNull { it.id == packId } ?: return null
        val dir = pack.rootDir ?: return null
        writePackMetadata(
            packDir = dir,
            packId = pack.id,
            title = pack.defaultTitle,
            subtitle = pack.defaultSubtitle,
            sourceDevice = pack.sourceDevice,
            isCmfDynamic = pack.isCmfDynamic,
            defaultCmfColor = pack.defaultCmfColor,
            supportFullScreenAod = supportFullScreenAod,
            entries = pack.entries,
        )
        return ImportedDynamicWallpaperSource.loadPackFromDir(dir)
    }

    fun deleteCustomGroup(packId: String) {
        val pack = listCustomGroups().firstOrNull { it.id == packId } ?: return
        pack.rootDir?.deleteRecursively()
    }

    /**
     * Moves a user-imported wallpaper into another custom group.
     * Built-in Xiaomi 18 Pro Max wallpapers never participate in custom groups.
     */
    fun moveEntryToCustomGroup(entry: DynamicWallpaperEntry, targetPackId: String): DynamicWallpaperEntry {
        require(!entry.isBuiltIn) { "built-in wallpapers do not participate in custom groups" }
        if (entry.packId == targetPackId) return entry
        val srcPack = listCustomGroups().firstOrNull { it.id == entry.packId } ?: error("source group missing")
        val dstPack = listCustomGroups().firstOrNull { it.id == targetPackId } ?: error("target group missing")
        val srcDir = srcPack.rootDir ?: error("source dir missing")
        val dstDir = dstPack.rootDir ?: error("target dir missing")

        val srcVideo = File(srcDir, entry.videoFileName)
        val srcPrev = File(srcDir, entry.previewFileName)
        require(srcVideo.isFile) { "source video missing" }

        val newKey = if (dstPack.entries.any { it.entryKey == entry.entryKey }) {
            "${entry.entryKey}_${System.currentTimeMillis() % 10000}"
        } else entry.entryKey
        val newVideoName = "$newKey.${srcVideo.extension.ifBlank { "mp4" }}"
        val newPrevName = "$newKey.${srcPrev.extension.ifBlank { "jpg" }}"
        val dstVideo = File(dstDir, newVideoName)
        val dstPrev = File(dstDir, newPrevName)

        srcVideo.copyTo(dstVideo, overwrite = true)
        if (srcPrev.isFile) srcPrev.copyTo(dstPrev, overwrite = true)
        srcVideo.delete()
        if (srcPrev.isFile && srcPrev != srcVideo) srcPrev.delete()

        val moved = entry.copy(
            id = "${dstPack.id}:$newKey",
            packId = dstPack.id,
            entryKey = newKey,
            videoFileName = newVideoName,
            previewFileName = newPrevName,
            videoSource = DynamicWallpaperAssetSource.LocalFile(dstVideo),
            previewSource = DynamicWallpaperAssetSource.LocalFile(dstPrev),
        )
        writePackMetadata(
            packDir = srcDir,
            packId = srcPack.id,
            title = srcPack.defaultTitle,
            subtitle = srcPack.defaultSubtitle,
            sourceDevice = srcPack.sourceDevice,
            isCmfDynamic = srcPack.isCmfDynamic,
            defaultCmfColor = srcPack.defaultCmfColor,
            supportFullScreenAod = srcPack.supportFullScreenAod,
            entries = srcPack.entries.filterNot { it.id == entry.id },
        )
        writePackMetadata(
            packDir = dstDir,
            packId = dstPack.id,
            title = dstPack.defaultTitle,
            subtitle = dstPack.defaultSubtitle,
            sourceDevice = dstPack.sourceDevice,
            isCmfDynamic = dstPack.isCmfDynamic,
            defaultCmfColor = dstPack.defaultCmfColor,
            supportFullScreenAod = dstPack.supportFullScreenAod,
            entries = dstPack.entries + moved,
        )
        return moved
    }

    /**
     * Imports a single local video (.mp4/.mov/.mkv) into the chosen custom group (or creates
     * a custom group if none exists / a new group title is given).
     */
    fun importVideoFile(
        videoUri: Uri,
        title: String,
        targetPackId: String? = null,
        fallbackGroupTitle: String = "",
        customCoverUri: Uri? = null,
        allKeyFrame: Boolean = false,
        supportFullScreenAod: Boolean = true,
    ): DynamicWallpaperEntry {
        val targetPack = targetPackId?.let { id -> listCustomGroups().firstOrNull { it.id == id } }
            ?: run {
                val desiredName = fallbackGroupTitle.trim().ifBlank { tr("dyn_wp_group_imported", "我的导入") }
                listCustomGroups().firstOrNull { it.defaultTitle.equals(desiredName, ignoreCase = true) }
                    ?: createCustomGroup(desiredName, supportFullScreenAod = supportFullScreenAod)
            }
        val packDir = targetPack.rootDir ?: error("target group directory missing")
        val packId = targetPack.id
        val entryKey = "v_${System.currentTimeMillis()}"
        val videoFileName = "$entryKey.mp4"
        val previewFileName = "$entryKey.jpg"
        val videoFile = File(packDir, videoFileName)
        val previewFile = File(packDir, previewFileName)

        context.contentResolver.openInputStream(videoUri)?.use { input ->
            FileOutputStream(videoFile).use { output -> input.copyTo(output) }
        } ?: error("unable to open video")
        require(videoFile.length() > 1024L) { "video file is empty" }

        val probe = probeVideoFile(videoFile)
        val coverBitmap = customCoverUri?.let { uri ->
            runCatching {
                context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) }
            }.getOrNull()
        } ?: probe.previewBitmap
        if (coverBitmap != null) {
            FileOutputStream(previewFile).use { out ->
                coverBitmap.compress(Bitmap.CompressFormat.JPEG, 90, out)
            }
        } else {
            val fallback = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
            FileOutputStream(previewFile).use { out -> fallback.compress(Bitmap.CompressFormat.JPEG, 85, out) }
            fallback.recycle()
        }

        val accentHex = extractAccentHex(previewFile)
        val sha1 = computeSha1(videoFile)
        val cleanTitle = title.trim().ifBlank {
            appearanceAssetDisplayName(context, videoUri).substringBeforeLast('.').ifBlank { entryKey }
        }

        val newEntry = DynamicWallpaperEntry(
            id = "$packId:$entryKey",
            packId = packId,
            entryKey = entryKey,
            titleKey = null,
            defaultTitle = cleanTitle,
            cmfCode = "",
            accentHex = accentHex,
            videoFileName = videoFileName,
            previewFileName = previewFileName,
            videoSource = DynamicWallpaperAssetSource.LocalFile(videoFile),
            previewSource = DynamicWallpaperAssetSource.LocalFile(previewFile),
            allKeyFrame = allKeyFrame,
            supportFullScreenAod = supportFullScreenAod,
            width = probe.width,
            height = probe.height,
            fps = probe.fps,
            durationMs = probe.durationMs,
            sizeBytes = videoFile.length(),
            sha1 = sha1,
            isBuiltIn = false,
        )
        writePackMetadata(
            packDir = packDir,
            packId = packId,
            title = targetPack.defaultTitle,
            subtitle = targetPack.defaultSubtitle,
            sourceDevice = targetPack.sourceDevice,
            isCmfDynamic = targetPack.isCmfDynamic,
            defaultCmfColor = targetPack.defaultCmfColor,
            supportFullScreenAod = targetPack.supportFullScreenAod,
            entries = targetPack.entries + newEntry,
        )
        return newEntry
    }

    fun cloudPackIdFor(categoryId: String): String =
        "cloud_${sanitizeId(categoryId).ifBlank { "pack" }}"

    fun isCloudEntryInstalled(categoryId: String, itemKey: String, sha1: String): Boolean {
        val expectedPackId = cloudPackIdFor(categoryId)
        val cleanKey = sanitizeId(itemKey).ifBlank { itemKey }
        val normalizedSha1 = sha1.trim().lowercase(Locale.ROOT)
        return listPacks().any { pack ->
            pack.entries.any { entry ->
                (pack.id == expectedPackId && entry.entryKey == cleanKey) ||
                    (normalizedSha1.isNotEmpty() && entry.sha1.equals(normalizedSha1, ignoreCase = true))
            }
        }
    }

    /**
     * Downloads a single dynamic wallpaper item from the cloud repository into a persistent group
     * matching its cloud category (creating the group on first download, appending cleanly on
     * subsequent downloads).
     */
    fun installCloudEntry(
        category: CloudDynamicWallpaperCategory,
        item: CloudDynamicWallpaperItem,
        mirror: DynamicWallpaperCloudMirror,
        langTag: String,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit = { _, _ -> },
    ): DynamicWallpaperEntry {
        val packId = cloudPackIdFor(category.id)
        val existingPack = listCustomGroups().firstOrNull { it.id == packId }
        val packDir = existingPack?.rootDir
            ?: File(ImportedDynamicWallpaperSource.importedRootDir(context), packId).apply { mkdirs() }

        val videoFileName = File(item.videoPath).name.ifBlank { "${sanitizeId(item.key)}.mp4" }
        val previewFileName = File(item.previewPath).name.ifBlank { "${sanitizeId(item.key)}.jpg" }
        val dstVideo = File(packDir, videoFileName)
        val dstPrev = File(packDir, previewFileName)

        DynamicWallpaperCloudClient.downloadToFile(
            mirror = mirror,
            relativePath = item.videoPath,
            destFile = dstVideo,
            expectedSha1 = item.sha1,
            onProgress = onProgress,
        )
        runCatching {
            DynamicWallpaperCloudClient.downloadToFile(
                mirror = mirror,
                relativePath = item.previewPath,
                destFile = dstPrev,
                expectedSha1 = "",
                connectTimeoutMs = 12_000,
                readTimeoutMs = 20_000,
            )
        }

        if (item.isInteractive) require(PersonaBundle.recognizes(dstVideo)) { tr("dyn_wp_interactive_failed", "无法加载交互壁纸") }
        val probe = probeVideoFile(dstVideo)
        if (!dstPrev.isFile || dstPrev.length() < 64L) {
            if (probe.previewBitmap != null) {
                FileOutputStream(dstPrev).use { out ->
                    probe.previewBitmap.compress(Bitmap.CompressFormat.JPEG, 90, out)
                }
            } else {
                val fallback = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
                FileOutputStream(dstPrev).use { out -> fallback.compress(Bitmap.CompressFormat.JPEG, 85, out) }
                fallback.recycle()
            }
        }

        val cleanKey = sanitizeId(item.key).ifBlank { dstVideo.nameWithoutExtension }
        val entry = DynamicWallpaperEntry(
            id = "$packId:$cleanKey",
            packId = packId,
            entryKey = cleanKey,
            titleKey = null,
            defaultTitle = item.localizedTitle(langTag),
            cmfCode = item.cmf,
            accentHex = item.accentHex.takeIf { it.startsWith("#") } ?: extractAccentHex(dstPrev),
            videoFileName = dstVideo.name,
            previewFileName = dstPrev.name,
            videoSource = DynamicWallpaperAssetSource.LocalFile(dstVideo),
            previewSource = DynamicWallpaperAssetSource.LocalFile(dstPrev),
            allKeyFrame = item.allKeyFrame,
            supportFullScreenAod = item.supportFullScreenAod,
            width = if (item.width > 0) item.width else probe.width,
            height = if (item.height > 0) item.height else probe.height,
            fps = if (item.fps > 0) item.fps else probe.fps,
            durationMs = if (item.durationMs > 0L) item.durationMs else probe.durationMs,
            sizeBytes = dstVideo.length(),
            sha1 = item.sha1.ifBlank { computeSha1(dstVideo) },
            isBuiltIn = false,
        )

        val mergedEntries = (existingPack?.entries.orEmpty().filterNot { it.entryKey == cleanKey }) + entry
        writePackMetadata(
            packDir = packDir,
            packId = packId,
            title = existingPack?.defaultTitle ?: category.localizedTitle(langTag),
            subtitle = existingPack?.defaultSubtitle?.ifBlank { category.localizedSubtitle(langTag) }
                ?: category.localizedSubtitle(langTag),
            sourceDevice = category.sourceDevice.ifBlank { "Cloud" },
            isCmfDynamic = category.isCmfDynamic,
            defaultCmfColor = category.defaultCmfColor,
            supportFullScreenAod = existingPack?.supportFullScreenAod ?: category.supportFullScreenAod,
            entries = mergedEntries,
        )
        return entry
    }

    fun importTendies(uri: Uri, progress: (Int, Int, Int) -> Unit): DynamicWallpaperPack {
        val title = appearanceAssetDisplayName(context, uri).substringBeforeLast('.').take(60)
            .ifBlank { tr("dyn_wp_interactive_title", "交互壁纸") }
        val key = java.util.UUID.randomUUID().toString().replace("-", "")
        val packId = "imp_$key"
        val work = File(context.cacheDir, "tendies_$key")
        val output = File(work, packId)
        check(output.mkdirs())
        try {
            val input = File(work, "source.tendies")
            checkNotNull(context.contentResolver.openInputStream(uri)).use { src ->
                input.outputStream().use { dst ->
                    val buffer = ByteArray(65536)
                    var size = 0L
                    while (true) {
                        val n = src.read(buffer)
                        if (n < 0) break
                        size += n
                        require(size <= 256L * 1024 * 1024)
                        dst.write(buffer, 0, n)
                    }
                }
            }
            val dark = context.resources.configuration.isNightModeActive
            val entries = TendiesArchive(input).use { archive ->
                val variants = archive.variants()
                val sharedName = variants.map { it.name }.reduce { a, b -> a.commonPrefixWith(b) }
                    .substringBeforeLast(' ', "")
                variants.mapIndexed { index, variant ->
                    progress(index+1, variants.size, 0)
                    val stem = "scene_$index"
                    val video = File(output, "$stem.mp4")
                    val cover = File(output, "$stem.jpg")
                    val id = TendiesConverter.convert(context, archive, variant, dark, work, video, cover, embedSource = input, variantIndex = index) { current, total ->
                        progress(index+1, variants.size, current * 100 / total)
                    }
                    val color = variant.name.removePrefix(sharedName).trim().ifBlank { (index+1).toString() }
                    DynamicWallpaperEntry(
                        id = "$packId:$stem", packId = packId, entryKey = stem, titleKey = null,
                        defaultTitle = if (variants.size == 1) title else color,
                        cmfCode = "", colorFamily = if (variants.size == 1) null else key,
                        accentHex = extractAccentHex(cover), videoFileName = video.name, previewFileName = cover.name,
                        videoSource = DynamicWallpaperAssetSource.LocalFile(video),
                        previewSource = DynamicWallpaperAssetSource.LocalFile(cover),
                        allKeyFrame = true, supportFullScreenAod = true, width = TendiesConverter.WIDTH,
                        height = TendiesConverter.HEIGHT, fps = if (id.first() in "bp") 16 else 4,
                        durationMs = if (id.startsWith("b")) 3000L else 1000L,
                        sizeBytes = video.length(), sha1 = computeSha1(video), isBuiltIn = false,
                    )
                }
            }
            writePackMetadata(output, packId, title, tr("dyn_wp_interactive_title", "交互壁纸"),
                "Tendies", false, "", true, entries)
            val root = ImportedDynamicWallpaperSource.importedRootDir(context)
            root.mkdirs()
            val destination = File(root, packId)
            check(output.renameTo(destination))
            return checkNotNull(ImportedDynamicWallpaperSource.loadPackFromDir(destination))
        } finally { work.deleteRecursively() }
    }

    /**
     * Imports a dynamic wallpaper pack archive (.zip) as one or more custom groups.
     */
    fun importPackZip(zipUri: Uri): List<DynamicWallpaperPack> {
        val tempRoot = File(context.cacheDir, "dyn_wp_zip_import_${System.currentTimeMillis()}").apply { mkdirs() }
        try {
            context.contentResolver.openInputStream(zipUri)?.use { input ->
                ZipInputStream(input.buffered()).use { zis ->
                    while (true) {
                        val ze = zis.nextEntry ?: break
                        val name = ze.name.replace('\\', '/')
                        if (ze.isDirectory) continue
                        require(name.isNotEmpty() && !name.startsWith('/') && !name.contains("../") && !name.contains("..\\")) {
                            "invalid archive entry path"
                        }
                        val outFile = File(tempRoot, name)
                        require(outFile.canonicalPath.startsWith(tempRoot.canonicalPath + File.separator)) {
                            "invalid archive entry path"
                        }
                        outFile.parentFile?.mkdirs()
                        FileOutputStream(outFile).use { out -> zis.copyTo(out) }
                    }
                }
            } ?: error("unable to open zip archive")

            val configDirs = mutableListOf<File>()
            tempRoot.walkTopDown().maxDepth(4).forEach { file ->
                if (file.isFile && (file.name == WALLPAPER_CONFIG_FILE || file.name == PACK_META_FILE)) {
                    file.parentFile?.let { parent ->
                        if (parent !in configDirs) configDirs.add(parent)
                    }
                }
            }

            val importedPacks = mutableListOf<DynamicWallpaperPack>()
            val zipLabel = appearanceAssetDisplayName(context, zipUri).substringBeforeLast('.').ifBlank { "ImportedPack" }

            if (configDirs.isNotEmpty()) {
                for (cfgDir in configDirs) {
                    val pack = ingestPackDirectory(cfgDir, fallbackTitle = cfgDir.name.takeUnless { it == tempRoot.name } ?: zipLabel)
                    if (pack != null) importedPacks.add(pack)
                }
            } else {
                val mp4s = tempRoot.walkTopDown().filter {
                    it.isFile && it.extension.lowercase(Locale.ROOT) in setOf("mp4", "mov", "mkv")
                }.sortedBy { it.name }.toList()
                if (mp4s.isNotEmpty()) {
                    val pack = ingestRawVideoList(mp4s, tempRoot, zipLabel)
                    if (pack != null) importedPacks.add(pack)
                }
            }

            require(importedPacks.isNotEmpty()) { "no valid dynamic wallpapers found in archive" }
            return importedPacks
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    private fun ingestPackDirectory(srcDir: File, fallbackTitle: String): DynamicWallpaperPack? {
        val metaJson = File(srcDir, PACK_META_FILE).takeIf { it.isFile }?.let {
            runCatching { JSONObject(it.readText(Charsets.UTF_8)) }.getOrNull()
        }
        val wpCfgJson = File(srcDir, WALLPAPER_CONFIG_FILE).takeIf { it.isFile }?.let {
            runCatching { JSONObject(it.readText(Charsets.UTF_8)) }.getOrNull()
        }
        val rawTitle = metaJson?.optString("defaultTitle")?.takeIf { it.isNotBlank() }
            ?: wpCfgJson?.optString("title")?.takeIf { it.isNotBlank() }
            ?: fallbackTitle
        val sourceDevice = metaJson?.optString("sourceDevice")?.takeIf { it.isNotBlank() } ?: "ZIP Import"
        val isCmf = metaJson?.optBoolean("isCmfDynamic", false)
            ?: wpCfgJson?.optString("defaultCmfColor").orEmpty().isNotBlank()
        val defaultCmf = metaJson?.optString("defaultCmfColor").orEmpty()
            .ifBlank { wpCfgJson?.optString("defaultCmfColor").orEmpty() }
        val supportAod = metaJson?.optBoolean("supportFullScreenAod", true)
            ?: wpCfgJson?.optBoolean("isSupportFullScreenAod", true) ?: true

        val packId = "imp_${sanitizeId(rawTitle).ifBlank { "pack" }}_${System.currentTimeMillis() % 100000}"
        val dstDir = File(ImportedDynamicWallpaperSource.importedRootDir(context), packId).apply { mkdirs() }
        val allFilesByName = srcDir.listFiles()?.filter { it.isFile }?.associateBy { it.name }.orEmpty()

        val entries = mutableListOf<DynamicWallpaperEntry>()
        val itemsArr = metaJson?.optJSONArray("entries") ?: wpCfgJson?.optJSONArray("wallpapers") ?: JSONArray()
        for (i in 0 until itemsArr.length()) {
            val item = itemsArr.optJSONObject(i) ?: continue
            val rawVideo = item.optString("videoFile").ifBlank { item.optString("videoPath") }
            if (rawVideo.isBlank()) continue
            val videoBase = File(rawVideo.replace('\\', '/')).name
            val srcVideo = File(srcDir, rawVideo.removePrefix("./")).takeIf { it.isFile }
                ?: allFilesByName[videoBase]
                ?: continue
            val dstVideo = File(dstDir, srcVideo.name)
            srcVideo.copyTo(dstVideo, overwrite = true)

            val rawPrev = item.optString("previewFile")
                .ifBlank { item.optString("previewPath") }
                .ifBlank { item.optString("thumbPath") }
                .ifBlank { item.optString("originPath") }
            val prevBase = File(rawPrev.replace('\\', '/')).name
            val srcPrev = rawPrev.takeIf { it.isNotBlank() }?.let {
                File(srcDir, it.removePrefix("./")).takeIf { f -> f.isFile } ?: allFilesByName[prevBase]
            } ?: allFilesByName[srcVideo.nameWithoutExtension + ".jpg"]
                ?: allFilesByName[srcVideo.nameWithoutExtension + ".png"]

            val dstPrev = File(dstDir, srcPrev?.name ?: "${srcVideo.nameWithoutExtension}.jpg")
            val probe = probeVideoFile(dstVideo)
            if (srcPrev != null && srcPrev.isFile) {
                srcPrev.copyTo(dstPrev, overwrite = true)
            } else if (probe.previewBitmap != null) {
                FileOutputStream(dstPrev).use { out -> probe.previewBitmap.compress(Bitmap.CompressFormat.JPEG, 90, out) }
            } else {
                val fallback = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
                FileOutputStream(dstPrev).use { out -> fallback.compress(Bitmap.CompressFormat.JPEG, 85, out) }
                fallback.recycle()
            }

            val cmf = item.optString("cmf", "")
            val key = sanitizeId(item.optString("key").ifBlank { cmf.lowercase(Locale.ROOT) }.ifBlank { srcVideo.nameWithoutExtension })
                .ifBlank { "w$i" }
            val entryTitle = item.optString("defaultTitle").takeIf { it.isNotBlank() }
                ?: cmf.takeIf { it.isNotBlank() }?.let { "$rawTitle · $it" }
                ?: srcVideo.nameWithoutExtension
            val allKeyFrame = if (item.has("allKeyFrame")) {
                when (val v = item.opt("allKeyFrame")) {
                    is Boolean -> v
                    is Number -> v.toInt() == 1
                    else -> false
                }
            } else false

            entries.add(
                DynamicWallpaperEntry(
                    id = "$packId:$key",
                    packId = packId,
                    entryKey = key,
                    titleKey = null,
                    defaultTitle = entryTitle,
                    cmfCode = cmf,
                    colorFamily = item.optString("colorFamily").takeIf { it.matches(Regex("[a-f0-9]{32}")) },
                    accentHex = item.optString("accentHex").takeIf { it.startsWith("#") } ?: extractAccentHex(dstPrev),
                    videoFileName = dstVideo.name,
                    previewFileName = dstPrev.name,
                    videoSource = DynamicWallpaperAssetSource.LocalFile(dstVideo),
                    previewSource = DynamicWallpaperAssetSource.LocalFile(dstPrev),
                    allKeyFrame = allKeyFrame,
                    supportFullScreenAod = item.optBoolean("supportFullScreenAod", supportAod),
                    width = probe.width,
                    height = probe.height,
                    fps = probe.fps,
                    durationMs = probe.durationMs,
                    sizeBytes = dstVideo.length(),
                    sha1 = item.optString("sha1").ifBlank { computeSha1(dstVideo) },
                    isBuiltIn = false,
                ),
            )
        }
        if (entries.isEmpty()) {
            dstDir.deleteRecursively()
            return null
        }
        writePackMetadata(
            packDir = dstDir,
            packId = packId,
            title = rawTitle,
            subtitle = "$sourceDevice · ${entries.size}",
            sourceDevice = sourceDevice,
            isCmfDynamic = isCmf,
            defaultCmfColor = defaultCmf,
            supportFullScreenAod = supportAod,
            entries = entries,
            createdAt = System.currentTimeMillis(),
        )
        return ImportedDynamicWallpaperSource.loadPackFromDir(dstDir)
    }

    private fun ingestRawVideoList(videos: List<File>, tempRoot: File, title: String): DynamicWallpaperPack? {
        val packId = "imp_${sanitizeId(title).ifBlank { "pack" }}_${System.currentTimeMillis() % 100000}"
        val dstDir = File(ImportedDynamicWallpaperSource.importedRootDir(context), packId).apply { mkdirs() }
        val entries = mutableListOf<DynamicWallpaperEntry>()
        videos.forEachIndexed { idx, srcVideo ->
            val dstVideo = File(dstDir, srcVideo.name)
            srcVideo.copyTo(dstVideo, overwrite = true)
            val siblingPrev = File(srcVideo.parentFile ?: tempRoot, "${srcVideo.nameWithoutExtension}.jpg")
                .takeIf { it.isFile }
                ?: File(srcVideo.parentFile ?: tempRoot, "${srcVideo.nameWithoutExtension}.png").takeIf { it.isFile }
            val dstPrev = File(dstDir, siblingPrev?.name ?: "${srcVideo.nameWithoutExtension}.jpg")
            val probe = probeVideoFile(dstVideo)
            if (siblingPrev != null) {
                siblingPrev.copyTo(dstPrev, overwrite = true)
            } else if (probe.previewBitmap != null) {
                FileOutputStream(dstPrev).use { out -> probe.previewBitmap.compress(Bitmap.CompressFormat.JPEG, 90, out) }
            } else {
                val fallback = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
                FileOutputStream(dstPrev).use { out -> fallback.compress(Bitmap.CompressFormat.JPEG, 85, out) }
                fallback.recycle()
            }
            val key = sanitizeId(srcVideo.nameWithoutExtension).ifBlank { "v$idx" }
            entries.add(
                DynamicWallpaperEntry(
                    id = "$packId:$key",
                    packId = packId,
                    entryKey = key,
                    titleKey = null,
                    defaultTitle = srcVideo.nameWithoutExtension,
                    cmfCode = "",
                    accentHex = extractAccentHex(dstPrev),
                    videoFileName = dstVideo.name,
                    previewFileName = dstPrev.name,
                    videoSource = DynamicWallpaperAssetSource.LocalFile(dstVideo),
                    previewSource = DynamicWallpaperAssetSource.LocalFile(dstPrev),
                    allKeyFrame = false,
                    supportFullScreenAod = true,
                    width = probe.width,
                    height = probe.height,
                    fps = probe.fps,
                    durationMs = probe.durationMs,
                    sizeBytes = dstVideo.length(),
                    sha1 = computeSha1(dstVideo),
                    isBuiltIn = false,
                ),
            )
        }
        if (entries.isEmpty()) {
            dstDir.deleteRecursively()
            return null
        }
        writePackMetadata(
            packDir = dstDir,
            packId = packId,
            title = title,
            subtitle = tr("dyn_wp_source_zip", "导入壁纸包"),
            sourceDevice = "ZIP Import",
            isCmfDynamic = false,
            defaultCmfColor = "",
            supportFullScreenAod = true,
            entries = entries,
            createdAt = System.currentTimeMillis(),
        )
        return ImportedDynamicWallpaperSource.loadPackFromDir(dstDir)
    }

    fun renameEntry(entry: DynamicWallpaperEntry, newTitle: String) {
        if (entry.isBuiltIn) return
        val pack = listCustomGroups().firstOrNull { it.id == entry.packId } ?: return
        val dir = pack.rootDir ?: return
        val clean = newTitle.trim().take(64).ifBlank { return }
        val updated = pack.entries.map { if (it.id == entry.id) it.copy(defaultTitle = clean) else it }
        writePackMetadata(dir, pack.id, pack.defaultTitle, pack.defaultSubtitle, pack.sourceDevice, pack.isCmfDynamic, pack.defaultCmfColor, pack.supportFullScreenAod, updated)
    }

    fun toggleEntryAllKeyFrame(entry: DynamicWallpaperEntry, allKeyFrame: Boolean) {
        if (entry.isBuiltIn) return
        val pack = listCustomGroups().firstOrNull { it.id == entry.packId } ?: return
        val dir = pack.rootDir ?: return
        val updated = pack.entries.map { if (it.id == entry.id) it.copy(allKeyFrame = allKeyFrame) else it }
        writePackMetadata(dir, pack.id, pack.defaultTitle, pack.defaultSubtitle, pack.sourceDevice, pack.isCmfDynamic, pack.defaultCmfColor, pack.supportFullScreenAod, updated)
    }

    fun deleteEntry(entry: DynamicWallpaperEntry) {
        if (entry.isBuiltIn) return
        val pack = listCustomGroups().firstOrNull { it.id == entry.packId } ?: return
        val dir = pack.rootDir ?: return
        File(dir, entry.videoFileName).delete()
        File(dir, entry.previewFileName).delete()
        val remaining = pack.entries.filterNot { it.id == entry.id }
        // Keep the custom group intact even if it becomes empty so the user's group tab stays.
        writePackMetadata(dir, pack.id, pack.defaultTitle, pack.defaultSubtitle, pack.sourceDevice, pack.isCmfDynamic, pack.defaultCmfColor, pack.supportFullScreenAod, remaining)
    }

    fun exportPackToUri(pack: DynamicWallpaperPack, destUri: Uri) {
        context.contentResolver.openOutputStream(destUri)?.use { out ->
            ZipOutputStream(out.buffered()).use { zos ->
                val cfgEntries = JSONArray()
                val metaEntries = JSONArray()
                for (entry in pack.entries) {
                    zos.putNextEntry(ZipEntry("${pack.id}/${entry.videoFileName}"))
                    openSource(entry.videoSource)?.use { it.copyTo(zos) }
                    zos.closeEntry()

                    zos.putNextEntry(ZipEntry("${pack.id}/${entry.previewFileName}"))
                    openSource(entry.previewSource)?.use { it.copyTo(zos) }
                    zos.closeEntry()

                    cfgEntries.put(
                        JSONObject()
                            .put("thumbPath", "./${entry.previewFileName}")
                            .put("previewPath", "./${entry.previewFileName}")
                            .put("originPath", "./${entry.previewFileName}")
                            .put("videoPath", "./${entry.videoFileName}")
                            .put("sha1", entry.sha1)
                            .apply { if (entry.isInteractive) put("interactiveType", entry.interactiveType) }
                            .put("videoType", 0)
                            .put("mattingMode", 0)
                            .put("allKeyFrame", if (entry.allKeyFrame) 1 else 0)
                            .put("type", "videowallpaper")
                            .apply { if (entry.cmfCode.isNotBlank()) put("cmf", entry.cmfCode) },
                    )
                    metaEntries.put(entryToMetaJson(entry))
                }
                val wpCfg = JSONObject()
                    .put("title", pack.displayTitle())
                    .put("cardType", 1)
                    .put("count", pack.entries.size)
                    .put("slideCount", pack.entries.size)
                    .put("randomOrder", false)
                    .put("isSupportFullScreenAod", pack.supportFullScreenAod)
                    .put("wallpapers", cfgEntries)
                    .apply { if (pack.defaultCmfColor.isNotBlank()) put("defaultCmfColor", pack.defaultCmfColor) }
                zos.putNextEntry(ZipEntry("${pack.id}/$WALLPAPER_CONFIG_FILE"))
                zos.write(wpCfg.toString(2).toByteArray(Charsets.UTF_8))
                zos.closeEntry()

                val packMeta = JSONObject()
                    .put("id", pack.id)
                    .put("defaultTitle", pack.displayTitle())
                    .put("defaultSubtitle", pack.displaySubtitle())
                    .put("sourceDevice", pack.sourceDevice)
                    .put("isCmfDynamic", pack.isCmfDynamic)
                    .put("defaultCmfColor", pack.defaultCmfColor)
                    .put("supportFullScreenAod", pack.supportFullScreenAod)
                    .put("entries", metaEntries)
                zos.putNextEntry(ZipEntry("${pack.id}/$PACK_META_FILE"))
                zos.write(packMeta.toString(2).toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }
        } ?: error("unable to write export archive")
    }

    /**
     * Automatically syncs all enabled built-in packs and custom groups (preserving exact group
     * names & ordering in ThemeManager) into ThemeManager and MiWallpaper sandboxes, and updates
     * settings store paths. Uses a fingerprint marker to skip redundant copies when unchanged.
     */
    fun syncToSandbox(
        store: DynamicWallpaperPortSettingsStore,
        service: XposedService?,
        force: Boolean = false,
    ): DynamicWallpaperStageResult {
        val current = store.settings
        if (service != null) InteractiveWallpaperRemote.publish(context, service, force)
        val stage = stageAllPacks(current, force = force, includeInteractive = service != null)
        if (current.stagedThemeRoot != stage.themeRoot ||
            current.stagedCmfConfigPath != stage.cmfConfigPath ||
            current.stagedMiRoot != stage.miRoot
        ) {
            store.update(service) {
                it.copy(
                    stagedThemeRoot = stage.themeRoot,
                    stagedCmfConfigPath = stage.cmfConfigPath,
                    stagedMiRoot = stage.miRoot,
                )
            }
        }
        return stage
    }

    private fun stageAllPacks(settings: DynamicWallpaperPortSettings, force: Boolean, includeInteractive: Boolean): DynamicWallpaperStageResult {
        val enabledGroups = listPacks()
            .filter { settings.isPackImportEnabled(it.id) }
            .mapNotNull { pack ->
                val enabledEntries = pack.entries.filter { settings.isEntryImportEnabled(pack.id, it.id) }
                if (enabledEntries.isEmpty()) null else pack to enabledEntries
            }

        // The native lock screen editor consumes interactive bundles through LSPosed.
        // Staging them as stock videos would expose a second, non-interactive copy.
        val activeGroups = enabledGroups.mapNotNull { (pack, entries) ->
            entries.filterNot { it.isInteractive }.takeIf { it.isNotEmpty() }?.let { pack to it }
        }
        val syncedGroups = if (includeInteractive) enabledGroups else activeGroups
        val themeData = resolveDynWpExternalFilesDir("com.android.thememanager")
        val miData = resolveDynWpAppDataDir("com.miui.miwallpaper")
        val themeRoot = "$themeData/MIUI/wallpaper/$DYN_WP_STAGED_SUBDIR"
        val miRoot = "$miData/files/$DYN_WP_STAGED_SUBDIR"
        val cmfConfigPath = "$miRoot/cmf_dynamic_config.json"

        val fpBuilder = StringBuilder("v4:")
            .append("aod=").append(if (settings.fullScreenAodCompat) '1' else '0').append('|')
        val totalEntries = syncedGroups.sumOf { it.second.size }
        activeGroups.forEachIndexed { idx, (pack, entries) ->
            fpBuilder.append(idx).append(':').append(pack.id)
                .append('[').append(pack.displayTitle()).append(']')
                .append(':').append(if (pack.supportFullScreenAod) '1' else '0').append('{')
            for (e in entries) {
                fpBuilder.append(e.id).append(':').append(e.sha1.ifBlank { e.sizeBytes.toString() })
                    .append(':').append(if (e.allKeyFrame) '1' else '0').append(',')
            }
            fpBuilder.append('}')
        }
        val fingerprint = sha1Text(fpBuilder.toString())

        if (!force && isAlreadyStaged(themeRoot, miRoot, fingerprint)) {
            return DynamicWallpaperStageResult(
                themeRoot = themeRoot,
                cmfConfigPath = cmfConfigPath,
                miRoot = miRoot,
                stagedCount = totalEntries,
                stagedGroupCount = syncedGroups.size,
            )
        }

        val stageTmp = File(File(context.filesDir, LIBRARY_ROOT_DIR), STAGE_CACHE_DIR)
        stageTmp.deleteRecursively()
        val themeStage = File(stageTmp, "theme").apply { mkdirs() }
        val miStage = File(stageTmp, "mi").apply { mkdirs() }

        var cmfPair: Pair<String, Pair<DynamicWallpaperPack, List<DynamicWallpaperEntry>>>? = null
        var builtInIndex = 0
        var customIndex = 0

        for ((pack, entries) in activeGroups) {
            // Deterministic directory prefix ensures ThemeManager's alphabetical sort displays
            // built-in Xiaomi 18 Pro Max groups first, followed by custom user groups in order.
            val folderName = if (pack.isBuiltIn) {
                String.format(Locale.US, "%02d_%s", builtInIndex++, pack.id)
            } else {
                String.format(Locale.US, "%02d_%s", 20 + (customIndex++), pack.id)
            }
            if (pack.isCmfDynamic && cmfPair == null) {
                cmfPair = folderName to (pack to entries)
            }
            val themePackDir = File(themeStage, folderName).apply { mkdirs() }
            val miPackDir = File(miStage, folderName).apply { mkdirs() }

            val themeWallpapers = JSONArray()
            val miWallpapers = JSONArray()
            for (entry in entries) {
                copyAssetSource(entry.videoSource, File(themePackDir, entry.videoFileName))
                copyAssetSource(entry.previewSource, File(themePackDir, entry.previewFileName))
                copyAssetSource(entry.videoSource, File(miPackDir, entry.videoFileName))
                copyAssetSource(entry.previewSource, File(miPackDir, entry.previewFileName))

                val themePackAbs = "$themeRoot/$folderName"
                val miPackAbs = "$miRoot/$folderName"
                themeWallpapers.put(
                    buildWallpaperConfigItem(
                        previewAbs = "$themePackAbs/${entry.previewFileName}",
                        videoAbs = "$themePackAbs/${entry.videoFileName}",
                        entry = entry,
                        useVideoAsOrigin = true,
                    ),
                )
                miWallpapers.put(
                    buildWallpaperConfigItem(
                        previewAbs = "$miPackAbs/${entry.previewFileName}",
                        videoAbs = "$miPackAbs/${entry.videoFileName}",
                        entry = entry,
                        useVideoAsOrigin = false,
                    ),
                )
            }

            val groupAod = settings.fullScreenAodCompat && pack.supportFullScreenAod
            val themeCfg = JSONObject()
                .put("title", pack.displayTitle())
                .put("cardType", 1)
                .put("count", entries.size)
                .put("slideCount", entries.size)
                .put("randomOrder", false)
                .put("isSupportFullScreenAod", groupAod)
                .put("wallpapers", themeWallpapers)
                .apply { if (pack.defaultCmfColor.isNotBlank()) put("defaultCmfColor", pack.defaultCmfColor) }
            File(themePackDir, WALLPAPER_CONFIG_FILE).writeText(themeCfg.toString(2), Charsets.UTF_8)

            val miCfg = JSONObject()
                .put("title", pack.displayTitle())
                .put("cardType", 1)
                .put("count", entries.size)
                .put("slideCount", entries.size)
                .put("randomOrder", false)
                .put("isSupportFullScreenAod", groupAod)
                .put("wallpapers", miWallpapers)
                .apply { if (pack.defaultCmfColor.isNotBlank()) put("defaultCmfColor", pack.defaultCmfColor) }
            File(miPackDir, WALLPAPER_CONFIG_FILE).writeText(miCfg.toString(2), Charsets.UTF_8)
        }

        val resolvedCmf = cmfPair ?: activeGroups.firstOrNull()?.let { pair ->
            val fname = if (pair.first.isBuiltIn) "00_${pair.first.id}" else "20_${pair.first.id}"
            fname to pair
        }
        if (resolvedCmf != null) {
            val (folderName, pair) = resolvedCmf
            val (cmfPack, cmfEntries) = pair
            val cmfArr = JSONArray()
            for (entry in cmfEntries) {
                val miPackAbs = "$miRoot/$folderName"
                cmfArr.put(
                    buildWallpaperConfigItem(
                        previewAbs = "$miPackAbs/${entry.previewFileName}",
                        videoAbs = "$miPackAbs/${entry.videoFileName}",
                        entry = entry,
                        useVideoAsOrigin = false,
                    ),
                )
            }
            val cmfRootCfg = JSONObject()
                .put("title", cmfPack.displayTitle())
                .put("cardType", 1)
                .put("count", cmfEntries.size)
                .put("slideCount", cmfEntries.size)
                .put("randomOrder", false)
                .put("isSupportFullScreenAod", settings.fullScreenAodCompat && cmfPack.supportFullScreenAod)
                .put("defaultCmfColor", cmfPack.defaultCmfColor.ifBlank { "DB" })
                .put("wallpapers", cmfArr)
            File(miStage, "cmf_dynamic_config.json").writeText(cmfRootCfg.toString(2), Charsets.UTF_8)
        }

        File(themeStage, STAGE_FINGERPRINT_FILE).writeText(fingerprint, Charsets.UTF_8)
        File(miStage, STAGE_FINGERPRINT_FILE).writeText(fingerprint, Charsets.UTF_8)

        stageDirectoryWithRoot(themeStage, themeRoot, themeData)
        stageDirectoryWithRoot(miStage, miRoot, miData)
        stageTmp.deleteRecursively()

        return DynamicWallpaperStageResult(
            themeRoot = themeRoot,
            cmfConfigPath = cmfConfigPath,
            miRoot = miRoot,
            stagedCount = totalEntries,
            stagedGroupCount = syncedGroups.size,
        )
    }

    private fun openSource(source: DynamicWallpaperAssetSource): InputStream? = when (source) {
        is DynamicWallpaperAssetSource.Asset -> runCatching { context.assets.open(source.assetPath) }.getOrNull()
        is DynamicWallpaperAssetSource.LocalFile -> runCatching { source.file.inputStream() }.getOrNull()
    }

    private fun copyAssetSource(source: DynamicWallpaperAssetSource, target: File) {
        target.parentFile?.mkdirs()
        openSource(source)?.use { input ->
            FileOutputStream(target).use { output -> input.copyTo(output) }
        } ?: error("missing wallpaper asset: $source")
    }

    private fun probeVideoFile(file: File): DynamicWallpaperVideoProbe {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(file.absolutePath)
            val width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            val height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            val rotation = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            val frameCount = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT)?.toIntOrNull() ?: 0
            val captureFps = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_CAPTURE_FRAMERATE)?.toFloatOrNull()
            val fps = when {
                captureFps != null && captureFps > 1f -> captureFps.toInt()
                frameCount > 0 && durationMs > 0 -> ((frameCount * 1000f) / durationMs).toInt().coerceIn(1, 240)
                else -> 60
            }
            val rawFrame = retriever.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            val finalW = if (rotation == 90 || rotation == 270) height else width
            val finalH = if (rotation == 90 || rotation == 270) width else height
            DynamicWallpaperVideoProbe(finalW, finalH, fps, durationMs, file.length(), rawFrame)
        } catch (_: Throwable) {
            DynamicWallpaperVideoProbe(0, 0, 60, 0L, file.length(), null)
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun writePackMetadata(
        packDir: File,
        packId: String,
        title: String,
        subtitle: String,
        sourceDevice: String,
        isCmfDynamic: Boolean,
        defaultCmfColor: String,
        supportFullScreenAod: Boolean,
        entries: List<DynamicWallpaperEntry>,
        createdAt: Long? = null,
    ) {
        val existingCreatedAt = createdAt ?: runCatching {
            val f = File(packDir, PACK_META_FILE)
            if (f.isFile) JSONObject(f.readText(Charsets.UTF_8)).optLong("createdAt", System.currentTimeMillis())
            else System.currentTimeMillis()
        }.getOrDefault(System.currentTimeMillis())

        val metaEntries = JSONArray()
        val cfgEntries = JSONArray()
        for (e in entries) {
            metaEntries.put(entryToMetaJson(e))
            cfgEntries.put(
                JSONObject()
                    .put("thumbPath", "./${e.previewFileName}")
                    .put("previewPath", "./${e.previewFileName}")
                    .put("originPath", "./${e.previewFileName}")
                    .put("videoPath", "./${e.videoFileName}")
                    .put("sha1", e.sha1)
                    .apply { if (e.isInteractive) put("interactiveType", e.interactiveType) }
                    .put("videoType", 0)
                    .put("mattingMode", 0)
                    .put("allKeyFrame", if (e.allKeyFrame) 1 else 0)
                    .put("type", "videowallpaper")
                    .apply { if (e.cmfCode.isNotBlank()) put("cmf", e.cmfCode) },
            )
        }
        val meta = JSONObject()
            .put("id", packId)
            .put("defaultTitle", title)
            .put("defaultSubtitle", subtitle)
            .put("sourceDevice", sourceDevice)
            .put("isCmfDynamic", isCmfDynamic)
            .put("defaultCmfColor", defaultCmfColor)
            .put("supportFullScreenAod", supportFullScreenAod)
            .put("createdAt", existingCreatedAt)
            .put("entries", metaEntries)
        File(packDir, PACK_META_FILE).writeText(meta.toString(2), Charsets.UTF_8)

        val wpCfg = JSONObject()
            .put("title", title)
            .put("cardType", 1)
            .put("count", entries.size)
            .put("slideCount", entries.size)
            .put("randomOrder", false)
            .put("isSupportFullScreenAod", supportFullScreenAod)
            .put("wallpapers", cfgEntries)
        File(packDir, WALLPAPER_CONFIG_FILE).writeText(wpCfg.toString(2), Charsets.UTF_8)
    }

    private fun entryToMetaJson(entry: DynamicWallpaperEntry): JSONObject = JSONObject()
        .put("key", entry.entryKey)
        .put("defaultTitle", entry.defaultTitle)
        .put("cmf", entry.cmfCode)
        .put("colorFamily", entry.colorFamily)
        .put("accentHex", entry.accentHex)
        .put("videoFile", entry.videoFileName)
        .put("previewFile", entry.previewFileName)
        .put("allKeyFrame", entry.allKeyFrame)
        .put("supportFullScreenAod", entry.supportFullScreenAod)
        .put("width", entry.width)
        .put("height", entry.height)
        .put("fps", entry.fps)
        .put("durationMs", entry.durationMs)
        .put("sha1", entry.sha1)
        .apply { if (entry.isInteractive) put("interactiveType", entry.interactiveType) }

    private fun buildWallpaperConfigItem(
        previewAbs: String,
        videoAbs: String,
        entry: DynamicWallpaperEntry,
        useVideoAsOrigin: Boolean,
    ): JSONObject = JSONObject()
        .put("thumbPath", previewAbs)
        .put("previewPath", previewAbs)
        .put("originPath", if (useVideoAsOrigin) videoAbs else previewAbs)
        .put("videoPath", videoAbs)
        .put("isSupportLoop", "true")
        .put("sha1", entry.sha1)
        .put("videoType", 0)
        .put("mattingMode", 0)
        .put("allKeyFrame", if (entry.allKeyFrame) 1 else 0)
        .put("type", "videowallpaper")
        .apply { if (entry.cmfCode.isNotBlank()) put("cmf", entry.cmfCode) }
}

private fun sanitizeId(raw: String): String =
    raw.lowercase(Locale.ROOT)
        .replace(Regex("[^a-z0-9._-]+"), "_")
        .trim('_', '.', '-')
        .take(36)

private fun computeSha1(file: File): String = runCatching {
    val md = MessageDigest.getInstance("SHA-1")
    file.inputStream().use { input ->
        val buf = ByteArray(16 * 1024)
        while (true) {
            val n = input.read(buf)
            if (n <= 0) break
            md.update(buf, 0, n)
        }
    }
    md.digest().joinToString("") { "%02x".format(it) }
}.getOrDefault("")

private fun sha1Text(text: String): String = runCatching {
    MessageDigest.getInstance("SHA-1").digest(text.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }
}.getOrDefault(text.hashCode().toString())

private fun extractAccentHex(imageFile: File): String = runCatching {
    val opts = BitmapFactory.Options().apply { inSampleSize = 16 }
    val bmp = BitmapFactory.decodeFile(imageFile.absolutePath, opts) ?: return "#5C63E5"
    try {
        val pixels = IntArray(bmp.width * bmp.height)
        bmp.getPixels(pixels, 0, bmp.width, 0, 0, bmp.width, bmp.height)
        val sorted = pixels.sortedByDescending { c ->
            ((c shr 16) and 0xFF) + ((c shr 8) and 0xFF) + (c and 0xFF)
        }
        val count = (sorted.size / 4).coerceAtLeast(1)
        var r = 0L; var g = 0L; var b = 0L
        for (i in 0 until count) {
            val c = sorted[i]
            r += (c shr 16) and 0xFF
            g += (c shr 8) and 0xFF
            b += c and 0xFF
        }
        String.format(Locale.US, "#%02X%02X%02X", (r / count).toInt(), (g / count).toInt(), (b / count).toInt())
    } finally {
        bmp.recycle()
    }
}.getOrDefault("#5C63E5")

private fun shellQuote(value: String): String = "'" + value.replace("'", "'\\''") + "'"

private fun isAlreadyStaged(themeRoot: String, miRoot: String, expectedFingerprint: String): Boolean {
    val cmd = """
        f1=${shellQuote("$themeRoot/$STAGE_FINGERPRINT_FILE")}
        f2=${shellQuote("$miRoot/$STAGE_FINGERPRINT_FILE")}
        if [ -f "${'$'}f1" ] && [ -f "${'$'}f2" ]; then
            a=${'$'}(cat "${'$'}f1" 2>/dev/null || true)
            b=${'$'}(cat "${'$'}f2" 2>/dev/null || true)
            if [ "${'$'}a" = ${shellQuote(expectedFingerprint)} ] && [ "${'$'}b" = ${shellQuote(expectedFingerprint)} ]; then
                printf 'OK'
            fi
        fi
    """.trimIndent()
    val res = ModuleRoot.run(cmd, 4 * 1024)
    return res.code == 0 && res.output.trim() == "OK"
}

private fun stageDirectoryWithRoot(source: File, target: String, dataDir: String) {
    require(
        (dataDir.startsWith("/data/") || dataDir.startsWith("/data_mirror/") ||
            dataDir.startsWith("/storage/") || dataDir.startsWith("/mnt/")) &&
            !dataDir.any(Char::isWhitespace),
    )
    require(target.startsWith("$dataDir/") && !target.any(Char::isWhitespace))
    val root = shellQuote(dataDir)
    val sourcePath = shellQuote(source.absolutePath)
    val targetPath = shellQuote(target)
    val command = """
        set -e
        test -d $root || { echo "missing app data directory: $root" >&2; exit 21; }
        owner=${'$'}(ls -ldn $root | awk '{print ${'$'}3 ":" ${'$'}4}')
        context=${'$'}(ls -Zd $root | awk '{print ${'$'}1}')
        test -n "${'$'}owner" || { echo "could not resolve app owner" >&2; exit 22; }
        mkdir -p $targetPath
        rm -rf $targetPath/* $targetPath/.[!.]* 2>/dev/null || true
        cp -a $sourcePath/. $targetPath/
        chown -R "${'$'}owner" $targetPath || true
        chmod -R u+rwX,go+rX $targetPath || true
        chcon -R "${'$'}context" $targetPath || true
    """.trimIndent()
    val result = ModuleRoot.run(command, 128 * 1024)
    check(result.code == 0) { "dynamic wallpaper stage failed: ${result.output}" }
}

private fun resolveDynWpAppDataDir(packageName: String): String {
    require(packageName.matches(Regex("[a-zA-Z0-9._]{1,200}")))
    val command = """
        set -e
        pkg='$packageName'
        for candidate in \
            /data/user/*/${'$'}pkg \
            /data/user_de/*/${'$'}pkg \
            /data/data/${'$'}pkg \
            /data_mirror/data_ce/*/*/${'$'}pkg \
            /data_mirror/data_de/*/*/${'$'}pkg; do
            if [ -d "${'$'}candidate" ]; then
                printf '%s' "${'$'}candidate"
                exit 0
            fi
        done
        echo "missing app data directory for ${'$'}pkg" >&2
        exit 23
    """.trimIndent()
    val result = ModuleRoot.run(command, 16 * 1024)
    val path = result.output.trim()
    check(result.code == 0 && path.startsWith("/") && !path.any(Char::isWhitespace)) {
        "unable to resolve $packageName data directory: $path"
    }
    return path
}

private fun resolveDynWpExternalFilesDir(packageName: String): String {
    require(packageName.matches(Regex("[a-zA-Z0-9._]{1,200}")))
    val command = """
        set -e
        pkg='$packageName'
        mkdir -p "/storage/emulated/0/Android/data/${'$'}pkg/files" 2>/dev/null || true
        for candidate in \
            /storage/emulated/0/Android/data/${'$'}pkg/files \
            /data/media/0/Android/data/${'$'}pkg/files \
            /mnt/pass_through/0/emulated/0/Android/data/${'$'}pkg/files; do
            if [ -d "${'$'}candidate" ]; then
                printf '%s' "${'$'}candidate"
                exit 0
            fi
        done
        echo "missing external files directory for ${'$'}pkg" >&2
        exit 24
    """.trimIndent()
    val result = ModuleRoot.run(command, 16 * 1024)
    val path = result.output.trim()
    check(result.code == 0 && path.startsWith("/") && !path.any(Char::isWhitespace)) {
        "unable to resolve $packageName external files directory: $path"
    }
    return path
}
