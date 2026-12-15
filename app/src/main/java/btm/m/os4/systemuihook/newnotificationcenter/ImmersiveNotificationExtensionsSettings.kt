// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 btm_m
package btm.m.os4.systemuihook.newnotificationcenter

import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import btm.m.os4.systemuihook.REMOTE_PREFERENCE_GROUP
import io.github.libxposed.service.XposedService
import org.json.JSONObject

const val KEY_IMMERSIVE_NOTIFICATION_CAPSULE = "immersive_notification_capsule"

/**
 * Dedicated settings for Lockscreen Capsule inside Immersive Notification Center.
 * Stored outside HookSettings.kt per repository rules.
 */
data class ImmersiveNotificationExtensionsSettings(
    val showCapsule: Boolean = false,
)

fun readImmersiveNotificationExtensions(preferences: SharedPreferences) =
    ImmersiveNotificationExtensionsSettings(
        showCapsule = preferences.getBoolean(KEY_IMMERSIVE_NOTIFICATION_CAPSULE, false),
    )

internal fun completeImmersiveNotificationExtensionsPreset(values: JSONObject) {
    if (!values.has(KEY_IMMERSIVE_NOTIFICATION_CAPSULE)) {
        values.put(
            KEY_IMMERSIVE_NOTIFICATION_CAPSULE,
            JSONObject().put("type", "boolean").put("value", false),
        )
    }
}

internal class ImmersiveNotificationCapsuleRuntime(
    private val preferences: SharedPreferences,
    onChanged: () -> Unit,
) {
    private val handler = Handler(Looper.getMainLooper())
    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == null || key == KEY_IMMERSIVE_NOTIFICATION_CAPSULE ||
            key.startsWith("lockscreen_mini_player") ||
            key.startsWith("lockscreen_capsule")
        ) {
            handler.post { onChanged() }
        }
    }

    init {
        preferences.registerOnSharedPreferenceChangeListener(listener)
    }

    fun enabled(): Boolean = preferences.getBoolean(KEY_IMMERSIVE_NOTIFICATION_CAPSULE, false)
}

class ImmersiveNotificationExtensionsSettingsStore(context: Context) {
    private val local = context.getSharedPreferences(REMOTE_PREFERENCE_GROUP, Context.MODE_PRIVATE)
    var settings: ImmersiveNotificationExtensionsSettings = readImmersiveNotificationExtensions(local)
        private set

    fun syncRemote(service: XposedService) {
        settings = readImmersiveNotificationExtensions(local)
        write(service.getRemotePreferences(REMOTE_PREFERENCE_GROUP), settings)
    }

    fun update(
        service: XposedService?,
        transform: (ImmersiveNotificationExtensionsSettings) -> ImmersiveNotificationExtensionsSettings,
    ) {
        settings = transform(settings)
        write(local, settings)
        service?.getRemotePreferences(REMOTE_PREFERENCE_GROUP)?.let { write(it, settings) }
    }

    private fun write(preferences: SharedPreferences, value: ImmersiveNotificationExtensionsSettings) {
        preferences.edit()
            .putBoolean(KEY_IMMERSIVE_NOTIFICATION_CAPSULE, value.showCapsule)
            .apply()
    }
}
