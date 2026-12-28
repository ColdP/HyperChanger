// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 Lewewe (HyperMusicCover-Enhanced, https://github.com/Lewewe/HyperMusicCover-Enhanced)
// Developed with the assistance of Anthropic Claude.
package com.os4.musiccover

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Matrix
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.os.SystemClock
import android.view.SurfaceControl
import android.view.View
import android.view.ViewTreeObserver
import android.view.WindowManager
import java.nio.ByteBuffer
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentHashMap
import java.util.function.ObjIntConsumer
import kotlin.math.cos
import kotlin.math.sin

/**
 * Liquid glass for SystemUI's parts. The glass is each part's own background, so it
 * moves, fades and is clipped with the part; what it bends is [GlassBehind]'s picture.
 */
internal object SystemLiquidGlass {
    /** Per part: on, then the eight numbers in the app's order (see GlassDebug). */
    private val parts = ConcurrentHashMap<String, FloatArray>()

    private class Worn(val key: String, val radius: Float, val stop: () -> Unit) {
        val shader = RuntimeShader(LENS)
        val paint = Paint().also { it.shader = shader }
        /** Where the part was when it was last drawn: view to screen. */
        val at = FloatArray(9)
        /** The clock's digits: their shape, and what it was made from. */
        var mask: BitmapShader? = null
        var deep: BitmapShader? = null
        var gain = 1f
        /** The digits' own part of the clock's view: the rest of it is not worth the GPU. */
        val ink = RectF()
        var drawn = 0
        var look: String? = null
        var read = 0L
        var later: Runnable? = null
    }

    /**
     * A clock's digits as last drawn: alpha alone, which the GPU samples as it is for the outline,
     * and a quarter of it in each direction for the CPU to blur into the depth. Two of each, taken in
     * turn: the frame before may still be reading one.
     */
    private class Digits(width: Int, height: Int) {
        val full = Array(2) { Bitmap.createBitmap(width, height, Bitmap.Config.ALPHA_8) }
        val small = Array(2) { Bitmap.createBitmap((width + 3) / 4, (height + 3) / 4, Bitmap.Config.ALPHA_8) }
        val bytes = ByteArray(small[0].rowBytes * small[0].height)
        var turn = 0
    }

    private val digits = WeakHashMap<View, Digits>()
    private val shrink = Paint(Paint.FILTER_BITMAP_FLAG)

    private class Glass(val view: View, val before: Drawable?) : Drawable() {
        override fun draw(canvas: Canvas) = paint(view, canvas)
        override fun setAlpha(alpha: Int) = Unit
        override fun setColorFilter(filter: ColorFilter?) = Unit
        @Deprecated("Deprecated in Java")
        override fun getOpacity() = PixelFormat.TRANSLUCENT
    }

