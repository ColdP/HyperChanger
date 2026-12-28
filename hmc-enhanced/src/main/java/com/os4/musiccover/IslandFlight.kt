package com.os4.musiccover

import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.RectF
import android.os.SystemClock
import android.view.MotionEvent
import android.view.SurfaceControl
import java.lang.ref.WeakReference

/**
 * Throws a closing app into the camera hole, as on iPhone. The launcher (Flutter and
 * Rust, out of reach) flies the window, but the layer it moves is made by SystemUI's shell: for the flight that layer
 * goes into one of ours, which leans it. Where the window ends up, and in what shape, the launcher
 * asks SystemUI: an upright one behind the camera, where HyperOS answers with the island's own.
 */
internal object IslandFlight {
    private const val TRANSITIONS = "com.android.wm.shell.shared.TransitionUtil"
    private const val TOUCHES =
        "com.android.wm.shell.multitasking.miuimultiwinswitch.miuiwindowdecor.MulWinSwitchEventController\$EventReceiver"
    private const val ANIM = "com.android.systemui.statusbar.notification.DynamicIslandWindowAnimController"
    private const val END = "com.android.systemui.statusbar.notification.utils." +
        "ElementSurfaceModel\$getElementSurfaceTransitionInfo\$1"
    /** The launcher fades the window out on its way; this many of it on top of each other do not. */
    private const val COPIES = 10
    /** Above home and the wallpaper, the only other layers left in a closing transition. */
    private const val LAYER = 1_000_000
    /** How soon after the finger lifts a flight still belongs to its swipe. */
    private const val SWIPE_MS = 600L

    private class App(val task: SurfaceControl, val leash: SurfaceControl, val root: SurfaceControl)
    class Flight internal constructor(val layer: SurfaceControl, val moved: List<SurfaceControl>,
        val blurs: List<SurfaceControl>, val copies: List<SurfaceControl>, val root: SurfaceControl, val degrees: Float, val fromX: Float, val fromY: Float, val camera: Rect)

    /** The layer of each app last opened or closed. */
    private val apps = android.util.LruCache<String, App>(4)
    /** The island the window was last sent to, in screen pixels. */
    @Volatile var island: Rect? = null
        private set
    /** Where the window is sent, on screen. */
    @Volatile private var aimed: RectF? = null
    /** The copy of the island HyperOS lays under the closing app, by package. */
    private val copies = java.util.concurrent.ConcurrentHashMap<String, WeakReference<Any>>()
    /** The last touch: where it went down, where it is or was lifted, and when that was. */
    @Volatile private var downX = 0f
    @Volatile private var lastX = 0f
    @Volatile private var lastY = 0f
    @Volatile private var liftedAt = 0L
    private var installed = false

    fun install(loader: ClassLoader) {
        if (installed) return
        val util = runCatching { Xp.findClass(TRANSITIONS, loader) }.getOrNull() ?: return
        installed = true
        runCatching {
            Xp.hookAll(Xp.findClass(TOUCHES, loader), "onInputEvent") { chain ->
                (chain.args[0] as? MotionEvent)?.let(::follow)
                chain.proceed()
            }
        }.onFailure { Xp.w("Island flight cannot lean: $it") }
        runCatching {
            Xp.hookAll(util, "createLeash") { chain ->
                val leash = chain.proceed()
                if (IslandIphoneGestures.landingEnabled()) runCatching { remember(chain.args[0]!!, chain.args[1]!!, leash) }
                leash
            }
            Xp.hookAll(Xp.findClass(ANIM, loader), "buildElementSurfaceThings") { chain ->
                val model = chain.proceed()
                val pkg = chain.args.getOrNull(1) as? String
                if (model != null && pkg != null) copies[pkg] = WeakReference(model)
                model
            }
            Xp.hookAll(Xp.findClass(END, loader), "updateSurfaceInfo") { chain ->
                val result = chain.proceed()
                island = null
                if (IslandIphoneGestures.landingEnabled()) runCatching { aim(chain.args[1]!!) }
                    .onFailure { Xp.w("Island flight has no target: $it") }
                result
            }
            Xp.log("Island flight installed")
        }.onFailure { Xp.w("Island flight unavailable: $it") }
    }

    private fun aim(info: Any) {
        val rect = Rect(Xp.callMethod(info, "getRect") as Rect)
        if (rect.width() < 2 || rect.height() < 2 || rect.height() >= rect.width() * 2) return
        island = rect
        // Beside another island, both run together at the camera first.
        val x = IslandIphoneGestures.cameraOnScreen() ?: rect.exactCenterX()
        val width = IslandGesturePolicy.flightWidth(rect.height().toFloat())
        val to = Rect((x - width / 2).toInt(), rect.top - rect.height() / 10, (x + width / 2).toInt(), rect.bottom + rect.height() / 10)
        Xp.callMethod(info, "setRect", to)
        aimed = RectF(to)
        Xp.callMethod(info, "setRoundCorner", width * 0.4f)
    }

    private fun remember(info: Any, change: Any, leash: Any?) {
        val mode = Xp.callMethod(change, "getMode") as Int
        // Opened, closed, to front or to back. An app sent home before it has finished opening gets no
        // closing layer: the launcher turns the opening one around.
        if (mode !in 1..4) return
        val task = Xp.callMethod(change, "getTaskInfo") as? android.app.TaskInfo ?: return
        val pkg = (task.topActivity ?: task.baseActivity)?.packageName ?: return
        val root = Xp.callMethod(Xp.callMethod(info, "getRoot", 0)!!, "getLeash") as SurfaceControl
        apps.put(pkg, App(Xp.callMethod(change, "getLeash") as SurfaceControl, leash as SurfaceControl, root))
    }

