// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 Lewewe (HyperMusicCover-Enhanced, https://github.com/Lewewe/HyperMusicCover-Enhanced)
package com.os4.musiccover

import android.animation.ValueAnimator
import android.graphics.Bitmap
import android.graphics.Camera
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.Shader
import android.graphics.drawable.BitmapDrawable
import android.media.session.MediaController
import android.media.session.PlaybackState
import android.os.SystemClock
import android.view.Choreographer
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.ImageView

/**
 * A tap on the MIX Flip outer card's artwork opens it big, the inner lock screen's big cover on
 * the outer one: the artwork flies out of the thumbnail along the inner morph's bowed path and
 * spring (CoverMorphMotion) into a square above the card, as wide as it, and lands with the inner
 * square's shadow, rim and corners (CoverCardLayer, CoverCardStyle). Paused it rests at the inner
 * square's smaller size (CardSpring), and a new song turns it over as the inner one does. Another
 * tap on it closes it back into the thumbnail.
 *
 * Drawn by a view of its own over the list, in the list's full-screen parent, not by scaling the
 * OEM's thumbnail: that one is a small hardware layer, clipped by the card, ringed by its rim and
 * flipped by the OEM with a scaleX of its own. The thumbnail is only hidden while this is out.
 */
internal class FlipCover(
    private val item: ViewGroup,
    private val art: View,
    private val image: ImageView,
    private val badge: View?,
    private val texts: List<View>,
    private val bg: View,
    /** Always out, never back in the thumbnail, and no lyric page (RearScreen). */
    private val pinned: Boolean = false,
    private val controller: () -> MediaController?,
) : View(item.context), Choreographer.FrameCallback {
    private val dens = resources.displayMetrics.density
    private val motion = CoverMorphMotion()
    private val spring = CardSpring()
    private var playing = true
    private var track: String? = null
    /** A skip: dimmed and blurred by how far it has shrunk, as the inner square's skip. */
    private var skipping = false
    private var skipContracted = false
    /** Shrunk until the new song's art is in, as the inner square waits for it. */
    private var skipWaiting = false
    private var skipAt = 0L
    private var treatment = 0f
    private val blurNode = RenderNode("flipCoverSkip")
    private var open = false
    /**
     * On the way back, until the thumbnail is in again: the copy dips below the thumbnail's size
     * and bounces back (CoverMorphMotion's landing), and only then does the thumbnail fade in
     * under it, over CoverMorphLayer's THUMB_FADE_MS. Cut at the first touch of zero, the bounce
     * was never seen.
     */
    private var closing = false
    private var revealAt = 0L
    private var ticking = false
    private var lastFrame = 0L

    private var current: Bitmap? = null
    private var previous: Bitmap? = null
    private var flipAngle = 0f
    private var flipTarget = 0f
    private var flipVelocity = 0f
    private var flipFrom = 0f
    private val camera = Camera()
    private val flipMatrix = Matrix()

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val clip = Path()
    private val square = RectF()
    private val src = Rect()
    private val outline = Outline()
    private val loc = IntArray(2)
    private val at = IntArray(2)

    /**
     * The lock screen's lyric page, a second LyricView on the outer screen: the same lines, style
     * and switch (LockLyrics), in the square's place above the card. It gives way while the big
     * cover is out and comes back once the cover is in the thumbnail again.
     */
    private var lyrics: LyricView? = null
    /** The lock screen's Notes button, by the title while the big cover is out: back to the lyrics. */
    private val notes = LyricsSheetDrawable()
    private val notesBox = RectF()
    private var notesShown = false
    /** How far the button is in: it grows, sharpens and fades in or out as the lyrics come and go with a track. */
    private var notesLevel = 0f
    private var notesAnim: ValueAnimator? = null
    private val notesNode = RenderNode("flipCoverNotes")
    /** Pinned, the Notes button put it in to show the lyrics: it stays in until the thumbnail is tapped. */
    private var toLyrics = false
    private val lyricTick = object : Runnable {
        override fun run() {
            val v = lyrics ?: return
            syncNotes()
            if (v.isAttachedToWindow) v.postDelayed(this, LockLyrics.outerTick(v))
        }
    }

    init {
        art.setOnClickListener { toggle() }
        // Held on the thumbnail, the lyrics go or come back, as on the lock screen.
        art.setOnLongClickListener {
            if (pinned || open || closing || !LockLyrics.outerWanted()) return@setOnLongClickListener false
            lyricsHidden = !lyricsHidden
            lyrics?.kick()
            true
        }
        // The card gone (music off, or the screen turned and the list rebuilt): closed at once,
        // and opened again if a card is back soon.
        item.addOnAttachStateChangeListener(object : OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {}
            override fun onViewDetachedFromWindow(v: View) {
                if (open) reopenUntil = SystemClock.uptimeMillis() + REOPEN_MS
                open = false; closing = false
                motion.aim(false); motion.value = 0f; motion.velocity = 0f
                stop()
                apply()
                // Off its parent after the layout pass: removing a child mid-layout crashes it.
                (parent as? ViewGroup)?.let { host -> host.post { if (motion.value == 0f && parent === host) host.removeView(this@FlipCover) } }
                dropLyrics()
            }
        })
        item.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> item.post(::relayout) }
        // The OEM swaps the thumbnail's art and redraws it; a new bitmap is a new song.
        image.viewTreeObserver.addOnPreDrawListener { follow(); true }
    }

    private fun relayout() {
        if (!item.isAttachedToWindow) return
        val alone = (item.parent as? ViewGroup)?.childCount == 1
        if (!open && alone && SystemClock.uptimeMillis() < reopenUntil) {
            // Just back, its art or its parent may not be: tried again on the next layout.
            val bmp = thumbnail() ?: current
            val host = host()
            if (bmp != null && host != null) {
                reopenUntil = 0L
                current = bmp
                open = true; motion.aim(true); motion.value = 1f; motion.velocity = 0f; spring.snap(target())
            } else item.postDelayed(::relayout, 100L)
        }
        if (open && !alone) toggle()
        apply()
        invalidate()
        syncLyrics()
    }

    /** The lyric page up while the card is the list's one row and its lines are in. */
    private fun syncLyrics() {
        // The immersive switch moved: the page is rebuilt, its material is its parent's.
        lyrics?.let { if ((it.parent is LyricGlass) != Main.sHyperGradient) dropLyrics() }
        if (lyrics != null || !item.isAttachedToWindow || !LockLyrics.outerWanted()
            || (item.parent as? ViewGroup)?.childCount != 1) return
        val host = item.parent?.parent as? ViewGroup ?: return
        val v = LyricView(context)
        v.outer = object : LyricView.Outer {
            override fun band(out: FloatArray): Boolean {
                if (!item.isAttachedToWindow || v.width == 0) return false
                v.getLocationInWindow(loc)
                item.getLocationInWindow(at)
                val cardX = at[0] + bg.left - loc[0].toFloat()
                val cardY = at[1] + bg.top - loc[1].toFloat()
                val inset = (art.top - bg.top).toFloat()
                // The big cover's square: from the gap to the nearer side down to above the card.
                out[0] = minOf(cardX, v.width - cardX - bg.width).coerceAtLeast(0f)
                out[1] = cardY - inset
                return out[1] > out[0]
            }

            override fun show(): Float {
                // Fading in as the cover starts back, not after its landing and the thumbnail's fade.
                if (lyrics !== v || open || lyricsHidden || !LockLyrics.outerWanted()
                    || (item.parent as? ViewGroup)?.childCount != 1) return 0f
                var alpha = 1f
                var p: View? = item
                while (p != null && p !== host) { alpha *= p.alpha; p = p.parent as? View }
                return alpha
            }
        }
        lyrics = v
        // Under the big cover's view, so a tap on the open square still reaches it.
        val under = host.indexOfChild(this).takeIf { it >= 0 } ?: -1
        val full = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        if (Main.sHyperGradient) {
            val glass = LyricGlass.over(host)
            host.removeView(glass)
            host.addView(glass, under, full)
            glass.addView(v, full)
            LyricGlass.wear(v, true)
            LyricCompanionOverlay.attach(v, glass)
        } else host.addView(v, under, full)
        v.post(lyricTick)
    }

    private fun dropLyrics() {
        val l = lyrics ?: return
        lyrics = null
        l.removeCallbacks(lyricTick)
        LyricCompanionOverlay.detach(l)
        (l.parent as? ViewGroup)?.let { it.post { it.removeView(l) } }
    }

    private fun host(): ViewGroup? {
        val host = item.parent?.parent as? ViewGroup ?: return null
        if (parent !== host) {
            (parent as? ViewGroup)?.removeView(this)
            host.addView(this, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
        return host
    }

    private fun toggle() {
        // Any toggle settles a tap still waiting for its double tap window.
        dropPendingTap()
        if (pinned && open && !toLyrics && (item.parent as? ViewGroup)?.childCount == 1) return
        // Opened only while the card is the list's one row (music on): with notifications it stays.
        if (!open && ((item.parent as? ViewGroup)?.childCount != 1 || host() == null)) return
        open = !open
        if (open) toLyrics = false
        closing = !open
        revealAt = 0L
        if (open) { current = thumbnail() ?: return run { open = false }; spring.snap(target()) }
        motion.aim(open)
        kick()
        lyrics?.kick()
    }

    /** The same song's art again, late or sharper: it takes the face without a second turn. */
    fun sameSong() { thumbnail()?.let { current = it } }

    private fun thumbnail(): Bitmap? = (image.drawable as? BitmapDrawable)?.bitmap?.takeIf { !it.isRecycled }

    private fun target() = if (playing && !skipWaiting) CardSpring.PLAYING else CardSpring.PAUSED

    private fun follow() {
        val c = controller()
        val state = c?.playbackState?.state
        val now = state == PlaybackState.STATE_PLAYING
        // The card's own title and artist: the controller's metadata can come up empty.
        val key = texts.joinToString("|") { (it as? android.widget.TextView)?.text?.toString().orEmpty() }
            .takeIf { it.length > texts.size - 1 }
        val skipped = state == PlaybackState.STATE_SKIPPING_TO_NEXT || state == PlaybackState.STATE_SKIPPING_TO_PREVIOUS
            || (track != null && key != null && key != track)
        if (key != null) track = key
        if (skipped && motion.value > 0f && !skipping) {
            skipping = true; skipWaiting = true; skipContracted = false; skipAt = SystemClock.uptimeMillis(); kick()
        }
        if (now != playing) { playing = now; if (motion.value > 0f) kick() }
        syncLyrics()
        syncNotes()
        // Pinned, it flies out as soon as there is art to fly.
        if (pinned && !open && !closing && !toLyrics && thumbnail() != null) item.post(::toggle)
        val bmp = thumbnail() ?: return
        if (bmp === current) return
        skipWaiting = false
        if (motion.value <= 0f) { current = bmp; return }
        // HyperOS's turn: half a turn forwards, the new art taking the face as it goes edge-on.
        previous = current
        current = bmp
        flipTarget = (Math.round(flipTarget / 180f) + 1) * 180f
        flipFrom = flipAngle
        kick()
    }

    private fun kick() {
        if (ticking) return
        ticking = true
        lastFrame = 0L
        Choreographer.getInstance().postFrameCallback(this)
    }

    private fun stop() {
        ticking = false
        Choreographer.getInstance().removeFrameCallback(this)
    }

    override fun doFrame(nowNs: Long) {
        if (!ticking) return
        val dt = if (lastFrame == 0L) 1f / 60f else ((nowNs - lastFrame) / 1e9f).coerceIn(0f, 0.05f)
        lastFrame = nowNs
        motion.step(dt, CoverMorphMotion.responseFor(true, 0f))
        spring.step(target(), dt, Main.sClockResponse.takeIf { it > 0f } ?: CardSpring.DEFAULT_RESPONSE)
        val turning = stepFlip(dt)
        if (skipping) {
            if (spring.value < CardSpring.PLAYING - 0.001f) skipContracted = true
            // Done at the first return to full size, or given up on after the inner square's 4s.
            if ((skipContracted && playing && spring.value >= CardSpring.PLAYING - 0.001f)
                || SystemClock.uptimeMillis() - skipAt > 4000L) { skipping = false; skipWaiting = false }
        }
        // Eased after the shrink rather than tied to the spring's every frame: on it the dim and
        // the blur came in at once.
        val goal = if (skipping) CardSpring.shrinkFraction(spring.value) else 0f
        treatment += (goal - treatment) * (1f - kotlin.math.exp(-dt / TREATMENT_TAU))
        if (!skipping && treatment < 0.01f) treatment = 0f
        if (previous != null && kotlin.math.abs(flipAngle - flipFrom) >= 90f) previous = null
        apply()
        invalidate()
        if (closing && motion.atRest()) {
            if (revealAt == 0L) revealAt = SystemClock.uptimeMillis()
            else if (thumbAlpha() >= 1f) { closing = false; revealAt = 0L; apply(); lyrics?.kick() }
        }
        if (!motion.atRest() || !spring.atRest(target()) || turning || skipping || treatment > 0f || closing) Choreographer.getInstance().postFrameCallback(this)
        else ticking = false
    }

    private fun thumbAlpha() = when {
        open -> 0f
        !closing -> 1f
        revealAt == 0L -> 0f
        else -> ((SystemClock.uptimeMillis() - revealAt) / THUMB_FADE_MS.toFloat()).coerceIn(0f, 1f)
    }

    /** The thumbnail hidden while its copy is out, and the title and artist where it was. */
    private fun apply() {
        val p = motion.value.coerceIn(0f, 1f)
        art.alpha = thumbAlpha()
        badge?.alpha = 1f - p
        syncNotes()
        // The title takes the thumbnail's place, after the button's room as far as it is in.
        val room = (NOTES_DP + NOTES_GAP_DP) * dens * notesLevel
        val shift = (art.left + room - (texts.firstOrNull()?.left ?: art.left)) * p
        texts.forEach { it.translationX = shift }
    }

    /** While out, the button follows whether the track has lyrics, eased as the inner one (LyricsButton). */
    private fun syncNotes() {
        if (!open) return
        val want = LockLyrics.outerWanted()
        // Set before the start: start() runs the first update, whose apply() comes back here.
        if (want == notesShown) return
        notesShown = want
        notesAnim?.cancel()
        notesAnim = ValueAnimator.ofFloat(notesLevel, if (want) 1f else 0f).apply {
            duration = if (want) 260L else 200L
            interpolator = DecelerateInterpolator()
            addUpdateListener { notesLevel = it.animatedValue as Float; apply(); invalidate() }
        }
        notesAnim?.start()
    }

    /** Spring constants of FlipAnimation, as CoverCardLayer's turn. */
    private fun stepFlip(dt: Float): Boolean {
        if (flipAngle == flipTarget && flipVelocity == 0f) return false
        val k = Math.pow(2.0 * Math.PI / FLIP_RESPONSE, 2.0).toFloat()
        val damp = (4.0 * Math.PI * FLIP_DAMPING / FLIP_RESPONSE).toFloat()
        var t = 0f
        val total = dt.coerceIn(0f, 1f / 30f)
        while (t < total) {
            val h = minOf(1f / 480f, total - t)
            flipVelocity += (-k * (flipAngle - flipTarget) - damp * flipVelocity) * h
            flipAngle += flipVelocity * h
            t += h
        }
        if (kotlin.math.abs(flipAngle - flipTarget) < 0.05f && kotlin.math.abs(flipVelocity) < 1f) {
            flipAngle = flipTarget; flipVelocity = 0f
        }
        return true
    }

    private fun radiusOf(v: View): Float {
        outline.setEmpty()
        v.outlineProvider?.getOutline(v, outline)
        return if (outline.canClip()) outline.radius else 0f
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        // Only the open square and the button take a touch; anywhere else falls through to what is below.
        if (!open) return false
        val onNotes = notesShown && notesLevel > 0.5f && notesBox.contains(e.x, e.y)
        if (!onNotes && !square.contains(e.x, e.y)) return false
        when (e.actionMasked) {
            // A second tap inside the window is the system's double tap to sleep, not a toggle.
            // Set on every DOWN, so a second finger that slid off the square never marks the next tap.
            MotionEvent.ACTION_DOWN -> {
                secondTap = pendingTap != null
                dropPendingTap()
            }
            MotionEvent.ACTION_UP -> when {
                // The open square takes the touch, so the lock screen never sees this double tap: sleep here.
                secondTap -> { secondTap = false; sleep() }
                onNotes -> { lyricsHidden = false; toLyrics = true; performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY); toggle() }
                // Held back like the inner cover's tap (Main.armLockTap).
                else -> Runnable { pendingTap = null; if (open && Main.screenOn()) toggle() }
                    .also { pendingTap = it; postDelayed(it, Main.TAP_CONFIRM_MS) }
            }
        }
        return true
    }

    private var pendingTap: Runnable? = null
    private var secondTap = false

    /** Screen off, into AOD when it is on. Hidden API; SystemUI holds DEVICE_POWER. */
    private fun sleep() {
        runCatching {
            val pm = context.getSystemService(android.os.PowerManager::class.java)
            android.os.PowerManager::class.java.getMethod("goToSleep", Long::class.javaPrimitiveType)
                .invoke(pm, android.os.SystemClock.uptimeMillis())
        }.onFailure { Xp.log("MCFlipCover: double tap could not sleep: $it") }
    }

    private fun dropPendingTap() {
        pendingTap?.let(::removeCallbacks)
        pendingTap = null
    }

    override fun onDraw(canvas: Canvas) {
        val bmp = current?.takeIf { !it.isRecycled } ?: return
        val p = motion.value
        if (!(open || closing) || !item.isAttachedToWindow) return
        getLocationInWindow(loc)
        // From the layout, not the thumbnail's window position: the OEM's flip leaves it turned.
        item.getLocationInWindow(at)
        val thumb = CoverMorphMotion.Box(at[0] + art.left - loc[0].toFloat(), at[1] + art.top - loc[1].toFloat(),
            art.width.toFloat(), art.height.toFloat())
        val cardX = at[0] + bg.left - loc[0].toFloat()
        val cardY = at[1] + bg.top - loc[1].toFloat()
        val inset = (art.top - bg.top).toFloat()
        // As wide as the card, above it by the thumbnail's inset, never past the screen's top.
        // The gap above is the card's to the nearer side of the screen (turned 180°, the right).
        val edge = minOf(cardX, width - cardX - bg.width).coerceAtLeast(0f)
        val side = minOf(bg.width.toFloat(), cardY - inset - edge).coerceAtLeast(thumb.w)
        val cover = CoverMorphMotion.Box(cardX + (bg.width - side) / 2f, cardY - inset - side, side, side)
        val f = CoverMorphMotion.frame(thumb, cover, p, dens)
        val s = 1f + (spring.value - 1f) * p.coerceIn(0f, 1f)
        square.set(f.cx() - f.w * s / 2f, f.cy() - f.h * s / 2f, f.cx() + f.w * s / 2f, f.cy() + f.h * s / 2f)

        val style = Main.effectiveCoverStyle()
        val bigRadius = if (style.corner.isFinite()) side / 2f * style.corner else minOf(radiusOf(item).takeIf { it > 0f } ?: side / 2f * CoverCardStyle.FALLBACK_CORNER, side / 2f)
        val radius = CoverMorphMotion.artworkRadius(radiusOf(art), bigRadius, square.width(), side, p, false)
        val deco = CoverMorphMotion.cardDecoration(p)
        var alpha = 1f
        var v: View? = item
        while (v != null && v !== parent) { alpha *= v.alpha; v = v.parent as? View }

        val turned = canvas.save()
        applyFlip(canvas, square.centerX(), square.centerY())
        CoverCardLayer.drawShadow(canvas, square, (bigRadius / (side / 2f)).coerceIn(0f, 1f), deco * alpha, paint)
        val clipped = canvas.save()
        clip.reset()
        clip.addRoundRect(square, radius, radius, Path.Direction.CW)
        canvas.clipPath(clip)
        val shown = previous?.takeIf { !it.isRecycled && kotlin.math.abs(flipAngle - flipFrom) < 90f } ?: bmp
        val w = shown.width; val h = shown.height
        val c = minOf(w, h)
        src.set((w - c) / 2, (h - c) / 2, (w + c) / 2, (h + c) / 2)
        drawArt(canvas, shown, alpha)
        canvas.restoreToCount(clipped)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = dens
        paint.color = 0x40FFFFFF
        paint.alpha = (64 * deco * alpha).toInt()
        canvas.drawRoundRect(square, radius, radius, paint)
        paint.style = Paint.Style.FILL
        canvas.restoreToCount(turned)
        drawNotes(canvas, p.coerceIn(0f, 1f) * notesLevel * alpha)
    }

    /** Grows in beside the title as the cover goes out, and away as it comes back, blurred and faded as LyricsButton. */
    private fun drawNotes(canvas: Canvas, look: Float) {
        val title = texts.firstOrNull() as? android.widget.TextView
        if (look <= 0f || title == null) return
        val size = NOTES_DP * dens
        val top = at[1] - loc[1] + title.top.toFloat()
        val bottom = at[1] - loc[1] + (texts.lastOrNull()?.bottom ?: title.bottom).toFloat()
        val x = at[0] - loc[0] + art.left.toFloat()
        val y = (top + bottom - size) / 2f
        notesBox.set(x, y, x + size, y + size)
        val s = NOTES_APPEAR + (1f - NOTES_APPEAR) * look
        val blur = (1f - look) * NOTES_BLUR_DP * dens
        var target = canvas
        val hw = blur >= 0.5f && canvas.isHardwareAccelerated
        // Room round the box for the blur to spread into.
        val m = (blur * 3f).toInt()
        val l = notesBox.left.toInt() - m; val t = notesBox.top.toInt() - m
        if (hw) {
            notesNode.setPosition(l, t, notesBox.right.toInt() + m, notesBox.bottom.toInt() + m)
            notesNode.setRenderEffect(RenderEffect.createBlurEffect(blur, blur, Shader.TileMode.DECAL))
            target = notesNode.beginRecording()
            target.translate(-l.toFloat(), -t.toFloat())
        }
        val save = target.save()
        target.scale(s, s, notesBox.centerX(), notesBox.centerY())
        val pad = (8f * dens).toInt()
        notes.setBounds(notesBox.left.toInt() + pad, notesBox.top.toInt() + pad, notesBox.right.toInt() - pad, notesBox.bottom.toInt() - pad)
        notes.colorFilter = android.graphics.PorterDuffColorFilter(title.currentTextColor, android.graphics.PorterDuff.Mode.SRC_IN)
        notes.alpha = (255 * look).toInt()
        notes.draw(target)
        target.restoreToCount(save)
        if (hw) { notesNode.endRecording(); canvas.drawRenderNode(notesNode) }
    }

    private fun drawArt(canvas: Canvas, shown: Bitmap, alpha: Float) {
        val t = treatment
        var target = canvas
        val l = kotlin.math.floor(square.left).toInt(); val tp = kotlin.math.floor(square.top).toInt()
        val r = kotlin.math.ceil(square.right).toInt(); val b = kotlin.math.ceil(square.bottom).toInt()
        val hw = t > 0f && canvas.isHardwareAccelerated
        if (hw) {
            blurNode.setPosition(l, tp, r, b)
            val radius = t * 2f * dens
            blurNode.setRenderEffect(RenderEffect.createBlurEffect(radius, radius, Shader.TileMode.CLAMP))
            target = blurNode.beginRecording(r - l, b - tp)
            target.translate(-l.toFloat(), -tp.toFloat())
        }
        paint.shader = null
        paint.style = Paint.Style.FILL
        paint.color = 0xFFFFFFFF.toInt()
        paint.alpha = (255 * alpha).toInt()
        target.drawBitmap(shown, src, square, paint)
        if (t > 0f) {
            paint.color = 0xFF000000.toInt()
            paint.alpha = (51f * alpha * t).toInt()
            target.drawRect(square, paint)
        }
        if (hw) { blurNode.endRecording(); canvas.drawRenderNode(blurNode) }
    }

    private fun applyFlip(canvas: Canvas, cx: Float, cy: Float) {
        val a = flipAngle % 360f
        if (a == 0f) return
        camera.save()
        // View's default camera distance: 1280dp, in Camera's 72-per-inch units.
        camera.setLocation(0f, 0f, -1280f * dens / 72f)
        camera.rotateY(-a)
        camera.getMatrix(flipMatrix)
        camera.restore()
        val norm = ((a % 360f) + 360f) % 360f
        // Past edge-on the back is facing: mirrored back, as FlipAnimation's scaleX = -1.
        if (norm > 90f && norm < 270f) flipMatrix.preScale(-1f, 1f)
        flipMatrix.preTranslate(-cx, -cy)
        flipMatrix.postTranslate(cx, cy)
        canvas.concat(flipMatrix)
    }

    private companion object {
        const val FLIP_DAMPING = 0.72f
        const val FLIP_RESPONSE = 0.5f
        const val TREATMENT_TAU = 0.12f
        const val THUMB_FADE_MS = 120L
        const val REOPEN_MS = 2000L
        /** LyricsButton's size, gap and grow-in scale. */
        const val NOTES_DP = 40f
        const val NOTES_GAP_DP = 6f
        const val NOTES_APPEAR = 0.6f
        const val NOTES_BLUR_DP = 8f
        // shortcut: the outer page's hold-to-hide is not saved, a SystemUI restart shows the lyrics again.
        var lyricsHidden = false
        /** Open when its card went: a rebuilt card (the screen turned) opens again until then. */
        var reopenUntil = 0L
    }
}
