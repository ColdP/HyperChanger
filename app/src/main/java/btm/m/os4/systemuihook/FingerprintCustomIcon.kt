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
import kotlin.math.max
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
            return decoded
        }
    }

    /**
     * Applies (or restores) the custom fingerprint icon on a MiuiGxzwIconView instance
     * without interfering with touch listeners, visibility, or unlock authentication.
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
            "mMiuiGxzwIconView",
            "mIconView",
            "mFingerIcon",
            "mIcon",
            "mFingerprintIcon",
            "mGxzwIcon",
        )
        var cls: Class<*>? = target.javaClass
        while (cls != null && cls != Any::class.java) {
            for (name in preferredFields) {
                val field: Field = runCatching { cls!!.getDeclaredField(name) }.getOrNull() ?: continue
                runCatching {
                    field.isAccessible = true
                    val v = field.get(target)
                    if (v is ImageView) add(v) else if (v is View) walkView(v, 0)
                }
            }
            cls = cls.superclass
        }
        if (result.isEmpty() && target is View) {
            walkView(target, 0)
        }
        return result
    }
}
