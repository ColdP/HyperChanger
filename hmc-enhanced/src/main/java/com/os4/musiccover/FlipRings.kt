// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 Lewewe (HyperMusicCover-Enhanced, https://github.com/Lewewe/HyperMusicCover-Enhanced)
package com.os4.musiccover

import android.animation.ValueAnimator
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.Shader
import android.media.AudioManager
import android.os.PowerManager
import android.view.View
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator

/**
 * The MIX Flip's outer screen: the music volume as a ring round the upper lens (the lower one with
 * the screen turned), shown on a change, and the track's progress round the other lens while a
 * track is up. Each ring comes out of its lens, growing from under its edge and sharpening from a
 * blur, and goes back in. Drawn in a window of their own over everything, which takes no touches.
 */
internal object FlipRings {
    private var view: RingsView? = null
    /** The rings' window stands on the outer screen (its lens slab in the insets). */
    @Volatile var onOuter = false
    /** The stream the volume controller last saw change; its show request follows on the same thread. */
    @Volatile private var lastStream = -1

    /** The volume ring takes the music volume's place: the OEM's panel is not asked up for it there. */
    fun install(loader: ClassLoader) {
        val ctl = "com.android.systemui.volume.VolumeDialogControllerImpl"
        runCatching {
            Xp.hookAll(Xp.findClass(ctl, loader), "onVolumeChangedW") { chain ->
                lastStream = chain.args.getOrNull(0) as? Int ?: -1
                chain.proceed()
            }
            Xp.hookAll(Xp.findClass("$ctl\$C", loader), "onShowRequested") { chain ->
                // Reason 1: a volume key.
                if (chain.args.getOrNull(0) == 1 && lastStream == AudioManager.STREAM_MUSIC
                    && Main.sFlipVolRing && onOuter) null else chain.proceed()
            }
        }.onFailure { Xp.log(Main.TAG + "flip volume panel left as it is: $it") }
    }

    /** Main thread: the window up while either ring is on, gone when both are off. */
    @android.annotation.SuppressLint("WrongConstant") // SystemUI can use the hidden secure system overlay type.
    fun ensure(context: Context) {
        val want = Main.sFlipVolRing || Main.sFlipProgRing
        val v = view
        if (!want) {
            if (v != null) {
                view = null
                runCatching { v.context.getSystemService(WindowManager::class.java).removeViewImmediate(v) }
            }
            return
        }
        if (v != null) { v.settings(); return }
        // A window context of its own: through the lock screen's context the window became its
        // attached dialog, and went with it once unlocked.
        val wc = runCatching { context.applicationContext.createWindowContext(context.display!!, 2015, null) }
            .getOrDefault(context.applicationContext)
        val ring = RingsView(wc)
        val lp = WindowManager.LayoutParams(
            -1, -1, 2015 /* TYPE_SECURE_SYSTEM_OVERLAY */,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                or WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT,
        ).apply {
            title = "HMCFlipRings"
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            setFitInsetsTypes(0)
        }
        runCatching { wc.getSystemService(WindowManager::class.java).addView(ring, lp); view = ring }
            .onFailure { Xp.log(Main.TAG + "flip rings window not added: $it") }
    }
}

private class RingsView(context: Context) : View(context) {
    private val audio = context.getSystemService(AudioManager::class.java)
    private val power = context.getSystemService(PowerManager::class.java)
    private val volume = LensRing(resources.displayMetrics.density)
    private val progress = LensRing(resources.displayMetrics.density)
    private val slab = RectF()

    private val volShown = Level(); private var volFrac = Float.NaN
    private var volSlide: ValueAnimator? = null
    private val progShown = Level()

