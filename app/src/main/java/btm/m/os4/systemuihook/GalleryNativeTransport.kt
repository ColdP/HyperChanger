// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.os4.systemuihook

import android.content.Context
import android.content.pm.PackageManager
import android.util.Log
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

private const val GALLERY_PACKAGE = "com.miui.gallery"
private const val GALLERY_CONFIG_MAGIC = 0x48474348
private const val GALLERY_CONFIG_VERSION = 1
private const val GALLERY_CONFIG_BYTES = 96

private const val GALLERY_FLAG_ENABLED                  = 1L shl 0
private const val GALLERY_FLAG_TOPBAR_FLOATING_PILLS    = 1L shl 1
private const val GALLERY_FLAG_TOPBAR_CENTER_TITLE      = 1L shl 2
private const val GALLERY_FLAG_TOPBAR_MORE_REPLACES     = 1L shl 3
private const val GALLERY_FLAG_TOPBAR_PILL_BORDER       = 1L shl 4
private const val GALLERY_FLAG_BOTTOM_SPLIT_LAYOUT      = 1L shl 5
private const val GALLERY_FLAG_BOTTOM_REORDER_ITEMS     = 1L shl 6
private const val GALLERY_FLAG_BOTTOM_HIDE_LABELS       = 1L shl 7
private const val GALLERY_FLAG_BOTTOM_CUSTOM_ICONS      = 1L shl 8
private const val GALLERY_FLAG_BOTTOM_RED_FAVORITE      = 1L shl 9
private const val GALLERY_FLAG_BOTTOM_SHOW_INFO         = 1L shl 10
private const val GALLERY_FLAG_INFO_SHEET_ENABLED       = 1L shl 11
private const val GALLERY_FLAG_INFO_SHEET_SHOW_ADJUST   = 1L shl 12
private const val GALLERY_FLAG_INFO_SHEET_SHOW_BADGES   = 1L shl 13
private const val GALLERY_FLAG_INFO_SHEET_SHOW_EXIF     = 1L shl 14
private const val GALLERY_FLAG_INFO_SHEET_SHOW_LOCATION = 1L shl 15
private const val GALLERY_FLAG_INFO_SHEET_SHOW_PATH     = 1L shl 16
private const val GALLERY_FLAG_INFO_SHEET_SHOW_SYNC     = 1L shl 17
private const val GALLERY_FLAG_INFO_SHEET_COMPACT       = 1L shl 18

private fun fnv1a64(bytes: ByteArray, length: Int): Long {
    var h = -0x340d631b7bdddcdbL // 0xcbf29ce484222325u
    for (i in 0 until length) {
        h = h xor (bytes[i].toLong() and 0xffL)
        h *= 0x100000001b3L
    }
    return h
}

internal fun buildGalleryConfigBlob(settings: GalleryPhotoHookSettings): ByteArray {
    var flags = 0L
    if (settings.enabled) flags = flags or GALLERY_FLAG_ENABLED
    if (settings.topBarFloatingPills) flags = flags or GALLERY_FLAG_TOPBAR_FLOATING_PILLS
    if (settings.topBarCenterTitle) flags = flags or GALLERY_FLAG_TOPBAR_CENTER_TITLE
    if (settings.topBarMoreReplacesMotion) flags = flags or GALLERY_FLAG_TOPBAR_MORE_REPLACES
    if (settings.topBarPillBorder) flags = flags or GALLERY_FLAG_TOPBAR_PILL_BORDER
    if (settings.bottomBarSplitLayout) flags = flags or GALLERY_FLAG_BOTTOM_SPLIT_LAYOUT
    if (settings.bottomBarReorderItems) flags = flags or GALLERY_FLAG_BOTTOM_REORDER_ITEMS
    if (settings.bottomBarHideLabels) flags = flags or GALLERY_FLAG_BOTTOM_HIDE_LABELS
    if (settings.bottomBarCustomIcons) flags = flags or GALLERY_FLAG_BOTTOM_CUSTOM_ICONS
    if (settings.bottomBarRedFavorite) flags = flags or GALLERY_FLAG_BOTTOM_RED_FAVORITE
    if (settings.bottomBarShowInfoButton) flags = flags or GALLERY_FLAG_BOTTOM_SHOW_INFO
    if (settings.infoSheetEnabled) flags = flags or GALLERY_FLAG_INFO_SHEET_ENABLED
    if (settings.infoSheetShowAdjust) flags = flags or GALLERY_FLAG_INFO_SHEET_SHOW_ADJUST
    if (settings.infoSheetShowBadges) flags = flags or GALLERY_FLAG_INFO_SHEET_SHOW_BADGES
    if (settings.infoSheetShowExif) flags = flags or GALLERY_FLAG_INFO_SHEET_SHOW_EXIF
    if (settings.infoSheetShowLocation) flags = flags or GALLERY_FLAG_INFO_SHEET_SHOW_LOCATION
    if (settings.infoSheetShowFilePath) flags = flags or GALLERY_FLAG_INFO_SHEET_SHOW_PATH
    if (settings.infoSheetShowSyncBadge) flags = flags or GALLERY_FLAG_INFO_SHEET_SHOW_SYNC
    if (settings.infoSheetCompactMode) flags = flags or GALLERY_FLAG_INFO_SHEET_COMPACT

    val buf = ByteBuffer.allocate(GALLERY_CONFIG_BYTES).order(ByteOrder.LITTLE_ENDIAN)
    buf.putInt(GALLERY_CONFIG_MAGIC)                                 // +0
    buf.putInt(GALLERY_CONFIG_VERSION)                               // +4
    buf.putLong(flags)                                               // +8
    buf.putInt(settings.badgeClickMode.coerceIn(0, 2))               // +16
    buf.putInt(0)                                                    // +20 reserved
    buf.putDouble(settings.topBarPillRadius.toDouble())              // +24
    buf.putDouble(settings.topBarPillOpacity / 100.0)                // +32
    buf.putDouble(settings.bottomBarIconSize.toDouble())             // +40
    buf.putDouble(settings.bottomBarLabelSize.toDouble())            // +48
    buf.putDouble(settings.bottomBarPillGap.toDouble())              // +56
    buf.putDouble(settings.bottomBarHorizPadding.toDouble())         // +64
    buf.putDouble(settings.infoSheetCornerRadius.toDouble())         // +72
    buf.putDouble(settings.infoSheetOpacity / 100.0)                 // +80
    val raw = buf.array()
    buf.putLong(fnv1a64(raw, 88))                                    // +88 checksum
    return raw
}

