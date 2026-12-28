package io.github.amadeusssssss.hypertransit.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

/**
 * Pure Compose Canvas hero animation illustrating the v7 Super Island lifecycle (metro-first):
 * Stage 0: Metro waiting -> Stage 1: Metro riding & track advance -> Stage 2: Bus riding (Option C icon).
 */
@Composable
fun TransitHeroAnimation(modifier: Modifier = Modifier) {
    val dark = isSystemInDarkTheme()
    val measurer = rememberTextMeasurer()
    var stage by remember { mutableIntStateOf(0) }
    val morph = remember { Animatable(0f) }
    val progress = remember { Animatable(0.24f) }

    val morphSpring = remember { spring<Float>(dampingRatio = 0.84f, stiffness = 280f) }
    val slideEase = remember { CubicBezierEasing(0.4f, 0f, 0.2f, 1f) }

    LaunchedEffect(Unit) {
        while (true) {
            // Stage 0: Metro waiting
            stage = 0
            morph.snapTo(0f)
            delay(1000)
            morph.animateTo(1f, morphSpring)
            delay(1700)
            morph.animateTo(0f, morphSpring)
            delay(650)

            // Stage 1: Metro riding with progress advance
            stage = 1
            progress.snapTo(0.22f)
            delay(850)
            morph.animateTo(1f, morphSpring)
            progress.animateTo(0.50f, tween(1600, easing = slideEase))
            delay(550)
            morph.animateTo(0f, morphSpring)
            delay(650)

            // Stage 2: Bus riding after metro transfer (Option C icon + dimmed past metro track)
            stage = 2
            progress.snapTo(0.68f)
            delay(850)
            morph.animateTo(1f, morphSpring)
            progress.animateTo(0.86f, tween(1500, easing = slideEase))
            delay(600)
            morph.animateTo(0f, morphSpring)
            delay(850)
        }
    }

    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(186.dp)
            .clipToBounds(),
    ) {
        val m = morph.value.coerceIn(0f, 1f)
        val p = progress.value.coerceIn(0f, 1f)
        drawHeroScene(stage = stage, morph = m, progress = p, dark = dark, measurer = measurer)
    }
}

private fun DrawScope.drawHeroScene(
    stage: Int,
    morph: Float,
    progress: Float,
    dark: Boolean,
    measurer: TextMeasurer,
) {
    val w = size.width
    val h = size.height

    val frameBg = if (dark) {
        Brush.verticalGradient(listOf(Color(0xFF141B29), Color(0xFF10141E)))
    } else {
        Brush.verticalGradient(listOf(Color(0xFFE7EFFD), Color(0xFFF3F6FC)))
    }
    drawRect(brush = frameBg)

    val pillW = (w * 0.56f).coerceAtMost(236.dp.toPx())
    val pillH = 30.dp.toPx()
    val cardW = (w * 0.88f).coerceAtMost(356.dp.toPx())
    val cardH = 122.dp.toPx()

    val boxW = lerpF(pillW, cardW, morph)
    val boxH = lerpF(pillH, cardH, morph)
    val boxX = (w - boxW) / 2f
    val boxY = lerpF(20.dp.toPx(), 16.dp.toPx(), morph)
    val radius = lerpF(pillH / 2f, 24.dp.toPx(), morph)

    val islandFill = if (dark) Color(0xFF0A0C10) else Color(0xFF14171F)
    val cardFill = if (dark) Color(0xFF1E222B) else Color(0xFF232732)
    val surface = Color(
        red = lerpF(islandFill.red, cardFill.red, morph),
        green = lerpF(islandFill.green, cardFill.green, morph),
        blue = lerpF(islandFill.blue, cardFill.blue, morph),
        alpha = 1f,
    )

    drawRoundRect(
        color = Color.Black.copy(alpha = lerpF(0.14f, 0.24f, morph)),
        topLeft = Offset(boxX, boxY + 4.dp.toPx()),
        size = Size(boxW, boxH),
        cornerRadius = CornerRadius(radius, radius),
    )

    val cardPath = Path().apply {
        addRoundRect(RoundRect(boxX, boxY, boxX + boxW, boxY + boxH, CornerRadius(radius, radius)))
    }
    drawPath(cardPath, color = surface)

    clipPath(cardPath) {
        val pillAlpha = (1f - morph * 2.2f).coerceIn(0f, 1f)
        val cardAlpha = ((morph - 0.32f) * 1.6f).coerceIn(0f, 1f)

        if (pillAlpha > 0.02f) {
            drawPillContents(boxX, boxY, boxW, boxH, stage, pillAlpha, measurer)
        }
        if (cardAlpha > 0.02f) {
            drawExpandedContents(boxX, boxY, boxW, boxH, stage, progress, cardAlpha, measurer)
        }
    }

    val camAlpha = (1f - morph * 2.5f).coerceIn(0f, 1f)
    if (camAlpha > 0.05f) {
        drawCircle(
            color = Color(0xFF050608).copy(alpha = camAlpha),
            radius = 5.5.dp.toPx(),
            center = Offset(w / 2f, boxY + pillH / 2f),
        )
    }

    val dotY = h - 14.dp.toPx()
    val dotGap = 14.dp.toPx()
    val startDotX = w / 2f - dotGap
    for (i in 0..2) {
        val active = i == stage
        drawCircle(
            color = if (active) Color(0xFF246BFF) else (if (dark) Color(0x40FFFFFF) else Color(0x380F172A)),
            radius = if (active) 3.5.dp.toPx() else 2.4.dp.toPx(),
            center = Offset(startDotX + i * dotGap, dotY),
        )
    }
}

