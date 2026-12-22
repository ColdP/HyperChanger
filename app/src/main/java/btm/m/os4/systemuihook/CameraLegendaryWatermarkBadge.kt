// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 btm_m
package btm.m.os4.systemuihook

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import java.io.File
import java.lang.reflect.Method

/**
 * Shared Legendary Mode simulated-camera watermark badge & label helper used by both
 * Camera 6.8 and MediaEditor 2.10.43.
 *
 * Adapts the two official Leica watermarks that render dynamic Leica look/style fields:
 * - `leica/89` (vertical border): `@filter=LEICA ${uppercase_name}` -> `LEICA M9` / `LEICA M3` / `LEICA M10-R`
 * - `leica/88` (bottom border): `@type_leica_looks` -> `leica_looks_<slug>_{black|white}.webp`
 */
internal object CameraLegendaryWatermarkBadge {
    private const val BADGE_VERSION = 1
    private const val BADGE_SIZE = 600
    private val materializeLock = Any()

    private data class BadgeSpec(
        val slug: String,
        val label: String,
        val invertedPill: Boolean,
    )

    private val BADGES = listOf(
        BadgeSpec(slug = "m9", label = "M9", invertedPill = false),
        BadgeSpec(slug = "m3", label = "M3", invertedPill = true),
        BadgeSpec(slug = "m10-r", label = "M10-R", invertedPill = false),
        BadgeSpec(slug = "m10r", label = "M10-R", invertedPill = false),
    )

    private val TONES = listOf(
        "black" to Color.BLACK,
        "white" to Color.WHITE,
    )

    private val HEADER_TEMPLATE_CANDIDATES = listOf(
        "leica_looks_classic",
        "leica_looks_vivid",
        "leica_looks_natural",
        "leica_looks_standard",
    )

    fun labelForSubMode(subMode: Int): String? = when (subMode) {
        1 -> "M9"
        2 -> "M3"
        3 -> "M10-R"
        else -> null
    }

    fun labelForFilterId(filterId: Int): String? = when (filterId) {
        CameraLegendaryLutData.FILTER_ID_M9 -> "M9"
        CameraLegendaryLutData.FILTER_ID_M3 -> "M3"
        CameraLegendaryLutData.FILTER_ID_M10R -> "M10-R"
        else -> null
    }

    /**
     * Resolves the Legendary subMode (1=M9, 2=M3, 3=M10-R) from an EXIF instance (`vf.b` or `qc.b`)
     * by inspecting Xiaomi MakerNote V2 (`MomentVersion` >= 2 + `MomentSubMode`) and falling back
     * to V1 (`legendmode`).
     */
    fun resolveSubModeFromExif(
        exif: Any?,
        exifGetMakerNote: Method,
        makerNoteGet: Method,
        exifGetAttr: Method? = null,
    ): Int? {
        if (exif == null) return null
        val makerNote = runCatching { exifGetMakerNote.invoke(exif) }.getOrNull()
        if (makerNote != null) {
            val ver = runCatching { (makerNoteGet.invoke(makerNote, "MomentVersion") as? String)?.toIntOrNull() }.getOrNull() ?: 0
            val sub = runCatching { (makerNoteGet.invoke(makerNote, "MomentSubMode") as? String)?.toIntOrNull() }.getOrNull() ?: 0
            if (ver >= 2 && sub in 1..3) return sub
        }
        if (exifGetAttr != null) {
            val v1 = runCatching { (exifGetAttr.invoke(exif, "legendmode") as? String)?.trim()?.toIntOrNull() }.getOrNull()
            if (v1 == 1 || v1 == 2) return v1
        }
        return null
    }

    fun materializeUnderWatermarksRoot(root: File) {
        if (!root.isDirectory) return
        val leica88 = File(root, "leica/88")
        if (leica88.isDirectory) {
            materializeInLeica88(leica88)
        }
    }

    /**
     * Materializes `leica_looks_{m3,m9,m10-r,m10r}_{black,white}.webp` (600x600 RGBA) inside a
     * `leica/88` watermark directory, matching the official `LEICA` + `CLS`/`IA`/`HC` geometry.
     */
    fun materializeInLeica88(dir: File): Boolean {
        if (!dir.isDirectory || dir.name != "88" || !File(dir, "config.json").isFile) return false
        val stamp = File(dir, ".hc_legendary_looks_v$BADGE_VERSION")
        if (stamp.isFile && allBadgesPresent(dir)) return true
        synchronized(materializeLock) {
            if (stamp.isFile && allBadgesPresent(dir)) return true
            val typeface = loadLeicaTypeface(dir)
            for ((toneName, color) in TONES) {
                val templateHeader = loadOfficialLeicaHeader(dir, toneName)
                try {
                    for (spec in BADGES) {
                        val target = File(dir, "leica_looks_${spec.slug}_$toneName.webp")
                        val bmp = renderBadge(spec, color, typeface, templateHeader)
                        try {
                            writeWebpAtomically(target, bmp)
                        } finally {
                            bmp.recycle()
                        }
                    }
                } finally {
                    templateHeader?.recycle()
                }
            }
            runCatching { stamp.writeText("v=$BADGE_VERSION\n") }
            return true
        }
    }

