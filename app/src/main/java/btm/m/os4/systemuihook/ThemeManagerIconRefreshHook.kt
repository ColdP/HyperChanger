// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.os4.systemuihook

import android.app.ActivityManager
import android.content.ContentProvider
import android.content.Context
import android.content.res.Configuration
import android.os.Binder
import android.os.Bundle
import android.os.Process
import btm.m.os4.systemuihook.ModuleLog as Log
import io.github.libxposed.api.XposedInterface.ExceptionMode
import io.github.libxposed.api.XposedInterface.HookBuilder
import io.github.libxposed.api.XposedModule
import java.lang.reflect.Executable
import java.lang.reflect.InvocationTargetException
import java.util.concurrent.atomic.AtomicBoolean

internal const val THEME_PROVIDER_URI = "content://com.android.thememanager.theme_provider"
internal const val THEME_PROVIDER_METHOD_REFRESH_ICONS = "hyperchanger_refresh_icons"

/**
 * Hooks `com.android.thememanager.service.ThemeProvider.call` to expose a privileged
 * icon hot-refresh trigger that runs Xiaomi Themes' icon configuration reload
 * (`ThemeResources.getSystem().resetIcons()` + `MiuiConfiguration.sendThemeConfigurationChangeMsg`)
 * without wiping HyperChanger's staged `customized_icons/` overrides and without broadcasting
 * `miui.intent.action.ACTION_THEME_CHANGED` (which wakes `miui.drm.ThemeReceiver` DRM validation
 * and can revert unsigned `/data/system/theme/icons` archives to the default theme).
 */
internal object ThemeManagerIconRefreshHook {
    private const val TAG = "HyperChangerIconRefresh"
    private const val THEME_PROVIDER_CLASS = "com.android.thememanager.service.ThemeProvider"
    private const val THEME_FLAG_ICONS = 0x8L
    private val installed = AtomicBoolean(false)

    fun install(
        module: XposedModule,
        hookDeoptimized: (Executable) -> HookBuilder,
        classLoader: ClassLoader,
    ) {
        if (!installed.compareAndSet(false, true)) return
        runCatching {
            val providerClass = classLoader.loadClass(THEME_PROVIDER_CLASS)
            val declaredFourArg = runCatching {
                providerClass.getDeclaredMethod(
                    "call",
                    String::class.java,
                    String::class.java,
                    String::class.java,
                    Bundle::class.java,
                )
            }.getOrNull()
            val declaredThreeArg = if (declaredFourArg == null) {
                runCatching {
                    providerClass.getDeclaredMethod(
                        "call",
                        String::class.java,
                        String::class.java,
                        Bundle::class.java,
                    )
                }.getOrNull()
            } else {
                null
            }
            val (callMethod, methodArgIndex, extrasArgIndex) = when {
                declaredFourArg != null -> Triple(declaredFourArg, 1, 3)
                declaredThreeArg != null -> Triple(declaredThreeArg, 0, 2)
                else -> Triple(
                    providerClass.getMethod(
                        "call",
                        String::class.java,
                        String::class.java,
                        String::class.java,
                        Bundle::class.java,
                    ),
                    1,
                    3,
                )
            }
            callMethod.isAccessible = true

            hookDeoptimized(callMethod)
                .setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("hyperchanger:thememanager-icon-hot-refresh")
                .intercept { chain ->
                    if (!providerClass.isInstance(chain.thisObject)) {
                        return@intercept chain.proceed()
                    }
                    val methodName = chain.getArg(methodArgIndex) as? String
                    if (methodName != THEME_PROVIDER_METHOD_REFRESH_ICONS) {
                        return@intercept chain.proceed()
                    }
                    val callingUid = Binder.getCallingUid()
                    if (!isAllowedCallerUid(callingUid)) {
                        HookModuleLogger.log(
                            module,
                            Log.WARN,
                            TAG,
                            "Rejected icon hot-refresh call from uid=$callingUid",
                        )
                        return@intercept chain.proceed()
                    }
                    val provider = chain.thisObject as? ContentProvider
                    val context = provider?.context?.applicationContext ?: provider?.context
                    val extras = chain.getArg(extrasArgIndex) as? Bundle
                    val allowCustomFlags = callingUid == Process.ROOT_UID || callingUid == Process.SYSTEM_UID
                    val flags = if (allowCustomFlags) {
                        extras?.getLong("flags", THEME_FLAG_ICONS)
                            ?.takeIf { it != 0L }
                            ?: THEME_FLAG_ICONS
                    } else {
                        THEME_FLAG_ICONS
                    }
                    performRefresh(module, classLoader, context, flags)
                }
        }.onFailure { error ->
            installed.set(false)
            HookModuleLogger.log(
                module,
                Log.WARN,
                TAG,
                "Could not install ThemeProvider icon hot-refresh hook",
                error,
            )
        }
    }

    private fun isAllowedCallerUid(uid: Int): Boolean =
        uid == Process.ROOT_UID || uid == Process.SYSTEM_UID || uid == Process.SHELL_UID

    private fun loadClass(classLoader: ClassLoader, name: String): Class<*> =
        runCatching { classLoader.loadClass(name) }.getOrElse { Class.forName(name) }

