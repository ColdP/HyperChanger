// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 zyl6932 (HyperMusicCover, https://github.com/zyl6932/HyperMusicCover)
// Modifications Copyright (C) 2026 Lewewe (HyperMusicCover-Enhanced, https://github.com/Lewewe/HyperMusicCover-Enhanced)
// Modifications Copyright (C) 2026 dagu
// Modifications Copyright (C) 2026 puhboo
package com.os4.musiccover.ui.screen.features

import com.os4.musiccover.ui.component.GlassPanel
import org.json.JSONObject
import com.os4.musiccover.ui.component.GlassTextButton
import top.yukonga.miuix.kmp.glass.GlassTextField
import com.os4.musiccover.ui.util.LocalPopupBackdrop
import com.os4.musiccover.MiniPlayerConfig
import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.edit
import com.os4.musiccover.ExtrasActivity
import com.os4.musiccover.CoverActivity
import com.os4.musiccover.MediaCardActivity
import com.os4.musiccover.DictionaryActivity
import com.os4.musiccover.TranslationProvider
import com.os4.musiccover.ModuleBridge
import com.os4.musiccover.R
import com.os4.musiccover.TweaksActivity
import com.os4.musiccover.MiniPlayerActivity
import com.os4.musiccover.ui.util.PageScaffold
import com.os4.musiccover.ui.util.PageTabRow
import com.os4.musiccover.ui.util.TabContent
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.BasicComponentDefaults
import top.yukonga.miuix.kmp.basic.Slider
import top.yukonga.miuix.kmp.basic.SliderDefaults
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.glass.GlassDropdownPreference
import top.yukonga.miuix.kmp.theme.LocalDismissState
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.glass.GlassDialog
import kotlin.math.roundToInt
import top.yukonga.miuix.kmp.basic.Text as MiuixText

/**
 * The features tab: a card per feature, each opening a screen of its own.
 *
 * The tab lists rather than controls because its two subjects have nothing to do with each
 * other - one is what the lock screen shows, the other is what happens over the desktop - and
 * between them they are long enough that the second would have been buried under the first.
 *
 * Each card starts an Activity, which is what `AboutPage` does to reach the licence list and
 * what `LicenseActivity` therefore already established as the house pattern for a sub-screen.
 * The transition, the back gesture and the predictive-back animation on Android 13+ are the
 * platform's; a sub-page swapped in place here would have had to imitate all three.
 */
@Composable
fun FeaturesPageView(
    isBlurEnabled: Boolean,
    extraBottomPadding: Dp = 0.dp,
    onSettingsTab: () -> Unit = {},
) {
    val context = LocalContext.current
    FeatureList(isBlurEnabled, extraBottomPadding, { target, tab ->
        // An Activity, not a page swapped in place - the same thing AboutPage does to reach the
        // licence list, and the reason is the transition: a whole screen arriving is the
        // platform's own animation, it brings its own back handling, and nothing here has to
        // imitate any of it. A sub-page animated inside this one only ever approximates that.
        if (target == null) onSettingsTab()
        else context.startActivity(Intent(context, target).putExtra(EXTRA_TAB, tab))
    }) { target -> context.startActivity(Intent(context, target)) }
}

/**
 * The tab itself: one card per feature, each opening a screen of its own.
 *
 * This used to BE the lock screen page. It became a list when the notification shade arrived,
 * because the two have nothing to do with each other - one is what the lock screen shows, the
 * other is what happens over the desktop - and between them they are long enough that the second
 * would have been buried under the first.
 */
@Composable
private fun FeatureList(
    isBlurEnabled: Boolean,
    extraBottomPadding: Dp,
    onResult: (Class<*>?, Int) -> Unit,
    onOpen: (Class<*>) -> Unit,
) {
    var query by rememberSaveable { mutableStateOf("") }
    // MIX Flip (ruyi) and MIX Flip 2 (bixi); anywhere else the page is greyed out.
    val flip = android.os.Build.DEVICE == "ruyi" || android.os.Build.DEVICE == "bixi"
    // Tablets only, as the device itself says (ro.build.characteristics); greyed out
    // elsewhere, like the Flip page. Not a dp check: a window beside a sub-page is narrow.
    val tablet = remember {
        com.os4.musiccover.ui.screen.home.SystemVersion.prop("ro.build.characteristics").contains("tablet")
    }
    PageScaffold(
        title = stringResource(R.string.tab_features),
        isBlurEnabled = isBlurEnabled,
        extraBottomPadding = extraBottomPadding,
    ) {
        item {
            SearchBar(query, { query = it }, Modifier.padding(horizontal = 12.dp).padding(top = 12.dp))
        }
        item {
            if (query.isNotBlank()) Column(Modifier.padding(top = 12.dp)) {
                SearchResults(query, flip, tablet, onResult)
            } else Column {
                // The 12dp under the bar that every other list page in this app leaves. It was
                // missing on this one card, which put it flush against the title.
                // The order is the user's (2026-09-30): the islands, the cover, the shade.
                GlassPanel(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 12.dp)
                ) {
                    ArrowPreference(
                        title = stringResource(R.string.features_mini_title),
                        startAction = { FeatureIcon(R.drawable.ic_features_capsule) },
                        summary = stringResource(R.string.features_mini_summary),
                        onClick = { onOpen(MiniPlayerActivity::class.java) },
                    )
                }
                GlassPanel(
                    modifier = Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)
                ) {
                    ArrowPreference(
                        title = stringResource(R.string.features_cover_title),
                        startAction = { FeatureIcon(R.drawable.ic_features_cover) },
                        summary = stringResource(R.string.features_cover_summary),
                        onClick = { onOpen(CoverActivity::class.java) },
                    )
                }
                GlassPanel(Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
                    ArrowPreference(
                        title = stringResource(R.string.media_customization_title),
                        startAction = { FeatureIcon(R.drawable.ic_features_media) },
                        summary = stringResource(R.string.media_customization_summary),
                        onClick = { onOpen(MediaCardActivity::class.java) },
                    )
                }
                GlassPanel(
                    modifier = Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)
                ) {
                    ArrowPreference(
                        title = stringResource(R.string.extras_section),
                        startAction = { FeatureIcon(R.drawable.ic_features_lyrics) },
                        summary = stringResource(R.string.extras_summary),
                        onClick = { onOpen(ExtrasActivity::class.java) },
                    )
                }
                GlassPanel(Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
                    ArrowPreference(
                        title = stringResource(R.string.flip_title),
                        startAction = { FeatureIcon(R.drawable.ic_features_flip, enabled = flip) },
                        summary = stringResource(if (flip) R.string.flip_summary else R.string.flip_unsupported),
                        enabled = flip,
                        onClick = { onOpen(com.os4.musiccover.FlipActivity::class.java) },
                    )
                }
                GlassPanel(Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
                    ArrowPreference(
                        title = stringResource(R.string.tablet_title),
                        startAction = { FeatureIcon(R.drawable.ic_features_tablet, enabled = tablet) },
                        summary = stringResource(if (tablet) R.string.tablet_summary else R.string.tablet_unsupported),
                        enabled = tablet,
                        onClick = { onOpen(com.os4.musiccover.TabletActivity::class.java) },
                    )
                }
                GlassPanel(Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
                    ArrowPreference(
                        title = stringResource(R.string.glass_feature_title),
                        startAction = { FeatureIcon(R.drawable.ic_features_glass) },
                        summary = stringResource(R.string.glass_feature_summary),
                        onClick = { onOpen(com.os4.musiccover.GlassActivity::class.java) },
                    )
                }
                GlassPanel(
                    modifier = Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)
                ) {
                    ArrowPreference(
                        title = stringResource(R.string.features_tweaks_title),
                        startAction = { FeatureIcon(R.drawable.ic_features_extras) },
                        summary = stringResource(R.string.features_tweaks_summary),
                        onClick = { onOpen(TweaksActivity::class.java) },
                    )
                }
            }
        }
    }
}

/** The row's icon, the way HyperOS Settings draws its own: a 28dp squircle before the title. */
@Composable
private fun FeatureIcon(id: Int, enabled: Boolean = true) {
    androidx.compose.foundation.Image(
        painter = androidx.compose.ui.res.painterResource(id),
        contentDescription = null,
        modifier = Modifier.padding(end = 12.dp).size(28.dp),
        // Faded with the row it heads when that row is greyed out.
        alpha = if (enabled) 1f else 0.4f,
    )
}

/**
 * Extras: HyperOS tweaks that have nothing to do with the cover. (The page called "extras" in the
 * code is the lyrics page; it predates this one.)
 *
 * The depth effect's limits (HyperTweaks, adapted from HyperChanger) were lifted unconditionally;
 * users asked for HyperChanger's switch, so it is one here, on by default as it has always been.
 * Its threshold is built once per process, hence the restart offered after a change - SystemUI
 * and the lock screen editor both.
 */