    private val worn = WeakHashMap<View, Worn>()
    private val clocks: MutableSet<View> = Collections.newSetFromMap(WeakHashMap())
    private var pending: Digits? = null
    private var pendingLook: String? = null
    private val nowhere by lazy { Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888) }
    @Volatile private var dozing = false
    /** When the display last went to sleep or woke. */
    private var woke = 0L

    /** Whether there is anything to take a picture for. */
    fun wanted(): Boolean = !dozing && lockOn() && Main.keyguardLocked() &&
        // Not while the screen is still coming up: a picture taken then is a dim one, and the glass
        // would step through them. The one from before sleeping is brightened smoothly instead.
        (GlassBehind.lock.picture == null || SystemClock.uptimeMillis() - woke > WAKING)

    private const val WAKING = 500L

    /** Parts that sit over an app as often as over the lock screen, on a blurred ground. */
    private val shade = setOf("cc_tiles", "cc_sliders", "volume", "shade_cards")

    private fun lockOn() = parts.any { it.key !in shade && it.value[0] == 1f }

    /** On the always-on display no new picture is taken, and the clock draws itself again. */
    @JvmStatic fun aod(on: Boolean) {
        val changed = dozing != on
        dozing = on
        if (changed) woke = SystemClock.uptimeMillis()
        // The wallpaper zooms into place for a while after waking.
        if (!on) Main.main().postDelayed({ GlassBehind.lock.refresh(1000) }, WAKING + 20)
        if (changed) Main.main().post { redrawAll() }
    }

    /** The wallpaper process drew a new frame. */
    @JvmStatic fun wallpaperDrew() = GlassBehind.lock.refresh(100)

    fun redrawAll() {
        worn.entries.filter { it.value.key !in shade }.forEach { it.key.invalidate() }
        clocks.toList().forEach { it.invalidate() }
    }

    fun redrawShade() = worn.entries.filter { it.value.key in shade }.forEach { it.key.invalidate() }

    fun set(key: String, on: Boolean, values: FloatArray) {
        if (values.size != 8) return
        parts[key] = floatArrayOf(if (on) 1f else 0f) + values
        resend()
        // With nothing left on there is no new picture to redraw for.
        Main.main().post { redrawAll() }
    }

    /** Whether any part over the wallpaper is blurred. */
    fun frosting() = parts.any { it.key !in shade && it.value[0] == 1f && it.value[3] > 0f }

    fun on(key: String) = parts[key]?.get(0) == 1f

    /** Lines for the hook's state file. */
    fun state(): String = parts.entries.joinToString("") { "\nglass_${it.key}=" + it.value.joinToString(",") }

    fun restore(key: String, value: String) {
        val all = value.split(',').mapNotNull { it.toFloatOrNull() }
        if (all.size == 9) parts[key] = all.toFloatArray()
    }

    /** Has the wallpaper process say when it draws; it asks again each time it starts. */
    @JvmStatic fun resend() {
        val context = Main.appContext() ?: return
        ProbeGuard.send(context, Intent("com.os4.musiccover.WPROBE").setPackage("com.miui.miwallpaper")
            .addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
            .putExtra("op", "glass").putExtra("on", lockOn()))
        GlassBehind.lock.refresh(300)
    }

    fun isWorn(view: View) = view in worn
    fun isWearing(view: View, key: String) = worn[view]?.key == key

    /** [wear] for a view its owner dresses again and again: only when the glass is not on it. */
    fun keep(view: View, key: String) {
        if (worn[view]?.key != key || view.background !is Glass) wear(view, key)
    }

    /**
     * Puts [key]'s glass on [view]. False when it is off. [background] off is for a view whose own
     * onDraw is hooked and calls [paint].
     */
    fun wear(view: View, key: String, radius: Float = Float.MAX_VALUE, background: Boolean = true): Boolean {
        unwear(view)
        if (!on(key)) return false
        val now = FloatArray(9)
        val follow = object : ViewTreeObserver.OnPreDrawListener, View.OnAttachStateChangeListener {
            // Moved by a parent, the view is not drawn again, and would show what was behind it before.
            override fun onPreDraw(): Boolean {
                val item = worn[view] ?: return true
                if (view.isShown && (key !in shade || visible(view))) {
                    toScreen(view).getValues(now)
                    if (!now.contentEquals(item.at)) view.invalidate()
                    if (key in shade) GlassBehind.shade.keepFresh()
                }
                return true
            }

            override fun onViewAttachedToWindow(v: View) = v.viewTreeObserver.addOnPreDrawListener(this)
            override fun onViewDetachedFromWindow(v: View) = v.viewTreeObserver.removeOnPreDrawListener(this)
        }
        view.addOnAttachStateChangeListener(follow)
        if (view.isAttachedToWindow) view.viewTreeObserver.addOnPreDrawListener(follow)
        worn[view] = Worn(key, radius) {
            view.removeOnAttachStateChangeListener(follow)
            view.viewTreeObserver.removeOnPreDrawListener(follow)
            (view.background as? Glass)?.let { view.background = it.before }
        }
        if (background) view.background = Glass(view, view.background)
        view.invalidate()
        if (key !in shade) GlassBehind.lock.refresh(0)
        return true
    }

    fun unwear(view: View) {
        worn.remove(view)?.stop?.invoke()
        plain.remove(view)?.let { setBlurMode(view, it) }
    }

    /**
     * HyperOS puts its material back on the digits as the screen wakes, between two draws of ours:
     * held off for as long as they are glass, or they flash white.
     */
    @JvmStatic fun holdMaterial(view: View, mode: Int): Boolean {
        if (mode == 0 || worn[view]?.mask == null) return false
        plain[view] = mode
        return true
    }

    /** Digits whose material we took off, with the mode to give back. */
    private val plain = WeakHashMap<View, Int>()

    private fun blurMode(view: View): Int =
        runCatching { Xp.callMethod(view, "getMiViewBlurMode") as Int }.getOrDefault(0)

    private fun setBlurMode(view: View, mode: Int) {
        runCatching { Xp.callMethod(view, "setMiViewBlurMode", mode) }
            .onFailure { Xp.w("MCGlass: the clock's material: $it") }
    }

    /** The control center stays laid out, faded to nothing, while it is closed. */
    private fun visible(view: View): Boolean {
        var at: View? = view
        while (at != null) {
            if (at.alpha == 0f) return false
            at = at.parent as? View
        }
        return true
    }

    fun cornerOf(view: View, fallbackDp: Float): Float =
        outlineRadius(view).takeIf { it > 0f } ?: (fallbackDp * view.resources.displayMetrics.density)

    private val outline = Outline()
    private fun outlineRadius(view: View): Float {
        outline.setEmpty()
        view.outlineProvider?.getOutline(view, outline)
        return outline.radius
    }

    /** The plugin's own corner for whatever is not round. */
    private fun cardCorner(view: View): Float = view.resources.run {
        val id = getIdentifier("control_center_universal_corner_radius", "dimen", "miui.systemui.plugin")
        if (id != 0) getDimension(id) else Float.MAX_VALUE
    }

    private val matrix = Matrix()

    /** View to screen, with the animation matrices View's own version leaves out. */
    private fun toScreen(view: View): Matrix {
        matrix.reset()
        var at = view
        while (true) {
            matrix.postConcat(at.matrix)
            at.animationMatrix?.let(matrix::postConcat)
            matrix.postTranslate(at.left.toFloat(), at.top.toFloat())
            val parent = at.parent as? View ?: break
            matrix.postTranslate(-parent.scrollX.toFloat(), -parent.scrollY.toFloat())
            at = parent
        }
        return matrix
    }

    private fun intOf(view: View, name: String): Int =
        runCatching { Xp.getObjectField(view, name) as Int }.getOrDefault(0)

    private val box = RectF()

    /** Draws [view]'s glass. */
    fun paint(view: View, canvas: Canvas) {
        val item = worn[view] ?: return
        val part = parts[item.key] ?: return
        val behind = if (item.key in shade) GlassBehind.shade else GlassBehind.lock
        val art = behind.picture ?: return
        if (!canvas.isHardwareAccelerated) return
        val d = view.resources.displayMetrics.density
        box.set(0f, 0f, view.width.toFloat(), view.height.toFloat())
        var radius = item.radius
        val card = item.key == "notification" || item.key == "shade_cards"
        if (card) {
            // The card draws less than the view it sits in, and a morph gives it a window and corners.
            val tall = intOf(view, "mActualHeight").takeIf { it > 0 } ?: view.height
            box.set(0f, intOf(view, "mClipTopAmount").toFloat(), box.right,
                (tall - intOf(view, "mClipBottomAmount")).toFloat())
            view.clipBounds?.let { if (!box.intersect(RectF(it))) return }
            if (view.clipToOutline) outlineRadius(view).let { if (it >= 0f) radius = it }
        }
        // A tile's corners follow its size.
        if (item.key in shade && !card) radius = outlineRadius(view).takeIf { it > 0f }
            ?: if (view.width == view.height) radius else cardCorner(view)
        if (box.width() < 1f || box.height() < 1f) return
        toScreen(view).getValues(item.at)
        val m = item.at
        item.shader.run {
            setInputShader("art", art)
            setInputShader("soft", behind.frosted ?: art)
            setFloatUniform("softScale", if (behind.frosted == null) behind.scale else behind.frostedScale)
            item.mask?.let {
                setInputShader("mask", it)
                setInputShader("deep", item.deep!!)
                setFloatUniform("gain", item.gain)
            }
            setFloatUniform("shaped", if (item.mask == null) 0f else 1f)
            setFloatUniform("artScale", behind.scale)
            setFloatUniform("turn", floatArrayOf(m[0], m[3], m[1], m[4]))
            setFloatUniform("move", m[2], m[5])
            setFloatUniform("box", box.left, box.top, box.width(), box.height())
            val half = minOf(box.width(), box.height()) / 2f
            setFloatUniform("radius", minOf(radius, half))
            // bevel, refraction and blur are dp in the app.
            setFloatUniform("bevel", (part[1] * d).coerceIn(1f, half.coerceAtLeast(1f)))
            setFloatUniform("refraction", part[2] * d)
            setFloatUniform("blur", if (item.key in shade) 0f else part[3] * d)
            setFloatUniform("dispersion", part[4])
            setFloatUniform("saturation", part[5])
            setFloatUniform("highlight", part[7])
            // The always-on display dims the wallpaper; the last picture is dimmed to match.
            // The screen dims and comes up over a moment: the glass goes with it, or it jumps.
            val turned = ((SystemClock.uptimeMillis() - woke) / 400f).coerceIn(0f, 1f)
            val lit = if (dozing) 1f - turned else turned
            if (turned < 1f) view.postInvalidateOnAnimation()
            setFloatUniform("tint", part[6])
            // The clock is what the always-on display is read for: its glass is not dimmed.
            setFloatUniform("dim", if (item.mask != null) 1f else .42f + .58f * lit)
            val angle = Math.toRadians(part[8].toDouble())
            setFloatUniform("light", cos(angle).toFloat(), sin(angle).toFloat())
        }
        // A changed shader is only read again when it is set again.
        item.paint.shader = item.shader
        canvas.drawRect(if (item.mask == null) box else item.ink, item.paint)
    }

    // --- the clock ---

    /**
     * For the clock's own onDraw: a canvas of ours to draw into, so the digits stay off the screen
     * and only their shape is taken. Null to draw as usual.
     */
    @JvmStatic fun clockCanvas(view: View): Canvas? {
        clocks.add(view)
        pending = null
        if (!on("clock") || view.width <= 1 || view.height <= 1 || !Main.keyguardLocked() ||
            GlassBehind.lock.picture == null) {
            unwear(view)
            return null
        }
        // Reading the digits back is what costs: not while the same ones are drawn in the same place.
        val look = lookOf(view)
        worn[view]?.let { item ->
            if (item.mask != null && look != null && item.look == look) return Canvas(nowhere)
            // The clock redraws every frame while it animates: reading each one stutters the lock screen.
            if (item.mask != null && SystemClock.uptimeMillis() - item.read < 66) {
                val later = item.later ?: Runnable { view.invalidate() }.also { item.later = it }
                view.removeCallbacks(later)
                view.postDelayed(later, 66)
                return Canvas(nowhere)
            }
        }
        val into = digits[view]?.takeIf { it.full[0].width == view.width && it.full[0].height == view.height }
            ?: Digits(view.width, view.height).also { digits[view] = it }
        val full = into.full[into.turn xor 1]
        full.eraseColor(0)
        pending = into
        pendingLook = look
        return Canvas(full)
    }

    private val shaping = arrayOf("mText", "weight", "width", "height", "textSizePx", "mFontStyle",
        "mColonAlpha", "mDrawTextX", "mDrawTextY")

    /** Everything the digits' shape comes from, or null for a clock that does not say. */
    private fun lookOf(view: View): String? = runCatching {
        shaping.joinToString("|", "${view.width}x${view.height}|${parts["clock"]?.get(1)}|") {
            Xp.getObjectField(view, it).toString()
        }
    }.getOrNull()

    /** After the clock drew into [clockCanvas]: its glass, on the real [canvas]. */
    @JvmStatic fun clockDrawn(view: View, canvas: Canvas) {
        pending?.let { readDigits(view, it) }
        pending = null
        if (worn[view]?.mask == null) return
        // HyperOS's material on the digits keeps only the shape of what we draw and repaints it.
        val mode = blurMode(view)
        if (mode != 0) {
            plain[view] = mode
            setBlurMode(view, 0)
        }
        paint(view, canvas)
    }

    private fun readDigits(view: View, into: Digits) {
        val next = into.turn xor 1
        val full = into.full[next]
        val small = into.small[next]
        small.eraseColor(0)
        Canvas(small).drawBitmap(full, null, Rect(0, 0, small.width, small.height), shrink)
        val bytes = into.bytes
        small.copyPixelsToBuffer(ByteBuffer.wrap(bytes))
        var top = 0
        for (b in bytes) top = maxOf(top, b.toInt() and 255)
        if (top == 0) return
        if (!isWorn(view) && !wear(view, "clock", background = false)) return
        val item = worn[view] ?: return
        item.read = SystemClock.uptimeMillis()
        item.look = pendingLook
        val bevel = (parts["clock"]?.get(1) ?: 16f) * view.resources.displayMetrics.density
        val radius = (bevel / 16).toInt().coerceIn(2, 5)
        val print = bytes.contentHashCode() * 31 + radius
        if (print == item.drawn && item.mask != null) return
        item.drawn = print
        // Only the digits' own box is worked on: the view is several times their size.
        val stride = small.rowBytes
        var left = small.width
        var right = -1
        var first = small.height
        var last = -1
        for (i in bytes.indices) if (bytes[i] != 0.toByte()) {
            val x = i % stride
            val y = i / stride
            if (x < left) left = x
            if (x > right) right = x
            if (y < first) first = y
            last = y
        }
        val margin = radius * 2 + 2
        left = maxOf(left - margin, 0)
        first = maxOf(first - margin, 0)
        val across = minOf(right + margin + 1, small.width) - left
        val down = minOf(last + margin + 1, small.height) - first
        // The OEM's colour can be faint; the shape is what is wanted.
        val shape = IntArray(across * down) {
            minOf((bytes[(first + it / across) * stride + left + it % across].toInt() and 255) * 255 / top, 255)
        }
        // How deep inside the digit, a smooth slope for the lens.
        val depth = blur(blur(shape, across, radius), across, radius)
        bytes.fill(0)
        for (i in depth.indices) bytes[(first + i / across) * stride + left + i % across] = depth[i].toByte()
        small.copyPixelsFromBuffer(ByteBuffer.wrap(bytes))
        into.turn = next
        item.ink.set(left * 4f, first * 4f, (left + across) * 4f, (first + down) * 4f)
        item.gain = 255f / top
        item.mask = BitmapShader(full, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
            .apply { filterMode = BitmapShader.FILTER_MODE_LINEAR }
        item.deep = BitmapShader(small, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
            filterMode = BitmapShader.FILTER_MODE_LINEAR
            setLocalMatrix(Matrix().apply { setScale(4f, 4f) })
        }
    }

    /** A box blur, across then down. Past the edges is nothing, or with [stretch] the edge itself. */
    fun blur(from: IntArray, width: Int, radius: Int, stretch: Boolean = false): IntArray {
        val height = from.size / width
        fun pass(source: IntArray, lines: Int, length: Int, step: Int, stride: Int): IntArray {
            val out = IntArray(source.size)
            val window = radius * 2 + 1
            for (line in 0 until lines) {
                val start = line * stride
                fun at(i: Int) = if (stretch || i in 0 until length)
                    source[start + i.coerceIn(0, length - 1) * step] else 0
                var sum = 0
                for (i in -radius..radius) sum += at(i)
                for (i in 0 until length) {
                    out[start + i * step] = sum / window
                    sum += at(i + radius + 1)
                    sum -= at(i - radius)
                }
            }
            return out
        }
        return pass(pass(from, height, width, 1, width), width, height, width, 1)
    }

    /** The clock redraws only when told to: after a switch, or once there is a picture. */
    fun redrawClocks() = Main.main().post { clocks.toList().forEach { it.invalidate() } }

    // The lens of HyperLiquidGlass, drawn straight to the view: no layer of its own per part.
    // shortcut: 24 taps show as grain past a blur of about 20 dp.
    private const val LENS = """
uniform shader art;
uniform shader mask, deep;
uniform float gain;
uniform float2x2 turn;
uniform float2 move, light;
uniform float4 box;
uniform shader soft;
uniform float softScale, artScale, shaped, radius, bevel, refraction, blur, dispersion, saturation, tint, highlight, dim;

float3 behind(float2 at) {
    at = turn * at + move;
    if (blur < 0.5) return art.eval(at * artScale).rgb;
    float3 sum = float3(0.0);
    for (int i = 0; i < 24; i++) {
        float a = float(i) * 2.39996;
        float r = blur * sqrt((float(i) + 0.5) / 24.0);
        sum += soft.eval((at + float2(cos(a), sin(a)) * r) * softScale).rgb;
    }
    // Under a few pixels the small copy alone would be a jump from the sharp one.
    float3 frosted = sum / 24.0;
    return blur < 12.0 ? mix(art.eval(at * artScale).rgb, frosted, blur / 12.0) : frosted;
}

half4 main(float2 at) {
    float2 halfSize = box.zw * 0.5;
    float2 p = at - box.xy - halfSize;
    float cover, x, line, edge;
    float2 normal;
    float shadow = 0.0;
    // The curve is a band along the edge, never the whole part: the middle of clear glass is flat.
    float band = min(bevel, min(halfSize.x, halfSize.y) * 0.55);
    if (shaped > 0.5) {
        float2 m = at - box.xy;
        float2 here = float2(deep.eval(m).a, min(mask.eval(m).a * gain, 1.0));
        cover = here.y;
        // The digits have room around them for the faint shade that sets them off the ground.
        shadow = 0.2 * highlight * deep.eval(m - float2(0.0, 6.0)).a;
        if (cover <= 0.0) return half4(0.0, 0.0, 0.0, half(shadow));
        float2 slant = float2(deep.eval(m + float2(4.0, 0.0)).a - deep.eval(m - float2(4.0, 0.0)).a,
            deep.eval(m + float2(0.0, 4.0)).a - deep.eval(m - float2(0.0, 4.0)).a);
        normal = length(slant) > 0.004 ? -normalize(slant) : float2(0.0);
        x = clamp(2.0 * (1.0 - here.x), 0.0, 1.0);
        // The rim is measured from the outline itself, as far in as the other parts' rim goes.
        float2 w = float2(1.8, 0.0);
        edge = 0.0;
        line = 1.0 - min(1.0, gain * min(min(mask.eval(m + w).a, mask.eval(m - w).a),
            min(mask.eval(m + w.yx).a, mask.eval(m - w.yx).a)));
    } else {
        float2 q = abs(p) - (halfSize - float2(radius));
        float d = length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - radius;
        cover = clamp(0.5 - d, 0.0, 1.0);
        if (cover <= 0.0) return half4(0.0);
        x = 1.0 - clamp(-d / band, 0.0, 1.0);
        float r = min(radius * 1.5, min(halfSize.x, halfSize.y));
        float2 o = abs(p) - (halfSize - float2(r));
        float2 away = (o.x > 0.0 || o.y > 0.0) ? normalize(max(o, 0.0))
            : float2(step(o.y, o.x), 1.0 - step(o.y, o.x));
        normal = sign(p) * away;
        edge = 1.0 - smoothstep(0.7, 2.0, -d);
        line = 1.0 - smoothstep(1.0, 3.0, -d);
    }
    float slope = 1.0 - sqrt(1.0 - x * x);
    // Past its own width the edge folds back what it shows, as thick glass does; not much past it.
    float reach = (shaped > 0.5 ? bevel : band) * 1.6;
    float2 bend = -normal * slope * min(refraction, reach);
    float3 color = behind(at + bend);
    if (dispersion > 0.0 && slope > 0.01) {
        color.r = behind(at + bend * (1.0 - dispersion)).r;
        color.b = behind(at + bend * (1.0 + dispersion)).b;
    }
    color = mix(float3(dot(color, float3(0.213, 0.715, 0.072))), color, saturation);
    // Above zero it lightens. Below, the glass goes against its ground: darker over a pale one,
    // lighter over a deep one, so it stands apart from either.
    float pale = smoothstep(0.35, 0.85, dot(color, float3(0.213, 0.715, 0.072)));
    color = mix(color, float3(tint >= 0.0 ? 1.0 : 1.0 - pale), abs(tint));
    float facing = dot(normal, light);
    // As iOS 27 rims its glass: a thin bright line where the light's axis meets the edge (top and
    // bottom), a hair of black where it does not (the sides), and hardly any glow inside.
    // A digit is mostly upright strokes: left dark at the sides, as the capsule's are, it would
    // have next to no rim. Its rim goes all the way round, brightest at top and bottom.
    float lit = shaped > 0.5 ? 0.22 + 0.4 * facing * facing : facing * facing;
    float dark = edge * (1.0 - lit);
    color = mix(color, float3(0.0), 0.5 * highlight * dark);
    color += highlight * (line * (1.0 - dark) * (0.08 + 0.87 * lit) + x * x * (0.02 + 0.12 * lit));
    return half4(half3(clamp(color, 0.0, 1.0) * dim) * half(cover), half(cover + shadow * (1.0 - cover)));
}
"""
}

