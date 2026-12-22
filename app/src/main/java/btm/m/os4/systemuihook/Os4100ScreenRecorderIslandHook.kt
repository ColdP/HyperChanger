// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 btm_m
package btm.m.os4.systemuihook

import android.content.SharedPreferences
import android.os.Bundle
import android.service.notification.StatusBarNotification
import android.view.SurfaceControl
import android.view.View
import btm.m.os4.systemuihook.ModuleLog as Log
import io.github.libxposed.api.XposedInterface.ExceptionMode
import io.github.libxposed.api.XposedModule
import org.json.JSONObject
import java.lang.ref.WeakReference
import java.lang.reflect.Method
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

/**
 * Ports OS 4.100 screen-recorder Dynamic Island support to older OS 4 builds:
 * 1. Allows com.miui.screenrecorder focus notifications in SystemUI without requiring the global
 *    focus-notification whitelist bypass.
 * 2. Prevents screen-recorder islands from entering app state in DynamicIslandWindowViewController
 *    (matching OS 4.100 DynamicIslandWindowViewController.canEnterAppState).
 * 3. Applies OS 4.100's islandRecordVisibility ("miui.screenrecorder.record_island") via
 *    SurfaceControl.Transaction.setSkipScreenshot on the Dynamic Island window surface.
 */
