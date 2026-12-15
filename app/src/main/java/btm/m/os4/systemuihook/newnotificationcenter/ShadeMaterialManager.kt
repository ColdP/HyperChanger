// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 btm_m
package btm.m.os4.systemuihook.newnotificationcenter

import android.content.res.Resources
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import btm.m.os4.systemuihook.hypermusiccover.Xp
import io.github.libxposed.api.XposedInterface
import java.lang.reflect.Method
import java.util.Locale
import java.util.WeakHashMap

/**
 * Redirects native glass to the wallpaper in this window without replacing its glass recipe.
 *
 * Preserves RESTORE_ORDER, panel containment-only rules, startup native request recording
 * (GLASS_REQUESTS / CONTAIN_REQUESTS), clock containment re-application, group-control field
 * probing, and media registration while avoiding full-window 120 Hz layout storms.
 */
object ShadeMaterialManager {
    private val SETTERS = arrayOf(
        "setMiBackgroundBlurMode",
        "setMiBackgroundBlurType",
        "setMiBackgroundBlurRadius",
        "setPassWindowBlurEnabled",
        "disableMiBackgroundContainBelow",
    )
    private val GETTERS = arrayOf(
        "getMiBackgroundBlurMode",
        "getMiBackgroundBlurType",
        "getMiBackgroundBlurRadius",
        "getPassWindowBlurEnabled",
        "getMiBackgroundContainBelow",
    )
    private val METHODS = arrayOfNulls<Method>(SETTERS.size)
    private val READERS = arrayOfNulls<Method>(SETTERS.size)

    // Enabling pass-window blur adds a visible texture entry in ViewRootImpl even if
    // the View's background mode is zero. Restore it BEFORE the local mode changes
    // back to zero so that mode's setter also retires the texture entry.
    private val RESTORE_ORDER = intArrayOf(3, 0, 1, 2, 4)

    private val SAVED = WeakHashMap<View, Array<Any?>>()
    private val CONTAIN_REQUESTS = WeakHashMap<View, Boolean>()
    private val MEDIA = WeakHashMap<View, Boolean>()
    private val GROUP_CONTROLS = WeakHashMap<View, Boolean>()
    private val GROUP_RESOURCE_IDS = WeakHashMap<Resources, HashMap<Int, Boolean>>()
    private val DIMENSION_CACHE = WeakHashMap<Resources, HashMap<String, Int>>()
    private val SCANNED_GROUP_OWNERS = WeakHashMap<View, Int>()
    private val GLASS_REQUESTS = WeakHashMap<View, IntArray>()
    private val SAVED_GLASS = WeakHashMap<View, IntArray>()

    private val GROUP_CONTROL_FIELDS = arrayOf(
        "mExpandButton", "mGroupExpandButton", "mCollapseButton", "mCollapsedButton",
        "mChildrenContainer", "mNotificationChildrenContainer", "mGroupHeader",
        "mMiuiGroupHeader", "mGroupHeaderWrapper", "expandButton", "collapseButton",
        "mInjector",
    )

    private var glassRadius: Method? = null
    private var glassSmallRadius = 0
    private var glassBigRadius = 0

    // Fast re-entrancy guard: avoids ThreadLocal hash lookup on every View.setMi* call in SystemUI.
    @Volatile private var writingThread: Thread? = null
    @Volatile private var active = false
    private var root: ViewGroup? = null
    private var clockRoot: View? = null
    private var clockRegistered = false
    private var observer: ViewTreeObserver? = null
    private var loggedFailure = false
    private var scanPending = false
    private var hasAppliedPanel = false
    private var hasAppliedRow = false
    private var lastScanUptime = 0L

    private val SCAN_TASK = Runnable {
        scanPending = false
        val currentRoot = root
        if (active && currentRoot != null) {
            lastScanUptime = SystemClock.uptimeMillis()
            scanWindowScoped(currentRoot)
        }
    }

    // Active ONLY while the immersive shade is open (removed in restore()).
    // Immediately scans on next frame until panel + rows are applied, then coalesces
    // rapid 120 Hz layout bursts to 120 ms while skipping Control Center / Bouncer / Scrim subtrees.
    private val LAYOUT = ViewTreeObserver.OnGlobalLayoutListener {
        val currentRoot = root
        if (!active || currentRoot == null || scanPending) return@OnGlobalLayoutListener
        scanPending = true
        val elapsed = SystemClock.uptimeMillis() - lastScanUptime
        if (!hasAppliedPanel || !hasAppliedRow || elapsed >= 120L) {
            currentRoot.post(SCAN_TASK)
        } else {
            currentRoot.postDelayed(SCAN_TASK, 120L - elapsed)
        }
    }

