// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 btm_m
package btm.m.os4.systemuihook

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.content.SharedPreferences
import android.content.res.Configuration
import android.content.res.Resources
import android.graphics.BitmapFactory
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.BitmapDrawable
import android.net.Uri
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.telephony.SubscriptionManager
import android.text.SpannableString
import android.text.Spanned
import android.text.style.RelativeSizeSpan
import btm.m.os4.systemuihook.ModuleLog as Log
import android.util.TypedValue
import android.view.Display
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import io.github.libxposed.api.XposedInterface.ExceptionMode
import io.github.libxposed.api.XposedInterface.HookBuilder
import io.github.libxposed.api.XposedModule
import java.lang.ref.WeakReference
import java.lang.reflect.Executable
import java.util.Collections
import java.util.IdentityHashMap
import java.util.LinkedHashMap
import java.util.WeakHashMap
import java.io.ByteArrayInputStream
import java.util.zip.ZipInputStream
import kotlin.math.ceil
import kotlin.math.roundToInt

private data class StackedMobileSubscription(
    val slot: Int,
    val dataSim: Boolean?,
    val dataConnected: Boolean?,
    val isDefault: Boolean?,
    val signalLevel: Int,
    val inService: Boolean = true,
)

private class StackedMobilePresentation(
    val root: ViewGroup,
    var signal: ImageView,
    var subscriptionId: Int,
) {
    var attachListenerInstalled = false
    var refreshPending = false
    var independentType: TextView? = null
    var mobileSignalContainer: ViewGroup? = null
    var mobileGroup: ViewGroup? = null
    var networkTypeView: TextView? = null
    var systemMobileType: ImageView? = null
    var savedSystemMobileTypeEndToStart: Int? = null
    var savedSystemMobileTypeTopToTop: Int? = null
    var systemMobileInOut: ImageView? = null
    var savedSystemMobileInOutEndToStart: Int? = null
    var savedSystemMobileInOutTopToTop: Int? = null
    var savedSystemMobileInOutBottomToBottom: Int? = null
    var mobileSatelliteView: ImageView? = null
    var networkTypeSource: Any? = null
    var signalColorSource: Any? = null
    var miuiViewModel: Any? = null
    var originIconInteractor: Any? = null
    var mobileBinding: Any? = null
    var nativeTextColor: Int? = null
    var dualContainer: FrameLayout? = null
    var dualSignal: ImageView? = null
    var savedDualTranslationY: Float? = null
    var savedDualMargins: IntArray? = null
    var savedRootVisibility: Int? = null
    var rootHiddenByStacked = false
    var savedIndependentView: TextView? = null
    var savedIndependentTypeface: Typeface? = null
    var hasSavedIndependentTypeface = false
    var savedIndependentTranslationY: Float? = null
    var savedIndependentMargins: IntArray? = null
    var savedIndependentParent: ViewGroup? = null
    var savedIndependentIndex: Int = -1
    var savedIndependentLayoutParams: ViewGroup.LayoutParams? = null
}

/**
 * The Hyper Helper default stacked icon: a full four-column signal on top and
 * a four-dot signal below.  It deliberately has its own geometry instead of
 * squeezing two unrelated SystemUI drawables into one ImageView.
 */
private class StackedMobileDrawable(
    private val upperLevel: Int,
    private val lowerLevel: Int,
    private val cornerRadiusPx: Float?,
) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var drawableAlpha = 0xFF
    private var tint: ColorStateList? = null
    private var drawableColorFilter: ColorFilter? = null

    override fun draw(canvas: Canvas) {
        val bounds = bounds
        val width = bounds.width().toFloat()
        val height = bounds.height().toFloat()
        if (width <= 0f || height <= 0f) return

        // Coordinates match XiaomiHelper's Signal-HyperOS3-Stacked.svg viewBox.
        val columnLeft = 0.108f
        val columnWidth = 0.124f
        val columnGap = 0.0886f
        val topRowBottom = 0.5985f
        val topRowTops = floatArrayOf(0.4635f, 0.3907f, 0.288f, 0.1987f)
        val lowerRowTop = 0.6661f
        val lowerRowBottom = 0.8013f
        val corner = cornerRadiusPx ?: minOf(width * 0.027f, height * 0.027f)
        paint.color = tint?.getColorForState(state, Color.WHITE) ?: Color.WHITE
        paint.colorFilter = drawableColorFilter

        drawSignalRow(canvas, upperLevel, columnLeft, columnWidth, columnGap, topRowTops, topRowBottom, corner)
        drawSignalRow(
            canvas,
            lowerLevel,
            columnLeft,
            columnWidth,
            columnGap,
            floatArrayOf(lowerRowTop, lowerRowTop, lowerRowTop, lowerRowTop),
            lowerRowBottom,
            corner,
        )
    }

    private fun drawSignalRow(
        canvas: Canvas,
        level: Int,
        columnLeft: Float,
        columnWidth: Float,
        columnGap: Float,
        tops: FloatArray,
        bottom: Float,
        corner: Float,
    ) {
        val bounds = bounds
        val width = bounds.width().toFloat()
        val height = bounds.height().toFloat()
        for (column in 0 until 4) {
            val left = bounds.left + (columnLeft + column * (columnWidth + columnGap)) * width
            val top = bounds.top + tops[column] * height
            val right = left + columnWidth * width
            val rowBottom = bounds.top + bottom * height
            paint.alpha = if (column < level.coerceIn(0, 4)) drawableAlpha else (drawableAlpha * 0.35f).toInt()
            val radius = minOf(corner, (right - left) / 2f, (rowBottom - top) / 2f)
            canvas.drawRoundRect(left, top, right, rowBottom, radius, radius, paint)
        }
    }

    override fun setAlpha(alpha: Int) {
        drawableAlpha = alpha
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        drawableColorFilter = colorFilter
        invalidateSelf()
    }

    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    override fun setTintList(tint: ColorStateList?) {
        this.tint = tint
        invalidateSelf()
    }

    override fun onStateChange(state: IntArray): Boolean {
        if (tint?.isStateful == true) invalidateSelf()
        return tint?.isStateful == true
    }

    override fun isStateful(): Boolean = tint?.isStateful == true
}

/**
 * Owns status-bar signal, network-type, battery and left-side icon hooks.
 * Process dispatch and the mixed global visibility/resource hooks remain in the module.
 * Shared reflection and deoptimization keep their original owners through callbacks.
 */
