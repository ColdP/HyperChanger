// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.os4.systemuihook

import android.content.Context
import android.content.SharedPreferences
import android.content.res.Configuration
import android.view.View
import io.github.libxposed.api.XposedInterface.ExceptionMode
import io.github.libxposed.api.XposedInterface.HookBuilder
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface.PackageLoadedParam
import java.lang.reflect.Executable
import java.util.WeakHashMap

/** Settings 17 has the glass renderer, but its floating and menu tokens only contain blur. */
internal class SettingsGlassHooks(
    private val module: XposedModule,
    private val hookDeoptimized: (Executable) -> HookBuilder,
) {
    private var installed = false

    fun install(param: PackageLoadedParam, prefs: SharedPreferences) {
        if (installed || param.packageName != "com.android.settings" || !readSettingsGlass(prefs)) return
        val loader = param.defaultClassLoader
        val glass = Glass(loader)
        installed = true
        fun target(name: String, install: () -> Unit) {
            runCatching(install).onFailure {
                HookModuleLogger.log(module, android.util.Log.WARN, "SettingsGlass", "Unavailable: $name", it)
            }
        }
        target("buttons") { buttons(loader, glass) }
        target("PopupWindow") { popup(loader, glass, "miuix.popupwidget.widget.PopupWindow", "prepareMaterial") }
        target("PopupView") { popup(loader, glass, "miuix.popupwidget.widget.PopupView", "prepareHyperMaterial") }
        target("HyperPopupWindow") { popup(loader, glass, "miuix.appcompat.widget.HyperPopupWindow", "prepareMaterial") }
    }

    private fun buttons(loader: ClassLoader, glass: Glass) {
        val helper = loader.loadClass("miuix.appcompat.internal.util.FloatingEffectHelper")
        val bool = Boolean::class.javaPrimitiveType!!
        val clear = helper.getDeclaredMethod("clearMaterialWithoutShadow", View::class.java)
        hookDeoptimized(clear).setExceptionMode(ExceptionMode.PROTECTIVE)
            .setId("settings-glass:clear").intercept { chain ->
                glass.clear(chain.getArg(0) as View)
                chain.proceed()
            }
        // MIUIX calls clearMaterialWithoutShadow at the end of the fade-out.
        for (name in listOf("updateViewFloatingState", "setFloatingState")) {
            val method = helper.getDeclaredMethod(name, View::class.java, bool, bool, bool)
            hookDeoptimized(method).setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("settings-glass:$name").intercept { chain ->
                    val view = chain.getArg(0) as? View ?: return@intercept chain.proceed()
                    val active = glass.available(view)
                    if (!active) glass.clear(view)
                    val result = if (active && chain.getArg(3) != true) {
                        chain.proceed(arrayOf(view, chain.getArg(1), chain.getArg(2), true))
                    } else chain.proceed()
                    if (active && chain.getArg(1) == true) {
                        glass.apply(view, menu = false, light = chain.getArg(2) == true)
                    }
                    result
                }
        }
    }

    private fun popup(loader: ClassLoader, glass: Glass, name: String, method: String) {
        val owner = loader.loadClass(name)
        val hyper = owner.simpleName == "HyperPopupWindow"
        val base = if (hyper) owner.superclass!! else owner
        val content = base.getDeclaredField("mContentView").apply { isAccessible = true }
        val flag = base.getDeclaredField("mMaterialEnabled").apply { isAccessible = true }
        val enabled = base.getDeclaredMethod("isMaterialEnabled").apply { isAccessible = true }
        val layer = if (owner.simpleName == "PopupView") {
            owner.getDeclaredField("mMenuLayer").apply { isAccessible = true }
        } else null
        val prepare = if (hyper) owner.getDeclaredMethod(method, View::class.java) else owner.getDeclaredMethod(method)
        if (!hyper) runCatching { module.deoptimize(owner.getDeclaredMethod("prepareShow", View::class.java)) }
        hookDeoptimized(prepare).setExceptionMode(ExceptionMode.PROTECTIVE)
            .setId("settings-glass:" + owner.simpleName).intercept { chain ->
                val window = chain.thisObject ?: return@intercept chain.proceed()
                // HyperPopupWindow prepares its individual menu panels separately from the root.
                if (!hyper && window.javaClass.name == "miuix.appcompat.widget.HyperPopupWindow") return@intercept chain.proceed()
                val view = (if (hyper) chain.getArg(0) else content.get(window)) as? View
                    ?: return@intercept chain.proceed()
                glass.clear(view)
                if (!glass.available(view)) return@intercept chain.proceed()
                val original = flag.getBoolean(window)
                flag.setBoolean(window, true)
                try {
                    val result = chain.proceed()
                    // Keep the host's cross-window blur eligibility and transparent background checks.
                    if (enabled.invoke(window) == true && view.background?.alpha != 255) {
                        val light = view.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK != Configuration.UI_MODE_NIGHT_YES
                        glass.apply(view, menu = true, light = light)
                        // PopupView normally blurs a second layer behind its content.
                        (layer?.get(window) as? View)?.let { glass.clearBlur.invoke(null, it) }
                    }
                    result
                } finally {
                    flag.setBoolean(window, original)
                }
            }
    }

    private class Glass(loader: ClassLoader) {
        private val utils = loader.loadClass("miuix.core.util.HyperMaterialUtils")
        private val config = loader.loadClass("miuix.core.util.MaterialConfig\$GlassConfig")
        private val render = utils.getMethod("applyContainerWithGlass", View::class.java, config)
        private val enabled = utils.getMethod("isFeatureEnable", Context::class.java)
        private val blur = loader.loadClass("miuix.core.util.MiuiBlurUtils")
        val clearBlur = blur.getMethod("clearBackgroundBlur", View::class.java)
        private val shader = View::class.java.getMethod("setMiGlass", FloatArray::class.java)
        private val type = View::class.java.getMethod("setMiViewMaterialType", Integer.TYPE)
        private val applied = WeakHashMap<View, Any>()
        private val constructor = config.getConstructor(FloatArray::class.java, Integer.TYPE, Integer.TYPE)

        init {
            View::class.java.getMethod("setMiGlassBlurRadius", Integer.TYPE, Integer.TYPE)
        }

        private val supported by lazy { utils.getMethod("isSupportGlass").invoke(null) == true }

        fun available(view: View) = supported && enabled.invoke(null, view.context) == true

        fun apply(view: View, menu: Boolean, light: Boolean) {
            val token = if (menu) {
                if (light) menuLight else menuDark
            } else if (light) buttonLight else buttonDark
            if (applied[view] === token) return
            render.invoke(null, view, token)
            applied[view] = token
            view.invalidate()
        }

        fun clear(view: View) {
            if (applied.remove(view) == null) return
            runCatching { shader.invoke(view, floatArrayOf()) }
            runCatching { type.invoke(view, 0) }
            runCatching { clearBlur.invoke(null, view) }
        }

        // Updater 9.7.9 miuix.theme.token.f: a/b for action buttons, e/f for popups.
        // g.g() packs 42 shader floats. The two blur radii are separate pixel values.
        private val buttonLight = constructor.newInstance(floatArrayOf(
            1f, 1f, 0f, 1f, 0.3f, 2.5f, 0.2f, 0.05f, -0.001f, 0f,
            0f, 0.9f, 0.9f, 0.9f, 0.7f, 0f, 0.6f, 0.7f, 1f,
            36f, 2.5f, 80f, 300f, 1f, 0.8f,
            -0.4f, 0.6f, -0.8f, 2f, 1.8f, 0.85f, 1.18f,
            3f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 0f, 0f,
        ), 16, 60)
        private val buttonDark = constructor.newInstance(floatArrayOf(
            1f, 1f, 0f, 1f, 0.2f, 2f, 0f, 0f, 0.4f, 0.8f,
            0f, 0.16f, 0.16f, 0.16f, 0.2f, 0f, 0.2f, 1.2f, 1f,
            36f, 2.6f, 80f, 300f, 1f, 0.8f,
            -0.5f, 0.5f, -0.8f, 1.4f, 1.2f, 1f, 1.18f,
            3f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 0f, 0f,
        ), 16, 500)
        private val menuLight = constructor.newInstance(floatArrayOf(
            1f, 1f, 0.7f, 1f, 0.3f, 2.5f, 0.3f, 0.13f, -0.001f, 0f,
            0f, 0.9f, 0.9f, 0.9f, 0.7f, 0f, 0.6f, 0.7f, 1f,
            36f, 2.8f, 64f, 400f, 1f, 0.8f,
            -0.5f, 0.5f, -0.8f, 2.4f, 2.2f, 1f, 1.18f,
            3f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 0f, 0f,
        ), 60, 200)
        private val menuDark = constructor.newInstance(floatArrayOf(
            1f, 1f, 0f, 1f, 0.2f, 2f, 0f, 0f, 0.4f, 0.8f,
            0f, 0.16f, 0.16f, 0.16f, 0.2f, 0f, 0.2f, 1.2f, 1f,
            48f, 2.6f, 80f, 400f, 1f, 0.4f,
            -0.5f, 0.5f, -0.8f, 1.4f, 1.2f, 1f, 1.18f,
            3f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 0f, 0f,
        ), 60, 200)
    }
}
