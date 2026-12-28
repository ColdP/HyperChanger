// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 btm_m
package btm.m.os4.systemuihook

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import io.github.libxposed.service.XposedService
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.util.UUID

internal const val HOME_CUSTOM_ICONS_DIRECTORY = "home_custom_icons"

internal const val KEY_HOME_CUSTOM_ICONS_PACK_ENABLED = "home_custom_icons_pack_enabled"
internal const val KEY_HOME_CUSTOM_ICONS_PACK_PACKAGE = "home_custom_icons_pack_package"
internal const val KEY_HOME_CUSTOM_ICONS_PACK_LABEL = "home_custom_icons_pack_label"
internal const val KEY_HOME_CUSTOM_ICONS_PACK_SCOPE = "home_custom_icons_pack_scope"
internal const val KEY_HOME_CUSTOM_ICONS_PREFER_ACTIVITY = "home_custom_icons_prefer_activity"
internal const val KEY_HOME_CUSTOM_ICONS_USE_PACK_MASK = "home_custom_icons_use_pack_mask"
internal const val KEY_HOME_CUSTOM_ICONS_PRESERVE_DEFAULT = "home_custom_icons_preserve_default"
internal const val KEY_HOME_CUSTOM_ICONS_OVERRIDE_DYNAMIC = "home_custom_icons_override_dynamic"
internal const val KEY_HOME_CUSTOM_ICONS_ADAPT_DYNAMIC_PACK = "home_custom_icons_adapt_dynamic_pack"
internal const val KEY_HOME_CUSTOM_ICONS_DISABLE_SYSTEM_MASK = "home_custom_icons_disable_system_mask"
internal const val KEY_HOME_CUSTOM_ICONS_DISABLE_LAUNCH_FILL = "home_custom_icons_disable_launch_fill"
internal const val KEY_HOME_CUSTOM_ICONS_FALLBACK_UNMATCHED = "home_custom_icons_fallback_unmatched"
internal const val KEY_HOME_CUSTOM_ICONS_WRITE_NIGHT = "home_custom_icons_write_night"
internal const val KEY_HOME_CUSTOM_ICONS_USE_PACK_NIGHT = "home_custom_icons_use_pack_night"
internal const val KEY_HOME_CUSTOM_ICONS_NIGHT_PACK_PACKAGE = "home_custom_icons_night_pack_package"
internal const val KEY_HOME_CUSTOM_ICONS_NIGHT_PACK_LABEL = "home_custom_icons_night_pack_label"
internal const val KEY_HOME_CUSTOM_ICONS_NIGHT_DIM = "home_custom_icons_night_dim"
internal const val KEY_HOME_CUSTOM_ICONS_CLEAR_CACHE = "home_custom_icons_clear_cache"
internal const val KEY_HOME_CUSTOM_ICONS_AUTO_RESTART = "home_custom_icons_auto_restart"
internal const val KEY_HOME_CUSTOM_ICONS_LAST_COUNT = "home_custom_icons_last_count"
internal const val KEY_HOME_CUSTOM_ICONS_LAST_APPLIED_AT = "home_custom_icons_last_applied_at"
internal const val KEY_HOME_CUSTOM_ICONS_RENDER_JSON = "home_custom_icons_render_json"
internal const val KEY_HOME_CUSTOM_ICONS_APPS_JSON = "home_custom_icons_apps_json"
internal const val KEY_HOME_CUSTOM_ICONS_ADAPT_SHORTCUTS = "home_custom_icons_adapt_shortcuts"
internal const val KEY_HOME_CUSTOM_ICONS_SHORTCUTS_JSON = "home_custom_icons_shortcuts_json"

internal enum class HomeIconFitMode(val id: String) {
    CENTER_CROP("center_crop"),
    FIT_CENTER("fit_center"),
    FILL("fill");

    companion object {
        fun fromId(value: String?): HomeIconFitMode =
            entries.firstOrNull { it.id == value } ?: CENTER_CROP
    }
}

internal enum class HomeIconShapeMode(val id: String) {
    ORIGINAL("original"),
    HYPEROS_SQUIRCLE("squircle"),
    ROUNDED_RECT("rounded_rect"),
    CIRCLE("circle"),
    SQUARE("square"),
    TEARDROP("teardrop"),
    DIAMOND("diamond");

    companion object {
        fun fromId(value: String?): HomeIconShapeMode =
            entries.firstOrNull { it.id == value } ?: ORIGINAL
    }
}

internal enum class HomeIconPackScope(val id: String) {
    ALL_APPS("all_apps"),
    CUSTOM_CARDS_ONLY("custom_cards_only");

    companion object {
        fun fromId(value: String?): HomeIconPackScope =
            entries.firstOrNull { it.id == value } ?: ALL_APPS
    }
}

internal enum class HomeIconSelectionType(val id: String) {
    SYSTEM("system"),
    ICON_PACK("icon_pack"),
    CUSTOM_IMAGE("custom_image");

