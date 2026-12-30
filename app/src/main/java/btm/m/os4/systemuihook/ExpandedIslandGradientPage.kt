// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 btm_m
package btm.m.os4.systemuihook

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color as ComposeColor
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import btm.m.os4.systemuihook.InterfaceSwitchPreference as SwitchPreference
import top.yukonga.miuix.kmp.basic.ColorPalette
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.util.Locale
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

private data class GradientColorTarget(
    val title: String,
    val color: Int,
    val defaultColor: Int,
    val onSave: (Int) -> Unit,
)

@Composable
internal fun IslandExpandedGradientPage(back: () -> Unit) {
    val context = LocalContext.current
    val service by HookApplication.service.collectAsStateWithLifecycle()
    val store = remember(context) { ExpandedIslandGradientSettingsStore(context) }
    var state by remember { mutableStateOf(store.settings) }
    var editingColor by remember { mutableStateOf<GradientColorTarget?>(null) }
    val changed = LocalNotificationSettingsChanged.current

    DisposableEffect(store) {
        val preferences = context.getSharedPreferences(REMOTE_PREFERENCE_GROUP, Context.MODE_PRIVATE)
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == null || key.startsWith(EXPANDED_ISLAND_GRADIENT_PREFIX)) {
                store.reload()
                state = store.settings
            }
        }
        preferences.registerOnSharedPreferenceChangeListener(listener)
        onDispose { preferences.unregisterOnSharedPreferenceChangeListener(listener) }
    }

    LaunchedEffect(service) {
        service?.let {
            store.syncRemote(it)
            state = store.settings
        }
    }

    fun update(transform: (ExpandedIslandGradientSettings) -> ExpandedIslandGradientSettings) {
        val before = store.settings
        store.update(service, transform)
        state = store.settings
        if (before != state) changed()
    }

    AppPage(
        tr("expandedIslandGradientPage", "展开态背景渐变"),
        back,
        restartScopes = setOf(ScopeApplication.SYSTEM_UI),
    ) { p, scroll ->
        AppList(p, scroll, 28) {
            item {
                Group(tr("expandedIslandGradientMasterGroup", "线性渐变")) {
                    SwitchPreference(
                        title = tr("expandedIslandGradientEnabled", "启用展开态背景渐变"),
                        summary = tr(
                            "expandedIslandGradientEnabledSummary",
                            "在超级岛展开态液态玻璃之上叠加线性渐变，默认由顶部纯黑平滑过渡至底部透明",
                        ),
                        checked = state.enabled,
                        onCheckedChange = { enabled -> update { it.copy(enabled = enabled) } },
                    )
                }
            }
            item {
                AnimatedVisibility(
                    visible = state.enabled,
                    enter = fadeIn(tween(180)) + scaleIn(tween(180), initialScale = .96f),
                    exit = fadeOut(tween(140)) + scaleOut(tween(140), targetScale = .96f),
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(28.dp)) {
                        Group(tr("expandedIslandGradientPreviewGroup", "效果预览")) {
                            ExpandedIslandGradientPreview(state)
                        }
                        Group(tr("expandedIslandGradientOverallGroup", "整体参数")) {
                            ParameterIntSlide(
                                title = tr("expandedIslandGradientOpacity", "渐变总不透明度"),
                                value = state.opacity,
                                range = 0..100,
                                suffix = "%",
                                defaultValue = EXPANDED_ISLAND_GRADIENT_DEFAULT_OPACITY,
                            ) { opacity -> update { it.copy(opacity = opacity) } }
                            ParameterIntSlide(
                                title = tr("expandedIslandGradientAngle", "渐变方向角度"),
                                value = state.angle,
                                range = 0..360,
                                suffix = "°",
                                defaultValue = EXPANDED_ISLAND_GRADIENT_DEFAULT_ANGLE,
                            ) { angle -> update { it.copy(angle = angle) } }
                        }
                        Group(tr("expandedIslandGradientStartGroup", "起始色标")) {
                            ExpandedIslandGradientColorRow(
                                title = tr("expandedIslandGradientStartColor", "起始颜色"),
                                color = state.startColor,
                                onClick = {
                                    editingColor = GradientColorTarget(
                                        title = tr("expandedIslandGradientStartColor", "起始颜色"),
                                        color = state.startColor,
                                        defaultColor = EXPANDED_ISLAND_GRADIENT_DEFAULT_START_COLOR,
                                        onSave = { picked -> update { it.copy(startColor = picked) } },
                                    )
                                },
                            )
                            ParameterIntSlide(
                                title = tr("expandedIslandGradientStartAlpha", "起始不透明度"),
                                value = state.startAlpha,
                                range = 0..100,
                                suffix = "%",
                                defaultValue = EXPANDED_ISLAND_GRADIENT_DEFAULT_START_ALPHA,
                            ) { alpha -> update { it.copy(startAlpha = alpha) } }
                            ParameterIntSlide(
                                title = tr("expandedIslandGradientStartPosition", "起始位置"),
                                value = state.startPosition,
                                range = 0..100,
                                suffix = "%",
                                defaultValue = EXPANDED_ISLAND_GRADIENT_DEFAULT_START_POSITION,
                            ) { pos -> update { it.copy(startPosition = pos) } }
                        }
                        Group(tr("expandedIslandGradientEndGroup", "结束色标")) {
                            ExpandedIslandGradientColorRow(
                                title = tr("expandedIslandGradientEndColor", "结束颜色"),
                                color = state.endColor,
                                onClick = {
                                    editingColor = GradientColorTarget(
                                        title = tr("expandedIslandGradientEndColor", "结束颜色"),
                                        color = state.endColor,
                                        defaultColor = EXPANDED_ISLAND_GRADIENT_DEFAULT_END_COLOR,
                                        onSave = { picked -> update { it.copy(endColor = picked) } },
                                    )
                                },
                            )
                            ParameterIntSlide(
                                title = tr("expandedIslandGradientEndAlpha", "结束不透明度"),
                                value = state.endAlpha,
                                range = 0..100,
                                suffix = "%",
                                defaultValue = EXPANDED_ISLAND_GRADIENT_DEFAULT_END_ALPHA,
                            ) { alpha -> update { it.copy(endAlpha = alpha) } }
                            ParameterIntSlide(
                                title = tr("expandedIslandGradientEndPosition", "结束位置"),
                                value = state.endPosition,
                                range = 0..100,
                                suffix = "%",
                                defaultValue = EXPANDED_ISLAND_GRADIENT_DEFAULT_END_POSITION,
                            ) { pos -> update { it.copy(endPosition = pos) } }
                        }
                        Group(tr("expandedIslandGradientActionsGroup", "快捷操作")) {
                            SharedViewArrowPreference(
                                title = tr("expandedIslandGradientReset", "恢复默认参数"),
                                summary = tr("expandedIslandGradientResetSummary", "恢复顶部 #000000 (100%) 至底部 #737373 (0%) 线性渐变"),
                                onClick = { update { it.resetParameters() } },
                            )
                        }
                    }
                }
            }
        }
    }

    editingColor?.let { target ->
        ExpandedIslandGradientColorSheet(
            title = target.title,
            initialColor = target.color,
            defaultColor = target.defaultColor,
            onDismiss = { editingColor = null },
            onSave = { saved ->
                target.onSave(saved)
                editingColor = null
            },
        )
    }
}

