// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 Lewewe (HyperMusicCover-Enhanced, https://github.com/Lewewe/HyperMusicCover-Enhanced)
package com.os4.musiccover

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BlendMode
import android.graphics.BlendModeColorFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewOutlineProvider
import android.view.animation.PathInterpolator
import android.widget.ImageView
import android.widget.SeekBar
import android.widget.TextView
import java.util.WeakHashMap
import kotlin.math.roundToInt

/**
 * The ColorOS 17 lock screen player, built from HyperOS's own media card views: the native
 * ConstraintSet is re-laid out and the views restyled, so taps, seeking and data stay native.
 * Layout follows SystemUIPlugin's `media_card_section.xml`, with taller row spacing and a
 * 1.5dp light inset requested by the maintainer. Motion and light are recreated independently. Only the
 * notification-scope card with [MediaCardConfig.STYLE_COLOROS] reaches this: the HyperOS pill,
 * the ColorOS capsule and the island card never do.
 */
internal object ColorOsMediaCard {
    private const val LEFT = 1
    private const val RIGHT = 2
    private const val TOP = 3
    private const val BOTTOM = 4
    private const val START = 6
    private const val END = 7
    private const val PARENT = 0

    const val HEIGHT_DP = 157f
    const val LAYOUT_SCALE = HEIGHT_DP / 144f
    private const val SECONDARY = 0x8AFFFFFF.toInt() // coui_color_label_secondary_dark
    private const val TRACK = 0x26FFFFFF // coui_color_label_quaternary_dark
    // Media card fill over the row blur: plugin common/util/c.b("#BF000000", "#1A000000"), angle -180.
    private val SCRIM = intArrayOf(0xBF000000.toInt(), 0x1A000000)
    // Expanded island: plugin CardGradientOverlayView, card_background_gradient_middle/bottom_color
    // (#FF000000 -> #05000000) as one linear ramp over the whole card height.
    private val ISLAND_SCRIM = intArrayOf(0xFF000000.toInt(), 0x05000000)
    private val BOLD = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    private val TEXT_SWITCH = PathInterpolator(0.3f, 0f, 0.1f, 1f)
    private const val TEXT_SWITCH_MS = 300L

    /** Rewrites HyperOS's normal [set] (and the artwork's [albumSet]) to ColorOS 17 geometry. */
    fun relayout(set: Any, albumSet: Any?, context: Context) {
        val density = context.resources.displayMetrics.density
        fun id(name: String) = context.resources.getIdentifier(name, "id", context.packageName)
        fun px(dp: Float) = (dp * LAYOUT_SCALE * density).roundToInt()
        fun box(name: String, w: Float, h: Float): Int {
            val view = id(name)
            if (view == 0) return 0
            Xp.callMethod(set, "clear", view)
            Xp.callMethod(set, "constrainWidth", view, if (w < 0) 0 else px(w))
            Xp.callMethod(set, "constrainHeight", view, px(h))
            return view
        }
        fun link(view: Int, side: Int, target: Int, targetSide: Int, margin: Float = 0f) {
            if (view != 0 && (target == PARENT || target != 0)) Xp.callMethod(set, "connect", view, side, target, targetSide, px(margin))
        }
        id("media_bg").takeIf { it != 0 }?.let { Xp.callMethod(set, "constrainHeight", it, (HEIGHT_DP * density).roundToInt()) }
        val art = box("album_art", 44f, 44f)
        link(art, START, PARENT, START, 16f); link(art, TOP, PARENT, TOP, 16f)
        // Preserve an optional fifth app action above; output selection owns the bottom-right slot.
        val last = box("action4", 42f, 42f)
        link(last, END, PARENT, END, 48f); link(last, TOP, PARENT, TOP, 7f)
        for ((name, height, top) in listOf(Triple("header_title", 24f, 16f), Triple("header_artist", 20f, 2f))) {
            val text = box(name, -1f, height)
            link(text, START, art, END, 10f)
            link(text, END, last, START, 3f)
            if (name == "header_title") link(text, TOP, PARENT, TOP, top) else link(text, TOP, id("header_title"), BOTTOM, top)
            if (text != 0) {
                Xp.callMethod(set, "setGoneMargin", text, START, px(16f))
                Xp.callMethod(set, "setGoneMargin", text, END, px(52f))
                Xp.callMethod(set, "setHorizontalBias", text, 0f)
            }
        }
        // Scale the native layout as one block, rather than adding unrelated gaps between rows.
        val elapsed = box("media_elapsed_time", 27.7f, 14f)
        link(elapsed, START, PARENT, START, 16f); link(elapsed, TOP, PARENT, TOP, 68f)
        val total = box("media_total_time", 27.7f, 14f)
        link(total, END, PARENT, END, 16f); link(total, TOP, PARENT, TOP, 68f)
        // The native bar stays for touch only (24dp, clear of the buttons); ColorOsProgress draws it.
        val bar = box("media_progress_bar", -1f, 24f)
        link(bar, START, elapsed, END, 4f); link(bar, END, total, START, 4f)
        link(bar, TOP, elapsed, TOP); link(bar, BOTTOM, elapsed, BOTTOM)
        // Bottom-anchored at the inset the top-88dp row had on the 157dp card, so the row rides up with the
        // shorter AOD card (seek row hidden) instead of hanging out of it.
        val play = box("action2", 42f, 42f)
        link(play, LEFT, PARENT, LEFT); link(play, RIGHT, PARENT, RIGHT)
        link(play, BOTTOM, PARENT, BOTTOM, HEIGHT_DP / LAYOUT_SCALE - 88f - 42f)
        val prev = box("action1", 42f, 42f)
        link(prev, RIGHT, play, LEFT, 21f); link(prev, TOP, play, TOP)
        val next = box("action3", 42f, 42f)
        link(next, LEFT, play, RIGHT, 21f); link(next, TOP, play, TOP)
        val first = box("action0", 42f, 42f)
        link(first, LEFT, PARENT, LEFT, 16f); link(first, TOP, play, TOP)
        val output = box("media_seamless", 42f, 42f)
        link(output, END, PARENT, END, 16f); link(output, TOP, play, TOP)
        if (albumSet != null) {
            id("album_art_image").takeIf { it != 0 }?.let {
                Xp.callMethod(albumSet, "constrainWidth", it, px(44f))
                Xp.callMethod(albumSet, "constrainHeight", it, px(44f))
            }
            // The app badge would cover half of a 44dp cover.
            id("icon").takeIf { it != 0 }?.let { Xp.callMethod(albumSet, "setVisibility", it, View.GONE) }
        }
    }