private fun DrawScope.drawPillContents(
    x: Float,
    y: Float,
    w: Float,
    h: Float,
    stage: Int,
    alpha: Float,
    measurer: TextMeasurer,
) {
    val cy = y + h / 2f
    val pad = 8.dp.toPx()
    val iconSz = 19.dp.toPx()
    val iconX = x + pad
    val iconY = cy - iconSz / 2f

    when (stage) {
        0 -> {
            // Metro Line 2 waiting chip
            val r = iconSz / 2f
            val icx = iconX + r
            drawCircle(Color(0xFF0065B3).copy(alpha = alpha), r, Offset(icx, cy))
            val num = measurer.measure(
                "2",
                TextStyle(fontSize = 10.sp, fontWeight = FontWeight.Bold, color = Color.White.copy(alpha = alpha)),
            )
            drawText(num, topLeft = Offset(icx - num.size.width / 2f, cy - num.size.height / 2f))
            drawPillPair(iconX + iconSz + 6.dp.toPx(), x + w - pad, cy, "3分钟", "往市民中心", alpha, measurer)
        }
        1 -> {
            // Streamlined Metro circle icon (matching AmapTransitFocus)
            val s = iconSz / 20f
            val metroBg = Color(0xFF0065B3).copy(alpha = alpha)
            val whiteInk = Color.White.copy(alpha = alpha)
            drawCircle(metroBg, iconSz / 2f, Offset(iconX + iconSz / 2f, cy))
            // Pantograph bar
            drawRoundRect(whiteInk, Offset(iconX + 7.8f * s, iconY + 2.7f * s), Size(4.4f * s, 1.1f * s), CornerRadius(0.55f * s))
            // Body
            drawRoundRect(whiteInk, Offset(iconX + 5.4f * s, iconY + 4.3f * s), Size(9.2f * s, 10.3f * s), CornerRadius(2.8f * s))
            // Windshield + headlights
            drawRoundRect(metroBg, Offset(iconX + 6.6f * s, iconY + 5.6f * s), Size(6.8f * s, 4.4f * s), CornerRadius(1.5f * s))
            drawCircle(metroBg, 0.85f * s, Offset(iconX + 7.6f * s, iconY + 12.4f * s))
            drawCircle(metroBg, 0.85f * s, Offset(iconX + 12.4f * s, iconY + 12.4f * s))
            // Splayed rails
            drawLine(whiteInk, Offset(iconX + 7.8f * s, iconY + 15.0f * s), Offset(iconX + 5.9f * s, iconY + 17.5f * s), strokeWidth = 1.35f * s, cap = StrokeCap.Round)
            drawLine(whiteInk, Offset(iconX + 12.2f * s, iconY + 15.0f * s), Offset(iconX + 14.1f * s, iconY + 17.5f * s), strokeWidth = 1.35f * s, cap = StrokeCap.Round)
            drawPillPair(iconX + iconSz + 6.dp.toPx(), x + w - pad, cy, "下一站", "中心广场", alpha, measurer)
        }
        else -> {
            // Bus Option C circle icon (matching AmapTransitFocus)
            val s = iconSz / 20f
            val softWhite = Color(0xFFEDF2FA).copy(alpha = alpha)
            val busBlue = Color(0xFF246BFF).copy(alpha = alpha)
            drawCircle(softWhite, iconSz / 2f, Offset(iconX + iconSz / 2f, cy))
            // Body, mirrors, wheels
            drawRoundRect(busBlue, Offset(iconX + 4.6f * s, iconY + 4.0f * s), Size(10.8f * s, 10.8f * s), CornerRadius(2.2f * s))
            drawRoundRect(busBlue, Offset(iconX + 3.3f * s, iconY + 6.2f * s), Size(1.2f * s, 2.8f * s), CornerRadius(0.5f * s))
            drawRoundRect(busBlue, Offset(iconX + 15.5f * s, iconY + 6.2f * s), Size(1.2f * s, 2.8f * s), CornerRadius(0.5f * s))
            drawRoundRect(busBlue, Offset(iconX + 5.8f * s, iconY + 14.2f * s), Size(1.8f * s, 2.3f * s), CornerRadius(0.7f * s))
            drawRoundRect(busBlue, Offset(iconX + 12.4f * s, iconY + 14.2f * s), Size(1.8f * s, 2.3f * s), CornerRadius(0.7f * s))
            // Windshield + headlights
            drawRoundRect(softWhite, Offset(iconX + 5.7f * s, iconY + 5.2f * s), Size(8.6f * s, 4.9f * s), CornerRadius(1.1f * s))
            drawCircle(softWhite, 0.95f * s, Offset(iconX + 6.8f * s, iconY + 12.6f * s))
            drawCircle(softWhite, 0.95f * s, Offset(iconX + 13.2f * s, iconY + 12.6f * s))
            drawPillPair(iconX + iconSz + 6.dp.toPx(), x + w - pad, cy, "下一站", "科技大道", alpha, measurer)
        }
    }
}

