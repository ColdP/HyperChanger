// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 Lewewe (HyperMusicCover-Enhanced, https://github.com/Lewewe/HyperMusicCover-Enhanced)
package com.os4.musiccover

import android.graphics.RuntimeShader
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.ShaderBrush
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.cbrt
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/** Compose spring from HyperOS's (damping, response in seconds) pair. */
internal fun hyperSpring(damping: Float, response: Float) =
    spring<Float>(dampingRatio = damping, stiffness = (2 * PI / response).let { it * it }.toFloat())

internal val QuadOut = CubicBezierEasing(0.5f, 1f, 0.89f, 1f)

/**
 * The opening of the setup screen in the timings HyperOS setup uses: the screen opens from black
 * in a circle, a white ring sweeps out past the edges, and the lights start to drift.
 */
internal class GlowIntro(done: Boolean) {
    private val end = if (done) 1f else 0f
    val light = Animatable(end)
    val mask = Animatable(end)
    val maskAlpha = Animatable(end)
    val wave = Animatable(if (done) 1.2f else 0f)
    val waveAlpha = Animatable(0f)
    val centerY = Animatable(if (done) 0.5f else 0.4425f)

    suspend fun play() = coroutineScope {
        launch { light.animateTo(1f, hyperSpring(0.9f, 0.6f)) }
        launch { mask.animateTo(1f, tween(1000, easing = QuadOut)) }
        launch { maskAlpha.animateTo(1f, tween(850, easing = QuadOut)) }
        launch { delay(150); wave.animateTo(1.2f, tween(2000, easing = QuadOut)) }
        launch { delay(150); waveAlpha.animateTo(0.8f, tween(1800, easing = QuadOut)) }
        launch { delay(300); centerY.animateTo(0.5f, hyperSpring(0.9f, 0.9f)) }
    }
}

/**
 * The setup screen's moving background, drawn by this app alone. Its lights cycle through
 * violet, pink, orange, green and blue; the last page starts from blue ([tail]).
 */
@Composable
internal fun SetupGlow(intro: GlowIntro, modifier: Modifier = Modifier, tail: Boolean = false) {
    val shader = remember { RuntimeShader(GLOW) }
    val brush = remember { ShaderBrush(shader) }
    val lights = remember { FloatArray(16) }
    val colors = remember { LightColors(if (tail) PALETTES.drop(4) + PALETTES.dropLast(1) else PALETTES) }
    var time by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(Unit) {
        val start = withFrameNanos { it }
        while (true) withFrameNanos { time = (it - start) / 1e9f }
    }
    Spacer(modifier.fillMaxSize().drawBehind {
        val t = time
        placeLights(t, lights)
        for (i in 0 until 8) shader.setFloatUniform("uL$i", lights[2 * i], lights[2 * i + 1])
        colors.update(t)
        for (i in 0 until 8) colors.rgb(i, t) { r, g, b -> shader.setFloatUniform("uC$i", r, g, b) }
        // The colour field bends under 8 moving points, at 0.8x speed, as far as the lights are on.
        val bend = 0.8f * t
        val on = intro.light.value
        for (i in 0 until 8) {
            val a = MESH_SPEED[i] * bend + MESH_PHASE[i]
            shader.setFloatUniform("uD$i", MESH_OFF[2 * i] * cos(a) * on, MESH_OFF[2 * i + 1] * sin(a) * on)
        }
        // The edge flicker's clock runs 2..120s and back.
        val edge = 2f + (t % 236f).let { if (it > 118f) 236f - it else it }
        shader.setFloatUniform("uSize", size.width, size.height)
        shader.setFloatUniform("uTime", edge)
        shader.setFloatUniform("uMask", intro.mask.value, intro.maskAlpha.value.coerceIn(0f, 1f))
        shader.setFloatUniform("uWave", intro.wave.value, intro.waveAlpha.value)
        shader.setFloatUniform("uCenterY", intro.centerY.value)
        drawRect(brush)
    })
}

// Each light wanders on its own slow sine pair; the first four keep to the top, the rest to the bottom.
private val LIGHT_FREQ = floatArrayOf(
    0.31f, 0.27f, 0.23f, 0.37f, 0.41f, 0.19f, 0.29f, 0.33f,
    0.26f, 0.39f, 0.35f, 0.22f, 0.21f, 0.30f, 0.43f, 0.25f,
)
private val LIGHT_PHASE = floatArrayOf(
    0.4f, 2.1f, 1.3f, 5.0f, 3.7f, 0.9f, 5.6f, 2.8f,
    4.2f, 1.7f, 2.5f, 4.6f, 0.2f, 3.3f, 6.0f, 1.1f,
)

