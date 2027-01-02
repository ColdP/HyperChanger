// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.os4.systemuihook

import android.content.Context
import android.content.SharedPreferences
import android.database.ContentObserver
import android.graphics.Point
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.View
import android.widget.LinearLayout
import android.widget.SeekBar
import io.github.libxposed.api.XposedInterface.Chain
import java.lang.reflect.Method
import java.util.WeakHashMap
import java.util.concurrent.Executors
import kotlin.math.roundToInt

private const val BLEND_PERSIST_DEBOUNCE_MS = 60L

internal class LockscreenClockBlendHooks {
    private class RenderCall(val method: Method, val arguments: Array<Any?>)
    private val containers = WeakHashMap<View, RenderCall>()
    private val members = WeakHashMap<View, RenderCall>()
    private val transparency = ThreadLocal<Int>()
    private val live = mutableMapOf<LockscreenEditorSlider, Int>()
    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }
    private val bgExecutor by lazy { Executors.newSingleThreadExecutor() }
    private val pendingPersist = mutableMapOf<LockscreenEditorSlider, Runnable>()

    @Volatile private var observerRegistered = false
    @Volatile private var prefListenerRegistered = false
    private var prefListener: SharedPreferences.OnSharedPreferenceChangeListener? = null
    private var observedContext: Context? = null
    private var installedLoader: ClassLoader? = null

    fun install(
        loader: ClassLoader,
        prefs: SharedPreferences,
        bind: (Method, (Chain) -> Any?) -> Unit,
    ) {
        installedLoader = loader
        val utils = loader.loadClass("com.miui.clock.utils.ClockEffectUtils")
        val blur = loader.loadClass("com.miui.clock.utils.MiuiBlurUtils")
        val style = loader.loadClass("com.miui.clock.module.ClockStyleInfo")
        val effect = style.methods.firstOrNull {
            it.name in setOf("getClockEffect", "t8r") &&
                it.parameterCount == 0 && it.returnType == Integer.TYPE
        }
        val field = if (effect == null) style.getDeclaredField("clockEffect").apply { isAccessible = true } else null
        fun isBlend(bean: Any?) = bean != null && (effect?.invoke(bean) ?: field?.get(bean)) == 1
        fun isEnabled() = prefs.getBoolean(KEY_CLOCK_BLEND_TUNING, false)

        val colors = blur.declaredMethods.single {
            it.name in setOf("setMiBackgroundBlendColors", "ncyb") &&
                it.parameterCount == 2 && List::class.java.isAssignableFrom(it.parameterTypes[1])
        }
        bind(colors) { chain ->
            if (!isEnabled()) return@bind chain.proceed()
            val value = transparency.get() ?: return@bind chain.proceed()
            if (value == 0) return@bind chain.proceed()
            val colorsArg = chain.getArg(1) as? List<*> ?: return@bind chain.proceed()
            val adjusted = ArrayList<Point>(colorsArg.size)
            for (entry in colorsArg) {
                val color = entry as? Point ?: return@bind chain.proceed()
                val alpha = ((color.x ushr 24) * (100 - value) / 100f).roundToInt()
                adjusted.add(Point((color.x and 0x00ffffff) or (alpha shl 24), color.y))
            }
            chain.proceed(arrayOf(chain.getArg(0), adjusted))
        }
        for (method in utils.declaredMethods) {
            val args = method.parameterTypes
            val container = method.name in setOf("setClockEffectsContainer", "zurt") &&
                args.size >= 4 && args[0] == View::class.java && args[1] == Integer.TYPE && args[2] == style
            val member = method.name in setOf("setClockEffectsView", "fu4", "ni7", "z") &&
                args.size >= 7 && args[0] == View::class.java && args[1] == style
            if (!container && !member) continue
            bind(method) { chain ->
                val view = chain.getArg(0) as? View ?: return@bind chain.proceed()
                ensureObservers(view.context, prefs)
                val calls = if (container) containers else members
                if (!isBlend(chain.getArg(if (container) 2 else 1))) {
                    synchronized(calls) { calls.remove(view) }
                    return@bind chain.proceed()
                }
                val values = Array<Any?>(args.size) { chain.getArg(it) }
                values[0] = null
                synchronized(calls) { calls[view] = RenderCall(method, values.copyOf()) }
                if (!isEnabled()) return@bind chain.proceed()
                values[0] = view
                val slider = if (container) LockscreenEditorSlider.CLOCK_BLUR else LockscreenEditorSlider.CLOCK_TRANSPARENCY
                val level = slider.systemValue(view.context) ?: synchronized(live) { live[slider] }
                    ?: slider.read(view.context, prefs)
                if (container) {
                    values[1] = ((values[1] as Int) * level / 100f).roundToInt()
                    chain.proceed(values)
                } else {
                    val before = transparency.get()
                    transparency.set(level)
                    try { chain.proceed() } finally {
                        if (before == null) transparency.remove() else transparency.set(before)
                    }
                }
            }
        }
    }

    fun syncPicker(
        container: LinearLayout,
        template: View,
        templateSeekBar: SeekBar?,
        selected: Boolean,
        prefs: SharedPreferences,
        loader: ClassLoader? = installedLoader,
        report: (Throwable) -> Unit,
    ) {
        val context = container.context
        val appContext = context.applicationContext ?: context
        ensureObservers(appContext, prefs)
        val enabled = prefs.getBoolean(KEY_CLOCK_BLEND_TUNING, false)
        val show = enabled && selected
        val sliders = listOf(LockscreenEditorSlider.CLOCK_TRANSPARENCY, LockscreenEditorSlider.CLOCK_BLUR)
        for ((offset, slider) in sliders.withIndex()) {
            var row = container.findViewWithTag<View>(slider.key)
            val currentValue = slider.read(context, prefs)
            if (row == null && show) {
                row = editorSlider(
                    context = context,
                    slider = slider,
                    value = currentValue,
                    template = template,
                    templateSeekBar = templateSeekBar,
                    loader = loader,
                    onStop = { level ->
                        synchronized(live) { live[slider] = level }
                        pendingPersist.remove(slider)?.let { mainHandler.removeCallbacks(it) }
                        persistSlider(appContext, slider, level)
                    },
                ) { level ->
                    synchronized(live) { live[slider] = level }
                    schedulePersist(appContext, slider, level)
                    replayTracked(if (slider == LockscreenEditorSlider.CLOCK_BLUR) containers else members, report)
                } ?: continue
                val templateIndex = container.indexOfChild(template)
                val index = if (templateIndex >= 0) templateIndex + 1 + offset else container.childCount
                container.addView(row, index.coerceAtMost(container.childCount))
            } else if (row != null && show) {
                findSliderSeekBar(row)?.let { sb ->
                    if (sb.progress != currentValue) sb.progress = currentValue
                }
            }
            row?.visibility = if (show) View.VISIBLE else View.GONE
        }
    }

    private fun ensureObservers(context: Context?, prefs: SharedPreferences) {
        val appContext = context?.applicationContext ?: context
        if (appContext != null && observedContext == null) {
            observedContext = appContext
        }
        if (appContext != null && !observerRegistered) {
            synchronized(this) {
                if (!observerRegistered) {
                    runCatching {
                        val observer = object : ContentObserver(mainHandler) {
                            override fun onChange(selfChange: Boolean) {
                                refreshAllFromSystem(appContext, prefs)
                            }
                        }
                        val resolver = appContext.contentResolver
                        resolver.registerContentObserver(
                            Settings.System.getUriFor(LockscreenEditorSlider.CLOCK_TRANSPARENCY.key),
                            false,
                            observer,
                        )
                        resolver.registerContentObserver(
                            Settings.System.getUriFor(LockscreenEditorSlider.CLOCK_BLUR.key),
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
                    val watched = setOf(
                        KEY_CLOCK_BLEND_TUNING,
                        LockscreenEditorSlider.CLOCK_TRANSPARENCY.key,
                        LockscreenEditorSlider.CLOCK_BLUR.key,
                    )
                    val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
                        if (key !in watched) return@OnSharedPreferenceChangeListener
                        val ctx = observedContext ?: return@OnSharedPreferenceChangeListener
                        mainHandler.post { refreshAllFromSystem(ctx, prefs) }
                    }
                    prefListener = listener
                    runCatching {
                        prefs.registerOnSharedPreferenceChangeListener(listener)
                        prefListenerRegistered = true
                    }
                }
            }
        }
    }

    private fun refreshAllFromSystem(context: Context, prefs: SharedPreferences) {
        synchronized(live) {
            live[LockscreenEditorSlider.CLOCK_TRANSPARENCY] = LockscreenEditorSlider.CLOCK_TRANSPARENCY.read(context, prefs)
            live[LockscreenEditorSlider.CLOCK_BLUR] = LockscreenEditorSlider.CLOCK_BLUR.read(context, prefs)
        }
        replayTracked(containers) {}
        replayTracked(members) {}
    }

    private fun replayTracked(calls: WeakHashMap<View, RenderCall>, report: (Throwable) -> Unit) {
        val snapshots = synchronized(calls) { calls.map { it.key to it.value } }
        for ((view, call) in snapshots) {
            if (!view.isAttachedToWindow) continue
            runCatching {
                val args = call.arguments.copyOf()
                args[0] = view
                call.method.invoke(null, *args)
                view.invalidate()
            }.onFailure(report)
        }
    }

    private fun schedulePersist(appContext: Context, slider: LockscreenEditorSlider, level: Int) {
        pendingPersist.remove(slider)?.let { mainHandler.removeCallbacks(it) }
        val task = Runnable {
            pendingPersist.remove(slider)
            persistSlider(appContext, slider, level)
        }
        pendingPersist[slider] = task
        mainHandler.postDelayed(task, BLEND_PERSIST_DEBOUNCE_MS)
    }

    private fun persistSlider(appContext: Context, slider: LockscreenEditorSlider, level: Int) {
        if (slider.save(appContext, level, allowRootFallback = false)) return
        bgExecutor.execute {
            slider.save(appContext, level, allowRootFallback = true)
        }
    }
}
