// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.os4.systemuihook

import android.graphics.Bitmap
import android.graphics.BlendMode
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.RenderEffect
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewTreeObserver
import java.lang.ref.WeakReference
import java.util.concurrent.Executors
import kotlin.math.max

/** Both halves of the all-in-one clock are full-screen views. Only mask their time groups.
 * The editor also keeps the selection handles, date and a video surface in the clock layer. */
internal class WallpaperClockDepth private constructor() :
    View.OnAttachStateChangeListener, ViewTreeObserver.OnPreDrawListener,
    ViewTreeObserver.OnGlobalLayoutListener {
    private var host = WeakReference<View>(null)
    private var surface = WeakReference<View>(null)
    private var editor = false
    private var groupId = 0
    private var secondaryId = 0
    private val primary = ClockLayer()
    private val secondary = ClockLayer()
    private var mask: Bitmap? = null
    @Volatile private var removed = false

    // Each clock needs its own observers and transforms. Both use the same immutable mask.
    private var shade: WallpaperClockDepth? = null

    fun forShade(): WallpaperClockDepth = shade ?: WallpaperClockDepth().also {
        it.mask = mask
        shade = it
    }

    constructor(module: HyperSystemUiModule, id: String) : this() {
        // Decode once per selection, independently of the lifetime of a Keyguard view.
        worker.execute {
            if (removed) return@execute
            val bitmap = runCatching {
                PersonaSource.find(module, id)?.open()?.use { it.bitmap("foreground.png") }
            }.getOrNull() ?: return@execute
            main.post {
                if (!removed) {
                    mask = bitmap
                    observe()
                    shade?.let { it.mask = bitmap; it.observe() }
                }
            }
        }
    }

    fun attach(view: View, wallpaper: View? = null) {
        if (removed || host.get() === view) return
        detach()
        host = WeakReference(view)
        surface = WeakReference(wallpaper ?: view.rootView)
        editor = wallpaper != null
        fun resource(name: String) = view.resources.getIdentifier(name, "id", view.context.packageName)
        groupId = resource("time_group")
        secondaryId = resource(if (editor) "fore_clock" else "miui_keyguard_foreground_clock_container")
        view.addOnAttachStateChangeListener(this)
        observe()
    }

    private fun observe() {
        val view = host.get() ?: return
        if (removed || groupId == 0 || mask == null || !view.isAttachedToWindow) return
        view.viewTreeObserver.apply {
            removeOnGlobalLayoutListener(this@WallpaperClockDepth)
            removeOnPreDrawListener(this@WallpaperClockDepth)
            addOnGlobalLayoutListener(this@WallpaperClockDepth)
            addOnPreDrawListener(this@WallpaperClockDepth)
        }
        onGlobalLayout()
        view.invalidate()
    }

    override fun onGlobalLayout() {
        val view = host.get() ?: return
        if (removed || mask == null) return
        val first = view.findViewById<View>(groupId)
        val container = if (editor) view else view.rootView
        val second = if (secondaryId == 0) null else
            container.findViewById<View>(secondaryId)?.findViewById<View>(groupId)
        primary.bind(first)
        secondary.bind(second?.takeUnless { it === first })
    }

    override fun onPreDraw(): Boolean {
        val frame = surface.get() ?: return true
        val bitmap = mask ?: return true
        if (!removed && frame.isAttachedToWindow && frame.width > 0 && frame.height > 0) {
            runCatching {
                primary.update(frame, bitmap)
                secondary.update(frame, bitmap)
            }.onFailure { dispose() }
        }
        return true
    }

    private class ClockLayer {
        private var group = WeakReference<View>(null)
        private val transform = Matrix()
        private val mapped = RectF()
        private val destination = Rect()
        private val lastDestination = Rect()
        private var applied = false

        fun bind(view: View?) {
            if (group.get() === view) return
            clear()
            group = WeakReference(view)
        }

        fun update(frame: View, bitmap: Bitmap) {
            val view = group.get() ?: return
            // Visibility, glyph height and the clock's editable bounds all change mid-animation.
            // Keep the previous effect through a hidden or zero-size frame.
            if (!view.isAttachedToWindow || !view.isShown || view.width <= 0 || view.height <= 0) return
            // Map center-cropped wallpaper pixels through the common ancestor. This cancels
            // the editor pager's scale/translation and still follows a moving Keyguard clock.
            val scale = max(frame.width.toFloat() / bitmap.width, frame.height.toFloat() / bitmap.height)
            val dx = (frame.width - bitmap.width * scale) / 2f
            val dy = (frame.height - bitmap.height * scale) / 2f
            mapped.set(dx, dy, frame.width - dx, frame.height - dy)
            transform.reset()
            frame.transformMatrixToGlobal(transform)
            view.transformMatrixToLocal(transform)
            transform.mapRect(mapped)
            mapped.round(destination)
            if (destination.isEmpty || destination == lastDestination) return
            lastDestination.set(destination)
            val foreground = RenderEffect.createBitmapEffect(bitmap,
                Rect(0, 0, bitmap.width, bitmap.height), destination)
            view.setRenderEffect(RenderEffect.createBlendModeEffect(
                RenderEffect.createOffsetEffect(0f, 0f), foreground, BlendMode.DST_OUT))
            applied = true
        }

        fun clear() {
            if (applied) group.get()?.setRenderEffect(null)
            applied = false
            lastDestination.setEmpty()
            group.clear()
        }
    }

    override fun onViewDetachedFromWindow(v: View) = stopObserving(v)
    override fun onViewAttachedToWindow(v: View) = observe()

    private fun stopObserving(view: View) {
        view.viewTreeObserver.takeIf { it.isAlive }?.apply {
            removeOnGlobalLayoutListener(this@WallpaperClockDepth)
            removeOnPreDrawListener(this@WallpaperClockDepth)
        }
        primary.clear()
        secondary.clear()
    }

    fun detach() {
        host.get()?.let {
            it.removeOnAttachStateChangeListener(this)
            stopObserving(it)
        }
        host.clear()
        surface.clear()
    }

    fun dispose() {
        removed = true
        shade?.dispose()
        shade = null
        detach()
        mask = null
    }

    companion object {
        private val worker = Executors.newSingleThreadExecutor()
        private val main = Handler(Looper.getMainLooper())
    }
}
