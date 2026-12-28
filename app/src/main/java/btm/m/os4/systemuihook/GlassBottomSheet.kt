// SPDX-License-Identifier: AGPL-3.0-or-later
@file:Suppress("INVISIBLE_REFERENCE", "INVISIBLE_MEMBER")

package btm.m.os4.systemuihook

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsIgnoringVisibility
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.AbsoluteRoundedCornerShape
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.neverEqualPolicy
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.kyant.backdrop.effects.blur as backdropBlur
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.effects.vibrancy
import kotlin.math.ceil
import kotlinx.coroutines.flow.first
import top.yukonga.miuix.kmp.basic.DropdownItem
import top.yukonga.miuix.kmp.basic.Text as MiuixText
import top.yukonga.miuix.kmp.blur.ProgressiveBlur
import top.yukonga.miuix.kmp.blur.layerBackdrop as miuixLayerBackdrop
import top.yukonga.miuix.kmp.blur.progressiveTextureBlur
import top.yukonga.miuix.kmp.blur.rememberLayerBackdrop as rememberMiuixLayerBackdrop
import top.yukonga.miuix.kmp.glass.GlassPopupDefaults
import top.yukonga.miuix.kmp.glass.glassPanel
import top.yukonga.miuix.kmp.layout.DialogDefaults
import top.yukonga.miuix.kmp.material.GlassShape
import top.yukonga.miuix.kmp.material.isRuntimeShaderSupported
import top.yukonga.miuix.kmp.theme.MiuixTheme
import ui.feice.mochi.anim.MochiMotionTokens
import ui.feice.mochi.basic.MochiBarIconButton
import ui.feice.mochi.basic.MochiButton
import ui.feice.mochi.basic.MochiButtonDefaults
import ui.feice.mochi.basic.MochiButtonStyle
import ui.feice.mochi.basic.MochiSheet
import ui.feice.mochi.basic.MochiSheetContent
import ui.feice.mochi.basic.MochiSheetDetent
import ui.feice.mochi.basic.MochiSheetHeader
import ui.feice.mochi.basic.MochiSheetScaffold
import ui.feice.mochi.basic.MochiTextField
import ui.feice.mochi.basic.Text
import ui.feice.mochi.basic.rememberMochiSheetState
import ui.feice.mochi.effect.glass.GlassMotion
import ui.feice.mochi.effect.glass.overlayBackdropSource
import ui.feice.mochi.list.MochiListCard
import ui.feice.mochi.list.MochiListColors
import ui.feice.mochi.list.MochiListDefaults
import ui.feice.mochi.list.MochiListLeadingStyle
import ui.feice.mochi.list.MochiListRow
import ui.feice.mochi.navigation.LocalMochiNavSurface
import ui.feice.mochi.navigation.MochiNavDefaults
import ui.feice.mochi.navigation.MochiNavHost
import ui.feice.mochi.navigation.MochiNavigator
import ui.feice.mochi.navigation.MochiScreenCorners
import ui.feice.mochi.navigation.rememberMochiNavigator
import ui.feice.mochi.theme.LocalContentColor
import ui.feice.mochi.theme.LocalMochiTextStyles
import ui.feice.mochi.theme.LocalTextStyle
import ui.feice.mochi.theme.MochiDefaults
import ui.feice.mochi.theme.MochiTheme

internal val LocalAppSheetBackground = staticCompositionLocalOf { Color.Unspecified }
private val LocalAppSheetSolidFraction = staticCompositionLocalOf<() -> Float> { { 1f } }
internal val LocalAppSheetBottomInset = staticCompositionLocalOf { 0.dp }
private const val AppSheetRootRoute = "app.sheet.root"
private const val AppSheetMenuRoute = "app.sheet.menu"
private const val SheetMotionScale = .25f
private const val SheetSolidThreshold = .995f

internal object AppSheetSystemBars {
    private class Entry(val lightNavigationBars: Boolean)

    private val entries = mutableStateListOf<Entry>()

    val lightNavigationBars: Boolean?
        get() = entries.lastOrNull()?.lightNavigationBars

    fun push(lightNavigationBars: Boolean): Any = Entry(lightNavigationBars).also { entries.add(it) }

    fun remove(token: Any) {
        entries.remove(token)
    }
}

@Composable
internal fun PaddingValues.withSheetBottomInset(): PaddingValues {
    val bottom = LocalAppSheetBottomInset.current
    if (bottom <= 0.dp) return this
    val layoutDirection = LocalLayoutDirection.current
    return PaddingValues(
        start = calculateStartPadding(layoutDirection),
        top = calculateTopPadding(),
        end = calculateEndPadding(layoutDirection),
        bottom = calculateBottomPadding() + bottom,
    )
}