@Composable
internal fun TweaksPageView(
    isBlurEnabled: Boolean,
    refreshKey: Int,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var module by remember { mutableStateOf(ModuleBridge.State()) }
    LaunchedEffect(refreshKey) { module = ModuleBridge.queryAlive(context) }
    val colorOsPlayer = remember(module.mediaCardConfig) {
        com.os4.musiccover.MediaCardConfig.parse(module.mediaCardConfig)
            .getValue("notification.style") == com.os4.musiccover.MediaCardConfig.STYLE_COLOROS
    }
    var restartPending by rememberSaveable { mutableStateOf(false) }
    var restarting by remember { mutableStateOf(false) }
    var restartFailed by remember { mutableStateOf(false) }
    var sinkRestartPending by rememberSaveable { mutableStateOf(false) }
    var sinkRestarting by remember { mutableStateOf(false) }
    var sinkRestartFailed by remember { mutableStateOf(false) }
    val startTab = initialTab()
    var tab by rememberSaveable { mutableIntStateOf(startTab) }
    PageScaffold(
        title = stringResource(R.string.features_tweaks_title),
        isBlurEnabled = isBlurEnabled,
        onBack = onBack,
        pinned = {
            PageTabRow(listOf(stringResource(R.string.tweaks_lock_screen), stringResource(R.string.tweaks_tab_capsule), stringResource(R.string.tweaks_tab_iphone)), tab) { tab = it }
        },
    ) {
        item {
            TabContent(tab) { t ->
                if (t == 0) {
                GlassPanel(Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
                    SwitchPreference(
                        title = stringResource(R.string.depth_open),
                        summary = stringResource(R.string.depth_open_summary),
                        checked = module.depthOpen,
                        enabled = module.alive,
                        onCheckedChange = {
                            module = module.copy(depthOpen = it)
                            ModuleBridge.setDepthOpen(context, it)
                            restartPending = true
                            restartFailed = false
                        },
                    )
                    if (restartPending) {
                        Column(Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                            MiuixText(
                                text = stringResource(
                                    if (restartFailed) R.string.fp_sink_restart_failed
                                    else R.string.depth_open_restart_hint,
                                ),
                                fontSize = 13.sp,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                modifier = Modifier.padding(bottom = 12.dp),
                            )
                            TextButton(
                                text = stringResource(R.string.restart_systemui),
                                enabled = module.alive && !restarting,
                                modifier = Modifier.fillMaxWidth(),
                                onClick = {
                                    restarting = true
                                    scope.launch {
                                        try {
                                            val restarted = withContext(Dispatchers.IO) {
                                                ModuleBridge.restartDepthProcesses()
                                            }
                                            restartFailed = !restarted
                                            if (restarted) restartPending = false
                                        } finally {
                                            restarting = false
                                        }
                                    }
                                },
                            )
                        }
                    }
                    SwitchPreference(
                        title = stringResource(R.string.clock_full_depth),
                        summary = stringResource(R.string.clock_full_depth_summary),
                        checked = module.clockFullDepth,
                        enabled = module.alive,
                        onCheckedChange = {
                            module = module.copy(clockFullDepth = it)
                            ModuleBridge.setClockFullDepth(context, it)
                        },
                    )
                }
                FlipAllAppsCard(module.alive, refreshKey)
                }
                if (t == 1) {
                GlassPanel(Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
                    ValueSlider(
                        title = stringResource(R.string.island_round_ends),
                        summary = stringResource(R.string.island_round_ends_summary),
                        value = module.islandRoundPercent.toFloat(),
                        valueRange = 0f..100f,
                        enabled = module.alive && !colorOsPlayer,
                        detent = 0f,
                        unit = " %",
                        onValueChange = {
                            val percent = it.toInt()
                            module = module.copy(islandRoundPercent = percent)
                            ModuleBridge.setIslandRoundPercent(context, percent)
                        },
                    )
                    SwitchPreference(
                        title = stringResource(R.string.island_rim),
                        summary = stringResource(R.string.island_rim_summary),
                        checked = module.islandRim,
                        enabled = module.alive,
                        onCheckedChange = {
                            module = module.copy(islandRim = it)
                            ModuleBridge.setIslandRim(context, it)
                        },
                    )
                    ValueSlider(
                        title = stringResource(R.string.island_length),
                        summary = stringResource(R.string.island_length_summary),
                        value = module.islandLength.toFloat(),
                        valueRange = 0f..com.os4.musiccover.IslandGesturePolicy.MAX_EXTRA_LENGTH_DP.toFloat(),
                        enabled = module.alive && !com.os4.musiccover.ui.screen.home.SystemVersion
                            .prop("ro.build.characteristics").contains("tablet"),
                        detent = 0f,
                        unit = " dp",
                        onValueChange = {
                            val dp = it.toInt()
                            module = module.copy(islandLength = dp)
                            ModuleBridge.setIslandLength(context, dp)
                        },
                    )
                }
                }
                if (t == 2) {
                GlassPanel(Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
                    SwitchPreference(
                        title = stringResource(R.string.lock_island),
                        summary = stringResource(R.string.lock_island_summary),
                        checked = module.lockIsland,
                        enabled = module.alive,
                        onCheckedChange = {
                            module = module.copy(lockIsland = it)
                            ModuleBridge.setLockIsland(context, it)
                        },
                    )
                    SwitchPreference(
                        title = stringResource(R.string.battery_fill),
                        summary = stringResource(R.string.battery_fill_summary),
                        checked = module.batteryFill,
                        enabled = module.alive,
                        onCheckedChange = {
                            module = module.copy(batteryFill = it)
                            ModuleBridge.setBatteryFill(context, it)
                        },
                    )
                    SwitchPreference(
                        title = stringResource(R.string.charge_island),
                        summary = stringResource(R.string.charge_island_summary),
                        checked = module.chargeIsland,
                        enabled = module.alive,
                        onCheckedChange = {
                            module = module.copy(chargeIsland = it)
                            ModuleBridge.setChargeIsland(context, it)
                        },
                    )
                    // Graduated from the A/B tab.
                    SwitchPreference(
                        title = stringResource(R.string.island_iphone_gestures),
                        summary = stringResource(R.string.island_iphone_gestures_summary),
                        checked = module.islandIphoneGestures,
                        enabled = module.alive,
                        onCheckedChange = {
                            module = module.copy(islandIphoneGestures = it)
                            ModuleBridge.setIslandIphoneGestures(context, it)
                        },
                    )
                    SwitchPreference(
                        title = stringResource(R.string.island_iphone_landing),
                        summary = stringResource(R.string.island_iphone_landing_summary),
                        checked = module.islandIphoneLanding,
                        // Blocked where the card at the camera is, for the same reasons.
                        enabled = module.alive && !com.os4.musiccover.ui.screen.home.SystemVersion
                            .prop("ro.build.characteristics").contains("tablet") && !colorOsPlayer,
                        onCheckedChange = {
                            module = module.copy(islandIphoneLanding = it)
                            ModuleBridge.setIslandIphoneLanding(context, it)
                        },
                    )
                    SwitchPreference(
                        title = stringResource(R.string.island_iphone_top),
                        summary = stringResource(R.string.island_iphone_top_summary),
                        checked = module.islandIphoneTop,
                        // Blocked on tablets (the module refuses it too): no camera to expand at. Blocked under
                        // the ColorOS 17 player style as well, which the module also holds it off for.
                        enabled = module.alive && !com.os4.musiccover.ui.screen.home.SystemVersion
                            .prop("ro.build.characteristics").contains("tablet") && !colorOsPlayer,
                        onCheckedChange = {
                            module = module.copy(islandIphoneTop = it)
                            ModuleBridge.setIslandIphoneTop(context, it)
                        },
                    )
                    SwitchPreference(
                        title = stringResource(R.string.island_iphone_focus_black),
                        summary = stringResource(R.string.island_iphone_focus_black_summary),
                        checked = module.islandIphoneFocusBlack,
                        enabled = module.alive && module.islandIphoneTop && !colorOsPlayer,
                        onCheckedChange = {
                            module = module.copy(islandIphoneFocusBlack = it)
                            ModuleBridge.setIslandIphoneFocusBlack(context, it)
                        },
                    )
                    ValueSlider(
                        title = stringResource(R.string.island_iphone_radius),
                        summary = stringResource(R.string.island_iphone_radius_summary),
                        value = module.islandIphoneRadius.toFloat(),
                        valueRange = com.os4.musiccover.IslandGesturePolicy.MIN_RADIUS_DP.toFloat()..
                            com.os4.musiccover.IslandGesturePolicy.MAX_RADIUS_DP.toFloat(),
                        enabled = module.alive && module.islandIphoneTop && !colorOsPlayer,
                        detent = com.os4.musiccover.IslandGesturePolicy.DEFAULT_RADIUS_DP.toFloat(),
                        unit = " dp",
                        onValueChange = {
                            val dp = it.toInt()
                            module = module.copy(islandIphoneRadius = dp)
                            ModuleBridge.setIslandIphoneRadius(context, dp)
                        },
                    )
                }
                }
                if (t == 0) {
                GlassPanel(Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
                    SwitchPreference(
                        title = stringResource(R.string.amap_map),
                        summary = stringResource(R.string.amap_map_summary),
                        checked = module.amapMap,
                        enabled = module.alive,
                        onCheckedChange = {
                            module = module.copy(amapMap = it)
                            ModuleBridge.setAmapMap(context, it)
                        },
                    )
                }
                SmallTitle(text = stringResource(R.string.fingerprint_section))
                // No in-display print (none, or on the power key): nothing here has anything to act on.
                val fpEnabled = module.alive && module.fingerprintSensor
                GlassPanel(Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
                    // These controls apply independently of cover mode. No onCardRestyled(): the
                    // preview draws no fingerprint.
                    SwitchPreference(
                        title = stringResource(R.string.hide_fingerprint),
                        checked = module.hideFingerprint,
                        enabled = fpEnabled,
                        onCheckedChange = {
                            module = module.copy(hideFingerprint = it)
                            ModuleBridge.setHideFingerprint(context, it)
                        },
                    )
                    SwitchPreference(
                        title = stringResource(R.string.fod_after_face),
                        summary = stringResource(R.string.fod_after_face_summary),
                        checked = module.fodAfterFace,
                        enabled = fpEnabled,
                        onCheckedChange = {
                            module = module.copy(fodAfterFace = it)
                            ModuleBridge.setFodAfterFace(context, it)
                        },
                    )
                    // Three states rather than a switch: "off" would have to mean both "stop reserving the
                    // space" and "reserve it even with no print enrolled", which are opposite requests.
                    //
                    // The two directions are named differently on the two sides of the wire: the module and
                    // the OEM call it avoidance, because that is what the fingerprint icon makes the
                    // notification do - move up - and the hook's own job is to override it. The rows say
                    // what the notification does instead, so "sinks" is avoidance switched off: item 1 is
                    // the module's fpavoid=1 and item 2 its fpavoid=2. Change the order here and the
                    // setting silently means the opposite of what it says.
                    val avoidModes = listOf(
                        stringResource(R.string.fp_sink_system),
                        stringResource(R.string.fp_sink_always),
                        stringResource(R.string.fp_sink_never),
                    )
                    val avoidIndex = module.fpAvoid.coerceIn(0, avoidModes.lastIndex)
                    GlassDropdownPreference(backdrop = LocalPopupBackdrop.current,
                        title = stringResource(R.string.fp_sink),
                        summary = stringResource(R.string.fp_sink_summary),
                        items = avoidModes,
                        selectedIndex = avoidIndex,
                        enabled = fpEnabled,
                        onSelectedIndexChange = {
                            if (it != avoidIndex) {
                                module = module.copy(fpAvoid = it)
                                ModuleBridge.setFingerprintAvoid(context, it)
                                sinkRestartPending = true
                                sinkRestartFailed = false
                            }
                        },
                    )
                    if (sinkRestartPending) {
                        Column(Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                            MiuixText(
                                text = stringResource(
                                    if (sinkRestartFailed) R.string.fp_sink_restart_failed
                                    else R.string.fp_sink_restart_hint,
                                ),
                                fontSize = 13.sp,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                modifier = Modifier.padding(bottom = 12.dp),
                            )
                            TextButton(
                                text = stringResource(R.string.restart_systemui),
                                enabled = module.alive && !sinkRestarting,
                                modifier = Modifier.fillMaxWidth(),
                                onClick = {
                                    sinkRestarting = true
                                    scope.launch {
                                        try {
                                            val restarted = withContext(Dispatchers.IO) {
                                                ModuleBridge.restartSystemUi()
                                            }
                                            sinkRestartFailed = !restarted
                                            if (restarted) sinkRestartPending = false
                                        } finally {
                                            sinkRestarting = false
                                        }
                                    }
                                },
                            )
                        }
                    }
                }
                }
            }
        }
    }
}

