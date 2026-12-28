// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 zyl6932 (HyperMusicCover, https://github.com/zyl6932/HyperMusicCover)
// Modifications Copyright (C) 2026 Lewewe (HyperMusicCover-Enhanced, https://github.com/Lewewe/HyperMusicCover-Enhanced)
package com.os4.musiccover.updater

import android.content.Context
import android.content.pm.PackageManager
import com.os4.musiccover.BuildConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest


/**
 * Finding out whether GitHub has a newer release than the one we are running.
 *
 * Only stable releases from the Enhanced fork are considered. The stable line's versionCode is
 * `(major*10000 + minor*100 + patch) * 1000`. Nightly tags and prereleases are excluded by
 * checking both the tag shape and the `prerelease` flag.
 *
 * Nothing in here throws. A check that could not be completed and a check that found nothing are
 * the same answer - no update to offer - which is how [com.os4.musiccover.ModuleBridge] already
 * treats a question the module did not answer.
 */

private const val REPO = "Lewewe/HyperMusicCover-Enhanced"
private val RELEASES_LIST = BuildConfig.UPDATE_API_URL

/**
 * `v1.2.3`, or a small update on top of it: `v1.2.3-1`, `v1.2.3-rev2`. Numeric parts, each within
 * the width the versionCode packs.
 */
private val STABLE_TAG = Regex("^v(\\d{1,3})\\.(\\d{1,2})\\.(\\d{1,2})(?:-[A-Za-z]*(\\d{1,3}))?$")

/**
 * A CI build: `v1.2.3-nightly.7` or `v1.2.3-1-nightly.7`, the stable release it follows and how
 * many commits after it. Published as a pre-release, offered only on the Nightly channel.
 */
private val NIGHTLY_TAG = Regex("^v(\\d{1,3})\\.(\\d{1,2})\\.(\\d{1,2})(?:-(\\d{1,3}))?-nightly\\.(\\d{1,3})$")

/** Which builds the updater offers: Stable releases, or Stable plus the CI's nightlies. */
object UpdateChannel {
    private const val PREFS = "update_channel"
    private const val KEY = "nightly"
    fun nightly(context: Context): Boolean = context.getSharedPreferences(PREFS, 0).getBoolean(KEY, false)
    fun setNightly(context: Context, on: Boolean) {
        context.getSharedPreferences(PREFS, 0).edit().putBoolean(KEY, on).apply()
        UpdateCheck.store(null, stale = true)
    }
}

/** A small update's number in a version name; nightly and dev suffixes are not one, and count as 0. */
private val REVISION = Regex("^\\d+\\.\\d+\\.\\d+-[A-Za-z]*(\\d{1,3})$")

/** The leading triple of a local version name, nightly `-nightly.<date>.<sha>` suffixes and all. */
private val LEADING_TRIPLE = Regex("^(\\d{1,3})\\.(\\d{1,2})\\.(\\d{1,2})")

/**
 * Is [remote] newer than [local]? Compared part by part, then by the small update's number; null
 * when either has no leading triple.
 */
internal fun isNewerVersion(remote: String, local: String): Boolean? {
    val l = LEADING_TRIPLE.find(local)?.groupValues?.drop(1)?.map(String::toInt) ?: return null
    val r = LEADING_TRIPLE.find(remote)?.groupValues?.drop(1)?.map(String::toInt) ?: return null
    for (i in 0..2) if (r[i] != l[i]) return r[i] > l[i]
    return revision(remote) > revision(local)
}

private fun revision(version: String): Int =
    REVISION.find(version)?.groupValues?.get(1)?.toInt() ?: 0

/** One release, as much of it as this app uses. GitHub's release object carries dozens more. */
internal data class GithubRelease(
    val tagName: String,
    val prerelease: Boolean,
    val body: String,
    val htmlUrl: String,
    val assets: List<GithubAsset>,
)

internal data class GithubAsset(
    val name: String,
    val url: String,
)

/**
 * The release list, read with the platform's org.json.
 *
 * [str] and not `optString`: a release with no notes has `"body": null`, and `optString` turns a
 * JSON null into the four-letter string "null", which would then be shown as the changelog.
 */
internal fun parseReleases(text: String): List<GithubRelease> {
    val releases = JSONArray(text)
    return (0 until releases.length()).map { i ->
        val release = releases.getJSONObject(i)
        val assets = release.optJSONArray("assets") ?: JSONArray()
        GithubRelease(
            tagName = release.str("tag_name"),
            prerelease = release.optBoolean("prerelease"),
            body = release.str("body"),
            htmlUrl = release.str("html_url"),
            assets = (0 until assets.length()).map { j ->
                val asset = assets.getJSONObject(j)
                GithubAsset(asset.str("name"), asset.str("browser_download_url"))
            },
        )
    }
}

