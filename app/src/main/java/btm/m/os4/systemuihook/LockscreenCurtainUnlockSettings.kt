// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 btm_m
package btm.m.os4.systemuihook

import android.content.Context
import android.content.SharedPreferences
import io.github.libxposed.service.XposedService
import org.json.JSONObject
import kotlin.math.roundToInt

internal const val KEY_LOCKSCREEN_CURTAIN_UNLOCK_ENABLED = "lockscreen_curtain_unlock_enabled"
internal const val KEY_LOCKSCREEN_CURTAIN_UNLOCK_DURATION_MS = "lockscreen_curtain_unlock_duration_ms"
internal const val KEY_LOCKSCREEN_CURTAIN_UNLOCK_EASING = "lockscreen_curtain_unlock_easing"
internal const val KEY_LOCKSCREEN_CURTAIN_UNLOCK_LIFT_RATIO = "lockscreen_curtain_unlock_lift_ratio"
internal const val KEY_LOCKSCREEN_CURTAIN_UNLOCK_DRAG_CURVE = "lockscreen_curtain_unlock_drag_curve"
internal const val KEY_LOCKSCREEN_CURTAIN_UNLOCK_VELOCITY_BOOST = "lockscreen_curtain_unlock_velocity_boost"
internal const val KEY_LOCKSCREEN_CURTAIN_UNLOCK_RETURN_SPEED = "lockscreen_curtain_unlock_return_speed"
internal const val KEY_LOCKSCREEN_CURTAIN_UNLOCK_FADE_SPEED = "lockscreen_curtain_unlock_fade_speed"
internal const val KEY_LOCKSCREEN_CURTAIN_UNLOCK_MATERIAL = "lockscreen_curtain_unlock_material"
internal const val KEY_LOCKSCREEN_CURTAIN_UNLOCK_BLUR_RADIUS = "lockscreen_curtain_unlock_blur_radius"
internal const val KEY_LOCKSCREEN_CURTAIN_UNLOCK_GLASS_BLUR_RADIUS = "lockscreen_curtain_unlock_glass_blur_radius"
internal const val KEY_LOCKSCREEN_CURTAIN_UNLOCK_TINT_TONE = "lockscreen_curtain_unlock_tint_tone"
internal const val KEY_LOCKSCREEN_CURTAIN_UNLOCK_TINT_ALPHA = "lockscreen_curtain_unlock_tint_alpha"
internal const val KEY_LOCKSCREEN_CURTAIN_UNLOCK_CORNER_SCALE = "lockscreen_curtain_unlock_corner_scale"
internal const val KEY_LOCKSCREEN_CURTAIN_UNLOCK_WALLPAPER_DIM = "lockscreen_curtain_unlock_wallpaper_dim"
internal const val KEY_LOCKSCREEN_CURTAIN_UNLOCK_DIM_FADE_START = "lockscreen_curtain_unlock_dim_fade_start"
internal const val KEY_LOCKSCREEN_CURTAIN_UNLOCK_SURFACE_CURVE = "lockscreen_curtain_unlock_surface_curve"
internal const val KEY_LOCKSCREEN_CURTAIN_UNLOCK_DEPTH_FADE = "lockscreen_curtain_unlock_depth_fade"
internal const val KEY_LOCKSCREEN_CURTAIN_UNLOCK_SYNC_NOTIFS = "lockscreen_curtain_unlock_sync_notifs"
internal const val KEY_LOCKSCREEN_CURTAIN_UNLOCK_HOLD_CLOCK = "lockscreen_curtain_unlock_hold_clock"
internal const val KEY_LOCKSCREEN_CURTAIN_UNLOCK_EARLY_SOUND = "lockscreen_curtain_unlock_early_sound"

internal const val LOCKSCREEN_CURTAIN_MATERIAL_BLUR = 0
internal const val LOCKSCREEN_CURTAIN_MATERIAL_GLASS = 1
internal const val LOCKSCREEN_CURTAIN_MATERIAL_VEIL = 2

internal const val LOCKSCREEN_CURTAIN_TINT_AUTO = 0
internal const val LOCKSCREEN_CURTAIN_TINT_DARK = 1
internal const val LOCKSCREEN_CURTAIN_TINT_LIGHT = 2

internal const val LOCKSCREEN_CURTAIN_SURFACE_LINEAR = 0
internal const val LOCKSCREEN_CURTAIN_SURFACE_SMOOTH = 1
internal const val LOCKSCREEN_CURTAIN_SURFACE_DELAYED = 2

