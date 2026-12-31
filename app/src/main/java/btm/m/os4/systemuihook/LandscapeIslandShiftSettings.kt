// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 btm_m
package btm.m.os4.systemuihook

import android.content.Context
import android.content.SharedPreferences
import io.github.libxposed.service.XposedService
import org.json.JSONObject

internal const val LANDSCAPE_ISLAND_SHIFT_PREFIX = "landscape_island_shift_v1_"

internal const val KEY_LANDSCAPE_ISLAND_COLLAPSED_ENABLED =
    "${LANDSCAPE_ISLAND_SHIFT_PREFIX}collapsed_enabled"
internal const val KEY_LANDSCAPE_ISLAND_COLLAPSED_ANCHOR_CLOCK =
    "${LANDSCAPE_ISLAND_SHIFT_PREFIX}collapsed_anchor_clock"
internal const val KEY_LANDSCAPE_ISLAND_COLLAPSED_OFFSET_X_DP =
    "${LANDSCAPE_ISLAND_SHIFT_PREFIX}collapsed_offset_x_dp"
internal const val KEY_LANDSCAPE_ISLAND_COLLAPSED_OFFSET_Y_DP =
    "${LANDSCAPE_ISLAND_SHIFT_PREFIX}collapsed_offset_y_dp"

internal const val KEY_LANDSCAPE_ISLAND_EXPANDED_ENABLED =
    "${LANDSCAPE_ISLAND_SHIFT_PREFIX}expanded_enabled"
internal const val KEY_LANDSCAPE_ISLAND_EXPANDED_ALIGN_COLLAPSED =
    "${LANDSCAPE_ISLAND_SHIFT_PREFIX}expanded_align_collapsed"
internal const val KEY_LANDSCAPE_ISLAND_EXPANDED_OFFSET_X_DP =
    "${LANDSCAPE_ISLAND_SHIFT_PREFIX}expanded_offset_x_dp"
internal const val KEY_LANDSCAPE_ISLAND_EXPANDED_OFFSET_Y_DP =
    "${LANDSCAPE_ISLAND_SHIFT_PREFIX}expanded_offset_y_dp"

internal val LANDSCAPE_ISLAND_COLLAPSED_OFFSET_X_RANGE = -40..200
internal val LANDSCAPE_ISLAND_COLLAPSED_OFFSET_Y_RANGE = -24..32
internal val LANDSCAPE_ISLAND_EXPANDED_OFFSET_X_RANGE = -40..240
internal val LANDSCAPE_ISLAND_EXPANDED_OFFSET_Y_RANGE = -32..64

internal const val LANDSCAPE_ISLAND_COLLAPSED_OFFSET_X_DEFAULT = 10
internal const val LANDSCAPE_ISLAND_COLLAPSED_OFFSET_Y_DEFAULT = 0
internal const val LANDSCAPE_ISLAND_EXPANDED_OFFSET_X_DEFAULT = 16
internal const val LANDSCAPE_ISLAND_EXPANDED_OFFSET_Y_DEFAULT = 0

internal data class LandscapeIslandShiftSettings(
    val collapsedEnabled: Boolean = false,
    val collapsedAnchorClock: Boolean = true,
    val collapsedOffsetXDp: Int = LANDSCAPE_ISLAND_COLLAPSED_OFFSET_X_DEFAULT,
    val collapsedOffsetYDp: Int = LANDSCAPE_ISLAND_COLLAPSED_OFFSET_Y_DEFAULT,
    val expandedEnabled: Boolean = false,
    val expandedAlignWithCollapsed: Boolean = false,
    val expandedOffsetXDp: Int = LANDSCAPE_ISLAND_EXPANDED_OFFSET_X_DEFAULT,
    val expandedOffsetYDp: Int = LANDSCAPE_ISLAND_EXPANDED_OFFSET_Y_DEFAULT,
) {
    val anyEnabled: Boolean
        get() = collapsedEnabled || expandedEnabled

    fun normalized(): LandscapeIslandShiftSettings = copy(
        collapsedOffsetXDp = collapsedOffsetXDp.coerceIn(LANDSCAPE_ISLAND_COLLAPSED_OFFSET_X_RANGE),
        collapsedOffsetYDp = collapsedOffsetYDp.coerceIn(LANDSCAPE_ISLAND_COLLAPSED_OFFSET_Y_RANGE),
        expandedOffsetXDp = expandedOffsetXDp.coerceIn(LANDSCAPE_ISLAND_EXPANDED_OFFSET_X_RANGE),
        expandedOffsetYDp = expandedOffsetYDp.coerceIn(LANDSCAPE_ISLAND_EXPANDED_OFFSET_Y_RANGE),
    )
}

