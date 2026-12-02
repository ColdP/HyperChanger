// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.os4.systemuihook

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import io.github.libxposed.service.XposedService
import org.json.JSONObject
import top.yukonga.miuix.kmp.blur.Backdrop as MiuixBackdrop
import top.yukonga.miuix.kmp.material.GlassMaterial

internal enum class AppGlassMaterial(val id: String, val labelKey: String, val label: String) {
    GLASS("glass", "app_glass_material_glass", "Glass"),
    HYPER_OS_GLASS("hyper_os_glass", "app_glass_material_hyper_os_glass", "HyperOS Glass");

    companion object {
        fun fromPreference(value: String?) = entries.firstOrNull { it.id == value } ?: GLASS
    }
}

/** App-only glass material preference stays outside HookSettings and its serialization. */
internal object AppGlassMaterialSettings {
    const val KEY = "app_glass_material"

    fun load(p: SharedPreferences) = AppGlassMaterial.fromPreference(p.getString(KEY, null))

    fun save(p: SharedPreferences, service: XposedService?, material: AppGlassMaterial) {
        write(p, material)
        service?.getRemotePreferences(REMOTE_PREFERENCE_GROUP)?.let { write(it, material) }
    }

    fun sync(local: SharedPreferences, remote: SharedPreferences) {
        val material = load(if (local.contains(KEY)) local else remote)
        write(local, material)
        write(remote, material)
    }

    private fun write(p: SharedPreferences, material: AppGlassMaterial) {
        p.edit().putString(KEY, material.id).apply()
    }
}

internal val LocalAppGlassMaterial = staticCompositionLocalOf { AppGlassMaterial.GLASS }
internal val LocalMiuixBackdrop = compositionLocalOf<MiuixBackdrop?> { null }

@Composable
@ReadOnlyComposable
internal fun isHyperOsGlassEnabled(): Boolean =
    LocalAppGlassMaterial.current == AppGlassMaterial.HYPER_OS_GLASS

@Composable
internal fun GlassMaterial.translucentHyperGlass(
    blurScale: Float = 0.5f,
    opacityScale: Float = 0.5f,
): GlassMaterial = remember(this, blurScale, opacityScale) {
    val alphaFactor = opacityScale.coerceIn(0f, 1f)
    copy(
        blurRadius = blurRadius * blurScale.coerceIn(0f, 1f),
        first = first.copy(color = first.color.copy(alpha = (first.color.alpha * alphaFactor).coerceIn(0f, 1f))),
        second = second?.let { it.copy(color = it.color.copy(alpha = (it.color.alpha * alphaFactor).coerceIn(0f, 1f))) },
        third = third?.let { it.copy(color = it.color.copy(alpha = (it.color.alpha * alphaFactor).coerceIn(0f, 1f))) },
    )
}

@Composable
internal fun rememberAppGlassMaterial(): AppGlassMaterial {
    val context = LocalContext.current
    val p = remember(context) { context.getSharedPreferences(REMOTE_PREFERENCE_GROUP, Context.MODE_PRIVATE) }
    var material by remember(p) { mutableStateOf(AppGlassMaterialSettings.load(p)) }
    DisposableEffect(p) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == null || key == AppGlassMaterialSettings.KEY) material = AppGlassMaterialSettings.load(p)
        }
        p.registerOnSharedPreferenceChangeListener(listener)
        material = AppGlassMaterialSettings.load(p)
        onDispose { p.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    return material
}

@Composable
internal fun AppGlassMaterialPreference(service: XposedService?) {
    val context = LocalContext.current
    OverlayDropdownPreference(
        title = tr("appGlassMaterial", "材质"),
        items = AppGlassMaterial.entries.map { tr(it.labelKey, it.label) },
        selectedIndex = LocalAppGlassMaterial.current.ordinal,
        onSelectedIndexChange = { index ->
            AppGlassMaterialSettings.save(
                context.getSharedPreferences(REMOTE_PREFERENCE_GROUP, Context.MODE_PRIVATE),
                service,
                AppGlassMaterial.entries[index],
            )
        },
    )
}

internal fun completeAppGlassMaterialPreset(values: JSONObject) {
    val key = AppGlassMaterialSettings.KEY
    if (!values.has(key)) {
        values.put(key, JSONObject().put("type", "string").put("value", AppGlassMaterial.GLASS.id))
    } else {
        val encoded = values.getJSONObject(key)
        require(encoded.getString("type") == "string" && encoded.get("value") is String)
        require(AppGlassMaterial.entries.any { it.id == encoded.getString("value") })
    }
}
