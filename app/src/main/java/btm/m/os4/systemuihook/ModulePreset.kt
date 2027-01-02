// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 btm_m
package btm.m.os4.systemuihook

import android.content.Context
import btm.m.os4.systemuihook.newnotificationcenter.completeImmersiveNotificationExtensionsPreset
import btm.m.os4.systemuihook.newnotificationcenter.completeImmersiveNotificationMotionPreset
import btm.m.os4.systemuihook.newnotificationcenter.completeIosNotificationBottomTextPreset
import btm.m.os4.systemuihook.newnotificationcenter.completeIosNotificationExpansionPreset
import btm.m.os4.systemuihook.newnotificationcenter.completeIosNotificationWidgetPreset
import btm.m.os4.systemuihook.newnotificationcenter.completeIosNotificationRefractionPreset
import io.github.libxposed.service.XposedService
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

private const val MODULE_PRESET_FORMAT = "hyperchanger-module-preset"
private const val MODULE_PRESET_VERSION = 2
private const val MODULE_PRESET_JSON = "preset.json"
private const val MODULE_PRESET_RESOURCE_ROOT = "resources/"

private val MODULE_PRESET_GROUPS = listOf(
    REMOTE_PREFERENCE_GROUP,
    "settings",
    DEVICE_PROFILE_PREFERENCES,
    SETTINGS_APPEARANCE_PREFERENCES,
    "device_profile_presets",
    "island_simulation",
    "island_simulation_image",
    "island_simulation_effects",
    "notification_simulator",
    "media_notification_simulator",
    "status_bar_icon_import",
)

// These values identify imported files or external image selections. Keeping them out of a
// preset leaves the files already selected on the device untouched when a preset is imported.
private val MODULE_PRESET_IMAGE_KEYS = setOf(
    "raster_wallpaper_uris",
    "home_mime",
    "home_version",
    "device_mime",
    "device_version",
    "logo_mime",
    "logo_version",
    "tutorial_card_image_mime",
    "tutorial_card_image_version",
    "tutorial_card_logo_mime",
    "tutorial_card_logo_version",
    "tutorial_card_background_mime",
    "tutorial_card_background_version",
    "style2_image_mime",
    "style2_image_version",
    "style2_logo_mime",
    "style2_logo_version",
    "style2_background_mime",
    "style2_background_version",
    "style3_background_mime",
    "style3_background_version",
    "style3_logo_mime",
    "style3_logo_version",
)

private fun isExcludedFromModulePreset(key: String): Boolean =
    key in MODULE_PRESET_IMAGE_KEYS ||
        key.startsWith("custom_depth_wallpaper_") ||
        key in DYNAMIC_WALLPAPER_PRESET_EXCLUDED_KEYS

object ModulePresetCodec {
    data class ExportedFile(val name: String, val bytes: ByteArray)
    data class PreviewGroup(val name: String, val keys: List<String>)
    data class Preview(
        val version: Int,
        val groups: List<PreviewGroup>,
        val resources: List<String>,
    )

    fun export(context: Context): String = exportJson(context)

