// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.os4.systemuihook

import android.content.SharedPreferences
import org.json.JSONObject

internal const val KEY_HOME_FOLDER_FULLSCREEN_BLUR = "home_folder_fullscreen_blur"
internal val homeFolderFullscreenBlurRange = -96..64

internal fun readHomeFolderFullscreenBlur(preferences: SharedPreferences): Int =
    preferences.getInt(KEY_HOME_FOLDER_FULLSCREEN_BLUR, 0).coerceIn(homeFolderFullscreenBlurRange)

internal fun SharedPreferences.Editor.putHomeFolderFullscreenBlur(value: Int): SharedPreferences.Editor =
    putInt(KEY_HOME_FOLDER_FULLSCREEN_BLUR, value.coerceIn(homeFolderFullscreenBlurRange))

internal fun completeHomeFolderFullscreenBlurPreset(values: JSONObject) {
    if (!values.has(KEY_HOME_FOLDER_FULLSCREEN_BLUR)) {
        values.put(KEY_HOME_FOLDER_FULLSCREEN_BLUR, JSONObject().put("type", "int").put("value", 0))
    }
}
