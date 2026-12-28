// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 Lewewe (HyperMusicCover-Enhanced, https://github.com/Lewewe/HyperMusicCover-Enhanced)
package com.os4.musiccover

import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** Foreground while [LogSender] sends: HyperOS freezes an app just left, which cut the upload off. */
class SendService : Service() {
    private val scope = CoroutineScope(Dispatchers.Main)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val (title, percent) = LogSender.state.value ?: (getString(R.string.logs_sending) to 0)
        LogSender.createChannel(this)
        startForeground(LogSender.PROGRESS_ID, LogSender.notification(this, title, percent),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        // Stops itself, never from outside: a stop before startForeground crashes the app.
        scope.launch {
            LogSender.state.first { it == null }
            stopSelf()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() = scope.cancel()
}