/**
 * Everything the module can be told about the lock screen, with what cover mode is played above.
 *
 * These are not app preferences: each one is a command to the hook inside SystemUI, and the
 * values shown are the ones it reports back. The picture above them is CoverDemo, the 趣味拟物
 * style animation that replaced the live composite on 2026-09-30 (user): it plays what cover mode
 * does, and still follows the three settings here that change the look - the style, where a
 * full-screen cover sits, and how small the clock goes.
 *
 * Cover, clock and media card settings share one list, each in its own section.
 *
 * Deliberately absent are the things that should never need a button. Hiding the wallpaper's
 * subject cut-out and giving the lock screen its own wallpaper are not choices - without them
 * cover mode renders wrong - so the module does both on its own.
 */
@Composable
internal fun CoverPageView(
    isBlurEnabled: Boolean,
    refreshKey: Int,
    extraBottomPadding: Dp = 0.dp,
    onBack: () -> Unit,
) {
    val context = LocalContext.current

    var module by remember { mutableStateOf(ModuleBridge.State()) }

    // Re-asked until it answers: this screen is reached straight after "重启全部作用域" as often
    // as not, and a single query then lands before SystemUI has a receiver - leaving every
    // control greyed out and every value at its default for as long as the screen stays open.
    // Asked again whenever the module is seen to go - a setting it did not acknowledge, or the
    // poll below going unanswered - and greyed out until it answers: the values on screen are
    // then only the last ones heard, and a switch moved on them would go nowhere.
    val lost by ModuleBridge.lost.collectAsState()
    LaunchedEffect(lost) { if (lost > 0) module = module.copy(alive = false) }
    LaunchedEffect(refreshKey, lost) { module = ModuleBridge.queryAlive(context) }
    // Polled while the page is open for the three things the rows under the picture read and
    // that change without a settings change: whether the clock style has glass, which route the
    // lyric came from, and the clock's size while nothing has set it. The reply is the old live
    // preview's, asked for without its pictures: this page draws none of them, and each one is
    // a software draw on SystemUI's main thread every poll.
    var artTrack by remember { mutableStateOf("") }
    LaunchedEffect(refreshKey, module.alive) {
        if (!module.alive) return@LaunchedEffect
        while (true) {
            val reply = ModuleBridge.preview(context, artTrack, shortcuts = false, shots = false)
            if (!reply.alive) {
                ModuleBridge.markLost()
                return@LaunchedEffect
            }
            if (!reply.artUnchanged) artTrack = reply.track
            if (reply.clockHasGlass != module.clockHasGlass) {
                module = module.copy(clockHasGlass = reply.clockHasGlass)
            }
            // Which route the words came from changes mid-track - the file answers first and the
            // network lands after it, or the session's own payload turns up last. Empty means a
            // module too old to send it.
            if (reply.lyricSource.isNotEmpty() && reply.lyricSource != module.lyricSource) {
                module = module.copy(lyricSource = reply.lyricSource)
            }
            // Only while the slider has never been moved: the size is then the dp default in
            // the style's terms, and it changes with the style. Once set, the slider owns it.
            if (module.clockSize <= 0f && reply.clockSize > 0f) {
                module = module.copy(clockSize = reply.clockSize)
            }
            delay(SHOT_POLL_MS)
        }
    }

    val enabled = module.alive
    val startTab = initialTab()
    var tab by rememberSaveable { mutableIntStateOf(startTab) }

    PageScaffold(
        title = stringResource(R.string.features_cover_title),
        isBlurEnabled = isBlurEnabled,
        extraBottomPadding = extraBottomPadding,
        onBack = onBack,
        pinned = {
            PageTabRow(listOf(stringResource(R.string.cover_section), stringResource(R.string.clock_section),
                stringResource(R.string.card_tab)), tab) { tab = it }
        },
    ) {
        item {
            TabContent(tab) { t ->
                when (t) {
                    0 -> CoverGroup(enabled, module) { module = it }
                    1 -> ClockGroup(enabled, module) { module = it }
                    else -> CardGroup(enabled, module) { module = it }
                }
            }
        }
    }
}



@Composable
internal fun ExtrasPageView(
    isBlurEnabled: Boolean,
    refreshKey: Int,
    extraBottomPadding: Dp = 0.dp,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    var module by remember { mutableStateOf(ModuleBridge.State()) }
    LaunchedEffect(refreshKey) { module = ModuleBridge.queryAlive(context) }
    // The dictionary is downloaded by the injected SystemUI process, so poll only while that
    // short-lived job is running. This keeps the row honest without a permanent background poll.
    LaunchedEffect(module.alive, module.onDeviceTransliterationState) {
        if (!module.alive || module.onDeviceTransliterationState != 1) return@LaunchedEffect
        while (module.onDeviceTransliterationState == 1) {
            delay(400)
            module = ModuleBridge.query(context)
        }
    }
    val startTab = initialTab()
    var tab by rememberSaveable { mutableIntStateOf(startTab) }
    PageScaffold(
        title = stringResource(R.string.extras_section),
        isBlurEnabled = isBlurEnabled,
        extraBottomPadding = extraBottomPadding,
        onBack = onBack,
        pinned = {
            PageTabRow(listOf(stringResource(R.string.lyrics_tab_sources), stringResource(R.string.lyrics_display_section),
                stringResource(R.string.lyrics_tab_effects)), tab) { tab = it }
        },
    ) {
        item {
            val lyricsOn = module.alive && module.lyricsUsed
            TabContent(tab) { t ->
                if (!module.lyricsUsed) MiuixText(
                    text = stringResource(R.string.lyrics_need_cover),
                    fontSize = 13.sp,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    modifier = Modifier.padding(horizontal = 28.dp).padding(top = 12.dp),
                )
                if (t == 0) LyricSearchControls(lyricsOn, module) { module = it }
                if (t == 1) {
                GlassPanel(
                    modifier = Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)
                ) {
                    LyricDisplayControls(
                        enabled = lyricsOn,
                        module = module,
                        onChange = { module = it },
                    )
                }
                }
                if (t == 2) LyricEffectsControls(
                    enabled = lyricsOn,
                    module = module,
                    onChange = { module = it },
                )
                if (t == 0) OnlineTranslationControls(lyricsOn, module) { module = it }
                if (t == 1) {
                LyricBehaviorControls(lyricsOn, module) { module = it }
                MiuixText(
                    text = stringResource(R.string.lyrics_two_finger_tap),
                    fontSize = 13.sp,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    modifier = Modifier.padding(horizontal = 28.dp).padding(bottom = 16.dp),
                )
                }
            }
        }
    }
}

