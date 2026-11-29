// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 btm_m
package btm.m.os4.systemuihook

import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import btm.m.os4.systemuihook.ModuleLog as Log
import io.github.libxposed.api.XposedInterface.ExceptionMode
import io.github.libxposed.api.XposedModule
import java.util.Collections
import java.util.WeakHashMap

/**
 * Intercepts HyperOS Control Center back-gesture / key dispatch (`ControlCenterWindowViewController.handleKeyEvent`
 * and `SecondaryPanelRouter.onKeyEvent`) while a custom HyperChanger secondary overlay (Focus Mode picker or
 * expanded Connectivity panel) is open, returning smoothly to the Control Center main panel instead of collapsing
 * the entire Control Center. Also cleans up cleanly on `SecondaryPanelRouter.onStop` when Control Center closes.
 */
internal object ControlCenterOverlayBackRouter {
    private const val WINDOW_VIEW_CONTROLLER =
        "miui.systemui.controlcenter.windowview.ControlCenterWindowViewController"
    private const val SECONDARY_PANEL_ROUTER =
        "miui.systemui.controlcenter.panel.SecondaryPanelRouter"
    private val TARGET_CLASSES = setOf(WINDOW_VIEW_CONTROLLER, SECONDARY_PANEL_ROUTER)

    private val scheduled = Collections.newSetFromMap(WeakHashMap<Class<*>, Boolean>())
    private val installed = Collections.newSetFromMap(WeakHashMap<Class<*>, Boolean>())
    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }

    private class ActiveEntry(
        val token: Any,
        val onBackDismiss: () -> Unit,
        val onForceClose: () -> Unit,
    )

    @Volatile private var activeEntry: ActiveEntry? = null

    fun setActiveOverlay(
        module: XposedModule,
        classLoader: ClassLoader?,
        token: Any,
        onBackDismiss: () -> Unit,
        onForceClose: () -> Unit,
    ) {
        classLoader?.let { install(module, it) }
        val previous = activeEntry
        if (previous != null && previous.token !== token) {
            runCatching { previous.onForceClose() }
        }
        activeEntry = ActiveEntry(token, onBackDismiss, onForceClose)
    }

    fun clearActiveOverlay(token: Any) {
        if (activeEntry?.token === token) {
            activeEntry = null
        }
    }

    fun install(module: XposedModule, classLoader: ClassLoader) {
        TARGET_CLASSES.forEach { name ->
            runCatching { classLoader.loadClass(name) }.getOrNull()?.let { onClassLoaded(module, it) }
        }
    }

    @Synchronized
    fun onClassLoaded(module: XposedModule, clazz: Class<*>) {
        if (clazz.name !in TARGET_CLASSES || !scheduled.add(clazz)) return
        // Never enumerate target methods inside ClassLoader.loadClass (ART crash audit).
        mainHandler.post {
            when (clazz.name) {
                WINDOW_VIEW_CONTROLLER -> installWindowViewControllerHook(module, clazz)
                SECONDARY_PANEL_ROUTER -> installSecondaryPanelRouterHook(module, clazz)
            }
        }
    }

    private fun handleCustomOverlayKeyEvent(event: KeyEvent?): Boolean {
        val entry = activeEntry ?: return false
        event ?: return false
        val keyCode = event.keyCode
        if (keyCode != KeyEvent.KEYCODE_BACK && keyCode != KeyEvent.KEYCODE_MENU) return false
        if (event.action == KeyEvent.ACTION_DOWN) {
            return true
        }
        if (event.action == KeyEvent.ACTION_UP) {
            if (!event.isCanceled) {
                mainHandler.post {
                    if (activeEntry === entry) {
                        entry.onBackDismiss()
                    }
                }
            }
            return true
        }
        return false
    }

    private fun installWindowViewControllerHook(module: XposedModule, clazz: Class<*>) {
        if (!installed.add(clazz)) return
        runCatching {
            val handleKey = clazz.declaredMethods.firstOrNull {
                it.name == "handleKeyEvent" && it.parameterCount == 1
            } ?: return
            module.hook(handleKey)
                .setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("cc-overlay-back:window-key")
                .intercept { chain ->
                    val event = chain.getArg(0) as? KeyEvent
                    if (handleCustomOverlayKeyEvent(event)) {
                        return@intercept true
                    }
                    chain.proceed()
                }
        }.onFailure { error ->
            installed.remove(clazz)
            HookModuleLogger.log(module, Log.WARN, "HyperChanger", "Could not hook ControlCenterWindowViewController.handleKeyEvent", error)
        }
    }

    private fun installSecondaryPanelRouterHook(module: XposedModule, clazz: Class<*>) {
        if (!installed.add(clazz)) return
        runCatching {
            clazz.declaredMethods.firstOrNull {
                it.name == "onKeyEvent" && it.parameterCount == 1
            }?.let { onKey ->
                module.hook(onKey)
                    .setExceptionMode(ExceptionMode.PROTECTIVE)
                    .setId("cc-overlay-back:router-key")
                    .intercept { chain ->
                        val event = chain.getArg(0) as? KeyEvent
                        if (handleCustomOverlayKeyEvent(event)) {
                            return@intercept java.lang.Boolean.TRUE
                        }
                        chain.proceed()
                    }
            }

            clazz.declaredMethods.firstOrNull {
                it.name == "onStop" && it.parameterCount == 0
            }?.let { onStop ->
                module.hook(onStop)
                    .setExceptionMode(ExceptionMode.PROTECTIVE)
                    .setId("cc-overlay-back:router-stop")
                    .intercept { chain ->
                        val entry = activeEntry
                        if (entry != null) {
                            activeEntry = null
                            runCatching { entry.onForceClose() }
                        }
                        chain.proceed()
                    }
            }
        }.onFailure { error ->
            installed.remove(clazz)
            HookModuleLogger.log(module, Log.WARN, "HyperChanger", "Could not hook SecondaryPanelRouter", error)
        }
    }
}
