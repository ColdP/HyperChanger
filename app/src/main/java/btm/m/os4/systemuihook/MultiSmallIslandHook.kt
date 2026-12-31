// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 btm_m
package btm.m.os4.systemuihook

import android.content.Context
import android.content.SharedPreferences
import android.content.res.Configuration
import android.graphics.Rect
import android.graphics.Region
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.service.notification.StatusBarNotification
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import btm.m.os4.systemuihook.ModuleLog as Log
import io.github.libxposed.api.XposedInterface.ExceptionMode
import io.github.libxposed.api.XposedInterface.HookBuilder
import io.github.libxposed.api.XposedInterface.HookHandle
import io.github.libxposed.api.XposedModule
import java.lang.ref.WeakReference
import java.lang.reflect.Constructor
import java.lang.reflect.Executable
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.util.WeakHashMap
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt

internal class MultiSmallIslandHook(
    private val module: XposedModule,
    private val hookDeoptimized: (Executable) -> HookBuilder,
    private val logTag: String,
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val installed = mutableSetOf<Class<*>>()
    private val clockShiftInterpolator = DecelerateInterpolator()
    private val stackInterpolator = DecelerateInterpolator()
    private var clockHookInstalled = false
    private var clockView: WeakReference<View>? = null
    private var targetClockShift = 0
    private var clockBaseTranslationX = 0f
    private var clockBaseInitialized = false
    private var clockShiftOwner: WeakReference<FrameLayout>? = null
    private var islandWindow: WeakReference<FrameLayout>? = null
    private var onClockSpaceChanged: (() -> Unit)? = null
    private var prefListener: SharedPreferences.OnSharedPreferenceChangeListener? = null
    @Volatile private var config = MultiSmallIslandConfig()

    fun installClock(loader: ClassLoader) {
        if (clockHookInstalled) return
        runCatching {
            val statusBar = Class.forName("com.android.systemui.statusbar.phone.MiuiPhoneStatusBarView", false, loader)
            val method = statusBar.getDeclaredMethod("onAttachedToWindow")
            module.hook(method).setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("island:multiple-small:status-bar-clock").intercept { chain ->
                    val original = chain.proceed()
                    val bar = chain.thisObject as View
                    val ids = bar.resources
                    val clock = bar.findViewById<View>(ids.getIdentifier("clock", "id", "com.android.systemui"))
                    if (clock != null && clockView?.get() !== clock) {
                        clockShiftOwner?.get()?.let { moveClock(it, 0, animate = false) }
                        clockView = WeakReference(clock)
                        clockBaseTranslationX = clock.translationX
                        clockBaseInitialized = true
                        unclipAncestors(clock, bar)
                        observeClockSpace(bar, clock)
                        onClockSpaceChanged?.invoke()
                    }
                    original
                }
            clockHookInstalled = true
        }.onFailure { error ->
            HookModuleLogger.log(module, Log.WARN, logTag, "Could not bind status bar clock for multiple islands", error)
        }
    }

    private fun unclipAncestors(child: View, stopAt: View) {
        var current = child.parent
        while (current is ViewGroup) {
            current.clipChildren = false
            current.clipToPadding = false
            if (current === stopAt) break
            current = current.parent
        }
    }

    private fun observeClockSpace(bar: View, clock: View) {
        var previous: ClockSpace? = null
        var notifyPending = false
        val observer = bar.viewTreeObserver
        val listener = ViewTreeObserver.OnPreDrawListener {
            if (!config.enabled || !clock.isShown) return@OnPreDrawListener true
            val root = islandWindow?.get()
            if (root != null && clockView?.get() === clock) {
                val current = clockSpace(root, bar.layoutDirection == View.LAYOUT_DIRECTION_RTL)
                if (current != previous) {
                    previous = current
                    if (!notifyPending) {
                        notifyPending = true
                        mainHandler.post {
                            notifyPending = false
                            onClockSpaceChanged?.invoke()
                        }
                    }
                }
            }
            true
        }
        observer.addOnPreDrawListener(listener)
        bar.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(view: View) = Unit

            override fun onViewDetachedFromWindow(view: View) {
                if (observer.isAlive) observer.removeOnPreDrawListener(listener)
                view.removeOnAttachStateChangeListener(this)
                if (clockView?.get() === clock) {
                    clockShiftOwner?.get()?.let { moveClock(it, 0, animate = false) }
                    clockView = null
                    clockBaseTranslationX = 0f
                    clockBaseInitialized = false
                    onClockSpaceChanged?.invoke()
                }
            }
        })
    }

    // Translates the clock View directly rather than phone_status_bar_left_container,
    // because SystemUI's IslandStretchAnimation overwrites leftContainer.translationX.
    private fun moveClock(root: FrameLayout, translation: Int, animate: Boolean) {
        if (translation == 0 && clockShiftOwner?.get() !== root && targetClockShift == 0) return
        val clock = clockView?.get()
        if (clock != null) {
            if (translation == targetClockShift && clockShiftOwner?.get() === root) return
            if (!clockBaseInitialized || targetClockShift == 0) {
                clockBaseTranslationX = clock.translationX
                clockBaseInitialized = true
            }
            val targetTranslation = clockBaseTranslationX + translation
            clock.animate().cancel()
            if (animate) {
                clock.animate()
                    .translationX(targetTranslation)
                    .setDuration(CLOCK_SHIFT_ANIM_MS)
                    .setInterpolator(clockShiftInterpolator)
                    .start()
            } else {
                clock.translationX = targetTranslation
            }
        } else {
            clockBaseTranslationX = 0f
            clockBaseInitialized = false
        }
        targetClockShift = translation
        clockShiftOwner = if (translation == 0) null else WeakReference(root)
    }

    // Measures the live clock bounds relative to the island window, excluding only our own live
    // clock translationX offset (so IslandStretchAnimation's leftContainer translation is reflected
    // accurately with zero animation jitter), and caps shift travel to keep the clock at least
    // CLOCK_SAFE_EDGE_DP from the screen edge / display cutout.
    private fun clockSpace(root: FrameLayout, rtl: Boolean): ClockSpace? {
        val clock = clockView?.get()?.takeIf { it.isShown && it.alpha > 0f && it.width > 0 } ?: return null
        if (clock.display?.displayId != root.display?.displayId || root.width <= 0) return null
        val windowOrigin = IntArray(2).also(root::getLocationOnScreen)[0]
        val location = IntArray(2).also(clock::getLocationOnScreen)
        val liveAppliedShift = if (clockBaseInitialized && targetClockShift != 0) {
            clock.translationX - clockBaseTranslationX
        } else {
            0f
        }
        val left = (location[0] - windowOrigin - liveAppliedShift).roundToInt()
        val outer = if (rtl) root.width - left - clock.width else left
        val inner = outer + clock.width
        if (inner <= outer || inner > root.width) return null
        val density = root.resources.displayMetrics.density
        val cutout = root.rootWindowInsets?.displayCutout
        val safeInset = if (rtl) cutout?.safeInsetRight else cutout?.safeInsetLeft
        val edge = (safeInset ?: 0) + (CLOCK_SAFE_EDGE_DP * density).roundToInt()
        val travel = (outer - edge).coerceAtLeast(0)
        return ClockSpace(inner, travel)
    }

    fun install(loader: ClassLoader, preferences: SharedPreferences): Unit = synchronized(installed) {
        config = MultiSmallIslandSettings.read(preferences)
        val window = runCatching {
            Class.forName("$ISLAND.window.DynamicIslandWindowView", false, loader)
        }.getOrNull() ?: return
        if (window in installed) return
        installed.add(window)
        // Defer plugin reflection & hook registration off BaseDexClassLoader.findClass so SystemUI
        // class loading never stalls holding the ClassLoader lock.
        mainHandler.post {
            val startMs = SystemClock.uptimeMillis()
            runCatching {
                val hooks = PluginHooks(loader, window, preferences)
                hooks.install()
                val elapsedMs = SystemClock.uptimeMillis() - startMs
                HookModuleLogger.log(
                    module,
                    Log.INFO,
                    logTag,
                    "Installed native multiple small islands hook in ${elapsedMs}ms",
                )
            }.onFailure { error ->
                synchronized(installed) { installed.remove(window) }
                HookModuleLogger.log(module, Log.WARN, logTag, "Could not install multiple small islands", error)
            }
        }
    }

    private inner class PluginHooks(
        private val loader: ClassLoader,
        private val windowClass: Class<*>,
        private val preferences: SharedPreferences,
    ) {
        private fun loadNoInit(name: String): Class<*> = Class.forName(name, false, loader)

        private val baseContent by lazy { loadNoInit("$ISLAND.window.content.DynamicIslandBaseContentView") }
        private val content by lazy { loadNoInit("$ISLAND.window.content.DynamicIslandContentView") }
        private val coordinator by lazy { loadNoInit("$ISLAND.event.DynamicIslandEventCoordinator") }
        private val clickCoordinator by lazy { loadNoInit("$ISLAND.event.ClickEventCoordinator") }
        private val animController by lazy { loadNoInit("$ISLAND.anim.DynamicIslandAnimationController") }
        private val animDelegate by lazy { loadNoInit("$ISLAND.anim.DynamicIslandAnimationDelegate") }
        private val animDelegateHelper by lazy {
            loadNoInit("$ISLAND.device.strategy.DynamicIslandAnimationDelegateHelper")
        }
        private val coordCalc by lazy { loadNoInit("$ISLAND.anim.ui.animator.IslandCoordinateCalculator") }
        private val propertyUpdater by lazy { loadNoInit("$ISLAND.anim.ui.animator.IslandPropertyUpdater") }
        private val animPropertiesClass by lazy { loadNoInit("$ISLAND.anim.model.IslandAnimProperties") }
        private val gestureAnimator by lazy { loadNoInit("$ISLAND.anim.ui.animator.IslandGestureAnimator") }
        private val touchInteractor by lazy { loadNoInit("$ISLAND.touch.domain.interactor.DynamicIslandTouchInteractor") }
        private val stateClass by lazy { loadNoInit("$ISLAND.event.DynamicIslandState") }
        private val hiddenClass by lazy { loadNoInit("$ISLAND.event.DynamicIslandState\$Hidden") }
        private val smallStateClass by lazy { loadNoInit("$ISLAND.event.DynamicIslandState\$SmallIsland") }
        private val emptyStateClass by lazy { loadNoInit("$ISLAND.event.DynamicIslandState\$Empty") }
        private val expandedStateClass by lazy { loadNoInit("$ISLAND.event.DynamicIslandState\$Expanded") }
        private val eventClass by lazy { loadNoInit("$ISLAND.event.DynamicIslandEvent") }
        private val clickEvent by lazy {
            loadNoInit("$ISLAND.event.DynamicIslandEvent\$ClickDynamicIsland").getField("INSTANCE").get(null)
        }
        private val swipeLeftEvent by lazy {
            loadNoInit("$ISLAND.event.DynamicIslandEvent\$SwipeLeft").getField("INSTANCE").get(null)
        }
        private val swipeRightEvent by lazy {
            loadNoInit("$ISLAND.event.DynamicIslandEvent\$SwipeRight").getField("INSTANCE").get(null)
        }
        private val eventTempHiddenClass by lazy { loadNoInit("$ISLAND.event.DynamicIslandEvent\$IslandTempHiddenChanged") }
        private val eventConfigChangedClass by lazy { loadNoInit("$ISLAND.event.DynamicIslandEvent\$ConfigChanged") }
        private val eventPanelExpandedClass by lazy { loadNoInit("$ISLAND.event.DynamicIslandEvent\$PanelExpandedRatio") }
        private val eventDeletedClass by lazy { loadNoInit("$ISLAND.event.DynamicIslandEvent\$DeletedDynamicIsland") }
        private val eventSwipeLeftClass by lazy { loadNoInit("$ISLAND.event.DynamicIslandEvent\$SwipeLeft") }
        private val eventSwipeRightClass by lazy { loadNoInit("$ISLAND.event.DynamicIslandEvent\$SwipeRight") }
        private val eventAddClass by lazy { loadNoInit("$ISLAND.event.DynamicIslandEvent\$AddDynamicIsland") }
        private val initToExpandedClass by lazy { loadNoInit("$ISLAND.anim.model.AnimTransitionType\$InitToExpanded") }
        private val smallToExpandedClass by lazy { loadNoInit("$ISLAND.anim.model.AnimTransitionType\$SmallIslandToExpanded") }
        private val animTransitionTypeClass by lazy { loadNoInit("$ISLAND.anim.model.AnimTransitionType") }
        private val directionClass by lazy { loadNoInit("$ISLAND.touch.Direction") }
        private val directionLeft by lazy { directionClass.getField("LEFT").get(null) }
        private val directionRight by lazy { directionClass.getField("RIGHT").get(null) }
        private val stateHandlerClass by lazy { loadNoInit("$ISLAND.event.handler.StateHandler") }
        private val hiddenHandlerClass by lazy { loadNoInit("$ISLAND.event.handler.HiddenStateHandler") }
        private val expandedHandlerClass by lazy { loadNoInit("$ISLAND.event.handler.ExpandedStateHandler") }
        private val phoneHelper by lazy { loadNoInit("$ISLAND.window.content.helpers.DynamicIslandContentViewPhoneHelper") }
        private val paramsClass by lazy { loadNoInit("$ISLAND.model.IslandContentViewCalculationParams") }
        private val resultClass by lazy { loadNoInit("$ISLAND.model.IslandContentViewCalculationResult") }
        private val islandUtilsClass by lazy { loadNoInit("$ISLAND.DynamicIslandUtils") }
        private val islandUtilsInstance by lazy { islandUtilsClass.getField("INSTANCE").get(null) }
        private val foldUtilsClass by lazy { loadNoInit("miui.systemui.util.FoldUtils") }
        private val foldUtilsInstance by lazy { foldUtilsClass.getField("INSTANCE").get(null) }
        private val isFoldLarge by lazy { foldUtilsClass.getMethod("isFoldScreenLayoutLarge", View::class.java) }
        private val commonClass by lazy { loadNoInit("miui.systemui.util.CommonUtils") }
        private val commonInstance by lazy { commonClass.getField("INSTANCE").get(null) }
        private val isRtl by lazy { commonClass.getMethod("isLayoutRtl", Context::class.java) }
        private val isTablet by lazy { commonClass.getMethod("getIS_TABLET") }
        private val getScreenWidthOld by lazy { islandUtilsClass.getMethod("getScreenWidthOld", Context::class.java) }
        private val getScreenHeightOld by lazy { islandUtilsClass.getMethod("getScreenHeightOld", Context::class.java) }
        private val isInternationalBuild by lazy { islandUtilsClass.getMethod("isInternationalBuild") }

        private val smallStateCtor: Constructor<*> by lazy { smallStateClass.getConstructor() }
        private val expandedStateCtor: Constructor<*> by lazy { expandedStateClass.getConstructor() }
        private val smallToExpandedCtor: Constructor<*> by lazy {
            smallToExpandedClass.getConstructor(Boolean::class.javaPrimitiveType)
        }

        // Fields (all lazy to keep startup reflection minimal)
        private val baseStateField by lazy { baseContent.getDeclaredField("state").apply { isAccessible = true } }
        private val contentBlockChildrenTouchField by lazy {
            content.getDeclaredField("blockChildrenTouch").apply { isAccessible = true }
        }
        private val contentBlockChildrenTouchOnDownField by lazy {
            content.getDeclaredField("blockChildrenTouchOnDown").apply { isAccessible = true }
        }
        private val propUpdaterViewField by lazy {
            propertyUpdater.getDeclaredField("view").apply { isAccessible = true }
        }
        private val hiddenListField by lazy { coordinator.getDeclaredField("hiddenList").apply { isAccessible = true } }
        private val stateFlowField by lazy { coordinator.getDeclaredField("_state").apply { isAccessible = true } }
        private val islandRegionFlowField by lazy {
            coordinator.getDeclaredField("_islandRegion").apply { isAccessible = true }
        }
        private val expandedRegionFlowField by lazy {
            coordinator.getDeclaredField("_expandedViewRegion").apply { isAccessible = true }
        }
        private val expandedStateFlowField: Field? by lazy {
            runCatching { coordinator.getDeclaredField("_expandedState").apply { isAccessible = true } }.getOrNull()
        }
        private val coordCalcViewField by lazy { coordCalc.getDeclaredField("view").apply { isAccessible = true } }
        private val coordCalcWindowField by lazy {
            coordCalc.getDeclaredField("windowView").apply { isAccessible = true }
        }
        private val tiSysUiContext by lazy { touchInteractor.field("sysUIContext") }
        private val tiDownShowOnce by lazy { touchInteractor.field("downInShowOnceIsland") }
        private val tiDownExpanded by lazy { touchInteractor.field("downInExpanded") }
        private val tiDownSeekBar by lazy { touchInteractor.field("downInSeekBar") }
        private val tiDownBig by lazy { touchInteractor.field("downInBigIsland") }
        private val tiDownSmall by lazy { touchInteractor.field("downInSmallIsland") }
        private val tiDownDefault by lazy { touchInteractor.field("downInDefault") }
        private val tiInitX by lazy { touchInteractor.field("initX") }
        private val tiInitY by lazy { touchInteractor.field("initY") }
        private val tiInitRawY by lazy { touchInteractor.field("initRawY") }
        private val tiIntercepted by lazy { touchInteractor.field("intercepted") }
        private val tiDirection by lazy { touchInteractor.field("direction") }
        private val tiLongClickReceived by lazy { touchInteractor.field("longClickReceived") }
        private val tiTouchConstants by lazy { touchInteractor.field("touchConstants") }
        private val tiWindowView by lazy { touchInteractor.field("windowView") }
        private val tiEventCoordinator by lazy { touchInteractor.field("eventCoordinator") }
        private val tiAnimController by lazy { touchInteractor.field("animationController") }
        private val tiBigHandler by lazy { touchInteractor.field("bigIslandStateHandler") }
        private val tiWindowState by lazy { touchInteractor.field("windowState") }
        private val tiWindowViewController by lazy { touchInteractor.field("windowViewController") }

        // Methods (all lazy so startup only resolves methods that are actually hooked)
        private val isTempHidden by lazy { coordinator.getMethod("isTempHidden", content) }
        private val computeIslandRegion by lazy {
            coordinator.getDeclaredMethod("computeIslandRegion").apply { isAccessible = true }
        }
        private val computeExpandedViewRegion by lazy {
            coordinator.getDeclaredMethod("computeExpandedViewRegion").apply { isAccessible = true }
        }
        private val getExpandedIslandRegion by lazy { coordinator.getDeclaredMethod("getExpandedIslandRegion") }
        private val updateWindowHeight by lazy { coordinator.getDeclaredMethod("updateWindowHeight") }
        private val setShadow by lazy { coordinator.getDeclaredMethod("setShadow") }
        private val getAnimator by lazy {
            animController.getDeclaredMethod("getAnimator", baseContent).apply { isAccessible = true }
        }
        private val showSmallIsland by lazy { animController.getMethod("showSmallIsland", content) }
        private val onPressAnim: Method? by lazy {
            animController.methods.firstOrNull {
                it.name == "onPress" && it.parameterTypes.size in 1..2 && it.parameterTypes[0] == content
            }
        }
        private val resetPressAnim by lazy { animController.getMethod("resetPress", content) }
        private val updatePassWindowBlurMethod: Method? by lazy {
            windowClass.methods.firstOrNull {
                it.name == "updatePassWindowBlur" &&
                    it.parameterTypes.size in 1..2 &&
                    it.parameterTypes[0] == Boolean::class.javaPrimitiveType
            }
        }
        private val helperUpdateHeadsUpLocation: Method? by lazy {
            runCatching {
                animDelegateHelper.getMethod(
                    "updateHeadsUpLocation",
                    Boolean::class.javaPrimitiveType,
                    Int::class.javaPrimitiveType,
                    Int::class.javaPrimitiveType,
                )
            }.getOrNull()
        }
        private val dispatchTransition by lazy {
            animController.getDeclaredMethod("dispatchTransition", animTransitionTypeClass, content)
                .apply { isAccessible = true }
        }
        private val animHiddenChanged by lazy { animDelegate.getDeclaredMethod("hiddenChangedAnimation", content) }
        private val animHiddenChangedNoAnim by lazy {
            animDelegate.getDeclaredMethod("hiddenChangedNoAnimation", content)
        }
        private val animBigChanged by lazy { animDelegate.getDeclaredMethod("bigIslandChangedAnimation", content) }
        private val animBigChangedNoAnim by lazy {
            animDelegate.getDeclaredMethod("bigIslandChangedNoAnimation", content)
        }
        private val animUpdateBigWidth by lazy { animDelegate.getDeclaredMethod("updateBigIslandWidth", content) }
        private val animHiddenToSmall by lazy { animDelegate.getMethod("hiddenToSmallIslandAnimation", content) }
        private val animSmallChanged by lazy { animDelegate.getMethod("smallIslandChangedAnimation", content) }
        private val animSmallChangedNoAnim by lazy {
            animDelegate.getMethod("smallIslandChangedNoAnimation", content)
        }
        private val animSmallToHidden by lazy {
            animDelegate.getMethod("smallIslandToHiddenAnimation", content, Boolean::class.javaPrimitiveType)
        }
        private val animSmallToHiddenNoAnim by lazy {
            animDelegate.getMethod("smallIslandToHiddenNoAnimation", content)
        }
        private val animBigToExpanded by lazy { animDelegate.getMethod("bigIslandToExpandedAnimation", content) }
        private val animSmallToExpanded by lazy { animDelegate.getMethod("smallIslandToExpandedAnimation", content) }
        private val animInitToExpanded by lazy { animDelegate.getMethod("initToExpandedAnimation", content) }
        private val animExpandedToBig by lazy { animDelegate.getMethod("expandedToBigIslandAnimation", content) }
        private val animExpandedToBigNoAnim by lazy {
            animDelegate.getMethod("expandedToBigIslandNoAnimation", content)
        }
        private val animExpandedToSmall by lazy { animDelegate.getMethod("expandedToSmallIslandAnimation", content) }
        private val animExpandedToSmallNoAnim by lazy {
            animDelegate.getMethod("expandedToSmallIslandNoAnimation", content)
        }
        private val animExpandedToHidden by lazy {
            animDelegate.getMethod("expandedToHiddenAnimation", content, Boolean::class.javaPrimitiveType)
        }
        private val animExpandedToHiddenNoAnim by lazy {
            animDelegate.getMethod("expandedToHiddenNoAnim", content)
        }
        private val propUpdaterUpdateContainer by lazy {
            propertyUpdater.getDeclaredMethod("updateContainer", animPropertiesClass)
        }
        private val gestureOnPress by lazy { gestureAnimator.getDeclaredMethod("onPress", content) }
        private val gestureResetPress by lazy { gestureAnimator.getDeclaredMethod("resetPress", content) }
        private val gestureOnPressSmall by lazy {
            gestureAnimator.getDeclaredMethod("onPressSmallIsland", content).apply { isAccessible = true }
        }
        private val gestureResetPressSmall by lazy {
            gestureAnimator.getDeclaredMethod("resetPressSmallIsland").apply { isAccessible = true }
        }
        private val canClick by lazy { content.getDeclaredMethod("canClick", stateClass).apply { isAccessible = true } }
        private val contentOnIntercept by lazy {
            content.getDeclaredMethod("onInterceptTouchEvent", MotionEvent::class.java)
        }
        private val setBlockChildrenTouch by lazy {
            content.getMethod("setBlockChildrenTouch", Boolean::class.javaPrimitiveType)
        }
        private val interceptDirectIntent by lazy {
            content.getDeclaredMethod("interceptClickForDirectIntent", StatusBarNotification::class.java)
                .apply { isAccessible = true }
        }
        private val canExpand by lazy {
            windowClass.getMethod("canExpanded", Boolean::class.javaPrimitiveType, View::class.java, String::class.java)
        }
        private val windowCollapse by lazy { windowClass.getDeclaredMethod("collapse", String::class.java) }
        private val windowDownInMedia by lazy {
            windowClass.getMethod(
                "downInMedia",
                Context::class.java,
                Float::class.javaPrimitiveType,
                Float::class.javaPrimitiveType,
                View::class.java,
                Boolean::class.javaPrimitiveType,
            )
        }
        private val dispatchEvent by lazy { coordinator.getMethod("dispatchEvent", eventClass, content) }
        private val setUserExpanded by lazy { coordinator.getMethod("setUserExpanded", Boolean::class.javaPrimitiveType) }
        private val fillHidden by lazy { hiddenHandlerClass.getMethod("handleFillInState", ArrayList::class.java) }
        private val expandReplace by lazy {
            expandedHandlerClass.getMethod("handleReplacedState", content, ArrayList::class.java, Boolean::class.javaObjectType)
        }
        private val addState by lazy {
            stateHandlerClass.getDeclaredMethod("addState", content, stateClass).apply { isAccessible = true }
        }
        private val copyWidth by lazy { resultClass.getMethod("copy", *Array(9) { Int::class.javaPrimitiveType!! }) }
        private val computeBigIslandTx by lazy {
            baseContent.getDeclaredMethod(
                "computeBigIslandTx",
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
            ).apply { isAccessible = true }
        }
        private val updateDarkLightMode by lazy {
            baseContent.getDeclaredMethod(
                "updateDarkLightMode",
                stateClass,
                String::class.java,
                Boolean::class.javaPrimitiveType,
                Boolean::class.javaPrimitiveType,
            )
        }
        private val getSmallIslandX by lazy { coordCalc.getDeclaredMethod("getSmallIslandX") }
        private val calculateWidth by lazy { content.getDeclaredMethod("calculateBigIslandWidth") }
        private val calculatePhoneWidth by lazy { phoneHelper.getDeclaredMethod("calculateBigIslandWidth", paramsClass) }
        private val handleEvent by lazy { coordinator.getDeclaredMethod("handleEvent", eventClass, content) }
        private val finalizeAnimFinished by lazy { coordinator.getDeclaredMethod("finalizeAnimFinished") }
        private val computeBigWithSmallRegion by lazy {
            coordinator.getDeclaredMethod("computeBigWithSmallRegion", content, content)
        }
        private val createBigIslandRegion by lazy {
            coordinator.getDeclaredMethod("createBigIslandRegion", content, content, Float::class.javaPrimitiveType)
        }
        private val tiOnIntercept by lazy {
            touchInteractor.getDeclaredMethod("onInterceptTouchEvent", MotionEvent::class.java, String::class.java)
        }
        private val tiOnTouch by lazy {
            touchInteractor.getDeclaredMethod("onTouchEvent", MotionEvent::class.java, String::class.java)
        }
        private val tiPerformClick by lazy { touchInteractor.getDeclaredMethod("performClick") }
        private val tiPerformLongClick by lazy { touchInteractor.getDeclaredMethod("performLongClick") }
        private val tiPerformPressed by lazy {
            touchInteractor.getDeclaredMethod("performPressed", Boolean::class.javaPrimitiveType)
        }
        private val handleClick by lazy {
            clickCoordinator.getDeclaredMethod("handleAppEvent", eventClass, content, ArrayList::class.java)
        }
        private val windowAttach by lazy { windowClass.getDeclaredMethod("onAttachedToWindow") }

        private val methodCache = mutableMapOf<Class<*>, MutableMap<String, Method>>()
        private val widthReservation = ThreadLocal<ThreeIslandReservation>()
        private val lastLayoutEval = WeakHashMap<View, ThreeIslandEval>()
        private val coordinators = WeakHashMap<FrameLayout, WeakReference<Any>>()
        private val activeLeading = WeakHashMap<FrameLayout, WeakReference<View>>()
        private val lastLeadingX = WeakHashMap<FrameLayout, Int>()
        private val leadingCoordOverride = WeakHashMap<View, Long>()
        private val pendingExpandFromLeading = WeakHashMap<View, Boolean>()
        private val widthUpdatePending = WeakHashMap<FrameLayout, Boolean>()
        private val downInLeading = WeakHashMap<Any, Boolean>()
        private val clickedLeading = ThreadLocal<View>()
        private val syncing = ThreadLocal<Boolean>()
        private val suppressingHeadsUpLocation = ThreadLocal<Boolean>()
        private val loggedFailures = mutableSetOf<String>()

        // Multi-expand vertical stack state
        private val multiExpandCards = WeakHashMap<FrameLayout, List<StackCardEntry>>()
        private val multiExpandCardSet = WeakHashMap<View, StackCardEntry>()
        private val multiExpandBottom = WeakHashMap<FrameLayout, Int>()
        private val multiExpandCollapsing = WeakHashMap<FrameLayout, Boolean>()
        private val downInStackCard = WeakHashMap<Any, WeakReference<View>>()
        private val downInStackSeekBar = WeakHashMap<Any, Boolean>()

        private var sharedHooksInstalled = false
        private var collapsedHooksInstalled = false
        private var multiExpandHooksInstalled = false

        private fun hook(method: Method) =
            module.hook(method)
                .setId("island:multiple-small:${method.declaringClass.simpleName}:${method.name}")
                .setExceptionMode(ExceptionMode.PROTECTIVE)

        fun install() {
            // Always install the lightweight long-press entry hook (1 hook) so long-press expand
            // has near-zero startup cost; all 15+ multi-expand runtime hooks install lazily on first use.
            installLongPressHook()
            if (config.enabled) {
                installSharedHooksIfNeeded()
                installCollapsedHooksIfNeeded()
            }

            onClockSpaceChanged = {
                mainHandler.post { resyncAll() }
            }

            val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
                if (MultiSmallIslandSettings.isPreferenceKey(key)) {
                    config = MultiSmallIslandSettings.read(preferences)
                    mainHandler.post {
                        if (config.enabled) {
                            runCatching {
                                installSharedHooksIfNeeded()
                                installCollapsedHooksIfNeeded()
                            }.onFailure { reportFailure("lazyCollapsedInstall", it) }
                        }
                        resyncAll(forceWidthRefresh = true)
                    }
                }
            }
            prefListener = listener
            preferences.registerOnSharedPreferenceChangeListener(listener)
        }

        private fun installLongPressHook() {
            hook(tiPerformLongClick).intercept { chain ->
                val interactor = chain.thisObject!!
                val root = tiWindowView.get(interactor) as? FrameLayout
                val owner = resolveLazy(tiEventCoordinator.get(interactor))
                val bigHandler = resolveLazy(tiBigHandler.get(interactor))
                val isDownInLeading = downInLeading[interactor] == true
                val isDownInExpanded = tiDownExpanded.getBoolean(interactor) &&
                    !tiDownSeekBar.getBoolean(interactor)
                val isDownInTarget = isDownInLeading ||
                    tiDownBig.getBoolean(interactor) ||
                    tiDownSmall.getBoolean(interactor) ||
                    isDownInExpanded

                if (root != null && multiExpandCards[root] != null) return@intercept true

                if (config.expandAllOnLongPress && root != null && owner != null &&
                    isDownInTarget &&
                    bigHandler?.call("getCurrentTempShow") == null &&
                    isPhoneActiveForExpand(root, owner)
                ) {
                    val expanded = runCatching { enterMultiExpandStack(owner, root) }
                        .onFailure { reportFailure("enterMultiExpandStack", it) }
                        .getOrDefault(false)
                    if (expanded) {
                        tiLongClickReceived.setBoolean(interactor, true)
                        downInLeading.remove(interactor)
                        return@intercept true
                    }
                }

                if (!isDownInLeading) return@intercept chain.proceed()
                downInLeading.remove(interactor)
                val leading = root?.let { activeLeading[it]?.get() } ?: return@intercept false
                if (bigHandler?.call("getCurrentTempShow") != null) return@intercept true
                if (isInternationalBuild.invoke(islandUtilsInstance) == true) return@intercept false
                tiLongClickReceived.setBoolean(interactor, true)
                runCatching {
                    resetPressAnim.invoke(tiAnimController.get(interactor), leading)
                    val initRawY = tiInitRawY.getFloat(interactor)
                    windowClass.getMethod(
                        "onLongPress", baseContent, content, Float::class.javaPrimitiveType,
                    ).invoke(root, leading, leading, initRawY)
                }.onFailure { reportFailure("leadingLongPress", it) }
                true
            }
        }

        private fun installCollapsedHooksIfNeeded() {
            if (collapsedHooksInstalled) return
            collapsedHooksInstalled = true
            val handles = mutableListOf<HookHandle>()
            try {
                handles += hook(windowAttach).intercept { chain ->
                    val original = chain.proceed()
                    val root = chain.thisObject as FrameLayout
                    if (isTablet.invoke(commonInstance) == false) {
                        islandWindow = WeakReference(root)
                    }
                    original
                }

                handles += hook(calculateWidth).intercept { chain ->
                    val main = chain.thisObject as View
                    val previous = widthReservation.get()
                    val owner = main.call("getDynamicIslandEventCoordinator")
                    val root = owner?.call("getWindowView") as? FrameLayout
                    if (owner != null && root != null) {
                        coordinators[root] = WeakReference(owner)
                        if (isTablet.invoke(commonInstance) == false) islandWindow = WeakReference(root)
                    }
                    val next = if (config.enabled && owner != null && root != null &&
                        multiExpandCards[root] == null && isPhoneActive(root, owner) &&
                        root.call("getCurrentBigIslandState") === main
                    ) candidate(root, owner) else null
                    val reservation = if (next != null && root != null) buildReservation(root, main, next) else null
                    widthReservation.set(reservation)
                    try {
                        chain.proceed().also {
                            if (reservation == null) {
                                lastLayoutEval.remove(main)
                            } else if (lastLayoutEval[main]?.reservation != reservation) {
                                lastLayoutEval[main] = ThreeIslandEval(reservation, null)
                            }
                        }
                    } finally {
                        if (previous == null) widthReservation.remove() else widthReservation.set(previous)
                    }
                }

                handles += hook(calculatePhoneWidth).intercept { chain ->
                    val original = chain.proceed()
                    val reservation = widthReservation.get() ?: return@intercept original
                    if (original == null) return@intercept null
                    val input = chain.getArg(0) ?: return@intercept original
                    if (input.call("isFoldScreenLayoutLarge") == true) return@intercept original
                    val main = reservation.mainRef.get() ?: return@intercept original
                    val layout = computeLayoutFromParams(chain.thisObject!!, input, reservation)
                    lastLayoutEval[main] = ThreeIslandEval(reservation, layout)
                    if (layout == null) {
                        return@intercept original
                    }
                    copyWidth.invoke(
                        original,
                        original.int("getBigIslandViewWidth"),
                        original.int("getBigIslandLeftWidth"),
                        original.int("getBigIslandRightWidth"),
                        original.int("getBigIslandX"),
                        original.int("getBigIslandMarginWidth"),
                        layout.bigWidth,
                        layout.bigLeftWidth,
                        layout.bigRightWidth,
                        layout.bigX,
                    )!!
                }

                handles += hook(computeBigIslandTx).intercept { chain ->
                    val target = chain.thisObject as? View
                    if (target != null && isTablet.invoke(commonInstance) == false &&
                        lastLayoutEval[target]?.layout != null
                    ) {
                        val bigXHasSmall = chain.getArg(2) as Int
                        val bigWHasSmall = chain.getArg(3) as Int
                        val screenW = safeScreenWidth(target.context)
                        return@intercept bigXHasSmall - (screenW - bigWHasSmall) / 2.0f
                    }
                    chain.proceed()
                }

                handles += hook(getSmallIslandX).intercept { chain ->
                    val calc = chain.thisObject!!
                    val targetView = coordCalcViewField.get(calc) as? View
                    val root = coordCalcWindowField.get(calc) as? FrameLayout
                    if (targetView != null && root != null && isLeadingCoordActive(root, targetView)) {
                        val leadingX = leadingSmallX(root, targetView)
                        if (leadingX != null) {
                            val smallW = targetView.int("getSmallIslandViewWidth")
                            val screenW = safeScreenWidth(targetView.context)
                            return@intercept (smallW / 2.0f) + (leadingX - screenW / 2.0f)
                        }
                    }
                    chain.proceed()
                }

                handles += hook(dispatchTransition).intercept { chain ->
                    val transition = chain.getArg(0)
                    val targetView = chain.getArg(1) as? View
                    if (targetView != null && transition != null &&
                        pendingExpandFromLeading.remove(targetView) == true &&
                        initToExpandedClass.isInstance(transition)
                    ) {
                        leadingCoordOverride[targetView] = System.currentTimeMillis() + COORD_OVERRIDE_TTL_MS
                        return@intercept chain.proceed(arrayOf(smallToExpandedCtor.newInstance(false), targetView))
                    }
                    chain.proceed()
                }

                handles += hook(computeBigWithSmallRegion).intercept { chain ->
                    val original = chain.proceed() as Region
                    val owner = chain.thisObject ?: return@intercept original
                    val root = owner.call("getWindowView") as? FrameLayout ?: return@intercept original
                    if (multiExpandCards[root] != null) return@intercept Region()
                    val leading = activeLeading[root]?.get() ?: return@intercept original
                    val leadingX = leadingSmallX(root, leading) ?: return@intercept original
                    val leadingW = leading.int("getSmallIslandViewWidth")
                    if (leadingW <= 0) return@intercept original
                    val bounds = original.bounds
                    val rtl = isRtl.invoke(null, root.context) == true
                    val left = if (rtl) bounds.left else minOf(bounds.left, leadingX)
                    val right = if (rtl) maxOf(bounds.right, leadingX + leadingW) else bounds.right
                    Region(left, bounds.top, right, bounds.bottom)
                }

                handles += hook(createBigIslandRegion).intercept { chain ->
                    val owner = chain.thisObject ?: return@intercept chain.proceed()
                    val root = owner.call("getWindowView") as? FrameLayout ?: return@intercept chain.proceed()
                    if (multiExpandCards[root] != null) return@intercept Region()
                    val original = chain.proceed() as Region
                    val leading = activeLeading[root]?.get() ?: return@intercept original
                    val rect = leadingTouchRect(root, leading) ?: return@intercept original
                    Region(original).apply { op(rect, Region.Op.UNION) }
                }

                handles += hook(handleClick).intercept { chain ->
                    val target = clickedLeading.get()
                    if (target != null && chain.getArg(0) === clickEvent && chain.getArg(1) === target) {
                        @Suppress("UNCHECKED_CAST")
                        val queue = chain.getArg(2) as ArrayList<View>
                        val handler = chain.thisObject!!
                        val index = queue.indexOfFirst { it === target }
                        if (index >= 0 && hiddenClass.isInstance(target.call("getState"))) {
                            val hiddenHandler = handler.call("getHiddenStateHandler")
                            val expandedHandler = handler.call("getExpandedStateHandler")
                            val bigHandler = handler.call("getBigIslandStateHandler")
                            val smallHandler = handler.call("getSmallIslandStateHandler")
                            val windowState = handler.call("getWindowState")
                            queue.removeAt(index)
                            fillHidden.invoke(hiddenHandler, queue)
                            leadingCoordOverride[target] = System.currentTimeMillis() + COORD_OVERRIDE_TTL_MS
                            pendingExpandFromLeading[target] = true
                            val bigCurrent = bigHandler?.call("getCurrent") as? View
                            val smallCurrent = smallHandler?.call("getCurrent") as? View
                            if (bigCurrent != null) addState.invoke(bigHandler, bigCurrent, null)
                            if (smallCurrent != null) addState.invoke(smallHandler, smallCurrent, null)
                            expandReplace.invoke(expandedHandler, target, queue, java.lang.Boolean.FALSE)
                            windowState?.call("collapseImmerseIslands")
                        }
                    }
                    chain.proceed()
                }
            } catch (error: Throwable) {
                collapsedHooksInstalled = false
                handles.asReversed().forEach { runCatching { it.unhook() } }
                throw error
            }
        }

        private fun ensureMultiExpandHooksInstalled() {
            installSharedHooksIfNeeded()
            if (multiExpandHooksInstalled) return
            multiExpandHooksInstalled = true
            val handles = mutableListOf<HookHandle>()
            try {
                handles += hook(propUpdaterUpdateContainer).intercept { chain ->
                    val targetView = propUpdaterViewField.get(chain.thisObject) as? View
                    if (targetView != null && multiExpandCardSet.containsKey(targetView)) {
                        val originalState = baseStateField.get(targetView)
                        baseStateField.set(targetView, expandedStateCtor.newInstance())
                        return@intercept try {
                            chain.proceed()
                        } finally {
                            baseStateField.set(targetView, originalState)
                        }
                    }
                    chain.proceed()
                }

                // Prevent live notification ticks (music progress, delivery %, timers) from snapping
                // any card in the multi-expand stack back to its collapsed Big/Small pill.
                listOf(
                    animBigChanged,
                    animBigChangedNoAnim,
                    animSmallChanged,
                    animSmallChangedNoAnim,
                    animUpdateBigWidth,
                ).forEach { changedMethod ->
                    handles += hook(changedMethod).intercept { chain ->
                        val targetView = chain.getArg(0) as? View
                        if (targetView != null && multiExpandCardSet.containsKey(targetView)) {
                            return@intercept null
                        }
                        chain.proceed()
                    }
                }

                handles += hook(computeIslandRegion).intercept { chain ->
                    val owner = chain.thisObject ?: return@intercept chain.proceed()
                    val root = owner.call("getWindowView") as? FrameLayout ?: return@intercept chain.proceed()
                    if (multiExpandCards[root] != null) return@intercept Region()
                    chain.proceed()
                }

                handles += hook(getExpandedIslandRegion).intercept { chain ->
                    val owner = chain.thisObject ?: return@intercept chain.proceed()
                    val root = owner.call("getWindowView") as? FrameLayout ?: return@intercept chain.proceed()
                    val entries = multiExpandCards[root] ?: return@intercept chain.proceed()
                    buildStackRegion(entries)
                }

                handles += hook(computeExpandedViewRegion).intercept { chain ->
                    val owner = chain.thisObject ?: return@intercept chain.proceed()
                    val root = owner.call("getWindowView") as? FrameLayout ?: return@intercept chain.proceed()
                    val entries = multiExpandCards[root] ?: return@intercept chain.proceed()
                    buildStackRegion(entries)
                }

                handles += hook(updateWindowHeight).intercept { chain ->
                    val owner = chain.thisObject ?: return@intercept chain.proceed()
                    val root = owner.call("getWindowView") as? FrameLayout ?: return@intercept chain.proceed()
                    if (multiExpandCollapsing[root] == true) {
                        setFlowValue(stateFlowField, owner, safeScreenHeight(root.context))
                        return@intercept null
                    }
                    val bottom = multiExpandBottom[root] ?: return@intercept chain.proceed()
                    val density = root.resources.displayMetrics.density
                    val screenH = safeScreenHeight(root.context)
                    val targetH = (bottom + (EXPAND_STACK_WINDOW_PADDING_DP * density).roundToInt()).coerceAtMost(screenH)
                    setFlowValue(stateFlowField, owner, targetH)
                    null
                }

                handles += hook(setShadow).intercept { chain ->
                    val owner = chain.thisObject ?: return@intercept chain.proceed()
                    val root = owner.call("getWindowView") as? FrameLayout ?: return@intercept chain.proceed()
                    val entries = multiExpandCards[root] ?: return@intercept chain.proceed()
                    entries.forEach { entry ->
                        runCatching { entry.view.call("showShadowNoANim") }
                    }
                    null
                }

                updatePassWindowBlurMethod?.let { blurMethod ->
                    handles += hook(blurMethod).intercept { chain ->
                        val root = chain.thisObject as? FrameLayout
                        if (root != null && multiExpandCards[root] != null && chain.getArg(0) == false) {
                            return@intercept null
                        }
                        chain.proceed()
                    }
                }

                helperUpdateHeadsUpLocation?.let { headsUpMethod ->
                    handles += hook(headsUpMethod).intercept { chain ->
                        if (suppressingHeadsUpLocation.get() == true || multiExpandCards.isNotEmpty()) {
                            return@intercept null
                        }
                        chain.proceed()
                    }
                }

                handles += hook(windowCollapse).intercept { chain ->
                    val root = chain.thisObject as? FrameLayout ?: return@intercept chain.proceed()
                    if (multiExpandCards[root] != null) {
                        val hasRealExpanded = root.call("getCurrentExpandedState") != null
                        val owner = coordinators[root]?.get() ?: root.call("getEventCoordinator")
                        val reason = chain.getArg(0) as? String
                        if (owner != null) {
                            exitMultiExpandStack(
                                owner,
                                root,
                                animate = reason != "configChange",
                                collapseRealExpanded = false,
                            )
                        }
                        return@intercept if (hasRealExpanded) chain.proceed() else null
                    }
                    chain.proceed()
                }

                handles += hook(contentOnIntercept).intercept { chain ->
                    val targetView = chain.thisObject as? View
                    if (targetView != null && multiExpandCardSet.containsKey(targetView)) {
                        contentBlockChildrenTouchField.setBoolean(targetView, false)
                        contentBlockChildrenTouchOnDownField.setBoolean(targetView, false)
                    }
                    chain.proceed()
                }
            } catch (error: Throwable) {
                multiExpandHooksInstalled = false
                handles.asReversed().forEach { runCatching { it.unhook() } }
                throw error
            }
        }

        private fun installSharedHooksIfNeeded() {
            if (sharedHooksInstalled) return
            sharedHooksInstalled = true
            val handles = mutableListOf<HookHandle>()
            try {
                handles += hook(updateDarkLightMode).intercept { chain ->
                    val targetView = chain.thisObject as? View
                    val stateArg = chain.getArg(0)
                    if (targetView != null) {
                        if (multiExpandCardSet.containsKey(targetView)) {
                            return@intercept chain.proceed(
                                arrayOf(expandedStateCtor.newInstance(), chain.getArg(1), chain.getArg(2), chain.getArg(3)),
                            )
                        }
                        if (stateArg != null && hiddenClass.isInstance(stateArg) &&
                            isCurrentlyActiveLeading(targetView)
                        ) {
                            return@intercept chain.proceed(
                                arrayOf(smallStateCtor.newInstance(), chain.getArg(1), chain.getArg(2), chain.getArg(3)),
                            )
                        }
                    }
                    chain.proceed()
                }

                handles += hook(animHiddenChanged).intercept { chain ->
                    val targetView = chain.getArg(0) as? View
                    if (targetView != null && multiExpandCardSet.containsKey(targetView)) {
                        return@intercept null
                    }
                    if (targetView != null && isCurrentlyActiveLeading(targetView)) {
                        runCatching { animSmallChanged.invoke(chain.thisObject, targetView) }
                            .onFailure { reportFailure("animHiddenChanged", it) }
                        return@intercept null
                    }
                    chain.proceed()
                }

                handles += hook(animHiddenChangedNoAnim).intercept { chain ->
                    val targetView = chain.getArg(0) as? View
                    if (targetView != null && multiExpandCardSet.containsKey(targetView)) {
                        return@intercept null
                    }
                    if (targetView != null && isCurrentlyActiveLeading(targetView)) {
                        runCatching { animSmallChangedNoAnim.invoke(chain.thisObject, targetView) }
                            .onFailure { reportFailure("animHiddenChangedNoAnim", it) }
                        return@intercept null
                    }
                    chain.proceed()
                }

                handles += hook(handleEvent).intercept { chain ->
                    val event = chain.getArg(0)
                    val owner = chain.thisObject
                    val root = owner?.call("getWindowView") as? FrameLayout
                    if (owner != null && root != null && event != null && multiExpandCards[root] != null) {
                        if (shouldExitStackOnEvent(event, owner)) {
                            exitMultiExpandStack(owner, root, animate = !eventConfigChangedClass.isInstance(event))
                        }
                    }
                    val original = chain.proceed()
                    if (owner != null && root != null) {
                        coordinators[root] = WeakReference(owner)
                        islandWindow = WeakReference(root)
                        if (multiExpandCards[root] == null) {
                            runCatching { syncLeadingSmall(owner, root) }
                                .onFailure { reportFailure("syncLeadingSmall", it) }
                        }
                    }
                    original
                }

                handles += hook(finalizeAnimFinished).intercept { chain ->
                    val original = chain.proceed()
                    val owner = chain.thisObject ?: return@intercept original
                    val root = owner.call("getWindowView") as? FrameLayout ?: return@intercept original
                    coordinators[root] = WeakReference(owner)
                    pruneExpiredOverrides()
                    if (multiExpandCards[root] != null) {
                        expandedStateFlowField?.let { setFlowValue(it, owner, true) }
                        invokeUpdatePassWindowBlur(root, true)
                    } else {
                        runCatching { syncLeadingSmall(owner, root) }
                            .onFailure { reportFailure("finalizeSync", it) }
                    }
                    original
                }

                handles += hook(gestureOnPress).intercept { chain ->
                    val targetView = chain.getArg(0) as? View
                    if (targetView != null && multiExpandCardSet.containsKey(targetView)) {
                        return@intercept null
                    }
                    if (targetView != null && isCurrentlyActiveLeading(targetView)) {
                        runCatching { gestureOnPressSmall.invoke(chain.thisObject, targetView) }
                            .onFailure { reportFailure("gestureOnPress", it) }
                        return@intercept null
                    }
                    chain.proceed()
                }

                handles += hook(gestureResetPress).intercept { chain ->
                    val targetView = chain.getArg(0) as? View
                    if (targetView != null && multiExpandCardSet.containsKey(targetView)) {
                        return@intercept null
                    }
                    if (targetView != null && isCurrentlyActiveLeading(targetView)) {
                        runCatching { gestureResetPressSmall.invoke(chain.thisObject) }
                            .onFailure { reportFailure("gestureResetPress", it) }
                        return@intercept null
                    }
                    chain.proceed()
                }

                handles += hook(tiOnIntercept).intercept { chain ->
                    val interactor = chain.thisObject!!
                    val motion = chain.getArg(0) as? MotionEvent ?: return@intercept chain.proceed()
                    val action = motion.actionMasked
                    val root = tiWindowView.get(interactor) as? FrameLayout
                    val stackEntries = root?.let { multiExpandCards[it] }
                    if (root != null && stackEntries != null) {
                        val owner = resolveLazy(tiEventCoordinator.get(interactor))
                        when (action) {
                            MotionEvent.ACTION_DOWN -> {
                                val hit = hitTestStackCard(stackEntries, motion.x, motion.y)
                                if (hit == null) {
                                    downInStackCard.remove(interactor)
                                    downInStackSeekBar.remove(interactor)
                                    if (owner != null) exitMultiExpandStack(owner, root, animate = true)
                                    return@intercept java.lang.Boolean.TRUE
                                }
                                // Elevate the touched card to top Z and unlock child touches so interactive
                                // controls (media buttons, seekbar, stop recording, action buttons) receive
                                // events directly without being stolen by overlapping sibling containers.
                                stackEntries.forEachIndexed { idx, entry ->
                                    entry.bgView?.z = if (entry === hit) 2.6f else 2.5f - idx * 0.05f
                                }
                                runCatching { setBlockChildrenTouch.invoke(hit.view, false) }
                                tiInitX.setFloat(interactor, motion.x)
                                tiInitY.setFloat(interactor, motion.y)
                                tiInitRawY.setFloat(interactor, motion.rawY)
                                tiIntercepted.set(interactor, null)
                                downInStackCard[interactor] = WeakReference(hit.view)
                                val sysCtx = tiSysUiContext.get(interactor) as? Context
                                val inSeekBar = sysCtx != null && runCatching {
                                    windowDownInMedia.invoke(root, sysCtx, motion.x, motion.y, hit.view, true) == true
                                }.getOrDefault(false)
                                downInStackSeekBar[interactor] = inSeekBar
                                return@intercept null
                            }

                            MotionEvent.ACTION_MOVE -> {
                                if (downInStackCard[interactor]?.get() != null &&
                                    downInStackSeekBar[interactor] != true &&
                                    tiIntercepted.get(interactor) == null
                                ) {
                                    val dx = motion.x - tiInitX.getFloat(interactor)
                                    val dy = motion.y - tiInitY.getFloat(interactor)
                                    val slop = readTouchInt(tiTouchConstants.get(interactor), "getTouchSlop")
                                    if (-dy > slop && abs(dy) > abs(dx)) {
                                        tiIntercepted.set(interactor, java.lang.Boolean.TRUE)
                                        return@intercept java.lang.Boolean.TRUE
                                    }
                                }
                                return@intercept null
                            }

                            MotionEvent.ACTION_CANCEL -> {
                                downInStackCard.remove(interactor)
                                downInStackSeekBar.remove(interactor)
                                return@intercept null
                            }

                            else -> return@intercept null
                        }
                    }

                    val result = chain.proceed()
                    if (root == null) return@intercept result
                    val leading = activeLeading[root]?.get()
                    if (action == MotionEvent.ACTION_DOWN) {
                        val hit = leading != null &&
                            !tiDownShowOnce.getBoolean(interactor) &&
                            !tiDownExpanded.getBoolean(interactor) &&
                            !tiDownBig.getBoolean(interactor) &&
                            !tiDownSmall.getBoolean(interactor) &&
                            leadingTouchRect(root, leading)?.contains(motion.x.roundToInt(), motion.y.roundToInt()) == true
                        downInLeading[interactor] = hit
                        if (hit) {
                            runCatching {
                                loadCardImage(leading)
                                val wvc = tiWindowViewController.get(interactor)
                                if (wvc?.call("windowAnimating") != true) {
                                    invokeOnPressAnim(tiAnimController.get(interactor), leading)
                                }
                            }.onFailure { reportFailure("leadingDown", it) }
                        }
                        return@intercept result
                    }

                    if (downInLeading[interactor] != true) return@intercept result
                    if (action == MotionEvent.ACTION_MOVE && leading != null &&
                        tiIntercepted.get(interactor) == null
                    ) {
                        val dx = motion.x - tiInitX.getFloat(interactor)
                        val dy = motion.y - tiInitY.getFloat(interactor)
                        val absX = abs(dx)
                        val absY = abs(dy)
                        val slop = readTouchInt(tiTouchConstants.get(interactor), "getTouchSlop")
                        if (absX > slop || absY > slop) {
                            val horizontal = absX > absY
                            tiIntercepted.set(interactor, horizontal)
                            tiDirection.set(interactor, if (dx > 0f) directionRight else directionLeft)
                            if (horizontal) {
                                runCatching { resetPressAnim.invoke(tiAnimController.get(interactor), leading) }
                                return@intercept java.lang.Boolean.TRUE
                            }
                        }
                    } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                        if (leading != null) {
                            runCatching {
                                resetPressAnim.invoke(tiAnimController.get(interactor), leading)
                                root.call("cancelLongPressRunnable", leading)
                            }
                        }
                        if (action == MotionEvent.ACTION_CANCEL) {
                            downInLeading.remove(interactor)
                        }
                    }
                    result
                }

                handles += hook(tiOnTouch).intercept { chain ->
                    val interactor = chain.thisObject!!
                    val motion = chain.getArg(0) as? MotionEvent ?: return@intercept chain.proceed()
                    val root = tiWindowView.get(interactor) as? FrameLayout
                    if (root != null && multiExpandCards[root] != null) {
                        if (motion.actionMasked == MotionEvent.ACTION_UP && downInStackCard[interactor]?.get() != null) {
                            val dy = motion.y - tiInitY.getFloat(interactor)
                            val threshold = readTouchInt(tiTouchConstants.get(interactor), "getSwipeThreshold")
                            if (-dy > threshold) {
                                val owner = resolveLazy(tiEventCoordinator.get(interactor))
                                if (owner != null) exitMultiExpandStack(owner, root, animate = true)
                                downInStackCard.remove(interactor)
                                downInStackSeekBar.remove(interactor)
                                return@intercept java.lang.Boolean.TRUE
                            }
                        }
                        if (motion.actionMasked == MotionEvent.ACTION_CANCEL) {
                            downInStackCard.remove(interactor)
                            downInStackSeekBar.remove(interactor)
                        }
                        return@intercept java.lang.Boolean.FALSE
                    }

                    if (downInLeading[interactor] != true) return@intercept chain.proceed()
                    if (motion.actionMasked == MotionEvent.ACTION_UP &&
                        tiIntercepted.get(interactor) == java.lang.Boolean.TRUE &&
                        !tiDownDefault.getBoolean(interactor)
                    ) {
                        val dx = motion.x - tiInitX.getFloat(interactor)
                        val threshold = readTouchInt(tiTouchConstants.get(interactor), "getSwipeThreshold")
                        if (abs(dx) > threshold && root != null) {
                            val wState = tiWindowState.get(interactor)
                            val wvc = tiWindowViewController.get(interactor)
                            val canSwipe = root.call("isTempShowBigIslandToBeRemoved") != true &&
                                wState?.call("isTinyScreen") != true &&
                                wState?.call("canSwipe") == true &&
                                wvc?.call("windowAnimating") != true
                            if (canSwipe) {
                                val owner = resolveLazy(tiEventCoordinator.get(interactor))
                                val swipeEvent = if (root.call("isSwipeTowardsSmallIsland", dx) == true) {
                                    swipeRightEvent
                                } else {
                                    swipeLeftEvent
                                }
                                if (owner != null) dispatchEvent.invoke(owner, swipeEvent, null)
                                downInLeading.remove(interactor)
                                return@intercept java.lang.Boolean.TRUE
                            }
                        }
                    }
                    val result = chain.proceed()
                    if (motion.actionMasked == MotionEvent.ACTION_CANCEL) {
                        downInLeading.remove(interactor)
                    }
                    result
                }

                handles += hook(tiPerformClick).intercept { chain ->
                    val interactor = chain.thisObject!!
                    val root = tiWindowView.get(interactor) as? FrameLayout
                    if (root != null && multiExpandCards[root] != null) {
                        val card = downInStackCard.remove(interactor)?.get()
                        downInStackSeekBar.remove(interactor)
                        if (card != null) {
                            val originalState = baseStateField.get(card)
                            runCatching {
                                baseStateField.set(card, expandedStateCtor.newInstance())
                                card.call("onIslandClick")
                            }.onFailure { reportFailure("stackCardClick", it) }
                            baseStateField.set(card, originalState)
                            val owner = resolveLazy(tiEventCoordinator.get(interactor))
                            if (owner != null) exitMultiExpandStack(owner, root, animate = true)
                        }
                        return@intercept null
                    }
                    if (downInLeading[interactor] != true) return@intercept chain.proceed()
                    downInLeading.remove(interactor)
                    val target = root?.let { activeLeading[it]?.get() } ?: return@intercept null
                    val owner = resolveLazy(tiEventCoordinator.get(interactor)) ?: return@intercept null
                    runCatching { openLeading(owner, root, target) }.onFailure { reportFailure("openLeading", it) }
                    null
                }

                handles += hook(tiPerformPressed).intercept { chain ->
                    val interactor = chain.thisObject!!
                    val root = tiWindowView.get(interactor) as? FrameLayout
                    if (root != null && multiExpandCards[root] != null) return@intercept null
                    if (downInLeading[interactor] != true) return@intercept chain.proceed()
                    val leading = root?.let { activeLeading[it]?.get() } ?: return@intercept null
                    val pressed = chain.getArg(0) as Boolean
                    runCatching {
                        val anim = tiAnimController.get(interactor)
                        if (pressed) invokeOnPressAnim(anim, leading) else resetPressAnim.invoke(anim, leading)
                    }
                    null
                }
            } catch (error: Throwable) {
                sharedHooksInstalled = false
                handles.asReversed().forEach { runCatching { it.unhook() } }
                throw error
            }
        }

        private fun shouldExitStackOnEvent(event: Any, owner: Any): Boolean {
            if (eventConfigChangedClass.isInstance(event) ||
                eventDeletedClass.isInstance(event) ||
                eventSwipeLeftClass.isInstance(event) ||
                eventSwipeRightClass.isInstance(event) ||
                eventAddClass.isInstance(event)
            ) return true
            if (eventTempHiddenClass.isInstance(event)) {
                return runCatching {
                    owner.call("getWindowState")?.call("getTempHidden")?.call("getValue") == true
                }.getOrDefault(false)
            }
            if (eventPanelExpandedClass.isInstance(event)) {
                return runCatching {
                    ((event.call("getBlurRatio") as? Number)?.toFloat() ?: 0f) > 0.05f
                }.getOrDefault(false)
            }
            return false
        }

        private fun enterMultiExpandStack(owner: Any, root: FrameLayout): Boolean {
            if (multiExpandCards[root] != null) return true
            ensureMultiExpandHooksInstalled()
            coordinators[root] = WeakReference(owner)
            val candidates = mutableListOf<Pair<View, OriginRole>>()
            val seenKeys = mutableSetOf<String>()

            fun addIfEligible(view: View?, role: OriginRole) {
                if (view == null || !view.isAttachedToWindow) return
                if (isTempHidden.invoke(owner, view) == true) return
                val key = view.call("getIslandKey") as? String ?: return
                if (!seenKeys.add(key)) return
                val data = view.call("getCurrentIslandData") ?: return
                val expandedView = view.call("getExpandedView") as? View ?: return
                val hasContent = data.call("getView") != null ||
                    (expandedView is ViewGroup && expandedView.childCount > 0)
                if (!hasContent) return
                candidates += view to role
            }

            val alreadyExpanded = root.call("getCurrentExpandedState") as? View
            val big = root.call("getCurrentBigIslandState") as? View
            val small = root.call("getCurrentSmallIslandState") as? View
            val leading = activeLeading[root]?.get()
            // Keep any already-expanded card pinned at the top and arrange all remaining islands below it.
            addIfEligible(alreadyExpanded, OriginRole.ALREADY_EXPANDED)
            addIfEligible(big, OriginRole.BIG)
            addIfEligible(small, OriginRole.TRAILING_SMALL)
            (hiddenListField.get(owner) as? List<*>)?.forEach { item ->
                if (item is View && !emptyStateClass.isInstance(item.call("getState"))) {
                    val role = if (item === leading) OriginRole.LEADING_SMALL else OriginRole.HIDDEN
                    addIfEligible(item, role)
                }
            }
            if (candidates.size < 2) return false

            val density = root.resources.displayMetrics.density
            val screenW = safeScreenWidth(root.context)
            val screenH = safeScreenHeight(root.context)
            val cardGap = (config.expandAllCardGapDp * density).roundToInt()
            val baseY = candidates.first().first.int("getExpandedViewY").takeIf { it > 0 }
                ?: (48 * density).roundToInt()
            val maxBottom = screenH - (24 * density).roundToInt()

            val entries = mutableListOf<StackCardEntry>()
            var cursorY = baseY
            for ((card, role) in candidates) {
                val width = card.int("getExpandedViewWidth").takeIf { it > 0 }
                    ?: (screenW - (24 * density).roundToInt())
                val rawHeight = card.int("getExpandedViewHeight")
                val expandedChild = card.call("getExpandedView") as? View
                val height = when {
                    rawHeight > 0 -> rawHeight
                    expandedChild != null && expandedChild.height > 0 -> expandedChild.height
                    expandedChild != null && expandedChild.measuredHeight > 0 -> expandedChild.measuredHeight
                    else -> (140 * density).roundToInt()
                }
                val marginH = card.int("getExpandedViewMarginHorizontal").takeIf { it > 0 }
                    ?: ((screenW - width) / 2).coerceAtLeast(0)
                val cardNativeY = card.int("getExpandedViewY").takeIf { it > 0 } ?: baseY
                if (entries.size >= 2 && cursorY + height > maxBottom) break
                val bgView = card.call("getBackgroundView") as? View
                entries += StackCardEntry(
                    view = card,
                    bgView = bgView,
                    targetY = cursorY,
                    offsetY = cursorY - cardNativeY,
                    width = width,
                    height = height,
                    marginH = marginH,
                    originRole = role,
                )
                cursorY += height + cardGap
            }
            if (entries.size < 2) return false

            runCatching { root.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS) }

            val animCtrl = owner.call("getAnimationController")
            // Bounce an already-expanded card smoothly back from 0.95x long-press scale before locking gestures.
            if (alreadyExpanded != null && animCtrl != null) {
                runCatching { resetPressAnim.invoke(animCtrl, alreadyExpanded) }
            }

            val stackBottom = entries.last().let { it.targetY + it.height }
            val entryViews = entries.mapTo(mutableSetOf()) { it.view }
            multiExpandCards[root] = entries
            multiExpandBottom[root] = stackBottom
            multiExpandCollapsing.remove(root)
            entries.forEach { multiExpandCardSet[it.view] = it }

            moveClock(root, 0, animate = true)

            // Hide any extra collapsed islands that did not fit into the stack.
            (hiddenListField.get(owner) as? List<*>)?.forEach { item ->
                if (item is View && item !in entryViews && item.isAttachedToWindow) {
                    item.visibility = View.INVISIBLE
                    (item.call("getBackgroundView") as? View)?.visibility = View.INVISIBLE
                }
            }
            if (leading != null && leading !in entryViews) {
                leading.visibility = View.INVISIBLE
                (leading.call("getBackgroundView") as? View)?.visibility = View.INVISIBLE
            }

            val isLight = root.call("isLight") == true
            val now = System.currentTimeMillis()
            suppressingHeadsUpLocation.set(true)
            try {
                entries.forEachIndexed { index, entry ->
                    val card = entry.view
                    val bgView = entry.bgView
                    if (entry.originRole == OriginRole.ALREADY_EXPANDED) {
                        runCatching { setBlockChildrenTouch.invoke(card, false) }
                        card.visibility = View.VISIBLE
                        bgView?.visibility = View.VISIBLE
                        if (bgView != null) {
                            bgView.z = 2.5f - index * 0.05f
                            bgView.animate().cancel()
                            bgView.translationY = entry.offsetY.toFloat()
                        }
                        return@forEachIndexed
                    }
                    loadCardImage(card)
                    runCatching { setBlockChildrenTouch.invoke(card, false) }
                    card.visibility = View.VISIBLE
                    bgView?.visibility = View.VISIBLE
                    (card.call("getExpandedView") as? View)?.visibility = View.VISIBLE
                    (card.call("getMiniBar") as? View)?.visibility = View.GONE
                    val highlightColor = readHighlightColor(card)
                    updateDarkLightMode.invoke(card, expandedStateCtor.newInstance(), highlightColor, isLight, false)
                    if (entry.originRole == OriginRole.LEADING_SMALL) {
                        leadingCoordOverride[card] = now + COORD_OVERRIDE_TTL_MS
                    }
                    val animator = animCtrl?.let { getAnimator.invoke(it, card) }
                    if (animator != null) {
                        when (entry.originRole) {
                            OriginRole.ALREADY_EXPANDED -> Unit
                            OriginRole.BIG -> animBigToExpanded.invoke(animator, card)
                            OriginRole.TRAILING_SMALL, OriginRole.LEADING_SMALL -> animSmallToExpanded.invoke(animator, card)
                            OriginRole.HIDDEN -> animInitToExpanded.invoke(animator, card)
                        }
                    }
                    // Apply drop shadow after the expanded round-rect outline is active so MiShadow never
                    // renders rectangular edges against a collapsed custom-path outline.
                    card.post {
                        if (multiExpandCardSet.containsKey(card) && card.isAttachedToWindow) {
                            runCatching { card.call("showShadowNoANim") }
                        }
                    }
                    // Apply decreasing Z-order after starting animation because getExpandedAnimState resets Z = 2f.
                    if (bgView != null) {
                        bgView.z = 2.5f - index * 0.05f
                        bgView.animate().cancel()
                        bgView.animate()
                            .translationY(entry.offsetY.toFloat())
                            .setDuration(STACK_EXPAND_ANIM_MS)
                            .setStartDelay(index * STACK_EXPAND_STAGGER_MS)
                            .setInterpolator(stackInterpolator)
                            .start()
                    }
                }
            } finally {
                suppressingHeadsUpLocation.remove()
            }

            setUserExpanded.invoke(owner, true)
            expandedStateFlowField?.let { setFlowValue(it, owner, true) }
            invokeUpdatePassWindowBlur(root, true)
            val padMargin = runCatching { entries.first().view.int("getPadMultiNotificationMargin") }.getOrDefault(0)
            notifyHeadsUpLocation(owner, isExpand = true, islandBottom = stackBottom + padMargin)
            val targetWindowH = (stackBottom + (EXPAND_STACK_WINDOW_PADDING_DP * density).roundToInt()).coerceAtMost(screenH)
            setFlowValue(stateFlowField, owner, targetWindowH)
            setFlowValue(islandRegionFlowField, owner, Region())
            setFlowValue(expandedRegionFlowField, owner, buildStackRegion(entries))
            runCatching { owner.call("updateTouchRegion") }
            return true
        }

        private fun exitMultiExpandStack(
            owner: Any,
            root: FrameLayout,
            animate: Boolean,
            collapseRealExpanded: Boolean = true,
        ) {
            val entries = multiExpandCards.remove(root) ?: return
            entries.forEach { multiExpandCardSet.remove(it.view) }
            multiExpandBottom.remove(root)
            multiExpandCollapsing[root] = true

            val animCtrl = owner.call("getAnimationController")
            val realExpanded = root.call("getCurrentExpandedState") as? View
            val bigCurrent = root.call("getCurrentBigIslandState") as? View
            val smallCurrent = root.call("getCurrentSmallIslandState") as? View
            val leadingCurrent = activeLeading[root]?.get()
            val isLight = root.call("isLight") == true

            suppressingHeadsUpLocation.set(true)
            try {
                entries.forEach { entry ->
                    val card = entry.view
                    val bgView = entry.bgView
                    if (bgView != null) {
                        bgView.animate().cancel()
                        if (animate && card !== realExpanded) {
                            bgView.animate()
                                .translationY(0f)
                                .setDuration(STACK_COLLAPSE_ANIM_MS)
                                .setInterpolator(stackInterpolator)
                                .start()
                        } else {
                            bgView.translationY = 0f
                        }
                    }
                    if (card === realExpanded) {
                        bgView?.z = 2.0f
                        return@forEach
                    }
                    runCatching { setBlockChildrenTouch.invoke(card, true) }
                    runCatching { card.call("clearShadow") }
                    if (!card.isAttachedToWindow) return@forEach
                    val animator = animCtrl?.let { getAnimator.invoke(it, card) }
                    if (animator != null) {
                        when {
                            card === bigCurrent -> {
                                if (animate) animExpandedToBig.invoke(animator, card)
                                else animExpandedToBigNoAnim.invoke(animator, card)
                            }
                            card === smallCurrent || card === leadingCurrent -> {
                                if (card === leadingCurrent) {
                                    leadingCoordOverride[card] = System.currentTimeMillis() + COORD_OVERRIDE_TTL_MS
                                }
                                if (animate) animExpandedToSmall.invoke(animator, card)
                                else animExpandedToSmallNoAnim.invoke(animator, card)
                            }
                            else -> {
                                if (animate) animExpandedToHidden.invoke(animator, card, false)
                                else animExpandedToHiddenNoAnim.invoke(animator, card)
                            }
                        }
                    }
                    val realState = if (card === leadingCurrent) smallStateCtor.newInstance() else card.call("getState")
                    if (realState != null) {
                        runCatching {
                            updateDarkLightMode.invoke(card, realState, readHighlightColor(card), isLight, false)
                        }
                    }
                }
            } finally {
                suppressingHeadsUpLocation.remove()
            }

            if (realExpanded != null) {
                multiExpandCollapsing.remove(root)
                if (collapseRealExpanded) {
                    runCatching { windowCollapse.invoke(root, "multi_expand_exit") }
                }
                return
            }

            setUserExpanded.invoke(owner, false)
            expandedStateFlowField?.let { setFlowValue(it, owner, false) }
            invokeUpdatePassWindowBlur(root, false)
            // Explicitly reset SystemUI's MiuiHeadsUpPolicy (isExpand=false) because MIUI's stock
            // calcExpandedToBigParams skips resetting heads-up location when ExpandedStateHandler was unused.
            val collapsedBottom = runCatching {
                if (bigCurrent != null) {
                    bigCurrent.int("getIslandViewMarginTop") +
                        bigCurrent.int("getIslandViewHeight") +
                        bigCurrent.int("getHeadsUpStatusBarPadding")
                } else {
                    0
                }
            }.getOrDefault(0)
            notifyHeadsUpLocation(owner, isExpand = false, islandBottom = collapsedBottom)
            runCatching { syncLeadingSmall(owner, root) }
            runCatching {
                setFlowValue(islandRegionFlowField, owner, computeIslandRegion.invoke(owner) as? Region ?: Region())
                setFlowValue(expandedRegionFlowField, owner, computeExpandedViewRegion.invoke(owner) as? Region ?: Region())
                owner.call("updateTouchRegion")
            }

            val finishCleanup = Runnable {
                multiExpandCollapsing.remove(root)
                runCatching { updateWindowHeight.invoke(owner) }
                if (multiExpandCards[root] == null && root.call("getCurrentExpandedState") == null) {
                    notifyHeadsUpLocation(owner, isExpand = false, islandBottom = collapsedBottom)
                }
            }
            if (animate) {
                mainHandler.postDelayed(finishCleanup, STACK_CLEANUP_DELAY_MS)
            } else {
                finishCleanup.run()
            }
        }

        private fun notifyHeadsUpLocation(owner: Any, isExpand: Boolean, islandBottom: Int) {
            runCatching {
                val listener = owner.call("getDynamicIslandViewChangedListener") ?: return@runCatching
                val bundle = Bundle().apply {
                    putString("action_key", "action_location_changed_for_heads_up")
                    putBoolean("extra_is_expand", isExpand)
                    putInt("extra_island_bottom", islandBottom)
                }
                listener.call("onIslandViewChanged", bundle)
            }.onFailure { reportFailure("notifyHeadsUpLocation", it) }
        }

        private fun hitTestStackCard(entries: List<StackCardEntry>, x: Float, y: Float): StackCardEntry? {
            val ix = x.roundToInt()
            val iy = y.roundToInt()
            return entries.firstOrNull { entry ->
                ix >= entry.marginH && ix <= entry.marginH + entry.width &&
                    iy >= entry.targetY && iy <= entry.targetY + entry.height
            }
        }

        private fun buildStackRegion(entries: List<StackCardEntry>): Region {
            val region = Region()
            for (entry in entries) {
                region.op(
                    Rect(entry.marginH, entry.targetY, entry.marginH + entry.width, entry.targetY + entry.height),
                    Region.Op.UNION,
                )
            }
            return region
        }

        private fun loadCardImage(card: View) {
            runCatching {
                card.call("getController")?.let { ctrl ->
                    ctrl.javaClass.methods.firstOrNull {
                        it.name == "loadImage" && it.parameterTypes.size == 2
                    }?.invoke(ctrl, card, card.call("getCurrentIslandData"))
                }
            }
        }

        private fun resyncAll(forceWidthRefresh: Boolean = false) {
            val snapshot = coordinators.entries.mapNotNull { (root, ref) ->
                val owner = ref.get() ?: return@mapNotNull null
                root to owner
            }
            for ((root, owner) in snapshot) {
                if (!root.isAttachedToWindow) continue
                runCatching {
                    if (multiExpandCards[root] != null) return@runCatching
                    if (forceWidthRefresh) {
                        val main = root.call("getCurrentBigIslandState") as? View
                        if (main != null) {
                            lastLayoutEval.remove(main)
                            main.call("updateBigIslandViewWidth")
                        }
                    }
                    syncLeadingSmall(owner, root)
                }.onFailure { reportFailure("resyncAll", it) }
            }
        }

        private fun isPhoneActiveForExpand(root: FrameLayout, owner: Any): Boolean {
            if (isTablet.invoke(commonInstance) == true) return false
            if (isFoldLarge.invoke(foldUtilsInstance, root) == true) return false
            if (root.resources.configuration.orientation != Configuration.ORIENTATION_PORTRAIT) return false
            if (owner.call("isTinyScreen") == true || owner.call("getKeyguardShowing") == true) return false
            if (owner.call("getInConfigRebuild") == true) return false
            if (owner.call("getShowOnceIslandHandler")?.call("getCurrent") != null) return false
            if (owner.call("getBigIslandStateHandler")?.call("getCurrentTempShow") != null) return false
            return true
        }

        private fun isPhoneActive(root: FrameLayout, owner: Any): Boolean {
            if (!config.enabled) return false
            if (!isPhoneActiveForExpand(root, owner)) return false
            if (root.call("getCurrentExpandedState") != null) return false
            return true
        }

        private fun candidate(root: FrameLayout, owner: Any): View? {
            if (!isPhoneActive(root, owner)) return null
            val main = root.call("getCurrentBigIslandState") as? View ?: return null
            val first = root.call("getCurrentSmallIslandState") as? View ?: return null
            if (!main.isAttachedToWindow || !first.isAttachedToWindow ||
                isTempHidden.invoke(owner, main) == true || isTempHidden.invoke(owner, first) == true
            ) return null

            val mainKey = main.call("getIslandKey")
            val firstKey = first.call("getIslandKey")
            return (hiddenListField.get(owner) as? List<*>)?.firstOrNull { item ->
                item is View && item !== main && item !== first && item.isAttachedToWindow &&
                    hiddenClass.isInstance(item.call("getState")) &&
                    !emptyStateClass.isInstance(item.call("getState")) &&
                    item.call("getIslandKey").let { key ->
                        key != null && key != mainKey && key != firstKey
                    } &&
                    isTempHidden.invoke(owner, item) == false
            } as? View
        }

        private fun buildReservation(root: FrameLayout, main: View, leading: View): ThreeIslandReservation? {
            val rtl = isRtl.invoke(null, root.context) == true
            val clock = clockSpace(root, rtl)
            val clockEdge = clock?.innerEdge
                ?: main.float("getClockWidth").takeIf { it > 0f }?.let { ceil(it).toInt() }
                ?: return null
            val clockTravel = clock?.travel ?: 0
            val batteryEdge = main.float("getBatteryWidth").takeIf { it > 0f }?.let { ceil(it).toInt() } ?: 0
            val density = root.resources.displayMetrics.density
            val smallWidth = leading.int("getSmallIslandViewWidth").takeIf { it > 0 }
                ?: (root.call("getCurrentSmallIslandState") as? View)?.int("getSmallIslandViewWidth")
                ?: return null
            return ThreeIslandReservation(
                mainRef = WeakReference(main),
                clockEdge = clockEdge,
                clockMaxTravel = clockTravel,
                batteryEdge = batteryEdge,
                smallWidth = smallWidth,
                density = density,
            )
        }

        private fun computeLayoutFromParams(
            helper: Any,
            input: Any,
            reservation: ThreeIslandReservation,
        ): ThreeIslandLayout? {
            val screenWidth = input.int("getScreenWidth")
            val cutoutWidth = input.int("getCutoutWidth")
            val areaLeftRaw = input.int("getBigIslandAreaLeftWidth")
            val areaRightRaw = input.int("getBigIslandAreaRightWidth")
            val space = input.int("getSpace")
            val rtl = input.call("isRtl") == true
            val configuredMin = helper.int("getBigIslandMinWidth")
            val stockMin = (ISLAND_BIG_WIDTH_DEFAULT * reservation.density).roundToInt()
            val compactMin = (COMPACT_MIN_BIG_DP * reservation.density).roundToInt()
            val compactMinSide = (COMPACT_MIN_SIDE_DP * reservation.density).roundToInt()
            val clockGap = (CLOCK_GAP_DP * reservation.density).roundToInt()
            return computeThreeIslandLayout(
                screenWidth = screenWidth,
                cutoutWidth = cutoutWidth,
                areaLeftRaw = areaLeftRaw,
                areaRightRaw = areaRightRaw,
                smallWidth = reservation.smallWidth,
                space = space,
                configuredMinBigWidth = configuredMin,
                stockMinBigWidth = stockMin,
                compactMinBigWidth = maxOf(compactMin, cutoutWidth + compactMinSide * 2),
                clockEdge = reservation.clockEdge,
                clockMaxTravel = reservation.clockMaxTravel,
                clockGap = clockGap,
                batteryEdge = reservation.batteryEdge,
                rtl = rtl,
            )
        }

        private fun syncLeadingSmall(owner: Any, root: FrameLayout) {
            if (multiExpandCards[root] != null) {
                moveClock(root, 0, animate = true)
                return
            }
            if (syncing.get() == true) return
            syncing.set(true)
            try {
                val main = root.call("getCurrentBigIslandState") as? View
                val previous = activeLeading[root]?.get()
                var next = if (config.enabled) candidate(root, owner) else null
                val animating = owner.call("getWindowAnimRunning") == true || owner.call("getSwiping") == true

                var neededClockShift = 0
                if (main != null && next != null) {
                    val newRes = buildReservation(root, main, next)
                    if (newRes == null) {
                        next = null
                    } else {
                        val eval = lastLayoutEval[main]
                        if (eval == null || eval.reservation != newRes) {
                            if (!animating) scheduleWidthUpdate(root, main)
                            // Wait for updateBigIslandViewWidth to compute the centered 3-island layout.
                            if (eval?.layout == null) return
                            neededClockShift = eval.layout.clockShift
                        } else if (eval.layout == null) {
                            next = null
                        } else {
                            neededClockShift = eval.layout.clockShift
                        }
                    }
                } else if (main != null && lastLayoutEval.remove(main) != null) {
                    if (!animating) scheduleWidthUpdate(root, main)
                }

                val rtl = isRtl.invoke(null, root.context) == true
                moveClock(root, if (next == null) 0 else if (rtl) neededClockShift else -neededClockShift, animate = !animating)

                val animCtrl = owner.call("getAnimationController")
                var regionDirty = false

                if (previous != null && previous !== next) {
                    activeLeading.remove(root)
                    lastLeadingX.remove(root)
                    regionDirty = true
                    if (previous.isAttachedToWindow && hiddenClass.isInstance(previous.call("getState"))) {
                        leadingCoordOverride[previous] = System.currentTimeMillis() + COORD_OVERRIDE_TTL_MS
                        val animator = animCtrl?.let { getAnimator.invoke(it, previous) }
                        if (animator != null) {
                            val tempHidden = isTempHidden.invoke(owner, previous) == true
                            if (tempHidden || owner.call("getKeyguardShowing") == true) {
                                animSmallToHiddenNoAnim.invoke(animator, previous)
                            } else {
                                animSmallToHidden.invoke(animator, previous, false)
                            }
                        }
                        previous.call("getBackgroundView")?.call("alphaAnimation", 0f)
                    }
                }

                if (next != null && main != null) {
                    val targetLeadingX = leadingSmallX(root, next)
                    val prevLeadingX = lastLeadingX[root]
                    val bgView = next.call("getBackgroundView") as? View
                    if (next !== previous) {
                        activeLeading[root] = WeakReference(next)
                        leadingCoordOverride.remove(next)
                        pendingExpandFromLeading.remove(next)
                        regionDirty = true
                        if (animCtrl != null) {
                            showSmallIsland.invoke(animCtrl, next)
                        }
                        next.visibility = View.VISIBLE
                        bgView?.visibility = View.VISIBLE
                        val highlightColor = readHighlightColor(next)
                        val isLight = root.call("isLight") == true
                        updateDarkLightMode.invoke(next, smallStateCtor.newInstance(), highlightColor, isLight, false)
                        val animator = animCtrl?.let { getAnimator.invoke(it, next) }
                        if (animator != null) {
                            val wasSmall = smallStateClass.isInstance(next.call("getLastState")) && next.alpha > 0.1f
                            if (wasSmall) {
                                animSmallChanged.invoke(animator, next)
                            } else {
                                animHiddenToSmall.invoke(animator, next)
                            }
                        }
                        if (targetLeadingX != null) lastLeadingX[root] = targetLeadingX
                    } else {
                        next.visibility = View.VISIBLE
                        bgView?.visibility = View.VISIBLE
                        (next.call("getSmallIslandView") as? View)?.let { small ->
                            if (small.visibility != View.VISIBLE) small.visibility = View.VISIBLE
                            if (small.alpha < 1f) small.alpha = 1f
                        }
                        if (targetLeadingX != null && targetLeadingX != prevLeadingX) {
                            lastLeadingX[root] = targetLeadingX
                            regionDirty = true
                            val animator = animCtrl?.let { getAnimator.invoke(it, next) }
                            if (animator != null) animSmallChanged.invoke(animator, next)
                        }
                    }
                }

                if (regionDirty) {
                    pushRegions(owner)
                }
            } finally {
                syncing.remove()
            }
        }

        private fun scheduleWidthUpdate(root: FrameLayout, main: View) {
            if (widthUpdatePending[root] == true) return
            widthUpdatePending[root] = true
            root.post {
                widthUpdatePending.remove(root)
                runCatching {
                    if (root.isAttachedToWindow && root.call("getCurrentBigIslandState") === main) {
                        main.call("updateBigIslandViewWidth")
                        coordinators[root]?.get()?.let { owner ->
                            syncLeadingSmall(owner, root)
                        }
                    }
                }.onFailure { reportFailure("scheduleWidthUpdate", it) }
            }
        }

        private fun pushRegions(owner: Any) {
            runCatching { owner.call("updateTouchRegion") }
            runCatching {
                val region = computeIslandRegion.invoke(owner) as? Region ?: return@runCatching
                setFlowValue(islandRegionFlowField, owner, region)
            }
        }

        private fun setFlowValue(field: Field, owner: Any, value: Any) {
            val flow = field.get(owner) ?: return
            val setter = flow.javaClass.methods.firstOrNull {
                (it.name == "setValue" || it.name == "i") && it.parameterTypes.size == 1
            } ?: flow.javaClass.declaredMethods.firstOrNull {
                it.returnType == Void.TYPE && it.parameterTypes.size == 1 && it.parameterTypes[0] == Any::class.java
            }?.apply { isAccessible = true }
            setter?.invoke(flow, value)
        }

        private fun invokeOnPressAnim(animCtrl: Any?, view: View) {
            val m = onPressAnim ?: return
            if (animCtrl == null) return
            if (m.parameterTypes.size == 1) {
                m.invoke(animCtrl, view)
            } else {
                m.invoke(animCtrl, view, false)
            }
        }

        private fun invokeUpdatePassWindowBlur(root: FrameLayout, enabled: Boolean) {
            val m = updatePassWindowBlurMethod ?: return
            runCatching {
                if (m.parameterTypes.size == 1) {
                    m.invoke(root, enabled)
                } else {
                    m.invoke(root, enabled, null)
                }
            }.onFailure { reportFailure("updatePassWindowBlur", it) }
        }

        private fun openLeading(owner: Any, root: FrameLayout, target: View) {
            val state = target.call("getState") ?: return
            val data = target.call("getCurrentIslandData") ?: return
            if (owner.call("getWindowAnimRunning") == true) return
            if (canClick.invoke(target, state) != true) return
            val extras = data.call("getExtras") as? Bundle
            val sbn = extras?.getParcelable("miui.sbn", StatusBarNotification::class.java)
            if (interceptDirectIntent.invoke(target, sbn) == true) return
            if (canExpand.invoke(
                    root, state.call("getExpanded") == true, data.call("getView"), data.call("getKey"),
                ) != true
            ) return
            clickedLeading.set(target)
            try {
                dispatchEvent.invoke(owner, clickEvent, target)
                if (root.call("getCurrentExpandedState") === target) {
                    setUserExpanded.invoke(owner, true)
                }
            } finally {
                clickedLeading.remove()
            }
        }

        private fun leadingSmallX(root: FrameLayout, leading: View): Int? {
            val main = root.call("getCurrentBigIslandState") as? View ?: return null
            val smallW = leading.int("getSmallIslandViewWidth")
            if (smallW <= 0) return null
            val rtl = isRtl.invoke(null, root.context) == true
            val bigX = main.int("getCurrentBigIslandX", java.lang.Boolean.TRUE)
            val bigW = main.int("getCurrentBigIslandWidth", java.lang.Boolean.TRUE)
            val space = main.int("getSpace")
            return if (rtl) bigX + bigW + space else bigX - space - smallW
        }

        private fun leadingTouchRect(root: FrameLayout, leading: View): Rect? {
            val main = root.call("getCurrentBigIslandState") as? View ?: return null
            val left = leadingSmallX(root, leading) ?: return null
            val width = leading.int("getSmallIslandViewWidth")
            val top = main.int("getIslandViewMarginTop")
            val height = maxOf(leading.int("getIslandViewHeight"), main.int("getIslandViewHeight"))
            if (width <= 0 || height <= 0) return null
            val density = root.resources.displayMetrics.density
            val padX = (TOUCH_PAD_X_DP * density).roundToInt()
            val padY = (TOUCH_PAD_Y_DP * density).roundToInt()
            val screenW = safeScreenWidth(root.context)
            return Rect(
                (left - padX).coerceAtLeast(0),
                (top - padY).coerceAtLeast(0),
                (left + width + padX).coerceAtMost(screenW),
                top + height + padY,
            )
        }

        private fun isCurrentlyActiveLeading(view: View): Boolean =
            activeLeading.values.any { it.get() === view }

        private fun isLeadingCoordActive(root: FrameLayout, view: View): Boolean {
            // Once MIUI promotes a hidden island to real SmallIsland (e.g. when the center big island
            // expands and the trailing small island becomes the new big island), immediately yield to
            // MIUI's native trailing small-island coordinate so it fills the right slot instead of
            // staying stranded on the left over the clock.
            val state = runCatching { view.call("getState") }.getOrNull()
            if (state != null && smallStateClass.isInstance(state)) {
                if (activeLeading[root]?.get() === view) {
                    activeLeading.remove(root)
                    lastLeadingX.remove(root)
                }
                leadingCoordOverride.remove(view)
                return false
            }
            if (activeLeading[root]?.get() === view) {
                if (root.call("getCurrentExpandedState") != null) return false
                return true
            }
            val expiry = leadingCoordOverride[view] ?: return false
            if (System.currentTimeMillis() <= expiry) return true
            leadingCoordOverride.remove(view)
            return false
        }

        private fun pruneExpiredOverrides() {
            val now = System.currentTimeMillis()
            val it = leadingCoordOverride.entries.iterator()
            while (it.hasNext()) {
                if (it.next().value < now) it.remove()
            }
        }

        private fun safeScreenWidth(context: Context): Int =
            runCatching { (getScreenWidthOld.invoke(islandUtilsInstance, context) as Number).toInt() }
                .getOrElse { context.resources.displayMetrics.widthPixels }

        private fun safeScreenHeight(context: Context): Int =
            runCatching { (getScreenHeightOld.invoke(islandUtilsInstance, context) as Number).toInt() }
                .getOrElse { context.resources.displayMetrics.heightPixels }

        private fun readHighlightColor(view: View): String? =
            runCatching { view.call("getHighlightColor")?.call("getValue") as? String }.getOrNull()

        private fun readTouchInt(repo: Any?, methodName: String): Int {
            if (repo == null) return 0
            return runCatching {
                (repo.call(methodName)?.call("getValue") as? Number)?.toInt() ?: 0
            }.getOrDefault(0)
        }

        private fun resolveLazy(value: Any?): Any? {
            if (value == null) return null
            return runCatching { value.javaClass.getMethod("get").invoke(value) }.getOrDefault(value)
        }

        private fun reportFailure(tag: String, error: Throwable) {
            if (!loggedFailures.add(tag)) return
            HookModuleLogger.log(module, Log.WARN, logTag, "Multiple small islands failure [$tag]", error)
        }

        private fun Class<*>.field(name: String): Field =
            getDeclaredField(name).apply { isAccessible = true }

        private fun Any.call(name: String): Any? {
            val type = javaClass
            val method = synchronized(methodCache) {
                methodCache.getOrPut(type) { mutableMapOf() }.getOrPut(name) { type.getMethod(name) }
            }
            return method.invoke(this)
        }

        private fun Any.call(name: String, arg: Any?): Any? {
            val type = javaClass
            val key = "$name#${arg?.javaClass?.name ?: "null"}"
            val method = synchronized(methodCache) {
                methodCache.getOrPut(type) { mutableMapOf() }.getOrPut(key) {
                    type.methods.first { m ->
                        m.name == name && m.parameterTypes.size == 1 &&
                            (arg == null || m.parameterTypes[0].isAssignableFrom(arg.javaClass) ||
                                (arg is Boolean && m.parameterTypes[0] == Boolean::class.javaPrimitiveType) ||
                                (arg is Float && m.parameterTypes[0] == Float::class.javaPrimitiveType) ||
                                (arg is Int && m.parameterTypes[0] == Int::class.javaPrimitiveType))
                    }
                }
            }
            return method.invoke(this, arg)
        }

        private fun Any.int(name: String): Int = (call(name) as Number).toInt()
        private fun Any.int(name: String, arg: Any): Int = (call(name, arg) as Number).toInt()
        private fun Any.float(name: String): Float = (call(name) as Number).toFloat()
    }

    private enum class OriginRole {
        ALREADY_EXPANDED,
        BIG,
        TRAILING_SMALL,
        LEADING_SMALL,
        HIDDEN,
    }

    private data class StackCardEntry(
        val view: View,
        val bgView: View?,
        val targetY: Int,
        val offsetY: Int,
        val width: Int,
        val height: Int,
        val marginH: Int,
        val originRole: OriginRole,
    )

    private companion object {
        const val ISLAND = "miui.systemui.dynamicisland"
        const val CLOCK_SAFE_EDGE_DP = 24f
        const val CLOCK_GAP_DP = 8f
        const val COMPACT_MIN_BIG_DP = 104f
        const val COMPACT_MIN_SIDE_DP = 20f
        const val TOUCH_PAD_X_DP = 6f
        const val TOUCH_PAD_Y_DP = 4f
        // Matches MIUI DynamicIslandConstants.EXPANDED_WINDOW_BOTTOM_MARGIN (130dp) so the bottom
        // card's 40dp-radius / 30dp-Y drop shadow fades out completely without hard window clipping.
        const val EXPAND_STACK_WINDOW_PADDING_DP = 130f
        const val CLOCK_SHIFT_ANIM_MS = 220L
        const val STACK_EXPAND_ANIM_MS = 300L
        const val STACK_EXPAND_STAGGER_MS = 25L
        const val STACK_COLLAPSE_ANIM_MS = 260L
        const val STACK_CLEANUP_DELAY_MS = 380L
        const val COORD_OVERRIDE_TTL_MS = 650L
    }

    private data class ClockSpace(val innerEdge: Int, val travel: Int)

    private data class ThreeIslandEval(
        val reservation: ThreeIslandReservation,
        val layout: ThreeIslandLayout?,
    )

    private data class ThreeIslandReservation(
        val mainRef: WeakReference<View>,
        val clockEdge: Int,
        val clockMaxTravel: Int,
        val batteryEdge: Int,
        val smallWidth: Int,
        val density: Float,
    ) {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is ThreeIslandReservation) return false
            return mainRef.get() === other.mainRef.get() &&
                clockEdge == other.clockEdge &&
                clockMaxTravel == other.clockMaxTravel &&
                batteryEdge == other.batteryEdge &&
                smallWidth == other.smallWidth &&
                density == other.density
        }

        override fun hashCode(): Int {
            var result = System.identityHashCode(mainRef.get())
            result = 31 * result + clockEdge
            result = 31 * result + clockMaxTravel
            result = 31 * result + batteryEdge
            result = 31 * result + smallWidth
            result = 31 * result + density.hashCode()
            return result
        }
    }
}

