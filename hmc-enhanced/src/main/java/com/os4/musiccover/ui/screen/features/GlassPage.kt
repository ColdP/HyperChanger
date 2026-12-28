// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 Lewewe (HyperMusicCover-Enhanced, https://github.com/Lewewe/HyperMusicCover-Enhanced)
package com.os4.musiccover.ui.screen.features

import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringArrayResource
import com.os4.musiccover.ui.util.PageTabRow
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.os4.musiccover.AppSettings
import com.os4.musiccover.R
import com.os4.musiccover.ui.component.GlassDebug
import com.os4.musiccover.ui.component.GlassPanel
import com.os4.musiccover.ui.util.AppBackground
import com.os4.musiccover.ui.util.PageScaffold
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference

/**
 * Liquid glass for everyday use: what it is on, and the few numbers worth moving. The hidden
 * page on A/B edits the same values, with all of them.
 */
@Composable
internal fun GlassPageView(
    settings: AppSettings,
    onSettingsChange: (AppSettings) -> Unit,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    GlassDebug.load(context)
    val start = initialTab()
    var tab by rememberSaveable { mutableIntStateOf(start) }
    PageScaffold(
        title = stringResource(R.string.glass_settings),
        isBlurEnabled = settings.isBlurEnabled,
        onBack = onBack,
        pinned = {
            PageTabRow(listOf(stringResource(R.string.glass_section_system),
                stringResource(R.string.glass_section_app)), tab) { tab = it }
        },
    ) {
        if (tab == 0) item {
            val titles = stringArrayResource(R.array.glass_groups)
            val summaries = stringArrayResource(R.array.glass_system_summaries)
            GlassDebug.systemGroups.forEachIndexed { i, group ->
                GlassPanel(Modifier.padding(horizontal = 12.dp).padding(top = if (i == 0) 12.dp else 0.dp, bottom = 12.dp)) {
                    SwitchPreference(
                        title = titles[GlassDebug.appGroupCount + i],
                        summary = summaries[i],
                        checked = GlassDebug.isOn(group),
                        onCheckedChange = { GlassDebug.setOn(context, group, it) },
                    )
                    if (GlassDebug.isOn(group)) {
                        if (group == GlassDebug.clockGroup) ValueSlider(
                            title = stringResource(R.string.glass_frost), value = GlassDebug.frost(group),
                            valueRange = 0f..1f, enabled = true, detent = .5f, unit = "%", displayScale = 100f,
                        ) { GlassDebug.setFrost(context, group, it) }
                        else Sliders(group)
                    }
                }
            }
        }
        if (tab == 1) item {
            val cards = AppBackground.cards == AppBackground.CARDS_LIQUID
            val hasPicture = AppBackground.picture != null
            GlassPanel(Modifier.padding(horizontal = 12.dp, vertical = 12.dp)) {
                SwitchPreference(
                    title = stringResource(R.string.glass_cards_switch),
                    summary = stringResource(
                        if (hasPicture) R.string.glass_cards_summary else R.string.glass_cards_needs_picture),
                    checked = cards,
                    enabled = hasPicture || cards,
                    onCheckedChange = { on ->
                        AppBackground.setCards(context,
                            if (on) AppBackground.CARDS_LIQUID else AppBackground.CARDS_FROSTED)
                    },
                )
                if (cards && hasPicture) Sliders(GlassDebug.cardGroup)
            }
        }
        if (tab == 1) item {
            // The glass is a style of the floating bar and draws only with blur on: the switch
            // turns all three on, or it would look as if it did nothing.
            val bar = settings.isFloatingNavbar && settings.isLiquidGlass && settings.isBlurEnabled
            GlassPanel(Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
                SwitchPreference(
                    title = stringResource(R.string.glass_bar_switch),
                    summary = stringResource(R.string.glass_bar_summary),
                    checked = bar,
                    onCheckedChange = { on ->
                        onSettingsChange(
                            if (on) settings.copy(isFloatingNavbar = true, isLiquidGlass = true, isBlurEnabled = true)
                            else settings.copy(isLiquidGlass = false))
                    },
                )
                if (bar) Sliders(GlassDebug.barGroup)
            }
        }
    }
}

/** Blur, refraction and tint of one group, and the way back. */
@Composable
private fun Sliders(group: GlassDebug.Group) {
    val context = LocalContext.current
    @Composable
    fun One(title: Int, index: Int) = ValueSlider(
        title = stringResource(title), value = group.values[index], valueRange = GlassDebug.range(group, index),
        enabled = true, detent = group.defaults[index], decimal = GlassDebug.ranges[index].endInclusive <= 3f,
    ) { GlassDebug.set(context, group, index, it) }
    One(R.string.glass_blur, 2)
    One(R.string.glass_refraction, 1)
    One(R.string.glass_tint, 5)
    ArrowPreference(title = stringResource(R.string.glass_reset), onClick = { GlassDebug.reset(context, group) })
}
