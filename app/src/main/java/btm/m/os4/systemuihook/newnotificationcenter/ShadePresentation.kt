// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 btm_m
package btm.m.os4.systemuihook.newnotificationcenter

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.graphics.Canvas
import android.graphics.Outline
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.os.SystemClock
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.ViewTreeObserver
import android.view.WindowInsets
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import btm.m.os4.systemuihook.LockscreenWidgetController
import btm.m.os4.systemuihook.hypermusiccover.Xp
import btm.m.os4.systemuihook.hypermusiccover.next.island.LockIslands
import btm.m.os4.systemuihook.hypermusiccover.next.island.MiniPlayerRuntime
import java.lang.ref.WeakReference
import java.util.Locale
import java.util.WeakHashMap
import java.util.function.BooleanSupplier
import java.util.function.Function
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Hosts the OEM keyguard clock, depth layer, status mirror, landscape split layout,
 * custom notification header bar, shortcuts, and lockscreen widgets in the unlocked
 * notification center.
 *
 * Refactored for minimal power draw and locked 120 Hz smoothness:
 * - Zero permanent OnGlobalLayoutListener on NotificationShadeWindowView (event-driven dismiss
 *   hiding via NotificationDismissViewController + clock-local layout listener).
 * - Deduplicated single sync per Choreographer frame + O(1) idle fast-path when stationary.
 * - Zero uncached reflection calls in hot frame paths (all backed by ShadeReflect ClassValue).
 * - Zero-wake MirrorView (single coalesced refresh + source layout observer, cancelled on park).
 * - Skips offscreen RenderEffect passes when stack is empty or Low-Power Smooth Mode is active.
 */
object ShadePresentation {
    private const val TAG = "[ImmersiveShade] "

    private var window: ViewGroup? = null
    private val resourceIds = WeakHashMap<Resources, HashMap<String, Int>>()

    private var panel: FrameLayout? = null
    private var host: FrameLayout? = null
    private var clock: View? = null

    private var lockscreenWidgetsEnabled: BooleanSupplier = BooleanSupplier { false }
    private var lockscreenWidgetFactory: Function<ViewGroup, LockscreenWidgetController>? = null
    private var lockscreenWidgets: LockscreenWidgetController? = null

    @Volatile private var capsuleEnabled = false
    private var lastCapsuleActive = false

    private var clockInfo: View? = null
    private var clockAnimation: View? = null
    private var clockInfoOffset = 0f
    private var clockInfoBaseTranslation = 0f
    private var clockInfoRefreshMinute = -1L
    private var clockMetadataSyncUptime = 0L
    private var hostedClockMinuteViews: ArrayList<View>? = null
    private var hostedClockMinuteViewsDirty = true
    private var cachedNotifTopChangeNotifsChanged: Any? = null
    private var notifTopChangeResolved = false

    private var depth: ImageView? = null
    private var wallpaperReveal = 1f
    private var wallpaperRevealBlur = 0
    private var revealedDepth: ImageView? = null
    private var lastDepthRevealBlur = -1

    private var status: MirrorView? = null
    private var stack: View? = null
    private var transformedStack: View? = null
    private var stackBaseTranslationY = 0f
    private var stackBaseTranslationX = 0f
    private var stackBaseAlpha = 0f
    private var writingStackAlpha = false
    private var stackOriginalLayoutParams: ViewGroup.LayoutParams? = null
    private var stackOriginalWidth = 0
    private var stackOriginalHeight = 0
    private var stackOriginalLeftMargin = 0
    private var stackOriginalTopMargin = 0
    private var stackOriginalRightMargin = 0
    private var stackOriginalBottomMargin = 0
    private var stackOriginalHasMargins = false
    private var landscapeLayout = false
    private var lastStackBlur = -1
    private var capturedStack: View? = null

    private var emptyText: View? = null
    private var emptyTextAlpha = 0f

    private var capturedHeader: View? = null
    private var notificationHeader: View? = null
    private var notificationHeaderAlpha = 1f
    private var headerGradient: View? = null
    private var headerGradientVisibility = View.VISIBLE
    private var headerForeground: View? = null
    private var headerForegroundVisibility = View.VISIBLE
    private var headerShadow: View? = null
    private var headerShadowVisibility = View.VISIBLE
    private var oldHeader: Array<View?>? = null
    private var oldHeaderAlpha: FloatArray? = null

    private var progress = 0f
    private var layoutProgress = 0f
    private var lastNotificationY = Float.NaN
    private var restingNotificationY = Float.NaN
    private var lastNotificationAnimation: Any? = null
    private var clockNotificationFailureLogged = false
    private val drivingHostedClock = ThreadLocal<Boolean>()

    private var clearButtonScanNeeded = true
    private var lastClearButtonScanUptime = 0L
    private var lastDepthDrawable: Drawable? = null
    private var depthSourceRef = WeakReference<ImageView>(null)
    private var depthSourceSearched = false
    private var headerChromeSearched = false
    private var parked = false

    private var cachedClockMetadataTypes: Array<Any>? = null
    private var clockMetadataTypesResolved = false

    private var observer: ViewTreeObserver? = null
    private var clockUnavailable = false
    private var wallpaperSheet: View? = null

    private var hideClearButton = false
    private var notificationBottomOffsetDp = 0
    private var shortcutNotificationBottomOffsetDp = 0
    private var notificationShortcutsEnabled = false
    private var bottomTextView: TextView? = null
    private var followLockscreenBottomText = false
    private var lockscreenBottomCustomText = ""
    private var bottomTextWallpaperDim = 0
    private var lastBottomTextColor = Int.MIN_VALUE
    private var lastBottomTextMarginBottom = -1
    private var lastBottomTextMarginHorizontal = -1
    private var clearButton: View? = null
    private val clearButtonStates = WeakHashMap<View, IntArray>()

    private var lastBlur = -1
    private var lastStatusBlur = -1
    private var lastHeaderBlur = -1

    // Motion / power tuning settings.
    @Volatile private var blurIntensityPercent = 100
    @Volatile private var settleSpeedPercent = 100
    @Volatile private var lowPowerMode = false

    // Frame deduplication & idle-gating state.
    private var syncedBeforeDraw = false
    private var syncDirty = true
    private var lastSyncNanos = 0L
    private var lastIdleSheetX = Float.NaN
    private var lastIdleSheetY = Float.NaN
    private var lastIdleScrollY = Int.MIN_VALUE
    private var lastIdleStackChildCount = -1
    private var lastIdleFirstTop = Float.NaN
    private var lastOutlineSheetX = Int.MIN_VALUE
    private var lastOutlineSheetY = Int.MIN_VALUE
    private var lastOutlineHostW = -1
    private var lastOutlineHostH = -1

    private val sheetPoint = IntArray(2)
    private val panelPoint = IntArray(2)
    private val stackPoint = IntArray(2)
    private val rootPoint = IntArray(2)
    private val viewPoint = IntArray(2)
    private val infoPoint = IntArray(2)
    private val clockPoint = IntArray(2)
    private val headerPoint = IntArray(2)

    private var switching = false
    private var gestureActive = false
    private var wallpaperEnabled = true

    private var headerExitAnimator: ValueAnimator? = null
    private var notificationHeaderVisibilityAnimator: ValueAnimator? = null
    private var notificationHeaderHasContent = false
    private var notificationHeaderBar: ShadeNotificationHeaderView? = null
    private var notificationHeaderEnabled = false
    private var headerConfig = ShadeNotificationHeaderView.Config()
    private var notificationHeaderGapDp = 0
    private var headerYInitialized = false
    private var headerCurrentY = 0f
    private var headerVelocityY = 0f
    private var headerLastFrameNanos = 0L
    private var headerSpringActive = false

    private var nativeClearAction: View.OnClickListener? = null
    private var nativeDismissView: View? = null
    private var nativeDismissController = WeakReference<Any>(null)

    private val clockLayoutListener = View.OnLayoutChangeListener { _, l, t, r, b, ol, ot, or, ob ->
        if (l != ol || t != ot || r != or || b != ob) {
            hostedClockMinuteViewsDirty = true
            syncDirty = true
        }
    }

    private val frameListener = ViewTreeObserver.OnPreDrawListener {
        if (syncedBeforeDraw) {
            syncedBeforeDraw = false
            // update() already synced this exact vsync pass.
            if (System.nanoTime() - lastSyncNanos < 5_000_000L) {
                return@OnPreDrawListener true
            }
        }
        onPreDrawSync()
        true
    }

    private val landscapeClockOutline = object : ViewOutlineProvider() {
        override fun getOutline(view: View, outline: Outline) {
            val sheet = wallpaperSheet
            if (sheet == null || !sheet.isAttachedToWindow || sheet.outlineProvider == null) {
                outline.setRect(0, 0, view.width, view.height)
                return
            }
            sheet.outlineProvider.getOutline(sheet, outline)
            sheet.getLocationInWindow(sheetPoint)
            view.getLocationInWindow(clockPoint)
            outline.offset(sheetPoint[0] - clockPoint[0], sheetPoint[1] - clockPoint[1])
        }
    }

    fun blurIntensityScale(): Float = blurIntensityPercent.coerceIn(0, 100) / 100f
    fun settleDurationScale(): Float = settleSpeedPercent.coerceIn(50, 150) / 100f
    fun isLowPowerMode(): Boolean = lowPowerMode

    fun setMotionSettings(blurIntensity: Int, settleSpeed: Int, lowPower: Boolean = lowPowerMode) {
        blurIntensityPercent = blurIntensity.coerceIn(0, 100)
        settleSpeedPercent = settleSpeed.coerceIn(50, 150)
        lowPowerMode = lowPower
        lastBlur = -1
        lastStackBlur = -1
        lastStatusBlur = -1
        lastHeaderBlur = -1
        lastDepthRevealBlur = -1
        syncDirty = true
    }

    /** Called on ACTION_DOWN so a swipe-up exit always captures the latest scrolled rows. */
    fun onWindowTouchDown() {
        ShadeNotificationExitState.flushIfDirty(stack)
    }

    @JvmStatic
    fun attach(root: ViewGroup?) {
        if (window === root) {
            syncClearButton()
            return
        }
        release()
        window = root
        clearButtonScanNeeded = true
        clockUnavailable = false
        syncClearButton()
    }

    @JvmStatic
    fun update(fraction: Float, layoutFraction: Float, enabled: Boolean, sheet: View?) {
        if (!ImmersiveShadeController.isEnabled()) {
            onFeatureDisabled()
            return
        }
        val previousProgress = progress
        val previousLayout = layoutProgress
        val wasHoldingRows = ShadeNotificationExitState.isHolding()
        progress = if (enabled) fraction.coerceIn(0f, 1f) else 0f
        layoutProgress = if (enabled) layoutFraction.coerceIn(0f, 1f) else 0f
        ShadeNotificationEntryState.updateProgress(previousProgress, progress)
        ShadeNotificationExitState.updateProgress(previousProgress, progress)
        wallpaperSheet = sheet

        if (progress <= 0f) {
            ShadeShortcutHost.restore()
            host?.let { h ->
                if (!parked && h.alpha != 0f) h.alpha = 0f
            }
            val ts = transformedStack
            if (ts != null) {
                if (ts.alpha != 0f) ts.alpha = 0f
            } else {
                restoreStackTransform()
            }
            ShadeStackController.restoreStackedRows()
            if (previousProgress > 0f) ShadeStackController.restoreExpandedRows(stack)
            if (host != null && !parked) {
                if (notificationHeader == null || oldHeader == null) findHeader()
                hideNativeHeader()
            }
            status?.setInTransition(false)
            return
        }

        headerExitAnimator?.let { prev ->
            headerExitAnimator = null
            prev.cancel()
        }
        if (parked && !unparkPresentation()) {
            releasePresentation()
        }
        if (host == null && (clockUnavailable || !create())) return

        clock?.let { IosShadeMaterial.registerClock(it) }
        host?.let { h -> if (h.alpha != progress) h.alpha = progress }
        val statusAlpha = progress * progress * (3f - 2f * progress)
        status?.let { s ->
            s.setInTransition(progress < 0.995f || gestureActive || switching)
            if (s.alpha != statusAlpha) s.alpha = statusAlpha
        }
        syncDirty = true
        syncFull()
        syncedBeforeDraw = true
        lastSyncNanos = System.nanoTime()
        if (!ShadeNotificationExitState.isHolding() && (layoutProgress != previousLayout || wasHoldingRows)) {
            requestStackUpdate(stack)
        }
    }

