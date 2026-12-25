// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 btm_m
package btm.m.os4.systemuihook.newnotificationcenter

import android.graphics.Canvas
import android.graphics.Path
import android.os.SystemClock
import android.util.SparseArray
import android.view.View
import android.view.ViewGroup
import btm.m.os4.systemuihook.hypermusiccover.Xp
import btm.m.os4.systemuihook.hypermusiccover.next.island.MiniPlayerRuntime
import java.lang.reflect.Field
import java.util.WeakHashMap
import kotlin.math.max
import kotlin.math.min

/**
 * 1:1 port of HyperOS 4's lockscreen notification stacking logic for Immersive Notification Center.
 *
 * Key optimizations over the legacy implementation:
 * - Zero-allocation AmbientState & NsslInjector field patching (replaces LayoutInputs ArrayLists).
 * - Zero-reflection view.x / view.y reads for PropertiesFrameLayout rows.
 * - Geometry-fingerprinted mask cache: skips Path.addRoundRect rebuilds on unchanged frames.
 */
internal object ShadeStackController {
    private val stackMasks = WeakHashMap<View, ArrayList<Path>>()
    private val pathPool = ArrayList<Path>(32)
    private val listPool = ArrayList<ArrayList<Path>>(16)
    private val rowPositionPool = ArrayList<RowPosition>(24)
    private val activeRows = ArrayList<RowPosition>(24)
    private val orderedMaskedRows = ArrayList<View>(16)
    private val deferredSeen = ArrayList<View>(16)
    private var drawingDeferred = false
    private var morphClipStack: View? = null
    private var morphClipBottom = Float.POSITIVE_INFINITY

    private var maskedStack: ViewGroup? = null
    private var lastMaskFingerprint = 0L
    private var lastMaskRowCount = -1

    private var restingCacheStack: View? = null
    private var restingCacheChildCount = -1
    private var restingCacheUptime = -1L
    private var restingCacheValue = 0f

    // Live lockscreen stacking metrics read from NotificationStackingInteractor.
    private var interactorVisibleCountField: Field? = null
    private var interactorHeight1Field: Field? = null
    private var interactorHeight2Field: Field? = null
    private var cachedStackingHeight1 = -1
    private var cachedStackingHeight2 = -1

    // Cached Folme panel transform fields (resolved lazily once).
    private var folmeAlphaField: Field? = null
    private var folmeScaleXField: Field? = null
    private var folmeScaleYField: Field? = null
    private var folmeTransXField: Field? = null
    private var folmeTransYField: Field? = null
    private var animatorSlideTransXField: Field? = null

    private class RowPosition {
        var view: View? = null
        var left = 0f
        var top = 0f
        var right = 0f
        var bottom = 0f
        var radius = 0f
        var z = 0f
        var layoutIndex = Int.MAX_VALUE

        fun set(
            view: View,
            left: Float,
            top: Float,
            right: Float,
            bottom: Float,
            radius: Float,
            z: Float,
            layoutIndex: Int,
        ) {
            this.view = view
            this.left = left
            this.top = top
            this.right = right
            this.bottom = bottom
            this.radius = radius
            this.z = z
            this.layoutIndex = layoutIndex
        }
    }

    private fun isFrontOf(a: RowPosition, b: RowPosition): Boolean {
        val zDiff = a.z - b.z
        if (zDiff > 0.01f) return true
        if (zDiff < -0.01f) return false
        if (a.layoutIndex != b.layoutIndex) return a.layoutIndex < b.layoutIndex
        return a.top < b.top
    }

    fun invalidateRestingCache() {
        restingCacheStack = null
        restingCacheChildCount = -1
        restingCacheUptime = -1L
    }

    fun isNotificationRow(view: View?): Boolean = view != null && ShadeReflect.row(view).isNotificationRow

    private fun isMorphingChild(view: View): Boolean =
        view.animationMatrix != null || view.transitionAlpha < 0.99f || MiniPlayerRuntime.isMorphTarget(view)

