// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 btm_m
package com.os4.musiccover

import com.os4.musiccover.ui.component.GlassPanel
import android.content.Context
import com.os4.musiccover.ui.util.LocalPopupBackdrop
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.os4.musiccover.ui.screen.features.BetaSwitch
import com.os4.musiccover.ui.screen.features.ValueSlider
import com.os4.musiccover.ui.theme.AppTheme
import com.os4.musiccover.ui.util.PageScaffold
import com.os4.musiccover.ui.util.PageTabRow
import com.os4.musiccover.ui.util.TabContent
import org.json.JSONObject
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.glass.GlassDropdownPreference
import top.yukonga.miuix.kmp.theme.ColorSchemeMode

class MiniPlayerActivity : ComponentActivity() {
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(LocaleHelper.wrapContext(newBase, LocaleHelper.getSavedLanguage(newBase)))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val settings = AppSettings.load(this)
        val theme = runCatching { ColorSchemeMode.valueOf(settings.themeMode) }
            .getOrDefault(ColorSchemeMode.System)
        setContent {
            AppTheme(themeMode = theme) { MiniPlayerPage(settings.isBlurEnabled, resumes, ::finish) }
        }
    }

    // See CoverActivity: asked again each time the screen comes back to the front.
    private var resumes by mutableIntStateOf(0)
    private var resumedOnce = false

    override fun onResume() {
        super.onResume()
        if (resumedOnce) resumes++ else resumedOnce = true
    }
}