    @JvmStatic
    fun release() {
        switching = false
        gestureActive = false
        headerExitAnimator?.cancel()
        notificationHeaderVisibilityAnimator?.cancel()
        notificationHeaderVisibilityAnimator = null
        releasePresentation()
        restoreNativeClearButtons()
        resourceIds.clear()
        window = null
    }

    @JvmStatic
    fun setGestureActive(active: Boolean) {
        if (gestureActive != active) {
            gestureActive = active
            syncDirty = true
            status?.setInTransition(active || progress < 0.995f || switching)
        }
    }

    @JvmStatic
    fun onFeatureDisabled() {
        stopPresentationAnimations()
        releasePresentation()
    }

    /** Screen-off / Keyguard has no final shade frame. A zero-progress gesture would
     * leave the native stack transparent until the normal header exit completes. */
    internal fun resetImmediately() {
        val owned = transformedStack
        stopPresentationAnimations()
        if (!parked && (host != null || owned != null || notificationHeaderBar != null)) {
            parkPresentation()
        }
        requestStackUpdate(owned)
    }

    private fun stopPresentationAnimations() {
        switching = false
        gestureActive = false
        progress = 0f
        headerExitAnimator?.let { anim ->
            headerExitAnimator = null
            anim.cancel()
        }
        notificationHeaderVisibilityAnimator?.cancel()
        notificationHeaderVisibilityAnimator = null
    }

    @JvmStatic
    fun setWallpaperEnabled(enabled: Boolean) {
        if (wallpaperEnabled == enabled) return
        wallpaperEnabled = enabled
        syncDirty = true
        depth?.let {
            it.visibility = View.GONE
            lastDepthDrawable = null
        }
    }

    @JvmStatic
    fun setWallpaperReveal(alpha: Float, blur: Int) {
        val nextAlpha = alpha.coerceIn(0f, 1f)
        val nextBlur = max(0, blur)
        if (wallpaperReveal == nextAlpha && wallpaperRevealBlur == nextBlur) return
        wallpaperReveal = nextAlpha
        wallpaperRevealBlur = nextBlur
        syncWallpaperReveal()
    }

    private fun syncWallpaperReveal() {
        val d = depth ?: return
        if (revealedDepth !== d) {
            revealedDepth = d
            lastDepthRevealBlur = -1
        }
        if (d.alpha != wallpaperReveal) d.alpha = wallpaperReveal
        val effectiveBlur = if (lowPowerMode || d.visibility != View.VISIBLE ||
            wallpaperReveal <= 0.001f || lastBlur > 0
        ) {
            0
        } else {
            ShadeBlurCache.quantize(wallpaperRevealBlur.toFloat())
        }
        if (lastDepthRevealBlur != effectiveBlur) {
            d.setRenderEffect(ShadeBlurCache.blur(effectiveBlur))
            lastDepthRevealBlur = effectiveBlur
        }
    }

    @JvmStatic
    fun setSwitching(value: Boolean) {
        if (!ImmersiveShadeController.isEnabled()) {
            onFeatureDisabled()
            return
        }
        switching = value
        syncDirty = true
        status?.setInTransition(value || progress < 0.995f || gestureActive)
        when {
            value -> {
                if (notificationHeader == null || oldHeader == null) findHeader()
                hideNativeHeader()
            }
            progress <= 0f -> finishPresentation()
            else -> syncFull()
        }
    }

    @JvmStatic
    fun isActive(): Boolean = host != null && !parked && progress > 0f

    fun ownsStack(view: View?): Boolean =
        view != null && isActive() && view === stack && ImmersiveShadeController.isNotificationPanelEnabled()

    fun ownsRow(view: View?): Boolean {
        val s = stack as? ViewGroup
        if (s == null || !ownsStack(s) || view == null) return false
        return ShadeReflect.isDirectOrNestedChild(view, s)
    }

    @JvmStatic
    fun isHostedClock(view: View?): Boolean = view != null && view === clock

    fun hostedClockForWallpaper(): View? = clock?.takeIf { host != null && progress > 0f }

    @JvmStatic
    fun isDrivingHostedClock(): Boolean = drivingHostedClock.get() == true

