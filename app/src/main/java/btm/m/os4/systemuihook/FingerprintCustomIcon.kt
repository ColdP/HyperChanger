// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.os4.systemuihook

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.RectF
import android.graphics.Typeface
import android.text.TextPaint
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Build
import android.util.Base64
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import java.io.ByteArrayOutputStream
import java.lang.reflect.Field
import java.nio.ByteBuffer
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

internal const val KEY_FINGERPRINT_CUSTOM_ICON_ENABLED = "fingerprint_custom_icon_enabled"
internal const val KEY_FINGERPRINT_CUSTOM_ICON_BASE64 = "fingerprint_custom_icon_base64"
internal const val KEY_FINGERPRINT_CUSTOM_ICON_REVISION = "fingerprint_custom_icon_revision"
internal const val KEY_FINGERPRINT_CUSTOM_ICON_MONOCHROME = "fingerprint_custom_icon_monochrome"
internal const val KEY_FINGERPRINT_CUSTOM_ICON_COLOR = "fingerprint_custom_icon_color"
internal const val KEY_FINGERPRINT_CUSTOM_ICON_SCALE = "fingerprint_custom_icon_scale"
internal const val KEY_FINGERPRINT_CUSTOM_ICON_MODE = "fingerprint_custom_icon_mode"
internal const val KEY_FINGERPRINT_CUSTOM_ICON_TEXT = "fingerprint_custom_icon_text"

internal const val FINGERPRINT_CUSTOM_ICON_MODE_IMAGE: Int = 0
internal const val FINGERPRINT_CUSTOM_ICON_MODE_TEXT: Int = 1
internal const val FINGERPRINT_CUSTOM_ICON_DEFAULT_TEXT: String = "✨"

internal val FINGERPRINT_EMOJI_PRESETS = listOf(
    "✨", "❤️", "🔥", "🐱", "🌙", "💎", "🌸", "⚡", "🦋", "👑",
)

internal const val FINGERPRINT_CUSTOM_ICON_DEFAULT_COLOR: Int = 0xFFFFFFFF.toInt()
internal const val FINGERPRINT_CUSTOM_ICON_DEFAULT_SCALE: Int = 100
internal const val FINGERPRINT_CUSTOM_ICON_MIN_SCALE: Int = 50
internal const val FINGERPRINT_CUSTOM_ICON_MAX_SCALE: Int = 500
private const val FINGERPRINT_CUSTOM_ICON_MAX_SIZE_PX = 256
private const val FINGERPRINT_CUSTOM_ICON_MAX_OUTPUT_PX = 1440
private const val FINGERPRINT_CUSTOM_ICON_MAX_SOURCE_BYTES = 16 * 1024 * 1024
private const val FINGERPRINT_CUSTOM_ICON_MAX_GIF_BYTES = 350 * 1024

internal data class FingerprintMonochromePreset(
    val label: String,
    val color: Int,
)

internal val FINGERPRINT_MONOCHROME_PRESETS = listOf(
    FingerprintMonochromePreset("纯白", 0xFFFFFFFF.toInt()),
    FingerprintMonochromePreset("纯黑", 0xFF000000.toInt()),
    FingerprintMonochromePreset("冰蓝", 0xFF64D2FF.toInt()),
    FingerprintMonochromePreset("香槟金", 0xFFFFD66B.toInt()),
    FingerprintMonochromePreset("樱花粉", 0xFFFF9EC7.toInt()),
    FingerprintMonochromePreset("翡翠绿", 0xFF63E6BE.toInt()),
)

internal object FingerprintCustomIconHelper {
    private val cacheLock = Any()
    private var cachedRevision: Long = -1L
    private var cachedMonochrome: Boolean = false
    private var cachedColor: Int = FINGERPRINT_CUSTOM_ICON_DEFAULT_COLOR
    private var cachedBase64Hash: Int = 0
    private var cachedBitmap: Bitmap? = null

    private var cachedMatchedSignature: String? = null
    private var cachedMatchedWidth: Int = 0
    private var cachedMatchedHeight: Int = 0
    private var cachedMatchedBox: Int = 0
    private var cachedMatchedBitmap: Bitmap? = null

    private var cachedGifDrawable: Drawable? = null
    private var cachedGifSignature: String? = null

