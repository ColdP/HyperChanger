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
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.os.LocaleList
import org.json.JSONArray
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.security.MessageDigest
import java.text.Collator
import java.util.Calendar
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.regex.Pattern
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
internal const val HOME_SHORTCUT_ICONS_ROOT_DIR = "/data/system/hyperchanger"
internal const val HOME_SHORTCUT_ICONS_DIR = "/data/system/hyperchanger/shortcut_icons"
internal const val HOME_SHORTCUT_ICONS_INDEX_PATH = "$HOME_SHORTCUT_ICONS_DIR/index.json"
internal const val HOME_LAUNCHER_PACKAGE = "com.miui.home"
private const val HOME_DEFAULT_ICON_SETTING_KEY = "is_default_icon"
internal const val HOME_ICON_NO_CLIP_FLAG_NAME = "hyperchanger-icon-no-clip"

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

// Explicit maskless theme passthrough for HyperOS 4 (com.miui.home):
// Simply omitting SYSTEM_MASK_FILES causes ThemeResourcesSystem to fall back to
// /product/media/theme/default/icons (isFullMask=true -> solid white rounded-rect backing).
// Defining a non-full configiconmask path plus an opaque square icon_mask.png and transparent
// icon_background/pattern/border PNGs routes IconComposer through renderThemed with
// whiteBacking=false and preserves irregular contours & drop shadows without cropping.
private const val MASKLESS_TRANSFORM_CONFIG_XML =
    "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n" +
        "<IconTransform>\n" +
        "    <Config name=\"configiconmask\" value=\"M4,4 L96,4 L96,96 L4,96 Z\" />\n" +
        "    <OverridedIrregularContentWidth value=\"59dp\" />\n" +
        "    <OverridedIrregularContentHeight value=\"59dp\" />\n" +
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

