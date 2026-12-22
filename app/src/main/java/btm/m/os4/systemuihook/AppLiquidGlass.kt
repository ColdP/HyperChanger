// SPDX-License-Identifier: AGPL-3.0-or-later
@file:Suppress("INVISIBLE_REFERENCE", "INVISIBLE_MEMBER")

package btm.m.os4.systemuihook

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.neverEqualPolicy
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.CompositingStrategy
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.BackdropEffectScope
import com.kyant.backdrop.backdrops.LayerBackdrop
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.drawPlainBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.highlight.Highlight
import com.kyant.backdrop.shadow.InnerShadow
import com.kyant.backdrop.shadow.Shadow
import com.kyant.shapes.RoundedRectangularShape
import top.yukonga.miuix.kmp.material.isRuntimeShaderSupported
import top.yukonga.miuix.kmp.theme.MiuixTheme
import ui.feice.mochi.effect.glass.MochiBackdrop
import ui.feice.mochi.effect.glass.MotionKeyedBackdrop
import ui.feice.mochi.effect.glass.mochiBackdropSource
import ui.feice.mochi.effect.glass.mochiLayerBackdrop
import ui.feice.mochi.effect.glass.motionKey as backdropMotionKey
import ui.feice.mochi.effect.glass.rememberMochiBackdrop
import ui.feice.mochi.effect.glass.engine.LiquidFrame
import ui.feice.mochi.effect.glass.engine.LiquidLook
import ui.feice.mochi.effect.glass.engine.LiquidShape
import ui.feice.mochi.effect.glass.engine.liquidNode
import ui.feice.mochi.effect.glass.engine.liquidRecipe
import ui.feice.mochi.shape.MochiCapsule
import ui.feice.mochi.theme.MochiGlassStyle
import kotlin.math.ceil

private val NoOpMochiAdapt: (Boolean?) -> Unit = {}
private val RectangleShapeProvider: () -> Shape = { RectangleShape }
private val NoOpBackdropEffects: BackdropEffectScope.() -> Unit = {}

@Composable
@ReadOnlyComposable
internal fun usesMochiGlass(followAppGlassMaterial: Boolean = true): Boolean =
    (!followAppGlassMaterial || LocalAppGlassMaterial.current == AppGlassMaterial.GLASS) &&
        LocalAppLiquidGlassVersion.current == AppLiquidGlassVersion.V27 &&
        isRuntimeShaderSupported()

/** Exposes Mochi's internal LayerBackdrop anchor registration to HyperChanger's page/root hosts. */
internal fun Modifier.appMochiLayerBackdrop(backdrop: LayerBackdrop): Modifier =
    mochiLayerBackdrop(backdrop)

private fun Shape.mochiCornerRadiusPx(size: Size, direction: LayoutDirection, density: Density): Float = when (this) {
    RectangleShape -> 0f
    CircleShape, MochiCapsule -> size.minDimension * .5f
    is RoundedRectangularShape -> {
        val corners = corners(size, direction, density)
        minOf(corners.topLeft, corners.topRight, corners.bottomLeft, corners.bottomRight)
    }
    is CornerBasedShape -> minOf(
        topStart.toPx(size, density),
        topEnd.toPx(size, density),
        bottomEnd.toPx(size, density),
        bottomStart.toPx(size, density),
    )
    else -> (createOutline(size, direction, density) as? Outline.Rounded)?.roundRect?.let { rect ->
        minOf(
            rect.topLeftCornerRadius.x,
            rect.topRightCornerRadius.x,
            rect.bottomLeftCornerRadius.x,
            rect.bottomRightCornerRadius.x,
        )
    } ?: 0f
}

