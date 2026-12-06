// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.os4.systemuihook

import android.content.Context
import android.content.SharedPreferences
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.libxposed.service.XposedService
import org.json.JSONObject
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.preference.OverlayDropdownPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference

private const val KEY_GALLERY_ENABLED                  = "gallery_photo_ui_enabled"
private const val KEY_GALLERY_TOPBAR_FLOATING_PILLS    = "gallery_topbar_floating_pills"
private const val KEY_GALLERY_TOPBAR_CENTER_TITLE      = "gallery_topbar_center_title"
private const val KEY_GALLERY_TOPBAR_MORE_REPLACES     = "gallery_topbar_more_replaces_motion"
private const val KEY_GALLERY_TOPBAR_PILL_BORDER       = "gallery_topbar_pill_border"
private const val KEY_GALLERY_TOPBAR_PILL_RADIUS       = "gallery_topbar_pill_radius"
private const val KEY_GALLERY_TOPBAR_PILL_OPACITY      = "gallery_topbar_pill_opacity"
private const val KEY_GALLERY_BADGE_CLICK_MODE         = "gallery_dynamic_badge_click_mode"
private const val KEY_GALLERY_BOTTOM_SPLIT_LAYOUT      = "gallery_bottom_split_layout"
private const val KEY_GALLERY_BOTTOM_REORDER_ITEMS     = "gallery_bottom_reorder_items"
private const val KEY_GALLERY_BOTTOM_HIDE_LABELS       = "gallery_bottom_hide_labels"
private const val KEY_GALLERY_BOTTOM_CUSTOM_ICONS      = "gallery_bottom_custom_icons"
private const val KEY_GALLERY_BOTTOM_RED_FAVORITE      = "gallery_bottom_red_favorite"
private const val KEY_GALLERY_BOTTOM_SHOW_INFO         = "gallery_bottom_show_info_button"
private const val KEY_GALLERY_BOTTOM_ICON_SIZE         = "gallery_bottom_icon_size"
private const val KEY_GALLERY_BOTTOM_LABEL_SIZE        = "gallery_bottom_label_size"
private const val KEY_GALLERY_BOTTOM_PILL_GAP          = "gallery_bottom_pill_gap"
private const val KEY_GALLERY_BOTTOM_HORIZ_PADDING     = "gallery_bottom_horiz_padding"
private const val KEY_GALLERY_INFO_SHEET_ENABLED       = "gallery_info_sheet_enabled"
private const val KEY_GALLERY_INFO_SHEET_SHOW_ADJUST   = "gallery_info_sheet_show_adjust"
private const val KEY_GALLERY_INFO_SHEET_SHOW_BADGES   = "gallery_info_sheet_show_badges"
private const val KEY_GALLERY_INFO_SHEET_SHOW_EXIF     = "gallery_info_sheet_show_exif"
private const val KEY_GALLERY_INFO_SHEET_SHOW_LOCATION = "gallery_info_sheet_show_location"
private const val KEY_GALLERY_INFO_SHEET_SHOW_PATH     = "gallery_info_sheet_show_path"
private const val KEY_GALLERY_INFO_SHEET_SHOW_SYNC     = "gallery_info_sheet_show_sync"
private const val KEY_GALLERY_INFO_SHEET_COMPACT       = "gallery_info_sheet_compact"
private const val KEY_GALLERY_INFO_SHEET_RADIUS        = "gallery_info_sheet_radius"
private const val KEY_GALLERY_INFO_SHEET_OPACITY       = "gallery_info_sheet_opacity"

