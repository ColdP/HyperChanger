// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 Lewewe (HyperMusicCover-Enhanced, https://github.com/Lewewe/HyperMusicCover-Enhanced)
package com.os4.musiccover.updater

import android.content.Context
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException
import java.net.HttpURLConnection
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

internal class GithubRateLimited(val retryAt: Long) : IOException("GitHub rate limit")

internal fun <T> githubUnlessLimited(retryAt: Long, now: Long, request: () -> T): T {
    if (retryAt > now) throw GithubRateLimited(retryAt)
    return request()
}

/** Absolute local deadline, using the server's Date to tolerate an incorrect device clock. */
internal fun githubRetryAt(code: Int, remaining: String?, reset: String?, retryAfter: String?,
    date: String?, body: String, now: Long): Long? {
    fun httpDate(value: String?) = runCatching {
        ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli()
    }.getOrNull()
    val serverNow = httpDate(date) ?: now
    val exhausted = remaining?.trim() == "0"
    val denied = code == 403 || code == 429
    val limited = exhausted || code == 429 || (code == 403 &&
        (retryAfter != null || body.contains("rate limit", ignoreCase = true)))
    if (!limited) return null
    val retryMs = retryAfter?.trim()?.toLongOrNull()?.takeIf { it >= 0 && it <= Long.MAX_VALUE / 1000 }
        ?.times(1000) ?: httpDate(retryAfter)?.let { (it - serverNow).coerceAtLeast(0) }
    val resetMs = if (exhausted) reset?.trim()?.toLongOrNull()
        ?.takeIf { it in 0..Long.MAX_VALUE / 1000 }?.let { (it * 1000 - serverNow).coerceAtLeast(0) } else null
    val delay = listOfNotNull(retryMs, resetMs).maxOrNull() ?: if (denied) 60_000L else return null
    return now + delay.coerceAtLeast(1000).coerceAtMost(Long.MAX_VALUE - now)
}

/** All extensions share GitHub's IP quota. Persist it, and serialize checks before opening sockets. */
internal object GithubRateLimit {
    private val mutex = Mutex()

    suspend fun <T> request(context: Context, url: String, read: (HttpURLConnection) -> T): T = mutex.withLock {
        val prefs = context.applicationContext.getSharedPreferences("github_rate_limit", Context.MODE_PRIVATE)
        val connection = githubUnlessLimited(prefs.getLong("retry_at", 0), System.currentTimeMillis()) {
            HttpCall(url, 15_000).open("application/vnd.github+json")
        }
        try {
            val code = connection.responseCode
            val body = if (code == 403 || code == 429)
                connection.errorStream?.use { String(it.readNBytes(8192), Charsets.UTF_8) }.orEmpty() else ""
            val retryAt = githubRetryAt(code, connection.getHeaderField("X-RateLimit-Remaining"),
                connection.getHeaderField("X-RateLimit-Reset"), connection.getHeaderField("Retry-After"),
                connection.getHeaderField("Date"), body, System.currentTimeMillis())
            if (retryAt != null) {
                // Commit before another check or process can start, including after an app restart.
                prefs.edit().putLong("retry_at", retryAt).commit()
                if (code == 403 || code == 429) throw GithubRateLimited(retryAt)
            }
            read(connection)
        } finally {
            connection.disconnect()
        }
    }
}
