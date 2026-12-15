// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 btm_m
package btm.m.os4.systemuihook.newnotificationcenter

import android.graphics.Rect
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import java.util.WeakHashMap

/** Settles row coordinates during entry; the parent supplies the gesture motion. */
internal object ShadeNotificationEntryState {
    private var yAnimatorTag = 0
    private var springAnimatorTag = 0
    private var restingFrameDrawn = false
    private var entering = false
    private var fullyOpen = false
    private var deferredOnce = false
    private var preparedStack: View? = null

    fun configure(tag: Int, springTag: Int) {
        yAnimatorTag = tag
        springAnimatorTag = springTag
    }

    fun ownsPanelMotion(): Boolean = !restingFrameDrawn

    fun updateProgress(previous: Float, current: Float) {
        if (current < 1f) restingFrameDrawn = false
        when {
            current <= 0f || current < previous -> clear()
            previous <= 0f -> {
                entering = true
                fullyOpen = current >= 1f
                preparedStack = null
                deferredOnce = false
            }
            entering -> fullyOpen = current >= 1f
        }
    }

    fun clear() {
        restingFrameDrawn = false
        entering = false
        fullyOpen = false
        preparedStack = null
        deferredOnce = false
    }

    private fun ownsEntry(stack: View?): Boolean =
        yAnimatorTag != 0 && entering && !ShadeNotificationExitState.isHolding() &&
            ShadePresentation.ownsStack(stack)

    fun targetsReady(stack: View?) {
        if (ownsEntry(stack)) preparedStack = stack
    }

    fun deferDraw(stack: View?): Boolean {
        if (!ownsEntry(stack) || preparedStack === stack || deferredOnce) return false
        deferredOnce = true
        return true
    }

    fun frameDrawn(stack: View?) {
        if (ownsEntry(stack) && preparedStack === stack && fullyOpen) {
            clear()
            restingFrameDrawn = true
        }
    }

    fun settle(row: View, stateArg: Any?): Boolean {
        val ps = preparedStack
        if (ps == null || !ownsEntry(ps) || !ShadePresentation.ownsRow(row) ||
            !ShadeReflect.row(row).isNotificationRow || row.visibility == View.GONE
        ) {
            return false
        }
        return try {
            val rowInfo = ShadeReflect.row(row)
            val state = stateArg ?: rowInfo.getViewState?.invoke(row) ?: return false
            val stateInfo = ShadeReflect.viewState(state)
            if (!eligible(row, rowInfo, state, stateInfo)) return false
            val target = ShadeReflect.readFloat(stateInfo.mYTranslation, state, Float.NaN)
            if (!target.isFinite()) return false
            cancelSpring(row, state, stateInfo)
            if (row.getTag(yAnimatorTag) != null) {
                stateInfo.abortAnimation?.invoke(state, yAnimatorTag, row)
            }
            if (row.translationY != target) row.translationY = target
            true
        } catch (_: Throwable) {
            false
        }
    }

    fun prepareTargets(stack: View?) {
        if (ownsEntry(stack)) visitStack(stack, draw = false)
    }

    fun settleForDraw(stack: View?) {
        if (preparedStack === stack && ownsEntry(stack)) visitStack(stack, draw = true)
    }

    private fun visitStack(stack: View?, draw: Boolean) {
        val group = stack as? ViewGroup ?: return
        for (i in 0 until group.childCount) visitRow(group.getChildAt(i), draw)
    }

