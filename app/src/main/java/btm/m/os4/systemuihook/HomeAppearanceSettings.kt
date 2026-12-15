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

import java.util.Locale
import kotlin.math.roundToInt

private const val ICON = "home_icon_size_tenths"
private const val RADIUS = "home_recents_radius_percent"
private const val BLUR = "home_recents_blur_percent"
private val limits = mapOf(ICON to 1000, RADIUS to 100, BLUR to 100)

internal data class HomeAppearanceSettings(
    val iconTenths: Int = 0,
    val radius: Int = 0,
    val blur: Int = 0,
)

internal fun readHomeAppearance(p: SharedPreferences) = HomeAppearanceSettings(
    p.getInt(ICON, 0).coerceIn(-1000, 1000),
    p.getInt(RADIUS, 0).coerceIn(-100, 100),
    p.getInt(BLUR, 0).coerceIn(-100, 100),
)

internal class HomeAppearanceStore(private val context: Context) {
    private val local = context.getSharedPreferences(REMOTE_PREFERENCE_GROUP, Context.MODE_PRIVATE)
    val settings get() = readHomeAppearance(local)

    fun observe(changed: (HomeAppearanceSettings) -> Unit): () -> Unit {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == null || key in limits) changed(settings)
        }
        local.registerOnSharedPreferenceChangeListener(listener)
        changed(settings)
        return { local.unregisterOnSharedPreferenceChangeListener(listener) }
    }

    fun syncRemote(service: XposedService) {
        val value = settings
        service.getRemotePreferences(REMOTE_PREFERENCE_GROUP).edit()
            .putInt(ICON, value.iconTenths).putInt(RADIUS, value.radius)
            .putInt(BLUR, value.blur).apply()
    }

    fun update(service: XposedService?, key: String, value: Int): Boolean {
        val limit = limits.getValue(key)
        local.edit().putInt(key, value.coerceIn(-limit, limit)).apply()
        service?.let(::syncRemote)
        return stageHomeRecentsNativeConfig(context, readHomeRecentsSettings(local))
    }
}

internal fun completeHomeAppearancePreset(values: JSONObject) {
    limits.forEach { (key, limit) ->
        val value = values.optJSONObject(key)?.optInt("value", 0) ?: 0
        values.put(key, JSONObject().put("type", "int").put("value", value.coerceIn(-limit, limit)))
    }
}

@Composable
internal fun HomeAppearancePreferences(icons: Boolean, onChanged: () -> Unit) {
    val context = LocalContext.current
    val service by HookApplication.service.collectAsStateWithLifecycle()
    val store = remember(context) { HomeAppearanceStore(context) }
    var settings by remember(store) { mutableStateOf(store.settings) }
    DisposableEffect(store) {
        val unsubscribe = store.observe { settings = it }
        onDispose(unsubscribe)
    }
    fun save(key: String, value: Int) {
        if (store.update(service, key, value)) onChanged()
        else Toast.makeText(context, tr("写入桌面配置失败，请检查 Root 权限",
            "写入桌面配置失败，请检查 Root 权限"), Toast.LENGTH_LONG).show()
    }
    if (icons) {
        AppearanceSlider(tr("自定义图标尺寸", "自定义图标尺寸"), settings.iconTenths, 10) { save(ICON, it) }
    } else {
        AppearanceSlider(tr("多任务卡片圆角", "多任务卡片圆角"), settings.radius) { save(RADIUS, it) }
        AppearanceSlider(tr("多任务背景模糊", "多任务背景模糊"), settings.blur) { save(BLUR, it) }
    }
}

@Composable
private fun AppearanceSlider(title: String, value: Int, units: Int = 1, save: (Int) -> Unit) {
    var current by remember(value) { mutableStateOf(value) }
    val percent = current.toFloat() / units
    EditableSliderPreference(
        title = title,
        value = percent,
        valueText = if (units == 10) String.format(Locale.US, tr("%.1f%%", "%.1f%%"), percent)
            else String.format(Locale.US, tr("%d%%", "%d%%"), current),
        valueRange = -100f..100f,
        steps = 200 * units - 1,
        defaultValue = 0f,
        onValueChange = { current = (it * units).roundToInt().coerceIn(-100 * units, 100 * units) },
        onValueChangeFinished = { if (current != value) save(current) },
    )
}