@Composable
internal fun AppMochiSheetContent(
    modifier: Modifier = Modifier,
    verticalArrangement: Arrangement.Vertical = Arrangement.spacedBy(16.dp),
    content: @Composable ColumnScope.() -> Unit,
) {
    // Keep the same scroll state and content when the IME changes the bottom inset.
    MochiSheetContent(
        modifier = modifier,
        verticalArrangement = Arrangement.Top,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(bottom = LocalAppSheetBottomInset.current),
            verticalArrangement = verticalArrangement,
            content = content,
        )
    }
}

@Composable
internal fun AppMochiSheetScaffold(
    header: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    scrollState: ScrollState = rememberScrollState(),
    contentPadding: PaddingValues? = null,
    verticalArrangement: Arrangement.Vertical = Arrangement.spacedBy(16.dp),
    content: @Composable ColumnScope.() -> Unit,
) {
    val bottomInset = LocalAppSheetBottomInset.current
    if (contentPadding != null) {
        MochiSheetScaffold(
            header = header,
            modifier = modifier,
            scrollState = scrollState,
            contentPadding = contentPadding.withSheetBottomInset(),
            verticalArrangement = verticalArrangement,
            content = content,
        )
    } else {
        MochiSheetScaffold(
            header = header,
            modifier = modifier,
            scrollState = scrollState,
            contentPadding = null,
            verticalArrangement = Arrangement.Top,
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(bottom = bottomInset),
                verticalArrangement = verticalArrangement,
                content = content,
            )
        }
    }
}

private class AppSheetPage(
    val title: String,
    val content: @Composable ColumnScope.(onBack: () -> Unit) -> Unit,
)

private val LocalAppSheetPageOpen = staticCompositionLocalOf<((AppSheetPage) -> Unit)?> { null }

@Composable
internal fun MochiSheetListRow(
    title: String,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    subtitle: String? = null,
    value: String? = null,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
    chevron: Boolean = false,
    checked: Boolean = false,
    loading: Boolean = false,
    enabled: Boolean = true,
    destructive: Boolean = false,
    titleTrailing: (@Composable () -> Unit)? = null,
    status: (@Composable () -> Unit)? = null,
    leadingStyle: MochiListLeadingStyle = MochiListLeadingStyle.Tile,
    leadingSize: Dp = MochiListDefaults.LeadingSize,
    colors: MochiListColors? = null,
) {
    val rowColors = colors ?: MochiListDefaults.colors(accent = MochiTheme.colorScheme.onSurfaceVariant)
    MochiListRow(
        title = title,
        modifier = modifier,
        onClick = onClick,
        subtitle = subtitle,
        value = value,
        leading = leading,
        trailing = trailing,
        chevron = chevron,
        checked = checked,
        loading = loading,
        enabled = enabled,
        destructive = destructive,
        colors = rowColors,
        titleTrailing = titleTrailing,
        status = status,
        leadingStyle = leadingStyle,
        leadingSize = leadingSize,
    )
}

