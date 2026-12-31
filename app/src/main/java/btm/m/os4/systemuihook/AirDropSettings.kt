// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 btm_m
package btm.m.os4.systemuihook

import android.content.Context
import android.content.SharedPreferences
import io.github.libxposed.service.XposedService
import org.json.JSONObject

/** Hide the AirDrop secondary settings page and its search entries. */
internal const val AIRDROP_SETTINGS_PAGE_VISIBLE = false

/** Channel routing mode for dual-channel AirDrop integration. */
enum class AirDropChannelMode(val key: String) {
    AUTO("auto"),
    XIAOMI_XOS("xiaomi_xos"),
    GOOGLE_QUICK_SHARE("google_quick_share");

    companion object {
        fun fromKey(raw: String?): AirDropChannelMode =
            entries.firstOrNull { it.key == raw } ?: AUTO
    }
}

/** Dedicated module settings for MiShare AirDrop and dual-channel companion integration. */
data class AirDropSettings(
    val forceEnable: Boolean = false,
    val channelMode: AirDropChannelMode = AirDropChannelMode.AUTO,
    val exclusiveRadioCompat: Boolean = true,
)

class AirDropSettingsStore(context: Context) {
    private val local = context.getSharedPreferences(REMOTE_PREFERENCE_GROUP, Context.MODE_PRIVATE)
    var settings: AirDropSettings = local.read()
        private set

    fun reload() {
        settings = local.read()
    }

    fun syncRemote(service: XposedService) {
        val remote = service.getRemotePreferences(REMOTE_PREFERENCE_GROUP)
        val hasRemote = remote.contains(KEY_AIRDROP_FORCE_ENABLE) ||
            remote.contains(KEY_AIRDROP_CHANNEL_MODE) ||
            remote.contains(KEY_AIRDROP_EXCLUSIVE_RADIO_COMPAT)
        settings = if (hasRemote) remote.read() else settings
        remote.write(settings)
        local.write(settings)
    }

    fun update(service: XposedService?, transform: (AirDropSettings) -> AirDropSettings) {
        settings = transform(settings)
        local.write(settings)
        service?.getRemotePreferences(REMOTE_PREFERENCE_GROUP)?.write(settings)
    }

    private fun SharedPreferences.read() = AirDropSettings(
        forceEnable = getBoolean(KEY_AIRDROP_FORCE_ENABLE, false),
        channelMode = AirDropChannelMode.fromKey(getString(KEY_AIRDROP_CHANNEL_MODE, AirDropChannelMode.AUTO.key)),
        exclusiveRadioCompat = getBoolean(KEY_AIRDROP_EXCLUSIVE_RADIO_COMPAT, true),
    )

    private fun SharedPreferences.write(value: AirDropSettings) {
        edit()
            .putBoolean(KEY_AIRDROP_FORCE_ENABLE, value.forceEnable)
            .putString(KEY_AIRDROP_CHANNEL_MODE, value.channelMode.key)
            .putBoolean(KEY_AIRDROP_EXCLUSIVE_RADIO_COMPAT, value.exclusiveRadioCompat)
            .apply()
    }
}

internal const val KEY_AIRDROP_FORCE_ENABLE = "airdrop_force_enable"
internal const val KEY_AIRDROP_CHANNEL_MODE = "airdrop_channel_mode"
internal const val KEY_AIRDROP_EXCLUSIVE_RADIO_COMPAT = "airdrop_exclusive_radio_compat"

internal fun completeAirDropPreset(values: JSONObject) {
    if (!values.has(KEY_AIRDROP_FORCE_ENABLE)) {
        values.put(KEY_AIRDROP_FORCE_ENABLE, JSONObject().put("type", "boolean").put("value", false))
    }
    if (!values.has(KEY_AIRDROP_CHANNEL_MODE)) {
        values.put(KEY_AIRDROP_CHANNEL_MODE, JSONObject().put("type", "string").put("value", AirDropChannelMode.AUTO.key))
    }
    if (!values.has(KEY_AIRDROP_EXCLUSIVE_RADIO_COMPAT)) {
        values.put(KEY_AIRDROP_EXCLUSIVE_RADIO_COMPAT, JSONObject().put("type", "boolean").put("value", true))
    }
}
