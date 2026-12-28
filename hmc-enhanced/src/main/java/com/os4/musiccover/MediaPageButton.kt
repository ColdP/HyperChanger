// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 Lewewe (HyperMusicCover-Enhanced, https://github.com/Lewewe/HyperMusicCover-Enhanced)
//
// Bundled into HyperChanger. Fixed replacement for the media card's right-hand action4 slot
// (the player's second custom action: a like / desktop-lyrics / shuffle depending on the player),
// switching between the big cover and the lyrics page, matching the classic HyperMusicCover
// CardPageButton glyphs (three lyric lines on the cover page, a disc on the lyric page).
//
// This takes the already-bound ImageButton over at the View layer: the system keeps owning the
// slot, its layout and its tint, while a pre-draw healer re-asserts our glyph and click listener
// after every system rebind. The healer is tied to the View's attach lifecycle so a card rebuild
// or a swapped ViewTreeObserver cannot stop it. The button is shown only on the locked keyguard
// while cover mode is on; the control-centre shade is not used to hide it (its view-tree check
// could misfire and make the slot blank), and the click itself is guarded by
// Main.toggleCoverLyricsPage().

package com.os4.musiccover

import android.app.KeyguardManager
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.ImageButton

object MediaPageButton {
    private const val UTILS =
        "com.android.systemui.statusbar.notification.mediacontrol.MiuiMediaActionButtonUtils"
    private const val TAG_FOLLOW = 0x4D504742

    /** Master switch. Cover mode itself is the per-feature gate. */
    @JvmField @Volatile var sEnabled = true

    private val healers = java.util.WeakHashMap<ImageButton, Healer>()
    private var warned = false

    @JvmStatic
    fun install(loader: ClassLoader) {
        runCatching {
            val utils = Xp.findClass(UTILS, loader)
            Xp.hookAll(utils, "setSemanticButton") { chain ->
                val button = chain.args.getOrNull(0) as? ImageButton
                // Let the system bind the original action first (slot, tint, enabled state),
                // then take the View over. We never replace the MediaAction, so a missing
                // constructor or a different action signature cannot break the hook.
                if (!sEnabled || TabletHiButton.sEnabled || button == null ||
                    !isRightSlot(button) || !Main.coverModeOn()
                ) {
                    return@hookAll chain.proceed()
                }
                val result = chain.proceed()
                attach(button)
                result
            }
            Xp.log("Media page button installed (view takeover)")
        }.onFailure { Xp.w("Media page button unavailable: $it") }
    }

    private fun attach(button: ImageButton) {
        runCatching {
            val healer = healers.getOrPut(button) {
                Healer(
                    button,
                    PageGlyphDrawable(button.resources.displayMetrics.density),
                    View.OnClickListener { toggle(button) },
                )
            }
            healer.start()
            button.post { runCatching { healer.applyNow() } }
        }.onFailure { warnOnce(it) }
    }

    private fun toggle(button: ImageButton) {
        runCatching { Main.toggleCoverLyricsPage() }
        val repaint = Runnable { runCatching { button.invalidate() } }
        button.post(repaint)
        button.postDelayed(repaint, 350)
        button.postDelayed(repaint, 900)
    }

    private fun isRightSlot(button: ImageButton): Boolean {
        val id = button.resources.getIdentifier("action4", "id", button.context.packageName)
        return id != 0 && button.id == id
    }

    private fun isKeyguardCover(button: ImageButton): Boolean {
        val km = button.context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
        return km?.isKeyguardLocked == true && Main.coverModeOn()
    }

    private fun isLyricsPage(): Boolean = runCatching {
        LockLyrics.lyricsShowing() ||
            (LockLyrics.wantsAttached() && LockLyrics.hasLyrics())
    }.getOrDefault(false)

    private fun label(button: ImageButton): String {
        val lang = runCatching {
            button.resources.configuration.locales[0].language
        }.getOrNull() ?: "zh"
        return SystemUiLanguage.forLanguage(
            lang,
            "切换封面与歌词", "Switch cover and lyrics", "Chuyển bìa và lời bài hát",
        )
    }

    private fun warnOnce(t: Throwable) {
        if (!warned) {
            warned = true
            Xp.w("Media page button attach failed: $t")
        }
    }

    /**
     * Owns one action4 button's glyph, click and visibility, and keeps re-asserting them before
     * every draw. Survives card rebinds and ViewTreeObserver replacement via the attach lifecycle.
     */
    private class Healer(
        private val button: ImageButton,
        private val glyph: PageGlyphDrawable,
        private val click: View.OnClickListener,
    ) : ViewTreeObserver.OnPreDrawListener, View.OnAttachStateChangeListener {

        private var vto: ViewTreeObserver? = null
        private var siblingTint: ColorStateList? = null
        private var tintResolved = false

        fun start() {
            if (button.getTag(TAG_FOLLOW) == null) {
                button.setTag(TAG_FOLLOW, true)
                button.addOnAttachStateChangeListener(this)
                button.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
                    runCatching { (v as? ImageButton)?.let { applyNow() } }
                }
            }
            if (button.isAttachedToWindow) register()
            applyNow()
        }