/** Rows that belong together, with no heading: the gap between cards is what separates them. */
@Composable
private fun Cluster(content: @Composable ColumnScope.() -> Unit) =
    GlassPanel(Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp), content = content)

@Composable
private fun CoverGroup(
    alive: Boolean,
    module: ModuleBridge.State,
    onChange: (ModuleBridge.State) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var changingBackdrop by remember { mutableStateOf(false) }
    // Everything below is the cover's own.
    val enabled = alive && module.lockCover
    Column {
        Cluster {
            SwitchPreference(
                title = stringResource(R.string.lock_cover),
                summary = stringResource(R.string.lock_cover_summary),
                checked = module.lockCover,
                enabled = alive,
                onCheckedChange = {
                    onChange(module.copy(lockCover = it))
                    ModuleBridge.setLockCover(context, it)
                },
            )
            SwitchPreference(
                title = stringResource(R.string.cover_auto_open),
                summary = stringResource(R.string.cover_auto_open_summary),
                checked = module.autoOpenCover,
                enabled = enabled,
                onCheckedChange = {
                    onChange(module.copy(autoOpenCover = it))
                    ModuleBridge.setAutoOpenCover(context, it)
                },
            )
            GlassDropdownPreference(backdrop = LocalPopupBackdrop.current,
                title = stringResource(R.string.cover_style),
                items = listOf(stringResource(R.string.cover_style_full),
                    stringResource(R.string.cover_style_card)),
                selectedIndex = if (module.hidePlayerBackground) 1 else module.coverStyle.coerceIn(0, 1),
                enabled = enabled && !module.hidePlayerBackground,
                onSelectedIndexChange = {
                    onChange(module.copy(coverStyle = it))
                    ModuleBridge.setCoverStyle(context, "mode", it.toFloat())
                },
            )
            if (!module.hidePlayerBackground) {
                ValueSlider(title = stringResource(R.string.cover_full_blur),
                    summary = stringResource(R.string.cover_full_blur_summary),
                    value = module.fullBlur.toFloat(), valueRange = 0f..100f,
                    enabled = enabled, detent = 50f,
                    unit = "%", onValueChange = {
                        onChange(module.copy(fullBlur = it.toInt()))
                        ModuleBridge.setFullBlur(context, it.toInt())
                    })
            }
            // The square's size, place and corners were sliders here and are fixed - it fills the room
            // it has, sits in the middle of it, and takes the media card's own corner radius, all of
            // which are the same answer on every device. See CoverCardStyle.
            //
            // The one slider left belongs to the full-screen cover alone, and it is the one that has
            // to stay a slider: where the cover sits vertically is a share of the screen, and the
            // screen is not the same on every phone.
            if (module.coverStyle == 0 && !module.hidePlayerBackground) {
                ValueSlider(
                    title = stringResource(R.string.cover_bias),
                    value = module.bias,
                    valueRange = 0f..1f,
                    detent = 0.34f,
                    decimal = true,
                    enabled = enabled,
                    onValueChange = {
                        onChange(module.copy(bias = it))
                        ModuleBridge.setBias(context, it)
                    },
                )
            }
        }
        Cluster {
            SwitchPreference(
                title = stringResource(R.string.cover_hide_player_background),
                summary = stringResource(R.string.cover_hide_player_background_summary),
                checked = module.hidePlayerBackground,
                // Cover on tap already puts the player alone on the wallpaper; the open cover keeps its blur.
                enabled = enabled && !changingBackdrop && !module.coverOnTap,
                onCheckedChange = { hide ->
                    changingBackdrop = true
                    scope.launch {
                        try {
                            if (ModuleBridge.applyHidePlayerBackground(context, hide)) {
                                onChange(module.copy(hidePlayerBackground = hide))
                            }
                        } finally {
                            changingBackdrop = false
                        }
                    }
                },
            )
            SwitchPreference(
                title = stringResource(R.string.cover_on_tap),
                summary = stringResource(R.string.cover_on_tap_summary),
                checked = module.coverOnTap,
                enabled = enabled && !changingBackdrop,
                onCheckedChange = { on ->
                    if (on && module.hidePlayerBackground) {
                        // The wallpaper background is blocked while this is on, so it is turned off first.
                        changingBackdrop = true
                        scope.launch {
                            try {
                                if (ModuleBridge.applyHidePlayerBackground(context, false)) {
                                    onChange(module.copy(hidePlayerBackground = false, coverOnTap = true))
                                    ModuleBridge.setCoverOnTap(context, true)
                                }
                            } finally {
                                changingBackdrop = false
                            }
                        }
                    } else {
                        onChange(module.copy(coverOnTap = on))
                        ModuleBridge.setCoverOnTap(context, on)
                    }
                },
            )
            if (module.hidePlayerBackground) {
                ValueSlider(title = stringResource(R.string.cover_wallpaper_dim),
                    summary = stringResource(R.string.cover_wallpaper_dim_summary),
                    value = module.wallpaperDim.toFloat(), valueRange = 0f..80f,
                    enabled = enabled && !changingBackdrop, detent = 35f,
                    unit = "%", onValueChange = {
                        onChange(module.copy(wallpaperDim = it.toInt()))
                        ModuleBridge.setWallpaperDim(context, it.toInt())
                    })
            }
            val miniConfig = JSONObject(module.miniConfig)
            SwitchPreference(
                title = stringResource(R.string.mini_media_collapsed),
                summary = stringResource(R.string.mini_media_collapsed_summary),
                checked = miniConfig.optBoolean(MiniPlayerConfig.MEDIA_COLLAPSED_DEFAULT),
                enabled = enabled && miniConfig.optBoolean(MiniPlayerConfig.ENABLED),
                onCheckedChange = { collapsed ->
                    val next = MiniPlayerConfig.normalizedJson(
                        JSONObject(module.miniConfig)
                            .put(MiniPlayerConfig.MEDIA_COLLAPSED_DEFAULT, collapsed).toString())
                    onChange(module.copy(miniConfig = next))
                    ModuleBridge.setMiniConfig(context, next)
                },
            )
        }
        Cluster {
            SwitchPreference(
                title = stringResource(R.string.cover_flip),
                summary = stringResource(R.string.cover_flip_summary),
                checked = module.coverFlip,
                // The wallpaper background forces the card, whatever style is saved.
                enabled = enabled && (module.coverStyle == 1 || module.hidePlayerBackground),
                onCheckedChange = {
                    onChange(module.copy(coverFlip = it))
                    ModuleBridge.setCoverFlip(context, it)
                },
            )
            SwitchPreference(
                title = stringResource(R.string.cover_glow_drift),
                summary = stringResource(R.string.cover_glow_drift_summary),
                checked = module.glowDrift,
                enabled = enabled && !module.hidePlayerBackground,
                onCheckedChange = {
                    onChange(module.copy(glowDrift = it))
                    ModuleBridge.setGlowDrift(context, it)
                },
            )
            if (module.glowDrift && module.coverStyle == 1) {
                GlassDropdownPreference(backdrop = LocalPopupBackdrop.current,
                    title = stringResource(R.string.cover_glow_style),
                    items = listOf(stringResource(R.string.cover_glow_style_gradient),
                        stringResource(R.string.cover_glow_style_mesh)),
                    selectedIndex = if (module.meshBackdrop) 1 else 0,
                    enabled = enabled && module.coverStyle == 1 && !module.hidePlayerBackground,
                    onSelectedIndexChange = {
                        onChange(module.copy(meshBackdrop = it == 1))
                        ModuleBridge.setMeshBackdrop(context, it == 1)
                    },
                )
            }
        }
    }
}

