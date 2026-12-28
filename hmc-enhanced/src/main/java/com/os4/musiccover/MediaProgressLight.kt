// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 Lewewe (HyperMusicCover-Enhanced, https://github.com/Lewewe/HyperMusicCover-Enhanced)
package com.os4.musiccover

import android.graphics.Bitmap
import android.util.Half
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.pow

/** A soft light field, not a blurred polygon. Shared alpha texture; Canvas handles tint and scaling. */
internal object MediaProgressLight {
    const val START_DP = 1.5f
    const val LENGTH_DP = 110f
    const val HALF_HEIGHT_DP = 40f

    // COUI reveals the cone over approximately the first fifth of playback.
    fun growth(progress: Float): Float = if (progress.isFinite()) (progress / 0.21f).coerceIn(0f, 1f) else 0f

    fun alpha(behind: Float, across: Float): Float {
        if (!behind.isFinite() || !across.isFinite() || behind <= 0f || behind >= LENGTH_DP) return 0f
        // COUI keeps the light behind the progress head; taper into it without a separate head spot.
        val distance = behind
        val radius = 1.5f + 0.22f * distance
        val transverse = exp(-1.25f * (abs(across) / radius).pow(2))
        val onset = (behind / 2f).coerceAtMost(1f)
        val front = onset * onset * (3f - 2f * onset)
        return (0.9f * transverse * front * (1f - distance / LENGTH_DP).coerceAtLeast(0f).pow(2.8f)).coerceIn(0f, 1f)
    }

    // Rasterize once, not on every frame/track. White texels retain a smooth alpha falloff when tinted.
    val mask: Bitmap by lazy {
        val width = 320
        val height = 160
        val pixels = ByteBuffer.allocateDirect(width * height * 8).order(ByteOrder.nativeOrder())
        repeat(width * height) { i ->
            val behind = LENGTH_DP * (1f - (i % width + 0.5f) / width)
            val across = HALF_HEIGHT_DP * (2f * (i / width + 0.5f) / height - 1f)
            @Suppress("HalfFloat") // lint misreads the half value inside repeat {} as Unit
            val coverage: Short = Half.toHalf(alpha(behind, across))
            // Premultiplied white: F16 retains low-intensity changes that an 8-bit mask turns into bands.
            repeat(4) { pixels.putShort(coverage) }
        }
        pixels.rewind()
        Bitmap.createBitmap(width, height, Bitmap.Config.RGBA_F16).apply { copyPixelsFromBuffer(pixels) }
    }
}
