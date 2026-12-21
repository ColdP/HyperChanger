// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 btm_m
package btm.m.os4.systemuihook.newnotificationcenter

import android.graphics.RenderEffect

/** Keep Kotlin callers on the same blur cache as the original notification glass. */
object ShadeBlurCache {
    @JvmStatic
    fun quantize(radius: Float): Int = IosShadeBlurEffects.quantize(radius)

    @JvmStatic
    fun blur(radius: Float): RenderEffect? = IosShadeBlurEffects.blur(radius)

    @JvmStatic
    fun blur(radius: Int): RenderEffect? = IosShadeBlurEffects.blur(radius.toFloat())

    @JvmStatic
    fun clear() = IosShadeBlurEffects.clear()
}