    companion object {
        fun fromId(value: String?): HomeIconSelectionType =
            entries.firstOrNull { it.id == value } ?: SYSTEM
    }
}

internal data class HomeCustomIconAsset(
    val id: String,
    val displayName: String,
    val addedAt: Long,
)

internal data class HomeIconAppOverride(
    val enabled: Boolean = false,
    val scalePercent: Int = 100,
    val paddingPercent: Int = 0,
    val offsetXPercent: Int = 0,
    val offsetYPercent: Int = 0,
    val rotationDegrees: Int = 0,
    val shapeMode: HomeIconShapeMode? = null,
    val cornerRadiusPercent: Int = -1,
    val brightness: Int = 0,
    val contrastPercent: Int = 100,
    val saturationPercent: Int = 100,
    val backgroundEnabled: Boolean? = null,
    val backgroundColor: Int? = null,
)

internal fun normalizeActivityName(packageName: String, activityName: String): String {
    val pkg = packageName.trim()
    val act = activityName.trim()
    return when {
        act.isEmpty() -> ""
        act.startsWith(".") && pkg.isNotEmpty() -> "$pkg$act"
        else -> act
    }
}

internal fun homeIconEntryKey(packageName: String, activityName: String): String {
    val pkg = packageName.trim()
    val act = normalizeActivityName(pkg, activityName)
    return if (act.isNotEmpty()) "$pkg/$act" else pkg
}

internal fun formatHomeIconEntrySubtitle(packageName: String, activityName: String): String {
    val shortActivity = activityName.substringAfterLast('.').trim()
    return if (shortActivity.isNotEmpty()) "$packageName · $shortActivity" else packageName
}

internal data class HomeCustomAppIconEntry(
    val packageName: String,
    val activityName: String = "",
    val appLabel: String = "",
    val selectionType: HomeIconSelectionType = HomeIconSelectionType.SYSTEM,
    val selectedCustomImageId: String = "",
    val selectedPackPackage: String = "",
    val selectedPackDrawable: String = "",
    val packAutoSelected: Boolean = false,
    val customImages: List<HomeCustomIconAsset> = emptyList(),
    val overrideParams: HomeIconAppOverride = HomeIconAppOverride(),
) {
    val entryKey: String
        get() = homeIconEntryKey(packageName, activityName)
}

internal data class HomeCustomShortcutIconEntry(
    val packageName: String,
    val shortcutId: String,
    val targetActivity: String = "",
    val shortcutLabel: String = "",
    val bitmapPath: String = "",
    val selectionType: HomeIconSelectionType = HomeIconSelectionType.SYSTEM,
    val selectedCustomImageId: String = "",
    val selectedPackPackage: String = "",
    val selectedPackDrawable: String = "",
    val packAutoSelected: Boolean = false,
    val customImages: List<HomeCustomIconAsset> = emptyList(),
    val overrideParams: HomeIconAppOverride = HomeIconAppOverride(),
) {
    val entryKey: String
        get() = homeShortcutEntryKey(packageName, shortcutId)
}

