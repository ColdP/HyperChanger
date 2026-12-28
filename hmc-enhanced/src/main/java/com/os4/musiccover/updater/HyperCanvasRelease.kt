// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 Lewewe (HyperMusicCover-Enhanced, https://github.com/Lewewe/HyperMusicCover-Enhanced)
package com.os4.musiccover.updater

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray

/** SHA-256 of puhboo's HyperStanza signing certificate: the only one installed or loaded. */
internal const val HYPERSTANZA_SIGNER = "d8e662a9e40fea664412c0bc91aeb8e4eef737a4c6a4aaf74faa9763fa55c133"

/** An optional extension's GitHub releases. Prereleases count: these extensions are experimental. */
internal open class ExtensionRelease(val PACKAGE: String, private val name: String,
                                    private val owner: String = "Lewewe",
                                    val pinnedSigner: String? = null) {
    /** [notes]: every published version's notes, newest first, for the changelog. */
    data class Release(val version: String, val asset: GithubAsset, val notes: List<Pair<String, String>> = emptyList()) {
        /** What changed since [installed], in the same stacked shape as the module's own changelog. */
        fun notesSince(installed: String?): String =
            UpdateApi.stackNotes(notes.filter { ExtensionVersion.isNewer(it.first, installed) })

        fun latestNotes(): String = UpdateApi.stackNotes(notes.take(1))
    }

    /** Newest first. Not /releases/latest: that skips prereleases, and every release so far is one. */
    val releasesPage = "https://github.com/$owner/$name/releases"

    fun installedVersion(context: android.content.Context): String? = try {
        context.packageManager.getPackageInfo(PACKAGE, 0).versionName
    } catch (_: android.content.pm.PackageManager.NameNotFoundException) { null }

    fun downloadedVersion(context: android.content.Context): String? {
        val preferences = context.getSharedPreferences("extension_downloads", 0)
        val version = preferences.getString(PACKAGE, null) ?: return null
        val file = preferences.getString("${PACKAGE}.file", null) ?: "$name-$version.apk"
        val cached = java.io.File(java.io.File(context.cacheDir, "updates"), file)
        if (cached.isFile && cached.length() > 0L) return version
        // Download history must not outlive the cached APK it describes.
        if (!UpdateInstaller.inFlight) {
            preferences.edit().remove(PACKAGE).remove("${PACKAGE}.file").apply()
        }
        return null
    }

    suspend fun latest(context: android.content.Context): Release = withContext(Dispatchers.IO) {
        GithubRateLimit.request(context, "https://api.github.com/repos/$owner/$name/releases?per_page=20") { connection ->
            check(connection.responseCode == 200) { "GitHub HTTP ${connection.responseCode}" }
            val releases = JSONArray(connection.inputStream.bufferedReader().use { it.readText() })
            val notes = (0 until releases.length()).map { releases.getJSONObject(it) }
                .filterNot { it.optBoolean("draft") }
                // A release with no notes has "body": null, which optString would turn into "null".
                .map { it.getString("tag_name").removePrefix("v") to (if (it.isNull("body")) "" else it.optString("body")) }
            for (i in 0 until releases.length()) {
                val release = releases.getJSONObject(i)
                if (release.optBoolean("draft")) continue
                val assets = release.optJSONArray("assets") ?: continue
                for (j in 0 until assets.length()) {
                    val asset = assets.getJSONObject(j)
                    val assetName = asset.optString("name")
                    val url = asset.optString("browser_download_url")
                    if (assetName.matches(Regex("$name-[A-Za-z0-9._-]+\\.apk"))
                        && url.startsWith("https://github.com/$owner/$name/releases/download/")) {
                        return@request Release(release.getString("tag_name").removePrefix("v"), GithubAsset(assetName, url), notes)
                    }
                }
            }
            error("No $name APK is available")
        }
    }
}

internal object HyperCanvasRelease : ExtensionRelease("com.yzc26623.HyperCanvas", "HyperCanvas")

internal object HyperImmersiveRelease : ExtensionRelease("com.yzc26623.HyperImmersive", "HyperImmersive")

internal object HyperRearRelease : ExtensionRelease("com.yzc26623.HyperRear", "HyperRear")

internal object HyperMaskRelease : ExtensionRelease("com.yzc26623.HyperMask", "HyperMask")

// Change the owner/name here if the HyperStanza repository lives under another GitHub account.
internal object HyperStanzaRelease : ExtensionRelease("com.puhboo.hyperstanza", "HyperStanza", "puhboo",
    pinnedSigner = HYPERSTANZA_SIGNER)