    /**
     * Computes the exact lockscreen resting notification block height:
     * - 1 visible notification: scrimTop + firstRowIntrinsicHeight
     * - 2 visible notifications: scrimTop + firstRowIntrinsicHeight + stackingHeight1
     * - 3+ visible notifications: scrimTop + firstRowIntrinsicHeight + stackingHeight1 + stackingHeight2
     */
    fun restingRowsExtent(stack: View?): Float {
        val group = stack as? ViewGroup ?: return 0f
        val childCount = group.childCount
        val now = SystemClock.uptimeMillis()
        if (restingCacheStack === group && restingCacheChildCount == childCount &&
            now - restingCacheUptime <= 16L
        ) {
            return restingCacheValue
        }

        val density = group.resources.displayMetrics.density
        var scrimTop = 0f
        val stackInfo = ShadeReflect.stack(group)
        val algorithm = try { stackInfo.mStackScrollAlgorithm?.get(group) } catch (_: Throwable) { null }
        if (algorithm != null) {
            val ambient = try { stackInfo.mAmbientState?.get(group) } catch (_: Throwable) { null }
            if (ambient != null) {
                try {
                    val m = ShadeReflect.algorithm(algorithm).getScrimTopPaddingOrZero
                    (m?.invoke(algorithm, ambient) as? Number)?.let { scrimTop = it.toFloat() }
                } catch (_: Throwable) {}
            }
        }

        var firstRow: View? = null
        var visibleCount = 0
        for (i in 0 until childCount) {
            val row = group.getChildAt(i)
            val rowInfo = ShadeReflect.row(row)
            if (row.visibility == View.GONE || rowInfo.isShelf || !rowInfo.isNotificationRow) continue
            if (firstRow == null) firstRow = row
            visibleCount++
        }

        var extent = scrimTop
        var h1 = if (cachedStackingHeight1 > 0) cachedStackingHeight1.toFloat() else 24f * density
        var h2 = if (cachedStackingHeight2 > 0) cachedStackingHeight2.toFloat() else 24f * density

        if (firstRow != null) {
            val rowInfo = ShadeReflect.row(firstRow)
            val intrinsic = ShadeReflect.invokeFloat(rowInfo.getIntrinsicHeight, firstRow, -1f)
            extent += if (intrinsic > 0f) intrinsic else max(firstRow.height.toFloat(), 96f * density)

            val injector = try { rowInfo.getInjector?.invoke(firstRow) } catch (_: Throwable) { null }
            val calc = if (injector != null) {
                try { ShadeReflect.injector(injector).stackingInfoCalculator?.get(injector) } catch (_: Throwable) { null }
            } else null
            if (calc != null) {
                val calcInfo = ShadeReflect.stackingCalc(calc)
                val liveH1 = ShadeReflect.readInt(calcInfo.stackingHeight1, calc)
                val liveH2 = ShadeReflect.readInt(calcInfo.stackingHeight2, calc)
                if (liveH1 > 0) {
                    cachedStackingHeight1 = liveH1
                    h1 = liveH1.toFloat()
                }
                if (liveH2 > 0) {
                    cachedStackingHeight2 = liveH2
                    h2 = liveH2.toFloat()
                }
            }
        }

        when {
            visibleCount >= 3 -> extent += h1 + h2
            visibleCount == 2 -> extent += h1
        }

        restingCacheStack = group
        restingCacheChildCount = childCount
        restingCacheUptime = now
        restingCacheValue = extent
        return extent
    }

    private fun releaseMasksToPool() {
        for (list in stackMasks.values) {
            for (i in list.indices) {
                val p = list[i]
                p.rewind()
                pathPool.add(p)
            }
            list.clear()
            listPool.add(list)
        }
        stackMasks.clear()
    }

    private fun acquirePath(): Path =
        if (pathPool.isNotEmpty()) pathPool.removeAt(pathPool.size - 1) else Path()

    private fun acquireList(): ArrayList<Path> =
        if (listPool.isNotEmpty()) listPool.removeAt(listPool.size - 1) else ArrayList(4)

    private fun acquireRowPos(): RowPosition =
        if (rowPositionPool.isNotEmpty()) rowPositionPool.removeAt(rowPositionPool.size - 1) else RowPosition()

