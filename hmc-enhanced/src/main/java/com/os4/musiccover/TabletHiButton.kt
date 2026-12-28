// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 Lewewe (HyperMusicCover-Enhanced, https://github.com/Lewewe/HyperMusicCover-Enhanced)
package com.os4.musiccover

import android.app.KeyguardManager
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.view.Surface
import android.widget.ImageButton

/**
 * On a tablet the media card's right-hand button (action4, the player's second custom action)
 * becomes HyperImmersive's: whatever the player puts there is dropped, and in landscape a tap
 * opens StandBy, which a tablet never opens by itself. Upright or unlocked the button is hidden.
 *
 * HyperOS binds every card button through MiuiMediaActionButtonUtils.setSemanticButton(button,
 * action); handing it our own MediaAction keeps its icon handling, enabled state and
 * accessibility, on the lock screen, in the shade and in the island alike.
 */
object TabletHiButton {
    private const val UTILS = "com.android.systemui.statusbar.notification.mediacontrol.MiuiMediaActionButtonUtils"
    private const val ACTION = "com.android.systemui.media.controls.shared.model.MediaAction"
    private const val HI = "com.yzc26623.HyperImmersive"
    private const val STANDBY = "com.os4.immersive.StandbyActivity"
    /** As StandbyActivity.EXTRA_SIDE: 1 with the device's left edge down, -1 with its right. */
    private const val EXTRA_SIDE = "side"

    @JvmField @Volatile var sEnabled = false
    /** Marks a button whose layouts are already followed; any id unique to this module. */
    private val TAG_FOLLOW = 0x484d4345

    @JvmStatic fun install(loader: ClassLoader) {
        if (!Main.sysProp("ro.build.characteristics").contains("tablet")) return
        runCatching {
            val utils = Xp.findClass(UTILS, loader)
            val action = Xp.findClass(ACTION, loader)
            val make = action.getConstructor(Drawable::class.java, Runnable::class.java,
                CharSequence::class.java, Drawable::class.java, Integer::class.java)
            Xp.hookAll(utils, "setSemanticButton") { chain ->
                val button = chain.args.getOrNull(0) as? ImageButton
                if (!sEnabled || button == null || !isRightSlot(button)) return@hookAll chain.proceed()
                val args = chain.args.toTypedArray()
                args[1] = if (installed(button)) make.newInstance(HiButtonDrawable(button.resources.displayMetrics.density),
                    Runnable { open(button) }, label(button), null, null) else null
                follow(button)
                chain.proceed(args)
            }
            Xp.log("Tablet HI button installed")
        }.onFailure { Xp.w("Tablet HI button unavailable: $it") }
    }

    private fun isRightSlot(button: ImageButton): Boolean {
        val id = button.resources.getIdentifier("action4", "id", button.context.packageName)
        return id != 0 && button.id == id
    }

    private fun installed(button: ImageButton): Boolean =
        runCatching { button.context.packageManager.getPackageInfo(HI, 0) }.isSuccess

    /**
     * Shown on the lock screen in landscape only. HyperOS does not bind the card again when the
     * screen turns or unlocks, but it lays it out again, so the button follows every layout; with
     * the toggle off it is left shown.
     */
    private fun follow(button: ImageButton) {
        if (button.getTag(TAG_FOLLOW) != null) return show(button)
        button.setTag(TAG_FOLLOW, true)
        button.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ -> show(v as ImageButton) }
        show(button)
    }

    private fun show(button: ImageButton) {
        val here = button.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE &&
            button.context.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true
        val visibility = if (!sEnabled || here) android.view.View.VISIBLE else android.view.View.INVISIBLE
        if (button.visibility != visibility) button.post { button.visibility = visibility }
    }

    private fun label(button: ImageButton): String =
        SystemUiLanguage.forLanguage(button.resources.configuration.locales[0].language,
            "打开 HyperImmersive", "Open HyperImmersive", "Mở HyperImmersive")

    private fun open(button: ImageButton) = runCatching {
        // Which long edge is down, from the display's turn: the page StandBy draws follows it.
        val side = if (button.display?.rotation == Surface.ROTATION_270) -1 else 1
        button.context.startActivity(Intent().setClassName(HI, STANDBY)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
            .putExtra(EXTRA_SIDE, side))
    }.onFailure { Xp.w("Tablet HI button open failed: $it") }

    /**
     * The button's icon, drawn for this project on a 24-unit grid: a landscape screen holding
     * HyperImmersive's own mark - the cover, its wave and a progress line - 2 units in from the
     * frame on every side.
     */
    private class HiButtonDrawable(private val density: Float) : Drawable() {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt() }
        private val glyph = Path().apply {
            fillType = Path.FillType.EVEN_ODD
            addRoundRect(1.75f, 5.25f, 22.25f, 18.75f, 3f, 3f, Path.Direction.CW)
            addRoundRect(3.15f, 6.65f, 20.85f, 17.35f, 1.6f, 1.6f, Path.Direction.CW)
            addRoundRect(5.15f, 8.65f, 11.85f, 15.35f, 1.4f, 1.4f, Path.Direction.CW)
            for ((k, h) in floatArrayOf(1.8f, 3.2f, 4.4f, 3.2f, 1.8f).withIndex()) {
                val cx = 13.75f + k * 1.175f
                addRoundRect(cx - 0.4f, 10.85f - h / 2f, cx + 0.4f, 10.85f + h / 2f, 0.4f, 0.4f, Path.Direction.CW)
            }
            addRoundRect(13.35f, 14.25f, 18.85f, 15.35f, 0.55f, 0.55f, Path.Direction.CW)
        }

        override fun draw(canvas: Canvas) {
            val b = bounds
            val side = minOf(b.width(), b.height()).toFloat()
            canvas.save()
            canvas.translate(b.exactCenterX() - side / 2f, b.exactCenterY() - side / 2f)
            canvas.scale(side / 24f, side / 24f)
            canvas.drawPath(glyph, paint)
            canvas.restore()
        }

        override fun getIntrinsicWidth() = Math.round(SIZE_DP * density)
        override fun getIntrinsicHeight() = Math.round(SIZE_DP * density)
        override fun setAlpha(alpha: Int) { paint.alpha = alpha; invalidateSelf() }
        override fun setColorFilter(filter: ColorFilter?) { paint.colorFilter = filter; invalidateSelf() }
        @Deprecated("Deprecated in Java")
        override fun getOpacity() = PixelFormat.TRANSLUCENT
        // The island card copies each icon through its constant state.
        override fun getConstantState() = object : ConstantState() {
            override fun newDrawable() = HiButtonDrawable(density)
            override fun getChangingConfigurations() = 0
        }

        companion object {
            /** Larger than the transport icons, as the maintainer chose on the tablet's card. */
            const val SIZE_DP = 34f
        }
    }
}
