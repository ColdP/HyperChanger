// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 Lewewe (HyperMusicCover-Enhanced, https://github.com/Lewewe/HyperMusicCover-Enhanced)
//
// Bundled into HyperChanger. Fixes the media card's right-hand action4 slot (the player's second
// custom action: a like / desktop-lyrics / shuffle depending on the player) to a fixed
// cover<->lyrics page switch, matching the classic HyperMusicCover CardPageButton glyphs
// (three lyric lines on the cover page, a disc on the lyric page).
//
// HyperOS binds every card button through MiuiMediaActionButtonUtils.setSemanticButton(button,
// action); handing it our own MediaAction keeps icon tinting, enabled state and accessibility
// system-owned, on the lock screen, in the shade and in the island alike. The slot is only taken
// over while the HMCE cover mode is on; the button is hidden outside the full-screen keyguard so
// the control-centre shade never shows a dead action.

package com.os4.musiccover

import android.app.KeyguardManager
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.view.View
import android.widget.ImageButton

object MediaPageButton {
    private const val UTILS =
        "com.android.systemui.statusbar.notification.mediacontrol.MiuiMediaActionButtonUtils"
    private const val ACTION = "com.android.systemui.media.controls.shared.model.MediaAction"
    /** Marks a button whose layouts are already followed; any id unique to this module. */
    private const val TAG_FOLLOW = 0x4D504742

    /** Master switch. Cover mode itself is the per-feature gate. */
    @JvmField @Volatile var sEnabled = true

    @JvmStatic
    fun install(loader: ClassLoader) {
        runCatching {
            val utils = Xp.findClass(UTILS, loader)
            val action = Xp.findClass(ACTION, loader)
            val make = action.getConstructor(
                Drawable::class.java, Runnable::class.java,
                CharSequence::class.java, Drawable::class.java, Integer::class.java,
            )
            Xp.hookAll(utils, "setSemanticButton") { chain ->
                val button = chain.args.getOrNull(0) as? ImageButton
                if (!sEnabled || button == null || !isRightSlot(button) || !Main.coverModeOn()) {
                    return@hookAll chain.proceed()
                }
                val glyph = PageGlyphDrawable(button.resources.displayMetrics.density)
                val args = chain.args.toTypedArray()
                args[1] = make.newInstance(
                    glyph,
                    Runnable { toggle(button) },
                    label(button), null, null,
                )
                follow(button)
                chain.proceed(args)
            }
            Xp.log("Media page button installed")
        }.onFailure { Xp.w("Media page button unavailable: $it") }
    }

    private fun toggle(button: ImageButton) {
        runCatching { Main.openLyricsFromButton() }
        // The cover<->lyrics morph relayouts the card. Repaint a few times so the glyph flips to
        // the disc once the lyric page settles, even if the system never rebinds the action.
        val repaint = Runnable { runCatching { button.invalidate() } }
        button.post(repaint)
        button.postDelayed(repaint, 350)
        button.postDelayed(repaint, 900)
    }

    private fun isRightSlot(button: ImageButton): Boolean {
        val id = button.resources.getIdentifier("action4", "id", button.context.packageName)
        return id != 0 && button.id == id
    }

    private fun follow(button: ImageButton) {
        if (button.getTag(TAG_FOLLOW) == null) {
            button.setTag(TAG_FOLLOW, true)
            button.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
                show(v as ImageButton)
                v.invalidate()
            }
        }
        show(button)
    }

    /** Visible only on the full-screen locked keyguard; hidden in the shade/control centre. */
    private fun show(button: ImageButton) {
        val km = button.context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
        val locked = km?.isKeyguardLocked == true
        val here = locked && !Main.controlCenterUp() && Main.coverModeOn()
        val visibility = if (here) View.VISIBLE else View.INVISIBLE
        if (button.visibility != visibility) button.post { button.visibility = visibility }
    }

    private fun label(button: ImageButton): String =
        SystemUiLanguage.forLanguage(
            button.resources.configuration.locales[0].language,
            "切换封面与歌词", "Switch cover and lyrics", "Chuyển bìa và lời bài hát",
        )

    /**
     * Line art on a 32-unit grid with round caps, matching the classic CardPageButton: three
     * lyric lines on the cover page (tap to open lyrics), a disc on the lyric page (tap to return
     * to the cover). The current page is read on every draw, so the glyph stays in sync without
     * any state listener.
     */
    private class PageGlyphDrawable(private val density: Float) : Drawable() {
        private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            color = Color.WHITE
        }

        override fun draw(canvas: Canvas) {
            val lyrics = runCatching {
                LockLyrics.playerPage() || LockLyrics.lyricsShowing()
            }.getOrDefault(false)
            val b = bounds
            val u = b.width() / 32f
            val x0 = b.left.toFloat()
            val y0 = b.top.toFloat()
            stroke.strokeWidth = 2.6f * u
            if (lyrics) {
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

        // The island card copies each icon through its constant state.
        override fun getConstantState() = object : ConstantState() {
            override fun newDrawable() = PageGlyphDrawable(density)
            override fun getChangingConfigurations() = 0
        }

        companion object {
            private const val SIZE_DP = 24f
        }
    }
}
