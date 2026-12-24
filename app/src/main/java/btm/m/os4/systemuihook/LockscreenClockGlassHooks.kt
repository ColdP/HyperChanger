// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 btm_m
package btm.m.os4.systemuihook

import android.content.SharedPreferences
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import io.github.libxposed.api.XposedInterface.ExceptionMode
import java.lang.reflect.Array as ReflectArray
import java.lang.reflect.Method
import java.lang.reflect.Modifier

internal const val CLOCK_GLASS_LIMIT_KEY = "remove_clock_material_limit"
internal const val CLOCK_EFFECT_GLASS = 5
internal const val CLOCK_EFFECT_GRADIENT_GLASS = 6
internal fun isClockGlass(effect: Any?) = effect == CLOCK_EFFECT_GLASS || effect == CLOCK_EFFECT_GRADIENT_GLASS

private const val EDITOR = "com.miui.keyguard.editor"
// The adapter requires a valid resource before binding. Only its own new item gets relabeled.
private const val GRADIENT_TITLE = android.R.string.untitled

internal class LockscreenClockGlassHooks(private val module: HyperSystemUiModule) {
    private val installed = mutableSetOf<Method>()

    @Synchronized
    fun install(loader: ClassLoader, prefs: SharedPreferences, editor: Boolean) {
        if (!ModuleSafetyRuntime.allows(SafetySection.LOCKSCREEN)) return
        fun enabled() = prefs.getBoolean(CLOCK_GLASS_LIMIT_KEY, false)
        part("clock rendering") {
            ClockGlassRenderer(loader) {
                HookModuleLogger.log(module, ModuleLog.WARN, "ClockGlass", "Cannot apply clock glass", it)
            }.install(::enabled, ::bind)
        }
        if (!editor) return
        part("clock style changes") {
            val template = loader.loadClass("$EDITOR.edit.base.BaseTemplateView")
            val clock = loader.loadClass("$EDITOR.edit.base.BaseClockView")
            val adjust = template.declaredMethods.single {
                it.name in setOf("adjustClockEffect", "hyr", "c") && it.returnType == Integer.TYPE &&
                    it.parameterTypes.contentEquals(arrayOf(Integer.TYPE, String::class.java, clock))
            }
            bind(adjust) { chain ->
                val id = chain.getArg(0)
                if (enabled() && isClockGlass(id)) id else chain.proceed()
            }
        }
        part("doodle material") { installDoodle(loader, ::enabled) }
        part("clock effect picker") {
            val picker = loader.loadClass("$EDITOR.view.FontFilterView")
            val filters = ClockFilterRows(loader)
            val adapter = loader.loadClass("$EDITOR.homepage.view.adapter.FontFilterTitleAdapter")
            val holder = loader.loadClass("$EDITOR.homepage.view.adapter.FilterTitleViewHolder")
            val titles = adapter.declaredFields.single { it.type == List::class.java }.apply { isAccessible = true }
            val item = holder.getField("itemView")
            val onBind = adapter.declaredMethods.single {
                it.parameterTypes.contentEquals(arrayOf(holder, Integer.TYPE)) && it.returnType == Void.TYPE
            }
            bind(onBind) { chain ->
                val result = chain.proceed()
                runCatching {
                    val list = titles.get(chain.thisObject) as List<*>
                    if (list.getOrNull(chain.getArg(1) as Int) == GRADIENT_TITLE) {
                        val button = findButton(item.get(chain.getArg(0)) as View) ?: return@runCatching
                        button.text = UnlockIslandRuntime.tr(button.context, "clock_gradient_glass", "渐变玻璃")
                        button.maxLines = 1
                        button.setAutoSizeTextTypeUniformWithConfiguration(9, 14, 1, android.util.TypedValue.COMPLEX_UNIT_SP)
                    }
                }
                result
            }
            picker.declaredMethods.filter {
                (it.name == "setFontFilterData" && it.parameterCount == 8 ||
                    it.name == "resetFontFilterData" && it.parameterCount == 2) &&
                    it.parameterTypes[0] == filters.filter
            }.forEach { method ->
                bind(method) { chain ->
                    if (!enabled()) return@bind chain.proceed()
                    val expanded = runCatching { filters.expand(chain.getArg(0)!!) }.onFailure {
                        HookModuleLogger.log(module, ModuleLog.WARN, "ClockGlass", "Cannot extend clock filters", it)
                    }.getOrNull() ?: return@bind chain.proceed()
                    val args = chain.args.toTypedArray()
                    args[0] = expanded
                    if (args.size == 8) args[4] = false
                    chain.proceed(args)
                }
            }
        }
    }

    // The doodle handler normally copies only foreground and decoration colors.
    private fun installDoodle(loader: ClassLoader, enabled: () -> Boolean) {
        val handler = loader.loadClass("$EDITOR.edit.color.handler.DoodleColorPickHandler")
        val data = loader.loadClass("$EDITOR.edit.color.ColorSelectBean")
        val doodle = loader.loadClass("$EDITOR.edit.doodleclock.DoodleTemplateView")
        val config = loader.loadClass("$EDITOR.data.bean.TemplateConfig")
        val clock = loader.loadClass("com.miui.clock.module.ClockBean")
        val getEffect = clock.getMethod("getClockEffect")
        val setEffect = clock.getMethod("setClockEffect", Integer.TYPE)
        val select = handler.declaredMethods.single {
            it.name in setOf("onColorSelected", "n7h") && it.parameterTypes.contentEquals(arrayOf(data))
        }
        val theme = select.name == "n7h"
        val getBean = handler.superclass.getDeclaredMethod(if (theme) "q" else "getClockBean").apply { isAccessible = true }
        val filterId = data.getMethod(if (theme) "s" else "getFontFilterId")
        val current = doodle.superclass.getDeclaredMethod("getCurrentClockBean").apply { isAccessible = true }
        val info = config.getMethod("getClockInfo")
        val savedEffect = info.returnType.getMethod("getClockEffect")
        fun sync(bean: Any, effect: Any?) {
            if (isClockGlass(effect) || isClockGlass(getEffect.invoke(bean))) setEffect.invoke(bean, effect)
        }
        bind(select) { chain ->
            if (enabled()) runCatching { sync(getBean.invoke(chain.thisObject), filterId.invoke(chain.getArg(0))) }
            chain.proceed()
        }
        val init = doodle.declaredMethods.single {
            it.name in setOf("initTemplateBean", "u", "bo") && it.parameterTypes.contentEquals(arrayOf(config))
        }
        bind(init) { chain ->
            if (enabled()) runCatching {
                sync(current.invoke(chain.thisObject), savedEffect.invoke(info.invoke(chain.getArg(0))))
            }
            chain.proceed()
        }
    }

