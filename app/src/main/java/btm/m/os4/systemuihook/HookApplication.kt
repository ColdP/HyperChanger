// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 btm_m
package btm.m.os4.systemuihook

import android.app.Application
import io.github.libxposed.service.XposedService
import io.github.libxposed.service.XposedServiceHelper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

class HookApplication : Application(), XposedServiceHelper.OnServiceListener {
    internal val nativeBoseSupport by lazy { NativeBoseSupportStore(this) }
    private val pendingVersions = MutableStateFlow<Map<RequiredVersion, AppVersion?>>(emptyMap())
    internal val versionIssues = pendingVersions.asStateFlow()
    internal val versionChecks = FeatureVersionChecks(
        lookup = { it.installed(packageManager) },
        report = { target, installed -> pendingVersions.update { it + (target to installed) } },
    )

    internal fun dismissVersionIssues() {
        pendingVersions.value = emptyMap()
    }

    internal fun checkFeatureVersions() {
        versionChecks.recheck(getSharedPreferences(REMOTE_PREFERENCE_GROUP, MODE_PRIVATE)) { key ->
            runCatching {
                service.value?.getRemotePreferences(REMOTE_PREFERENCE_GROUP)?.edit()?.putBoolean(key, false)?.apply()
            }.onFailure { ModuleLog.w("FeatureVersions", "Could not disable $key remotely", it) }
        }
    }

    override fun onCreate() {
        super.onCreate()
        // Merged HyperMusicCover-Enhanced: install tablet activity-embedding split rules.
        // Its self-updater / crash-update hook are intentionally not started in the host.
        com.os4.musiccover.HmcAppBoot.install(this)
        ModuleLogger.attachApp(this)
        ModuleLogRepository.scheduleCleanup(this)
        Thread { runCatching { ModuleLogRepository(this).cleanup() } }.start()
        XposedServiceHelper.registerListener(this)
    }