internal fun isLandscapeIslandShiftPreferenceKey(key: String?): Boolean =
    key == null || key.startsWith(LANDSCAPE_ISLAND_SHIFT_PREFIX)

internal fun isLandscapeIslandShiftAnyEnabled(preferences: SharedPreferences): Boolean =
    preferences.getBoolean(KEY_LANDSCAPE_ISLAND_COLLAPSED_ENABLED, false) ||
        preferences.getBoolean(KEY_LANDSCAPE_ISLAND_EXPANDED_ENABLED, false)

internal fun readLandscapeIslandShiftSettings(
    preferences: SharedPreferences,
): LandscapeIslandShiftSettings = LandscapeIslandShiftSettings(
    collapsedEnabled = preferences.getBoolean(KEY_LANDSCAPE_ISLAND_COLLAPSED_ENABLED, false),
    collapsedAnchorClock = preferences.getBoolean(KEY_LANDSCAPE_ISLAND_COLLAPSED_ANCHOR_CLOCK, true),
    collapsedOffsetXDp = preferences.getInt(
        KEY_LANDSCAPE_ISLAND_COLLAPSED_OFFSET_X_DP,
        LANDSCAPE_ISLAND_COLLAPSED_OFFSET_X_DEFAULT,
    ),
    collapsedOffsetYDp = preferences.getInt(
        KEY_LANDSCAPE_ISLAND_COLLAPSED_OFFSET_Y_DP,
        LANDSCAPE_ISLAND_COLLAPSED_OFFSET_Y_DEFAULT,
    ),
    expandedEnabled = preferences.getBoolean(KEY_LANDSCAPE_ISLAND_EXPANDED_ENABLED, false),
    expandedAlignWithCollapsed = preferences.getBoolean(
        KEY_LANDSCAPE_ISLAND_EXPANDED_ALIGN_COLLAPSED,
        false,
    ),
    expandedOffsetXDp = preferences.getInt(
        KEY_LANDSCAPE_ISLAND_EXPANDED_OFFSET_X_DP,
        LANDSCAPE_ISLAND_EXPANDED_OFFSET_X_DEFAULT,
    ),
    expandedOffsetYDp = preferences.getInt(
        KEY_LANDSCAPE_ISLAND_EXPANDED_OFFSET_Y_DP,
        LANDSCAPE_ISLAND_EXPANDED_OFFSET_Y_DEFAULT,
    ),
).normalized()

internal fun SharedPreferences.Editor.putLandscapeIslandShiftSettings(
    settings: LandscapeIslandShiftSettings,
): SharedPreferences.Editor {
    val clean = settings.normalized()
    return putBoolean(KEY_LANDSCAPE_ISLAND_COLLAPSED_ENABLED, clean.collapsedEnabled)
        .putBoolean(KEY_LANDSCAPE_ISLAND_COLLAPSED_ANCHOR_CLOCK, clean.collapsedAnchorClock)
        .putInt(KEY_LANDSCAPE_ISLAND_COLLAPSED_OFFSET_X_DP, clean.collapsedOffsetXDp)
        .putInt(KEY_LANDSCAPE_ISLAND_COLLAPSED_OFFSET_Y_DP, clean.collapsedOffsetYDp)
        .putBoolean(KEY_LANDSCAPE_ISLAND_EXPANDED_ENABLED, clean.expandedEnabled)
        .putBoolean(KEY_LANDSCAPE_ISLAND_EXPANDED_ALIGN_COLLAPSED, clean.expandedAlignWithCollapsed)
        .putInt(KEY_LANDSCAPE_ISLAND_EXPANDED_OFFSET_X_DP, clean.expandedOffsetXDp)
        .putInt(KEY_LANDSCAPE_ISLAND_EXPANDED_OFFSET_Y_DP, clean.expandedOffsetYDp)
}

