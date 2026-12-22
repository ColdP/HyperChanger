// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 btm_m
package btm.m.os4.systemuihook

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import android.widget.Toast
import java.text.Collator
import java.util.Locale

internal data class HomePinnedShortcut(
    val packageName: String,
    val shortcutId: String,
    val label: String,
    val targetActivity: String = "",
    val bitmapPath: String = "",
    val isSystemApp: Boolean = false,
) {
    val entryKey: String
        get() = homeShortcutEntryKey(packageName, shortcutId)
}

internal fun homeShortcutEntryKey(packageName: String, shortcutId: String): String =
    "${packageName.trim()}/${shortcutId.trim()}"

internal fun homeShortcutSubtitle(packageName: String, targetActivity: String, shortcutId: String): String {
    val detail = if (targetActivity.isNotBlank()) {
        if (targetActivity.startsWith("$packageName.")) {
            targetActivity.removePrefix(packageName)
        } else {
            targetActivity
        }
    } else {
        shortcutId
    }
    return if (detail.isNotBlank() && detail != packageName) "$packageName · $detail" else packageName
}

internal fun homeShortcutCopyText(
    packageName: String,
    targetActivity: String,
    shortcutId: String,
): String {
    val pkg = packageName.trim()
    val act = normalizeActivityName(pkg, targetActivity)
    val id = shortcutId.trim()
    return buildString {
        if (act.isNotEmpty()) {
            append("ComponentInfo{").append(pkg).append('/').append(act).append('}')
        } else {
            append(pkg)
        }
        if (id.isNotEmpty()) {
            append('\n')
            append("ShortcutInfo{").append(pkg).append('/').append(id).append('}')
        }
    }
}

internal fun copyShortcutComponentInfo(
    context: Context,
    label: String,
    packageName: String,
    targetActivity: String,
    shortcutId: String,
) {
    val text = homeShortcutCopyText(packageName, targetActivity, shortcutId)
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
    cm?.setPrimaryClip(ClipData.newPlainText(label.ifBlank { packageName }, text))
    Toast.makeText(
        context,
        tr("home_custom_icons_copied_component", "已复制：\n%s").format(text),
        Toast.LENGTH_SHORT,
    ).show()
}

internal object HomePinnedShortcutScanner {
    private const val SHORTCUT_FLAG_PINNED = 1L shl 1
    private const val SHORTCUT_FLAG_DISABLED = 1L shl 6

    private val SAFE_BITMAP_PATH_REGEX = Regex(
        "^/data/system_(?:ce|de)/[0-9]+/shortcut_service/bitmaps/[A-Za-z0-9._/-]+(?:\\.(?:png|PNG|webp|WEBP|jpg|JPG|jpeg|JPEG))?$",
    )
    private val USER_HEADER_REGEX = Regex("^\\s*User:?\\s*(\\d+)\\b")
    private val PACKAGE_HEADER_REGEX = Regex("^\\s*Package:\\s*([A-Za-z0-9_.]+)\\b")
    private val SHORTCUT_INFO_START_REGEX = Regex("ShortcutInfo\\s*\\{")
    private val SHORTCUT_ID_REGEX = Regex(
        "\\bid=(.+?)(?=,\\s*(?:flags|packageName|activity|shortLabel)=|\\}|\\r?\\n|$)",
    )
    private val FLAGS_HEX_REGEX = Regex("\\bflags=0x([0-9a-fA-F]+)")
    private val FLAGS_DEC_REGEX = Regex("\\bflags=([0-9]+)\\b")
    private val FLAGS_BRACKET_REGEX = Regex("\\bflags=(?:(?:0x[0-9a-fA-F]+|[0-9]+)\\s*)?\\[([^\\]]*)\\]")
    private val PACKAGE_NAME_REGEX = Regex("\\bpackageName=([A-Za-z0-9_.]+)")
    private val SHORT_LABEL_REGEX = Regex(
        "\\bshortLabel=(.+?)(?=,\\s*(?:resId|resName|titleRes|shortLabelResId|shortLabelResName|longLabel|disabledMessage|categories|persons|intent|intents|extras|rank|lastChanged|timestamp|flags|icon|iconRes|bitmapPath|locusId)=|\\}|\\r?\\n|$)",
    )
    private val LONG_LABEL_REGEX = Regex(
        "\\blongLabel=(.+?)(?=,\\s*(?:resId|resName|longLabelResId|longLabelResName|disabledMessage|categories|persons|intent|intents|extras|rank|lastChanged|timestamp|flags|icon|iconRes|bitmapPath|locusId)=|\\}|\\r?\\n|$)",
    )
    private val INTENT_CMP_REGEX = Regex("\\bcmp=([A-Za-z0-9_.]+/[A-Za-z0-9_.$]+)")
    private val ACTIVITY_COMP_INFO_REGEX = Regex("\\bactivity=ComponentInfo\\{([A-Za-z0-9_.]+/[A-Za-z0-9_.$]+)\\}")
    private val ACTIVITY_PLAIN_REGEX = Regex("\\bactivity=([A-Za-z0-9_.]+/[A-Za-z0-9_.$]+)")
    private val BITMAP_PATH_REGEX = Regex("\\bbitmapPath=([^,\\}\\s]+)")