internal data class HomeCustomIconRenderParams(
    val outputSizePx: Int = 256,
    val scalePercent: Int = 100,
    val paddingPercent: Int = 0,
    val offsetXPercent: Int = 0,
    val offsetYPercent: Int = 0,
    val rotationDegrees: Int = 0,
    val fitMode: HomeIconFitMode = HomeIconFitMode.CENTER_CROP,
    val shapeMode: HomeIconShapeMode = HomeIconShapeMode.ORIGINAL,
    val cornerRadiusPercent: Int = 22,
    val backgroundEnabled: Boolean = false,
    val backgroundColor: Int = 0xFFFFFFFF.toInt(),
    val borderEnabled: Boolean = false,
    val borderWidthPercent: Int = 3,
    val borderColor: Int = 0x55FFFFFF,
    val shadowEnabled: Boolean = false,
    val shadowRadiusPercent: Int = 8,
    val shadowAlphaPercent: Int = 35,
    val brightness: Int = 0,
    val contrastPercent: Int = 100,
    val saturationPercent: Int = 100,
    val hueDegrees: Int = 0,
    val opacityPercent: Int = 100,
    val tintEnabled: Boolean = false,
    val tintColor: Int = 0xFF3B82F6.toInt(),
    val tintStrengthPercent: Int = 45,
    val grayscale: Boolean = false,
    val highQualityFiltering: Boolean = true,
) {
    fun encode(): String = JSONObject()
        .put("outputSizePx", outputSizePx)
        .put("scalePercent", scalePercent)
        .put("paddingPercent", paddingPercent)
        .put("offsetXPercent", offsetXPercent)
        .put("offsetYPercent", offsetYPercent)
        .put("rotationDegrees", rotationDegrees)
        .put("fitMode", fitMode.id)
        .put("shapeMode", shapeMode.id)
        .put("cornerRadiusPercent", cornerRadiusPercent)
        .put("backgroundEnabled", backgroundEnabled)
        .put("backgroundColor", backgroundColor)
        .put("borderEnabled", borderEnabled)
        .put("borderWidthPercent", borderWidthPercent)
        .put("borderColor", borderColor)
        .put("shadowEnabled", shadowEnabled)
        .put("shadowRadiusPercent", shadowRadiusPercent)
        .put("shadowAlphaPercent", shadowAlphaPercent)
        .put("brightness", brightness)
        .put("contrastPercent", contrastPercent)
        .put("saturationPercent", saturationPercent)
        .put("hueDegrees", hueDegrees)
        .put("opacityPercent", opacityPercent)
        .put("tintEnabled", tintEnabled)
        .put("tintColor", tintColor)
        .put("tintStrengthPercent", tintStrengthPercent)
        .put("grayscale", grayscale)
        .put("highQualityFiltering", highQualityFiltering)
        .toString()

    companion object {
        val ALLOWED_OUTPUT_SIZES = listOf(192, 256, 320, 384, 512)

        fun decode(raw: String?): HomeCustomIconRenderParams {
            if (raw.isNullOrBlank()) return HomeCustomIconRenderParams()
            return runCatching {
                val obj = JSONObject(raw)
                val size = obj.optInt("outputSizePx", 256).let { candidate ->
                    if (candidate in ALLOWED_OUTPUT_SIZES) candidate else 256
                }
                HomeCustomIconRenderParams(
                    outputSizePx = size,
                    scalePercent = obj.optInt("scalePercent", 100).coerceIn(50, 150),
                    paddingPercent = obj.optInt("paddingPercent", 0).coerceIn(0, 35),
                    offsetXPercent = obj.optInt("offsetXPercent", 0).coerceIn(-30, 30),
                    offsetYPercent = obj.optInt("offsetYPercent", 0).coerceIn(-30, 30),
                    rotationDegrees = obj.optInt("rotationDegrees", 0).coerceIn(-180, 180),
                    fitMode = HomeIconFitMode.fromId(obj.optString("fitMode")),
                    shapeMode = HomeIconShapeMode.fromId(obj.optString("shapeMode")),
                    cornerRadiusPercent = obj.optInt("cornerRadiusPercent", 22).coerceIn(0, 50),
                    backgroundEnabled = obj.optBoolean("backgroundEnabled", false),
                    backgroundColor = obj.optInt("backgroundColor", 0xFFFFFFFF.toInt()),
                    borderEnabled = obj.optBoolean("borderEnabled", false),
                    borderWidthPercent = obj.optInt("borderWidthPercent", 3).coerceIn(1, 12),
                    borderColor = obj.optInt("borderColor", 0x55FFFFFF),
                    shadowEnabled = obj.optBoolean("shadowEnabled", false),
                    shadowRadiusPercent = obj.optInt("shadowRadiusPercent", 8).coerceIn(1, 20),
                    shadowAlphaPercent = obj.optInt("shadowAlphaPercent", 35).coerceIn(0, 100),
                    brightness = obj.optInt("brightness", 0).coerceIn(-100, 100),
                    contrastPercent = obj.optInt("contrastPercent", 100).coerceIn(50, 200),
                    saturationPercent = obj.optInt("saturationPercent", 100).coerceIn(0, 200),
                    hueDegrees = obj.optInt("hueDegrees", 0).coerceIn(-180, 180),
                    opacityPercent = obj.optInt("opacityPercent", 100).coerceIn(10, 100),
                    tintEnabled = obj.optBoolean("tintEnabled", false),
                    tintColor = obj.optInt("tintColor", 0xFF3B82F6.toInt()),
                    tintStrengthPercent = obj.optInt("tintStrengthPercent", 45).coerceIn(0, 100),
                    grayscale = obj.optBoolean("grayscale", false),
                    highQualityFiltering = obj.optBoolean("highQualityFiltering", true),
                )
            }.getOrDefault(HomeCustomIconRenderParams())
        }
    }
}

internal data class HomeCustomIconSettings(
    val iconPackEnabled: Boolean = false,
    val iconPackPackage: String = "",
    val iconPackLabel: String = "",
    val iconPackScope: HomeIconPackScope = HomeIconPackScope.ALL_APPS,
    val preferActivityMatch: Boolean = true,
    val useIconPackMask: Boolean = false,
    val preserveDefaultTheme: Boolean = true,
    val overrideDynamicIcons: Boolean = true,
    val adaptDynamicPackIcons: Boolean = true,
    val disableSystemMask: Boolean = false,
    val disableLaunchIconFill: Boolean = true,
    val fallbackUnmatched: Boolean = false,
    val writeNightModeIcons: Boolean = false,
    val useIconPackNightIcons: Boolean = true,
    val nightIconPackPackage: String = "",
    val nightIconPackLabel: String = "",
    val nightModeDimPercent: Int = 82,
    val clearLauncherCache: Boolean = true,
    val autoRestartLauncher: Boolean = true,
    val lastAppliedCount: Int = 0,
    val lastAppliedAt: Long = 0L,
    val renderParams: HomeCustomIconRenderParams = HomeCustomIconRenderParams(),
    val apps: List<HomeCustomAppIconEntry> = emptyList(),
    val adaptPinnedShortcuts: Boolean = true,
    val shortcuts: List<HomeCustomShortcutIconEntry> = emptyList(),
)