/**
 * What is on screen behind SystemUI's own windows, at [scale], and blurred if [soft].
 */
internal class GlassBehind private constructor(
    val scale: Float, private val soft: Boolean, private val wanted: () -> Boolean, private val fresh: () -> Unit,
) {
    companion object {
        /** The wallpaper, on the lock screen. */
        val lock = GlassBehind(.5f, false, SystemLiquidGlass::wanted, SystemLiquidGlass::redrawAll)

        /**
         * Behind the control center. The picture leaves out SystemUI's windows, its blurred ground
         * among them, so it is blurred here to stand for that ground.
         */
        val shade = GlassBehind(1 / 16f, true, { true }, SystemLiquidGlass::redrawShade)
    }

    private var taken = 0L

    /** Between pictures: a tenth of a second, up to half a second while nothing behind changes. */
    @Volatile private var gap = 100L

    /** For every frame a part is on screen. */
    fun keepFresh() {
        if (SystemClock.uptimeMillis() - taken >= gap) take()
    }

    var picture: BitmapShader? = null
        private set

    /** The picture again, small and smooth, for frosted glass. */
    var frosted: BitmapShader? = null
        private set
    var frostedScale = 0f
        private set
    private var bitmaps = ArrayDeque<Bitmap>()
    private var until = 0L
    private var busy = false
    private var broken = false

    /** A new picture now, and more for [ms] while the wallpaper moves. */
    fun refresh(ms: Long) {
        Main.main().post {
            until = maxOf(until, SystemClock.uptimeMillis() + ms)
            take()
        }
    }

    private fun take() {
        if (busy || broken || !wanted()) return
        busy = true
        taken = SystemClock.uptimeMillis()
        runCatching(::capture).onFailure {
            broken = true
            Xp.w("MCGlass: no screen capture: $it")
        }
    }

    private fun read(shot: Any?): Bitmap? = runCatching {
        val bitmap = shot?.let { Xp.callMethod(it, "asBitmap") as Bitmap? }
        if (soft && bitmap != null) softened(bitmap) else bitmap
    }.getOrNull()

    /** A quarter of the picture each way, halved twice so that nothing is skipped. */
    private fun shrunk(picture: Bitmap): Bitmap {
        var small = picture.copy(Bitmap.Config.ARGB_8888, false)
        repeat(2) { small = Bitmap.createScaledBitmap(small, small.width / 2, small.height / 2, true) }
        return small
    }

    /** The last picture's pixels: the same ones again are no reason to redraw anything. */
    private var seen = 0

    /** Null when nothing changed. */
    private fun softened(hard: Bitmap): Bitmap? {
        val copy = hard.copy(Bitmap.Config.ARGB_8888, false)
        hard.recycle()
        val width = copy.width
        val height = copy.height
        val pixels = IntArray(width * height)
        copy.getPixels(pixels, 0, width, 0, 0, width, height)
        copy.recycle()
        val print = pixels.contentHashCode()
        if (print == seen) {
            gap = minOf(gap * 2, 500)
            return null
        }
        seen = print
        gap = 100
        val out = IntArray(pixels.size) { -0x1000000 }
        for (shift in intArrayOf(16, 8, 0)) {
            var channel = IntArray(pixels.size) { pixels[it] ushr shift and 255 }
            repeat(2) { channel = SystemLiquidGlass.blur(channel, width, 2, stretch = true) }
            for (i in out.indices) out[i] = out[i] or (channel[i] shl shift)
        }
        return Bitmap.createBitmap(out, width, height, Bitmap.Config.ARGB_8888)
    }


    private fun got(bitmap: Bitmap?, small: Bitmap?) {
        busy = false
        if (bitmap != null) {
            picture = BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
                .apply { filterMode = BitmapShader.FILTER_MODE_LINEAR }
            // Left to the collector: a frame on its way may still read the last one.
            frosted = small?.let {
                frostedScale = scale * it.width / bitmap.width
                BitmapShader(it, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
                    .apply { filterMode = BitmapShader.FILTER_MODE_LINEAR }
            }
            bitmaps.addLast(bitmap)
            // The last frames may still be on their way to the screen.
            if (bitmaps.size > 4) bitmaps.removeFirst().recycle()
            fresh()
        }
        if (SystemClock.uptimeMillis() < until) Main.main().postDelayed(::take, 25)
    }

    private fun capture() {
        val api = runCatching { Class.forName("android.window.ScreenCaptureInternal") }
            .getOrElse { Class.forName("android.window.ScreenCapture") }.name
        val args = Class.forName("$api\$CaptureArgs")
        val builderClass = Class.forName("$api\$CaptureArgs\$Builder")
        val listenerClass = Class.forName("$api\$ScreenCaptureListener")
        val float = Float::class.javaPrimitiveType
        val windows = ourWindows()
        val builder = builderClass.getDeclaredConstructor().apply { isAccessible = true }.newInstance()
        builderClass.getMethod("setFrameScale", float, float).invoke(builder, scale, scale)
        builderClass.getMethod("setExcludeLayers", Array<SurfaceControl>::class.java)
            .invoke(builder, windows.mapNotNull { it.second }.toTypedArray())
        // HyperOS goes by layer names, and only in this mode: without it our own glass is in the
        // picture, bent again by every new one.
        runCatching {
            val int = Int::class.javaPrimitiveType
            builderClass.getMethod("setCaptureMode", int).invoke(builder, 1)
            builderClass.getMethod("setMiCaptureMode", int).invoke(builder, 1)
            builderClass.getMethod("setExcludeOrIncludeLayerNames", Array<String>::class.java)
                .invoke(builder, windows.map { it.first + "#" }.toTypedArray())
        }
        val listener = listenerClass.getConstructor(ObjIntConsumer::class.java)
            .newInstance(ObjIntConsumer<Any?> { shot, _ ->
                val bitmap = read(shot)
                val small = bitmap?.takeIf { !soft && SystemLiquidGlass.frosting() }
                    ?.let { runCatching { shrunk(it) }.getOrNull() }
                Main.main().post { got(bitmap, small) }
            })
        val global = Class.forName("android.view.WindowManagerGlobal")
        val service = global.getMethod("getWindowManagerService").invoke(null)!!
        Class.forName("android.view.IWindowManager")
            .getMethod("captureDisplay", Int::class.javaPrimitiveType, args, listenerClass)
            .invoke(service, 0, builderClass.getMethod("build").invoke(builder), listener)
    }

    /** Title and surface of every window of this process. */
    private fun ourWindows(): List<Pair<String, SurfaceControl?>> {
        val global = Class.forName("android.view.WindowManagerGlobal")
        val roots = Xp.getObjectField(global.getMethod("getInstance").invoke(null)!!, "mRoots") as List<*>
        return roots.filterNotNull().map { root ->
            val title = (Xp.getObjectField(root, "mWindowAttributes") as WindowManager.LayoutParams).title
            title.toString() to (Xp.callMethod(root, "getSurfaceControl") as? SurfaceControl)?.takeIf { it.isValid }
        }.filter { it.first.isNotEmpty() }
    }
}
