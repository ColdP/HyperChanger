// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 btm_m
package btm.m.os4.systemuihook.newnotificationcenter

import android.animation.ObjectAnimator
import android.graphics.Rect
import android.os.SystemClock
import android.util.Log
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import java.lang.ref.WeakReference
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import kotlin.math.abs

/**
 * Single-dispatch clearing, finite feedback, and unified shade-root touch handling for
 * the custom clear button (invoked directly from ShadeHooks' single dispatchTouchEvent hook).
 */
object ShadeClearController : View.OnTouchListener {
    private const val TAG = "ImmersiveShadeClear"

    private var scanRoot = WeakReference<View>(null)
    private var lastScan = 0L
    private var lastClear = 0L
    private val hitBounds = Rect()
    private val gestureBounds = Rect()

    private var target = WeakReference<View>(null)
    private var pressed = WeakReference<View>(null)
    private var pointer = -1
    private var startX = 0f
    private var startY = 0f
    private var cancelled = false

    fun button(): View? = target.get()

    fun setTarget(view: View?) {
        target = WeakReference(view)
    }

    fun allowClearScan(root: View?, now: Long): Boolean {
        if (scanRoot.get() !== root || now - lastScan >= 250L) {
            scanRoot = WeakReference(root)
            lastScan = now
            return true
        }
        return false
    }

    fun bindClear(clear: View) {
        clear.setOnTouchListener(this)
        setTarget(clear)
        Log.i(TAG, "clear touch target bound")
    }

    fun hitClear(clear: View?, event: MotionEvent?): Boolean {
        if (clear == null || event == null || event.actionMasked != MotionEvent.ACTION_DOWN || !clear.isShown) {
            return false
        }
        return clear.getGlobalVisibleRect(hitBounds) && hitBounds.contains(event.rawX.toInt(), event.rawY.toInt())
    }

    fun raiseHeader(header: View?) {
        val group = header?.parent as? ViewGroup ?: return
        if (group.childCount > 0 && group.getChildAt(group.childCount - 1) !== header) {
            header.bringToFront()
        }
    }