internal const val LOCKSCREEN_CURTAIN_DURATION_MIN_MS = 250
internal const val LOCKSCREEN_CURTAIN_DURATION_MAX_MS = 1600
internal const val LOCKSCREEN_CURTAIN_DURATION_DEFAULT_MS = 800

internal const val LOCKSCREEN_CURTAIN_EASING_MIN = 1.2f
internal const val LOCKSCREEN_CURTAIN_EASING_MAX = 6.0f
internal const val LOCKSCREEN_CURTAIN_EASING_DEFAULT = 3.0f

internal const val LOCKSCREEN_CURTAIN_LIFT_RATIO_MIN = 0.2f
internal const val LOCKSCREEN_CURTAIN_LIFT_RATIO_MAX = 1.0f
internal const val LOCKSCREEN_CURTAIN_LIFT_RATIO_DEFAULT = 0.62f

internal const val LOCKSCREEN_CURTAIN_DRAG_CURVE_MIN = 0
internal const val LOCKSCREEN_CURTAIN_DRAG_CURVE_MAX = 100
internal const val LOCKSCREEN_CURTAIN_DRAG_CURVE_DEFAULT = 85

internal const val LOCKSCREEN_CURTAIN_VELOCITY_BOOST_MIN = 0.5f
internal const val LOCKSCREEN_CURTAIN_VELOCITY_BOOST_MAX = 2.0f
internal const val LOCKSCREEN_CURTAIN_VELOCITY_BOOST_DEFAULT = 1.35f

internal const val LOCKSCREEN_CURTAIN_RETURN_SPEED_MIN = 0.5f
internal const val LOCKSCREEN_CURTAIN_RETURN_SPEED_MAX = 2.0f
internal const val LOCKSCREEN_CURTAIN_RETURN_SPEED_DEFAULT = 1.0f

internal const val LOCKSCREEN_CURTAIN_FADE_SPEED_MIN = 0.4f
internal const val LOCKSCREEN_CURTAIN_FADE_SPEED_MAX = 3.0f
internal const val LOCKSCREEN_CURTAIN_FADE_SPEED_DEFAULT = 1.0f

internal const val LOCKSCREEN_CURTAIN_BLUR_RADIUS_MIN = 0
internal const val LOCKSCREEN_CURTAIN_BLUR_RADIUS_MAX = 400
internal const val LOCKSCREEN_CURTAIN_BLUR_RADIUS_DEFAULT = 200

internal const val LOCKSCREEN_CURTAIN_GLASS_BLUR_MIN = 0
internal const val LOCKSCREEN_CURTAIN_GLASS_BLUR_MAX = 80
internal const val LOCKSCREEN_CURTAIN_GLASS_BLUR_DEFAULT = 40

internal const val LOCKSCREEN_CURTAIN_TINT_ALPHA_MIN = 0
internal const val LOCKSCREEN_CURTAIN_TINT_ALPHA_MAX = 85
internal const val LOCKSCREEN_CURTAIN_TINT_ALPHA_DEFAULT = 0

internal const val LOCKSCREEN_CURTAIN_CORNER_SCALE_MIN = 0
internal const val LOCKSCREEN_CURTAIN_CORNER_SCALE_MAX = 150
internal const val LOCKSCREEN_CURTAIN_CORNER_SCALE_DEFAULT = 100

internal const val LOCKSCREEN_CURTAIN_WALLPAPER_DIM_MIN = 0.0f
internal const val LOCKSCREEN_CURTAIN_WALLPAPER_DIM_MAX = 1.0f
internal const val LOCKSCREEN_CURTAIN_WALLPAPER_DIM_DEFAULT = 0.3f

internal const val LOCKSCREEN_CURTAIN_DIM_FADE_START_MIN = 10
internal const val LOCKSCREEN_CURTAIN_DIM_FADE_START_MAX = 85
internal const val LOCKSCREEN_CURTAIN_DIM_FADE_START_DEFAULT = 55

internal const val LOCKSCREEN_CURTAIN_DEPTH_FADE_MIN = 10
internal const val LOCKSCREEN_CURTAIN_DEPTH_FADE_MAX = 60
internal const val LOCKSCREEN_CURTAIN_DEPTH_FADE_DEFAULT = 25

