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

    /** 已接管的 drawable 背景容器；RemoteViews 恢复背景时按角色重新压制。 */
    private val managedBgViews = Collections.synchronizedSet(
        Collections.newSetFromMap(WeakHashMap<View, Boolean>()),
    )
    /** 已接管的大块位图/图片背景 ImageView（快递 express_image_view_bg / 米家 bvi）。 */
    private val managedImageViews = Collections.synchronizedSet(
        Collections.newSetFromMap(WeakHashMap<View, Boolean>()),
    )
    /** 每个接管 View 的卡片角色（ROOT 主底 / CHILD 内部子卡），用于深浅色差异化 alpha。 */
    private val managedRole = Collections.synchronizedMap(WeakHashMap<View, Role>())

    // 深色玻璃：主底对齐系统 grad#731a1a1b(alpha≈115)，内部搜索框/按钮等子卡略透。
    private val darkRootAlpha = 115
    private val darkChildAlpha = 92
    // 浅色毛玻璃：白底需要更高不透明度，保证深色文字与图标对比。
    private val lightRootAlpha = 178
    private val lightChildAlpha = 152
    // 中间调/彩色大图（天气位图等）兜底。
    private val midRootAlpha = 150
    private val midChildAlpha = 130

    /** 首次完整扫描已成功的 host；之后 preDraw 只做轻量恢复检查，避免每帧 BFS。 */
    private val readyHosts = Collections.synchronizedSet(
        Collections.newSetFromMap(WeakHashMap<View, Boolean>()),
    )
    private val predrawAttempts = Collections.synchronizedMap(WeakHashMap<View, Int>())
    private val preDrawListeners =
        Collections.synchronizedMap(WeakHashMap<View, android.view.ViewTreeObserver.OnPreDrawListener>())
    /** 每个 host 自己接管的 View，preDraw 轻量检查时只遍历本卡，避免滑动时全局遍历。 */
    private val hostManaged =
        Collections.synchronizedMap(WeakHashMap<View, MutableSet<View>>())
    private val lastEnforceAt = Collections.synchronizedMap(WeakHashMap<View, Long>())

    private enum class Role { ROOT, CHILD }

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
                    (chain.thisObject as? View)?.takeIf { managedBgViews.contains(it) }
                        ?.let { reapplyDrawable(it) }
                    result
                }
            val setBgRes = viewCls.getMethod("setBackgroundResource", Int::class.javaPrimitiveType)
            hookDeoptimized(setBgRes)
                .setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("widget-black-glass:restore-bgres")
                .intercept { chain ->
                    val result = chain.proceed()
                    (chain.thisObject as? View)?.takeIf { managedBgViews.contains(it) }
                        ?.let { reapplyDrawable(it) }
                    result
                }
            val imageCls = android.widget.ImageView::class.java
            listOf(
                imageCls.getMethod("setImageDrawable", Drawable::class.java),
                imageCls.getMethod("setImageResource", Int::class.javaPrimitiveType),
                imageCls.getMethod("setImageBitmap", android.graphics.Bitmap::class.java),
                imageCls.getMethod("setImageURI", android.net.Uri::class.java),
            ).forEach { method ->
                hookDeoptimized(method)
                    .setExceptionMode(ExceptionMode.PROTECTIVE)
                    .setId("widget-black-glass:restore-img:${method.name}")
                    .intercept { chain ->
                        val result = chain.proceed()
                        (chain.thisObject as? View)?.takeIf { managedImageViews.contains(it) }
                            ?.let { reapplyImage(it) }
                        result
                    }
            }
        }.onFailure { log("restore hooks unavailable", it) }
    }

    /** 系统恢复 drawable 背景后，按该 View 的角色与新背景明暗重新压到目标 alpha。 */
    private fun reapplyDrawable(v: View) {
        runCatching {
            val info = describeBackground(v.background)
            val target = alphaFor(managedRole[v] ?: Role.ROOT, info)
            // 系统下发的本来就是半透明底（如 #721a1a1b）时不要重复相乘，避免过透。
            if (info != null && info.alpha > target + 14) {
                v.background?.mutate()?.let { it.alpha = target }
                v.invalidate()
            }
        }
    }

    /** 系统恢复图片后，按角色与图片明暗重新设置 imageAlpha。 */
    private fun reapplyImage(v: View) {
        runCatching {
            val iv = v as? android.widget.ImageView ?: return
            val info = describeBackground(iv.drawable)
            val target = alphaFor(managedRole[v] ?: Role.ROOT, info)
            if (iv.imageAlpha > target + 14) iv.imageAlpha = target
        }
    }

    private fun refresh(preferences: SharedPreferences) {
        val widget = readWidgetSettings(preferences)
        val assistant = runCatching { readWidgetGlassSettings(preferences).glass.enabled }.getOrDefault(false)
        enabled = widget.androidGlass || assistant
    }

    private fun schedule(host: View, reason: String) {
        runCatching {
            // 绘制前同步介入，避免滑入负一屏时先显示一帧实心背景再变玻璃（闪屏）。
            attachPreDraw(host)
            host.post { analyze(host, reason, 0) }
            // MAML / 服务卡片的背景与数据异步下发，多试几轮覆盖“先加视图后设背景”。
            listOf(90L, 430L, 1000L, 1800L).forEachIndexed { pass, delay ->
                host.removeCallbacks(delayedRunnable(host, reason, pass))
                host.postDelayed(delayedRunnable(host, reason, pass), delay)
            }
            attachLayoutListener(host, reason)
        }
    }

    /**
     * 在每一帧绘制前检查：首次成功前直接完整扫描（通常前几帧即命中），成功后只做 O(托管数)
     * 的恢复检查。这样 RemoteViews 重建/滑动复用导致的背景恢复会在当帧绘制前被压回半透明。
     */
    private fun attachPreDraw(host: View) {
        runCatching {
            val vto = host.viewTreeObserver
            val existing = preDrawListeners[host]
            if (existing != null && vto.isAlive) return
            existing?.let { runCatching { host.viewTreeObserver.removeOnPreDrawListener(it) } }
            val listener = android.view.ViewTreeObserver.OnPreDrawListener {
                if (!enabled) return@OnPreDrawListener true
                if (host.width <= 0 || host.height <= 0) return@OnPreDrawListener true
                if (readyHosts.contains(host)) {
                    enforceManaged(host)
                    return@OnPreDrawListener true
                }
                val attempts = (predrawAttempts[host] ?: 0) + 1
                predrawAttempts[host] = attempts
                analyze(host, "predraw", 0)
                if (attempts >= 40) readyHosts.add(host) // 兜底：避免无背景卡片每帧扫描
                true
            }
            preDrawListeners[host] = listener
            vto.addOnPreDrawListener(listener)
        }
    }

    /** 轻量检查本卡已托管 View：仅当背景被系统恢复成更不透明时重新压制，不做整树遍历。 */
    private fun enforceManaged(host: View) {
        val now = System.currentTimeMillis()
        val last = lastEnforceAt[host] ?: 0L
        if (now - last < 250L) return
        lastEnforceAt[host] = now
        runCatching {
            val set = hostManaged[host] ?: return@runCatching
            synchronized(set) {
                set.forEach { v ->
                    if (!v.isAttachedToWindow) return@forEach
                    if (managedImageViews.contains(v)) reapplyImage(v) else reapplyDrawable(v)
                }
            }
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

            val layers = collectLayers(host)
            if (layers.isEmpty()) {
                logMiss(host, reason, pass)
                return
            }
            readyHosts.add(host)

            val hostSet = hostManaged.getOrPut(host) {
                Collections.synchronizedSet(Collections.newSetFromMap(WeakHashMap<View, Boolean>()))
            }
            layers.forEach { layer ->
                hostSet.add(layer.view)
                val target = alphaFor(layer.role, layer.info)
                if (layer.isImage) applyImageAlpha(layer.view, layer.role, target, layer.info)
                else applyDrawableAlpha(layer.view, layer.role, target, layer.info)
            }

            // 模糊只挂在“主背景根”和 host 上一次：对内部子卡/父容器重复开窗口模糊会形成矩形方框。
            val blurTarget = pickBlurTarget(layers)
            applyBlur(blurTarget)
            applyBlur(host)

            val night = isNightMode(host)
            val summary = layers.joinToString(";") { l ->
                val id = viewId(l.view)
                val tone = when {
                    l.info?.light == true -> "L"
                    l.info?.dark == true -> "D"
                    else -> "M"
                }
                val cur = if (l.isImage) {
                    (l.view as? android.widget.ImageView)?.imageAlpha ?: -1
                } else {
                    l.info?.alpha ?: -1
                }
                "${id ?: l.view.javaClass.simpleName}[${l.view.width}x${l.view.height}," +
                    "${l.role}=$tone a$cur->${alphaFor(l.role, l.info)}" +
                    (l.info?.corner?.takeIf { it > 0f }?.let { ",r${it.toInt()}" } ?: "") + "]"
            }
            SidebarDiagFile.append(
                "WidgetGlass",
                "glass try reason=$reason pass=$pass ui=${if (night) "night" else "day"} " +
                    "blur=${blurTarget.javaClass.simpleName} layers=$summary",
            )
        }.onFailure { log("analyze failed", it) }
    }

    private fun isNightMode(v: View): Boolean = runCatching {
        val mask = android.content.res.Configuration.UI_MODE_NIGHT_MASK
        val night = android.content.res.Configuration.UI_MODE_NIGHT_YES
        (v.resources.configuration.uiMode and mask) == night
    }.getOrDefault(true)

    private fun viewId(v: View): String? = runCatching {
        if (v.id == View.NO_ID) null else v.resources.getResourceEntryName(v.id)
    }.getOrNull()

    /** 主模糊目标：优先铺满的 drawable 容器（圆角背景，MIUI 模糊跟随圆角），否则最大的图片层。 */
    private fun pickBlurTarget(layers: List<BgLayer>): View =
        layers.firstOrNull { !it.isImage && it.role == Role.ROOT }?.view
            ?: layers.firstOrNull { it.role == Role.ROOT }?.view
            ?: layers.maxByOrNull { it.view.width.toLong() * it.view.height }!!.view

    /** 深色/浅色/中间调 × 主底/子卡 的目标不透明度。 */
    private fun alphaFor(role: Role, info: BgInfo?): Int {
        val root = role == Role.ROOT
        return when {
            info == null -> if (root) darkRootAlpha else darkChildAlpha
            info.light -> if (root) lightRootAlpha else lightChildAlpha
            info.dark -> if (root) darkRootAlpha else darkChildAlpha
            else -> if (root) midRootAlpha else midChildAlpha
        }
    }

    /** 把 drawable 背景降到目标 alpha（保留颜色/渐变/圆角结构），并登记防恢复。 */
    private fun applyDrawableAlpha(v: View, role: Role, target: Int, info: BgInfo?) {
        managedBgViews.add(v)
        managedRole[v] = role
        // 系统/应用本就下发半透明底（alpha 已接近目标）时不重复相乘，避免过透。
        if (info != null && info.alpha <= target + 14) return
        runCatching {
            v.background?.mutate()?.let { it.alpha = target }
            v.invalidate()
        }
    }

    /** 把大块位图 ImageView 的图像降到目标 alpha（setImageAlpha 不影响共享 drawable）。 */
    private fun applyImageAlpha(v: View, role: Role, target: Int, info: BgInfo?) {
        managedImageViews.add(v)
        managedRole[v] = role
        val current = (v as? android.widget.ImageView)?.imageAlpha ?: 255
        if (current <= target + 14) return
        runCatching {
            (v as? android.widget.ImageView)?.let { it.imageAlpha = target }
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
     * 收集卡片内所有需要玻璃化的背景层（不再只认面积最大的一层）：
     *  - 深色/浅色/中性的纯色、渐变、StateList、Layer 背景容器（含搜索框、按钮等子卡）；
     *  - 大块位图/渐变 ImageView（快递 express_image_view_bg、米家 bvi）。
     * 高饱和彩色小元素（蓝色按钮、彩色标签）与小图标 ImageView 跳过，避免发虚/变色。
     * 角色：铺满卡片的为 ROOT，其余内部子卡为 CHILD。
     */
    private fun collectLayers(host: View): List<BgLayer> {
        val hw = host.width
        val hh = host.height
        if (hw <= 0 || hh <= 0) return emptyList()
        val hostArea = hw.toLong() * hh
        val result = LinkedHashMap<String, BgLayer>()

        fun add(view: View, isImage: Boolean, info: BgInfo?, fullBleed: Boolean) {
            if (info == null) return
            val key = "${System.identityHashCode(view)}#$isImage"
            if (result.containsKey(key)) return
            result[key] = BgLayer(view, isImage, info, if (fullBleed) Role.ROOT else Role.CHILD)
        }

        val queue = ArrayDeque<Pair<View, Int>>()
        queue.add(host to 0)
        var visited = 0
        while (queue.isNotEmpty() && visited < 700) {
            val (view, depth) = queue.removeFirst()
            visited++
            if (view.visibility != View.GONE) {
                val area = view.width.toLong() * view.height
                val cover = area.toFloat() / hostArea
                val fullBleed = view.width >= hw * 0.85f && view.height >= hh * 0.85f
                val bigEnough = cover >= 0.02f &&
                    view.width >= hw * 0.18f && view.height >= hh * 0.10f

                val bgInfo = describeBackground(view.background)
                if (bigEnough && isCardBackground(bgInfo, cover, fullBleed, false)) {
                    add(view, false, bgInfo, fullBleed)
                }
                if (view is android.widget.ImageView && view.drawable != null) {
                    val imgInfo = describeBackground(view.drawable)
                    val largeImage = fullBleed || cover >= 0.12f
                    if (largeImage && isCardBackground(imgInfo, cover, fullBleed, true)) {
                        add(view, true, imgInfo, fullBleed)
                    }
                }
            }
            if (depth < 8 && view is ViewGroup) {
                for (i in 0 until view.childCount) queue.add(view.getChildAt(i) to depth + 1)
            }
        }

        // 部分卡片把圆角底色画在外层容器（host 的 parent），向上找 2 层尺寸接近的容器。
        var parent = host.parent as? View
        var up = 0
        while (parent != null && up < 2) {
            val pw = parent.width
            val ph = parent.height
            if (pw >= hw * 0.85f && ph >= hh * 0.85f &&
                pw <= hw * 1.25f && ph <= hh * 1.25f
            ) {
                val info = describeBackground(parent.background)
                if (isCardBackground(info, 1f, true, false)) add(parent, false, info, true)
            }
            parent = parent.parent as? View
            up++
        }
        return result.values.toList()
    }

    /**
     * 是否为应玻璃化的卡片底：
     *  - 位图：只要是大块整卡图即接受（含彩色风景/装饰图）；
     *  - 纯色/渐变：黑/白/灰等中性底色接受；高饱和彩色仅在大面积主底时接受，
     *    以跳过蓝色小按钮、彩色标签，避免图标/按钮变色发虚。
     */
    private fun isCardBackground(
        info: BgInfo?,
        cover: Float,
        fullBleed: Boolean,
        isImage: Boolean,
    ): Boolean {
        if (info == null) return false
        if (info.kind == "color-transparent" || info.kind == "bitmap-transparent") return false
        if (info.alpha < 80) return false
        if (info.kind == "bitmap") return isImage && (fullBleed || cover >= 0.12f)
        // 深色/浅色/中间调统一：黑、白、灰等中性底色接受；高饱和彩色仅在大面积主底时接受，
        // 以跳过蓝色小按钮、彩色标签，避免图标/按钮变色发虚。
        return !info.saturated || fullBleed || cover >= 0.40f
    }

    private data class BgLayer(
        val view: View,
        val isImage: Boolean,
        val info: BgInfo?,
        val role: Role,
    )

    private data class BgInfo(
        val dark: Boolean,
        val light: Boolean,
        val opaque: Boolean,
        val alpha: Int,
        val kind: String,
        val corner: Float = 0f,
        val saturated: Boolean = false,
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
        val corner = runCatching {
            (drawable as? GradientDrawable)?.cornerRadius ?: 0f
        }.getOrDefault(0f)

        if (bitmaps.isNotEmpty()) {
            val stat = bitmaps.map { bitmapStats(it) }.minByOrNull { it.lum } ?: return null
            // 几乎全透明的位图不算背景，避免抢占真正的卡片子容器。
            if (stat.coverage < 0.10f) {
                return BgInfo(false, false, false, alpha, "bitmap-transparent", corner)
            }
            val dark = stat.lum < 0.34f
            val light = stat.lum >= 0.72f
            return BgInfo(dark, light, alpha >= 235, alpha, "bitmap", corner)
        }
        if (colors.isNotEmpty()) {
            // 只把 alpha>=80 的颜色当作有效底色；全透明/极淡的根背景不参与，
            // 否则面积最大的透明根容器会盖过真正的卡片子 View。
            val effective = colors.filter { Color.alpha(it) >= 80 }
            if (effective.isEmpty()) {
                return BgInfo(false, false, false, alpha, "color-transparent", corner)
            }
            val darkest = effective.minByOrNull { colorLuminance(it) } ?: return null
            val lightest = effective.maxByOrNull { colorLuminance(it) } ?: darkest
            val darkLum = colorLuminance(darkest)
            val lightLum = colorLuminance(lightest)
            val dark = darkLum < 0.34f
            // 整体偏亮（最亮段很亮且没有明显深色段）才算浅色底，避免把深到浅渐变误判为浅。
            val light = !dark && lightLum >= 0.70f && darkLum >= 0.50f
            val base = if (dark) darkest else lightest
            val saturated = runCatching {
                val hsv = FloatArray(3)
                Color.colorToHSV(base, hsv)
                hsv[1] > 0.42f
            }.getOrDefault(false)
            val colorAlpha = effective.minOf { Color.alpha(it) }
            val effectiveAlpha = minOf(alpha, colorAlpha)
            return BgInfo(
                dark, light, effectiveAlpha >= 235, effectiveAlpha,
                "color", corner, saturated,
            )
        }
        return BgInfo(false, false, false, alpha, drawable.javaClass.simpleName, corner)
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
                    "${it.javaClass.simpleName}(${it.width}x${it.height}," +
                        "bg=${bgDesc(it.background)},clip=${it.clipToOutline})"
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

    private fun bgDesc(drawable: Drawable?): String = bgDesc(drawable, 0)

    private fun bgDesc(drawable: Drawable?, depth: Int): String {
        if (drawable == null) return "null"
        val alpha = runCatching { drawable.alpha }.getOrDefault(-1)
        val corner = runCatching {
            (drawable as? GradientDrawable)?.cornerRadius ?: 0f
        }.getOrDefault(0f)
        val base = when (drawable) {
            is ColorDrawable -> "color#${Integer.toHexString(drawable.color)}"
            is GradientDrawable -> {
                val solid = runCatching { drawable.color?.defaultColor }.getOrNull()
                val body = when {
                    solid != null -> "grad#${Integer.toHexString(solid)}"
                    else -> runCatching { drawable.colors }.getOrNull()?.let { cs ->
                        "grad[" + cs.joinToString(",") { Integer.toHexString(it) } + "]"
                    } ?: "gradient"
                }
                if (corner > 0f) "$body{r${corner.toInt()}}" else body
            }
            is android.graphics.drawable.LayerDrawable -> "layer(${drawable.numberOfLayers})"
            is android.graphics.drawable.BitmapDrawable ->
                "bitmap(${drawable.bitmap?.width}x${drawable.bitmap?.height})"
            is android.graphics.drawable.StateListDrawable ->
                if (depth < 3) "state-list[cur=${bgDesc(drawable.current, depth + 1)}]"
                else "state-list"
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
