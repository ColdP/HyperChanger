// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 Lewewe (HyperMusicCover-Enhanced, https://github.com/Lewewe/HyperMusicCover-Enhanced)
package com.os4.musiccover.updater

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.PersistableBundle
import com.os4.musiccover.R
import com.os4.musiccover.SentActivity
import com.os4.musiccover.SentReports
import com.os4.musiccover.suBlocking
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.util.concurrent.TimeUnit

/**
 * Update checks and installs that never open an Activity, so a build whose UI crashes on launch
 * can still be told about its fix and install it from the notification (root `pm install`).
 */
class UpdateJob : JobService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onStartJob(params: JobParameters): Boolean {
        scope.launch {
            try {
                when (params.jobId) {
                    INSTALL -> install(params.extras.getString(EXTRA_URL) ?: return@launch,
                        params.extras.getString(EXTRA_VERSION) ?: return@launch)
                    REPLIES -> replies()
                    else -> check(force = params.jobId == CRASH_CHECK)
                }
            } finally {
                jobFinished(params, false)
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean = true

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    /** [force]: after a crash, show it again even if this version was already announced. */
    private suspend fun check(force: Boolean) {
        if (!UpdateApi.enabled(this)) return
        val info = UpdateApi.latest(this) ?: return
        UpdateCheck.store(info)
        val prefs = getSharedPreferences(PREFS, 0)
        if (!force && prefs.getInt(KEY_NOTIFIED, 0) == info.versionCode) return
        notify(info.versionName, info.releaseUrl, info.apkUrl, getString(R.string.update_notification_text))
        prefs.edit().putInt(KEY_NOTIFIED, info.versionCode).apply()
    }

    /** A reply to something sent from this phone that it has not seen: says so once. */
    private suspend fun replies() {
        val had = SentReports.list(this).associate { it.id to it.replies.size }
        if (had.isEmpty()) return
        val now = runCatching {
            SentReports.list(this).chunked(100).forEach { SentReports.sync(this, it, wait = false) }
            SentReports.list(this)
        }.onFailure { android.util.Log.w("HyperMusicCover.Update", "reply check failed", it) }.getOrNull() ?: return
        val new = now.filter { it.replies.size > (had[it.id] ?: 0) }
        if (new.isEmpty()) return
        val nm = nm()
        nm.createNotificationChannel(NotificationChannel(REPLY_CHANNEL,
            getString(R.string.reply_channel), NotificationManager.IMPORTANCE_DEFAULT))
        grantNotificationsOnce(this)
        new.forEach { item ->
            val kind = getString(if (item.request) R.string.sent_request else R.string.sent_report)
            val text = item.replies.last()
            nm.notify(item.id, NOTIFICATION, Notification.Builder(this, REPLY_CHANNEL)
                .setSmallIcon(android.R.drawable.stat_notify_chat)
                .setContentTitle(getString(R.string.reply_title, if (item.n > 0) "$kind #${item.n}" else kind))
                .setContentText(text)
                .setStyle(Notification.BigTextStyle().bigText(text))
                .setAutoCancel(true)
                .setContentIntent(PendingIntent.getActivity(this, 0,
                    Intent(this, SentActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
                .build())
        }
    }

    private suspend fun install(apkUrl: String, version: String) {
        val releaseUrl = UpdateCheck.result?.releaseUrl ?: RELEASES_PAGE
        post(builder(version, releaseUrl).setContentText(getString(R.string.update_downloading))
            .setOngoing(true).setProgress(0, 0, true).build())
        // A root install kills this process, so getting past join() means it did not land.
        UpdateInstaller.start(this, apkUrl, UpdateApi.apkFileName(version))?.join() ?: return
        val message = when (val outcome = UpdateInstaller.lastOutcome) {
            InstallOutcome.Installed -> return nm().cancel(NOTIFICATION)
            InstallOutcome.NotOurs -> getString(R.string.update_not_ours)
            is InstallOutcome.Failed -> getString(R.string.update_failed, outcome.message)
            else -> getString(R.string.update_failed, getString(R.string.update_notification_no_root))
        }
        notify(version, releaseUrl, apkUrl, message)
    }

    private fun notify(version: String, releaseUrl: String, apkUrl: String, text: String) {
        val install = Intent(this, UpdateReceiver::class.java).setAction(ACTION_INSTALL)
            .putExtra(EXTRA_URL, apkUrl).putExtra(EXTRA_VERSION, version)
        post(builder(version, releaseUrl).setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .addAction(Notification.Action.Builder(null, getString(R.string.update_confirm),
                PendingIntent.getBroadcast(this, 0, install,
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)).build())
            .build())
    }

    /** Tapping the notification opens the release page in a browser, never this app's UI. */
    private fun builder(version: String, releaseUrl: String) = Notification.Builder(this, CHANNEL)
        .setSmallIcon(android.R.drawable.stat_sys_download_done)
        .setContentTitle(getString(R.string.update_available, version))
        .setAutoCancel(true)
        .setContentIntent(PendingIntent.getActivity(this, 0,
            Intent(Intent.ACTION_VIEW, Uri.parse(releaseUrl)), PendingIntent.FLAG_IMMUTABLE))

    private fun nm() = getSystemService(NotificationManager::class.java)

    private fun post(notification: Notification) {
        val nm = nm()
        nm.createNotificationChannel(NotificationChannel(CHANNEL,
            getString(R.string.update_status_title), NotificationManager.IMPORTANCE_DEFAULT))
        grantNotificationsOnce(this)
        nm.notify(NOTIFICATION, notification)
    }

    companion object {
        private const val CHECK = 1
        private const val CRASH_CHECK = 2
        private const val INSTALL = 3
        private const val REPLIES = 4
        private const val REPLY_CHANNEL = "replies"
        private const val CHANNEL = "updates"
        private const val NOTIFICATION = 1
        private const val PREFS = "update_notice"
        private const val KEY_NOTIFIED = "notified_code"
        /**
         * The app never asks for the notification permission on screen; with root it grants itself
         * once. Only once, so turning the notifications off afterwards sticks.
         */
        fun grantNotificationsOnce(context: Context) {
            val prefs = context.getSharedPreferences(PREFS, 0)
            if (context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED &&
                !prefs.getBoolean(KEY_GRANTED, false)
            ) {
                // Only a grant that went through: without root yet, the next post tries again.
                if (suBlocking("pm grant ${context.packageName} ${Manifest.permission.POST_NOTIFICATIONS}")) {
                    prefs.edit().putBoolean(KEY_GRANTED, true).apply()
                }
            }
        }

        private const val KEY_GRANTED = "notification_granted"
        private const val RELEASES_PAGE = "https://github.com/Lewewe/HyperMusicCover-Enhanced/releases"
        const val ACTION_INSTALL = "com.os4.musiccover.action.INSTALL_UPDATE"
        const val EXTRA_URL = "apk_url"
        const val EXTRA_VERSION = "version"

        private fun job(context: Context, id: Int) =
            JobInfo.Builder(id, ComponentName(context, UpdateJob::class.java))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)

        private fun JobScheduler.now(info: JobInfo.Builder) {
            // Expedited runs within seconds; it can be refused when the quota is spent.
            if (schedule(info.setExpedited(true).build()) != JobScheduler.RESULT_SUCCESS) {
                schedule(info.setExpedited(false).build())
            }
        }

        /** Every 12 hours, across reboots. Leaves an already scheduled check alone. */
        fun schedulePeriodic(context: Context) {
            val js = context.getSystemService(JobScheduler::class.java)
            // Updates twice a day; replies hourly, which does nothing on a phone that never sent.
            for ((id, hours) in listOf(CHECK to 12L, REPLIES to 1L)) {
                if (js.getPendingJob(id) != null) continue
                js.schedule(job(context, id).setPeriodic(TimeUnit.HOURS.toMillis(hours)).setPersisted(true).build())
            }
        }

        /** Right after a crash: the fix may already be out. */
        fun checkAfterCrash(context: Context) =
            context.getSystemService(JobScheduler::class.java).now(job(context, CRASH_CHECK))

        fun install(context: Context, apkUrl: String, version: String) =
            context.getSystemService(JobScheduler::class.java).now(job(context, INSTALL).setExtras(
                PersistableBundle().apply { putString(EXTRA_URL, apkUrl); putString(EXTRA_VERSION, version) }))
    }
}
