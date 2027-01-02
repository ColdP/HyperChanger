// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.os4.systemuihook

import android.content.Context
import android.content.SharedPreferences
import android.content.res.Resources
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import btm.m.os4.systemuihook.ModuleLog as Log
import io.github.libxposed.api.XposedInterface.ExceptionMode
import io.github.libxposed.api.XposedModule
import java.lang.ref.WeakReference
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.util.Collections
import java.util.WeakHashMap

/**
 * 收起态超级岛（小胶囊 / 音乐紧凑胶囊 BIG）柔光玻璃。
 *
 * 真机结构（com.miui.systemui.plugin 18.3.2.67，参考 HyperIsland 逆向与 HC 既有实现）：
 *
 * ```
 * DynamicIslandWindowView                         ← 窗口级背景/pass 模糊采样器
 * └── DynamicIslandBackgroundView #island_container  ← 外层胶囊轮廓 drawable（全屏覆盖层）
 *     └── DynamicIslandContentView #island_content
 *         ├── FrameLayout #container
 *         ├── DynamicIslandBigIslandView #big_island_view
 *         ├── FrameLayout #small_island_view
 *         └── DynamicIslandExpandedView #expanded_view（展开面板，归既有大岛玻璃，本类不碰）
 * ```
 *
 * 关键结论（fix1~fix4 真机日志）：
 * - 放音乐时显示的是 `BIG` 紧凑胶囊（state=2，actual≈774x136），不是 SMALL；两者都要覆盖。
 * - `ViewRootImpl.createBackgroundBlurDrawable()` 在超级岛独立窗口里采不到背景，直接替换外层
 *   drawable 只会得到“纯透明”；而清空内层 background 又会在缩放动画的 FakeView/系统重绘帧闪黑，
 *   并与 [IslandSmoothingHook] 的填充绘制冲突。
 * - 正确通道是 MIUI 原生 Bionics 柔光：只对【胶囊尺寸的收起态子 View】（big/small 形态 View，
 *   或 updateBackgroundBg 给出的非展开材质 View）调用 `MiGlassCompat.setMiGlassCompat` +
 *   `setMiViewMaterialTypeCompat(1)`（与控制中心/Dock/展开岛同一套）。
 * - 严禁对全屏外层 DynamicIslandBackgroundView / DynamicIslandWindowView 上材质，也不要强制
 *   updateWindowBlur(true)：那是全屏窗口，会把整块桌面糊掉。采样器由 bionics 系统自管。
 * - 配方用通知卡片的 notification_glass_params_normal（弱边缘折射），不能用 EXPANDED_GLASS_TOKEN
 *   （展开大面板强边缘配方，套小胶囊会出现亮青霓虹描边/外发光）。
 *
 * 着色/参数跟随全局柔光（[tuneSoftGlass]），每个反射点独立 runCatching，绝不冒泡到 SystemUI。
 */
internal class SmallIslandGlassHook(private val module: XposedModule) {

    private val handler = Handler(Looper.getMainLooper())
    @Volatile private var pluginLoader: ClassLoader? = null
    @Volatile private var preferences: SharedPreferences? = null
    @Volatile private var settings: SmallIslandGlassSettings = SmallIslandGlassSettings()
    @Volatile private var lastPrefRead = 0L
    private var listener: SharedPreferences.OnSharedPreferenceChangeListener? = null

    /** 每个内容宿主最近一次的收起态材质目标。 */
    private val targetByOwner = Collections.synchronizedMap(WeakHashMap<Any, WeakReference<View>>())
    private val ownerByView = Collections.synchronizedMap(WeakHashMap<View, WeakReference<Any>>())
    /** 已提交过原生材质的目标，用于节流与关闭时还原。 */
    private val appliedTargets = Collections.synchronizedSet(
        Collections.newSetFromMap(WeakHashMap<View, Boolean>()),
    )
    private val lastApplyAt = Collections.synchronizedMap(WeakHashMap<View, Long>())
    private val lastDrawEnsure = Collections.synchronizedMap(WeakHashMap<View, Long>())
    private val beatAt = Collections.synchronizedMap(WeakHashMap<View, Long>())
    private val hierarchyDumped = Collections.newSetFromMap(WeakHashMap<View, Boolean>())

    @Volatile private var compactRecipe: FloatArray? = null
    private val glassCompatCache = Collections.synchronizedMap(WeakHashMap<ClassLoader, Class<*>>())
    private val blurCompatCache = Collections.synchronizedMap(WeakHashMap<ClassLoader, Class<*>>())
    private val styleCache = Collections.synchronizedMap(WeakHashMap<ClassLoader, Class<*>>())
    @Volatile private var runtimeDiagLogged = false

    // ---- 窗口采样器租约（修复“动画结束约 1 秒后变黑”）----
    /** 当前持有玻璃材质、需要采样器保活的胶囊子 View。 */
    private val renderingTargets = Collections.synchronizedSet(
        Collections.newSetFromMap(WeakHashMap<View, Boolean>()),
    )
    /** 被我们强制改写为 true 的窗口（系统并未开启），关闭时只归还这些。 */
    private val retainedWindowRoots = Collections.synchronizedSet(
        Collections.newSetFromMap(WeakHashMap<View, Boolean>()),
    )
    private val retainedPassRoots = Collections.synchronizedSet(
        Collections.newSetFromMap(WeakHashMap<View, Boolean>()),
    )
    /** 系统自己开启过采样的窗口；原生重新 enable 时用于租约交接。 */
    private val systemWindowRoots = Collections.synchronizedSet(
        Collections.newSetFromMap(WeakHashMap<View, Boolean>()),
    )
    private val systemPassRoots = Collections.synchronizedSet(
        Collections.newSetFromMap(WeakHashMap<View, Boolean>()),
    )
    /** 我们自己反射写采样器时绕过拦截，避免递归/把 false 又改回 true。 */
    private val samplerWrite = ThreadLocal<Method>()
    private var windowHooksInstalled = false
    private var materialGuardInstalled = false
    private val instanceGuardMethods = Collections.newSetFromMap(WeakHashMap<Method, Boolean>())

    // ---- 动画漏黑边：把几何不同步的库存胶囊填充/描边“原地透明”（保留对象与几何，不置空）----
    private val outerFieldCache =
        Collections.synchronizedMap(WeakHashMap<Class<*>, Field?>())
    /** 被透明化的 GradientDrawable → 原始填充/描边，用于还原。 */
    private val fillBackups =
        Collections.synchronizedMap(WeakHashMap<GradientDrawable, FillBackup>())
    /** 被透明化的 ColorDrawable → 原始颜色。 */
    private val colorBackups =
        Collections.synchronizedMap(WeakHashMap<ColorDrawable, Int>())
    /** 已被定向守卫的 GradientDrawable 实例（仅这些实例的 setColor/setColors/setStroke 被改写）。 */
    private val trackedDrawables =
        Collections.newSetFromMap(WeakHashMap<GradientDrawable, Boolean>())
    /** 已被定向守卫的 ColorDrawable 实例。 */
    private val trackedColorDrawables =
        Collections.newSetFromMap(WeakHashMap<ColorDrawable, Boolean>())
    /** 被我们处理过、还原时需要 invalidate 的宿主 View。 */
    private val touchedHosts =
        Collections.newSetFromMap(WeakHashMap<View, Boolean>())
    @Volatile private var drawableColorGuardInstalled = false
    /** 分层诊断转储节流：owner → 上次时间戳。 */
    private val lastLayerDumpAt =
        Collections.synchronizedMap(WeakHashMap<Any, Long>())
    private val dumpedOuterOnce =
        Collections.newSetFromMap(WeakHashMap<View, Boolean>())

    private class FillBackup(
        val solidColor: Int?,
        val gradientColors: IntArray?,
        val strokeWidth: Int?,
        val strokeColor: Int?,
    )

