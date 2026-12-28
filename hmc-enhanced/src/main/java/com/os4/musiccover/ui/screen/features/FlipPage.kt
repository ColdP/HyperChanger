// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 Lewewe (HyperMusicCover-Enhanced, https://github.com/Lewewe/HyperMusicCover-Enhanced)
package com.os4.musiccover.ui.screen.features

import com.os4.musiccover.ui.component.GlassPanel
import android.content.Context
import android.provider.Settings
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.rememberCoroutineScope
import com.os4.musiccover.LsposedService
import com.os4.musiccover.RearBacklight
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.ui.unit.sp
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.basic.Text as MiuixText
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
import com.os4.musiccover.ui.screen.extensions.StandbyTimeRow
import com.os4.musiccover.ui.util.PageScaffold
import com.os4.musiccover.ui.util.PageTabRow
import com.os4.musiccover.ui.util.TabContent
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import kotlin.math.roundToInt
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.preference.SwitchPreference

/** Where the rear screen's own backlight stands: the system scope granted, and its hook running. */
private data class RearHook(val scoped: Boolean = false, val hooked: Boolean = false)

/** Binder and settings reads: off the main thread. */
private fun rearState(context: Context): RearHook {
    val cr = context.contentResolver
    val hooked = runCatching {
        Settings.Global.getInt(cr, RearBacklight.HOOKED_KEY, -1) == Settings.Global.getInt(cr, Settings.Global.BOOT_COUNT, 0)
    }.getOrDefault(false)
    return RearHook(scoped = hooked || LsposedService.systemScoped() == true, hooked = hooked)
}