internal class StatusBarHooks(
    private val module: XposedModule,
    private val hookDeoptimized: (Executable) -> HookBuilder,
    private val readInstanceField: (Any, String) -> Any?,
    private val readInheritedField: (Any?, String) -> Any?,
    private val systemUiPackageName: String,
    private val keepThemeKey: String,
    private val hideClockTextKey: String,
    private val mobileNetworkTypeModeKey: String,
    private val stackedMobileDualContainerId: Int,
    private val logTag: String,
    private val applicationContext: () -> Context?,
) {
    private val secondsHook = StatusBarSecondsHook(module, hookDeoptimized, readInheritedField, systemUiPackageName)

    fun installAdjustmentHooks(classLoader: ClassLoader, preferences: SharedPreferences) {
        if (!ModuleSafetyRuntime.allows(SafetySection.STATUS_BAR)) return
        if (statusBarAdjustmentHooksInstalled) return
        secondsHook.install(classLoader, preferences)
        installClockSizeRefreshHook(classLoader, preferences)
        installStatusBarIconSizeHooks(classLoader, preferences)
        installIconSpacingHooks(classLoader, preferences)
        installBatteryPercentageHook(classLoader, preferences)
        installFocusModeStatusBarIconHook(classLoader, preferences)
        installAdjustmentPreferenceListener(preferences)
        installImportedIconHooks(preferences)
        statusBarAdjustmentHooksInstalled = true
    }

    private fun installFocusModeStatusBarIconHook(
        classLoader: ClassLoader,
        preferences: SharedPreferences,
    ) {
        if (focusModeStatusBarIconHookInstalled) return
        runCatching {
            val iconViewClass = classLoader.loadClass("com.android.systemui.statusbar.StatusBarIconView")
            val getIconMethod = iconViewClass.declaredMethods.firstOrNull {
                it.name == "getIcon" && it.parameterCount == 1
            } ?: error("StatusBarIconView.getIcon(StatusBarIcon) unavailable")
            val updateDrawableMethod = iconViewClass.declaredMethods.firstOrNull {
                it.name == "updateDrawable" && it.parameterCount == 1 &&
                    it.parameterTypes[0] == Boolean::class.javaPrimitiveType
            }?.apply { isAccessible = true }
            focusModeUpdateDrawableMethod = updateDrawableMethod

            hookDeoptimized(getIconMethod)
                .setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("status-bar:focus-mode-zen-icon")
                .intercept { chain ->
                    val view = chain.thisObject as? ImageView
                    val slot = view?.let { readInheritedField(it, "mSlot") as? String }
                    val notification = view?.let { readInheritedField(it, "mNotification") }
                    if (view != null && slot == "zen" && notification == null) {
                        focusModeStatusBarIcons[view] = true
                        val focus = readControlCenterFocusModeSettings(preferences)
                        if (focus.enabled && focus.showInStatusBar) {
                            val activeId = ControlCenterFocusModeRuntime.activeModeId ?: focus.activeId
                            val mode = focus.modes.firstOrNull { it.id == activeId } ?: focus.modes.firstOrNull()
                            if (mode != null) {
                                return@intercept runCatching {
                                    CcFocusIcons.statusBarModeDrawable(view.context, mode)
                                }.getOrElse { chain.proceed() }
                            }
                        }
                    }
                    chain.proceed()
                }

            ControlCenterFocusModeRuntime.addListener {
                refreshFocusModeStatusBarIcons()
            }
            if (focusModePreferenceListener == null) {
                val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
                    if (
                        key == null ||
                        key == KEY_CC_FOCUS_MODE_ENABLED ||
                        key == KEY_CC_FOCUS_MODE_STATUS_BAR_ICON ||
                        key == KEY_CC_FOCUS_MODE_LIST ||
                        key == KEY_CC_FOCUS_MODE_ACTIVE_ID
                    ) {
                        if (key == KEY_CC_FOCUS_MODE_ACTIVE_ID) {
                            ControlCenterFocusModeRuntime.updateActiveModeId(
                                preferences.getString(KEY_CC_FOCUS_MODE_ACTIVE_ID, null),
                            )
                        }
                        refreshFocusModeStatusBarIcons()
                    }
                }
                focusModePreferenceListener = listener
                preferences.registerOnSharedPreferenceChangeListener(listener)
            }
            focusModeStatusBarIconHookInstalled = true
            btm.m.os4.systemuihook.HookModuleLogger.log(
                module,
                Log.INFO,
                logTag,
                "Installed Focus Mode status bar icon hook",
            )
        }.onFailure { error ->
            btm.m.os4.systemuihook.HookModuleLogger.log(
                module,
                Log.WARN,
                logTag,
                "Focus Mode status bar icon hook unavailable",
                error,
            )
        }
    }

    private fun refreshFocusModeStatusBarIcons() {
        val updateMethod = focusModeUpdateDrawableMethod ?: return
        val refreshTask = Runnable {
            val snapshot = synchronized(focusModeStatusBarIcons) {
                focusModeStatusBarIcons.keys.toList()
            }
            snapshot.forEach { view ->
                runCatching {
                    updateMethod.invoke(view, true)
                    view.invalidate()
                }
            }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            refreshTask.run()
        } else {
            Handler(Looper.getMainLooper()).post(refreshTask)
        }
    }

    private fun installClockSizeRefreshHook(classLoader: ClassLoader, preferences: SharedPreferences) {
        runCatching {
            val controller = classLoader.loadClass("com.android.systemui.statusbar.policy.MiuiStatusBarClockController")
            controller.declaredMethods.filter {
                it.name == "onMiuiThemeChanged" || it.name == "onDensityOrFontScaleChanged"
            }.forEachIndexed { index, method ->
                hookDeoptimized(method).setExceptionMode(ExceptionMode.PROTECTIVE)
                    .setId("status-bar:clock-size-refresh-$index")
                    .intercept { chain ->
                        val result = chain.proceed()
                        if (preferences.getBoolean("clock_enabled", false)) {
                            val size = preferences.getFloat("clock_size", 14.8f).coerceIn(10f, 24f)
                            (readInheritedField(chain.thisObject, "mClockListeners") as? Iterable<*>)
                                ?.forEach { (it as? TextView)?.setTextSize(TypedValue.COMPLEX_UNIT_SP, size) }
                        }
                        result
                    }
            }
        }.onFailure { btm.m.os4.systemuihook.HookModuleLogger.log(module, Log.WARN, logTag, "Could not install clock size refresh hook", it) }
    }

    private fun installStatusBarIconSizeHooks(classLoader: ClassLoader, preferences: SharedPreferences) {
        installIconSizeLayoutHooks(classLoader, preferences)
        runCatching {
            val iconClass = classLoader.loadClass("com.android.systemui.statusbar.StatusBarIconView")
            iconClass.declaredConstructors.forEachIndexed { index, constructor ->
                hookDeoptimized(constructor).setExceptionMode(ExceptionMode.PROTECTIVE)
                    .setId("status-bar:icon-size-init-$index")
                    .intercept { chain ->
                        val result = chain.proceed()
                        (chain.thisObject as? View)?.let { trackIconSize(it, preferences) }
                        result
                    }
            }
        }.onFailure { btm.m.os4.systemuihook.HookModuleLogger.log(module, Log.WARN, logTag, "Could not install legacy status icon size hook", it) }

        runCatching {
            val modernClass = classLoader.loadClass(MODERN_STATUS_BAR_VIEW_CLASS)
            modernClass.declaredMethods.filter {
                (it.name == "initView" || it.name == "onDensityOrFontScaleChanged")
            }.forEachIndexed { index, method ->
                hookDeoptimized(method).setExceptionMode(ExceptionMode.PROTECTIVE)
                    .setId("status-bar:modern-icon-size-$index")
                    .intercept { chain ->
                        val result = chain.proceed()
                        (chain.thisObject as? View)?.let { trackIconSize(it, preferences) }
                        result
                    }
            }
        }.onFailure { btm.m.os4.systemuihook.HookModuleLogger.log(module, Log.WARN, logTag, "Could not install modern status icon size hook", it) }
    }

    private fun statusBarIconSizeFactor(preferences: SharedPreferences): Float =
        (1f + preferences.getFloat(
            KEY_STATUS_BAR_ICON_SIZE_PERCENT,
            STATUS_BAR_ICON_SIZE_PERCENT_DEFAULT,
        ).coerceIn(STATUS_BAR_ICON_SIZE_PERCENT_RANGE) / 100f).coerceIn(0f, 2f)

    private fun installIconSizeLayoutHooks(classLoader: ClassLoader, preferences: SharedPreferences) {
        val measuredDimension = View::class.java.getDeclaredMethod(
            "setMeasuredDimension", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType,
        ).apply { isAccessible = true }
        fun setWidth(view: View, width: Int) {
            measuredDimension.invoke(
                view,
                width or (view.measuredWidthAndState and View.MEASURED_STATE_MASK),
                view.measuredHeightAndState,
            )
        }
        runCatching {
            val type = classLoader.loadClass(BATTERY_METER_VIEW_CLASS)
            hookDeoptimized(type.getDeclaredMethod("onMeasure", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType))
                .setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("status-bar:battery-size-measure")
                .intercept { chain ->
                    val result = chain.proceed()
                    val view = chain.thisObject as? View ?: return@intercept result
                    if (!sizedIconViews.containsKey(view)) return@intercept result
                    val nativeWidth = view.measuredWidth
                    batteryIconLayouts[view] = BatteryIconLayout(nativeWidth)
                    val allocatedWidth = ceil(nativeWidth * iconSizeFactor(view, preferences).coerceAtLeast(1f)).toInt()
                    if (allocatedWidth != nativeWidth) setWidth(view, allocatedWidth)
                    result
                }
            hookDeoptimized(type.getDeclaredMethod(
                "onLayout", Boolean::class.javaPrimitiveType,
                Int::class.javaPrimitiveType, Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType, Int::class.javaPrimitiveType,
            )).setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("status-bar:battery-size-content-layout")
                .intercept { chain ->
                    val view = chain.thisObject as? View
                    val nativeWidth = view?.let { batteryIconLayouts[it]?.nativeWidth }
                    val result = if (nativeWidth == null || view.width == nativeWidth) {
                        chain.proceed()
                    } else {
                        val args = chain.args.toTypedArray()
                        args[3] = (chain.getArg(1) as Int) + nativeWidth
                        chain.proceed(args)
                    }
                    // Also refresh when only the boundary allocation changed at a fixed outer size.
                    if (view != null && sizedIconViews.containsKey(view)) applyIconSize(view, preferences)
                    result
                }
        }.onFailure { btm.m.os4.systemuihook.HookModuleLogger.log(module, Log.WARN, logTag, "Could not install battery size layout hooks", it) }

        runCatching {
            val type = classLoader.loadClass("com.android.systemui.statusbar.views.MiuiStatusBatteryContainer")
            hookDeoptimized(type.getDeclaredMethod("onMeasure", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType))
                .setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("status-bar:signal-battery-boundary-measure")
                .intercept { chain ->
                    val owner = chain.thisObject as? View ?: return@intercept chain.proceed()
                    val battery = readInheritedField(owner, "mBattery") as? View
                    // View.measure may reuse a cached measurement. Remove only our previous
                    // boundary allocation before the parent's one original measurement.
                    battery?.let { view -> batteryIconLayouts[view]?.let { previous ->
                        if (previous.boundarySpacing != 0) {
                            setWidth(view, (view.measuredWidth - previous.boundarySpacing).coerceAtLeast(0))
                            batteryIconLayouts[view] = previous.copy(boundarySpacing = 0)
                        }
                    } }
                    val result = chain.proceed()
                    val layout = battery?.let { batteryIconLayouts[it] } ?: return@intercept result
                    val statusIcons = readInheritedField(owner, "mStatusIcon") as? View ?: return@intercept result
                    val privacy = readInheritedField(owner, "mPrivacyState").toString()
                    if (battery.visibility != View.VISIBLE || statusIcons.visibility != View.VISIBLE ||
                        (readInheritedField(battery, "mLayoutFromTag") as? Number)?.toInt() != 0 ||
                        readInheritedField(owner, "mIsHideBattery") == true ||
                        privacy == "START_SHOW_PRIVACY" || privacy == "COMPLETE_SHOW_PRIVACY"
                    ) return@intercept result
                    // measureViews already excludes blocked/hidden slots and is ordered from
                    // start to end. Only the icon next to the battery contributes edge overflow;
                    // never reserve a scaled width for each SIM or multiply the manual spacing.
                    val edge = (readInheritedField(statusIcons, "measureViews") as? List<*>)
                        ?.filterIsInstance<View>()?.lastOrNull {
                            it.visibility == View.VISIBLE && it.measuredWidth > 0
                        } ?: return@intercept result
                    val edgeScale = iconSizeFactor(edge, preferences)
                    // A zero native inter-icon gap leaves the enlarged signal flush against the
                    // battery even after its overflow is reserved. Keep a visible gap at this
                    // one boundary; the manual icon-spacing setting stays independent.
                    val clearance = if (edgeScale > 1f) 2f * owner.resources.displayMetrics.density else 0f
                    val extra = ceil(edge.measuredWidth * (edgeScale - 1f).coerceAtLeast(0f) / 2f + clearance).toInt()
                    if (extra != 0) {
                        setWidth(battery, battery.measuredWidth + extra)
                        batteryIconLayouts[battery] = layout.copy(boundarySpacing = extra)
                        val widthSpec = chain.getArg(0) as Int
                        val width = when (View.MeasureSpec.getMode(widthSpec)) {
                            View.MeasureSpec.EXACTLY -> owner.measuredWidth
                            View.MeasureSpec.AT_MOST -> (owner.measuredWidth + extra).coerceAtMost(View.MeasureSpec.getSize(widthSpec))
                            else -> owner.measuredWidth + extra
                        }
                        if (width != owner.measuredWidth) setWidth(owner, width)
                    }
                    result
                }
        }.onFailure { btm.m.os4.systemuihook.HookModuleLogger.log(module, Log.WARN, logTag, "Could not install signal/battery boundary hook", it) }
    }

    private fun installIconSpacingHooks(classLoader: ClassLoader, preferences: SharedPreferences) {
        runCatching {
            val containerClass = classLoader.loadClass("com.android.systemui.statusbar.views.MiuiStatusIconContainer")
            val spacingField = containerClass.getDeclaredField("iconSpacing").apply { isAccessible = true }
            val layoutFromField = containerClass.getDeclaredField("_layoutFrom").apply { isAccessible = true }
            containerClass.declaredMethods.filter { it.name == "onMeasure" || it.name == "onLayout" }
                .forEachIndexed { index, method ->
                    hookDeoptimized(method).setExceptionMode(ExceptionMode.PROTECTIVE)
                        .setId("status-bar:icon-spacing-$index")
                        .intercept { chain ->
                            val view = chain.thisObject as? View ?: return@intercept chain.proceed()
                            if (layoutFromField.getInt(view) != 0) return@intercept chain.proceed()
                            spacedIconContainers[view] = true
                            val original = spacingField.getInt(view)
                            val percent = readStatusBarIconSpacing(preferences) / 100f
                            // HyperOS ships this resource as 0sp. Multiplication alone then
                            // makes every slider value identical; preserve zero at the default
                            // and use a density-aware basis for positive adjustments.
                            val basis = if (original > 0) original.toFloat()
                                else 4f * view.resources.displayMetrics.density
                            spacingField.setInt(view, (original + basis * percent).roundToInt().coerceAtLeast(0))
                            try {
                                chain.proceed()
                            } finally {
                                spacingField.setInt(view, original)
                            }
                        }
                }
        }.onFailure { btm.m.os4.systemuihook.HookModuleLogger.log(module, Log.WARN, logTag, "Could not install status icon spacing hooks", it) }
    }

    private data class BatteryIconLayout(val nativeWidth: Int, val boundarySpacing: Int = 0)

    private fun trackIconSize(view: View, preferences: SharedPreferences) {
        if (sizedIconViews.put(view, true) == null) {
            view.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
                applyIconSize(view, preferences)
            }
        }
        applyIconSize(view, preferences)
    }

    private fun applyIconSize(view: View, preferences: SharedPreferences) {
        val factor = iconSizeFactor(view, preferences)
        val batteryLayout = batteryIconLayouts[view]
        val contentWidth = batteryLayout?.nativeWidth ?: view.width
        val extraGap = batteryLayout?.boundarySpacing ?: 0
        val gapTranslation = if (view.layoutDirection == View.LAYOUT_DIRECTION_RTL) -extraGap / 2f else extraGap / 2f
        view.animationMatrix = if (factor == 1f && extraGap == 0) null else Matrix().apply {
            setScale(factor, factor, contentWidth / 2f, view.height / 2f)
            postTranslate((view.width - contentWidth) / 2f + gapTranslation, 0f)
        }
        view.invalidate()
    }

    private fun iconSizeFactor(view: View, preferences: SharedPreferences): Float {
        // Overflow dots are StatusBarIconViews nested inside modern signal views.
        // Scale the owning view only, and leave Folme's scaleX/scaleY animation intact.
        val nested = generateSequence(view.parent as? View) { it.parent as? View }
            .any { sizedIconViews.containsKey(it) }
        val batteryOutsideStatusBar = view.javaClass.name == BATTERY_METER_VIEW_CLASS &&
            (readInheritedField(view, "mLayoutFromTag") as? Number)?.toInt() != 0
        return if (nested || batteryOutsideStatusBar) 1f else statusBarIconSizeFactor(preferences)
    }

    private fun installAdjustmentPreferenceListener(preferences: SharedPreferences) {
        if (adjustmentPreferenceListener != null) return
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == null || key == KEY_STATUS_BAR_ICON_SIZE_PERCENT || key == KEY_STATUS_BAR_ICON_SPACING_PERCENT) {
                val views = synchronized(sizedIconViews) { sizedIconViews.keys.toList() }
                views.forEach { view -> view.post {
                    view.requestLayout()
                    applyIconSize(view, preferences)
                } }
                val containers = synchronized(spacedIconContainers) { spacedIconContainers.keys.toList() }
                containers.forEach { view -> view.post { view.requestLayout() } }
            }
            if (key == null || key == KEY_STATUS_BAR_BATTERY_PERCENT_MODE ||
                key == KEY_CONTROL_CENTER_BATTERY_PERCENT_MODE
            ) {
                val views = synchronized(batteryStyleViews) { batteryStyleViews.keys.toList() }
                views.forEach { view -> view.post { replayBatteryStyle(view) } }
            }
        }
        adjustmentPreferenceListener = listener
        preferences.registerOnSharedPreferenceChangeListener(listener)
    }

    private fun replayBatteryStyle(target: Any) {
        val style = (readInheritedField(target, "mStoreRealStyle") as? Number)?.toInt() ?: return
        if (style < 0) return // The first controller callback has not arrived yet.
        runCatching { batteryStyleMethod?.invoke(target, style) }
            .onFailure { btm.m.os4.systemuihook.HookModuleLogger.log(module, Log.WARN, logTag, "Could not refresh battery percentage style", it) }
    }

    private fun installBatteryPercentageHook(classLoader: ClassLoader, preferences: SharedPreferences) {
        runCatching {
            val viewClass = classLoader.loadClass(BATTERY_METER_VIEW_CLASS)
            val realStyleField = viewClass.getDeclaredField("mStoreRealStyle").apply { isAccessible = true }
            val styleMethods = viewClass.declaredMethods.filter {
                it.name == "onBatteryStyleChanged" &&
                    it.parameterTypes.contentEquals(arrayOf(Int::class.javaPrimitiveType))
            }.onEach { it.isAccessible = true }
            styleMethods.forEachIndexed { index, method ->
                    hookDeoptimized(method).setExceptionMode(ExceptionMode.PROTECTIVE)
                        .setId("status-bar:battery-percent-mode-$index")
                        .intercept { chain ->
                            val target = chain.thisObject
                            val desiredStyle = batteryPercentMode(
                                (readInheritedField(target, "mLayoutFromTag") as? Number)?.toInt(),
                                preferences,
                            ).takeIf { it != 0 }?.let(::batteryStyleForMode)
                            if (desiredStyle == null) chain.proceed()
                            else {
                                val originalStyle = chain.getArg(0) as Int
                                try {
                                    chain.proceed(arrayOf(desiredStyle))
                                } finally {
                                    // Internal theme/island callbacks must keep the real system style
                                    // so returning either scope to default can restore it.
                                    realStyleField.setInt(target, originalStyle)
                                }
                            }
                        }
                }
            batteryStyleMethod = styleMethods.firstOrNull()
                ?: error("MiuiBatteryMeterView.onBatteryStyleChanged(int) was not found")
            viewClass.declaredMethods.filter {
                it.name == "setLayoutFromTag" &&
                    it.parameterTypes.contentEquals(arrayOf(Int::class.javaPrimitiveType))
            }.forEachIndexed { index, method ->
                hookDeoptimized(method).setExceptionMode(ExceptionMode.PROTECTIVE)
                    .setId("status-bar:battery-layout-tag-$index")
                    .intercept { chain ->
                        val result = chain.proceed()
                        val target = chain.thisObject
                        (target as? View)?.let { view ->
                            batteryStyleViews[view] = true
                            trackIconSize(view, preferences)
                        }
                        replayBatteryStyle(target)
                        result
                    }
            }
            viewClass.declaredMethods.filter {
                it.name == "onAttachedToWindow" && it.parameterCount == 0
            }.forEachIndexed { index, method ->
                hookDeoptimized(method).setExceptionMode(ExceptionMode.PROTECTIVE)
                    .setId("status-bar:battery-percent-attach-$index")
                    .intercept { chain ->
                        val result = chain.proceed()
                        replayBatteryStyle(chain.thisObject)
                        result
                    }
            }
        }.onFailure { btm.m.os4.systemuihook.HookModuleLogger.log(module, Log.WARN, logTag, "Could not install battery percentage hook", it) }
    }

    private fun batteryPercentMode(tag: Int?, preferences: SharedPreferences): Int = when (tag) {
        // Tag 5 is the status-bar proxy shown during control-center transitions.
        // It must match tag 0 before handing back to the real status bar.
        0, 5 -> preferences.getInt(KEY_STATUS_BAR_BATTERY_PERCENT_MODE, 0)
        6 -> preferences.getInt(KEY_CONTROL_CENTER_BATTERY_PERCENT_MODE, 0)
        else -> 0
    }.coerceIn(0, 3)

    private fun batteryStyleForMode(mode: Int): Int = when (mode) {
        1 -> 1
        2 -> 3
        else -> 0
    }

    private data class ImportedIcon(val bytes: ByteArray, val density: Int)

    fun installImportedIconHooks(preferences: SharedPreferences) {
        if (!ModuleSafetyRuntime.allows(SafetySection.STATUS_BAR)) return
        importedIconEnabledCached = preferences.getBoolean(KEY_STATUS_BAR_ICON_IMPORT_ENABLED, false)
        if (importedIconPreferenceListener == null) {
            val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
                if (key == null || key == KEY_STATUS_BAR_ICON_IMPORT_ENABLED) {
                    val enabled = preferences.getBoolean(KEY_STATUS_BAR_ICON_IMPORT_ENABLED, false)
                    importedIconEnabledCached = enabled
                    if (enabled && !importedIconHooksInstalled) {
                        installImportedIconGlobalHooks(preferences)
                    }
                }
            }
            preferences.registerOnSharedPreferenceChangeListener(listener)
            importedIconPreferenceListener = listener
        }
        if (importedIconEnabledCached && !importedIconHooksInstalled) {
            installImportedIconGlobalHooks(preferences)
        }
    }

    private fun installImportedIconGlobalHooks(preferences: SharedPreferences) {
        synchronized(importedIconLock) {
            if (importedIconHooksInstalled) return
            importedIconHooksInstalled = true
        }
        runCatching {
            listOf(
                Resources::class.java.getMethod("getDrawable", Int::class.javaPrimitiveType),
                Resources::class.java.getMethod("getDrawable", Int::class.javaPrimitiveType, Resources.Theme::class.java),
                Resources::class.java.getMethod("getDrawableForDensity", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType),
                Resources::class.java.getMethod("getDrawableForDensity", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType, Resources.Theme::class.java),
            ).forEachIndexed { index, method ->
                module.hook(method).setExceptionMode(ExceptionMode.PROTECTIVE)
                    .setId("status-bar:imported-drawable-$index")
                    .intercept { chain ->
                        if (!importedIconEnabledCached) return@intercept chain.proceed()
                        val resources = chain.thisObject as? Resources ?: return@intercept chain.proceed()
                        val id = chain.getArg(0) as? Int ?: return@intercept chain.proceed()
                        val icon = findImportedIcon(resources, id, preferences) ?: return@intercept chain.proceed()
                        val options = BitmapFactory.Options().apply { inDensity = icon.density; inTargetDensity = resources.displayMetrics.densityDpi }
                        val bitmap = BitmapFactory.decodeByteArray(icon.bytes, 0, icon.bytes.size, options)
                            ?: return@intercept chain.proceed()
                        BitmapDrawable(resources, bitmap)
                    }
            }
            Resources::class.java.declaredMethods.filter {
                it.name == "openRawResource" && it.parameterTypes.isNotEmpty() && it.parameterTypes[0] == Int::class.javaPrimitiveType
            }.forEachIndexed { index, method ->
                module.hook(method).setExceptionMode(ExceptionMode.PROTECTIVE)
                    .setId("status-bar:imported-raw-$index")
                    .intercept { chain ->
                        if (!importedIconEnabledCached) return@intercept chain.proceed()
                        val resources = chain.thisObject as? Resources ?: return@intercept chain.proceed()
                        val id = chain.getArg(0) as? Int ?: return@intercept chain.proceed()
                        val icon = findImportedIcon(resources, id, preferences) ?: return@intercept chain.proceed()
                        (chain.args.getOrNull(1) as? TypedValue)?.density = icon.density
                        ByteArrayInputStream(icon.bytes)
                    }
            }
            module.hook(ImageView::class.java.getMethod("setImageResource", Int::class.javaPrimitiveType))
                .setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("status-bar:imported-image-resource")
                .intercept { chain ->
                    val result = chain.proceed()
                    if (!importedIconEnabledCached) return@intercept result
                    val view = chain.thisObject as? ImageView ?: return@intercept result
                    val id = chain.getArg(0) as? Int ?: return@intercept result
                    val resources = view.resources
                    val icon = findImportedIcon(resources, id, preferences) ?: return@intercept result
                    val options = BitmapFactory.Options().apply {
                        inDensity = icon.density
                        inTargetDensity = resources.displayMetrics.densityDpi
                    }
                    BitmapFactory.decodeByteArray(icon.bytes, 0, icon.bytes.size, options)?.let { bitmap ->
                        view.setImageDrawable(BitmapDrawable(resources, bitmap))
                    }
                    result
                }
        }.onFailure {
            synchronized(importedIconLock) { importedIconHooksInstalled = false }
            btm.m.os4.systemuihook.HookModuleLogger.log(module, Log.WARN, logTag, "Could not install imported status icon hooks", it)
        }
    }

    private fun findImportedIcon(resources: Resources, id: Int, preferences: SharedPreferences): ImportedIcon? {
        if (!importedIconEnabledCached) return null
        val packageName = runCatching { resources.getResourcePackageName(id) }.getOrNull() ?: return null
        if (packageName != systemUiPackageName && packageName != "miui.systemui.plugin") return null
        val type = runCatching { resources.getResourceTypeName(id) }.getOrNull() ?: return null
        val name = runCatching { resources.getResourceEntryName(id) }.getOrNull() ?: return null
        if (type !in setOf("drawable", "mipmap", "raw")) return null
        val scope = preferences.getInt(KEY_SYSTEM_UI_RESOURCE_IMPORT_SCOPE, SYSTEM_UI_RESOURCE_SCOPE_ALL)
        val requiredScope = if (name.startsWith("ic_qs_") || name.startsWith("ic_cc_qs_")) {
            SYSTEM_UI_RESOURCE_SCOPE_CONTROL_CENTER
        } else {
            SYSTEM_UI_RESOURCE_SCOPE_STATUS_BAR
        }
        if (scope and requiredScope == 0) return null
        val revision = preferences.getLong(KEY_STATUS_BAR_ICON_IMPORT_REVISION, 0L)
        val icons = synchronized(importedIconLock) {
            if (revision != importedIconRevision) {
                val loaded = loadImportedIcons() ?: return null
                importedIcons = loaded
                importedIconRevision = revision
            }
            importedIcons
        }
        val night = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        val prefix = "$packageName/${if (night) "night" else "day"}/"
        val candidates = icons.filterKeys { key ->
            key.startsWith(prefix) && key.substringAfter(prefix).substringBefore('/').substringBefore('-') == type &&
                key.substringAfterLast('/').substringBeforeLast('.') == name
        }
        val selected = candidates.entries.maxByOrNull { densityFromPath(it.key) }
            ?: if (night) icons.entries.filter { (key, _) ->
                key.startsWith("$packageName/day/") && key.substringAfterLast('/').substringBeforeLast('.') == name &&
                    key.substringAfter("$packageName/day/").substringBefore('/').substringBefore('-') == type
            }.maxByOrNull { densityFromPath(it.key) } else null
        return selected?.let { ImportedIcon(it.value, densityFromPath(it.key)) }
    }

    private fun loadImportedIcons(): Map<String, ByteArray>? {
        val context = applicationContext() ?: runCatching {
            Class.forName("android.app.ActivityThread")
                .getDeclaredMethod("currentApplication")
                .apply { isAccessible = true }
                .invoke(null) as? Context
        }.getOrNull() ?: return null
        return runCatching {
            val uri = Uri.parse("content://$STATUS_BAR_ICON_AUTHORITY/icons")
            context.contentResolver.openInputStream(uri)?.use { stream ->
                buildMap {
                    ZipInputStream(stream).use { zip ->
                        var entry = zip.nextEntry
                        while (entry != null) {
                            if (!entry.isDirectory) put(entry.name, zip.readBytes())
                            entry = zip.nextEntry
                        }
                    }
                }
            }
        }.getOrElse { error ->
            btm.m.os4.systemuihook.HookModuleLogger.log(module, Log.WARN, logTag, "Could not read imported status icon archive", error)
            null
        }
    }

    private fun densityFromPath(path: String): Int = when {
        "xxxhdpi" in path -> 640
        "xxhdpi" in path -> 480
        "xhdpi" in path -> 320
        "hdpi" in path -> 240
        "mdpi" in path -> 160
        "ldpi" in path -> 120
        else -> 480
    }
    fun installStackedMobileSignalHooks(classLoader: ClassLoader, preferences: SharedPreferences) {
        if (!ModuleSafetyRuntime.allows(SafetySection.STATUS_BAR)) return
        if (!stackedMobileSignalHookInstalled) {
            installStackedMobileSignalHook(classLoader, preferences)
            stackedMobileSignalHookInstalled = true
        }
    }

    fun installIconsLeftHooks(classLoader: ClassLoader, preferences: SharedPreferences) {
        if (!ModuleSafetyRuntime.allows(SafetySection.STATUS_BAR)) return
        if (!statusBarIconsLeftHookInstalled) {
            installStatusBarIconsLeftHook(classLoader, preferences)
            statusBarIconsLeftHookInstalled = true
        }
    }

    private fun isBatteryPercentageView(view: TextView?, resourceName: String?): Boolean {
        return resourceName == "battery_text_digit_view" || resourceName == "battery_text_view"
    }

    fun installBatteryThemeAndTextHooks(
        classLoader: ClassLoader,
        preferences: SharedPreferences,
    ) {
        if (!ModuleSafetyRuntime.allows(SafetySection.STATUS_BAR)) return
        val keepTheme = { preferences.getBoolean(keepThemeKey, false) }
        runCatching {
            val batteryViewClass = classLoader.loadClass(BATTERY_METER_VIEW_CLASS)
            // Vendor builds have changed the callback signature (and sometimes moved it to
            // a nested icon class). Match by name so one missing overload cannot disable the
            // remaining status-bar guards.
            batteryViewClass.declaredMethods
                .filter { it.name == "onMiuiThemeChanged" || it.name == "updateResources" }
                .forEachIndexed { index, method ->
                    hookDeoptimized(method)
                        .setExceptionMode(ExceptionMode.PROTECTIVE)
                        .setId("status-bar:battery-theme-$index")
                        .intercept { chain ->
                            // A theme refresh rebuilds the battery drawable from the
                            // currently selected theme.  After a SystemUI restart there
                            // is no in-process drawable history to restore, so skip only
                            // this destructive refresh when the keep-theme option is on.
                            if (shouldSkipBatteryThemeRefresh(chain.thisObject, method.name, keepTheme())) {
                                return@intercept null
                            }
                            val snapshot = captureBatteryDrawables(chain.thisObject)
                            val result = chain.proceed()
                            if (keepTheme()) restoreBatteryDrawables(snapshot)
                            result
                        }
                }

            val refreshMethods = batteryViewClass.declaredMethods.filter {
                it.name == "updateChargeAndText" || it.name == "updateAll" ||
                    it.name == "updateAll\u00241" || it.name == "onBatteryStyleChanged"
            }
            refreshMethods.forEachIndexed { index, method ->
                hookDeoptimized(method)
                    .setExceptionMode(ExceptionMode.PROTECTIVE)
                    .setId("status-bar:battery-text-refresh-$index")
                    .intercept { chain ->
                        val snapshot = captureBatteryDrawables(chain.thisObject)
                        val result = chain.proceed()
                        if (keepTheme()) restoreBatteryDrawables(snapshot)
                        if (preferences.getBoolean(hideClockTextKey, false)) {
                            hideBatteryText(chain.thisObject, chain.thisObject as? ViewGroup)
                        }
                        result
                    }
            }
            btm.m.os4.systemuihook.HookModuleLogger.log(module, Log.INFO, logTag, "Installed battery theme/text hooks (${refreshMethods.size} refresh methods)")
        }.onFailure { error ->
            btm.m.os4.systemuihook.HookModuleLogger.log(module, Log.WARN, logTag, "Could not install battery view theme/text hooks", error)
        }

        listOf(BATTERY_ICON_CLASS, BATTERY_INDICATOR_CLASS, BATTERY_HOLLOW_ICON_CLASS).forEach { className ->
            runCatching {
                val iconClass = classLoader.loadClass(className)
                iconClass.declaredMethods
                    .filter { it.name == "onMiuiThemeChanged" || it.name == "updateResources" }
                    .forEachIndexed { index, method ->
                        hookDeoptimized(method)
                            .setExceptionMode(ExceptionMode.PROTECTIVE)
                            .setId("status-bar:battery-icon-theme-${className.substringAfterLast('.')}-${index}")
                            .intercept { chain ->
                                if (shouldSkipBatteryThemeRefresh(chain.thisObject, method.name, keepTheme())) {
                                    return@intercept null
                                }
                                val snapshot = captureBatteryDrawables(chain.thisObject)
                                val result = chain.proceed()
                                if (keepTheme()) restoreBatteryDrawables(snapshot)
                                result
                            }
                    }
            }.onFailure { error ->
                btm.m.os4.systemuihook.HookModuleLogger.log(module, Log.DEBUG, logTag, "Optional battery theme hook unavailable: $className", error)
            }
        }
        installStatusBarIconThemeGuards(classLoader, preferences, keepTheme)
    }

    private fun hideBatteryText(owner: Any?, root: ViewGroup?) {
        val views = Collections.newSetFromMap(IdentityHashMap<View, Boolean>())
        listOf("mBatteryTextDigitView")
            .forEach { fieldName ->
                runCatching {
                    var type: Class<*>? = owner?.javaClass
                    while (type != null) {
                        val field = runCatching {
                            type!!.getDeclaredField(fieldName).apply { isAccessible = true }
                        }.getOrNull()
                        if (field != null) {
                            (field.get(owner) as? View)?.let { views += it }
                            break
                        }
                        type = type!!.superclass
                    }
                }
            }
        root?.findViewsByResourceNames(
            "battery_text_digit_view",
        )?.let { views.addAll(it) }
        views.forEach { view ->
            if (view is TextView) view.text = ""
            view.visibility = View.GONE
        }
    }

    private fun shouldSkipBatteryThemeRefresh(owner: Any?, methodName: String, keepTheme: Boolean): Boolean {
        if (!keepTheme) return false
        // Theme callbacks always rebuild the drawable from the default-theme resources.
        if (methodName.startsWith("onMiuiThemeChanged")) return true
        // Resource refresh is needed once during inflation.  Subsequent calls are the
        // reset path observed after a SystemUI restart, so keep the first themed drawable.
        if (owner == null) return false
        synchronized(batteryResourceRefreshSeen) {
            if (batteryResourceRefreshSeen.containsKey(owner)) return true
            batteryResourceRefreshSeen[owner] = true
        }
        return false
    }

    fun installBatteryInternalTextHooks(
        classLoader: ClassLoader,
        preferences: SharedPreferences,
    ) {
        if (!ModuleSafetyRuntime.allows(SafetySection.STATUS_BAR)) return
        batteryHideClockTextCached = preferences.getBoolean(hideClockTextKey, false)
        if (batteryHideClockTextListener == null) {
            val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
                if (key == null || key == hideClockTextKey) {
                    batteryHideClockTextCached = preferences.getBoolean(hideClockTextKey, false)
                }
            }
            preferences.registerOnSharedPreferenceChangeListener(listener)
            batteryHideClockTextListener = listener
        }
        val hideText = { batteryHideClockTextCached }

        // The internal percentage is a TextView on the normal battery layout.  Hook only the
        // single canonical setText(CharSequence, BufferType) funnel (without deoptimizing
        // TextView) and resolve battery_text_digit_view once per Resources so startup never
        // triggers NotFoundException stack-trace storms on NO_ID TextViews.
        runCatching {
            val batteryDigitIdCache = WeakHashMap<Resources, Int>()
            val setTextMethod = TextView::class.java.getMethod(
                "setText",
                CharSequence::class.java,
                TextView.BufferType::class.java,
            )
            module.hook(setTextMethod)
                .setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("status-bar:battery-internal-text")
                .intercept { chain ->
                    val result = chain.proceed()
                    if (!batteryHideClockTextCached) return@intercept result
                    val view = chain.thisObject as? TextView ?: return@intercept result
                    val id = view.id
                    if (id == View.NO_ID || id == 0) return@intercept result
                    val resources = view.resources ?: return@intercept result
                    val targetId = synchronized(batteryDigitIdCache) {
                        batteryDigitIdCache.getOrPut(resources) {
                            runCatching {
                                resources.getIdentifier("battery_text_digit_view", "id", systemUiPackageName)
                            }.getOrDefault(0)
                        }
                    }
                    if (targetId != 0 && id == targetId && view.visibility != View.GONE) {
                        view.visibility = View.GONE
                    }
                    result
                }
        }.onFailure { error ->
            btm.m.os4.systemuihook.HookModuleLogger.log(module, Log.DEBUG, logTag, "Could not install battery TextView guard", error)
        }

        // Hollow battery themes draw the number directly on a Canvas instead of using the
        // TextView above.  Temporarily make only their text paints transparent while the
        // widget draws, then restore the paints immediately for future theme updates.
        runCatching {
            val hollowClass = classLoader.loadClass(
                "com.android.systemui.statusbar.views.MiuiHollowBatteryMeterIconView",
            )
            hollowClass.declaredMethods
                .filter { it.name == "onDraw" && it.parameterTypes.size == 1 &&
                    it.parameterTypes[0] == Canvas::class.java }
                .forEachIndexed { index, method ->
                    hookDeoptimized(method)
                        .setExceptionMode(ExceptionMode.PROTECTIVE)
                        .setId("status-bar:battery-hollow-text-$index")
                        .intercept { chain ->
                            if (!hideText()) return@intercept chain.proceed()
                            val paints = listOf("textPaint", "hollowTextPaint").mapNotNull { name ->
                                runCatching {
                                    var type: Class<*>? = chain.thisObject?.javaClass
                                    while (type != null) {
                                        val field = runCatching {
                                            type!!.getDeclaredField(name).apply { isAccessible = true }
                                        }.getOrNull()
                                        if (field != null) return@runCatching field.get(chain.thisObject) as? Paint
                                        type = type!!.superclass
                                    }
                                    null
                                }.getOrNull()
                            }.distinct()
                            val alpha = paints.map { it.alpha }
                            paints.forEach { it.alpha = 0 }
                            try {
                                chain.proceed()
                            } finally {
                                paints.forEachIndexed { paintIndex, paint -> paint.alpha = alpha[paintIndex] }
                            }
                        }
                }
        }.onFailure { error ->
            btm.m.os4.systemuihook.HookModuleLogger.log(module, Log.DEBUG, logTag, "Optional hollow battery text hook unavailable", error)
        }
    }

    private fun captureBatteryDrawables(owner: Any?): List<Pair<ImageView, Drawable>> {
        val result = ArrayList<Pair<ImageView, Drawable>>()
        // SystemUI selects the charging drawables from the current charge state.
        val fieldNames = setOf("mBatteryIconView")
        var type: Class<*>? = owner?.javaClass
        while (type != null) {
            type.declaredFields.filter { it.name in fieldNames }.forEach { field ->
                runCatching {
                    field.isAccessible = true
                    val view = field.get(owner) as? ImageView
                    val drawable = view?.drawable?.constantState?.newDrawable(view.resources)
                        ?: view?.let { batteryDrawableHistory[it]?.constantState?.newDrawable(it.resources) }
                    if (view != null && drawable != null) result += view to drawable
                }
            }
            type = type.superclass
        }
        (owner as? ImageView)?.let { view ->
            (view.drawable?.constantState?.newDrawable(view.resources)
                ?: batteryDrawableHistory[view]?.constantState?.newDrawable(view.resources))
                ?.let { result += view to it }
        }
        return result
    }

    private fun restoreBatteryDrawables(snapshot: List<Pair<ImageView, Drawable>>) {
        snapshot.forEach { (view, drawable) ->
            runCatching {
                val restored = drawable.constantState?.newDrawable(view.resources) ?: drawable
                batteryDrawableHistory[view] = restored.constantState?.newDrawable(view.resources) ?: restored
                restoringBatteryDrawable.set(true)
                try {
                    view.setImageDrawable(restored)
                } finally {
                    restoringBatteryDrawable.remove()
                }
            }
        }
    }

    fun installBatteryDrawableHistoryHook(preferences: SharedPreferences) {
        if (!ModuleSafetyRuntime.allows(SafetySection.STATUS_BAR)) return
        keepThemeCached = preferences.getBoolean(keepThemeKey, false)
        if (keepThemePreferenceListener == null) {
            val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
                if (key == null || key == keepThemeKey) {
                    keepThemeCached = preferences.getBoolean(keepThemeKey, false)
                }
            }
            preferences.registerOnSharedPreferenceChangeListener(listener)
            keepThemePreferenceListener = listener
        }
        runCatching {
            module.hook(ImageView::class.java.getMethod("setImageDrawable", Drawable::class.java))
                .setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("status-bar:battery-drawable-history")
                .intercept { chain ->
                    if (keepThemeCached) {
                        val view = chain.thisObject as? ImageView
                        val old = view?.drawable
                        if (old != null && restoringBatteryDrawable.get() != true) {
                            batteryDrawableHistory[view] = old.constantState?.newDrawable(view.resources) ?: old
                        }
                    }
                    chain.proceed()
                }
        }.onFailure { error ->
            btm.m.os4.systemuihook.HookModuleLogger.log(module, Log.DEBUG, logTag, "Could not install battery drawable history hook", error)
        }
    }

    private fun installStatusBarIconThemeGuards(
        classLoader: ClassLoader,
        preferences: SharedPreferences,
        keepTheme: () -> Boolean,
    ) {
        val classNames = listOf(
            MODERN_STATUS_BAR_VIEW_CLASS,
            WIFI_VIEW_BINDER_CLASS,
            MOBILE_ICON_BINDER_CLASS,
        )
        classNames.forEach { className ->
            runCatching {
                val root = classLoader.loadClass(className)
                val candidates = buildList {
                    add(root)
                    addAll(root.declaredClasses)
                }
                candidates.forEach { candidate ->
                    candidate.declaredMethods
                        .filter { it.name.startsWith("onMiuiThemeChanged") }
                        .forEach { method ->
                            hookDeoptimized(method)
                                .setExceptionMode(ExceptionMode.PROTECTIVE)
                                .setId("status-bar:icon-theme-${candidate.name}")
                                .intercept { chain ->
                                    if (!keepTheme()) return@intercept chain.proceed()
                                    // These callbacks are the point where the vendor
                                    // pipeline replaces themed signal/Wi-Fi drawables with
                                    // its default set.  Skipping the callback keeps the
                                    // drawable selected during initial inflation, including
                                    // the lockscreen status-bar instance.
                                    null
                                }
                        }
                }
                btm.m.os4.systemuihook.HookModuleLogger.log(module, Log.INFO, logTag, "Installed status-bar icon theme guard: $className")
            }.onFailure { error ->
                btm.m.os4.systemuihook.HookModuleLogger.log(module, Log.DEBUG, logTag, "Optional status-bar icon theme guard unavailable: $className", error)
            }
        }
    }

    private fun captureImageViewDrawables(owner: Any?): List<Pair<ImageView, Drawable>> {
        val result = ArrayList<Pair<ImageView, Drawable>>()
        var type: Class<*>? = owner?.javaClass
        while (type != null) {
            type.declaredFields.forEach { field ->
                runCatching {
                    field.isAccessible = true
                    val view = field.get(owner) as? ImageView ?: return@runCatching
                    val drawable = view.drawable?.constantState?.newDrawable(view.resources)
                        ?: batteryDrawableHistory[view]?.constantState?.newDrawable(view.resources)
                    if (drawable != null) result += view to drawable
                }
            }
            type = type.superclass
        }
        (owner as? ImageView)?.let { view ->
            (view.drawable?.constantState?.newDrawable(view.resources)
                ?: batteryDrawableHistory[view]?.constantState?.newDrawable(view.resources))
                ?.let { result += view to it }
        }
        return result.distinctBy { it.first }
    }

    private fun restoreImageViewDrawables(snapshot: List<Pair<ImageView, Drawable>>) {
        snapshot.forEach { (view, drawable) ->
            runCatching {
                restoringBatteryDrawable.set(true)
                try {
                    view.setImageDrawable(drawable.constantState?.newDrawable(view.resources) ?: drawable)
                } finally {
                    restoringBatteryDrawable.remove()
                }
            }
        }
    }

    private fun ViewGroup.findViewsByResourceNames(vararg names: String): List<TextView> {
        val result = ArrayList<TextView>()
        fun visit(view: View) {
            if (view is TextView) {
                val name = runCatching { view.resources.getResourceEntryName(view.id) }.getOrNull()
                if (name in names) result += view
            }
            if (view is ViewGroup) {
                for (index in 0 until view.childCount) visit(view.getChildAt(index))
            }
        }
        visit(this)
        return result
    }

    private class LeftStatusIconsLinearLayout(
        context: Context,
        private val startGapPx: Int,
        initialLayout: StatusBarLeftIconLayoutSettings,
        private val activeSlotsProvider: () -> Set<String>,
    ) : LinearLayout(context) {
        private class IslandIconFade(val originalAlpha: Float) {
            var hidden = false
            var animator: ValueAnimator? = null
        }

        var updatePresentation: (() -> Unit)? = null
        private var presentationObserver: ViewTreeObserver? = null
        private val presentationListener = ViewTreeObserver.OnPreDrawListener {
            updatePresentation?.invoke()
            true
        }
        private val islandIconFades = HashMap<View, IslandIconFade>()
        private val islandFadeOutCurve = PathInterpolator(0.2f, 0f, 0.4f, 1f)
        private val islandFadeInCurve = PathInterpolator(0f, 0f, 0.2f, 1f)
        private val iconLocation = IntArray(2)
        private val islandPaddingId = resources.getIdentifier("status_bar_island_padding", "dimen", "com.android.systemui")
        val iconTints = WeakHashMap<View, Int>()
        private var clockTint: ColorStateList? = null

        var iconLayout = initialLayout
            set(value) {
                if (field == value) return
                field = value
                requestLayout()
            }
        private var scaleApplied = false
        private val useCustomHorizontalLayout
            get() = iconLayout.clockGapPercent != 0 ||
                iconLayout.iconScalePercent != 0 || iconLayout.iconSpacingPercent != 0
        private val iconScale get() = 1f + iconLayout.iconScalePercent / 100f

        init {
            tag = LEFT_STATUS_BAR_GROUP_TAG
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            clipChildren = false
            clipToPadding = false
            visibility = INVISIBLE
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
        }

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            presentationObserver = viewTreeObserver.also { it.addOnPreDrawListener(presentationListener) }
        }

        override fun onDetachedFromWindow() {
            presentationObserver?.takeIf { it.isAlive }?.removeOnPreDrawListener(presentationListener)
            presentationObserver = null
            islandIconFades.keys.toList().forEach(::resetIslandIconFade)
            super.onDetachedFromWindow()
        }

        override fun onViewRemoved(child: View) {
            super.onViewRemoved(child)
            resetIslandIconFade(child)
            iconTints.remove(child)
        }

        fun tintForColor(color: Int): ColorStateList {
            val previous = clockTint
            return if (previous?.defaultColor == color) previous else ColorStateList.valueOf(color).also { clockTint = it }
        }

        fun updateIslandOcclusion(island: Rect?) {
            val padding = if (islandPaddingId != 0) resources.getDimensionPixelSize(islandPaddingId) else 0
            val density = resources.displayMetrics.density
            val approachPadding = padding + 4f * density
            for (index in 0 until childCount) {
                val child = getChildAt(index)
                if (child.visibility != VISIBLE || child.width <= 0 || iconScale == 0f) {
                    resetIslandIconFade(child)
                    continue
                }
                val fade = islandIconFades[child]
                val shouldHide = if (island != null && !island.isEmpty) {
                    // Leave extra room for the fade and avoid reversing on small edge movements.
                    val edgePadding = approachPadding + if (fade?.hidden == true) 2f * density else 0f
                    child.getLocationInWindow(iconLocation)
                    val x = iconLocation[0]
                    val y = iconLocation[1]
                    x < island.right + edgePadding && x + child.width * child.scaleX > island.left - edgePadding &&
                        y < island.bottom && y + child.height * child.scaleY > island.top
                } else {
                    false
                }
                if (shouldHide != (fade?.hidden == true)) animateIslandIcon(child, shouldHide)
            }
        }

        private fun animateIslandIcon(child: View, hide: Boolean) {
            val fade = islandIconFades.getOrPut(child) { IslandIconFade(child.transitionAlpha) }
            val previous = fade.animator
            fade.animator = null
            previous?.cancel()
            fade.hidden = hide

            val target = if (hide) 0f else fade.originalAlpha
            val animator = ValueAnimator.ofFloat(child.transitionAlpha, target).apply {
                duration = if (hide) 110L else 170L
                interpolator = if (hide) islandFadeOutCurve else islandFadeInCurve
                addUpdateListener { child.transitionAlpha = it.animatedValue as Float }
                addListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) {
                        if (fade.animator !== animation) return
                        fade.animator = null
                        if (!fade.hidden) islandIconFades.remove(child)
                    }
                })
            }
            fade.animator = animator
            animator.start()
        }

        private fun resetIslandIconFade(child: View) {
            val fade = islandIconFades.remove(child) ?: return
            val animator = fade.animator
            fade.animator = null
            animator?.cancel()
            child.transitionAlpha = fade.originalAlpha
        }

        private fun resolveChildSlot(child: View): String? = runCatching {
            child.javaClass.getMethod("getSlot").invoke(child) as? String
        }.getOrNull()

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val activeSlots = activeSlotsProvider()
            var hasVisibleChild = false
            for (index in 0 until childCount) {
                val child = getChildAt(index)
                val slot = resolveChildSlot(child)
                if (slot != null && slot !in activeSlots) {
                    // HyperOS 4 ModernStatusBarView (wifi/mobile/bindable) makes setBlocked() a no-op,
                    // so explicitly collapse unselected slots to GONE while preserving child indices.
                    if (child.visibility != View.GONE) {
                        child.visibility = View.GONE
                    }
                } else if (child.visibility != View.GONE) {
                    hasVisibleChild = true
                }
            }
            val targetStartPad = if (hasVisibleChild && !useCustomHorizontalLayout) startGapPx else 0
            if (paddingStart != targetStartPad) {
                setPaddingRelative(targetStartPad, 0, 0, 0)
            }
            if (!useCustomHorizontalLayout) {
                super.onMeasure(widthMeasureSpec, heightMeasureSpec)
                return
            }

            var desiredHeight = suggestedMinimumHeight
            var childState = 0
            for (index in 0 until childCount) {
                val child = getChildAt(index)
                if (child.visibility == View.GONE) continue
                measureChildWithMargins(child, widthMeasureSpec, 0, heightMeasureSpec, 0)
                val lp = child.layoutParams as LayoutParams
                desiredHeight = maxOf(desiredHeight, child.measuredHeight + lp.topMargin + lp.bottomMargin)
                childState = combineMeasuredStates(childState, child.measuredState)
            }
            setMeasuredDimension(
                resolveSizeAndState(maxOf(suggestedMinimumWidth, arrangeIcons()), widthMeasureSpec, childState),
                resolveSizeAndState(desiredHeight, heightMeasureSpec, childState shl MEASURED_HEIGHT_STATE_SHIFT),
            )
        }

        override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
            val rowHeight = bottom - top
            translationY = -rowHeight * iconLayout.verticalOffsetPercent / 200f
            if (useCustomHorizontalLayout) {
                arrangeIcons(rowHeight)
            } else {
                super.onLayout(changed, left, top, right, bottom)
            }
            val scale = iconScale
            if (scale != 1f || scaleApplied) {
                for (index in 0 until childCount) {
                    val child = getChildAt(index)
                    child.scaleX = scale
                    child.scaleY = scale
                    if (scale == 1f) {
                        child.resetPivot()
                    } else {
                        child.pivotX = 0f
                        child.pivotY = child.height / 2f
                    }
                }
                scaleApplied = scale != 1f
            }
        }

        private fun arrangeIcons(rowHeight: Int? = null): Int {
            val scale = iconScale
            val clockGapFactor = 1f + iconLayout.clockGapPercent / 100f
            val iconSpacingFactor = 1f + iconLayout.iconSpacingPercent / 100f
            var x = 0
            var previousEndMargin: Int? = null
            for (index in 0 until childCount) {
                val child = getChildAt(index)
                if (child.visibility == View.GONE) continue
                val lp = child.layoutParams as LayoutParams
                val previousMargin = previousEndMargin
                val gap = if (previousMargin == null) {
                    (startGapPx + lp.leftMargin) * clockGapFactor
                } else {
                    (previousMargin + lp.leftMargin) * iconSpacingFactor
                }
                if (scale > 0f) x += gap.roundToInt()
                if (rowHeight != null) {
                    val childTop = (rowHeight - child.measuredHeight) / 2 + lp.topMargin - lp.bottomMargin
                    child.layout(x, childTop, x + child.measuredWidth, childTop + child.measuredHeight)
                }
                x += (child.measuredWidth * scale).roundToInt()
                previousEndMargin = lp.rightMargin
            }
            return if (scale > 0f) x + (previousEndMargin ?: 0) else 0
        }

        override fun drawChild(canvas: Canvas, child: View, drawingTime: Long): Boolean {
            val slot = resolveChildSlot(child)
            if (iconScale == 0f || (slot != null && slot !in activeSlotsProvider())) {
                return false
            }
            return super.drawChild(canvas, child, drawingTime)
        }
    }

    private class RightStatusIconRouting(
        view: View,
        var blockList: List<String>,
        var ignoredSlots: List<String>,
    ) {
        val host = WeakReference(view)
        var movedSlots: Set<String> = emptySet()
    }

    /**
     * Moves user-selected HyperOS 4 status bar icon slots to a dedicated left-side `DarkIconManager`
     * container positioned immediately after the status bar clock, inspired by Customiuizer's
     * dual-manager block-list split while keeping `MiuiIconManagerUtils.RIGHT_BLOCK_LIST` immutable
     * so Lockscreen (`MiuiKeyguardStatusBarView`) and live toggling remain completely intact.
     */
    private fun installStatusBarIconsLeftHook(
        classLoader: ClassLoader,
        preferences: SharedPreferences,
    ) {
        runCatching {
            val utils = classLoader.loadClass("com.android.systemui.statusbar.phone.MiuiIconManagerUtils")
            val rawRight = utils.getDeclaredField("RIGHT_BLOCK_LIST").apply { isAccessible = true }.get(null) as? List<*>
                ?: error("RIGHT_BLOCK_LIST unavailable")
            val stockRightBlockList = rawRight.mapNotNull { it as? String }.distinct()
            val miniRightBlockList = runCatching {
                (utils.getDeclaredField("MINI_RIGHT_BLOCK_LIST").apply { isAccessible = true }.get(null) as? List<*>)
                    ?.mapNotNull { it as? String }
                    .orEmpty()
            }.getOrDefault(emptyList())

            // Capture the 8-argument DarkIconManager constructor arguments from SystemUI so our
            // left-side DarkIconManager inherits the real Wifi/Mobile/Kairos/DarkIconDispatcher deps.
            val darkManagerClass = classLoader.loadClass("com.android.systemui.statusbar.phone.ui.DarkIconManager")
            darkManagerClass.declaredConstructors.filter { constructor ->
                constructor.parameterCount == 8 && ViewGroup::class.java.isAssignableFrom(constructor.parameterTypes.firstOrNull())
            }.forEach { constructor ->
                hookDeoptimized(constructor).setExceptionMode(ExceptionMode.PROTECTIVE)
                    .setId("status-bar:icons-left-dark-manager-args")
                    .intercept { chain ->
                        val result = chain.proceed()
                        val targetGroup = chain.getArg(0) as? View
                        if (targetGroup?.tag != LEFT_STATUS_BAR_GROUP_TAG) {
                            statusBarDarkIconManagerConstructor = constructor
                            statusBarDarkIconManagerArgs = chain.args.toMutableList().toTypedArray()
                        }
                        result
                    }
            }

            runCatching {
                val rootFactory = classLoader.loadClass("com.android.systemui.statusbar.pipeline.shared.ui.composable.StatusBarRootFactory")
                val factoryClass = rootFactory.getDeclaredField("darkIconManagerFactory").type
                val create = factoryClass.methods.single {
                    it.name == "create" && it.parameterCount == 3 && it.returnType == darkManagerClass
                }
                hookDeoptimized(create).setExceptionMode(ExceptionMode.PROTECTIVE)
                    .setId("status-bar:icons-left-factory")
                    .intercept { chain ->
                        val result = chain.proceed()
                        val container = chain.getArg(0) as? View
                        val factory = chain.thisObject
                        if (result != null && factory != null && container?.tag != LEFT_STATUS_BAR_GROUP_TAG &&
                            (chain.getArg(1) as? Enum<*>)?.name == "HOME"
                        ) {
                            statusBarDarkIconManagerFactories[result] = factory
                        }
                        result
                    }
            }

            // Guard right-side and left-side IconManager block lists and dynamic slot additions.
            val iconManagerClass = classLoader.loadClass("com.android.systemui.statusbar.phone.ui.IconManager")
            iconManagerClass.declaredMethods.firstOrNull {
                it.name == "setBlockList" && it.parameterCount == 1
            }?.let { setBlockListMethod ->
                hookDeoptimized(setBlockListMethod)
                    .setExceptionMode(ExceptionMode.PROTECTIVE)
                    .setId("status-bar:icons-left-set-blocklist")
                    .intercept { chain ->
                        if (applyingLeftIconsBlockList.get() == true) {
                            return@intercept chain.proceed()
                        }
                        val owner = chain.thisObject
                        val routing = owner?.let { trackedRightIconManagers[it] }
                        val incoming = chain.getArg(0) as? List<*>
                        if (routing != null && incoming != null) {
                            routing.blockList = incoming.filterIsInstance<String>()
                            if (routing.movedSlots.isNotEmpty()) {
                                val args = chain.args.toTypedArray()
                                args[0] = mergeMovedStatusBarSlots(routing.blockList, routing.movedSlots)
                                return@intercept chain.proceed(args)
                            }
                        }
                        chain.proceed()
                    }
            }

            iconManagerClass.declaredMethods.firstOrNull {
                it.name == "addHolder" && it.parameterCount == 4 &&
                    it.parameterTypes[1] == String::class.java &&
                    it.parameterTypes[2] == Boolean::class.javaPrimitiveType
            }?.let { addHolderMethod ->
                hookDeoptimized(addHolderMethod)
                    .setExceptionMode(ExceptionMode.PROTECTIVE)
                    .setId("status-bar:icons-left-add-holder")
                    .intercept { chain ->
                        val owner = chain.thisObject
                        val slot = chain.getArg(1) as? String
                        if (owner != null && trackedLeftIconManagers.containsKey(owner)) {
                            val activeSlots = readStatusBarLeftIconsSettings(preferences).activeSlots
                            val shouldBlock = slot == null || slot !in activeSlots
                            val args = chain.args.toTypedArray()
                            args[2] = shouldBlock
                            val displayable = chain.proceed(args)
                            configureLeftDisplayable(displayable, shouldBlock)
                            return@intercept displayable
                        }
                        val movedSlots = owner?.let { trackedRightIconManagers[it]?.movedSlots }
                        val displayable = chain.proceed()
                        if (slot != null && movedSlots?.contains(slot) == true) {
                            hideMovedRightStatusBarIcon(displayable)
                        }
                        displayable
                    }
            }

            val controllerClass = classLoader.loadClass("com.android.systemui.statusbar.phone.ui.StatusBarIconControllerImpl")
            val addIconGroup = controllerClass.getMethod("addIconGroup", iconManagerClass)
            // The Home binder registers the right manager after the status bar view is attached.
            hookDeoptimized(addIconGroup)
                .setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("status-bar:icons-left-right-group-ready")
                .intercept { chain ->
                    val result = chain.proceed()
                    val manager = chain.getArg(0)
                    val host = manager?.let { trackedRightIconManagers[it]?.host?.get() }
                    if (host != null && trackedLeftIconsStatusBarViews.containsKey(host)) {
                        applyStatusBarIconsLeft(host, classLoader, preferences, stockRightBlockList, miniRightBlockList)
                    }
                    result
                }
            runCatching {
                controllerClass.declaredMethods.firstOrNull {
                    it.name == "refreshIconGroup" && it.parameterCount == 1
                }?.let { refreshMethod ->
                    hookDeoptimized(refreshMethod)
                        .setExceptionMode(ExceptionMode.PROTECTIVE)
                        .setId("status-bar:icons-left-refresh-group")
                        .intercept { chain ->
                            val result = chain.proceed()
                            val iconManager = chain.getArg(0)
                            if (iconManager != null && trackedLeftIconManagers.containsKey(iconManager)) {
                                enforceLeftIconManagerVisibility(
                                    iconManager,
                                    readStatusBarLeftIconsSettings(preferences).activeSlots,
                                )
                            }
                            val movedSlots = iconManager?.let { trackedRightIconManagers[it]?.movedSlots }
                            if (iconManager != null && !movedSlots.isNullOrEmpty()) {
                                hideMovedRightStatusBarIcons(iconManager, movedSlots)
                            }
                            result
                        }
                }
            }

            runCatching {
                val iconContainerClass = classLoader.loadClass("com.android.systemui.statusbar.views.MiuiStatusIconContainer")
                iconContainerClass.declaredMethods.firstOrNull {
                    it.name == "setIgnoredSlots" && it.parameterCount == 1
                }?.let { setIgnoredMethod ->
                    hookDeoptimized(setIgnoredMethod)
                        .setExceptionMode(ExceptionMode.PROTECTIVE)
                        .setId("status-bar:icons-left-ignored-slots")
                        .intercept { chain ->
                            if (applyingLeftIconsBlockList.get() == true) {
                                return@intercept chain.proceed()
                            }
                            val owner = chain.thisObject
                            val routing = owner?.let { trackedRightIconContainers[it] }
                            val incoming = chain.getArg(0) as? List<*>
                            if (routing != null && incoming != null) {
                                routing.ignoredSlots = incoming.filterIsInstance<String>()
                                if (routing.movedSlots.isNotEmpty()) {
                                    val args = chain.args.toTypedArray()
                                    args[0] = mergeMovedStatusBarSlots(routing.ignoredSlots, routing.movedSlots)
                                    return@intercept chain.proceed(args)
                                }
                            }
                            chain.proceed()
                        }
                }
            }

            val viewClass = classLoader.loadClass("com.android.systemui.statusbar.phone.MiuiPhoneStatusBarView")
            val attached = viewClass.methods.firstOrNull { it.name == "onAttachedToWindow" && it.parameterCount == 0 }
                ?: error("MiuiPhoneStatusBarView.onAttachedToWindow unavailable")
            module.hook(attached).setExceptionMode(ExceptionMode.PROTECTIVE).setId("status-bar:icons-left").intercept { chain ->
                val result = chain.proceed()
                val host = chain.thisObject as? View
                applyStatusBarIconsLeft(
                    host,
                    classLoader,
                    preferences,
                    stockRightBlockList,
                    miniRightBlockList,
                )
                host?.post {
                    applyStatusBarIconsLeft(host, classLoader, preferences, stockRightBlockList, miniRightBlockList)
                }
                result
            }
            val detached = viewClass.getMethod("onDetachedFromWindow")
            module.hook(detached).setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("status-bar:icons-left-detached")
                .intercept { chain ->
                    val result = chain.proceed()
                    val host = chain.thisObject as? View
                    if (host != null) {
                        trackedLeftIconsStatusBarViews.remove(host)
                        val rightManager = readInheritedField(host, "mDarkIconManager")
                        val routing = rightManager?.let { trackedRightIconManagers[it] }
                        if (rightManager != null && routing != null) {
                            val container = readInheritedField(host, "mStatusBarStatusIcons")
                            applyRightStatusBarSlots(rightManager, container, routing, emptySet())
                        }
                        removeLeftStatusBarIconGroup(host, iconManagerClass)
                    }
                    result
                }
            viewClass.methods.filter { it.name == "setDarkIconManager" && it.parameterCount == 1 }.forEach { setter ->
                module.hook(setter).setExceptionMode(ExceptionMode.PROTECTIVE).setId("status-bar:icons-left-manager-ready").intercept { chain ->
                    val result = chain.proceed()
                    applyStatusBarIconsLeft(
                        chain.thisObject,
                        classLoader,
                        preferences,
                        stockRightBlockList,
                        miniRightBlockList,
                    )
                    result
                }
            }
            // The Compose home-status-bar binder adds the clock/start-side content after the
            // view's onAttachedToWindow callback. Re-apply the ordering after that bind, or the
            // binder's child insertion can place our group back before/after the wrong sibling.
            runCatching {
                val binderClass = classLoader.loadClass(
                    "com.android.systemui.statusbar.pipeline.shared.ui.binder.HomeStatusBarViewBinderImpl",
                )
                binderClass.methods.filter { method ->
                    method.name == "bind" && method.parameterCount > 0 &&
                        method.parameterTypes[0].name.contains("PhoneStatusBarView")
                }.forEach { method ->
                    hookDeoptimized(method).setExceptionMode(ExceptionMode.PROTECTIVE)
                        .setId("status-bar:icons-left-order")
                        .intercept { chain ->
                            val result = chain.proceed()
                            val boundView = chain.getArg(0)
                            if (boundView is View) {
                                val injector = readInheritedField(chain.thisObject, "mInjector")
                                if (injector != null) leftIconHomeBinders[boundView] = WeakReference(injector)
                            }
                            applyStatusBarIconsLeft(
                                boundView,
                                classLoader,
                                preferences,
                                stockRightBlockList,
                                miniRightBlockList,
                            )
                            positionStatusBarLeftIconGroup(boundView as? View)
                            result
                        }
                }
            }

            installLeftStatusBarPresentationHooks(classLoader)

            // SystemUI fades in this QS_FAKE copy above the home status bar as Control Center closes.
            runCatching {
                val fakeStatusBarClass = classLoader.loadClass(
                    "com.android.systemui.controlcenter.phone.widget.ControlCenterFakeStatusIcons",
                )
                val attached = fakeStatusBarClass.getMethod("onAttachedToWindow")
                val setStatusBarState = fakeStatusBarClass.getMethod("setStatusBarState", Int::class.javaPrimitiveType)
                for (method in listOf(attached, setStatusBarState)) {
                    hookDeoptimized(method)
                        .setExceptionMode(ExceptionMode.PROTECTIVE)
                        .setId("status-bar:icons-left-control-center-${method.name}")
                        .intercept { chain ->
                            val result = chain.proceed()
                            val host = chain.thisObject as? View
                            if (host != null) {
                                trackedControlCenterStatusBarMirrors[host] = true
                                routeControlCenterStatusBarMirror(host, readStatusBarLeftIconsSettings(preferences).activeSlots)
                            }
                            result
                        }
                }
            }.onFailure { error ->
                HookModuleLogger.log(module, Log.WARN, logTag, "Control Center status bar mirror hook unavailable", error)
            }

            if (leftIconsPreferenceListener == null) {
                val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
                    if (
                        key == null ||
                        key == KEY_STATUS_BAR_LEFT_ICONS_ENABLED ||
                        key == KEY_STATUS_BAR_LEFT_ICONS_SLOTS ||
                        key == KEY_STATUS_BAR_ICONS_LEFT_MASK ||
                        key in statusBarLeftIconLayoutKeys
                    ) {
                        Handler(Looper.getMainLooper()).post {
                            val hosts = synchronized(trackedLeftIconsStatusBarViews) {
                                trackedLeftIconsStatusBarViews.keys.toList()
                            }
                            if (key in statusBarLeftIconLayoutKeys) {
                                val layout = readStatusBarLeftIconLayout(preferences)
                                hosts.forEach { host ->
                                    host.findViewWithTag<LeftStatusIconsLinearLayout>(LEFT_STATUS_BAR_GROUP_TAG)?.iconLayout = layout
                                }
                                return@post
                            }
                            hosts.forEach { host ->
                                applyStatusBarIconsLeft(
                                    host,
                                    classLoader,
                                    preferences,
                                    stockRightBlockList,
                                    miniRightBlockList,
                                )
                            }
                            val movedSlots = readStatusBarLeftIconsSettings(preferences).activeSlots
                            val mirrors = synchronized(trackedControlCenterStatusBarMirrors) {
                                trackedControlCenterStatusBarMirrors.keys.toList()
                            }
                            mirrors.forEach { routeControlCenterStatusBarMirror(it, movedSlots) }
                        }
                    }
                }
                leftIconsPreferenceListener = listener
                preferences.registerOnSharedPreferenceChangeListener(listener)
            }

            btm.m.os4.systemuihook.HookModuleLogger.log(module, Log.INFO, logTag, "Installed status bar icon left-position hook")
        }.onFailure { error ->
            btm.m.os4.systemuihook.HookModuleLogger.log(module, Log.WARN, logTag, "Status bar icon left-position hook unavailable", error)
        }
    }

    private fun collectAllStatusBarSlots(
        context: Context,
        controller: Any?,
        stockRightBlockList: List<String>,
        miniRightBlockList: List<String>,
    ): LinkedHashSet<String> {
        val allSlots = LinkedHashSet<String>()
        allSlots.addAll(stockRightBlockList)
        allSlots.addAll(miniRightBlockList)
        allSlots.addAll(StatusBarLeftIconCatalog.validSlots)
        // Collect system-declared status bar slots from framework resources (config_statusBarIcons).
        runCatching {
            val arrayId = context.resources.getIdentifier("config_statusBarIcons", "array", "android")
            if (arrayId != 0) {
                context.resources.getStringArray(arrayId).forEach { slot ->
                    if (slot.isNotBlank()) allSlots.add(slot)
                }
            }
        }
        // Collect every live slot registered in StatusBarIconControllerImpl.mStatusBarIconList.mSlots.
        runCatching {
            val iconList = controller?.let { readInheritedField(it, "mStatusBarIconList") }
            val slots = iconList?.let { readInheritedField(it, "mSlots") as? List<*> }
            slots?.forEach { slotObj ->
                val name = slotObj?.let { readInheritedField(it, "mName") as? String }
                if (!name.isNullOrBlank()) allSlots.add(name)
            }
        }
        return allSlots
    }

    private fun findDeclaredField(startClass: Class<*>, name: String): java.lang.reflect.Field? {
        var cursor: Class<*>? = startClass
        while (cursor != null) {
            val found = runCatching { cursor.getDeclaredField(name).apply { isAccessible = true } }.getOrNull()
            if (found != null) return found
            cursor = cursor.superclass
        }
        return null
    }

    /**
     * In HyperOS 4, `IconManager.addHolder` sets `mAnimationInject.newAnimationFeature = true` and
     * leaves visibility transitions to `MiuiStatusIconContainer`'s Folme layout pass. Inside our
     * left `LinearLayout` container, disable `newAnimationFeature` so `StatusBarIconView` updates
     * `VISIBLE`/`GONE` directly and immediately whenever its icon becomes active or blocked.
     */
    private fun configureLeftDisplayable(displayable: Any?, shouldBlock: Boolean) {
        val view = displayable as? View ?: return
        runCatching {
            val animInject = readInheritedField(view, "mAnimationInject")
            if (animInject != null) {
                findDeclaredField(animInject.javaClass, "newAnimationFeature")?.setBoolean(animInject, false)
            }
        }
        runCatching {
            view.javaClass.getMethod("setBlocked", Boolean::class.javaPrimitiveType).invoke(view, shouldBlock)
        }
        if (readInheritedField(view, "mAnimationInject") == null) {
            runCatching {
                view.javaClass.getMethod("setVisibleState", Int::class.javaPrimitiveType, Boolean::class.javaPrimitiveType)
                    .invoke(view, if (shouldBlock) 2 else 0, false)
            }
        }
        if (shouldBlock) {
            if (view.visibility != View.GONE) {
                view.visibility = View.GONE
            }
        } else {
            runCatching {
                val updateVis = view.javaClass.declaredMethods.firstOrNull {
                    it.name.startsWith("updateVisibility") && it.parameterCount == 0
                }
                if (updateVis != null) {
                    updateVis.apply { isAccessible = true }.invoke(view)
                }
            }
        }
    }

    private fun enforceLeftIconManagerVisibility(
        iconManager: Any,
        activeSlots: Set<String>,
    ) {
        val group = readInheritedField(iconManager, "mGroup") as? ViewGroup ?: return
        for (index in 0 until group.childCount) {
            val child = group.getChildAt(index) ?: continue
            val slot = runCatching {
                child.javaClass.getMethod("getSlot").invoke(child) as? String
            }.getOrNull() ?: continue
            val shouldBlock = slot !in activeSlots
            configureLeftDisplayable(child, shouldBlock)
        }
        group.requestLayout()
    }

    private fun hideMovedRightStatusBarIcons(manager: Any, movedSlots: Set<String>) {
        val group = readInheritedField(manager, "mGroup") as? ViewGroup ?: return
        for (index in 0 until group.childCount) {
            val child = group.getChildAt(index) ?: continue
            runCatching {
                val slot = child.javaClass.getMethod("getSlot").invoke(child) as? String
                if (slot in movedSlots) hideMovedRightStatusBarIcon(child)
            }
        }
    }

    private fun hideMovedRightStatusBarIcon(displayable: Any?) {
        if (displayable == null) return
        runCatching {
            // An animated departure would leave the source icon visible during the handoff.
            displayable.javaClass.getMethod("performRemove").invoke(displayable)
            displayable.javaClass.getMethod("setVisibleState", Int::class.javaPrimitiveType, Boolean::class.javaPrimitiveType)
                .invoke(displayable, 2, false)
        }
    }

    private fun mergeMovedStatusBarSlots(stock: List<String>, moved: Set<String>): List<String> =
        if (moved.isEmpty()) stock else (stock + moved).distinct()

    private fun installLeftStatusBarPresentationHooks(classLoader: ClassLoader) {
        val callbacks = listOf(
            "com.android.systemui.statusbar.StatusBarStateControllerImpl" to setOf("setState", "setIsDozing"),
            "com.android.systemui.statusbar.policy.KeyguardStateControllerImpl" to setOf("notifyKeyguardState"),
            "com.android.systemui.statusbar.StatusBarIslandControllerImpl\$IslandStateHandler" to setOf("islandUpdate"),
        )
        for ((className, methodNames) in callbacks) {
            runCatching {
                classLoader.loadClass(className).declaredMethods.filter { it.name in methodNames }.forEach { method ->
                    hookDeoptimized(method).setExceptionMode(ExceptionMode.PROTECTIVE)
                        .setId("status-bar:left-icons-presentation-${method.name}")
                        .intercept { chain ->
                            val result = chain.proceed()
                            val hosts = synchronized(trackedLeftIconsStatusBarViews) {
                                trackedLeftIconsStatusBarViews.keys.toList()
                            }
                            hosts.forEach { host ->
                                if (host.findViewWithTag<View>(LEFT_STATUS_BAR_GROUP_TAG) != null) {
                                    host.postInvalidateOnAnimation()
                                }
                            }
                            result
                        }
                }
            }.onFailure { error ->
                HookModuleLogger.log(module, Log.WARN, logTag, "Left status bar presentation callback unavailable: $className", error)
            }
        }
    }

    private fun bindLeftStatusBarPresentation(root: View, clock: TextView, group: LeftStatusIconsLinearLayout) {
        val binder = leftIconHomeBinders[root]?.get()
        val dependencies = readInheritedField(root, "mDependence")
        val island = readInheritedField(binder, "islandController") ?: readInheritedField(dependencies, "islandController")
        val stateController = readInheritedField(binder, "statusBarStateControllerImpl")
            ?: readInheritedField(island, "statusBarStateController")
        val keyguard = readInheritedField(binder, "keyguardStateController")
        val stateField = stateController?.let { findDeclaredField(it.javaClass, "mState") }
        val dozingField = stateController?.let { findDeclaredField(it.javaClass, "mIsDozing") }
        val showingField = keyguard?.let { findDeclaredField(it.javaClass, "mShowing") }
        val occludedField = keyguard?.let { findDeclaredField(it.javaClass, "mOccluded") }
        val islandState = readInheritedField(island, "islandStateHandler")
        val islandRectField = islandState?.let { findDeclaredField(it.javaClass, "islandRect") }
        group.updatePresentation = update@{
            val displayState = root.display?.state
            val awake = displayState == null || displayState == Display.STATE_ON || displayState == Display.STATE_UNKNOWN
            val unlocked = (stateField?.getInt(stateController) ?: 0) == 0 &&
                (showingField?.getBoolean(keyguard) != true || occludedField?.getBoolean(keyguard) == true)
            val visible = awake && unlocked && dozingField?.getBoolean(stateController) != true && clock.isShown
            val targetVisibility = if (visible) View.VISIBLE else View.INVISIBLE
            if (group.visibility != targetVisibility) group.visibility = targetVisibility
            if (!visible) return@update

            if (group.alpha != clock.alpha) group.alpha = clock.alpha
            // The shared parent already carries island stretch translations.
            val clockTranslation = if (clock.parent === group.parent) clock.translationX else 0f
            if (group.translationX != clockTranslation) group.translationX = clockTranslation
            group.updateIslandOcclusion(islandRectField?.get(islandState) as? Rect)
            applyLeftStatusBarClockTint(group, clock.currentTextColor)
        }
    }

    private fun applyLeftStatusBarClockTint(group: LeftStatusIconsLinearLayout, color: Int) {
        val tint = group.tintForColor(color)
        for (index in 0 until group.childCount) {
            val child = group.getChildAt(index)
            if (child.visibility != View.VISIBLE) continue
            if (child is ImageView) {
                if (child.imageTintList != tint) child.imageTintList = tint
                continue
            }
            val number = readInheritedField(child, "mNetworkSpeedNumberText") as? TextView
            val unit = readInheritedField(child, "mNetworkSpeedUnitText") as? TextView
            if (number != null && unit != null) {
                if (number.currentTextColor != color) number.setTextColor(color)
                if (unit.currentTextColor != color) unit.setTextColor(color)
            } else if (group.iconTints[child] != color) {
                runCatching {
                    child.javaClass.getMethod("setStaticDrawableColor", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
                        .invoke(child, color, color)
                }
                group.iconTints[child] = color
            }
        }
    }

    private fun trackRightStatusBarIcons(host: View, manager: Any, container: Any?): RightStatusIconRouting {
        val routing = trackedRightIconManagers.getOrPut(manager) {
            RightStatusIconRouting(
                host,
                (readInheritedField(manager, "mBlockList") as? List<*>)?.filterIsInstance<String>().orEmpty(),
                (readInheritedField(container, "ignoredSlots") as? List<*>)?.filterIsInstance<String>().orEmpty(),
            )
        }
        if (container != null) trackedRightIconContainers[container] = routing
        return routing
    }

    private fun routeControlCenterStatusBarMirror(host: View, activeSlots: Set<String>) {
        val delegate = readInheritedField(host, "delegate") ?: return
        val manager = readInheritedField(delegate, "iconManager") ?: return
        val container = readInheritedField(delegate, "statusIcons") ?: return
        val routing = trackRightStatusBarIcons(host, manager, container)
        val movedSlots = if (readInheritedField(delegate, "mStatusBarState") == 0) activeSlots else emptySet()
        applyRightStatusBarSlots(manager, container, routing, movedSlots)
    }

    private fun applyRightStatusBarSlots(
        manager: Any,
        container: Any?,
        routing: RightStatusIconRouting,
        movedSlots: Set<String>,
    ) {
        if (routing.movedSlots == movedSlots) return
        val previous = routing.movedSlots
        fun update(slots: Set<String>) {
            routing.movedSlots = slots
            manager.javaClass.getMethod("setBlockList", List::class.java)
                .invoke(manager, mergeMovedStatusBarSlots(routing.blockList, slots))
            container?.javaClass?.getMethod("setIgnoredSlots", List::class.java)
                ?.invoke(container, mergeMovedStatusBarSlots(routing.ignoredSlots, slots))
        }
        applyingLeftIconsBlockList.set(true)
        try {
            runCatching { update(movedSlots) }.onFailure { error ->
                runCatching { update(previous) }
                HookModuleLogger.log(module, Log.WARN, logTag, "Failed to update right status bar icon slots", error)
            }
        } finally {
            applyingLeftIconsBlockList.remove()
        }
    }

    private fun resolveLeftClockHost(
        clock: View?,
        leftContainer: ViewGroup,
    ): Pair<ViewGroup, View?> {
        if (clock == null) return leftContainer to null
        var anchor: View = clock
        var parent = clock.parent as? ViewGroup
        while (parent != null) {
            if (parent is LinearLayout && parent.orientation == LinearLayout.HORIZONTAL) {
                return parent to anchor
            }
            if (parent === leftContainer) break
            anchor = parent
            parent = parent.parent as? ViewGroup
        }
        return ((clock.parent as? ViewGroup) ?: leftContainer) to clock
    }

    private fun ensureLeftDarkIconManagerFields(
        leftManager: Any,
        rightManager: Any,
        statusBarView: Any,
        context: Context,
    ): Boolean {
        val dispatcher = readInheritedField(leftManager, "mDarkIconDispatcher")
            ?: readInheritedField(rightManager, "mDarkIconDispatcher")
            ?: readInheritedField(statusBarView, "mDarkIconDispatcher")
            ?: return false
        findDeclaredField(leftManager.javaClass, "mDarkIconDispatcher")?.set(leftManager, dispatcher)
        val marginField = findDeclaredField(leftManager.javaClass, "mIconHorizontalMargin")
        if (marginField != null) {
            val existingMargin = runCatching { marginField.getInt(leftManager) }.getOrDefault(0)
            if (existingMargin <= 0) {
                val rightMargin = runCatching {
                    (readInheritedField(rightManager, "mIconHorizontalMargin") as? Int) ?: 0
                }.getOrDefault(0)
                val resolvedMargin = rightMargin.takeIf { it > 0 } ?: runCatching {
                    val id = context.resources.getIdentifier(
                        "status_bar_icon_horizontal_margin",
                        "dimen",
                        systemUiPackageName,
                    )
                    if (id != 0) context.resources.getDimensionPixelSize(id) else 0
                }.getOrDefault(0).takeIf { it > 0 }
                    ?: (2f * context.resources.displayMetrics.density).roundToInt().coerceAtLeast(1)
                runCatching { marginField.setInt(leftManager, resolvedMargin) }
            }
        }
        return true
    }

    private fun applyStatusBarIconsLeft(
        rawView: Any?,
        classLoader: ClassLoader,
        preferences: SharedPreferences,
        stockRightBlockList: List<String>,
        miniRightBlockList: List<String>,
    ) {
        val view = rawView ?: return
        val rootView = view as? View ?: return
        trackedLeftIconsStatusBarViews[rootView] = true
        val rightManager = runCatching { readInheritedField(view, "mDarkIconManager") }.getOrNull() ?: return
        val rightIconsContainer = runCatching { readInheritedField(view, "mStatusBarStatusIcons") }.getOrNull()
        val routing = trackRightStatusBarIcons(rootView, rightManager, rightIconsContainer)
        if (!rootView.isAttachedToWindow) return
        val controller = runCatching { readInheritedField(rightManager, "mController") }.getOrNull()
            ?: return
        val registeredGroups = readInheritedField(controller, "mIconGroups") as? List<*> ?: return
        if (rightManager !in registeredGroups) return

        val settings = readStatusBarLeftIconsSettings(preferences)
        val selectedSlots = settings.activeSlots
        if (selectedSlots.isEmpty()) {
            applyRightStatusBarSlots(rightManager, rightIconsContainer, routing, emptySet())
            val iconManagerClass = classLoader.loadClass("com.android.systemui.statusbar.phone.ui.IconManager")
            removeLeftStatusBarIconGroup(rootView, iconManagerClass)
            return
        }

        val notificationArea = runCatching {
            readInheritedField(view, "mDripStatusBarNotificationIconArea") as? View
        }.getOrNull()
        val clockId = rootView.resources.getIdentifier("clock", "id", systemUiPackageName)
        val clock = if (clockId != 0) rootView.findViewById<View>(clockId) as? TextView else null
        if (clock == null) return
        val leftContainer = runCatching {
            readInheritedField(view, "mStatusBarLeftContainer") as? ViewGroup
        }.getOrNull()
            ?: clock.parent as? ViewGroup
            ?: notificationArea?.parent as? ViewGroup
            ?: return

        val existingManager = rootView.getTag(LEFT_STATUS_BAR_MANAGER_TAG)?.takeIf { it in registeredGroups }
        val existingGroup = rootView.findViewWithTag<LeftStatusIconsLinearLayout>(LEFT_STATUS_BAR_GROUP_TAG)

        // 3. Ensure left container is mounted strictly right after the status bar clock inside its
        // horizontal LinearLayout host so it never overlaps the clock inside a FrameLayout wrapper.
        val startGapPx = (3f * leftContainer.resources.displayMetrics.density).roundToInt().coerceAtLeast(2)
        val group = existingGroup ?: LeftStatusIconsLinearLayout(leftContainer.context, startGapPx, settings.layout) {
            readStatusBarLeftIconsSettings(preferences).activeSlots
        }
        group.iconLayout = settings.layout
        bindLeftStatusBarPresentation(rootView, clock, group)
        val (targetParent, clockAnchor) = resolveLeftClockHost(clock, leftContainer)
        if (group.parent !== targetParent) {
            (group.parent as? ViewGroup)?.removeView(group)
        }
        if (group.parent == null) {
            val anchorIndex = clockAnchor?.let { targetParent.indexOfChild(it) } ?: -1
            val lp = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
            if (anchorIndex >= 0) {
                targetParent.addView(group, (anchorIndex + 1).coerceAtMost(targetParent.childCount), lp)
            } else {
                targetParent.addView(group, lp)
            }
        } else {
            val anchorIndex = clockAnchor?.let { targetParent.indexOfChild(it) } ?: -1
            val notificationIndex = notificationArea?.let { targetParent.indexOfChild(it) } ?: -1
            val currentIndex = targetParent.indexOfChild(group)
            val targetIndex = when {
                anchorIndex >= 0 -> if (currentIndex < anchorIndex) anchorIndex else anchorIndex + 1
                notificationIndex >= 0 -> if (currentIndex < notificationIndex) currentIndex else notificationIndex
                else -> currentIndex
            }
            if (currentIndex >= 0 && targetIndex != currentIndex) {
                targetParent.removeViewAt(currentIndex)
                targetParent.addView(group, targetIndex.coerceAtMost(targetParent.childCount))
            }
        }

        // 4. Compute complementary left block list: block EVERY known slot except selectedSlots!
        val allKnownSlots = collectAllStatusBarSlots(
            leftContainer.context,
            controller,
            stockRightBlockList,
            miniRightBlockList,
        )
        val leftBlockList = ArrayList<String>(allKnownSlots.size).apply {
            allKnownSlots.forEach { slot ->
                if (slot !in selectedSlots) add(slot)
            }
        }

        // 5. Reuse and live-update existing left DarkIconManager, or create and register a new one.
        if (existingManager != null) {
            trackedLeftIconManagers[existingManager] = true
            ensureLeftDarkIconManagerFields(existingManager, rightManager, view, leftContainer.context)
            applyingLeftIconsBlockList.set(true)
            try {
                runCatching {
                    existingManager.javaClass.getMethod("setBlockList", List::class.java)
                        .invoke(existingManager, leftBlockList)
                }
            } finally {
                applyingLeftIconsBlockList.remove()
            }
            enforceLeftIconManagerVisibility(existingManager, selectedSlots)
            applyRightStatusBarSlots(rightManager, rightIconsContainer, routing, selectedSlots)
            return
        }

        // Prefer the Dagger factory (which initializes both mDarkIconDispatcher and
        // mIconHorizontalMargin), and fall back to the captured 8-arg constructor + explicit
        // field copy from rightManager (HyperOS 4 R8 inlines those field writes into the factory).
        val leftManager = runCatching {
            val factory = statusBarDarkIconManagerFactories[rightManager] ?: return@runCatching null
            val dispatcher = readInheritedField(rightManager, "mDarkIconDispatcher")
                ?: readInheritedField(view, "mDarkIconDispatcher")
                ?: return@runCatching null
            val home = classLoader.loadClass("com.android.systemui.statusbar.phone.StatusBarLocation")
                .enumConstants?.firstOrNull { it.toString() == "HOME" } ?: return@runCatching null
            val create = factory.javaClass.methods.firstOrNull {
                it.name == "create" && it.parameterCount == 3
            } ?: return@runCatching null
            create.invoke(factory, group, home, dispatcher)
        }.getOrNull() ?: runCatching {
            val capturedConstructor = statusBarDarkIconManagerConstructor ?: return@runCatching null
            val capturedArgs = statusBarDarkIconManagerArgs?.copyOf() ?: return@runCatching null
            if (capturedArgs.size != 8) return@runCatching null
            capturedArgs[0] = group
            capturedArgs[1] = readInheritedField(rightManager, "mLocation") ?: return@runCatching null
            capturedConstructor.apply { isAccessible = true }.newInstance(*capturedArgs)
        }.getOrNull() ?: return

        if (!ensureLeftDarkIconManagerFields(leftManager, rightManager, view, leftContainer.context)) {
            btm.m.os4.systemuihook.HookModuleLogger.log(
                module,
                Log.WARN,
                logTag,
                "Could not resolve mDarkIconDispatcher for left status bar icon manager",
            )
            return
        }

        trackedLeftIconManagers[leftManager] = true
        applyingLeftIconsBlockList.set(true)
        try {
            leftManager.javaClass.getMethod("setBlockList", List::class.java).invoke(leftManager, leftBlockList)
        } finally {
            applyingLeftIconsBlockList.remove()
        }
        val registered = runCatching {
            val iconManagerClass = classLoader.loadClass("com.android.systemui.statusbar.phone.ui.IconManager")
            controller.javaClass.getMethod("addIconGroup", iconManagerClass).invoke(controller, leftManager)
            true
        }.onFailure { error ->
            runCatching {
                val iconManagerClass = classLoader.loadClass("com.android.systemui.statusbar.phone.ui.IconManager")
                controller.javaClass.getMethod("removeIconGroup", iconManagerClass).invoke(controller, leftManager)
            }
            trackedLeftIconManagers.remove(leftManager)
            btm.m.os4.systemuihook.HookModuleLogger.log(
                module,
                Log.WARN,
                logTag,
                "Failed to register left status bar icon group",
                error,
            )
        }.getOrDefault(false)
        if (!registered) return

        enforceLeftIconManagerVisibility(leftManager, selectedSlots)
        // Immediately apply the current status bar dark/light tint to all left-group icons.
        runCatching {
            val dispatcher = readInheritedField(leftManager, "mDarkIconDispatcher")
            val receiverClass = classLoader.loadClass("com.android.systemui.plugins.DarkIconDispatcher\$DarkReceiver")
            val applyDark = dispatcher?.javaClass?.getMethod("applyDark", receiverClass)
            if (dispatcher != null && applyDark != null) {
                for (index in 0 until group.childCount) {
                    val child = group.getChildAt(index)
                    if (receiverClass.isInstance(child)) {
                        applyDark.invoke(dispatcher, child)
                    }
                }
            }
        }
        rootView.setTag(LEFT_STATUS_BAR_MANAGER_TAG, leftManager)
        applyRightStatusBarSlots(rightManager, rightIconsContainer, routing, selectedSlots)
    }

    private fun removeLeftStatusBarIconGroup(root: View, iconManagerClass: Class<*>) {
        val manager = root.getTag(LEFT_STATUS_BAR_MANAGER_TAG)
        if (manager != null) {
            val controller = readInheritedField(manager, "mController")
            runCatching {
                controller?.javaClass?.getMethod("removeIconGroup", iconManagerClass)?.invoke(controller, manager)
            }.onFailure { error ->
                HookModuleLogger.log(module, Log.WARN, logTag, "Failed to remove left status bar icon group", error)
                return
            }
            trackedLeftIconManagers.remove(manager)
            root.setTag(LEFT_STATUS_BAR_MANAGER_TAG, null)
        }
        val group = root.findViewWithTag<LeftStatusIconsLinearLayout>(LEFT_STATUS_BAR_GROUP_TAG)
        group?.updatePresentation = null
        (group?.parent as? ViewGroup)?.removeView(group)
    }

    private fun positionStatusBarLeftIconGroup(root: View?) {
        val view = root ?: return
        val group = view.findViewWithTag<View>(LEFT_STATUS_BAR_GROUP_TAG) ?: return
        val clockId = view.resources.getIdentifier("clock", "id", systemUiPackageName)
        val clock = if (clockId != 0) view.findViewById<View>(clockId) else null
        val leftContainer = runCatching {
            readInheritedField(view, "mStatusBarLeftContainer") as? ViewGroup
        }.getOrNull() ?: (clock?.parent as? ViewGroup) ?: return
        val (parent, anchor) = resolveLeftClockHost(clock, leftContainer)
        if (group.parent !== parent) (group.parent as? ViewGroup)?.removeView(group)
        val anchorIndex = anchor?.let { parent.indexOfChild(it) } ?: -1
        if (anchorIndex < 0) return
        val currentIndex = parent.indexOfChild(group)
        val desiredIndex = if (currentIndex in 0 until anchorIndex) anchorIndex else anchorIndex + 1
        if (currentIndex != desiredIndex) {
            if (currentIndex >= 0) parent.removeViewAt(currentIndex)
            parent.addView(group, desiredIndex.coerceAtMost(parent.childCount))
        }
    }

    private fun installStackedMobileSignalHook(
        classLoader: ClassLoader,
        preferences: SharedPreferences,
    ) {
        stackedMobilePreferences = preferences
        val enabled = { preferences.getBoolean(KEY_STACKED_MOBILE_SIGNAL_ENABLED, false) }
        if (!stackedMobilePreferenceListenerRegistered) {
            val preferenceListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
                when (key) {
                    KEY_STACKED_MOBILE_SIGNAL_ENABLED,
                    KEY_MOBILE_SIGNAL_HIDE_MODE,
                    KEY_STACKED_MOBILE_SIGNAL_SCALE,
                    KEY_STACKED_MOBILE_SIGNAL_VERTICAL_OFFSET,
                    KEY_STACKED_MOBILE_SIGNAL_LEFT_MARGIN,
                    KEY_STACKED_MOBILE_SIGNAL_RIGHT_MARGIN,
                    mobileNetworkTypeModeKey,
                    KEY_MOBILE_NETWORK_TYPE_POSITION,
                    KEY_MOBILE_NETWORK_TYPE_DISPLAY_LOGIC,
                    KEY_MOBILE_NETWORK_TYPE_CUSTOM_TEXT,
                    KEY_MOBILE_NETWORK_TYPE_SHRINK_5GA_A,
                    KEY_MOBILE_NETWORK_TYPE_BOLD,
                    KEY_MOBILE_NETWORK_TYPE_SCALE,
                    KEY_MOBILE_NETWORK_TYPE_VERTICAL_OFFSET,
                    KEY_MOBILE_NETWORK_TYPE_LEFT_MARGIN,
                    KEY_MOBILE_NETWORK_TYPE_RIGHT_MARGIN,
                    KEY_STACKED_MOBILE_CORNER_ENABLED,
                    KEY_STACKED_MOBILE_CORNER_RADIUS,
                    KEY_OS4100_STACKED_SIGNAL_IMPL,
                    -> refreshStackedMobilePresentations(enabled)
                }
            }
            preferences.registerOnSharedPreferenceChangeListener(preferenceListener)
            stackedMobilePreferenceChangeListener = preferenceListener
            stackedMobilePreferenceListenerRegistered = true
        }
        val presentationRequired = {
            enabled() ||
                preferences.getInt(KEY_MOBILE_SIGNAL_HIDE_MODE, 0).coerceIn(0, 2) == 1 ||
                preferences.getInt(mobileNetworkTypeModeKey, 0).coerceIn(0, 2) == 1
        }
        var hookCount = 0

        runCatching {
            val controllerClass = classLoader.loadClass(
                "com.android.systemui.statusbar.connectivity.MobileSignalController",
            )
            val notifyListeners = controllerClass.methods.firstOrNull { method ->
                method.name == "notifyListeners" && method.parameterCount == 1
            } ?: error("MobileSignalController.notifyListeners was not found")
            module.hook(notifyListeners)
                .setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("status-bar:stacked-mobile-controller")
                .intercept { chain ->
                    val result = chain.proceed()
                    val controller = chain.thisObject ?: return@intercept result
                    updateStackedMobileSubscription(controller)
                    refreshStackedMobilePresentations(enabled)
                    result
                }
            hookCount++

            val updateConnectivity = controllerClass.methods.firstOrNull { method ->
                method.name == "updateConnectivity" && method.parameterCount == 2
            } ?: error("MobileSignalController.updateConnectivity was not found")
            module.hook(updateConnectivity)
                .setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("status-bar:stacked-mobile-connectivity")
                .intercept { chain ->
                    val result = chain.proceed()
                    val controller = chain.thisObject ?: return@intercept result
                    updateStackedMobileSubscription(controller)
                    refreshStackedMobilePresentations(enabled)
                    result
                }
            hookCount++
        }.onFailure { error ->
            btm.m.os4.systemuihook.HookModuleLogger.log(module, Log.WARN, logTag, "Stacked mobile controller hook unavailable", error)
        }

        runCatching {
            val networkControllerClass = classLoader.loadClass(
                "com.android.systemui.statusbar.connectivity.NetworkControllerImpl",
            )
            val subscriptionsChanged = networkControllerClass.methods.firstOrNull { method ->
                method.name == "setCurrentSubscriptionsLocked" && method.parameterCount == 1
            } ?: error("NetworkControllerImpl.setCurrentSubscriptionsLocked was not found")
            module.hook(subscriptionsChanged)
                .setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("status-bar:stacked-mobile-subscriptions")
                .intercept { chain ->
                    val result = chain.proceed()
                    synchronized(stackedMobileSignalLock) {
                        stackedMobileNetworkController = chain.thisObject
                    }
                    updateStackedMobileSubscriptions(chain.getArg(0) as? List<*>)
                    refreshStackedMobilePresentations(enabled)
                    result
                }
            hookCount++
        }.onFailure { error ->
            btm.m.os4.systemuihook.HookModuleLogger.log(module, Log.WARN, logTag, "Stacked mobile subscription hook unavailable", error)
        }

        runCatching {
            val binderClass = loadFirstClass(classLoader, MOBILE_ICON_BINDER_CLASSES)
            val bindMethod = binderClass.methods.firstOrNull { method ->
                method.name == "bind" && method.parameterCount > 0 &&
                    ViewGroup::class.java.isAssignableFrom(method.parameterTypes[0])
            } ?: error("MiuiMobileIconBinder.bind was not found")
            module.hook(bindMethod)
                .setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("status-bar:stacked-mobile-bind")
                .intercept { chain ->
                    val result = chain.proceed()
                    (chain.getArg(0) as? ViewGroup)?.let { root ->
                        if (presentationRequired()) {
                            registerStackedMobilePresentation(root, enabled)
                            captureMobileNetworkTypeSource(root, chain.getArg(2))
                            synchronized(stackedMobileSignalLock) {
                                stackedMobilePresentations[root]?.let { presentation ->
                                    val vm = chain.getArg(2)
                                    presentation.miuiViewModel = vm
                                    presentation.originIconInteractor = invokeNoArg(vm, "getOriginIconInteractor")
                                    presentation.mobileBinding = result
                                    presentation.signalColorSource =
                                        readInheritedField(result, "\$tintLightColorFlow")
                                }
                            }
                            refreshStackedMobilePresentations(enabled)
                        }
                    }
                    result
                }
            hookCount++

            binderClass.methods.firstOrNull { method ->
                method.name == "updateMobileTypeLayoutParams" &&
                    method.parameterCount == 3 &&
                    ImageView::class.java.isAssignableFrom(method.parameterTypes[2])
            }?.let { updateTypeLayoutMethod ->
                hookDeoptimized(updateTypeLayoutMethod)
                    .setExceptionMode(ExceptionMode.PROTECTIVE)
                    .setId("status-bar:stacked-mobile-type-layout")
                    .intercept { chain ->
                        val result = chain.proceed()
                        if (stackedMobileApplying.get() == true) return@intercept result
                        val imageView = chain.getArg(2) as? ImageView ?: return@intercept result
                        val presentation = synchronized(stackedMobileSignalLock) {
                            stackedMobilePresentations.values.firstOrNull {
                                it.systemMobileType === imageView
                            }
                        } ?: return@intercept result
                        val container = presentation.dualContainer
                        val networkTypeMode = stackedMobilePreferences
                            ?.getInt(mobileNetworkTypeModeKey, 0)
                            ?.coerceIn(0, 2) ?: 0
                        if (container != null && container.visibility == View.VISIBLE && networkTypeMode == 0) {
                            val systemMode =
                                stackedMobilePreferences?.let(::isSystemStackedSignalSelected) == true
                            stackedMobileApplying.set(true)
                            try {
                                anchorSystemMobileTypeToDualSignal(presentation, systemMode)
                            } finally {
                                stackedMobileApplying.remove()
                            }
                        }
                        result
                    }
                hookCount++
            }
        }.onFailure { error ->
            btm.m.os4.systemuihook.HookModuleLogger.log(module, Log.WARN, logTag, "Stacked mobile binder hook unavailable", error)
        }

        runCatching {
            val interactorClass = classLoader.loadClass(
                "com.android.systemui.statusbar.pipeline.mobile.domain.interactor.MiuiMobileIconInteractorImpl",
            )
            val typeMethods = interactorClass.methods.filter { method ->
                method.name == "getMobileTypeName" && method.parameterCount == 1
            }
            if (typeMethods.isEmpty()) error("MiuiMobileIconInteractorImpl.getMobileTypeName was not found")
            typeMethods.forEachIndexed { index, method ->
                hookDeoptimized(method)
                    .setExceptionMode(ExceptionMode.PROTECTIVE)
                    .setId("status-bar:mobile-network-type-$index")
                    .intercept { chain ->
                        val result = chain.proceed()
                        val interactor = chain.thisObject
                        val subId = readInheritedField(interactor, "subId") as? Number
                        if (subId != null && result is String) {
                            synchronized(stackedMobileSignalLock) {
                                stackedMobileNetworkTypes[subId.toInt()] = result
                            }
                            refreshStackedMobilePresentations(enabled)
                        }
                        result
                    }
            }
            hookCount += typeMethods.size
        }.onFailure { error ->
            btm.m.os4.systemuihook.HookModuleLogger.log(module, Log.DEBUG, logTag, "Mobile network type hook unavailable", error)
        }

        runCatching {
            val mobileViewClass = loadFirstClass(classLoader, MODERN_MOBILE_VIEW_CLASSES)
            val constructMethod = mobileViewClass.methods.firstOrNull { method ->
                method.name == "constructAndBind"
            } ?: error("ModernStatusBarMobileView.constructAndBind was not found")
            module.hook(constructMethod)
                .setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("status-bar:stacked-mobile-construct")
                .intercept { chain ->
                    val result = chain.proceed()
                    (result as? ViewGroup)?.let { root ->
                        if (presentationRequired()) {
                            registerStackedMobilePresentation(root, enabled)
                            refreshStackedMobilePresentations(enabled)
                        }
                    }
                    result
                }
            hookCount++

            // StatusIconContainer lays out StatusIconDisplayable children from
            // isIconVisible(), not from View.visibility.  Hiding the secondary root alone
            // therefore leaves its measured width in the status-bar spacing calculation.
            val isIconVisibleMethod = mobileViewClass.methods.firstOrNull { method ->
                method.name == "isIconVisible" && method.parameterCount == 0 &&
                    method.returnType == Boolean::class.javaPrimitiveType
            } ?: error("ModernStatusBarMobileView.isIconVisible was not found")
            module.hook(isIconVisibleMethod)
                .setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("status-bar:stacked-mobile-icon-visible")
                .intercept { chain ->
                    val view = chain.thisObject as? ViewGroup
                    if (view != null && isStackedSecondaryMobileRoot(view)) {
                        false
                    } else {
                        chain.proceed()
                    }
                }
            hookCount++
        }.onFailure { error ->
            btm.m.os4.systemuihook.HookModuleLogger.log(module, Log.DEBUG, logTag, "Stacked mobile construction hook unavailable", error)
        }

        // Defer global View/ImageView/TextView hooks until a stacked/independent mobile
        // presentation is actually registered, avoiding heavy process-wide hook overhead
        // during SystemUI cold start when these options are off.
        if (presentationRequired()) {
            ensureStackedMobileGlobalViewHooks(enabled)
        }

        // These callbacks update the binding flow even when image tint stays null or its
        // collectors are stopped. Read the current flow on the queued render/next attach;
        // never share a resolved color between status-bar and lockscreen roots.
        runCatching {
            val modernClass = loadFirstClass(classLoader, MODERN_MOBILE_VIEW_CLASSES)
            val colorCallbacks = modernClass.methods.filter { method ->
                when (method.name) {
                    "onDarkChangedWithContrast", "onLightDarkTintChanged" -> method.parameterCount == 3
                    "setStaticDrawableColor" -> method.parameterTypes.contentEquals(
                        arrayOf(Int::class.javaPrimitiveType, Int::class.javaPrimitiveType),
                    )
                    else -> false
                }
            }
            if (colorCallbacks.isEmpty()) error("Modern mobile color callbacks were not found")
            colorCallbacks.forEachIndexed { index, method ->
                hookDeoptimized(method)
                    .setExceptionMode(ExceptionMode.PROTECTIVE)
                    .setId("status-bar:stacked-mobile-dark-color-$index")
                    .intercept { chain ->
                        val result = chain.proceed()
                        val presentation = synchronized(stackedMobileSignalLock) {
                            stackedMobilePresentations[chain.thisObject]
                        }
                        if (presentation != null) {
                            scheduleStackedMobilePresentationRefresh(presentation, enabled)
                        }
                        result
                    }
            }
            hookCount += colorCallbacks.size
        }.onFailure { error ->
            btm.m.os4.systemuihook.HookModuleLogger.log(module, Log.DEBUG, logTag, "Mobile dark color callbacks unavailable", error)
        }

        // The modern view assigns its subscription id after inflation. This also covers builds
        // where the binder call is hidden behind a generated lambda.
        runCatching {
            val modernClass = loadFirstClass(classLoader, MODERN_MOBILE_VIEW_CLASSES)
            val setSubId = modernClass.methods.firstOrNull { method ->
                method.name == "setSubId" && method.parameterTypes.contentEquals(
                    arrayOf(Int::class.javaPrimitiveType),
                )
            } ?: error("ModernStatusBarMobileView.setSubId was not found")
            module.hook(setSubId)
                .setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("status-bar:stacked-mobile-sub-id")
                .intercept { chain ->
                    val result = chain.proceed()
                    (chain.thisObject as? ViewGroup)?.let { root ->
                        if (presentationRequired()) {
                            registerStackedMobilePresentation(root, enabled)
                            refreshStackedMobilePresentations(enabled)
                        }
                    }
                    result
                }
            hookCount++
        }.onFailure { error ->
            btm.m.os4.systemuihook.HookModuleLogger.log(module, Log.DEBUG, logTag, "Stacked mobile subId hook unavailable", error)
        }

        if (hookCount > 0) {
            btm.m.os4.systemuihook.HookModuleLogger.log(module, Log.INFO, logTag, "Installed stacked mobile signal hooks ($hookCount)")
        } else {
            btm.m.os4.systemuihook.HookModuleLogger.log(module, Log.WARN, logTag, "No stacked mobile signal hooks could be installed")
        }
    }

    private fun updateStackedMobileSubscription(controller: Any) {
        readInstanceField(controller, "mNetworkController")?.let { networkController ->
            synchronized(stackedMobileSignalLock) { stackedMobileNetworkController = networkController }
        }
        val subscriptionInfo = readInstanceField(controller, "mSubscriptionInfo") ?: return
        val subscriptionId = invokeInt(subscriptionInfo, "getSubscriptionId") ?: return
        val slotIndex = invokeInt(subscriptionInfo, "getSimSlotIndex")
            ?: SubscriptionManager.getSlotIndex(subscriptionId)
        if (slotIndex < 0) return
        val currentState = readInheritedField(controller, "mCurrentState")
        val reportedDataSim = currentState?.let { readInheritedField(it, "dataSim") as? Boolean }
        val dataSim = resolveDataSim(subscriptionId, reportedDataSim)
        val dataConnected = currentState?.let { readInheritedField(it, "dataConnected") as? Boolean }
        val isDefault = currentState?.let { readInheritedField(it, "isDefault") as? Boolean }
        val signalLevel = (readInheritedField(currentState, "level") as? Number)
            ?.toInt()
            ?.coerceIn(0, 4)
            ?: 0
        val inService = (readInheritedField(currentState, "connected") as? Boolean) ?: true
        synchronized(stackedMobileSignalLock) {
            stackedMobileSubscriptions[subscriptionId] = StackedMobileSubscription(
                slot = slotIndex,
                dataSim = dataSim,
                dataConnected = dataConnected,
                isDefault = isDefault,
                signalLevel = signalLevel,
                inService = inService,
            )
            stackedMobileActiveSubscriptionIds += subscriptionId
        }
    }

    private fun updateStackedMobileSubscriptions(subscriptions: List<*>?) {
        if (subscriptions == null) return
        val updated = LinkedHashMap<Int, StackedMobileSubscription>()
        subscriptions.forEach { subscriptionInfo ->
            if (subscriptionInfo == null) return@forEach
            val subscriptionId = invokeInt(subscriptionInfo, "getSubscriptionId") ?: return@forEach
            val slotIndex = invokeInt(subscriptionInfo, "getSimSlotIndex")
                ?: SubscriptionManager.getSlotIndex(subscriptionId)
            if (slotIndex < 0) return@forEach
            val previous = synchronized(stackedMobileSignalLock) {
                stackedMobileSubscriptions[subscriptionId]
            }
            updated[subscriptionId] = StackedMobileSubscription(
                slot = slotIndex,
                dataSim = resolveDataSim(subscriptionId, previous?.dataSim),
                dataConnected = previous?.dataConnected,
                isDefault = previous?.isDefault,
                signalLevel = previous?.signalLevel ?: 0,
                inService = previous?.inService ?: true,
            )
        }
        synchronized(stackedMobileSignalLock) {
            stackedMobileSubscriptions.clear()
            stackedMobileSubscriptions.putAll(updated)
            stackedMobileActiveSubscriptionIds.clear()
            stackedMobileActiveSubscriptionIds.addAll(updated.keys)
        }
    }

    private fun captureMobileNetworkTypeSource(root: ViewGroup, vmImpl: Any?) {
        if (vmImpl == null) return
        val viewModel = runCatching {
            vmImpl.javaClass.methods.firstOrNull {
                it.name == "getCellProvider" && it.parameterCount == 0
            }?.invoke(vmImpl)
        }.getOrNull() ?: return
        val source = readInheritedField(viewModel, "showName") ?: return
        synchronized(stackedMobileSignalLock) {
            stackedMobilePresentations[root]?.networkTypeSource = source
        }
    }

    /**
     * The dual-row glyph and the independent network-type label both live in the mobile group.
     * Keep discovery independent from the network-type mode: mode 2 intentionally creates no
     * label, but still needs the signal container for the dual-row glyph.
     */
    private fun captureMobileSignalLayout(presentation: StackedMobilePresentation) {
        presentation.mobileGroup =
            findViewByEntryName(presentation.root, "mobile_group") as? ViewGroup
        presentation.mobileSignalContainer =
            findViewByEntryName(presentation.root, "mobile_signal_container") as? ViewGroup
        presentation.systemMobileType =
            findViewByEntryName(presentation.root, "mobile_type") as? ImageView
        presentation.systemMobileInOut =
            findViewByEntryName(presentation.root, "mobile_left_mobile_inout") as? ImageView
        presentation.mobileSatelliteView =
            findViewByEntryName(presentation.root, "mobile_satellite") as? ImageView
        presentation.networkTypeView =
            findViewByEntryName(presentation.root, "mobile_type_single") as? TextView
    }

    private fun resolveDataSim(subscriptionId: Int, fallback: Boolean?): Boolean? {
        // MobileSignalController updates mCurrentState.dataSim from MobileStatus and from
        // ACTION_DEFAULT_DATA_SUBSCRIPTION_CHANGED. Keep that state authoritative when it is
        // available, then fall back to the live active-data subscription for early callbacks.
        if (fallback != null) return fallback

        val activeDataSubscriptionId = runCatching {
            SubscriptionManager.getActiveDataSubscriptionId()
        }.getOrNull()
        if (activeDataSubscriptionId != null &&
            SubscriptionManager.isValidSubscriptionId(activeDataSubscriptionId)
        ) {
            return subscriptionId == activeDataSubscriptionId
        }

        val defaultDataSubscriptionId = runCatching {
            SubscriptionManager.getDefaultDataSubscriptionId()
        }.getOrNull()
        if (defaultDataSubscriptionId != null &&
            SubscriptionManager.isValidSubscriptionId(defaultDataSubscriptionId)
        ) {
            return subscriptionId == defaultDataSubscriptionId
        }
        return null
    }

    private fun ensureIndependentMobileType(presentation: StackedMobilePresentation) {
        captureMobileSignalLayout(presentation)
        val group = presentation.mobileGroup ?: return

        val original = findViewByEntryName(presentation.root, "mobile_type_single") as? TextView
        presentation.networkTypeView = original
        val previous = presentation.independentType
        val textView = original ?: previous ?: TextView(group.context).also {
            it.tag = INDEPENDENT_MOBILE_TYPE_TAG
            it.includeFontPadding = false
            it.gravity = Gravity.CENTER_VERTICAL
            it.layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
            presentation.independentType = it
        }
        if (previous != null && previous !== textView) {
            restoreIndependentMobileType(presentation)
        }
        if (original != null && previous != null && previous !== original &&
            previous.tag == INDEPENDENT_MOBILE_TYPE_TAG
        ) {
            (previous.parent as? ViewGroup)?.removeView(previous)
        }
        if (textView === original && textView.tag == INDEPENDENT_MOBILE_TYPE_TAG) {
            textView.tag = null
        }
        presentation.independentType = textView
    }

    private fun captureHorizontalMargins(view: View): IntArray? =
        (view.layoutParams as? ViewGroup.MarginLayoutParams)?.let {
            intArrayOf(it.leftMargin, it.topMargin, it.rightMargin, it.bottomMargin)
        }

    private fun applyHorizontalMargins(
        view: View,
        original: IntArray?,
        leftOffsetPx: Int,
        rightOffsetPx: Int,
    ) {
        val params = view.layoutParams as? ViewGroup.MarginLayoutParams ?: return
        val baseline = original ?: return
        params.leftMargin = baseline[0] + leftOffsetPx
        params.topMargin = baseline[1]
        params.rightMargin = baseline[2] + rightOffsetPx
        params.bottomMargin = baseline[3]
        view.layoutParams = params
    }

    private fun restoreIndependentMobileType(presentation: StackedMobilePresentation) {
        val textView = presentation.independentType ?: return
        val baselineView = presentation.savedIndependentView ?: textView
        baselineView.scaleX = 1f
        baselineView.scaleY = 1f
        presentation.savedIndependentTranslationY?.let { baselineView.translationY = it }
        presentation.savedIndependentMargins?.let { original ->
            applyHorizontalMargins(baselineView, original, 0, 0)
        }
        if (presentation.hasSavedIndependentTypeface) {
            baselineView.typeface = presentation.savedIndependentTypeface
        }
        presentation.savedIndependentView = null
        presentation.savedIndependentTypeface = null
        presentation.hasSavedIndependentTypeface = false
        presentation.savedIndependentTranslationY = null
        presentation.savedIndependentMargins = null
        val originalParent = presentation.savedIndependentParent
        if (originalParent != null && textView.parent !== originalParent) {
            (textView.parent as? ViewGroup)?.removeView(textView)
            textView.layoutParams = presentation.savedIndependentLayoutParams
            originalParent.addView(
                textView,
                presentation.savedIndependentIndex.coerceIn(0, originalParent.childCount),
            )
        }
        presentation.savedIndependentParent = null
        presentation.savedIndependentIndex = -1
        presentation.savedIndependentLayoutParams = null
    }

    private fun applyIndependentMobileTypeTypeface(presentation: StackedMobilePresentation) {
        val textView = presentation.independentType ?: return
        if (!presentation.hasSavedIndependentTypeface) return
        if (stackedMobilePreferences?.getBoolean(KEY_MOBILE_NETWORK_TYPE_BOLD, false) == true) {
            textView.setTypeface(presentation.savedIndependentTypeface, Typeface.BOLD)
        } else {
            textView.typeface = presentation.savedIndependentTypeface
        }
    }

    private fun applyIndependentMobileType(
        presentation: StackedMobilePresentation,
        showOnThisRoot: Boolean,
    ) {
        val textView = presentation.independentType ?: return
        val group = presentation.mobileGroup ?: return
        val signalContainer = presentation.mobileSignalContainer
        val mode = stackedMobilePreferences?.getInt(mobileNetworkTypeModeKey, 0)
            ?.coerceIn(0, 2) ?: 0
        val position = stackedMobilePreferences?.getInt(KEY_MOBILE_NETWORK_TYPE_POSITION, 0)?.coerceIn(0, 1) ?: 0
        val displayLogic = stackedMobilePreferences
            ?.getInt(KEY_MOBILE_NETWORK_TYPE_DISPLAY_LOGIC, 0)
            ?.coerceIn(0, 1) ?: 0
        val typeSubscriptionId = presentation.subscriptionId
        val shouldShow = mode == 1 && showOnThisRoot &&
            (displayLogic == 0 || isUsingMobileData(presentation.root.context, typeSubscriptionId))

        if (mode == 1) {
            if (presentation.savedIndependentView !== textView) {
                restoreIndependentMobileType(presentation)
                presentation.savedIndependentView = textView
                presentation.savedIndependentTypeface = textView.typeface
                presentation.hasSavedIndependentTypeface = true
                presentation.savedIndependentTranslationY = textView.translationY
                presentation.savedIndependentMargins = captureHorizontalMargins(textView)
            }
            if (textView.parent !== group) {
                presentation.savedIndependentParent = textView.parent as? ViewGroup
                presentation.savedIndependentIndex = presentation.savedIndependentParent
                    ?.indexOfChild(textView) ?: -1
                presentation.savedIndependentLayoutParams = textView.layoutParams
                (textView.parent as? ViewGroup)?.removeView(textView)
                val containerIndex = signalContainer?.let(group::indexOfChild) ?: -1
                val insertIndex = if (containerIndex >= 0) containerIndex else group.childCount
                group.addView(textView, insertIndex)
            }
            val baseTranslationY = presentation.savedIndependentTranslationY ?: 0f
            val density = textView.resources.displayMetrics.density
            val scale = stackedMobilePreferences
                ?.getFloat(KEY_MOBILE_NETWORK_TYPE_SCALE, 1f)
                ?.coerceIn(0.1f, 3f) ?: 1f
            val verticalOffset = stackedMobilePreferences
                ?.getFloat(KEY_MOBILE_NETWORK_TYPE_VERTICAL_OFFSET, 0f)
                ?.coerceIn(-8f, 8f) ?: 0f
            val leftMargin = stackedMobilePreferences
                ?.getFloat(KEY_MOBILE_NETWORK_TYPE_LEFT_MARGIN, 0f)
                ?.coerceIn(-8f, 8f) ?: 0f
            val rightMargin = stackedMobilePreferences
                ?.getFloat(KEY_MOBILE_NETWORK_TYPE_RIGHT_MARGIN, 0f)
                ?.coerceIn(-8f, 8f) ?: 0f
            textView.scaleX = scale
            textView.scaleY = scale
            textView.translationY = baseTranslationY + verticalOffset * density
            applyIndependentMobileTypeTypeface(presentation)
            applyHorizontalMargins(
                textView,
                presentation.savedIndependentMargins,
                (leftMargin * density).roundToInt(),
                (rightMargin * density).roundToInt(),
            )
        } else {
            restoreIndependentMobileType(presentation)
        }

        if (mode == 1 && signalContainer != null) {
            val containerIndex = group.indexOfChild(signalContainer)
            if (containerIndex >= 0) {
                val targetIndex = containerIndex + if (position == 0) 0 else 1
                if (group.indexOfChild(textView) != targetIndex) {
                    group.removeView(textView)
                    val currentContainerIndex = group.indexOfChild(signalContainer)
                    if (currentContainerIndex >= 0) {
                        group.addView(
                            textView,
                            (currentContainerIndex + if (position == 0) 0 else 1)
                                .coerceIn(0, group.childCount),
                        )
                    } else {
                        group.addView(textView)
                    }
                }
            }
        }

        when (mode) {
            1 -> {
                val sourceValue = readCurrentFlowValue(presentation.networkTypeSource)
                val realType = sourceValue?.toString().orEmpty().ifBlank {
                    synchronized(stackedMobileSignalLock) {
                        stackedMobileNetworkTypes[typeSubscriptionId].orEmpty()
                    }
                }.ifBlank {
                    presentation.networkTypeView?.text?.toString().orEmpty()
                }
                val customText = stackedMobilePreferences
                    ?.getString(KEY_MOBILE_NETWORK_TYPE_CUSTOM_TEXT, "")
                    .orEmpty()
                val displayText = customText.ifBlank { realType }
                stackedMobileApplying.set(true)
                try {
                    textView.text = formatIndependentMobileType(
                        displayText,
                        realType,
                        stackedMobilePreferences?.getBoolean(KEY_MOBILE_NETWORK_TYPE_SHRINK_5GA_A, false) == true,
                    )
                } finally {
                    stackedMobileApplying.remove()
                }
                applyIndependentMobileTypeTypeface(presentation)
                stackedMobileApplying.set(true)
                try {
                    textView.setTextColor(resolveMobileSignalColor(presentation))
                } finally {
                    stackedMobileApplying.remove()
                }
                setStackedMobileViewVisibility(
                    textView,
                    if (shouldShow && displayText.isNotEmpty()) View.VISIBLE else View.GONE,
                )
            }
            2 -> setStackedMobileViewVisibility(textView, View.GONE)
            else -> if (textView.tag == INDEPENDENT_MOBILE_TYPE_TAG) {
                setStackedMobileViewVisibility(textView, View.GONE)
            }
        }
    }

    private fun formatIndependentMobileType(
        displayText: String,
        realType: String,
        shrink5gaA: Boolean,
    ): CharSequence {
        if (!shrink5gaA || !realType.equals("5GA", ignoreCase = true) || !displayText.endsWith("A")) {
            return displayText
        }
        return SpannableString(displayText).apply {
            setSpan(
                RelativeSizeSpan(0.5f),
                length - 1,
                length,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
            )
        }
    }

    /** Matches the mobile data state used by SystemUI's MobileState. */
    private fun isUsingMobileData(context: Context, subscriptionId: Int): Boolean {
        val cached = synchronized(stackedMobileSignalLock) {
            stackedMobileSubscriptions[subscriptionId]
        }
        if (cached?.dataSim != null && cached.dataConnected != null && cached.isDefault != null) {
            return cached.isDefault && cached.dataSim && cached.dataConnected
        }

        val airplaneMode = runCatching {
            Settings.Global.getInt(
                context.contentResolver,
                Settings.Global.AIRPLANE_MODE_ON,
                0,
            ) != 0
        }.getOrDefault(false)
        if (airplaneMode) return false
        if (subscriptionId != SubscriptionManager.getDefaultDataSubscriptionId()) {
            return false
        }
        val connectivity = context.getSystemService(Context.CONNECTIVITY_SERVICE)
            as? ConnectivityManager ?: return false
        val network = connectivity.activeNetwork ?: return false
        val capabilities = connectivity.getNetworkCapabilities(network) ?: return false
        return capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
    }

    private fun resolveSystemUiDimenPx(resources: Resources, name: String, fallbackPx: Int): Int {
        val id = runCatching { resources.getIdentifier(name, "dimen", systemUiPackageName) }.getOrDefault(0)
        return if (id != 0) {
            runCatching { resources.getDimensionPixelSize(id) }.getOrDefault(fallbackPx)
        } else {
            fallbackPx
        }
    }

    private fun updateMobileTypeDrawableSize(drawable: Drawable, targetSizePx: Int): Boolean {
        val currentSize = (readInheritedField(drawable, "mMobileTypeSize") as? Number)?.toInt() ?: return false
        if (currentSize == targetSizePx) return false
        val textPaint = readInheritedField(drawable, "mMobileTypeTextPaint") as? Paint ?: return false
        val plusPaint = readInheritedField(drawable, "mMobileTypePlusPaint") as? Paint ?: return false
        val measureMethod = runCatching { drawable.javaClass.getMethod("measure") }.getOrNull() ?: return false
        val sizeField = runCatching {
            drawable.javaClass.getDeclaredField("mMobileTypeSize").apply { isAccessible = true }
        }.getOrNull() ?: return false
        // MobileTypeDrawable.measure() rewrites "5G++" to "5G" and sets mShowMobileTypeDoublePlus = true.
        // Calling measure() again clears that flag unless we restore "5G++" first.
        val isDoublePlus = readInheritedField(drawable, "mShowMobileTypeDoublePlus") == true
        val mobileType = readInheritedField(drawable, "mMobileType") as? String
        if (isDoublePlus && mobileType == "5G") {
            runCatching {
                drawable.javaClass.getDeclaredField("mMobileType").apply { isAccessible = true }
                    .set(drawable, "5G++")
            }
        }
        return runCatching {
            sizeField.setInt(drawable, targetSizePx)
            textPaint.textSize = targetSizePx.toFloat()
            plusPaint.textSize = targetSizePx * 0.83f
            measureMethod.invoke(drawable)
            true
        }.getOrDefault(false)
    }

    private fun anchorSystemMobileTypeToDualSignal(
        presentation: StackedMobilePresentation,
        systemMode: Boolean,
    ) {
        val mobileType = presentation.systemMobileType ?: return
        val dualContainer = presentation.dualContainer ?: return
        val params = mobileType.layoutParams ?: return
        val marginParams = params as? ViewGroup.MarginLayoutParams
        var changed = false
        if (presentation.savedSystemMobileTypeEndToStart == null) {
            presentation.savedSystemMobileTypeEndToStart = getLayoutParamInt(params, "endToStart")
            presentation.savedSystemMobileTypeTopToTop = getLayoutParamInt(params, "topToTop")
        }
        if (getLayoutParamInt(params, "endToStart") != dualContainer.id) {
            setLayoutParamInt(params, "endToStart", dualContainer.id)
            changed = true
        }
        if (getLayoutParamInt(params, "topToTop") != dualContainer.id) {
            setLayoutParamInt(params, "topToTop", dualContainer.id)
            changed = true
        }
        val drawable = mobileType.drawable
        if (drawable != null) {
            val res = mobileType.context.applicationContext?.resources ?: mobileType.resources
            val density = res.displayMetrics.density
            val targetTextSize = if (systemMode) {
                resolveSystemUiDimenPx(res, "stacked_mobile_type_size", (6f * density).roundToInt())
            } else {
                resolveSystemUiDimenPx(res, "statusbar_signal_size", (7.16f * density).roundToInt())
            }
            if (updateMobileTypeDrawableSize(drawable, targetTextSize)) {
                changed = true
            }
            val intrinsicWidth = drawable.intrinsicWidth
            val height = (readInheritedField(drawable, "mHeight") as? Number)?.toInt()
                ?: drawable.intrinsicHeight
            if (intrinsicWidth > 0 && height > 0) {
                val halfToTop = resolveSystemUiDimenPx(
                    res,
                    "status_bar_mobile_type_half_to_top_distance",
                    (4.8f * density).roundToInt(),
                )
                val topMargin = halfToTop - (height / 2)
                val marginEnd = if (systemMode) {
                    val endOffset = resolveSystemUiDimenPx(
                        res,
                        "stacked_mobile_type_end_offset",
                        (1f * density).roundToInt(),
                    )
                    (-intrinsicWidth / 2) - endOffset
                } else {
                    val halfMarginEndOffset = resolveSystemUiDimenPx(
                        res,
                        "status_bar_mobile_type_half_margin_end_offset",
                        (-1.8f * density).roundToInt(),
                    )
                    val availableHalfOffset = resolveSystemUiDimenPx(
                        res,
                        "status_bar_mobile_type_available_half_offset",
                        (-10.7f * density).roundToInt(),
                    )
                    maxOf(-(intrinsicWidth / 2) + halfMarginEndOffset, availableHalfOffset)
                }
                if (params.width != intrinsicWidth) {
                    params.width = intrinsicWidth
                    changed = true
                }
                if (params.height != height) {
                    params.height = height
                    changed = true
                }
                if (marginParams != null) {
                    if (marginParams.topMargin != topMargin) {
                        marginParams.topMargin = topMargin
                        changed = true
                    }
                    if (marginParams.marginEnd != marginEnd) {
                        marginParams.setMarginEnd(marginEnd)
                        changed = true
                    }
                }
            }
        }
        if (changed) {
            mobileType.layoutParams = params
        }
    }

    private fun restoreSystemMobileType(presentation: StackedMobilePresentation) {
        val mobileType = presentation.systemMobileType
        val params = mobileType?.layoutParams
        if (mobileType != null && params != null) {
            val marginParams = params as? ViewGroup.MarginLayoutParams
            var changed = false
            val targetEndToStart = presentation.savedSystemMobileTypeEndToStart ?: presentation.signal.id
            val targetTopToTop = presentation.savedSystemMobileTypeTopToTop ?: presentation.signal.id
            if (getLayoutParamInt(params, "endToStart") != targetEndToStart) {
                setLayoutParamInt(params, "endToStart", targetEndToStart)
                changed = true
            }
            if (getLayoutParamInt(params, "topToTop") != targetTopToTop) {
                setLayoutParamInt(params, "topToTop", targetTopToTop)
                changed = true
            }
            val drawable = mobileType.drawable
            if (drawable != null) {
                val res = mobileType.context.applicationContext?.resources ?: mobileType.resources
                val density = res.displayMetrics.density
                val stockTextSize = resolveSystemUiDimenPx(
                    res,
                    "statusbar_signal_size",
                    (7.16f * density).roundToInt(),
                )
                if (updateMobileTypeDrawableSize(drawable, stockTextSize)) {
                    changed = true
                }
                val intrinsicWidth = drawable.intrinsicWidth
                val height = (readInheritedField(drawable, "mHeight") as? Number)?.toInt()
                    ?: drawable.intrinsicHeight
                if (intrinsicWidth > 0 && height > 0) {
                    val halfToTop = resolveSystemUiDimenPx(
                        res,
                        "status_bar_mobile_type_half_to_top_distance",
                        (4.8f * density).roundToInt(),
                    )
                    val halfMarginEndOffset = resolveSystemUiDimenPx(
                        res,
                        "status_bar_mobile_type_half_margin_end_offset",
                        (-1.8f * density).roundToInt(),
                    )
                    val availableHalfOffset = resolveSystemUiDimenPx(
                        res,
                        "status_bar_mobile_type_available_half_offset",
                        (-10.7f * density).roundToInt(),
                    )
                    val topMargin = halfToTop - (height / 2)
                    val marginEnd = maxOf(-(intrinsicWidth / 2) + halfMarginEndOffset, availableHalfOffset)
                    if (params.width != intrinsicWidth) {
                        params.width = intrinsicWidth
                        changed = true
                    }
                    if (params.height != height) {
                        params.height = height
                        changed = true
                    }
                    if (marginParams != null) {
                        if (marginParams.topMargin != topMargin) {
                            marginParams.topMargin = topMargin
                            changed = true
                        }
                        if (marginParams.marginEnd != marginEnd) {
                            marginParams.setMarginEnd(marginEnd)
                            changed = true
                        }
                    }
                }
            }
            if (changed) {
                mobileType.layoutParams = params
            }
        }
        presentation.savedSystemMobileTypeEndToStart = null
        presentation.savedSystemMobileTypeTopToTop = null
    }

    private fun anchorSystemMobileInOutToDualSignal(presentation: StackedMobilePresentation) {
        val inOut = presentation.systemMobileInOut ?: return
        val dualContainer = presentation.dualContainer ?: return
        val params = inOut.layoutParams ?: return
        if (presentation.savedSystemMobileInOutEndToStart == null) {
            presentation.savedSystemMobileInOutEndToStart = getLayoutParamInt(params, "endToStart")
            presentation.savedSystemMobileInOutTopToTop = getLayoutParamInt(params, "topToTop")
            presentation.savedSystemMobileInOutBottomToBottom = getLayoutParamInt(params, "bottomToBottom")
        }
        var changed = false
        if (getLayoutParamInt(params, "endToStart") != dualContainer.id) {
            setLayoutParamInt(params, "endToStart", dualContainer.id)
            changed = true
        }
        if (getLayoutParamInt(params, "topToTop") != dualContainer.id) {
            setLayoutParamInt(params, "topToTop", dualContainer.id)
            changed = true
        }
        if (getLayoutParamInt(params, "bottomToBottom") != dualContainer.id) {
            setLayoutParamInt(params, "bottomToBottom", dualContainer.id)
            changed = true
        }
        if (changed) {
            inOut.layoutParams = params
        }
    }

    private fun restoreSystemMobileInOut(presentation: StackedMobilePresentation) {
        val inOut = presentation.systemMobileInOut
        val params = inOut?.layoutParams
        if (inOut != null && params != null) {
            var changed = false
            val targetEndToStart = presentation.savedSystemMobileInOutEndToStart ?: presentation.signal.id
            val targetTopToTop = presentation.savedSystemMobileInOutTopToTop ?: presentation.signal.id
            val targetBottomToBottom = presentation.savedSystemMobileInOutBottomToBottom ?: presentation.signal.id
            if (getLayoutParamInt(params, "endToStart") != targetEndToStart) {
                setLayoutParamInt(params, "endToStart", targetEndToStart)
                changed = true
            }
            if (getLayoutParamInt(params, "topToTop") != targetTopToTop) {
                setLayoutParamInt(params, "topToTop", targetTopToTop)
                changed = true
            }
            if (getLayoutParamInt(params, "bottomToBottom") != targetBottomToBottom) {
                setLayoutParamInt(params, "bottomToBottom", targetBottomToBottom)
                changed = true
            }
            if (changed) {
                inOut.layoutParams = params
            }
        }
        presentation.savedSystemMobileInOutEndToStart = null
        presentation.savedSystemMobileInOutTopToTop = null
        presentation.savedSystemMobileInOutBottomToBottom = null
    }

    private fun readCurrentFlowValue(flow: Any?): Any? = flow?.let {
        runCatching {
            it.javaClass.methods.firstOrNull { method ->
                method.name == "getValue" && method.parameterCount == 0
            }?.invoke(it)
        }.getOrNull() ?: readInheritedField(it, "value")
    }

    internal val hasStackedMobilePresentations: Boolean
        get() = stackedMobileHasPresentations

    private fun ensureStackedMobileGlobalViewHooks(enabled: () -> Boolean) {
        synchronized(stackedMobileSignalLock) {
            if (stackedMobileGlobalViewHooksInstalled) return
            stackedMobileGlobalViewHooksInstalled = true
        }
        runCatching {
            module.hook(ImageView::class.java.getMethod("setImageDrawable", Drawable::class.java))
                .setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("status-bar:stacked-mobile-drawable")
                .intercept { chain ->
                    val result = chain.proceed()
                    if (!hasStackedMobilePresentations) return@intercept result
                    val view = chain.thisObject as? ImageView
                    if (view != null && isStackedMobilePresentationSignal(view)) {
                        refreshStackedMobilePresentations(enabled)
                    }
                    result
                }
            module.hook(ImageView::class.java.getMethod("setImageResource", Int::class.javaPrimitiveType))
                .setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("status-bar:stacked-mobile-resource")
                .intercept { chain ->
                    val result = chain.proceed()
                    if (!hasStackedMobilePresentations) return@intercept result
                    val view = chain.thisObject as? ImageView
                    if (view != null && isStackedMobilePresentationSignal(view)) {
                        refreshStackedMobilePresentations(enabled)
                    }
                    result
                }
            module.hook(ImageView::class.java.getMethod("setImageTintList", ColorStateList::class.java))
                .setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("status-bar:stacked-mobile-tint")
                .intercept { chain ->
                    val result = chain.proceed()
                    if (!hasStackedMobilePresentations) return@intercept result
                    (chain.thisObject as? ImageView)?.let { view ->
                        refreshStackedMobilePresentationForView(view, enabled)
                    }
                    result
                }
            ImageView::class.java.methods
                .filter { it.name == "setColorFilter" }
                .distinctBy { method -> method.parameterTypes.toList() }
                .forEachIndexed { index, method ->
                    module.hook(method)
                        .setExceptionMode(ExceptionMode.PROTECTIVE)
                        .setId("status-bar:stacked-mobile-color-filter-$index")
                        .intercept { chain ->
                            val result = chain.proceed()
                            if (!hasStackedMobilePresentations) return@intercept result
                            (chain.thisObject as? ImageView)?.let { view ->
                                refreshStackedMobilePresentationForView(view, enabled)
                            }
                            result
                        }
                }
            ImageView::class.java.methods
                .firstOrNull { it.name == "clearColorFilter" && it.parameterCount == 0 }
                ?.let { method ->
                    module.hook(method)
                        .setExceptionMode(ExceptionMode.PROTECTIVE)
                        .setId("status-bar:stacked-mobile-clear-color-filter")
                        .intercept { chain ->
                            val result = chain.proceed()
                            if (!hasStackedMobilePresentations) return@intercept result
                            (chain.thisObject as? ImageView)?.let { view ->
                                refreshStackedMobilePresentationForView(view, enabled)
                            }
                            result
                        }
                }
            module.hook(View::class.java.getMethod("refreshDrawableState"))
                .setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("status-bar:stacked-mobile-drawable-state")
                .intercept { chain ->
                    val result = chain.proceed()
                    if (!hasStackedMobilePresentations) return@intercept result
                    (chain.thisObject as? ImageView)?.let { view ->
                        refreshStackedMobilePresentationForView(view, enabled)
                    }
                    result
                }
        }.onFailure { error ->
            btm.m.os4.systemuihook.HookModuleLogger.log(module, Log.WARN, logTag, "Stacked mobile drawable hooks unavailable", error)
        }
        runCatching {
            module.hook(TextView::class.java.getMethod("setText", CharSequence::class.java))
                .setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("status-bar:mobile-network-type-text")
                .intercept { chain ->
                    val result = chain.proceed()
                    if (!hasStackedMobilePresentations) return@intercept result
                    val sourceView = chain.thisObject as? TextView
                    if (sourceView != null && sourceView.tag != INDEPENDENT_MOBILE_TYPE_TAG &&
                        stackedMobileApplying.get() != true
                    ) {
                        val presentation = synchronized(stackedMobileSignalLock) {
                            stackedMobilePresentations.values.firstOrNull {
                                it.networkTypeView === sourceView
                            }
                        }
                        if (presentation != null) {
                            refreshStackedMobilePresentations(enabled)
                        }
                    }
                    result
                }
        }.onFailure { error ->
            btm.m.os4.systemuihook.HookModuleLogger.log(module, Log.DEBUG, logTag, "Mobile network type text hook unavailable", error)
        }
        runCatching {
            TextView::class.java.methods
                .filter { it.name == "setTextColor" }
                .distinctBy { method -> method.parameterTypes.toList() }
                .forEachIndexed { index, method ->
                    module.hook(method)
                        .setExceptionMode(ExceptionMode.PROTECTIVE)
                        .setId("status-bar:independent-mobile-type-color-$index")
                        .intercept { chain ->
                            val result = chain.proceed()
                            if (!hasStackedMobilePresentations) return@intercept result
                            val sourceView = chain.thisObject as? TextView
                            if (sourceView != null && stackedMobileApplying.get() != true) {
                                val presentation = synchronized(stackedMobileSignalLock) {
                                    stackedMobilePresentations.values.firstOrNull {
                                        it.networkTypeView === sourceView
                                    }?.also {
                                        it.nativeTextColor = sourceView.currentTextColor
                                    }
                                }
                                if (presentation != null) {
                                    scheduleStackedMobilePresentationRefresh(presentation, enabled)
                                }
                            }
                            result
                        }
                }
        }.onFailure { error ->
            btm.m.os4.systemuihook.HookModuleLogger.log(module, Log.DEBUG, logTag, "Independent mobile network type color hook unavailable", error)
        }
    }

    private fun registerStackedMobilePresentation(root: ViewGroup, enabled: () -> Boolean) {
        val signal = findViewByEntryName(root, "mobile_signal") as? ImageView ?: return
        val subscriptionId = invokeInt(root, "getSubId")
            ?: (readInstanceField(root, "subId") as? Number)?.toInt()
            ?: return
        if (subscriptionId < 0) return
        ensureStackedMobileGlobalViewHooks(enabled)
        val presentation = synchronized(stackedMobileSignalLock) {
            stackedMobilePresentations[root]?.also {
                it.signal = signal
                it.subscriptionId = subscriptionId
            } ?: StackedMobilePresentation(root, signal, subscriptionId).also {
                stackedMobilePresentations[root] = it
            }
        }
        stackedMobileHasPresentations = true
        registerMobileNetworkStateCallback(root.context, enabled)
        captureMobileSignalLayout(presentation)
        enforceSystemMobileSignalVisibility(presentation)
        if (stackedMobilePreferences?.getInt(mobileNetworkTypeModeKey, 0) == 1) {
            ensureIndependentMobileType(presentation)
        }
        if (!presentation.attachListenerInstalled) {
            root.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(view: View) {
                    refreshStackedMobilePresentations(enabled)
                }

                override fun onViewDetachedFromWindow(view: View) {
                    refreshStackedMobilePresentations(enabled)
                }
            })
            presentation.attachListenerInstalled = true
        }
        requestStackedMobileParentLayout(root)
    }

    private fun registerMobileNetworkStateCallback(
        context: Context,
        enabled: () -> Boolean,
    ) {
        synchronized(stackedMobileSignalLock) {
            if (stackedMobileNetworkCallbackRegistered) return
            val connectivity = context.getSystemService(Context.CONNECTIVITY_SERVICE)
                as? ConnectivityManager ?: return
            val callback = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    refreshStackedMobilePresentations(enabled)
                }

                override fun onLost(network: Network) {
                    refreshStackedMobilePresentations(enabled)
                }

                override fun onCapabilitiesChanged(
                    network: Network,
                    networkCapabilities: NetworkCapabilities,
                ) {
                    refreshStackedMobilePresentations(enabled)
                }
            }
            runCatching {
                connectivity.registerDefaultNetworkCallback(callback)
                stackedMobileNetworkCallbackRegistered = true
            }.onFailure { error ->
                btm.m.os4.systemuihook.HookModuleLogger.log(module, Log.DEBUG, logTag, "Mobile network state callback unavailable", error)
            }
        }
    }

    private fun isStackedMobilePresentationSignal(view: ImageView): Boolean {
        if (!hasStackedMobilePresentations || stackedMobileApplying.get() == true) return false
        return synchronized(stackedMobileSignalLock) {
            stackedMobilePresentations.values.any { it.signal === view }
        }
    }

    fun isIndependentMobileTypeView(view: View?): Boolean {
        if (view == null || !hasStackedMobilePresentations) return false
        return synchronized(stackedMobileSignalLock) {
            stackedMobilePresentations.values.any { it.independentType === view }
        }
    }

    private fun enforceSystemMobileSignalVisibility(presentation: StackedMobilePresentation) {
        val mode = stackedMobilePreferences
            ?.getInt(KEY_MOBILE_SIGNAL_HIDE_MODE, 0)
            ?.coerceIn(0, 2) ?: 0
        if (mode == 0) return
        val target = presentation.mobileSignalContainer ?: presentation.signal
        if (shouldHideSystemMobileSignal(target, mode)) {
            // The binder may have made the container visible before the presentation was
            // registered. Apply the setting once so the first state update is not required.
            target.visibility = View.GONE
        }
    }

    fun shouldHideSystemMobileSignal(view: View?, configuredMode: Int): Boolean {
        if (view != null) {
            val hostPresentation = synchronized(stackedMobileSignalLock) {
                stackedMobilePresentations.values.firstOrNull { presentation ->
                    presentation.dualContainer != null &&
                        presentation.dualContainer?.visibility == View.VISIBLE &&
                        (presentation.signal === view || presentation.mobileSignalContainer === view)
                }
            }
            if (hostPresentation != null) {
                if (view === hostPresentation.signal && isDualMobileSignalReady(hostPresentation)) {
                    return true
                }
                if (view === hostPresentation.mobileSignalContainer) {
                    return false
                }
            }
        }
        if (view != null &&
            stackedMobilePreferences?.let(::isSystemStackedSignalSelected) == true &&
            !isSystemStackedStyleActive(view.context)
        ) {
            // User explicitly selected side-by-side in System Settings -> Dual-SIM signal style.
            return false
        }
        val mode = configuredMode.coerceIn(0, 2)
        if (mode == 0 || view == null) return false
        val presentation = synchronized(stackedMobileSignalLock) {
            stackedMobilePresentations.values.firstOrNull { presentation ->
                presentation.signal === view || isDescendantOf(view, presentation.root)
            }
        } ?: return mode == 2
        if (mode == 2) return true
        val cachedDataSim = synchronized(stackedMobileSignalLock) {
            stackedMobileSubscriptions[presentation.subscriptionId]?.dataSim
        }
        val dataSim = resolveDataSim(presentation.subscriptionId, cachedDataSim)
        // If SystemUI has not reported the state for this subscription yet, keep the
        // icon visible instead of hiding the wrong SIM during initialization.
        return dataSim == false
    }

    private fun isDescendantOf(view: View, root: ViewGroup): Boolean {
        var current: View? = view
        while (current != null) {
            if (current === root) return true
            current = current.parent as? View
        }
        return false
    }

    fun isStackedSecondaryMobileRoot(view: View?): Boolean {
        if (view == null || !hasStackedMobilePresentations) return false
        return synchronized(stackedMobileSignalLock) {
            stackedMobilePresentations.values.any {
                it.root === view && it.rootHiddenByStacked
            }
        }
    }

    private fun refreshStackedMobilePresentations(enabled: () -> Boolean) {
        if (!hasStackedMobilePresentations) return
        val presentations = synchronized(stackedMobileSignalLock) {
            stackedMobilePresentations.values.toList()
        }
        presentations.forEach { scheduleStackedMobilePresentationRefresh(it, enabled) }
    }

    private fun refreshStackedMobilePresentationForView(view: ImageView, enabled: () -> Boolean) {
        if (!hasStackedMobilePresentations) return
        val presentation = synchronized(stackedMobileSignalLock) {
            stackedMobilePresentations.values.firstOrNull { it.signal === view }
        } ?: return
        scheduleStackedMobilePresentationRefresh(presentation, enabled)
    }

    /**
     * Binder callbacks run before their status-bar root joins the window.  Posting from that
     * phase is not reliable: a View can discard the callback before it is attached.  The attach
     * listener registered above performs the first render; this helper only schedules work for
     * roots that can receive it and coalesces later signal updates to one callback per root.
     */
    private fun scheduleStackedMobilePresentationRefresh(
        presentation: StackedMobilePresentation,
        enabled: () -> Boolean,
    ) {
        if (!presentation.root.isAttachedToWindow) return
        val shouldPost = synchronized(stackedMobileSignalLock) {
            if (presentation.refreshPending) false else {
                presentation.refreshPending = true
                true
            }
        }
        if (!shouldPost) return
        presentation.root.post {
            try {
                applyStackedMobilePresentation(presentation, enabled())
            } finally {
                synchronized(stackedMobileSignalLock) { presentation.refreshPending = false }
            }
        }
    }

    private fun applyStackedMobilePresentation(presentation: StackedMobilePresentation, enabled: Boolean) {
        if (!presentation.root.isAttachedToWindow) return
        val systemMode = stackedMobilePreferences?.let(::isSystemStackedSignalSelected) == true
        if (systemMode) {
            ensureSystemStackedStyleObserver(presentation.root.context.applicationContext) {
                stackedMobilePreferences?.getBoolean(KEY_STACKED_MOBILE_SIGNAL_ENABLED, false) == true
            }
        }
        val systemStyleActive = if (systemMode) {
            isSystemStackedStyleActive(presentation.root.context)
        } else {
            true
        }
        // SystemUI binds the stock type drawable to its own subscription. Keep that
        // entire root for the upper row so the binder also owns subsequent type changes.
        val rows = if (enabled && systemStyleActive) {
            val siblingRows = stackedMobileRenderOrder(presentation.root)
            if (siblingRows.size >= 2) siblingRows else emptyList()
        } else emptyList()
        val useStacked = rows.size >= 2
        val isHost = useStacked && rows.first().first == presentation.subscriptionId
        val mobileNetworkTypeMode = stackedMobilePreferences
            ?.getInt(mobileNetworkTypeModeKey, 0)
            ?.coerceIn(0, 2) ?: 0
        if (!useStacked || mobileNetworkTypeMode != 0) {
            restoreSystemMobileType(presentation)
        }
        if (!useStacked || !isHost) {
            restoreSystemMobileInOut(presentation)
        }
        applyIndependentMobileType(presentation, !useStacked || isHost)
        if (!useStacked) {
            restoreSecondaryMobileRoot(presentation)
            if (presentation.dualContainer != null) restoreDualMobileSignal(presentation)
            return
        }

        if (!isHost) {
            if (presentation.dualContainer != null) restoreDualMobileSignal(presentation)
            hideSecondaryMobileRoot(presentation)
            return
        }
        restoreSecondaryMobileRoot(presentation)
        val upperSubscription = rows[0].second
        val lowerSubscription = rows[1].second
        // Binder timing differs between HyperOS builds.  Re-check the hierarchy here because
        // this render can happen after a previously incomplete inflation pass.
        ensureDualMobileSignal(presentation)
        val dualContainer = presentation.dualContainer ?: run {
            restoreDualMobileSignal(presentation)
            return
        }
        val dualSignal = presentation.dualSignal ?: run {
            restoreDualMobileSignal(presentation)
            return
        }
        if (presentation.savedDualMargins == null) {
            presentation.savedDualTranslationY = dualContainer.translationY
            presentation.savedDualMargins = captureHorizontalMargins(dualContainer)
        }
        updateDualMobileSignalLayout(presentation)
        val density = dualContainer.resources.displayMetrics.density
        if (systemMode) {
            dualContainer.scaleX = 1f
            dualContainer.scaleY = 1f
            dualContainer.translationY = presentation.savedDualTranslationY ?: 0f
            applyHorizontalMargins(dualContainer, presentation.savedDualMargins, 0, 0)
        } else {
            val scale = stackedMobilePreferences
                ?.getFloat(KEY_STACKED_MOBILE_SIGNAL_SCALE, 1f)
                ?.coerceIn(0.1f, 3f) ?: 1f
            val verticalOffset = stackedMobilePreferences
                ?.getFloat(KEY_STACKED_MOBILE_SIGNAL_VERTICAL_OFFSET, 0f)
                ?.coerceIn(-8f, 8f) ?: 0f
            val leftMargin = stackedMobilePreferences
                ?.getFloat(KEY_STACKED_MOBILE_SIGNAL_LEFT_MARGIN, 0f)
                ?.coerceIn(-8f, 8f) ?: 0f
            val rightMargin = stackedMobilePreferences
                ?.getFloat(KEY_STACKED_MOBILE_SIGNAL_RIGHT_MARGIN, 0f)
                ?.coerceIn(-8f, 8f) ?: 0f
            dualContainer.scaleX = 1.06f * scale
            dualContainer.scaleY = scale
            dualContainer.translationY =
                (presentation.savedDualTranslationY ?: 0f) + verticalOffset * density
            applyHorizontalMargins(
                dualContainer,
                presentation.savedDualMargins,
                (leftMargin * density).roundToInt(),
                (rightMargin * density).roundToInt(),
            )
        }
        val nativeColor = resolveNativeMobileSignalColor(presentation)
        val sourceTint = nativeColor?.let { ColorStateList.valueOf(it) }
            ?: presentation.signal.imageTintList
            ?: resolveDrawableTintList(presentation.signal.drawable)
            ?: ColorStateList.valueOf(resolveMobileSignalColor(presentation))
        val sourceColorFilter = if (nativeColor == null) {
            resolveMobileSignalColorFilter(presentation.signal)
        } else null
        val drawable: Drawable = if (systemMode) {
            SystemOs4100StackedSignalDrawable(
                primaryLevel = upperSubscription.signalLevel,
                secondaryLevel = lowerSubscription.signalLevel,
                primaryInService = upperSubscription.inService,
                secondaryInService = lowerSubscription.inService,
            )
        } else {
            val cornerSettings = stackedMobilePreferences?.let(::readStackedMobileCornerSettings)
            StackedMobileDrawable(
                if (upperSubscription.inService) upperSubscription.signalLevel else 0,
                if (lowerSubscription.inService) lowerSubscription.signalLevel else 0,
                cornerSettings?.takeIf { it.enabled }?.radiusDp?.times(density),
            )
        }
        dualSignal.setImageDrawable(
            drawable.apply {
                alpha = presentation.signal.imageAlpha
                setTintList(sourceTint)
                state = presentation.signal.drawableState
                sourceColorFilter?.let(::setColorFilter)
            },
        )
        if (mobileNetworkTypeMode == 0) {
            // SystemUI anchors mobile_type to mobile_signal.  The latter is GONE while the
            // merged glyph is active, so keep the stock network type anchored to its replacement.
            stackedMobileApplying.set(true)
            try {
                anchorSystemMobileTypeToDualSignal(presentation, systemMode)
            } finally {
                stackedMobileApplying.remove()
            }
        }
        anchorSystemMobileInOutToDualSignal(presentation)
        setDualMobileSignalVisibility(presentation, true)
    }

    private fun isSystemUiMobileRootVisible(presentation: StackedMobilePresentation): Boolean {
        val binding = presentation.mobileBinding
        if (binding != null) {
            val shouldBeVisible = runCatching {
                binding.javaClass.getMethod("getShouldIconBeVisible").invoke(binding) as? Boolean
            }.getOrNull()
            if (shouldBeVisible != null) return shouldBeVisible
        }
        val vm = presentation.miuiViewModel
        if (vm != null) {
            val visibleFlow = invokeNoArg(vm, "isVisible")
            val value = readCurrentFlowValue(visibleFlow)
            val first = readInheritedField(value, "first") as? Boolean
            if (first != null) return first
        }
        return presentation.rootHiddenByStacked || presentation.root.visibility == View.VISIBLE
    }

    private fun resolveLiveMobileSubscription(
        presentation: StackedMobilePresentation,
        cached: StackedMobileSubscription?,
    ): StackedMobileSubscription? {
        val interactor = presentation.originIconInteractor
        val liveInService = interactor?.let {
            readCurrentFlowValue(invokeNoArg(it, "isInService")) as? Boolean
        }
        val liveLevel = interactor?.let {
            val signalModel = readCurrentFlowValue(invokeNoArg(it, "getSignalLevelIcon"))
            val fromModel = (invokeNoArg(signalModel, "getLevel") as? Number)?.toInt()
                ?: (readInheritedField(signalModel, "level") as? Number)?.toInt()
            fromModel ?: (readCurrentFlowValue(readInheritedField(it, "cellularShownLevel")) as? Number)?.toInt()
        }?.coerceIn(0, 4)
        val liveDataConnected = interactor?.let {
            readCurrentFlowValue(invokeNoArg(it, "isDataConnected")) as? Boolean
        }
        val liveIsDefault = interactor?.let {
            readCurrentFlowValue(invokeNoArg(it, "getMobileIsDefault")) as? Boolean
        }
        if (cached == null && liveInService == null && liveLevel == null) {
            return null
        }
        val slot = cached?.slot ?: SubscriptionManager.getSlotIndex(presentation.subscriptionId).coerceAtLeast(0)
        val dataSim = resolveDataSim(presentation.subscriptionId, cached?.dataSim)
        return StackedMobileSubscription(
            slot = slot,
            dataSim = dataSim,
            dataConnected = liveDataConnected ?: cached?.dataConnected,
            isDefault = liveIsDefault ?: cached?.isDefault,
            signalLevel = liveLevel ?: cached?.signalLevel ?: 0,
            inService = liveInService ?: cached?.inService ?: true,
        )
    }

    private fun stackedMobileRenderOrder(root: ViewGroup): List<Pair<Int, StackedMobileSubscription>> {
        // Only merge siblings. A lockscreen or another display's root cannot host this icon.
        val siblings = synchronized(stackedMobileSignalLock) {
            stackedMobilePresentations.values
                .filter { it.root.isAttachedToWindow && it.root.parent === root.parent }
        }
        if (siblings.any { it.mobileSatelliteView?.visibility == View.VISIBLE }) {
            return emptyList()
        }
        val rows = siblings
            .filter(::isSystemUiMobileRootVisible)
            .distinctBy { it.subscriptionId }
            .mapNotNull { presentation ->
                val cached = synchronized(stackedMobileSignalLock) {
                    stackedMobileSubscriptions[presentation.subscriptionId]
                }
                resolveLiveMobileSubscription(presentation, cached)?.let { presentation.subscriptionId to it }
            }
        if (rows.size < 2) return emptyList()

        // Controller callbacks for the two SIMs arrive separately. Prefer the live ID
        // even on Wi-Fi, when neither cached state needs to be connected or default.
        val active = runCatching { SubscriptionManager.getActiveDataSubscriptionId() }.getOrNull()
        val dataId = active?.takeIf { id -> rows.any { it.first == id } }
            ?: runCatching { SubscriptionManager.getDefaultDataSubscriptionId() }.getOrNull()
        return rows.sortedWith(compareBy(
            { it.first != dataId },
            { it.second.dataSim != true },
            { it.second.slot },
            { it.first },
        ))
    }

    private fun ensureDualMobileSignal(presentation: StackedMobilePresentation) {
        captureMobileSignalLayout(presentation)
        val signalContainer = presentation.mobileSignalContainer ?: run {
            btm.m.os4.systemuihook.HookModuleLogger.log(module, Log.DEBUG, logTag, "Dual mobile signal container unavailable for subId=${presentation.subscriptionId}")
            return
        }
        val existing = signalContainer.findViewById<FrameLayout>(stackedMobileDualContainerId)
        val wasCreated = existing == null
        val dualContainer = existing ?: FrameLayout(signalContainer.context).apply {
            id = stackedMobileDualContainerId
            // The ROM's ConstraintLayout.LayoutParams copy constructor aliases mWidget.
            // Give addView plain margins so it creates a separate widget for the overlay.
            val source = presentation.signal.layoutParams
            val size = resolveDualMobileSignalSize(presentation.signal)
            layoutParams = when (source) {
                is ViewGroup.MarginLayoutParams -> ViewGroup.MarginLayoutParams(source).apply {
                    width = size
                    height = size
                }
                null -> ViewGroup.LayoutParams(size, size)
                else -> ViewGroup.LayoutParams(size, size)
            }
            addView(
                ImageView(context).apply {
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    adjustViewBounds = false
                    layoutParams = FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT,
                    )
                },
            )
        }.also { container ->
            // Insert at mobile_signal's index so mobile_type, inout arrows, roaming, and special 5G draw above it.
            val insertIndex = signalContainer.indexOfChild(presentation.signal).let { if (it >= 0) it else 0 }
            signalContainer.addView(container, insertIndex)
        }

        presentation.dualContainer = dualContainer
        presentation.dualSignal = dualContainer.getChildAt(0) as? ImageView ?: return
        configureDualMobileSignalConstraints(dualContainer)
        updateDualMobileSignalLayout(presentation)
        if (wasCreated) {
            // A posted task can run before the first measure when switching styles in place.
            dualContainer.addOnLayoutChangeListener(object : View.OnLayoutChangeListener {
                override fun onLayoutChange(
                    view: View, left: Int, top: Int, right: Int, bottom: Int,
                    oldLeft: Int, oldTop: Int, oldRight: Int, oldBottom: Int,
                ) {
                    if (right <= left || bottom <= top) return
                    view.removeOnLayoutChangeListener(this)
                    scheduleStackedMobilePresentationRefresh(presentation) {
                        stackedMobilePreferences?.getBoolean(KEY_STACKED_MOBILE_SIGNAL_ENABLED, false) == true
                    }
                }
            })
            btm.m.os4.systemuihook.HookModuleLogger.log(module,
                Log.DEBUG,
                logTag,
                "Added dual mobile signal container for subId=${presentation.subscriptionId}, " +
                    "parent=${signalContainer.javaClass.name}",
            )
        }
    }

    private fun resolveDualMobileSignalSize(signal: ImageView): Int {
        val res = signal.context.applicationContext?.resources ?: signal.resources
        val density = res.displayMetrics.density
        val dimenSize = resolveSystemUiDimenPx(res, "status_bar_icon_height", 0)
        if (dimenSize > 0) return dimenSize
        val layoutHeight = signal.layoutParams?.height ?: 0
        if (layoutHeight > 0) return layoutHeight
        val layoutWidth = signal.layoutParams?.width ?: 0
        if (layoutWidth > 0) return layoutWidth
        val measured = signal.width
        if (measured > 0) return measured
        if (signal.minimumWidth > 0) return signal.minimumWidth
        return (20f * density).roundToInt()
    }

    private fun updateDualMobileSignalLayout(presentation: StackedMobilePresentation) {
        val dualContainer = presentation.dualContainer ?: return
        val dualSignal = presentation.dualSignal ?: return
        val size = resolveDualMobileSignalSize(presentation.signal)
        dualContainer.layoutParams?.let { params ->
            if (params.width != size || params.height != size) {
                params.width = size
                params.height = size
                dualContainer.layoutParams = params
            }
        }
        dualSignal.layoutParams?.let { params ->
            if (params.width != ViewGroup.LayoutParams.MATCH_PARENT ||
                params.height != ViewGroup.LayoutParams.MATCH_PARENT
            ) {
                params.width = ViewGroup.LayoutParams.MATCH_PARENT
                params.height = ViewGroup.LayoutParams.MATCH_PARENT
                dualSignal.layoutParams = params
            }
        }
    }

    private fun configureDualMobileSignalConstraints(dualContainer: FrameLayout) {
        val params = dualContainer.layoutParams ?: return
        setLayoutParamInt(params, "endToEnd", 0)
        setLayoutParamInt(params, "startToStart", -1)
        setLayoutParamInt(params, "topToTop", 0)
        setLayoutParamInt(params, "bottomToBottom", 0)
        dualContainer.layoutParams = params
    }

    private fun getLayoutParamInt(params: ViewGroup.LayoutParams, name: String): Int? {
        var type: Class<*>? = params.javaClass
        while (type != null) {
            val field = runCatching { type.getDeclaredField(name) }.getOrNull()
            if (field != null) {
                return runCatching {
                    field.isAccessible = true
                    field.getInt(params)
                }.getOrNull()
            }
            type = type.superclass
        }
        return null
    }

    private fun setLayoutParamInt(params: ViewGroup.LayoutParams, name: String, value: Int) {
        var type: Class<*>? = params.javaClass
        while (type != null) {
            val field = runCatching { type.getDeclaredField(name) }.getOrNull()
            if (field != null) {
                runCatching {
                    field.isAccessible = true
                    field.setInt(params, value)
                }
                return
            }
            type = type.superclass
        }
    }

    private fun isDualMobileSignalReady(presentation: StackedMobilePresentation): Boolean {
        val dualContainer = presentation.dualContainer ?: return false
        return presentation.dualSignal?.drawable != null &&
            dualContainer.parent === presentation.mobileSignalContainer &&
            dualContainer.isAttachedToWindow &&
            dualContainer.width > 0 && dualContainer.height > 0
    }

    private fun setDualMobileSignalVisibility(presentation: StackedMobilePresentation, visible: Boolean) {
        val dualContainer = presentation.dualContainer
        val replacementReady = isDualMobileSignalReady(presentation)
        dualContainer?.visibility = if (visible) View.VISIBLE else View.GONE
        // Do not trade a known-good system glyph for an unmeasured replacement.  This is also
        // important while SystemUI is rebuilding its status-bar hierarchy after configuration
        // changes.
        presentation.signal.visibility = if (visible && replacementReady) View.GONE else View.VISIBLE
        requestStackedMobileParentLayout(presentation.root)
    }

    private fun restoreDualMobileSignal(presentation: StackedMobilePresentation) {
        restoreSystemMobileType(presentation)
        restoreSystemMobileInOut(presentation)
        presentation.dualContainer?.let { container ->
            (container.parent as? ViewGroup)?.removeView(container)
        }
        presentation.dualContainer = null
        presentation.dualSignal = null
        presentation.signal.visibility = View.VISIBLE
        presentation.mobileSignalContainer?.visibility = View.VISIBLE
        presentation.savedDualTranslationY = null
        presentation.savedDualMargins = null
        presentation.signal.requestLayout()
        presentation.signal.invalidate()
        presentation.mobileSignalContainer?.requestLayout()
        presentation.root.requestLayout()
        requestStackedMobileParentLayout(presentation.root)
    }

    private fun hideSecondaryMobileRoot(presentation: StackedMobilePresentation) {
        if (!presentation.rootHiddenByStacked) {
            presentation.savedRootVisibility = presentation.root.visibility
            presentation.rootHiddenByStacked = true
        }
        presentation.root.visibility = View.GONE
        presentation.root.requestLayout()
        (presentation.root.parent as? View)?.requestLayout()
    }

    private fun restoreSecondaryMobileRoot(presentation: StackedMobilePresentation) {
        if (!presentation.rootHiddenByStacked) return
        val restoredVisibility = presentation.savedRootVisibility ?: View.VISIBLE
        // Clear rootHiddenByStacked BEFORE calling setVisibility so View.setVisibility hook
        // in HyperSystemUiModule does not re-convert VISIBLE back into GONE.
        presentation.savedRootVisibility = null
        presentation.rootHiddenByStacked = false
        // The binder can change its mind while setVisibility is being suppressed.
        val iconVisible = runCatching {
            presentation.root.javaClass.getMethod("isIconVisible").invoke(presentation.root) as Boolean
        }.getOrNull()
        presentation.root.visibility = when (iconVisible) {
            true -> View.VISIBLE
            false -> View.GONE
            null -> restoredVisibility
        }
        presentation.signal.visibility = View.VISIBLE
        presentation.mobileSignalContainer?.visibility = View.VISIBLE
        if (presentation.root.visibility == View.VISIBLE) {
            runCatching {
                presentation.root.javaClass.methods.firstOrNull {
                    it.name == "setRemove" &&
                        it.parameterCount == 1 &&
                        it.parameterTypes[0] == Boolean::class.javaPrimitiveType
                }?.invoke(presentation.root, false)
            }
            restoreModernMobileVisibleState(presentation.root)
        }
        presentation.signal.requestLayout()
        presentation.mobileSignalContainer?.requestLayout()
        presentation.root.requestLayout()
        (presentation.root.parent as? View)?.requestLayout()
    }

    private fun restoreModernMobileVisibleState(root: ViewGroup) {
        runCatching {
            val method = root.javaClass.methods.firstOrNull {
                it.name == "setVisibleState" &&
                    it.parameterCount == 2 &&
                    it.parameterTypes[0] == Int::class.javaPrimitiveType &&
                    it.parameterTypes[1] == Boolean::class.javaPrimitiveType
            }
            method?.invoke(root, 0 /* STATE_ICON */, false)
        }
    }

    private fun requestStackedMobileParentLayout(root: View) {
        (root.parent as? View)?.requestLayout()
    }

    private fun loadFirstClass(classLoader: ClassLoader, classNames: Array<String>): Class<*> {
        var lastError: Throwable? = null
        classNames.forEach { className ->
            try {
                return classLoader.loadClass(className)
            } catch (error: Throwable) {
                lastError = error
            }
        }
        throw ClassNotFoundException(classNames.joinToString(), lastError)
    }

    private fun setStackedMobileViewVisibility(view: View, visibility: Int) {
        view.visibility = visibility
    }

    private fun invokeNoArg(target: Any?, methodName: String): Any? = target?.let {
        runCatching {
            it.javaClass.methods.firstOrNull { method -> method.name == methodName && method.parameterCount == 0 }
                ?.invoke(it)
        }.getOrNull()
    }

    private fun invokeInt(target: Any, methodName: String): Int? = runCatching {
        (target.javaClass.methods.firstOrNull { it.name == methodName && it.parameterCount == 0 }
            ?.invoke(target) as? Number)?.toInt()
    }.getOrNull()

    private fun findViewByEntryName(root: ViewGroup, entryName: String): View? {
        val id = runCatching { root.resources.getIdentifier(entryName, "id", systemUiPackageName) }.getOrDefault(0)
        return if (id != 0) root.findViewById(id) else null
    }

    /**
     * Read the binding's current region-resolved color, including resource-variant mode
     * where the stock signal intentionally has no tint/filter. Read fields through the
     * existing helper because SystemUI's Kotlin classes have a different ClassLoader.
     */
    private fun resolveNativeMobileSignalColor(presentation: StackedMobilePresentation): Int? {
        val value = readCurrentFlowValue(presentation.signalColorSource) ?: return null
        return (readInheritedField(value, "third") as? Number)?.toInt()
    }

    private fun resolveMobileSignalColor(presentation: StackedMobilePresentation): Int {
        resolveNativeMobileSignalColor(presentation)?.let { return it }
        val signal = presentation.signal
        val state = signal.drawableState
        val tint = signal.imageTintList ?: resolveDrawableTintList(signal.drawable)
        val tintedColor = tint?.getColorForState(state, tint.defaultColor)
        val filter = signal.colorFilter ?: signal.drawable?.colorFilter
        val filteredColor = resolveColorFilterColor(filter)
        return filteredColor ?: tintedColor ?: presentation.nativeTextColor
            ?: presentation.networkTypeView?.currentTextColor ?: Color.WHITE
    }

    private fun resolveMobileSignalColorFilter(signal: ImageView): ColorFilter? =
        signal.colorFilter ?: signal.drawable?.colorFilter

    private fun resolveDrawableTintList(drawable: Drawable?): ColorStateList? = drawable?.let {
        runCatching {
            it.javaClass.getMethod("getTintList").invoke(it) as? ColorStateList
        }.getOrNull()
    }

    private fun resolveColorFilterColor(filter: ColorFilter?): Int? {
        if (filter == null) return null
        return runCatching {
            filter.javaClass.getMethod("getColor").invoke(filter) as? Int
        }.getOrNull()
    }

    companion object {
        private const val KEY_MOBILE_NETWORK_TYPE_POSITION = "mobile_network_type_position"
private const val KEY_MOBILE_NETWORK_TYPE_DISPLAY_LOGIC = "mobile_network_type_display_logic"
        private const val KEY_MOBILE_NETWORK_TYPE_CUSTOM_TEXT = "mobile_network_type_custom_text"
        private const val KEY_MOBILE_NETWORK_TYPE_SHRINK_5GA_A = "mobile_network_type_shrink_5ga_a"
        private const val KEY_MOBILE_NETWORK_TYPE_BOLD = "mobile_network_type_bold"
        private const val INDEPENDENT_MOBILE_TYPE_TAG = "hyper_system_ui_hook.independent_mobile_type"
        private const val LEFT_STATUS_BAR_GROUP_TAG = "hyperChangerLeftIcons"
        private const val LEFT_STATUS_BAR_MANAGER_TAG = 0x7f0f0ad0
        private const val BATTERY_METER_VIEW_CLASS =
            "com.android.systemui.statusbar.views.MiuiBatteryMeterView"
        private const val BATTERY_ICON_CLASS =
            "com.android.systemui.statusbar.views.MiuiBatteryMeterIconView"
        private const val BATTERY_INDICATOR_CLASS =
            "com.android.systemui.statusbar.views.BatteryIndicator"
        private const val BATTERY_HOLLOW_ICON_CLASS =
            "com.android.systemui.statusbar.views.MiuiHollowBatteryMeterIconView"
        private const val MODERN_STATUS_BAR_VIEW_CLASS =
            "com.android.systemui.statusbar.pipeline.shared.ui.view.ModernStatusBarView"
        private const val WIFI_VIEW_BINDER_CLASS =
            "com.android.systemui.statusbar.pipeline.wifi.ui.binder.MiuiWifiViewBinder"
        private const val MOBILE_ICON_BINDER_CLASS =
            "com.android.systemui.statusbar.pipeline.mobile.ui.binder.MiuiMobileIconBinder"
        private val MOBILE_ICON_BINDER_CLASSES = arrayOf(
            MOBILE_ICON_BINDER_CLASS,
            "com.android.systemui.statusbar.pipeline.mobile.p130ui.binder.MiuiMobileIconBinder",
        )
        private val MODERN_MOBILE_VIEW_CLASSES = arrayOf(
            "com.android.systemui.statusbar.pipeline.mobile.ui.view.ModernStatusBarMobileView",
            "com.android.systemui.statusbar.pipeline.mobile.p130ui.view.ModernStatusBarMobileView",
        )
        private var stackedMobileSignalHookInstalled = false
        private var statusBarIconsLeftHookInstalled = false
        private var statusBarAdjustmentHooksInstalled = false
        private var focusModeStatusBarIconHookInstalled = false
        private var importedIconHooksInstalled = false
        private val focusModeStatusBarIcons = Collections.synchronizedMap(WeakHashMap<ImageView, Boolean>())
        private var focusModeUpdateDrawableMethod: java.lang.reflect.Method? = null
        private var focusModePreferenceListener: SharedPreferences.OnSharedPreferenceChangeListener? = null
        private val trackedLeftIconsStatusBarViews = Collections.synchronizedMap(WeakHashMap<View, Boolean>())
        private val leftIconHomeBinders = Collections.synchronizedMap(WeakHashMap<View, WeakReference<Any>>())
        private val trackedControlCenterStatusBarMirrors = Collections.synchronizedMap(WeakHashMap<View, Boolean>())
        private val trackedRightIconManagers = Collections.synchronizedMap(WeakHashMap<Any, RightStatusIconRouting>())
        private val trackedRightIconContainers = Collections.synchronizedMap(WeakHashMap<Any, RightStatusIconRouting>())
        private val trackedLeftIconManagers = Collections.synchronizedMap(WeakHashMap<Any, Boolean>())
        private var leftIconsPreferenceListener: SharedPreferences.OnSharedPreferenceChangeListener? = null
        private val applyingLeftIconsBlockList = ThreadLocal<Boolean>()
        private val importedIconLock = Any()
        private var importedIconRevision = Long.MIN_VALUE
        private var importedIcons: Map<String, ByteArray> = emptyMap()
        private val sizedIconViews = Collections.synchronizedMap(WeakHashMap<View, Boolean>())
        private val batteryIconLayouts = Collections.synchronizedMap(WeakHashMap<View, BatteryIconLayout>())
        private val spacedIconContainers = Collections.synchronizedMap(WeakHashMap<View, Boolean>())
        private val batteryStyleViews = Collections.synchronizedMap(WeakHashMap<View, Boolean>())
        private var batteryStyleMethod: java.lang.reflect.Method? = null
        private var adjustmentPreferenceListener: SharedPreferences.OnSharedPreferenceChangeListener? = null
        private val statusBarDarkIconManagerFactories = Collections.synchronizedMap(WeakHashMap<Any, Any>())
        private var statusBarDarkIconManagerConstructor: java.lang.reflect.Constructor<*>? = null
        private var statusBarDarkIconManagerArgs: Array<Any?>? = null
        private val batteryDrawableHistory =
            Collections.synchronizedMap(WeakHashMap<ImageView, Drawable>())
        private val batteryResourceRefreshSeen =
            Collections.synchronizedMap(WeakHashMap<Any, Boolean>())
        private val restoringBatteryDrawable = ThreadLocal<Boolean>()
        @Volatile private var stackedMobileHasPresentations = false
        private var stackedMobileGlobalViewHooksInstalled = false
        @Volatile private var importedIconEnabledCached = false
        private var importedIconPreferenceListener: SharedPreferences.OnSharedPreferenceChangeListener? = null
        @Volatile private var batteryHideClockTextCached = false
        private var batteryHideClockTextListener: SharedPreferences.OnSharedPreferenceChangeListener? = null
        @Volatile private var keepThemeCached = false
        private var keepThemePreferenceListener: SharedPreferences.OnSharedPreferenceChangeListener? = null
        private val stackedMobileSignalLock = Any()
        private var stackedMobilePreferences: SharedPreferences? = null
        private var stackedMobilePreferenceChangeListener: SharedPreferences.OnSharedPreferenceChangeListener? = null
        private var stackedMobilePreferenceListenerRegistered = false
        private var stackedMobileNetworkCallbackRegistered = false
        private var stackedMobileNetworkController: Any? = null
        private val stackedMobileSubscriptions = LinkedHashMap<Int, StackedMobileSubscription>()
        private val stackedMobileNetworkTypes = LinkedHashMap<Int, String>()
        private val stackedMobileActiveSubscriptionIds = LinkedHashSet<Int>()
        private val stackedMobilePresentations = WeakHashMap<ViewGroup, StackedMobilePresentation>()
        private val stackedMobileApplying = ThreadLocal<Boolean>()
        private var systemStackedStyleObserverRegistered = false
    }

    private fun ensureSystemStackedStyleObserver(context: Context, enabled: () -> Boolean) {
        synchronized(stackedMobileSignalLock) {
            if (systemStackedStyleObserverRegistered) return
            systemStackedStyleObserverRegistered = true
        }
        runCatching {
            val cr = context.contentResolver
            val observer = object : android.database.ContentObserver(Handler(Looper.getMainLooper())) {
                override fun onChange(selfChange: Boolean) {
                    refreshStackedMobilePresentations(enabled)
                }
            }
            val registerForUser = runCatching {
                cr.javaClass.getMethod(
                    "registerContentObserver",
                    Uri::class.java,
                    Boolean::class.javaPrimitiveType,
                    android.database.ContentObserver::class.java,
                    Int::class.javaPrimitiveType,
                )
            }.getOrNull()
            fun registerObserver(uri: Uri) {
                if (registerForUser != null) {
                    runCatching { registerForUser.invoke(cr, uri, false, observer, -1) }
                        .onFailure { cr.registerContentObserver(uri, false, observer) }
                } else {
                    cr.registerContentObserver(uri, false, observer)
                }
            }
            registerObserver(
                android.provider.Settings.System.getUriFor(Os4100StackedSignalSettingsHook.SYSTEM_STACKED_STYLE_KEY),
            )
            registerObserver(
                android.provider.Settings.System.getUriFor("beidou_satellite_state"),
            )
            registerObserver(
                android.provider.Settings.System.getUriFor("satellite_state"),
            )
        }
    }

    private fun isSystemStackedStyleActive(context: Context): Boolean {
        val cr = context.contentResolver
        val style = runCatching {
            android.provider.Settings.System.getInt(
                cr,
                Os4100StackedSignalSettingsHook.SYSTEM_STACKED_STYLE_KEY,
                1,
            )
        }.getOrDefault(1)
        if (style != 1) return false
        val beidou = runCatching {
            android.provider.Settings.System.getInt(cr, "beidou_satellite_state", 0) == 1
        }.getOrDefault(false)
        val tiantong = runCatching {
            android.provider.Settings.System.getInt(cr, "satellite_state", 0) == 1
        }.getOrDefault(false)
        return !beidou && !tiantong
    }

    /**
     * Exact OS 4.100 system stacked mobile signal glyph (20x20 viewport from
     * stacked_signal_primary_level_0..4.xml, stacked_signal_secondary_level_0..4.xml,
     * and stacked_signal_primary_null.xml).
     */
    private class SystemOs4100StackedSignalDrawable(
        private val primaryLevel: Int,
        private val secondaryLevel: Int,
        private val primaryInService: Boolean,
        private val secondaryInService: Boolean,
    ) : Drawable() {
        private val activePaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            style = android.graphics.Paint.Style.FILL
            color = android.graphics.Color.WHITE
        }
        private val inactivePaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            style = android.graphics.Paint.Style.FILL
            color = android.graphics.Color.WHITE
        }
        private val rect = android.graphics.RectF()
        private var tintList: ColorStateList? = null
        private var drawableAlpha: Int = 255

        override fun draw(canvas: android.graphics.Canvas) {
            val b = bounds
            if (b.isEmpty) return
            val baseColor = tintList?.getColorForState(state, android.graphics.Color.WHITE)
                ?: android.graphics.Color.WHITE
            val baseAlpha = (android.graphics.Color.alpha(baseColor) * drawableAlpha) / 255
            activePaint.color = (baseColor and 0x00FFFFFF) or (baseAlpha shl 24)
            // Exact OS 4.100 40% inactive alpha (#66FFFFFF / #4C000000).
            inactivePaint.color = (baseColor and 0x00FFFFFF) or (((baseAlpha * 102) / 255) shl 24)

            val side = minOf(b.width(), b.height()).toFloat()
            val scale = side / 20f
            val tx = b.left + (b.width() - side) * 0.5f
            val ty = b.top + (b.height() - side) * 0.5f

            canvas.save()
            canvas.translate(tx, ty)
            canvas.scale(scale, scale)

            // Primary row: 4 ascending rounded bars (OS 4.100 stacked_signal_primary_level_*)
            val pXs = floatArrayOf(2.164f, 6.398f, 10.67f, 14.927f)
            val pTops = floatArrayOf(9.916f, 8.475f, 6.176f, 3.876f)
            val pW = 2.48f
            val pBottom = 12.319f
            val r = 0.85f
            val pLevel = if (primaryInService) primaryLevel.coerceIn(0, 4) else 0
            for (i in 0..3) {
                rect.set(pXs[i], pTops[i], pXs[i] + pW, pBottom)
                canvas.drawRoundRect(rect, r, r, if (i < pLevel) activePaint else inactivePaint)
            }

            if (!primaryInService) {
                // No-service 'X' mark from stacked_signal_primary_null.xml (centered around 4.5, 4.5)
                val xPaint = android.graphics.Paint(activePaint).apply {
                    style = android.graphics.Paint.Style.STROKE
                    strokeWidth = 1.35f
                    strokeCap = android.graphics.Paint.Cap.ROUND
                }
                canvas.drawLine(2.6f, 2.6f, 6.4f, 6.4f, xPaint)
                canvas.drawLine(6.4f, 2.6f, 2.6f, 6.4f, xPaint)
            }

            // Secondary row: 4 rounded dots (OS 4.100 stacked_signal_secondary_level_*)
            val sXs = floatArrayOf(2.161f, 6.361f, 10.561f, 14.919f)
            val sW = 2.48f
            val sTop = 13.723f
            val sBottom = 16.119f
            val sLevel = if (secondaryInService) secondaryLevel.coerceIn(0, 4) else 0
            for (i in 0..3) {
                rect.set(sXs[i], sTop, sXs[i] + sW, sBottom)
                canvas.drawRoundRect(rect, r, r, if (i < sLevel) activePaint else inactivePaint)
            }

            canvas.restore()
        }

        override fun setAlpha(alpha: Int) {
            drawableAlpha = alpha.coerceIn(0, 255)
            invalidateSelf()
        }

        override fun setColorFilter(colorFilter: android.graphics.ColorFilter?) {
            activePaint.colorFilter = colorFilter
            inactivePaint.colorFilter = colorFilter
            invalidateSelf()
        }

        override fun setTintList(tint: ColorStateList?) {
            tintList = tint
            invalidateSelf()
        }

        override fun isStateful(): Boolean = tintList?.isStateful == true

        override fun onStateChange(state: IntArray): Boolean {
            invalidateSelf()
            return true
        }

        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = android.graphics.PixelFormat.TRANSLUCENT
    }
}
