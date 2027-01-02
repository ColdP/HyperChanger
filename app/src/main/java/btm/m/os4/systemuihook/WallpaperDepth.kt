// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.os4.systemuihook

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import kotlin.math.roundToInt

/** All dimensions here are bitmap pixels, independent of the display density. */
internal object WallpaperDepth {
    private inline fun <T> software(bitmap: Bitmap, draw: (Bitmap) -> T): T {
        if (bitmap.config != Bitmap.Config.HARDWARE) return draw(bitmap)
        val copy = requireNotNull(bitmap.copy(Bitmap.Config.ARGB_8888, false))
        return try { draw(copy) } finally { copy.recycle() }
    }

    private fun blank(width: Int, height: Int) =
        Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply {
            density = Bitmap.DENSITY_NONE
        }

    fun align(subject: Bitmap, image: Bitmap, top: Int): Bitmap {
        if (subject.width == image.width && subject.height == image.height &&
            subject.config != Bitmap.Config.HARDWARE) return subject
        val target = blank(image.width, image.height)
        software(subject) {
            Canvas(target).drawBitmap(it, null, Rect(0, top, image.width, image.height), Paint(Paint.FILTER_BITMAP_FLAG))
        }
        return target
    }

    /**
     * Crop the subject-inpainted background bitmap to the exact same crop rectangle and target
     * dimensions that TemplateApiImpl produces for the lockscreen wallpaper, so MiWallpaper's
     * live shader background aligns pixel-for-pixel behind SystemUI's native deducted_image_view.
     */
    fun cropBackground(
        background: Bitmap,
        imageWidth: Int,
        imageHeight: Int,
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        targetWidth: Int,
        targetHeight: Int,
    ): Bitmap {
        val outW = targetWidth.coerceAtLeast(1)
        val outH = targetHeight.coerceAtLeast(1)
        val sx = background.width.toFloat() / imageWidth.coerceAtLeast(1)
        val sy = background.height.toFloat() / imageHeight.coerceAtLeast(1)
        val srcLeft = (left * sx).roundToInt().coerceIn(0, (background.width - 1).coerceAtLeast(0))
        val srcTop = (top * sy).roundToInt().coerceIn(0, (background.height - 1).coerceAtLeast(0))
        val srcRight = (right * sx).roundToInt().coerceIn(srcLeft + 1, background.width.coerceAtLeast(srcLeft + 1))
        val srcBottom = (bottom * sy).roundToInt().coerceIn(srcTop + 1, background.height.coerceAtLeast(srcTop + 1))
        val target = blank(outW, outH)
        software(background) { src ->
            Canvas(target).drawBitmap(
                src,
                Rect(srcLeft, srcTop, srcRight, srcBottom),
                RectF(0f, 0f, outW.toFloat(), outH.toFloat()),
                Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG),
            )
        }
        return target
    }

    fun background(image: Bitmap, subject: Bitmap): Bitmap? {
        val scale = minOf(1f, 512f / maxOf(image.width, image.height))
        val width = (image.width * scale).roundToInt().coerceAtLeast(1)
        val height = (image.height * scale).roundToInt().coerceAtLeast(1)
        val tile = blank(width, height)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        val bounds = Rect(0, 0, width, height)
        fun sample(source: Bitmap): IntArray {
            tile.eraseColor(0)
            Canvas(tile).drawBitmap(source, null, bounds, paint)
            return IntArray(width * height).also { tile.getPixels(it, 0, width, 0, 0, width, height) }
        }
        try {
            val mask = software(subject, ::sample)
            if (mask.none { it ushr 24 >= 12 }) return null
            return software(image) { source ->
                val colors = sample(source)
                if (!WallpaperMask.fill(colors, mask, width, height)) return@software null
                tile.setPixels(colors, 0, width, 0, 0, width, height)
                // The renderer samples normalized UVs. Keep the gesture manager on
                // the original bitmap even when the auxiliary texture is smaller.
                val ratio = minOf(1f, 4096f / maxOf(image.width, image.height),
                    kotlin.math.sqrt(8_000_000f / image.width / image.height))
                val output = blank((image.width * ratio).roundToInt().coerceAtLeast(1),
                    (image.height * ratio).roundToInt().coerceAtLeast(1))
                val area = Rect(0, 0, output.width, output.height)
                Canvas(output).apply {
                    drawBitmap(source, null, area, paint)
                    drawBitmap(tile, null, area, paint)
                }
                output
            }
        } finally {
            tile.recycle()
        }
    }
}
