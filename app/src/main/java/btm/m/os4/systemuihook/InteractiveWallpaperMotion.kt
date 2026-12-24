// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 btm_m
package btm.m.os4.systemuihook

import kotlin.math.abs
import kotlin.math.exp

internal enum class PosterState(val lock: Float, val home: Float) {
    SLEEP(0f, 0f), LOCKED(1f, 0f), HOME(0f, 1f)
}

/** The two independent weights let a wake or relock interrupt any in-flight transition. */
internal class PosterMotion(initial: PosterState = PosterState.SLEEP) {
    var target = initial
        private set
    var lock = initial.lock
        private set
    var home = initial.home
        private set
    var zoom = initial.home
        private set
    private var fromLock = lock
    private var fromHome = home
    private var fromZoom = zoom
    private var start = 0L
    private var animating = false
    private var dragging = false

    fun seek(progress: Float) {
        if (!progress.isFinite()) return
        dragging = true
        animating = false
        home = progress.coerceIn(0f, 1f)
        zoom = home
        lock = 1f - home
    }

    fun moveTo(state: PosterState, now: Long) {
        if (target == state && !dragging) return
        sample(now)
        fromLock = lock
        fromHome = home
        fromZoom = zoom
        target = state
        start = now
        dragging = false
        animating = true
    }

    fun sample(now: Long): Boolean {
        if (!animating) return false
        val elapsed = (now - start).coerceAtLeast(0)
        val progress = spring(elapsed)
        lock = fromLock + (target.lock - fromLock) * progress
        home = fromHome + (target.home - fromHome) * progress
        // Background CALayer1 runs at half speed.
        zoom = fromZoom + (target.home - fromZoom) * spring(elapsed / 2)
        animating = elapsed < if (fromZoom == target.home) 800L else 1600L
        return animating
    }

    // CAML spring m=2, c=50, k=300, v0=0. Characteristic roots are -10 and -15.
    private fun spring(ms: Long): Float {
        if (ms >= 800) return 1f
        return (1.0 - 3.0 * exp(-ms * .010) + 2.0 * exp(-ms * .015)).toFloat()
    }
}

internal fun posterPulse(now: Long): Float =
    1f + .05f * (1f - abs((now % 500L) - 125L) / 125f).coerceAtLeast(0f)

internal const val POSTER_QUERY = "btm.m.os4.systemuihook.wallpaper.query"
internal const val POSTER_STATUS = "btm.m.os4.systemuihook.wallpaper.status"
