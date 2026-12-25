// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 btm_m
package btm.m.os4.systemuihook

import android.content.Context
import android.graphics.Color
import android.graphics.Paint
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import io.github.libxposed.api.XposedInterface.Chain
import java.lang.ref.WeakReference
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.Collections
import java.util.WeakHashMap

/** One set of reflection handles per clock library, including the editor's plugin copy. */
internal class ClockGlassRenderer(
    loader: ClassLoader,
    private val opticsProvider: () -> ClockGlassOptics = { ClockGlassOptics() },
    private val report: (Throwable) -> Unit,
) {
    private val controller = loader.loadClass("com.miui.clock.MiuiClockController")
    private val clock = loader.loadClass("com.miui.clock.MiuiClockController\$IClockView")
    private val bean = loader.loadClass("com.miui.clock.module.ClockBean")
    private val style = loader.loadClass("com.miui.clock.module.ClockStyleInfo")
    private val type = loader.loadClass("com.miui.clock.module.ClockViewType")
    private val effects = loader.loadClass("com.miui.clock.utils.ClockEffectUtils")
    private val blur = loader.loadClass("com.miui.clock.utils.MiuiBlurUtils")
    private val device = loader.loadClass("com.miui.clock.utils.DeviceConfig")
    private val theme = style.declaredMethods.none { it.name == "convertInfoFromClockBean" }
    // Recent versions also keep mLastUpdatedClockView for minute ticks. It can still
    // refer to a previous template and must never receive the new material.
    private val rootField = controller.getDeclaredField(if (theme) "x2" else "mClockView").apply {
        check(type == clock)
        isAccessible = true
    }
    private val getStyle = clock.getMethod("getClockStyleInfo")
    private val getPart = clock.getMethod(if (theme) "kja0" else "getIClockView", type)
    private val parts = TIME_PARTS.mapNotNull { name ->
        runCatching { name to type.getField(name).get(null) }.getOrNull()
    }
    private val getEffect = bean.getMethod("getClockEffect")
    private val setEffect = style.methods.firstOrNull {
        it.name == (if (theme) "qo" else "setClockEffect") && it.parameterTypes.contentEquals(arrayOf(Integer.TYPE))
    }
    private val effectField = if (setEffect == null) style.getField("clockEffect") else null
    private val saveMode = style.methods.firstOrNull {
        it.name == (if (theme) "ch" else "isSuperSaveOpen") && it.parameterCount == 0
    }
    private val saveField = if (saveMode == null) style.getField("isSuperSaveOpen") else null
    private val newTheme = theme && device.declaredMethods.any {
        it.name == "gvn7" && it.parameterTypes.contentEquals(arrayOf(Context::class.java)) &&
            it.returnType == java.lang.Boolean.TYPE
    }
    private val contrast = device.getMethod(
        when {
            newTheme -> "gvn7"
            theme -> "jp0y"
            else -> "isHighTextContrastEnabled"
        }, Context::class.java,
    )
    private val supportsBlur = device.getMethod(
        when {
            newTheme -> "c"
            theme -> "f"
            else -> "supportBackgroundBlur"
        }, Context::class.java,
    )
    private val glass = blur.getMethod(if (theme) "o1t" else "setGlassEffectMethod", View::class.java, FloatArray::class.java)
    private val container = effects.declaredMethods.single {
        it.name == (if (theme) "zurt" else "setClockEffectsContainer") && it.parameterCount in 4..5
    }
    private fun clearMethod(name: String) = effects.getMethod(name, View::class.java, style, java.lang.Boolean.TYPE)
    private val clearGlass = clearMethod(if (theme) "n" else "clearClockEffectsView")
    private val clearContainer = clearMethod(if (theme) "zy" else "clearClockEffectsContainer")
    private val paintGlass = runCatching {
        blur.getMethod(if (theme) "nn86" else "setPaintGlassEffect", Paint::class.java, java.lang.Boolean.TYPE)
    }.getOrNull()
    private val nativePaintGlass by lazy {
        runCatching {
            blur.getDeclaredField("M_SET_GLASS_EFFECT").apply { isAccessible = true }.get(null) as? Method
        }.getOrNull()
    }

    private fun setPaintGlass(view: TextView, enabled: Boolean) {
        if (paintGlass != null) paintGlass.invoke(null, view.paint, enabled)
        else nativePaintGlass?.invoke(view.paint, enabled)
    }
    private val primary = style.getMethod(if (theme) "h" else "getBlendColor")
    private val secondary = style.getMethod(if (theme) "c" else "getSecondaryBlendColor")
    private val autoPrimary = style.getMethod(if (theme) "o" else "isAutoPrimaryColor")
    private val autoSecondary = style.getMethod(if (theme) "m" else "isAutoSecondaryColor")
    private val transparency = style.methods.firstOrNull { it.name == (if (theme) "d3" else "getGlassTransparency") && it.parameterCount == 0 }
    private val transparencyField = if (transparency == null) style.getField("glassTransparency") else null

    // ClockStyleInfo can be created on either the inflation worker or the UI thread.
    private val selections = Collections.synchronizedSet(Collections.newSetFromMap(WeakHashMap<Any, Boolean>()))
    private val applied = Collections.synchronizedMap(WeakHashMap<View, Layer>())
    private class Layer(val info: Any) {
        val members = mutableListOf<Pair<WeakReference<View>, Boolean>>()
    }

    fun install(enabled: () -> Boolean, bind: (Method, (Chain) -> Any?) -> Unit) {
        val factory = style.declaredMethods.single {
            it.name == (if (theme) "zy" else "convertInfoFromClockBean") && it.returnType == style &&
                it.parameterCount == 3 && bean in it.parameterTypes
        }
        val beanIndex = factory.parameterTypes.indexOf(bean)
        val displayIndex = factory.parameterTypes.indexOf(Integer.TYPE)
        bind(factory) { chain ->
            val info = chain.proceed()
            if (info != null && enabled()) runCatching {
                val display = chain.getArg(displayIndex) as Int
                val effect = getEffect.invoke(chain.getArg(beanIndex)) as Int
                if (display and (1 or 32) == 0 && isClockGlass(effect)) {
                    if (setEffect != null) setEffect.invoke(info, CLOCK_EFFECT_GLASS)
                    else effectField!!.setInt(info, CLOCK_EFFECT_GLASS)
                    selections.add(info)
                }
            }.onFailure(report)
            info
        }

        // Bind after the palette has been applied, including the editor's async inflation
        // callback. Clear our additions before MIUI installs a different effect on a reused view.
        for (method in controller.declaredMethods) {
            val args = method.parameterTypes
            val async = Modifier.isStatic(method.modifiers) && args.contentEquals(arrayOf(controller, View::class.java))
            val clear = method.name == (if (theme) "dr" else "clearClockBlur") && args.isEmpty()
            val refresh = when (method.name) {
                "addClockView", "t8iq", "setClockBean", "z4t", "vss1", "ec", "kz28" -> bean in args && args.size >= 2
                "setClockPalette", "bih", "o5" -> args.size == 3 && Map::class.java in args
                "resetColorOnSuperSaveChange", "m2t", "u38j" -> args.contentEquals(arrayOf(java.lang.Boolean.TYPE))
                else -> false
            }
            if (!async && !clear && !refresh) continue
            bind(method) { chain ->
                val owner = if (async) chain.getArg(0) else chain.thisObject
                if (applied.isNotEmpty()) runCatching { (rootField.get(owner) as? View)?.let(::remove) }
                val result = chain.proceed()
                if (!clear && enabled()) runCatching {
                    val root = rootField.get(owner) as? View ?: return@runCatching
                    val info = getStyle.invoke(root) ?: return@runCatching
                    if (info in selections && !applied.containsKey(root)) apply(root, info)
                }.onFailure(report)
                result
            }
        }
    }

    private fun remove(root: View) {
        val layer = applied.remove(root) ?: return
        for ((ref, _) in layer.members) {
            val view = ref.get() ?: continue
            if (view is TextView) runCatching { setPaintGlass(view, false) }
            runCatching { clearGlass.invoke(null, view, layer.info, true) }
            view.invalidate()
        }
        clearContainer.invoke(null, root, layer.info, true)
    }

    private fun apply(root: View, info: Any) {
        if ((saveMode?.invoke(info) ?: saveField?.getBoolean(info)) == true ||
            contrast.invoke(null, root.context) == true || supportsBlur.invoke(null, root.context) != true
        ) return
        val targets = timeMembers(root)
        if (targets.isEmpty() || targets.keys.any { it.javaClass.name == NATIVE_TIME }) return
        val layer = Layer(info)
        applied[root] = layer
        val radius = (30f * root.resources.displayMetrics.density).toInt()
        if (container.parameterCount == 4) container.invoke(null, root, radius, info, false)
        else container.invoke(null, root, radius, info, false, false)
        for ((view, minute) in targets) {
            layer.members.add(WeakReference(view) to minute)
            glass.invoke(null, view, glassParams(info, minute))
            if (view is TextView) runCatching { setPaintGlass(view, true) }
            view.invalidate()
        }
    }

    fun refreshApplied() {
        val layers = synchronized(applied) { applied.values.toList() }
        for (layer in layers) {
            for ((ref, minute) in layer.members) {
                val view = ref.get() ?: continue
                runCatching {
                    glass.invoke(null, view, glassParams(layer.info, minute))
                    view.invalidate()
                }.onFailure(report)
            }
        }
    }

    private fun glassParams(info: Any, minute: Boolean): FloatArray {
        val color = (if (minute) secondary else primary).invoke(info) as Int
        val auto = (if (minute) autoSecondary else autoPrimary).invoke(info) == true
        val opacity = (transparency?.invoke(info) ?: transparencyField?.get(info)) as? Float
        return GLASS.copyOf().apply {
            this[11] = Color.red(color) / 255f
            this[12] = Color.green(color) / 255f
            this[13] = Color.blue(color) / 255f
            this[14] = if (auto) 0f else 0.5f
            if (opacity != null && opacity in 0f..1f) {
                this[5] = 1f + opacity * 0.5f
                this[17] = 1.5f - opacity * 1.1f
            }
            val optics = opticsProvider()
            this[28] = optics.highlight
            this[32] = optics.refractionIor
        }
    }

    private fun timeMembers(root: View): Map<View, Boolean> {
        val result = linkedMapOf<View, Boolean>()
        fun collect(view: View, minute: Boolean, explicit: Boolean) {
            if (view is ViewGroup) {
                for (i in 0 until view.childCount) collect(view.getChildAt(i), minute, explicit)
                return
            }
            val name = view.javaClass.name
            val time = name == NATIVE_TIME || name == "com.miui.clock.MiuiClockNumberView" ||
                name == "com.miui.clock.MiuiTextGlassView"
            if (time || explicit && (view is TextView || view is ImageView || name.startsWith("com.miui.clock."))) {
                result.putIfAbsent(view, minute)
            }
        }
        for ((name, part) in parts) {
            val view = runCatching { getPart.invoke(root, part) as? View }.getOrNull() ?: continue
            if (view !== root) collect(view, name.contains("MIN") || name.contains("COLON"), true)
        }
        if (result.isEmpty()) {
            // Some styles expose only CLOCK_CONTAINER, including image-backed doodle digits.
            fun fallback(view: View) {
                if (view is ViewGroup) {
                    for (i in 0 until view.childCount) fallback(view.getChildAt(i))
                } else {
                    val id = runCatching { view.resources.getResourceEntryName(view.id) }.getOrDefault("")
                    val isTime = TIME_ID.containsMatchIn(id) ||
                        view is TextView && view.text.any(Char::isDigit) && view.textSize >= 32f * view.resources.displayMetrics.density
                    collect(view, id.contains("min"), isTime)
                }
            }
            fallback(root)
        }
        return result
    }

    companion object {
        private const val NATIVE_TIME = "com.miui.clock.allInOne.TimeView"
        private val TIME_PARTS = listOf("HOUR1", "HOUR2", "MIN1", "MIN2", "FULL_HOUR", "FULL_MINUTE",
            "COLON1", "COLON2", "FULL_COLON", "TIME_AREA", "TIME_AREA2", "TIME_GROUP", "FULL_TIME")
        private val TIME_ID = Regex("(^|_)(time|hour|minute|min|colon|dot)([0-9]*)(_|$)", RegexOption.IGNORE_CASE)
        // MiGlass uses the same 42 slots as the native all-in-one TimeView.
        private val GLASS = floatArrayOf(
            0.05f, 0.35f, 0.5f, 0.55f, 1f, 2f, 0.3f, 0f, 0f, 1f, 0.05f, 1f, 1f, 1f,
            0.4f, 0.8f, 0f, 1.1f, 1f, 30f, 2f, 200f, 400f, 0.3f, 2f, -2f, 2f, -1f,
            6f, 3f, 0.3f, 1.1764705f, 1.33f, 1f, 1f, 1f, 0f, 0.8f, 0.82f, 0f, 0f, 0f,
        )
    }
}