private class MochiWrappedBackdrop(
    private val backdrop: Backdrop,
    private val surfaceTransform: (GraphicsLayerScope.() -> Unit)?,
    private val blurLayer: GraphicsLayer?,
    private val extraBlurPercent: Int,
) : Backdrop, MotionKeyedBackdrop {
    private var cachedBlurRadiusPx: Float = -1f

    override val isCoordinatesDependent: Boolean get() = backdrop.isCoordinatesDependent

    override fun motionKey(coordinates: LayoutCoordinates, out: MutableList<Any>): Boolean =
        backdrop.backdropMotionKey(coordinates, out)

    override fun DrawScope.drawBackdrop(
        density: Density,
        coordinates: LayoutCoordinates?,
        layerBlock: (GraphicsLayerScope.() -> Unit)?,
    ) {
        val transform = layerBlock ?: surfaceTransform
        if (blurLayer == null || extraBlurPercent <= 0 || size.width < 1f || size.height < 1f) {
            with(backdrop) { drawBackdrop(density, coordinates, transform) }
            return
        }
        val radius = extraBlurPercent * density.density * .042f
        if (radius != cachedBlurRadiusPx) {
            cachedBlurRadiusPx = radius
            blurLayer.renderEffect = BlurEffect(radius, radius, TileMode.Clamp)
        }
        blurLayer.record(density, layoutDirection, IntSize(ceil(size.width).toInt(), ceil(size.height).toInt())) {
            with(backdrop) { drawBackdrop(density, coordinates, transform) }
        }
        drawLayer(blurLayer)
    }
}

internal fun liquidNavigationSurfaceTint(dark: Boolean): Color =
    (if (dark) Color(0xFF121212) else Color(0xFFFAFAFA)).copy(alpha = .24f)

@Composable
internal fun rememberMochiNavigationBackdrop(
    backdrop: Backdrop,
    blurPercent: Int,
    width: Dp,
    height: Dp,
    modifier: Modifier,
): MochiBackdrop {
    if (blurPercent <= 0 && backdrop is LayerBackdrop) {
        return remember(backdrop) { MochiBackdrop(backdrop) }
    }
    val source = rememberMochiBackdrop(background = MiuixTheme.colorScheme.surface)
    Box(
        modifier.navigationBackdropSample(
            backdrop, blurPercent, width, height, Modifier.mochiBackdropSource(source),
        )
    )
    return source
}

@Composable
private fun Modifier.navigationBackdropSample(
    backdrop: Backdrop,
    blurPercent: Int,
    width: Dp,
    height: Dp,
    capture: Modifier,
): Modifier {
    val density = LocalDensity.current
    val samplePadding = remember(height) {
        val reach = liquidRecipe(MochiGlassStyle.Regular, dark = false, h = height.value.coerceAtLeast(1f)).reach
        (ceil(reach) + 12f).dp
    }
    val blurRadiusPx = if (blurPercent <= 0) 0f else with(density) { (2.4f * blurPercent / 100f).dp.toPx() }
    val blurEffects = remember(blurRadiusPx) {
        if (blurRadiusPx <= 0f) NoOpBackdropEffects
        else { scope: BackdropEffectScope -> scope.blur(blurRadiusPx) }
    }
    return size(width, height)
        .wrapContentSize(unbounded = true)
        .requiredSize(width + samplePadding * 2, height + samplePadding * 2)
        .alpha(0f)
        .then(capture)
        .drawPlainBackdrop(backdrop, shape = RectangleShapeProvider, effects = blurEffects)
}

@Composable
internal fun Modifier.drawAppGlassBackdrop(
    backdrop: Backdrop,
    shape: () -> Shape,
    effects: BackdropEffectScope.() -> Unit,
    highlight: (() -> Highlight?)? = { Highlight.Default },
    shadow: (() -> Shadow?)? = { Shadow.Default },
    innerShadow: (() -> InnerShadow?)? = null,
    layerBlock: (GraphicsLayerScope.() -> Unit)? = null,
    exportedBackdrop: LayerBackdrop? = null,
    exportedMochiLayer: GraphicsLayer? = null,
    onDrawSurface: (DrawScope.() -> Unit)? = null,
    foregroundBackdrop: Backdrop? = null,
    useMochi: Boolean = true,
    thick: Boolean = false,
    glassAlpha: Float = 1f,
    followAppGlassMaterial: Boolean = true,
    mochiTint: Color? = null,
): Modifier {
    if (useMochi && usesMochiGlass(followAppGlassMaterial)) {
        return mochiGlassBackdrop(
            backdrop = backdrop,
            shape = shape(),
            thick = thick,
            alpha = glassAlpha * (if (thick) 0.78f else 0.72f),
            tint = mochiTint,
            shadow = shadow,
            layerBlock = layerBlock,
            onDrawSurface = onDrawSurface,
            exportedBackdrop = exportedBackdrop,
            exportedLayer = exportedMochiLayer,
            foregroundBackdrop = foregroundBackdrop,
        )
    }
    return drawBackdrop(
        backdrop = backdrop,
        shape = shape,
        effects = effects,
        highlight = highlight,
        shadow = shadow,
        innerShadow = innerShadow,
        layerBlock = layerBlock,
        exportedBackdrop = exportedBackdrop,
        onDrawSurface = onDrawSurface,
    )
}