/** Light centres in (x - 0.5, 0.5 - y) space, pushed apart when closer than 0.5. */
private fun placeLights(t: Float, out: FloatArray) {
    for (i in 0 until 8) {
        val x = sin(t * LIGHT_FREQ[2 * i] + LIGHT_PHASE[2 * i])
        val y = sin(t * LIGHT_FREQ[2 * i + 1] + LIGHT_PHASE[2 * i + 1])
        out[2 * i] = 0.9f * 0.3f * x
        out[2 * i + 1] = 0.9f * if (i < 4) 0.22f * y + 0.35f else 0.1f * y - 0.31f
    }
    for (i in 0 until 8) for (j in i + 1 until 8) {
        val dx = out[2 * i] - out[2 * j]
        val dy = out[2 * i + 1] - out[2 * j + 1]
        val d = sqrt(dx * dx + dy * dy)
        if (d < 0.5f && d > 0.001f) {
            val k = (1f - d / 0.5f).let { it * it }
            out[2 * i] += dx * k; out[2 * i + 1] += dy * k
            out[2 * j] -= dx * k; out[2 * j + 1] -= dy * k
        }
    }
}

// Each palette is (most lights, lights 3 and 7).
private val PALETTES = listOf(
    0x998FEF to 0x98AAFA, 0xE58BA7 to 0xD5A2E6, 0xFFAD5B to 0xFFD2C6,
    0xA5DD63 to 0xECE071, 0x1284C6 to 0x49D0D0,
)

/**
 * Light colours. 3s in (on a clock running at 0.8x) and every 3s after, the lights move on to the
 * next palette, each over 3s from where it is, starting up to 2.1s apart. Blends run in OKLab.
 */
private class LightColors(private val palettes: List<Pair<Int, Int>>) {
    private val from = Array(8) { lab(target(0, it)) }
    private val to = Array(8) { from[it].copyOf() }
    private val start = FloatArray(8)
    private var index = 0
    // A fixed spread of start delays, 0..2.1s.
    private val delay = FloatArray(8) { ((it * 0.618034f + 0.31f) % 1f) * 0.7f * 3f }

    private fun target(p: Int, light: Int) = palettes[p].let { if (light % 4 == 3) it.second else it.first }

    fun update(t: Float) {
        val clock = 0.8f * t
        if (clock < 3f) return
        val next = ((clock - 3f) / 3f).toInt().plus(1) % palettes.size
        if (next == index) return
        index = next
        for (i in 0 until 8) {
            from[i] = now(i, t)
            to[i] = lab(target(next, i))
            start[i] = t + delay[i]
        }
    }

    private fun now(i: Int, t: Float): FloatArray {
        val k = ((t - start[i]) / 3f).coerceIn(0f, 1f)
        return FloatArray(3) { from[i][it] + (to[i][it] - from[i][it]) * k }
    }

    fun rgb(i: Int, t: Float, out: (Float, Float, Float) -> Unit) {
        val (l, a, b) = now(i, t)
        val l_ = l + 0.3963378f * a + 0.2158038f * b
        val m_ = l - 0.1055613f * a - 0.0638542f * b
        val s_ = l - 0.0894842f * a - 1.2914855f * b
        val (x, y, z) = Triple(l_ * l_ * l_, m_ * m_ * m_, s_ * s_ * s_)
        out(
            srgb(4.0767417f * x - 3.3077116f * y + 0.2309699f * z),
            srgb(-1.2684380f * x + 2.6097574f * y - 0.3413194f * z),
            srgb(-0.0041961f * x - 0.7034186f * y + 1.7076147f * z),
        )
    }

    private fun srgb(c: Float) = c.coerceIn(0f, 1f).let {
        if (it <= 0.0031308f) 12.92f * it else 1.055f * it.toDouble().pow(1 / 2.4).toFloat() - 0.055f
    }

    private fun lab(hex: Int): FloatArray {
        fun lin(v: Int) = (v / 255f).let { if (it <= 0.04045f) it / 12.92f else ((it + 0.055f) / 1.055f).toDouble().pow(2.4).toFloat() }
        val r = lin(hex shr 16 and 0xFF); val g = lin(hex shr 8 and 0xFF); val b = lin(hex and 0xFF)
        val l = cbrt(0.4122215f * r + 0.5363325f * g + 0.0514460f * b)
        val m = cbrt(0.2119035f * r + 0.6806995f * g + 0.1073970f * b)
        val s = cbrt(0.0883025f * r + 0.2817189f * g + 0.6299787f * b)
        return floatArrayOf(
            0.2104543f * l + 0.7936178f * m - 0.0040720f * s,
            1.9779985f * l - 2.4285922f * m + 0.4505937f * s,
            0.0259040f * l + 0.7827718f * m - 0.8086758f * s,
        )
    }
}

// The bending points: how far each swings (x, y), its speed and phase. Their rest spots are in GLOW.
private val MESH_OFF = floatArrayOf(0.10f, 0f, 0f, 0.09f, 0.15f, 0.14f, 0.13f, 0.13f, 0f, 0.09f, 0.10f, 0.09f, 0.08f, 0.10f, 0.10f, 0f)
private val MESH_SPEED = floatArrayOf(1f, 1f, 0.8f, 1f, 1f, -1f, 1f, 1f)
private val MESH_PHASE = floatArrayOf(1f, 4f, 5f, 6f, 8f, 9f, 10f, 13f)