@Composable
private fun ClockGroup(
    enabled: Boolean,
    module: ModuleBridge.State,
    onChange: (ModuleBridge.State) -> Unit,
) {
    val context = LocalContext.current
    Column {
        Cluster {
            // Cap the collapsed clock at 55% to leave enough space for the big artwork.
            ValueSlider(
                title = stringResource(R.string.clock_size),
                summary = stringResource(R.string.clock_size_summary),
                value = (if (module.clockSize > 0f) module.clockSize else DEFAULT_CLOCK_SIZE)
                    .coerceIn(CLOCK_SIZE_MIN, 0.55f),
                valueRange = CLOCK_SIZE_MIN..0.55f,
                detent = DEFAULT_CLOCK_SIZE,
                enabled = enabled && module.lockCover,
                unit = "%",
                displayScale = 100f,
                onValueChange = {
                    val size = (it * 100f).roundToInt() / 100f
                    onChange(module.copy(clockSize = size))
                    ModuleBridge.setClockSize(context, size)
                },
            )
            SwitchPreference(
                title = stringResource(R.string.clock_beside_date),
                summary = stringResource(R.string.clock_beside_date_summary),
                checked = module.clockBesideDate,
                enabled = enabled && module.lockCover,
                onCheckedChange = {
                    onChange(module.copy(clockBesideDate = it))
                    ModuleBridge.setClockBesideDate(context, it)
                },
            )
            SwitchPreference(
                title = stringResource(R.string.hide_clock_on_music),
                summary = stringResource(R.string.hide_clock_on_music_summary),
                checked = module.hideClockOnMusic,
                enabled = enabled && module.lockCover,
                onCheckedChange = {
                    onChange(module.copy(hideClockOnMusic = it))
                    ModuleBridge.setHideClockOnMusic(context, it)
                },
            )
        }
        Cluster {
            // Three rows were here and are gone: how far the date and the clock are moved together,
            // how solid the liquid-glass styles go, and the spring the whole transition runs on. All
            // three are fixed now - the first at the value cover mode has always been tuned to, the
            // second at the OEM's own ramp end, and the spring at the OEM's preset for this
            // transition, which is also what the wallpaper's crossfade is derived from. A fourth, the
            // full-screen AOD keeping cover mode's small clock, is fixed on. See Main and LyricStyle
            // for each value.
            //
            // Not a cover setting and not tied to cover mode: it is the clock the lock screen always
            // has. It sits here because this is the page about the clock, and it is a switch rather
            // than something always on because it changes what the clock looks like - which the
            // other restrictions this module lifts do not.
            //
            // The summary is the switch's own caveat, asked for by the user: the hook is on the
            // clock's isColonShow, so it can only speak for a style that has a colon to show.
            SwitchPreference(
                title = stringResource(R.string.clock_force_colon),
                summary = stringResource(R.string.clock_force_colon_summary),
                checked = module.forceColon,
                enabled = enabled,
                onCheckedChange = {
                    onChange(module.copy(forceColon = it))
                    ModuleBridge.setForceColon(context, it)
                },
            )
        }
    }
}

@Composable
private fun LyricSourceStatus(module: ModuleBridge.State) {
    val context = LocalContext.current
    // Whether a provider module is installed is a fact about the package list and does not
    // change while the page is open; whether one is working comes from the module.
    val providerInstalled = remember {
        LYRIC_PROVIDERS.any {
            try {
                context.packageManager.getPackageInfo(it, 0)
                true
            } catch (_: Throwable) {
                false
            }
        }
    }
    // What this row says, and there are two things it can be saying.
    //
    // The one it says nearly always is WHERE the words on the lock screen came from. The module
    // tries its routes best-first - the session's own lyricInfo, the Lyricon bridge, the song's
    // own file, then two catalogues over the network - and reports which one answered; the row
    // names it. That is a better answer than the one this row used to give, which was whether
    // LyricInfo was installed. A phone with no LyricInfo at all still gets lyrics from its own
    // files and from the network, and a phone that has it still gets most of them elsewhere: the
    // old row warned about a problem that in practice was not one, in red, on a working phone.
    //
    // The other is the one case worth a warning: neither LyricInfo nor a Lyricon central is on
    // the phone, so nothing here reads a player's own lyric and every word has to come from a
    // file or a lookup. Both are checked because they are two different modules doing the same
    // job - LyricInfo hooks eight players, Lyricon takes whatever publishes to it - and either
    // one is enough.
    val missingModule = !providerInstalled && !module.lyriconInstalled
    val source = lyricSourceLabel(module.lyricSource)
    val title = when {
        missingModule -> stringResource(R.string.lyrics_provider_title_missing)
        source == null -> stringResource(R.string.lyrics_source_none)
        else -> stringResource(R.string.lyrics_source, source)
    }
    val summary = if (missingModule) R.string.lyrics_provider_missing
                  else R.string.lyrics_provider_ready
    // Said twice, because once was not enough. The row standing at the top of the group is
    // always there; this is the interruption, and it is only worth interrupting for the one
    // state that asks for something to be done.
    var showNotice by remember { mutableStateOf(false) }
    var countdown by remember { mutableIntStateOf(PROVIDER_NOTICE_SECONDS) }
    LaunchedEffect(missingModule, module.alive) {
        // Only once the module has answered: before that every field reads as its default, and
        // "there is no provider on this phone" would be the state of one that had simply not
        // been asked yet.
        if (missingModule && module.alive && !LyricsNotice.seen(context)) {
            showNotice = true
        }
    }
    LaunchedEffect(showNotice) {
        if (!showNotice) return@LaunchedEffect
        countdown = PROVIDER_NOTICE_SECONDS
        while (countdown > 0) {
            delay(1_000)
            countdown--
        }
    }
    GlassDialog(backdrop = LocalPopupBackdrop.current,
        show = showNotice,
        title = title,
        summary = stringResource(summary),
        // Held for fifteen seconds, and held means held: an outside tap and the back gesture
        // both come through here, so there is no way out of it before the button unlocks. A
        // notice asking for a module to be installed is read by nobody if it can be flicked
        // away, and on most phones this one has already been flicked away once.
        onDismissRequest = {
            if (countdown == 0) {
                showNotice = false
                LyricsNotice.markSeen(context)
            }
        },
    ) {
        val dismiss = LocalDismissState.current
        GlassTextButton(
            modifier = Modifier.fillMaxWidth(),
            text = if (countdown > 0) {
                stringResource(R.string.lyrics_provider_got_it_wait, countdown)
            } else {
                stringResource(R.string.lyrics_provider_got_it)
            },
            enabled = countdown == 0,
            onClick = { dismiss?.invoke() },
        )
    }
        // The standing half of the same statement. It never goes away and it never asks to be
        // dismissed, which is what makes it useful on the visit after the notice was flicked
        // away - or on a phone where the module had not answered yet when the notice was due.
        BasicComponent(
            title = title,
            titleColor = BasicComponentDefaults.titleColor(
                color = if (missingModule) MiuixTheme.colorScheme.error
                        else MiuixTheme.colorScheme.onBackground,
            ),
            summary = stringResource(summary),
        )
}

@Composable
private fun LyricDisplayControls(
    enabled: Boolean,
    module: ModuleBridge.State,
    onChange: (ModuleBridge.State) -> Unit,
) {
    val context = LocalContext.current
    Column {
        val alignModes = listOf(
            stringResource(R.string.lyrics_align_left),
            stringResource(R.string.lyrics_align_center),
            stringResource(R.string.lyrics_align_right),
        )
        GlassDropdownPreference(backdrop = LocalPopupBackdrop.current,
            title = stringResource(R.string.lyrics_align),
            items = alignModes,
            selectedIndex = module.lyricsAlign.coerceIn(0, alignModes.lastIndex),
            enabled = enabled,
            onSelectedIndexChange = {
                onChange(module.copy(lyricsAlign = it))
                ModuleBridge.setLyricsAlign(context, it)
            },
        )
        SwitchPreference(
            title = stringResource(R.string.lyrics_trans),
            checked = module.lyricsTrans,
            enabled = enabled,
            onCheckedChange = {
                onChange(module.copy(lyricsTrans = it))
                ModuleBridge.setLyricsTrans(context, it)
            },
        )
        if (module.lyricsTrans) {
            ValueSlider(
                title = stringResource(R.string.lyrics_translation_size),
                value = module.lyricsTranslationSizeSp,
                valueRange = 8f..24f,
                enabled = enabled,
                detent = 12.5f,
                unit = " sp",
                decimal = true,
                steps = 159,
                onValueChange = {
                    onChange(module.copy(lyricsTranslationSizeSp = it))
                    ModuleBridge.setLyricsTranslationSize(context, it)
                },
            )
        }
        SwitchPreference(
            title = stringResource(R.string.lyrics_roma),
            checked = module.lyricsRoma,
            enabled = enabled,
            onCheckedChange = {
                onChange(module.copy(lyricsRoma = it))
                ModuleBridge.setLyricsRoma(context, it)
            },
        )
        if (module.lyricsRoma) {
            SwitchPreference(
                title = stringResource(R.string.lyrics_on_device_transliteration),
                summary = stringResource(R.string.lyrics_on_device_transliteration_summary),
                checked = module.onDeviceTransliteration,
                enabled = enabled,
                onCheckedChange = {
                    onChange(module.copy(onDeviceTransliteration = it))
                    ModuleBridge.setOnDeviceTransliteration(context, it)
                },
            )
            if (module.onDeviceTransliteration) ArrowPreference(
                title = stringResource(R.string.lyrics_dictionaries),
                summary = stringResource(R.string.lyrics_dictionaries_summary),
                enabled = enabled,
                onClick = { context.startActivity(Intent(context, DictionaryActivity::class.java)) },
            )
        }

    }

}

