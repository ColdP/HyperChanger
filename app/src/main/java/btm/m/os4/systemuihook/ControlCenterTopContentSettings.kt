// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 btm_m
package btm.m.os4.systemuihook

import android.content.Context
import android.content.SharedPreferences
import io.github.libxposed.service.XposedService
import org.json.JSONObject

internal const val KEY_CONTROL_CENTER_TOP_CONTENT_MODE = "control_center_top_content_mode"
internal const val KEY_CONTROL_CENTER_SIGNAL_ICON_STYLE = "control_center_signal_icon_style"
internal const val KEY_CONTROL_CENTER_SIGNAL_SIM1_LABEL = "control_center_signal_sim1_label"
internal const val KEY_CONTROL_CENTER_SIGNAL_SIM2_LABEL = "control_center_signal_sim2_label"
internal const val KEY_CONTROL_CENTER_SIGNAL_BATTERY_PERCENT_LEFT = "control_center_signal_battery_percent_left"
internal const val KEY_CONTROL_CENTER_SIGNAL_SHRINK_5GA_A = "control_center_signal_shrink_5ga_a"
internal const val KEY_CONTROL_CENTER_SIGNAL_5GA_A_SCALE = "control_center_signal_5ga_a_scale"
internal const val KEY_CONTROL_CENTER_SIGNAL_NETWORK_TYPE_CUSTOM = "control_center_signal_network_type_custom"
internal const val KEY_CONTROL_CENTER_SIGNAL_SIM1_NETWORK_TYPE = "control_center_signal_sim1_network_type"
internal const val KEY_CONTROL_CENTER_SIGNAL_SIM2_NETWORK_TYPE = "control_center_signal_sim2_network_type"

internal const val CONTROL_CENTER_TOP_CONTENT_DEFAULT = 0
internal const val CONTROL_CENTER_TOP_CONTENT_CLOCK = 1
internal const val CONTROL_CENTER_TOP_CONTENT_SIGNAL = 2

internal const val CONTROL_CENTER_SIGNAL_ICON_FOLLOW_STATUS_BAR = 0
internal const val CONTROL_CENTER_SIGNAL_ICON_IOS = 1
internal const val CONTROL_CENTER_SIGNAL_ICON_DOTS = 2

internal const val CONTROL_CENTER_SIGNAL_5GA_A_SCALE_MIN = -100
internal const val CONTROL_CENTER_SIGNAL_5GA_A_SCALE_MAX = 100
/** Default 5GA letter-A size relative to the surrounding network-type text. */
internal const val CONTROL_CENTER_SIGNAL_5GA_A_DEFAULT_SCALE = 0.5f
internal const val MAX_CONTROL_CENTER_NETWORK_TYPE_CHARS = 32

internal data class ControlCenterTopContentSettings(
    // 0: system default, 1: big clock above date, 2: iOS-style signal header.
    val mode: Int = CONTROL_CENTER_TOP_CONTENT_DEFAULT,
    // 0: follow status bar, 1: iOS bars, 2: iOS 10 dots.
    val signalIconStyle: Int = CONTROL_CENTER_SIGNAL_ICON_IOS,
    // Custom dual-SIM badge labels; blank falls back to "1" / "2".
    val sim1Label: String = "",
    val sim2Label: String = "",
    val simBadge: ControlCenterDualSimBadgeSettings = ControlCenterDualSimBadgeSettings(),
    // Move Control Center's independent battery percentage to the left of the battery icon.
    val batteryPercentLeft: Boolean = false,
    // Shrink the trailing "A" when the real data network type is 5GA.
    val shrink5gaA: Boolean = false,
    // Letter-A size offset in percent; 0 keeps the default shrink.
    val shrink5gaAScale: Int = 0,
    // Custom mobile network type per physical SIM slot; blank shows the real type from SystemUI showNames.
    val sim1NetworkType: String = "",
    val sim2NetworkType: String = "",
)

internal fun normalizeControlCenterTopContentMode(mode: Int): Int =
    mode.coerceIn(CONTROL_CENTER_TOP_CONTENT_DEFAULT, CONTROL_CENTER_TOP_CONTENT_SIGNAL)

