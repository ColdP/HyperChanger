// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 btm_m
package btm.m.os4.systemuihook

import android.content.Context
import android.content.SharedPreferences
import io.github.libxposed.service.XposedService
import org.json.JSONObject
import kotlin.math.roundToInt

internal const val NOTIFICATION_LIQUID_GLASS_PREFIX = "notification_liquid_glass_v1_"

internal const val KEY_NOTIFICATION_LIQUID_GLASS_ENABLED = "${NOTIFICATION_LIQUID_GLASS_PREFIX}enabled"
internal const val KEY_NOTIFICATION_LG_SAMPLING_RESOLUTION = "${NOTIFICATION_LIQUID_GLASS_PREFIX}sampling_resolution"
internal const val KEY_NOTIFICATION_LG_SAMPLING_RATE_FPS = "${NOTIFICATION_LIQUID_GLASS_PREFIX}sampling_rate_fps"
internal const val KEY_NOTIFICATION_LG_REFRACTION_AMOUNT = "${NOTIFICATION_LIQUID_GLASS_PREFIX}refraction_amount"
internal const val KEY_NOTIFICATION_LG_REFRACTION_THICKNESS = "${NOTIFICATION_LIQUID_GLASS_PREFIX}refraction_height"
internal const val KEY_NOTIFICATION_LG_DISPERSION_STRENGTH = "${NOTIFICATION_LIQUID_GLASS_PREFIX}chromatic_aberration"

internal const val NOTIFICATION_LG_DEFAULT_SAMPLING_RESOLUTION = 35
internal const val NOTIFICATION_LG_DEFAULT_SAMPLING_RATE_FPS = 60
internal const val NOTIFICATION_LG_DEFAULT_REFRACTION_AMOUNT = 40f
internal const val NOTIFICATION_LG_DEFAULT_REFRACTION_THICKNESS = 22f
internal const val NOTIFICATION_LG_DEFAULT_DISPERSION_STRENGTH = 0.12f

internal val NOTIFICATION_LG_SAMPLING_RATE_OPTIONS = listOf(-1, 15, 30, 60, 90, 120)

internal data class NotificationLiquidGlassSettings(
    val enabled: Boolean = false,
    val samplingResolution: Int = NOTIFICATION_LG_DEFAULT_SAMPLING_RESOLUTION,
    val samplingRateFps: Int = NOTIFICATION_LG_DEFAULT_SAMPLING_RATE_FPS,
    val refractionAmount: Float = NOTIFICATION_LG_DEFAULT_REFRACTION_AMOUNT,
    val refractionThickness: Float = NOTIFICATION_LG_DEFAULT_REFRACTION_THICKNESS,
    val dispersionStrength: Float = NOTIFICATION_LG_DEFAULT_DISPERSION_STRENGTH,
) {
    fun normalized(): NotificationLiquidGlassSettings = copy(
        samplingResolution = samplingResolution.coerceIn(15, 100),
        samplingRateFps = if (samplingRateFps in NOTIFICATION_LG_SAMPLING_RATE_OPTIONS) {
            samplingRateFps
        } else {
            NOTIFICATION_LG_DEFAULT_SAMPLING_RATE_FPS
        },
        refractionAmount = round2(refractionAmount.coerceIn(0f, 100f)),
        refractionThickness = round2(refractionThickness.coerceIn(0f, 40f)),
        dispersionStrength = round2(dispersionStrength.coerceIn(0f, 0.25f)),
    )

    fun resetParameters(): NotificationLiquidGlassSettings =
        NotificationLiquidGlassSettings(enabled = enabled)

    fun toRendererSettings(): ExpandedIslandLiquidGlassSettings =
        ExpandedIslandLiquidGlassSettings(
            materialMode = if (enabled) {
                ExpandedIslandMaterialMode.LIQUID_GLASS
            } else {
                ExpandedIslandMaterialMode.FOLLOW_SYSTEM
            },
            samplingResolution = samplingResolution,
            samplingRateFps = samplingRateFps,
            refractionAmount = refractionAmount,
            refractionThickness = refractionThickness,
            dispersionStrength = dispersionStrength,
        )

    private fun round2(v: Float): Float = (v * 100f).roundToInt() / 100f
}

