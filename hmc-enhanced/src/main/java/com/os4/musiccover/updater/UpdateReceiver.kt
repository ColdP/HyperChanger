// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 Lewewe (HyperMusicCover-Enhanced, https://github.com/Lewewe/HyperMusicCover-Enhanced)
package com.os4.musiccover.updater

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Handles the update notification's Update button. Package replacement no longer
 * restarts SystemUI; the new APK is picked up the next time the scoped process starts.
 */
class UpdateReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == UpdateJob.ACTION_INSTALL) {
            UpdateJob.install(context, intent.getStringExtra(UpdateJob.EXTRA_URL) ?: return,
                intent.getStringExtra(UpdateJob.EXTRA_VERSION) ?: return)
        }
    }
}
