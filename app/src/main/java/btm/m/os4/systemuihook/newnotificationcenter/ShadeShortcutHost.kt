// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 btm_m
package btm.m.os4.systemuihook.newnotificationcenter

import android.content.Context
import android.graphics.Rect
import android.os.Bundle
import android.os.Handler
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.FrameLayout
import btm.m.os4.systemuihook.hypermusiccover.Xp
import java.util.Collections
import java.util.IdentityHashMap
import kotlin.math.abs
import kotlin.math.min

/**
 * Temporarily lends the native lockscreen shortcut plugin subtree to the unlocked notification center.
 *
 * Applies pull-down blur RenderEffects ONLY to the individual 48 dp corner shortcut views rather
 * than the full-screen MATCH_PARENT container, avoiding an ~18 MB full-screen offscreen GPU pass.
 */
internal class ShadeShortcutHost private constructor(context: Context) : FrameLayout(context) {
    private var touching = false
    private var childrenCancelled = false
    private var discardingTouch = false
    private var downX = 0f
    private var downY = 0f
    private var lastTouch: MotionEvent? = null
    private val touchSlop: Int = ViewConfiguration.get(context).scaledTouchSlop
    private var lastBlur = -1

    init {
        clipChildren = false
        clipToPadding = false
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean = false

    private fun forward(event: MotionEvent) {
        val action = event.actionMasked
        if (action == MotionEvent.ACTION_CANCEL || action == MotionEvent.ACTION_POINTER_DOWN) {
            cancelTouch()
            discardingTouch = action == MotionEvent.ACTION_POINTER_DOWN
            return
        }
        lastTouch?.recycle()
        lastTouch = MotionEvent.obtain(event)
        val nativeEvent = MotionEvent.obtain(event)
        nativeEvent.offsetLocation(event.rawX - event.x, event.rawY - event.y)
        try {
            Xp.callMethod(plugin, "onTouchEvent", nativeEvent)
            if (Companion.overlay !== this || !touching) return
            if (!childrenCancelled && action == MotionEvent.ACTION_MOVE &&
                (abs(event.rawX - downX) > touchSlop || abs(event.rawY - downY) > touchSlop)
            ) {
                dispatchChildren(event, MotionEvent.ACTION_CANCEL)
                childrenCancelled = true
            }
            if (!childrenCancelled) dispatchChildren(event, event.action)
            if (action == MotionEvent.ACTION_UP) {
                launch?.released()
                finishTouch()
            }
        } catch (error: Throwable) {
            cancelTouch()
            Xp.log("[ImmersiveShade] native shortcut touch unavailable: $error")
        } finally {
            nativeEvent.recycle()
        }
    }

    private fun dispatchChildren(event: MotionEvent, action: Int) {
        val childEvent = MotionEvent.obtain(event)
        getLocationOnScreen(POINT)
        childEvent.offsetLocation(
            event.rawX - POINT[0] - event.x,
            event.rawY - POINT[1] - event.y,
        )
        childEvent.action = action
        try {
            super.dispatchTouchEvent(childEvent)
        } finally {
            childEvent.recycle()
        }
    }

    private fun cancelTouch() {
        val cancel = if (touching && lastTouch != null) MotionEvent.obtain(lastTouch) else null
        finishTouch()
        try {
            if (cancel != null) dispatchChildren(cancel, MotionEvent.ACTION_CANCEL)
        } catch (error: Throwable) {
            Xp.log("[ImmersiveShade] native shortcut cancellation unavailable: $error")
        } finally {
            cancel?.recycle()
            launch?.cancel()
        }
    }

    private fun finishTouch() {
        touching = false
        discardingTouch = false
        lastTouch?.recycle()
        lastTouch = null
    }

    private class VisualState(val view: View) {
        private val visibility = view.visibility
        private val alpha = view.alpha

        fun restore() {
            if (view.visibility == VISIBLE) view.visibility = visibility
            if (view.alpha == 1f) view.alpha = alpha
        }
    }

    companion object {
        private var plugin: Any? = null
        private var launch: ShadeShortcutLaunch? = null
        private var content: View? = null
        private var left: View? = null
        private var right: View? = null
        private var overlay: ShadeShortcutHost? = null
        private var originalParent: ViewGroup? = null
        private var originalParams: ViewGroup.LayoutParams? = null
        private var originalIndex = 0
        private val visibilityOverrides = ArrayList<VisualState>()
        private val POINT = IntArray(2)
        private val BOUNDS = Rect()

        fun capture(controller: Any) {
            try {
                val currentPlugin = Xp.getObjectField(controller, "miuiShortcutPlugin")
                val root = if (currentPlugin == null) null else Xp.callMethod(currentPlugin, "getShortcutContentView")
                val currentContent = root as? View
                if (plugin !== currentPlugin || content !== currentContent) clear()
                plugin = currentPlugin
                content = currentContent
                left = shortcut(controller, true)
                right = shortcut(controller, false)
                launch?.cancel()
                launch = null
                if (currentPlugin != null && currentContent != null) {
                    launch = ShadeShortcutLaunch(controller, currentPlugin)
                }
                ShadePresentation.syncShortcuts()
            } catch (error: Throwable) {
                clear()
                Xp.log("[ImmersiveShade] native shortcut capture unavailable: $error")
            }
        }

        private fun shortcut(controller: Any, isLeft: Boolean): View? {
            val args = Bundle().apply { putBoolean("isLeftShortcutView", isLeft) }
            return Xp.callMethod(controller, "onSystemUIAction\$1", args, "getShortcutView") as? View
        }

        fun clear() {
            restore()
            plugin = null
            launch = null
            content = null
            left = null
            right = null
        }

        fun update(panel: FrameLayout?, sheet: View?, progress: Float, enabled: Boolean) {
            val currentContent = content
            if (!enabled || panel == null || plugin == null || currentContent == null || launch == null ||
                (left == null && right == null)
            ) {
                restore()
                return
            }
            if (overlay != null && overlay?.parent !== panel) restore()
            if (overlay == null) {
                val parent = currentContent.parent as? ViewGroup ?: return
                if (currentContent.visibility != VISIBLE) return
                originalParent = parent
                originalParams = currentContent.layoutParams
                originalIndex = parent.indexOfChild(currentContent)
                val created = ShadeShortcutHost(panel.context)
                overlay = created
                try {
                    parent.removeView(currentContent)
                    created.addView(currentContent, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
                    panel.addView(created, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
                    revealBranch(left)
                    revealBranch(right)
                } catch (error: Throwable) {
                    restore()
                    Xp.log("[ImmersiveShade] native shortcut hosting unavailable: $error")
                    return
                }
            }
            val current = overlay ?: return
            val visual = progress * progress * (3f - 2f * progress)
            if (current.alpha != visual) current.alpha = visual
            val blurScale = ShadePresentation.blurIntensityScale()
            val blur = if (visual <= 0.02f || blurScale <= 0f || ShadePresentation.isLowPowerMode()) {
                0
            } else {
                ShadeBlurCache.quantize(28f * panel.resources.displayMetrics.density * (1f - visual) * blurScale)
            }
            if (blur != current.lastBlur) {
                val effect = ShadeBlurCache.blur(blur)
                left?.setRenderEffect(effect)
                right?.setRenderEffect(effect)
                current.lastBlur = blur
            }
            val x = sheet?.translationX ?: 0f
            val y = sheet?.translationY ?: 0f
            if (current.translationX != x) current.translationX = x
            if (current.translationY != y) current.translationY = y
        }

        fun bottomSpace(panel: View?): Float {
            if (panel == null || overlay == null || overlay?.parent !== panel ||
                (left == null && right == null)
            ) {
                return 0f
            }
            panel.getLocationInWindow(POINT)
            val panelBottom = (POINT[1] + panel.height).toFloat()
            val insets = panel.rootWindowInsets
            val navInset = insets?.getInsetsIgnoringVisibility(WindowInsets.Type.navigationBars())?.bottom?.toFloat() ?: 0f
            val safeBottom = panelBottom - navInset
            var top = Float.POSITIVE_INFINITY
            left?.let { v ->
                if (v.isShown && v.height > 0) {
                    v.getLocationInWindow(POINT)
                    top = min(top, POINT[1].toFloat())
                }
            }
            right?.let { v ->
                if (v.isShown && v.height > 0) {
                    v.getLocationInWindow(POINT)
                    top = min(top, POINT[1].toFloat())
                }
            }
            if (top == Float.POSITIVE_INFINITY) return 0f
            return (safeBottom - top).coerceIn(0f, panel.height.toFloat())
        }

        fun centerYInWindow(): Float {
            if (overlay == null) return Float.NaN
            var sum = 0f
            var count = 0
            left?.let { v ->
                if (v.isShown && v.height > 0) {
                    v.getLocationInWindow(POINT)
                    sum += POINT[1] + v.height / 2f
                    count++
                }
            }
            right?.let { v ->
                if (v.isShown && v.height > 0) {
                    v.getLocationInWindow(POINT)
                    sum += POINT[1] + v.height / 2f
                    count++
                }
            }
            return if (count == 0) Float.NaN else sum / count
        }

        private fun revealBranch(view: View?) {
            if (view == null) return
            var current: View? = view
            while (current != null) {
                if (current.visibility == GONE) break
                val recorded = visibilityOverrides.any { it.view === current }
                if (!recorded && (current.alpha == 0f || (current !== view && current.visibility == INVISIBLE))) {
                    visibilityOverrides.add(VisualState(current))
                    current.alpha = 1f
                    if (current !== view) current.visibility = VISIBLE
                }
                if (current === content) break
                current = current.parent as? View
            }
        }

        fun restore() {
            val old = overlay ?: return
            overlay = null
            old.cancelTouch()
            left?.setRenderEffect(null)
            right?.setRenderEffect(null)
            for (i in visibilityOverrides.indices) visibilityOverrides[i].restore()
            visibilityOverrides.clear()
            val c = content
            if (c != null && c.parent === old) {
                old.removeView(c)
                originalParent?.let { parent ->
                    val index = originalIndex.coerceIn(0, parent.childCount)
                    parent.addView(c, index, originalParams)
                }
            }
            (old.parent as? ViewGroup)?.removeView(old)
            originalParent = null
            originalParams = null
        }

        fun dispatchWindowTouch(event: MotionEvent): Boolean {
            val current = overlay ?: return false
            val action = event.actionMasked
            if (action == MotionEvent.ACTION_DOWN) {
                current.cancelTouch()
                if (current.alpha < 0.999f || !current.isShown ||
                    !(hit(left, event) || hit(right, event))
                ) {
                    return false
                }
                launch?.begin()
                current.touching = true
                current.discardingTouch = false
                current.downX = event.rawX
                current.downY = event.rawY
                current.childrenCancelled = false
            }
            if (current.discardingTouch) {
                if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                    current.discardingTouch = false
                }
                return true
            }
            if (!current.touching) return false
            current.forward(event)
            return true
        }

        private fun hit(view: View?, event: MotionEvent): Boolean {
            if (view == null || !view.isShown || !view.isEnabled || view.alpha <= 0f ||
                !view.getGlobalVisibleRect(BOUNDS)
            ) {
                return false
            }
            val x = event.rawX
            val y = event.rawY
            if (!BOUNDS.contains(x.toInt(), y.toInt())) return false
            view.getLocationOnScreen(POINT)
            val dx = x - POINT[0] - view.width / 2f
            val dy = y - POINT[1] - view.height / 2f
            val radius = min(view.width, view.height) / 2f
            return dx * dx + dy * dy <= radius * radius
        }

        fun onLaunchCallback(owner: Any, action: String): Boolean =
            ShadeShortcutLaunch.onCallback(owner, action)
    }
}

/** Adapts the native swipe animation's keyguard-only launch lifecycle to an unlocked shade. */
internal class ShadeShortcutLaunch(
    private val controller: Any,
    plugin: Any,
) {
    private val moveController: Any = Xp.getObjectField(plugin, "shortcutMoveController")
    private val animation: Any = Xp.getObjectField(moveController, "shortcutOccludedAnimController")
    private val manager: Any = Xp.findClass(
        "com.miui.keyguard.shortcuts.manager.MiuiShortcutManager",
        plugin.javaClass.classLoader,
    ).getField("INSTANCE").get(null)!!
    private val handler: Handler = Xp.callMethod(animation, "getMainHandler") as Handler

    private var attempted = false
    private var launched = false
    private var finishing = false

    private val completion = Runnable { finish(launched) }
    private val cancellation = Runnable { finish(false) }
    private val failure = Runnable { showFailure() }

    init {
        val type = animation.javaClass
        if (hookedAnimations.add(type)) {
            Xp.hookAll(type, "startShortcutActivity") { chain ->
                val current = active
                if (current == null || current.animation !== chain.thisObject) {
                    return@hookAll chain.proceed()
                }
                current.startActivity()
                null
            }
            ShadeStackController.deoptimize(type, "startFullScreenAnim")
        }
    }

    fun begin() {
        active?.finish(false)
        attempted = false
        launched = false
        active = this
    }

    fun released() {
        if (active !== this || finishing) return
        handler.removeCallbacks(completion)
        handler.postDelayed(completion, 2500L)
    }

    fun cancel() = finish(false)

    private fun startActivity() {
        if (finishing || attempted) return
        attempted = true
        try {
            launched = Xp.callMethod(manager, "startShortcutActivity") == true
        } catch (error: Throwable) {
            Xp.log("[ImmersiveShade] shortcut launch failed: $error")
        }
        if (!launched) handler.post(failure)
    }

    private fun showFailure() {
        if (active !== this || finishing) return
        try {
            (Xp.getObjectField(animation, "dismissRunnable") as Runnable).run()
        } catch (error: Throwable) {
            Xp.log("[ImmersiveShade] shortcut failure feedback unavailable: $error")
        } finally {
            finish(false)
        }
    }

    private fun finish(collapse: Boolean) {
        if (active !== this || finishing) return
        finishing = true
        handler.removeCallbacks(completion)
        handler.removeCallbacks(cancellation)
        handler.removeCallbacks(failure)
        try {
            if (collapse) ShadeHooks.collapseForShortcut()
            Xp.callMethod(moveController, "reset", "immersive notification shortcut finished")
        } catch (error: Throwable) {
            Xp.log("[ImmersiveShade] shortcut reset unavailable: $error")
            try {
                Xp.callMethod(animation, "removeAnimShortcutView")
            } catch (fallback: Throwable) {
                Xp.log("[ImmersiveShade] shortcut layer removal unavailable: $fallback")
            }
        } finally {
            try {
                Xp.callMethod(manager, "setInAppOpening", false)
                Xp.callMethod(manager, "resetOccludedMovedShortcut")
                Xp.callMethod(manager, "removeWindowIfNeed")
            } catch (error: Throwable) {
                Xp.log("[ImmersiveShade] shortcut window cleanup unavailable: $error")
            }
            active = null
            finishing = false
        }
    }

    companion object {
        private val hookedAnimations: MutableSet<Class<*>> =
            Collections.newSetFromMap(IdentityHashMap())
        private var active: ShadeShortcutLaunch? = null

        fun onCallback(owner: Any, action: String): Boolean {
            val current = active ?: return false
            if (current.controller !== owner) return false
            return when (action) {
                "onFullscreenAnimationStart" -> {
                    current.released()
                    true
                }
                "onFullscreenAnimationEnd" -> {
                    if (!current.finishing) {
                        current.handler.removeCallbacks(current.completion)
                        current.handler.post(current.completion)
                    }
                    true
                }
                "onBackAnimationEnd", "onDismissAnimationEnd" -> {
                    if (!current.finishing) current.handler.post(current.cancellation)
                    true
                }
                "onOccludedAnimationStart",
                "onOccludedAnimationEnd",
                "onMoveDistanceUpdate",
                "updateCanShowBiometricAuthentication",
                "onTouchUp" -> true
                else -> false
            }
        }
    }
}
