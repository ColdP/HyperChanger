// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.os4.systemuihook

import android.content.SharedPreferences
import org.json.JSONObject

private const val MEDIA_EDITOR_ALL_FILTERS = "media_editor_all_filters"
// Keep the old stored key so existing settings and presets carry over.
private const val MEDIA_EDITOR_PALETTE_NAVIGATION = "media_editor_immersive_navigation"
private const val MEDIA_EDITOR_TITLE_BLUR = "media_editor_title_blur"

data class MediaEditorAppearanceSettings(
    val paletteNavigation: Boolean = false,
    val titleBlur: Boolean = false,
)

internal fun SharedPreferences.readMediaEditorAppearance() = MediaEditorAppearanceSettings(
    paletteNavigation = getBoolean(MEDIA_EDITOR_PALETTE_NAVIGATION, false),
    titleBlur = getBoolean(MEDIA_EDITOR_TITLE_BLUR, false),
)

internal fun SharedPreferences.Editor.writeMediaEditorAppearance(value: MediaEditorAppearanceSettings) =
    putBoolean(MEDIA_EDITOR_PALETTE_NAVIGATION, value.paletteNavigation)
        .putBoolean(MEDIA_EDITOR_TITLE_BLUR, value.titleBlur)

internal fun SharedPreferences.readMediaEditorAllFilters(): Boolean =
    getBoolean(MEDIA_EDITOR_ALL_FILTERS, false)

internal fun SharedPreferences.Editor.writeMediaEditorAllFilters(enabled: Boolean): SharedPreferences.Editor =
    putBoolean(MEDIA_EDITOR_ALL_FILTERS, enabled)

internal fun completeMediaEditorPreset(values: JSONObject) {
    for (key in listOf(MEDIA_EDITOR_ALL_FILTERS, MEDIA_EDITOR_PALETTE_NAVIGATION, MEDIA_EDITOR_TITLE_BLUR)) {
        val enabled = values.optJSONObject(key)?.optBoolean("value") ?: false
        values.put(key, JSONObject().put("type", "boolean").put("value", enabled))
    }
}
