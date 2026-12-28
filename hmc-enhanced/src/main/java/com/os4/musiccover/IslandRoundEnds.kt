package com.os4.musiccover

import android.view.View
import android.view.ViewGroup
import java.lang.reflect.Field
import java.util.Collections
import java.util.WeakHashMap

/**
 * Round capsule ends: HyperOS draws the whole island window with Xiaomi's renderer smooth
 * corner, a superellipse that flattens both ends of a full capsule. Forcing that per-view flag
 * off makes the renderer draw a plain round rect, so the pill's ends are true half circles.
 * The expanded card keeps the smooth corner, which suits a rounded rectangle. It is flipped
 * once per island state change, nothing per frame.
 *
 * How round the ends are is a percentage of the half circle (request 12), and the rim HyperOS
 * only draws over dark screens can be kept on every screen.
 */
object IslandRoundEnds {
    private const val BASE = "miui.systemui.dynamicisland.window.content.DynamicIslandBaseContentView"
    // View.mSmoothCornerState: 4 forces it on, 8 forces it off; neither follows the window.
    private const val FORCED = 4 or 8
    private val SET_STATE_CALLERS = listOf(
        "miui.systemui.dynamicisland.event.DynamicIslandEventCoordinator",
        "miui.systemui.dynamicisland.event.DynamicIslandEventCoordinator\$rebuildStateKeeper\$2",
        "miui.systemui.dynamicisland.event.EventCoordinator",
        "miui.systemui.dynamicisland.event.handler.BigIslandStateHandler",
        "miui.systemui.dynamicisland.event.handler.StateHandler",
        "miui.systemui.dynamicisland.event.SwipeEventCoordinator",
        "miui.systemui.dynamicisland.window.DynamicIslandWindowView",
    )

    /** 0 leaves HyperOS's shape; 1..100 is the ends' radius as a share of a half circle. */
    @Volatile private var percent = 0
    @Volatile private var rim = false
    @Volatile private var installed = false
    private val state: Field? = runCatching {
        View::class.java.getDeclaredField("mSmoothCornerState").apply { isAccessible = true }
    }.getOrNull()
    private val islands: MutableMap<View, Boolean> = Collections.synchronizedMap(WeakHashMap())

    @JvmStatic fun wanted(): Int = percent
    @JvmStatic fun rimWanted(): Boolean = rim

    @JvmStatic fun configureRim(on: Boolean) {
        if (rim == on) return
        rim = on
        refresh()
    }

    @JvmStatic fun configure(value: Int) {
        val v = value.coerceIn(0, 100)
        if (percent == v) return
        percent = v
        refresh()
    }

    /** The islands already on screen take a new setting now, not at their next state change. */
    private fun refresh() {
        Main.main().post {
            synchronized(islands) { islands.strongCopy() }.forEach { (view, compact) ->
                apply(view, compact)
                view.invalidateOutline()
                view.invalidate()
                runCatching {
                    // Through the hook again, which adds or leaves out the rim.
                    synchronized(darkLight) { darkLight[view] }?.let { updateDarkLight?.invoke(view, *it) }
                    (view.javaClass.getMethod("getBackgroundView").invoke(view) as? View)?.invalidate()
                }.onFailure { Xp.w("Island refresh failed: $it") }
            }
        }
    }

    /** What HyperOS last asked updateDarkLightMode() for, per island. */
    private val darkLight: MutableMap<View, Array<Any?>> = Collections.synchronizedMap(WeakHashMap())
    @Volatile private var updateDarkLight: java.lang.reflect.Method? = null
    /** HyperOS's own corner radius, for the backgrounds a percentage has squared. */
    private val radii = WeakHashMap<android.graphics.drawable.GradientDrawable, Float>()

    @JvmStatic fun install(loader: ClassLoader) {
        if (state == null) return Xp.log("Round capsule ends unavailable: no smooth corner state")
        val base = runCatching { Xp.findClass(BASE, loader) }.getOrNull() ?: return
        if (installed) return
        installed = true
        // setState() is a one-line setter ART inlines into its compiled callers (OS4.0.10), so
        // its hooks here and in IslandIphoneGestures never ran: run those callers interpreted.
        // They run on island events, not per frame.
        for (name in SET_STATE_CALLERS) {
            val clazz = runCatching { Xp.findClass(name, loader) }.getOrNull() ?: continue
            for (m in clazz.declaredMethods) if (!java.lang.reflect.Modifier.isAbstract(m.modifiers))
                runCatching { Xp.api().deoptimize(m) }
        }
        runCatching {
            Xp.hookAll(base, "setState") { chain ->
                val result = chain.proceed()
                val view = chain.thisObject as? View
                if (view != null) {
                    val compact = chain.args.getOrNull(0)?.javaClass?.simpleName != "Expanded"
                    islands[view] = compact
                    apply(view, compact)
                }
                result
            }
        }.onFailure { Xp.w("Round capsule ends unavailable: $it") }
        runCatching { installShape(loader, base) }.onFailure { Xp.w("Island end radius unavailable: $it") }
        runCatching {
            updateDarkLight = base.declaredMethods.first { it.name == "updateDarkLightMode" }
                .apply { isAccessible = true }
            Xp.hookAll(base, "updateDarkLightMode") { chain ->
                (chain.thisObject as? View)?.let { darkLight[it] = chain.args.toTypedArray() }
                if (!rim) return@hookAll chain.proceed()
                // Third argument: the screen behind is light, which drops the rim.
                val args = chain.args.toTypedArray()
                args[2] = false
                chain.proceed(args)
            }
        }.onFailure { Xp.w("Island rim unavailable: $it") }
    }