private fun encodeCustomIconAssets(images: List<HomeCustomIconAsset>): JSONArray {
    val imagesArray = JSONArray()
    images.forEach { img ->
        imagesArray.put(
            JSONObject()
                .put("id", img.id)
                .put("displayName", img.displayName)
                .put("addedAt", img.addedAt),
        )
    }
    return imagesArray
}

private fun decodeCustomIconAssets(imagesJson: JSONArray?): List<HomeCustomIconAsset> {
    if (imagesJson == null) return emptyList()
    val images = mutableListOf<HomeCustomIconAsset>()
    for (j in 0 until imagesJson.length()) {
        val imgObj = imagesJson.optJSONObject(j) ?: continue
        val id = imgObj.optString("id").trim()
        if (id.isNotEmpty() && isValidCustomIconAssetId(id)) {
            images += HomeCustomIconAsset(
                id = id,
                displayName = imgObj.optString("displayName"),
                addedAt = imgObj.optLong("addedAt", 0L),
            )
        }
    }
    return images
}

private fun encodeIconAppOverride(ov: HomeIconAppOverride): JSONObject {
    val overrideJson = JSONObject()
        .put("enabled", ov.enabled)
        .put("scalePercent", ov.scalePercent)
        .put("paddingPercent", ov.paddingPercent)
        .put("offsetXPercent", ov.offsetXPercent)
        .put("offsetYPercent", ov.offsetYPercent)
        .put("rotationDegrees", ov.rotationDegrees)
        .put("cornerRadiusPercent", ov.cornerRadiusPercent)
        .put("brightness", ov.brightness)
        .put("contrastPercent", ov.contrastPercent)
        .put("saturationPercent", ov.saturationPercent)
    ov.shapeMode?.let { overrideJson.put("shapeMode", it.id) }
    ov.backgroundEnabled?.let { overrideJson.put("backgroundEnabled", it) }
    ov.backgroundColor?.let { overrideJson.put("backgroundColor", it) }
    return overrideJson
}

private fun decodeIconAppOverride(ovObj: JSONObject?): HomeIconAppOverride {
    if (ovObj == null) return HomeIconAppOverride()
    return HomeIconAppOverride(
        enabled = ovObj.optBoolean("enabled", false),
        scalePercent = ovObj.optInt("scalePercent", 100).coerceIn(50, 150),
        paddingPercent = ovObj.optInt("paddingPercent", 0).coerceIn(0, 35),
        offsetXPercent = ovObj.optInt("offsetXPercent", 0).coerceIn(-30, 30),
        offsetYPercent = ovObj.optInt("offsetYPercent", 0).coerceIn(-30, 30),
        rotationDegrees = ovObj.optInt("rotationDegrees", 0).coerceIn(-180, 180),
        shapeMode = if (ovObj.has("shapeMode")) HomeIconShapeMode.fromId(ovObj.optString("shapeMode")) else null,
        cornerRadiusPercent = ovObj.optInt("cornerRadiusPercent", -1).coerceIn(-1, 50),
        brightness = ovObj.optInt("brightness", 0).coerceIn(-100, 100),
        contrastPercent = ovObj.optInt("contrastPercent", 100).coerceIn(50, 200),
        saturationPercent = ovObj.optInt("saturationPercent", 100).coerceIn(0, 200),
        backgroundEnabled = if (ovObj.has("backgroundEnabled")) ovObj.optBoolean("backgroundEnabled") else null,
        backgroundColor = if (ovObj.has("backgroundColor")) ovObj.optInt("backgroundColor") else null,
    )
}

internal fun encodeHomeCustomApps(apps: List<HomeCustomAppIconEntry>): String {
    val array = JSONArray()
    apps.forEach { entry ->
        array.put(
            JSONObject()
                .put("packageName", entry.packageName)
                .put("activityName", entry.activityName)
                .put("appLabel", entry.appLabel)
                .put("selectionType", entry.selectionType.id)
                .put("selectedCustomImageId", entry.selectedCustomImageId)
                .put("selectedPackPackage", entry.selectedPackPackage)
                .put("selectedPackDrawable", entry.selectedPackDrawable)
                .put("packAutoSelected", entry.packAutoSelected)
                .put("customImages", encodeCustomIconAssets(entry.customImages))
                .put("overrideParams", encodeIconAppOverride(entry.overrideParams)),
        )
    }
    return array.toString()
}

