// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 Lewewe (HyperMusicCover-Enhanced, https://github.com/Lewewe/HyperMusicCover-Enhanced)
package com.os4.musiccover

import android.app.Application
import android.util.Log
import com.os4.musiccover.updater.UpdateJob

class HyperMusicCoverApp : Application() {
    override fun onCreate() {
        super.onCreate()
        com.os4.musiccover.updater.PackageMigration.consumeMarker(this)
        // Sub-pages beside the main page on a sideways tablet; a device without the window extensions just ignores it.
        runCatching {
            androidx.window.embedding.RuleController.getInstance(this)
                .setRules(androidx.window.embedding.RuleController.parseRules(this, R.xml.tablet_split))
        }.onFailure { Log.w("HyperMusicCover.Split", "no split rules", it) }
        runCatching { UpdateJob.schedulePeriodic(this) }.onFailure { Log.w("HyperMusicCover.Update", "no update check scheduled", it) }
        // A crash in this app's own UI asks GitHub straight away: the fix may already be out, and
        // its notification can install it without opening the UI that crashed.
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching { UpdateJob.checkAfterCrash(this) }
            previous?.uncaughtException(thread, error)
        }
    }
}
