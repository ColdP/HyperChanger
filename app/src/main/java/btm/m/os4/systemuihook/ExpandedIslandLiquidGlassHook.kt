// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 btm_m
package btm.m.os4.systemuihook

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.BlendMode
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.ColorSpace
import android.graphics.HardwareBufferRenderer
import android.graphics.Matrix
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.hardware.HardwareBuffer
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.SurfaceControl
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import btm.m.os4.systemuihook.ModuleLog as Log
import io.github.libxposed.api.XposedInterface.ExceptionMode
import io.github.libxposed.api.XposedModule
import java.lang.ref.WeakReference
import java.lang.reflect.Array as ReflectArray
import java.lang.reflect.Constructor
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.time.Duration
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.function.Consumer
import java.util.function.ObjIntConsumer
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Real-time Liquid Glass renderer for Expanded Super Islands using MIUI's native pass-window blur
 * backdrop (`RenderNode.setBackdropRenderEffect`) with an automatic `IWindowManager.captureDisplay`
 * fallback when native backdrop effects are unavailable.
 */
internal class ExpandedIslandLiquidGlassHook(
    private val module: XposedModule,
    private val logTag: String,
) {
    private val settingsVersion = AtomicLong(1L)
    @Volatile
    private var activeSettings = ExpandedIslandLiquidGlassSettings()
    @Volatile
    private var featureActive = false

    private val attachedDrawables = WeakHashMap<View, ExpandedIslandLiquidGlassDrawable>()
    private val systemBackdrops = WeakHashMap<View, SystemBackdropController>()
    private val captureBackdrops = WeakHashMap<View, CaptureBackdropController>()
    private val hookedPluginClasses = Collections.synchronizedSet(mutableSetOf<Class<*>>())

    /**
     * Installs companion hooks required for flicker-free Liquid Glass rendering during expand/collapse:
     * 1. `IslandPropertyUpdater.updateContainer`: replaces MIUI's 5%-cliff black cover with a smooth
     *    crossfade between the collapsed black pill and Liquid Glass.
     * 2. `DynamicIslandAnimationController$Companion.setMiSelfBlurCompat`: suppresses MIUI's
     *    temporary self-blur layer on `expandedView` so HWUI never shifts the backdrop origin into
     *    an offscreen buffer on expand/collapse.
     * 3. `DynamicIslandWindowView.updatePassWindowBlur`: prevents a competing second pass-window
     *    blur on `DynamicIslandWindowView` from clashing with our dedicated `IslandLiquidBackdropView`
     *    and triggers an immediate post-animation refresh.
     */
    fun installTransitionHook(classLoader: ClassLoader, preferences: SharedPreferences) {
        installContainerCrossfadeHook(classLoader, preferences)
        installSelfBlurSuppressionHook(classLoader, preferences)
        installWindowPassBlurHook(classLoader, preferences)
    }

    private fun installContainerCrossfadeHook(classLoader: ClassLoader, preferences: SharedPreferences) {
        runCatching {
            val updaterClass = Class.forName(
                "miui.systemui.dynamicisland.anim.ui.animator.IslandPropertyUpdater",
                false,
                classLoader,
            )
            if (!hookedPluginClasses.add(updaterClass)) return
            val propsClass = Class.forName(
                "miui.systemui.dynamicisland.anim.model.IslandAnimProperties",
                false,
                classLoader,
            )
            val updateContainer = updaterClass.getDeclaredMethod("updateContainer", propsClass)
            val viewField: Field = updaterClass.getDeclaredField("view").apply { isAccessible = true }
            val bionicsBgField: Field = updaterClass.getDeclaredField("bionicsExpandedBackground").apply { isAccessible = true }
            val baseContentClass = Class.forName(
                "miui.systemui.dynamicisland.window.content.DynamicIslandBaseContentView",
                false,
                classLoader,
            )
            val getContainerMethod = baseContentClass.getMethod("getContainer")
            val getExpandedViewMethod = baseContentClass.getMethod("getExpandedView")
            val getExpandedViewWidthMethod = baseContentClass.getMethod("getExpandedViewWidth")
            val getExpandedViewHeightMethod = baseContentClass.getMethod("getExpandedViewHeight")
            val getExpandedAlphaMethod = propsClass.getMethod("getExpandedAlpha")
            val getClipStartMethod = propsClass.getMethod("getContainerClipStart")
            val getClipEndMethod = propsClass.getMethod("getContainerClipEnd")
            val getClipTopMethod = propsClass.getMethod("getContainerClipTop")
            val getClipBottomMethod = propsClass.getMethod("getContainerClipBottom")

            module.hook(updateContainer)
                .setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("dynamic-island-liquid-glass-transition")
                .intercept { chain ->
                    val result = chain.proceed()
                    if (!isActive(preferences)) return@intercept result
                    runCatching {
                        val updater = chain.thisObject ?: return@runCatching
                        val props = chain.getArg(0) ?: return@runCatching
                        val baseView = viewField.get(updater) as? View ?: return@runCatching
                        val container = getContainerMethod.invoke(baseView) as? View ?: return@runCatching
                        val expandedView = getExpandedViewMethod.invoke(baseView) as? View
                        val eAlpha = ((getExpandedAlphaMethod.invoke(props) as? Float) ?: 0f).coerceIn(0f, 1f)
                        val expandedVisible = expandedView != null && expandedView.visibility == View.VISIBLE
                        if (!expandedVisible || eAlpha <= 0.001f) {
                            return@runCatching
                        }
                        val clipW = (((getClipEndMethod.invoke(props) as? Float) ?: 0f) -
                            ((getClipStartMethod.invoke(props) as? Float) ?: 0f)).coerceAtLeast(0f)
                        val clipH = (((getClipBottomMethod.invoke(props) as? Float) ?: 0f) -
                            ((getClipTopMethod.invoke(props) as? Float) ?: 0f)).coerceAtLeast(0f)
                        val targetW = ((getExpandedViewWidthMethod.invoke(baseView) as? Int) ?: 0).toFloat()
                        val targetH = ((getExpandedViewHeightMethod.invoke(baseView) as? Int) ?: 0).toFloat()
                        val wRatio = if (targetW > 1f) (clipW / targetW).coerceIn(0f, 1f) else 1f
                        val hRatio = if (targetH > 1f) (clipH / targetH).coerceIn(0f, 1f) else 1f
                        val geom = if (targetW > 1f && targetH > 1f) {
                            ((min(wRatio, hRatio) - 0.25f) / 0.75f).coerceIn(0f, 1f)
                        } else {
                            1f
                        }
                        val rawProgress = (eAlpha * (0.45f + 0.55f * geom)).coerceIn(0f, 1f)
                        val smoothProgress = rawProgress * rawProgress * (3f - 2f * rawProgress)
                        val blackAlpha = ((1f - smoothProgress) * 255f).roundToInt().coerceIn(0, 255)
                        val bg = (bionicsBgField.get(updater) as? Drawable) ?: container.background?.mutate()
                        if (bg != null) {
                            if (container.background !== bg) {
                                container.background = bg
                            }
                            bg.alpha = blackAlpha
                        }
                        expandedView.invalidate()
                    }
                    result
                }
            HookModuleLogger.log(module, Log.INFO, logTag, "Installed expanded-island liquid glass transition hook")
        }.onFailure { error ->
            HookModuleLogger.log(module, Log.WARN, logTag, "Could not install expanded-island liquid glass transition hook", error)
        }
    }

    private fun installSelfBlurSuppressionHook(classLoader: ClassLoader, preferences: SharedPreferences) {
        runCatching {
            val companionClass = Class.forName(
                "miui.systemui.dynamicisland.anim.DynamicIslandAnimationController\$Companion",
                false,
                classLoader,
            )
            if (!hookedPluginClasses.add(companionClass)) return
            val method = companionClass.getDeclaredMethod(
                "setMiSelfBlurCompat",
                View::class.java,
                Int::class.javaPrimitiveType,
            )
            module.hook(method)
                .setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("dynamic-island-liquid-glass-suppress-self-blur")
                .intercept { chain ->
                    if (isActive(preferences)) {
                        val target = chain.getArg(0) as? View
                        val radius = (chain.getArg(1) as? Int) ?: 0
                        if (target != null && radius != 0 && isExpandedSurface(target)) {
                            return@intercept chain.proceed(arrayOf(target, 0))
                        }
                    }
                    chain.proceed()
                }
        }.onFailure { error ->
            HookModuleLogger.log(module, Log.DEBUG, logTag, "Could not hook setMiSelfBlurCompat for liquid glass", error)
        }
    }

    private fun installWindowPassBlurHook(classLoader: ClassLoader, preferences: SharedPreferences) {
        runCatching {
            val windowClass = Class.forName(
                "miui.systemui.dynamicisland.window.DynamicIslandWindowView",
                false,
                classLoader,
            )
            if (!hookedPluginClasses.add(windowClass)) return
            val methods = windowClass.declaredMethods.filter { it.name == "updatePassWindowBlur" }
            val lastField = runCatching {
                windowClass.getDeclaredField("lastPassWindowBlurEnabled").apply { isAccessible = true }
            }.getOrNull()
            methods.forEachIndexed { idx, method ->
                module.hook(method)
                    .setExceptionMode(ExceptionMode.PROTECTIVE)
                    .setId("dynamic-island-liquid-glass-window-pass-blur-$idx")
                    .intercept { chain ->
                        val window = chain.thisObject as? View
                        if (window != null && isActive(preferences) && MiLiquidBlurApi.isSystemBackdropSupported) {
                            // Keep the root window's own pass-window blur disabled so only our
                            // dedicated IslandLiquidBackdropView owns the compositor pass texture.
                            runCatching { lastField?.set(window, java.lang.Boolean.FALSE) }
                            MiLiquidBlurApi.setPassWindowBlurEnabled(window, false)
                            MiLiquidBlurApi.setMiBackgroundBlurMode(window, 0)
                            synchronized(systemBackdrops) {
                                systemBackdrops[window]?.onHostWindowTransitionRefresh()
                            }
                            return@intercept null
                        }
                        chain.proceed()
                    }
            }
        }.onFailure { error ->
            HookModuleLogger.log(module, Log.DEBUG, logTag, "Could not hook updatePassWindowBlur for liquid glass", error)
        }
    }

    private fun isExpandedSurface(view: View): Boolean {
        if (view.javaClass.name == "miui.systemui.dynamicisland.view.DynamicIslandExpandedView") return true
        return synchronized(attachedDrawables) { attachedDrawables.containsKey(view) }
    }

    fun refreshConfig(preferences: SharedPreferences) {
        val enabled = isExpandedIslandLiquidGlassActive(preferences)
        val parsed = readExpandedIslandLiquidGlassSettings(preferences)
        val changed = enabled != featureActive || parsed != activeSettings
        featureActive = enabled
        activeSettings = parsed
        if (changed) {
            settingsVersion.incrementAndGet()
        }
    }

    fun isActive(preferences: SharedPreferences): Boolean {
        refreshConfig(preferences)
        return featureActive
    }

    /**
     * Attaches or updates Liquid Glass on an expanded island surface view (`expanded_view` or
     * `fake_expanded_view`). Returns true if Liquid Glass owns the surface material.
     */
    fun applyToView(view: View?, preferences: SharedPreferences): Boolean {
        if (view == null) return false
        refreshConfig(preferences)
        if (!featureActive || Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            detachFromView(view)
            return false
        }
        if (view.parent == null) return true

        val gradientWrapper = view.background as? ExpandedIslandGradientDrawable
        val existing = findLiquidDrawable(view)
        if (existing != null) {
            prepareViewForLiquidGlass(view)
            existing.onSettingsUpdated(activeSettings, settingsVersion.get())
            view.invalidate()
            return true
        }

        val root = findBackdropHostRoot(view) ?: return false
        if (MiLiquidBlurApi.isSystemBackdropSupported) {
            MiLiquidBlurApi.setPassWindowBlurEnabled(root, false)
            MiLiquidBlurApi.setMiBackgroundBlurMode(root, 0)
        }
        val provider = resolveBackdropProvider(root)
        val originalBase = gradientWrapper?.wrappedBackground ?: view.background
        val drawable = ExpandedIslandLiquidGlassDrawable(
            view = view,
            originalBackground = originalBase,
            provider = provider,
            initialSettings = activeSettings,
            initialVersion = settingsVersion.get(),
            versionSupplier = settingsVersion::get,
            settingsSupplier = { activeSettings },
            onDetachedCleanup = { v ->
                synchronized(attachedDrawables) { attachedDrawables.remove(v) }
            },
        )
        synchronized(attachedDrawables) {
            attachedDrawables[view] = drawable
        }
        prepareViewForLiquidGlass(view)
        provider.register(drawable)
        installBackgroundPreservingPadding(
            view = view,
            background = if (gradientWrapper != null) {
                ExpandedIslandGradientDrawable(readExpandedIslandGradientSettings(preferences), drawable)
            } else {
                drawable
            },
        )
        view.invalidate()
        return true
    }

    fun detachFromView(view: View?) {
        if (view == null) return
        val drawable = synchronized(attachedDrawables) { attachedDrawables.remove(view) }
            ?: findLiquidDrawable(view)
            ?: return
        val gradientWrapper = view.background as? ExpandedIslandGradientDrawable
        val restoredBase = drawable.originalBackground
        drawable.release()
        MiLiquidBlurApi.chooseBackgroundBlurContainer(view, null)
        MiLiquidBlurApi.setMiViewBlurMode(view, 0)
        val nextBackground = if (gradientWrapper != null && gradientWrapper.wrappedBackground === drawable) {
            ExpandedIslandGradientDrawable(
                settings = extractGradientSettings(gradientWrapper),
                wrappedBackground = restoredBase,
            )
        } else if (view.background === drawable) {
            restoredBase
        } else {
            view.background
        }
        installBackgroundPreservingPadding(view, nextBackground)
        view.invalidate()
    }

    fun onPreferencesChanged(
        preferences: SharedPreferences,
        surfaces: List<View>,
        restoreNativeSurface: (View) -> Unit,
    ) {
        refreshConfig(preferences)
        if (!featureActive) {
            surfaces.forEach { surface ->
                val hadLiquid = findLiquidDrawable(surface) != null ||
                    synchronized(attachedDrawables) { attachedDrawables.containsKey(surface) }
                if (hadLiquid) {
                    detachFromView(surface)
                    if (surface.isAttachedToWindow) {
                        restoreNativeSurface(surface)
                    }
                }
            }
            return
        }
        val version = settingsVersion.get()
        val settings = activeSettings
        synchronized(systemBackdrops) {
            systemBackdrops.values.forEach { it.onSettingsChanged(settings) }
        }
        synchronized(captureBackdrops) {
            captureBackdrops.values.forEach { it.onSettingsChanged(settings) }
        }
        surfaces.forEach { surface ->
            if (!surface.isAttachedToWindow) return@forEach
            val existing = findLiquidDrawable(surface)
            if (existing != null) {
                existing.onSettingsUpdated(settings, version)
                surface.invalidate()
            } else {
                applyToView(surface, preferences)
            }
        }
    }

    private fun extractGradientSettings(wrapper: ExpandedIslandGradientDrawable): ExpandedIslandGradientSettings {
        return runCatching {
            val field = ExpandedIslandGradientDrawable::class.java.getDeclaredField("currentSettings").apply {
                isAccessible = true
            }
            field.get(wrapper) as? ExpandedIslandGradientSettings
        }.getOrNull() ?: ExpandedIslandGradientSettings()
    }

    private fun findLiquidDrawable(view: View): ExpandedIslandLiquidGlassDrawable? {
        val bg = view.background
        return when (bg) {
            is ExpandedIslandLiquidGlassDrawable -> bg
            is ExpandedIslandGradientDrawable -> bg.wrappedBackground as? ExpandedIslandLiquidGlassDrawable
            else -> null
        }
    }

    private fun prepareViewForLiquidGlass(view: View) {
        MiLiquidBlurApi.clearMiBackgroundBlendColor(view)
        MiLiquidBlurApi.setMiViewMaterialType(view, 0)
        MiLiquidBlurApi.clearBlurEnhanceFlag(view)
    }

    private fun findBackdropHostRoot(view: View): View? {
        val islandWindow = generateSequence(view) { it.parent as? View }.firstOrNull {
            it.javaClass.name == "miui.systemui.dynamicisland.window.DynamicIslandWindowView"
        }
        return islandWindow ?: view.rootView
    }

    private fun resolveBackdropProvider(root: View): IslandBackdropProvider {
        if (MiLiquidBlurApi.isSystemBackdropSupported) {
            synchronized(systemBackdrops) {
                val existing = systemBackdrops[root]
                if (existing != null && !existing.isReleased) {
                    existing.onSettingsChanged(activeSettings)
                    return existing
                }
                val created = SystemBackdropController(root, activeSettings, module, logTag) {
                    synchronized(systemBackdrops) {
                        if (systemBackdrops[root] === it) systemBackdrops.remove(root)
                    }
                }
                systemBackdrops[root] = created
                return created
            }
        }
        synchronized(captureBackdrops) {
            val existing = captureBackdrops[root]
            if (existing != null && !existing.isReleased) {
                existing.onSettingsChanged(activeSettings)
                return existing
            }
            val created = CaptureBackdropController(root, activeSettings, module, logTag) {
                synchronized(captureBackdrops) {
                    if (captureBackdrops[root] === it) captureBackdrops.remove(root)
                }
            }
            captureBackdrops[root] = created
            return created
        }
    }

    private fun installBackgroundPreservingPadding(view: View, background: Drawable?) {
        val l = view.paddingLeft
        val t = view.paddingTop
        val r = view.paddingRight
        val b = view.paddingBottom
        view.background = background
        view.setPadding(l, t, r, b)
    }
}