    fun exportJson(context: Context): String {
        val groups = JSONObject()
        MODULE_PRESET_GROUPS.forEach { groupName ->
            val values = JSONObject()
            context.getSharedPreferences(groupName, Context.MODE_PRIVATE).all
                .filterKeys { !isExcludedFromModulePreset(it) }
                .forEach { (key, value) ->
                    value ?: return@forEach
                    values.put(key, encodeValue(value))
                }
            if (groupName == REMOTE_PREFERENCE_GROUP) {
                completeAppNavigationPreset(values, context.getSharedPreferences(groupName, Context.MODE_PRIVATE))
                completeModuleNavigationPreset(values)
                completeSharedViewAnimationPreset(values)
                completeAppNavigationLayoutPreset(values)
                completeModuleSearchPreset(values)
                completeAppInterfaceStylePreset(values)
                ModuleHomeIconStyleSettings.completePreset(values)
                completeAppGlassMaterialPreset(values)
                AppLiquidGlassVersionSettings.completePreset(values)
                btm.m.liquidglass.NavigationLiquidGlassVersionSettings.completePreset(values)
                completeStackedMobileCornerPreset(values)
                completeStatusBarSecondsPreset(values)
                completeGestureHandleBlurPreset(values)
                StatusBarClockSettings.completePreset(values)
                StatusBarClockLayoutSettings.completePreset(values)
                ScreenshotSettings.completePreset(values)
                MiSmartCardSettings.completePreset(values)
                completeStatusBarLeftIconsPreset(values)
                completeCcTileLayoutPreset(values)
                completeCcTileLayoutLandscapePreset(values)
                completeControlCenterConnectivityWidgetPreset(values)
                completeControlCenterTileGroupPreset(values)
                completeSystemUpdateUiPreset(values)
                completeSystemUpdateTitleBarBlurPreset(values)
                completeUpdaterRetroPreset(values)
                completeControlCenterTileSmoothingPreset(values)
                completeControlCenterSmallTileRadiusPreset(values)
                completeControlCenterMultiPagePreset(values)
                completeControlCenterMediaBigCoverPreset(values)
                completeControlCenterFocusModePreset(values)
                completeControlCenterTopContentPreset(values)
                completeControlCenterTopButtonsPlacementPreset(values)
                completeControlCenterTopButtonsGeometryPreset(values)
                MultiSmallIslandSettings.completePreset(values)
                PowerMenuSettings.completePreset(values)
                completeCapsuleNotificationPreset(values)
                completeLockscreenCapsuleBehaviorPreset(values)
                completeLockscreenBottomPreset(values)
                completeLockscreenCurtainUnlockPreset(values)
                completeMusicLockscreenVinylPreset(values)
                completeMusicLockscreenWallpaperPreset(values)
                completeMusicLockscreenCompactLyricsPreset(values)
                completeRearScreenLyricsPreset(values)
                completeIosNotificationExpansionPreset(values)
                completeIosNotificationWidgetPreset(values)
                completeIosNotificationBottomTextPreset(values)
                completeIosNotificationRefractionPreset(values)
                completeImmersiveNotificationMotionPreset(values)
                completeImmersiveNotificationExtensionsPreset(values)
                completeDockRevealPreset(values)
                completeHomeFolderViewportPreset(values)
                completeHomeAppearancePreset(values)
                completeShortcutMenuPreset(values)
                completeGalleryPhotoHookPreset(values)
                completeHomeCustomIconPreset(values)
                completeHomeLaunchAnimationPreset(values)
                completeSidebarPreset(values)
                completeSidebarToolboxGlassPreset(values)
                completeSidebarAppearancePreset(values)
                completeSidebarColumnSpacingPreset(values)
                completeSidebarShapePreset(values)
                completeSidebarIconCountPreset(values)
                completeSidebarFeaturePreset(values)
                completePersonalAssistantPreset(values)
                completeWidgetGlassPreset(values)
                completeWidgetPreset(values)
                completePowerBatteryPreset(values)
                completeOs4100PortPreset(values)
                completeGmsUnlockPreset(values)
                completeAirDropPreset(values)
                completeGmsQuickShareIslandPreset(values)
                completeSettingsTitleBarBlurPreset(values)
                completeSettingsGlassPreset(values)
                completeSogouImeXiaomiPreset(values)
                completeSettingsFloatingSearchPreset(values)
                completeSettingsLayoutPreset(values)
                completeClearFrostPreset(values)
                completeClassicControlCenterPreset(values)
                completeLockscreenClockCustomPreset(values)
                completeLockscreenClockTiltPreset(values)
                completeLockscreenWallpaperEffectsPreset(values)
                completeLockscreenEditorSliderPreset(values, context)
                completeOverlayAnimPreset(values)
                completeLockscreenClockGlassRefractionPreset(values)
                readLockscreenClockGlassRefractionSystemOrNull(context)?.let { live ->
                    values.put(KEY_LOCKSCREEN_CLOCK_GLASS_REFRACTION, typed("int", live))
                }
                readLockscreenClockGlassHighlightSystemOrNull(context)?.let { live ->
                    values.put(KEY_LOCKSCREEN_CLOCK_GLASS_HIGHLIGHT, typed("int", live))
                }
                readLockscreenClockShadowStrokeSystemOrNull(context)?.let { live ->
                    values.put(KEY_LOCKSCREEN_CLOCK_SHADOW_STROKE, typed("boolean", live))
                }
                readLockscreenClockShadowStrokeStrengthSystemOrNull(context)?.let { live ->
                    values.put(KEY_LOCKSCREEN_CLOCK_SHADOW_STROKE_STRENGTH, typed("int", live))
                }
                readLockscreenClockLiquidGlassSystemOrNull(context)?.let { live ->
                    values.put(KEY_LOCKSCREEN_CLOCK_LIQUID_GLASS, typed("boolean", live))
                }
                completeLockscreenWidgetExtendedPreset(values)
                completeLockscreenWidgetGlassPreset(values)
                completeLockscreenWidgetBackgroundShapePreset(values)
                completeDynamicWallpaperPortPreset(values)
                completeVideoDepthPreset(values)
                completeExpandedIslandGradientPreset(values)
                completeExpandedIslandLiquidGlassPreset(values)
                completeNotificationLiquidGlassPreset(values)
                completeLandscapeIslandShiftPreset(values)
            }
            if (groupName == SETTINGS_APPEARANCE_PREFERENCES) {
                val legacy = values.optJSONObject("color_mode_assets_enabled")?.optBoolean("value", false) ?: false
                // Normalize legacy scales and include dedicated style-3/4 controls and per-logo recognition modes.
                val controls = DeviceStyleCustomization.decode(values.optJSONObject(DEVICE_STYLE_CUSTOMIZATION_KEY)?.optString("value"), legacy)
                values.put(DEVICE_STYLE_CUSTOMIZATION_KEY, typed("string", controls.encode()))
                if (!values.has("style3_update_status_visible")) values.put("style3_update_status_visible", typed("boolean", true))
            }
            if (groupName == "settings") {
                completeCameraFeaturePreset(values)
                completeCameraWatermarkPreset(values)
                completeCameraShutterPreset(values)
                completeLegendaryImagePreset(values)
            }
            groups.put(groupName, values)
        }
        return JSONObject()
            .put("format", MODULE_PRESET_FORMAT)
            .put("version", MODULE_PRESET_VERSION)
            .put("groups", groups)
            .toString(2)
    }

