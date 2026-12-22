// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 btm_m
package btm.m.os4.systemuihook

import android.content.Context
import android.content.SharedPreferences
import io.github.libxposed.service.XposedService
import org.json.JSONObject

private const val VIDEO_DEPTH_KEY = "remove_video_wallpaper_depth_limit"

internal fun videoDepthLimitRemoved(preferences: SharedPreferences): Boolean =
    preferences.getBoolean(VIDEO_DEPTH_KEY, false)

internal class VideoDepthSettingsStore(context: Context) {
    private val local = context.getSharedPreferences(REMOTE_PREFERENCE_GROUP, Context.MODE_PRIVATE)

    val enabled: Boolean get() = videoDepthLimitRemoved(local)

    fun syncRemote(service: XposedService) {
        val remote = service.getRemotePreferences(REMOTE_PREFERENCE_GROUP)
        if (!local.contains(VIDEO_DEPTH_KEY)) write(local, videoDepthLimitRemoved(remote))
        write(remote, enabled)
    }

    fun update(service: XposedService?, enabled: Boolean) {
        write(local, enabled)
        service?.getRemotePreferences(REMOTE_PREFERENCE_GROUP)?.let { write(it, enabled) }
    }

    private fun write(preferences: SharedPreferences, enabled: Boolean) {
        preferences.edit().putBoolean(VIDEO_DEPTH_KEY, enabled).apply()
    }
}

internal fun completeVideoDepthPreset(values: JSONObject) {
    if (!values.has(VIDEO_DEPTH_KEY)) {
        values.put(VIDEO_DEPTH_KEY, JSONObject().put("type", "boolean").put("value", false))
    }
}
