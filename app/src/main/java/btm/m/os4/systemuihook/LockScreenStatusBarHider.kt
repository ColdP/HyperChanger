// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.os4.systemuihook

import android.app.KeyguardManager
import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.View
import io.github.libxposed.api.XposedInterface
import java.util.Locale
import java.util.WeakHashMap

/**
 * 锁屏（Keyguard）隐藏状态栏。移植自 io.github.hkgsb「锁屏隐藏状态栏 1.0」。
 *
 * 原理：hook View#onAttachedToWindow / setAlpha / setVisibility 记录锁屏状态栏 View，
 * 主线程 400ms 轮询 KeyguardManager.isKeyguardLocked()；锁屏时把目标 View 的 alpha 置 0，
 * 解锁后还原原 alpha。开关：KEY_LOCKSCREEN_HIDE_STATUS_BAR（OverlayAnimSettings.kt），即时生效。
 */
internal object LockScreenStatusBarHider {
    private const val TAG = "HyperChanger-LockSB"
    private const val TICK_MS = 400L
    private const val ID_PREFIX = "hyperchanger:lockscreen-hide-statusbar:"

    private val targets = ArrayList<View>()
    private val classCache = HashMap<String, Boolean>()
    private val savedAlpha = WeakHashMap<View, Float>()
    private val hideLogged = WeakHashMap<View, Boolean>()

    @Volatile private var installed = false
    @Volatile private var locked = false
    @Volatile private var reentrant = false
    private var prefs: SharedPreferences? = null
    private var keyguardManager: KeyguardManager? = null
    private var appContext: Context? = null

    fun install(module: XposedInterface, preferences: SharedPreferences) {
        if (installed) return
        installed = true
        prefs = preferences
        try {
            hookViews(module)
        } catch (t: Throwable) {
            Log.w(TAG, "install hooks failed", t)
        }
        val handler = Handler(Looper.getMainLooper())
        handler.postDelayed(object : Runnable {
            override fun run() {
                try {
                    tick()
                } catch (t: Throwable) {
                    Log.w(TAG, "tick failed", t)
                }
                handler.postDelayed(this, TICK_MS)
            }
        }, TICK_MS)
        Log.i(TAG, "installed")
    }

    private fun hookViews(module: XposedInterface) {
        module.hook(View::class.java.getDeclaredMethod("onAttachedToWindow"))
            .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
            .setId(ID_PREFIX + "attach")
            .intercept { chain ->
                val result = chain.proceed()
                try {
                    (chain.thisObject as? View)?.let { onViewAttached(it) }
                } catch (t: Throwable) {
                    Log.w(TAG, "onAttached failed", t)
                }
                result
            }
        module.hook(View::class.java.getDeclaredMethod("setAlpha", Float::class.javaPrimitiveType))
            .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
            .setId(ID_PREFIX + "alpha")
            .intercept { chain ->
                val result = chain.proceed()
                try {
                    val v = chain.thisObject as? View
                    if (v != null && isActiveAndLocked() && isKnownTarget(v)) hide(v)
                } catch (t: Throwable) {
                }
                result
            }
        module.hook(View::class.java.getDeclaredMethod("setVisibility", Int::class.javaPrimitiveType))
            .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
            .setId(ID_PREFIX + "visibility")
            .intercept { chain ->
                val result = chain.proceed()
                try {
                    val v = chain.thisObject as? View
                    if (v != null && isActiveAndLocked() && isKnownTarget(v)) hide(v)
                } catch (t: Throwable) {
                }
                result
            }
    }

    private fun enabled(): Boolean =
        prefs?.getBoolean(KEY_LOCKSCREEN_HIDE_STATUS_BAR, false) == true

    private fun isActiveAndLocked(): Boolean = locked && enabled()

