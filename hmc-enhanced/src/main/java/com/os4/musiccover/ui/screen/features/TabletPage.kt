// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 Lewewe (HyperMusicCover-Enhanced, https://github.com/Lewewe/HyperMusicCover-Enhanced)
package com.os4.musiccover.ui.screen.features

import com.os4.musiccover.ui.component.GlassPanel
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.os4.musiccover.ModuleBridge
import com.os4.musiccover.R
import com.os4.musiccover.ui.util.PageScaffold
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.preference.SwitchPreference

/** What only a tablet's lock screen does. */
@Composable
internal fun TabletPageView(
    isBlurEnabled: Boolean,
    refreshKey: Int,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    var module by remember { mutableStateOf(ModuleBridge.State()) }
    LaunchedEffect(refreshKey) { module = ModuleBridge.queryAlive(context) }
    PageScaffold(
        title = stringResource(R.string.tablet_title),
        isBlurEnabled = isBlurEnabled,
        onBack = onBack,
    ) {
        item {
            Column {
                SmallTitle(text = stringResource(R.string.tablet_landscape_section))
                GlassPanel(Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
                    SwitchPreference(
                        title = stringResource(R.string.tablet_split_lyrics),
                        summary = stringResource(R.string.tablet_split_lyrics_summary),
                        checked = module.splitLyrics,
                        enabled = module.alive && module.lockCover,
                        onCheckedChange = {
                            module = module.copy(splitLyrics = it)
                            ModuleBridge.setSplitLyrics(context, it)
                        },
                    )
                    SwitchPreference(
                        title = stringResource(R.string.tablet_hi_button),
                        summary = stringResource(R.string.tablet_hi_button_summary),
                        checked = module.tabletHiButton,
                        enabled = module.alive,
                        onCheckedChange = {
                            module = module.copy(tabletHiButton = it)
                            ModuleBridge.setTabletHiButton(context, it)
                        },
                    )
                }
                GlassPanel(Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
                    SwitchPreference(
                        title = stringResource(R.string.tablet_capsule_left),
                        summary = stringResource(R.string.tablet_capsule_left_summary),
                        checked = module.tabletIslandLeft,
                        enabled = module.alive,
                        onCheckedChange = {
                            module = module.copy(tabletIslandLeft = it)
                            ModuleBridge.setTabletIslandLeft(context, it)
                        },
                    )
                }
            }
        }
    }
}