private val GALLERY_PREF_KEYS = setOf(
    KEY_GALLERY_ENABLED,
    KEY_GALLERY_TOPBAR_FLOATING_PILLS,
    KEY_GALLERY_TOPBAR_CENTER_TITLE,
    KEY_GALLERY_TOPBAR_MORE_REPLACES,
    KEY_GALLERY_TOPBAR_PILL_BORDER,
    KEY_GALLERY_TOPBAR_PILL_RADIUS,
    KEY_GALLERY_TOPBAR_PILL_OPACITY,
    KEY_GALLERY_BADGE_CLICK_MODE,
    KEY_GALLERY_BOTTOM_SPLIT_LAYOUT,
    KEY_GALLERY_BOTTOM_REORDER_ITEMS,
    KEY_GALLERY_BOTTOM_HIDE_LABELS,
    KEY_GALLERY_BOTTOM_CUSTOM_ICONS,
    KEY_GALLERY_BOTTOM_RED_FAVORITE,
    KEY_GALLERY_BOTTOM_SHOW_INFO,
    KEY_GALLERY_BOTTOM_ICON_SIZE,
    KEY_GALLERY_BOTTOM_LABEL_SIZE,
    KEY_GALLERY_BOTTOM_PILL_GAP,
    KEY_GALLERY_BOTTOM_HORIZ_PADDING,
    KEY_GALLERY_INFO_SHEET_ENABLED,
    KEY_GALLERY_INFO_SHEET_SHOW_ADJUST,
    KEY_GALLERY_INFO_SHEET_SHOW_BADGES,
    KEY_GALLERY_INFO_SHEET_SHOW_EXIF,
    KEY_GALLERY_INFO_SHEET_SHOW_LOCATION,
    KEY_GALLERY_INFO_SHEET_SHOW_PATH,
    KEY_GALLERY_INFO_SHEET_SHOW_SYNC,
    KEY_GALLERY_INFO_SHEET_COMPACT,
    KEY_GALLERY_INFO_SHEET_RADIUS,
    KEY_GALLERY_INFO_SHEET_OPACITY,
)

internal data class GalleryPhotoHookSettings(
    val enabled: Boolean = false,
    val topBarFloatingPills: Boolean = true,
    val topBarCenterTitle: Boolean = true,
    val topBarMoreReplacesMotion: Boolean = true,
    val topBarPillBorder: Boolean = true,
    val topBarPillRadius: Int = 20,
    val topBarPillOpacity: Int = 78,
    val badgeClickMode: Int = 0, // 0=play motion photo, 1=original editor, 2=disabled
    val bottomBarSplitLayout: Boolean = true,
    val bottomBarReorderItems: Boolean = true,
    val bottomBarHideLabels: Boolean = true,
    val bottomBarCustomIcons: Boolean = true,
    val bottomBarRedFavorite: Boolean = true,
    val bottomBarShowInfoButton: Boolean = true,
    val bottomBarIconSize: Int = 24,
    val bottomBarLabelSize: Int = 11,
    val bottomBarPillGap: Int = 12,
    val bottomBarHorizPadding: Int = 16,
    val infoSheetEnabled: Boolean = true,
    val infoSheetShowAdjust: Boolean = true,
    val infoSheetShowBadges: Boolean = true,
    val infoSheetShowExif: Boolean = true,
    val infoSheetShowLocation: Boolean = true,
    val infoSheetShowFilePath: Boolean = false,
    val infoSheetShowSyncBadge: Boolean = true,
    val infoSheetCompactMode: Boolean = false,
    val infoSheetCornerRadius: Int = 24,
    val infoSheetOpacity: Int = 94,
)

