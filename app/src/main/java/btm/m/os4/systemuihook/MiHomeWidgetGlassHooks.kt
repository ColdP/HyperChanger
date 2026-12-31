// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.os4.systemuihook


import android.appwidget.AppWidgetManager
import android.content.SharedPreferences
import android.graphics.drawable.Drawable
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.RemoteViews
import java.util.Collections
import java.util.WeakHashMap
import io.github.libxposed.api.XposedInterface.ExceptionMode
import io.github.libxposed.api.XposedModule
import java.lang.reflect.Field
import java.util.concurrent.ConcurrentHashMap

/**
 * Removes Mi Home's runtime root `setBackgroundResource` action on RemoteViews
 * before they are pushed to the launcher host. The native desktop host paints
 * the glass backdrop on the root container (e.g. MISettings widgets whose root
 * XML background is #1a1a1b and never override it in mActions still render glass),
 * and Mi Home's `bnw` solid background action overwrote that glass background
 * after inflation. Stripping only that root background action leaves the desktop
 * glass drawable intact, so it also applies to the pure-native HyperOS4 tablet
 * launcher (where in-process desktop View hooks cannot run).
 */
internal const val KEY_WIDGET_MIHOME_GLASS = "widgets_v1_mihome_env_glass"

internal object MiHomeWidgetGlassHooks {
    private const val TAG = "HC-MiHomeGlass"
    private const val ROOT_BG_VIEW_ID = 0x01020000 // android.R.id.background
    private const val BG_IMAGE_VIEW_ID = 0x7f0b0e1c // R.id.bvi full-card background ImageView

    // Environment card layouts in Mi Home 11.11.x (middle 2x1 / small 1x1).
    private val TARGET_LAYOUTS = setOf(0x7f03082c, 0x7f03082f)
    private val ROOT_BG_METHODS = setOf(
        "setBackgroundResource",
        "setBackgroundDrawable",
        "setBackgroundColor",
        "setBackground",
        "setId",
    )

    @Volatile private var enabled = false
    @Volatile private var installed = false
    @Volatile private var paInstalled = false
    @Volatile private var paEnabled = true
    private val preDrawGuards = Collections.synchronizedMap(WeakHashMap<View, ViewTreeObserver.OnPreDrawListener>())
    // Exact, confirmed bvi / root-background instances. The old setVisibility hook walked up to
    // 12 ancestors and ran findViewById() (a full subtree search) on every matching call during
    // fling, saturating the PA main thread and also mis-firing on same-id views inside a shared
    // large container. Membership is established only by applyClean() on a verified Mi Home tree.
    private val knownBvi = Collections.synchronizedSet(Collections.newSetFromMap(WeakHashMap<View, Boolean>()))
    private val knownBgRoot = Collections.synchronizedSet(Collections.newSetFromMap(WeakHashMap<View, Boolean>()))
    private val bviOrigAlpha = Collections.synchronizedMap(WeakHashMap<View, Float>())
    private val bviOrigVis = Collections.synchronizedMap(WeakHashMap<View, Int>())
    private val actionsField: Field? by lazy {
        runCatching { RemoteViews::class.java.getDeclaredField("mActions").apply { isAccessible = true } }.getOrNull()
    }
    private val layoutIdField: Field? by lazy {
        runCatching { RemoteViews::class.java.getDeclaredField("mLayoutId").apply { isAccessible = true } }.getOrNull()
    }
    private val fieldCache = ConcurrentHashMap<Class<*>, MutableMap<String, Field>>()

    private fun findField(type: Class<*>, name: String): Field? {
        val cached = fieldCache[type]
        if (cached != null && cached.containsKey(name)) return cached[name]
        var c: Class<*>? = type
        while (c != null) {
            try {
                val f = c.getDeclaredField(name)
                f.isAccessible = true
                fieldCache.getOrPut(type) { ConcurrentHashMap() }[name] = f
                return f
            } catch (_: NoSuchFieldException) {
                c = c.superclass
            }
        }
        return null
    }

    private fun refresh(prefs: SharedPreferences) {
        val sub = prefs.getBoolean(KEY_WIDGET_MIHOME_GLASS, true)
        enabled = prefs.getBoolean(KEY_WIDGET_GLASS, false) && sub
        val wasPa = paEnabled
        paEnabled = sub
        // Switching the feature off must hand the bvi alpha/visibility back so a recycled view
        // cannot stay GONE/transparent after the user disables the glass.
        if (wasPa && !sub) restoreAllBvi()
    }