    private val hideVolume = Runnable { volShown.to(0f, HIDE_MS) }
    private val tick = object : Runnable {
        override fun run() {
            settings()
            if (progShown.target > 0f) invalidate()
            if (isAttachedToWindow && Main.sFlipProgRing && power.isInteractive) postDelayed(this, TICK_MS)
        }
    }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            when (i.action) {
                VOLUME_CHANGED -> if (i.getIntExtra(EXTRA_STREAM, -1) == AudioManager.STREAM_MUSIC) volumeChanged()
                Intent.ACTION_SCREEN_OFF -> { volShown.to(0f, 0L); settings() }
                Intent.ACTION_SCREEN_ON -> { removeCallbacks(tick); post(tick) }
            }
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        context.registerReceiver(receiver, IntentFilter().apply {
            addAction(VOLUME_CHANGED); addAction(Intent.ACTION_SCREEN_ON); addAction(Intent.ACTION_SCREEN_OFF)
        }, Context.RECEIVER_EXPORTED)
        post(tick)
    }

    override fun onDetachedFromWindow() {
        runCatching { context.unregisterReceiver(receiver) }
        removeCallbacks(tick); removeCallbacks(hideVolume)
        volShown.to(0f, 0L); progShown.to(0f, 0L); volSlide?.cancel()
        super.onDetachedFromWindow()
    }

    /** The switches and the track, read again: the progress ring follows whether one is up. */
    fun settings() {
        if (!Main.sFlipVolRing) { removeCallbacks(hideVolume); volShown.to(0f, HIDE_MS) }
        val prog = Main.sFlipProgRing && power.isInteractive && LockLyrics.loaded() && LockLyrics.durationMs() > 0L
        if ((if (prog) 1f else 0f) != progShown.target) progShown.to(if (prog) 1f else 0f, if (prog) SHOW_MS else HIDE_MS)
        if (Main.sFlipProgRing && power.isInteractive) { removeCallbacks(tick); postDelayed(tick, TICK_MS) }
    }

    private fun volumeNow(): Float {
        val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        return if (max <= 0) 0f else audio.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() / max
    }

    private fun volumeChanged() {
        if (!Main.sFlipVolRing || !power.isInteractive) return
        val to = volumeNow()
        if (volFrac.isNaN() || volShown.value == 0f) volFrac = to
        else {
            volSlide?.cancel()
            volSlide = ValueAnimator.ofFloat(volFrac, to).apply {
                duration = SLIDE_MS
                interpolator = DecelerateInterpolator(1.5f)
                addUpdateListener { volFrac = it.animatedValue as Float; invalidate() }
                start()
            }
        }
        if (volShown.target != 1f) volShown.to(1f, SHOW_MS)
        removeCallbacks(hideVolume)
        postDelayed(hideVolume, HOLD_MS)
    }

    override fun onDraw(canvas: Canvas) {
        if (!lenses()) return
        // The offsets are upright pixels: turned, they run the other way on the canvas.
        val turn = if (slab.bottom >= height - 1) 1f else -1f
        val edgeX = if (slab.right >= width - 1) slab.right - LENS_IN else slab.left + LENS_IN
        // Upright the slab runs up from the bottom edge, the volume's lens its upper one; turned,
        // it hangs from the top and the same lens is the lower one.
        val fromBottom = slab.bottom >= height - 1
        val x = edgeX + RING_DX * turn
        val volY = (if (fromBottom) slab.top + VOL_END else slab.bottom - VOL_END) + VOL_DY * turn
        val progY = (if (fromBottom) slab.bottom - PROG_END else slab.top + PROG_END) + PROG_DY * turn
        if (!volFrac.isNaN()) volume.draw(canvas, width, height, x, volY, volShown.value, volFrac)
        val dur = LockLyrics.durationMs()
        if (dur > 0L) progress.draw(canvas, width, height, x, progY, progShown.value,
            (LockLyrics.positionMs() / dur.toFloat()).coerceIn(0f, 1f))
    }

    /** The outer screen's lens slab from the window's cutout; false on any other screen. */
    private fun lenses(): Boolean {
        FlipRings.onOuter = false
        val cut = rootWindowInsets?.displayCutout ?: return false
        // shortcut: the screen upright or turned 180 only; a sideways slab draws nothing.
        val r = cut.boundingRects.firstOrNull { it.width() > width / 4 && it.height() > height / 3 && it.height() > it.width() }
            ?: return false
        slab.set(r)
        FlipRings.onOuter = true
        return true
    }

    /** A ring's 0..1 reveal, animated. */
    private inner class Level {
        var value = 0f; var target = 0f
        private var anim: ValueAnimator? = null
        fun to(t: Float, ms: Long) {
            target = t
            anim?.cancel()
            if (ms <= 0L) { value = t; invalidate(); return }
            anim = ValueAnimator.ofFloat(value, t).apply {
                duration = ms
                interpolator = DecelerateInterpolator(1.5f)
                addUpdateListener { value = it.animatedValue as Float; invalidate() }
                start()
            }
        }
    }

    companion object {
        private const val VOLUME_CHANGED = "android.media.VOLUME_CHANGED_ACTION"
        private const val EXTRA_STREAM = "android.media.EXTRA_VOLUME_STREAM_TYPE"
        private const val SHOW_MS = 320L
        private const val HIDE_MS = 420L
        private const val HOLD_MS = 1600L
        private const val SLIDE_MS = 180L
        private const val TICK_MS = 250L
        // The lenses in the slab (398 x 728 px), from SystemUI's own picture of them on ruyi: its
        // tiny_image_camera_n8 (380 x 764, circles r 186.5 at y 190.5 and 574.5) fitted into the
        // tiny_camera_two_circle_n8 box (99.05 x 202.86 dp at sw358) 8.57 dp in from the corner.
        private const val LENS_IN = 189f    // centre from the screen's edge side
        private const val VOL_END = 207f    // the far lens's centre from the slab's inner end
        private const val PROG_END = 195f   // the near lens's centre from the screen's edge
        // Lined up by eye against the real lenses on a MIX Flip.
        private const val RING_DX = -10f
        private const val VOL_DY = -37f
        private const val PROG_DY = -4f
    }
}

