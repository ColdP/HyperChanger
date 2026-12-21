// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 btm_m
package btm.m.os4.systemuihook

import android.content.Context
import android.content.SharedPreferences
import io.github.libxposed.service.XposedService
import org.json.JSONObject

internal const val KEY_OS4100_SCREEN_RECORDER_ISLAND = "os4100_screen_recorder_island_v1"
internal const val KEY_OS4100_MULTI_APP_VOLUME_OPT = "os4100_multi_app_volume_opt_v1"
internal const val KEY_OS4100_HIDE_VOLUME_ENTRY = "os4100_hide_volume_entry_v1"
internal const val KEY_OS4100_STACKED_SIGNAL_IMPL = "os4100_stacked_signal_impl_v1"

internal const val STACKED_SIGNAL_IMPL_SYSTEM = 0
internal const val STACKED_SIGNAL_IMPL_HYPERCHANGER = 1

internal data class Os4100PortSettings(
    val screenRecorderIsland: Boolean = false,
    val multiAppVolumeOpt: Boolean = false,
    val hideVolumeEntry: Boolean = true,
    val stackedSignalImpl: Int = STACKED_SIGNAL_IMPL_SYSTEM,
) {
    val isSystemStackedSignal: Boolean
        get() = stackedSignalImpl == STACKED_SIGNAL_IMPL_SYSTEM
}

internal fun readOs4100PortSettings(prefs: SharedPreferences): Os4100PortSettings =
    Os4100PortSettings(
        screenRecorderIsland = prefs.getBoolean(KEY_OS4100_SCREEN_RECORDER_ISLAND, false),
        multiAppVolumeOpt = prefs.getBoolean(KEY_OS4100_MULTI_APP_VOLUME_OPT, false),
        hideVolumeEntry = prefs.getBoolean(KEY_OS4100_HIDE_VOLUME_ENTRY, true),
        stackedSignalImpl = prefs.getInt(KEY_OS4100_STACKED_SIGNAL_IMPL, STACKED_SIGNAL_IMPL_SYSTEM)
            .coerceIn(STACKED_SIGNAL_IMPL_SYSTEM, STACKED_SIGNAL_IMPL_HYPERCHANGER),
    )

internal fun isSystemStackedSignalSelected(prefs: SharedPreferences): Boolean =
    prefs.getBoolean(KEY_STACKED_MOBILE_SIGNAL_ENABLED, false) &&
        prefs.getInt(KEY_OS4100_STACKED_SIGNAL_IMPL, STACKED_SIGNAL_IMPL_SYSTEM) == STACKED_SIGNAL_IMPL_SYSTEM

internal fun isHyperChangerStackedSignalSelected(prefs: SharedPreferences): Boolean =
    prefs.getBoolean(KEY_STACKED_MOBILE_SIGNAL_ENABLED, false) &&
        prefs.getInt(KEY_OS4100_STACKED_SIGNAL_IMPL, STACKED_SIGNAL_IMPL_SYSTEM) == STACKED_SIGNAL_IMPL_HYPERCHANGER

internal class Os4100PortSettingsStore(private val local: SharedPreferences) {
    constructor(context: Context) : this(
        context.getSharedPreferences(REMOTE_PREFERENCE_GROUP, Context.MODE_PRIVATE),
    )

    var settings: Os4100PortSettings = readOs4100PortSettings(local)
        private set

    fun reload() {
        settings = readOs4100PortSettings(local)
    }

    fun syncRemote(service: XposedService) {
        syncPreferences(service.getRemotePreferences(REMOTE_PREFERENCE_GROUP))
    }

    internal fun syncPreferences(remote: SharedPreferences) {
        val editor = local.edit()
        if (!local.contains(KEY_OS4100_SCREEN_RECORDER_ISLAND)) {
            editor.putBoolean(
                KEY_OS4100_SCREEN_RECORDER_ISLAND,
                remote.getBoolean(KEY_OS4100_SCREEN_RECORDER_ISLAND, false),
            )
        }
        if (!local.contains(KEY_OS4100_MULTI_APP_VOLUME_OPT)) {
            editor.putBoolean(
                KEY_OS4100_MULTI_APP_VOLUME_OPT,
                remote.getBoolean(KEY_OS4100_MULTI_APP_VOLUME_OPT, false),
            )
        }
        if (!local.contains(KEY_OS4100_HIDE_VOLUME_ENTRY)) {
            editor.putBoolean(KEY_OS4100_HIDE_VOLUME_ENTRY, remote.getBoolean(KEY_OS4100_HIDE_VOLUME_ENTRY, true))
        }
        if (!local.contains(KEY_OS4100_STACKED_SIGNAL_IMPL)) {
            editor.putInt(
                KEY_OS4100_STACKED_SIGNAL_IMPL,
                remote.getInt(KEY_OS4100_STACKED_SIGNAL_IMPL, STACKED_SIGNAL_IMPL_SYSTEM)
                    .coerceIn(STACKED_SIGNAL_IMPL_SYSTEM, STACKED_SIGNAL_IMPL_HYPERCHANGER),
            )
        }
        editor.apply()
        settings = readOs4100PortSettings(local)
        write(local, settings)
        write(remote, settings)
    }

    fun update(service: XposedService?, transform: (Os4100PortSettings) -> Os4100PortSettings) {
        val next = transform(readOs4100PortSettings(local))
        settings = next
        write(local, next)
        service?.getRemotePreferences(REMOTE_PREFERENCE_GROUP)?.let { write(it, next) }
    }

    private fun write(prefs: SharedPreferences, value: Os4100PortSettings) {
        prefs.edit()
            .putBoolean(KEY_OS4100_SCREEN_RECORDER_ISLAND, value.screenRecorderIsland)
            .putBoolean(KEY_OS4100_MULTI_APP_VOLUME_OPT, value.multiAppVolumeOpt)
            .putBoolean(KEY_OS4100_HIDE_VOLUME_ENTRY, value.hideVolumeEntry)
            .putInt(
                KEY_OS4100_STACKED_SIGNAL_IMPL,
                value.stackedSignalImpl.coerceIn(STACKED_SIGNAL_IMPL_SYSTEM, STACKED_SIGNAL_IMPL_HYPERCHANGER),
            )
            .apply()
    }
}

internal fun completeOs4100PortPreset(values: JSONObject) {
    if (!values.has(KEY_OS4100_SCREEN_RECORDER_ISLAND)) {
        values.put(
            KEY_OS4100_SCREEN_RECORDER_ISLAND,
            JSONObject().put("type", "boolean").put("value", false),
        )
    }
    if (!values.has(KEY_OS4100_MULTI_APP_VOLUME_OPT)) {
        values.put(
            KEY_OS4100_MULTI_APP_VOLUME_OPT,
            JSONObject().put("type", "boolean").put("value", false),
        )
    }
    if (!values.has(KEY_OS4100_HIDE_VOLUME_ENTRY)) {
        values.put(
            KEY_OS4100_HIDE_VOLUME_ENTRY,
            JSONObject().put("type", "boolean").put("value", true),
        )
    }
    if (!values.has(KEY_OS4100_STACKED_SIGNAL_IMPL)) {
        values.put(
            KEY_OS4100_STACKED_SIGNAL_IMPL,
            JSONObject().put("type", "int").put("value", STACKED_SIGNAL_IMPL_SYSTEM),
        )
    }
}
