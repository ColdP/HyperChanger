// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 btm_m
package btm.m.os4.systemuihook

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Shader
import android.graphics.drawable.Drawable
import io.github.libxposed.service.XposedService
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

internal const val EXPANDED_ISLAND_GRADIENT_PREFIX = "expanded_island_gradient_v1_"
internal const val KEY_EXPANDED_ISLAND_GRADIENT_ENABLED = "${EXPANDED_ISLAND_GRADIENT_PREFIX}enabled"
internal const val KEY_EXPANDED_ISLAND_GRADIENT_OPACITY = "${EXPANDED_ISLAND_GRADIENT_PREFIX}opacity"
internal const val KEY_EXPANDED_ISLAND_GRADIENT_ANGLE = "${EXPANDED_ISLAND_GRADIENT_PREFIX}angle"
internal const val KEY_EXPANDED_ISLAND_GRADIENT_START_COLOR = "${EXPANDED_ISLAND_GRADIENT_PREFIX}start_color"
internal const val KEY_EXPANDED_ISLAND_GRADIENT_START_ALPHA = "${EXPANDED_ISLAND_GRADIENT_PREFIX}start_alpha"
internal const val KEY_EXPANDED_ISLAND_GRADIENT_START_POSITION = "${EXPANDED_ISLAND_GRADIENT_PREFIX}start_position"
internal const val KEY_EXPANDED_ISLAND_GRADIENT_END_COLOR = "${EXPANDED_ISLAND_GRADIENT_PREFIX}end_color"
internal const val KEY_EXPANDED_ISLAND_GRADIENT_END_ALPHA = "${EXPANDED_ISLAND_GRADIENT_PREFIX}end_alpha"
internal const val KEY_EXPANDED_ISLAND_GRADIENT_END_POSITION = "${EXPANDED_ISLAND_GRADIENT_PREFIX}end_position"

internal const val EXPANDED_ISLAND_GRADIENT_DEFAULT_OPACITY = 100
internal const val EXPANDED_ISLAND_GRADIENT_DEFAULT_ANGLE = 0
internal const val EXPANDED_ISLAND_GRADIENT_DEFAULT_START_COLOR = 0xFF000000.toInt()
internal const val EXPANDED_ISLAND_GRADIENT_DEFAULT_START_ALPHA = 100
internal const val EXPANDED_ISLAND_GRADIENT_DEFAULT_START_POSITION = 0
internal const val EXPANDED_ISLAND_GRADIENT_DEFAULT_END_COLOR = 0xFF737373.toInt()
internal const val EXPANDED_ISLAND_GRADIENT_DEFAULT_END_ALPHA = 0
internal const val EXPANDED_ISLAND_GRADIENT_DEFAULT_END_POSITION = 100

internal data class ExpandedIslandGradientSettings(
    val enabled: Boolean = false,
    val opacity: Int = EXPANDED_ISLAND_GRADIENT_DEFAULT_OPACITY,
    val angle: Int = EXPANDED_ISLAND_GRADIENT_DEFAULT_ANGLE,
    val startColor: Int = EXPANDED_ISLAND_GRADIENT_DEFAULT_START_COLOR,
    val startAlpha: Int = EXPANDED_ISLAND_GRADIENT_DEFAULT_START_ALPHA,
    val startPosition: Int = EXPANDED_ISLAND_GRADIENT_DEFAULT_START_POSITION,
    val endColor: Int = EXPANDED_ISLAND_GRADIENT_DEFAULT_END_COLOR,
    val endAlpha: Int = EXPANDED_ISLAND_GRADIENT_DEFAULT_END_ALPHA,
    val endPosition: Int = EXPANDED_ISLAND_GRADIENT_DEFAULT_END_POSITION,
) {
    fun normalized(): ExpandedIslandGradientSettings = copy(
        opacity = opacity.coerceIn(0, 100),
        angle = ((angle % 360) + 360) % 360,
        startColor = startColor or 0xFF000000.toInt(),
        startAlpha = startAlpha.coerceIn(0, 100),
        startPosition = startPosition.coerceIn(0, 100),
        endColor = endColor or 0xFF000000.toInt(),
        endAlpha = endAlpha.coerceIn(0, 100),
        endPosition = endPosition.coerceIn(0, 100),
    )

    fun resetParameters(): ExpandedIslandGradientSettings = ExpandedIslandGradientSettings(enabled = enabled)

    fun resolvedStartArgb(): Int = applyPercentAlpha(startColor, startAlpha, opacity)

    fun resolvedEndArgb(): Int = applyPercentAlpha(endColor, endAlpha, opacity)

    private fun applyPercentAlpha(rgb: Int, stopAlphaPercent: Int, overallOpacityPercent: Int): Int {
        val alpha = ((stopAlphaPercent.coerceIn(0, 100) / 100f) *
            (overallOpacityPercent.coerceIn(0, 100) / 100f) * 255f)
            .roundToInt()
            .coerceIn(0, 255)
        return Color.argb(alpha, Color.red(rgb), Color.green(rgb), Color.blue(rgb))
    }
}