    fun exportZip(context: Context): ByteArray {
        val output = ByteArrayOutputStream()
        // JSON-only presets preserve the current artwork. ZIP presets carry both the files and
        // their MIME metadata so the restored style 3 assets can actually be decoded.
        val appearance = SettingsAppearanceStore(context).settings
        val assets = JSONObject()
        val slots = listOf(APPEARANCE_SLOT_AUDIO_LOGO, APPEARANCE_SLOT_CPU_ICON, APPEARANCE_SLOT_STYLE3_CPU_ICON, APPEARANCE_SLOT_STYLE3_CAMERA_BRAND) + COLOR_MODE_ASSET_SLOTS + COLOR_MODE_ASSET_SLOTS.flatMap { slot ->
            listOf(colorModeAssetKey(slot, false), colorModeAssetKey(slot, true))
        }
        slots.forEach { slot ->
            val file = appearanceFile(context, slot)
            if (file.isFile && appearance.assetMime(slot).isNotBlank()) assets.put(slot, appearance.assetMime(slot))
        }
        val payload = JSONObject(exportJson(context)).put("appearanceAssets", assets).toString(2)
        ZipOutputStream(output).use { zip ->
            zip.putNextEntry(ZipEntry(MODULE_PRESET_JSON))
            zip.write(payload.toByteArray(Charsets.UTF_8))
            zip.closeEntry()
            resourceFiles(context).forEach { file ->
                zip.putNextEntry(ZipEntry(MODULE_PRESET_RESOURCE_ROOT + file.name))
                zip.write(file.bytes)
                zip.closeEntry()
            }
            MiSmartCardSettings(context).backup()?.let { backup ->
                zip.putNextEntry(ZipEntry(MODULE_PRESET_RESOURCE_ROOT + MI_SMART_CARD_BACKUP))
                zip.write(backup)
                zip.closeEntry()
            }
        }
        return output.toByteArray()
    }

    fun isZip(bytes: ByteArray): Boolean = bytes.size >= 4 &&
        bytes[0] == 'P'.code.toByte() && bytes[1] == 'K'.code.toByte() &&
        bytes[2] == 3.toByte() && bytes[3] == 4.toByte()

