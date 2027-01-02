// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.os4.systemuihook

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.Shader
import kotlin.math.min
import kotlin.math.roundToInt

/** The original image starts at [top] in the editor's temporary texture. */
internal class WallpaperExtension(val image: Bitmap, val top: Int) {
    companion object {
        fun render(source: Bitmap, screenWidth: Int, screenHeight: Int): WallpaperExtension {
            val w = source.width
            val h = source.height
            val frame = WallpaperFrame(w, h, screenWidth, screenHeight)
            val width = frame.width
            val height = frame.height
            val top = frame.top
            val photo = if (source.config == Bitmap.Config.HARDWARE) {
                requireNotNull(source.copy(Bitmap.Config.ARGB_8888, false))
            } else source
            try {
                val result = Bitmap.createBitmap(width, height + top, Bitmap.Config.ARGB_8888)
                result.density = Bitmap.DENSITY_NONE
                val canvas = Canvas(result)
                val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
                val fade = frame.fade
                val edge = Rect(0, 0, w, (fade / frame.scale).roundToInt().coerceIn(1, h))
                val sample = thumbnail(photo, edge, 48, 12)
                val tone = average(sample)
                val luminance = (Color.red(tone) * 299 + Color.green(tone) * 587 + Color.blue(tone) * 114) / 1000
                // Reduce contrast under the clock while retaining the edge hue.
                val bias = if (luminance >= 150) 51 else 0
                fun channel(c: Int) = (c * .8f).roundToInt() + bias
                val upper = Color.rgb(channel(Color.red(tone)), channel(Color.green(tone)), channel(Color.blue(tone)))
                paint.shader = LinearGradient(0f, 0f, 0f, top.toFloat(), upper, tone, Shader.TileMode.CLAMP)
                canvas.drawPaint(paint)
                paint.shader = null
                canvas.drawBitmap(photo, null, Rect(0, top, width, height + top), paint)

                // Several filtered resolutions approximate progressively larger blur
                // radii. Fade the coarsest strip across BOTH sides of the seam.
                fun blend(strip: Bitmap, start: Int, finish: Int, opaqueAt: Int) {
                    val bounds = Rect(0, start, width, finish)
                    val save = canvas.saveLayer(0f, start.toFloat(), width.toFloat(), finish.toFloat(), null)
                    canvas.drawBitmap(strip, null, bounds, paint)
                    val colors = if (start == opaqueAt) intArrayOf(Color.BLACK, Color.TRANSPARENT)
                        else intArrayOf(Color.TRANSPARENT, Color.BLACK, Color.BLACK, Color.TRANSPARENT)
                    val stops = if (start == opaqueAt) null else {
                        val middle = (opaqueAt - start).toFloat() / bounds.height()
                        floatArrayOf(0f, middle * .92f, middle + (1f - middle) * .1f, 1f)
                    }
                    paint.shader = LinearGradient(0f, start.toFloat(), 0f, finish.toFloat(), colors, stops, Shader.TileMode.CLAMP)
                    paint.xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
                    canvas.drawRect(bounds, paint)
                    paint.xfermode = null
                    paint.shader = null
                    canvas.restoreToCount(save)
                    strip.recycle()
                }
                blend(thumbnail(photo, edge, 128, 32), top, top + fade, top)
                blend(sample, top, top + fade, top)
                val band = maxOf(1, fade / 2)
                edge.bottom = maxOf(1, edge.bottom / 3)
                blend(thumbnail(photo, edge, 12, 2), top - min(top, fade * 2), top + band, top)
                return WallpaperExtension(result, top)
            } finally {
                if (photo !== source) photo.recycle()
            }
        }

        private fun thumbnail(photo: Bitmap, edge: Rect, w: Int, h: Int): Bitmap {
            val strip = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            Canvas(strip).drawBitmap(photo, edge, Rect(0, 0, w, h), Paint(Paint.FILTER_BITMAP_FLAG))
            return strip
        }

        private fun average(sample: Bitmap): Int {
            val pixels = IntArray(sample.width * sample.height)
            sample.getPixels(pixels, 0, sample.width, 0, 0, sample.width, sample.height)
            var r = 0
            var g = 0
            var b = 0
            for (pixel in pixels) {
                r += Color.red(pixel)
                g += Color.green(pixel)
                b += Color.blue(pixel)
            }
            return Color.rgb(r / pixels.size, g / pixels.size, b / pixels.size)
        }
    }
}