internal interface IslandBackdropProvider {
    fun register(drawable: ExpandedIslandLiquidGlassDrawable)
    fun unregister(drawable: ExpandedIslandLiquidGlassDrawable)
    fun onSettingsChanged(settings: ExpandedIslandLiquidGlassSettings)
    fun requestRefresh() {}
}

/**
 * Cached reflection bridge for MIUI/HyperOS 4 hidden blur & RenderNode backdrop APIs.
 */
internal object MiLiquidBlurApi {
    private val setMiViewBlurModeMethod: Method? = viewMethod("setMiViewBlurMode", Int::class.javaPrimitiveType!!)
    private val setMiBackgroundBlurModeMethod: Method? = viewMethod("setMiBackgroundBlurMode", Int::class.javaPrimitiveType!!)
    private val setMiBackgroundBlurRadiusMethod: Method? = viewMethod("setMiBackgroundBlurRadius", Int::class.javaPrimitiveType!!)
    private val clearMiBackgroundBlendColorMethod: Method? = viewMethod("clearMiBackgroundBlendColor")
    private val setPassWindowBlurEnabledMethod: Method? = viewMethod("setPassWindowBlurEnabled", Boolean::class.javaPrimitiveType!!)
    private val disableMiBackgroundContainBelowMethod: Method? = viewMethod("disableMiBackgroundContainBelow", Boolean::class.javaPrimitiveType!!)
    private val setMiBackgroundBlurPathMethod: Method? = viewMethod("setMiBackgroundBlurPath", Path::class.java)
    private val chooseBackgroundBlurContainerMethod: Method? = viewMethod("chooseBackgroundBlurContainer", View::class.java)
    private val setPassTextureScaleMethod: Method? = viewMethod("setPassTextureScale", Float::class.javaPrimitiveType!!)
    private val setMiPassBlurEnhanceFlagMethod: Method? = viewMethod(
        "setMiPassBlurEnhanceFlag",
        Int::class.javaPrimitiveType!!,
        Int::class.javaPrimitiveType!!,
    )
    private val setMiViewMaterialTypeMethod: Method? = viewMethod("setMiViewMaterialType", Int::class.javaPrimitiveType!!)
    private val setMiBackgroundBlurEnhanceFlagMethod: Method? = viewMethod(
        "setMiBackgroundBlurEnhanceFlag",
        Int::class.javaPrimitiveType!!,
        Int::class.javaPrimitiveType!!,
    )
    private val hasIdentityMatrixMethod: Method? = viewMethod("hasIdentityMatrix")
    private val getRenderNodeMethod: Method? = viewMethod("getRenderNode")
    private val setBackdropRenderEffectMethod: Method? = runCatching {
        RenderNode::class.java.getDeclaredMethod("setBackdropRenderEffect", RenderEffect::class.java).apply {
            isAccessible = true
        }
    }.getOrNull()

    private val roundedRectFieldCache = Collections.synchronizedMap(WeakHashMap<Class<*>, Field?>())
    private val loggedBackdropError = AtomicBoolean(false)

    val isSystemBackdropSupported: Boolean by lazy {
        val supportedMiBlur = runCatching {
            val m = Class.forName("android.view.ViewRootImpl").getDeclaredMethod("getSupportedMiBlur").apply {
                isAccessible = true
            }
            m.invoke(null) == true
        }.getOrDefault(false)
        supportedMiBlur &&
            chooseBackgroundBlurContainerMethod != null &&
            setPassWindowBlurEnabledMethod != null &&
            setMiBackgroundBlurModeMethod != null &&
            setMiViewBlurModeMethod != null &&
            disableMiBackgroundContainBelowMethod != null &&
            setMiBackgroundBlurRadiusMethod != null &&
            setMiBackgroundBlurPathMethod != null &&
            setBackdropRenderEffectMethod != null
    }

    private fun viewMethod(name: String, vararg paramTypes: Class<*>): Method? = runCatching {
        View::class.java.getDeclaredMethod(name, *paramTypes).apply { isAccessible = true }
    }.getOrNull()

    fun getIslandClipRoundedRect(view: View): RectF? {
        val cls = view.javaClass
        val field = if (roundedRectFieldCache.containsKey(cls)) {
            roundedRectFieldCache[cls]
        } else {
            var cur: Class<*>? = cls
            var found: Field? = null
            while (cur != null && cur != ViewGroup::class.java && cur != View::class.java) {
                found = runCatching { cur!!.getDeclaredField("roundedRect").apply { isAccessible = true } }.getOrNull()
                if (found != null) break
                cur = cur.superclass
            }
            roundedRectFieldCache[cls] = found
            found
        } ?: return null
        return runCatching { field.get(view) as? RectF }.getOrNull()
    }

    fun getRenderNode(view: View?): RenderNode? {
        if (view == null) return null
        return runCatching { getRenderNodeMethod?.invoke(view) as? RenderNode }.getOrNull()
    }

    fun hasIdentityMatrix(view: View): Boolean = runCatching {
        val res = hasIdentityMatrixMethod?.invoke(view)
        res !is Boolean || res
    }.getOrElse {
        val m = view.matrix
        m == null || m.isIdentity
    }

    fun isCompositingLayer(view: View): Boolean {
        if (view.layerType == View.LAYER_TYPE_HARDWARE) return true
        val rn = getRenderNode(view)
        if (rn != null) {
            return runCatching {
                if (rn.useCompositingLayer) return@runCatching true
                val w = if (rn.width > 0) rn.width else view.width
                val h = if (rn.height > 0) rn.height else view.height
                if (w in 1..1920 && h in 1..1920) {
                    val alpha = rn.alpha
                    if (alpha > 0.001f && alpha < 1f && rn.hasOverlappingRendering()) {
                        return@runCatching true
                    }
                }
                false
            }.getOrDefault(false)
        }
        val w = view.width
        val h = view.height
        return w in 1..1920 && h in 1..1920 && view.alpha > 0.001f && view.alpha < 1f && view.hasOverlappingRendering()
    }

    fun setBackdropRenderEffect(node: RenderNode?, effect: RenderEffect?) {
        if (node == null) return
        runCatching {
            setBackdropRenderEffectMethod?.invoke(node, effect)
        }.onFailure { err ->
            if (loggedBackdropError.compareAndSet(false, true)) {
                android.util.Log.w("IslandLiquidGlass", "setBackdropRenderEffect failed", err)
            }
        }
    }

    fun clearMiBackgroundBlendColor(view: View) {
        runCatching { clearMiBackgroundBlendColorMethod?.invoke(view) }
    }

    fun setMiViewMaterialType(view: View, type: Int) {
        runCatching { setMiViewMaterialTypeMethod?.invoke(view, type) }
    }

    fun clearBlurEnhanceFlag(view: View) {
        runCatching { setMiBackgroundBlurEnhanceFlagMethod?.invoke(view, 0, 12288) }
    }

    fun chooseBackgroundBlurContainer(view: View, container: View?) {
        runCatching { chooseBackgroundBlurContainerMethod?.invoke(view, container) }
    }

    fun setMiViewBlurMode(view: View, mode: Int) {
        runCatching { setMiViewBlurModeMethod?.invoke(view, mode) }
    }

    fun setMiBackgroundBlurMode(view: View, mode: Int) {
        runCatching { setMiBackgroundBlurModeMethod?.invoke(view, mode) }
    }

    fun setMiBackgroundBlurRadius(view: View, radiusPx: Int) {
        runCatching { setMiBackgroundBlurRadiusMethod?.invoke(view, radiusPx) }
    }

    fun setPassWindowBlurEnabled(view: View, enabled: Boolean) {
        runCatching { setPassWindowBlurEnabledMethod?.invoke(view, enabled) }
    }

    fun disableMiBackgroundContainBelow(view: View, disable: Boolean) {
        runCatching { disableMiBackgroundContainBelowMethod?.invoke(view, disable) }
    }

    fun setMiBackgroundBlurPath(view: View, path: Path) {
        runCatching { setMiBackgroundBlurPathMethod?.invoke(view, path) }
    }

    fun setPassTextureScale(view: View, scale: Float) {
        runCatching { setPassTextureScaleMethod?.invoke(view, scale.coerceIn(0.15f, 1.0f)) }
    }

    fun setMiPassBlurFps(view: View, fps: Int) {
        val flag = when (fps) {
            15 -> 1
            30 -> 2
            60 -> 4
            90 -> 8
            120 -> 16
            else -> 0
        }
        runCatching { setMiPassBlurEnhanceFlagMethod?.invoke(view, flag, 31) }
    }
}

/**
 * Lightweight invisible child view added at index 0 of `DynamicIslandWindowView` to provide a
 * dedicated MIUI compositor pass-window blur surface at custom sampling resolution and FPS.
 */