@Composable
private fun ExpandedIslandGradientPreview(settings: ExpandedIslandGradientSettings) {
    val cardShape = RoundedCornerShape(28.dp)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(16.dp)
            .height(148.dp)
            .clip(cardShape)
            .background(
                Brush.linearGradient(
                    colors = listOf(
                        ComposeColor(0xFF4F7558),
                        ComposeColor(0xFF6B8F67),
                        ComposeColor(0xFF8AA87E),
                        ComposeColor(0xFF5D7A5B),
                    ),
                    start = Offset.Zero,
                    end = Offset(900f, 420f),
                ),
            )
            .border(1.dp, ComposeColor.White.copy(alpha = 0.32f), cardShape),
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            if (w <= 0f || h <= 0f || settings.opacity <= 0) return@Canvas
            val cx = w * 0.5f
            val cy = h * 0.5f
            val rad = Math.toRadians(settings.angle.toDouble())
            val dx = sin(rad).toFloat()
            val dy = cos(rad).toFloat()
            val halfSpan = (abs(dx) * w + abs(dy) * h) * 0.5f
            val start = Offset(cx - dx * halfSpan, cy - dy * halfSpan)
            val end = Offset(cx + dx * halfSpan, cy + dy * halfSpan)
            var p0 = settings.startPosition / 100f
            var p1 = settings.endPosition / 100f
            var c0 = ComposeColor(settings.resolvedStartArgb())
            var c1 = ComposeColor(settings.resolvedEndArgb())
            if (p0 > p1) {
                val tmpP = p0; p0 = p1; p1 = tmpP
                val tmpC = c0; c0 = c1; c1 = tmpC
            } else if (p0 == p1) {
                if (p1 < 1f) p1 = (p1 + 0.0001f).coerceAtMost(1f)
                else p0 = (p0 - 0.0001f).coerceAtLeast(0f)
            }
            drawRect(
                brush = Brush.linearGradient(
                    colorStops = arrayOf(p0 to c0, p1 to c1),
                    start = start,
                    end = end,
                ),
            )
        }
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 18.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(42.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(ComposeColor.White.copy(alpha = 0.22f)),
                )
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Box(
                        modifier = Modifier
                            .size(width = 112.dp, height = 10.dp)
                            .clip(RoundedCornerShape(5.dp))
                            .background(ComposeColor.White.copy(alpha = 0.88f)),
                    )
                    Box(
                        modifier = Modifier
                            .size(width = 68.dp, height = 8.dp)
                            .clip(RoundedCornerShape(4.dp))
                            .background(ComposeColor.White.copy(alpha = 0.56f)),
                    )
                }
            }
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(6.dp)
                        .clip(RoundedCornerShape(3.dp))
                        .background(ComposeColor.White.copy(alpha = 0.28f)),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(0.62f)
                            .height(6.dp)
                            .clip(RoundedCornerShape(3.dp))
                            .background(ComposeColor.White.copy(alpha = 0.86f)),
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Spacer(Modifier.size(14.dp).clip(CircleShape).background(ComposeColor.White.copy(alpha = 0.72f)))
                    Spacer(Modifier.size(20.dp).clip(CircleShape).background(ComposeColor.White.copy(alpha = 0.92f)))
                    Spacer(Modifier.size(14.dp).clip(CircleShape).background(ComposeColor.White.copy(alpha = 0.72f)))
                }
            }
        }
    }
}

