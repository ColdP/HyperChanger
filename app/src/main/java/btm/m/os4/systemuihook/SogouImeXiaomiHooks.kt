// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 btm_m
package btm.m.os4.systemuihook

import android.content.Context
import android.content.SharedPreferences
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Point
import android.graphics.Rect
import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.inputmethodservice.InputMethodService
import android.os.Build
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.ViewTreeObserver
import android.view.Window
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.PopupWindow
import android.widget.Switch
import android.widget.TextView
import io.github.libxposed.api.XposedInterface.ExceptionMode
import io.github.libxposed.api.XposedInterface.HookBuilder
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface.PackageLoadedParam
import java.lang.ref.WeakReference
import java.lang.reflect.Executable
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.util.Collections
import java.util.WeakHashMap
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Hooks for Sogou Input Method Xiaomi Edition (`com.sohu.inputmethod.sogou.xiaomi`):
 * 1. Default-skin keyboard appearance (unified decor backdrop, HyperOS pass-window blur,
 *    corner radius, opacity, top highlight, border stroke, and outer shadow).
 * 2. Performance optimization (disables RMonitor/Bugly/Fluency monitors and Beacon/SLog/Pingback telemetry).
 * 3. Activity reminder & promotional push removal.
 * 4. Settings UI title bar progressive blur (adapted from SettingsTitleBarBlurHooks.kt).
 */