internal data class IconPackCatalog(
    val packageName: String,
    val byComponent: Map<String, String>,
    val byPackage: Map<String, String>,
    val byShortcut: Map<String, String> = emptyMap(),
    val calendarByComponent: Map<String, String> = emptyMap(),
    val calendarByPackage: Map<String, String> = emptyMap(),
    val calendarPrefixes: Set<String> = emptySet(),
    val zeroPaddedCalendarPrefixes: Set<String> = emptySet(),
    val fallbackCalendarPrefix: String? = null,
    val dynamicClocks: Map<String, DynamicClockSpec> = emptyMap(),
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
                context.packageManager.getActivityInfo(ComponentName(packageName, normalizedActivity), 0)
            }.getOrNull()
            if (activityInfo != null) {
                val label = resolveLocalizedActivityLabel(context, activityInfo, locales)
                if (label.isNotEmpty()) return label
            }
        }
        val appInfo = runCatching { context.packageManager.getApplicationInfo(packageName, 0) }.getOrNull()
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
        val resolved = pm.queryIntentActivities(intent, 0)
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
                pm.queryIntentActivities(Intent(action), PackageManager.GET_META_DATA)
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
        val res = runCatching { pm.getResourcesForApplication(packPackage) }.getOrNull() ?: return null
        val byComponent = LinkedHashMap<String, String>()
        val byPackage = LinkedHashMap<String, String>()
        val byShortcut = LinkedHashMap<String, String>()
        val calendarByComponent = LinkedHashMap<String, String>()
        val calendarByPackage = LinkedHashMap<String, String>()
        val calendarPrefixes = LinkedHashSet<String>()
        var fallbackCalendarPrefix: String? = null
        val dynamicClocks = LinkedHashMap<String, DynamicClockSpec>()
        val allDrawables = LinkedHashSet<String>()
        val today = Calendar.getInstance().get(Calendar.DAY_OF_MONTH).coerceIn(1, 31)

        var stream: InputStream? = null
        var xmlParser: android.content.res.XmlResourceParser? = null
        try {
            val xmlId = res.getIdentifier("appfilter", "xml", packPackage)
            val parser: XmlPullParser = if (xmlId != 0) {
                res.getXml(xmlId).also { xmlParser = it }
            } else {
                val rawId = res.getIdentifier("appfilter", "raw", packPackage)
                stream = if (rawId != 0) {
                    res.openRawResource(rawId)
                } else {
                    val packContext = context.createPackageContext(packPackage, 0)
                    packContext.assets.open("appfilter.xml")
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
                                allDrawables.add(drawable)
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
                                    if (fallbackCalendarPrefix == null) fallbackCalendarPrefix = prefix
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
                    }
                }
                ev = parser.next()
            }
        } catch (_: Exception) {
            if (byComponent.isEmpty() && byPackage.isEmpty() && byShortcut.isEmpty() &&
                calendarByComponent.isEmpty() && calendarByPackage.isEmpty() &&
                fallbackCalendarPrefix == null && allDrawables.isEmpty()
            ) {
                return null
            }
        } finally {
            runCatching { xmlParser?.close() }
            runCatching { stream?.close() }
        }

        // Detect zero-padded calendar naming (prefix_01..prefix_09) once per declared prefix.
        val zeroPaddedCalendarPrefixes = LinkedHashSet<String>()
        for (prefix in calendarPrefixes) {
            val hasUnpadded1 = res.getIdentifier("${prefix}1", "drawable", packPackage) != 0 ||
                res.getIdentifier("${prefix}1", "mipmap", packPackage) != 0
            val isZeroPadded = !hasUnpadded1 && (
                res.getIdentifier("${prefix}01", "drawable", packPackage) != 0 ||
                    res.getIdentifier("${prefix}01", "mipmap", packPackage) != 0
                )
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

        return IconPackCatalog(
            packageName = packPackage,
            byComponent = byComponent,
            byPackage = byPackage,
            byShortcut = byShortcut,
            calendarByComponent = calendarByComponent,
            calendarByPackage = calendarByPackage,
            calendarPrefixes = calendarPrefixes,
            zeroPaddedCalendarPrefixes = zeroPaddedCalendarPrefixes,
            fallbackCalendarPrefix = fallbackCalendarPrefix,
            dynamicClocks = dynamicClocks,
            allDrawables = allDrawables.sorted(),
        )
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
        val res = runCatching { context.packageManager.getResourcesForApplication(packPackage) }.getOrNull()
            ?: return null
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

        val layerSave = canvas.saveLayer(0f, 0f, size.toFloat(), size.toFloat(), null)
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
        canvas.restoreToCount(layerSave)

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

        if (hasNight && nightDimPercent != null) {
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
        fun catalogFor(packPkg: String): IconPackCatalog? {
            if (packPkg.isBlank()) return null
            return catalogCache.getOrPut(packPkg) { loadIconPackCatalog(context, packPkg) }
        }
        val catalog = if (settings.iconPackEnabled && settings.iconPackPackage.isNotBlank()) {
            catalogFor(settings.iconPackPackage)
        } else {
            null
        }

        val pm = context.packageManager
        val launchableApps = queryLaunchableApps(context)
        val launcherActivitiesByPkg = LinkedHashMap<String, LinkedHashSet<String>>()
        for (app in launchableApps) {
            val set = launcherActivitiesByPkg.getOrPut(app.packageName) { LinkedHashSet() }
            if (app.activityName.isNotBlank()) set.add(app.activityName)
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
        for (app in launchableApps) {
            val target = IconTarget(app.packageName, app.activityName)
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
            val dynamicBundle: DynamicFancyIconBundle? = null,
        )

        data class PreparedShortcutIcon(
            val packageName: String,
            val shortcutId: String,
            val fileName: String,
            val pngBytes: ByteArray,
            val fromCard: Boolean,
        )

        val prepared = ArrayList<PreparedIcon>()
        val preparedShortcuts = ArrayList<PreparedShortcutIcon>()
        val translatedDynamicPkgs = HashSet<String>()
        var customCardCount = 0
        var packCount = 0
        var dynamicCount = 0
        var fallbackCount = 0
        val totalTargets = (targets.size + shortcutTargets.size).coerceAtLeast(1)
        var processed = 0

        val renderSize = settings.renderParams.outputSizePx
        for (target in targets.values) {
            processed++
            onProgress(processed, totalTargets)

            val pkg = target.packageName
            val activityName = target.activityName
            val card = cardsByKey[target.key] ?: legacyCardsByPkg[pkg]
            val overrideParams = card?.overrideParams
            var rawBitmap: Bitmap? = null
            var dynamicBundle: DynamicFancyIconBundle? = null
            var fromCard = false
            var fromPack = false
            var fromFallback = false

            var resolvedPackPkg: String? = null
            var resolvedPackCatalog: IconPackCatalog? = null
            var resolvedDrawableName: String? = null
            var manualNonDefaultDrawable = false

            if (card != null) {
                when (card.selectionType) {
                    HomeIconSelectionType.SYSTEM -> {
                        // Explicitly kept as system default icon.
                        continue
                    }
                    HomeIconSelectionType.CUSTOM_IMAGE -> {
                        if (card.selectedCustomImageId.isNotBlank()) {
                            rawBitmap = store.loadAssetBitmap(card.selectedCustomImageId, maxOf(512, renderSize))
                            fromCard = rawBitmap != null
                        }
                    }
                    HomeIconSelectionType.ICON_PACK -> {
                        val packPkg = card.selectedPackPackage.ifBlank { settings.iconPackPackage }
                        if (packPkg.isNotBlank()) {
                            val packCatalog = catalogFor(packPkg)
                            val useDirectDrawable = card.selectedPackDrawable.isNotBlank() &&
                                (card.activityName.isNotBlank() || !card.packAutoSelected)
                            val autoDrawable = packCatalog?.resolveDrawable(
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
            }

            if (resolvedPackPkg != null && resolvedPackCatalog != null) {
                val drawableName = resolvedDrawableName.orEmpty()
                val effectiveActivity = activityName.ifBlank { card?.activityName.orEmpty() }
                // MIUI fancy_icons/<pkg>/ applies package-wide, so restrict to single-entry apps
                // to avoid clobbering sibling launcher activities in multi-entry packages.
                val singleLauncherEntry = activityName.isBlank() || (launcherActivitiesByPkg[pkg]?.size ?: 0) <= 1
                if (settings.adaptDynamicPackIcons && singleLauncherEntry && pkg !in translatedDynamicPkgs) {
                    // 1) Dynamic clock (<dynamic-clock> + AdaptiveIconDrawable / LayerDrawable)
                    val clockSpec = if (drawableName.isNotBlank()) resolvedPackCatalog.dynamicClocks[drawableName] else null
                    if (clockSpec != null) {
                        dynamicBundle = HomeDynamicPackIconTranslator.translateClock(
                            context = context,
                            packageName = pkg,
                            packPackage = resolvedPackPkg,
                            drawableName = drawableName,
                            spec = clockSpec,
                            renderSize = renderSize,
                            settings = settings,
                            overrideParams = overrideParams,
                        )
                    }
                    // 2) Dynamic calendar (<calendar component="..." prefix="..." />)
                    if (dynamicBundle == null) {
                        val mappedCalPrefix = resolvedPackCatalog.resolveCalendarPrefix(
                            pkg,
                            effectiveActivity,
                            settings.preferActivityMatch,
                        )
                        // Also allow manually picking a calendar day drawable (e.g. calendar_23) for an app
                        // omitted from the pack's <calendar> list (common for Xiaomi Calendar on global packs).
                        val inferredCalPrefix = if (drawableName.isNotBlank()) {
                            resolvedPackCatalog.matchCalendarPrefixByDrawable(drawableName)
                        } else {
                            null
                        }
                        val activeCalPrefix = when {
                            inferredCalPrefix != null -> inferredCalPrefix
                            mappedCalPrefix != null && !manualNonDefaultDrawable -> mappedCalPrefix
                            else -> null
                        }
                        if (activeCalPrefix != null) {
                            dynamicBundle = HomeDynamicPackIconTranslator.translateCalendar(
                                context = context,
                                packageName = pkg,
                                packPackage = resolvedPackPkg,
                                prefix = activeCalPrefix,
                                renderSize = renderSize,
                                settings = settings,
                                overrideParams = overrideParams,
                            )
                        }
                    }
                }

                if (dynamicBundle != null) {
                    translatedDynamicPkgs.add(pkg)
                    fromPack = true
                } else if (drawableName.isNotBlank()) {
                    rawBitmap = loadPackBitmap(context, resolvedPackPkg, drawableName, renderSize)
                    fromPack = rawBitmap != null
                    if (card != null) fromCard = rawBitmap != null
                } else {
                    fromCard = false
                }
            }

            if (dynamicBundle != null) {
                prepared += PreparedIcon(
                    packageName = pkg,
                    activityName = activityName,
                    pngBytes = dynamicBundle.fallbackDayPng,
                    nightPngBytes = dynamicBundle.fallbackNightPng,
                    fromCard = fromCard,
                    dynamicBundle = dynamicBundle,
                )
                if (fromCard) customCardCount++
                if (fromPack) packCount++
                dynamicCount++
                continue
            }

            if (rawBitmap == null) {
                val explicitlySystem = card?.selectionType == HomeIconSelectionType.SYSTEM
                if (settings.fallbackUnmatched && !explicitlySystem) {
                    rawBitmap = loadAppSystemBitmap(context, pkg, renderSize)
                    fromFallback = rawBitmap != null
                }
            }
            if (rawBitmap == null) continue

            val globalParams = if (fromFallback) fallbackRenderParams(renderSize) else settings.renderParams
            val appOverride = if (fromFallback) null else overrideParams
            val rendered = renderCustomIconBitmap(
                source = rawBitmap,
                globalParams = globalParams,
                appOverride = appOverride,
                overrideSizePx = renderSize,
                nightDimPercent = null,
            )
            val pngBytes = bitmapToPng(rendered)
            rendered.recycle()

            val nightBytes = if (settings.writeNightModeIcons) {
                val nightBmp = renderCustomIconBitmap(
                    source = rawBitmap,
                    globalParams = globalParams,
                    appOverride = appOverride,
                    overrideSizePx = renderSize,
                    nightDimPercent = settings.nightModeDimPercent,
                )
                bitmapToPng(nightBmp).also { nightBmp.recycle() }
            } else {
                null
            }
            rawBitmap.recycle()

            prepared += PreparedIcon(
                packageName = pkg,
                activityName = activityName,
                pngBytes = pngBytes,
                nightPngBytes = nightBytes,
                fromCard = fromCard,
            )
            if (fromCard) customCardCount++
            if (fromPack) packCount++
            if (fromFallback) fallbackCount++
        }

        for ((entryKey, shortcut) in shortcutTargets) {
            processed++
            onProgress(processed, totalTargets)

            val card = shortcutCardsByKey[entryKey]
            var rawBitmap: Bitmap? = null
            var fromCard = false
            var fromPack = false
            val targetActivity = card?.targetActivity?.ifBlank { shortcut.targetActivity } ?: shortcut.targetActivity
            val allowPkgFallback = shortcut.packageName !in launchablePkgs || !settings.preferActivityMatch

            if (card != null) {
                when (card.selectionType) {
                    HomeIconSelectionType.SYSTEM -> continue
                    HomeIconSelectionType.CUSTOM_IMAGE -> {
                        if (card.selectedCustomImageId.isNotBlank()) {
                            rawBitmap = store.loadAssetBitmap(card.selectedCustomImageId, maxOf(512, renderSize))
                            fromCard = rawBitmap != null
                        }
                    }
                    HomeIconSelectionType.ICON_PACK -> {
                        val packPkg = card.selectedPackPackage.ifBlank { settings.iconPackPackage }
                        if (packPkg.isNotBlank()) {
                            val drawableName = card.selectedPackDrawable.ifBlank {
                                catalogFor(packPkg)?.resolveShortcutDrawable(
                                    packageName = shortcut.packageName,
                                    shortcutId = shortcut.shortcutId,
                                    targetActivity = targetActivity,
                                    allowPackageFallback = allowPkgFallback,
                                    preferActivity = settings.preferActivityMatch,
                                ).orEmpty()
                            }
                            if (drawableName.isNotBlank()) {
                                rawBitmap = loadPackBitmap(context, packPkg, drawableName, renderSize)
                                fromCard = rawBitmap != null
                                fromPack = rawBitmap != null
                            }
                        }
                    }
                }
            } else if (settings.iconPackEnabled && settings.iconPackScope == HomeIconPackScope.ALL_APPS && catalog != null) {
                val drawableName = catalog.resolveShortcutDrawable(
                    packageName = shortcut.packageName,
                    shortcutId = shortcut.shortcutId,
                    targetActivity = targetActivity,
                    allowPackageFallback = allowPkgFallback,
                    preferActivity = settings.preferActivityMatch,
                )
                if (!drawableName.isNullOrBlank()) {
                    rawBitmap = loadPackBitmap(context, settings.iconPackPackage, drawableName, renderSize)
                    fromPack = rawBitmap != null
                }
            }

            if (rawBitmap == null) continue

            val pngBytes = try {
                val rendered = renderCustomIconBitmap(
                    source = rawBitmap,
                    globalParams = settings.renderParams,
                    appOverride = card?.overrideParams,
                    overrideSizePx = renderSize,
                    nightDimPercent = null,
                )
                try {
                    bitmapToPng(rendered)
                } finally {
                    rendered.recycle()
                }
            } finally {
                rawBitmap.recycle()
            }

            preparedShortcuts += PreparedShortcutIcon(
                packageName = shortcut.packageName,
                shortcutId = shortcut.shortcutId,
                fileName = shortcutIconFileName(shortcut.packageName, shortcut.shortcutId),
                pngBytes = pngBytes,
                fromCard = fromCard,
            )
            if (fromCard) customCardCount++
            if (fromPack) packCount++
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

        val tempZip = File(context.cacheDir, "hc_home_icons_stage.zip")
        val tempCustomDir = File(context.cacheDir, "hc_customized_icons_stage")
        val tempShortcutDir = File(context.cacheDir, "hc_shortcut_icons_stage")
        val tempBaseCopy = File(context.cacheDir, "hc_default_icons_copy.zip")
        try {
            if (tempCustomDir.exists()) tempCustomDir.deleteRecursively()
            tempCustomDir.mkdirs()
            if (tempShortcutDir.exists()) tempShortcutDir.deleteRecursively()
            tempShortcutDir.mkdirs()

            val appliedAt = System.currentTimeMillis()
            val shortcutIndexEntries = JSONArray()
            for (sc in preparedShortcuts) {
                val outFile = File(tempShortcutDir, sc.fileName)
                outFile.writeBytes(sc.pngBytes)
                outFile.setReadable(true, false)
                shortcutIndexEntries.put(
                    JSONObject()
                        .put("packageName", sc.packageName)
                        .put("shortcutId", sc.shortcutId)
                        .put("file", sc.fileName)
                        .put("updatedAt", appliedAt),
                )
            }
            val shortcutIndexFile = File(tempShortcutDir, "index.json")
            shortcutIndexFile.writeText(
                JSONObject()
                    .put("version", 1)
                    .put("updatedAt", appliedAt)
                    .put("entries", shortcutIndexEntries)
                    .toString(),
            )
            shortcutIndexFile.setReadable(true, false)
            val noMaskLines = LinkedHashSet<String>()
            for (sc in preparedShortcuts) {
                val safePkg = sc.packageName.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ').trim()
                val safeId = sc.shortcutId.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ').trim()
                if (safePkg.isNotEmpty() && safeId.isNotEmpty()) {
                    noMaskLines += "$safePkg\t$safeId"
                }
            }
            val noMaskPayload = if (noMaskLines.isEmpty()) "" else noMaskLines.joinToString("\n", postfix = "\n")
            tempShortcutDir.setReadable(true, false)
            tempShortcutDir.setExecutable(true, false)

            if (prepared.isNotEmpty() || (preparedShortcuts.isNotEmpty() && settings.disableSystemMask)) {
                val writtenNames = HashSet<String>()
                val densityDirs = listOf("res/drawable-xxxhdpi", "res/drawable-xxhdpi", "res/drawable-xhdpi", "res/drawable")
                val nightDensityDirs = listOf("nightmode/res/drawable-xxxhdpi", "nightmode/res/drawable-xxhdpi")

                ZipOutputStream(FileOutputStream(tempZip)).use { zip ->
                    if (settings.preserveDefaultTheme) {
                        val baseZipFile = resolveReadableBaseThemeZip(tempBaseCopy)
                        if (baseZipFile != null) {
                            runCatching {
                                ZipFile(baseZipFile).use { baseZip ->
                                    val entries = baseZip.entries()
                                    while (entries.hasMoreElements()) {
                                        val entry = entries.nextElement()
                                        if (entry.isDirectory) continue
                                        val name = entry.name
                                        if (shouldSkipBaseEntry(
                                                entryName = name,
                                                overriddenPkgs = overriddenPkgs,
                                                overriddenKeys = overriddenKeys,
                                                dynamicOverridePkgs = dynamicPkgs,
                                                overrideDynamic = settings.overrideDynamicIcons,
                                                disableSystemMask = settings.disableSystemMask,
                                            )
                                        ) {
                                            continue
                                        }
                                        if (writtenNames.add(name)) {
                                            zip.putNextEntry(ZipEntry(name))
                                            baseZip.getInputStream(entry).use { it.copyTo(zip) }
                                            zip.closeEntry()
                                        }
                                    }
                                }
                            }
                        }
                    }

                    for ((item, fileKeys) in iconKeysByItem) {
                        for (key in fileKeys) {
                            for (dir in densityDirs) {
                                val dayPath = "$dir/$key.png"
                                if (writtenNames.add(dayPath)) {
                                    zip.putNextEntry(ZipEntry(dayPath))
                                    zip.write(item.pngBytes)
                                    zip.closeEntry()
                                }
                            }
                            if (item.nightPngBytes != null) {
                                for (dir in nightDensityDirs) {
                                    val nightPath = "$dir/$key.png"
                                    if (writtenNames.add(nightPath)) {
                                        zip.putNextEntry(ZipEntry(nightPath))
                                        zip.write(item.nightPngBytes)
                                        zip.closeEntry()
                                    }
                                }
                            }
                            // Static icons are mirrored into /data/system/theme_magic/customized_icons/;
                            // dynamic fancy_icons packages skip static cache files so MAML takes precedence.
                            if (item.dynamicBundle == null && item.packageName !in dynamicPkgs) {
                                val directFile = File(tempCustomDir, "$key.png")
                                if (!directFile.exists()) {
                                    directFile.writeBytes(item.pngBytes)
                                    directFile.setReadable(true, false)
                                }
                            }
                        }
                        val bundle = item.dynamicBundle
                        if (bundle != null && item.packageName in dynamicPkgs) {
                            for ((relPath, data) in bundle.entries) {
                                val entryPath = "fancy_icons/${bundle.folderName}/$relPath"
                                if (writtenNames.add(entryPath)) {
                                    zip.putNextEntry(ZipEntry(entryPath))
                                    zip.write(data)
                                    zip.closeEntry()
                                }
                            }
                        }
                    }

                    if (settings.disableSystemMask) {
                        writeMasklessSystemOverrides(
                            zip = zip,
                            writtenNames = writtenNames,
                            renderSize = renderSize,
                            densityDirs = densityDirs,
                            nightDensityDirs = listOf(
                                "nightmode/res/drawable-xxxhdpi",
                                "nightmode/res/drawable-xxhdpi",
                                "nightmode/res/drawable-xhdpi",
                                "nightmode/res/drawable",
                            ),
                        )
                    }
                }

                tempZip.setReadable(true, false)
                tempCustomDir.setReadable(true, false)
                tempCustomDir.setExecutable(true, false)

                installThemeIconsArchive(
                    archiveFile = tempZip,
                    customizedIconsStageDir = tempCustomDir,
                    shortcutIconsStageDir = tempShortcutDir,
                    hasShortcuts = preparedShortcuts.isNotEmpty(),
                    noMaskPayload = noMaskPayload,
                    dynamicCustomFilesToClear = dynamicCustomFilesToClear,
                    disableSystemMask = settings.disableSystemMask,
                    clearCache = settings.clearLauncherCache,
                    restartLauncher = settings.autoRestartLauncher,
                )
            } else {
                installShortcutIconsOnly(
                    shortcutIconsStageDir = tempShortcutDir,
                    hasShortcuts = preparedShortcuts.isNotEmpty(),
                    noMaskPayload = noMaskPayload,
                    clearCache = settings.clearLauncherCache,
                    restartLauncher = settings.autoRestartLauncher,
                )
            }
        } finally {
            runCatching { tempZip.delete() }
            runCatching { tempCustomDir.deleteRecursively() }
            runCatching { tempShortcutDir.deleteRecursively() }
            runCatching { tempBaseCopy.delete() }
        }

        return HomeCustomIconsApplyResult(
            totalApplied = prepared.size + preparedShortcuts.size,
            customCardApplied = customCardCount,
            iconPackApplied = packCount,
            shortcutApplied = preparedShortcuts.size,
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
        val targetPath = copyTarget.absolutePath
        val script =
            "for p in '$HOME_THEME_ICONS_BACKUP_PATH' '$HOME_DEFAULT_THEME_ICONS_PATH' '$HOME_PROVISION_THEME_ICONS_PATH'; do " +
                "if [ -f \"\$p\" ] && [ -s \"\$p\" ]; then cp -f \"\$p\" '$targetPath' && chmod 0644 '$targetPath' && exit 0; fi; " +
                "done; exit 1"
        val res = runSuCommand(script)
        return if (res.exitCode == 0 && copyTarget.isFile && copyTarget.length() > 0L) copyTarget else null
    }

    fun restoreSystemIcons(clearCache: Boolean, restartLauncher: Boolean) {
        ensureRootAvailable()
        val script = buildString {
            append("set -e; ")
            if (restartLauncher) {
                append("(am force-stop --user current $HOME_LAUNCHER_PACKAGE 2>/dev/null || am force-stop $HOME_LAUNCHER_PACKAGE 2>/dev/null || true); ")
            }
            append("if [ -f '$HOME_THEME_ICONS_BACKUP_PATH' ]; then ")
            append("mv -f '$HOME_THEME_ICONS_BACKUP_PATH' '$HOME_THEME_ICONS_PATH'; ")
            append("(chown system_theme:system_theme '$HOME_THEME_ICONS_PATH' 2>/dev/null || chown 9801:9801 '$HOME_THEME_ICONS_PATH' 2>/dev/null || chown system:system '$HOME_THEME_ICONS_PATH' 2>/dev/null || true); ")
            append("chmod 0644 '$HOME_THEME_ICONS_PATH'; ")
            append("(chcon --reference=/data/system/theme '$HOME_THEME_ICONS_PATH' 2>/dev/null || chcon u:object_r:theme_data_file:s0 '$HOME_THEME_ICONS_PATH' 2>/dev/null || restorecon '$HOME_THEME_ICONS_PATH' 2>/dev/null || true); ")
            append("else rm -f '$HOME_THEME_ICONS_PATH'; fi; ")
            // Restore / clean managed customized_icons entries
            append("CDIR='$HOME_CUSTOMIZED_ICONS_DIR'; ")
            append("if [ -f \"\$CDIR/.hc_manifest\" ]; then ")
            append("while IFS= read -r fn; do ")
            append("[ -n \"\$fn\" ] || continue; ")
            append("rm -f \"\$CDIR/\$fn\"; ")
            append("if [ -f \"\$CDIR/.hc_backup/\$fn\" ]; then ")
            append("mv -f \"\$CDIR/.hc_backup/\$fn\" \"\$CDIR/\$fn\"; ")
            append("(chown system_theme:system_theme \"\$CDIR/\$fn\" 2>/dev/null || chown 9801:9801 \"\$CDIR/\$fn\" 2>/dev/null || true); ")
            append("chmod 0644 \"\$CDIR/\$fn\" 2>/dev/null || true; ")
            append("(chcon u:object_r:theme_data_file:s0 \"\$CDIR/\$fn\" 2>/dev/null || restorecon \"\$CDIR/\$fn\" 2>/dev/null || true); ")
            append("fi; ")
            append("done < \"\$CDIR/.hc_manifest\"; ")
            append("rm -rf \"\$CDIR/.hc_manifest\" \"\$CDIR/.hc_backup\"; ")
            append("fi; ")
            appendRestoreDefaultIconFlag()
            append("rm -f '/data/user/0/$HOME_LAUNCHER_PACKAGE/files/$HOME_ICON_NO_CLIP_FLAG_NAME' 2>/dev/null || true; ")
            // Clean staged pinned shortcut icon overrides and bump restore timestamp so launcher reloads originals.
            val restoredAt = System.currentTimeMillis()
            append("SDIR='$HOME_SHORTCUT_ICONS_DIR'; ")
            append("if [ -d \"\$SDIR\" ]; then ")
            append("rm -f \"\$SDIR\"/*.png; ")
            append("printf '{\"version\":1,\"updatedAt\":%s,\"entries\":[]}' '$restoredAt' > \"\$SDIR/index.json.tmp\"; ")
            append("(chown system:system \"\$SDIR/index.json.tmp\" 2>/dev/null || chown 1000:1000 \"\$SDIR/index.json.tmp\" 2>/dev/null || true); ")
            append("chmod 0644 \"\$SDIR/index.json.tmp\" 2>/dev/null || true; ")
            append("(chcon u:object_r:system_data_file:s0 \"\$SDIR/index.json.tmp\" 2>/dev/null || restorecon \"\$SDIR/index.json.tmp\" 2>/dev/null || true); ")
            append("mv -f \"\$SDIR/index.json.tmp\" \"\$SDIR/index.json\"; ")
            append("fi; ")
            append("rm -f /data/user/0/$HOME_LAUNCHER_PACKAGE/files/hyperchanger-shortcut-nomask 2>/dev/null || true; ")
            if (clearCache) {
                append("rm -rf /data/user/0/$HOME_LAUNCHER_PACKAGE/cache/* /data/user/0/$HOME_LAUNCHER_PACKAGE/code_cache/* /data/user_de/0/$HOME_LAUNCHER_PACKAGE/cache/* /data/user_de/0/$HOME_LAUNCHER_PACKAGE/code_cache/* 2>/dev/null || true; ")
            }
            if (restartLauncher) {
                append("(am force-stop --user current $HOME_LAUNCHER_PACKAGE 2>/dev/null || am force-stop $HOME_LAUNCHER_PACKAGE 2>/dev/null || true); ")
                append("PIDS=\$(pidof $HOME_LAUNCHER_PACKAGE 2>/dev/null || true); [ -n \"\$PIDS\" ] && kill -15 \$PIDS 2>/dev/null || true; ")
            }
        }
        val result = runSuCommand(script)
        if (result.exitCode != 0) {
            error(result.output.trim().ifBlank { "Exit code ${result.exitCode}" })
        }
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

    private fun writeMasklessSystemOverrides(
        zip: ZipOutputStream,
        writtenNames: MutableSet<String>,
        renderSize: Int,
        densityDirs: List<String>,
        nightDensityDirs: List<String>,
    ) {
        val size = renderSize.coerceIn(128, 512)
        val maskBmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val maskBytes = try {
            maskBmp.eraseColor(Color.BLACK)
            bitmapToPng(maskBmp)
        } finally {
            maskBmp.recycle()
        }
        val transparentBmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val transparentBytes = try {
            bitmapToPng(transparentBmp)
        } finally {
            transparentBmp.recycle()
        }
        val configBytes = MASKLESS_TRANSFORM_CONFIG_XML.toByteArray(Charsets.UTF_8)

        fun putOnce(path: String, bytes: ByteArray) {
            if (writtenNames.add(path)) {
                zip.putNextEntry(ZipEntry(path))
                zip.write(bytes)
                zip.closeEntry()
            }
        }

        putOnce("transform_config.xml", configBytes)
        putOnce("nightmode/transform_config.xml", configBytes)
        for (dir in densityDirs + nightDensityDirs) {
            putOnce("$dir/icon_mask.png", maskBytes)
            putOnce("$dir/icon_background.png", transparentBytes)
            putOnce("$dir/icon_pattern.png", transparentBytes)
            putOnce("$dir/icon_border.png", transparentBytes)
        }
    }

    private fun shouldSkipBaseEntry(
        entryName: String,
        overriddenPkgs: Set<String>,
        overriddenKeys: Set<String>,
        dynamicOverridePkgs: Set<String>,
        overrideDynamic: Boolean,
        disableSystemMask: Boolean,
    ): Boolean {
        val baseName = entryName.substringAfterLast('/')
        if (disableSystemMask && baseName in SYSTEM_MASK_FILES) {
            return true
        }
        if (entryName.startsWith("fancy_icons/") ||
            entryName.startsWith("layer_animating_icons/") ||
            entryName.startsWith("maml_adaptive_icons/")
        ) {
            val remainder = entryName.substringAfter('/')
            val folderOrFile = remainder.substringBefore('/').removeSuffix(".png")
            if (folderOrFile in dynamicOverridePkgs) {
                return true
            }
            if (overrideDynamic && (folderOrFile in overriddenPkgs || folderOrFile in overriddenKeys)) {
                return true
            }
        }
        if (entryName.endsWith(".png")) {
            val stem = baseName.removeSuffix(".png")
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

    private fun StringBuilder.appendInstallShortcutStage(
        srcShortcutDirPath: String,
        hasShortcuts: Boolean,
        noMaskPayload: String,
    ) {
        append("SROOT='$HOME_SHORTCUT_ICONS_ROOT_DIR'; SDIR='$HOME_SHORTCUT_ICONS_DIR'; ")
        if (hasShortcuts) {
            append("mkdir -p \"\$SDIR\"; ")
            append("(chown system:system \"\$SROOT\" \"\$SDIR\" 2>/dev/null || chown 1000:1000 \"\$SROOT\" \"\$SDIR\" 2>/dev/null || true); ")
            append("chmod 0755 \"\$SROOT\" \"\$SDIR\" 2>/dev/null || true; ")
            append("(chcon u:object_r:system_data_file:s0 \"\$SROOT\" \"\$SDIR\" 2>/dev/null || restorecon \"\$SROOT\" \"\$SDIR\" 2>/dev/null || true); ")
            append("rm -f \"\$SDIR\"/*.png; ")
            append("if [ -d '$srcShortcutDirPath' ]; then ")
            append("HAS_PNG=0; ")
            append("for sf in '$srcShortcutDirPath'/*.png; do ")
            append("[ -f \"\$sf\" ] || continue; ")
            append("cp -f \"\$sf\" \"\$SDIR/\${sf##*/}\"; ")
            append("HAS_PNG=1; ")
            append("done; ")
            append("if [ \"\$HAS_PNG\" = 1 ]; then ")
            append("(chown system:system \"\$SDIR\"/*.png 2>/dev/null || chown 1000:1000 \"\$SDIR\"/*.png 2>/dev/null || true); ")
            append("chmod 0644 \"\$SDIR\"/*.png; ")
            append("(chcon --reference=/data/system_ce/0/shortcut_service/bitmaps \"\$SDIR\"/*.png 2>/dev/null || chcon u:object_r:shortcut_manager_icons:s0 \"\$SDIR\"/*.png 2>/dev/null || chcon u:object_r:theme_data_file:s0 \"\$SDIR\"/*.png 2>/dev/null || true); ")
            append("fi; ")
            append("if [ -f '$srcShortcutDirPath/index.json' ]; then ")
            append("cp -f '$srcShortcutDirPath/index.json' \"\$SDIR/index.json.tmp\"; ")
            append("(chown system:system \"\$SDIR/index.json.tmp\" 2>/dev/null || chown 1000:1000 \"\$SDIR/index.json.tmp\" 2>/dev/null || true); ")
            append("chmod 0644 \"\$SDIR/index.json.tmp\"; ")
            append("(chcon u:object_r:system_data_file:s0 \"\$SDIR/index.json.tmp\" 2>/dev/null || restorecon \"\$SDIR/index.json.tmp\" 2>/dev/null || true); ")
            append("mv -f \"\$SDIR/index.json.tmp\" \"\$SDIR/index.json\"; ")
            append("fi; ")
            append("fi; ")
        } else {
            // Only flush previously staged shortcut overrides so users who never adapt shortcuts
            // do not get an empty index.json created on disk.
            append("if [ -d \"\$SDIR\" ]; then ")
            append("rm -f \"\$SDIR\"/*.png; ")
            append("if [ -f '$srcShortcutDirPath/index.json' ]; then ")
            append("cp -f '$srcShortcutDirPath/index.json' \"\$SDIR/index.json.tmp\"; ")
            append("(chown system:system \"\$SDIR/index.json.tmp\" 2>/dev/null || chown 1000:1000 \"\$SDIR/index.json.tmp\" 2>/dev/null || true); ")
            append("chmod 0644 \"\$SDIR/index.json.tmp\"; ")
            append("(chcon u:object_r:system_data_file:s0 \"\$SDIR/index.json.tmp\" 2>/dev/null || restorecon \"\$SDIR/index.json.tmp\" 2>/dev/null || true); ")
            append("mv -f \"\$SDIR/index.json.tmp\" \"\$SDIR/index.json\"; ")
            append("fi; ")
            append("fi; ")
        }
        // Mirror active adapted shortcut keys into com.miui.home/files so the native
        // launcher hook can bypass IconComposer.applyStyle per-shortcut in
        // UriIconMixin.setUriIconImage without disabling the system mask for unadapted apps.
        append("LDATA='/data/user/0/$HOME_LAUNCHER_PACKAGE'; LFILES=\"\$LDATA/files\"; LNOMASK=\"\$LFILES/hyperchanger-shortcut-nomask\"; ")
        append("if [ -d \"\$LDATA\" ]; then ")
        if (noMaskPayload.isNotEmpty()) {
            val quotedPayload = "'" + noMaskPayload.replace("'", "'\\''") + "'"
            append("LOWN=\$(stat -c '%u:%g' \"\$LDATA\" 2>/dev/null || true); ")
            append("LCTX=\$(ls -Zd \"\$LDATA\" 2>/dev/null || true); LCTX=\${LCTX%% *}; ")
            append("if [ ! -d \"\$LFILES\" ]; then ")
            append("mkdir -p \"\$LFILES\"; ")
            append("[ -n \"\$LOWN\" ] && chown \"\$LOWN\" \"\$LFILES\" 2>/dev/null || true; ")
            append("chmod 0700 \"\$LFILES\" 2>/dev/null || true; ")
            append("case \"\$LCTX\" in *:*:*:*) chcon \"\$LCTX\" \"\$LFILES\" 2>/dev/null || true ;; esac; ")
            append("fi; ")
            append("LTMP=\$(mktemp \"\$LFILES/hyperchanger-shortcut-nomask.XXXXXX\" 2>/dev/null || echo \"\$LNOMASK.tmp\"); ")
            append("printf '%s' $quotedPayload > \"\$LTMP\"; ")
            append("[ -n \"\$LOWN\" ] && chown \"\$LOWN\" \"\$LTMP\" 2>/dev/null || true; ")
            append("chmod 0600 \"\$LTMP\" 2>/dev/null || true; ")
            append("case \"\$LCTX\" in *:*:*:*) chcon \"\$LCTX\" \"\$LTMP\" 2>/dev/null || true ;; esac; ")
            append("mv -f \"\$LTMP\" \"\$LNOMASK\"; ")
        } else {
            append("rm -f \"\$LNOMASK\" \"\$LNOMASK.tmp\" 2>/dev/null || true; ")
        }
        append("fi; ")
    }

    private fun installShortcutIconsOnly(
        shortcutIconsStageDir: File,
        hasShortcuts: Boolean,
        noMaskPayload: String,
        clearCache: Boolean,
        restartLauncher: Boolean,
    ) {
        val srcShortcutDirPath = shortcutIconsStageDir.absolutePath
        val script = buildString {
            append("set -e; ")
            if (restartLauncher) {
                append("(am force-stop --user current $HOME_LAUNCHER_PACKAGE 2>/dev/null || am force-stop $HOME_LAUNCHER_PACKAGE 2>/dev/null || true); ")
            }
            appendInstallShortcutStage(srcShortcutDirPath, hasShortcuts, noMaskPayload)
            if (clearCache) {
                append("rm -rf /data/user/0/$HOME_LAUNCHER_PACKAGE/cache/* /data/user/0/$HOME_LAUNCHER_PACKAGE/code_cache/* /data/user_de/0/$HOME_LAUNCHER_PACKAGE/cache/* /data/user_de/0/$HOME_LAUNCHER_PACKAGE/code_cache/* 2>/dev/null || true; ")
            }
            if (restartLauncher) {
                append("(am force-stop --user current $HOME_LAUNCHER_PACKAGE 2>/dev/null || am force-stop $HOME_LAUNCHER_PACKAGE 2>/dev/null || true); ")
                append("PIDS=\$(pidof $HOME_LAUNCHER_PACKAGE 2>/dev/null || true); [ -n \"\$PIDS\" ] && kill -15 \$PIDS 2>/dev/null || true; ")
            }
        }
        val result = runSuCommand(script)
        if (result.exitCode != 0) {
            error(result.output.trim().ifBlank { "Exit code ${result.exitCode}" })
        }
    }

    private fun installThemeIconsArchive(
        archiveFile: File,
        customizedIconsStageDir: File,
        shortcutIconsStageDir: File,
        hasShortcuts: Boolean,
        noMaskPayload: String,
        dynamicCustomFilesToClear: Set<String> = emptySet(),
        disableSystemMask: Boolean,
        clearCache: Boolean,
        restartLauncher: Boolean,
    ) {
        val expectedSize = archiveFile.length()
        require(expectedSize > 22L) { "Generated icons archive is empty" }
        val tmpTarget = "$HOME_THEME_ICONS_PATH.hc_tmp"
        val srcZipPath = archiveFile.absolutePath
        val srcCustomDirPath = customizedIconsStageDir.absolutePath
        val srcShortcutDirPath = shortcutIconsStageDir.absolutePath

        val script = buildString {
            append("set -e; ")
            if (restartLauncher) {
                append("(am force-stop --user current $HOME_LAUNCHER_PACKAGE 2>/dev/null || am force-stop $HOME_LAUNCHER_PACKAGE 2>/dev/null || true); ")
            }
            append("mkdir -p /data/system/theme; ")
            append("if [ -f '$HOME_THEME_ICONS_PATH' ] && [ ! -f '$HOME_THEME_ICONS_BACKUP_PATH' ]; then ")
            append("cp -p '$HOME_THEME_ICONS_PATH' '$HOME_THEME_ICONS_BACKUP_PATH'; fi; ")
            // Prefer direct copy from cache; fall back to stdin stream only if unreadable.
            append("if [ -r '$srcZipPath' ]; then cp -f '$srcZipPath' '$tmpTarget'; else cat > '$tmpTarget'; fi; ")
            append("ACTUAL=\$(wc -c < '$tmpTarget' | tr -d ' '); ")
            append("if [ \"\$ACTUAL\" != '$expectedSize' ]; then rm -f '$tmpTarget'; echo \"Archive size mismatch: \$ACTUAL != $expectedSize\"; exit 2; fi; ")
            append("(chown system_theme:system_theme '$tmpTarget' 2>/dev/null || chown 9801:9801 '$tmpTarget' 2>/dev/null || chown system:system '$tmpTarget' 2>/dev/null || true); ")
            append("chmod 0644 '$tmpTarget'; ")
            append("mv -f '$tmpTarget' '$HOME_THEME_ICONS_PATH'; ")
            append("(chcon --reference=/data/system/theme '$HOME_THEME_ICONS_PATH' 2>/dev/null || chcon u:object_r:theme_data_file:s0 '$HOME_THEME_ICONS_PATH' 2>/dev/null || restorecon '$HOME_THEME_ICONS_PATH' 2>/dev/null || true); ")
            append("touch '$HOME_THEME_ICONS_PATH' 2>/dev/null || true; ")

            // Sync direct PNG overrides into /data/system/theme_magic/customized_icons/
            append("CDIR='$HOME_CUSTOMIZED_ICONS_DIR'; ")
            append("mkdir -p \"\$CDIR\"; ")
            append("(chown system_theme:system_theme \"\$CDIR\" 2>/dev/null || chown 9801:9801 \"\$CDIR\" 2>/dev/null || true); ")
            append("chmod 0775 \"\$CDIR\" 2>/dev/null || true; ")
            append("(chcon u:object_r:theme_data_file:s0 \"\$CDIR\" 2>/dev/null || restorecon \"\$CDIR\" 2>/dev/null || true); ")
            // Clean previously managed icons first (restoring backed up originals if present)
            append("if [ -f \"\$CDIR/.hc_manifest\" ]; then ")
            append("while IFS= read -r oldfn; do ")
            append("[ -n \"\$oldfn\" ] || continue; ")
            append("rm -f \"\$CDIR/\$oldfn\"; ")
            append("if [ -f \"\$CDIR/.hc_backup/\$oldfn\" ]; then mv -f \"\$CDIR/.hc_backup/\$oldfn\" \"\$CDIR/\$oldfn\"; fi; ")
            append("done < \"\$CDIR/.hc_manifest\"; ")
            append("rm -f \"\$CDIR/.hc_manifest\"; ")
            append("fi; ")
            append("mkdir -p \"\$CDIR/.hc_backup\"; ")
            append(": > \"\$CDIR/.hc_manifest\"; ")
            append("if [ -d '$srcCustomDirPath' ]; then ")
            append("for f in '$srcCustomDirPath'/*.png; do ")
            append("[ -f \"\$f\" ] || continue; ")
            append("bn=\$(basename \"\$f\"); ")
            append("if [ -f \"\$CDIR/\$bn\" ] && [ ! -f \"\$CDIR/.hc_backup/\$bn\" ]; then cp -p \"\$CDIR/\$bn\" \"\$CDIR/.hc_backup/\$bn\" 2>/dev/null || true; fi; ")
            append("cp -f \"\$f\" \"\$CDIR/\$bn\"; ")
            append("(chown system_theme:system_theme \"\$CDIR/\$bn\" 2>/dev/null || chown 9801:9801 \"\$CDIR/\$bn\" 2>/dev/null || true); ")
            append("chmod 0644 \"\$CDIR/\$bn\"; ")
            append("(chcon --reference=\"\$CDIR\" \"\$CDIR/\$bn\" 2>/dev/null || chcon u:object_r:theme_data_file:s0 \"\$CDIR/\$bn\" 2>/dev/null || restorecon \"\$CDIR/\$bn\" 2>/dev/null || true); ")
            append("echo \"\$bn\" >> \"\$CDIR/.hc_manifest\"; ")
            append("done; ")
            append("fi; ")
            // Remove any pre-existing static cache PNG for dynamic fancy_icons packages (backed up for restore).
            for (bn in dynamicCustomFilesToClear) {
                if (!bn.matches(SAFE_CUSTOM_PNG_REGEX)) continue
                append("if [ -f \"\$CDIR/\"'$bn' ]; then ")
                append("if [ ! -f \"\$CDIR/.hc_backup/\"'$bn' ]; then cp -p \"\$CDIR/\"'$bn' \"\$CDIR/.hc_backup/\"'$bn' 2>/dev/null || true; fi; ")
                append("rm -f \"\$CDIR/\"'$bn'; ")
                append("printf '%s\\n' '$bn' >> \"\$CDIR/.hc_manifest\"; ")
                append("fi; ")
            }

            // When removing the system mask for irregular/transparent icons:
            // 1) Set Settings.Global["is_default_icon"] = 1 so com.miui.home skips round-corner
            //    edge-color fill (fromImageWithRoundCornerFill) during launch/return animations.
            // 2) Stage the launcher-readable flag that zeroes SurfaceFlinger icon-layer corner clipping.
            if (disableSystemMask) {
                append("if [ ! -f '$HOME_DEFAULT_ICON_FLAG_BACKUP_PATH' ]; then ")
                append("ORIG_FLAG=\$(settings get global $HOME_DEFAULT_ICON_SETTING_KEY 2>/dev/null | tr -d '\\r\\n' || true); ")
                append("printf '%s\\n' \"\${ORIG_FLAG:-null}\" > '$HOME_DEFAULT_ICON_FLAG_BACKUP_PATH' 2>/dev/null || true; ")
                append("chmod 0644 '$HOME_DEFAULT_ICON_FLAG_BACKUP_PATH' 2>/dev/null || true; ")
                append("fi; ")
                append("settings put global $HOME_DEFAULT_ICON_SETTING_KEY 1 2>/dev/null || true; ")
                append("LDATA='/data/user/0/$HOME_LAUNCHER_PACKAGE'; ")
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
                append("LTMP=\$(mktemp \"\$LFILES/$HOME_ICON_NO_CLIP_FLAG_NAME.XXXXXX\" 2>/dev/null || true); ")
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
                append("rm -f '/data/user/0/$HOME_LAUNCHER_PACKAGE/files/$HOME_ICON_NO_CLIP_FLAG_NAME' 2>/dev/null || true; ")
            }

            appendInstallShortcutStage(srcShortcutDirPath, hasShortcuts, noMaskPayload)

            if (clearCache) {
                append("rm -rf /data/user/0/$HOME_LAUNCHER_PACKAGE/cache/* /data/user/0/$HOME_LAUNCHER_PACKAGE/code_cache/* /data/user_de/0/$HOME_LAUNCHER_PACKAGE/cache/* /data/user_de/0/$HOME_LAUNCHER_PACKAGE/code_cache/* 2>/dev/null || true; ")
            }
            if (restartLauncher) {
                append("(am force-stop --user current $HOME_LAUNCHER_PACKAGE 2>/dev/null || am force-stop $HOME_LAUNCHER_PACKAGE 2>/dev/null || true); ")
                append("PIDS=\$(pidof $HOME_LAUNCHER_PACKAGE 2>/dev/null || true); [ -n \"\$PIDS\" ] && kill -15 \$PIDS 2>/dev/null || true; ")
            }
        }

        val result = runSuCommand(script)
        if (result.exitCode != 0) {
            // Fallback with stdin stream if direct path was not accessible in su namespace.
            val streamResult = runSuCommandWithStdin(script, archiveFile)
            if (streamResult.exitCode != 0) {
                error(
                    streamResult.output.trim().ifBlank {
                        result.output.trim().ifBlank { "Exit code ${streamResult.exitCode}" }
                    },
                )
            }
        }
    }

    internal fun runRootText(command: String, timeoutMs: Long = 20_000L): String? {
        val bytes = runRootBytes(command, timeoutMs) ?: return null
        return bytes.toString(Charsets.UTF_8)
    }

    internal fun runRootBytes(command: String, timeoutMs: Long = 5_000L): ByteArray? {
        val useMountNs = suMountNsSupported ?: synchronized(suMountNsLock) {
            suMountNsSupported ?: run {
                val supported = execSuBytes(arrayOf("su", "-M", "-c", "true"), 3_000L) != null
                if (supported) {
                    suMountNsSupported = true
                    true
                } else if (execSuBytes(arrayOf("su", "-c", "true"), 3_000L) != null) {
                    suMountNsSupported = false
                    false
                } else {
                    return null
                }
            }
        }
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
        val globalNs = runCatching {
            val process = ProcessBuilder("su", "-M", "-c", command)
                .redirectErrorStream(true)
                .start()
            val output = process.inputStream.bufferedReader().use { it.readText() }
            val code = process.waitFor()
            SuResult(code, output)
        }.getOrNull()
        if (globalNs != null && globalNs.exitCode == 0) return globalNs

        return runCatching {
            val process = ProcessBuilder("su", "-c", command)
                .redirectErrorStream(true)
                .start()
            val output = process.inputStream.bufferedReader().use { it.readText() }
            val code = process.waitFor()
            SuResult(code, output)
        }.getOrElse { error ->
            globalNs ?: SuResult(-1, error.message ?: error.javaClass.simpleName)
        }
    }

    private fun runSuCommandWithStdin(command: String, stdinFile: File): SuResult = runCatching {
        val process = ProcessBuilder("su", "-c", command)
            .redirectErrorStream(true)
            .start()
        try {
            process.outputStream.use { out ->
                stdinFile.inputStream().use { input -> input.copyTo(out) }
                out.flush()
            }
        } catch (_: Exception) {
        }
        val output = process.inputStream.bufferedReader().use { it.readText() }
        val code = process.waitFor()
        SuResult(code, output)
    }.getOrElse { error ->
        SuResult(-1, error.message ?: error.javaClass.simpleName)
    }

    internal fun bitmapToPngBytes(bitmap: Bitmap): ByteArray = bitmapToPng(bitmap)

    private fun bitmapToPng(bitmap: Bitmap): ByteArray {
        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        return out.toByteArray()
    }

    private data class SuResult(val exitCode: Int, val output: String)
}
