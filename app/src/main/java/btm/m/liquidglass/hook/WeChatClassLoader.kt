package btm.m.liquidglass.hook

import android.app.Application
import android.app.Instrumentation
import android.content.Context
import android.util.Log
import btm.m.os4.systemuihook.HookModuleLogger
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import java.util.Collections
import java.util.IdentityHashMap

/**
 * Defers WeChat ClassLoader-bound hooks until after Application.attachBaseContext completes.
 *
 * WeChat's TinkerApplication loads hotfix DEXes inside attachBaseContext and replaces
 * LoadedApk.mClassLoader with a DelegateLastClassLoader (API 31+) or TinkerClassLoader.
 * Google Play builds similarly swap the ClassLoader via ObbClassLoader during attachBaseContext.
 * Hooking classes resolved from onPackageLoaded's defaultClassLoader binds to the pre-patch
 * Class objects, which stop being used once a Tinker patch is downloaded and active.
 */
internal object WeChatClassLoader {
    private const val TAG = "WeChatClassLoader"
    private val lock = Any()
    private val callbacks = mutableListOf<(ClassLoader) -> Unit>()
    private val dispatched = Collections.newSetFromMap(IdentityHashMap<ClassLoader, Boolean>())
    private var hooksInstalled = false

    fun onActiveClassLoader(
        module: XposedModule,
        fallbackLoader: ClassLoader,
        callback: (ClassLoader) -> Unit,
    ) {
        val existingLoaders: List<ClassLoader>
        val shouldInstallHooks: Boolean
        synchronized(lock) {
            callbacks.add(callback)
            existingLoaders = dispatched.toList()
            shouldInstallHooks = !hooksInstalled
            if (shouldInstallHooks) hooksInstalled = true
        }
        existingLoaders.forEach { invokeSafely(module, callback, it) }

        if (shouldInstallHooks) {
            val attachedHook = hookApplicationAttach(module)
            val onCreateHook = hookCallApplicationOnCreate(module)
            if (!attachedHook && !onCreateHook) {
                HookModuleLogger.log(
                    module, Log.WARN, TAG,
                    "Lifecycle hooks unavailable; falling back to package defaultClassLoader",
                )
                dispatch(module, fallbackLoader)
                return
            }
        }

        // If Application was already attached before onPackageLoaded ran, dispatch immediately.
        currentWeChatApplication()?.let { app ->
            resolveActiveLoader(app)?.let { dispatch(module, it) }
        }
    }

    private fun hookApplicationAttach(module: XposedModule): Boolean = runCatching {
        val attach = Application::class.java.getDeclaredMethod("attach", Context::class.java)
            .apply { isAccessible = true }
        module.hook(attach)
            .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
            .setId("wechat-classloader:application-attach")
            .intercept { chain ->
                val result = chain.proceed()
                val app = chain.thisObject as? Application
                if (app != null && isWeChatApplication(app)) {
                    val context = chain.getArg(0) as? Context
                    val loader = resolveActiveLoader(app, context)
                    if (loader != null) dispatch(module, loader)
                }
                result
            }
        true
    }.onFailure {
        HookModuleLogger.log(module, Log.WARN, TAG, "Application.attach hook unavailable", it)
    }.getOrDefault(false)

    private fun hookCallApplicationOnCreate(module: XposedModule): Boolean = runCatching {
        val onCreate = Instrumentation::class.java.getDeclaredMethod(
            "callApplicationOnCreate",
            Application::class.java,
        ).apply { isAccessible = true }
        module.hook(onCreate)
            .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
            .setId("wechat-classloader:call-application-on-create")
            .intercept { chain ->
                val app = chain.getArg(0) as? Application
                if (app != null && isWeChatApplication(app)) {
                    val loader = resolveActiveLoader(app)
                    if (loader != null) dispatch(module, loader)
                }
                chain.proceed()
            }
        true
    }.onFailure {
        HookModuleLogger.log(module, Log.WARN, TAG, "Instrumentation.callApplicationOnCreate hook unavailable", it)
    }.getOrDefault(false)

    private fun dispatch(module: XposedModule, loader: ClassLoader) {
        val targets: List<(ClassLoader) -> Unit>
        synchronized(lock) {
            if (!dispatched.add(loader)) return
            targets = callbacks.toList()
        }
        HookModuleLogger.log(
            module, Log.INFO, TAG,
            "Active WeChat ClassLoader ready: ${loader.javaClass.name}",
        )
        targets.forEach { invokeSafely(module, it, loader) }
    }

    private fun invokeSafely(module: XposedModule, callback: (ClassLoader) -> Unit, loader: ClassLoader) {
        runCatching { callback(loader) }.onFailure {
            HookModuleLogger.log(module, Log.WARN, TAG, "WeChat ClassLoader callback failed", it)
        }
    }

    private fun isWeChatApplication(app: Application): Boolean =
        runCatching { app.packageName == WeChatNavigation.PACKAGE }.getOrDefault(false)

    private fun resolveActiveLoader(app: Application, context: Context? = null): ClassLoader? =
        runCatching { app.classLoader }.getOrNull()
            ?: runCatching { context?.classLoader }.getOrNull()
            ?: runCatching { app.baseContext?.classLoader }.getOrNull()
            ?: Thread.currentThread().contextClassLoader

    private fun currentWeChatApplication(): Application? = runCatching {
        val app = Class.forName("android.app.ActivityThread")
            .getMethod("currentApplication")
            .invoke(null) as? Application
        app?.takeIf(::isWeChatApplication)
    }.getOrNull()
}
