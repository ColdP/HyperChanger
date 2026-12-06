// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.os4.systemuihook

import android.content.Context
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.ui.graphics.vector.ImageVector
import btm.m.liquidglass.hook.ExtractedNavIcons
import btm.m.liquidglass.hook.MaterialRoundedPlayerIcons
import btm.m.liquidglass.hook.appleMusicTabIcon
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Add
import top.yukonga.miuix.kmp.icon.symbol.AddCircle
import top.yukonga.miuix.kmp.icon.symbol.AppSettings
import top.yukonga.miuix.kmp.icon.symbol.BurstShot
import top.yukonga.miuix.kmp.icon.symbol.CallOutMenu
import top.yukonga.miuix.kmp.icon.symbol.Camera2
import top.yukonga.miuix.kmp.icon.symbol.ChevronBackward
import top.yukonga.miuix.kmp.icon.symbol.ChevronForward
import top.yukonga.miuix.kmp.icon.symbol.Close1
import top.yukonga.miuix.kmp.icon.symbol.Contacts
import top.yukonga.miuix.kmp.icon.symbol.ControlCenter
import top.yukonga.miuix.kmp.icon.symbol.Delete
import top.yukonga.miuix.kmp.icon.symbol.Download
import top.yukonga.miuix.kmp.icon.symbol.GridView
import top.yukonga.miuix.kmp.icon.symbol.Hd
import top.yukonga.miuix.kmp.icon.symbol.HomeScreen
import top.yukonga.miuix.kmp.icon.symbol.Import
import top.yukonga.miuix.kmp.icon.symbol.ListView
import top.yukonga.miuix.kmp.icon.symbol.LockScreen
import top.yukonga.miuix.kmp.icon.symbol.Messages
import top.yukonga.miuix.kmp.icon.symbol.More
import top.yukonga.miuix.kmp.icon.symbol.MoreCircle
import top.yukonga.miuix.kmp.icon.symbol.MoreSettings
import top.yukonga.miuix.kmp.icon.symbol.MyDevice
import top.yukonga.miuix.kmp.icon.symbol.NotificationsStatusBar
import top.yukonga.miuix.kmp.icon.symbol.Ok
import top.yukonga.miuix.kmp.icon.symbol.PhoneBackupRestore
import top.yukonga.miuix.kmp.icon.symbol.Play
import top.yukonga.miuix.kmp.icon.symbol.RearScreen
import top.yukonga.miuix.kmp.icon.symbol.Refresh
import top.yukonga.miuix.kmp.icon.symbol.Search
import top.yukonga.miuix.kmp.icon.symbol.SelectAll
import top.yukonga.miuix.kmp.icon.symbol.Settings
import top.yukonga.miuix.kmp.icon.symbol.SuperXiaoai
import top.yukonga.miuix.kmp.icon.symbol.ThemeCategories
import top.yukonga.miuix.kmp.icon.symbol.Update
import top.yukonga.miuix.kmp.symbol.VariableSymbol

internal enum class IconCatalogSource { SVG, Vector, MIUIX, Material }

internal sealed class CatalogIconEntry(val name: String, val source: IconCatalogSource) {
    class Svg(path: String) : CatalogIconEntry(path, IconCatalogSource.SVG)
    class Resource(name: String, val id: Int) : CatalogIconEntry(name, IconCatalogSource.Vector)
    class Symbol(name: String, val symbol: VariableSymbol) : CatalogIconEntry(name, IconCatalogSource.MIUIX)
    class Vector(name: String, val vector: ImageVector, source: IconCatalogSource) : CatalogIconEntry(name, source)
}