    private fun visitRow(row: View, draw: Boolean) {
        val rowInfo = ShadeReflect.row(row)
        if (!rowInfo.isNotificationRow || !ShadePresentation.ownsRow(row)) return
        try {
            val state = rowInfo.getViewState?.invoke(row)
            if (state != null) {
                val stateInfo = ShadeReflect.viewState(state)
                if (eligible(row, rowInfo, state, stateInfo)) {
                    if (draw) {
                        if (settle(row, state)) {
                            val y = row.translationY + ShadeReflect.invokeFloat(rowInfo.getExtTranslationY, row)
                            if (ShadeReflect.superTranslationY(row, rowInfo) != y) {
                                rowInfo.setSuperTranslationY?.invoke(row, y)
                            }
                        }
                    } else {
                        cancelSpring(row, state, stateInfo)
                    }
                }
            }
        } catch (_: Throwable) {}
        try {
            val children = rowInfo.getAttachedChildren?.invoke(row) as? List<*>
            if (children != null) {
                for (i in children.indices) {
                    val child = children[i] as? View ?: continue
                    visitRow(child, draw)
                }
            }
        } catch (_: Throwable) {}
    }

    private fun cancelSpring(row: View, state: Any, stateInfo: ShadeReflect.ViewStateInfo) {
        if (springAnimatorTag == 0) return
        try {
            val injector = stateInfo.mInjector?.get(state) ?: return
            if (row.getTag(springAnimatorTag) != null) {
                stateInfo.abortAnimation?.invoke(state, springAnimatorTag, row)
            }
            val springField = ShadeReflect.stateInjector(injector).springYOffset ?: return
            if (ShadeReflect.readInt(springField, injector) != 0) {
                ShadeReflect.writeInt(springField, injector, 0)
            }
        } catch (_: Throwable) {}
    }

    private fun eligible(
        row: View,
        rowInfo: ShadeReflect.RowInfo,
        state: Any,
        stateInfo: ShadeReflect.ViewStateInfo,
    ): Boolean {
        if (row.visibility == View.GONE || ShadeReflect.readBool(stateInfo.gone, state)) return false
        if (ShadeReflect.invokeBool(rowInfo.isRemoved, row) ||
            ShadeReflect.invokeBool(rowInfo.isHeadsUpState, row) ||
            ShadeReflect.invokeBool(rowInfo.isHeadsUp, row) ||
            ShadeReflect.invokeBool(rowInfo.isPinned, row) ||
            ShadeReflect.invokeBool(rowInfo.isHeadsUpAnimatingAway, row)
        ) {
            return false
        }
        if (ShadeReflect.readBool(rowInfo.mDismissed, row)) return false
        return true
    }
}

/**
 * Retains the last drawn cards while the sheet owns the exit, including a cancelled exit.
 *
 * Uses dirty-gating and scroll throttling so stationary open-shade draws perform zero
 * reflection calls, while ACTION_DOWN and exit transitions still guarantee an exact snapshot.
 */
internal object ShadeNotificationExitState {
    private const val CAPTURE_THROTTLE_MS = 64L

    private val drawn = WeakHashMap<View, Card>()
    private val scratchViews = ArrayList<View>(16)
    private val scratchCards = ArrayList<Card>(16)
    private var holding = false
    private var dirty = true
    private var frameStamp = 0
    private var lastCaptureUptime = 0L
    private var lastCapturedStack: View? = null

    fun isHolding(): Boolean = holding

    fun markDirty() {
        dirty = true
    }

    fun updateProgress(previous: Float, current: Float) {
        when {
            current <= 0f || previous <= 0f -> clear()
            current >= 1f -> {
                if (holding || previous < 1f) dirty = true
                holding = false
            }
            current < previous -> {
                if (!holding && dirty) {
                    lastCapturedStack?.let { captureNow(it) }
                }
                if (drawn.isNotEmpty()) holding = true
            }
        }
    }

    fun clear() {
        holding = false
        dirty = true
        lastCaptureUptime = 0L
        lastCapturedStack = null
        drawn.clear()
        scratchViews.clear()
        scratchCards.clear()
    }

    /** Called on ACTION_DOWN so a swipe-up exit always snapshots the latest scrolled state. */
    fun flushIfDirty(stack: View?) {
        if (!holding && dirty && stack != null) {
            captureNow(stack)
        }
    }

