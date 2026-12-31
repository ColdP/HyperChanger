// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 btm_m
package btm.m.os4.systemuihook

import android.content.Context
import android.content.SharedPreferences
import io.github.libxposed.service.XposedService
import org.json.JSONObject
import kotlin.math.roundToInt

internal const val EXPANDED_ISLAND_LIQUID_GLASS_PREFIX = "expanded_island_liquid_glass_v1_"

internal const val KEY_EXPANDED_ISLAND_MATERIAL_MODE = "${EXPANDED_ISLAND_LIQUID_GLASS_PREFIX}material_mode"
internal const val KEY_EXPANDED_ISLAND_LG_SAMPLING_RESOLUTION = "${EXPANDED_ISLAND_LIQUID_GLASS_PREFIX}sampling_resolution"
internal const val KEY_EXPANDED_ISLAND_LG_SAMPLING_RATE_FPS = "${EXPANDED_ISLAND_LIQUID_GLASS_PREFIX}sampling_rate_fps"
internal const val KEY_EXPANDED_ISLAND_LG_REFRACTION_AMOUNT = "${EXPANDED_ISLAND_LIQUID_GLASS_PREFIX}refraction_amount"
internal const val KEY_EXPANDED_ISLAND_LG_REFRACTION_THICKNESS = "${EXPANDED_ISLAND_LIQUID_GLASS_PREFIX}refraction_height"
internal const val KEY_EXPANDED_ISLAND_LG_DISPERSION_STRENGTH = "${EXPANDED_ISLAND_LIQUID_GLASS_PREFIX}chromatic_aberration"

internal const val EXPANDED_ISLAND_LG_DEFAULT_SAMPLING_RESOLUTION = 35
internal const val EXPANDED_ISLAND_LG_DEFAULT_SAMPLING_RATE_FPS = 60
internal const val EXPANDED_ISLAND_LG_DEFAULT_REFRACTION_AMOUNT = 40f
internal const val EXPANDED_ISLAND_LG_DEFAULT_REFRACTION_THICKNESS = 22f
internal const val EXPANDED_ISLAND_LG_DEFAULT_DISPERSION_STRENGTH = 0.12f

internal val EXPANDED_ISLAND_LG_SAMPLING_RATE_OPTIONS = listOf(-1, 15, 30, 60, 90, 120)

internal enum class ExpandedIslandMaterialMode(val prefValue: String) {
    FOLLOW_SYSTEM("follow_system"),
    LIQUID_GLASS("liquid_glass"),
    ;

    companion object {
        fun fromPref(value: String?): ExpandedIslandMaterialMode =
            entries.firstOrNull { it.prefValue == value } ?: FOLLOW_SYSTEM
    }
}

internal data class ExpandedIslandLiquidGlassSettings(
    val materialMode: ExpandedIslandMaterialMode = ExpandedIslandMaterialMode.FOLLOW_SYSTEM,
    val samplingResolution: Int = EXPANDED_ISLAND_LG_DEFAULT_SAMPLING_RESOLUTION,
    val samplingRateFps: Int = EXPANDED_ISLAND_LG_DEFAULT_SAMPLING_RATE_FPS,
    val refractionAmount: Float = EXPANDED_ISLAND_LG_DEFAULT_REFRACTION_AMOUNT,
    val refractionThickness: Float = EXPANDED_ISLAND_LG_DEFAULT_REFRACTION_THICKNESS,
    val dispersionStrength: Float = EXPANDED_ISLAND_LG_DEFAULT_DISPERSION_STRENGTH,
) {
    fun normalized(): ExpandedIslandLiquidGlassSettings = copy(
        samplingResolution = samplingResolution.coerceIn(15, 100),
        samplingRateFps = if (samplingRateFps in EXPANDED_ISLAND_LG_SAMPLING_RATE_OPTIONS) {
            samplingRateFps
        } else {
            EXPANDED_ISLAND_LG_DEFAULT_SAMPLING_RATE_FPS
        },
        refractionAmount = round2(refractionAmount.coerceIn(0f, 100f)),
        refractionThickness = round2(refractionThickness.coerceIn(0f, 40f)),
        dispersionStrength = round2(dispersionStrength.coerceIn(0f, 0.25f)),
    )

    fun resetParameters(): ExpandedIslandLiquidGlassSettings =
        ExpandedIslandLiquidGlassSettings(materialMode = materialMode)

    fun samplingScale(): Float = samplingResolution.coerceIn(15, 100) / 100f

    fun captureIntervalMs(): Long = when (samplingRateFps) {
        15 -> 67L
        30 -> 33L
        60 -> 17L
        90 -> 11L
        120 -> 8L
        else -> 17L
    }

    private fun round2(v: Float): Float = (v * 100f).roundToInt() / 100f
}