private const val GLOW = """
uniform float2 uSize;
uniform float uTime;
uniform float2 uMask;
uniform float2 uWave;
uniform float uCenterY;
uniform float2 uL0; uniform float2 uL1; uniform float2 uL2; uniform float2 uL3;
uniform float2 uL4; uniform float2 uL5; uniform float2 uL6; uniform float2 uL7;
uniform float2 uD0; uniform float2 uD1; uniform float2 uD2; uniform float2 uD3;
uniform float2 uD4; uniform float2 uD5; uniform float2 uD6; uniform float2 uD7;

uniform float3 uC0; uniform float3 uC1; uniform float3 uC2; uniform float3 uC3;
uniform float3 uC4; uniform float3 uC5; uniform float3 uC6; uniform float3 uC7;

float3 lamp(float3 col, float2 p, float2 c, float3 tint) {
    return mix(col, tint, 1.0 - smoothstep(0.0, 1.0, length(c - p) * 2.0));
}

float2 bend(float2 uv, float2 rest, float2 d) {
    float2 q = uv - rest;
    return d * exp(-dot(q, q) / 0.045);
}

float3 field(float2 uv) {
    float2 p = float2(uv.x - 0.5, 0.5 - uv.y);
    float3 c = float3(0.949, 0.961, 0.984);
    c = lamp(c, p, uL0, uC0); c = lamp(c, p, uL1, uC1);
    c = lamp(c, p, uL2, uC2); c = lamp(c, p, uL3, uC3);
    c = lamp(c, p, uL4, uC4); c = lamp(c, p, uL5, uC5);
    c = lamp(c, p, uL6, uC6); c = lamp(c, p, uL7, uC7);
    return clamp(min(c, float3(1.0)) * 1.125, 0.0, 1.0);
}

float hash(float2 p) {
    float3 h = fract(float3(p.xyx) * 0.13);
    h += dot(h, h.yzx + 3.333);
    return fract((h.x + h.y) * h.z);
}

float smoothNoise(float2 p) {
    float2 i = floor(p);
    float2 f = fract(p);
    f = f * f * (3.0 - 2.0 * f);
    return mix(mix(hash(i), hash(i + float2(1.0, 0.0)), f.x),
               mix(hash(i + float2(0.0, 1.0)), hash(i + float2(1.0, 1.0)), f.x), f.y);
}

half4 main(float2 fc) {
    float2 uv = fc / uSize;
    float2 w = uv - bend(uv, float2(0.40, -0.03), uD0) - bend(uv, float2(-0.09, 0.26), uD1)
        - bend(uv, float2(0.33, 0.32), uD2) - bend(uv, float2(0.72, 0.36), uD3)
        - bend(uv, float2(-0.09, 0.50), uD4) - bend(uv, float2(0.33, 0.66), uD5)
        - bend(uv, float2(0.71, 0.65), uD6) - bend(uv, float2(0.29, 0.87), uD7);
    float3 col = field(w);

    // Sizes below are in a 0.3x pixel grid, as HyperOS setup draws them.
    float2 q = fc * 0.3;
    float2 res = uSize * 0.3;
    float2 ctr = float2(res.x * 0.5, uCenterY * res.y);
    float2 s = float2(1.0, 0.95);
    float dist = length((q - ctr) * s);
    float far = max(max(length(ctr * s), length((float2(res.x, 0.0) - ctr) * s)),
                    max(length((float2(0.0, res.y) - ctr) * s), length((res - ctr) * s)));

    // Opens from black in a soft circle.
    float u = mix(-far * 0.5, far, uMask.x);
    float mask = (1.0 - smoothstep(0.0, 1.0, (dist - u) / far)) * uMask.y;
    col *= mask;

    // A white ring sweeps outward, screen-blended.
    float r = uWave.x * length((float2(res.x, 0.0) - ctr) * s);
    float ringD = (dist - r) / 60.0;
    float ring = exp(-ringD * ringD) * uWave.y;
    col = 1.0 - (1.0 - ring) * (1.0 - col);

    // White along the edges, breathing with noise, and white toward the bottom.
    float inside = min(min(q.x, res.x - q.x), min(q.y, res.y - q.y)) / 100.0;
    float2 n = float2(uv.x, 1.0 - uv.y) * 0.9 + float2(uTime * 0.3, uTime * 0.21);
    float noise = smoothstep(0.0, 1.0, (0.5 * smoothNoise(n) + 0.25 * smoothNoise(n * 2.01)) * 1.333);
    float glow = clamp(exp(-inside * 3.0), 0.0, 1.0) * noise;
    glow = mix(glow, 1.0, 1.0 - smoothstep(0.0, 0.02, inside));
    glow = mix(1.0, glow, smoothstep(0.0, 0.8, 1.0 - uv.y));
    glow *= smoothstep(0.2, 0.75, dot(col, float3(0.2126, 0.7152, 0.0722)));
    col = mix(col, float3(1.0), glow * smoothstep(0.6, 1.0, mask));

    // A little grain so the wide, soft ramps do not band.
    float g = fract(52.9829 * fract(dot(fc, float2(0.06711, 0.00584))));
    return half4(half3(col + (g - 0.5) / 255.0), 1.0);
}
"""
