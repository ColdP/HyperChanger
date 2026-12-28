/*
 * Adapted from HyperNavBar (https://github.com/HyperNavBar/HyperNavBar),
 * licensed under the Apache License, Version 2.0.
 *
 * Changes in HyperMusicCover: package renamed, project links and strings replaced,
 * and the pieces this project does not use removed.
 */
// Copyright 2026, compose-miuix-ui contributors
// SPDX-License-Identifier: Apache-2.0

package com.os4.musiccover.ui.component.liquid

// Adapted from Kyant0/AndroidLiquidGlass — https://github.com/Kyant0/AndroidLiquidGlass (Apache 2.0).

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.EaseOut
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Alignment.Companion.CenterHorizontally
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.innerShadow
import androidx.compose.ui.graphics.drawscope.DrawScope
import com.os4.musiccover.ui.component.GlassDebug
import top.yzc26623.hyperliquidglass.compose.GlassBackdropState
import top.yzc26623.hyperliquidglass.compose.glassBackdrop
import top.yzc26623.hyperliquidglass.compose.liquidGlass
import top.yzc26623.hyperliquidglass.compose.rememberGlassBackdrop
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.requiredHeight
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.lerp
import com.os4.musiccover.ui.component.animation.DampedDragAnimation
import com.os4.musiccover.ui.component.animation.InteractiveHighlight
import com.os4.musiccover.ui.util.isInDarkTheme
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.NavigationItem
import top.yukonga.miuix.kmp.material.EdgeLightSource
import top.yukonga.miuix.kmp.material.EdgePeak
import top.yukonga.miuix.kmp.material.EdgeStroke
import top.yukonga.miuix.kmp.material.edgeStroke
import top.yukonga.miuix.kmp.material.sensor.rememberDeviceTilt
import top.yukonga.miuix.kmp.theme.LocalContentColor
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.Platform
import top.yukonga.miuix.kmp.utils.platform
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sign
import kotlin.math.sin
import kotlin.math.sqrt
import top.yukonga.miuix.kmp.basic.Text as LazyText

private val LocalIosTabScale = staticCompositionLocalOf { { 1f } }

// The old BloomStroke highlight, carried over to miuix-material's EdgeStroke one field for one.
private val iosIndicatorSpecular: EdgeStroke = EdgeStroke(
    width = 1.dp,
    bevel = 2.0.dp,
    color = Color.White.copy(alpha = 0.12f),
    primary = EdgeLightSource(0.5f, -0.3f, -0.05f, Color.White, intensity = 1f),
    secondary = EdgeLightSource(0.5f, 0.8f, -0.5f, Color.White, intensity = 0.4f),
    peak = EdgePeak.Dual,
)

// Mirrors the old HighlightStyle.kt's LIGHT_REF — keep in sync.
private const val LIGHT_REF_X = 0.5f
private const val LIGHT_REF_Y = 0.7f
private const val GRAVITY_DIR_THRESHOLD_SQ = 0.01f // |g_xy| > 0.1, ≈ 6° tilt

/** Tracks gravity for a `dualPeak` highlight's primary light, with an extra UV-clockwise offset on top. */
@Composable
private fun rememberGravityRotatedHighlight(
    base: EdgeStroke,
    extraDegrees: Float = 0f,
): EdgeStroke {
    val tilt by rememberDeviceTilt()
    val rotatedPrimary = remember(tilt, base.primary, extraDegrees) {
        val basePrimary = base.primary
        val gx = tilt.gravityX
        val gy = tilt.gravityY
        val gMagSq = gx * gx + gy * gy
        val (lx0, ly0) = if (gMagSq > GRAVITY_DIR_THRESHOLD_SQ) {
            val invMag = 1f / sqrt(gMagSq)
            (gx * invMag) to (gy * invMag)
        } else {
            0f to -1f
        }
        val rad = extraDegrees * PI / 180.0
        val c = cos(rad).toFloat()
        val s = sin(rad).toFloat()
        val lx = c * lx0 - s * ly0
        val ly = s * lx0 + c * ly0
        basePrimary.copy(x = LIGHT_REF_X + lx, y = LIGHT_REF_Y + ly)
    }
    return remember(base, rotatedPrimary) { base.copy(primary = rotatedPrimary) }
}