internal val LOCKSCREEN_CURTAIN_UNLOCK_KEYS = setOf(
    KEY_LOCKSCREEN_CURTAIN_UNLOCK_ENABLED,
    KEY_LOCKSCREEN_CURTAIN_UNLOCK_DURATION_MS,
    KEY_LOCKSCREEN_CURTAIN_UNLOCK_EASING,
    KEY_LOCKSCREEN_CURTAIN_UNLOCK_LIFT_RATIO,
    KEY_LOCKSCREEN_CURTAIN_UNLOCK_DRAG_CURVE,
    KEY_LOCKSCREEN_CURTAIN_UNLOCK_VELOCITY_BOOST,
    KEY_LOCKSCREEN_CURTAIN_UNLOCK_RETURN_SPEED,
    KEY_LOCKSCREEN_CURTAIN_UNLOCK_FADE_SPEED,
    KEY_LOCKSCREEN_CURTAIN_UNLOCK_MATERIAL,
    KEY_LOCKSCREEN_CURTAIN_UNLOCK_BLUR_RADIUS,
    KEY_LOCKSCREEN_CURTAIN_UNLOCK_GLASS_BLUR_RADIUS,
    KEY_LOCKSCREEN_CURTAIN_UNLOCK_TINT_TONE,
    KEY_LOCKSCREEN_CURTAIN_UNLOCK_TINT_ALPHA,
    KEY_LOCKSCREEN_CURTAIN_UNLOCK_CORNER_SCALE,
    KEY_LOCKSCREEN_CURTAIN_UNLOCK_WALLPAPER_DIM,
    KEY_LOCKSCREEN_CURTAIN_UNLOCK_DIM_FADE_START,
    KEY_LOCKSCREEN_CURTAIN_UNLOCK_SURFACE_CURVE,
    KEY_LOCKSCREEN_CURTAIN_UNLOCK_DEPTH_FADE,
    KEY_LOCKSCREEN_CURTAIN_UNLOCK_SYNC_NOTIFS,
    KEY_LOCKSCREEN_CURTAIN_UNLOCK_HOLD_CLOCK,
    KEY_LOCKSCREEN_CURTAIN_UNLOCK_EARLY_SOUND,
)

