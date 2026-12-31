// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 btm_m
package btm.m.os4.systemuihook

import android.content.Context
import android.content.SharedPreferences
import android.content.res.Configuration
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.widget.FrameLayout
import btm.m.os4.systemuihook.ModuleLog as Log
import io.github.libxposed.api.XposedInterface.ExceptionMode
import io.github.libxposed.api.XposedModule
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.util.Collections
import java.util.WeakHashMap
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Shifts Super Island horizontally to the left (and optionally adjusts X/Y offsets)
 * when the device is in landscape orientation, with independent toggles and offsets
 * for collapsed and expanded states.
 *
 * Automatically glides back to the system's original position with MIUI's native
 * Folme spring ease whenever Control Center or Notification Shade is pulled down /
 * expanded, and glides smoothly back to the left once closed.
 */
internal class LandscapeIslandShiftHook(
    private val module: XposedModule,
    private val logTag: String,
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val installedPluginWindows = mutableSetOf<Class<*>>()
    private val clockViews = Collections.newSetFromMap(WeakHashMap<View, Boolean>())
    private var clockHookInstalled = false
    private var clockRefreshPending = false
    private var onClockChanged: (() -> Unit)? = null
    private var prefListener: SharedPreferences.OnSharedPreferenceChangeListener? = null
    @Volatile private var config = LandscapeIslandShiftSettings()

    fun installClock(loader: ClassLoader) {
        if (clockHookInstalled) return
        runCatching {
            val statusBar = Class.forName(
                "com.android.systemui.statusbar.phone.MiuiPhoneStatusBarView",
                false,
                loader,
            )
            val method = statusBar.getDeclaredMethod("onAttachedToWindow")
            module.hook(method)
                .setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("island:landscape-shift:status-bar-clock")
                .intercept { chain ->
                    val result = chain.proceed()
                    val bar = chain.thisObject as? View ?: return@intercept result
                    val clockId = bar.resources.getIdentifier("clock", "id", "com.android.systemui")
                    if (clockId != 0) {
                        val clock = bar.findViewById<View>(clockId)
                        if (clock != null) registerClockView(clock)
                    }
                    result
                }
            clockHookInstalled = true
        }.onFailure { error ->
            HookModuleLogger.log(
                module,
                Log.WARN,
                logTag,
                "Could not bind status bar clock for landscape island shift",
                error,
            )
        }
    }

    private fun registerClockView(clock: View) {
        synchronized(clockViews) {
            if (!clockViews.add(clock)) return
        }
        val layoutListener = View.OnLayoutChangeListener { _, l, _, r, _, ol, _, or, _ ->
            if (l == ol && r == or) return@OnLayoutChangeListener
            val s = config
            if (!s.collapsedEnabled || !s.collapsedAnchorClock) return@OnLayoutChangeListener
            if (clock.resources?.configuration?.orientation != Configuration.ORIENTATION_LANDSCAPE) return@OnLayoutChangeListener
            scheduleClockRefresh()
        }
        clock.addOnLayoutChangeListener(layoutListener)
        clock.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {
                if (config.collapsedEnabled && config.collapsedAnchorClock) scheduleClockRefresh()
            }

            override fun onViewDetachedFromWindow(v: View) {
                v.removeOnLayoutChangeListener(layoutListener)
                v.removeOnAttachStateChangeListener(this)
                synchronized(clockViews) { clockViews.remove(v) }
            }
        })
    }

    private fun scheduleClockRefresh() {
        if (clockRefreshPending) return
        clockRefreshPending = true
        mainHandler.postDelayed({
            clockRefreshPending = false
            onClockChanged?.invoke()
        }, 48L)
    }

    private fun resolveLiveClockRightInWindow(anchorView: View, screenW: Int): Int? {
        val targetDisplayId = anchorView.display?.displayId
        val activeClock = synchronized(clockViews) {
            clockViews.firstOrNull { clock ->
                clock.isAttachedToWindow &&
                    clock.isShown &&
                    clock.alpha > 0.05f &&
                    clock.width > 0 &&
                    (targetDisplayId == null || clock.display?.displayId == targetDisplayId)
            }
        } ?: return null
        val clockLoc = IntArray(2).also(activeClock::getLocationOnScreen)
        val anchorLoc = IntArray(2).also(anchorView::getLocationOnScreen)
        val rightEdge = clockLoc[0] - anchorLoc[0] + activeClock.width
        return rightEdge.takeIf { it > 0 && it < (screenW * 0.6f).roundToInt() }
    }

    fun install(loader: ClassLoader, preferences: SharedPreferences): Unit = synchronized(installedPluginWindows) {
        config = readLandscapeIslandShiftSettings(preferences)
        val windowClass = runCatching {
            Class.forName("$ISLAND.window.DynamicIslandWindowView", false, loader)
        }.getOrNull() ?: return
        if (windowClass in installedPluginWindows) return
        installedPluginWindows.add(windowClass)
        // Defer plugin reflection & hook registration off BaseDexClassLoader.findClass.
        mainHandler.post {
            val startMs = SystemClock.uptimeMillis()
            runCatching {
                PluginHooks(loader, windowClass, preferences).install()
                val elapsedMs = SystemClock.uptimeMillis() - startMs
                HookModuleLogger.log(
                    module,
                    Log.INFO,
                    logTag,
                    "Installed landscape island shift hook in ${elapsedMs}ms",
                )
            }.onFailure { error ->
                synchronized(installedPluginWindows) { installedPluginWindows.remove(windowClass) }
                HookModuleLogger.log(
                    module,
                    Log.WARN,
                    logTag,
                    "Could not install landscape island shift hook",
                    error,
                )
            }
        }
    }

    private inner class PluginHooks(
        private val loader: ClassLoader,
        private val windowClass: Class<*>,
        private val preferences: SharedPreferences,
    ) {
        private val activeWindows = Collections.newSetFromMap(WeakHashMap<FrameLayout, Boolean>())
        private val avoidingPanelByWindow = WeakHashMap<FrameLayout, Boolean>()
        private val shiftedBigViews = WeakHashMap<View, Boolean>()
        private val returningBigTargetTx = WeakHashMap<View, Float>()
        private val shiftedMiniBars = WeakHashMap<View, Boolean>()
        private val shiftedFakeExpanded = WeakHashMap<View, Boolean>()
        private val reportedFailures = Collections.synchronizedSet(mutableSetOf<String>())

        private fun loadNoInit(name: String): Class<*> = Class.forName(name, false, loader)

        private val baseContentClass by lazy { loadNoInit("$ISLAND.window.content.DynamicIslandBaseContentView") }
        private val contentClass by lazy { loadNoInit("$ISLAND.window.content.DynamicIslandContentView") }
        private val windowControllerClass by lazy { loadNoInit("$ISLAND.window.DynamicIslandWindowViewController") }
        private val windowStateClass by lazy { loadNoInit("$ISLAND.window.DynamicIslandWindowState") }
        private val coordCalcClass by lazy { loadNoInit("$ISLAND.anim.ui.animator.IslandCoordinateCalculator") }
        private val stateFactoryClass by lazy { loadNoInit("$ISLAND.anim.ui.animator.IslandAnimStateFactory") }
        private val propertyUpdaterClass by lazy { loadNoInit("$ISLAND.anim.ui.animator.IslandPropertyUpdater") }
        private val animDelegateClass by lazy { loadNoInit("$ISLAND.anim.DynamicIslandAnimationDelegate") }
        private val animPropsClass by lazy { loadNoInit("$ISLAND.anim.model.IslandAnimProperties") }
        private val fakeViewAnimatorClass by lazy { loadNoInit("$ISLAND.anim.ui.animator.FakeViewAnimator") }
        private val utilsClass by lazy { loadNoInit("$ISLAND.DynamicIslandUtils") }
        private val flipUtilsClass by lazy { runCatching { loadNoInit("miui.systemui.util.FlipUtils") }.getOrNull() }
        private val animConfigClass by lazy { runCatching { loadNoInit("miuix.animation.base.AnimConfig") }.getOrNull() }
        private val easeStyleClass by lazy {
            runCatching { loadNoInit("miuix.animation.utils.EaseManager\$EaseStyle") }.getOrNull()
        }
        private val stateBigClass by lazy { loadNoInit("$ISLAND.event.DynamicIslandState\$BigIsland") }
        private val stateSmallClass by lazy { loadNoInit("$ISLAND.event.DynamicIslandState\$SmallIsland") }
        private val stateExpandedClass by lazy { loadNoInit("$ISLAND.event.DynamicIslandState\$Expanded") }

        private val utilsInstance by lazy { utilsClass.getField("INSTANCE").get(null) }
        private val getScreenWidthOldMethod by lazy {
            utilsClass.getDeclaredMethod("getScreenWidthOld", Context::class.java).apply { isAccessible = true }
        }
        private val isFlipTinyMethod by lazy {
            runCatching { flipUtilsClass?.getDeclaredMethod("isFlipTiny")?.apply { isAccessible = true } }.getOrNull()
        }

        // DynamicIslandWindowView fields / methods
        private val windowOnAttached by lazy { windowClass.getDeclaredMethod("onAttachedToWindow") }
        private val windowOnConfigChanged by lazy {
            runCatching {
                windowClass.getDeclaredMethod("onConfigChanged", Configuration::class.java)
            }.getOrNull()
        }
        private val windowContentViewListField by lazy { findField(windowClass, "contentViewList") }
        private val windowEventCoordinatorField by lazy { findField(windowClass, "eventCoordinator") }
        private val windowGetController by lazy {
            runCatching {
                windowClass.getDeclaredMethod("getWindowViewController").apply { isAccessible = true }
            }.getOrNull()
        }

        // DynamicIslandWindowViewController / DynamicIslandWindowState panel hooks & getters
        private val ctrlGetView by lazy {
            runCatching { windowControllerClass.getMethod("getView").apply { isAccessible = true } }.getOrNull()
        }
        private val ctrlGetWindowState by lazy {
            runCatching {
                windowControllerClass.getDeclaredMethod("getWindowState").apply { isAccessible = true }
            }.getOrNull()
        }
        private val ctrlControlCenterExpanded by lazy {
            runCatching {
                windowControllerClass.getDeclaredMethod("controlCenterExpanded", Boolean::class.javaPrimitiveType)
            }.getOrNull()
        }
        private val ctrlControlCenterExpandHeightChanged by lazy {
            windowControllerClass.declaredMethods.firstOrNull {
                it.name == "controlCenterPanelExpandHeightChanged" && it.parameterCount == 1
            }
        }
        private val ctrlNotificationAppearance by lazy {
            runCatching {
                windowControllerClass.getDeclaredMethod("notificationAppearance", Boolean::class.javaPrimitiveType)
            }.getOrNull()
        }
        private val ctrlNotificationExpandHeightChanged by lazy {
            runCatching {
                windowControllerClass.getDeclaredMethod(
                    "notificationPanelExpandHeightChanged",
                    Float::class.javaPrimitiveType,
                    Float::class.javaPrimitiveType,
                )
            }.getOrNull()
        }
        private val wsGetControlCenterExpanded by lazy {
            runCatching { windowStateClass.getDeclaredMethod("getControlCenterExpanded").apply { isAccessible = true } }.getOrNull()
        }
        private val wsGetControlCenterSwipe by lazy {
            runCatching {
                windowStateClass.getDeclaredMethod("getControlCenterPanelSwipeToAppearance").apply { isAccessible = true }
            }.getOrNull()
        }
        private val wsGetNotificationAppearance by lazy {
            runCatching { windowStateClass.getDeclaredMethod("getNotificationAppearance").apply { isAccessible = true } }.getOrNull()
        }
        private val wsGetNotificationSwipe by lazy {
            runCatching {
                windowStateClass.getDeclaredMethod("getNotificationPanelSwipeToAppearance").apply { isAccessible = true }
            }.getOrNull()
        }

        // DynamicIslandBaseContentView methods / fields
        private val getCurrentBigIslandX by lazy {
            baseContentClass.getDeclaredMethod("getCurrentBigIslandX", java.lang.Boolean::class.java)
        }
        private val getCurrentBigIslandWidth by lazy {
            baseContentClass.getDeclaredMethod("getCurrentBigIslandWidth", java.lang.Boolean::class.java)
                .apply { isAccessible = true }
        }
        private val getBigIslandPosition by lazy {
            contentClass.getDeclaredMethod("getBigIslandPosition")
        }
        private val getExpandedViewMarginHorizontal by lazy {
            baseContentClass.getDeclaredMethod("getExpandedViewMarginHorizontal")
        }
        private val getExpandedViewWidth by lazy {
            baseContentClass.getDeclaredMethod("getExpandedViewWidth").apply { isAccessible = true }
        }
        private val calculateBigIslandY by lazy {
            baseContentClass.getDeclaredMethod("calculateBigIslandY")
        }
        private val getIslandViewMarginTop by lazy {
            baseContentClass.getDeclaredMethod("getIslandViewMarginTop").apply { isAccessible = true }
        }
        private val setIslandViewMarginTop by lazy {
            baseContentClass.getDeclaredMethod("setIslandViewMarginTop", Int::class.javaPrimitiveType)
                .apply { isAccessible = true }
        }
        private val getExpandedViewY by lazy {
            baseContentClass.getDeclaredMethod("getExpandedViewY").apply { isAccessible = true }
        }
        private val setExpandedViewY by lazy {
            baseContentClass.getDeclaredMethod("setExpandedViewY", Int::class.javaPrimitiveType)
                .apply { isAccessible = true }
        }
        private val getIslandWindowHeight by lazy {
            baseContentClass.getDeclaredMethod("getIslandWindowHeight").apply { isAccessible = true }
        }
        private val setIslandWindowHeight by lazy {
            baseContentClass.getDeclaredMethod("setIslandWindowHeight", Int::class.javaPrimitiveType)
                .apply { isAccessible = true }
        }
        private val updateMarginTopNoArg by lazy {
            baseContentClass.getDeclaredMethod("updateMarginTop").apply { isAccessible = true }
        }
        private val cancelTransXAnimMethod by lazy {
            runCatching {
                baseContentClass.getDeclaredMethod("cancelTransXAnim", Float::class.javaPrimitiveType)
                    .apply { isAccessible = true }
            }.getOrNull()
        }
        private val getBigIslandView by lazy {
            baseContentClass.getDeclaredMethod("getBigIslandView").apply { isAccessible = true }
        }
        private val getExpandedView by lazy {
            baseContentClass.getDeclaredMethod("getExpandedView").apply { isAccessible = true }
        }
        private val getMiniBar by lazy {
            baseContentClass.getDeclaredMethod("getMiniBar").apply { isAccessible = true }
        }
        private val getFakeView by lazy {
            baseContentClass.getDeclaredMethod("getFakeView").apply { isAccessible = true }
        }
        private val getFakeExpandedView by lazy {
            baseContentClass.getDeclaredMethod("getFakeExpandedView").apply { isAccessible = true }
        }
        private val getState by lazy {
            baseContentClass.getDeclaredMethod("getState").apply { isAccessible = true }
        }
        private val getWindowStateOnContent by lazy {
            runCatching {
                baseContentClass.getDeclaredMethod("getWindowState").apply { isAccessible = true }
            }.getOrNull()
        }
        private val getAnimatorDelegate by lazy {
            baseContentClass.getDeclaredMethod("getAnimatorDelegate").apply { isAccessible = true }
        }
        private val getEventCoordinator by lazy {
            baseContentClass.getDeclaredMethod("getDynamicIslandEventCoordinator").apply { isAccessible = true }
        }
        private val doBigIslandAnimMethod by lazy {
            baseContentClass.declaredMethods.firstOrNull { m ->
                m.name == "doBigIslandAnim" &&
                    m.parameterCount >= 9 &&
                    m.parameterTypes[2] == Int::class.javaPrimitiveType &&
                    m.parameterTypes[3] == Float::class.javaPrimitiveType
            }?.apply { isAccessible = true }
        }

        // DynamicIslandAnimationDelegate fields / methods for smooth Folme transitions
        private val delegateBigTransXField by lazy { findField(animDelegateClass, "bigIslandTransX") }
        private val delegateExpandedTransXField by lazy { findField(animDelegateClass, "expandedTransX") }
        private val delegateChangeEaseField by lazy { findField(animDelegateClass, "CHANGE_EASE") }
        private val delegateShowEaseField by lazy { findField(animDelegateClass, "SHOW_EASE") }
        private val delegateGetBigAnimState by lazy {
            runCatching {
                animDelegateClass.getDeclaredMethod("getBigIslandAnimState").apply { isAccessible = true }
            }.getOrNull()
        }
        private val delegateGetSmallAnimState by lazy {
            runCatching {
                animDelegateClass.getDeclaredMethod("getSmallIslandAnimState").apply { isAccessible = true }
            }.getOrNull()
        }
        private val delegateGetExpandedAnimState by lazy {
            runCatching {
                animDelegateClass.getDeclaredMethod("getExpandedAnimState").apply { isAccessible = true }
            }.getOrNull()
        }
        private val delegateGetExecutor by lazy {
            animDelegateClass.declaredMethods.firstOrNull {
                it.name.startsWith("getTransitionExecutor") && it.parameterCount == 0
            }?.apply { isAccessible = true }
        }
        private val animConfigSetEase by lazy {
            val cfg = animConfigClass ?: return@lazy null
            val ease = easeStyleClass ?: return@lazy null
            runCatching { cfg.getMethod("setEase", ease).apply { isAccessible = true } }.getOrNull()
        }

        // IslandCoordinateCalculator
        private val coordViewField by lazy { findField(coordCalcClass, "view") }
        private val coordGetCutoutStart by lazy { coordCalcClass.getDeclaredMethod("getCutoutStart") }
        private val coordGetExpandedShouldTransX by lazy {
            coordCalcClass.getDeclaredMethod("getExpandedShouldTransX")
        }

        // IslandAnimStateFactory
        private val factoryViewField by lazy { findField(stateFactoryClass, "view") }
        private val createBigProps by lazy { stateFactoryClass.getDeclaredMethod("createBigIslandProperties") }
        private val createExpandedProps by lazy { stateFactoryClass.getDeclaredMethod("createExpandedProperties") }
        private val createCutoutProps by lazy { stateFactoryClass.getDeclaredMethod("createCutoutProperties") }

        // IslandAnimProperties fields
        private val propsClipStartField by lazy { findField(animPropsClass, "containerClipStart") }
        private val propsClipEndField by lazy { findField(animPropsClass, "containerClipEnd") }
        private val propsBigTransXField by lazy { findField(animPropsClass, "bigIslandTransX") }
        private val propsExpandedTransXField by lazy { findField(animPropsClass, "expandedTransX") }
        private val propsSmallTransXField by lazy { findField(animPropsClass, "smallIslandTransX") }

        // IslandPropertyUpdater
        private val updaterViewField by lazy { findField(propertyUpdaterClass, "view") }
        private val updaterUpdateBig by lazy {
            propertyUpdaterClass.getDeclaredMethod("updateBigIsland", animPropsClass)
        }
        private val updaterUpdateExpanded by lazy {
            propertyUpdaterClass.getDeclaredMethod("updateExpanded", animPropsClass)
        }

        // FakeViewAnimator
        private val fakeViewToExpandedMethod by lazy {
            runCatching {
                fakeViewAnimatorClass.getDeclaredMethod(
                    "fakeViewToExpanded",
                    contentClass,
                    Boolean::class.javaPrimitiveType,
                )
            }.getOrNull()
        }

        private fun hook(method: Method) =
            module.hook(method)
                .setId("island:landscape-shift:${method.declaringClass.simpleName}:${method.name}")
                .setExceptionMode(ExceptionMode.PROTECTIVE)

        fun install() {
            installWindowHooks()
            installPanelAvoidanceHooks()
            installCoordinateHooks()
            installAnimationHooks()

            onClockChanged = { resyncAllWindows(animate = true) }

            val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
                if (isLandscapeIslandShiftPreferenceKey(key)) {
                    config = readLandscapeIslandShiftSettings(preferences)
                    mainHandler.post { resyncAllWindows(animate = true) }
                }
            }
            prefListener = listener
            preferences.registerOnSharedPreferenceChangeListener(listener)
        }

        private fun installWindowHooks() {
            hook(windowOnAttached).intercept { chain ->
                val result = chain.proceed()
                (chain.thisObject as? FrameLayout)?.let { root ->
                    synchronized(activeWindows) { activeWindows.add(root) }
                }
                result
            }
            windowOnConfigChanged?.let { method ->
                hook(method).intercept { chain ->
                    val result = chain.proceed()
                    val root = chain.thisObject as? FrameLayout
                    if (root != null) {
                        synchronized(activeWindows) { activeWindows.add(root) }
                        root.post { resyncWindow(root, animate = false) }
                    }
                    result
                }
            }
        }

        private fun installPanelAvoidanceHooks() {
            val panelMethods = listOfNotNull(
                ctrlControlCenterExpanded,
                ctrlControlCenterExpandHeightChanged,
                ctrlNotificationAppearance,
                ctrlNotificationExpandHeightChanged,
            )
            for (method in panelMethods) {
                hook(method).intercept { chain ->
                    val result = chain.proceed()
                    val controller = chain.thisObject
                    if (controller != null) {
                        onPanelStateUpdated(controller)
                    }
                    result
                }
            }
        }

        private fun onPanelStateUpdated(controller: Any) {
            if (!config.anyEnabled) return
            val root = runCatching { ctrlGetView?.invoke(controller) as? FrameLayout }.getOrNull() ?: return
            synchronized(activeWindows) { activeWindows.add(root) }
            val windowState = runCatching { ctrlGetWindowState?.invoke(controller) }.getOrNull() ?: return
            val nowAvoiding = readPanelAvoidingFromWindowState(windowState)
            val prevAvoiding = avoidingPanelByWindow[root] ?: false
            if (nowAvoiding == prevAvoiding) return
            avoidingPanelByWindow[root] = nowAvoiding
            if (!isLandscape(root)) return
            val action = Runnable {
                if (root.isAttachedToWindow) {
                    resyncWindow(root, animate = true)
                }
            }
            if (Looper.myLooper() == Looper.getMainLooper()) {
                action.run()
            } else {
                mainHandler.post(action)
            }
        }

        private fun readPanelAvoidingFromWindowState(windowState: Any): Boolean =
            isStateFlowTrue(windowState, wsGetControlCenterExpanded) ||
                isStateFlowTrue(windowState, wsGetControlCenterSwipe) ||
                isStateFlowTrue(windowState, wsGetNotificationAppearance) ||
                isStateFlowTrue(windowState, wsGetNotificationSwipe)

        private fun isStateFlowTrue(owner: Any, getter: Method?): Boolean {
            val flow = runCatching { getter?.invoke(owner) }.getOrNull() ?: return false
            return runCatching { flow.javaClass.getMethod("getValue").invoke(flow) == true }
                .getOrDefault(false)
        }

        private fun isAvoidingPanel(view: View): Boolean {
            val ws = runCatching { getWindowStateOnContent?.invoke(view) }.getOrNull()
                ?: (rootWindowOf(view) as? FrameLayout)?.let { r ->
                    runCatching {
                        windowGetController?.invoke(r)?.let { ctrlGetWindowState?.invoke(it) }
                    }.getOrNull()
                }
            if (ws != null) {
                return readPanelAvoidingFromWindowState(ws)
            }
            val root = rootWindowOf(view) as? FrameLayout
            return root != null && (avoidingPanelByWindow[root] == true)
        }

        private fun installCoordinateHooks() {
            hook(getCurrentBigIslandX).intercept { chain ->
                val view = chain.thisObject as? View
                if (view != null && isCollapsedShiftActive(view)) {
                    val arg = chain.getArg(0) as? Boolean
                    val width = readBigWidth(view, arg)
                    if (width > 0) {
                        return@intercept computeCollapsedTargetX(view, width)
                    }
                }
                chain.proceed()
            }

            hook(getBigIslandPosition).intercept { chain ->
                val rect = chain.proceed() as? Rect ?: return@intercept null
                val view = chain.thisObject as? View ?: return@intercept rect
                if (isCollapsedShiftActive(view) && rect.width() > 0) {
                    val targetX = computeCollapsedTargetX(view, rect.width())
                    rect.offsetTo(targetX, rect.top)
                }
                rect
            }

            doBigIslandAnimMethod?.let { method ->
                hook(method).intercept { chain ->
                    val view = chain.thisObject as? View
                    if (view != null && isCollapsedShiftActive(view)) {
                        val width = (chain.getArg(2) as? Int) ?: 0
                        if (width > 0) {
                            val args = chain.args.toTypedArray()
                            args[3] = computeCollapsedBigTx(view, width)
                            return@intercept chain.proceed(args)
                        }
                    }
                    chain.proceed()
                }
            }

            hook(getExpandedViewMarginHorizontal).intercept { chain ->
                val view = chain.thisObject as? View
                if (view != null && isExpandedShiftActive(view)) {
                    val width = readExpandedWidth(view)
                    if (width > 0) {
                        return@intercept computeExpandedTargetX(view, width)
                    }
                }
                chain.proceed()
            }

            hook(calculateBigIslandY).intercept { chain ->
                val result = chain.proceed()
                val view = chain.thisObject as? View ?: return@intercept result
                applyVerticalOffsets(view)
                result
            }

            hook(coordGetCutoutStart).intercept { chain ->
                val original = chain.proceed() as? Float ?: return@intercept 0f
                val calc = chain.thisObject ?: return@intercept original
                val view = coordViewField?.get(calc) as? View ?: return@intercept original
                if (!isCollapsedShiftActive(view)) return@intercept original
                val bigW = readBigWidth(view, null)
                if (bigW <= 0) return@intercept original
                original + computeCollapsedBigTx(view, bigW)
            }

            hook(coordGetExpandedShouldTransX).intercept { chain ->
                val original = chain.proceed() as? Float ?: return@intercept 0f
                val calc = chain.thisObject ?: return@intercept original
                val view = coordViewField?.get(calc) as? View ?: return@intercept original
                if (!isCollapsedShiftActive(view)) return@intercept original
                val bigW = readBigWidth(view, null)
                if (bigW <= 0) return@intercept original
                computeCollapsedBigTx(view, bigW)
            }
        }

        private fun installAnimationHooks() {
            hook(createBigProps).intercept { chain ->
                val props = chain.proceed() ?: return@intercept null
                val factory = chain.thisObject ?: return@intercept props
                val view = factoryViewField?.get(factory) as? View ?: return@intercept props
                if (isCollapsedShiftActive(view)) {
                    val bigW = readBigWidth(view, null)
                    if (bigW > 0) {
                        val tx = computeCollapsedBigTx(view, bigW)
                        propsBigTransXField?.setFloat(props, tx)
                        propsExpandedTransXField?.setFloat(props, tx)
                    }
                } else {
                    val bigView = runCatching { getBigIslandView.invoke(view) as? View }.getOrNull()
                    if (bigView != null && shiftedBigViews.containsKey(bigView)) {
                        // Compute exact stock centered translationX (handles both single big island = 0
                        // and big+small island centered offset) so the return glide lands seamlessly.
                        val clipStart = propsClipStartField?.getFloat(props) ?: 0f
                        val clipEnd = propsClipEndField?.getFloat(props) ?: 0f
                        val clipW = clipEnd - clipStart
                        val targetTx = if (clipW > 0f) {
                            clipStart - (screenWidth(view) - clipW) / 2.0f
                        } else {
                            0f
                        }
                        returningBigTargetTx[bigView] = targetTx
                        propsBigTransXField?.setFloat(props, targetTx)
                    }
                }
                props
            }

            hook(createCutoutProps).intercept { chain ->
                val props = chain.proceed() ?: return@intercept null
                val factory = chain.thisObject ?: return@intercept props
                val view = factoryViewField?.get(factory) as? View ?: return@intercept props
                if (isCollapsedShiftActive(view)) {
                    val bigW = readBigWidth(view, null)
                    if (bigW > 0) {
                        val tx = computeCollapsedBigTx(view, bigW)
                        propsBigTransXField?.setFloat(props, tx)
                        propsExpandedTransXField?.setFloat(props, tx)
                    }
                }
                props
            }

            hook(createExpandedProps).intercept { chain ->
                val props = chain.proceed() ?: return@intercept null
                val factory = chain.thisObject ?: return@intercept props
                val view = factoryViewField?.get(factory) as? View ?: return@intercept props
                if (isExpandedShiftActive(view)) {
                    val expW = readExpandedWidth(view)
                    if (expW > 0) {
                        val tx = computeExpandedTx(view, expW)
                        propsExpandedTransXField?.setFloat(props, tx)
                        propsBigTransXField?.setFloat(props, tx)
                        propsSmallTransXField?.let { f ->
                            f.setFloat(props, f.getFloat(props) + tx)
                        }
                    }
                }
                props
            }

            hook(updaterUpdateBig).intercept { chain ->
                val result = chain.proceed()
                val updater = chain.thisObject ?: return@intercept result
                val props = chain.getArg(0) ?: return@intercept result
                val view = updaterViewField?.get(updater) as? View ?: return@intercept result
                val bigView = runCatching { getBigIslandView.invoke(view) as? View }.getOrNull()
                    ?: return@intercept result
                if (isAnyShiftActive(view)) {
                    val tx = propsBigTransXField?.getFloat(props) ?: 0f
                    bigView.translationX = tx
                    shiftedBigViews[bigView] = true
                    returningBigTargetTx.remove(bigView)
                } else if (shiftedBigViews.containsKey(bigView)) {
                    val tx = propsBigTransXField?.getFloat(props) ?: 0f
                    val targetTx = returningBigTargetTx[bigView] ?: 0f
                    bigView.translationX = tx
                    if (abs(tx - targetTx) < 0.75f) {
                        bigView.translationX = targetTx
                        shiftedBigViews.remove(bigView)
                        returningBigTargetTx.remove(bigView)
                    }
                }
                result
            }

            hook(updaterUpdateExpanded).intercept { chain ->
                val result = chain.proceed()
                val updater = chain.thisObject ?: return@intercept result
                val props = chain.getArg(0) ?: return@intercept result
                val view = updaterViewField?.get(updater) as? View ?: return@intercept result
                val miniBar = runCatching { getMiniBar.invoke(view) as? View }.getOrNull()
                if (miniBar != null) {
                    if (isAnyShiftActive(view)) {
                        val tx = propsExpandedTransXField?.getFloat(props) ?: 0f
                        miniBar.translationX = tx
                        shiftedMiniBars[miniBar] = true
                    } else if (shiftedMiniBars.containsKey(miniBar)) {
                        val tx = propsExpandedTransXField?.getFloat(props) ?: 0f
                        miniBar.translationX = tx
                        if (abs(tx) < 0.75f) {
                            miniBar.translationX = 0f
                            shiftedMiniBars.remove(miniBar)
                        }
                    }
                }
                result
            }

            fakeViewToExpandedMethod?.let { method ->
                hook(method).intercept { chain ->
                    val result = chain.proceed()
                    val view = chain.getArg(0) as? View ?: return@intercept result
                    val fakeView = runCatching { getFakeView.invoke(view) as? View }.getOrNull()
                    val fakeExpanded = fakeView?.let {
                        runCatching { getFakeExpandedView.invoke(it) as? View }.getOrNull()
                    }
                    if (fakeExpanded != null) {
                        if (isExpandedShiftActive(view)) {
                            val expW = readExpandedWidth(view)
                            if (expW > 0) {
                                fakeExpanded.translationX = computeExpandedTx(view, expW)
                                shiftedFakeExpanded[fakeExpanded] = true
                            }
                        } else if (shiftedFakeExpanded.remove(fakeExpanded) != null) {
                            fakeExpanded.translationX = 0f
                        }
                    }
                    result
                }
            }
        }

        private fun isLandscape(view: View): Boolean {
            val res = view.resources ?: return false
            if (res.configuration.orientation != Configuration.ORIENTATION_LANDSCAPE) return false
            val dm = res.displayMetrics
            if (dm.widthPixels <= dm.heightPixels) return false
            val tiny = runCatching { isFlipTinyMethod?.invoke(null) == true }.getOrDefault(false)
            return !tiny
        }

        private fun isCollapsedShiftActive(view: View): Boolean =
            config.collapsedEnabled && isLandscape(view) && !isAvoidingPanel(view)

        private fun isExpandedShiftActive(view: View): Boolean =
            config.expandedEnabled && isLandscape(view) && !isAvoidingPanel(view)

        private fun isAnyShiftActive(view: View): Boolean =
            config.anyEnabled && isLandscape(view) && !isAvoidingPanel(view)

        private fun screenWidth(view: View): Int {
            val fromUtils = runCatching {
                getScreenWidthOldMethod.invoke(utilsInstance, view.context) as? Int
            }.getOrNull()
            return if (fromUtils != null && fromUtils > 0) {
                fromUtils
            } else {
                view.resources.displayMetrics.widthPixels
            }
        }

        private fun rootWindowOf(view: View): View {
            val coordinator = runCatching { getEventCoordinator.invoke(view) }.getOrNull()
            val windowView = coordinator?.let {
                runCatching { it.javaClass.getMethod("getWindowView").invoke(it) as? View }.getOrNull()
            }
            return windowView ?: view.rootView ?: view
        }

        private fun safeInsetLeft(view: View): Int {
            val root = rootWindowOf(view)
            val cutout = root.rootWindowInsets?.displayCutout ?: view.rootWindowInsets?.displayCutout
            return cutout?.safeInsetLeft ?: 0
        }

        private fun safeInsetRight(view: View): Int {
            val root = rootWindowOf(view)
            val cutout = root.rootWindowInsets?.displayCutout ?: view.rootWindowInsets?.displayCutout
            return cutout?.safeInsetRight ?: 0
        }

        private fun readBigWidth(view: View, hasSmall: Boolean?): Int =
            runCatching { getCurrentBigIslandWidth.invoke(view, hasSmall) as? Int ?: 0 }.getOrDefault(0)

        private fun readExpandedWidth(view: View): Int =
            runCatching { getExpandedViewWidth.invoke(view) as? Int ?: 0 }.getOrDefault(0)

        private fun computeCollapsedTargetX(view: View, islandWidth: Int): Int {
            val s = config
            val density = view.resources.displayMetrics.density
            val screenW = screenWidth(view)
            val safeL = safeInsetLeft(view)
            val safeR = safeInsetRight(view)
            val offsetPx = (s.collapsedOffsetXDp * density).roundToInt()
            val baseX = if (s.collapsedAnchorClock) {
                val root = rootWindowOf(view)
                resolveLiveClockRightInWindow(root, screenW)
                    ?: (safeL + (FALLBACK_LEFT_MARGIN_DP * density).roundToInt())
            } else {
                safeL
            }
            val maxX = (screenW - safeR - islandWidth).coerceAtLeast(0)
            return (baseX + offsetPx).coerceIn(0, maxX)
        }

        private fun computeCollapsedBigTx(view: View, islandWidth: Int): Float {
            val screenW = screenWidth(view)
            val targetX = computeCollapsedTargetX(view, islandWidth)
            return targetX - (screenW - islandWidth) / 2.0f
        }

        private fun computeExpandedTargetX(view: View, expandedWidth: Int): Int {
            val s = config
            val density = view.resources.displayMetrics.density
            val screenW = screenWidth(view)
            val safeL = safeInsetLeft(view)
            val safeR = safeInsetRight(view)
            val offsetPx = (s.expandedOffsetXDp * density).roundToInt()
            val baseX = if (s.expandedAlignWithCollapsed && s.collapsedEnabled) {
                val bigW = readBigWidth(view, null).coerceAtLeast(1)
                computeCollapsedTargetX(view, bigW)
            } else {
                safeL
            }
            val maxX = (screenW - safeR - expandedWidth).coerceAtLeast(0)
            return (baseX + offsetPx).coerceIn(0, maxX)
        }

        private fun computeExpandedTx(view: View, expandedWidth: Int): Float {
            val screenW = screenWidth(view)
            val targetX = computeExpandedTargetX(view, expandedWidth)
            return targetX - (screenW - expandedWidth) / 2.0f
        }

        private fun applyVerticalOffsets(view: View) {
            val density = view.resources.displayMetrics.density
            var marginTopUpdated = false
            if (isCollapsedShiftActive(view) && config.collapsedOffsetYDp != 0) {
                runCatching {
                    val curTop = getIslandViewMarginTop.invoke(view) as Int
                    val nextTop = (curTop + (config.collapsedOffsetYDp * density).roundToInt()).coerceAtLeast(0)
                    if (nextTop != curTop) {
                        setIslandViewMarginTop.invoke(view, nextTop)
                        marginTopUpdated = true
                    }
                }.onFailure { reportFailure("collapsedOffsetY", it) }
            }
            if (isExpandedShiftActive(view) && config.expandedOffsetYDp != 0) {
                runCatching {
                    val curY = getExpandedViewY.invoke(view) as Int
                    val nextY = (curY + (config.expandedOffsetYDp * density).roundToInt()).coerceAtLeast(0)
                    if (nextY != curY) {
                        setExpandedViewY.invoke(view, nextY)
                        val curWinH = getIslandWindowHeight.invoke(view) as Int
                        if (curWinH < nextY) {
                            setIslandWindowHeight.invoke(view, nextY)
                        }
                    }
                }.onFailure { reportFailure("expandedOffsetY", it) }
            }
            if (marginTopUpdated) {
                runCatching { updateMarginTopNoArg.invoke(view) }
                    .onFailure { reportFailure("updateMarginTop", it) }
            }
        }

        private fun resyncAllWindows(animate: Boolean) {
            val windows = synchronized(activeWindows) { activeWindows.toList() }
            windows.forEach { root ->
                if (root.isAttachedToWindow) resyncWindow(root, animate = animate)
            }
        }

        private fun resyncWindow(root: FrameLayout, animate: Boolean) {
            runCatching {
                val list = windowContentViewListField?.get(root) as? Iterable<*> ?: return
                val coordinator = windowEventCoordinatorField?.get(root)
                for (item in list) {
                    val view = item as? View ?: continue
                    val state = runCatching { getState.invoke(view) }.getOrNull() ?: continue
                    // Recalculate Y offsets for current config / orientation / panel avoidance.
                    runCatching { calculateBigIslandY.invoke(view) }
                    val delegate = runCatching { getAnimatorDelegate.invoke(view) }.getOrNull() ?: continue
                    when {
                        stateExpandedClass.isInstance(state) -> {
                            val expView = runCatching { getExpandedView.invoke(view) as? View }.getOrNull()
                            if (animate) {
                                if (expView != null) {
                                    delegateExpandedTransXField?.setFloat(delegate, expView.translationX)
                                }
                                if (!executeAnimatedState(delegate, delegateGetExpandedAnimState)) {
                                    runCatching {
                                        delegate.javaClass.getMethod("expandedChangedAnimation", contentClass)
                                            .invoke(delegate, view)
                                    }
                                }
                            } else {
                                if (!isAnyShiftActive(view)) {
                                    runCatching { getMiniBar.invoke(view) as? View }.getOrNull()?.let { mini ->
                                        if (shiftedMiniBars.remove(mini) != null) mini.translationX = 0f
                                    }
                                }
                                runCatching {
                                    delegate.javaClass.getMethod("expandedChangedAnimation", contentClass)
                                        .invoke(delegate, view)
                                }
                            }
                        }
                        stateBigClass.isInstance(state) -> {
                            val bigView = runCatching { getBigIslandView.invoke(view) as? View }.getOrNull()
                            if (animate) {
                                if (bigView != null) {
                                    val curTx = bigView.translationX
                                    runCatching { cancelTransXAnimMethod?.invoke(view, curTx) }
                                    delegateBigTransXField?.setFloat(delegate, curTx)
                                }
                                if (!executeAnimatedState(delegate, delegateGetBigAnimState)) {
                                    runCatching {
                                        view.javaClass.getMethod("updateBigIslandLayout").invoke(view)
                                        delegate.javaClass.getMethod("bigIslandChangedAnimation", contentClass)
                                            .invoke(delegate, view)
                                    }
                                }
                            } else {
                                if (!isAnyShiftActive(view) && bigView != null) {
                                    if (shiftedBigViews.remove(bigView) != null) {
                                        returningBigTargetTx.remove(bigView)
                                        bigView.translationX = 0f
                                    }
                                }
                                runCatching {
                                    view.javaClass.getMethod("updateBigIslandLayout").invoke(view)
                                    delegate.javaClass.getMethod("bigIslandChangedNoAnimation", contentClass)
                                        .invoke(delegate, view)
                                }
                            }
                        }
                        stateSmallClass.isInstance(state) -> {
                            if (animate) {
                                if (!executeAnimatedState(delegate, delegateGetSmallAnimState)) {
                                    runCatching {
                                        delegate.javaClass.getMethod("smallIslandChangedAnimation", contentClass)
                                            .invoke(delegate, view)
                                    }
                                }
                            } else {
                                runCatching {
                                    delegate.javaClass.getMethod("smallIslandChangedNoAnimation", contentClass)
                                        .invoke(delegate, view)
                                }
                            }
                        }
                    }
                }
                coordinator?.let {
                    runCatching { it.javaClass.getMethod("updateTouchRegion").invoke(it) }
                }
            }.onFailure { reportFailure("resyncWindow", it) }
        }

        private fun executeAnimatedState(delegate: Any, animStateGetter: Method?): Boolean {
            return runCatching {
                val animState = animStateGetter?.invoke(delegate) ?: return false
                val executor = delegateGetExecutor?.invoke(delegate) ?: return false
                val executeMethod = executor.javaClass.declaredMethods.firstOrNull { m ->
                    m.name == "execute" &&
                        m.parameterCount == 10 &&
                        m.parameterTypes[0].isInstance(animState)
                }?.apply { isAccessible = true } ?: return false
                val animConfig = buildSpringAnimConfig(delegate)
                executeMethod.invoke(
                    executor,
                    animState,
                    animConfig,
                    null,
                    false,
                    null,
                    null,
                    null,
                    null,
                    null,
                    false,
                )
                true
            }.onFailure { reportFailure("executeAnimatedState", it) }.getOrDefault(false)
        }

        private fun buildSpringAnimConfig(delegate: Any): Any? = runCatching {
            val cfgClass = animConfigClass ?: return@runCatching null
            val cfg = cfgClass.getConstructor().newInstance()
            val ease = delegateChangeEaseField?.get(delegate) ?: delegateShowEaseField?.get(delegate)
            if (ease != null) {
                animConfigSetEase?.invoke(cfg, ease)
            }
            cfg
        }.getOrNull()

        private fun findField(cls: Class<*>, name: String): Field? {
            var current: Class<*>? = cls
            while (current != null && current != Any::class.java) {
                runCatching {
                    return current.getDeclaredField(name).apply { isAccessible = true }
                }
                current = current.superclass
            }
            return null
        }

        private fun reportFailure(tag: String, error: Throwable) {
            if (reportedFailures.add(tag)) {
                HookModuleLogger.log(
                    module,
                    Log.WARN,
                    logTag,
                    "Landscape island shift failed ($tag)",
                    error,
                )
            }
        }
    }

    private companion object {
        private const val ISLAND = "miui.systemui.dynamicisland"
        private const val FALLBACK_LEFT_MARGIN_DP = 12f
    }
}