    fun rememberFrame(stack: View?) {
        if (holding || !ShadePresentation.ownsStack(stack) || stack !is ViewGroup) return
        lastCapturedStack = stack
        if (!dirty && drawn.isNotEmpty()) return
        val now = SystemClock.uptimeMillis()
        if (drawn.isNotEmpty() && now - lastCaptureUptime < CAPTURE_THROTTLE_MS) return
        captureNow(stack)
    }

    private fun captureNow(stack: View) {
        if (holding || !ShadePresentation.ownsStack(stack) || stack !is ViewGroup) return
        val stamp = ++frameStamp
        for (i in 0 until stack.childCount) rememberRow(stack.getChildAt(i), stamp)
        if (drawn.isNotEmpty()) {
            val it = drawn.entries.iterator()
            while (it.hasNext()) {
                val card = it.next().value
                if (card.stamp != stamp) it.remove()
            }
        }
        dirty = false
        lastCaptureUptime = SystemClock.uptimeMillis()
    }

    private fun rememberRow(row: View, stamp: Int) {
        val info = ShadeReflect.row(row)
        if (!info.isNotificationRow || row.visibility == View.GONE) return
        remember(row, info, expandable = true, stamp = stamp)
        val injector = try { info.getInjector?.invoke(row) } catch (_: Throwable) { null }
        val bg = if (injector != null) {
            try { ShadeReflect.injector(injector).getBackgroundNormal?.invoke(injector) as? View } catch (_: Throwable) { null }
        } else null
        if (bg != null) {
            remember(bg, ShadeReflect.row(bg), expandable = false, stamp = stamp)
        }
        val children = try { info.getAttachedChildren?.invoke(row) as? List<*> } catch (_: Throwable) { null }
        if (children != null) {
            for (i in children.indices) {
                val child = children[i] as? View ?: continue
                rememberRow(child, stamp)
            }
        }
    }

    private fun remember(view: View, info: ShadeReflect.RowInfo, expandable: Boolean, stamp: Int) {
        try {
            val card = drawn[view] ?: Card().also { drawn[view] = it }
            card.capture(view, info, expandable, stamp)
        } catch (_: Throwable) {}
    }

    fun apply(stack: View?) {
        if (!holding || !ShadePresentation.ownsStack(stack)) return
        scratchViews.clear()
        scratchCards.clear()
        for ((v, c) in drawn) {
            if (v != null) {
                scratchViews.add(v)
                scratchCards.add(c)
            }
        }
        for (i in scratchViews.indices) {
            restore(scratchViews[i], scratchCards[i])
        }
        scratchViews.clear()
        scratchCards.clear()
    }

    fun applyRow(row: View) {
        if (holding) {
            val card = drawn[row] ?: return
            restore(row, card)
        }
    }

    private fun restore(view: View, card: Card) {
        if (view.visibility == View.GONE || !ShadePresentation.ownsRow(view)) return
        val info = ShadeReflect.row(view)
        if (card.expandable) {
            if (ShadeReflect.invokeBool(info.isRemoved, view)) return
            if (ShadeReflect.readBool(info.mDismissed, view)) return
        }
        try {
            card.apply(view, info)
        } catch (_: Throwable) {}
    }

    private class Card {
        var expandable = false
        var stamp = 0
        var visibility = 0
        var height = 0
        var clipTop = 0
        var clipBottom = 0
        var extClipBottom = 0
        var dimAlpha = -1
        var x = 0f
        var y = 0f
        var z = 0f
        var sx = 1f
        var sy = 1f
        var alpha = 1f
        var transitionAlpha = 1f
        var pivotX = 0f
        var pivotY = 0f
        var hasBounds = false
        val bounds = Rect()

