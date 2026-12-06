// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 btm_m
package btm.m.os4.systemuihook

import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Rect
import android.graphics.Region
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.service.notification.StatusBarNotification
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import android.widget.ImageView
import btm.m.os4.systemuihook.ModuleLog as Log
import io.github.libxposed.api.XposedInterface.ExceptionMode
import io.github.libxposed.api.XposedInterface.HookBuilder
import io.github.libxposed.api.XposedInterface.HookHandle
import io.github.libxposed.api.XposedModule
import java.lang.ref.WeakReference
import java.lang.reflect.Executable
import java.lang.reflect.Method
import java.util.WeakHashMap
import kotlin.math.ceil
import kotlin.math.roundToInt

internal class MultiSmallIslandHook(
    private val module: XposedModule,
    private val hookDeoptimized: (Executable) -> HookBuilder,
    private val logTag: String,
) {
    private val installed = mutableSetOf<Class<*>>()
    private var clockHookInstalled = false
    private var clockView: WeakReference<View>? = null
    private var clockContainer: WeakReference<View>? = null
    private var notificationIconArea: WeakReference<View>? = null
    private var notificationIconVisibleState: Method? = null
    private var clockShift = 0
    private var appliedTranslation = 0f
    private var islandWindow: WeakReference<FrameLayout>? = null
    private var clockShiftOwner: WeakReference<FrameLayout>? = null

    fun installClock(loader: ClassLoader) {
        if (clockHookInstalled) return
        runCatching {
            val statusBar = loader.loadClass("com.android.systemui.statusbar.phone.MiuiPhoneStatusBarView")
            notificationIconVisibleState = runCatching {
                loader.loadClass("com.android.systemui.statusbar.StatusBarIconView").getMethod("getVisibleState")
            }.getOrNull()
            val method = statusBar.getDeclaredMethod("onAttachedToWindow")
            hookDeoptimized(method).setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("island:multiple-small:status-bar-clock").intercept { chain ->
                    val original = chain.proceed()
                    val bar = chain.thisObject as View
                    val ids = bar.resources
                    val clock = bar.findViewById<View>(ids.getIdentifier("clock", "id", "com.android.systemui"))
                    val container = bar.findViewById<View>(
                        ids.getIdentifier("phone_status_bar_left_container", "id", "com.android.systemui"),
                    )
                    if (clock != null && container != null && clock.parent === container &&
                        clockView?.get() !== clock
                    ) {
                        clockShiftOwner?.get()?.let { moveClock(it, 0) }
                        clockView = WeakReference(clock)
                        clockContainer = WeakReference(container)
                        notificationIconArea = bar.findViewById<View>(
                            ids.getIdentifier("notification_icon_area", "id", "com.android.systemui"),
                        )?.let(::WeakReference)
                        observeClockSpace(bar, clock)
                        islandWindow?.get()?.postInvalidateOnAnimation()
                    }
                    original
                }
            clockHookInstalled = true
        }.onFailure { error ->
            HookModuleLogger.log(module, Log.WARN, logTag, "Could not bind status bar clock for multiple islands", error)
        }
    }

    private fun observeClockSpace(bar: View, clock: View) {
        var previous: ClockSpace? = null
        val observer = bar.viewTreeObserver
        val listener = ViewTreeObserver.OnPreDrawListener {
            val root = islandWindow?.get()
            if (root != null && clockView?.get() === clock) {
                val current = clockSpace(root, bar.layoutDirection == View.LAYOUT_DIRECTION_RTL)
                if (current != previous) {
                    previous = current
                    root.postInvalidateOnAnimation()
                }
            }
            true
        }
        observer.addOnPreDrawListener(listener)
        bar.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(view: View) = Unit

            override fun onViewDetachedFromWindow(view: View) {
                if (observer.isAlive) observer.removeOnPreDrawListener(listener)
                view.removeOnAttachStateChangeListener(this)
                if (clockView?.get() === clock) {
                    clockShiftOwner?.get()?.let { moveClock(it, 0) }
                    clockView = null
                    clockContainer = null
                    notificationIconArea = null
                    islandWindow?.get()?.postInvalidateOnAnimation()
                }
            }
        })
    }

    private fun currentClockShift(container: View): Int =
        if (container.translationX == appliedTranslation) clockShift else 0

    private fun moveClock(root: FrameLayout, translation: Int) {
        if (translation == 0 && clockShiftOwner?.get() !== root) return
        val container = clockContainer?.get()
        if (container != null) {
            val target = container.translationX - currentClockShift(container) + translation
            if (container.translationX != target) container.translationX = target
            appliedTranslation = target
        }
        clockShift = translation
        clockShiftOwner = if (translation == 0) null else WeakReference(root)
    }

    // Distances measured from the clock side, relative to the island window.
    private fun clockSpace(root: FrameLayout, rtl: Boolean): ClockSpace? {
        val clock = clockView?.get()?.takeIf { it.isShown && it.alpha > 0f && it.width > 0 } ?: return null
        val container = clockContainer?.get() as? ViewGroup ?: return null
        if (clock.display?.displayId != root.display?.displayId || root.width <= 0) return null
        val shift = currentClockShift(container)
        val windowOrigin = IntArray(2).also(root::getLocationOnScreen)[0]
        val location = IntArray(2)
        var outer = root.width
        var inner = 0
        val iconArea = notificationIconArea?.get()
        val visibleState = notificationIconVisibleState
        fun measure(child: View, inIconArea: Boolean) {
            if (child.visibility != View.VISIBLE || child.alpha <= 0f || child.width <= 0) return
            if (inIconArea && child is ViewGroup) {
                for (index in 0 until child.childCount) measure(child.getChildAt(index), true)
                return
            }
            if (inIconArea && visibleState != null && visibleState.declaringClass.isInstance(child) &&
                visibleState.invoke(child) == 2
            ) return
            child.getLocationOnScreen(location)
            val left = location[0] - windowOrigin - shift
            val start = if (rtl) root.width - left - child.width else left
            outer = minOf(outer, start)
            inner = maxOf(inner, start + child.width)
        }
        for (index in 0 until container.childCount) {
            val child = container.getChildAt(index)
            // The icon area's measured width includes space reserved for future notifications.
            measure(child, child === iconArea)
        }
        if (inner <= outer || inner > root.width) return null
        val density = root.resources.displayMetrics.density
        val cutout = root.rootWindowInsets?.displayCutout
        val safeInset = if (rtl) cutout?.safeInsetRight else cutout?.safeInsetLeft
        val edge = (safeInset ?: 0) + (12 * density).roundToInt()
        val travel = (outer - edge).coerceAtLeast(0)
        return ClockSpace(inner, travel)
    }

    private data class ClockSpace(val innerEdge: Int, val travel: Int)

    fun install(loader: ClassLoader): Unit = synchronized(installed) {
        runCatching {
            val window = loader.loadClass("$ISLAND.window.DynamicIslandWindowView")
            if (window in installed) return
            val hooks = PluginHooks(loader, window)
            hooks.install()
            installed.add(window)
        }.onFailure { error ->
            HookModuleLogger.log(module, Log.WARN, logTag, "Could not install multiple small islands", error)
        }
        Unit
    }

    private inner class PluginHooks(loader: ClassLoader, window: Class<*>) {
        private val content = loader.loadClass("$ISLAND.window.content.DynamicIslandContentView")
        private val coordinator = loader.loadClass("$ISLAND.event.DynamicIslandEventCoordinator")
        private val clickCoordinator = loader.loadClass("$ISLAND.event.ClickEventCoordinator")
        private val state = loader.loadClass("$ISLAND.event.DynamicIslandState")
        private val hidden = loader.loadClass("$ISLAND.event.DynamicIslandState\$Hidden")
        private val event = loader.loadClass("$ISLAND.event.DynamicIslandEvent")
        private val click = loader.loadClass("$ISLAND.event.DynamicIslandEvent\$ClickDynamicIsland")
            .getField("INSTANCE").get(null)
        private val expandedHandler = loader.loadClass("$ISLAND.event.handler.ExpandedStateHandler")
        private val phoneHelper = loader.loadClass("$ISLAND.window.content.helpers.DynamicIslandContentViewPhoneHelper")
        private val params = loader.loadClass("$ISLAND.model.IslandContentViewCalculationParams")
        private val result = loader.loadClass("$ISLAND.model.IslandContentViewCalculationResult")
        private val common = loader.loadClass("miui.systemui.util.CommonUtils")
        private val commonInstance = common.getField("INSTANCE").get(null)
        private val isRtl = common.getMethod("isLayoutRtl", Context::class.java)
        private val isTablet = common.getMethod("getIS_TABLET")
        private val hiddenList = coordinator.getDeclaredField("hiddenList").apply { isAccessible = true }
        private val isTempHidden = coordinator.getMethod("isTempHidden", content)
        private val canClick = content.getDeclaredMethod("canClick", state).apply { isAccessible = true }
        private val canExpand = window.getMethod(
            "canExpanded", Boolean::class.javaPrimitiveType, View::class.java, String::class.java,
        )
        private val dispatch = coordinator.getMethod("dispatchEvent", event, content)
        private val userExpanded = coordinator.getMethod("setUserExpanded", Boolean::class.javaPrimitiveType)
        private val fillHidden = loader.loadClass("$ISLAND.event.handler.HiddenStateHandler")
            .getMethod("handleFillInState", ArrayList::class.java)
        private val expand = expandedHandler.getMethod(
            "handleReplacedState", content, ArrayList::class.java, Boolean::class.javaObjectType,
        )
        private val copyWidth = result.getMethod(
            "copy", *Array(9) { Int::class.javaPrimitiveType!! },
        )
        private val attach = window.getDeclaredMethod("onAttachedToWindow")
        private val touch = window.getDeclaredMethod("dispatchTouchEvent", MotionEvent::class.java)
        private val calculateWidth = content.getDeclaredMethod("calculateBigIslandWidth")
        private val calculatePhoneWidth = phoneHelper.getDeclaredMethod("calculateBigIslandWidth", params)
        private val handleEvent = coordinator.getDeclaredMethod("handleEvent", event, content)
        private val touchRegion = coordinator.getDeclaredMethod("getFakeExpandedTrackingRegion", Region::class.java)
        private val handleClick = clickCoordinator.getDeclaredMethod("handleAppEvent", event, content, ArrayList::class.java)
        private val getters = mutableMapOf<Class<*>, MutableMap<String, Method>>()
        private val widthReservation = ThreadLocal<Reservation>()
        private val reserved = WeakHashMap<View, Reservation>()
        private val accessories = WeakHashMap<FrameLayout, WeakReference<ExtraIslandView>>()
        private val clicked = ThreadLocal<View>()
        private var loggedFailure = false

        fun install() {
            val handles = mutableListOf<HookHandle>()
            fun hook(method: Method) = hookDeoptimized(method)
                .setId("island:multiple-small:${method.declaringClass.simpleName}:${method.name}")
                .setExceptionMode(ExceptionMode.PROTECTIVE)

            try {
                handles += hook(attach).intercept { chain ->
                    val original = chain.proceed()
                    val root = chain.thisObject as FrameLayout
                    if (accessories[root]?.get() == null && isTablet.invoke(commonInstance) == false) {
                        val extra = ExtraIslandView(root)
                        accessories[root] = WeakReference(extra)
                        islandWindow = WeakReference(root)
                        root.addView(extra, FrameLayout.LayoutParams(0, 0, Gravity.TOP or Gravity.LEFT))
                    }
                    original
                }
                handles += hook(touch).intercept { chain ->
                    val extra = accessories[chain.thisObject]?.get()
                    val motion = chain.getArg(0) as? MotionEvent
                    if (motion != null && extra?.dispatchFromWindow(motion) == true) true else chain.proceed()
                }
                handles += hook(calculateWidth).intercept { chain ->
                    val main = chain.thisObject as View
                    val previous = widthReservation.get()
                    val owner = main.call("getDynamicIslandEventCoordinator")
                    val root = owner?.call("getWindowView") as? FrameLayout
                    val reserve = owner != null && root != null && accessories[root]?.get() != null &&
                        root.call("getCurrentBigIslandState") === main && candidate(root, owner) != null
                    val reservation = if (reserve) reservation(root, main) else null
                    widthReservation.set(reservation)
                    try {
                        chain.proceed().also {
                            if (reservation == null) reserved.remove(main) else reserved[main] = reservation
                        }
                    } finally {
                        if (previous == null) widthReservation.remove() else widthReservation.set(previous)
                    }
                }
                handles += hook(calculatePhoneWidth).intercept { chain ->
                    val original = chain.proceed()
                    val reservation = widthReservation.get() ?: return@intercept original
                    if (original == null) return@intercept null
                    reserveLeadingSpace(chain.thisObject!!, chain.getArg(0)!!, original, reservation)
                }
                handles += hook(handleEvent).intercept { chain ->
                    val original = chain.proceed()
                    val root = chain.thisObject?.call("getWindowView") as? FrameLayout
                    if (root != null && accessories[root]?.get() != null) root.postInvalidateOnAnimation()
                    original
                }
                handles += hook(touchRegion).intercept { chain ->
                    val original = chain.proceed() as Region
                    val root = chain.thisObject?.call("getWindowView") as? FrameLayout
                    val bounds = accessories[root]?.get()?.touchBounds
                    if (original.isEmpty || bounds == null) original else Region(original).apply {
                        op(bounds, Region.Op.UNION)
                    }
                }
                handles += hook(handleClick).intercept { chain ->
                    val target = clicked.get()
                    if (target != null && chain.getArg(0) === click && chain.getArg(1) === target) {
                        @Suppress("UNCHECKED_CAST")
                        val queue = chain.getArg(2) as ArrayList<View>
                        val handler = chain.thisObject!!
                        val index = queue.indexOfFirst { it === target }
                        if (index >= 0 && hidden.isInstance(target.call("getState"))) {
                            val hiddenHandler = handler.call("getHiddenStateHandler")
                            val expanded = handler.call("getExpandedStateHandler")
                            val windowState = handler.call("getWindowState")
                            queue.removeAt(index)
                            fillHidden.invoke(hiddenHandler, queue)
                            expand.invoke(expanded, target, queue, false)
                            windowState?.call("collapseImmerseIslands")
                        }
                    }
                    // The original ClickEventCoordinator commits the queued native states.
                    chain.proceed()
                }
            } catch (error: Throwable) {
                handles.asReversed().forEach { runCatching { it.unhook() } }
                throw error
            }
        }

        private fun candidate(root: FrameLayout, owner: Any): View? {
            if (root.resources.configuration.orientation != Configuration.ORIENTATION_PORTRAIT ||
                owner.call("isTinyScreen") == true || owner.call("getKeyguardShowing") == true ||
                owner.call("getInConfigRebuild") == true || owner.call("getTempShow") != null ||
                root.call("getCurrentExpandedState") != null
            ) return null
            val main = root.call("getCurrentBigIslandState") as? View ?: return null
            val first = root.call("getCurrentSmallIslandState") as? View ?: return null
            if (!main.isAttachedToWindow || !first.isAttachedToWindow ||
                isTempHidden.invoke(owner, main) == true || isTempHidden.invoke(owner, first) == true
            ) return null

            val mainKey = main.call("getIslandKey")
            val firstKey = first.call("getIslandKey")
            return (hiddenList.get(owner) as? List<*>)?.firstOrNull {
                it is View && it !== main && it !== first && it.isAttachedToWindow &&
                    hidden.isInstance(it.call("getState")) && it.call("getIslandKey").let { key ->
                        key != null && key != mainKey && key != firstKey
                    } && isTempHidden.invoke(owner, it) == false
            } as? View
        }

        private fun reservation(root: FrameLayout, main: View): Reservation? {
            val rtl = isRtl.invoke(null, root.context) == true
            val first = root.call("getCurrentSmallIslandState") as? View ?: return null
            val bigView = main.call("getBigIslandView") as? View ?: return null
            val clock = clockSpace(root, rtl)
            val clockEdge = clock?.let { it.innerEdge - it.travel }
                ?: main.float("getClockWidth").takeIf { it > 0f }?.let { ceil(it).toInt() }
                ?: return null
            val centerTimesTwo = if (bigView.isShown && bigView.alpha > 0f && bigView.width > 0) {
                val rootX = IntArray(2).also(root::getLocationOnScreen)[0]
                val bigX = IntArray(2).also(bigView::getLocationOnScreen)[0] - rootX
                val leadingEdge = if (rtl) root.width - bigX - bigView.width else bigX
                val centeringRemainder = (root.width - bigView.width) and 1
                2 * leadingEdge + bigView.width + if (rtl) -centeringRemainder else centeringRemainder
            } else {
                null
            }
            val height = maxOf(main.int("getIslandViewHeight"), first.int("getIslandViewHeight"))
            return Reservation(clockEdge, centerTimesTwo, height, root.resources.displayMetrics.density)
        }

        private fun reserveLeadingSpace(helper: Any, input: Any, output: Any, reservation: Reservation): Any {
            if (input.call("isFoldScreenLayoutLarge") == true) return output
            val rtl = input.call("isRtl") == true
            val screenWidth = input.int("getScreenWidth")
            val width = output.int("getBigIslandViewWidthHasSmallIsland")
            val x = output.int("getBigIslandXHasSmallIsland")
            val left = output.int("getBigIslandLeftWidthHasSmallIsland")
            val right = output.int("getBigIslandRightWidthHasSmallIsland")
            if (width <= 0) return output
            val leadingSpace = if (rtl) screenWidth - x - width else x
            val height = reservation.height
            if (height <= 0) return output
            val density = reservation.density
            val clockGap = (6 * density).roundToInt()
            val islandGap = maxOf(input.int("getSpace"), (4 * density).roundToInt())
            val configuredMinimum = helper.int("getBigIslandMinWidth")
            val stockMinimum = (ISLAND_BIG_WIDTH_DEFAULT * density).roundToInt()
            val trim = multiSmallIslandTrim(
                leadingSpace, reservation.clockEdge, height, clockGap, islandGap,
                left, width, minOf(configuredMinimum, stockMinimum), reservation.centerTimesTwo,
            )
            if (trim == 0) return output
            // The phone helper stores left/right in logical order. Keep the trailing edge fixed.
            return copyWidth.invoke(
                output, output.int("getBigIslandViewWidth"), output.int("getBigIslandLeftWidth"),
                output.int("getBigIslandRightWidth"), output.int("getBigIslandX"),
                output.int("getBigIslandMarginWidth"), width - trim, left - trim, right,
                if (rtl) x else x + trim,
            )!!
        }

        private inner class ExtraIslandView(private val root: FrameLayout) : ImageView(root.context),
            ViewTreeObserver.OnPreDrawListener {
            private var source: View? = null
            private var sourceData: Any? = null
            private var widthUpdatePending = false
            private var touchSource: View? = null
            private var ownsTouch = false
            private var preDrawObserver: ViewTreeObserver? = null
            var touchBounds: Rect? = null
                private set

            init {
                visibility = INVISIBLE
                scaleType = ScaleType.FIT_CENTER
                setOnClickListener { open() }
            }

            override fun onAttachedToWindow() {
                super.onAttachedToWindow()
                preDrawObserver = viewTreeObserver.also { it.addOnPreDrawListener(this) }
            }

            override fun onDetachedFromWindow() {
                moveClock(root, 0)
                preDrawObserver?.takeIf { it.isAlive }?.removeOnPreDrawListener(this)
                preDrawObserver = null
                touchBounds = null
                source = null
                sourceData = null
                touchSource = null
                ownsTouch = false
                setImageDrawable(null)
                visibility = INVISIBLE
                super.onDetachedFromWindow()
            }

            override fun onPreDraw(): Boolean {
                runCatching { update() }.onFailure {
                    moveClock(root, 0)
                    visibility = INVISIBLE
                    touchBounds = null
                    reportFailure(it)
                }
                return true
            }

            private fun update() {
                val owner = root.call("getEventCoordinator") ?: run {
                    moveClock(root, 0)
                    return
                }
                val main = root.call("getCurrentBigIslandState") as? View
                val next = candidate(root, owner)
                val animating = owner.call("getWindowAnimRunning") == true || owner.call("getSwiping") == true
                val reservation = if (main != null && next != null && !animating) reservation(root, main) else null
                if (main != null && !animating && reserved[main] != reservation && !widthUpdatePending) {
                    widthUpdatePending = true
                    root.post {
                        widthUpdatePending = false
                        runCatching {
                            if (root.isAttachedToWindow && root.call("getCurrentBigIslandState") === main) {
                                main.call("updateBigIslandViewWidth")
                            }
                        }.onFailure(::reportFailure)
                    }
                }
                val layout = if (main != null && next != null && !animating) bounds(main) else null
                if (layout == null || next == null) {
                    moveClock(root, 0)
                    show(null, null, owner)
                    return
                }
                val data = next.call("getCurrentIslandData")
                if (source !== next || sourceData !== data) {
                    setImageDrawable(icon(next, data))
                    source = next
                    sourceData = data
                }
                moveClock(root, layout.clockTranslation.takeIf { drawable != null } ?: 0)
                show(next, layout.bounds.takeIf { drawable != null }, owner)
            }

            private fun bounds(main: View): IslandPlacement? {
                val bigView = main.call("getBigIslandView") as? View ?: return null
                val first = root.call("getCurrentSmallIslandState") as? View ?: return null
                val smallView = first.call("getSmallIslandView") as? View ?: return null
                if (!bigView.isShown || !smallView.isShown || bigView.alpha <= 0f || smallView.alpha <= 0f) {
                    return null
                }
                val rtl = isRtl.invoke(null, context) == true
                val rootPosition = IntArray(2).also(root::getLocationOnScreen)
                val mainPosition = IntArray(2).also(bigView::getLocationOnScreen)
                val bigX = mainPosition[0] - rootPosition[0]
                val height = maxOf(bigView.height, smallView.height)
                val top = mainPosition[1] - rootPosition[1] + (bigView.height - height) / 2
                if (bigView.width <= 0 || height <= 0 || top < 0 || top + height > root.height) return null
                val density = resources.displayMetrics.density
                val islandGap = maxOf(main.int("getSpace"), (4 * density).roundToInt())
                val clockGap = (6 * density).roundToInt()
                val clock = clockSpace(root, rtl)
                    ?: main.float("getClockWidth").takeIf { it > 0f }?.let { ClockSpace(ceil(it).toInt(), 0) }
                    ?: return null
                val leadingSpace = if (rtl) root.width - bigX - bigView.width else bigX
                val clockTravel = multiSmallIslandClockTravel(
                    leadingSpace, clock.innerEdge, height, clockGap, islandGap, clock.travel,
                ) ?: return null
                val left = if (rtl) bigX + bigView.width + islandGap else bigX - islandGap - height
                return IslandPlacement(
                    Rect(left, top, left + height, top + height),
                    if (rtl) clockTravel else -clockTravel,
                )
            }

            private fun show(target: View?, bounds: Rect?, owner: Any) {
                if (bounds == null) {
                    visibility = INVISIBLE
                    if (target == null && source != null) {
                        source = null
                        sourceData = null
                        setImageDrawable(null)
                    }
                } else {
                    val params = layoutParams
                    if (params.width != bounds.width() || params.height != bounds.height()) {
                        params.width = bounds.width()
                        params.height = bounds.height()
                        layoutParams = params
                        val diameter = minOf(bounds.width(), bounds.height())
                        val padding = (diameter * 0.21f).roundToInt()
                        setPadding(padding, padding, padding, padding)
                        background = GradientDrawable().apply {
                            setColor(Color.BLACK)
                            cornerRadius = diameter / 2f
                            setStroke(resources.displayMetrics.density.roundToInt().coerceAtLeast(1), 0xff363638.toInt())
                        }
                    }
                    translationX = bounds.left.toFloat()
                    translationY = bounds.top.toFloat()
                    visibility = VISIBLE
                }
                if (touchBounds != bounds) {
                    touchBounds = bounds
                    owner.call("updateTouchRegion")
                }
            }

            private fun icon(target: View, data: Any?): Drawable? {
                val nativeSmall = target.call("getSmallIslandView") as? View
                val extras = data?.call("getExtras") as? Bundle
                val sbn = extras?.getParcelable("miui.sbn", StatusBarNotification::class.java)
                val pkg = extras?.getString("miui.pkg.name") ?: sbn?.packageName
                val appInfo = pkg?.let { runCatching { context.packageManager.getApplicationInfo(it, 0) }.getOrNull() }
                contentDescription = nativeSmall?.contentDescription
                    ?: appInfo?.loadLabel(context.packageManager)
                return nativeSmall?.let(::templateIcon)?.constantState?.newDrawable(resources)?.mutate()
                    ?: sbn?.notification?.getLargeIcon()?.let { runCatching { it.loadDrawable(context) }.getOrNull() }
                    ?: appInfo?.loadIcon(context.packageManager)
                    ?: sbn?.notification?.smallIcon?.let { runCatching { it.loadDrawable(context) }.getOrNull() }
            }

            fun dispatchFromWindow(event: MotionEvent): Boolean {
                if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                    ownsTouch = touchBounds?.contains(event.x.toInt(), event.y.toInt()) == true
                    touchSource = source.takeIf { ownsTouch }
                }
                if (!ownsTouch) return false
                val copy = MotionEvent.obtain(event)
                try {
                    copy.offsetLocation(-x, -y)
                    if (touchSource == null || touchSource !== source || visibility != VISIBLE) {
                        copy.action = MotionEvent.ACTION_CANCEL
                    }
                    dispatchTouchEvent(copy)
                } finally {
                    copy.recycle()
                }
                if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                    ownsTouch = false
                    touchSource = null
                }
                return true
            }

            private fun open() {
                runCatching {
                    val target = source ?: return
                    val owner = root.call("getEventCoordinator") ?: return
                    val state = target.call("getState") ?: return
                    val data = target.call("getCurrentIslandData") ?: return
                    if (touchBounds == null || candidate(root, owner) !== target ||
                        owner.call("getWindowAnimRunning") == true ||
                        canExpand.invoke(root, state.call("getExpanded") == true, data.call("getView"), data.call("getKey")) != true ||
                        canClick.invoke(target, state) != true
                    ) return
                    clicked.set(target)
                    try {
                        dispatch.invoke(owner, click, target)
                        if (root.call("getCurrentExpandedState") === target) userExpanded.invoke(owner, true)
                    } finally {
                        clicked.remove()
                    }
                }.onFailure(::reportFailure)
            }
        }

        private fun reportFailure(error: Throwable) {
            if (loggedFailure) return
            loggedFailure = true
            HookModuleLogger.log(module, Log.WARN, logTag, "Multiple small islands update failed", error)
        }

        private fun Any.call(name: String): Any? {
            val type = javaClass
            val method = synchronized(getters) {
                getters.getOrPut(type) { mutableMapOf() }.getOrPut(name) { type.getMethod(name) }
            }
            return method.invoke(this)
        }

        private fun Any.int(name: String): Int = (call(name) as Number).toInt()
        private fun Any.float(name: String): Float = (call(name) as Number).toFloat()
    }

    private companion object {
        const val ISLAND = "miui.systemui.dynamicisland"

        fun templateIcon(view: View): Drawable? {
            if (view is ImageView) return view.drawable
            if (view is ViewGroup) {
                for (index in 0 until view.childCount) {
                    templateIcon(view.getChildAt(index))?.let { return it }
                }
            }
            return null
        }
    }

    private data class IslandPlacement(val bounds: Rect, val clockTranslation: Int)
    private data class Reservation(val clockEdge: Int, val centerTimesTwo: Int?, val height: Int, val density: Float)
}

internal fun multiSmallIslandTrim(
    mainEdge: Int,
    clockEdgeAfterShift: Int,
    height: Int,
    clockGap: Int,
    islandGap: Int,
    leadingContentWidth: Int,
    mainWidth: Int,
    minimumMainWidth: Int,
    drawnCenterTimesTwo: Int?,
): Int {
    val required = clockEdgeAfterShift + clockGap + height + islandGap
    // The phone view remains centered as its width changes, so trimming 2 px frees 1 px.
    val trim = maxOf(required - mainEdge, drawnCenterTimesTwo?.let { 2 * required - it + mainWidth } ?: 0, 0)
    val limit = minOf(leadingContentWidth, mainWidth - minimumMainWidth).coerceAtLeast(0)
    return if (trim <= limit) trim else 0
}

internal fun multiSmallIslandClockTravel(
    mainEdge: Int,
    clockEdge: Int,
    height: Int,
    clockGap: Int,
    islandGap: Int,
    maximumTravel: Int,
): Int? {
    val travel = (clockEdge + clockGap + height + islandGap - mainEdge).coerceAtLeast(0)
    return travel.takeIf { it <= maximumTravel }
}