    /**
     * Clips overlapping lower stacked cards against the rounded bounds of upper cards so
     * translucent glass cards never bleed through each other.
     *
     * Reuses cached mask paths across unchanged frames and uses direct view.x / view.y
     * on PropertiesFrameLayout rows.
     */
    fun clipStackedRows(stack: View?, active: Boolean) {
        if (!active || stack !is ViewGroup) {
            restoreStackedRows()
            return
        }
        val childCount = stack.childCount
        if (childCount <= 1) {
            if (stackMasks.isNotEmpty() || maskedStack !== stack) {
                releaseMasksToPool()
                orderedMaskedRows.clear()
                lastMaskFingerprint = 0L
                lastMaskRowCount = 0
                maskedStack = stack
            }
            return
        }

        activeRows.clear()
        val density = stack.resources.displayMetrics.density
        var fingerprint = 1125899906842597L

        val capsuleMorphing = ShadePresentation.isCapsuleActive() && MiniPlayerRuntime.isMorphActive()

        for (i in 0 until childCount) {
            val child = stack.getChildAt(i)
            val info = ShadeReflect.row(child)
            if (!child.isShown || child.width <= 0 || !info.isNotificationRow) continue
            // Never let any hidden, faded, animation-matrix-transformed, or capsule-morphing row
            // (media, focus, or ordinary notification) punch a ghost clipOutPath cutout into cards
            // beneath it. MiniCardMorph writes standard View.transitionAlpha and View.animationMatrix.
            if (child.alpha < 0.95f || child.transitionAlpha < 0.95f || child.animationMatrix != null) continue
            if (capsuleMorphing && (info.isMediaHeader || MiniPlayerRuntime.isMorphTarget(child))) continue
            try {
                val height = ShadeReflect.invokeInt(info.getActualHeight, child)
                val scaleX = ShadeReflect.invokeFloat(info.getSuperScaleX, child, 1f)
                val scaleY = ShadeReflect.invokeFloat(info.getSuperScaleY, child, 1f)
                val alpha = ShadeReflect.invokeFloat(info.getSuperAlpha, child, 1f)
                val transitionAlpha = ShadeReflect.invokeFloat(info.getSuperTransitionAlpha, child, 1f)
                if (height <= 0 || scaleX <= 0f || scaleY <= 0f || alpha < 0.95f || transitionAlpha < 0.95f) continue
                val bounds = child.clipBounds
                val clipBottom = ShadeReflect.invokeInt(info.getClipBottomAmount, child)
                val stackBottom = ShadeReflect.invokeInt(info.getExtClipBottomAmount, child)
                var bottom = height - max(clipBottom, stackBottom)
                if (bounds != null) bottom = min(bottom, bounds.bottom)
                val baseLeft = if (info.isPropertiesFrameLayout) child.x else {
                    child.left + ShadeReflect.invokeFloat(info.getSuperTranslationX, child)
                }
                val baseTop = if (info.isPropertiesFrameLayout) child.y else {
                    child.top + ShadeReflect.invokeFloat(info.getSuperTranslationY, child)
                }
                val left = baseLeft + child.pivotX * (1f - scaleX)
                val top = baseTop + child.pivotY * (1f - scaleY)
                var clipTop = ShadeReflect.invokeInt(info.getClipTopAmount, child)
                if (bounds != null) clipTop = max(clipTop, bounds.top)
                val rawRadius = ShadeReflect.invokeFloat(info.getBgRadius, child)
                val radius = (if (rawRadius > 0f) rawRadius else 24f * density) * min(scaleX, scaleY)
                val topEdge = top + clipTop * scaleY
                val rightEdge = left + child.width * scaleX
                val bottomEdge = top + max(0, bottom) * scaleY
                val z = child.z
                val injector = try { info.getInjector?.invoke(child) } catch (_: Throwable) { null }
                val layoutIndex = injector?.let {
                    ShadeReflect.readInt(ShadeReflect.injector(it).layoutIndex, it, Int.MAX_VALUE)
                } ?: Int.MAX_VALUE
                val pos = acquireRowPos()
                pos.set(child, left, topEdge, rightEdge, bottomEdge, radius, z, layoutIndex)
                activeRows.add(pos)

                fingerprint = fingerprint * 31L + System.identityHashCode(child)
                fingerprint = fingerprint * 31L + java.lang.Float.floatToRawIntBits(left)
                fingerprint = fingerprint * 31L + java.lang.Float.floatToRawIntBits(topEdge)
                fingerprint = fingerprint * 31L + java.lang.Float.floatToRawIntBits(rightEdge)
                fingerprint = fingerprint * 31L + java.lang.Float.floatToRawIntBits(bottomEdge)
                fingerprint = fingerprint * 31L + java.lang.Float.floatToRawIntBits(radius)
                fingerprint = fingerprint * 31L + java.lang.Float.floatToRawIntBits(z)
                fingerprint = fingerprint * 31L + layoutIndex
            } catch (_: Throwable) {}
        }

        val count = activeRows.size
        if (maskedStack === stack && count == lastMaskRowCount && fingerprint == lastMaskFingerprint) {
            for (i in activeRows.indices) {
                val pos = activeRows[i]
                pos.view = null
                rowPositionPool.add(pos)
            }
            activeRows.clear()
            return
        }

        maskedStack = stack
        lastMaskRowCount = count
        lastMaskFingerprint = fingerprint
        releaseMasksToPool()
        orderedMaskedRows.clear()

        if (count > 1) {
            for (i in 1 until count) {
                val key = activeRows[i]
                var j = i - 1
                while (j >= 0 && isFrontOf(key, activeRows[j])) {
                    activeRows[j + 1] = activeRows[j]
                    j--
                }
                activeRows[j + 1] = key
            }
            for (i in 1 until count) {
                val lower = activeRows[i]
                val lowerView = lower.view ?: continue
                for (j in 0 until i) {
                    val upper = activeRows[j]
                    if (upper.bottom <= lower.top || upper.left >= lower.right || upper.right <= lower.left) {
                        continue
                    }
                    val shape = acquirePath()
                    shape.addRoundRect(
                        upper.left,
                        upper.top,
                        upper.right,
                        upper.bottom,
                        upper.radius,
                        upper.radius,
                        Path.Direction.CW,
                    )
                    val existing = stackMasks[lowerView]
                    val masks = if (existing != null) existing else {
                        orderedMaskedRows.add(lowerView)
                        acquireList().also { stackMasks[lowerView] = it }
                    }
                    masks.add(shape)
                }
            }
        }
        for (i in activeRows.indices) {
            val pos = activeRows[i]
            pos.view = null
            rowPositionPool.add(pos)
        }
        activeRows.clear()
    }

    fun restoreStackedRows() {
        maskedStack = null
        lastMaskFingerprint = 0L
        lastMaskRowCount = -1
        orderedMaskedRows.clear()
        deferredSeen.clear()
        releaseMasksToPool()
    }

