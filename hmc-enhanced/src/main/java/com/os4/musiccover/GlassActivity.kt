// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 Lewewe (HyperMusicCover-Enhanced, https://github.com/Lewewe/HyperMusicCover-Enhanced)
package com.os4.musiccover

import android.content.Context
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.os4.musiccover.ui.screen.features.GlassPageView
import com.os4.musiccover.ui.theme.AppTheme
import com.os4.musiccover.ui.util.AppBackground
import top.yukonga.miuix.kmp.theme.ColorSchemeMode

/** The Liquid glass page, hosted the way the other Features pages are. */
class GlassActivity : ComponentActivity() {
    override fun attachBaseContext(newBase: Context) {
        val language = LocaleHelper.getSavedLanguage(newBase)
        super.attachBaseContext(LocaleHelper.wrapContext(newBase, language))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        AppBackground.load(this)
        setContent {
            var settings by remember { mutableStateOf(AppSettings.load(this)) }
            val themeMode = try {
                ColorSchemeMode.valueOf(settings.themeMode)
            } catch (_: Exception) {
                ColorSchemeMode.System
            }
            AppTheme(themeMode = themeMode) {
                GlassPageView(
                    settings = settings,
                    onSettingsChange = { settings = it; AppSettings.save(this, it) },
                    onBack = { finish() },
                )
            }
        }
    }
}
