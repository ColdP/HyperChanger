// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 btm_m
package btm.m.os4.systemuihook.newnotificationcenter

import android.view.MotionEvent
import android.view.View
import btm.m.os4.systemuihook.hypermusiccover.Xp
import btm.m.os4.systemuihook.hypermusiccover.next.island.MiniPlayerRuntime
import io.github.libxposed.api.XposedInterface
import java.lang.reflect.Field
import java.lang.reflect.Method
import kotlin.math.abs

/**
 * Hooks the OEM's raw shade gesture, header/shortcut capture, event-driven dismiss view
 * visibility, and panel ownership with a single unified root touch interceptor.
 */
object ShadeHooks {
    private var deferredHideController: Any? = null
    private var notificationExpandController: Any? = null
    private var finishingDeferredHide = false
    private var switchDownX = 0f
    private var switchDownY = 0f
    private var switchFromEmptyArea = false
    private var horizontalSwitchGesture = false

    private var getTrackingMethod: Method? = null
    private var getValueMethod: Method? = null
    private var progressAnimatorField: Field? = null
    private var progressField: Field? = null
    private var switchingField: Field? = null

    @JvmStatic
    fun install(loader: ClassLoader) {
        IosShadeBackdropBlur.install(loader)
        try {
            ShadeStackController.deoptimize(
                Xp.findClass("com.miui.systemui.shade.blur.ShadeBlendBlurController\$BlurProvider", loader),
                "setBlurRatio",
                "updateMaxRadius",
            )
        } catch (error: Throwable) {
            Xp.log("[ImmersiveShade] backdrop blur caller deoptimization unavailable: $error")
        }

        ShadeStackController.install(loader)

        for (faceName in arrayOf("AllInOneHourClock", "AllInOneMinuteClock")) {
            try {
                val face = Xp.findClass("com.miui.clock.allInOne.$faceName", loader)
                Xp.hookAll(face, "updateDepthContentVisibility") { chain ->
                    val result = chain.proceed()
                    ShadePresentation.onHostedClockDepthChanged(chain.thisObject)
                    result
                }
                ShadeStackController.deoptimize(face, "updateDepthContentVisibility")
            } catch (error: Throwable) {
                Xp.log("[ImmersiveShade] hosted $faceName depth visibility callback unavailable: $error")
            }
        }
        try {
            ShadeStackController.deoptimize(
                Xp.findClass("com.miui.clock.allInOne.AllInOneBase", loader),
                "setAllInOneClockRectParams",
                "setClockStyleInfo",
            )
        } catch (error: Throwable) {
            Xp.log("[ImmersiveShade] hosted clock depth callers unavailable: $error")
        }

        try {
            val shortcuts = Xp.findClass("com.android.keyguard.shortcut.MiuiShortcutController", loader)
            Xp.hookAll(shortcuts, "onShortcutPluginCallbackWrap") { chain ->
                val args = chain.args
                if (args.size == 2 && args[1] is String &&
                    ShadeShortcutHost.onLaunchCallback(chain.thisObject, args[1] as String)
                ) {
                    return@hookAll null
                }
                chain.proceed()
            }
            Xp.hookAll(shortcuts, "addShortcutViews") { chain ->
                ShadeShortcutHost.restore()
                val result = chain.proceed()
                ShadeShortcutHost.capture(chain.thisObject)
                result
            }
            Xp.hookAll(shortcuts, "setMiuiShortcutPlugin") { chain ->
                ShadeShortcutHost.clear()
                val result = chain.proceed()
                ShadeShortcutHost.capture(chain.thisObject)
                result
            }
            Xp.hookAll(shortcuts, "onSystemUIAction\$1") { chain ->
                val action = chain.args.getOrNull(1)
                val rebuild = action == "onConfigChanged" || action == "onThemeStateChange"
                if (rebuild) ShadeShortcutHost.restore()
                val result = chain.proceed()
                if (rebuild) ShadeShortcutHost.capture(chain.thisObject)
                result
            }
        } catch (error: Throwable) {
            Xp.log("[ImmersiveShade] native shortcut integration unavailable: $error")
        }

        // Event-driven native clear-button capture & hide (eliminates permanent OnGlobalLayoutListener scans).
        try {
            val dismissController = Xp.findClass("com.android.systemui.shade.NotificationDismissViewController", loader)
            Xp.hookAll(dismissController, "onInit") { chain ->
                val result = chain.proceed()
                ShadePresentation.captureNativeDismissController(chain.thisObject)
                result
            }
            val enforceClearHide = XposedInterface.Hooker { chain ->
                val result = chain.proceed()
                ShadePresentation.onNativeDismissVisibilityChanged(chain.thisObject)
                result
            }
            Xp.hookAll(dismissController, "updateAppearance\$1", enforceClearHide)
            Xp.hookAll(dismissController, "performAnimComplete", enforceClearHide)
        } catch (error: Throwable) {
            Xp.log("[ImmersiveShade] native clear action capture unavailable: $error")
        }

        // Return the shared stack before native Keyguard listeners start writing its
        // visibility and alpha. On unlock, keep ignoring expansion until they finish.
        val keyguardChanged = XposedInterface.Hooker { chain ->
            val showing = chain.args.firstOrNull() as? Boolean
            if (showing == true) dispatchKeyguardState(true)
            val result = chain.proceed()
            if (showing == false) dispatchKeyguardState(false)
            result
        }
        try {
            val keyguardController = Xp.findClass("com.android.systemui.statusbar.policy.KeyguardStateControllerImpl", loader)
            Xp.hookAll(keyguardController, "notifyKeyguardState", keyguardChanged)
        } catch (error: Throwable) {
            Xp.log("[ImmersiveShade] keyguard state callback unavailable: $error")
        }

        try {
            val keyguardMonitor = Xp.findClass("com.android.keyguard.KeyguardUpdateMonitor", loader)
            Xp.hookAll(keyguardMonitor, "setKeyguardShowing", keyguardChanged)
        } catch (error: Throwable) {
            Xp.log("[ImmersiveShade] keyguard monitor callback unavailable: $error")
        }

        // Single unified root touch hook (replaces duplicate ClearGestureHooker + switch/shortcut hooks).
        try {
            val shadeWindow = Xp.findClass("com.android.systemui.shade.NotificationShadeWindowView", loader)
            Xp.hookAll(shadeWindow, "dispatchTouchEvent") { chain ->
                val event = chain.args[0] as MotionEvent
                val hostView = chain.thisObject as View
                if (event.actionMasked == MotionEvent.ACTION_DOWN && ShadePresentation.isActive()) {
                    ShadePresentation.onWindowTouchDown()
                }
                if (ShadePresentation.isCapsuleActive() && MiniPlayerRuntime.isGestureActive()) {
                    return@hookAll chain.proceed()
                }
                if (ShadeClearController.dispatchWindowTouch(hostView, event)) return@hookAll true
                if (ShadeShortcutHost.dispatchWindowTouch(event)) return@hookAll true
                trackSwitchGesture(hostView, event)
                try {
                    chain.proceed()
                } finally {
                    val action = event.actionMasked
                    if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                        switchFromEmptyArea = false
                        horizontalSwitchGesture = false
                    }
                }
            }
            val wrapper = Xp.findClass("com.miui.systemui.shade.NotificationShadeWrapper", loader)
            Xp.hookAll(wrapper, "getAllowParentInterceptSwitchEvent") { chain ->
                val result = chain.proceed()
                result == true || (ShadePresentation.isActive() && horizontalSwitchGesture)
            }
        } catch (error: Throwable) {
            Xp.log("[ImmersiveShade] horizontal switch gesture unavailable: $error")
        }