internal fun readExpandedIslandLiquidGlassSettings(p: SharedPreferences): ExpandedIslandLiquidGlassSettings =
    ExpandedIslandLiquidGlassSettings(
        materialMode = ExpandedIslandMaterialMode.fromPref(
            p.getString(KEY_EXPANDED_ISLAND_MATERIAL_MODE, ExpandedIslandMaterialMode.FOLLOW_SYSTEM.prefValue),
        ),
        samplingResolution = p.getInt(KEY_EXPANDED_ISLAND_LG_SAMPLING_RESOLUTION, EXPANDED_ISLAND_LG_DEFAULT_SAMPLING_RESOLUTION),
        samplingRateFps = p.getInt(KEY_EXPANDED_ISLAND_LG_SAMPLING_RATE_FPS, EXPANDED_ISLAND_LG_DEFAULT_SAMPLING_RATE_FPS),
        refractionAmount = p.getFloat(KEY_EXPANDED_ISLAND_LG_REFRACTION_AMOUNT, EXPANDED_ISLAND_LG_DEFAULT_REFRACTION_AMOUNT),
        refractionThickness = p.getFloat(KEY_EXPANDED_ISLAND_LG_REFRACTION_THICKNESS, EXPANDED_ISLAND_LG_DEFAULT_REFRACTION_THICKNESS),
        dispersionStrength = p.getFloat(KEY_EXPANDED_ISLAND_LG_DISPERSION_STRENGTH, EXPANDED_ISLAND_LG_DEFAULT_DISPERSION_STRENGTH),
    ).normalized()

internal fun isExpandedIslandLiquidGlassActive(p: SharedPreferences): Boolean =
    p.getBoolean("expanded_island_background_enabled", false) &&
        ExpandedIslandMaterialMode.fromPref(
            p.getString(KEY_EXPANDED_ISLAND_MATERIAL_MODE, ExpandedIslandMaterialMode.FOLLOW_SYSTEM.prefValue),
        ) == ExpandedIslandMaterialMode.LIQUID_GLASS

internal fun completeExpandedIslandLiquidGlassPreset(values: JSONObject) {
    fun ensureString(key: String, default: String) {
        if (!values.has(key)) values.put(key, JSONObject().put("type", "string").put("value", default))
    }
    fun ensureInt(key: String, default: Int) {
        if (!values.has(key)) values.put(key, JSONObject().put("type", "int").put("value", default))
    }
    fun ensureFloat(key: String, default: Float) {
        if (!values.has(key)) values.put(key, JSONObject().put("type", "float").put("value", default.toDouble()))
    }
    ensureString(KEY_EXPANDED_ISLAND_MATERIAL_MODE, ExpandedIslandMaterialMode.FOLLOW_SYSTEM.prefValue)
    ensureInt(KEY_EXPANDED_ISLAND_LG_SAMPLING_RESOLUTION, EXPANDED_ISLAND_LG_DEFAULT_SAMPLING_RESOLUTION)
    ensureInt(KEY_EXPANDED_ISLAND_LG_SAMPLING_RATE_FPS, EXPANDED_ISLAND_LG_DEFAULT_SAMPLING_RATE_FPS)
    ensureFloat(KEY_EXPANDED_ISLAND_LG_REFRACTION_AMOUNT, EXPANDED_ISLAND_LG_DEFAULT_REFRACTION_AMOUNT)
    ensureFloat(KEY_EXPANDED_ISLAND_LG_REFRACTION_THICKNESS, EXPANDED_ISLAND_LG_DEFAULT_REFRACTION_THICKNESS)
    ensureFloat(KEY_EXPANDED_ISLAND_LG_DISPERSION_STRENGTH, EXPANDED_ISLAND_LG_DEFAULT_DISPERSION_STRENGTH)
}

internal class ExpandedIslandLiquidGlassSettingsStore(private val local: SharedPreferences) {
    constructor(context: Context) : this(context.getSharedPreferences(REMOTE_PREFERENCE_GROUP, Context.MODE_PRIVATE))

    var settings = readExpandedIslandLiquidGlassSettings(local)
        private set

    fun reload() {
        settings = readExpandedIslandLiquidGlassSettings(local)
    }

    fun syncRemote(service: XposedService) = syncPreferences(service.getRemotePreferences(REMOTE_PREFERENCE_GROUP))

    internal fun syncPreferences(remote: SharedPreferences) {
        // Offline edits are authoritative; recover only keys absent from local storage.
        local.edit().apply {
            remote.all.forEach { (key, value) ->
                if (key.startsWith(EXPANDED_ISLAND_LIQUID_GLASS_PREFIX) && !local.contains(key)) {
                    when (value) {
                        is String -> putString(key, value)
                        is Int -> putInt(key, value)
                        is Float -> putFloat(key, value)
                    }
                }
            }
        }.apply()
        settings = readExpandedIslandLiquidGlassSettings(local)
        write(local)
        write(remote)
    }

    fun update(service: XposedService?, transform: (ExpandedIslandLiquidGlassSettings) -> ExpandedIslandLiquidGlassSettings) {
        settings = transform(readExpandedIslandLiquidGlassSettings(local)).normalized()
        write(local)
        service?.getRemotePreferences(REMOTE_PREFERENCE_GROUP)?.let(::write)
    }

    private fun write(p: SharedPreferences) {
        p.edit()
            .putString(KEY_EXPANDED_ISLAND_MATERIAL_MODE, settings.materialMode.prefValue)
            .putInt(KEY_EXPANDED_ISLAND_LG_SAMPLING_RESOLUTION, settings.samplingResolution)
            .putInt(KEY_EXPANDED_ISLAND_LG_SAMPLING_RATE_FPS, settings.samplingRateFps)
            .putFloat(KEY_EXPANDED_ISLAND_LG_REFRACTION_AMOUNT, settings.refractionAmount)
            .putFloat(KEY_EXPANDED_ISLAND_LG_REFRACTION_THICKNESS, settings.refractionThickness)
            .putFloat(KEY_EXPANDED_ISLAND_LG_DISPERSION_STRENGTH, settings.dispersionStrength)
            .apply()
    }
}
