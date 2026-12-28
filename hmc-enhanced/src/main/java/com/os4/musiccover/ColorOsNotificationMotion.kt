// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 Lewewe (HyperMusicCover-Enhanced, https://github.com/Lewewe/HyperMusicCover-Enhanced)
// Developed with the assistance of OpenAI Codex.
package com.os4.musiccover

/** The summary capsule crosses complete faces; a group's individual messages are not anchors. */
internal object ColorOsNotificationMotion {
    const val OPEN_RESPONSE = 0.54f
    // ColorOS 17 CapsuleToStack translationY: bounce 0.25 (damping = 1 - bounce).
    const val OPEN_DAMPING = 0.75f

    fun openingResponse(notificationCount: Int) = if (notificationCount in 1..3) 0.45f else OPEN_RESPONSE

    // Keep a flick's bounce near the spring's own: release speed capped by the distance left.
    fun openingVelocity(progress: Float, velocity: Float, response: Float = OPEN_RESPONSE): Float = velocity.coerceIn(0f,
        minOf(4f, (1f - progress).coerceIn(0f, 1f) * (2f * Math.PI.toFloat() / response)))

    fun materialOut(progress: Float) = 1f - ease(0.08f, 0.425f, progress)
    fun nativeIn(progress: Float) = ease(0f, 0.08f, progress)
    fun contentOut(progress: Float) = 1f - ease(0f, 0.25f, progress)
    fun rearAlpha(progress: Float) = ease(0f, 0.3f, progress)
    fun rearWidthLimit(anchor: Float, foldedScale: Float, separation: Float) =
        anchor * (foldedScale + (1f - foldedScale) * separation.coerceIn(0f, 1f))
    /**
     * ColorOS 17 blurs a card's content, never its glass, by 70px at 560dpi in the capsule and
     * takes it off evenly with the card's own travel.
     */
    const val CONTENT_BLUR_DP = 20f
    fun blurRemaining(progress: Float) = 1f - progress.coerceIn(0f, 1f)
    fun foldContentAlpha(progress: Float) = ease(0f, 1f, progress)

    /** Use the unstacked row's destination, not its current folded visibility. */
    fun entersViewport(top: Float, height: Float, remainingScroll: Float,
                       viewportHeight: Float): Boolean =
        top - remainingScroll < viewportHeight && top + height - remainingScroll > 0f

    /** A NUMBER hide retained by showSpreadRow is not a fresh hide of the opened list. */
    fun restoreHidden(requestedHidden: Boolean, prepared: Boolean,
                      visibleAtHandback: Boolean, inViewport: Boolean): Boolean =
        requestedHidden && !(prepared && visibleAtHandback && inViewport)

    fun retainedVisibility(pastEnd: Boolean, prepared: Boolean, opening: Boolean, mix: Float): Float = when {
        !pastEnd -> 1f
        opening -> if (prepared) 1f else 0f
        else -> 1f - mix.coerceIn(0f, 1f)
    }

    private fun ease(from: Float, to: Float, value: Float): Float {
        val t = ((value - from) / (to - from)).coerceIn(0f, 1f)
        return t * t * t * (10f + t * (-15f + 6f * t))
    }
}