internal class SogouImeXiaomiHooks(
    private val module: XposedModule,
    private val hookDeoptimized: (Executable) -> HookBuilder,
) {
    private var installed = false
    private lateinit var preferences: SharedPreferences

    // Cached reflection for default-skin detection: com.sohu.inputmethod.thememanager.a.l().y()
    private var themeManagerInstanceMethod: Method? = null
    private var themeManagerIsSystemMethod: Method? = null

    // Cached reflection for Xiaomi native blur/material APIs on android.view.View
    private var getViewRootImpl: Method? = null
    private var needPassWindowBlurField: Field? = null
    private var setPassWindowBlurEnabled: Method? = null
    private var setMiBlurWinType: Method? = null
    private var setMixEffectEnabled: Method? = null
    private var setMiBgBlurMode: Method? = null
    private var setMiViewBlurMode: Method? = null
    private var setMiBgBlurRadius: Method? = null
    private var setMiBgBlurType: Method? = null
    private var setMiBgBlendColors: Method? = null
    private var addMiBgBlendColor: Method? = null
    private var clearMiBgBlendColor: Method? = null
    private var setGradientBlurParams: Method? = null

    // Scoped pass-window blur admission for this IME package only on the calling thread
    private val passWindowBlurThreadPkg = ThreadLocal<String>()
    @Volatile private var passWindowBlurStubHooked = false

    private data class BackdropStyleKey(
        val isDark: Boolean,
        val blurEnabled: Boolean,
        val blurRadiusPx: Int,
        val opacity: Int,
        val cornerRadiusPx: Float,
        val highlightEnabled: Boolean,
        val strokeWidthPx: Float,
        val shadowIntensity: Int,
        val width: Int,
        val height: Int,
    )

    private class ImeWindowBackdropState(
        val decorView: WeakReference<ViewGroup>,
        val window: WeakReference<Window>,
    ) {
        var carrier: View? = null
        var effectView: View? = null
        var shader: RuntimeShader? = null
        var lastStyle: BackdropStyleKey? = null
        var lastViewRoot: Any? = null
        val panelBounds: Rect = Rect()
        var originalWindowBgCaptured: Boolean = false
        var originalWindowBg: Drawable? = null
        var pendingWinTypeRunnable: Runnable? = null
        var active: Boolean = false
        var preDrawListener: ViewTreeObserver.OnPreDrawListener? = null
        var observedDecor: WeakReference<ViewGroup>? = null
    }

    private val imeBackdropStates = Collections.synchronizedMap(WeakHashMap<ViewGroup, ImeWindowBackdropState>())
    private val clearedViewBackgrounds = Collections.synchronizedMap(WeakHashMap<View, Drawable?>())
    private val activeCoveringPopups = Collections.synchronizedMap(WeakHashMap<PopupWindow, List<View>>())
    @Volatile private var activeImeServiceRef: WeakReference<InputMethodService>? = null
    @Volatile private var activeRootContainerRef: WeakReference<View>? = null

    // Settings ActionBarContainer progressive blur state
    private data class TitleBarState(
        val blur: View,
        var originalPrimary: Drawable? = null,
        var originalViewBg: Drawable? = null,
        var cleared: Boolean = false,
        var lastRadius: Float = -1f,
        var lastHeight: Int = -1,
        var lastAlpha: Float = 0f,
        var originalClipChildren: Boolean? = null,
        var failed: Boolean = false,
    )

    private val titleBarOwned = Collections.synchronizedMap(WeakHashMap<ViewGroup, TitleBarState>())

    fun install(param: PackageLoadedParam, prefs: SharedPreferences) {
        if (installed || param.packageName != SOGOU_IME_XIAOMI_PACKAGE) return
        preferences = prefs
        val settings = readSogouImeXiaomiSettings(prefs)
        if (!settings.hasAnyFeatureEnabled()) return
        installed = true

        val loader = param.defaultClassLoader
        resolveMiBlurMethods()
        resolveDefaultSkinMethods(loader)

        if (settings.keyboardAppearanceEnabled) {
            runCatching { installKeyboardAppearanceHooks(loader) }
                .onFailure { HookModuleLogger.log(module, Log.WARN, TAG, "Could not install keyboard appearance hooks", it) }
        }
        if (settings.disablePerformanceMonitors) {
            runCatching { installPerformanceMonitorHooks(loader) }
                .onFailure { HookModuleLogger.log(module, Log.WARN, TAG, "Could not install performance monitor hooks", it) }
        }
        if (settings.disableTelemetryUpload) {
            runCatching { installTelemetryHooks(loader) }
                .onFailure { HookModuleLogger.log(module, Log.WARN, TAG, "Could not install telemetry hooks", it) }
        }
        if (settings.disableActivityReminders) {
            runCatching { installActivityReminderHooks(loader) }
                .onFailure { HookModuleLogger.log(module, Log.WARN, TAG, "Could not install activity reminder hooks", it) }
        }
        if (settings.settingsTitleBarBlur) {
            runCatching { installSettingsTitleBarBlurHooks(loader) }
                .onFailure { HookModuleLogger.log(module, Log.WARN, TAG, "Could not install settings title bar blur hooks", it) }
        }
        HookModuleLogger.log(
            module,
            Log.INFO,
            TAG,
            "Installed Sogou IME Xiaomi hooks (appearance=${settings.keyboardAppearanceEnabled}, monitors=${settings.disablePerformanceMonitors}, telemetry=${settings.disableTelemetryUpload}, reminders=${settings.disableActivityReminders}, titleBarBlur=${settings.settingsTitleBarBlur})",
        )
    }

    private fun resolveMiBlurMethods() {
        val viewClass = View::class.java
        getViewRootImpl = runCatching { viewClass.getMethod("getViewRootImpl") }.getOrNull()
        needPassWindowBlurField = runCatching {
            viewClass.getDeclaredField("mNeedPassWindowBlur").apply { isAccessible = true }
        }.getOrNull()
        setPassWindowBlurEnabled = runCatching {
            viewClass.getMethod("setPassWindowBlurEnabled", Boolean::class.javaPrimitiveType)
        }.getOrNull()
        setMiBlurWinType = runCatching {
            viewClass.getMethod("setMiBlurWinType", Int::class.javaPrimitiveType)
        }.getOrNull()
        setMixEffectEnabled = runCatching {
            viewClass.getMethod("setMixEffectEnabled", Boolean::class.javaPrimitiveType)
        }.getOrNull()
        setMiBgBlurMode = runCatching {
            viewClass.getMethod("setMiBackgroundBlurMode", Int::class.javaPrimitiveType)
        }.getOrNull()
        setMiViewBlurMode = runCatching {
            viewClass.getMethod("setMiViewBlurMode", Int::class.javaPrimitiveType)
        }.getOrNull()
        setMiBgBlurRadius = runCatching {
            viewClass.getMethod("setMiBackgroundBlurRadius", Int::class.javaPrimitiveType)
        }.getOrNull()
        setMiBgBlurType = runCatching {
            viewClass.getMethod("setMiBackgroundBlurType", Int::class.javaPrimitiveType)
        }.getOrNull()
        setMiBgBlendColors = runCatching {
            viewClass.getMethod("setMiBackgroundBlendColors", ArrayList::class.java)
        }.getOrNull()
        addMiBgBlendColor = runCatching {
            viewClass.getMethod("addMiBackgroundBlendColor", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
        }.getOrNull()
        clearMiBgBlendColor = runCatching {
            viewClass.getMethod("clearMiBackgroundBlendColor")
        }.getOrNull()
        setGradientBlurParams = runCatching {
            viewClass.getMethod("setBackgroundGradientBlurParams", FloatArray::class.java, Int::class.javaPrimitiveType)
        }.getOrNull()
    }

    private fun ensurePassWindowBlurAdmissionHook() {
        if (passWindowBlurStubHooked) return
        synchronized(this) {
            if (passWindowBlurStubHooked) return
            runCatching {
                val stubClass = Class.forName("android.view.ViewRootImplStub", true, View::class.java.classLoader)
                val stub = stubClass.getMethod("getInstance").invoke(null) ?: return
                val allowMethod = stub.javaClass.getMethod("isPassWindowBlurAllowed", String::class.java)
                hookDeoptimized(allowMethod).setExceptionMode(ExceptionMode.PROTECTIVE)
                    .setId("hyperchanger:sogou-ime:pass-window-blur-allow").intercept { chain ->
                        val candidate = chain.args.firstOrNull() as? String
                        val allowed = passWindowBlurThreadPkg.get()
                        if (candidate != null && candidate == allowed) true else chain.proceed()
                    }
            }
            passWindowBlurStubHooked = true
        }
    }

    private fun invokePassWindowBlurEnabled(view: View, enabled: Boolean): Boolean {
        val setter = setPassWindowBlurEnabled ?: return false
        val root = runCatching { getViewRootImpl?.invoke(view) }.getOrNull() ?: return false
        val filterField = runCatching {
            root.javaClass.getDeclaredField("mPassWindowBlurFilterData").apply { isAccessible = true }
        }.getOrNull()
        val originalFilter = filterField?.get(root) as? String
        val packageName = runCatching {
            val rootContext = root.javaClass.getDeclaredField("mContext").apply { isAccessible = true }
                .get(root) as Context
            Context::class.java.getMethod("getBasePackageName").invoke(rootContext) as String
        }.getOrDefault(SOGOU_IME_XIAOMI_PACKAGE)

        val needsFilterPatch = !originalFilter.isNullOrEmpty() && !originalFilter.contains(packageName)
        return try {
            if (needsFilterPatch) {
                filterField?.set(root, "$originalFilter $packageName")
            }
            if (filterField == null) {
                ensurePassWindowBlurAdmissionHook()
                val prev = passWindowBlurThreadPkg.get()
                passWindowBlurThreadPkg.set(packageName)
                try {
                    setter.invoke(view, enabled)
                } finally {
                    if (prev == null) passWindowBlurThreadPkg.remove() else passWindowBlurThreadPkg.set(prev)
                }
            } else {
                setter.invoke(view, enabled)
            }
            val field = needPassWindowBlurField
            field == null || field.getBoolean(view) == enabled
        } catch (_: Throwable) {
            false
        } finally {
            if (needsFilterPatch) {
                runCatching { filterField?.set(root, originalFilter) }
            }
        }
    }

    private fun resolveDefaultSkinMethods(loader: ClassLoader) {
        runCatching {
            val themeMgr = loader.loadClass("com.sohu.inputmethod.thememanager.a")
            themeManagerInstanceMethod = themeMgr.getDeclaredMethod("l").apply { isAccessible = true }
            themeManagerIsSystemMethod = themeMgr.getDeclaredMethod("y").apply { isAccessible = true }
        }
    }

    private fun isDefaultSkin(): Boolean = runCatching {
        val instance = themeManagerInstanceMethod?.invoke(null) ?: return false
        (themeManagerIsSystemMethod?.invoke(instance) as? Boolean) == true
    }.getOrDefault(false)

    // -------------------------------------------------------------------------
    // 1. Keyboard Appearance (Default Skin Only)
    // -------------------------------------------------------------------------

    private fun installKeyboardAppearanceHooks(loader: ClassLoader) {
        // 1a. Track IME service window lifecycle to mount/update the unified decor backdrop
        val imeServiceClass = InputMethodService::class.java
        runCatching {
            val onStartInputView = imeServiceClass.getMethod(
                "onStartInputView",
                EditorInfo::class.java,
                Boolean::class.javaPrimitiveType,
            )
            hookDeoptimized(onStartInputView).setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("hyperchanger:sogou-ime:start-input-view").intercept { chain ->
                    val result = chain.proceed()
                    (chain.thisObject as? InputMethodService)?.let { service ->
                        activeImeServiceRef = WeakReference(service)
                        reconcileImeBackdrop(service)
                    }
                    result
                }
        }
        runCatching {
            val onWindowShown = imeServiceClass.getMethod("onWindowShown")
            hookDeoptimized(onWindowShown).setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("hyperchanger:sogou-ime:window-shown").intercept { chain ->
                    val result = chain.proceed()
                    (chain.thisObject as? InputMethodService)?.let { service ->
                        activeImeServiceRef = WeakReference(service)
                        reconcileImeBackdrop(service)
                    }
                    result
                }
        }
        runCatching {
            val onConfigureWindow = imeServiceClass.getMethod(
                "onConfigureWindow",
                Window::class.java,
                Boolean::class.javaPrimitiveType,
                Boolean::class.javaPrimitiveType,
            )
            hookDeoptimized(onConfigureWindow).setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("hyperchanger:sogou-ime:configure-window").intercept { chain ->
                    val result = chain.proceed()
                    (chain.thisObject as? InputMethodService)?.let { service ->
                        activeImeServiceRef = WeakReference(service)
                        reconcileImeBackdrop(service)
                    }
                    result
                }
        }
        runCatching {
            val onWindowHidden = imeServiceClass.getMethod("onWindowHidden")
            hookDeoptimized(onWindowHidden).setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("hyperchanger:sogou-ime:window-hidden").intercept { chain ->
                    val result = chain.proceed()
                    (chain.thisObject as? InputMethodService)?.let { hideImeBackdrop(it) }
                    result
                }
        }

        // 1b. Track NormalIMERootContainer geometry so the decor backdrop matches its top & width
        val rootClass = loader.loadClass("com.sohu.inputmethod.ui.frame.NormalIMERootContainer")
        val dispatchDraw = findMethodInHierarchy(rootClass, "dispatchDraw", Canvas::class.java)
        if (dispatchDraw != null) {
            hookDeoptimized(dispatchDraw).setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("hyperchanger:sogou-ime:root-dispatch-draw").intercept { chain ->
                    val view = chain.thisObject as? View
                    if (view != null && rootClass.isInstance(view)) {
                        activeRootContainerRef = WeakReference(view)
                        activeImeServiceRef?.get()?.let { reconcileImeBackdrop(it, view) }
                    }
                    chain.proceed()
                }
        }

        // 1c. Clear default-skin candidate/toolbar opaque background (both drawAlways AND View.background!)
        runCatching {
            val candidateClass = loader.loadClass("com.sohu.inputmethod.main.view.IMEInputCandidateViewContainer")
            val drawAlways = candidateClass.getDeclaredMethod("drawAlways", Canvas::class.java).apply { isAccessible = true }
            hookDeoptimized(drawAlways).setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("hyperchanger:sogou-ime:candidate-bg-clear").intercept { chain ->
                    val settings = readSogouImeXiaomiSettings(preferences)
                    if (settings.keyboardAppearanceEnabled && isDefaultSkin()) {
                        null
                    } else {
                        chain.proceed()
                    }
                }
            val candidateDispatchDraw = candidateClass.getDeclaredMethod("dispatchDraw", Canvas::class.java).apply { isAccessible = true }
            hookDeoptimized(candidateDispatchDraw).setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("hyperchanger:sogou-ime:candidate-view-bg-clear").intercept { chain ->
                    val view = chain.thisObject as? View
                    val settings = readSogouImeXiaomiSettings(preferences)
                    if (view != null && settings.keyboardAppearanceEnabled && isDefaultSkin()) {
                        clearViewBackgroundTracked(view)
                    }
                    chain.proceed()
                }
            // Intercept setBackgroundDrawable on IMEInputCandidateViewContainer directly
            val setBg = findMethodInHierarchy(candidateClass, "setBackgroundDrawable", Drawable::class.java)
            if (setBg != null && setBg.declaringClass == candidateClass) {
                hookDeoptimized(setBg).setExceptionMode(ExceptionMode.PROTECTIVE)
                    .setId("hyperchanger:sogou-ime:candidate-setbg").intercept { chain ->
                        val settings = readSogouImeXiaomiSettings(preferences)
                        if (settings.keyboardAppearanceEnabled && isDefaultSkin()) null else chain.proceed()
                    }
            }
        }

        // 1d. Skip default-skin keyboard body opaque background (KeyboardRootComponentView.onDraw)
        runCatching {
            val keyboardViewClass = loader.loadClass("com.sohu.inputmethod.sogou.keyboard.KeyboardRootComponentView")
            val bgField = keyboardViewClass.getDeclaredField("mKeyboardBg").apply { isAccessible = true }
            val onDraw = keyboardViewClass.getDeclaredMethod("onDraw", Canvas::class.java).apply { isAccessible = true }
            hookDeoptimized(onDraw).setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("hyperchanger:sogou-ime:keyboard-bg-clear").intercept { chain ->
                    val target = chain.thisObject
                    val settings = readSogouImeXiaomiSettings(preferences)
                    if (target != null && settings.keyboardAppearanceEnabled && isDefaultSkin()) {
                        val saved = bgField.get(target)
                        if (saved != null) {
                            bgField.set(target, null)
                            try {
                                chain.proceed()
                            } finally {
                                bgField.set(target, saved)
                            }
                        } else {
                            chain.proceed()
                        }
                    } else {
                        chain.proceed()
                    }
                }
        }

        // 1e. Make Xiaomi bottom chin / navigation bar transparent so unified glass covers the bottom cleanly
        runCatching {
            val navHelperClass = loader.loadClass("com.sogou.inputmethod.oem.xiaomi.screen.j")
            val getNavColor = navHelperClass.getDeclaredMethod("c").apply { isAccessible = true }
            hookDeoptimized(getNavColor).setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("hyperchanger:sogou-ime:nav-bar-color").intercept { chain ->
                    val settings = readSogouImeXiaomiSettings(preferences)
                    if (settings.keyboardAppearanceEnabled && isDefaultSkin()) {
                        Color.TRANSPARENT
                    } else {
                        chain.proceed()
                    }
                }
        }

        // 1f. Remove the 1px top hairline drawn by RootContainer via com.sohu.inputmethod.ui.frame.g.a(...)
        runCatching {
            val topLineHelper = loader.loadClass("com.sohu.inputmethod.ui.frame.g")
            val drawTopLine = topLineHelper.getDeclaredMethod(
                "a",
                Canvas::class.java,
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                Boolean::class.javaPrimitiveType,
            ).apply { isAccessible = true }
            hookDeoptimized(drawTopLine).setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("hyperchanger:sogou-ime:top-hairline-clear").intercept { chain ->
                    val settings = readSogouImeXiaomiSettings(preferences)
                    if (settings.keyboardAppearanceEnabled && isDefaultSkin()) null else chain.proceed()
                }
        }

        // 1g. Skip wallpaper/opaque background in MoreSymbolRootView (symbol panel)
        runCatching {
            val symbolRootClass = loader.loadClass("com.sohu.inputmethod.sogou.moresymbol.MoreSymbolRootView")
            val drawWallpaperBg = symbolRootClass.getDeclaredMethod("drawWallpaperBackground", Canvas::class.java)
                .apply { isAccessible = true }
            hookDeoptimized(drawWallpaperBg).setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("hyperchanger:sogou-ime:symbol-bg-clear").intercept { chain ->
                    val settings = readSogouImeXiaomiSettings(preferences)
                    if (settings.keyboardAppearanceEnabled && isDefaultSkin()) null else chain.proceed()
                }
        }

        // 1h. Adapt keyboard-covering PopupWindow secondary panels (symbol, keyboard switcher, more functions, etc.)
        runCatching {
            val showAtLocation = PopupWindow::class.java.getMethod(
                "showAtLocation",
                View::class.java,
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
            )
            hookDeoptimized(showAtLocation).setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("hyperchanger:sogou-ime:popup-show").intercept { chain ->
                    val result = chain.proceed()
                    val popup = chain.thisObject as? PopupWindow
                    if (popup != null) {
                        val settings = readSogouImeXiaomiSettings(preferences)
                        if (settings.keyboardAppearanceEnabled && isDefaultSkin()) {
                            adaptSecondaryPopupWindow(popup)
                        }
                    }
                    result
                }

            val dismiss = PopupWindow::class.java.getMethod("dismiss")
            hookDeoptimized(dismiss).setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("hyperchanger:sogou-ime:popup-dismiss").intercept { chain ->
                    val popup = chain.thisObject as? PopupWindow
                    if (popup != null) {
                        releaseSecondaryPopupWindow(popup)
                    }
                    chain.proceed()
                }
        }

        // 1i. Keycap background opacity: uses Canvas.saveLayerAlpha around virtualwidget.component.g.l1(Canvas)
        // because Sogou's custom theme drawables (com.sogou.theme.data.drawable.j) ignore setAlpha() when q == 0.
        // Labels/icons are drawn separately in T2(Canvas), so they remain 100% crisp and opaque.
        runCatching {
            val compClass = loader.loadClass("com.sogou.imskit.core.ui.virtualwidget.component.g")
            val bgDrawableField = compClass.getDeclaredField("L").apply { isAccessible = true }
            val widthField = compClass.getDeclaredField("E").apply { isAccessible = true }
            val drawBgMethod = compClass.getDeclaredMethod("l1", Canvas::class.java).apply { isAccessible = true }
            hookDeoptimized(drawBgMethod).setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("hyperchanger:sogou-ime:keycap-opacity").intercept { chain ->
                    val target = chain.thisObject
                    val canvas = chain.args.firstOrNull() as? Canvas
                    val settings = readSogouImeXiaomiSettings(preferences)
                    if (target != null && canvas != null &&
                        settings.keyboardAppearanceEnabled && settings.keyboardKeycapOpacityEnabled && isDefaultSkin()
                    ) {
                        val drawable = bgDrawableField.get(target) as? Drawable
                        val compW = runCatching { widthField.getInt(target) }.getOrDefault(0)
                        val screenW = activeRootContainerRef?.get()?.width ?: 1080
                        val className = target.javaClass.name
                        val isKeycap = drawable != null &&
                            compW in 1 until (screenW * 0.85f).toInt() &&
                            !className.contains("Candidate", ignoreCase = true)
                        if (isKeycap) {
                            val targetAlpha = (settings.keyboardKeycapOpacity.coerceIn(10, 100) * 255 / 100)
                                .coerceIn(25, 255)
                            if (targetAlpha < 255) {
                                val saveCount = canvas.saveLayerAlpha(null, targetAlpha)
                                return@intercept try {
                                    chain.proceed()
                                } finally {
                                    canvas.restoreToCount(saveCount)
                                }
                            }
                        }
                    }
                    chain.proceed()
                }
        }

        // 1j. Composing pinyin (BaseComposingView) & Cloud candidate (CandidateCloudView):
        // restyle sharp opaque rectangles into sleek frosted-glass pills floating above the rounded keyboard corners.
        runCatching {
            val composingClass = loader.loadClass("com.sohu.inputmethod.sogou.BaseComposingView")
            val updateBg = composingClass.getDeclaredMethod("updateHyperMaterialBg").apply { isAccessible = true }
            hookDeoptimized(updateBg).setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("hyperchanger:sogou-ime:composing-pill").intercept { chain ->
                    val result = chain.proceed()
                    (chain.thisObject as? View)?.let { view ->
                        val settings = readSogouImeXiaomiSettings(preferences)
                        if (settings.keyboardAppearanceEnabled && isDefaultSkin()) {
                            applyFloatingGlassPill(view, settings, isLeft = true)
                        } else {
                            clearFloatingGlassPill(view)
                        }
                    }
                    result
                }
            val composingOnDraw = composingClass.getDeclaredMethod("onDraw", Canvas::class.java).apply { isAccessible = true }
            hookDeoptimized(composingOnDraw).setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("hyperchanger:sogou-ime:composing-pill-draw").intercept { chain ->
                    (chain.thisObject as? View)?.let { view ->
                        val settings = readSogouImeXiaomiSettings(preferences)
                        if (settings.keyboardAppearanceEnabled && isDefaultSkin()) {
                            applyFloatingGlassPill(view, settings, isLeft = true)
                        }
                    }
                    chain.proceed()
                }
        }
        runCatching {
            val cloudClass = loader.loadClass("com.sohu.inputmethod.sogou.CandidateCloudView")
            val updateCloudBg = cloudClass.getDeclaredMethod("updateHyperMaterialBg", View::class.java).apply { isAccessible = true }
            hookDeoptimized(updateCloudBg).setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("hyperchanger:sogou-ime:cloud-pill").intercept { chain ->
                    val result = chain.proceed()
                    (chain.args.firstOrNull() as? View)?.let { view ->
                        val settings = readSogouImeXiaomiSettings(preferences)
                        if (settings.keyboardAppearanceEnabled && isDefaultSkin()) {
                            applyFloatingGlassPill(view, settings, isLeft = false)
                        } else {
                            clearFloatingGlassPill(view)
                        }
                    }
                    result
                }
        }

        // 1k. Candidate bar right-side expand/close button background cleanup (remove opaque square behind '>')
        runCatching {
            val candidateClass = loader.loadClass("com.sohu.inputmethod.main.view.IMEInputCandidateViewContainer")
            val buttonsParentField = candidateClass.getDeclaredField("mButtonsParent").apply { isAccessible = true }
            val setImageMoreBg = candidateClass.declaredMethods.firstOrNull { it.name == "setImageMoreBg" }
            if (setImageMoreBg != null) {
                hookDeoptimized(setImageMoreBg).setExceptionMode(ExceptionMode.PROTECTIVE)
                    .setId("hyperchanger:sogou-ime:cand-more-bg").intercept { chain ->
                        val result = chain.proceed()
                        val settings = readSogouImeXiaomiSettings(preferences)
                        if (settings.keyboardAppearanceEnabled && isDefaultSkin()) {
                            runCatching {
                                val buttonsParent = chain.thisObject?.let { buttonsParentField.get(it) } ?: return@runCatching
                                val t4 = buttonsParent.javaClass.declaredMethods.firstOrNull {
                                    it.name == "t4" && it.parameterCount == 1
                                }
                                t4?.apply { isAccessible = true }?.invoke(buttonsParent, arrayOfNulls<Drawable>(4))
                            }
                        }
                        result
                    }
            }
        }
    }

    private fun applyFloatingGlassPill(view: View, settings: SogouImeXiaomiSettings, @Suppress("UNUSED_PARAMETER") isLeft: Boolean) {
        val density = view.resources.displayMetrics.density
        val isDark = (view.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        val insetH = (3f * density).roundToInt()
        val insetV = (2f * density).roundToInt()
        val innerH = (view.height - insetV * 2).coerceAtLeast((20f * density).roundToInt())
        val cornerPx = (innerH * 0.5f).coerceIn(10f * density, 20f * density)

        val effectiveOpacity = settings.keyboardBackgroundOpacity.coerceIn(58, 92)
        val fillAlpha = (effectiveOpacity * 255 / 100).coerceIn(148, 235)
        val fillColor = if (isDark) {
            Color.argb(fillAlpha, 34, 36, 40)
        } else {
            Color.argb(fillAlpha, 246, 247, 249)
        }
        val strokeColor = if (isDark) {
            Color.argb(46, 255, 255, 255)
        } else {
            Color.argb(170, 255, 255, 255)
        }

        val pill = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = cornerPx
            setColor(fillColor)
            setStroke((0.8f * density).roundToInt().coerceAtLeast(1), strokeColor)
        }
        // Keep translation at 0 and inset the pill inside the view's exact bounds so parent containers
        // (including fixed-size PopupWindows) never clip the rounded corners.
        view.background = InsetDrawable(pill, insetH, insetV, insetH, insetV)
        view.clipToOutline = false
        if (view.translationX != 0f) view.translationX = 0f
        if (view.translationY != 0f) view.translationY = 0f
        if (view.elevation != 0f) view.elevation = 0f
        (view.parent as? ViewGroup)?.let { parent ->
            if (parent.background != null) clearViewBackgroundTracked(parent)
        }
    }

    private fun clearFloatingGlassPill(view: View) {
        if (view.translationX != 0f) view.translationX = 0f
        if (view.translationY != 0f) view.translationY = 0f
        if (view.elevation != 0f) view.elevation = 0f
        view.clipToOutline = false
    }

    private fun adaptSecondaryPopupWindow(popup: PopupWindow) {
        val content = popup.contentView ?: return
        val applyTask = Runnable {
            if (!popup.isShowing) return@Runnable
            val settings = readSogouImeXiaomiSettings(preferences)
            if (!settings.keyboardAppearanceEnabled || !isDefaultSkin()) return@Runnable

            val service = activeImeServiceRef?.get() ?: return@Runnable
            val decor = service.window?.window?.decorView as? ViewGroup ?: return@Runnable
            val imeState = imeBackdropStates[decor] ?: return@Runnable
            if (!imeState.active || imeState.panelBounds.isEmpty) return@Runnable

            val panelW = imeState.panelBounds.width()
            val panelH = imeState.panelBounds.height()
            val cw = content.width.takeIf { it > 0 } ?: popup.width
            val ch = content.height.takeIf { it > 0 } ?: popup.height
            // Only adapt secondary keyboard panels (not tiny key-preview bubbles or small tooltips).
            if (cw < (panelW * 0.80f).toInt() || ch < (panelH * 0.40f).toInt()) return@Runnable

            popup.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            val popupRoot = content.rootView
            if (popupRoot != null && popupRoot !== content) {
                clearViewBackgroundTracked(popupRoot)
            }
            val density = content.resources.displayMetrics.density
            clearPanelContainerBackgrounds(content, panelW, density)

            // Hide underlying keyboard views while this secondary panel covers them so QWERTY keys don't bleed through,
            // while keeping our decorView frosted glass carrier intact underneath!
            val rootContainer = activeRootContainerRef?.get() as? ViewGroup
            if (rootContainer != null && !activeCoveringPopups.containsKey(popup)) {
                val popupLoc = IntArray(2)
                val rootLoc = IntArray(2)
                content.getLocationOnScreen(popupLoc)
                rootContainer.getLocationOnScreen(rootLoc)
                val coversToolbar = popupLoc[1] <= rootLoc[1] + (20f * density).roundToInt()
                val hiddenViews = mutableListOf<View>()
                if (coversToolbar) {
                    if (rootContainer.visibility == View.VISIBLE) {
                        rootContainer.visibility = View.INVISIBLE
                        hiddenViews += rootContainer
                    }
                } else {
                    for (i in 0 until rootContainer.childCount) {
                        val child = rootContainer.getChildAt(i)
                        if (child.visibility == View.VISIBLE &&
                            child.javaClass.name != "com.sohu.inputmethod.main.view.IMEInputCandidateViewContainer"
                        ) {
                            child.visibility = View.INVISIBLE
                            hiddenViews += child
                        }
                    }
                }
                if (hiddenViews.isNotEmpty()) {
                    activeCoveringPopups[popup] = hiddenViews
                }
            }
        }
        content.post(applyTask)
        content.viewTreeObserver.addOnGlobalLayoutListener(object : ViewTreeObserver.OnGlobalLayoutListener {
            override fun onGlobalLayout() {
                if (!popup.isShowing) {
                    content.viewTreeObserver.takeIf { it.isAlive }?.removeOnGlobalLayoutListener(this)
                    return
                }
                applyTask.run()
            }
        })
    }

    private fun releaseSecondaryPopupWindow(popup: PopupWindow) {
        val hidden = activeCoveringPopups.remove(popup) ?: return
        hidden.forEach { view ->
            if (view.visibility == View.INVISIBLE) {
                view.visibility = View.VISIBLE
            }
        }
    }

    private fun hideImeBackdrop(service: InputMethodService) {
        val decor = service.window?.window?.decorView as? ViewGroup ?: return
        val state = imeBackdropStates[decor] ?: return
        state.carrier?.visibility = View.INVISIBLE
        state.effectView?.visibility = View.INVISIBLE
    }

    private fun reconcileImeBackdrop(service: InputMethodService, explicitRoot: View? = null) {
        val window = service.window?.window ?: return
        val decor = window.decorView as? ViewGroup ?: return
        val settings = readSogouImeXiaomiSettings(preferences)
        val shouldApply = settings.keyboardAppearanceEnabled && isDefaultSkin()

        val state = imeBackdropStates.getOrPut(decor) {
            ImeWindowBackdropState(WeakReference(decor), WeakReference(window))
        }

        if (!shouldApply) {
            restoreImeBackdrop(state, window, decor)
            return
        }

        val rootContainer = explicitRoot
            ?: activeRootContainerRef?.get()?.takeIf { it.isAttachedToWindow }
            ?: findNormalImeRoot(decor)?.also { activeRootContainerRef = WeakReference(it) }
            ?: return

        attachPreDrawObserver(state, service, decor)

        if (!rootContainer.isAttachedToWindow || rootContainer.width <= 0 || rootContainer.height <= 0 || decor.width <= 0 || decor.height <= 0) {
            return
        }

        // Clear window, ancestor, and candidate-bar backgrounds so no opaque gray leaks anywhere
        if (!state.originalWindowBgCaptured) {
            state.originalWindowBg = decor.background
            state.originalWindowBgCaptured = true
        }
        window.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            runCatching { window.setBackgroundBlurRadius(0) }
        }
        @Suppress("DEPRECATION")
        runCatching { window.navigationBarColor = Color.TRANSPARENT }
        clearAncestorsToDecor(rootContainer, decor)
        clearCandidateBarBackgrounds(rootContainer)
        // Clear opaque container backgrounds of in-window secondary panels (more functions, keyboard switcher, clipboard, spage, etc.)
        val inputArea = decor.findViewById<View>(android.R.id.inputArea) ?: rootContainer
        clearPanelContainerBackgrounds(inputArea, rootContainer.width, decor.resources.displayMetrics.density)

        // Compute keyboard panel bounds in decorView coordinates: from rootContainer top to bottom of decorView
        val rootLoc = IntArray(2)
        val decorLoc = IntArray(2)
        rootContainer.getLocationInWindow(rootLoc)
        decor.getLocationInWindow(decorLoc)
        val panelLeft = (rootLoc[0] - decorLoc[0]).coerceAtLeast(0)
        val panelTop = (rootLoc[1] - decorLoc[1]).coerceAtLeast(0)
        val panelWidth = rootContainer.width.coerceAtMost(decor.width - panelLeft)
        val panelHeight = (decor.height - panelTop).coerceAtLeast(rootContainer.height)
        if (panelWidth <= 0 || panelHeight <= 0) return

        val carrier = state.carrier ?: View(decor.context).apply {
            isClickable = false
            isFocusable = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            decor.addView(this, 0, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0))
        }.also { state.carrier = it }
        if (carrier.parent !== decor) {
            (carrier.parent as? ViewGroup)?.removeView(carrier)
            decor.addView(carrier, 0, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0))
        }

        state.panelBounds.set(panelLeft, panelTop, panelLeft + panelWidth, panelTop + panelHeight)
        layoutCarrierToBounds(carrier, state.panelBounds)
        carrier.visibility = View.VISIBLE

        val density = decor.resources.displayMetrics.density
        val isDark = (decor.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        val radiusPx = min(settings.keyboardCornerRadius * density, min(panelWidth, panelHeight) * 0.5f).coerceAtLeast(0f)
        val blurPx = if (settings.keyboardBlurEnabled) {
            (settings.keyboardBlurRadius * density + 0.5f).toInt().coerceIn(0, 400)
        } else 0
        val strokePx = (settings.keyboardStrokeWidth * density).coerceAtLeast(0f)

        val styleKey = BackdropStyleKey(
            isDark = isDark,
            blurEnabled = settings.keyboardBlurEnabled,
            blurRadiusPx = blurPx,
            opacity = settings.keyboardBackgroundOpacity,
            cornerRadiusPx = radiusPx,
            highlightEnabled = settings.keyboardHighlightEnabled,
            strokeWidthPx = strokePx,
            shadowIntensity = settings.keyboardShadowIntensity,
            width = panelWidth,
            height = panelHeight,
        )

        val currentViewRoot = runCatching { getViewRootImpl?.invoke(carrier) }.getOrNull()
        if (state.lastStyle != styleKey || state.lastViewRoot !== currentViewRoot) {
            applyCarrierOutline(carrier, radiusPx)
            if (currentViewRoot != null) {
                if (state.lastViewRoot !== currentViewRoot) {
                    clearCarrierBlur(carrier)
                }
                applyCarrierMaterial(state, carrier, styleKey)
                applyOuterEffectShader(state, decor, carrier, styleKey, density)
                state.lastStyle = styleKey
                state.lastViewRoot = currentViewRoot
            }
        } else {
            state.effectView?.let { ev ->
                if (ev.visibility != View.GONE) {
                    val outset = (60f * density + 0.5f).toInt()
                    layoutEffectView(ev, carrier, outset)
                    ev.visibility = View.VISIBLE
                }
            }
        }

        state.active = true
    }

    private fun layoutCarrierToBounds(carrier: View, bounds: Rect) {
        val w = bounds.width()
        val h = bounds.height()
        if (w <= 0 || h <= 0) return
        if (carrier.width != w || carrier.height != h || carrier.left != bounds.left || carrier.top != bounds.top) {
            carrier.measure(
                View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY),
            )
            carrier.layout(bounds.left, bounds.top, bounds.right, bounds.bottom)
            carrier.invalidateOutline()
        }
    }

    private fun applyCarrierOutline(carrier: View, radiusPx: Float) {
        if (radiusPx > 0f) {
            carrier.outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(v: View, outline: Outline) {
                    val r = min(radiusPx, min(v.width, v.height) * 0.5f)
                    outline.setRoundRect(0, 0, v.width, v.height + r.roundToInt(), r)
                }
            }
            carrier.clipToOutline = true
        } else {
            carrier.outlineProvider = ViewOutlineProvider.BACKGROUND
            carrier.clipToOutline = false
        }
        carrier.invalidateOutline()
    }

    private fun applyCarrierMaterial(state: ImeWindowBackdropState, carrier: View, style: BackdropStyleKey) {
        state.pendingWinTypeRunnable?.let(carrier::removeCallbacks)
        state.pendingWinTypeRunnable = null

        val tintBaseColor = if (style.isDark) Color.rgb(24, 25, 27) else Color.rgb(242, 243, 245)
        val opacityAlpha = (style.opacity.coerceIn(0, 100) * 255 / 100).coerceIn(0, 255)

        if (!style.blurEnabled || style.blurRadiusPx <= 0) {
            clearCarrierBlur(carrier)
            carrier.setBackgroundColor(Color.argb(opacityAlpha, Color.red(tintBaseColor), Color.green(tintBaseColor), Color.blue(tintBaseColor)))
            return
        }

        val applied = runCatching {
            carrier.setBackgroundColor(Color.TRANSPARENT)
            clearMiBgBlendColor?.invoke(carrier)
            val passOk = invokePassWindowBlurEnabled(carrier, true)
            check(passOk) { "Pass-window blur admission failed" }
            setMiBlurWinType?.invoke(carrier, 65536)
            setMixEffectEnabled?.invoke(carrier, false)
            setMiBgBlurMode?.invoke(carrier, 1)
            setMiBgBlurRadius?.invoke(carrier, style.blurRadiusPx)
            setMiViewBlurMode?.invoke(carrier, 1)

            val scale = style.opacity.coerceIn(0, 100) / 100f
            val blendMethod = setMiBgBlendColors
            if (blendMethod != null) {
                val baseColors = if (style.isDark) {
                    intArrayOf(-428838800, -1726737388, 262385602)
                } else {
                    intArrayOf(-2130706433, 1728053247, 1722132652)
                }
                val modes = if (style.isDark) intArrayOf(15, 3, 3) else intArrayOf(121, 3, 3)
                val points = ArrayList<Point>(baseColors.size)
                for (i in baseColors.indices) {
                    val c = baseColors[i]
                    val a = (Color.alpha(c) * scale).roundToInt().coerceIn(0, 255)
                    val scaled = Color.argb(a, Color.red(c), Color.green(c), Color.blue(c))
                    points.add(Point(scaled, modes[i]))
                }
                blendMethod.invoke(carrier, points)
            } else {
                addMiBgBlendColor?.invoke(
                    carrier,
                    Color.argb(opacityAlpha, Color.red(tintBaseColor), Color.green(tintBaseColor), Color.blue(tintBaseColor)),
                    101,
                )
            }
            setMiBgBlurType?.invoke(carrier, 0)

            if (setMiBlurWinType != null) {
                val runnable = Runnable {
                    state.pendingWinTypeRunnable = null
                    if (state.active && carrier.isAttachedToWindow) {
                        runCatching { setMiBlurWinType?.invoke(carrier, 1) }
                    }
                }
                state.pendingWinTypeRunnable = runnable
                carrier.postDelayed(runnable, 500L)
            }
            true
        }.getOrElse { error ->
            HookModuleLogger.log(module, Log.WARN, TAG, "HyperOS blur fallback to translucent tint", error)
            false
        }

        if (!applied) {
            clearCarrierBlur(carrier)
            carrier.setBackgroundColor(Color.argb(opacityAlpha, Color.red(tintBaseColor), Color.green(tintBaseColor), Color.blue(tintBaseColor)))
        }
    }

    private fun clearCarrierBlur(carrier: View) {
        runCatching { setMiBgBlurMode?.invoke(carrier, 0) }
        runCatching { setMiViewBlurMode?.invoke(carrier, 0) }
        runCatching { setMiBgBlurRadius?.invoke(carrier, 0) }
        runCatching { setMiBgBlurType?.invoke(carrier, 0) }
        runCatching { setMixEffectEnabled?.invoke(carrier, false) }
        runCatching { invokePassWindowBlurEnabled(carrier, false) }
        runCatching { clearMiBgBlendColor?.invoke(carrier) }
        runCatching { setMiBlurWinType?.invoke(carrier, 0) }
    }

    private fun applyOuterEffectShader(
        state: ImeWindowBackdropState,
        decor: ViewGroup,
        carrier: View,
        style: BackdropStyleKey,
        density: Float,
    ) {
        val needsEffect = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            (style.shadowIntensity > 0 || style.strokeWidthPx > 0f || style.highlightEnabled)
        if (!needsEffect) {
            state.effectView?.let {
                it.setRenderEffect(null)
                it.visibility = View.GONE
            }
            return
        }

        val effectView = state.effectView ?: View(decor.context).apply {
            setBackgroundColor(Color.TRANSPARENT)
            isClickable = false
            isFocusable = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            val idx = (decor.indexOfChild(carrier) + 1).coerceAtLeast(1)
            decor.addView(this, idx, FrameLayout.LayoutParams(0, 0))
        }.also { state.effectView = it }

        if (effectView.parent !== decor) {
            (effectView.parent as? ViewGroup)?.removeView(effectView)
            val idx = (decor.indexOfChild(carrier) + 1).coerceAtLeast(1)
            decor.addView(effectView, idx, FrameLayout.LayoutParams(0, 0))
        }

        val outset = (60f * density + 0.5f).toInt()
        layoutEffectView(effectView, carrier, outset)

        runCatching {
            val shader = state.shader ?: RuntimeShader(KEYBOARD_RIM_SHADOW_AGSL).also { state.shader = it }
            val fullW = carrier.width + outset * 2
            val fullH = carrier.height + outset * 2
            shader.setFloatUniform("uResolution", fullW.toFloat(), fullH.toFloat())
            shader.setFloatUniform("uRadii", style.cornerRadiusPx, 0f, style.cornerRadiusPx, 0f)
            shader.setFloatUniform("uOutset", outset.toFloat())

            val effectiveStrokePx = if (style.strokeWidthPx > 0f) {
                style.strokeWidthPx
            } else if (style.highlightEnabled) {
                1f * density
            } else {
                0f
            }
            shader.setFloatUniform("uStrokeWidth", effectiveStrokePx)

            val topAlpha = if (style.highlightEnabled) {
                if (style.isDark) 0.16f else 0.65f
            } else if (style.strokeWidthPx > 0f) {
                if (style.isDark) 0.10f else 0.22f
            } else {
                0f
            }
            val bottomAlpha = if (style.highlightEnabled) 0.05f else 0.02f
            shader.setFloatUniform("uStrokeAlphaTop", topAlpha)
            shader.setFloatUniform("uStrokeAlphaBottom", bottomAlpha)

            val shadowBase = if (style.isDark) 0x14484848 else 0x08000000
            shader.setFloatUniform(
                "uShadowColor",
                Color.red(shadowBase) / 255f,
                Color.green(shadowBase) / 255f,
                Color.blue(shadowBase) / 255f,
            )
            val shadowAlpha = (if (style.isDark) 0.22f else 0.12f) * (style.shadowIntensity.coerceIn(0, 100) / 100f)
            shader.setFloatUniform("uShadowAlpha", shadowAlpha)
            shader.setFloatUniform("uShadowRadius", min((if (style.isDark) 48f else 36f) * density, outset.toFloat()))

            effectView.setRenderEffect(RenderEffect.createRuntimeShaderEffect(shader, "uInputContent"))
            effectView.visibility = View.VISIBLE
        }.onFailure {
            effectView.setRenderEffect(null)
            effectView.visibility = View.GONE
        }
    }

    private fun layoutEffectView(effectView: View, carrier: View, outset: Int) {
        val w = carrier.width + outset * 2
        val h = carrier.height + outset * 2
        if (w <= 0 || h <= 0) return
        if (effectView.width != w || effectView.height != h ||
            effectView.left != carrier.left - outset || effectView.top != carrier.top - outset
        ) {
            effectView.measure(
                View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY),
            )
            effectView.layout(carrier.left - outset, carrier.top - outset, carrier.right + outset, carrier.bottom + outset)
        }
    }

    private fun clearViewBackgroundTracked(view: View) {
        if (!clearedViewBackgrounds.containsKey(view)) {
            val bg = view.background
            if (bg != null) {
                clearedViewBackgrounds[view] = bg
                view.background = null
            }
        } else if (view.background != null) {
            view.background = null
        }
    }

    private fun clearAncestorsToDecor(start: View, decor: ViewGroup) {
        var current: View? = start
        while (current != null && current !== decor) {
            clearViewBackgroundTracked(current)
            current = current.parent as? View
        }
    }

    private fun clearCandidateBarBackgrounds(root: View) {
        if (root.javaClass.name == "com.sohu.inputmethod.main.view.IMEInputCandidateViewContainer") {
            clearViewBackgroundTracked(root)
            return
        }
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) {
                val child = root.getChildAt(i)
                if (child.javaClass.name == "com.sohu.inputmethod.main.view.IMEInputCandidateViewContainer") {
                    clearViewBackgroundTracked(child)
                }
            }
        }
    }

    /**
     * Clears opaque backgrounds of full-width secondary panel containers (keyboard switcher,
     * symbol panel, more-functions panel, clipboard, emoji, spage containers, etc.) while
     * preserving individual keys, buttons, cards, and interactive controls.
     */
    private fun clearPanelContainerBackgrounds(view: View, panelWidth: Int, density: Float, depth: Int = 0) {
        if (depth > 8 || panelWidth <= 0) return
        if (view is Button || view is EditText || view is CheckBox || view is Switch || view is TextView || view is ImageView) {
            return
        }
        val className = view.javaClass.name
        val minWidth = (panelWidth * 0.85f).toInt()
        val minHeight = (36f * density).toInt()

        val isKnownPanelContainer =
            className == "com.sohu.inputmethod.platform.widget.PlatformModifyView" ||
                className == "com.sohu.inputmethod.sogou.moresymbol.MoreSymbolRootView" ||
                className == "com.sohu.inputmethod.sogou.moresymbol.widgets.gridview.CandsGridView" ||
                className == "com.sohu.inputmethod.sogou.moresymbol.widgets.itutcontentview.SupportKeyboardContentView" ||
                className == "com.sohu.inputmethod.sogou.moresymbol.widgets.category.HardSymbolCategoryView" ||
                className == "com.sohu.inputmethod.clipboard.ClipboardKeyboard" ||
                className == "com.sohu.inputmethod.main.view.IMEInputCandidateViewContainer"

        if (isKnownPanelContainer) {
            clearViewBackgroundTracked(view)
        } else if (view is ViewGroup && view.background != null) {
            val w = view.width
            val h = view.height
            // Full-width container spanning the panel (not a key, badge, or small tile)
            if (w >= minWidth && h >= minHeight) {
                clearViewBackgroundTracked(view)
            }
        }

        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                clearPanelContainerBackgrounds(view.getChildAt(i), panelWidth, density, depth + 1)
            }
        }
    }

    private fun restoreClearedAncestors() {
        synchronized(clearedViewBackgrounds) {
            clearedViewBackgrounds.entries.toList().forEach { (view, bg) ->
                view.background = bg
            }
            clearedViewBackgrounds.clear()
        }
    }

    private fun restoreImeBackdrop(state: ImeWindowBackdropState, window: Window, decor: ViewGroup) {
        if (!state.active && state.carrier == null) return
        state.active = false
        state.lastStyle = null
        state.lastViewRoot = null
        state.carrier?.let { c ->
            state.pendingWinTypeRunnable?.let(c::removeCallbacks)
            state.pendingWinTypeRunnable = null
            clearCarrierBlur(c)
            (c.parent as? ViewGroup)?.removeView(c)
        }
        state.carrier = null
        state.effectView?.let { ev ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) ev.setRenderEffect(null)
            (ev.parent as? ViewGroup)?.removeView(ev)
        }
        state.effectView = null
        if (state.originalWindowBgCaptured) {
            window.setBackgroundDrawable(state.originalWindowBg)
            state.originalWindowBgCaptured = false
            state.originalWindowBg = null
        }
        restoreClearedAncestors()
        detachPreDrawObserver(state)
    }

    private fun attachPreDrawObserver(state: ImeWindowBackdropState, service: InputMethodService, decor: ViewGroup) {
        if (state.observedDecor?.get() === decor && state.preDrawListener != null) return
        detachPreDrawObserver(state)
        val serviceRef = WeakReference(service)
        val decorRef = WeakReference(decor)
        val listener = ViewTreeObserver.OnPreDrawListener {
            val s = serviceRef.get() ?: return@OnPreDrawListener true
            val d = decorRef.get() ?: return@OnPreDrawListener true
            val currentState = imeBackdropStates[d] ?: return@OnPreDrawListener true
            val carrier = currentState.carrier
            if (currentState.active && carrier != null && carrier.visibility == View.VISIBLE && !currentState.panelBounds.isEmpty) {
                // DecorView's FrameLayout.onLayout resets 0-height children; restore exact bounds before every frame.
                layoutCarrierToBounds(carrier, currentState.panelBounds)
                val density = d.resources.displayMetrics.density
                val outset = (60f * density + 0.5f).toInt()
                currentState.effectView?.takeIf { it.visibility == View.VISIBLE }?.let { ev ->
                    layoutEffectView(ev, carrier, outset)
                }
                // Keep dynamically opened in-window secondary panels (more functions, keyboard switcher, etc.) transparent.
                val inputArea = d.findViewById<View>(android.R.id.inputArea)
                if (inputArea != null) {
                    clearPanelContainerBackgrounds(inputArea, currentState.panelBounds.width(), density)
                }
                if (currentState.lastViewRoot == null) {
                    reconcileImeBackdrop(s)
                }
            }
            true
        }
        decor.viewTreeObserver.addOnPreDrawListener(listener)
        state.preDrawListener = listener
        state.observedDecor = decorRef
    }

    private fun detachPreDrawObserver(state: ImeWindowBackdropState) {
        val listener = state.preDrawListener ?: return
        state.observedDecor?.get()?.viewTreeObserver?.takeIf { it.isAlive }?.removeOnPreDrawListener(listener)
        state.preDrawListener = null
        state.observedDecor = null
    }

    private fun findNormalImeRoot(view: View): View? {
        if (view.javaClass.name == "com.sohu.inputmethod.ui.frame.NormalIMERootContainer") return view
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                val found = findNormalImeRoot(view.getChildAt(i))
                if (found != null) return found
            }
        }
        return null
    }

    // -------------------------------------------------------------------------
    // 2. Performance Optimization: Disable Monitors & Telemetry
    // -------------------------------------------------------------------------

    private fun installPerformanceMonitorHooks(loader: ClassLoader) {
        runCatching {
            val scrashly = loader.loadClass("com.sogou.scrashly.a")
            scrashly.declaredMethods.filter { it.name in setOf("d", "f", "g") }.forEach { method ->
                hookDeoptimized(method).setExceptionMode(ExceptionMode.PROTECTIVE)
                    .setId("hyperchanger:sogou-ime:scrashly:${method.name}").intercept { chain ->
                        if (readSogouImeXiaomiSettings(preferences).disablePerformanceMonitors) null else chain.proceed()
                    }
            }
        }

        runCatching {
            val perfSettings = loader.loadClass("com.sogou.lib.performance.PerformanceSettingManager")
            val switchNames = setOf(
                "getFluencyBinderSwitch",
                "getFluencyCoreSwitch",
                "getFluencyFrameMetricsSwitch",
                "getFluencyFutureSwitch",
                "getFluencyHandlerSwitch",
                "getFluencyIoSwitch",
                "getFluencyMmkvSwitch",
                "getAnimatorMonitorSwitch",
            )
            perfSettings.declaredMethods.filter { it.name in switchNames && it.parameterCount == 0 }.forEach { method ->
                hookDeoptimized(method).setExceptionMode(ExceptionMode.PROTECTIVE)
                    .setId("hyperchanger:sogou-ime:perf-switch:${method.name}").intercept { chain ->
                        if (readSogouImeXiaomiSettings(preferences).disablePerformanceMonitors) {
                            java.lang.Boolean.FALSE
                        } else {
                            chain.proceed()
                        }
                    }
            }
        }

        runCatching {
            val perfMgr = loader.loadClass("com.sogou.lib.performance.PerformanceManager")
            perfMgr.declaredMethods.filter { it.name in setOf("doCollect", "addOperationStat") }.forEach { method ->
                hookDeoptimized(method).setExceptionMode(ExceptionMode.PROTECTIVE)
                    .setId("hyperchanger:sogou-ime:perf-mgr:${method.name}").intercept { chain ->
                        if (readSogouImeXiaomiSettings(preferences).disablePerformanceMonitors) null else chain.proceed()
                    }
            }
        }

        runCatching {
            val sceneOp = loader.loadClass("com.sogou.lib.performance.operation.SceneOperator")
            sceneOp.declaredMethods.filter {
                it.name in setOf("onApplicationAttachBegin", "onApplicationCreateEnd", "endScene", "sendBeaconIfNecessary")
            }.forEach { method ->
                hookDeoptimized(method).setExceptionMode(ExceptionMode.PROTECTIVE)
                    .setId("hyperchanger:sogou-ime:scene-op:${method.name}").intercept { chain ->
                        if (readSogouImeXiaomiSettings(preferences).disablePerformanceMonitors) null else chain.proceed()
                    }
            }
        }
    }

    private fun installTelemetryHooks(loader: ClassLoader) {
        runCatching {
            val slog = loader.loadClass("com.sogou.lib.slog.b")
            slog.declaredMethods.filter { it.name in setOf("h", "i") }.forEach { method ->
                hookDeoptimized(method).setExceptionMode(ExceptionMode.PROTECTIVE)
                    .setId("hyperchanger:sogou-ime:slog:${method.name}").intercept { chain ->
                        if (readSogouImeXiaomiSettings(preferences).disableTelemetryUpload) null else chain.proceed()
                    }
            }
        }

        runCatching {
            val beacon = loader.loadClass("com.sogou.inputmethod.beacon.d")
            beacon.declaredMethods.filter { it.name in setOf("h", "q", "w", "y") }.forEach { method ->
                hookDeoptimized(method).setExceptionMode(ExceptionMode.PROTECTIVE)
                    .setId("hyperchanger:sogou-ime:beacon:${method.name}").intercept { chain ->
                        if (readSogouImeXiaomiSettings(preferences).disableTelemetryUpload) null else chain.proceed()
                    }
            }
        }

        runCatching {
            val pingback = loader.loadClass("sogou.pingback.j")
            pingback.declaredMethods.filter {
                it.name in setOf("e", "i", "j", "k", "l", "m", "n", "o", "p", "r") && it.returnType == Void.TYPE
            }.forEach { method ->
                hookDeoptimized(method).setExceptionMode(ExceptionMode.PROTECTIVE)
                    .setId("hyperchanger:sogou-ime:pingback:${method.name}").intercept { chain ->
                        if (readSogouImeXiaomiSettings(preferences).disableTelemetryUpload) null else chain.proceed()
                    }
            }
        }
    }

    // -------------------------------------------------------------------------
    // 3. Remove Activity Reminders, Commercial Push & Red Dots
    // -------------------------------------------------------------------------

    private fun installActivityReminderHooks(loader: ClassLoader) {
        runCatching {
            val notifDataMgr = loader.loadClass("com.sohu.inputmethod.commercialnotification.NotificationDataManager")
            notifDataMgr.declaredMethods.firstOrNull { it.name == "c" && it.parameterCount == 0 && it.returnType == Boolean::class.javaPrimitiveType }
                ?.let { method ->
                    hookDeoptimized(method).setExceptionMode(ExceptionMode.PROTECTIVE)
                        .setId("hyperchanger:sogou-ime:commercial-notif:c").intercept { chain ->
                            if (readSogouImeXiaomiSettings(preferences).disableActivityReminders) false else chain.proceed()
                        }
                }
            notifDataMgr.declaredMethods.firstOrNull { it.name == "J" && it.parameterCount == 1 }
                ?.let { method ->
                    hookDeoptimized(method).setExceptionMode(ExceptionMode.PROTECTIVE)
                        .setId("hyperchanger:sogou-ime:commercial-notif:J").intercept { chain ->
                            if (readSogouImeXiaomiSettings(preferences).disableActivityReminders) null else chain.proceed()
                        }
                }
        }

        runCatching {
            val alarmMgr = loader.loadClass("com.sohu.inputmethod.sogou.notification.NotificationAlarmManager")
            alarmMgr.declaredMethods.filter { it.name in setOf("a", "e", "j", "m") && it.returnType == Void.TYPE }.forEach { method ->
                hookDeoptimized(method).setExceptionMode(ExceptionMode.PROTECTIVE)
                    .setId("hyperchanger:sogou-ime:notif-alarm:${method.name}").intercept { chain ->
                        if (readSogouImeXiaomiSettings(preferences).disableActivityReminders) null else chain.proceed()
                    }
            }
        }

        runCatching {
            val controller = loader.loadClass("com.sohu.inputmethod.sogou.notification.CustomNotificationController")
            controller.declaredMethods.filter { it.name in setOf("i", "k") && it.returnType == Void.TYPE }.forEach { method ->
                hookDeoptimized(method).setExceptionMode(ExceptionMode.PROTECTIVE)
                    .setId("hyperchanger:sogou-ime:custom-notif:${method.name}").intercept { chain ->
                        if (readSogouImeXiaomiSettings(preferences).disableActivityReminders) null else chain.proceed()
                    }
            }
        }

        runCatching {
            val notifDispatcher = loader.loadClass("com.sohu.inputmethod.sogou.notification.h")
            notifDispatcher.declaredMethods.filter { it.name in setOf("d", "h", "i") && it.returnType == Void.TYPE }.forEach { method ->
                hookDeoptimized(method).setExceptionMode(ExceptionMode.PROTECTIVE)
                    .setId("hyperchanger:sogou-ime:notif-dispatch:${method.name}").intercept { chain ->
                        if (readSogouImeXiaomiSettings(preferences).disableActivityReminders) null else chain.proceed()
                    }
            }
        }

        runCatching {
            val opController = loader.loadClass("com.sohu.inputmethod.sogou.candsop.CandidateOpController")
            opController.declaredMethods.firstOrNull { it.name == "onWork" }?.let { method ->
                hookDeoptimized(method).setExceptionMode(ExceptionMode.PROTECTIVE)
                    .setId("hyperchanger:sogou-ime:cands-op:onWork").intercept { chain ->
                        if (readSogouImeXiaomiSettings(preferences).disableActivityReminders) null else chain.proceed()
                    }
            }
        }

        runCatching {
            val myTabItem = loader.loadClass("com.sohu.inputmethod.sogou.home.mytab.MyTabItem")
            val redDotField = myTabItem.getDeclaredField("mItemRedDot").apply { isAccessible = true }
            myTabItem.declaredMethods.firstOrNull { it.name == "initData" }?.let { method ->
                hookDeoptimized(method).setExceptionMode(ExceptionMode.PROTECTIVE)
                    .setId("hyperchanger:sogou-ime:mytab:reddot").intercept { chain ->
                        val result = chain.proceed()
                        if (readSogouImeXiaomiSettings(preferences).disableActivityReminders) {
                            (chain.thisObject?.let { redDotField.get(it) } as? View)?.visibility = View.GONE
                        }
                        result
                    }
            }
        }
    }

    // -------------------------------------------------------------------------
    // 4. Settings UI Title Bar Progressive Blur (adapted from SettingsTitleBarBlurHooks)
    // -------------------------------------------------------------------------

    private fun installSettingsTitleBarBlurHooks(loader: ClassLoader) {
        val setMode = setMiBgBlurMode ?: return
        val setViewMode = setMiViewBlurMode ?: return
        val setType = setMiBgBlurType ?: return
        val setGradient = setGradientBlurParams ?: return

        val barType = loader.loadClass(MIUIX_ACTION_BAR_CONTAINER)
        val isSplit = barType.getDeclaredField("mIsSplit").apply { isAccessible = true }
        val maskAlpha = barType.getDeclaredField("mMaskAlpha").apply { isAccessible = true }
        val overlayMode = runCatching { barType.getDeclaredField("mOverlayMode").apply { isAccessible = true } }.getOrNull()
        val getPrimary = barType.getMethod("getPrimaryBackground")
        val setPrimary = barType.getMethod("setPrimaryBackground", Drawable::class.java)
        val draw = barType.getDeclaredMethod("onDraw", Canvas::class.java).apply { isAccessible = true }
        val inflate = barType.getDeclaredMethod("onFinishInflate").apply { isAccessible = true }
        val layout = barType.getDeclaredMethod(
            "onLayout",
            Boolean::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
        ).apply { isAccessible = true }
        val drawOverlayMask = runCatching {
            barType.getDeclaredMethod("drawOverlayMask", Canvas::class.java).apply { isAccessible = true }
        }.getOrNull()

        hookDeoptimized(inflate).setExceptionMode(ExceptionMode.PROTECTIVE)
            .setId("hyperchanger:sogou-titlebar:inflate").intercept { chain ->
                val result = chain.proceed()
                (chain.thisObject as? ViewGroup)?.let { bar ->
                    if (!isSplit.getBoolean(bar)) ensureTitleBarBlur(bar)
                }
                result
            }

        hookDeoptimized(layout).setExceptionMode(ExceptionMode.PROTECTIVE)
            .setId("hyperchanger:sogou-titlebar:layout").intercept { chain ->
                val result = chain.proceed()
                (chain.thisObject as? ViewGroup)?.let { bar ->
                    if (!isSplit.getBoolean(bar)) {
                        ensureTitleBarBlur(bar)
                        titleBarOwned[bar]?.blur?.layout(0, 0, bar.width, gradientHeight(bar))
                        bar.setWillNotDraw(false)
                    }
                }
                result
            }

        if (drawOverlayMask != null) {
            hookDeoptimized(drawOverlayMask).setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("hyperchanger:sogou-titlebar:mask").intercept { chain ->
                    val state = (chain.thisObject as? ViewGroup)?.let { titleBarOwned[it] }
                    if (state?.cleared == true && !state.failed) null else chain.proceed()
                }
        }

        hookDeoptimized(draw).setExceptionMode(ExceptionMode.PROTECTIVE)
            .setId("hyperchanger:sogou-titlebar:draw").intercept { chain ->
                val bar = chain.thisObject as? ViewGroup
                if (bar != null && !isSplit.getBoolean(bar)) {
                    ensureTitleBarBlur(bar)
                    val state = titleBarOwned[bar]
                    if (state != null) {
                        try {
                            updateTitleBarBlur(
                                bar, state, maskAlpha, overlayMode, getPrimary, setPrimary,
                                setMode, setViewMode, setType, setGradient,
                            )
                        } catch (error: Throwable) {
                            state.failed = true
                            restoreTitleBarBlur(bar, state, getPrimary, setPrimary, setMode, setViewMode, setType)
                            HookModuleLogger.log(module, Log.WARN, TAG, "Keeping native Sogou settings title bar", error)
                        }
                    }
                }
                chain.proceed()
            }
    }

    private fun ensureTitleBarBlur(bar: ViewGroup) {
        if (titleBarOwned.containsKey(bar)) return
        val child = View(bar.context).apply {
            isClickable = false
            isFocusable = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            visibility = View.INVISIBLE
        }
        bar.addView(child, 0, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        titleBarOwned[bar] = TitleBarState(child)
    }

    private fun updateTitleBarBlur(
        bar: ViewGroup,
        state: TitleBarState,
        maskAlpha: Field,
        overlayMode: Field?,
        getPrimary: Method,
        setPrimary: Method,
        setMode: Method,
        setViewMode: Method,
        setType: Method,
        setGradient: Method,
    ) {
        if (state.failed) return
        if (!readSogouImeXiaomiSettings(preferences).settingsTitleBarBlur) {
            restoreTitleBarBlur(bar, state, getPrimary, setPrimary, setMode, setViewMode, setType)
            return
        }
        if (state.originalClipChildren == null) state.originalClipChildren = bar.clipChildren
        bar.clipChildren = false
        if (!state.cleared) {
            state.originalPrimary = getPrimary.invoke(bar) as? Drawable
            state.originalViewBg = bar.background
            state.cleared = true
        }
        if (getPrimary.invoke(bar) != null) {
            setPrimary.invoke(bar, null)
            bar.setWillNotDraw(false)
        }
        if (bar.background != null) {
            bar.background = null
            bar.setWillNotDraw(false)
        }
        val radius = min(10f * bar.resources.displayMetrics.density, bar.height * 0.5f)
        val height = gradientHeight(bar)
        val isOverlay = runCatching { overlayMode?.getBoolean(bar) ?: true }.getOrDefault(true)
        val alpha = if (isOverlay) maskAlpha.getFloat(bar).coerceIn(0f, 1f) else 1f
        if (radius <= 0f || bar.height <= 0) {
            hideTitleBarBlur(state, setMode, setViewMode, setType)
            return
        }
        if (alpha <= 0f) {
            if (state.lastAlpha != 0f) {
                state.blur.alpha = 0f
                state.lastAlpha = 0f
            }
            return
        }
        if (state.lastRadius != radius || state.lastHeight != height) {
            setMode.invoke(state.blur, 1)
            setViewMode.invoke(state.blur, 1)
            setType.invoke(state.blur, 2)
            setGradient.invoke(state.blur, floatArrayOf(0f, 0f, radius, 0f, height.toFloat(), 0f), 1)
            state.lastRadius = radius
            state.lastHeight = height
        }
        if (state.lastAlpha != alpha) {
            state.blur.alpha = alpha
            state.lastAlpha = alpha
        }
        state.blur.visibility = View.VISIBLE
    }

    private fun restoreTitleBarBlur(
        bar: ViewGroup,
        state: TitleBarState,
        getPrimary: Method,
        setPrimary: Method,
        setMode: Method,
        setViewMode: Method,
        setType: Method,
    ) {
        if (state.cleared) {
            if (getPrimary.invoke(bar) == null) setPrimary.invoke(bar, state.originalPrimary)
            if (bar.background == null && state.originalViewBg != null) bar.background = state.originalViewBg
            state.cleared = false
            state.originalPrimary = null
            state.originalViewBg = null
        }
        hideTitleBarBlur(state, setMode, setViewMode, setType)
        state.originalClipChildren?.let {
            bar.clipChildren = it
            state.originalClipChildren = null
        }
    }

    private fun hideTitleBarBlur(
        state: TitleBarState,
        setMode: Method,
        setViewMode: Method,
        setType: Method,
    ) {
        state.blur.visibility = View.INVISIBLE
        if (state.lastRadius >= 0f || state.failed) {
            runCatching { setType.invoke(state.blur, 0) }
            runCatching { setViewMode.invoke(state.blur, 0) }
            runCatching { setMode.invoke(state.blur, 0) }
        }
        state.lastRadius = -1f
        state.lastHeight = -1
        state.lastAlpha = 0f
    }

    private fun gradientHeight(bar: ViewGroup): Int = (bar.height * 1.14f).roundToInt()

    private fun findMethodInHierarchy(start: Class<*>, name: String, vararg paramTypes: Class<*>): Method? {
        var current: Class<*>? = start
        while (current != null && current != Any::class.java) {
            try {
                return current.getDeclaredMethod(name, *paramTypes).apply { isAccessible = true }
            } catch (_: NoSuchMethodException) {
                current = current.superclass
            }
        }
        return null
    }

    private companion object {
        const val TAG = "SogouImeXiaomiHooks"
        const val MIUIX_ACTION_BAR_CONTAINER = "miuix.appcompat.internal.app.widget.ActionBarContainer"

        const val KEYBOARD_RIM_SHADOW_AGSL = """
uniform shader uInputContent;
uniform float2 uResolution;
uniform float4 uRadii;
uniform float uStrokeWidth;
uniform float uStrokeAlphaTop;
uniform float uStrokeAlphaBottom;
uniform float uOutset;
uniform float3 uShadowColor;
uniform float uShadowAlpha;
uniform float uShadowRadius;

float sdRoundedBox(float2 p, float2 b, float4 r) {
    r.xy = (p.x > 0.0) ? r.xy : r.zw;
    r.x  = (p.y > 0.0) ? r.y  : r.x;
    float2 q = abs(p) - b + r.x;
    return min(max(q.x, q.y), 0.0) + length(max(q, 0.0)) - r.x;
}

half4 main(float2 fragCoord) {
    float2 center = uResolution * 0.5;
    float2 panelHalf = center - float2(uOutset);
    float2 p = fragCoord - center;
    float dist = sdRoundedBox(p, panelHalf, uRadii);
    float innerDist = -dist;
    if (innerDist > uStrokeWidth && dist < -1.0) {
        return half4(0.0);
    }
    float panelHeight = max(uResolution.y - 2.0 * uOutset, 1.0);
    float vt = clamp((fragCoord.y - uOutset) / panelHeight, 0.0, 1.0);
    float strokeAlpha = mix(uStrokeAlphaTop, uStrokeAlphaBottom, vt);
    float stroke = (uStrokeWidth > 0.0)
        ? (1.0 - smoothstep(max(uStrokeWidth - 1.0, 0.0), uStrokeWidth, innerDist))
        : 0.0;
    float edgeCoverage = 1.0 - smoothstep(0.0, 1.0, dist);
    float strokeA = strokeAlpha * stroke * edgeCoverage;
    float outsideMask = smoothstep(-1.0, 0.0, dist);
    float falloff = (uShadowRadius > 0.0) ? (1.0 - clamp(dist / uShadowRadius, 0.0, 1.0)) : 0.0;
    float shadowA = uShadowAlpha * falloff * outsideMask;
    float3 rgb = float3(1.0) * strokeA + uShadowColor * shadowA;
    float a = clamp(strokeA + shadowA, 0.0, 1.0);
    return half4(half(rgb.r), half(rgb.g), half(rgb.b), half(a));
}
"""
    }
}