    fun restoreExpandedRows(@Suppress("UNUSED_PARAMETER") stack: View?) {
        // Native lockscreen stacking manages row heights/expansion directly; nothing to undo.
    }

    private fun handlesPanel(owner: Any?): Boolean {
        if (owner == null || !ImmersiveShadeController.isNotificationPanelIntercepting() ||
            !ShadeNotificationEntryState.ownsPanelMotion()
        ) {
            return false
        }
        return try {
            val ambient = ShadeReflect.injector(owner).ambientState?.get(owner) ?: return false
            !ShadeReflect.invokeBool(ShadeReflect.ambient(ambient).isOnKeyguard, ambient)
        } catch (_: Throwable) {
            false
        }
    }

    private fun neutralizePanelTransform(row: Any?) {
        val view = row as? View ?: return
        try {
            val info = ShadeReflect.row(view)
            val injector = info.getInjector?.invoke(view) ?: return
            if (!handlesPanel(injector)) return
            val injInfo = ShadeReflect.injector(injector)
            val ambient = injInfo.ambientState?.get(injector) ?: return
            if (!ShadePresentation.isActive() && !ShadeReflect.readBool(ShadeReflect.ambient(ambient).panelVisible, ambient)) {
                return
            }
            val state = info.getViewState?.invoke(view) ?: return
            val stateInjector = ShadeReflect.viewState(state).mInjector?.get(state) ?: return
            val map = ShadeReflect.stateInjector(stateInjector).folmeStateMap?.get(stateInjector) as? SparseArray<*>
                ?: return
            val panel = map.get(11018) ?: return
            if (folmeAlphaField == null) {
                val cls = panel.javaClass
                folmeAlphaField = ShadeReflect.findField(cls, "alpha")
                folmeScaleXField = ShadeReflect.findField(cls, "scaleX")
                folmeScaleYField = ShadeReflect.findField(cls, "scaleY")
                folmeTransXField = ShadeReflect.findField(cls, "translationX")
                folmeTransYField = ShadeReflect.findField(cls, "translationY")
            }
            ShadeReflect.writeFloat(folmeAlphaField, panel, 1f)
            ShadeReflect.writeFloat(folmeScaleXField, panel, 1f)
            ShadeReflect.writeFloat(folmeScaleYField, panel, 1f)
            ShadeReflect.writeFloat(folmeTransYField, panel, 0f)
            val animator = injInfo.animator?.get(injector)
            val slideX = if (animator == null) 0f else {
                val f = animatorSlideTransXField ?: ShadeReflect.findField(animator.javaClass, "slideTransX")
                    .also { animatorSlideTransXField = it }
                ShadeReflect.readFloat(f, animator)
            }
            ShadeReflect.writeFloat(folmeTransXField, panel, slideX)
        } catch (_: Throwable) {}
    }

    fun install(loader: ClassLoader) {
        installAnimationHooks(loader)
        installLockscreenStackingParityHooks(loader)
        installStackLayoutAndDrawHooks(loader)
    }

    private fun installLockscreenStackingParityHooks(loader: ClassLoader) {
        try {
            val interactor = Xp.findClass(
                "com.miui.systemui.notification.domain.interactor.NotificationStackingInteractor",
                loader,
            )
            interactorVisibleCountField = ShadeReflect.findField(interactor, "visibleNotifCount")
            interactorHeight1Field = ShadeReflect.findField(interactor, "stackingHeight1")
            interactorHeight2Field = ShadeReflect.findField(interactor, "stackingHeight2")
            Xp.hookAll(interactor, "getKeyguardTwoNotifFirstLineOffset") { chain ->
                if (ShadePresentation.isActive() && chain.args.firstOrNull() == false) {
                    val self = chain.thisObject
                    val h1 = ShadeReflect.readInt(interactorHeight1Field, self)
                    val h2 = ShadeReflect.readInt(interactorHeight2Field, self)
                    if (h1 > 0) cachedStackingHeight1 = h1
                    if (h2 > 0) cachedStackingHeight2 = h2
                    if (ShadeReflect.readInt(interactorVisibleCountField, self) == 2) {
                        return@hookAll h2.toFloat()
                    }
                }
                chain.proceed()
            }
            deoptimize(interactor, "getKeyguardTwoNotifFirstLineOffset", "handleNormalNotification", "calculateStackingInfo")
            Xp.log("[ImmersiveShade] lockscreen notification stacking parity installed")
        } catch (error: Throwable) {
            Xp.log("[ImmersiveShade] lockscreen stacking parity hook unavailable: $error")
        }
    }