internal fun readNotificationLiquidGlassSettings(p: SharedPreferences): NotificationLiquidGlassSettings =
    NotificationLiquidGlassSettings(
        enabled = p.getBoolean(KEY_NOTIFICATION_LIQUID_GLASS_ENABLED, false),
        samplingResolution = p.getInt(KEY_NOTIFICATION_LG_SAMPLING_RESOLUTION, NOTIFICATION_LG_DEFAULT_SAMPLING_RESOLUTION),
        samplingRateFps = p.getInt(KEY_NOTIFICATION_LG_SAMPLING_RATE_FPS, NOTIFICATION_LG_DEFAULT_SAMPLING_RATE_FPS),
        refractionAmount = p.getFloat(KEY_NOTIFICATION_LG_REFRACTION_AMOUNT, NOTIFICATION_LG_DEFAULT_REFRACTION_AMOUNT),
        refractionThickness = p.getFloat(KEY_NOTIFICATION_LG_REFRACTION_THICKNESS, NOTIFICATION_LG_DEFAULT_REFRACTION_THICKNESS),
        dispersionStrength = p.getFloat(KEY_NOTIFICATION_LG_DISPERSION_STRENGTH, NOTIFICATION_LG_DEFAULT_DISPERSION_STRENGTH),
    ).normalized()

internal fun isNotificationLiquidGlassActive(p: SharedPreferences): Boolean =
    p.getBoolean(KEY_NOTIFICATION_LIQUID_GLASS_ENABLED, false)

internal fun completeNotificationLiquidGlassPreset(values: JSONObject) {
    fun ensureBoolean(key: String, default: Boolean) {
        if (!values.has(key)) values.put(key, JSONObject().put("type", "boolean").put("value", default))
    }
    fun ensureInt(key: String, default: Int) {
        if (!values.has(key)) values.put(key, JSONObject().put("type", "int").put("value", default))
    }
    fun ensureFloat(key: String, default: Float) {
        if (!values.has(key)) values.put(key, JSONObject().put("type", "float").put("value", default.toDouble()))
    }
    ensureBoolean(KEY_NOTIFICATION_LIQUID_GLASS_ENABLED, false)
    ensureInt(KEY_NOTIFICATION_LG_SAMPLING_RESOLUTION, NOTIFICATION_LG_DEFAULT_SAMPLING_RESOLUTION)
    ensureInt(KEY_NOTIFICATION_LG_SAMPLING_RATE_FPS, NOTIFICATION_LG_DEFAULT_SAMPLING_RATE_FPS)
    ensureFloat(KEY_NOTIFICATION_LG_REFRACTION_AMOUNT, NOTIFICATION_LG_DEFAULT_REFRACTION_AMOUNT)
    ensureFloat(KEY_NOTIFICATION_LG_REFRACTION_THICKNESS, NOTIFICATION_LG_DEFAULT_REFRACTION_THICKNESS)
    ensureFloat(KEY_NOTIFICATION_LG_DISPERSION_STRENGTH, NOTIFICATION_LG_DEFAULT_DISPERSION_STRENGTH)
}

internal class NotificationLiquidGlassSettingsStore(private val local: SharedPreferences) {
    constructor(context: Context) : this(context.getSharedPreferences(REMOTE_PREFERENCE_GROUP, Context.MODE_PRIVATE))

    var settings = readNotificationLiquidGlassSettings(local)
        private set

    fun reload() {
        settings = readNotificationLiquidGlassSettings(local)
    }

    fun syncRemote(service: XposedService) = syncPreferences(service.getRemotePreferences(REMOTE_PREFERENCE_GROUP))

    internal fun syncPreferences(remote: SharedPreferences) {
        local.edit().apply {
            remote.all.forEach { (key, value) ->
                if (key.startsWith(NOTIFICATION_LIQUID_GLASS_PREFIX) && !local.contains(key)) {
                    when (value) {
                        is Boolean -> putBoolean(key, value)
                        is Int -> putInt(key, value)
                        is Float -> putFloat(key, value)
                    }
                }
            }
        }.apply()
        settings = readNotificationLiquidGlassSettings(local)
        write(local)
        write(remote)
    }

    fun update(service: XposedService?, transform: (NotificationLiquidGlassSettings) -> NotificationLiquidGlassSettings) {
        settings = transform(readNotificationLiquidGlassSettings(local)).normalized()
        write(local)
        service?.getRemotePreferences(REMOTE_PREFERENCE_GROUP)?.let(::write)
    }

    private fun write(p: SharedPreferences) {
        p.edit()
            .putBoolean(KEY_NOTIFICATION_LIQUID_GLASS_ENABLED, settings.enabled)
            .putInt(KEY_NOTIFICATION_LG_SAMPLING_RESOLUTION, settings.samplingResolution)
            .putInt(KEY_NOTIFICATION_LG_SAMPLING_RATE_FPS, settings.samplingRateFps)
            .putFloat(KEY_NOTIFICATION_LG_REFRACTION_AMOUNT, settings.refractionAmount)
            .putFloat(KEY_NOTIFICATION_LG_REFRACTION_THICKNESS, settings.refractionThickness)
            .putFloat(KEY_NOTIFICATION_LG_DISPERSION_STRENGTH, settings.dispersionStrength)
            .apply()
    }
}