internal fun readExpandedIslandGradientSettings(p: SharedPreferences): ExpandedIslandGradientSettings =
    ExpandedIslandGradientSettings(
        enabled = p.getBoolean(KEY_EXPANDED_ISLAND_GRADIENT_ENABLED, false),
        opacity = p.getInt(KEY_EXPANDED_ISLAND_GRADIENT_OPACITY, EXPANDED_ISLAND_GRADIENT_DEFAULT_OPACITY),
        angle = p.getInt(KEY_EXPANDED_ISLAND_GRADIENT_ANGLE, EXPANDED_ISLAND_GRADIENT_DEFAULT_ANGLE),
        startColor = p.getInt(KEY_EXPANDED_ISLAND_GRADIENT_START_COLOR, EXPANDED_ISLAND_GRADIENT_DEFAULT_START_COLOR),
        startAlpha = p.getInt(KEY_EXPANDED_ISLAND_GRADIENT_START_ALPHA, EXPANDED_ISLAND_GRADIENT_DEFAULT_START_ALPHA),
        startPosition = p.getInt(KEY_EXPANDED_ISLAND_GRADIENT_START_POSITION, EXPANDED_ISLAND_GRADIENT_DEFAULT_START_POSITION),
        endColor = p.getInt(KEY_EXPANDED_ISLAND_GRADIENT_END_COLOR, EXPANDED_ISLAND_GRADIENT_DEFAULT_END_COLOR),
        endAlpha = p.getInt(KEY_EXPANDED_ISLAND_GRADIENT_END_ALPHA, EXPANDED_ISLAND_GRADIENT_DEFAULT_END_ALPHA),
        endPosition = p.getInt(KEY_EXPANDED_ISLAND_GRADIENT_END_POSITION, EXPANDED_ISLAND_GRADIENT_DEFAULT_END_POSITION),
    ).normalized()

internal fun completeExpandedIslandGradientPreset(values: JSONObject) {
    fun ensureBool(key: String, default: Boolean) {
        if (!values.has(key)) values.put(key, JSONObject().put("type", "boolean").put("value", default))
    }
    fun ensureInt(key: String, default: Int) {
        if (!values.has(key)) values.put(key, JSONObject().put("type", "int").put("value", default))
    }
    ensureBool(KEY_EXPANDED_ISLAND_GRADIENT_ENABLED, false)
    ensureInt(KEY_EXPANDED_ISLAND_GRADIENT_OPACITY, EXPANDED_ISLAND_GRADIENT_DEFAULT_OPACITY)
    ensureInt(KEY_EXPANDED_ISLAND_GRADIENT_ANGLE, EXPANDED_ISLAND_GRADIENT_DEFAULT_ANGLE)
    ensureInt(KEY_EXPANDED_ISLAND_GRADIENT_START_COLOR, EXPANDED_ISLAND_GRADIENT_DEFAULT_START_COLOR)
    ensureInt(KEY_EXPANDED_ISLAND_GRADIENT_START_ALPHA, EXPANDED_ISLAND_GRADIENT_DEFAULT_START_ALPHA)
    ensureInt(KEY_EXPANDED_ISLAND_GRADIENT_START_POSITION, EXPANDED_ISLAND_GRADIENT_DEFAULT_START_POSITION)
    ensureInt(KEY_EXPANDED_ISLAND_GRADIENT_END_COLOR, EXPANDED_ISLAND_GRADIENT_DEFAULT_END_COLOR)
    ensureInt(KEY_EXPANDED_ISLAND_GRADIENT_END_ALPHA, EXPANDED_ISLAND_GRADIENT_DEFAULT_END_ALPHA)
    ensureInt(KEY_EXPANDED_ISLAND_GRADIENT_END_POSITION, EXPANDED_ISLAND_GRADIENT_DEFAULT_END_POSITION)
}

internal class ExpandedIslandGradientSettingsStore(private val local: SharedPreferences) {
    constructor(context: Context) : this(context.getSharedPreferences(REMOTE_PREFERENCE_GROUP, Context.MODE_PRIVATE))

    var settings = readExpandedIslandGradientSettings(local)
        private set

    fun reload() {
        settings = readExpandedIslandGradientSettings(local)
    }

    fun syncRemote(service: XposedService) = syncPreferences(service.getRemotePreferences(REMOTE_PREFERENCE_GROUP))

    internal fun syncPreferences(remote: SharedPreferences) {
        // Offline edits are authoritative; recover only keys absent from local storage.
        local.edit().apply {
            remote.all.forEach { (key, value) ->
                if (key.startsWith(EXPANDED_ISLAND_GRADIENT_PREFIX) && !local.contains(key)) {
                    when (value) {
                        is Boolean -> putBoolean(key, value)
                        is Int -> putInt(key, value)
                    }
                }
            }
        }.apply()
        settings = readExpandedIslandGradientSettings(local)
        write(local)
        write(remote)
    }

