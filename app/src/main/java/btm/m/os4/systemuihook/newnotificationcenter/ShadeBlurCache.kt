// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 btm_m
package btm.m.os4.systemuihook.newnotificationcenter

import android.graphics.RenderEffect
import android.graphics.Shader
import kotlin.math.roundToInt

/** UI-thread cache for the shade's focus blur steps, shared across visual layers. */
object ShadeBlurCache {
    private val effects = arrayOfNulls<RenderEffect>(257)

    /**
     * Progressive step quantization: 2px precision near crisp focus, coarser buckets at heavy
     * blur radii where sub-step changes are imperceptible, cutting full-screen RenderNode rebuilds.
     */
    @JvmStatic
    fun quantize(radius: Float): Int {
        if (!radius.isFinite() || radius <= 0.5f) return 0
        val r = radius.roundToInt()
        return when {
            r <= 16 -> ((r + 1) / 2) * 2
            r <= 40 -> ((r + 2) / 4) * 4
            else -> ((r + 4) / 8) * 8
        }
    }

    @JvmStatic
    fun blur(radius: Float): RenderEffect? {
        val quantized = quantize(radius)
        if (quantized <= 0) return null
        val step = quantized / 2
        if (step >= effects.size) {
            return RenderEffect.createBlurEffect(quantized.toFloat(), quantized.toFloat(), Shader.TileMode.CLAMP)
        }
        var effect = effects[step]
        if (effect == null) {
            val f = step * 2f
            effect = RenderEffect.createBlurEffect(f, f, Shader.TileMode.CLAMP)
            effects[step] = effect
        }
        return effect
    }

    @JvmStatic
    fun blur(quantizedRadius: Int): RenderEffect? = blur(quantizedRadius.toFloat())

    @JvmStatic
    fun clear() {
        effects.fill(null)
    }
}
