// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 btm_m
package btm.m.os4.systemuihook

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import btm.m.os4.systemuihook.InterfaceSwitchPreference as SwitchPreference
import kotlin.math.roundToInt

@Composable
internal fun StatusBarLeftIconsPage(
    back: () -> Unit,
) = AppPage(
    tr("status_bar_left_icons_title", "状态栏图标左移"),
    back,
    restartScopes = setOf(ScopeApplication.SYSTEM_UI),
) { padding, scroll ->
    val context = LocalContext.current
    val service by HookApplication.service.collectAsState()
    val store = remember(context) { StatusBarLeftIconsSettingsStore(context) }
    var settings by remember { mutableStateOf(store.settings) }

    LaunchedEffect(service) {
        service?.let(store::syncRemote)
        settings = store.settings
    }

    fun update(transform: (StatusBarLeftIconsSettings) -> StatusBarLeftIconsSettings) {
        store.update(service, transform)
        settings = store.settings
    }

    AppList(padding, scroll, 28) {
        item {
            SeamlessCard(Modifier.fillMaxWidth(), cornerRadius = 22.5.dp) {
                SwitchPreference(
                    title = tr("status_bar_left_icons_enable", "将图标移至时钟右侧"),
                    summary = tr(
                        "status_bar_left_icons_enable_desc",
                        "把选中的状态栏系统图标从右侧移至左侧时钟之后显示，不影响锁屏状态栏与通知图标区域。",
                    ),
                    checked = settings.enabled,
                    onCheckedChange = { checked -> update { it.copy(enabled = checked) } },
                )
            }
        }
        item {
            AnimatedVisibility(
                visible = settings.enabled,
                enter = fadeIn(tween(180)) + scaleIn(tween(180), initialScale = .96f),
                exit = fadeOut(tween(140)) + scaleOut(tween(140), targetScale = .96f),
            ) {
                Group(tr("status_bar_left_icons_layout_group", "左侧图标布局")) {
                    LeftIconLayoutSlider(
                        tr("status_bar_left_icons_clock_gap", "与时钟的间距"),
                        settings.layout.clockGapPercent,
                    ) { value -> update { it.copy(layout = it.layout.copy(clockGapPercent = value)) } }
                    LeftIconLayoutSlider(
                        tr("status_bar_left_icons_scale", "图标缩放"),
                        settings.layout.iconScalePercent,
                    ) { value -> update { it.copy(layout = it.layout.copy(iconScalePercent = value)) } }
                    LeftIconLayoutSlider(
                        tr("status_bar_left_icons_spacing", "图标之间的间距"),
                        settings.layout.iconSpacingPercent,
                    ) { value -> update { it.copy(layout = it.layout.copy(iconSpacingPercent = value)) } }
                    LeftIconLayoutSlider(
                        tr("status_bar_left_icons_vertical_offset", "垂直偏移"),
                        settings.layout.verticalOffsetPercent,
                    ) { value -> update { it.copy(layout = it.layout.copy(verticalOffsetPercent = value)) } }
                }
            }
        }
        item {
            AnimatedVisibility(
                visible = settings.enabled,
                enter = fadeIn(tween(180)) + scaleIn(tween(180), initialScale = .96f),
                exit = fadeOut(tween(140)) + scaleOut(tween(140), targetScale = .96f),
            ) {
                Group(tr("status_bar_left_icons_list_group", "选择移至时钟后的图标")) {
                    StatusBarLeftIconCatalog.options.forEach { option ->
                        val checked = option.slot in settings.slots
                        SwitchPreference(
                            title = tr(option.titleKey, option.titleFallback),
                            summary = tr(option.summaryKey, option.summaryFallback),
                            checked = checked,
                            onCheckedChange = { enabled ->
                                update { current ->
                                    val next = current.slots.toMutableSet()
                                    if (enabled) next += option.slot else next -= option.slot
                                    current.copy(slots = next)
                                }
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun LeftIconLayoutSlider(title: String, savedPercent: Int, save: (Int) -> Unit) {
    var percent by remember(savedPercent) { mutableStateOf(savedPercent) }
    val range = statusBarLeftIconLayoutRange
    EditableSliderPreference(
        title = title,
        value = percent.toFloat(),
        valueText = tr("navMaterialPercent", "%d%%").format(percent),
        valueRange = range.first.toFloat()..range.last.toFloat(),
        steps = range.last - range.first - 1,
        defaultValue = 0f,
        centerValue = 0f,
        onValueChange = { percent = it.roundToInt() },
        onValueChangeFinished = { if (percent != savedPercent) save(percent) },
    )
}
