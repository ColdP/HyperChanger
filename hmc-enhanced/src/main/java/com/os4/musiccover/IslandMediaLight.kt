package com.os4.musiccover

import android.animation.ValueAnimator
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.ComposeShader
import android.graphics.PorterDuff
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.PathInterpolator
import java.lang.ref.WeakReference

/** Time-limited highlights drawn on top of the glass and below the media controls. */
internal class IslandMediaLight(private val corner: Float, private val density: Float,
                                 /** The edge line's alpha against the card's preset (0.3). */
                                 private val rimAlpha: Float = .3f) : Drawable() {
    private val clip = Path()
    private val shape = RectF()
    private val matrix = Matrix()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rimPaint = Paint(Paint.DITHER_FLAG)
    private var rimRadius = 0f
    private var rimDepth = 0f
    private val curve = PathInterpolator(.22f, .64f, .32f, 1f)
    private var color = Color.WHITE
    private var shader = gradient(color)
    private var burstX = 0f
    private var burstY = 0f
    private var pulse = 1f
    private var burstAnimation: ValueAnimator? = null
    private var touchX = 0f
    private var touchY = 0f
    private var touchAlpha = 0f
    private var touchAnimation: ValueAnimator? = null
    private var touchActive = false

    private fun gradient(tint: Int) = RadialGradient(0f, 0f, 1f,
        intArrayOf(0xfff6f9ff.toInt(), Color.rgb(
            (Color.red(tint) * .65f + 89).toInt(), (Color.green(tint) * .65f + 89).toInt(),
            (Color.blue(tint) * .65f + 89).toInt()), tint and 0x00ffffff),
        floatArrayOf(0f, .28f, 1f), Shader.TileMode.CLAMP)

    fun tint(value: Int) {
        if (value == color) return
        color = value
        shader = gradient(value)
        tintRim()
        invalidateSelf()
    }
    fun burst(x: Float, y: Float) {
        burstX = x; burstY = y
        burstAnimation?.cancel()
        burstAnimation = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = RIPPLE_MS
            interpolator = android.view.animation.LinearInterpolator()
            addUpdateListener { pulse = it.animatedValue as Float; invalidateSelf() }
            start()
        }
    }
    fun follow(x: Float, y: Float) {
        touchX = x; touchY = y
        if (!touchActive) {
            touchActive = true
            touchAnimation?.cancel()
            touchAlpha = maxOf(touchAlpha, .45f)
            touchAnimation = ValueAnimator.ofFloat(touchAlpha, 1f).apply {
                duration = 130L
                interpolator = curve
                addUpdateListener { touchAlpha = it.animatedValue as Float; invalidateSelf() }
                start()
            }
        }
        invalidateSelf()
    }
    fun releaseTouch() {
        if (!touchActive) return
        touchActive = false
        touchAnimation?.cancel()
        touchAnimation = ValueAnimator.ofFloat(touchAlpha, 0f).apply {
            duration = 720L
            interpolator = curve
            addUpdateListener { touchAlpha = it.animatedValue as Float; invalidateSelf() }
            start()
        }
    }
    fun dispose() {
        burstAnimation?.cancel(); burstAnimation = null; pulse = 1f
        touchAnimation?.cancel(); touchAnimation = null; touchAlpha = 0f; touchActive = false
    }
    override fun onBoundsChange(bounds: Rect) {
        shape.set(bounds)
        clip.rewind()
        clip.addRoundRect(shape,corner,corner,Path.Direction.CW)
        rimRadius = minOf(corner, shape.width() * .5f, shape.height() * .5f)
        rimDepth = if (shape.isEmpty) 0f else 1f
        tintRim()
    }

    /*
     * ColorOS media card edge light, from the plugin's MediaPlayerCard presets (sizes in px of a
     * 1159px-wide card, scaled to ours):
     *  - outline near line: album color, 2..22px in from the edge, alpha 0.3, centred on the
     *    bottom edge, full within 0.2 and gone at 0.5 of (width + height) along the outline;
     * Band profiles rise to the edge as mix(s, s^6, para). Approximated with gradients here.
     */
    private var bottomLine: Shader? = null
    private var cornerLines: Array<Shader?> = arrayOfNulls(2)
    private var sideLines: Array<Shader?> = arrayOfNulls(2)
    private var nearDepth = 0f
    private var sideReach = 0f
    private fun tintRim() {
        if (rimDepth <= 0f) return
        val scale = shape.width() / 1159f
        val half = shape.width() + shape.height()
        val cx = shape.centerX()
        val r = rimRadius
        val rgb = color and 0x00ffffff
        val clamp = Shader.TileMode.CLAMP
        val stops = FloatArray(33) { it / 32f }
        fun smooth(x: Float) = x.coerceIn(0f, 1f).let { it * it * (3f - 2f * it) }
        // Opacity from the band's inner end (t=0) to the edge (t=1); `lip` px of full strength at the edge.
        fun band(alpha: Float, para: Float, depth: Float, lip: Float) = IntArray(stops.size) { i ->
            val s = smooth(stops[i] * depth / (depth - lip))
            val s6 = s * s * s * s * s * s
            rgb or ((255f * alpha * (s + (s6 - s) * para) + .5f).toInt() shl 24)
        }
        // Along-outline fade, horizontally from the edge centre.
        fun along(full: Float, gone: Float): Shader {
            val reach = gone * half
            val xs = FloatArray(stops.size) { stops[it] }
            val alphas = IntArray(xs.size) { i ->
                val d = kotlin.math.abs(xs[i] * 2f - 1f) * reach
                val a = smooth((gone * half - d) / ((gone - full) * half))
                ((255f * a + .5f).toInt() shl 24) or 0xffffff
            }
            return LinearGradient(cx - reach, 0f, cx + reach, 0f, alphas, xs, clamp)
        }
        nearDepth = 22f * scale
        val nearColors = band(rimAlpha, .6f, nearDepth, 2f * scale)
        val bottomFade = along(.2f, .5f)
        bottomLine = ComposeShader(LinearGradient(0f, shape.bottom - nearDepth, 0f, shape.bottom,
            nearColors, stops, clamp), bottomFade, PorterDuff.Mode.DST_IN)
        // Past the straight edge the near line rounds the corners and climbs a little way up.
        val edgeLeft = smooth((.5f * half - (cx - shape.left - r)) / (.3f * half))
        sideReach = ((.5f * half) - (cx - shape.left - r) - r * 1.5708f).coerceAtLeast(0f) + r
        val upFade = LinearGradient(0f, shape.bottom - sideReach, 0f, shape.bottom,
            intArrayOf(0x00ffffff, (((255f * edgeLeft) + .5f).toInt() shl 24) or 0xffffff), null, clamp)
        val arcStops = FloatArray(stops.size) { 1f - (1f - stops[it]) * nearDepth / r }
        cornerLines = arrayOf(shape.left + r, shape.right - r).map { x ->
            ComposeShader(RadialGradient(x, shape.bottom - r, r, nearColors, arcStops, clamp),
                upFade, PorterDuff.Mode.DST_IN) as Shader
        }.toTypedArray()
        // Above the arcs the line runs straight up the sides; the radial gradient would clamp there.
        sideLines = arrayOf(shape.left + nearDepth to shape.left, shape.right - nearDepth to shape.right).map { (from, to) ->
            ComposeShader(LinearGradient(from, 0f, to, 0f, nearColors, stops, clamp), upFade, PorterDuff.Mode.DST_IN) as Shader
        }.toTypedArray()
    }
    private fun drawRim(canvas: Canvas) {
        val r = rimRadius
        rimPaint.shader = bottomLine
        canvas.drawRect(shape.left + r, shape.bottom - nearDepth, shape.right - r, shape.bottom, rimPaint)
        rimPaint.shader = cornerLines[0]
        canvas.drawRect(shape.left, shape.bottom - r, shape.left + r, shape.bottom, rimPaint)
        rimPaint.shader = cornerLines[1]
        canvas.drawRect(shape.right - r, shape.bottom - r, shape.right, shape.bottom, rimPaint)
        if (sideReach > r) {
            rimPaint.shader = sideLines[0]
            canvas.drawRect(shape.left, shape.bottom - sideReach, shape.left + nearDepth, shape.bottom - r, rimPaint)
            rimPaint.shader = sideLines[1]
            canvas.drawRect(shape.right - nearDepth, shape.bottom - sideReach, shape.right, shape.bottom - r, rimPaint)
        }
    }
    override fun draw(canvas: Canvas) {
        if (shape.isEmpty) return
        val save = canvas.save()
        canvas.clipPath(clip)
        if (rimDepth > 0f) drawRim(canvas)
        if (pulse < 1f) ripple(canvas)
        if (touchAlpha > 0f) {
            val spread = shape.height() * .51f
            glow(canvas, touchX, touchY, spread * 1.3f, spread, .62f * touchAlpha)
        }
        canvas.restoreToCount(save)
    }
    /**
     * ColorOS track-change light (plugin circle preset for the media card): one white wave
     * leaves the cover centre at 600px/s with a 1000px period, thinning with distance, inside a
     * disc of 700px per 1080px of card width that brightens toward its rim over 1000px.
     * Alpha 0.5, one repeat (1000 / 600 s), starting 1.25s into the wave.
     */
    private fun ripple(canvas: Canvas) {
        val ratio = shape.width() / 1080f
        val maskRadius = 700f * ratio
        val maskEnd = maskRadius + 50f * ratio
        val time = 1.25f + pulse * RIPPLE_MS / 1000f
        val colors = IntArray(RIPPLE_STOPS.size) { i ->
            val d = RIPPLE_STOPS[i] * maskEnd
            val mask = smoothstep(maskRadius - 1000f * ratio, maskRadius, d) - smoothstep(maskRadius, maskEnd, d)
            val width = .1f + (-1f - .1f) * minOf(d / maskRadius, 1f)
            var wave = (kotlin.math.sin((d - time * 600f) * 6.2831855f / 1000f) + width).coerceIn(0f, 1f)
            wave = wave * wave * .5f * mask
            ((255f * wave + .5f).toInt() shl 24) or 0xffffff
        }
        rippleShader = RadialGradient(burstX, burstY, maskEnd, colors, RIPPLE_STOPS, Shader.TileMode.CLAMP)
        paint.shader = rippleShader
        paint.alpha = 255
        canvas.drawRect(shape, paint)
    }
    private var rippleShader: Shader? = null
    private fun smoothstep(a: Float, b: Float, x: Float): Float {
        val t = ((x - a) / (b - a)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }
    private fun glow(canvas: Canvas, x: Float, y: Float, width: Float, height: Float, opacity: Float) {
        matrix.setScale(width, height)
        matrix.postTranslate(x, y)
        shader.setLocalMatrix(matrix)
        paint.shader = shader
        paint.alpha = (255f*opacity).toInt()
        canvas.drawRect(shape, paint)
    }
    override fun setAlpha(alpha: Int) = Unit
    override fun setColorFilter(colorFilter: ColorFilter?) = Unit
    @Deprecated("Deprecated in Android")
    override fun getOpacity() = PixelFormat.TRANSLUCENT

    private companion object {
        const val RIPPLE_MS = 1667L
        val RIPPLE_STOPS = FloatArray(48) { it / 47f }
    }
}