        try {
            val headerContainer = Xp.findClass("com.miui.systemui.shade.header.ShadeHeaderContainer", loader)
            Xp.hookAll(headerContainer, "dispatchTouchEvent") { chain ->
                val event = chain.args.firstOrNull() as? MotionEvent
                if (event != null && ShadePresentation.shouldPassHeaderTouch(event)) return@hookAll false
                chain.proceed()
            }
        } catch (error: Throwable) {
            Xp.log("[ImmersiveShade] header touch routing unavailable: $error")
        }

        try {
            val headerView = Xp.findClass("com.android.systemui.qs.MiuiNotificationHeaderView", loader)
            Xp.hookAll(headerView, "onFinishInflate") { chain ->
                val result = chain.proceed()
                ShadePresentation.captureHeader(chain.thisObject as View)
                result
            }
        } catch (error: Throwable) {
            Xp.log("[ImmersiveShade] notification header inflate capture unavailable: $error")
        }

        try {
            val header = Xp.findClass("com.android.systemui.controlcenter.shade.CombinedHeaderController", loader)
            Xp.hookAll(header, "getHeaderView") { chain ->
                val result = chain.proceed()
                if (result is View) ShadePresentation.captureHeader(result)
                result
            }
        } catch (error: Throwable) {
            Xp.log("[ImmersiveShade] combined header capture unavailable: $error")
        }