internal class Os4100ScreenRecorderIslandHook(
    private val module: XposedModule,
    private val logTag: String,
) {
    private val hookedClasses = Collections.newSetFromMap(ConcurrentHashMap<Class<*>, Boolean>())

    // SystemUI outlives recorder updates. Keep the manager, never a past version verdict.
    private val packageManager by lazy { RequiredVersion.systemPackageManager() }

    private fun recorderSupported(): Boolean = runCatching {
        val recorder = RequiredVersion.RECORDER
        recorder.installed(packageManager) == recorder.version
    }.getOrDefault(false)

    @Volatile
    private var windowControllerRef: WeakReference<Any>? = null

    @Volatile
    private var desiredRecordVisible: Boolean = true

    @Volatile
    private var appliedRecordVisible: Boolean? = null

    private val setSkipScreenshotMethod: Method? by lazy {
        runCatching {
            SurfaceControl.Transaction::class.java.getMethod(
                "setSkipScreenshot",
                SurfaceControl::class.java,
                Boolean::class.javaPrimitiveType,
            )
        }.getOrNull()
    }

    fun installSystemUiHooks(classLoader: ClassLoader, preferences: SharedPreferences) {
        if (!ModuleSafetyRuntime.allows(SafetySection.ISLAND)) return
        val enabled = { preferences.getBoolean(KEY_OS4100_SCREEN_RECORDER_ISLAND, false) }

        runCatching {
            val settingsClass = classLoader.loadClass(
                "com.miui.systemui.notification.NotificationSettingsManager",
            )
            if (hookedClasses.add(settingsClass)) {
                listOf(
                    "canShowFocusState",
                    "canShowFocusStateApp",
                ).forEach { name ->
                    runCatching {
                        val method = settingsClass.getMethod(
                            name,
                            android.content.Context::class.java,
                            String::class.java,
                        )
                        module.hook(method)
                            .setExceptionMode(ExceptionMode.PROTECTIVE)
                            .setId("os4100-recorder-island:focus-$name")
                            .intercept { chain ->
                                if (enabled() && chain.getArg(1) == SCREEN_RECORDER_PACKAGE && recorderSupported()) {
                                    1
                                } else {
                                    chain.proceed()
                                }
                            }
                    }
                }
                settingsClass.declaredConstructors.forEachIndexed { idx, ctor ->
                    module.hook(ctor)
                        .setExceptionMode(ExceptionMode.PROTECTIVE)
                        .setId("os4100-recorder-island:focus-list-$idx")
                        .intercept { chain ->
                            val result = chain.proceed()
                            if (enabled() && recorderSupported()) {
                                ensureScreenRecorderInNotBlockFocusList(chain.thisObject)
                            }
                            result
                        }
                }
            }
        }.onFailure { error ->
            HookModuleLogger.log(
                module,
                Log.WARN,
                logTag,
                "OS4.100 screen-recorder focus permission hook unavailable",
                error,
            )
        }

        runCatching {
            val providerClass = classLoader.loadClass(
                "com.android.systemui.statusbar.notification.NotificationProviderPublic",
            )
            if (hookedClasses.add(providerClass)) {
                val callMethod = providerClass.getMethod(
                    "call",
                    String::class.java,
                    String::class.java,
                    Bundle::class.java,
                )
                module.hook(callMethod)
                    .setExceptionMode(ExceptionMode.PROTECTIVE)
                    .setId("os4100-recorder-island:provider-can-show-focus")
                    .intercept { chain ->
                        val result = chain.proceed() as? Bundle
                        if (!enabled() || chain.getArg(0) != "canShowFocus") {
                            return@intercept result
                        }
                        val arg = chain.getArg(1) as? String
                        val extras = chain.getArg(2) as? Bundle
                        val pkg = arg?.takeIf { it.isNotBlank() }
                            ?: extras?.getString("package")
                            ?: extras?.getString("pkg")
                            ?: extras?.getString("packageName")
                        if (pkg == SCREEN_RECORDER_PACKAGE && recorderSupported()) {
                            (result ?: Bundle()).apply { putBoolean("canShowFocus", true) }
                        } else {
                            result
                        }
                    }
            }
        }.onFailure { error ->
            HookModuleLogger.log(
                module,
                Log.DEBUG,
                logTag,
                "OS4.100 screen-recorder provider hook unavailable",
                error,
            )
        }
    }

    fun onPluginClassLoaded(loadedClass: Class<*>, preferences: SharedPreferences) {
        if (!ModuleSafetyRuntime.allows(SafetySection.ISLAND)) return
        when (loadedClass.name) {
            WINDOW_VIEW_CONTROLLER_CLASS -> installWindowViewControllerHook(loadedClass, preferences)
            WINDOW_CONTROLLER_CLASS -> installWindowControllerHook(loadedClass, preferences)
            PLUGIN_NOTIFICATION_SETTINGS_MANAGER_CLASS -> installPluginNotificationSettingsHook(loadedClass, preferences)
            FOCUS_NOTIFICATION_UTILS_CLASS -> installFocusNotifUtilsHook(loadedClass, preferences)
        }
    }

    fun installPluginHooks(classLoader: ClassLoader, preferences: SharedPreferences) {
        if (!ModuleSafetyRuntime.allows(SafetySection.ISLAND)) return
        listOf(
            WINDOW_VIEW_CONTROLLER_CLASS,
            WINDOW_CONTROLLER_CLASS,
            PLUGIN_NOTIFICATION_SETTINGS_MANAGER_CLASS,
            FOCUS_NOTIFICATION_UTILS_CLASS,
        ).forEach { name ->
            runCatching { classLoader.loadClass(name) }
                .getOrNull()
                ?.let { onPluginClassLoaded(it, preferences) }
        }
    }

    private fun installPluginNotificationSettingsHook(targetClass: Class<*>, preferences: SharedPreferences) {
        if (!hookedClasses.add(targetClass)) return
        val enabled = { preferences.getBoolean(KEY_OS4100_SCREEN_RECORDER_ISLAND, false) }
        runCatching {
            val canShow = targetClass.getMethod(
                "canShowFocus",
                android.content.Context::class.java,
                String::class.java,
            )
            module.hook(canShow)
                .setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("os4100-recorder-island:plugin-canShowFocus")
                .intercept { chain ->
                    if (enabled() && chain.getArg(1) == SCREEN_RECORDER_PACKAGE && recorderSupported()) {
                        true
                    } else {
                        chain.proceed()
                    }
                }
        }
        listOf("canCustomFocus", "canPassXMSPermission").forEach { name ->
            runCatching {
                val method = targetClass.getMethod(name, String::class.java)
                module.hook(method)
                    .setExceptionMode(ExceptionMode.PROTECTIVE)
                    .setId("os4100-recorder-island:plugin-$name")
                    .intercept { chain ->
                        if (enabled() && chain.getArg(0) == SCREEN_RECORDER_PACKAGE && recorderSupported()) {
                            true
                        } else {
                            chain.proceed()
                        }
                    }
            }
        }
    }

    private fun installFocusNotifUtilsHook(targetClass: Class<*>, preferences: SharedPreferences) {
        if (!hookedClasses.add(targetClass)) return
        val enabled = { preferences.getBoolean(KEY_OS4100_SCREEN_RECORDER_ISLAND, false) }
        targetClass.declaredMethods
            .filter { it.name == "canShowFocus" && it.parameterCount == 3 }
            .forEachIndexed { idx, method ->
                module.hook(method)
                    .setExceptionMode(ExceptionMode.PROTECTIVE)
                    .setId("os4100-recorder-island:plugin-utils-canShowFocus-$idx")
                    .intercept { chain ->
                        if (enabled() && chain.getArg(1) == SCREEN_RECORDER_PACKAGE && recorderSupported()) {
                            true
                        } else {
                            chain.proceed()
                        }
                    }
            }
    }

    private fun installWindowViewControllerHook(targetClass: Class<*>, preferences: SharedPreferences) {
        if (!hookedClasses.add(targetClass)) return
        val enabled = { preferences.getBoolean(KEY_OS4100_SCREEN_RECORDER_ISLAND, false) }

        targetClass.declaredMethods
            .filter { it.name == "canEnterAppState" && it.parameterCount == 1 }
            .forEachIndexed { idx, method ->
                module.hook(method)
                    .setExceptionMode(ExceptionMode.PROTECTIVE)
                    .setId("os4100-recorder-island:can-enter-app-state-$idx")
                    .intercept { chain ->
                        if (enabled()) {
                            val contentView = chain.getArg(0)
                            val pkgName = readPackageName(contentView)
                            if (pkgName == SCREEN_RECORDER_PACKAGE && recorderSupported()) {
                                return@intercept false
                            }
                        }
                        chain.proceed()
                    }
            }

        targetClass.declaredMethods
            .filter {
                it.name == "addDynamicIslandView" ||
                    it.name == "updateDynamicIslandView" ||
                    it.name == "updateIsland" ||
                    it.name == "removeDynamicIslandView"
            }
            .forEachIndexed { idx, method ->
                module.hook(method)
                    .setExceptionMode(ExceptionMode.PROTECTIVE)
                    .setId("os4100-recorder-island:visibility-sync-${method.name}-$idx")
                    .intercept { chain ->
                        val result = chain.proceed()
                        if (enabled()) {
                            syncRecordVisibilityFromController(chain.thisObject)
                        } else if (!desiredRecordVisible) {
                            desiredRecordVisible = true
                            applyRecordVisibility(true, force = false)
                        }
                        result
                    }
            }
    }

    private fun installWindowControllerHook(targetClass: Class<*>, preferences: SharedPreferences) {
        if (!hookedClasses.add(targetClass)) return
        val enabled = { preferences.getBoolean(KEY_OS4100_SCREEN_RECORDER_ISLAND, false) }

        targetClass.declaredConstructors.forEachIndexed { idx, ctor ->
            module.hook(ctor)
                .setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("os4100-recorder-island:win-ctor-$idx")
                .intercept { chain ->
                    val result = chain.proceed()
                    windowControllerRef = WeakReference(chain.thisObject)
                    appliedRecordVisible = null
                    // attach() adds the window asynchronously, before its surface is usable.
                    val window = readFieldValue(chain.thisObject, "windowView") as? View
                    window?.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                        override fun onViewAttachedToWindow(view: View) {
                            view.post {
                                if (enabled() && view.isAttachedToWindow && !desiredRecordVisible) {
                                    applyRecordVisibility(false, force = true)
                                }
                            }
                        }

                        override fun onViewDetachedFromWindow(view: View) {
                            appliedRecordVisible = null
                        }
                    })
                    result
                }
        }

        targetClass.declaredMethods
            .filter { it.name == "attach" || it.name == "updateWindowVisibility" || it.name == "show" }
            .forEachIndexed { idx, method ->
                module.hook(method)
                    .setExceptionMode(ExceptionMode.PROTECTIVE)
                    .setId("os4100-recorder-island:win-apply-${method.name}-$idx")
                    .intercept { chain ->
                        windowControllerRef = WeakReference(chain.thisObject)
                        val result = chain.proceed()
                        if (enabled()) {
                            applyRecordVisibility(desiredRecordVisible, force = true)
                        }
                        result
                    }
            }
    }

    private fun syncRecordVisibilityFromController(viewController: Any?) {
        viewController ?: return
        runCatching {
            // The plugin owns the active data independently of attached/animating content views.
            val data = readFieldValue(viewController, "islandData") as? Map<*, *> ?: return
            val recordVisible = data.values.none { item ->
                item != null && requestsHiddenRecording(item)
            }
            if (desiredRecordVisible != recordVisible || appliedRecordVisible != recordVisible) {
                desiredRecordVisible = recordVisible
                applyRecordVisibility(recordVisible, force = false)
            }
        }
    }

    private fun applyRecordVisibility(visible: Boolean, force: Boolean) {
        if (!force && appliedRecordVisible == visible) return
        val skipMethod = setSkipScreenshotMethod ?: return
        val controller = windowControllerRef?.get() ?: return
        val surfaceControl = resolveWindowSurfaceControl(controller) ?: return
        if (!surfaceControl.isValid) return
        runCatching {
            val tx = SurfaceControl.Transaction()
            try {
                skipMethod.invoke(tx, surfaceControl, !visible)
                tx.apply()
                appliedRecordVisible = visible
            } finally {
                tx.close()
            }
        }
    }

    private fun resolveWindowSurfaceControl(controller: Any): SurfaceControl? {
        val viewRoot = readFieldValue(controller, "viewRoot")
            ?: (readFieldValue(controller, "windowView") as? View)?.let { view ->
                runCatching { View::class.java.getMethod("getViewRootImpl").invoke(view) }.getOrNull()
            }
            ?: return null
        return runCatching {
            viewRoot.javaClass.getMethod("getSurfaceControl").invoke(viewRoot) as? SurfaceControl
        }.getOrNull()
    }

    private fun readPackageName(contentView: Any?): String? {
        contentView ?: return null
        return runCatching {
            contentView.javaClass.getMethod("getPkgName").invoke(contentView) as? String
        }.getOrNull() ?: (readFieldValue(contentView, "pkgName") as? String)
    }

    private fun requestsHiddenRecording(data: Any): Boolean = runCatching {
        val extras = data.javaClass.getMethod("getExtras").invoke(data) as? Bundle
            ?: return@runCatching false
        if (extras.getString("miui.source.pkg") != SCREEN_RECORDER_PACKAGE) return@runCatching false
        val sbn = extras.getParcelable("miui.sbn", StatusBarNotification::class.java)
            ?: return@runCatching false
        if (sbn.packageName != SCREEN_RECORDER_PACKAGE) return@runCatching false
        val param = sbn.notification.extras.getString("miui.focus.param") ?: return@runCatching false
        JSONObject(param).optJSONObject("param_v2")
            ?.optJSONObject("param_island")
            ?.optInt("islandRecordVisibility", 1) == 0 && recorderSupported()
    }.getOrDefault(false)

    private fun ensureScreenRecorderInNotBlockFocusList(manager: Any?) {
        manager ?: return
        for (fieldName in listOf("mNotSupportBlockFocusListLocal", "mNotSupportBlockFocusList")) {
            runCatching {
                val field = findField(manager.javaClass, fieldName) ?: return@runCatching
                val current = field.get(manager) as? List<*> ?: return@runCatching
                if (SCREEN_RECORDER_PACKAGE !in current) {
                    val updated = ArrayList<Any?>(current.size + 1)
                    updated.addAll(current)
                    updated.add(SCREEN_RECORDER_PACKAGE)
                    field.set(manager, updated)
                }
            }
        }
    }

    private fun readFieldValue(target: Any, name: String): Any? =
        runCatching { findField(target.javaClass, name)?.get(target) }.getOrNull()

    private fun findField(cls: Class<*>, name: String): java.lang.reflect.Field? {
        var current: Class<*>? = cls
        while (current != null) {
            val field = runCatching {
                current.getDeclaredField(name).apply { isAccessible = true }
            }.getOrNull()
            if (field != null) return field
            current = current.superclass
        }
        return null
    }

    companion object {
        internal const val SCREEN_RECORDER_PACKAGE = "com.miui.screenrecorder"
        internal const val META_SUPPORT_SCREEN_RECORDER_ISLAND = "miui.systemui.support_screen_recorder_island"
        private const val WINDOW_VIEW_CONTROLLER_CLASS =
            "miui.systemui.dynamicisland.window.DynamicIslandWindowViewController"
        private const val WINDOW_CONTROLLER_CLASS =
            "miui.systemui.dynamicisland.window.DynamicIslandWindowController"
        private const val PLUGIN_NOTIFICATION_SETTINGS_MANAGER_CLASS =
            "miui.systemui.notification.NotificationSettingsManager"
        private const val FOCUS_NOTIFICATION_UTILS_CLASS =
            "miui.systemui.notification.focus.FocusNotifUtils"
    }
}
