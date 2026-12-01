// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 btm_m
package btm.m.os4.systemuihook

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import btm.m.os4.systemuihook.InterfaceSwitchPreference as SwitchPreference
import java.io.File
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
internal fun SystemUpdateUiPage(back: () -> Unit) = AppPage(
    tr("sys_update_ui_title", "自定义系统更新界面"),
    back,
    restartScopes = setOf(ScopeApplication.SYSTEM_UPDATE),
) { padding, scroll ->
    val context = LocalContext.current
    val service by HookApplication.service.collectAsState()
    val preferences = remember(context) { context.getSharedPreferences(REMOTE_PREFERENCE_GROUP, Context.MODE_PRIVATE) }
    val store = remember(context) { SystemUpdateUiStore(context) }
    var settings by remember(context) { mutableStateOf(store.settings) }
    val titleBarBlurStore = remember(context) { SystemUpdateTitleBarBlurSettingsStore(context) }
    var titleBarBlur by remember(context) { mutableStateOf(titleBarBlurStore.settings) }
    var softGlassLibrary by remember(preferences) { mutableStateOf(SoftGlassSettingsStore(preferences).presets) }

    var editingTextField by remember { mutableStateOf<UpdaterTextField?>(null) }
    var confirmReset by remember { mutableStateOf(false) }

    LaunchedEffect(service) {
        service?.let {
            store.syncRemote(it)
            settings = store.settings
            titleBarBlurStore.syncRemote(it)
            titleBarBlur = titleBarBlurStore.settings
        }
    }

    DisposableEffect(preferences) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == "soft_glass_custom_presets_v1" || key == null) {
                softGlassLibrary = SoftGlassSettingsStore(preferences).presets
            }
            if (key == KEY_SYSTEM_UPDATE_TITLE_BAR_BLUR || key == null) {
                titleBarBlurStore.reload()
                titleBarBlur = titleBarBlurStore.settings
            }
        }
        preferences.registerOnSharedPreferenceChangeListener(listener)
        onDispose { preferences.unregisterOnSharedPreferenceChangeListener(listener) }
    }

    fun update(transform: (SystemUpdateUiSettings) -> SystemUpdateUiSettings) {
        store.update(service, transform)
        settings = store.settings
    }

    val softGlassPresets = builtInSoftGlassPresets() + softGlassLibrary
    val styleItems = listOf(
        tr("sys_update_ui_style_system", "系统默认（不Hook）"),
        tr("ColorOS", "ColorOS"),
        tr("iOS", "iOS"),
        tr("OneUI", "OneUI"),
    )
    val themeModeItems = listOf(
        tr("跟随系统", "跟随系统"),
        tr("浅色", "浅色"),
        tr("深色", "深色"),
    )
    val colorOverrideItems = listOf(
        tr("sys_update_ui_follow_style", "跟随样式默认"),
        tr("浅色", "浅色"),
        tr("深色", "深色"),
    )
    val alignItems = listOf(
        tr("左对齐", "左对齐"),
        tr("居中", "居中"),
        tr("右对齐", "右对齐"),
    )

    AppList(padding, scroll, 24) {
        item {
            Card(Modifier.fillMaxWidth(), cornerRadius = 22.5.dp) {
                SwitchPreference(
                    title = tr("sys_update_ui_enabled", "启用自定义系统更新界面"),
                    summary = tr(
                        "sys_update_ui_enabled_summary",
                        "美化系统更新页面，覆盖检查更新、已是最新、发现新版本、下载/安装进度、重启就绪与无网络等全部状态",
                    ),
                    checked = settings.enabled,
                    onCheckedChange = { checked -> update { it.copy(enabled = checked) } },
                )
                OverlayDropdownPreference(
                    title = tr("sys_update_ui_style", "系统更新界面样式"),
                    items = styleItems,
                    selectedIndex = settings.style.coerceIn(0, styleItems.lastIndex),
                    onSelectedIndexChange = { idx -> update { it.copy(style = idx) } },
                )
                AnimatedVisibility(
                    visible = settings.isActive,
                    enter = expandVertically(tween(220)) + fadeIn(tween(180)),
                    exit = shrinkVertically(tween(180)) + fadeOut(tween(120)),
                ) {
                    Column(Modifier.fillMaxWidth()) {
                        OverlayDropdownPreference(
                            title = tr("sys_update_ui_theme_mode", "颜色模式"),
                            items = themeModeItems,
                            selectedIndex = settings.themeMode,
                            onSelectedIndexChange = { idx -> update { it.copy(themeMode = idx) } },
                        )
                        SwitchPreference(
                            title = tr("按颜色模式使用独立素材", "按颜色模式使用独立素材"),
                            summary = tr("开启后分别使用浅色和深色素材；关闭时保持当前素材不变", "开启后分别使用浅色和深色素材；关闭时保持当前素材不变"),
                            checked = settings.independentColorModeAssets,
                            onCheckedChange = { enabled -> update { it.copy(independentColorModeAssets = enabled) } },
                        )
                    }
                }
            }
        }

        if (settings.isActive) {
            // Interactive mini preview
            item {
                SystemUpdateUiPreviewCard(settings, titleBarBlur.enabled)
            }

            // Native system title bar
            item {
                Group(tr("sys_update_ui_group_topbar", "顶部栏")) {
                    SwitchPreference(
                        title = tr("启用标题栏背景渐变模糊", "启用标题栏背景渐变模糊"),
                        summary = tr("updaterTitleBarBlurSummary", "仅作用于系统更新，给系统标题栏背景加上渐进式模糊，跟随滚动渐显。重新启动系统更新后生效。"),
                        checked = titleBarBlur.enabled,
                        onCheckedChange = { enabled ->
                            titleBarBlurStore.update(service) { it.copy(enabled = enabled) }
                            titleBarBlur = titleBarBlurStore.settings
                        },
                    )
                    SwitchPreference(
                        title = tr("sys_update_ui_show_topbar_title", "显示顶部栏标题"),
                        checked = settings.showTopBarTitle,
                        onCheckedChange = { v -> update { it.copy(showTopBarTitle = v) } },
                    )
                    AnimatedVisibility(visible = settings.showTopBarTitle) {
                        SharedViewArrowPreference(
                            title = tr("sys_update_ui_topbar_title", "自定义顶部栏标题"),
                            summary = settings.topBarTitle.ifBlank { tr("device3_version_default_hint", "留空时保持系统默认") },
                            onClick = { editingTextField = UpdaterTextField.TOP_BAR_TITLE },
                        )
                    }
                }
            }

            // Background & ambient glow
            item {
                Group(tr("sys_update_ui_group_background", "背景与氛围光")) {
                    OverlayDropdownPreference(
                        title = tr("sys_update_ui_bg_mode", "背景模式"),
                        items = listOf(
                            tr("sys_update_ui_follow_style", "跟随样式默认"),
                            tr("自定义图片", "自定义图片"),
                            tr("纯色", "纯色"),
                        ),
                        selectedIndex = settings.backgroundMode,
                        onSelectedIndexChange = { v -> update { it.copy(backgroundMode = v) } },
                    )
                    AnimatedVisibility(visible = settings.backgroundMode == UPDATER_BG_MODE_CUSTOM_IMAGE) {
                        Column(Modifier.fillMaxWidth()) {
                            UpdaterAssetPreferenceGroup(
                                settings = settings,
                                baseSlot = APPEARANCE_SLOT_UPDATER_BACKGROUND,
                                title = tr("自定义背景", "自定义背景"),
                                isLogo = false,
                                update = ::update,
                            )
                            PortalSlider(
                                title = tr("背景模糊度", "背景模糊度"),
                                value = settings.backgroundBlur,
                                range = 0..100,
                                default = 0,
                                suffix = " dp",
                            ) { v -> update { it.copy(backgroundBlur = v) } }
                            PortalSlider(
                                title = tr("背景缩放", "背景缩放"),
                                value = settings.backgroundScale,
                                range = -100..100,
                                default = 0,
                                suffix = "%",
                                relative = true,
                            ) { v -> update { it.copy(backgroundScale = v) } }
                            PortalSlider(
                                title = tr("背景左右偏移", "背景左右偏移"),
                                value = settings.backgroundX,
                                range = -100..100,
                                default = 0,
                                suffix = " dp",
                                relative = true,
                            ) { v -> update { it.copy(backgroundX = v) } }
                            PortalSlider(
                                title = tr("背景上下偏移", "背景上下偏移"),
                                value = settings.backgroundY,
                                range = -100..100,
                                default = 0,
                                suffix = " dp",
                                relative = true,
                            ) { v -> update { it.copy(backgroundY = v) } }
                        }
                    }
                    AnimatedVisibility(visible = settings.backgroundMode == UPDATER_BG_MODE_PURE_COLOR) {
                        ShortcutBackgroundColorPreference(
                            title = tr("背景颜色", "背景颜色"),
                            color = settings.backgroundPureColor,
                        ) { c -> update { it.copy(backgroundPureColor = c) } }
                    }
                    PortalSlider(
                        title = tr("sys_update_ui_bg_dim", "背景压暗"),
                        value = settings.backgroundDim,
                        range = 0..80,
                        default = 0,
                        suffix = "%",
                    ) { v -> update { it.copy(backgroundDim = v) } }
                    SwitchPreference(
                        title = tr("sys_update_ui_ambient_enabled", "启用氛围光晕"),
                        checked = settings.ambientGlowEnabled,
                        onCheckedChange = { v -> update { it.copy(ambientGlowEnabled = v) } },
                    )
                    AnimatedVisibility(visible = settings.ambientGlowEnabled) {
                        Column(Modifier.fillMaxWidth()) {
                            UpdaterOptionalColorPreference(
                                title = tr("sys_update_ui_ambient_primary", "主氛围光颜色"),
                                color = settings.ambientPrimaryColor,
                                fallbackPreview = defaultAmbientPreviewPrimary(settings.style),
                            ) { c -> update { it.copy(ambientPrimaryColor = c) } }
                            UpdaterOptionalColorPreference(
                                title = tr("sys_update_ui_ambient_secondary", "副氛围光颜色"),
                                color = settings.ambientSecondaryColor,
                                fallbackPreview = defaultAmbientPreviewSecondary(settings.style),
                            ) { c -> update { it.copy(ambientSecondaryColor = c) } }
                            PortalSlider(
                                title = tr("sys_update_ui_ambient_intensity", "氛围光强度"),
                                value = settings.ambientGlowIntensity,
                                range = 0..200,
                                default = 100,
                                suffix = "%",
                            ) { v -> update { it.copy(ambientGlowIntensity = v) } }
                        }
                    }
                }
            }

            // Hero logo, title & device info
            item {
                Group(tr("sys_update_ui_group_hero", "头部标识与版本信息")) {
                    OverlayDropdownPreference(
                        title = tr("sys_update_ui_logo_source", "头部标识来源"),
                        items = listOf(
                            tr("sys_update_ui_follow_style", "跟随样式默认"),
                            tr("sys_update_ui_logo_system", "系统原生 LOGO"),
                            tr("自定义图片", "自定义图片"),
                            tr("sys_update_ui_logo_text", "自定义文本"),
                            tr("不显示", "不显示"),
                        ),
                        selectedIndex = settings.logoSource,
                        onSelectedIndexChange = { v -> update { it.copy(logoSource = v) } },
                    )
                    AnimatedVisibility(visible = settings.logoSource == UPDATER_LOGO_SOURCE_CUSTOM_IMAGE) {
                        UpdaterAssetPreferenceGroup(
                            settings = settings,
                            baseSlot = APPEARANCE_SLOT_UPDATER_LOGO,
                            title = tr("自定义LOGO", "自定义LOGO"),
                            isLogo = true,
                            update = ::update,
                        )
                    }
                    SharedViewArrowPreference(
                        title = tr("sys_update_ui_hero_primary", "自定义主标题 / 版本大字"),
                        summary = settings.heroPrimaryText.ifBlank { tr("device3_version_default_hint", "留空时保持系统默认") },
                        onClick = { editingTextField = UpdaterTextField.HERO_PRIMARY },
                    )
                    SharedViewArrowPreference(
                        title = tr("sys_update_ui_hero_secondary", "自定义副标题 / 品牌名"),
                        summary = settings.heroSecondaryText.ifBlank { tr("device3_version_default_hint", "留空时保持系统默认") },
                        onClick = { editingTextField = UpdaterTextField.HERO_SECONDARY },
                    )
                    SwitchPreference(
                        title = tr("sys_update_ui_device_visible", "显示机型名称"),
                        checked = settings.deviceNameVisible,
                        onCheckedChange = { v -> update { it.copy(deviceNameVisible = v) } },
                    )
                    AnimatedVisibility(visible = settings.deviceNameVisible) {
                        SharedViewArrowPreference(
                            title = tr("sys_update_ui_custom_device", "自定义机型名称"),
                            summary = settings.customDeviceName.ifBlank { tr("device3_version_default_hint", "留空时保持系统默认") },
                            onClick = { editingTextField = UpdaterTextField.DEVICE_NAME },
                        )
                    }
                    SharedViewArrowPreference(
                        title = tr("device3_custom_version", "自定义版本号"),
                        summary = settings.customVersionText.ifBlank { tr("device3_version_default_hint", "留空时保持系统默认") },
                        onClick = { editingTextField = UpdaterTextField.VERSION_TEXT },
                    )
                    OverlayDropdownPreference(
                        title = tr("LOGO对齐方式", "LOGO对齐方式"),
                        items = alignItems,
                        selectedIndex = settings.logoAlignment,
                        onSelectedIndexChange = { v -> update { it.copy(logoAlignment = v) } },
                    )
                    PortalSlider(
                        title = tr("LOGO缩放", "LOGO缩放"),
                        value = settings.logoScale,
                        range = -100..100,
                        default = 0,
                        suffix = "%",
                        relative = true,
                    ) { v -> update { it.copy(logoScale = v) } }
                    PortalSlider(
                        title = tr("sys_update_ui_hero_text_scale", "头部文本缩放"),
                        value = settings.heroTextScale,
                        range = -50..100,
                        default = 0,
                        suffix = "%",
                        relative = true,
                    ) { v -> update { it.copy(heroTextScale = v) } }
                    PortalSlider(
                        title = tr("LOGO左右偏移", "LOGO左右偏移"),
                        value = settings.logoX,
                        range = -100..100,
                        default = 0,
                        suffix = " dp",
                        relative = true,
                    ) { v -> update { it.copy(logoX = v) } }
                    PortalSlider(
                        title = tr("LOGO上下偏移", "LOGO上下偏移"),
                        value = settings.logoY,
                        range = -100..100,
                        default = 0,
                        suffix = " dp",
                        relative = true,
                    ) { v -> update { it.copy(logoY = v) } }
                    PortalSlider(
                        title = tr("sys_update_ui_hero_top_spacing", "头部顶部间距"),
                        value = settings.heroTopSpacing,
                        range = -80..120,
                        default = 0,
                        suffix = " dp",
                        relative = true,
                    ) { v -> update { it.copy(heroTopSpacing = v) } }
                    PortalSlider(
                        title = tr("sys_update_ui_hero_line_spacing", "头部行间距"),
                        value = settings.heroLineSpacing,
                        range = -40..80,
                        default = 0,
                        suffix = " dp",
                        relative = true,
                    ) { v -> update { it.copy(heroLineSpacing = v) } }
                    OverlayDropdownPreference(
                        title = tr("LOGO颜色模式", "LOGO颜色模式"),
                        items = colorOverrideItems,
                        selectedIndex = settings.logoColorMode,
                        onSelectedIndexChange = { v -> update { it.copy(logoColorMode = v) } },
                    )
                    OverlayDropdownPreference(
                        title = tr("sys_update_ui_hero_text_color_mode", "头部文本颜色模式"),
                        items = colorOverrideItems,
                        selectedIndex = settings.heroTextColorMode,
                        onSelectedIndexChange = { v -> update { it.copy(heroTextColorMode = v) } },
                    )
                }
            }

            // Content card & changelog
            item {
                Group(tr("sys_update_ui_group_card", "内容卡片与更新日志")) {
                    OverlayDropdownPreference(
                        title = tr("sys_update_ui_card_material", "卡片材质"),
                        items = listOf(
                            tr("纯色", "纯色"),
                            tr("高级材质", "高级材质"),
                            tr("柔光玻璃", "柔光玻璃"),
                        ),
                        selectedIndex = settings.cardMaterial,
                        onSelectedIndexChange = { v -> update { it.copy(cardMaterial = v) } },
                    )
                    UpdaterOptionalColorPreference(
                        title = tr("sys_update_ui_card_color", "卡片底色"),
                        color = settings.cardColor,
                        fallbackPreview = 0xFF202234.toInt(),
                    ) { c -> update { it.copy(cardColor = c) } }
                    PortalSlider(
                        title = tr("sys_update_ui_card_opacity", "卡片不透明度"),
                        value = settings.cardOpacity,
                        range = 0..100,
                        default = 82,
                        suffix = "%",
                    ) { v -> update { it.copy(cardOpacity = v) } }
                    AnimatedVisibility(visible = settings.cardMaterial == UPDATER_MATERIAL_ADVANCED) {
                        Column(Modifier.fillMaxWidth()) {
                            PortalSlider(
                                title = tr("背景模糊度", "背景模糊度"),
                                value = settings.cardBlurRadius,
                                range = 0..120,
                                default = 48,
                                suffix = " px",
                            ) { v -> update { it.copy(cardBlurRadius = v) } }
                            SwitchPreference(
                                title = tr("显示高光", "显示高光"),
                                checked = settings.cardHighlight,
                                onCheckedChange = { v -> update { it.copy(cardHighlight = v) } },
                            )
                        }
                    }
                    AnimatedVisibility(visible = settings.cardMaterial == UPDATER_MATERIAL_SOFT_GLASS) {
                        OverlayDropdownPreference(
                            title = tr("softGlassPresets", "柔光玻璃预设"),
                            items = softGlassPresets.map { if (it.builtIn) tr(it.name, it.name) else it.name },
                            selectedIndex = softGlassPresets.indexOfFirst { it.id == settings.cardGlassPresetId }.coerceAtLeast(0),
                            onSelectedIndexChange = { idx ->
                                softGlassPresets.getOrNull(idx)?.let { preset ->
                                    update {
                                        it.copy(
                                            cardGlassPresetId = preset.id,
                                            cardGlassPresetJson = SoftGlassPresetCodec.encode(preset),
                                        )
                                    }
                                }
                            },
                        )
                    }
                    PortalSlider(
                        title = tr("sys_update_ui_card_radius", "卡片圆角"),
                        value = settings.cardCornerRadius,
                        range = 0..48,
                        default = 26,
                        suffix = " dp",
                    ) { v -> update { it.copy(cardCornerRadius = v) } }
                    PortalSlider(
                        title = tr("sys_update_ui_card_margin", "卡片左右边距"),
                        value = settings.cardHorizontalMargin,
                        range = 0..40,
                        default = 16,
                        suffix = " dp",
                    ) { v -> update { it.copy(cardHorizontalMargin = v) } }
                    if (settings.style == SYSTEM_UPDATE_UI_STYLE_IOS) {
                        SwitchPreference(
                            title = tr("sys_update_ui_changelog_collapsible", "允许折叠更新说明"),
                            checked = settings.changelogCollapsible,
                            onCheckedChange = { v -> update { it.copy(changelogCollapsible = v) } },
                        )
                        AnimatedVisibility(visible = settings.changelogCollapsible) {
                            SwitchPreference(
                                title = tr("sys_update_ui_changelog_expanded", "默认展开更新说明"),
                                checked = settings.changelogDefaultExpanded,
                                onCheckedChange = { v -> update { it.copy(changelogDefaultExpanded = v) } },
                            )
                        }
                    }
                    if (settings.style == SYSTEM_UPDATE_UI_STYLE_COLOROS) {
                        SwitchPreference(
                            title = tr("sys_update_ui_changelog_up_to_date", "已是最新版本时显示当前日志"),
                            checked = settings.showChangelogWhenUpToDate,
                            onCheckedChange = { v -> update { it.copy(showChangelogWhenUpToDate = v) } },
                        )
                    }
                    PortalSlider(
                        title = tr("sys_update_ui_changelog_text_scale", "更新说明字号缩放"),
                        value = settings.changelogTextScale,
                        range = -40..80,
                        default = 0,
                        suffix = "%",
                        relative = true,
                    ) { v -> update { it.copy(changelogTextScale = v) } }
                }
            }

            // Action buttons & progress bar
            item {
                Group(tr("sys_update_ui_group_controls", "按钮与进度条")) {
                    UpdaterOptionalColorPreference(
                        title = tr("sys_update_ui_accent_color", "主题强调色"),
                        color = settings.accentColor,
                        fallbackPreview = defaultAccentPreview(settings.style),
                    ) { c -> update { it.copy(accentColor = c) } }
                    OverlayDropdownPreference(
                        title = tr("device3_button_material", "按钮材质"),
                        items = listOf(
                            tr("sys_update_ui_follow_style", "跟随样式默认"),
                            tr("高级材质", "高级材质"),
                            tr("柔光玻璃", "柔光玻璃"),
                        ),
                        selectedIndex = settings.buttonMaterial,
                        onSelectedIndexChange = { v -> update { it.copy(buttonMaterial = v) } },
                    )
                    PortalSlider(
                        title = tr("sys_update_ui_button_radius", "按钮圆角"),
                        value = settings.buttonCornerRadius,
                        range = 0..40,
                        default = 26,
                        suffix = " dp",
                    ) { v -> update { it.copy(buttonCornerRadius = v) } }
                    PortalSlider(
                        title = tr("sys_update_ui_button_height", "按钮高度缩放"),
                        value = settings.buttonHeightScale,
                        range = -40..60,
                        default = 0,
                        suffix = "%",
                        relative = true,
                    ) { v -> update { it.copy(buttonHeightScale = v) } }
                    PortalSlider(
                        title = tr("sys_update_ui_button_width", "按钮宽度缩放"),
                        value = settings.buttonWidthScale,
                        range = -50..20,
                        default = 0,
                        suffix = "%",
                        relative = true,
                    ) { v -> update { it.copy(buttonWidthScale = v) } }
                    PortalSlider(
                        title = tr("sys_update_ui_button_text_scale", "按钮文字缩放"),
                        value = settings.buttonTextScale,
                        range = -40..60,
                        default = 0,
                        suffix = "%",
                        relative = true,
                    ) { v -> update { it.copy(buttonTextScale = v) } }
                    PortalSlider(
                        title = tr("sys_update_ui_button_bottom_offset", "按钮底部偏移"),
                        value = settings.buttonBottomOffset,
                        range = -40..80,
                        default = 0,
                        suffix = " dp",
                        relative = true,
                    ) { v -> update { it.copy(buttonBottomOffset = v) } }
                    SwitchPreference(
                        title = tr("sys_update_ui_show_secondary_btn", "显示次要操作按钮"),
                        summary = tr("sys_update_ui_show_secondary_btn_summary", "例如更新就绪时显示“今晚更新”"),
                        checked = settings.showSecondaryButton,
                        onCheckedChange = { v -> update { it.copy(showSecondaryButton = v) } },
                    )
                    PortalSlider(
                        title = tr("sys_update_ui_progress_height", "进度条高度"),
                        value = settings.progressBarHeight,
                        range = 4..24,
                        default = 8,
                        suffix = " dp",
                    ) { v -> update { it.copy(progressBarHeight = v) } }
                    SwitchPreference(
                        title = tr("sys_update_ui_progress_percent", "显示进度百分比"),
                        checked = settings.showProgressPercentage,
                        onCheckedChange = { v -> update { it.copy(showProgressPercentage = v) } },
                    )
                }
            }

            // Behavior & Reset
            item {
                Group(tr("sys_update_ui_group_behavior", "行为与布局")) {
                    SwitchPreference(
                        title = tr("sys_update_ui_compact_layout", "紧凑布局"),
                        summary = tr("sys_update_ui_compact_layout_summary", "收紧头部与卡片间距，同屏展示更多更新日志"),
                        checked = settings.compactLayout,
                        onCheckedChange = { v -> update { it.copy(compactLayout = v) } },
                    )
                    SwitchPreference(
                        title = tr("sys_update_ui_seven_tap", "保留连点 7 次解锁扩展功能"),
                        summary = tr("sys_update_ui_seven_tap_summary", "点击自定义头部标识区域可正常解锁手动选择安装包等菜单项"),
                        checked = settings.preserveSevenTapUnlock,
                        onCheckedChange = { v -> update { it.copy(preserveSevenTapUnlock = v) } },
                    )
                    SharedViewArrowPreference(
                        title = tr("sys_update_ui_reset", "恢复当前样式默认参数"),
                        summary = tr("sys_update_ui_reset_summary", "保留总开关与样式选择，重置所有外观与排版参数"),
                        onClick = { confirmReset = true },
                    )
                }
            }
        }
    }

    editingTextField?.let { field ->
        val (title, current) = when (field) {
            UpdaterTextField.TOP_BAR_TITLE -> tr("sys_update_ui_topbar_title", "自定义顶部栏标题") to settings.topBarTitle
            UpdaterTextField.HERO_PRIMARY -> tr("sys_update_ui_hero_primary", "自定义主标题 / 版本大字") to settings.heroPrimaryText
            UpdaterTextField.HERO_SECONDARY -> tr("sys_update_ui_hero_secondary", "自定义副标题 / 品牌名") to settings.heroSecondaryText
            UpdaterTextField.DEVICE_NAME -> tr("sys_update_ui_custom_device", "自定义机型名称") to settings.customDeviceName
            UpdaterTextField.VERSION_TEXT -> tr("device3_custom_version", "自定义版本号") to settings.customVersionText
        }
        DeviceProfileFieldDialog(
            title = title,
            current = current,
            inputLabel = tr("device3_version_default_hint", "留空时保持系统默认"),
            onDismiss = { editingTextField = null },
            onSave = { value ->
                update {
                    when (field) {
                        UpdaterTextField.TOP_BAR_TITLE -> it.copy(topBarTitle = value)
                        UpdaterTextField.HERO_PRIMARY -> it.copy(heroPrimaryText = value)
                        UpdaterTextField.HERO_SECONDARY -> it.copy(heroSecondaryText = value)
                        UpdaterTextField.DEVICE_NAME -> it.copy(customDeviceName = value)
                        UpdaterTextField.VERSION_TEXT -> it.copy(customVersionText = value)
                    }
                }
                editingTextField = null
            },
        )
    }

    if (confirmReset) {
        WindowDialog(show = true, onDismissRequest = { confirmReset = false }) {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(tr("sys_update_ui_reset", "恢复当前样式默认参数"), style = MiuixTheme.textStyles.title3)
                Text(tr("sys_update_ui_reset_confirm", "确定将系统更新界面的外观与排版参数重置为默认值？"), style = MiuixTheme.textStyles.body2)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    GlassDialogButton(onClick = { confirmReset = false }, modifier = Modifier.weight(1f)) {
                        Text(tr("取消", "取消"))
                    }
                    GlassDialogButton(
                        onClick = {
                            val keepEnabled = settings.enabled
                            val keepStyle = settings.style
                            update { SystemUpdateUiSettings(enabled = keepEnabled, style = keepStyle) }
                            confirmReset = false
                        },
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(tr("确认", "确认"))
                    }
                }
            }
        }
    }
}

