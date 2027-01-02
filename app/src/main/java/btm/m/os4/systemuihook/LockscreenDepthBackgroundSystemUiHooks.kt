// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.os4.systemuihook

import android.content.Context
import android.content.SharedPreferences
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.widget.ImageView
import io.github.libxposed.api.XposedInterface.ExceptionMode
import java.io.File
import java.lang.ref.WeakReference
import java.lang.reflect.Field
import java.lang.reflect.Method

internal const val KEY_LOCKSCREEN_DEPTH_BG_ACTIVE_SYSTEM = "lockscreen_editor_depth_bg_active"

/**
 * Enables SystemUI's native depth foreground layer (deducted_image_view) while MiWallpaper runs
 * any live shader wallpaper effect (Blur, Glass, Wave/Ripple, Striped Lens, Crystallized, etc.),
 * preserving 100% of both native wallpaper animations and native depth foreground transitions.
 */
internal class LockscreenDepthBackgroundSystemUiHooks(private val module: HyperSystemUiModule) {
    private val installed = mutableSetOf<Method>()
    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }

    @Volatile private var observerRegistered = false
    @Volatile private var prefListenerRegistered = false
    @Volatile private var cachedActive = false
    private var panelRef = WeakReference<Any>(null)
    private var observedContext: Context? = null
    private var prefListener: SharedPreferences.OnSharedPreferenceChangeListener? = null

    // Cached reflection handles
    private var contextField: Field? = null
    private var depthEnabledField: Field? = null
    private var interactorField: Field? = null
    private var constantInfoField: Field? = null
    private var isDualClockField: Field? = null
    private var wallpaperEffectObserverField: Field? = null
    private var depthEnabledInnerField: Field? = null
    private var actualDisplayDepthField: Field? = null
    private var depthVideoEnableField: Field? = null
    private var deductedImageViewField: Field? = null
    private var updateDeductedMethod: Method? = null
    private var updateShowDepthMethod: Method? = null
    private var updateElementsMethod: Method? = null

    fun isActive(): Boolean = cachedActive

    @Synchronized
    fun install(loader: ClassLoader, preferences: SharedPreferences) {
        if (!ModuleSafetyRuntime.allows(SafetySection.LOCKSCREEN)) return
        val panelClass = runCatching {
            loader.loadClass("com.android.keyguard.panel.KeyguardPanelViewController")
        }.getOrNull() ?: return
        val interactorClass = runCatching {
            loader.loadClass("com.android.keyguard.depth.KeyguardDepthInteractor")
        }.getOrNull() ?: return

        contextField = resolveField(panelClass, "context")
        depthEnabledField = resolveField(panelClass, "depthEffectEnable")
        interactorField = resolveField(panelClass, "keyguardDepthInteractor")
        constantInfoField = resolveField(panelClass, "constantLockscreenInfo")
        isDualClockField = resolveField(panelClass, "isShowDualClock")
        wallpaperEffectObserverField = resolveField(panelClass, "wallpaperEffectTypeObserver")

        depthEnabledInnerField = resolveField(interactorClass, "depthEffectEnableInner")
        actualDisplayDepthField = resolveField(interactorClass, "isActualDisplayDepth")
        depthVideoEnableField = resolveField(interactorClass, "depthVideoEnable")
        deductedImageViewField = resolveField(interactorClass, "deductedImageView")
        updateDeductedMethod = runCatching { interactorClass.getMethod("updateDeductedImageView") }.getOrNull()
        updateShowDepthMethod = runCatching { panelClass.getMethod("updateShowDepthState") }.getOrNull()
        updateElementsMethod = runCatching { panelClass.getMethod("updateKeyguardElementsVisibility") }.getOrNull()

        // 1. KeyguardCommonSettingObserver.getDepthEffectEnable() -> enables all native AOD/wake
        //    depth animations & foreground transitions alongside live wallpaper shaders.
        runCatching {
            val observerClass = loader.loadClass("com.miui.keyguard.KeyguardCommonSettingObserver")
            val getDepth = observerClass.getMethod("getDepthEffectEnable")
            bind(getDepth, "sysui-depth-bg-setting-observer") { chain ->
                val result = chain.proceed() as? Boolean ?: false
                if (result) return@bind true
                val panel = panelRef.get()
                if (panel != null && evaluateActive(panel, preferences)) true else false
            }
        }

        // 2. KeyguardPanelViewController.onLockScreenInfoChange -> track panel & refresh depth state.
        runCatching {
            val onChange = panelClass.declaredMethods.firstOrNull {
                it.name == "onLockScreenInfoChange" && it.parameterCount == 2
            }
            if (onChange != null) {
                bind(onChange, "sysui-depth-bg-info-change") { chain ->
                    val panel = chain.thisObject
                    if (panel != null) trackPanel(panel, preferences)
                    val result = chain.proceed()
                    if (panel != null) {
                        mainHandler.post { refreshPanel(panel, preferences) }
                    }
                    result
                }
            }
        }

        // 3. KeyguardPanelViewController.updateShowDepthState -> keep depth foreground enabled on
        //    live shader wallpapers when depth-background-only is active.
        updateShowDepthMethod?.let { method ->
            bind(method, "sysui-depth-bg-show-state") { chain ->
                val panel = chain.thisObject ?: return@bind chain.proceed()
                trackPanel(panel, preferences)
                val active = evaluateActive(panel, preferences)
                val interactor = runCatching { interactorField?.get(panel) }.getOrNull()
                if (active && interactor != null) {
                    runCatching {
                        depthEnabledField?.setBoolean(panel, true)
                        depthEnabledInnerField?.setBoolean(interactor, true)
                        val imageView = deductedImageViewField?.get(interactor) as? ImageView
                        if (imageView != null && imageView.drawable == null) {
                            updateDeductedMethod?.invoke(interactor)
                        }
                    }
                }
                val result = chain.proceed()
                if (active && interactor != null) {
                    runCatching {
                        val dualClock = isDualClockField?.getBoolean(panel) ?: false
                        if (!dualClock && actualDisplayDepthField?.getBoolean(interactor) != true) {
                            actualDisplayDepthField?.setBoolean(interactor, true)
                            updateElementsMethod?.invoke(panel)
                        }
                    }
                }
                result
            }
        }

        // 4. KeyguardDepthInteractor.updateDeductedImageView -> ensure depthEffectEnableInner is
        //    true before the IO decoder checks it.
        updateDeductedMethod?.let { method ->
            bind(method, "sysui-depth-bg-update-deducted") { chain ->
                val panel = panelRef.get()
                val interactor = chain.thisObject
                if (panel != null && interactor != null && evaluateActive(panel, preferences)) {
                    runCatching {
                        depthEnabledField?.setBoolean(panel, true)
                        depthEnabledInnerField?.setBoolean(interactor, true)
                    }
                }
                chain.proceed()
            }
        }

        // 5. KeyguardPanelViewController$onViewAttachedToWindow$1.handleValueChanged(int, boolean)
        //    (wallpaper_effect_type_2 observer) -> treat shader effect types as depth-enabled when
        //    depth-background-only is active so native decoding & state updates run normally.
        runCatching {
            val observerInner = loader.loadClass(
                "com.android.keyguard.panel.KeyguardPanelViewController\$onViewAttachedToWindow\$1",
            )
            val handleChanged = observerInner.declaredMethods.firstOrNull {
                it.name == "handleValueChanged" && it.parameterCount == 2
            }
            if (handleChanged != null) {
                bind(handleChanged, "sysui-depth-bg-effect-observer") { chain ->
                    val observer = chain.thisObject
                    val panel = panelRef.get()
                        ?: runCatching { resolveField(observerInner, "this\$0")?.get(observer) }.getOrNull()
                    if (panel != null) trackPanel(panel, preferences)
                    val isEffectObserver = panel != null &&
                        runCatching { wallpaperEffectObserverField?.get(panel) === observer }.getOrDefault(false)
                    if (isEffectObserver && panel != null) {
                        val effectType = chain.getArg(0) as? Int ?: 0
                        val observed = chain.getArg(1) as? Boolean ?: false
                        if (observed && evaluateActive(panel, preferences, effectTypeOverride = effectType)) {
                            return@bind chain.proceed(arrayOf<Any>(2, true))
                        }
                    }
                    chain.proceed()
                }
            }
        }

        HookModuleLogger.log(module, ModuleLog.INFO, "DepthBackground", "Installed native SystemUI depth-background hooks")
    }

    private fun trackPanel(panel: Any, preferences: SharedPreferences) {
        if (panelRef.get() !== panel) {
            panelRef = WeakReference(panel)
        }
        val ctx = runCatching { contextField?.get(panel) as? Context }.getOrNull()
        if (ctx != null) ensureObservers(ctx, preferences)
    }

    private fun evaluateActive(
        panel: Any,
        preferences: SharedPreferences,
        effectTypeOverride: Int? = null,
    ): Boolean {
        val active = runCatching {
            if (!preferences.getBoolean(KEY_WALLPAPER_DEPTH_BACKGROUND_ONLY, false)) return@runCatching false
            val ctx = (contextField?.get(panel) as? Context) ?: observedContext ?: return@runCatching false
            if (Settings.System.getInt(ctx.contentResolver, KEY_LOCKSCREEN_DEPTH_BG_ACTIVE_SYSTEM, 0) != 1) {
                return@runCatching false
            }
            val effectType = effectTypeOverride
                ?: Settings.Secure.getInt(ctx.contentResolver, "wallpaper_effect_type_2", 0)
            // Must be a live image shader effect (not original=0, not native depth=2, not video depth=10).
            if (effectType == 0 || effectType == 2 || effectType == 10) return@runCatching false
            val interactor = interactorField?.get(panel) ?: return@runCatching false
            if (depthVideoEnableField?.getBoolean(interactor) == true) return@runCatching false
            val lockInfo = constantInfoField?.get(panel) ?: return@runCatching false
            val wpInfo = lockInfo.javaClass.getMethod("getWallpaperInfo").invoke(lockInfo) ?: return@runCatching false
            val cropSubject = wpInfo.javaClass.getMethod("getCropSubject").invoke(wpInfo) as? String
                ?: return@runCatching false
            cropSubject.isNotBlank() && File(cropSubject).exists()
        }.getOrDefault(false)
        cachedActive = active
        return active
    }

    private fun refreshPanel(panel: Any, preferences: SharedPreferences) {
        runCatching {
            val active = evaluateActive(panel, preferences)
            val interactor = interactorField?.get(panel) ?: return@runCatching
            val ctx = (contextField?.get(panel) as? Context) ?: observedContext ?: return@runCatching
            val effectType = Settings.Secure.getInt(ctx.contentResolver, "wallpaper_effect_type_2", 0)
            val desired = active || effectType == 2
            val current = depthEnabledField?.getBoolean(panel) ?: false
            if (desired != current || (active && (deductedImageViewField?.get(interactor) as? ImageView)?.drawable == null)) {
                depthEnabledField?.setBoolean(panel, desired)
                depthEnabledInnerField?.setBoolean(interactor, desired)
                updateDeductedMethod?.invoke(interactor)
            }
            updateShowDepthMethod?.invoke(panel)
        }
    }

    private fun ensureObservers(context: Context, preferences: SharedPreferences) {
        val appContext = context.applicationContext ?: context
        if (observedContext == null) observedContext = appContext
        if (!observerRegistered) {
            synchronized(this) {
                if (!observerRegistered) {
                    runCatching {
                        val observer = object : ContentObserver(mainHandler) {
                            override fun onChange(selfChange: Boolean) {
                                panelRef.get()?.let { refreshPanel(it, preferences) }
                            }
                        }
                        appContext.contentResolver.registerContentObserver(
                            Settings.System.getUriFor(KEY_LOCKSCREEN_DEPTH_BG_ACTIVE_SYSTEM),
                            false,
                            observer,
                        )
                        appContext.contentResolver.registerContentObserver(
                            Settings.Secure.getUriFor("wallpaper_effect_type_2"),
                            false,
                            observer,
                        )
                        observerRegistered = true
                    }
                }
            }
        }
        if (!prefListenerRegistered) {
            synchronized(this) {
                if (!prefListenerRegistered) {
                    val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
                        if (key != KEY_WALLPAPER_DEPTH_BACKGROUND_ONLY) return@OnSharedPreferenceChangeListener
                        mainHandler.post { panelRef.get()?.let { refreshPanel(it, preferences) } }
                    }
                    prefListener = listener
                    runCatching {
                        preferences.registerOnSharedPreferenceChangeListener(listener)
                        prefListenerRegistered = true
                    }
                }
            }
        }
    }

    private fun bind(method: Method, id: String, action: (io.github.libxposed.api.XposedInterface.Chain) -> Any?) {
        if (method in installed) return
        method.isAccessible = true
        module.hookDeoptimized(method)
            .setExceptionMode(ExceptionMode.PROTECTIVE)
            .setId(id)
            .intercept { action(it) }
        installed.add(method)
    }

    private fun resolveField(cls: Class<*>, name: String): Field? {
        var cur: Class<*>? = cls
        while (cur != null && cur != Any::class.java) {
            val found = runCatching { cur.getDeclaredField(name).apply { isAccessible = true } }.getOrNull()
            if (found != null) return found
            cur = cur.superclass
        }
        return null
    }
}