private fun DrawScope.drawPillPair(
    leftX: Float,
    rightEdge: Float,
    cy: Float,
    leftText: String,
    rightText: String,
    alpha: Float,
    measurer: TextMeasurer,
) {
    val style = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.Medium, color = Color.White.copy(alpha = alpha))
    val l = measurer.measure(leftText, style)
    val r = measurer.measure(rightText, style)
    drawText(l, topLeft = Offset(leftX, cy - l.size.height / 2f))
    drawText(r, topLeft = Offset(rightEdge - r.size.width, cy - r.size.height / 2f))
}

private fun DrawScope.drawExpandedContents(
    x: Float,
    y: Float,
    w: Float,
    h: Float,
    stage: Int,
    progress: Float,
    alpha: Float,
    measurer: TextMeasurer,
) {
    val pad = 16.dp.toPx()
    val badgeSz = 44.dp.toPx()
    val badgeX = x + pad
    val badgeY = y + 16.dp.toPx()

    if (stage < 2) {
        // Metro Line 2 squircle badge
        drawRoundRect(
            color = Color(0xFF0065B3).copy(alpha = alpha),
            topLeft = Offset(badgeX, badgeY),
            size = Size(badgeSz, badgeSz),
            cornerRadius = CornerRadius(12.dp.toPx()),
        )
        val label = measurer.measure(
            "2",
            TextStyle(fontSize = 19.sp, fontWeight = FontWeight.Bold, color = Color.White.copy(alpha = alpha)),
        )
        drawText(
            label,
            topLeft = Offset(badgeX + (badgeSz - label.size.width) / 2f, badgeY + (badgeSz - label.size.height) / 2f),
        )
    } else {
        // Bus 102 squircle badge (soft white + bottom blue band)
        val badgePath = Path().apply {
            addRoundRect(RoundRect(badgeX, badgeY, badgeX + badgeSz, badgeY + badgeSz, CornerRadius(12.dp.toPx())))
        }
        val bandH = 5.dp.toPx()
        clipPath(badgePath) {
            drawRect(Color(0xFFEDF2FA).copy(alpha = alpha), Offset(badgeX, badgeY), Size(badgeSz, badgeSz))
            drawRect(Color(0xFF246BFF).copy(alpha = alpha), Offset(badgeX, badgeY + badgeSz - bandH), Size(badgeSz, bandH))
        }
        val label = measurer.measure(
            "102",
            TextStyle(fontSize = 15.sp, fontWeight = FontWeight.Bold, color = Color(0xFF153263).copy(alpha = alpha)),
        )
        drawText(
            label,
            topLeft = Offset(badgeX + (badgeSz - label.size.width) / 2f, badgeY + (badgeSz - bandH - label.size.height) / 2f),
        )
    }

    val textX = badgeX + badgeSz + 12.dp.toPx()
    val titleStr = when (stage) {
        0 -> "青松站(A口)"
        1 -> "下一站 中心广场"
        else -> "下一站 科技大道"
    }
    val subStr = when (stage) {
        0 -> "往市民中心 · 3分钟 · 距2站"
        1 -> "4站后 市民中心换乘 102路"
        else -> "2站后 高新南站下车"
    }
    val etaStr = if (stage == 0) "14:28到达" else "14:46到达"

    val titleRes = measurer.measure(
        titleStr,
        TextStyle(fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = Color.White.copy(alpha = alpha)),
    )
    val subRes = measurer.measure(
        subStr,
        TextStyle(fontSize = 11.5.sp, color = Color.White.copy(alpha = 0.72f * alpha)),
    )
    val etaRes = measurer.measure(
        etaStr,
        TextStyle(fontSize = 11.5.sp, color = Color.White.copy(alpha = 0.56f * alpha)),
    )

    drawText(titleRes, topLeft = Offset(textX, badgeY + 2.dp.toPx()))
    drawText(subRes, topLeft = Offset(textX, badgeY + 24.dp.toPx()))
    drawText(etaRes, topLeft = Offset(x + w - pad - etaRes.size.width, badgeY + 4.dp.toPx()))

    // Multi-segment proportional track (Metro Line 2 + Bus 102)
    val barY = y + h - 22.dp.toPx()
    val barX = x + pad
    val barW = w - pad * 2f
    val barH = 7.dp.toPx()
    val gap = 6.dp.toPx()
    val seg1W = (barW - gap) * 0.56f
    val seg2X = barX + seg1W + gap
    val seg2W = barW - seg1W - gap

    // Unridden slots
    drawRoundRect(Color.White.copy(alpha = 0.14f * alpha), Offset(barX, barY), Size(seg1W, barH), CornerRadius(barH / 2f))
    drawRoundRect(Color.White.copy(alpha = 0.14f * alpha), Offset(seg2X, barY), Size(seg2W, barH), CornerRadius(barH / 2f))

    val thumbX: Float
    val thumbStroke: Color
    if (stage < 2) {
        val seg1Ratio = (progress / 0.56f).coerceIn(0f, 1f)
        val fillW = (seg1W * seg1Ratio).coerceAtLeast(barH)
        drawRoundRect(Color(0xFF0065B3).copy(alpha = alpha), Offset(barX, barY), Size(fillW, barH), CornerRadius(barH / 2f))
        // Upcoming junction anchor
        drawCircle(Color.White.copy(alpha = 0.75f * alpha), 2.5.dp.toPx(), Offset(barX + seg1W + gap / 2f, barY + barH / 2f))
        thumbX = barX + fillW
        thumbStroke = Color(0xFF0065B3)
    } else {
        // Completed metro segment dimmed to 45%
        drawRoundRect(Color(0xFF0065B3).copy(alpha = 0.45f * alpha), Offset(barX, barY), Size(seg1W, barH), CornerRadius(barH / 2f))
        // Active bus segment highlighted
        val seg2Ratio = ((progress - 0.56f) / 0.44f).coerceIn(0f, 1f)
        val fill2W = (seg2W * seg2Ratio).coerceAtLeast(barH)
        drawRoundRect(Color(0xFFEDF2FA).copy(alpha = alpha), Offset(seg2X, barY), Size(fill2W, barH), CornerRadius(barH / 2f))
        // Passed junction dimmed
        drawCircle(Color.White.copy(alpha = 0.40f * alpha), 2.2.dp.toPx(), Offset(barX + seg1W + gap / 2f, barY + barH / 2f))
        thumbX = seg2X + fill2W
        thumbStroke = Color(0xFF246BFF)
    }

    drawCircle(Color.White.copy(alpha = alpha), 5.8.dp.toPx(), Offset(thumbX, barY + barH / 2f))
    drawCircle(thumbStroke.copy(alpha = alpha), 3.1.dp.toPx(), Offset(thumbX, barY + barH / 2f))
}

private fun lerpF(a: Float, b: Float, t: Float): Float = a + (b - a) * t