    /** Text, colour, background and progress styling for one card; [restore] puts HyperOS's back. */
    class Decor(private val holder: Any, /** The background motion over the card's glass, if any. */ private val motion: () -> View?) {
        private val texts = WeakHashMap<TextView, TextState>()
        private var bg: View? = null
        private var bgForeground: Drawable? = null
        private var surfaceForeground: Drawable? = null
        private var light: IslandMediaLight? = null
        private var surfaceStyle = -1
        private var artColor = Color.WHITE
        private val lightPosition = IntArray(2)
        private var play: View? = null
        private var playBackground: Drawable? = null
        private var seek: SeekBar? = null
        private var seekAlpha = 1f
        private var progress: ColorOsProgress? = null
        private var accentFrom: Any? = null
        private var seekBackground: Drawable? = null
        private var nativeHeight = 0
        private var headerHeight = 0
        private var outputIconSize: Pair<Int, Int>? = null
        private var sourcePackage: String? = null
        private var sourceIcon: Drawable? = null
        private var sourceHost: View? = null

        private val buttons = WeakHashMap<ImageView, ButtonState>()
        private class ButtonState(val scale: ImageView.ScaleType, val l: Int, val t: Int, val r: Int, val b: Int)
        private class TextState(val size: Float, val typeface: Typeface?, val gravity: Int, val padding: Boolean)