    /**
     * A percentage under 100 squares the compact ends: the outline HyperOS clips to, and the
     * background drawable whose rim has to follow it. An island taller than twice HyperOS's own
     * radius is the expanded card, left alone.
     */
    private fun installShape(loader: ClassLoader, base: Class<*>) {
        val updater = Xp.findClass("miui.systemui.dynamicisland.anim.ui.animator.IslandPropertyUpdater", loader)
        Xp.hookAll(updater, "containerClipRadius") { chain ->
            val r = chain.proceed()
            val pct = percent
            val top = chain.args.getOrNull(0) as? Float
            val bottom = chain.args.getOrNull(1) as? Float
            if (r !is Float || pct !in 1..99 || top == null || bottom == null ||
                MediaCardRuntime.colorOs() || r < (bottom - top) / 2f - 0.5f) r
            else r * pct / 100f
        }
        // containerClipRadius() is one line: run its callers interpreted so they reach the hook.
        for (suffix in listOf("", "\$updateContainer\$1", "\$updateContainer\$2", "\$updateContainer\$3")) {
            val clazz = runCatching { Xp.findClass(updater.name + suffix, loader) }.getOrNull() ?: continue
            for (m in clazz.declaredMethods) if (!java.lang.reflect.Modifier.isAbstract(m.modifiers))
                runCatching { Xp.api().deoptimize(m) }
        }
        val background = Xp.findClass("miui.systemui.dynamicisland.DynamicIslandBackgroundView", loader)
        val top = background.getDeclaredField("actualTop").apply { isAccessible = true }
        val bottom = background.getDeclaredField("actualHeight").apply { isAccessible = true }
        val drawable = background.getDeclaredField("drawable").apply { isAccessible = true }
        val stroke = background.getDeclaredField("stokeWidth").apply { isAccessible = true }
        Xp.hookAll(background, "onDraw") { chain ->
            val pct = percent
            val view = chain.thisObject as? View
            if (view != null) runCatching {
                val shape = drawable.get(view) as? android.graphics.drawable.GradientDrawable ?: return@runCatching
                val half = (bottom.getInt(view) - top.getInt(view)) / 2f
                val id = view.resources.getIdentifier("island_radius", "dimen", "miui.systemui.plugin")
                val squared = pct in 1..99 && !MediaCardRuntime.colorOs() &&
                    id != 0 && half <= view.resources.getDimension(id)
                val radius = if (squared) half * pct / 100f + stroke.getInt(view) else radii[shape] ?: return@runCatching
                if (shape.cornerRadius == radius) return@runCatching
                if (squared && shape !in radii) radii[shape] = shape.cornerRadius
                (shape.mutate() as android.graphics.drawable.GradientDrawable).cornerRadius = radius
            }
            chain.proceed()
        }
    }

    private fun apply(root: View, compact: Boolean) {
        val f = state ?: return
        // The ColorOS 17 capsule is its own shape; leave it alone.
        val off = percent > 0 && compact && !MediaCardRuntime.colorOs()
        walk(root) { view ->
            val node = renderNode?.get(view)
            val saved = original[view]
            if (off) {
                if (saved != null) return@walk
                // HyperOS may force it on itself (bit 4), so keep the exact state to put back.
                original[view] = f.getInt(view) to (node?.let { getNode?.invoke(it) } as? Boolean ?: false)
                f.setInt(view, (f.getInt(view) and FORCED.inv()) or 8)
                // The canvas reads the state on the next recording; the RenderNode, which clips
                // to the outline, only reads it on attach, so set it here too.
                node?.let { setNode?.invoke(it, false) }
            } else {
                saved ?: return@walk
                original.remove(view)
                f.setInt(view, saved.first)
                node?.let { setNode?.invoke(it, saved.second) }
            }
            view.invalidateOutline()
            view.invalidate()
        }
    }

    private val original: MutableMap<View, Pair<Int, Boolean>> = Collections.synchronizedMap(WeakHashMap())
    private val getNode = runCatching {
        android.graphics.RenderNode::class.java.getDeclaredMethod("getSmoothCornerEnabled").apply { isAccessible = true }
    }.getOrNull()

    private val renderNode: Field? = runCatching {
        View::class.java.getDeclaredField("mRenderNode").apply { isAccessible = true }
    }.getOrNull()
    private val setNode = runCatching {
        android.graphics.RenderNode::class.java.getDeclaredMethod("setSmoothCornerEnabled", Boolean::class.javaPrimitiveType)
            .apply { isAccessible = true }
    }.getOrNull()

    private fun walk(view: View, block: (View) -> Unit) {
        runCatching { block(view) }
        if (view is ViewGroup) for (i in 0 until view.childCount) walk(view.getChildAt(i), block)
    }
}
