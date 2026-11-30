// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.os4.systemuihook

import android.content.Context
import android.content.SharedPreferences
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.libxposed.service.XposedService
import org.json.JSONObject

private const val KEY_HOME_FOLDER_BACKGROUND = "home_folder_ios_background"
private const val KEY_HOME_FOLDER_BACKGROUND_RADIUS = "home_folder_ios_background_radius"

internal data class HomeFolderBackgroundSettings(val enabled: Boolean, val radius: Int)

internal fun readHomeFolderBackground(preferences: SharedPreferences) = HomeFolderBackgroundSettings(
    enabled = preferences.getBoolean(KEY_HOME_FOLDER_BACKGROUND, false),
    radius = preferences.getInt(KEY_HOME_FOLDER_BACKGROUND_RADIUS, 0).coerceIn(-64, 96),
)

internal class HomeFolderBackgroundSettingsStore(private val context: Context) {
    private val local = context.getSharedPreferences(REMOTE_PREFERENCE_GROUP, Context.MODE_PRIVATE)
    val settings: HomeFolderBackgroundSettings get() = readHomeFolderBackground(local)

    fun observe(onChanged: (HomeFolderBackgroundSettings) -> Unit): () -> Unit {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == null || key == KEY_HOME_FOLDER_BACKGROUND || key == KEY_HOME_FOLDER_BACKGROUND_RADIUS) {
                onChanged(settings)
            }
        }
        local.registerOnSharedPreferenceChangeListener(listener)
        onChanged(settings)
        return { local.unregisterOnSharedPreferenceChangeListener(listener) }
    }

    fun syncRemote(service: XposedService) {
        write(service.getRemotePreferences(REMOTE_PREFERENCE_GROUP), settings)
    }

    fun update(service: XposedService?, value: HomeFolderBackgroundSettings): Boolean {
        write(local, value)
        service?.getRemotePreferences(REMOTE_PREFERENCE_GROUP)?.let { write(it, value) }
        return stageHomeRecentsNativeConfig(context, readHomeRecentsSettings(local))
    }

    private fun write(preferences: SharedPreferences, value: HomeFolderBackgroundSettings) {
        preferences.edit()
            .putBoolean(KEY_HOME_FOLDER_BACKGROUND, value.enabled)
            .putInt(KEY_HOME_FOLDER_BACKGROUND_RADIUS, value.radius)
            .apply()
    }
}

internal fun completeHomeFolderBackgroundPreset(values: JSONObject) {
    if (!values.has(KEY_HOME_FOLDER_BACKGROUND)) {
        values.put(KEY_HOME_FOLDER_BACKGROUND, JSONObject().put("type", "boolean").put("value", false))
    }
    if (!values.has(KEY_HOME_FOLDER_BACKGROUND_RADIUS)) {
        values.put(KEY_HOME_FOLDER_BACKGROUND_RADIUS, JSONObject().put("type", "int").put("value", 0))
    }
}

@Composable
internal fun HomeFolderBackgroundPreference(onChanged: () -> Unit) {
    val context = LocalContext.current
    val service by HookApplication.service.collectAsStateWithLifecycle()
    val store = remember(context) { HomeFolderBackgroundSettingsStore(context) }
    var settings by remember(store) { mutableStateOf(store.settings) }
    DisposableEffect(store) {
        val unsubscribe = store.observe { settings = it }
        onDispose(unsubscribe)
    }
    fun update(value: HomeFolderBackgroundSettings) {
        if (store.update(service, value)) onChanged()
        else Toast.makeText(context, tr("写入桌面配置失败，请检查 Root 权限",
            "写入桌面配置失败，请检查 Root 权限"), Toast.LENGTH_LONG).show()
    }
    InterfaceSwitchPreference(
        title = tr("iOS 风格文件夹背景", "iOS 风格文件夹背景"),
        summary = tr("为展开的文件夹添加圆角半透明背景。目前支持桌面 8.01.02.9239。",
            "为展开的文件夹添加圆角半透明背景。目前支持桌面 8.01.02.9239。"),
        checked = settings.enabled,
        onCheckedChange = { update(settings.copy(enabled = it)) },
    )
    if (settings.enabled) {
        ParameterIntSlide(
            tr("文件夹背景连续圆角", "文件夹背景连续圆角"), settings.radius, -64..96, defaultValue = 0,
        ) { update(settings.copy(radius = it)) }
    }
}