internal fun readGalleryPhotoHookSettings(preferences: SharedPreferences) = GalleryPhotoHookSettings(
    enabled = preferences.getBoolean(KEY_GALLERY_ENABLED, false),
    topBarFloatingPills = preferences.getBoolean(KEY_GALLERY_TOPBAR_FLOATING_PILLS, true),
    topBarCenterTitle = preferences.getBoolean(KEY_GALLERY_TOPBAR_CENTER_TITLE, true),
    topBarMoreReplacesMotion = preferences.getBoolean(KEY_GALLERY_TOPBAR_MORE_REPLACES, true),
    topBarPillBorder = preferences.getBoolean(KEY_GALLERY_TOPBAR_PILL_BORDER, true),
    topBarPillRadius = preferences.getInt(KEY_GALLERY_TOPBAR_PILL_RADIUS, 20).coerceIn(8, 32),
    topBarPillOpacity = preferences.getInt(KEY_GALLERY_TOPBAR_PILL_OPACITY, 78).coerceIn(15, 100),
    badgeClickMode = preferences.getInt(KEY_GALLERY_BADGE_CLICK_MODE, 0).coerceIn(0, 2),
    bottomBarSplitLayout = preferences.getBoolean(KEY_GALLERY_BOTTOM_SPLIT_LAYOUT, true),
    bottomBarReorderItems = preferences.getBoolean(KEY_GALLERY_BOTTOM_REORDER_ITEMS, true),
    bottomBarHideLabels = preferences.getBoolean(KEY_GALLERY_BOTTOM_HIDE_LABELS, true),
    bottomBarCustomIcons = preferences.getBoolean(KEY_GALLERY_BOTTOM_CUSTOM_ICONS, true),
    bottomBarRedFavorite = preferences.getBoolean(KEY_GALLERY_BOTTOM_RED_FAVORITE, true),
    bottomBarShowInfoButton = preferences.getBoolean(KEY_GALLERY_BOTTOM_SHOW_INFO, true),
    bottomBarIconSize = preferences.getInt(KEY_GALLERY_BOTTOM_ICON_SIZE, 24).coerceIn(18, 34),
    bottomBarLabelSize = preferences.getInt(KEY_GALLERY_BOTTOM_LABEL_SIZE, 11).coerceIn(9, 15),
    bottomBarPillGap = preferences.getInt(KEY_GALLERY_BOTTOM_PILL_GAP, 12).coerceIn(4, 24),
    bottomBarHorizPadding = preferences.getInt(KEY_GALLERY_BOTTOM_HORIZ_PADDING, 16).coerceIn(8, 32),
    infoSheetEnabled = preferences.getBoolean(KEY_GALLERY_INFO_SHEET_ENABLED, true),
    infoSheetShowAdjust = preferences.getBoolean(KEY_GALLERY_INFO_SHEET_SHOW_ADJUST, true),
    infoSheetShowBadges = preferences.getBoolean(KEY_GALLERY_INFO_SHEET_SHOW_BADGES, true),
    infoSheetShowExif = preferences.getBoolean(KEY_GALLERY_INFO_SHEET_SHOW_EXIF, true),
    infoSheetShowLocation = preferences.getBoolean(KEY_GALLERY_INFO_SHEET_SHOW_LOCATION, true),
    infoSheetShowFilePath = preferences.getBoolean(KEY_GALLERY_INFO_SHEET_SHOW_PATH, false),
    infoSheetShowSyncBadge = preferences.getBoolean(KEY_GALLERY_INFO_SHEET_SHOW_SYNC, true),
    infoSheetCompactMode = preferences.getBoolean(KEY_GALLERY_INFO_SHEET_COMPACT, false),
    infoSheetCornerRadius = preferences.getInt(KEY_GALLERY_INFO_SHEET_RADIUS, 24).coerceIn(12, 36),
    infoSheetOpacity = preferences.getInt(KEY_GALLERY_INFO_SHEET_OPACITY, 94).coerceIn(60, 100),
)

internal class GalleryPhotoHookSettingsStore(private val context: Context) {
    private val local = context.getSharedPreferences(REMOTE_PREFERENCE_GROUP, Context.MODE_PRIVATE)
    val settings: GalleryPhotoHookSettings get() = readGalleryPhotoHookSettings(local)