    private fun installAnimationHooks(loader: ClassLoader) {
        try {
            val state = Xp.findClass("com.android.systemui.statusbar.notification.stack.ViewState", loader)
            val ids = Xp.findClass("com.android.systemui.R\$id", loader)
            val tag = ids.getField("translation_y_animator_tag").getInt(null)
            val springTag = try {
                ids.getField("miui_spring_y_offset_animator_tag").getInt(null)
            } catch (_: Throwable) {
                0
            }
            state.getDeclaredMethod("abortAnimation", Int::class.javaPrimitiveType, View::class.java)
            for (method in arrayOf("animateTo", "applyToView")) {
                Xp.hookAll(state, method) { chain ->
                    val arg0 = chain.args.firstOrNull()
                    if (arg0 is View) ShadeNotificationEntryState.settle(arg0, chain.thisObject)
                    chain.proceed()
                }
            }
            Xp.hookAll(state, "startYTranslationAnimation") { chain ->
                val arg0 = chain.args.firstOrNull()
                if (arg0 is View && ShadeNotificationEntryState.settle(arg0, chain.thisObject)) {
                    return@hookAll null
                }
                chain.proceed()
            }
            deoptimize(state, "animateTo", "applyToView")
            deoptimize(
                Xp.findClass("com.android.systemui.statusbar.notification.stack.ExpandableViewState", loader),
                "animateTo",
                "applyToView",
            )
            ShadeNotificationEntryState.configure(tag, springTag)
        } catch (error: Throwable) {
            Xp.log("[ImmersiveShade] notification entry position hook unavailable: $error")
        }

        try {
            val controller = Xp.findClass("com.android.systemui.shade.MiuiNotificationPanelAnimControllerImpl", loader)
            Xp.hookAll(controller, "startPanelExpandAnimation\$default") { chain ->
                if (chain.args.size == 5 && handlesPanel(chain.args[0])) {
                    val args = chain.args.toTypedArray()
                    args[3] = false
                    return@hookAll chain.proceed(args)
                }
                chain.proceed()
            }
            Xp.hookAll(controller, "startPanelVisibleAnimation") { chain ->
                if (chain.args.size == 3 && handlesPanel(chain.thisObject)) {
                    val args = chain.args.toTypedArray()
                    args[1] = false
                    return@hookAll chain.proceed(args)
                }
                chain.proceed()
            }
            deoptimize(controller, "startPanelExpandAnimation\$default", "startPanelVisibleAnimation")
        } catch (error: Throwable) {
            Xp.log("[ImmersiveShade] panel animation controller unavailable: $error")
        }

        try {
            val animator = Xp.findClass("com.android.systemui.shade.MiuiPanelAnimValueObjectImpl", loader)
            val animViewField = ShadeReflect.findField(animator, "view")
            Xp.hookAll(animator, "changeExpand") { chain ->
                if (chain.args.size == 9 && handlesPanel(chain.thisObject)) {
                    val args = chain.args.toTypedArray()
                    args[0] = false
                    return@hookAll chain.proceed(args)
                }
                chain.proceed()
            }
            Xp.hookAll(animator, "changeVisible") { chain ->
                if (chain.args.size == 7 && handlesPanel(chain.thisObject)) {
                    val args = chain.args.toTypedArray()
                    args[3] = false
                    return@hookAll chain.proceed(args)
                }
                chain.proceed()
            }
            Xp.hookAll(animator, "scheduleUpdate") { chain ->
                val result = chain.proceed()
                if (handlesPanel(chain.thisObject)) {
                    neutralizePanelTransform(animViewField?.get(chain.thisObject))
                }
                result
            }
        } catch (error: Throwable) {
            Xp.log("[ImmersiveShade] notification panel animator unavailable: $error")
        }

        try {
            val row = Xp.findClass("com.miui.systemui.notification.row.ExpandableViewBase", loader)
            Xp.hookAll(row, "onPropertiesUpdate") { chain ->
                val view = chain.thisObject as? View
                if (view == null || !ShadePresentation.isActive()) {
                    return@hookAll chain.proceed()
                }
                neutralizePanelTransform(view)
                ShadeNotificationEntryState.settle(view, null)

                // Zero-allocation mStackY override for resting lockscreen stacking calculation.
                var patchedAmbient: Any? = null
                var ambientStackYField: Field? = null
                var savedStackY = 0f
                if (ShadePresentation.ownsRow(view)) {
                    try {
                        val injector = ShadeReflect.row(view).getInjector?.invoke(view)
                        val ambient = injector?.let { ShadeReflect.injector(it).ambientState?.get(it) }
                        if (ambient != null) {
                            val f = ShadeReflect.ambient(ambient).mStackY
                            if (f != null) {
                                var parent: View = view
                                while (parent.parent is View && !ShadePresentation.ownsStack(parent)) {
                                    parent = parent.parent as View
                                }
                                val topPadding = ShadeReflect.invokeFloat(ShadeReflect.stack(parent).getTopPadding, parent)
                                savedStackY = ShadeReflect.readFloat(f, ambient)
                                if (savedStackY != topPadding) {
                                    ShadeReflect.writeFloat(f, ambient, topPadding)
                                    patchedAmbient = ambient
                                    ambientStackYField = f
                                }
                            }
                        }
                    } catch (_: Throwable) {}
                }

                try {
                    val result = chain.proceed()
                    ShadeNotificationEntryState.settle(view, null)
                    ShadeNotificationExitState.applyRow(view)
                    result
                } finally {
                    if (patchedAmbient != null && ambientStackYField != null) {
                        ShadeReflect.writeFloat(ambientStackYField, patchedAmbient, savedStackY)
                    }
                }
            }
            deoptimize(row, "onPropertiesUpdate", "dispatchPropertiesUpdate")
            deoptimize(
                Xp.findClass("com.miui.systemui.widget.PropertiesFrameLayout", loader),
                "dispatchPropertiesUpdate",
            )
            Xp.log("[ImmersiveShade] notifications follow hosted sheet with lockscreen stacking")
        } catch (error: Throwable) {
            Xp.log("[ImmersiveShade] notification property hook unavailable: $error")
        }
    }

