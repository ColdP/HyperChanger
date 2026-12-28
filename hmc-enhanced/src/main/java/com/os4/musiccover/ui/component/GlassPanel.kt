// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 Lewewe (HyperMusicCover-Enhanced, https://github.com/Lewewe/HyperMusicCover-Enhanced)
package com.os4.musiccover.ui.component

import androidx.compose.ui.graphics.Shape
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.ui.geometry.Offset
import top.yzc26623.hyperliquidglass.compose.liquidGlassBehind
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.positionInRoot
import com.os4.musiccover.ui.util.drawWindowPicture
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.dp
import com.os4.musiccover.ui.util.AppBackground
import com.os4.musiccover.ui.util.appBackground
import com.os4.musiccover.ui.util.pinnedPicture
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.theme.MiuixTheme

internal val AppCardRadius = 20.dp

/**
 * The app's plain card, in the style picked under Settings: miuix's card as it is, soft glass
 * (HyperOS 4's, with a lit rim), frosted glass or liquid glass. [glow] is the colour of an extension in the list,
 * from where its icon sits.
 */
@Composable
fun GlassPanel(modifier: Modifier = Modifier, glow: Color? = null, content: @Composable ColumnScope.() -> Unit) {
    val inside: @Composable ColumnScope.() -> Unit = {
        Column(Modifier.fillMaxWidth().then(if (glow == null) Modifier else Modifier.drawBehind {
            drawRect(Brush.radialGradient(listOf(glow.copy(alpha = .28f), Color.Transparent),
                center = Offset(42.dp.toPx(), 42.dp.toPx()), radius = 180.dp.toPx()))
        }), content = content)
    }
    appBackground() // loads the saved style along with the picture
    Card(modifier.cardGlass(), cornerRadius = AppCardRadius, colors = cardColors(), insideMargin = PaddingValues(0.dp), content = inside)
}

/** What the picked card style puts on a card, or on a button or tab row of [shape], after its outer padding. */
@Composable
fun Modifier.cardGlass(shape: Shape = RoundedCornerShape(AppCardRadius)): Modifier {
    appBackground()
    return when (AppBackground.cards) {
        AppBackground.CARDS_SOFT -> {
            // Light catching the glass: a rim and a sheen from the top left corner. White on either
            // theme, plus a faint dark edge on the light one, where white alone would not show.
            val light = MiuixTheme.colorScheme.surface.luminance() > .5f
            val rim = Brush.linearGradient(listOf(Color.White.copy(alpha = if (light) .5f else .16f),
                Color.White.copy(alpha = .02f), Color.White.copy(alpha = if (light) .3f else .08f)))
            val edge = if (light) Modifier.border(1.dp, Color.Black.copy(alpha = .07f), shape) else Modifier
            val behind = AppBackground.soft?.let { Modifier.pinnedPicture(it) } ?: Modifier
            then(edge).border(1.dp, rim, shape).clip(shape).then(behind).drawBehind {
                drawRect(Brush.linearGradient(0f to Color.White.copy(alpha = .07f), .45f to Color.White.copy(alpha = .01f),
                    1f to Color.White.copy(alpha = .03f)))
            }
        }
        // The nav bar's glass: what is behind it bends at the rim. Behind a card that is the picture.
        AppBackground.CARDS_LIQUID -> {
            val light = MiuixTheme.colorScheme.surface.luminance() > .5f
            val rim = Brush.linearGradient(listOf(Color.White.copy(alpha = if (light) .5f else .2f),
                Color.White.copy(alpha = .02f), Color.White.copy(alpha = if (light) .3f else .1f)))
            val picture = AppBackground.picture
            val glass = if (picture == null) clip(shape) else {
                val dim = AppBackground.dim / 100f
                val surface = MiuixTheme.colorScheme.surface
                val veil = if (surface.luminance() > .5f) surface.copy(alpha = .35f) else Color.Transparent
                GlassDebug.load(androidx.compose.ui.platform.LocalContext.current)
                clip(shape).liquidGlassBehind({
                    with(GlassDebug) { style(card, (shape as? CornerBasedShape)?.topStart?.toPx(size, this@liquidGlassBehind) ?: 0f) }
                }) { at -> drawWindowPicture(picture, at.positionInRoot(), at.findRootCoordinates().size, dim, veil) }
            }
            glass.border(1.dp, rim, shape)
        }
        // The blurred background picture behind the card. With no picture there is nothing to blur.
        AppBackground.CARDS_FROSTED -> AppBackground.frosted?.let { clip(shape).pinnedPicture(it) } ?: this
        else -> this
    }
}

/** [color] as the picked card style fills a card with it. */
@Composable
fun cardColors(color: Color = MiuixTheme.colorScheme.surfaceContainer) = CardDefaults.defaultColors(
    color = when {
        AppBackground.cards == AppBackground.CARDS_NORMAL -> color
        // On the bare light page a see-through white all but disappears into it.
        AppBackground.frosted == null && MiuixTheme.colorScheme.surface.luminance() > .5f -> color
        // Soft glass lets more of the picture through than frosted does.
        else -> color.copy(alpha = color.alpha * when {
            AppBackground.picture == null -> .6f
            AppBackground.cards == AppBackground.CARDS_SOFT -> .32f
            AppBackground.cards == AppBackground.CARDS_LIQUID -> .25f
            else -> .6f
        })
    },
)
