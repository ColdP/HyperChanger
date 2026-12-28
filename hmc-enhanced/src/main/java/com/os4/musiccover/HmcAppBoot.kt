// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 Lewewe (HyperMusicCover-Enhanced) — merge bootstrap by HyperChanger.
package com.os4.musiccover

import android.app.Application
import android.util.Log

/**
 * Host (HyperChanger) bootstrap for the merged HyperMusicCover-Enhanced library.
 *
 * The standalone module's [HyperMusicCoverApp] is not registered in the host manifest:
 * the host owns the single Application ([btm.m.os4.systemuihook.HookApplication]). The only
 * Application-time work that still has to run is the tablet activity-embedding split
 * rules. The self-updater scheduling and the crash-triggered update hook are intentionally
 * not started inside the host (HyperChanger has its own update path).
 */
object HmcAppBoot {
    @JvmStatic
    fun install(app: Application) {
        runCatching {
            androidx.window.embedding.RuleController.getInstance(app)
                .setRules(
                    androidx.window.embedding.RuleController.parseRules(
                        app,
                        R.xml.tablet_split,
                    ),
                )
        }.onFailure { Log.w("HyperMusicCover.Split", "no split rules", it) }
    }
}
