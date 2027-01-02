// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 btm_m
package btm.m.os4.systemuihook

import android.content.Context
import android.content.SharedPreferences
import io.github.libxposed.service.XposedService
import org.json.JSONArray
import org.json.JSONObject

internal const val KEY_DYN_WP_ENABLED = "dynamic_wallpaper_port_enabled"
internal const val KEY_DYN_WP_INJECT_THEME = "dynamic_wallpaper_port_inject_theme"
internal const val KEY_DYN_WP_STAGED_THEME_ROOT = "dynamic_wallpaper_port_staged_theme_root"
internal const val KEY_DYN_WP_STAGED_CMF_CONFIG = "dynamic_wallpaper_port_staged_cmf_config"
internal const val KEY_DYN_WP_STAGED_MI_ROOT = "dynamic_wallpaper_port_staged_mi_root"
internal const val KEY_DYN_WP_PLAYBACK_MODE = "dynamic_wallpaper_port_playback_mode"
internal const val KEY_DYN_WP_PLAYBACK_SPEED = "dynamic_wallpaper_port_playback_speed"
internal const val KEY_DYN_WP_FULLSCREEN_AOD_COMPAT = "dynamic_wallpaper_port_fullscreen_aod_compat"
internal const val KEY_DYN_WP_FORCE_REVERSE_TRANSITION = "dynamic_wallpaper_port_force_reverse_transition"
internal const val KEY_DYN_WP_BYPASS_VALIDATION = "dynamic_wallpaper_port_bypass_validation"
internal const val KEY_DYN_WP_DISABLED_PACKS = "dynamic_wallpaper_port_disabled_packs"
internal const val KEY_DYN_WP_DISABLED_ENTRIES = "dynamic_wallpaper_port_disabled_entries"
internal const val KEY_DYN_WP_CLOUD_MIRROR = "dynamic_wallpaper_port_cloud_mirror"
internal const val KEY_DYN_WP_TENDIES_LIVE_RENDER = "dynamic_wallpaper_port_tendies_live_render"

internal const val DYN_WP_PLAYBACK_ALL_KEYFRAME = 0
internal const val DYN_WP_PLAYBACK_LOOP = 1
internal const val DYN_WP_PLAYBACK_ONCE = 2

internal const val DYN_WP_MIRROR_GITHUB = "github"
internal const val DYN_WP_MIRROR_GHFAST = "ghfast"
internal const val DYN_WP_MIRROR_GHPROXY = "ghproxy"
internal const val DYN_WP_MIRROR_JSDELIVR = "jsdelivr"
private val VALID_DYN_WP_MIRRORS = setOf(
    DYN_WP_MIRROR_GITHUB,
    DYN_WP_MIRROR_GHFAST,
    DYN_WP_MIRROR_GHPROXY,
    DYN_WP_MIRROR_JSDELIVR,
)

internal const val DYN_WP_STAGED_SUBDIR = "hyperchanger_dynamic_wallpapers"

internal val DYNAMIC_WALLPAPER_PRESET_EXCLUDED_KEYS = setOf(
    KEY_DYN_WP_STAGED_THEME_ROOT,
    KEY_DYN_WP_STAGED_CMF_CONFIG,
    KEY_DYN_WP_STAGED_MI_ROOT,
)