internal class IslandLiquidBackdropView(
    context: Context,
    private val controllerRef: WeakReference<SystemBackdropController>,
) : View(context) {
    private var desiredActive = false
    var isBlurActive = false
        private set
    var appliedBlurPx = -1
        private set
    var appliedScale = Float.NaN
        private set
    var appliedFps = Int.MIN_VALUE
        private set

    init {
        setBackgroundColor(0)
        isClickable = false
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun syncBoundsToParent() {
        val p = parent as? View ?: return
        val pw = p.width
        val ph = p.height
        if (pw > 0 && ph > 0 && (width != pw || height != ph || left != 0 || top != 0)) {
            measure(
                MeasureSpec.makeMeasureSpec(pw, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(ph, MeasureSpec.EXACTLY),
            )
            layout(0, 0, pw, ph)
        }
    }

    fun updatePassBlur(blurPx: Int, samplingScale: Float, fps: Int, active: Boolean) {
        if (!active) {
            desiredActive = false
            if (isBlurActive) {
                isBlurActive = false
                MiLiquidBlurApi.setMiBackgroundBlurMode(this, 0)
                MiLiquidBlurApi.setPassWindowBlurEnabled(this, false)
                MiLiquidBlurApi.disableMiBackgroundContainBelow(this, false)
            }
            return
        }
        desiredActive = true
        syncBoundsToParent()
        val clampedScale = samplingScale.coerceIn(0.15f, 1.0f)
        if (isBlurActive) {
            var dirty = false
            if (appliedScale != clampedScale) {
                appliedScale = clampedScale
                MiLiquidBlurApi.setPassTextureScale(this, clampedScale)
                dirty = true
            }
            if (appliedFps != fps) {
                appliedFps = fps
                MiLiquidBlurApi.setMiPassBlurFps(this, fps)
                dirty = true
            }
            if (appliedBlurPx != blurPx) {
                appliedBlurPx = blurPx
                MiLiquidBlurApi.setMiBackgroundBlurRadius(this, blurPx)
                dirty = true
            }
            if (dirty) invalidate()
            return
        }
        isBlurActive = true
        appliedBlurPx = blurPx
        appliedScale = clampedScale
        appliedFps = fps
        MiLiquidBlurApi.setPassTextureScale(this, clampedScale)
        MiLiquidBlurApi.setMiPassBlurFps(this, fps)
        MiLiquidBlurApi.setPassWindowBlurEnabled(this, true)
        MiLiquidBlurApi.setMiBackgroundBlurMode(this, 1)
        MiLiquidBlurApi.setMiBackgroundBlurRadius(this, blurPx)
        MiLiquidBlurApi.disableMiBackgroundContainBelow(this, true)
        invalidate()
    }

    override fun dispatchTouchEvent(event: MotionEvent?): Boolean = false

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (desiredActive && isShown) {
            isBlurActive = false
            updatePassBlur(
                blurPx = appliedBlurPx.coerceAtLeast(0),
                samplingScale = if (appliedScale.isNaN()) 0.35f else appliedScale,
                fps = if (appliedFps == Int.MIN_VALUE) 60 else appliedFps,
                active = true,
            )
        }
    }

    override fun onDetachedFromWindow() {
        isBlurActive = false
        MiLiquidBlurApi.setMiBackgroundBlurMode(this, 0)
        MiLiquidBlurApi.setPassWindowBlurEnabled(this, false)
        MiLiquidBlurApi.disableMiBackgroundContainBelow(this, false)
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        // Intentionally empty: acts purely as MIUI pass-window blur container.
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (!isVisible) {
            updatePassBlur(appliedBlurPx.coerceAtLeast(0), if (appliedScale.isNaN()) 0.35f else appliedScale, appliedFps, false)
        } else {
            controllerRef.get()?.syncVisibility()
        }
    }
}

/**
 * Primary backdrop controller backed by MIUI pass-window blur + `RenderNode.setBackdropRenderEffect`.
 */
internal class SystemBackdropController(
    root: View,
    initialSettings: ExpandedIslandLiquidGlassSettings,
    private val module: XposedModule,
    private val logTag: String,
    private val onRelease: (SystemBackdropController) -> Unit,
) : IslandBackdropProvider, ViewTreeObserver.OnDrawListener {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val rootRef = WeakReference(root)
    private val drawables = ArrayList<WeakReference<ExpandedIslandLiquidGlassDrawable>>()
    private var backdropViewRef: WeakReference<IslandLiquidBackdropView>? = null
    private var attachListener: View.OnAttachStateChangeListener? = null
    private var layoutListener: View.OnLayoutChangeListener? = null
    private var observerRef: WeakReference<ViewTreeObserver>? = null
    private var drawListenerRegistered = false
    private var directFallbackMode = false
    private var hostCreatePosted = false

    @Volatile
    var settings: ExpandedIslandLiquidGlassSettings = initialSettings
        private set
    @Volatile
    var isReleased = false
        private set

    private var frameSeq = 0L
    private var cachedTransformHint = 0
    private var cachedRootW = -1
    private var cachedRootH = -1
    private var lastTransformCheckMs = 0L

    init {
        attachToRoot(root)
    }

    fun currentFrameSeq(): Long = frameSeq

    private fun blurRadiusPx(density: Float): Int =
        ((density * DEFAULT_BACKDROP_BLUR_DP) / 0.45f).roundToInt().coerceIn(1, 400)

    private fun attachToRoot(root: View) {
        if (attachListener == null) {
            val listener = object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) {
                    if (!isReleased) registerDrawListener(v)
                }

                override fun onViewDetachedFromWindow(v: View) {
                    unregisterDrawListener(v)
                    backdropViewRef?.get()?.updatePassBlur(0, settings.samplingScale(), settings.samplingRateFps, false)
                }
            }
            attachListener = listener
            root.addOnAttachStateChangeListener(listener)
        }
        if (layoutListener == null) {
            val l = View.OnLayoutChangeListener { v, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
                if (isReleased) return@OnLayoutChangeListener
                val newW = right - left
                val newH = bottom - top
                val oldW = oldRight - oldLeft
                val oldH = oldBottom - oldTop
                if (newW != oldW || newH != oldH) {
                    backdropViewRef?.get()?.syncBoundsToParent()
                    onHostWindowTransitionRefresh()
                }
            }
            layoutListener = l
            root.addOnLayoutChangeListener(l)
        }
        if (root.isAttachedToWindow) {
            registerDrawListener(root)
        }
    }

    private fun registerDrawListener(root: View) {
        if (drawListenerRegistered || isReleased) return
        runCatching {
            val vto = root.viewTreeObserver
            if (vto != null && vto.isAlive) {
                vto.addOnDrawListener(this)
                observerRef = WeakReference(vto)
                drawListenerRegistered = true
            }
        }
    }

    private fun unregisterDrawListener(root: View?) {
        if (!drawListenerRegistered) return
        val vto = observerRef?.get()?.takeIf { it.isAlive } ?: root?.viewTreeObserver
        if (vto != null && vto.isAlive) {
            try {
                vto.removeOnDrawListener(this)
            } catch (_: IllegalStateException) {
                mainHandler.post {
                    runCatching { if (vto.isAlive) vto.removeOnDrawListener(this) }
                }
            } catch (_: Throwable) {
            }
        }
        observerRef = null
        drawListenerRegistered = false
    }

    override fun register(drawable: ExpandedIslandLiquidGlassDrawable) {
        isReleased = false
        if (!drawListenerRegistered) {
            rootRef.get()?.let(::attachToRoot)
        }
        synchronized(drawables) {
            for (i in drawables.size - 1 downTo 0) {
                val existing = drawables[i].get()
                if (existing == null) drawables.removeAt(i)
                else if (existing === drawable) return
            }
            drawables.add(WeakReference(drawable))
        }
    }

    override fun unregister(drawable: ExpandedIslandLiquidGlassDrawable) {
        val empty = synchronized(drawables) {
            for (i in drawables.size - 1 downTo 0) {
                val existing = drawables[i].get()
                if (existing == null || existing === drawable) drawables.removeAt(i)
            }
            drawables.isEmpty()
        }
        if (!empty || isReleased) return
        isReleased = true
        val root = rootRef.get()
        unregisterDrawListener(root)
        attachListener?.let { listener ->
            runCatching { root?.removeOnAttachStateChangeListener(listener) }
        }
        attachListener = null
        layoutListener?.let { l ->
            runCatching { root?.removeOnLayoutChangeListener(l) }
        }
        layoutListener = null
        backdropViewRef?.get()?.let(::removeBackdropView)
        backdropViewRef = null
        onRelease(this)
    }

    override fun onSettingsChanged(settings: ExpandedIslandLiquidGlassSettings) {
        this.settings = settings
        val root = rootRef.get() ?: return
        val density = root.resources.displayMetrics.density
        val blurPx = blurRadiusPx(density)
        val scale = settings.samplingScale()
        val fps = settings.samplingRateFps
        val host = backdropViewRef?.get()
        if (host != null && host.isBlurActive) {
            host.updatePassBlur(blurPx, scale, fps, true)
        } else if (directFallbackMode) {
            synchronized(drawables) {
                for (i in drawables.size - 1 downTo 0) {
                    val d = drawables[i].get()
                    val v = d?.targetView()
                    if (v != null && v.isAttachedToWindow) {
                        MiLiquidBlurApi.setPassTextureScale(v, scale)
                        MiLiquidBlurApi.setMiPassBlurFps(v, fps)
                        MiLiquidBlurApi.setMiBackgroundBlurRadius(v, blurPx)
                    }
                }
            }
        }
    }

    /**
     * Forces backdrop bounds, shader transforms, and a follow-up VSync redraw whenever
     * `DynamicIslandWindowView` resizes or settles after an expand/collapse animation so the
     * compositor never holds onto a pre-resize pass-blur texture until the next unrelated tick.
     */
    fun onHostWindowTransitionRefresh() {
        if (isReleased) return
        val root = rootRef.get() ?: return
        val host = backdropViewRef?.get()
        host?.syncBoundsToParent()
        syncVisibility()
        markAndInvalidateAllTargets()
        root.postOnAnimation {
            if (!isReleased) {
                backdropViewRef?.get()?.syncBoundsToParent()
                markAndInvalidateAllTargets()
            }
        }
    }

    fun bindView(view: View, density: Float, active: Boolean, inDrawPass: Boolean): Boolean {
        MiLiquidBlurApi.clearMiBackgroundBlendColor(view)
        MiLiquidBlurApi.setMiViewMaterialType(view, 0)
        if (!active) {
            MiLiquidBlurApi.setMiViewBlurMode(view, 0)
            MiLiquidBlurApi.chooseBackgroundBlurContainer(view, null)
            MiLiquidBlurApi.clearBlurEnhanceFlag(view)
            return true
        }
        val blurPx = blurRadiusPx(density)
        val scale = settings.samplingScale()
        val fps = settings.samplingRateFps
        val host = ensureBackdropView(canAddNow = !inDrawPass)
        if (host != null) {
            if (inDrawPass || hasVisibleTarget()) {
                host.updatePassBlur(blurPx, scale, fps, true)
            }
            MiLiquidBlurApi.setMiBackgroundBlurMode(view, 0)
            MiLiquidBlurApi.setMiBackgroundBlurRadius(view, 0)
            MiLiquidBlurApi.setPassWindowBlurEnabled(view, false)
            MiLiquidBlurApi.chooseBackgroundBlurContainer(view, host)
            MiLiquidBlurApi.clearBlurEnhanceFlag(view)
            MiLiquidBlurApi.setMiViewBlurMode(view, 1)
            return true
        }
        if (!directFallbackMode || !view.isAttachedToWindow) return false
        MiLiquidBlurApi.chooseBackgroundBlurContainer(view, null)
        MiLiquidBlurApi.setPassTextureScale(view, scale)
        MiLiquidBlurApi.setMiPassBlurFps(view, fps)
        MiLiquidBlurApi.setPassWindowBlurEnabled(view, true)
        MiLiquidBlurApi.setMiBackgroundBlurMode(view, 1)
        MiLiquidBlurApi.setMiBackgroundBlurRadius(view, blurPx)
        MiLiquidBlurApi.disableMiBackgroundContainBelow(view, true)
        MiLiquidBlurApi.clearBlurEnhanceFlag(view)
        MiLiquidBlurApi.setMiViewBlurMode(view, 1)
        return true
    }

    fun ensureHostActive(density: Float) {
        if (isReleased || directFallbackMode) return
        val host = backdropViewRef?.get() ?: return
        host.updatePassBlur(blurRadiusPx(density), settings.samplingScale(), settings.samplingRateFps, true)
    }

    fun syncVisibility() {
        val root = rootRef.get()
        val host = backdropViewRef?.get() ?: return
        if (isReleased || root == null || !root.isAttachedToWindow || root.visibility != View.VISIBLE) {
            host.updatePassBlur(0, settings.samplingScale(), settings.samplingRateFps, false)
            return
        }
        val active = hasVisibleTarget()
        val density = root.resources.displayMetrics.density
        host.updatePassBlur(blurRadiusPx(density), settings.samplingScale(), settings.samplingRateFps, active)
    }

    private fun ensureBackdropView(canAddNow: Boolean): IslandLiquidBackdropView? {
        if (isReleased || directFallbackMode) return null
        val root = rootRef.get() ?: return null
        if (!root.isAttachedToWindow) return null
        if (root !is FrameLayout) {
            directFallbackMode = true
            return null
        }
        val existing = backdropViewRef?.get()
        if (existing != null && existing.parent === root) return existing
        if (!canAddNow) {
            if (!hostCreatePosted) {
                hostCreatePosted = true
                root.post {
                    hostCreatePosted = false
                    if (!isReleased) {
                        ensureBackdropView(canAddNow = true)
                        markAndInvalidateAllTargets()
                    }
                }
            }
            return null
        }
        if (existing != null) removeBackdropView(existing)
        return runCatching {
            val host = IslandLiquidBackdropView(root.context, WeakReference(this))
            root.addView(host, 0, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            host.syncBoundsToParent()
            backdropViewRef = WeakReference(host)
            if (hasVisibleTarget()) {
                val density = root.resources.displayMetrics.density
                host.updatePassBlur(blurRadiusPx(density), settings.samplingScale(), settings.samplingRateFps, true)
            }
            host
        }.onFailure { error ->
            HookModuleLogger.log(module, Log.WARN, logTag, "Could not attach IslandLiquidBackdropView, using direct pass-blur", error)
            backdropViewRef = null
            directFallbackMode = true
        }.getOrNull()
    }

    private fun removeBackdropView(host: IslandLiquidBackdropView) {
        runCatching { host.updatePassBlur(0, 0.35f, -1, false) }
        runCatching { (host.parent as? ViewGroup)?.removeView(host) }
    }

    private fun hasVisibleTarget(): Boolean {
        val root = rootRef.get()
        if (isReleased || root == null || !root.isAttachedToWindow || root.visibility != View.VISIBLE) return false
        synchronized(drawables) {
            for (i in drawables.size - 1 downTo 0) {
                val d = drawables[i].get()
                val v = d?.targetView()
                if (d == null || v == null) {
                    drawables.removeAt(i)
                } else if (v.isAttachedToWindow && v.isShown && v.alpha > 0.001f) {
                    return true
                }
            }
        }
        return false
    }

    private fun markAndInvalidateAllTargets() {
        synchronized(drawables) {
            for (i in drawables.size - 1 downTo 0) {
                val d = drawables[i].get()
                if (d == null) {
                    drawables.removeAt(i)
                } else {
                    d.markTransformDirty()
                    d.targetView()?.invalidate()
                }
            }
        }
    }

    override fun onDraw() {
        if (isReleased) {
            mainHandler.post { unregisterDrawListener(rootRef.get()) }
            return
        }
        val root = rootRef.get()
        val host = backdropViewRef?.get()
        if (root == null || root.visibility != View.VISIBLE) {
            host?.updatePassBlur(0, settings.samplingScale(), settings.samplingRateFps, false)
            return
        }
        val seq = ++frameSeq
        val w = root.width
        val h = root.height
        val now = SystemClock.uptimeMillis()
        if (w != cachedRootW || h != cachedRootH || now - lastTransformCheckMs >= 250L) {
            cachedRootW = w
            cachedRootH = h
            lastTransformCheckMs = now
            cachedTransformHint = computeBufferTransformHint(root)
        }
        var visibleCount = 0
        synchronized(drawables) {
            for (i in drawables.size - 1 downTo 0) {
                val d = drawables[i].get()
                val v = d?.targetView()
                if (d == null || v == null) {
                    drawables.removeAt(i)
                } else if (v.isAttachedToWindow && v.isShown && v.alpha > 0.001f) {
                    visibleCount++
                    d.syncSystemBackdropTransform(v, cachedTransformHint, seq, w, h)
                }
            }
        }
        val density = root.resources.displayMetrics.density
        if (visibleCount == 0) {
            if (host != null && host.isBlurActive) {
                host.updatePassBlur(0, settings.samplingScale(), settings.samplingRateFps, false)
            }
        } else if (host != null) {
            if (!host.isBlurActive) {
                host.updatePassBlur(blurRadiusPx(density), settings.samplingScale(), settings.samplingRateFps, true)
                root.postOnAnimation {
                    if (!isReleased) markAndInvalidateAllTargets()
                }
            }
        }
    }

    companion object {
        private const val DEFAULT_BACKDROP_BLUR_DP = 4
    }
}

/**
 * Fallback backdrop provider using `IWindowManager.captureDisplay` + 3-slot `HardwareBufferRenderer`
 * pre-blur, honoring both `samplingResolution` (`setFrameScale`) and `samplingRateFps` (capture cadence).
 */
