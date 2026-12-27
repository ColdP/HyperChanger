// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.os4.systemuihook

import android.content.ComponentName
import android.content.SharedPreferences
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.view.ViewGroup
import io.github.libxposed.api.XposedInterface.ExceptionMode
import io.github.libxposed.api.XposedInterface.HookBuilder
import io.github.libxposed.api.XposedModule
import java.lang.reflect.Executable
import java.lang.reflect.Method
import java.util.Collections
import java.util.Locale
import java.util.WeakHashMap

/**
 * Best-effort glass for AppWidget cards whose RemoteViews root paints an opaque
 * dark background (express delivery / smart-home / screen-time / calendar cards).
 *
 * The assistant capability hook only flips `supportBackgroundBlur`; an opaque card
 * background still hides the sampled blur. This hook:
 *  1. records the real widget provider + view tree + background drawables to the
 *     public Downloads folder for precise follow-up, and
 *  2. when the user enabled the Android-widget glass unlock, makes a card-level
 *     solid dark background transparent and opts the host into pass-window blur
 *     plus MIUI background blur.
 *
 * Everything is protective, main-thread only and bounded; it never throws into a
 * hook and never touches bitmap/image backgrounds or inner buttons.
 */
internal class WidgetBlackGlassHooks(
    private val module: XposedModule,
    private val hookDeoptimized: (Executable) -> HookBuilder,
    private val logTag: String,
) {
    private var installed = false

    @Volatile
    private var enabled = false

    private val dumped = Collections.synchronizedSet(
        Collections.newSetFromMap(WeakHashMap<View, Boolean>()),
    )
    private val savedBg = Collections.synchronizedMap(WeakHashMap<View, Drawable>())
    private val intMethods = HashMap<String, Method?>()

    fun install(loader: ClassLoader, preferences: SharedPreferences) {
        if (installed) return
        installed = true
        refresh(preferences)
        preferences.registerOnSharedPreferenceChangeListener { _, key ->
            if (key == null ||
                key.startsWith(WIDGET_SETTINGS_PREFIX) ||
                key.startsWith(ASSISTANT_WIDGET_GLASS_PREFIX)
            ) {
                refresh(preferences)
            }
        }

        // Standard AppWidget host used by both the launcher (com.miui.home) and
        // the personal assistant. Covers RemoteViews-driven cards.
        runCatching {
            val host = loader.loadClass("android.appwidget.AppWidgetHostView")
            host.declaredMethods.filter { m ->
                m.name == "updateAppWidget" &&
                    m.parameterTypes.any { it.name == "android.widget.RemoteViews" }
            }.forEach { m ->
                hookDeoptimized(m)
                    .setExceptionMode(ExceptionMode.PROTECTIVE)
                    .setId("widget-black-glass:host-update:${m.parameterCount}")
                    .intercept { chain ->
                        val result = chain.proceed()
                        if (enabled) (chain.thisObject as? View)?.let { schedule(it, "update") }
                        result
                    }
            }
            runCatching {
                val onAdded = host.getDeclaredMethod("onViewAdded", View::class.java)
                hookDeoptimized(onAdded)
                    .setExceptionMode(ExceptionMode.PROTECTIVE)
                    .setId("widget-black-glass:host-added")
                    .intercept { chain ->
                        val result = chain.proceed()
                        if (enabled) (chain.thisObject as? View)?.let { schedule(it, "added") }
                        result
                    }
            }
        }.onFailure { log("AppWidgetHostView hook unavailable", it) }

        // Assistant self-drawn cards that are not standard AppWidgetHostViews.
        listOf(
            "com.miui.personalassistant.core.view.WidgetHostView",
            "com.miui.personalassistant.core.view.MaMlHostView",
            "com.miui.personalassistant.service.servicedelivery.ServiceDeliveryWidgetCard",
        ).forEach { className ->
            runCatching {
                val cls = loader.loadClass(className)
                // Only hook an override declared on this exact class; hooking an
                // inherited ViewGroup.onViewAdded would be global and too broad.
                val onAdded = cls.getDeclaredMethod("onViewAdded", View::class.java)
                hookDeoptimized(onAdded)
                    .setExceptionMode(ExceptionMode.PROTECTIVE)
                    .setId("widget-black-glass:assistant-added:${className.substringAfterLast('.')}")
                    .intercept { chain ->
                        val result = chain.proceed()
                        if (enabled) (chain.thisObject as? View)?.let { schedule(it, "assistant-added") }
                        result
                    }
            }
        }

        SidebarDiagFile.append(
            "WidgetGlass",
            "installed process=${runCatching { android.app.Application.getProcessName() }.getOrNull()} enabled=$enabled",
        )
    }

    private fun refresh(preferences: SharedPreferences) {
        val widget = readWidgetSettings(preferences)
        val assistant = runCatching { readWidgetGlassSettings(preferences).glass.enabled }.getOrDefault(false)
        enabled = widget.androidGlass || assistant
    }

    private fun schedule(host: View, reason: String) {
        runCatching {
            host.postDelayed({ analyze(host, reason, 0) }, 90)
            host.postDelayed({ analyze(host, reason, 1) }, 430)
        }
    }

    private fun analyze(host: View, reason: String, pass: Int) {
        if (!enabled) return
        runCatching {
            if (host.width <= 0 || host.height <= 0) return
            if (dumped.add(host)) dumpHost(host, reason)

            // Only act when a card-level opaque dark solid background is present.
            // After we make it transparent this returns early; a RemoteViews
            // re-apply that restores the dark drawable is handled on the next pass.
            val target = findCardBackground(host) ?: return
            if (!savedBg.containsKey(target)) savedBg[target] = target.background
            target.background = ColorDrawable(Color.TRANSPARENT)

            enablePassWindowBlur(host)
            val radius = (70f * host.resources.displayMetrics.density).toInt().coerceIn(24, 320)
            val blurTarget = callInt(target, "setMiBackgroundBlurMode", 1)
            val blurRadius = callInt(target, "setMiBackgroundBlurRadius", radius)
            val viewBlur = callInt(target, "setMiViewBlurMode", 1)
            // Some MIUI builds attach the blur to the host rather than the card root.
            val hostMode = callInt(host, "setMiBackgroundBlurMode", 1)
            val hostViewMode = callInt(host, "setMiViewBlurMode", 1)

            SidebarDiagFile.append(
                "WidgetGlass",
                "glass try reason=$reason pass=$pass target=${target.javaClass.name} " +
                    "size=${target.width}x${target.height} radius=$radius " +
                    "targetBlur=$blurTarget/$blurRadius/$viewBlur hostBlur=$hostMode/$hostViewMode " +
                    "bgWas=${bgDesc(savedBg[target])}",
            )
        }.onFailure { log("analyze failed", it) }
    }

    /** Largest solid dark backdrop covering most of the host; ignores bitmaps/inner controls. */
    private fun findCardBackground(host: View): View? {
        val hw = host.width
        val hh = host.height
        if (hw <= 0 || hh <= 0) return null
        var best: View? = null
        var bestArea = 0L
        val queue = ArrayDeque<Pair<View, Int>>()
        queue.add(host to 0)
        var visited = 0
        while (queue.isNotEmpty() && visited < 240) {
            val (view, depth) = queue.removeFirst()
            visited++
            if (depth <= 3) {
                if (solidDarkColor(view.background) != null) {
                    val area = view.width.toLong() * view.height
                    if (view.width >= hw * 0.7f &&
                        view.height >= hh * 0.55f &&
                        area >= hw.toLong() * hh * 0.5f &&
                        area > bestArea
                    ) {
                        best = view
                        bestArea = area
                    }
                }
                if (depth < 3 && view is ViewGroup) {
                    for (i in 0 until view.childCount) {
                        queue.add(view.getChildAt(i) to depth + 1)
                    }
                }
            }
        }
        return best
    }

    private fun solidDarkColor(drawable: Drawable?): Int? {
        val color = when (drawable) {
            is ColorDrawable -> drawable.color
            is GradientDrawable -> runCatching { drawable.color?.defaultColor }.getOrNull()
            else -> null
        } ?: return null
        if (Color.alpha(color) != 255) return null
        val r = Color.red(color) / 255f
        val g = Color.green(color) / 255f
        val b = Color.blue(color) / 255f
        val luminance = 0.299f * r + 0.587f * g + 0.114f * b
        return if (luminance < 0.30f) color else null
    }

    private fun dumpHost(host: View, reason: String) {
        runCatching {
            val sb = StringBuilder()
            sb.append("==== widget host dump reason=").append(reason).append(" ====\n")
            sb.append("host=").append(host.javaClass.name)
                .append(" size=").append(host.width).append('x').append(host.height)
                .append(" bg=").append(bgDesc(host.background)).append('\n')

            var provider: ComponentName? = runCatching {
                val field = host.javaClass.getDeclaredField("mAppWidgetInfo").apply { isAccessible = true }
                val info = field.get(host) ?: return@runCatching null
                info.javaClass.getField("provider").get(info) as? ComponentName
            }.getOrNull()
            if (provider == null) {
                provider = runCatching {
                    val id = host.javaClass.getMethod("getAppWidgetId").invoke(host) as Int
                    android.appwidget.AppWidgetManager.getInstance(host.context)
                        .getAppWidgetInfo(id)?.provider
                }.getOrNull()
            }
            sb.append("provider=").append(provider?.flattenToString() ?: "unknown").append('\n')
            appendTree(sb, host, 0, 6, intArrayOf(0))
            SidebarDiagFile.append("WidgetGlass", sb.toString())
        }
    }

    private fun appendTree(
        sb: StringBuilder,
        view: View,
        depth: Int,
        maxDepth: Int,
        counter: IntArray,
    ) {
        if (depth > maxDepth || counter[0] >= 320) return
        counter[0]++
        val indent = "  ".repeat(depth)
        val idName = if (view.id != View.NO_ID) {
            runCatching { view.resources.getResourceEntryName(view.id) }.getOrNull()
        } else {
            null
        }
        sb.append(indent).append(view.javaClass.simpleName)
            .append(" [").append(view.width).append('x').append(view.height)
            .append(" vis=").append(view.visibility)
            .append(" a=").append(String.format(Locale.US, "%.2f", view.alpha))
            .append(" bg=").append(bgDesc(view.background))
        if (idName != null) sb.append(" id=").append(idName)
        sb.append('\n')
        if (view is ViewGroup && depth < maxDepth) {
            for (i in 0 until view.childCount) {
                appendTree(sb, view.getChildAt(i), depth + 1, maxDepth, counter)
            }
        }
    }

    private fun bgDesc(drawable: Drawable?): String = when (drawable) {
        null -> "null"
        is ColorDrawable -> "color#${Integer.toHexString(drawable.color)}"
        is GradientDrawable -> {
            val solid = runCatching { drawable.color?.defaultColor }.getOrNull()
            if (solid != null) "grad#${Integer.toHexString(solid)}" else "gradient"
        }
        is android.graphics.drawable.LayerDrawable -> "layer(${drawable.numberOfLayers})"
        is android.graphics.drawable.BitmapDrawable -> "bitmap"
        else -> drawable.javaClass.simpleName
    }

    private fun callInt(view: View, name: String, value: Int): Boolean {
        val method = findIntMethod(name) ?: return false
        return runCatching { method.invoke(view, value); true }.getOrDefault(false)
    }

    private fun findIntMethod(name: String): Method? {
        intMethods[name]?.let { return it }
        val method = runCatching {
            View::class.java.getMethod(name, Int::class.javaPrimitiveType)
        }.getOrNull() ?: runCatching {
            View::class.java.getDeclaredMethod(name, Int::class.javaPrimitiveType).apply { isAccessible = true }
        }.getOrNull()
        intMethods[name] = method
        return method
    }

    /** Mirrors PortalHooks: opt the window into sampling content behind it. */
    private fun enablePassWindowBlur(view: View) {
        val setter = runCatching {
            View::class.java.getMethod("setPassWindowBlurEnabled", Boolean::class.javaPrimitiveType)
        }.getOrNull() ?: return
        if (setter.invoke(view, true) != false) return
        val root = runCatching { View::class.java.getMethod("getViewRootImpl").invoke(view) }.getOrNull()
        if (root != null) {
            runCatching {
                val filter = root.javaClass.getDeclaredField("mPassWindowBlurFilterData").apply { isAccessible = true }
                val previous = filter.get(root) as? String
                val pkg = view.context.packageName
                if (previous == null || !previous.contains(pkg)) {
                    filter.set(root, if (previous.isNullOrEmpty()) pkg else "$previous,$pkg")
                }
            }
        }
        if (setter.invoke(view, true) != false) return
        runCatching {
            View::class.java.getDeclaredField("mNeedPassWindowBlur").apply { isAccessible = true }
                .getBoolean(view)
        }
    }

    private fun log(message: String, error: Throwable) =
        HookModuleLogger.log(module, ModuleLog.WARN, logTag, message, error)
}
