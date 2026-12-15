// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 btm_m
package btm.m.os4.systemuihook.newnotificationcenter

import android.content.Context
import android.content.SharedPreferences
import btm.m.os4.systemuihook.REMOTE_PREFERENCE_GROUP
import io.github.libxposed.service.XposedService
import org.json.JSONObject

const val KEY_IMMERSIVE_NOTIFICATION_BLUR_INTENSITY = "immersive_notification_blur_intensity"
const val KEY_IMMERSIVE_NOTIFICATION_WALLPAPER_DIM = "immersive_notification_wallpaper_dim"
const val KEY_IMMERSIVE_NOTIFICATION_SETTLE_SPEED = "immersive_notification_settle_speed"
const val KEY_IMMERSIVE_NOTIFICATION_LOW_POWER_MODE = "immersive_notification_low_power_mode"

/**
 * Dedicated settings for Immersive Notification Center motion, blur intensity,
 * wallpaper scrim, and low-power smooth rendering mode.
 * Stored outside HookSettings.kt per repository rules.
 */
data class ImmersiveNotificationMotionSettings(
    /** 0..100 (%): scales the pull-down RenderEffect blur radius. 0 = ultra-crisp / lowest GPU load. */
    val blurIntensity: Int = 100,
    /** 0..60 (%): darkens the wallpaper backdrop for higher notification text legibility. */
    val wallpaperDim: Int = 0,
    /** 50..150 (%): scales the release settle animation duration (lower = snappier). */
    val settleSpeed: Int = 100,
    /** Disables extra multi-layer pull-down RenderEffect passes and AGSL lens shader for minimal power & locked FPS. */
    val lowPowerMode: Boolean = false,
) {
    fun normalized() = copy(
        blurIntensity = blurIntensity.coerceIn(0, 100),
        wallpaperDim = wallpaperDim.coerceIn(0, 60),
        settleSpeed = settleSpeed.coerceIn(50, 150),
    )
}

fun readImmersiveNotificationMotionSettings(preferences: SharedPreferences) =
    ImmersiveNotificationMotionSettings(
        blurIntensity = preferences.getInt(KEY_IMMERSIVE_NOTIFICATION_BLUR_INTENSITY, 100),
        wallpaperDim = preferences.getInt(KEY_IMMERSIVE_NOTIFICATION_WALLPAPER_DIM, 0),
        settleSpeed = preferences.getInt(KEY_IMMERSIVE_NOTIFICATION_SETTLE_SPEED, 100),
        lowPowerMode = preferences.getBoolean(KEY_IMMERSIVE_NOTIFICATION_LOW_POWER_MODE, false),
    ).normalized()

internal fun completeImmersiveNotificationMotionPreset(values: JSONObject) {
    if (!values.has(KEY_IMMERSIVE_NOTIFICATION_BLUR_INTENSITY)) {
        values.put(
            KEY_IMMERSIVE_NOTIFICATION_BLUR_INTENSITY,
            JSONObject().put("type", "int").put("value", 100),
        )
    }
    if (!values.has(KEY_IMMERSIVE_NOTIFICATION_WALLPAPER_DIM)) {
        values.put(
            KEY_IMMERSIVE_NOTIFICATION_WALLPAPER_DIM,
            JSONObject().put("type", "int").put("value", 0),
        )
    }
    if (!values.has(KEY_IMMERSIVE_NOTIFICATION_SETTLE_SPEED)) {
        values.put(
            KEY_IMMERSIVE_NOTIFICATION_SETTLE_SPEED,
            JSONObject().put("type", "int").put("value", 100),
        )
    }
    if (!values.has(KEY_IMMERSIVE_NOTIFICATION_LOW_POWER_MODE)) {
        values.put(
            KEY_IMMERSIVE_NOTIFICATION_LOW_POWER_MODE,
            JSONObject().put("type", "boolean").put("value", false),
        )
    }
}

class ImmersiveNotificationMotionSettingsStore(context: Context) {
    private val local = context.getSharedPreferences(REMOTE_PREFERENCE_GROUP, Context.MODE_PRIVATE)
    var settings: ImmersiveNotificationMotionSettings = readImmersiveNotificationMotionSettings(local)
        private set

    fun syncRemote(service: XposedService) {
        settings = readImmersiveNotificationMotionSettings(local)
        write(service.getRemotePreferences(REMOTE_PREFERENCE_GROUP), settings)
    }

    fun update(
        service: XposedService?,
        transform: (ImmersiveNotificationMotionSettings) -> ImmersiveNotificationMotionSettings,
    ) {
        settings = transform(settings).normalized()
        write(local, settings)
        service?.getRemotePreferences(REMOTE_PREFERENCE_GROUP)?.let { write(it, settings) }
    }

    private fun write(preferences: SharedPreferences, value: ImmersiveNotificationMotionSettings) {
        val v = value.normalized()
        preferences.edit()
            .putInt(KEY_IMMERSIVE_NOTIFICATION_BLUR_INTENSITY, v.blurIntensity)
            .putInt(KEY_IMMERSIVE_NOTIFICATION_WALLPAPER_DIM, v.wallpaperDim)
            .putInt(KEY_IMMERSIVE_NOTIFICATION_SETTLE_SPEED, v.settleSpeed)
            .putBoolean(KEY_IMMERSIVE_NOTIFICATION_LOW_POWER_MODE, v.lowPowerMode)
            .apply()
    }
}