data class LockscreenCurtainUnlockSettings(
    val enabled: Boolean = false,
    val durationMs: Int = LOCKSCREEN_CURTAIN_DURATION_DEFAULT_MS,
    val easingStrength: Float = LOCKSCREEN_CURTAIN_EASING_DEFAULT,
    val liftRatio: Float = LOCKSCREEN_CURTAIN_LIFT_RATIO_DEFAULT,
    val dragCurvePercent: Int = LOCKSCREEN_CURTAIN_DRAG_CURVE_DEFAULT,
    val velocityBoost: Float = LOCKSCREEN_CURTAIN_VELOCITY_BOOST_DEFAULT,
    val returnSpeed: Float = LOCKSCREEN_CURTAIN_RETURN_SPEED_DEFAULT,
    val fadeSpeed: Float = LOCKSCREEN_CURTAIN_FADE_SPEED_DEFAULT,
    val materialMode: Int = LOCKSCREEN_CURTAIN_MATERIAL_GLASS,
    val blurRadius: Int = LOCKSCREEN_CURTAIN_BLUR_RADIUS_DEFAULT,
    val glassBlurRadius: Int = LOCKSCREEN_CURTAIN_GLASS_BLUR_DEFAULT,
    val tintTone: Int = LOCKSCREEN_CURTAIN_TINT_AUTO,
    val tintAlphaPercent: Int = LOCKSCREEN_CURTAIN_TINT_ALPHA_DEFAULT,
    val cornerScalePercent: Int = LOCKSCREEN_CURTAIN_CORNER_SCALE_DEFAULT,
    val wallpaperDim: Float = LOCKSCREEN_CURTAIN_WALLPAPER_DIM_DEFAULT,
    val dimFadeStartPercent: Int = LOCKSCREEN_CURTAIN_DIM_FADE_START_DEFAULT,
    val surfaceRevealCurve: Int = LOCKSCREEN_CURTAIN_SURFACE_LINEAR,
    val depthFadePercent: Int = LOCKSCREEN_CURTAIN_DEPTH_FADE_DEFAULT,
    val syncNotificationsLift: Boolean = true,
    val holdClockPose: Boolean = true,
    val earlyUnlockSound: Boolean = true,
) {
    fun normalized(): LockscreenCurtainUnlockSettings = copy(
        durationMs = durationMs.coerceIn(LOCKSCREEN_CURTAIN_DURATION_MIN_MS, LOCKSCREEN_CURTAIN_DURATION_MAX_MS),
        easingStrength = roundTwoDecimals(
            easingStrength.coerceIn(LOCKSCREEN_CURTAIN_EASING_MIN, LOCKSCREEN_CURTAIN_EASING_MAX),
        ),
        liftRatio = roundTwoDecimals(
            liftRatio.coerceIn(LOCKSCREEN_CURTAIN_LIFT_RATIO_MIN, LOCKSCREEN_CURTAIN_LIFT_RATIO_MAX),
        ),
        dragCurvePercent = dragCurvePercent.coerceIn(
            LOCKSCREEN_CURTAIN_DRAG_CURVE_MIN,
            LOCKSCREEN_CURTAIN_DRAG_CURVE_MAX,
        ),
        velocityBoost = roundTwoDecimals(
            velocityBoost.coerceIn(LOCKSCREEN_CURTAIN_VELOCITY_BOOST_MIN, LOCKSCREEN_CURTAIN_VELOCITY_BOOST_MAX),
        ),
        returnSpeed = roundTwoDecimals(
            returnSpeed.coerceIn(LOCKSCREEN_CURTAIN_RETURN_SPEED_MIN, LOCKSCREEN_CURTAIN_RETURN_SPEED_MAX),
        ),
        fadeSpeed = roundTwoDecimals(
            fadeSpeed.coerceIn(LOCKSCREEN_CURTAIN_FADE_SPEED_MIN, LOCKSCREEN_CURTAIN_FADE_SPEED_MAX),
        ),
        materialMode = materialMode.coerceIn(LOCKSCREEN_CURTAIN_MATERIAL_BLUR, LOCKSCREEN_CURTAIN_MATERIAL_VEIL),
        blurRadius = blurRadius.coerceIn(LOCKSCREEN_CURTAIN_BLUR_RADIUS_MIN, LOCKSCREEN_CURTAIN_BLUR_RADIUS_MAX),
        glassBlurRadius = glassBlurRadius.coerceIn(LOCKSCREEN_CURTAIN_GLASS_BLUR_MIN, LOCKSCREEN_CURTAIN_GLASS_BLUR_MAX),
        tintTone = tintTone.coerceIn(LOCKSCREEN_CURTAIN_TINT_AUTO, LOCKSCREEN_CURTAIN_TINT_LIGHT),
        tintAlphaPercent = tintAlphaPercent.coerceIn(
            LOCKSCREEN_CURTAIN_TINT_ALPHA_MIN,
            LOCKSCREEN_CURTAIN_TINT_ALPHA_MAX,
        ),
        cornerScalePercent = cornerScalePercent.coerceIn(
            LOCKSCREEN_CURTAIN_CORNER_SCALE_MIN,
            LOCKSCREEN_CURTAIN_CORNER_SCALE_MAX,
        ),
        wallpaperDim = roundTwoDecimals(
            wallpaperDim.coerceIn(LOCKSCREEN_CURTAIN_WALLPAPER_DIM_MIN, LOCKSCREEN_CURTAIN_WALLPAPER_DIM_MAX),
        ),
        dimFadeStartPercent = dimFadeStartPercent.coerceIn(
            LOCKSCREEN_CURTAIN_DIM_FADE_START_MIN,
            LOCKSCREEN_CURTAIN_DIM_FADE_START_MAX,
        ),
        surfaceRevealCurve = surfaceRevealCurve.coerceIn(
            LOCKSCREEN_CURTAIN_SURFACE_LINEAR,
            LOCKSCREEN_CURTAIN_SURFACE_DELAYED,
        ),
        depthFadePercent = depthFadePercent.coerceIn(
            LOCKSCREEN_CURTAIN_DEPTH_FADE_MIN,
            LOCKSCREEN_CURTAIN_DEPTH_FADE_MAX,
        ),
    )

    fun resetParameters(): LockscreenCurtainUnlockSettings = LockscreenCurtainUnlockSettings(enabled = enabled)

    private fun roundTwoDecimals(value: Float): Float =
        if (value.isFinite()) (value * 100f).roundToInt() / 100f else 0f
}