        fun capture(view: View, info: ShadeReflect.RowInfo, expandable: Boolean, stamp: Int) {
            this.expandable = expandable
            this.stamp = stamp
            visibility = view.visibility
            x = ShadeReflect.superTranslationX(view, info)
            y = ShadeReflect.superTranslationY(view, info)
            z = ShadeReflect.superTranslationZ(view, info)
            sx = ShadeReflect.invokeFloat(info.getSuperScaleX, view, 1f)
            sy = ShadeReflect.invokeFloat(info.getSuperScaleY, view, 1f)
            alpha = ShadeReflect.invokeFloat(info.getSuperAlpha, view, 1f)
            transitionAlpha = ShadeReflect.invokeFloat(info.getSuperTransitionAlpha, view, 1f)
            pivotX = view.pivotX
            pivotY = view.pivotY
            val clip = view.clipBounds
            if (clip == null) {
                hasBounds = false
            } else {
                hasBounds = true
                bounds.set(clip)
            }
            if (expandable) {
                height = ShadeReflect.invokeInt(info.getActualHeight, view)
                clipTop = ShadeReflect.invokeInt(info.getClipTopAmount, view)
                clipBottom = ShadeReflect.invokeInt(info.getClipBottomAmount, view)
                extClipBottom = ShadeReflect.invokeInt(info.getExtClipBottomAmount, view)
                val injector = try { info.getInjector?.invoke(view) } catch (_: Throwable) { null }
                dimAlpha = ShadeReflect.dimDrawable(injector)?.alpha ?: -1
            } else {
                height = 0
                clipTop = 0
                clipBottom = 0
                extClipBottom = 0
                dimAlpha = -1
            }
        }

        fun apply(view: View, info: ShadeReflect.RowInfo) {
            if (view.pivotX != pivotX) view.pivotX = pivotX
            if (view.pivotY != pivotY) view.pivotY = pivotY
            if (ShadeReflect.superTranslationX(view, info) != x) {
                info.setSuperTranslationX?.invoke(view, x)
            }
            if (ShadeReflect.superTranslationY(view, info) != y) {
                info.setSuperTranslationY?.invoke(view, y)
            }
            if (ShadeReflect.superTranslationZ(view, info) != z) {
                info.setSuperTranslationZ?.invoke(view, z)
            }
            if (ShadeReflect.invokeFloat(info.getSuperScaleX, view, Float.NaN) != sx) {
                info.setSuperScaleX?.invoke(view, sx)
            }
            if (ShadeReflect.invokeFloat(info.getSuperScaleY, view, Float.NaN) != sy) {
                info.setSuperScaleY?.invoke(view, sy)
            }
            if (ShadeReflect.invokeFloat(info.getSuperAlpha, view, Float.NaN) != alpha) {
                info.setSuperAlpha?.invoke(view, alpha)
            }
            if (ShadeReflect.invokeFloat(info.getSuperTransitionAlpha, view, Float.NaN) != transitionAlpha) {
                info.setSuperTransitionAlpha?.invoke(view, transitionAlpha)
            }
            if (expandable) {
                if (ShadeReflect.invokeInt(info.getActualHeight, view, -1) != height) {
                    info.setActualHeight?.invoke(view, height, false)
                }
                if (ShadeReflect.invokeInt(info.getClipTopAmount, view, -1) != clipTop) {
                    info.setClipTopAmount?.invoke(view, clipTop)
                }
                if (ShadeReflect.invokeInt(info.getClipBottomAmount, view, -1) != clipBottom) {
                    info.setClipBottomAmount?.invoke(view, clipBottom)
                }
                if (ShadeReflect.invokeInt(info.getExtClipBottomAmount, view, -1) != extClipBottom) {
                    info.setExtClipBottomAmount?.invoke(view, extClipBottom)
                }
                if (dimAlpha >= 0) {
                    val injector = try { info.getInjector?.invoke(view) } catch (_: Throwable) { null }
                    val drawable = ShadeReflect.dimDrawable(injector)
                    if (drawable != null && drawable.alpha != dimAlpha) {
                        drawable.alpha = dimAlpha
                    }
                }
            }
            val current = view.clipBounds
            if (!hasBounds) {
                if (current != null) view.clipBounds = null
            } else if (bounds != current) {
                view.clipBounds = bounds
            }
            if (view.visibility != visibility) view.visibility = visibility
        }
    }
}