@Composable
private fun OnlineTranslationControls(
    lyricsOn: Boolean,
    module: ModuleBridge.State,
    onChange: (ModuleBridge.State) -> Unit,
) {
    val context = LocalContext.current
    // It fills the translation line, so it goes with it.
    val enabled = lyricsOn && module.lyricsTrans
    var showCredentials by remember { mutableStateOf(false) }
    SmallTitle(text = stringResource(R.string.extras_online_translation))
    GlassPanel(Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
        val modes = listOf(
            stringResource(R.string.lyrics_online_mode_off),
            stringResource(R.string.lyrics_online_mode_dual),
        )
        GlassDropdownPreference(backdrop = LocalPopupBackdrop.current,
            title = stringResource(R.string.lyrics_online_mode),
            summary = stringResource(if (module.lyricsTrans) R.string.lyrics_online_mode_summary
                else R.string.lyrics_online_needs_trans),
            items = modes,
            selectedIndex = if (module.lyricOnlineMode <= 0) 0 else 1,
            enabled = enabled,
            onSelectedIndexChange = {
                val mode = if (it <= 0) 0 else 1
                val updated = module.copy(lyricOnlineMode = mode)
                onChange(updated)
                ModuleBridge.setLyricTranslateConfig(
                    context, updated.lyricTranslateEndpoint, updated.lyricTranslateApiKey,
                    updated.lyricTranslateSource, updated.lyricTranslateTarget, mode,
                    updated.lyricTranslateProvider,
                )
            },
        )
        if (module.lyricOnlineMode > 0) {
            val providers = listOf(
                TranslationProvider.CUSTOM,
                TranslationProvider.GOOGLE,
                TranslationProvider.DEEPL_FREE,
                TranslationProvider.DEEPL_PRO,
            )
            GlassDropdownPreference(backdrop = LocalPopupBackdrop.current,
                title = stringResource(R.string.lyrics_online_backend),
                summary = stringResource(R.string.lyrics_online_provider_summary),
                items = listOf(
                    stringResource(R.string.lyrics_online_provider_custom),
                    stringResource(R.string.lyrics_online_provider_google),
                    stringResource(R.string.lyrics_online_provider_deepl_free),
                    stringResource(R.string.lyrics_online_provider_deepl_pro),
                ),
                selectedIndex = providers.indexOf(module.lyricTranslateProvider).coerceAtLeast(0),
                enabled = enabled,
                onSelectedIndexChange = { index ->
                    val provider = providers[index]
                    if (provider != module.lyricTranslateProvider) {
                        val updated = module.copy(lyricTranslateProvider = provider,
                            lyricTranslateApiKey = "")
                        onChange(updated)
                        ModuleBridge.setLyricTranslateConfig(
                            context, updated.lyricTranslateEndpoint, "",
                            updated.lyricTranslateSource, updated.lyricTranslateTarget,
                            updated.lyricOnlineMode, provider,
                        )
                    }
                },
            )
            ArrowPreference(
                title = stringResource(R.string.lyrics_online_credentials),
                summary = stringResource(
                    if ((module.lyricTranslateProvider == TranslationProvider.CUSTOM &&
                            module.lyricTranslateEndpoint.isBlank()) ||
                        (module.lyricTranslateProvider != TranslationProvider.CUSTOM &&
                            module.lyricTranslateApiKey.isBlank()))
                        R.string.lyrics_online_backend_unset
                    else R.string.lyrics_online_credentials_ready,
                ),
                enabled = enabled,
                onClick = { showCredentials = true },
            )
        }
    }
    if (showCredentials) {
        TranslationCredentialsDialog(module, onDismiss = {
            showCredentials = false
        }) {
            onChange(it)
            ModuleBridge.setLyricTranslateConfig(
                context, it.lyricTranslateEndpoint, it.lyricTranslateApiKey,
                it.lyricTranslateSource, it.lyricTranslateTarget,
                it.lyricOnlineMode, it.lyricTranslateProvider,
            )
        }
    }
}

@Composable
private fun TranslationCredentialsDialog(
    state: ModuleBridge.State,
    onDismiss: () -> Unit,
    onSave: (ModuleBridge.State) -> Unit,
) {
    val provider = state.lyricTranslateProvider
    val custom = provider == TranslationProvider.CUSTOM
    var endpoint by remember(provider) { mutableStateOf(state.lyricTranslateEndpoint) }
    var apiKey by remember(provider) { mutableStateOf(state.lyricTranslateApiKey) }
    var source by remember(provider) { mutableStateOf(state.lyricTranslateSource) }
    var target by remember(provider) { mutableStateOf(state.lyricTranslateTarget) }
    val sourceCode = source.trim().ifEmpty { "auto" }
    val targetCode = target.trim().ifEmpty { "en" }
    val languagePattern = Regex("[a-zA-Z]{2,3}(-[a-zA-Z]{2,4})?")
    val valid = (if (custom) TranslationProvider.isValidCustomEndpoint(endpoint)
        else apiKey.isNotBlank()) && !apiKey.contains('\n') && !apiKey.contains('\r') &&
        (sourceCode.equals("auto", ignoreCase = true) || languagePattern.matches(sourceCode)) &&
        languagePattern.matches(targetCode)
    var open by remember { mutableStateOf(true) } // false plays the exit animation; the caller drops it after
    GlassDialog(backdrop = LocalPopupBackdrop.current,
        show = open,
        title = stringResource(R.string.lyrics_online_credentials),
        summary = stringResource(when (provider) {
            TranslationProvider.GOOGLE -> R.string.lyrics_online_google_note
            TranslationProvider.DEEPL_FREE -> R.string.lyrics_online_deepl_free_note
            TranslationProvider.DEEPL_PRO -> R.string.lyrics_online_deepl_pro_note
            else -> R.string.lyrics_online_custom_note
        }),
        onDismissRequest = { open = false },
        onDismissFinished = onDismiss,
    ) {
        val dismiss = LocalDismissState.current
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
            if (custom) {
                GlassTextField(
                    value = endpoint, onValueChange = { endpoint = it }, singleLine = true,
                    label = stringResource(R.string.lyrics_online_endpoint_hint),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                )
            }
            GlassTextField(
                value = apiKey, onValueChange = { apiKey = it }, singleLine = true,
                label = stringResource(if (custom) R.string.lyrics_online_api_key_hint
                    else R.string.lyrics_online_api_key_required),
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
            )
            GlassTextField(
                value = source, onValueChange = { source = it }, singleLine = true,
                label = stringResource(R.string.lyrics_online_source_hint),
                modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
            )
            GlassTextField(
                value = target, onValueChange = { target = it }, singleLine = true,
                label = stringResource(R.string.lyrics_online_target_hint),
                modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
            )
            MiuixText(text = stringResource(R.string.lyrics_online_language_note), fontSize = 13.sp)
            if (!valid) {
                MiuixText(text = stringResource(R.string.lyrics_online_invalid_config),
                    color = MiuixTheme.colorScheme.error, fontSize = 13.sp)
            }
            GlassTextButton(
                text = stringResource(R.string.lyrics_online_save), enabled = valid,
                modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                onClick = {
                    onSave(state.copy(lyricTranslateEndpoint = endpoint.trim(),
                        lyricTranslateApiKey = apiKey.trim(), lyricTranslateSource = sourceCode,
                        lyricTranslateTarget = targetCode))
                    dismiss?.invoke()
                },
            )
            GlassTextButton(text = stringResource(R.string.lyrics_online_cancel),
                modifier = Modifier.fillMaxWidth(), onClick = { dismiss?.invoke() })
        }
    }
}

/** Saves the lyrics the lock screen is showing as an .lrc file. */
@Composable
private fun LyricExportPreference(enabled: Boolean) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var lrc by remember { mutableStateOf<String?>(null) }
    // octet-stream, not text/plain: the picker would otherwise turn ".lrc" into ".lrc.txt".
    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { uri ->
        val text = lrc ?: return@rememberLauncherForActivityResult
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openOutputStream(uri)?.use { it.write(text.toByteArray()) } != null
                }.getOrDefault(false)
            }
            Toast.makeText(context, if (ok) R.string.export_success else R.string.export_failed,
                Toast.LENGTH_SHORT).show()
        }
    }
    ArrowPreference(
        title = stringResource(R.string.lyrics_export),
        summary = stringResource(R.string.lyrics_export_summary),
        enabled = enabled,
        onClick = {
            scope.launch {
                val text = ModuleBridge.lyricsLrc(context)
                if (text.isNullOrBlank()) {
                    Toast.makeText(context, R.string.lyrics_export_none, Toast.LENGTH_SHORT).show()
                    return@launch
                }
                lrc = text
                val tag = { k: String -> Regex("""^\[$k:(.*)]$""", RegexOption.MULTILINE)
                    .find(text)?.groupValues?.get(1)?.trim() }
                val name = listOfNotNull(tag("ar"), tag("ti")).joinToString(" - ")
                    .ifBlank { "lyrics" }.replace(Regex("""[\\/:*?"<>|]"""), "_")
                launcher.launch("$name.lrc")
            }
        },
    )
}