/** A level as a ring round a lens of [LENS_R]: [shown] brings it out of the lens and back in. */
private class LensRing(private val dens: Float) {
    // Reveal: from under the lens edge (LENS_R) to just outside it.
    private val node = RenderNode("flipLensRing")
    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = Color.argb(70, 255, 255, 255) }
    private val level = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; color = Color.WHITE
    }
    // A new blur per frame is an allocation per frame; steps of 0.25 px look the same.
    private var blurStep = 0f

    fun draw(c: Canvas, w: Int, h: Int, cx: Float, cy: Float, shown: Float, frac: Float) {
        if (shown <= 0f || !c.isHardwareAccelerated) return
        val stroke = STROKE_DP * dens + STROKE_PX
        // Out of the lens: from under its edge to just outside it.
        val r = LENS_R - stroke + stroke * 1.5f * shown
        track.strokeWidth = stroke
        level.strokeWidth = stroke
        val blur = BLUR_DP * dens * (1f - shown)
        node.setPosition(0, 0, w, h)
        val step = if (blur > 0.5f) Math.round(blur * 4f) / 4f else 0f
        if (step != blurStep) {
            blurStep = step
            node.setRenderEffect(if (step > 0f) RenderEffect.createBlurEffect(step, step, Shader.TileMode.DECAL) else null)
        }
        node.alpha = shown
        val rc = node.beginRecording()
        try {
            rc.drawCircle(cx, cy, r, track)
            if (frac > 0f) rc.drawArc(cx - r, cy - r, cx + r, cy + r, -90f, 360f * frac, false, level)
        } finally { node.endRecording() }
        c.drawRenderNode(node)
    }

    companion object {
        private const val LENS_R = 158f + 11f  // the lens edge, plus the size tuned on the phone
        private const val BLUR_DP = 10f
        private const val STROKE_DP = 1.5f
        private const val STROKE_PX = 5f       // thickness tuned on the phone
    }
}
