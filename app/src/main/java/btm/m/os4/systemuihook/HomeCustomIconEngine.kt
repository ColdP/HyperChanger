// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 btm_m
package btm.m.os4.systemuihook

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.content.res.Configuration
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.LocaleList
import android.os.Process as AndroidProcess
import android.util.TypedValue
import org.json.JSONArray
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.security.MessageDigest
import java.text.Collator
import java.util.Calendar
import java.util.Locale
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.regex.Pattern
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

internal const val HOME_THEME_ICONS_PATH = "/data/system/theme/icons"
internal const val HOME_THEME_ICONS_BACKUP_PATH = "/data/system/theme/icons.hc_backup"
internal const val HOME_DEFAULT_ICON_FLAG_BACKUP_PATH = "/data/system/theme/.hc_is_default_icon_backup"
internal const val HOME_CUSTOMIZED_ICONS_DIR = "/data/system/theme_magic/customized_icons"
internal const val HOME_DEFAULT_THEME_ICONS_PATH = "/product/media/theme/default/icons"
internal const val HOME_PROVISION_THEME_ICONS_PATH = "/product/media/theme/provision/icons"
internal const val HOME_SHORTCUT_ICONS_SUBDIR_NAME = "hyperchanger-shortcuts"
private const val LEGACY_SHORTCUT_ICONS_DIR = "/data/system/hyperchanger/shortcut_icons"
private const val LEGACY_SHORTCUT_ICONS_ROOT_DIR = "/data/system/hyperchanger"
internal const val HOME_LAUNCHER_PACKAGE = "com.miui.home"
private const val HOME_DEFAULT_ICON_SETTING_KEY = "is_default_icon"
internal const val HOME_ICON_NO_CLIP_FLAG_NAME = "hyperchanger-icon-no-clip"
internal const val HOME_APP_NOMASK_FILE_NAME = "hyperchanger-app-nomask"
internal const val HOME_NIGHT_ICONS_FLAG_NAME = "hyperchanger-night-icons"

private val ICON_PACK_INTENT_ACTIONS = listOf(
    "org.adw.launcher.THEMES",
    "com.novalauncher.THEME",
    "com.teslacoilsw.launcher.THEME",
    "com.gau.go.launcherex.theme",
    "com.anddoes.launcher.THEME",
    "com.fede.launcher.THEME_ICONPACK",
    "ginlemon.smartlauncher.THEMES",
    "com.sonymobile.home.ICON_PACK",
    "com.phonemetra.turbo.launcher.icons.ACTION_PICK_ICON",
)

private val SYSTEM_MASK_FILES = setOf(
    "icon_mask.png",
    "icon_pattern.png",
    "icon_border.png",
    "icon_background.png",
    "transform_config.xml",
)

private val SYSTEM_THEME_ASSET_PREFIXES = listOf(
    "icon_mask",
    "icon_background",
    "icon_bg",
    "icon_pattern",
    "icon_border",
    "icon_shadow",
    "icon_shortcut",
    "icon_folder",
    "adaptive_icon_",
)

// Marker written by legacy builds that injected a global square `configiconmask` into
// `/data/system/theme/icons`. Detected when reading a backup archive so those poisoned mask files
// are stripped and Android's underlying AdaptiveIconDrawable mask stays intact across all apps.
private const val POISONED_MASK_CONFIG_MARKER = "M4,4 L96,4 L96,96 L4,96 Z"

// Matches `<Config name="SupportLayerIcon" value="true" .../>` (either attribute order, single or
// double quotes) inside `transform_config.xml`. On HyperOS 4, `IconCustomizer.getMiuiCustomizedIcon`
// routes through `getAdaptiveIcon()` whenever `SupportLayerIcon=true`; because single-PNG icon-pack
// entries have no `<pkg>/0.png` multi-layer slices, `getAdaptiveIcon()` immediately falls back to
// the app APK's own stock `AdaptiveIconDrawable` and short-circuits `getCustomizedNormalIcon()`,
// causing ~50% of apps (WeChat, QQ, Settings, etc.) to stay stock in SystemUI, minus-one screen,
// and Settings while legacy-PNG apps load the icon pack. Flipping `SupportLayerIcon` to `false`
// preserves `ConfigIconMask` (rounded squircle for unadapted apps) and `UseDynamicIcon` while
// letting `IconCustomizer` serve single-PNG custom icons from `/data/system/theme/icons` for all apps.
private val SUPPORT_LAYER_ICON_TAG_REGEX = Regex(
    """<Config\b[^>]*\bname\s*=\s*(["'])SupportLayerIcon\1[^>]*>""",
    setOf(RegexOption.IGNORE_CASE),
)
private val XML_TRUE_VALUE_REGEX = Regex(
    """(\bvalue\s*=\s*)(["'])true\2""",
    setOf(RegexOption.IGNORE_CASE),
)
private const val FALLBACK_TRANSFORM_CONFIG_XML =
    "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n" +
        "<IconTransform>\n" +
        "    <Config name=\"SupportLayerIcon\" value=\"false\" />\n" +
        "    <Config name=\"UseDynamicIcon\" value=\"true\" />\n" +
        "</IconTransform>\n"

// Common calendar packages eligible for Nova-style `<calendar component=":CALENDAR" ... />` wildcards.
private val KNOWN_CALENDAR_PACKAGES = setOf(
    "com.android.calendar",
    "com.google.android.calendar",
    "com.xiaomi.calendar",
    "com.samsung.android.calendar",
    "com.coloros.calendar",
    "com.oneplus.calendar",
    "com.oplus.calendar",
    "com.huawei.calendar",
    "com.vivo.calendar",
    "com.bbk.calendar",
    "com.meizu.flyme.calendar",
)

internal data class HomeLaunchableApp(
    val packageName: String,
    val activityName: String,
    val label: String,
    val isSystemApp: Boolean,
) {
    val entryKey: String
        get() = homeIconEntryKey(packageName, activityName)
}

internal data class InstalledIconPack(
    val packageName: String,
    val label: String,
    val icon: Bitmap?,
)

internal data class IconPackMaskSpec(
    val iconBacks: List<String> = emptyList(),
    val iconMasks: List<String> = emptyList(),
    val iconUpons: List<String> = emptyList(),
    val scaleFactor: Float = 1f,
) {
    val hasMaskAssets: Boolean
        get() = iconBacks.isNotEmpty() || iconMasks.isNotEmpty() || iconUpons.isNotEmpty()
}

internal data class IconPackCatalog(
    val packageName: String,
    val byComponent: Map<String, String>,
    val byPackage: Map<String, String>,
    val byShortcut: Map<String, String> = emptyMap(),
    val calendarByComponent: Map<String, String> = emptyMap(),
    val calendarByPackage: Map<String, String> = emptyMap(),
    val calendarPrefixes: Set<String> = emptySet(),
    val zeroPaddedCalendarPrefixes: Set<String> = emptySet(),
    val nightZeroPaddedCalendarPrefixes: Set<String> = emptySet(),
    val fallbackCalendarPrefix: String? = null,
    val dynamicClocks: Map<String, DynamicClockSpec> = emptyMap(),
    val maskSpec: IconPackMaskSpec = IconPackMaskSpec(),
    val nightByComponent: Map<String, String> = emptyMap(),
    val nightByPackage: Map<String, String> = emptyMap(),
    val nightByShortcut: Map<String, String> = emptyMap(),
    val nightCalendarByComponent: Map<String, String> = emptyMap(),
    val nightCalendarByPackage: Map<String, String> = emptyMap(),
    val nightFallbackCalendarPrefix: String? = null,
    val nightDynamicClocks: Map<String, DynamicClockSpec> = emptyMap(),
    val allDrawables: List<String>,
) {
    fun formatCalendarDrawable(prefix: String, day: Int): String {
        val d = day.coerceIn(1, 31)
        return if (d < 10 && prefix in zeroPaddedCalendarPrefixes) {
            String.format(Locale.US, "%s%02d", prefix, d)
        } else {
            "$prefix$d"
        }
    }

    fun formatNightCalendarDrawable(prefix: String, day: Int): String {
        val d = day.coerceIn(1, 31)
        val zeroPad = prefix in nightZeroPaddedCalendarPrefixes || prefix in zeroPaddedCalendarPrefixes
        return if (d < 10 && zeroPad) {
            String.format(Locale.US, "%s%02d", prefix, d)
        } else {
            "$prefix$d"
        }
    }

    fun resolveDrawable(packageName: String, activityName: String, preferActivity: Boolean): String? {
        val normalizedActivity = normalizeActivityName(packageName, activityName)
        val componentKey = if (normalizedActivity.isNotEmpty()) "$packageName/$normalizedActivity" else ""
        val staticMatch = if (preferActivity) {
            if (componentKey.isNotEmpty()) byComponent[componentKey] ?: byPackage[packageName]
            else byPackage[packageName]
        } else {
            byPackage[packageName] ?: if (componentKey.isNotEmpty()) byComponent[componentKey] else null
        }
        if (staticMatch != null) return staticMatch
        val calPrefix = resolveCalendarPrefix(packageName, activityName, preferActivity) ?: return null
        val today = Calendar.getInstance().get(Calendar.DAY_OF_MONTH).coerceIn(1, 31)
        return formatCalendarDrawable(calPrefix, today)
    }

    fun resolveNightDrawable(packageName: String, activityName: String, preferActivity: Boolean): String? {
        val normalizedActivity = normalizeActivityName(packageName, activityName)
        val componentKey = if (normalizedActivity.isNotEmpty()) "$packageName/$normalizedActivity" else ""
        val staticMatch = if (preferActivity) {
            if (componentKey.isNotEmpty()) nightByComponent[componentKey] ?: nightByPackage[packageName]
            else nightByPackage[packageName]
        } else {
            nightByPackage[packageName] ?: if (componentKey.isNotEmpty()) nightByComponent[componentKey] else null
        }
        if (staticMatch != null) return staticMatch
        val calPrefix = resolveNightCalendarPrefix(packageName, activityName, preferActivity) ?: return null
        val today = Calendar.getInstance().get(Calendar.DAY_OF_MONTH).coerceIn(1, 31)
        return formatNightCalendarDrawable(calPrefix, today)
    }

    fun resolveCalendarPrefix(packageName: String, activityName: String, preferActivity: Boolean): String? {
        val normalizedActivity = normalizeActivityName(packageName, activityName)
        val componentKey = if (normalizedActivity.isNotEmpty()) "$packageName/$normalizedActivity" else ""
        val direct = if (preferActivity) {
            if (componentKey.isNotEmpty()) calendarByComponent[componentKey] ?: calendarByPackage[packageName]
            else calendarByPackage[packageName]
        } else {
            calendarByPackage[packageName] ?: if (componentKey.isNotEmpty()) calendarByComponent[componentKey] else null
        }
        if (direct != null) return direct
        return if (fallbackCalendarPrefix != null && packageName in KNOWN_CALENDAR_PACKAGES) {
            fallbackCalendarPrefix
        } else {
            null
        }
    }

    fun resolveNightCalendarPrefix(packageName: String, activityName: String, preferActivity: Boolean): String? {
        val normalizedActivity = normalizeActivityName(packageName, activityName)
        val componentKey = if (normalizedActivity.isNotEmpty()) "$packageName/$normalizedActivity" else ""
        val direct = if (preferActivity) {
            if (componentKey.isNotEmpty()) nightCalendarByComponent[componentKey] ?: nightCalendarByPackage[packageName]
            else nightCalendarByPackage[packageName]
        } else {
            nightCalendarByPackage[packageName] ?: if (componentKey.isNotEmpty()) nightCalendarByComponent[componentKey] else null
        }
        if (direct != null) return direct
        return if (nightFallbackCalendarPrefix != null && packageName in KNOWN_CALENDAR_PACKAGES) {
            nightFallbackCalendarPrefix
        } else {
            null
        }
    }

    /**
     * Infers a declared `<calendar prefix="...">` from a manually picked drawable name
     * such as `calendar_23` or `calendar_05`, preferring the longest matching prefix.
     */
    fun matchCalendarPrefixByDrawable(drawableName: String): String? {
        if (drawableName.isBlank() || calendarPrefixes.isEmpty()) return null
        var best: String? = null
        for (prefix in calendarPrefixes) {
            if (!drawableName.startsWith(prefix)) continue
            val suffix = drawableName.removePrefix(prefix)
            if (suffix.length !in 1..2 || !suffix.all { it.isDigit() }) continue
            val day = suffix.toIntOrNull() ?: continue
            if (day !in 1..31) continue
            if (best == null || prefix.length > best.length) {
                best = prefix
            }
        }
        return best
    }

    fun resolveShortcutDrawable(
        packageName: String,
        shortcutId: String,
        targetActivity: String,
        allowPackageFallback: Boolean,
        preferActivity: Boolean,
    ): String? {
        val shortcutKey = homeShortcutEntryKey(packageName, shortcutId)
        byShortcut[shortcutKey]?.let { return it }
        val componentKey = if (targetActivity.isNotBlank()) "$packageName/$targetActivity" else ""
        if (preferActivity) {
            if (componentKey.isNotEmpty()) byComponent[componentKey]?.let { return it }
            if (allowPackageFallback) return byPackage[packageName]
        } else {
            if (allowPackageFallback) byPackage[packageName]?.let { return it }
            if (componentKey.isNotEmpty()) byComponent[componentKey]?.let { return it }
        }
        return null
    }

    fun resolveNightShortcutDrawable(
        packageName: String,
        shortcutId: String,
        targetActivity: String,
        allowPackageFallback: Boolean,
        preferActivity: Boolean,
    ): String? {
        val shortcutKey = homeShortcutEntryKey(packageName, shortcutId)
        nightByShortcut[shortcutKey]?.let { return it }
        val componentKey = if (targetActivity.isNotBlank()) "$packageName/$targetActivity" else ""
        if (preferActivity) {
            if (componentKey.isNotEmpty()) nightByComponent[componentKey]?.let { return it }
            if (allowPackageFallback) return nightByPackage[packageName]
        } else {
            if (allowPackageFallback) nightByPackage[packageName]?.let { return it }
            if (componentKey.isNotEmpty()) nightByComponent[componentKey]?.let { return it }
        }
        return null
    }
}

internal data class HomeCustomIconsApplyResult(
    val totalApplied: Int,
    val customCardApplied: Int,
    val iconPackApplied: Int,
    val shortcutApplied: Int = 0,
    val dynamicApplied: Int = 0,
    val fallbackApplied: Int = 0,
)

internal object HomeCustomIconEngine {
    private val componentPattern = Pattern.compile("ComponentInfo\\{([^/}]+)/([^}]+)\\}")
    private val shortcutPattern = Pattern.compile("ShortcutInfo\\{([^/}]+)/([^}]+)\\}")
    private val LAYER_SUFFIX_REGEX = Regex("_[0-9]+$")
    private val SAFE_CUSTOM_PNG_REGEX = Regex("[A-Za-z0-9._#$-]+\\.png")
    private val suMountNsLock = Any()
    @Volatile private var suMountNsSupported: Boolean? = null
    private const val MAX_ROOT_READ_BYTES = 16 * 1024 * 1024

    private data class CatalogCacheKey(
        val packPackage: String,
        val versionCode: Long,
        val lastUpdateTime: Long,
        val dayOfMonth: Int,
    )

    private val catalogCacheLock = Any()
    private val catalogMemoryCache = LinkedHashMap<CatalogCacheKey, IconPackCatalog>(8, 0.75f, true)

    private data class LaunchableEntry(
        val packageName: String,
        val activityName: String,
    )

    private data class LauncherPaths(
        val userId: Int,
        val dataDir: String,
        val deDataDir: String,
    )

    private fun resolveLauncherPaths(context: Context?): LauncherPaths {
        val fallbackUserId = (AndroidProcess.myUid() / 100_000).coerceAtLeast(0)
        val ceDir = context?.let { ctx ->
            runCatching {
                ctx.packageManager.getApplicationInfo(
                    HOME_LAUNCHER_PACKAGE,
                    PackageManager.ApplicationInfoFlags.of(0L),
                ).dataDir
            }.getOrNull()
        }?.takeIf { it.isNotBlank() && !it.contains('\'') && !it.contains('\n') }
            ?: "/data/user/$fallbackUserId/$HOME_LAUNCHER_PACKAGE"
        val resolvedUserId = Regex("^/data/user/([0-9]+)/").find(ceDir)
            ?.groupValues
            ?.getOrNull(1)
            ?.toIntOrNull()
            ?: fallbackUserId
        val deDir = "/data/user_de/$resolvedUserId/$HOME_LAUNCHER_PACKAGE"
        return LauncherPaths(resolvedUserId, ceDir, deDir)
    }