/** The sheet shell already clips the glass and draws its content in a separate sibling. */
@Composable
internal fun Modifier.mochiSheetGlass(backdrop: Backdrop, shape: Shape): Modifier {
    val dark = MiuixTheme.colorScheme.surface.luminance() < .5f
    val look = remember(dark) { LiquidLook(MochiGlassStyle.Thick, dark, null, adaptive = false) }
    val frame = rememberLiquidFrameProvider(shape, look, effectiveAlpha = 1f, effectiveShadow = 0f)
    return liquidNode(backdrop, backdrop, frame = frame, onAdapt = NoOpMochiAdapt)
}

/**
 * Mochi 0.3.0 exposes its renderer through Box-based components. Its draw node also
 * accepts Kyant's backdrop sources, so the same V27 Liquid Glass shader renders inside a modifier.
 */
@Composable
internal fun Modifier.mochiGlassBackdrop(
    backdrop: Backdrop,
    shape: Shape,
    thick: Boolean = false,
    alpha: Float = 1f,
    tint: Color? = null,
    dark: Boolean = MiuixTheme.colorScheme.surface.luminance() < .5f,
    shadow: (() -> Shadow?)? = null,
    layerBlock: (GraphicsLayerScope.() -> Unit)? = null,
    onDrawSurface: (DrawScope.() -> Unit)? = null,
    exportedBackdrop: LayerBackdrop? = null,
    exportedLayer: GraphicsLayer? = null,
    foregroundBackdrop: Backdrop? = null,
    extraBlurPercent: Int = 0,
): Modifier {
    val density = LocalDensity.current
    val style = if (thick) MochiGlassStyle.Thick else MochiGlassStyle.Regular
    val effectiveShadow = shadow?.invoke()?.alpha ?: 0f
    val effectiveAlpha = alpha.coerceIn(0f, 1f)
    val look = remember(style, dark, tint) {
        LiquidLook(style, dark, tint, adaptive = false)
    }
    val foreground = rememberGraphicsLayer()
    val foregroundCoordinates = if (foregroundBackdrop != null) {
        remember { mutableStateOf<LayoutCoordinates?>(null, neverEqualPolicy()) }
    } else null
    val blurLayer = if (extraBlurPercent > 0) rememberGraphicsLayer() else null
    val source = remember(backdrop, layerBlock, blurLayer, extraBlurPercent) {
        if (layerBlock == null && blurLayer == null) backdrop
        else MochiWrappedBackdrop(backdrop, layerBlock, blurLayer, extraBlurPercent)
    }
    val frameProvider = rememberLiquidFrameProvider(shape, look, effectiveAlpha, effectiveShadow)

    val capture = if (exportedBackdrop != null && exportedLayer != null) Modifier.layerBackdrop(exportedBackdrop) else Modifier
    return this
        .then(if (layerBlock == null) Modifier else Modifier.graphicsLayer(layerBlock))
        .then(capture)
        .then(if (foregroundCoordinates != null) {
            Modifier.onGloballyPositioned { foregroundCoordinates.value = it }
        } else Modifier)
        .drawWithCache {
            val outline = shape.createOutline(size, layoutDirection, this)
            val isRectangle = outline is Outline.Rectangle
            val clipGlass = when (outline) {
                is Outline.Rectangle -> false
                is Outline.Rounded -> with(outline.roundRect) {
                    topLeftCornerRadius != topRightCornerRadius ||
                        topLeftCornerRadius != bottomLeftCornerRadius ||
                        topLeftCornerRadius != bottomRightCornerRadius
                }
                is Outline.Generic -> shape !is RoundedRectangularShape
            }
            val surfacePath = when (outline) {
                is Outline.Rectangle -> null
                is Outline.Rounded -> Path().apply { addRoundRect(outline.roundRect) }
                is Outline.Generic -> outline.path
            }
            val shadowInset = if (exportedLayer == null) 0 else {
                val recipe = liquidRecipe(style, dark, (size.minDimension / density.density).coerceAtLeast(1f))
                ceil(recipe.reach * density.density).toInt()
            }
            onDrawWithContent {
                val hasValidSize = size.width >= 1f && size.height >= 1f
                val coordinates = foregroundCoordinates?.value
                val drawForegroundBackdrop = foregroundBackdrop != null && coordinates?.isAttached == true
                if (exportedLayer != null) {
                    val drawGlass: DrawScope.() -> Unit = {
                        if (clipGlass && surfacePath != null) clipPath(surfacePath) { this@onDrawWithContent.drawContent() }
                        else this@onDrawWithContent.drawContent()
                        if (onDrawSurface != null) {
                            if (surfacePath != null) clipPath(surfacePath) { onDrawSurface() }
                            else clipRect { onDrawSurface() }
                        }
                    }
                    exportedLayer.compositingStrategy = CompositingStrategy.Offscreen
                    exportedLayer.topLeft = IntOffset(-shadowInset, -shadowInset)
                    val layerSize = IntSize(
                        size.width.toInt() + 2 * shadowInset,
                        size.height.toInt() + 2 * shadowInset,
                    )
                    exportedLayer.record(size = layerSize) {
                        translate(shadowInset.toFloat(), shadowInset.toFloat()) {
                            this@onDrawWithContent.drawGlass()
                        }
                    }
                    drawLayer(exportedLayer)
                    if (hasValidSize || drawForegroundBackdrop) {
                        if (surfacePath != null) {
                            clipPath(surfacePath) {
                                if (hasValidSize) drawLayer(foreground)
                                if (drawForegroundBackdrop) {
                                    with(foregroundBackdrop!!) { drawBackdrop(this@onDrawWithContent, coordinates, layerBlock) }
                                }
                            }
                        } else {
                            clipRect {
                                if (hasValidSize) drawLayer(foreground)
                                if (drawForegroundBackdrop) {
                                    with(foregroundBackdrop!!) { drawBackdrop(this@onDrawWithContent, coordinates, layerBlock) }
                                }
                            }
                        }
                    }
                } else {
                    // Mochi draws after drawContent. Its child records only the foreground.
                    if (clipGlass && surfacePath != null) clipPath(surfacePath) { this@onDrawWithContent.drawContent() }
                    else this@onDrawWithContent.drawContent()
                    if (onDrawSurface != null || hasValidSize || drawForegroundBackdrop) {
                        val drawOverlay: DrawScope.() -> Unit = {
                            onDrawSurface?.invoke(this)
                            if (hasValidSize) drawLayer(foreground)
                            if (drawForegroundBackdrop) {
                                with(foregroundBackdrop!!) { drawBackdrop(this@onDrawWithContent, coordinates, layerBlock) }
                            }
                        }
                        if (surfacePath != null) clipPath(surfacePath, block = drawOverlay)
                        else if (isRectangle) clipRect(block = drawOverlay)
                        else drawOverlay()
                    }
                }
            }
        }
        .liquidNode(source, source, frame = frameProvider, onAdapt = NoOpMochiAdapt)
        .drawWithContent {
            if (size.width >= 1f && size.height >= 1f) foreground.record { this@drawWithContent.drawContent() }
        }
}

