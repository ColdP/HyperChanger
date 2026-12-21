// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 btm_m
package btm.m.os4.systemuihook

import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import io.github.libxposed.api.XposedModuleInterface.PackageLoadedParam
import io.github.libxposed.service.XposedService
import java.io.File
import java.io.FileOutputStream
import btm.m.os4.systemuihook.ModuleLog as Log

internal const val KEY_HOME_RECENTS_CLEAR_MODE = "home_recents_clear_mode"

internal enum class HomeRecentsClearMode(val value: Int) {
    NONE(0),
    HIDE_KEEP_FUNCTION(1),
    HIDE_NO_FUNCTION(2),
    ;

    companion object {
        fun fromValue(value: Int): HomeRecentsClearMode = entries.firstOrNull { it.value == value } ?: NONE
    }
}

internal data class HomeRecentsSettings(
    val clearMode: HomeRecentsClearMode = HomeRecentsClearMode.NONE,
)

internal class HomeRecentsSettingsStore(private val context: Context) {
    private val local = context.getSharedPreferences(REMOTE_PREFERENCE_GROUP, Context.MODE_PRIVATE)

    var settings: HomeRecentsSettings = read(local)
        private set

    fun reload() {
        settings = read(local)
    }

    fun syncRemote(service: XposedService, stageNative: Boolean = true) {
        val remote = service.getRemotePreferences(REMOTE_PREFERENCE_GROUP)
        settings = if (remote.contains(KEY_HOME_RECENTS_CLEAR_MODE)) read(remote) else settings
        write(local, settings)
        write(remote, settings)
        if (stageNative) {
            stageHomeRecentsNativeConfig(
                context,
                settings,
                readHomeFolderSettings(local),
                readHomeMaterialSettings(local),
                readHomeNativeDockSettings(local),
            )
        }
    }

    fun update(service: XposedService?, transform: (HomeRecentsSettings) -> HomeRecentsSettings): Boolean {
        settings = transform(settings)
        write(local, settings)
        service?.getRemotePreferences(REMOTE_PREFERENCE_GROUP)?.let { write(it, settings) }
        return stageHomeRecentsNativeConfig(
            context,
            settings,
            readHomeFolderSettings(local),
            readHomeMaterialSettings(local),
            readHomeNativeDockSettings(local),
        )
    }

    private fun read(prefs: SharedPreferences) = readHomeRecentsSettings(prefs)

    private fun write(prefs: SharedPreferences, value: HomeRecentsSettings) {
        prefs.edit().putInt(KEY_HOME_RECENTS_CLEAR_MODE, value.clearMode.value).apply()
    }
}

internal fun readHomeRecentsSettings(prefs: SharedPreferences) = HomeRecentsSettings(
        clearMode = HomeRecentsClearMode.fromValue(
            prefs.getInt(KEY_HOME_RECENTS_CLEAR_MODE, HomeRecentsClearMode.NONE.value),
        ),
    )

/**
 * Writes the native launcher configuration consumed by the Rust launcher patcher.
 * Feature 18 hides the clear button while retaining its action; feature
 * 9 removes both the button and its action.
 */
internal fun syncHomeRecentsNativeConfig(
    param: PackageLoadedParam,
    settings: HomeRecentsSettings,
    folderSettings: HomeFolderSettings,
    materialSettings: HomeMaterialSettings = HomeMaterialSettings(),
    nativeDock: HomeNativeDockSettings = HomeNativeDockSettings(),
    multiSplitSettings: HomeMultiSplitSettings = HomeMultiSplitSettings(),
    fullGlass: HomeGlassNativeSettings = HomeGlassNativeSettings(),
    widgets: WidgetSettings = WidgetSettings(),
    folderViewport: HomeFolderViewportSettings = HomeFolderViewportSettings(),
    launchAnimation: HomeLaunchAnimationSettings = HomeLaunchAnimationSettings(),
    appearance: HomeAppearanceSettings = HomeAppearanceSettings(),
    menu: ShortcutMenuNative = ShortcutMenuNative(),
) {
    val dataDir = param.applicationInfo.dataDir ?: return
    val target = File(dataDir, "files/hyperpatch.bin")
    val desktopAllowed = ModuleSafetyRuntime.allows(SafetySection.DESKTOP)
    val glassAllowed = ModuleSafetyRuntime.allows(SafetySection.GLASS)
    val blob = buildHomeLauncherBlob(settings.clearMode.value, folderSettings.effectiveColumns, folderSettings.rowSpacing, folderSettings.rowSpacingEnabled,
        if (glassAllowed) materialSettings else HomeMaterialSettings(), nativeDock, multiSplitSettings.enabled,
        if (glassAllowed) fullGlass else HomeGlassNativeSettings(),
        widgets.copy(androidGlass = glassAllowed && widgets.androidGlass),
        folderViewport, if (desktopAllowed) appearance else HomeAppearanceSettings(),
        if (!desktopAllowed) ShortcutMenuNative() else if (glassAllowed) menu else menu.copy(glass = HomeGlassNativeRecord()))
    runCatching {
        target.parentFile?.mkdirs()
        val temp = File(target.parentFile, "${target.name}.tmp")
        FileOutputStream(temp).use { it.write(blob); it.fd.sync() }
        if (!temp.renameTo(target)) {
            target.outputStream().use { it.write(blob); it.flush() }
            temp.delete()
        }
        target.setReadable(true, false)
        target.parentFile?.setExecutable(true, false)
        val tiltFlag = File(dataDir, "files/hyperchanger-launch-tilt")
        if (desktopAllowed && launchAnimation.enabled) {
            tiltFlag.writeText(launchAnimation.toNativeConfigPayload())
            tiltFlag.setReadable(true, false)
        } else if (tiltFlag.exists()) {
            tiltFlag.delete()
        }
    }.onFailure { error ->
        btm.m.os4.systemuihook.ModuleLog.w("HyperChangerHomeRecents", "Could not write native launcher config", error)
    }
}

