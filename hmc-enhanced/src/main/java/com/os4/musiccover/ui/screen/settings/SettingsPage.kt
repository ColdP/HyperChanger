// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 zyl6932 (HyperMusicCover, https://github.com/zyl6932/HyperMusicCover)
// Modifications Copyright (C) 2026 Lewewe (HyperMusicCover-Enhanced, https://github.com/Lewewe/HyperMusicCover-Enhanced)
package com.os4.musiccover.ui.screen.settings

import android.app.Activity
import com.os4.musiccover.SentActivity
import kotlin.math.roundToInt
import com.os4.musiccover.ui.screen.features.ValueSlider
import com.os4.musiccover.ui.component.GlassPanel
import com.os4.musiccover.ui.util.TabContent
import com.os4.musiccover.ui.util.PageTabRow
import com.os4.musiccover.ui.util.appBackground
import com.os4.musiccover.ui.util.AppBackground
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.mutableIntStateOf
import androidx.activity.result.PickVisualMediaRequest
import com.os4.musiccover.ui.util.LocalPopupBackdrop
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.os4.musiccover.LauncherIcon
import com.os4.musiccover.LocaleHelper
import com.os4.musiccover.LogExport
import com.os4.musiccover.LogLevel
import com.os4.musiccover.LsposedService
import com.os4.musiccover.ModuleBridge
import com.os4.musiccover.R
import com.os4.musiccover.ui.screen.extensions.hasRoot
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import kotlinx.coroutines.delay
import com.os4.musiccover.ui.component.GlassTextButton
import com.os4.musiccover.SettingsBackup
import com.os4.musiccover.ThemeActivity
import com.os4.musiccover.updater.UpdateChannel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.os4.musiccover.ui.util.PageScaffold
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.glass.GlassDropdownPreference
import top.yukonga.miuix.kmp.theme.LocalDismissState
import top.yukonga.miuix.kmp.glass.GlassDialog