internal fun decodeHomeCustomApps(raw: String?): List<HomeCustomAppIconEntry> {
    if (raw.isNullOrBlank()) return emptyList()
    return runCatching {
        val array = JSONArray(raw)
        val result = ArrayList<HomeCustomAppIconEntry>(array.length())
        val seenKeys = HashSet<String>(array.length())
        for (i in 0 until array.length()) {
            val obj = array.optJSONObject(i) ?: continue
            val pkg = obj.optString("packageName").trim()
            if (pkg.isEmpty()) continue
            val activityName = normalizeActivityName(pkg, obj.optString("activityName"))
            if (!seenKeys.add(homeIconEntryKey(pkg, activityName))) continue
            result += HomeCustomAppIconEntry(
                packageName = pkg,
                activityName = activityName,
                appLabel = obj.optString("appLabel"),
                selectionType = HomeIconSelectionType.fromId(obj.optString("selectionType")),
                selectedCustomImageId = obj.optString("selectedCustomImageId"),
                selectedPackPackage = obj.optString("selectedPackPackage"),
                selectedPackDrawable = obj.optString("selectedPackDrawable"),
                packAutoSelected = obj.optBoolean("packAutoSelected", false),
                customImages = decodeCustomIconAssets(obj.optJSONArray("customImages")),
                overrideParams = decodeIconAppOverride(obj.optJSONObject("overrideParams")),
            )
        }
        result
    }.getOrDefault(emptyList())
}

internal fun encodeHomeCustomShortcuts(shortcuts: List<HomeCustomShortcutIconEntry>): String {
    val array = JSONArray()
    shortcuts.forEach { entry ->
        array.put(
            JSONObject()
                .put("packageName", entry.packageName)
                .put("shortcutId", entry.shortcutId)
                .put("targetActivity", entry.targetActivity)
                .put("shortcutLabel", entry.shortcutLabel)
                .put("bitmapPath", entry.bitmapPath)
                .put("selectionType", entry.selectionType.id)
                .put("selectedCustomImageId", entry.selectedCustomImageId)
                .put("selectedPackPackage", entry.selectedPackPackage)
                .put("selectedPackDrawable", entry.selectedPackDrawable)
                .put("packAutoSelected", entry.packAutoSelected)
                .put("customImages", encodeCustomIconAssets(entry.customImages))
                .put("overrideParams", encodeIconAppOverride(entry.overrideParams)),
        )
    }
    return array.toString()
}

internal fun decodeHomeCustomShortcuts(raw: String?): List<HomeCustomShortcutIconEntry> {
    if (raw.isNullOrBlank()) return emptyList()
    return runCatching {
        val array = JSONArray(raw)
        val result = ArrayList<HomeCustomShortcutIconEntry>(array.length())
        val seenKeys = HashSet<String>(array.length())
        for (i in 0 until array.length()) {
            val obj = array.optJSONObject(i) ?: continue
            val pkg = obj.optString("packageName").trim()
            val shortcutId = obj.optString("shortcutId").trim()
            if (pkg.isEmpty() || shortcutId.isEmpty()) continue
            if (!seenKeys.add(homeShortcutEntryKey(pkg, shortcutId))) continue
            result += HomeCustomShortcutIconEntry(
                packageName = pkg,
                shortcutId = shortcutId,
                targetActivity = normalizeActivityName(pkg, obj.optString("targetActivity")),
                shortcutLabel = obj.optString("shortcutLabel"),
                bitmapPath = HomePinnedShortcutScanner.sanitizeBitmapPath(obj.optString("bitmapPath")).orEmpty(),
                selectionType = HomeIconSelectionType.fromId(obj.optString("selectionType")),
                selectedCustomImageId = obj.optString("selectedCustomImageId"),
                selectedPackPackage = obj.optString("selectedPackPackage"),
                selectedPackDrawable = obj.optString("selectedPackDrawable"),
                packAutoSelected = obj.optBoolean("packAutoSelected", false),
                customImages = decodeCustomIconAssets(obj.optJSONArray("customImages")),
                overrideParams = decodeIconAppOverride(obj.optJSONObject("overrideParams")),
            )
        }
        result
    }.getOrDefault(emptyList())
}

private fun isValidCustomIconAssetId(id: String): Boolean =
    id.length in 1..64 && id.all { it.isLetterOrDigit() || it == '_' || it == '-' }

