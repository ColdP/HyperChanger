// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 btm_m
package btm.m.os4.systemuihook.newnotificationcenter

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** Creates an owned preview texture without cropping or recycling the system's source. */
object ShadeWallpaperHelper {
    @JvmStatic
    fun copyPreview(source: Bitmap?, displayWidth: Int, displayHeight: Int): Bitmap? {
        if (source == null || source.isRecycled) return null
        val budget = max(1L, max(1, displayWidth).toLong() * max(1, displayHeight).toLong()).toDouble()
        val ratio = min(1.0, sqrt(budget / (source.width.toLong() * source.height.toLong())))
        val width = max(1, floor(source.width * ratio).toInt())
        val height = max(1, floor(source.height * ratio).toInt())
        val owned = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        return try {
            Canvas(owned).drawBitmap(
                source,
                null,
                RectF(0f, 0f, width.toFloat(), height.toFloat()),
                Paint(Paint.FILTER_BITMAP_FLAG),
            )
            owned
        } catch (error: Throwable) {
            owned.recycle()
            throw error
        }
    }
}
