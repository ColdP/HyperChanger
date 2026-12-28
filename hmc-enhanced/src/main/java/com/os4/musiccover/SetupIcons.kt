// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 Lewewe (HyperMusicCover-Enhanced, https://github.com/Lewewe/HyperMusicCover-Enhanced)
package com.os4.musiccover

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

/**
 * A setup page's header icon in a 24-unit box: an optional ring that fades in, then [parts]
 * pieces each drawn by [draw] at its own 0..1+ progress (springs overshoot past 1).
 */
internal class HeaderGlyph(val ring: Boolean, val parts: Int, val draw: DrawScope.(Int, Float, Color) -> Unit)

// HyperOS setup's ring: a 111/140 circle with a 9.7/140 stroke, here in a 24 viewport.
private const val RING_R = 9.51f
private const val STROKE = 1.66f

/** "#", the root shell's prompt: the uprights grow down from their tops, then the bars from the left. */
private val HASH = listOf(
    floatArrayOf(10.6f, 7.4f, 9.6f, 16.6f), floatArrayOf(14.4f, 7.4f, 13.4f, 16.6f),
    floatArrayOf(7.6f, 10.3f, 16.6f, 10.3f), floatArrayOf(7.4f, 13.7f, 16.4f, 13.7f),
)

internal val RootGlyph = HeaderGlyph(true, HASH.size) { i, v, tint ->
    if (v <= 0.01f) return@HeaderGlyph
    val u = size.width / 24f
    val (x0, y0, x1, y1) = HASH[i]
    // The overshoot stretches the stroke past its end, as terms.json's lines do, then settles.
    drawLine(tint.copy(alpha = (v * 3f).coerceIn(0f, 1f)), Offset(x0 * u, y0 * u),
        Offset((x0 + (x1 - x0) * v) * u, (y0 + (y1 - y0) * v) * u), STROKE * u, StrokeCap.Round)
}

/** LSPosed's own notification icon (Material "healing", Apache 2.0). */
private const val BANDS = "M17.73,12.02l3.98,-3.98c0.39,-0.39 0.39,-1.02 0,-1.41l-4.34,-4.34c-0.39,-0.39 -1.02,-0.39 -1.41,0l-3.98,3.98L8,2.29C7.8,2.1 7.55,2 7.29,2c-0.25,0 -0.51,0.1 -0.7,0.29L2.25,6.63c-0.39,0.39 -0.39,1.02 0,1.41l3.98,3.98L2.25,16c-0.39,0.39 -0.39,1.02 0,1.41l4.34,4.34c0.39,0.39 1.02,0.39 1.41,0l3.98,-3.98 3.98,3.98c0.2,0.2 0.45,0.29 0.71,0.29 0.26,0 0.51,-0.1 0.71,-0.29l4.34,-4.34c0.39,-0.39 0.39,-1.02 0,-1.41l-3.99,-3.98zM7.29,10.96L3.66,7.34l3.63,-3.63 3.62,3.62 -3.62,3.63zM16.66,20.34l-3.63,-3.62 3.63,-3.63 3.62,3.62 -3.62,3.63z"
private val Bands = PathParser().parsePathString(BANDS).toPath()
private val DOTS = listOf(12f to 10f, 10f to 12f, 12f to 14f, 14f to 12f)

/** The same as LSPosed's launcher icon has it, its four dots cut out. */
internal val LsposedIcon: ImageVector = ImageVector.Builder("lsposed", 24.dp, 24.dp, 24f, 24f).addPath(
    PathParser().parsePathString(BANDS + DOTS.joinToString("") { (x, y) -> "M${x - 0.9f},${y}a0.9,0.9 0 1,0 1.8,0a0.9,0.9 0 1,0 -1.8,0z" }).toNodes(),
    PathFillType.EvenOdd, fill = SolidColor(Color.White)).build()

/** The bands open out from the centre with a small overshoot, then the four dots pop in. */
internal val LsposedGlyph = HeaderGlyph(false, 1 + DOTS.size) { i, v, tint ->
    if (v <= 0.01f) return@HeaderGlyph
    val u = size.width / 24f
    val c = Offset(12f * u, 12f * u)
    if (i == 0) {
        val reveal = Path().apply { addOval(androidx.compose.ui.geometry.Rect(c, 13f * u * v.coerceAtMost(1f))) }
        clipPath(reveal) {
            scale(0.85f + 0.15f * v, c) { withTransform({ scale(u, u, Offset.Zero) }) { drawPath(Bands, tint) } }
        }
    } else {
        val (x, y) = DOTS[i - 1]
        drawCircle(tint, u * v.coerceAtLeast(0f), Offset(x * u, y * u))
    }
}

/**
 * HyperOS setup's header animation, redone: the ring fades in with the page, then
 * each part grows into place ~80ms after the last on a spring that overshoots ~13% and settles.
 */
@Composable
internal fun HeaderIcon(glyph: HeaderGlyph, tint: Color, modifier: Modifier = Modifier) {
    val ring = remember { Animatable(if (glyph.ring) 0f else 1f) }
    val parts = remember { List(glyph.parts) { Animatable(0f) } }
    LaunchedEffect(Unit) { ring.animateTo(1f, tween(200)) }
    parts.forEachIndexed { i, a ->
        LaunchedEffect(Unit) {
            delay(120L + 80L * i)
            a.animateTo(1f, spring(dampingRatio = 0.55f, stiffness = 130f))
        }
    }
    Canvas(modifier) {
        val u = size.width / 24f
        // The 111/140 is the ring's outer edge; measured 182px of a 70dp box on the 17 Pro.
        scale(0.93f) {
            if (glyph.ring) drawCircle(tint.copy(alpha = ring.value), RING_R * u, style = Stroke(STROKE * u))
            parts.forEachIndexed { i, a -> glyph.draw(this, i, a.value, tint) }
        }
    }
}