internal fun normalizeControlCenterSignalIconStyle(style: Int): Int =
    style.coerceIn(CONTROL_CENTER_SIGNAL_ICON_FOLLOW_STATUS_BAR, CONTROL_CENTER_SIGNAL_ICON_DOTS)

internal fun normalizeControlCenterSimBadgeLabel(label: String): String =
    limitControlCenterSimBadgeLabel(label.replace('\n', ' ').replace('\r', ' ').trim())

internal fun normalizeControlCenterNetworkTypeCustom(text: String): String =
    text.replace('\n', ' ').replace('\r', ' ').trim().take(MAX_CONTROL_CENTER_NETWORK_TYPE_CHARS)

internal fun normalizeControlCenter5gaAScale(scale: Int): Int =
    scale.coerceIn(CONTROL_CENTER_SIGNAL_5GA_A_SCALE_MIN, CONTROL_CENTER_SIGNAL_5GA_A_SCALE_MAX)

/** Slider 0 keeps the default 5GA "A" shrink; ±100% scales that default size. */
internal fun controlCenter5gaARelativeSize(scalePercent: Int): Float {
    val percent = normalizeControlCenter5gaAScale(scalePercent)
    return (CONTROL_CENTER_SIGNAL_5GA_A_DEFAULT_SCALE * (1f + percent / 100f)).coerceAtLeast(0f)
}

internal fun normalizeControlCenterTopContentSettings(
    settings: ControlCenterTopContentSettings,
): ControlCenterTopContentSettings = settings.copy(
    mode = normalizeControlCenterTopContentMode(settings.mode),
    signalIconStyle = normalizeControlCenterSignalIconStyle(settings.signalIconStyle),
    sim1Label = normalizeControlCenterSimBadgeLabel(settings.sim1Label),
    sim2Label = normalizeControlCenterSimBadgeLabel(settings.sim2Label),
    shrink5gaAScale = normalizeControlCenter5gaAScale(settings.shrink5gaAScale),
    sim1NetworkType = normalizeControlCenterNetworkTypeCustom(settings.sim1NetworkType),
    sim2NetworkType = normalizeControlCenterNetworkTypeCustom(settings.sim2NetworkType),
)

internal fun controlCenterCustomNetworkType(slot: Int, settings: ControlCenterTopContentSettings): String = when (slot) {
    0 -> settings.sim1NetworkType
    1 -> settings.sim2NetworkType
    else -> ""
}

internal fun readControlCenterTopContentSettings(preferences: SharedPreferences): ControlCenterTopContentSettings {
    val mode = if (preferences.contains(KEY_CONTROL_CENTER_TOP_CONTENT_MODE)) {
        preferences.getInt(KEY_CONTROL_CENTER_TOP_CONTENT_MODE, CONTROL_CENTER_TOP_CONTENT_DEFAULT)
    } else if (preferences.getBoolean(KEY_CONTROL_CENTER_CLOCK_ENABLED, false)) {
        CONTROL_CENTER_TOP_CONTENT_CLOCK
    } else {
        CONTROL_CENTER_TOP_CONTENT_DEFAULT
    }
    return normalizeControlCenterTopContentSettings(
        ControlCenterTopContentSettings(
            mode = mode,
            signalIconStyle = preferences.getInt(
                KEY_CONTROL_CENTER_SIGNAL_ICON_STYLE,
                CONTROL_CENTER_SIGNAL_ICON_IOS,
            ),
            sim1Label = preferences.getString(KEY_CONTROL_CENTER_SIGNAL_SIM1_LABEL, "").orEmpty(),
            sim2Label = preferences.getString(KEY_CONTROL_CENTER_SIGNAL_SIM2_LABEL, "").orEmpty(),
            simBadge = readControlCenterDualSimBadgeSettings(preferences),
            batteryPercentLeft = preferences.getBoolean(KEY_CONTROL_CENTER_SIGNAL_BATTERY_PERCENT_LEFT, false),
            shrink5gaA = preferences.getBoolean(KEY_CONTROL_CENTER_SIGNAL_SHRINK_5GA_A, false),
            shrink5gaAScale = preferences.getInt(KEY_CONTROL_CENTER_SIGNAL_5GA_A_SCALE, 0),
            sim1NetworkType = readControlCenterSimNetworkType(preferences, KEY_CONTROL_CENTER_SIGNAL_SIM1_NETWORK_TYPE),
            sim2NetworkType = readControlCenterSimNetworkType(preferences, KEY_CONTROL_CENTER_SIGNAL_SIM2_NETWORK_TYPE),
        ),
    )
}