    fun update(service: XposedService?, transform: (ExpandedIslandGradientSettings) -> ExpandedIslandGradientSettings) {
        settings = transform(readExpandedIslandGradientSettings(local)).normalized()
        write(local)
        service?.getRemotePreferences(REMOTE_PREFERENCE_GROUP)?.let(::write)
    }

    private fun write(p: SharedPreferences) {
        p.edit()
            .putBoolean(KEY_EXPANDED_ISLAND_GRADIENT_ENABLED, settings.enabled)
            .putInt(KEY_EXPANDED_ISLAND_GRADIENT_OPACITY, settings.opacity)
            .putInt(KEY_EXPANDED_ISLAND_GRADIENT_ANGLE, settings.angle)
            .putInt(KEY_EXPANDED_ISLAND_GRADIENT_START_COLOR, settings.startColor)
            .putInt(KEY_EXPANDED_ISLAND_GRADIENT_START_ALPHA, settings.startAlpha)
            .putInt(KEY_EXPANDED_ISLAND_GRADIENT_START_POSITION, settings.startPosition)
            .putInt(KEY_EXPANDED_ISLAND_GRADIENT_END_COLOR, settings.endColor)
            .putInt(KEY_EXPANDED_ISLAND_GRADIENT_END_ALPHA, settings.endAlpha)
            .putInt(KEY_EXPANDED_ISLAND_GRADIENT_END_POSITION, settings.endPosition)
            .apply()
    }
}

/**
 * Renders a smooth, dithered linear gradient over the expanded Dynamic Island card.
 * Preserves any existing background drawable (e.g. non-bionics/solid fallback) underneath
 * while sitting cleanly above native MiGlass and below the island content views.
 */
internal class ExpandedIslandGradientDrawable(
    settings: ExpandedIslandGradientSettings,
    val wrappedBackground: Drawable? = null,
) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)
    private var currentSettings: ExpandedIslandGradientSettings = settings.normalized()
    private var shaderWidth = -1
    private var shaderHeight = -1
    private var shaderDirty = true

    fun updateSettings(next: ExpandedIslandGradientSettings): Boolean {
        val normalized = next.normalized()
        if (normalized == currentSettings) return false
        currentSettings = normalized
        shaderDirty = true
        invalidateSelf()
        return true
    }

    override fun onBoundsChange(bounds: Rect) {
        super.onBoundsChange(bounds)
        wrappedBackground?.bounds = bounds
        if (bounds.width() != shaderWidth || bounds.height() != shaderHeight) {
            shaderDirty = true
        }
    }

    override fun draw(canvas: Canvas) {
        wrappedBackground?.let {
            if (it.bounds != bounds) it.bounds = bounds
            it.draw(canvas)
        }
        val w = bounds.width()
        val h = bounds.height()
        if (w <= 0 || h <= 0 || currentSettings.opacity <= 0) return
        if (shaderDirty || shaderWidth != w || shaderHeight != h) {
            rebuildShader(bounds)
        }
        canvas.drawRect(bounds, paint)
    }

    private fun rebuildShader(rect: Rect) {
        shaderWidth = rect.width()
        shaderHeight = rect.height()
        shaderDirty = false
        val w = shaderWidth.toFloat()
        val h = shaderHeight.toFloat()
        val cx = rect.left + w * 0.5f
        val cy = rect.top + h * 0.5f
        // 0 deg = vertical top-to-bottom (matches Figma linear gradient default),
        // rotating clockwise: 90 deg = left-to-right, 180 deg = bottom-to-top, 270 deg = right-to-left.
        val rad = Math.toRadians(currentSettings.angle.toDouble())
        val dx = sin(rad).toFloat()
        val dy = cos(rad).toFloat()
        val halfSpan = (abs(dx) * w + abs(dy) * h) * 0.5f
        val x0 = cx - dx * halfSpan
        val y0 = cy - dy * halfSpan
        val x1 = cx + dx * halfSpan
        val y1 = cy + dy * halfSpan

        var p0 = currentSettings.startPosition / 100f
        var p1 = currentSettings.endPosition / 100f
        var c0 = currentSettings.resolvedStartArgb()
        var c1 = currentSettings.resolvedEndArgb()
        if (p0 > p1) {
            val tmpP = p0
            p0 = p1
            p1 = tmpP
            val tmpC = c0
            c0 = c1
            c1 = tmpC
        } else if (p0 == p1) {
            if (p1 < 1f) p1 = (p1 + 0.0001f).coerceAtMost(1f)
            else p0 = (p0 - 0.0001f).coerceAtLeast(0f)
        }
        paint.shader = LinearGradient(
            x0,
            y0,
            x1,
            y1,
            intArrayOf(c0, c1),
            floatArrayOf(p0, p1),
            Shader.TileMode.CLAMP,
        )
    }

    override fun setAlpha(alpha: Int) {
        paint.alpha = alpha
        wrappedBackground?.alpha = alpha
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        paint.colorFilter = colorFilter
        wrappedBackground?.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