    private var lastFrameCacheSignature: String? = null
    private var lastLoggedSignature: String? = null

    private val knownFingerIconResIds = ConcurrentHashMap.newKeySet<Int>()
    private val contentBoxCache = ConcurrentHashMap<Int, Int>()
    private val inDrawFingerprintIcon = ThreadLocal<Boolean>()

    private val originalDrawables = WeakHashMap<ImageView, Drawable?>()
    private val originalScales = WeakHashMap<ImageView, Pair<Float, Float>>()

    /**
     * Fast check whether a Base64-encoded icon payload is a GIF (GIF87a / GIF89a header).
     */
    fun isAnimatedGifBase64(base64: String): Boolean =
        base64.startsWith("R0lGOD")

    private fun isGifBytes(bytes: ByteArray): Boolean {
        if (bytes.size < 6) return false
        return bytes[0] == 'G'.code.toByte() &&
            bytes[1] == 'I'.code.toByte() &&
            bytes[2] == 'F'.code.toByte() &&
            bytes[3] == '8'.code.toByte() &&
            (bytes[4] == '7'.code.toByte() || bytes[4] == '9'.code.toByte()) &&
            bytes[5] == 'a'.code.toByte()
    }

    /**
     * Reads an image (or animated GIF) from [uri].
     * - Animated GIFs (<= 350KB) are stored directly as Base64 to preserve animation & Binder safety.
     * - Static images are safely downsampled to at most 256px and encoded as Base64 PNG.
     */
    fun importAndEncode(context: Context, uri: Uri): String {
        val resolver = context.contentResolver
        val bytes = resolver.openInputStream(uri)?.use { input ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(16 * 1024)
            var total = 0
            while (true) {
                val read = input.read(buf)
                if (read <= 0) break
                total += read
                require(total <= FINGERPRINT_CUSTOM_ICON_MAX_SOURCE_BYTES) { "图片过大，请选择 16MB 以内的图片" }
                out.write(buf, 0, read)
            }
            out.toByteArray()
        } ?: error("无法打开所选图片")

        if (isGifBytes(bytes)) {
            require(bytes.size <= FINGERPRINT_CUSTOM_ICON_MAX_GIF_BYTES) {
                "动图请控制在 350KB 以内（以免超过系统配置同步上限）"
            }
            return Base64.encodeToString(bytes, Base64.NO_WRAP)
        }

        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        require(bounds.outWidth > 0 && bounds.outHeight > 0) { "不支持的图片格式" }

        var sample = 1
        while (max(bounds.outWidth / sample, bounds.outHeight / sample) > FINGERPRINT_CUSTOM_ICON_MAX_SIZE_PX * 2) {
            sample *= 2
        }
        val decoded = BitmapFactory.decodeByteArray(
            bytes,
            0,
            bytes.size,
            BitmapFactory.Options().apply { inSampleSize = sample },
        ) ?: error("图片解码失败")

        val maxDim = max(decoded.width, decoded.height)
        val scaled = if (maxDim > FINGERPRINT_CUSTOM_ICON_MAX_SIZE_PX) {
            val ratio = FINGERPRINT_CUSTOM_ICON_MAX_SIZE_PX.toFloat() / maxDim.toFloat()
            val tw = max(1, (decoded.width * ratio).roundToInt())
            val th = max(1, (decoded.height * ratio).roundToInt())
            Bitmap.createScaledBitmap(decoded, tw, th, true).also {
                if (it !== decoded) decoded.recycle()
            }
        } else {
            decoded
        }

        val png = ByteArrayOutputStream().use { out ->
            scaled.compress(Bitmap.CompressFormat.PNG, 100, out)
            out.toByteArray()
        }
        scaled.recycle()
        return Base64.encodeToString(png, Base64.NO_WRAP)
    }

    private fun buildMonochromeFilter(monochrome: Boolean, tintColor: Int, transparent: Boolean): ColorFilter? {
        if (!monochrome) return null
        return if (transparent) {
            PorterDuffColorFilter(tintColor, PorterDuff.Mode.SRC_IN)
        } else {
            val r = Color.red(tintColor) / 255f
            val g = Color.green(tintColor) / 255f
            val b = Color.blue(tintColor) / 255f
            val gray = ColorMatrix().apply { setSaturation(0f) }
            val tint = ColorMatrix(
                floatArrayOf(
                    r, 0f, 0f, 0f, 0f,
                    0f, g, 0f, 0f, 0f,
                    0f, 0f, b, 0f, 0f,
                    0f, 0f, 0f, 1f, 0f,
                ),
            )
            gray.postConcat(tint)
            ColorMatrixColorFilter(gray)
        }
    }