@Composable
private fun rememberLiquidFrameProvider(
    shape: Shape,
    look: LiquidLook,
    effectiveAlpha: Float,
    effectiveShadow: Float,
): (Size, Float) -> LiquidFrame {
    val density = LocalDensity.current
    val direction = LocalLayoutDirection.current
    return remember(shape, density, direction, look, effectiveAlpha, effectiveShadow) {
        var lastSize = Size.Unspecified
        var lastScale = Float.NaN
        var cachedFrame: LiquidFrame? = null
        { size: Size, scale: Float ->
            val cached = cachedFrame
            if (cached != null && size == lastSize && scale == lastScale) {
                cached
            } else {
                val radius = shape.mochiCornerRadiusPx(size, direction, density)
                val halfWidth = size.width / scale / 2f
                val halfHeight = size.height / scale / 2f
                LiquidFrame(
                    look = look,
                    shapes = listOf(
                        LiquidShape(
                            cx = halfWidth, cy = halfHeight, hw = halfWidth, hh = halfHeight,
                            r = (radius / scale).coerceIn(0f, minOf(halfWidth, halfHeight)),
                            k = 0f, w0 = halfWidth * 2f, h0 = halfHeight * 2f,
                        ),
                    ),
                    press = null,
                    alpha = effectiveAlpha,
                    shadow = effectiveShadow,
                ).also {
                    lastSize = size
                    lastScale = scale
                    cachedFrame = it
                }
            }
        }
    }
}
