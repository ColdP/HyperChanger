// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 btm_m
package btm.m.os4.systemuihook

import android.content.SharedPreferences
import android.icu.text.BreakIterator
import org.json.JSONObject
import java.util.Locale

internal const val KEY_CONTROL_CENTER_SIM_BADGE_STYLE = "control_center_signal_sim_badge_style"
internal const val KEY_CONTROL_CENTER_SIM_BADGE_KNOCKOUT_EMOJI = "control_center_signal_sim_badge_knockout_emoji"

internal const val CONTROL_CENTER_SIM_BADGE_KNOCKOUT = 0
internal const val CONTROL_CENTER_SIM_BADGE_OUTLINE = 1

private const val MAX_SIM_BADGE_GRAPHEMES = 8

internal data class ControlCenterDualSimBadgeSettings(
    val style: Int = CONTROL_CENTER_SIM_BADGE_KNOCKOUT,
    val knockoutEmoji: Boolean = false,
) {
    fun writeTo(editor: SharedPreferences.Editor): SharedPreferences.Editor = editor
        .putInt(KEY_CONTROL_CENTER_SIM_BADGE_STYLE, style)
        .putBoolean(KEY_CONTROL_CENTER_SIM_BADGE_KNOCKOUT_EMOJI, knockoutEmoji)
}

internal fun readControlCenterDualSimBadgeSettings(preferences: SharedPreferences) = ControlCenterDualSimBadgeSettings(
    style = normalizeSimBadgeStyle(preferences.getInt(KEY_CONTROL_CENTER_SIM_BADGE_STYLE, CONTROL_CENTER_SIM_BADGE_KNOCKOUT)),
    knockoutEmoji = preferences.getBoolean(KEY_CONTROL_CENTER_SIM_BADGE_KNOCKOUT_EMOJI, false),
)

internal fun completeControlCenterDualSimBadgePreset(values: JSONObject) {
    val style = normalizeSimBadgeStyle(values.optJSONObject(KEY_CONTROL_CENTER_SIM_BADGE_STYLE)
        ?.optInt("value", CONTROL_CENTER_SIM_BADGE_KNOCKOUT) ?: CONTROL_CENTER_SIM_BADGE_KNOCKOUT)
    val knockoutEmoji = values.optJSONObject(KEY_CONTROL_CENTER_SIM_BADGE_KNOCKOUT_EMOJI)
        ?.optBoolean("value", false) ?: false
    values.put(KEY_CONTROL_CENTER_SIM_BADGE_STYLE, JSONObject().put("type", "int").put("value", style))
    values.put(KEY_CONTROL_CENTER_SIM_BADGE_KNOCKOUT_EMOJI, JSONObject().put("type", "boolean").put("value", knockoutEmoji))
}

private fun normalizeSimBadgeStyle(style: Int): Int =
    if (style == CONTROL_CENTER_SIM_BADGE_OUTLINE) style else CONTROL_CENTER_SIM_BADGE_KNOCKOUT

internal fun controlCenterSimBadgeGraphemes(label: String): BreakIterator =
    BreakIterator.getCharacterInstance(Locale.ROOT).apply { setText(label) }

internal fun limitControlCenterSimBadgeLabel(label: String): String {
    if (label.length <= MAX_SIM_BADGE_GRAPHEMES) return label
    val end = controlCenterSimBadgeGraphemes(label).next(MAX_SIM_BADGE_GRAPHEMES)
    return if (end == BreakIterator.DONE) label else label.substring(0, end)
}
