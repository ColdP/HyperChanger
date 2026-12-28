// Portions (the card led by the ColorOS-style notification list) are Copyright (C) 2026 Lewewe
// (HyperMusicCover-Enhanced, https://github.com/Lewewe/HyperMusicCover-Enhanced), modelled on
// ColorOS 16 (OPPO) behaviour; no ColorOS code is included.
// Developed with the assistance of OpenAI Codex and Anthropic Claude.
package com.os4.musiccover

import android.graphics.Matrix
import android.graphics.Outline
import android.os.SystemClock
import android.view.Choreographer
import android.view.View
import android.view.ViewOutlineProvider
import android.view.ViewTreeObserver
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * The mini player and the OEM media card as one container changing shape, both ends drawn live.
 *
 * The version this replaces (custom.8) moved a stand-in: the mini player's material stretched
 * about 1.3x by 3x - filmed rendering solid black - its text as software bitmaps, and the real
 * card only faded in once the spring had fully settled, so the black card sat still for about
 * 0.6s and then turned into glass. Nothing here is captured. The OEM card is scaled uniformly to
 * the container's width and clipped to it, so its material, progress bar and buttons are its own
 * on every frame; the mini player's frame is resized rather than scaled, so its material is never
 * stretched; and the mini player's artwork, title and artist travel onto the card's own and
 * cross over in place. At either end the frame is exactly the live view at rest, which is why
 * finishing hands nothing over and turning round mid-flight needs nothing rebuilt.
 */
