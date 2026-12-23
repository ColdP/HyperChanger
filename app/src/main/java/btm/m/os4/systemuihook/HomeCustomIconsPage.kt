// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 btm_m
package btm.m.os4.systemuihook

import android.graphics.Bitmap
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.kyant.shapes.RoundedCornerStyle
import com.kyant.shapes.RoundedRectangle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.AddCircle
import top.yukonga.miuix.kmp.icon.symbol.Delete
import top.yukonga.miuix.kmp.icon.symbol.Hd
import top.yukonga.miuix.kmp.icon.symbol.MoreCircle
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import top.yukonga.miuix.kmp.theme.MiuixTheme
import btm.m.os4.systemuihook.InterfaceArrowPreference as ArrowPreference
import btm.m.os4.systemuihook.InterfaceSwitchPreference as SwitchPreference
import btm.m.os4.systemuihook.SeamlessCard as Card
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private fun HomeIconFitMode.label(): String = when (this) {
    HomeIconFitMode.CENTER_CROP -> tr("home_custom_icons_fit_crop", "居中裁剪")
    HomeIconFitMode.FIT_CENTER -> tr("home_custom_icons_fit_center", "完整适应")
    HomeIconFitMode.FILL -> tr("home_custom_icons_fit_fill", "拉伸填满")
}

private fun HomeIconShapeMode.label(): String = when (this) {
    HomeIconShapeMode.ORIGINAL -> tr("home_custom_icons_shape_original", "保持原始")
    HomeIconShapeMode.HYPEROS_SQUIRCLE -> tr("home_custom_icons_shape_squircle", "HyperOS 超椭圆")
    HomeIconShapeMode.ROUNDED_RECT -> tr("home_custom_icons_shape_rounded", "圆角矩形")
    HomeIconShapeMode.CIRCLE -> tr("home_custom_icons_shape_circle", "圆形")
    HomeIconShapeMode.SQUARE -> tr("home_custom_icons_shape_square", "正方形")
    HomeIconShapeMode.TEARDROP -> tr("home_custom_icons_shape_teardrop", "水滴形")
    HomeIconShapeMode.DIAMOND -> tr("home_custom_icons_shape_diamond", "菱形")
}

private fun HomeIconPackScope.label(): String = when (this) {
    HomeIconPackScope.ALL_APPS -> tr("home_custom_icons_scope_all", "所有已匹配应用")
    HomeIconPackScope.CUSTOM_CARDS_ONLY -> tr("home_custom_icons_scope_cards", "仅下方自定义应用卡片")
}

private fun HomeIconSelectionType.label(): String = when (this) {
    HomeIconSelectionType.SYSTEM -> tr("home_custom_icons_source_system", "系统默认")
    HomeIconSelectionType.ICON_PACK -> tr("home_custom_icons_source_pack", "图标包")
    HomeIconSelectionType.CUSTOM_IMAGE -> tr("home_custom_icons_source_custom", "自定义图片")
}