internal class CaptureBackdropController(
    root: View,
    initialSettings: ExpandedIslandLiquidGlassSettings,
    private val module: XposedModule,
    private val logTag: String,
    private val onRelease: (CaptureBackdropController) -> Unit,
) : IslandBackdropProvider, ViewTreeObserver.OnPreDrawListener {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val rootRef = WeakReference(root)
    private val drawables = ArrayList<WeakReference<ExpandedIslandLiquidGlassDrawable>>()
    private val blurCache = PreBlurCache()

    @Volatile
    var settings: ExpandedIslandLiquidGlassSettings = initialSettings
        private set
    @Volatile
    var isReleased = false
        private set
    @Volatile
    private var capturing = false
    @Volatile
    private var denied = false
    @Volatile
    private var currentShader: BitmapShader? = null
    @Volatile
    private var currentScale = initialSettings.samplingScale()
    @Volatile
    private var lastCaptureMs = 0L

    private var workerThread: HandlerThread? = null
    private var workerHandler: Handler? = null
    private var workerExecutor: Executor? = null

    private var wms: Any? = null
    private var builderCtor: Constructor<*>? = null
    private var setFrameScaleMethod: Method? = null
    private var setExcludeLayerNamesMethod: Method? = null
    private var setExcludeLayersMethod: Method? = null
    private var setMiCaptureModeMethod: Method? = null
    private var setCaptureModeMethod: Method? = null
    private var buildArgsMethod: Method? = null
    private var listenerCtor: Constructor<*>? = null
    private var listenerType = 0
    private var captureDisplayMethod: Method? = null
    private var getHardwareBufferMethod: Method? = null
    private var getColorSpaceMethod: Method? = null
    private var asBitmapMethod: Method? = null

    init {
        initReflection()
        startWorker()
        root.viewTreeObserver?.addOnPreDrawListener(this)
    }

    fun activeShader(): BitmapShader? = currentShader

    fun activeScale(): Float = currentScale

    private fun initReflection() {
        runCatching {
            val wmg = Class.forName("android.view.WindowManagerGlobal")
            wms = wmg.getMethod("getWindowManagerService").invoke(null)
            val builderCls = Class.forName("android.window.ScreenCaptureInternal\$CaptureArgs\$Builder")
            val argsCls = Class.forName("android.window.ScreenCaptureInternal\$CaptureArgs")
            val listenerCls = Class.forName("android.window.ScreenCaptureInternal\$ScreenCaptureListener")
            val bufCls = Class.forName("android.window.ScreenCaptureInternal\$ScreenshotHardwareBuffer")
            builderCtor = builderCls.getDeclaredConstructor().apply { isAccessible = true }
            setFrameScaleMethod = builderCls.getMethod("setFrameScale", Float::class.javaPrimitiveType, Float::class.javaPrimitiveType)
            setExcludeLayerNamesMethod = builderCls.getMethod("setExcludeOrIncludeLayerNames", Array<String>::class.java)
            setExcludeLayersMethod = runCatching {
                builderCls.getMethod("setExcludeLayers", ReflectArray.newInstance(SurfaceControl::class.java, 0).javaClass)
            }.getOrNull()
            setMiCaptureModeMethod = runCatching { builderCls.getMethod("setMiCaptureMode", Int::class.javaPrimitiveType) }.getOrNull()
            setCaptureModeMethod = runCatching { builderCls.getMethod("setCaptureMode", Int::class.javaPrimitiveType) }.getOrNull()
            buildArgsMethod = builderCls.getMethod("build")
            try {
                listenerCtor = listenerCls.getDeclaredConstructor(ObjIntConsumer::class.java).apply { isAccessible = true }
                listenerType = 1
            } catch (_: NoSuchMethodException) {
                listenerCtor = listenerCls.getDeclaredConstructor(Executor::class.java, Consumer::class.java).apply { isAccessible = true }
                listenerType = 2
            }
            getHardwareBufferMethod = bufCls.getMethod("getHardwareBuffer")
            getColorSpaceMethod = bufCls.getMethod("getColorSpace")
            asBitmapMethod = bufCls.getMethod("asBitmap")
            captureDisplayMethod = Class.forName("android.view.IWindowManager").getMethod(
                "captureDisplay",
                Int::class.javaPrimitiveType,
                argsCls,
                listenerCls,
            )
        }.onFailure { error ->
            denied = true
            HookModuleLogger.log(module, Log.WARN, logTag, "Fallback screen capture unavailable", error)
        }
    }

    private fun startWorker() {
        val thread = HandlerThread("IslandLiquidGlass-Capture")
        thread.start()
        val handler = Handler(thread.looper)
        workerThread = thread
        workerHandler = handler
        workerExecutor = Executor { runnable -> handler.post(runnable) }
    }

    override fun register(drawable: ExpandedIslandLiquidGlassDrawable) {
        synchronized(drawables) {
            for (i in drawables.size - 1 downTo 0) {
                val existing = drawables[i].get()
                if (existing == null) drawables.removeAt(i)
                else if (existing === drawable) return
            }
            drawables.add(WeakReference(drawable))
        }
        requestRefresh()
    }

    override fun unregister(drawable: ExpandedIslandLiquidGlassDrawable) {
        val empty = synchronized(drawables) {
            for (i in drawables.size - 1 downTo 0) {
                val existing = drawables[i].get()
                if (existing == null || existing === drawable) drawables.removeAt(i)
            }
            drawables.isEmpty()
        }
        if (!empty || isReleased) return
        isReleased = true
        runCatching { rootRef.get()?.viewTreeObserver?.removeOnPreDrawListener(this) }
        val thread = workerThread
        val handler = workerHandler
        workerThread = null
        workerHandler = null
        workerExecutor = null
        currentShader = null
        if (handler != null) {
            handler.post { blurCache.release() }
        } else {
            blurCache.release()
        }
        thread?.quitSafely()
        onRelease(this)
    }

    override fun onSettingsChanged(settings: ExpandedIslandLiquidGlassSettings) {
        this.settings = settings
        requestRefresh()
    }

    override fun requestRefresh() {
        scheduleCapture(force = true)
    }

    override fun onPreDraw(): Boolean {
        if (!isReleased && !denied && hasVisibleTarget()) {
            scheduleCapture(force = false)
        }
        return true
    }

    private fun hasVisibleTarget(): Boolean {
        synchronized(drawables) {
            for (i in drawables.size - 1 downTo 0) {
                val v = drawables[i].get()?.targetView()
                if (v == null) drawables.removeAt(i)
                else if (v.isAttachedToWindow && v.isShown && v.alpha > 0.001f) return true
            }
        }
        return false
    }

    private fun scheduleCapture(force: Boolean) {
        if (isReleased || denied || capturing) return
        val handler = workerHandler ?: return
        val now = SystemClock.uptimeMillis()
        val interval = settings.captureIntervalMs()
        if (!force && now - lastCaptureMs < interval) return
        lastCaptureMs = now
        capturing = true
        val scale = settings.samplingScale()
        handler.post { performCapture(scale) }
    }

    private fun performCapture(scale: Float) {
        val root = rootRef.get()
        if (isReleased || denied || root == null) {
            capturing = false
            return
        }
        try {
            val builder = builderCtor?.newInstance() ?: run { capturing = false; return }
            setFrameScaleMethod?.invoke(builder, scale, scale)
            setCaptureModeMethod?.invoke(builder, 1)
            setMiCaptureModeMethod?.invoke(builder, 1)
            setExcludeLayerNamesMethod?.invoke(builder, EXCLUDED_LAYER_NAMES)
            val args = buildArgsMethod?.invoke(builder) ?: run { capturing = false; return }
            val callback: (Any?, Int) -> Unit = { bufferObj, status ->
                handleCaptureResult(bufferObj, status, scale, root.resources.displayMetrics.density)
            }
            val listener = if (listenerType == 1) {
                listenerCtor?.newInstance(ObjIntConsumer<Any?> { obj, status -> callback(obj, status) })
            } else {
                val exec = workerExecutor ?: run { capturing = false; return }
                listenerCtor?.newInstance(exec, Consumer<Any?> { obj -> callback(obj, 0) })
            }
            val displayId = root.display?.displayId ?: 0
            captureDisplayMethod?.invoke(wms, displayId, args, listener)
        } catch (_: SecurityException) {
            denied = true
            capturing = false
        } catch (e: Throwable) {
            if (e.cause is SecurityException) denied = true
            capturing = false
        }
    }

    private fun handleCaptureResult(bufferObj: Any?, status: Int, scale: Float, density: Float) {
        if (isReleased || bufferObj == null || status != 0) {
            capturing = false
            return
        }
        val handler = workerHandler
        if (handler == null) {
            capturing = false
            return
        }
        handler.post {
            try {
                val bitmap: Bitmap? = runCatching {
                    val hb = getHardwareBufferMethod?.invoke(bufferObj) as? HardwareBuffer
                    val cs = getColorSpaceMethod?.invoke(bufferObj) as? ColorSpace
                    if (hb != null) Bitmap.wrapHardwareBuffer(hb, cs) else null
                }.getOrNull() ?: runCatching {
                    asBitmapMethod?.invoke(bufferObj) as? Bitmap
                }.getOrNull()

                if (bitmap != null && !bitmap.isRecycled && !isReleased) {
                    val blurRadius = density * 4f * scale
                    val shader = blurCache.resolve(bitmap, blurRadius)
                    if (shader != null) {
                        currentShader = shader
                        currentScale = scale
                        mainHandler.post {
                            if (!isReleased) invalidateTargets()
                        }
                    }
                }
            } finally {
                capturing = false
            }
        }
    }

    private fun invalidateTargets() {
        synchronized(drawables) {
            for (i in drawables.size - 1 downTo 0) {
                val v = drawables[i].get()?.targetView()
                if (v == null) drawables.removeAt(i) else v.invalidate()
            }
        }
    }

    companion object {
        private val EXCLUDED_LAYER_NAMES = arrayOf(
            "DynamicIslandWindow#",
            "NotificationShade#",
            "StatusBar#",
            "StatusBar1#",
            "NavigationBar0#",
            "ShellDropTarget#",
            "MiuiShellDropTarget#",
            "NotificationModalWindowManager#",
            "gxzw_anim#",
            "gxzw_touch#",
            "VolumePanelDialogController#",
            "SecondaryHomeHandle0#",
        )
    }
}

/**
 * 3-slot HardwareBufferRenderer pre-blur ring for fallback bitmap mode.
 */
private class PreBlurCache {
    private class Slot {
        var buffer: HardwareBuffer? = null
        var renderer: HardwareBufferRenderer? = null
        var bitmap: Bitmap? = null
        var shader: BitmapShader? = null
    }

    private val slots = Array(3) { Slot() }
    private val blurNode = RenderNode("IslandLGPreBlur")
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private var slotIndex = 0
    private var bufW = 0
    private var bufH = 0
    private var bufCs: ColorSpace? = null
    private var lastBlur = Float.NaN
    private var cachedEffect: RenderEffect? = null
    private var released = false

    @Synchronized
    fun resolve(src: Bitmap, blurRadiusPx: Float): BitmapShader? {
        if (released || src.isRecycled) return null
        val w = src.width
        val h = src.height
        if (w <= 0 || h <= 0) return null
        if (blurRadiusPx <= 0.05f || Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            return linearShader(src)
        }
        return runCatching {
            val cs = src.colorSpace ?: ColorSpace.get(ColorSpace.Named.SRGB)
            if (w != bufW || h != bufH || cs != bufCs) {
                slots.forEach(::releaseSlot)
                bufW = w
                bufH = h
                bufCs = cs
                slotIndex = 0
            }
            val slot = slots[slotIndex]
            slotIndex = (slotIndex + 1) % slots.size
            if (slot.buffer == null || slot.buffer!!.isClosed ||
                slot.renderer == null || slot.renderer!!.isClosed ||
                slot.bitmap == null || slot.shader == null
            ) {
                releaseSlot(slot)
                val hb = HardwareBuffer.create(
                    w, h, HardwareBuffer.RGBA_8888, 1,
                    HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE or HardwareBuffer.USAGE_GPU_COLOR_OUTPUT,
                )
                val rnd = HardwareBufferRenderer(hb)
                val wrapped = Bitmap.wrapHardwareBuffer(hb, cs)
                if (wrapped == null) {
                    rnd.close()
                    hb.close()
                    return@runCatching linearShader(src)
                }
                slot.buffer = hb
                slot.renderer = rnd
                slot.bitmap = wrapped
                slot.shader = linearShader(wrapped)
            }
            if (cachedEffect == null || abs(blurRadiusPx - lastBlur) > 0.05f) {
                cachedEffect = RenderEffect.createBlurEffect(blurRadiusPx, blurRadiusPx, Shader.TileMode.CLAMP)
                lastBlur = blurRadiusPx
            }
            blurNode.setRenderEffect(cachedEffect)
            blurNode.setPosition(0, 0, w, h)
            val rec = blurNode.beginRecording(w, h)
            try {
                rec.drawBitmap(src, 0f, 0f, paint)
            } finally {
                blurNode.endRecording()
            }
            slot.renderer!!.setContentRoot(blurNode)
            val latch = CountDownLatch(1)
            val holder = arrayOfNulls<HardwareBufferRenderer.RenderResult>(1)
            val req = slot.renderer!!.obtainRenderRequest()
            req.setColorSpace(cs)
            req.draw(DIRECT_EXECUTOR) { res ->
                holder[0] = res
                latch.countDown()
            }
            if (!latch.await(100L, TimeUnit.MILLISECONDS)) return@runCatching linearShader(src)
            val result = holder[0]
            if (result == null || result.status != HardwareBufferRenderer.RenderResult.SUCCESS) {
                return@runCatching linearShader(src)
            }
            result.fence.use { fence ->
                if (fence.isValid) fence.await(Duration.ofMillis(60L))
            }
            slot.shader
        }.getOrElse { linearShader(src) }
    }

    private fun linearShader(bmp: Bitmap): BitmapShader =
        BitmapShader(bmp, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
            setFilterMode(BitmapShader.FILTER_MODE_LINEAR)
        }

    private fun releaseSlot(slot: Slot) {
        slot.shader = null
        slot.bitmap = null
        runCatching { if (slot.renderer?.isClosed == false) slot.renderer?.close() }
        slot.renderer = null
        runCatching { if (slot.buffer?.isClosed == false) slot.buffer?.close() }
        slot.buffer = null
    }

    @Synchronized
    fun release() {
        released = true
        slots.forEach(::releaseSlot)
        blurNode.setRenderEffect(null)
        blurNode.discardDisplayList()
        cachedEffect = null
        lastBlur = Float.NaN
        bufW = 0
        bufH = 0
        bufCs = null
    }

    companion object {
        private val DIRECT_EXECUTOR = Executor { it.run() }
    }
}

/**
 * Drawable installed as the background of an expanded Super Island view (`expanded_view` /
 * `fake_expanded_view`). Renders AGSL Liquid Glass refraction & prismatic dispersion via native
 * `RenderNode.setBackdropRenderEffect` (or bitmap-shader fallback).
 */