internal fun buildGalleryStageCommand(galleryDataDir: String, expectedSize: Int): String {
    fun quote(value: String) = "'" + value.replace("'", "'\\''") + "'"
    return """
        set -e
        run_stage() {
            stage="${'$'}1"
            shift
            "${'$'}@" || {
                result=${'$'}?
                printf 'Gallery config: %s failed (exit %s)\n' "${'$'}stage" "${'$'}result" >&2
                exit "${'$'}result"
            }
        }
        run_stage root test "${'$'}(id -u)" = 0
        gallery_data=${quote(galleryDataDir)}
        run_stage directory test -d "${'$'}gallery_data"
        gallery_owner=${'$'}(run_stage owner stat -c '%u:%g' "${'$'}gallery_data")
        gallery_context=${'$'}(run_stage context ls -Zd "${'$'}gallery_data")
        gallery_context=${'$'}{gallery_context%% *}
        case "${'$'}gallery_context" in
            *:*:*:*) ;;
            *) printf 'Gallery config: missing SELinux context\n' >&2; exit 1 ;;
        esac
        gallery_files="${'$'}gallery_data/files"
        if [ ! -d "${'$'}gallery_files" ]; then
            run_stage mkdir mkdir -p "${'$'}gallery_files"
            run_stage directory-owner chown "${'$'}gallery_owner" "${'$'}gallery_files"
            run_stage directory-mode chmod 700 "${'$'}gallery_files"
            run_stage directory-label chcon "${'$'}gallery_context" "${'$'}gallery_files"
        fi
        gallery_staged=${'$'}(run_stage temporary-file mktemp "${'$'}gallery_files/hypergallery.bin.XXXXXX")
        trap 'rm -f "${'$'}gallery_staged"' EXIT
        gallery_target="${'$'}gallery_files/hypergallery.bin"
        run_stage write cat > "${'$'}gallery_staged"
        run_stage length test "${'$'}(stat -c '%s' "${'$'}gallery_staged")" = ${quote(expectedSize.toString())}
        run_stage file-owner chown "${'$'}gallery_owner" "${'$'}gallery_staged"
        run_stage file-mode chmod 600 "${'$'}gallery_staged"
        run_stage file-label chcon "${'$'}gallery_context" "${'$'}gallery_staged"
        run_stage publish mv -f "${'$'}gallery_staged" "${'$'}gallery_target"
        if [ -d /data/adb ]; then
            (mirror=${'$'}(mktemp /data/adb/hypergallery.bin.XXXXXX) &&
                cp "${'$'}gallery_target" "${'$'}mirror" &&
                chmod 644 "${'$'}mirror" &&
                mv -f "${'$'}mirror" /data/adb/hypergallery.bin) || true
        fi
    """.trimIndent()
}

internal fun stageGalleryNativeConfig(context: Context, settings: GalleryPhotoHookSettings): Boolean = runCatching {
    val blob = buildGalleryConfigBlob(settings)
    val galleryDataDir = context.packageManager.getApplicationInfo(
        GALLERY_PACKAGE,
        PackageManager.ApplicationInfoFlags.of(0),
    ).dataDir ?: error("Gallery data directory unavailable")
    val command = buildGalleryStageCommand(galleryDataDir, blob.size)
    val process = ProcessBuilder("su", "-M", "-c", command).redirectErrorStream(true).start()
    val transfer = runCatching { process.outputStream.use { it.write(blob) } }
    val output = process.inputStream.bufferedReader().use { it.readText() }
    val exitCode = process.waitFor()
    check(exitCode == 0) { "Root config transport for $galleryDataDir exited $exitCode: $output" }
    transfer.getOrThrow()
    runCatching {
        File(context.filesDir, "gallery-config-write.log")
            .writeText("${System.currentTimeMillis()}: Gallery config staged successfully\n")
    }
    true
}.onFailure {
    Log.w("HyperChangerGallery", "Could not stage native gallery config", it)
    runCatching {
        File(context.filesDir, "gallery-config-write.log").writeText(
            "${System.currentTimeMillis()}: Gallery config staging failed\n${it.stackTraceToString()}\n",
        )
    }
}.getOrDefault(false)