        private fun restyle(density: Float) {
            fun style(name: String, sizeDp: Float, color: Int, bold: Boolean, gravity: Int) {
                val text = field(name) as? TextView ?: return
                texts.getOrPut(text) { TextState(text.textSize, text.typeface, text.gravity, text.includeFontPadding) }
                val size = sizeDp * LAYOUT_SCALE
                if (text.textSize != size * density) text.setTextSize(TypedValue.COMPLEX_UNIT_DIP, size)
                val face = if (bold) BOLD else Typeface.DEFAULT
                if (text.typeface != face) text.typeface = face
                if (text.currentTextColor != color) text.setTextColor(color)
                if (text.gravity != gravity) text.gravity = gravity
                if (text.includeFontPadding) text.includeFontPadding = false
            }
            style("titleText", 16f, Color.WHITE, true, Gravity.START or Gravity.CENTER_VERTICAL)
            style("artistText", 14f, SECONDARY, false, Gravity.START or Gravity.CENTER_VERTICAL)
            style("elapsedTimeView", 10f, SECONDARY, false, Gravity.CENTER)
            style("totalTimeView", 10f, SECONDARY, false, Gravity.CENTER)
            // ColorOS draws 36dp glyph boxes in 42dp slots (media_card_button_hot_area_padding 3dp).
            actions.filterIsInstance<ImageView>().forEach { button ->
                val pad = (3f * LAYOUT_SCALE * density).roundToInt()
                buttons.getOrPut(button) { ButtonState(button.scaleType, button.paddingLeft, button.paddingTop, button.paddingRight, button.paddingBottom) }
                if (button.scaleType != ImageView.ScaleType.FIT_CENTER) button.scaleType = ImageView.ScaleType.FIT_CENTER
                if (button.paddingLeft != pad || button.paddingTop != pad) button.setPadding(pad, pad, pad, pad)
            }
            (field("seamlessIcon") as? ImageView)?.let { icon ->
                val params = icon.layoutParams ?: return@let
                if (outputIconSize == null) outputIconSize = params.width to params.height
                val size = (36f * LAYOUT_SCALE * density).roundToInt()
                if (params.width != size || params.height != size) {
                    params.width = size; params.height = size; icon.layoutParams = params
                }
            }
            // HyperOS resets the card to 185dp after AOD (onFullAodStateChanged); the stack reads
            // MiuiMediaHeaderView.mediaLockScreenHeight. Both use the adapted height; AOD keeps its own size.
            val target = (HEIGHT_DP * density).roundToInt()
            (field("mediaBg") as? View)?.let { bg ->
                val params = bg.layoutParams ?: return@let
                if (nativeHeight == 0) nativeHeight = bg.resources.getIdentifier("qs_media_session_height_expanded", "dimen", "com.android.systemui")
                    .takeIf { it != 0 }?.let { bg.resources.getDimensionPixelSize(it) } ?: return@let
                if (params.height == nativeHeight) { params.height = target; bg.layoutParams = params }
                val header = (field("player") as? View)?.parent ?: return@let
                runCatching {
                    val lock = Xp.getObjectField(header, "mediaLockScreenHeight") as Int
                    if (lock != target) { if (headerHeight == 0) headerHeight = lock; Xp.setObjectField(header, "mediaLockScreenHeight", target) }
                }
            }
        }

        fun apply(album: ImageView, playing: Boolean, artwork: android.graphics.drawable.Icon?, packageName: String?, islandGlass: Boolean) {
            val density = album.resources.displayMetrics.density
            restyle(density)
            val host = field("player") as? View
            if (packageName != sourcePackage || host !== sourceHost) {
                sourceIcon?.let { sourceHost?.overlay?.remove(it) }
                sourceIcon = null
                sourcePackage = packageName; sourceHost = host
                if (packageName != null && host != null) {
                    sourceIcon = runCatching { album.context.packageManager.getApplicationIcon(packageName).mutate() }.getOrNull()
                    sourceIcon?.let { host.overlay.add(it) }
                }
            }
            syncSourceIcon(density)

            applySurface(islandGlass)
            (actions.getOrNull(2) as? View)?.let { button ->
                if (play == null) { play = button; playBackground = button.background }
                if (button.background !is PlayCircle) button.background = PlayCircle()
            }
            (field("seekBar") as? SeekBar)?.let { bar ->
                if (seek == null) { seek = bar; seekAlpha = bar.alpha; seekBackground = bar.background }
                if (bar.alpha != 0f) bar.alpha = 0f
                // Its borderless ripple draws on the card, alpha or not.
                if (bar.background != null) bar.background = null
                val host = field("player") as? View ?: return@let
                val drawn = progress ?: ColorOsProgress(bar, density).also { progress = it; host.overlay.add(it) }
                // The cover view often has no drawable of its own; MediaData's artwork is the source.
                val art: Any? = artwork ?: album.drawable
                if (art != null && art !== accentFrom) {
                    accentFrom = art
                    val image = if (art is android.graphics.drawable.Icon) runCatching { art.loadDrawable(album.context) }.getOrNull() else art as Drawable
                    if (image != null) applyAccent(drawn, accent(image))
                }
                drawn.playing = playing
                drawn.sync()
            }
        }

        private fun applyAccent(drawn: ColorOsProgress, color: Int) {
            artColor = color
            drawn.accent = color
            light?.tint(color)
        }

        private fun applySurface(islandGlass: Boolean) {
            val view = motion() ?: (field("mediaBg") ?: field("mediaBgView")) as? View ?: return
            val style = when {
                islandGlass -> 1
                else -> 0
            }
            if (bg !== view || surfaceStyle != style) {
                releaseSurface()
                surfaceStyle = style
                bg = view
                bgForeground = view.foreground
                val wave = IslandMediaLight(radius(view), view.resources.displayMetrics.density).also { it.tint(artColor) }
                light = wave
                val shade = when {
                    islandGlass -> ScrimDrawable(view, ISLAND_SCRIM)
                    else -> ScrimDrawable(view, SCRIM)
                }
                surfaceForeground = LayerDrawable(arrayOf(shade, wave))
            }
            if (view.foreground !== surfaceForeground) view.foreground = surfaceForeground
        }

        /** The motion came or went: the scrim and the light move onto what is now in front. */
        fun resurface() { if (bg != null) applySurface(surfaceStyle == 1) }