internal data class ThreeIslandLayout(
    val bigLeftWidth: Int,
    val bigRightWidth: Int,
    val bigWidth: Int,
    val bigX: Int,
    val clockShift: Int,
)

internal fun computeThreeIslandLayout(
    screenWidth: Int,
    cutoutWidth: Int,
    areaLeftRaw: Int,
    areaRightRaw: Int,
    smallWidth: Int,
    space: Int,
    configuredMinBigWidth: Int,
    stockMinBigWidth: Int,
    compactMinBigWidth: Int = minOf(configuredMinBigWidth, stockMinBigWidth),
    clockEdge: Int,
    clockMaxTravel: Int,
    clockGap: Int,
    batteryEdge: Int,
    rtl: Boolean,
): ThreeIslandLayout? {
    if (screenWidth <= 0 || smallWidth <= 0 || cutoutWidth < 0) return null
    val effectiveClockTravel = clockMaxTravel.coerceAtLeast(0)
    val halfScreen = screenWidth / 2
    val halfCutout = cutoutWidth / 2
    val trailingHalf = screenWidth - halfScreen
    val maxLeftNoShift = halfScreen - halfCutout - (clockEdge + clockGap + smallWidth + space)
    val maxLeftWithShift = maxLeftNoShift + effectiveClockTravel
    val maxRight = trailingHalf - halfCutout - (batteryEdge + smallWidth + space)
    val normalMinBigWidth = minOf(configuredMinBigWidth, stockMinBigWidth).coerceAtLeast(cutoutWidth)
    val minAllowedBigWidth = minOf(normalMinBigWidth, compactMinBigWidth).coerceAtLeast(cutoutWidth)
    val preferredMinBigWidth = configuredMinBigWidth.coerceAtLeast(normalMinBigWidth)

    if (maxLeftWithShift < 0 || maxRight < 0) return null
    if (maxLeftWithShift + cutoutWidth + maxRight < minAllowedBigWidth) return null

    // Balance adaptive big-island width with safe clock avoidance:
    // 1. Prefer full symmetric width when it fits without shifting the clock.
    // 2. When tighter, trim excess padding above content first, then shift the clock within
    //    effectiveClockTravel (preserving safe distance from the screen edge) and adaptively
    //    shrink the big island as needed so it never overlaps the clock.
    val contentSide = maxOf(areaLeftRaw, areaRightRaw)
    val preferredSide = maxOf(contentSide, ((preferredMinBigWidth - cutoutWidth).coerceAtLeast(0) + 1) / 2)
    val minSide = ((minAllowedBigWidth - cutoutWidth).coerceAtLeast(0) + 1) / 2
    val symMaxNoShift = minOf(maxLeftNoShift, maxRight)
    val symMaxSide = minOf(maxLeftWithShift, maxRight)
    val desiredSide = if (preferredSide <= symMaxNoShift) {
        preferredSide
    } else {
        maxOf(symMaxNoShift, contentSide, minSide).coerceAtMost(preferredSide)
    }
    var leftW: Int
    var rightW: Int
    if (symMaxSide >= minSide) {
        val side = desiredSide.coerceIn(minSide, symMaxSide)
        leftW = side
        rightW = side
    } else {
        leftW = desiredSide.coerceAtMost(maxLeftWithShift)
        rightW = desiredSide.coerceAtMost(maxRight)
        val deficit = minAllowedBigWidth - (leftW + cutoutWidth + rightW)
        if (deficit > 0) {
            val addRight = deficit.coerceAtMost(maxRight - rightW)
            rightW += addRight
            val addLeft = (deficit - addRight).coerceAtMost(maxLeftWithShift - leftW)
            leftW += addLeft
        }
    }

    val bigWidth = cutoutWidth + leftW + rightW
    if (bigWidth < minAllowedBigWidth) return null
    val bigX = if (rtl) {
        halfScreen + halfCutout + leftW - bigWidth
    } else {
        halfScreen - halfCutout - leftW
    }
    val leadingEdge = if (rtl) screenWidth - bigX - bigWidth else bigX
    val neededShift = (clockEdge + clockGap + smallWidth + space - leadingEdge).coerceAtLeast(0)
    if (neededShift > effectiveClockTravel) return null
    return ThreeIslandLayout(leftW, rightW, bigWidth, bigX, neededShift)
}
