// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 Lewewe (HyperMusicCover-Enhanced, https://github.com/Lewewe/HyperMusicCover-Enhanced)
package com.os4.musiccover

import android.animation.ValueAnimator
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.TypedValue
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.PathInterpolator
import android.widget.ImageView
import android.widget.TextView
import kotlin.math.abs

/**
 * HyperOS's media seek row on the MIX Flip's outer card, which the OEM draws without one:
 * elapsed time, the bar, total time on one line between the header and the buttons (the
 * buttons move down to make the room). The bar is SystemUI's own HyperProgressSeekBar look
 * (raw/music_player_tracker with its glowing head), taken as HyperImmersive takes it; it grows
 * while a finger scrubs it, and glides to a jump it did not make itself.
 */
internal class FlipProgress(
    private val item: ViewGroup,
    private val album: View,
    private val end: View,
    private val action: ImageView,
    private val title: TextView,
    bg: View?,
    private val controller: () -> MediaController?,
) : Drawable(), Runnable, View.OnAttachStateChangeListener, View.OnTouchListener {
    private val main = Handler(Looper.getMainLooper())
    private val res = item.resources
    private val dens = res.displayMetrics.density
    private val r = Rect()
    private val bar = RectF()
    private var fraction = -1f
    private var duration = 0L
    private var playing = false

    private var grip = 0f
    private var gripAnim: ValueAnimator? = null
    private var scrub = Float.NaN
    private var seekHold = Float.NaN
    private var seekHoldUntil = 0L
    private var barF = Float.NaN
    private var glideFrom = 0f
    private var glideAt = 0L
    private val glideEase = PathInterpolator(0.2f, 0f, 0f, 1f)

    private val time = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 11f, res.displayMetrics)
        typeface = Typeface.create("mipro-regular", Typeface.NORMAL)
        fontFeatureSettings = "tnum"
    }
    private val own = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND; style = Paint.Style.STROKE }
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        colorFilter = ColorMatrixColorFilter(ColorMatrix(floatArrayOf(BAR_GAIN, 0f, 0f, 0f, 0f, 0f, BAR_GAIN, 0f, 0f, 0f,
            0f, 0f, BAR_GAIN, 0f, 0f, 0f, 0f, 0f, BAR_GAIN, 0f)))
    }
    private val shader: RuntimeShader? = runCatching {
        val raw = res.getIdentifier("music_player_tracker", "raw", "com.android.systemui")
        val img = res.getIdentifier("miuix_hyper_progressbar_light_head", "drawable", "com.android.systemui")
        val head = BitmapFactory.decodeResource(res, img)
        RuntimeShader(res.openRawResource(raw).bufferedReader().use { it.readText() }).apply {
            setInputShader("uTex", BitmapShader(head, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP))
            setFloatUniform("uHeadSize", head.width.toFloat(), head.height.toFloat())
            setFloatUniform("uHeadGlowAlpha", GLOW / BAR_GAIN)
            setFloatUniform("uTime", 0f)
            setIntUniform("uIsRtl", 0)
        }
    }.getOrNull()

    /** Declared before init, which adds it: Kotlin sets properties in order. */
    private val hit = View(item.context)

    init {
        // Everything that can fail first: a half-made bar must never be drawn or laid out.
        wrapTouch()
        // The room for the row: the button row (all three hang off action2's top) moves down.
        val row = (ROW_DP * dens).toInt()
        (action.layoutParams as? ViewGroup.MarginLayoutParams)?.let {
            it.topMargin += row
            action.layoutParams = it
        }
        // The background has a fixed height of its own: it grows by the same.
        bg?.layoutParams?.let { if (it.height > 0) { it.height += row; bg.layoutParams = it } }
        item.overlay.add(this)
        item.addOnAttachStateChangeListener(this)
        if (item.isAttachedToWindow) run()
    }

    override fun onViewAttachedToWindow(v: View) { main.removeCallbacks(this); run() }
    override fun onViewDetachedFromWindow(v: View) { main.removeCallbacks(this) }

    override fun run() {
        if (!item.isAttachedToWindow) return
        val c = controller()
        val s = c?.playbackState
        val d = c?.metadata?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0L
        if (d > 0L) duration = d
        playing = s?.state == PlaybackState.STATE_PLAYING
        fraction = if (s == null || duration <= 0L) -1f else {
            var p = s.position
            if (playing && s.lastPositionUpdateTime > 0L)
                p += ((SystemClock.elapsedRealtime() - s.lastPositionUpdateTime) * s.playbackSpeed).toLong()
            (p.toFloat() / duration).coerceIn(0f, 1f)
        }
        invalidateSelf()
        main.postDelayed(this, if (playing) 500L else 2000L)
    }

    private fun rect(v: View) = r.also { v.getDrawingRect(it); item.offsetDescendantRectToMyCoords(v, it) }

    /** Between the artwork's bottom and the button glyphs' top, from the artwork's left to the output button's right. */
    private fun place(thick: Float, timeW: Float) {
        val left = rect(album).left.toFloat()
        val top = r.bottom.toFloat()
        val right = rect(end).right.toFloat()
        val a = rect(action)
        val avail = (action.height - action.paddingTop - action.paddingBottom).toFloat()
        val glyph = action.drawable?.let { d ->
            val w = (action.width - action.paddingLeft - action.paddingRight).toFloat()
            if (d.intrinsicWidth > 0 && d.intrinsicHeight > 0) minOf(avail, w * d.intrinsicHeight / d.intrinsicWidth) else avail
        } ?: avail
        val iconTop = a.top + action.paddingTop + (avail - glyph) / 2f
        val y = (top + iconTop) / 2f
        val gap = 10f * dens
        hit.translationY = y - hit.top - hit.height / 2f
        bar.set(left + timeW + gap, y - thick / 2f, right - timeW - gap, y + thick / 2f)
    }

    /** A fault here must cost the bar, never SystemUI: a throw in draw is a crash loop. */
    private var broken = false
    override fun draw(canvas: Canvas) {
        if (broken) return
        try { drawRow(canvas) } catch (t: Throwable) { broken = true; bar.setEmpty(); Xp.log("Media card: outer seek row draw failed: $t") }
    }

    private fun drawRow(canvas: Canvas) {
        if (fraction < 0f || duration <= 0L) { bar.setEmpty(); return }
        val now = SystemClock.uptimeMillis()
        if (!seekHold.isNaN() && (now > seekHoldUntil || abs(fraction - seekHold) < 0.01f)) seekHold = Float.NaN
        val target = (if (!scrub.isNaN()) scrub else if (!seekHold.isNaN()) seekHold else fraction).coerceIn(0f, 1f)
        if (scrub.isNaN() && !barF.isNaN() && abs(target - barF) > GLIDE_JUMP && now - glideAt >= GLIDE_MS) {
            glideFrom = barF; glideAt = now
        }
        val g = ((now - glideAt) / GLIDE_MS.toFloat()).coerceIn(0f, 1f)
        val f = if (scrub.isNaN() && g < 1f) glideFrom + (target - glideFrom) * glideEase.getInterpolation(g) else target
        barF = f
        if (g < 1f || gripAnim?.isRunning == true) item.postInvalidateOnAnimation()

        val total = clock(duration)
        val timeW = time.measureText(if (total.length > 5) total else "00:00")
        val thick = dens * (6f + 6f * grip)
        place(thick, timeW)
        val cy = bar.centerY()
        val rs = shader
        if (rs != null) {
            val cw = bar.width()
            val ch = thick * 38f / 6f
            rs.setFloatUniform("uResolution", cw, ch)
            rs.setFloatUniform("uTrackCanvasSize", cw, ch)
            rs.setFloatUniform("uTrackPosition", 0f, ch / 2f)
            rs.setFloatUniform("uTrackSize", cw, thick)
            rs.setFloatUniform("uTrackProgress", f)
            trackPaint.shader = rs
            canvas.save()
            canvas.translate(bar.left, cy - ch / 2f)
            canvas.drawRect(0f, 0f, cw, ch, trackPaint)
            canvas.restore()
        } else ownTrack(canvas, cy, thick, f)

        time.color = title.currentTextColor
        time.alpha = (150 + 80 * grip).toInt()
        val base = cy - (time.ascent() + time.descent()) / 2f
        time.textAlign = Paint.Align.RIGHT
        canvas.drawText(clock((f * duration).toLong()), bar.left - 10f * dens, base, time)
        time.textAlign = Paint.Align.LEFT
        canvas.drawText(total, bar.right + 10f * dens, base, time)
    }

    /** The fallback when SystemUI's shader cannot be had. */
    private fun ownTrack(c: Canvas, y: Float, thick: Float, f: Float) {
        val rad = thick / 2f
        own.strokeWidth = thick
        own.shader = null
        own.color = title.currentTextColor
        own.alpha = 0x26
        c.drawLine(bar.left + rad, y, bar.right - rad, y, own)
        if (f <= 0f) return
        val head = bar.left + rad + (bar.width() - thick) * f
        val a = (128 + (230 - 128) * grip).toInt()
        val col = title.currentTextColor and 0xFFFFFF
        own.shader = LinearGradient(bar.left, y, head + rad, y, col or ((a * .45f).toInt() shl 24), col or (a shl 24), Shader.TileMode.CLAMP)
        c.drawLine(bar.left + rad, y, head, y, own)
        own.shader = null
    }

    private fun clock(ms: Long): String {
        val t = (ms / 1000).coerceAtLeast(0)
        return if (t >= 3600) "%d:%02d:%02d".format(t / 3600, t / 60 % 60, t % 60) else "%02d:%02d".format(t / 60, t % 60)
    }

    private fun setGrip(on: Boolean) {
        gripAnim?.cancel()
        gripAnim = ValueAnimator.ofFloat(grip, if (on) 1f else 0f).apply {
            duration = 220
            interpolator = PathInterpolator(0.25f, 0.1f, 0.25f, 1f)
            addUpdateListener { grip = it.animatedValue as Float; invalidateSelf() }
            start()
        }
    }

    /**
     * The card's own touch handling never hands us a touch, so a see-through strip on top of the
     * card's children, over the row, takes it first; anything off the bar falls through.
     */
    private fun wrapTouch() {
        item.addView(hit, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (HIT_DP * dens).toInt()))
        hit.setOnTouchListener(this)
    }

    override fun onTouch(v: View, ev: MotionEvent): Boolean {
        // In the card's coordinates, as the bar is.
        val e = MotionEvent.obtain(ev).apply { offsetLocation(hit.left + hit.translationX, hit.top + hit.translationY) }
        try { return track(e) } finally { e.recycle() }
    }

    private fun track(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val slack = 14f * dens
                if (!bar.isEmpty && e.y in bar.top - slack..bar.bottom + slack && e.x in bar.left - slack..bar.right + slack) {
                    item.parent?.requestDisallowInterceptTouchEvent(true)
                    setGrip(true)
                    scrub(e.x)
                    return true
                }
            }
            MotionEvent.ACTION_MOVE -> if (!scrub.isNaN()) { scrub(e.x); return true }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (!scrub.isNaN()) {
                val f = scrub
                scrub = Float.NaN
                setGrip(false)
                if (e.actionMasked == MotionEvent.ACTION_UP && duration > 0L) {
                    seekHold = f; seekHoldUntil = SystemClock.uptimeMillis() + 1500
                    controller()?.transportControls?.seekTo((f * duration).toLong())
                }
                invalidateSelf()
                return true
            }
        }
        return false
    }

    private fun scrub(x: Float) {
        scrub = ((x - bar.left) / bar.width()).coerceIn(0f, 1f)
        invalidateSelf()
    }

    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(colorFilter: ColorFilter?) {}
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT

    private companion object {
        /** The seek row's height, added above the buttons. */
        const val ROW_DP = 30f
        /** The touch strip's height, centred on the bar. */
        const val HIT_DP = 34f
        /** HyperImmersive's: the shader's bar lifted, its head's glow held back. */
        const val BAR_GAIN = 1.45f
        const val GLOW = 0.5f
        const val GLIDE_JUMP = 0.02f
        const val GLIDE_MS = 450L
    }
}