private enum class UpdaterTextField {
    TOP_BAR_TITLE,
    HERO_PRIMARY,
    HERO_SECONDARY,
    DEVICE_NAME,
    VERSION_TEXT,
}

@Composable
private fun SystemUpdateUiPreviewCard(
    settings: SystemUpdateUiSettings,
    titleBarBlurEnabled: Boolean,
) {
    var previewState by remember { mutableIntStateOf(0) } // 0 = Up-to-date, 1 = Available, 2 = Downloading
    val systemDark = isSystemInDarkTheme()
    val dark = when (settings.themeMode) {
        UPDATER_THEME_LIGHT -> false
        UPDATER_THEME_DARK -> true
        else -> systemDark
    }
    val isColorOs = settings.style == SYSTEM_UPDATE_UI_STYLE_COLOROS
    val isIos = settings.style == SYSTEM_UPDATE_UI_STYLE_IOS
    val isOneUi = settings.style == SYSTEM_UPDATE_UI_STYLE_ONEUI
    val isDarkSurface = isColorOs || dark
    val accent = Color(if (settings.accentColor != 0) settings.accentColor else defaultAccentPreview(settings.style))
    val bgPrimary = Color(if (settings.ambientPrimaryColor != 0) settings.ambientPrimaryColor else defaultAmbientPreviewPrimary(settings.style))
    val bgSecondary = Color(if (settings.ambientSecondaryColor != 0) settings.ambientSecondaryColor else defaultAmbientPreviewSecondary(settings.style))
    val baseBg = when {
        settings.backgroundMode == UPDATER_BG_MODE_PURE_COLOR -> Color(settings.backgroundPureColor)
        isColorOs -> Color(0xFF141236)
        isOneUi -> if (dark) Color(0xFF1A1717) else Color(0xFFF3F3F5)
        else -> if (dark) Color(0xFF000000) else Color(0xFFF2F2F7)
    }
    val textOnBg = if (isDarkSurface) Color.White else Color(0xFF141418)
    val cardBase = Color(
        if (settings.cardColor != 0) settings.cardColor else when {
            isColorOs -> 0xFF1F1D30.toInt()
            isOneUi -> if (dark) 0xFF252528.toInt() else 0xFFFCFCFF.toInt()
            else -> if (dark) 0xFF1C1C1E.toInt() else 0xFFFFFFFF.toInt()
        },
    ).copy(alpha = if (isIos) 1f else (settings.cardOpacity / 100f).coerceIn(0.18f, 1f))

    val logoBitmap = remember(isDarkSurface, settings.logoColorMode) {
        val w = 420
        val h = (w / HyperOsUpdaterLogo.ASPECT_RATIO).toInt().coerceAtLeast(32)
        Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { bmp ->
            val d = HyperOsUpdaterLogo.createDrawable(isDarkSurface, settings.logoColorMode)
            d.setBounds(0, 0, w, h)
            d.draw(Canvas(bmp))
        }
    }

    Card(Modifier.fillMaxWidth(), cornerRadius = 22.5.dp) {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(
                    0 to tr("sys_update_ui_preview_idle", "已是最新"),
                    1 to tr("sys_update_ui_preview_available", "发现更新"),
                    2 to tr("sys_update_ui_preview_downloading", "下载进度"),
                ).forEach { (idx, label) ->
                    val selected = previewState == idx
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(12.dp))
                            .background(
                                if (selected) MiuixTheme.colorScheme.primary.copy(alpha = 0.16f)
                                else MiuixTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                            )
                            .clickable { previewState = idx }
                            .padding(vertical = 7.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            label,
                            style = MiuixTheme.textStyles.footnote1,
                            color = if (selected) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(220.dp)
                    .clip(RoundedCornerShape(18.dp))
                    .background(baseBg),
            ) {
                val drawGlow = settings.ambientGlowEnabled && settings.ambientGlowIntensity > 0 &&
                    (!isIos || settings.ambientPrimaryColor != 0 || settings.ambientSecondaryColor != 0)
                if (drawGlow) {
                    val alpha = (settings.ambientGlowIntensity / 100f * 0.52f).coerceIn(0f, 0.85f)
                    Canvas(Modifier.fillMaxSize()) {
                        drawCircle(
                            brush = Brush.radialGradient(
                                colors = listOf(bgPrimary.copy(alpha = alpha), Color.Transparent),
                                center = Offset(size.width * 0.62f, size.height * 0.48f),
                                radius = size.width * 0.48f,
                            ),
                            radius = size.width * 0.48f,
                            center = Offset(size.width * 0.62f, size.height * 0.48f),
                        )
                        drawCircle(
                            brush = Brush.radialGradient(
                                colors = listOf(bgSecondary.copy(alpha = alpha), Color.Transparent),
                                center = Offset(size.width * 0.36f, size.height * 0.64f),
                                radius = size.width * 0.44f,
                            ),
                            radius = size.width * 0.44f,
                            center = Offset(size.width * 0.36f, size.height * 0.64f),
                        )
                    }
                }

                if (titleBarBlurEnabled) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(42.dp)
                            .background(
                                Brush.verticalGradient(
                                    colors = listOf(
                                        baseBg.copy(alpha = 0.72f),
                                        baseBg.copy(alpha = 0.28f),
                                        Color.Transparent,
                                    ),
                                ),
                            ),
                    )
                }

                Column(
                    modifier = Modifier.fillMaxSize().padding(14.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.SpaceBetween,
                ) {
                    // Native system title bar preview
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "‹",
                            color = textOnBg,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Medium,
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            if (settings.showTopBarTitle) settings.topBarTitle.ifBlank { tr("系统更新", "系统更新") } else "",
                            modifier = Modifier.weight(1f),
                            color = textOnBg,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            textAlign = TextAlign.Start,
                        )
                        Text(
                            "⋮",
                            color = textOnBg,
                            fontSize = 14.sp,
                        )
                    }

                    // Mini content per style & state
                    if (isIos && previewState != 0) {
                        // Authentic iOS 26 single-card update view
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(settings.cardCornerRadius.coerceIn(8, 22).dp))
                                .background(cardBase)
                                .border(0.7.dp, textOnBg.copy(alpha = 0.08f), RoundedCornerShape(settings.cardCornerRadius.coerceIn(8, 22).dp))
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                Box(
                                    modifier = Modifier
                                        .size(36.dp)
                                        .clip(RoundedCornerShape(9.dp))
                                        .background(Brush.linearGradient(listOf(Color(0xFF7AE5E6), accent, Color(0xFF1946D2)))),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text("4", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                                }
                                Column {
                                    Text(
                                        settings.heroPrimaryText.ifBlank { "HyperOS 4" },
                                        color = textOnBg,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Bold,
                                    )
                                    Text("1.22 GB", color = textOnBg.copy(alpha = 0.6f), fontSize = 10.sp)
                                }
                            }
                            if (previewState == 2) {
                                Box(
                                    Modifier
                                        .fillMaxWidth()
                                        .height((settings.progressBarHeight / 2f).coerceIn(3f, 10f).dp)
                                        .clip(CircleShape)
                                        .background(textOnBg.copy(alpha = 0.16f)),
                                ) {
                                    Box(Modifier.fillMaxWidth(0.64f).fillMaxHeight().clip(CircleShape).background(accent))
                                }
                            } else {
                                Text(
                                    tr("sys_update_ui_preview_ios_desc", "包含全新视觉优化与系统稳定性提升…"),
                                    color = textOnBg.copy(alpha = 0.8f),
                                    fontSize = 10.sp,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(28.dp)
                                    .clip(RoundedCornerShape(settings.buttonCornerRadius.coerceIn(6, 18).dp))
                                    .background(accent),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    tr("sys_update_ui_download_install", "下载并安装"),
                                    color = Color.White,
                                    fontSize = 10.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                        }
                        Spacer(Modifier.height(2.dp))
                    } else {
                        // Hero (official Xiaomi HyperOS logo!)
                        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            if (isColorOs) {
                                Text(
                                    settings.heroPrimaryText.ifBlank { "4" },
                                    color = textOnBg,
                                    fontSize = 32.sp,
                                    fontWeight = FontWeight.Bold,
                                )
                            }
                            if (settings.heroPrimaryText.isNotBlank() && !isColorOs) {
                                Text(settings.heroPrimaryText, color = textOnBg, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                            } else {
                                Image(
                                    bitmap = logoBitmap.asImageBitmap(),
                                    contentDescription = "HyperOS",
                                    modifier = Modifier.width(if (isColorOs) 108.dp else 138.dp).height(if (isColorOs) 16.dp else 20.dp),
                                    contentScale = ContentScale.Fit,
                                )
                            }
                            if (previewState == 0 && (isOneUi || isIos)) {
                                Text(
                                    settings.customVersionText.ifBlank { "OS4.0.1.0" },
                                    color = textOnBg.copy(alpha = 0.65f),
                                    fontSize = 10.sp,
                                )
                                if (isIos) {
                                    Text(
                                        tr("sys_update_ui_preview_idle", "已是最新"),
                                        color = textOnBg.copy(alpha = 0.55f),
                                        fontSize = 9.5.sp,
                                    )
                                }
                            }
                        }

                        // Bottom area: OneUI & iOS idle -> clean single pill CTA (NO ColorOS card!)
                        if ((isOneUi || isIos) && previewState == 0) {
                            Box(
                                modifier = Modifier
                                    .width(if (isOneUi) 136.dp else 180.dp)
                                    .height(30.dp)
                                    .clip(RoundedCornerShape(settings.buttonCornerRadius.coerceIn(4, 20).dp))
                                    .background(if (settings.accentColor != 0) accent else if (isOneUi && dark) Color(0xFFA5ADC4) else accent),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(tr("sys_update_ui_check_btn", "检查更新"), color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Medium)
                            }
                        } else {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(settings.cardCornerRadius.coerceIn(4, 22).dp))
                                    .background(cardBase)
                                    .border(0.7.dp, Color.White.copy(alpha = 0.16f), RoundedCornerShape(settings.cardCornerRadius.coerceIn(4, 22).dp))
                                    .padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                val title = when (previewState) {
                                    1 -> tr("sys_update_ui_preview_ver_title", "软件版本")
                                    2 -> tr("sys_update_ui_preview_dl_title", "正在下载更新")
                                    else -> tr("sys_update_ui_preview_idle", "已是最新")
                                }
                                Text(title, color = textOnBg, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                                Text(
                                    settings.customVersionText.ifBlank { "OS4.0.1.0 | 1.2 GB" },
                                    color = textOnBg.copy(alpha = 0.72f),
                                    fontSize = 10.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (previewState == 2) {
                                    Box(
                                        Modifier
                                            .fillMaxWidth()
                                            .height((settings.progressBarHeight / 2f).coerceIn(3f, 10f).dp)
                                            .clip(CircleShape)
                                            .background(textOnBg.copy(alpha = 0.18f)),
                                    ) {
                                        Box(Modifier.fillMaxWidth(0.64f).fillMaxHeight().clip(CircleShape).background(accent))
                                    }
                                } else {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(26.dp)
                                            .clip(RoundedCornerShape(settings.buttonCornerRadius.coerceIn(4, 18).dp))
                                            .background(if (previewState == 0 && isColorOs) Color(0xFFE8EAEE) else accent),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Text(
                                            if (previewState == 0) tr("sys_update_ui_check_btn", "检查更新")
                                            else tr("sys_update_ui_download_install", "下载并安装"),
                                            color = if (previewState == 0 && isColorOs) Color(0xFF141418) else Color.White,
                                            fontSize = 10.5.sp,
                                            fontWeight = FontWeight.Medium,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun UpdaterOptionalColorPreference(
    title: String,
    color: Int,
    fallbackPreview: Int,
    onColorChange: (Int) -> Unit,
) {
    val isDefault = color == 0
    Column(Modifier.fillMaxWidth()) {
        ShortcutBackgroundColorPreference(
            title = if (isDefault) "$title · ${tr("sys_update_ui_follow_style", "跟随样式默认")}" else title,
            color = if (isDefault) fallbackPreview else color,
            onColorChange = onColorChange,
        )
        if (!isDefault) {
            SharedViewArrowPreference(
                title = tr("sys_update_ui_restore_default_color", "恢复样式默认颜色"),
                summary = String.format("#%08X", color),
                onClick = { onColorChange(0) },
            )
        }
    }
}

@Composable
private fun UpdaterAssetPreferenceGroup(
    settings: SystemUpdateUiSettings,
    baseSlot: String,
    title: String,
    isLogo: Boolean,
    update: ((SystemUpdateUiSettings) -> SystemUpdateUiSettings) -> Unit,
) {
    val slots = if (settings.independentColorModeAssets) {
        listOf(colorModeAssetKey(baseSlot, false), colorModeAssetKey(baseSlot, true))
    } else {
        listOf(baseSlot)
    }
    slots.forEach { slot ->
        key(slot) {
            val label = when {
                slot.endsWith(":light") -> "$title · ${tr("浅色", "浅色")}"
                slot.endsWith(":dark") -> "$title · ${tr("深色", "深色")}"
                else -> title
            }
            UpdaterAssetRow(
                mime = settings.assetMime(slot),
                slot = slot,
                title = label,
                isLogo = isLogo,
                update = update,
            )
        }
    }
}

@Composable
private fun UpdaterAssetRow(
    mime: String,
    slot: String,
    title: String,
    isLogo: Boolean,
    update: ((SystemUpdateUiSettings) -> SystemUpdateUiSettings) -> Unit,
) {
    val context = LocalContext.current
    var open by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<Uri?>(null) }
    var cleared by remember { mutableStateOf(false) }
    var revision by remember { mutableIntStateOf(0) }
    val file = appearanceFile(context, slot)
    val nameFile = File(context.filesDir, "settings_appearance/$slot.name")
    val savedName = remember(mime, revision) { runCatching { nameFile.readText() }.getOrDefault("").ifBlank { file.name } }
    val imported = file.isFile && mime.isNotEmpty()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            selected = uri
            cleared = false
        }
    }
    SharedViewArrowPreference(
        title = title,
        summary = if (imported) savedName else tr("未导入", "未导入"),
        onClick = {
            selected = null
            cleared = false
            open = true
        },
    )
    if (open) {
        val preview = remember(selected, cleared, revision, mime) {
            when {
                cleared -> null
                selected != null -> loadPreviewBitmap(context, selected!!)
                imported -> loadPreviewBitmap(context, Uri.fromFile(file))
                else -> null
            }
        }
        val displayName = selected?.let { appearanceAssetDisplayName(context, it) }
            ?: if (imported && !cleared) savedName else ""
        WindowDialog(show = true, onDismissRequest = { open = false }) {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(title, style = MiuixTheme.textStyles.title3)
                if (preview != null) {
                    Image(
                        bitmap = preview.asImageBitmap(),
                        contentDescription = null,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(140.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(MiuixTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)),
                        contentScale = ContentScale.Fit,
                    )
                }
                Text(
                    displayName.ifBlank {
                        tr("appearance_import_hint", "点击下方的按钮进行导入，可以导入：%s")
                            .format(if (isLogo) "PNG / JPG / WebP / SVG / XML" else "PNG / JPG / WebP")
                    },
                    style = MiuixTheme.textStyles.body2,
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    GlassDialogButton(
                        onClick = {
                            picker.launch(
                                if (isLogo) arrayOf("image/*", "image/svg+xml", "application/xml", "text/xml")
                                else arrayOf("image/*"),
                            )
                        },
                        modifier = Modifier.weight(1f),
                    ) { Text(tr("选择文件", "选择文件")) }
                    GlassDialogButton(
                        onClick = { selected = null; cleared = true },
                        modifier = Modifier.weight(1f),
                        enabled = selected != null || (imported && !cleared),
                    ) { Text(tr("清除", "清除")) }
                }
                GlassDialogButton(
                    onClick = {
                        runCatching {
                            if (cleared) {
                                check(!file.exists() || file.delete())
                                nameFile.delete()
                                update { it.withAsset(slot, "", System.currentTimeMillis()) }
                            } else {
                                selected?.let { uri ->
                                    val detectedMime = detectAppearanceMime(context, uri)
                                    val copied = copyAppearanceFile(context, slot, uri)
                                    update { it.withAsset(slot, detectedMime, copied.lastModified()) }
                                }
                            }
                            revision++
                            open = false
                        }.onFailure {
                            Toast.makeText(context, tr("导入失败", "导入失败"), Toast.LENGTH_SHORT).show()
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(tr("保存", "保存")) }
                GlassDialogButton(onClick = { open = false }, modifier = Modifier.fillMaxWidth()) {
                    Text(tr("取消", "取消"))
                }
            }
        }
    }
}

private fun loadPreviewBitmap(context: Context, uri: Uri): Bitmap? = runCatching {
    val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: return@runCatching null
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.let { return@runCatching it }
    val drawable = LogoDrawableLoader.loadBytes(context, bytes) ?: return@runCatching null
    val w = drawable.intrinsicWidth.takeIf { it > 0 }?.coerceAtMost(512) ?: 256
    val h = drawable.intrinsicHeight.takeIf { it > 0 }?.coerceAtMost(512) ?: 256
    Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { bmp ->
        val c = Canvas(bmp)
        drawable.setBounds(0, 0, w, h)
        drawable.draw(c)
    }
}.getOrNull()

private fun defaultAccentPreview(style: Int): Int = when (style) {
    SYSTEM_UPDATE_UI_STYLE_COLOROS -> 0xFF1683FF.toInt()
    SYSTEM_UPDATE_UI_STYLE_ONEUI -> 0xFF387AFF.toInt()
    else -> 0xFF007AFF.toInt()
}

private fun defaultAmbientPreviewPrimary(style: Int): Int = when (style) {
    SYSTEM_UPDATE_UI_STYLE_COLOROS -> 0xFF9364FF.toInt()
    SYSTEM_UPDATE_UI_STYLE_ONEUI -> 0xFF2452F5.toInt()
    else -> 0xFF007AFF.toInt()
}

private fun defaultAmbientPreviewSecondary(style: Int): Int = when (style) {
    SYSTEM_UPDATE_UI_STYLE_COLOROS -> 0xFFFF6A24.toInt()
    SYSTEM_UPDATE_UI_STYLE_ONEUI -> 0xFFB0642A.toInt()
    else -> 0xFF5856D6.toInt()
}
