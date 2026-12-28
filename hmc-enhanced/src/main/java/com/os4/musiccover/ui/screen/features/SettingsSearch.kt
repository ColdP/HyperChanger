// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 Lewewe (HyperMusicCover-Enhanced, https://github.com/Lewewe/HyperMusicCover-Enhanced)
package com.os4.musiccover.ui.screen.features

import android.app.Activity
import top.yukonga.miuix.kmp.symbol.toImageVector
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import com.os4.musiccover.ui.component.cardColors
import com.os4.musiccover.ui.component.cardGlass
import com.os4.musiccover.ui.util.appBackground
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Search
import top.yukonga.miuix.kmp.icon.symbol.Close1
import top.yukonga.miuix.kmp.theme.MiuixTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.os4.musiccover.CoverActivity
import com.os4.musiccover.ExtrasActivity
import com.os4.musiccover.FlipActivity
import com.os4.musiccover.GlassActivity
import com.os4.musiccover.MediaCardActivity
import com.os4.musiccover.MiniPlayerActivity
import com.os4.musiccover.R
import com.os4.musiccover.TabletActivity
import com.os4.musiccover.TweaksActivity
import com.os4.musiccover.ui.component.GlassPanel
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.basic.BasicComponent

/** The sub-page tab a search result asked for. */
internal const val EXTRA_TAB = "tab"

@Composable
internal fun initialTab(): Int = (LocalContext.current as? Activity)?.intent?.getIntExtra(EXTRA_TAB, 0) ?: 0

/** A page and the settings on it. [target] null is the Settings tab of the main screen. */
private class SearchPage(val target: Class<*>?, val tab: Int, val path: List<Int>, val items: List<Int>)

// Add a new setting here as well, or the search does not find it.
private val PAGES = listOf(
    SearchPage(MiniPlayerActivity::class.java, 0, listOf(R.string.features_mini_title, R.string.mini_general_section),
        listOf(R.string.mini_enabled, R.string.mini_style, R.string.mini_coloros_full_size, R.string.mini_coloros_foot_blur,
            R.string.mini_custom_row_size, R.string.mini_widen, R.string.mini_list_without_player, R.string.mini_note_text_scroll,
            R.string.mini_status_at_date, R.string.islands_background_blur)),
    SearchPage(MiniPlayerActivity::class.java, 1, listOf(R.string.features_mini_title, R.string.mini_notifications_section),
        listOf(R.string.mini_allow_bottom_stack, R.string.mini_pill_only_notifications, R.string.mini_notification_compact,
            R.string.mini_notification_size, R.string.mini_notification_drop)),
    SearchPage(CoverActivity::class.java, 0, listOf(R.string.features_cover_title, R.string.cover_section),
        listOf(R.string.lock_cover, R.string.cover_style, R.string.cover_full_blur, R.string.cover_bias,
            R.string.cover_hide_player_background, R.string.cover_on_tap, R.string.cover_wallpaper_dim,
            R.string.mini_media_collapsed, R.string.cover_flip, R.string.cover_glow_drift, R.string.cover_glow_style)),
    SearchPage(CoverActivity::class.java, 1, listOf(R.string.features_cover_title, R.string.clock_section),
        listOf(R.string.clock_size, R.string.clock_beside_date, R.string.clock_force_colon)),
    SearchPage(CoverActivity::class.java, 2, listOf(R.string.features_cover_title, R.string.card_tab),
        listOf(R.string.card_title_tap, R.string.card_title_center, R.string.cover_fold_notifs, R.string.media_bar_glow)),
    SearchPage(MediaCardActivity::class.java, 0, listOf(R.string.media_customization_title, R.string.media_tab_visualizer),
        listOf(R.string.media_audio_wave, R.string.media_wave_bt_adjustment, R.string.media_wave_color, R.string.media_wave_color_pick)),
    SearchPage(MediaCardActivity::class.java, 1, listOf(R.string.media_customization_title, R.string.card_tab),
        listOf(R.string.media_player_style)),
    SearchPage(MediaCardActivity::class.java, 2, listOf(R.string.media_customization_title, R.string.media_tab_island),
        listOf(R.string.media_theme, R.string.media_background_amount, R.string.media_flow)),
    SearchPage(GlassActivity::class.java, 1, listOf(R.string.glass_settings, R.string.glass_section_app),
        listOf(R.string.glass_cards_switch, R.string.glass_bar_switch)),
    SearchPage(ExtrasActivity::class.java, 0, listOf(R.string.extras_section, R.string.lyrics_tab_sources),
        listOf(R.string.lyrics_search_mode, R.string.extras_lyric_providers, R.string.extras_provider_variants,
            R.string.lyrics_online_mode, R.string.lyrics_online_backend, R.string.lyrics_online_credentials)),
    SearchPage(ExtrasActivity::class.java, 1, listOf(R.string.extras_section, R.string.lyrics_display_section),
        listOf(R.string.lyrics_align, R.string.lyrics_trans, R.string.lyrics_translation_size, R.string.lyrics_roma,
            R.string.lyrics_on_device_transliteration, R.string.lyrics_dictionaries, R.string.lyrics_offline_cache,
            R.string.lyrics_keep_on, R.string.lyrics_close_without_lyrics)),
    SearchPage(ExtrasActivity::class.java, 2, listOf(R.string.extras_section, R.string.lyrics_tab_effects),
        listOf(R.string.hyper_gradient, R.string.lyrics_depth_blur, R.string.lyrics_groups, R.string.lyrics_hdr)),
    SearchPage(FlipActivity::class.java, 0, listOf(R.string.flip_title),
        listOf(R.string.flip_hinge_art, R.string.flip_face_left, R.string.flip_vol_ring, R.string.flip_prog_ring,
            R.string.flip_lyric_size, R.string.flip_rear, R.string.flip_rear_alone, R.string.flip_rear_auto,
            R.string.flip_rear_level, R.string.flip_rear_timeout, R.string.flip_rear_dark)),
    SearchPage(TabletActivity::class.java, 0, listOf(R.string.tablet_title),
        listOf(R.string.tablet_split_lyrics, R.string.tablet_hi_button, R.string.tablet_capsule_left)),
    SearchPage(TweaksActivity::class.java, 0, listOf(R.string.features_tweaks_title, R.string.tweaks_lock_screen),
        listOf(R.string.depth_open, R.string.clock_full_depth, R.string.hide_fingerprint, R.string.fod_after_face, R.string.fp_sink)),
    SearchPage(TweaksActivity::class.java, 1, listOf(R.string.features_tweaks_title, R.string.tweaks_tab_capsule),
        listOf(R.string.island_round_ends, R.string.island_rim, R.string.island_length)),
    SearchPage(TweaksActivity::class.java, 2, listOf(R.string.features_tweaks_title, R.string.tweaks_tab_iphone),
        listOf(R.string.lock_island, R.string.battery_fill, R.string.charge_island, R.string.island_iphone_gestures,
            R.string.island_iphone_landing, R.string.island_iphone_top, R.string.island_iphone_focus_black,
            R.string.island_iphone_radius)),
    SearchPage(null, 0, listOf(R.string.tab_settings),
        listOf(R.string.update_channel, R.string.export_settings, R.string.import_settings, R.string.settings_theme,
            R.string.hide_launcher_icon, R.string.card_style, R.string.app_background, R.string.settings_language,
            R.string.export_logs, R.string.request_feature, R.string.log_level, R.string.setup_rerun)),
)