    private fun findButton(view: View): Button? {
        if (view is Button) return view
        if (view is ViewGroup) for (index in 0 until view.childCount) {
            findButton(view.getChildAt(index))?.let { return it }
        }
        return null
    }

    private fun part(name: String, action: () -> Unit) {
        runCatching(action).onFailure {
            HookModuleLogger.log(module, ModuleLog.WARN, "ClockGlass", "Cannot install $name", it)
        }
    }

    private fun bind(method: Method, callback: (io.github.libxposed.api.XposedInterface.Chain) -> Any?) {
        if (method in installed) return
        method.isAccessible = true
        module.hookDeoptimized(method).setExceptionMode(ExceptionMode.PROTECTIVE)
            .setId("clock-glass-" + method.name).intercept { chain -> callback(chain) }
        installed.add(method)
    }
}

/** Build picker-local arrays. MIUI uses the visible title index to address both color rows. */
private class ClockFilterRows(loader: ClassLoader) {
    val filter = loader.loadClass("$EDITOR.data.preset.FontFilter")
    private val group = loader.loadClass("$EDITOR.data.preset.FilterGroup")
    private val color = loader.loadClass("$EDITOR.data.preset.FilterColor")
    private val theme = filter.methods.none { it.name == "getFilterGroups" }
    private val rows = filter.getMethod(if (theme) "s" else "getFilterGroups")
    private val targets = filter.getMethod(if (theme) "x2" else "getTargetTitleResId")
    private val mutable = filter.getMethod(if (theme) "ld6" else "getTargetMutable")
    private val different = filter.getMethod(if (theme) "p" else "getSupportDifferentColor")
    private val id = group.getMethod(if (theme) "s" else "getFilterId")
    private val supported = group.getMethod(if (theme) "x2" else "isSupport")
    private val colors = group.getMethod(if (theme) "y" else "getColorData")
    private val newFilter = filter.declaredConstructors.single { it.parameterCount == 3 }
    private val newGroup = group.declaredConstructors.single { it.parameterCount == 5 }
    private val copyColor = color.declaredMethods.single {
        Modifier.isStatic(it.modifiers) && it.returnType == color && it.parameterCount == 10
    }
    private val glassTitle = loader.loadClass("$EDITOR.R\$string")
        .getField(if (theme) "x0c" else "kg_font_filter_group_label_glass").getInt(null)
    private val defaultFilter = loader.loadClass("$EDITOR.data.preset.FontFilterKt")
        .getMethod(if (theme) "n5r1" else "getALL_IN_ONE_FONT_FILTER")

    private fun newEffect(base: Any, effect: Int, title: Int): Any {
        val palette = colors.invoke(base) as Array<*>
        val copy = ReflectArray.newInstance(color, palette.size)
        for ((index, entry) in palette.withIndex()) {
            ReflectArray.set(copy, index, copyColor.invoke(null, entry, 0, 0, 0, 0, 0, false, false, 127, null))
        }
        return newGroup.newInstance(effect, title, copy, true, true)
    }

    fun expand(input: Any): Any? {
        val source = if ((rows.invoke(input) as Array<*>).isEmpty()) defaultFilter.invoke(null) else input
        val data = rows.invoke(source) as Array<*>
        if (data.isEmpty()) return null
        val byId = data.map { row -> (row as Array<*>).filterNotNull().associateBy { id.invoke(it) as Int } }
        val order = byId.first().filterValues { supported.invoke(it) == true }.keys.toMutableList()
        if (CLOCK_EFFECT_GLASS !in order) order.add(CLOCK_EFFECT_GLASS)
        if (CLOCK_EFFECT_GRADIENT_GLASS !in order) order.add(order.indexOf(CLOCK_EFFECT_GLASS) + 1, CLOCK_EFFECT_GRADIENT_GLASS)
        val result = ReflectArray.newInstance(group, data.size, order.size)
        for ((index, row) in byId.withIndex()) {
            val base = row[CLOCK_EFFECT_GLASS] ?: row[1] ?: row[0] ?: return null
            for ((column, effect) in order.withIndex()) {
                val entry = row[effect] ?: when (effect) {
                    CLOCK_EFFECT_GLASS -> newEffect(base, effect, glassTitle)
                    CLOCK_EFFECT_GRADIENT_GLASS -> newEffect(base, effect, GRADIENT_TITLE)
                    else -> return null
                }
                ReflectArray.set(ReflectArray.get(result, index), column, entry)
            }
        }
        val expanded = newFilter.newInstance(targets.invoke(source), result, different.invoke(source))
        val flags = mutable.invoke(source) as Array<*>
        System.arraycopy(flags, 0, mutable.invoke(expanded), 0, flags.size)
        return expanded
    }
}
