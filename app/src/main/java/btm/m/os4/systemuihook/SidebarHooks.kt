// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.os4.systemuihook

import android.content.Context
import android.content.SharedPreferences
import android.content.pm.ApplicationInfo
import android.os.Parcelable
import android.view.View
import android.view.ViewGroup
import io.github.libxposed.api.XposedInterface.ExceptionMode
import io.github.libxposed.api.XposedInterface.HookBuilder
import io.github.libxposed.api.XposedModule
import java.lang.reflect.Executable
import java.util.Collections
import java.util.WeakHashMap

/** SecurityCenter :ui surfaces. No App Vault, icon, or child-content hooks. */
internal class SidebarHooks(
    private val module: XposedModule,
    private val hookDeoptimized: (Executable) -> HookBuilder,
    private val logTag: String,
) {
    private lateinit var targets: SidebarTargets
    private var installed = false
    private var dockType: Class<*>? = null
    private val cards = Collections.synchronizedMap(WeakHashMap<View, Boolean>())
    private val recipes = Collections.synchronizedMap(WeakHashMap<View, SoftGlassRecipeCache>())
    @Volatile private var settings = SidebarSettings()
    @Volatile private var toolboxGlass = SidebarToolboxGlassSettings()
    private var global: SoftGlassRuntimeSettings? = null
    private var listener: SharedPreferences.OnSharedPreferenceChangeListener? = null

    fun install(loader: ClassLoader, preferences: SharedPreferences, info: ApplicationInfo) {
        if (installed || !ModuleSafetyRuntime.allows(SafetySection.GLASS)) return
        val initial = readSidebarSettings(preferences)
        val initialToolboxGlass = readSidebarToolboxGlassSettings(preferences)
        if (!initial.glass.enabled && !initial.unifyCards && !initialToolboxGlass.enabled) return
        val supportsToolbox = RequiredVersion.SIDEBAR.matchesApk(info)
        if (!supportsToolbox && !initial.glass.enabled && !initial.unifyCards) return
        installed = true
        settings = initial
        if (supportsToolbox) toolboxGlass = initialToolboxGlass
        global = SoftGlassRuntimeSettings(preferences)
        listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == null || key.startsWith(SIDEBAR_PREFIX)) settings = readSidebarSettings(preferences)
            if (supportsToolbox && (key == null || key.startsWith(SIDEBAR_TOOLBOX_GLASS_PREFIX))) {
                toolboxGlass = readSidebarToolboxGlassSettings(preferences)
            }
        }.also(preferences::registerOnSharedPreferenceChangeListener)
        runCatching {
            // Return-type discovery follows the reference and avoids hardcoding p0.
            dockType = loader.loadClass("com.miui.gamebooster.windowmanager.newbox.TurboLayout")
                .getDeclaredMethod("getDockLayout").returnType
        }.onFailure { log("Could not resolve sidebar DockLayout", it) }
        installOpticalHooks()
        targets = runCatching { SidebarTargets.resolve(loader) }.getOrElse {
            log("Could not identify sidebar card targets", it)
            return
        }

        // These adapters own the exact material roots, including plain FrameLayouts.
        // Avoid hooking the shared blur helper on unrelated surfaces such as toasts.
        installToolCard(loader, targets.video, targets.videoMaterialMethod, "b") // VideoBoxViewAdapter
        installToolCard(loader, targets.conversation, targets.conversationMaterialMethod, "d") // ConversationViewAdapter
        // GameTurboMainView.o() applies the background and outline to the receiver itself.
        installToolCard(loader, targets.gameMainView, "o")
        installAllAppsMaterial(loader)
        if (supportsToolbox) installToolboxSidebarGlass(loader)
    }

    private fun installAllAppsMaterial(loader: ClassLoader) {
        runCatching {
            val helper = loader.loadClass(targets.allAppsMaterialHelper)
            val method = if (targets.allAppsMaterialHasDockMode) {
                helper.getDeclaredMethod("c", ViewGroup::class.java, Context::class.java, Boolean::class.javaPrimitiveType)
            } else {
                helper.getDeclaredMethod("c", ViewGroup::class.java, Context::class.java)
            }
            val glassEnabled = if (targets.allAppsMaterialHasDockMode) {
                loader.loadClass("${targets.material}.g").getDeclaredMethod(targets.materialGlassCheck, Context::class.java)
            } else null
            hookDeoptimized(method).setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("sidebar:all-apps-material").intercept { chain ->
                    val view = chain.getArg(0) as? View
                    if (view != null) cards[view] = true
                    val context = chain.getArg(1) as? Context
                    val result = if (
                        targets.allAppsMaterialHasDockMode &&
                        toolboxGlass.enabled &&
                        chain.getArg(2) == false &&
                        context != null &&
                        glassEnabled?.invoke(null, context) == true
                    ) {
                        chain.proceed(arrayOf(chain.getArg(0), chain.getArg(1), true))
                    } else {
                        chain.proceed()
                    }
                    if (view != null && settings.unifyCards) applyNativeGlass(view, loader)
                    result
                }
        }.onFailure { log("Could not install sidebar all-apps material", it) }
    }

    private fun installToolboxSidebarGlass(loader: ClassLoader) {
        val finalBgName = targets.turboFinalBackgroundMethod ?: return
        val applyGlassName = targets.turboApplyGlassMethod ?: return
        val applyShadowName = targets.turboApplyShadowMethod ?: return
        runCatching {
            val turbo = loader.loadClass("com.miui.gamebooster.windowmanager.newbox.TurboLayout")
            val finalBg = turbo.getDeclaredMethod(finalBgName)
            val getDock = turbo.getDeclaredMethod("getDockLayout")
            val getDockWindowType = turbo.getDeclaredMethod("getDockWindowType")
            val isGeneralDock = getDockWindowType.returnType.getDeclaredMethod("f")
            val applyGlass = turbo.getDeclaredMethod(applyGlassName).apply { isAccessible = true }
            val applyShadow = turbo.getDeclaredMethod(applyShadowName).apply { isAccessible = true }
            val glassEnabled = loader.loadClass("${targets.material}.g")
                .getDeclaredMethod(targets.materialGlassCheck, Context::class.java)
            val clearBlend = View::class.java.getMethod("clearMiBackgroundBlendColor")
            hookDeoptimized(finalBg).setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("sidebar:toolbox-dock-glass").intercept { chain ->
                    val result = chain.proceed()
                    if (toolboxGlass.enabled) {
                        runCatching {
                            val owner = chain.thisObject ?: return@runCatching
                            val dock = getDock.invoke(owner) as? View ?: return@runCatching
                            val dockWindowType = getDockWindowType.invoke(owner) ?: return@runCatching
                            if (isGeneralDock.invoke(dockWindowType) == false &&
                                glassEnabled.invoke(null, dock.context) == true
                            ) {
                                runCatching { clearBlend.invoke(dock) }
                                applyGlass.invoke(owner)
                                applyShadow.invoke(owner)
                            }
                        }.onFailure { log("Could not restore soft glass on toolbox sidebar", it) }
                    }
                    result
                }
        }.onFailure { log("Could not install toolbox sidebar glass hook", it) }
    }

    private fun isSurface(view: View): Boolean = dockType?.isInstance(view) == true || cards.containsKey(view)

    private fun installOpticalHooks() {
        runCatching {
            val method = View::class.java.getMethod("setMiGlass", FloatArray::class.java)
            hookDeoptimized(method).setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("sidebar:glass-parameters").intercept { chain ->
                    val view = chain.thisObject as? View ?: return@intercept chain.proceed()
                    val input = chain.getArg(0) as? FloatArray ?: return@intercept chain.proceed()
                    val local = settings
                    if (!local.glass.enabled || !isSurface(view) || !hasSoftGlassRecipe(input)) return@intercept chain.proceed()
                    val glass = resolveSidebarGlass(local, global?.settings ?: SoftGlassSettings())
                    val cache = synchronized(recipes) { recipes.getOrPut(view) { SoftGlassRecipeCache() } }
                    chain.proceedWith(view, arrayOf(cache.tune(input, glass)))
                }
        }.onFailure { log("Sidebar setMiGlass unavailable", it) }
        runCatching {
            val method = View::class.java.getMethod("setMiGlassBlurRadius", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
            hookDeoptimized(method).setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("sidebar:glass-blur").intercept { chain ->
                    val view = chain.thisObject as? View ?: return@intercept chain.proceed()
                    val local = settings
                    if (!local.glass.enabled || !isSurface(view)) return@intercept chain.proceed()
                    val glass = resolveSidebarGlass(local, global?.settings ?: SoftGlassSettings())
                    chain.proceedWith(view, arrayOf(
                        softGlassBlur(chain.getArg(0) as Int, glass.refractionBlur),
                        softGlassBlur(chain.getArg(1) as Int, glass.refractionBlur),
                    ))
                }
        }.onFailure { log("Sidebar glass blur API unavailable", it) }
    }

    private fun installToolCard(loader: ClassLoader, name: String, methodName: String, fieldName: String? = null) {
        runCatching {
            val type = loader.loadClass(name)
            val field = fieldName?.let { type.getDeclaredField(it).apply { isAccessible = true } }
            val method = type.getDeclaredMethod(methodName)
            if (field == null) {
                check(ViewGroup::class.java.isAssignableFrom(type) && method.returnType == Void.TYPE)
            }
            hookDeoptimized(method).setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("sidebar:tool-card:$name").intercept { chain ->
                    runCatching {
                        val preView = (if (field == null) chain.thisObject else field.get(chain.thisObject)) as? View
                        if (preView != null) cards[preView] = true
                    }
                    val result = chain.proceed()
                    runCatching {
                        val view = (if (field == null) chain.thisObject else field.get(chain.thisObject)) as? View
                        if (view != null) {
                            cards[view] = true
                            if (settings.unifyCards) applyNativeGlass(view, loader)
                        }
                    }.onFailure { log("Could not apply sidebar card material: $name", it) }
                    result
                }
        }.onFailure { log("Could not install sidebar card material: $name", it) }
    }

    /** Reuse the host's exact Dock/AllApps token and material adapter, including blur radii.
     * Resolve the complete recipe and APIs before changing the view. Never invent a fallback.
     */
    private fun applyNativeGlass(view: View, loader: ClassLoader) {
        runCatching {
            val token = loader.loadClass("com.miui.gamebooster.utils.q").getField("a").get(null) ?: return
            val builderType = loader.loadClass("miuix.theme.token.MaterialToken\$b")
            val builder = builderType.getConstructor(Int::class.javaPrimitiveType).newInstance(40)
            builderType.getDeclaredMethod("i", token.javaClass).invoke(builder, token)
            val material = builderType.getDeclaredMethod("a").invoke(builder) ?: return
            val adapterType = loader.loadClass("${targets.material}.j")
            val adapter = adapterType.getDeclaredMethod("a", Parcelable::class.java).invoke(null, material) ?: return
            val glass = adapterType.getDeclaredMethod("e").invoke(adapter) ?: return
            val recipe = glass.javaClass.getField("a").get(glass) as? FloatArray ?: return
            if (!hasSoftGlassRecipe(recipe)) return
            val apply = loader.loadClass("${targets.material}.g").getDeclaredMethod("c", View::class.java, glass.javaClass)
            val clearBlend = View::class.java.getMethod("clearMiBackgroundBlendColor")
            // Do not change background blur/scale/opacity or any View alpha/geometry.
            apply.invoke(null, view, glass)
            clearBlend.invoke(view)
            val transparent = view.resources.getIdentifier("transparent", "color", "com.miui.securitycenter")
            if (transparent != 0) view.setBackgroundResource(transparent)
        }.onFailure { log("Could not apply native sidebar glass", it) }
    }

    private fun log(message: String, error: Throwable) =
        HookModuleLogger.log(module, ModuleLog.WARN, logTag, message, error)
}