        fun artworkLight() {
            val target = bg ?: return
            val cover = field("albumImageView") as? View ?: return
            if (!target.isShown || !Main.screenOnCached() || MiniPlayerScene.aodActive) return
            // As on ColorOS 17: the light starts from the card's own cover. With the big cover on
            // the lock screen the thumbnail is hidden, and there is no track-change light.
            if (!cover.isShown || cover.alpha < .5f) return
            target.getLocationOnScreen(lightPosition)
            val left = lightPosition[0]
            val top = lightPosition[1]
            cover.getLocationOnScreen(lightPosition)
            light?.tint(artColor)
            light?.burst(lightPosition[0] - left + cover.width / 2f, lightPosition[1] - top + cover.height / 2f)
        }

        fun touchLight(x: Float, y: Float): Boolean {
            val target = bg ?: return false
            val wave = light ?: return false
            if (!target.isShown || MiniPlayerScene.aodActive) return false
            target.getLocationOnScreen(lightPosition)
            wave.follow(x - lightPosition[0], y - lightPosition[1])
            return true
        }

        fun releaseTouchLight() { light?.releaseTouch() }

        fun stopLight() { light?.dispose() }

        private fun releaseSurface() {
            light?.dispose()
            light = null
            bg?.let { if (it.foreground === surfaceForeground) it.foreground = bgForeground }
            bg = null
            bgForeground = null
            surfaceForeground = null
        }

        private var reveal: ValueAnimator? = null

        /**
         * Leaving the AOD, HyperOS grows its card to uncover the seek row under the buttons. Ours sits above
         * them, so it would pop in and push the buttons down in one frame: slide the row down from where the
         * [fromHeight] AOD card had it and fade the seek row in, over the card's own growth.
         */
        fun wake(fromHeight: Int) {
            val res = (field("player") as? View)?.resources ?: return
            val delta = (HEIGHT_DP * res.displayMetrics.density).roundToInt() - fromHeight
            if (delta <= 0) return
            val row = (actions.take(4) + field("seamless")).filterIsInstance<View>()
            val seekRow = listOf(field("elapsedTimeView"), field("totalTimeView")).filterIsInstance<View>()
            reveal?.cancel()
            reveal = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 300
                interpolator = TEXT_SWITCH
                addUpdateListener {
                    val f = it.animatedValue as Float
                    row.forEach { v -> v.translationY = -delta * (1f - f) }
                    seekRow.forEach { v -> v.alpha = f }
                    progress?.reveal = f
                }
                start()
            }
        }

        private var sleepAnim: ValueAnimator? = null

        /**
         * Entering the AOD, HyperOS hides the seek row and shrinks the card in one frame. Undo that for a moment:
         * shrink the card from [fromHeight] and fade the seek row out, the reverse of [wake], then hide it.
         */
        fun sleep(fromHeight: Int) {
            val bg = field("mediaBg") as? View ?: return
            val params = bg.layoutParams ?: return
            val toHeight = params.height
            val delta = fromHeight - toHeight
            if (toHeight <= 0 || delta <= 0) return
            val seekRow = listOf(field("elapsedTimeView"), field("totalTimeView")).filterIsInstance<View>()
            val hidden = seekRow + listOfNotNull(field("seekBar") as? View)
            hidden.forEach { it.visibility = View.VISIBLE }
            reveal?.cancel(); sleepAnim?.cancel()
            sleepAnim = ValueAnimator.ofFloat(1f, 0f).apply {
                duration = 300
                interpolator = TEXT_SWITCH
                addUpdateListener {
                    val f = it.animatedValue as Float
                    params.height = toHeight + (delta * f).roundToInt(); bg.layoutParams = params
                    seekRow.forEach { v -> v.alpha = f }
                    progress?.reveal = f
                }
                addListener(object : android.animation.AnimatorListenerAdapter() {
                    private var cancelled = false
                    override fun onAnimationCancel(animation: android.animation.Animator) { cancelled = true }
                    override fun onAnimationEnd(animation: android.animation.Animator) {
                        seekRow.forEach { it.alpha = 1f }
                        progress?.reveal = 1f
                        // Cancelled by a wake: HyperOS has already laid the card out for the lock screen.
                        if (!cancelled) hidden.forEach { it.visibility = View.GONE }
                    }
                })
                start()
            }
        }

        /** A wake during [sleep]: stop before HyperOS lays the lock-screen card out. */
        fun cancelSleep() { sleepAnim?.cancel(); sleepAnim = null }

        /** Called before every draw: the overlay follows the invisible native bar. */
        fun sync() {
            if (texts.isEmpty()) return
            texts.keys.firstOrNull()?.let {
                val density = it.resources.displayMetrics.density
                restyle(density); syncSourceIcon(density)
            }
            progress?.sync()
        }

