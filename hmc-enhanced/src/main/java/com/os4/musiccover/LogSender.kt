// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 Lewewe (HyperMusicCover-Enhanced, https://github.com/Lewewe/HyperMusicCover-Enhanced)
package com.os4.musiccover

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.widget.Toast
import androidx.core.content.FileProvider
import com.os4.musiccover.updater.UpdateJob
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File

/**
 * Sends a report (log, reason, any photos or videos) once the Send logs popup is confirmed.
 * Progress shows as a HyperOS focus notification, so it sits in the Dynamic Island; SystemUI
 * lets this package's focus notifications through (UnlockIsland.allowFocus). On a failed upload
 * the log is offered to the share sheet instead.
 */
object LogSender {
    // The upload runs here; SendService only keeps the process from being frozen while it does.
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private const val CHANNEL = "logs"
    private const val SHARE_ID = 2
    internal const val PROGRESS_ID = 3
    private const val PIC = "miui.focus.pic_hmce_logs"

    /** What the island shows (title, percent), for the in-app Sending popup; null when nothing is being sent. */
    val state = MutableStateFlow<Pair<String, Int>?>(null)

    /** Whether what is being sent is a feature request, for the popup's title. */
    var request = false
        private set

    private fun feedback(context: Context) = context.getSharedPreferences("feedback", Context.MODE_PRIVATE)

    internal fun remaining(context: Context) =
        secondsLeft(feedback(context).getLong("until", 0L), System.currentTimeMillis())

    internal fun secondsLeft(until: Long, now: Long) =
        ((until - now).coerceIn(0L, 60_000L) + 999L).toInt() / 1000

    internal fun waitForSend(context: Context, seconds: Int) {
        feedback(context).edit().putLong("until", System.currentTimeMillis() + seconds.coerceIn(1, 60) * 1000L).apply()
    }

    // Random per installation. No hardware identifiers or account information.
    internal fun installation(context: Context): String {
        val prefs = feedback(context)
        return prefs.getString("installation", null) ?: java.util.UUID.randomUUID().toString().also {
            prefs.edit().putString("installation", it).apply()
        }
    }

    /** [name] is empty for an anonymous report. A [request] is a feature request: no log, no root. */
    fun start(context: Context, reason: String, name: String, contact: String, media: List<Uri>, request: Boolean = false) {
        val sending = context.getString(if (request) R.string.request_sending else R.string.logs_sending)
        if (remaining(context) > 0 || !state.compareAndSet(null, sending to 0)) return
        this.request = request
        val app = context.applicationContext
        // The picker's grant dies with the activity that asked, and the home screen shortcut's
        // activity finishes as soon as Send is tapped: hold the grants until the upload is over.
        val read = Intent.FLAG_GRANT_READ_URI_PERMISSION
        val held = media.filter { runCatching { app.contentResolver.takePersistableUriPermission(it, read) }.isSuccess }
        // Before any suspension: a foreground service may only be started while the app is on screen.
        state.value = sending to 0
        createChannel(app)
        runCatching { app.startForegroundService(Intent(app, SendService::class.java)) }
        scope.launch {
          try {
            withContext(Dispatchers.IO) { UpdateJob.grantNotificationsOnce(app) }
            val nm = app.getSystemService(NotificationManager::class.java)
            if (!nm.areNotificationsEnabled()) Toast.makeText(app, sending, Toast.LENGTH_SHORT).show()
            progress(app, nm, if (request) sending else app.getString(R.string.logs_collecting), 0)
            // The home screen shortcut sends without MainActivity: bind here, read after the collect.
            LsposedService.init(app)
            val log = if (request) null else LogExport.collectAsync()
            if (!request && log == null) {
                nm.cancel(PROGRESS_ID)
                Toast.makeText(app, R.string.logs_no_root, Toast.LENGTH_LONG).show()
                return@launch
            }
            // Also in the file: the relay's caption cuts a long reason short.
            // The LSPosed scope as it stands: a process left out of it logs nothing at all, which
            // is only readable as "not scoped" when the report says so (report 22).
            val scopes = if (request) "" else withContext(Dispatchers.IO) {
                val have = LsposedService.scopeList()
                if (have == null) "(LSPosed service not connected)"
                else have.joinToString("\n") +
                    "\nmissing: " + (LsposedService.missingScopes(app)?.joinToString(" ").orEmpty().ifEmpty { "none" })
            }
            // What is offered to the share sheet when the upload fails.
            val bytes = if (log == null) (reason + "\n\n" + name).trim().toByteArray() else ("== from\n${name.ifEmpty { "(anonymous)" }}\n\n" +
                "== reason\n${reason.ifEmpty { "(none)" }}\n\n" +
                "== scopes\n$scopes\n\n").toByteArray() + log
            var last = 0L
            val sentAs = LogExport.send(app, bytes.takeIf { !request }, reason, name, contact, media) { percent ->
                // Android drops updates past a few a second; a quarter second is smooth enough.
                val now = SystemClock.uptimeMillis()
                if (now - last >= 250L) { last = now; progress(app, nm, sending, percent) }
            }
            if (sentAs != null) {
                waitForSend(app, 60)
                val (id, n) = sentAs
                // Kept so it can be read, followed and deleted under Settings.
                if (id.isNotEmpty()) withContext(Dispatchers.IO) {
                    runCatching {
                        SentReports.save(app, SentReports.Item(id, n, request, System.currentTimeMillis(), reason, name,
                            contact, media.map { LogExport.mediaName(app, it) }), bytes.takeIf { !request }, media)
                    }
                }
                val sent = if (request) R.string.request_sent else R.string.logs_sent
                progress(app, nm, app.getString(sent), 100)
                Toast.makeText(app, sent, Toast.LENGTH_SHORT).show()
                delay(2500L)
                nm.cancel(PROGRESS_ID)
            } else {
                nm.cancel(PROGRESS_ID)
                val seconds = remaining(app)
                if (seconds > 0) Toast.makeText(app, app.getString(R.string.feedback_wait, seconds), Toast.LENGTH_SHORT).show()
                else share(app, nm, bytes)
            }
          } finally {
            state.value = null
            held.forEach { runCatching { app.contentResolver.releasePersistableUriPermission(it, read) } }
          }
        }
    }