internal fun readHomeCustomIconSettings(preferences: SharedPreferences): HomeCustomIconSettings =
    HomeCustomIconSettings(
        iconPackEnabled = preferences.getBoolean(KEY_HOME_CUSTOM_ICONS_PACK_ENABLED, false),
        iconPackPackage = preferences.getString(KEY_HOME_CUSTOM_ICONS_PACK_PACKAGE, "").orEmpty(),
        iconPackLabel = preferences.getString(KEY_HOME_CUSTOM_ICONS_PACK_LABEL, "").orEmpty(),
        iconPackScope = HomeIconPackScope.fromId(preferences.getString(KEY_HOME_CUSTOM_ICONS_PACK_SCOPE, null)),
        preferActivityMatch = preferences.getBoolean(KEY_HOME_CUSTOM_ICONS_PREFER_ACTIVITY, true),
        useIconPackMask = preferences.getBoolean(KEY_HOME_CUSTOM_ICONS_USE_PACK_MASK, false),
        preserveDefaultTheme = preferences.getBoolean(KEY_HOME_CUSTOM_ICONS_PRESERVE_DEFAULT, true),
        overrideDynamicIcons = preferences.getBoolean(KEY_HOME_CUSTOM_ICONS_OVERRIDE_DYNAMIC, true),
        adaptDynamicPackIcons = preferences.getBoolean(KEY_HOME_CUSTOM_ICONS_ADAPT_DYNAMIC_PACK, true),
        disableSystemMask = preferences.getString("home_custom_icons_system_mask_mode", null)
            ?.trim()
            ?.lowercase()
            ?.takeIf { it.isNotEmpty() }
            ?.let { it in setOf("adapted_only", "adapted", "all", "true", "on") }
            ?: preferences.getBoolean(KEY_HOME_CUSTOM_ICONS_DISABLE_SYSTEM_MASK, false),
        disableLaunchIconFill = preferences.getBoolean(KEY_HOME_CUSTOM_ICONS_DISABLE_LAUNCH_FILL, true),
        fallbackUnmatched = preferences.getBoolean(KEY_HOME_CUSTOM_ICONS_FALLBACK_UNMATCHED, false),
        writeNightModeIcons = preferences.getBoolean(KEY_HOME_CUSTOM_ICONS_WRITE_NIGHT, false),
        useIconPackNightIcons = preferences.getBoolean(KEY_HOME_CUSTOM_ICONS_USE_PACK_NIGHT, true),
        nightIconPackPackage = preferences.getString(KEY_HOME_CUSTOM_ICONS_NIGHT_PACK_PACKAGE, "").orEmpty(),
        nightIconPackLabel = preferences.getString(KEY_HOME_CUSTOM_ICONS_NIGHT_PACK_LABEL, "").orEmpty(),
        nightModeDimPercent = preferences.getInt(KEY_HOME_CUSTOM_ICONS_NIGHT_DIM, 82).coerceIn(30, 100),
        clearLauncherCache = preferences.getBoolean(KEY_HOME_CUSTOM_ICONS_CLEAR_CACHE, true),
        autoRestartLauncher = preferences.getBoolean(KEY_HOME_CUSTOM_ICONS_AUTO_RESTART, true),
        lastAppliedCount = preferences.getInt(KEY_HOME_CUSTOM_ICONS_LAST_COUNT, 0).coerceAtLeast(0),
        lastAppliedAt = preferences.getLong(KEY_HOME_CUSTOM_ICONS_LAST_APPLIED_AT, 0L).coerceAtLeast(0L),
        renderParams = HomeCustomIconRenderParams.decode(preferences.getString(KEY_HOME_CUSTOM_ICONS_RENDER_JSON, null)),
        apps = decodeHomeCustomApps(preferences.getString(KEY_HOME_CUSTOM_ICONS_APPS_JSON, null)),
        adaptPinnedShortcuts = preferences.getBoolean(KEY_HOME_CUSTOM_ICONS_ADAPT_SHORTCUTS, true),
        shortcuts = decodeHomeCustomShortcuts(preferences.getString(KEY_HOME_CUSTOM_ICONS_SHORTCUTS_JSON, null)),
    )