internal fun builtInIcons(context: Context): List<CatalogIconEntry> = buildList {
    // Keep references explicit so the same resources and icon extensions work in minified builds.
    add(CatalogIconEntry.Svg("close_round.svg"))
    add(CatalogIconEntry.Svg("mobile_3_bold.svg"))
    vectorDrawables.forEach { id ->
        add(CatalogIconEntry.Resource(context.resources.getResourceEntryName(id), id))
    }
    add(CatalogIconEntry.Vector("WeiboDiscover", ExtractedNavIcons.WeiboDiscover, IconCatalogSource.Vector))
    add(CatalogIconEntry.Vector("WeiboHome", ExtractedNavIcons.WeiboHome, IconCatalogSource.Vector))
    add(CatalogIconEntry.Vector("WeiboMessages", ExtractedNavIcons.WeiboMessages, IconCatalogSource.Vector))
    add(CatalogIconEntry.Vector("WeiboProfile", ExtractedNavIcons.WeiboProfile, IconCatalogSource.Vector))
    repeat(5) { index ->
        val vector = appleMusicTabIcon(index)
        add(CatalogIconEntry.Vector(vector.name, vector, IconCatalogSource.Vector))
    }
    add(CatalogIconEntry.Symbol("Symbol.Add", MiuixIcons.Symbol.Add))
    add(CatalogIconEntry.Symbol("Symbol.AddCircle", MiuixIcons.Symbol.AddCircle))
    add(CatalogIconEntry.Symbol("Symbol.AppSettings", MiuixIcons.Symbol.AppSettings))
    add(CatalogIconEntry.Symbol("Symbol.BurstShot", MiuixIcons.Symbol.BurstShot))
    add(CatalogIconEntry.Symbol("Symbol.CallOutMenu", MiuixIcons.Symbol.CallOutMenu))
    add(CatalogIconEntry.Symbol("Symbol.Camera2", MiuixIcons.Symbol.Camera2))
    add(CatalogIconEntry.Symbol("Symbol.Check", MiuixIcons.Symbol.Check))
    add(CatalogIconEntry.Symbol("Symbol.ChevronBackward", MiuixIcons.Symbol.ChevronBackward))
    add(CatalogIconEntry.Symbol("Symbol.ChevronForward", MiuixIcons.Symbol.ChevronForward))
    add(CatalogIconEntry.Symbol("Symbol.Close1", MiuixIcons.Symbol.Close1))
    add(CatalogIconEntry.Symbol("Symbol.Contacts", MiuixIcons.Symbol.Contacts))
    add(CatalogIconEntry.Symbol("Symbol.ControlCenter", MiuixIcons.Symbol.ControlCenter))
    add(CatalogIconEntry.Symbol("Symbol.Delete", MiuixIcons.Symbol.Delete))
    add(CatalogIconEntry.Symbol("Symbol.Download", MiuixIcons.Symbol.Download))
    add(CatalogIconEntry.Symbol("Symbol.GridView", MiuixIcons.Symbol.GridView))
    add(CatalogIconEntry.Symbol("Symbol.Hd", MiuixIcons.Symbol.Hd))
    add(CatalogIconEntry.Symbol("Symbol.HomeScreen", MiuixIcons.Symbol.HomeScreen))
    add(CatalogIconEntry.Symbol("Symbol.Import", MiuixIcons.Symbol.Import))
    add(CatalogIconEntry.Symbol("Symbol.ListView", MiuixIcons.Symbol.ListView))
    add(CatalogIconEntry.Symbol("Symbol.LockScreen", MiuixIcons.Symbol.LockScreen))
    add(CatalogIconEntry.Symbol("Symbol.Messages", MiuixIcons.Symbol.Messages))
    add(CatalogIconEntry.Symbol("Symbol.More", MiuixIcons.Symbol.More))
    add(CatalogIconEntry.Symbol("Symbol.MoreCircle", MiuixIcons.Symbol.MoreCircle))
    add(CatalogIconEntry.Symbol("Symbol.MoreSettings", MiuixIcons.Symbol.MoreSettings))
    add(CatalogIconEntry.Symbol("Symbol.MyDevice", MiuixIcons.Symbol.MyDevice))
    add(CatalogIconEntry.Symbol("Symbol.NotificationsStatusBar", MiuixIcons.Symbol.NotificationsStatusBar))
    add(CatalogIconEntry.Symbol("Symbol.Ok", MiuixIcons.Symbol.Ok))
    add(CatalogIconEntry.Symbol("Symbol.PhoneBackupRestore", MiuixIcons.Symbol.PhoneBackupRestore))
    add(CatalogIconEntry.Symbol("Symbol.Play", MiuixIcons.Symbol.Play))
    add(CatalogIconEntry.Symbol("Symbol.RearScreen", MiuixIcons.Symbol.RearScreen))
    add(CatalogIconEntry.Symbol("Symbol.Refresh", MiuixIcons.Symbol.Refresh))
    add(CatalogIconEntry.Symbol("Symbol.Search", MiuixIcons.Symbol.Search))
    add(CatalogIconEntry.Symbol("Symbol.SelectAll", MiuixIcons.Symbol.SelectAll))
    add(CatalogIconEntry.Symbol("Symbol.Settings", MiuixIcons.Symbol.Settings))
    add(CatalogIconEntry.Symbol("Symbol.SuperXiaoai", MiuixIcons.Symbol.SuperXiaoai))
    add(CatalogIconEntry.Symbol("Symbol.ThemeCategories", MiuixIcons.Symbol.ThemeCategories))
    add(CatalogIconEntry.Symbol("Symbol.Update", MiuixIcons.Symbol.Update))
    add(CatalogIconEntry.Vector("Filled.Share", Icons.Filled.Share, IconCatalogSource.Material))
    add(CatalogIconEntry.Vector("Rounded.Add", Icons.Rounded.Add, IconCatalogSource.Material))
    add(CatalogIconEntry.Vector("Rounded.Apps", Icons.Rounded.Apps, IconCatalogSource.Material))
    add(CatalogIconEntry.Vector("Rounded.Check", Icons.Rounded.Check, IconCatalogSource.Material))
    add(CatalogIconEntry.Vector("Rounded.Close", Icons.Rounded.Close, IconCatalogSource.Material))
    add(CatalogIconEntry.Vector("Rounded.ContentCopy", Icons.Rounded.ContentCopy, IconCatalogSource.Material))
    add(CatalogIconEntry.Vector("Rounded.Image", Icons.Rounded.Image, IconCatalogSource.Material))
    add(CatalogIconEntry.Vector("Rounded.OpenInNew", Icons.Rounded.OpenInNew, IconCatalogSource.Material))
    add(CatalogIconEntry.Vector("Rounded.Palette", Icons.Rounded.Palette, IconCatalogSource.Material))
    add(CatalogIconEntry.Vector("Rounded.Refresh", Icons.Rounded.Refresh, IconCatalogSource.Material))
    add(CatalogIconEntry.Vector("Rounded.Sync", Icons.Rounded.Sync, IconCatalogSource.Material))
    add(CatalogIconEntry.Vector("RoundedPlayer.Play", MaterialRoundedPlayerIcons.Play, IconCatalogSource.Material))
    add(CatalogIconEntry.Vector("RoundedPlayer.Pause", MaterialRoundedPlayerIcons.Pause, IconCatalogSource.Material))
    add(CatalogIconEntry.Vector("RoundedPlayer.SkipNext", MaterialRoundedPlayerIcons.SkipNext, IconCatalogSource.Material))
    add(CatalogIconEntry.Vector("RoundedPlayer.SkipPrevious", MaterialRoundedPlayerIcons.SkipPrevious, IconCatalogSource.Material))
}.sortedWith(compareBy({ it.source.ordinal }, { it.name.lowercase() }))