        private fun register() {
            val o = button.viewTreeObserver
            if (o.isAlive && vto !== o) {
                vto?.takeIf { it.isAlive }?.removeOnPreDrawListener(this)
                vto = o
                o.addOnPreDrawListener(this)
            }
        }

        private fun unregister() {
            vto?.takeIf { it.isAlive }?.removeOnPreDrawListener(this)
            vto = null
        }

        override fun onViewAttachedToWindow(v: View) {
            register()
            applyNow()
        }

        override fun onViewDetachedFromWindow(v: View) = unregister()

        override fun onPreDraw(): Boolean {
            if (!button.isAttachedToWindow) {
                unregister()
                return true
            }
            runCatching { heal() }
            return true
        }

        fun applyNow() {
            val visible = isKeyguardCover(button)
            button.visibility = if (visible) View.VISIBLE else View.INVISIBLE
            if (button.drawable !== glyph) button.setImageDrawable(glyph)
            button.isClickable = true
            button.setOnClickListener(click)
            button.contentDescription = label(button)
            ensureTint()
            glyph.lastState = isLyricsPage()
            button.invalidate()
        }

        private fun heal() {
            val visible = isKeyguardCover(button)
            val wantVis = if (visible) View.VISIBLE else View.INVISIBLE
            if (button.visibility != wantVis) button.visibility = wantVis
            if (button.drawable !== glyph) button.setImageDrawable(glyph)
            // Re-asserted before every draw so a system rebind cannot restore the original
            // like/heart action. setOnClickListener is a cheap field assignment.
            button.setOnClickListener(click)
            ensureTint()
            val lyrics = isLyricsPage()
            if (lyrics != glyph.lastState) {
                glyph.lastState = lyrics
                button.invalidate()
            }
        }

        /**
         * The system normally tints action4 with the media-card foreground colour. If it binds a
         * transparent tint (an icon-less custom action), the white glyph would vanish; borrow the
         * tint of a visible sibling transport button, and only fall back to white if none exists.
         */
        private fun ensureTint() {
            val current = button.imageTintList
            if (current != null && current.defaultColor != Color.TRANSPARENT) return
            if (!tintResolved) {
                tintResolved = true
                siblingTint = findSiblingTint()
            }
            val sibling = siblingTint
            when {
                sibling != null -> button.imageTintList = sibling
                current == null -> button.imageTintList = ColorStateList.valueOf(Color.WHITE)
            }
        }

        private fun findSiblingTint(): ColorStateList? {
            val parent = button.parent as? ViewGroup ?: return null
            for (i in 0 until parent.childCount) {
                val child = parent.getChildAt(i)
                if (child is ImageButton && child !== button && child.drawable != null) {
                    val tint = child.imageTintList
                    if (tint != null && tint.defaultColor != Color.TRANSPARENT) return tint
                }
            }
            return null
        }
    }

    /**
     * Line art on a 32-unit grid with round caps, matching the classic CardPageButton: three
     * lyric lines on the cover page (tap to open lyrics), a disc on the lyric page (tap to return
     * to the cover). The current page is pushed from the pre-draw healer via [lastState]. The
     * stroke is white as an un-tinted base; the system imageTintList (the media-card foreground
     * colour) is applied on top, so the glyph follows the card's light/dark adaptation.
     */
    private class PageGlyphDrawable(private val density: Float) : Drawable() {
        @Volatile var lastState: Boolean = false

        private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            color = Color.WHITE
        }

        override fun draw(canvas: Canvas) {
            val b = bounds
            if (b.width() <= 0 || b.height() <= 0) return
            val u = b.width() / 32f
            val x0 = b.left.toFloat()
            val y0 = b.top.toFloat()
            stroke.strokeWidth = 2.6f * u
            if (lastState) {
                val cx = x0 + 16f * u
                val cy = y0 + 16f * u
                canvas.drawCircle(cx, cy, 11.5f * u, stroke)
                canvas.drawCircle(cx, cy, 2.8f * u, stroke)
            } else {
                val l = x0 + 5f * u
                val w = 22f * u
                val widths = floatArrayOf(1f, 0.62f, 0.84f)
                for (i in 0..2) {
                    val y = y0 + (8f + 8f * i) * u
                    canvas.drawLine(l, y, l + w * widths[i], y, stroke)
                }
            }
        }

        override fun getIntrinsicWidth() = Math.round(SIZE_DP * density)
        override fun getIntrinsicHeight() = Math.round(SIZE_DP * density)
        override fun setAlpha(alpha: Int) {
            stroke.alpha = alpha
            invalidateSelf()
        }
        override fun setColorFilter(colorFilter: ColorFilter?) {
            stroke.colorFilter = colorFilter
            invalidateSelf()
        }
        @Deprecated("Deprecated in Java")
        override fun getOpacity() = PixelFormat.TRANSLUCENT

        override fun getConstantState() = object : ConstantState() {
            override fun newDrawable() = PageGlyphDrawable(density)
            override fun getChangingConfigurations() = 0
        }

        companion object {
            private const val SIZE_DP = 24f
        }
    }
}
