// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 btm_m
package btm.m.os4.systemuihook

import android.content.SharedPreferences
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.View
import btm.m.os4.systemuihook.ModuleLog as Log
import io.github.libxposed.api.XposedInterface.ExceptionMode
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Applies the expanded-island Liquid Glass renderer to SystemUI notification rows:
 * shade, lockscreen and heads-up, covering both ordinary and focus notifications.
 *
 * NotificationBackgroundView draws `mBackground` from `setCustomBackground`, not
 * `View.setBackground`, so the Liquid Glass drawable is installed on that path.
 */
internal object NotificationLiquidGlassRuntime {
    private val owned = Collections.synchronizedSet(
        Collections.newSetFromMap(WeakHashMap<View, Boolean>()),
    )

    @Volatile
    var active: Boolean = false
        private set

    fun setActive(enabled: Boolean) {
        active = enabled
    }

    fun mark(view: View) {
        owned.add(view)
    }

    fun unmark(view: View) {
        owned.remove(view)
    }

    @JvmStatic
    fun owns(view: View?): Boolean = view != null && owned.contains(view)
}

internal class NotificationLiquidGlassHook(
    private val module: HyperSystemUiModule,
    private val logTag: String,
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val settingsVersion = AtomicLong(1L)
    private val installing = ThreadLocal<Boolean>()
    private val hookedClasses = Collections.synchronizedSet(mutableSetOf<Class<*>>())
    private val attachedDrawables = WeakHashMap<View, ExpandedIslandLiquidGlassDrawable>()
    private val originalBackgrounds = WeakHashMap<View, Drawable?>()
    private val originalViewBackgrounds = WeakHashMap<View, Drawable?>()
    private val attachListeners = WeakHashMap<View, View.OnAttachStateChangeListener>()
    private val systemBackdrops = WeakHashMap<View, SystemBackdropController>()
    private val captureBackdrops = WeakHashMap<View, CaptureBackdropController>()
    private val trackedBackgrounds = Collections.synchronizedSet(
        Collections.newSetFromMap(WeakHashMap<View, Boolean>()),
    )

    @Volatile
    private var activeSettings = NotificationLiquidGlassSettings()

    @Volatile
    private var featureActive = false

    @Volatile
    private var installed = false

    private var preferenceListener: SharedPreferences.OnSharedPreferenceChangeListener? = null
    private val refreshPosted = AtomicBoolean(false)

    fun install(classLoader: ClassLoader, preferences: SharedPreferences) {
        if (!ModuleSafetyRuntime.allows(SafetySection.NOTIFICATIONS)) return
        refreshConfig(preferences)
        if (installed) return
        installed = true
        hookNotificationEffects(classLoader, preferences)
        hookBackgroundView(classLoader, preferences)
        hookNativeMaterial(preferences)
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { prefs, key ->
            if (key != null && !key.startsWith(NOTIFICATION_LIQUID_GLASS_PREFIX)) return@OnSharedPreferenceChangeListener
            if (refreshPosted.compareAndSet(false, true)) {
                mainHandler.post {
                    refreshPosted.set(false)
                    onPreferencesChanged(prefs)
                }
            }
        }
        preferenceListener = listener
        preferences.registerOnSharedPreferenceChangeListener(listener)
        HookModuleLogger.log(module, Log.INFO, logTag, "Installed notification liquid glass hooks")
    }

    fun refreshConfig(preferences: SharedPreferences) {
        val enabled = isNotificationLiquidGlassActive(preferences) &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
        val parsed = readNotificationLiquidGlassSettings(preferences)
        val changed = enabled != featureActive || parsed != activeSettings
        featureActive = enabled
        activeSettings = parsed
        NotificationLiquidGlassRuntime.setActive(enabled)
        if (changed) settingsVersion.incrementAndGet()
    }

    fun isActive(preferences: SharedPreferences): Boolean {
        refreshConfig(preferences)
        return featureActive
    }

    private fun hookNotificationEffects(classLoader: ClassLoader, preferences: SharedPreferences) {
        val prefix = "com.android.systemui.statusbar.notification.style.vieweffect."
        EFFECT_CLASSES.forEach { simpleName ->
            runCatching {
                val effectClass = classLoader.loadClass(prefix + simpleName)
                if (!hookedClasses.add(effectClass)) return@runCatching
                effectClass.declaredMethods
                    .filter { method ->
                        (method.name == "apply" && method.parameterCount == 2) ||
                            (method.name == "clear" && method.parameterCount == 1)
                    }
                    .forEachIndexed { index, method ->
                        module.hookDeoptimized(method)
                            .setExceptionMode(ExceptionMode.PROTECTIVE)
                            .setId("notification-liquid-glass:${effectClass.simpleName}:${method.name}:$index")
                            .intercept { chain ->
                                val result = chain.proceed()
                                val row = chain.getArg(0) as? View
                                if (row != null) {
                                    if (method.name == "clear" && !isActive(preferences)) {
                                        detachFromRow(row)
                                    } else {
                                        applyToRow(row, preferences)
                                    }
                                }
                                result
                            }
                    }
            }.onFailure { error ->
                HookModuleLogger.log(module, Log.DEBUG, logTag, "Notification liquid glass effect unavailable: $simpleName", error)
            }
        }
    }

    private fun hookBackgroundView(classLoader: ClassLoader, preferences: SharedPreferences) {
        runCatching {
            val backgroundClass = classLoader.loadClass(NOTIFICATION_BACKGROUND_VIEW_CLASS)
            if (!hookedClasses.add(backgroundClass)) return
            backgroundClass.methods
                .filter { method ->
                    method.name == "setCustomBackground" && method.parameterCount == 1
                }
                .distinctBy { it.parameterTypes.map { type -> type.name } }
                .forEachIndexed { index, method ->
                    module.hookDeoptimized(method)
                        .setExceptionMode(ExceptionMode.PROTECTIVE)
                        .setId("notification-liquid-glass:setCustomBackground:$index")
                        .intercept { chain ->
                            val result = chain.proceed()
                            val view = chain.thisObject as? View
                            if (view != null && installing.get() != true) {
                                applyToBackground(view, preferences)
                            }
                            result
                        }
                }
            backgroundClass.methods
                .filter { it.name == "setRadius" && it.parameterCount == 2 }
                .forEachIndexed { index, method ->
                    module.hookDeoptimized(method)
                        .setExceptionMode(ExceptionMode.PROTECTIVE)
                        .setId("notification-liquid-glass:setRadius:$index")
                        .intercept { chain ->
                            val result = chain.proceed()
                            (chain.thisObject as? View)?.let { view ->
                                findLiquidDrawable(view)?.invalidateSelf()
                            }
                            result
                        }
                }
            backgroundClass.methods
                .filter { it.name == "setTint" && it.parameterCount == 1 }
                .forEachIndexed { index, method ->
                    module.hookDeoptimized(method)
                        .setExceptionMode(ExceptionMode.PROTECTIVE)
                        .setId("notification-liquid-glass:setTint:$index")
                        .intercept { chain ->
                            val result = chain.proceed()
                            val view = chain.thisObject as? View
                            if (view != null && isActive(preferences) && findLiquidDrawable(view) != null) {
                                findLiquidDrawable(view)?.clearColorFilter()
                                view.invalidate()
                            }
                            result
                        }
                }
            backgroundClass.methods
                .filter { it.name == "setDrawableAlpha" && it.parameterCount == 1 }
                .forEachIndexed { index, method ->
                    module.hookDeoptimized(method)
                        .setExceptionMode(ExceptionMode.PROTECTIVE)
                        .setId("notification-liquid-glass:setDrawableAlpha:$index")
                        .intercept { chain ->
                            val result = chain.proceed()
                            val view = chain.thisObject as? View
                            val alpha = chain.getArg(0) as? Int
                            if (view != null && alpha != null && isActive(preferences)) {
                                findLiquidDrawable(view)?.alpha = alpha
                            }
                            result
                        }
                }
        }.onFailure { error ->
            HookModuleLogger.log(module, Log.WARN, logTag, "Could not hook NotificationBackgroundView for liquid glass", error)
        }
        runCatching {
            val rowClass = classLoader.loadClass(
                "com.android.systemui.statusbar.notification.row.ExpandableNotificationRow",
            )
            if (!hookedClasses.add(rowClass)) return@runCatching
            val attached = rowClass.getDeclaredMethod("onAttachedToWindow")
            module.hookDeoptimized(attached)
                .setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("notification-liquid-glass:row-attach")
                .intercept { chain ->
                    val result = chain.proceed()
                    (chain.thisObject as? View)?.let { applyToRow(it, preferences) }
                    result
                }
            rowClass.methods
                .filter { it.name == "applyRoundnessAndInvalidate" && it.parameterCount == 0 }
                .forEachIndexed { index, method ->
                    module.hookDeoptimized(method)
                        .setExceptionMode(ExceptionMode.PROTECTIVE)
                        .setId("notification-liquid-glass:roundness:$index")
                        .intercept { chain ->
                            val result = chain.proceed()
                            (chain.thisObject as? View)?.let { row ->
                                backgroundNormalOf(row)?.let { background ->
                                    findLiquidDrawable(background)?.invalidateSelf()
                                    background.invalidate()
                                }
                            }
                            result
                        }
                }
        }.onFailure { error ->
            HookModuleLogger.log(module, Log.DEBUG, logTag, "Could not hook notification row attach for liquid glass", error)
        }
    }

    private fun hookNativeMaterial(preferences: SharedPreferences) {
        runCatching {
            val method = View::class.java.getMethod("setMiGlass", FloatArray::class.java)
            module.hookDeoptimized(method)
                .setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("notification-liquid-glass:setMiGlass")
                .intercept { chain ->
                    val view = chain.thisObject as? View
                    if (view != null && isActive(preferences) && NotificationLiquidGlassRuntime.owns(view)) {
                        val original = chain.getArg(0) as? FloatArray
                        val zeros = FloatArray((original?.size ?: 42).coerceAtLeast(42))
                        chain.proceedWith(view, arrayOf(zeros))
                    } else {
                        chain.proceed()
                    }
                }
        }.onFailure { error ->
            HookModuleLogger.log(module, Log.DEBUG, logTag, "Notification liquid glass setMiGlass hook unavailable", error)
        }
        runCatching {
            val method = View::class.java.getMethod("setMiViewMaterialType", Int::class.javaPrimitiveType)
            module.hookDeoptimized(method)
                .setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("notification-liquid-glass:setMiViewMaterialType")
                .intercept { chain ->
                    val view = chain.thisObject as? View
                    if (view != null && isActive(preferences) && NotificationLiquidGlassRuntime.owns(view)) {
                        chain.proceedWith(view, arrayOf(0))
                    } else {
                        chain.proceed()
                    }
                }
        }.onFailure { error ->
            HookModuleLogger.log(module, Log.DEBUG, logTag, "Notification liquid glass material-type hook unavailable", error)
        }
    }

    private fun onPreferencesChanged(preferences: SharedPreferences) {
        refreshConfig(preferences)
        val targets = synchronized(trackedBackgrounds) { trackedBackgrounds.toList() }
        val rendererSettings = activeSettings.toRendererSettings()
        synchronized(systemBackdrops) {
            systemBackdrops.values.forEach { it.onSettingsChanged(rendererSettings) }
        }
        synchronized(captureBackdrops) {
            captureBackdrops.values.forEach { it.onSettingsChanged(rendererSettings) }
        }
        if (!featureActive) {
            targets.forEach(::detachFromBackground)
            return
        }
        val version = settingsVersion.get()
        targets.forEach { background ->
            if (!background.isAttachedToWindow) return@forEach
            val existing = findLiquidDrawable(background)
            if (existing != null) {
                existing.onSettingsUpdated(rendererSettings, version)
                background.invalidate()
            } else {
                applyToBackground(background, preferences)
            }
        }
    }

    private fun applyToRow(row: View, preferences: SharedPreferences) {
        val background = backgroundNormalOf(row) ?: return
        applyToBackground(background, preferences)
    }

    private fun detachFromRow(row: View) {
        backgroundNormalOf(row)?.let(::detachFromBackground)
    }

    private fun applyToBackground(view: View, preferences: SharedPreferences) {
        if (!isTargetBackground(view)) return
        trackedBackgrounds.add(view)
        refreshConfig(preferences)
        if (!featureActive) {
            detachFromBackground(view)
            return
        }
        ensureAttachListener(view, preferences)
        if (!view.isAttachedToWindow) return
        val existing = findLiquidDrawable(view)
        val rendererSettings = activeSettings.toRendererSettings()
        if (existing != null) {
            NotificationLiquidGlassRuntime.mark(view)
            prepareViewForLiquidGlass(view)
            existing.onSettingsUpdated(rendererSettings, settingsVersion.get())
            if (view.background !== existing) {
                installBackgroundPreservingPadding(view, existing)
            }
            if (currentCustomBackground(view) !is ColorDrawable) {
                originalBackgrounds.putIfAbsent(view, currentCustomBackground(view))
                setCustomBackground(view, ColorDrawable(Color.TRANSPARENT))
            }
            view.invalidate()
            return
        }

        val current = currentCustomBackground(view)
        if (current !is ExpandedIslandLiquidGlassDrawable && current !is ColorDrawable) {
            originalBackgrounds[view] = current
        }
        if (!originalViewBackgrounds.containsKey(view)) {
            originalViewBackgrounds[view] = view.background
        }
        val root = findBackdropHostRoot(view) ?: view
        val provider = resolveBackdropProvider(root)
        val drawable = ExpandedIslandLiquidGlassDrawable(
            view = view,
            originalBackground = originalBackgrounds[view],
            provider = provider,
            initialSettings = rendererSettings,
            initialVersion = settingsVersion.get(),
            versionSupplier = settingsVersion::get,
            settingsSupplier = { activeSettings.toRendererSettings() },
            onDetachedCleanup = { target ->
                synchronized(attachedDrawables) { attachedDrawables.remove(target) }
                NotificationLiquidGlassRuntime.unmark(target)
            },
            cornerRadiusSupplier = { notificationCornerRadiusPx(view) },
        )
        synchronized(attachedDrawables) { attachedDrawables[view] = drawable }
        prepareViewForLiquidGlass(view)
        provider.register(drawable)
        setCustomBackground(view, ColorDrawable(Color.TRANSPARENT))
        installBackgroundPreservingPadding(view, drawable)
        NotificationLiquidGlassRuntime.mark(view)
        view.invalidate()
    }

    private fun detachFromBackground(view: View) {
        val drawable = synchronized(attachedDrawables) { attachedDrawables.remove(view) }
            ?: findLiquidDrawable(view)
        NotificationLiquidGlassRuntime.unmark(view)
        if (drawable == null) return
        drawable.release()
        MiLiquidBlurApi.chooseBackgroundBlurContainer(view, null)
        MiLiquidBlurApi.setMiViewBlurMode(view, 0)
        val restored = originalBackgrounds.remove(view) ?: drawable.originalBackground
        if (restored != null && restored !== drawable) {
            setCustomBackground(view, restored)
        }
        if (view.background === drawable) {
            installBackgroundPreservingPadding(view, originalViewBackgrounds.remove(view))
        } else {
            originalViewBackgrounds.remove(view)
        }
        view.invalidate()
    }

    private fun findLiquidDrawable(view: View): ExpandedIslandLiquidGlassDrawable? {
        synchronized(attachedDrawables) { attachedDrawables[view] }?.let { return it }
        (view.background as? ExpandedIslandLiquidGlassDrawable)?.let { return it }
        return currentCustomBackground(view) as? ExpandedIslandLiquidGlassDrawable
    }

    private fun ensureAttachListener(view: View, preferences: SharedPreferences) {
        if (attachListeners.containsKey(view)) return
        val listener = object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {
                applyToBackground(v, preferences)
            }

            override fun onViewDetachedFromWindow(v: View) = Unit
        }
        attachListeners[view] = listener
        view.addOnAttachStateChangeListener(listener)
    }

    private fun prepareViewForLiquidGlass(view: View) {
        MiLiquidBlurApi.clearMiBackgroundBlendColor(view)
        MiLiquidBlurApi.setMiViewMaterialType(view, 0)
        MiLiquidBlurApi.clearBlurEnhanceFlag(view)
        view.clearColorFilterCompat()
    }

    private fun findBackdropHostRoot(view: View): View? {
        val shadeWindow = generateSequence(view) { it.parent as? View }.firstOrNull { candidate ->
            candidate.javaClass.name.endsWith(".NotificationShadeWindowView")
        }
        return shadeWindow ?: view.rootView
    }

    private fun resolveBackdropProvider(root: View): IslandBackdropProvider {
        val rendererSettings = activeSettings.toRendererSettings()
        if (MiLiquidBlurApi.isSystemBackdropSupported) {
            synchronized(systemBackdrops) {
                val existing = systemBackdrops[root]
                if (existing != null && !existing.isReleased) {
                    existing.onSettingsChanged(rendererSettings)
                    return existing
                }
                val created = SystemBackdropController(root, rendererSettings, module, logTag) {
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
                existing.onSettingsChanged(rendererSettings)
                return existing
            }
            val created = CaptureBackdropController(root, rendererSettings, module, logTag) {
                synchronized(captureBackdrops) {
                    if (captureBackdrops[root] === it) captureBackdrops.remove(root)
                }
            }
            captureBackdrops[root] = created
            return created
        }
    }

    private fun isTargetBackground(view: View): Boolean {
        if (!view.javaClass.name.contains("NotificationBackgroundView")) return false
        return !isMediaNotificationBackground(view)
    }

    private fun isMediaNotificationBackground(view: View): Boolean {
        fun matches(candidate: View): Boolean {
            val name = candidate.javaClass.name.lowercase(java.util.Locale.ROOT)
            return name.contains("miuimedia") ||
                name.contains("mediaheader") ||
                name.contains("mediarow") ||
                name.contains("mediacontrol") ||
                name.contains("mediaholder")
        }
        if (matches(view)) return true
        return generateSequence(view.parent) { it.parent }
            .filterIsInstance<View>()
            .any(::matches)
    }

    private fun backgroundNormalOf(row: View): View? = runCatching {
        val injector = row.javaClass.methods.firstOrNull {
            it.name == "getInjector" && it.parameterCount == 0
        }?.invoke(row) ?: return@runCatching null
        injector.javaClass.methods.firstOrNull {
            it.name == "getBackgroundNormal" && it.parameterCount == 0
        }?.invoke(injector) as? View
    }.getOrNull()

    private fun currentCustomBackground(view: View): Drawable? {
        var type: Class<*>? = view.javaClass
        while (type != null) {
            val field = runCatching { type.getDeclaredField("mBackground") }.getOrNull()
            if (field != null) {
                return runCatching {
                    field.isAccessible = true
                    field.get(view) as? Drawable
                }.getOrNull()
            }
            type = type.superclass
        }
        return null
    }

    private fun setCustomBackground(view: View, drawable: Drawable) {
        installing.set(true)
        try {
            val method = view.javaClass.methods.firstOrNull {
                it.name == "setCustomBackground" &&
                    it.parameterCount == 1 &&
                    Drawable::class.java.isAssignableFrom(it.parameterTypes[0])
            } ?: return
            method.invoke(view, drawable)
        } finally {
            installing.remove()
        }
    }

    private fun notificationCornerRadiusPx(view: View): Float {
        val density = view.resources.displayMetrics.density.coerceAtLeast(1f)
        val backgroundRadii = runCatching {
            view.javaClass.getMethod("getCornerRadii").invoke(view) as? FloatArray
        }.getOrNull()
        val backgroundRadius = maxOf(
            backgroundRadii?.getOrNull(0) ?: 0f,
            backgroundRadii?.getOrNull(4) ?: 0f,
        )
        val row = generateSequence(view.parent) { it.parent }
            .filterIsInstance<View>()
            .firstOrNull { it.javaClass.name.contains("ExpandableNotificationRow") }
        val rowRadius = if (row != null) {
            maxOf(
                invokeFloat(row, "getTopCornerRadius"),
                invokeFloat(row, "getBottomCornerRadius"),
                invokeFloat(row, "getMaxRadius"),
            )
        } else {
            0f
        }
        val live = maxOf(backgroundRadius, rowRadius)
        if (live > 0.5f) return live
        return notificationResourceRadiusPx(view, density)
    }

    private fun notificationResourceRadiusPx(view: View, density: Float): Float {
        val names = listOf("notification_item_bg_radius", "notification_corner_radius")
        for (name in names) {
            val id = view.resources.getIdentifier(name, "dimen", "com.android.systemui")
            if (id != 0) {
                val value = runCatching { view.resources.getDimension(id) }.getOrNull()
                if (value != null && value > 0.5f) return value
            }
        }
        return 24f * density
    }

    private fun invokeFloat(target: Any, method: String): Float =
        runCatching { (target.javaClass.getMethod(method).invoke(target) as? Number)?.toFloat() ?: 0f }
            .getOrDefault(0f)

    private fun installBackgroundPreservingPadding(view: View, background: Drawable?) {
        val left = view.paddingLeft
        val top = view.paddingTop
        val right = view.paddingRight
        val bottom = view.paddingBottom
        view.background = background
        view.setPadding(left, top, right, bottom)
    }

    private fun View.clearColorFilterCompat() {
        runCatching {
            findLiquidDrawable(this)?.clearColorFilter()
        }
    }

    companion object {
        private const val NOTIFICATION_BACKGROUND_VIEW_CLASS =
            "com.android.systemui.statusbar.notification.row.NotificationBackgroundView"
        private val EFFECT_CLASSES = listOf(
            "NotificationRowNormalEffect",
            "NotificationRowBlurEffect",
            "NotificationRowBlurOnKeyguardEffect",
            "NotificationRowGlassEffect",
            "NotificationRowGlassOnKeyguardEffect",
            "NotificationRowGlassOnKeyguardLightWallPaperEffect",
            "NotificationRowGlassFullAodEffect",
            "FocusNotificationNormalEffect",
            "FocusNotificationNormalCustomBgEffect",
            "FocusNotificationGlassCustomBgEffect",
            "FocusNotificationBlurEffect",
            "FocusNotificationBlurOnKeyguardEffect",
            "FocusNotificationGlassEffect",
            "FocusNotificationGlassOnKeyguardEffect",
            "FocusNotificationGlassOnKeyguardLightWallPaperEffect",
            "FocusNotificationGlassFullAodEffect",
            "HeadsUpNotificationNormalEffect",
            "HeadsUpNotificationNormalTransparentEffect",
            "HeadsUpNotificationBlurEffect",
            "HeadsUpNotificationGlassEffect",
            "HeadsUpNotificationGlassDarkEffect",
        )
    }
}