    fun preview(bytes: ByteArray): Preview {
        val entries = if (isZip(bytes)) readZip(bytes) else emptyMap()
        val payload = if (entries.isEmpty()) {
            bytes.toString(Charsets.UTF_8)
        } else {
            val preset = entries[MODULE_PRESET_JSON] ?: error("预设压缩包缺少配置文件")
            preset.toString(Charsets.UTF_8)
        }
        val root = JSONObject(payload)
        require(root.optString("format") == MODULE_PRESET_FORMAT) { "不支持的预设文件" }
        val version = root.optInt("version", 0)
        require(version in 1..MODULE_PRESET_VERSION) { "不支持的预设版本" }
        val groups = root.optJSONObject("groups") ?: error("预设内容为空")
        val previewGroups = MODULE_PRESET_GROUPS.mapNotNull { groupName ->
            val values = groups.optJSONObject(groupName) ?: return@mapNotNull null
            if (groupName == REMOTE_PREFERENCE_GROUP) {
                completeModuleNavigationPreset(values)
                completeSharedViewAnimationPreset(values)
                completeAppNavigationLayoutPreset(values)
                completeModuleSearchPreset(values)
                completeAppInterfaceStylePreset(values)
                ModuleHomeIconStyleSettings.completePreset(values)
                completeAppGlassMaterialPreset(values)
                AppLiquidGlassVersionSettings.completePreset(values)
                btm.m.liquidglass.NavigationLiquidGlassVersionSettings.completePreset(values)
                completeStackedMobileCornerPreset(values)
                completeStatusBarSecondsPreset(values)
                completeGestureHandleBlurPreset(values)
                StatusBarClockSettings.completePreset(values)
                StatusBarClockLayoutSettings.completePreset(values)
                ScreenshotSettings.completePreset(values)
                MiSmartCardSettings.completePreset(values)
                completeStatusBarLeftIconsPreset(values)
                completeCcTileLayoutPreset(values)
                completeCcTileLayoutLandscapePreset(values)
                completeControlCenterConnectivityWidgetPreset(values)
                completeControlCenterTileGroupPreset(values)
                completeSystemUpdateUiPreset(values)
                completeSystemUpdateTitleBarBlurPreset(values)
                completeUpdaterRetroPreset(values)
                completeControlCenterTileSmoothingPreset(values)
                completeControlCenterSmallTileRadiusPreset(values)
                completeControlCenterMultiPagePreset(values)
                completeControlCenterMediaBigCoverPreset(values)
                completeControlCenterFocusModePreset(values)
                completeControlCenterTopContentPreset(values)
                completeControlCenterTopButtonsPlacementPreset(values)
                completeControlCenterTopButtonsGeometryPreset(values)
                MultiSmallIslandSettings.completePreset(values)
                PowerMenuSettings.completePreset(values)
                completeCapsuleNotificationPreset(values)
                completeLockscreenCapsuleBehaviorPreset(values)
                completeLockscreenBottomPreset(values)
                completeLockscreenCurtainUnlockPreset(values)
                completeMusicLockscreenVinylPreset(values)
                completeMusicLockscreenWallpaperPreset(values)
                completeMusicLockscreenCompactLyricsPreset(values)
                completeRearScreenLyricsPreset(values)
                completeIosNotificationExpansionPreset(values)
                completeIosNotificationWidgetPreset(values)
                completeIosNotificationBottomTextPreset(values)
                completeIosNotificationRefractionPreset(values)
                completeImmersiveNotificationMotionPreset(values)
                completeImmersiveNotificationExtensionsPreset(values)
                completeDockRevealPreset(values)
                completeHomeFolderViewportPreset(values)
                completeHomeAppearancePreset(values)
                completeShortcutMenuPreset(values)
                completeGalleryPhotoHookPreset(values)
                completeHomeCustomIconPreset(values)
                completeHomeLaunchAnimationPreset(values)
                completeSidebarPreset(values)
                completeSidebarToolboxGlassPreset(values)
                completeSidebarAppearancePreset(values)
                completeSidebarColumnSpacingPreset(values)
                completeSidebarShapePreset(values)
                completeSidebarIconCountPreset(values)
                completeSidebarFeaturePreset(values)
                completePersonalAssistantPreset(values)
                completeWidgetGlassPreset(values)
                completeWidgetPreset(values)
                completePowerBatteryPreset(values)
                completeOs4100PortPreset(values)
                completeGmsUnlockPreset(values)
                completeAirDropPreset(values)
                completeGmsQuickShareIslandPreset(values)
                completeSettingsTitleBarBlurPreset(values)
                completeSettingsGlassPreset(values)
                completeSogouImeXiaomiPreset(values)
                completeSettingsFloatingSearchPreset(values)
                completeSettingsLayoutPreset(values)
                completeClearFrostPreset(values)
                completeClassicControlCenterPreset(values)
                completeLockscreenClockCustomPreset(values)
                completeLockscreenClockTiltPreset(values)
                completeLockscreenWallpaperEffectsPreset(values)
                completeLockscreenEditorSliderPreset(values)
                completeOverlayAnimPreset(values)
                completeLockscreenClockGlassRefractionPreset(values)
                completeLockscreenWidgetExtendedPreset(values)
                completeLockscreenWidgetGlassPreset(values)
                completeLockscreenWidgetBackgroundShapePreset(values)
                completeDynamicWallpaperPortPreset(values)
                completeVideoDepthPreset(values)
                completeExpandedIslandGradientPreset(values)
                completeExpandedIslandLiquidGlassPreset(values)
                completeNotificationLiquidGlassPreset(values)
                completeLandscapeIslandShiftPreset(values)
            }
            if (groupName == SETTINGS_APPEARANCE_PREFERENCES) {
                val legacy = values.optJSONObject("color_mode_assets_enabled")?.optBoolean("value", false) ?: false
                // Normalize legacy scales and include dedicated style-3/4 controls and per-logo recognition modes.
                val controls = DeviceStyleCustomization.decode(values.optJSONObject(DEVICE_STYLE_CUSTOMIZATION_KEY)?.optString("value"), legacy)
                values.put(DEVICE_STYLE_CUSTOMIZATION_KEY, typed("string", controls.encode()))
                if (!values.has("style3_update_status_visible")) values.put("style3_update_status_visible", typed("boolean", true))
            }
            if (groupName == "settings") {
                completeCameraFeaturePreset(values)
                completeCameraWatermarkPreset(values)
                completeCameraShutterPreset(values)
                completeLegendaryImagePreset(values)
            }
            PreviewGroup(
                groupName,
                values.keys().asSequence()
                    .filterNot(::isExcludedFromModulePreset)
                    .sorted()
                    .toList(),
            )
        }
        return Preview(
            version = version,
            groups = previewGroups,
            resources = entries.keys
                .filter { it.startsWith(MODULE_PRESET_RESOURCE_ROOT) }
                .map { it.removePrefix(MODULE_PRESET_RESOURCE_ROOT) }
                .sorted(),
        )
    }