    private inline fun <T> withWriting(block: () -> T): T {
        val prev = writingThread
        writingThread = Thread.currentThread()
        return try {
            block()
        } finally {
            writingThread = prev
        }
    }

    @JvmStatic
    fun install() {
        try {
            val gr = View::class.java.getDeclaredMethod(
                "setMiGlassBlurRadius",
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
            ).apply { isAccessible = true }
            glassRadius = gr
            Xp.api().hook(gr)
                .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                .intercept { chain ->
                    if (writingThread === Thread.currentThread()) return@intercept chain.proceed()
                    val view = chain.thisObject as View
                    val info = ShadeReflect.material(view)
                    if (info.isPanel || !target(view, info)) {
                        return@intercept chain.proceed()
                    }
                    val r0 = chain.args[0] as Int
                    val r1 = chain.args[1] as Int
                    val requested = intArrayOf(r0, r1)
                    GLASS_REQUESTS[view] = requested
                    if (!active || view.rootView !== root) return@intercept chain.proceed()
                    SAVED_GLASS[view] = requested
                    chain.proceed(
                        arrayOf(
                            if (r0 > 0) r0 else glassSmallRadius,
                            if (r1 > 0) r1 else glassBigRadius,
                        ),
                    )
                }
        } catch (error: Throwable) {
            Xp.log("[ImmersiveShade] glass sampling radius unavailable: $error")
        }

        for (slot in SETTERS.indices) {
            try {
                val argument = if (slot >= 3) Boolean::class.javaPrimitiveType else Int::class.javaPrimitiveType
                val setter = View::class.java.getDeclaredMethod(SETTERS[slot], argument).apply {
                    isAccessible = true
                }
                METHODS[slot] = setter
                try {
                    READERS[slot] = View::class.java.getDeclaredMethod(GETTERS[slot]).apply {
                        isAccessible = true
                    }
                } catch (_: Throwable) {}

                Xp.api().hook(setter)
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept { chain ->
                        if (writingThread === Thread.currentThread()) return@intercept chain.proceed()
                        // Slots 0..3 only need interception while the immersive shade is active.
                        // Slot 4 (disableMiBackgroundContainBelow) MUST observe native requests from
                        // startup so restoration always knows the OEM's requested containment state.
                        if (slot != 4 && !active) return@intercept chain.proceed()
                        val view = chain.thisObject as View
                        val info = ShadeReflect.material(view)
                        if (info.isPanel && slot != 4) return@intercept chain.proceed()
                        val requested = chain.args[0]
                        if (slot == 4) {
                            if (!isContainmentSurface(view, info)) return@intercept chain.proceed()
                            CONTAIN_REQUESTS[view] = requested as Boolean
                            if (!active) return@intercept chain.proceed()
                        }
                        if ((!target(view, info) && !(slot == 4 && isClock(view))) ||
                            view.rootView !== root
                        ) {
                            return@intercept chain.proceed()
                        }
                        val saved = remember(view, info)
                        saved[slot] = requested
                        chain.proceed(arrayOf(wanted(slot, saved)))
                    }
            } catch (error: Throwable) {
                Xp.log("[ImmersiveShade] material API unavailable: ${SETTERS[slot]}: $error")
            }
        }

        try {
            val setViewBlur = View::class.java.getDeclaredMethod("setMiViewBlurMode", Int::class.javaPrimitiveType)
            Xp.api().hook(setViewBlur)
                .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                .intercept { chain ->
                    val result = chain.proceed()
                    if (!active || writingThread === Thread.currentThread()) return@intercept result
                    val view = chain.thisObject as View
                    if (!SAVED.containsKey(view) && view.rootView === root) {
                        val info = ShadeReflect.material(view)
                        if (target(view, info)) {
                            apply(view, info)
                        }
                    }
                    result
                }
        } catch (error: Throwable) {
            Xp.log("[ImmersiveShade] row material refresh hook unavailable: $error")
        }
    }

