// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.os4.systemuihook

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import btm.m.os4.systemuihook.SeamlessCard as Card

internal fun legendaryImageTitle(leicaUi: Boolean) = if (leicaUi) {
    tr("legend_leica_title", "徕卡一瞬影像参数调整")
} else {
    tr("legend_title", "传奇一瞬影像参数调整")
}

private fun LegendarySection.title() = when (this) {
    LegendarySection.BASIC -> tr("legend_basic", "拍摄效果")
    LegendarySection.TONE -> tr("legend_tone", "明暗层次")
    LegendarySection.COLOR -> tr("legend_color", "色彩微调")
    LegendarySection.MONO -> tr("legend_mono", "黑白通道混合")
    LegendarySection.LOCAL -> tr("legend_local", "本地二次处理")
    LegendarySection.TEXTURE -> tr("legend_texture", "细节与色彩")
    LegendarySection.LIGHT -> tr("legend_light", "光影与镜头效果")
}

private fun LegendaryControl.title() = when (this) {
    LegendaryControl.EXPOSURE -> tr("legend_exposure", "曝光补偿")
    LegendaryControl.CONTRAST -> tr("legend_contrast", "对比度")
    LegendaryControl.SATURATION -> tr("legend_saturation", "饱和度")
    LegendaryControl.WARMTH -> tr("legend_warmth", "冷暖色调")
    LegendaryControl.SHADOWS -> tr("legend_shadows", "阴影")
    LegendaryControl.MIDTONES -> tr("legend_midtones", "中间调")
    LegendaryControl.HIGHLIGHTS -> tr("legend_highlights", "高光")
    LegendaryControl.BLACKS -> tr("legend_blacks", "黑色色阶")
    LegendaryControl.WHITES -> tr("legend_whites", "白色色阶")
    LegendaryControl.VIBRANCE -> tr("legend_vibrance", "自然饱和度")
    LegendaryControl.TINT -> tr("legend_tint", "色调（绿到洋红）")
    LegendaryControl.SHADOW_WARMTH -> tr("legend_shadow_warmth", "阴影冷暖")
    LegendaryControl.HIGHLIGHT_WARMTH -> tr("legend_highlight_warmth", "高光冷暖")
    LegendaryControl.RED -> tr("legend_red", "红色亮度")
    LegendaryControl.GREEN -> tr("legend_green", "绿色亮度")
    LegendaryControl.BLUE -> tr("legend_blue", "蓝色亮度")
    LegendaryControl.STRENGTH -> tr("legend_strength", "处理强度")
    LegendaryControl.DETAIL -> tr("legend_detail", "纹理")
    LegendaryControl.GRAIN -> tr("legend_grain", "颗粒感")
    LegendaryControl.CLARITY -> tr("legend_clarity", "局部对比度")
    LegendaryControl.SHARPNESS -> tr("legend_sharpness", "边缘锐度")
    LegendaryControl.SKIN_PROTECTION -> tr("legend_skin_protection", "肤色保护")
    LegendaryControl.COLOR_DENSITY -> tr("legend_color_density", "色彩浓度")
    LegendaryControl.SHADOW_LIFT -> tr("legend_shadow_lift", "阴影提亮")
    LegendaryControl.HIGHLIGHT_COMPRESSION -> tr("legend_highlight_compression", "高光压缩")
    LegendaryControl.HALATION -> tr("legend_halation", "高光光晕")
    LegendaryControl.BLOOM -> tr("legend_bloom", "柔光扩散")
    LegendaryControl.VIGNETTE -> tr("legend_vignette", "暗角")
}

