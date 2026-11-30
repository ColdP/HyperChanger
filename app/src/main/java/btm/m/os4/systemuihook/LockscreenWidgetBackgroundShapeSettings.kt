// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.os4.systemuihook

import android.content.Context
import android.content.SharedPreferences
import io.github.libxposed.service.XposedService
import org.json.JSONObject

internal const val KEY_LOCKSCREEN_WIDGET_BACKGROUND_SHAPE = "lockscreen_widget_background_shape"

internal enum class LockscreenWidgetBackgroundShape(val id: Int, val radiusDp: Int) {
    CAPSULE(0, 0),
    SMALL_RADIUS(1, 12),
    LARGE_RADIUS(2, 22),
    ;

    companion object {
        fun fromId(id: Int) = entries.firstOrNull { it.id == id } ?: CAPSULE
    }
}

internal fun readLockscreenWidgetBackgroundShape(preferences: SharedPreferences) =
    LockscreenWidgetBackgroundShape.fromId(
        preferences.getInt(KEY_LOCKSCREEN_WIDGET_BACKGROUND_SHAPE, LockscreenWidgetBackgroundShape.CAPSULE.id),
    )

internal fun completeLockscreenWidgetBackgroundShapePreset(values: JSONObject) {
    val key = KEY_LOCKSCREEN_WIDGET_BACKGROUND_SHAPE
    val shape = LockscreenWidgetBackgroundShape.fromId(
        values.optJSONObject(key)?.optInt("value", LockscreenWidgetBackgroundShape.CAPSULE.id)
            ?: LockscreenWidgetBackgroundShape.CAPSULE.id,
    )
    values.put(key, JSONObject().put("type", "int").put("value", shape.id))
}

internal class LockscreenWidgetBackgroundShapeStore(context: Context) {
    private val local = context.getSharedPreferences(REMOTE_PREFERENCE_GROUP, Context.MODE_PRIVATE)

    fun read() = readLockscreenWidgetBackgroundShape(local)

    fun syncRemote(service: XposedService) {
        val remote = service.getRemotePreferences(REMOTE_PREFERENCE_GROUP)
        val shape = if (local.contains(KEY_LOCKSCREEN_WIDGET_BACKGROUND_SHAPE)) read()
        else readLockscreenWidgetBackgroundShape(remote)
        write(local, shape)
        write(remote, shape)
    }

    fun update(service: XposedService?, shape: LockscreenWidgetBackgroundShape) {
        write(local, shape)
        service?.getRemotePreferences(REMOTE_PREFERENCE_GROUP)?.let { write(it, shape) }
    }

    private fun write(preferences: SharedPreferences, shape: LockscreenWidgetBackgroundShape) {
        preferences.edit().putInt(KEY_LOCKSCREEN_WIDGET_BACKGROUND_SHAPE, shape.id).apply()
    }
}