    private fun onViewAttached(view: View) {
        if (appContext == null) {
            val ctx = view.context.applicationContext ?: view.context
            if (ctx != null) {
                appContext = ctx
                if (keyguardManager == null) {
                    keyguardManager = ctx.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
                }
            }
        }
        if (isTarget(view)) {
            rememberTarget(view)
            if (isActiveAndLocked()) hide(view)
        }
    }

    private fun tick() {
        if (!enabled()) {
            if (locked || savedAlpha.isNotEmpty()) {
                locked = false
                hideLogged.clear()
                restoreAll()
            }
            return
        }
        if (keyguardManager == null) {
            val ctx = appContext
            if (ctx != null) {
                keyguardManager = ctx.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
            }
        }
        var nowLocked = false
        try {
            nowLocked = keyguardManager?.isKeyguardLocked == true
        } catch (t: Throwable) {
        }
        if (nowLocked == locked) {
            if (nowLocked) hideAll()
            return
        }
        locked = nowLocked
        hideLogged.clear()
        if (nowLocked) hideAll() else restoreAll()
    }

    private fun hideAll() {
        for (v in ArrayList(targets)) hide(v)
    }

    private fun hide(view: View) {
        if (reentrant) return
        val alpha = view.alpha
        if (alpha == 0f) return
        synchronized(savedAlpha) {
            if (!savedAlpha.containsKey(view)) savedAlpha[view] = alpha
        }
        reentrant = true
        try {
            view.alpha = 0f
        } finally {
            reentrant = false
        }
        synchronized(hideLogged) {
            if (hideLogged.put(view, true) == null) Log.i(TAG, "hide " + describe(view))
        }
    }

    private fun restoreAll() {
        val views: List<View>
        synchronized(savedAlpha) {
            if (savedAlpha.isEmpty()) return
            views = ArrayList(savedAlpha.keys)
        }
        reentrant = true
        try {
            for (view in views) {
                val saved: Float?
                synchronized(savedAlpha) { saved = savedAlpha.remove(view) }
                if (view != null && saved != null && view.alpha != saved) {
                    view.alpha = saved
                    Log.i(TAG, "restore " + describe(view))
                }
            }
        } finally {
            reentrant = false
        }
    }

    private fun isTarget(view: View): Boolean {
        val name = view.javaClass.name
        val cached: Boolean?
        synchronized(classCache) { cached = classCache[name] }
        var match: Boolean
        if (cached != null) {
            match = cached
        } else {
            match = matchesStatusBarClass(name)
            synchronized(classCache) { classCache[name] = match }
        }
        if (match) return true
        val id = view.id
        return id != -1 && matchesStatusBarId(view, id)
    }

    private fun matchesStatusBarClass(name: String): Boolean {
        val lower = name.lowercase(Locale.ROOT)
        return lower.contains("keyguardstatusbar") || lower.endsWith("statusbarview")
    }

    private fun matchesStatusBarId(view: View, id: Int): Boolean {
        val name = resourceName(view, id) ?: return false
        val lower = name.lowercase(Locale.ROOT)
        if (lower.contains("keyguard") && (lower.contains("status") || lower.contains("bar"))) {
            return true
        }
        return "status_bar" == lower || "miui_status_bar" == lower
    }

    private fun isKnownTarget(view: View): Boolean {
        for (i in targets.size - 1 downTo 0) {
            if (targets[i] === view) return true
            if (targets[i] == null) targets.removeAt(i)
        }
        return false
    }

    private fun rememberTarget(view: View) {
        for (i in targets.size - 1 downTo 0) {
            val item = targets[i]
            if (item == null) {
                targets.removeAt(i)
            } else if (item === view) {
                return
            }
        }
        targets.add(view)
        Log.i(TAG, "target " + describe(view))
    }

    private fun describe(view: View): String =
        view.javaClass.simpleName + "#" + (resourceName(view, view.id) ?: "-")

    private fun resourceName(view: View, id: Int): String? {
        if (id == -1) return null
        return try {
            view.resources.getResourceEntryName(id)
        } catch (t: Throwable) {
            null
        }
    }
}
