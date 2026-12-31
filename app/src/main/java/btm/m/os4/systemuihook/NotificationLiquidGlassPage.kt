// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 btm_m
package btm.m.os4.systemuihook

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp

@Composable
internal fun NotificationLiquidGlassControls(
    state: NotificationLiquidGlassSettings,
    update: ((NotificationLiquidGlassSettings) -> NotificationLiquidGlassSettings) -> Unit,
) {
    val samplingRateItems = listOf(
        tr("followSystem", "跟随系统"),
        "15 FPS",
        "30 FPS",
        "60 FPS",
        "90 FPS",
        "120 FPS",
    )
    val samplingRateIndex = NOTIFICATION_LG_SAMPLING_RATE_OPTIONS.indexOf(state.samplingRateFps)
        .let { if (it >= 0) it else 3 }

    Column(verticalArrangement = Arrangement.spacedBy(28.dp)) {
        Group(tr("notificationLgSamplingGroup", "采样与性能")) {
            ParameterIntSlide(
                title = tr("notificationLgSamplingResolution", "采样分辨率"),
                value = state.samplingResolution,
                range = 15..100,
                suffix = "%",
                defaultValue = NOTIFICATION_LG_DEFAULT_SAMPLING_RESOLUTION,
            ) { resolution -> update { it.copy(samplingResolution = resolution) } }
            OverlayDropdownPreference(
                title = tr("notificationLgSamplingRate", "采样率"),
                items = samplingRateItems,
                selectedIndex = samplingRateIndex,
                onSelectedIndexChange = { index ->
                    val fps = NOTIFICATION_LG_SAMPLING_RATE_OPTIONS.getOrElse(index) {
                        NOTIFICATION_LG_DEFAULT_SAMPLING_RATE_FPS
                    }
                    update { it.copy(samplingRateFps = fps) }
                },
            )
        }

        Group(tr("notificationLgOpticsGroup", "折射与色散")) {
            ParameterFloatSlide(
                title = tr("notificationLgRefractionStrength", "折射强度"),
                value = state.refractionAmount,
                range = 0f..100f,
                defaultValue = NOTIFICATION_LG_DEFAULT_REFRACTION_AMOUNT,
            ) { v -> update { it.copy(refractionAmount = v) } }
            ParameterFloatSlide(
                title = tr("notificationLgRefractionThickness", "折射厚度"),
                value = state.refractionThickness,
                range = 0f..40f,
                defaultValue = NOTIFICATION_LG_DEFAULT_REFRACTION_THICKNESS,
            ) { v -> update { it.copy(refractionThickness = v) } }
            ParameterFloatSlide(
                title = tr("notificationLgDispersionStrength", "色散强度"),
                value = state.dispersionStrength,
                range = 0f..0.25f,
                defaultValue = NOTIFICATION_LG_DEFAULT_DISPERSION_STRENGTH,
            ) { v -> update { it.copy(dispersionStrength = v) } }
        }

        Group(tr("notificationLgActionsGroup", "快捷操作")) {
            SharedViewArrowPreference(
                title = tr("notificationLgReset", "恢复默认参数"),
                summary = tr("notificationLgResetSummary", "将采样分辨率、采样率、折射与色散参数恢复为默认值"),
                onClick = { update { it.resetParameters() } },
            )
        }
    }
}
