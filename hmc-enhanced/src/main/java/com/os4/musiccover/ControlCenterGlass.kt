// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 Lewewe (HyperMusicCover-Enhanced, https://github.com/Lewewe/HyperMusicCover-Enhanced)
// Developed with the assistance of Anthropic Claude.
package com.os4.musiccover

import android.view.View
import java.lang.reflect.Method
import java.util.WeakHashMap

/**
 * Liquid glass for the control center and the volume panel. The plugin dresses every tile, card and
 * slider through one method, so the glass goes on right after it. A tile that is on keeps its colour.
 */
internal object ControlCenterGlass {
    /** How each view was last dressed, to do it again when a switch changes. Without the view itself. */
    private class Dressed(val method: Method, val args: Array<Any?>)

    private val dressed = WeakHashMap<View, Dressed>()
    private var installed = false

    @JvmStatic fun install(loader: ClassLoader) {
        if (installed) return
        runCatching {
            val style = Xp.findClass("miui.systemui.util.MiBackgroundStyle", loader)
            val token = Xp.findClass("miui.systemui.util.BionicsToken", loader)
            val self = style.getField("INSTANCE").get(null)!!
            fun tokens(vararg names: String) = names.map { Xp.callMethod(self, "get${it}_GLASS_TOKEN") }
            val off = tokens("DEFAULT", "RESTRICTED")
            val slider = tokens("BRIGHTNESS_WINDOW")
            val volume = tokens("VOLUMPANEL_COLLAPSED_CLOSED", "VOLUMPANEL_COLLAPSED_OPEN", "VOLUMPANEL_EXPAND")
            style.declaredMethods.filter { it.name == "setMiBackgroundStyle" }.forEach { method ->
                val types = method.parameterTypes
                val at = types.indices.filter { types[it] == token }
                // The shorter ones with two tokens only call the longest.
                if (at.isEmpty() || at.size == 2 && types.size != LONGEST) return@forEach
                method.isAccessible = true
                Xp.hook(method) { chain ->
                    val view = chain.args.firstOrNull { it is View } as? View
                    if (view == null || view.javaClass.name.contains("dynamicisland")) return@hook chain.proceed()
                    dressed[view] = Dressed(method, chain.args.toTypedArray().also { it[it.indexOf(view)] = null })
                    // From one look to another by a progress: the nearer one counts.
                    val progress = chain.args.firstOrNull { it is Float } as? Float ?: 0f
                    val look = chain.args[if (at.size == 2 && progress >= .5f) at[1] else at[0]]
                    val key = when {
                        volume.any { it === look } -> "volume"
                        slider.any { it === look } -> "cc_sliders"
                        off.none { it === look } -> null
                        idOf(view).startsWith("progress") -> "cc_sliders"
                        else -> "cc_tiles"
                    }
                    val glass = key != null && SystemLiquidGlass.on(key)
                    if (!glass && SystemLiquidGlass.isWorn(view)) {
                        SystemLiquidGlass.unwear(view)
                        call(view, "setMiViewBlurMode", 1)
                    }
                    val result = chain.proceed()
                    if (glass) {
                        call(view, "setMiViewMaterialType", 0)
                        call(view, "setMiViewBlurMode", 0)
                        call(view, "clearMiBackgroundBlendColor")
                        SystemLiquidGlass.keep(view, key!!)
                    }
                    result
                }
            }
            installed = true
        }.onFailure { Xp.w("MCGlass: control center unavailable: $it") }
    }

    /** After a switch or a slider changed. */
    fun changed() {
        for ((view, last) in dressed.entries.map { it.key to it.value }) runCatching {
            val args = last.args.copyOf()
            args[last.method.parameterTypes.indexOf(View::class.java)] = view
            last.method.invoke(null, *args)
        }.onFailure { Xp.w("MCGlass: could not dress again: $it") }
        SystemLiquidGlass.redrawShade()
    }

    private fun idOf(view: View) =
        runCatching { view.resources.getResourceEntryName(view.id) }.getOrDefault("")

    private fun call(view: View, name: String, vararg values: Int) = runCatching {
        View::class.java.getMethod(name, *Array(values.size) { Int::class.javaPrimitiveType })
            .invoke(view, *values.toTypedArray())
    }

    private const val LONGEST = 11
}
