// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 btm_m
package btm.m.os4.systemuihook

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import io.github.libxposed.service.XposedService
import org.json.JSONObject

/**
 * Dedicated settings storage for customizing the System Updater (`com.android.updater`) interface.
 *
 * Stored under `KEY_SYSTEM_UPDATE_UI` in `REMOTE_PREFERENCE_GROUP` (never inside `HookSettings`),
 * so `RestartRecommendationTracker` automatically routes changes to `ScopeApplication.SYSTEM_UPDATE`.
 */
internal const val KEY_SYSTEM_UPDATE_UI = "system_update_ui_v1"

internal const val SYSTEM_UPDATE_UI_STYLE_SYSTEM = 0
internal const val SYSTEM_UPDATE_UI_STYLE_COLOROS = 1
internal const val SYSTEM_UPDATE_UI_STYLE_IOS = 2
internal const val SYSTEM_UPDATE_UI_STYLE_ONEUI = 3

internal const val APPEARANCE_SLOT_UPDATER_BACKGROUND = "updater_background"
internal const val APPEARANCE_SLOT_UPDATER_LOGO = "updater_logo"
internal val UPDATER_ASSET_SLOTS = listOf(
    APPEARANCE_SLOT_UPDATER_BACKGROUND,
    APPEARANCE_SLOT_UPDATER_LOGO,
)

internal const val UPDATER_THEME_SYSTEM = 0
internal const val UPDATER_THEME_LIGHT = 1
internal const val UPDATER_THEME_DARK = 2

internal const val UPDATER_TOPBAR_BTN_DEFAULT = 0
internal const val UPDATER_TOPBAR_BTN_GLASS_CIRCLE = 1
internal const val UPDATER_TOPBAR_BTN_MINIMAL = 2

internal const val UPDATER_BG_MODE_STYLE_DEFAULT = 0
internal const val UPDATER_BG_MODE_CUSTOM_IMAGE = 1
internal const val UPDATER_BG_MODE_PURE_COLOR = 2

internal const val UPDATER_LOGO_SOURCE_STYLE_DEFAULT = 0
internal const val UPDATER_LOGO_SOURCE_SYSTEM = 1
internal const val UPDATER_LOGO_SOURCE_CUSTOM_IMAGE = 2
internal const val UPDATER_LOGO_SOURCE_CUSTOM_TEXT = 3
internal const val UPDATER_LOGO_SOURCE_HIDDEN = 4

internal const val UPDATER_MATERIAL_SOLID = 0
internal const val UPDATER_MATERIAL_ADVANCED = 1
internal const val UPDATER_MATERIAL_SOFT_GLASS = 2

internal const val UPDATER_BUTTON_MATERIAL_DEFAULT = 0
internal const val UPDATER_BUTTON_MATERIAL_ADVANCED = 1
internal const val UPDATER_BUTTON_MATERIAL_SOFT_GLASS = 2

