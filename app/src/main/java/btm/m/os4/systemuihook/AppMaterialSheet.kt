// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.os4.systemuihook

import android.content.Context
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.libxposed.service.XposedService
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import ui.feice.mochi.navigation.MochiNavDefaults
import ui.feice.mochi.navigation.MochiNavHost
import ui.feice.mochi.navigation.MochiNavigator
import ui.feice.mochi.navigation.rememberMochiNavigator

private const val MaterialPage = "material"
private const val LiquidGlassVersionPage = "liquid-glass-version"

@Composable
internal fun AppGlassMaterialPreference(service: XposedService?) {
    val context = LocalContext.current
    val prefs = remember(context) { context.getSharedPreferences(REMOTE_PREFERENCE_GROUP, Context.MODE_PRIVATE) }
    val material = LocalAppGlassMaterial.current
    val version = LocalAppLiquidGlassVersion.current
    val title = tr("appGlassMaterial", "材质")
    var showMaterialSheet by rememberSaveable { mutableStateOf(false) }
    var materialSheetSession by rememberSaveable { mutableIntStateOf(0) }
    val materialNavigator = key(materialSheetSession) { rememberMochiNavigator(MaterialPage) }

    InterfaceArrowPreference(
        title = title,
        summary = tr(material.labelKey, material.label),
        onClick = { showMaterialSheet = true },
    )

    AppMaterialSheet(
        show = showMaterialSheet,
        title = title,
        navigator = materialNavigator,
        material = material,
        liquidVersion = version,
        onDismiss = { showMaterialSheet = false },
        onDismissFinished = { materialSheetSession++ },
        onMaterialSelect = { next -> AppGlassMaterialSettings.save(prefs, service, next) },
        onVersionSelect = { next -> AppLiquidGlassVersionSettings.save(prefs, service, next) },
    )
}