@Composable
internal fun HomeCustomIconsPage(
    onDesktopChanged: () -> Unit = {},
    openIconPackManager: () -> Unit = {},
    back: () -> Unit,
) {
    val context = LocalContext.current
    val service by HookApplication.service.collectAsStateWithLifecycle()
    val store = remember(context) { HomeCustomIconSettingsStore(context) }
    val scope = rememberCoroutineScope()
    val desktopChanged = onDesktopChanged

    var settings by remember { mutableStateOf(store.settings) }
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var progressText by remember { mutableStateOf<String?>(null) }

    var installedPacks by remember { mutableStateOf<List<InstalledIconPack>>(emptyList()) }
    var packsLoaded by remember { mutableStateOf(false) }
    var activeCatalog by remember { mutableStateOf<IconPackCatalog?>(null) }
    var launchableApps by remember { mutableStateOf<List<HomeLaunchableApp>>(emptyList()) }
    var appsLoaded by remember { mutableStateOf(false) }

    var showAddAppDialog by remember { mutableStateOf(false) }
    var showPackSelectorDialog by remember { mutableStateOf(false) }
    var packPickerTargetKey by remember { mutableStateOf<String?>(null) }
    var uploadTargetKey by remember { mutableStateOf<String?>(null) }
    var confirmRestore by remember { mutableStateOf(false) }
    var pendingDeleteApp by remember { mutableStateOf<HomeCustomAppIconEntry?>(null) }
    var expandedOverrideKeys by remember { mutableStateOf(setOf<String>()) }

    val multiEntryPackages = remember(launchableApps, settings.apps) {
        buildSet {
            launchableApps.groupingBy { it.packageName }.eachCount()
                .forEach { (pkg, count) -> if (count > 1) add(pkg) }
            settings.apps.groupingBy { it.packageName }.eachCount()
                .forEach { (pkg, count) -> if (count > 1) add(pkg) }
        }
    }

    // Keep state synchronized when returning from the Icon Pack Manager subpage.
    DisposableEffect(store) {
        val prefs = context.applicationContext.getSharedPreferences(REMOTE_PREFERENCE_GROUP, android.content.Context.MODE_PRIVATE)
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
            settings = store.settings
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        settings = store.settings
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }

    LaunchedEffect(service) {
        service?.let(store::syncRemote)
        settings = store.settings
    }

    val activePackIcon by produceState<Bitmap?>(null, settings.iconPackPackage, installedPacks) {
        val pkg = settings.iconPackPackage
        if (pkg.isBlank()) {
            value = null
            return@produceState
        }
        val cached = installedPacks.firstOrNull { it.packageName == pkg }?.icon
        value = cached ?: withContext(Dispatchers.IO) {
            HomeCustomIconEngine.loadAppSystemBitmap(context, pkg, 128)
        }
    }

    LaunchedEffect(Unit) {
        val packs = withContext(Dispatchers.IO) { HomeCustomIconEngine.queryInstalledIconPacks(context) }
        installedPacks = packs
        packsLoaded = true
    }

    LaunchedEffect(settings.iconPackEnabled, settings.iconPackPackage) {
        activeCatalog = if (settings.iconPackPackage.isNotBlank()) {
            withContext(Dispatchers.IO) {
                HomeCustomIconEngine.loadIconPackCatalog(context, settings.iconPackPackage)
            }
        } else {
            null
        }
    }

    fun update(transform: (HomeCustomIconSettings) -> HomeCustomIconSettings) {
        settings = store.update(service, transform)
    }

    fun updateAppEntry(entryKey: String, transform: (HomeCustomAppIconEntry) -> HomeCustomAppIconEntry) {
        update { current ->
            current.copy(
                apps = current.apps.map { entry ->
                    if (entry.entryKey == entryKey) transform(entry) else entry
                },
            )
        }
    }

    fun applyIconPackSelection(pack: InstalledIconPack?, enable: Boolean) {
        scope.launch {
            busy = true
            try {
                if (!enable || pack == null) {
                    val synced = HomeCustomIconEngine.syncAppsWithIconPack(
                        apps = settings.apps,
                        packEnabled = false,
                        catalog = null,
                        preferActivity = settings.preferActivityMatch,
                    )
                    update { current ->
                        current.copy(
                            iconPackEnabled = false,
                            iconPackPackage = pack?.packageName ?: current.iconPackPackage,
                            iconPackLabel = pack?.label ?: current.iconPackLabel,
                            apps = synced,
                        )
                    }
                } else {
                    val catalog = withContext(Dispatchers.IO) {
                        HomeCustomIconEngine.loadIconPackCatalog(context, pack.packageName)
                    }
                    activeCatalog = catalog
                    if (catalog == null) {
                        Toast.makeText(
                            context,
                            tr("home_custom_icons_pack_parse_failed", "未能解析该图标包的 appfilter.xml"),
                            Toast.LENGTH_LONG,
                        ).show()
                        return@launch
                    }
                    val synced = HomeCustomIconEngine.syncAppsWithIconPack(
                        apps = settings.apps,
                        packEnabled = true,
                        catalog = catalog,
                        preferActivity = settings.preferActivityMatch,
                    )
                    val matchedCount = synced.count {
                        it.selectionType == HomeIconSelectionType.ICON_PACK && it.selectedPackDrawable.isNotBlank()
                    }
                    update { current ->
                        current.copy(
                            iconPackEnabled = true,
                            iconPackPackage = pack.packageName,
                            iconPackLabel = pack.label,
                            apps = synced,
                        )
                    }
                    if (settings.apps.isNotEmpty()) {
                        Toast.makeText(
                            context,
                            tr("home_custom_icons_auto_matched", "已为 %d 个自定义应用自动匹配图标包图标").format(matchedCount),
                            Toast.LENGTH_SHORT,
                        ).show()
                    }
                }
            } finally {
                busy = false
            }
        }
    }

    val imagePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val targetKey = uploadTargetKey
        uploadTargetKey = null
        if (uri == null || targetKey.isNullOrBlank()) return@rememberLauncherForActivityResult
        scope.launch {
            busy = true
            try {
                val asset = withContext(Dispatchers.IO) { store.importImage(uri) }
                updateAppEntry(targetKey) { entry ->
                    entry.copy(
                        customImages = entry.customImages + asset,
                        selectionType = HomeIconSelectionType.CUSTOM_IMAGE,
                        selectedCustomImageId = asset.id,
                    )
                }
                Toast.makeText(context, tr("home_custom_icons_image_added", "已添加自定义图标"), Toast.LENGTH_SHORT).show()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                Toast.makeText(
                    context,
                    tr("home_custom_icons_image_add_failed", "导入图片失败：%s").format(e.message.orEmpty()),
                    Toast.LENGTH_LONG,
                ).show()
            } finally {
                busy = false
            }
        }
    }

    fun runApply() {
        if (busy) return
        scope.launch {
            busy = true
            progressText = tr("home_custom_icons_preparing", "正在准备图标资源...")
            try {
                val snapshot = settings
                val result = withContext(Dispatchers.IO) {
                    HomeCustomIconEngine.applyCustomIcons(context, store, snapshot) { done, total ->
                        if (done == 1 || done == total || done % 8 == 0) {
                            progressText = tr("home_custom_icons_building_progress", "正在生成图标 (%d/%d)...").format(done, total)
                        }
                    }
                }
                update {
                    it.copy(
                        lastAppliedCount = result.totalApplied,
                        lastAppliedAt = System.currentTimeMillis(),
                    )
                }
                desktopChanged()
                Toast.makeText(
                    context,
                    if (result.dynamicApplied > 0) {
                        tr("home_custom_icons_apply_success_dynamic", "已应用 %d 个图标（含 %d 个动态图标）")
                            .format(result.totalApplied, result.dynamicApplied)
                    } else {
                        tr("home_custom_icons_apply_success", "已应用 %d 个图标").format(result.totalApplied)
                    },
                    Toast.LENGTH_LONG,
                ).show()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                Toast.makeText(
                    context,
                    tr("home_custom_icons_apply_failed", "应用失败：%s").format(e.message.orEmpty()),
                    Toast.LENGTH_LONG,
                ).show()
            } finally {
                progressText = null
                busy = false
            }
        }
    }

    fun runRestore() {
        if (busy) return
        scope.launch {
            busy = true
            progressText = tr("home_custom_icons_restoring", "正在恢复系统默认图标...")
            try {
                withContext(Dispatchers.IO) {
                    HomeCustomIconEngine.restoreSystemIcons(
                        clearCache = settings.clearLauncherCache,
                        restartLauncher = settings.autoRestartLauncher,
                    )
                }
                update { it.copy(lastAppliedCount = 0, lastAppliedAt = 0L) }
                desktopChanged()
                Toast.makeText(context, tr("home_custom_icons_restore_success", "已恢复系统默认图标"), Toast.LENGTH_LONG).show()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                Toast.makeText(
                    context,
                    tr("home_custom_icons_restore_failed", "恢复失败：%s").format(e.message.orEmpty()),
                    Toast.LENGTH_LONG,
                ).show()
            } finally {
                progressText = null
                busy = false
            }
        }
    }

    AppPage(
        tr("home_custom_icons_title", "桌面图标自定义"),
        back,
        restartScopes = setOf(ScopeApplication.DESKTOP),
        header = {
            SoftGlassHeaderTabs(
                tabs = listOf(
                    tr("home_custom_icons_tab_apps", "应用与图标包"),
                    tr("home_custom_icons_tab_render", "渲染与外观"),
                    tr("home_custom_icons_tab_advanced", "主题与高级"),
                ),
                selected = tab,
                onSelected = { if (!busy) tab = it },
            )
        },
    ) { padding, scroll ->
        AppList(padding, scroll, 28) {
            when (tab) {
                0 -> {
                    item(key = "status_actions") {
                        HomeCustomIconsStatusCard(
                            settings = settings,
                            activePackIcon = activePackIcon,
                            busy = busy,
                            progressText = progressText,
                            onApply = ::runApply,
                            onRestore = { confirmRestore = true },
                        )
                    }
                    item(key = "icon_pack_group") {
                        Group(tr("home_custom_icons_pack_group", "图标包")) {
                            SwitchPreference(
                                title = tr("home_custom_icons_pack_enable", "启用图标包"),
                                summary = tr(
                                    "home_custom_icons_pack_enable_summary",
                                    "全局应用图标包并自动匹配下方卡片；关闭时仍可在单应用卡片或管理图标包中为单个应用选用图标包图标",
                                ),
                                checked = settings.iconPackEnabled,
                                enabled = !busy,
                                onCheckedChange = { enabled ->
                                    if (!enabled) {
                                        applyIconPackSelection(null, enable = false)
                                    } else {
                                        val existing = installedPacks.firstOrNull { it.packageName == settings.iconPackPackage }
                                        if (existing != null) {
                                            applyIconPackSelection(existing, enable = true)
                                        } else {
                                            showPackSelectorDialog = true
                                        }
                                    }
                                },
                            )
                            ArrowPreference(
                                title = tr("home_custom_icons_select_pack", "选择图标包"),
                                summary = if (settings.iconPackPackage.isNotBlank()) {
                                    "${settings.iconPackLabel.ifBlank { settings.iconPackPackage }} (${settings.iconPackPackage})"
                                } else {
                                    tr("home_custom_icons_no_pack_selected", "尚未选择图标包")
                                },
                                startAction = activePackIcon?.let { iconBmp ->
                                    {
                                        Image(
                                            bitmap = iconBmp.asImageBitmap(),
                                            contentDescription = settings.iconPackLabel,
                                            modifier = Modifier
                                                .size(28.dp)
                                                .clip(RoundedRectangle(7.dp, RoundedCornerStyle.Continuous)),
                                            contentScale = ContentScale.Crop,
                                        )
                                    }
                                },
                                enabled = !busy,
                                onClick = { showPackSelectorDialog = true },
                            )
                            SharedViewArrowPreference(
                                title = tr("home_custom_icons_manage_packs", "管理图标包"),
                                summary = tr(
                                    "home_custom_icons_manage_packs_summary",
                                    "预览与搜索图标包内所有图标，并可快速指定给任意应用",
                                ),
                                enabled = !busy,
                                onClick = openIconPackManager,
                            )
                            AnimatedVisibility(
                                visible = settings.iconPackEnabled && settings.iconPackPackage.isNotBlank(),
                                enter = fadeIn(tween(180)) + scaleIn(tween(180), initialScale = .96f),
                                exit = fadeOut(tween(140)) + scaleOut(tween(140), targetScale = .96f),
                            ) {
                                Column {
                                    val scopes = HomeIconPackScope.entries
                                    OverlayDropdownPreference(
                                        title = tr("home_custom_icons_pack_scope", "图标包生效范围"),
                                        items = scopes.map { it.label() },
                                        selectedIndex = scopes.indexOf(settings.iconPackScope).coerceAtLeast(0),
                                        enabled = !busy,
                                        onSelectedIndexChange = { idx ->
                                            update { it.copy(iconPackScope = scopes[idx]) }
                                        },
                                    )
                                    SwitchPreference(
                                        title = tr("home_custom_icons_prefer_activity", "优先匹配启动 Activity"),
                                        summary = tr(
                                            "home_custom_icons_prefer_activity_summary",
                                            "优先按完整组件名匹配图标，未命中时回退按应用包名匹配",
                                        ),
                                        checked = settings.preferActivityMatch,
                                        enabled = !busy,
                                        onCheckedChange = { value ->
                                            val synced = HomeCustomIconEngine.syncAppsWithIconPack(
                                                apps = settings.apps,
                                                packEnabled = settings.iconPackEnabled,
                                                catalog = activeCatalog,
                                                preferActivity = value,
                                            )
                                            update { it.copy(preferActivityMatch = value, apps = synced) }
                                        },
                                    )
                                    if (settings.apps.isNotEmpty()) {
                                        ArrowPreference(
                                            title = tr("home_custom_icons_resync_cards", "重新同步卡片到当前图标包"),
                                            summary = tr(
                                                "home_custom_icons_resync_cards_summary",
                                                "将下方在图标包中存在的应用全部自动切换为图标包图标",
                                            ),
                                            enabled = !busy,
                                            onClick = {
                                                val pack = installedPacks.firstOrNull { it.packageName == settings.iconPackPackage }
                                                    ?: InstalledIconPack(settings.iconPackPackage, settings.iconPackLabel, null)
                                                applyIconPackSelection(pack, enable = true)
                                            },
                                        )
                                    }
                                }
                            }
                        }
                    }
                    item(key = "custom_apps_header") {
                        Group(tr("home_custom_icons_cards_section", "自定义应用图标 (%d)").format(settings.apps.size)) {
                            ArrowPreference(
                                title = tr("home_custom_icons_add_app", "添加应用"),
                                summary = tr("home_custom_icons_add_app_summary", "选择已安装的应用并创建独立图标卡片"),
                                enabled = !busy,
                                onClick = {
                                    showAddAppDialog = true
                                    if (!appsLoaded) {
                                        scope.launch {
                                            launchableApps = withContext(Dispatchers.IO) {
                                                HomeCustomIconEngine.queryLaunchableApps(context)
                                            }
                                            appsLoaded = true
                                        }
                                    }
                                },
                            )
                        }
                    }
                    if (settings.apps.isEmpty()) {
                        item(key = "empty_apps_hint") {
                            Card(Modifier.fillMaxWidth(), cornerRadius = 26.dp, insideMargin = PaddingValues(18.dp)) {
                                Column(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalAlignment = Alignment.Start,
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Text(
                                        text = tr("home_custom_icons_empty_cards", "还没有添加自定义图标的应用"),
                                        style = MiuixTheme.textStyles.body1,
                                        fontWeight = FontWeight.Medium,
                                        textAlign = TextAlign.Start,
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                    Text(
                                        text = tr(
                                            "home_custom_icons_empty_cards_hint",
                                            "点击上方“添加应用”创建独立图标卡片，可上传多张图片或从图标包中自由切换",
                                        ),
                                        style = MiuixTheme.textStyles.body2,
                                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                        textAlign = TextAlign.Start,
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                }
                            }
                        }
                    } else {
                        items(settings.apps, key = { "card_${it.entryKey}" }) { entry ->
                            val entryKey = entry.entryKey
                            HomeCustomAppIconCard(
                                entry = entry,
                                showActivitySubtitle = entry.packageName in multiEntryPackages,
                                settings = settings,
                                store = store,
                                catalog = activeCatalog,
                                activePackIcon = activePackIcon,
                                busy = busy,
                                overrideExpanded = entryKey in expandedOverrideKeys,
                                onToggleOverrideExpanded = {
                                    expandedOverrideKeys = if (entryKey in expandedOverrideKeys) {
                                        expandedOverrideKeys - entryKey
                                    } else {
                                        expandedOverrideKeys + entryKey
                                    }
                                },
                                onSelectSystem = {
                                    updateAppEntry(entryKey) {
                                        it.copy(selectionType = HomeIconSelectionType.SYSTEM)
                                    }
                                },
                                onSelectIconPack = { packPkg, matchedDrawable ->
                                    if (packPkg.isNotBlank() && matchedDrawable.isNotBlank()) {
                                        updateAppEntry(entryKey) {
                                            it.copy(
                                                selectionType = HomeIconSelectionType.ICON_PACK,
                                                selectedPackPackage = packPkg,
                                                selectedPackDrawable = matchedDrawable,
                                                packAutoSelected = false,
                                            )
                                        }
                                    } else {
                                        packPickerTargetKey = entryKey
                                    }
                                },
                                onBrowseIconPack = {
                                    packPickerTargetKey = entryKey
                                },
                                onSelectCustomImage = { assetId ->
                                    updateAppEntry(entryKey) {
                                        it.copy(
                                            selectionType = HomeIconSelectionType.CUSTOM_IMAGE,
                                            selectedCustomImageId = assetId,
                                        )
                                    }
                                },
                                onAddCustomImage = {
                                    uploadTargetKey = entryKey
                                    imagePicker.launch(arrayOf("image/*"))
                                },
                                onDeleteCustomImage = { assetId ->
                                    store.deleteAsset(assetId)
                                    updateAppEntry(entryKey) { current ->
                                        val remaining = current.customImages.filterNot { it.id == assetId }
                                        val wasSelected = current.selectionType == HomeIconSelectionType.CUSTOM_IMAGE &&
                                            current.selectedCustomImageId == assetId
                                        val nextCustomId = if (current.selectedCustomImageId == assetId) {
                                            remaining.lastOrNull()?.id.orEmpty()
                                        } else {
                                            current.selectedCustomImageId
                                        }
                                        val nextType = when {
                                            !wasSelected -> current.selectionType
                                            nextCustomId.isNotEmpty() -> HomeIconSelectionType.CUSTOM_IMAGE
                                            settings.iconPackEnabled && current.selectedPackDrawable.isNotBlank() ->
                                                HomeIconSelectionType.ICON_PACK
                                            else -> HomeIconSelectionType.SYSTEM
                                        }
                                        current.copy(
                                            customImages = remaining,
                                            selectedCustomImageId = nextCustomId,
                                            selectionType = nextType,
                                        )
                                    }
                                },
                                onUpdateOverride = { transform ->
                                    updateAppEntry(entryKey) {
                                        it.copy(overrideParams = transform(it.overrideParams))
                                    }
                                },
                                onRemoveCard = {
                                    pendingDeleteApp = entry
                                },
                            )
                        }
                    }
                }

                1 -> {
                    item(key = "live_preview") {
                        HomeCustomIconsRenderPreviewCard(
                            settings = settings,
                            store = store,
                        )
                    }
                    item(key = "geometry_group") {
                        val rp = settings.renderParams
                        Group(tr("home_custom_icons_group_geometry", "分辨率与构图")) {
                            val sizes = HomeCustomIconRenderParams.ALLOWED_OUTPUT_SIZES
                            OverlayDropdownPreference(
                                title = tr("home_custom_icons_output_size", "输出分辨率"),
                                items = sizes.map { "${it} × ${it} px" },
                                selectedIndex = sizes.indexOf(rp.outputSizePx).coerceAtLeast(1),
                                onSelectedIndexChange = { idx ->
                                    update { it.copy(renderParams = rp.copy(outputSizePx = sizes[idx])) }
                                },
                            )
                            val fitModes = HomeIconFitMode.entries
                            OverlayDropdownPreference(
                                title = tr("home_custom_icons_fit_mode", "图片适配方式"),
                                items = fitModes.map { it.label() },
                                selectedIndex = fitModes.indexOf(rp.fitMode).coerceAtLeast(0),
                                onSelectedIndexChange = { idx ->
                                    update { it.copy(renderParams = rp.copy(fitMode = fitModes[idx])) }
                                },
                            )
                            ParameterIntSlide(
                                title = tr("home_custom_icons_scale", "图标缩放"),
                                value = rp.scalePercent,
                                range = 50..150,
                                suffix = "%",
                                defaultValue = 100,
                            ) { v -> update { it.copy(renderParams = rp.copy(scalePercent = v)) } }
                            ParameterIntSlide(
                                title = tr("home_custom_icons_padding", "内容内边距"),
                                value = rp.paddingPercent,
                                range = 0..35,
                                suffix = "%",
                                defaultValue = 0,
                            ) { v -> update { it.copy(renderParams = rp.copy(paddingPercent = v)) } }
                            ParameterIntSlide(
                                title = tr("home_custom_icons_offset_x", "水平偏移"),
                                value = rp.offsetXPercent,
                                range = -30..30,
                                suffix = "%",
                                defaultValue = 0,
                            ) { v -> update { it.copy(renderParams = rp.copy(offsetXPercent = v)) } }
                            ParameterIntSlide(
                                title = tr("home_custom_icons_offset_y", "垂直偏移"),
                                value = rp.offsetYPercent,
                                range = -30..30,
                                suffix = "%",
                                defaultValue = 0,
                            ) { v -> update { it.copy(renderParams = rp.copy(offsetYPercent = v)) } }
                            ParameterIntSlide(
                                title = tr("home_custom_icons_rotation", "旋转角度"),
                                value = rp.rotationDegrees,
                                range = -180..180,
                                suffix = "°",
                                defaultValue = 0,
                            ) { v -> update { it.copy(renderParams = rp.copy(rotationDegrees = v)) } }
                        }
                    }
                    item(key = "shape_group") {
                        val rp = settings.renderParams
                        Group(tr("home_custom_icons_group_shape", "形状、底色与描边")) {
                            val shapes = HomeIconShapeMode.entries
                            OverlayDropdownPreference(
                                title = tr("home_custom_icons_shape_mode", "图标裁剪形状"),
                                items = shapes.map { it.label() },
                                selectedIndex = shapes.indexOf(rp.shapeMode).coerceAtLeast(0),
                                onSelectedIndexChange = { idx ->
                                    update { it.copy(renderParams = rp.copy(shapeMode = shapes[idx])) }
                                },
                            )
                            AnimatedVisibility(visible = rp.shapeMode == HomeIconShapeMode.ROUNDED_RECT) {
                                ParameterIntSlide(
                                    title = tr("home_custom_icons_corner_radius", "圆角比例"),
                                    value = rp.cornerRadiusPercent,
                                    range = 0..50,
                                    suffix = "%",
                                    defaultValue = 22,
                                ) { v -> update { it.copy(renderParams = rp.copy(cornerRadiusPercent = v)) } }
                            }
                            SwitchPreference(
                                title = tr("home_custom_icons_bg_enable", "填充背景底色"),
                                summary = tr("home_custom_icons_bg_enable_summary", "为透明或带内边距的图标填充自定义底色"),
                                checked = rp.backgroundEnabled,
                                onCheckedChange = { v -> update { it.copy(renderParams = rp.copy(backgroundEnabled = v)) } },
                            )
                            AnimatedVisibility(visible = rp.backgroundEnabled) {
                                ShortcutBackgroundColorPreference(
                                    title = tr("home_custom_icons_bg_color", "背景底色"),
                                    color = rp.backgroundColor,
                                    onColorChange = { c -> update { it.copy(renderParams = rp.copy(backgroundColor = c)) } },
                                )
                            }
                            SwitchPreference(
                                title = tr("home_custom_icons_border_enable", "启用图标描边"),
                                checked = rp.borderEnabled,
                                onCheckedChange = { v -> update { it.copy(renderParams = rp.copy(borderEnabled = v)) } },
                            )
                            AnimatedVisibility(visible = rp.borderEnabled) {
                                Column {
                                    ParameterIntSlide(
                                        title = tr("home_custom_icons_border_width", "描边粗细"),
                                        value = rp.borderWidthPercent,
                                        range = 1..12,
                                        suffix = "%",
                                        defaultValue = 3,
                                    ) { v -> update { it.copy(renderParams = rp.copy(borderWidthPercent = v)) } }
                                    ShortcutBackgroundColorPreference(
                                        title = tr("home_custom_icons_border_color", "描边颜色"),
                                        color = rp.borderColor,
                                        onColorChange = { c -> update { it.copy(renderParams = rp.copy(borderColor = c)) } },
                                    )
                                }
                            }
                            SwitchPreference(
                                title = tr("home_custom_icons_shadow_enable", "启用图标投影"),
                                checked = rp.shadowEnabled,
                                onCheckedChange = { v -> update { it.copy(renderParams = rp.copy(shadowEnabled = v)) } },
                            )
                            AnimatedVisibility(visible = rp.shadowEnabled) {
                                Column {
                                    ParameterIntSlide(
                                        title = tr("home_custom_icons_shadow_radius", "投影扩散半径"),
                                        value = rp.shadowRadiusPercent,
                                        range = 1..20,
                                        suffix = "%",
                                        defaultValue = 8,
                                    ) { v -> update { it.copy(renderParams = rp.copy(shadowRadiusPercent = v)) } }
                                    ParameterIntSlide(
                                        title = tr("home_custom_icons_shadow_alpha", "投影不透明度"),
                                        value = rp.shadowAlphaPercent,
                                        range = 0..100,
                                        suffix = "%",
                                        defaultValue = 35,
                                    ) { v -> update { it.copy(renderParams = rp.copy(shadowAlphaPercent = v)) } }
                                }
                            }
                        }
                    }
                    item(key = "color_group") {
                        val rp = settings.renderParams
                        Group(tr("home_custom_icons_group_color", "色彩与滤镜")) {
                            ParameterIntSlide(
                                title = tr("home_custom_icons_brightness", "亮度"),
                                value = rp.brightness,
                                range = -100..100,
                                defaultValue = 0,
                            ) { v -> update { it.copy(renderParams = rp.copy(brightness = v)) } }
                            ParameterIntSlide(
                                title = tr("home_custom_icons_contrast", "对比度"),
                                value = rp.contrastPercent,
                                range = 50..200,
                                suffix = "%",
                                defaultValue = 100,
                            ) { v -> update { it.copy(renderParams = rp.copy(contrastPercent = v)) } }
                            ParameterIntSlide(
                                title = tr("home_custom_icons_saturation", "饱和度"),
                                value = rp.saturationPercent,
                                range = 0..200,
                                suffix = "%",
                                defaultValue = 100,
                            ) { v -> update { it.copy(renderParams = rp.copy(saturationPercent = v)) } }
                            ParameterIntSlide(
                                title = tr("home_custom_icons_hue", "色相偏移"),
                                value = rp.hueDegrees,
                                range = -180..180,
                                suffix = "°",
                                defaultValue = 0,
                            ) { v -> update { it.copy(renderParams = rp.copy(hueDegrees = v)) } }
                            ParameterIntSlide(
                                title = tr("home_custom_icons_opacity", "整体不透明度"),
                                value = rp.opacityPercent,
                                range = 10..100,
                                suffix = "%",
                                defaultValue = 100,
                            ) { v -> update { it.copy(renderParams = rp.copy(opacityPercent = v)) } }
                            SwitchPreference(
                                title = tr("home_custom_icons_tint_enable", "统一着色滤镜"),
                                checked = rp.tintEnabled,
                                onCheckedChange = { v -> update { it.copy(renderParams = rp.copy(tintEnabled = v)) } },
                            )
                            AnimatedVisibility(visible = rp.tintEnabled) {
                                Column {
                                    ShortcutBackgroundColorPreference(
                                        title = tr("home_custom_icons_tint_color", "着色颜色"),
                                        color = rp.tintColor,
                                        onColorChange = { c -> update { it.copy(renderParams = rp.copy(tintColor = c)) } },
                                    )
                                    ParameterIntSlide(
                                        title = tr("home_custom_icons_tint_strength", "着色强度"),
                                        value = rp.tintStrengthPercent,
                                        range = 0..100,
                                        suffix = "%",
                                        defaultValue = 45,
                                    ) { v -> update { it.copy(renderParams = rp.copy(tintStrengthPercent = v)) } }
                                }
                            }
                            SwitchPreference(
                                title = tr("home_custom_icons_grayscale", "黑白灰度模式"),
                                checked = rp.grayscale,
                                onCheckedChange = { v -> update { it.copy(renderParams = rp.copy(grayscale = v)) } },
                            )
                            SwitchPreference(
                                title = tr("home_custom_icons_hq_filter", "高质量缩放采样"),
                                summary = tr("home_custom_icons_hq_filter_summary", "开启抗锯齿与双线性滤镜，关闭可保留像素风锐利边缘"),
                                checked = rp.highQualityFiltering,
                                onCheckedChange = { v -> update { it.copy(renderParams = rp.copy(highQualityFiltering = v)) } },
                            )
                            ArrowPreference(
                                title = tr("home_custom_icons_reset_render", "重置全局渲染参数"),
                                onClick = {
                                    update { it.copy(renderParams = HomeCustomIconRenderParams()) }
                                    Toast.makeText(context, tr("home_custom_icons_reset_render_done", "已重置渲染参数"), Toast.LENGTH_SHORT).show()
                                },
                            )
                        }
                    }
                }

                else -> {
                    item(key = "theme_packaging_group") {
                        Group(tr("home_custom_icons_group_theme", "主题引擎与兼容性")) {
                            SwitchPreference(
                                title = tr("home_custom_icons_preserve_default", "保留系统默认主题资源"),
                                summary = tr(
                                    "home_custom_icons_preserve_default_summary",
                                    "为未被覆盖的应用保留系统默认的图标样式与变换规则",
                                ),
                                checked = settings.preserveDefaultTheme,
                                onCheckedChange = { v -> update { it.copy(preserveDefaultTheme = v) } },
                            )
                            SwitchPreference(
                                title = tr("home_custom_icons_override_dynamic", "覆盖系统动态与分层图标"),
                                summary = tr(
                                    "home_custom_icons_override_dynamic_summary",
                                    "移除已自定义应用的动态/分层图标配置（如日历、时钟、天气等），确保自定义图标生效",
                                ),
                                checked = settings.overrideDynamicIcons,
                                onCheckedChange = { v -> update { it.copy(overrideDynamicIcons = v) } },
                            )
                            SwitchPreference(
                                title = tr("home_custom_icons_adapt_dynamic_pack", "适配图标包动态图标"),
                                summary = tr(
                                    "home_custom_icons_adapt_dynamic_pack_summary",
                                    "自动将图标包的标准动态日历与动态时钟转译为小米动态图标（MAML），在桌面实时显示日期与走针",
                                ),
                                checked = settings.adaptDynamicPackIcons,
                                onCheckedChange = { v -> update { it.copy(adaptDynamicPackIcons = v) } },
                            )
                            SwitchPreference(
                                title = tr("home_custom_icons_disable_mask", "移除系统图标蒙版与边框"),
                                summary = tr(
                                    "home_custom_icons_disable_mask_summary",
                                    "去除系统裁剪蒙版、底框及启动/返回动画时的图标圆角裁切，适合透明异形图标（切回官方主题请点恢复默认图标）",
                                ),
                                checked = settings.disableSystemMask,
                                onCheckedChange = { v -> update { it.copy(disableSystemMask = v) } },
                            )
                            SwitchPreference(
                                title = tr("home_custom_icons_write_night", "同步生成深色模式图标"),
                                summary = tr(
                                    "home_custom_icons_write_night_summary",
                                    "在主题包内额外写入 nightmode 图标变体以适配系统深色模式压暗",
                                ),
                                checked = settings.writeNightModeIcons,
                                onCheckedChange = { v -> update { it.copy(writeNightModeIcons = v) } },
                            )
                            AnimatedVisibility(visible = settings.writeNightModeIcons) {
                                ParameterIntSlide(
                                    title = tr("home_custom_icons_night_dim", "深色模式图标亮度"),
                                    value = settings.nightModeDimPercent,
                                    range = 30..100,
                                    suffix = "%",
                                    defaultValue = 82,
                                ) { v -> update { it.copy(nightModeDimPercent = v) } }
                            }
                        }
                    }
                    item(key = "apply_behavior_group") {
                        Group(tr("home_custom_icons_group_apply", "生效方式与维护")) {
                            SwitchPreference(
                                title = tr("home_custom_icons_clear_cache", "应用前清理桌面图标缓存"),
                                summary = tr("home_custom_icons_clear_cache_summary", "清除 com.miui.home 缓存以确保新图标立即刷新"),
                                checked = settings.clearLauncherCache,
                                onCheckedChange = { v -> update { it.copy(clearLauncherCache = v) } },
                            )
                            SwitchPreference(
                                title = tr("home_custom_icons_auto_restart", "应用后自动重启桌面"),
                                summary = tr("home_custom_icons_auto_restart_summary", "写入主题图标包后自动重载系统桌面生效"),
                                checked = settings.autoRestartLauncher,
                                onCheckedChange = { v -> update { it.copy(autoRestartLauncher = v) } },
                            )
                            ArrowPreference(
                                title = tr("home_custom_icons_prune_unused", "清理未使用的本地图标图片"),
                                summary = tr("home_custom_icons_prune_unused_summary", "删除不再被任何卡片引用的缓存图片文件"),
                                enabled = !busy,
                                onClick = {
                                    scope.launch {
                                        withContext(Dispatchers.IO) { store.pruneUnusedAssets(settings) }
                                        Toast.makeText(context, tr("home_custom_icons_prune_done", "清理完成"), Toast.LENGTH_SHORT).show()
                                    }
                                },
                            )
                            ArrowPreference(
                                title = tr("home_custom_icons_restore", "恢复系统图标"),
                                summary = tr("home_custom_icons_restore_summary", "还原应用自定义图标前的备份或移除自定义主题图标包"),
                                enabled = !busy,
                                onClick = { confirmRestore = true },
                            )
                        }
                    }
                }
            }
        }
    }

    HomeIconPackSelectorSheet(
        show = showPackSelectorDialog,
        packs = installedPacks,
        loaded = packsLoaded,
        selectedPackage = settings.iconPackPackage,
        onRefresh = {
            scope.launch {
                packsLoaded = false
                installedPacks = withContext(Dispatchers.IO) { HomeCustomIconEngine.queryInstalledIconPacks(context) }
                packsLoaded = true
            }
        },
        onSelect = { pack ->
            showPackSelectorDialog = false
            applyIconPackSelection(pack, enable = pack != null)
        },
        onDismiss = { showPackSelectorDialog = false },
    )

    HomeCustomIconAddAppSheet(
        show = showAddAppDialog,
        apps = launchableApps,
        loaded = appsLoaded,
        existingEntryKeys = settings.apps.map { it.entryKey }.toSet(),
        onSelect = { app ->
            val matchedDrawable = if (settings.iconPackEnabled && activeCatalog != null) {
                activeCatalog?.resolveDrawable(app.packageName, app.activityName, settings.preferActivityMatch).orEmpty()
            } else {
                ""
            }
            val newEntry = HomeCustomAppIconEntry(
                packageName = app.packageName,
                activityName = app.activityName,
                appLabel = app.label,
                selectionType = if (matchedDrawable.isNotBlank()) HomeIconSelectionType.ICON_PACK else HomeIconSelectionType.SYSTEM,
                selectedPackPackage = if (matchedDrawable.isNotBlank()) settings.iconPackPackage else "",
                selectedPackDrawable = matchedDrawable,
                packAutoSelected = matchedDrawable.isNotBlank(),
            )
            update { current ->
                if (current.apps.any { it.entryKey == app.entryKey }) current
                else current.copy(apps = listOf(newEntry) + current.apps)
            }
            showAddAppDialog = false
        },
        onDismiss = { showAddAppDialog = false },
    )

    val pickerEntry = settings.apps.firstOrNull { it.entryKey == packPickerTargetKey }
    HomeIconPackDrawablePickerSheet(
        show = packPickerTargetKey != null,
        installedPacks = installedPacks,
        initialPackPackage = pickerEntry?.selectedPackPackage?.ifBlank { settings.iconPackPackage }
            ?: settings.iconPackPackage,
        onSelectDrawable = { chosenPackPkg, drawableName ->
            val targetKey = packPickerTargetKey
            packPickerTargetKey = null
            if (!targetKey.isNullOrBlank()) {
                updateAppEntry(targetKey) {
                    it.copy(
                        selectionType = HomeIconSelectionType.ICON_PACK,
                        selectedPackPackage = chosenPackPkg,
                        selectedPackDrawable = drawableName,
                        packAutoSelected = false,
                    )
                }
            }
        },
        onDismiss = { packPickerTargetKey = null },
    )

    WindowDialog(
        show = confirmRestore,
        title = tr("home_custom_icons_restore", "恢复系统图标"),
        summary = tr("home_custom_icons_restore_confirm", "确定恢复系统默认桌面图标？您的自定义应用卡片和已上传图片将被保留。"),
        onDismissRequest = { if (!busy) confirmRestore = false },
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            GlassDialogButton(
                onClick = { confirmRestore = false },
                modifier = Modifier.weight(1f),
                enabled = !busy,
            ) { Text(tr("取消", "取消")) }
            GlassDialogButton(
                onClick = {
                    confirmRestore = false
                    runRestore()
                },
                modifier = Modifier.weight(1f),
                enabled = !busy,
                colors = ButtonDefaults.buttonColorsPrimary(),
            ) { Text(tr("确认", "确认")) }
        }
    }

    pendingDeleteApp?.let { target ->
        val displayName = target.appLabel.ifBlank { target.packageName }
        WindowDialog(
            show = true,
            title = tr("home_custom_icons_delete_card_title", "删除自定义应用"),
            summary = tr("home_custom_icons_delete_card_confirm", "确定删除「%s」的自定义图标卡片及已上传的图片？").format(displayName),
            onDismissRequest = { if (!busy) pendingDeleteApp = null },
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                GlassDialogButton(
                    onClick = { pendingDeleteApp = null },
                    modifier = Modifier.weight(1f),
                    enabled = !busy,
                ) { Text(tr("取消", "取消")) }
                GlassDialogButton(
                    onClick = {
                        target.customImages.forEach { store.deleteAsset(it.id) }
                        expandedOverrideKeys = expandedOverrideKeys - target.entryKey
                        update { current ->
                            current.copy(apps = current.apps.filterNot { it.entryKey == target.entryKey })
                        }
                        pendingDeleteApp = null
                    },
                    modifier = Modifier.weight(1f),
                    enabled = !busy,
                    colors = ButtonDefaults.buttonColorsPrimary(),
                ) { Text(tr("删除", "删除")) }
            }
        }
    }
}