internal class IslandMediaLightTouch {
    enum class Route { PASS, CANCEL_NATIVE, HANDLED }
    private data class Card(val view: WeakReference<View>, val decor: WeakReference<ColorOsMediaCard.Decor>,
                            val seek: WeakReference<View>)
    private val cards = mutableListOf<Card>()
    private val position = IntArray(2)
    private val swipe = IslandHorizontalSwipe()
    private var active: Card? = null
    private var lastDown = -1L
    private var originX = 0f
    private var originY = 0f
    private var claimed = false
    private var nativeCancelled = false

    fun track(view: View, decor: ColorOsMediaCard.Decor, seek: View?) {
        if (cards.any { it.view.get() === view && it.decor.get() === decor && it.seek.get() === seek }) return
        cancel(view)
        cards.removeAll { it.view.get() == null || it.view.get() === view || it.decor.get() == null }
        cards.add(Card(WeakReference(view), WeakReference(decor), WeakReference(seek)))
    }
    fun observe(event: MotionEvent): Route {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (event.downTime == lastDown) return if (claimed) Route.HANDLED else Route.PASS
                reset()
                lastDown = event.downTime
                originX = event.rawX
                originY = event.rawY
                claimed = false
                nativeCancelled = false
                active = cards.firstOrNull { hit(it.view.get(), event.rawX, event.rawY) }
                active?.view?.get()?.let { view ->
                    val seek = active?.seek?.get()
                    // The real seek view is transparent under its renderer but still owns scrubbing.
                    if (seek != null && seek.isShown && contains(seek, originX, originY)) {
                        active = null
                    } else {
                        swipe.start(originX, originY, ViewConfiguration.get(view.context).scaledTouchSlop)
                    }
                }
            }
            MotionEvent.ACTION_MOVE -> {
                if (event.downTime != lastDown) return Route.PASS
                val card = active
                if (card != null) {
                    if (!visible(card.view.get()) || event.pointerCount != 1) reset()
                    else if (swipe.move(event.rawX, event.rawY) &&
                        card.decor.get()?.touchLight(event.rawX, event.rawY) == true) {
                        claimed = true
                    }
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN ->
                if (event.downTime == lastDown) reset()
        }
        if (!claimed || event.downTime != lastDown) return Route.PASS
        if (nativeCancelled) return Route.HANDLED
        nativeCancelled = true
        return Route.CANCEL_NATIVE
    }
    fun nativeCancel(event: MotionEvent): MotionEvent = MotionEvent.obtain(event).apply {
        // Xiaomi shares its UP and CANCEL handling. Zero the terminal displacement
        // so CANCEL can clear native swipe state without committing a dismissal.
        offsetLocation(originX - event.rawX, originY - event.rawY)
        action = MotionEvent.ACTION_CANCEL
    }