@Composable
private fun LyricSearchControls(
    enabled: Boolean,
    module: ModuleBridge.State,
    onChange: (ModuleBridge.State) -> Unit,
) {
    val context = LocalContext.current
    Column {
        SmallTitle(text = stringResource(R.string.lyrics_search_section))
        GlassPanel(Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
            LyricSourceStatus(module)
            GlassDropdownPreference(backdrop = LocalPopupBackdrop.current,
                title = stringResource(R.string.lyrics_search_mode),
                summary = stringResource(when (module.lyricsSearchMode) {
                    1 -> R.string.lyrics_search_extended_summary
                    2 -> R.string.lyrics_search_hybrid_summary
                    else -> R.string.lyrics_search_original_summary
                }),
                items = listOf(stringResource(R.string.lyrics_search_original),
                    stringResource(R.string.lyrics_search_extended),
                    stringResource(R.string.lyrics_search_hybrid)),
                selectedIndex = module.lyricsSearchMode.coerceIn(0, 2),
                enabled = enabled,
                onSelectedIndexChange = {
                    onChange(module.copy(lyricsSearchMode = it))
                    ModuleBridge.setLyricsSearchMode(context, it)
                },
            )
            LyricExportPreference(enabled)
        }
        if (module.lyricsSearchMode == 1 || module.lyricsSearchMode == 2) {
            SmallTitle(text = stringResource(R.string.extras_lyric_providers))
            GlassPanel(Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
            SwitchPreference(
                title = stringResource(R.string.extras_provider_variants),
                summary = stringResource(R.string.extras_provider_variants_summary),
                checked = module.providerVariants,
                enabled = enabled,
                onCheckedChange = {
                    val updated = module.copy(providerVariants = it)
                    onChange(updated)
                    ModuleBridge.setLyricProviders(context, updated)
                },
            )
            @Composable
            fun providerPreference(titleId: Int, checked: Boolean, update: (Boolean) -> ModuleBridge.State) {
                SwitchPreference(
                    title = stringResource(titleId),
                    checked = checked,
                    enabled = enabled,
                    onCheckedChange = {
                        val updated = update(it)
                        onChange(updated)
                        ModuleBridge.setLyricProviders(context, updated)
                    },
                )
            }
            providerPreference(R.string.extras_provider_qq, module.providerQq) {
                module.copy(providerQq = it)
            }
            providerPreference(R.string.extras_provider_netease, module.providerNetease) {
                module.copy(providerNetease = it)
            }
            providerPreference(R.string.extras_provider_kuwo, module.providerKuwo) {
                module.copy(providerKuwo = it)
            }
            providerPreference(R.string.extras_provider_kugou, module.providerKugou) {
                module.copy(providerKugou = it)
            }
            providerPreference(R.string.extras_provider_lrclib, module.providerLrcLib) {
                module.copy(providerLrcLib = it)
            }
            providerPreference(R.string.extras_provider_binilyrics, module.providerBiniLyrics) {
                module.copy(providerBiniLyrics = it)
            }
        }
        }
    }
}

@Composable
private fun LyricEffectsControls(
    enabled: Boolean,
    module: ModuleBridge.State,
    onChange: (ModuleBridge.State) -> Unit,
) {
    val context = LocalContext.current
    Column {
        GlassPanel(Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
            SwitchPreference(
                title = stringResource(R.string.hyper_gradient),
                summary = stringResource(R.string.hyper_gradient_summary),
                checked = module.hyperGradient,
                enabled = enabled,
                onCheckedChange = {
                    onChange(module.copy(hyperGradient = it))
                    ModuleBridge.setHyperGradient(context, it)
                },
            )
        }
        GlassPanel(Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
            ValueSlider(
                title = stringResource(R.string.lyrics_depth_blur),
                summary = stringResource(R.string.lyrics_depth_blur_summary),
                value = module.lyricsDepthBlur.toFloat(), valueRange = 0f..200f,
                enabled = enabled, detent = 100f,
                unit = "%",
                onValueChange = {
                    val percent = it.toInt()
                    onChange(module.copy(lyricsDepthBlur = percent))
                    ModuleBridge.setLyricsDepthBlur(context, percent)
                },
            )
            SwitchPreference(
                title = stringResource(R.string.lyrics_groups),
                summary = stringResource(R.string.lyrics_groups_summary),
                checked = module.lyricsGroups,
                enabled = enabled,
                onCheckedChange = {
                    onChange(module.copy(lyricsGroups = it))
                    ModuleBridge.setLyricsGroups(context, it)
                },
            )
            SwitchPreference(
                title = stringResource(R.string.lyrics_hdr),
                summary = stringResource(R.string.lyrics_hdr_summary),
                checked = module.lyricsHdr,
                enabled = enabled,
                onCheckedChange = {
                    onChange(module.copy(lyricsHdr = it))
                    ModuleBridge.setLyricsHdr(context, it)
                },
            )
        }
    }
}

@Composable
private fun LyricBehaviorControls(
    enabled: Boolean,
    module: ModuleBridge.State,
    onChange: (ModuleBridge.State) -> Unit,
) {
    val context = LocalContext.current
    SmallTitle(text = stringResource(R.string.lyrics_behavior_section))
    GlassPanel(Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
        SwitchPreference(
            title = stringResource(R.string.lyrics_offline_cache),
            summary = stringResource(R.string.lyrics_offline_cache_summary),
            checked = module.lyricOfflineCache,
            enabled = enabled,
            onCheckedChange = {
                onChange(module.copy(lyricOfflineCache = it))
                ModuleBridge.setLyricOfflineCache(context, it)
            },
        )
        SwitchPreference(
            title = stringResource(R.string.lyrics_keep_on),
            checked = module.lyricsKeepOn,
            enabled = enabled,
            onCheckedChange = {
                onChange(module.copy(lyricsKeepOn = it))
                ModuleBridge.setLyricsKeepOn(context, it)
            },
        )
        SwitchPreference(
            title = stringResource(R.string.lyrics_close_without_lyrics),
            summary = stringResource(R.string.lyrics_close_without_lyrics_summary),
            checked = module.closeLyriclessCover,
            enabled = enabled,
            onCheckedChange = {
                onChange(module.copy(closeLyriclessCover = it))
                ModuleBridge.setCloseLyriclessCover(context, it)
            },
        )
    }
}


/**
 * The media card group. Everything else on this page adjusts something the module was already
 * doing; this is the one place it reaches into the OEM's card, so both switches default to off
 * and both only apply while cover mode is on.
 */
@Composable
private fun CardGroup(
    enabled: Boolean,
    module: ModuleBridge.State,
    onChange: (ModuleBridge.State) -> Unit,
) {
    val context = LocalContext.current
    Cluster {
        // Two switches were here and are gone: hiding the card's thumbnail, and bringing it back
        // while the lyrics are up. Both are on and neither is a setting - the artwork is the
        // wallpaper in this mode, so the thumbnail is a second copy of it, and the exception that
        // shows it again is what the lyrics being up is for. See Main.sMcHideArt.
        //
        // Requested for a reason of its own: on this card the real play/pause button sits over
        // the fingerprint sensor, so a thumb aiming for it unlocks the phone instead. The title
        // is the one part of the card that is both big and far from the sensor.
        SwitchPreference(
            title = stringResource(R.string.card_title_tap),
            checked = module.mcTitleTap,
            enabled = enabled && module.lockCover,
            onCheckedChange = {
                onChange(module.copy(mcTitleTap = it))
                ModuleBridge.setCardTitleTap(context, it)
            },
        )
        SwitchPreference(
            title = stringResource(R.string.card_title_center),
            summary = stringResource(R.string.card_title_center_summary),
            checked = module.mcTitleCenter,
            enabled = enabled && module.lockCover,
            onCheckedChange = {
                onChange(module.copy(mcTitleCenter = it))
                ModuleBridge.setCardTitleCenter(context, it)
            },
        )
        SwitchPreference(
            title = stringResource(R.string.cover_fold_notifs),
            summary = stringResource(R.string.cover_fold_notifs_summary),
            checked = module.mcFoldNotifs,
            enabled = enabled && module.lockCover,
            onCheckedChange = {
                onChange(module.copy(mcFoldNotifs = it))
                ModuleBridge.setCardFoldNotifs(context, it)
            },
        )
        // The progress bar's glow, the island's look on the card's own bar (#49). Not tied to
        // cover mode either: it is the OEM's card in every mode.
        SwitchPreference(
            title = stringResource(R.string.media_bar_glow),
            checked = module.mediaBarGlow,
            // ColorOS 17's card draws a bar of its own.
            enabled = enabled && com.os4.musiccover.MediaCardConfig.parse(module.mediaCardConfig)
                .getValue("notification.style") != com.os4.musiccover.MediaCardConfig.STYLE_COLOROS,
            onCheckedChange = {
                onChange(module.copy(mediaBarGlow = it))
                ModuleBridge.setMediaBarGlow(context, it)
            },
        )
    }
}

/**
 * A slider with its current value printed opposite the title. Without the number there is no way
 * to tell where you have dragged to, which matters here because these values get compared against
 * ones written down in the notes.
 *
 * [detent] marks the module default with a dot and uses miuix's key point haptic feedback.
 */