    fun install(module: XposedModule, loader: ClassLoader, prefs: SharedPreferences) {
        if (installed) return
        installed = true
        runCatching {
            refresh(prefs)
            prefs.registerOnSharedPreferenceChangeListener { _, key ->
                if (key == null || key.startsWith(WIDGET_SETTINGS_PREFIX)) refresh(prefs)
            }
            val methods = AppWidgetManager::class.java.declaredMethods.filter { m ->
                m.name == "updateAppWidget" &&
                    m.parameterTypes.any { it.name == "android.widget.RemoteViews" }
            }
            methods.forEach { m ->
                module.hook(m)
                    .setExceptionMode(ExceptionMode.PROTECTIVE)
                    .setId("mihome-glass:update:${m.parameterCount}")
                    .intercept { chain ->
                        if (enabled) {
                            chain.getArgs().forEach { arg ->
                                if (arg is RemoteViews) stripRootBg(arg)
                            }
                        }
                        chain.proceed()
                    }
            }
            android.util.Log.i(TAG, "installed overloads=${methods.size} enabled=$enabled loader=${loader.javaClass.simpleName}")
        }.onFailure {
            android.util.Log.e(TAG, "install failed", it)
        }
    }

    private fun stripRootBg(rv: RemoteViews) {
        runCatching {
            val actionsF = actionsField ?: return
            val actions = actionsF.get(rv) as? MutableList<Any> ?: return
            val lid = runCatching { layoutIdField?.getInt(rv) ?: -1 }.getOrDefault(-1)
            if (lid !in TARGET_LAYOUTS) return
            val toRemove = ArrayList<Any>(2)
            for (act in actions.toList()) {
                val cls = act.javaClass
                val idF = findField(cls, "mViewId")
                val methodF = findField(cls, "mMethodName") ?: continue
                if (idF == null) continue
                val viewId = idF.getInt(act)
                val methodName = methodF.get(act) as? String ?: continue
                if (viewId == ROOT_BG_VIEW_ID && methodName in ROOT_BG_METHODS) {
                    toRemove.add(act)
                } else if (viewId == BG_IMAGE_VIEW_ID && methodName == "setVisibility") {
                    // Mi Home sends setVisibility(VISIBLE) on full-bleed background ImageView
                    // `bvi` whose drawable `e9j` is a solid dark bitmap at night.
                    toRemove.add(act)
                }
            }
            if (toRemove.isNotEmpty()) actions.removeAll(toRemove)
            // Keep root FrameLayout background transparent and keep `bvi` hidden using
            // the exact action types Mi Home itself sends (setBackgroundResource and
            // setVisibility), both confirmed supported by native ViewWidgetCovert.
            rv.setInt(ROOT_BG_VIEW_ID, "setBackgroundResource", android.R.color.transparent)
            rv.setViewVisibility(BG_IMAGE_VIEW_ID, android.view.View.GONE)
            android.util.Log.i(TAG, "glass bg rewrite layoutId=0x${lid.toString(16)} removed=${toRemove.size} remain=${actions.size}")
        }
    }

    /**
     * Negative-one screen (`com.miui.personalassistant`) View-layer cleanup.
     *
     * Stripping mActions in Mi Home only affects freshly pushed RemoteViews; the assistant caches
     * and re-applies its own copy, and inflates `bvi` plus the root background drawable inside its
     * `WidgetHostView` where they sit on top of the host's glass blur. Here we clear those exact
     * two layers on the inflated Mi Home environment card itself (identified by `bvi` inside the
     * card), and keep them cleared on pre-draw / setVisibility so cached re-binds cannot bring the
     * black (or light-mode solid white) card background back.
     */
    fun installPersonalAssistant(module: XposedModule, prefs: SharedPreferences) {
        if (paInstalled) return
        paInstalled = true
        runCatching {
            refresh(prefs)
            prefs.registerOnSharedPreferenceChangeListener { _, key ->
                if (key == null || key.startsWith(WIDGET_SETTINGS_PREFIX)) refresh(prefs)
            }
            // 1) Right after RemoteViews.apply / reapply returns the view hierarchy.
            val rvMethods = RemoteViews::class.java.declaredMethods.filter { m ->
                m.name == "apply" || m.name == "reapply"
            }
            for (m in rvMethods) {
                runCatching {
                    module.hook(m)
                        .setExceptionMode(ExceptionMode.PROTECTIVE)
                        .setId("mihome-glass:pa-rv:${m.name}:${m.parameterCount}")
                        .intercept { chain ->
                            val result = chain.proceed()
                            if (paEnabled) {
                                runCatching {
                                    val v = (result as? View)
                                        ?: (chain.getArg(1) as? View)
                                    if (v != null) sanitizeMiHomeTree(v)
                                }
                            }
                            result
                        }
                }
            }
            // 2) RemoteViews re-setting visibility on bvi must not un-hide the background bitmap.
            val setVis = View::class.java.getMethod("setVisibility", Int::class.javaPrimitiveType)
            module.hook(setVis)
                .setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("mihome-glass:pa-bvi-vis")
                .intercept { chain ->
                    val target = chain.getArg(0) as? Int
                    val view = chain.thisObject as? View
                    if (paEnabled && target != View.GONE && view != null
                        && view.getId() == BG_IMAGE_VIEW_ID && knownBvi.contains(view)
                    ) {
                        return@intercept chain.proceedWith(view, arrayOf<Any>(View.GONE))
                    }
                    chain.proceed()
                }
            // 3) Root background rewrites on an already-identified Mi Home card root.
            val rootMethods = listOf(
                View::class.java.getMethod("setBackgroundResource", Int::class.javaPrimitiveType),
                View::class.java.getMethod("setBackgroundColor", Int::class.javaPrimitiveType),
            )
            for (rm in rootMethods) {
                module.hook(rm)
                    .setExceptionMode(ExceptionMode.PROTECTIVE)
                    .setId("mihome-glass:pa-rootbg:${rm.name}")
                    .intercept { chain ->
                        val view = chain.thisObject as? View
                        if (paEnabled && view != null && view.getId() == ROOT_BG_VIEW_ID
                            && knownBgRoot.contains(view)
                        ) {
                            runCatching { view.background = null }
                            return@intercept null
                        }
                        chain.proceed()
                    }
            }
            android.util.Log.i(TAG, "PA MiHome glass installed rvMethods=${rvMethods.size}")
        }.onFailure {
            android.util.Log.e(TAG, "PA install failed", it)
        }
    }

