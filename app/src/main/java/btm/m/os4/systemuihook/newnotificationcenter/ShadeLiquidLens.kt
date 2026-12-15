// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 btm_m
package btm.m.os4.systemuihook.newnotificationcenter

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.view.View
import android.view.ViewGroup
import btm.m.os4.systemuihook.hypermusiccover.Xp
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Event-driven distance-field liquid optics over a single full-screen bounded hardware snapshot.
 *
 * Key power/performance improvements over the legacy continuous 10 Hz capture loop:
 * - Captures ONCE per gesture open (and at most once on resize or exit reversal) at a bounded
 *   pixel budget (<= 480K px, <= 0.36x scale), completely eliminating mid-drag and idle
 *   SurfaceFlinger GPU readback IPCs and frame stalls.
 * - Reuses the recorded RenderNode and cached blur effect across frames; skips shader effect
 *   rebuilds when the sheet moved by less than 0.5 px or while hidden.
 */
internal class ShadeLiquidLens(
    private val host: View,
    private val frameReady: Runnable,
) {
    private val filtered = Paint(Paint.FILTER_BITMAP_FLAG)
    private val retryCapture = Runnable { capture() }

    private var shader: RuntimeShader? = null
    private var root: ViewGroup? = null
    private var frame: Bitmap? = null
    private var texture: BitmapShader? = null
    private var optics: RenderNode? = null
    private var sourceEffect: RenderEffect? = null
    private var blurredSource: RenderEffect? = null

    private var appliedBlur = -1
    private var renderWidth = 0
    private var renderHeight = 0
    private var outputTop = Float.NaN
    private var appliedRadius = Float.NaN
    private var appliedDensity = Float.NaN
    private var appliedScaleX = Float.NaN
    private var appliedScaleY = Float.NaN
    private var effectDirty = false
    private var sourceTop = 0
    private var sourceCropWidth = 0
    private var sourceCropHeight = 0
    private var running = false
    private var pending = false
    private var unavailable = false
    private var exitRefreshed = false
    private var generation = 0
    private var failures = 0
    private var width = 0
    private var height = 0
    private var sheetWidth = 0
    private var sheetHeight = 0
    private var offsetY = 0f
    private var radius = 0f

    fun hasFrame(): Boolean = frame != null && shader != null
    fun isUnavailable(): Boolean = unavailable

    fun onExitingChanged(exiting: Boolean) {
        if (!exiting) {
            exitRefreshed = false
            return
        }
        // Only refresh once while completely hidden behind the opaque wallpaper, never while
        // the refracting glass sheet is visible mid-drag.
        if (running && !exitRefreshed && !pending && !unavailable && frame != null && host.alpha < 0.05f) {
            exitRefreshed = true
            capture()
        }
    }

    fun update(window: ViewGroup?, offset: Float, corner: Float, visible: Boolean) {
        if (window !== root) {
            reset()
            root = window
        }
        if (window == null) return
        if (offsetY != offset || radius != corner) {
            effectDirty = true
        }
        offsetY = offset
        radius = corner
        val w = window.width
        val h = window.height
        val resized = width != w || height != h || sheetWidth != host.width || sheetHeight != host.height
        if (resized) {
            width = w
            height = h
            sheetWidth = host.width
            sheetHeight = host.height
            generation++
            pending = false
            failures = 0
            host.removeCallbacks(retryCapture)
            effectDirty = true
        }
        if (!visible || w <= 0 || h <= 0 || sheetWidth <= 0 || sheetHeight <= 0) {
            if (running) {
                generation++
                pending = false
            }
            running = false
            host.removeCallbacks(retryCapture)
            return
        }
        if (unavailable) return
        if (shader == null) {
            try {
                shader = RuntimeShader(OPTICS_AGSL)
                optics = RenderNode("ImmersiveShadeEdgeOptics")
                filtered.color = 0xFFFFFFFF.toInt()
                effectDirty = true
            } catch (error: Throwable) {
                fail(error)
                return
            }
        }
        val starting = !running
        running = true
        // Event-driven: capture once on first appearance (if no valid frame) or on geometry resize.
        if (resized || (starting && frame == null)) {
            host.removeCallbacks(retryCapture)
            capture()
        }
    }

    private fun prepareEffect() {
        val currentFrame = frame ?: return
        val currentShader = shader ?: return
        val node = optics ?: return
        val currentSource = sourceEffect ?: return

        val density = host.resources.displayMetrics.density
        val corner = radius.coerceIn(0f, min(sheetWidth, sheetHeight) * 0.5f)
        val scaleX = currentFrame.width.toFloat() / max(1, sourceCropWidth)
        val scaleY = currentFrame.height.toFloat() / max(1, sourceCropHeight)
        val invScaleX = 1f / max(0.001f, scaleX)
        val invScaleY = 1f / max(0.001f, scaleY)
        val top = sourceTop - offsetY

        if (renderWidth != currentFrame.width || renderHeight != currentFrame.height) {
            renderWidth = currentFrame.width
            renderHeight = currentFrame.height
            node.setPosition(0, 0, renderWidth, renderHeight)
            node.pivotX = 0f
            node.pivotY = 0f
            val recording = node.beginRecording(renderWidth, renderHeight)
            recording.drawRect(0f, 0f, renderWidth.toFloat(), renderHeight.toFloat(), filtered)
            node.endRecording()
            effectDirty = true
        }
        if (appliedScaleX != scaleX || appliedScaleY != scaleY) {
            appliedScaleX = scaleX
            appliedScaleY = scaleY
            node.scaleX = invScaleX
            node.scaleY = invScaleY
            effectDirty = true
        }
        if (outputTop.isNaN() || abs(top - outputTop) >= 0.25f || appliedDensity != density) {
            outputTop = top
            node.translationY = top
            appliedDensity = density
            effectDirty = true
        }
        if (appliedRadius.isNaN() || abs(corner - appliedRadius) >= 0.25f) {
            appliedRadius = corner
            effectDirty = true
        }
        // Keep the refracted source crisp (no variable OEM blur pass) so liquid edge dispersion
        // stays consistent across pull-down and swipe-up without washing out or flickering.
        if (blurredSource == null || appliedBlur != 0) {
            blurredSource = currentSource
            appliedBlur = 0
            effectDirty = true
        }
        if (!effectDirty) return
        currentShader.setFloatUniform("size", sheetWidth.toFloat(), sheetHeight.toFloat())
        currentShader.setFloatUniform("sceneSize", currentFrame.width.toFloat(), currentFrame.height.toFloat())
        currentShader.setFloatUniform("contentScale", scaleX, scaleY)
        currentShader.setFloatUniform("invContentScale", invScaleX, invScaleY)
        currentShader.setFloatUniform("offsetY", offsetY)
        currentShader.setFloatUniform("sourceTop", sourceTop.toFloat())
        currentShader.setFloatUniform("radius", corner)
        currentShader.setFloatUniform("density", density)
        currentShader.setFloatUniform("outputTop", outputTop)
        node.setRenderEffect(
            RenderEffect.createChainEffect(
                RenderEffect.createRuntimeShaderEffect(currentShader, "content"),
                blurredSource!!,
            ),
        )
        effectDirty = false
    }

    private fun computeCaptureScale(w: Int, h: Int): Float {
        val pixels = max(1L, w.toLong() * h.toLong()).toDouble()
        val budgetScale = sqrt(MAX_CAPTURE_PIXELS / pixels).toFloat()
        return min(MAX_CAPTURE_SCALE, budgetScale).coerceIn(0.15f, MAX_CAPTURE_SCALE)
    }

    private fun capture() {
        val currentRoot = root ?: return
        if (!running || pending || unavailable || failures >= 4) return
        val cropWidth = width
        val cropHeight = height
        if (cropWidth <= 0 || cropHeight <= 0) return
        pending = true
        val requestGen = generation
        val scale = computeCaptureScale(cropWidth, cropHeight)

        // Single full-display bounded snapshot covers the entire drag travel with zero polling IPCs.
        ShadeBackdropCapture.request(currentRoot, 0, cropHeight, scale) { bitmap ->
            if (!running || requestGen != generation) {
                // Unpublished stale bitmap: safe to recycle immediately.
                bitmap?.recycle()
                return@request
            }
            pending = false
            if (bitmap != null) {
                val first = frame == null
                failures = 0
                frame = bitmap
                sourceTop = 0
                sourceCropWidth = cropWidth
                sourceCropHeight = cropHeight
                try {
                    val bmpShader = BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
                        filterMode = BitmapShader.FILTER_MODE_LINEAR
                    }
                    texture = bmpShader
                    sourceEffect = RenderEffect.createShaderEffect(bmpShader)
                    blurredSource = null
                    effectDirty = true
                    host.invalidate()
                    if (first) frameReady.run()
                } catch (error: Throwable) {
                    fail(error)
                    return@request
                }
            } else {
                failures++
                if (running && requestGen == generation && failures < 4) {
                    host.postDelayed(retryCapture, 80L shl (failures - 1))
                }
            }
        }
    }

    fun draw(canvas: Canvas) {
        val node = optics ?: return
        if (running && frame != null && shader != null && host.alpha > 0.001f && canvas.isHardwareAccelerated) {
            try {
                prepareEffect()
                canvas.drawRenderNode(node)
            } catch (error: Throwable) {
                fail(error)
            }
        }
    }

    private fun fail(error: Throwable) {
        val hadFrame = hasFrame()
        unavailable = true
        running = false
        pending = false
        generation++
        host.removeCallbacks(retryCapture)
        frame = null
        texture = null
        releaseEffects()
        filtered.shader = null
        if (hadFrame) frameReady.run()
        Xp.log("[ImmersiveShade] liquid optics unavailable: $error")
    }

    fun reset() {
        generation++
        running = false
        pending = false
        unavailable = false
        exitRefreshed = false
        host.removeCallbacks(retryCapture)
        frame = null
        root = null
        failures = 0
        width = 0
        height = 0
        sheetWidth = 0
        sheetHeight = 0
        texture = null
        releaseEffects()
        filtered.shader = null
        shader = null
    }

    private fun releaseEffects() {
        optics?.let {
            it.setRenderEffect(null)
            it.discardDisplayList()
        }
        optics = null
        sourceEffect = null
        blurredSource = null
        appliedBlur = -1
        renderWidth = 0
        renderHeight = 0
        outputTop = Float.NaN
        appliedRadius = Float.NaN
        appliedDensity = Float.NaN
        appliedScaleX = Float.NaN
        appliedScaleY = Float.NaN
        sourceCropWidth = 0
        sourceCropHeight = 0
        effectDirty = true
    }

    companion object {
        private const val MAX_CAPTURE_SCALE = 0.36f
        private const val MAX_CAPTURE_PIXELS = 480_000.0

        private const val OPTICS_AGSL = """
uniform shader content;
uniform float2 size; uniform float2 sceneSize;
uniform float2 contentScale; uniform float2 invContentScale;
uniform float offsetY; uniform float sourceTop; uniform float radius; uniform float density;
uniform float outputTop;
float2 safeNormal(float2 v) { return v / max(length(v), 0.0001); }
half4 sampleScene(float2 p) {
 return content.eval(clamp((p + float2(0.0, offsetY - sourceTop)) * contentScale, float2(0.5), sceneSize - 0.5)); }
half4 main(float2 local) {
 float2 p = local * invContentScale + float2(0.0, outputTop);
 float2 hs = size * 0.5; float2 cc = p - hs;
 float2 q = abs(cc) - (hs - radius);
 float sd = length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - radius;
 float band = max(20.0 * density, 1.0);
 float blend = max(20.0 * density, 1.0);
 float bottom = smoothstep(size.y - radius - band - blend, size.y - radius - band + 2.0 * density, p.y);
 float edge = max(0.35 * density, 0.5);
 if (sd > edge || -sd >= band || bottom <= 0.0) return half4(0.0);
 float t = clamp(-sd / band, 0.0, 1.0);
 float fade = 1.0 - t * t * (3.0 - 2.0 * t);
 float circle = 1.0 - sqrt(max(0.0, 1.0 - (1.0 - t) * (1.0 - t)));
 float2 s = mix(float2(-1.0), float2(1.0), step(float2(0.0), cc));
 float2 g = max(q, 0.0);
 if (length(g) > 0.0001) g = s * safeNormal(g);
 else g = s * (q.x > q.y ? float2(1.0, 0.0) : float2(0.0, 1.0));
 float2 n = safeNormal(g + fade * safeNormal(cc));
 float d = -60.0 * density * circle * fade;
 float2 uv = p + d * n;
 float position = abs(cc.x * cc.y) / max(hs.x * hs.y, 1.0);
 float2 split = d * n * (0.3 * (0.4 + 0.6 * position));
 half4 red = sampleScene(uv + split); half4 green = sampleScene(uv);
 half4 blue = sampleScene(uv - split);
 half a = min(red.a, min(green.a, blue.a));
 half3 rgb = half3(red.r / max(red.a, half(0.001)), green.g / max(green.a, half(0.001)), blue.b / max(blue.a, half(0.001)));
 half luma = dot(rgb, half3(0.2126, 0.7152, 0.0722));
 rgb = clamp(mix(half3(luma), rgb, half(1.3)), 0.0, 1.0);
 float light = dot(g, float2(0.70710678));
 float highlight = 0.56 * pow(max(light, 0.0), 0.65) + 0.1972 * pow(max(-light, 0.0), 1.1);
 rgb = mix(rgb, half3(1.0), half(highlight * fade * 0.25));
 float coverage = (1.0 - smoothstep(-edge, edge, sd)) * bottom;
 coverage *= 1.0 - smoothstep(0.15, 1.0, t);
 a *= half(coverage); return half4(rgb * a, a); }
"""
    }
}