    fun importBytes(context: Context, service: XposedService?, bytes: ByteArray) {
        if (!isZip(bytes)) {
            import(context, service, bytes.toString(Charsets.UTF_8))
            return
        }
        val entries = readZip(bytes)
        val preset = entries[MODULE_PRESET_JSON] ?: error("预设压缩包缺少配置文件")
        import(context, service, preset.toString(Charsets.UTF_8))
        val cardBackupPath = MODULE_PRESET_RESOURCE_ROOT + MI_SMART_CARD_BACKUP
        entries.filterKeys { it.startsWith(MODULE_PRESET_RESOURCE_ROOT) && it != cardBackupPath }
            .forEach { (path, value) -> restoreResource(context, path.removePrefix(MODULE_PRESET_RESOURCE_ROOT), value) }
        entries[cardBackupPath]?.let { MiSmartCardSettings(context).restore(it, service) }
        JSONObject(preset.toString(Charsets.UTF_8)).optJSONObject("appearanceAssets")?.let { assets ->
            val allowed = (listOf(APPEARANCE_SLOT_AUDIO_LOGO, APPEARANCE_SLOT_CPU_ICON, APPEARANCE_SLOT_STYLE3_CPU_ICON, APPEARANCE_SLOT_STYLE3_CAMERA_BRAND) + COLOR_MODE_ASSET_SLOTS + COLOR_MODE_ASSET_SLOTS.flatMap { slot ->
                listOf(colorModeAssetKey(slot, false), colorModeAssetKey(slot, true))
            }).toSet()
            SettingsAppearanceStore(context).update(service) { current ->
                assets.keys().asSequence().filter { it in allowed }.fold(current) { value, slot ->
                    val file = appearanceFile(context, slot)
                    if (file.isFile) value.withAsset(slot, assets.getString(slot), file.lastModified()) else value
                }
            }
        }
        service?.let { CameraWatermarkRemote.publish(context, it); CameraShutterRemote.publish(context, it); LockscreenClockFontRemote.publish(context, it) }
    }

    fun reset(context: Context, service: XposedService?) {
        MiSmartCardSettings(context).reset(service)
        MODULE_PRESET_GROUPS.forEach { group ->
            context.getSharedPreferences(group, Context.MODE_PRIVATE).edit().clear().apply()
            service?.getRemotePreferences(group)?.edit()?.clear()?.apply()
        }
        resourceRoots(context).forEach { it.deleteRecursively() }
        writeLockscreenClockGlassAllSystem(context, LockscreenClockGlassRefractionSettings())
        restoreLockscreenEditorSliderSettings(context)
        service?.let { CameraWatermarkRemote.publish(context, it); CameraShutterRemote.publish(context, it); LockscreenClockFontRemote.publish(context, it) }
    }