internal class MiniCardMorph(
    private val mini: MiniPlayerView,
    private val header: View,
    toNative: Boolean,
    private var listener: Listener,
    /**
     * Where the pill's artwork, title and artist land, and the corners they land in: the media
     * card's by default. A notification island lands on its own row's icon, title and text.
     */
    landing: Landing = Landing.mediaCard(header),
    /**
     * The mini player's end on screen, when it is not the pill's own rest place: a small
     * island's circle, for a notification opening straight out of it; the row's own spring,
     * for a pill still widening or narrowing as the small island goes or comes.
     */
    private var restBox: (() -> CoverMorphMotion.Box?)? = null,
    /** That end is a small island's circle, holding only its picture. */
    private val circle: Boolean = restBox != null,
    /**
     * Down the screen from where the stack has the card now to where it is settling it, in
     * pixels: a row that has just come into the stack lands where it will be once the rows
     * leaving it are gone, not above them for the stack to slide down after.
     */
    private var nativeDy: (() -> Float)? = null,
    /**
     * How much of a circle the mini end is, 0 (a pill) to 1 (a small island's circle), when it
     * changes on the way: a card headed for the small place that the row gives the big one
     * instead. Read every frame; [circle] when there is none.
     */
    private var roundness: (() -> Float)? = null,
    /** Opening intent belongs to this morph; later notification gestures cannot inherit it. */
    private val mediaPillTap: Boolean = MiniPlayerRuntime.musicPillTapActive,
    /** The row's style's choreography; the engine here is the same for every style. */
    private val style: PillMorphStyle = HyperOsPillMorph,
    /** A notification folding in stages keeps its captured shape while the native list closes. */
    private val nativeBox: (() -> CoverMorphMotion.Box?)? = null,
    /** Notification edges follow their vertical travel even while gathering is staged. */
    private val widthAtY: ((Float) -> Float)? = null,
) : Choreographer.FrameCallback {
    class Landing(val art: View?, val title: View?, val text: View?, val radius: Float,
                  val artRadius: Float, val media: Boolean = false, val summary: Boolean = false) {
        companion object {
            fun mediaCard(header: View) = Landing(Main.miniPairArt(), Main.miniPairTitle(),
                Main.miniPairArtist(), Main.miniPlayerCardRadius(header), Main.coverMorphThumbnailRadius(),
                media = true)
        }
    }

    interface Listener {
        /** Whether the destination can be handed back yet; a scene exit waits for the clock. */
        fun canSettle(morph: MiniCardMorph, toNative: Boolean): Boolean
        fun artBridged(): Boolean
        fun onSettled(morph: MiniCardMorph, toNative: Boolean, completed: Boolean)

        /** Every frame drawn, with the progress it was drawn at (0 the mini end, 1 the far one). */
        fun onFrame(morph: MiniCardMorph, progress: Float) {}
    }

    /**
     * The OEM card's own values, put back when the morph ends. Its translation and scale are not
     * among them because they are never written: the notification stack rewrites the card's
     * translationY on its own frames (all through a clock collapse), and the first version, which
     * moved the card by that same property, read each of those rewrites as the stack moving the
     * card and chased it - a feedback loop that sent the card off the top of the screen. The
     * morph goes in the animation matrix instead, which only transitions write and which sits
     * on top of whatever the stack has put there.
     */
    private class Saved(v: View) {
        val visibility = v.visibility
        val transitionAlpha = v.transitionAlpha
        val outline: ViewOutlineProvider? = v.outlineProvider
        val clip = v.clipToOutline
    }

    /** One mini player element and, when it has one, the card element it lands on. */
    private class Piece(val view: View, val native: View?, val text: Boolean, val art: Boolean) {
        val baseTx = view.translationX
        val baseTy = view.translationY
        val nativeTransitionAlpha = native?.transitionAlpha ?: 1f
        var paired = false
        /** A line's own colour and words, given back when the morph ends. */
        val ownColor = (view as? TextView)?.currentTextColor ?: 0
        val ownText: CharSequence? = (view as? TextView)?.text
        var tookText = false
        /** The card's words would not go on this line; not asked again every frame. */
        var textRefused = false
    }

    private val motion = CoverMorphMotion()
    private val saved = Saved(header)
    private val nativeRadius = landing.radius
    private val nativeArtRadius = landing.artRadius
    private val summaryFace = landing.summary && style === ColorOsPillMorph
    private val summaryBackdrop = if (summaryFace) NotificationBackdropMorph() else null
    private val pieces = listOf(
        Piece(mini.artworkView, landing.art, text = false, art = true),
        Piece(mini.titleView, landing.title, text = true, art = false),
        Piece(mini.artistView, landing.text, text = true, art = false),
        Piece(mini.toggleView, null, text = false, art = false),
        Piece(mini.secondToggleView, null, text = false, art = false),
    )
    private val xy = IntArray(2)
    private val corner = FloatArray(2)
    private val oemMatrix = Matrix()
    private val morphMatrix = Matrix()
    private var clipW = 0f
    private var clipH = 0f
    private var clipR = 0f
    private val clipOutline = object : ViewOutlineProvider() {
        override fun getOutline(view: View, outline: Outline) {
            outline.setRoundRect(0, 0, clipW.roundToInt(), clipH.roundToInt(), clipR)
        }
    }
    private var running = false

    /**
     * The card is put at its box again right before the frame is drawn, against the transform
     * the stack has given it by then: the stack's animator writes translationY later in the same
     * frame than this morph's callback, so a card the stack was still sliding - the one the last
     * switch had just landed, taken by the next one straight away - was drawn off by that
     * frame's step of the slide, and shook for as long as the slide ran.
     */
    private var placedBox: CoverMorphMotion.Box? = null
    private var placedScale = 0f
    private val placedOem = Matrix()
    private var observed: View? = null
    private val preDraw = ViewTreeObserver.OnPreDrawListener { android.os.Trace.beginSection("MC cardMorphPreDraw"); try {
        val box = placedBox
        if (running && box != null && header.matrix != placedOem) placeHeader(box, placedScale)
        true
    } finally { android.os.Trace.endSection() } }

    private fun observe(on: Boolean) {
        observed?.viewTreeObserver?.takeIf { it.isAlive }?.removeOnPreDrawListener(preDraw)
        observed = null
        if (!on) return
        header.viewTreeObserver.addOnPreDrawListener(preDraw)
        observed = header
    }

    /** The pill's artwork as this frame drew it, on screen. */
    private var artDrawn: CoverMorphMotion.Box? = null
    /** The container as this frame drew it, on screen: where a finger can take hold of it. */
    private var boxDrawn: CoverMorphMotion.Box? = null
    private var lastFrame = 0L
    private var startedAt = 0L

    /**
     * A cover flight carried the picture in this morph: it lands on the pill's own slot, and the
     * picture stays there - left to finish the morph from the card's artwork, it came out of the
     * flight big and shrank again for half a second (filmed 2026-10-20).
     */
    private var artFlown = false

    /** Why it was last cut short, for `op mini`: the lock screen's guard, or no geometry. */
    var lastCancel = ""
        private set

    private fun geometryWhy(): String = "geometry card=${header.javaClass.simpleName} att=${header.isAttachedToWindow} " +
        "${header.width}x${header.height} mini=${mini.isAttachedToWindow} ${mini.width}x${mini.height}"

    /** While a finger holds it: progress is set, not sprung, and nothing lands. */
    private var dragging = false

    /**
     * The whole container moved toward the other end, in pixels, on top of the progress: the
     * nudge of a small drag that has not opened anything yet. Springs back to 0 on release.
     */
    private val nudge = CoverMorphMotion()
    private val nudgeX = CoverMorphMotion()

    init {
        motion.value = if (toNative) 0f else 1f
        motion.velocity = 0f
        motion.aim(toNative)
    }

    val toNative: Boolean get() = motion.target == 1f
    val progress: Float get() = motion.value

    /** A finger is on it: its progress is the finger's, not its spring's. */
    val held: Boolean get() = dragging

    /** Lays out the first frame now, in the same pass as the switch, so no frame shows either end bare. */
    fun start(): Boolean {
        if (!measure()) {
            lastCancel = "measure " + geometryWhy()
            return false
        }
        mini.beginMorph(backgroundFade = summaryFace)
        running = true
        artFlown = false
        startedAt = SystemClock.uptimeMillis()
        if (!apply()) {
            lastCancel = "apply " + geometryWhy()
            restore()
            running = false
            return false
        }
        observe(true)
        Choreographer.getInstance().postFrameCallback(this)
        Xp.log("MCMini: container morph to=${if (toNative) "native" else "mini"} " +
            "paired=${pieces.count { it.paired }}")
        return true
    }

    /** Starts held by a finger: the first frame is the resting end, nudged by nothing yet. */
    fun startDragging(): Boolean {
        dragging = true
        if (start()) return true
        dragging = false
        return false
    }

    /** One finger position: progress (rubber-banded past either end by the caller) and nudge. */
    fun drag(progress: Float, nudgePx: Float, nudgeXPx: Float = 0f) {
        if (!running) return
        motion.value = progress
        motion.velocity = 0f
        nudge.value = nudgePx / NUDGE_UNIT
        nudge.velocity = 0f
        nudgeX.value = nudgeXPx / NUDGE_UNIT
        nudgeX.velocity = 0f
        apply()
    }

    /**
     * Another morph's pose, on its frame: [share] of the way from [from] to the leader's
     * progress and nudge. The islands that go with the music's morph run on its one spring -
     * the same progress, the same overshoot - and differ only by their own two ends. A follower
     * whose row came late joins it over a few frames rather than jumping to it.
     */
    fun follow(leader: MiniCardMorph, share: Float = 1f, from: Float = leader.motion.value,
               invert: Boolean = false) {
        if (!running) return
        // [invert]: the other way on the same spring - one island going up into its card as
        // another comes down out of its own, the super island's expanded switch.
        val led = if (invert) 1f - leader.motion.value else leader.motion.value
        motion.value = lerp(from, led, share)
        motion.velocity = 0f
        nudge.value = if (invert) 0f else leader.nudge.value * share
        nudge.velocity = 0f
        nudgeX.value = if (invert) 0f else leader.nudgeX.value * share
        nudgeX.velocity = 0f
        ledAt = SystemClock.uptimeMillis()
        apply()
    }

    /**
     * Posed from outside at [progress], nudged nowhere: the whole row spreading out as the stack's
     * own list and folding back, every island's morph on the stack's scroll (the controller's
     * Spread). Started as dragged, so its own frame only keeps the far end live when nothing has
     * posed it this frame.
     */
    fun led(progress: Float, nudgePx: Float = 0f, nudgeXPx: Float = 0f) {
        if (!running) return
        motion.value = progress
        motion.velocity = 0f
        nudge.value = nudgePx / NUDGE_UNIT
        nudge.velocity = 0f
        nudgeX.value = nudgeXPx / NUDGE_UNIT
        nudgeX.velocity = 0f
        spreadLed = true
        ledAt = SystemClock.uptimeMillis()
        apply()
    }

    /** Still running: not finished, by its own springs, a cancel, or the lock screen's guard. */
    val active: Boolean get() = running

    /**
     * When a leader last posed it (follow). Held by no finger but started as dragged, a follower
     * was posed twice a frame - by the leader, and again by its own frame keeping the far end
     * live - two full passes where one is drawn: 2.4ms of every switch frame (traced 2026-09-25).
     */
    private var ledAt = 0L

    /** Posed by led(): the notification list's first card. */
    private var spreadLed = false

    /** The tapped-open card's focus fade has begun (PillMorphStyle.landedFocusAt). */
    private var focusStarted = false

    /**
     * The finger lets go: both springs take over from where it left them, the progress with
     * the finger's own speed, so a flick carries on and overshoots and a slow lift settles.
     */
    fun release(toNative: Boolean, velocity: Float) {
        if (!running) return
        dragging = false
        motion.aim(toNative)
        // A hard fling handed on whole crossed the rest of the way in one frame: a flight let go
        // at 0.3 was past its end on the next, and its crossfade onto the island happened all at
        // once (2026-09-25). Fast, but over frames.
        motion.velocity = velocity.coerceIn(-MAX_RELEASE_SPEED, MAX_RELEASE_SPEED)
        nudge.target = 0f
        nudgeX.target = 0f
        lastFrame = 0L
        startedAt = SystemClock.uptimeMillis()
    }

    fun artworkBox(): CoverMorphMotion.Box? = if (running) artDrawn else null

    /** The container as this frame drew it, on screen: what presses on the shortcut discs. */
    fun containerBox(): CoverMorphMotion.Box? = if (running) boxDrawn else null

    /** The card's rest top as the last frame read it, for traces. */
    private var nativeY = Float.NaN
    fun nativeBoxY(): Int = if (nativeY.isNaN()) -1 else nativeY.toInt()

    /**
     * The island's end as this frame read it, on screen: the pill's place, a narrower pill beside
     * a small island, or the small island's circle - wherever the island this morph leaves or
     * comes home to is. What the rows that go with it come out from under.
     */
    fun miniEndBox(): CoverMorphMotion.Box? = if (running) miniEndDrawn else null

    private var miniEndDrawn: CoverMorphMotion.Box? = null

    /** Where it stood when a finger took it: the drag carries on from exactly here. */
    class Grab(val progress: Float, val nudge: Float, val nudgeX: Float)

    /** Moving on its own springs, and the point is on the container as drawn. */
    fun catchableAt(x: Float, y: Float): Boolean {
        if (!running || dragging) return false
        val b = boxDrawn ?: return false
        return x >= b.x && x < b.x + b.w && y >= b.y && y < b.y + b.h
    }

    /** A finger stops it where it is; from here it is dragged, not sprung. */
    fun grab(): Grab? {
        if (!running) return null
        dragging = true
        motion.velocity = 0f
        return Grab(motion.value, nudge.value * NUDGE_UNIT, nudgeX.value * NUDGE_UNIT)
    }

    /** The card it morphs into: the media card, or a notification's row. */
    val card: View get() = header

    /**
     * Carries on as someone else's: the same spring at the same speed, the same pose, only who
     * hears of its frames and how its two ends are read change. A notification opening out of a
     * flight, taken into a switch when the music is tapped on its way (the super island turns
     * every island from where it is, IslandTransitionExecutor), is not remade - remade, it would
     * start over from one end.
     */
    fun handTo(listener: Listener, restBox: (() -> CoverMorphMotion.Box?)?, nativeDy: (() -> Float)?,
               roundness: (() -> Float)?) {
        this.listener = listener
        this.restBox = restBox
        this.nativeDy = nativeDy
        this.roundness = roundness
    }

    /** Turns the same container round; the spring keeps its velocity. */
    fun aim(toNative: Boolean) {
        if (!running) return
        motion.aim(toNative)
        startedAt = SystemClock.uptimeMillis()
    }

    /** Ends at the current target at once, for a keyguard going away or a session ending. */
    fun cancel() {
        if (!running) return
        finish(false)
    }

    override fun doFrame(frameTimeNanos: Long) { android.os.Trace.beginSection("MC cardMorph"); try {
        if (!running) return
        // Asleep, the lock screen gone: every frame. Its own lock screen's, not the clock
        // container's the cover morph asks after (Main.islandMorphStillEligible).
        if (!Main.islandMorphStillEligible(mini)) {
            lastCancel = Main.morphGateWhy(mini)
            finish(false)
            return
        }
        if (dragging) {
            // The finger writes the progress; this only keeps the far end live under it. A
            // leader posing it this frame has done that already.
            if (SystemClock.uptimeMillis() - ledAt < LED_FRESH_MS) Choreographer.getInstance().postFrameCallback(this)
            else if (!apply()) {
                lastCancel = geometryWhy()
                finish(false)
            }
            else Choreographer.getInstance().postFrameCallback(this)
            return
        }
        // Stepped by the real gap, as CoverMorphLayer does: holding a slow frame read worse.
        val dt = if (lastFrame == 0L) 1f / 120f
            else ((frameTimeNanos - lastFrame) / 1e9f).coerceIn(0f, 0.05f)
        lastFrame = frameTimeNanos
        motion.step(dt, Main.sClockResponse)
        nudge.step(dt, Main.sClockResponse)
        nudgeX.step(dt, Main.sClockResponse)
        if (!apply()) {
            lastCancel = geometryWhy()
            finish(false)
            return
        }
        val late = SystemClock.uptimeMillis() - startedAt > SETTLE_LIMIT_MS
        if (motion.atRest() && nudge.atRest() && nudgeX.atRest()
            && (late || listener.canSettle(this, toNative))) finish(true)
        else Choreographer.getInstance().postFrameCallback(this)
    } finally { android.os.Trace.endSection() } }

    /**
     * Which pieces have a counterpart to land on, decided once: a card element hidden now (the
     * cover's own artwork setting, say) stays unpaired rather than being picked up mid-flight.
     */
    private fun measure(): Boolean {
        if (!header.isAttachedToWindow || header.width <= 0 || header.height <= 0) return false
        focusFades.remove(header)?.cancel()
        cardContent = contentViews(header)
        cardContentAlpha = cardContent.map { it.alpha }
        pieces.forEach { piece ->
            val n = piece.native
            piece.paired = n != null && n.isAttachedToWindow && n.visibility == View.VISIBLE
                && n.alpha > 0.01f && n.width > 0 && n.height > 0 && isInside(n, header)
                && (!piece.text || n is TextView && piece.view is TextView)
        }
        return true
    }

    private fun apply(): Boolean {
        val miniRest = traced("MC m.rest") { restBox?.invoke() ?: mini.restBoxOnScreen() } ?: return false
        miniEndDrawn = miniRest
        val nativeRest = traced("MC m.native") { headerRestBox() } ?: return false
        nativeY = nativeRest.y
        if (miniRest.w <= 0f || nativeRest.w <= 0f) return false
        // A pill in the screen's lower half has its card above it. Below it, the card is still
        // parked where the stack keeps it before laying it out: the container waits at the pill
        // for those frames. Headed for that place, the pulled pill was pushed down out of sight
        // for 0.3s, then jumped 260px up (traced 2026-10-25).
        val pillLow = miniRest.y + miniRest.h / 2f > mini.resources.displayMetrics.heightPixels / 2f
        val parked = pillLow && nativeRest.y > miniRest.y
        // Let go, it waits there too, up to PARKED_WAIT_MS: run on, a flick right after a fold
        // ended as a pill-sized card at the pill while the card sat 5000px down, then the
        // card slid up from the bottom over an empty cover (traced 2026-10-25).
        if (parked && !dragging && SystemClock.uptimeMillis() - startedAt < PARKED_WAIT_MS) {
            motion.value = 0f
            motion.velocity = 0f
        }
        val c = motion.value.coerceIn(0f, 1f)
        val framed = style.containerFrame(miniRest, nativeRest, if (parked) 0f else motion.value)
        // The nudge moves the whole container toward the card (up from the pill, down from it).
        val towardNative = if (nativeRest.y <= miniRest.y || pillLow) -1f else 1f
        var box = CoverMorphMotion.Box(framed.x + nudgeX.value * NUDGE_UNIT,
            framed.y + towardNative * nudge.value * NUDGE_UNIT, framed.w, framed.h)
        widthAtY?.invoke(box.y)?.takeIf { it.isFinite() && it > 0f }?.let { width ->
            box = CoverMorphMotion.Box(box.cx() - width / 2f, box.y, width, box.h * width / box.w)
        }
        // ColorOS's list: the card's own corners within the first quarter (cornerRadius 0, 0.35 on
        // its own clock); on the pull's progress a slow pull kept the first card a stadium (2026-10-25).
        val radius = style.cornerRadius(miniRest.h / 2f, nativeRadius,
            if (spreadLed && style === ColorOsPillMorph) min(1f, c * 4f) else c)

        // The card, at the container's width and cut to its height. s is in the card's own
        // pixels, before the stack's transform.
        val s = box.w / header.width
        if (header.visibility != View.VISIBLE) header.visibility = View.VISIBLE
        traced("MC m.place") { placeHeader(box, s) }
        clipW = header.width.toFloat()
        clipH = min(drawnHeight(), box.h / s)
        clipR = radius / s
        summaryBackdrop?.apply(header, 0f, 0f, clipW, clipH, clipR,
            ColorOsNotificationMotion.nativeIn(c))
        if (header.outlineProvider !== clipOutline) header.outlineProvider = clipOutline
        if (!header.clipToOutline) header.clipToOutline = true
        header.invalidateOutline()
        // Led by the notification list: the capsule is the first card, so the hand-over from the
        // pill's face to the card's is done by halfway and the list's own blur clears both. On the
        // whole way the pill's blurred face stood till 0.9, then the card snapped in (2026-10-22).
        val f = style.faceProgress(c, spreadLed)
        // The wallpaper player swaps buffers under the native glass. Keep the pill's
        // own material until the expanding card has taken over, using the drag progress.
        val video = mediaCard && toNative && !summaryFace && !spreadLed &&
            MediaCardRuntime.colorOs() && CoverPush.videoOpening()
        val materialOut = when {
            summaryFace -> ColorOsNotificationMotion.materialOut(c)
            video -> VideoCoverPolicy.pill(f)
            else -> style.materialOut(f)
        }
        header.transitionAlpha = saved.transitionAlpha * when {
            summaryFace -> ColorOsNotificationMotion.nativeIn(c)
            video -> VideoCoverPolicy.card(f)
            else -> style.nativeIn(f)
        }

        // Both ends' whole content in and out of focus, the glass of neither: the pill's going
        // out as it heads for the card, the card's coming in once the pill's glass leaves it.
        // In the card's own pixels, which the stack's transform and the morph's scale s shrink.
        val largeArtwork = Main.miniPlayerLargeArtworkTarget()
        // Alpha on the material child does not disable the parent's vendor backdrop blur.
        // Remove that second blur layer while opening either media-player presentation.
        mini.suppressBackdropBlur(mediaCard && toNative)
        val cardBlurPx = if (mediaCard) 3f * mini.resources.displayMetrics.density else blurPx
        // Led by the notification list (ColorOS spread), the list blurs the whole card on its own
        // spring with the cards behind it: content-only and on the progress it cleared unevenly.
        // Landed far enough for its style, the tapped-open card comes into focus on its own fade.
        val tapLanding = toNative && mediaCard && mediaPillTap && largeArtwork
        if (tapLanding && !focusStarted && c >= style.landedFocusAt) {
            focusStarted = true
            fadeMediaFocus()
        }
        val foldingSummary = summaryFace && !toNative
        val summaryBlurPx = ColorOsNotificationMotion.CONTENT_BLUR_DP * mini.resources.displayMetrics.density
        if (foldingSummary) cardContent.forEachIndexed { i, v ->
            v.alpha = cardContentAlpha[i] * ColorOsNotificationMotion.foldContentAlpha(c)
            cardContentFaded = true
        }
        blurCard(if (summaryFace) summaryBlurPx * ColorOsNotificationMotion.blurRemaining(c) / max(s, 0.05f)
            else if (spreadLed || focusStarted) 0f
            else cardBlurPx * style.cardBlurFactor(c, mediaCard, largeArtwork, toNative, mediaPillTap) / max(s, 0.05f))
        mini.setMorphContentBlur((if (summaryFace) summaryBlurPx else blurPx) *
            style.pillBlurFactor(f, mediaCard, largeArtwork, toNative))
        // The pill's own frame carries HyperOS's backdrop blur (blur/frosted glass), which alpha on
        // its material does not lift: left drawn over the first card, it held the card blurred
        // till the morph ended, then the card snapped sharp (filmed 2026-10-22). Led by the list,
        // the whole pill goes with its material.
        if (spreadLed) mini.alpha = materialOut
        if (summaryFace) mini.setMorphBackdropAmount(materialOut)

        // The mini player's frame is the container itself; its material fades last.
        boxDrawn = box
        // The summary's custom backdrop belongs to the pill parent. Fade that parent once;
        // fading only its material child leaves the backdrop covering the native card.
        traced("MC m.frame") { mini.setMorphFrame(box, radius, if (summaryFace) 1f else materialOut) }

        // Its content: first scaled with the container, then onto the card's own elements. From
        // a small island's circle, the pill's layout is not what is at rest there: the circle
        // holds only its picture, centred, and the lines come in out of it as it widens. Laid
        // out as a whole pill in a circle, the flight drew its title and text out over the
        // camera for its last frames home, then snapped to the circle (filmed 2026-09-25).
        val laidW = max(1, mini.layoutParams?.width ?: mini.width).toFloat()
        val round = roundness?.invoke()?.coerceIn(0f, 1f) ?: if (circle) 1f else 0f
        val m = lerp(box.w / miniRest.w, box.w / laidW, round)
        val mix = style.pieceMix(c)
        val bridged = listener.artBridged()
        if (bridged && !toNative) artFlown = true
        traced("MC m.pieces") {
            pieces.forEach { piece ->
                val v = piece.view
                val layoutX = offsetX(v)
                val layoutY = offsetY(v)
                val ax = anchorX(v, piece.text)
                val ay = anchorY(v, piece.text)
                // Where the anchor sits in the container, and at what scale, if it only followed it.
                var tx = (layoutX + piece.baseTx + ax) * m
                var ty = (layoutY + piece.baseTy + ay) * m
                var kx = m
                var ky = m
                if (round > 0f && piece.art) {
                    // The small island's picture: its share of the circle, in the middle of it -
                    // growing with the container's height as the circle becomes the row.
                    // One scale from its height: a shaped (ColorOS) picture keeps its own width.
                    val side = box.h * style.circleIconShare
                    val k = side / max(1, v.height)
                    kx = lerp(kx, k, round)
                    ky = lerp(ky, k, round)
                    tx = lerp(tx, (min(box.w, box.h) - v.width * k) / 2f, round)
                    ty = lerp(ty, (box.h - side) / 2f, round)
                }
                if (piece.paired && !(piece.art && artFlown)) {
                    val n = piece.native!!
                    val nx = (offsetIn(n, header, true) + anchorX(n, piece.text)) * s
                    val ny = (offsetIn(n, header, false) + anchorY(n, piece.text)) * s
                    val nky = if (piece.text) (n as TextView).textSize * s / (v as TextView).textSize
                        else n.width * s / max(1, v.width)
                    val nkx = if (piece.text) textWidthScale(v as TextView, n as TextView, s, nky)
                        else nky
                    tx = lerp(tx, nx, mix)
                    ty = lerp(ty, ny, mix)
                    kx = lerp(kx, nkx, mix)
                    ky = lerp(ky, nky, mix)
                    // The card's own line stays hidden until the pill's leaves it: the two faces
                    // differ in weight, and both drawn in full read as a doubled title.
                    if (piece.text) {
                        // Under the pill's line fading off it, the card's is whole well before the
                        // pill's is gone: two equal lines at a and 1 - a composite to 1 - a + a*a,
                        // and the time dipped to three quarters on every crossing (2026-09-26).
                        n.transitionAlpha = piece.nativeTransitionAlpha * min(1f, style.nativeTextLead * (1f - style.pairedOut(f)))
                        // The card's colour and words by the time the two lines meet: a focus row's
                        // grey under the pill's white, and a timer's two clocks a second apart,
                        // crossed over on every open and close - a flash each time (2026-09-26).
                        val tv = v as TextView
                        val nt = n as TextView
                        val colour = androidx.core.graphics.ColorUtils.blendARGB(piece.ownColor, nt.currentTextColor, mix)
                        if (tv.currentTextColor != colour) tv.setTextColor(colour)
                        if (mix >= 0.5f && !piece.textRefused &&
                            !android.text.TextUtils.equals(tv.text, nt.text)) {
                            // The words, not the card's text object: that is a PrecomputedText laid
                            // out for the card's size, typeface and hyphenation, and setText throws on
                            // a TextView whose own differ - from a frame callback, so the whole of
                            // SystemUI went down with it (issue #11, 2026-09-26).
                            val words = nt.text
                            val copy = if (words is android.text.Spanned) android.text.SpannedString(words)
                                else words.toString()
                            try {
                                tv.text = copy
                                piece.tookText = true
                            } catch (t: IllegalArgumentException) {
                                piece.textRefused = true
                                Xp.log("MCMini: morph kept its own words: $t")
                            }
                        } else if (mix < 0.5f && piece.tookText && style === ColorOsPillMorph) {
                            // ColorOS: its own words back as its face returns. Kept to the end, the
                            // capsule landed with the card's "+6" chip as its line (recording 2026-10-25).
                            tv.text = piece.ownText
                            piece.tookText = false
                        }
                    }
                }
                // The card's cover is hidden as its lines are, till the pill's leaves it: both
                // drawn, two covers lay side by side all the way (120fps on a MIX Flip,
                // 2026-12-20). Out of the big cover, the pill's is the only one.
                if (piece.art && style === ColorOsPillMorph && mediaCard) {
                    if (bridged || artFlown) piece.native?.transitionAlpha = 0f
                    else if (piece.paired) piece.native?.transitionAlpha = piece.nativeTransitionAlpha *
                        min(1f, style.nativeTextLead * (1f - style.pairedOut(f)))
                }
                v.pivotX = 0f
                v.pivotY = 0f
                v.scaleX = kx
                v.scaleY = ky
                v.translationX = tx - layoutX - ax * kx
                v.translationY = ty - layoutY - ay * ky
                val asPill = if (foldingSummary) 1f - ColorOsNotificationMotion.foldContentAlpha(c)
                    else if (summaryFace) ColorOsNotificationMotion.contentOut(c)
                    else if (piece.paired) style.pairedOut(f) else style.earlyOut(f)
                // The blur is on the two ends' whole content (blurCard, setMorphContentBlur), not the
                // pieces: per piece (2d269db, 2026-09-26) the unpaired buttons, rings and pictures
                // showed sharp through it, and it was taken out.
                v.alpha = when {
                    piece.art && bridged -> 0f
                    piece.art && artFlown -> 1f
                    piece.art -> asPill
                    // Out of a circle, only the picture is there at first; the lines join it once
                    // the shape has room for them.
                    else -> lerp(asPill, if (piece.paired) style.circleIn(f) * style.pairedOut(f) else 0f, round)
                }
                if (piece.art) {
                    artDrawn = CoverMorphMotion.Box(box.x + tx - ax * kx, box.y + ty - ay * ky,
                        v.width * kx, v.height * ky)
                    // Round in the card's own corner by the time it lies on the card's artwork.
                    val landed = if (piece.paired && !artFlown) nativeArtRadius * s / max(0.01f, kx)
                        else mini.artworkRestRadius()
                    // A small island's picture is round.
                    val home = lerp(mini.artworkRestRadius(), min(v.width, v.height) / 2f, round)
                    mini.setArtworkMorphRadius(lerp(home, landed, mix))
                }
            }
        }
        traced("MC m.onFrame") { listener.onFrame(this, c) }
        return true
    }

    private fun finish(completed: Boolean) {
        if (!running) return
        running = false
        Choreographer.getInstance().removeFrameCallback(this)
        observe(false)
        placedBox = null
        restore()
        listener.onSettled(this, toNative, completed)
        // Once settled, unless its style brought it into focus as it landed.
        if (completed && toNative && mediaCard && mediaPillTap && Main.miniPlayerLargeArtworkTarget() &&
            !focusStarted) {
            fadeMediaFocus()
        }
    }

    /** Focus the landed player without blurring the pill while its geometry is changing. */
    private fun fadeMediaFocus() {
        focusFades.remove(header)?.cancel()
        val radius = 3f * mini.resources.displayMetrics.density
        val animator = android.animation.ValueAnimator.ofFloat(0f, 1f)
        focusFades[header] = animator
        animator.duration = style.focusFadeMs
        animator.interpolator = android.view.animation.LinearInterpolator()
        animator.addUpdateListener { a ->
            if (!header.isAttachedToWindow || !Main.miniPlayerLargeArtworkTarget()) {
                animator.cancel()
                return@addUpdateListener
            }
            val r = radius * style.focusLeft(a.animatedValue as Float)
            header.setRenderEffect(if (r < 0.5f) null else
                android.graphics.RenderEffect.createBlurEffect(r, r, android.graphics.Shader.TileMode.DECAL))
        }
        animator.addListener(object : android.animation.AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: android.animation.Animator) {
                if (focusFades[header] === animator) {
                    focusFades.remove(header)
                    header.setRenderEffect(null)
                }
            }
        })
        animator.start()
    }

    // ---------------------------------------------------------------- the ends' content blur

    /** ColorOS's capsule content blur (SystemUIPlugin u4.k / u4.b0: 9dp at its far end). */
    private val blurPx = mini.resources.displayMetrics.density * style.blurDp

    /** The card's template: its content views, beside which its glass background is drawn. */
    private var cardContent: List<View> = emptyList()
    private var cardContentAlpha: List<Float> = emptyList()
    private var cardContentFaded = false
    private val mediaCard = landing.media
    /** The radius last written; none yet, so the first is always written. */
    private var cardBlurred = -1f

    /**
     * A notification row's content views - NotificationContentView, the template inside it and
     * nothing of the row's background views, which draw its glass. A media card uses its
     * container, with blur enabled only while opening into large artwork.
     */
    private fun contentViews(root: View): List<View> {
        if (mediaCard) return listOf(root)
        if (!root.javaClass.name.contains("ExpandableNotificationRow")) return emptyList()
        val out = ArrayList<View>()
        fun walk(v: View, depth: Int) {
            if (v.javaClass.name.contains("NotificationContentView") ||
                summaryFace && v.javaClass.name.contains("NotificationChildrenContainer")) {
                out.add(v)
                return
            }
            if (depth >= 3 || v !is android.view.ViewGroup) return
            for (i in 0 until v.childCount) walk(v.getChildAt(i), depth + 1)
        }
        walk(root, 0)
        return out
    }

    /**
     * DECAL, not CLAMP: clamped, the edge pixels were stretched out to the content view's bounds
     * and the blur stood there as a hard-edged block (filmed 2026-09-30, "竖状裁切").
     */
    private fun blurCard(radius: Float) {
        val r = if (radius < 0.5f) 0f else radius
        if (cardBlurred >= 0f && abs(r - cardBlurred) < 0.25f && (r == 0f) == (cardBlurred == 0f)) return
        cardBlurred = r
        val effect = if (r == 0f) null
            else android.graphics.RenderEffect.createBlurEffect(r, r, android.graphics.Shader.TileMode.DECAL)
        cardContent.forEach { v ->
            runCatching { v.setRenderEffect(effect) }
            if (effect == null) blurOwners.remove(v) else blurOwners[v] = this
        }
    }

    /**
     * This morph's blur off its card - written through, whatever it thinks it wrote - and any
     * other card's whose morph is no longer running: a morph dropped for the next one in a run of
     * taps never finished, and its row stayed blurred at rest (filmed 2026-09-30).
     */
    private fun clearBlur() {
        cardContent.forEachIndexed { i, v ->
            if (blurOwners[v].let { it == null || it === this }) {
                runCatching { v.setRenderEffect(null) }
                if (cardContentFaded) v.alpha = cardContentAlpha[i]
                blurOwners.remove(v)
            }
        }
        cardBlurred = 0f
        val stale = blurOwners.entries.filter { !it.value.running }.map { it.key }
        stale.forEach { v ->
            runCatching { v.setRenderEffect(null) }
            blurOwners.remove(v)
        }
    }

    private fun restore() {
        summaryBackdrop?.clear()
        clearBlur()
        mini.setMorphContentBlur(0f)
        pieces.forEach { piece ->
            val v = piece.view
            v.scaleX = 1f
            v.scaleY = 1f
            v.resetPivot()
            v.translationX = piece.baseTx
            v.translationY = piece.baseTy
            v.alpha = 1f
            if (piece.paired && piece.text || piece.art) piece.native?.transitionAlpha = piece.nativeTransitionAlpha
            (v as? TextView)?.let { tv ->
                if (tv.currentTextColor != piece.ownColor) tv.setTextColor(piece.ownColor)
                if (piece.tookText) tv.text = piece.ownText
            }
        }
        mini.endMorph()
        header.setAnimationMatrix(null)
        if (header.outlineProvider === clipOutline) header.outlineProvider = saved.outline
        header.clipToOutline = saved.clip
        header.transitionAlpha = saved.transitionAlpha
        header.visibility = saved.visibility
    }

    /**
     * Where the stack has the card this frame, on screen: its slot plus the stack's own
     * transform, read live, so a stack that moves mid-morph simply moves the far end.
     */
    private fun headerRestBox(): CoverMorphMotion.Box? {
        if (!header.isAttachedToWindow || header.width <= 0 || header.height <= 0) return null
        nativeBox?.invoke()?.let { return it }
        val origin = headerOrigin() ?: return null
        oemMatrix.set(header.matrix)
        corner[0] = 0f
        corner[1] = 0f
        oemMatrix.mapPoints(corner)
        val x0 = corner[0]
        val y0 = corner[1]
        corner[0] = header.width.toFloat()
        corner[1] = 0f
        oemMatrix.mapPoints(corner)
        val w = corner[0] - x0
        val dy = nativeDy?.invoke() ?: 0f
        return CoverMorphMotion.Box(origin[0] + x0, origin[1] + y0 + dy,
            w, drawnHeight() * (w / header.width))
    }

    /**
     * The card's height as the stack draws it. A notification row is laid out at its full
     * height and clipped by the stack to its actual height: a folded group of QQ messages was
     * laid out 3265px tall, children and all, and the morph flew to a card taller than the
     * screen (2026-09-26). Anything else - the media card - is its own height.
     */
    private fun drawnHeight(): Float = runCatching {
        (Xp.callMethod(header, "getActualHeight") as Number).toFloat()
    }.getOrNull()?.takeIf { it > 0f && it <= header.height } ?: header.height.toFloat()

    /** The card's slot on screen: its parent's origin, less any scroll, plus left and top. */
    private fun headerOrigin(): FloatArray? {
        val parent = header.parent as? View ?: return null
        parent.getLocationOnScreen(xy)
        return floatArrayOf(xy[0] - parent.scrollX + header.left.toFloat(),
            xy[1] - parent.scrollY + header.top.toFloat())
    }

    /**
     * Puts the card's own pixels at the container: p -> box.origin + s * p. The renderer draws
     * a view as slot * animationMatrix * ownTransform, so the animation matrix is that mapping
     * with the stack's transform taken back out - whatever the stack writes next frame is taken
     * out again then.
     */
    private fun placeHeader(box: CoverMorphMotion.Box, s: Float) {
        val origin = headerOrigin() ?: return
        oemMatrix.set(header.matrix)
        placedBox = box
        placedScale = s
        placedOem.set(oemMatrix)
        morphMatrix.setScale(s, s)
        morphMatrix.postTranslate(box.x - origin[0], box.y - origin[1])
        if (!oemMatrix.isIdentity) {
            val inverse = Matrix()
            if (oemMatrix.invert(inverse)) morphMatrix.preConcat(inverse)
        }
        header.setAnimationMatrix(morphMatrix)
    }

    /** Layout position inside the mini player; its own pieces carry no parent transform. */
    private fun offsetX(v: View): Float {
        var x = v.left.toFloat()
        var p = v.parent
        while (p is View && p !== mini) { x += p.left; p = p.parent }
        return x
    }

    private fun offsetY(v: View): Float {
        var y = v.top.toFloat()
        var p = v.parent
        while (p is View && p !== mini) { y += p.top; p = p.parent }
        return y
    }

    /** Position inside the card as drawn at rest, the OEM's own offsets (a centred title) included. */
    private fun offsetIn(v: View, ancestor: View, horizontal: Boolean): Float {
        var sum = 0f
        var cur: View? = v
        while (cur != null && cur !== ancestor) {
            sum += if (horizontal) cur.left + cur.translationX else cur.top + cur.translationY
            cur = cur.parent as? View
        }
        return sum
    }

    private fun isInside(v: View, ancestor: View): Boolean {
        var p = v.parent
        while (p is View) {
            if (p === ancestor) return true
            p = p.parent
        }
        return false
    }

    /** Text lines up by where its first glyph starts and by its baseline; anything else by its corner. */
    private fun anchorX(v: View, text: Boolean): Float {
        if (!text || v !is TextView) return 0f
        val layout = v.layout ?: return anchors[v]?.get(0)?.takeIf { !it.isNaN() } ?: v.totalPaddingLeft.toFloat()
        return (v.totalPaddingLeft + layout.getLineLeft(0) - v.scrollX).also { keepAnchor(v, 0, it) }
    }

    /**
     * Each line's anchor as last read with a layout. A line whose text has just changed has none
     * until the next layout pass - baseline -1, no line left - and read as 0 the line jumped by
     * its baseline for that frame: a timer's time, once a second, on the pill's side or the
     * card's (filmed 2026-09-26).
     */
    private val anchors = java.util.WeakHashMap<View, FloatArray>()

    private fun keepAnchor(v: View, at: Int, value: Float) {
        anchors.getOrPut(v) { floatArrayOf(Float.NaN, Float.NaN) }[at] = value
    }

    /**
     * The horizontal scale that makes the pill's line exactly as long as the card's. The two are
     * set in different weights, so by text size alone the glyphs drift apart along the line - by
     * the last digit, most of a stroke. The height stays on the text size ratio.
     */
    private fun textWidthScale(v: TextView, n: TextView, s: Float, bySize: Float): Float {
        val ratio = widthRatio(v, n)
        if (ratio.isNaN()) return bySize
        return (ratio * s).coerceIn(bySize * 0.8f, bySize * 1.25f)
    }

    /**
     * The card's line over the pill's, measured once per text and paint size: two measureText
     * calls per line every frame, and a string made for each, for a number that does not change
     * while the morph runs. NaN when the two do not hold the same text.
     */
    private fun widthRatio(v: TextView, n: TextView): Float {
        val a = v.text
        val b = n.text
        val cached = widthCache[v]
        if (cached != null && cached.mine === a && cached.theirs === b &&
            cached.mineSize == v.textSize && cached.theirSize == n.textSize) return cached.ratio
        val text = a?.toString().orEmpty()
        var ratio = Float.NaN
        if (text.isNotEmpty() && text == b?.toString()) {
            val mine = v.paint.measureText(text)
            val theirs = n.paint.measureText(text)
            if (mine > 0f && theirs > 0f) ratio = theirs / mine
        }
        widthCache[v] = WidthRatio(a, b, v.textSize, n.textSize, ratio)
        return ratio
    }

    private class WidthRatio(val mine: CharSequence?, val theirs: CharSequence?,
                             val mineSize: Float, val theirSize: Float, val ratio: Float)

    private val widthCache = HashMap<View, WidthRatio>()

    private fun anchorY(v: View, text: Boolean): Float {
        if (!text || v !is TextView) return 0f
        val baseline = if (v.layout != null) v.baseline else -1
        if (baseline > 0) return baseline.toFloat().also { keepAnchor(v, 1, it) }
        return anchors[v]?.get(1)?.takeIf { !it.isNaN() } ?: 0f
    }

    companion object {
        /** The most progress per second a let-go hands the spring. */
        private const val MAX_RELEASE_SPEED = 5f

        /** Past this the destination is handed back even if the scene is still moving. */
        private const val SETTLE_LIMIT_MS = 2200L
        private const val PARKED_WAIT_MS = 1500L

        /** A leader's pose this recent stands for the frame's (follow). */
        private const val LED_FRESH_MS = 12L

        /** The nudge spring runs in hundreds of pixels, the scale its thresholds were made for. */
        private const val NUDGE_UNIT = 100f

        /**
         * The container runs straight between the two, unlike the artwork's bowed path: a
         * card-sized shape swinging sideways reads as a slide, not a change of shape. Past
         * either end - a rubber-banded drag, a flick's overshoot - it carries on along the same
         * line; the size only a little, as the artwork's does.
         */
        fun containerFrame(a: CoverMorphMotion.Box, b: CoverMorphMotion.Box,
                           progress: Float): CoverMorphMotion.Box {
            val p = progress.coerceIn(-0.3f, 1.3f)
            val sizeP = progress.coerceIn(-0.025f, 1.025f)
            val cx = lerp(a.cx(), b.cx(), p)
            val w = lerp(a.w, b.w, sizeP)
            val h = lerp(a.h, b.h, sizeP)
            // Held by the top edge: both layouts begin at the top, so their content lines up there.
            val top = lerp(a.y, b.y, p)
            return CoverMorphMotion.Box(cx - w / 2f, top, w, h)
        }

        /** A small island's picture against its circle: ShortcutDisc's ICON_SHARE. */
        const val CIRCLE_ICON_SHARE = 0.62f

        /** Out of a circle, a line comes in once the shape has grown past its first stretch. */
        fun circleIn(p: Float) = smooth(0.12f, 0.4f, p)

        /** The mini player's own controls leave first, before the shape has grown much. */
        fun earlyOut(p: Float) = 1f - smooth(0f, 0.3f, p)

        /** Paired pieces reach the card's elements by the middle and sit there from then on. */
        fun pieceMix(p: Float) = smooth(0f, 0.5f, p)

        /**
         * ...and only fade once they lie exactly over them and the pill's glass has gone from
         * between the two: fading through that glass, the artwork read as dimming, then coming
         * back as the glass cleared.
         */
        fun pairedOut(p: Float) = 1f - smooth(0.85f, 0.93f, p)

        /** How much faster the card's line comes in than the pill's leaves it. */
        const val NATIVE_TEXT_LEAD = 3f

        /** The card comes in under the mini player's material, which still covers it. */
        fun nativeIn(p: Float) = smooth(0.1f, 0.5f, p)

        /** The two ends' content blur at its far end, ColorOS's 9dp. */
        const val BLUR_DP = 9f

        /** Every card content view blurred now, and the morph that blurred it. */
        private val blurOwners = java.util.WeakHashMap<View, MiniCardMorph>()
        private val focusFades = java.util.WeakHashMap<View, android.animation.ValueAnimator>()

        /** The pill's content goes out of focus on its way to the card, all of it by the middle. */
        fun pillBlur(p: Float) = smooth(0f, 0.6f, p)

        /** The card's comes into focus as the pill's glass leaves it, sharp once the pill has gone. */
        fun cardFocus(p: Float) = smooth(0.4f, 0.95f, p)

        /** The media player holds a mild blur until its geometry has landed. */
        fun cardBlurFactor(p: Float, media: Boolean, largeArtwork: Boolean, opening: Boolean,
                           mediaPillTap: Boolean = false) =
            if (!media) 1f - cardFocus(p) else if (largeArtwork && opening && mediaPillTap) 1f else 0f

        /** Compact artwork stays sharp through the pill-to-player handoff. */
        fun pillBlurFactor(p: Float, media: Boolean, largeArtwork: Boolean, opening: Boolean) =
            if (!media) pillBlur(p) else 0f

        fun mediaFocusFade(p: Float) = 1f - smooth(0f, 1f, p)

        /**
         * The mini player's material leaves last and alone. Crossfading the two materials at
         * once would leave both part-transparent in the middle - a dip in the glass.
         */
        fun materialOut(p: Float) = 1f - smooth(0.45f, 0.85f, p)

        fun smooth(start: Float, end: Float, value: Float): Float {
            val t = ((value - start) / (end - start)).coerceIn(0f, 1f)
            return t * t * (3f - 2f * t)
        }

        fun lerp(a: Float, b: Float, t: Float) = a + (b - a) * t

        /**
         * Resistance past a limit: the classic rubber band, 1:1 at first and flattening toward
         * [limit], so the harder the pull the less it gives - never a wall, never a free slide.
         */
        fun rubber(x: Float, limit: Float, give: Float = 0.8f): Float {
            if (x <= 0f || limit <= 0f) return 0f
            return limit * (1f - 1f / (x * give / limit + 1f))
        }
    }
}