/** The MIX Flip's outer screen: what its lock screen clock row does. */
@Composable
internal fun FlipPageView(
    isBlurEnabled: Boolean,
    refreshKey: Int,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    var module by remember { mutableStateOf(ModuleBridge.State()) }
    var rear by remember { mutableStateOf(RearHook()) }
    val scope = rememberCoroutineScope()
    val service by LsposedService.service.collectAsState()
    LaunchedEffect(refreshKey, service) {
        module = ModuleBridge.queryAlive(context)
        rear = withContext(Dispatchers.IO) { rearState(context) }
    }
    // Auto, the slider follows the rear screen's brightness live.
    LaunchedEffect(module.flipRear, module.flipRearAuto) {
        while (module.flipRear && module.flipRearAuto) {
            delay(1000L)
            module = ModuleBridge.queryAlive(context)
        }
    }
    var tab by rememberSaveable { mutableIntStateOf(0) }
    PageScaffold(
        title = stringResource(R.string.flip_title),
        isBlurEnabled = isBlurEnabled,
        onBack = onBack,
        pinned = {
            PageTabRow(listOf(stringResource(R.string.flip_tab_folded), stringResource(R.string.flip_tab_open)), tab) { tab = it }
        },
    ) {
        item {
            TabContent(tab) { t ->
                if (t == 0) {
                SmallTitle(text = stringResource(R.string.flip_inner_section))
                GlassPanel(Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
                    SwitchPreference(
                        title = stringResource(R.string.flip_hinge_art),
                        summary = stringResource(R.string.flip_hinge_art_summary),
                        checked = module.flipHingeArt,
                        // Only the square cover moves off the crease.
                        enabled = module.alive && module.lockCover &&
                            (module.coverStyle == 1 || module.hidePlayerBackground),
                        onCheckedChange = {
                            module = module.copy(flipHingeArt = it)
                            ModuleBridge.setFlip(context, "hingeart", it)
                        },
                    )
                }
                }
                if (t == 0) {
                SmallTitle(text = stringResource(R.string.flip_outer_section))
                GlassPanel(Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
                    SwitchPreference(
                        title = stringResource(R.string.mini_status_at_date),
                        summary = stringResource(R.string.flip_status_summary),
                        checked = module.flipStatus,
                        enabled = module.alive,
                        onCheckedChange = {
                            module = module.copy(flipStatus = it)
                            ModuleBridge.setFlip(context, "status", it)
                        },
                    )
                    SwitchPreference(
                        title = stringResource(R.string.flip_face_left),
                        summary = stringResource(R.string.flip_face_left_summary),
                        checked = module.flipFaceLeft,
                        enabled = module.alive,
                        onCheckedChange = {
                            module = module.copy(flipFaceLeft = it)
                            ModuleBridge.setFlip(context, "faceleft", it)
                        },
                    )
                    SwitchPreference(
                        title = stringResource(R.string.flip_vol_ring),
                        summary = stringResource(R.string.flip_vol_ring_summary),
                        checked = module.flipVolRing,
                        enabled = module.alive,
                        onCheckedChange = {
                            module = module.copy(flipVolRing = it)
                            ModuleBridge.setFlip(context, "volring", it)
                        },
                    )
                    SwitchPreference(
                        title = stringResource(R.string.flip_prog_ring),
                        summary = stringResource(R.string.flip_prog_ring_summary),
                        checked = module.flipProgRing,
                        enabled = module.alive,
                        onCheckedChange = {
                            module = module.copy(flipProgRing = it)
                            ModuleBridge.setFlip(context, "progring", it)
                        },
                    )
                    ValueSlider(
                        title = stringResource(R.string.flip_lyric_size),
                        value = module.flipLyricSp,
                        valueRange = 12f..32f,
                        enabled = module.alive,
                        detent = 20f,
                        unit = " sp",
                        decimal = true,
                        steps = 199,
                        onValueChange = {
                            module = module.copy(flipLyricSp = it)
                            ModuleBridge.setFlipLyricSize(context, it)
                        },
                    )
                }
                }
                if (t == 1) {
                SmallTitle(text = stringResource(R.string.flip_rear_section))
                GlassPanel(Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
                    SwitchPreference(
                        title = stringResource(R.string.flip_rear),
                        summary = stringResource(R.string.flip_rear_summary),
                        checked = module.flipRear,
                        enabled = module.alive,
                        onCheckedChange = {
                            module = module.copy(flipRear = it)
                            ModuleBridge.setFlip(context, "rear", it)
                        },
                    )
                    // Needs the system_server hook: without it the outer screen sleeps with the inner one.
                    if (module.flipRear && rear.hooked) SwitchPreference(
                        title = stringResource(R.string.flip_rear_alone),
                        summary = stringResource(R.string.flip_rear_alone_summary),
                        checked = module.flipRearAlone,
                        enabled = module.alive,
                        onCheckedChange = {
                            module = module.copy(flipRearAlone = it)
                            ModuleBridge.setFlip(context, "rearalone", it)
                        },
                    )
                }
                if (module.flipRear) {
                    SmallTitle(text = stringResource(R.string.flip_rear_light_section))
                    GlassPanel(Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
                        SwitchPreference(
                            title = stringResource(R.string.flip_rear_auto),
                            summary = stringResource(R.string.flip_rear_auto_summary),
                            checked = module.flipRearAuto,
                            enabled = module.alive,
                            onCheckedChange = {
                                module = module.copy(flipRearAuto = it)
                                ModuleBridge.setFlip(context, "rearauto", it)
                            },
                        )
                        // A backlight of its own needs the system scope: ask for it, then a reboot.
                        if (module.flipRearAuto && !rear.hooked) Column(Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                            MiuixText(
                                text = stringResource(if (rear.scoped) R.string.flip_rear_reboot_summary else R.string.flip_rear_scope_summary),
                                fontSize = 13.sp,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                modifier = Modifier.padding(bottom = 12.dp),
                            )
                            TextButton(
                                text = stringResource(if (rear.scoped) R.string.flip_rear_reboot else R.string.flip_rear_scope),
                                enabled = module.alive,
                                modifier = Modifier.fillMaxWidth(),
                                onClick = {
                                    scope.launch(Dispatchers.IO) {
                                        if (rear.scoped) runCatching { ProcessBuilder("su", "-c", "svc power reboot").start().waitFor() }
                                        else LsposedService.requestSystemScope { rear = rearState(context) }
                                    }
                                },
                            )
                        }
                        // Auto, it shows the rear screen's brightness as it moves; off, it sets it.
                        ValueSlider(
                            title = stringResource(R.string.flip_rear_level),
                            summary = stringResource(R.string.flip_rear_level_summary),
                            value = if (module.flipRearAuto && module.flipRearNow >= 0f) module.flipRearNow.coerceIn(1f, 100f) else module.flipRearLevel,
                            valueRange = 1f..100f,
                            enabled = module.alive && !module.flipRearAuto,
                            detent = 100f,
                            unit = "%",
                            steps = 98,
                            onValueChange = {
                                module = module.copy(flipRearLevel = it)
                                ModuleBridge.setFlipRearLevel(context, it)
                            },
                        )
                    }
                    SmallTitle(text = stringResource(R.string.flip_rear_timer_section))
                    GlassPanel(Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
                        StandbyTimeRow(
                            title = stringResource(R.string.flip_rear_timeout),
                            summary = stringResource(R.string.flip_rear_timeout_summary),
                            stored = module.flipRearSec.roundToInt(),
                            range = 5..3600,
                            enabled = module.alive,
                            neverWarning = stringResource(R.string.hyperimmersive_never_warning),
                            onChange = {
                                module = module.copy(flipRearSec = it.toFloat())
                                ModuleBridge.setFlipRearSeconds(context, it.toFloat())
                            },
                        )
                        StandbyTimeRow(
                            title = stringResource(R.string.flip_rear_dark),
                            summary = stringResource(R.string.flip_rear_dark_summary),
                            stored = module.flipRearDark.roundToInt(),
                            range = 5..3600,
                            enabled = module.alive,
                            neverWarning = stringResource(R.string.hyperimmersive_never_warning),
                            onChange = {
                                module = module.copy(flipRearDark = it.toFloat())
                                ModuleBridge.setFlipRearDark(context, it.toFloat())
                            },
                        )
                    }
                }
                }
            }
        }
    }
}