    fun import(
        context: Context,
        service: XposedService?,
        payload: String,
    ) {
        val root = JSONObject(payload)
        require(root.optString("format") == MODULE_PRESET_FORMAT) { "不支持的预设文件" }
        require(root.optInt("version", 0) in 1..MODULE_PRESET_VERSION) { "不支持的预设版本" }
        val groups = root.optJSONObject("groups") ?: error("预设内容为空")
        MODULE_PRESET_GROUPS.forEach { groupName ->
            val values = groups.optJSONObject(groupName) ?: return@forEach
            if (groupName == REMOTE_PREFERENCE_GROUP) {
                completeModuleNavigationPreset(values)
                completeSharedViewAnimationPreset(values)
                completeAppNavigationLayoutPreset(values)
                completeModuleSearchPreset(values)
                completeAppInterfaceStylePreset(values)
                ModuleHomeIconStyleSettings.completePreset(values)
                completeAppGlassMaterialPreset(values)
                AppLiquidGlassVersionSettings.completePreset(values)
                btm.m.liquidglass.NavigationLiquidGlassVersionSettings.completePreset(values)
                completeStackedMobileCornerPreset(values)
                completeStatusBarSecondsPreset(values)
                completeGestureHandleBlurPreset(values)
                StatusBarClockSettings.completePreset(values)
                StatusBarClockLayoutSettings.completePreset(values)
                ScreenshotSettings.completePreset(values)
                MiSmartCardSettings.completePreset(values)
                completeStatusBarLeftIconsPreset(values)
                completeCcTileLayoutPreset(values)
                completeCcTileLayoutLandscapePreset(values)
                completeControlCenterConnectivityWidgetPreset(values)
                completeControlCenterTileGroupPreset(values)
                completeSystemUpdateUiPreset(values)
                completeSystemUpdateTitleBarBlurPreset(values)
                completeUpdaterRetroPreset(values)
                completeControlCenterTileSmoothingPreset(values)
                completeControlCenterSmallTileRadiusPreset(values)
                completeControlCenterMultiPagePreset(values)
                completeControlCenterMediaBigCoverPreset(values)
                completeControlCenterFocusModePreset(values)
                completeControlCenterTopContentPreset(values)
                completeControlCenterTopButtonsPlacementPreset(values)
                completeControlCenterTopButtonsGeometryPreset(values)
                MultiSmallIslandSettings.completePreset(values)
                PowerMenuSettings.completePreset(values)
                completeCapsuleNotificationPreset(values)
                completeLockscreenCapsuleBehaviorPreset(values)
                completeLockscreenBottomPreset(values)
                completeLockscreenCurtainUnlockPreset(values)
                completeMusicLockscreenVinylPreset(values)
                completeMusicLockscreenWallpaperPreset(values)
                completeMusicLockscreenCompactLyricsPreset(values)
                completeRearScreenLyricsPreset(values)
                completeIosNotificationExpansionPreset(values)
                completeIosNotificationWidgetPreset(values)
                completeIosNotificationBottomTextPreset(values)
                completeIosNotificationRefractionPreset(values)
                completeImmersiveNotificationMotionPreset(values)
                completeImmersiveNotificationExtensionsPreset(values)
                completeDockRevealPreset(values)
                completeHomeFolderViewportPreset(values)
                completeHomeAppearancePreset(values)
                completeShortcutMenuPreset(values)
                completeGalleryPhotoHookPreset(values)
                completeHomeCustomIconPreset(values)
                completeHomeLaunchAnimationPreset(values)
                completeSidebarPreset(values)
                completeSidebarToolboxGlassPreset(values)
                completeSidebarAppearancePreset(values)
                completeSidebarColumnSpacingPreset(values)
                completeSidebarShapePreset(values)
                completeSidebarIconCountPreset(values)
                completeSidebarFeaturePreset(values)
                completePersonalAssistantPreset(values)
                completeWidgetGlassPreset(values)
                completeWidgetPreset(values)
                completePowerBatteryPreset(values)
                completeOs4100PortPreset(values)
                completeGmsUnlockPreset(values)
                completeAirDropPreset(values)
                completeGmsQuickShareIslandPreset(values)
                completeSettingsTitleBarBlurPreset(values)
                completeSettingsGlassPreset(values)
                completeSogouImeXiaomiPreset(values)
                completeSettingsFloatingSearchPreset(values)
                completeSettingsLayoutPreset(values)
                completeClearFrostPreset(values)
                completeClassicControlCenterPreset(values)
                completeLockscreenClockCustomPreset(values)
                completeLockscreenClockTiltPreset(values)
                completeLockscreenWallpaperEffectsPreset(values)
                completeLockscreenEditorSliderPreset(values)
                completeOverlayAnimPreset(values)
                completeLockscreenClockGlassRefractionPreset(values)
                completeLockscreenWidgetExtendedPreset(values)
                completeLockscreenWidgetGlassPreset(values)
                completeLockscreenWidgetBackgroundShapePreset(values)
                completeDynamicWallpaperPortPreset(values)
                completeVideoDepthPreset(values)
                completeExpandedIslandGradientPreset(values)
                completeExpandedIslandLiquidGlassPreset(values)
                completeNotificationLiquidGlassPreset(values)
                completeLandscapeIslandShiftPreset(values)
            }
            if (groupName == SETTINGS_APPEARANCE_PREFERENCES) {
                val legacy = values.optJSONObject("color_mode_assets_enabled")?.optBoolean("value", false) ?: false
                // Normalize legacy scales and include dedicated style-3/4 controls and per-logo recognition modes.
                val controls = DeviceStyleCustomization.decode(values.optJSONObject(DEVICE_STYLE_CUSTOMIZATION_KEY)?.optString("value"), legacy)
                values.put(DEVICE_STYLE_CUSTOMIZATION_KEY, typed("string", controls.encode()))
                if (!values.has("style3_update_status_visible")) values.put("style3_update_status_visible", typed("boolean", true))
            }
            if (groupName == "settings") {
                completeCameraFeaturePreset(values)
                completeCameraWatermarkPreset(values)
                completeCameraShutterPreset(values)
                completeLegendaryImagePreset(values)
            }
            val preserveMissingNavigation = groupName == REMOTE_PREFERENCE_GROUP
            if (groupName == REMOTE_PREFERENCE_GROUP) context.featureVersions.constrainPreset(values)
            applyValues(context.getSharedPreferences(groupName, Context.MODE_PRIVATE), values, replace = true,
                preserveMissingNavigation = preserveMissingNavigation)
            if (groupName == REMOTE_PREFERENCE_GROUP) {
                val restored = readLockscreenClockGlassRefractionSettings(
                    context.getSharedPreferences(groupName, Context.MODE_PRIVATE),
                )
                writeLockscreenClockGlassAllSystem(context, restored)
                restoreLockscreenEditorSliderSettings(context, context.getSharedPreferences(groupName, Context.MODE_PRIVATE))
            }
            service?.getRemotePreferences(groupName)?.let {
                applyValues(it, values, replace = true, preserveMissingNavigation = preserveMissingNavigation)
                if (preserveMissingNavigation) AppNavigationSettingsStore(context).syncPreferences(it)
            }
        }
    }