internal data class DynamicWallpaperPortSettings(
    val enabled: Boolean = true,
    val injectIntoThemeManager: Boolean = true,
    val stagedThemeRoot: String = "",
    val stagedCmfConfigPath: String = "",
    val stagedMiRoot: String = "",
    val playbackMode: Int = DYN_WP_PLAYBACK_ALL_KEYFRAME,
    val playbackSpeedPercent: Int = 100,
    val fullScreenAodCompat: Boolean = true,
    val forceReverseTransition: Boolean = false,
    val bypassVideoValidation: Boolean = true,
    val disabledPackIds: Set<String> = emptySet(),
    val disabledEntryIds: Set<String> = emptySet(),
    val cloudMirror: String = DYN_WP_MIRROR_GITHUB,
    val tendiesLiveRender: Boolean = false,
) {
    fun normalized(): DynamicWallpaperPortSettings = copy(
        playbackMode = playbackMode.coerceIn(DYN_WP_PLAYBACK_ALL_KEYFRAME, DYN_WP_PLAYBACK_ONCE),
        playbackSpeedPercent = playbackSpeedPercent.coerceIn(50, 200),
        disabledPackIds = disabledPackIds.map { it.trim() }.filter { it.isNotEmpty() }.toSet(),
        disabledEntryIds = disabledEntryIds.map { it.trim() }.filter { it.isNotEmpty() }.toSet(),
        cloudMirror = cloudMirror.takeIf { it in VALID_DYN_WP_MIRRORS } ?: DYN_WP_MIRROR_GITHUB,
    )

    fun isPackImportEnabled(packId: String): Boolean = packId !in disabledPackIds

    fun isEntryImportEnabled(packId: String, entryId: String): Boolean =
        packId !in disabledPackIds && entryId !in disabledEntryIds

    fun effectiveLoop(): Boolean = playbackMode == DYN_WP_PLAYBACK_LOOP

    fun effectiveAllKeyFrame(entrySupportsAllKeyFrame: Boolean): Boolean =
        playbackMode == DYN_WP_PLAYBACK_ALL_KEYFRAME && entrySupportsAllKeyFrame
}

private fun decodeStringSet(raw: String?): Set<String> = raw.orEmpty().let { text ->
    runCatching {
        val arr = JSONArray(text)
        buildSet { repeat(arr.length()) { add(arr.getString(it)) } }
    }.getOrDefault(emptySet())
}

internal fun readDynamicWallpaperPortSettings(p: SharedPreferences): DynamicWallpaperPortSettings {
    return DynamicWallpaperPortSettings(
        enabled = p.getBoolean(KEY_DYN_WP_ENABLED, true),
        injectIntoThemeManager = p.getBoolean(KEY_DYN_WP_INJECT_THEME, true),
        stagedThemeRoot = p.getString(KEY_DYN_WP_STAGED_THEME_ROOT, "").orEmpty(),
        stagedCmfConfigPath = p.getString(KEY_DYN_WP_STAGED_CMF_CONFIG, "").orEmpty(),
        stagedMiRoot = p.getString(KEY_DYN_WP_STAGED_MI_ROOT, "").orEmpty(),
        playbackMode = p.getInt(KEY_DYN_WP_PLAYBACK_MODE, DYN_WP_PLAYBACK_ALL_KEYFRAME),
        playbackSpeedPercent = p.getInt(KEY_DYN_WP_PLAYBACK_SPEED, 100),
        fullScreenAodCompat = p.getBoolean(KEY_DYN_WP_FULLSCREEN_AOD_COMPAT, true),
        forceReverseTransition = p.getBoolean(KEY_DYN_WP_FORCE_REVERSE_TRANSITION, false),
        bypassVideoValidation = p.getBoolean(KEY_DYN_WP_BYPASS_VALIDATION, true),
        disabledPackIds = decodeStringSet(p.getString(KEY_DYN_WP_DISABLED_PACKS, "[]")),
        disabledEntryIds = decodeStringSet(p.getString(KEY_DYN_WP_DISABLED_ENTRIES, "[]")),
        cloudMirror = p.getString(KEY_DYN_WP_CLOUD_MIRROR, DYN_WP_MIRROR_GITHUB).orEmpty(),
        tendiesLiveRender = p.getBoolean(KEY_DYN_WP_TENDIES_LIVE_RENDER, false),
    ).normalized()
}

internal class DynamicWallpaperPortSettingsStore(context: Context) {
    private val local = context.getSharedPreferences(REMOTE_PREFERENCE_GROUP, Context.MODE_PRIVATE)
    var settings: DynamicWallpaperPortSettings = readDynamicWallpaperPortSettings(local)
        private set

