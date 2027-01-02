// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.os4.systemuihook

import android.content.Context
import android.content.SharedPreferences
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import io.github.libxposed.api.XposedInterface.ExceptionMode
import java.lang.reflect.Method
import java.util.WeakHashMap

/**
 * Scales the live GL blur radius directly inside com.miui.miwallpaper so custom blur strength
 * preserves 100% of HyperOS's native AOD / wake / unlock blur animations instead of baking a
 * static blurred bitmap.
 */
internal class MiWallpaperBlurStrengthHooks(private val module: HyperSystemUiModule) {
    private val installed = mutableSetOf<Method>()
    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }
    private val blurRadii = WeakHashMap<Any, Pair<Float, Int>>()
    private val animators = WeakHashMap<Any, Boolean>()

    @Volatile private var observerRegistered = false
    @Volatile private var prefListenerRegistered = false
    @Volatile private var liveStrength = 100
    @Volatile private var strengthLoaded = false
    @Volatile private var updating = false
    private var observedContext: Context? = null
    private var prefListener: SharedPreferences.OnSharedPreferenceChangeListener? = null
    private var refreshMethod: Method? = null

    @Synchronized
    fun install(loader: ClassLoader, preferences: SharedPreferences) {
        if (!ModuleSafetyRuntime.allows(SafetySection.LOCKSCREEN)) return
        val programClass = runCatching {
            loader.loadClass("com.miui.miwallpaper.opengl.guass.BlurGlassAnimGLProgram")
        }.getOrNull() ?: return

        val setRadius = runCatching {
            programClass.getDeclaredMethod("setRadius", Float::class.javaPrimitiveType)
        }.getOrNull() ?: return

        val commonDraw = runCatching {
            programClass.getDeclaredMethod(
                "commonDraw",
                Boolean::class.javaPrimitiveType,
                Integer.TYPE,
                Boolean::class.javaPrimitiveType,
            )
        }.getOrNull()

        val contextField = resolveField(programClass, "mContext")

        if (!strengthLoaded) {
            liveStrength = preferences.getInt(LockscreenEditorSlider.WALLPAPER_BLUR.key, 100).coerceIn(0, 100)
        }

        fun effectiveStrength(context: Context?): Int {
            if (!preferences.getBoolean(KEY_WALLPAPER_BLUR_STRENGTH, false)) return 100
            if (context != null) ensureObservers(context, preferences)
            return liveStrength.coerceIn(0, 100)
        }

        bind(setRadius, "miwallpaper-blur-set-radius") { chain ->
            val target = chain.thisObject
            val ctx = target?.let { runCatching { contextField?.get(it) as? Context }.getOrNull() }
            val nativeRadius = chain.getArg(0) as Float
            val level = effectiveStrength(ctx)
            synchronized(blurRadii) {
                if (!updating && target != null) {
                    blurRadii[target] = nativeRadius to level
                }
            }
            val scaled = if (level == 100) nativeRadius else nativeRadius * level / 100f
            chain.proceed(arrayOf(scaled))
        }

        if (commonDraw != null) {
            bind(commonDraw, "miwallpaper-blur-common-draw") { chain ->
                val target = chain.thisObject
                val ctx = target?.let { runCatching { contextField?.get(it) as? Context }.getOrNull() }
                val level = effectiveStrength(ctx)
                if (target != null) {
                    runCatching {
                        synchronized(blurRadii) {
                            val last = blurRadii[target]
                            if (last != null && last.second != level) {
                                updating = true
                                try {
                                    setRadius.invoke(target, last.first)
                                    blurRadii[target] = last.first to level
                                } finally {
                                    updating = false
                                }
                            }
                        }
                    }
                }
                chain.proceed()
            }
        }

        // Track BlurGlassAnimatorProgram instances so live slider changes trigger an immediate redraw.
        runCatching {
            val animatorClass = loader.loadClass("com.miui.miwallpaper.opengl.guass.BlurGlassAnimatorProgram")
            refreshMethod = animatorClass.methods.firstOrNull {
                it.name == "refresh" && it.parameterCount == 0
            } ?: animatorClass.methods.firstOrNull {
                it.name == "refresh" && it.parameterCount == 1 && it.parameterTypes[0] == Boolean::class.javaPrimitiveType
            }
            for (ctor in animatorClass.declaredConstructors) {
                ctor.isAccessible = true
                module.hookDeoptimized(ctor)
                    .setExceptionMode(ExceptionMode.PROTECTIVE)
                    .setId("miwallpaper-blur-animator-ctor")
                    .intercept { chain ->
                        val result = chain.proceed()
                        chain.thisObject?.let { synchronized(animators) { animators[it] = true } }
                        result
                    }
            }
        }

        HookModuleLogger.log(module, ModuleLog.INFO, "MiWallpaperBlur", "Installed live MiWallpaper blur strength hooks")
    }

    private fun ensureObservers(context: Context, prefs: SharedPreferences) {
        val appContext = context.applicationContext ?: context
        if (observedContext == null) {
            observedContext = appContext
        }
        if (!strengthLoaded) {
            liveStrength = LockscreenEditorSlider.WALLPAPER_BLUR.read(appContext, prefs)
            strengthLoaded = true
        }
        if (!observerRegistered) {
            synchronized(this) {
                if (!observerRegistered) {
                    runCatching {
                        val observer = object : ContentObserver(mainHandler) {
                            override fun onChange(selfChange: Boolean) {
                                liveStrength = LockscreenEditorSlider.WALLPAPER_BLUR.read(appContext, prefs)
                                strengthLoaded = true
                                requestLiveRedraw()
                            }
                        }
                        appContext.contentResolver.registerContentObserver(
                            Settings.System.getUriFor(LockscreenEditorSlider.WALLPAPER_BLUR.key),
                            false,
                            observer,
                        )
                        observerRegistered = true
                    }
                }
            }
        }
        if (!prefListenerRegistered) {
            synchronized(this) {
                if (!prefListenerRegistered) {
                    val watched = setOf(KEY_WALLPAPER_BLUR_STRENGTH, LockscreenEditorSlider.WALLPAPER_BLUR.key)
                    val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
                        if (key !in watched) return@OnSharedPreferenceChangeListener
                        val ctx = observedContext ?: return@OnSharedPreferenceChangeListener
                        mainHandler.post {
                            liveStrength = LockscreenEditorSlider.WALLPAPER_BLUR.read(ctx, prefs)
                            strengthLoaded = true
                            requestLiveRedraw()
                        }
                    }
                    prefListener = listener
                    runCatching {
                        prefs.registerOnSharedPreferenceChangeListener(listener)
                        prefListenerRegistered = true
                    }
                }
            }
        }
    }

    private fun requestLiveRedraw() {
        val method = refreshMethod ?: return
        val targets = synchronized(animators) { animators.keys.toList() }
        for (animator in targets) {
            runCatching {
                if (method.parameterCount == 0) method.invoke(animator)
                else method.invoke(animator, false)
            }
        }
    }

    private fun bind(method: Method, id: String, action: (io.github.libxposed.api.XposedInterface.Chain) -> Any?) {
        if (method in installed) return
        method.isAccessible = true
        module.hookDeoptimized(method)
            .setExceptionMode(ExceptionMode.PROTECTIVE)
            .setId(id)
            .intercept { action(it) }
        installed.add(method)
    }

    private fun resolveField(cls: Class<*>, name: String): java.lang.reflect.Field? {
        var cur: Class<*>? = cls
        while (cur != null && cur != Any::class.java) {
            val found = runCatching { cur.getDeclaredField(name).apply { isAccessible = true } }.getOrNull()
            if (found != null) return found
            cur = cur.superclass
        }
        return null
    }
}
