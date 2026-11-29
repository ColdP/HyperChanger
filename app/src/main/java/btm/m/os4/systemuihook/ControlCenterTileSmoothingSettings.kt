// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.os4.systemuihook

import android.content.Context
import android.content.SharedPreferences
import io.github.libxposed.service.XposedService
import org.json.JSONObject

internal const val KEY_CC_TILE_CORNER_SMOOTHING = "control_center_tile_corner_smoothing"
internal val CC_TILE_CORNER_SMOOTHING_RANGE = 0..100

internal fun readControlCenterTileSmoothing(preferences: SharedPreferences): Int =
    preferences.getInt(KEY_CC_TILE_CORNER_SMOOTHING, 0).coerceIn(CC_TILE_CORNER_SMOOTHING_RANGE)

internal fun completeControlCenterTileSmoothingPreset(values: JSONObject) {
    if (!values.has(KEY_CC_TILE_CORNER_SMOOTHING)) {
        values.put(KEY_CC_TILE_CORNER_SMOOTHING, JSONObject().put("type", "int").put("value", 0))
    }
}

internal class ControlCenterTileSmoothingStore(context: Context) {
    private val local = context.getSharedPreferences(REMOTE_PREFERENCE_GROUP, Context.MODE_PRIVATE)
    val value: Int get() = readControlCenterTileSmoothing(local)

    fun syncRemote(service: XposedService) {
        write(service.getRemotePreferences(REMOTE_PREFERENCE_GROUP), value)
    }

    fun update(service: XposedService?, value: Int) {
        val smoothing = value.coerceIn(CC_TILE_CORNER_SMOOTHING_RANGE)
        write(local, smoothing)
        service?.getRemotePreferences(REMOTE_PREFERENCE_GROUP)?.let { write(it, smoothing) }
    }

    private fun write(preferences: SharedPreferences, smoothing: Int) {
        preferences.edit().putInt(KEY_CC_TILE_CORNER_SMOOTHING, smoothing).apply()
    }
}