    @JvmStatic
    fun setActive(enabled: Boolean, window: ViewGroup?) {
        if (enabled == active && window === root) return
        restore()
        root = window
        active = enabled && window != null
        if (!active || window == null) return
        glassSmallRadius = dimension(window, "notification_glass_small_blur_max_radius", 36)
        glassBigRadius = dimension(window, "notification_glass_big_blur_max_radius", 500)
        observer = window.viewTreeObserver.also { it.addOnGlobalLayoutListener(LAYOUT) }
        lastScanUptime = SystemClock.uptimeMillis()
        scanWindowScoped(window)
    }

    /**
     * Fast O(N_rows) pre-draw guarantee called from NotificationStackScrollLayout.dispatchDraw:
     * ensures the panel containment boundary and every visible row's background/media/group
     * material is redirected to the local wallpaper BEFORE the row draws a single pixel.
     */
    fun ensureVisibleRowsApplied(stack: ViewGroup) {
        if (!active) return
        val currentRoot = root ?: return
        if (stack.rootView !== currentRoot) return
        if (!hasAppliedPanel) {
            applyPanelIfPresent(currentRoot)
        }
        val count = stack.childCount
        for (i in 0 until count) {
            val child = stack.getChildAt(i)
            if (child.visibility == View.GONE) continue
            ensureRowApplied(child)
        }
    }

    private fun ensureRowApplied(row: View) {
        val rowInfo = ShadeReflect.row(row)
        if (rowInfo.isMediaHeader) {
            registerMedia(row)
            return
        }
        if (!rowInfo.isExpandableRow) return
        val matInfo = ShadeReflect.material(row)
        if (matInfo.isGroupOwner) captureGroupControls(row, matInfo)
        try {
            val injector = rowInfo.getInjector?.invoke(row)
            val bg = injector?.let { ShadeReflect.injector(it).getBackgroundNormal?.invoke(it) as? View }
            if (bg != null && !SAVED.containsKey(bg) && bg.rootView === root) {
                apply(bg, ShadeReflect.material(bg))
            }
            val children = rowInfo.getAttachedChildren?.invoke(row) as? List<*>
            if (children != null) {
                for (j in children.indices) {
                    val child = children[j] as? View ?: continue
                    if (child.visibility != View.GONE) ensureRowApplied(child)
                }
            }
        } catch (_: Throwable) {}
    }

    private fun applyPanelIfPresent(window: ViewGroup) {
        for (i in 0 until window.childCount) {
            val child = window.getChildAt(i)
            val info = ShadeReflect.material(child)
            if (info.isPanel) {
                if (!SAVED.containsKey(child)) apply(child, info)
                hasAppliedPanel = true
                return
            }
        }
    }

    /** Event-driven refresh called when the notification stack's child list changes. */
    fun onStackChildrenChanged(stack: ViewGroup?) {
        if (!active || stack == null || stack.rootView !== root) return
        if (!hasAppliedPanel) root?.let { applyPanelIfPresent(it) }
        scan(stack)
    }

    /** Event-driven registration for a newly discovered dismiss view. */
    fun onDismissViewAvailable(view: View?) {
        if (!active || view == null || view.rootView !== root || SAVED.containsKey(view)) return
        val info = ShadeReflect.material(view)
        if (target(view, info) && view.isShown) {
            apply(view, info)
        }
    }

    @JvmStatic
    fun registerClock(view: View?) {
        if (view === clockRoot && clockRegistered) return
        clockRoot = view
        if (active && view != null) {
            scanClock(view)
            clockRegistered = true
        }
    }

    private fun dimension(view: View, name: String, fallback: Int): Int {
        return try {
            val resources = view.resources
            val cachedMap = DIMENSION_CACHE[resources]
            val cached = cachedMap?.get(name)
            if (cached != null) return cached
            val id = resources.getIdentifier(name, "dimen", "com.android.systemui")
            val value = if (id == 0) fallback else resources.getDimensionPixelSize(id)
            (cachedMap ?: HashMap<String, Int>().also { DIMENSION_CACHE[resources] = it })[name] = value
            value
        } catch (_: Throwable) {
            fallback
        }
    }

    private fun isClock(view: View): Boolean {
        val clock = clockRoot ?: return false
        var cursor: View? = view
        while (cursor != null) {
            if (cursor === clock) return true
            cursor = cursor.parent as? View
        }
        return false
    }

