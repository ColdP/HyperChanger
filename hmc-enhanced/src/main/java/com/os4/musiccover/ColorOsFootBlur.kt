// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 Lewewe (HyperMusicCover-Enhanced, https://github.com/Lewewe/HyperMusicCover-Enhanced)
// Behaviour modelled on ColorOS 17; no ColorOS implementation is included.
// Developed with the assistance of Anthropic Claude.
package com.os4.musiccover

import android.animation.TimeInterpolator
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.widget.FrameLayout
import kotlin.math.exp

/**
 * The wallpaper blurred toward the screen's foot, under ColorOS's capsule: nothing at its top,
 * whole at the bottom edge. This frame blurs what is behind the window; the child's alpha is the
 * mask it is cut by.
 */
internal class ColorOsFootBlur(context: Context) : FrameLayout(context) {
    val footHeight = (HEIGHT_DP * resources.displayMetrics.density).toInt()
    private val mask = View(context)
    private var shown = false

    init {
        id = View.generateViewId()
        isClickable = false
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        visibility = GONE
        alpha = 0f
        mask.background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(Color.TRANSPARENT, Color.BLACK))
        addView(mask, LayoutParams(-1, -1))
        runCatching {
            val int = Int::class.javaPrimitiveType
            fun View.set(name: String, value: Int) =
                View::class.java.getMethod(name, int).invoke(this, value)
            Class.forName("miuix.core.util.MiuiBlurUtils", false, context.classLoader)
                .getMethod("setMiBlurWinType", View::class.java).invoke(null, this)
            set("setMiBackgroundBlurMode", 1)
            set("setMiBackgroundBlurRadius", RADIUS)
            mask.set("setMiViewBlurMode", MASK_MODE)
            View::class.java.getMethod("setPassWindowBlurEnabled", Boolean::class.javaPrimitiveType)
                .invoke(this, true)
        }.onFailure {
            // Without the blur the mask would be a black band.
            mask.background = null
            Xp.w("MCMini: foot blur unavailable: $it")
        }
    }

    fun place(hostHeight: Int) {
        val y = (hostHeight - footHeight).toFloat()
        if (translationY != y) translationY = y
    }

    fun show(on: Boolean, animate: Boolean) {
        if (on == shown && (animate || visibility == GONE)) return
        shown = on
        animate().cancel()
        if (!animate) {
            alpha = if (on) 1f else 0f
            visibility = if (on) VISIBLE else GONE
            return
        }
        if (on) visibility = VISIBLE
        animate().alpha(if (on) 1f else 0f).setDuration(SETTLE_MS).setInterpolator(SPRING)
            .withEndAction { if (!shown) visibility = GONE }.start()
    }

    /** The shortcut row's own fade, over the showing and hiding. */
    fun follow(rowFade: Float) {
        if (kotlin.math.abs(transitionAlpha - rowFade) > 0.002f) transitionAlpha = rowFade
    }

    private companion object {
        // ColorOS 17's keyguard gradient mask: 180dp, blur radius 100, a spring of response 0.3 s
        // with no bounce.
        const val HEIGHT_DP = 180f
        const val RADIUS = 100
        const val RESPONSE = 0.3f
        const val SETTLE_MS = 400L
        /** HyperOS's view blur mode that cuts the blur by the view's alpha, its colour not drawn. */
        const val MASK_MODE = 3
        val SPRING = TimeInterpolator { t ->
            val x = (2 * Math.PI / RESPONSE * SETTLE_MS / 1000 * t).toFloat()
            1f - (1f + x) * exp(-x)
        }
    }
}