    fun syncRemote(service: XposedService) {
        val remote = service.getRemotePreferences(REMOTE_PREFERENCE_GROUP)
        settings = if (local.contains(KEY_DYN_WP_ENABLED)) {
            readDynamicWallpaperPortSettings(local)
        } else if (remote.contains(KEY_DYN_WP_ENABLED)) {
            readDynamicWallpaperPortSettings(remote)
        } else {
            DynamicWallpaperPortSettings()
        }.normalized()
        write(local, settings)
        write(remote, settings)
    }

    fun update(
        service: XposedService?,
        transform: (DynamicWallpaperPortSettings) -> DynamicWallpaperPortSettings,
    ) {
        settings = transform(settings).normalized()
        write(local, settings)
        service?.getRemotePreferences(REMOTE_PREFERENCE_GROUP)?.let { write(it, settings) }
    }

    private fun write(p: SharedPreferences, v: DynamicWallpaperPortSettings) {
        p.edit()
            .putBoolean(KEY_DYN_WP_ENABLED, v.enabled)
            .putBoolean(KEY_DYN_WP_INJECT_THEME, v.injectIntoThemeManager)
            .putString(KEY_DYN_WP_STAGED_THEME_ROOT, v.stagedThemeRoot)
            .putString(KEY_DYN_WP_STAGED_CMF_CONFIG, v.stagedCmfConfigPath)
            .putString(KEY_DYN_WP_STAGED_MI_ROOT, v.stagedMiRoot)
            .putInt(KEY_DYN_WP_PLAYBACK_MODE, v.playbackMode)
            .putInt(KEY_DYN_WP_PLAYBACK_SPEED, v.playbackSpeedPercent)
            .putBoolean(KEY_DYN_WP_FULLSCREEN_AOD_COMPAT, v.fullScreenAodCompat)
            .putBoolean(KEY_DYN_WP_FORCE_REVERSE_TRANSITION, v.forceReverseTransition)
            .putBoolean(KEY_DYN_WP_BYPASS_VALIDATION, v.bypassVideoValidation)
            .putString(KEY_DYN_WP_DISABLED_PACKS, JSONArray(v.disabledPackIds.sorted()).toString())
            .putString(KEY_DYN_WP_DISABLED_ENTRIES, JSONArray(v.disabledEntryIds.sorted()).toString())
            .putString(KEY_DYN_WP_CLOUD_MIRROR, v.cloudMirror)
            .putBoolean(KEY_DYN_WP_TENDIES_LIVE_RENDER, v.tendiesLiveRender)
            .apply()
    }
}

internal fun completeDynamicWallpaperPortPreset(values: JSONObject) {
    fun ensureBool(key: String, default: Boolean) {
        if (!values.has(key)) {
            values.put(key, JSONObject().put("type", "boolean").put("value", default))
        }
    }
    fun ensureInt(key: String, default: Int) {
        if (!values.has(key)) {
            values.put(key, JSONObject().put("type", "int").put("value", default))
        }
    }
    fun ensureString(key: String, default: String) {
        if (!values.has(key)) {
            values.put(key, JSONObject().put("type", "string").put("value", default))
        }
    }
    ensureBool(KEY_DYN_WP_ENABLED, true)
    ensureBool(KEY_DYN_WP_INJECT_THEME, true)
    ensureInt(KEY_DYN_WP_PLAYBACK_MODE, DYN_WP_PLAYBACK_ALL_KEYFRAME)
    ensureInt(KEY_DYN_WP_PLAYBACK_SPEED, 100)
    ensureBool(KEY_DYN_WP_FULLSCREEN_AOD_COMPAT, true)
    ensureBool(KEY_DYN_WP_FORCE_REVERSE_TRANSITION, false)
    ensureBool(KEY_DYN_WP_BYPASS_VALIDATION, true)
    ensureString(KEY_DYN_WP_DISABLED_PACKS, "[]")
    ensureString(KEY_DYN_WP_DISABLED_ENTRIES, "[]")
    ensureString(KEY_DYN_WP_CLOUD_MIRROR, DYN_WP_MIRROR_GITHUB)
    ensureBool(KEY_DYN_WP_TENDIES_LIVE_RENDER, false)
}