        try {
            val expand = Xp.findClass("com.android.systemui.shade.NotificationPanelExpandController", loader)
            getTrackingMethod = ShadeReflect.findMethod(expand, "getTracking")
            Xp.hookAll(expand, "notifyExpandHeightChanged") { chain ->
                val controller = chain.thisObject
                notificationExpandController = controller
                val result = chain.proceed()
                val args = chain.args
                if (args.size == 4 && ImmersiveShadeController.isEnabled()) {
                    val tracking = getTrackingMethod?.invoke(controller)
                    val dragging = if (tracking != null) {
                        val gv = getValueMethod ?: ShadeReflect.findMethod(tracking.javaClass, "getValue")
                            .also { getValueMethod = it }
                        gv?.invoke(tracking) == true
                    } else false
                    if (dragging && ShadePresentation.isCapsuleActive() && MiniPlayerRuntime.isGestureActive()) {
                        return@hookAll result
                    }
                    ImmersiveShadeController.onRawExpansion(
                        (args[0] as Number).toFloat(),
                        (args[1] as Number).toFloat(),
                        dragging,
                        args[3] == true,
                    )
                }
                result
            }
            Xp.hookAll(expand, "setVisible\$2") { chain ->
                val visible = chain.args[0] == true
                if (!visible && !finishingDeferredHide && ImmersiveShadeController.shouldDeferNotificationHide()) {
                    deferredHideController = chain.thisObject
                    return@hookAll null
                }
                deferredHideController = null
                val result = chain.proceed()
                if (!visible) ImmersiveShadeController.onNotificationHidden()
                result
            }
            ShadeStackController.deoptimize(expand, "hide", "access\$updatePanelVisible")
            ImmersiveShadeController.onRawControllerAvailable()
            Xp.log("[ImmersiveShade] raw notification height and visibility hooked")
        } catch (error: Throwable) {
            Xp.log("[ImmersiveShade] raw driver unavailable; using native expansion: $error")
        }

        try {
            val switcher = Xp.findClass("com.miui.systemui.shade.ShadeSwitchControllerImpl", loader)
            progressAnimatorField = ShadeReflect.findField(switcher, "progressAnimator")
            switchingField = ShadeReflect.findField(switcher, "switching")
            val switchProgress = XposedInterface.Hooker { chain ->
                val result = chain.proceed()
                if (!ImmersiveShadeController.isEnabled()) return@Hooker result
                val controller = chain.thisObject
                val animator = progressAnimatorField?.get(controller)
                if (animator != null) {
                    val pf = progressField ?: ShadeReflect.findField(animator.javaClass, "_progress")
                        .also { progressField = it }
                    val prog = ShadeReflect.readFloat(pf, animator, 1f)
                    val sw = ShadeReflect.readBool(switchingField, controller)
                    ImmersiveShadeController.onSwitchProgress(prog, sw)
                }
                result
            }
            Xp.hookAll(switcher, "performProgressChanged", switchProgress)
            Xp.hookAll(switcher, "setSwitching", switchProgress)
            ImmersiveShadeController.onSwitchDriverAvailable()
        } catch (error: Throwable) {
            Xp.log("[ImmersiveShade] native switch progress unavailable: $error")
        }

        try {
            val injector = Xp.findClass("com.android.systemui.shade.NotificationPanelViewControllerInjector", loader)
            Xp.hookAll(injector, "onControlCenterAppearChanged") { chain ->
                if (ImmersiveShadeController.isEnabled()) {
                    ImmersiveShadeController.onControlCenterAppearance(chain.args[0] == true)
                }
                chain.proceed()
            }
            Xp.hookAll(injector, "onNotificationAppearChanged") { chain ->
                if (ImmersiveShadeController.isEnabled()) {
                    ImmersiveShadeController.onNotificationAppearance(chain.args[0] == true)
                }
                chain.proceed()
            }
            Xp.log("[ImmersiveShade] notification/control-centre ownership hooked")
        } catch (error: Throwable) {
            Xp.log("[ImmersiveShade] panel ownership hooks unavailable: $error")
        }
    }

    private fun dispatchKeyguardState(showing: Boolean) {
        try {
            ImmersiveShadeController.onKeyguardStateChanged(showing)
        } catch (error: Throwable) {
            Xp.log("[ImmersiveShade] keyguard handoff failed: $error")
        }
    }

    fun collapseForShortcut() {
        val controller = notificationExpandController ?: return
        try {
            Xp.callMethod(controller, "hide", false)
        } catch (error: Throwable) {
            Xp.log("[ImmersiveShade] shortcut panel collapse unavailable: $error")
        }
    }

    @JvmStatic
    fun finishDeferredHide() {
        val controller = deferredHideController
        deferredHideController = null
        if (controller != null) {
            finishingDeferredHide = true
            try {
                Xp.callMethod(controller, "setVisible\$2", false)
            } catch (error: Throwable) {
                Xp.log("[ImmersiveShade] deferred panel hide unavailable: $error")
            } finally {
                finishingDeferredHide = false
            }
        }
    }

    private fun trackSwitchGesture(view: View, event: MotionEvent) {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                switchDownX = event.rawX
                switchDownY = event.rawY
                switchFromEmptyArea = ShadePresentation.isActive() && !ShadePresentation.shouldPassHeaderTouch(event)
                horizontalSwitchGesture = false
            }
            MotionEvent.ACTION_MOVE -> {
                if (switchFromEmptyArea && !horizontalSwitchGesture) {
                    val dx = event.rawX - switchDownX
                    val dy = event.rawY - switchDownY
                    val slop = 24f * view.resources.displayMetrics.density
                    horizontalSwitchGesture = dx < -slop && -dx > abs(dy) * 1.25f
                }
            }
        }
    }
}
