// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.os4.systemuihook

import android.content.Context
import android.content.SharedPreferences
import io.github.libxposed.service.XposedService

/**
 * 收起态超级岛（小岛胶囊）柔光玻璃。
 *
 * - [KEY_SMALL_ISLAND_GLASS_ENABLED]：总开关，默认关闭，避免影响现有岛材质。
 * - [KEY_SMALL_ISLAND_GLASS_USE_GLOBAL]：默认跟随全局柔光参数；关闭后使用
 *   [SMALL_ISLAND_GLASS_PARAM_PREFIX] 下的独立参数。
 * - [KEY_SMALL_ISLAND_GLASS_MATERIAL]：`soft` 原生柔光材质（默认，稳定）；
 *   `liquid` 复用展开态液态玻璃渲染器（实验性，胶囊形变衔接需真机验证）。
 */
internal const val SMALL_ISLAND_GLASS_PREFIX = "small_island_glass_v1_"
internal const val KEY_SMALL_ISLAND_GLASS_ENABLED = "${SMALL_ISLAND_GLASS_PREFIX}enabled"
internal const val KEY_SMALL_ISLAND_GLASS_USE_GLOBAL = "${SMALL_ISLAND_GLASS_PREFIX}use_global"
internal const val KEY_SMALL_ISLAND_GLASS_MATERIAL = "${SMALL_ISLAND_GLASS_PREFIX}material"

/** 独立自定义柔光参数的命名空间，避免与总开关的 enabled 键冲突。 */
internal const val SMALL_ISLAND_GLASS_PARAM_PREFIX = "${SMALL_ISLAND_GLASS_PREFIX}param_"

internal enum class SmallIslandGlassMaterial(val prefValue: String) {
    SOFT("soft"),
    LIQUID("liquid"),
    ;

    companion object {
        fun fromPref(value: String?): SmallIslandGlassMaterial =
            entries.firstOrNull { it.prefValue == value } ?: SOFT
    }
}

internal data class SmallIslandGlassSettings(
    val enabled: Boolean = false,
    val useGlobal: Boolean = true,
    val material: SmallIslandGlassMaterial = SmallIslandGlassMaterial.SOFT,
    val glass: SoftGlassSettings = SoftGlassSettings().resetParameters(),
) {
    /** 运行时实际生效的柔光参数：跟随全局时取全局快照，否则取独立参数。 */
    fun resolvedGlass(preferences: SharedPreferences): SoftGlassSettings =
        if (useGlobal) {
            readSoftGlassSettings(preferences).copy(enabled = true)
        } else {
            glass.copy(enabled = true)
        }
}

internal fun readSmallIslandGlassSettings(p: SharedPreferences): SmallIslandGlassSettings =
    SmallIslandGlassSettings(
        enabled = p.getBoolean(KEY_SMALL_ISLAND_GLASS_ENABLED, false),
        useGlobal = p.getBoolean(KEY_SMALL_ISLAND_GLASS_USE_GLOBAL, true),
        material = SmallIslandGlassMaterial.fromPref(
            p.getString(KEY_SMALL_ISLAND_GLASS_MATERIAL, SmallIslandGlassMaterial.SOFT.prefValue),
        ),
        glass = readSoftGlassSettings(p, SMALL_ISLAND_GLASS_PARAM_PREFIX).normalized(),
    )

/** 与 [SoftGlassSettingsStore.write] 相同的键布局，但写入指定前缀，供小岛独立参数使用。 */
internal fun writeSoftGlassSettings(
    p: SharedPreferences,
    prefix: String,
    settings: SoftGlassSettings,
) {
    val s = settings.normalized()
    p.edit().apply {
        putBoolean("${prefix}enabled", s.enabled)
        putInt("${prefix}refraction_blur", s.refractionBlur)
        putInt("${prefix}blur_percent", s.backgroundBlur)
        putInt("${prefix}scale_percent", s.backgroundScale)
        putInt("${prefix}opacity_percent", s.backgroundOpacity)
        remove("${prefix}darkening_percent")
        remove("${prefix}edge_feather")
        remove("${prefix}edge_softness")
        remove("${prefix}reflection")
        listOf("element_blur", "background_blur", "element_scale", "background_scale")
            .forEach { remove("$prefix$it") }
        softGlassParameters.forEach { definition ->
            val suffix = if (definition.key == "edge_feather") "edge_feather_inverse" else definition.key
            putInt("$prefix$suffix", s.adjustments[definition.key] ?: 0)
        }
    }.apply()
}

internal class SmallIslandGlassSettingsStore(private val local: SharedPreferences) {
    constructor(context: Context) : this(
        context.getSharedPreferences(REMOTE_PREFERENCE_GROUP, Context.MODE_PRIVATE),
    )

    var settings = readSmallIslandGlassSettings(local)
        private set

    fun reload() {
        settings = readSmallIslandGlassSettings(local)
    }

    fun syncRemote(service: XposedService) {
        val remote = service.getRemotePreferences(REMOTE_PREFERENCE_GROUP)
        settings = if (remote.contains(KEY_SMALL_ISLAND_GLASS_ENABLED)) {
            readSmallIslandGlassSettings(remote)
        } else {
            readSmallIslandGlassSettings(local)
        }
        write(local)
        write(remote)
    }

    fun update(
        service: XposedService?,
        transform: (SmallIslandGlassSettings) -> SmallIslandGlassSettings,
    ) {
        settings = transform(readSmallIslandGlassSettings(local))
        write(local)
        service?.getRemotePreferences(REMOTE_PREFERENCE_GROUP)?.let(::write)
    }

    private fun write(p: SharedPreferences) {
        p.edit().apply {
            putBoolean(KEY_SMALL_ISLAND_GLASS_ENABLED, settings.enabled)
            putBoolean(KEY_SMALL_ISLAND_GLASS_USE_GLOBAL, settings.useGlobal)
            putString(KEY_SMALL_ISLAND_GLASS_MATERIAL, settings.material.prefValue)
        }.apply()
        writeSoftGlassSettings(p, SMALL_ISLAND_GLASS_PARAM_PREFIX, settings.glass)
    }
}
