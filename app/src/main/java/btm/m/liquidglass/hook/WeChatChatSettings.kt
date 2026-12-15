package btm.m.liquidglass.hook

import android.content.SharedPreferences
import btm.m.liquidglass.ScopedSettings
import btm.m.os4.systemuihook.REMOTE_PREFERENCE_GROUP
import io.github.libxposed.service.XposedService
import org.json.JSONObject

internal object WeChatChatSettings {
    enum class Surface(name: String) {
        TITLE("floating_chat_title"),
        TITLE_AVATAR("floating_chat_title_avatar"),
        COMPOSER("floating_chat_composer");

        val key = ScopedSettings.key(WeChatNavigation.PACKAGE, name)
    }

    fun isPreference(key: String): Boolean = Surface.entries.any { it.key == key }

    fun enabled(prefs: SharedPreferences?, surface: Surface): Boolean =
        prefs?.getBoolean(surface.key, false) ?: false

    fun save(local: SharedPreferences, service: XposedService?, surface: Surface, enabled: Boolean) {
        local.edit().putBoolean(surface.key, enabled).apply()
        service?.getRemotePreferences(REMOTE_PREFERENCE_GROUP)
            ?.edit()?.putBoolean(surface.key, enabled)?.apply()
    }

    fun syncPreferences(local: SharedPreferences, remote: SharedPreferences) {
        val localEdit = local.edit()
        val remoteEdit = remote.edit()
        for (surface in Surface.entries) {
            when {
                local.contains(surface.key) -> remoteEdit.putBoolean(surface.key, enabled(local, surface))
                remote.contains(surface.key) -> localEdit.putBoolean(surface.key, enabled(remote, surface))
            }
        }
        localEdit.apply()
        remoteEdit.apply()
    }

    fun completePreset(values: JSONObject) {
        for (surface in Surface.entries) {
            if (!values.has(surface.key)) {
                values.put(surface.key, JSONObject().put("type", "boolean").put("value", false))
            }
        }
    }
}
