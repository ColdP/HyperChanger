// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.os4.systemuihook.newnotificationcenter

import android.content.Context
import android.content.SharedPreferences
import btm.m.os4.systemuihook.REMOTE_PREFERENCE_GROUP
import io.github.libxposed.service.XposedService
import org.json.JSONObject

internal const val KEY_IOS_NOTIFICATION_FOLLOW_LOCKSCREEN_BOTTOM_TEXT =
    "ios_notification_follow_lockscreen_bottom_text"

internal fun readIosNotificationFollowLockscreenBottomText(preferences: SharedPreferences): Boolean =
    preferences.getBoolean(KEY_IOS_NOTIFICATION_FOLLOW_LOCKSCREEN_BOTTOM_TEXT, false)

internal fun completeIosNotificationBottomTextPreset(values: JSONObject) {
    if (!values.has(KEY_IOS_NOTIFICATION_FOLLOW_LOCKSCREEN_BOTTOM_TEXT)) {
        values.put(
            KEY_IOS_NOTIFICATION_FOLLOW_LOCKSCREEN_BOTTOM_TEXT,
            JSONObject().put("type", "boolean").put("value", false),
        )
    }
}

internal class IosNotificationBottomTextSettingsStore(context: Context) {
    private val local = context.getSharedPreferences(REMOTE_PREFERENCE_GROUP, Context.MODE_PRIVATE)
    val enabled: Boolean get() = readIosNotificationFollowLockscreenBottomText(local)

    fun syncRemote(service: XposedService) {
        write(service.getRemotePreferences(REMOTE_PREFERENCE_GROUP), enabled)
    }

    fun update(service: XposedService?, enabled: Boolean) {
        write(local, enabled)
        service?.let { write(it.getRemotePreferences(REMOTE_PREFERENCE_GROUP), enabled) }
    }

    private fun write(preferences: SharedPreferences, enabled: Boolean) {
        preferences.edit().putBoolean(KEY_IOS_NOTIFICATION_FOLLOW_LOCKSCREEN_BOTTOM_TEXT, enabled).apply()
    }
}