internal fun completeLandscapeIslandShiftPreset(values: JSONObject) {
    fun typed(type: String, value: Any) = JSONObject().put("type", type).put("value", value)
    if (!values.has(KEY_LANDSCAPE_ISLAND_COLLAPSED_ENABLED)) {
        values.put(KEY_LANDSCAPE_ISLAND_COLLAPSED_ENABLED, typed("boolean", false))
    }
    if (!values.has(KEY_LANDSCAPE_ISLAND_COLLAPSED_ANCHOR_CLOCK)) {
        values.put(KEY_LANDSCAPE_ISLAND_COLLAPSED_ANCHOR_CLOCK, typed("boolean", true))
    }
    if (!values.has(KEY_LANDSCAPE_ISLAND_COLLAPSED_OFFSET_X_DP)) {
        values.put(
            KEY_LANDSCAPE_ISLAND_COLLAPSED_OFFSET_X_DP,
            typed("int", LANDSCAPE_ISLAND_COLLAPSED_OFFSET_X_DEFAULT),
        )
    }
    if (!values.has(KEY_LANDSCAPE_ISLAND_COLLAPSED_OFFSET_Y_DP)) {
        values.put(
            KEY_LANDSCAPE_ISLAND_COLLAPSED_OFFSET_Y_DP,
            typed("int", LANDSCAPE_ISLAND_COLLAPSED_OFFSET_Y_DEFAULT),
        )
    }
    if (!values.has(KEY_LANDSCAPE_ISLAND_EXPANDED_ENABLED)) {
        values.put(KEY_LANDSCAPE_ISLAND_EXPANDED_ENABLED, typed("boolean", false))
    }
    if (!values.has(KEY_LANDSCAPE_ISLAND_EXPANDED_ALIGN_COLLAPSED)) {
        values.put(KEY_LANDSCAPE_ISLAND_EXPANDED_ALIGN_COLLAPSED, typed("boolean", false))
    }
    if (!values.has(KEY_LANDSCAPE_ISLAND_EXPANDED_OFFSET_X_DP)) {
        values.put(
            KEY_LANDSCAPE_ISLAND_EXPANDED_OFFSET_X_DP,
            typed("int", LANDSCAPE_ISLAND_EXPANDED_OFFSET_X_DEFAULT),
        )
    }
    if (!values.has(KEY_LANDSCAPE_ISLAND_EXPANDED_OFFSET_Y_DP)) {
        values.put(
            KEY_LANDSCAPE_ISLAND_EXPANDED_OFFSET_Y_DP,
            typed("int", LANDSCAPE_ISLAND_EXPANDED_OFFSET_Y_DEFAULT),
        )
    }
}

internal class LandscapeIslandShiftSettingsStore(context: Context) {
    private val preferences =
        context.getSharedPreferences(REMOTE_PREFERENCE_GROUP, Context.MODE_PRIVATE)

    var settings: LandscapeIslandShiftSettings = readLandscapeIslandShiftSettings(preferences)
        private set

    fun reload() {
        settings = readLandscapeIslandShiftSettings(preferences)
    }

    fun update(
        service: XposedService?,
        transform: (LandscapeIslandShiftSettings) -> LandscapeIslandShiftSettings,
    ) {
        val next = transform(settings).normalized()
        settings = next
        preferences.edit().putLandscapeIslandShiftSettings(next).apply()
        syncRemote(service)
    }

    fun syncRemote(service: XposedService?) {
        runCatching {
            service?.getRemotePreferences(REMOTE_PREFERENCE_GROUP)
                ?.edit()
                ?.putLandscapeIslandShiftSettings(settings)
                ?.apply()
        }
    }
}