internal fun readLockscreenCurtainUnlockSettings(preferences: SharedPreferences): LockscreenCurtainUnlockSettings =
    LockscreenCurtainUnlockSettings(
        enabled = preferences.getBoolean(KEY_LOCKSCREEN_CURTAIN_UNLOCK_ENABLED, false),
        durationMs = preferences.getInt(
            KEY_LOCKSCREEN_CURTAIN_UNLOCK_DURATION_MS,
            LOCKSCREEN_CURTAIN_DURATION_DEFAULT_MS,
        ),
        easingStrength = preferences.getFloat(
            KEY_LOCKSCREEN_CURTAIN_UNLOCK_EASING,
            LOCKSCREEN_CURTAIN_EASING_DEFAULT,
        ),
        liftRatio = preferences.getFloat(
            KEY_LOCKSCREEN_CURTAIN_UNLOCK_LIFT_RATIO,
            LOCKSCREEN_CURTAIN_LIFT_RATIO_DEFAULT,
        ),
        dragCurvePercent = preferences.getInt(
            KEY_LOCKSCREEN_CURTAIN_UNLOCK_DRAG_CURVE,
            LOCKSCREEN_CURTAIN_DRAG_CURVE_DEFAULT,
        ),
        velocityBoost = preferences.getFloat(
            KEY_LOCKSCREEN_CURTAIN_UNLOCK_VELOCITY_BOOST,
            LOCKSCREEN_CURTAIN_VELOCITY_BOOST_DEFAULT,
        ),
        returnSpeed = preferences.getFloat(
            KEY_LOCKSCREEN_CURTAIN_UNLOCK_RETURN_SPEED,
            LOCKSCREEN_CURTAIN_RETURN_SPEED_DEFAULT,
        ),
        fadeSpeed = preferences.getFloat(
            KEY_LOCKSCREEN_CURTAIN_UNLOCK_FADE_SPEED,
            LOCKSCREEN_CURTAIN_FADE_SPEED_DEFAULT,
        ),
        materialMode = preferences.getInt(
            KEY_LOCKSCREEN_CURTAIN_UNLOCK_MATERIAL,
            LOCKSCREEN_CURTAIN_MATERIAL_GLASS,
        ),
        blurRadius = preferences.getInt(
            KEY_LOCKSCREEN_CURTAIN_UNLOCK_BLUR_RADIUS,
            LOCKSCREEN_CURTAIN_BLUR_RADIUS_DEFAULT,
        ),
        glassBlurRadius = preferences.getInt(
            KEY_LOCKSCREEN_CURTAIN_UNLOCK_GLASS_BLUR_RADIUS,
            LOCKSCREEN_CURTAIN_GLASS_BLUR_DEFAULT,
        ),
        tintTone = preferences.getInt(
            KEY_LOCKSCREEN_CURTAIN_UNLOCK_TINT_TONE,
            LOCKSCREEN_CURTAIN_TINT_AUTO,
        ),
        tintAlphaPercent = preferences.getInt(
            KEY_LOCKSCREEN_CURTAIN_UNLOCK_TINT_ALPHA,
            LOCKSCREEN_CURTAIN_TINT_ALPHA_DEFAULT,
        ),
        cornerScalePercent = preferences.getInt(
            KEY_LOCKSCREEN_CURTAIN_UNLOCK_CORNER_SCALE,
            LOCKSCREEN_CURTAIN_CORNER_SCALE_DEFAULT,
        ),
        wallpaperDim = preferences.getFloat(
            KEY_LOCKSCREEN_CURTAIN_UNLOCK_WALLPAPER_DIM,
            LOCKSCREEN_CURTAIN_WALLPAPER_DIM_DEFAULT,
        ),
        dimFadeStartPercent = preferences.getInt(
            KEY_LOCKSCREEN_CURTAIN_UNLOCK_DIM_FADE_START,
            LOCKSCREEN_CURTAIN_DIM_FADE_START_DEFAULT,
        ),
        surfaceRevealCurve = preferences.getInt(
            KEY_LOCKSCREEN_CURTAIN_UNLOCK_SURFACE_CURVE,
            LOCKSCREEN_CURTAIN_SURFACE_LINEAR,
        ),
        depthFadePercent = preferences.getInt(
            KEY_LOCKSCREEN_CURTAIN_UNLOCK_DEPTH_FADE,
            LOCKSCREEN_CURTAIN_DEPTH_FADE_DEFAULT,
        ),
        syncNotificationsLift = preferences.getBoolean(KEY_LOCKSCREEN_CURTAIN_UNLOCK_SYNC_NOTIFS, true),
        holdClockPose = preferences.getBoolean(KEY_LOCKSCREEN_CURTAIN_UNLOCK_HOLD_CLOCK, true),
        earlyUnlockSound = preferences.getBoolean(KEY_LOCKSCREEN_CURTAIN_UNLOCK_EARLY_SOUND, true),
    ).normalized()

