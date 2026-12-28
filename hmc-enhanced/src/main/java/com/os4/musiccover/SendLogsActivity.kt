// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 Lewewe (HyperMusicCover-Enhanced, https://github.com/Lewewe/HyperMusicCover-Enhanced)
package com.os4.musiccover

import android.content.Context
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import com.os4.musiccover.ui.screen.settings.SendLogsDialog
import androidx.compose.ui.graphics.Color
import com.os4.musiccover.ui.theme.AppTheme
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.theme.ColorSchemeMode

/** The "Send logs" item on the home screen icon's menu: the Settings popup over a clear window. */
class SendLogsActivity : ComponentActivity() {
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(LocaleHelper.wrapContext(newBase, LocaleHelper.getSavedLanguage(newBase)))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val theme = try { ColorSchemeMode.valueOf(AppSettings.load(this).themeMode) } catch (_: Exception) {
            ColorSchemeMode.System
        }
        // The glass dialog is drawn by a Scaffold's popup host; this window has no page, so a clear one.
        setContent { AppTheme(themeMode = theme) {
            Scaffold(containerColor = Color.Transparent) { SendLogsDialog(onDismiss = { finish() }) }
        } }
    }
}