@Composable
fun SettingsPageView(
    isBlurEnabled: Boolean,
    extraBottomPadding: Dp = 0.dp,
) {
    val context = LocalContext.current
    val activity = context as? Activity

    val scope = rememberCoroutineScope()
    var selectedTab by rememberSaveable { mutableIntStateOf(0) }

    val backgroundPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri: Uri? ->
        uri?.let {
            scope.launch {
                if (!AppBackground.set(context, it)) Toast.makeText(context, R.string.import_failed, Toast.LENGTH_SHORT).show()
            }
        }
    }

    val exportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json")
    ) { uri: Uri? ->
        uri?.let {
            // Suspends: the module's own parameters come back over a broadcast, so an export
            // cannot be assembled synchronously in the picker's callback.
            scope.launch {
                try {
                    val json = SettingsBackup.export(context)
                    context.contentResolver.openOutputStream(it)?.use { out ->
                        out.write(json.toByteArray())
                    }
                    Toast.makeText(context, R.string.export_success, Toast.LENGTH_SHORT).show()
                } catch (_: Exception) {
                    Toast.makeText(context, R.string.export_failed, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    val logLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("text/plain")
    ) { uri: Uri? ->
        uri?.let {
            scope.launch {
                val ok = LogExport.write(context, it)
                Toast.makeText(context, if (ok) R.string.export_success else R.string.export_failed,
                    Toast.LENGTH_SHORT).show()
            }
        }
    }

    val importLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        uri?.let {
            scope.launch {
                try {
                    val json = withContext(Dispatchers.IO) {
                        context.contentResolver.openInputStream(it)?.bufferedReader()?.use { reader ->
                            reader.readText()
                        } ?: throw IllegalStateException("could not open import stream")
                    }
                    SettingsBackup.import(context, json)
                    Toast.makeText(context, R.string.import_success, Toast.LENGTH_SHORT).show()
                    activity?.recreate()
                } catch (_: Exception) {
                    Toast.makeText(context, R.string.import_failed, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    PageScaffold(
        title = stringResource(R.string.tab_settings),
        isBlurEnabled = isBlurEnabled,
        extraBottomPadding = extraBottomPadding,
        pinned = {
            PageTabRow(listOf(stringResource(R.string.settings_tab_general), stringResource(R.string.settings_tab_appearance),
                stringResource(R.string.settings_tab_support)), selectedTab) { selectedTab = it }
        },
    ) {
        item {
            // The popup of an upload under way, whichever tab is showing.
            SendingDialog()
            TabContent(selectedTab) { tab ->
                if (tab == 0) {
                    GlassPanel(Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
                        val channelNames = listOf(
                            stringResource(R.string.update_channel_stable),
                            stringResource(R.string.update_channel_nightly),
                        )
                        var nightly by remember { mutableStateOf(UpdateChannel.nightly(context)) }
                        GlassDropdownPreference(backdrop = LocalPopupBackdrop.current,
                            title = stringResource(R.string.update_channel),
                            summary = stringResource(
                                if (nightly) R.string.update_channel_nightly_summary
                                else R.string.update_channel_stable_summary
                            ),
                            items = channelNames,
                            selectedIndex = if (nightly) 1 else 0,
                            onSelectedIndexChange = {
                                nightly = it == 1
                                UpdateChannel.setNightly(context, nightly)
                            },
                        )
                    }
                    GlassPanel(Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
                        Column {
                            ArrowPreference(
                                title = stringResource(R.string.export_settings),
                                summary = stringResource(R.string.export_settings_summary),
                                onClick = { exportLauncher.launch("HyperMusicCover_settings.json") }
                            )
                            ArrowPreference(
                                title = stringResource(R.string.import_settings),
                                summary = stringResource(R.string.import_settings_summary),
                                onClick = { importLauncher.launch("application/json") }
                            )
                            var confirmReset by remember { mutableStateOf(false) }
                            ArrowPreference(
                                title = stringResource(R.string.reset_settings),
                                summary = stringResource(R.string.reset_settings_summary),
                                onClick = { confirmReset = true }
                            )
                            if (confirmReset) GlassDialog(backdrop = LocalPopupBackdrop.current,
                                show = true,
                                title = stringResource(R.string.reset_settings),
                                summary = stringResource(R.string.reset_settings_confirm),
                                onDismissRequest = { confirmReset = false },
                            ) {
                                Row {
                                    GlassTextButton(
                                        modifier = Modifier.weight(1f),
                                        text = stringResource(R.string.update_cancel),
                                        onClick = { confirmReset = false },
                                    )
                                    Spacer(Modifier.width(20.dp))
                                    GlassTextButton(
                                        modifier = Modifier.weight(1f),
                                        text = stringResource(R.string.reset_settings_button),
                                        onClick = {
                                            confirmReset = false
                                            scope.launch { resetSettings(context) }
                                        },
                                        primary = true,
                                    )
                                }
                            }
                        }
                    }
                } else if (tab == 1) {
                    GlassPanel(Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
                        // Everything that repaints the app - theme mode, the floating bar, its glass,
                        // the blur - is on the screen this opens. What is left here is the one
                        // interface setting that is not about how the app looks but about whether it
                        // can be found at all.
                        //
                        // A screen of its own, not a page swapped in place: the platform then supplies
                        // the transition and the back handling, including the predictive-back
                        // animation, which a page in here would have to imitate.
                        ArrowPreference(
                            title = stringResource(R.string.settings_theme),
                            summary = stringResource(R.string.settings_theme_summary),
                            onClick = {
                                context.startActivity(Intent(context, ThemeActivity::class.java))
                            }
                        )

                        var iconHidden by remember { mutableStateOf(LauncherIcon.isHidden(context)) }
                        SwitchPreference(
                            title = stringResource(R.string.hide_launcher_icon),
                            summary = stringResource(R.string.hide_launcher_icon_summary),
                            checked = iconHidden,
                            onCheckedChange = {
                                LauncherIcon.setHidden(context, it)
                                iconHidden = it
                            }
                        )
                    }
                    GlassPanel(Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
                    val picture = appBackground()
                    GlassDropdownPreference(backdrop = LocalPopupBackdrop.current,
                        title = stringResource(R.string.card_style),
                        items = listOf(stringResource(R.string.card_style_normal), stringResource(R.string.card_style_soft),
                            stringResource(R.string.card_style_frosted), stringResource(R.string.card_style_liquid)),
                        selectedIndex = AppBackground.cards,
                        onSelectedIndexChange = { AppBackground.setCards(context, it) },
                    )
                    ArrowPreference(
                        title = stringResource(R.string.app_background),
                        summary = stringResource(R.string.app_background_summary),
                        onClick = { backgroundPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                    )
                    if (picture != null) {
                        ValueSlider(
                            title = stringResource(R.string.app_background_blur),
                            value = AppBackground.blur.toFloat(),
                            valueRange = 0f..100f,
                            enabled = true,
                            detent = 0f,
                            unit = "%",
                            onValueChange = { AppBackground.setBlur(context, it.roundToInt()) },
                        )
                        ValueSlider(
                            title = stringResource(R.string.app_background_dim),
                            value = AppBackground.dim.toFloat(),
                            valueRange = 0f..80f,
                            enabled = true,
                            detent = AppBackground.DIM.toFloat(),
                            unit = "%",
                            onValueChange = { AppBackground.setDim(context, it.roundToInt()) },
                        )
                        ArrowPreference(
                            title = stringResource(R.string.app_background_remove),
                            onClick = { AppBackground.clear(context) },
                        )
                    }
                }

                GlassPanel(Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
                        val languageNames = listOf(
                            stringResource(R.string.language_default),
                            stringResource(R.string.language_zh_cn),
                            stringResource(R.string.language_en),
                            stringResource(R.string.language_vi)
                        )
                        val languageValues = listOf(
                            LocaleHelper.Language.SYSTEM,
                            LocaleHelper.Language.ZH_CN,
                            LocaleHelper.Language.EN,
                            LocaleHelper.Language.VI
                        )
                        val savedLanguage = LocaleHelper.getSavedLanguage(context)
                        val langCurrentIndex =
                            languageValues.indexOf(savedLanguage).takeIf { it >= 0 } ?: 0
                        var langExpanded by remember { mutableStateOf(false) }

                        GlassDropdownPreference(backdrop = LocalPopupBackdrop.current,
                            title = stringResource(R.string.settings_language),
                            summary = languageNames[langCurrentIndex],
                            items = languageNames,
                            selectedIndex = langCurrentIndex,
                            onSelectedIndexChange = {
                                LocaleHelper.setLanguage(context, languageValues[it])
                                activity?.recreate()
                            },
                            onExpandedChange = { langExpanded = it }
                        )
                    }
                } else {
                    GlassPanel(Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
                        var showLogs by remember { mutableStateOf(false) }
                        var showSend by remember { mutableStateOf(false) }
                        ArrowPreference(
                            title = stringResource(R.string.export_logs),
                            summary = stringResource(R.string.export_logs_summary),
                            onClick = {
                                // No relay built in: saving is the only way out, as before.
                                if (LogExport.RELAY.isEmpty()) logLauncher.launch("HyperMusicCover_log.txt")
                                else showLogs = true
                            }
                        )
                        if (showLogs) {
                        var open by remember { mutableStateOf(true) } // false plays the exit animation; the caller drops it after
                        GlassDialog(backdrop = LocalPopupBackdrop.current,
                            show = open,
                            title = stringResource(R.string.export_logs),
                            onDismissRequest = { open = false },
                            onDismissFinished = { showLogs = false },
                        ) {
                            val dismiss = LocalDismissState.current
                            // The summary is the consent: it says what leaves the phone and where to.
                            ArrowPreference(
                                title = stringResource(R.string.logs_send),
                                summary = stringResource(R.string.logs_send_summary),
                                onClick = {
                                    dismiss?.invoke()
                                    showSend = true
                                },
                            )
                            ArrowPreference(
                                title = stringResource(R.string.logs_save),
                                onClick = {
                                    dismiss?.invoke()
                                    logLauncher.launch("HyperMusicCover_log.txt")
                                },
                            )
                        }
                        }
                        if (showSend) SendLogsDialog(onDismiss = { showSend = false })
                    }

                    GlassPanel(Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
                        var showRequest by remember { mutableStateOf(false) }
                        if (LogExport.RELAY.isNotEmpty()) ArrowPreference(
                            title = stringResource(R.string.request_feature),
                            summary = stringResource(R.string.request_feature_summary),
                            onClick = { showRequest = true },
                        )
                        if (showRequest) SendLogsDialog(onDismiss = { showRequest = false }, request = true)
                    }

                    if (LogExport.RELAY.isNotEmpty()) GlassPanel(Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
                        ArrowPreference(
                            title = stringResource(R.string.sent_title),
                            summary = stringResource(R.string.sent_summary),
                            onClick = { context.startActivity(Intent(context, SentActivity::class.java)) },
                        )
                    }

                    GlassPanel(Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
                        val levelNames = listOf(
                            stringResource(R.string.log_level_normal),
                            stringResource(R.string.log_level_verbose),
                        )
                        val levelValues = listOf(LogLevel.NORMAL, LogLevel.VERBOSE)
                        var level by remember { mutableStateOf(LsposedService.logLevel(context)) }
                        GlassDropdownPreference(backdrop = LocalPopupBackdrop.current,
                            title = stringResource(R.string.log_level),
                            summary = stringResource(R.string.log_level_summary),
                            items = levelNames,
                            selectedIndex = levelValues.indexOf(level).coerceAtLeast(0),
                            onSelectedIndexChange = {
                                level = levelValues[it]
                                LsposedService.setLogLevel(context, level)
                            },
                        )
                        ArrowPreference(
                            title = stringResource(R.string.setup_rerun),
                            summary = stringResource(R.string.setup_rerun_summary),
                            onClick = { context.startActivity(Intent(context, com.os4.musiccover.SetupActivity::class.java)) }
                        )
                    }
                }
            }
        }
    }
}

/** The restart needs root, so without it nothing is touched: a half reset would be worse than none. */
private suspend fun resetSettings(context: android.content.Context) {
    val error = when {
        !hasRoot() -> R.string.scope_no_root
        !ModuleBridge.query(context).alive -> R.string.reset_failed
        else -> null
    }
    if (error != null) {
        Toast.makeText(context, error, Toast.LENGTH_LONG).show()
        return
    }
    ModuleBridge.send(context, "reset")
    delay(1500)
    withContext(Dispatchers.IO) { ModuleBridge.restartScope(context) }
}
