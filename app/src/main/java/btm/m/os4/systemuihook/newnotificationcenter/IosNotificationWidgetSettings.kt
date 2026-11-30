// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.os4.systemuihook.newnotificationcenter

import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import btm.m.os4.systemuihook.KEY_LOCKSCREEN_WIDGET_ENABLED
import btm.m.os4.systemuihook.REMOTE_PREFERENCE_GROUP
import io.github.libxposed.service.XposedService
import org.json.JSONObject

internal const val KEY_IOS_NOTIFICATION_WIDGET = "ios_notification_lockscreen_widget"

internal fun readIosNotificationWidget(preferences: SharedPreferences): Boolean =
    preferences.getBoolean(KEY_IOS_NOTIFICATION_WIDGET, false)

internal class IosNotificationWidgetRuntime(
    private val preferences: SharedPreferences,
    onChanged: () -> Unit,
) {
    private val handler = Handler(Looper.getMainLooper())
    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == null || key == KEY_IOS_NOTIFICATION_WIDGET || key == KEY_LOCKSCREEN_WIDGET_ENABLED) {
            handler.post { onChanged() }
        }
    }

    init {
        preferences.registerOnSharedPreferenceChangeListener(listener)
    }

    fun enabled(): Boolean =
        readIosNotificationWidget(preferences) && preferences.getBoolean(KEY_LOCKSCREEN_WIDGET_ENABLED, false)
}

internal fun completeIosNotificationWidgetPreset(values: JSONObject) {
    if (!values.has(KEY_IOS_NOTIFICATION_WIDGET)) {
        values.put(KEY_IOS_NOTIFICATION_WIDGET, JSONObject().put("type", "boolean").put("value", false))
    }
}

internal class IosNotificationWidgetSettingsStore(context: Context) {
    private val local = context.getSharedPreferences(REMOTE_PREFERENCE_GROUP, Context.MODE_PRIVATE)
    val enabled: Boolean get() = readIosNotificationWidget(local)

    fun syncRemote(service: XposedService) {
        write(service.getRemotePreferences(REMOTE_PREFERENCE_GROUP), enabled)
    }

    fun update(service: XposedService?, enabled: Boolean) {
        write(local, enabled)
        service?.let { write(it.getRemotePreferences(REMOTE_PREFERENCE_GROUP), enabled) }
    }

    private fun write(preferences: SharedPreferences, enabled: Boolean) {
        preferences.edit().putBoolean(KEY_IOS_NOTIFICATION_WIDGET, enabled).apply()
    }
}
