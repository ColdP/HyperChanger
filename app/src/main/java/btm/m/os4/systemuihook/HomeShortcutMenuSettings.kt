// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.os4.systemuihook

import android.app.WallpaperManager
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

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.layout.Column

private const val PREFIX = "home_shortcut_menu_"
private const val GLASS = PREFIX + "glass_"
private const val COLOR_SYSTEM = 0
private const val COLOR_AUTO = 1
private const val COLOR_LIGHT = 2
private const val COLOR_DARK = 3
// Android's HINT_SUPPORTS_DARK_TEXT, also used by DockMaterialProvider.
private const val SUPPORTS_DARK_TEXT = 1

internal data class HomeShortcutMenuSettings(
    val blur: Int = 0,
    val dim: Int = 100,
    val material: Int = 0,
    val source: Int = 0,
    val glass: SoftGlassSettings = SoftGlassSettings().resetParameters(),
    val colorMode: Int = 0,
)

internal data class ShortcutMenuNative(
    val blur: Int = 0,
    val dim: Int = 100,
    val glass: HomeGlassNativeRecord = HomeGlassNativeRecord(),
    val colorMode: Int = 0,
)

internal fun readShortcutMenu(p: SharedPreferences) = HomeShortcutMenuSettings(
    p.getInt(PREFIX + "blur", 0).coerceIn(-100, 100),
    p.getInt(PREFIX + "dim", 100).coerceIn(0, 100),
    p.getInt(PREFIX + "material", 0).coerceIn(0, 1),
    p.getInt(PREFIX + "source", 0).coerceIn(0, 2),
    readSoftGlassSettings(p, GLASS),
    p.getInt(PREFIX + "color_mode", 0).takeIf { it in 0..3 } ?: 0,
)

internal fun resolveShortcutMenu(p: SharedPreferences, context: Context? = null): ShortcutMenuNative {
    val s = readShortcutMenu(p)
    val record = when {
        s.material == 0 -> HomeGlassNativeRecord()
        s.source == 2 -> s.glass.homeNativeRecord(true)
        s.source == 1 -> resolveHomeGlassNativeSettings(p).desktop.copy(enabled = true)
        else -> readSoftGlassSettings(p).homeNativeRecord(true)
    }
    val foreground = if (s.colorMode == COLOR_AUTO) {
        val hints = runCatching {
            val app = context ?: Class.forName("android.app.ActivityThread")
                .getMethod("currentApplication").invoke(null) as? Context
            app?.getSystemService(WallpaperManager::class.java)
                ?.getWallpaperColors(WallpaperManager.FLAG_SYSTEM)?.colorHints
        }.getOrNull()
        when {
            hints == null -> COLOR_SYSTEM
            hints and SUPPORTS_DARK_TEXT != 0 -> COLOR_DARK
            else -> COLOR_LIGHT
        }
    } else s.colorMode
    return ShortcutMenuNative(s.blur, s.dim, record, foreground)
}

internal fun shortcutMenuFollowsGlobal(p: SharedPreferences): Boolean {
    val s = readShortcutMenu(p)
    return s.material == 1 && (s.source == 0 || s.source == 1 && readHomeGlassSurface(p, false).useGlobal)
}

private fun HomeShortcutMenuSettings.fields() = buildMap<String, Int> {
    put(PREFIX + "blur", blur)
    put(PREFIX + "dim", dim)
    put(PREFIX + "material", material)
    put(PREFIX + "source", source)
    put(PREFIX + "color_mode", colorMode)
    put(GLASS + "refraction_blur", glass.refractionBlur)
    softGlassParameters.forEach {
        put(GLASS + if (it.key == "edge_feather") "edge_feather_inverse" else it.key,
            glass.adjustments[it.key] ?: if (it.key == "darker") -100 else 0)
    }
}

internal fun completeShortcutMenuPreset(values: JSONObject) {
    HomeShortcutMenuSettings().fields().forEach { (key, default) ->
        val value = values.optJSONObject(key)?.optInt("value", default) ?: default
        values.put(key, JSONObject().put("type", "int").put("value", value))
    }
}

internal class ShortcutMenuStore(private val context: Context) {
    private val local = context.getSharedPreferences(REMOTE_PREFERENCE_GROUP, Context.MODE_PRIVATE)
    val settings get() = readShortcutMenu(local)