    fun sanitizeBitmapPath(rawPath: String?): String? {
        val path = rawPath?.trim().orEmpty()
        if (path.isEmpty() || ".." in path) return null
        return if (SAFE_BITMAP_PATH_REGEX.matches(path)) path else null
    }

    fun queryPinnedShortcuts(context: Context): List<HomePinnedShortcut> {
        val output = HomeCustomIconEngine.runRootText(
            "(/system/bin/dumpsys shortcut || dumpsys shortcut) 2>/dev/null",
            timeoutMs = 20_000L,
        ) ?: return emptyList()
        if (output.isBlank()) return emptyList()

        val raw = parseDumpsysPinnedShortcuts(
            output = output,
            targetUserId = 0,
            excludePackage = context.packageName,
        )
        if (raw.isEmpty()) return emptyList()

        val pm = context.packageManager
        val locales = HomeCustomIconEngine.modulePreferredLocales(context)
        val primaryLocale = if (!locales.isEmpty) locales[0] else Locale.getDefault()
        val collator = Collator.getInstance(primaryLocale)

        return raw.map { item ->
            val appInfo = runCatching { pm.getApplicationInfo(item.packageName, 0) }.getOrNull()
            val isSystem = appInfo != null && (appInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0
            item.copy(isSystemApp = isSystem)
        }.sortedWith(
            Comparator { a, b ->
                val labelCmp = collator.compare(a.label, b.label)
                if (labelCmp != 0) return@Comparator labelCmp
                val pkgCmp = a.packageName.compareTo(b.packageName)
                if (pkgCmp != 0) pkgCmp else a.shortcutId.compareTo(b.shortcutId)
            },
        )
    }

    fun loadShortcutSystemBitmap(
        context: Context,
        packageName: String,
        bitmapPath: String?,
        sizePx: Int = 192,
    ): Bitmap? {
        val safePath = sanitizeBitmapPath(bitmapPath)
        if (safePath != null) {
            val bytes = HomeCustomIconEngine.runRootBytes("cat '$safePath' 2>/dev/null", timeoutMs = 4_000L)
            if (bytes != null && bytes.isNotEmpty()) {
                val decoded = runCatching { decodeScaledIconBytes(bytes, sizePx) }.getOrNull()
                if (decoded != null) return decoded
            }
        }
        return HomeCustomIconEngine.loadAppSystemBitmap(context, packageName, sizePx)
    }

    internal fun parseDumpsysPinnedShortcuts(
        output: String,
        targetUserId: Int = 0,
        excludePackage: String? = null,
    ): List<HomePinnedShortcut> {
        if (output.isBlank()) return emptyList()

        val results = ArrayList<HomePinnedShortcut>()
        val seen = LinkedHashSet<Pair<String, String>>()
        var currentUserId: Int? = null
        var currentPackage: String? = null
        val block = StringBuilder()
        var inShortcutBlock = false

        fun flushBlock() {
            if (!inShortcutBlock || block.isEmpty()) return
            val text = block.toString()
            block.setLength(0)
            inShortcutBlock = false

            if (currentUserId != null && currentUserId != targetUserId) return

            val shortcutId = SHORTCUT_ID_REGEX.find(text)?.groupValues?.get(1)?.trim().orEmpty()
            if (shortcutId.isEmpty()) return

            val pkg = PACKAGE_NAME_REGEX.find(text)?.groupValues?.get(1)?.trim()
                ?: currentPackage?.trim()
                ?: return
            if (pkg.isEmpty() || pkg == excludePackage) return

            val (isPinned, isDisabled) = parseFlags(text)
            if (!isPinned || isDisabled) return

            if (!seen.add(pkg to shortcutId)) return

            val intentCmp = INTENT_CMP_REGEX.findAll(text).lastOrNull()?.groupValues?.get(1)
            val activityCmp = ACTIVITY_COMP_INFO_REGEX.find(text)?.groupValues?.get(1)
                ?: ACTIVITY_PLAIN_REGEX.find(text)?.groupValues?.get(1)

            val resolvedActivity = extractActivityForPackage(intentCmp, pkg)
                ?: extractActivityForPackage(activityCmp, pkg)
                ?: ""

            val rawLabel = SHORT_LABEL_REGEX.find(text)?.groupValues?.get(1)?.trim()
                ?.takeUnless { it == "null" || it.isEmpty() }
                ?: LONG_LABEL_REGEX.find(text)?.groupValues?.get(1)?.trim()
                    ?.takeUnless { it == "null" || it.isEmpty() }
                ?: shortcutId
            val label = rawLabel.removeSurrounding("\"").trim().ifBlank { shortcutId }

            val bitmapPath = sanitizeBitmapPath(
                BITMAP_PATH_REGEX.find(text)?.groupValues?.get(1),
            ).orEmpty()

            results += HomePinnedShortcut(
                packageName = pkg,
                shortcutId = shortcutId,
                label = label,
                targetActivity = resolvedActivity,
                bitmapPath = bitmapPath,
            )
        }

        for (line in output.lineSequence()) {
            val userMatch = USER_HEADER_REGEX.find(line)
            if (userMatch != null) {
                flushBlock()
                currentUserId = userMatch.groupValues[1].toIntOrNull()
                currentPackage = null
                continue
            }
            val pkgMatch = PACKAGE_HEADER_REGEX.find(line)
            if (pkgMatch != null) {
                flushBlock()
                currentPackage = pkgMatch.groupValues[1]
                continue
            }
            val trimmed = line.trimStart()
            val startMatch = SHORTCUT_INFO_START_REGEX.find(trimmed)
            if (startMatch != null) {
                flushBlock()
                inShortcutBlock = true
                block.append(trimmed.substring(startMatch.range.first))
            } else if (inShortcutBlock) {
                if (trimmed.startsWith("Package:") ||
                    trimmed.startsWith("Launcher:") ||
                    trimmed.startsWith("Shortcuts:") ||
                    trimmed.isEmpty()
                ) {
                    flushBlock()
                } else {
                    block.append('\n').append(trimmed)
                    if (trimmed == "}") {
                        flushBlock()
                    }
                }
            }
        }
        flushBlock()
        return results
    }

    private fun parseFlags(text: String): Pair<Boolean, Boolean> {
        val flagsMask = FLAGS_HEX_REGEX.find(text)?.groupValues?.get(1)?.toLongOrNull(16)
            ?: FLAGS_DEC_REGEX.find(text)?.groupValues?.get(1)?.toLongOrNull()
        val flagsBracket = FLAGS_BRACKET_REGEX.find(text)?.groupValues?.get(1).orEmpty()

        val isPinned = (flagsMask != null && (flagsMask and SHORTCUT_FLAG_PINNED) != 0L) ||
            flagsBracket.contains("Pin", ignoreCase = true) ||
            "isPinned=true" in text
        val isDisabled = (flagsMask != null && (flagsMask and SHORTCUT_FLAG_DISABLED) != 0L) ||
            flagsBracket.contains("Dis", ignoreCase = true) ||
            "isEnabled=false" in text
        return isPinned to isDisabled
    }

    private fun extractActivityForPackage(rawComponent: String?, fallbackPackage: String): String? {
        val trimmed = rawComponent?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        val slash = trimmed.indexOf('/')
        if (slash <= 0 || slash >= trimmed.lastIndex) return null
        val pkg = trimmed.substring(0, slash).trim()
        val cls = trimmed.substring(slash + 1).trim()
        if (pkg.isEmpty() || cls.isEmpty() || '/' in cls) return null
        val fullCls = if (cls.startsWith(".")) "$pkg$cls" else cls
        return if (pkg == fallbackPackage) fullCls else null
    }
}