@Composable
internal fun LegendaryImagePage(
    camera: CameraSettings,
    updateCamera: ((CameraSettings) -> CameraSettings) -> Unit,
    back: () -> Unit,
) {
    val tabs = LegendaryModel.entries.map { model ->
        when (model) {
            LegendaryModel.M3 -> if (camera.leicaUi) tr("legend_m3", "M3") else tr("legend_bw_film", "B&W film")
            LegendaryModel.M9 -> if (camera.leicaUi) tr("legend_m9", "M9") else tr("legend_ccd", "CCD")
            LegendaryModel.M10R -> if (camera.leicaUi) tr("legend_m10r", "M10-R") else tr("legend_cmos", "CMOS")
        }
    }
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val model = LegendaryModel.entries[tab]
    val settings = camera.legendary
    var resetLocal by remember { mutableStateOf<Boolean?>(null) }
    fun update(transform: (LegendaryImageSettings) -> LegendaryImageSettings) =
        updateCamera { it.copy(legendary = transform(it.legendary)) }

    AppPage(
        legendaryImageTitle(camera.leicaUi), back,
        restartScopes = setOf(ScopeApplication.CAMERA, ScopeApplication.GALLERY, ScopeApplication.MEDIA_EDITOR),
        header = { SoftGlassHeaderTabs(tabs, tab) { tab = it } },
    ) { padding, scroll ->
        key(model) {
            AppList(padding, scroll, 28) {
                for (local in listOf(false, true)) {
                    val controls = LegendaryControl.entries.filter { it.supports(model) && it.local == local }
                    if (controls.isEmpty()) continue
                    val sections = controls.groupBy { it.section }
                    val primary = if (local) LegendarySection.LOCAL else LegendarySection.BASIC
                    item(key = primary.name) {
                        Group(primary.title()) {
                            LegendaryHint(when {
                                local -> tr("legend_local_hint", "仅用于相册编辑中的「本地处理」。强度为 0% 时保留原图。")
                                !camera.masterEnabled || !camera.allXiaomi18Features ->
                                    tr("legend_disabled", "启用相机模块和「解锁 Xiaomi 18 系列相机所有功能」后，拍摄参数才会生效。")
                                else -> tr("legend_camera_hint", "仅影响模块模拟的取景和成片。重启相机后生效。点击数值可精调或恢复默认。")
                            })
                            LegendarySliders(model, settings, sections.getValue(primary), ::update)
                            if (local && settings[model, LegendaryControl.STRENGTH] > 0 &&
                                (settings[model, LegendaryControl.GRAIN] != 100 || settings[model, LegendaryControl.STRENGTH] < 100)
                            ) {
                                LegendaryHint(tr("legend_native_hint", "自定义处理强度或颗粒感时，使用模块算法代替系统的最后一步精修。"))
                            }
                        }
                    }
                    item(key = primary.name + "_advanced") {
                        Card(Modifier.fillMaxWidth(), cornerRadius = 26.dp, insideMargin = PaddingValues(0.dp)) {
                            for ((section, group) in sections) {
                                if (section == primary) continue
                                key(section) {
                                    var expanded by rememberSaveable { mutableStateOf(false) }
                                    BasicComponent(
                                        title = section.title(),
                                        summary = if (expanded) null else group.joinToString(tr("legend_separator", "、")) { it.title() },
                                        onClick = { expanded = !expanded },
                                        endActions = {
                                            Text(
                                                if (expanded) tr("legend_collapse", "收起") else tr("legend_expand", "展开"),
                                                style = MiuixTheme.textStyles.body2, color = MiuixTheme.colorScheme.primary,
                                            )
                                        },
                                    )
                                    if (expanded) {
                                        if (section == LegendarySection.MONO) {
                                            LegendaryHint(tr("legend_mono_hint", "调整原图中各颜色在黑白照片里的明暗。例如，降低蓝色亮度可以压暗蓝天。"))
                                        }
                                        LegendarySliders(model, settings, group, ::update)
                                    }
                                }
                            }
                            if (controls.any { settings[model, it] != it.default }) {
                                BasicComponent(title = resetTitle(local), onClick = { resetLocal = local })
                            }
                        }
                    }
                }
            }
        }
    }
    resetLocal?.let { local ->
        AppConfirmationDialog(
            show = true,
            title = resetTitle(local),
            summary = tr("legend_reset_hint", "仅恢复 %s 的这组参数，其他设置保持不变。").format(tabs[tab]),
            confirmLabel = tr("legend_reset", "恢复默认"),
            onDismissRequest = { resetLocal = null },
        ) {
            update { it.reset(model, local) }
            resetLocal = null
        }
    }
}

private fun resetTitle(local: Boolean) = if (local) {
    tr("legend_reset_local", "恢复二次处理默认值")
} else tr("legend_reset_camera", "恢复拍摄默认值")

@Composable
private fun LegendaryHint(text: String) {
    Text(text, Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
        style = MiuixTheme.textStyles.body2, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
}

@Composable
private fun LegendarySliders(
    model: LegendaryModel,
    settings: LegendaryImageSettings,
    controls: List<LegendaryControl>,
    update: ((LegendaryImageSettings) -> LegendaryImageSettings) -> Unit,
) {
    for (control in controls) key(model, control) {
        ParameterIntSlide(
            control.title(), settings[model, control], control.range,
            suffix = if (control.default == 100) "%" else "",
            defaultValue = control.default,
            enabled = !control.local || control == LegendaryControl.STRENGTH ||
                settings[model, LegendaryControl.STRENGTH] > 0,
        ) { value -> update { it.withValue(model, control, value) } }
    }
}