    internal fun createChannel(app: Context) = app.getSystemService(NotificationManager::class.java)
        .createNotificationChannel(NotificationChannel(CHANNEL, app.getString(R.string.shortcut_logs),
            NotificationManager.IMPORTANCE_HIGH))

    private fun progress(app: Context, nm: NotificationManager, title: String, percent: Int) {
        state.value = title to percent
        nm.notify(PROGRESS_ID, notification(app, title, percent))
    }

    /** The island: app icon and [title] on the left, a ring at [percent] on the right. */
    internal fun notification(app: Context, title: String, percent: Int): Notification {
        val pic = JSONObject().put("type", 1).put("pic", PIC)
        // isCCW only moves the start to 12 o'clock (it still fills clockwise); without it the ring starts at 3.
        val ring = { JSONObject().put("progress", percent).put("isCCW", true) }
        val island = JSONObject()
            .put("islandProperty", 1)
            .put("bigIslandArea", JSONObject()
                .put("imageTextInfoLeft", JSONObject().put("type", 1).put("picInfo", pic)
                    .put("textInfo", JSONObject().put("title", title)))
                .put("progressTextInfo", JSONObject().put("progressInfo", ring())
                    .put("textInfo", JSONObject().put("title", "$percent%"))))
            .put("smallIslandArea", JSONObject().put("combinePicInfo",
                JSONObject().put("picInfo", pic).put("progressInfo", ring())))
        val param = JSONObject().put("param_v2", JSONObject()
            .put("protocol", 1)
            .put("business", "hmce_logs")
            .put("ticker", title)
            .put("updatable", true)
            .put("enableFloat", false)
            .put("baseInfo", JSONObject().put("type", 1).put("title", title).put("content", "$percent%"))
            .put("progressInfo", ring())
            .put("param_island", island))
        val n = Notification.Builder(app, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_upload)
            .setContentTitle(title)
            .setProgress(100, percent, false)
            .setOngoing(percent < 100)
            .setOnlyAlertOnce(true)
            .build()
        n.extras.putString("miui.focus.param", param.toString())
        n.extras.putBundle("miui.focus.pics", Bundle().apply {
            putParcelable(PIC, Icon.createWithResource(app, app.applicationInfo.icon))
        })
        return n
    }

    /**
     * A notification rather than the share sheet itself: a sheet popping up unasked is easy to
     * swipe away by mistake. With notifications off, the sheet is all that is left.
     */
    private suspend fun share(app: Context, nm: NotificationManager, bytes: ByteArray) {
        val file = withContext(Dispatchers.IO) {
            File(app.cacheDir, "logs").apply { mkdirs() }.resolve("HyperMusicCover_log.txt").apply { writeBytes(bytes) }
        }
        val uri = FileProvider.getUriForFile(app, "${app.packageName}.fileprovider", file)
        val send = Intent(Intent.ACTION_SEND)
            .setType("text/plain")
            .putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        send.clipData = ClipData.newRawUri(null, uri)
        val chooser = Intent.createChooser(send, app.getString(R.string.logs_share)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (!nm.areNotificationsEnabled()) {
            app.startActivity(chooser)
            return
        }
        val tap = PendingIntent.getActivity(app, 0, chooser,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val text = app.getString(R.string.logs_send_failed_share)
        nm.notify(SHARE_ID, Notification.Builder(app, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_notify_error)
            .setContentTitle(app.getString(if (request) R.string.request_failed_title else R.string.logs_send_failed_title))
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(tap)
            .setAutoCancel(true)
            .addAction(Notification.Action.Builder(null, app.getString(R.string.logs_share_action), tap).build())
            .build())
    }
}