internal data class SystemUpdateUiSettings(
    // Master switch & style
    val enabled: Boolean = false,
    /** 0 = System default (no hook), 1 = ColorOS, 2 = iOS, 3 = OneUI. */
    val style: Int = SYSTEM_UPDATE_UI_STYLE_SYSTEM,
    /** 0 = follow system, 1 = light, 2 = dark. */
    val themeMode: Int = UPDATER_THEME_SYSTEM,
    val independentColorModeAssets: Boolean = false,

    // Top bar
    val showTopBarTitle: Boolean = true,
    val topBarTitle: String = "",
    /** 0 = style default, 1 = glass circles, 2 = minimal icons. */
    val topBarButtonStyle: Int = UPDATER_TOPBAR_BTN_DEFAULT,
    val topBarTitleScale: Int = 0,

    // Background & ambient glow
    /** 0 = style default ambient, 1 = custom image, 2 = pure color. */
    val backgroundMode: Int = UPDATER_BG_MODE_STYLE_DEFAULT,
    val backgroundPureColor: Int = 0xFF0E1020.toInt(),
    val ambientGlowEnabled: Boolean = true,
    /** 0 means use style built-in default accent/orb color. */
    val ambientPrimaryColor: Int = 0,
    /** 0 means use style built-in default secondary orb color. */
    val ambientSecondaryColor: Int = 0,
    val ambientGlowIntensity: Int = 100,
    val backgroundBlur: Int = 0,
    val backgroundScale: Int = 0,
    val backgroundX: Int = 0,
    val backgroundY: Int = 0,
    val backgroundDim: Int = 0,
    val backgroundMime: String = "",
    val backgroundVersion: Long = 0L,
    val backgroundLightMime: String = "",
    val backgroundLightVersion: Long = 0L,
    val backgroundDarkMime: String = "",
    val backgroundDarkVersion: Long = 0L,

    // Hero logo, title, device & version
    /** 0 = style preset, 1 = system logo, 2 = custom image, 3 = custom text, 4 = hidden. */
    val logoSource: Int = UPDATER_LOGO_SOURCE_STYLE_DEFAULT,
    val heroPrimaryText: String = "",
    val heroSecondaryText: String = "",
    val deviceNameVisible: Boolean = true,
    val customDeviceName: String = "",
    val customVersionText: String = "",
    /** 0 = start, 1 = center, 2 = end. */
    val logoAlignment: Int = 1,
    val logoScale: Int = 0,
    val heroTextScale: Int = 0,
    val logoX: Int = 0,
    val logoY: Int = 0,
    val heroTopSpacing: Int = 0,
    val heroLineSpacing: Int = 0,
    /** 0 = style default, 1 = light, 2 = dark. */
    val logoColorMode: Int = 0,
    /** 0 = style default, 1 = light, 2 = dark. */
    val heroTextColorMode: Int = 0,
    val logoMime: String = "",
    val logoVersion: Long = 0L,
    val logoLightMime: String = "",
    val logoLightVersion: Long = 0L,
    val logoDarkMime: String = "",
    val logoDarkVersion: Long = 0L,

    // Content card & changelog
    /** 0 = solid, 1 = advanced blur/frost, 2 = soft glass. */
    val cardMaterial: Int = UPDATER_MATERIAL_ADVANCED,
    /** 0 means style default surface color. */
    val cardColor: Int = 0,
    val cardOpacity: Int = 82,
    val cardBlurRadius: Int = 48,
    val cardHighlight: Boolean = true,
    val cardGlassPresetId: String = "builtin-custom-a",
    val cardGlassPresetJson: String = "",
    val cardCornerRadius: Int = 26,
    val cardHorizontalMargin: Int = 16,
    val changelogCollapsible: Boolean = true,
    val changelogDefaultExpanded: Boolean = true,
    val changelogTextScale: Int = 0,
    val showChangelogWhenUpToDate: Boolean = true,

    // Action buttons & progress bar
    /** 0 means style default accent color. */
    val accentColor: Int = 0,
    /** 0 = style default, 1 = advanced material, 2 = soft glass. */
    val buttonMaterial: Int = UPDATER_BUTTON_MATERIAL_DEFAULT,
    val buttonCornerRadius: Int = 26,
    val buttonHeightScale: Int = 0,
    val buttonWidthScale: Int = 0,
    val buttonTextScale: Int = 0,
    val buttonBottomOffset: Int = 0,
    val showSecondaryButton: Boolean = true,
    val progressBarHeight: Int = 8,
    val showProgressPercentage: Boolean = true,

    // Behavior & layout polish
    val compactLayout: Boolean = false,
    val preserveSevenTapUnlock: Boolean = true,
) {
    val isActive: Boolean
        get() = enabled && style in SYSTEM_UPDATE_UI_STYLE_COLOROS..SYSTEM_UPDATE_UI_STYLE_ONEUI

    fun normalized(): SystemUpdateUiSettings = copy(
        style = style.coerceIn(SYSTEM_UPDATE_UI_STYLE_SYSTEM, SYSTEM_UPDATE_UI_STYLE_ONEUI),
        themeMode = themeMode.coerceIn(UPDATER_THEME_SYSTEM, UPDATER_THEME_DARK),
        topBarTitle = topBarTitle.trim().take(32),
        topBarButtonStyle = topBarButtonStyle.coerceIn(UPDATER_TOPBAR_BTN_DEFAULT, UPDATER_TOPBAR_BTN_MINIMAL),
        topBarTitleScale = topBarTitleScale.coerceIn(-50, 100),
        backgroundMode = backgroundMode.coerceIn(UPDATER_BG_MODE_STYLE_DEFAULT, UPDATER_BG_MODE_PURE_COLOR),
        ambientGlowIntensity = ambientGlowIntensity.coerceIn(0, 200),
        backgroundBlur = backgroundBlur.coerceIn(0, 100),
        backgroundScale = backgroundScale.coerceIn(-100, 100),
        backgroundX = backgroundX.coerceIn(-100, 100),
        backgroundY = backgroundY.coerceIn(-100, 100),
        backgroundDim = backgroundDim.coerceIn(0, 80),
        logoSource = logoSource.coerceIn(UPDATER_LOGO_SOURCE_STYLE_DEFAULT, UPDATER_LOGO_SOURCE_HIDDEN),
        heroPrimaryText = heroPrimaryText.trim().take(40),
        heroSecondaryText = heroSecondaryText.trim().take(48),
        customDeviceName = customDeviceName.trim().take(48),
        customVersionText = customVersionText.trim().take(96),
        logoAlignment = logoAlignment.coerceIn(0, 2),
        logoScale = logoScale.coerceIn(-100, 100),
        heroTextScale = heroTextScale.coerceIn(-50, 100),
        logoX = logoX.coerceIn(-100, 100),
        logoY = logoY.coerceIn(-100, 100),
        heroTopSpacing = heroTopSpacing.coerceIn(-80, 120),
        heroLineSpacing = heroLineSpacing.coerceIn(-40, 80),
        logoColorMode = logoColorMode.coerceIn(0, 2),
        heroTextColorMode = heroTextColorMode.coerceIn(0, 2),
        cardMaterial = cardMaterial.coerceIn(UPDATER_MATERIAL_SOLID, UPDATER_MATERIAL_SOFT_GLASS),
        cardOpacity = cardOpacity.coerceIn(0, 100),
        cardBlurRadius = cardBlurRadius.coerceIn(0, 120),
        cardCornerRadius = cardCornerRadius.coerceIn(0, 48),
        cardHorizontalMargin = cardHorizontalMargin.coerceIn(0, 40),
        changelogTextScale = changelogTextScale.coerceIn(-40, 80),
        buttonMaterial = buttonMaterial.coerceIn(UPDATER_BUTTON_MATERIAL_DEFAULT, UPDATER_BUTTON_MATERIAL_SOFT_GLASS),
        buttonCornerRadius = buttonCornerRadius.coerceIn(0, 40),
        buttonHeightScale = buttonHeightScale.coerceIn(-40, 60),
        buttonWidthScale = buttonWidthScale.coerceIn(-50, 20),
        buttonTextScale = buttonTextScale.coerceIn(-40, 60),
        buttonBottomOffset = buttonBottomOffset.coerceIn(-40, 80),
        progressBarHeight = progressBarHeight.coerceIn(4, 24),
    )

    fun assetMime(slot: String): String = when (slot) {
        APPEARANCE_SLOT_UPDATER_BACKGROUND -> backgroundMime
        colorModeAssetKey(APPEARANCE_SLOT_UPDATER_BACKGROUND, false) -> backgroundLightMime
        colorModeAssetKey(APPEARANCE_SLOT_UPDATER_BACKGROUND, true) -> backgroundDarkMime
        APPEARANCE_SLOT_UPDATER_LOGO -> logoMime
        colorModeAssetKey(APPEARANCE_SLOT_UPDATER_LOGO, false) -> logoLightMime
        colorModeAssetKey(APPEARANCE_SLOT_UPDATER_LOGO, true) -> logoDarkMime
        else -> ""
    }

    fun assetVersion(slot: String): Long = when (slot) {
        APPEARANCE_SLOT_UPDATER_BACKGROUND -> backgroundVersion
        colorModeAssetKey(APPEARANCE_SLOT_UPDATER_BACKGROUND, false) -> backgroundLightVersion
        colorModeAssetKey(APPEARANCE_SLOT_UPDATER_BACKGROUND, true) -> backgroundDarkVersion
        APPEARANCE_SLOT_UPDATER_LOGO -> logoVersion
        colorModeAssetKey(APPEARANCE_SLOT_UPDATER_LOGO, false) -> logoLightVersion
        colorModeAssetKey(APPEARANCE_SLOT_UPDATER_LOGO, true) -> logoDarkVersion
        else -> 0L
    }

    fun withAsset(slot: String, mime: String, version: Long): SystemUpdateUiSettings = when (slot) {
        APPEARANCE_SLOT_UPDATER_BACKGROUND -> copy(backgroundMime = mime, backgroundVersion = version)
        colorModeAssetKey(APPEARANCE_SLOT_UPDATER_BACKGROUND, false) -> copy(backgroundLightMime = mime, backgroundLightVersion = version)
        colorModeAssetKey(APPEARANCE_SLOT_UPDATER_BACKGROUND, true) -> copy(backgroundDarkMime = mime, backgroundDarkVersion = version)
        APPEARANCE_SLOT_UPDATER_LOGO -> copy(logoMime = mime, logoVersion = version)
        colorModeAssetKey(APPEARANCE_SLOT_UPDATER_LOGO, false) -> copy(logoLightMime = mime, logoLightVersion = version)
        colorModeAssetKey(APPEARANCE_SLOT_UPDATER_LOGO, true) -> copy(logoDarkMime = mime, logoDarkVersion = version)
        else -> this
    }

    fun effectiveSlot(baseSlot: String, isDark: Boolean): String =
        if (independentColorModeAssets && baseSlot in UPDATER_ASSET_SLOTS) {
            colorModeAssetKey(baseSlot, isDark)
        } else {
            baseSlot
        }

    fun resolveGlass(): SoftGlassSettings = runCatching {
        SoftGlassPresetCodec.decode(cardGlassPresetJson).settings.copy(enabled = true)
    }.getOrElse {
        builtInSoftGlassPresets().firstOrNull { it.id == cardGlassPresetId }?.settings?.copy(enabled = true)
            ?: builtInSoftGlassPresets().first().settings.copy(enabled = true)
    }

    fun encode(includeAssetMeta: Boolean = true): String = JSONObject().apply {
        put("enabled", enabled)
        put("style", style)
        put("themeMode", themeMode)
        put("independentColorModeAssets", independentColorModeAssets)
        put("showTopBarTitle", showTopBarTitle)
        put("topBarTitle", topBarTitle)
        put("topBarButtonStyle", topBarButtonStyle)
        put("topBarTitleScale", topBarTitleScale)
        put("backgroundMode", backgroundMode)
        put("backgroundPureColor", backgroundPureColor)
        put("ambientGlowEnabled", ambientGlowEnabled)
        put("ambientPrimaryColor", ambientPrimaryColor)
        put("ambientSecondaryColor", ambientSecondaryColor)
        put("ambientGlowIntensity", ambientGlowIntensity)
        put("backgroundBlur", backgroundBlur)
        put("backgroundScale", backgroundScale)
        put("backgroundX", backgroundX)
        put("backgroundY", backgroundY)
        put("backgroundDim", backgroundDim)
        put("logoSource", logoSource)
        put("heroPrimaryText", heroPrimaryText)
        put("heroSecondaryText", heroSecondaryText)
        put("deviceNameVisible", deviceNameVisible)
        put("customDeviceName", customDeviceName)
        put("customVersionText", customVersionText)
        put("logoAlignment", logoAlignment)
        put("logoScale", logoScale)
        put("heroTextScale", heroTextScale)
        put("logoX", logoX)
        put("logoY", logoY)
        put("heroTopSpacing", heroTopSpacing)
        put("heroLineSpacing", heroLineSpacing)
        put("logoColorMode", logoColorMode)
        put("heroTextColorMode", heroTextColorMode)
        put("cardMaterial", cardMaterial)
        put("cardColor", cardColor)
        put("cardOpacity", cardOpacity)
        put("cardBlurRadius", cardBlurRadius)
        put("cardHighlight", cardHighlight)
        put("cardGlassPresetId", cardGlassPresetId)
        put("cardGlassPresetJson", cardGlassPresetJson)
        put("cardCornerRadius", cardCornerRadius)
        put("cardHorizontalMargin", cardHorizontalMargin)
        put("changelogCollapsible", changelogCollapsible)
        put("changelogDefaultExpanded", changelogDefaultExpanded)
        put("changelogTextScale", changelogTextScale)
        put("showChangelogWhenUpToDate", showChangelogWhenUpToDate)
        put("accentColor", accentColor)
        put("buttonMaterial", buttonMaterial)
        put("buttonCornerRadius", buttonCornerRadius)
        put("buttonHeightScale", buttonHeightScale)
        put("buttonWidthScale", buttonWidthScale)
        put("buttonTextScale", buttonTextScale)
        put("buttonBottomOffset", buttonBottomOffset)
        put("showSecondaryButton", showSecondaryButton)
        put("progressBarHeight", progressBarHeight)
        put("showProgressPercentage", showProgressPercentage)
        put("compactLayout", compactLayout)
        put("preserveSevenTapUnlock", preserveSevenTapUnlock)
        if (includeAssetMeta) {
            put("backgroundMime", backgroundMime)
            put("backgroundVersion", backgroundVersion)
            put("backgroundLightMime", backgroundLightMime)
            put("backgroundLightVersion", backgroundLightVersion)
            put("backgroundDarkMime", backgroundDarkMime)
            put("backgroundDarkVersion", backgroundDarkVersion)
            put("logoMime", logoMime)
            put("logoVersion", logoVersion)
            put("logoLightMime", logoLightMime)
            put("logoLightVersion", logoLightVersion)
            put("logoDarkMime", logoDarkMime)
            put("logoDarkVersion", logoDarkVersion)
        }
    }.toString()

    companion object {
        fun decode(raw: String?): SystemUpdateUiSettings = runCatching {
            val j = JSONObject(raw ?: "{}")
            SystemUpdateUiSettings(
                enabled = j.optBoolean("enabled", false),
                style = j.optInt("style", SYSTEM_UPDATE_UI_STYLE_SYSTEM),
                themeMode = j.optInt("themeMode", UPDATER_THEME_SYSTEM),
                independentColorModeAssets = j.optBoolean("independentColorModeAssets", false),
                showTopBarTitle = j.optBoolean("showTopBarTitle", true),
                topBarTitle = j.optString("topBarTitle", ""),
                topBarButtonStyle = j.optInt("topBarButtonStyle", UPDATER_TOPBAR_BTN_DEFAULT),
                topBarTitleScale = j.optInt("topBarTitleScale", 0),
                backgroundMode = j.optInt("backgroundMode", UPDATER_BG_MODE_STYLE_DEFAULT),
                backgroundPureColor = j.optInt("backgroundPureColor", 0xFF0E1020.toInt()),
                ambientGlowEnabled = j.optBoolean("ambientGlowEnabled", true),
                ambientPrimaryColor = j.optInt("ambientPrimaryColor", 0),
                ambientSecondaryColor = j.optInt("ambientSecondaryColor", 0),
                ambientGlowIntensity = j.optInt("ambientGlowIntensity", 100),
                backgroundBlur = j.optInt("backgroundBlur", 0),
                backgroundScale = j.optInt("backgroundScale", 0),
                backgroundX = j.optInt("backgroundX", 0),
                backgroundY = j.optInt("backgroundY", 0),
                backgroundDim = j.optInt("backgroundDim", 0),
                backgroundMime = j.optString("backgroundMime", ""),
                backgroundVersion = j.optLong("backgroundVersion", 0L),
                backgroundLightMime = j.optString("backgroundLightMime", ""),
                backgroundLightVersion = j.optLong("backgroundLightVersion", 0L),
                backgroundDarkMime = j.optString("backgroundDarkMime", ""),
                backgroundDarkVersion = j.optLong("backgroundDarkVersion", 0L),
                logoSource = j.optInt("logoSource", UPDATER_LOGO_SOURCE_STYLE_DEFAULT),
                heroPrimaryText = j.optString("heroPrimaryText", ""),
                heroSecondaryText = j.optString("heroSecondaryText", ""),
                deviceNameVisible = j.optBoolean("deviceNameVisible", true),
                customDeviceName = j.optString("customDeviceName", ""),
                customVersionText = j.optString("customVersionText", ""),
                logoAlignment = j.optInt("logoAlignment", 1),
                logoScale = j.optInt("logoScale", 0),
                heroTextScale = j.optInt("heroTextScale", 0),
                logoX = j.optInt("logoX", 0),
                logoY = j.optInt("logoY", 0),
                heroTopSpacing = j.optInt("heroTopSpacing", 0),
                heroLineSpacing = j.optInt("heroLineSpacing", 0),
                logoColorMode = j.optInt("logoColorMode", 0),
                heroTextColorMode = j.optInt("heroTextColorMode", 0),
                logoMime = j.optString("logoMime", ""),
                logoVersion = j.optLong("logoVersion", 0L),
                logoLightMime = j.optString("logoLightMime", ""),
                logoLightVersion = j.optLong("logoLightVersion", 0L),
                logoDarkMime = j.optString("logoDarkMime", ""),
                logoDarkVersion = j.optLong("logoDarkVersion", 0L),
                cardMaterial = j.optInt("cardMaterial", UPDATER_MATERIAL_ADVANCED),
                cardColor = j.optInt("cardColor", 0),
                cardOpacity = j.optInt("cardOpacity", 82),
                cardBlurRadius = j.optInt("cardBlurRadius", 48),
                cardHighlight = j.optBoolean("cardHighlight", true),
                cardGlassPresetId = j.optString("cardGlassPresetId", "builtin-custom-a"),
                cardGlassPresetJson = j.optString("cardGlassPresetJson", ""),
                cardCornerRadius = j.optInt("cardCornerRadius", 26),
                cardHorizontalMargin = j.optInt("cardHorizontalMargin", 16),
                changelogCollapsible = j.optBoolean("changelogCollapsible", true),
                changelogDefaultExpanded = j.optBoolean("changelogDefaultExpanded", true),
                changelogTextScale = j.optInt("changelogTextScale", 0),
                showChangelogWhenUpToDate = j.optBoolean("showChangelogWhenUpToDate", true),
                accentColor = j.optInt("accentColor", 0),
                buttonMaterial = j.optInt("buttonMaterial", UPDATER_BUTTON_MATERIAL_DEFAULT),
                buttonCornerRadius = j.optInt("buttonCornerRadius", 26),
                buttonHeightScale = j.optInt("buttonHeightScale", 0),
                buttonWidthScale = j.optInt("buttonWidthScale", 0),
                buttonTextScale = j.optInt("buttonTextScale", 0),
                buttonBottomOffset = j.optInt("buttonBottomOffset", 0),
                showSecondaryButton = j.optBoolean("showSecondaryButton", true),
                progressBarHeight = j.optInt("progressBarHeight", 8),
                showProgressPercentage = j.optBoolean("showProgressPercentage", true),
                compactLayout = j.optBoolean("compactLayout", false),
                preserveSevenTapUnlock = j.optBoolean("preserveSevenTapUnlock", true),
            ).normalized()
        }.getOrElse { SystemUpdateUiSettings() }
    }
}

