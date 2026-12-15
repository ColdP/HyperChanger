// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 btm_m
package btm.m.os4.systemuihook.newnotificationcenter

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.ImageView
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToLong

/** Owns the opt-in staged wallpaper transition and its glass underlay on the UI thread. */
class ShadeWallpaperReveal(
    private val wallpaper: ImageView,
    private val glass: ShadeGlassView,
) {
    private val state = ShadeRevealState()
    private var animator: ValueAnimator? = null
    private var animatorTarget = 0f
    private var landscape = false
    private var previousProgress = 0f
    private var exiting = false
    private var stagedMode = false
    private var lastBlur = -1
    private var root: ViewGroup? = null

    init {
        glass.setOnBackdropReady(Runnable {
            if (!stagedMode) return@Runnable
            apply()
            animateToTarget()
        })
    }

    fun setRefractionEnabled(enabled: Boolean) {
        glass.setRefractionEnabled(enabled)
    }

    fun update(
        enabled: Boolean,
        showWallpaper: Boolean,
        progress: Float,
        switching: Boolean,
        switchFraction: Float,
        landscape: Boolean,
        root: ViewGroup?,
        sheetOffset: Float,
        radius: Float,
    ) {
        this.landscape = landscape
        this.root = root
        stagedMode = enabled
        when {
            progress <= 0f || !enabled -> {
                exiting = false
                previousProgress = progress
            }
            progress < previousProgress - 0.008f -> {
                exiting = true
                previousProgress = progress
            }
            progress > previousProgress + 0.008f -> {
                exiting = false
                previousProgress = progress
            }
        }
        val full = showWallpaper && progress >= 1f && switchFraction >= 1f && !switching
        val start = state.update(enabled, progress, full, showWallpaper && switching)
        if (!enabled || !start || animatorTarget != state.targetAlpha) cancel()
        if (!enabled) {
            if (wallpaper.visibility != View.VISIBLE) wallpaper.visibility = View.VISIBLE
            if (wallpaper.alpha != 1f) wallpaper.alpha = 1f
            lastBlur = -1
            ShadePresentation.setWallpaperReveal(1f, 0)
            glass.reset()
            return
        }
        glass.update(root, sheetOffset, radius, progress > 0f)
        glass.setExiting(exiting)
        apply()
        if (start) animateToTarget()
    }

    private fun animateToTarget() {
        if (!stagedMode || animator != null || state.alpha == state.targetAlpha) return
        if (state.targetAlpha < state.alpha && !glass.hasBackdrop()) return
        animatorTarget = state.targetAlpha
        val durationScale = ShadePresentation.settleDurationScale()
        val next = ValueAnimator.ofFloat(state.alpha, animatorTarget).apply {
            duration = max(1L, (420f * durationScale * abs(animatorTarget - state.alpha)).roundToLong())
            interpolator = DecelerateInterpolator(1.5f)
            addUpdateListener { animation ->
                if (animator !== animation) return@addUpdateListener
                state.advance(animation.animatedValue as Float)
                apply()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (animator === animation) animator = null
                }
            })
        }
        animator = next
        next.start()
    }

    private fun apply() {
        val alpha = state.alpha
        ShadeBackdropBlur.setWallpaperReveal(root, alpha)
        val showWallpaper = alpha > 0.001f
        if (!showWallpaper) {
            if (wallpaper.alpha != 0f) wallpaper.alpha = 0f
            if (wallpaper.visibility != View.INVISIBLE) wallpaper.visibility = View.INVISIBLE
            if (lastBlur != 0) {
                wallpaper.setRenderEffect(null)
                lastBlur = 0
            }
            ShadePresentation.setWallpaperReveal(0f, 0)
            if (glass.alpha != 1f) glass.alpha = 1f
            return
        }
        if (wallpaper.visibility != View.VISIBLE) wallpaper.visibility = View.VISIBLE
        if (wallpaper.alpha != alpha) wallpaper.alpha = alpha
        val blur = if (ShadePresentation.isLowPowerMode()) {
            0
        } else {
            val density = wallpaper.resources.displayMetrics.density
            val blurScale = ShadePresentation.blurIntensityScale()
            val baseRadius = if (landscape) (22f + 14f * (1f - alpha)) else (28f * (1f - alpha))
            ShadeBlurCache.quantize(baseRadius * density * blurScale)
        }
        if (lastBlur != blur) {
            wallpaper.setRenderEffect(ShadeBlurCache.blur(blur))
            lastBlur = blur
        }
        ShadePresentation.setWallpaperReveal(alpha, if (landscape) 0 else blur)
        val glassAlpha = 1f - alpha
        if (glass.alpha != glassAlpha) glass.alpha = glassAlpha
    }

    private fun cancel() {
        val previous = animator
        animator = null
        previous?.cancel()
    }

    fun reset() {
        stagedMode = false
        cancel()
        ShadeBackdropBlur.setWallpaperReveal(root, 0f)
        state.reset()
        previousProgress = 0f
        exiting = false
        if (wallpaper.visibility != View.VISIBLE) wallpaper.visibility = View.VISIBLE
        wallpaper.alpha = 1f
        lastBlur = -1
        glass.reset()
        root = null
        ShadePresentation.setWallpaperReveal(1f, 0)
    }
}
