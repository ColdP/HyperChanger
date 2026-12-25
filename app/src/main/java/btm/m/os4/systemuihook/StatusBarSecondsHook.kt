// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.os4.systemuihook

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.text.TextUtils
import android.text.format.DateFormat
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewTreeObserver
import android.widget.TextView
import btm.m.os4.systemuihook.ModuleLog as Log
import io.github.libxposed.api.XposedInterface.ExceptionMode
import io.github.libxposed.api.XposedInterface.HookBuilder
import io.github.libxposed.api.XposedModule
import java.lang.ref.WeakReference
import java.lang.reflect.Executable
import java.lang.reflect.Method
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.WeakHashMap
import java.util.concurrent.Executors
import kotlin.math.hypot

/**
 * A single owner for OEM seconds and custom patterns on the status bar's MiuiClock.
 *
 * Uses direct single-pass formatting preserving the stock MiuiClock font/typeface and OEM
 * hour:minute formatting with zero-padded seconds, and a passive touch observer on
 * PhoneStatusBarView so MiuiClock never becomes clickable or long-clickable and never steals
 * notification-center pull-down gestures.
 */
internal class StatusBarSecondsHook(
    private val module: XposedModule,
    private val hookDeoptimized: (Executable) -> HookBuilder,
    private val readInheritedField: (Any?, String) -> Any?,
    private val systemUiPackageName: String,
) {
    // Attach listeners keep state alive for the view's lifetime without retaining old windows.
    private val clocks = WeakHashMap<TextView, WeakReference<ClockState>>()
    private var settings = StatusBarSecondsSettings()
    private var custom = StatusBarClockSettings.Options()
    private var style = StatusBarClockLayoutSettings.Options()
    private val showPower get() = custom.enabled && custom.twoLines && style.power
    private val sampler by lazy { Executors.newSingleThreadExecutor() }
    private val main by lazy { Handler(Looper.getMainLooper()) }
    private var sampling = false
    private var lastSample = -1L
    private var watts: Double? = null
    private var preferenceListener: SharedPreferences.OnSharedPreferenceChangeListener? = null

    private var clockId = 0
    private var dateUtilsFormatMethod: Method? = null
    private var sharedActiveUntil = 0L

    private var screenInteractive = true
    private var screenReceiverRegistered = false
    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    screenInteractive = false
                    clocks.values.mapNotNull { it.get() }.forEach { it.cancelTick() }
                }
                Intent.ACTION_SCREEN_ON -> {
                    screenInteractive = true
                    main.post {
                        if (!screenInteractive) return@post
                        clocks.values.mapNotNull { it.get() }.forEach { it.onScreenOn() }
                    }
                }
            }
        }
    }

    // Passive long-press tracking state (main thread only).
    private var longPressPending = false
    private var longPressDownRawX = 0f
    private var longPressDownRawY = 0f
    private var longPressSlop = 0f
    private var longPressTarget: WeakReference<TextView>? = null
    private val longPressLocation = IntArray(2)
    private val longPressRunnable = Runnable {
        if (!longPressPending) return@Runnable
        longPressPending = false
        val target = longPressTarget?.get()
        longPressTarget = null
        if (custom.enabled || settings.mode != STATUS_BAR_SECONDS_MODE_LONG_PRESS) return@Runnable
        if (target == null || !target.isAttachedToWindow || !target.isShown) return@Runnable
        sharedActiveUntil = SystemClock.elapsedRealtime() + settings.durationSeconds * 1000L
        runCatching { target.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS) }
        clocks.values.mapNotNull { it.get() }.forEach { it.applyCurrentMode() }
    }

    fun install(classLoader: ClassLoader, preferences: SharedPreferences) {
        runCatching {
            val clockClass = classLoader.loadClass(MIUI_CLOCK_CLASS)
            val update = clockClass.getDeclaredMethod("updateTime")
            dateUtilsFormatMethod = runCatching {
                classLoader.loadClass("miuix.pickerwidget.date.DateUtils").getMethod(
                    "formatDateTime",
                    Context::class.java,
                    Long::class.javaPrimitiveType,
                    Int::class.javaPrimitiveType,
                )
            }.getOrNull()

            settings = readStatusBarSecondsSettings(preferences)
            custom = StatusBarClockSettings.read(preferences)
            style = StatusBarClockLayoutSettings.read(preferences)

            hookDeoptimized(update)
                .setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("status-bar:seconds:update-time")
                .intercept { chain ->
                    val view = chain.thisObject as? TextView ?: return@intercept chain.proceed()
                    if (view.javaClass.name != MIUI_CLOCK_CLASS || !view.isAttachedToWindow) {
                        return@intercept chain.proceed()
                    }
                    val resolvedId = resolveClockId(view)
                    if (resolvedId == 0 || view.id != resolvedId) {
                        return@intercept chain.proceed()
                    }
                    ensureScreenReceiver(view.context)
                    val state = clocks[view]?.get() ?: ClockState(view).also { clocks[view] = WeakReference(it) }
                    val controller = readInheritedField(view, "mMiuiStatusBarClockController")
                    if (readInheritedField(controller, "mDemoMode") == true) {
                        state.handleDemoMode()
                        return@intercept chain.proceed()
                    }
                    if (custom.enabled) {
                        if (state.renderCustomFromHook()) {
                            return@intercept null
                        }
                        state.clearCustomAndRestore()
                        return@intercept chain.proceed()
                    }
                    if (isSecondsActive()) {
                        val clockMode = (readInheritedField(view, "mClockMode") as? Number)?.toInt() ?: 0
                        if (clockMode == 0) {
                            state.renderNativeSecondsDirect(controller)
                            return@intercept null
                        }
                        val result = chain.proceed()
                        state.afterOemNonZeroModeUpdate(controller)
                        return@intercept result
                    }
                    state.handleInactive()
                    chain.proceed()
                }

            installPassiveLongPressObserver(classLoader)

            val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
                if (key == null || key == KEY_STATUS_BAR_SECONDS_MODE || key == KEY_STATUS_BAR_SECONDS_DURATION ||
                    StatusBarClockSettings.isClockKey(key) || StatusBarClockLayoutSettings.isLayoutKey(key)
                ) {
                    main.post {
                        val next = readStatusBarSecondsSettings(preferences)
                        val options = StatusBarClockSettings.read(preferences)
                        val layout = StatusBarClockLayoutSettings.read(preferences)
                        if (next == settings && options == custom && layout == style) return@post
                        val reset = settings.mode != next.mode || options.enabled != custom.enabled
                        settings = next
                        custom = options
                        style = layout
                        cancelLongPress()
                        if (reset) sharedActiveUntil = 0L
                        clocks.values.mapNotNull { it.get() }.forEach { it.applyCurrentMode() }
                    }
                }
            }
            preferenceListener = listener
            preferences.registerOnSharedPreferenceChangeListener(listener)
        }.onFailure {
            HookModuleLogger.log(module, Log.WARN, "HyperChanger", "Could not install status-bar clock hook", it)
        }
    }

    private fun installPassiveLongPressObserver(classLoader: ClassLoader) {
        runCatching {
            val barClass = classLoader.loadClass(PHONE_STATUS_BAR_VIEW_CLASS)
            val onTouchMethod = barClass.getDeclaredMethod("onTouchEvent", MotionEvent::class.java)
            hookDeoptimized(onTouchMethod)
                .setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("status-bar:seconds:long-press-observer")
                .intercept { chain ->
                    val bar = chain.thisObject as? View
                    val event = chain.getArg(0) as? MotionEvent
                    if (bar != null && event != null) {
                        observeStatusBarTouch(bar, event)
                    }
                    chain.proceed()
                }
        }.onFailure {
            HookModuleLogger.log(
                module,
                Log.WARN,
                "HyperChanger",
                "Could not install passive status-bar seconds long-press observer",
                it,
            )
        }
    }

    private fun observeStatusBarTouch(bar: View, event: MotionEvent) {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                cancelLongPress()
                if (custom.enabled || settings.mode != STATUS_BAR_SECONDS_MODE_LONG_PRESS) return
                val id = resolveClockId(bar)
                if (id == 0) return
                val clock = bar.findViewById<TextView>(id) ?: return
                if (!clock.isAttachedToWindow || !clock.isShown || clock.width <= 0 || clock.height <= 0) return
                clock.getLocationOnScreen(longPressLocation)
                val pad = 4f * bar.resources.displayMetrics.density
                val x = event.rawX
                val y = event.rawY
                val left = longPressLocation[0] - pad
                val top = longPressLocation[1] - pad
                val right = longPressLocation[0] + clock.width + pad
                val bottom = longPressLocation[1] + clock.height + pad
                if (x < left || x > right || y < top || y > bottom) return
                longPressDownRawX = x
                longPressDownRawY = y
                longPressSlop = ViewConfiguration.get(bar.context).scaledTouchSlop.toFloat()
                longPressTarget = WeakReference(clock)
                longPressPending = true
                main.postDelayed(longPressRunnable, ViewConfiguration.getLongPressTimeout().toLong())
            }
            MotionEvent.ACTION_MOVE -> {
                if (longPressPending &&
                    hypot((event.rawX - longPressDownRawX).toDouble(), (event.rawY - longPressDownRawY).toDouble()) > longPressSlop
                ) {
                    cancelLongPress()
                }
            }
            MotionEvent.ACTION_UP,
            MotionEvent.ACTION_CANCEL,
            MotionEvent.ACTION_POINTER_DOWN -> cancelLongPress()
        }
    }

    private fun cancelLongPress() {
        if (longPressPending) {
            main.removeCallbacks(longPressRunnable)
            longPressPending = false
        }
        longPressTarget = null
    }

    private fun resolveClockId(view: View): Int {
        if (clockId == 0) {
            clockId = runCatching {
                view.resources.getIdentifier("clock", "id", systemUiPackageName)
            }.getOrDefault(0)
        }
        return clockId
    }

    private fun ensureScreenReceiver(context: Context) {
        if (screenReceiverRegistered) return
        val appContext = context.applicationContext ?: return
        runCatching {
            val powerManager = appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
            screenInteractive = powerManager?.isInteractive != false
            val filter = IntentFilter(Intent.ACTION_SCREEN_OFF).apply {
                addAction(Intent.ACTION_SCREEN_ON)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                appContext.registerReceiver(screenReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                appContext.registerReceiver(screenReceiver, filter)
            }
            screenReceiverRegistered = true
        }.onFailure {
            HookModuleLogger.log(module, Log.DEBUG, "HyperChanger", "Screen state receiver unavailable for status-bar clock", it)
        }
    }

    private fun isSecondsActive(): Boolean =
        settings.mode == STATUS_BAR_SECONDS_MODE_ALWAYS ||
            (settings.mode == STATUS_BAR_SECONDS_MODE_LONG_PRESS && sharedActiveUntil > SystemClock.elapsedRealtime())

    private fun formatNativeSeconds(view: TextView, controller: Any?): String {
        val now = System.currentTimeMillis()
        val is24 = (readInheritedField(controller, "mIs24") as? Boolean)
            ?: DateFormat.is24HourFormat(view.context)
        val amPmStyle = (readInheritedField(view, "mAmPmStyle") as? Number)?.toInt() ?: 2
        val baseFlags = (if (is24) 32 else 16) or (if (amPmStyle == 0) 12 else 76)
        val base = dateUtilsFormatMethod?.let { method ->
            runCatching { method.invoke(null, view.context, now, baseFlags) as? String }.getOrNull()
        }
        if (!base.isNullOrBlank()) return insertZeroPaddedSeconds(base, now)
        val pattern = when {
            is24 -> "H:mm:ss"
            amPmStyle == 0 -> "a h:mm:ss"
            else -> "h:mm:ss"
        }
        return SimpleDateFormat(pattern, Locale.getDefault()).apply {
            timeZone = TimeZone.getDefault()
        }.format(Date(now))
    }

    // Multiple status bar copies share a single background read per second.
    private fun samplePower(view: TextView) {
        val now = SystemClock.elapsedRealtime() / 1000L
        if (sampling || now == lastSample) return
        val context = view.context.applicationContext ?: return
        lastSample = now
        sampling = true
        sampler.execute {
            val sample = StatusBarClockPower.read(context)
            main.post {
                sampling = false
                if (!showPower || watts == sample) return@post
                watts = sample
                clocks.values.mapNotNull { it.get() }.forEach { it.onPowerChanged() }
            }
        }
    }

    private inner class ClockState(private val view: TextView) :
        View.OnAttachStateChangeListener, ViewTreeObserver.OnPreDrawListener {
        private var waitingForVisibility = false
        private var layout: TwoLineLayout? = null
        private var formatter: SimpleDateFormat? = null
        private var showSeconds = false
        private var lastOemBaseText: String? = null
        private var lastOemMinute = -1L

        private val tick = Runnable { onTick() }
        private val resume = Runnable { applyCurrentMode() }
        private val resize = View.OnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom ->
            if (bottom - top != oldBottom - oldTop && custom.enabled && formatter != null) {
                renderCustom(sample = false)
            }
        }

        init {
            view.addOnAttachStateChangeListener(this)
        }

        override fun onViewAttachedToWindow(v: View) = Unit // MiuiClock calls updateTime() on attach.

        override fun onViewDetachedFromWindow(v: View) {
            cancelTick()
            showSeconds = false
            restoreLayout()
        }

        fun handleDemoMode() {
            cancelTick()
            formatter = null
            showSeconds = false
            lastOemBaseText = null
            lastOemMinute = -1L
            restoreLayout()
        }

        fun handleInactive() {
            cancelTick()
            formatter = null
            showSeconds = false
            lastOemBaseText = null
            lastOemMinute = -1L
            restoreLayout()
        }

        fun clearCustomAndRestore() {
            cancelTick()
            formatter = null
            showSeconds = false
            restoreLayout()
        }

        fun renderCustomFromHook(): Boolean {
            cancelTick()
            lastOemBaseText = null
            lastOemMinute = -1L
            val pattern = if (showPower) custom.first else custom.pattern
            val nextFormatter = runCatching { SimpleDateFormat(pattern, Locale.getDefault()) }.getOrNull()
                ?: return false
            formatter = nextFormatter
            showSeconds = showPower || StatusBarClockSettings.needsSeconds(pattern)
            renderCustom(sample = true)
            return true
        }

        fun renderNativeSecondsDirect(controller: Any?) {
            cancelTick()
            formatter = null
            showSeconds = true
            lastOemBaseText = null
            lastOemMinute = -1L
            restoreLayout()
            val formatted = formatNativeSeconds(view, controller)
            if (!TextUtils.equals(formatted, view.text)) {
                view.text = formatted
            }
            scheduleTick()
        }

        fun afterOemNonZeroModeUpdate(controller: Any?) {
            cancelTick()
            formatter = null
            showSeconds = true
            restoreLayout()
            val base = view.text?.toString().orEmpty()
            if (base.isBlank()) return
            val now = System.currentTimeMillis()
            lastOemBaseText = base
            lastOemMinute = now / 60_000L
            appendSecondsToBase(base, now)
            scheduleTick()
        }

        private fun appendSecondsToBase(base: String, nowMs: Long) {
            val updated = insertZeroPaddedSeconds(base, nowMs)
            if (!TextUtils.equals(updated, view.text)) {
                view.text = updated
            }
        }

        fun applyCurrentMode() {
            if (!view.isAttachedToWindow) return
            val controller = readInheritedField(view, "mMiuiStatusBarClockController")
            if (readInheritedField(controller, "mDemoMode") == true) {
                handleDemoMode()
                refreshOem()
                return
            }
            if (custom.enabled) {
                if (!renderCustomFromHook()) {
                    clearCustomAndRestore()
                    refreshOem()
                }
                return
            }
            if (isSecondsActive()) {
                val clockMode = (readInheritedField(view, "mClockMode") as? Number)?.toInt() ?: 0
                if (clockMode == 0) {
                    renderNativeSecondsDirect(controller)
                } else {
                    refreshOem()
                }
                return
            }
            handleInactive()
            refreshOem()
        }

        fun onScreenOn() {
            if (!view.isAttachedToWindow) return
            if (custom.enabled && showSeconds) {
                applyCurrentMode()
            } else if (!custom.enabled && isSecondsActive()) {
                applyCurrentMode()
            } else if (!custom.enabled && showSeconds) {
                handleInactive()
                refreshOem()
            }
        }

        private fun onTick() {
            if (!view.isAttachedToWindow) return
            val controller = readInheritedField(view, "mMiuiStatusBarClockController")
            if (readInheritedField(controller, "mDemoMode") == true) {
                handleDemoMode()
                refreshOem()
                return
            }
            if (custom.enabled) {
                if (formatter != null) {
                    renderCustom(sample = true)
                } else {
                    applyCurrentMode()
                }
                return
            }
            if (!isSecondsActive()) {
                handleInactive()
                refreshOem()
                return
            }
            val clockMode = (readInheritedField(view, "mClockMode") as? Number)?.toInt() ?: 0
            if (clockMode == 0) {
                renderNativeSecondsDirect(controller)
                return
            }
            val now = System.currentTimeMillis()
            val currentMinute = now / 60_000L
            val base = lastOemBaseText
            if (base != null && currentMinute == lastOemMinute) {
                appendSecondsToBase(base, now)
                scheduleTick()
            } else {
                refreshOem()
            }
        }

        private fun refreshOem() {
            if (!view.isAttachedToWindow) return
            runCatching { view.javaClass.getMethod("updateTime").invoke(view) }
                .onFailure { HookModuleLogger.log(module, Log.DEBUG, "HyperChanger", "Status-bar clock refresh failed", it) }
        }

        private fun visible() =
            screenInteractive && view.isAttachedToWindow && view.isShown && view.windowVisibility == View.VISIBLE

        fun onPowerChanged() {
            if (visible() && custom.enabled && layout != null) renderCustom(sample = false)
        }

        private fun renderCustom(sample: Boolean) {
            val format = formatter ?: return
            val text = runCatching {
                format.timeZone = TimeZone.getDefault()
                format.format(Date())
            }.getOrNull() ?: return
            if (custom.twoLines) {
                if (layout == null) {
                    layout = TwoLineLayout(view)
                    view.addOnLayoutChangeListener(resize)
                }
                val rows = if (showPower) {
                    if (sample && visible()) samplePower(view)
                    val power = StatusBarClockPower.display(watts) { key, fallback ->
                        UnlockIslandRuntime.tr(view.context, key, fallback)
                    }
                    "$text\n$power"
                } else text
                renderStatusClockRows(view, rows, style)
            } else {
                restoreLayout()
                if (!TextUtils.equals(text, view.text)) {
                    view.text = text
                }
            }
            if (showSeconds && sample) scheduleTick()
        }

        private fun restoreLayout() {
            val original = layout ?: return
            view.removeOnLayoutChangeListener(resize)
            original.restore(view)
            layout = null
        }

        fun cancelTick() {
            view.removeCallbacks(tick)
            view.removeCallbacks(resume)
            if (waitingForVisibility) {
                val observer = view.viewTreeObserver
                if (observer.isAlive) observer.removeOnPreDrawListener(this)
                waitingForVisibility = false
            }
        }

        private fun scheduleTick() {
            cancelTick()
            if (!view.isAttachedToWindow) return
            if (!screenInteractive) return
            if (visible()) {
                val delay = (1000L - (System.currentTimeMillis() % 1000L)).coerceIn(16L, 1000L)
                view.postDelayed(tick, delay)
            } else {
                waitingForVisibility = true
                val observer = view.viewTreeObserver
                if (observer.isAlive) observer.addOnPreDrawListener(this)
            }
        }

        override fun onPreDraw(): Boolean {
            if (waitingForVisibility && visible()) {
                waitingForVisibility = false
                val observer = view.viewTreeObserver
                if (observer.isAlive) observer.removeOnPreDrawListener(this)
                view.removeCallbacks(resume)
                view.post(resume)
            }
            return true
        }
    }

    /** Scale the text only, leaving the OEM/user clock textSize and layout params intact. */
    private class TwoLineLayout(view: TextView) {
        private val singleLine = view.isSingleLine
        private val maxLines = view.maxLines
        private val gravity = view.gravity
        private val spacingExtra = view.lineSpacingExtra
        private val spacingMultiplier = view.lineSpacingMultiplier
        private val padding = view.includeFontPadding
        private val transformation = view.transformationMethod

        init {
            view.setSingleLine(false)
            view.maxLines = 2
            view.includeFontPadding = false
        }

        fun restore(view: TextView) {
            view.setSingleLine(singleLine)
            view.transformationMethod = transformation
            view.maxLines = maxLines
            view.gravity = gravity
            view.setLineSpacing(spacingExtra, spacingMultiplier)
            view.includeFontPadding = padding
        }
    }

    private companion object {
        const val MIUI_CLOCK_CLASS = "com.android.systemui.statusbar.views.MiuiClock"
        const val PHONE_STATUS_BAR_VIEW_CLASS = "com.android.systemui.statusbar.phone.PhoneStatusBarView"

        private val TIME_SEPARATOR_MINUTE_REGEX = Regex("([:：])(\\d{2})(?!\\d)")

        fun insertZeroPaddedSeconds(base: String, nowMs: Long): String {
            val sec = ((nowMs / 1000L) % 60L).toInt().coerceIn(0, 59)
            val secDigits = if (sec < 10) "0$sec" else "$sec"
            val match = TIME_SEPARATOR_MINUTE_REGEX.findAll(base).lastOrNull()
            if (match != null) {
                val sep = match.groupValues[1]
                val insertAt = match.range.last + 1
                return buildString(base.length + sep.length + 2) {
                    append(base, 0, insertAt)
                    append(sep)
                    append(secDigits)
                    append(base, insertAt, base.length)
                }
            }
            return "$base:$secDigits"
        }
    }
}