internal fun stageHomeRecentsNativeConfig(
    context: Context,
    settings: HomeRecentsSettings,
    folderSettings: HomeFolderSettings = readHomeFolderSettings(
        context.getSharedPreferences(REMOTE_PREFERENCE_GROUP, Context.MODE_PRIVATE),
    ),
    materialSettings: HomeMaterialSettings = readHomeMaterialSettings(
        context.getSharedPreferences(REMOTE_PREFERENCE_GROUP, Context.MODE_PRIVATE),
    ),
    nativeDock: HomeNativeDockSettings = readHomeNativeDockSettings(
        context.getSharedPreferences(REMOTE_PREFERENCE_GROUP, Context.MODE_PRIVATE),
    ),
    multiSplitSettings: HomeMultiSplitSettings = readLocalHomeMultiSplitSettings(context),
): Boolean = runCatching {
    val local = context.getSharedPreferences(REMOTE_PREFERENCE_GROUP, Context.MODE_PRIVATE)
    val safety = readModuleSafety(local)
    val desktopAllowed = safety.allows(SafetySection.DESKTOP)
    val glassAllowed = safety.allows(SafetySection.GLASS)
    val menu = if (desktopAllowed) resolveShortcutMenu(local, context) else ShortcutMenuNative()
    val blob = if (!desktopAllowed) buildHomeLauncherBlob(0, 0, fullGlass = HomeGlassNativeSettings())
    else buildHomeLauncherBlob(settings.clearMode.value, folderSettings.effectiveColumns, folderSettings.rowSpacing, folderSettings.rowSpacingEnabled,
        if (glassAllowed) materialSettings else HomeMaterialSettings(), nativeDock, multiSplitSettings.enabled,
        if (glassAllowed) resolveHomeGlassNativeSettings(local) else HomeGlassNativeSettings(),
        readWidgetSettings(local).let { it.copy(androidGlass = glassAllowed && it.androidGlass) },
        readHomeFolderViewport(local), readHomeAppearance(local),
        if (glassAllowed) menu else menu.copy(glass = HomeGlassNativeRecord()))
    // The Rust launcher cannot reliably read /data/adb, and its native startup
    // can precede Java package callbacks. Stage the complete config directly in
    // its own data directory with the launcher's UID and SELinux file context.
    val launcherDataDir = context.packageManager.getApplicationInfo(
        "com.miui.home", PackageManager.ApplicationInfoFlags.of(0),
    ).dataDir ?: error("Launcher data directory unavailable")
    val reveal = DockRevealConfig(
        enabled = desktopAllowed && nativeDock.enabled && nativeDock.glass && local.getBoolean(KEY_DOCK_ENTRY_ANIMATION, true),
    )
    val launchAnim = readHomeLaunchAnimationSettings(local)
    val bounds = runCatching {
        context.getSystemService(android.view.WindowManager::class.java)?.maximumWindowMetrics?.bounds
    }.getOrNull()
    val dispW = if (bounds != null) minOf(bounds.width(), bounds.height()) else 0
    val dispH = if (bounds != null) maxOf(bounds.width(), bounds.height()) else 0
    val launchMotionPayload = if (desktopAllowed && launchAnim.enabled) {
        launchAnim.toNativeConfigPayload(dispW, dispH)
    } else ""
    val command = buildHomeLauncherStageCommand(launcherDataDir, blob.size, if (desktopAllowed && multiSplitSettings.enabled) 6 else 3, moduleSafetyNativeFlags(local), reveal, launchMotionPayload)
    // Android app-data isolation hides other apps' directories in our mount
    // namespace, even after gaining UID 0. Magisk/KernelSU -M uses the global one.
    val process = ProcessBuilder("su", "-M", "-c", command).redirectErrorStream(true).start()
    val transfer = runCatching { process.outputStream.use { it.write(blob) } }
    val output = process.inputStream.bufferedReader().use { it.readText() }
    val exitCode = process.waitFor()
    check(exitCode == 0) { "Root config transport for $launcherDataDir exited $exitCode: $output" }
    transfer.getOrThrow()
    runCatching {
        val requested = readShortcutMenu(local).colorMode
        File(context.filesDir, "home-config-write.log").writeText(
            "${System.currentTimeMillis()}: Config staged successfully\n" +
                "Shortcut menu foreground requested=$requested resolved=${menu.colorMode}\n",
        )
    }
    true
}.onFailure {
    Log.w("HyperChangerHomeRecents", "Could not stage native launcher config", it)
    // Persist diagnostics even on devices that suppress app logcat messages.
    runCatching {
        File(context.filesDir, "home-config-write.log").writeText(
            "${System.currentTimeMillis()}: Config staging failed\n${it.stackTraceToString()}\n",
        )
    }
}
    .getOrDefault(false)