    private fun encodeValue(value: Any): JSONObject = when (value) {
        is Boolean -> typed("boolean", value)
        is Int -> typed("int", value)
        is Long -> typed("long", value)
        is Float -> typed("float", value)
        is Double -> typed("double", value)
        is String -> typed("string", value)
        is Set<*> -> typed(
            "string_set",
            JSONArray(value.filterIsInstance<String>().sorted()),
        )
        else -> error("不支持的设置类型: ${value::class.java.name}")
    }

    private fun typed(type: String, value: Any): JSONObject = JSONObject()
        .put("type", type)
        .put("value", value)

    private fun applyValues(
        preferences: android.content.SharedPreferences,
        values: JSONObject,
        replace: Boolean,
        preserveMissingNavigation: Boolean = false,
    ) {
        val editor = preferences.edit()
        // Older presets omitted settings that existed only in remote preferences.
        if (replace) preferences.all.keys.filter {
            !isExcludedFromModulePreset(it) && !values.has(it) &&
                !(preserveMissingNavigation && isAppNavigationPreference(it))
        }.forEach(editor::remove)
        values.keys().forEach { key ->
            if (isExcludedFromModulePreset(key)) return@forEach
            val encoded = values.optJSONObject(key) ?: error("预设字段格式错误: $key")
            when (encoded.optString("type")) {
                "boolean" -> editor.putBoolean(key, encoded.getBoolean("value"))
                "int" -> editor.putInt(key, encoded.getInt("value"))
                "long" -> editor.putLong(key, encoded.getLong("value"))
                "float" -> editor.putFloat(key, encoded.getDouble("value").toFloat())
                "double" -> editor.putFloat(key, encoded.getDouble("value").toFloat())
                "string" -> editor.putString(key, encoded.getString("value"))
                "string_set" -> {
                    val array = encoded.optJSONArray("value") ?: error("预设字段格式错误: $key")
                    editor.putFrameworkStringSet(key, buildSet {
                        for (index in 0 until array.length()) add(array.getString(index))
                    })
                }
                else -> error("预设字段类型不支持: $key")
            }
        }
        editor.apply()
    }