internal fun readSystemUpdateUiSettings(preferences: SharedPreferences): SystemUpdateUiSettings =
    SystemUpdateUiSettings.decode(preferences.getString(KEY_SYSTEM_UPDATE_UI, null))

internal fun updaterAssetProviderUri(slot: String): Uri = Uri.Builder()
    .scheme("content")
    .authority(SETTINGS_APPEARANCE_AUTHORITY)
    .appendPath(slot)
    .build()

internal fun isUpdaterAssetSlot(slot: String): Boolean {
    val base = slot.substringBefore(':')
    return base in UPDATER_ASSET_SLOTS
}

internal fun allUpdaterAssetSlotKeys(): List<String> =
    UPDATER_ASSET_SLOTS + UPDATER_ASSET_SLOTS.flatMap { slot ->
        listOf(colorModeAssetKey(slot, false), colorModeAssetKey(slot, true))
    }

internal class SystemUpdateUiStore(context: Context) {
    private val local = context.getSharedPreferences(REMOTE_PREFERENCE_GROUP, Context.MODE_PRIVATE)
    var settings: SystemUpdateUiSettings = readSystemUpdateUiSettings(local)
        private set

    fun reload() {
        settings = readSystemUpdateUiSettings(local)
    }

    fun syncRemote(service: XposedService) {
        val remote = service.getRemotePreferences(REMOTE_PREFERENCE_GROUP)
        settings = if (remote.contains(KEY_SYSTEM_UPDATE_UI)) {
            readSystemUpdateUiSettings(remote)
        } else {
            settings
        }
        write(local, settings)
        write(remote, settings)
    }

    fun update(service: XposedService?, transform: (SystemUpdateUiSettings) -> SystemUpdateUiSettings) {
        settings = transform(settings).normalized()
        write(local, settings)
        service?.getRemotePreferences(REMOTE_PREFERENCE_GROUP)?.let { write(it, settings) }
    }

    private fun write(p: SharedPreferences, value: SystemUpdateUiSettings) {
        p.edit().putString(KEY_SYSTEM_UPDATE_UI, value.encode(includeAssetMeta = true)).apply()
    }
}

internal fun completeSystemUpdateUiPreset(values: JSONObject) {
    val existing = values.optJSONObject(KEY_SYSTEM_UPDATE_UI)?.optString("value")
    val decoded = SystemUpdateUiSettings.decode(existing)
    values.put(
        KEY_SYSTEM_UPDATE_UI,
        JSONObject()
            .put("type", "string")
            .put("value", decoded.encode(includeAssetMeta = false)),
    )
}