    /** Called by ShadeHooks' unified NotificationShadeWindowView.dispatchTouchEvent hook. */
    fun dispatchWindowTouch(host: View, event: MotionEvent): Boolean {
        val view = target.get()
        if (view == null && pointer < 0) return false
        val action = event.actionMasked
        if (action == MotionEvent.ACTION_DOWN) {
            pressed.get()?.isPressed = false
            pressed = WeakReference(null)
            pointer = -1
            if (!isVisible(view) || host.rootView !== view!!.rootView ||
                !view.getGlobalVisibleRect(gestureBounds) ||
                !gestureBounds.contains(event.rawX.toInt(), event.rawY.toInt())
            ) {
                return false
            }
            pressed = WeakReference(view)
            pointer = event.getPointerId(0)
            startX = event.rawX
            startY = event.rawY
            cancelled = false
            view.isPressed = true
            return true
        }
        val btn = pressed.get()
        if (pointer < 0 || btn == null) return false
        if (event.pointerCount > 1 || action == MotionEvent.ACTION_CANCEL || !isVisible(btn) || btn !== view) {
            cancelled = true
        }
        val slop = ViewConfiguration.get(btn.context).scaledTouchSlop
        if (abs(event.rawX - startX) > slop || abs(event.rawY - startY) > slop) {
            cancelled = true
        }
        if (cancelled) btn.isPressed = false
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            val click = action == MotionEvent.ACTION_UP && !cancelled
            pointer = -1
            pressed = WeakReference(null)
            btn.isPressed = false
            if (click) btn.performClick()
        }
        return true
    }

    private fun isVisible(view: View?): Boolean {
        if (view == null || !view.isAttachedToWindow || !view.isShown || !view.isEnabled) return false
        var current: View? = view
        while (current != null) {
            if (current.alpha < 0.1f) return false
            current = current.parent as? View
        }
        return true
    }

    override fun onTouch(view: View, event: MotionEvent): Boolean {
        val parent = view.parent
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> parent?.requestDisallowInterceptTouchEvent(true)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> parent?.requestDisallowInterceptTouchEvent(false)
        }
        return false
    }

    fun clear(
        window: View?,
        stack: View?,
        nativeView: View?,
        listener: View.OnClickListener?,
        fallbackButton: View?,
    ) {
        val now = SystemClock.uptimeMillis()
        if (now - lastClear < 250L) return
        if (listener != null && nativeView != null && nativeView.isAttachedToWindow && isFolded(listener)) {
            nativeClick(listener, nativeView, now)
            return
        }
        var live = stack
        if (window != null && (live == null || !live.isAttachedToWindow)) {
            val id = window.resources.getIdentifier("notification_stack_scroller", "id", "com.android.systemui")
            val resolved = if (id == 0) null else window.findViewById<View>(id)
            if (resolved != null) live = resolved
        }
        if (live != null && live.isAttachedToWindow && (window == null || live.rootView === window.rootView)) {
            try {
                val available = hasClearable(live)
                if (available == false) {
                    lastClear = now
                    feedback(empty = true)
                    Log.i(TAG, "clear empty: no eligible notifications")
                    return
                }
                val method = ShadeReflect.stack(live).clearNotifications
                    ?: live.javaClass.getMethod(
                        "clearNotifications",
                        Int::class.javaPrimitiveType,
                        Boolean::class.javaPrimitiveType,
                        Boolean::class.javaPrimitiveType,
                    )
                method.invoke(live, 0, true, true)
                lastClear = now
                feedback(empty = false)
                Log.i(TAG, "clear dispatched once to live stack")
                return
            } catch (error: InvocationTargetException) {
                Log.w(TAG, "native stack rejected clear", error.cause)
                return
            } catch (error: ReflectiveOperationException) {
                Log.w(TAG, "live stack clear unavailable", error)
            }
        }
        if (listener != null && nativeView != null && nativeView.isAttachedToWindow) {
            nativeClick(listener, nativeView, now)
            return
        }
        if (fallbackButton != null && fallbackButton.isAttachedToWindow) {
            try {
                fallbackButton.performClick()
                lastClear = now
            } catch (error: RuntimeException) {
                Log.w(TAG, "clear view rejected click", error)
            }
        }
    }

    private fun nativeClick(listener: View.OnClickListener, view: View, now: Long) {
        try {
            listener.onClick(view)
            lastClear = now
            feedback(empty = false)
            Log.i(TAG, "clear dispatched once to native listener")
        } catch (error: RuntimeException) {
            Log.w(TAG, "native listener rejected clear", error)
        }
    }

    private fun hasClearable(stack: View): Boolean? {
        return try {
            val row = Class.forName(
                "com.android.systemui.statusbar.notification.row.ExpandableNotificationRow",
                false,
                stack.javaClass.classLoader,
            )
            val include = stack.javaClass.getMethod("includeChildInClearAll", row, Int::class.javaPrimitiveType)
            eligible(stack, row, include)
        } catch (error: ReflectiveOperationException) {
            Log.w(TAG, "eligibility unavailable; retaining native clear behavior", error)
            null
        }
    }

    private fun eligible(view: View, row: Class<*>, include: Method): Boolean {
        if (row.isInstance(view) && include.invoke(null, view, 0) == true) return true
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                if (eligible(view.getChildAt(i), row, include)) return true
            }
        }
        return false
    }

    private fun feedback(empty: Boolean) {
        val btn = button() ?: return
        if (!btn.isAttachedToWindow) return
        btn.performHapticFeedback(if (empty) HapticFeedbackConstants.REJECT else HapticFeedbackConstants.CONFIRM)
        animateFeedback(btn, empty)
        val group = btn.parent as? ViewGroup ?: return
        for (i in 0 until group.childCount) {
            val sibling = group.getChildAt(i)
            if (sibling !== btn && sibling.javaClass == View::class.java && abs(sibling.width - btn.width) <= 2) {
                animateFeedback(sibling, empty)
            }
        }
    }

    private fun animateFeedback(view: View, empty: Boolean) {
        if (empty) {
            val d = 3f * view.resources.displayMetrics.density
            ObjectAnimator.ofFloat(view, "translationX", 0f, -d, d, -d / 2f, 0f).apply {
                duration = 180L
                start()
            }
        } else {
            ObjectAnimator.ofFloat(view, "scaleX", 1f, 0.94f, 1f).apply { duration = 160L; start() }
            ObjectAnimator.ofFloat(view, "scaleY", 1f, 0.94f, 1f).apply { duration = 160L; start() }
        }
    }

    private fun readField(owner: Any, name: String): Any? =
        ShadeReflect.findField(owner.javaClass, name)?.get(owner)

    private fun isFolded(listener: View.OnClickListener): Boolean {
        return try {
            val outer = readField(listener, "this$0") ?: return false
            val foldMgr = readField(outer, "foldManager") ?: return false
            readField(foldMgr, "isShowingFold") == true
        } catch (_: Throwable) {
            false
        }
    }
}
