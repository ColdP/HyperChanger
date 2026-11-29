// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 btm_m
package btm.m.os4.systemuihook

import android.content.Context
import android.content.SharedPreferences
import io.github.libxposed.service.XposedService
import org.json.JSONObject

internal const val KEY_STATUS_BAR_LEFT_ICONS_ENABLED = "status_bar_left_icons_enabled"
internal const val KEY_STATUS_BAR_LEFT_ICONS_SLOTS = "status_bar_left_icons_slots_v1"

internal data class StatusBarLeftIconOption(
    val slot: String,
    val titleKey: String,
    val titleFallback: String,
    val summaryKey: String,
    val summaryFallback: String,
)

internal object StatusBarLeftIconCatalog {
    /**
     * Curated HyperOS 4 status bar icon slots verified from `MiuiPhoneStatusBarPolicy` and
     * `MiuiIconManagerUtils`. Order here determines the checklist order in the settings page.
     */
    val options: List<StatusBarLeftIconOption> = listOf(
        StatusBarLeftIconOption(
            slot = "zen",
            titleKey = "sb_left_icon_zen",
            titleFallback = "专注 / 勿扰模式",
            summaryKey = "sb_left_icon_zen_desc",
            summaryFallback = "开启专注或勿扰模式时，将模式图标显示在状态栏时钟右侧",
        ),
        StatusBarLeftIconOption(
            slot = "alarm_clock",
            titleKey = "sb_left_icon_alarm",
            titleFallback = "闹钟",
            summaryKey = "sb_left_icon_alarm_desc",
            summaryFallback = "将闹钟图标移至状态栏时钟右侧",
        ),
        StatusBarLeftIconOption(
            slot = "mute",
            titleKey = "sb_left_icon_mute",
            titleFallback = "静音 / 声音情景",
            summaryKey = "sb_left_icon_mute_desc",
            summaryFallback = "静音或振动时在时钟右侧显示声音状态图标",
        ),
        StatusBarLeftIconOption(
            slot = "network_speed",
            titleKey = "sb_left_icon_net_speed",
            titleFallback = "实时网速",
            summaryKey = "sb_left_icon_net_speed_desc",
            summaryFallback = "将实时网速移至状态栏时钟右侧",
        ),
        StatusBarLeftIconOption(
            slot = "location",
            titleKey = "sb_left_icon_location",
            titleFallback = "定位服务",
            summaryKey = "sb_left_icon_location_desc",
            summaryFallback = "应用使用定位时在时钟右侧显示定位图标",
        ),
        StatusBarLeftIconOption(
            slot = "bluetooth",
            titleKey = "sb_left_icon_bluetooth",
            titleFallback = "蓝牙",
            summaryKey = "sb_left_icon_bluetooth_desc",
            summaryFallback = "将蓝牙图标移至状态栏时钟右侧",
        ),
        StatusBarLeftIconOption(
            slot = "bluetooth_handsfree_battery",
            titleKey = "sb_left_icon_bt_battery",
            titleFallback = "蓝牙设备电量",
            summaryKey = "sb_left_icon_bt_battery_desc",
            summaryFallback = "连接蓝牙音频设备时在时钟右侧显示电量图标",
        ),
        StatusBarLeftIconOption(
            slot = "hotspot",
            titleKey = "sb_left_icon_hotspot",
            titleFallback = "个人热点",
            summaryKey = "sb_left_icon_hotspot_desc",
            summaryFallback = "将热点图标移至状态栏时钟右侧",
        ),
        StatusBarLeftIconOption(
            slot = "vpn",
            titleKey = "sb_left_icon_vpn",
            titleFallback = "VPN",
            summaryKey = "sb_left_icon_vpn_desc",
            summaryFallback = "将 VPN 图标移至状态栏时钟右侧",
        ),
        StatusBarLeftIconOption(
            slot = "nfc",
            titleKey = "sb_left_icon_nfc",
            titleFallback = "NFC",
            summaryKey = "sb_left_icon_nfc_desc",
            summaryFallback = "开启 NFC 时在时钟右侧显示 NFC 图标",
        ),
        StatusBarLeftIconOption(
            slot = "headset",
            titleKey = "sb_left_icon_headset",
            titleFallback = "耳机",
            summaryKey = "sb_left_icon_headset_desc",
            summaryFallback = "连接耳机时在时钟右侧显示耳机图标",
        ),
        StatusBarLeftIconOption(
            slot = "rotate",
            titleKey = "sb_left_icon_rotate",
            titleFallback = "方向锁定",
            summaryKey = "sb_left_icon_rotate_desc",
            summaryFallback = "锁定屏幕方向时在时钟右侧显示图标",
        ),
        StatusBarLeftIconOption(
            slot = "cast",
            titleKey = "sb_left_icon_cast",
            titleFallback = "投屏",
            summaryKey = "sb_left_icon_cast_desc",
            summaryFallback = "无线投屏时在时钟右侧显示投屏图标",
        ),
        StatusBarLeftIconOption(
            slot = "managed_profile",
            titleKey = "sb_left_icon_managed_profile",
            titleFallback = "工作资料",
            summaryKey = "sb_left_icon_managed_profile_desc",
            summaryFallback = "使用工作资料应用时在时钟右侧显示图标",
        ),
    )