    private fun rememberBvi(bvi: View) {
        knownBvi.add(bvi)
        if (!bviOrigAlpha.containsKey(bvi)) {
            bviOrigAlpha[bvi] = bvi.alpha
            bviOrigVis[bvi] = bvi.visibility
        }
    }

    private fun restoreBvi(bvi: View) {
        bviOrigAlpha.remove(bvi)?.let { runCatching { bvi.alpha = it } }
        bviOrigVis.remove(bvi)?.let { runCatching { bvi.visibility = it } }
    }

    private fun restoreAllBvi() {
        val all = synchronized(knownBvi) { ArrayList(knownBvi) }
        for (bvi in all) restoreBvi(bvi)
        android.util.Log.i(TAG, "restoreAllBvi count=${all.size}")
    }

    private fun isMiHomeEnvTree(root: View): Boolean {
        if (root.findViewById<View>(BG_IMAGE_VIEW_ID) != null) return true
        val lid = runCatching {
            val field = findField(root.javaClass, "mLayoutId")
            field?.getInt(root) ?: -1
        }.getOrDefault(-1)
        return lid in TARGET_LAYOUTS
    }

    private fun sanitizeMiHomeTree(root: View) {
        if (!isMiHomeEnvTree(root)) return
        applyClean(root)
        if (preDrawGuards.containsKey(root)) return
        val vto = root.viewTreeObserver
        if (!vto.isAlive) return
        val listener = ViewTreeObserver.OnPreDrawListener {
            if (root.isAttachedToWindow) {
                applyClean(root)
                true
            } else {
                runCatching { root.viewTreeObserver.removeOnPreDrawListener(preDrawGuards[root]) }
                preDrawGuards.remove(root)
                false
            }
        }
        preDrawGuards[root] = listener
        vto.addOnPreDrawListener(listener)
    }

    private val cleanBviCache = Collections.synchronizedMap(WeakHashMap<View, View>())
    private val cleanBgRootCache = Collections.synchronizedMap(WeakHashMap<View, View>())

    private fun applyClean(root: View) {
        runCatching {
            if (!paEnabled) return
            var bvi = cleanBviCache[root]
            if (bvi == null || !bvi.isAttachedToWindow) {
                bvi = root.findViewById<View>(BG_IMAGE_VIEW_ID) ?: return
                cleanBviCache[root] = bvi
            }
            // Record identity and original alpha/visibility BEFORE mutating this frame.
            rememberBvi(bvi)
            var bgRoot = cleanBgRootCache[root]
            if (bgRoot == null || !bgRoot.isAttachedToWindow) {
                bgRoot = if (root.getId() == ROOT_BG_VIEW_ID) root
                    else (root.findViewById<View>(ROOT_BG_VIEW_ID) ?: root)
                cleanBgRootCache[root] = bgRoot
            }
            knownBgRoot.add(bgRoot)
            if (bgRoot.background != null) bgRoot.background = null
            if (bvi.background != null) bvi.background = null
            (bvi as? android.widget.ImageView)?.let { if (it.drawable != null) it.setImageDrawable(null) }
            if (bvi.visibility != View.GONE) bvi.visibility = View.GONE
            if (bvi.alpha != 0f) bvi.alpha = 0f
        }
    }


}
