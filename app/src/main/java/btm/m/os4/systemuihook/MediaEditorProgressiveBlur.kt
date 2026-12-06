// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.os4.systemuihook

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.RuntimeShader
import android.graphics.drawable.Drawable
import android.view.View
import kotlin.math.min
import kotlin.math.roundToInt

internal class MediaEditorProgressiveBlur(
    private val source: View,
    private val bottom: Boolean,
    private val backgroundColor: Int,
    private val fallback: Drawable?,
) : Drawable() {
    private val node = RenderNode("MediaEditor edge blur")
    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val crop = Rect()
    private val destination = RectF()
    private val sourcePosition = IntArray(2)
    private val hostPosition = IntArray(2)
    private var offsetX = 0
    private var offsetY = 0
    private var bitmap: Bitmap? = null
    private var generation = -1
    private var dirty = true
    private var failed = false

    fun update(host: View, photo: Bitmap?) {
        if (failed) return
        host.getLocationInWindow(hostPosition)
        source.getLocationInWindow(sourcePosition)
        val x = hostPosition[0] - sourcePosition[0]
        val y = hostPosition[1] - sourcePosition[1]
        val nextGeneration = photo?.generationId ?: -1
        if (bitmap !== photo || generation != nextGeneration || x != offsetX || y != offsetY ||
            (photo == null && source.isDirty)) {
            bitmap = photo
            generation = nextGeneration
            offsetX = x
            offsetY = y
            dirty = true
            invalidateSelf()
        }
    }

    override fun onBoundsChange(bounds: Rect) {
        dirty = true
    }

    override fun draw(canvas: Canvas) {
        if (!canvas.isHardwareAccelerated || failed || bounds.isEmpty) {
            drawFallback(canvas)
            return
        }
        if (dirty) {
            val recorded = runCatching { record() }.isSuccess
            if (!recorded) {
                failed = true
                drawFallback(canvas)
                return
            }
            dirty = false
        }
        val checkpoint = canvas.save()
        canvas.translate(bounds.left.toFloat(), bounds.top.toFloat())
        canvas.drawRenderNode(node)
        canvas.restoreToCount(checkpoint)
    }

    private fun record() {
        val width = bounds.width()
        val height = bounds.height()
        if (node.width != width || node.height != height) {
            node.setPosition(0, 0, width, height)
            val radius = min(source.resources.displayMetrics.density * 18f, height * .35f)
            val horizontal = effect(width, height, radius, 1f, 0f, false)
            val vertical = effect(width, height, radius, 0f, 1f, true)
            node.setRenderEffect(RenderEffect.createChainEffect(vertical, horizontal))
        }
        val recording = node.beginRecording(width, height)
        try {
            recording.drawColor(backgroundColor)
            val current = bitmap
            if (current != null && !current.isRecycled) {
                val densityScale = current.width.toFloat() / width
                val stripHeight = (height * densityScale).roundToInt().coerceIn(1, current.height)
                val top = if (bottom) current.height - stripHeight else 0
                crop.set(0, top, current.width, top + stripHeight)
                destination.set(0f, 0f, width.toFloat(), height.toFloat())
                recording.drawBitmap(current, crop, destination, bitmapPaint)
            } else {
                // A non-overlay toolbar can end exactly where its scroll content starts.
                // Sample the nearest viewport edge in that case, following the live list.
                val sampleY = (offsetY + bounds.top).coerceIn(0, (source.height - height).coerceAtLeast(0))
                recording.translate(-(offsetX + bounds.left).toFloat(), -sampleY.toFloat())
                source.draw(recording)
            }
        } finally {
            node.endRecording()
        }
    }

    private fun effect(
        width: Int, height: Int, radius: Float, axisX: Float, axisY: Float, fade: Boolean,
    ): RenderEffect {
        val shader = RuntimeShader(BLUR_SHADER)
        shader.setFloatUniform("size", width.toFloat(), height.toFloat())
        shader.setFloatUniform("axis", axisX, axisY)
        shader.setFloatUniform("radius", radius)
        shader.setFloatUniform("bottomEdge", if (bottom) 1f else 0f)
        shader.setFloatUniform("fade", if (fade) 1f else 0f)
        return RenderEffect.createRuntimeShaderEffect(shader, "source")
    }

    private fun drawFallback(canvas: Canvas) {
        fallback?.let {
            it.bounds = bounds
            it.draw(canvas)
        }
    }

    fun release() {
        bitmap = null
        node.discardDisplayList()
    }

    override fun setAlpha(alpha: Int) = Unit
    override fun setColorFilter(colorFilter: ColorFilter?) = Unit
    @Deprecated("Deprecated in Drawable")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    private companion object {
        const val BLUR_SHADER = """
            uniform shader source;
            uniform float2 size;
            uniform float2 axis;
            uniform float radius;
            uniform float bottomEdge;
            uniform float fade;

            half4 sampleAt(float2 p) {
                return source.eval(clamp(p, float2(0.5), size - float2(0.5)));
            }

            half4 main(float2 p) {
                float distance = mix(p.y, size.y - p.y, bottomEdge) / size.y;
                float strength = 1.0 - smoothstep(0.0, 1.0, distance);
                float2 step = axis * (radius * strength / 3.0);
                half4 color = sampleAt(p) * 0.227027;
                color += (sampleAt(p - step * 1.384615) + sampleAt(p + step * 1.384615)) * 0.316216;
                color += (sampleAt(p - step * 3.230769) + sampleAt(p + step * 3.230769)) * 0.070270;
                return color * half(1.0 - fade * smoothstep(0.68, 1.0, distance));
            }
        """
    }
}