/** Keep exported and imported presets complete even when settings remain at defaults. */
internal fun completeLockscreenCurtainUnlockPreset(values: JSONObject) {
    fun ensureBool(key: String, default: Boolean) {
        if (!values.has(key)) values.put(key, JSONObject().put("type", "boolean").put("value", default))
    }
    fun ensureInt(key: String, default: Int) {
        if (!values.has(key)) values.put(key, JSONObject().put("type", "int").put("value", default))
    }
    fun ensureFloat(key: String, default: Float) {
        if (!values.has(key)) values.put(key, JSONObject().put("type", "float").put("value", default.toDouble()))
    }

    ensureBool(KEY_LOCKSCREEN_CURTAIN_UNLOCK_ENABLED, false)
    ensureInt(KEY_LOCKSCREEN_CURTAIN_UNLOCK_DURATION_MS, LOCKSCREEN_CURTAIN_DURATION_DEFAULT_MS)
    ensureFloat(KEY_LOCKSCREEN_CURTAIN_UNLOCK_EASING, LOCKSCREEN_CURTAIN_EASING_DEFAULT)
    ensureFloat(KEY_LOCKSCREEN_CURTAIN_UNLOCK_LIFT_RATIO, LOCKSCREEN_CURTAIN_LIFT_RATIO_DEFAULT)
    ensureInt(KEY_LOCKSCREEN_CURTAIN_UNLOCK_DRAG_CURVE, LOCKSCREEN_CURTAIN_DRAG_CURVE_DEFAULT)
    ensureFloat(KEY_LOCKSCREEN_CURTAIN_UNLOCK_VELOCITY_BOOST, LOCKSCREEN_CURTAIN_VELOCITY_BOOST_DEFAULT)
    ensureFloat(KEY_LOCKSCREEN_CURTAIN_UNLOCK_RETURN_SPEED, LOCKSCREEN_CURTAIN_RETURN_SPEED_DEFAULT)
    ensureFloat(KEY_LOCKSCREEN_CURTAIN_UNLOCK_FADE_SPEED, LOCKSCREEN_CURTAIN_FADE_SPEED_DEFAULT)
    ensureInt(KEY_LOCKSCREEN_CURTAIN_UNLOCK_MATERIAL, LOCKSCREEN_CURTAIN_MATERIAL_GLASS)
    ensureInt(KEY_LOCKSCREEN_CURTAIN_UNLOCK_BLUR_RADIUS, LOCKSCREEN_CURTAIN_BLUR_RADIUS_DEFAULT)
    ensureInt(KEY_LOCKSCREEN_CURTAIN_UNLOCK_GLASS_BLUR_RADIUS, LOCKSCREEN_CURTAIN_GLASS_BLUR_DEFAULT)
    ensureInt(KEY_LOCKSCREEN_CURTAIN_UNLOCK_TINT_TONE, LOCKSCREEN_CURTAIN_TINT_AUTO)
    ensureInt(KEY_LOCKSCREEN_CURTAIN_UNLOCK_TINT_ALPHA, LOCKSCREEN_CURTAIN_TINT_ALPHA_DEFAULT)
    ensureInt(KEY_LOCKSCREEN_CURTAIN_UNLOCK_CORNER_SCALE, LOCKSCREEN_CURTAIN_CORNER_SCALE_DEFAULT)
    ensureFloat(KEY_LOCKSCREEN_CURTAIN_UNLOCK_WALLPAPER_DIM, LOCKSCREEN_CURTAIN_WALLPAPER_DIM_DEFAULT)
    ensureInt(KEY_LOCKSCREEN_CURTAIN_UNLOCK_DIM_FADE_START, LOCKSCREEN_CURTAIN_DIM_FADE_START_DEFAULT)
    ensureInt(KEY_LOCKSCREEN_CURTAIN_UNLOCK_SURFACE_CURVE, LOCKSCREEN_CURTAIN_SURFACE_LINEAR)
    ensureInt(KEY_LOCKSCREEN_CURTAIN_UNLOCK_DEPTH_FADE, LOCKSCREEN_CURTAIN_DEPTH_FADE_DEFAULT)
    ensureBool(KEY_LOCKSCREEN_CURTAIN_UNLOCK_SYNC_NOTIFS, true)
    ensureBool(KEY_LOCKSCREEN_CURTAIN_UNLOCK_HOLD_CLOCK, true)
    ensureBool(KEY_LOCKSCREEN_CURTAIN_UNLOCK_EARLY_SOUND, true)
}