    private fun allBadgesPresent(dir: File): Boolean {
        for ((toneName, _) in TONES) {
            for (spec in BADGES) {
                val f = File(dir, "leica_looks_${spec.slug}_$toneName.webp")
                if (!f.isFile || f.length() < 256L) return false
            }
        }
        return true
    }

    private fun loadLeicaTypeface(dir: File): Typeface {
        val fontFile = File(dir, "lg1056_regular.otf")
        if (fontFile.isFile) {
            runCatching { return Typeface.createFromFile(fontFile) }
        }
        return Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
    }

    /**
     * Crops the official top `LEICA` wordmark (`y = 0..294`) from an existing `leica/88` badge in
     * the same directory so the header matches stock Leica badges pixel-for-pixel.
     */
    private fun loadOfficialLeicaHeader(dir: File, toneName: String): Bitmap? {
        for (base in HEADER_TEMPLATE_CANDIDATES) {
            val file = File(dir, "${base}_$toneName.webp")
            if (!file.isFile) continue
            val decoded = runCatching { BitmapFactory.decodeFile(file.absolutePath) }.getOrNull() ?: continue
            if (decoded.width > 0 && decoded.height > 0) {
                val scaled = if (decoded.width == BADGE_SIZE && decoded.height == BADGE_SIZE) {
                    decoded
                } else {
                    Bitmap.createScaledBitmap(decoded, BADGE_SIZE, BADGE_SIZE, true).also {
                        if (it !== decoded) decoded.recycle()
                    }
                }
                val cropH = 294.coerceAtMost(scaled.height)
                val header = Bitmap.createBitmap(scaled, 0, 0, scaled.width, cropH)
                if (header !== scaled) scaled.recycle()
                return header
            }
            decoded.recycle()
        }
        return null
    }

    private fun renderBadge(
        spec: BadgeSpec,
        color: Int,
        typeface: Typeface,
        officialHeader: Bitmap?,
    ): Bitmap {
        val bitmap = Bitmap.createBitmap(BADGE_SIZE, BADGE_SIZE, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)

        // 1. Top row: "LEICA" (x = 47..555, y = 120..277 in 600x600 official assets).
        if (officialHeader != null) {
            canvas.drawBitmap(officialHeader, 0f, 0f, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
        } else {
            val headerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                this.color = color
                this.typeface = typeface
                textSize = 186f
                letterSpacing = 0.06f
                style = Paint.Style.FILL_AND_STROKE
                strokeWidth = 6f
                strokeJoin = Paint.Join.ROUND
                textAlign = Paint.Align.CENTER
            }
            drawCenteredText(canvas, "LEICA", 300f, 198f, headerPaint)
        }

        // 2. Bottom row: camera model ("M9" / "M3" / "M10-R").
        if (spec.invertedPill) {
            // Authentic Leica Monochrome inverted rounded pill (matches HC/NAT monochrome badges: y = 312..479).
            val pillRect = RectF(126f, 312f, 474f, 479f)
            val pillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                this.color = color
                style = Paint.Style.FILL
            }
            canvas.drawRoundRect(pillRect, 24f, 24f, pillPaint)

            val cutoutPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                this.typeface = typeface
                textSize = 148f
                letterSpacing = 0.04f
                style = Paint.Style.FILL_AND_STROKE
                strokeWidth = 5.5f
                strokeJoin = Paint.Join.ROUND
                textAlign = Paint.Align.CENTER
                xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR)
            }
            drawCenteredText(canvas, spec.label, 300f, pillRect.centerY(), cutoutPaint)
        } else {
            // Standard color-look bottom row (matches CLS/IA badges: y = 312..472).
            val isLong = spec.label.length >= 4
            val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                this.color = color
                this.typeface = typeface
                textSize = if (isLong) 142f else 172f
                letterSpacing = if (isLong) 0.02f else 0.05f
                style = Paint.Style.FILL_AND_STROKE
                strokeWidth = if (isLong) 5.5f else 6.5f
                strokeJoin = Paint.Join.ROUND
                textAlign = Paint.Align.CENTER
            }
            // Fit within horizontal bounds [47..555] (width 508px) if font metrics run wider.
            val maxTextWidth = 504f
            val measured = textPaint.measureText(spec.label)
            if (measured > maxTextWidth && measured > 0f) {
                textPaint.textSize = textPaint.textSize * (maxTextWidth / measured)
            }
            drawCenteredText(canvas, spec.label, 300f, 392f, textPaint)
        }

        return bitmap
    }

    private fun drawCenteredText(canvas: Canvas, text: String, cx: Float, cy: Float, paint: Paint) {
        val bounds = Rect()
        paint.getTextBounds(text, 0, text.length, bounds)
        val baselineY = cy - bounds.exactCenterY()
        canvas.drawText(text, cx, baselineY, paint)
    }

    private fun writeWebpAtomically(target: File, bitmap: Bitmap) {
        val parent = target.parentFile ?: return
        if (!parent.isDirectory) parent.mkdirs()
        val stage = File(parent, ".${target.name}.hc-tmp")
        try {
            stage.outputStream().use { out ->
                check(bitmap.compress(Bitmap.CompressFormat.WEBP_LOSSLESS, 100, out))
            }
            if (target.exists()) target.delete()
            if (!stage.renameTo(target)) {
                stage.copyTo(target, overwrite = true)
                stage.delete()
            }
        } finally {
            stage.delete()
        }
    }
}