    private fun performRefresh(
        module: XposedModule,
        classLoader: ClassLoader,
        context: Context?,
        flags: Long,
    ): Bundle {
        val errors = ArrayList<String>(3)
        val resetIconsOk: Boolean
        val configMethod: String

        val token = Binder.clearCallingIdentity()
        try {
            ensureMiuiVersionFlag(classLoader, context, errors)
            resetIconsOk = resetSystemThemeIcons(classLoader, errors)
            configMethod = dispatchThemeConfigChange(classLoader, context, flags, errors)
        } finally {
            Binder.restoreCallingIdentity(token)
        }

        val ok = configMethod != "none"
        val result = Bundle().apply {
            putBoolean("ok", ok)
            putBoolean("reset_icons", resetIconsOk)
            putString("config_method", configMethod)
            putLong("flags", flags)
            if (errors.isNotEmpty()) {
                putString("error", errors.joinToString("; "))
            }
        }
        HookModuleLogger.log(
            module,
            if (ok) Log.INFO else Log.WARN,
            TAG,
            "System icon hot-refresh finished: ok=$ok resetIcons=$resetIconsOk config=$configMethod flags=0x${flags.toString(16)}" +
                if (errors.isNotEmpty()) " errors=${errors.joinToString("; ")}" else "",
        )
        return result
    }

    private fun ensureMiuiVersionFlag(classLoader: ClassLoader, context: Context?, errors: MutableList<String>) {
        if (context == null) return
        runCatching {
            loadClass(classLoader, "miui.content.res.IconCustomizer")
                .getMethod("ensureMiuiVersionFlagExist", Context::class.java)
                .invoke(null, context)
        }.onFailure { err ->
            errors += "ensureMiuiVersionFlagExist:${err.rootSummary()}"
        }
    }

    private fun resetSystemThemeIcons(classLoader: ClassLoader, errors: MutableList<String>): Boolean =
        runCatching {
            val sysResources = loadClass(classLoader, "miui.content.res.ThemeResources")
                .getMethod("getSystem")
                .invoke(null)
                ?: return false
            sysResources.javaClass.getMethod("resetIcons").invoke(sysResources)
            true
        }.onFailure { err ->
            errors += "resetIcons:${err.rootSummary()}"
        }.getOrDefault(false)

    private fun dispatchThemeConfigChange(
        classLoader: ClassLoader,
        context: Context?,
        flags: Long,
        errors: MutableList<String>,
    ): String {
        val primary = runCatching {
            loadClass(classLoader, "android.content.res.MiuiConfiguration")
                .getMethod("sendThemeConfigurationChangeMsg", java.lang.Long.TYPE)
                .invoke(null, flags)
        }
        if (primary.isSuccess) return "sendThemeConfigurationChangeMsg"
        errors += "sendThemeConfigurationChangeMsg:${primary.exceptionOrNull().rootSummary()}"

        val fallback = runCatching { updateGlobalThemeConfigurationFallback(classLoader, context, flags) }
        if (fallback.isSuccess) return "updatePersistentConfigurationWithAttribution"
        errors += "updatePersistentConfigurationWithAttribution:${fallback.exceptionOrNull().rootSummary()}"
        return "none"
    }

    private fun updateGlobalThemeConfigurationFallback(classLoader: ClassLoader, context: Context?, flags: Long) {
        val atmService = loadClass(classLoader, "android.app.ActivityTaskManager")
            .getMethod("getService")
            .invoke(null)
            ?: error("ActivityTaskManager.getService() returned null")
        val getGlobalConfig = loadClass(classLoader, "android.app.IActivityTaskManager")
            .getDeclaredMethod("getMiuiGlobalConfiguration")
            .apply { isAccessible = true }
        val config = getGlobalConfig.invoke(atmService) as? Configuration
            ?: error("getMiuiGlobalConfiguration() returned null")
        val extraConfigField = runCatching {
            Configuration::class.java.getField("extraConfig")
        }.getOrElse {
            Configuration::class.java.getDeclaredField("extraConfig")
        }.apply { isAccessible = true }
        val extraConfig = extraConfigField.get(config)
            ?: error("Configuration.extraConfig is null")
        extraConfig.javaClass
            .getMethod("updateTheme", java.lang.Long.TYPE)
            .invoke(extraConfig, flags)
        val amService = ActivityManager::class.java
            .getMethod("getService")
            .invoke(null)
            ?: error("ActivityManager.getService() returned null")
        val updateMethod = loadClass(classLoader, "android.app.IActivityManager")
            .getDeclaredMethod(
                "updatePersistentConfigurationWithAttribution",
                Configuration::class.java,
                String::class.java,
                String::class.java,
            ).apply { isAccessible = true }
        val attributionPkg = context?.packageName ?: "com.android.thememanager"
        updateMethod.invoke(amService, config, attributionPkg, null)
    }

    private fun Throwable?.rootSummary(): String {
        if (this == null) return "unknown"
        val cause = (this as? InvocationTargetException)?.targetException ?: this
        return "${cause.javaClass.simpleName}:${cause.message.orEmpty()}"
    }
}