@Composable
internal fun IosLiquidGlassNavigationBar(
    items: List<NavigationItem>,
    selectedIndex: Int,
    onItemClick: (Int) -> Unit,
    backdrop: GlassBackdropState?,
    isBlurActive: Boolean,
    modifier: Modifier = Modifier,
    badge: (Int) -> (@Composable () -> Unit)? = { null },
    // Stood on its side for a landscape tablet's side rail: tabs top to bottom, drag along y.
    vertical: Boolean = false,
) {
    GlassDebug.load(androidx.compose.ui.platform.LocalContext.current)
    val isDark = isInDarkTheme()
    fun along(o: Offset) = if (vertical) o.y else o.x
    val pillShape = remember { CircleShape }
    val accentColor = MiuixTheme.colorScheme.primary
    val tabContentColor = MiuixTheme.colorScheme.onSurface
    val surfaceContainer = MiuixTheme.colorScheme.surfaceContainer
    val containerColor = if (isBlurActive) surfaceContainer.copy(alpha = 0.4f) else surfaceContainer

    val tabsBackdrop = rememberGlassBackdrop()
    val density = LocalDensity.current
    val isLtr = vertical || LocalLayoutDirection.current == LayoutDirection.Ltr
    val animationScope = rememberCoroutineScope()
    val tabsCount = items.size

    var tabWidthPx by remember { mutableFloatStateOf(0f) }
    var totalWidthPx by remember { mutableFloatStateOf(0f) }

    val offsetAnimation = remember { Animatable(0f) }
    val rubberBandPx = with(density) { 4.dp.toPx() }
    val panelOffset by remember(rubberBandPx) {
        derivedStateOf {
            if (totalWidthPx == 0f) {
                0f
            } else {
                val fraction = (offsetAnimation.value / totalWidthPx).coerceIn(-1f, 1f)
                rubberBandPx * fraction.sign * EaseOut.transform(abs(fraction))
            }
        }
    }

    var currentIndex by remember { mutableIntStateOf(selectedIndex) }
    val onItemClickUpdated by rememberUpdatedState(onItemClick)

    class DampedDragHolder {
        var instance: DampedDragAnimation? = null
        var dragValue = 0f
    }

    val holder = remember { DampedDragHolder() }

    val dampedDrag = remember(animationScope, tabsCount, density, isLtr) {
        DampedDragAnimation(
            animationScope = animationScope,
            initialValue = selectedIndex.toFloat(),
            valueRange = 0f..(tabsCount - 1).toFloat(),
            visibilityThreshold = 0.001f,
            initialScale = 1f,
            pressedScale = 78f / 56f,
            // The whole bar takes the gesture: pressing any tab brings the indicator to the
            // finger, which it then follows.
            canDrag = { offset -> tabWidthPx > 0f && along(offset) in 0f..totalWidthPx },
            onDragStarted = { down ->
                if (tabWidthPx > 0f) {
                    val start = if (isLtr) along(down) else totalWidthPx - along(down)
                    val pad = with(density) { 4.dp.toPx() }
                    holder.dragValue = ((start - pad) / tabWidthPx - 0.5f)
                        .coerceIn(0f, (tabsCount - 1).toFloat())
                    updateValue(holder.dragValue)
                }
            },
            onDragStopped = {
                val targetIndex = holder.dragValue.roundToInt().coerceIn(0, tabsCount - 1)
                if (currentIndex != targetIndex) {
                    currentIndex = targetIndex
                    onItemClickUpdated(targetIndex)
                } else {
                    animateToValue(targetIndex.toFloat())
                }
                animationScope.launch {
                    offsetAnimation.animateTo(0f, spring(1f, 300f, 0.5f))
                }
            },
            onDrag = { _, dragAmount ->
                if (tabWidthPx > 0f && dragAmount != Offset.Zero) {
                    holder.dragValue = (holder.dragValue + along(dragAmount) / tabWidthPx * if (isLtr) 1f else -1f)
                        .coerceIn(0f, (tabsCount - 1).toFloat())
                    updateValue(holder.dragValue)
                    animationScope.launch {
                        offsetAnimation.snapTo(offsetAnimation.value + along(dragAmount))
                    }
                }
            },
        ).also { holder.instance = it }
    }

    LaunchedEffect(selectedIndex) {
        if (currentIndex != selectedIndex) currentIndex = selectedIndex
    }
    LaunchedEffect(dampedDrag) {
        snapshotFlow { currentIndex }.drop(1).collectLatest { index ->
            dampedDrag.animateToValue(index.toFloat())
        }
    }

    val interactiveHighlight = remember(animationScope, isLtr) {
        InteractiveHighlight(
            animationScope = animationScope,
            position = { layerSize, _ ->
                if (vertical) Offset(
                    x = layerSize.width / 2f,
                    y = (dampedDrag.value + 0.5f) * tabWidthPx + panelOffset,
                ) else Offset(
                    x = if (isLtr) {
                        (dampedDrag.value + 0.5f) * tabWidthPx + panelOffset
                    } else {
                        layerSize.width - (dampedDrag.value + 0.5f) * tabWidthPx + panelOffset
                    },
                    y = layerSize.height / 2f,
                )
            },
        )
    }

    val baseHighlight = rememberGravityRotatedHighlight(iosIndicatorSpecular, extraDegrees = -45f)
    val pillHighlight = rememberGravityRotatedHighlight(iosIndicatorSpecular, extraDegrees = 90f)

    val navBarBottomPadding = WindowInsets.navigationBars.only(WindowInsetsSides.Bottom).asPaddingValues().calculateBottomPadding()
    val bottomPaddingValue = when (platform()) {
        Platform.IOS -> 20.dp

        else -> {
            if (navBarBottomPadding != 0.dp) 8.dp + navBarBottomPadding else 36.dp
        }
    }

    // The tabs, laid out as a Row or, stood on its side, a Column; `tabModifier` is each tab's
    // share of that strip.
    val tabsItems: @Composable (tabModifier: Modifier) -> Unit = { tabModifier ->
        val tabScale = LocalIosTabScale.current
        items.forEachIndexed { index, item ->
            Column(
                modifier = Modifier
                    .clickable(
                        interactionSource = null,
                        indication = null,
                        role = Role.Tab,
                        onClick = {
                            currentIndex = index
                            onItemClickUpdated(index)
                        },
                    )
                    .semantics { selected = index == currentIndex }
                    .then(tabModifier)
                    .graphicsLayer {
                        val s = tabScale()
                        scaleX = s
                        scaleY = s
                    },
                verticalArrangement = Arrangement.spacedBy(1.dp, Alignment.CenterVertically),
                horizontalAlignment = CenterHorizontally,
            ) {
                Box {
                    Icon(
                        modifier = Modifier.size(22.dp),
                        imageVector = item.icon,
                        // Decorative: the adjacent label names the item; avoids TalkBack double-read.
                        contentDescription = null,
                    )
                }
                LazyText(
                    text = item.label,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Normal,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }

    // The same bar on either axis: `thick` is across the strip, `long` along it.
    fun Modifier.thick(d: Dp) = if (vertical) width(d) else height(d)
    fun Modifier.long(d: Dp) = if (vertical) height(d) else width(d)
    fun Modifier.padAlong(d: Dp) = if (vertical) padding(vertical = d) else padding(horizontal = d)
    fun GraphicsLayerScope.shift(v: Float) {
        if (vertical) translationY = v else translationX = v
    }

    @Composable
    fun Strip(modifier: Modifier) {
        if (vertical) {
            Column(modifier, horizontalAlignment = CenterHorizontally) {
                tabsItems(Modifier.weight(1f).fillMaxWidth())
            }
        } else {
            Row(modifier, verticalAlignment = Alignment.CenterVertically) {
                tabsItems(Modifier.weight(1f).fillMaxHeight())
            }
        }
    }

    Column(
        modifier = if (vertical) modifier.width(64.dp).height(64.dp * tabsCount + 8.dp) else modifier.fillMaxWidth(),
    ) {
        Box(
            modifier = if (vertical) {
                Modifier.fillMaxSize()
            } else {
                Modifier
                    // 16dp a side: 36dp here plus the caller's 12dp left six tabs ~46dp each on a
                    // 376dp-wide phone (MIX Flip), cutting their labels.
                    .padding(bottom = bottomPaddingValue, start = 16.dp, end = 16.dp)
                    .fillMaxWidth()
            }.then(if (isBlurActive) interactiveHighlight.gestureModifier else Modifier)
                .then(dampedDrag.modifier),
            contentAlignment = if (vertical) Alignment.TopCenter else Alignment.CenterStart,
        ) {
            CompositionLocalProvider(LocalContentColor provides tabContentColor) {
                Strip(
                    modifier = Modifier
                        .selectableGroup()
                        .onSizeChanged { coords ->
                            totalWidthPx = (if (vertical) coords.height else coords.width).toFloat()
                            val contentWidthPx = totalWidthPx - with(density) { 8.dp.toPx() }
                            tabWidthPx = (contentWidthPx / tabsCount).coerceAtLeast(0f)
                        }
                        .graphicsLayer { shift(panelOffset) }
                        .dropShadow(
                            shape = pillShape,
                            shadow = Shadow(
                                radius = 10.dp,
                                color = Color.Black,
                                alpha = 0.2f,
                            ),
                        )
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = {},
                        )
                        .then(
                            if (isBlurActive && backdrop != null) {
                                Modifier.liquidGlass(
                                    backdrop,
                                    layer = {
                                        val length = (if (vertical) size.height else size.width).coerceAtLeast(1f)
                                        val s = lerp(1f, 1f + 16.dp.toPx() / length, dampedDrag.pressProgress)
                                        scaleX = s
                                        scaleY = s
                                    },
                                ) { barGlass(containerColor) }.edgeStroke(pillShape, baseHighlight, alpha = 0.75f)
                            } else {
                                Modifier
                                    .background(containerColor, pillShape)
                            },
                        )
                        // The touch highlight fills its bounds; keep it to the pill.
                        .clip(pillShape)
                        .then(if (isBlurActive) interactiveHighlight.modifier else Modifier)
                        .thick(64.dp)
                        .padding(4.dp),
                )
            }

            if (isBlurActive && backdrop != null) {
                CompositionLocalProvider(
                    LocalIosTabScale provides { lerp(1f, 1.2f, dampedDrag.pressProgress) },
                    LocalContentColor provides accentColor,
                ) {
                    Strip(
                        modifier = Modifier
                            .clearAndSetSemantics {}
                            .alpha(0f)
                            .glassBackdrop(tabsBackdrop)
                            .liquidGlass(backdrop, layer = { shift(panelOffset) }) { barGlass(containerColor) }
                            .clip(pillShape)
                            .then(interactiveHighlight.modifier)
                            .thick(56.dp)
                            .padAlong(4.dp),
                    )
                }
            }

            if (tabWidthPx > 0f) {
                val tabWidthDp = with(density) { tabWidthPx.toDp() }
                // The indicator's position along the bar.
                fun indicatorShift(): Float {
                    val progressOffset = dampedDrag.value * tabWidthPx
                    return if (isLtr) progressOffset + panelOffset else -progressOffset + panelOffset
                }
                if (isBlurActive && backdrop != null) {
                    Box(
                        modifier = Modifier
                            .padAlong(4.dp)
                            .graphicsLayer { shift(indicatorShift()) }
                            .liquidGlass(
                                backdrop, tabsBackdrop,
                                layer = {
                                    // Stretched along the bar and squeezed across it as it moves.
                                    val v = dampedDrag.velocity / 10f
                                    val stretch = 1f / (1f - (v * 0.75f).coerceIn(-0.2f, 0.2f))
                                    val squeeze = 1f - (v * 0.25f).coerceIn(-0.2f, 0.2f)
                                    scaleX = dampedDrag.scaleX * if (vertical) squeeze else stretch
                                    scaleY = dampedDrag.scaleY * if (vertical) stretch else squeeze
                                },
                            ) {
                                // Read here so that sliding along the bar, above, redraws the glass too.
                                dampedDrag.value
                                panelOffset
                                val progress = dampedDrag.pressProgress
                                with(GlassDebug) { style(indicator, size.minDimension / 2f, press = progress) }
                            }
                            .clip(pillShape)
                            .drawBehind {
                                val progress = dampedDrag.pressProgress
                                drawRect(
                                    color = if (!isDark) Color.Black.copy(alpha = 0.1f) else Color.White.copy(alpha = 0.1f),
                                    alpha = 1f - progress,
                                )
                                drawRect(Color.Black.copy(alpha = 0.03f * progress))
                            }
                            // shortcut: the stroke does not take layerBlock's drag stretch, only noticeable mid-swipe.
                            .edgeStroke(pillShape, stroke = { pillHighlight }, alpha = { dampedDrag.pressProgress })
                            .innerShadow(pillShape) {
                                radius = 8.dp.toPx() * dampedDrag.pressProgress
                                offset = Offset(0f, radius)
                                color = Color.Black.copy(alpha = 0.15f)
                                alpha = dampedDrag.pressProgress
                            }
                            .thick(56.dp)
                            .long(tabWidthDp),
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .padAlong(4.dp)
                            .graphicsLayer { shift(indicatorShift()) }
                            .clip(pillShape)
                            .background(accentColor.copy(alpha = 0.15f), pillShape)
                            .thick(56.dp)
                            .long(tabWidthDp),
                        contentAlignment = if (vertical) Alignment.TopCenter else Alignment.CenterStart,
                    ) {
                        CompositionLocalProvider(LocalContentColor provides accentColor) {
                            val fullLength = with(density) { (totalWidthPx - 8.dp.toPx()).toDp() }
                            Strip(
                                modifier = Modifier
                                    .clearAndSetSemantics {}
                                    .then(
                                        if (vertical) {
                                            Modifier
                                                .wrapContentHeight(align = Alignment.Top, unbounded = true)
                                                .requiredHeight(fullLength)
                                        } else {
                                            Modifier
                                                .wrapContentWidth(align = Alignment.Start, unbounded = true)
                                                .requiredWidth(fullLength)
                                        },
                                    )
                                    .thick(56.dp)
                                    .graphicsLayer {
                                        val progressOffset = dampedDrag.value * tabWidthPx
                                        shift(if (isLtr) -progressOffset else progressOffset)
                                    },
                            )
                        }
                    }
                }
            }
        }
    }
}

/** The bar''s own glass: frosted a little, bent at the rim, filled with [fill]. */
private fun DrawScope.barGlass(fill: Color) =
    with(GlassDebug) { style(bar, size.minDimension / 2f, fill) }