    /**
     * Decodes a GIF payload into an AnimatedImageDrawable (API 28+) with optional monochrome tint.
     */
    fun decodeGifDrawable(
        base64: String,
        monochrome: Boolean,
        tintColor: Int,
    ): Drawable? = runCatching {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return@runCatching null
        if (!isAnimatedGifBase64(base64)) return@runCatching null
        val bytes = Base64.decode(base64, Base64.DEFAULT)
        val source = ImageDecoder.createSource(ByteBuffer.wrap(bytes))
        val drawable = ImageDecoder.decodeDrawable(source)
        if (drawable is AnimatedImageDrawable) {
            drawable.repeatCount = AnimatedImageDrawable.REPEAT_INFINITE
            drawable.start()
        }
        if (monochrome) {
            val sampleBmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            val hasAlpha = sampleBmp?.let {
                val res = detectTransparency(it)
                it.recycle()
                res
            } ?: false
            drawable.colorFilter = buildMonochromeFilter(true, tintColor, hasAlpha)
        } else {
            drawable.colorFilter = null
        }
        drawable
    }.getOrNull()

    /**
     * Decodes [base64] PNG/JPG/WebP (or first frame of GIF) and optionally transforms it into
     * a monochrome icon:
     * - Transparent logos/icons use SRC_IN silhouette tinting for crisp vector-like edges.
     * - Opaque photos convert to grayscale luminance tinted toward [tintColor].
     */
    fun decodeForDisplay(
        base64: String,
        monochrome: Boolean,
        tintColor: Int,
    ): Bitmap? = runCatching {
        if (base64.isBlank()) return@runCatching null
        val bytes = Base64.decode(base64, Base64.DEFAULT)
        val src = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return@runCatching null
        if (!monochrome) return@runCatching src

        val out = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val hasTransparency = detectTransparency(src)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        paint.colorFilter = buildMonochromeFilter(true, tintColor, hasTransparency)
        canvas.drawBitmap(src, 0f, 0f, paint)
        src.recycle()
        out
    }.getOrNull()