private fun JSONObject.str(key: String): String = if (isNull(key)) "" else optString(key)

/**
 * One HTTP exchange that another thread can abort.
 *
 * [cancel] disconnects the connection, which makes a read blocked on the socket throw at once;
 * one cancelled before [open] got as far as creating the connection is disconnected as soon as it
 * exists.
 *
 * [HttpURLConnection] has no call timeout, only a per-read one, so a server that drips a byte
 * every few seconds would hold a download open forever. [deadline] is the cap the reader checks
 * between reads instead.
 */
internal class HttpCall(private val url: String, private val connectTimeoutMs: Int) {

    @Volatile
    private var connection: HttpURLConnection? = null

    @Volatile
    private var cancelled = false

    val deadline: Long = System.nanoTime() + CALL_TIMEOUT_NS

    /** Connects lazily, as [HttpURLConnection] does; the caller disconnects it when done. */
    fun open(accept: String? = null): HttpURLConnection {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = connectTimeoutMs
        c.readTimeout = READ_TIMEOUT_MS
        if (accept != null) c.setRequestProperty("Accept", accept)
        connection = c
        if (cancelled) c.disconnect()
        return c
    }

    fun cancel() {
        cancelled = true
        connection?.disconnect()
    }

    private companion object {
        const val READ_TIMEOUT_MS = 30_000
        const val CALL_TIMEOUT_NS = 10L * 60 * 1_000_000_000
    }
}

/** A newer stable release, already checked against the running build. */
data class UpdateInfo(
    /** The tag without its `v`, which is what CI stamps as this build's versionName. */
    val versionName: String,
    val versionCode: Int,
    /**
     * The changelog accumulated across every stable release newer than the running build, each
     * headed by its version. Markdown, and rendered as such - see
     * `ui/component/markdown/MarkdownContent.kt`.
     */
    val notes: String,
    /** The release asset, before any mirror is applied. */
    val apkUrl: String,
    val releaseUrl: String,
)

object UpdateApi {

    /**
     * Is this build allowed to update itself at all?
     *
     * Release checks use the Enhanced repository and the running build's package identity.
     * Downloaded APKs are checked separately by [isOurs].
     *
     * It used to ask `!BuildConfig.DEBUG` as well, and that was the wrong question twice over.
     * It is the RUNNING build that was being judged, when what matters is whether the APK that
     * comes back is the project's own; and it left every development build unable to see an
     * update at all, which is exactly the build an update is being tested on. The signature
     * question moved to [isOurs], where the file it is about actually exists.
     */
    // Merged into HyperChanger as a library: updates ship through HyperChanger's own release
    // channel. Never check/download/install the standalone HMCE APK from this merged build, even
    // though BuildConfig.APPLICATION_ID now equals the host package.
    fun enabled(context: Context): Boolean = false

    /**
     * The certificate the project publishes releases under.
     *
     * Compared by SHA-256 of the certificate, not by its subject: a subject is free-form text
     * anybody can put in a self-signed certificate, and this is the one value that cannot be
     * forged without the private key. Taken from the fork's published `v0.1.0` APK, which is signed
     * with this and nothing else.
     */
    private const val RELEASE_CERT_SHA256 =
        "7ae8ee6fdc1fa0f3375284bab43ce2187dc5d13e7874a178add52ec2287bc6ca"

    /**
     * Is [file] an APK this project is willing to install?
     *
     * The published certificate and the running build's signer can differ if a future release
     * uses a dedicated signing key. The accepted identities are the
     * fork's published certificate and the running build's signer, never upstream's release key.
     *
     * Whether the system will then accept the swap across two different keys is the installer's
     * business and not this app's: a stock device refuses it, and a device with the signature
     * check patched out - CorePatch and its kin - goes through. Refusing here would take that
     * decision away from the people who have made it possible.
     *
     * An extension signed with its own key passes [pinnedSigner], and then only that certificate
     * is accepted.
     */
    fun isOurs(context: Context, file: File, expectedPackage: String = context.packageName,
               pinnedSigner: String? = null): Boolean {
        val signer = signerOf(context, file, expectedPackage) ?: return false
        if (pinnedSigner != null) return signer == pinnedSigner
        return signer == RELEASE_CERT_SHA256 || signer == ownSigner(context)
    }