internal class ExpandedIslandLiquidGlassDrawable(
    view: View,
    val originalBackground: Drawable?,
    private val provider: IslandBackdropProvider,
    initialSettings: ExpandedIslandLiquidGlassSettings,
    initialVersion: Long,
    private val versionSupplier: () -> Long,
    private val settingsSupplier: () -> ExpandedIslandLiquidGlassSettings,
    private val onDetachedCleanup: (View) -> Unit,
    private val cornerRadiusSupplier: (() -> Float)? = null,
    private val respectDrawableBounds: Boolean = false,
) : Drawable() {
    private val viewRef = WeakReference(view)
    private val density = view.resources.displayMetrics.density.coerceAtLeast(1f)
    private val islandCornerRadiusPx = resolveIslandRadiusPx(view, density)

    private var settings = initialSettings
    private var appliedVersion = initialVersion
    private var drawableAlpha = 255
    private var colorFilterRef: ColorFilter? = null
    private var released = false

    private var savedOverlappingKnown = false
    private var savedOverlappingValue = true
    private var backdropBound = false
    private var backdropActive = false

    // SystemBackdrop RenderNode & AGSL shaders
    private var backdropNode: RenderNode? = null
    private var backdropPlainShader: RuntimeShader? = null
    private var backdropDispersionShader: RuntimeShader? = null
    private var usingDispersion = false
    private var shaderEnabled = false
    private var uniformDirty = true

    // Fallback BitmapShader AGSL shaders & highlight RenderNode
    private var bitmapPlainShader: RuntimeShader? = null
    private var bitmapDispersionShader: RuntimeShader? = null
    private var bitmapPaint: Paint? = null
    private var boundBitmapShader: BitmapShader? = null
    private var highlightNode: RenderNode? = null
    private var highlightShader: RuntimeShader? = null
    private var highlightStrokePaint: Paint? = null
    private var highlightLayerPaint: Paint? = null
    private var highlightPath: Path? = null
    private var hlLastW = -1
    private var hlLastH = -1
    private var hlLastR = Float.NaN
    private var hlPadding = 2

    private val fallbackTintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val drawBounds = RectF()
    private val clipOutline = Outline()
    private val clipPath = Path()
    private val tmpRect = Rect()
    private val clipRectF = RectF()
    private val mappedRectF = RectF()
    private val viewMatrix = Matrix()
    private val invMatrix = Matrix()
    private val rotMatrix = Matrix()
    private val matVals = FloatArray(9)
    private val invVals = FloatArray(9)
    private val rotVals = FloatArray(9)
    private val viewLoc = IntArray(2)
    private val rootLoc = IntArray(2)

    private var lastOutlineW = -1
    private var lastOutlineH = -1
    private var lastOutlineR = Float.NaN
    private var nodeW = -1
    private var nodeH = -1
    private var lastNodeAlpha = Float.NaN
    private var lastFrameSeq = -1L

    // Cached uniform values to avoid redundant JNI calls
    private var uW = Float.NaN
    private var uH = Float.NaN
    private var uCorner = Float.NaN
    private var uRefractH = Float.NaN
    private var uRefractA = Float.NaN
    private var uDepth = Float.NaN
    private var uCurvature = Float.NaN
    private var uChromatic = Float.NaN
    private var uDispSpread = Float.NaN
    private var uSat = Float.NaN
    private var uContrast = Float.NaN
    private var uTintColor = 0
    private var uTintColorSet = false
    private var uSurfX = Float.NaN
    private var uSurfY = Float.NaN
    private var uSurfZ = Float.NaN
    private var uSurfW = Float.NaN
    private var uToneX = Float.NaN
    private var uToneY = Float.NaN
    private var uToneZ = Float.NaN
    private var uHlColor = 0
    private var uHlColorSet = false
    private var uHlAlpha = Float.NaN
    private var uHlP0 = Float.NaN
    private var uHlP1 = Float.NaN
    private var uHlP2 = Float.NaN
    private var uHlP3 = Float.NaN
    private var uHlAngle = Float.NaN
    private var uXformMode = Float.NaN
    private var uInvM0 = Float.NaN
    private var uInvM1 = Float.NaN
    private var uInvM2 = Float.NaN
    private var uInvM3 = Float.NaN
    private var uInvTx = Float.NaN
    private var uInvTy = Float.NaN
    private var uInvP0 = Float.NaN
    private var uInvP1 = Float.NaN
    private var uInvP2 = Float.NaN
    private var uFwdM0 = Float.NaN
    private var uFwdM1 = Float.NaN
    private var uFwdM2 = Float.NaN
    private var uFwdM3 = Float.NaN
    private var uFwdTx = Float.NaN
    private var uFwdTy = Float.NaN
    private var uFwdP0 = Float.NaN
    private var uFwdP1 = Float.NaN
    private var uFwdP2 = Float.NaN

    private val attachListener = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(v: View) {
            if (!released && provider is SystemBackdropController) {
                ensureBackdropBound(v, inDrawPass = false)
            }
        }

        override fun onViewDetachedFromWindow(v: View) {
            if (provider is SystemBackdropController) {
                backdropBound = false
                backdropActive = false
            }
        }
    }

    init {
        updateFallbackTintPaint()
        view.addOnAttachStateChangeListener(attachListener)
        if (provider is SystemBackdropController) {
            initSystemBackdrop(view)
        } else {
            initBitmapFallback()
        }
    }

    fun targetView(): View? = viewRef.get()

    fun markTransformDirty() {
        uXformMode = Float.NaN
        uInvTx = Float.NaN
        uFwdTx = Float.NaN
        uniformDirty = true
    }

    fun onSettingsUpdated(next: ExpandedIslandLiquidGlassSettings, version: Long) {
        settings = next
        appliedVersion = version
        uniformDirty = true
        updateFallbackTintPaint()
        invalidateSelf()
    }

    fun release() {
        if (released) return
        released = true
        val view = viewRef.get()
        if (view != null) {
            runCatching { view.removeOnAttachStateChangeListener(attachListener) }
            if (savedOverlappingKnown) {
                runCatching { view.forceHasOverlappingRendering(savedOverlappingValue) }
                runCatching { MiLiquidBlurApi.getRenderNode(view)?.setHasOverlappingRendering(savedOverlappingValue) }
                savedOverlappingKnown = false
            }
            onDetachedCleanup(view)
        }
        backdropNode?.let { node ->
            MiLiquidBlurApi.setBackdropRenderEffect(node, null)
            node.discardDisplayList()
        }
        backdropNode = null
        highlightNode?.discardDisplayList()
        highlightNode = null
        backdropPlainShader = null
        backdropDispersionShader = null
        bitmapPlainShader = null
        bitmapDispersionShader = null
        boundBitmapShader = null
        provider.unregister(this)
    }

    private fun initSystemBackdrop(view: View) {
        if (view.layerType == View.LAYER_TYPE_HARDWARE) {
            view.setLayerType(View.LAYER_TYPE_NONE, null)
        }
        disableOverlappingRendering(view)
        backdropPlainShader = runCatching { RuntimeShader(SHADER_BACKDROP_PLAIN) }.getOrNull()
        backdropNode = RenderNode("IslandLiquidGlassBackdrop")
        uniformDirty = true
        if (view.isAttachedToWindow) {
            ensureBackdropBound(view, inDrawPass = false)
        }
    }

    private fun initBitmapFallback() {
        bitmapPlainShader = runCatching { RuntimeShader(SHADER_BITMAP_PLAIN) }.getOrNull()
        bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = bitmapPlainShader
        }
    }

    private fun disableOverlappingRendering(view: View) {
        if (!savedOverlappingKnown) {
            savedOverlappingValue = view.hasOverlappingRendering()
            savedOverlappingKnown = true
        }
        if (view.hasOverlappingRendering()) {
            view.forceHasOverlappingRendering(false)
        }
        runCatching { MiLiquidBlurApi.getRenderNode(view)?.setHasOverlappingRendering(false) }
    }

    private fun ensureBackdropBound(view: View, inDrawPass: Boolean): Boolean {
        val sys = provider as? SystemBackdropController ?: return false
        if (!view.isAttachedToWindow) return false
        val wantActive = drawableAlpha > 0
        if (backdropBound && backdropActive == wantActive) return true
        val ok = sys.bindView(view, density, wantActive, inDrawPass)
        if (ok) {
            backdropBound = true
            backdropActive = wantActive
            if (wantActive) lastOutlineW = -1
        }
        return ok
    }

    private fun updateFallbackTintPaint() {
        val alpha = (SURFACE_TINT_ALPHA * (drawableAlpha / 255f) * 255f).roundToInt().coerceIn(0, 255)
        fallbackTintPaint.color = (alpha shl 24) or (SURFACE_TINT_RGB and 0x00FFFFFF)
    }

    private fun syncSettingsIfNeeded() {
        val latest = versionSupplier()
        if (latest != appliedVersion) {
            settings = settingsSupplier()
            appliedVersion = latest
            uniformDirty = true
            updateFallbackTintPaint()
        }
    }

    override fun draw(canvas: Canvas) {
        if (released) return
        val view = viewRef.get() ?: return
        val left: Int
        val top: Int
        val w: Int
        val h: Int
        if (respectDrawableBounds && bounds.width() > 0 && bounds.height() > 0) {
            left = bounds.left
            top = bounds.top
            w = bounds.width()
            h = bounds.height()
        } else {
            left = 0
            top = 0
            w = view.width.takeIf { it > 0 } ?: view.measuredWidth
            h = view.height.takeIf { it > 0 } ?: view.measuredHeight
            if (w <= 0 || h <= 0) return
            if (bounds.width() != w || bounds.height() != h) {
                setBounds(0, 0, w, h)
            }
        }
        if (w <= 0 || h <= 0) return
        drawBounds.set(0f, 0f, w.toFloat(), h.toFloat())
        val radius = cornerRadiusSupplier?.invoke() ?: islandCornerRadiusPx
        val corner = min(radius, min(w, h) * 0.5f).coerceAtLeast(0f)
        syncSettingsIfNeeded()

        val translated = left != 0 || top != 0
        if (translated) {
            canvas.save()
            canvas.translate(left.toFloat(), top.toFloat())
        }
        try {
            if (provider is SystemBackdropController) {
                drawSystemBackdrop(canvas, view, provider, w, h, corner)
            } else if (provider is CaptureBackdropController) {
                drawBitmapFallback(canvas, view, provider, w, h, corner)
            }
        } finally {
            if (translated) canvas.restore()
        }
    }

    private fun drawSystemBackdrop(
        canvas: Canvas,
        view: View,
        sys: SystemBackdropController,
        w: Int,
        h: Int,
        corner: Float,
    ) {
        if (view.layerType == View.LAYER_TYPE_HARDWARE) {
            view.setLayerType(View.LAYER_TYPE_NONE, null)
        }
        if (!savedOverlappingKnown || view.hasOverlappingRendering()) {
            disableOverlappingRendering(view)
        }
        if (drawableAlpha <= 0) {
            if (backdropActive) {
                backdropActive = false
                sys.bindView(view, density, active = false, inDrawPass = true)
            }
            return
        }
        if (backdropBound && backdropActive) {
            sys.ensureHostActive(density)
        } else if (!ensureBackdropBound(view, inDrawPass = true)) {
            canvas.drawRoundRect(drawBounds, corner, corner, fallbackTintPaint)
            view.postInvalidateOnAnimation()
            return
        }
        val node = backdropNode
        if (backdropPlainShader == null || node == null || !canvas.isHardwareAccelerated) {
            canvas.drawRoundRect(drawBounds, corner, corner, fallbackTintPaint)
            return
        }

        if (w != lastOutlineW || h != lastOutlineH || corner != lastOutlineR) {
            lastOutlineW = w
            lastOutlineH = h
            lastOutlineR = corner
            MiLiquidBlurApi.clearBlurEnhanceFlag(view)
            val pathRadius = if (corner >= max(w, h) * 0.5f - 1f) {
                (min(w, h) * 0.5f - 0.5f).coerceAtLeast(0f)
            } else {
                corner
            }
            clipPath.rewind()
            clipPath.addRoundRect(0f, 0f, w.toFloat(), h.toFloat(), pathRadius, pathRadius, Path.Direction.CW)
            MiLiquidBlurApi.setMiBackgroundBlurPath(view, clipPath)
            clipOutline.setRoundRect(0, 0, w, h, corner)
            node.setOutline(clipOutline)
            node.clipToOutline = true
            node.clipToBounds = true
            node.setHasOverlappingRendering(false)
        }
        if (w != nodeW || h != nodeH) {
            node.setPosition(0, 0, w, h)
            node.beginRecording(w, h)
            node.endRecording()
            nodeW = w
            nodeH = h
            uniformDirty = true
        }

        val frameSeq = sys.currentFrameSeq()
        val needsRebuild = uniformDirty ||
            w.toFloat() != uW ||
            h.toFloat() != uH ||
            corner != uCorner ||
            lastFrameSeq != frameSeq ||
            lastFrameSeq < 0L

        if (needsRebuild) {
            updateSystemShaderAndEffect(view, w, h, corner, frameSeq)
        }

        if (shaderEnabled) {
            val alphaF = drawableAlpha / 255f
            if (alphaF != lastNodeAlpha) {
                node.alpha = alphaF
                lastNodeAlpha = alphaF
            }
            canvas.drawRenderNode(node)
        }
    }

    private fun updateSystemShaderAndEffect(view: View, w: Int, h: Int, corner: Float, frameSeq: Long) {
        val refractH = scaledRefractionThickness(w, h)
        val refractA = scaledRefractionAmount(w, h)
        val hasRefraction = refractH > 0.001f && refractA > 0.001f
        val wantDispersion = hasRefraction && settings.dispersionStrength > 0.0005f
        val noFilter = colorFilterRef == null
        val hlAlpha = if (noFilter) HIGHLIGHT_ALPHA else 0f
        val hlStrokePx = computeHighlightHalfWidth(w, h)
        val hasHighlight = hlAlpha > 0.001f && hlStrokePx > 0f

        var active = hasRefraction || noFilter
        var shader: RuntimeShader? = null
        var actualDispersion = false
        if (active) {
            if (wantDispersion) {
                if (backdropDispersionShader == null) {
                    backdropDispersionShader = runCatching { RuntimeShader(SHADER_BACKDROP_DISPERSION) }.getOrNull()
                }
                if (backdropDispersionShader != null) {
                    shader = backdropDispersionShader
                    actualDispersion = true
                } else {
                    shader = backdropPlainShader
                }
            } else {
                shader = backdropPlainShader
            }
        }
        if (shader == null) active = false

        var dirty = uniformDirty
        if (actualDispersion != usingDispersion || active != shaderEnabled) {
            resetUniformCache()
            usingDispersion = actualDispersion
            shaderEnabled = active
            dirty = true
        }

        if (active && shader != null) {
            if (w.toFloat() != uW || h.toFloat() != uH) {
                shader.setFloatUniform("size", w.toFloat(), h.toFloat())
                uW = w.toFloat()
                uH = h.toFloat()
                dirty = true
            }
            if (applyOpticalUniforms(shader, corner, if (hasRefraction) refractH else 0f, if (hasRefraction) refractA else 0f, actualDispersion, isBackdrop = true)) {
                dirty = true
            }
            if (applySurfaceUniforms(shader, noFilter)) {
                dirty = true
            }
            if (applyTransformUniforms(shader, view, w, h, -1, 0, 0, fromOnDraw = false)) {
                dirty = true
            }
            lastFrameSeq = frameSeq
            if (applyHighlightUniforms(shader, hasHighlight, hlAlpha, hlStrokePx)) {
                dirty = true
            }
        }

        if (dirty) {
            MiLiquidBlurApi.setBackdropRenderEffect(
                backdropNode,
                if (active && shader != null) RenderEffect.createRuntimeShaderEffect(shader, "backdrop") else null,
            )
            uniformDirty = false
        }
    }

    fun syncSystemBackdropTransform(view: View, transformHint: Int, seq: Long, rootW: Int, rootH: Int) {
        if (released || !backdropActive || !shaderEnabled || backdropNode == null || nodeW <= 0 || nodeH <= 0 || uW.isNaN()) {
            return
        }
        val shader = (if (usingDispersion) backdropDispersionShader else backdropPlainShader) ?: return
        val changed = applyTransformUniforms(shader, view, nodeW, nodeH, transformHint, rootW, rootH, fromOnDraw = true)
        lastFrameSeq = seq
        if (changed) {
            MiLiquidBlurApi.setBackdropRenderEffect(
                backdropNode,
                RenderEffect.createRuntimeShaderEffect(shader, "backdrop"),
            )
        }
    }

    private fun drawBitmapFallback(
        canvas: Canvas,
        view: View,
        cap: CaptureBackdropController,
        w: Int,
        h: Int,
        corner: Float,
    ) {
        val tex = cap.activeShader()
        val paint = bitmapPaint
        if (tex == null || bitmapPlainShader == null || paint == null || !canvas.isHardwareAccelerated) {
            if (tex == null) {
                cap.requestRefresh()
                view.postInvalidateOnAnimation()
            }
            canvas.drawRoundRect(drawBounds, corner, corner, fallbackTintPaint)
            return
        }
        view.getLocationOnScreen(viewLoc)
        view.rootView?.getLocationOnScreen(rootLoc) ?: run { rootLoc[0] = 0; rootLoc[1] = 0 }
        val originX = (viewLoc[0] - rootLoc[0]).toFloat()
        val originY = (viewLoc[1] - rootLoc[1]).toFloat()
        val scale = cap.activeScale()

        val refractH = scaledRefractionThickness(w, h)
        val refractA = scaledRefractionAmount(w, h)
        val hasRefraction = refractH > 0.001f && refractA > 0.001f
        val wantDispersion = hasRefraction && settings.dispersionStrength > 0.0005f
        var shader = bitmapPlainShader!!
        var actualDispersion = false
        if (wantDispersion) {
            if (bitmapDispersionShader == null) {
                bitmapDispersionShader = runCatching { RuntimeShader(SHADER_BITMAP_DISPERSION) }.getOrNull()
            }
            if (bitmapDispersionShader != null) {
                shader = bitmapDispersionShader!!
                actualDispersion = true
            }
        }
        if (actualDispersion != usingDispersion || paint.shader !== shader) {
            resetUniformCache()
            boundBitmapShader = null
            usingDispersion = actualDispersion
            paint.shader = shader
        }
        if (boundBitmapShader !== tex) {
            shader.setInputShader("backdrop", tex)
            boundBitmapShader = tex
        }
        shader.setFloatUniform("size", w.toFloat(), h.toFloat())
        shader.setFloatUniform("origin", originX, originY)
        shader.setFloatUniform("backdropScale", scale)
        applyOpticalUniforms(shader, corner, if (hasRefraction) refractH else 0f, if (hasRefraction) refractA else 0f, actualDispersion, isBackdrop = false)
        applySurfaceUniforms(shader, colorFilterRef == null)
        paint.alpha = drawableAlpha
        paint.colorFilter = colorFilterRef
        canvas.drawRoundRect(drawBounds, corner, corner, paint)
        drawFallbackHighlight(canvas, w, h, corner)
    }

    private fun drawFallbackHighlight(canvas: Canvas, w: Int, h: Int, corner: Float) {
        if (drawableAlpha <= 0 || !canvas.isHardwareAccelerated) return
        val alphaInt = (HIGHLIGHT_ALPHA * 255f).roundToInt().coerceIn(0, 255)
        if (alphaInt <= 0) return
        val halfStroke = computeHighlightHalfWidth(w, h)
        if (halfStroke <= 0f) return

        if (highlightNode == null) {
            val sh = runCatching { RuntimeShader(SHADER_HIGHLIGHT_STROKE) }.getOrNull() ?: return
            sh.setColorUniform("color", HIGHLIGHT_COLOR)
            sh.setFloatUniform("angle", HIGHLIGHT_ANGLE_RAD)
            sh.setFloatUniform("falloff", HIGHLIGHT_FALLOFF)
            highlightShader = sh
            highlightNode = RenderNode("IslandLGHighlight")
            highlightLayerPaint = Paint().apply { blendMode = BlendMode.PLUS }
            highlightStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                shader = sh
                alpha = alphaInt
            }
            highlightPath = Path()
            highlightNode!!.setUseCompositingLayer(true, highlightLayerPaint)
        }
        val node = highlightNode ?: return
        val sh = highlightShader ?: return
        val sp = highlightStrokePaint ?: return
        val path = highlightPath ?: return

        val strokeW = ceil(halfStroke) * 2f
        val blurR = halfStroke * 0.5f * HIGHLIGHT_SOFTNESS
        val pad = max(2, ceil(blurR * 2f + strokeW * 0.5f).toInt())

        if (w != hlLastW || h != hlLastH || corner != hlLastR || pad != hlPadding) {
            sh.setFloatUniform("size", w.toFloat(), h.toFloat())
            sh.setFloatUniform("cornerRadii", corner, corner, corner, corner)
            path.rewind()
            path.addRoundRect(0f, 0f, w.toFloat(), h.toFloat(), corner, corner, Path.Direction.CW)
            sp.strokeWidth = strokeW
            sp.maskFilter = if (blurR > 0f) BlurMaskFilter(blurR, BlurMaskFilter.Blur.NORMAL) else null
            hlLastW = w; hlLastH = h; hlLastR = corner; hlPadding = pad
            val rw = w + pad * 2
            val rh = h + pad * 2
            node.setPosition(0, 0, rw, rh)
            val rec = node.beginRecording(rw, rh)
            try {
                rec.translate(pad.toFloat(), pad.toFloat())
                rec.save()
                rec.clipPath(path)
                rec.drawRoundRect(0f, 0f, w.toFloat(), h.toFloat(), corner, corner, sp)
                rec.restore()
            } finally {
                node.endRecording()
            }
        }
        node.alpha = drawableAlpha / 255f
        val save = canvas.save()
        canvas.translate(-pad.toFloat(), -pad.toFloat())
        canvas.drawRenderNode(node)
        canvas.restoreToCount(save)
    }

    private fun sizeScaleFactor(w: Int, h: Int): Float {
        val minDp = min(w, h) / density
        if (minDp <= 0f) return 1f
        return sqrt(minDp / 76f).coerceIn(0.36f, 1.18f)
    }

    private fun scaledRefractionThickness(w: Int, h: Int): Float {
        val s = sizeScaleFactor(w, h)
        return min(density * settings.refractionThickness * s, min(w, h) * 0.4f)
    }

    private fun scaledRefractionAmount(w: Int, h: Int): Float {
        val s = sizeScaleFactor(w, h)
        val rawH = density * settings.refractionThickness * s
        val rawA = density * settings.refractionAmount * s.toDouble().pow(1.15).toFloat()
        return if (rawH > 0f) min(1f, (min(w, h) * 0.4f) / rawH) * rawA else rawA
    }

    private fun computeHighlightHalfWidth(w: Int, h: Int): Float {
        val s = sizeScaleFactor(w, h)
        val scale = (s * 0.25f + 0.75f).coerceIn(0.78f, 1.05f)
        return min(density * 0.5f * HIGHLIGHT_WIDTH * scale, min(w, h) * 0.5f)
    }

    private fun applyOpticalUniforms(
        shader: RuntimeShader,
        corner: Float,
        refractH: Float,
        refractA: Float,
        dispersion: Boolean,
        isBackdrop: Boolean,
    ): Boolean {
        var dirty = false
        if (corner != uCorner) {
            if (isBackdrop) shader.setFloatUniform("cornerRadius", corner)
            else shader.setFloatUniform("cornerRadii", corner, corner, corner, corner)
            uCorner = corner
            dirty = true
        }
        if (refractH != uRefractH) {
            shader.setFloatUniform("refractionHeight", refractH)
            uRefractH = refractH
            dirty = true
        }
        val negA = -refractA
        if (negA != uRefractA) {
            shader.setFloatUniform("refractionAmount", negA)
            uRefractA = negA
            dirty = true
        }
        if (DEPTH_EFFECT != uDepth) {
            shader.setFloatUniform("depthEffect", DEPTH_EFFECT)
            uDepth = DEPTH_EFFECT
            dirty = true
        }
        if (LENS_CURVATURE != uCurvature) {
            shader.setFloatUniform("lensCurvature", LENS_CURVATURE)
            uCurvature = LENS_CURVATURE
            dirty = true
        }
        if (dispersion) {
            if (settings.dispersionStrength != uChromatic) {
                shader.setFloatUniform("chromaticAberration", settings.dispersionStrength)
                uChromatic = settings.dispersionStrength
                dirty = true
            }
            if (DISPERSION_SPREAD != uDispSpread) {
                shader.setFloatUniform("dispersionSpread", DISPERSION_SPREAD)
                uDispSpread = DISPERSION_SPREAD
                dirty = true
            }
        }
        return dirty
    }

    private fun applySurfaceUniforms(shader: RuntimeShader, enabled: Boolean): Boolean {
        var dirty = false
        val sat = if (enabled) SURFACE_SATURATION else 1f
        if (uSat.isNaN() || sat != uSat) {
            shader.setFloatUniform("saturation", sat)
            uSat = sat
            dirty = true
        }
        val con = 1f
        if (uContrast.isNaN() || con != uContrast) {
            shader.setFloatUniform("contrast", con)
            uContrast = con
            dirty = true
        }
        val tintRgb = if (enabled) SURFACE_TINT_RGB else 0xFF000000.toInt()
        if (!uTintColorSet || tintRgb != uTintColor) {
            shader.setColorUniform("tintRgb", tintRgb)
            uTintColor = tintRgb
            uTintColorSet = true
            dirty = true
        }
        val tintAlpha = if (enabled) SURFACE_TINT_ALPHA else 0f
        val blendModeF = 0f
        val adaptStrength = if (enabled) SURFACE_ADAPTIVE_STRENGTH else 0f
        val edgeDepth = if (enabled) SURFACE_EDGE_DEPTH else 0f
        if (uSurfX.isNaN() || tintAlpha != uSurfX || blendModeF != uSurfY || adaptStrength != uSurfZ || edgeDepth != uSurfW) {
            shader.setFloatUniform("surfaceParams", tintAlpha, blendModeF, adaptStrength, edgeDepth)
            uSurfX = tintAlpha; uSurfY = blendModeF; uSurfZ = adaptStrength; uSurfW = edgeDepth
            dirty = true
        }
        val minL = if (enabled) 0.32f else 0f
        val maxL = if (enabled) 0.56f else 1f
        val exp = 0f
        if (uToneX.isNaN() || minL != uToneX || maxL != uToneY || exp != uToneZ) {
            shader.setFloatUniform("toneParams", minL, maxL, exp, 0f)
            uToneX = minL; uToneY = maxL; uToneZ = exp
            dirty = true
        }
        return dirty
    }

    private fun applyHighlightUniforms(shader: RuntimeShader, hasHighlight: Boolean, hlAlpha: Float, halfWidth: Float): Boolean {
        var dirty = false
        val hlColor = if (hasHighlight) HIGHLIGHT_COLOR else 0xFF000000.toInt()
        val p0 = if (hasHighlight) ceil(halfWidth) else 0f
        val softness = if (hasHighlight) {
            (HIGHLIGHT_SOFTNESS * 0.5f) + (halfWidth * 0.5f * 0.57735f * HIGHLIGHT_SOFTNESS)
        } else 1f
        val p1 = if (hasHighlight) 1f / (1.4142135f * softness) else 1f
        val p2 = if (hasHighlight) softness * 3f + p0 else 0f
        val p3 = if (hasHighlight) HIGHLIGHT_FALLOFF else 1f
        val angleRad = if (hasHighlight) HIGHLIGHT_ANGLE_RAD else 0f

        if (!uHlColorSet || hlColor != uHlColor) {
            shader.setColorUniform("hlRgb", hlColor)
            uHlColor = hlColor
            uHlColorSet = true
            dirty = true
        }
        if (uHlAlpha.isNaN() || hlAlpha != uHlAlpha) {
            shader.setFloatUniform("hlAlpha", hlAlpha)
            uHlAlpha = hlAlpha
            dirty = true
        }
        if (uHlP0.isNaN() || p0 != uHlP0 || p1 != uHlP1 || p2 != uHlP2 || p3 != uHlP3) {
            shader.setFloatUniform("hlParams", p0, p1, p2, p3)
            uHlP0 = p0; uHlP1 = p1; uHlP2 = p2; uHlP3 = p3
            dirty = true
        }
        if (hasHighlight && (uHlAngle.isNaN() || angleRad != uHlAngle)) {
            shader.setFloatUniform("hlNormal", cos(angleRad), sin(angleRad))
            uHlAngle = angleRad
            dirty = true
        } else if (!hasHighlight && uHlAngle.isNaN()) {
            shader.setFloatUniform("hlNormal", 1f, 0f)
            uHlAngle = 0f
            dirty = true
        }
        return dirty
    }

    /**
     * Computes the coordinate transform between local card space and Skia's backdrop texture
     * space, accounting for ancestor translation/scale/outline clipping and display rotation.
     */
    private fun applyTransformUniforms(
        shader: RuntimeShader,
        view: View,
        w: Int,
        h: Int,
        transformHintArg: Int,
        rootW: Int,
        rootH: Int,
        fromOnDraw: Boolean,
    ): Boolean {
        val hint = if (transformHintArg >= 0) transformHintArg else computeBufferTransformHint(view)
        var fastPath = hint == 0 && !MiLiquidBlurApi.isCompositingLayer(view)

        var xformMode = 0f
        var invM0 = 1f; var invM1 = 0f; var invM2 = 0f; var invM3 = 1f
        var invTx = 0f; var invTy = 0f
        var invP0 = 0f; var invP1 = 0f; var invP2 = 1f
        var fwdM0 = 1f; var fwdM1 = 0f; var fwdM2 = 0f; var fwdM3 = 1f
        var fwdTx = 0f; var fwdTy = 0f
        var fwdP0 = 0f; var fwdP1 = 0f; var fwdP2 = 1f
        var transTol = 0.05f

        if (fastPath) {
            clipRectF.set(0f, 0f, w.toFloat(), h.toFloat())
            var clippedEmpty = false
            if (view.getClipBounds(tmpRect)) {
                intersectRectF(clipRectF, tmpRect.left.toFloat(), tmpRect.top.toFloat(), tmpRect.right.toFloat(), tmpRect.bottom.toFloat())
                clippedEmpty = clipRectF.isEmpty
            }
            var tx = 0f
            var ty = 0f
            var hitLayer = false
            var cur: View = view
            while (true) {
                if (!MiLiquidBlurApi.hasIdentityMatrix(cur)) {
                    fastPath = false
                    break
                }
                val parent = cur.parent as? View ?: break
                val dx = (cur.left - parent.scrollX).toFloat()
                val dy = (cur.top - parent.scrollY).toFloat()
                tx += dx
                ty += dy
                if (!clippedEmpty) {
                    clipRectF.offset(dx, dy)
                    applyParentClip(parent, clipRectF)
                    clippedEmpty = clipRectF.isEmpty
                }
                if (MiLiquidBlurApi.isCompositingLayer(parent)) {
                    hitLayer = true
                    break
                }
                cur = parent
            }
            if (fastPath) {
                if (clippedEmpty && fromOnDraw) return false
                if (fromOnDraw && !hitLayer && rootW > 0 && rootH > 0 &&
                    (clipRectF.top >= rootH || clipRectF.bottom <= 0f || clipRectF.left >= rootW || clipRectF.right <= 0f)
                ) {
                    return false
                }
                val originX = floor(max(0f, if (clippedEmpty) tx else clipRectF.left))
                val originY = floor(max(0f, if (clippedEmpty) ty else clipRectF.top))
                invTx = originX - tx
                invTy = originY - ty
                fwdTx = tx - originX
                fwdTy = ty - originY
                if (invTx == 0f && invTy == 0f) {
                    if (uXformMode == 0f) return false
                    shader.setFloatUniform("xformMode", 0f)
                    uXformMode = 0f
                    return true
                }
                xformMode = 1f
                transTol = if (fwdTx == 0f && fwdTy == 0f) 0.05f else 0.35f
            }
        }

        if (!fastPath) {
            viewMatrix.reset()
            clipRectF.set(0f, 0f, w.toFloat(), h.toFloat())
            var hasClip = false
            var clipEmpty = false
            var hitLayer = false
            if (view.getClipBounds(tmpRect) &&
                intersectRectF(clipRectF, tmpRect.left.toFloat(), tmpRect.top.toFloat(), tmpRect.right.toFloat(), tmpRect.bottom.toFloat())
            ) {
                hasClip = true
                clipEmpty = clipRectF.isEmpty
            }
            if (MiLiquidBlurApi.isCompositingLayer(view)) {
                hitLayer = true
            } else {
                var cur: View = view
                while (true) {
                    if (!MiLiquidBlurApi.hasIdentityMatrix(cur)) {
                        val m = cur.matrix
                        if (m != null && !m.isIdentity) {
                            viewMatrix.postConcat(m)
                            if (!clipEmpty) m.mapRect(clipRectF)
                        }
                    }
                    val parent = cur.parent as? View ?: break
                    val dx = (cur.left - parent.scrollX).toFloat()
                    val dy = (cur.top - parent.scrollY).toFloat()
                    viewMatrix.postTranslate(dx, dy)
                    if (!clipEmpty) {
                        clipRectF.offset(dx, dy)
                        if (applyParentClip(parent, clipRectF)) {
                            hasClip = true
                            clipEmpty = clipRectF.isEmpty
                        }
                    }
                    if (MiLiquidBlurApi.isCompositingLayer(parent)) {
                        hitLayer = true
                        break
                    }
                    cur = parent
                }
                if (!hitLayer) {
                    val rw = cur.width.takeIf { it > 0 } ?: cur.measuredWidth
                    val rh = cur.height.takeIf { it > 0 } ?: cur.measuredHeight
                    if (!clipEmpty && rw > 0 && rh > 0 &&
                        intersectRectF(clipRectF, 0f, 0f, rw.toFloat(), rh.toFloat())
                    ) {
                        hasClip = true
                        clipEmpty = clipRectF.isEmpty
                    }
                    if (hint != 0 && rw > 0 && rh > 0) {
                        val rwf = rw.toFloat()
                        val rhf = rh.toFloat()
                        when (hint) {
                            3 -> {
                                rotVals[0] = -1f; rotVals[1] = 0f; rotVals[2] = rwf
                                rotVals[3] = 0f; rotVals[4] = -1f; rotVals[5] = rhf
                                rotVals[6] = 0f; rotVals[7] = 0f; rotVals[8] = 1f
                            }
                            4 -> {
                                rotVals[0] = 0f; rotVals[1] = -1f; rotVals[2] = rhf
                                rotVals[3] = 1f; rotVals[4] = 0f; rotVals[5] = 0f
                                rotVals[6] = 0f; rotVals[7] = 0f; rotVals[8] = 1f
                            }
                            7 -> {
                                rotVals[0] = 0f; rotVals[1] = 1f; rotVals[2] = 0f
                                rotVals[3] = -1f; rotVals[4] = 0f; rotVals[5] = rwf
                                rotVals[6] = 0f; rotVals[7] = 0f; rotVals[8] = 1f
                            }
                            else -> {
                                rotVals[0] = 1f; rotVals[1] = 0f; rotVals[2] = 0f
                                rotVals[3] = 0f; rotVals[4] = 1f; rotVals[5] = 0f
                                rotVals[6] = 0f; rotVals[7] = 0f; rotVals[8] = 1f
                            }
                        }
                        rotMatrix.setValues(rotVals)
                        viewMatrix.postConcat(rotMatrix)
                        if (!clipEmpty) rotMatrix.mapRect(clipRectF)
                    }
                }
            }
            if (fromOnDraw && clipEmpty) return false
            viewMatrix.getValues(matVals)
            val isPureTranslate = matVals[0] == 1f && matVals[1] == 0f && matVals[3] == 0f && matVals[4] == 1f &&
                matVals[6] == 0f && matVals[7] == 0f && matVals[8] == 1f
            mappedRectF.set(0f, 0f, w.toFloat(), h.toFloat())
            viewMatrix.mapRect(mappedRectF)
            val left = if (hasClip && !clipEmpty) max(mappedRectF.left, clipRectF.left) else mappedRectF.left
            val top = if (hasClip && !clipEmpty) max(mappedRectF.top, clipRectF.top) else mappedRectF.top
            val right = if (hasClip && !clipEmpty) min(mappedRectF.right, clipRectF.right) else mappedRectF.right
            val bottom = if (hasClip && !clipEmpty) min(mappedRectF.bottom, clipRectF.bottom) else mappedRectF.bottom
            if (fromOnDraw && (right <= left || bottom <= top)) return false
            val originX = floor(max(0f, left))
            val originY = floor(max(0f, top))
            if (isPureTranslate) {
                invTx = originX - matVals[2]
                invTy = originY - matVals[5]
                fwdTx = matVals[2] - originX
                fwdTy = matVals[5] - originY
                if (invTx == 0f && invTy == 0f) {
                    if (uXformMode == 0f) return false
                    shader.setFloatUniform("xformMode", 0f)
                    uXformMode = 0f
                    return true
                }
                xformMode = 1f
                transTol = if (fwdTx == 0f && fwdTy == 0f) 0.05f else 0.35f
            } else {
                viewMatrix.postTranslate(-originX, -originY)
                if (!viewMatrix.invert(invMatrix)) return false
                viewMatrix.getValues(matVals)
                invMatrix.getValues(invVals)
                invM0 = invVals[0]; invM1 = invVals[1]; invM2 = invVals[3]; invM3 = invVals[4]
                invTx = invVals[2]; invTy = invVals[5]
                invP0 = invVals[6]; invP1 = invVals[7]; invP2 = invVals[8]
                fwdM0 = matVals[0]; fwdM1 = matVals[1]; fwdM2 = matVals[3]; fwdM3 = matVals[4]
                fwdTx = matVals[2]; fwdTy = matVals[5]
                fwdP0 = matVals[6]; fwdP1 = matVals[7]; fwdP2 = matVals[8]
                xformMode = if (invP0 == 0f && invP1 == 0f && invP2 == 1f && fwdP0 == 0f && fwdP1 == 0f && fwdP2 == 1f) 1f else 2f
                transTol = 0.05f
            }
        }

        var dirty = false
        if (uXformMode.isNaN() || xformMode != uXformMode) {
            shader.setFloatUniform("xformMode", xformMode)
            uXformMode = xformMode
            dirty = true
        }
        val invPerspChanged = xformMode > 1.5f && (uInvP0.isNaN() || abs(invP0 - uInvP0) > 1e-7f || abs(invP1 - uInvP1) > 1e-7f || abs(invP2 - uInvP2) > 1e-5f)
        val fwdPerspChanged = xformMode > 1.5f && (uFwdP0.isNaN() || abs(fwdP0 - uFwdP0) > 1e-7f || abs(fwdP1 - uFwdP1) > 1e-7f || abs(fwdP2 - uFwdP2) > 1e-5f)
        val forceAll = invPerspChanged || fwdPerspChanged

        if (forceAll || uInvM0.isNaN() || abs(invM0 - uInvM0) > 1e-4f || abs(invM1 - uInvM1) > 1e-4f || abs(invM2 - uInvM2) > 1e-4f || abs(invM3 - uInvM3) > 1e-4f) {
            shader.setFloatUniform("invMat", invM0, invM1, invM2, invM3)
            uInvM0 = invM0; uInvM1 = invM1; uInvM2 = invM2; uInvM3 = invM3
            dirty = true
        }
        if (forceAll || uInvTx.isNaN() || abs(invTx - uInvTx) > transTol || abs(invTy - uInvTy) > transTol) {
            shader.setFloatUniform("invTrans", invTx, invTy)
            uInvTx = invTx; uInvTy = invTy
            dirty = true
        }
        if (invPerspChanged) {
            shader.setFloatUniform("invPersp", invP0, invP1, invP2)
            uInvP0 = invP0; uInvP1 = invP1; uInvP2 = invP2
            dirty = true
        }
        if (forceAll || uFwdM0.isNaN() || abs(fwdM0 - uFwdM0) > 1e-4f || abs(fwdM1 - uFwdM1) > 1e-4f || abs(fwdM2 - uFwdM2) > 1e-4f || abs(fwdM3 - uFwdM3) > 1e-4f) {
            shader.setFloatUniform("fwdMat", fwdM0, fwdM1, fwdM2, fwdM3)
            uFwdM0 = fwdM0; uFwdM1 = fwdM1; uFwdM2 = fwdM2; uFwdM3 = fwdM3
            dirty = true
        }
        if (forceAll || uFwdTx.isNaN() || abs(fwdTx - uFwdTx) > transTol || abs(fwdTy - uFwdTy) > transTol) {
            shader.setFloatUniform("fwdTrans", fwdTx, fwdTy)
            uFwdTx = fwdTx; uFwdTy = fwdTy
            dirty = true
        }
        if (fwdPerspChanged) {
            shader.setFloatUniform("fwdPersp", fwdP0, fwdP1, fwdP2)
            uFwdP0 = fwdP0; uFwdP1 = fwdP1; uFwdP2 = fwdP2
            dirty = true
        }
        return dirty
    }

    private fun applyParentClip(parent: View, rect: RectF): Boolean {
        var clipped = false
        if (parent.getClipBounds(tmpRect) &&
            intersectRectF(rect, tmpRect.left.toFloat(), tmpRect.top.toFloat(), tmpRect.right.toFloat(), tmpRect.bottom.toFloat())
        ) {
            if (rect.isEmpty) return true
            clipped = true
        }
        if (parent is ViewGroup && parent.clipToPadding) {
            val pl = parent.paddingLeft
            val pt = parent.paddingTop
            val pr = parent.paddingRight
            val pb = parent.paddingBottom
            if ((pl or pt or pr or pb) != 0 && parent.width > 0 && parent.height > 0 &&
                intersectRectF(rect, pl.toFloat(), pt.toFloat(), (parent.width - pr).toFloat(), (parent.height - pb).toFloat())
            ) {
                if (rect.isEmpty) return true
                clipped = true
            }
        }
        if (parent.clipToOutline) {
            val rounded = MiLiquidBlurApi.getIslandClipRoundedRect(parent)
            if (rounded != null && !rounded.isEmpty &&
                intersectRectF(rect, rounded.left, rounded.top, rounded.right, rounded.bottom)
            ) {
                if (rect.isEmpty) return true
                clipped = true
            }
        }
        val rn = MiLiquidBlurApi.getRenderNode(parent)
        val clipBounds = if (rn != null) {
            runCatching { rn.clipToBounds }.getOrDefault(false)
        } else {
            (parent.parent as? ViewGroup)?.clipChildren == true
        }
        if ((clipBounds || parent.clipToOutline) && parent.width > 0 && parent.height > 0 &&
            intersectRectF(rect, 0f, 0f, parent.width.toFloat(), parent.height.toFloat())
        ) {
            return true
        }
        return clipped
    }

    private fun resetUniformCache() {
        uW = Float.NaN; uH = Float.NaN; uCorner = Float.NaN
        uRefractH = Float.NaN; uRefractA = Float.NaN; uDepth = Float.NaN; uCurvature = Float.NaN
        uChromatic = Float.NaN; uDispSpread = Float.NaN
        uSat = Float.NaN; uContrast = Float.NaN; uTintColorSet = false
        uSurfX = Float.NaN; uSurfY = Float.NaN; uSurfZ = Float.NaN; uSurfW = Float.NaN
        uToneX = Float.NaN; uToneY = Float.NaN; uToneZ = Float.NaN
        uHlColorSet = false; uHlAlpha = Float.NaN
        uHlP0 = Float.NaN; uHlP1 = Float.NaN; uHlP2 = Float.NaN; uHlP3 = Float.NaN; uHlAngle = Float.NaN
        uXformMode = Float.NaN
        uInvM0 = Float.NaN; uInvTx = Float.NaN; uInvP0 = Float.NaN
        uFwdM0 = Float.NaN; uFwdTx = Float.NaN; uFwdP0 = Float.NaN
        lastFrameSeq = -1L
    }

    override fun setAlpha(alpha: Int) {
        val clamped = alpha.coerceIn(0, 255)
        if (clamped == drawableAlpha) return
        val wasPositive = drawableAlpha > 0
        drawableAlpha = clamped
        if (wasPositive != (clamped > 0) && provider is SystemBackdropController) {
            viewRef.get()?.let { ensureBackdropBound(it, inDrawPass = false) }
        }
        updateFallbackTintPaint()
        invalidateSelf()
    }

    override fun getAlpha(): Int = drawableAlpha

    override fun setColorFilter(colorFilter: ColorFilter?) {
        colorFilterRef = colorFilter
        uniformDirty = true
        invalidateSelf()
    }

    override fun onBoundsChange(bounds: Rect) {
        super.onBoundsChange(bounds)
        originalBackground?.bounds = bounds
    }

    override fun getOutline(outline: Outline) {
        val view = viewRef.get()
        val width = bounds.width().takeIf { it > 0 } ?: view?.width ?: 0
        val height = bounds.height().takeIf { it > 0 } ?: view?.height ?: 0
        if (width <= 0 || height <= 0) {
            super.getOutline(outline)
            return
        }
        val radius = (cornerRadiusSupplier?.invoke() ?: islandCornerRadiusPx)
            .coerceAtMost(min(width, height) * 0.5f)
            .coerceAtLeast(0f)
        outline.setRoundRect(bounds.left, bounds.top, bounds.left + width, bounds.top + height, radius)
    }

    override fun isStateful(): Boolean = originalBackground?.isStateful == true

    override fun onStateChange(state: IntArray): Boolean {
        val changed = originalBackground?.setState(state) == true
        if (changed) invalidateSelf()
        return changed
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    companion object {
        private const val DEPTH_EFFECT = 0.8f
        private const val LENS_CURVATURE = 1.0f
        private const val DISPERSION_SPREAD = 0.8f
        private const val SURFACE_SATURATION = 1.12f
        private const val SURFACE_TINT_RGB = 0xFF0E1116.toInt()
        private const val SURFACE_TINT_ALPHA = 0.24f
        private const val SURFACE_ADAPTIVE_STRENGTH = 0.35f
        private const val SURFACE_EDGE_DEPTH = 0.50f
        private const val HIGHLIGHT_COLOR = 0xFFFFFFFF.toInt()
        private const val HIGHLIGHT_ALPHA = 0.30f
        private const val HIGHLIGHT_WIDTH = 1.25f
        private const val HIGHLIGHT_SOFTNESS = 2.2f
        private const val HIGHLIGHT_ANGLE_RAD = (45.0 * Math.PI / 180.0).toFloat()
        private const val HIGHLIGHT_FALLOFF = 2.5f

        private fun intersectRectF(rect: RectF, l: Float, t: Float, r: Float, b: Float): Boolean {
            if (l < r && t < b && rect.right > l && rect.left < r && rect.bottom > t && rect.top < b) {
                var changed = false
                if (l > rect.left) { rect.left = l; changed = true }
                if (t > rect.top) { rect.top = t; changed = true }
                if (r < rect.right) { rect.right = r; changed = true }
                if (b < rect.bottom) { rect.bottom = b; changed = true }
                return changed
            }
            rect.setEmpty()
            return true
        }

        private fun resolveIslandRadiusPx(view: View, density: Float): Float {
            val res = view.resources
            val pluginId = res.getIdentifier("island_radius", "dimen", "miui.systemui.plugin")
            if (pluginId != 0) {
                runCatching { return res.getDimension(pluginId) }
            }
            val localId = res.getIdentifier("island_radius", "dimen", view.context.packageName)
            if (localId != 0) {
                runCatching { return res.getDimension(localId) }
            }
            return 28f * density
        }

        private const val AGSL_COMMON = """
float radiusAt(float2 coord, float4 radii) {
  if (coord.x >= 0.0) {
    if (coord.y <= 0.0) return radii.y;
    else return radii.z;
  } else {
    if (coord.y <= 0.0) return radii.x;
    else return radii.w;
  }
}
float sdRoundedRect(float2 coord, float2 halfSize, float radius) {
  float2 cornerCoord = abs(coord) - (halfSize - float2(radius));
  float outside = length(max(cornerCoord, 0.0)) - radius;
  float inside = min(max(cornerCoord.x, cornerCoord.y), 0.0);
  return outside + inside;
}
float2 gradSdRoundedRect(float2 coord, float2 halfSize, float radius) {
  float2 cornerCoord = abs(coord) - (halfSize - float2(radius));
  float2 s = sign(coord);
  s.x = s.x == 0.0 ? 1.0 : s.x;
  s.y = s.y == 0.0 ? 1.0 : s.y;
  if (cornerCoord.x > 0.0 || cornerCoord.y > 0.0) {
    float2 m = max(cornerCoord, 0.0);
    float len = length(m);
    return len > 0.0001 ? s * (m / len) : s * float2(0.70710678, 0.70710678);
  }
  float gradX = step(cornerCoord.y, cornerCoord.x);
  return s * float2(gradX, 1.0 - gradX);
}
float circleMap(float x) {
  return 1.0 - sqrt(max(1.0 - x * x, 0.0));
}
float2 refractionGradient(float2 coord, float2 halfSize, float radius, float depthEffect) {
  float2 sdfGradient = gradSdRoundedRect(coord, halfSize, radius);
  if (depthEffect <= 0.001) return sdfGradient;
  float coordLength = length(coord);
  float2 radialGradient = coordLength > 0.0001 ? coord / coordLength : float2(0.0);
  float2 combinedGradient = sdfGradient + min(depthEffect, 1.0) * radialGradient;
  float gradientLength = length(combinedGradient);
  return gradientLength > 0.0001 ? combinedGradient / gradientLength : sdfGradient;
}
half4 applyGlassSurface(half4 color, float rawSd, float2 halfSize, float saturation, float contrast,
    half4 tintRgb, float4 surfaceParams, float4 toneParams) {
  half a = color.a;
  if (a <= half(0.001)) return color;
  bool opaque = a >= half(0.999);
  half3 lumaW = half3(0.2126, 0.7152, 0.0722);
  half3 rgb = opaque ? color.rgb : (color.rgb / a);
  if (toneParams.w > 0.001) {
    rgb *= half(1.0 - toneParams.w);
  }
  half luma = dot(rgb, lumaW);
  if (abs(saturation - 1.0) > 0.001) {
    rgb = clamp(mix(half3(luma), rgb, half(saturation)), half3(0.0), half3(1.0));
  }
  if (abs(contrast - 1.0) > 0.001) {
    rgb = clamp((rgb - half3(0.5)) * half(contrast) + half3(0.5), half3(0.0), half3(1.0));
    luma = dot(rgb, lumaW);
  }
  half origLuma = luma;
  half brightMask = (surfaceParams.z > 0.001 && toneParams.y < 0.999)
    ? smoothstep(half(0.55), half(0.90), origLuma) * half(surfaceParams.z) : half(0.0);
  if (surfaceParams.z > 0.001 || abs(toneParams.z) > 0.001) {
    half minL = half(toneParams.x);
    half maxL = half(toneParams.y);
    half pivot = half(0.50);
    half mappedL = luma < pivot
      ? mix(minL, pivot, luma * half(2.0))
      : mix(pivot, maxL, (luma - pivot) * half(2.0));
    half targetL = mix(luma, mappedL, half(surfaceParams.z));
    targetL = clamp(targetL + half(toneParams.z) * (half(1.0) - luma * half(0.45)), half(0.0), half(1.0));
    half deltaL = targetL - luma;
    if (deltaL > half(0.0)) {
      rgb = clamp(rgb + half3(deltaL) * (half3(1.0) - rgb * half(0.35)), half3(0.0), half3(1.0));
    } else if (deltaL < half(0.0)) {
      rgb = rgb * (targetL / max(luma, half(0.001)));
    }
  }
  half tintA = half(surfaceParams.x);
  if (tintA > half(0.001)) {
    half3 tc = tintRgb.rgb;
    if (surfaceParams.y < 0.5) {
      half rawTintLuma = dot(tc, lumaW);
      if (brightMask > half(0.001) && rawTintLuma >= half(0.5)) {
        tc = mix(tc, half3(0.08, 0.10, 0.13), brightMask * half(0.90));
      }
      half tintLuma = dot(tc, lumaW);
      half opticalW = smoothstep(half(0.35), half(0.65), tintLuma);
      half3 optical;
      if (opticalW >= half(0.999)) {
        optical = half3(1.0) - (half3(1.0) - rgb) * (half3(1.0) - tc * half(0.75));
      } else if (opticalW <= half(0.001)) {
        optical = rgb * mix(half3(1.0), tc * half(1.35), half(0.65));
      } else {
        half3 screenCol = half3(1.0) - (half3(1.0) - rgb) * (half3(1.0) - tc * half(0.75));
        half3 multCol = rgb * mix(half3(1.0), tc * half(1.35), half(0.65));
        optical = mix(multCol, screenCol, opticalW);
      }
      rgb = mix(rgb, mix(optical, tc, half(0.45)), tintA);
    } else if (surfaceParams.y < 1.5) {
      half3 soft = rgb * rgb * (half3(1.0) - tc * half(2.0)) + tc * rgb * half(2.0);
      rgb = mix(rgb, clamp(soft, half3(0.0), half3(1.0)), min(tintA * half(2.0), half(1.0)));
    } else {
      rgb = mix(rgb, tc, tintA);
    }
    a = max(a, tintA + a * (half(1.0) - tintA));
    opaque = a >= half(0.999);
  }
  if (surfaceParams.w > 0.001) {
    float edgeBand = max(min(halfSize.x, halfSize.y) * 0.28, 12.0);
    if (-rawSd < edgeBand) {
      float edgeFactor = clamp(1.0 - max(-rawSd, 0.0) / edgeBand, 0.0, 1.0);
      edgeFactor *= edgeFactor;
      half rimWeight = half(edgeFactor * surfaceParams.w * 0.16) * (half(1.0) - brightMask * half(0.55));
      half3 rimColor = mix(half3(1.0), tintRgb.rgb, half(0.35));
      rgb = half3(1.0) - (half3(1.0) - rgb) * (half3(1.0) - rimColor * rimWeight);
    }
  }
  half3 outRgb = clamp(rgb, half3(0.0), half3(1.0));
  return opaque ? half4(outRgb, half(1.0)) : half4(outRgb * a, a);
}
"""

        private const val AGSL_BACKDROP_COMPOSITE = """
float approxErf(float x) {
  float s = sign(x);
  float ax = abs(x);
  float t = 1.0 / (1.0 + 0.3275911 * ax);
  float y = 1.0 - (((((1.061405429 * t - 1.453152027) * t) + 1.421413741) * t - 0.284496736) * t + 0.254829592) * t * exp(-ax * ax);
  return s * y;
}
float2 project2d(float4 mat, float2 trans, float3 persp, float2 p) {
  float w = persp.x * p.x + persp.y * p.y + persp.z;
  float invW = 1.0 / (abs(w) > 0.00001 ? w : (w < 0.0 ? -0.00001 : 0.00001));
  return (float2(mat.x * p.x + mat.y * p.y, mat.z * p.x + mat.w * p.y) + trans) * invW;
}
half4 applyGlassComposite(half4 color, float rawSd, float2 centeredCoord, float2 halfSize,
    float cornerRadius, float saturation, float contrast, half4 tintRgb, float4 surfaceParams, float4 toneParams,
    half4 hlRgb, float hlAlpha, float4 hlParams, float2 hlNormal,
    bool hasBaseGrad, float2 baseGrad) {
  color = applyGlassSurface(color, rawSd, halfSize, saturation, contrast, tintRgb, surfaceParams, toneParams);
  if (hlAlpha > 0.001 && -rawSd < hlParams.z) {
    float2 g = hasBaseGrad ? baseGrad
        : gradSdRoundedRect(centeredCoord, halfSize, min(cornerRadius * 1.5, min(halfSize.x, halfSize.y)));
    float hlD = abs(dot(g, hlNormal));
    float hlInt = hlParams.w == 2.0 ? (hlD * hlD) : (hlParams.w == 1.0 ? hlD : (hlParams.w <= 0.0001 ? 1.0 : (hlD <= 0.0001 ? 0.0 : pow(hlD, hlParams.w))));
    float cov = 0.5 * (approxErf((hlParams.x - rawSd) * hlParams.y) - approxErf((-hlParams.x - rawSd) * hlParams.y));
    half hlWeight = half(hlInt * cov * hlAlpha);
    color = min(half4(1.0), color + half4(hlRgb.rgb * hlWeight, hlWeight));
  }
  return color;
}
"""

        private const val SHADER_BACKDROP_PLAIN = AGSL_COMMON + AGSL_BACKDROP_COMPOSITE + """
uniform shader backdrop;
uniform float2 size;
uniform float xformMode;
uniform float4 invMat;
uniform float2 invTrans;
uniform float3 invPersp;
uniform float4 fwdMat;
uniform float2 fwdTrans;
uniform float3 fwdPersp;
uniform float cornerRadius;
uniform float refractionHeight;
uniform float refractionAmount;
uniform float depthEffect;
uniform float lensCurvature;
uniform float saturation;
uniform float contrast;
layout(color) uniform half4 tintRgb;
uniform float4 surfaceParams;
uniform float4 toneParams;
layout(color) uniform half4 hlRgb;
uniform float hlAlpha;
uniform float4 hlParams;
uniform float2 hlNormal;
half4 main(float2 coord) {
  float2 halfSize = size * 0.5;
  float2 localCoord = xformMode < 0.5 ? coord
      : (xformMode < 1.5
          ? float2(invMat.x * coord.x + invMat.y * coord.y, invMat.z * coord.x + invMat.w * coord.y) + invTrans
          : project2d(invMat, invTrans, invPersp, coord));
  float2 centeredCoord = localCoord - halfSize;
  float rawSd = sdRoundedRect(centeredCoord, halfSize, cornerRadius);
  bool hasBaseGrad = false;
  float2 baseGrad = float2(0.0);
  half4 color;
  if (refractionHeight <= 0.001 || -rawSd >= refractionHeight) {
    color = backdrop.eval(coord);
  } else {
    float sd = min(rawSd, 0.0);
    float t = clamp(1.0 - -sd / refractionHeight, 0.0, 1.0);
    if (abs(lensCurvature - 1.0) > 0.001) {
      t = pow(t, lensCurvature);
    }
    float d = circleMap(t) * refractionAmount;
    float gradRadius = min(cornerRadius * 1.5, min(halfSize.x, halfSize.y));
    baseGrad = refractionGradient(centeredCoord, halfSize, gradRadius, depthEffect);
    hasBaseGrad = true;
    float2 refractedLocal = localCoord + d * baseGrad;
    float2 refractedCoord = xformMode < 0.5 ? refractedLocal
        : (xformMode < 1.5
            ? float2(fwdMat.x * refractedLocal.x + fwdMat.y * refractedLocal.y, fwdMat.z * refractedLocal.x + fwdMat.w * refractedLocal.y) + fwdTrans
            : project2d(fwdMat, fwdTrans, fwdPersp, refractedLocal));
    color = backdrop.eval(refractedCoord);
  }
  return applyGlassComposite(color, rawSd, centeredCoord, halfSize, cornerRadius,
      saturation, contrast, tintRgb, surfaceParams, toneParams, hlRgb, hlAlpha, hlParams, hlNormal, hasBaseGrad, baseGrad);
}
"""

        private const val SHADER_BACKDROP_DISPERSION = AGSL_COMMON + AGSL_BACKDROP_COMPOSITE + """
uniform shader backdrop;
uniform float2 size;
uniform float xformMode;
uniform float4 invMat;
uniform float2 invTrans;
uniform float3 invPersp;
uniform float4 fwdMat;
uniform float2 fwdTrans;
uniform float3 fwdPersp;
uniform float cornerRadius;
uniform float refractionHeight;
uniform float refractionAmount;
uniform float depthEffect;
uniform float lensCurvature;
uniform float chromaticAberration;
uniform float dispersionSpread;
uniform float saturation;
uniform float contrast;
layout(color) uniform half4 tintRgb;
uniform float4 surfaceParams;
uniform float4 toneParams;
layout(color) uniform half4 hlRgb;
uniform float hlAlpha;
uniform float4 hlParams;
uniform float2 hlNormal;
half4 main(float2 coord) {
  float2 halfSize = size * 0.5;
  float2 localCoord = xformMode < 0.5 ? coord
      : (xformMode < 1.5
          ? float2(invMat.x * coord.x + invMat.y * coord.y, invMat.z * coord.x + invMat.w * coord.y) + invTrans
          : project2d(invMat, invTrans, invPersp, coord));
  float2 centeredCoord = localCoord - halfSize;
  float rawSd = sdRoundedRect(centeredCoord, halfSize, cornerRadius);
  bool hasBaseGrad = false;
  float2 baseGrad = float2(0.0);
  half4 color;
  if (refractionHeight <= 0.001 || -rawSd >= refractionHeight) {
    color = backdrop.eval(coord);
  } else {
    float sd = min(rawSd, 0.0);
    float t = clamp(1.0 - -sd / refractionHeight, 0.0, 1.0);
    if (abs(lensCurvature - 1.0) > 0.001) {
      t = pow(t, lensCurvature);
    }
    float d = circleMap(t) * refractionAmount;
    float gradRadius = min(cornerRadius * 1.5, min(halfSize.x, halfSize.y));
    baseGrad = refractionGradient(centeredCoord, halfSize, gradRadius, depthEffect);
    hasBaseGrad = true;
    float2 refractedLocal = localCoord + d * baseGrad;
    float2 refractedCoord = xformMode < 0.5 ? refractedLocal
        : (xformMode < 1.5
            ? float2(fwdMat.x * refractedLocal.x + fwdMat.y * refractedLocal.y, fwdMat.z * refractedLocal.x + fwdMat.w * refractedLocal.y) + fwdTrans
            : project2d(fwdMat, fwdTrans, fwdPersp, refractedLocal));
    float quadFactor = (centeredCoord.x * centeredCoord.y) / max(halfSize.x * halfSize.y, 1.0);
    float quadSign = quadFactor < 0.0 ? -1.0 : 1.0;
    float dispWeight = mix(abs(quadFactor), 1.0, clamp(dispersionSpread, 0.0, 1.0)) * quadSign;
    float dispersionIntensity = chromaticAberration * dispWeight;
    float2 dispersedLocal = d * baseGrad * dispersionIntensity;
    float2 dispersedCoord = xformMode < 0.5 ? dispersedLocal
        : (xformMode < 1.5
            ? float2(fwdMat.x * dispersedLocal.x + fwdMat.y * dispersedLocal.y, fwdMat.z * dispersedLocal.x + fwdMat.w * dispersedLocal.y)
            : project2d(fwdMat, fwdTrans, fwdPersp, refractedLocal + dispersedLocal) - refractedCoord);
    float dispLen2 = dot(dispersedCoord, dispersedCoord);
    if (dispLen2 < 0.25) {
      color = backdrop.eval(refractedCoord);
    } else if (dispLen2 < 256.0) {
      half4 sP = backdrop.eval(refractedCoord + dispersedCoord * (2.0 / 3.0));
      half4 sM = backdrop.eval(refractedCoord + dispersedCoord * (2.0 / 21.0));
      half4 sN = backdrop.eval(refractedCoord - dispersedCoord * (2.0 / 3.0));
      color = half4((sP.r * 6.0 + sN.r) / 7.0, sM.g, sN.b, (sP.a + sM.a + sN.a) / 3.0);
    } else {
      color = half4(0.0);
      half4 red = backdrop.eval(refractedCoord + dispersedCoord);
      color.r += red.r / 3.5; color.a += red.a / 7.0;
      half4 orange = backdrop.eval(refractedCoord + dispersedCoord * (2.0 / 3.0));
      color.r += orange.r / 3.5; color.g += orange.g / 7.0; color.a += orange.a / 7.0;
      half4 yellow = backdrop.eval(refractedCoord + dispersedCoord * (1.0 / 3.0));
      color.r += yellow.r / 3.5; color.g += yellow.g / 3.5; color.a += yellow.a / 7.0;
      half4 green = backdrop.eval(refractedCoord);
      color.g += green.g / 3.5; color.a += green.a / 7.0;
      half4 cyan = backdrop.eval(refractedCoord - dispersedCoord * (1.0 / 3.0));
      color.g += cyan.g / 3.5; color.b += cyan.b / 3.0; color.a += cyan.a / 7.0;
      half4 blue = backdrop.eval(refractedCoord - dispersedCoord * (2.0 / 3.0));
      color.b += blue.b / 3.0; color.a += blue.a / 7.0;
      half4 purple = backdrop.eval(refractedCoord - dispersedCoord);
      color.r += purple.r / 7.0; color.b += purple.b / 3.0; color.a += purple.a / 7.0;
    }
  }
  return applyGlassComposite(color, rawSd, centeredCoord, halfSize, cornerRadius,
      saturation, contrast, tintRgb, surfaceParams, toneParams, hlRgb, hlAlpha, hlParams, hlNormal, hasBaseGrad, baseGrad);
}
"""

        private const val SHADER_BITMAP_PLAIN = AGSL_COMMON + """
uniform shader backdrop;
uniform float2 size;
uniform float2 origin;
uniform float backdropScale;
uniform float4 cornerRadii;
uniform float refractionHeight;
uniform float refractionAmount;
uniform float depthEffect;
uniform float lensCurvature;
uniform float saturation;
uniform float contrast;
layout(color) uniform half4 tintRgb;
uniform float4 surfaceParams;
uniform float4 toneParams;
half4 main(float2 coord) {
  float2 halfSize = size * 0.5;
  float2 centeredCoord = coord - halfSize;
  float radius = radiusAt(centeredCoord, cornerRadii);
  float rawSd = sdRoundedRect(centeredCoord, halfSize, radius);
  half4 color;
  if (refractionHeight <= 0.001 || -rawSd >= refractionHeight) {
    color = backdrop.eval((coord + origin) * backdropScale);
  } else {
    float sd = min(rawSd, 0.0);
    float t = clamp(1.0 - -sd / refractionHeight, 0.0, 1.0);
    if (abs(lensCurvature - 1.0) > 0.001) {
      t = pow(t, lensCurvature);
    }
    float d = circleMap(t) * refractionAmount;
    float gradRadius = min(radius * 1.5, min(halfSize.x, halfSize.y));
    float2 grad = refractionGradient(centeredCoord, halfSize, gradRadius, depthEffect);
    float2 refractedCoord = (coord + d * grad + origin) * backdropScale;
    color = backdrop.eval(refractedCoord);
  }
  return applyGlassSurface(color, rawSd, halfSize, saturation, contrast, tintRgb, surfaceParams, toneParams);
}
"""

        private const val SHADER_BITMAP_DISPERSION = AGSL_COMMON + """
uniform shader backdrop;
uniform float2 size;
uniform float2 origin;
uniform float backdropScale;
uniform float4 cornerRadii;
uniform float refractionHeight;
uniform float refractionAmount;
uniform float depthEffect;
uniform float lensCurvature;
uniform float chromaticAberration;
uniform float dispersionSpread;
uniform float saturation;
uniform float contrast;
layout(color) uniform half4 tintRgb;
uniform float4 surfaceParams;
uniform float4 toneParams;
half4 main(float2 coord) {
  float2 halfSize = size * 0.5;
  float2 centeredCoord = coord - halfSize;
  float radius = radiusAt(centeredCoord, cornerRadii);
  float rawSd = sdRoundedRect(centeredCoord, halfSize, radius);
  half4 color;
  if (refractionHeight <= 0.001 || -rawSd >= refractionHeight) {
    color = backdrop.eval((coord + origin) * backdropScale);
  } else {
    float sd = min(rawSd, 0.0);
    float t = clamp(1.0 - -sd / refractionHeight, 0.0, 1.0);
    if (abs(lensCurvature - 1.0) > 0.001) {
      t = pow(t, lensCurvature);
    }
    float d = circleMap(t) * refractionAmount;
    float gradRadius = min(radius * 1.5, min(halfSize.x, halfSize.y));
    float2 grad = refractionGradient(centeredCoord, halfSize, gradRadius, depthEffect);
    float2 refractedCoord = (coord + d * grad + origin) * backdropScale;
    float quadFactor = (centeredCoord.x * centeredCoord.y) / max(halfSize.x * halfSize.y, 1.0);
    float quadSign = quadFactor < 0.0 ? -1.0 : 1.0;
    float dispWeight = mix(abs(quadFactor), 1.0, clamp(dispersionSpread, 0.0, 1.0)) * quadSign;
    float dispersionIntensity = chromaticAberration * dispWeight;
    float2 dispersedCoord = (d * grad * dispersionIntensity) * backdropScale;
    color = half4(0.0);
    half4 red = backdrop.eval(refractedCoord + dispersedCoord);
    color.r += red.r / 3.5; color.a += red.a / 7.0;
    half4 orange = backdrop.eval(refractedCoord + dispersedCoord * (2.0 / 3.0));
    color.r += orange.r / 3.5; color.g += orange.g / 7.0; color.a += orange.a / 7.0;
    half4 yellow = backdrop.eval(refractedCoord + dispersedCoord * (1.0 / 3.0));
    color.r += yellow.r / 3.5; color.g += yellow.g / 3.5; color.a += yellow.a / 7.0;
    half4 green = backdrop.eval(refractedCoord);
    color.g += green.g / 3.5; color.a += green.a / 7.0;
    half4 cyan = backdrop.eval(refractedCoord - dispersedCoord * (1.0 / 3.0));
    color.g += cyan.g / 3.5; color.b += cyan.b / 3.0; color.a += cyan.a / 7.0;
    half4 blue = backdrop.eval(refractedCoord - dispersedCoord * (2.0 / 3.0));
    color.b += blue.b / 3.0; color.a += blue.a / 7.0;
    half4 purple = backdrop.eval(refractedCoord - dispersedCoord);
    color.r += purple.r / 7.0; color.b += purple.b / 3.0; color.a += purple.a / 7.0;
  }
  return applyGlassSurface(color, rawSd, halfSize, saturation, contrast, tintRgb, surfaceParams, toneParams);
}
"""

        private const val SHADER_HIGHLIGHT_STROKE = AGSL_COMMON + """
uniform float2 size;
uniform float4 cornerRadii;
layout(color) uniform half4 color;
uniform float angle;
uniform float falloff;
half4 main(float2 coord) {
  float2 halfSize = size * 0.5;
  float2 centeredCoord = coord - halfSize;
  float radius = radiusAt(centeredCoord, cornerRadii);
  float gradRadius = min(radius * 1.5, min(halfSize.x, halfSize.y));
  float2 grad = gradSdRoundedRect(centeredCoord, halfSize, gradRadius);
  float2 normal = float2(cos(angle), sin(angle));
  float d = dot(grad, normal);
  float intensity = pow(abs(d), falloff);
  return color * intensity;
}
"""
    }
}

private fun computeBufferTransformHint(view: View): Int {
    val rootSc = view.rootSurfaceControl
    if (rootSc != null) {
        return runCatching { rootSc.bufferTransformHint }.getOrDefault(0)
    }
    val display = view.display ?: return 0
    return when (display.rotation) {
        1 -> 4
        2 -> 3
        3 -> 7
        else -> 0
    }
}