@Composable
private fun HomeCustomIconsStatusCard(
    settings: HomeCustomIconSettings,
    activePackIcon: Bitmap?,
    busy: Boolean,
    progressText: String?,
    onApply: () -> Unit,
    onRestore: () -> Unit,
) {
    val lastAppliedText = remember(settings.lastAppliedCount, settings.lastAppliedAt) {
        if (settings.lastAppliedAt > 0L && settings.lastAppliedCount > 0) {
            val fmt = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault())
            tr("home_custom_icons_last_applied_fmt", "上次已应用 %d 个图标 · %s")
                .format(settings.lastAppliedCount, fmt.format(Date(settings.lastAppliedAt)))
        } else {
            tr("home_custom_icons_not_applied_yet", "尚未应用自定义图标（需 Root 权限写入系统主题图标包）")
        }
    }
    val usePackIcon = settings.iconPackEnabled && activePackIcon != null
    Card(Modifier.fillMaxWidth(), cornerRadius = 26.dp, insideMargin = PaddingValues(16.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(RoundedRectangle(14.dp, RoundedCornerStyle.Continuous))
                        .background(
                            if (usePackIcon) Color.Transparent
                            else MiuixTheme.colorScheme.primary.copy(alpha = 0.14f),
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    if (usePackIcon && activePackIcon != null) {
                        Image(
                            bitmap = activePackIcon.asImageBitmap(),
                            contentDescription = settings.iconPackLabel,
                            modifier = Modifier.fillMaxSize(),
                            contentScale = ContentScale.Crop,
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Rounded.Palette,
                            contentDescription = null,
                            tint = MiuixTheme.colorScheme.primary,
                            modifier = Modifier.size(24.dp),
                        )
                    }
                }
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = if (settings.iconPackEnabled && settings.iconPackLabel.isNotBlank()) {
                            tr("home_custom_icons_status_pack_active", "图标包：%s").format(settings.iconPackLabel)
                        } else {
                            tr("home_custom_icons_status_pack_inactive", "图标包未启用")
                        },
                        style = MiuixTheme.textStyles.body1,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = progressText ?: lastAppliedText,
                        style = MiuixTheme.textStyles.body2,
                        color = if (progressText != null) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                GlassDialogButton(
                    onClick = onApply,
                    modifier = Modifier.weight(1f),
                    enabled = !busy,
                    colors = ButtonDefaults.buttonColorsPrimary(),
                ) {
                    Text(
                        if (busy) tr("home_custom_icons_applying", "处理中...")
                        else tr("home_custom_icons_apply", "应用自定义图标"),
                    )
                }
                GlassDialogButton(
                    onClick = onRestore,
                    modifier = Modifier.weight(0.85f),
                    enabled = !busy,
                ) {
                    Text(tr("home_custom_icons_restore", "恢复系统图标"))
                }
            }
        }
    }
}