    fun observe(onChanged: (GalleryPhotoHookSettings) -> Unit): () -> Unit {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == null || key in GALLERY_PREF_KEYS) {
                onChanged(settings)
            }
        }
        local.registerOnSharedPreferenceChangeListener(listener)
        onChanged(settings)
        return { local.unregisterOnSharedPreferenceChangeListener(listener) }
    }

    fun syncRemote(service: XposedService) {
        write(service.getRemotePreferences(REMOTE_PREFERENCE_GROUP), settings)
    }

    fun update(service: XposedService?, value: GalleryPhotoHookSettings): Boolean {
        write(local, value)
        service?.getRemotePreferences(REMOTE_PREFERENCE_GROUP)?.let { write(it, value) }
        return stageGalleryNativeConfig(context, value)
    }

    private fun write(preferences: SharedPreferences, value: GalleryPhotoHookSettings) {
        preferences.edit()
            .putBoolean(KEY_GALLERY_ENABLED, value.enabled)
            .putBoolean(KEY_GALLERY_TOPBAR_FLOATING_PILLS, value.topBarFloatingPills)
            .putBoolean(KEY_GALLERY_TOPBAR_CENTER_TITLE, value.topBarCenterTitle)
            .putBoolean(KEY_GALLERY_TOPBAR_MORE_REPLACES, value.topBarMoreReplacesMotion)
            .putBoolean(KEY_GALLERY_TOPBAR_PILL_BORDER, value.topBarPillBorder)
            .putInt(KEY_GALLERY_TOPBAR_PILL_RADIUS, value.topBarPillRadius.coerceIn(8, 32))
            .putInt(KEY_GALLERY_TOPBAR_PILL_OPACITY, value.topBarPillOpacity.coerceIn(15, 100))
            .putInt(KEY_GALLERY_BADGE_CLICK_MODE, value.badgeClickMode.coerceIn(0, 2))
            .putBoolean(KEY_GALLERY_BOTTOM_SPLIT_LAYOUT, value.bottomBarSplitLayout)
            .putBoolean(KEY_GALLERY_BOTTOM_REORDER_ITEMS, value.bottomBarReorderItems)
            .putBoolean(KEY_GALLERY_BOTTOM_HIDE_LABELS, value.bottomBarHideLabels)
            .putBoolean(KEY_GALLERY_BOTTOM_CUSTOM_ICONS, value.bottomBarCustomIcons)
            .putBoolean(KEY_GALLERY_BOTTOM_RED_FAVORITE, value.bottomBarRedFavorite)
            .putBoolean(KEY_GALLERY_BOTTOM_SHOW_INFO, value.bottomBarShowInfoButton)
            .putInt(KEY_GALLERY_BOTTOM_ICON_SIZE, value.bottomBarIconSize.coerceIn(18, 34))
            .putInt(KEY_GALLERY_BOTTOM_LABEL_SIZE, value.bottomBarLabelSize.coerceIn(9, 15))
            .putInt(KEY_GALLERY_BOTTOM_PILL_GAP, value.bottomBarPillGap.coerceIn(4, 24))
            .putInt(KEY_GALLERY_BOTTOM_HORIZ_PADDING, value.bottomBarHorizPadding.coerceIn(8, 32))
            .putBoolean(KEY_GALLERY_INFO_SHEET_ENABLED, value.infoSheetEnabled)
            .putBoolean(KEY_GALLERY_INFO_SHEET_SHOW_ADJUST, value.infoSheetShowAdjust)
            .putBoolean(KEY_GALLERY_INFO_SHEET_SHOW_BADGES, value.infoSheetShowBadges)
            .putBoolean(KEY_GALLERY_INFO_SHEET_SHOW_EXIF, value.infoSheetShowExif)
            .putBoolean(KEY_GALLERY_INFO_SHEET_SHOW_LOCATION, value.infoSheetShowLocation)
            .putBoolean(KEY_GALLERY_INFO_SHEET_SHOW_PATH, value.infoSheetShowFilePath)
            .putBoolean(KEY_GALLERY_INFO_SHEET_SHOW_SYNC, value.infoSheetShowSyncBadge)
            .putBoolean(KEY_GALLERY_INFO_SHEET_COMPACT, value.infoSheetCompactMode)
            .putInt(KEY_GALLERY_INFO_SHEET_RADIUS, value.infoSheetCornerRadius.coerceIn(12, 36))
            .putInt(KEY_GALLERY_INFO_SHEET_OPACITY, value.infoSheetOpacity.coerceIn(60, 100))
            .apply()
    }
}

