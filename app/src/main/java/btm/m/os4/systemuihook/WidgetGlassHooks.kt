// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.os4.systemuihook

import android.content.SharedPreferences
import android.graphics.Color
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.ImageView
import io.github.libxposed.api.XposedInterface.ExceptionMode
import io.github.libxposed.api.XposedInterface.HookBuilder
import io.github.libxposed.api.XposedModule
import java.lang.reflect.Executable
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.Collections
import java.util.WeakHashMap

/** Personal Assistant widget surfaces only; disabled by default. */
internal class WidgetGlassHooks(
    private val module: XposedModule,
    private val hookDeoptimized: (Executable) -> HookBuilder,
    private val logTag: String,
) {
    private var installed = false
    private val recipes = Collections.synchronizedMap(WeakHashMap<View, SoftGlassRecipeCache>())
    private var widgetTypes: List<Class<*>> = emptyList()
    private var layerOwner: Field? = null
    private var layerRoot: Method? = null
    private var rootManager: Method? = null
    private val reflectedWrite = ThreadLocal<View>()
    private var global: SoftGlassRuntimeSettings? = null
    @Volatile private var settings = WidgetGlassSettings()
    @Volatile private var androidGlass = false
    private var listener: SharedPreferences.OnSharedPreferenceChangeListener? = null
    @Volatile private var prefsRef: SharedPreferences? = null
    @Volatile private var samplerUpdate: java.lang.reflect.Method? = null
    @Volatile private var glassTagId = 0
    private val hostGuards = java.util.Collections.synchronizedMap(java.util.WeakHashMap<View, ViewTreeObserver.OnPreDrawListener>())
    private val hookedBlurClasses = java.util.Collections.synchronizedSet(mutableSetOf<Class<*>>())
    private val targetCache = java.util.Collections.synchronizedMap(java.util.WeakHashMap<View, String?>())
    private val targetMissAt = java.util.Collections.synchronizedMap(java.util.WeakHashMap<View, Long>())
    private val entryNameCache = java.util.Collections.synchronizedMap(java.util.WeakHashMap<View, String>())
    private val kickedHosts = java.util.Collections.synchronizedMap(java.util.WeakHashMap<View, Boolean>())
    private val lastKickMs = java.util.Collections.synchronizedMap(java.util.WeakHashMap<View, Long>())
    private val backdropLogged = java.util.Collections.synchronizedSet(mutableSetOf<String>())
    private val kickTimes = java.util.Collections.synchronizedMap(java.util.WeakHashMap<View, Long>())
    private val kickCounts = java.util.Collections.synchronizedMap(java.util.WeakHashMap<View, Int>())
    // The Express card subtree scan is expensive; run it at most every few frames on
    // pre-draw. A fresh RemoteViews apply/update always force-cleans immediately.
    private val lastCleanMs = java.util.Collections.synchronizedMap(java.util.WeakHashMap<View, Long>())
    private val cleanThrottleMs = 120L
    // Alpha we forced to 0f while stripping opaque backdrops, keyed by the view and grouped per
    // host. AppWidgetHostView / RemoteViews trees are recycled and re-bound; a reused ImageView
    // that is not explicitly re-alpha'd would otherwise stay transparent (icons / whole cards fade
    // out) until the Personal Assistant process is restarted.
    private val hiddenAlpha = java.util.Collections.synchronizedMap(java.util.WeakHashMap<View, Float>())
    private val hostHiddenViews = java.util.Collections.synchronizedMap(java.util.WeakHashMap<View, MutableSet<View>>())
    private val hiddenLogged = java.util.Collections.synchronizedSet(mutableSetOf<String>())

    fun install(loader: ClassLoader, preferences: SharedPreferences) {
        if (installed || !ModuleSafetyRuntime.allows(SafetySection.GLASS)) return
        val initial = readWidgetGlassSettings(preferences)
        androidGlass = readWidgetSettings(preferences).androidGlass
        if (!initial.glass.enabled && !androidGlass) return
        widgetTypes = listOf(
            "com.miui.personalassistant.core.view.WidgetHostView",
            "com.miui.personalassistant.core.view.MaMlHostView",
            "com.miui.personalassistant.core.blur.BlurPresentDrawView",
            "com.miui.personalassistant.service.servicedelivery.ServiceDeliveryWidgetCard",
        ).mapNotNull {
            runCatching { loader.loadClass(it) }.getOrNull()
        }
        if (widgetTypes.isEmpty()) return
        installed = true
        settings = initial
        prefsRef = preferences
        global = SoftGlassRuntimeSettings(preferences)
        listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == null || key.startsWith(ASSISTANT_WIDGET_GLASS_PREFIX)) settings = readWidgetGlassSettings(preferences)
            if (key == null || key == KEY_WIDGET_GLASS) androidGlass = readWidgetSettings(preferences).androidGlass
            // Switching glass off must hand forced alphas back immediately instead of
            // waiting for each recycled host to be rebound or the PA process restarted.
            if (!enabledForTarget()) restoreAllHostsAlpha()
        }.also(preferences::registerOnSharedPreferenceChangeListener)
        installMamlWriter(loader)
        installWidgetSampling(loader)
        installBackdropCleaner(loader)
        runCatching {
            hookDeoptimized(View::class.java.getMethod("setMiGlass", FloatArray::class.java))
                .setExceptionMode(ExceptionMode.PROTECTIVE).setId("widget-glass:assistant:recipe").intercept { chain ->
                    val view = chain.thisObject as? View ?: return@intercept chain.proceed()
                    val input = chain.getArg(0) as? FloatArray ?: return@intercept chain.proceed()
                    val local = settings
                    if (reflectedWrite.get() === view || !local.glass.enabled || !isWidgetSurface(view) || !hasSoftGlassRecipe(input)) return@intercept chain.proceed()
                    chain.proceedWith(view, arrayOf(tuneRecipe(view, input, local)))
                }
        }.onFailure { log("Personal Assistant widget glass API unavailable", it) }
        runCatching {
            hookDeoptimized(View::class.java.getMethod("setMiGlassBlurRadius", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType))
                .setExceptionMode(ExceptionMode.PROTECTIVE).setId("widget-glass:assistant:blur").intercept { chain ->
                    val view = chain.thisObject as? View ?: return@intercept chain.proceed()
                    val local = settings
                    if (reflectedWrite.get() === view || !local.glass.enabled || !isWidgetSurface(view)) return@intercept chain.proceed()
                    val glass = resolveWidgetGlass(local, global?.settings ?: SoftGlassSettings())
                    chain.proceedWith(view, arrayOf(
                        softGlassBlur(chain.getArg(0) as Int, glass.refractionBlur),
                        softGlassBlur(chain.getArg(1) as Int, glass.refractionBlur),
                    ))
                }
        }.onFailure { log("Personal Assistant widget glass blur API unavailable", it) }
    }

    /** The host normally registers this sampler only inside StackLoopView.
     * Ordinary widgets already call this helper during material refresh, but it
     * returns before enabling sampling unless the stack-only tag is present.
     * Register the same native path; retain its blur/style/device checks and its
     * MAML forwarding instead of painting another glass layer over the content.
     */
    private fun installWidgetSampling(loader: ClassLoader) {
        runCatching {
            val maml = loader.loadClass("com.miui.personalassistant.core.view.MaMlHostView")
            // WidgetBackgroundBlurManager observer moved from a6.l to a6.k in 25.41.89.
            val observer = maml.interfaces.single { type ->
                type.methods.any { it.name == "needBackgroundBlur" && it.parameterCount == 0 }
            }
            val needsBackground = observer.getMethod("needBackgroundBlur")
            val isContainer = observer.getMethod("isBlurContainer")
            val supportsBackground = observer.getMethod("supportWidgetBackgroundBlur")
            // Newer builds inline the tag ID and omit R$id from DEX.
            val tagName = "pa_tag_widget_container_glass_registered"
            var registeredTag = runCatching {
                loader.loadClass("com.miui.personalassistant.R\$id").getField(tagName).getInt(null)
            }.getOrDefault(0)
            val helper = listOf("p", "q", "o", "n", "m", "l").firstNotNullOfOrNull { name ->
                runCatching {
                    val type = loader.loadClass("com.miui.personalassistant.homepage.utils.$name")
                    val token = type.getDeclaredMethod("c")
                    val update = type.getDeclaredMethod("d", View::class.java)
                    check(token.returnType.name == "miuix.theme.token.a")
                    check(Modifier.isStatic(update.modifiers) && update.returnType == Void.TYPE)
                    update
                }.getOrNull()
            } ?: error("Widget GlassEffectUtil sampler signature not found")
            samplerUpdate = helper
            hookDeoptimized(helper).setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("widget-glass:assistant:sampling").intercept { chain ->
                    val view = chain.getArg(0) as? View
                    val androidHost = view != null && view.javaClass.name == "com.miui.personalassistant.core.view.WidgetHostView"
                    if ((settings.glass.enabled || (androidGlass && androidHost)) && view != null && widgetTypes.any { it.isInstance(view) } && observer.isInstance(view)) {
                        // MAML can own GlassConfig while supportBackgroundBlur is
                        // false. Its native helper only forwards to existing configs.
                        val eligible = runCatching {
                            needsBackground.invoke(view) == true && isContainer.invoke(view) == false &&
                                (maml.isInstance(view) || supportsBackground.invoke(view) == true)
                        }.getOrDefault(false)
                        if (eligible) {
                            if (registeredTag == 0) {
                                registeredTag = view.resources.getIdentifier(tagName, "id", "com.miui.personalassistant")
                            }
                            if (registeredTag != 0) view.setTag(registeredTag, true)
                        }
                    }
                    chain.proceed()
                }
        }.onFailure { log("Personal Assistant widget glass sampling unavailable", it) }
    }

    /** MAML owns its layer material independently of WidgetBackgroundBlurManager.
     * Intercept before reflection as well as at View, without modifying config fields
     * or requesting extra updates. The View hook must not tune this write again.
     */
    private fun installMamlWriter(loader: ClassLoader) {
        runCatching {
            val layer = loader.loadClass("com.miui.maml.elements.LayerScreenElement")
            val view = loader.loadClass("com.miui.maml.elements.LayerScreenElement\$LayerView")
            layerOwner = view.declaredFields.single { layer.isAssignableFrom(it.type) }.apply { isAccessible = true }
            layerRoot = layer.getMethod("getRoot")
            rootManager = loader.loadClass("com.miui.maml.ScreenElementRoot").getMethod("getViewManager")
            val method = loader.loadClass("com.miui.maml.util.ReflectionHelper").getDeclaredMethod(
                "callObjectMethod", Any::class.java, String::class.java,
                emptyArray<Class<*>>().javaClass, Array<Any>::class.java,
            )
            hookDeoptimized(method).setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("widget-glass:assistant:maml-writer").intercept { chain ->
                    val target = chain.getArg(0) as? View ?: return@intercept chain.proceed()
                    val name = chain.getArg(1) as? String ?: return@intercept chain.proceed()
                    if (name != "setMiGlass" && name != "setMiGlassBlurRadius") return@intercept chain.proceed()
                    val local = settings
                    if (!local.glass.enabled || !isWidgetSurface(target)) return@intercept chain.proceed()
                    val args = chain.getArg(3) as? Array<*> ?: return@intercept chain.proceed()
                    val tuned = when (name) {
                        "setMiGlass" -> {
                            val input = args.singleOrNull() as? FloatArray ?: return@intercept chain.proceed()
                            if (!hasSoftGlassRecipe(input)) return@intercept chain.proceed()
                            arrayOf<Any>(tuneRecipe(target, input, local))
                        }
                        else -> {
                            if (args.size != 2 || args[0] !is Int || args[1] !is Int) return@intercept chain.proceed()
                            val glass = resolveWidgetGlass(local, global?.settings ?: SoftGlassSettings())
                            arrayOf<Any>(softGlassBlur(args[0] as Int, glass.refractionBlur), softGlassBlur(args[1] as Int, glass.refractionBlur))
                        }
                    }
                    val previous = reflectedWrite.get()
                    reflectedWrite.set(target)
                    try {
                        chain.proceed(arrayOf(target, name, chain.getArg(2), tuned))
                    } finally {
                        if (previous == null) reflectedWrite.remove() else reflectedWrite.set(previous)
                    }
                }
        }.onFailure { log("Personal Assistant MAML widget glass writer unavailable", it) }
    }

    /**
     * Ordinary AppWidgetHostView cards (Mi Home environment, Express, Screen Time) draw their own
     * opaque white/black backdrop inside RemoteViews. Strip only those inner layers (never the
     * host's blur/glass views), keep the stack-only sampling tag registered on the host, and
     * allow needBackgroundBlur/supportWidgetBackgroundBlur so PA's native glass renders through.
     */
    private fun installBackdropCleaner(loader: ClassLoader) {
        runCatching {
            val rvMethods = android.widget.RemoteViews::class.java.declaredMethods.filter {
                it.name == "apply" || it.name == "reapply"
            }
            for (m in rvMethods) {
                runCatching {
                    hookDeoptimized(m).setExceptionMode(ExceptionMode.PROTECTIVE)
                        .setId("widget-glass:backdrop:${m.name}:${m.parameterTypes.size}")
                        .intercept { chain ->
                            val res = chain.proceed()
                            if (settings.glass.enabled || androidGlass) {
                                runCatching {
                                    val v = (res as? View) ?: (chain.getArg(1) as? View)
                                    if (v != null) attachBackdropsIn(v)
                                }
                            }
                            res
                        }
                }
            }
            val upd = android.appwidget.AppWidgetHostView::class.java.getMethod(
                "updateAppWidget", android.widget.RemoteViews::class.java
            )
            runCatching {
                hookDeoptimized(upd).setExceptionMode(ExceptionMode.PROTECTIVE)
                    .setId("widget-glass:backdrop:updateAppWidget")
                    .intercept { chain ->
                        val res = chain.proceed()
                        if (settings.glass.enabled || androidGlass) {
                            (chain.thisObject as? View)?.let { h -> runCatching { attachBackdropsIn(h) } }
                        }
                        res
                    }
            }
            android.util.Log.i("WidgetGlass", "backdrop cleaner installed rv=${rvMethods.size}")
        }.onFailure { log("Widget glass backdrop cleaner unavailable", it) }
    }

    private fun enabledForTarget(): Boolean = settings.glass.enabled || androidGlass

    private fun targetKindOf(host: View): String? {
        // Positive matches are cached forever. Negative ones get a short TTL: children may still
        // be inflating, but recomputing (Binder getAppWidgetInfo + findViewById walks) every
        // pre-draw frame for every non-target host saturated the PA main thread during swipes.
        targetCache[host]?.let {
            if (it != "NONE") return it
            if (android.os.SystemClock.uptimeMillis() - (targetMissAt[host] ?: 0L) < 2000L) return null
        }
        val kind = runCatching {
            val id = host.javaClass.getMethod("getAppWidgetId").invoke(host) as Int
            val info = android.appwidget.AppWidgetManager.getInstance(host.context).getAppWidgetInfo(id)
            val pkg = info?.provider?.packageName ?: return null
            when (pkg) {
                "com.xiaomi.smarthome" -> {
                    if (prefsRef?.getBoolean("widgets_v1_mihome_env_glass", true) == false) null else "MIHOME"
                }
                "com.xiaomi.misettings" -> "TIME"
                "com.miui.personalassistant" -> {
                    val provCls = info.provider?.className.orEmpty()
                    val r1 = host.resources.getIdentifier("express_42_empty_container", "id", "com.miui.personalassistant")
                    val r2 = host.resources.getIdentifier("express_image_view_bg", "id", "com.miui.personalassistant")
                    val hasExp = (r1 != 0 && host.findViewById<View>(r1) != null) || (r2 != 0 && host.findViewById<View>(r2) != null)
                    if (hasExp || provCls.contains("ExpressWidgetProvider")) "EXPRESS" else null
                }
                else -> null
            }
        }.getOrNull()
        if (kind != null) {
            targetCache[host] = kind
            targetMissAt.remove(host)
            android.util.Log.i("WidgetGlass", "backdrop target kind=" + kind + " cls=" + host.javaClass.name + " bg=" + host.background?.javaClass?.name)
        } else {
            targetCache[host] = "NONE"
            targetMissAt[host] = android.os.SystemClock.uptimeMillis()
        }
        return kind
    }

    private fun isBlurLayer(v: View): Boolean {
        val n = v.javaClass.name.lowercase()
        return n.contains("blur") || n.contains("glass") || n.contains("layerview")
    }

    private fun ensureBlurHooks(host: View) {
        val cls = host.javaClass
        if (!hookedBlurClasses.add(cls)) return
        runCatching {
            val m = cls.getMethod("needBackgroundBlur")
            hookDeoptimized(m).setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("widget-glass:needblur:${cls.name}")
                .intercept { chain ->
                    if (enabledForTarget() && targetKindOf(chain.thisObject as View) != null) true
                    else chain.proceed()
                }
        }
        runCatching {
            val m = cls.getMethod("supportWidgetBackgroundBlur")
            hookDeoptimized(m).setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("widget-glass:supblur:${cls.name}")
                .intercept { chain ->
                    if (enabledForTarget() && targetKindOf(chain.thisObject as View) != null) true
                    else chain.proceed()
                }
        }
    }

    private fun attachBackdropsIn(root: View) {
        // RemoteViews.apply returns the inner content root (android:id/background), not the host;
        // walk UP ancestors so we always reach the owning AppWidgetHostView as well.
        var p: View? = root
        while (p != null) {
            if (p is android.appwidget.AppWidgetHostView) attachBackdropGuard(p)
            p = p.parent as? View
        }
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) {
                val c = root.getChildAt(i) ?: continue
                attachBackdropsIn(c)
            }
        }
    }

    private fun attachBackdropGuard(host: View) {
        // A fresh RemoteViews apply may have inflated the target ids; drop both caches so the
        // kind is re-resolved immediately instead of waiting for the negative TTL.
        targetCache.remove(host)
        targetMissAt.remove(host)
        // RemoteViews reuses child Views (background ImageViews, icons) across bindings.
        // Hand every alpha we forced to 0 back to its original value BEFORE scanning the new
        // tree, then re-hide only what the current binding actually needs. Otherwise a
        // recycled icon that is no longer a full-bleed background stays transparent until the
        // Personal Assistant process is restarted.
        restoreHostAlpha(host)
        val kind = targetKindOf(host)
        if (kind == null) {
            // Re-bound to a card that is no longer a glass target (or kind resolution changed).
            return
        }
        ensureBlurHooks(host)
        cleanHostBackdrop(host, force = true)
        if (hostGuards.containsKey(host)) return
        val listener = ViewTreeObserver.OnPreDrawListener {
            if (!host.isAttachedToWindow) {
                // Recycle / detach: return forced alphas before the view tree is cached and
                // reused, otherwise a detached card can come back permanently transparent.
                restoreHostAlpha(host)
                runCatching { host.viewTreeObserver.removeOnPreDrawListener(hostGuards[host]) }
                hostGuards.remove(host)
                return@OnPreDrawListener false
            }
            if (enabledForTarget() && targetKindOf(host) != null) {
                cleanHostBackdrop(host)
            } else if (!enabledForTarget()) {
                // Feature switched off: hand forced alphas back so recycled views render normally.
                restoreHostAlpha(host)
            }
            true
        }
        hostGuards[host] = listener
        runCatching { host.viewTreeObserver.addOnPreDrawListener(listener) }
    }

    private fun hideAlpha(v: View, host: View) {
        if (!hiddenAlpha.containsKey(v)) hiddenAlpha[v] = v.alpha
        val set = hostHiddenViews.getOrPut(host) {
            Collections.synchronizedSet(Collections.newSetFromMap(WeakHashMap<View, Boolean>()))
        }
        set.add(v)
        runCatching {
            val kind = targetKindOf(host) ?: "?"
            val name = if (v.id != View.NO_ID) v.resources.getResourceEntryName(v.id) else ""
            val key = "$kind|0x${v.id.toString(16)}|${v.width}x${v.height}|$name"
            if (hiddenLogged.add(key)) {
                android.util.Log.i("WidgetGlass", "hideAlpha kind=$kind id=0x${v.id.toString(16)} " +
                    "${v.width}x${v.height} name=$name orig=${hiddenAlpha[v]}")
            }
        }
    }

    private fun restoreHostAlpha(host: View) {
        val set = hostHiddenViews.remove(host) ?: return
        var n = 0
        synchronized(set) {
            for (v in set) {
                val orig = hiddenAlpha.remove(v)
                if (orig != null) {
                    runCatching { v.alpha = orig }
                    n++
                }
            }
            set.clear()
        }
        if (n > 0) android.util.Log.i("WidgetGlass", "restoreHostAlpha host=${host.javaClass.simpleName} restored=$n")
    }

    /** Feature switched off / prefs changed: release every forced alpha and drop guards. */
    private fun restoreAllHostsAlpha() {
        val hosts = hostHiddenViews.keys.toList()
        for (h in hosts) restoreHostAlpha(h)
        for ((h, listener) in hostGuards.entries.toList()) {
            runCatching { h.viewTreeObserver.removeOnPreDrawListener(listener) }
            hostGuards.remove(h)
        }
        lastCleanMs.clear()
    }

    private fun cleanHostBackdrop(host: View, force: Boolean = false) {
        runCatching {
            val kind = targetKindOf(host) ?: return
            val now = android.os.SystemClock.uptimeMillis()
            if (!force) {
                val last = lastCleanMs[host] ?: 0L
                if (now - last < cleanThrottleMs) return
            }
            lastCleanMs[host] = now
            if (glassTagId == 0) {
                glassTagId = host.resources.getIdentifier("pa_tag_widget_container_glass_registered", "id", "com.miui.personalassistant")
            }
            if (glassTagId != 0 && host.getTag(glassTagId) != true) host.setTag(glassTagId, true)
            if (!backdropLogged.contains(kind)) {
                backdropLogged.add(kind)
                android.util.Log.i("WidgetGlass", "backdrop clean active kind=" + kind + " tag=" + glassTagId)
            }
            // Clear direct RemoteViews backdrop containers on the host (never blur/glass views or host.background).
            for (i in 0 until ((host as? ViewGroup)?.childCount ?: 0)) {
                val c = (host as ViewGroup).getChildAt(i) ?: continue
                if (isBlurLayer(c)) continue
                val isBg = c.id == android.R.id.background || c is ViewGroup
                if (!isBg) continue
                if (c.background != null) c.background = null
                if (c is ViewGroup) {
                    for (j in 0 until c.childCount) {
                        val gc = c.getChildAt(j) ?: continue
                        if (isBlurLayer(gc)) continue
                        when {
                            gc is android.widget.ImageView && (gc.layoutParams?.width == ViewGroup.LayoutParams.MATCH_PARENT) -> {
                                if (gc.drawable != null) gc.setImageDrawable(null)
                                if (gc.background != null) gc.background = null
                                if (gc.alpha != 0f) { hideAlpha(gc, host); gc.alpha = 0f }
                            }
                            gc is ViewGroup -> {
                                val isContentRow = gc.layoutParams != null &&
                                    gc.layoutParams.width != ViewGroup.LayoutParams.MATCH_PARENT &&
                                    kind == "MIHOME"
                                if (!isContentRow && gc.background != null) gc.background = null
                            }
                        }
                    }
                }
            }
            if (kind == "EXPRESS" && host is ViewGroup) {
                for (i in 0 until host.childCount) {
                    val c = host.getChildAt(i) ?: continue
                    if (!isBlurLayer(c)) stripExpressInnerWhites(c, host)
                }
            }
            if (kind == "TIME" && host is ViewGroup) {
                for (i in 0 until host.childCount) {
                    val c = host.getChildAt(i) ?: continue
                    if (!isBlurLayer(c) && c is ViewGroup && c.background != null) c.background = null
                }
            }
            // Kick PA's own material refresh while the host is actually visible on screen.
            // First apply may run during background pre-load when PA skips glass; retry a bounded
            // number of times (never touching host.background, which holds the glass layer).
            val last = kickTimes[host] ?: 0L
            val cnt = kickCounts[host] ?: 0
            if (host.isShown && now - last >= 3000L && cnt < 4) {
                kickTimes[host] = now
                kickCounts[host] = cnt + 1
                runCatching { samplerUpdate?.invoke(null, host) }
                    .onFailure { android.util.Log.w("WidgetGlass", "sampler kick failed kind=" + kind, it) }
            }
        }
    }

    // Express card: search bar pill and the two shortcut tiles are one level deeper than the backdrop
    // container. Strip only their opaque white card backgrounds so the outer glass shows through
    // continuously; TextView text, hint text, compound icons and shortcut ImageView icons stay untouched.
    private fun stripExpressInnerWhites(v: View, host: View) {
        if (isBlurLayer(v)) return
        val entry = entryNameCache[v] ?: runCatching {
            if (v.id != View.NO_ID) v.resources.getResourceEntryName(v.id).lowercase() else ""
        }.getOrDefault("").also { if (it.isNotEmpty()) entryNameCache[v] = it }
        val isExpressBgRes = entry.contains("express") &&
            (entry.contains("bg") || entry.contains("search") || entry.contains("input") ||
                entry.contains("edit") || entry.contains("box") || entry.contains("pill"))

        if (v is android.widget.ImageView) {
            val lp = v.layoutParams
            val isFullBg = lp != null &&
                lp.width == ViewGroup.LayoutParams.MATCH_PARENT &&
                lp.height == ViewGroup.LayoutParams.MATCH_PARENT
            // Wide banner background image (e.g. search pill background) vs small square shortcut icons
            val isWideBanner = lp != null &&
                (lp.width == ViewGroup.LayoutParams.MATCH_PARENT || lp.width > 500 ||
                    (v.width > 0 && v.width > 500)) &&
                (lp.height == ViewGroup.LayoutParams.MATCH_PARENT || (lp.height in 1..320) ||
                    lp.height == ViewGroup.LayoutParams.WRAP_CONTENT || (v.height in 1..320))
            if (isFullBg || isWideBanner || isExpressBgRes) {
                if (v.drawable != null) v.setImageDrawable(null)
                if (v.alpha != 0f) { hideAlpha(v, host); v.alpha = 0f }
            }
            if (v.background != null) v.background = null
            if (v.foreground != null) v.foreground = null
            return
        }
        if (v is android.widget.TextView) {
            // EditText / hint TextView search pill: clear only its card background, keep text & icon & padding
            val l = v.paddingLeft
            val t = v.paddingTop
            val r = v.paddingRight
            val b = v.paddingBottom
            if (v.background != null) v.background = null
            if (v.backgroundTintList != null) v.backgroundTintList = null
            if (v.foreground != null) v.foreground = null
            v.setPadding(l, t, r, b)
            return
        }
        if (v.background != null) v.background = null
        if (v.backgroundTintList != null) v.backgroundTintList = null
        if (v.foreground != null) v.foreground = null
        if (v is ViewGroup) {
            for (i in 0 until v.childCount) {
                val ch = v.getChildAt(i) ?: continue
                stripExpressInnerWhites(ch, host)
            }
        }
    }

    private fun tuneRecipe(view: View, input: FloatArray, local: WidgetGlassSettings): FloatArray {
        val glass = resolveWidgetGlass(local, global?.settings ?: SoftGlassSettings())
        val cache = synchronized(recipes) { recipes.getOrPut(view) { SoftGlassRecipeCache() } }
        return cache.tune(input, glass)
    }

    private fun isWidgetSurface(view: View): Boolean {
        // LayerView may be detached or hosted in a separate window. Its root's
        // current manager is authoritative; do not retain a stale owner on rebind.
        val field = layerOwner
        if (field != null && field.declaringClass.isInstance(view)) {
            return runCatching {
                val layer = field.get(view)
                val root = layerRoot?.invoke(layer)
                val manager = root?.let { rootManager?.invoke(it) }
                widgetTypes.any { it.isInstance(manager) }
            }.getOrDefault(false)
        }
        var current: View? = view
        while (current != null) {
            if (widgetTypes.any { it.isInstance(current) }) return true
            current = current.parent as? View
        }
        return false
    }

    private fun log(message: String, error: Throwable) =
        HookModuleLogger.log(module, ModuleLog.WARN, logTag, message, error)
}