    private fun hit(view: View?, x: Float, y: Float): Boolean {
        if (view == null || !visible(view)) return false
        return contains(view, x, y)
    }
    private fun contains(view: View, x: Float, y: Float): Boolean {
        view.getLocationOnScreen(position)
        return x >= position[0] && x < position[0] + view.width && y >= position[1] && y < position[1] + view.height
    }
    private fun visible(view: View?): Boolean {
        if (view == null || !view.isAttachedToWindow || !view.isShown) return false
        var current: View? = view
        while (current != null) {
            if (current.alpha <= .01f || current.transitionAlpha <= .01f) return false
            current = current.parent as? View
        }
        return true
    }
    fun cancel(view: View) { if (active?.view?.get() === view) reset() }
    fun reset() {
        active?.decor?.get()?.releaseTouchLight()
        active = null
        swipe.reset()
    }
}

/** Recognize horizontal motion on the first move past the spatial threshold. */
internal class IslandHorizontalSwipe {
    private var downX = 0f
    private var downY = 0f
    private var slopSquared = 0f
    private var pending = false
    private var lighting = false

    fun start(x: Float, y: Float, slop: Int) {
        downX = x
        downY = y
        slopSquared = slop.toFloat() * slop
        pending = true
        lighting = false
    }

    fun move(x: Float, y: Float): Boolean {
        if (lighting) return true
        if (!pending) return false
        val dx = x - downX
        val dy = y - downY
        if (dx * dx + dy * dy <= slopSquared * .36f) return false
        pending = false
        if (kotlin.math.abs(dx) <= kotlin.math.abs(dy) * 1.2f) return false
        lighting = true
        return true
    }

    fun reset() {
        pending = false
        lighting = false
    }
}