@Composable
private fun AppMaterialSheet(
    show: Boolean,
    title: String,
    navigator: MochiNavigator,
    material: AppGlassMaterial,
    liquidVersion: AppLiquidGlassVersion,
    onDismiss: () -> Unit,
    onDismissFinished: () -> Unit,
    onMaterialSelect: (AppGlassMaterial) -> Unit,
    onVersionSelect: (AppLiquidGlassVersion) -> Unit,
) {
    AppMochiSheet(
        show = show,
        onDismissRequest = onDismiss,
        onDismissFinished = onDismissFinished,
        navigator = navigator,
        expandForChild = navigator.canPop,
        extendContentBehindNavigationBar = false,
    ) {
        val versionTitle = tr("app_liquid_glass_version", "Liquid Glass 版本")
        val surface = LocalAppSheetBackground.current
        MochiNavHost(
            navigator = navigator,
            modifier = Modifier.fillMaxSize(),
            spec = MochiNavDefaults.spec(pushBackdrop = surface),
            windowGlass = false,
        ) { page ->
            val versionPage = page == LiquidGlassVersionPage
            AppMochiSheetScaffold(
                modifier = Modifier.fillMaxSize().appSheetPageBackground(),
                contentPadding = PaddingValues(16.dp),
                header = {
                    AppMochiSheetHeader(
                        title = if (versionPage) versionTitle else title,
                        onClose = onDismiss,
                        onBack = if (versionPage) {
                            { if (navigator.current == LiquidGlassVersionPage) navigator.pop() }
                        } else null,
                        onConfirm = null,
                    )
                },
            ) {
                Column(
                    modifier = Modifier.align(Alignment.CenterHorizontally).widthIn(max = 360.dp).fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(20.dp),
                ) {
                    if (versionPage) {
                        LiquidGlassVersionPreviews(liquidVersion, onVersionSelect)
                    } else {
                        MaterialPreviews(material, liquidVersion, onMaterialSelect)
                        if (material == AppGlassMaterial.GLASS) {
                            AppSheetListCard(animateHeight = false) {
                                MochiSheetListRow(
                                    title = versionTitle,
                                    value = tr(liquidVersion.labelKey, liquidVersion.id),
                                    chevron = true,
                                    onClick = { if (!navigator.canPop) navigator.push(LiquidGlassVersionPage) },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MaterialPreviews(
    material: AppGlassMaterial,
    liquidVersion: AppLiquidGlassVersion,
    onSelect: (AppGlassMaterial) -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth().selectableGroup(),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        AppearancePreviewTile(
            drawableRes = liquidVersion.previewDrawable(),
            label = tr(AppGlassMaterial.GLASS.labelKey, AppGlassMaterial.GLASS.label),
            selected = material == AppGlassMaterial.GLASS,
            previewAspectRatio = 2f,
            onClick = { if (material != AppGlassMaterial.GLASS) onSelect(AppGlassMaterial.GLASS) },
        )
        AppearancePreviewTile(
            drawableRes = R.drawable.material_preview_hyper,
            label = tr(AppGlassMaterial.HYPER_OS_GLASS.labelKey, AppGlassMaterial.HYPER_OS_GLASS.label),
            selected = material == AppGlassMaterial.HYPER_OS_GLASS,
            previewAspectRatio = 2f,
            onClick = { if (material != AppGlassMaterial.HYPER_OS_GLASS) onSelect(AppGlassMaterial.HYPER_OS_GLASS) },
        )
    }
}

@Composable
private fun LiquidGlassVersionPreviews(
    version: AppLiquidGlassVersion,
    onSelect: (AppLiquidGlassVersion) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        AppLiquidGlassVersion.entries.forEach { option ->
            AppearancePreviewTile(
                drawableRes = option.previewDrawable(),
                label = tr(option.labelKey, option.id),
                selected = version == option,
                modifier = Modifier.weight(1f),
                onClick = { if (version != option) onSelect(option) },
            )
        }
    }
}

private fun AppLiquidGlassVersion.previewDrawable(): Int = when (this) {
    AppLiquidGlassVersion.V26 -> R.drawable.material_preview_liquid_26
    AppLiquidGlassVersion.V27 -> R.drawable.material_preview_liquid_27
}

@Composable
private fun AppearancePreviewTile(
    drawableRes: Int,
    label: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    previewBackground: Color = Color.Transparent,
    imageFraction: Float = 1f,
    previewAspectRatio: Float = 1f,
    onClick: () -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    val interactionSource = remember { MutableInteractionSource() }
    val focused by interactionSource.collectIsFocusedAsState()
    val borderColor by animateColorAsState(
        targetValue = when {
            selected -> colors.primary
            focused -> colors.onBackground.copy(alpha = 0.6f)
            else -> Color.Transparent
        },
        animationSpec = tween(180),
        label = "appearance-preview-border",
    )
    val labelColor by animateColorAsState(
        targetValue = if (selected) colors.primary else colors.onBackground,
        animationSpec = tween(180),
        label = "appearance-preview-label",
    )
    val outerShape = SmoothRoundedCornerShape(28.dp, smoothing = 0.6f)
    val innerShape = SmoothRoundedCornerShape(23.dp, smoothing = 0.6f)

    Column(
        modifier = modifier
            .selectable(
                selected = selected,
                interactionSource = interactionSource,
                indication = null,
                role = Role.RadioButton,
                onClick = onClick,
            ),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(previewAspectRatio)
                .border(width = if (focused) 4.dp else 2.5.dp, color = borderColor, shape = outerShape)
                .padding(5.dp)
                .clip(innerShape)
                .background(previewBackground),
            contentAlignment = Alignment.Center,
        ) {
            Image(
                painter = painterResource(drawableRes),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(imageFraction),
            )
        }
        Spacer(Modifier.height(10.dp))
        Text(
            text = label,
            style = MiuixTheme.textStyles.body1,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            color = labelColor,
            textAlign = TextAlign.Center,
        )
    }
}