    val validSlots: Set<String> = options.mapTo(LinkedHashSet()) { it.slot }

    fun encodeSlots(slots: Set<String>): String =
        options.map { it.slot }.filter { it in slots }.joinToString(",")

    fun decodeSlots(raw: String?): Set<String> {
        if (raw.isNullOrBlank()) return emptySet()
        return raw.split(',')
            .map { it.trim() }
            .filter { it in validSlots }
            .toCollection(LinkedHashSet())
    }
}

data class StatusBarLeftIconsSettings(
    val enabled: Boolean = false,
    val slots: Set<String> = setOf("zen"),
    val layout: StatusBarLeftIconLayoutSettings = StatusBarLeftIconLayoutSettings(),
) {
    val activeSlots: Set<String>
        get() = if (enabled) slots else emptySet()
}

internal fun readStatusBarLeftIconsSettings(preferences: SharedPreferences): StatusBarLeftIconsSettings {
    val layout = readStatusBarLeftIconLayout(preferences)
    val hasNewEnabled = preferences.contains(KEY_STATUS_BAR_LEFT_ICONS_ENABLED)
    val hasNewSlots = preferences.contains(KEY_STATUS_BAR_LEFT_ICONS_SLOTS)
    if (!hasNewEnabled && !hasNewSlots) {
        // Seamless fallback for any legacy 4-bit mask written by earlier versions.
        val legacyMask = preferences.getInt(KEY_STATUS_BAR_ICONS_LEFT_MASK, 0).coerceIn(0, 15)
        if (legacyMask != 0) {
            val migrated = linkedSetOf<String>()
            if (legacyMask and 1 != 0) migrated += "network_speed"
            if (legacyMask and 2 != 0) migrated += "alarm_clock"
            if (legacyMask and 4 != 0) migrated += "mute"
            if (legacyMask and 8 != 0) migrated += "zen"
            return StatusBarLeftIconsSettings(enabled = true, slots = migrated, layout = layout)
        }
        return StatusBarLeftIconsSettings(layout = layout)
    }
    val enabled = preferences.getBoolean(KEY_STATUS_BAR_LEFT_ICONS_ENABLED, false)
    val raw = preferences.getString(KEY_STATUS_BAR_LEFT_ICONS_SLOTS, null)
    val slots = if (raw == null) setOf("zen") else StatusBarLeftIconCatalog.decodeSlots(raw)
    return StatusBarLeftIconsSettings(enabled = enabled, slots = slots, layout = layout)
}

internal fun completeStatusBarLeftIconsPreset(values: JSONObject) {
    completeStatusBarLeftIconLayoutPreset(values)
    if (!values.has(KEY_STATUS_BAR_LEFT_ICONS_ENABLED)) {
        values.put(KEY_STATUS_BAR_LEFT_ICONS_ENABLED, JSONObject().put("type", "boolean").put("value", false))
    }
    if (!values.has(KEY_STATUS_BAR_LEFT_ICONS_SLOTS)) {
        values.put(KEY_STATUS_BAR_LEFT_ICONS_SLOTS, JSONObject().put("type", "string").put("value", "zen"))
    }
}

class StatusBarLeftIconsSettingsStore(context: Context) {
    private val local = context.getSharedPreferences(REMOTE_PREFERENCE_GROUP, Context.MODE_PRIVATE)
    var settings: StatusBarLeftIconsSettings = readStatusBarLeftIconsSettings(local)
        private set

    fun syncRemote(service: XposedService) {
        settings = readStatusBarLeftIconsSettings(local)
        write(service.getRemotePreferences(REMOTE_PREFERENCE_GROUP), settings)
    }

    fun update(
        service: XposedService?,
        transform: (StatusBarLeftIconsSettings) -> StatusBarLeftIconsSettings,
    ) {
        val next = transform(settings)
        val normalizedSlots = next.slots.filterTo(LinkedHashSet()) { it in StatusBarLeftIconCatalog.validSlots }
        settings = next.copy(slots = normalizedSlots)
        write(local, settings)
        service?.getRemotePreferences(REMOTE_PREFERENCE_GROUP)?.let { write(it, settings) }
    }

    private fun write(preferences: SharedPreferences, value: StatusBarLeftIconsSettings) {
        preferences.edit()
            .putBoolean(KEY_STATUS_BAR_LEFT_ICONS_ENABLED, value.enabled)
            .putString(KEY_STATUS_BAR_LEFT_ICONS_SLOTS, StatusBarLeftIconCatalog.encodeSlots(value.slots))
            .putStatusBarLeftIconLayout(value.layout)
            .apply()
    }
}