    private fun installStackLayoutAndDrawHooks(loader: ClassLoader) {
        try {
            val stack = Xp.findClass(
                "com.android.systemui.statusbar.notification.stack.NotificationStackScrollLayout",
                loader,
            )
            Xp.hookAll(stack, "onMeasure") { chain ->
                if (!ShadePresentation.isActive()) return@hookAll chain.proceed()
                val view = chain.thisObject as View
                val width = ShadePresentation.landscapeStackWidth(view)
                if (width <= 0 || chain.args.size != 2) return@hookAll chain.proceed()
                val args = chain.args.toTypedArray()
                args[0] = View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY)
                chain.proceed(args)
            }
            Xp.hookAll(stack, "getScrollRange") { chain ->
                val view = chain.thisObject as? View
                if (view == null || !ShadePresentation.isActive() || !ShadePresentation.ownsStack(view)) {
                    return@hookAll chain.proceed()
                }
                val stackInfo = ShadeReflect.stack(view)
                val controller = try { stackInfo.mController?.get(view) } catch (_: Throwable) { null }
                val injector = if (controller != null) {
                    try { ShadeReflect.stackController(controller).mNsslControllerInjector?.get(controller) } catch (_: Throwable) { null }
                } else null
                val injInfo = if (injector != null) ShadeReflect.nsslInjector(injector) else null
                val oldStackingBottom = if (injector != null && injInfo != null) {
                    ShadeReflect.readFloat(injInfo.stackingBottom, injector)
                } else 0f
                val result = try {
                    if (injector != null && injInfo != null) {
                        ShadeReflect.writeFloat(injInfo.stackingBottom, injector, ShadePresentation.viewportBottom(view))
                    }
                    chain.proceed()
                } finally {
                    if (injector != null && injInfo != null) {
                        ShadeReflect.writeFloat(injInfo.stackingBottom, injector, oldStackingBottom)
                    }
                }
                val num = result as? Number ?: return@hookAll result
                num.toInt() + ShadePresentation.extraScrollRange(view)
            }
            Xp.hookAll(stack, "setAlpha") { chain ->
                if (!ShadePresentation.isActive()) return@hookAll chain.proceed()
                val arg0 = chain.args.firstOrNull() as? Number ?: return@hookAll chain.proceed()
                val view = chain.thisObject as View
                val wanted = ShadePresentation.panelStackAlpha(view, arg0.toFloat())
                if (wanted == arg0.toFloat()) return@hookAll chain.proceed()
                val args = chain.args.toTypedArray()
                args[0] = wanted
                chain.proceed(args)
            }
            Xp.hookAll(stack, "updateVisibility\$5") { chain ->
                if (!ShadePresentation.isActive()) return@hookAll chain.proceed()
                val view = chain.thisObject as View
                if (ShadePresentation.ownsStack(view)) {
                    if (view.visibility != View.VISIBLE) view.visibility = View.VISIBLE
                    return@hookAll null
                }
                chain.proceed()
            }
            deoptimize(stack, "setAlpha", "updateVisibility\$5")

            Xp.hookAll(stack, "dispatchDraw") { chain ->
                if (!ShadePresentation.isActive()) return@hookAll chain.proceed()
                val view = chain.thisObject as View
                if (ShadeNotificationEntryState.deferDraw(view)) {
                    ShadeReflect.stack(view).requestChildrenUpdate?.invoke(view)
                    view.invalidate()
                    return@hookAll null
                }
                ShadeNotificationExitState.apply(view)
                val canvas = chain.args.firstOrNull() as? Canvas
                if (!ShadePresentation.ownsStack(view) || canvas == null) {
                    return@hookAll chain.proceed()
                }
                ShadeNotificationEntryState.settleForDraw(view)
                ShadeNotificationExitState.rememberFrame(view)
                clipStackedRows(view, true)
                val save = canvas.save()
                val stackInfo = ShadeReflect.stack(view)
                val blurField = stackInfo.mBlurEffect
                val prevBlur = try { blurField?.get(view) } catch (_: Throwable) { null }
                val capsuleMorphing = ShadePresentation.isCapsuleActive() && MiniPlayerRuntime.isMorphActive()
                val drawBottom = ShadePresentation.viewportBottomForDraw(view)
                deferredSeen.clear()
                try {
                    if (prevBlur != null) blurField?.set(view, null)
                    if (capsuleMorphing) {
                        // During a capsule morph, avoid slicing the flying notification/media row
                        // at viewportBottomForDraw; non-morphing children are clipped individually
                        // in drawChild so the list stays bounded above the capsule.
                        morphClipStack = view
                        morphClipBottom = drawBottom
                    } else {
                        morphClipStack = null
                        canvas.clipRect(0f, 0f, view.width.toFloat(), drawBottom)
                    }
                    val drawChildMethod = stackInfo.drawChild
                    if (drawChildMethod != null && orderedMaskedRows.isNotEmpty()) {
                        val drawTime = view.drawingTime
                        drawingDeferred = true
                        try {
                            canvas.disableZ()
                            for (i in orderedMaskedRows.size - 1 downTo 0) {
                                val child = orderedMaskedRows[i]
                                if (child.parent !== view || !child.isShown) continue
                                val masks = stackMasks[child]
                                deferredSeen.add(child)
                                val childSave = canvas.save()
                                try {
                                    if (morphClipStack === view && !isMorphingChild(child)) {
                                        canvas.clipRect(0f, 0f, view.width.toFloat(), morphClipBottom)
                                    }
                                    if (masks != null) {
                                        for (m in masks.indices) canvas.clipOutPath(masks[m])
                                    }
                                    drawChildMethod.invoke(view, canvas, child, drawTime)
                                } finally {
                                    canvas.restoreToCount(childSave)
                                }
                            }
                        } finally {
                            drawingDeferred = false
                        }
                    }
                    chain.proceed()
                } finally {
                    morphClipStack = null
                    deferredSeen.clear()
                    if (prevBlur != null) try { blurField?.set(view, prevBlur) } catch (_: Throwable) {}
                    canvas.restoreToCount(save)
                    ShadeNotificationEntryState.frameDrawn(view)
                }
            }
            Xp.hookAll(stack, "drawChild") { chain ->
                val arg1 = chain.args.getOrNull(1) as? View
                if (arg1 != null && ShadeNotificationExitState.isHolding()) {
                    ShadeNotificationExitState.applyRow(arg1)
                }
                if (drawingDeferred || arg1 == null) {
                    return@hookAll chain.proceed()
                }
                val ownerStack = chain.thisObject as? View
                if (ownerStack === maskedStack && deferredSeen.contains(arg1)) {
                    return@hookAll false
                }
                val needsBottomClip = ownerStack != null && ownerStack === morphClipStack && !isMorphingChild(arg1)
                val masks = if (ownerStack === maskedStack) stackMasks[arg1] else null
                if (masks != null && masks.isNotEmpty()) {
                    val canvas = chain.args.getOrNull(0) as? Canvas ?: return@hookAll chain.proceed()
                    val save = canvas.save()
                    try {
                        if (needsBottomClip) {
                            canvas.clipRect(0f, 0f, ownerStack!!.width.toFloat(), morphClipBottom)
                        }
                        for (i in masks.indices) canvas.clipOutPath(masks[i])
                        return@hookAll chain.proceed()
                    } finally {
                        canvas.restoreToCount(save)
                    }
                }
                if (needsBottomClip) {
                    val canvas = chain.args.getOrNull(0) as? Canvas ?: return@hookAll chain.proceed()
                    val save = canvas.save()
                    try {
                        canvas.clipRect(0f, 0f, ownerStack!!.width.toFloat(), morphClipBottom)
                        return@hookAll chain.proceed()
                    } finally {
                        canvas.restoreToCount(save)
                    }
                }
                chain.proceed()
            }
        } catch (error: Throwable) {
            Xp.log("[ImmersiveShade] notification stack hooks unavailable: $error")
        }