internal fun completeHomeCustomIconPreset(values: JSONObject) {
    fun putBool(key: String, default: Boolean) {
        if (!values.has(key)) values.put(key, JSONObject().put("type", "boolean").put("value", default))
    }
    fun putInt(key: String, default: Int) {
        if (!values.has(key)) values.put(key, JSONObject().put("type", "int").put("value", default))
    }
    fun putLong(key: String, default: Long) {
        if (!values.has(key)) values.put(key, JSONObject().put("type", "long").put("value", default))
    }
    fun putString(key: String, default: String) {
        if (!values.has(key)) values.put(key, JSONObject().put("type", "string").put("value", default))
    }
    putBool(KEY_HOME_CUSTOM_ICONS_PACK_ENABLED, false)
    putString(KEY_HOME_CUSTOM_ICONS_PACK_PACKAGE, "")
    putString(KEY_HOME_CUSTOM_ICONS_PACK_LABEL, "")
    putString(KEY_HOME_CUSTOM_ICONS_PACK_SCOPE, HomeIconPackScope.ALL_APPS.id)
    putBool(KEY_HOME_CUSTOM_ICONS_PREFER_ACTIVITY, true)
    putBool(KEY_HOME_CUSTOM_ICONS_USE_PACK_MASK, false)
    putBool(KEY_HOME_CUSTOM_ICONS_PRESERVE_DEFAULT, true)
    putBool(KEY_HOME_CUSTOM_ICONS_OVERRIDE_DYNAMIC, true)
    putBool(KEY_HOME_CUSTOM_ICONS_ADAPT_DYNAMIC_PACK, true)
    val legacyMaskMode = values.optJSONObject("home_custom_icons_system_mask_mode")
        ?.takeUnless { it.isNull("value") }
        ?.optString("value")
        ?.trim()
        ?.lowercase()
        ?.takeIf { it.isNotEmpty() }
    if (legacyMaskMode != null) {
        values.put(
            KEY_HOME_CUSTOM_ICONS_DISABLE_SYSTEM_MASK,
            JSONObject()
                .put("type", "boolean")
                .put("value", legacyMaskMode in setOf("adapted_only", "adapted", "all", "true", "on")),
        )
    }
    values.remove("home_custom_icons_system_mask_mode")
    putBool(KEY_HOME_CUSTOM_ICONS_DISABLE_SYSTEM_MASK, false)
    putBool(KEY_HOME_CUSTOM_ICONS_DISABLE_LAUNCH_FILL, true)
    putBool(KEY_HOME_CUSTOM_ICONS_FALLBACK_UNMATCHED, false)
    putBool(KEY_HOME_CUSTOM_ICONS_WRITE_NIGHT, false)
    putBool(KEY_HOME_CUSTOM_ICONS_USE_PACK_NIGHT, true)
    putString(KEY_HOME_CUSTOM_ICONS_NIGHT_PACK_PACKAGE, "")
    putString(KEY_HOME_CUSTOM_ICONS_NIGHT_PACK_LABEL, "")
    putInt(KEY_HOME_CUSTOM_ICONS_NIGHT_DIM, 82)
    putBool(KEY_HOME_CUSTOM_ICONS_CLEAR_CACHE, true)
    putBool(KEY_HOME_CUSTOM_ICONS_AUTO_RESTART, true)
    putInt(KEY_HOME_CUSTOM_ICONS_LAST_COUNT, 0)
    putLong(KEY_HOME_CUSTOM_ICONS_LAST_APPLIED_AT, 0L)
    putString(KEY_HOME_CUSTOM_ICONS_RENDER_JSON, HomeCustomIconRenderParams().encode())
    putString(KEY_HOME_CUSTOM_ICONS_APPS_JSON, "[]")
    putBool(KEY_HOME_CUSTOM_ICONS_ADAPT_SHORTCUTS, true)
    putString(KEY_HOME_CUSTOM_ICONS_SHORTCUTS_JSON, "[]")
}

internal class HomeCustomIconSettingsStore(context: Context) {
    private val app = context.applicationContext
    private val local = app.getSharedPreferences(REMOTE_PREFERENCE_GROUP, Context.MODE_PRIVATE)
    val iconsDir: File get() = File(app.filesDir, HOME_CUSTOM_ICONS_DIRECTORY).apply { mkdirs() }

    val settings: HomeCustomIconSettings
        get() = readHomeCustomIconSettings(local)

    fun assetFile(assetId: String): File {
        require(isValidCustomIconAssetId(assetId)) { "Invalid icon asset id" }
        return File(iconsDir, "$assetId.png")
    }

    fun loadAssetBitmap(assetId: String, maxDimension: Int = 512): Bitmap? {
        if (!isValidCustomIconAssetId(assetId)) return null
        val file = File(iconsDir, "$assetId.png")
        if (!file.isFile) return null
        return runCatching { decodeScaledIconBytes(file.readBytes(), maxDimension) }.getOrNull()
    }