@Composable
internal fun AppInputSheet(
    show: Boolean,
    title: String?,
    onDismissRequest: () -> Unit,
    onConfirm: () -> Unit,
    summary: String? = null,
    confirmEnabled: Boolean = true,
    confirmLabel: String = tr("确定", "确定"),
    dismissEnabled: Boolean = true,
    onDismissFinished: (() -> Unit)? = null,
    showHeaderActions: Boolean = true,
    initiallyExpanded: Boolean = false,
    content: @Composable () -> Unit,
) {
    AppMochiSheet(
        show = show,
        onDismissRequest = onDismissRequest,
        dismissEnabled = dismissEnabled,
        onDismissFinished = onDismissFinished,
        initiallyExpanded = initiallyExpanded,
    ) {
        if (showHeaderActions) {
            AppMochiSheetHeader(
                title = title.orEmpty(),
                onClose = onDismissRequest,
                onConfirm = onConfirm,
                closeEnabled = dismissEnabled,
                confirmEnabled = confirmEnabled,
                confirmLabel = confirmLabel,
            )
        } else {
            MochiSheetHeader(title.orEmpty())
        }
        AppMochiSheetContent(
            modifier = Modifier.align(Alignment.CenterHorizontally)
                .widthIn(max = DialogDefaults.MaxWidth)
                .fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            summary?.let {
                Text(it, color = MochiTheme.colorScheme.onSurfaceVariant, style = MochiTheme.textStyles.bodyMedium)
            }
            content()
            if (!showHeaderActions) {
                MochiButton(onConfirm, Modifier.fillMaxWidth(), enabled = confirmEnabled) { Text(confirmLabel) }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AppMochiSheet(
    show: Boolean,
    onDismissRequest: () -> Unit,
    dismissEnabled: Boolean = true,
    onDismissFinished: (() -> Unit)? = null,
    containerColor: Color = Color.Unspecified,
    initiallyExpanded: Boolean = false,
    navigator: MochiNavigator? = null,
    expandForChild: Boolean = false,
    expandedOnly: Boolean = false,
    extendContentBehindNavigationBar: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    val startsExpanded = initiallyExpanded || expandedOnly
    val sheet = rememberMochiSheetState(
        detents = if (expandedOnly) listOf(MochiSheetDetent.Large) else listOf(MochiSheetDetent.Medium, MochiSheetDetent.Large),
        initial = if (startsExpanded) MochiSheetDetent.Large else MochiSheetDetent.Medium,
    )
    var mounted by remember { mutableStateOf(false) }

    LaunchedEffect(show) {
        if (show) sheet.show() else sheet.hide()
    }
    if (!show && !mounted) return

    LaunchedEffect(show, dismissEnabled) {
        if (show && !dismissEnabled) {
            // Mochi reports gesture dismissal after its animation and has no veto callback.
            snapshotFlow { sheet.isVisible }.collect { if (!it) sheet.show() }
        }
    }

    LaunchedEffect(show, expandForChild) {
        if (show && expandForChild && sheet.isVisible && !sheet.top.value.isNaN() &&
            sheet.top.value > sheet.largeTop + 0.5f
        ) {
            sheet.top.animateTo(sheet.largeTop, MochiMotionTokens.Present)
            if (sheet.isVisible) sheet.bottomFilled = true
        }
    }

    val contentDensity = LocalDensity.current
    val backdrop = if (!expandedOnly && isRuntimeShaderSupported()) {
        overlayBackdropSource()?.layer ?: LocalDialogBackdrop.current ?: LocalToolbarBackdrop.current
    } else null
    val openingExpanded = remember(sheet, show, startsExpanded) { mutableStateOf(show && startsExpanded) }
    LaunchedEffect(openingExpanded) {
        if (!openingExpanded.value) return@LaunchedEffect
        // A sheet presented directly at Large passes through Medium on its way in.
        snapshotFlow {
            sheet.dragging || (!sheet.top.isRunning && sheet.top.value < sheet.height - 1f)
        }.first { it }
        openingExpanded.value = false
    }
    val inMotion = remember(sheet) {
        derivedStateOf {
            sheet.dragging || sheet.top.isRunning || sheet.back.isRunning || sheet.predictingBack ||
                (sheet.isVisible && sheet.top.value.isNaN())
        }
    }
    SheetGlassMotionEffect(inMotion)
    val solidFraction: () -> Float = remember(sheet, backdrop, openingExpanded) {
        {
            if (backdrop == null || openingExpanded.value) 1f
            else sheet.largeness.coerceIn(0f, 1f)
        }
    }
    AppMochiTheme {
        val colors = MochiTheme.colorScheme
        val defaultBackground = MochiDefaults.sheetBackground()
        val background = when {
            containerColor != Color.Unspecified && containerColor.luminance() < .5f -> containerColor
            colors.isDark || defaultBackground.alpha < 1f ->
                if (containerColor == Color.Unspecified) defaultBackground else containerColor
            else -> lerp(
                lerp(Color.White, colors.onSurface, .05f),
                if (containerColor == Color.Unspecified) defaultBackground else containerColor,
                .15f,
            )
        }
        val sheetHasLightSurface = if (background.alpha >= 1f) {
            background.luminance() >= .5f
        } else {
            !colors.isDark
        }
        val coversNavigationBar = remember(sheet, openingExpanded) {
            derivedStateOf {
                sheet.isVisible && (openingExpanded.value || sheet.largeness > .5f)
            }
        }
        SheetSystemBarOverlayEffect(coversNavigationBar, sheetHasLightSurface)
        MochiSheet(
            state = sheet,
            color = if (backdrop == null) background else Color.Transparent,
            hideNavigationBar = false,
            navigator = navigator,
            onDismiss = {
                mounted = false
                if (show && !dismissEnabled) {
                    sheet.show()
                } else {
                    if (show) onDismissRequest()
                    onDismissFinished?.invoke()
                }
            },
        ) {
            SideEffect { mounted = true }
            val navInsets = WindowInsets.navigationBarsIgnoringVisibility
            val imeInsets = WindowInsets.ime
            val overlayDensity = LocalDensity.current
            val reclaimableNavPx = (navInsets.getBottom(overlayDensity) - imeInsets.getBottom(overlayDensity))
                .coerceAtLeast(0)
            // Reclaim the same inset at both detents. Only system insets change the content layout.
            val extraBottom = if (extendContentBehindNavigationBar) reclaimableNavPx else 0
            val bottomInsetDp = with(contentDensity) { extraBottom.toDp() }
            Box(
                modifier = Modifier
                    .layout { measurable, constraints ->
                        val childConstraints = if (constraints.hasBoundedHeight && extraBottom > 0) {
                            constraints.copy(maxHeight = constraints.maxHeight + extraBottom)
                        } else {
                            constraints
                        }
                        val placeable = measurable.measure(childConstraints)
                        val reportedHeight = if (constraints.hasBoundedHeight) {
                            placeable.height.coerceAtMost(constraints.maxHeight)
                        } else {
                            placeable.height
                        }
                        layout(placeable.width, reportedHeight) {
                            placeable.place(0, 0)
                        }
                    }
                    .fillMaxSize(),
            ) {
                if (backdrop != null) {
                    val surface = checkNotNull(LocalMochiNavSurface.current)
                    AppSheetMaterial(
                        backdrop = backdrop,
                        background = background,
                        surfaceHeight = surface.height,
                        corners = surface.corners,
                        solidFraction = solidFraction,
                        inMotion = inMotion,
                        modifier = Modifier.matchParentSize(),
                    )
                }
                // Mochi hosts the panel in a separate ComposeView with its own density.
                CompositionLocalProvider(
                    LocalDensity provides contentDensity,
                    LocalAppSheetBackground provides background,
                    LocalAppSheetSolidFraction provides solidFraction,
                    LocalAppSheetBottomInset provides bottomInsetDp,
                ) {
                    Column(Modifier.fillMaxSize(), content = content)
                }
            }
        }
    }
}

@Composable
private fun SheetGlassMotionEffect(inMotion: State<Boolean>) {
    val active = inMotion.value
    DisposableEffect(active) {
        if (!active) return@DisposableEffect onDispose {}
        GlassMotion.begin()
        onDispose { GlassMotion.end() }
    }
}

@Composable
private fun SheetSystemBarOverlayEffect(coversNavigationBar: State<Boolean>, lightSurface: Boolean) {
    val active = coversNavigationBar.value
    DisposableEffect(active, lightSurface) {
        if (!active) return@DisposableEffect onDispose {}
        val token = AppSheetSystemBars.push(lightSurface)
        onDispose { AppSheetSystemBars.remove(token) }
    }
}

// Round up to 32px buckets to reuse the same blur buffer across nearby drag positions.
private fun motionBufferSize(px: Float): Int =
    (ceil(px * SheetMotionScale).toInt() + 31) and 31.inv()

@Composable
private fun AppSheetMaterial(
    backdrop: Backdrop,
    background: Color,
    surfaceHeight: () -> Int,
    corners: () -> MochiScreenCorners,
    solidFraction: () -> Float,
    inMotion: State<Boolean>,
    modifier: Modifier,
) {
    // Keep the shader mounted after the first stop at Medium, but skip it while moving.
    var mounted by remember { mutableStateOf(false) }
    if (!mounted) {
        LaunchedEffect(inMotion, solidFraction) {
            snapshotFlow { !inMotion.value && solidFraction() < SheetSolidThreshold }.first { it }
            mounted = true
        }
    }
    val motionLayer = rememberGraphicsLayer()
    val radius = with(LocalDensity.current) { 16.dp.toPx() * SheetMotionScale }
    val blur = remember(radius) { BlurEffect(radius, radius, TileMode.Clamp) }
    val coordinates = remember { mutableStateOf<LayoutCoordinates?>(null, neverEqualPolicy()) }
    val tint = background.copy(alpha = background.alpha * .48f)
    val motionTint = background.copy(alpha = background.alpha * .65f)
    Box(
        modifier
            .onGloballyPositioned { coordinates.value = it }
            .drawWithContent {
                val panelSize = Size(size.width, maxOf(size.height, surfaceHeight().toFloat()))
                if (panelSize.minDimension < 1f) return@drawWithContent
                val solid = solidFraction().coerceIn(0f, 1f)
                if (solid >= SheetSolidThreshold) {
                    drawRect(background, size = panelSize)
                    return@drawWithContent
                }
                if (inMotion.value || !mounted) {
                    val anchor = coordinates.value
                    if (anchor == null || !anchor.isAttached) {
                        drawRect(background, size = panelSize)
                        return@drawWithContent
                    }
                    val buffer = IntSize(motionBufferSize(panelSize.width), motionBufferSize(panelSize.height))
                    motionLayer.renderEffect = blur
                    motionLayer.record(this, layoutDirection, buffer) {
                        drawRect(background)
                        scale(SheetMotionScale, pivot = Offset.Zero) {
                            with(backdrop) { drawBackdrop(this@drawWithContent, anchor, null) }
                        }
                    }
                    clipRect(0f, 0f, panelSize.width, panelSize.height) {
                        scale(1f / SheetMotionScale, pivot = Offset.Zero) { drawLayer(motionLayer) }
                        drawRect(motionTint, size = panelSize)
                    }
                } else {
                    drawContent()
                    drawRect(tint, size = panelSize)
                }
                if (solid > 0f) drawRect(background, alpha = solid, size = panelSize)
            },
    ) {
        if (mounted) {
            // Only resize the full-resolution glass at rest. The outer shell owns the moving clip.
            val settled = remember { IntArray(2) }
            Box(
                Modifier.matchParentSize()
                    .layout { measurable, constraints ->
                        if (settled[0] == 0 || settled[1] == 0 ||
                            (!inMotion.value && solidFraction() < SheetSolidThreshold)
                        ) {
                            settled[0] = constraints.maxWidth
                            settled[1] = maxOf(surfaceHeight(), constraints.maxHeight)
                        }
                        val panel = measurable.measure(Constraints.fixed(settled[0], settled[1]))
                        layout(constraints.maxWidth, constraints.maxHeight) { panel.place(0, 0) }
                    }
                    .then(sheetGlassModifier(backdrop, background, corners)),
            )
        }
    }
}

@Composable
private fun sheetGlassModifier(
    backdrop: Backdrop,
    background: Color,
    corners: () -> MochiScreenCorners,
): Modifier {
    val shape = remember(corners) {
        fun corner(radius: MochiScreenCorners.() -> Float): CornerSize = object : CornerSize {
            override fun toPx(shapeSize: Size, density: Density): Float = corners().radius()
        }
        AbsoluteRoundedCornerShape(
            corner { topLeft }, corner { topRight }, corner { bottomRight }, corner { bottomLeft },
        )
    }
    if (usesMochiGlass()) return Modifier.mochiSheetGlass(backdrop, shape)
    return if (isHyperOsGlassEnabled()) {
        val glassShape = remember(corners) {
            fun corner(radius: MochiScreenCorners.() -> Float): CornerSize = object : CornerSize {
                override fun toPx(shapeSize: Size, density: Density): Float = corners().radius()
            }
            GlassShape(
                topStart = corner { topLeft },
                topEnd = corner { topRight },
                bottomEnd = corner { bottomRight },
                bottomStart = corner { bottomLeft },
            )
        }
        Modifier.glassPanel(
            backdrop = LocalMiuixBackdrop.current,
            shape = glassShape,
            material = GlassPopupDefaults.material().translucentHyperGlass(),
            stroke = null,
            shadow = null,
            shading = false,
            fallback = Modifier.clip(shape).background(background, shape),
        )
    } else {
        Modifier.drawAppGlassBackdrop(
            backdrop = backdrop,
            shape = { shape },
            useMochi = false,
            shadow = null,
            effects = {
                vibrancy()
                backdropBlur(18.dp.toPx())
                lens(12.dp.toPx(), 16.dp.toPx(), chromaticAberration = true)
            },
        )
    }
}

@Composable
internal fun Modifier.appSheetPageBackground(): Modifier {
    val color = LocalAppSheetBackground.current
    val solidFraction = LocalAppSheetSolidFraction.current
    return drawBehind { drawRect(color, alpha = solidFraction()) }
}

@Composable
internal fun sheetCardColor(preferred: Color): Color {
    val background = LocalAppSheetBackground.current
    return if (background != Color.Unspecified && background.alpha == 1f && background.luminance() >= .5f) {
        Color.White
    } else {
        preferred
    }
}

@Composable
internal fun AppSheetListCard(
    animateHeight: Boolean = true,
    content: @Composable () -> Unit,
) {
    MochiListCard(
        colors = MochiListDefaults.colors(container = sheetCardColor(MochiDefaults.groupedContainer())),
        showDividers = false,
        animateHeight = animateHeight,
        content = content,
    )
}

@Composable
internal fun AppActionSheet(
    show: Boolean,
    onDismissRequest: () -> Unit,
    title: String? = null,
    dismissEnabled: Boolean = true,
    onDismissFinished: (() -> Unit)? = null,
    containerColor: Color = Color.Unspecified,
    initiallyExpanded: Boolean = false,
    contentPadding: PaddingValues? = null,
    spaceShortContent: Boolean = false,
    summary: String? = null,
    showCloseButton: Boolean = false,
    enableDropdownNavigation: Boolean = false,
    compactControls: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    if (!enableDropdownNavigation) {
        AppMochiSheet(show, onDismissRequest, dismissEnabled, onDismissFinished, containerColor, initiallyExpanded) {
            AppActionSheetBody(
                title = title,
                dismissEnabled = dismissEnabled,
                contentPadding = contentPadding,
                spaceShortContent = spaceShortContent,
                summary = summary,
                showCloseButton = showCloseButton,
                onDismissRequest = onDismissRequest,
                content = content,
            )
        }
        return
    }

    val navigator = rememberMochiNavigator(AppSheetRootRoute)
    var page by remember { mutableStateOf<AppSheetPage?>(null) }
    LaunchedEffect(show) {
        if (!show) page = null
        if (page == null) navigator.popTo(0)
    }
    val openPage: (AppSheetPage) -> Unit = { requested ->
        if (navigator.current == AppSheetRootRoute) {
            page = requested
            navigator.push(AppSheetMenuRoute)
        }
    }
    AppMochiSheet(
        show = show,
        onDismissRequest = onDismissRequest,
        dismissEnabled = dismissEnabled,
        onDismissFinished = onDismissFinished,
        containerColor = containerColor,
        initiallyExpanded = initiallyExpanded,
        navigator = navigator,
        expandForChild = navigator.canPop,
    ) {
        val surface = LocalAppSheetBackground.current
        val styles = MochiTheme.textStyles
        val controlStyles = if (compactControls) {
            styles.copy(
                body = styles.body.copy(fontSize = 15.sp, lineHeight = 20.sp),
                subhead = styles.subhead.copy(fontSize = 13.sp, lineHeight = 18.sp),
            )
        } else {
            styles
        }
        CompositionLocalProvider(
            LocalAppSheetPageOpen provides openPage,
            LocalMochiTextStyles provides controlStyles,
            LocalTextStyle provides if (compactControls) {
                controlStyles.bodyLarge.copy(fontSize = 15.sp, lineHeight = 20.sp)
            } else {
                LocalTextStyle.current
            },
        ) {
            MochiNavHost(
                navigator = navigator,
                modifier = Modifier.fillMaxSize(),
                spec = MochiNavDefaults.spec(pushBackdrop = surface),
                windowGlass = false,
            ) { route ->
                if (route == AppSheetMenuRoute) {
                    page?.let { activePage ->
                        key(activePage) {
                            MochiSheetSubpage(activePage) {
                                if (page === activePage && navigator.current == AppSheetMenuRoute) {
                                    navigator.pop()
                                }
                            }
                        }
                    }
                } else {
                    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
                        AppActionSheetBody(
                            title = title,
                            dismissEnabled = dismissEnabled,
                            contentPadding = contentPadding,
                            spaceShortContent = spaceShortContent,
                            summary = summary,
                            showCloseButton = showCloseButton,
                            onDismissRequest = onDismissRequest,
                            content = content,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ColumnScope.AppActionSheetBody(
    title: String?,
    dismissEnabled: Boolean,
    contentPadding: PaddingValues?,
    spaceShortContent: Boolean,
    summary: String?,
    showCloseButton: Boolean,
    onDismissRequest: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    if (showCloseButton) {
        AppMochiSheetHeader(title.orEmpty(), onDismissRequest, onConfirm = null, closeEnabled = dismissEnabled)
    } else if (title != null) {
        MochiSheetHeader(title, Modifier.semantics { paneTitle = title })
    }
    val contentModifier = Modifier.align(Alignment.CenterHorizontally)
        .widthIn(max = DialogDefaults.MaxWidth)
        .padding(top = if (title == null) 6.dp else 0.dp)
    if (contentPadding == null) {
        AppMochiSheetContent(
            modifier = contentModifier,
            verticalArrangement = Arrangement.spacedBy(0.dp),
        ) {
            summary?.takeIf { it.isNotBlank() }?.let {
                Text(
                    text = it,
                    modifier = Modifier.padding(bottom = 12.dp),
                    color = MochiTheme.colorScheme.onSurfaceVariant,
                    style = MochiTheme.textStyles.bodyMedium,
                )
            }
            content()
        }
    } else {
        val spacingModifier = if (spaceShortContent) {
            Modifier.layout { measurable, constraints ->
                val body = measurable.measure(constraints)
                val topSpace = if (constraints.hasBoundedHeight) {
                    ((constraints.maxHeight - body.height) / 4).coerceIn(0, 64.dp.roundToPx())
                } else {
                    0
                }
                layout(body.width, body.height + topSpace) { body.placeRelative(0, topSpace) }
            }
        } else {
            Modifier
        }
        Column(
            modifier = contentModifier.fillMaxWidth()
                .then(spacingModifier)
                .verticalScroll(rememberScrollState())
                .padding(contentPadding.withSheetBottomInset()),
            content = content,
        )
    }
}

@Composable
private fun MochiSheetSubpage(
    page: AppSheetPage,
    onBack: () -> Unit,
) {
    AppMochiSheetScaffold(
        modifier = Modifier.fillMaxSize().appSheetPageBackground(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
        header = {
            AppMochiSheetHeader(
                title = page.title,
                onClose = onBack,
                onBack = onBack,
                onConfirm = null,
            )
        },
    ) {
        page.content(this, onBack)
    }
}

@Composable
private fun MochiSheetMenuRows(items: List<DropdownItem>, onSelection: () -> Unit) {
    AppSheetListCard {
        for (item in items) {
            MochiSheetListRow(
                title = item.text,
                checked = item.selected,
                enabled = item.enabled,
                leading = item.icon?.let { icon -> { icon(Modifier.size(28.dp)) } },
                onClick = {
                    item.onClick?.invoke()
                    onSelection()
                },
            )
        }
    }
}

@Composable
internal fun MochiSheetDropdown(
    items: List<DropdownItem>,
    title: String,
    enabled: Boolean = true,
    dismissOnSelection: Boolean = true,
    anchor: @Composable (onClick: () -> Unit, enabled: Boolean) -> Unit,
) {
    MochiSheetPageLink(title, enabled && items.isNotEmpty(), anchor) { onBack ->
        MochiSheetMenuRows(items) { if (dismissOnSelection) onBack() }
    }
}

@Composable
internal fun MochiSheetPageLink(
    title: String,
    enabled: Boolean,
    anchor: @Composable (onClick: () -> Unit, enabled: Boolean) -> Unit,
    content: @Composable ColumnScope.(onBack: () -> Unit) -> Unit,
) {
    var fallbackOpen by remember { mutableStateOf(false) }
    val openInParent = LocalAppSheetPageOpen.current
    val latestContent by rememberUpdatedState(content)
    anchor(
        {
            if (enabled) {
                if (openInParent != null) {
                    openInParent(AppSheetPage(title) { onBack -> latestContent(this, onBack) })
                } else {
                    fallbackOpen = true
                }
            }
        },
        enabled,
    )
    if (openInParent == null) {
        AppMochiSheet(
            show = fallbackOpen,
            onDismissRequest = { fallbackOpen = false },
            initiallyExpanded = true,
        ) {
            MochiSheetSubpage(AppSheetPage(title, content)) { fallbackOpen = false }
        }
    }
}

@Composable
internal fun MochiSheetChoice(
    title: String,
    items: List<String>,
    selectedIndex: Int,
    enabled: Boolean = true,
    showValueAsSubtitle: Boolean = false,
    onSelect: (Int) -> Unit,
) {
    MochiSheetDropdown(
        items = items.mapIndexed { index, item ->
            DropdownItem(item, selected = index == selectedIndex, onClick = { onSelect(index) })
        },
        title = title,
        enabled = enabled,
    ) { toggle, available ->
        val selected = items.getOrNull(selectedIndex)
        MochiSheetListRow(
            title = title,
            subtitle = selected.takeIf { showValueAsSubtitle },
            value = selected.takeUnless { showValueAsSubtitle },
            chevron = true,
            enabled = available,
            onClick = toggle,
        )
    }
}

@Composable
internal fun AppMochiSheetHeader(
    title: String,
    onClose: () -> Unit,
    onConfirm: (() -> Unit)?,
    closeEnabled: Boolean = true,
    confirmEnabled: Boolean = true,
    confirmLabel: String = tr("确定", "确定"),
    navigationIcon: (@Composable () -> Unit)? = null,
    onBack: (() -> Unit)? = null,
    trailingActions: (@Composable () -> Unit)? = null,
) {
    val navigationLabel = if (onBack == null) tr("app_material_close", "关闭") else tr("app_material_back", "返回上一级")
    val barColors = MochiButtonDefaults.barColors()
    MochiSheetHeader(
        title = title,
        modifier = Modifier.semantics { if (title.isNotEmpty()) paneTitle = title },
        navigationIcon = navigationIcon ?: {
            MochiBarIconButton(
                onClick = onBack ?: onClose,
                enabled = closeEnabled,
                colors = barColors,
                modifier = Modifier.semantics { contentDescription = navigationLabel },
                navId = "sheet.leading",
                contentKey = if (onBack == null) "close" else "back",
            ) { SheetActionIcon(check = false, back = onBack != null) }
        },
        actions = trailingActions ?: onConfirm?.let { confirm ->
            {
                MochiBarIconButton(
                    onClick = confirm,
                    enabled = confirmEnabled,
                    colors = MochiButtonDefaults.colors(MochiButtonStyle.Filled),
                    modifier = Modifier.semantics { contentDescription = confirmLabel },
                    navId = "sheet.trailing",
                    contentKey = "confirm",
                ) { SheetActionIcon(check = true) }
            }
        },
    )
}

@Composable
private fun SheetActionIcon(check: Boolean, back: Boolean = false) {
    val color = LocalContentColor.current
    Canvas(Modifier.size(22.dp)) {
        fun segment(x1: Float, y1: Float, x2: Float, y2: Float) {
            fun x(fraction: Float) = size.width * if (back && layoutDirection == LayoutDirection.Rtl) 1f - fraction else fraction
            drawLine(
                color,
                Offset(x(x1), size.height * y1),
                Offset(x(x2), size.height * y2),
                strokeWidth = 2.dp.toPx(),
                cap = StrokeCap.Round,
            )
        }
        if (check) {
            segment(.20f, .50f, .42f, .72f)
            segment(.42f, .72f, .81f, .30f)
        } else if (back) {
            segment(.61f, .24f, .35f, .50f)
            segment(.35f, .50f, .61f, .76f)
        } else {
            segment(.25f, .25f, .75f, .75f)
            segment(.25f, .75f, .75f, .25f)
        }
    }
}

@Composable
internal fun MochiFormField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    label: String = "",
    useLabelAsPlaceholder: Boolean = false,
    enabled: Boolean = true,
    singleLine: Boolean = false,
    maxLines: Int = if (singleLine) 1 else 6,
    secure: Boolean = false,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (label.isNotEmpty() && !useLabelAsPlaceholder) {
            Text(label, style = MochiTheme.textStyles.bodyMedium, color = MochiTheme.colorScheme.onSurfaceVariant)
        }
        MochiTextField(
            value = value,
            onValueChange = onValueChange,
            modifier = modifier.fillMaxWidth(),
            placeholder = label,
            enabled = enabled,
            singleLine = singleLine,
            maxLines = maxLines,
            secure = secure,
            clearButton = false,
            keyboardOptions = keyboardOptions,
            keyboardActions = keyboardActions,
        )
    }
}

@Composable
private fun glassSheetForeground(): Color =
    if (MiuixTheme.colorScheme.surface.luminance() > .5f) Color(0xFF191919) else Color.White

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
    val foreground = glassSheetForeground()
    AppMochiSheet(
        show = show,
        onDismissRequest = onDismissRequest,
        onDismissFinished = onDismissFinished,
    ) {
        if (title != null && subtitle == null && headerEndAction == null) {
            AppMochiSheetHeader(
                title = title,
                onClose = onDismissRequest,
                onConfirm = null,
            )
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .imePadding()
                    .padding(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 16.dp + LocalAppSheetBottomInset.current),
                content = content,
            )
        } else {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .imePadding()
                    .padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 16.dp + LocalAppSheetBottomInset.current),
            ) {
                if (title != null || subtitle != null || headerEndAction != null) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            title?.let {
                                MiuixText(
                                    text = it,
                                    style = MiuixTheme.textStyles.title3,
                                    fontWeight = FontWeight.SemiBold,
                                    color = foreground,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            subtitle?.let {
                                MiuixText(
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
}

private const val SHEET_PROGRESSIVE_BLUR_RADIUS = 6.0f
private const val SHEET_PROGRESSIVE_BLUR_FADE_START = 0.20f
private const val SHEET_PROGRESSIVE_OVERLAY_ALPHA = 0.88f
private val SHEET_PROGRESSIVE_BLUR_EXTRA_HEIGHT = 28.dp

/**
 * Full-bleed scrollable Mochi Sheet where scrolling content passes behind
 * top header and bottom edge regions softened by MIUIX progressiveTextureBlur.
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
    val foreground = glassSheetForeground()
    val light = MiuixTheme.colorScheme.surface.luminance() > .5f
    val sheetBaseColor = if (light) Color(0xFFF5F5F5) else Color(0xFF202022)
    val density = LocalDensity.current
    // miuix 0.9.5-rc06 removed the content-drawing lambda: backgroundColor is painted before
    // the captured content, which the backdrop records itself (see LayerBackdropModifier).
    val progressiveBackdrop = rememberMiuixLayerBackdrop(backgroundColor = sheetBaseColor)
    val glassBottomBackdrop = rememberLayerBackdrop {
        drawRect(sheetBaseColor)
        drawContent()
    }
    var headerHeightPx by remember { mutableIntStateOf(0) }
    var bottomBarHeightPx by remember { mutableIntStateOf(0) }
    val headerHeightDp = with(density) { headerHeightPx.toDp() }
    val bottomBarHeightDp = with(density) { bottomBarHeightPx.toDp() }

    AppMochiSheet(
        show = show,
        onDismissRequest = onDismissRequest,
        onDismissFinished = onDismissFinished,
        initiallyExpanded = true,
    ) {
        val navBottom = LocalAppSheetBottomInset.current
        val bottomContentPadding = if (bottomBar != null) {
            maxOf(navBottom + 16.dp, bottomBarHeightDp + 8.dp)
        } else {
            navBottom + 16.dp
        }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .imePadding(),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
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
                        .padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 12.dp),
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
                                    MiuixText(
                                        text = it,
                                        style = MiuixTheme.textStyles.title3,
                                        fontWeight = FontWeight.SemiBold,
                                        color = foreground,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                subtitle?.let {
                                    MiuixText(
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

            if (bottomBar != null) {
                CompositionLocalProvider(
                    LocalMiuixBackdrop provides progressiveBackdrop,
                    LocalToolbarBackdrop provides glassBottomBackdrop,
                ) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .padding(bottom = navBottom)
                            .onSizeChanged { bottomBarHeightPx = it.height },
                        content = bottomBar,
                    )
                }
            }
        }
    }
}