internal fun completeGalleryPhotoHookPreset(values: JSONObject) {
    fun ensureBool(key: String, def: Boolean) {
        if (!values.has(key)) values.put(key, JSONObject().put("type", "boolean").put("value", def))
    }
    fun ensureInt(key: String, def: Int) {
        if (!values.has(key)) values.put(key, JSONObject().put("type", "int").put("value", def))
    }
    val defaults = GalleryPhotoHookSettings()
    ensureBool(KEY_GALLERY_ENABLED, defaults.enabled)
    ensureBool(KEY_GALLERY_TOPBAR_FLOATING_PILLS, defaults.topBarFloatingPills)
    ensureBool(KEY_GALLERY_TOPBAR_CENTER_TITLE, defaults.topBarCenterTitle)
    ensureBool(KEY_GALLERY_TOPBAR_MORE_REPLACES, defaults.topBarMoreReplacesMotion)
    ensureBool(KEY_GALLERY_TOPBAR_PILL_BORDER, defaults.topBarPillBorder)
    ensureInt(KEY_GALLERY_TOPBAR_PILL_RADIUS, defaults.topBarPillRadius)
    ensureInt(KEY_GALLERY_TOPBAR_PILL_OPACITY, defaults.topBarPillOpacity)
    ensureInt(KEY_GALLERY_BADGE_CLICK_MODE, defaults.badgeClickMode)
    ensureBool(KEY_GALLERY_BOTTOM_SPLIT_LAYOUT, defaults.bottomBarSplitLayout)
    ensureBool(KEY_GALLERY_BOTTOM_REORDER_ITEMS, defaults.bottomBarReorderItems)
    ensureBool(KEY_GALLERY_BOTTOM_HIDE_LABELS, defaults.bottomBarHideLabels)
    ensureBool(KEY_GALLERY_BOTTOM_CUSTOM_ICONS, defaults.bottomBarCustomIcons)
    ensureBool(KEY_GALLERY_BOTTOM_RED_FAVORITE, defaults.bottomBarRedFavorite)
    ensureBool(KEY_GALLERY_BOTTOM_SHOW_INFO, defaults.bottomBarShowInfoButton)
    ensureInt(KEY_GALLERY_BOTTOM_ICON_SIZE, defaults.bottomBarIconSize)
    ensureInt(KEY_GALLERY_BOTTOM_LABEL_SIZE, defaults.bottomBarLabelSize)
    ensureInt(KEY_GALLERY_BOTTOM_PILL_GAP, defaults.bottomBarPillGap)
    ensureInt(KEY_GALLERY_BOTTOM_HORIZ_PADDING, defaults.bottomBarHorizPadding)
    ensureBool(KEY_GALLERY_INFO_SHEET_ENABLED, defaults.infoSheetEnabled)
    ensureBool(KEY_GALLERY_INFO_SHEET_SHOW_ADJUST, defaults.infoSheetShowAdjust)
    ensureBool(KEY_GALLERY_INFO_SHEET_SHOW_BADGES, defaults.infoSheetShowBadges)
    ensureBool(KEY_GALLERY_INFO_SHEET_SHOW_EXIF, defaults.infoSheetShowExif)
    ensureBool(KEY_GALLERY_INFO_SHEET_SHOW_LOCATION, defaults.infoSheetShowLocation)
    ensureBool(KEY_GALLERY_INFO_SHEET_SHOW_PATH, defaults.infoSheetShowFilePath)
    ensureBool(KEY_GALLERY_INFO_SHEET_SHOW_SYNC, defaults.infoSheetShowSyncBadge)
    ensureBool(KEY_GALLERY_INFO_SHEET_COMPACT, defaults.infoSheetCompactMode)
    ensureInt(KEY_GALLERY_INFO_SHEET_RADIUS, defaults.infoSheetCornerRadius)
    ensureInt(KEY_GALLERY_INFO_SHEET_OPACITY, defaults.infoSheetOpacity)
}