    /**
     * Renders custom text or emoji into a crisp ARGB_8888 bitmap of [sizePx] x [sizePx],
     * auto-sizing to fill ~82% of the icon box. When [monochrome] is enabled, even color emojis
     * are cleanly converted into a solid silhouette tinted with [tintColor].
     */
    fun renderTextBitmap(
        rawText: String,
        monochrome: Boolean,
        tintColor: Int,
        sizePx: Int = 256,
    ): Bitmap? = runCatching {
        val text = rawText.trim()
        if (text.isEmpty()) return@runCatching null
        val safeSize = max(32, sizePx)
        val raw = Bitmap.createBitmap(safeSize, safeSize, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(raw)
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG or Paint.DITHER_FLAG).apply {
            color = if (monochrome) Color.WHITE else tintColor
            textAlign = Paint.Align.CENTER
            typeface = Typeface.DEFAULT_BOLD
        }
        val maxContentWidth = safeSize * 0.84f
        var textSize = safeSize * 0.72f
        paint.textSize = textSize
        var measuredW = paint.measureText(text)
        while (measuredW > maxContentWidth && textSize > 16f) {
            textSize *= 0.88f
            paint.textSize = textSize
            measuredW = paint.measureText(text)
        }
        val fm = paint.fontMetrics
        val baselineY = safeSize / 2f - (fm.ascent + fm.descent) / 2f
        canvas.drawText(text, safeSize / 2f, baselineY, paint)
        if (!monochrome) return@runCatching raw

        val tinted = Bitmap.createBitmap(safeSize, safeSize, Bitmap.Config.ARGB_8888)
        val tintCanvas = Canvas(tinted)
        val tintPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
            colorFilter = PorterDuffColorFilter(tintColor, PorterDuff.Mode.SRC_IN)
        }
        tintCanvas.drawBitmap(raw, 0f, 0f, tintPaint)
        raw.recycle()
        tinted
    }.getOrNull()

    private fun detectTransparency(bitmap: Bitmap): Boolean {
        val stepX = max(1, bitmap.width / 24)
        val stepY = max(1, bitmap.height / 24)
        var total = 0
        var transparent = 0
        var y = 0
        while (y < bitmap.height) {
            var x = 0
            while (x < bitmap.width) {
                total++
                if (Color.alpha(bitmap.getPixel(x, y)) < 200) transparent++
                x += stepX
            }
            y += stepY
        }
        return total > 0 && transparent.toFloat() / total.toFloat() >= 0.05f
    }

    /**
     * Measures the visible non-transparent bounding box size (max of width/height) of the
     * system's original fingerprint icon bitmap, so AOD and Lockscreen icons match the exact
     * same visual ring diameter instead of jumping in size on wake/sleep.
     */
    fun measureVisibleContentBox(resId: Int, original: Bitmap?): Int {
        if (original == null || original.isRecycled || original.width <= 0 || original.height <= 0) {
            return 0
        }
        if (resId != 0) {
            contentBoxCache[resId]?.let { return it }
        }
        val w = original.width
        val h = original.height
        val stepX = max(1, w / 48)
        val stepY = max(1, h / 48)
        var minX = w
        var minY = h
        var maxX = -1
        var maxY = -1
        runCatching {
            var y = 0
            while (y < h) {
                var x = 0
                while (x < w) {
                    if (Color.alpha(original.getPixel(x, y)) >= 24) {
                        if (x < minX) minX = x
                        if (x > maxX) maxX = x
                        if (y < minY) minY = y
                        if (y > maxY) maxY = y
                    }
                    x += stepX
                }
                y += stepY
            }
        }
        val box = if (maxX >= minX && maxY >= minY) {
            val cw = (maxX - minX + stepX).coerceAtMost(w)
            val ch = (maxY - minY + stepY).coerceAtMost(h)
            max(cw, ch)
        } else {
            min(w, h)
        }
        if (resId != 0 && box > 0) {
            contentBoxCache[resId] = box
        }
        return box
    }

    fun recordFingerIconResId(resId: Int) {
        if (resId != 0) {
            knownFingerIconResIds.add(resId)
        }
    }

    fun isFingerIconResId(resId: Int): Boolean =
        resId != 0 && knownFingerIconResIds.contains(resId)

    fun enterDrawFingerprintIcon() {
        inDrawFingerprintIcon.set(true)
    }

    fun exitDrawFingerprintIcon() {
        inDrawFingerprintIcon.set(false)
    }

    fun isInDrawFingerprintIcon(): Boolean =
        inDrawFingerprintIcon.get() == true

    fun configSignature(preferences: SharedPreferences): String {
        val enabled = preferences.getBoolean(KEY_FINGERPRINT_CUSTOM_ICON_ENABLED, false)
        val mode = preferences.getInt(KEY_FINGERPRINT_CUSTOM_ICON_MODE, FINGERPRINT_CUSTOM_ICON_MODE_IMAGE)
        val text = preferences.getString(KEY_FINGERPRINT_CUSTOM_ICON_TEXT, FINGERPRINT_CUSTOM_ICON_DEFAULT_TEXT).orEmpty()
        val base64 = preferences.getString(KEY_FINGERPRINT_CUSTOM_ICON_BASE64, null).orEmpty()
        val rev = preferences.getLong(KEY_FINGERPRINT_CUSTOM_ICON_REVISION, 0L)
        val mono = preferences.getBoolean(KEY_FINGERPRINT_CUSTOM_ICON_MONOCHROME, false)
        val color = preferences.getInt(KEY_FINGERPRINT_CUSTOM_ICON_COLOR, FINGERPRINT_CUSTOM_ICON_DEFAULT_COLOR)
        val scale = preferences.getInt(KEY_FINGERPRINT_CUSTOM_ICON_SCALE, FINGERPRINT_CUSTOM_ICON_DEFAULT_SCALE)
            .coerceIn(FINGERPRINT_CUSTOM_ICON_MIN_SCALE, FINGERPRINT_CUSTOM_ICON_MAX_SCALE)
        return "$enabled|$mode|$rev|$mono|$color|$scale|${base64.hashCode()}|${base64.length}|${text.hashCode()}|${text.length}"
    }

    fun shouldLogApplied(signature: String): Boolean = synchronized(cacheLock) {
        if (lastLoggedSignature == signature) {
            false
        } else {
            lastLoggedSignature = signature
            true
        }
    }

    fun isCurrentIconAnimated(preferences: SharedPreferences): Boolean {
        if (!preferences.getBoolean(KEY_FINGERPRINT_CUSTOM_ICON_ENABLED, false)) return false
        val mode = preferences.getInt(KEY_FINGERPRINT_CUSTOM_ICON_MODE, FINGERPRINT_CUSTOM_ICON_MODE_IMAGE)
        if (mode != FINGERPRINT_CUSTOM_ICON_MODE_IMAGE) return false
        val base64 = preferences.getString(KEY_FINGERPRINT_CUSTOM_ICON_BASE64, null).orEmpty()
        return isAnimatedGifBase64(base64)
    }

    private fun getCachedGifDrawable(preferences: SharedPreferences): Drawable? {
        val base64 = preferences.getString(KEY_FINGERPRINT_CUSTOM_ICON_BASE64, null).orEmpty()
        if (!isAnimatedGifBase64(base64)) return null
        val rev = preferences.getLong(KEY_FINGERPRINT_CUSTOM_ICON_REVISION, 0L)
        val mono = preferences.getBoolean(KEY_FINGERPRINT_CUSTOM_ICON_MONOCHROME, false)
        val color = preferences.getInt(KEY_FINGERPRINT_CUSTOM_ICON_COLOR, FINGERPRINT_CUSTOM_ICON_DEFAULT_COLOR)
        val sig = "$rev|$mono|$color|${base64.hashCode()}|${base64.length}"
        synchronized(cacheLock) {
            val existing = cachedGifDrawable
            if (existing != null && cachedGifSignature == sig) {
                return existing
            }
            val created = decodeGifDrawable(base64, mono, color)
            cachedGifDrawable = created
            cachedGifSignature = sig
            return created
        }
    }

    private fun getCachedBitmap(preferences: SharedPreferences): Bitmap? {
        val base64 = preferences.getString(KEY_FINGERPRINT_CUSTOM_ICON_BASE64, null).orEmpty()
        if (base64.isBlank()) return null
        val rev = preferences.getLong(KEY_FINGERPRINT_CUSTOM_ICON_REVISION, 0L)
        val mono = preferences.getBoolean(KEY_FINGERPRINT_CUSTOM_ICON_MONOCHROME, false)
        val color = preferences.getInt(KEY_FINGERPRINT_CUSTOM_ICON_COLOR, FINGERPRINT_CUSTOM_ICON_DEFAULT_COLOR)
        val hash = base64.hashCode()
        synchronized(cacheLock) {
            val existing = cachedBitmap
            if (existing != null &&
                !existing.isRecycled &&
                cachedRevision == rev &&
                cachedMonochrome == mono &&
                cachedColor == color &&
                cachedBase64Hash == hash
            ) {
                return existing
            }
            val decoded = decodeForDisplay(base64, mono, color)
            cachedBitmap = decoded
            cachedRevision = rev
            cachedMonochrome = mono
            cachedColor = color
            cachedBase64Hash = hash
            cachedMatchedBitmap = null
            cachedMatchedSignature = null
            return decoded
        }
    }

    private data class ExpandedCanvasLayout(
        val outW: Int,
        val outH: Int,
        val drawW: Float,
        val drawH: Float,
    )

    /**
     * Expands the output bitmap canvas when the scaled icon would exceed the system's
     * Lockscreen/AOD bitmap dimensions, preventing cropping on Lockscreen and at high scale (up to 500%).
     */
    private fun computeExpandedCanvas(
        safeW: Int,
        safeH: Int,
        rawDrawW: Float,
        rawDrawH: Float,
    ): ExpandedCanvasLayout {
        val maxLimit = FINGERPRINT_CUSTOM_ICON_MAX_OUTPUT_PX.toFloat()
        val maxRaw = max(rawDrawW, rawDrawH)
        val clamp = if (maxRaw > maxLimit && maxRaw > 0f) maxLimit / maxRaw else 1f
        val drawW = max(1f, rawDrawW * clamp)
        val drawH = max(1f, rawDrawH * clamp)
        val outW = max(safeW, ceil(drawW).toInt() + 4).coerceAtMost(FINGERPRINT_CUSTOM_ICON_MAX_OUTPUT_PX)
        val outH = max(safeH, ceil(drawH).toInt() + 4).coerceAtMost(FINGERPRINT_CUSTOM_ICON_MAX_OUTPUT_PX)
        return ExpandedCanvasLayout(outW = outW, outH = outH, drawW = drawW, drawH = drawH)
    }

    /**
     * Renders the custom fingerprint icon (static image, text/emoji, or current animated GIF frame)
     * centered inside a transparent ARGB_8888 bitmap matched to [visibleBoxPx], expanding the canvas
     * whenever the drawn content exceeds [targetWidth] x [targetHeight] so it never gets clipped.
     */
    fun buildCanvasMatchedBitmap(
        preferences: SharedPreferences,
        targetWidth: Int,
        targetHeight: Int,
        visibleBoxPx: Int = 0,
    ): Bitmap? = runCatching {
        val safeW = max(1, targetWidth)
        val safeH = max(1, targetHeight)
        val baseBox = if (visibleBoxPx > 0) visibleBoxPx else min(safeW, safeH)
        val scalePct = preferences.getInt(KEY_FINGERPRINT_CUSTOM_ICON_SCALE, FINGERPRINT_CUSTOM_ICON_DEFAULT_SCALE)
            .coerceIn(FINGERPRINT_CUSTOM_ICON_MIN_SCALE, FINGERPRINT_CUSTOM_ICON_MAX_SCALE) / 100f

        val mode = preferences.getInt(KEY_FINGERPRINT_CUSTOM_ICON_MODE, FINGERPRINT_CUSTOM_ICON_MODE_IMAGE)
        val mono = preferences.getBoolean(KEY_FINGERPRINT_CUSTOM_ICON_MONOCHROME, false)
        val color = preferences.getInt(KEY_FINGERPRINT_CUSTOM_ICON_COLOR, FINGERPRINT_CUSTOM_ICON_DEFAULT_COLOR)
        if (mode == FINGERPRINT_CUSTOM_ICON_MODE_TEXT) {
            val text = preferences.getString(KEY_FINGERPRINT_CUSTOM_ICON_TEXT, FINGERPRINT_CUSTOM_ICON_DEFAULT_TEXT).orEmpty()
            val textBmp = renderTextBitmap(text, mono, color, 256) ?: return@runCatching null
            val fitScale = (baseBox.toFloat() / 256f) * scalePct
            val layout = computeExpandedCanvas(safeW, safeH, textBmp.width * fitScale, textBmp.height * fitScale)
            val left = (layout.outW - layout.drawW) / 2f
            val top = (layout.outH - layout.drawH) / 2f
            val out = Bitmap.createBitmap(layout.outW, layout.outH, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(out)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
            canvas.drawBitmap(textBmp, null, RectF(left, top, left + layout.drawW, top + layout.drawH), paint)
            textBmp.recycle()
            return@runCatching out
        }

        val base64 = preferences.getString(KEY_FINGERPRINT_CUSTOM_ICON_BASE64, null).orEmpty()
        if (isAnimatedGifBase64(base64)) {
            val drawable = getCachedGifDrawable(preferences)
            if (drawable != null) {
                val dw = max(1, drawable.intrinsicWidth)
                val dh = max(1, drawable.intrinsicHeight)
                val fitScale = (baseBox.toFloat() / max(dw, dh).toFloat()) * scalePct
                val layout = computeExpandedCanvas(safeW, safeH, dw * fitScale, dh * fitScale)
                val drawWi = max(1, layout.drawW.roundToInt())
                val drawHi = max(1, layout.drawH.roundToInt())
                val left = (layout.outW - drawWi) / 2
                val top = (layout.outH - drawHi) / 2
                val out = Bitmap.createBitmap(layout.outW, layout.outH, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(out)
                drawable.setBounds(left, top, left + drawWi, top + drawHi)
                drawable.draw(canvas)
                return@runCatching out
            }
        }

        val src = getCachedBitmap(preferences) ?: return@runCatching null
        val fitScale = (baseBox.toFloat() / max(1, max(src.width, src.height)).toFloat()) * scalePct
        val layout = computeExpandedCanvas(safeW, safeH, src.width * fitScale, src.height * fitScale)
        val sig = configSignature(preferences)
        synchronized(cacheLock) {
            val existing = cachedMatchedBitmap
            if (existing != null &&
                !existing.isRecycled &&
                cachedMatchedSignature == sig &&
                cachedMatchedWidth == layout.outW &&
                cachedMatchedHeight == layout.outH &&
                cachedMatchedBox == baseBox
            ) {
                return@runCatching existing.copy(Bitmap.Config.ARGB_8888, false) ?: existing
            }
        }

        val left = (layout.outW - layout.drawW) / 2f
        val top = (layout.outH - layout.drawH) / 2f

        val out = Bitmap.createBitmap(layout.outW, layout.outH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
        canvas.drawBitmap(src, null, RectF(left, top, left + layout.drawW, top + layout.drawH), paint)

        synchronized(cacheLock) {
            cachedMatchedSignature = sig
            cachedMatchedWidth = layout.outW
            cachedMatchedHeight = layout.outH
            cachedMatchedBox = baseBox
            cachedMatchedBitmap = out
        }
        out.copy(Bitmap.Config.ARGB_8888, false) ?: out
    }.getOrNull()

    /**
     * Removes a single [resId] from MiuiGxzwFrameAnimation.mGxzwAnimCacheBitmapHashMap
     * to force an immediate re-decode (used for animated GIF frame ticks).
     */
    fun evictSingleResId(frameAnimation: Any?, resId: Int) {
        if (frameAnimation == null || resId == 0) return
        runCatching {
            val mapField = findFieldInHierarchy(frameAnimation.javaClass, "mGxzwAnimCacheBitmapHashMap")
                ?: return@runCatching
            mapField.isAccessible = true
            val map = mapField.get(frameAnimation) as? MutableMap<*, *> ?: return@runCatching
            map.remove(resId)
        }
    }

    /**
     * Evicts cached static icon bitmaps from MiuiGxzwFrameAnimation.mGxzwAnimCacheBitmapHashMap
     * whenever custom icon settings change, so the next draw immediately re-decodes.
     */
    fun evictFrameCacheIfConfigChanged(
        frameAnimation: Any?,
        resId: Int,
        preferences: SharedPreferences,
    ) {
        if (frameAnimation == null) return
        val sig = configSignature(preferences)
        val changed = synchronized(cacheLock) {
            if (lastFrameCacheSignature == sig) {
                false
            } else {
                lastFrameCacheSignature = sig
                true
            }
        }
        if (!changed) return
        runCatching {
            val mapField = findFieldInHierarchy(frameAnimation.javaClass, "mGxzwAnimCacheBitmapHashMap")
                ?: return@runCatching
            mapField.isAccessible = true
            val map = mapField.get(frameAnimation) as? MutableMap<*, *> ?: return@runCatching
            if (resId != 0) {
                runCatching { map.remove(resId) }
            }
            for (known in knownFingerIconResIds) {
                runCatching { map.remove(known) }
            }
        }
    }

    fun getFrameAnimationFromIconView(iconView: Any?): Any? {
        if (iconView == null) return null
        return runCatching {
            val outer = readField(iconView, "mMiuiGxzwAnimView") ?: return@runCatching null
            val internal = readField(outer, "mMiuiGxzwAnimView") ?: return@runCatching null
            readField(internal, "mMiuiGxzwFrameAnimation")
        }.getOrNull()
    }

    /**
     * Navigates HyperOS 4's MiuiGxzwIconView -> mMiuiGxzwAnimView -> mMiuiGxzwAnimView
     * -> mMiuiGxzwFrameAnimation chain to clear stale cached icon bitmaps when settings change.
     */
    fun evictFrameCacheFromIconView(iconView: Any?, preferences: SharedPreferences) {
        val frameAnim = getFrameAnimationFromIconView(iconView) ?: return
        evictFrameCacheIfConfigChanged(frameAnim, 0, preferences)
    }

    private fun readField(target: Any, name: String): Any? {
        val field = findFieldInHierarchy(target.javaClass, name) ?: return null
        field.isAccessible = true
        return field.get(target)
    }

    private fun findFieldInHierarchy(start: Class<*>, name: String): Field? {
        var cls: Class<*>? = start
        while (cls != null && cls != Any::class.java) {
            val field = runCatching { cls!!.getDeclaredField(name) }.getOrNull()
            if (field != null) return field
            cls = cls.superclass
        }
        return null
    }

    /**
     * Fallback for legacy ImageView-based FOD icon views. Safe no-op on HyperOS 4 where
     * MiuiGxzwIconView renders through MiuiGxzwFrameAnimation.
     */
    fun applyToView(target: Any?, preferences: SharedPreferences) {
        if (target == null) return
        val enabled = preferences.getBoolean(KEY_FINGERPRINT_CUSTOM_ICON_ENABLED, false)
        if (enabled && target is ViewGroup) {
            runCatching {
                target.clipChildren = false
                target.clipToPadding = false
                (target.parent as? ViewGroup)?.let { p ->
                    p.clipChildren = false
                    p.clipToPadding = false
                }
            }
        }
        val iconViews = collectIconImageViews(target)
        if (iconViews.isEmpty()) return

        if (!enabled) {
            for (iv in iconViews) {
                synchronized(originalDrawables) {
                    if (originalDrawables.containsKey(iv)) {
                        iv.setImageDrawable(originalDrawables.remove(iv))
                    }
                    originalScales.remove(iv)?.let { (sx, sy) ->
                        iv.scaleX = sx
                        iv.scaleY = sy
                    }
                }
            }
            return
        }

        val mode = preferences.getInt(KEY_FINGERPRINT_CUSTOM_ICON_MODE, FINGERPRINT_CUSTOM_ICON_MODE_IMAGE)
        val bitmap = if (mode == FINGERPRINT_CUSTOM_ICON_MODE_TEXT) {
            val text = preferences.getString(KEY_FINGERPRINT_CUSTOM_ICON_TEXT, FINGERPRINT_CUSTOM_ICON_DEFAULT_TEXT).orEmpty()
            val mono = preferences.getBoolean(KEY_FINGERPRINT_CUSTOM_ICON_MONOCHROME, false)
            val color = preferences.getInt(KEY_FINGERPRINT_CUSTOM_ICON_COLOR, FINGERPRINT_CUSTOM_ICON_DEFAULT_COLOR)
            renderTextBitmap(text, mono, color, 256)
        } else {
            getCachedBitmap(preferences)
        } ?: return
        val scale = preferences.getInt(KEY_FINGERPRINT_CUSTOM_ICON_SCALE, FINGERPRINT_CUSTOM_ICON_DEFAULT_SCALE)
            .coerceIn(FINGERPRINT_CUSTOM_ICON_MIN_SCALE, FINGERPRINT_CUSTOM_ICON_MAX_SCALE) / 100f

        for (iv in iconViews) {
            synchronized(originalDrawables) {
                if (!originalDrawables.containsKey(iv)) {
                    originalDrawables[iv] = iv.drawable
                }
                if (!originalScales.containsKey(iv)) {
                    originalScales[iv] = iv.scaleX to iv.scaleY
                }
            }
            val current = iv.drawable
            if (current !is BitmapDrawable || current.bitmap !== bitmap) {
                iv.clearColorFilter()
                iv.imageTintList = null
                iv.scaleType = ImageView.ScaleType.FIT_CENTER
                iv.setImageDrawable(BitmapDrawable(iv.resources, bitmap))
            }
            iv.scaleX = scale
            iv.scaleY = scale
        }
    }

    private fun collectIconImageViews(target: Any): List<ImageView> {
        val result = ArrayList<ImageView>(2)
        val seen = HashSet<Int>(4)
        fun add(iv: ImageView?) {
            if (iv == null) return
            if (seen.add(System.identityHashCode(iv))) result.add(iv)
        }
        fun walkView(view: View?, depth: Int) {
            if (view == null || depth > 4) return
            if (view is ImageView) {
                add(view)
            } else if (view is ViewGroup) {
                for (i in 0 until view.childCount) {
                    walkView(view.getChildAt(i), depth + 1)
                }
            }
        }
        val preferredFields = arrayOf(
            "mIconView",
            "mFingerIcon",
            "mIcon",
            "mFingerprintIcon",
            "mGxzwIcon",
        )
        for (name in preferredFields) {
            val v = readField(target, name)
            if (v is ImageView) add(v) else if (v is View) walkView(v, 0)
        }
        if (result.isEmpty() && target is View) {
            walkView(target, 0)
        }
        return result
    }
}