    /** SHA-256 of the certificate [file] is signed with, lowercase hex, or null if unreadable. */
    private fun signerOf(context: Context, file: File, expectedPackage: String): String? = try {
        context.packageManager
            .getPackageArchiveInfo(
                file.absolutePath,
                PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong()),
            )
            ?.takeIf { it.packageName == expectedPackage }
            ?.signingInfo?.apkContentsSigners?.firstOrNull()
            ?.toByteArray()?.let(::sha256Hex)
    } catch (_: Exception) {
        null
    }

    /** The same, for the app that is running. */
    private fun ownSigner(context: Context): String? = try {
        context.packageManager
            .getPackageInfo(
                context.packageName,
                PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong()),
            )
            .signingInfo?.apkContentsSigners?.firstOrNull()
            ?.toByteArray()?.let(::sha256Hex)
    } catch (_: Exception) {
        null
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    /** The newest stable release, or null when there is nothing newer or nothing was answered. */
    suspend fun latest(context: Context): UpdateInfo? = withContext(Dispatchers.IO) {
        try {
            val nightly = UpdateChannel.nightly(context)
            val connection = HttpCall(RELEASES_LIST, 15_000).open("application/vnd.github+json")
            try {
                if (connection.responseCode !in 200..299) return@withContext null
                val text = connection.inputStream.bufferedReader().use { it.readText() }
                val nightlyBuild = if (nightly) runCatching { nightlyRelease(context) }.getOrNull() else null
                toUpdateInfo(listOfNotNull(nightlyBuild) + parseReleases(text), nightly)
            } finally {
                connection.disconnect()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    /**
     * A not-yet-executed call for the APK body.
     *
     * Returned instead of opened so the caller can hold the [HttpCall] and cancel it mid-download.
     *
     * A much shorter connect timeout than the release list's 15 seconds. The download
     * hands over a list of candidate hosts and takes the first that answers, and the one that does
     * not is a host that never answers at all - measured on the project's test device, the direct
     * GitHub URL spends the full 15 seconds of a healthy connect timeout before failing. Paying
     * that on every update to discover the same thing again is the whole of what made the download
     * feel slow. Six seconds is still far longer than any working connection needs.
     */
    internal fun newApkCall(url: String): HttpCall = HttpCall(url, 6_000)

    /**
     * The newest nightly's page on nightly.link, downloadable without signing in, or GitHub's own
     * page when it cannot be looked up. nightly.link's workflow page only counts push runs and
     * ours are run by hand, so it answers 404.
     */
    suspend fun nightlyPage(context: Context): String = runCatching {
        withContext(Dispatchers.IO) { nightlyRun(context) }?.getLong("id")
    }.getOrNull()?.let { "https://nightly.link/$REPO/actions/runs/$it" }
        ?: "https://github.com/$REPO/actions/workflows/nightly.yml"

    private fun json(c: HttpURLConnection) =
        if (c.responseCode in 200..299) JSONObject(c.inputStream.bufferedReader().use { it.readText() }) else null

    private suspend fun nightlyRun(context: Context): JSONObject? = GithubRateLimit.request(context,
        "${RELEASES_LIST.removeSuffix("/releases")}/actions/workflows/nightly.yml/runs?status=success&branch=main&per_page=1", ::json)
        ?.optJSONArray("workflow_runs")?.optJSONObject(0)

    /**
     * The newest successful Nightly run's artifact, dressed as a release so [toUpdateInfo] treats
     * it like one. Nightlies are Actions artifacts, not releases: GitHub only serves an artifact to
     * a signed-in user, so the APK comes through nightly.link, zipped (see UpdateInstaller).
     */
    private suspend fun nightlyRelease(context: Context): GithubRelease? {
        if (BuildConfig.LEGACY) return null
        val api = RELEASES_LIST.removeSuffix("/releases")
        val run = nightlyRun(context) ?: return null
        val id = run.getLong("id")
        val artifacts = GithubRateLimit.request(context, "$api/actions/runs/$id/artifacts", ::json)
            ?.optJSONArray("artifacts") ?: return null
        val name = (0 until artifacts.length()).map { artifacts.getJSONObject(it) }
            .firstOrNull { !it.optBoolean("expired") && it.str("name").startsWith("HMCEnhanced-v") }
            ?.str("name") ?: return null
        val tag = name.removePrefix("HMCEnhanced-")
        if (NIGHTLY_TAG.matchEntire(tag) == null) return null
        // The changes since the stable release it follows, the notes a release used to carry.
        val base = tag.substringBefore("-nightly.")
        val commits = runCatching {
            GithubRateLimit.request(context, "$api/compare/$base...${run.str("head_sha")}", ::json)
                ?.optJSONArray("commits")
        }.getOrNull()
        val notes = buildString {
            append("Nightly build of `main`, after ").append(base).append(". A test build: it may have bugs.")
            if (commits != null && commits.length() > 0) {
                append("\n\n### Changes since ").append(base).append("\n")
                for (i in commits.length() - 1 downTo 0) {
                    val c = commits.getJSONObject(i)
                    append("\n- ").append(c.getJSONObject("commit").str("message").substringBefore('\n'))
                        .append(" (").append(c.str("sha").take(7)).append(")")
                }
            }
        }
        return GithubRelease(tag, true, notes, run.str("html_url"),
            listOf(GithubAsset("$name.apk", "https://nightly.link/$REPO/actions/runs/$id/$name.zip")))
    }

    /**
     * The release worth offering, or null.
     *
     * The changelog is every stable release newer than the running build, so tapping "update
     * available" reads the whole path from here to the newest - not just the newest release's own
     * notes. A release carrying no APK asset still counts for the changelog, but the newest one
     * must ship an Enhanced APK. A "new version available" notice whose button cannot
     * work is worse than silence.
     */
    internal fun toUpdateInfo(releases: List<GithubRelease>, nightly: Boolean): UpdateInfo? {
        // Newest first, newer than the running build. `parseRelease` drops pre-releases (except
        // nightlies on that channel) and tags of any other shape; `isNewer` drops everything at or
        // below the build we are running. A nightly's name says nothing comparable, so only its
        // code counts; the code check also keeps Stable from offering a build below an installed
        // nightly, which Android would refuse to install anyway.
        val newer = releases
            .mapNotNull { parseRelease(it, nightly) }
            .filter {
                it.versionCode > BuildConfig.VERSION_CODE &&
                    (it.nightly || isNewer(it.versionName, it.versionCode))
            }
            // By code, not by list order: a stable release can be newer than the last nightly.
            .sortedByDescending { it.versionCode }
        val latest = newer.firstOrNull() ?: return null
        val apkUrl = latest.apkUrl ?: return null
        return UpdateInfo(
            versionName = latest.versionName,
            versionCode = latest.versionCode,
            notes = accumulatedNotes(newer),
            apkUrl = apkUrl,
            releaseUrl = latest.releaseUrl,
        )
    }

    /** One stable release, stripped of the fields this app does not use. */
    private data class Release(
        val versionName: String,
        val versionCode: Int,
        val notes: String,
        val apkUrl: String?,
        val releaseUrl: String,
        val nightly: Boolean = false,
    )

    private fun parseRelease(release: GithubRelease, nightly: Boolean): Release? {
        if (nightly) NIGHTLY_TAG.matchEntire(release.tagName)?.let { m ->
            val (major, minor, patch, revision, since) = m.destructured
            return Release(
                versionName = release.tagName.removePrefix("v"),
                versionCode = (major.toInt() * 10_000 + minor.toInt() * 100 + patch.toInt()) * 1000 +
                    (revision.toIntOrNull() ?: 0) + since.toInt(),
                notes = release.body.trim(),
                apkUrl = releaseApk(release)?.url,
                releaseUrl = release.htmlUrl,
                nightly = true,
            )
        }
        if (release.prerelease) return null
        val match = STABLE_TAG.matchEntire(release.tagName) ?: return null
        val (major, minor, patch, revision) = match.destructured
        val apk = releaseApk(release)
        return Release(
            versionName = release.tagName.removePrefix("v"),
            versionCode = (major.toInt() * 10_000 + minor.toInt() * 100 + patch.toInt()) * 1000 +
                (revision.toIntOrNull() ?: 0),
            notes = release.body.trim(),
            apkUrl = apk?.url,
            releaseUrl = release.htmlUrl,
        )
    }

    /** Match the fork's published asset name without selecting an upstream APK by accident. */
    internal fun releaseApk(release: GithubRelease): GithubAsset? =
        PackageMigrationPolicy.releaseApk(release, BuildConfig.LEGACY)

    /** Migration can use the same version as the legacy app, unlike an ordinary update. */
    internal suspend fun migrationApk(): GithubAsset = withContext(Dispatchers.IO) {
        val connection = HttpCall(RELEASES_LIST, 15_000).open("application/vnd.github+json")
        try {
            check(connection.responseCode in 200..299) { "HTTP ${connection.responseCode}" }
            val release = parseReleases(connection.inputStream.bufferedReader().use { it.readText() })
                .firstOrNull { !it.prerelease && STABLE_TAG.matches(it.tagName) }
                ?: error("No stable release")
            PackageMigrationPolicy.releaseApk(release, false) ?: error("Migration APK is not published yet")
        } finally {
            connection.disconnect()
        }
    }

    fun apkFileName(version: String): String = PackageMigrationPolicy.assetName("v$version", BuildConfig.LEGACY)

    /**
     * Every version's notes stacked newest-first, each under its own `# vX.Y.Z` heading and cut at
     * the auto-generated `**Full Changelog**` link, which reads as noise once several are shown.
     */
    private fun accumulatedNotes(releases: List<Release>): String =
        stackNotes(releases.map { it.versionName to it.notes })

    /** (version, notes) pairs, newest first, stacked as [accumulatedNotes] does. */
    internal fun stackNotes(releases: List<Pair<String, String>>): String =
        releases.joinToString("\n\n---\n\n") { (version, notes) ->
            buildString {
                append("# v").append(version).append("\n\n")
                append(stripChangelogLink(notes.trim()))
            }
        }

    private fun stripChangelogLink(notes: String): String {
        val index = notes.indexOf("**Full Changelog**")
        return if (index >= 0) notes.substring(0, index).trim() else notes
    }

    /**
     * Is a release newer than the build we are running?
     *
     * The dotted triple is compared part by part and preferred, because the packed versionCode
     * only orders correctly while minor and patch each stay under 100. `v1.2.345` packs to 10545
     * and would beat the later `v1.3.0` at 10300 - the release workflow accepts any numeric part,
     * so nothing upstream prevents that tag. The packed comparison stays as the fallback for a
     * local version name that does not parse at all.
     */
    private fun isNewer(versionName: String, versionCode: Int): Boolean {
        return isNewerVersion(versionName, BuildConfig.VERSION_NAME) ?: (versionCode > BuildConfig.VERSION_CODE)
    }

    /**
     * Where to try fetching the APK, in order.
     *
     * The release page itself is on `github.com`, and that host is not reachable on every network
     * this app runs on - measured on the project's own test device, a direct connection to
     * `github.com:443` aborts after the 15 second connect timeout while a proxy in front of the
     * same URL returns all 2.9MB in under two seconds. So the direct URL is tried first and the
     * proxy is the fallback, with nothing for the user to configure: a download source is not a
     * preference anyone should have to know about to get an update.
     *
     * The proxy is a third party and is the one part of this that could go away without notice.
     * If it does, the direct URL is still first in this list, so nothing regresses for the
     * networks where that works.
     */
    fun apkCandidates(browserUrl: String): List<String> =
        // The proxy only fronts github.com: nightly.link and the local test server go direct.
        if (!browserUrl.startsWith("https://github.com/")) listOf(browserUrl)
        else listOf(browserUrl, PROXY_PREFIX + browserUrl)

    /**
     * [apkCandidates], but starting from whichever one worked last time.
     *
     * Which of them is reachable is a property of the network this device is on, and that does not
     * change between one update and the next. Trying the other one first every time would mean
     * paying its connect timeout on every update to relearn what the last one already knew.
     */
    fun orderedCandidates(context: Context, browserUrl: String): List<String> {
        val candidates = apkCandidates(browserUrl)
        val last = UpdateSource.last(context)
        if (last !in candidates.indices) return candidates
        return listOf(candidates[last]) + candidates.filterIndexed { i, _ -> i != last }
    }

    /** Records which candidate [orderedCandidates] returned, so the next call starts there. */
    fun rememberSource(context: Context, browserUrl: String, url: String) {
        UpdateSource.set(context, apkCandidates(browserUrl).indexOf(url))
    }

    /** ghproxy's convention: the whole GitHub URL is appended to the proxy's own. */
    private const val PROXY_PREFIX = "https://gh.sevencdn.com/"
}

/**
 * The download host that answered last time.
 *
 * No UI: this is not a preference anyone chooses, it is a fact about the network that the app
 * works out once and reuses. Kept out of [com.os4.musiccover.AppSettings] for the same reason the
 * old mirror setting was - it describes this device's connection, not the user.
 */
private object UpdateSource {

    private const val PREFS_NAME = "update_source"
    private const val KEY_INDEX = "candidate_index"

    fun last(context: Context): Int =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).getInt(KEY_INDEX, -1)

    fun set(context: Context, index: Int) {
        if (index < 0) return
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putInt(KEY_INDEX, index)
            .apply()
    }
}
