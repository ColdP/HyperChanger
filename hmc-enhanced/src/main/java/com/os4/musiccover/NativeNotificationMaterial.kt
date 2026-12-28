// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 Lewewe (HyperMusicCover-Enhanced, https://github.com/Lewewe/HyperMusicCover-Enhanced)
// Developed with the assistance of OpenAI Codex.
package com.os4.musiccover

import android.graphics.Canvas
import android.view.View
import java.lang.reflect.Method
import java.util.WeakHashMap

/** Ask the OEM binder to select today's material, not replay a previous shade/AOD effect. */
internal object NativeNotificationMaterial {
    private class Binding(val method: Method, val args: Array<Any?>) {
        var refreshes = 0
    }
    private val bindings = WeakHashMap<View, Binding>()
    private val blendColors = WeakHashMap<View, IntArray>()
    private val blendFactors = WeakHashMap<View, Float>()
    private var blendSetter: Method? = null
    private var refreshing = false

    fun install(loader: ClassLoader) {
        runCatching {
            val compat = Xp.findClass("com.miui.systemui.util.MiBlurCompat", loader)
            blendSetter = compat.getDeclaredMethod("setMiBackgroundBlendColors",
                View::class.java, IntArray::class.java, Float::class.javaPrimitiveType).apply { isAccessible = true }
            val util = Xp.findClass("com.android.systemui.statusbar.notification.utils.NotificationUtil", loader)
            Xp.hookAll(util, "applyElementViewBlend") { chain ->
                val bg = chain.args.filterIsInstance<View>().firstOrNull()
                val colors = chain.args.filterIsInstance<IntArray>().firstOrNull()
                val result = chain.proceed()
                if (bg != null && colors != null && bg.javaClass.name.contains("NotificationBackgroundView")) {
                    // Record the current OEM palette and blend modes, not the pill's tint.
                    blendColors[bg] = colors.copyOf()
                    blendFactors.remove(bg)
                }
                result
            }
        }.onFailure { Xp.w("MCNativeMaterial: blend capture unavailable: $it") }
        runCatching {
            val binder = Xp.findClass(
                "com.android.systemui.statusbar.notification.style.view.ExpandableNotificationRowViewBinder", loader)
            val name = "bindInternal\$updateEffect"
            val method = binder.declaredMethods.first { it.name == name && it.parameterTypes.size == 5 }
                .apply { isAccessible = true }
            Xp.hookAll(binder, name) { chain ->
                val row = chain.args.getOrNull(1) as? View
                if (!refreshing && row != null) {
                    val args = chain.args.toTypedArray()
                    // Do not retain the row itself through a weak map's value. These native
                    // interactor and key/effect refs contain state rather than the row.
                    args[1] = null
                    bindings[row] = Binding(method, args)
                }
                val result = chain.proceed()
                if (row != null) row.post { glass(row, chain.args.getOrNull(0)) }
                result
            }
        }.onFailure { Xp.w("MCNativeMaterial: native binder unavailable: $it") }
        runCatching {
            val bg = Xp.findClass("com.android.systemui.statusbar.notification.row.NotificationBackgroundView", loader)
            Xp.hookAll(bg, "onDraw") { chain ->
                val view = chain.thisObject as View
                if (SystemLiquidGlass.isWorn(view)) {
                    SystemLiquidGlass.paint(view, chain.args[0] as Canvas)
                    null
                } else chain.proceed()
            }
        }.onFailure { Xp.w("MCNativeMaterial: background draw unavailable: $it") }
    }

    private fun onKeyguard(interactor: Any?): Boolean = runCatching {
        val lazy = Xp.getObjectField(interactor!!, "materialViewState\$delegate")
        val state = Xp.callMethod(Xp.callMethod(lazy, "getValue"), "getValue")
        Xp.getObjectField(state, "isShowingKeyguardNotification") as Boolean
    }.getOrDefault(false)

    /** After the OEM dressed a row: its card in liquid glass, on the lock screen or in the shade. */
    private fun glass(row: View, interactor: Any?) {
        val bg = runCatching { Xp.getObjectField(row, "mBackgroundNormal") as View }.getOrNull()
        if (bg == null) return
        // The two places look at different pictures, and have a switch each.
        val key = if (onKeyguard(interactor)) "notification" else "shade_cards"
        if (SystemLiquidGlass.on(key)) {
            fun call(name: String, vararg values: Int) = runCatching {
                View::class.java.getMethod(name, *Array(values.size) { Int::class.javaPrimitiveType })
                    .invoke(bg, *values.toTypedArray())
            }
            call("setMiViewMaterialType", 0)
            call("setMiGlassBlurRadius", 0, 0)
            call("clearMiBackgroundBlendColor")
            call("setMiViewBlurMode", 0)
            if (!SystemLiquidGlass.isWearing(bg, key)) {
                SystemLiquidGlass.wear(bg, key, 24 * bg.resources.displayMetrics.density,
                    background = false)
            }
        } else if (SystemLiquidGlass.isWorn(bg)) {
            SystemLiquidGlass.unwear(bg)
            bg.invalidate()
        }
    }

    /** A switch changed: have the OEM dress every known row again. */
    fun refreshAll() {
        bindings.keys.toList().forEach { row -> row.post { restore(row) } }
    }

    /** The OEM API scales each blend colour's alpha while preserving its RGB and blend mode. */
    fun fadeBlend(view: View, amount: Float) {
        val colors = blendColors[view] ?: return
        val setter = blendSetter ?: return
        val factor = amount.coerceIn(0f, 1f)
        if (blendFactors[view] == factor) return
        runCatching {
            setter.invoke(null, view, colors, factor)
            blendFactors[view] = factor
        }.onFailure { Xp.w("MCNativeMaterial: blend fade failed: $it") }
    }

    /** Re-evaluate native keyguard/night/glass state only at ownership boundaries. */
    fun restore(row: View): Boolean {
        if (refreshing || MiniPlayerScene.aodActive || !row.isAttachedToWindow) return false
        val binding = bindings[row] ?: return false
        val key = binding.args[2] ?: return false
        val oldKey = runCatching { Xp.getObjectField(key, "element") }.getOrNull()
        refreshing = true
        return try {
            // Clear only the binder's EffectKey cache. Its normal update then computes
            // the appropriate material from the current platform flows and theme context.
            Xp.setObjectField(key, "element", null)
            val args = binding.args.copyOf().also { it[1] = row }
            binding.method.invoke(null, *args)
            binding.refreshes++
            true
        } catch (error: Throwable) {
            runCatching { Xp.setObjectField(key, "element", oldKey) }
            Xp.w("MCNativeMaterial: native row rebind failed: $error")
            false
        } finally { refreshing = false }
    }

    fun describe(row: View): String {
        val binding = bindings[row]
        val keyguard = runCatching {
            val interactor = binding?.args?.get(0) ?: return@runCatching null
            val lazy = Xp.getObjectField(interactor, "materialViewState\$delegate")
            val flow = Xp.callMethod(lazy, "getValue")
            val state = Xp.callMethod(flow, "getValue")
            Xp.getObjectField(state, "isShowingKeyguardNotification")
        }.getOrNull()
        val bg = runCatching { Xp.getObjectField(row, "mBackgroundNormal") as? View }.getOrNull()
        return "refresh=${binding?.refreshes}/keyguard=$keyguard" +
            "/blend=${bg?.let { blendColors[it]?.size }}/${bg?.let { blendFactors[it] }}"
    }
}
