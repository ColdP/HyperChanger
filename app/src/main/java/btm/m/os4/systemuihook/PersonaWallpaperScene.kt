// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 btm_m
package btm.m.os4.systemuihook

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.text.format.DateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max

internal const val POSTER_WIDTH = 1170f
internal const val POSTER_HEIGHT = 2532f

/** A native rendering of the Background and Floating documents in Persona3.tendies. */
internal class PersonaWallpaperScene(context: Context, bundle: PersonaBundle) {
    private val background = bundle.bitmap("background.png")
    private val paper = bundle.bitmap("paper.png")
    private val swipe = bundle.bitmap("swipe.png")
    private val crest = bundle.bitmap("crest.png")
    private val flash = bundle.bitmap("flash.png")
    private val clock = PreviewClock(context)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val destination = RectF()

    fun draw(canvas: Canvas, motion: PosterMotion, now: Long,
             w: Float = canvas.width.toFloat(), h: Float = canvas.height.toFloat()) {
        val scale = max(w / POSTER_WIDTH, h / POSTER_HEIGHT)
        canvas.drawColor(Color.WHITE)
        val save = canvas.save()
        canvas.translate((w - POSTER_WIDTH * scale) / 2f, (h - POSTER_HEIGHT * scale) / 2f)
        canvas.scale(scale, scale)
        val lock = motion.lock
        val home = motion.home
        val zoom = motion.zoom
        val bgWidth = (4413.5f + 4363.67f * zoom) * .26533f
        val bgHeight = (7846.22f + 8702.78f * zoom) * .26533f
        layer(canvas, background, 585.239f + 73.816f * zoom, 1040.2f + 1155.39f * zoom, bgWidth, bgHeight)
        if (lock > 0f) {
            layer(canvas, paper, 585.403f + home, -260.091f + home + 702f * lock,
                793.359f, 350.094f, 13f - 20.748f * lock)
            layer(canvas, swipe, -1008.43f + 1553.002f * lock, 4543.29f - 2340f * lock, 1521.145f, 822.583f)
        }
        if (home > 0f) {
            layer(canvas, crest, 1850f - 838f * home, 1266f, 1175f, 1174f, (now % 12000L) * .03f - 180f)
        }
        if (home < 1f) clock.draw(canvas, home, paint)
        if (lock > 0f) {
            val pulse = posterPulse(now)
            paint.blendMode = BlendMode.LIGHTEN
            layer(canvas, flash, 584f, -156.5f + 625f * lock, 900f * pulse, 351f * pulse,
                -5.69458f + .95515f * lock - .00542f * home)
            paint.blendMode = null
        }
        canvas.restoreToCount(save)
        val dim = (1f - lock - home).coerceIn(0f, 1f)
        if (dim > 0f) canvas.drawColor(Color.argb((208 * dim).toInt(), 0, 0, 0))
    }

    private fun layer(canvas: Canvas, image: Bitmap, x: Float, y: Float, w: Float, h: Float, angle: Float = 0f) {
        val save = canvas.save()
        canvas.translate(x, y)
        if (angle != 0f) canvas.rotate(angle)
        destination.set(-w / 2f, -h / 2f, w / 2f, h / 2f)
        canvas.drawBitmap(image, null, destination, paint)
        canvas.restoreToCount(save)
    }
}

// Only previews draw a clock. The installed wallpaper leaves timekeeping to Keyguard.
private class PreviewClock(private val context: Context) {
    private val image = Bitmap.createBitmap(1170, 633, Bitmap.Config.ARGB_8888)
    private val clockCanvas = Canvas(image)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif", Typeface.BOLD)
    }
    private var minute = -1L
    // First two rows of the 5 x 5 mesh. The remaining rows contain no clock pixels.
    private val mesh = floatArrayOf(
        0f, .04827933f, .25f, .02715712f, .52394366f, .00665772f, .75f, -.01298101f, 1f, -.03303883f,
        0f, .29724032f, .25f, .27212802f, .52394366f, .24325570f, .75f, .22002156f, 1f, .19428694f,
    ).apply {
        for (i in indices) this[i] *= if (i % 2 == 0) POSTER_WIDTH else POSTER_HEIGHT
    }

    fun draw(canvas: Canvas, home: Float, paint: Paint) {
        val time = System.currentTimeMillis()
        if (time / 60000 != minute) {
            minute = time / 60000
            image.eraseColor(Color.TRANSPARENT)
            val date = Date(time)
            val pattern = DateFormat.getBestDateTimePattern(Locale.getDefault(), "EEEEMMMd")
            text.textSize = 59f
            clockCanvas.drawText(DateFormat.format(pattern, date).toString(), 567f, 349f, text)
            val value = DateFormat.getTimeFormat(context).format(date)
            text.textSize = 281f
            text.textSize *= (850f / text.measureText(value)).coerceAtMost(1f)
            clockCanvas.drawText(value, 565f, 592f, text)
        }
        val save = canvas.save()
        canvas.translate(0f, -POSTER_HEIGHT * home)
        canvas.drawBitmapMesh(image, 4, 1, mesh, 0, null, 0, paint)
        canvas.restoreToCount(save)
    }
}