@Composable
private fun ExpandedIslandGradientColorRow(
    title: String,
    color: Int,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MiuixTheme.textStyles.headline1, color = MiuixTheme.colorScheme.onSurface)
            Text(
                String.format(Locale.US, "#%06X", color and 0x00FFFFFF),
                style = MiuixTheme.textStyles.body2,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
        }
        Box(
            Modifier
                .size(28.dp)
                .background(MiuixTheme.colorScheme.outline.copy(alpha = .45f), CircleShape)
                .padding(2.dp)
                .background(ComposeColor(color or 0xFF000000.toInt()), CircleShape),
        )
    }
}

@Composable
private fun ExpandedIslandGradientColorSheet(
    title: String,
    initialColor: Int,
    defaultColor: Int,
    onDismiss: () -> Unit,
    onSave: (Int) -> Unit,
) {
    var draftColor by remember(initialColor) { mutableIntStateOf(initialColor or 0xFF000000.toInt()) }
    var hexText by remember(initialColor) {
        mutableStateOf(String.format(Locale.US, "%06X", initialColor and 0x00FFFFFF))
    }

    fun setDraft(rgbColor: Int) {
        val opaque = rgbColor or 0xFF000000.toInt()
        draftColor = opaque
        hexText = String.format(Locale.US, "%06X", opaque and 0x00FFFFFF)
    }

    AppMochiSheet(show = true, onDismissRequest = onDismiss, initiallyExpanded = true) {
        AppMochiSheetHeader(
            title = title,
            onClose = onDismiss,
            onConfirm = { onSave(draftColor) },
            confirmLabel = tr("保存", "保存"),
        )
        AppMochiSheetContent(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(title, modifier = Modifier.weight(1f), style = MiuixTheme.textStyles.body1, fontWeight = FontWeight.Medium)
                Box(
                    Modifier
                        .size(28.dp)
                        .background(MiuixTheme.colorScheme.outline.copy(alpha = .45f), CircleShape)
                        .padding(2.dp)
                        .background(ComposeColor(draftColor), CircleShape),
                )
            }
            ColorPalette(
                color = ComposeColor(draftColor),
                onColorChanged = { picked -> setDraft(picked.toArgb()) },
                modifier = Modifier.fillMaxWidth(),
            )
            MochiFormField(
                value = hexText,
                onValueChange = { raw ->
                    val cleaned = raw.trim().removePrefix("#").uppercase(Locale.US)
                        .filter { it in '0'..'9' || it in 'A'..'F' }.take(6)
                    hexText = cleaned
                    if (cleaned.length == 6) {
                        runCatching { cleaned.toLong(16).toInt() }.onSuccess { rgb ->
                            draftColor = (rgb and 0x00FFFFFF) or 0xFF000000.toInt()
                        }
                    }
                },
                label = "RGB Hex (RRGGBB)",
                singleLine = true,
            )
            GlassDialogButton(onClick = { setDraft(defaultColor) }, modifier = Modifier.fillMaxWidth()) {
                Text(tr("恢复默认", "恢复默认"))
            }
        }
    }
}