@Composable
private fun HomeCustomAppIconCard(
    entry: HomeCustomAppIconEntry,
    showActivitySubtitle: Boolean,
    settings: HomeCustomIconSettings,
    store: HomeCustomIconSettingsStore,
    catalog: IconPackCatalog?,
    activePackIcon: Bitmap?,
    busy: Boolean,
    overrideExpanded: Boolean,
    onToggleOverrideExpanded: () -> Unit,
    onSelectSystem: () -> Unit,
    onSelectIconPack: (packPackage: String, drawableName: String) -> Unit,
    onBrowseIconPack: () -> Unit,
    onSelectCustomImage: (String) -> Unit,
    onAddCustomImage: () -> Unit,
    onDeleteCustomImage: (String) -> Unit,
    onUpdateOverride: ((HomeIconAppOverride) -> HomeIconAppOverride) -> Unit,
    onRemoveCard: () -> Unit,
) {
    val context = LocalContext.current
    val effectivePackPkg = remember(entry.selectedPackPackage, settings.iconPackPackage) {
        entry.selectedPackPackage.ifBlank { settings.iconPackPackage }
    }
    val resolvedPackDrawable = remember(entry.selectedPackDrawable, catalog, entry.packageName, entry.activityName, settings.preferActivityMatch, effectivePackPkg, settings.iconPackPackage) {
        entry.selectedPackDrawable.ifBlank {
            if (effectivePackPkg == settings.iconPackPackage) {
                catalog?.resolveDrawable(entry.packageName, entry.activityName, settings.preferActivityMatch).orEmpty()
            } else {
                ""
            }
        }
    }

    val systemBitmap by produceState<Bitmap?>(null, entry.packageName, entry.activityName) {
        value = withContext(Dispatchers.IO) {
            HomeCustomIconEngine.loadAppSystemBitmap(context, entry.packageName, 144, entry.activityName)
        }
    }

    val packBitmap by produceState<Bitmap?>(null, effectivePackPkg, resolvedPackDrawable) {
        value = if (effectivePackPkg.isNotBlank() && resolvedPackDrawable.isNotBlank()) {
            withContext(Dispatchers.IO) {
                HomeCustomIconEngine.loadPackBitmap(context, effectivePackPkg, resolvedPackDrawable, 144)
            }
        } else {
            null
        }
    }

    val renderedPreview by produceState<Bitmap?>(
        null,
        entry.selectionType,
        entry.selectedCustomImageId,
        effectivePackPkg,
        resolvedPackDrawable,
        settings.renderParams,
        entry.overrideParams,
        systemBitmap,
        packBitmap,
    ) {
        value = withContext(Dispatchers.IO) {
            val raw: Bitmap? = when (entry.selectionType) {
                HomeIconSelectionType.SYSTEM -> return@withContext systemBitmap
                HomeIconSelectionType.ICON_PACK -> {
                    if (effectivePackPkg.isNotBlank() && resolvedPackDrawable.isNotBlank()) {
                        packBitmap ?: HomeCustomIconEngine.loadPackBitmap(context, effectivePackPkg, resolvedPackDrawable, 160)
                    } else {
                        null
                    }
                }
                HomeIconSelectionType.CUSTOM_IMAGE -> {
                    if (entry.selectedCustomImageId.isNotBlank()) {
                        store.loadAssetBitmap(entry.selectedCustomImageId, 192)
                    } else {
                        null
                    }
                }
            }
            if (raw != null) {
                HomeCustomIconEngine.renderCustomIconBitmap(
                    source = raw,
                    globalParams = settings.renderParams,
                    appOverride = entry.overrideParams,
                    overrideSizePx = 144,
                )
            } else {
                systemBitmap
            }
        }
    }

    val appTitle by produceState(
        entry.appLabel.ifBlank { entry.packageName },
        entry.packageName,
        entry.activityName,
        entry.appLabel,
    ) {
        value = withContext(Dispatchers.IO) {
            HomeCustomIconEngine.resolveLocalizedAppLabel(
                context = context,
                packageName = entry.packageName,
                fallback = entry.appLabel,
                activityName = entry.activityName,
            )
        }
    }
    val previewShape = remember { RoundedRectangle(14.dp, RoundedCornerStyle.Continuous) }

    Card(Modifier.fillMaxWidth(), cornerRadius = 26.dp, insideMargin = PaddingValues(14.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(54.dp)
                        .clip(previewShape)
                        .background(MiuixTheme.colorScheme.onSurface.copy(alpha = 0.06f)),
                    contentAlignment = Alignment.Center,
                ) {
                    if (renderedPreview != null) {
                        Image(
                            bitmap = renderedPreview!!.asImageBitmap(),
                            contentDescription = appTitle,
                            modifier = Modifier.fillMaxSize(),
                            contentScale = ContentScale.Fit,
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Rounded.Apps,
                            contentDescription = null,
                            tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                    }
                }

                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = appTitle,
                        style = MiuixTheme.textStyles.body1,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = if (showActivitySubtitle) {
                            formatHomeIconEntrySubtitle(entry.packageName, entry.activityName)
                        } else {
                            entry.packageName
                        },
                        style = MiuixTheme.textStyles.footnote1,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        StatusChip(
                            text = entry.selectionType.label(),
                            highlighted = entry.selectionType != HomeIconSelectionType.SYSTEM,
                        )
                        if (entry.overrideParams.enabled) {
                            StatusChip(
                                text = tr("home_custom_icons_app_override_badge", "独立参数"),
                                highlighted = true,
                            )
                        }
                    }
                }

                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(
                            if (overrideExpanded || entry.overrideParams.enabled) {
                                MiuixTheme.colorScheme.primary.copy(alpha = 0.16f)
                            } else {
                                MiuixTheme.colorScheme.onSurface.copy(alpha = 0.07f)
                            },
                        )
                        .clickable(enabled = !busy, onClick = onToggleOverrideExpanded),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        painter = rememberSymbolPainter(MiuixIcons.Symbol.MoreCircle),
                        contentDescription = tr("home_custom_icons_app_override_enable", "独立渲染参数"),
                        modifier = Modifier.size(18.dp),
                        tint = if (overrideExpanded || entry.overrideParams.enabled) {
                            MiuixTheme.colorScheme.primary
                        } else {
                            MiuixTheme.colorScheme.onSurface
                        },
                    )
                }

                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(MiuixTheme.colorScheme.onSurface.copy(alpha = 0.07f))
                        .clickable(enabled = !busy, onClick = onRemoveCard),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        painter = rememberSymbolPainter(MiuixIcons.Symbol.Delete),
                        contentDescription = tr("删除", "删除"),
                        modifier = Modifier.size(18.dp),
                        tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
            }

            // Icon candidate selector strip: System, Icon Pack, Browse Pack, Uploaded Images, + Add Image
            LazyRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                item(key = "sys") {
                    IconOptionTile(
                        label = tr("home_custom_icons_tile_system", "系统"),
                        bitmap = systemBitmap,
                        selected = entry.selectionType == HomeIconSelectionType.SYSTEM,
                        enabled = !busy,
                        onClick = onSelectSystem,
                    )
                }

                if (effectivePackPkg.isNotBlank() && (resolvedPackDrawable.isNotBlank() || settings.iconPackEnabled)) {
                    item(key = "pack_matched") {
                        IconOptionTile(
                            label = if (resolvedPackDrawable.isNotBlank()) {
                                tr("home_custom_icons_tile_pack", "图标包")
                            } else {
                                tr("home_custom_icons_tile_pack_pick", "选包内")
                            },
                            bitmap = packBitmap ?: activePackIcon,
                            fallbackIcon = Icons.Rounded.Palette,
                            selected = entry.selectionType == HomeIconSelectionType.ICON_PACK,
                            enabled = !busy,
                            onClick = { onSelectIconPack(effectivePackPkg, resolvedPackDrawable) },
                        )
                    }
                }
                item(key = "pack_browse") {
                    ActionIconTile(
                        label = tr("home_custom_icons_tile_browse_pack", "换图标"),
                        painter = rememberSymbolPainter(MiuixIcons.Symbol.Hd),
                        enabled = !busy,
                        onClick = onBrowseIconPack,
                    )
                }

                items(entry.customImages, key = { it.id }) { asset ->
                    val assetBmp by produceState<Bitmap?>(null, asset.id) {
                        value = withContext(Dispatchers.IO) { store.loadAssetBitmap(asset.id, 144) }
                    }
                    IconOptionTile(
                        label = asset.displayName.substringBeforeLast('.').take(6).ifBlank {
                            tr("home_custom_icons_tile_custom", "图片")
                        },
                        bitmap = assetBmp,
                        selected = entry.selectionType == HomeIconSelectionType.CUSTOM_IMAGE &&
                            entry.selectedCustomImageId == asset.id,
                        enabled = !busy,
                        onClick = { onSelectCustomImage(asset.id) },
                        onDelete = { onDeleteCustomImage(asset.id) },
                    )
                }

                item(key = "add_custom_image") {
                    ActionIconTile(
                        label = tr("home_custom_icons_tile_add", "新增"),
                        painter = rememberSymbolPainter(MiuixIcons.Symbol.AddCircle),
                        enabled = !busy,
                        onClick = onAddCustomImage,
                    )
                }
            }

            AnimatedVisibility(visible = overrideExpanded) {
                val ov = entry.overrideParams
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedRectangle(16.dp, RoundedCornerStyle.Continuous))
                        .background(MiuixTheme.colorScheme.onSurface.copy(alpha = 0.04f))
                        .padding(vertical = 4.dp),
                ) {
                    SwitchPreference(
                        title = tr("home_custom_icons_app_override_enable", "启用该应用独立渲染参数"),
                        checked = ov.enabled,
                        onCheckedChange = { v -> onUpdateOverride { it.copy(enabled = v) } },
                    )
                    AnimatedVisibility(visible = ov.enabled) {
                        Column {
                            ParameterIntSlide(
                                title = tr("home_custom_icons_scale", "图标缩放"),
                                value = ov.scalePercent,
                                range = 50..150,
                                suffix = "%",
                                defaultValue = 100,
                            ) { v -> onUpdateOverride { it.copy(scalePercent = v) } }
                            ParameterIntSlide(
                                title = tr("home_custom_icons_padding", "内容内边距"),
                                value = ov.paddingPercent,
                                range = 0..35,
                                suffix = "%",
                                defaultValue = 0,
                            ) { v -> onUpdateOverride { it.copy(paddingPercent = v) } }
                            ParameterIntSlide(
                                title = tr("home_custom_icons_offset_x", "水平偏移"),
                                value = ov.offsetXPercent,
                                range = -30..30,
                                suffix = "%",
                                defaultValue = 0,
                            ) { v -> onUpdateOverride { it.copy(offsetXPercent = v) } }
                            ParameterIntSlide(
                                title = tr("home_custom_icons_offset_y", "垂直偏移"),
                                value = ov.offsetYPercent,
                                range = -30..30,
                                suffix = "%",
                                defaultValue = 0,
                            ) { v -> onUpdateOverride { it.copy(offsetYPercent = v) } }
                            ParameterIntSlide(
                                title = tr("home_custom_icons_rotation", "旋转角度"),
                                value = ov.rotationDegrees,
                                range = -180..180,
                                suffix = "°",
                                defaultValue = 0,
                            ) { v -> onUpdateOverride { it.copy(rotationDegrees = v) } }

                            val shapeOptions: List<HomeIconShapeMode?> = listOf(null) + HomeIconShapeMode.entries
                            OverlayDropdownPreference(
                                title = tr("home_custom_icons_shape_mode", "图标裁剪形状"),
                                items = shapeOptions.map { mode ->
                                    mode?.label() ?: tr("home_custom_icons_follow_global", "跟随全局")
                                },
                                selectedIndex = shapeOptions.indexOf(ov.shapeMode).coerceAtLeast(0),
                                onSelectedIndexChange = { idx ->
                                    onUpdateOverride { it.copy(shapeMode = shapeOptions[idx]) }
                                },
                            )
                            if (ov.shapeMode == HomeIconShapeMode.ROUNDED_RECT) {
                                ParameterIntSlide(
                                    title = tr("home_custom_icons_corner_radius", "圆角比例"),
                                    value = if (ov.cornerRadiusPercent >= 0) ov.cornerRadiusPercent else settings.renderParams.cornerRadiusPercent,
                                    range = 0..50,
                                    suffix = "%",
                                    defaultValue = 22,
                                ) { v -> onUpdateOverride { it.copy(cornerRadiusPercent = v) } }
                            }
                            ParameterIntSlide(
                                title = tr("home_custom_icons_brightness", "亮度"),
                                value = ov.brightness,
                                range = -100..100,
                                defaultValue = 0,
                            ) { v -> onUpdateOverride { it.copy(brightness = v) } }
                            ParameterIntSlide(
                                title = tr("home_custom_icons_contrast", "对比度"),
                                value = ov.contrastPercent,
                                range = 50..200,
                                suffix = "%",
                                defaultValue = 100,
                            ) { v -> onUpdateOverride { it.copy(contrastPercent = v) } }
                            ParameterIntSlide(
                                title = tr("home_custom_icons_saturation", "饱和度"),
                                value = ov.saturationPercent,
                                range = 0..200,
                                suffix = "%",
                                defaultValue = 100,
                            ) { v -> onUpdateOverride { it.copy(saturationPercent = v) } }
                            SwitchPreference(
                                title = tr("home_custom_icons_bg_enable", "填充背景底色"),
                                checked = ov.backgroundEnabled ?: settings.renderParams.backgroundEnabled,
                                onCheckedChange = { v -> onUpdateOverride { it.copy(backgroundEnabled = v) } },
                            )
                            if (ov.backgroundEnabled ?: settings.renderParams.backgroundEnabled) {
                                ShortcutBackgroundColorPreference(
                                    title = tr("home_custom_icons_bg_color", "背景底色"),
                                    color = ov.backgroundColor ?: settings.renderParams.backgroundColor,
                                    onColorChange = { c -> onUpdateOverride { it.copy(backgroundColor = c) } },
                                )
                            }
                            ArrowPreference(
                                title = tr("home_custom_icons_reset_app_override", "重置该应用独立参数"),
                                onClick = { onUpdateOverride { HomeIconAppOverride(enabled = true) } },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StatusChip(text: String, highlighted: Boolean) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(
                if (highlighted) MiuixTheme.colorScheme.primary.copy(alpha = 0.14f)
                else MiuixTheme.colorScheme.onSurface.copy(alpha = 0.08f),
            )
            .padding(horizontal = 6.dp, vertical = 2.dp),
    ) {
        Text(
            text = text,
            style = MiuixTheme.textStyles.footnote2,
            color = if (highlighted) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
    }
}

@Composable
private fun IconOptionTile(
    label: String,
    bitmap: Bitmap?,
    selected: Boolean,
    enabled: Boolean,
    fallbackIcon: androidx.compose.ui.graphics.vector.ImageVector = Icons.Rounded.Image,
    onClick: () -> Unit,
    onDelete: (() -> Unit)? = null,
) {
    val shape = remember { RoundedRectangle(14.dp, RoundedCornerStyle.Continuous) }
    val borderColor = if (selected) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.outline.copy(alpha = 0.22f)
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
        modifier = Modifier.width(62.dp),
    ) {
        Box(modifier = Modifier.size(56.dp)) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clip(shape)
                    .background(
                        if (selected) MiuixTheme.colorScheme.primary.copy(alpha = 0.10f)
                        else MiuixTheme.colorScheme.onSurface.copy(alpha = 0.05f),
                    )
                    .border(if (selected) 2.dp else 1.dp, borderColor, shape)
                    .clickable(enabled = enabled, onClick = onClick)
                    .padding(6.dp),
                contentAlignment = Alignment.Center,
            ) {
                if (bitmap != null) {
                    Image(
                        bitmap = bitmap.asImageBitmap(),
                        contentDescription = label,
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Fit,
                    )
                } else {
                    Icon(
                        imageVector = fallbackIcon,
                        contentDescription = label,
                        tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        modifier = Modifier.size(22.dp),
                    )
                }
            }
            if (selected) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .size(18.dp)
                        .clip(CircleShape)
                        .background(MiuixTheme.colorScheme.primary),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Check,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(12.dp),
                    )
                }
            }
            if (onDelete != null) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .size(18.dp)
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.58f))
                        .clickable(enabled = enabled, onClick = onDelete),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = tr("删除", "删除"),
                        tint = Color.White,
                        modifier = Modifier.size(11.dp),
                    )
                }
            }
        }
        Text(
            text = label,
            style = MiuixTheme.textStyles.footnote2,
            color = if (selected) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurfaceVariantSummary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun ActionIconTile(
    label: String,
    painter: Painter,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val shape = remember { RoundedRectangle(14.dp, RoundedCornerStyle.Continuous) }
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
        modifier = Modifier.width(62.dp),
    ) {
        Box(
            modifier = Modifier
                .size(56.dp)
                .clip(shape)
                .background(MiuixTheme.colorScheme.primary.copy(alpha = 0.08f))
                .border(1.dp, MiuixTheme.colorScheme.primary.copy(alpha = 0.28f), shape)
                .clickable(enabled = enabled, onClick = onClick),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                painter = painter,
                contentDescription = label,
                tint = MiuixTheme.colorScheme.primary,
                modifier = Modifier.size(24.dp),
            )
        }
        Text(
            text = label,
            style = MiuixTheme.textStyles.footnote2,
            color = MiuixTheme.colorScheme.primary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun HomeCustomIconsRenderPreviewCard(
    settings: HomeCustomIconSettings,
    store: HomeCustomIconSettingsStore,
) {
    val context = LocalContext.current
    val sampleBase by produceState<Bitmap?>(null, settings.apps, settings.iconPackEnabled, settings.iconPackPackage) {
        value = withContext(Dispatchers.IO) {
            val firstCustom = settings.apps.firstOrNull {
                it.selectionType == HomeIconSelectionType.CUSTOM_IMAGE && it.selectedCustomImageId.isNotBlank()
            }
            if (firstCustom != null) {
                store.loadAssetBitmap(firstCustom.selectedCustomImageId, 192)
            } else {
                val firstPack = settings.apps.firstOrNull {
                    it.selectionType == HomeIconSelectionType.ICON_PACK && it.selectedPackDrawable.isNotBlank()
                }
                val firstPackPkg = firstPack?.selectedPackPackage?.ifBlank { settings.iconPackPackage }.orEmpty()
                if (firstPack != null && firstPackPkg.isNotBlank()) {
                    HomeCustomIconEngine.loadPackBitmap(context, firstPackPkg, firstPack.selectedPackDrawable, 192)
                } else {
                    HomeCustomIconEngine.loadAppSystemBitmap(context, context.packageName, 192)
                }
            }
        }
    }

    val dayPreview by produceState<Bitmap?>(null, sampleBase, settings.renderParams) {
        val base = sampleBase ?: return@produceState
        value = withContext(Dispatchers.IO) {
            HomeCustomIconEngine.renderCustomIconBitmap(
                source = base,
                globalParams = settings.renderParams,
                overrideSizePx = 192,
            )
        }
    }

    val nightPreview by produceState<Bitmap?>(null, sampleBase, settings.renderParams, settings.writeNightModeIcons, settings.nightModeDimPercent) {
        val base = sampleBase ?: return@produceState
        if (!settings.writeNightModeIcons) {
            value = null
            return@produceState
        }
        value = withContext(Dispatchers.IO) {
            HomeCustomIconEngine.renderCustomIconBitmap(
                source = base,
                globalParams = settings.renderParams,
                overrideSizePx = 192,
                nightDimPercent = settings.nightModeDimPercent,
            )
        }
    }

    Card(Modifier.fillMaxWidth(), cornerRadius = 26.dp, insideMargin = PaddingValues(16.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                text = tr("home_custom_icons_preview_title", "实时渲染预览"),
                style = MiuixTheme.textStyles.body1,
                fontWeight = FontWeight.SemiBold,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                PreviewSurfaceTile(
                    title = tr("home_custom_icons_preview_light", "浅色桌面"),
                    bitmap = dayPreview,
                    surfaceColor = Color(0xFFEFF3F8),
                    labelColor = Color(0xFF1F2937),
                    modifier = Modifier.weight(1f),
                )
                PreviewSurfaceTile(
                    title = if (settings.writeNightModeIcons) {
                        tr("home_custom_icons_preview_night", "深色模式")
                    } else {
                        tr("home_custom_icons_preview_dark", "深色桌面")
                    },
                    bitmap = nightPreview ?: dayPreview,
                    surfaceColor = Color(0xFF181C24),
                    labelColor = Color(0xFFE5E7EB),
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun PreviewSurfaceTile(
    title: String,
    bitmap: Bitmap?,
    surfaceColor: Color,
    labelColor: Color,
    modifier: Modifier = Modifier,
) {
    val shape = remember { RoundedRectangle(16.dp, RoundedCornerStyle.Continuous) }
    Column(
        modifier = modifier
            .clip(shape)
            .background(surfaceColor)
            .padding(vertical = 14.dp, horizontal = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(modifier = Modifier.size(72.dp), contentAlignment = Alignment.Center) {
            if (bitmap != null) {
                Image(
                    bitmap = bitmap.asImageBitmap(),
                    contentDescription = title,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Fit,
                )
            }
        }
        Text(
            text = title,
            style = MiuixTheme.textStyles.footnote1,
            color = labelColor,
        )
    }
}