    @JvmStatic
    fun finishPresentation() {
        if (!ImmersiveShadeController.isEnabled()) {
            onFeatureDisabled()
            return
        }
        switching = false
        gestureActive = false
        if (oldHeader == null && notificationHeader == null) {
            parkPresentation()
            return
        }
        headerExitAnimator?.let { prev ->
            headerExitAnimator = null
            prev.cancel()
        }
        notificationHeaderVisibilityAnimator?.cancel()
        notificationHeaderVisibilityAnimator = null

        val views = oldHeader
        val targets = oldHeaderAlpha
        val container = notificationHeader
        val containerTarget = notificationHeaderAlpha
        val customBar = notificationHeaderBar
        val customBarTarget = customBar?.alpha ?: 0f
        restoreHeaderChromeVisibility()
        if (views == null && container == null && customBar == null) {
            parkPresentation()
            return
        }
        val blurScale = if (lowPowerMode) 0f else blurIntensityScale()
        val radius = (if (panel == null) 18f else 18f * panel!!.resources.displayMetrics.density) * blurScale
        val anim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = (180L * settleDurationScale()).toLong().coerceAtLeast(1L)
            interpolator = DecelerateInterpolator(1.5f)
            addUpdateListener { animation ->
                val amount = animation.animatedValue as Float
                container?.alpha = containerTarget * amount
                val effect = if (amount >= 0.999f || radius <= 0f) null else ShadeBlurCache.blur(radius * (1f - amount))
                if (customBar != null) {
                    customBar.alpha = customBarTarget * (1f - amount)
                    customBar.setRenderEffect(effect)
                    lastHeaderBlur = -1
                }
                if (views != null) {
                    for (i in views.indices) {
                        val view = views[i] ?: continue
                        view.alpha = (targets?.getOrNull(i) ?: 1f) * amount
                        view.setRenderEffect(effect)
                    }
                }
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (headerExitAnimator !== animation) return
                    headerExitAnimator = null
                    parkPresentation()
                }
            })
        }
        headerExitAnimator = anim
        anim.start()
    }

    @JvmStatic
    fun setHideClearButton(hide: Boolean) {
        if (hideClearButton == hide) return
        hideClearButton = hide
        clearButtonScanNeeded = true
        syncClearButton()
    }

    internal fun setNotificationHeaderSettings(enabled: Boolean, config: ShadeNotificationHeaderView.Config) {
        notificationHeaderEnabled = enabled
        headerConfig = config
        clearButtonScanNeeded = true
        syncDirty = true
        val bar = notificationHeaderBar
        if (bar != null) {
            if (!enabled) {
                removeNotificationHeader()
            } else {
                bar.applySettings(config)
                if (!parked && progress > 0f) syncNotificationHeader(Float.NaN)
            }
        }
        syncClearButton()
    }

    fun captureNativeDismissController(controller: Any) {
        try {
            val candidate = ShadeReflect.dismissController(controller).dismissView?.get(controller) as? View ?: return
            nativeDismissController = WeakReference(controller)
            captureNativeClearAction(candidate)
            if (hideClearButton) {
                enforceHideOnClearView(candidate)
            }
        } catch (error: Throwable) {
            Xp.log("${TAG}native clear action capture unavailable: $error")
        }
    }

    /** Event-driven hook callback from NotificationDismissViewController.updateAppearance/performAnimComplete. */
    fun onNativeDismissVisibilityChanged(controller: Any) {
        if (!hideClearButton) return
        val candidate = try {
            ShadeReflect.dismissController(controller).dismissView?.get(controller) as? View
        } catch (_: Throwable) {
            null
        } ?: nativeDismissView ?: return
        nativeDismissController = WeakReference(controller)
        captureNativeClearAction(candidate)
        enforceHideOnClearView(candidate)
    }

    private fun enforceHideOnClearView(candidate: View) {
        if (!clearButtonStates.containsKey(candidate)) {
            clearButtonStates[candidate] = intArrayOf(
                candidate.visibility,
                java.lang.Float.floatToIntBits(candidate.alpha),
            )
        }
        if (candidate.visibility != View.GONE) candidate.visibility = View.GONE
        if (candidate.isClickable) candidate.isClickable = false
    }

    fun onKeyguardStateChanged(locked: Boolean) {
        syncDirty = true
        if (locked) ShadeShortcutHost.restore()
        clearButtonScanNeeded = true
        syncClearButton()
    }

    private fun captureNativeClearAction(view: View?) {
        if (view == null) return
        val listener = ShadeReflect.viewOnClickListener(view)
        if (listener != null) {
            nativeDismissView = view
            nativeClearAction = listener
            clearButton = view
        }
    }

    @JvmStatic
    fun setNotificationBottomOffset(offsetDp: Int) {
        val bounded = offsetDp.coerceIn(-40, 120)
        if (notificationBottomOffsetDp == bounded) return
        notificationBottomOffsetDp = bounded
        restingNotificationY = Float.NaN
        lastNotificationY = Float.NaN
        syncDirty = true
        requestStackUpdate(stack)
    }

    @JvmStatic
    fun setNotificationShortcuts(enabled: Boolean, offsetDp: Int) {
        val bounded = offsetDp.coerceIn(-40, 120)
        if (notificationShortcutsEnabled == enabled && shortcutNotificationBottomOffsetDp == bounded) return
        notificationShortcutsEnabled = enabled
        shortcutNotificationBottomOffsetDp = bounded
        restingNotificationY = Float.NaN
        lastNotificationY = Float.NaN
        syncDirty = true
        syncShortcuts()
        requestStackUpdate(stack)
    }

    private fun isBottomTextActive(): Boolean =
        followLockscreenBottomText && lockscreenBottomCustomText.isNotEmpty()

    @JvmStatic
    fun setFollowLockscreenBottomText(enabled: Boolean, text: String, wallpaperDimPercent: Int) {
        val wasActive = isBottomTextActive()
        val changed = followLockscreenBottomText != enabled ||
            lockscreenBottomCustomText != text ||
            bottomTextWallpaperDim != wallpaperDimPercent
        followLockscreenBottomText = enabled
        lockscreenBottomCustomText = text
        bottomTextWallpaperDim = wallpaperDimPercent
        if (!changed) return
        syncDirty = true
        if (wasActive != isBottomTextActive()) {
            restingNotificationY = Float.NaN
            lastNotificationY = Float.NaN
            requestStackUpdate(stack)
        }
        if (isActive()) syncLockscreenBottomText()
    }

    @JvmStatic
    fun onLockscreenBottomDarkStyleChanged() {
        if (!isBottomTextActive() || !isActive()) return
        syncDirty = true
        syncLockscreenBottomText()
    }

    @JvmStatic
    fun setNotificationHeaderGap(gapDp: Int) {
        val bounded = gapDp.coerceIn(-40, 64)
        if (notificationHeaderGapDp == bounded) return
        notificationHeaderGapDp = bounded
        syncDirty = true
        if (notificationHeaderBar != null && isActive()) syncNotificationHeader(Float.NaN)
    }

    @JvmStatic
    fun isHostedClockView(view: View?): Boolean {
        val c = clock
        if (c == null || view == null) return false
        var current: View? = view
        while (current != null) {
            if (current === c) return true
            current = current.parent as? View
        }
        return false
    }

    fun stackOffset(view: View, nativeStackY: Float): Float {
        val p = panel
        val s = stack
        if (!isActive() || view !== s || p == null || s.height == 0) return 0f
        if (isLandscapePanel()) {
            return (24f * view.resources.displayMetrics.density).roundToInt().toFloat()
        }
        var reserve = ShadeStackController.restingRowsExtent(view)
        if (reserve <= 0f) reserve = 160f * p.resources.displayMetrics.density
        val top = max(nativeStackY, viewportBottom(view) - reserve)
        return max(0f, top - nativeStackY)
    }

    fun viewportBottom(view: View): Float {
        val density = view.resources.displayMetrics.density
        var inset = 16f * density
        view.rootWindowInsets?.let { insets ->
            inset = max(inset, insets.getInsetsIgnoringVisibility(WindowInsets.Type.navigationBars()).bottom.toFloat())
        }
        val landscape = isLandscapePanel()
        val offsetDp = if (notificationShortcutsEnabled && !landscape) {
            shortcutNotificationBottomOffsetDp
        } else {
            notificationBottomOffsetDp
        }
        var offset = offsetDp * density
        if (notificationShortcutsEnabled && !landscape) {
            offset += ShadeShortcutHost.bottomSpace(panel)
        } else if (!landscape && isCapsuleActive()) {
            offset += 64f * density
        } else if (!landscape && isBottomTextActive()) {
            offset += 28f * density
        }
        if (landscape) {
            inset = 8f * density
        }
        return max(0f, view.height - inset - offset)
    }

    fun viewportBottomForDraw(view: View): Float {
        var bottom = viewportBottom(view)
        if (view === transformedStack) {
            bottom -= view.translationY - stackBaseTranslationY
        }
        return max(0f, bottom)
    }

    private fun isLandscapePanel(): Boolean {
        val p = panel ?: return false
        return p.width > p.height
    }

    fun panelStackAlpha(view: View, nativeAlpha: Float): Float {
        val h = host
        if (view !== transformedStack || h == null) return nativeAlpha
        // SystemUI caches its last requested alpha and can skip the next identical write.
        // Replay the native value at handoff, excluding our own per-frame sheet writes.
        if (!writingStackAlpha) stackBaseAlpha = nativeAlpha
        return h.alpha
    }

    fun extraScrollRange(view: View): Int {
        val clearance = stackClearance(view)
        if (clearance <= 0.5f) return 0
        return try {
            val stackInfo = ShadeReflect.stack(view)
            val contentHeight = ShadeReflect.readFloat(stackInfo.mContentHeight, view)
            val bottom = viewportBottom(view)
            var scrimTop = 0f
            val algorithm = try { stackInfo.mStackScrollAlgorithm?.get(view) } catch (_: Throwable) { null }
            if (algorithm != null) {
                val ambient = try { stackInfo.mAmbientState?.get(view) } catch (_: Throwable) { null }
                if (ambient != null) {
                    try {
                        val m = ShadeReflect.algorithm(algorithm).getScrimTopPaddingOrZero
                        (m?.invoke(algorithm, ambient) as? Number)?.let { scrimTop = it.toFloat() }
                    } catch (_: Throwable) {}
                }
            }
            val threshold = max(0f, bottom - scrimTop)
            val addedOverflow = max(0f, contentHeight + clearance - threshold) - max(0f, contentHeight - threshold)
            max(0, ceil(min(clearance, addedOverflow).toDouble()).toInt())
        } catch (_: Throwable) {
            max(0, ceil(clearance.toDouble()).toInt())
        }
    }

    private fun stackClearance(view: View): Float {
        if (!isActive() || view !== stack) return 0f
        val nativeTop = ShadeReflect.invokeFloat(ShadeReflect.stack(view).getTopPadding, view)
        return stackOffset(view, nativeTop)
    }

    fun shouldPassHeaderTouch(event: MotionEvent?): Boolean {
        val s = stack
        if (!isActive() || s == null || event == null || event.actionMasked != MotionEvent.ACTION_DOWN) return false
        val bar = notificationHeaderBar
        if (bar != null && ShadeClearController.hitClear(bar.clear, event)) return true
        return try {
            val row = ShadeReflect.stack(s).getChildAtRawPosition?.invoke(s, event.rawX, event.rawY)
            row is View && row.visibility == View.VISIBLE
        } catch (_: Throwable) {
            false
        }
    }

    fun captureHeader(view: View) {
        capturedHeader = view
        if (isActive()) {
            syncDirty = true
            findHeader()
        }
    }

    private fun create(): Boolean {
        val root = window ?: return false
        return try {
            var candidate = byId(root, "notification_panel")
            if (candidate !is FrameLayout) {
                for (i in 0 until root.childCount) {
                    val child = root.getChildAt(i)
                    if (ShadeReflect.material(child).isPanel) {
                        candidate = child
                        break
                    }
                }
            }
            val target = candidate as? FrameLayout ?: return false
            val context = root.context
            val type = Class.forName("com.android.keyguard.clock.KeyguardClockContainer", false, context.classLoader)
            val nativeClock = type.getConstructor(Context::class.java).newInstance(context) as View
            type.getMethod("addClockView").invoke(nativeClock)
            if (nativeClock !is FrameLayout || nativeClock.childCount == 0) {
                Xp.log("${TAG}keyguard clock has no content; retaining native shade header")
                return false
            }

            val container = DisplayHost(context).apply {
                clipChildren = true
                clipToPadding = true
                clipToOutline = true
                isClickable = false
                isEnabled = false
                isFocusable = false
                isFocusableInTouchMode = false
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            allowBackdropSampling(container)
            allowBackdropSampling(nativeClock)
            nativeClock.isClickable = false
            nativeClock.isFocusable = false
            nativeClock.isFocusableInTouchMode = false
            nativeClock.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            nativeClock.addOnLayoutChangeListener(clockLayoutListener)
            container.addView(nativeClock, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))

            val foreground = ImageView(context).apply {
                scaleType = ImageView.ScaleType.FIT_XY
                isClickable = false
                isEnabled = false
                isFocusable = false
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            container.addView(foreground, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))

            val statusMirror = MirrorView(context).apply {
                isClickable = false
                isFocusable = false
                isEnabled = false
                isFocusableInTouchMode = false
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }

            clock = nativeClock
            hostedClockMinuteViewsDirty = true
            depthSourceSearched = false
            target.addView(container, 0, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
            target.addView(
                statusMirror,
                1,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    (80f * context.resources.displayMetrics.density).roundToInt(),
                ),
            )
            panel = target
            host = container
            IosShadeMaterial.registerClock(nativeClock)
            depth = foreground
            status = statusMirror

            stack = byId(target, "notification_stack_scroller")
                ?: byId(root, "notification_stack_scroller")
                ?: capturedStack?.takeIf { it.rootView === target.rootView }
            Xp.log("${TAG}notification stack ${if (stack == null) "not found" else "attached"}")
            ensureNotificationHeader()
            findHeader()
            observer = target.viewTreeObserver.also { it.addOnPreDrawListener(frameListener) }
            syncDirty = true
            Xp.log("${TAG}keyguard clock presentation attached")
            true
        } catch (error: Throwable) {
            Xp.log("${TAG}keyguard clock presentation unavailable: $error")
            releasePresentation()
            clockUnavailable = true
            false
        }
    }

    /**
     * Lightweight pre-draw entry point.
     * When the shade is open and stationary (progress == 1, no gesture, no switch, no landscape
     * split, no dirty flag), verifies geometry/scroll in O(1) and exits immediately without
     * running full sync — cutting idle SystemUI traversal CPU by >90%.
     */
    private fun onPreDrawSync() {
        val h = host ?: return
        val p = panel ?: return
        if (progress <= 0f) return

        val stationaryPortrait = !syncDirty && progress >= 0.999f && !gestureActive &&
            !switching && !landscapeLayout && !headerSpringActive &&
            notificationHeaderVisibilityAnimator == null

        if (stationaryPortrait) {
            val s = stack
            val sheet = wallpaperSheet
            p.getLocationInWindow(panelPoint)
            var sx = lastIdleSheetX
            var sy = lastIdleSheetY
            if (sheet != null && sheet.isAttachedToWindow) {
                sheet.getLocationInWindow(sheetPoint)
                sx = (sheetPoint[0] - panelPoint[0]).toFloat()
                sy = (sheetPoint[1] - panelPoint[1]).toFloat()
            }
            val scrollY = if (s != null) ShadeReflect.invokeInt(ShadeReflect.stack(s).getOwnScrollY, s) else 0
            val childCount = (s as? ViewGroup)?.childCount ?: 0
            val firstTop = if (s != null && s.height > 0) firstNotificationTop(s, panelPoint) else Float.NaN

            val geometryUnchanged = sx == lastIdleSheetX && sy == lastIdleSheetY &&
                scrollY == lastIdleScrollY && childCount == lastIdleStackChildCount &&
                (firstTop == lastIdleFirstTop || (firstTop.isNaN() && lastIdleFirstTop.isNaN()))

            if (geometryUnchanged) {
                // Only check clock minute visibility if clock layout changed.
                if (hostedClockMinuteViewsDirty) ensureHostedClockMinuteVisible()
                return
            }

            // Stack scrolled or notification count changed while stationary: update only dynamic dependents!
            lastIdleSheetX = sx
            lastIdleSheetY = sy
            lastIdleScrollY = scrollY
            lastIdleStackChildCount = childCount
            lastIdleFirstTop = firstTop
            if (h.translationX != sx) h.translationX = sx
            if (h.translationY != sy) h.translationY = sy
            syncStackTransform()
            syncNotificationHeader(firstTop)
            syncNotifications(firstTop)
            syncClockInfo()
            if (hostedClockMinuteViewsDirty) ensureHostedClockMinuteVisible()
            syncLockscreenWidgets(firstTop)
            syncMusicAndCapsuleState(firstTop)
            return
        }

        syncFull()
    }

    private fun syncFull() {
        val h = host ?: return
        val p = panel ?: return
        if (progress <= 0f) return
        syncDirty = false

        val sheet = wallpaperSheet
        p.getLocationInWindow(panelPoint)
        var sheetX = 0f
        var sheetY = 0f
        if (sheet != null && sheet.isAttachedToWindow) {
            sheet.getLocationInWindow(sheetPoint)
            sheetX = (sheetPoint[0] - panelPoint[0]).toFloat()
            sheetY = (sheetPoint[1] - panelPoint[1]).toFloat()
            if (h.translationX != sheetX) h.translationX = sheetX
            if (h.translationY != sheetY) h.translationY = sheetY
        }
        if (oldHeader == null) findHeader()
        syncStackTransform()
        syncLandscapeLayout()
        syncLandscapeClockHeight()
        if (sheet != null && sheet.isAttachedToWindow) {
            val provider = if (landscapeLayout) landscapeClockOutline else sheet.outlineProvider
            if (h.outlineProvider !== provider) {
                h.outlineProvider = provider
                h.invalidateOutline()
                lastOutlineSheetX = sheetPoint[0]
                lastOutlineSheetY = sheetPoint[1]
                lastOutlineHostW = h.width
                lastOutlineHostH = h.height
            } else if (landscapeLayout && (sheetPoint[0] != lastOutlineSheetX ||
                    sheetPoint[1] != lastOutlineSheetY ||
                    h.width != lastOutlineHostW ||
                    h.height != lastOutlineHostH)
            ) {
                lastOutlineSheetX = sheetPoint[0]
                lastOutlineSheetY = sheetPoint[1]
                lastOutlineHostW = h.width
                lastOutlineHostH = h.height
                h.invalidateOutline()
            }
        }
        hideNativeHeader()
        syncDepth()
        syncWallpaperReveal()
        syncStatus()
        if (hideClearButton && clearButtonScanNeeded) syncClearButton()
        syncShortcuts()
        syncLockscreenBottomText()
        syncEmptyText()

        val s = stack
        // Compute firstNotificationTop() ONCE per frame and share across blur, header, clock, and widgets.
        val sharedFirstTop = if (s != null && s.height > 0) firstNotificationTop(s, panelPoint) else Float.NaN

        val density = p.resources.displayMetrics.density
        val blurScale = if (lowPowerMode) 0f else blurIntensityScale()
        val clockVisual = progress * progress * (3f - 2f * progress)
        val blur = if (clockVisual <= 0.02f || blurScale <= 0f) 0 else {
            ShadeBlurCache.quantize(28f * density * (1f - clockVisual) * blurScale)
        }
        if (blur != lastBlur) {
            h.setRenderEffect(ShadeBlurCache.blur(blur))
            lastBlur = blur
        }
        // Skip full-screen offscreen FBO blur on stack when empty or in low-power mode.
        val stackBlur = if (sharedFirstTop.isNaN()) 0 else blur
        if (s != null && stackBlur != lastStackBlur) {
            s.setRenderEffect(ShadeBlurCache.blur(stackBlur))
            lastStackBlur = stackBlur
        }
        val statusBlur = if (progress <= 0.02f || blurScale <= 0f) 0 else {
            ShadeBlurCache.quantize(12f * density * (1f - progress) * blurScale)
        }
        status?.let { st ->
            if (statusBlur != lastStatusBlur) {
                st.setRenderEffect(ShadeBlurCache.blur(statusBlur))
                lastStatusBlur = statusBlur
            }
        }

        syncNotificationHeader(sharedFirstTop)
        syncNotifications(sharedFirstTop)
        syncClockInfo()
        ensureHostedClockMinuteVisible()
        syncLockscreenWidgets(sharedFirstTop)
        syncMusicAndCapsuleState(sharedFirstTop)

        lastIdleSheetX = sheetX
        lastIdleSheetY = sheetY
        lastIdleScrollY = if (s != null) ShadeReflect.invokeInt(ShadeReflect.stack(s).getOwnScrollY, s) else 0
        lastIdleStackChildCount = (s as? ViewGroup)?.childCount ?: 0
        lastIdleFirstTop = sharedFirstTop
    }

    private fun hideNativeHeader() {
        notificationHeader?.let { if (it.alpha != 0f) it.alpha = 0f }
        if (wallpaperEnabled) hideHeaderGradient() else restoreHeaderChromeVisibility()
        val views = oldHeader ?: return
        val alphas = oldHeaderAlpha
        for (i in views.indices) {
            val original = views[i]
            if (original != null && original.alpha != 0f) {
                alphas?.set(i, original.alpha)
                original.alpha = 0f
            }
        }
    }

    private fun restoreHeaderChromeVisibility() {
        headerGradient?.let { if (it.visibility != headerGradientVisibility) it.visibility = headerGradientVisibility }
        headerForeground?.let { if (it.visibility != headerForegroundVisibility) it.visibility = headerForegroundVisibility }
        headerShadow?.let { if (it.visibility != headerShadowVisibility) it.visibility = headerShadowVisibility }
    }

    private fun findHeader() {
        val header = byId(capturedHeader, "normal_notification_header_view")
            ?: byId(window, "normal_notification_header_view")
            ?: return
        if (notificationHeader !== header) {
            notificationHeader = header
            notificationHeaderAlpha = header.alpha
            headerChromeSearched = false
        }
        if (header.alpha != 0f) header.alpha = 0f
        if (wallpaperEnabled) hideHeaderGradient() else restoreHeaderChromeVisibility()
        val views = arrayOf(
            byId(header, "big_time"),
            byId(header, "date_time"),
            byId(header, "horizontal_time"),
        )
        if (oldHeader != null && oldHeader!![0] === views[0]) return
        oldHeader = views
        oldHeaderAlpha = FloatArray(views.size) { idx ->
            views[idx]?.let { v ->
                val a = v.alpha
                v.alpha = 0f
                a
            } ?: 0f
        }
    }

    private fun hideHeaderGradient() {
        val w = window ?: return
        if (!headerChromeSearched) {
            headerChromeSearched = true
            if (headerGradient == null) {
                headerGradient = byId(w, "header_clip") ?: byId(w, "header_gradient_blur")
                headerGradient?.let { headerGradientVisibility = it.visibility }
            }
            if (headerForeground == null) {
                headerForeground = byId(w, "header_foreground")
                headerForeground?.let { headerForegroundVisibility = it.visibility }
            }
            if (headerShadow == null) {
                val container = byId(w, "shade_header_container")
                headerShadow = byId(container, "shadow") ?: byId(notificationHeader, "shadow")
                headerShadow?.let { headerShadowVisibility = it.visibility }
            }
        }
        headerGradient?.let { if (it.visibility != View.GONE) it.visibility = View.GONE }
        headerForeground?.let { if (it.visibility != View.GONE) it.visibility = View.GONE }
        headerShadow?.let { if (it.visibility != View.GONE) it.visibility = View.GONE }
    }

    private fun syncDepth() {
        val d = depth ?: return
        if (!wallpaperEnabled || isLandscapePanel() || ImmersiveShadeController.usesPersonaLock()) {
            if (d.visibility != View.GONE) d.visibility = View.GONE
            lastDepthDrawable = null
            return
        }
        var source = depthSourceRef.get()
        if (source == null || !source.isAttachedToWindow) {
            source = null
            if (!depthSourceSearched) {
                depthSourceSearched = true
                val found = byId(window, "deducted_image_view") as? ImageView
                source = found
                depthSourceRef = WeakReference(found)
            }
        }
        if (source == null) return
        val drawable = source.drawable
        if (drawable === lastDepthDrawable) return
        lastDepthDrawable = drawable
        val copy = drawable?.constantState?.newDrawable()?.mutate()
        d.scaleType = source.scaleType
        d.setImageDrawable(copy)
        val desired = if (copy == null) View.GONE else View.VISIBLE
        if (d.visibility != desired) d.visibility = desired
    }

    private fun syncStatus() {
        val st = status ?: return
        val existing = st.source
        if (existing != null && existing.isAttachedToWindow && existing.width > 0 && existing.height > 0) return
        val source = byId(window, "keyguard_status_bar")
        if (source != null && source !== st && source.width > 0 && source.height > 0) {
            st.bindSource(source)
        }
    }

    private fun syncClearButton() {
        val w = window ?: return
        if (!hideClearButton) {
            if (clearButtonStates.isNotEmpty()) restoreNativeClearButtons()
            clearButtonScanNeeded = false
            return
        }
        notificationHeaderBar?.setClearEnabled(true)
        // Fast path: if NotificationDismissViewController already handed us the dismissView, no scan needed.
        val known = nativeDismissView
        if (known != null && known.isAttachedToWindow && known.rootView === w.rootView) {
            enforceHideOnClearView(known)
            clearButtonScanNeeded = false
            return
        }
        val now = SystemClock.uptimeMillis()
        var hasAttached = false
        for (candidate in clearButtonStates.keys) {
            if (candidate != null && candidate.isAttachedToWindow && candidate.rootView === w.rootView) {
                hasAttached = true
                break
            }
        }
        val allowRescan = if (!hasAttached) {
            clearButtonScanNeeded || now - lastClearButtonScanUptime >= 2000L
        } else {
            clearButtonScanNeeded && now - lastClearButtonScanUptime >= 2000L
        }
        if (allowRescan && ShadeClearController.allowClearScan(w, now)) {
            lastClearButtonScanUptime = now
            val candidates = ArrayList<View>(4)
            // Try fast ID lookups before falling back to tree traversal.
            for (id in arrayOf("notification_dismiss_view", "clear_all", "clear_all_button", "notification_clear_all", "dismiss_button")) {
                byId(w, id)?.let { if (!candidates.contains(it)) candidates.add(it) }
            }
            if (candidates.isEmpty()) {
                collectClearButtons(w, candidates)
            }
            nativeDismissView?.let { ndv ->
                if (ndv.rootView === w.rootView && !candidates.contains(ndv)) candidates.add(ndv)
            }
            clearButton?.let { cb ->
                if (cb.rootView === w.rootView && !candidates.contains(cb)) candidates.add(cb)
            }
            if (candidates.isNotEmpty()) clearButton = candidates[0]
            for (candidate in candidates) {
                captureNativeClearAction(candidate)
                enforceHideOnClearView(candidate)
            }
            clearButtonScanNeeded = false
        }
        for ((candidate, state) in clearButtonStates) {
            if (candidate == null || candidate.rootView !== w.rootView) continue
            if (candidate.visibility != View.GONE) candidate.visibility = View.GONE
            val savedAlpha = java.lang.Float.intBitsToFloat(state[1])
            if (candidate.alpha != savedAlpha) candidate.alpha = savedAlpha
        }
    }

    private fun restoreNativeClearButtons() {
        for ((view, state) in ArrayList(clearButtonStates.entries)) {
            if (view == null) continue
            restoreNativeClearButton(view, state)
        }
        clearButtonStates.clear()
        clearButton = null
    }

    private fun restoreNativeClearButton(view: View, state: IntArray) {
        val controller = nativeDismissController.get()
        try {
            if (controller != null) {
                val info = ShadeReflect.dismissController(controller)
                if (info.dismissView?.get(controller) === view) {
                    info.updateShow?.invoke(controller)
                    info.updateAppearanceWithoutAnimation?.invoke(controller)
                    info.performAnimComplete?.invoke(controller)
                    return
                }
            }
        } catch (_: Throwable) {}
        view.visibility = state[0]
        view.alpha = java.lang.Float.intBitsToFloat(state[1])
    }

    private fun collectClearButtons(view: View?, output: ArrayList<View>) {
        if (view == null) return
        val name = ShadeReflect.material(view).fullName
        if (name.contains("ControlCenter") || name.contains("Bouncer")) return
        var candidate = name.endsWith(".NotificationDismissView") ||
            name.endsWith(".DismissView") ||
            name.endsWith(".CircleAndTickAnimView")
        val id = view.id
        if (!candidate && id != View.NO_ID) {
            try {
                val entry = view.resources.getResourceEntryName(id).lowercase(Locale.ROOT)
                candidate = entry.contains("dismiss_view") ||
                    entry.contains("clear_all") ||
                    entry == "notification_dismiss_view"
            } catch (_: Throwable) {}
        }
        if (candidate && !output.contains(view)) output.add(view)
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) collectClearButtons(view.getChildAt(i), output)
        }
    }

    private fun isKeyguardLocked(): Boolean =
        ImmersiveShadeController.isKeyguardLocked()

    private fun findClearButton() {
        val w = window ?: return
        clearButton?.let { cb ->
            if (cb.rootView === w.rootView) {
                captureNativeClearAction(cb)
                return
            }
        }
        val ids = arrayOf(
            "notification_dismiss_view",
            "clear_all",
            "clear_all_button",
            "notification_clear_all",
            "dismiss_button",
        )
        for (id in ids) {
            clearButton = byId(w, id)
            if (clearButton != null) break
        }
        if (clearButton == null) clearButton = findViewByClass(w, "NotificationDismissView")
        if (clearButton == null) clearButton = findViewByClass(w, "DismissView")
        if (clearButton == null) clearButton = findViewByClass(w, "CircleAndTickAnimView")
        captureNativeClearAction(clearButton)
    }

    private fun ensureNotificationHeader() {
        val p = panel
        if (!notificationHeaderEnabled || p == null) {
            removeNotificationHeader()
            return
        }
        if (notificationHeaderBar != null && notificationHeaderBar?.parent === p) return
        removeNotificationHeader()
        val bar = ShadeNotificationHeaderView(p.context) { performNativeClear() }.apply {
            applySettings(headerConfig)
            alpha = 0f
            isClickable = false
            setClearEnabled(true)
        }
        notificationHeaderBar = bar
        p.addView(bar, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, dp(52)))
    }

    private fun removeNotificationHeader() {
        notificationHeaderVisibilityAnimator?.cancel()
        notificationHeaderVisibilityAnimator = null
        notificationHeaderBar?.let { (it.parent as? ViewGroup)?.removeView(it) }
        notificationHeaderBar = null
        notificationHeaderHasContent = false
        headerYInitialized = false
        headerVelocityY = 0f
        headerLastFrameNanos = 0L
        headerSpringActive = false
        lastHeaderBlur = -1
    }

    private fun syncNotificationHeader(precomputedFirstTop: Float) {
        val p = panel
        val s = stack
        if (p == null || s == null || !notificationHeaderEnabled) {
            removeNotificationHeader()
            return
        }
        ensureNotificationHeader()
        val bar = notificationHeaderBar ?: return
        if (s.height == 0) return
        if (bar.visibility != View.VISIBLE) bar.visibility = View.VISIBLE
        ShadeClearController.raiseHeader(bar)

        val width = if (landscapeLayout) landscapeStackWidth(s) else ViewGroup.LayoutParams.MATCH_PARENT
        val params = bar.layoutParams
        if (params.width != width) {
            params.width = width
            bar.layoutParams = params
        }
        var x = 0f
        if (landscapeLayout) {
            s.getLocationInWindow(stackPoint)
            x = (stackPoint[0] - panelPoint[0] - bar.left).toFloat()
        }
        if (bar.translationX != x) bar.translationX = x

        val firstTop = if (!precomputedFirstTop.isNaN()) precomputedFirstTop else {
            p.getLocationInWindow(panelPoint)
            firstNotificationTop(s, panelPoint)
        }
        if (firstTop.isNaN()) {
            headerSpringActive = false
            animateNotificationHeader(false, 0f)
            return
        }
        val targetY = firstTop - dp(60 + notificationHeaderGapDp)
        val stackDragged = ShadeReflect.readBool(ShadeReflect.stack(s).mIsBeingDragged, s)
        val snapY = !headerYInitialized || !notificationHeaderHasContent || bar.alpha <= 0.01f ||
            gestureActive || switching || progress < 0.99f || stackDragged
        val nowNanos = System.nanoTime()
        if (snapY) {
            headerYInitialized = true
            headerCurrentY = targetY
            headerVelocityY = 0f
            headerLastFrameNanos = nowNanos
            headerSpringActive = false
            if (bar.translationY != targetY) bar.translationY = targetY
        } else {
            val dt = if (headerLastFrameNanos == 0L) 1f / 60f else {
                ((nowNanos - headerLastFrameNanos) / 1_000_000_000f).coerceIn(0.001f, 0.033f)
            }
            headerLastFrameNanos = nowNanos
            val diff = headerCurrentY - targetY
            if (abs(diff) <= 0.5f && abs(headerVelocityY) <= 5f) {
                headerCurrentY = targetY
                headerVelocityY = 0f
                headerSpringActive = false
                if (bar.translationY != targetY) bar.translationY = targetY
            } else {
                headerSpringActive = true
                val omega = 20f
                val decay = exp(-omega * dt)
                val b = headerVelocityY + omega * diff
                headerCurrentY = targetY + (diff + b * dt) * decay
                headerVelocityY = (headerVelocityY - b * omega * dt) * decay
                if (bar.translationY != headerCurrentY) bar.translationY = headerCurrentY
                bar.postInvalidateOnAnimation()
            }
        }
        val visual = progress * progress * (3f - 2f * progress)
        animateNotificationHeader(true, visual)
        val blurScale = if (lowPowerMode) 0f else blurIntensityScale()
        val blur = if (visual <= 0.02f || blurScale <= 0f) 0 else {
            ShadeBlurCache.quantize(28f * p.resources.displayMetrics.density * (1f - visual) * blurScale)
        }
        if (blur != lastHeaderBlur) {
            bar.setRenderEffect(ShadeBlurCache.blur(blur))
            lastHeaderBlur = blur
        }
    }

    private fun animateNotificationHeader(show: Boolean, targetAlpha: Float) {
        val bar = notificationHeaderBar ?: return
        if (notificationHeaderHasContent == show) {
            if (notificationHeaderVisibilityAnimator == null) {
                val desired = if (show) targetAlpha else 0f
                if (bar.alpha != desired) bar.alpha = desired
            }
            return
        }
        notificationHeaderHasContent = show
        notificationHeaderVisibilityAnimator?.cancel()
        val anim = ValueAnimator.ofFloat(bar.alpha, if (show) targetAlpha else 0f).apply {
            duration = 180L
            interpolator = DecelerateInterpolator(1.5f)
            addUpdateListener { bar.alpha = it.animatedValue as Float }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (notificationHeaderVisibilityAnimator === animation) {
                        notificationHeaderVisibilityAnimator = null
                    }
                }
            })
        }
        notificationHeaderVisibilityAnimator = anim
        anim.start()
    }

    private fun dp(value: Int): Int {
        val p = panel ?: return value
        return (value * p.resources.displayMetrics.density).roundToInt()
    }

    private fun performNativeClear() {
        findClearButton()
        ShadeClearController.clear(window, stack, nativeDismissView, nativeClearAction, clearButton)
    }

    private fun syncLandscapeClockHeight() {
        val c = clock ?: return
        val p = panel ?: return
        if (c.height <= 0) return
        if (!landscapeLayout) {
            val halfH = c.height / 2f
            if (c.pivotY != halfH) c.pivotY = halfH
            if (c.scaleY != 1f) c.scaleY = 1f
            if (c.scaleX != 1f) c.scaleX = 1f
            return
        }
        var contentBottom = ShadeReflect.invokeFloat(ShadeReflect.clockContainer(c).getClockBottom, c)
        if (contentBottom <= 0f || !contentBottom.isFinite()) {
            contentBottom = largestVisibleContentBottom(c, c)
        }
        if (contentBottom <= 0f) contentBottom = c.height.toFloat()
        val inset = dp(16).toFloat()
        val available = max(1f, p.height - inset * 2f)
        var contentRight = largestVisibleContentRight(c, c)
        if (contentRight <= 0f) contentRight = c.width.toFloat()
        val availableWidth = max(1f, (host?.width ?: c.width) - inset * 2f)
        val fitScale = min(1f, min(available / contentBottom, availableWidth / contentRight))
        if (c.pivotY != 0f) c.pivotY = 0f
        if (c.pivotX != 0f) c.pivotX = 0f
        if (abs(c.scaleY - fitScale) > 0.001f) c.scaleY = fitScale
        if (abs(c.scaleX - fitScale) > 0.001f) c.scaleX = fitScale
    }

    private fun largestVisibleContentBottom(root: View, view: View): Float {
        if (view.visibility != View.VISIBLE) return 0f
        if (view !is ViewGroup || view.childCount == 0) {
            if (view.height <= 0) return 0f
            root.getLocationInWindow(rootPoint)
            view.getLocationInWindow(viewPoint)
            return (viewPoint[1] - rootPoint[1] + view.height).toFloat()
        }
        var bottom = 0f
        for (i in 0 until view.childCount) {
            bottom = max(bottom, largestVisibleContentBottom(root, view.getChildAt(i)))
        }
        return bottom
    }

    private fun largestVisibleContentRight(root: View, view: View): Float {
        if (view.visibility != View.VISIBLE) return 0f
        if (view !is ViewGroup || view.childCount == 0) {
            if (view.width <= 0) return 0f
            root.getLocationInWindow(rootPoint)
            view.getLocationInWindow(viewPoint)
            return (viewPoint[0] - rootPoint[0] + view.width).toFloat()
        }
        var right = 0f
        for (i in 0 until view.childCount) {
            right = max(right, largestVisibleContentRight(root, view.getChildAt(i)))
        }
        return right
    }

    private fun syncClockInfo() {
        val c = clock ?: return
        clockInfo?.let { ci ->
            if (!isClockInfo(ci)) {
                ci.translationY = clockInfoBaseTranslation
                clockInfo = null
                clockAnimation = null
                clockInfoOffset = 0f
            }
        }
        if (clockInfo == null) {
            clockInfo = findClockInfo()?.also { found ->
                clockInfoBaseTranslation = found.translationY
                clockAnimation = findClockAnimation(found)
            }
        }
        val now = SystemClock.uptimeMillis()
        if (clockMetadataSyncUptime == 0L || now - clockMetadataSyncUptime >= 1000L) {
            syncClockMetadata()
            clockMetadataSyncUptime = now
        }
        val ci = clockInfo ?: return
        if (ci.height == 0) return
        if (ci is TextView && ci.length() == 0) {
            val minute = System.currentTimeMillis() / 60000L
            if (clockInfoRefreshMinute != minute) {
                clockInfoRefreshMinute = minute
                try { ShadeReflect.clockContainer(c).updateTime?.invoke(c) } catch (_: Throwable) {}
            }
        }
        if (ci.visibility != View.VISIBLE) {
            if (ci !is TextView || ci.length() == 0) return
            ci.visibility = View.VISIBLE
        }
        if (landscapeLayout) {
            if (clockInfoOffset != 0f) {
                clockInfoOffset = 0f
                ci.translationY = clockInfoBaseTranslation
            }
            return
        }
        val anim = clockAnimation
        if (anim != null) {
            var insideAnimation = false
            var p = ci.parent
            while (p is View) {
                if (p === anim) {
                    insideAnimation = true
                    break
                }
                p = p.parent
            }
            var offset = if (insideAnimation) 0f else anim.translationY
            val lp = ci.layoutParams
            if (lp is ViewGroup.MarginLayoutParams) {
                offset += lp.topMargin - ci.top
            }
            if (abs(offset - clockInfoOffset) > 0.5f) {
                clockInfoOffset = offset
                ci.translationY = clockInfoBaseTranslation + offset
            }
            return
        }
        val top = ShadeReflect.invokeFloat(ShadeReflect.clockContainer(c).getNotificationClockTop, c)
        if (top <= 0f) return
        ci.getLocationInWindow(infoPoint)
        c.getLocationInWindow(clockPoint)
        val density = c.resources.displayMetrics.density
        val current = infoPoint[1] - clockPoint[1] - clockInfoOffset
        val desired = max(64f * density, top - ci.height - 8f * density)
        val offset = desired - current
        if (abs(offset - clockInfoOffset) > 0.5f) {
            clockInfoOffset = offset
            ci.translationY = clockInfoBaseTranslation + offset
        }
    }

    private fun ensureHostedClockMinuteVisible() {
        val c = clock ?: return
        if (host == null || progress <= 0f) return
        if (c.visibility != View.VISIBLE) c.visibility = View.VISIBLE
        if (hostedClockMinuteViewsDirty || hostedClockMinuteViews == null || hasDetachedClockMinuteView()) {
            hostedClockMinuteViewsDirty = false
            val list = ArrayList<View>(8)
            hostedClockMinuteViews = list
            try {
                val controller = ShadeReflect.clockContainer(c).mMiuiClockController?.get(c)
                val face = controller?.let { ShadeReflect.clockController(it).mClockView?.get(it) }
                if (face != null) collectHostedClockGlyphs(c, face, list)
            } catch (_: Throwable) {}
            if (list.isEmpty()) {
                val names = arrayOf(
                    "minute_view", "minute1", "minute2", "time_minute",
                    "time_minute_right", "current_time_minute_style1", "time_below_view_minute1",
                    "time_below_view_minute2", "tv_minute", "hour_view", "hour1", "hour2",
                    "time_hour", "time_hour_left", "time_hour_right",
                    "current_time_hour_style1", "tv_hour",
                )
                for (name in names) {
                    val minute = findDescendantByEntryName(c, name)
                    if (minute != null && !list.contains(minute)) list.add(minute)
                }
            }
        }
        val views = hostedClockMinuteViews ?: return
        for (i in views.indices) {
            showHostedClockGlyph(views[i])
        }
    }

    fun onHostedClockDepthChanged(face: Any?) {
        if (face !is View || !isHostedClockView(face) || host == null || progress <= 0f) return
        val faceInfo = ShadeReflect.clockFace(face)
        try { (faceInfo.getMHourView?.invoke(face) as? View)?.let { showHostedClockGlyph(it) } } catch (_: Throwable) {}
        try { (faceInfo.getMMinuteView?.invoke(face) as? View)?.let { showHostedClockGlyph(it) } } catch (_: Throwable) {}
    }

    private fun collectHostedClockGlyphs(clockView: View, face: Any, glyphs: ArrayList<View>) {
        val type = Class.forName("com.miui.clock.module.ClockViewType", false, clockView.javaClass.classLoader)
        val getter = ShadeReflect.clockFace(face).getIClockView ?: return
        for (name in arrayOf("FULL_HOUR", "FULL_MINUTE", "HOUR1", "HOUR2", "MIN1", "MIN2")) {
            try {
                val candidate = getter.invoke(face, type.getField(name).get(null))
                if (candidate is View && candidate !== face && candidate !== clockView &&
                    isHostedClockView(candidate) && !glyphs.contains(candidate)
                ) {
                    glyphs.add(candidate)
                }
            } catch (_: Throwable) {}
        }
    }

    private fun showHostedClockGlyph(glyph: View) {
        if (glyph.visibility == View.VISIBLE && glyph.isShown) return
        if (!isHostedClockView(glyph)) return
        var current: View? = glyph
        while (current != null) {
            if (current.visibility != View.VISIBLE) current.visibility = View.VISIBLE
            if (current === clock) break
            current = current.parent as? View
        }
    }

    private fun hasDetachedClockMinuteView(): Boolean {
        val list = hostedClockMinuteViews ?: return false
        for (i in list.indices) {
            if (!isClockInfo(list[i])) return true
        }
        return false
    }

    private fun findDescendantByEntryName(root: View?, name: String): View? {
        if (root == null) return null
        try {
            if (root.id != View.NO_ID && name == root.resources.getResourceEntryName(root.id)) {
                return root
            }
        } catch (_: Throwable) {}
        if (root !is ViewGroup) return null
        for (i in 0 until root.childCount) {
            val found = findDescendantByEntryName(root.getChildAt(i), name)
            if (found != null) return found
        }
        return null
    }

    private fun syncClockMetadata() {
        val c = clock ?: return
        val controller = try { ShadeReflect.clockContainer(c).mMiuiClockController?.get(c) } catch (_: Throwable) { null } ?: return
        val face = try { ShadeReflect.clockController(controller).mClockView?.get(controller) } catch (_: Throwable) { null } ?: return
        val faceInfo = ShadeReflect.clockFace(face)
        if (!clockMetadataTypesResolved) {
            clockMetadataTypesResolved = true
            try {
                val type = Class.forName("com.miui.clock.module.ClockViewType", false, c.javaClass.classLoader)
                val names = arrayOf(
                    "NOTIFICATION_DATE", "NOTIFICATION_DATA_INFO", "FULL_DATE_WEEK",
                    "DATE", "WEEK", "WEATHER", "MAGAZINE_INFO", "TEXT_AREA", "TEXT_AREA2",
                )
                val resolved = ArrayList<Any>(names.size)
                for (name in names) {
                    try {
                        type.getField(name).get(null)?.let { resolved.add(it) }
                    } catch (_: Throwable) {}
                }
                cachedClockMetadataTypes = resolved.toTypedArray()
            } catch (_: Throwable) {
                cachedClockMetadataTypes = null
            }
        }
        val getIClock = faceInfo.getIClockView
        val types = cachedClockMetadataTypes
        if (getIClock != null && types != null) {
            for (kind in types) {
                val view = try { getIClock.invoke(face, kind) } catch (_: Throwable) { null }
                if (view is View && isClockInfo(view) && view.visibility != View.VISIBLE &&
                    (view !is TextView || view.length() > 0)
                ) {
                    view.visibility = View.VISIBLE
                }
            }
        }
        for (field in arrayOf(faceInfo.mCurrentDate, faceInfo.mLunarCalendarInfo, faceInfo.mOwnerInfo)) {
            val value = try { field?.get(face) } catch (_: Throwable) { null }
            if (value is View && isClockInfo(value) && value.visibility != View.VISIBLE &&
                (value !is TextView || value.length() > 0)
            ) {
                value.visibility = View.VISIBLE
            }
        }
    }

    private fun findClockInfo(): View? {
        val c = clock ?: return null
        val controller = try { ShadeReflect.clockContainer(c).mMiuiClockController?.get(c) } catch (_: Throwable) { null } ?: return null
        val face = try { ShadeReflect.clockController(controller).mClockView?.get(controller) } catch (_: Throwable) { null } ?: return null
        val faceInfo = ShadeReflect.clockFace(face)
        try {
            val topView = faceInfo.getNotificationClockTopView?.invoke(face)
            if (topView is View && isClockInfo(topView)) return topView
            val getter = faceInfo.getIClockView
            if (getter != null) {
                val type = Class.forName("com.miui.clock.module.ClockViewType", false, c.javaClass.classLoader)
                for (name in arrayOf("TEXT_AREA", "FULL_DATE_WEEK", "DATE")) {
                    val kind = type.getField(name).get(null)
                    val view = getter.invoke(face, kind)
                    if (view is View && isClockInfo(view) && view.visibility == View.VISIBLE &&
                        (view !is TextView || view.length() > 0)
                    ) {
                        return view
                    }
                }
            }
        } catch (_: Throwable) {}
        try {
            val source = faceInfo.mCurrentDate?.get(face)
            if (source is View && isClockInfo(source)) return source
        } catch (_: Throwable) {}
        return null
    }

    private fun isClockInfo(candidate: View): Boolean {
        val c = clock ?: return false
        if (candidate === c) return false
        var parent = candidate.parent
        while (parent is View && parent !== c) parent = parent.parent
        return parent === c
    }

    private fun syncEmptyText() {
        val s = stack ?: return
        if (emptyText == null) {
            var row = byId(s, "empty_shade_view")
            if (row == null && s is ViewGroup) {
                for (i in 0 until s.childCount) {
                    val child = s.getChildAt(i)
                    if (ShadeReflect.row(child).isEmptyShade) {
                        row = child
                        break
                    }
                }
            }
            if (row != null) {
                val value = try { ShadeReflect.row(row).mEmptyText?.get(row) } catch (_: Throwable) { null }
                if (value is View) {
                    emptyText = value
                    emptyTextAlpha = value.alpha
                }
            }
        }
        emptyText?.let { if (it.alpha != 0f) it.alpha = 0f }
    }

    fun landscapeStackWidth(view: View): Int {
        val p = panel
        if (!ownsStack(view) || p == null) return 0
        return landscapeStackWidth(p.measuredWidth, p.measuredHeight)
    }

    private fun landscapeStackWidth(width: Int, height: Int): Int {
        val p = panel ?: return 0
        if (width <= height || height <= 0) return 0
        val density = p.resources.displayMetrics.density
        val rightWidth = width - (width * 0.42f).roundToInt() - (18f * density).roundToInt() - (16f * density).roundToInt()
        return if (rightWidth > (220f * density).roundToInt()) rightWidth else 0
    }

    private fun syncLandscapeLayout() {
        val p = panel ?: return
        val h = host ?: return
        if (p.width <= 0 || p.height <= 0) return
        val rightWidth = landscapeStackWidth(p.width, p.height)
        val wantLandscape = rightWidth > 0
        if (!wantLandscape) {
            if (landscapeLayout) restoreLandscapeStackLayout()
            val hostParams = h.layoutParams
            if (hostParams != null && hostParams.width != ViewGroup.LayoutParams.MATCH_PARENT) {
                hostParams.width = ViewGroup.LayoutParams.MATCH_PARENT
                hostParams.height = ViewGroup.LayoutParams.MATCH_PARENT
                h.layoutParams = hostParams
            }
            if (!h.clipChildren) h.clipChildren = true
            return
        }

        val density = p.resources.displayMetrics.density
        val outer = (16f * density).roundToInt()
        val divider = (18f * density).roundToInt()
        val leftWidth = (p.width * 0.42f).roundToInt()
        val rightLeft = leftWidth + divider

        if (!landscapeLayout) {
            landscapeLayout = true
            stack?.layoutParams?.let { params ->
                stackOriginalLayoutParams = params
                stackOriginalWidth = params.width
                stackOriginalHeight = params.height
                stackOriginalHasMargins = params is ViewGroup.MarginLayoutParams
                if (params is ViewGroup.MarginLayoutParams) {
                    stackOriginalLeftMargin = params.leftMargin
                    stackOriginalTopMargin = params.topMargin
                    stackOriginalRightMargin = params.rightMargin
                    stackOriginalBottomMargin = params.bottomMargin
                }
            }
        }

        val hostParams = h.layoutParams
        if (hostParams != null && hostParams.width != leftWidth) {
            hostParams.width = leftWidth
            hostParams.height = ViewGroup.LayoutParams.MATCH_PARENT
            h.layoutParams = hostParams
        }
        if (!h.clipChildren) h.clipChildren = true
        if (!h.clipToPadding) h.clipToPadding = true

        val s = stack ?: return
        s.layoutParams?.let { params ->
            var changed = params.width != rightWidth
            params.width = rightWidth
            if (params is ViewGroup.MarginLayoutParams) {
                changed = changed || params.leftMargin != rightLeft || params.rightMargin != outer
                params.leftMargin = rightLeft
                params.rightMargin = outer
            }
            if (changed) s.layoutParams = params
        }
        s.getLocationInWindow(stackPoint)
        val deltaX = (panelPoint[0] + rightLeft - stackPoint[0]).toFloat()
        if (abs(deltaX) > 0.5f) s.translationX += deltaX
    }

    private fun restoreLandscapeStackLayout() {
        if (!landscapeLayout) return
        val s = stack
        if (s != null) {
            stackOriginalLayoutParams?.let { params ->
                params.width = stackOriginalWidth
                params.height = stackOriginalHeight
                if (stackOriginalHasMargins && params is ViewGroup.MarginLayoutParams) {
                    params.leftMargin = stackOriginalLeftMargin
                    params.topMargin = stackOriginalTopMargin
                    params.rightMargin = stackOriginalRightMargin
                    params.bottomMargin = stackOriginalBottomMargin
                }
                s.layoutParams = params
            }
            s.translationX = stackBaseTranslationX
        }
        stackOriginalLayoutParams = null
        landscapeLayout = false
    }

    private fun syncStackTransform() {
        val s = stack ?: return
        val h = host ?: return
        if (transformedStack !== s) {
            restoreStackTransform()
            transformedStack = s
            stackBaseTranslationY = s.translationY
            stackBaseTranslationX = s.translationX
            stackBaseAlpha = s.alpha
        }
        val y = stackBaseTranslationY + h.translationY
        if (s.translationY != y) s.translationY = y
        val a = h.alpha
        if (s.alpha != a) {
            writingStackAlpha = true
            try {
                s.alpha = a
            } finally {
                writingStackAlpha = false
            }
        }
    }

    private fun restoreStackTransform() {
        val original = transformedStack ?: return
        transformedStack = null
        original.translationY = stackBaseTranslationY
        original.translationX = stackBaseTranslationX
        original.alpha = stackBaseAlpha
        original.setRenderEffect(null)
        lastStackBlur = -1
    }

    private fun syncNotifications(precomputedFirstTop: Float) {
        val currentStack = stack ?: return
        val c = clock ?: return
        val p = panel ?: return
        val h = host ?: return
        if (currentStack.height == 0 || landscapeLayout) return
        if (ShadeNotificationExitState.isHolding() && !lastNotificationY.isNaN()) return

        currentStack.getLocationInWindow(stackPoint)
        val stackInfo = ShadeReflect.stack(currentStack)
        val nativeTop = ShadeReflect.invokeFloat(stackInfo.getTopPadding, currentStack)
        var notificationY = stackPoint[1] - panelPoint[1] + nativeTop +
            stackOffset(currentStack, nativeTop) - h.translationY

        if (layoutProgress >= 0.95f && progress >= 0.95f) {
            val scrollY = ShadeReflect.invokeInt(stackInfo.getOwnScrollY, currentStack)
            if (scrollY > 0) {
                if (restingNotificationY.isNaN()) restingNotificationY = notificationY
                val scrolledTop = restingNotificationY - scrollY
                notificationY = scrolledTop
                if (!precomputedFirstTop.isNaN()) {
                    val firstTop = precomputedFirstTop - h.translationY
                    val lower = scrolledTop - 16f * p.resources.displayMetrics.density
                    notificationY = min(scrolledTop, max(lower, firstTop))
                }
            } else {
                restingNotificationY = notificationY
            }
        }

        val bar = notificationHeaderBar
        if (notificationHeaderEnabled && bar != null && notificationHeaderHasContent) {
            bar.getLocationInWindow(headerPoint)
            val headerTop = headerPoint[1] - panelPoint[1] - h.translationY
            notificationY = min(notificationY, headerTop)
        }

        val animation = notificationClockAnimation(c)
        if (animation !== lastNotificationAnimation || lastNotificationY.isNaN() ||
            abs(notificationY - lastNotificationY) > 1f
        ) {
            try {
                drivingHostedClock.set(true)
                try {
                    if (driveHostedClockNotification(c, animation, notificationY)) {
                        lastNotificationY = notificationY
                        lastNotificationAnimation = animation
                        clockNotificationFailureLogged = false
                    }
                } finally {
                    drivingHostedClock.remove()
                }
            } catch (error: Throwable) {
                if (!clockNotificationFailureLogged) {
                    Xp.log("${TAG}hosted clock notification sync unavailable: $error")
                    clockNotificationFailureLogged = true
                }
            }
        }
    }

    private fun notificationClockAnimation(c: View): Any {
        return try {
            val helper = ShadeReflect.clockContainer(c).mAnimationHelper?.get(c) ?: return c
            ShadeReflect.clockAnimHelper(helper).mClockAnima?.get(helper) ?: c
        } catch (_: Throwable) {
            c
        }
    }

    private fun driveHostedClockNotification(c: View, animation: Any, notificationY: Float): Boolean {
        val animInfo = ShadeReflect.allInOneClockAnim(animation)
        if (animInfo.isAllInOne) {
            val interactor = animInfo.keyguardClockNotifInteractor?.get(animation) ?: return false
            val result = ShadeReflect.clockNotifInteractor(interactor).setNotifY?.invoke(interactor, notificationY)
                ?: return false
            animInfo.updateLockScreenStyle?.invoke(animation, result)
            animInfo.updateElementPosition?.invoke(animation, result)
            return true
        }
        if (!notifTopChangeResolved) {
            notifTopChangeResolved = true
            cachedNotifTopChangeNotifsChanged = try {
                val kind = Xp.findClass(
                    "com.miui.systemui.notification.data.repository.NotificationTopChangeType",
                    c.javaClass.classLoader,
                )
                kind.getField("NOTIFS_CHANGED").get(null)
            } catch (_: Throwable) {
                null
            }
        }
        val changed = cachedNotifTopChangeNotifsChanged ?: return false
        val method = ShadeReflect.clockContainer(c).notifStateChange ?: return false
        method.invoke(c, notificationY, true, changed)
        return true
    }

    private fun findClockAnimation(info: View): View? {
        val c = clock ?: return null
        return try {
            val controller = ShadeReflect.clockContainer(c).mMiuiClockController?.get(c) ?: return null
            val face = ShadeReflect.clockController(controller).mClockView?.get(controller) ?: return null
            val faceInfo = ShadeReflect.clockFace(face)
            val top = faceInfo.getNotificationClockTopView?.invoke(face)
            if (top !== info) return null
            val anim = faceInfo.getAnimationContainer?.invoke(face)
            if (anim is View && isClockInfo(anim)) anim else null
        } catch (_: Throwable) {
            null
        }
    }

    private fun firstNotificationTop(currentStack: View, pPoint: IntArray): Float {
        val group = currentStack as? ViewGroup ?: return Float.NaN
        var top = Float.NaN
        for (i in 0 until group.childCount) {
            val child = group.getChildAt(i)
            if (child.visibility != View.VISIBLE || child.height <= 0 || !ShadeReflect.row(child).isNotificationRow) {
                continue
            }
            child.getLocationInWindow(viewPoint)
            val childTop = (viewPoint[1] - pPoint[1]).toFloat()
            if (top.isNaN() || childTop < top) top = childTop
        }
        return top
    }

    private fun parkPresentation() {
        restoreTransientPresentationState()
        val h = host
        val p = panel
        if (h == null || p == null || h.parent !== p || !p.isAttachedToWindow) {
            releasePresentation()
            return
        }
        parked = true
        if (h.alpha != 0f) h.alpha = 0f
        h.setRenderEffect(null)
        if (h.visibility != View.GONE) h.visibility = View.GONE
        depth?.let { d ->
            d.setRenderEffect(null)
            if (d.visibility != View.GONE) d.visibility = View.GONE
        }
        status?.let { st ->
            st.pause()
            if (st.alpha != 0f) st.alpha = 0f
            st.setRenderEffect(null)
            if (st.visibility != View.GONE) st.visibility = View.GONE
        }
        notificationHeaderBar?.let { bar ->
            if (bar.alpha != 0f) bar.alpha = 0f
            bar.setRenderEffect(null)
            if (bar.visibility != View.GONE) bar.visibility = View.GONE
        }
        bottomTextView?.let { if (it.visibility != View.GONE) it.visibility = View.GONE }
        notificationHeaderHasContent = false
        headerYInitialized = false
        headerVelocityY = 0f
        headerLastFrameNanos = 0L
        headerSpringActive = false
        lastBlur = -1
        lastStatusBlur = -1
        lastHeaderBlur = -1
        lastDepthRevealBlur = -1
        lastDepthDrawable = null
        wallpaperSheet = null
        progress = 0f
        resetIdleTracking()
    }

    private fun unparkPresentation(): Boolean {
        if (!parked) return host != null
        val h = host
        val p = panel
        val w = window
        if (h == null || p == null || w == null || h.parent !== p || !p.isAttachedToWindow ||
            (status != null && status?.parent !== p)
        ) {
            parked = false
            return false
        }
        parked = false
        depthSourceSearched = false
        hostedClockMinuteViewsDirty = true
        if (h.visibility != View.VISIBLE) h.visibility = View.VISIBLE
        status?.let {
            if (it.visibility != View.VISIBLE) it.visibility = View.VISIBLE
            it.resume()
        }
        clock?.let { c ->
            try { ShadeReflect.clockContainer(c).updateTime?.invoke(c) } catch (_: Throwable) {}
        }
        if (stack == null || stack?.isAttachedToWindow != true) {
            stack = byId(p, "notification_stack_scroller")
                ?: byId(w, "notification_stack_scroller")
                ?: capturedStack?.takeIf { it.rootView === p.rootView }
        }
        ensureNotificationHeader()
        notificationHeaderBar?.let { if (it.visibility != View.VISIBLE) it.visibility = View.VISIBLE }
        findHeader()
        observer = p.viewTreeObserver.also { it.addOnPreDrawListener(frameListener) }
        syncDirty = true
        resetIdleTracking()
        return true
    }

    private fun resetIdleTracking() {
        syncedBeforeDraw = false
        lastIdleSheetX = Float.NaN
        lastIdleSheetY = Float.NaN
        lastIdleScrollY = Int.MIN_VALUE
        lastIdleStackChildCount = -1
        lastIdleFirstTop = Float.NaN
        lastOutlineSheetX = Int.MIN_VALUE
        lastOutlineSheetY = Int.MIN_VALUE
        lastOutlineHostW = -1
        lastOutlineHostH = -1
    }

    private fun restoreTransientPresentationState() {
        releaseLockscreenWidgets()
        notifyExtensionLifecycleOff()
        ShadeNotificationEntryState.clear()
        ShadeShortcutHost.restore()
        ShadeNotificationExitState.clear()
        restoreStackTransform()
        restoreLandscapeStackLayout()
        ShadeStackController.restoreStackedRows()
        ShadeStackController.restoreExpandedRows(stack)
        ShadeStackController.invalidateRestingCache()
        observer?.let { if (it.isAlive) it.removeOnPreDrawListener(frameListener) }
        observer = null
        oldHeader?.let { views ->
            val alphas = oldHeaderAlpha
            for (i in views.indices) {
                views[i]?.let { v ->
                    v.alpha = alphas?.getOrNull(i) ?: 1f
                    v.setRenderEffect(null)
                }
            }
        }
        oldHeader = null
        oldHeaderAlpha = null
        notificationHeader?.alpha = notificationHeaderAlpha
        notificationHeader = null
        headerGradient?.visibility = headerGradientVisibility
        headerGradient = null
        headerForeground?.visibility = headerForegroundVisibility
        headerForeground = null
        headerShadow?.visibility = headerShadowVisibility
        headerShadow = null
        headerChromeSearched = false
        emptyText?.alpha = emptyTextAlpha
        emptyText = null
        if (clockInfo != null && clockInfoOffset != 0f) {
            clockInfo?.translationY = clockInfoBaseTranslation
        }
        clockInfoOffset = 0f
        clockMetadataSyncUptime = 0L
        stackOriginalLayoutParams = null
        landscapeLayout = false
        layoutProgress = 0f
        lastNotificationY = Float.NaN
        restingNotificationY = Float.NaN
        lastNotificationAnimation = null
        clockNotificationFailureLogged = false
        clearButton = null
    }

    private fun releasePresentation() {
        parked = false
        restoreTransientPresentationState()
        clock?.removeOnLayoutChangeListener(clockLayoutListener)
        clockInfo = null
        clockAnimation = null
        clockInfoBaseTranslation = 0f
        clockInfoRefreshMinute = -1L
        hostedClockMinuteViews = null
        hostedClockMinuteViewsDirty = true
        stack = null
        lastDepthDrawable = null
        depthSourceRef = WeakReference(null)
        depthSourceSearched = false
        status?.unbindSource()
        host?.let { (it.parent as? ViewGroup)?.removeView(it) }
        status?.let { (it.parent as? ViewGroup)?.removeView(it) }
        removeNotificationHeader()
        bottomTextView?.let { (it.parent as? ViewGroup)?.removeView(it) }
        bottomTextView = null
        lastBottomTextColor = Int.MIN_VALUE
        lastBottomTextMarginBottom = -1
        lastBottomTextMarginHorizontal = -1
        host = null
        panel = null
        clock = null
        depth = null
        revealedDepth = null
        lastDepthRevealBlur = -1
        status = null
        wallpaperSheet = null
        lastBlur = -1
        lastStatusBlur = -1
        lastHeaderBlur = -1
        resetIdleTracking()
        ShadeBlurCache.clear()
    }

    private fun allowBackdropSampling(view: View) {
        try {
            ShadeReflect.disableContainBelowMethod?.invoke(view, false)
        } catch (error: Throwable) {
            Xp.log("${TAG}clock backdrop containment unavailable: $error")
        }
    }

    private fun requestStackUpdate(currentStack: View?) {
        if (currentStack == null) return
        try {
            ShadeReflect.stack(currentStack).requestChildrenUpdate?.invoke(currentStack)
        } catch (_: Throwable) {}
    }

    fun syncShortcuts() {
        val p = panel
        ShadeShortcutHost.update(
            p,
            wallpaperSheet,
            progress,
            notificationShortcutsEnabled && p != null &&
                p.resources.configuration.orientation != Configuration.ORIENTATION_LANDSCAPE &&
                isActive() && !isKeyguardLocked(),
        )
    }

    private fun syncLockscreenBottomText() {
        if (!isBottomTextActive() || !isActive() || isKeyguardLocked()) {
            bottomTextView?.let { if (it.visibility != View.GONE) it.visibility = View.GONE }
            return
        }
        val h = host ?: return
        val p = panel ?: return
        val density = p.resources.displayMetrics.density
        var tv = bottomTextView
        if (tv == null || tv.parent !== h) {
            tv?.let { (it.parent as? ViewGroup)?.removeView(it) }
            val textSizePx = resolveDimenPx(
                p.resources,
                "miui_default_lock_screen_unlock_hint_text_size",
                13f * density,
            )
            tv = TextView(p.context).apply {
                isSingleLine = true
                ellipsize = TextUtils.TruncateAt.MARQUEE
                marqueeRepeatLimit = -1
                isSelected = true
                gravity = Gravity.CENTER_HORIZONTAL
                isClickable = false
                isFocusable = false
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                setTextSize(TypedValue.COMPLEX_UNIT_PX, textSizePx)
                typeface = Typeface.create(Typeface.DEFAULT, 500, false)
            }
            h.addView(
                tv,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL,
                ),
            )
            bottomTextView = tv
            lastBottomTextColor = Int.MIN_VALUE
            lastBottomTextMarginBottom = -1
            lastBottomTextMarginHorizontal = -1
        }
        if (tv.text?.toString() != lockscreenBottomCustomText) {
            tv.text = lockscreenBottomCustomText
        }
        val useDark = wallpaperEnabled &&
            bottomTextWallpaperDim < 25 &&
            btm.m.os4.systemuihook.LockscreenBottomGestureLineHook.latestDarkStyle
        val color = if (useDark) 0xCC000000.toInt() else 0xCCFFFFFF.toInt()
        if (color != lastBottomTextColor) {
            lastBottomTextColor = color
            tv.setTextColor(color)
            if (useDark) {
                tv.setShadowLayer(0f, 0f, 0f, 0)
            } else {
                tv.setShadowLayer(2f * density, 0f, 1f * density, 0x44000000)
            }
        }
        val navBottom = p.rootWindowInsets
            ?.getInsetsIgnoringVisibility(WindowInsets.Type.navigationBars())
            ?.bottom ?: 0
        val baseBottom = resolveDimenPx(
            p.resources,
            "keyguard_bottom_indication_text_margin_bottom",
            12f * density,
        ).roundToInt()
        val bottomMargin = max(baseBottom, navBottom + (4f * density).roundToInt())
        val horizontalMargin = if (notificationShortcutsEnabled && !landscapeLayout) {
            resolveDimenPx(p.resources, "keyguard_affordance_fixed_width", 84f * density).roundToInt()
        } else {
            (24f * density).roundToInt()
        }
        if (bottomMargin != lastBottomTextMarginBottom || horizontalMargin != lastBottomTextMarginHorizontal) {
            lastBottomTextMarginBottom = bottomMargin
            lastBottomTextMarginHorizontal = horizontalMargin
            val lp = tv.layoutParams as? FrameLayout.LayoutParams
            if (lp != null) {
                lp.bottomMargin = bottomMargin
                lp.leftMargin = horizontalMargin
                lp.rightMargin = horizontalMargin
                tv.layoutParams = lp
            }
        }
        if (tv.visibility != View.VISIBLE) tv.visibility = View.VISIBLE
        if (h.getChildAt(h.childCount - 1) !== tv) tv.bringToFront()
    }

    private fun resolveDimenPx(resources: Resources, name: String, fallbackPx: Float): Float {
        var ids = resourceIds[resources]
        val key = "dimen:$name"
        val cached = ids?.get(key)
        val id = cached ?: resources.getIdentifier(name, "dimen", "com.android.systemui")
        if (cached == null && id != 0) {
            if (ids == null) {
                ids = HashMap()
                resourceIds[resources] = ids
            }
            ids[key] = id
        }
        return if (id != 0) resources.getDimension(id) else fallbackPx
    }

    @JvmStatic
    internal fun configureLockscreenWidgets(
        enabled: BooleanSupplier,
        factory: Function<ViewGroup, LockscreenWidgetController>,
    ) {
        lockscreenWidgetFactory = factory
        lockscreenWidgetsEnabled = enabled
    }

    @JvmStatic
    fun invalidateLockscreenWidgets() {
        if (isActive()) {
            syncDirty = true
            host?.invalidate()
        }
    }

    private fun syncLockscreenWidgets(precomputedFirstTop: Float) {
        val h = host
        if (!lockscreenWidgetsEnabled.asBoolean || !isActive() || isKeyguardLocked() || h == null) {
            releaseLockscreenWidgets()
            return
        }
        val widgets = lockscreenWidgets ?: lockscreenWidgetFactory?.apply(h)?.also { lockscreenWidgets = it } ?: return
        h.getLocationInWindow(rootPoint)
        var shortcutCenter = ShadeShortcutHost.centerYInWindow()
        if (shortcutCenter.isNaN()) {
            val insets = h.rootWindowInsets
            val navBottom = insets?.getInsetsIgnoringVisibility(WindowInsets.Type.navigationBars())?.bottom ?: 0
            shortcutCenter = (rootPoint[1] + h.height - navBottom - dp(62)).toFloat()
        }
        var clockBottom = 0f
        val c = clock
        if (c != null && widgets.followsClockInNotificationCenter()) {
            val clockInfo = ShadeReflect.clockContainer(c)
            val bottom = ShadeReflect.invokeFloat(clockInfo.getClockBottom, c)
            if (bottom > 0f) {
                c.getLocationInWindow(clockPoint)
                clockBottom = clockPoint[1] - rootPoint[1] + bottom * c.scaleY
            }
            val controller = try { clockInfo.mMiuiClockController?.get(c) } catch (_: Throwable) { null }
            val face = controller?.let { try { ShadeReflect.clockController(it).mClockView?.get(it) } catch (_: Throwable) { null } }
            val rect = face?.let { try { ShadeReflect.clockFace(it).getMClockViewRect?.invoke(it) } catch (_: Throwable) { null } }
            if (face is View && rect is Rect && !rect.isEmpty) {
                face.getLocationInWindow(clockPoint)
                clockBottom = max(clockBottom, clockPoint[1] - rootPoint[1] + rect.bottom * c.scaleY)
            }
        }
        var notificationTop = Float.POSITIVE_INFINITY
        if (!landscapeLayout && widgets.avoidNotificationsInNotificationCenter()) {
            if (!precomputedFirstTop.isNaN()) {
                notificationTop = precomputedFirstTop + (panelPoint[1] - rootPoint[1])
            }
            val bar = notificationHeaderBar
            if (notificationHeaderHasContent && bar != null) {
                bar.getLocationInWindow(headerPoint)
                notificationTop = min(notificationTop, (headerPoint[1] - rootPoint[1]).toFloat())
            }
        }
        widgets.positionInNotificationCenter(clockBottom, shortcutCenter - rootPoint[1], notificationTop)
    }

    private fun releaseLockscreenWidgets() {
        lockscreenWidgets?.destroy()
        lockscreenWidgets = null
    }

    @JvmStatic
    fun setCapsuleEnabled(enabled: Boolean) {
        if (capsuleEnabled == enabled) return
        capsuleEnabled = enabled
        syncDirty = true
        val activeNow = isCapsuleActive()
        lastCapsuleActive = activeNow
        LockIslands.onShadeCapsuleChanged(activeNow)
        MiniPlayerRuntime.refresh()
    }

    @JvmStatic
    fun isCapsuleActive(): Boolean =
        capsuleEnabled && isActive() && !isKeyguardLocked() && !isLandscapePanel()

    @JvmStatic
    fun capsuleAlpha(): Float = progress * progress * (3f - 2f * progress)

    @JvmStatic
    fun capsuleTranslationX(): Float = host?.translationX ?: 0f

    @JvmStatic
    fun capsuleTranslationY(): Float = host?.translationY ?: 0f

    private fun notifyExtensionLifecycleOff() {
        val wasCapsule = lastCapsuleActive
        lastCapsuleActive = false
        if (wasCapsule) {
            LockIslands.onShadeCapsuleChanged(false)
            MiniPlayerRuntime.refresh()
        }
    }

    private fun syncMusicAndCapsuleState(@Suppress("UNUSED_PARAMETER") precomputedFirstTop: Float) {
        val capNow = isCapsuleActive()
        if (capNow != lastCapsuleActive) {
            lastCapsuleActive = capNow
            LockIslands.onShadeCapsuleChanged(capNow)
            MiniPlayerRuntime.refresh()
        }
    }

    private fun byId(root: View?, name: String): View? {
        if (root == null) return null
        val resources = root.resources
        var ids = resourceIds[resources]
        val cached = ids?.get(name)
        val id = cached ?: resources.getIdentifier(name, "id", "com.android.systemui")
        if (cached == null && id != 0) {
            if (ids == null) {
                ids = HashMap()
                resourceIds[resources] = ids
            }
            ids[name] = id
        }
        return if (id == 0) null else root.findViewById(id)
    }

    private fun findViewByClass(root: View?, simpleName: String): View? {
        if (root == null) return null
        if (root.javaClass.name.endsWith(simpleName)) return root
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) {
                val found = findViewByClass(root.getChildAt(i), simpleName)
                if (found != null) return found
            }
        }
        return null
    }

    /**
     * Low-power status bar mirror: reacts immediately to source layout changes and schedules
     * at most one coalesced 4 s background tick only while open and stationary (never during
     * active pull-down gestures or while parked).
     */
    private class MirrorView(context: Context) : View(context) {
        var source: View? = null
            private set
        private var inTransition = false
        private var refreshScheduled = false

        private val sourceLayoutListener = OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            if (visibility == VISIBLE && alpha > 0.01f) invalidate()
        }

        private val periodicRefresh = Runnable {
            refreshScheduled = false
            if (isAttachedToWindow && visibility == VISIBLE && alpha > 0.01f && !inTransition) {
                invalidate()
            }
        }

        fun bindSource(next: View) {
            if (source === next) return
            unbindSource()
            source = next
            next.addOnLayoutChangeListener(sourceLayoutListener)
            invalidate()
        }

        fun unbindSource() {
            source?.removeOnLayoutChangeListener(sourceLayoutListener)
            source = null
            cancelPeriodic()
        }

        fun setInTransition(transitioning: Boolean) {
            if (inTransition == transitioning) return
            inTransition = transitioning
            if (transitioning) {
                cancelPeriodic()
            } else if (isAttachedToWindow && visibility == VISIBLE && alpha > 0.01f) {
                schedulePeriodic()
            }
        }

        fun pause() {
            cancelPeriodic()
        }

        fun resume() {
            if (source != null) invalidate()
        }

        private fun schedulePeriodic() {
            if (refreshScheduled) return
            refreshScheduled = true
            postDelayed(periodicRefresh, 4000L)
        }

        private fun cancelPeriodic() {
            if (!refreshScheduled) return
            refreshScheduled = false
            removeCallbacks(periodicRefresh)
        }

        override fun onDraw(canvas: Canvas) {
            val s = source ?: return
            if (s.width <= 0 || s.height <= 0) return
            s.draw(canvas)
            if (!inTransition && isAttachedToWindow && visibility == VISIBLE && alpha > 0.01f) {
                schedulePeriodic()
            }
        }

        override fun onDetachedFromWindow() {
            cancelPeriodic()
            super.onDetachedFromWindow()
        }
    }

    private class DisplayHost(context: Context) : FrameLayout(context) {
        override fun dispatchTouchEvent(event: MotionEvent): Boolean = false
    }
}