    fun importImage(uri: Uri): HomeCustomIconAsset {
        val displayName = app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }.orEmpty().ifBlank { "icon.png" }
        val raw = app.contentResolver.openInputStream(uri)?.use { it.readLimitedBytes(24 * 1024 * 1024) }
            ?: error("Cannot read selected image")
        val bitmap = decodeScaledIconBytes(raw, 512) ?: error("Unsupported image format")
        val id = "ico_${UUID.randomUUID().toString().replace("-", "").take(16)}"
        val target = assetFile(id)
        try {
            target.outputStream().use { out ->
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out))
            }
        } finally {
            bitmap.recycle()
        }
        return HomeCustomIconAsset(id = id, displayName = displayName, addedAt = System.currentTimeMillis())
    }

    fun deleteAsset(assetId: String) {
        if (!isValidCustomIconAssetId(assetId)) return
        runCatching { File(iconsDir, "$assetId.png").delete() }
    }

    fun pruneUnusedAssets(current: HomeCustomIconSettings) {
        val used = (current.apps.flatMap { it.customImages } + current.shortcuts.flatMap { it.customImages })
            .map { it.id }
            .toSet()
        iconsDir.listFiles()?.forEach { file ->
            if (file.isFile && file.name.endsWith(".png")) {
                val id = file.name.removeSuffix(".png")
                if (id !in used) runCatching { file.delete() }
            }
        }
    }

    fun syncRemote(service: XposedService) {
        write(service.getRemotePreferences(REMOTE_PREFERENCE_GROUP), settings)
    }

    fun update(service: XposedService?, transform: (HomeCustomIconSettings) -> HomeCustomIconSettings): HomeCustomIconSettings {
        val next = transform(settings)
        write(local, next)
        service?.getRemotePreferences(REMOTE_PREFERENCE_GROUP)?.let { write(it, next) }
        return next
    }

    private fun write(preferences: SharedPreferences, value: HomeCustomIconSettings) {
        preferences.edit()
            .putBoolean(KEY_HOME_CUSTOM_ICONS_PACK_ENABLED, value.iconPackEnabled)
            .putString(KEY_HOME_CUSTOM_ICONS_PACK_PACKAGE, value.iconPackPackage)
            .putString(KEY_HOME_CUSTOM_ICONS_PACK_LABEL, value.iconPackLabel)
            .putString(KEY_HOME_CUSTOM_ICONS_PACK_SCOPE, value.iconPackScope.id)
            .putBoolean(KEY_HOME_CUSTOM_ICONS_PREFER_ACTIVITY, value.preferActivityMatch)
            .putBoolean(KEY_HOME_CUSTOM_ICONS_USE_PACK_MASK, value.useIconPackMask)
            .putBoolean(KEY_HOME_CUSTOM_ICONS_PRESERVE_DEFAULT, value.preserveDefaultTheme)
            .putBoolean(KEY_HOME_CUSTOM_ICONS_OVERRIDE_DYNAMIC, value.overrideDynamicIcons)
            .putBoolean(KEY_HOME_CUSTOM_ICONS_ADAPT_DYNAMIC_PACK, value.adaptDynamicPackIcons)
            .putBoolean(KEY_HOME_CUSTOM_ICONS_DISABLE_SYSTEM_MASK, value.disableSystemMask)
            .remove("home_custom_icons_system_mask_mode")
            .putBoolean(KEY_HOME_CUSTOM_ICONS_DISABLE_LAUNCH_FILL, value.disableLaunchIconFill)
            .putBoolean(KEY_HOME_CUSTOM_ICONS_FALLBACK_UNMATCHED, value.fallbackUnmatched)
            .putBoolean(KEY_HOME_CUSTOM_ICONS_WRITE_NIGHT, value.writeNightModeIcons)
            .putBoolean(KEY_HOME_CUSTOM_ICONS_USE_PACK_NIGHT, value.useIconPackNightIcons)
            .putString(KEY_HOME_CUSTOM_ICONS_NIGHT_PACK_PACKAGE, value.nightIconPackPackage)
            .putString(KEY_HOME_CUSTOM_ICONS_NIGHT_PACK_LABEL, value.nightIconPackLabel)
            .putInt(KEY_HOME_CUSTOM_ICONS_NIGHT_DIM, value.nightModeDimPercent.coerceIn(30, 100))
            .putBoolean(KEY_HOME_CUSTOM_ICONS_CLEAR_CACHE, value.clearLauncherCache)
            .putBoolean(KEY_HOME_CUSTOM_ICONS_AUTO_RESTART, value.autoRestartLauncher)
            .putInt(KEY_HOME_CUSTOM_ICONS_LAST_COUNT, value.lastAppliedCount.coerceAtLeast(0))
            .putLong(KEY_HOME_CUSTOM_ICONS_LAST_APPLIED_AT, value.lastAppliedAt.coerceAtLeast(0L))
            .putString(KEY_HOME_CUSTOM_ICONS_RENDER_JSON, value.renderParams.encode())
            .putString(KEY_HOME_CUSTOM_ICONS_APPS_JSON, encodeHomeCustomApps(value.apps))
            .putBoolean(KEY_HOME_CUSTOM_ICONS_ADAPT_SHORTCUTS, value.adaptPinnedShortcuts)
            .putString(KEY_HOME_CUSTOM_ICONS_SHORTCUTS_JSON, encodeHomeCustomShortcuts(value.shortcuts))
            .apply()
    }
}

internal fun decodeScaledIconBytes(bytes: ByteArray, maxDimension: Int): Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    if (bounds.outWidth !in 1..16384 || bounds.outHeight !in 1..16384) return null
    val options = BitmapFactory.Options().apply {
        var sample = 1
        val limit = maxDimension * 2
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > limit) {
            sample *= 2
        }
        inSampleSize = sample
    }
    val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) ?: return null
    val maxSide = maxOf(decoded.width, decoded.height)
    if (maxSide <= maxDimension) return decoded
    val scaledW = (decoded.width * maxDimension / maxSide).coerceAtLeast(1)
    val scaledH = (decoded.height * maxDimension / maxSide).coerceAtLeast(1)
    return Bitmap.createScaledBitmap(decoded, scaledW, scaledH, true).also {
        if (it !== decoded) decoded.recycle()
    }
}

private fun InputStream.readLimitedBytes(limit: Int): ByteArray {
    val output = ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (true) {
        val read = read(buffer)
        if (read < 0) break
        require(output.size() + read <= limit) { "Image file too large" }
        output.write(buffer, 0, read)
    }
    return output.toByteArray()
}
