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

private const val KEY_PAGING = "home_folder_nine_item_paging"
private const val KEY_EDGE_BLUR = "home_folder_vertical_edge_blur"

internal data class HomeFolderViewportSettings(
    val paging: Boolean = false,
    val edgeBlur: Boolean = false,
)

internal fun readHomeFolderViewport(preferences: SharedPreferences) = HomeFolderViewportSettings(
    paging = preferences.getBoolean(KEY_PAGING, false),
    edgeBlur = preferences.getBoolean(KEY_EDGE_BLUR, false),
)

internal class HomeFolderViewportSettingsStore(private val context: Context) {
    private val local = context.getSharedPreferences(REMOTE_PREFERENCE_GROUP, Context.MODE_PRIVATE)
    val settings get() = readHomeFolderViewport(local)

    fun observe(onChanged: (HomeFolderViewportSettings) -> Unit): () -> Unit {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == null || key == KEY_PAGING || key == KEY_EDGE_BLUR) onChanged(settings)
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
            .putBoolean(KEY_PAGING, settings.paging)
            .putBoolean(KEY_EDGE_BLUR, settings.edgeBlur)
            .apply()
    }
}

internal fun completeHomeFolderViewportPreset(values: JSONObject) {
    for (key in listOf(KEY_PAGING, KEY_EDGE_BLUR)) {
        if (!values.has(key)) {
            values.put(key, JSONObject().put("type", "boolean").put("value", false))
        }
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
    InterfaceSwitchPreference(
        title = tr("文件夹每页 9 个应用", "文件夹每页 9 个应用"),
        summary = tr("竖屏三列文件夹采用九宫格布局，左右滑动整页切换。适用于桌面 8.01.02.9239。",
            "竖屏三列文件夹采用九宫格布局，左右滑动整页切换。适用于桌面 8.01.02.9239。"),
        checked = settings.paging,
        onCheckedChange = { update(settings.copy(paging = it)) },
    )
    InterfaceSwitchPreference(
        title = tr("文件夹上下边缘渐进模糊", "文件夹上下边缘渐进模糊"),
        summary = tr("纵向滚动时，图标和文字越靠近上下裁切边缘越模糊。有无文件夹背景均可使用。",
            "纵向滚动时，图标和文字越靠近上下裁切边缘越模糊。有无文件夹背景均可使用。"),
        checked = settings.edgeBlur,
        onCheckedChange = { update(settings.copy(edgeBlur = it)) },
    )
}