        private fun syncSourceIcon(density: Float) {
            val host = sourceHost ?: return
            val icon = sourceIcon ?: return
            val size = (24f * LAYOUT_SCALE * density).roundToInt()
            val inset = (16f * LAYOUT_SCALE * density).roundToInt()
            val left = if (host.layoutDirection == View.LAYOUT_DIRECTION_RTL) inset else host.width - inset - size
            if (icon.bounds.left != left || icon.bounds.top != inset || icon.bounds.width() != size) {
                icon.setBounds(left, inset, left + size, inset + size)
            }
        }

        fun restore() {
            reveal?.let { it.cancel(); it.end() }; reveal = null
            cancelSleep()
            sourceIcon?.let { sourceHost?.overlay?.remove(it) }
            sourceIcon = null; sourcePackage = null; sourceHost = null
            texts.forEach { (text, state) ->
                text.setTextSize(TypedValue.COMPLEX_UNIT_PX, state.size)
                text.typeface = state.typeface; text.gravity = state.gravity; text.includeFontPadding = state.padding
            }
            texts.clear()
            buttons.forEach { (button, state) -> button.scaleType = state.scale; button.setPadding(state.l, state.t, state.r, state.b) }
            buttons.clear()
            outputIconSize?.let { size -> (field("seamlessIcon") as? ImageView)?.let { icon ->
                icon.layoutParams?.let { params -> params.width = size.first; params.height = size.second; icon.layoutParams = params }
            } }; outputIconSize = null
            releaseSurface()
            play?.background = playBackground; play = null
            seek?.let { it.alpha = seekAlpha; it.background = seekBackground }; seek = null; seekBackground = null
            (field("mediaBg") as? View)?.let { bg ->
                val params = bg.layoutParams
                if (nativeHeight != 0 && params != null && params.height == (HEIGHT_DP * bg.resources.displayMetrics.density).roundToInt()) {
                    params.height = nativeHeight; bg.layoutParams = params
                }
                if (headerHeight != 0) ((field("player") as? View)?.parent)?.let { runCatching { Xp.setObjectField(it, "mediaLockScreenHeight", headerHeight) } }
            }
            nativeHeight = 0; headerHeight = 0
            progress?.let { it.release(); (field("player") as? View)?.overlay?.remove(it) }; progress = null
            accentFrom = null
        }

        /** Captures the shown title/artist, so [TextSwitch.play] can cross-fade to the new song. */
        fun snapshot(): TextSwitch? {
            val host = field("player") as? View ?: return null
            if (!host.isShown) return null
            val shots = listOf("titleText", "artistText").mapNotNull { name ->
                val text = field(name) as? TextView ?: return@mapNotNull null
                if (text.width <= 0 || text.height <= 0 || !text.isShown) return@mapNotNull null
                val bitmap = Bitmap.createBitmap(text.width, text.height, Bitmap.Config.ARGB_8888)
                text.draw(Canvas(bitmap))
                Triple(text, text.text.toString(), bitmap)
            }
            return if (shots.isEmpty()) null else TextSwitch(host, shots)
        }