    private fun resourceFiles(context: Context): List<ExportedFile> {
        val root = context.filesDir
        val candidates = listOf(
            File(root, SETTINGS_ENTRY_ICON_FILE),
            File(root, SETTINGS_MODULE_ENTRY_ICON_FILE),
            File(root, "status_bar_icons.zip"),
            File(root, "lockscreen_editor_background.bin"),
            File(root, "lockscreen_widget/preview_background.bin"),
            File(root, btm.m.liquidglass.NavigationMaterialSettings.PREVIEW_FILE),
            File(root, "lockscreen_widget/signature.bin"),
            File(root, "normal_notification_image.webp"),
            File(root, "media_notification_cover.webp"),
        ) + listOf(
            File(root, "settings_appearance"),
            File(root, "rear_screenshot_shells"),
            File(root, "lyric_library"),
            File(root, ASSISTANT_BACKGROUND_DIRECTORY),
            File(root, CAMERA_WATERMARK_DIRECTORY),
            File(root, CAMERA_SHUTTER_DIRECTORY),
            File(root, LOCKSCREEN_CLOCK_FONT_DIRECTORY),
            File(root, HOME_CUSTOM_ICONS_DIRECTORY),
        )
        return candidates.flatMap { file ->
            if (!file.exists()) emptyList() else if (file.isDirectory) {
                file.walkTopDown().filter(File::isFile).map { child ->
                    ExportedFile(child.relativeTo(root).invariantSeparatorsPath, child.readBytes())
                }.toList()
            } else listOf(ExportedFile(file.relativeTo(root).invariantSeparatorsPath, file.readBytes()))
        }
    }

    private fun readZip(bytes: ByteArray): Map<String, ByteArray> {
        val result = linkedMapOf<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            var entry = zip.nextEntry
            var total = 0L
            while (entry != null) {
                require(!entry.isDirectory)
                val name = entry.name.replace('\\', '/')
                require(name == MODULE_PRESET_JSON || name.startsWith(MODULE_PRESET_RESOURCE_ROOT)) { "预设资源路径无效" }
                require(!name.contains("../") && !name.startsWith("/")) { "预设资源路径无效" }
                val data = zip.readBytes()
                total += data.size
                require(total <= 256L * 1024L * 1024L) { "预设资源过大" }
                result[name] = data
                entry = zip.nextEntry
            }
        }
        return result
    }

    private fun restoreResource(context: Context, relative: String, bytes: ByteArray) {
        require(relative.isNotBlank() && !relative.contains("../") && !relative.startsWith('/'))
        val root = context.filesDir.canonicalFile
        val target = File(root, relative).canonicalFile
        require(target.path == root.path || target.path.startsWith(root.path + File.separator)) { "预设资源路径无效" }
        target.parentFile?.mkdirs()
        target.writeBytes(bytes)
    }

    private fun resourceRoots(context: Context): List<File> = listOf(
        File(context.filesDir, SETTINGS_ENTRY_ICON_FILE),
        File(context.filesDir, SETTINGS_MODULE_ENTRY_ICON_FILE),
        File(context.filesDir, "status_bar_icons.zip"),
        File(context.filesDir, "lockscreen_editor_background.bin"),
        File(context.filesDir, "lockscreen_widget"),
        File(context.filesDir, "navigation_material"),
        File(context.filesDir, "normal_notification_image.webp"),
        File(context.filesDir, "media_notification_cover.webp"),
        File(context.filesDir, "settings_appearance"),
        File(context.filesDir, "rear_screenshot_shells"),
        File(context.filesDir, "lyric_library"),
        File(context.filesDir, ASSISTANT_BACKGROUND_DIRECTORY),
        File(context.filesDir, CAMERA_WATERMARK_DIRECTORY),
        File(context.filesDir, CAMERA_SHUTTER_DIRECTORY),
        File(context.filesDir, LOCKSCREEN_CLOCK_FONT_DIRECTORY),
        File(context.filesDir, HOME_CUSTOM_ICONS_DIRECTORY),
    )
}