    fun observe(changed: (HomeShortcutMenuSettings) -> Unit): () -> Unit {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == null || key.startsWith(PREFIX)) changed(settings)
        }
        local.registerOnSharedPreferenceChangeListener(listener)
        changed(settings)
        return { local.unregisterOnSharedPreferenceChangeListener(listener) }
    }

    private fun write(p: SharedPreferences, value: HomeShortcutMenuSettings) {
        p.edit().apply { value.fields().forEach { (key, v) -> putInt(key, v) } }.apply()
    }

    fun syncRemote(service: XposedService) = write(service.getRemotePreferences(REMOTE_PREFERENCE_GROUP), settings)

    fun update(service: XposedService?, value: HomeShortcutMenuSettings): Boolean {
        write(local, value.copy(glass = value.glass.normalized()))
        runCatching { service?.let(::syncRemote) }.onFailure {
            ModuleLog.w("HyperChangerHomeRecents", "Could not sync shortcut menu remote preferences", it)
        }
        return stageHomeRecentsNativeConfig(context, readHomeRecentsSettings(local))
    }
}

@Composable
internal fun HomeShortcutMenuPage(back: () -> Unit, changed: () -> Unit) {
    val context = LocalContext.current
    val service by HookApplication.service.collectAsStateWithLifecycle()
    val store = remember(context) { ShortcutMenuStore(context) }
    var state by remember(store) { mutableStateOf(store.settings) }
    DisposableEffect(store) {
        val unsubscribe = store.observe { state = it }
        onDispose(unsubscribe)
    }
    fun save(transform: (HomeShortcutMenuSettings) -> HomeShortcutMenuSettings) {
        if (store.update(service, transform(store.settings))) changed()
        else Toast.makeText(context, tr("写入桌面配置失败，请检查 Root 权限",
            "写入桌面配置失败，请检查 Root 权限"), Toast.LENGTH_LONG).show()
    }
    AppPage(tr("长按快捷菜单", "长按快捷菜单"), back, restartScopes = setOf(ScopeApplication.DESKTOP)) { padding, scroll ->
        AppList(padding, scroll) {
            item {
                Group(tr("全屏背景", "全屏背景")) {
                    ParameterIntSlide(tr("全屏背景模糊", "全屏背景模糊"), state.blur, -100..100, "%", 0) { v ->
                        save { it.copy(blur = v) }
                    }
                    ParameterIntSlide(tr("全屏背景压暗", "全屏背景压暗"), state.dim, 0..100, "%", 100) { v ->
                        save { it.copy(dim = v) }
                    }
                }
            }
            item {
                Group(tr("菜单背景与文字", "菜单背景与文字")) {
                    OverlayDropdownPreference(
                        title = tr("图标与文字颜色模式", "图标与文字颜色模式"),
                        items = listOf(tr("系统默认", "系统默认"), tr("智能模式", "智能模式"),
                            tr("浅色模式", "浅色模式"), tr("深色模式", "深色模式")),
                        selectedIndex = state.colorMode,
                        onSelectedIndexChange = { v -> save { it.copy(colorMode = v) } },
                    )
                    OverlayDropdownPreference(
                        title = tr("菜单背景材质", "菜单背景材质"),
                        items = listOf(tr("系统默认", "系统默认"), tr("柔光玻璃", "柔光玻璃")),
                        selectedIndex = state.material,
                        onSelectedIndexChange = { v -> save { it.copy(material = v) } },
                    )
                    AnimatedVisibility(state.material == 1) {
                        Column {
                            OverlayDropdownPreference(
                                title = tr("柔光玻璃参数来源", "柔光玻璃参数来源"),
                                items = listOf(tr("跟随全局柔光玻璃参数", "跟随全局柔光玻璃参数"),
                                    tr("跟随桌面柔光玻璃参数", "跟随桌面柔光玻璃参数"), tr("自定义", "自定义")),
                                selectedIndex = state.source,
                                onSelectedIndexChange = { v -> save { it.copy(source = v) } },
                            )
                            AnimatedVisibility(state.source == 2) {
                                SoftGlassMaterialSliders(state.glass, includeBackdrop = false) { transform ->
                                    save { it.copy(glass = transform(it.glass)) }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