        // The holder's views never change; restyle() runs every frame, so look them up once.
        private val fields = HashMap<String, Any?>()
        private fun field(name: String): Any? = fields.getOrPut(name) { runCatching { Xp.getObjectField(holder, name) }.getOrNull() }
        private var actionCache: List<*> = emptyList<Any>()
        private val actions: List<*> get() = actionCache.ifEmpty {
            runCatching { Xp.callMethod(holder, "getActionList") as? List<*> }.getOrNull().orEmpty().also { actionCache = it }
        }
    }

    /** ColorOS's MediaTextSwitcher: the old line fades out as the new one fades in, 300ms. */
    class TextSwitch(private val host: View, private val shots: List<Triple<TextView, String, Bitmap>>) {
        fun play() {
            for ((text, before, bitmap) in shots) {
                if (text.text.toString() == before || !text.isShown) { bitmap.recycle(); continue }
                val old = BitmapDrawable(text.resources, bitmap)
                val at = IntArray(2).also { text.getLocationInWindow(it) }
                val origin = IntArray(2).also { host.getLocationInWindow(it) }
                old.setBounds(at[0] - origin[0], at[1] - origin[1], at[0] - origin[0] + bitmap.width, at[1] - origin[1] + bitmap.height)
                host.overlay.add(old)
                text.alpha = 0f
                ValueAnimator.ofFloat(0f, 1f).apply {
                    duration = TEXT_SWITCH_MS
                    interpolator = TEXT_SWITCH
                    addUpdateListener {
                        val f = it.animatedValue as Float
                        text.alpha = f
                        old.alpha = ((1f - f) * 255).roundToInt()
                    }
                    addListener(object : android.animation.AnimatorListenerAdapter() {
                        override fun onAnimationEnd(animation: android.animation.Animator) {
                            host.overlay.remove(old); text.alpha = 1f; bitmap.recycle()
                        }
                    })
                    start()
                }
            }
        }
    }

    /** The card fill ColorOS lays over its row blur, clipped to the native card outline. */
    private class ScrimDrawable(private val owner: View, colors: IntArray) : GradientDrawable(Orientation.TOP_BOTTOM, colors) {
        private val outline = Outline()
        override fun onBoundsChange(r: android.graphics.Rect) {
            super.onBoundsChange(r)
            owner.outlineProvider?.getOutline(owner, outline)
            cornerRadius = outline.radius.takeIf { it > 0f } ?: radius(owner)
        }
    }

    private class PlayCircle : GradientDrawable() {
        init { shape = OVAL; setColor(0x29FFFFFF) } // plugin drawable button_oval_shape (dark)
    }

    /**
     * ColorOS's media seekbar: 4dp track/fill, growing together to 6dp while dragging, in the artwork
     * accent. While playing, the last ~80dp of the fill eases into a white head and a soft accent
     * light trails it, growing in over the first ~20% of the song; paused, both fade out.
     * The head glides between the once-a-second ticks (~165ms).
     * Reimplemented from those measurements, not OPPO's shader.
     */
    class ColorOsProgress(private val bar: SeekBar, private val density: Float) : Drawable() {
        var accent = Color.WHITE
            set(value) {
                field = value
                glowPaint.colorFilter = BlendModeColorFilter(blend(value, Color.WHITE, 0.35f), BlendMode.SRC_IN)
                invalidateSelf()
            }
        var playing = false
            set(value) { field = value; fadeTo(if (value) 1f else 0f) }
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)
        private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG).apply { blendMode = BlendMode.PLUS }
        private val rect = RectF()
        private val fillPath = Path()
        private val matrix = Matrix()
        private var trackLeft = 0f
        private var trackRight = 0f
        // White over the fill, by distance behind the head (0 = 80dp back, 1 = head).
        private val whiteWeights = floatArrayOf(0f, 26f / 255f, 59f / 255f, 128f / 255f, 196f / 255f, 242f / 255f, 1f)
        private val whitePositions = floatArrayOf(0f, 0.25f, 0.46f, 0.6f, 0.74f, 0.88f, 1f)
        private var whiten: LinearGradient? = null
        private var gradientAccent = Color.TRANSPARENT
        private var gradientShine = -1f
        private var target = -1f
        private var shown = -1f
        private var shine = 0f
        private var glide: ValueAnimator? = null
        private var fade: ValueAnimator? = null
        private var dragging = false
        private var trackingListener: SeekBar.OnSeekBarChangeListener? = null
        private var thickness = 4f
        private var thicknessAnimation: ValueAnimator? = null
        private var dragLight = 1f
        private var dragFade: ValueAnimator? = null
        private val previousTouch = touchListener()
        private val touch = View.OnTouchListener { _, event -> onTouch(event) }

        init { bar.setOnTouchListener(touch) }

        private fun touchListener(): View.OnTouchListener? = runCatching {
            val info = Xp.getObjectField(bar, "mListenerInfo") ?: return@runCatching null
            Xp.getObjectField(info, "mOnTouchListener") as? View.OnTouchListener
        }.getOrNull()

        private fun onTouch(event: MotionEvent): Boolean {
            if (!bar.isEnabled) { stopTracking(); return false }
            if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                trackingListener = runCatching {
                    Xp.getObjectField(bar, "mOnSeekBarChangeListener") as? SeekBar.OnSeekBarChangeListener
                }.getOrNull() ?: return false
                dragging = true
                glide?.cancel()
                bar.isPressed = true
                bar.parent?.requestDisallowInterceptTouchEvent(true)
                trackingListener?.onStartTrackingTouch(bar)
                resize(6f)
                fadeDragLight(0f)
            }
            if (!dragging) return false
            if (event.actionMasked != MotionEvent.ACTION_CANCEL) {
                MediaSeekPosition.progress(event.x, bar.width, bar.paddingLeft, bar.paddingRight,
                    bar.min, bar.max, bar.layoutDirection == View.LAYOUT_DIRECTION_RTL)?.let { value ->
                    bar.progress = value
                    trackingListener?.onProgressChanged(bar, value, true)
                    sync()
                }
            }
            if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                stopTracking()
                if (event.actionMasked == MotionEvent.ACTION_UP) bar.performClick()
            }
            return true
        }

        private fun stopTracking() {
            if (!dragging) return
            dragging = false
            bar.isPressed = false
            trackingListener?.onStopTrackingTouch(bar)
            trackingListener = null
            bar.parent?.requestDisallowInterceptTouchEvent(false)
            resize(4f)
            fadeDragLight(1f)
        }

        private fun fadeDragLight(value: Float) {
            dragFade?.cancel()
            dragFade = ValueAnimator.ofFloat(dragLight, value).apply {
                duration = if (value > 0f) 450 else 300
                interpolator = TEXT_SWITCH
                addUpdateListener { dragLight = it.animatedValue as Float; invalidateSelf() }
                start()
            }
        }

        private fun resize(height: Float) {
            thicknessAnimation?.cancel()
            thicknessAnimation = ValueAnimator.ofFloat(thickness, height).apply {
                duration = if (height > thickness) 180 else 220
                interpolator = TEXT_SWITCH
                addUpdateListener { thickness = it.animatedValue as Float; invalidateSelf() }
                start()
            }
        }

        fun sync() {
            val left = bar.left.toFloat() + bar.paddingLeft
            val right = bar.right.toFloat() - bar.paddingRight
            val centre = (bar.top + bar.bottom) / 2f
            trackLeft = left
            trackRight = right
            val tail = (MediaProgressLight.START_DP + MediaProgressLight.LENGTH_DP) * density
            val rtl = bar.layoutDirection == View.LAYOUT_DIRECTION_RTL
            // Include the inset and the whole tail on the trailing side of the progress head.
            val box = android.graphics.Rect(kotlin.math.floor(left - if (rtl) 0f else tail).toInt(),
                (centre - MediaProgressLight.HALF_HEIGHT_DP * density).toInt(),
                kotlin.math.ceil(right + if (rtl) tail else 0f).toInt(),
                (centre + MediaProgressLight.HALF_HEIGHT_DP * density).toInt())
            if (bounds != box) setBounds(box)
            val p = if (bar.max > bar.min)
                ((bar.progress.toDouble() - bar.min) / (bar.max.toDouble() - bar.min)).toFloat().coerceIn(0f, 1f)
            else 0f
            if (dragging) {
                glide?.cancel()
                target = p; shown = p
                invalidateSelf()
                return
            }
            if (p == target) return
            val tick = target >= 0f && p > target && p - target < 0.03f
            target = p
            glide?.cancel()
            if (tick) glide = ValueAnimator.ofFloat(shown, p).apply {
                duration = 165
                addUpdateListener { shown = it.animatedValue as Float; invalidateSelf() }
                start()
            } else { shown = p; invalidateSelf() }
        }

        private var fadeTarget = 0f
        private fun fadeTo(value: Float) {
            if (fadeTarget == value) return
            fadeTarget = value
            fade?.cancel()
            fade = ValueAnimator.ofFloat(shine, value).apply {
                duration = if (value > 0f) 450 else 300
                interpolator = TEXT_SWITCH
                addUpdateListener { shine = it.animatedValue as Float; invalidateSelf() }
                start()
            }
        }

        fun release() {
            stopTracking()
            glide?.cancel(); fade?.cancel(); thicknessAnimation?.cancel(); dragFade?.cancel()
            if (touchListener() === touch) bar.setOnTouchListener(previousTouch)
        }

        /** Wake reveal (0..1); the fill/glow paints set their own alpha, so it is applied as a layer. */
        var reveal = 1f
            set(value) { field = value; invalidateSelf() }

        override fun draw(canvas: Canvas) {
            if (reveal <= 0f) return
            if (reveal >= 1f) { drawBar(canvas); return }
            val layer = canvas.saveLayerAlpha(bounds.left.toFloat(), bounds.top.toFloat(), bounds.right.toFloat(),
                bounds.bottom.toFloat(), (reveal * 255).toInt())
            drawBar(canvas)
            canvas.restoreToCount(layer)
        }

        private fun drawBar(canvas: Canvas) {
            val b = bounds
            val w = trackRight - trackLeft
            if (w <= 0f || bar.visibility != View.VISIBLE || !bar.isShown) return
            val cy = b.exactCenterY()
            val left = trackLeft
            // COUI's default intent size resets both heights to 4dp after reading the layout XML.
            val radius = thickness * density / 2f
            paint.shader = null
            paint.color = TRACK
            rect.set(left, cy - radius, trackRight, cy + radius)
            canvas.drawRoundRect(rect, radius, radius, paint)
            val p = shown.coerceIn(0f, 1f)
            if (p <= 0f) return
            val checkpoint = canvas.save()
            if (bar.layoutDirection == View.LAYOUT_DIRECTION_RTL) canvas.scale(-1f, 1f, (left + trackRight) / 2f, cy)
            val head = left + w * p
            val grow = MediaProgressLight.growth(p)
            if (shine > 0f && grow > 0f && dragLight > 0f) {
                val length = MediaProgressLight.LENGTH_DP * density * grow
                val height = MediaProgressLight.HALF_HEIGHT_DP * density * grow
                val glowHead = head - MediaProgressLight.START_DP * density
                rect.set(glowHead - length, cy - height, glowHead, cy + height)
                glowPaint.alpha = (shine * dragLight * 255).toInt()
                canvas.drawBitmap(MediaProgressLight.mask, null, rect, glowPaint)
            }
            paint.color = accent
            rect.set(left, cy - radius, head, cy + radius)
            if (shine > 0f) {
                if (gradientAccent != accent || gradientShine != shine) {
                    val colors = IntArray(whiteWeights.size) { blend(accent, Color.WHITE, whiteWeights[it] * shine) }
                    whiten = LinearGradient(0f, 0f, 1f, 0f, colors, whitePositions, Shader.TileMode.CLAMP)
                    gradientAccent = accent; gradientShine = shine
                }
                matrix.setScale(80 * density, 1f); matrix.postTranslate(head - 80 * density, 0f)
                whiten?.setLocalMatrix(matrix)
                paint.shader = whiten
            }
            // A small taper keeps the bright cap from appearing thicker than the coloured body.
            if (head - left > radius * 2f) {
                val tipRadius = radius - 0.25f * density
                val tipCentre = head - tipRadius
                val taperStart = maxOf(left + radius, tipCentre - 8f * density)
                val control = (taperStart + tipCentre) / 2f
                fillPath.rewind()
                fillPath.moveTo(left + radius, cy - radius)
                fillPath.lineTo(taperStart, cy - radius)
                fillPath.cubicTo(control, cy - radius, control, cy - tipRadius, tipCentre, cy - tipRadius)
                fillPath.arcTo(head - 2f * tipRadius, cy - tipRadius, head, cy + tipRadius, -90f, 180f, false)
                fillPath.cubicTo(control, cy + tipRadius, control, cy + radius, taperStart, cy + radius)
                fillPath.lineTo(left + radius, cy + radius)
                fillPath.arcTo(left, cy - radius, left + 2f * radius, cy + radius, 90f, 180f, false)
                fillPath.close()
                canvas.drawPath(fillPath, paint)
            } else canvas.drawRoundRect(rect, radius, radius, paint)
            paint.shader = null
            canvas.restoreToCount(checkpoint)
        }

        override fun setAlpha(alpha: Int) { paint.alpha = alpha }
        override fun setColorFilter(colorFilter: ColorFilter?) { paint.colorFilter = colorFilter; glowPaint.colorFilter = colorFilter }
        @Deprecated("Deprecated in Java")
        override fun getOpacity() = PixelFormat.TRANSLUCENT
    }

    /** HyperOS's card corner, used until the card's outline reports one. */
    private fun radius(view: View): Float = runCatching {
        val id = view.resources.getIdentifier("notification_item_bg_radius", "dimen", "com.android.systemui")
        view.resources.getDimension(id)
    }.getOrDefault(24 * view.resources.displayMetrics.density)

    /** The artwork colour ColorOS tints its progress with; white when the cover has none. */
    internal fun accent(drawable: Drawable): Int = runCatching {
        // Artwork is often a HARDWARE bitmap, which a software Canvas can't draw; copy it first.
        val source = (drawable as? BitmapDrawable)?.bitmap
        val bitmap = if (source != null) {
            val soft = if (source.config == Bitmap.Config.HARDWARE) source.copy(Bitmap.Config.ARGB_8888, false) else source
            Bitmap.createScaledBitmap(soft, 48, 48, true).also { if (soft !== source && soft !== it) soft.recycle() }
        } else Bitmap.createBitmap(48, 48, Bitmap.Config.ARGB_8888).also {
            val copy = drawable.constantState?.newDrawable()?.mutate() ?: drawable
            copy.setBounds(0, 0, 48, 48); copy.draw(Canvas(it))
        }
        try {
            MediaCardColorExtractor.extractThemePalette(bitmap, 1).onBlackBackground.firstOrNull() ?: Color.WHITE
        } finally { if (bitmap !== source) bitmap.recycle() }
    }.getOrDefault(Color.WHITE)

    private fun blend(a: Int, b: Int, t: Float): Int = Color.rgb(
        (Color.red(a) + (Color.red(b) - Color.red(a)) * t).roundToInt(),
        (Color.green(a) + (Color.green(b) - Color.green(a)) * t).roundToInt(),
        (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * t).roundToInt())

    /** Rounded artwork shape: 10dp on the 44dp cover. */
    val artOutline = object : ViewOutlineProvider() {
        override fun getOutline(view: View, outline: Outline) {
            outline.setRoundRect(0, 0, view.width, view.height, 10f * LAYOUT_SCALE * view.resources.displayMetrics.density)
        }
    }
}