        try {
            val algorithm = Xp.findClass(
                "com.android.systemui.statusbar.notification.stack.StackScrollAlgorithm",
                loader,
            )
            val stack = Xp.findClass(
                "com.android.systemui.statusbar.notification.stack.NotificationStackScrollLayout",
                loader,
            )
            val hostViewField = ShadeReflect.findField(algorithm, "mHostView")
            try {
                deoptimize(stack.getDeclaredField("mChildrenUpdater").type, "onPreDraw")
            } catch (error: Throwable) {
                Xp.log("[ImmersiveShade] stack pre-draw deoptimization unavailable: $error")
            }

            Xp.hookAll(algorithm, "resetViewStates") { chain ->
                if (!ShadePresentation.isActive()) return@hookAll chain.proceed()
                val ambient = chain.args.firstOrNull() ?: return@hookAll chain.proceed()
                val host = hostViewField?.get(chain.thisObject) as? View ?: return@hookAll chain.proceed()
                if (!ShadePresentation.ownsStack(host)) return@hookAll chain.proceed()

                invalidateRestingCache()
                ShadeNotificationExitState.markDirty()
                val view = host as ViewGroup
                ShadeNotificationEntryState.prepareTargets(view)

                val stackInfo = ShadeReflect.stack(view)
                val ambInfo = ShadeReflect.ambient(ambient)
                val nativeTop = ShadeReflect.invokeFloat(stackInfo.getTopPadding, view)
                val top = nativeTop + ShadePresentation.stackOffset(view, nativeTop)
                val bottom = ShadePresentation.viewportBottom(view)
                val controller = try { stackInfo.mController?.get(view) } catch (_: Throwable) { null }
                val injector = if (controller != null) {
                    try { ShadeReflect.stackController(controller).mNsslControllerInjector?.get(controller) } catch (_: Throwable) { null }
                } else null
                val injInfo = if (injector != null) ShadeReflect.nsslInjector(injector) else null
                val scrollY = max(0, ShadeReflect.readInt(ambInfo.mScrollY, ambient))

                // Save original primitive field values on the stack (zero heap allocations).
                val oldPanelAppeared = ShadeReflect.readBool(ambInfo.panelAppeared, ambient)
                val oldPanelVisible = ShadeReflect.readBool(ambInfo.panelVisible, ambient)
                val oldShadeExpanded = ShadeReflect.readBool(ambInfo.mShadeExpanded, ambient)
                val oldExpFraction = ShadeReflect.readFloat(ambInfo.mExpansionFraction, ambient)
                val oldExpChanging = ShadeReflect.readBool(ambInfo.mExpansionChanging, ambient)
                val oldLayoutHeight = ShadeReflect.readInt(ambInfo.mLayoutHeight, ambient)
                val oldStackHeight = ShadeReflect.readFloat(ambInfo.mStackHeight, ambient)
                val oldStackEndHeight = ShadeReflect.readFloat(ambInfo.mStackEndHeight, ambient)
                val oldStackY = ShadeReflect.readFloat(ambInfo.mStackY, ambient)
                val oldScrollY = ShadeReflect.readInt(ambInfo.mScrollY, ambient)
                val oldStackingBottom = if (injector != null && injInfo != null) {
                    ShadeReflect.readFloat(injInfo.stackingBottom, injector)
                } else 0f

                val clampedStackH = max(0f, bottom - top)
                try {
                    if (injector != null && injInfo != null) {
                        ShadeReflect.writeFloat(injInfo.stackingBottom, injector, bottom)
                    }
                    ShadeReflect.writeBool(ambInfo.panelAppeared, ambient, true)
                    ShadeReflect.writeBool(ambInfo.panelVisible, ambient, true)
                    ShadeReflect.writeBool(ambInfo.mShadeExpanded, ambient, true)
                    ShadeReflect.writeFloat(ambInfo.mExpansionFraction, ambient, 1f)
                    ShadeReflect.writeBool(ambInfo.mExpansionChanging, ambient, false)
                    ShadeReflect.writeInt(ambInfo.mLayoutHeight, ambient, view.height)
                    ShadeReflect.writeFloat(ambInfo.mStackHeight, ambient, clampedStackH)
                    ShadeReflect.writeFloat(ambInfo.mStackEndHeight, ambient, clampedStackH)
                    ShadeReflect.writeFloat(ambInfo.mStackY, ambient, top)
                    ShadeReflect.writeInt(ambInfo.mScrollY, ambient, scrollY)

                    val result = chain.proceed()
                    ShadeNotificationEntryState.targetsReady(view)
                    result
                } finally {
                    ShadeReflect.writeBool(ambInfo.panelAppeared, ambient, oldPanelAppeared)
                    ShadeReflect.writeBool(ambInfo.panelVisible, ambient, oldPanelVisible)
                    ShadeReflect.writeBool(ambInfo.mShadeExpanded, ambient, oldShadeExpanded)
                    ShadeReflect.writeFloat(ambInfo.mExpansionFraction, ambient, oldExpFraction)
                    ShadeReflect.writeBool(ambInfo.mExpansionChanging, ambient, oldExpChanging)
                    ShadeReflect.writeInt(ambInfo.mLayoutHeight, ambient, oldLayoutHeight)
                    ShadeReflect.writeFloat(ambInfo.mStackHeight, ambient, oldStackHeight)
                    ShadeReflect.writeFloat(ambInfo.mStackEndHeight, ambient, oldStackEndHeight)
                    ShadeReflect.writeFloat(ambInfo.mStackY, ambient, oldStackY)
                    ShadeReflect.writeInt(ambInfo.mScrollY, ambient, oldScrollY)
                    if (injector != null && injInfo != null) {
                        ShadeReflect.writeFloat(injInfo.stackingBottom, injector, oldStackingBottom)
                    }
                }
            }
            deoptimize(algorithm, "resetViewStates")
        } catch (error: Throwable) {
            Xp.log("[ImmersiveShade] notification stack position unavailable: $error")
        }
    }

    fun deoptimize(type: Class<*>, vararg names: String) {
        for (method in type.declaredMethods) {
            for (name in names) {
                if (method.name == name) {
                    try {
                        Xp.api().deoptimize(method)
                    } catch (error: Throwable) {
                        Xp.log("[ImmersiveShade] cannot deoptimize $name: $error")
                    }
                    break
                }
            }
        }
    }
}