private fun readControlCenterSimNetworkType(preferences: SharedPreferences, key: String): String {
    if (preferences.contains(key)) return preferences.getString(key, "").orEmpty()
    return preferences.getString(KEY_CONTROL_CENTER_SIGNAL_NETWORK_TYPE_CUSTOM, "").orEmpty()
}

/** Keep presets complete and migrate legacy big-clock toggles to the dropdown mode. */
internal fun completeControlCenterTopContentPreset(values: JSONObject) {
    val mode = if (values.has(KEY_CONTROL_CENTER_TOP_CONTENT_MODE)) {
        normalizeControlCenterTopContentMode(
            values.optJSONObject(KEY_CONTROL_CENTER_TOP_CONTENT_MODE)
                ?.optInt("value", CONTROL_CENTER_TOP_CONTENT_DEFAULT)
                ?: CONTROL_CENTER_TOP_CONTENT_DEFAULT,
        )
    } else {
        val legacyClockEnabled = values.optJSONObject(KEY_CONTROL_CENTER_CLOCK_ENABLED)
            ?.optBoolean("value", false)
            ?: false
        if (legacyClockEnabled) CONTROL_CENTER_TOP_CONTENT_CLOCK else CONTROL_CENTER_TOP_CONTENT_DEFAULT
    }
    val iconStyle = normalizeControlCenterSignalIconStyle(
        values.optJSONObject(KEY_CONTROL_CENTER_SIGNAL_ICON_STYLE)
            ?.optInt("value", CONTROL_CENTER_SIGNAL_ICON_IOS)
            ?: CONTROL_CENTER_SIGNAL_ICON_IOS,
    )
    val sim1Label = normalizeControlCenterSimBadgeLabel(
        values.optJSONObject(KEY_CONTROL_CENTER_SIGNAL_SIM1_LABEL)?.optString("value").orEmpty(),
    )
    val sim2Label = normalizeControlCenterSimBadgeLabel(
        values.optJSONObject(KEY_CONTROL_CENTER_SIGNAL_SIM2_LABEL)?.optString("value").orEmpty(),
    )
    val batteryPercentLeft = values.optJSONObject(KEY_CONTROL_CENTER_SIGNAL_BATTERY_PERCENT_LEFT)
        ?.optBoolean("value", false)
        ?: false
    val shrink5gaA = values.optJSONObject(KEY_CONTROL_CENTER_SIGNAL_SHRINK_5GA_A)
        ?.optBoolean("value", false)
        ?: false
    val shrink5gaAScale = normalizeControlCenter5gaAScale(
        values.optJSONObject(KEY_CONTROL_CENTER_SIGNAL_5GA_A_SCALE)?.optInt("value", 0) ?: 0,
    )
    val legacyNetworkType = normalizeControlCenterNetworkTypeCustom(
        values.optJSONObject(KEY_CONTROL_CENTER_SIGNAL_NETWORK_TYPE_CUSTOM)?.optString("value").orEmpty(),
    )
    val sim1NetworkType = normalizeControlCenterNetworkTypeCustom(
        if (values.has(KEY_CONTROL_CENTER_SIGNAL_SIM1_NETWORK_TYPE)) {
            values.optJSONObject(KEY_CONTROL_CENTER_SIGNAL_SIM1_NETWORK_TYPE)?.optString("value").orEmpty()
        } else {
            legacyNetworkType
        },
    )
    val sim2NetworkType = normalizeControlCenterNetworkTypeCustom(
        if (values.has(KEY_CONTROL_CENTER_SIGNAL_SIM2_NETWORK_TYPE)) {
            values.optJSONObject(KEY_CONTROL_CENTER_SIGNAL_SIM2_NETWORK_TYPE)?.optString("value").orEmpty()
        } else {
            legacyNetworkType
        },
    )

    values.put(KEY_CONTROL_CENTER_TOP_CONTENT_MODE, JSONObject().put("type", "int").put("value", mode))
    values.put(
        KEY_CONTROL_CENTER_CLOCK_ENABLED,
        JSONObject().put("type", "boolean").put("value", mode == CONTROL_CENTER_TOP_CONTENT_CLOCK),
    )
    values.put(KEY_CONTROL_CENTER_SIGNAL_ICON_STYLE, JSONObject().put("type", "int").put("value", iconStyle))
    values.put(KEY_CONTROL_CENTER_SIGNAL_SIM1_LABEL, JSONObject().put("type", "string").put("value", sim1Label))
    values.put(KEY_CONTROL_CENTER_SIGNAL_SIM2_LABEL, JSONObject().put("type", "string").put("value", sim2Label))
    completeControlCenterDualSimBadgePreset(values)
    values.put(
        KEY_CONTROL_CENTER_SIGNAL_BATTERY_PERCENT_LEFT,
        JSONObject().put("type", "boolean").put("value", batteryPercentLeft),
    )
    values.put(KEY_CONTROL_CENTER_SIGNAL_SHRINK_5GA_A, JSONObject().put("type", "boolean").put("value", shrink5gaA))
    values.put(KEY_CONTROL_CENTER_SIGNAL_5GA_A_SCALE, JSONObject().put("type", "int").put("value", shrink5gaAScale))
    values.remove(KEY_CONTROL_CENTER_SIGNAL_NETWORK_TYPE_CUSTOM)
    values.put(
        KEY_CONTROL_CENTER_SIGNAL_SIM1_NETWORK_TYPE,
        JSONObject().put("type", "string").put("value", sim1NetworkType),
    )
    values.put(
        KEY_CONTROL_CENTER_SIGNAL_SIM2_NETWORK_TYPE,
        JSONObject().put("type", "string").put("value", sim2NetworkType),
    )
}

