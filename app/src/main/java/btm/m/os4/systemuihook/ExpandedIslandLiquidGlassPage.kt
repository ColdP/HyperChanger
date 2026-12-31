// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 btm_m
package btm.m.os4.systemuihook

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp

@Composable
internal fun ExpandedIslandLiquidGlassControls(
    state: ExpandedIslandLiquidGlassSettings,
    update: ((ExpandedIslandLiquidGlassSettings) -> ExpandedIslandLiquidGlassSettings) -> Unit,
) {
    val samplingRateItems = listOf(
        tr("followSystem", "跟随系统"),
        "15 FPS",
        "30 FPS",
        "60 FPS",
        "90 FPS",
        "120 FPS",
    )
    val samplingRateIndex = EXPANDED_ISLAND_LG_SAMPLING_RATE_OPTIONS.indexOf(state.samplingRateFps)
        .let { if (it >= 0) it else 3 }

    Column(verticalArrangement = Arrangement.spacedBy(28.dp)) {
        Group(tr("expandedIslandLgSamplingGroup", "采样与性能")) {
            ParameterIntSlide(
                title = tr("expandedIslandLgSamplingResolution", "采样分辨率"),
                value = state.samplingResolution,
                range = 15..100,
                suffix = "%",
                defaultValue = EXPANDED_ISLAND_LG_DEFAULT_SAMPLING_RESOLUTION,
            ) { resolution -> update { it.copy(samplingResolution = resolution) } }
            OverlayDropdownPreference(
                title = tr("expandedIslandLgSamplingRate", "采样率"),
                items = samplingRateItems,
                selectedIndex = samplingRateIndex,
                onSelectedIndexChange = { index ->
                    val fps = EXPANDED_ISLAND_LG_SAMPLING_RATE_OPTIONS.getOrElse(index) {
                        EXPANDED_ISLAND_LG_DEFAULT_SAMPLING_RATE_FPS
                    }
                    update { it.copy(samplingRateFps = fps) }
                },
            )
        }

        Group(tr("expandedIslandLgOpticsGroup", "折射与色散")) {
            ParameterFloatSlide(
                title = tr("expandedIslandLgRefractionStrength", "折射强度"),
                value = state.refractionAmount,
                range = 0f..100f,
                defaultValue = EXPANDED_ISLAND_LG_DEFAULT_REFRACTION_AMOUNT,
            ) { v -> update { it.copy(refractionAmount = v) } }
            ParameterFloatSlide(
                title = tr("expandedIslandLgRefractionThickness", "折射厚度"),
                value = state.refractionThickness,
                range = 0f..40f,
                defaultValue = EXPANDED_ISLAND_LG_DEFAULT_REFRACTION_THICKNESS,
            ) { v -> update { it.copy(refractionThickness = v) } }
            ParameterFloatSlide(
                title = tr("expandedIslandLgDispersionStrength", "色散强度"),
                value = state.dispersionStrength,
                range = 0f..0.25f,
                defaultValue = EXPANDED_ISLAND_LG_DEFAULT_DISPERSION_STRENGTH,
            ) { v -> update { it.copy(dispersionStrength = v) } }
        }

        Group(tr("expandedIslandLgActionsGroup", "快捷操作")) {
            SharedViewArrowPreference(
                title = tr("expandedIslandLgReset", "恢复默认参数"),
                summary = tr("expandedIslandLgResetSummary", "将采样分辨率、采样率、折射与色散参数恢复为默认值"),
                onClick = { update { it.resetParameters() } },
            )
        }
    }
}