    /** 低频兜底：系统若绕过拦截关采样，每秒补一次租约；并幂等补透明被改回的库存填充。 */
    private val leaseWatchdog = object : Runnable {
        override fun run() {
            runCatching {
                if (settings.enabled) {
                    val targets = synchronized(renderingTargets) { renderingTargets.toList() }
                    targets.forEach { t ->
                        if (isCapsuleView(t)) {
                            ensureLease(t)
                            suppressMisalignedFills(ownerOf(t), t)
                        } else {
                            releaseTarget(t)
                        }
                    }
                }
            }
            handler.postDelayed(this, 1000L)
        }
    }

    fun install(classLoader: ClassLoader, preferences: SharedPreferences) {
        if (!ModuleSafetyRuntime.allows(SafetySection.ISLAND)) return
        pluginLoader = classLoader
        this.preferences = preferences
        runCatching {
            settings = readSmallIslandGlassSettings(preferences)
            lastPrefRead = SystemClock.uptimeMillis()

            val baseClass = classLoader.loadClass(BASE_CONTENT)
            val backgroundClass = classLoader.loadClass(BACKGROUND_VIEW)
            val windowClass = runCatching { classLoader.loadClass(WINDOW_VIEW) }.getOrNull()

            hookStateEntry(baseClass, preferences)
            hookUpdateBackgroundBg(baseClass, preferences)
            hookBackgroundSetDrawable(backgroundClass, preferences)
            hookBackgroundGeometry(backgroundClass, preferences)
            hookBackgroundDraw(backgroundClass, preferences)
            installDrawableColorGuard()
            if (windowClass != null) {
                installWindowSamplerHooks(windowClass)
                installMaterialCleanupGuard(classLoader)
            }
            handler.removeCallbacks(leaseWatchdog)
            handler.postDelayed(leaseWatchdog, 1000L)

            if (listener == null) {
                val changeListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
                    if (key == null || key.startsWith(SMALL_ISLAND_GLASS_PREFIX)) {
                        settings = readSmallIslandGlassSettings(preferences)
                        lastPrefRead = SystemClock.uptimeMillis()
                        handler.removeCallbacks(prefRefresh)
                        handler.postDelayed(prefRefresh, 60L)
                    }
                }
                listener = changeListener
                preferences.registerOnSharedPreferenceChangeListener(changeListener)
            }

            HookModuleLogger.log(
                module, Log.INFO, TAG,
                "Small island native-soft-glass hooks installed enabled=${settings.enabled} " +
                    "material=${settings.material.prefValue} useGlobal=${settings.useGlobal} " +
                    "windowHooked=${windowClass != null}",
            )
        }.onFailure { error ->
            HookModuleLogger.log(module, Log.WARN, TAG, "Could not install small island glass hooks", error)
        }
    }

    private val prefRefresh = Runnable {
        runCatching { refreshAll() }
            .onFailure { HookModuleLogger.log(module, Log.WARN, TAG, "pref refresh failed", it) }
    }

    private fun refreshAll() {
        val prefs = preferences ?: return
        settings = readSmallIslandGlassSettings(prefs)
        lastPrefRead = SystemClock.uptimeMillis()
        if (!settings.enabled) {
            // 关闭：先归还采样器租约（移除 active 标记，避免材质清理守卫拦截还原），再还原材质。
            releaseAll("disabled")
            appliedTargets.toList().forEach { view ->
                runCatching { resetMaterial(view) }
            }
            appliedTargets.clear()
            return
        }
        targetByOwner.values.mapNotNull { it.get() }.forEach { view ->
            runCatching { applyGlass(view, ownerOf(view), "pref") }
        }
    }

    // ---------------------------------------------------------------- 钩子

    /** 状态主入口 updateDarkLightMode(DynamicIslandState, String, boolean, boolean)。 */
    private fun hookStateEntry(baseClass: Class<*>, prefs: SharedPreferences) {
        runCatching {
            val stateClass = pluginLoader!!.loadClass(STATE_BASE)
            val method = baseClass.declaredMethods.firstOrNull { m ->
                m.name == "updateDarkLightMode" && m.parameterCount == 4 &&
                    m.parameterTypes[0].isAssignableFrom(stateClass)
            } ?: baseClass.declaredMethods.firstOrNull { m ->
                m.name == "updateDarkLightMode" && m.parameterCount == 4
            } ?: throw NoSuchMethodException("updateDarkLightMode")
            method.isAccessible = true
            module.hook(method)
                .setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("small-island-glass:dark-light-mode")
                .intercept { chain ->
                    val content = chain.thisObject
                    // 目标状态在 proceed 前判定：系统在 updateDarkLightMode 内就会更新形态。
                    val incomingType = classifyState(chain.getArg(0))
                    val result = chain.proceed()
                    runCatching {
                        val type = incomingType
                        val bg = resolveBackground(content)
                        if (bg != null && content != null) ownerByView[bg] = WeakReference(content)
                        when (type) {
                            TYPE_SMALL, TYPE_BIG -> {
                                if (content != null) scheduleOwnerApply(content, bg, prefs)
                            }
                            TYPE_EXPAND, TYPE_HIDDEN -> {
                                // 展开/隐藏：归还采样器租约与被抑制的库存底，交给展开岛玻璃/系统自管。
                                releaseAll("state-${typeName(type)}")
                            }
                            else -> Unit
                        }
                    }.onFailure { HookModuleLogger.log(module, Log.WARN, TAG, "dark-light handle failed", it) }
                    result
                }
            HookModuleLogger.log(module, Log.INFO, TAG, "hooked updateDarkLightMode")
        }.onFailure { HookModuleLogger.log(module, Log.WARN, TAG, "updateDarkLightMode unavailable", it) }
    }

    /**
     * 系统材质写入入口。`view` 是当前状态的材质子 View：展开态是 DynamicIslandExpandedView，
     * 收起态是 big/small 形态 View（IslandSmoothingHook 也用同一判定）。
     * 我们在系统写完后追加原生柔光，不替换任何 drawable、不清空背景，保证缩放动画连续。
     */
    private fun hookUpdateBackgroundBg(baseClass: Class<*>, prefs: SharedPreferences) {
        runCatching {
            val method = baseClass.getDeclaredMethod(
                "updateBackgroundBg", View::class.java, Boolean::class.javaPrimitiveType,
            ).apply { isAccessible = true }
            module.hook(method)
                .setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("small-island-glass:update-background-bg")
                .intercept { chain ->
                    val content = chain.thisObject
                    val target = chain.getArg(0) as? View
                    val result = chain.proceed()
                    runCatching {
                        if (content != null && target != null && isEnabled(prefs)) {
                            val expanded = expandedView(content)
                            val isExpanded = target === expanded ||
                                target.javaClass.name.contains("ExpandedView")
                            if (!isExpanded) {
                                ownerByView[target] = WeakReference(content)
                                targetByOwner[content] = WeakReference(target)
                                scheduleApply(target, content, "updateBg")
                            }
                        }
                    }.onFailure { HookModuleLogger.log(module, Log.WARN, TAG, "updateBackgroundBg handle failed", it) }
                    result
                }
            HookModuleLogger.log(module, Log.INFO, TAG, "hooked updateBackgroundBg")
        }.onFailure { HookModuleLogger.log(module, Log.WARN, TAG, "updateBackgroundBg unavailable", it) }
    }

    /** 系统重设外层 drawable 后补一次材质（动画/状态切换会重置 RenderNode）。 */
    private fun hookBackgroundSetDrawable(backgroundClass: Class<*>, prefs: SharedPreferences) {
        runCatching {
            val method = runCatching {
                backgroundClass.getDeclaredMethod("setDrawable", Drawable::class.java)
            }.getOrNull() ?: backgroundClass.getMethod("setDrawable", Drawable::class.java)
            method.isAccessible = true
            module.hook(method)
                .setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("small-island-glass:set-drawable")
                .intercept { chain ->
                    val bg = chain.thisObject as? View
                    // 不拦截 setDrawable：硬拦会跳过系统的 invalidate/几何更新，动画帧反而闪烁。
                    // 系统装入新的外层胶囊后，在 proceed 之后把它的填充原地改透明（保留对象/圆角/几何）。
                    val result = chain.proceed()
                    runCatching {
                        if (bg != null && isEnabled(prefs)) {
                            if (shouldTransparentOuter(bg)) {
                                val o = ownerByView[bg]?.get() ?: resolveOwner(bg)
                                suppressMisalignedFills(o, null, bg)
                            }
                            scheduleBgApply(bg, prefs, "setDrawable")
                        }
                    }
                    result
                }
            HookModuleLogger.log(module, Log.INFO, TAG, "hooked setDrawable")
        }.onFailure { HookModuleLogger.log(module, Log.WARN, TAG, "setDrawable unavailable", it) }
    }

    private fun hookBackgroundGeometry(backgroundClass: Class<*>, prefs: SharedPreferences) {
        listOf("setActualWidth", "setActualHeight").forEach { name ->
            runCatching {
                val method = backgroundClass.getDeclaredMethod(name, Int::class.javaPrimitiveType)
                method.isAccessible = true
                module.hook(method)
                    .setExceptionMode(ExceptionMode.PROTECTIVE)
                    .setId("small-island-glass:$name")
                    .intercept { chain ->
                        val result = chain.proceed()
                        runCatching {
                            val bg = chain.thisObject as? View ?: return@runCatching
                            if (isEnabled(prefs)) scheduleBgApply(bg, prefs, name)
                        }
                        result
                    }
            }
        }
    }

    /** 绘制前低频兜底：材质被系统清理后在下一帧补回（250ms 节流，不做每帧反射）。 */
    private fun hookBackgroundDraw(backgroundClass: Class<*>, prefs: SharedPreferences) {
        runCatching {
            val method = backgroundClass.getDeclaredMethod("onDraw", android.graphics.Canvas::class.java)
            method.isAccessible = true
            module.hook(method)
                .setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("small-island-glass:on-draw")
                .intercept { chain ->
                    val bg = chain.thisObject as? View
                    if (bg != null && isEnabled(prefs)) {
                        val now = SystemClock.uptimeMillis()
                        if (now - (lastDrawEnsure[bg] ?: 0L) > 250L) {
                            lastDrawEnsure[bg] = now
                            runCatching { ensureForBackground(bg, "onDraw") }
                        }
                    }
                    chain.proceed()
                }
            HookModuleLogger.log(module, Log.INFO, TAG, "hooked onDraw")
        }.onFailure { HookModuleLogger.log(module, Log.WARN, TAG, "onDraw unavailable", it) }
    }

    // ---------------------------------------------------------------- 调度

    private fun isEnabled(prefs: SharedPreferences): Boolean {
        if (SystemClock.uptimeMillis() - lastPrefRead > 500L) {
            settings = readSmallIslandGlassSettings(prefs)
            lastPrefRead = SystemClock.uptimeMillis()
        }
        return settings.enabled
    }

    private fun scheduleApply(target: View, owner: Any?, source: String) {
        handler.removeCallbacksAndMessages(target)
        val now = SystemClock.uptimeMillis()
        listOf(30L, 140L, 380L, 850L).forEach { delay ->
            handler.postAtTime({
                runCatching { applyGlass(target, owner, source) }
            }, target, now + delay)
        }
    }

    private fun scheduleBgApply(bg: View, prefs: SharedPreferences, source: String) {
        handler.removeCallbacksAndMessages(bg)
        val now = SystemClock.uptimeMillis()
        listOf(30L, 160L, 420L).forEach { delay ->
            handler.postAtTime({
                runCatching { ensureForBackground(bg, source) }
            }, bg, now + delay)
        }
    }

    private fun scheduleOwnerApply(owner: Any, bg: View?, prefs: SharedPreferences) {
        val target = resolveCompactTarget(owner, bg, classifyState(
            readStateObject(owner),
        ))
        if (target != null) {
            scheduleApply(target, owner, "state")
        }
    }

    private fun ensureForBackground(bg: View, source: String) {
        // 外层 DynamicIslandBackgroundView 是全屏容器，绝不能直接上玻璃（否则整屏模糊）。
        // 这里只借它的绘制节拍去解析真正的胶囊子 View。
        val owner = ownerByView[bg]?.get() ?: resolveOwner(bg)
        if (owner == null) return
        val type = classifyState(readStateObject(owner))
        if (type == TYPE_EXPAND || type == TYPE_HIDDEN) return
        val target = resolveCompactTarget(owner, bg, type) ?: return
        applyGlass(target, owner, source)
    }

    private fun ownerOf(view: View): Any? = ownerByView[view]?.get()

    // ---------------------------------------------------------------- 原生材质

    private fun applyGlass(target: View, owner: Any?, source: String) {
        val prefs = preferences ?: return
        if (!isEnabled(prefs)) return
        // 只允许胶囊尺寸的紧凑子 View；全屏外层背景/窗口/展开面板一律不上材质。
        if (!isCapsuleView(target)) return
        val now = SystemClock.uptimeMillis()
        if (now - (lastApplyAt[target] ?: 0L) < 120L) return
        lastApplyAt[target] = now

        val loader = pluginLoader ?: target.javaClass.classLoader
        val recipe = resolveCompactRecipe(target.context)
        if (recipe == null) {
            HookModuleLogger.log(module, Log.WARN, TAG, "compact glass recipe unavailable")
            return
        }
        val sg = settings.resolvedGlass(prefs)
        val tuned = tuneSoftGlass(recipe, sg, standaloneBackground = true)

        var via = ""
        val glassCompat = resolveGlassCompat(loader)
        if (glassCompat != null) {
            val ok = runCatching {
                val setGlass = glassCompat.getMethod(
                    "setMiGlassCompat", View::class.java, FloatArray::class.java,
                )
                val setType = glassCompat.getMethod(
                    "setMiViewMaterialTypeCompat",
                    Int::class.javaPrimitiveType, View::class.java,
                )
                setGlass.invoke(null, target, tuned)
                setType.invoke(null, 1, target)
            }.isSuccess
            if (ok) via = "MiGlassCompat"
        }
        if (via.isEmpty()) {
            val ok = runCatching {
                target.javaClass.getMethod("setMiGlass", FloatArray::class.java).invoke(target, tuned)
                target.javaClass.getMethod(
                    "setMiViewMaterialType", Int::class.javaPrimitiveType,
                ).invoke(target, 1)
            }.isSuccess
            if (ok) via = "View.setMiGlass"
        }
        if (via.isEmpty()) {
            HookModuleLogger.log(module, Log.WARN, TAG, "native glass apply failed for ${target.javaClass.name}")
            return
        }

        // 与 HyperIsland SoftGlassController 一致：打开 View 模糊模式并清掉残留 blend 色。
        // 不强制开整窗 updateWindowBlur：那是全屏窗口，强制 true 会把整块桌面糊掉；
        // bionicsActive 时系统采样器由系统自管，材质按 View 自身 RenderNode 采样。
        runCatching {
            val compat = resolveBlurCompat(loader) ?: return@runCatching
            compat.getMethod("setMiViewBlurModeCompat", View::class.java, Int::class.javaPrimitiveType)
                .invoke(null, target, 1)
            compat.getMethod("clearMiBackgroundBlendColorCompat", View::class.java)
                .invoke(null, target)
        }

        // 持有窗口采样器租约：系统在收起动画结束时会关 blur，这里保活，避免 1 秒后变黑。
        beginRendering(target)
        // 玻璃已提交：把会随动画缩放、与玻璃子 View 几何不同步的库存胶囊填充/描边原地透明
        // （外层字段 GD + container/mask 的 background 树）。不动玻璃目标自身，也不清 blur。
        suppressMisalignedFills(owner, target)
        dumpCapsuleLayers(owner, target, "committed")

        appliedTargets.add(target)
        runCatching { target.invalidate() }

        if (!runtimeDiagLogged) {
            runtimeDiagLogged = true
            HookModuleLogger.log(
                module, Log.INFO, TAG,
                "native glass committed via=$via recipe=${recipe.size} " +
                    "bionicsActive=${isBionicsActive(target, loader)} " +
                    "target=${target.javaClass.simpleName} ${target.width}x${target.height} source=$source",
            )
        }
        beat(target, owner, classifyState(readStateObject(owner)), source, "applied")
    }

    private fun resetMaterial(view: View) {
        val loader = pluginLoader ?: view.javaClass.classLoader
        val compat = resolveGlassCompat(loader)
        runCatching {
            if (compat != null) {
                compat.getMethod("setMiGlassCompat", View::class.java, FloatArray::class.java)
                    .invoke(null, view, FloatArray(42))
                compat.getMethod(
                    "setMiViewMaterialTypeCompat",
                    Int::class.javaPrimitiveType, View::class.java,
                ).invoke(null, 0, view)
            } else {
                view.javaClass.getMethod("setMiGlass", FloatArray::class.java)
                    .invoke(view, FloatArray(42))
                view.javaClass.getMethod("setMiViewMaterialType", Int::class.javaPrimitiveType)
                    .invoke(view, 0)
            }
        }
    }

    // ---------------------------------------------------------------- 窗口采样器租约

    /**
     * 改写系统在收起动画结束时的采样器关闭请求：只要该窗口还有可见胶囊材质，就把
     * updateWindowBlur/updatePassWindowBlur(false) 改写为 true。只绑定胶囊目标，不碰全屏
     * 外层 View 的材质，因此不会整屏模糊（与 fix5 的全屏糊屏区分开）。
     */
    private fun installWindowSamplerHooks(windowClass: Class<*>) {
        if (windowHooksInstalled) return
        windowHooksInstalled = true
        val booleanType = Boolean::class.javaPrimitiveType

        runCatching {
            val m = windowClass.getDeclaredMethod("updateWindowBlur", booleanType).apply { isAccessible = true }
            module.hook(m).setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("small-island-glass:window-blur")
                .intercept { chain ->
                    val root = chain.thisObject as? View ?: return@intercept chain.proceed()
                    if (samplerWrite.get() === m) return@intercept chain.proceed()
                    val requested = chain.getArg(0) as? Boolean ?: false
                    val keep = !requested && hasRenderingView(root)
                    val result = if (keep) chain.proceed(arrayOf(true)) else chain.proceed()
                    recordSampler(root, requested, keep, systemWindowRoots, retainedWindowRoots)
                    result
                }
        }.onFailure { HookModuleLogger.log(module, Log.DEBUG, TAG, "updateWindowBlur hook unavailable", it) }

        runCatching {
            windowClass.declaredMethods.filter { it.name == "updatePassWindowBlur" }.forEachIndexed { i, m ->
                m.isAccessible = true
                module.hook(m).setExceptionMode(ExceptionMode.PROTECTIVE)
                    .setId("small-island-glass:pass-blur-$i")
                    .intercept { chain ->
                        val root = chain.thisObject as? View ?: return@intercept chain.proceed()
                        if (samplerWrite.get() === m) return@intercept chain.proceed()
                        val requested = chain.getArg(0) as? Boolean ?: false
                        // 我们曾把一次 native close 改写成 true；系统重新 enable 前先归还旧租约，
                        // 否则缓存的 lastPassWindowBlurEnabled=true 会吞掉采样器打开边沿。
                        if (requested && root in retainedPassRoots && root !in systemPassRoots) {
                            writeSampler(m, root, passBlurArgs(m, false, chain.getArg(1) as? String))
                        }
                        val keep = !requested && hasRenderingView(root)
                        val result = if (keep) {
                            chain.proceed(passBlurArgs(m, true, chain.getArg(1) as? String))
                        } else {
                            chain.proceed()
                        }
                        recordSampler(root, requested, keep, systemPassRoots, retainedPassRoots)
                        result
                    }
            }
        }.onFailure { HookModuleLogger.log(module, Log.DEBUG, TAG, "updatePassWindowBlur hook unavailable", it) }

        HookModuleLogger.log(module, Log.INFO, TAG, "window sampler lease hooks installed")
    }

    /** 阻止系统在收起动画结束时把活动胶囊的材质类型清成 0（通常与关采样器同时发生）。 */
    private fun installMaterialCleanupGuard(loader: ClassLoader) {
        if (materialGuardInstalled) return
        materialGuardInstalled = true

        runCatching {
            val style = Class.forName("miui.systemui.util.MiBackgroundStyle", false, loader)
            val m = style.getDeclaredMethod(
                "setMiViewMaterialType", View::class.java, Int::class.javaPrimitiveType,
            ).apply { isAccessible = true }
            module.hook(m).setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("small-island-glass:style-material-type")
                .intercept { chain ->
                    val v = chain.getArg(0) as? View
                    val type = chain.getArg(1) as? Int
                    if (v != null && type != null && type != 1 && isRendering(v)) return@intercept null
                    chain.proceed()
                }
        }.onFailure { HookModuleLogger.log(module, Log.DEBUG, TAG, "style material guard unavailable", it) }

        runCatching {
            val compat = resolveGlassCompat(loader) ?: return@runCatching
            val m = compat.getDeclaredMethod(
                "setMiViewMaterialTypeCompat", Int::class.javaPrimitiveType, View::class.java,
            ).apply { isAccessible = true }
            module.hook(m).setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("small-island-glass:compat-material-type")
                .intercept { chain ->
                    val type = chain.getArg(0) as? Int
                    val v = chain.getArg(1) as? View
                    if (v != null && type != null && type != 1 && isRendering(v)) return@intercept null
                    chain.proceed()
                }
        }.onFailure { HookModuleLogger.log(module, Log.DEBUG, TAG, "compat material guard unavailable", it) }
    }

    /** 实例方法 setMiViewMaterialType(int) 的兜底守卫，按具体声明类只装一次。 */
    private fun installInstanceMaterialGuard(clazz: Class<*>) {
        runCatching {
            val m = clazz.getMethod("setMiViewMaterialType", Int::class.javaPrimitiveType)
            if (!instanceGuardMethods.add(m)) return@runCatching
            module.hook(m).setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("small-island-glass:instance-material-type")
                .intercept { chain ->
                    val v = chain.thisObject as? View
                    val type = chain.getArg(0) as? Int
                    if (v != null && type != null && type != 1 && isRendering(v)) return@intercept null
                    chain.proceed()
                }
        }
    }

    private fun isRendering(v: View): Boolean = renderingTargets.contains(v)

    private fun hasRenderingView(root: View): Boolean = synchronized(renderingTargets) {
        renderingTargets.any {
            it.isAttachedToWindow && isCapsuleView(it) && findWindowAncestor(it) === root
        }
    }

    private fun findWindowAncestor(view: View): View? {
        var cur: View? = view
        while (cur != null) {
            if (cur.javaClass.name == WINDOW_VIEW) return cur
            cur = cur.parent as? View
        }
        return null
    }

    private fun passBlurArgs(m: Method, enabled: Boolean, pkg: String?): Array<Any?> =
        if (m.parameterTypes.size >= 2) arrayOf(enabled, pkg) else arrayOf(enabled)

    private fun recordSampler(
        root: View,
        requested: Boolean,
        kept: Boolean,
        systemRoots: MutableSet<View>,
        retainedRoots: MutableSet<View>,
    ) {
        if (requested) systemRoots.add(root) else systemRoots.remove(root)
        if (kept) retainedRoots.add(root) else retainedRoots.remove(root)
    }

    /** 胶囊材质提交成功后获取租约：确保窗口/pass 采样器处于开启。 */
    private fun beginRendering(target: View) {
        renderingTargets.add(target)
        installInstanceMaterialGuard(target.javaClass)
        ensureLease(target)
    }

    private fun ensureLease(target: View) {
        val root = findWindowAncestor(target) ?: return
        ensureWindowBlur(root)
        ensurePassWindowBlur(root)
    }

    private fun ensureWindowBlur(root: View) {
        if (root in retainedWindowRoots || root in systemWindowRoots) return
        val m = runCatching {
            root.javaClass.getDeclaredMethod(
                "updateWindowBlur", Boolean::class.javaPrimitiveType,
            ).apply { isAccessible = true }
        }.getOrNull() ?: return
        if (writeSampler(m, root, arrayOf(true))) retainedWindowRoots.add(root)
    }

    private fun ensurePassWindowBlur(root: View) {
        if (root in retainedPassRoots || root in systemPassRoots) return
        val m = runCatching {
            root.javaClass.declaredMethods.firstOrNull { it.name == "updatePassWindowBlur" }
                ?.apply { isAccessible = true }
        }.getOrNull() ?: return
        if (writeSampler(m, root, passBlurArgs(m, true, root.context.packageName))) {
            retainedPassRoots.add(root)
        }
    }

    private fun closeRetainedWindowBlur(root: View) {
        if (!retainedWindowRoots.remove(root)) return
        val m = runCatching {
            root.javaClass.getDeclaredMethod(
                "updateWindowBlur", Boolean::class.javaPrimitiveType,
            ).apply { isAccessible = true }
        }.getOrNull() ?: return
        writeSampler(m, root, arrayOf(false))
    }

    private fun closeRetainedPassBlur(root: View) {
        if (!retainedPassRoots.remove(root)) return
        val m = runCatching {
            root.javaClass.declaredMethods.firstOrNull { it.name == "updatePassWindowBlur" }
                ?.apply { isAccessible = true }
        }.getOrNull() ?: return
        writeSampler(m, root, passBlurArgs(m, false, root.context.packageName))
    }

    private fun writeSampler(m: Method, root: View, args: Array<Any?>): Boolean {
        val prev = samplerWrite.get()
        samplerWrite.set(m)
        return try {
            runCatching { m.invoke(root, *args) }.isSuccess
        } finally {
            if (prev == null) samplerWrite.remove() else samplerWrite.set(prev)
        }
    }

    private fun releaseTarget(target: View) {
        if (!renderingTargets.remove(target)) return
        val root = findWindowAncestor(target)
        if (root != null && !hasRenderingView(root)) {
            closeRetainedPassBlur(root)
            closeRetainedWindowBlur(root)
        }
    }

    private fun releaseAll(reason: String) {
        val roots = synchronized(renderingTargets) {
            renderingTargets.mapNotNull { findWindowAncestor(it) }.distinct()
        }
        renderingTargets.clear()
        roots.forEach { root ->
            closeRetainedPassBlur(root)
            closeRetainedWindowBlur(root)
        }
        restoreAllFills(reason)
        if (roots.isNotEmpty()) {
            HookModuleLogger.log(module, Log.INFO, TAG, "sampler lease released reason=$reason roots=${roots.size}")
        }
    }

    // ---------------------------------------------------------------- 库存胶囊填充透明化

    /**
     * 仅在玻璃已对该窗口提交（或已在处理该宿主）后才透明，避免材质空窗期提前透空/闪烁。
     * 不在状态切换的第一时间提前介入：状态切换到材质提交之间有几十毫秒，提前清会露空。
     */
    private fun shouldTransparentOuter(bg: View): Boolean {
        if (touchedHosts.contains(bg)) return true
        val root = findWindowAncestor(bg) ?: return false
        return hasRenderingView(root)
    }

    private fun outerDrawableField(clazz: Class<*>): Field? {
        outerFieldCache[clazz]?.let { return it }
        val field = runCatching {
            var c: Class<*>? = clazz
            while (c != null) {
                runCatching { c.getDeclaredField("drawable") }.getOrNull()?.let { f ->
                    f.isAccessible = true
                    return@runCatching f
                }
                c = c.superclass
            }
            null
        }.getOrNull()
        outerFieldCache[clazz] = field
        return field
    }

    private fun invokeView(owner: Any?, methodName: String): View? {
        val o = owner ?: return null
        return runCatching { findNoArgMethod(o, methodName)?.invoke(o) as? View }.getOrNull()
    }

    private fun readStrokeWidth(d: GradientDrawable): Int? = runCatching {
        d.javaClass.getMethod("getStrokeWidth").invoke(d) as? Int
    }.getOrNull() ?: findFieldDeep(d.javaClass, "mStrokeWidth")?.getInt(d)

    private fun readStrokeColor(d: GradientDrawable): Int? = runCatching {
        (d.javaClass.getMethod("getStrokeColor").invoke(d) as? android.content.res.ColorStateList)
            ?.defaultColor
    }.getOrNull() ?: findFieldDeep(d.javaClass, "mStrokeColor")?.getInt(d)
        ?: findFieldDeep(d.javaClass, "mStrokeColorStateList")?.getInt(d)

    /**
     * 定向守卫：只对已跟踪的库存 drawable 实例，把系统动画帧里的改色/改描边强制成透明；
     * 其它 drawable、其它 View 完全不受影响。每个方法独立安装，缺一个不影响其余。
     */
    private fun installDrawableColorGuard() {
        if (drawableColorGuardInstalled) return
        drawableColorGuardInstalled = true
        val gd = GradientDrawable::class.java
        val csl = android.content.res.ColorStateList::class.java

        fun hookGd(name: String, params: Array<Class<*>>, replace: (Any?) -> Array<Any?>) {
            runCatching {
                val m = gd.getDeclaredMethod(name, *params)
                module.hook(m).setExceptionMode(ExceptionMode.PROTECTIVE)
                    .setId("small-island-glass:fill-$name-${params.size}")
                    .intercept { chain ->
                        val d = chain.thisObject as? GradientDrawable
                        if (d == null || trackedDrawables.isEmpty() || d !in trackedDrawables) {
                            return@intercept chain.proceed()
                        }
                        chain.proceed(replace(chain.getArg(0)))
                    }
            }.onFailure {
                HookModuleLogger.log(module, Log.DEBUG, TAG, "gd fill guard $name unavailable", it)
            }
        }

        hookGd("setColor", arrayOf(Int::class.javaPrimitiveType!!)) { arrayOf(Color.TRANSPARENT) }
        hookGd("setColor", arrayOf(csl)) {
            arrayOf(android.content.res.ColorStateList.valueOf(Color.TRANSPARENT))
        }
        hookGd("setColors", arrayOf(IntArray::class.java)) { arg ->
            val n = (arg as? IntArray)?.size ?: 1
            arrayOf(IntArray(n) { Color.TRANSPARENT })
        }
        hookGd("setStroke", arrayOf(Int::class.javaPrimitiveType!!, Int::class.javaPrimitiveType!!)) {
            arrayOf(0, Color.TRANSPARENT)
        }
        hookGd("setStroke", arrayOf(Int::class.javaPrimitiveType!!, csl)) {
            arrayOf(0, android.content.res.ColorStateList.valueOf(Color.TRANSPARENT))
        }

        runCatching {
            val m = ColorDrawable::class.java.getDeclaredMethod(
                "setColor", Int::class.javaPrimitiveType!!,
            )
            module.hook(m).setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("small-island-glass:color-drawable-setcolor")
                .intercept { chain ->
                    val cd = chain.thisObject as? ColorDrawable
                    if (cd == null || trackedColorDrawables.isEmpty() || cd !in trackedColorDrawables) {
                        return@intercept chain.proceed()
                    }
                    chain.proceed(arrayOf(Color.TRANSPARENT))
                }
        }.onFailure {
            HookModuleLogger.log(module, Log.DEBUG, TAG, "ColorDrawable guard unavailable", it)
        }

        HookModuleLogger.log(module, Log.INFO, TAG, "fill color/stroke guard installed")
    }

    /** 递归展开 Layer/Inset/Ripple 等包装，收集真正绘制填充的 GradientDrawable/ColorDrawable。 */
    private fun collectFillDrawables(d: Drawable?, out: MutableList<Drawable>, depth: Int) {
        if (d == null || depth > 5) return
        when (d) {
            is GradientDrawable, is ColorDrawable -> out.add(d)
            is LayerDrawable -> {
                for (i in 0 until d.numberOfLayers) {
                    collectFillDrawables(d.getDrawable(i), out, depth + 1)
                }
            }
            else -> runCatching {
                d.javaClass.getMethod("getDrawable").invoke(d) as? Drawable
            }.getOrNull()?.let { collectFillDrawables(it, out, depth + 1) }
        }
    }

    private fun transparentGradient(d: GradientDrawable) {
        if (!fillBackups.containsKey(d)) {
            fillBackups[d] = FillBackup(
                solidColor = runCatching { d.color?.defaultColor }.getOrNull(),
                gradientColors = runCatching { d.colors?.copyOf() }.getOrNull(),
                strokeWidth = readStrokeWidth(d),
                strokeColor = readStrokeColor(d),
            )
        }
        trackedDrawables.add(d)
        runCatching {
            val gradient = d.colors
            if (gradient != null) {
                d.setColors(IntArray(gradient.size) { Color.TRANSPARENT })
            } else {
                d.setColor(Color.TRANSPARENT)
            }
        }
        // 黑边也可能是 stock 描边：宽度置 0、颜色透明（原值已备份，还原时写回）。
        runCatching { d.setStroke(0, Color.TRANSPARENT) }
    }

    private fun transparentColor(cd: ColorDrawable) {
        if (!colorBackups.containsKey(cd)) colorBackups[cd] = cd.color
        trackedColorDrawables.add(cd)
        runCatching { cd.color = Color.TRANSPARENT }
    }

    private fun transparentViewFill(host: View?) {
        if (host == null) return
        touchedHosts.add(host)
        val draws = ArrayList<Drawable>()
        collectFillDrawables(host.background, draws, 0)
        draws.forEach { dd ->
            when (dd) {
                is GradientDrawable -> transparentGradient(dd)
                is ColorDrawable -> transparentColor(dd)
            }
        }
    }

    /**
     * 玻璃提交后，把会在缩放动画中与玻璃子 View 几何不同步、漏出黑边的库存胶囊层原地透明：
     * ①外层 DynamicIslandBackgroundView 自定义 drawable 字段；②共享 container；③mask。
     * 只改填充/描边颜色，保留对象、圆角、bounds、actual* 几何与裁剪，不置空、不清 blur、
     * 不动玻璃目标 big/small 自身背景（与玻璃同 bounds，且决定玻璃观感）。
     */
    private fun suppressMisalignedFills(owner: Any?, target: View?, explicitOuter: View? = null) {
        val before = fillBackups.size + colorBackups.size
        val outer = explicitOuter
            ?: resolveBackground(owner)
            ?: target?.let { findAncestorByClass(it, BACKGROUND_VIEW) }

        if (outer != null) {
            touchedHosts.add(outer)
            val field = outerDrawableField(outer.javaClass)
            val fieldDrawable = if (field != null) {
                runCatching { field.get(outer) as? Drawable }.getOrNull()
            } else null
            val fieldDraws = ArrayList<Drawable>()
            collectFillDrawables(fieldDrawable, fieldDraws, 0)
            fieldDraws.forEach { dd ->
                when (dd) {
                    is GradientDrawable -> transparentGradient(dd)
                    is ColorDrawable -> transparentColor(dd)
                }
            }
            transparentViewFill(outer)
        }

        transparentViewFill(invokeView(owner, "getContainer"))
        transparentViewFill(invokeView(owner, "getMask"))

        val after = fillBackups.size + colorBackups.size
        if (after > before && dumpedOuterOnce.add(outer ?: target ?: return)) {
            HookModuleLogger.log(
                module, Log.INFO, TAG,
                "misaligned stock fills transparent tracked=$after " +
                    "outer=${outer?.javaClass?.simpleName} ${outer?.width}x${outer?.height}",
            )
        }
    }

    /** 展开/隐藏/关闭时还原所有被改色的库存 drawable；系统已换新对象的不动新对象。 */
    private fun restoreAllFills(reason: String) {
        if (fillBackups.isEmpty() && colorBackups.isEmpty()) return
        var restored = 0
        fillBackups.forEach { (d, b) ->
            trackedDrawables.remove(d)
            runCatching {
                if (b.gradientColors != null) {
                    d.setColors(b.gradientColors)
                } else {
                    b.solidColor?.let { d.setColor(it) }
                }
                if (b.strokeWidth != null && b.strokeColor != null) {
                    d.setStroke(b.strokeWidth, b.strokeColor)
                }
            }
            restored++
        }
        fillBackups.clear()

        colorBackups.forEach { (cd, color) ->
            trackedColorDrawables.remove(cd)
            runCatching { cd.color = color }
            restored++
        }
        colorBackups.clear()

        touchedHosts.forEach { v ->
            runCatching { v.invalidate() }
            if (v.javaClass.name == BACKGROUND_VIEW) {
                runCatching { v.javaClass.getMethod("scheduleUpdate").invoke(v) }
            }
        }
        touchedHosts.clear()
        HookModuleLogger.log(module, Log.INFO, TAG, "stock fills restored reason=$reason n=$restored")
    }

    // ---------------------------------------------------------------- 分层诊断

    private fun viewIdName(v: View): String = runCatching {
        if (v.id == View.NO_ID) "" else v.resources.getResourceEntryName(v.id)
    }.getOrDefault("")

    private fun colorHex(c: Int?): String = c?.let { "0x%08X".format(it) } ?: "-"

    private fun drawableDesc(d: Drawable?, depth: Int = 0): String {
        if (d == null) return "-"
        if (depth > 3) return d.javaClass.simpleName
        return when (d) {
            is GradientDrawable -> {
                val solid = runCatching { d.color?.defaultColor }.getOrNull()
                val grad = runCatching { d.colors }.getOrNull()
                val radius = runCatching { d.cornerRadius }.getOrNull()
                "GD(solid=${colorHex(solid)}" +
                    ",grad=${grad?.joinToString("/") { colorHex(it) } ?: "-"}" +
                    ",r=$radius,sw=${readStrokeWidth(d)},sc=${colorHex(readStrokeColor(d))})"
            }
            is ColorDrawable -> "Color(${colorHex(d.color)})"
            is LayerDrawable -> {
                val inner = (0 until d.numberOfLayers).joinToString(",") {
                    drawableDesc(d.getDrawable(it), depth + 1)
                }
                "Layer[$inner]"
            }
            else -> {
                val wrapped = runCatching {
                    d.javaClass.getMethod("getDrawable").invoke(d) as? Drawable
                }.getOrNull()
                if (wrapped != null) "${d.javaClass.simpleName}(${drawableDesc(wrapped, depth + 1)})"
                else d.javaClass.simpleName
            }
        }
    }

    private fun viewLayerDesc(v: View?): String {
        if (v == null) return "null"
        return "${v.javaClass.simpleName}#${viewIdName(v)} v=${v.visibility} " +
            "a=${"%.2f".format(v.alpha)} L${v.left} T${v.top} R${v.right} B${v.bottom} " +
            "${v.width}x${v.height} bg=${drawableDesc(v.background)}"
    }

    private fun childrenDesc(parent: View?, label: String, sb: StringBuilder) {
        val g = parent as? ViewGroup ?: return
        val n = minOf(g.childCount, 8)
        for (i in 0 until n) {
            sb.append("  ").append(label).append("[$i]=").append(viewLayerDesc(g.getChildAt(i))).append('\n')
        }
    }

    /** 动画过程中节流转储各候选黑底层的颜色/几何，定位外层透明后仍漏黑的具体 View。 */
    private fun dumpCapsuleLayers(owner: Any?, target: View, reason: String) {
        val now = SystemClock.uptimeMillis()
        val key = owner ?: target
        if (now - (lastLayerDumpAt[key] ?: 0L) < 350L) return
        lastLayerDumpAt[key] = now
        runCatching {
            val outer = resolveBackground(owner) ?: findAncestorByClass(target, BACKGROUND_VIEW)
            val big = bigShapeView(owner)
            val lightBg = (big as? ViewGroup)?.let { g ->
                (0 until g.childCount).map { g.getChildAt(it) }
                    .firstOrNull { it.javaClass.simpleName.contains("LightBg") }
            }
            val root = findWindowAncestor(target)
            val sb = StringBuilder("capsule layers reason=$reason\n")
            sb.append("  window = ").append(viewLayerDesc(root)).append('\n')
            sb.append("  target = ").append(viewLayerDesc(target)).append('\n')
            sb.append("  outer  = ").append(viewLayerDesc(outer)).append('\n')
            if (outer != null) {
                val f = outerDrawableField(outer.javaClass)
                val fd = if (f != null) runCatching { f.get(outer) as? Drawable }.getOrNull() else null
                val al = runCatching { findFieldDeep(outer.javaClass, "actualLeft")?.getInt(outer) }.getOrNull()
                val at = runCatching { findFieldDeep(outer.javaClass, "actualTop")?.getInt(outer) }.getOrNull()
                val aw = runCatching { findFieldDeep(outer.javaClass, "actualWidth")?.getInt(outer) }.getOrNull()
                val ah = runCatching { findFieldDeep(outer.javaClass, "actualHeight")?.getInt(outer) }.getOrNull()
                sb.append("  outerField=").append(drawableDesc(fd))
                    .append(" actual=($al,$at,$aw,$ah)\n")
            }
            val container = invokeView(owner, "getContainer")
            val mask = invokeView(owner, "getMask")
            sb.append("  container=").append(viewLayerDesc(container)).append('\n')
            sb.append("  mask     = ").append(viewLayerDesc(mask)).append('\n')
            childrenDesc(container, "containerKids", sb)
            childrenDesc(mask, "maskKids", sb)
            sb.append("  big      = ").append(viewLayerDesc(big)).append('\n')
            sb.append("  small    = ").append(viewLayerDesc(smallShapeView(owner))).append('\n')
            sb.append("  lightBg  = ").append(viewLayerDesc(lightBg))
            HookModuleLogger.log(module, Log.INFO, TAG, sb.toString())
        }
    }

    /**
     * 紧凑胶囊专用中性柔光配方：优先系统通知卡片的 notification_glass_params_normal
     * （边缘折射/反射很弱，适合小药丸），取不到再用内置基线。
     * 不使用 EXPANDED_GLASS_TOKEN——那是展开大面板的强边缘配方，套到小胶囊会出现霓虹描边。
     */
    private fun resolveCompactRecipe(context: Context): FloatArray? {
        compactRecipe?.let { return it.copyOf() }
        val loaded = runCatching {
            val resources = ArrayList<Resources>(2)
            resources.add(context.resources)
            runCatching {
                context.createPackageContext("com.android.systemui", 0)
            }.getOrNull()?.resources?.let { resources.add(it) }

            for (res in resources) {
                val id = res.getIdentifier(
                    "notification_glass_params_normal", "array", "com.android.systemui",
                )
                if (id == 0) continue
                val arr = res.getStringArray(id)
                    .map { it.toFloatOrNull() ?: return@runCatching null }
                    .toFloatArray()
                if (arr.size >= 42 && hasSoftGlassRecipe(arr)) return@runCatching arr
            }
            null
        }.getOrNull()

        val result = loaded ?: COMPACT_GLASS_BASELINE
        if (result.size < 42 || !hasSoftGlassRecipe(result)) return null
        compactRecipe = result.copyOf()
        return result.copyOf()
    }

    private fun resolveGlassCompat(loader: ClassLoader): Class<*>? {
        glassCompatCache[loader]?.let { return it }
        val clazz = runCatching {
            Class.forName("com.miui.systemui.util.MiGlassCompat", false, loader)
        }.getOrNull() ?: runCatching {
            Class.forName("miui.systemui.util.MiGlassCompat", false, loader)
        }.getOrNull() ?: return null
        glassCompatCache[loader] = clazz
        return clazz
    }

    private fun resolveBlurCompat(loader: ClassLoader): Class<*>? {
        blurCompatCache[loader]?.let { return it }
        val clazz = runCatching {
            Class.forName("miui.systemui.util.MiBlurCompat", false, loader)
        }.getOrNull() ?: runCatching {
            Class.forName("miui.util.MiBlurCompat", false, loader)
        }.getOrNull() ?: return null
        blurCompatCache[loader] = clazz
        return clazz
    }

    private fun isBionicsActive(view: View, loader: ClassLoader): Boolean = runCatching {
        val style = styleCache.getOrPut(loader) {
            Class.forName("miui.systemui.util.MiBackgroundStyle", false, loader)
        }
        style.getMethod("isBionicsActive", Context::class.java).invoke(null, view.context) as? Boolean ?: false
    }.getOrDefault(false)

    // ---------------------------------------------------------------- 目标解析

    /**
     * 只接受“胶囊尺寸”的收起态子 View：宽 < 1200、高 < 280、非 GONE，且不是全屏外层背景/窗口、
     * 不是展开面板/转场 FakeView。外层 DynamicIslandBackgroundView 虽然在胶囊态画着胶囊轮廓，
     * 但它本身是 1440x3200 全屏覆盖层，对它上玻璃会把整屏糊掉，必须排除。
     */
    private fun isCapsuleView(v: View?): Boolean {
        if (v == null || !v.isAttachedToWindow || v.visibility == View.GONE) return false
        val cn = v.javaClass.name
        if (cn == BACKGROUND_VIEW || cn == WINDOW_VIEW) return false
        if (cn.contains("ExpandedView") || cn.contains("FakeView")) return false
        val w = v.width
        val h = v.height
        if (w <= 0 || h <= 0 || w > 1200 || h > 280) return false
        return true
    }

    private fun resolveCompactTarget(owner: Any?, _bg: View?, type: Int): View? {
        targetByOwner[owner]?.get()?.takeIf { isCapsuleView(it) }?.let { return it }

        val shape = when (type) {
            TYPE_BIG -> bigShapeView(owner) ?: smallShapeView(owner)
            TYPE_SMALL -> smallShapeView(owner) ?: bigShapeView(owner)
            else -> bigShapeView(owner) ?: smallShapeView(owner)
        }
        if (isCapsuleView(shape)) return shape

        // 不再回退到全屏外层 bg；找不到合格胶囊子 View 时本帧跳过，等下一帧/状态切换。
        return null
    }

    private fun smallShapeView(owner: Any?): View? =
        findNamedView(owner, "smallIslandView", "getSmallIslandView")

    private fun bigShapeView(owner: Any?): View? =
        findNamedView(owner, "bigIslandView", "getBigIslandView")

    private fun expandedView(owner: Any?): View? =
        findNamedView(owner, "expandedView", "getExpandedView")

    private fun resolveBackground(content: Any?): View? {
        val cv = content as? View ?: return null
        (findFieldDeep(cv.javaClass, "backgroundView")?.get(cv) as? View)?.let { return it }
        return findAncestorByClass(cv, BACKGROUND_VIEW)
            ?: findChildByClass(findRoot(cv), BACKGROUND_VIEW)
    }

    private fun resolveOwner(bg: View): Any? {
        ownerByView[bg]?.get()?.let { return it }
        findChildByClass(bg, BASE_CONTENT)?.let { return it }
        var parent = bg.parent as? View
        var depth = 0
        while (parent != null && depth < 12) {
            if (parent.javaClass.name == BASE_CONTENT) return parent
            parent = parent.parent as? View
            depth++
        }
        return null
    }

    // ---------------------------------------------------------------- 状态分类

    private fun readStateObject(owner: Any?): Any? {
        if (owner == null) return null
        return findFieldDeep(owner.javaClass, "state")?.get(owner)
            ?: findNoArgMethod(owner, "getState")?.invoke(owner)
    }

    private fun classifyState(state: Any?): Int {
        if (state == null) return TYPE_UNKNOWN
        // 个别版本 state 是整型状态码。
        if (state is Int) {
            return when (state) {
                1 -> TYPE_SMALL
                2 -> TYPE_BIG
                3 -> TYPE_EXPAND
                4 -> TYPE_HIDDEN
                else -> TYPE_UNKNOWN
            }
        }
        val simple = state.javaClass.simpleName
        val name = state.javaClass.name
        return when {
            simple == "SmallIsland" || name.endsWith("SmallIsland") -> TYPE_SMALL
            simple.contains("Expanded") || name.contains("Expanded") -> TYPE_EXPAND
            simple.contains("BigIsland") || name.contains("BigIsland") -> TYPE_BIG
            simple.contains("Hidden") || simple == "Empty" || name.endsWith("Empty") -> TYPE_HIDDEN
            else -> TYPE_UNKNOWN
        }
    }

    // ---------------------------------------------------------------- 诊断

    private fun beat(view: View, owner: Any?, type: Int, source: String, reason: String) {
        val now = SystemClock.uptimeMillis()
        val last = beatAt[view] ?: 0L
        if (now - last < 2500L) return
        beatAt[view] = now
        runCatching {
            if (!hierarchyDumped.contains(view)) {
                hierarchyDumped.add(view)
                dumpHierarchy(view)
            }
            val loader = pluginLoader ?: view.javaClass.classLoader
            HookModuleLogger.log(
                module, Log.INFO, TAG,
                "beat reason=$reason src=$source type=${typeName(type)} " +
                    "view=${view.javaClass.simpleName} v=${view.visibility} a=${"%.2f".format(view.alpha)} " +
                    "${view.width}x${view.height} capsule=${isCapsuleView(view)} " +
                    "applied=${appliedTargets.contains(view)} " +
                    "bionics=${isBionicsActive(view, loader)} " +
                    "compat=${resolveGlassCompat(loader)?.simpleName ?: "NONE"} " +
                    "owner=${owner?.javaClass?.simpleName ?: "null"} " +
                    "small=${smallShapeView(owner)?.let { "${it.javaClass.simpleName} v=${it.visibility} ${it.width}x${it.height}" } ?: "null"} " +
                    "big=${bigShapeView(owner)?.let { "${it.javaClass.simpleName} v=${it.visibility} ${it.width}x${it.height}" } ?: "null"} " +
                    "expanded=${expandedView(owner)?.let { "${it.javaClass.simpleName} v=${it.visibility}" } ?: "null"}",
            )
        }
    }

    private fun dumpHierarchy(root: View) {
        runCatching {
            val sb = StringBuilder("hierarchy dump of ${root.javaClass.name}:\n")
            fun idName(v: View): String = runCatching {
                if (v.id == View.NO_ID) "" else root.resources.getResourceEntryName(v.id)
            }.getOrDefault("")
            fun walk(v: View, depth: Int) {
                if (depth > 5 || sb.length > 6500) return
                sb.append("  ".repeat(depth)).append(v.javaClass.simpleName)
                    .append(" #").append(idName(v))
                    .append(" v=").append(v.visibility)
                    .append(" a=").append("%.2f".format(v.alpha))
                    .append(" ").append(v.width).append("x").append(v.height)
                    .append(" bg=").append(v.background?.javaClass?.simpleName ?: "-").append('\n')
                if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i), depth + 1)
            }
            walk(root, 0)
            HookModuleLogger.log(module, Log.INFO, TAG, sb.toString())
        }
    }

    // ---------------------------------------------------------------- 反射工具

    private fun findFieldDeep(clazz: Class<*>, name: String): Field? {
        var current: Class<*>? = clazz
        while (current != null && current != Any::class.java) {
            runCatching { current.getDeclaredField(name) }.getOrNull()?.let {
                it.isAccessible = true
                return it
            }
            current = current.superclass
        }
        return null
    }

    private fun findNoArgMethod(target: Any, name: String): Method? {
        var current: Class<*>? = target.javaClass
        while (current != null && current != Any::class.java) {
            runCatching { current.getDeclaredMethod(name) }.getOrNull()?.let {
                it.isAccessible = true
                return it
            }
            current = current.superclass
        }
        return null
    }

    private fun findNamedView(owner: Any?, fieldName: String, getterName: String): View? {
        if (owner == null) return null
        (findFieldDeep(owner.javaClass, fieldName)?.get(owner) as? View)?.let { return it }
        return findNoArgMethod(owner, getterName)?.invoke(owner) as? View
    }

    private fun findChildByClass(root: View, className: String): View? {
        if (root.javaClass.name == className) return root
        if (root !is ViewGroup) return null
        for (i in 0 until root.childCount) {
            findChildByClass(root.getChildAt(i), className)?.let { return it }
        }
        return null
    }

    private fun findAncestorByClass(view: View, className: String): View? {
        var current: View? = view
        var depth = 0
        while (current != null && depth < 16) {
            if (current.javaClass.name == className) return current
            current = current.parent as? View
            depth++
        }
        return null
    }

    private fun findRoot(view: View): View {
        var root = view
        while (root.parent is View) root = root.parent as View
        return root
    }

    private fun typeName(type: Int) = when (type) {
        TYPE_SMALL -> "SMALL"
        TYPE_BIG -> "BIG"
        TYPE_EXPAND -> "EXPAND"
        TYPE_HIDDEN -> "HIDDEN"
        else -> "UNKNOWN"
    }

    companion object {
        private const val TAG = "SmallIslandGlass"
        private const val BASE_CONTENT =
            "miui.systemui.dynamicisland.window.content.DynamicIslandBaseContentView"
        private const val BACKGROUND_VIEW =
            "miui.systemui.dynamicisland.DynamicIslandBackgroundView"
        private const val WINDOW_VIEW =
            "miui.systemui.dynamicisland.window.DynamicIslandWindowView"
        private const val STATE_BASE =
            "miui.systemui.dynamicisland.event.DynamicIslandState"

        private const val TYPE_UNKNOWN = 0
        private const val TYPE_SMALL = 1
        private const val TYPE_BIG = 2
        private const val TYPE_EXPAND = 3
        private const val TYPE_HIDDEN = 4

        /**
         * 紧凑通知/胶囊面板的中性柔光基线（与 ClassicControlCenterHook
         * CLASSIC_CC_SOFT_GLASS_BASELINE 同源）：弱边缘折射/反射，避免小药丸出现霓虹描边。
         */
        private val COMPACT_GLASS_BASELINE = floatArrayOf(
            .67f, .16f, .09f, 0f, .24f, 1.4f, -.02f, .3f, .6f, 1f,
            .03f, 1f, 1f, 1f, .1f, .2f, .3f, 1f, 1f, 72f, 3.8f, 80f, 800f,
            1.2f, 1f, -.4f, .6f, -.8f, 1.4f, .7f, .8f, 1.15f, 4f, 2f,
            0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f,
        )
    }
}