class LockscreenCurtainUnlockSettingsStore(context: Context) {
    private val local = context.getSharedPreferences(REMOTE_PREFERENCE_GROUP, Context.MODE_PRIVATE)
    var settings: LockscreenCurtainUnlockSettings = readLockscreenCurtainUnlockSettings(local)
        private set

    fun syncRemote(service: XposedService) {
        val remote = service.getRemotePreferences(REMOTE_PREFERENCE_GROUP)
        settings = readLockscreenCurtainUnlockSettings(local)
        write(remote)
    }

    fun update(
        service: XposedService?,
        transform: (LockscreenCurtainUnlockSettings) -> LockscreenCurtainUnlockSettings,
    ) {
        settings = transform(settings).normalized()
        write(local)
        service?.getRemotePreferences(REMOTE_PREFERENCE_GROUP)?.let(::write)
    }

    private fun write(preferences: SharedPreferences) {
        preferences.edit()
            .putBoolean(KEY_LOCKSCREEN_CURTAIN_UNLOCK_ENABLED, settings.enabled)
            .putInt(KEY_LOCKSCREEN_CURTAIN_UNLOCK_DURATION_MS, settings.durationMs)
            .putFloat(KEY_LOCKSCREEN_CURTAIN_UNLOCK_EASING, settings.easingStrength)
            .putFloat(KEY_LOCKSCREEN_CURTAIN_UNLOCK_LIFT_RATIO, settings.liftRatio)
            .putInt(KEY_LOCKSCREEN_CURTAIN_UNLOCK_DRAG_CURVE, settings.dragCurvePercent)
            .putFloat(KEY_LOCKSCREEN_CURTAIN_UNLOCK_VELOCITY_BOOST, settings.velocityBoost)
            .putFloat(KEY_LOCKSCREEN_CURTAIN_UNLOCK_RETURN_SPEED, settings.returnSpeed)
            .putFloat(KEY_LOCKSCREEN_CURTAIN_UNLOCK_FADE_SPEED, settings.fadeSpeed)
            .putInt(KEY_LOCKSCREEN_CURTAIN_UNLOCK_MATERIAL, settings.materialMode)
            .putInt(KEY_LOCKSCREEN_CURTAIN_UNLOCK_BLUR_RADIUS, settings.blurRadius)
            .putInt(KEY_LOCKSCREEN_CURTAIN_UNLOCK_GLASS_BLUR_RADIUS, settings.glassBlurRadius)
            .putInt(KEY_LOCKSCREEN_CURTAIN_UNLOCK_TINT_TONE, settings.tintTone)
            .putInt(KEY_LOCKSCREEN_CURTAIN_UNLOCK_TINT_ALPHA, settings.tintAlphaPercent)
            .putInt(KEY_LOCKSCREEN_CURTAIN_UNLOCK_CORNER_SCALE, settings.cornerScalePercent)
            .putFloat(KEY_LOCKSCREEN_CURTAIN_UNLOCK_WALLPAPER_DIM, settings.wallpaperDim)
            .putInt(KEY_LOCKSCREEN_CURTAIN_UNLOCK_DIM_FADE_START, settings.dimFadeStartPercent)
            .putInt(KEY_LOCKSCREEN_CURTAIN_UNLOCK_SURFACE_CURVE, settings.surfaceRevealCurve)
            .putInt(KEY_LOCKSCREEN_CURTAIN_UNLOCK_DEPTH_FADE, settings.depthFadePercent)
            .putBoolean(KEY_LOCKSCREEN_CURTAIN_UNLOCK_SYNC_NOTIFS, settings.syncNotificationsLift)
            .putBoolean(KEY_LOCKSCREEN_CURTAIN_UNLOCK_HOLD_CLOCK, settings.holdClockPose)
            .putBoolean(KEY_LOCKSCREEN_CURTAIN_UNLOCK_EARLY_SOUND, settings.earlyUnlockSound)
            .apply()
    }
}
