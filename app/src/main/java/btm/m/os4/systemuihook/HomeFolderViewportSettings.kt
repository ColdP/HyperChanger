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

private const val KEY_EDGE_BLUR = "home_folder_vertical_edge_blur"

internal data class HomeFolderViewportSettings(
    val fullscreenBlur: Int = 0,
    val edgeBlur: Boolean = false,
)

internal fun readHomeFolderViewport(preferences: SharedPreferences) = HomeFolderViewportSettings(
    fullscreenBlur = readHomeFolderFullscreenBlur(preferences),
    edgeBlur = preferences.getBoolean(KEY_EDGE_BLUR, false),
)

internal class HomeFolderViewportSettingsStore(private val context: Context) {
    private val local = context.getSharedPreferences(REMOTE_PREFERENCE_GROUP, Context.MODE_PRIVATE)
    val settings get() = readHomeFolderViewport(local)

    fun observe(onChanged: (HomeFolderViewportSettings) -> Unit): () -> Unit {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == null || key == KEY_HOME_FOLDER_FULLSCREEN_BLUR || key == KEY_EDGE_BLUR) onChanged(settings)
        }
        local.registerOnSharedPreferenceChangeListener(listener)
        onChanged(settings)
        return { local.unregisterOnSharedPreferenceChangeListener(listener) }
    }

    fun syncRemote(service: XposedService) {
        write(service.getRemotePreferences(REMOTE_PREFERENCE_GROUP), settings)
    }

    fun update(service: XposedService?, settings: HomeFolderViewportSettings): Boolean {
        write(local, settings)
        service?.let { syncRemote(it) }
        return stageHomeRecentsNativeConfig(context, readHomeRecentsSettings(local))
    }

    private fun write(preferences: SharedPreferences, settings: HomeFolderViewportSettings) {
        preferences.edit()
            .putHomeFolderFullscreenBlur(settings.fullscreenBlur)
            .putBoolean(KEY_EDGE_BLUR, settings.edgeBlur)
            .apply()
    }
}

internal fun completeHomeFolderViewportPreset(values: JSONObject) {
    // Old presets may still contain these keys. Drop them on export, preview and import.
    values.remove("home_folder_nine_item_paging")
    values.remove("home_folder_ios_background")
    values.remove("home_folder_ios_background_radius")
    values.remove("home_folder_ios_background_scale")
    completeHomeFolderFullscreenBlurPreset(values)
    if (!values.has(KEY_EDGE_BLUR)) {
        values.put(KEY_EDGE_BLUR, JSONObject().put("type", "boolean").put("value", false))
    }
}

@Composable
internal fun HomeFolderViewportPreferences(onChanged: () -> Unit) {
    val context = LocalContext.current
    val service by HookApplication.service.collectAsStateWithLifecycle()
    val store = remember(context) { HomeFolderViewportSettingsStore(context) }
    var settings by remember(store) { mutableStateOf(store.settings) }
    DisposableEffect(store) {
        val unsubscribe = store.observe { settings = it }
        onDispose(unsubscribe)
    }
    fun update(value: HomeFolderViewportSettings) {
        if (store.update(service, value)) onChanged()
        else Toast.makeText(context, tr("写入桌面配置失败，请检查 Root 权限",
            "写入桌面配置失败，请检查 Root 权限"), Toast.LENGTH_LONG).show()
    }
    ParameterIntSlide(
        tr("文件夹全屏模糊", "文件夹全屏模糊"), settings.fullscreenBlur,
        homeFolderFullscreenBlurRange, defaultValue = 0,
    ) { update(settings.copy(fullscreenBlur = it)) }
    InterfaceSwitchPreference(
        title = tr("文件夹上下边缘渐进模糊", "文件夹上下边缘渐进模糊"),
        summary = tr("文件夹内容超出一屏时，图标和文字会在上下边缘逐渐模糊并淡出。",
            "文件夹内容超出一屏时，图标和文字会在上下边缘逐渐模糊并淡出。"),
        checked = settings.edgeBlur,
        onCheckedChange = { update(settings.copy(edgeBlur = it)) },
    )
}
