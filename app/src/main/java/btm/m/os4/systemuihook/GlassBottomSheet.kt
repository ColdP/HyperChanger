// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.os4.systemuihook

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur as backdropBlur
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.effects.vibrancy
import com.kyant.backdrop.highlight.Highlight
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.blur.ProgressiveBlur
import top.yukonga.miuix.kmp.blur.layerBackdrop as miuixLayerBackdrop
import top.yukonga.miuix.kmp.blur.progressiveTextureBlur
import top.yukonga.miuix.kmp.blur.rememberLayerBackdrop as rememberMiuixLayerBackdrop
import top.yukonga.miuix.kmp.glass.GlassBottomSheetDefaults
import top.yukonga.miuix.kmp.glass.glassPanel
import top.yukonga.miuix.kmp.material.GlassShape
import top.yukonga.miuix.kmp.overlay.OverlayBottomSheet
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
private fun glassSheetForeground(): Color =
    if (MiuixTheme.colorScheme.surface.luminance() > .5f) Color(0xFF191919) else Color.White

@Composable
private fun Modifier.glassSheetMaterial(backdrop: Backdrop?): Modifier {
    if (isHyperOsGlassEnabled()) {
        val miuixBackdrop = LocalMiuixBackdrop.current
        val glassShape = remember {
            GlassShape(
                topStart = CornerSize(40.dp),
                topEnd = CornerSize(40.dp),
                bottomEnd = CornerSize(0.dp),
                bottomStart = CornerSize(0.dp),
            )
        }
        val fallbackColor = GlassBottomSheetDefaults.containerColor()
        return glassPanel(
            backdrop = miuixBackdrop,
            shape = glassShape,
            material = GlassBottomSheetDefaults.material().translucentHyperGlass(),
            stroke = GlassBottomSheetDefaults.stroke(),
            shadow = null,
            shading = false,
            fallback = Modifier.clip(glassShape).background(fallbackColor, glassShape),
        )
    }
    val light = MiuixTheme.colorScheme.surface.luminance() > .5f
    val solidSurface = if (light) Color(0xFFF5F5F5) else Color(0xFF202022)
    val tint = solidSurface.copy(alpha = .86f)
    val shape = RoundedCornerShape(topStart = 40.dp, topEnd = 40.dp)
    val activeBackdrop = if (Build.VERSION.SDK_INT >= 33) backdrop else null
    return if (activeBackdrop == null) {
        clip(shape).background(tint, shape)
    } else {
        drawBackdrop(
            backdrop = activeBackdrop,
            shape = { shape },
            effects = {
                vibrancy()
                backdropBlur(14.dp.toPx())
                lens(14.dp.toPx(), 22.dp.toPx(), chromaticAberration = false)
            },
            highlight = { Highlight.Default.copy(alpha = .55f) },
            onDrawSurface = { drawRect(tint) },
        )
    }
}

/**
 * Frosted glass bottom sheet styled after Aura-Player's OverlayBottomSheet with
 * elevated blur/opacity and chromatic aberration disabled.
 */
