// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.os4.systemuihook

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.RectF
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.net.Uri
import android.util.Base64
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import java.io.ByteArrayOutputStream
import java.lang.reflect.Field
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

internal const val KEY_FINGERPRINT_CUSTOM_ICON_ENABLED = "fingerprint_custom_icon_enabled"
internal const val KEY_FINGERPRINT_CUSTOM_ICON_BASE64 = "fingerprint_custom_icon_base64"
internal const val KEY_FINGERPRINT_CUSTOM_ICON_REVISION = "fingerprint_custom_icon_revision"
internal const val KEY_FINGERPRINT_CUSTOM_ICON_MONOCHROME = "fingerprint_custom_icon_monochrome"
internal const val KEY_FINGERPRINT_CUSTOM_ICON_COLOR = "fingerprint_custom_icon_color"
internal const val KEY_FINGERPRINT_CUSTOM_ICON_SCALE = "fingerprint_custom_icon_scale"

internal const val FINGERPRINT_CUSTOM_ICON_DEFAULT_COLOR: Int = 0xFFFFFFFF.toInt()
internal const val FINGERPRINT_CUSTOM_ICON_DEFAULT_SCALE: Int = 100
internal const val FINGERPRINT_CUSTOM_ICON_MIN_SCALE: Int = 50
internal const val FINGERPRINT_CUSTOM_ICON_MAX_SCALE: Int = 140
private const val FINGERPRINT_CUSTOM_ICON_MAX_SIZE_PX = 256
private const val FINGERPRINT_CUSTOM_ICON_MAX_SOURCE_BYTES = 16 * 1024 * 1024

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
    private var cachedMatchedBitmap: Bitmap? = null

    private var lastFrameCacheSignature: String? = null
    private var lastLoggedSignature: String? = null

    private val knownFingerIconResIds = ConcurrentHashMap.newKeySet<Int>()
    private val inDrawFingerprintIcon = ThreadLocal<Boolean>()

    private val originalDrawables = WeakHashMap<ImageView, Drawable?>()
    private val originalScales = WeakHashMap<ImageView, Pair<Float, Float>>()

    /**
     * Reads an image from [uri], safely downsamples to at most 256px on the longest edge,
     * and encodes it as a compact Base64 PNG suitable for RemotePreferences sharing with SystemUI.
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

    /**
     * Decodes [base64] PNG and optionally transforms it into a monochrome icon:
     * - Transparent logos/icons use SRC_IN silhouette tinting for crisp vector-like edges.
     * - Opaque photos convert to grayscale luminance tinted toward [tintColor] so detail remains visible.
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
        if (hasTransparency) {
            paint.colorFilter = PorterDuffColorFilter(tintColor, PorterDuff.Mode.SRC_IN)
            canvas.drawBitmap(src, 0f, 0f, paint)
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
            paint.colorFilter = ColorMatrixColorFilter(gray)
            canvas.drawBitmap(src, 0f, 0f, paint)
        }
        src.recycle()
        out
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
        val base64 = preferences.getString(KEY_FINGERPRINT_CUSTOM_ICON_BASE64, null).orEmpty()
        val rev = preferences.getLong(KEY_FINGERPRINT_CUSTOM_ICON_REVISION, 0L)
        val mono = preferences.getBoolean(KEY_FINGERPRINT_CUSTOM_ICON_MONOCHROME, false)
        val color = preferences.getInt(KEY_FINGERPRINT_CUSTOM_ICON_COLOR, FINGERPRINT_CUSTOM_ICON_DEFAULT_COLOR)
        val scale = preferences.getInt(KEY_FINGERPRINT_CUSTOM_ICON_SCALE, FINGERPRINT_CUSTOM_ICON_DEFAULT_SCALE)
            .coerceIn(FINGERPRINT_CUSTOM_ICON_MIN_SCALE, FINGERPRINT_CUSTOM_ICON_MAX_SCALE)
        return "$enabled|$rev|$mono|$color|$scale|${base64.hashCode()}|${base64.length}"
    }

    fun shouldLogApplied(signature: String): Boolean = synchronized(cacheLock) {
        if (lastLoggedSignature == signature) {
            false
        } else {
            lastLoggedSignature = signature
            true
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

    /**
     * Renders the custom fingerprint icon centered inside a transparent ARGB_8888 bitmap
     * matching the exact [targetWidth] x [targetHeight] expected by MiuiGxzwFrameAnimation,
     * preserving sensor alignment and applying the user-configured scale percentage.
     */
    fun buildCanvasMatchedBitmap(
        preferences: SharedPreferences,
        targetWidth: Int,
        targetHeight: Int,
    ): Bitmap? = runCatching {
        val src = getCachedBitmap(preferences) ?: return@runCatching null
        val safeW = max(1, targetWidth)
        val safeH = max(1, targetHeight)
        val sig = configSignature(preferences)
        synchronized(cacheLock) {
            val existing = cachedMatchedBitmap
            if (existing != null &&
                !existing.isRecycled &&
                cachedMatchedSignature == sig &&
                cachedMatchedWidth == safeW &&
                cachedMatchedHeight == safeH
            ) {
                return@runCatching existing.copy(Bitmap.Config.ARGB_8888, false) ?: existing
            }
        }

        val scalePct = preferences.getInt(KEY_FINGERPRINT_CUSTOM_ICON_SCALE, FINGERPRINT_CUSTOM_ICON_DEFAULT_SCALE)
            .coerceIn(FINGERPRINT_CUSTOM_ICON_MIN_SCALE, FINGERPRINT_CUSTOM_ICON_MAX_SCALE) / 100f
        val fitScale = min(
            safeW.toFloat() / max(1, src.width).toFloat(),
            safeH.toFloat() / max(1, src.height).toFloat(),
        ) * scalePct
        val drawW = max(1f, src.width * fitScale)
        val drawH = max(1f, src.height * fitScale)
        val left = (safeW - drawW) / 2f
        val top = (safeH - drawH) / 2f

        val out = Bitmap.createBitmap(safeW, safeH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
        canvas.drawBitmap(src, null, RectF(left, top, left + drawW, top + drawH), paint)

        synchronized(cacheLock) {
            cachedMatchedSignature = sig
            cachedMatchedWidth = safeW
            cachedMatchedHeight = safeH
            cachedMatchedBitmap = out
        }
        // Return an independent copy so if SystemUI recycles its frame-animation cache bitmap,
        // our internal cache remains valid and never triggers 'trying to use a recycled bitmap'.
        out.copy(Bitmap.Config.ARGB_8888, false) ?: out
    }.getOrNull()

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

    /**
     * Navigates HyperOS 4's MiuiGxzwIconView -> mMiuiGxzwAnimView -> mMiuiGxzwAnimView
     * -> mMiuiGxzwFrameAnimation chain to clear stale cached icon bitmaps when settings change.
     */
    fun evictFrameCacheFromIconView(iconView: Any?, preferences: SharedPreferences) {
        if (iconView == null) return
        runCatching {
            val outer = readField(iconView, "mMiuiGxzwAnimView") ?: return@runCatching
            val internal = readField(outer, "mMiuiGxzwAnimView") ?: return@runCatching
            val frameAnim = readField(internal, "mMiuiGxzwFrameAnimation") ?: return@runCatching
            evictFrameCacheIfConfigChanged(frameAnim, 0, preferences)
        }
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

        val bitmap = getCachedBitmap(preferences) ?: return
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