/** Kept outside HookSettings, including offline edits and remote synchronization. */
internal class ControlCenterTopContentSettingsStore(context: Context) {
    private val local = context.getSharedPreferences(REMOTE_PREFERENCE_GROUP, Context.MODE_PRIVATE)
    var settings: ControlCenterTopContentSettings = readControlCenterTopContentSettings(local)
        private set

    fun syncRemote(service: XposedService) {
        settings = readControlCenterTopContentSettings(local)
        write(local, settings)
        write(service.getRemotePreferences(REMOTE_PREFERENCE_GROUP), settings)
    }

    fun update(
        service: XposedService?,
        transform: (ControlCenterTopContentSettings) -> ControlCenterTopContentSettings,
    ) {
        settings = normalizeControlCenterTopContentSettings(transform(settings))
        write(local, settings)
        service?.getRemotePreferences(REMOTE_PREFERENCE_GROUP)?.let { write(it, settings) }
    }

    private fun write(preferences: SharedPreferences, value: ControlCenterTopContentSettings) {
        val editor = preferences.edit()
            .putInt(KEY_CONTROL_CENTER_TOP_CONTENT_MODE, value.mode)
            .putBoolean(KEY_CONTROL_CENTER_CLOCK_ENABLED, value.mode == CONTROL_CENTER_TOP_CONTENT_CLOCK)
            .putInt(KEY_CONTROL_CENTER_SIGNAL_ICON_STYLE, value.signalIconStyle)
            .putString(KEY_CONTROL_CENTER_SIGNAL_SIM1_LABEL, value.sim1Label)
            .putString(KEY_CONTROL_CENTER_SIGNAL_SIM2_LABEL, value.sim2Label)
            .putBoolean(KEY_CONTROL_CENTER_SIGNAL_BATTERY_PERCENT_LEFT, value.batteryPercentLeft)
            .putBoolean(KEY_CONTROL_CENTER_SIGNAL_SHRINK_5GA_A, value.shrink5gaA)
            .putInt(KEY_CONTROL_CENTER_SIGNAL_5GA_A_SCALE, value.shrink5gaAScale)
            .putString(KEY_CONTROL_CENTER_SIGNAL_SIM1_NETWORK_TYPE, value.sim1NetworkType)
            .putString(KEY_CONTROL_CENTER_SIGNAL_SIM2_NETWORK_TYPE, value.sim2NetworkType)
            .remove(KEY_CONTROL_CENTER_SIGNAL_NETWORK_TYPE_CUSTOM)
        value.simBadge.writeTo(editor).apply()
    }
}
