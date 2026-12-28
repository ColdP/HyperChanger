// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 Lewewe (HyperMusicCover-Enhanced, https://github.com/Lewewe/HyperMusicCover-Enhanced)
package com.os4.musiccover.updater

internal object PackageMigrationPolicy {
    const val LEGACY = "com.yzc26623.HyperMusicCoverEnhanced"
    const val CURRENT = "top.yzc26623.HMCEnhanced"
    const val MARKER = "migrated_from_legacy"
    const val SETUP_PENDING = "migration_setup_pending"

    fun assetName(tag: String, legacy: Boolean): String =
        (if (legacy) "HyperMusicCover-Enhanced-" else "HMCEnhanced-") + tag + ".apk"

    fun releaseApk(release: GithubRelease, legacy: Boolean): GithubAsset? {
        val prefix = if (legacy) "HyperMusicCover-Enhanced-v" else "HMCEnhanced-v"
        return release.assets.firstOrNull { it.name == assetName(release.tagName, legacy) }
            ?: release.assets.firstOrNull { it.name.startsWith(prefix) && it.name.endsWith(".apk") }
    }

    fun needsSetup(done: Boolean, updated: Boolean, migrated: Boolean) = migrated || !done && !updated

    fun quote(value: String) = "'" + value.replace("'", "'\"'\"'") + "'"
}
