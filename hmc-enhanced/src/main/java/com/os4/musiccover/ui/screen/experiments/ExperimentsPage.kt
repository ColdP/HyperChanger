// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 Lewewe (HyperMusicCover-Enhanced, https://github.com/Lewewe/HyperMusicCover-Enhanced)
package com.os4.musiccover.ui.screen.experiments

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.os4.musiccover.R
import com.os4.musiccover.ui.util.PageScaffold
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.SmallTitle

/**
 * The A/B tab is internal: hidden until the app icon on About is tapped [TAPS] times in a row.
 * Kept in the app's own settings, and published so the tab bar picks it up without a restart.
 */
object ExperimentsUnlock {
    const val TAPS = 7
    /** The countdown toast starts at this tap. */
    const val SHOW_FROM = 3
    /** Longest pause between two taps that still counts as the same run. */
    const val TAP_WINDOW_MS = 2000L
    private const val PREFS_NAME = "app_settings"
    private const val KEY = "ab_tab_unlocked"
    private val unlocked = kotlinx.coroutines.flow.MutableStateFlow<Boolean?>(null)

    fun state(context: android.content.Context): kotlinx.coroutines.flow.StateFlow<Boolean?> {
        if (unlocked.value == null) unlocked.value = context.getSharedPreferences(
            PREFS_NAME, android.content.Context.MODE_PRIVATE).getBoolean(KEY, false)
        return unlocked
    }

    fun unlock(context: android.content.Context) {
        context.getSharedPreferences(PREFS_NAME, android.content.Context.MODE_PRIVATE)
            .edit().putBoolean(KEY, true).apply()
        unlocked.value = true
    }
}

/** What is being tried next. Its features graduate to their own pages once they settle. */
@Composable
internal fun ExperimentsPageView(isBlurEnabled: Boolean, isCurrent: Boolean,
    resumeKey: Int, extraBottomPadding: Dp) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var module by remember { mutableStateOf(com.os4.musiccover.ModuleBridge.State()) }
    LaunchedEffect(resumeKey) { module = com.os4.musiccover.ModuleBridge.queryAlive(context) }
    // The glass sliders live on their own page, behind a card that the bottom line unlocks.
    com.os4.musiccover.ui.component.GlassDebug.load(context)
    var taps by remember { mutableIntStateOf(0) }
    var lastTap by remember { mutableLongStateOf(0L) }
    var glassPage by rememberSaveable { mutableStateOf(false) }
    androidx.activity.compose.BackHandler(enabled = isCurrent && glassPage) { glassPage = false }
    var glassTab by rememberSaveable { mutableIntStateOf(0) }
    if (glassPage) {
        PageScaffold(title = stringResource(R.string.glass_settings), isBlurEnabled = isBlurEnabled,
            extraBottomPadding = extraBottomPadding, onBack = { glassPage = false },
            pinned = {
                com.os4.musiccover.ui.util.PageTabRow(listOf(stringResource(R.string.glass_section_system),
                    stringResource(R.string.glass_section_app)), glassTab) { glassTab = it }
            }) {
            item { com.os4.musiccover.ui.component.GlassDebug.Sliders(context, glassTab == 0) }
        }
        return
    }
    PageScaffold(title = stringResource(R.string.tab_experiments),
        isBlurEnabled = isBlurEnabled, extraBottomPadding = extraBottomPadding) {
        if (com.os4.musiccover.ui.component.GlassDebug.unlocked) item {
            com.os4.musiccover.ui.component.GlassPanel(Modifier.padding(horizontal = 12.dp).padding(top = 12.dp)) {
                top.yukonga.miuix.kmp.preference.ArrowPreference(
                    title = stringResource(R.string.glass_settings),
                    summary = stringResource(R.string.glass_settings_summary), onClick = { glassPage = true })
            }
        }
        item {
            LockWidgetsSection(module) { module = it }
        }
        if (!com.os4.musiccover.ui.component.GlassDebug.unlocked) item {
            top.yukonga.miuix.kmp.basic.Text(
                text = stringResource(R.string.glass_unlock_line),
                modifier = Modifier.fillMaxWidth()
                    .clickable(interactionSource = null, indication = null) {
                        val now = android.os.SystemClock.elapsedRealtime()
                        taps = if (now - lastTap > ExperimentsUnlock.TAP_WINDOW_MS) 1 else taps + 1
                        lastTap = now
                        if (taps >= ExperimentsUnlock.TAPS) {
                            com.os4.musiccover.ui.component.GlassDebug.unlock(context)
                            android.widget.Toast.makeText(context, R.string.glass_unlocked,
                                android.widget.Toast.LENGTH_LONG).show()
                        }
                    }
                    .padding(horizontal = 24.dp, vertical = 20.dp),
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                style = top.yukonga.miuix.kmp.theme.MiuixTheme.textStyles.footnote1,
                color = top.yukonga.miuix.kmp.theme.MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
        }
    }
}
