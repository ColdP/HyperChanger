// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.os4.systemuihook

import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.ViewTreeObserver
import android.widget.TextView
import btm.m.os4.systemuihook.ModuleLog as Log
import io.github.libxposed.api.XposedInterface.ExceptionMode
import io.github.libxposed.api.XposedInterface.HookBuilder
import io.github.libxposed.api.XposedModule
import java.lang.ref.WeakReference
import java.lang.reflect.Executable
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.WeakHashMap
import java.util.concurrent.Executors

/** A single owner for OEM seconds and custom patterns on the status bar's MiuiClock. */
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

    fun install(classLoader: ClassLoader, preferences: SharedPreferences) {
        runCatching {
            val clockClass = classLoader.loadClass("com.android.systemui.statusbar.views.MiuiClock")
            val update = clockClass.getDeclaredMethod("updateTime")
            var clockId = 0
            settings = readStatusBarSecondsSettings(preferences)
            custom = StatusBarClockSettings.read(preferences)
            style = StatusBarClockLayoutSettings.read(preferences)
            hookDeoptimized(update)
                .setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("status-bar:seconds:update-time")
                .intercept { chain ->
                    val result = chain.proceed()
                    val view = chain.thisObject as? TextView
                    if (view != null && view.isAttachedToWindow) {
                        if (clockId == 0) clockId = view.resources.getIdentifier("clock", "id", systemUiPackageName)
                        if (clockId != 0 && view.id == clockId) {
                            val state = clocks[view]?.get() ?: ClockState(view).also { clocks[view] = WeakReference(it) }
                            state.afterOemUpdate()
                        }
                    }
                    result
                }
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
                        clocks.values.mapNotNull { it.get() }.forEach { state ->
                            if (reset) state.activeUntil = 0L
                            state.refresh()
                        }
                    }
                }
            }
            preferenceListener = listener
            preferences.registerOnSharedPreferenceChangeListener(listener)
        }.onFailure {
            HookModuleLogger.log(module, Log.WARN, "HyperChanger", "Could not install status-bar clock hook", it)
        }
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
        var activeUntil = 0L
        private var waitingForVisibility = false
        private var longPressInstalled = false
        private var layout: TwoLineLayout? = null
        private var formatter: SimpleDateFormat? = null
        private var showSeconds = false
        private val tick = Runnable {
            if (formatter != null) renderCustom() else refresh()
        }
        private val resize = View.OnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom ->
            if (bottom - top != oldBottom - oldTop) renderCustom()
        }

        init {
            view.addOnAttachStateChangeListener(this)
        }

        override fun onViewAttachedToWindow(v: View) = Unit // MiuiClock calls updateTime() on attach.

        override fun onViewDetachedFromWindow(v: View) {
            cancelTick()
            restoreLayout()
        }

        fun refresh() {
            if (!view.isAttachedToWindow) return
            runCatching { view.javaClass.getMethod("updateTime").invoke(view) }
                .onFailure { HookModuleLogger.log(module, Log.DEBUG, "HyperChanger", "Status-bar clock refresh failed", it) }
        }

        fun afterOemUpdate() {
            cancelTick()
            formatter = null
            if (custom.enabled || settings.mode != STATUS_BAR_SECONDS_MODE_HIDDEN) {
                val controller = readInheritedField(view, "mMiuiStatusBarClockController")
                if (readInheritedField(controller, "mDemoMode") == true) {
                    restoreLayout()
                    return
                }
            }
            if (custom.enabled) {
                val pattern = if (showPower) custom.first else custom.pattern
                formatter = runCatching { SimpleDateFormat(pattern, Locale.getDefault()) }.getOrNull()
                if (formatter != null) {
                    showSeconds = showPower || StatusBarClockSettings.needsSeconds(pattern)
                    renderCustom()
                    return
                }
            }
            restoreLayout()
            if (custom.enabled) return
            if (!longPressInstalled && settings.mode == STATUS_BAR_SECONDS_MODE_LONG_PRESS) {
                longPressInstalled = true
                view.setOnLongClickListener {
                    if (!custom.enabled && settings.mode == STATUS_BAR_SECONDS_MODE_LONG_PRESS) {
                        activeUntil = SystemClock.elapsedRealtime() + settings.durationSeconds * 1000L
                        refresh()
                        true
                    } else false
                }
            }
            val enabled = settings.mode == STATUS_BAR_SECONDS_MODE_ALWAYS ||
                (settings.mode == STATUS_BAR_SECONDS_MODE_LONG_PRESS && activeUntil > SystemClock.elapsedRealtime())
            if (!enabled || view.text.isNullOrBlank()) return
            val seconds = (System.currentTimeMillis() / 1000L) % 60L
            view.text = "${view.text}:${if (seconds < 10) "0" else ""}$seconds"
            scheduleTick()
        }

        private fun visible() = view.isAttachedToWindow && view.isShown && view.windowVisibility == View.VISIBLE

        fun onPowerChanged() {
            if (visible() && layout != null) renderCustom(sample = false)
        }

        private fun renderCustom(sample: Boolean = true) {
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
                view.text = text
            }
            if (showSeconds && sample) scheduleTick()
        }

        private fun restoreLayout() {
            val original = layout ?: return
            view.removeOnLayoutChangeListener(resize)
            original.restore(view)
            layout = null
        }

        private fun cancelTick() {
            view.removeCallbacks(tick)
            if (waitingForVisibility) {
                view.viewTreeObserver.removeOnPreDrawListener(this)
                waitingForVisibility = false
            }
        }

        private fun scheduleTick() {
            cancelTick()
            if (!view.isAttachedToWindow) return
            if (visible()) {
                view.postDelayed(tick, 1000L - System.currentTimeMillis() % 1000L)
            } else {
                waitingForVisibility = true
                view.viewTreeObserver.addOnPreDrawListener(this)
            }
        }

        override fun onPreDraw(): Boolean {
            if (waitingForVisibility && visible()) {
                cancelTick()
                refresh()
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
}
