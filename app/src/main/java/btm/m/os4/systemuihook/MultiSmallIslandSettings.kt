// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 btm_m
package btm.m.os4.systemuihook

import android.content.Context
import android.content.SharedPreferences
import io.github.libxposed.service.XposedService
import org.json.JSONObject

internal data class MultiSmallIslandConfig(
    val enabled: Boolean = false,
    val expandAllOnLongPress: Boolean = false,
    val expandAllCardGapDp: Int = MultiSmallIslandSettings.DEFAULT_EXPAND_ALL_CARD_GAP_DP,
) {
    fun normalized(): MultiSmallIslandConfig = copy(
        expandAllCardGapDp = expandAllCardGapDp.coerceIn(MultiSmallIslandSettings.EXPAND_ALL_CARD_GAP_RANGE),
    )
}

internal object MultiSmallIslandSettings {
    const val KEY_ENABLED = "island_multiple_small_enabled"
    const val KEY_EXPAND_ALL_ON_LONG_PRESS = "island_multi_expand_all_long_press"
    const val KEY_EXPAND_ALL_CARD_GAP_DP = "island_multi_expand_all_card_gap_dp"

    const val DEFAULT_EXPAND_ALL_CARD_GAP_DP = 10
    val EXPAND_ALL_CARD_GAP_RANGE = 4..24

    private const val DEFAULT_ENABLED = false
    private const val DEFAULT_EXPAND_ALL_ON_LONG_PRESS = false

    private val RETIRED_KEYS = listOf(
        "island_multi_small_center_big",
        "island_multi_small_tap_action",
        "island_multi_small_clock_shift",
    )

    fun read(preferences: SharedPreferences): MultiSmallIslandConfig = MultiSmallIslandConfig(
        enabled = preferences.getBoolean(KEY_ENABLED, DEFAULT_ENABLED),
        expandAllOnLongPress = preferences.getBoolean(KEY_EXPAND_ALL_ON_LONG_PRESS, DEFAULT_EXPAND_ALL_ON_LONG_PRESS),
        expandAllCardGapDp = preferences.getInt(KEY_EXPAND_ALL_CARD_GAP_DP, DEFAULT_EXPAND_ALL_CARD_GAP_DP),
    ).normalized()

    fun isEnabled(preferences: SharedPreferences): Boolean =
        preferences.getBoolean(KEY_ENABLED, DEFAULT_ENABLED)

    fun isAnyEnabled(preferences: SharedPreferences): Boolean =
        read(preferences).let { it.enabled || it.expandAllOnLongPress }

    fun isPreferenceKey(key: String?): Boolean = key == null ||
        key == KEY_ENABLED ||
        key == KEY_EXPAND_ALL_ON_LONG_PRESS ||
        key == KEY_EXPAND_ALL_CARD_GAP_DP

    fun completePreset(values: JSONObject) {
        RETIRED_KEYS.forEach(values::remove)
        if (!values.has(KEY_ENABLED)) {
            values.put(KEY_ENABLED, JSONObject().put("type", "boolean").put("value", DEFAULT_ENABLED))
        }
        if (!values.has(KEY_EXPAND_ALL_ON_LONG_PRESS)) {
            values.put(
                KEY_EXPAND_ALL_ON_LONG_PRESS,
                JSONObject().put("type", "boolean").put("value", DEFAULT_EXPAND_ALL_ON_LONG_PRESS),
            )
        }
        if (!values.has(KEY_EXPAND_ALL_CARD_GAP_DP)) {
            values.put(
                KEY_EXPAND_ALL_CARD_GAP_DP,
                JSONObject().put("type", "int").put("value", DEFAULT_EXPAND_ALL_CARD_GAP_DP),
            )
        }
    }

    class Store(context: Context) {
        private val local = context.getSharedPreferences(REMOTE_PREFERENCE_GROUP, Context.MODE_PRIVATE)
        var settings: MultiSmallIslandConfig = read(local)
            private set

        fun reload() {
            settings = read(local)
        }

        fun syncRemote(service: XposedService) {
            val remote = service.getRemotePreferences(REMOTE_PREFERENCE_GROUP)
            settings = if (
                remote.contains(KEY_ENABLED) ||
                remote.contains(KEY_EXPAND_ALL_ON_LONG_PRESS) ||
                remote.contains(KEY_EXPAND_ALL_CARD_GAP_DP)
            ) {
                read(remote)
            } else {
                read(local)
            }
            write(remote)
            write(local)
        }

        fun update(
            service: XposedService?,
            transform: (MultiSmallIslandConfig) -> MultiSmallIslandConfig,
        ) {
            settings = transform(settings).normalized()
            write(local)
            service?.getRemotePreferences(REMOTE_PREFERENCE_GROUP)?.let(::write)
        }

        private fun write(preferences: SharedPreferences) {
            preferences.edit()
                .putBoolean(KEY_ENABLED, settings.enabled)
                .putBoolean(KEY_EXPAND_ALL_ON_LONG_PRESS, settings.expandAllOnLongPress)
                .putInt(KEY_EXPAND_ALL_CARD_GAP_DP, settings.expandAllCardGapDp)
                .apply()
        }
    }
}
