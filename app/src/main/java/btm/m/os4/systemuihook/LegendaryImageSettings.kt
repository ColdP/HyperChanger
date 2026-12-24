// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.os4.systemuihook

import android.content.SharedPreferences
import org.json.JSONObject

private const val LEGENDARY_SETTINGS = "camera_legendary_image_v1"

internal enum class LegendaryModel { M3, M9, M10R }

internal enum class LegendarySection { BASIC, TONE, COLOR, MONO, LOCAL, TEXTURE, LIGHT }

internal enum class LegendaryControl(
    val section: LegendarySection,
    val range: IntRange = -100..100,
    val default: Int = 0,
) {
    EXPOSURE(LegendarySection.BASIC),
    CONTRAST(LegendarySection.BASIC, 50..150, 100),
    SATURATION(LegendarySection.BASIC, 0..200, 100),
    WARMTH(LegendarySection.BASIC),
    SHADOWS(LegendarySection.TONE),
    MIDTONES(LegendarySection.TONE),
    HIGHLIGHTS(LegendarySection.TONE),
    BLACKS(LegendarySection.TONE),
    WHITES(LegendarySection.TONE),
    VIBRANCE(LegendarySection.COLOR),
    TINT(LegendarySection.COLOR),
    SHADOW_WARMTH(LegendarySection.COLOR),
    HIGHLIGHT_WARMTH(LegendarySection.COLOR),
    RED(LegendarySection.MONO),
    GREEN(LegendarySection.MONO),
    BLUE(LegendarySection.MONO),
    STRENGTH(LegendarySection.LOCAL, 0..100, 100),
    DETAIL(LegendarySection.LOCAL, 0..200, 100),
    GRAIN(LegendarySection.LOCAL, 0..200, 100),
    CLARITY(LegendarySection.TEXTURE, 0..200, 100),
    SHARPNESS(LegendarySection.TEXTURE, 0..200, 100),
    SKIN_PROTECTION(LegendarySection.TEXTURE, 0..100, 100),
    COLOR_DENSITY(LegendarySection.TEXTURE, 0..200, 100),
    SHADOW_LIFT(LegendarySection.LIGHT),
    HIGHLIGHT_COMPRESSION(LegendarySection.LIGHT, 0..200, 100),
    HALATION(LegendarySection.LIGHT, 0..200, 100),
    BLOOM(LegendarySection.LIGHT, 0..200, 100),
    VIGNETTE(LegendarySection.LIGHT, 0..200, 100);

    val local get() = section == LegendarySection.LOCAL || section == LegendarySection.TEXTURE ||
        section == LegendarySection.LIGHT

    fun supports(model: LegendaryModel) = if (model == LegendaryModel.M3) {
        !local && section != LegendarySection.COLOR && this != SATURATION
    } else section != LegendarySection.MONO
}

// Only non-default adjustments are persisted. A missing key restores the calibrated rendering.
@ConsistentCopyVisibility
data class LegendaryImageSettings internal constructor(private val values: Map<String, Int> = emptyMap()) {
    internal operator fun get(model: LegendaryModel, control: LegendaryControl): Int =
        values[key(model, control)] ?: control.default

    internal fun withValue(model: LegendaryModel, control: LegendaryControl, value: Int): LegendaryImageSettings {
        if (!control.supports(model)) return this
        val name = key(model, control)
        val bounded = value.coerceIn(control.range)
        return LegendaryImageSettings(if (bounded == control.default) values - name else values + (name to bounded))
    }

    internal fun reset(model: LegendaryModel, local: Boolean): LegendaryImageSettings {
        val keys = LegendaryControl.entries.filter { it.local == local }.map { key(model, it) }
        return LegendaryImageSettings(values - keys.toSet())
    }

    internal fun profile(model: LegendaryModel, local: Boolean) = LegendaryAdjustments(
        LegendaryControl.entries.filter { it.local == local && it.supports(model) }
            .associateWith { get(model, it) },
    )

    internal fun encode(): String = JSONObject(values).toString()

    internal companion object {
        private fun key(model: LegendaryModel, control: LegendaryControl) = "${model.name}_${control.name}"

        fun decode(raw: String?): LegendaryImageSettings {
            if (raw.isNullOrBlank() || raw == "{}") return LegendaryImageSettings()
            val json = runCatching { JSONObject(raw) }.getOrNull() ?: return LegendaryImageSettings()
            return LegendaryImageSettings(buildMap {
                for (model in LegendaryModel.entries) for (control in LegendaryControl.entries) {
                    if (!control.supports(model)) continue
                    val name = key(model, control)
                    val value = (json.opt(name) as? Number)?.toDouble()?.takeIf { it.isFinite() } ?: continue
                    val bounded = value.toInt().coerceIn(control.range)
                    if (bounded != control.default) put(name, bounded)
                }
            })
        }
    }
}

internal class LegendaryAdjustments(private val values: Map<LegendaryControl, Int>) {
    operator fun get(control: LegendaryControl) = (values[control] ?: control.default) / 100f
    val isDefault = values.all { (control, value) -> value == control.default }
    fun stamp() = values.entries.joinToString(",") { "${it.key.name}=${it.value}" }
}

internal fun SharedPreferences.readLegendaryImageSettings() =
    LegendaryImageSettings.decode(getString(LEGENDARY_SETTINGS, null))

// CameraSettingsStore uses this same editor for local updates and Xposed remote synchronization.
internal fun SharedPreferences.Editor.writeLegendaryImageSettings(value: LegendaryImageSettings) =
    putString(LEGENDARY_SETTINGS, value.encode())

internal fun completeLegendaryImagePreset(values: JSONObject) {
    val raw = values.optJSONObject(LEGENDARY_SETTINGS)?.optString("value")
    values.put(LEGENDARY_SETTINGS, JSONObject().put("type", "string")
        .put("value", LegendaryImageSettings.decode(raw).encode()))
}
