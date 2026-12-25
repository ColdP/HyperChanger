// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 btm_m
package btm.m.os4.systemuihook

import android.content.Context
import android.content.SharedPreferences
import io.github.libxposed.service.XposedService
import org.json.JSONObject

internal const val KEY_LOCKSCREEN_CLOCK_AVOIDANCE_ENABLED = "lockscreen_clock_avoidance_enabled"
internal const val KEY_LOCKSCREEN_CLOCK_CUSTOM_FONT_ID = "lockscreen_clock_custom_font_id"
internal const val KEY_LOCKSCREEN_CLOCK_CUSTOM_FONT_VERSION = "lockscreen_clock_custom_font_version"

internal data class LockscreenClockCustomSettings(
    val avoidanceEnabled: Boolean = false,
    val activeFontId: String = "",
    val fontVersion: Long = 0L,
)

internal fun readLockscreenClockCustomSettings(p: SharedPreferences): LockscreenClockCustomSettings {
    val rawId = p.getString(KEY_LOCKSCREEN_CLOCK_CUSTOM_FONT_ID, "").orEmpty().trim()
    val validId = rawId.takeIf { it.matches(Regex("[a-f0-9]{64}")) }.orEmpty()
    return LockscreenClockCustomSettings(
        avoidanceEnabled = p.getBoolean(KEY_LOCKSCREEN_CLOCK_AVOIDANCE_ENABLED, false),
        activeFontId = validId,
        fontVersion = p.getLong(KEY_LOCKSCREEN_CLOCK_CUSTOM_FONT_VERSION, 0L).coerceAtLeast(0L),
    )
}

internal fun completeLockscreenClockCustomPreset(values: JSONObject) {
    if (!values.has(KEY_LOCKSCREEN_CLOCK_AVOIDANCE_ENABLED)) {
        values.put(
            KEY_LOCKSCREEN_CLOCK_AVOIDANCE_ENABLED,
            JSONObject().put("type", "boolean").put("value", false),
        )
    }
    if (!values.has(KEY_LOCKSCREEN_CLOCK_CUSTOM_FONT_ID)) {
        values.put(
            KEY_LOCKSCREEN_CLOCK_CUSTOM_FONT_ID,
            JSONObject().put("type", "string").put("value", ""),
        )
    }
    if (!values.has(KEY_LOCKSCREEN_CLOCK_CUSTOM_FONT_VERSION)) {
        values.put(
            KEY_LOCKSCREEN_CLOCK_CUSTOM_FONT_VERSION,
            JSONObject().put("type", "long").put("value", 0L),
        )
    }
}

internal class LockscreenClockCustomSettingsStore(private val context: Context) {
    private val local = context.getSharedPreferences(REMOTE_PREFERENCE_GROUP, Context.MODE_PRIVATE)
    var settings: LockscreenClockCustomSettings = readLockscreenClockCustomSettings(local)
        private set

    fun reload() {
        settings = readLockscreenClockCustomSettings(local)
    }

    fun syncRemote(service: XposedService) {
        val remote = service.getRemotePreferences(REMOTE_PREFERENCE_GROUP)
        val hasLocal = local.contains(KEY_LOCKSCREEN_CLOCK_AVOIDANCE_ENABLED) ||
            local.contains(KEY_LOCKSCREEN_CLOCK_CUSTOM_FONT_ID)
        settings = if (hasLocal) {
            readLockscreenClockCustomSettings(local)
        } else {
            readLockscreenClockCustomSettings(remote)
        }
        write(local, settings)
        write(remote, settings)
        LockscreenClockFontRemote.publish(context, service)
    }

    fun update(
        service: XposedService?,
        transform: (LockscreenClockCustomSettings) -> LockscreenClockCustomSettings,
    ) {
        val updated = transform(settings).normalized()
        settings = updated
        write(local, updated)
        service?.getRemotePreferences(REMOTE_PREFERENCE_GROUP)?.let { write(it, updated) }
    }

    private fun write(p: SharedPreferences, value: LockscreenClockCustomSettings) {
        p.edit()
            .putBoolean(KEY_LOCKSCREEN_CLOCK_AVOIDANCE_ENABLED, value.avoidanceEnabled)
            .putString(KEY_LOCKSCREEN_CLOCK_CUSTOM_FONT_ID, value.activeFontId)
            .putLong(KEY_LOCKSCREEN_CLOCK_CUSTOM_FONT_VERSION, value.fontVersion)
            .apply()
    }
}

private fun LockscreenClockCustomSettings.normalized(): LockscreenClockCustomSettings = copy(
    activeFontId = activeFontId.trim().takeIf { it.matches(Regex("[a-f0-9]{64}")) }.orEmpty(),
    fontVersion = fontVersion.coerceAtLeast(0L),
)

internal fun isClockAvoidanceModuleEnabled(preferences: SharedPreferences?): Boolean =
    preferences?.getBoolean(KEY_LOCKSCREEN_CLOCK_AVOIDANCE_ENABLED, false) == true