@Composable
internal fun ValueSlider(
    title: String,
    summary: String? = null,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    enabled: Boolean,
    detent: Float,
    unit: String = "",
    displayScale: Float = 1f,
    decimal: Boolean = false,
    steps: Int = 0,
    onValueChange: (Float) -> Unit,
) {
    fun number(raw: Float): String {
        val shown = raw * displayScale
        return when {
            decimal -> format(shown)
            displayScale != 1f -> shown.roundToInt().toString()
            else -> shown.toInt().toString()
        }
    }
    var editing by rememberSaveable { mutableStateOf(false) }
    var input by rememberSaveable { mutableStateOf("") }
    var initialInput by rememberSaveable { mutableStateOf("") }
    var useDefault by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(enabled) {
        if (!enabled) editing = false
    }
    Column(Modifier.fillMaxWidth()) {
        BasicComponent(
            title = title,
            summary = summary,
            enabled = enabled,
            endActions = {
                MiuixText(
                    text = number(value) + unit,
                    modifier = Modifier
                        .clickable(enabled = enabled) {
                            initialInput = number(value)
                            input = initialInput
                            useDefault = false
                            editing = true
                        }
                        .padding(start = 8.dp, top = 6.dp, bottom = 6.dp),
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                    color = if (enabled) MiuixTheme.colorScheme.primary
                        else MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            },
        )
        Slider(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
            value = value,
            onValueChange = {
                // Miuix snaps to each step. Remove float error before saving the snapped value.
                onValueChange(if (steps > 0) (it * 100f).roundToInt() / 100f else it)
            },
            valueRange = valueRange,
            steps = steps,
            enabled = enabled,
            // Step is what makes a key point produce a tick at all; the default effect only fires
            // at the two ends of the track (SliderHapticEffect.Edge), and those ends keep firing
            // either way, because the edge haptic is played before the key point is looked at.
            hapticEffect = SliderDefaults.SliderHapticEffect.Step,
            keyPoints = listOf(detent),
            showKeyPoints = true,
            // The library's magnet would pull the value onto the key point from 2% of the range
            // away, which is a snap rather than a tick, and it would take the values just either
            // side of the detent out of what this slider can be set to. Off, deliberately: the
            // detent is there to be felt, not to stop the finger short.
            magnetThreshold = 0f,
        )
    }

    val valid = input.trim().replace(',', '.').toFloatOrNull()
        ?.takeIf { it.isFinite() && (decimal || it == it.toInt().toFloat()) }
        ?.let { it / displayScale }
        ?.takeIf { it in valueRange }
    GlassDialog(backdrop = LocalPopupBackdrop.current,
        show = editing,
        title = title,
        summary = stringResource(
            R.string.slider_value_bounds,
            number(detent) + unit,
            number(valueRange.start) + unit,
            number(valueRange.endInclusive) + unit,
        ),
        onDismissRequest = { editing = false },
    ) {
        val dismiss = LocalDismissState.current
        val gap = 10.dp
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(gap)) {
            GlassTextField(
                value = input,
                onValueChange = {
                    input = it
                    useDefault = false
                },
                label = title,
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                modifier = Modifier.fillMaxWidth(),
            )
            GlassTextButton(
                text = stringResource(R.string.slider_use_default),
                modifier = Modifier.fillMaxWidth(),
                onClick = {
                    input = number(detent)
                    useDefault = true
                },
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(gap)) {
                GlassTextButton(
                    text = stringResource(R.string.lyrics_online_cancel),
                    modifier = Modifier.weight(1f),
                    onClick = { dismiss?.invoke() ?: run { editing = false } },
                )
                GlassTextButton(
                    text = stringResource(R.string.lyrics_online_save),
                    enabled = valid != null,
                    modifier = Modifier.weight(1f),
                    onClick = {
                        if (useDefault) {
                            onValueChange(detent)
                        } else if (valid != null && input != initialInput) {
                            onValueChange(if (decimal) (valid * 100f).roundToInt() / 100f else valid)
                        }
                        dismiss?.invoke() ?: run { editing = false }
                    },
                )
            }
        }
    }
}

/**
 * How often the page re-asks the module for what its rows show. Long enough to be invisible on
 * the battery, short enough that a skipped track catches up before it is worth wondering about.
 */
private const val SHOT_POLL_MS = 3000L

/** The clock size's floor and default, matching CLOCK_SIZE_MIN and DEFAULT_CLOCK_SIZE in Main. */
private const val CLOCK_SIZE_MIN = 0.05f
private const val DEFAULT_CLOCK_SIZE = 0.09f

/** Two decimals, without dragging java.util.Formatter's locale into it. */
private fun format(v: Float): String {
    val hundredths = (v * 100f).roundToInt()
    return "${hundredths / 100}.${(hundredths % 100).toString().padStart(2, '0')}"
}

/**
 * Provider modules that write a whole lyric to the media session, where we read it.
 *
 * Both variants of LyricInfo. Declared in the manifest's <queries> as well, or the lookup throws
 * NameNotFound on Android 11 and up whether or not the package is installed.
 */
private val LYRIC_PROVIDERS = listOf(
    "com.lidesheng.lyricinfo",
    "com.lidesheng.lyricinfo.lite",
)

/** How long the provider notice holds its own dismiss button, in seconds. */
private const val PROVIDER_NOTICE_SECONDS = 15

/**
 * The route the module named, as something to read on the row - or null when it named none, or
 * named one this build has never heard of, which is what a newer module's new route looks like
 * from here. A route with no name is shown as "no source" rather than as a raw word: a word out
 * of LockLyrics.srcName is not something to put in front of a user.
 *
 * The names are the app's, not the module's, and deliberately so: "qq" is what the code calls it
 * and "QQ 音乐" is what a person calls it, and the mapping is the kind of thing that belongs on
 * the side that draws the screen.
 */
@Composable
private fun lyricSourceLabel(source: String): String? = when (source) {
    "session" -> stringResource(R.string.lyrics_source_session)
    "lyricon" -> stringResource(R.string.lyrics_source_lyricon)
    "local" -> stringResource(R.string.lyrics_source_local)
    "amll" -> stringResource(R.string.lyrics_source_amll)
    "ttmlhub" -> stringResource(R.string.lyrics_source_ttmlhub)
    "netease" -> stringResource(R.string.lyrics_source_netease)
    "qq" -> stringResource(R.string.lyrics_source_qq)
    "kugou" -> stringResource(R.string.lyrics_source_kugou)
    "kuwo" -> stringResource(R.string.lyrics_source_kuwo)
    "lrclib" -> stringResource(R.string.lyrics_source_lrclib)
    else -> null
}

/**
 * Remembers that the lyric-provider notice has been dismissed.
 *
 * Marked when the notice closes rather than when it opens, so a phone that was locked or a page
 * that was left before the button unlocked has not "been told" - the fifteen seconds it holds
 * for are the point, and cutting them short is not reading it.
 *
 * Belongs to the app rather than the module: it is about what this phone's owner has been told,
 * not about how the lock screen behaves, and it has to survive the module being restarted.
 */
private object LyricsNotice {
    private const val PREFS_NAME = "lyrics_notice"
    private const val KEY_SEEN = "provider_seen"

    fun seen(context: android.content.Context): Boolean =
        context.getSharedPreferences(PREFS_NAME, android.content.Context.MODE_PRIVATE)
            .getBoolean(KEY_SEEN, false)

    fun markSeen(context: android.content.Context) {
        context.getSharedPreferences(PREFS_NAME, android.content.Context.MODE_PRIVATE)
            .edit { putBoolean(KEY_SEEN, true) }
    }
}

/** Where FlipAllApps stands: wanted, the system scope granted, and its hook running this boot. */
private data class FlipApps(val on: Boolean = false, val scoped: Boolean = false, val hooked: Boolean = false)

/** Binder and settings reads: off the main thread. */
private fun flipApps(context: android.content.Context): FlipApps {
    val cr = context.contentResolver
    val g = { k: String, d: Int -> runCatching { android.provider.Settings.Global.getInt(cr, k, d) }.getOrDefault(d) }
    val hooked = g(com.os4.musiccover.FlipAllApps.HOOKED_KEY, -1) == g(android.provider.Settings.Global.BOOT_COUNT, 0)
    return FlipApps(g(com.os4.musiccover.FlipAllApps.KEY, 0) == 1, hooked || com.os4.musiccover.LsposedService.systemScoped() == true, hooked)
}

/** Every app on the outer screen launcher: MIX Flip and Flip 2 only, through system_server. */
@Composable
private fun FlipAllAppsCard(alive: Boolean, refreshKey: Int) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val flip = android.os.Build.DEVICE == "ruyi" || android.os.Build.DEVICE == "bixi"
    var state by remember { mutableStateOf(FlipApps()) }
    val service by com.os4.musiccover.LsposedService.service.collectAsState()
    LaunchedEffect(refreshKey, service) { state = withContext(Dispatchers.IO) { flipApps(context) } }
    GlassPanel(Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
        SwitchPreference(
            title = stringResource(R.string.flip_all_apps),
            summary = stringResource(if (flip) R.string.flip_all_apps_summary else R.string.flip_all_apps_unsupported),
            checked = state.on && flip,
            enabled = alive && flip,
            onCheckedChange = {
                state = state.copy(on = it)
                ModuleBridge.setFlip(context, "allapps", it)
            },
        )
        // The start is held in system_server: the system scope, then a restart.
        if (flip && state.on && !state.hooked) Column(Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
            MiuixText(
                text = stringResource(if (state.scoped) R.string.flip_rear_reboot_summary else R.string.flip_all_apps_scope_summary),
                fontSize = 13.sp,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                modifier = Modifier.padding(bottom = 12.dp),
            )
            TextButton(
                text = stringResource(if (state.scoped) R.string.flip_rear_reboot else R.string.flip_rear_scope),
                enabled = alive,
                modifier = Modifier.fillMaxWidth(),
                onClick = {
                    scope.launch(Dispatchers.IO) {
                        if (state.scoped) runCatching { ProcessBuilder("su", "-c", "svc power reboot").start().waitFor() }
                        else com.os4.musiccover.LsposedService.requestSystemScope { state = flipApps(context) }
                    }
                },
            )
        }
    }
}
