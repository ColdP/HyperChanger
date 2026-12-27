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

    /** 已 hook 的 onViewAdded 方法，避免沿父类链重复注册同一方法。 */
    private val hookedMethods = Collections.synchronizedSet(HashSet<Method>())
    /** 负一屏自研卡片的候选宿主类（含子类），回调里按实例类型过滤。 */
    private val assistantTargetClasses = Collections.synchronizedSet(HashSet<Class<*>>())
    /** 每个 host 首次命中的卡片底色 View；RemoteViews 恢复背景时据此再次清空。 */
    private val glassTargets = Collections.synchronizedMap(WeakHashMap<View, View>())
    /** 每个 host 已输出“未命中”诊断到第几轮，避免刷日志。 */
    private val missLoggedPass = Collections.synchronizedMap(WeakHashMap<View, Int>())
    private val layoutListeners =
        Collections.synchronizedMap(WeakHashMap<View, View.OnLayoutChangeListener>())
    private val lastLayoutAt = Collections.synchronizedMap(WeakHashMap<View, Long>())
    private val analyzeRunnables =
        Collections.synchronizedMap(WeakHashMap<View, Array<Runnable?>>())
    private val layoutRunnables = Collections.synchronizedMap(WeakHashMap<View, Runnable>())
    private val bitmapStatCache =
        Collections.synchronizedMap(WeakHashMap<android.graphics.Bitmap, BitmapStat>())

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
        // 快递助手 / 米家环境信息等服务卡片可能是 MAML 或 ServiceDelivery 动态模板，
        // 且 onViewAdded 常声明在父类，因此先收集候选类，再沿各自父类链找到声明了
        // onViewAdded 的 app 层方法统一 hook，回调里按候选实例类型过滤（不碰框架 ViewGroup）。
        val assistantClassNames = listOf(
            "com.miui.personalassistant.core.view.WidgetHostView",
            "com.miui.personalassistant.core.view.MaMlHostView",
            "com.miui.personalassistant.core.view.BaseWidgetHostView",
            "com.miui.personalassistant.core.view.WidgetView",
            "com.miui.personalassistant.core.view.MaMlView",
            "com.miui.personalassistant.service.servicedelivery.ServiceDeliveryWidgetCard",
            "com.miui.personalassistant.service.servicedelivery.ServiceDeliveryCardView",
            "com.miui.personalassistant.service.servicedelivery.ServiceDeliveryBaseCard",
            "com.miui.personalassistant.card.service.ServiceCardView",
            "com.miui.personalassistant.widget.WidgetHostView",
        )
        assistantClassNames.forEach { name ->
            runCatching { assistantTargetClasses.add(loader.loadClass(name)) }
        }
        val methodsToHook = LinkedHashSet<Method>()
        assistantTargetClasses.forEach { cls ->
            generateSequence(cls) { it.superclass }.take(8).forEach { c ->
                // 只 hook 应用层基类，避免全局 hook android.view.ViewGroup.onViewAdded。
                if (c.name.startsWith("android.") || c.name.startsWith("java.")) return@forEach
                runCatching { c.getDeclaredMethod("onViewAdded", View::class.java) }
                    .getOrNull()?.let { methodsToHook.add(it) }
            }
        }
        methodsToHook.forEach { method ->
            if (!hookedMethods.add(method)) return@forEach
            hookDeoptimized(method)
                .setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("widget-black-glass:assistant-added:${method.declaringClass.simpleName}")
                .intercept { chain ->
                    val result = chain.proceed()
                    if (enabled) {
                        (chain.thisObject as? View)?.let { v ->
                            if (assistantTargetClasses.any { it.isInstance(v) }) {
                                schedule(v, "assistant-added")
                            }
                        }
                    }
                    result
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
            // MAML / 服务卡片的背景与数据异步下发，多试几轮覆盖“先加视图后设背景”。
            listOf(90L, 430L, 1000L, 1800L).forEachIndexed { pass, delay ->
                host.removeCallbacks(delayedRunnable(host, reason, pass))
                host.postDelayed(delayedRunnable(host, reason, pass), delay)
            }
            attachLayoutListener(host, reason)
        }
    }

    private fun delayedRunnable(host: View, reason: String, pass: Int): Runnable {
        val array = analyzeRunnables.getOrPut(host) { arrayOfNulls<Runnable?>(4) }
        return array[pass] ?: Runnable { analyze(host, reason, pass) }.also { array[pass] = it }
    }

    private fun attachLayoutListener(host: View, reason: String) {
        if (layoutListeners.containsKey(host)) return
        val listener = View.OnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
            val now = System.currentTimeMillis()
            val last = lastLayoutAt[host] ?: 0L
            if (now - last < 350) return@OnLayoutChangeListener
            lastLayoutAt[host] = now
            v.removeCallbacks(layoutRunnable(host, reason))
            v.postDelayed(layoutRunnable(host, reason), 260)
        }
        layoutListeners[host] = listener
        host.addOnLayoutChangeListener(listener)
    }

    private fun layoutRunnable(host: View, reason: String): Runnable =
        layoutRunnables.getOrPut(host) { Runnable { analyze(host, reason, 2) } }

    private fun analyze(host: View, reason: String, pass: Int) {
        if (!enabled) return
        runCatching {
            if (host.width <= 0 || host.height <= 0) return
            if (dumped.add(host)) dumpHost(host, reason)

            var target = glassTargets[host]
            if (target == null || !target.isAttachedToWindow) {
                target = findCardBackground(host) ?: run {
                    logMiss(host, reason, pass)
                    return
                }
                glassTargets[host] = target
            }

            // 仅把“不透明”的深色底置透明；本身半透明的填充保留色调，只开模糊。
            // 每次都按当前背景判断：RemoteViews 重新 apply 把深色底画回来时可再次清空。
            val desc = describeBackground(target.background)
            if (desc?.dark == true && desc.opaque) {
                if (!savedBg.containsKey(target)) savedBg[target] = target.background
                target.background = ColorDrawable(Color.TRANSPARENT)
            }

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
                    "bg=${desc?.kind}/dark=${desc?.dark}/opaque=${desc?.opaque}/a=${desc?.alpha} " +
                    "bgWas=${bgDesc(savedBg[target])}",
            )
        }.onFailure { log("analyze failed", it) }
    }

    /** Largest dark backdrop covering most of the host; accepts gradients/bitmaps/layers. */
    private fun findCardBackground(host: View): View? {
        val hw = host.width
        val hh = host.height
        if (hw <= 0 || hh <= 0) return null
        var best: View? = null
        var bestArea = 0L
        val queue = ArrayDeque<Pair<View, Int>>()
        queue.add(host to 0)
        var visited = 0
        while (queue.isNotEmpty() && visited < 520) {
            val (view, depth) = queue.removeFirst()
            visited++
            if (depth <= 6) {
                val desc = describeBackground(view.background)
                if (desc?.dark == true) {
                    val area = view.width.toLong() * view.height
                    if (view.width >= hw * 0.55f &&
                        view.height >= hh * 0.45f &&
                        area >= hw.toLong() * hh * 0.30f &&
                        area > bestArea
                    ) {
                        best = view
                        bestArea = area
                    }
                }
                if (depth < 6 && view is ViewGroup) {
                    for (i in 0 until view.childCount) {
                        queue.add(view.getChildAt(i) to depth + 1)
                    }
                }
            }
        }
        if (best != null) return best

        // 部分卡片把圆角底色画在外层容器（host 的 parent），向上找 2 层尺寸接近的深色容器。
        var parent = host.parent as? View
        var up = 0
        while (parent != null && up < 2) {
            val desc = describeBackground(parent.background)
            if (desc?.dark == true) {
                val pw = parent.width
                val ph = parent.height
                if (pw >= hw * 0.85f && ph >= hh * 0.85f &&
                    pw <= hw * 1.25f && ph <= hh * 1.25f
                ) {
                    return parent
                }
            }
            parent = parent.parent as? View
            up++
        }
        return null
    }

    private data class BgInfo(
        val dark: Boolean,
        val opaque: Boolean,
        val alpha: Int,
        val kind: String,
    )

    /**
     * 解析卡片背景：支持纯色、渐变（含 gradientColors）、位图、Layer/StateList/
     * Ripple/Inset 等包装。位图按采样平均亮度判断，透明像素不计入。
     */
    private fun describeBackground(drawable: Drawable?): BgInfo? {
        if (drawable == null) return null
        val colors = ArrayList<Int>()
        val bitmaps = ArrayList<android.graphics.Bitmap>()
        collectBackground(drawable, colors, bitmaps, 0)
        val alpha = runCatching { drawable.alpha }.getOrDefault(255).coerceIn(0, 255)

        if (bitmaps.isNotEmpty()) {
            val stat = bitmaps.map { bitmapStats(it) }.minByOrNull { it.lum } ?: return null
            // 几乎全透明的位图不算背景，避免抢占真正的深色卡片子容器。
            if (stat.coverage < 0.10f) return BgInfo(false, false, alpha, "bitmap-transparent")
            return BgInfo(stat.lum < 0.34f, alpha >= 235, alpha, "bitmap")
        }
        if (colors.isNotEmpty()) {
            // 只把 alpha>=80 的颜色当作有效底色；全透明/极淡的根背景不参与选 target，
            // 否则面积最大的透明根容器会盖过真正的深色卡片子 View。
            val effective = colors.filter { Color.alpha(it) >= 80 }
            if (effective.isEmpty()) {
                return BgInfo(false, false, alpha, "color-transparent")
            }
            val darkest = effective.minByOrNull { colorLuminance(it) } ?: return null
            val lum = colorLuminance(darkest)
            val effectiveAlpha = minOf(alpha, Color.alpha(darkest))
            return BgInfo(lum < 0.34f, effectiveAlpha >= 235, effectiveAlpha, "color")
        }
        return BgInfo(false, false, alpha, drawable.javaClass.simpleName)
    }

    private fun collectBackground(
        drawable: Drawable?,
        colors: MutableList<Int>,
        bitmaps: MutableList<android.graphics.Bitmap>,
        depth: Int,
    ) {
        if (drawable == null || depth > 5) return
        when (drawable) {
            is ColorDrawable -> colors.add(drawable.color)
            is GradientDrawable -> {
                runCatching { drawable.color?.defaultColor }.getOrNull()?.let { colors.add(it) }
                runCatching { drawable.colors }.getOrNull()?.forEach { colors.add(it) }
            }
            is android.graphics.drawable.BitmapDrawable ->
                drawable.bitmap?.let { bitmaps.add(it) }
            is android.graphics.drawable.LayerDrawable ->
                for (i in 0 until drawable.numberOfLayers) {
                    collectBackground(drawable.getDrawable(i), colors, bitmaps, depth + 1)
                }
            is android.graphics.drawable.StateListDrawable ->
                collectBackground(drawable.current, colors, bitmaps, depth + 1)
            is android.graphics.drawable.DrawableWrapper ->
                collectBackground(drawable.drawable, colors, bitmaps, depth + 1)
            else -> Unit
        }
    }

    private fun colorLuminance(color: Int): Float {
        val r = Color.red(color) / 255f
        val g = Color.green(color) / 255f
        val b = Color.blue(color) / 255f
        return 0.299f * r + 0.587f * g + 0.114f * b
    }

    private data class BitmapStat(val lum: Float, val coverage: Float)

    private fun bitmapStats(bitmap: android.graphics.Bitmap): BitmapStat {
        bitmapStatCache[bitmap]?.let { return it }
        val stat = runCatching {
            val size = 16
            val scaled = if (bitmap.width == size && bitmap.height == size) {
                bitmap
            } else {
                android.graphics.Bitmap.createScaledBitmap(bitmap, size, size, true)
            }
            val pixels = IntArray(size * size)
            scaled.getPixels(pixels, 0, size, 0, 0, size, size)
            var sum = 0f
            var opaque = 0
            for (c in pixels) {
                val a = Color.alpha(c)
                if (a <= 30) continue
                opaque++
                sum += colorLuminance(c) * (a / 255f)
            }
            if (scaled !== bitmap) scaled.recycle()
            val coverage = opaque.toFloat() / (size * size)
            // lum 为按 alpha 加权、透明区计 0 的平均亮度；coverage 为有效像素占比。
            BitmapStat(sum / (size * size), coverage)
        }.getOrDefault(BitmapStat(1f, 0f))
        bitmapStatCache[bitmap] = stat
        return stat
    }

    /** 未命中时记录宿主内全部背景类型与父链，便于下一轮精准定位。 */
    private fun logMiss(host: View, reason: String, pass: Int) {
        val last = missLoggedPass[host] ?: -1
        if (pass <= last) return
        missLoggedPass[host] = pass
        runCatching {
            val types = LinkedHashSet<String>()
            val queue = ArrayDeque<View>()
            queue.add(host)
            var count = 0
            while (queue.isNotEmpty() && count < 220) {
                val v = queue.removeFirst()
                count++
                v.background?.let { types.add("${bgDesc(it)}@${v.javaClass.simpleName}") }
                if (v is ViewGroup) {
                    for (i in 0 until v.childCount) queue.add(v.getChildAt(i))
                }
            }
            val parents = generateSequence(host.parent as? View) { it.parent as? View }
                .take(3)
                .map {
                    "${it.javaClass.simpleName}(${it.width}x${it.height},bg=${bgDesc(it.background)})"
                }
                .toList()
            SidebarDiagFile.append(
                "WidgetGlass",
                "miss reason=$reason pass=$pass host=${host.javaClass.name} " +
                    "size=${host.width}x${host.height} bgTypes=$types parents=$parents",
            )
        }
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
            appendTree(sb, host, 0, 7, intArrayOf(0))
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
        if (depth > maxDepth || counter[0] >= 420) return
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

    private fun bgDesc(drawable: Drawable?): String {
        if (drawable == null) return "null"
        val alpha = runCatching { drawable.alpha }.getOrDefault(-1)
        val base = when (drawable) {
            is ColorDrawable -> "color#${Integer.toHexString(drawable.color)}"
            is GradientDrawable -> {
                val solid = runCatching { drawable.color?.defaultColor }.getOrNull()
                when {
                    solid != null -> "grad#${Integer.toHexString(solid)}"
                    else -> runCatching { drawable.colors }.getOrNull()?.let { cs ->
                        "grad[" + cs.joinToString(",") { Integer.toHexString(it) } + "]"
                    } ?: "gradient"
                }
            }
            is android.graphics.drawable.LayerDrawable -> "layer(${drawable.numberOfLayers})"
            is android.graphics.drawable.BitmapDrawable ->
                "bitmap(${drawable.bitmap?.width}x${drawable.bitmap?.height})"
            is android.graphics.drawable.StateListDrawable -> "state-list"
            is android.graphics.drawable.DrawableWrapper ->
                "wrap(${drawable.javaClass.simpleName})"
            else -> drawable.javaClass.simpleName
        }
        return if (alpha in 0..255 && alpha != 255) "$base#a$alpha" else base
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