    private fun follow(event: MotionEvent) {
        lastX = event.x
        lastY = event.y
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> { downX = event.x; liftedAt = 0L }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> liftedAt = SystemClock.uptimeMillis()
        }
    }

    /** [camera] is in screen pixels. */
    fun start(pkg: String?, camera: Rect, screenWidth: Int): Flight? = runCatching {
        val from = apps.remove(pkg ?: return null) ?: return null
        // Closed with a key, long after the last touch, it goes straight up.
        val swiped = liftedAt == 0L || SystemClock.uptimeMillis() - liftedAt < SWIPE_MS
        val moved = if (swiped) lastX - downX else 0f
        val degrees = IslandGesturePolicy.flightDegrees(moved, screenWidth)
        if (!from.leash.isValid || !from.root.isValid) return null
        val builder = SurfaceControl.Builder().setName("HMC-E island flight").setParent(from.root)
        Xp.callMethod(builder, "setContainerLayer")
        val layer = builder.build()
        val copy = copies[pkg]?.get()?.let {
            runCatching { Xp.getObjectField(it, "mElementSurfaceControlParent") as? SurfaceControl }.getOrNull()
        }?.takeIf { it.isValid }
        val leashes = listOfNotNull(copy, from.leash)
        // Inside the launcher's layer, so it keeps to the window's own shape.
        // Two, each blurring what the other left: HyperOS caps one at 400, and the window keeps shrinking under it.
        val blurs = List(2) { runCatching {
            val b = SurfaceControl.Builder().setName("HMC-E island flight blur").setParent(from.leash)
            Xp.callMethod(b, "setEffectLayer")
            b.build()
        }.getOrNull() }.filterNotNull()
        val windows = runCatching {
            val mirror = SurfaceControl::class.java.getMethod("mirrorSurface", SurfaceControl::class.java)
            List(COPIES) { mirror.invoke(null, from.task) as SurfaceControl }
        }.onFailure { Xp.w("Island flight stays see-through: $it") }.getOrDefault(emptyList())
        SurfaceControl.Transaction().use { t ->
            t.setLayer(layer, LAYER).setVisibility(layer, true)
            leashes.forEach { t.reparent(it, layer) }
            windows.forEachIndexed { i, it -> t.reparent(it, from.leash).setLayer(it, i + 1).setVisibility(it, true) }
            blurs.forEachIndexed { i, it -> t.setLayer(it, LAYER + i).setVisibility(it, true) }
            t.apply()
        }
        Flight(layer, leashes, blurs, windows, from.root, degrees, screenWidth / 2f + moved * 0.75f,
            if (swiped) lastY * 0.6f else 0f, camera)
    }.onFailure { Xp.w("Island flight failed to start: $it") }.getOrNull()

    private val values = FloatArray(9)
    private val matrix = Matrix()

    /** [drawnIn]: another island waits at the camera, and the window must be gone under it before it turns see-through. */
    fun frame(flight: Flight, ms: Long, drawnIn: Boolean) {
        runCatching {
            val p = IslandGesturePolicy.flightProgress(ms)
            matrix.setRotate(flight.degrees * IslandGesturePolicy.flightTilt(ms),
                flight.fromX + (flight.camera.exactCenterX() - flight.fromX) * p,
                flight.fromY + (flight.camera.exactCenterY() - flight.fromY) * p)
            SurfaceControl.Transaction().use { t ->
                if (drawnIn) IslandGesturePolicy.flightSwallow(ms).let {
                    matrix.postScale(it, it, flight.camera.exactCenterX(), flight.camera.exactCenterY())
                }
                Xp.callMethod(t, "setMatrix", flight.layer, matrix, values)
                if (drawnIn) t.setAlpha(flight.layer, IslandGesturePolicy.flightFade(ms))
                flight.blurs.forEach { Xp.callMethod(t, "setBackgroundBlurRadius", it, IslandGesturePolicy.flightBlur(ms, flight.blurs.size)) }
                t.apply()
            }
        }
    }

    /** About where the window is now, on screen, as it comes in beside another island; HyperOS moves it itself. */
    fun drop(ms: Long): RectF? {
        val to = aimed ?: return null
        val d = android.content.res.Resources.getSystem().displayMetrics
        val p = IslandGesturePolicy.flightProgress(ms)
        val s = IslandGesturePolicy.flightSwallow(ms)
        val r = RectF(to.left * p, to.top * p, d.widthPixels + (to.right - d.widthPixels) * p, d.heightPixels + (to.bottom - d.heightPixels) * p)
        return RectF(to.centerX() + (r.left - to.centerX()) * s, to.centerY() + (r.top - to.centerY()) * s,
            to.centerX() + (r.right - to.centerX()) * s, to.centerY() + (r.bottom - to.centerY()) * s)
    }

    /** It is in the hole; HyperOS goes on drawing it, as big as the island, for another half second. */
    fun hide(flight: Flight) {
        runCatching { SurfaceControl.Transaction().use { it.setVisibility(flight.layer, false).apply() } }
    }

    /** Hands the layers back where the launcher and the shell expect them. */
    fun end(flight: Flight) {
        runCatching {
            SurfaceControl.Transaction().use { t ->
                if (flight.root.isValid) flight.moved.filter { it.isValid }.forEach { t.reparent(it, flight.root) }
                (flight.copies + flight.blurs).forEach { t.reparent(it, null) }
                t.reparent(flight.layer, null)
                t.apply()
            }
            (flight.copies + flight.blurs).forEach { it.release() }
            flight.layer.release()
        }.onFailure { Xp.w("Island flight failed to end: $it") }
    }
}