    override fun onServiceBind(service: XposedService) {
        serviceState.value = service
        Thread({
            runCatching {
                AppInterfaceStyleSettings.sync(getSharedPreferences(REMOTE_PREFERENCE_GROUP, MODE_PRIVATE),
                    service.getRemotePreferences(REMOTE_PREFERENCE_GROUP))
            }.onFailure { ModuleLog.w("AppInterfaceStyle", "Could not sync app interface style", it) }
            runCatching { ModuleHomeIconStyleSettings.syncRemote(this, service) }
                .onFailure { ModuleLog.w("ModuleHomeIconStyle", "Could not sync module home icon style", it) }
            runCatching {
                AppGlassMaterialSettings.sync(getSharedPreferences(REMOTE_PREFERENCE_GROUP, MODE_PRIVATE),
                    service.getRemotePreferences(REMOTE_PREFERENCE_GROUP))
                AppLiquidGlassVersionSettings.sync(getSharedPreferences(REMOTE_PREFERENCE_GROUP, MODE_PRIVATE),
                    service.getRemotePreferences(REMOTE_PREFERENCE_GROUP))
                btm.m.liquidglass.NavigationLiquidGlassVersionSettings.syncPreferences(
                    getSharedPreferences(REMOTE_PREFERENCE_GROUP, MODE_PRIVATE),
                    service.getRemotePreferences(REMOTE_PREFERENCE_GROUP),
                )
            }.onFailure { ModuleLog.w("AppGlassMaterial", "Could not sync app glass material", it) }
            runCatching { CameraVersionCompatibility.enforce(this, service) }
                .onFailure { ModuleLog.w("CameraCompat", "Could not enforce camera compatibility", it) }
            runCatching { nativeBoseSupport.syncRemote(service) }
                .onFailure { ModuleLog.w("NativeBose", "Could not sync native BOSE device list", it) }
            runCatching { PersonalAssistantSettingsStore(this).syncRemote(service) }
                .onFailure { ModuleLog.w("PersonalAssistant", "Could not sync personal assistant settings", it) }
            runCatching { PowerBatterySettingsStore(this).syncRemote(service) }
                .onFailure { ModuleLog.w("PowerBattery", "Could not sync battery settings", it) }
            runCatching { SidebarFeatureSettingsStore(this).syncRemote(service) }
                .onFailure { ModuleLog.w("SidebarFeatures", "Could not sync temperature settings", it) }
            runCatching { WidgetSettingsStore(this).syncRemote(service) }
                .onFailure { ModuleLog.w("Widgets", "Could not sync widget settings", it) }
            runCatching { WidgetGlassSettingsStore(this).syncRemote(service) }
                .onFailure { ModuleLog.w("WidgetGlass", "Could not sync widget settings", it) }
            runCatching { SidebarSettingsStore(this).syncRemote(service) }
                .onFailure { ModuleLog.w("Sidebar", "Could not sync sidebar settings", it) }
            runCatching { SidebarToolboxGlassSettingsStore(this).syncRemote(service) }
                .onFailure { ModuleLog.w("SidebarToolboxGlass", "Could not sync sidebar toolbox glass settings", it) }
            runCatching { SidebarAppearanceSettingsStore(this).syncRemote(service) }
                .onFailure { ModuleLog.w("SidebarAppearance", "Could not sync sidebar appearance settings", it) }
            runCatching { SidebarShapeSettingsStore(this).syncRemote(service) }
                .onFailure { ModuleLog.w("SidebarShape", "Could not sync sidebar shape settings", it) }
            runCatching { SidebarColumnSpacingSettingsStore(this).syncRemote(service) }
                .onFailure { ModuleLog.w("SidebarSpacing", "Could not sync sidebar column spacing", it) }
            runCatching { SidebarIconCountSettingsStore(this).syncRemote(service) }
                .onFailure { ModuleLog.w("SidebarIconCount", "Could not sync sidebar icon count settings", it) }
            runCatching { PortalSettings.syncRemote(this, service) }
                .onFailure { ModuleLog.w("Portal", "Could not sync Portal settings", it) }
            runCatching { ContactsDialerSettings.syncRemote(this, service) }
                .onFailure { ModuleLog.w("ContactsDialer", "Could not sync dialer setting", it) }
            runCatching { AppNavigationSettingsStore(this).syncRemote(service) }
                .onFailure { ModuleLog.w("AppNavigation", "Could not sync app navigation settings", it) }
            runCatching { AppNavigationLayoutSettingsStore(this).syncRemote(service) }
                .onFailure { ModuleLog.w("AppNavigation", "Could not sync app navigation layout settings", it) }
            runCatching { btm.m.liquidglass.NavigationBadgeSettings.syncRemote(this, service) }
                .onFailure { ModuleLog.w("NavigationBadges", "Could not sync navigation badge setting", it) }
            runCatching { ModuleHotReloadSettingsStore(this).syncRemote(service) }
                .onFailure { ModuleLog.w("HotReload", "Could not sync hot reload setting", it) }
            runCatching { ModuleSafetySettingsStore(this).syncRemote(service) }
                .onFailure { ModuleLog.w("ModuleSafety", "Could not sync safety settings", it) }
            runCatching { CustomDepthWallpaperSettingsStore(this).syncRemote(service) }
                .onFailure { ModuleLog.w("CustomDepthWallpaper", "Could not sync custom depth wallpaper settings", it) }
            runCatching { VideoDepthSettingsStore(this).syncRemote(service) }
                .onFailure { ModuleLog.w("VideoDepth", "Could not sync video depth settings", it) }
            runCatching { DynamicWallpaperPortSettingsStore(this).syncRemote(service) }
                .onFailure { ModuleLog.w("DynamicWallpaperPort", "Could not sync dynamic wallpaper port settings", it) }
            runCatching { InteractiveWallpaperRemote.publish(this, service) }
                .onFailure { ModuleLog.w("InteractiveWallpaper", "Could not sync interactive wallpaper", it) }
            runCatching { HyperMusicCoverSettingsStore(this).syncRemote(service) }
                .onFailure { ModuleLog.w("HyperMusicCover", "Could not sync music settings", it) }
            runCatching { LockscreenCapsuleNotificationSettingsStore(this).syncRemote(service) }
                .onFailure { ModuleLog.w("HyperMusicCover", "Could not sync capsule notification types", it) }
            runCatching { LockscreenCapsuleBehaviorSettingsStore(this).syncRemote(service) }
                .onFailure { ModuleLog.w("HyperMusicCover", "Could not sync capsule behavior", it) }
            runCatching { MusicLockscreenSettingsStore(this).syncRemote(service) }
                .onFailure { ModuleLog.w("HyperMusicCover", "Could not sync music lockscreen master", it) }
            runCatching { RearScreenLyricsSettingsStore(this).syncRemote(service) }
                .onFailure { ModuleLog.w("RearScreenLyrics", "Could not sync rear screen lyrics settings", it) }
            runCatching { ScreenshotSettings.syncRemote(this, service) }
                .onFailure { ModuleLog.w("Screenshot", "Could not sync screenshot settings", it) }
        }, "hc-remote-sync").start()
        Thread({
            runCatching { MiSmartCardSettings(this).syncRemote(service) }
                .onFailure { ModuleLog.w("MiSmartCard", "Could not publish card faces", it) }
            runCatching { CameraWatermarkRemote.publish(this, service) }
                .onFailure { ModuleLog.w("CameraWatermark", "Could not publish watermark library", it) }
            runCatching { CameraShutterRemote.publish(this, service) }
                .onFailure { ModuleLog.w("CameraShutter", "Could not publish shutter sound library", it) }
        }, "hc-watermark-publish").start()
    }

    override fun onServiceDied(service: XposedService) {
        nativeBoseSupport.onServiceDied(service)
        if (serviceState.value === service) serviceState.value = null
    }

    companion object {
        private val serviceState = MutableStateFlow<XposedService?>(null)
        val service = serviceState.asStateFlow()
    }
}
