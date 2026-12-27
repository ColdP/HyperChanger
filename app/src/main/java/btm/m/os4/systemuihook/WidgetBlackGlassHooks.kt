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
    private val intMethods = HashMap<String, Method?>()

    /** 已接管的 drawable 背景容器；RemoteViews 恢复背景时按目标 alpha 重新压制。 */
    private val managedBgViews = Collections.synchronizedSet(
        Collections.newSetFromMap(WeakHashMap<View, Boolean>()),
    )
    /** 已接管的全屏位图背景 ImageView（快递 express_image_view_bg / 米家 bvi）。 */
    private val managedImageViews = Collections.synchronizedSet(
        Collections.newSetFromMap(WeakHashMap<View, Boolean>()),
    )
    /** 每个接管 View 的目标 alpha（drawable 与 image 分别取值）。 */
    private val managedAlpha = Collections.synchronizedMap(WeakHashMap<View, Int>())

    /** 与系统半透明卡片（grad#731a1a1b，alpha=115）对齐的玻璃底色。 */
    private val glassAlpha = 115
    /** 已存在不透明深色容器充当 scrim 时，装饰位图进一步弱化，避免双层叠加过实。 */
    private val imageAlphaWithScrim = 82
    /** 只有位图、没有深色容器时，位图保留更高不透明度以保证文字对比。 */
    private val imageAlphaStandalone = 120

    /** 已 hook 的 onViewAdded 方法，避免沿父类链重复注册同一方法。 */
    private val hookedMethods = Collections.synchronizedSet(HashSet<Method>())
    /** 负一屏自研卡片的候选宿主类（含子类），回调里按实例类型过滤。 */
    private val assistantTargetClasses = Collections.synchronizedSet(HashSet<Class<*>>())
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

        // RemoteViews 每次刷新都会重新 setBackground / setImageDrawable，把半透明底画回不透明；
        // 对已接管的背景 View 即时重新压制，避免“改完又被系统恢复”。
        installRestoreHooks()

        SidebarDiagFile.append(
            "WidgetGlass",
            "installed process=${runCatching { android.app.Application.getProcessName() }.getOrNull()} enabled=$enabled",
        )
    }

    /**
     * 全局但 O(1) 过滤的恢复拦截：只有我们已经接管的背景 View 才会被重新施加 alpha，
     * 其余 View 的 setBackground / setImage* 直接放行。PROTECTIVE 模式保证绝不影响系统绘制。
     */
    private fun installRestoreHooks() {
        runCatching {
            val viewCls = View::class.java
            val setBg = viewCls.getMethod("setBackground", Drawable::class.java)
            hookDeoptimized(setBg)
                .setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("widget-black-glass:restore-bg")
                .intercept { chain ->
                    val result = chain.proceed()
                    val v = chain.thisObject as? View
                    if (v != null && managedBgViews.contains(v)) {
                        val alpha = managedAlpha[v] ?: glassAlpha
                        runCatching {
                            v.background?.mutate()?.let { it.alpha = alpha }
                            v.invalidate()
                        }
                    }
                    result
                }
            val setBgRes = viewCls.getMethod("setBackgroundResource", Int::class.javaPrimitiveType)
            hookDeoptimized(setBgRes)
                .setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("widget-black-glass:restore-bgres")
                .intercept { chain ->
                    val result = chain.proceed()
                    val v = chain.thisObject as? View
                    if (v != null && managedBgViews.contains(v)) {
                        val alpha = managedAlpha[v] ?: glassAlpha
                        runCatching {
                            v.background?.mutate()?.let { it.alpha = alpha }
                            v.invalidate()
                        }
                    }
                    result
                }
            val imageCls = android.widget.ImageView::class.java
            listOf(
                imageCls.getMethod("setImageDrawable", Drawable::class.java),
                imageCls.getMethod("setImageResource", Int::class.javaPrimitiveType),
                imageCls.getMethod("setImageBitmap", android.graphics.Bitmap::class.java),
            ).forEach { method ->
                hookDeoptimized(method)
                    .setExceptionMode(ExceptionMode.PROTECTIVE)
                    .setId("widget-black-glass:restore-img:${method.name}")
                    .intercept { chain ->
                        val result = chain.proceed()
                        val v = chain.thisObject as? View
                        if (v != null && managedImageViews.contains(v)) {
                            val alpha = managedAlpha[v] ?: imageAlphaStandalone
                            runCatching { (v as? android.widget.ImageView)?.let { it.imageAlpha = alpha } }
                        }
                        result
                    }
            }
        }.onFailure { log("restore hooks unavailable", it) }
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

            val layers = findBackgroundLayers(host)
            if (layers.isEmpty()) {
                logMiss(host, reason, pass)
                return
            }

            // 已有不透明深色容器（会被降为半透明 scrim）时，全屏装饰位图进一步弱化，避免双层过实。
            val hasOpaqueScrim = layers.any { !it.isImage && it.info?.opaque == true }

            layers.forEach { layer ->
                val v = layer.view
                if (layer.isImage) {
                    applyImageAlpha(v, if (hasOpaqueScrim) imageAlphaWithScrim else imageAlphaStandalone)
                } else {
                    // 仅把“不透明”深色底降到半透明；本身半透明的系统玻璃底（如 grad#731a1a1b）保持原样。
                    if (layer.info?.dark == true && layer.info.opaque) {
                        applyDrawableAlpha(v, glassAlpha)
                    }
                }
                applyBlur(v)
            }
            applyBlur(host)
            (host.parent as? View)?.let { applyBlur(it) }

            val summary = layers.joinToString(";") { l ->
                val detail = if (l.isImage) {
                    "imgA=${(l.view as? android.widget.ImageView)?.imageAlpha}"
                } else {
                    "bg=${bgDesc(l.view.background)}"
                }
                "${l.view.javaClass.simpleName}[${l.view.width}x${l.view.height},$detail]"
            }
            SidebarDiagFile.append(
                "WidgetGlass",
                "glass try reason=$reason pass=$pass layers=$summary " +
                    "hostBlur=${callInt(host, "setMiBackgroundBlurMode", 1)}/" +
                    "${callInt(host, "setMiViewBlurMode", 1)}",
            )
        }.onFailure { log("analyze failed", it) }
    }

    /** 把 drawable 背景整体降到目标 alpha（保留颜色/渐变/圆角结构），并登记防恢复。 */
    private fun applyDrawableAlpha(v: View, alpha: Int) {
        managedBgViews.add(v)
        managedAlpha[v] = alpha
        runCatching {
            v.background?.mutate()?.let { it.alpha = alpha }
            v.invalidate()
        }
    }

    /** 把全屏位图 ImageView 的图像降到目标 alpha（setImageAlpha 不影响共享 drawable）。 */
    private fun applyImageAlpha(v: View, alpha: Int) {
        managedImageViews.add(v)
        managedAlpha[v] = alpha
        runCatching {
            (v as? android.widget.ImageView)?.let { it.imageAlpha = alpha }
            v.invalidate()
        }
    }

    /** 开启 MIUI 背景/视图模糊与窗口穿透模糊；不同 ROM 方法缺失时静默跳过。 */
    private fun applyBlur(v: View) {
        enablePassWindowBlur(v)
        val radius = (70f * v.resources.displayMetrics.density).toInt().coerceIn(24, 320)
        callInt(v, "setMiBackgroundBlurMode", 1)
        callInt(v, "setMiBackgroundBlurRadius", radius)
        callInt(v, "setMiViewBlurMode", 1)
    }

    /**
     * 收集铺满卡片的背景层：
     *  - 深色 drawable 背景容器（纯色/渐变/层叠，含 id=background）；
     *  - 全屏位图 ImageView（快递 express_image_view_bg、米家 bvi 这类“图片当底色”，
     *    其 imageDrawable 不是 View.background，旧逻辑会漏掉）。
     * 父链向上再找 2 层尺寸接近的深色圆角容器。
     */
    private fun findBackgroundLayers(host: View): List<BgLayer> {
        val hw = host.width
        val hh = host.height
        if (hw <= 0 || hh <= 0) return emptyList()
        val hostArea = hw.toLong() * hh
        val layers = LinkedHashMap<View, BgLayer>()

        val queue = ArrayDeque<Pair<View, Int>>()
        queue.add(host to 0)
        var visited = 0
        while (queue.isNotEmpty() && visited < 520) {
            val (view, depth) = queue.removeFirst()
            visited++
            if (depth <= 6) {
                val area = view.width.toLong() * view.height
                val largeEnough = view.width >= hw * 0.55f &&
                    view.height >= hh * 0.45f &&
                    area >= hostArea * 0.30f
                if (largeEnough) {
                    val bgInfo = describeBackground(view.background)
                    if (bgInfo?.dark == true && !layers.containsKey(view)) {
                        layers[view] = BgLayer(view, false, bgInfo)
                    }
                    if (view is android.widget.ImageView && view.drawable != null &&
                        view.width >= hw * 0.80f && view.height >= hh * 0.80f
                    ) {
                        val imgInfo = describeBackground(view.drawable)
                        if (imgInfo?.dark == true && !layers.containsKey(view)) {
                            layers[view] = BgLayer(view, true, imgInfo)
                        }
                    }
                }
                if (depth < 6 && view is ViewGroup) {
                    for (i in 0 until view.childCount) {
                        queue.add(view.getChildAt(i) to depth + 1)
                    }
                }
            }
        }

        // 部分卡片把圆角底色画在外层容器（host 的 parent），向上找 2 层尺寸接近的深色容器。
        var parent = host.parent as? View
        var up = 0
        while (parent != null && up < 2) {
            val pw = parent.width
            val ph = parent.height
            if (pw >= hw * 0.85f && ph >= hh * 0.85f &&
                pw <= hw * 1.25f && ph <= hh * 1.25f
            ) {
                val info = describeBackground(parent.background)
                if (info?.dark == true && !layers.containsKey(parent)) {
                    layers[parent] = BgLayer(parent, false, info)
                }
            }
            parent = parent.parent as? View
            up++
        }
        return layers.values.toList()
    }

    private data class BgLayer(val view: View, val isImage: Boolean, val info: BgInfo?)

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
                if (v is android.widget.ImageView && v.drawable != null) {
                    types.add("img=${bgDesc(v.drawable)}@${v.javaClass.simpleName}")
                }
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
        if (view is android.widget.ImageView && view.drawable != null) {
            sb.append(" img=").append(bgDesc(view.drawable))
                .append(" imgA=").append(view.imageAlpha)
        }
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