    private fun scanClock(view: View) {
        val containmentSetter = METHODS[4]
        if (containmentSetter != null && !SAVED.containsKey(view)) {
            val saved = arrayOfNulls<Any>(SETTERS.size)
            withWriting {
                try {
                    READERS[4]?.let { reader ->
                        saved[4] = !(reader.invoke(view) as Boolean)
                    }
                    if (saved[4] != null) {
                        SAVED[view] = saved
                    }
                    containmentSetter.invoke(view, false)
                } catch (_: Throwable) {}
            }
        }
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) scanClock(view.getChildAt(i))
        }
    }

    private fun isGroupCollapseView(view: View, info: ShadeReflect.MaterialClassInfo): Boolean {
        if (GROUP_CONTROLS.containsKey(view)) return true
        if (info.isGroupControl) return true
        var parent = view.parent
        while (parent is View) {
            if (ShadeReflect.material(parent).isGroupControl) return true
            parent = parent.parent
        }
        val id = view.id
        if (id > 0) {
            try {
                val resources = view.resources
                var ids = GROUP_RESOURCE_IDS[resources]
                val cached = ids?.get(id)
                if (cached != null) return cached
                val entry = resources.getResourceEntryName(id).lowercase(Locale.ROOT)
                val control = entry.contains("collapse_button") ||
                    entry.contains("group_collapse") ||
                    ((entry.contains("expand") || entry.contains("collapse")) &&
                        (entry.contains("notification") || entry.contains("group")))
                if (ids == null) {
                    ids = HashMap()
                    GROUP_RESOURCE_IDS[resources] = ids
                }
                ids[id] = control
                return control
            } catch (_: Throwable) {}
        }
        return false
    }

    private fun isContainmentSurface(view: View, info: ShadeReflect.MaterialClassInfo): Boolean =
        info.isPanel || info.isDismiss || isClock(view) || isGroupCollapseView(view, info)

    private fun target(view: View, info: ShadeReflect.MaterialClassInfo): Boolean =
        info.isPanel || info.isNotificationBg || info.isDismiss ||
            MEDIA.containsKey(view) || isGroupCollapseView(view, info)

    @JvmStatic
    fun registerMedia(header: View?) {
        if (header == null) return
        val holder = try {
            ShadeReflect.row(header).getMediaViewHolder?.invoke(header)
                ?: Xp.tryCallMethod(header, "getMediaViewHolder")
        } catch (_: Throwable) {
            null
        } ?: return
        val bg = try {
            ShadeReflect.mediaHolder(holder).mediaBg?.get(holder) as? View
        } catch (_: Throwable) {
            null
        } ?: return
        MEDIA[bg] = true
        if (active && bg.rootView === root && !SAVED.containsKey(bg)) {
            apply(bg, ShadeReflect.material(bg))
        }
    }

    private fun registerGroupControl(view: View?) {
        if (view == null) return
        GROUP_CONTROLS[view] = true
        if (active && view.rootView === root && !SAVED.containsKey(view)) {
            apply(view, ShadeReflect.material(view))
        }
    }

    private fun captureGroupFields(owner: Any?, depth: Int) {
        if (owner == null || depth < 0) return
        for (field in GROUP_CONTROL_FIELDS) {
            val candidate = Xp.tryGetObjectField(owner, field)
            if (candidate is View) {
                registerGroupControl(candidate)
            } else if (candidate != null && depth > 0) {
                captureGroupFields(candidate, depth - 1)
            }
        }
    }

    private fun captureGroupControls(owner: View, info: ShadeReflect.MaterialClassInfo) {
        if (!info.isGroupOwner) return
        val stamp = if (owner is ViewGroup) owner.childCount else 1
        if (SCANNED_GROUP_OWNERS[owner] == stamp) return
        SCANNED_GROUP_OWNERS[owner] = stamp
        captureGroupFields(owner, 2)
    }

    /**
     * Scoped scan starting from the shade root that skips unrelated SystemUI subtrees
     * (Control Center, Bouncer, Scrim) to minimize open-frame CPU work while covering
     * NotificationPanelView, NotificationStackScrollLayout, and sibling dismiss views.
     */
    private fun scanWindowScoped(window: ViewGroup) {
        for (i in 0 until window.childCount) {
            val child = window.getChildAt(i)
            val name = ShadeReflect.material(child).fullName
            if (name.contains("ControlCenter") || name.contains("Bouncer") || name.contains("Scrim")) {
                continue
            }
            scan(child)
        }
    }

    private fun scan(view: View) {
        if (view === clockRoot) {
            if (!clockRegistered) {
                scanClock(view)
                clockRegistered = true
            }
            return
        }
        val info = ShadeReflect.material(view)
        if (info.isGroupOwner) captureGroupControls(view, info)
        if (info.isMediaHeader) registerMedia(view)
        // Always apply NotificationPanelView immediately (even before frame 1 layout sets isShown=true)
        // so its wallpaper containment boundary is active from the very first drawn frame.
        if (target(view, info) && (info.isPanel || view.isShown) && !SAVED.containsKey(view)) {
            apply(view, info)
        }
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) scan(view.getChildAt(i))
        }
    }

    private fun remember(view: View, info: ShadeReflect.MaterialClassInfo): Array<Any?> {
        SAVED[view]?.let { return it }
        val saved = arrayOfNulls<Any>(SETTERS.size)
        val panel = info.isPanel
        for (slot in READERS.indices) {
            if (panel && slot != 4) continue
            try {
                READERS[slot]?.let { saved[slot] = it.invoke(view) }
            } catch (_: Throwable) {}
        }
        saved[4] = (saved[4] as? Boolean)?.let { !it }
        if (CONTAIN_REQUESTS.containsKey(view)) saved[4] = CONTAIN_REQUESTS[view]
        SAVED[view] = saved
        return saved
    }

    private fun wanted(slot: Int, saved: Array<Any?>): Any = when (slot) {
        0 -> 1
        1 -> 1
        2 -> {
            val radius = (saved[2] as? Number)?.toInt() ?: 0
            if (radius > 0) radius else 80
        }
        3 -> false
        4 -> false
        else -> throw IllegalArgumentException("Unknown material slot: $slot")
    }

    private fun apply(view: View, info: ShadeReflect.MaterialClassInfo) {
        val saved = remember(view, info)
        val panel = info.isPanel
        withWriting {
            try {
                for (slot in METHODS.indices) {
                    if (saved[slot] == null) continue
                    if (slot == 4 && (!(panel || info.isDismiss || isGroupCollapseView(view, info)) || saved[4] == null)) {
                        continue
                    }
                    METHODS[slot]?.invoke(view, wanted(slot, saved))
                }
                val gr = glassRadius
                if (!panel && gr != null) {
                    val requested = GLASS_REQUESTS[view] ?: intArrayOf(0, 0)
                    SAVED_GLASS[view] = requested
                    gr.invoke(
                        view,
                        if (requested[0] > 0) requested[0] else glassSmallRadius,
                        if (requested[1] > 0) requested[1] else glassBigRadius,
                    )
                }
                if (panel) hasAppliedPanel = true
                if (info.isNotificationBg) hasAppliedRow = true
            } catch (error: Throwable) {
                if (!loggedFailure) {
                    loggedFailure = true
                    Xp.log("[ImmersiveShade] local material failed: $error")
                }
            }
        }
    }

    private fun restore() {
        active = false
        scanPending = false
        hasAppliedPanel = false
        hasAppliedRow = false
        root?.removeCallbacks(SCAN_TASK)
        clockRoot = null
        clockRegistered = false
        observer?.let { if (it.isAlive) it.removeOnGlobalLayoutListener(LAYOUT) }
        observer = null
        SCANNED_GROUP_OWNERS.clear()
        withWriting {
            try {
                val gr = glassRadius
                if (gr != null) {
                    for ((view, requested) in ArrayList(SAVED_GLASS.entries)) {
                        if (view == null) continue
                        try {
                            gr.invoke(view, requested[0], requested[1])
                        } catch (_: Throwable) {}
                    }
                }
                for ((view, values) in ArrayList(SAVED.entries)) {
                    if (view == null) continue
                    for (slot in RESTORE_ORDER) {
                        val m = METHODS[slot] ?: continue
                        val v = values[slot] ?: continue
                        try {
                            m.invoke(view, v)
                        } catch (_: Throwable) {}
                    }
                }
            } finally {
                SAVED.clear()
                SAVED_GLASS.clear()
                GROUP_RESOURCE_IDS.clear()
            }
        }
    }
}