@Composable
private fun MiniPlayerPage(blur: Boolean, refreshKey: Int, onBack: () -> Unit) {
    val context = LocalContext.current
    var configText by remember { mutableStateOf(MiniPlayerConfig.defaultJson()) }
    var alive by remember { mutableStateOf(false) }
    var compactAvailable by remember { mutableStateOf(false) }
    val config = remember(configText) { JSONObject(configText) }
    // A setting the module did not take means it went away: grey the page until it answers again.
    val lost by ModuleBridge.lost.collectAsState()
    LaunchedEffect(lost) { if (lost > 0) alive = false }
    LaunchedEffect(refreshKey, lost) {
        val reply = ModuleBridge.queryAlive(context)
        alive = reply.alive
        compactAvailable = reply.notificationCompactingAvailable
        if (reply.alive) configText = reply.miniConfig
    }
    fun push(key: String, value: Any) {
        val updated = JSONObject(configText)
        if (key == MiniPlayerConfig.ALLOW_BOTTOM_STACK) {
            MiniPlayerConfig.setBottomStack(updated, value == true)
        } else updated.put(key, value)
        configText = MiniPlayerConfig.normalizedJson(updated.toString())
        ModuleBridge.setMiniConfig(context, configText)
    }

    val startTab = com.os4.musiccover.ui.screen.features.initialTab()
    var tab by rememberSaveable { mutableIntStateOf(startTab) }
    PageScaffold(title = stringResource(R.string.mini_page_title), isBlurEnabled = blur,
        onBack = onBack) {
        item {
            // What the row does, drawn with the module's own island geometry, before the switches.
            GlassPanel(Modifier.padding(horizontal = 12.dp).padding(top = 12.dp)) {
                IslandDemo(MiniPlayerConfig.colorOs(config), config.optBoolean(MiniPlayerConfig.ALLOW_BOTTOM_STACK))
            }
        }
        item {
            // Under the preview, not pinned: the preview answers both tabs.
            PageTabRow(listOf(stringResource(R.string.mini_general_section),
                stringResource(R.string.mini_notifications_section)), tab) { tab = it }
        }
        item {
            TabContent(tab) { t ->
                if (t == 0) {
                    GlassPanel(Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
                        // The one line the switch still carries, and only while the module is away:
                        // a switch that cannot be moved and does not say why reads as the switch
                        // being broken. Nothing here describes the feature itself any more.
                        SwitchPreference(title = stringResource(R.string.mini_enabled),
                            summary = if (alive) null
                                      else stringResource(R.string.mini_enabled_waiting),
                            checked = config.optBoolean(MiniPlayerConfig.ENABLED), enabled = alive,
                            onCheckedChange = { push(MiniPlayerConfig.ENABLED, it) })
                        // ColorOS first: it is the default, and the order is the stored value.
                        GlassDropdownPreference(backdrop = LocalPopupBackdrop.current, title = stringResource(R.string.mini_style),
                            summary = stringResource(R.string.mini_style_summary),
                            items = listOf(stringResource(R.string.mini_style_coloros),
                                stringResource(R.string.mini_style_hyperos)),
                            selectedIndex = config.optInt(MiniPlayerConfig.PILL_STYLE,
                                MiniPlayerConfig.STYLE_COLOROS).coerceIn(0, 1),
                            enabled = alive && config.optBoolean(MiniPlayerConfig.ENABLED),
                            onSelectedIndexChange = { push(MiniPlayerConfig.PILL_STYLE, it) })
                    }
                    GlassPanel(Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
                        if (MiniPlayerConfig.colorOs(config)) {
                            BetaSwitch(title = stringResource(R.string.mini_coloros_full_size),
                                summary = stringResource(R.string.mini_coloros_full_size_summary),
                                checked = config.optBoolean(MiniPlayerConfig.COLOROS_FULL_SIZE),
                                enabled = alive && config.optBoolean(MiniPlayerConfig.ENABLED),
                                onCheckedChange = { push(MiniPlayerConfig.COLOROS_FULL_SIZE, it) })
                            SwitchPreference(title = stringResource(R.string.mini_coloros_foot_blur),
                                summary = stringResource(R.string.mini_coloros_foot_blur_summary),
                                checked = config.optBoolean(MiniPlayerConfig.COLOROS_FOOT_BLUR, true),
                                enabled = alive && config.optBoolean(MiniPlayerConfig.ENABLED),
                                onCheckedChange = { push(MiniPlayerConfig.COLOROS_FOOT_BLUR, it) })
                        }
                        SwitchPreference(title = stringResource(R.string.mini_custom_row_size),
                            checked = config.optBoolean(MiniPlayerConfig.CUSTOM_ROW_SIZE),
                            enabled = alive && config.optBoolean(MiniPlayerConfig.ENABLED) &&
                                !MiniPlayerConfig.fullSizeButtons(config),
                            onCheckedChange = { push(MiniPlayerConfig.CUSTOM_ROW_SIZE, it) })
                        if (MiniPlayerConfig.customRowSize(config)) {
                            for ((key, title) in listOf(MiniPlayerConfig.PILL_SIZE to R.string.mini_pill_size,
                                MiniPlayerConfig.SHORTCUT_SIZE to R.string.mini_shortcut_size)) {
                                ValueSlider(title = stringResource(title),
                                    value = config.optDouble(key, 100.0).toFloat(),
                                    valueRange = 80f..100f, detent = 100f,
                                    enabled = alive && config.optBoolean(MiniPlayerConfig.ENABLED),
                                    unit = "%",
                                    onValueChange = { push(key, it) })
                            }
                        }
                        SwitchPreference(title = stringResource(R.string.mini_widen),
                            summary = stringResource(R.string.mini_widen_summary),
                            checked = config.optBoolean(MiniPlayerConfig.ADAPTIVE_WIDTH),
                            // A tablet's capsule is always as wide as its media card.
                            enabled = alive && config.optBoolean(MiniPlayerConfig.ENABLED) && !com.os4.musiccover.ui.screen.home.SystemVersion
                                .prop("ro.build.characteristics").contains("tablet"),
                            onCheckedChange = { push(MiniPlayerConfig.ADAPTIVE_WIDTH, it) })
                    }
                    GlassPanel(Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
                        SwitchPreference(title = stringResource(R.string.mini_list_without_player),
                            summary = stringResource(R.string.mini_list_without_player_summary),
                            checked = config.optBoolean(MiniPlayerConfig.LIST_WITHOUT_PLAYER),
                            enabled = alive && config.optBoolean(MiniPlayerConfig.ENABLED),
                            onCheckedChange = { push(MiniPlayerConfig.LIST_WITHOUT_PLAYER, it) })
                        SwitchPreference(title = stringResource(R.string.mini_note_text_scroll),
                            summary = stringResource(R.string.mini_note_text_scroll_summary),
                            checked = config.optBoolean(MiniPlayerConfig.NOTE_TEXT_SCROLL, true),
                            enabled = alive && config.optBoolean(MiniPlayerConfig.ENABLED),
                            onCheckedChange = { push(MiniPlayerConfig.NOTE_TEXT_SCROLL, it) })
                        SwitchPreference(title = stringResource(R.string.mini_status_at_date),
                            summary = stringResource(R.string.mini_status_at_date_summary),
                            checked = config.optBoolean(MiniPlayerConfig.STATUS_AT_DATE),
                            enabled = alive && config.optBoolean(MiniPlayerConfig.ENABLED),
                            onCheckedChange = { push(MiniPlayerConfig.STATUS_AT_DATE, it) })
                    }
                    GlassPanel(Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
                        SwitchPreference(title = stringResource(R.string.islands_background_blur),
                            summary = stringResource(R.string.islands_background_blur_summary),
                            checked = config.optBoolean(MiniPlayerConfig.BACKGROUND_BLUR),
                            enabled = alive && config.optBoolean(MiniPlayerConfig.ENABLED),
                            onCheckedChange = { push(MiniPlayerConfig.BACKGROUND_BLUR, it) })
                        if (config.optBoolean(MiniPlayerConfig.BACKGROUND_BLUR)) {
                            ValueSlider(title = stringResource(R.string.islands_background_blur_radius),
                                value = config.optDouble(MiniPlayerConfig.BACKGROUND_BLUR_RADIUS, 30.0).toFloat(),
                                valueRange = 0f..80f,
                                detent = 30f,
                                enabled = alive && config.optBoolean(MiniPlayerConfig.ENABLED),
                                unit = " dp",
                                onValueChange = { push(MiniPlayerConfig.BACKGROUND_BLUR_RADIUS, it) })
                            ValueSlider(title = stringResource(R.string.islands_background_blur_brightness),
                                value = config.optDouble(MiniPlayerConfig.BACKGROUND_BLUR_BRIGHTNESS, 80.0).toFloat(),
                                valueRange = 0f..100f,
                                detent = 80f,
                                enabled = alive && config.optBoolean(MiniPlayerConfig.ENABLED),
                                unit = "%",
                                onValueChange = { push(MiniPlayerConfig.BACKGROUND_BLUR_BRIGHTNESS, it) })
                        }
                    }
                } else {
                    val allowStack = config.optBoolean(MiniPlayerConfig.ALLOW_BOTTOM_STACK)
                    val enabled = alive && config.optBoolean(MiniPlayerConfig.ENABLED)
                    GlassPanel(Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
                        SwitchPreference(title = stringResource(R.string.mini_allow_bottom_stack),
                            checked = allowStack, enabled = enabled,
                            onCheckedChange = { push(MiniPlayerConfig.ALLOW_BOTTOM_STACK, it) })
                        NotificationStylePicker(config.optInt(MiniPlayerConfig.NOTIFICATION_STYLE), allowStack, enabled) {
                            push(MiniPlayerConfig.NOTIFICATION_STYLE, it)
                        }
                    }
                    GlassPanel(Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
                        SwitchPreference(title = stringResource(R.string.mini_pill_only_notifications),
                            summary = stringResource(R.string.mini_pill_only_notifications_summary),
                            checked = config.optBoolean(MiniPlayerConfig.PILL_ONLY_NOTIFICATIONS),
                            enabled = enabled,
                            onCheckedChange = { push(MiniPlayerConfig.PILL_ONLY_NOTIFICATIONS, it) })
                        SwitchPreference(title = stringResource(R.string.mini_notification_compact),
                            summary = stringResource(when {
                                compactAvailable -> R.string.mini_notification_compact_summary
                                else -> R.string.mini_notification_compact_unavailable
                            }),
                            checked = compactAvailable && config.optBoolean(MiniPlayerConfig.COMPACT_NOTIFICATIONS),
                            enabled = alive && compactAvailable && config.optBoolean(MiniPlayerConfig.ENABLED),
                            onCheckedChange = { push(MiniPlayerConfig.COMPACT_NOTIFICATIONS, it) })
                        if (compactAvailable && config.optBoolean(MiniPlayerConfig.COMPACT_NOTIFICATIONS)) {
                            ValueSlider(title = stringResource(R.string.mini_notification_size),
                                value = config.optDouble(MiniPlayerConfig.NOTIFICATION_SIZE, 80.0).toFloat(),
                                valueRange = 70f..100f, detent = 80f,
                                enabled = alive && config.optBoolean(MiniPlayerConfig.ENABLED),
                                unit = "%",
                                onValueChange = { push(MiniPlayerConfig.NOTIFICATION_SIZE, it) })
                            ValueSlider(title = stringResource(R.string.mini_notification_drop),
                                value = config.optDouble(MiniPlayerConfig.NOTIFICATION_DROP, 16.0).toFloat(),
                                valueRange = 0f..32f, detent = 16f,
                                enabled = alive && config.optBoolean(MiniPlayerConfig.ENABLED),
                                unit = " dp",
                                onValueChange = { push(MiniPlayerConfig.NOTIFICATION_DROP, it) })
                        }
                    }
                }
            }
        }
    }
}
