// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 btm_m
package btm.m.os4.systemuihook

import android.content.Context
import android.content.SharedPreferences
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Choreographer
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import btm.m.os4.systemuihook.ModuleLog as Log
import io.github.libxposed.api.XposedInterface.ExceptionMode
import java.lang.ref.WeakReference
import java.lang.reflect.Constructor
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.util.Collections
import java.util.IdentityHashMap
import java.util.WeakHashMap
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Owns the lockscreen swipe-up dismissal motion: lifting a rounded translucent overlay layer
 * (soft glass, background blur, or tinted veil) with the lockscreen elements on swipe-up,
 * dimming the wallpaper underneath with screen-corner cutouts, optionally holding the clock
 * container pose, and smoothly crossfading into the home or app surface with spring physics.
 */
internal class LockscreenCurtainUnlockHooks(
    private val module: HyperSystemUiModule,
    private val logTag: String,
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var installed = false
    private var clockPoseHoldHooksInstalled = false
    private var prefListener: SharedPreferences.OnSharedPreferenceChangeListener? = null

    @Volatile
    private var preferencesRef: SharedPreferences? = null

    @Volatile
    private var systemUiClassLoader: ClassLoader? = null

    @Volatile
    private var settings = LockscreenCurtainUnlockSettings()

    // Reflected KeyguardPanelViewController fields & helpers
    @Volatile private var keyguardRootViewField: Field? = null
    @Volatile private var keyguardBouncerShowingField: Field? = null
    @Volatile private var isGoingToDismissKeyguardField: Field? = null
    @Volatile private var keyguardStateControllerField: Field? = null
    @Volatile private var deviceRadiusField: Field? = null
    @Volatile private var keyguardVisibilityField: Field? = null
    @Volatile private var interactiveField: Field? = null
    @Volatile private var interceptInvisibleField: Field? = null
    @Volatile private var canDismissLockScreenMethod: Method? = null
    @Volatile private var animConfigCtor: Constructor<*>? = null
    @Volatile private var deductedViewEaseValue: Any? = null

    // SurfaceControl.Transaction reflection cache
    @Volatile private var surfaceTransactionClass: Class<*>? = null
    @Volatile private var surfaceSetAlphaMethod: Method? = null
    @Volatile private var surfaceSetWindowCropMethod: Method? = null
    @Volatile private var surfaceApplyMethod: Method? = null
    @Volatile private var updateWallpaperStateAnimMethod: Method? = null

    // Hidden View blur & glass reflection cache
    @Volatile private var miBlurResolved = false
    @Volatile private var passWindowBlurMethod: Method? = null
    @Volatile private var viewBlurModeMethod: Method? = null
    @Volatile private var backgroundBlurModeMethod: Method? = null
    @Volatile private var backgroundBlurRadiusMethod: Method? = null
    @Volatile private var disableContainBelowMethod: Method? = null
    @Volatile private var viewMaterialTypeMethod: Method? = null
    @Volatile private var viewGlassMethod: Method? = null
    @Volatile private var viewGlassBlurRadiusMethod: Method? = null
    @Volatile private var viewGlassSdfMaxSizeMethod: Method? = null
    @Volatile private var miGlassCompatClass: Class<*>? = null
    @Volatile private var glassTokenClass: Class<*>? = null
    @Volatile private var cachedMaxBlurRadiusPx = -1
    @Volatile private var cachedNativeGlassRecipe: FloatArray? = null

    // Panel state cache
    @Volatile private var activePanelRef: WeakReference<Any>? = null
    @Volatile private var activeState: PanelCurtainState? = null

    // Active animation state
    @Volatile private var animController: Any? = null
    @Volatile private var animState: PanelCurtainState? = null
    @Volatile private var animFinishRunnable: Any? = null
    @Volatile private var animForBouncer = false
    @Volatile private var animWasHomeTask = false
    @Volatile private var animSurfaceWidth = 0
    @Volatile private var animSurfaceHeight = 0
    @Volatile private var animStartProgress = 0f
    @Volatile private var dragTargetProgress = 0f
    @Volatile private var dragCanDismiss = true
    @Volatile private var dragCatchupActive = false
    @Volatile private var dismissSpringActive = false
    @Volatile private var returnSpringActive = false
    @Volatile private var bouncerSuppressVisibility = false
    @Volatile private var warmupScheduled = false
    @Volatile private var dimFactor = 1f

    // Wallpaper dim fade-out spring state
    @Volatile private var dimFadeState: PanelCurtainState? = null
    @Volatile private var dimFadeActive = false
    private val dimFadeSpring = CurtainSpring()

    // Velocity tracking ring buffer (8 samples)
    private val velocityTimestamps = LongArray(8)
    private val velocityPositions = FloatArray(8)
    private var velocityHead = 0
    private var velocityCount = 0

    // Main motion & drag catch-up springs
    private val motionSpring = CurtainSpring()
    private val dragCatchupSpring = CurtainSpring()

    // Exit surface transition state
    private val forceUnlockAnimThreadLocal = ThreadLocal<Boolean>()
    @Volatile private var exitLeashes: Array<Any?>? = null
    @Volatile private var exitTransitionParams: Any? = null
    @Volatile private var pendingDismissCallback: Any? = null
    @Volatile private var suppressedUnlockSoundId: Int? = null
    @Volatile private var suppressedUnlockSoundUntilMs = 0L
    @Volatile private var activeSurfaceTransaction: Any? = null
    @Volatile private var deferredWallpaperHideAction: Runnable? = null
    @Volatile private var deferredWallpaperTimeoutPending = false
    @Volatile private var lastSurfaceAlpha = -1f
    @Volatile private var lastCropWidth = 0
    @Volatile private var lastCropHeight = 0
    @Volatile private var tempForcedHomeTask = false
    @Volatile private var unlockingToHomeTask = false

    // Clock pose hold state
    @Volatile private var clockPoseHoldActive = false
    @Volatile private var clockPoseHoldForCurtain = false
    @Volatile private var clockPoseRootRef: WeakReference<View>? = null
    @Volatile private var clockPosePrimaryRef: WeakReference<View>? = null
    @Volatile private var clockPoseSecondaryRef: WeakReference<View>? = null
    @Volatile private var clockAnimContainerResId = -1
    private val clockHeldViews: MutableMap<View, Boolean> = Collections.synchronizedMap(WeakHashMap())

    // Choreographer frame driver
    private val frameDriver = CurtainFrameDriver()
    private val motionTick: (Float) -> Unit = { dt -> stepMotionFrame(dt) }
    private val dimFadeTick: (Float) -> Unit = { dt -> stepDimFadeFrame(dt) }
    private val deferredWallpaperTimeoutRunnable = Runnable {
        deferredWallpaperTimeoutPending = false
        val action = deferredWallpaperHideAction
        if (action != null) {
            deferredWallpaperHideAction = null
            runCatching { action.run() }
        }
    }

    @Synchronized
    fun install(classLoader: ClassLoader, preferences: SharedPreferences) {
        if (!ModuleSafetyRuntime.allows(SafetySection.LOCKSCREEN)) return
        systemUiClassLoader = classLoader
        preferencesRef = preferences
        settings = readLockscreenCurtainUnlockSettings(preferences)
        registerPreferenceListener(preferences)

        if (settings.enabled && settings.holdClockPose) {
            installClockPoseHoldHooks()
        }
        if (installed) return
        installed = true

        resolveMaterialApis(classLoader)
        installKeyguardPanelHooks(classLoader)
        installBouncerStartHook(classLoader)
        installWallpaperManagerHook(classLoader)
        installSurfaceTransactionHelpers(classLoader)
        installKeyguardViewMediatorHooks(classLoader)
        installUpdateMonitorHook(classLoader)

        HookModuleLogger.log(module, Log.INFO, logTag, "Installed lockscreen swipe-up dismissal hooks")
    }

    private fun registerPreferenceListener(preferences: SharedPreferences) {
        if (prefListener != null) return
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { prefs, key ->
            if (key == null || key in LOCKSCREEN_CURTAIN_UNLOCK_KEYS || key.startsWith("soft_glass_")) {
                val updated = readLockscreenCurtainUnlockSettings(prefs)
                settings = updated
                if (updated.enabled && updated.holdClockPose) {
                    mainHandler.post { installClockPoseHoldHooks() }
                }
                mainHandler.post {
                    if (!updated.holdClockPose) {
                        releaseClockPoseHold()
                    }
                    activeState?.let { state ->
                        if (!updated.enabled) {
                            stopMotionSprings()
                            resetCurtainToIdle(state)
                        } else {
                            state.appliedGlassBlurRadius = -1
                            state.appliedPureBlurRadius = -1
                            state.appliedTintColor = Int.MIN_VALUE
                            state.appliedCornerRadiusPx = -1f
                            refreshStateConfig(state)
                        }
                    }
                }
            }
        }
        prefListener = listener
        runCatching { preferences.registerOnSharedPreferenceChangeListener(listener) }
    }

    @Synchronized
    private fun installClockPoseHoldHooks() {
        if (clockPoseHoldHooksInstalled) return
        clockPoseHoldHooksInstalled = true
        val floatType = Float::class.javaPrimitiveType
        runCatching {
            module.hook(View::class.java.getMethod("setTranslationY", floatType))
                .setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("lockscreen-curtain-clock-pose:translation-y")
                .intercept { chain ->
                    if (shouldBlockClockPoseMutation(chain.thisObject, chain.getArg(0), 0f)) return@intercept null
                    chain.proceed()
                }
            module.hook(View::class.java.getMethod("setScaleX", floatType))
                .setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("lockscreen-curtain-clock-pose:scale-x")
                .intercept { chain ->
                    if (shouldBlockClockPoseMutation(chain.thisObject, chain.getArg(0), 1f)) return@intercept null
                    chain.proceed()
                }
            module.hook(View::class.java.getMethod("setScaleY", floatType))
                .setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("lockscreen-curtain-clock-pose:scale-y")
                .intercept { chain ->
                    if (shouldBlockClockPoseMutation(chain.thisObject, chain.getArg(0), 1f)) return@intercept null
                    chain.proceed()
                }
            module.hook(View::class.java.getMethod("setPivotX", floatType))
                .setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("lockscreen-curtain-clock-pose:pivot-x")
                .intercept { chain ->
                    if (shouldBlockClockPoseMutation(chain.thisObject, chain.getArg(0), 0f)) return@intercept null
                    chain.proceed()
                }
            module.hook(View::class.java.getMethod("setPivotY", floatType))
                .setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("lockscreen-curtain-clock-pose:pivot-y")
                .intercept { chain ->
                    if (shouldBlockClockPoseMutation(chain.thisObject, chain.getArg(0), 0f)) return@intercept null
                    chain.proceed()
                }
        }.onFailure { error ->
            HookModuleLogger.log(module, Log.WARN, logTag, "Could not install dismissal clock pose hold hooks", error)
        }
    }

    private fun installKeyguardPanelHooks(classLoader: ClassLoader) {
        runCatching {
            val panelClass = classLoader.loadClass(KEYGUARD_PANEL_VIEW_CONTROLLER_CLASS)
            keyguardRootViewField = findField(panelClass, "keyguardRootView")
            keyguardBouncerShowingField = findField(panelClass, "keyguardBouncerShowing")
            isGoingToDismissKeyguardField = findField(panelClass, "isGoingToDismissKeyguard")
            keyguardStateControllerField = findField(panelClass, "keyguardStateController")
            deviceRadiusField = findField(panelClass, "deviceRadius")
            keyguardVisibilityField = findField(panelClass, "keyguardVisibility")
            interactiveField = findField(panelClass, "interactive")
            interceptInvisibleField = findField(panelClass, "interceptInvisible")

            runCatching {
                val animUtilsClass = classLoader.loadClass(KEYGUARD_ANIM_UTILS_CLASS)
                val animConfigClass = classLoader.loadClass(MIUIX_ANIM_CONFIG_CLASS)
                animConfigCtor = animConfigClass.getDeclaredConstructor().apply { isAccessible = true }
                deductedViewEaseValue = findField(animUtilsClass, "deductedViewEase")?.get(null)
            }
            runCatching {
                val stateControllerClass = classLoader.loadClass(KEYGUARD_STATE_CONTROLLER_CLASS)
                canDismissLockScreenMethod = stateControllerClass.getMethod("canDismissLockScreen")
                    .apply { isAccessible = true }
            }

            panelClass.declaredMethods
                .filter { it.name == "startUnlockKeyguardDismissAnim" }
                .forEachIndexed { index, method ->
                    module.hookDeoptimized(method)
                        .setExceptionMode(ExceptionMode.PROTECTIVE)
                        .setId("lockscreen-curtain-unlock:dismiss-anim-$index")
                        .intercept { chain -> handleStartUnlockKeyguardDismissAnim(chain) }
                }

            panelClass.declaredMethods
                .filter { it.name == "updateKeyguardElementsExpansionInternal" }
                .forEachIndexed { index, method ->
                    module.hookDeoptimized(method)
                        .setExceptionMode(ExceptionMode.PROTECTIVE)
                        .setId("lockscreen-curtain-unlock:expansion-$index")
                        .intercept { chain -> handleUpdateKeyguardElementsExpansion(chain) }
                }

            panelClass.declaredMethods
                .filter { it.name == "updateKeyguardElementsVisibility" }
                .forEachIndexed { index, method ->
                    module.hookDeoptimized(method)
                        .setExceptionMode(ExceptionMode.PROTECTIVE)
                        .setId("lockscreen-curtain-unlock:visibility-$index")
                        .intercept { chain -> handleUpdateKeyguardElementsVisibility(chain) }
                }
        }.onFailure { error ->
            HookModuleLogger.log(module, Log.ERROR, logTag, "Could not install KeyguardPanelViewController dismissal hooks", error)
        }
    }

    private fun installBouncerStartHook(classLoader: ClassLoader) {
        runCatching {
            val callbackClass = classLoader.loadClass(STATUS_BAR_KEYGUARD_BOUNCER_CALLBACK_CLASS)
            callbackClass.declaredMethods
                .filter { it.name == "onStartingToShow" }
                .forEachIndexed { index, method ->
                    module.hookDeoptimized(method)
                        .setExceptionMode(ExceptionMode.PROTECTIVE)
                        .setId("lockscreen-curtain-unlock:bouncer-start-$index")
                        .intercept { chain ->
                            handleBouncerStartingToShow()
                            chain.proceed()
                        }
                }
        }.onFailure { error ->
            HookModuleLogger.log(module, Log.DEBUG, logTag, "Optional bouncer callback hook unavailable", error)
        }
    }

    private fun installWallpaperManagerHook(classLoader: ClassLoader) {
        runCatching {
            val wallpaperClass = classLoader.loadClass(MIUI_KEYGUARD_WALLPAPER_MANAGER_CLASS)
            wallpaperClass.declaredMethods
                .filter { it.name == "hideKeyguardWallpaper" }
                .forEachIndexed { index, method ->
                    module.hookDeoptimized(method)
                        .setExceptionMode(ExceptionMode.PROTECTIVE)
                        .setId("lockscreen-curtain-unlock:hide-wallpaper-$index")
                        .intercept { chain -> handleHideKeyguardWallpaper(chain) }
                }
        }.onFailure { error ->
            HookModuleLogger.log(module, Log.WARN, logTag, "Could not install wallpaper hide hook", error)
        }
    }

    private fun installSurfaceTransactionHelpers(classLoader: ClassLoader) {
        runCatching {
            val txClass = classLoader.loadClass("android.view.SurfaceControl\$Transaction")
            surfaceTransactionClass = txClass
            for (method in txClass.methods) {
                when {
                    method.name == "setAlpha" && method.parameterCount == 2 -> {
                        method.isAccessible = true
                        surfaceSetAlphaMethod = method
                    }
                    method.name == "setWindowCrop" && method.parameterCount == 3 -> {
                        method.isAccessible = true
                        surfaceSetWindowCropMethod = method
                    }
                    method.name == "apply" && method.parameterCount == 0 -> {
                        method.isAccessible = true
                        surfaceApplyMethod = method
                    }
                }
            }
        }
    }

    private fun installKeyguardViewMediatorHooks(classLoader: ClassLoader) {
        runCatching {
            val mediatorClass = classLoader.loadClass(KEYGUARD_VIEW_MEDIATOR_CLASS)
            mediatorClass.declaredMethods
                .filter { it.name == "handleStartKeyguardExitAnimationInner" }
                .forEachIndexed { index, method ->
                    module.hookDeoptimized(method)
                        .setExceptionMode(ExceptionMode.PROTECTIVE)
                        .setId("lockscreen-curtain-unlock:exit-anim-$index")
                        .intercept { chain -> handleStartKeyguardExitAnimationInner(chain) }
                }

            mediatorClass.declaredMethods
                .filter { it.name == "playSound" && it.parameterCount == 1 }
                .forEachIndexed { index, method ->
                    module.hookDeoptimized(method)
                        .setExceptionMode(ExceptionMode.PROTECTIVE)
                        .setId("lockscreen-curtain-unlock:play-sound-$index")
                        .intercept { chain ->
                            val soundId = chain.getArg(0) as? Int
                            val suppressed = suppressedUnlockSoundId
                            if (suppressed != null && soundId != null && suppressed == soundId) {
                                suppressedUnlockSoundId = null
                                if (SystemClock.uptimeMillis() <= suppressedUnlockSoundUntilMs) {
                                    return@intercept null
                                }
                            }
                            chain.proceed()
                        }
                }
        }.onFailure { error ->
            HookModuleLogger.log(module, Log.WARN, logTag, "Could not install KeyguardViewMediator dismissal hooks", error)
        }
    }

    private fun installUpdateMonitorHook(classLoader: ClassLoader) {
        runCatching {
            val monitorClass = classLoader.loadClass(KEYGUARD_UPDATE_MONITOR_INJECTOR_CLASS)
            monitorClass.declaredMethods
                .filter { it.name == "needDoKeyguardUnlockAnimation" }
                .forEachIndexed { index, method ->
                    module.hookDeoptimized(method)
                        .setExceptionMode(ExceptionMode.PROTECTIVE)
                        .setId("lockscreen-curtain-unlock:need-unlock-anim-$index")
                        .intercept { chain ->
                            if (forceUnlockAnimThreadLocal.get() == true) {
                                return@intercept true
                            }
                            chain.proceed()
                        }
                }
        }.onFailure { error ->
            HookModuleLogger.log(module, Log.WARN, logTag, "Could not install KeyguardUpdateMonitorInjector dismissal hook", error)
        }
    }

    // -------------------------------------------------------------------------
    // Hook handlers
    // -------------------------------------------------------------------------

    private fun handleStartUnlockKeyguardDismissAnim(chain: io.github.libxposed.api.XposedInterface.Chain): Any? {
        val controller = chain.thisObject
        val finishCallback = if (chain.args.isNotEmpty()) chain.getArg(0) else null
        try {
            if (isCurtainEnabled()) {
                val state = resolvePanelState(controller)
                if (state != null && state.dragging && !canDismissLockScreen(controller) && startBouncerCurtainLift(controller, state)) {
                    return null
                }
                if (state != null && state.rootView.isAttachedToWindow) {
                    if (state.hiddenForBouncer) {
                        clearCurtainElevation(state)
                        startDimFadeOut(state)
                    } else {
                        val liftHeight = measureLiftHeight(state)
                        if (liftHeight > 0f && canDismissLockScreen(controller)) {
                            state.liftHeightPx = liftHeight
                            startCurtainLiftSpring(controller, state, finishCallback, forBouncer = false)
                            return null
                        }
                    }
                }
                if (dismissSpringActive) {
                    pendingDismissCallback = finishCallback
                    return null
                }
            }
        } catch (_: Throwable) {
        }

        // Fall back to system animation and clean up any held transition state
        resetExitSurfaceTransaction()
        val cached = getCachedPanelState(controller)
        clearInterceptInvisible(cached)
        unlockingToHomeTask = false
        pendingDismissCallback = null
        suppressedUnlockSoundId = null
        deferredWallpaperTimeoutPending = false
        val deferred = deferredWallpaperHideAction
        if (deferred != null) {
            deferredWallpaperHideAction = null
            runCatching { deferred.run() }
        }
        invokePendingExitTransitionCallback()
        return chain.proceed()
    }

    private fun handleUpdateKeyguardElementsVisibility(chain: io.github.libxposed.api.XposedInterface.Chain): Any? {
        val controller = chain.thisObject
        val state = getCachedPanelState(controller)
        if (state != null && keyguardVisibilityField != null && !readBooleanField(controller, keyguardVisibilityField) && state.hiddenForBouncer) {
            releaseClockPoseHold()
            state.hiddenForBouncer = false
            state.dimFadeStarted = false
            startDimFadeOut(state)
        }
        if (bouncerSuppressVisibility) return null
        if (state != null && state.dragging && state.curtainView != null && readBooleanField(controller, keyguardBouncerShowingField)) {
            return null
        }
        return chain.proceed()
    }

    private fun handleUpdateKeyguardElementsExpansion(chain: io.github.libxposed.api.XposedInterface.Chain): Any? {
        val fractionArg = if (chain.args.isNotEmpty()) chain.getArg(0) as? Float else null
        if (fractionArg == null) return chain.proceed()

        val controller = chain.thisObject
        val state = resolvePanelState(controller) ?: return chain.proceed()

        if (dismissSpringActive) return null

        val expansion = fractionArg.coerceIn(0f, 1f)
        val swipeUpProgress = 1f - expansion
        val canRunCurtain = swipeUpProgress > 0f && isCurtainEnabled() && canDismissLockScreen(controller)
        val bouncerShowing = readBooleanField(controller, keyguardBouncerShowingField)

        // Interception while returning back to lockscreen
        if (returnSpringActive) {
            if ((bouncerShowing && startBouncerCurtainLift(controller, state)) ||
                !canRunCurtain ||
                bouncerShowing ||
                !isPanelActivelyTracking(state)
            ) {
                return null
            }
            val currentPos = clampUnit(motionSpring.position)
            val currentVel = motionSpring.velocity
            returnSpringActive = false
            bouncerSuppressVisibility = false
            motionSpring.stop()
            animController = null
            animFinishRunnable = null
            state.hiddenForBouncer = false
            state.dimFadeStarted = false
            state.dragging = true
            state.lastSwipeProgress = swipeUpProgress
            state.lastCanDismiss = true
            val mapped = mapSwipeToCurtainProgress(swipeUpProgress, state.liftRatio, state.dragCurveMaxEase)
            state.maxTrackedProgress = mapped
            resetVelocitySamples()
            recordVelocitySample(mapped, SystemClock.uptimeMillis())
            dragTargetProgress = mapped
            dragCanDismiss = true
            animState = state
            dragCatchupActive = true
            dragCatchupSpring.snapTo(currentPos - mapped)
            dragCatchupSpring.start(
                target = 0f,
                initialVelocity = (currentVel * 0.25f).coerceIn(-2.5f, 2.5f),
                stiffness = 1100f,
                damping = 66f,
            )
            applyCurtainProgress(state, clampUnit(mapped + dragCatchupSpring.position), moveNotifications = true)
            setAlphaIfChanged(state.rootView, 1f)
            frameDriver.start(motionTick)
            return null
        }

        if (keyguardVisibilityField != null && !readBooleanField(controller, keyguardVisibilityField)) {
            if (state.hiddenForBouncer) {
                releaseClockPoseHold()
                state.hiddenForBouncer = false
                state.dimFadeStarted = false
                startDimFadeOut(state)
            }
            state.hiddenForBouncer = false
            state.dimFadeStarted = false
        } else if (bouncerShowing) {
            if (startBouncerCurtainLift(controller, state) || state.hiddenForBouncer) {
                return null
            }
        } else if (state.hiddenForBouncer) {
            val stateController = readObjectField(controller, keyguardStateControllerField)
            val goingAway = stateController != null && readBooleanByName(stateController, "mKeyguardGoingAway")
            val hiding = if (!goingAway) {
                val mediator = readFieldByName(controller, "keyguardViewMediator")
                mediator != null && readBooleanByName(mediator, "mHiding")
            } else {
                true
            }
            if (hiding || (state.dimFadeStarted && SystemClock.uptimeMillis() - state.dimFadeStartMs < 3000L)) {
                return null
            }
            if (interactiveField == null || readBooleanField(controller, interactiveField)) {
                if (state.curtainView != null && state.rootView.isAttachedToWindow) {
                    val height = measureLiftHeight(state)
                    if (height > 0f) {
                        state.liftHeightPx = height
                        try {
                            startCurtainReturnSpring(controller, state)
                            return null
                        } catch (_: Throwable) {
                            returnSpringActive = false
                        }
                    }
                }
            }
            state.hiddenForBouncer = false
            state.dimFadeStarted = false
        }

        if (!(canRunCurtain && !bouncerShowing)) {
            resetCurtainToIdle(state)
            if (swipeUpProgress <= 0f && !warmupScheduled && state.curtainView == null && isCurtainEnabled()) {
                warmupScheduled = true
                mainHandler.postDelayed({
                    warmupScheduled = false
                    runCatching {
                        if (state.curtainView == null && !dismissSpringActive && !state.dragging && state.rootView.isAttachedToWindow) {
                            ensureCurtainView(state)
                            val curtain = state.curtainView
                            if (curtain != null && curtain.width > 0 && settings.materialMode == LOCKSCREEN_CURTAIN_MATERIAL_BLUR) {
                                applyPureBlurRadius(curtain, 0)
                                state.appliedPureBlurRadius = 0
                            }
                        }
                    }
                }, 1500L)
            }
            return chain.proceed()
        }

        if (!state.dragging) {
            stopDimFade()
            dimFactor = 1f
            resetElementScales(state)
            state.dragging = true
            state.lastSwipeProgress = Float.NaN
            resetVelocitySamples()
            dragCatchupActive = false
            dragCatchupSpring.stop()
            snapshotDepthInitialTranslation(state)
            refreshStateConfig(state)
            engageClockPoseHold(state)
        }

        if (state.curtainView != null && state.lastSwipeProgress == swipeUpProgress && state.lastCanDismiss == canRunCurtain) {
            return null
        }
        state.lastSwipeProgress = swipeUpProgress
        state.lastCanDismiss = canRunCurtain

        var mapped = mapSwipeToCurtainProgress(swipeUpProgress, state.liftRatio, state.dragCurveMaxEase)
        if (isPanelActivelyTracking(state)) {
            state.maxTrackedProgress = mapped
            recordVelocitySample(mapped, SystemClock.uptimeMillis())
        } else {
            if (mapped > state.maxTrackedProgress) {
                mapped = state.maxTrackedProgress
            } else {
                state.maxTrackedProgress = mapped
            }
        }

        if (dragCatchupActive) {
            dragTargetProgress = mapped
            dragCanDismiss = canRunCurtain
            animState = state
            applyCurtainProgress(state, clampUnit(mapped + dragCatchupSpring.position), moveNotifications = canRunCurtain)
            if (dragCatchupSpring.settled) {
                dragCatchupActive = false
            } else {
                frameDriver.start(motionTick)
            }
        } else {
            applyCurtainProgress(state, mapped, moveNotifications = canRunCurtain)
        }

        val rootAlpha = if (!canRunCurtain && swipeUpProgress > 0.55f) {
            val t = ((swipeUpProgress - 0.55f) / 0.45f).coerceIn(0f, 1f)
            1f - smoothStep(t)
        } else {
            1f
        }
        setAlphaIfChanged(state.rootView, rootAlpha)
        return null
    }

    private fun handleBouncerStartingToShow() {
        try {
            if (!isCurtainEnabled()) return
            val controller = activePanelRef?.get() ?: return
            val state = getCachedPanelState(controller) ?: return
            if (dismissSpringActive && !(animState === state && !animForBouncer)) return
            if (returnSpringActive && animState !== state) return
            startBouncerCurtainLift(controller, state)
        } catch (_: Throwable) {
        }
    }

    private fun handleHideKeyguardWallpaper(chain: io.github.libxposed.api.XposedInterface.Chain): Any? {
        if (!isCurtainEnabled()) return chain.proceed()
        val manager = chain.thisObject
        val updateMethod = resolveUpdateWallpaperStateAnim(manager.javaClass) ?: return chain.proceed()
        val originalCallback = if (chain.args.size > 1) chain.getArg(1) else null
        val deferredCallback = if (exitTransitionParams != null) null else originalCallback

        runCatching {
            updateMethod.invoke(manager, false, true, 1, false, false, null)
        }

        deferredWallpaperHideAction = Runnable {
            runCatching {
                updateMethod.invoke(manager, false, true, 1, false, false, deferredCallback)
            }
        }
        if (!deferredWallpaperTimeoutPending) {
            deferredWallpaperTimeoutPending = true
            mainHandler.removeCallbacks(deferredWallpaperTimeoutRunnable)
            mainHandler.postDelayed(deferredWallpaperTimeoutRunnable, 1500L)
        }
        return null
    }

    private fun handleStartKeyguardExitAnimationInner(chain: io.github.libxposed.api.XposedInterface.Chain): Any? {
        resetExitSurfaceTransaction()
        activeState?.let { state ->
            if (state.hiddenForBouncer) startDimFadeOut(state)
        }
        unlockingToHomeTask = false
        exitTransitionParams = null
        pendingDismissCallback = null
        suppressedUnlockSoundId = null

        var capturedInjector: Any? = null
        try {
            val params = if (chain.args.isNotEmpty()) chain.getArg(0) else null
            if (isCurtainEnabled() && params != null && invokeNoArg(params, "hasFinishedCallback") == true) {
                val injectorLazy = readFieldByName(chain.thisObject, "mKeyguardViewMediatorInjector")
                val injector = injectorLazy?.let { invokeNoArg(it, "get") }
                if (injector != null) {
                    val isHomeTask = readBooleanByName(injector, "isHomeTaskWhenUnlocking")
                    val needUnlockLauncherAnim = readBooleanByName(injector, "isNeedUnlockLauncherAnim")
                    val biometricController = readFieldByName(injector, "miuiBiometricUnlockController")
                    val screenOffNonAodBiometric = biometricController != null &&
                        readBooleanByName(biometricController, "mBiometricUnlockInScreenOff") &&
                        !readBooleanByName(biometricController, "mBiometricFullAodUnlockInScreenOff")

                    if (needUnlockLauncherAnim) {
                        val panelLazy = readFieldByName(injector, "keyguardPanelViewControllerLazy")
                        val panel = panelLazy?.let { invokeNoArg(it, "get") }
                        if (panel != null &&
                            !readBooleanField(panel, keyguardBouncerShowingField) &&
                            canDismissLockScreen(panel)
                        ) {
                            val state = resolvePanelState(panel)
                            if (state != null && state.rootView.isAttachedToWindow) {
                                tempForcedHomeTask = !isHomeTask && !screenOffNonAodBiometric
                                if (tempForcedHomeTask) {
                                    writeBooleanByName(injector, "isHomeTaskWhenUnlocking", true)
                                }
                                unlockingToHomeTask = isHomeTask
                                val apps = invokeNoArg(params, "getApps") as? Array<*>
                                exitLeashes = if (!apps.isNullOrEmpty()) {
                                    Array(apps.size) { index ->
                                        apps[index]?.let { readFieldByName(it, "leash") }
                                    }
                                } else {
                                    null
                                }
                                exitTransitionParams = params
                                if (settings.earlyUnlockSound) {
                                    playUnlockSoundEarly(injector)
                                }
                                capturedInjector = injector
                            }
                        }
                    }
                }
            }
        } catch (_: Throwable) {
        }

        if (capturedInjector == null) {
            return chain.proceed()
        }

        forceUnlockAnimThreadLocal.set(true)
        return try {
            chain.proceed()
        } finally {
            forceUnlockAnimThreadLocal.remove()
            if (tempForcedHomeTask) {
                tempForcedHomeTask = false
                runCatching { writeBooleanByName(capturedInjector, "isHomeTaskWhenUnlocking", false) }
            }
        }
    }

    // -------------------------------------------------------------------------
    // Spring motion orchestration
    // -------------------------------------------------------------------------

    private fun startBouncerCurtainLift(controller: Any, state: PanelCurtainState): Boolean {
        val returningThis = returnSpringActive && animState === state
        val dismissingThis = dismissSpringActive && animState === state
        if ((state.dragging || returningThis || dismissingThis) &&
            state.curtainView != null &&
            state.rootView.isAttachedToWindow
        ) {
            val height = measureLiftHeight(state)
            if (height > 0f) {
                state.liftHeightPx = height
                return try {
                    elevateCurtainAboveSiblings(state)
                    startCurtainLiftSpring(controller, state, finishCallback = null, forBouncer = true)
                    true
                } catch (_: Throwable) {
                    dismissSpringActive = false
                    bouncerSuppressVisibility = false
                    false
                }
            }
        }
        return false
    }

    private fun startCurtainLiftSpring(
        controller: Any,
        state: PanelCurtainState,
        finishCallback: Any?,
        forBouncer: Boolean,
    ) {
        val currentSettings = settings
        val runningSpring = (dismissSpringActive || returnSpringActive) && !motionSpring.settled
        val startProgress = clampUnit(
            if (runningSpring) motionSpring.position else (-state.rootView.translationY) / state.liftHeightPx,
        )
        var initialVelocity = if (runningSpring) {
            motionSpring.velocity
        } else {
            val gestureVel = computeGestureVelocity()
            val catchupVel = if (dragCatchupActive) dragCatchupSpring.velocity else 0f
            gestureVel + catchupVel
        }
        if (!runningSpring && initialVelocity > 0f) {
            initialVelocity *= currentSettings.velocityBoost
        }
        initialVelocity = initialVelocity.coerceIn(-11f, 11f)

        stopMotionSprings()
        refreshStateConfig(state)
        engageClockPoseHold(state)
        stopDimFade()
        resetElementScales(state)
        setAlphaIfChanged(state.rootView, 1f)
        state.dragging = false
        state.maxTrackedProgress = 0f
        snapshotDepthInitialTranslation(state)
        ensureCurtainView(state)
        setInterceptInvisible(state)
        ensureVisibleTargets(state)
        forceClockOpacityVisible(state, recurseChildren = true)
        fadeOutDepthLayer(controller)

        val durationSec = max(120, currentSettings.durationMs) / 1000f
        val easingFactor = ((currentSettings.easingStrength - 1.2f) * 0.14f) + 0.72f
        val baseOmega = ((6.0f / (durationSec * 0.78f)) * easingFactor).coerceIn(4.5f, 28.0f)
        val velocityBoostFactor = (clampUnit(max(0f, initialVelocity) / 4.5f).toDouble().pow(0.75).toFloat() * 1.15f) + 1.0f
        val omega = (baseOmega * velocityBoostFactor).coerceIn(4.5f, 34.0f)

        animController = controller
        animState = state
        animFinishRunnable = finishCallback
        animForBouncer = forBouncer
        animWasHomeTask = unlockingToHomeTask
        animSurfaceWidth = state.rootView.width
        animSurfaceHeight = state.rootView.height
        animStartProgress = startProgress
        dismissSpringActive = true
        returnSpringActive = false
        bouncerSuppressVisibility = forBouncer

        if (!forBouncer) {
            applyExitSurfaceState(
                alpha = if (animWasHomeTask) 1f else 0f,
                width = animSurfaceWidth,
                height = animSurfaceHeight,
            )
            if (animWasHomeTask) {
                // For home unlocks, finish the WM Shell ExitTransition right away (matching stock
                // KeyguardViewMediatorInjector) so Launcher gains focus/visibility and starts its
                // native unlock entry animation immediately while our overlay lifts on top.
                exitLeashes = null
                invokePendingExitTransitionCallback()
            }
        }

        motionSpring.snapTo(startProgress)
        motionSpring.start(
            target = 1f,
            initialVelocity = initialVelocity,
            stiffness = omega * omega,
            damping = omega * 2f,
        )
        if (startProgress < 0.996f || initialVelocity < 0f) {
            frameDriver.start(motionTick)
        } else {
            finishCurtainLiftSpring()
        }
    }

    private fun startCurtainReturnSpring(controller: Any, state: PanelCurtainState) {
        val currentSettings = settings
        val runningSpring = (dismissSpringActive || returnSpringActive) && !motionSpring.settled
        val rawPos = if (runningSpring) motionSpring.position else (-state.rootView.translationY) / state.liftHeightPx
        val startProgress = if (rawPos <= 0f) 1f else clampUnit(rawPos)
        val returnOmega = (13f * currentSettings.returnSpeed).coerceIn(6.5f, 28f)
        var initialVelocity = if (runningSpring) motionSpring.velocity else 0f
        if (initialVelocity < 0f) {
            val minVel = max(0.02f, startProgress) * -returnOmega
            if (initialVelocity < minVel) initialVelocity = minVel
        }

        stopMotionSprings()
        refreshStateConfig(state)
        engageClockPoseHold(state)
        stopDimFade()
        dimFactor = 1f
        elevateCurtainAboveSiblings(state)
        resetElementScales(state)
        setAlphaIfChanged(state.rootView, 1f)
        state.dragging = false
        state.maxTrackedProgress = 0f
        snapshotDepthInitialTranslation(state)
        ensureCurtainView(state)
        setInterceptInvisible(state)
        ensureVisibleTargets(state)
        forceClockOpacityVisible(state, recurseChildren = true)
        fadeOutDepthLayer(controller)

        animController = controller
        animState = state
        animFinishRunnable = null
        animForBouncer = false
        returnSpringActive = true
        dismissSpringActive = false
        bouncerSuppressVisibility = false

        motionSpring.snapTo(startProgress)
        motionSpring.start(
            target = 0f,
            initialVelocity = initialVelocity,
            stiffness = returnOmega * returnOmega,
            damping = returnOmega * 2f,
        )
        applyCurtainProgress(state, startProgress, moveNotifications = true)
        restoreVisualOpacity(state)
        if (startProgress > 0.0015f || abs(initialVelocity) > 0.025f) {
            frameDriver.start(motionTick)
        } else {
            finishCurtainReturnSpring()
        }
    }

    private fun stepMotionFrame(dt: Float) {
        if (dismissSpringActive) {
            val state = animState
            if (state == null || !state.rootView.isAttachedToWindow) {
                finishCurtainLiftSpring()
                return
            }
            val stillMoving = motionSpring.step(dt)
            val rawPos = motionSpring.position
            val clamped = clampUnit(rawPos)
            val normalizedSpan = clampUnit((clamped - animStartProgress) / max(0.05f, 1f - animStartProgress))
            if (animForBouncer) {
                dimFactor = 1f
            } else {
                val fadeStart = state.dimFadeStart.coerceIn(0.1f, 0.85f)
                val dimFadeT = (normalizedSpan - fadeStart) / max(0.05f, 1f - fadeStart)
                dimFactor = if (dimFadeT > 0f) 1f - smoothStep(min(1f, dimFadeT)) else 1f
                if (!animWasHomeTask) {
                    val revealAlpha = mapSurfaceRevealAlpha(normalizedSpan, state.surfaceRevealCurve)
                    applyExitSurfaceState(revealAlpha, animSurfaceWidth, animSurfaceHeight)
                }
            }
            applyCurtainProgress(state, clamped, moveNotifications = true)
            restoreVisualOpacity(state)
            if (rawPos >= 0.996f || !stillMoving) {
                finishCurtainLiftSpring()
            }
            return
        }

        if (returnSpringActive) {
            val state = animState
            if (state == null || !state.rootView.isAttachedToWindow) {
                finishCurtainReturnSpring()
                return
            }
            val stillMoving = motionSpring.step(dt)
            val clamped = clampUnit(motionSpring.position)
            applyCurtainProgress(state, clamped, moveNotifications = true)
            restoreVisualOpacity(state)
            if (!stillMoving || (clamped <= 0.0015f && abs(motionSpring.velocity) <= 0.025f)) {
                finishCurtainReturnSpring()
            }
            return
        }

        if (dragCatchupActive) {
            val state = animState
            if (state != null && state.dragging) {
                val stillMoving = dragCatchupSpring.step(dt)
                applyCurtainProgress(state, clampUnit(dragTargetProgress + dragCatchupSpring.position), moveNotifications = dragCanDismiss)
                if (!stillMoving) {
                    dragCatchupActive = false
                    dragCatchupSpring.stop()
                    frameDriver.stop(motionTick)
                }
            } else {
                dragCatchupActive = false
                dragCatchupSpring.stop()
                frameDriver.stop(motionTick)
            }
            return
        }

        frameDriver.stop(motionTick)
    }

    private fun finishCurtainLiftSpring() {
        frameDriver.stop(motionTick)
        motionSpring.stop()
        val controller = animController
        val state = animState
        val finishRunnable = animFinishRunnable
        val forBouncer = animForBouncer
        val wasHome = animWasHomeTask
        dismissSpringActive = false
        animController = null
        animState = null
        animFinishRunnable = null

        if (state == null) {
            resetExitSurfaceTransaction()
            dimFactor = 1f
            return
        }

        if (forBouncer) {
            dimFactor = 1f
            parkCurtainOffscreen(state)
            bouncerSuppressVisibility = false
            state.hiddenForBouncer = true
            state.dimFadeStarted = false
            clearInterceptInvisible(state)
            runCatching { controller?.let { invokeNoArg(it, "updateKeyguardElementsVisibility") } }
            return
        }

        releaseClockPoseHold()
        resetExitSurfaceTransaction()
        parkCurtainOffscreen(state)
        updateWallpaperDimAlpha(state, 0f)
        clearCurtainElevation(state)
        clearInterceptInvisible(state)

        deferredWallpaperTimeoutPending = false
        mainHandler.removeCallbacks(deferredWallpaperTimeoutRunnable)
        val deferred = deferredWallpaperHideAction
        if (deferred != null) {
            deferredWallpaperHideAction = null
            runCatching { deferred.run() }
        }
        invokePendingExitTransitionCallback()

        runCatching { controller?.let { invokeNoArg(it, "resetInterceptInvisible") } }

        val extraPending = pendingDismissCallback
        pendingDismissCallback = null
        if (extraPending !== finishRunnable && extraPending is Runnable) {
            runCatching { extraPending.run() }
        }
        if (finishRunnable is Runnable) {
            runCatching { finishRunnable.run() }
        }
        runCatching { controller?.let { invokeNoArg(it, "updateVisibility") } }

        dimFactor = 1f
        if (wasHome) {
            unlockingToHomeTask = false
        }
    }

    private fun finishCurtainReturnSpring() {
        frameDriver.stop(motionTick)
        motionSpring.stop()
        val controller = animController
        val state = animState
        returnSpringActive = false
        animController = null
        animState = null
        animFinishRunnable = null
        releaseClockPoseHold()

        if (state == null) return
        state.hiddenForBouncer = false
        state.dimFadeStarted = false
        clearCurtainElevation(state)
        try {
            controller?.let {
                invokeMethod(it, "updateKeyguardElementsExpansionInternal", Float::class.javaPrimitiveType!!, 1f)
            }
            startDimFadeOut(state)
        } catch (_: Throwable) {
            resetCurtainToIdle(state)
        }
    }

    private fun stopMotionSprings() {
        frameDriver.stop(motionTick)
        motionSpring.stop()
        dragCatchupSpring.stop()
        dragCatchupActive = false
        dismissSpringActive = false
        returnSpringActive = false
        bouncerSuppressVisibility = false
        animController = null
        animState = null
        animFinishRunnable = null
    }

    // -------------------------------------------------------------------------
    // Overlay rendering, material modes, tinting, dim scrim & depth linkage
    // -------------------------------------------------------------------------

    private fun applyCurtainProgress(state: PanelCurtainState, progress: Float, moveNotifications: Boolean) {
        var height = state.liftHeightPx
        if (height <= 0f) {
            height = measureLiftHeight(state)
            state.liftHeightPx = height
        }
        if (height <= 0f) return

        val clamped = clampUnit(progress)
        val offsetPx = height * clamped

        for (i in 0 until state.primaryMoveViews.size) {
            setTranslationYIfChanged(state.primaryMoveViews[i], -offsetPx)
        }
        val liftNotifs = moveNotifications && state.syncNotificationsLift
        for (i in 0 until state.notificationMoveViews.size) {
            setTranslationYIfChanged(state.notificationMoveViews[i], if (liftNotifs) -offsetPx else 0f)
        }

        if (state.curtainView == null) {
            ensureCurtainView(state)
        }
        val curtain = state.curtainView
        if (curtain != null) {
            setTranslationYIfChanged(curtain, -offsetPx)
            val fadeSpan = (0.3f / state.fadeSpeed).coerceIn(0.1f, 0.9f)
            val fadeT = (clamped / fadeSpan).coerceIn(0f, 1f)
            val curtainAlpha = smoothStep(fadeT)
            setAlphaIfChanged(curtain, curtainAlpha)
            if (curtain.visibility != View.VISIBLE) {
                curtain.visibility = View.VISIBLE
            }
            updateCurtainAppearance(state, curtain)
            updateCurtainMaterial(state, curtain, curtainAlpha)
        }

        // Counter-translate depth foreground layers so they stay anchored while fading out
        val depthViews = state.depthViews
        if (depthViews.isNotEmpty()) {
            val baseYs = state.depthInitialTranslationY
            val threshold = state.depthFadeThreshold.coerceIn(0.1f, 0.6f)
            val depthFadeT = (clamped / threshold).coerceIn(0f, 1f)
            val depthAlpha = 1f - smoothStep(depthFadeT)
            for (i in 0 until depthViews.size) {
                val baseY = if (baseYs != null && i < baseYs.size) baseYs[i] else 0f
                setTranslationYIfChanged(depthViews[i], baseY + offsetPx)
                setAlphaIfChanged(depthViews[i], depthAlpha)
            }
        }

        updateWallpaperDimAlpha(state, dimFactor)
        val scrim = state.dimScrimView ?: return
        val scrimHeight = scrim.height.toFloat()
        if (scrimHeight <= 0f) return
        scrim.updateBottomCut(scrimHeight - offsetPx, state.cornerRadiusPx.coerceAtLeast(0f))
    }

    private fun updateCurtainAppearance(state: PanelCurtainState, curtain: View) {
        val targetTint = resolveTintArgb(curtain, state.tintTone, state.tintAlphaPercent)
        val targetRadius = state.cornerRadiusPx.coerceAtLeast(0f)
        if (targetTint == state.appliedTintColor && targetRadius == state.appliedCornerRadiusPx) {
            return
        }
        state.appliedTintColor = targetTint
        state.appliedCornerRadiusPx = targetRadius
        val bg = curtain.background as? GradientDrawable ?: GradientDrawable().also { curtain.background = it }
        bg.setColor(targetTint)
        bg.cornerRadii = floatArrayOf(
            targetRadius, targetRadius,
            targetRadius, targetRadius,
            targetRadius, targetRadius,
            targetRadius, targetRadius,
        )
        if (state.appliedMaterialMode == LOCKSCREEN_CURTAIN_MATERIAL_GLASS) {
            applyRoundedOutline(curtain, targetRadius, enabled = true)
        }
    }

    private fun updateCurtainMaterial(state: PanelCurtainState, curtain: View, curtainAlpha: Float) {
        if (curtain.width <= 0) return

        val desiredMode = state.materialMode
        if (desiredMode != state.appliedMaterialMode) {
            if (state.appliedMaterialMode == LOCKSCREEN_CURTAIN_MATERIAL_GLASS) {
                clearSoftGlassMaterial(curtain)
            }
            if (state.appliedMaterialMode == LOCKSCREEN_CURTAIN_MATERIAL_BLUR && desiredMode == LOCKSCREEN_CURTAIN_MATERIAL_VEIL) {
                clearPureBlur(curtain)
            }
            state.appliedMaterialMode = desiredMode
            state.appliedPureBlurRadius = -1
            state.appliedGlassBlurRadius = -1
            when (desiredMode) {
                LOCKSCREEN_CURTAIN_MATERIAL_GLASS -> {
                    applyPureBlurRadius(curtain, 0)
                    applyRoundedOutline(curtain, state.cornerRadiusPx, enabled = true)
                }
                LOCKSCREEN_CURTAIN_MATERIAL_VEIL -> {
                    clearPureBlur(curtain)
                    applyRoundedOutline(curtain, state.cornerRadiusPx, enabled = false)
                }
                else -> {
                    applyRoundedOutline(curtain, state.cornerRadiusPx, enabled = false)
                }
            }
        }

        if (state.appliedMaterialMode == LOCKSCREEN_CURTAIN_MATERIAL_GLASS) {
            val targetGlassBlur = state.glassBlurRadius
            if (targetGlassBlur != state.appliedGlassBlurRadius) {
                val applied = applySoftGlassToCurtain(curtain, targetGlassBlur)
                if (applied) {
                    state.appliedGlassBlurRadius = targetGlassBlur
                } else {
                    clearSoftGlassMaterial(curtain)
                    applyRoundedOutline(curtain, state.cornerRadiusPx, enabled = false)
                    state.appliedMaterialMode = LOCKSCREEN_CURTAIN_MATERIAL_BLUR
                    state.appliedGlassBlurRadius = -1
                }
            }
        }

        if (state.appliedMaterialMode == LOCKSCREEN_CURTAIN_MATERIAL_BLUR) {
            val quantized = ((state.maxPureBlurRadius * curtainAlpha) / 6f).roundToInt() * 6
            if (quantized != state.appliedPureBlurRadius) {
                state.appliedPureBlurRadius = quantized
                applyPureBlurRadius(curtain, quantized)
            }
        }
    }

    private fun parkCurtainOffscreen(state: PanelCurtainState) {
        applyCurtainProgress(state, 1f, moveNotifications = true)
        for (i in 0 until state.primaryMoveViews.size) {
            setTranslationYIfChanged(state.primaryMoveViews[i], 0f)
        }
        val notifTargetY = if (state.syncNotificationsLift) -state.liftHeightPx else 0f
        for (i in 0 until state.notificationMoveViews.size) {
            setTranslationYIfChanged(state.notificationMoveViews[i], notifTargetY)
        }
        val curtain = state.curtainView
        if (curtain != null) {
            setTranslationYIfChanged(curtain, -state.liftHeightPx)
            setAlphaIfChanged(curtain, 0f)
            if (state.appliedMaterialMode == LOCKSCREEN_CURTAIN_MATERIAL_BLUR) {
                state.appliedPureBlurRadius = -1
                applyPureBlurRadius(curtain, 0)
            }
        }
        resetElementScales(state)
        setAlphaIfChanged(state.rootView, 0f)
        restoreDepthInitialTranslation(state)
        state.parkedOffscreen = true
        state.dragging = false
    }

    private fun resetCurtainToIdle(state: PanelCurtainState) {
        releaseClockPoseHold()
        resetVelocitySamples()
        dragCatchupActive = false
        dragCatchupSpring.stop()
        if (!dismissSpringActive && !returnSpringActive) {
            frameDriver.stop(motionTick)
        }
        val wasMoved = state.dragging || state.rootView.translationY != 0f
        state.dragging = false
        if (wasMoved || state.parkedOffscreen) {
            state.parkedOffscreen = false
            state.hiddenForBouncer = false
            state.dimFadeStarted = false
            state.maxTrackedProgress = 0f
            applyCurtainProgress(state, 0f, moveNotifications = true)
            setAlphaIfChanged(state.rootView, 1f)
            clearInterceptInvisible(state)
            clearCurtainElevation(state)
            updateWallpaperDimAlpha(state, 0f)
            restoreDepthInitialTranslation(state)
        }
    }

    private fun ensureCurtainView(state: PanelCurtainState) {
        if (state.curtainView != null) return
        val radius = resolveEffectiveCornerRadius(state)
        state.cornerRadiusPx = radius
        val root = state.rootView
        val parent = root.parent as? ViewGroup ?: return
        val context = root.context ?: return
        try {
            val view = View(context).apply {
                background = GradientDrawable().apply {
                    setColor(0)
                    cornerRadii = floatArrayOf(
                        radius, radius,
                        radius, radius,
                        radius, radius,
                        radius, radius,
                    )
                }
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            val insertIndex = parent.indexOfChild(root).coerceAtLeast(0)
            parent.addView(view, insertIndex, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            state.curtainView = view
            state.appliedTintColor = Int.MIN_VALUE
            state.appliedCornerRadiusPx = -1f
        } catch (_: Throwable) {
        }
    }

    private fun updateWallpaperDimAlpha(state: PanelCurtainState, factor: Float) {
        val clamped = clampUnit(factor)
        if (!dimFadeActive) {
            dimFadeSpring.snapTo(clamped)
        }
        var scrim = state.dimScrimView
        if (scrim == null) {
            if (clamped <= 0f) return
            val parent = state.rootView.parent as? ViewGroup ?: return
            scrim = runCatching {
                CurtainDimScrimView(state.rootView.context).also { created ->
                    created.alpha = 0f
                    parent.addView(
                        created,
                        0,
                        ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
                    )
                }
            }.getOrNull() ?: return
            state.dimScrimView = scrim
            state.appliedDimAlpha = 0f
        }
        val targetAlpha = state.wallpaperDimStrength * clamped
        if (targetAlpha != state.appliedDimAlpha) {
            state.appliedDimAlpha = targetAlpha
            scrim.alpha = targetAlpha
        }
    }

    private fun startDimFadeOut(state: PanelCurtainState) {
        clearCurtainElevation(state)
        if (state.dimFadeStarted || state.dimScrimView == null) return
        state.dimFadeStarted = true
        state.dimFadeStartMs = SystemClock.uptimeMillis()
        val startFactor = when {
            state.wallpaperDimStrength > 0f && state.appliedDimAlpha >= 0f ->
                clampUnit(state.appliedDimAlpha / state.wallpaperDimStrength)
            else -> clampUnit(dimFadeSpring.position)
        }
        dimFadeState = state
        dimFadeActive = true
        dimFadeSpring.snapTo(startFactor)
        dimFadeSpring.start(target = 0f, initialVelocity = 0f, stiffness = 225f, damping = 30f)
        if (!dimFadeSpring.settled) {
            frameDriver.start(dimFadeTick)
        } else {
            stopDimFade()
            updateWallpaperDimAlpha(state, 0f)
        }
    }

    private fun stepDimFadeFrame(dt: Float) {
        val state = dimFadeState
        if (!dimFadeActive || state == null || state.dimScrimView == null) {
            stopDimFade()
            return
        }
        val moving = dimFadeSpring.step(dt)
        val pos = dimFadeSpring.position
        if (moving && pos > 0.002f) {
            updateWallpaperDimAlpha(state, pos)
            return
        }
        stopDimFade()
        updateWallpaperDimAlpha(state, 0f)
    }

    private fun stopDimFade() {
        dimFadeActive = false
        dimFadeState = null
        dimFadeSpring.snapTo(0f)
        frameDriver.stop(dimFadeTick)
    }

    private fun elevateCurtainAboveSiblings(state: PanelCurtainState) {
        val curtain = state.curtainView ?: return
        val parent = state.rootView.parent as? ViewGroup ?: return
        if (curtain.parent !== parent) return
        var maxZ = 0f
        for (i in 0 until parent.childCount) {
            val child = parent.getChildAt(i)
            if (!isCurtainOwnedChild(state, child)) {
                maxZ = max(maxZ, child.z)
            }
        }
        for (i in 0 until parent.childCount) {
            val child = parent.getChildAt(i)
            if (isCurtainOwnedChild(state, child)) {
                maxZ += 1f
                runCatching {
                    child.outlineAmbientShadowColor = 0
                    child.outlineSpotShadowColor = 0
                    child.translationZ = maxZ
                }
            }
        }
    }

    private fun clearCurtainElevation(state: PanelCurtainState) {
        val parent = state.rootView.parent as? ViewGroup ?: return
        for (i in 0 until parent.childCount) {
            val child = parent.getChildAt(i)
            if (isCurtainOwnedChild(state, child) && child.translationZ != 0f) {
                runCatching { child.translationZ = 0f }
            }
        }
    }

    private fun isCurtainOwnedChild(state: PanelCurtainState, view: View): Boolean =
        view === state.curtainView ||
            state.primaryMoveViews.contains(view) ||
            state.notificationMoveViews.contains(view)

    // -------------------------------------------------------------------------
    // Panel state discovery & refresh
    // -------------------------------------------------------------------------

    private fun getCachedPanelState(controller: Any?): PanelCurtainState? {
        if (controller == null) return null
        val cached = activeState ?: return null
        return if (activePanelRef?.get() === controller) cached else null
    }

    private fun resolvePanelState(controller: Any?): PanelCurtainState? {
        if (controller == null) return null
        val existing = getCachedPanelState(controller)
        if (existing != null) {
            val valid = if (existing.rootVerified && existing.rootView.isAttachedToWindow) {
                true
            } else {
                val currentRoot = readObjectField(controller, keyguardRootViewField) as? View
                (currentRoot === existing.rootView).also { existing.rootVerified = it }
            }
            if (valid) return existing
        }

        val rootView = readObjectField(controller, keyguardRootViewField) as? View ?: return null
        val created = buildPanelCurtainState(controller, rootView)
        val previous = activeState
        if (previous != null && previous !== created) {
            cleanupPreviousState(previous)
        }
        activePanelRef = WeakReference(controller)
        activeState = created
        return created
    }

    private fun buildPanelCurtainState(controller: Any, rootView: View): PanelCurtainState {
        val notifContainer = readFieldByName(controller, "notificationContainer") as? View
        val notifContainerParent = readFieldByName(controller, "notificationContainerParent") as? View
        val bottomAreaView = readFieldByName(
            readFieldByName(controller, "keyguardBottomAreaInjector"),
            "mKeyguardBottomAreaView",
        ) as? View

        val primaryMoves = ArrayList<View>(2).apply {
            add(rootView)
            if (bottomAreaView != null && bottomAreaView !== rootView && !isDescendantOf(bottomAreaView, rootView)) {
                add(bottomAreaView)
            }
        }

        val notifMoves = ArrayList<View>(2).apply {
            if (notifContainerParent != null && notifContainerParent !== rootView && !isDescendantOf(notifContainerParent, rootView)) {
                add(notifContainerParent)
            }
            if (notifContainer != null && notifContainer !== rootView && !isDescendantOf(notifContainer, rootView)) {
                add(notifContainer)
            }
        }

        val visibilityViews = ArrayList<View>(5).apply {
            addUnique(rootView)
            addUnique(readFieldByName(controller, "keyguardPanelView") as? View)
            addUnique(readFieldByName(controller, "notificationPanelView") as? View)
            addUnique(notifContainerParent)
            addUnique(notifContainer)
        }

        val clockInjector = readFieldByName(controller, "keyguardClockInjector")
        val primaryClock = readFieldByName(clockInjector, "keyguardClockView") as? View
        val secondaryClock = clockInjector?.let { invokeNoArg(it, "getSecondaryClockLayerView") as? View }
        val clockViews = ArrayList<View>(4).apply {
            addUnique(primaryClock)
            if (primaryClock is ViewGroup && primaryClock.childCount > 0) {
                addUnique(primaryClock.getChildAt(0))
            }
            addUnique(secondaryClock)
            if (secondaryClock is ViewGroup && secondaryClock.childCount > 0) {
                addUnique(secondaryClock.getChildAt(0))
            }
        }

        val panelInjector = readFieldByName(controller, "keyguardPanelViewInjector")
        val notifPanelController = panelInjector?.let { invokeNoArg(it, "getNotificationPanelViewController") }
        val isTrackingMethod = notifPanelController?.let {
            runCatching { it.javaClass.getMethod("isTracking").apply { isAccessible = true } }.getOrNull()
        }
        val isClosingMethod = notifPanelController?.let {
            runCatching { it.javaClass.getMethod("isClosing").apply { isAccessible = true } }.getOrNull()
        }

        val scaleResetViews = ArrayList<View>(8).apply {
            addUnique(rootView)
            addUnique(bottomAreaView)
            addUnique(readFieldByName(controller, "keyguardInfoLayer") as? View)
            addUnique(readFieldByName(controller, "keyguardSignatureLayer") as? View)
            addUnique(primaryClock)
            addUnique(notifContainer)
            addUnique(notifContainerParent)
            addUnique(
                readFieldByName(
                    readFieldByName(controller, "keyguardStatusBarViewControllerInject"),
                    "keyguardStatusBarView",
                ) as? View,
            )
        }

        val depthInteractor = readFieldByName(controller, "keyguardDepthInteractor")
        val depthViews = ArrayList<View>(2)
        val deductedImage = readFieldByName(depthInteractor, "deductedImageView") as? View
        if (deductedImage != null && !isDescendantOfAny(deductedImage, primaryMoves) && isDescendantOfAny(deductedImage, notifMoves)) {
            depthViews.addUnique(deductedImage)
        }
        val videoDepthHolder = readFieldByName(depthInteractor, "videoDepthSurfaceHolder")
        val videoForeground = readFieldByName(videoDepthHolder, "foregroundTextureView") as? View
        if (videoForeground != null && !isDescendantOfAny(videoForeground, primaryMoves) && isDescendantOfAny(videoForeground, notifMoves)) {
            depthViews.addUnique(videoForeground)
        }

        return PanelCurtainState(
            controllerRef = WeakReference(controller),
            rootView = rootView,
            primaryMoveViews = primaryMoves,
            notificationMoveViews = notifMoves,
            scaleResetViews = scaleResetViews,
            visibilityViews = visibilityViews,
            clockViews = clockViews,
            primaryClockView = primaryClock,
            secondaryClockView = secondaryClock,
            depthViews = depthViews,
            notifPanelController = notifPanelController,
            isTrackingMethod = isTrackingMethod,
            isClosingMethod = isClosingMethod,
        ).also { state ->
            refreshStateConfig(state)
        }
    }

    private fun cleanupPreviousState(previous: PanelCurtainState) {
        releaseClockPoseHold()
        clearCurtainElevation(previous)
        val oldCurtain = previous.curtainView
        previous.curtainView = null
        previous.appliedPureBlurRadius = -1
        previous.appliedGlassBlurRadius = -1
        previous.appliedMaterialMode = -1
        previous.appliedTintColor = Int.MIN_VALUE
        previous.appliedCornerRadiusPx = -1f
        val oldScrim = previous.dimScrimView
        previous.dimScrimView = null
        previous.appliedDimAlpha = -1f
        previous.hiddenForBouncer = false
        previous.dimFadeStarted = false
        (oldCurtain?.parent as? ViewGroup)?.let { parent -> runCatching { parent.removeView(oldCurtain) } }
        (oldScrim?.parent as? ViewGroup)?.let { parent -> runCatching { parent.removeView(oldScrim) } }
    }

    private fun refreshStateConfig(state: PanelCurtainState) {
        val current = settings
        state.liftRatio = current.liftRatio
        state.dragCurveMaxEase = (current.dragCurvePercent / 100f).coerceIn(0f, 1f)
        state.fadeSpeed = current.fadeSpeed
        state.materialMode = current.materialMode
        val maxDeviceBlur = resolveMaxBlurRadiusPx(state.rootView)
        state.maxPureBlurRadius = min(current.blurRadius, maxDeviceBlur)
        state.glassBlurRadius = current.glassBlurRadius
        state.tintTone = current.tintTone
        state.tintAlphaPercent = current.tintAlphaPercent
        state.cornerRadiusPx = resolveEffectiveCornerRadius(state)
        state.wallpaperDimStrength = current.wallpaperDim
        state.dimFadeStart = (current.dimFadeStartPercent / 100f).coerceIn(0.1f, 0.85f)
        state.surfaceRevealCurve = current.surfaceRevealCurve
        state.depthFadeThreshold = (current.depthFadePercent / 100f).coerceIn(0.1f, 0.6f)
        state.syncNotificationsLift = current.syncNotificationsLift
        state.holdClockPose = current.holdClockPose
    }

    private fun resolveEffectiveCornerRadius(state: PanelCurtainState): Float {
        val controller = state.controllerRef.get()
        val raw = if (controller != null && deviceRadiusField != null) {
            runCatching { deviceRadiusField!!.getFloat(controller) }.getOrDefault(0f)
        } else {
            0f
        }
        val base = if (raw > 0f) raw else state.rootView.context.resources.displayMetrics.density * 36f
        return base * (settings.cornerScalePercent / 100f).coerceIn(0f, 1.5f)
    }

    private fun measureLiftHeight(state: PanelCurtainState): Float {
        val height = state.rootView.height
        return if (height > 0) height.toFloat() else state.rootView.resources.displayMetrics.heightPixels.toFloat()
    }

    private fun resolveTintArgb(view: View, tone: Int, alphaPercent: Int): Int {
        val pct = alphaPercent.coerceIn(0, 85)
        if (pct <= 0) return 0
        val alpha = ((pct / 100f) * 255f).roundToInt().coerceIn(0, 255)
        val rgb = when (tone) {
            LOCKSCREEN_CURTAIN_TINT_DARK -> 0x000000
            LOCKSCREEN_CURTAIN_TINT_LIGHT -> 0xFFFFFF
            else -> {
                val night = (view.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                    Configuration.UI_MODE_NIGHT_YES
                if (night) 0x000000 else 0xFFFFFF
            }
        }
        return (alpha shl 24) or rgb
    }

    private fun mapSurfaceRevealAlpha(normalizedSpan: Float, curve: Int): Float = when (curve) {
        LOCKSCREEN_CURTAIN_SURFACE_SMOOTH -> smoothStep(clampUnit(normalizedSpan))
        LOCKSCREEN_CURTAIN_SURFACE_DELAYED -> smoothStep(((normalizedSpan - 0.25f) / 0.75f).coerceIn(0f, 1f))
        else -> clampUnit(normalizedSpan)
    }

    // -------------------------------------------------------------------------
    // Clock pose hold
    // -------------------------------------------------------------------------

    private fun engageClockPoseHold(state: PanelCurtainState) {
        if (!state.holdClockPose) {
            releaseClockPoseHold()
            return
        }
        val primary = state.primaryClockView ?: return
        val secondary = state.secondaryClockView
        val sameTargets = clockPoseRootRef?.get() === state.rootView &&
            clockPosePrimaryRef?.get() === primary &&
            clockPoseSecondaryRef?.get() === secondary
        if (!sameTargets) {
            clockHeldViews.clear()
            collectClockAnimViews(primary)
            if (secondary != null) collectClockAnimViews(secondary)
            clockPoseRootRef = WeakReference(state.rootView)
            clockPosePrimaryRef = WeakReference(primary)
            clockPoseSecondaryRef = secondary?.let { WeakReference(it) }
        }
        clockPoseHoldForCurtain = true
        clockPoseHoldActive = true
        resetHeldClockViewsToNeutral()
    }

    private fun releaseClockPoseHold() {
        clockPoseHoldForCurtain = false
        clockPoseHoldActive = false
        clockPoseRootRef = null
        clockPosePrimaryRef = null
        clockPoseSecondaryRef = null
        clockHeldViews.clear()
    }

    private fun collectClockAnimViews(clockRoot: View) {
        if (clockRoot !is ViewGroup) return
        var resId = clockAnimContainerResId
        if (resId < 0) {
            resId = runCatching {
                clockRoot.resources.getIdentifier("clock_animation_container", "id", "com.android.systemui")
            }.getOrDefault(0)
            clockAnimContainerResId = resId
        }
        if (resId == 0) return
        val container = clockRoot.findViewById<View>(resId) ?: return
        collectSubtree(container, maxDepth = 12)
    }

    private fun collectSubtree(view: View, maxDepth: Int) {
        if (maxDepth <= 0 || view !is ViewGroup) return
        for (i in 0 until view.childCount) {
            val child = view.getChildAt(i)
            clockHeldViews[child] = true
            collectSubtree(child, maxDepth - 1)
        }
    }

    private fun resetHeldClockViewsToNeutral() {
        runCatching {
            val snapshot = synchronized(clockHeldViews) { clockHeldViews.keys.toList() }
            for (view in snapshot) {
                if (view.scaleX != 1f) view.scaleX = 1f
                if (view.scaleY != 1f) view.scaleY = 1f
                if (view.translationY != 0f) view.translationY = 0f
                if (view.pivotX != 0f) view.pivotX = 0f
                if (view.pivotY != 0f) view.pivotY = 0f
            }
        }
    }

    private fun shouldBlockClockPoseMutation(target: Any?, arg0: Any?, neutralValue: Float): Boolean {
        if (!clockPoseHoldActive) return false
        val view = target as? View ?: return false
        if (clockHeldViews[view] == null) return false
        if (!clockPoseHoldForCurtain) return false
        val root = clockPoseRootRef?.get() ?: return false
        if (root.translationY == 0f || root.alpha <= 0f) return false
        val incoming = arg0 as? Float
        return incoming == null || incoming != neutralValue
    }

    // -------------------------------------------------------------------------
    // Surface transition & audio coordination
    // -------------------------------------------------------------------------

    private fun applyExitSurfaceState(alpha: Float, width: Int, height: Int) {
        val leashes = exitLeashes ?: return
        val txClass = surfaceTransactionClass ?: return
        if (leashes.isEmpty()) return
        try {
            var tx = activeSurfaceTransaction
            if (tx == null) {
                tx = txClass.getDeclaredConstructor().apply { isAccessible = true }.newInstance()
                activeSurfaceTransaction = tx
            }
            var dirty = false
            if (width > 0 && height > 0 && (width != lastCropWidth || height != lastCropHeight)) {
                for (leash in leashes) {
                    if (leash != null) {
                        runCatching {
                            surfaceSetWindowCropMethod?.invoke(tx, leash, width, height)
                        }
                    }
                }
                lastCropWidth = width
                lastCropHeight = height
                dirty = true
            }
            if (lastSurfaceAlpha != alpha) {
                for (leash in leashes) {
                    if (leash != null) {
                        runCatching {
                            surfaceSetAlphaMethod?.invoke(tx, leash, alpha)
                        }
                    }
                }
                lastSurfaceAlpha = alpha
                dirty = true
            }
            if (dirty) {
                surfaceApplyMethod?.invoke(tx)
            }
        } catch (_: Throwable) {
        }
    }

    private fun resetExitSurfaceTransaction() {
        applyExitSurfaceState(1f, lastCropWidth, lastCropHeight)
        exitLeashes = null
        lastSurfaceAlpha = -1f
        lastCropWidth = 0
        lastCropHeight = 0
        val tx = activeSurfaceTransaction
        activeSurfaceTransaction = null
        if (tx != null) {
            runCatching { invokeNoArg(tx, "close") }
        }
    }

    private fun invokePendingExitTransitionCallback() {
        val params = exitTransitionParams ?: return
        exitTransitionParams = null
        runCatching {
            val startTx = invokeNoArg(params, "getStartTransaction")
            val invokeMethod = params.javaClass.methods.firstOrNull {
                it.name == "invokeCallback" && it.parameterCount == 1
            }
            invokeMethod?.invoke(params, startTx)
        }
    }

    private fun playUnlockSoundEarly(injector: Any) {
        try {
            val mediator = readFieldByName(injector, "keyguardViewMediator") ?: return
            val soundId = readIntByName(mediator, "mUnlockSoundId")
            if (soundId != 0 && readFieldByName(mediator, "mLockSounds") != null) {
                invokeMethod(mediator, "playSound", Int::class.javaPrimitiveType!!, soundId)
                suppressedUnlockSoundId = soundId
                suppressedUnlockSoundUntilMs = SystemClock.uptimeMillis() + 2500L
            }
        } catch (_: Throwable) {
            suppressedUnlockSoundId = null
        }
    }

    // -------------------------------------------------------------------------
    // Element helpers & velocity tracking
    // -------------------------------------------------------------------------

    private fun snapshotDepthInitialTranslation(state: PanelCurtainState) {
        if (state.depthViews.isEmpty() || state.depthInitialTranslationY != null) return
        state.depthInitialTranslationY = FloatArray(state.depthViews.size) { index ->
            state.depthViews[index].translationY
        }
    }

    private fun restoreDepthInitialTranslation(state: PanelCurtainState) {
        val baseYs = state.depthInitialTranslationY
        for (i in 0 until state.depthViews.size) {
            val view = state.depthViews[i]
            val baseY = if (baseYs != null && i < baseYs.size) baseYs[i] else 0f
            setTranslationYIfChanged(view, baseY)
            setAlphaIfChanged(view, 1f)
        }
        state.depthInitialTranslationY = null
    }

    private fun fadeOutDepthLayer(controller: Any) {
        val ctor = animConfigCtor ?: return
        val ease = deductedViewEaseValue ?: return
        runCatching {
            val depthInteractor = readFieldByName(controller, "keyguardDepthInteractor") ?: return
            val animConfig = ctor.newInstance()
            val setEase = animConfig.javaClass.methods.firstOrNull { it.name == "setEase" && it.parameterCount == 1 }
            setEase?.invoke(animConfig, ease)
            val setDepthAlpha = depthInteractor.javaClass.methods.firstOrNull {
                it.name == "setDepthTransitionAlpha" && it.parameterCount == 3
            }
            setDepthAlpha?.invoke(depthInteractor, 0f, animConfig, false)
        }
    }

    private fun resetElementScales(state: PanelCurtainState) {
        for (i in 0 until state.scaleResetViews.size) {
            val view = state.scaleResetViews[i]
            if (view.scaleX != 1f || view.scaleY != 1f) {
                view.scaleX = 1f
                view.scaleY = 1f
            }
            if (view.transitionAlpha != 1f) {
                view.transitionAlpha = 1f
            }
        }
    }

    private fun ensureVisibleTargets(state: PanelCurtainState) {
        for (i in 0 until state.visibilityViews.size) {
            val view = state.visibilityViews[i]
            if (view.visibility != View.VISIBLE) {
                view.visibility = View.VISIBLE
            }
        }
    }

    private fun forceClockOpacityVisible(state: PanelCurtainState, recurseChildren: Boolean) {
        for (i in 0 until state.clockViews.size) {
            val view = state.clockViews[i]
            if (view.transitionAlpha != 1f) view.transitionAlpha = 1f
            setAlphaIfChanged(view, 1f)
            if (recurseChildren) forceVisibleSubtreeOpacity(view, depth = 3)
        }
    }

    private fun forceVisibleSubtreeOpacity(view: View, depth: Int) {
        if (depth <= 0) return
        if (view.visibility == View.VISIBLE) {
            if (view.transitionAlpha != 1f) view.transitionAlpha = 1f
            setAlphaIfChanged(view, 1f)
        }
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                forceVisibleSubtreeOpacity(view.getChildAt(i), depth - 1)
            }
        }
    }

    private fun restoreVisualOpacity(state: PanelCurtainState) {
        resetElementScales(state)
        setAlphaIfChanged(state.rootView, 1f)
        ensureVisibleTargets(state)
        for (i in 0 until state.scaleResetViews.size) {
            setAlphaIfChanged(state.scaleResetViews[i], 1f)
        }
        for (i in 0 until state.visibilityViews.size) {
            setAlphaIfChanged(state.visibilityViews[i], 1f)
        }
        forceClockOpacityVisible(state, recurseChildren = false)
        for (i in 0 until state.primaryMoveViews.size) {
            setAlphaIfChanged(state.primaryMoveViews[i], 1f)
        }
    }

    private fun setInterceptInvisible(state: PanelCurtainState) {
        if (state.interceptInvisibleSet) return
        val controller = state.controllerRef.get() ?: return
        val field = interceptInvisibleField ?: return
        runCatching {
            field.setBoolean(controller, true)
            state.interceptInvisibleSet = true
        }
    }

    private fun clearInterceptInvisible(state: PanelCurtainState?) {
        if (state == null || !state.interceptInvisibleSet) return
        state.interceptInvisibleSet = false
        val controller = state.controllerRef.get() ?: return
        val field = interceptInvisibleField ?: return
        runCatching { field.setBoolean(controller, false) }
    }

    private fun isPanelActivelyTracking(state: PanelCurtainState): Boolean {
        val controller = state.controllerRef.get()
        if (readBooleanField(controller, isGoingToDismissKeyguardField)) return false
        val panel = state.notifPanelController ?: return true
        return try {
            if (state.isClosingMethod?.invoke(panel) == true) return false
            state.isTrackingMethod?.let { it.invoke(panel) == true } ?: true
        } catch (_: Throwable) {
            true
        }
    }

    private fun canDismissLockScreen(controller: Any?): Boolean {
        val method = canDismissLockScreenMethod ?: return true
        val stateController = readObjectField(controller, keyguardStateControllerField) ?: return true
        return runCatching { method.invoke(stateController) == true }.getOrDefault(true)
    }

    private fun resetVelocitySamples() {
        velocityHead = 0
        velocityCount = 0
    }

    private fun recordVelocitySample(progress: Float, timestampMs: Long) {
        if (velocityCount > 0) {
            val lastIdx = (velocityHead + velocityCount - 1) % 8
            val lastTs = velocityTimestamps[lastIdx]
            if (timestampMs == lastTs) {
                velocityPositions[lastIdx] = progress
                return
            } else if (timestampMs < lastTs) {
                resetVelocitySamples()
            }
        }
        val insertIdx = if (velocityCount < 8) {
            ((velocityHead + velocityCount) % 8).also { velocityCount++ }
        } else {
            velocityHead.also { velocityHead = (velocityHead + 1) % 8 }
        }
        velocityTimestamps[insertIdx] = timestampMs
        velocityPositions[insertIdx] = progress
    }

    private fun computeGestureVelocity(): Float {
        if (velocityCount < 2) return 0f
        val now = SystemClock.uptimeMillis()
        var lastOffset = velocityCount - 1
        var latestIdx = (velocityHead + lastOffset) % 8
        var latestTs = velocityTimestamps[latestIdx]
        if (now - latestTs > 180L) return 0f

        if (velocityCount >= 3) {
            val prevOffset = velocityCount - 2
            val prevIdx = (velocityHead + prevOffset) % 8
            if (latestTs - velocityTimestamps[prevIdx] < 4L &&
                abs(velocityPositions[latestIdx] - velocityPositions[prevIdx]) < 5e-4f
            ) {
                latestTs = velocityTimestamps[prevIdx]
                lastOffset = prevOffset
                latestIdx = prevIdx
            }
        }

        val latestPos = velocityPositions[latestIdx]
        var sumW = 0.0
        var sumWT = 0.0
        var sumWP = 0.0
        var sumWTT = 0.0
        var sumWTP = 0.0
        var used = 0
        var oldestPos = latestPos
        var oldestTs = latestTs

        var offset = lastOffset
        while (offset >= 0) {
            val idx = (velocityHead + offset) % 8
            val ts = velocityTimestamps[idx]
            val age = latestTs - ts
            if (age > 85L && used >= 2) break
            val pos = velocityPositions[idx]
            val dt = (ts - latestTs).toDouble()
            val weight = max(0.0, 1.0 - (age / 85.0)) * 2.0 + 1.0
            sumW += weight
            val wt = weight * dt
            sumWT += wt
            sumWP += weight * pos
            sumWTT += dt * wt
            sumWTP += wt * pos
            oldestPos = pos
            oldestTs = ts
            used++
            offset--
        }

        if (used < 2) return 0f
        val denom = (sumWTT * sumW) - (sumWT * sumWT)
        val slopePerMs = if (abs(denom) > 0.001) {
            (((sumW * sumWTP) - (sumWT * sumWP)) / denom).toFloat()
        } else {
            val span = latestTs - oldestTs
            if (span > 0L) (latestPos - oldestPos) / span else 0f
        }
        return (slopePerMs * 1000f).coerceIn(-11f, 11f)
    }

    // -------------------------------------------------------------------------
    // Material APIs (Background Blur, Soft Glass & Translucent Veil)
    // -------------------------------------------------------------------------

    private fun resolveMaterialApis(classLoader: ClassLoader) {
        if (!miBlurResolved) {
            miBlurResolved = true
            val intType = Int::class.javaPrimitiveType!!
            val boolType = Boolean::class.javaPrimitiveType!!
            val floatType = Float::class.javaPrimitiveType!!
            passWindowBlurMethod = findViewMethod("setPassWindowBlurEnabled", boolType)
            viewBlurModeMethod = findViewMethod("setMiViewBlurMode", intType)
            backgroundBlurModeMethod = findViewMethod("setMiBackgroundBlurMode", intType)
            backgroundBlurRadiusMethod = findViewMethod("setMiBackgroundBlurRadius", intType)
            disableContainBelowMethod = findViewMethod("disableMiBackgroundContainBelow", boolType)
            viewMaterialTypeMethod = findViewMethod("setMiViewMaterialType", intType)
            viewGlassMethod = findViewMethod("setMiGlass", FloatArray::class.java)
            viewGlassBlurRadiusMethod = findViewMethod("setMiGlassBlurRadius", intType, intType)
            viewGlassSdfMaxSizeMethod = findViewMethod("setMiGlassSdfMaxSize", floatType, floatType)
        }
        if (miGlassCompatClass == null) {
            miGlassCompatClass = runCatching {
                Class.forName(MI_GLASS_COMPAT_CLASS, false, classLoader)
            }.getOrNull()
        }
        if (glassTokenClass == null) {
            glassTokenClass = runCatching {
                Class.forName(MIUIX_GLASS_TOKEN_CLASS, false, classLoader)
            }.getOrNull()
        }
    }

    private fun applyPureBlurRadius(view: View, radiusPx: Int) {
        runCatching {
            passWindowBlurMethod?.invoke(view, true)
            viewBlurModeMethod?.invoke(view, 1)
            backgroundBlurModeMethod?.invoke(view, 1)
            backgroundBlurRadiusMethod?.invoke(view, radiusPx)
            disableContainBelowMethod?.invoke(view, true)
        }
    }

    private fun clearPureBlur(view: View) {
        runCatching {
            backgroundBlurRadiusMethod?.invoke(view, 0)
            backgroundBlurModeMethod?.invoke(view, 0)
            viewBlurModeMethod?.invoke(view, 0)
            passWindowBlurMethod?.invoke(view, false)
        }
    }

    private fun applySoftGlassToCurtain(view: View, glassBlurRadius: Int): Boolean {
        return try {
            passWindowBlurMethod?.invoke(view, true)
            viewBlurModeMethod?.invoke(view, 1)
            backgroundBlurModeMethod?.invoke(view, 1)
            backgroundBlurRadiusMethod?.invoke(view, 0)
            disableContainBelowMethod?.invoke(view, true)

            applyMaterialType(view, 1)
            applyGlassBlurRadius(view, glassBlurRadius, glassBlurRadius)
            applyGlassSdfMaxSize(view)

            var recipe = resolveCurtainGlassRecipe(view)
            val prefs = preferencesRef
            if (prefs != null) {
                val globalGlass = readSoftGlassSettings(prefs)
                if (globalGlass.enabled) {
                    recipe = tuneSoftGlass(recipe, globalGlass, standaloneBackground = true)
                }
            }
            applyGlassParameters(view, recipe)
        } catch (_: Throwable) {
            false
        }
    }

    private fun clearSoftGlassMaterial(view: View) {
        runCatching {
            applyMaterialType(view, 0)
            applyGlassParameters(view, FloatArray(42))
        }
    }

    private fun applyMaterialType(view: View, materialType: Int) {
        val compat = miGlassCompatClass
        if (compat != null) {
            val ok = runCatching {
                compat.getMethod("setMiViewMaterialTypeCompat", Int::class.javaPrimitiveType, View::class.java)
                    .invoke(null, materialType, view)
                true
            }.getOrDefault(false)
            if (ok) return
        }
        viewMaterialTypeMethod?.invoke(view, materialType)
    }

    private fun applyGlassBlurRadius(view: View, smallRadius: Int, bigRadius: Int) {
        val compat = miGlassCompatClass
        if (compat != null) {
            val ok = runCatching {
                compat.getMethod(
                    "setMiGlassBlurRadius",
                    View::class.java,
                    Int::class.javaPrimitiveType,
                    Int::class.javaPrimitiveType,
                ).invoke(null, view, smallRadius, bigRadius)
                true
            }.getOrDefault(false)
            if (ok) return
        }
        viewGlassBlurRadiusMethod?.invoke(view, smallRadius, bigRadius)
    }

    private fun applyGlassSdfMaxSize(view: View) {
        val w = view.width.toFloat()
        val h = view.height.toFloat()
        if (w <= 0f || h <= 0f) return
        val compat = miGlassCompatClass
        if (compat != null) {
            val ok = runCatching {
                compat.getMethod(
                    "setMiGlassSdfMaxSizeCompat",
                    View::class.java,
                    Float::class.javaPrimitiveType,
                    Float::class.javaPrimitiveType,
                ).invoke(null, view, w, h)
                true
            }.getOrDefault(false)
            if (ok) return
        }
        runCatching { viewGlassSdfMaxSizeMethod?.invoke(view, w, h) }
    }

    private fun applyGlassParameters(view: View, recipe: FloatArray): Boolean {
        val compat = miGlassCompatClass
        if (compat != null) {
            val ok = runCatching {
                compat.getMethod("setMiGlassCompat", View::class.java, FloatArray::class.java)
                    .invoke(null, view, recipe)
                true
            }.getOrDefault(false)
            if (ok) return true
        }
        val method = viewGlassMethod ?: return false
        method.invoke(view, recipe)
        return true
    }

    private fun resolveCurtainGlassRecipe(view: View): FloatArray {
        cachedNativeGlassRecipe?.let { return it.copyOf() }

        val fromRes = runCatching {
            val res = view.context.resources
            val id = res.getIdentifier("notification_glass_params_normal", "array", "com.android.systemui")
            if (id != 0) {
                val strings = res.getStringArray(id)
                if (strings.size >= 42) {
                    FloatArray(42) { index -> strings[index].toFloatOrNull() ?: 0f }
                } else {
                    null
                }
            } else {
                null
            }
        }.getOrNull()

        val resolved = fromRes ?: extractGlassTokenRecipe() ?: FALLBACK_CURTAIN_GLASS_RECIPE
        cachedNativeGlassRecipe = resolved.copyOf()
        return resolved.copyOf()
    }

    private fun extractGlassTokenRecipe(): FloatArray? {
        val tokenCls = glassTokenClass ?: return null
        return runCatching {
            val token = tokenCls.getField("Glass_Common_Small_Thin").get(null) ?: return null
            val out = FloatArray(42)
            fun field(obj: Any?, name: String): Any? =
                if (obj == null) null else runCatching { obj.javaClass.getField(name).get(obj) }.getOrNull()
            fun floatVal(obj: Any?, name: String): Float = (field(obj, name) as? Number)?.toFloat() ?: 0f
            fun copyFloats(obj: Any?, name: String, dstOffset: Int, len: Int) {
                val arr = field(obj, name) as? FloatArray ?: return
                System.arraycopy(arr, 0, out, dstOffset, min(arr.size, len))
            }

            field(token, "blend")?.let { blend ->
                copyFloats(blend, "luminanceValues", 0, 4)
                out[4] = floatVal(blend, "luminanceAmount")
                out[5] = floatVal(blend, "saturation")
                out[6] = floatVal(blend, "brightness")
                out[7] = floatVal(blend, "darker")
                copyFloats(blend, "darkerRange", 8, 2)
            }
            field(token, "inner")?.let { inner ->
                out[10] = floatVal(inner, "bottom")
                copyFloats(inner, "color", 11, 4)
                out[15] = floatVal(inner, "colorWhite")
                out[16] = floatVal(inner, "colorMix")
                out[17] = floatVal(inner, "colorPow")
                out[18] = 1f
            }
            field(token, "shape")?.let { shape ->
                out[19] = floatVal(shape, "edge")
                out[20] = floatVal(shape, "edgePow")
                out[21] = floatVal(shape, "thickness")
                out[22] = floatVal(shape, "reflectOffset")
            }
            field(token, "reflect")?.let { reflect ->
                out[23] = floatVal(reflect, "lighten")
                out[24] = floatVal(reflect, "strength")
            }
            field(token, "directionalLight")?.let { light ->
                copyFloats(light, "color", 25, 3)
                out[28] = floatVal(light, "bottom")
                out[29] = floatVal(light, "colorWhite")
                out[30] = floatVal(light, "colorMix")
                out[31] = floatVal(light, "colorPow")
            }
            field(token, "refract")?.let { refract ->
                out[32] = floatVal(refract, "ior")
            }
            field(token, "blurBg")?.let { blurBg ->
                out[33] = floatVal(blurBg, "saturation")
                out[34] = floatVal(blurBg, "brightness")
                out[35] = floatVal(blurBg, "burn")
            }
            field(token, "mask")?.let { mask ->
                copyFloats(mask, "pressRingStrength", 40, 2)
            }
            out
        }.getOrNull()
    }

    private fun resolveMaxBlurRadiusPx(view: View): Int {
        if (cachedMaxBlurRadiusPx > 0) return cachedMaxBlurRadiusPx
        val resolved = runCatching {
            val res = view.context.resources
            val combinedId = res.getIdentifier("combined_blur_max_radius", "dimen", "com.android.systemui")
            if (combinedId != 0) {
                val px = res.getDimensionPixelSize(combinedId)
                if (px > 0) return@runCatching px
            }
            val notifId = res.getIdentifier("notification_container_blur_radius", "dimen", "com.android.systemui")
            if (notifId != 0) {
                val px = res.getDimensionPixelSize(notifId)
                if (px > 0) return@runCatching px
            }
            max(1, (res.displayMetrics.density * 40f).roundToInt())
        }.getOrDefault(100)
        cachedMaxBlurRadiusPx = resolved
        return resolved
    }

    private fun applyRoundedOutline(view: View, cornerRadius: Float, enabled: Boolean) {
        runCatching {
            if (!enabled) {
                view.clipToOutline = false
                view.outlineProvider = null
            } else {
                view.outlineProvider = object : ViewOutlineProvider() {
                    override fun getOutline(v: View, outline: Outline) {
                        val w = v.width
                        val h = v.height
                        if (w > 0 && h > 0) {
                            outline.setRoundRect(0, 0, w, h, cornerRadius.coerceAtLeast(0f))
                        } else {
                            outline.setEmpty()
                        }
                    }
                }
                view.clipToOutline = true
            }
        }
    }

    // -------------------------------------------------------------------------
    // Utilities & reflection helpers
    // -------------------------------------------------------------------------

    private fun isCurtainEnabled(): Boolean =
        ModuleSafetyRuntime.allows(SafetySection.LOCKSCREEN) && settings.enabled

    private fun resolveUpdateWallpaperStateAnim(cls: Class<*>): Method? {
        updateWallpaperStateAnimMethod?.let { return it }
        val resolved = runCatching {
            cls.declaredMethods.firstOrNull {
                it.name == "updateKeyguardWallpaperStateAnim" && it.parameterCount == 6
            }?.apply { isAccessible = true }
        }.getOrNull()
        if (resolved != null) updateWallpaperStateAnimMethod = resolved
        return resolved
    }

    private fun findViewMethod(name: String, vararg paramTypes: Class<*>): Method? =
        runCatching {
            View::class.java.getDeclaredMethod(name, *paramTypes).apply { isAccessible = true }
        }.getOrNull()

    private fun findField(cls: Class<*>, name: String): Field? {
        var current: Class<*>? = cls
        while (current != null) {
            val found = runCatching {
                current.getDeclaredField(name).apply { isAccessible = true }
            }.getOrNull()
            if (found != null) return found
            current = current.superclass
        }
        return null
    }

    private fun readFieldByName(target: Any?, name: String): Any? {
        if (target == null) return null
        return runCatching { findField(target.javaClass, name)?.get(target) }.getOrNull()
    }

    private fun readBooleanByName(target: Any?, name: String): Boolean {
        if (target == null) return false
        return runCatching { findField(target.javaClass, name)?.getBoolean(target) == true }.getOrDefault(false)
    }

    private fun writeBooleanByName(target: Any, name: String, value: Boolean) {
        findField(target.javaClass, name)?.setBoolean(target, value)
    }

    private fun readIntByName(target: Any?, name: String): Int {
        if (target == null) return 0
        return runCatching { findField(target.javaClass, name)?.getInt(target) ?: 0 }.getOrDefault(0)
    }

    private fun readObjectField(target: Any?, field: Field?): Any? {
        if (target == null || field == null) return null
        return runCatching { field.get(target) }.getOrNull()
    }

    private fun readBooleanField(target: Any?, field: Field?): Boolean {
        if (target == null || field == null) return false
        return runCatching { field.getBoolean(target) }.getOrDefault(false)
    }

    private fun invokeNoArg(target: Any, methodName: String): Any? =
        runCatching {
            target.javaClass.getMethod(methodName).apply { isAccessible = true }.invoke(target)
        }.getOrNull()

    private fun invokeMethod(target: Any, methodName: String, paramType: Class<*>, arg: Any?): Any? =
        target.javaClass.getMethod(methodName, paramType).apply { isAccessible = true }.invoke(target, arg)

    private fun isDescendantOf(child: View, ancestor: View): Boolean {
        var current: View? = child
        repeat(32) {
            val parent = current?.parent as? View ?: return false
            if (parent === ancestor) return true
            current = parent
        }
        return false
    }

    private fun isDescendantOfAny(child: View, ancestors: List<View>): Boolean {
        for (i in 0 until ancestors.size) {
            if (isDescendantOf(child, ancestors[i])) return true
        }
        return false
    }

    private fun ArrayList<View>.addUnique(view: View?) {
        if (view != null && !contains(view)) add(view)
    }

    private fun setAlphaIfChanged(view: View?, alpha: Float) {
        if (view != null && view.alpha != alpha) view.alpha = alpha
    }

    private fun setTranslationYIfChanged(view: View?, ty: Float) {
        if (view != null && view.translationY != ty) view.translationY = ty
    }

    private fun clampUnit(value: Float): Float = value.coerceIn(0f, 1f)

    private fun smoothStep(t: Float): Float = t * t * (3f - 2f * t)

    private fun mapSwipeToCurtainProgress(swipeUpProgress: Float, liftRatio: Float, maxEase: Float): Float {
        val ratio = liftRatio.coerceIn(0.2f, 1.0f)
        val ease = ((1f / ratio) - 1f).coerceIn(0f, maxEase.coerceIn(0f, 1f))
        return (1f + (1f - swipeUpProgress) * ease) * ratio * swipeUpProgress
    }

    // -------------------------------------------------------------------------
    // Supporting state, spring, frame driver & dim scrim view
    // -------------------------------------------------------------------------

    private class PanelCurtainState(
        val controllerRef: WeakReference<Any>,
        val rootView: View,
        val primaryMoveViews: ArrayList<View>,
        val notificationMoveViews: ArrayList<View>,
        val scaleResetViews: ArrayList<View>,
        val visibilityViews: ArrayList<View>,
        val clockViews: ArrayList<View>,
        val primaryClockView: View?,
        val secondaryClockView: View?,
        val depthViews: ArrayList<View>,
        val notifPanelController: Any?,
        val isTrackingMethod: Method?,
        val isClosingMethod: Method?,
    ) {
        var curtainView: View? = null
        var dimScrimView: CurtainDimScrimView? = null
        var depthInitialTranslationY: FloatArray? = null
        var maxTrackedProgress = 0f
        var liftRatio = LOCKSCREEN_CURTAIN_LIFT_RATIO_DEFAULT
        var dragCurveMaxEase = LOCKSCREEN_CURTAIN_DRAG_CURVE_DEFAULT / 100f
        var fadeSpeed = LOCKSCREEN_CURTAIN_FADE_SPEED_DEFAULT
        var maxPureBlurRadius = LOCKSCREEN_CURTAIN_BLUR_RADIUS_DEFAULT
        var glassBlurRadius = LOCKSCREEN_CURTAIN_GLASS_BLUR_DEFAULT
        var materialMode = LOCKSCREEN_CURTAIN_MATERIAL_GLASS
        var tintTone = LOCKSCREEN_CURTAIN_TINT_AUTO
        var tintAlphaPercent = LOCKSCREEN_CURTAIN_TINT_ALPHA_DEFAULT
        var liftHeightPx = 0f
        var cornerRadiusPx = 0f
        var appliedPureBlurRadius = -1
        var appliedGlassBlurRadius = -1
        var appliedTintColor = Int.MIN_VALUE
        var appliedCornerRadiusPx = -1f
        var appliedDimAlpha = -1f
        var wallpaperDimStrength = LOCKSCREEN_CURTAIN_WALLPAPER_DIM_DEFAULT
        var dimFadeStart = LOCKSCREEN_CURTAIN_DIM_FADE_START_DEFAULT / 100f
        var surfaceRevealCurve = LOCKSCREEN_CURTAIN_SURFACE_LINEAR
        var depthFadeThreshold = LOCKSCREEN_CURTAIN_DEPTH_FADE_DEFAULT / 100f
        var syncNotificationsLift = true
        var holdClockPose = true
        var appliedMaterialMode = -1
        var dragging = false
        var parkedOffscreen = false
        var hiddenForBouncer = false
        var dimFadeStarted = false
        var dimFadeStartMs = 0L
        var interceptInvisibleSet = false
        var rootVerified = false
        var lastSwipeProgress = Float.NaN
        var lastCanDismiss = false
    }

    private class CurtainSpring {
        var position = 0f
        var velocity = 0f
        var target = 0f
        var stiffness = 320f
        var damping = 26f
        var maxStep = 1.6f / max(sqrt(320.0).toFloat(), 26f)
        var settled = true

        fun snapTo(value: Float) {
            position = value
            target = value
            velocity = 0f
            settled = true
        }

        fun stop() {
            target = position
            velocity = 0f
            settled = true
        }

        fun start(target: Float, initialVelocity: Float, stiffness: Float, damping: Float) {
            this.velocity = initialVelocity
            this.target = target
            this.stiffness = stiffness.coerceIn(1f, 4000f)
            this.damping = damping.coerceIn(1f, 400f)
            this.maxStep = 1.6f / max(sqrt(this.stiffness.toDouble()).toFloat(), this.damping)
            this.settled = abs(position - this.target) < 0.002f && abs(velocity) < 0.02f
        }

        fun step(dt: Float): Boolean {
            if (settled) return false
            val subSteps = if (dt > maxStep) ceil(dt / maxStep).toInt().coerceAtMost(8) else 1
            val h = dt / subSteps
            for (i in 0 until subSteps) {
                val force = -stiffness * (position - target) - damping * velocity
                velocity += force * h
                position += velocity * h
                if (abs(position - target) < 0.002f && abs(velocity) < 0.02f) {
                    position = target
                    velocity = 0f
                    settled = true
                    return false
                }
            }
            return true
        }
    }

    private class CurtainFrameDriver : Choreographer.FrameCallback {
        private val handler = Handler(Looper.getMainLooper())
        private val callbacks = ArrayList<(Float) -> Unit>(4)
        private val pendingSet = IdentityHashMap<(Float) -> Unit, Boolean>()
        private var choreographer: Choreographer? = null
        private var posted = false
        private var lastFrameNanos = 0L

        fun start(callback: (Float) -> Unit) {
            if (Looper.myLooper() != Looper.getMainLooper()) {
                handler.post { start(callback) }
                return
            }
            if (!pendingSet.containsKey(callback)) {
                val wasEmpty = callbacks.isEmpty()
                callbacks.add(callback)
                pendingSet[callback] = true
                if (wasEmpty) lastFrameNanos = 0L
            }
            scheduleNext()
        }

        fun stop(callback: (Float) -> Unit) {
            if (Looper.myLooper() != Looper.getMainLooper()) {
                handler.post { stop(callback) }
                return
            }
            if (pendingSet.remove(callback) != null) {
                callbacks.remove(callback)
            }
        }

        private fun scheduleNext() {
            if (posted || callbacks.isEmpty()) return
            posted = true
            val c = choreographer ?: Choreographer.getInstance().also { choreographer = it }
            c.postFrameCallback(this)
        }

        override fun doFrame(frameTimeNanos: Long) {
            posted = false
            val prev = lastFrameNanos
            lastFrameNanos = frameTimeNanos
            if (callbacks.isEmpty()) {
                lastFrameNanos = 0L
                return
            }
            val rawDt = if (prev == 0L) 1f / 60f else (frameTimeNanos - prev) / 1_000_000_000f
            val dt = rawDt.coerceIn(1f / 240f, 1f / 30f)
            val subFrames = (dt / (1f / 60f)).roundToInt().coerceIn(1, 4)
            val stepDt = dt / subFrames

            for (s in 0 until subFrames) {
                val snapshot = callbacks.toTypedArray()
                for (cb in snapshot) {
                    if (pendingSet.containsKey(cb)) {
                        cb(stepDt)
                    }
                }
            }
            if (callbacks.isNotEmpty()) {
                scheduleNext()
            } else {
                lastFrameNanos = 0L
            }
        }
    }

    /**
     * Fullscreen black scrim placed behind the lockscreen root view. Draws the dimming region
     * exposed below the rising overlay layer, plus subtle rounded-corner wedges matching the
     * scaled corner radius at the overlay's bottom and top edges.
     */
    private class CurtainDimScrimView(context: Context) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF000000.toInt() }
        private val bottomLeftWedge = Path()
        private val bottomRightWedge = Path()
        private val topLeftWedge = Path()
        private val topRightWedge = Path()
        private var cutY = 0f
        private var radiusPx = -1f
        private var roundedRadiusInt = -1

        init {
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            isClickable = false
            isFocusable = false
        }

        fun updateBottomCut(newCutY: Float, newRadiusPx: Float) {
            val radiusChanged = newRadiusPx != radiusPx
            val yChanged = if (newCutY <= 0f || newCutY >= height) {
                newCutY != cutY
            } else {
                abs(newCutY - cutY) >= 0.5f
            }
            if (radiusChanged) {
                radiusPx = newRadiusPx
                rebuildCornerWedges(newRadiusPx.roundToInt())
            }
            if (radiusChanged || yChanged) {
                cutY = newCutY
                invalidate()
            }
        }

        private fun rebuildCornerWedges(r: Int) {
            roundedRadiusInt = if (r > 0) r else -1
            bottomLeftWedge.reset()
            bottomRightWedge.reset()
            topLeftWedge.reset()
            topRightWedge.reset()
            if (r <= 0) return

            val rf = r.toFloat()
            val square = Path().apply { addRect(0f, 0f, rf, rf, Path.Direction.CW) }
            val circle = Path()

            circle.addCircle(rf, 0f, rf, Path.Direction.CW)
            bottomLeftWedge.op(square, circle, Path.Op.DIFFERENCE)

            circle.reset()
            circle.addCircle(0f, 0f, rf, Path.Direction.CW)
            bottomRightWedge.op(square, circle, Path.Op.DIFFERENCE)

            circle.reset()
            circle.addCircle(rf, rf, rf, Path.Direction.CW)
            topLeftWedge.op(square, circle, Path.Op.DIFFERENCE)

            circle.reset()
            circle.addCircle(0f, rf, rf, Path.Direction.CW)
            topRightWedge.op(square, circle, Path.Op.DIFFERENCE)
        }

        override fun onDraw(canvas: Canvas) {
            val w = width
            val h = height
            if (w <= 0 || h <= 0) return
            val clampedY = cutY.coerceIn(0f, h.toFloat())
            canvas.drawRect(0f, clampedY, w.toFloat(), h.toFloat(), paint)

            val r = roundedRadiusInt
            if (r <= 0) return
            val rf = r.toFloat()
            val topEdge = clampedY - h.toFloat()
            if (topEdge + rf > 0f) {
                canvas.save()
                canvas.translate(0f, topEdge)
                canvas.drawPath(topLeftWedge, paint)
                canvas.translate((w - r).toFloat(), 0f)
                canvas.drawPath(topRightWedge, paint)
                canvas.restore()
            }
            canvas.save()
            canvas.translate(0f, clampedY - rf)
            canvas.drawPath(bottomLeftWedge, paint)
            canvas.translate((w - r).toFloat(), 0f)
            canvas.drawPath(bottomRightWedge, paint)
            canvas.restore()
        }
    }

    companion object {
        private const val KEYGUARD_PANEL_VIEW_CONTROLLER_CLASS =
            "com.android.keyguard.panel.KeyguardPanelViewController"
        private const val KEYGUARD_ANIM_UTILS_CLASS =
            "com.android.keyguard.utils.AnimUtils"
        private const val MIUIX_ANIM_CONFIG_CLASS =
            "miuix.animation.base.AnimConfig"
        private const val KEYGUARD_STATE_CONTROLLER_CLASS =
            "com.android.systemui.statusbar.policy.KeyguardStateController"
        private const val STATUS_BAR_KEYGUARD_BOUNCER_CALLBACK_CLASS =
            "com.android.systemui.statusbar.phone.StatusBarKeyguardViewManager\$1"
        private const val MIUI_KEYGUARD_WALLPAPER_MANAGER_CLASS =
            "com.android.keyguard.wallpaper.MiuiKeyguardWallPaperManager"
        private const val KEYGUARD_VIEW_MEDIATOR_CLASS =
            "com.android.systemui.keyguard.KeyguardViewMediator"
        private const val KEYGUARD_UPDATE_MONITOR_INJECTOR_CLASS =
            "com.android.keyguard.injector.KeyguardUpdateMonitorInjector"
        private const val MI_GLASS_COMPAT_CLASS =
            "com.miui.systemui.util.MiGlassCompat"
        private const val MIUIX_GLASS_TOKEN_CLASS =
            "miuix.theme.token.GlassToken"

        private val FALLBACK_CURTAIN_GLASS_RECIPE = floatArrayOf(
            0.5f, 1.0f, 0.0f, 1.0f, 0.2f, 2.0f, 0.2f, 0.0f, 0.6f, 0.8f,
            0.04f, 0.9f, 0.9f, 0.9f, 1.0f, 0.0f, 1.0f, 1.0f, 1.0f, 60.0f,
            4.0f, 80.0f, 600.0f, 1.0f, 0.8f, -0.4f, 0.6f, -0.8f, 1.4f, 0.8f,
            1.4f, 3.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f,
            0.0f, 0.0f,
        )
    }
}
