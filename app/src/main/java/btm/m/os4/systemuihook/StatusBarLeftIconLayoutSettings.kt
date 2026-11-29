// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 btm_m
package btm.m.os4.systemuihook

import android.content.SharedPreferences
import org.json.JSONObject

private const val CLOCK_GAP = "status_bar_left_icons_clock_gap_percent"
private const val ICON_SCALE = "status_bar_left_icons_scale_percent"
private const val ICON_SPACING = "status_bar_left_icons_spacing_percent"
private const val VERTICAL_OFFSET = "status_bar_left_icons_vertical_offset_percent"
internal val statusBarLeftIconLayoutKeys = setOf(CLOCK_GAP, ICON_SCALE, ICON_SPACING, VERTICAL_OFFSET)
internal val statusBarLeftIconLayoutRange = -100..100

data class StatusBarLeftIconLayoutSettings(
    val clockGapPercent: Int = 0,
    val iconScalePercent: Int = 0,
    val iconSpacingPercent: Int = 0,
    val verticalOffsetPercent: Int = 0,
)

internal fun readStatusBarLeftIconLayout(preferences: SharedPreferences) = StatusBarLeftIconLayoutSettings(
    clockGapPercent = preferences.getInt(CLOCK_GAP, 0).coerceIn(statusBarLeftIconLayoutRange),
    iconScalePercent = preferences.getInt(ICON_SCALE, 0).coerceIn(statusBarLeftIconLayoutRange),
    iconSpacingPercent = preferences.getInt(ICON_SPACING, 0).coerceIn(statusBarLeftIconLayoutRange),
    verticalOffsetPercent = preferences.getInt(VERTICAL_OFFSET, 0).coerceIn(statusBarLeftIconLayoutRange),
)

internal fun SharedPreferences.Editor.putStatusBarLeftIconLayout(layout: StatusBarLeftIconLayoutSettings) = apply {
    putInt(CLOCK_GAP, layout.clockGapPercent.coerceIn(statusBarLeftIconLayoutRange))
    putInt(ICON_SCALE, layout.iconScalePercent.coerceIn(statusBarLeftIconLayoutRange))
    putInt(ICON_SPACING, layout.iconSpacingPercent.coerceIn(statusBarLeftIconLayoutRange))
    putInt(VERTICAL_OFFSET, layout.verticalOffsetPercent.coerceIn(statusBarLeftIconLayoutRange))
}

internal fun completeStatusBarLeftIconLayoutPreset(values: JSONObject) {
    for (key in statusBarLeftIconLayoutKeys) {
        val value = values.optJSONObject(key)?.optInt("value", 0) ?: 0
        values.put(key, JSONObject().put("type", "int").put("value", value.coerceIn(statusBarLeftIconLayoutRange)))
    }
}