private val vectorDrawables = intArrayOf(
    R.drawable.device3_coloros_battery,
    R.drawable.device3_coloros_camera,
    R.drawable.device3_coloros_cpu,
    R.drawable.device3_coloros_phone,
    R.drawable.device3_coloros_ram,
    R.drawable.device3_coloros_resolution,
    R.drawable.device3_coloros_screen,
    R.drawable.github_ic_copilot_24,
    R.drawable.github_ic_home_24,
    R.drawable.github_ic_home_fill_24,
    R.drawable.github_ic_inbox_24,
    R.drawable.github_ic_inbox_fill_24,
    R.drawable.github_ic_telescope_24,
    R.drawable.github_ic_telescope_fill_24,
    R.drawable.github_octicons_mark,
    R.drawable.hc_cc_preview_airplane,
    R.drawable.hc_cc_preview_aisubtitles,
    R.drawable.hc_cc_preview_aitranslate,
    R.drawable.hc_cc_preview_autobrightness,
    R.drawable.hc_cc_preview_batterysaver,
    R.drawable.hc_cc_preview_bt,
    R.drawable.hc_cc_preview_carsickness,
    R.drawable.hc_cc_preview_carwith,
    R.drawable.hc_cc_preview_data,
    R.drawable.hc_cc_preview_dolbyatomssound,
    R.drawable.hc_cc_preview_flashlight,
    R.drawable.hc_cc_preview_freeformhang,
    R.drawable.hc_cc_preview_gps,
    R.drawable.hc_cc_preview_hotspot,
    R.drawable.hc_cc_preview_invisible,
    R.drawable.hc_cc_preview_location,
    R.drawable.hc_cc_preview_media,
    R.drawable.hc_cc_preview_milinkcast,
    R.drawable.hc_cc_preview_misharetile,
    R.drawable.hc_cc_preview_mute,
    R.drawable.hc_cc_preview_nfc,
    R.drawable.hc_cc_preview_night,
    R.drawable.hc_cc_preview_papermode,
    R.drawable.hc_cc_preview_performance,
    R.drawable.hc_cc_preview_quietmode,
    R.drawable.hc_cc_preview_rotation,
    R.drawable.hc_cc_preview_scanner,
    R.drawable.hc_cc_preview_screenlock,
    R.drawable.hc_cc_preview_screenrecordertile,
    R.drawable.hc_cc_preview_screenshot,
    R.drawable.hc_cc_preview_search,
    R.drawable.hc_cc_preview_settings,
    R.drawable.hc_cc_preview_superpower,
    R.drawable.hc_cc_preview_sync,
    R.drawable.hc_cc_preview_taskmanager,
    R.drawable.hc_cc_preview_vibrate,
    R.drawable.hc_cc_preview_voicetrans,
    R.drawable.hc_cc_preview_wirelesspower,
    R.drawable.hc_cc_preview_wlan,
    R.drawable.ic_audio_logo_dolby,
    R.drawable.ic_audio_logo_harman,
    R.drawable.ic_audio_logo_xiaomi,
    R.drawable.ic_close_notification,
    R.drawable.ic_close_round,
    R.drawable.ic_control_center_5g_black,
    R.drawable.ic_control_center_5g_regular,
    R.drawable.ic_control_center_5g_semibold,
    R.drawable.ic_control_center_5g_signal,
    R.drawable.ic_control_center_google,
    R.drawable.ic_cpu_vendor_amd,
    R.drawable.ic_cpu_vendor_apple,
    R.drawable.ic_cpu_vendor_intel,
    R.drawable.ic_cpu_vendor_mediatek,
    R.drawable.ic_cpu_vendor_nvidia,
    R.drawable.ic_cpu_vendor_xring,
    R.drawable.ic_island_call_recording,
    R.drawable.ic_island_call_recording_dark,
    R.drawable.ic_lockscreen_media_lyrics_off_normal,
    R.drawable.ic_lockscreen_media_lyrics_off_pressed,
    R.drawable.ic_lockscreen_media_lyrics_on_normal,
    R.drawable.ic_lockscreen_media_lyrics_on_pressed,
    R.drawable.ic_media_notification_next,
    R.drawable.ic_media_notification_pause,
    R.drawable.ic_media_notification_play,
    R.drawable.ic_media_notification_previous,
    R.drawable.ic_mobile_3_bold,
    R.drawable.ic_oobe_question,
    R.drawable.ic_widget_alarm,
    R.drawable.ic_widget_battery_bolt,
    R.drawable.ic_widget_bluetooth,
    R.drawable.ic_widget_countdown,
    R.drawable.ic_widget_flashlight,
    R.drawable.ic_widget_memo,
    R.drawable.ic_widget_pressure,
    R.drawable.ic_widget_rain,
    R.drawable.ic_widget_sleep,
    R.drawable.ic_widget_sound_ring,
    R.drawable.ic_widget_sound_silent,
    R.drawable.ic_widget_sound_vibrate,
    R.drawable.ic_widget_steps,
    R.drawable.ic_widget_sunrise,
    R.drawable.ic_widget_sunset,
    R.drawable.ic_widget_thermometer,
    R.drawable.ic_widget_uv,
    R.drawable.ic_widget_weather_preview,
    R.drawable.ic_widget_world_clock,
    R.drawable.lsposed_status_error,
    R.drawable.lsposed_status_success,
    R.drawable.pinterest_nav_ic_notifs_minors_nonpds,
    R.drawable.pinterest_nav_ic_notifs_selected_minors_nonpds,
    R.drawable.pinterest_nav_ic_plus_create_nonpds,
    R.drawable.pinterest_nav_ic_plus_create_unselected_nonpds,
    R.drawable.pinterest_nav_ic_speech_ellipsis_nonpds,
    R.drawable.pinterest_nav_ic_speech_ellipsis_selected_nonpds,
    R.drawable.pinterest_nav_ic_vr_bell_fill_gestalt,
    R.drawable.pinterest_nav_ic_vr_bell_gestalt,
    R.drawable.pinterest_nav_ic_vr_home_fill_gestalt,
    R.drawable.pinterest_nav_ic_vr_home_gestalt,
    R.drawable.pinterest_nav_ic_vr_magnifying_glass_fill_gestalt,
    R.drawable.pinterest_nav_ic_vr_magnifying_glass_gestalt,
    R.drawable.pinterest_nav_ic_vr_person_fill_gestalt,
    R.drawable.pinterest_nav_ic_vr_person_gestalt,
    R.drawable.pinterest_nav_ic_vr_plus_gestalt,
    R.drawable.pinterest_nav_ic_vr_speech_ellipsis_fill_gestalt,
    R.drawable.pinterest_nav_ic_vr_speech_ellipsis_gestalt,
    R.drawable.pinterest_nav_tab_bar_home_icon,
    R.drawable.pinterest_nav_tab_bar_home_icon_selected,
    R.drawable.pinterest_nav_tab_bar_profile,
    R.drawable.pinterest_nav_tab_bar_profile_selected,
    R.drawable.pinterest_nav_tab_bar_search,
    R.drawable.pinterest_nav_tab_bar_search_selected,
    R.drawable.reddit_nav_icon_add,
    R.drawable.reddit_nav_icon_add_fill,
    R.drawable.reddit_nav_icon_answers_24,
    R.drawable.reddit_nav_icon_answers_24_fill,
    R.drawable.reddit_nav_icon_communities_24,
    R.drawable.reddit_nav_icon_communities_24_fill,
    R.drawable.reddit_nav_icon_game_controller_24,
    R.drawable.reddit_nav_icon_game_controller_24_fill,
    R.drawable.reddit_nav_icon_home_24,
    R.drawable.reddit_nav_icon_home_24_fill,
    R.drawable.reddit_nav_icon_notifications_24,
    R.drawable.reddit_nav_icon_notifications_24_fill,
    R.drawable.reddit_nav_icon_profile,
    R.drawable.reddit_nav_icon_profile_fill,
    R.drawable.wechat_nav_chats_normal,
    R.drawable.wechat_nav_chats_selected,
    R.drawable.wechat_nav_contacts_normal,
    R.drawable.wechat_nav_contacts_selected,
    R.drawable.wechat_nav_discover_normal,
    R.drawable.wechat_nav_discover_selected,
    R.drawable.wechat_nav_me_normal,
    R.drawable.wechat_nav_me_selected,
    R.drawable.x_nav_chat,
    R.drawable.x_nav_chat_stroke,
    R.drawable.x_nav_communities,
    R.drawable.x_nav_communities_stroke,
    R.drawable.x_nav_grok_icon,
    R.drawable.x_nav_grok_icon_filled,
    R.drawable.x_nav_home,
    R.drawable.x_nav_home_stroke,
    R.drawable.x_nav_notifications,
    R.drawable.x_nav_notifications_stroke,
    R.drawable.x_nav_search,
    R.drawable.x_nav_search_stroke,
    R.drawable.x_nav_spaces,
    R.drawable.x_nav_spaces_stroke,
    R.drawable.xhs_nav_red_view_add,
    R.drawable.xhs_nav_red_view_home,
    R.drawable.xhs_nav_red_view_home_f,
    R.drawable.xhs_nav_red_view_me,
    R.drawable.xhs_nav_red_view_me_f,
    R.drawable.xhs_nav_red_view_message_b,
    R.drawable.xhs_nav_red_view_new_post_v2,
    R.drawable.xhs_nav_red_view_store,
    R.drawable.xhs_nav_red_view_store_f,
)