/** A pill in the picked card style: soft, frosted or liquid glass, like the cards under it. */
@Composable
internal fun SearchBar(query: String, onQueryChange: (String) -> Unit, modifier: Modifier = Modifier,
    hint: Int = R.string.search_settings) {
    val focus = LocalFocusManager.current
    val radius = 26.dp
    val muted = MiuixTheme.colorScheme.onSurfaceVariantSummary
    appBackground() // loads the saved style, as GlassPanel does
    Card(modifier.fillMaxWidth().cardGlass(RoundedCornerShape(radius)), cornerRadius = radius,
        colors = cardColors(), insideMargin = PaddingValues(0.dp)) {
        BasicTextField(value = query, onValueChange = onQueryChange, singleLine = true,
            textStyle = MiuixTheme.textStyles.main.copy(color = MiuixTheme.colorScheme.onSurface),
            cursorBrush = SolidColor(MiuixTheme.colorScheme.primary),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }),
            modifier = Modifier.fillMaxWidth(),
            decorationBox = { field ->
                Row(Modifier.height(52.dp).padding(start = 18.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(MiuixIcons.Symbol.Search.toImageVector(), null, Modifier.size(20.dp), tint = muted)
                    Box(Modifier.weight(1f).padding(start = 12.dp)) {
                        if (query.isEmpty()) Text(stringResource(hint), color = muted)
                        field()
                    }
                    if (query.isNotEmpty()) IconButton(onClick = { onQueryChange(""); focus.clearFocus() },
                        modifier = Modifier.padding(end = 6.dp)) {
                        Icon(MiuixIcons.Symbol.Close1.toImageVector(), stringResource(R.string.search_clear),
                            Modifier.size(20.dp), tint = muted)
                    }
                }
            })
    }
}

/** Every setting whose name or page holds [query]; a tap opens the page it is on. */
@Composable
internal fun SearchResults(query: String, flip: Boolean, tablet: Boolean, onOpen: (Class<*>?, Int) -> Unit) {
    val context = LocalContext.current
    val entries = remember(context) {
        PAGES.filter { (flip || it.target != FlipActivity::class.java) && (tablet || it.target != TabletActivity::class.java) }
            .flatMap { page ->
                val path = page.path.joinToString(" > ") { context.getString(it) }
                page.items.map { Triple(context.getString(it), path, page) }
            }
    }
    val found = entries.filter { (name, path, _) -> "$name $path".contains(query.trim(), ignoreCase = true) }
    GlassPanel(Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
        if (found.isEmpty()) BasicComponent(summary = stringResource(R.string.search_nothing))
        found.forEach { (name, path, page) ->
            ArrowPreference(title = name, summary = path, onClick = { onOpen(page.target, page.tab) })
        }
    }
}