@Composable
internal fun GalleryPhotoUiPage(onChanged: () -> Unit = {}, back: () -> Unit) = AppPage(
    tr("galleryPhotoUiTitle", "相册照片详情与信息页"),
    back,
    restartScopes = setOf(ScopeApplication.GALLERY),
) { p, scroll ->
    val context = LocalContext.current
    val service by HookApplication.service.collectAsStateWithLifecycle()
    val store = remember(context) { GalleryPhotoHookSettingsStore(context) }
    var s by remember(store) { mutableStateOf(store.settings) }
    DisposableEffect(store) {
        val unsubscribe = store.observe { s = it }
        onDispose(unsubscribe)
    }

    fun update(next: GalleryPhotoHookSettings) {
        s = next
        if (store.update(service, next)) {
            onChanged()
        } else {
            Toast.makeText(
                context,
                tr("galleryConfigWriteFailed", "写入相册配置失败，请检查 Root 权限"),
                Toast.LENGTH_LONG,
            ).show()
        }
    }

    AppList(p, scroll, 28) {
        item {
            Card(Modifier.fillMaxWidth(), cornerRadius = 22.5.dp) {
                SwitchPreference(
                    title = tr("galleryPhotoUiEnable", "启用悬浮胶囊照片详情与信息页"),
                    summary = tr(
                        "galleryPhotoUiEnableSummary",
                        "重塑相册照片详情页顶部栏、三段式悬浮底部栏、动态照片播放入口与圆角信息卡片。适用于相册 5.4.3.12-1116-cn。",
                    ),
                    checked = s.enabled,
                    onCheckedChange = { update(s.copy(enabled = it)) },
                )
            }
        }

        if (s.enabled) {
            item {
                SmallTitle(text = tr("galleryTopBarSection", "顶部导航与操作栏"))
                Card(Modifier.fillMaxWidth(), cornerRadius = 22.5.dp) {
                    SwitchPreference(
                        title = tr("galleryTopBarMoreReplacesMotion", "右上角「更多」替换动态播放并互换旋转位置"),
                        summary = tr(
                            "galleryTopBarMoreReplacesMotionSummary",
                            "移除右上角动态图片播放按钮，将「更多」置于最右侧并与旋转按钮交换位置。",
                        ),
                        checked = s.topBarMoreReplacesMotion,
                        onCheckedChange = { update(s.copy(topBarMoreReplacesMotion = it)) },
                    )
                    SwitchPreference(
                        title = tr("galleryTopBarFloatingPills", "顶部按钮与标题悬浮胶囊化"),
                        summary = tr(
                            "galleryTopBarFloatingPillsSummary",
                            "为返回键、日期时间与右侧操作键添加通透圆角胶囊背景。",
                        ),
                        checked = s.topBarFloatingPills,
                        onCheckedChange = { update(s.copy(topBarFloatingPills = it)) },
                    )
                    SwitchPreference(
                        title = tr("galleryTopBarCenterTitle", "日期与时间居中排版"),
                        checked = s.topBarCenterTitle,
                        onCheckedChange = { update(s.copy(topBarCenterTitle = it)) },
                    )
                    AnimatedVisibility(
                        visible = s.topBarFloatingPills,
                        enter = expandVertically(tween(200)) + fadeIn(tween(160)),
                        exit = shrinkVertically(tween(160)) + fadeOut(tween(120)),
                    ) {
                        Column {
                            SwitchPreference(
                                title = tr("galleryTopBarPillBorder", "顶部胶囊细描边"),
                                checked = s.topBarPillBorder,
                                onCheckedChange = { update(s.copy(topBarPillBorder = it)) },
                            )
                            ParameterIntSlide(
                                tr("galleryTopBarPillRadius", "顶部胶囊圆角"),
                                s.topBarPillRadius,
                                8..32,
                                suffix = " dp",
                                defaultValue = 20,
                            ) { update(s.copy(topBarPillRadius = it)) }
                            ParameterIntSlide(
                                tr("galleryTopBarPillOpacity", "顶部胶囊不透明度"),
                                s.topBarPillOpacity,
                                15..100,
                                suffix = "%",
                                defaultValue = 78,
                            ) { update(s.copy(topBarPillOpacity = it)) }
                        }
                    }
                }
            }

            item {
                SmallTitle(text = tr("galleryDynamicBadgeSection", "动态照片标签交互"))
                Card(Modifier.fillMaxWidth(), cornerRadius = 22.5.dp) {
                    OverlayDropdownPreference(
                        title = tr("galleryDynamicBadgeClickMode", "点击左上角「动态照片」标签"),
                        summary = tr(
                            "galleryDynamicBadgeClickModeSummary",
                            "自定义点击左上角动态照片胶囊时触发的动作。",
                        ),
                        items = listOf(
                            tr("galleryDynamicBadgeModePlay", "播放动态照片"),
                            tr("galleryDynamicBadgeModeOriginal", "保持原版编辑入口"),
                            tr("galleryDynamicBadgeModeDisabled", "禁用点击响应"),
                        ),
                        selectedIndex = s.badgeClickMode.coerceIn(0, 2),
                        onSelectedIndexChange = { update(s.copy(badgeClickMode = it.coerceIn(0, 2))) },
                    )
                }
            }

            item {
                SmallTitle(text = tr("galleryBottomBarSection", "底部操作栏与图标"))
                Card(Modifier.fillMaxWidth(), cornerRadius = 22.5.dp) {
                    SwitchPreference(
                        title = tr("galleryBottomSplitLayout", "三段式分离悬浮底部栏"),
                        summary = tr(
                            "galleryBottomSplitLayoutSummary",
                            "左侧分享圆钮、居中功能胶囊与右侧删除圆钮独立悬浮排布。",
                        ),
                        checked = s.bottomBarSplitLayout,
                        onCheckedChange = { update(s.copy(bottomBarSplitLayout = it)) },
                    )
                    SwitchPreference(
                        title = tr("galleryBottomReorderItems", "重排底部操作顺序"),
                        summary = tr(
                            "galleryBottomReorderItemsSummary",
                            "按「分享 · 收藏 · 信息 · 编辑 · 删除」排布并将「更多」移至顶部。",
                        ),
                        checked = s.bottomBarReorderItems,
                        onCheckedChange = { update(s.copy(bottomBarReorderItems = it)) },
                    )
                    SwitchPreference(
                        title = tr("galleryBottomShowInfo", "底部栏显示信息按钮"),
                        checked = s.bottomBarShowInfoButton,
                        onCheckedChange = { update(s.copy(bottomBarShowInfoButton = it)) },
                    )
                    SwitchPreference(
                        title = tr("galleryBottomHideLabels", "纯图标模式（隐藏底部文字）"),
                        checked = s.bottomBarHideLabels,
                        onCheckedChange = { update(s.copy(bottomBarHideLabels = it)) },
                    )
                    SwitchPreference(
                        title = tr("galleryBottomCustomIcons", "启用精致矢量图标集"),
                        summary = tr(
                            "galleryBottomCustomIconsSummary",
                            "替换分享、收藏、信息、编辑、删除与更多为配套矢量字形图标。",
                        ),
                        checked = s.bottomBarCustomIcons,
                        onCheckedChange = { update(s.copy(bottomBarCustomIcons = it)) },
                    )
                    SwitchPreference(
                        title = tr("galleryBottomRedFavorite", "已收藏图标高亮绯红"),
                        checked = s.bottomBarRedFavorite,
                        onCheckedChange = { update(s.copy(bottomBarRedFavorite = it)) },
                    )
                    ParameterIntSlide(
                        tr("galleryBottomIconSize", "底部图标尺寸"),
                        s.bottomBarIconSize,
                        18..34,
                        suffix = " dp",
                        defaultValue = 24,
                    ) { update(s.copy(bottomBarIconSize = it)) }
                    if (!s.bottomBarHideLabels) {
                        ParameterIntSlide(
                            tr("galleryBottomLabelSize", "底部文字字号"),
                            s.bottomBarLabelSize,
                            9..15,
                            suffix = " sp",
                            defaultValue = 11,
                        ) { update(s.copy(bottomBarLabelSize = it)) }
                    }
                    if (s.bottomBarSplitLayout) {
                        ParameterIntSlide(
                            tr("galleryBottomPillGap", "三段悬浮胶囊间距"),
                            s.bottomBarPillGap,
                            4..24,
                            suffix = " dp",
                            defaultValue = 12,
                        ) { update(s.copy(bottomBarPillGap = it)) }
                    }
                    ParameterIntSlide(
                        tr("galleryBottomHorizPadding", "底部栏左右外边距"),
                        s.bottomBarHorizPadding,
                        8..32,
                        suffix = " dp",
                        defaultValue = 16,
                    ) { update(s.copy(bottomBarHorizPadding = it)) }
                }
            }

            item {
                SmallTitle(text = tr("galleryInfoSheetSection", "照片信息卡片"))
                Card(Modifier.fillMaxWidth(), cornerRadius = 22.5.dp) {
                    SwitchPreference(
                        title = tr("galleryInfoSheetEnabled", "启用圆角卡片照片信息页"),
                        summary = tr(
                            "galleryInfoSheetEnabledSummary",
                            "点击底部信息按钮在照片下方弹出分组圆角信息卡片，同时保持底部悬浮操作栏常驻。",
                        ),
                        checked = s.infoSheetEnabled,
                        onCheckedChange = { update(s.copy(infoSheetEnabled = it)) },
                    )
                    AnimatedVisibility(
                        visible = s.infoSheetEnabled,
                        enter = expandVertically(tween(200)) + fadeIn(tween(160)),
                        exit = shrinkVertically(tween(160)) + fadeOut(tween(120)),
                    ) {
                        Column {
                            SwitchPreference(
                                title = tr("galleryInfoSheetShowAdjust", "显示「调整」标签"),
                                checked = s.infoSheetShowAdjust,
                                onCheckedChange = { update(s.copy(infoSheetShowAdjust = it)) },
                            )
                            SwitchPreference(
                                title = tr("galleryInfoSheetShowBadges", "显示格式与画质徽章"),
                                summary = tr(
                                    "galleryInfoSheetShowBadgesSummary",
                                    "展示 HEIF、RAW、HDR、Dolby、4K/8K 等媒体标签。",
                                ),
                                checked = s.infoSheetShowBadges,
                                onCheckedChange = { update(s.copy(infoSheetShowBadges = it)) },
                            )
                            SwitchPreference(
                                title = tr("galleryInfoSheetShowExif", "显示镜头与拍摄参数"),
                                summary = tr(
                                    "galleryInfoSheetShowExifSummary",
                                    "展示焦段、光圈、像素、分辨率、体积、ISO 与快门参数。",
                                ),
                                checked = s.infoSheetShowExif,
                                onCheckedChange = { update(s.copy(infoSheetShowExif = it)) },
                            )
                            SwitchPreference(
                                title = tr("galleryInfoSheetShowLocation", "显示拍摄地点信息"),
                                checked = s.infoSheetShowLocation,
                                onCheckedChange = { update(s.copy(infoSheetShowLocation = it)) },
                            )
                            SwitchPreference(
                                title = tr("galleryInfoSheetShowSync", "显示云同步状态标识"),
                                checked = s.infoSheetShowSyncBadge,
                                onCheckedChange = { update(s.copy(infoSheetShowSyncBadge = it)) },
                            )
                            SwitchPreference(
                                title = tr("galleryInfoSheetShowPath", "显示文件存储路径"),
                                checked = s.infoSheetShowFilePath,
                                onCheckedChange = { update(s.copy(infoSheetShowFilePath = it)) },
                            )
                            SwitchPreference(
                                title = tr("galleryInfoSheetCompact", "紧凑卡片排布"),
                                checked = s.infoSheetCompactMode,
                                onCheckedChange = { update(s.copy(infoSheetCompactMode = it)) },
                            )
                            ParameterIntSlide(
                                tr("galleryInfoSheetRadius", "信息卡片圆角"),
                                s.infoSheetCornerRadius,
                                12..36,
                                suffix = " dp",
                                defaultValue = 24,
                            ) { update(s.copy(infoSheetCornerRadius = it)) }
                            ParameterIntSlide(
                                tr("galleryInfoSheetOpacity", "信息卡片背景不透明度"),
                                s.infoSheetOpacity,
                                60..100,
                                suffix = "%",
                                defaultValue = 94,
                            ) { update(s.copy(infoSheetOpacity = it)) }
                        }
                    }
                }
            }

            item {
                Card(Modifier.fillMaxWidth(), cornerRadius = 22.5.dp) {
                    SharedViewArrowPreference(
                        title = tr("galleryPhotoUiResetDefaults", "恢复相册美化默认参数"),
                        summary = tr("galleryPhotoUiResetDefaultsSummary", "保留当前总开关状态，仅重置外观与排布参数。"),
                        onClick = {
                            update(GalleryPhotoHookSettings(enabled = s.enabled))
                            Toast.makeText(
                                context,
                                tr("galleryPhotoUiResetDone", "已恢复默认参数"),
                                Toast.LENGTH_SHORT,
                            ).show()
                        },
                    )
                }
            }
        }
    }
}