@Composable
internal fun GlassBottomSheet(
    show: Boolean,
    title: String? = null,
    subtitle: String? = null,
    onDismissRequest: () -> Unit,
    onDismissFinished: (() -> Unit)? = null,
    headerEndAction: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val backdrop = LocalDialogBackdrop.current
    val foreground = glassSheetForeground()
    OverlayBottomSheet(
        show = show,
        onDismissRequest = onDismissRequest,
        onDismissFinished = onDismissFinished,
        modifier = Modifier.glassSheetMaterial(backdrop),
        backgroundColor = Color.Transparent,
        insideMargin = DpSize(0.dp, 0.dp),
        dragHandleColor = foreground.copy(alpha = .45f),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .imePadding()
                .padding(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 16.dp),
        ) {
            if (title != null || subtitle != null || headerEndAction != null) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        title?.let {
                            Text(
                                text = it,
                                style = MiuixTheme.textStyles.title3,
                                fontWeight = FontWeight.SemiBold,
                                color = foreground,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        subtitle?.let {
                            Text(
                                text = it,
                                style = MiuixTheme.textStyles.body2,
                                color = foreground.copy(alpha = .68f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    headerEndAction?.invoke()
                }
            }
            content()
        }
    }
}

private const val SHEET_PROGRESSIVE_BLUR_RADIUS = 6.0f
private const val SHEET_PROGRESSIVE_BLUR_FADE_START = 0.20f
private const val SHEET_PROGRESSIVE_OVERLAY_ALPHA = 0.88f
private val SHEET_PROGRESSIVE_BLUR_EXTRA_HEIGHT = 28.dp

/**
 * Full-bleed scrollable GlassBottomSheet where scrolling content passes behind
 * top header and bottom edge regions softened by MIUIX progressiveTextureBlur
 * (matching the title bar's ProgressiveTopBarBackground implementation).
 */
@Composable
internal fun GlassProgressiveBlurBottomSheet(
    show: Boolean,
    title: String? = null,
    subtitle: String? = null,
    maxHeight: Dp = 560.dp,
    onDismissRequest: () -> Unit,
    onDismissFinished: (() -> Unit)? = null,
    headerEndAction: (@Composable () -> Unit)? = null,
    headerExtra: (@Composable ColumnScope.() -> Unit)? = null,
    bottomBar: (@Composable BoxScope.() -> Unit)? = null,
    content: @Composable BoxScope.(contentPadding: PaddingValues) -> Unit,
) {
    val backdrop = LocalDialogBackdrop.current
    val foreground = glassSheetForeground()
    val light = MiuixTheme.colorScheme.surface.luminance() > .5f
    val sheetBaseColor = if (light) Color(0xFFF5F5F5) else Color(0xFF202022)
    val density = LocalDensity.current
    val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    // progressiveTextureBlur requires an opaque backdrop base so transparent gaps do not blur to black.
    val progressiveBackdrop = rememberMiuixLayerBackdrop {
        drawRect(sheetBaseColor)
        drawContent()
    }
    val glassBottomBackdrop = rememberLayerBackdrop {
        drawRect(sheetBaseColor)
        drawContent()
    }
    var headerHeightPx by remember { mutableIntStateOf(0) }
    var bottomBarHeightPx by remember { mutableIntStateOf(0) }
    val headerHeightDp = with(density) { headerHeightPx.toDp() }
    val bottomBarHeightDp = with(density) { bottomBarHeightPx.toDp() }
    val bottomContentPadding = if (bottomBar != null) {
        maxOf(navBottom + 16.dp, bottomBarHeightDp + 8.dp)
    } else {
        navBottom + 16.dp
    }

    OverlayBottomSheet(
        show = show,
        onDismissRequest = onDismissRequest,
        onDismissFinished = onDismissFinished,
        modifier = Modifier.glassSheetMaterial(backdrop),
        backgroundColor = Color.Transparent,
        insideMargin = DpSize(0.dp, 0.dp),
        dragHandleColor = foreground.copy(alpha = .45f),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .imePadding()
                .heightIn(max = maxHeight),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .layerBackdrop(glassBottomBackdrop)
                    .miuixLayerBackdrop(progressiveBackdrop),
            ) {
                content(
                    PaddingValues(
                        start = 20.dp,
                        end = 20.dp,
                        top = headerHeightDp + 6.dp,
                        bottom = bottomContentPadding,
                    ),
                )
            }

            // Top MIUIX progressive blur region: extended past header and alpha-feathered to eliminate any hard edge seam.
            val blurHeight = headerHeightDp + SHEET_PROGRESSIVE_BLUR_EXTRA_HEIGHT
            if (headerHeightPx > 0) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxWidth()
                        .height(blurHeight)
                        .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                        .drawWithContent {
                            drawContent()
                            drawRect(
                                brush = Brush.verticalGradient(
                                    0f to Color.White,
                                    0.58f to Color.White,
                                    0.85f to Color.White.copy(alpha = 0.35f),
                                    1f to Color.Transparent,
                                ),
                                blendMode = BlendMode.DstIn,
                            )
                        },
                ) {
                    Box(
                        modifier = Modifier
                            .matchParentSize()
                            .progressiveTextureBlur(
                                backdrop = progressiveBackdrop,
                                shape = RectangleShape,
                                blurRadius = SHEET_PROGRESSIVE_BLUR_RADIUS,
                                gradient = ProgressiveBlur.Top.copy(startFraction = SHEET_PROGRESSIVE_BLUR_FADE_START),
                            ),
                    )
                    Box(
                        modifier = Modifier
                            .matchParentSize()
                            .background(
                                Brush.verticalGradient(
                                    0f to sheetBaseColor.copy(alpha = SHEET_PROGRESSIVE_OVERLAY_ALPHA),
                                    0.55f to sheetBaseColor.copy(alpha = SHEET_PROGRESSIVE_OVERLAY_ALPHA * 0.55f),
                                    1f to Color.Transparent,
                                ),
                            ),
                    )
                }
            }

            Box(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .onSizeChanged { headerHeightPx = it.height },
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (title != null || subtitle != null || headerEndAction != null) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                title?.let {
                                    Text(
                                        text = it,
                                        style = MiuixTheme.textStyles.title3,
                                        fontWeight = FontWeight.SemiBold,
                                        color = foreground,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                subtitle?.let {
                                    Text(
                                        text = it,
                                        style = MiuixTheme.textStyles.body2,
                                        color = foreground.copy(alpha = .68f),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            headerEndAction?.invoke()
                        }
                    }
                    headerExtra?.invoke(this)
                }
            }

            // Optional floating bottom slot (e.g. glass search capsule sampling the scrolling list).
            if (bottomBar != null) {
                CompositionLocalProvider(
                    LocalMiuixBackdrop provides progressiveBackdrop,
                    LocalToolbarBackdrop provides glassBottomBackdrop,
                ) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .onSizeChanged { bottomBarHeightPx = it.height },
                        content = bottomBar,
                    )
                }
            }
        }
    }
}