    private fun queryLaunchableEntries(pm: PackageManager): List<LaunchableEntry> {
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val resolved = pm.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(0L))
        val byEntry = LinkedHashMap<String, LaunchableEntry>(resolved.size)
        for (ri in resolved) {
            val ai = ri.activityInfo ?: continue
            val pkg = ai.packageName ?: continue
            val activityName = normalizeActivityName(pkg, ai.name.orEmpty())
            val key = homeIconEntryKey(pkg, activityName)
            if (!byEntry.containsKey(key)) {
                byEntry[key] = LaunchableEntry(pkg, activityName)
            }
        }
        return byEntry.values.toList()
    }

    fun modulePreferredLocales(context: Context): LocaleList {
        val prefs = context.applicationContext.getSharedPreferences("languages", Context.MODE_PRIVATE)
        val selected = prefs.getString("selected", "system").orEmpty().ifBlank { "system" }
        val tag = when (selected) {
            "system" -> ""
            "zh" -> "zh-Hans-CN,zh-CN,zh"
            "en" -> "en-US,en"
            "ja" -> "ja-JP,ja"
            else -> runCatching {
                val raw = prefs.getString("packs", null) ?: return@runCatching ""
                val arr = JSONArray(raw)
                var found = ""
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    if (obj.optString("name") == selected) {
                        val packJson = obj.optString("json")
                        found = runCatching { JSONObject(packJson).optString("locale") }.getOrDefault("")
                        break
                    }
                }
                found
            }.getOrDefault("")
        }
        if (tag.isNotBlank()) {
            val parsed = runCatching { LocaleList.forLanguageTags(tag) }.getOrNull()
            if (parsed != null && !parsed.isEmpty) return parsed
        }
        return applicationLabelLocales(context)
    }

    private fun resolveLocalizedResourceText(
        context: Context,
        packageName: String,
        resId: Int,
        locales: LocaleList,
    ): String? {
        if (resId == 0 || packageName.isBlank()) return null
        return runCatching {
            val pkgContext = context.createPackageContext(packageName, 0)
            val config = Configuration(pkgContext.resources.configuration).apply {
                setLocales(locales)
            }
            pkgContext.createConfigurationContext(config).resources.getText(resId).toString().trim()
        }.getOrNull()?.takeIf { it.isNotEmpty() }
    }

    private fun resolveLocalizedActivityLabel(
        context: Context,
        ai: ActivityInfo,
        locales: LocaleList,
    ): String {
        val pkg = ai.packageName.orEmpty()
        ai.nonLocalizedLabel?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
        resolveLocalizedResourceText(context, pkg, ai.labelRes, locales)?.let { return it }
        ai.applicationInfo?.let { return localizedApplicationLabel(context, it, locales) }
        return runCatching { ai.loadLabel(context.packageManager).toString().trim() }
            .getOrNull()?.takeIf { it.isNotEmpty() } ?: pkg
    }

    private fun resolveLocalizedLabel(
        context: Context,
        ri: ResolveInfo,
        locales: LocaleList,
    ): String {
        val ai = ri.activityInfo
        val appInfo = ai?.applicationInfo
        val pkg = ai?.packageName ?: appInfo?.packageName.orEmpty()
        if (pkg.isBlank()) return ""

        ri.nonLocalizedLabel?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
        resolveLocalizedResourceText(context, pkg, ri.labelRes, locales)?.let { return it }
        if (ai != null) {
            return resolveLocalizedActivityLabel(context, ai, locales)
        }
        return runCatching { ri.loadLabel(context.packageManager).toString().trim() }
            .getOrNull()?.takeIf { it.isNotEmpty() } ?: pkg
    }

    fun resolveLocalizedAppLabel(
        context: Context,
        packageName: String,
        fallback: String = packageName,
        activityName: String = "",
    ): String {
        val locales = modulePreferredLocales(context)
        val normalizedActivity = normalizeActivityName(packageName, activityName)
        if (normalizedActivity.isNotEmpty()) {
            val activityInfo = runCatching {
                context.packageManager.getActivityInfo(
                    ComponentName(packageName, normalizedActivity),
                    PackageManager.ComponentInfoFlags.of(0L),
                )
            }.getOrNull()
            if (activityInfo != null) {
                val label = resolveLocalizedActivityLabel(context, activityInfo, locales)
                if (label.isNotEmpty()) return label
            }
        }
        val appInfo = runCatching {
            context.packageManager.getApplicationInfo(packageName, PackageManager.ApplicationInfoFlags.of(0L))
        }.getOrNull()
        if (appInfo != null) {
            return localizedApplicationLabel(context, appInfo, locales).ifBlank { fallback.ifBlank { packageName } }
        }
        return fallback.ifBlank { packageName }
    }

    fun queryLaunchableApps(context: Context): List<HomeLaunchableApp> {
        val pm = context.packageManager
        val locales = modulePreferredLocales(context)
        val primaryLocale = if (!locales.isEmpty) locales[0] else Locale.getDefault()
        val collator = Collator.getInstance(primaryLocale)
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val resolved = pm.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(0L))
        // Deduplicate by full component key so multi-entry packages (e.g. Contacts + Dialer)
        // stay independently selectable and matchable.
        val byEntry = LinkedHashMap<String, HomeLaunchableApp>()
        for (ri in resolved) {
            val ai = ri.activityInfo ?: continue
            val pkg = ai.packageName ?: continue
            val activityName = normalizeActivityName(pkg, ai.name.orEmpty())
            val key = homeIconEntryKey(pkg, activityName)
            if (byEntry.containsKey(key)) continue
            val label = resolveLocalizedLabel(context, ri, locales).ifBlank { pkg }
            val flags = ai.applicationInfo?.flags ?: 0
            val isSystem = (flags and ApplicationInfo.FLAG_SYSTEM) != 0
            byEntry[key] = HomeLaunchableApp(
                packageName = pkg,
                activityName = activityName,
                label = label,
                isSystemApp = isSystem,
            )
        }
        return byEntry.values.sortedWith(
            Comparator { a, b ->
                val sysCmp = a.isSystemApp.compareTo(b.isSystemApp)
                if (sysCmp != 0) return@Comparator sysCmp
                val labelCmp = collator.compare(a.label, b.label)
                if (labelCmp != 0) return@Comparator labelCmp
                val pkgCmp = a.packageName.compareTo(b.packageName)
                if (pkgCmp != 0) pkgCmp else a.activityName.compareTo(b.activityName)
            },
        )
    }

    fun queryInstalledIconPacks(context: Context): List<InstalledIconPack> {
        val pm = context.packageManager
        val locales = modulePreferredLocales(context)
        val primaryLocale = if (!locales.isEmpty) locales[0] else Locale.getDefault()
        val collator = Collator.getInstance(primaryLocale)
        val found = LinkedHashMap<String, InstalledIconPack>()
        for (action in ICON_PACK_INTENT_ACTIONS) {
            val matches = runCatching {
                pm.queryIntentActivities(
                    Intent(action),
                    PackageManager.ResolveInfoFlags.of(PackageManager.GET_META_DATA.toLong()),
                )
            }.getOrDefault(emptyList())
            for (ri in matches) {
                val ai = ri.activityInfo ?: continue
                val pkg = ai.packageName ?: continue
                if (found.containsKey(pkg)) continue
                val label = ai.applicationInfo?.let { localizedApplicationLabel(context, it, locales) }
                    ?.ifBlank { null }
                    ?: resolveLocalizedLabel(context, ri, locales).ifBlank { pkg }
                val iconBmp = runCatching {
                    drawableToBitmap(ai.applicationInfo.loadIcon(pm), 128)
                }.getOrNull()
                found[pkg] = InstalledIconPack(
                    packageName = pkg,
                    label = label,
                    icon = iconBmp,
                )
            }
        }
        return found.values.sortedWith(Comparator { a, b -> collator.compare(a.label, b.label) })
    }

    fun loadIconPackCatalog(context: Context, packPackage: String): IconPackCatalog? {
        if (packPackage.isBlank()) return null
        val pm = context.packageManager
        val today = Calendar.getInstance().get(Calendar.DAY_OF_MONTH).coerceIn(1, 31)
        val cacheKey = runCatching {
            val pi = pm.getPackageInfo(packPackage, PackageManager.PackageInfoFlags.of(0L))
            CatalogCacheKey(packPackage, pi.longVersionCode, pi.lastUpdateTime, today)
        }.getOrNull()
        if (cacheKey != null) {
            synchronized(catalogCacheLock) {
                catalogMemoryCache[cacheKey]?.let { return it }
            }
        }

        val res = getPackResourcesForNightMode(context, packPackage, nightMode = false) ?: return null
        val byComponent = LinkedHashMap<String, String>()
        val byPackage = LinkedHashMap<String, String>()
        val byShortcut = LinkedHashMap<String, String>()
        val calendarByComponent = LinkedHashMap<String, String>()
        val calendarByPackage = LinkedHashMap<String, String>()
        val calendarPrefixes = LinkedHashSet<String>()
        var fallbackCalendarPrefix: String? = null
        val dynamicClocks = LinkedHashMap<String, DynamicClockSpec>()
        val allDrawables = LinkedHashSet<String>()
        val rawIconBacks = LinkedHashSet<String>()
        val rawIconMasks = LinkedHashSet<String>()
        val rawIconUpons = LinkedHashSet<String>()
        var scaleFactor = 1f

        val parsedMain = parseAppFilterSource(
            context = context,
            res = res,
            packPackage = packPackage,
            baseNames = listOf("appfilter"),
            byComponent = byComponent,
            byPackage = byPackage,
            byShortcut = byShortcut,
            calendarByComponent = calendarByComponent,
            calendarByPackage = calendarByPackage,
            calendarPrefixes = calendarPrefixes,
            onFallbackCalendarPrefix = { if (fallbackCalendarPrefix == null) fallbackCalendarPrefix = it },
            dynamicClocks = dynamicClocks,
            allDrawables = allDrawables,
            iconBacks = rawIconBacks,
            iconMasks = rawIconMasks,
            iconUpons = rawIconUpons,
            onScaleFactor = { scaleFactor = it },
        )
        if (!parsedMain && byComponent.isEmpty() && byPackage.isEmpty() && byShortcut.isEmpty() &&
            calendarByComponent.isEmpty() && calendarByPackage.isEmpty() &&
            fallbackCalendarPrefix == null && allDrawables.isEmpty() &&
            rawIconBacks.isEmpty() && rawIconMasks.isEmpty() && rawIconUpons.isEmpty()
        ) {
            return null
        }

        // Optional dark-mode appfilter inside the same pack (`appfilter_night.xml` / `appfilter_dark.xml`).
        val nightRes = getPackResourcesForNightMode(context, packPackage, nightMode = true) ?: res
        val nightByComponent = LinkedHashMap<String, String>()
        val nightByPackage = LinkedHashMap<String, String>()
        val nightByShortcut = LinkedHashMap<String, String>()
        val nightCalendarByComponent = LinkedHashMap<String, String>()
        val nightCalendarByPackage = LinkedHashMap<String, String>()
        val nightCalendarPrefixes = LinkedHashSet<String>()
        var nightFallbackCalendarPrefix: String? = null
        val nightDynamicClocks = LinkedHashMap<String, DynamicClockSpec>()
        parseAppFilterSource(
            context = context,
            res = nightRes,
            packPackage = packPackage,
            baseNames = listOf("appfilter_night", "appfilter_dark"),
            byComponent = nightByComponent,
            byPackage = nightByPackage,
            byShortcut = nightByShortcut,
            calendarByComponent = nightCalendarByComponent,
            calendarByPackage = nightCalendarByPackage,
            calendarPrefixes = nightCalendarPrefixes,
            onFallbackCalendarPrefix = { if (nightFallbackCalendarPrefix == null) nightFallbackCalendarPrefix = it },
            dynamicClocks = nightDynamicClocks,
            allDrawables = null,
            iconBacks = null,
            iconMasks = null,
            iconUpons = null,
            onScaleFactor = null,
        )

        fun drawableExists(name: String): Boolean = drawableExistsIn(res, packPackage, name)
        fun nightDrawableExists(name: String): Boolean = drawableExistsIn(nightRes, packPackage, name)

        val maskSpec = IconPackMaskSpec(
            iconBacks = rawIconBacks.filter(::drawableExists),
            iconMasks = rawIconMasks.filter(::drawableExists),
            iconUpons = rawIconUpons.filter(::drawableExists),
            scaleFactor = scaleFactor.coerceIn(0.2f, 1.5f),
        )

        // Detect zero-padded calendar naming (prefix_01..prefix_09) once per declared prefix.
        val zeroPaddedCalendarPrefixes = LinkedHashSet<String>()
        for (prefix in calendarPrefixes) {
            val hasUnpadded1 = drawableExists("${prefix}1")
            val isZeroPadded = !hasUnpadded1 && drawableExists("${prefix}01")
            if (isZeroPadded) zeroPaddedCalendarPrefixes.add(prefix)
            if (hasUnpadded1 || isZeroPadded) {
                val todayDrawable = if (today < 10 && isZeroPadded) {
                    String.format(Locale.US, "%s%02d", prefix, today)
                } else {
                    "$prefix$today"
                }
                allDrawables.add(todayDrawable)
            }
        }
        val nightZeroPaddedCalendarPrefixes = LinkedHashSet<String>()
        for (prefix in nightCalendarPrefixes) {
            val hasUnpadded1 = nightDrawableExists("${prefix}1")
            if (!hasUnpadded1 && nightDrawableExists("${prefix}01")) {
                nightZeroPaddedCalendarPrefixes.add(prefix)
            }
        }

        val built = IconPackCatalog(
            packageName = packPackage,
            byComponent = byComponent,
            byPackage = byPackage,
            byShortcut = byShortcut,
            calendarByComponent = calendarByComponent,
            calendarByPackage = calendarByPackage,
            calendarPrefixes = calendarPrefixes,
            zeroPaddedCalendarPrefixes = zeroPaddedCalendarPrefixes,
            nightZeroPaddedCalendarPrefixes = nightZeroPaddedCalendarPrefixes,
            fallbackCalendarPrefix = fallbackCalendarPrefix,
            dynamicClocks = dynamicClocks,
            maskSpec = maskSpec,
            nightByComponent = nightByComponent,
            nightByPackage = nightByPackage,
            nightByShortcut = nightByShortcut,
            nightCalendarByComponent = nightCalendarByComponent,
            nightCalendarByPackage = nightCalendarByPackage,
            nightFallbackCalendarPrefix = nightFallbackCalendarPrefix,
            nightDynamicClocks = nightDynamicClocks,
            allDrawables = allDrawables.sorted(),
        )
        if (cacheKey != null) {
            synchronized(catalogCacheLock) {
                catalogMemoryCache.entries.removeAll { it.key.packPackage == packPackage }
                catalogMemoryCache[cacheKey] = built
                while (catalogMemoryCache.size > 8) {
                    val oldest = catalogMemoryCache.entries.iterator().next().key
                    catalogMemoryCache.remove(oldest)
                }
            }
        }
        return built
    }

    private fun parseAppFilterSource(
        context: Context,
        res: Resources,
        packPackage: String,
        baseNames: List<String>,
        byComponent: MutableMap<String, String>,
        byPackage: MutableMap<String, String>,
        byShortcut: MutableMap<String, String>,
        calendarByComponent: MutableMap<String, String>,
        calendarByPackage: MutableMap<String, String>,
        calendarPrefixes: MutableSet<String>,
        onFallbackCalendarPrefix: (String) -> Unit,
        dynamicClocks: MutableMap<String, DynamicClockSpec>,
        allDrawables: MutableSet<String>?,
        iconBacks: MutableSet<String>?,
        iconMasks: MutableSet<String>?,
        iconUpons: MutableSet<String>?,
        onScaleFactor: ((Float) -> Unit)?,
    ): Boolean {
        for (baseName in baseNames) {
            var stream: InputStream? = null
            var xmlParser: android.content.res.XmlResourceParser? = null
            try {
                val xmlId = res.getIdentifier(baseName, "xml", packPackage)
                val parser: XmlPullParser = if (xmlId != 0) {
                    res.getXml(xmlId).also { xmlParser = it }
                } else {
                    val rawId = res.getIdentifier(baseName, "raw", packPackage)
                    stream = if (rawId != 0) {
                        res.openRawResource(rawId)
                    } else {
                        val packContext = context.createPackageContext(packPackage, 0)
                        runCatching { packContext.assets.open("$baseName.xml") }.getOrNull() ?: continue
                    }
                    XmlPullParserFactory.newInstance().newPullParser().apply {
                        setInput(stream, "utf-8")
                    }
                }
                var ev = parser.eventType
                while (ev != XmlPullParser.END_DOCUMENT) {
                    if (ev == XmlPullParser.START_TAG) {
                        val tag = parser.name.orEmpty()
                        when {
                            tag.equals("item", ignoreCase = true) -> {
                                val component = parser.getAttributeValue(null, "component")
                                val drawable = parser.getAttributeValue(null, "drawable")?.trim()
                                if (!drawable.isNullOrEmpty()) {
                                    allDrawables?.add(drawable)
                                    if (!component.isNullOrBlank()) {
                                        val matcher = componentPattern.matcher(component)
                                        if (matcher.find()) {
                                            val pkg = matcher.group(1).orEmpty()
                                            val cls = normalizeActivityName(pkg, matcher.group(2).orEmpty())
                                            if (pkg.isNotEmpty() && cls.isNotEmpty()) {
                                                byComponent.putIfAbsent("$pkg/$cls", drawable)
                                                byPackage.putIfAbsent(pkg, drawable)
                                            }
                                        } else {
                                            val scMatcher = shortcutPattern.matcher(component)
                                            if (scMatcher.find()) {
                                                val pkg = scMatcher.group(1).orEmpty().trim()
                                                val scId = scMatcher.group(2).orEmpty().trim()
                                                if (pkg.isNotEmpty() && scId.isNotEmpty()) {
                                                    byShortcut.putIfAbsent(homeShortcutEntryKey(pkg, scId), drawable)
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                            tag.equals("calendar", ignoreCase = true) -> {
                                val component = parser.getAttributeValue(null, "component")?.trim()
                                val prefix = parser.getAttributeValue(null, "prefix")?.trim()
                                if (!prefix.isNullOrEmpty() && !component.isNullOrEmpty()) {
                                    calendarPrefixes.add(prefix)
                                    if (component.equals(":CALENDAR", ignoreCase = true)) {
                                        onFallbackCalendarPrefix(prefix)
                                    } else {
                                        val matcher = componentPattern.matcher(component)
                                        if (matcher.find()) {
                                            val pkg = matcher.group(1).orEmpty()
                                            val cls = normalizeActivityName(pkg, matcher.group(2).orEmpty())
                                            if (pkg.isNotEmpty() && cls.isNotEmpty()) {
                                                calendarByComponent.putIfAbsent("$pkg/$cls", prefix)
                                                calendarByPackage.putIfAbsent(pkg, prefix)
                                            }
                                        }
                                    }
                                }
                            }
                            tag.equals("dynamic-clock", ignoreCase = true) -> {
                                val drawable = parser.getAttributeValue(null, "drawable")?.trim()
                                if (!drawable.isNullOrEmpty()) {
                                    val hourIdx = parser.getAttributeValue(null, "hourLayerIndex")?.trim()?.toIntOrNull() ?: -1
                                    val minIdx = parser.getAttributeValue(null, "minuteLayerIndex")?.trim()?.toIntOrNull() ?: -1
                                    val secIdx = parser.getAttributeValue(null, "secondLayerIndex")?.trim()?.toIntOrNull() ?: -1
                                    if (hourIdx >= 0 || minIdx >= 0 || secIdx >= 0) {
                                        dynamicClocks.putIfAbsent(
                                            drawable,
                                            DynamicClockSpec(
                                                drawable = drawable,
                                                hourLayerIndex = hourIdx,
                                                minuteLayerIndex = minIdx,
                                                secondLayerIndex = secIdx,
                                                defaultHour = parser.getAttributeValue(null, "defaultHour")?.trim()?.toIntOrNull() ?: 0,
                                                defaultMinute = parser.getAttributeValue(null, "defaultMinute")?.trim()?.toIntOrNull() ?: 0,
                                                defaultSecond = parser.getAttributeValue(null, "defaultSecond")?.trim()?.toIntOrNull() ?: 0,
                                            ),
                                        )
                                    }
                                }
                            }
                            tag.equals("iconback", ignoreCase = true) && iconBacks != null -> {
                                collectMaskAttributeDrawables(parser, iconBacks)
                            }
                            tag.equals("iconmask", ignoreCase = true) && iconMasks != null -> {
                                collectMaskAttributeDrawables(parser, iconMasks)
                            }
                            tag.equals("iconupon", ignoreCase = true) && iconUpons != null -> {
                                collectMaskAttributeDrawables(parser, iconUpons)
                            }
                            tag.equals("scale", ignoreCase = true) && onScaleFactor != null -> {
                                val parsedScale = parser.getAttributeValue(null, "factor")?.trim()?.toFloatOrNull()
                                if (parsedScale != null && parsedScale.isFinite() && parsedScale > 0f) {
                                    onScaleFactor(parsedScale.coerceIn(0.2f, 1.5f))
                                }
                            }
                        }
                    }
                    ev = parser.next()
                }
                return true
            } catch (_: Exception) {
                // Try next candidate source if parsing failed.
            } finally {
                runCatching { xmlParser?.close() }
                runCatching { stream?.close() }
            }
        }
        return false
    }

    private fun collectMaskAttributeDrawables(parser: XmlPullParser, out: MutableSet<String>) {
        val count = parser.attributeCount
        if (count <= 0) return
        val entries = ArrayList<Pair<String, String>>(count)
        for (i in 0 until count) {
            val name = parser.getAttributeName(i)?.trim().orEmpty()
            val value = parser.getAttributeValue(i)?.trim().orEmpty()
            if (value.isEmpty() || name.startsWith("xmlns", ignoreCase = true)) continue
            entries += name to value
        }
        // Sort img1, img2, ..., img10 numerically so variant order is deterministic.
        entries.sortWith(
            Comparator { a, b ->
                val aNum = a.first.takeLastWhile { it.isDigit() }.toIntOrNull()
                val bNum = b.first.takeLastWhile { it.isDigit() }.toIntOrNull()
                val aPrefix = a.first.dropLastWhile { it.isDigit() }
                val bPrefix = b.first.dropLastWhile { it.isDigit() }
                val prefixCmp = aPrefix.compareTo(bPrefix)
                if (prefixCmp != 0) prefixCmp
                else if (aNum != null && bNum != null) aNum.compareTo(bNum)
                else a.first.compareTo(b.first)
            },
        )
        for ((_, value) in entries) {
            out.add(value)
        }
    }

    internal fun getPackResourcesForNightMode(
        context: Context,
        packPackage: String,
        nightMode: Boolean,
    ): Resources? {
        if (packPackage.isBlank()) return null
        return runCatching {
            val pkgContext = context.createPackageContext(packPackage, 0)
            val cfg = Configuration(pkgContext.resources.configuration).apply {
                uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or
                    if (nightMode) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
            }
            pkgContext.createConfigurationContext(cfg).resources
        }.getOrElse {
            runCatching { context.packageManager.getResourcesForApplication(packPackage) }.getOrNull()
        }
    }

    internal fun hasDistinctNativeNightAssetPath(
        dayRes: Resources,
        nightRes: Resources,
        packPackage: String,
        drawableName: String,
    ): Boolean {
        if (packPackage.isBlank() || drawableName.isBlank()) return false
        return runCatching {
            var id = dayRes.getIdentifier(drawableName, "drawable", packPackage)
            if (id == 0) id = dayRes.getIdentifier(drawableName, "mipmap", packPackage)
            if (id == 0) return false
            val dayTv = TypedValue()
            val nightTv = TypedValue()
            dayRes.getValue(id, dayTv, true)
            nightRes.getValue(id, nightTv, true)
            nightTv.resourceId != dayTv.resourceId ||
                nightTv.string?.toString().orEmpty() != dayTv.string?.toString().orEmpty()
        }.getOrDefault(false)
    }

    private fun drawableExistsIn(res: Resources, packPackage: String, name: String): Boolean =
        name.isNotBlank() && (
            res.getIdentifier(name, "drawable", packPackage) != 0 ||
                res.getIdentifier(name, "mipmap", packPackage) != 0
            )

    /**
     * Loads a pack's native Android `-night` drawable (`drawable-night-*` or `values-night` XML)
     * as a [Bitmap] when it genuinely differs from the daytime resource, avoiding PNG encode/decode
     * roundtrips in UI previews. Returns `null` when the pack has no distinct dark variant.
     */
    internal fun resolveNativeNightPackBitmap(
        dayRes: Resources,
        nightRes: Resources,
        packPackage: String,
        drawableName: String,
        sizePx: Int,
        densityDpi: Int = 480,
    ): Bitmap? {
        if (packPackage.isBlank() || drawableName.isBlank()) return null
        var id = dayRes.getIdentifier(drawableName, "drawable", packPackage)
        if (id == 0) id = dayRes.getIdentifier(drawableName, "mipmap", packPackage)
        if (id == 0) return null

        val dayTv = TypedValue()
        val nightTv = TypedValue()
        val resolved = runCatching {
            dayRes.getValue(id, dayTv, true)
            nightRes.getValue(id, nightTv, true)
            true
        }.getOrDefault(false)
        if (!resolved) return null

        val dayPath = dayTv.string?.toString().orEmpty()
        val nightPath = nightTv.string?.toString().orEmpty()
        val pathDiffers = nightTv.resourceId != dayTv.resourceId || nightPath != dayPath
        if (pathDiffers) {
            return loadPackBitmap(nightRes, packPackage, drawableName, sizePx, densityDpi)
        }

        val maybeThemeSensitive = nightPath.endsWith(".xml", ignoreCase = true) ||
            (nightTv.changingConfigurations and ActivityInfo.CONFIG_UI_MODE) != 0
        if (!maybeThemeSensitive) return null

        val nightBmp = loadPackBitmap(nightRes, packPackage, drawableName, sizePx, densityDpi) ?: return null
        val dayBmp = loadPackBitmap(dayRes, packPackage, drawableName, sizePx, densityDpi)
        if (dayBmp == null) {
            nightBmp.recycle()
            return null
        }
        val identical = try {
            nightBmp.sameAs(dayBmp)
        } finally {
            dayBmp.recycle()
        }
        if (identical) {
            nightBmp.recycle()
            return null
        }
        return nightBmp
    }

    /**
     * Resolves a pack's native Android `-night` resource (`drawable-night-*` or `values-night` XML)
     * when it genuinely differs from the daytime resource, returning encoded PNG bytes rendered with
     * `nightDimPercent = null` (no artificial brightness dimming). Returns `null` when the pack has
     * no dedicated dark variant for [drawableName].
     */
    internal fun resolveNativeNightPackIconBytes(
        dayRes: Resources,
        nightRes: Resources,
        packPackage: String,
        drawableName: String,
        sizePx: Int,
        globalParams: HomeCustomIconRenderParams,
        overrideParams: HomeIconAppOverride?,
        canPassthrough: Boolean,
        daySourceForCompare: Bitmap? = null,
        densityDpi: Int = 480,
    ): ByteArray? {
        if (packPackage.isBlank() || drawableName.isBlank()) return null
        var id = dayRes.getIdentifier(drawableName, "drawable", packPackage)
        if (id == 0) id = dayRes.getIdentifier(drawableName, "mipmap", packPackage)
        if (id == 0) return null

        val dayTv = TypedValue()
        val nightTv = TypedValue()
        val resolved = runCatching {
            dayRes.getValue(id, dayTv, true)
            nightRes.getValue(id, nightTv, true)
            true
        }.getOrDefault(false)
        if (!resolved) return null

        val dayPath = dayTv.string?.toString().orEmpty()
        val nightPath = nightTv.string?.toString().orEmpty()
        val pathDiffers = nightTv.resourceId != dayTv.resourceId || nightPath != dayPath
        if (pathDiffers) {
            if (canPassthrough) {
                tryReadRawSquarePngBytes(nightRes, packPackage, drawableName, sizePx)?.let { return it }
            }
            val loaded = loadPackSourceBitmap(nightRes, packPackage, drawableName, sizePx, densityDpi) ?: return null
            val (nightRaw, shouldRecycle) = loaded
            return try {
                val rendered = renderCustomIconBitmap(
                    source = nightRaw,
                    globalParams = globalParams,
                    appOverride = overrideParams,
                    overrideSizePx = sizePx,
                    nightDimPercent = null,
                )
                try {
                    bitmapToPng(rendered)
                } finally {
                    rendered.recycle()
                }
            } finally {
                if (shouldRecycle) nightRaw.recycle()
            }
        }

        val maybeThemeSensitive = nightPath.endsWith(".xml", ignoreCase = true) ||
            (nightTv.changingConfigurations and ActivityInfo.CONFIG_UI_MODE) != 0
        if (!maybeThemeSensitive) return null

        val nightBmp = loadPackBitmap(nightRes, packPackage, drawableName, sizePx, densityDpi) ?: return null
        var ownedDayBmp: Bitmap? = null
        return try {
            val compareDay = if (daySourceForCompare != null &&
                daySourceForCompare.width == nightBmp.width &&
                daySourceForCompare.height == nightBmp.height
            ) {
                daySourceForCompare
            } else {
                loadPackBitmap(dayRes, packPackage, drawableName, sizePx, densityDpi).also { ownedDayBmp = it }
            } ?: return null
            if (nightBmp.sameAs(compareDay)) return null
            val rendered = renderCustomIconBitmap(
                source = nightBmp,
                globalParams = globalParams,
                appOverride = overrideParams,
                overrideSizePx = sizePx,
                nightDimPercent = null,
            )
            try {
                bitmapToPng(rendered)
            } finally {
                rendered.recycle()
            }
        } finally {
            ownedDayBmp?.recycle()
            nightBmp.recycle()
        }
    }

    private data class LoadedPackMaskAssets(
        val backs: List<Bitmap>,
        val masks: List<Pair<Bitmap, Boolean>>, // (bitmap, useDstIn)
        val upons: List<Bitmap>,
        val scaleFactor: Float,
    ) {
        val isUsable: Boolean
            get() = backs.isNotEmpty() || masks.isNotEmpty() || upons.isNotEmpty()

        fun recycle() {
            backs.forEach { if (!it.isRecycled) it.recycle() }
            masks.forEach { (bmp, _) -> if (!bmp.isRecycled) bmp.recycle() }
            upons.forEach { if (!it.isRecycled) it.recycle() }
        }
    }

    private fun loadIconPackMaskAssets(
        res: Resources,
        packPackage: String,
        spec: IconPackMaskSpec,
        sizePx: Int,
        densityDpi: Int = 480,
    ): LoadedPackMaskAssets? {
        if (!spec.hasMaskAssets) return null
        val backs = ArrayList<Bitmap>(spec.iconBacks.size)
        val masks = ArrayList<Pair<Bitmap, Boolean>>(spec.iconMasks.size)
        val upons = ArrayList<Bitmap>(spec.iconUpons.size)
        try {
            for (name in spec.iconBacks) {
                loadPackBitmap(res, packPackage, name, sizePx, densityDpi)?.let { backs += it }
            }
            for (name in spec.iconMasks) {
                loadPackBitmap(res, packPackage, name, sizePx, densityDpi)?.let { bmp ->
                    masks += bmp to detectIconMaskUsesDstIn(bmp)
                }
            }
            for (name in spec.iconUpons) {
                loadPackBitmap(res, packPackage, name, sizePx, densityDpi)?.let { upons += it }
            }
            val loaded = LoadedPackMaskAssets(backs, masks, upons, spec.scaleFactor)
            if (!loaded.isUsable) {
                loaded.recycle()
                return null
            }
            return loaded
        } catch (t: Throwable) {
            backs.forEach { it.recycle() }
            masks.forEach { it.first.recycle() }
            upons.forEach { it.recycle() }
            throw t
        }
    }

    /**
     * Standard ADW/Nova/CandyBar `<iconmask>` PNGs are inverted masks (opaque outside, transparent
     * center window -> `DST_OUT`). If a pack supplies a positive mask (transparent corners, opaque
     * center -> `DST_IN`), auto-detect it so icons are never erased blank.
     */
    private fun detectIconMaskUsesDstIn(mask: Bitmap): Boolean {
        val w = mask.width
        val h = mask.height
        if (w < 4 || h < 4) return false
        val cornerAlphaAvg = (
            (mask.getPixel(0, 0) ushr 24) +
                (mask.getPixel(w - 1, 0) ushr 24) +
                (mask.getPixel(0, h - 1) ushr 24) +
                (mask.getPixel(w - 1, h - 1) ushr 24)
            ) / 4
        val centerAlpha = mask.getPixel(w / 2, h / 2) ushr 24
        return centerAlpha >= 200 && cornerAlphaAvg <= 55
    }

    private fun stableMaskVariantIndex(key: String): Int {
        var hash = 0x811c9dc5.toInt()
        for (b in key.toByteArray(Charsets.UTF_8)) {
            hash = (hash xor (b.toInt() and 0xFF)) * 0x01000193
        }
        return hash and 0x7FFFFFFF
    }

    private fun composeIconPackMaskedBitmap(
        sourceIcon: Bitmap,
        assets: LoadedPackMaskAssets,
        variantKey: String,
        sizePx: Int,
    ): Bitmap {
        val out = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val fullRect = Rect(0, 0, sizePx, sizePx)
        val drawPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        val seed = stableMaskVariantIndex(variantKey)

        if (assets.backs.isNotEmpty()) {
            canvas.drawBitmap(assets.backs[seed % assets.backs.size], null, fullRect, drawPaint)
        }

        val iconLayerSave = canvas.saveLayer(0f, 0f, sizePx.toFloat(), sizePx.toFloat(), null)
        val scaledSpan = (sizePx * assets.scaleFactor).coerceAtLeast(1f)
        val inset = (sizePx - scaledSpan) / 2f
        val dstRect = RectF(inset, inset, inset + scaledSpan, inset + scaledSpan)
        canvas.drawBitmap(sourceIcon, null, dstRect, drawPaint)

        if (assets.masks.isNotEmpty()) {
            val (maskBmp, useDstIn) = assets.masks[seed % assets.masks.size]
            val maskPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
                xfermode = PorterDuffXfermode(if (useDstIn) PorterDuff.Mode.DST_IN else PorterDuff.Mode.DST_OUT)
            }
            canvas.drawBitmap(maskBmp, null, fullRect, maskPaint)
        }
        canvas.restoreToCount(iconLayerSave)

        if (assets.upons.isNotEmpty()) {
            canvas.drawBitmap(assets.upons[seed % assets.upons.size], null, fullRect, drawPaint)
        }
        return out
    }

    /**
     * Loads the target app's raw APK icon resource directly from its own [Resources] so HyperOS's
     * `/data/system/theme/icons` overlay does not double-mask already-styled icons on re-apply.
     */
    private fun loadRawAppIconBitmapForMask(
        context: Context,
        packageName: String,
        activityName: String,
        sizePx: Int,
        fullBleedAdaptive: Boolean,
        densityDpi: Int = 480,
    ): Bitmap? {
        val pm = context.packageManager
        val normalizedActivity = normalizeActivityName(packageName, activityName)
        val rawDrawable = runCatching {
            val iconRes = if (normalizedActivity.isNotEmpty()) {
                runCatching {
                    pm.getActivityInfo(
                        ComponentName(packageName, normalizedActivity),
                        PackageManager.ComponentInfoFlags.of(0L),
                    ).iconResource
                }.getOrDefault(0)
            } else {
                0
            }.let { actIcon ->
                if (actIcon != 0) actIcon
                else runCatching {
                    pm.getApplicationInfo(packageName, PackageManager.ApplicationInfoFlags.of(0L)).icon
                }.getOrDefault(0)
            }
            if (iconRes != 0) {
                val appRes = pm.getResourcesForApplication(packageName)
                appRes.getDrawableForDensity(iconRes, densityDpi, null) ?: appRes.getDrawable(iconRes, null)
            } else {
                null
            }
        }.getOrNull() ?: runCatching {
            if (normalizedActivity.isNotEmpty()) {
                runCatching { pm.getActivityIcon(ComponentName(packageName, normalizedActivity)) }.getOrNull()
            } else {
                null
            } ?: pm.getApplicationIcon(packageName)
        }.getOrNull() ?: return null

        if (fullBleedAdaptive && rawDrawable is AdaptiveIconDrawable) {
            val target = sizePx.coerceIn(32, 1024)
            val bitmap = Bitmap.createBitmap(target, target, Bitmap.Config.ARGB_8888)
            try {
                val canvas = Canvas(bitmap)
                val cloned = (rawDrawable.constantState?.newDrawable()?.mutate() as? AdaptiveIconDrawable) ?: rawDrawable
                val inset = (target * 0.25f).roundToInt()
                val fullBounds = Rect(-inset, -inset, target + inset, target + inset)
                cloned.background?.let { bg ->
                    bg.bounds = fullBounds
                    bg.draw(canvas)
                }
                cloned.foreground?.let { fg ->
                    fg.bounds = fullBounds
                    fg.draw(canvas)
                }
                return bitmap
            } catch (_: Throwable) {
                bitmap.recycle()
                return null
            }
        }
        return runCatching { drawableToBitmap(rawDrawable, sizePx) }.getOrNull()
    }

    fun loadPackNightPreviewBitmap(
        context: Context,
        settings: HomeCustomIconSettings,
        basePackPackage: String,
        baseDrawableName: String,
        appPackage: String = "",
        activityName: String = "",
        sizePx: Int = 192,
    ): Bitmap? {
        if (!settings.writeNightModeIcons || !settings.useIconPackNightIcons) return null
        val densityDpi = context.resources.displayMetrics.densityDpi.coerceAtLeast(480)
        val nightPackPkg = settings.nightIconPackPackage.trim()
        if (nightPackPkg.isNotBlank() && nightPackPkg != basePackPackage) {
            val nightRes = getPackResourcesForNightMode(context, nightPackPkg, nightMode = true)
            if (nightRes != null) {
                val nightCatalog = loadIconPackCatalog(context, nightPackPkg)
                val resolvedName = when {
                    appPackage.isNotBlank() && nightCatalog != null ->
                        nightCatalog.resolveDrawable(appPackage, activityName, settings.preferActivityMatch)
                            ?: baseDrawableName.takeIf { drawableExistsIn(nightRes, nightPackPkg, it) }
                    baseDrawableName.isNotBlank() ->
                        baseDrawableName.takeIf { drawableExistsIn(nightRes, nightPackPkg, it) }
                    else -> null
                }
                if (!resolvedName.isNullOrBlank()) {
                    loadPackBitmap(nightRes, nightPackPkg, resolvedName, sizePx, densityDpi)?.let { return it }
                }
            }
        }
        if (basePackPackage.isNotBlank()) {
            val dayRes = getPackResourcesForNightMode(context, basePackPackage, nightMode = false)
            val nightRes = getPackResourcesForNightMode(context, basePackPackage, nightMode = true)
            if (dayRes != null && nightRes != null) {
                val catalog = loadIconPackCatalog(context, basePackPackage)
                if (appPackage.isNotBlank() && catalog != null) {
                    val altName = catalog.resolveNightDrawable(appPackage, activityName, settings.preferActivityMatch)
                    if (!altName.isNullOrBlank()) {
                        loadPackBitmap(nightRes, basePackPackage, altName, sizePx, densityDpi)?.let { return it }
                    }
                }
                if (baseDrawableName.isNotBlank()) {
                    return resolveNativeNightPackBitmap(
                        dayRes = dayRes,
                        nightRes = nightRes,
                        packPackage = basePackPackage,
                        drawableName = baseDrawableName,
                        sizePx = sizePx,
                        densityDpi = densityDpi,
                    )
                }
            }
        }
        return null
    }

    internal fun isIdentityRenderParams(
        globalParams: HomeCustomIconRenderParams,
        appOverride: HomeIconAppOverride?,
    ): Boolean {
        val ov = if (appOverride?.enabled == true) appOverride else null
        val scalePct = ov?.scalePercent ?: globalParams.scalePercent
        val paddingPct = ov?.paddingPercent ?: globalParams.paddingPercent
        val offsetXPct = ov?.offsetXPercent ?: globalParams.offsetXPercent
        val offsetYPct = ov?.offsetYPercent ?: globalParams.offsetYPercent
        val rotationDeg = ov?.rotationDegrees ?: globalParams.rotationDegrees
        val shapeMode = ov?.shapeMode ?: globalParams.shapeMode
        val bgEnabled = ov?.backgroundEnabled ?: globalParams.backgroundEnabled
        val brightness = ov?.brightness ?: globalParams.brightness
        val contrastPct = ov?.contrastPercent ?: globalParams.contrastPercent
        val saturationPct = ov?.saturationPercent ?: globalParams.saturationPercent
        return scalePct == 100 &&
            paddingPct == 0 &&
            offsetXPct == 0 &&
            offsetYPct == 0 &&
            rotationDeg == 0 &&
            shapeMode == HomeIconShapeMode.ORIGINAL &&
            !bgEnabled &&
            !globalParams.borderEnabled &&
            !globalParams.shadowEnabled &&
            brightness == 0 &&
            contrastPct == 100 &&
            saturationPct == 100 &&
            globalParams.hueDegrees == 0 &&
            globalParams.opacityPercent == 100 &&
            !(globalParams.tintEnabled && globalParams.tintStrengthPercent > 0) &&
            !globalParams.grayscale
    }

    /**
     * Fast path for standard square raster `.png` icon pack resources when no transform/color
     * adjustments are active: reads the original PNG bytes directly without decoding/re-encoding.
     */
    internal fun tryReadRawSquarePngBytes(
        res: Resources,
        packPackage: String,
        drawableName: String,
        maxSizePx: Int,
    ): ByteArray? {
        if (packPackage.isBlank() || drawableName.isBlank()) return null
        return runCatching {
            var id = res.getIdentifier(drawableName, "drawable", packPackage)
            if (id == 0) id = res.getIdentifier(drawableName, "mipmap", packPackage)
            if (id == 0) return null
            val tv = TypedValue()
            res.getValue(id, tv, true)
            val assetPath = tv.string?.toString().orEmpty()
            if (!assetPath.endsWith(".png", ignoreCase = true) ||
                assetPath.endsWith(".9.png", ignoreCase = true)
            ) {
                return null
            }
            val bytes = res.openRawResource(id).use { it.readBytes() }
            if (!isValidSquarePngBytes(bytes, minSizePx = 128, maxSizePx = maxSizePx)) return null
            bytes
        }.getOrNull()
    }

    private fun isValidSquarePngBytes(bytes: ByteArray, minSizePx: Int, maxSizePx: Int): Boolean {
        if (bytes.size < 33 || bytes.size > 4 * 1024 * 1024) return false
        // 8-byte PNG signature: 89 50 4E 47 0D 0A 1A 0A
        if (bytes[0] != 0x89.toByte() || bytes[1] != 0x50.toByte() ||
            bytes[2] != 0x4E.toByte() || bytes[3] != 0x47.toByte() ||
            bytes[4] != 0x0D.toByte() || bytes[5] != 0x0A.toByte() ||
            bytes[6] != 0x1A.toByte() || bytes[7] != 0x0A.toByte()
        ) {
            return false
        }
        // First chunk must be IHDR ("IHDR" at bytes 12..15)
        if (bytes[12] != 0x49.toByte() || bytes[13] != 0x48.toByte() ||
            bytes[14] != 0x44.toByte() || bytes[15] != 0x52.toByte()
        ) {
            return false
        }
        val width = ((bytes[16].toInt() and 0xFF) shl 24) or
            ((bytes[17].toInt() and 0xFF) shl 16) or
            ((bytes[18].toInt() and 0xFF) shl 8) or
            (bytes[19].toInt() and 0xFF)
        val height = ((bytes[20].toInt() and 0xFF) shl 24) or
            ((bytes[21].toInt() and 0xFF) shl 16) or
            ((bytes[22].toInt() and 0xFF) shl 8) or
            (bytes[23].toInt() and 0xFF)
        return width == height && width in minSizePx..maxSizePx
    }

    /**
     * Loads a drawable's source bitmap while avoiding an extra copy for standard [BitmapDrawable]s.
     * Returns `(bitmap, shouldRecycle)` — callers must only recycle when `shouldRecycle` is true.
     */
    internal fun loadPackSourceBitmap(
        res: Resources,
        packPackage: String,
        drawableName: String,
        sizePx: Int = 192,
        densityDpi: Int = 480,
    ): Pair<Bitmap, Boolean>? {
        if (packPackage.isBlank() || drawableName.isBlank()) return null
        val id = runCatching {
            var resId = res.getIdentifier(drawableName, "drawable", packPackage)
            if (resId == 0) resId = res.getIdentifier(drawableName, "mipmap", packPackage)
            resId
        }.getOrDefault(0)
        if (id == 0) return null
        // XML `<bitmap android:tint=...>` sets `mBlendModeFilter` (not `getColorFilter()`) and may
        // carry gravity/tileMode attributes, so only use the zero-copy BitmapDrawable shortcut for
        // direct non-XML raster resources backed by a software bitmap.
        val isXml = runCatching {
            val tv = TypedValue()
            runCatching { res.getValueForDensity(id, densityDpi, tv, true) }
                .onFailure { res.getValue(id, tv, true) }
            tv.string?.toString().orEmpty().endsWith(".xml", ignoreCase = true)
        }.getOrDefault(true)
        val d = runCatching {
            res.getDrawableForDensity(id, densityDpi, null) ?: res.getDrawable(id, null)
        }.getOrNull() ?: return null
        if (!isXml && d is BitmapDrawable) {
            val bmp = d.bitmap
            if (bmp != null && !bmp.isRecycled && bmp.config != Bitmap.Config.HARDWARE &&
                d.alpha == 255 && d.colorFilter == null
            ) {
                return bmp to false
            }
        }
        return drawableToBitmap(d, sizePx) to true
    }

    internal fun loadPackDrawable(
        res: Resources,
        packPackage: String,
        drawableName: String,
        densityDpi: Int = 480,
    ): Drawable? {
        if (packPackage.isBlank() || drawableName.isBlank()) return null
        return runCatching {
            var id = res.getIdentifier(drawableName, "drawable", packPackage)
            if (id == 0) id = res.getIdentifier(drawableName, "mipmap", packPackage)
            if (id == 0) return null
            res.getDrawableForDensity(id, densityDpi, null) ?: res.getDrawable(id, null)
        }.getOrNull()
    }

    fun loadPackDrawable(
        context: Context,
        packPackage: String,
        drawableName: String,
        densityDpi: Int = 480,
    ): Drawable? {
        if (packPackage.isBlank() || drawableName.isBlank()) return null
        val res = getPackResourcesForNightMode(context, packPackage, nightMode = false) ?: return null
        return loadPackDrawable(res, packPackage, drawableName, densityDpi)
    }

    internal fun loadPackBitmap(
        res: Resources,
        packPackage: String,
        drawableName: String,
        sizePx: Int = 192,
        densityDpi: Int = 480,
    ): Bitmap? {
        val d = loadPackDrawable(res, packPackage, drawableName, densityDpi) ?: return null
        return drawableToBitmap(d, sizePx)
    }

    fun loadPackBitmap(
        context: Context,
        packPackage: String,
        drawableName: String,
        sizePx: Int = 192,
        densityDpi: Int = 480,
    ): Bitmap? {
        val d = loadPackDrawable(context, packPackage, drawableName, densityDpi) ?: return null
        return drawableToBitmap(d, sizePx)
    }

    fun loadAppSystemBitmap(
        context: Context,
        packageName: String,
        sizePx: Int = 192,
        activityName: String = "",
    ): Bitmap? {
        return runCatching {
            val pm = context.packageManager
            val normalizedActivity = normalizeActivityName(packageName, activityName)
            val drawable = if (normalizedActivity.isNotEmpty()) {
                runCatching { pm.getActivityIcon(ComponentName(packageName, normalizedActivity)) }.getOrNull()
            } else {
                null
            } ?: pm.getApplicationIcon(packageName)
            drawableToBitmap(drawable, sizePx)
        }.getOrNull()
    }

    fun syncAppsWithIconPack(
        apps: List<HomeCustomAppIconEntry>,
        packEnabled: Boolean,
        catalog: IconPackCatalog?,
        preferActivity: Boolean,
    ): List<HomeCustomAppIconEntry> {
        if (!packEnabled || catalog == null) {
            return apps.map { entry ->
                // Preserve manually assigned per-app icon pack icons even when global icon pack is off.
                if (entry.selectionType == HomeIconSelectionType.ICON_PACK && entry.packAutoSelected) {
                    val hasValidCustom = entry.selectedCustomImageId.isNotBlank() &&
                        entry.customImages.any { it.id == entry.selectedCustomImageId }
                    entry.copy(
                        selectionType = if (hasValidCustom) HomeIconSelectionType.CUSTOM_IMAGE else HomeIconSelectionType.SYSTEM,
                        packAutoSelected = false,
                    )
                } else {
                    entry
                }
            }
        }

        val drawableSet = catalog.allDrawables.toHashSet()
        return apps.map { entry ->
            val matched = catalog.resolveDrawable(entry.packageName, entry.activityName, preferActivity)
            if (matched != null) {
                entry.copy(
                    selectionType = HomeIconSelectionType.ICON_PACK,
                    selectedPackPackage = catalog.packageName,
                    selectedPackDrawable = matched,
                    packAutoSelected = true,
                )
            } else if (entry.selectionType == HomeIconSelectionType.ICON_PACK && entry.packAutoSelected) {
                if (entry.selectedPackDrawable.isNotBlank() && entry.selectedPackDrawable in drawableSet) {
                    entry.copy(selectedPackPackage = catalog.packageName)
                } else {
                    val hasValidCustom = entry.selectedCustomImageId.isNotBlank() &&
                        entry.customImages.any { it.id == entry.selectedCustomImageId }
                    entry.copy(
                        selectionType = if (hasValidCustom) HomeIconSelectionType.CUSTOM_IMAGE else HomeIconSelectionType.SYSTEM,
                        selectedPackPackage = "",
                        selectedPackDrawable = "",
                        packAutoSelected = false,
                    )
                }
            } else {
                entry
            }
        }
    }

    fun syncShortcutsWithIconPack(
        shortcuts: List<HomeCustomShortcutIconEntry>,
        packEnabled: Boolean,
        catalog: IconPackCatalog?,
        preferActivity: Boolean,
        launchablePackages: Set<String> = emptySet(),
    ): List<HomeCustomShortcutIconEntry> {
        if (!packEnabled || catalog == null) {
            return shortcuts.map { entry ->
                if (entry.selectionType == HomeIconSelectionType.ICON_PACK && entry.packAutoSelected) {
                    val hasValidCustom = entry.selectedCustomImageId.isNotBlank() &&
                        entry.customImages.any { it.id == entry.selectedCustomImageId }
                    entry.copy(
                        selectionType = if (hasValidCustom) HomeIconSelectionType.CUSTOM_IMAGE else HomeIconSelectionType.SYSTEM,
                        packAutoSelected = false,
                    )
                } else {
                    entry
                }
            }
        }

        val drawableSet = catalog.allDrawables.toHashSet()
        return shortcuts.map { entry ->
            val allowPkgFallback = entry.packageName !in launchablePackages || !preferActivity
            val matched = catalog.resolveShortcutDrawable(
                packageName = entry.packageName,
                shortcutId = entry.shortcutId,
                targetActivity = entry.targetActivity,
                allowPackageFallback = allowPkgFallback,
                preferActivity = preferActivity,
            )
            if (matched != null) {
                entry.copy(
                    selectionType = HomeIconSelectionType.ICON_PACK,
                    selectedPackPackage = catalog.packageName,
                    selectedPackDrawable = matched,
                    packAutoSelected = true,
                )
            } else if (entry.selectionType == HomeIconSelectionType.ICON_PACK && entry.packAutoSelected) {
                if (entry.selectedPackDrawable.isNotBlank() && entry.selectedPackDrawable in drawableSet) {
                    entry.copy(selectedPackPackage = catalog.packageName)
                } else {
                    val hasValidCustom = entry.selectedCustomImageId.isNotBlank() &&
                        entry.customImages.any { it.id == entry.selectedCustomImageId }
                    entry.copy(
                        selectionType = if (hasValidCustom) HomeIconSelectionType.CUSTOM_IMAGE else HomeIconSelectionType.SYSTEM,
                        selectedPackPackage = "",
                        selectedPackDrawable = "",
                        packAutoSelected = false,
                    )
                }
            } else {
                entry
            }
        }
    }

    fun drawableToBitmap(drawable: Drawable, sizePx: Int): Bitmap {
        val target = sizePx.coerceIn(32, 1024)
        val bitmap = Bitmap.createBitmap(target, target, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val mutated = drawable.constantState?.newDrawable()?.mutate() ?: drawable
        mutated.setBounds(0, 0, target, target)
        mutated.draw(canvas)
        return bitmap
    }

    fun renderCustomIconBitmap(
        source: Bitmap,
        globalParams: HomeCustomIconRenderParams,
        appOverride: HomeIconAppOverride? = null,
        overrideSizePx: Int? = null,
        nightDimPercent: Int? = null,
        isOverlayLayer: Boolean = false,
    ): Bitmap {
        val ov = if (appOverride?.enabled == true) appOverride else null
        val size = (overrideSizePx ?: globalParams.outputSizePx).coerceIn(48, 1024)
        val scalePct = ov?.scalePercent ?: globalParams.scalePercent
        val paddingPct = ov?.paddingPercent ?: globalParams.paddingPercent
        val offsetXPct = ov?.offsetXPercent ?: globalParams.offsetXPercent
        val offsetYPct = ov?.offsetYPercent ?: globalParams.offsetYPercent
        val rotationDeg = ov?.rotationDegrees ?: globalParams.rotationDegrees
        val fitMode = globalParams.fitMode
        val shapeMode = ov?.shapeMode ?: globalParams.shapeMode
        val cornerRadiusPct = if (ov != null && ov.cornerRadiusPercent >= 0) ov.cornerRadiusPercent else globalParams.cornerRadiusPercent
        val bgEnabled = ov?.backgroundEnabled ?: globalParams.backgroundEnabled
        val bgColor = ov?.backgroundColor ?: globalParams.backgroundColor
        val borderEnabled = globalParams.borderEnabled
        val borderWidthPct = globalParams.borderWidthPercent
        val borderColor = globalParams.borderColor
        val shadowEnabled = globalParams.shadowEnabled
        val shadowRadiusPct = globalParams.shadowRadiusPercent
        val shadowAlphaPct = globalParams.shadowAlphaPercent
        val brightness = ov?.brightness ?: globalParams.brightness
        val contrastPct = ov?.contrastPercent ?: globalParams.contrastPercent
        val saturationPct = ov?.saturationPercent ?: globalParams.saturationPercent
        val hueDeg = globalParams.hueDegrees
        val opacityPct = globalParams.opacityPercent
        val tintEnabled = globalParams.tintEnabled
        val tintColor = globalParams.tintColor
        val tintStrengthPct = globalParams.tintStrengthPercent
        val grayscale = globalParams.grayscale
        val hq = globalParams.highQualityFiltering

        val out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)

        val shadowInset = if (shadowEnabled) (size * (shadowRadiusPct / 100f) * 0.65f) else 0f
        val frameRect = RectF(
            shadowInset,
            shadowInset,
            size - shadowInset,
            size - shadowInset,
        )
        val shapePath = buildShapePath(frameRect, shapeMode, cornerRadiusPct)

        if (!isOverlayLayer && shadowEnabled && shadowAlphaPct > 0) {
            val blurRadius = (size * shadowRadiusPct / 100f).coerceAtLeast(1f)
            val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.FILL
                color = Color.argb((shadowAlphaPct * 255 / 100).coerceIn(0, 255), 0, 0, 0)
                maskFilter = BlurMaskFilter(blurRadius, BlurMaskFilter.Blur.NORMAL)
            }
            canvas.save()
            canvas.translate(0f, blurRadius * 0.25f)
            canvas.drawPath(shapePath, shadowPaint)
            canvas.restore()
        }

        val needsTintLayer = tintEnabled && tintStrengthPct > 0
        val layerSave = if (needsTintLayer) {
            canvas.saveLayer(0f, 0f, size.toFloat(), size.toFloat(), null)
        } else {
            -1
        }
        canvas.save()
        if (!isOverlayLayer && shapeMode != HomeIconShapeMode.ORIGINAL) {
            canvas.clipPath(shapePath)
        }

        if (!isOverlayLayer && bgEnabled) {
            val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.FILL
                color = bgColor
            }
            if (shapeMode != HomeIconShapeMode.ORIGINAL) {
                canvas.drawPath(shapePath, bgPaint)
            } else {
                canvas.drawRect(frameRect, bgPaint)
            }
        }

        val padPx = frameRect.width() * (paddingPct / 100f)
        val contentRect = RectF(
            frameRect.left + padPx,
            frameRect.top + padPx,
            frameRect.right - padPx,
            frameRect.bottom - padPx,
        )
        val contentW = contentRect.width().coerceAtLeast(1f)
        val contentH = contentRect.height().coerceAtLeast(1f)
        val srcW = source.width.coerceAtLeast(1).toFloat()
        val srcH = source.height.coerceAtLeast(1).toFloat()

        val scaleFactor = scalePct / 100f
        val matrix = Matrix()
        when (fitMode) {
            HomeIconFitMode.CENTER_CROP -> {
                val base = maxOf(contentW / srcW, contentH / srcH) * scaleFactor
                matrix.setScale(base, base)
                val dx = contentRect.centerX() - (srcW * base) / 2f
                val dy = contentRect.centerY() - (srcH * base) / 2f
                matrix.postTranslate(dx, dy)
            }
            HomeIconFitMode.FIT_CENTER -> {
                val base = minOf(contentW / srcW, contentH / srcH) * scaleFactor
                matrix.setScale(base, base)
                val dx = contentRect.centerX() - (srcW * base) / 2f
                val dy = contentRect.centerY() - (srcH * base) / 2f
                matrix.postTranslate(dx, dy)
            }
            HomeIconFitMode.FILL -> {
                val sx = (contentW / srcW) * scaleFactor
                val sy = (contentH / srcH) * scaleFactor
                matrix.setScale(sx, sy)
                val dx = contentRect.centerX() - (srcW * sx) / 2f
                val dy = contentRect.centerY() - (srcH * sy) / 2f
                matrix.postTranslate(dx, dy)
            }
        }

        if (offsetXPct != 0 || offsetYPct != 0) {
            matrix.postTranslate(
                frameRect.width() * (offsetXPct / 100f),
                frameRect.height() * (offsetYPct / 100f),
            )
        }
        if (rotationDeg != 0) {
            matrix.postRotate(rotationDeg.toFloat(), frameRect.centerX(), frameRect.centerY())
        }

        val colorMatrix = buildColorMatrix(
            brightness = brightness,
            contrastPercent = contrastPct,
            saturationPercent = if (grayscale) 0 else saturationPct,
            hueDegrees = hueDeg,
            nightDimPercent = nightDimPercent,
        )
        val bitmapPaint = Paint(if (hq) Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG else Paint.ANTI_ALIAS_FLAG).apply {
            alpha = (opacityPct * 255 / 100).coerceIn(1, 255)
            colorFilter = colorMatrix?.let { ColorMatrixColorFilter(it) }
        }
        canvas.drawBitmap(source, matrix, bitmapPaint)

        if (tintEnabled && tintStrengthPct > 0) {
            val tintAlpha = (tintStrengthPct * 255 / 100).coerceIn(0, 255)
            val tintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(tintAlpha, Color.red(tintColor), Color.green(tintColor), Color.blue(tintColor))
                xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_ATOP)
            }
            canvas.drawRect(0f, 0f, size.toFloat(), size.toFloat(), tintPaint)
        }

        canvas.restore()
        if (layerSave >= 0) {
            canvas.restoreToCount(layerSave)
        }

        if (!isOverlayLayer && borderEnabled && borderWidthPct > 0) {
            val strokePx = (frameRect.width() * borderWidthPct / 100f).coerceAtLeast(1f)
            val borderRect = RectF(frameRect).apply { inset(strokePx / 2f, strokePx / 2f) }
            val borderPath = buildShapePath(borderRect, shapeMode, cornerRadiusPct)
            val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = strokePx
                color = borderColor
            }
            canvas.drawPath(borderPath, borderPaint)
        }

        return out
    }

    private fun buildShapePath(rect: RectF, shapeMode: HomeIconShapeMode, cornerRadiusPercent: Int): Path {
        val path = Path()
        val w = rect.width()
        val h = rect.height()
        val minSide = min(w, h)
        when (shapeMode) {
            HomeIconShapeMode.ORIGINAL,
            HomeIconShapeMode.SQUARE -> path.addRect(rect, Path.Direction.CW)
            HomeIconShapeMode.CIRCLE -> path.addOval(rect, Path.Direction.CW)
            HomeIconShapeMode.ROUNDED_RECT -> {
                val r = minSide * (cornerRadiusPercent.coerceIn(0, 50) / 100f)
                path.addRoundRect(rect, r, r, Path.Direction.CW)
            }
            HomeIconShapeMode.HYPEROS_SQUIRCLE -> {
                val cx = rect.centerX()
                val cy = rect.centerY()
                val rx = w / 2f
                val ry = h / 2f
                // Continuous superellipse contour approximating HyperOS squircle icons.
                val n = 4.4
                val steps = 96
                for (i in 0..steps) {
                    val theta = (2.0 * Math.PI * i) / steps
                    val cosT = cos(theta)
                    val sinT = sin(theta)
                    val x = cx + rx * (abs(cosT).pow(2.0 / n) * if (cosT < 0) -1.0 else 1.0).toFloat()
                    val y = cy + ry * (abs(sinT).pow(2.0 / n) * if (sinT < 0) -1.0 else 1.0).toFloat()
                    if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
                }
                path.close()
            }
            HomeIconShapeMode.TEARDROP -> {
                val big = minSide * 0.5f
                val small = minSide * 0.14f
                val radii = floatArrayOf(
                    big, big,
                    big, big,
                    small, small,
                    big, big,
                )
                path.addRoundRect(rect, radii, Path.Direction.CW)
            }
            HomeIconShapeMode.DIAMOND -> {
                val cx = rect.centerX()
                val cy = rect.centerY()
                path.moveTo(cx, rect.top)
                path.lineTo(rect.right, cy)
                path.lineTo(cx, rect.bottom)
                path.lineTo(rect.left, cy)
                path.close()
            }
        }
        return path
    }

    private fun buildColorMatrix(
        brightness: Int,
        contrastPercent: Int,
        saturationPercent: Int,
        hueDegrees: Int,
        nightDimPercent: Int?,
    ): ColorMatrix? {
        val hasNight = nightDimPercent != null && nightDimPercent in 1..99
        if (brightness == 0 && contrastPercent == 100 && saturationPercent == 100 && hueDegrees == 0 && !hasNight) {
            return null
        }
        val combined = ColorMatrix()

        if (saturationPercent != 100) {
            val sat = ColorMatrix()
            sat.setSaturation((saturationPercent / 100f).coerceIn(0f, 3f))
            combined.postConcat(sat)
        }

        if (hueDegrees != 0) {
            val angle = Math.toRadians(hueDegrees.toDouble())
            val cosVal = cos(angle).toFloat()
            val sinVal = sin(angle).toFloat()
            val lumR = 0.213f
            val lumG = 0.715f
            val lumB = 0.072f
            val hueMatrix = ColorMatrix(
                floatArrayOf(
                    lumR + cosVal * (1f - lumR) + sinVal * (-lumR),
                    lumG + cosVal * (-lumG) + sinVal * (-lumG),
                    lumB + cosVal * (-lumB) + sinVal * (1f - lumB),
                    0f, 0f,
                    lumR + cosVal * (-lumR) + sinVal * 0.143f,
                    lumG + cosVal * (1f - lumG) + sinVal * 0.140f,
                    lumB + cosVal * (-lumB) + sinVal * (-0.283f),
                    0f, 0f,
                    lumR + cosVal * (-lumR) + sinVal * (-(1f - lumR)),
                    lumG + cosVal * (-lumG) + sinVal * lumG,
                    lumB + cosVal * (1f - lumB) + sinVal * lumB,
                    0f, 0f,
                    0f, 0f, 0f, 1f, 0f,
                ),
            )
            combined.postConcat(hueMatrix)
        }

        if (contrastPercent != 100 || brightness != 0) {
            val c = (contrastPercent / 100f).coerceIn(0.2f, 3f)
            val t = (-0.5f * c + 0.5f) * 255f + (brightness * 1.28f)
            val bc = ColorMatrix(
                floatArrayOf(
                    c, 0f, 0f, 0f, t,
                    0f, c, 0f, 0f, t,
                    0f, 0f, c, 0f, t,
                    0f, 0f, 0f, 1f, 0f,
                ),
            )
            combined.postConcat(bc)
        }

        if (nightDimPercent != null && nightDimPercent in 1..99) {
            val dim = (nightDimPercent / 100f).coerceIn(0.2f, 1f)
            val nightMatrix = ColorMatrix(
                floatArrayOf(
                    dim, 0f, 0f, 0f, 0f,
                    0f, dim, 0f, 0f, 0f,
                    0f, 0f, dim, 0f, 0f,
                    0f, 0f, 0f, 1f, 0f,
                ),
            )
            combined.postConcat(nightMatrix)
        }

        return combined
    }

    /** 未匹配图标兜底渲染参数：深色圆角底板 + 原图标完整居中，保留彩色，不套用用户全局渲染参数。 */
    private fun fallbackRenderParams(sizePx: Int): HomeCustomIconRenderParams =
        HomeCustomIconRenderParams(
            outputSizePx = sizePx,
            scalePercent = 82,
            paddingPercent = 12,
            fitMode = HomeIconFitMode.FIT_CENTER,
            shapeMode = HomeIconShapeMode.HYPEROS_SQUIRCLE,
            cornerRadiusPercent = 22,
            backgroundEnabled = true,
            backgroundColor = 0xFF19191B.toInt(),
            borderEnabled = false,
            shadowEnabled = false,
            grayscale = false,
            saturationPercent = 100,
            highQualityFiltering = true,
        )

    fun applyCustomIcons(
        context: Context,
        store: HomeCustomIconSettingsStore,
        settings: HomeCustomIconSettings,
        onProgress: (done: Int, total: Int) -> Unit,
    ): HomeCustomIconsApplyResult {
        ensureRootAvailable()

        val catalogCache = HashMap<String, IconPackCatalog?>()
        val dayPackResourcesCache = ConcurrentHashMap<String, Resources>()
        val nightPackResourcesCache = ConcurrentHashMap<String, Resources>()
        val pm = context.packageManager
        val densityDpi = context.resources.displayMetrics.densityDpi.coerceAtLeast(480)

        fun catalogFor(packPkg: String): IconPackCatalog? {
            if (packPkg.isBlank()) return null
            return catalogCache.getOrPut(packPkg) { loadIconPackCatalog(context, packPkg) }
        }

        fun dayResourcesFor(packPkg: String): Resources? {
            if (packPkg.isBlank()) return null
            dayPackResourcesCache[packPkg]?.let { return it }
            val loaded = getPackResourcesForNightMode(context, packPkg, nightMode = false) ?: return null
            dayPackResourcesCache.putIfAbsent(packPkg, loaded)
            return dayPackResourcesCache[packPkg] ?: loaded
        }

        fun nightResourcesFor(packPkg: String): Resources? {
            if (packPkg.isBlank()) return null
            nightPackResourcesCache[packPkg]?.let { return it }
            val loaded = getPackResourcesForNightMode(context, packPkg, nightMode = true) ?: return null
            nightPackResourcesCache.putIfAbsent(packPkg, loaded)
            return nightPackResourcesCache[packPkg] ?: loaded
        }

        val catalog = if (settings.iconPackEnabled && settings.iconPackPackage.isNotBlank()) {
            catalogFor(settings.iconPackPackage)
        } else {
            null
        }
        val usePackNight = settings.writeNightModeIcons && settings.useIconPackNightIcons
        val dedicatedNightPackPkg = if (usePackNight) {
            settings.nightIconPackPackage.trim().takeIf { it.isNotBlank() && it != settings.iconPackPackage }
        } else {
            null
        }
        val dedicatedNightCatalog = dedicatedNightPackPkg?.let { catalogFor(it) }

        // Pre-warm catalogs & day/night Resources for all referenced packs on the caller thread.
        fun prewarmPack(packPkg: String) {
            if (packPkg.isBlank()) return
            catalogFor(packPkg)
            dayResourcesFor(packPkg)
            if (usePackNight) nightResourcesFor(packPkg)
        }
        if (settings.iconPackPackage.isNotBlank()) prewarmPack(settings.iconPackPackage)
        if (!dedicatedNightPackPkg.isNullOrBlank()) prewarmPack(dedicatedNightPackPkg)
        for (entry in settings.apps) {
            if (entry.selectionType == HomeIconSelectionType.ICON_PACK) {
                prewarmPack(entry.selectedPackPackage.ifBlank { settings.iconPackPackage })
            }
        }
        for (entry in settings.shortcuts) {
            if (entry.selectionType == HomeIconSelectionType.ICON_PACK) {
                prewarmPack(entry.selectedPackPackage.ifBlank { settings.iconPackPackage })
            }
        }

        val renderSize = settings.renderParams.outputSizePx
        val canApplyPackMask = settings.iconPackEnabled &&
            settings.iconPackScope == HomeIconPackScope.ALL_APPS &&
            settings.useIconPackMask &&
            catalog != null &&
            catalog.maskSpec.hasMaskAssets
        val launcherPaths = resolveLauncherPaths(context)

        val launchableEntries = queryLaunchableEntries(pm)
        val launcherActivitiesByPkg = LinkedHashMap<String, LinkedHashSet<String>>()
        for (entry in launchableEntries) {
            val set = launcherActivitiesByPkg.getOrPut(entry.packageName) { LinkedHashSet() }
            if (entry.activityName.isNotBlank()) set.add(entry.activityName)
        }
        val launchablePkgs = launcherActivitiesByPkg.keys

        // Exact component cards take precedence; blank-activity cards act as legacy package fallbacks.
        val cardsByKey = HashMap<String, HomeCustomAppIconEntry>(settings.apps.size)
        val legacyCardsByPkg = HashMap<String, HomeCustomAppIconEntry>()
        for (entry in settings.apps) {
            if (entry.activityName.isNotBlank()) {
                cardsByKey.putIfAbsent(entry.entryKey, entry)
            } else {
                legacyCardsByPkg.putIfAbsent(entry.packageName, entry)
            }
        }

        data class IconTarget(
            val packageName: String,
            val activityName: String,
        ) {
            val key: String get() = homeIconEntryKey(packageName, activityName)
        }

        val targets = LinkedHashMap<String, IconTarget>()
        for (entry in launchableEntries) {
            val target = IconTarget(entry.packageName, entry.activityName)
            targets.putIfAbsent(target.key, target)
        }
        for (entry in settings.apps) {
            if (entry.activityName.isBlank() && launcherActivitiesByPkg.containsKey(entry.packageName)) {
                continue
            }
            val target = IconTarget(entry.packageName, entry.activityName)
            targets.putIfAbsent(target.key, target)
        }

        val needShortcutScan = settings.adaptPinnedShortcuts && (
            (settings.iconPackEnabled && settings.iconPackScope == HomeIconPackScope.ALL_APPS && catalog != null) ||
                settings.shortcuts.any {
                    it.selectionType == HomeIconSelectionType.ICON_PACK &&
                        it.selectedPackDrawable.isBlank() &&
                        it.targetActivity.isBlank()
                }
            )
        val discoveredShortcuts = if (needShortcutScan) {
            HomePinnedShortcutScanner.queryPinnedShortcuts(context)
        } else {
            emptyList()
        }
        val shortcutCardsByKey = settings.shortcuts.associateBy { it.entryKey }
        val shortcutTargets = LinkedHashMap<String, HomePinnedShortcut>()
        if (settings.adaptPinnedShortcuts) {
            discoveredShortcuts.forEach { shortcutTargets[it.entryKey] = it }
            settings.shortcuts.forEach { card ->
                val existing = shortcutTargets[card.entryKey]
                if (existing == null) {
                    shortcutTargets[card.entryKey] = HomePinnedShortcut(
                        packageName = card.packageName,
                        shortcutId = card.shortcutId,
                        label = card.shortcutLabel.ifBlank { card.shortcutId },
                        targetActivity = card.targetActivity,
                        bitmapPath = card.bitmapPath,
                    )
                } else if (existing.targetActivity.isBlank() && card.targetActivity.isNotBlank()) {
                    shortcutTargets[card.entryKey] = existing.copy(targetActivity = card.targetActivity)
                }
            }
        }

        data class PreparedIcon(
            val packageName: String,
            val activityName: String,
            val pngBytes: ByteArray,
            val nightPngBytes: ByteArray?,
            val fromCard: Boolean,
            val fromPack: Boolean,
            val fromFallback: Boolean = false,
            val dynamicBundle: DynamicFancyIconBundle? = null,
        )

        data class PreparedShortcutIcon(
            val packageName: String,
            val shortcutId: String,
            val fileName: String,
            val pngBytes: ByteArray,
            val nightFileName: String?,
            val nightPngBytes: ByteArray?,
            val fromCard: Boolean,
            val fromPack: Boolean,
        )

        data class AppRenderJob(
            val pkg: String,
            val activityName: String,
            val card: HomeCustomAppIconEntry?,
            val overrideParams: HomeIconAppOverride?,
            val customImageId: String?,
            val resolvedPackPkg: String?,
            val resolvedDrawableName: String,
            val nightPackPkg: String?,
            val nightDrawableName: String?,
            val nightClockSpec: DynamicClockSpec?,
            val nightCalendarPackPkg: String?,
            val nightCalendarPrefix: String?,
            val usePackMask: Boolean,
            val useFallbackBackdrop: Boolean,
            val clockSpec: DynamicClockSpec?,
            val calendarPrefix: String?,
            val fromCard: Boolean,
        )

        data class ShortcutRenderJob(
            val shortcut: HomePinnedShortcut,
            val overrideParams: HomeIconAppOverride?,
            val customImageId: String?,
            val packPkg: String?,
            val drawableName: String?,
            val nightPackPkg: String?,
            val nightDrawableName: String?,
            val usePackMask: Boolean,
            val fromCard: Boolean,
        )

        val prepared = ArrayList<PreparedIcon>(targets.size)
        val preparedShortcuts = ArrayList<PreparedShortcutIcon>(shortcutTargets.size)
        var customCardCount = 0
        var packCount = 0
        var dynamicCount = 0
        var fallbackCount = 0

        var dayMaskAssets: LoadedPackMaskAssets? = null
        var nightMaskAssets: LoadedPackMaskAssets? = null
        var executor: ExecutorService? = null
        try {
            if (canApplyPackMask) {
                val res = dayResourcesFor(settings.iconPackPackage)
                if (res != null) {
                    dayMaskAssets = loadIconPackMaskAssets(res, settings.iconPackPackage, catalog.maskSpec, renderSize, densityDpi)
                }
                if (usePackNight) {
                    val nightPkg = dedicatedNightPackPkg
                    val nightCat = dedicatedNightCatalog
                    nightMaskAssets = if (nightPkg != null && nightCat != null && nightCat.maskSpec.hasMaskAssets) {
                        val resNight = nightResourcesFor(nightPkg)
                        if (resNight != null) {
                            loadIconPackMaskAssets(resNight, nightPkg, nightCat.maskSpec, renderSize, densityDpi)
                        } else {
                            null
                        }
                    } else {
                        val dRes = dayResourcesFor(settings.iconPackPackage)
                        val nRes = nightResourcesFor(settings.iconPackPackage)
                        val spec = catalog.maskSpec
                        val hasNightMaskDelta = dRes != null && nRes != null && (
                            spec.iconBacks.any { hasDistinctNativeNightAssetPath(dRes, nRes, settings.iconPackPackage, it) } ||
                                spec.iconMasks.any { hasDistinctNativeNightAssetPath(dRes, nRes, settings.iconPackPackage, it) } ||
                                spec.iconUpons.any { hasDistinctNativeNightAssetPath(dRes, nRes, settings.iconPackPackage, it) }
                            )
                        if (hasNightMaskDelta) {
                            loadIconPackMaskAssets(nRes, settings.iconPackPackage, spec, renderSize, densityDpi)
                        } else {
                            null
                        }
                    }
                }
            }

            fun resolveNightPackStaticMatch(
                pkg: String,
                effectiveActivity: String,
                dayPackPkg: String?,
                dayCatalog: IconPackCatalog?,
                dayDrawableName: String,
                manualNonDefaultDrawable: Boolean,
            ): Pair<String?, String?> {
                if (!usePackNight) return null to null
                // 1) Dedicated Dark Mode icon pack
                if (dedicatedNightPackPkg != null && dedicatedNightCatalog != null && dedicatedNightPackPkg != dayPackPkg) {
                    val nightRes = nightResourcesFor(dedicatedNightPackPkg)
                    val matched = if (manualNonDefaultDrawable && dayDrawableName.isNotBlank()) {
                        dayDrawableName.takeIf {
                            nightRes != null && drawableExistsIn(nightRes, dedicatedNightPackPkg, it)
                        }
                    } else {
                        dedicatedNightCatalog.resolveDrawable(pkg, effectiveActivity, settings.preferActivityMatch)
                    }
                    if (!matched.isNullOrBlank()) {
                        return dedicatedNightPackPkg to matched
                    }
                }
                // 2) Same pack's explicit `appfilter_night.xml` / `appfilter_dark.xml`
                if (dayPackPkg != null && dayCatalog != null && !manualNonDefaultDrawable) {
                    val samePackNight = dayCatalog.resolveNightDrawable(pkg, effectiveActivity, settings.preferActivityMatch)
                    if (!samePackNight.isNullOrBlank()) {
                        return dayPackPkg to samePackNight
                    }
                }
                return null to null
            }

            // Pre-resolve target plans deterministically on the caller thread so worker tasks are independent.
            val reservedDynamicPkgs = HashSet<String>()
            val appJobs = ArrayList<AppRenderJob>(targets.size)
            for (target in targets.values) {
                val pkg = target.packageName
                val activityName = target.activityName
                val card = cardsByKey[target.key] ?: legacyCardsByPkg[pkg]
                val overrideParams = card?.overrideParams

                var customImageId: String? = null
                var resolvedPackPkg: String? = null
                var resolvedPackCatalog: IconPackCatalog? = null
                var resolvedDrawableName = ""
                var manualNonDefaultDrawable = false
                var usePackMask = false
                var useFallbackBackdrop = false
                var fromCard = false

                if (card != null) {
                    when (card.selectionType) {
                        HomeIconSelectionType.SYSTEM -> continue
                        HomeIconSelectionType.CUSTOM_IMAGE -> {
                            if (card.selectedCustomImageId.isBlank()) {
                                if (settings.fallbackUnmatched) {
                                    useFallbackBackdrop = true
                                } else {
                                    continue
                                }
                            } else {
                                customImageId = card.selectedCustomImageId
                                fromCard = true
                            }
                        }
                        HomeIconSelectionType.ICON_PACK -> {
                            val packPkg = card.selectedPackPackage.ifBlank { settings.iconPackPackage }
                            val packCatalog = if (packPkg.isNotBlank()) catalogFor(packPkg) else null
                            if (packPkg.isBlank() || packCatalog == null) {
                                if (settings.fallbackUnmatched) {
                                    useFallbackBackdrop = true
                                } else {
                                    continue
                                }
                            } else {
                                val useDirectDrawable = card.selectedPackDrawable.isNotBlank() &&
                                    (card.activityName.isNotBlank() || !card.packAutoSelected)
                                val autoDrawable = packCatalog.resolveDrawable(
                                    pkg,
                                    activityName.ifBlank { card.activityName },
                                    settings.preferActivityMatch,
                                ).orEmpty()
                                val drawableName = if (useDirectDrawable) card.selectedPackDrawable else autoDrawable
                                manualNonDefaultDrawable = useDirectDrawable && !card.packAutoSelected &&
                                    drawableName.isNotBlank() && drawableName != autoDrawable
                                resolvedPackPkg = packPkg
                                resolvedPackCatalog = packCatalog
                                resolvedDrawableName = drawableName
                                fromCard = true
                            }
                        }
                    }
                } else if (settings.iconPackEnabled && settings.iconPackScope == HomeIconPackScope.ALL_APPS && catalog != null) {
                    resolvedPackPkg = settings.iconPackPackage
                    resolvedPackCatalog = catalog
                    resolvedDrawableName = catalog.resolveDrawable(pkg, activityName, settings.preferActivityMatch).orEmpty()
                } else if (settings.fallbackUnmatched) {
                    useFallbackBackdrop = true
                } else {
                    continue
                }

                var clockSpec: DynamicClockSpec? = null
                var calendarPrefix: String? = null
                val effectiveActivity = activityName.ifBlank { card?.activityName.orEmpty() }
                val activePackCatalog = resolvedPackCatalog
                if (resolvedPackPkg != null && activePackCatalog != null) {
                    val singleLauncherEntry = activityName.isBlank() || (launcherActivitiesByPkg[pkg]?.size ?: 0) <= 1
                    if (settings.adaptDynamicPackIcons && singleLauncherEntry && pkg !in reservedDynamicPkgs) {
                        clockSpec = if (resolvedDrawableName.isNotBlank()) {
                            activePackCatalog.dynamicClocks[resolvedDrawableName]
                        } else {
                            null
                        }
                        if (clockSpec == null) {
                            val mappedCalPrefix = activePackCatalog.resolveCalendarPrefix(
                                pkg,
                                effectiveActivity,
                                settings.preferActivityMatch,
                            )
                            val inferredCalPrefix = if (resolvedDrawableName.isNotBlank()) {
                                activePackCatalog.matchCalendarPrefixByDrawable(resolvedDrawableName)
                            } else {
                                null
                            }
                            calendarPrefix = when {
                                inferredCalPrefix != null -> inferredCalPrefix
                                mappedCalPrefix != null && !manualNonDefaultDrawable -> mappedCalPrefix
                                else -> null
                            }
                        }
                        if (clockSpec != null || calendarPrefix != null) {
                            reservedDynamicPkgs.add(pkg)
                        }
                    }
                    if (clockSpec == null && calendarPrefix == null && resolvedDrawableName.isBlank()) {
                        if (card == null && dayMaskAssets != null) {
                            usePackMask = true
                        } else if (settings.fallbackUnmatched) {
                            resolvedPackPkg = null
                            resolvedPackCatalog = null
                            useFallbackBackdrop = true
                        } else {
                            continue
                        }
                    }
                }

                val (nightPackPkg, nightDrawableName) = if (customImageId == null) {
                    resolveNightPackStaticMatch(
                        pkg = pkg,
                        effectiveActivity = effectiveActivity,
                        dayPackPkg = resolvedPackPkg,
                        dayCatalog = resolvedPackCatalog,
                        dayDrawableName = resolvedDrawableName,
                        manualNonDefaultDrawable = manualNonDefaultDrawable,
                    )
                } else {
                    null to null
                }

                var nightClockSpec: DynamicClockSpec? = null
                var nightCalendarPackPkg: String? = null
                var nightCalendarPrefix: String? = null
                if (usePackNight && (clockSpec != null || calendarPrefix != null)) {
                    val nightSourceCatalog = when {
                        nightPackPkg != null && nightPackPkg == dedicatedNightPackPkg -> dedicatedNightCatalog
                        nightPackPkg != null && nightPackPkg == resolvedPackPkg -> resolvedPackCatalog
                        else -> dedicatedNightCatalog
                    }
                    if (clockSpec != null && nightPackPkg != null && !nightDrawableName.isNullOrBlank()) {
                        nightClockSpec = if (nightPackPkg == resolvedPackPkg) {
                            resolvedPackCatalog?.nightDynamicClocks?.get(nightDrawableName)
                                ?: resolvedPackCatalog?.dynamicClocks?.get(nightDrawableName)
                        } else {
                            nightSourceCatalog?.dynamicClocks?.get(nightDrawableName)
                        }
                    }
                    if (calendarPrefix != null) {
                        val dedicatedCal = if (dedicatedNightPackPkg != null && dedicatedNightPackPkg != resolvedPackPkg) {
                            dedicatedNightCatalog?.resolveCalendarPrefix(
                                pkg,
                                effectiveActivity,
                                settings.preferActivityMatch,
                            )
                        } else {
                            null
                        }
                        if (!dedicatedCal.isNullOrBlank() && dedicatedNightPackPkg != null) {
                            nightCalendarPackPkg = dedicatedNightPackPkg
                            nightCalendarPrefix = dedicatedCal
                        } else if (resolvedPackCatalog != null && !manualNonDefaultDrawable) {
                            val samePackCal = resolvedPackCatalog.resolveNightCalendarPrefix(
                                pkg,
                                effectiveActivity,
                                settings.preferActivityMatch,
                            )
                            if (!samePackCal.isNullOrBlank()) {
                                nightCalendarPackPkg = resolvedPackPkg
                                nightCalendarPrefix = samePackCal
                            }
                        }
                    }
                }

                appJobs += AppRenderJob(
                    pkg = pkg,
                    activityName = activityName,
                    card = card,
                    overrideParams = overrideParams,
                    customImageId = customImageId,
                    resolvedPackPkg = resolvedPackPkg,
                    resolvedDrawableName = resolvedDrawableName,
                    nightPackPkg = nightPackPkg,
                    nightDrawableName = nightDrawableName,
                    nightClockSpec = nightClockSpec,
                    nightCalendarPackPkg = nightCalendarPackPkg,
                    nightCalendarPrefix = nightCalendarPrefix,
                    usePackMask = usePackMask,
                    useFallbackBackdrop = useFallbackBackdrop,
                    clockSpec = clockSpec,
                    calendarPrefix = calendarPrefix,
                    fromCard = fromCard,
                )
            }

            val shortcutJobs = ArrayList<ShortcutRenderJob>(shortcutTargets.size)
            for ((entryKey, shortcut) in shortcutTargets) {
                val card = shortcutCardsByKey[entryKey]
                val targetActivity = card?.targetActivity?.ifBlank { shortcut.targetActivity } ?: shortcut.targetActivity
                val allowPkgFallback = shortcut.packageName !in launchablePkgs || !settings.preferActivityMatch

                var customImageId: String? = null
                var packPkg: String? = null
                var drawableName: String? = null
                var manualShortcutDrawable = false
                var usePackMask = false
                var fromCard = false

                if (card != null) {
                    when (card.selectionType) {
                        HomeIconSelectionType.SYSTEM -> continue
                        HomeIconSelectionType.CUSTOM_IMAGE -> {
                            if (card.selectedCustomImageId.isBlank()) continue
                            customImageId = card.selectedCustomImageId
                            fromCard = true
                        }
                        HomeIconSelectionType.ICON_PACK -> {
                            val resolvedPkg = card.selectedPackPackage.ifBlank { settings.iconPackPackage }
                            if (resolvedPkg.isBlank()) continue
                            val autoName = catalogFor(resolvedPkg)?.resolveShortcutDrawable(
                                packageName = shortcut.packageName,
                                shortcutId = shortcut.shortcutId,
                                targetActivity = targetActivity,
                                allowPackageFallback = allowPkgFallback,
                                preferActivity = settings.preferActivityMatch,
                            ).orEmpty()
                            val resolvedName = card.selectedPackDrawable.ifBlank { autoName }
                            if (resolvedName.isBlank()) continue
                            manualShortcutDrawable = card.selectedPackDrawable.isNotBlank() && !card.packAutoSelected &&
                                resolvedName != autoName
                            packPkg = resolvedPkg
                            drawableName = resolvedName
                            fromCard = true
                        }
                    }
                } else if (settings.iconPackEnabled && settings.iconPackScope == HomeIconPackScope.ALL_APPS && catalog != null) {
                    val resolvedName = catalog.resolveShortcutDrawable(
                        packageName = shortcut.packageName,
                        shortcutId = shortcut.shortcutId,
                        targetActivity = targetActivity,
                        allowPackageFallback = allowPkgFallback,
                        preferActivity = settings.preferActivityMatch,
                    )
                    if (!resolvedName.isNullOrBlank()) {
                        packPkg = settings.iconPackPackage
                        drawableName = resolvedName
                    } else if (dayMaskAssets != null) {
                        packPkg = settings.iconPackPackage
                        usePackMask = true
                    } else {
                        continue
                    }
                } else {
                    continue
                }

                var nightPackPkg: String? = null
                var nightDrawableName: String? = null
                if (usePackNight && customImageId == null) {
                    if (dedicatedNightPackPkg != null && dedicatedNightCatalog != null && dedicatedNightPackPkg != packPkg) {
                        val nightRes = nightResourcesFor(dedicatedNightPackPkg)
                        val matched = if (manualShortcutDrawable && !drawableName.isNullOrBlank()) {
                            drawableName.takeIf {
                                nightRes != null && drawableExistsIn(nightRes, dedicatedNightPackPkg, it)
                            }
                        } else {
                            dedicatedNightCatalog.resolveShortcutDrawable(
                                packageName = shortcut.packageName,
                                shortcutId = shortcut.shortcutId,
                                targetActivity = targetActivity,
                                allowPackageFallback = allowPkgFallback,
                                preferActivity = settings.preferActivityMatch,
                            )
                        }
                        if (!matched.isNullOrBlank()) {
                            nightPackPkg = dedicatedNightPackPkg
                            nightDrawableName = matched
                        }
                    }
                    if (nightDrawableName == null && packPkg != null && !manualShortcutDrawable) {
                        val sameNight = catalogFor(packPkg)?.resolveNightShortcutDrawable(
                            packageName = shortcut.packageName,
                            shortcutId = shortcut.shortcutId,
                            targetActivity = targetActivity,
                            allowPackageFallback = allowPkgFallback,
                            preferActivity = settings.preferActivityMatch,
                        )
                        if (!sameNight.isNullOrBlank()) {
                            nightPackPkg = packPkg
                            nightDrawableName = sameNight
                        }
                    }
                }

                shortcutJobs += ShortcutRenderJob(
                    shortcut = shortcut,
                    overrideParams = card?.overrideParams,
                    customImageId = customImageId,
                    packPkg = packPkg,
                    drawableName = drawableName,
                    nightPackPkg = nightPackPkg,
                    nightDrawableName = nightDrawableName,
                    usePackMask = usePackMask,
                    fromCard = fromCard,
                )
            }

            val totalJobs = (appJobs.size + shortcutJobs.size).coerceAtLeast(1)
            val completedJobs = AtomicInteger(0)
            val progressLock = Any()
            fun reportJobDone() {
                synchronized(progressLock) {
                    val done = completedJobs.incrementAndGet()
                    if (done == 1 || done == totalJobs || done % 8 == 0) {
                        onProgress(done, totalJobs)
                    }
                }
            }

            fun renderPackDrawableWithoutDim(
                res: Resources,
                packPkg: String,
                drawableName: String,
                overrideParams: HomeIconAppOverride?,
                canPassthrough: Boolean,
            ): ByteArray? {
                if (canPassthrough) {
                    tryReadRawSquarePngBytes(res, packPkg, drawableName, renderSize)?.let { return it }
                }
                val loaded = loadPackSourceBitmap(res, packPkg, drawableName, renderSize, densityDpi) ?: return null
                val (rawBmp, shouldRecycle) = loaded
                return try {
                    val rendered = renderCustomIconBitmap(
                        source = rawBmp,
                        globalParams = settings.renderParams,
                        appOverride = overrideParams,
                        overrideSizePx = renderSize,
                        nightDimPercent = null,
                    )
                    try {
                        bitmapToPng(rendered)
                    } finally {
                        rendered.recycle()
                    }
                } finally {
                    if (shouldRecycle) rawBmp.recycle()
                }
            }

            fun resolveNightBytesFromPack(
                dayPackPkg: String?,
                dayDrawableName: String?,
                nightPackPkg: String?,
                nightDrawableName: String?,
                overrideParams: HomeIconAppOverride?,
                canPassthrough: Boolean,
                daySourceForCompare: Bitmap? = null,
            ): ByteArray? {
                if (!usePackNight) return null
                // 1) Explicit dark pack or same-pack `appfilter_night.xml` match
                if (!nightPackPkg.isNullOrBlank() && !nightDrawableName.isNullOrBlank()) {
                    val nightRes = nightResourcesFor(nightPackPkg)
                    if (nightRes != null) {
                        renderPackDrawableWithoutDim(nightRes, nightPackPkg, nightDrawableName, overrideParams, canPassthrough)
                            ?.let { return it }
                    }
                }
                // 2) Same pack's native Android `-night` resource (`drawable-night-*` / `values-night`)
                if (!dayPackPkg.isNullOrBlank() && !dayDrawableName.isNullOrBlank()) {
                    val dayRes = dayResourcesFor(dayPackPkg)
                    val nightRes = nightResourcesFor(dayPackPkg)
                    if (dayRes != null && nightRes != null) {
                        resolveNativeNightPackIconBytes(
                            dayRes = dayRes,
                            nightRes = nightRes,
                            packPackage = dayPackPkg,
                            drawableName = dayDrawableName,
                            sizePx = renderSize,
                            globalParams = settings.renderParams,
                            overrideParams = overrideParams,
                            canPassthrough = canPassthrough,
                            daySourceForCompare = daySourceForCompare,
                            densityDpi = densityDpi,
                        )?.let { return it }
                    }
                }
                return null
            }

            fun renderMaskedIconPair(
                sourceBitmap: Bitmap,
                variantKey: String,
                nightPackPkg: String?,
                nightDrawableName: String?,
                overrideParams: HomeIconAppOverride?,
            ): Pair<ByteArray, ByteArray?>? {
                val maskAssets = dayMaskAssets ?: return null
                val canPassthrough = isIdentityRenderParams(settings.renderParams, overrideParams)
                val composedDay = composeIconPackMaskedBitmap(sourceBitmap, maskAssets, variantKey, renderSize)
                return try {
                    val dayBmp = renderCustomIconBitmap(
                        source = composedDay,
                        globalParams = settings.renderParams,
                        appOverride = overrideParams,
                        overrideSizePx = renderSize,
                        nightDimPercent = null,
                    )
                    val dayBytes = try {
                        bitmapToPng(dayBmp)
                    } finally {
                        dayBmp.recycle()
                    }
                    val nightBytes = if (settings.writeNightModeIcons) {
                        val activeNightMask = nightMaskAssets
                        resolveNightBytesFromPack(
                            dayPackPkg = null,
                            dayDrawableName = null,
                            nightPackPkg = nightPackPkg,
                            nightDrawableName = nightDrawableName,
                            overrideParams = overrideParams,
                            canPassthrough = canPassthrough,
                        ) ?: if (activeNightMask != null) {
                            val composedNight = composeIconPackMaskedBitmap(sourceBitmap, activeNightMask, variantKey, renderSize)
                            try {
                                val nightBmp = renderCustomIconBitmap(
                                    source = composedNight,
                                    globalParams = settings.renderParams,
                                    appOverride = overrideParams,
                                    overrideSizePx = renderSize,
                                    nightDimPercent = null,
                                )
                                try {
                                    bitmapToPng(nightBmp)
                                } finally {
                                    nightBmp.recycle()
                                }
                            } finally {
                                composedNight.recycle()
                            }
                        } else {
                            val nightBmp = renderCustomIconBitmap(
                                source = composedDay,
                                globalParams = settings.renderParams,
                                appOverride = overrideParams,
                                overrideSizePx = renderSize,
                                nightDimPercent = settings.nightModeDimPercent,
                            )
                            try {
                                bitmapToPng(nightBmp)
                            } finally {
                                nightBmp.recycle()
                            }
                        }
                    } else {
                        null
                    }
                    dayBytes to nightBytes
                } finally {
                    composedDay.recycle()
                }
            }

            fun renderStaticIconPair(
                customImageId: String?,
                packPkg: String?,
                drawableName: String?,
                nightPackPkg: String?,
                nightDrawableName: String?,
                overrideParams: HomeIconAppOverride?,
            ): Pair<ByteArray, ByteArray?>? {
                val canPassthroughDay = isIdentityRenderParams(settings.renderParams, overrideParams)
                if (packPkg != null && !drawableName.isNullOrBlank()) {
                    val packRes = dayResourcesFor(packPkg) ?: return null
                    if (canPassthroughDay) {
                        val rawPng = tryReadRawSquarePngBytes(packRes, packPkg, drawableName, renderSize)
                        if (rawPng != null) {
                            val nightPng = if (settings.writeNightModeIcons) {
                                resolveNightBytesFromPack(
                                    dayPackPkg = packPkg,
                                    dayDrawableName = drawableName,
                                    nightPackPkg = nightPackPkg,
                                    nightDrawableName = nightDrawableName,
                                    overrideParams = overrideParams,
                                    canPassthrough = true,
                                ) ?: run {
                                    val decoded = BitmapFactory.decodeByteArray(rawPng, 0, rawPng.size)
                                    if (decoded != null) {
                                        try {
                                            val nightBmp = renderCustomIconBitmap(
                                                source = decoded,
                                                globalParams = settings.renderParams,
                                                appOverride = overrideParams,
                                                overrideSizePx = renderSize,
                                                nightDimPercent = settings.nightModeDimPercent,
                                            )
                                            try {
                                                bitmapToPng(nightBmp)
                                            } finally {
                                                nightBmp.recycle()
                                            }
                                        } finally {
                                            decoded.recycle()
                                        }
                                    } else {
                                        null
                                    }
                                }
                            } else {
                                null
                            }
                            return rawPng to nightPng
                        }
                    }
                    val loaded = loadPackSourceBitmap(packRes, packPkg, drawableName, renderSize, densityDpi) ?: return null
                    val (rawBitmap, shouldRecycle) = loaded
                    return try {
                        val rendered = renderCustomIconBitmap(
                            source = rawBitmap,
                            globalParams = settings.renderParams,
                            appOverride = overrideParams,
                            overrideSizePx = renderSize,
                            nightDimPercent = null,
                        )
                        val pngBytes = try {
                            bitmapToPng(rendered)
                        } finally {
                            rendered.recycle()
                        }
                        val nightBytes = if (settings.writeNightModeIcons) {
                            resolveNightBytesFromPack(
                                dayPackPkg = packPkg,
                                dayDrawableName = drawableName,
                                nightPackPkg = nightPackPkg,
                                nightDrawableName = nightDrawableName,
                                overrideParams = overrideParams,
                                canPassthrough = canPassthroughDay,
                                daySourceForCompare = rawBitmap,
                            ) ?: run {
                                val nightBmp = renderCustomIconBitmap(
                                    source = rawBitmap,
                                    globalParams = settings.renderParams,
                                    appOverride = overrideParams,
                                    overrideSizePx = renderSize,
                                    nightDimPercent = settings.nightModeDimPercent,
                                )
                                try {
                                    bitmapToPng(nightBmp)
                                } finally {
                                    nightBmp.recycle()
                                }
                            }
                        } else {
                            null
                        }
                        pngBytes to nightBytes
                    } finally {
                        if (shouldRecycle) rawBitmap.recycle()
                    }
                }
                if (!customImageId.isNullOrBlank()) {
                    val rawBitmap = store.loadAssetBitmap(customImageId, maxOf(512, renderSize)) ?: return null
                    return try {
                        val rendered = renderCustomIconBitmap(
                            source = rawBitmap,
                            globalParams = settings.renderParams,
                            appOverride = overrideParams,
                            overrideSizePx = renderSize,
                            nightDimPercent = null,
                        )
                        val pngBytes = try {
                            bitmapToPng(rendered)
                        } finally {
                            rendered.recycle()
                        }
                        val nightBytes = if (settings.writeNightModeIcons) {
                            val nightBmp = renderCustomIconBitmap(
                                source = rawBitmap,
                                globalParams = settings.renderParams,
                                appOverride = overrideParams,
                                overrideSizePx = renderSize,
                                nightDimPercent = settings.nightModeDimPercent,
                            )
                            try {
                                bitmapToPng(nightBmp)
                            } finally {
                                nightBmp.recycle()
                            }
                        } else {
                            null
                        }
                        pngBytes to nightBytes
                    } finally {
                        rawBitmap.recycle()
                    }
                }
                return null
            }

            fun renderFallbackBackdropPair(pkg: String, activityName: String): Pair<ByteArray, ByteArray?>? {
                val rawSys = loadRawAppIconBitmapForMask(
                    context = context,
                    packageName = pkg,
                    activityName = activityName,
                    sizePx = renderSize,
                    fullBleedAdaptive = false,
                    densityDpi = densityDpi,
                ) ?: return null
                return try {
                    val fbParams = fallbackRenderParams(renderSize)
                    val dayBmp = renderCustomIconBitmap(
                        source = rawSys,
                        globalParams = fbParams,
                        appOverride = null,
                        overrideSizePx = renderSize,
                        nightDimPercent = null,
                    )
                    val dayBytes = try {
                        bitmapToPng(dayBmp)
                    } finally {
                        dayBmp.recycle()
                    }
                    val nightBytes = if (settings.writeNightModeIcons) {
                        val nightBmp = renderCustomIconBitmap(
                            source = rawSys,
                            globalParams = fbParams,
                            appOverride = null,
                            overrideSizePx = renderSize,
                            nightDimPercent = settings.nightModeDimPercent,
                        )
                        try {
                            bitmapToPng(nightBmp)
                        } finally {
                            nightBmp.recycle()
                        }
                    } else {
                        null
                    }
                    dayBytes to nightBytes
                } finally {
                    rawSys.recycle()
                }
            }

            val workerCount = Runtime.getRuntime().availableProcessors().coerceIn(2, 6)
            val pool = Executors.newFixedThreadPool(workerCount).also { executor = it }
            val activeDayMask = dayMaskAssets
            val appFutures = appJobs.map { job ->
                pool.submit(Callable<PreparedIcon?> {
                    try {
                        var dynamicBundle: DynamicFancyIconBundle? = null
                        if (job.resolvedPackPkg != null) {
                            val dayRes = dayResourcesFor(job.resolvedPackPkg)
                            val samePackNightRes = if (usePackNight) nightResourcesFor(job.resolvedPackPkg) else null
                            if (job.clockSpec != null && job.resolvedDrawableName.isNotBlank()) {
                                val clockNightPkg = if (job.nightClockSpec != null) job.nightPackPkg else null
                                val clockNightRes = clockNightPkg?.let { nightResourcesFor(it) } ?: samePackNightRes
                                dynamicBundle = HomeDynamicPackIconTranslator.translateClock(
                                    context = context,
                                    packageName = job.pkg,
                                    packPackage = job.resolvedPackPkg,
                                    drawableName = job.resolvedDrawableName,
                                    spec = job.clockSpec,
                                    renderSize = renderSize,
                                    settings = settings,
                                    overrideParams = job.overrideParams,
                                    cachedPackRes = dayRes,
                                    cachedNightPackRes = clockNightRes,
                                    nightPackPackage = clockNightPkg,
                                    nightDrawableName = if (job.nightClockSpec != null) job.nightDrawableName else null,
                                    nightSpec = job.nightClockSpec,
                                )
                            }
                            if (dynamicBundle == null && job.calendarPrefix != null) {
                                val calNightPkg = job.nightCalendarPackPkg
                                val calNightRes = calNightPkg?.let { nightResourcesFor(it) } ?: samePackNightRes
                                dynamicBundle = HomeDynamicPackIconTranslator.translateCalendar(
                                    context = context,
                                    packageName = job.pkg,
                                    packPackage = job.resolvedPackPkg,
                                    prefix = job.calendarPrefix,
                                    renderSize = renderSize,
                                    settings = settings,
                                    overrideParams = job.overrideParams,
                                    cachedPackRes = dayRes,
                                    cachedNightPackRes = calNightRes,
                                    nightPackPackage = calNightPkg,
                                    nightPrefix = job.nightCalendarPrefix,
                                )
                            }
                        }

                        if (dynamicBundle != null) {
                            return@Callable PreparedIcon(
                                packageName = job.pkg,
                                activityName = job.activityName,
                                pngBytes = dynamicBundle.fallbackDayPng,
                                nightPngBytes = dynamicBundle.fallbackNightPng,
                                fromCard = job.fromCard,
                                fromPack = true,
                                dynamicBundle = dynamicBundle,
                            )
                        }

                        if (job.usePackMask && activeDayMask != null) {
                            val fullBleed = activeDayMask.masks.isNotEmpty() && activeDayMask.scaleFactor >= 0.90f
                            val rawSys = loadRawAppIconBitmapForMask(
                                context = context,
                                packageName = job.pkg,
                                activityName = job.activityName,
                                sizePx = renderSize,
                                fullBleedAdaptive = fullBleed,
                                densityDpi = densityDpi,
                            ) ?: return@Callable null
                            val renderedPair = try {
                                renderMaskedIconPair(
                                    sourceBitmap = rawSys,
                                    variantKey = homeIconEntryKey(job.pkg, job.activityName),
                                    nightPackPkg = job.nightPackPkg,
                                    nightDrawableName = job.nightDrawableName,
                                    overrideParams = job.overrideParams,
                                )
                            } finally {
                                rawSys.recycle()
                            } ?: return@Callable null
                            return@Callable PreparedIcon(
                                packageName = job.pkg,
                                activityName = job.activityName,
                                pngBytes = renderedPair.first,
                                nightPngBytes = renderedPair.second,
                                fromCard = job.fromCard,
                                fromPack = true,
                            )
                        }

                        if (job.useFallbackBackdrop) {
                            val fbPair = renderFallbackBackdropPair(job.pkg, job.activityName) ?: return@Callable null
                            return@Callable PreparedIcon(
                                packageName = job.pkg,
                                activityName = job.activityName,
                                pngBytes = fbPair.first,
                                nightPngBytes = fbPair.second,
                                fromCard = false,
                                fromPack = false,
                                fromFallback = true,
                            )
                        }

                        val renderedPair = renderStaticIconPair(
                            customImageId = job.customImageId,
                            packPkg = job.resolvedPackPkg,
                            drawableName = job.resolvedDrawableName,
                            nightPackPkg = job.nightPackPkg,
                            nightDrawableName = job.nightDrawableName,
                            overrideParams = job.overrideParams,
                        )
                        if (renderedPair != null) {
                            return@Callable PreparedIcon(
                                packageName = job.pkg,
                                activityName = job.activityName,
                                pngBytes = renderedPair.first,
                                nightPngBytes = renderedPair.second,
                                fromCard = job.fromCard,
                                fromPack = job.resolvedPackPkg != null,
                            )
                        }

                        if (settings.fallbackUnmatched && job.card?.selectionType != HomeIconSelectionType.SYSTEM) {
                            val fbPair = renderFallbackBackdropPair(job.pkg, job.activityName) ?: return@Callable null
                            return@Callable PreparedIcon(
                                packageName = job.pkg,
                                activityName = job.activityName,
                                pngBytes = fbPair.first,
                                nightPngBytes = fbPair.second,
                                fromCard = false,
                                fromPack = false,
                                fromFallback = true,
                            )
                        }
                        null
                    } catch (e: Error) {
                        throw e
                    } catch (t: Throwable) {
                        ModuleLog.w("HomeCustomIconEngine", "Failed rendering app icon ${job.pkg}/${job.activityName}", t)
                        null
                    } finally {
                        reportJobDone()
                    }
                })
            }

            val shortcutFutures = shortcutJobs.map { job ->
                pool.submit(Callable<PreparedShortcutIcon?> {
                    try {
                        val renderedPair = if (job.usePackMask && activeDayMask != null) {
                            val rawSc = HomePinnedShortcutScanner.loadShortcutSystemBitmap(
                                context = context,
                                packageName = job.shortcut.packageName,
                                bitmapPath = job.shortcut.bitmapPath,
                                sizePx = renderSize,
                            ) ?: return@Callable null
                            try {
                                renderMaskedIconPair(
                                    sourceBitmap = rawSc,
                                    variantKey = job.shortcut.entryKey,
                                    nightPackPkg = job.nightPackPkg,
                                    nightDrawableName = job.nightDrawableName,
                                    overrideParams = job.overrideParams,
                                )
                            } finally {
                                rawSc.recycle()
                            }
                        } else {
                            renderStaticIconPair(
                                customImageId = job.customImageId,
                                packPkg = job.packPkg,
                                drawableName = job.drawableName,
                                nightPackPkg = job.nightPackPkg,
                                nightDrawableName = job.nightDrawableName,
                                overrideParams = job.overrideParams,
                            )
                        } ?: return@Callable null

                        val dayFileName = shortcutIconFileName(job.shortcut.packageName, job.shortcut.shortcutId)
                        val nightBytes = renderedPair.second
                        val nightFileName = if (nightBytes != null) "night_$dayFileName" else null
                        PreparedShortcutIcon(
                            packageName = job.shortcut.packageName,
                            shortcutId = job.shortcut.shortcutId,
                            fileName = dayFileName,
                            pngBytes = renderedPair.first,
                            nightFileName = nightFileName,
                            nightPngBytes = nightBytes,
                            fromCard = job.fromCard,
                            fromPack = job.packPkg != null,
                        )
                    } catch (e: Error) {
                        throw e
                    } catch (t: Throwable) {
                        ModuleLog.w("HomeCustomIconEngine", "Failed rendering shortcut icon ${job.shortcut.entryKey}", t)
                        null
                    } finally {
                        reportJobDone()
                    }
                })
            }

            for (f in appFutures) {
                val item = f.get() ?: continue
                prepared += item
                if (item.fromCard) customCardCount++
                if (item.fromPack) packCount++
                if (item.fromFallback) fallbackCount++
                if (item.dynamicBundle != null) dynamicCount++
            }
            for (f in shortcutFutures) {
                val item = f.get() ?: continue
                preparedShortcuts += item
                if (item.fromCard) customCardCount++
                if (item.fromPack) packCount++
            }
        } finally {
            val pool = executor
            val workersTerminated = if (pool != null) {
                pool.shutdownNow()
                try {
                    pool.awaitTermination(5, TimeUnit.SECONDS)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    false
                }
            } else {
                true
            }
            if (workersTerminated) {
                dayMaskAssets?.recycle()
                nightMaskAssets?.recycle()
            }
        }

        if (prepared.isEmpty() && preparedShortcuts.isEmpty()) {
            error(tr("home_custom_icons_no_icons_to_apply", "没有可应用的自定义图标，请先启用图标包或为应用添加图标"))
        }

        val preparedActsByPkg = HashMap<String, HashSet<String>>()
        for (item in prepared) {
            if (item.activityName.isNotBlank()) {
                preparedActsByPkg.getOrPut(item.packageName) { HashSet() }.add(item.activityName)
            }
        }
        val primaryActivityByPkg = HashMap<String, String>()
        for ((pkg, launcherActs) in launcherActivitiesByPkg) {
            if (launcherActs.size <= 1) continue
            val preparedActs = preparedActsByPkg[pkg] ?: continue
            if (!launcherActs.all { it in preparedActs }) continue
            val launchAct = pm.getLaunchIntentForPackage(pkg)
                ?.component
                ?.className
                ?.let { normalizeActivityName(pkg, it) }
                ?.takeIf { it in preparedActs }
            val primary = launchAct ?: launcherActs.firstOrNull { it in preparedActs }
            if (primary != null) primaryActivityByPkg[pkg] = primary
        }

        val overriddenKeys = HashSet<String>()
        val overriddenPkgs = HashSet<String>()
        val dynamicPkgs = HashSet<String>()
        val dynamicCustomFilesToClear = LinkedHashSet<String>()
        val iconKeysByItem = ArrayList<Pair<PreparedIcon, Set<String>>>(prepared.size)
        fun MutableSet<String>.addActivityKeys(pkg: String, act: String) {
            if (act.isBlank()) return
            add(themeClassEntryName(pkg, act))
            add("$pkg#$act")
        }
        prepared.forEach { item ->
            val keys = LinkedHashSet<String>()
            val launcherActs = launcherActivitiesByPkg[item.packageName].orEmpty()
            // For multi-entry packages, only emit the package-level fallback icon from the primary
            // entry when every launcher entry is overridden, preserving untouched sibling entries.
            val includePackageKey = when {
                item.activityName.isBlank() -> true
                launcherActs.size <= 1 -> true
                else -> primaryActivityByPkg[item.packageName] == item.activityName
            }
            if (includePackageKey) {
                overriddenPkgs.add(item.packageName)
                keys.add(item.packageName)
                if (item.dynamicBundle != null) {
                    dynamicPkgs.add(item.packageName)
                }
            }
            keys.addActivityKeys(item.packageName, item.activityName)
            // Keep single-entry cards working if the app renamed its launcher activity.
            if (launcherActs.size == 1 && (preparedActsByPkg[item.packageName]?.size ?: 0) <= 1) {
                keys.addActivityKeys(item.packageName, launcherActs.first())
            }
            if (item.dynamicBundle != null && includePackageKey) {
                keys.forEach { k -> dynamicCustomFilesToClear.add("$k.png") }
            }
            overriddenKeys.addAll(keys)
            iconKeysByItem += item to keys
        }

        val preparedCount = prepared.size
        val preparedShortcutCount = preparedShortcuts.size
        val tempZip = File(context.cacheDir, "hc_home_icons_stage.zip")
        val tempCustomDir = File(context.cacheDir, "hc_customized_icons_stage")
        val tempShortcutDir = File(context.cacheDir, "hc_shortcut_icons_stage")
        val tempShortcutNoMaskFile = File(context.cacheDir, "hc_shortcut_nomask_stage")
        val tempAppNoMaskFile = File(context.cacheDir, "hc_app_nomask_stage")
        val tempBaseCopy = File(context.cacheDir, "hc_default_icons_copy.zip")
        try {
            if (tempCustomDir.exists()) tempCustomDir.deleteRecursively()
            tempCustomDir.mkdirs()
            if (tempShortcutDir.exists()) tempShortcutDir.deleteRecursively()
            tempShortcutDir.mkdirs()
            if (tempShortcutNoMaskFile.exists()) tempShortcutNoMaskFile.delete()
            if (tempAppNoMaskFile.exists()) tempAppNoMaskFile.delete()

            val shortcutIndexLines = ArrayList<String>(preparedShortcuts.size)
            val shortcutMaskLines = LinkedHashSet<String>(preparedShortcuts.size)
            for (sc in preparedShortcuts) {
                val safePkg = sc.packageName.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ').trim()
                val safeId = sc.shortcutId.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ').trim()
                if (safePkg.isEmpty() || safeId.isEmpty()) continue
                val outFile = File(tempShortcutDir, sc.fileName)
                outFile.writeBytes(sc.pngBytes)
                outFile.setReadable(true, false)
                val nightFileName = if (sc.nightFileName != null && sc.nightPngBytes != null) {
                    val nightOutFile = File(tempShortcutDir, sc.nightFileName)
                    nightOutFile.writeBytes(sc.nightPngBytes)
                    nightOutFile.setReadable(true, false)
                    sc.nightFileName
                } else {
                    ""
                }
                shortcutIndexLines += "$safePkg\t$safeId\t${sc.fileName}\t$nightFileName"
                shortcutMaskLines += "$safePkg\t$safeId"
            }
            val shortcutIndexFile = File(tempShortcutDir, "index.tsv")
            shortcutIndexFile.writeText(
                if (shortcutIndexLines.isEmpty()) "" else shortcutIndexLines.joinToString("\n", postfix = "\n"),
                Charsets.UTF_8,
            )
            shortcutIndexFile.setReadable(true, false)
            val disableSystemMask = settings.disableSystemMask
            val stagedShortcutNoMaskFile = if (shortcutMaskLines.isNotEmpty()) {
                val noMaskPayload = if (disableSystemMask) {
                    "#mode=skip\n" + shortcutMaskLines.joinToString("\n", postfix = "\n")
                } else {
                    "#mode=force\n" + shortcutMaskLines.joinToString("\n", postfix = "\n")
                }
                tempShortcutNoMaskFile.writeText(noMaskPayload, Charsets.UTF_8)
                tempShortcutNoMaskFile.setReadable(true, false)
                tempShortcutNoMaskFile
            } else {
                null
            }
            tempShortcutDir.setReadable(true, false)
            tempShortcutDir.setExecutable(true, false)

            if (prepared.isNotEmpty()) {
                val writtenNames = HashSet<String>()
                val preservedLayeredStems = HashSet<String>()
                val stagedCustomManifestNames = LinkedHashSet<String>()
                val customFilesToClear = LinkedHashSet<String>()
                var stripPoisonedMaskFlag = false
                var sanitizedRootTransformConfig: String? = null
                val densityDirs = listOf("res/drawable-xxxhdpi", "res/drawable-xxhdpi", "res/drawable-xhdpi", "res/drawable")
                val nightDensityDirs = listOf(
                    "nightmode/res/drawable-xxxhdpi",
                    "nightmode/res/drawable-xxhdpi",
                    "nightmode/res/drawable-xhdpi",
                    "nightmode/res/drawable",
                )

                ZipOutputStream(BufferedOutputStream(FileOutputStream(tempZip), 256 * 1024)).use { zip ->
                    // Even when preserveDefaultTheme is disabled (dropping stock pre-drawn app
                    // icons), keep stock system mask/transform configuration entries from the
                    // clean base archive so HyperOS's global IconCustomizer does not lose its
                    // rounded corner mask and turn icons inside third-party apps into sharp squares.
                    val baseZipFile = resolveReadableBaseThemeZip(tempBaseCopy)
                    if (baseZipFile != null) {
                        runCatching {
                            ZipFile(baseZipFile).use { baseZip ->
                                val stripPoisonedMask = baseZipHasPoisonedMask(baseZip)
                                stripPoisonedMaskFlag = stripPoisonedMask
                                val entries = baseZip.entries()
                                while (entries.hasMoreElements()) {
                                    val entry = entries.nextElement()
                                    if (entry.isDirectory) continue
                                    val name = entry.name
                                    if (!settings.preserveDefaultTheme && !isBaseThemeSystemAsset(name)) {
                                        continue
                                    }
                                    if (shouldSkipBaseEntry(
                                            entryName = name,
                                            overriddenPkgs = overriddenPkgs,
                                            overriddenKeys = overriddenKeys,
                                            dynamicOverridePkgs = dynamicPkgs,
                                            overrideDynamic = settings.overrideDynamicIcons,
                                            stripPoisonedMask = stripPoisonedMask,
                                        )
                                    ) {
                                        continue
                                    }
                                    if (settings.preserveDefaultTheme && !settings.overrideDynamicIcons) {
                                        recordPreservedLayeredStem(name, preservedLayeredStems)
                                    }
                                    if (writtenNames.add(name)) {
                                        copyBaseZipEntry(baseZip, entry, zip)?.let { sanitizedRootTransformConfig = it }
                                    }
                                }
                            }
                        }
                    }
                    // Ensure `/data/system/theme/icons` always defines `transform_config.xml` with
                    // `SupportLayerIcon="false"` (e.g. when a legacy poisoned config was stripped
                    // or no base archive was readable) so `ThemeResources` does not fall through
                    // to `/product/media/theme/default/icons`'s `SupportLayerIcon="true"`.
                    if (writtenNames.add("transform_config.xml")) {
                        zip.putNextEntry(ZipEntry("transform_config.xml"))
                        zip.write(FALLBACK_TRANSFORM_CONFIG_XML.toByteArray(Charsets.UTF_8))
                        zip.closeEntry()
                    }
                    if ((stripPoisonedMaskFlag || settings.writeNightModeIcons) &&
                        writtenNames.add("nightmode/transform_config.xml")
                    ) {
                        // Reuse sanitized root transform_config.xml (preserving stock ConfigIconMask)
                        // so Dark Mode never loses the system rounded icon mask for unadapted apps.
                        val nightTransformXml = sanitizedRootTransformConfig ?: FALLBACK_TRANSFORM_CONFIG_XML
                        zip.putNextEntry(ZipEntry("nightmode/transform_config.xml"))
                        zip.write(nightTransformXml.toByteArray(Charsets.UTF_8))
                        zip.closeEntry()
                    }

                    for ((item, fileKeys) in iconKeysByItem) {
                        val dayCrc = computeCrc32(item.pngBytes)
                        val nightCrc = item.nightPngBytes?.let { computeCrc32(it) }
                        for (key in fileKeys) {
                            for (dir in densityDirs) {
                                val dayPath = "$dir/$key.png"
                                if (writtenNames.add(dayPath)) {
                                    writeStoredZipEntry(zip, dayPath, item.pngBytes, dayCrc)
                                }
                            }
                            if (item.nightPngBytes != null && nightCrc != null) {
                                for (dir in nightDensityDirs) {
                                    val nightPath = "$dir/$key.png"
                                    if (writtenNames.add(nightPath)) {
                                        writeStoredZipEntry(zip, nightPath, item.nightPngBytes, nightCrc)
                                    }
                                }
                            }
                            // Static icons are mirrored into /data/system/theme_magic/customized_icons/
                            // ONLY when Dark Mode icons are disabled: HyperOS's ModIconSource reads
                            // customized_icons/ before ThemeIconSource and has no nightmode/ variant,
                            // so skipping customized_icons/ lets ThemeIconSource serve both day and
                            // nightmode/ PNGs from /data/system/theme/icons seamlessly.
                            val isPreservedLayered = !settings.overrideDynamicIcons &&
                                (item.packageName in preservedLayeredStems || key in preservedLayeredStems)
                            if (item.dynamicBundle == null && item.packageName !in dynamicPkgs && !isPreservedLayered) {
                                val fileName = "$key.png"
                                if (isSafeCustomPngFileName(fileName)) {
                                    if (!settings.writeNightModeIcons) {
                                        val directFile = File(tempCustomDir, fileName)
                                        if (!directFile.exists()) {
                                            directFile.writeBytes(item.pngBytes)
                                            directFile.setReadable(true, false)
                                        }
                                        stagedCustomManifestNames.add(fileName)
                                    } else {
                                        customFilesToClear.add(fileName)
                                    }
                                }
                            } else if (isPreservedLayered && isSafeCustomPngFileName("$key.png")) {
                                customFilesToClear.add("$key.png")
                            }
                        }
                        val bundle = item.dynamicBundle
                        if (bundle != null && item.packageName in dynamicPkgs) {
                            for ((relPath, data) in bundle.entries) {
                                val entryPath = "fancy_icons/${bundle.folderName}/$relPath"
                                if (writtenNames.add(entryPath)) {
                                    if (relPath.endsWith(".png", ignoreCase = true)) {
                                        writeStoredZipEntry(zip, entryPath, data, computeCrc32(data))
                                    } else {
                                        zip.putNextEntry(ZipEntry(entryPath))
                                        zip.write(data)
                                        zip.closeEntry()
                                    }
                                }
                            }
                        }
                    }
                }

                for (bn in dynamicCustomFilesToClear) {
                    if (isSafeCustomPngFileName(bn) && bn !in stagedCustomManifestNames) {
                        customFilesToClear.add(bn)
                    }
                }
                if (customFilesToClear.isNotEmpty()) {
                    val clearStageFile = File(tempCustomDir, ".hc_clear_stage")
                    clearStageFile.writeText(
                        customFilesToClear.joinToString("\n", postfix = "\n"),
                        Charsets.UTF_8,
                    )
                    clearStageFile.setReadable(true, false)
                }
                if (stagedCustomManifestNames.isNotEmpty()) {
                    val manifestStageFile = File(tempCustomDir, ".hc_manifest_stage")
                    manifestStageFile.writeText(
                        stagedCustomManifestNames.joinToString("\n", postfix = "\n"),
                        Charsets.UTF_8,
                    )
                    manifestStageFile.setReadable(true, false)
                }

                val stagedAppNoMaskFile = buildAppNoMaskStageFile(
                    targetFile = tempAppNoMaskFile,
                    disableSystemMask = disableSystemMask,
                    targets = iconKeysByItem.map { (item, fileKeys) ->
                        AppMaskTarget(item.packageName, item.activityName, fileKeys)
                    },
                    launcherActivitiesByPkg = launcherActivitiesByPkg,
                    primaryActivityByPkg = primaryActivityByPkg,
                    preservedLayeredStems = preservedLayeredStems,
                )

                // Release large in-memory PNG byte arrays and pack Resources before spawning root install.
                prepared.clear()
                preparedShortcuts.clear()
                iconKeysByItem.clear()
                dayPackResourcesCache.clear()
                nightPackResourcesCache.clear()

                tempZip.setReadable(true, false)
                tempCustomDir.setReadable(true, false)
                tempCustomDir.setExecutable(true, false)

                installThemeIconsArchive(
                    cacheDir = context.cacheDir,
                    archiveFile = tempZip,
                    customizedIconsStageDir = tempCustomDir,
                    shortcutIconsStageDir = tempShortcutDir,
                    hasShortcuts = preparedShortcutCount > 0,
                    shortcutNoMaskStageFile = stagedShortcutNoMaskFile,
                    appNoMaskStageFile = stagedAppNoMaskFile,
                    launcherPaths = launcherPaths,
                    preserveDefaultTheme = settings.preserveDefaultTheme,
                    disableLaunchIconFill = settings.disableLaunchIconFill,
                    writeNightModeIcons = settings.writeNightModeIcons,
                    clearCache = settings.clearLauncherCache,
                    restartLauncher = settings.autoRestartLauncher,
                )
            } else {
                preparedShortcuts.clear()
                dayPackResourcesCache.clear()
                nightPackResourcesCache.clear()
                installShortcutIconsOnly(
                    cacheDir = context.cacheDir,
                    shortcutIconsStageDir = tempShortcutDir,
                    hasShortcuts = preparedShortcutCount > 0,
                    shortcutNoMaskStageFile = stagedShortcutNoMaskFile,
                    appNoMaskStageFile = null,
                    launcherPaths = launcherPaths,
                    disableLaunchIconFill = settings.disableLaunchIconFill,
                    writeNightModeIcons = settings.writeNightModeIcons,
                    clearCache = settings.clearLauncherCache,
                    restartLauncher = settings.autoRestartLauncher,
                )
            }
        } finally {
            runCatching { tempZip.delete() }
            runCatching { tempCustomDir.deleteRecursively() }
            runCatching { tempShortcutDir.deleteRecursively() }
            runCatching { tempShortcutNoMaskFile.delete() }
            runCatching { tempAppNoMaskFile.delete() }
            runCatching { tempBaseCopy.delete() }
        }

        return HomeCustomIconsApplyResult(
            totalApplied = preparedCount + preparedShortcutCount,
            customCardApplied = customCardCount,
            iconPackApplied = packCount,
            shortcutApplied = preparedShortcutCount,
            dynamicApplied = dynamicCount,
            fallbackApplied = fallbackCount,
        )
    }

    private fun resolveReadableBaseThemeZip(copyTarget: File): File? {
        val direct = listOf(
            File(HOME_DEFAULT_THEME_ICONS_PATH),
            File(HOME_PROVISION_THEME_ICONS_PATH),
        ).firstOrNull { it.isFile && it.canRead() && it.length() > 0L }
        if (direct != null) return direct

        // Fallback via root if SELinux/permissions prevent direct read of default theme archive.
        // Always prefer stock system theme archives before icons.hc_backup so clean system masks win.
        val targetPath = copyTarget.absolutePath.replace("'", "'\\''")
        val script =
            "for p in '$HOME_DEFAULT_THEME_ICONS_PATH' '$HOME_PROVISION_THEME_ICONS_PATH' '$HOME_THEME_ICONS_BACKUP_PATH'; do " +
                "if [ -f \"\$p\" ] && [ -s \"\$p\" ]; then cp -f \"\$p\" '$targetPath' && chmod 0644 '$targetPath' && exit 0; fi; " +
                "done; exit 1"
        val res = runSuCommand(script)
        return if (res.exitCode == 0 && copyTarget.isFile && copyTarget.length() > 0L) copyTarget else null
    }

    private fun baseZipHasPoisonedMask(baseZip: ZipFile): Boolean {
        for (name in listOf("transform_config.xml", "nightmode/transform_config.xml")) {
            val entry = baseZip.getEntry(name) ?: continue
            val text = runCatching {
                baseZip.getInputStream(entry).bufferedReader(Charsets.UTF_8).use { it.readText() }
            }.getOrNull() ?: continue
            if (text.contains(POISONED_MASK_CONFIG_MARKER)) return true
        }
        return false
    }

    private fun computeCrc32(data: ByteArray): Long {
        val crc = CRC32()
        crc.update(data)
        return crc.value
    }

    private fun writeStoredZipEntry(
        zip: ZipOutputStream,
        name: String,
        data: ByteArray,
        crc32Value: Long,
    ) {
        val entry = ZipEntry(name).apply {
            method = ZipEntry.STORED
            size = data.size.toLong()
            compressedSize = data.size.toLong()
            crc = crc32Value
        }
        zip.putNextEntry(entry)
        zip.write(data)
        zip.closeEntry()
    }

    internal fun sanitizeTransformConfigXml(rawXml: String): String {
        if (!rawXml.contains("SupportLayerIcon", ignoreCase = true)) return rawXml
        return SUPPORT_LAYER_ICON_TAG_REGEX.replace(rawXml) { tagMatch ->
            XML_TRUE_VALUE_REGEX.replace(tagMatch.value) { valMatch ->
                "${valMatch.groupValues[1]}${valMatch.groupValues[2]}false${valMatch.groupValues[2]}"
            }
        }
    }

    private fun copyBaseZipEntry(
        baseZip: ZipFile,
        entry: ZipEntry,
        outZip: ZipOutputStream,
    ): String? {
        val name = entry.name
        if (name.equals("transform_config.xml", ignoreCase = true) ||
            name.equals("nightmode/transform_config.xml", ignoreCase = true)
        ) {
            val rawXml = baseZip.getInputStream(entry).bufferedReader(Charsets.UTF_8).use { it.readText() }
            val sanitized = sanitizeTransformConfigXml(rawXml)
            outZip.putNextEntry(ZipEntry(name))
            outZip.write(sanitized.toByteArray(Charsets.UTF_8))
            outZip.closeEntry()
            return if (name.equals("transform_config.xml", ignoreCase = true)) sanitized else null
        }
        if (entry.method == ZipEntry.STORED && entry.size >= 0L && entry.crc >= 0L) {
            val copyEntry = ZipEntry(name).apply {
                method = ZipEntry.STORED
                size = entry.size
                compressedSize = entry.size
                crc = entry.crc
            }
            outZip.putNextEntry(copyEntry)
            baseZip.getInputStream(entry).use { it.copyTo(outZip) }
            outZip.closeEntry()
        } else if (name.endsWith(".png", ignoreCase = true)) {
            val data = baseZip.getInputStream(entry).use { it.readBytes() }
            writeStoredZipEntry(outZip, name, data, computeCrc32(data))
        } else {
            outZip.putNextEntry(ZipEntry(name))
            baseZip.getInputStream(entry).use { it.copyTo(outZip) }
            outZip.closeEntry()
        }
        return null
    }

    private fun isSafeCustomPngFileName(fileName: String): Boolean =
        fileName.matches(SAFE_CUSTOM_PNG_REGEX) && !fileName.startsWith(".") && ".." !in fileName

    /**
     * Restores any backed-up entries in `$CDIR/.hc_backup` and cleans previously managed HC PNGs
     * without ever overwriting `$CDIR`'s own directory ownership/mode/SELinux context.
     * Runs under `set -e` so `.hc_backup` / `.hc_manifest` are only removed after restore succeeds.
     */
    private fun StringBuilder.appendRestoreCustomizedIconsBackup() {
        append("if [ -f \"\$CDIR/.hc_manifest\" ] || [ -d \"\$CDIR/.hc_backup\" ]; then ")
        append("if [ -s \"\$CDIR/.hc_manifest\" ]; then ")
        append("(cd \"\$CDIR\" && tr '\\n' '\\0' < .hc_manifest | xargs -0 rm -f -- 2>/dev/null) || true; ")
        append("fi; ")
        append("if [ -d \"\$CDIR/.hc_backup\" ]; then ")
        append("for f in \"\$CDIR/.hc_backup\"/*; do [ -f \"\$f\" ] || continue; mv -f \"\$f\" \"\$CDIR/\"; done; ")
        append("fi; ")
        append("(chown system_theme:system_theme \"\$CDIR\" 2>/dev/null || chown 9801:9801 \"\$CDIR\" 2>/dev/null || true); ")
        append("chmod 0775 \"\$CDIR\" 2>/dev/null || true; ")
        append("(chcon u:object_r:theme_data_file:s0 \"\$CDIR\" 2>/dev/null || restorecon \"\$CDIR\" 2>/dev/null || true); ")
        append("(find \"\$CDIR\" -maxdepth 1 -name '*.png' -exec chown system_theme:system_theme {} + 2>/dev/null || ")
        append("find \"\$CDIR\" -maxdepth 1 -name '*.png' -exec chown 9801:9801 {} + 2>/dev/null || true); ")
        append("find \"\$CDIR\" -maxdepth 1 -name '*.png' -exec chmod 0644 {} + 2>/dev/null || true; ")
        append("(find \"\$CDIR\" -maxdepth 1 -name '*.png' -exec chcon --reference=\"\$CDIR\" {} + 2>/dev/null || ")
        append("find \"\$CDIR\" -maxdepth 1 -name '*.png' -exec chcon u:object_r:theme_data_file:s0 {} + 2>/dev/null || ")
        append("restorecon -R \"\$CDIR\" 2>/dev/null || true); ")
        append("rm -rf \"\$CDIR/.hc_manifest\" \"\$CDIR/.hc_backup\"; ")
        append("fi; ")
    }

    fun restoreSystemIcons(clearCache: Boolean, restartLauncher: Boolean, context: Context? = null) {
        ensureRootAvailable()
        val launcherPaths = resolveLauncherPaths(context)
        val lData = launcherPaths.dataDir
        val lDeData = launcherPaths.deDataDir
        val uid = launcherPaths.userId
        val script = buildString {
            append("set -e; ")
            if (restartLauncher) {
                append("(am force-stop --user $uid $HOME_LAUNCHER_PACKAGE 2>/dev/null || am force-stop --user current $HOME_LAUNCHER_PACKAGE 2>/dev/null || am force-stop $HOME_LAUNCHER_PACKAGE 2>/dev/null || true); ")
            }
            append("if [ -f '$HOME_THEME_ICONS_BACKUP_PATH' ]; then ")
            append("mv -f '$HOME_THEME_ICONS_BACKUP_PATH' '$HOME_THEME_ICONS_PATH'; ")
            append("(chown system_theme:system_theme '$HOME_THEME_ICONS_PATH' 2>/dev/null || chown 9801:9801 '$HOME_THEME_ICONS_PATH' 2>/dev/null || chown system:system '$HOME_THEME_ICONS_PATH' 2>/dev/null || true); ")
            append("chmod 0644 '$HOME_THEME_ICONS_PATH'; ")
            append("(chcon --reference=/data/system/theme '$HOME_THEME_ICONS_PATH' 2>/dev/null || chcon u:object_r:theme_data_file:s0 '$HOME_THEME_ICONS_PATH' 2>/dev/null || restorecon '$HOME_THEME_ICONS_PATH' 2>/dev/null || true); ")
            append("touch '$HOME_THEME_ICONS_PATH' 2>/dev/null || true; ")
            append("else rm -f '$HOME_THEME_ICONS_PATH'; fi; ")
            append("rm -f '$HOME_THEME_ICONS_BACKUP_PATH.tmp' '$HOME_THEME_ICONS_PATH.hc_tmp' 2>/dev/null || true; ")
            append("CDIR='$HOME_CUSTOMIZED_ICONS_DIR'; ")
            appendRestoreCustomizedIconsBackup()
            appendRestoreDefaultIconFlag()
            append("rm -f '$lData/files/$HOME_ICON_NO_CLIP_FLAG_NAME' '$lData/files/$HOME_ICON_NO_CLIP_FLAG_NAME.tmp' 2>/dev/null || true; ")
            append("rm -f '$lData/files/$HOME_NIGHT_ICONS_FLAG_NAME' '$lData/files/$HOME_NIGHT_ICONS_FLAG_NAME.tmp' 2>/dev/null || true; ")
            // Remove staged in-launcher pinned shortcut icons, mask rules, and any legacy system_server dir.
            append("rm -rf '$lData/files/$HOME_SHORTCUT_ICONS_SUBDIR_NAME' '$lData/files/$HOME_SHORTCUT_ICONS_SUBDIR_NAME.tmp' 2>/dev/null || true; ")
            append("rm -rf '$LEGACY_SHORTCUT_ICONS_DIR' 2>/dev/null || true; ")
            append("rmdir '$LEGACY_SHORTCUT_ICONS_ROOT_DIR' 2>/dev/null || true; ")
            append("rm -f '$lData/files/hyperchanger-shortcut-nomask' '$lData/files/hyperchanger-shortcut-nomask.tmp' 2>/dev/null || true; ")
            append("rm -f '$lData/files/$HOME_APP_NOMASK_FILE_NAME' '$lData/files/$HOME_APP_NOMASK_FILE_NAME.tmp' 2>/dev/null || true; ")
            if (clearCache) {
                append("rm -rf '$lData/cache'/* '$lData/code_cache'/* '$lDeData/cache'/* '$lDeData/code_cache'/* 2>/dev/null || true; ")
            }
            if (restartLauncher) {
                append("(am force-stop --user $uid $HOME_LAUNCHER_PACKAGE 2>/dev/null || am force-stop --user current $HOME_LAUNCHER_PACKAGE 2>/dev/null || am force-stop $HOME_LAUNCHER_PACKAGE 2>/dev/null || true); ")
                append("PIDS=\$(pidof $HOME_LAUNCHER_PACKAGE 2>/dev/null || true); [ -n \"\$PIDS\" ] && kill -15 \$PIDS 2>/dev/null || true; ")
            }
        }
        val result = runSuCommand(script)
        if (result.exitCode != 0) {
            error(result.output.trim().ifBlank { "Exit code ${result.exitCode}" })
        }
        triggerSystemIconHotRefresh(launcherPaths)
    }

    fun checkThemeIconsStatus(): Pair<Boolean, Boolean> {
        val result = runSuCommand(
            "printf '%s:%s' \"$( [ -f '$HOME_THEME_ICONS_PATH' ] && echo 1 || echo 0 )\" \"$( [ -f '$HOME_THEME_ICONS_BACKUP_PATH' ] && echo 1 || echo 0 )\"",
        )
        if (result.exitCode != 0) return false to false
        val parts = result.output.trim().split(":")
        return (parts.getOrNull(0) == "1") to (parts.getOrNull(1) == "1")
    }

    private fun themeClassEntryName(pkg: String, activity: String): String =
        if (activity.startsWith(pkg)) activity else "$pkg#$activity"

    internal fun isBaseThemeSystemAsset(entryName: String): Boolean {
        val normalized = entryName.trimStart('/').removePrefix("nightmode/")
        if (normalized.isEmpty()) return false
        if (normalized.startsWith("fancy_icons/") ||
            normalized.startsWith("layer_animating_icons/") ||
            normalized.startsWith("maml_adaptive_icons/") ||
            normalized.startsWith("miui_mod_icons/")
        ) {
            return false
        }
        val baseName = normalized.substringAfterLast('/')
        if (baseName.isEmpty()) return false
        if (baseName in SYSTEM_MASK_FILES) return true

        // Keep root-level or res/values|res/xml theme configuration XMLs (never per-app folders).
        if (normalized.endsWith(".xml", ignoreCase = true)) {
            if ('/' !in normalized) return true
            val parent = normalized.substringBeforeLast('/')
            if (parent.startsWith("res/values") || parent.startsWith("res/xml")) return true
        }

        // Keep global icon mask/background/border/pattern/shadow/shortcut/folder drawables directly
        // inside a res/drawable* directory (never nested inside a per-app <pkg>/ subfolder).
        if (normalized.startsWith("res/drawable")) {
            val subPath = normalized.substringAfter('/', "")
            val afterDensity = subPath.substringAfter('/', "")
            if (afterDensity.isEmpty() || '/' in afterDensity) return false
            val lower = afterDensity.lowercase(Locale.US)
            val stem = when {
                lower.endsWith(".9.png") -> lower.removeSuffix(".9.png")
                lower.endsWith(".png") -> lower.removeSuffix(".png")
                lower.endsWith(".webp") -> lower.removeSuffix(".webp")
                lower.endsWith(".xml") -> lower.removeSuffix(".xml")
                else -> return false
            }
            if ('.' in stem) return false
            return SYSTEM_THEME_ASSET_PREFIXES.any { stem.startsWith(it) } || stem.contains("icon_mask")
        }
        return false
    }

    private fun shouldSkipBaseEntry(
        entryName: String,
        overriddenPkgs: Set<String>,
        overriddenKeys: Set<String>,
        dynamicOverridePkgs: Set<String>,
        overrideDynamic: Boolean,
        stripPoisonedMask: Boolean,
    ): Boolean {
        val normalized = entryName.trimStart('/').removePrefix("nightmode/")
        val baseName = normalized.substringAfterLast('/')
        if (stripPoisonedMask && baseName in SYSTEM_MASK_FILES) {
            return true
        }
        if (normalized.startsWith("fancy_icons/") ||
            normalized.startsWith("layer_animating_icons/") ||
            normalized.startsWith("maml_adaptive_icons/") ||
            normalized.startsWith("miui_mod_icons/")
        ) {
            val remainder = normalized.substringAfter('/')
            val folderOrFile = remainder.substringBefore('/').removeSuffix(".png")
            if (folderOrFile in dynamicOverridePkgs) {
                return true
            }
            if (normalized.startsWith("miui_mod_icons/")) {
                if (folderOrFile in overriddenPkgs || folderOrFile in overriddenKeys) {
                    return true
                }
            } else {
                // Return early for preserved dynamic/layered folders so internal asset PNGs
                // inside `fancy_icons/<pkg>/` are never stripped by the flat PNG check below.
                return overrideDynamic && (folderOrFile in overriddenPkgs || folderOrFile in overriddenKeys)
            }
        }
        if (normalized.endsWith(".png", ignoreCase = true)) {
            val stem = baseName.removeSuffix(".png").removeSuffix(".PNG")
            if (stem in overriddenKeys || stem in overriddenPkgs) {
                return true
            }
            if ((overrideDynamic || dynamicOverridePkgs.isNotEmpty()) && stem.lastOrNull()?.isDigit() == true) {
                // Also skip layered icon slices like <pkg>_0.png, <pkg>_1.png
                val layerStem = stem.replace(LAYER_SUFFIX_REGEX, "")
                if (layerStem != stem) {
                    if (layerStem in dynamicOverridePkgs) return true
                    if (overrideDynamic && (layerStem in overriddenKeys || layerStem in overriddenPkgs)) {
                        return true
                    }
                }
            }
        }
        return false
    }

    private fun StringBuilder.appendRestoreDefaultIconFlag() {
        append("if [ -f '$HOME_DEFAULT_ICON_FLAG_BACKUP_PATH' ]; then ")
        append("ORIG_FLAG=\$(tr -d '\\r\\n' < '$HOME_DEFAULT_ICON_FLAG_BACKUP_PATH' 2>/dev/null || true); ")
        append("case \"\$ORIG_FLAG\" in ''|*[!0-9]*) ")
        append("settings delete global $HOME_DEFAULT_ICON_SETTING_KEY 2>/dev/null || true ;; ")
        append("*) settings put global $HOME_DEFAULT_ICON_SETTING_KEY \"\$ORIG_FLAG\" 2>/dev/null || true ;; ")
        append("esac; ")
        append("rm -f '$HOME_DEFAULT_ICON_FLAG_BACKUP_PATH'; ")
        append("fi; ")
    }

    private fun shortcutIconFileName(packageName: String, shortcutId: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest("$packageName\u0000$shortcutId".toByteArray(Charsets.UTF_8))
        val hex = buildString(24) {
            for (i in 0 until 12) {
                append(String.format(Locale.US, "%02x", digest[i].toInt() and 0xFF))
            }
        }
        return "sc_$hex.png"
    }

    private fun writeRawTarHeader(
        out: BufferedOutputStream,
        nameBytes: ByteArray,
        prefixBytes: ByteArray,
        size: Long,
        typeFlag: Char,
        isDir: Boolean,
    ) {
        val header = ByteArray(512)
        System.arraycopy(nameBytes, 0, header, 0, minOf(nameBytes.size, 100))
        val modeBytes = (if (isDir) "0000755\u0000" else "0000644\u0000").toByteArray(Charsets.US_ASCII)
        System.arraycopy(modeBytes, 0, header, 100, modeBytes.size)
        val zeroId = "0000000\u0000".toByteArray(Charsets.US_ASCII)
        System.arraycopy(zeroId, 0, header, 108, zeroId.size)
        System.arraycopy(zeroId, 0, header, 116, zeroId.size)
        val sizeStr = String.format(Locale.US, "%011o\u0000", if (isDir) 0L else size)
        System.arraycopy(sizeStr.toByteArray(Charsets.US_ASCII), 0, header, 124, 12)
        val mtimeStr = "00000000000\u0000".toByteArray(Charsets.US_ASCII)
        System.arraycopy(mtimeStr, 0, header, 136, 12)
        for (i in 148 until 156) header[i] = ' '.code.toByte()
        header[156] = typeFlag.code.toByte()
        val magic = "ustar\u000000".toByteArray(Charsets.US_ASCII)
        System.arraycopy(magic, 0, header, 257, 8)
        if (prefixBytes.isNotEmpty()) {
            System.arraycopy(prefixBytes, 0, header, 345, minOf(prefixBytes.size, 155))
        }
        var checksum = 0
        for (b in header) checksum += b.toInt() and 0xFF
        val chkStr = String.format(Locale.US, "%06o\u0000 ", checksum)
        System.arraycopy(chkStr.toByteArray(Charsets.US_ASCII), 0, header, 148, 8)
        out.write(header)
    }

    private fun writeTarHeader(out: BufferedOutputStream, relPath: String, size: Long, isDir: Boolean) {
        val normalized = relPath.trimStart('/')
        val fullBytes = normalized.toByteArray(Charsets.UTF_8)
        val typeFlag = if (isDir) '5' else '0'
        if (fullBytes.size <= 100) {
            writeRawTarHeader(out, fullBytes, ByteArray(0), size, typeFlag, isDir)
            return
        }
        val slash = normalized.lastIndexOf('/')
        if (slash > 0) {
            val prefixBytes = normalized.substring(0, slash).toByteArray(Charsets.UTF_8)
            val nameBytes = normalized.substring(slash + 1).toByteArray(Charsets.UTF_8)
            if (prefixBytes.size <= 155 && nameBytes.size <= 100) {
                writeRawTarHeader(out, nameBytes, prefixBytes, size, typeFlag, isDir)
                return
            }
        }
        // Emit a GNU LongLink ('L') header for paths whose basename exceeds USTAR's 100-byte limit
        // (e.g. long `<pkg>#<activity>.png` filenames); Android Toybox `tar` supports type 'L'.
        val longPayload = ByteArray(fullBytes.size + 1)
        System.arraycopy(fullBytes, 0, longPayload, 0, fullBytes.size)
        writeRawTarHeader(
            out = out,
            nameBytes = "././@LongLink".toByteArray(Charsets.US_ASCII),
            prefixBytes = ByteArray(0),
            size = longPayload.size.toLong(),
            typeFlag = 'L',
            isDir = false,
        )
        out.write(longPayload)
        val padLen = (512 - (longPayload.size % 512)) % 512
        if (padLen > 0) out.write(ByteArray(padLen))
        writeRawTarHeader(
            out = out,
            nameBytes = fullBytes.copyOf(minOf(fullBytes.size, 99)),
            prefixBytes = ByteArray(0),
            size = size,
            typeFlag = typeFlag,
            isDir = isDir,
        )
    }

    private fun packStageBundleTar(
        tarFile: File,
        archiveFile: File?,
        customizedIconsStageDir: File?,
        shortcutIconsStageDir: File?,
        shortcutNoMaskStageFile: File?,
        appNoMaskStageFile: File?,
    ) {
        val padBuf = ByteArray(512)
        fun writeFileEntry(out: BufferedOutputStream, relPath: String, file: File) {
            val len = file.length()
            writeTarHeader(out, relPath, len, isDir = false)
            file.inputStream().use { input ->
                val buf = ByteArray(32 * 1024)
                while (true) {
                    val r = input.read(buf)
                    if (r <= 0) break
                    out.write(buf, 0, r)
                }
            }
            val rem = ((512L - (len % 512L)) % 512L).toInt()
            if (rem > 0) out.write(padBuf, 0, rem)
        }
        BufferedOutputStream(FileOutputStream(tarFile), 256 * 1024).use { out ->
            if (archiveFile != null && archiveFile.isFile) {
                writeFileEntry(out, "icons.zip", archiveFile)
            }
            if (customizedIconsStageDir != null && customizedIconsStageDir.isDirectory) {
                writeTarHeader(out, "custom/", 0L, isDir = true)
                customizedIconsStageDir.listFiles()?.forEach { child ->
                    if (child.isFile) writeFileEntry(out, "custom/${child.name}", child)
                }
            }
            if (shortcutIconsStageDir != null && shortcutIconsStageDir.isDirectory) {
                writeTarHeader(out, "shortcuts/", 0L, isDir = true)
                shortcutIconsStageDir.listFiles()?.forEach { child ->
                    if (child.isFile) writeFileEntry(out, "shortcuts/${child.name}", child)
                }
            }
            if (shortcutNoMaskStageFile != null && shortcutNoMaskStageFile.isFile && shortcutNoMaskStageFile.length() > 0L) {
                writeFileEntry(out, "shortcut_nomask", shortcutNoMaskStageFile)
            }
            if (appNoMaskStageFile != null && appNoMaskStageFile.isFile && appNoMaskStageFile.length() > 0L) {
                writeFileEntry(out, "app_nomask", appNoMaskStageFile)
            }
            // Two 512-byte NUL blocks mark end-of-archive.
            out.write(padBuf)
            out.write(padBuf)
        }
    }

    private fun StringBuilder.appendInstallShortcutStage(
        srcShortcutDirExpr: String,
        hasShortcuts: Boolean,
        shortcutNoMaskExpr: String?,
        launcherPaths: LauncherPaths,
    ) {
        // Clean up any legacy /data/system/hyperchanger/shortcut_icons directory from older builds.
        append("rm -rf '$LEGACY_SHORTCUT_ICONS_DIR' 2>/dev/null || true; ")
        append("rmdir '$LEGACY_SHORTCUT_ICONS_ROOT_DIR' 2>/dev/null || true; ")

        // Stage pinned shortcut day/night PNGs, `index.tsv`, and per-shortcut mask rules directly
        // inside com.miui.home/files so the native launcher hook serves them without system_server.
        val hasNoMaskFile = !shortcutNoMaskExpr.isNullOrEmpty()
        append("LDATA='${launcherPaths.dataDir}'; LFILES=\"\$LDATA/files\"; ")
        append("LSDIR=\"\$LFILES/$HOME_SHORTCUT_ICONS_SUBDIR_NAME\"; LNOMASK=\"\$LFILES/hyperchanger-shortcut-nomask\"; ")
        append("if [ -d \"\$LDATA\" ]; then ")
        append("LOWN=\$(stat -c '%u:%g' \"\$LDATA\" 2>/dev/null || true); ")
        append("LCTX=\$(ls -Zd \"\$LDATA\" 2>/dev/null || true); LCTX=\${LCTX%% *}; ")
        if (hasShortcuts || hasNoMaskFile) {
            append("if [ ! -d \"\$LFILES\" ]; then ")
            append("mkdir -p \"\$LFILES\"; ")
            append("[ -n \"\$LOWN\" ] && chown \"\$LOWN\" \"\$LFILES\" 2>/dev/null || true; ")
            append("chmod 0700 \"\$LFILES\" 2>/dev/null || true; ")
            append("case \"\$LCTX\" in *:*:*:*) chcon \"\$LCTX\" \"\$LFILES\" 2>/dev/null || true ;; esac; ")
            append("fi; ")
        }
        if (hasShortcuts) {
            append("SSC=$srcShortcutDirExpr; ")
            append("mkdir -p \"\$LSDIR\"; ")
            append("[ -n \"\$LOWN\" ] && chown \"\$LOWN\" \"\$LSDIR\" 2>/dev/null || true; ")
            append("chmod 0700 \"\$LSDIR\" 2>/dev/null || true; ")
            append("case \"\$LCTX\" in *:*:*:*) chcon \"\$LCTX\" \"\$LSDIR\" 2>/dev/null || true ;; esac; ")
            append("rm -f \"\$LSDIR/index.tsv.tmp\"; ")
            append("if [ -d \"\$SSC\" ]; then ")
            // Copy new PNGs via `set -e`-propagating loop and atomically swap index.tsv BEFORE
            // pruning stale PNGs so ENOSPC aborts cleanly and index.tsv never points at missing PNGs.
            append("for f in \"\$SSC\"/*.png; do [ -f \"\$f\" ] || continue; cp -f \"\$f\" \"\$LSDIR/\"; done; ")
            append("[ -n \"\$LOWN\" ] && find \"\$LSDIR\" -maxdepth 1 -name '*.png' -exec chown \"\$LOWN\" {} + 2>/dev/null || true; ")
            append("find \"\$LSDIR\" -maxdepth 1 -name '*.png' -exec chmod 0600 {} + 2>/dev/null || true; ")
            append("case \"\$LCTX\" in *:*:*:*) find \"\$LSDIR\" -maxdepth 1 -name '*.png' -exec chcon \"\$LCTX\" {} + 2>/dev/null || true ;; esac; ")
            append("if [ -f \"\$SSC/index.tsv\" ]; then ")
            append("cp -f \"\$SSC/index.tsv\" \"\$LSDIR/index.tsv.tmp\" || { rm -f \"\$LSDIR/index.tsv.tmp\" 2>/dev/null || true; exit 1; }; ")
            append("[ -n \"\$LOWN\" ] && chown \"\$LOWN\" \"\$LSDIR/index.tsv.tmp\" 2>/dev/null || true; ")
            append("chmod 0600 \"\$LSDIR/index.tsv.tmp\" 2>/dev/null || true; ")
            append("case \"\$LCTX\" in *:*:*:*) chcon \"\$LCTX\" \"\$LSDIR/index.tsv.tmp\" 2>/dev/null || true ;; esac; ")
            append("mv -f \"\$LSDIR/index.tsv.tmp\" \"\$LSDIR/index.tsv\"; ")
            append("fi; ")
            append("for f in \"\$LSDIR\"/*.png; do [ -f \"\$f\" ] || continue; bn=\${f##*/}; [ -f \"\$SSC/\$bn\" ] || rm -f \"\$f\"; done; ")
            append("fi; ")
        } else {
            append("rm -rf \"\$LSDIR\" \"\$LSDIR.tmp\" 2>/dev/null || true; ")
        }
        if (hasNoMaskFile) {
            append("SSCNM=$shortcutNoMaskExpr; ")
            append("LTMP=\$(mktemp \"\$LFILES/hyperchanger-shortcut-nomask.XXXXXX\" 2>/dev/null || echo \"\$LNOMASK.tmp\"); ")
            append("cp -f \"\$SSCNM\" \"\$LTMP\" || { rm -f \"\$LTMP\" 2>/dev/null || true; exit 1; }; ")
            append("[ -n \"\$LOWN\" ] && chown \"\$LOWN\" \"\$LTMP\" 2>/dev/null || true; ")
            append("chmod 0600 \"\$LTMP\" 2>/dev/null || true; ")
            append("case \"\$LCTX\" in *:*:*:*) chcon \"\$LCTX\" \"\$LTMP\" 2>/dev/null || true ;; esac; ")
            append("mv -f \"\$LTMP\" \"\$LNOMASK\"; ")
        } else {
            append("rm -f \"\$LNOMASK\" \"\$LNOMASK.tmp\" 2>/dev/null || true; ")
        }
        append("fi; ")
    }

    private fun recordPreservedLayeredStem(entryName: String, out: MutableSet<String>) {
        val normalized = entryName.trimStart('/').removePrefix("nightmode/")
        if (normalized.startsWith("fancy_icons/") ||
            normalized.startsWith("layer_animating_icons/") ||
            normalized.startsWith("maml_adaptive_icons/")
        ) {
            val stem = normalized.substringAfter('/').substringBefore('/').removeSuffix(".png")
            if (stem.isNotEmpty()) out.add(stem)
            return
        }
        if (normalized.endsWith(".png", ignoreCase = true)) {
            val stem = normalized.substringAfterLast('/').removeSuffix(".png").removeSuffix(".PNG")
            if (stem.lastOrNull()?.isDigit() == true) {
                val layerStem = stem.replace(LAYER_SUFFIX_REGEX, "")
                if (layerStem != stem && layerStem.isNotEmpty()) {
                    out.add(layerStem)
                }
            }
        }
    }

    private data class AppMaskTarget(
        val packageName: String,
        val activityName: String,
        val fileKeys: Set<String>,
    )

    private fun buildAppNoMaskStageFile(
        targetFile: File,
        disableSystemMask: Boolean,
        targets: List<AppMaskTarget>,
        launcherActivitiesByPkg: Map<String, Collection<String>>,
        primaryActivityByPkg: Map<String, String>,
        preservedLayeredStems: Set<String>,
    ): File? {
        val header = if (disableSystemMask) "#mode=skip" else "#mode=force"
        val wildcardPkgs = LinkedHashSet<String>()
        val specificEntries = LinkedHashSet<Pair<String, String>>()
        for (target in targets) {
            val safePkg = target.packageName.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ').trim()
            if (safePkg.isEmpty()) continue
            val launcherActs = launcherActivitiesByPkg[target.packageName].orEmpty()
            val isWildcard = target.activityName.isBlank() ||
                launcherActs.size <= 1 ||
                primaryActivityByPkg[target.packageName] == target.activityName
            if (isWildcard) {
                if (target.packageName in preservedLayeredStems) continue
                wildcardPkgs += safePkg
            } else {
                if (target.packageName in preservedLayeredStems || target.fileKeys.any { it in preservedLayeredStems }) {
                    continue
                }
                val safeAct = target.activityName.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ').trim()
                if (safeAct.isNotEmpty()) {
                    specificEntries += safePkg to safeAct
                }
            }
        }
        if (wildcardPkgs.isEmpty() && specificEntries.isEmpty()) return null
        val payload = buildString {
            append(header).append('\n')
            for (pkg in wildcardPkgs) {
                append(pkg).append("\t*\n")
            }
            for ((pkg, act) in specificEntries) {
                if (pkg in wildcardPkgs) continue
                append(pkg).append('\t').append(act).append('\n')
            }
        }
        targetFile.writeText(payload, Charsets.UTF_8)
        targetFile.setReadable(true, false)
        return targetFile
    }

    private fun StringBuilder.appendAppNoMaskStage(appNoMaskPathExpr: String?, launcherPaths: LauncherPaths) {
        append("LDATA='${launcherPaths.dataDir}'; LFILES=\"\$LDATA/files\"; LAPPMASK=\"\$LFILES/$HOME_APP_NOMASK_FILE_NAME\"; ")
        append("if [ -d \"\$LDATA\" ]; then ")
        if (!appNoMaskPathExpr.isNullOrEmpty()) {
            append("SAPPNM=$appNoMaskPathExpr; ")
            append("LOWN=\$(stat -c '%u:%g' \"\$LDATA\" 2>/dev/null || true); ")
            append("LCTX=\$(ls -Zd \"\$LDATA\" 2>/dev/null || true); LCTX=\${LCTX%% *}; ")
            append("if [ ! -d \"\$LFILES\" ]; then ")
            append("mkdir -p \"\$LFILES\"; ")
            append("[ -n \"\$LOWN\" ] && chown \"\$LOWN\" \"\$LFILES\" 2>/dev/null || true; ")
            append("chmod 0700 \"\$LFILES\" 2>/dev/null || true; ")
            append("case \"\$LCTX\" in *:*:*:*) chcon \"\$LCTX\" \"\$LFILES\" 2>/dev/null || true ;; esac; ")
            append("fi; ")
            append("LTMP=\$(mktemp \"\$LFILES/$HOME_APP_NOMASK_FILE_NAME.XXXXXX\" 2>/dev/null || echo \"\$LAPPMASK.tmp\"); ")
            append("cp -f \"\$SAPPNM\" \"\$LTMP\" || { rm -f \"\$LTMP\" 2>/dev/null || true; exit 1; }; ")
            append("[ -n \"\$LOWN\" ] && chown \"\$LOWN\" \"\$LTMP\" 2>/dev/null || true; ")
            append("chmod 0600 \"\$LTMP\" 2>/dev/null || true; ")
            append("case \"\$LCTX\" in *:*:*:*) chcon \"\$LCTX\" \"\$LTMP\" 2>/dev/null || true ;; esac; ")
            append("mv -f \"\$LTMP\" \"\$LAPPMASK\"; ")
        } else {
            append("rm -f \"\$LAPPMASK\" \"\$LAPPMASK.tmp\" 2>/dev/null || true; ")
        }
        append("fi; ")
    }

    private fun StringBuilder.appendLaunchIconFillStage(disableLaunchIconFill: Boolean, launcherPaths: LauncherPaths) {
        // When disabling launch/return edge-color fill & icon corner clipping for transparent/irregular icons:
        // 1) Set Settings.Global["is_default_icon"] = 1 so com.miui.home skips round-corner
        //    edge-color fill (fromImageWithRoundCornerFill) during launch/return animations.
        // 2) Stage the launcher-readable flag that zeroes SurfaceFlinger icon-layer corner clipping.
        val lData = launcherPaths.dataDir
        if (disableLaunchIconFill) {
            append("mkdir -p /data/system/theme 2>/dev/null || true; ")
            append("if [ ! -f '$HOME_DEFAULT_ICON_FLAG_BACKUP_PATH' ]; then ")
            append("ORIG_FLAG=\$(settings get global $HOME_DEFAULT_ICON_SETTING_KEY 2>/dev/null | tr -d '\\r\\n' || true); ")
            append("printf '%s\\n' \"\${ORIG_FLAG:-null}\" > '$HOME_DEFAULT_ICON_FLAG_BACKUP_PATH' 2>/dev/null || true; ")
            append("chmod 0644 '$HOME_DEFAULT_ICON_FLAG_BACKUP_PATH' 2>/dev/null || true; ")
            append("fi; ")
            append("settings put global $HOME_DEFAULT_ICON_SETTING_KEY 1 2>/dev/null || true; ")
            append("LDATA='$lData'; ")
            append("if [ -d \"\$LDATA\" ]; then ")
            append("LOWNER=\$(stat -c '%u:%g' \"\$LDATA\" 2>/dev/null || true); ")
            append("LCTX=\$(ls -Zd \"\$LDATA\" 2>/dev/null || true); LCTX=\${LCTX%% *}; ")
            append("LFILES=\"\$LDATA/files\"; ")
            append("if [ ! -d \"\$LFILES\" ]; then ")
            append("mkdir -p \"\$LFILES\" 2>/dev/null || true; ")
            append("[ -n \"\$LOWNER\" ] && chown \"\$LOWNER\" \"\$LFILES\" 2>/dev/null || true; ")
            append("chmod 700 \"\$LFILES\" 2>/dev/null || true; ")
            append("case \"\$LCTX\" in *:*:*:*) chcon \"\$LCTX\" \"\$LFILES\" 2>/dev/null || true ;; esac; ")
            append("fi; ")
            append("LFLAG=\"\$LFILES/$HOME_ICON_NO_CLIP_FLAG_NAME\"; ")
            append("LTMP=\$(mktemp \"\$LFILES/$HOME_ICON_NO_CLIP_FLAG_NAME.XXXXXX\" 2>/dev/null || echo \"\$LFLAG.tmp\"); ")
            append("if [ -n \"\$LTMP\" ]; then ")
            append("if printf '1\\n' > \"\$LTMP\" 2>/dev/null; then ")
            append("[ -n \"\$LOWNER\" ] && chown \"\$LOWNER\" \"\$LTMP\" 2>/dev/null || true; ")
            append("chmod 0600 \"\$LTMP\" 2>/dev/null || true; ")
            append("case \"\$LCTX\" in *:*:*:*) chcon \"\$LCTX\" \"\$LTMP\" 2>/dev/null || true ;; esac; ")
            append("mv -f \"\$LTMP\" \"\$LFLAG\" 2>/dev/null || rm -f \"\$LTMP\" 2>/dev/null || true; ")
            append("else rm -f \"\$LTMP\" 2>/dev/null || true; fi; ")
            append("fi; ")
            append("fi; ")
        } else {
            appendRestoreDefaultIconFlag()
            append("rm -f '$lData/files/$HOME_ICON_NO_CLIP_FLAG_NAME' '$lData/files/$HOME_ICON_NO_CLIP_FLAG_NAME.tmp' 2>/dev/null || true; ")
        }
    }

    private fun StringBuilder.appendNightIconsStage(writeNightModeIcons: Boolean, launcherPaths: LauncherPaths) {
        append("LDATA='${launcherPaths.dataDir}'; LFILES=\"\$LDATA/files\"; LNIGHT=\"\$LFILES/$HOME_NIGHT_ICONS_FLAG_NAME\"; ")
        append("if [ -d \"\$LDATA\" ]; then ")
        if (writeNightModeIcons) {
            append("LOWN=\$(stat -c '%u:%g' \"\$LDATA\" 2>/dev/null || true); ")
            append("LCTX=\$(ls -Zd \"\$LDATA\" 2>/dev/null || true); LCTX=\${LCTX%% *}; ")
            append("if [ ! -d \"\$LFILES\" ]; then ")
            append("mkdir -p \"\$LFILES\"; ")
            append("[ -n \"\$LOWN\" ] && chown \"\$LOWN\" \"\$LFILES\" 2>/dev/null || true; ")
            append("chmod 0700 \"\$LFILES\" 2>/dev/null || true; ")
            append("case \"\$LCTX\" in *:*:*:*) chcon \"\$LCTX\" \"\$LFILES\" 2>/dev/null || true ;; esac; ")
            append("fi; ")
            append("LTMP=\$(mktemp \"\$LFILES/$HOME_NIGHT_ICONS_FLAG_NAME.XXXXXX\" 2>/dev/null || echo \"\$LNIGHT.tmp\"); ")
            append("printf '1\\n' > \"\$LTMP\" || { rm -f \"\$LTMP\" 2>/dev/null || true; exit 1; }; ")
            append("[ -n \"\$LOWN\" ] && chown \"\$LOWN\" \"\$LTMP\" 2>/dev/null || true; ")
            append("chmod 0600 \"\$LTMP\" 2>/dev/null || true; ")
            append("case \"\$LCTX\" in *:*:*:*) chcon \"\$LCTX\" \"\$LTMP\" 2>/dev/null || true ;; esac; ")
            append("mv -f \"\$LTMP\" \"\$LNIGHT\"; ")
        } else {
            append("rm -f \"\$LNIGHT\" \"\$LNIGHT.tmp\" 2>/dev/null || true; ")
        }
        append("fi; ")
    }

    private fun installShortcutIconsOnly(
        cacheDir: File,
        shortcutIconsStageDir: File,
        hasShortcuts: Boolean,
        shortcutNoMaskStageFile: File?,
        appNoMaskStageFile: File? = null,
        launcherPaths: LauncherPaths,
        disableLaunchIconFill: Boolean,
        writeNightModeIcons: Boolean,
        clearCache: Boolean,
        restartLauncher: Boolean,
    ) {
        val lData = launcherPaths.dataDir
        val lDeData = launcherPaths.deDataDir
        val uid = launcherPaths.userId
        val hasShortcutNoMask = shortcutNoMaskStageFile != null && shortcutNoMaskStageFile.isFile && shortcutNoMaskStageFile.length() > 0L
        val hasAppNoMask = appNoMaskStageFile != null && appNoMaskStageFile.isFile && appNoMaskStageFile.length() > 0L
        val probeFile = File(shortcutIconsStageDir, "index.tsv").takeIf { it.isFile }
            ?: shortcutNoMaskStageFile?.takeIf { it.isFile }
            ?: appNoMaskStageFile?.takeIf { it.isFile }
        val canReadDirect = probeFile == null ||
            runSuCommand("test -r '${probeFile.absolutePath.replace("'", "'\\''")}'").exitCode == 0

        val srcShortcutDirExpr = if (canReadDirect) {
            "'${shortcutIconsStageDir.absolutePath.replace("'", "'\\''")}'"
        } else {
            "\"\$RSTAGE/shortcuts\""
        }
        val shortcutNoMaskExpr = if (!hasShortcutNoMask) {
            null
        } else if (canReadDirect) {
            "'${shortcutNoMaskStageFile.absolutePath.replace("'", "'\\''")}'"
        } else {
            "\"\$RSTAGE/shortcut_nomask\""
        }
        val appNoMaskExpr = if (!hasAppNoMask) {
            null
        } else if (canReadDirect) {
            "'${appNoMaskStageFile.absolutePath.replace("'", "'\\''")}'"
        } else {
            "\"\$RSTAGE/app_nomask\""
        }

        val script = buildString {
            append("set -e; ")
            if (!canReadDirect) {
                append("RSTAGE=\$(mktemp -d /data/local/tmp/hc_stage.XXXXXX); ")
                append("trap 'rm -rf \"\$RSTAGE\" 2>/dev/null || true' EXIT; ")
                append("chmod 0700 \"\$RSTAGE\"; ")
                append("tar -xf - -C \"\$RSTAGE\"; ")
            }
            if (restartLauncher) {
                append("(am force-stop --user $uid $HOME_LAUNCHER_PACKAGE 2>/dev/null || am force-stop --user current $HOME_LAUNCHER_PACKAGE 2>/dev/null || am force-stop $HOME_LAUNCHER_PACKAGE 2>/dev/null || true); ")
            }
            appendLaunchIconFillStage(disableLaunchIconFill, launcherPaths)
            appendAppNoMaskStage(appNoMaskExpr, launcherPaths)
            appendNightIconsStage(writeNightModeIcons, launcherPaths)
            appendInstallShortcutStage(srcShortcutDirExpr, hasShortcuts, shortcutNoMaskExpr, launcherPaths)
            if (clearCache) {
                append("rm -rf '$lData/cache'/* '$lData/code_cache'/* '$lDeData/cache'/* '$lDeData/code_cache'/* 2>/dev/null || true; ")
            }
            if (restartLauncher) {
                append("(am force-stop --user $uid $HOME_LAUNCHER_PACKAGE 2>/dev/null || am force-stop --user current $HOME_LAUNCHER_PACKAGE 2>/dev/null || am force-stop $HOME_LAUNCHER_PACKAGE 2>/dev/null || true); ")
                append("PIDS=\$(pidof $HOME_LAUNCHER_PACKAGE 2>/dev/null || true); [ -n \"\$PIDS\" ] && kill -15 \$PIDS 2>/dev/null || true; ")
            }
        }
        val result = if (canReadDirect) {
            runSuCommand(script)
        } else {
            val bundleTar = File(cacheDir, "hc_stage_bundle.tar")
            try {
                packStageBundleTar(
                    tarFile = bundleTar,
                    archiveFile = null,
                    customizedIconsStageDir = null,
                    shortcutIconsStageDir = if (hasShortcuts) shortcutIconsStageDir else null,
                    shortcutNoMaskStageFile = shortcutNoMaskStageFile,
                    appNoMaskStageFile = appNoMaskStageFile,
                )
                runSuCommandWithStdin(script, bundleTar)
            } finally {
                runCatching { bundleTar.delete() }
            }
        }
        if (result.exitCode != 0) {
            error(result.output.trim().ifBlank { "Exit code ${result.exitCode}" })
        }
    }

    private fun installThemeIconsArchive(
        cacheDir: File,
        archiveFile: File,
        customizedIconsStageDir: File,
        shortcutIconsStageDir: File,
        hasShortcuts: Boolean,
        shortcutNoMaskStageFile: File?,
        appNoMaskStageFile: File? = null,
        launcherPaths: LauncherPaths,
        preserveDefaultTheme: Boolean,
        disableLaunchIconFill: Boolean,
        writeNightModeIcons: Boolean,
        clearCache: Boolean,
        restartLauncher: Boolean,
    ) {
        val expectedSize = archiveFile.length()
        require(expectedSize > 22L) { "Generated icons archive is empty" }
        val tmpTarget = "$HOME_THEME_ICONS_PATH.hc_tmp"
        val srcZipPath = archiveFile.absolutePath.replace("'", "'\\''")
        val srcCustomDirPath = customizedIconsStageDir.absolutePath.replace("'", "'\\''")
        val hasShortcutNoMask = shortcutNoMaskStageFile != null && shortcutNoMaskStageFile.isFile && shortcutNoMaskStageFile.length() > 0L
        val hasAppNoMask = appNoMaskStageFile != null && appNoMaskStageFile.isFile && appNoMaskStageFile.length() > 0L
        val lData = launcherPaths.dataDir
        val lDeData = launcherPaths.deDataDir
        val uid = launcherPaths.userId

        // Probe cache readability once BEFORE mutating /data/system/theme so the install script
        // executes strictly once. If cacheDir is invisible to root's mount namespace, stream a
        // single tar bundle of all staged files (icons.zip, custom/, shortcuts/, nomask files).
        val canReadDirect = runSuCommand("test -r '$srcZipPath'").exitCode == 0
        val zipPathExpr = if (canReadDirect) "'$srcZipPath'" else "\"\$RSTAGE/icons.zip\""
        val customDirExpr = if (canReadDirect) "'$srcCustomDirPath'" else "\"\$RSTAGE/custom\""
        val shortcutDirExpr = if (canReadDirect) {
            "'${shortcutIconsStageDir.absolutePath.replace("'", "'\\''")}'"
        } else {
            "\"\$RSTAGE/shortcuts\""
        }
        val shortcutNoMaskExpr = if (!hasShortcutNoMask) {
            null
        } else if (canReadDirect) {
            "'${shortcutNoMaskStageFile.absolutePath.replace("'", "'\\''")}'"
        } else {
            "\"\$RSTAGE/shortcut_nomask\""
        }
        val appNoMaskExpr = if (!hasAppNoMask) {
            null
        } else if (canReadDirect) {
            "'${appNoMaskStageFile.absolutePath.replace("'", "'\\''")}'"
        } else {
            "\"\$RSTAGE/app_nomask\""
        }

        val script = buildString {
            append("set -e; ")
            if (!canReadDirect) {
                append("RSTAGE=\$(mktemp -d /data/local/tmp/hc_stage.XXXXXX); ")
                append("trap 'rm -rf \"\$RSTAGE\" 2>/dev/null || true' EXIT; ")
                append("chmod 0700 \"\$RSTAGE\"; ")
                append("tar -xf - -C \"\$RSTAGE\"; ")
            }
            if (restartLauncher) {
                append("(am force-stop --user $uid $HOME_LAUNCHER_PACKAGE 2>/dev/null || am force-stop --user current $HOME_LAUNCHER_PACKAGE 2>/dev/null || am force-stop $HOME_LAUNCHER_PACKAGE 2>/dev/null || true); ")
            }
            append("SZIP=$zipPathExpr; SCUST=$customDirExpr; ")
            append("mkdir -p /data/system/theme; ")
            append("if [ -f '$HOME_THEME_ICONS_PATH' ] && [ ! -f '$HOME_THEME_ICONS_BACKUP_PATH' ]; then ")
            append("cp -pf '$HOME_THEME_ICONS_PATH' '$HOME_THEME_ICONS_BACKUP_PATH.tmp' || { rm -f '$HOME_THEME_ICONS_BACKUP_PATH.tmp' 2>/dev/null || true; exit 1; }; ")
            append("mv -f '$HOME_THEME_ICONS_BACKUP_PATH.tmp' '$HOME_THEME_ICONS_BACKUP_PATH'; fi; ")
            append("cp -f \"\$SZIP\" '$tmpTarget' || { rm -f '$tmpTarget' 2>/dev/null || true; exit 1; }; ")
            append("ACTUAL=\$(wc -c < '$tmpTarget' | tr -d ' '); ")
            append("if [ \"\$ACTUAL\" != '$expectedSize' ]; then rm -f '$tmpTarget'; echo \"Archive size mismatch: \$ACTUAL != $expectedSize\"; exit 2; fi; ")
            append("(chown system_theme:system_theme '$tmpTarget' 2>/dev/null || chown 9801:9801 '$tmpTarget' 2>/dev/null || chown system:system '$tmpTarget' 2>/dev/null || true); ")
            append("chmod 0644 '$tmpTarget'; ")
            append("(chcon --reference=/data/system/theme '$tmpTarget' 2>/dev/null || chcon u:object_r:theme_data_file:s0 '$tmpTarget' 2>/dev/null || true); ")
            append("mv -f '$tmpTarget' '$HOME_THEME_ICONS_PATH'; ")
            append("(restorecon '$HOME_THEME_ICONS_PATH' 2>/dev/null || true); ")
            append("touch '$HOME_THEME_ICONS_PATH' 2>/dev/null || true; ")

            // Sync direct PNG overrides into /data/system/theme_magic/customized_icons/.
            append("CDIR='$HOME_CUSTOMIZED_ICONS_DIR'; ")
            append("mkdir -p \"\$CDIR\"; ")
            append("(chown system_theme:system_theme \"\$CDIR\" 2>/dev/null || chown 9801:9801 \"\$CDIR\" 2>/dev/null || true); ")
            append("chmod 0775 \"\$CDIR\" 2>/dev/null || true; ")
            append("(chcon u:object_r:theme_data_file:s0 \"\$CDIR\" 2>/dev/null || restorecon \"\$CDIR\" 2>/dev/null || true); ")
            // 1) Clean previously managed entries and restore any backup safely.
            appendRestoreCustomizedIconsBackup()
            append("mkdir -p \"\$CDIR/.hc_backup\"; ")
            // 2) Atomically move (same-FS `mv -f`, zero extra blocks) pre-existing customized_icons/
            //    PNGs that will be overwritten or cleared into `.hc_backup/` BEFORE writing `.hc_manifest`
            //    or copying any HC PNGs, so ENOSPC mid-copy never loses or corrupts original icons.
            if (!preserveDefaultTheme) {
                append("for f in \"\$CDIR\"/*.png; do [ -f \"\$f\" ] || continue; mv -f \"\$f\" \"\$CDIR/.hc_backup/\"; done; ")
            }
            append("if [ -d \"\$SCUST\" ]; then ")
            if (preserveDefaultTheme) {
                append("for f in \"\$SCUST\"/*.png; do ")
                append("[ -f \"\$f\" ] || continue; ")
                append("bn=\${f##*/}; ")
                append("if [ -f \"\$CDIR/\$bn\" ] && [ ! -f \"\$CDIR/.hc_backup/\$bn\" ]; then mv -f \"\$CDIR/\$bn\" \"\$CDIR/.hc_backup/\$bn\"; fi; ")
                append("done; ")
            }
            // Remove any pre-existing non-HC PNG in customized_icons/ that would shadow
            // fancy_icons/ dynamic icons or nightmode/ ThemeIconSource static icons (moved to .hc_backup first).
            append("if [ -s \"\$SCUST/.hc_clear_stage\" ]; then ")
            append("while IFS= read -r bn; do ")
            append("[ -n \"\$bn\" ] || continue; ")
            append("if [ -f \"\$CDIR/\$bn\" ]; then ")
            append("if [ ! -f \"\$CDIR/.hc_backup/\$bn\" ]; then mv -f \"\$CDIR/\$bn\" \"\$CDIR/.hc_backup/\$bn\"; ")
            append("else rm -f \"\$CDIR/\$bn\"; fi; ")
            append("fi; ")
            append("done < \"\$SCUST/.hc_clear_stage\"; ")
            append("fi; ")
            append("if [ -f \"\$SCUST/.hc_manifest_stage\" ]; then ")
            append("cp -f \"\$SCUST/.hc_manifest_stage\" \"\$CDIR/.hc_manifest\"; ")
            append("chmod 0644 \"\$CDIR/.hc_manifest\" 2>/dev/null || true; ")
            append("fi; ")
            if (!preserveDefaultTheme) {
                append("if [ ! -f \"\$CDIR/.hc_manifest\" ]; then touch \"\$CDIR/.hc_manifest\"; chmod 0644 \"\$CDIR/.hc_manifest\" 2>/dev/null || true; fi; ")
            }
            // 3) Copy staged PNGs via `set -e`-propagating loop and fix owner/mode/SELinux context.
            append("for f in \"\$SCUST\"/*.png; do [ -f \"\$f\" ] || continue; cp -f \"\$f\" \"\$CDIR/\"; done; ")
            append("(find \"\$CDIR\" -maxdepth 1 -name '*.png' -exec chown system_theme:system_theme {} + 2>/dev/null || ")
            append("find \"\$CDIR\" -maxdepth 1 -name '*.png' -exec chown 9801:9801 {} + 2>/dev/null || true); ")
            append("find \"\$CDIR\" -maxdepth 1 -name '*.png' -exec chmod 0644 {} +; ")
            append("(find \"\$CDIR\" -maxdepth 1 -name '*.png' -exec chcon --reference=\"\$CDIR\" {} + 2>/dev/null || ")
            append("find \"\$CDIR\" -maxdepth 1 -name '*.png' -exec chcon u:object_r:theme_data_file:s0 {} + 2>/dev/null || ")
            append("restorecon -R \"\$CDIR\" 2>/dev/null || true); ")
            append("fi; ")
            if (!preserveDefaultTheme) {
                append("if [ ! -f \"\$CDIR/.hc_manifest\" ]; then touch \"\$CDIR/.hc_manifest\"; chmod 0644 \"\$CDIR/.hc_manifest\" 2>/dev/null || true; fi; ")
            }

            appendLaunchIconFillStage(disableLaunchIconFill, launcherPaths)

            appendAppNoMaskStage(appNoMaskExpr, launcherPaths)

            appendNightIconsStage(writeNightModeIcons, launcherPaths)

            appendInstallShortcutStage(shortcutDirExpr, hasShortcuts, shortcutNoMaskExpr, launcherPaths)

            if (clearCache) {
                append("rm -rf '$lData/cache'/* '$lData/code_cache'/* '$lDeData/cache'/* '$lDeData/code_cache'/* 2>/dev/null || true; ")
            }
            if (restartLauncher) {
                append("(am force-stop --user $uid $HOME_LAUNCHER_PACKAGE 2>/dev/null || am force-stop --user current $HOME_LAUNCHER_PACKAGE 2>/dev/null || am force-stop $HOME_LAUNCHER_PACKAGE 2>/dev/null || true); ")
                append("PIDS=\$(pidof $HOME_LAUNCHER_PACKAGE 2>/dev/null || true); [ -n \"\$PIDS\" ] && kill -15 \$PIDS 2>/dev/null || true; ")
            }
        }

        val result = if (canReadDirect) {
            runSuCommand(script)
        } else {
            val bundleTar = File(cacheDir, "hc_stage_bundle.tar")
            try {
                packStageBundleTar(
                    tarFile = bundleTar,
                    archiveFile = archiveFile,
                    customizedIconsStageDir = customizedIconsStageDir,
                    shortcutIconsStageDir = if (hasShortcuts) shortcutIconsStageDir else null,
                    shortcutNoMaskStageFile = shortcutNoMaskStageFile,
                    appNoMaskStageFile = appNoMaskStageFile,
                )
                runSuCommandWithStdin(script, bundleTar)
            } finally {
                runCatching { bundleTar.delete() }
            }
        }
        if (result.exitCode != 0) {
            error(result.output.trim().ifBlank { "Exit code ${result.exitCode}" })
        }
        triggerSystemIconHotRefresh(launcherPaths)
    }

    /**
     * Triggers Xiaomi Themes' icon configuration reload (`resetIcons()` +
     * `MiuiConfiguration.sendThemeConfigurationChangeMsg(0x8L)`) via [ThemeManagerIconRefreshHook]
     * inside `com.android.thememanager`, refreshing SystemUI, minus-one screen, Settings, Recents,
     * and Launcher without rebooting.
     *
     * Intentionally omits `miui.intent.action.ACTION_THEME_CHANGED`, because that broadcast wakes
     * `miui.drm.ThemeReceiver` which validates `/data/system/theme/icons` against `/data/system/theme/rights/`
     * and deletes/reverts unsigned archives to the stock default theme.
     *
     * If `com.android.thememanager` was still running an older process from before a module update,
     * the first call returns `Result: null`; restarting `com.android.thememanager` once lets LSPosed
     * inject the updated hook cleanly on the retry.
     */
    private fun triggerSystemIconHotRefresh(launcherPaths: LauncherPaths) {
        val uid = launcherPaths.userId
        val cmd = buildString {
            append("call_refresh() { ")
            append("content call --uri '$THEME_PROVIDER_URI' --method '$THEME_PROVIDER_METHOD_REFRESH_ICONS' --user $uid 2>&1 ")
            append("|| content call --uri '$THEME_PROVIDER_URI' --method '$THEME_PROVIDER_METHOD_REFRESH_ICONS' 2>&1 || true; ")
            append("}; ")
            append("OUT=\$(call_refresh); ")
            append("case \"\$OUT\" in *ok=true*) ;; *) ")
            append("(am force-stop --user $uid com.android.thememanager 2>/dev/null || am force-stop --user current com.android.thememanager 2>/dev/null || am force-stop com.android.thememanager 2>/dev/null || true); ")
            append("OUT=\$(call_refresh); ")
            append(";; esac; ")
            append("printf '%s\\n' \"\$OUT\"")
        }
        val output = runCatching { runRootText(cmd, timeoutMs = 10_000L) }.getOrNull()
        if (output == null || !output.contains("ok=true")) {
            ModuleLog.w(
                "HomeCustomIconEngine",
                "System icon hot-refresh did not report ok=true (user=$uid): ${output?.trim().orEmpty()}",
            )
        }
    }

    private fun isSuMountNsSupported(): Boolean? {
        suMountNsSupported?.let { return it }
        return synchronized(suMountNsLock) {
            suMountNsSupported ?: run {
                if (execSuBytes(arrayOf("su", "-M", "-c", "true"), 3_000L) != null) {
                    suMountNsSupported = true
                    true
                } else if (execSuBytes(arrayOf("su", "-c", "true"), 3_000L) != null) {
                    suMountNsSupported = false
                    false
                } else {
                    null
                }
            }
        }
    }

    internal fun runRootText(command: String, timeoutMs: Long = 20_000L): String? {
        val bytes = runRootBytes(command, timeoutMs) ?: return null
        return bytes.toString(Charsets.UTF_8)
    }

    internal fun runRootBytes(command: String, timeoutMs: Long = 5_000L): ByteArray? {
        val useMountNs = isSuMountNsSupported() ?: return null
        val cmd = if (useMountNs) arrayOf("su", "-M", "-c", command) else arrayOf("su", "-c", command)
        return execSuBytes(cmd, timeoutMs)
    }

    private fun execSuBytes(command: Array<String>, timeoutMs: Long): ByteArray? {
        var process: Process? = null
        return try {
            process = ProcessBuilder(*command)
                .redirectErrorStream(false)
                .start()
            val out = ByteArrayOutputStream()
            val overflow = AtomicBoolean(false)
            val readerThread = Thread {
                try {
                    process.inputStream.use { input ->
                        val buffer = ByteArray(8192)
                        var total = 0
                        while (true) {
                            val read = input.read(buffer)
                            if (read <= 0) break
                            total += read
                            if (total > MAX_ROOT_READ_BYTES) {
                                overflow.set(true)
                                runCatching { process.destroyForcibly() }
                                break
                            }
                            out.write(buffer, 0, read)
                        }
                    }
                } catch (_: Exception) {
                }
            }
            val errThread = Thread {
                try {
                    process.errorStream.use { err ->
                        val sink = ByteArray(1024)
                        while (err.read(sink) > 0) {
                            // Drain stderr so child process cannot block on pipe buffer.
                        }
                    }
                } catch (_: Exception) {
                }
            }
            readerThread.start()
            errThread.start()
            val finished = process.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
            if (!finished) {
                process.destroyForcibly()
                return null
            }
            readerThread.join(3_000L)
            errThread.join(500L)
            if (readerThread.isAlive || overflow.get()) {
                process.destroyForcibly()
                return null
            }
            if (process.exitValue() == 0) out.toByteArray() else null
        } catch (_: Exception) {
            null
        } finally {
            runCatching { process?.destroy() }
        }
    }

    private fun ensureRootAvailable() {
        val check = runSuCommand("id")
        if (check.exitCode != 0 || !check.output.contains("uid=0")) {
            error(tr("未获得 Root 权限（su 被拒绝、未授权或不可用）", "未获得 Root 权限（su 被拒绝、未授权或不可用）"))
        }
    }

    private fun runSuCommand(command: String): SuResult {
        val useMountNs = isSuMountNsSupported() == true
        val cmd = if (useMountNs) arrayOf("su", "-M", "-c", command) else arrayOf("su", "-c", command)
        return runCatching {
            val process = ProcessBuilder(*cmd)
                .redirectErrorStream(true)
                .start()
            val output = process.inputStream.bufferedReader().use { it.readText() }
            val code = process.waitFor()
            SuResult(code, output)
        }.getOrElse { error ->
            SuResult(-1, error.message ?: error.javaClass.simpleName)
        }
    }

    private fun runSuCommandWithStdin(command: String, stdinFile: File): SuResult {
        var process: Process? = null
        return try {
            val useMountNs = isSuMountNsSupported() == true
            val cmd = if (useMountNs) arrayOf("su", "-M", "-c", command) else arrayOf("su", "-c", command)
            val proc = ProcessBuilder(*cmd)
                .redirectErrorStream(true)
                .start()
            process = proc
            val outputLock = Any()
            val outputBuf = StringBuilder()
            // Drain combined stdout/stderr concurrently while streaming stdin to avoid pipe deadlock.
            val readerThread = Thread {
                runCatching {
                    proc.inputStream.bufferedReader().use { reader ->
                        val buf = CharArray(4096)
                        while (true) {
                            val n = reader.read(buf)
                            if (n <= 0) break
                            synchronized(outputLock) {
                                if (outputBuf.length < 128 * 1024) {
                                    outputBuf.append(buf, 0, minOf(n, 128 * 1024 - outputBuf.length))
                                }
                            }
                        }
                    }
                }
            }
            readerThread.start()
            try {
                proc.outputStream.use { out ->
                    stdinFile.inputStream().use { input -> input.copyTo(out) }
                    out.flush()
                }
            } catch (_: Exception) {
            }
            val code = proc.waitFor()
            readerThread.join(5_000L)
            if (readerThread.isAlive) {
                runCatching { proc.inputStream.close() }
                readerThread.join(1_000L)
            }
            val output = synchronized(outputLock) { outputBuf.toString() }
            SuResult(code, output)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            runCatching { process?.destroyForcibly() }
            SuResult(-1, e.message ?: "Interrupted")
        } catch (error: Throwable) {
            runCatching { process?.destroyForcibly() }
            SuResult(-1, error.message ?: error.javaClass.simpleName)
        }
    }

    internal fun bitmapToPngBytes(bitmap: Bitmap): ByteArray = bitmapToPng(bitmap)

    private fun bitmapToPng(bitmap: Bitmap): ByteArray {
        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        return out.toByteArray()
    }

    private data class SuResult(val exitCode: Int, val output: String)
}
