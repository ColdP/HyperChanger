// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 btm_m
package btm.m.os4.systemuihook

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.os.SystemClock
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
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
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.kyant.shapes.RoundedCornerStyle
import com.kyant.shapes.RoundedRectangle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.theme.MiuixTheme
import btm.m.os4.systemuihook.SeamlessCard as Card
import java.util.Locale

private data class IconPackPreviewItem(
    val drawableName: String,
    val matchedApp: HomeLaunchableApp? = null,
)

@Composable
internal fun HomeIconPackManagerPage(
    back: () -> Unit,
    initialPackPackage: String? = null,
    initialPackRequestToken: Long = 0L,
    onConsumeInitialPack: (Long) -> Unit = {},
) {
    val context = LocalContext.current
    val service by HookApplication.service.collectAsStateWithLifecycle()
    val store = remember(context) { HomeCustomIconSettingsStore(context) }
    val scope = rememberCoroutineScope()

    var settings by remember { mutableStateOf(store.settings) }
    var installedPacks by remember { mutableStateOf<List<InstalledIconPack>>(emptyList()) }
    var packsLoaded by remember { mutableStateOf(false) }
    var lastPacksScanAt by remember { mutableLongStateOf(0L) }
    var launchableApps by remember { mutableStateOf<List<HomeLaunchableApp>>(emptyList()) }
    var appsLoaded by remember { mutableStateOf(false) }
    var viewingPackPkg by rememberSaveable {
        mutableStateOf(
            initialPackPackage?.trim()?.takeIf { it.isNotEmpty() } ?: settings.iconPackPackage,
        )
    }
    var lastAppliedExternalPackToken by rememberSaveable { mutableLongStateOf(0L) }
    var catalog by remember { mutableStateOf<IconPackCatalog?>(null) }
    var catalogLoading by remember { mutableStateOf(false) }

    var filterMode by rememberSaveable { mutableIntStateOf(0) } // 0 = all icons, 1 = matched installed apps
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var previewRendered by rememberSaveable { mutableStateOf(false) }
    var visibleLimit by rememberSaveable { mutableIntStateOf(120) }

    var showPackSelectorSheet by remember { mutableStateOf(false) }
    var selectedItem by remember { mutableStateOf<IconPackPreviewItem?>(null) }
    var assignTargetDrawable by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(service) {
        service?.let(store::syncRemote)
        settings = store.settings
        if (viewingPackPkg.isBlank() && settings.iconPackPackage.isNotBlank()) {
            viewingPackPkg = settings.iconPackPackage
        }
    }

    LaunchedEffect(Unit) {
        val packs = withContext(Dispatchers.IO) { HomeCustomIconEngine.queryInstalledIconPacks(context) }
        installedPacks = packs
        lastPacksScanAt = SystemClock.elapsedRealtime()
        packsLoaded = true
        val hasCurrentInPacks = viewingPackPkg.isNotBlank() && packs.any { it.packageName == viewingPackPkg }
        if (!hasCurrentInPacks && packs.isNotEmpty()) {
            val savedMatch = settings.iconPackPackage.takeIf { pkg -> packs.any { it.packageName == pkg } }
            viewingPackPkg = savedMatch ?: packs.first().packageName
        }
        val apps = withContext(Dispatchers.IO) { HomeCustomIconEngine.queryLaunchableApps(context) }
        launchableApps = apps
        appsLoaded = true
    }

    LaunchedEffect(initialPackPackage, initialPackRequestToken, packsLoaded) {
        val requested = initialPackPackage?.trim().orEmpty()
        if (requested.isEmpty() || initialPackRequestToken == 0L || initialPackRequestToken == lastAppliedExternalPackToken) {
            return@LaunchedEffect
        }
        if (!packsLoaded) {
            viewingPackPkg = requested
            return@LaunchedEffect
        }
        val matched = installedPacks.firstOrNull { it.packageName == requested }
            ?: if (SystemClock.elapsedRealtime() - lastPacksScanAt > 2_000L) {
                withContext(Dispatchers.IO) { HomeCustomIconEngine.queryInstalledIconPacks(context) }.let { fresh ->
                    installedPacks = fresh
                    lastPacksScanAt = SystemClock.elapsedRealtime()
                    fresh.firstOrNull { it.packageName == requested }
                }
            } else {
                null
            }
        lastAppliedExternalPackToken = initialPackRequestToken
        if (matched != null) {
            viewingPackPkg = matched.packageName
        }
        onConsumeInitialPack(initialPackRequestToken)
    }

    var catalogReloadToken by remember { mutableIntStateOf(0) }
    val catalogLoadSeq = remember { intArrayOf(0) }

    LaunchedEffect(viewingPackPkg, catalogReloadToken) {
        val loadSeq = ++catalogLoadSeq[0]
        visibleLimit = 120
        catalog = null
        selectedItem = null
        assignTargetDrawable = null
        if (viewingPackPkg.isBlank()) {
            catalogLoading = false
            return@LaunchedEffect
        }
        catalogLoading = true
        try {
            catalog = withContext(Dispatchers.IO) {
                HomeCustomIconEngine.loadIconPackCatalog(context, viewingPackPkg)
            }
        } finally {
            if (catalogLoadSeq[0] == loadSeq) {
                catalogLoading = false
            }
        }
    }

    LaunchedEffect(searchQuery, filterMode) {
        visibleLimit = 120
    }

    fun update(transform: (HomeCustomIconSettings) -> HomeCustomIconSettings) {
        settings = store.update(service, transform)
    }

    val viewingPack = remember(installedPacks, viewingPackPkg, settings) {
        installedPacks.firstOrNull { it.packageName == viewingPackPkg }
            ?: if (viewingPackPkg.isNotBlank() && viewingPackPkg == settings.iconPackPackage) {
                InstalledIconPack(
                    packageName = settings.iconPackPackage,
                    label = settings.iconPackLabel.ifBlank { settings.iconPackPackage },
                    icon = null,
                )
            } else null
    }

    val viewingPackIcon by produceState<Bitmap?>(viewingPack?.icon, viewingPackPkg, viewingPack?.icon) {
        if (viewingPack?.icon != null) {
            value = viewingPack.icon
        } else if (viewingPackPkg.isNotBlank()) {
            value = withContext(Dispatchers.IO) {
                HomeCustomIconEngine.loadAppSystemBitmap(context, viewingPackPkg, 128)
            }
        } else {
            value = null
        }
    }

    val matchedAppByDrawable = remember(catalog, launchableApps, settings.preferActivityMatch) {
        val cat = catalog ?: return@remember emptyMap<String, HomeLaunchableApp>()
        val map = LinkedHashMap<String, HomeLaunchableApp>()
        for (app in launchableApps) {
            val d = cat.resolveDrawable(app.packageName, app.activityName, settings.preferActivityMatch)
            if (!d.isNullOrBlank()) {
                map.putIfAbsent(d, app)
            }
        }
        map
    }

    val matchedItems = remember(catalog, launchableApps, settings.preferActivityMatch) {
        val cat = catalog ?: return@remember emptyList<IconPackPreviewItem>()
        launchableApps.mapNotNull { app ->
            val d = cat.resolveDrawable(app.packageName, app.activityName, settings.preferActivityMatch)
            if (!d.isNullOrBlank()) IconPackPreviewItem(d, app) else null
        }
    }

    val allItems = remember(catalog, matchedAppByDrawable) {
        val cat = catalog ?: return@remember emptyList<IconPackPreviewItem>()
        cat.allDrawables.map { drawable ->
            IconPackPreviewItem(drawable, matchedAppByDrawable[drawable])
        }
    }

    val multiEntryPackages = remember(launchableApps) {
        launchableApps.groupingBy { it.packageName }.eachCount()
            .filterValues { it > 1 }
            .keys
    }

    val filteredItems = remember(filterMode, allItems, matchedItems, searchQuery) {
        val base = if (filterMode == 1) matchedItems else allItems
        val q = searchQuery.trim().lowercase(Locale.getDefault())
        if (q.isEmpty()) base
        else base.filter { item ->
            item.drawableName.lowercase(Locale.getDefault()).contains(q) ||
                item.matchedApp?.label?.lowercase(Locale.getDefault())?.contains(q) == true ||
                item.matchedApp?.packageName?.lowercase(Locale.getDefault())?.contains(q) == true ||
                item.matchedApp?.activityName?.lowercase(Locale.getDefault())?.contains(q) == true
        }
    }

    val displayedItems = remember(filteredItems, visibleLimit) {
        filteredItems.take(visibleLimit)
    }
    val gridRows = remember(displayedItems) { displayedItems.chunked(4) }

    fun activateViewingPack() {
        val pack = viewingPack ?: return
        if (catalogLoading) return
        val cat = catalog?.takeIf { it.packageName == pack.packageName }
        if (cat == null) {
            Toast.makeText(
                context,
                tr("home_custom_icons_pack_parse_failed", "未能解析该图标包的 appfilter.xml"),
                Toast.LENGTH_LONG,
            ).show()
            return
        }
        val launchablePkgs = launchableApps.map { it.packageName }.toHashSet()
        val synced = HomeCustomIconEngine.syncAppsWithIconPack(
            apps = settings.apps,
            packEnabled = true,
            catalog = cat,
            preferActivity = settings.preferActivityMatch,
        )
        val syncedShortcuts = HomeCustomIconEngine.syncShortcutsWithIconPack(
            shortcuts = settings.shortcuts,
            packEnabled = true,
            catalog = cat,
            preferActivity = settings.preferActivityMatch,
            launchablePackages = launchablePkgs,
        )
        val matchedCount = synced.count {
            it.selectionType == HomeIconSelectionType.ICON_PACK && it.selectedPackDrawable.isNotBlank()
        } + syncedShortcuts.count {
            it.selectionType == HomeIconSelectionType.ICON_PACK && it.selectedPackDrawable.isNotBlank()
        }
        update { current ->
            current.copy(
                iconPackEnabled = true,
                iconPackPackage = pack.packageName,
                iconPackLabel = pack.label,
                apps = synced,
                shortcuts = syncedShortcuts,
            )
        }
        Toast.makeText(
            context,
            if (settings.apps.isNotEmpty() || settings.shortcuts.isNotEmpty()) {
                tr("home_custom_icons_auto_matched", "已为 %d 个自定义应用自动匹配图标包图标").format(matchedCount)
            } else {
                tr("home_custom_icons_pack_activated", "已启用图标包：%s").format(pack.label)
            },
            Toast.LENGTH_SHORT,
        ).show()
    }

    fun assignDrawableToApp(app: HomeLaunchableApp, drawableName: String) {
        val pack = viewingPack ?: return
        // Assign ONLY to this app's custom card without turning on global icon pack replacement.
        update { current ->
            val exists = current.apps.any { it.entryKey == app.entryKey }
            val nextApps = if (exists) {
                current.apps.map { entry ->
                    if (entry.entryKey == app.entryKey) {
                        entry.copy(
                            activityName = app.activityName,
                            appLabel = app.label,
                            selectionType = HomeIconSelectionType.ICON_PACK,
                            selectedPackPackage = pack.packageName,
                            selectedPackDrawable = drawableName,
                            packAutoSelected = false,
                        )
                    } else {
                        entry
                    }
                }
            } else {
                listOf(
                    HomeCustomAppIconEntry(
                        packageName = app.packageName,
                        activityName = app.activityName,
                        appLabel = app.label,
                        selectionType = HomeIconSelectionType.ICON_PACK,
                        selectedPackPackage = pack.packageName,
                        selectedPackDrawable = drawableName,
                        packAutoSelected = false,
                    ),
                ) + current.apps
            }
            current.copy(apps = nextApps)
        }
        Toast.makeText(
            context,
            tr("home_custom_icons_assigned_to_app", "已为 %s 指定图标").format(app.label),
            Toast.LENGTH_SHORT,
        ).show()
    }

    val isCurrentActive = settings.iconPackEnabled && settings.iconPackPackage == viewingPackPkg && viewingPackPkg.isNotBlank()

    AppPage(
        tr("home_custom_icons_manage_packs", "管理图标包"),
        back,
        restartScopes = setOf(ScopeApplication.DESKTOP),
    ) { padding, scroll ->
        AppList(padding, scroll, 28) {
            item(key = "pack_header_card") {
                Card(Modifier.fillMaxWidth(), cornerRadius = 26.dp, insideMargin = PaddingValues(16.dp)) {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(52.dp)
                                    .clip(RoundedRectangle(14.dp, RoundedCornerStyle.Continuous))
                                    .background(MiuixTheme.colorScheme.primary.copy(alpha = 0.12f)),
                                contentAlignment = Alignment.Center,
                            ) {
                                if (viewingPackIcon != null) {
                                    Image(
                                        bitmap = viewingPackIcon!!.asImageBitmap(),
                                        contentDescription = viewingPack?.label,
                                        modifier = Modifier.fillMaxSize(),
                                        contentScale = ContentScale.Crop,
                                    )
                                } else {
                                    Icon(
                                        imageVector = Icons.Rounded.Palette,
                                        contentDescription = null,
                                        tint = MiuixTheme.colorScheme.primary,
                                        modifier = Modifier.size(26.dp),
                                    )
                                }
                            }
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Text(
                                        text = viewingPack?.label ?: tr("home_custom_icons_no_pack_selected", "尚未选择图标包"),
                                        style = MiuixTheme.textStyles.body1,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    if (isCurrentActive) {
                                        HomeIconStatusPill(
                                            text = tr("home_custom_icons_pack_in_use", "使用中"),
                                            highlighted = true,
                                        )
                                    }
                                }
                                if (viewingPack != null) {
                                    Text(
                                        text = viewingPack.packageName,
                                        style = MiuixTheme.textStyles.footnote1,
                                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                Text(
                                    text = when {
                                        catalogLoading -> tr("home_custom_icons_loading_pack_icons", "正在加载图标包内容...")
                                        catalog != null -> tr(
                                            "home_custom_icons_pack_stats",
                                            "共 %d 个图标 · 已匹配本机 %d 个应用",
                                        ).format(catalog!!.allDrawables.size, matchedItems.size)
                                        !packsLoaded -> tr("home_custom_icons_loading_packs", "正在扫描已安装的图标包...")
                                        installedPacks.isEmpty() -> tr(
                                            "home_custom_icons_no_packs_found",
                                            "未检测到第三方图标包应用（支持 ADW / Nova / Apex / Smart Launcher 等常见格式）",
                                        )
                                        else -> tr("home_custom_icons_pack_parse_failed", "未能解析该图标包的 appfilter.xml")
                                    },
                                    style = MiuixTheme.textStyles.footnote1,
                                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                )
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            GlassDialogButton(
                                onClick = { showPackSelectorSheet = true },
                                modifier = Modifier.weight(1f),
                            ) {
                                Text(tr("home_custom_icons_switch_pack", "切换图标包"))
                            }
                            if (viewingPack != null) {
                                GlassDialogButton(
                                    onClick = ::activateViewingPack,
                                    enabled = !catalogLoading && catalog?.packageName == viewingPack.packageName,
                                    modifier = Modifier.weight(1f),
                                    colors = ButtonDefaults.buttonColorsPrimary(),
                                ) {
                                    Text(
                                        if (isCurrentActive) tr("home_custom_icons_resync_short", "同步卡片")
                                        else tr("home_custom_icons_use_this_pack", "启用此图标包"),
                                    )
                                }
                            }
                        }

                        if (viewingPack != null) {
                            LazyRow(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                item(key = "open_pack_app") {
                                    HomeIconSheetPill(
                                        text = tr("home_custom_icons_open_pack_app", "打开图标包应用"),
                                        highlighted = false,
                                        onClick = {
                                            val launch = context.packageManager.getLaunchIntentForPackage(viewingPack.packageName)
                                            if (launch != null) {
                                                runCatching { context.startActivity(launch) }
                                            } else {
                                                Toast.makeText(
                                                    context,
                                                    tr("home_custom_icons_pack_no_launcher", "该图标包没有可启动的主界面"),
                                                    Toast.LENGTH_SHORT,
                                                ).show()
                                            }
                                        },
                                    )
                                }
                                item(key = "toggle_render_preview") {
                                    HomeIconSheetPill(
                                        text = if (previewRendered) {
                                            tr("home_custom_icons_preview_mode_rendered", "效果预览：开")
                                        } else {
                                            tr("home_custom_icons_preview_mode_raw", "效果预览：关")
                                        },
                                        highlighted = previewRendered,
                                        onClick = { previewRendered = !previewRendered },
                                    )
                                }
                                item(key = "refresh_packs") {
                                    HomeIconSheetPill(
                                        text = tr("刷新", "刷新"),
                                        highlighted = false,
                                        onClick = {
                                            scope.launch {
                                                packsLoaded = false
                                                installedPacks = withContext(Dispatchers.IO) {
                                                    HomeCustomIconEngine.queryInstalledIconPacks(context)
                                                }
                                                lastPacksScanAt = SystemClock.elapsedRealtime()
                                                packsLoaded = true
                                                if (viewingPackPkg.isNotBlank()) {
                                                    catalogReloadToken++
                                                }
                                            }
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
            }

            if (installedPacks.size > 1) {
                item(key = "installed_packs_strip") {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        SmallTitle(
                            tr("home_custom_icons_installed_packs_count", "已安装图标包 (%d)").format(installedPacks.size),
                            insideMargin = PaddingValues(start = 12.dp, top = 2.dp, end = 12.dp, bottom = 2.dp),
                        )
                        LazyRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            items(installedPacks, key = { it.packageName }) { pack ->
                                val selected = pack.packageName == viewingPackPkg
                                val shape = RoundedRectangle(16.dp, RoundedCornerStyle.Continuous)
                                Row(
                                    modifier = Modifier
                                        .clip(shape)
                                        .background(
                                            if (selected) MiuixTheme.colorScheme.primary.copy(alpha = 0.16f)
                                            else MiuixTheme.colorScheme.surfaceContainer,
                                        )
                                        .clickable { viewingPackPkg = pack.packageName }
                                        .padding(horizontal = 10.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(26.dp)
                                            .clip(RoundedRectangle(7.dp, RoundedCornerStyle.Continuous)),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        if (pack.icon != null) {
                                            Image(
                                                bitmap = pack.icon.asImageBitmap(),
                                                contentDescription = pack.label,
                                                modifier = Modifier.fillMaxSize(),
                                            )
                                        } else {
                                            Icon(Icons.Rounded.Palette, contentDescription = null, modifier = Modifier.size(16.dp))
                                        }
                                    }
                                    Text(
                                        text = pack.label,
                                        style = MiuixTheme.textStyles.footnote1,
                                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                        color = if (selected) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                    )
                                }
                            }
                        }
                    }
                }
            }

            if (catalog != null && catalog?.packageName == viewingPackPkg) {
                item(key = "search_and_filter") {
                    Card(Modifier.fillMaxWidth(), cornerRadius = 26.dp, insideMargin = PaddingValues(14.dp)) {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            TextField(
                                value = searchQuery,
                                onValueChange = { searchQuery = it.take(128) },
                                label = tr("home_custom_icons_pack_search_hint", "搜索图标名称、应用名或包名"),
                                useLabelAsPlaceholder = true,
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                FilterSegmentButton(
                                    text = tr("home_custom_icons_filter_all", "全部图标 (%d)").format(allItems.size),
                                    selected = filterMode == 0,
                                    onClick = { filterMode = 0 },
                                    modifier = Modifier.weight(1f),
                                )
                                FilterSegmentButton(
                                    text = tr("home_custom_icons_filter_matched", "已匹配本机 (%d)").format(matchedItems.size),
                                    selected = filterMode == 1,
                                    onClick = { filterMode = 1 },
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                    }
                }

                if (gridRows.isEmpty()) {
                    item(key = "no_matching_icons") {
                        Card(Modifier.fillMaxWidth(), cornerRadius = 26.dp, insideMargin = PaddingValues(20.dp)) {
                            Text(
                                text = tr("home_custom_icons_no_search_results", "没有找到匹配的图标"),
                                style = MiuixTheme.textStyles.body2,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                } else {
                    items(
                        gridRows,
                        key = { row -> row.joinToString("|") { "${it.drawableName}#${it.matchedApp?.entryKey.orEmpty()}" } },
                    ) { rowItems ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            rowItems.forEach { item ->
                                IconPackGridCell(
                                    packPackage = viewingPackPkg,
                                    item = item,
                                    renderParams = if (previewRendered) settings.renderParams else null,
                                    onClick = { selectedItem = item },
                                    modifier = Modifier.weight(1f),
                                )
                            }
                            repeat(4 - rowItems.size) {
                                Spacer(modifier = Modifier.weight(1f))
                            }
                        }
                    }

                    if (filteredItems.size > displayedItems.size) {
                        item(key = "load_more_icons") {
                            GlassDialogButton(
                                onClick = { visibleLimit += 160 },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(
                                    tr("home_custom_icons_load_more", "加载更多（已显示 %d / %d）")
                                        .format(displayedItems.size, filteredItems.size),
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    HomeIconPackSelectorSheet(
        show = showPackSelectorSheet,
        packs = installedPacks,
        loaded = packsLoaded,
        selectedPackage = viewingPackPkg,
        onRefresh = {
            scope.launch {
                packsLoaded = false
                installedPacks = withContext(Dispatchers.IO) { HomeCustomIconEngine.queryInstalledIconPacks(context) }
                lastPacksScanAt = SystemClock.elapsedRealtime()
                packsLoaded = true
            }
        },
        onSelect = { pack ->
            showPackSelectorSheet = false
            if (pack != null) {
                viewingPackPkg = pack.packageName
            }
        },
        onDismiss = { showPackSelectorSheet = false },
    )

    IconPackDetailSheet(
        item = selectedItem,
        packPackage = viewingPackPkg,
        multiEntryPackages = multiEntryPackages,
        renderParams = settings.renderParams,
        onDismiss = { selectedItem = null },
        onAssignMatched = { item ->
            val app = item.matchedApp
            if (app != null) {
                assignDrawableToApp(app, item.drawableName)
                selectedItem = null
            }
        },
        onAssignAnyApp = { item ->
            selectedItem = null
            assignTargetDrawable = item.drawableName
        },
        onCopyName = { name ->
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            cm?.setPrimaryClip(ClipData.newPlainText("icon_name", name))
            Toast.makeText(context, tr("home_custom_icons_copied_name", "已复制图标名：%s").format(name), Toast.LENGTH_SHORT).show()
        },
    )

    HomeCustomIconAddAppSheet(
        show = assignTargetDrawable != null,
        title = tr("home_custom_icons_assign_to_app_title", "选择要应用该图标的应用"),
        apps = launchableApps,
        loaded = appsLoaded,
        existingEntryKeys = emptySet(),
        onSelect = { app ->
            val drawable = assignTargetDrawable
            assignTargetDrawable = null
            if (!drawable.isNullOrBlank()) {
                assignDrawableToApp(app, drawable)
            }
        },
        onDismiss = { assignTargetDrawable = null },
    )
}

@Composable
private fun FilterSegmentButton(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MiuixTheme.colorScheme
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .background(if (selected) scheme.primary else scheme.onSurface.copy(alpha = 0.07f))
            .clickable(onClick = onClick)
            .padding(vertical = 9.dp, horizontal = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            style = MiuixTheme.textStyles.footnote1,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            color = if (selected) scheme.onPrimary else scheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun IconPackGridCell(
    packPackage: String,
    item: IconPackPreviewItem,
    renderParams: HomeCustomIconRenderParams?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val bmp by produceState<Bitmap?>(null, packPackage, item.drawableName, renderParams) {
        value = withContext(Dispatchers.IO) {
            val raw = HomeCustomIconEngine.loadPackBitmap(context, packPackage, item.drawableName, 112) ?: return@withContext null
            if (renderParams != null) {
                HomeCustomIconEngine.renderCustomIconBitmap(raw, renderParams, overrideSizePx = 112).also {
                    raw.recycle()
                }
            } else {
                raw
            }
        }
    }
    val shape = remember { RoundedRectangle(16.dp, RoundedCornerStyle.Continuous) }
    Column(
        modifier = modifier
            .clip(shape)
            .background(MiuixTheme.colorScheme.surfaceContainer)
            .clickable(onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(modifier = Modifier.size(46.dp), contentAlignment = Alignment.Center) {
            if (bmp != null) {
                Image(
                    bitmap = bmp!!.asImageBitmap(),
                    contentDescription = item.drawableName,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Fit,
                )
            }
        }
        Text(
            text = item.matchedApp?.label ?: item.drawableName,
            style = MiuixTheme.textStyles.footnote2,
            color = if (item.matchedApp != null) MiuixTheme.colorScheme.onSurface else MiuixTheme.colorScheme.onSurfaceVariantSummary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun IconPackDetailSheet(
    item: IconPackPreviewItem?,
    packPackage: String,
    multiEntryPackages: Set<String>,
    renderParams: HomeCustomIconRenderParams,
    onDismiss: () -> Unit,
    onAssignMatched: (IconPackPreviewItem) -> Unit,
    onAssignAnyApp: (IconPackPreviewItem) -> Unit,
    onCopyName: (String) -> Unit,
) {
    val context = LocalContext.current
    val rawBmp by produceState<Bitmap?>(null, item?.drawableName, packPackage) {
        val target = item ?: return@produceState
        value = withContext(Dispatchers.IO) {
            HomeCustomIconEngine.loadPackBitmap(context, packPackage, target.drawableName, 192)
        }
    }
    val renderedBmp by produceState<Bitmap?>(null, rawBmp, renderParams) {
        val src = rawBmp ?: return@produceState
        value = withContext(Dispatchers.IO) {
            HomeCustomIconEngine.renderCustomIconBitmap(src, renderParams, overrideSizePx = 192)
        }
    }

    WindowDialog(
        show = item != null,
        title = item?.matchedApp?.label ?: item?.drawableName,
        summary = item?.let { target ->
            val matched = target.matchedApp
            if (matched != null) {
                val targetDesc = if (matched.packageName in multiEntryPackages) {
                    formatHomeIconEntrySubtitle(matched.packageName, matched.activityName)
                } else {
                    matched.packageName
                }
                "$targetDesc · ${target.drawableName}"
            } else {
                target.drawableName
            }
        },
        onDismissRequest = onDismiss,
    ) {
        val target = item ?: return@WindowDialog
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                SheetIconPreviewBox(
                    title = tr("home_custom_icons_preview_raw", "图标包原图"),
                    bitmap = rawBmp,
                    modifier = Modifier.weight(1f),
                )
                SheetIconPreviewBox(
                    title = tr("home_custom_icons_preview_styled", "应用渲染参数后"),
                    bitmap = renderedBmp,
                    modifier = Modifier.weight(1f),
                )
            }
            GlassDialogButton(
                onClick = { onCopyName(target.drawableName) },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(tr("home_custom_icons_copy_name", "复制名称"))
            }
            if (target.matchedApp != null) {
                GlassDialogButton(
                    onClick = { onAssignMatched(target) },
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColorsPrimary(),
                ) {
                    Text(tr("home_custom_icons_apply_to_matched", "直接应用到 %s").format(target.matchedApp.label))
                }
            }
            GlassDialogButton(
                onClick = { onAssignAnyApp(target) },
                modifier = Modifier.fillMaxWidth(),
                colors = if (target.matchedApp == null) ButtonDefaults.buttonColorsPrimary() else ButtonDefaults.buttonColors(),
            ) {
                Text(tr("home_custom_icons_assign_to_other_app", "指定给任意应用"))
            }
        }
    }
}

@Composable
private fun SheetIconPreviewBox(
    title: String,
    bitmap: Bitmap?,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .clip(RoundedRectangle(16.dp, RoundedCornerStyle.Continuous))
            .background(MiuixTheme.colorScheme.onSurface.copy(alpha = 0.06f))
            .padding(vertical = 14.dp, horizontal = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(modifier = Modifier.size(68.dp), contentAlignment = Alignment.Center) {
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
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
    }
}

@Composable
internal fun HomeIconStatusPill(text: String, highlighted: Boolean) {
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
internal fun HomeIconSheetPill(
    text: String,
    highlighted: Boolean = false,
    onClick: () -> Unit,
) {
    val scheme = MiuixTheme.colorScheme
    Box(
        modifier = Modifier
            .clip(CircleShape)
            .background(if (highlighted) scheme.primary.copy(alpha = 0.16f) else scheme.onSurface.copy(alpha = 0.08f))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 7.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            style = MiuixTheme.textStyles.footnote1,
            fontWeight = FontWeight.Medium,
            color = if (highlighted) scheme.primary else scheme.onSurface,
        )
    }
}

@Composable
internal fun HomeIconSheetRowItem(
    title: String,
    summary: String? = null,
    selected: Boolean = false,
    enabled: Boolean = true,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
    onClick: () -> Unit,
) {
    val scheme = MiuixTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(
                when {
                    selected -> scheme.primary.copy(alpha = 0.14f)
                    !enabled -> scheme.onSurface.copy(alpha = 0.03f)
                    else -> scheme.onSurface.copy(alpha = 0.05f)
                },
            )
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        leading?.invoke()
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = title,
                style = MiuixTheme.textStyles.body1,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                color = if (selected) scheme.primary else scheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (!summary.isNullOrBlank()) {
                Text(
                    text = summary,
                    style = MiuixTheme.textStyles.footnote1,
                    color = scheme.onSurfaceVariantSummary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        trailing?.invoke()
    }
}

@Composable
internal fun HomeIconPackSelectorSheet(
    show: Boolean,
    packs: List<InstalledIconPack>,
    loaded: Boolean,
    selectedPackage: String,
    onRefresh: () -> Unit,
    onSelect: (InstalledIconPack?) -> Unit,
    onDismiss: () -> Unit,
    title: String = tr("home_custom_icons_select_pack", "选择图标包"),
    allowClear: Boolean = false,
    clearTitle: String = tr("home_custom_icons_clear_night_pack", "不单独指定"),
    clearSummary: String = tr(
        "home_custom_icons_clear_night_pack_summary",
        "仅读取当前图标包自带的深色资源，其余自动压暗",
    ),
) {
    GlassProgressiveBlurBottomSheet(
        show = show,
        title = title,
        subtitle = if (loaded && packs.isNotEmpty()) {
            tr("home_custom_icons_installed_packs_count", "已安装图标包 (%d)").format(packs.size)
        } else null,
        maxHeight = 520.dp,
        onDismissRequest = onDismiss,
        headerEndAction = {
            HomeIconSheetPill(
                text = tr("刷新", "刷新"),
                highlighted = false,
                onClick = onRefresh,
            )
        },
    ) { contentPadding ->
        if (!loaded) {
            Text(
                text = tr("home_custom_icons_loading_packs", "正在扫描已安装的图标包..."),
                style = MiuixTheme.textStyles.body2,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                modifier = Modifier.padding(contentPadding).padding(vertical = 12.dp),
            )
        } else if (packs.isEmpty() && !allowClear) {
            Text(
                text = tr(
                    "home_custom_icons_no_packs_found",
                    "未检测到第三方图标包应用（支持 ADW / Nova / Apex / Smart Launcher 等常见格式）",
                ),
                style = MiuixTheme.textStyles.body2,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                modifier = Modifier.padding(contentPadding).padding(vertical = 12.dp),
            )
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxWidth(),
                contentPadding = contentPadding,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (allowClear) {
                    item(key = "__clear_pack__") {
                        val isCleared = selectedPackage.isBlank()
                        HomeIconSheetRowItem(
                            title = clearTitle,
                            summary = clearSummary,
                            selected = isCleared,
                            leading = {
                                Box(
                                    modifier = Modifier
                                        .size(38.dp)
                                        .clip(RoundedRectangle(10.dp, RoundedCornerStyle.Continuous)),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(Icons.Rounded.Palette, contentDescription = null)
                                }
                            },
                            trailing = if (isCleared) {
                                {
                                    Icon(
                                        imageVector = Icons.Rounded.Check,
                                        contentDescription = null,
                                        tint = MiuixTheme.colorScheme.primary,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            } else null,
                            onClick = { onSelect(null) },
                        )
                    }
                }
                if (packs.isEmpty()) {
                    item(key = "__no_packs_found__") {
                        Text(
                            text = tr(
                                "home_custom_icons_no_packs_found",
                                "未检测到第三方图标包应用（支持 ADW / Nova / Apex / Smart Launcher 等常见格式）",
                            ),
                            style = MiuixTheme.textStyles.body2,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            modifier = Modifier.padding(vertical = 8.dp, horizontal = 4.dp),
                        )
                    }
                }
                items(packs, key = { it.packageName }) { pack ->
                    val isSelected = pack.packageName == selectedPackage
                    HomeIconSheetRowItem(
                        title = pack.label,
                        summary = pack.packageName,
                        selected = isSelected,
                        leading = {
                            Box(
                                modifier = Modifier
                                    .size(38.dp)
                                    .clip(RoundedRectangle(10.dp, RoundedCornerStyle.Continuous)),
                                contentAlignment = Alignment.Center,
                            ) {
                                if (pack.icon != null) {
                                    Image(
                                        bitmap = pack.icon.asImageBitmap(),
                                        contentDescription = pack.label,
                                        modifier = Modifier.fillMaxSize(),
                                    )
                                } else {
                                    Icon(Icons.Rounded.Palette, contentDescription = null)
                                }
                            }
                        },
                        trailing = if (isSelected) {
                            {
                                Icon(
                                    imageVector = Icons.Rounded.Check,
                                    contentDescription = null,
                                    tint = MiuixTheme.colorScheme.primary,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        } else null,
                        onClick = { onSelect(pack) },
                    )
                }
            }
        }
    }
}

@Composable
internal fun HomeCustomIconAddAppSheet(
    show: Boolean,
    title: String = tr("home_custom_icons_add_app_title", "添加自定义应用"),
    apps: List<HomeLaunchableApp>,
    loaded: Boolean,
    existingEntryKeys: Set<String>,
    onSelect: (HomeLaunchableApp) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    var query by remember(show) { mutableStateOf("") }
    var showSystem by remember(show) { mutableStateOf(true) }

    val multiEntryPackages = remember(apps) {
        apps.groupingBy { it.packageName }.eachCount()
            .filterValues { it > 1 }
            .keys
    }

    val filtered = remember(apps, query, showSystem, existingEntryKeys) {
        val q = query.trim().lowercase(Locale.getDefault())
        apps.filter { app ->
            if (!showSystem && app.isSystemApp) return@filter false
            if (q.isEmpty()) return@filter true
            app.label.lowercase(Locale.getDefault()).contains(q) ||
                app.packageName.lowercase(Locale.getDefault()).contains(q) ||
                app.activityName.lowercase(Locale.getDefault()).contains(q)
        }
    }

    GlassProgressiveBlurBottomSheet(
        show = show,
        title = title,
        subtitle = if (loaded) "${filtered.size}" else null,
        maxHeight = 560.dp,
        onDismissRequest = onDismiss,
        headerEndAction = {
            HomeIconSheetPill(
                text = tr("home_custom_icons_show_system_apps", "显示系统应用"),
                highlighted = showSystem,
                onClick = { showSystem = !showSystem },
            )
        },
        bottomBar = {
            NavigationAppSearchField(
                query = query,
                onQueryChange = { query = it.take(128) },
                hint = tr("home_custom_icons_search_app", "搜索应用名或包名"),
                floating = false,
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp, vertical = 12.dp),
            )
        },
    ) { contentPadding ->
        if (!loaded) {
            Text(
                text = tr("home_custom_icons_loading_apps", "正在读取应用列表..."),
                style = MiuixTheme.textStyles.body2,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                modifier = Modifier.padding(contentPadding).padding(vertical = 12.dp),
            )
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxWidth(),
                contentPadding = contentPadding,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(filtered, key = { it.entryKey }) { app ->
                    val alreadyAdded = app.entryKey in existingEntryKeys
                    val appIcon by produceState<Bitmap?>(null, app.packageName, app.activityName) {
                        value = withContext(Dispatchers.IO) {
                            HomeCustomIconEngine.loadAppSystemBitmap(context, app.packageName, 96, app.activityName)
                        }
                    }
                    HomeIconSheetRowItem(
                        title = app.label,
                        summary = if (app.packageName in multiEntryPackages) {
                            formatHomeIconEntrySubtitle(app.packageName, app.activityName)
                        } else {
                            app.packageName
                        },
                        enabled = !alreadyAdded,
                        leading = {
                            Box(
                                modifier = Modifier
                                    .size(36.dp)
                                    .clip(RoundedRectangle(10.dp, RoundedCornerStyle.Continuous)),
                                contentAlignment = Alignment.Center,
                            ) {
                                if (appIcon != null) {
                                    Image(
                                        bitmap = appIcon!!.asImageBitmap(),
                                        contentDescription = app.label,
                                        modifier = Modifier.fillMaxSize(),
                                    )
                                }
                            }
                        },
                        trailing = {
                            if (alreadyAdded) {
                                HomeIconStatusPill(
                                    text = tr("home_custom_icons_already_added", "已添加"),
                                    highlighted = false,
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Rounded.Add,
                                    contentDescription = null,
                                    tint = MiuixTheme.colorScheme.primary,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        },
                        onClick = { onSelect(app) },
                    )
                }
            }
        }
    }
}

@Composable
internal fun HomeCustomIconAddShortcutSheet(
    show: Boolean,
    title: String = tr("home_custom_icons_add_shortcut_title", "添加桌面快捷方式"),
    shortcuts: List<HomePinnedShortcut>,
    loaded: Boolean,
    existingKeys: Set<String>,
    onRefresh: () -> Unit,
    onSelect: (HomePinnedShortcut) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    var query by remember(show) { mutableStateOf("") }
    val thumbnailCache = remember(shortcuts) { HashMap<String, Bitmap?>() }

    val filtered = remember(shortcuts, query) {
        val q = query.trim().lowercase(Locale.getDefault())
        shortcuts.filter { item ->
            if (q.isEmpty()) return@filter true
            item.label.lowercase(Locale.getDefault()).contains(q) ||
                item.packageName.lowercase(Locale.getDefault()).contains(q) ||
                item.shortcutId.lowercase(Locale.getDefault()).contains(q) ||
                item.targetActivity.lowercase(Locale.getDefault()).contains(q)
        }
    }

    GlassProgressiveBlurBottomSheet(
        show = show,
        title = title,
        subtitle = if (loaded) "${filtered.size}" else null,
        maxHeight = 560.dp,
        onDismissRequest = onDismiss,
        headerEndAction = {
            HomeIconSheetPill(
                text = tr("home_custom_icons_refresh_shortcuts", "刷新"),
                highlighted = false,
                onClick = onRefresh,
            )
        },
        bottomBar = {
            NavigationAppSearchField(
                query = query,
                onQueryChange = { query = it.take(128) },
                hint = tr("home_custom_icons_search_shortcut", "搜索快捷方式名称、包名或 ID"),
                floating = false,
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp, vertical = 12.dp),
            )
        },
    ) { contentPadding ->
        if (!loaded) {
            Text(
                text = tr("home_custom_icons_loading_shortcuts", "正在扫描桌面快捷方式..."),
                style = MiuixTheme.textStyles.body2,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                modifier = Modifier.padding(contentPadding).padding(vertical = 12.dp),
            )
        } else if (filtered.isEmpty()) {
            Text(
                text = if (shortcuts.isNotEmpty() && query.isNotBlank()) {
                    tr("home_custom_icons_no_search_results", "没有找到匹配的图标")
                } else {
                    tr("home_custom_icons_no_shortcuts_found", "未发现已固定的桌面快捷方式，或未获得 Root 权限")
                },
                style = MiuixTheme.textStyles.body2,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                modifier = Modifier.padding(contentPadding).padding(vertical = 12.dp),
            )
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxWidth(),
                contentPadding = contentPadding,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(filtered, key = { it.entryKey }) { shortcut ->
                    val alreadyAdded = shortcut.entryKey in existingKeys
                    val cachedIcon = thumbnailCache[shortcut.entryKey]
                    val shortcutIcon by produceState(cachedIcon, shortcut.entryKey, shortcut.bitmapPath) {
                        if (shortcut.entryKey in thumbnailCache) {
                            value = thumbnailCache[shortcut.entryKey]
                            return@produceState
                        }
                        val loadedBmp = withContext(Dispatchers.IO) {
                            HomePinnedShortcutScanner.loadShortcutSystemBitmap(
                                context = context,
                                packageName = shortcut.packageName,
                                bitmapPath = shortcut.bitmapPath,
                                sizePx = 96,
                            )
                        }
                        thumbnailCache[shortcut.entryKey] = loadedBmp
                        value = loadedBmp
                    }
                    HomeIconSheetRowItem(
                        title = shortcut.label,
                        summary = homeShortcutSubtitle(shortcut.packageName, shortcut.targetActivity, shortcut.shortcutId),
                        enabled = !alreadyAdded,
                        leading = {
                            Box(
                                modifier = Modifier
                                    .size(36.dp)
                                    .clip(RoundedRectangle(10.dp, RoundedCornerStyle.Continuous)),
                                contentAlignment = Alignment.Center,
                            ) {
                                if (shortcutIcon != null) {
                                    Image(
                                        bitmap = shortcutIcon!!.asImageBitmap(),
                                        contentDescription = shortcut.label,
                                        modifier = Modifier.fillMaxSize(),
                                    )
                                }
                            }
                        },
                        trailing = {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(32.dp)
                                        .clip(CircleShape)
                                        .background(MiuixTheme.colorScheme.onSurface.copy(alpha = 0.08f))
                                        .clickable {
                                            copyShortcutComponentInfo(
                                                context = context,
                                                label = shortcut.label,
                                                packageName = shortcut.packageName,
                                                targetActivity = shortcut.targetActivity,
                                                shortcutId = shortcut.shortcutId,
                                            )
                                        },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.ContentCopy,
                                        contentDescription = tr("home_custom_icons_copy_component", "复制包名与启动项"),
                                        tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                        modifier = Modifier.size(16.dp),
                                    )
                                }
                                if (alreadyAdded) {
                                    HomeIconStatusPill(
                                        text = tr("home_custom_icons_already_added", "已添加"),
                                        highlighted = false,
                                    )
                                } else {
                                    Icon(
                                        imageVector = Icons.Rounded.Add,
                                        contentDescription = null,
                                        tint = MiuixTheme.colorScheme.primary,
                                        modifier = Modifier.size(20.dp),
                                    )
                                }
                            }
                        },
                        onClick = { onSelect(shortcut) },
                    )
                }
            }
        }
    }
}

@Composable
internal fun HomeIconPackDrawablePickerSheet(
    show: Boolean,
    installedPacks: List<InstalledIconPack>,
    initialPackPackage: String,
    onSelectDrawable: (packPackage: String, drawableName: String) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    var activePackPkg by remember(show, initialPackPackage, installedPacks) {
        val preferred = initialPackPackage.takeIf { pkg ->
            pkg.isNotBlank() && installedPacks.any { it.packageName == pkg }
        } ?: installedPacks.firstOrNull()?.packageName.orEmpty()
        mutableStateOf(preferred)
    }
    var query by remember(show, activePackPkg) { mutableStateOf("") }
    var catalog by remember(activePackPkg) { mutableStateOf<IconPackCatalog?>(null) }
    var loadingCatalog by remember(activePackPkg) { mutableStateOf(false) }

    LaunchedEffect(show, activePackPkg) {
        if (!show || activePackPkg.isBlank()) {
            catalog = null
            return@LaunchedEffect
        }
        loadingCatalog = true
        catalog = withContext(Dispatchers.IO) {
            HomeCustomIconEngine.loadIconPackCatalog(context, activePackPkg)
        }
        loadingCatalog = false
    }

    val activePack = installedPacks.firstOrNull { it.packageName == activePackPkg }
    val activeLabel = activePack?.label ?: activePackPkg
    val allDrawables = catalog?.allDrawables.orEmpty()
    val filtered = remember(allDrawables, query) {
        val q = query.trim().lowercase(Locale.getDefault())
        if (q.isEmpty()) allDrawables.take(240)
        else allDrawables.filter { it.lowercase(Locale.getDefault()).contains(q) }.take(240)
    }

    GlassProgressiveBlurBottomSheet(
        show = show,
        title = if (activeLabel.isNotBlank()) {
            tr("home_custom_icons_pick_from_pack_title", "从图标包选择：%s").format(activeLabel)
        } else {
            tr("home_custom_icons_select_pack", "选择图标包")
        },
        subtitle = if (allDrawables.isNotEmpty()) {
            tr("home_custom_icons_search_drawable", "搜索图标名称（共 %d 个）").format(allDrawables.size)
        } else null,
        maxHeight = 560.dp,
        onDismissRequest = onDismiss,
        headerExtra = if (installedPacks.size > 1) {
            {
                LazyRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(installedPacks, key = { it.packageName }) { pack ->
                        HomeIconSheetPill(
                            text = pack.label,
                            highlighted = pack.packageName == activePackPkg,
                            onClick = { activePackPkg = pack.packageName },
                        )
                    }
                }
            }
        } else null,
        bottomBar = if (installedPacks.isNotEmpty()) {
            {
                NavigationAppSearchField(
                    query = query,
                    onQueryChange = { query = it.take(128) },
                    hint = tr("home_custom_icons_search_drawable", "搜索图标名称（共 %d 个）").format(allDrawables.size),
                    floating = false,
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(horizontal = 20.dp, vertical = 12.dp),
                )
            }
        } else null,
    ) { contentPadding ->
        if (installedPacks.isEmpty()) {
            Text(
                text = tr(
                    "home_custom_icons_no_packs_found",
                    "未检测到第三方图标包应用（支持 ADW / Nova / Apex / Smart Launcher 等常见格式）",
                ),
                style = MiuixTheme.textStyles.body2,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                modifier = Modifier.padding(contentPadding).padding(vertical = 12.dp),
            )
        } else if (loadingCatalog) {
            Text(
                text = tr("home_custom_icons_loading_pack_icons", "正在加载图标包内容..."),
                style = MiuixTheme.textStyles.body2,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                modifier = Modifier.padding(contentPadding).padding(vertical = 12.dp),
            )
        } else if (filtered.isEmpty()) {
            Text(
                text = tr("home_custom_icons_no_search_results", "没有找到匹配的图标"),
                style = MiuixTheme.textStyles.body2,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                modifier = Modifier.padding(contentPadding).padding(vertical = 12.dp),
            )
        } else {
            LazyVerticalGrid(
                columns = GridCells.Adaptive(68.dp),
                modifier = Modifier.fillMaxWidth(),
                contentPadding = contentPadding,
                verticalArrangement = Arrangement.spacedBy(8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(filtered, key = { "${activePackPkg}_$it" }) { drawableName ->
                    val bmp by produceState<Bitmap?>(null, activePackPkg, drawableName) {
                        value = withContext(Dispatchers.IO) {
                            HomeCustomIconEngine.loadPackBitmap(context, activePackPkg, drawableName, 112)
                        }
                    }
                    Column(
                        modifier = Modifier
                            .clip(RoundedRectangle(12.dp, RoundedCornerStyle.Continuous))
                            .background(MiuixTheme.colorScheme.onSurface.copy(alpha = 0.05f))
                            .clickable { onSelectDrawable(activePackPkg, drawableName) }
                            .padding(6.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Box(modifier = Modifier.size(44.dp), contentAlignment = Alignment.Center) {
                            if (bmp != null) {
                                Image(
                                    bitmap = bmp!!.asImageBitmap(),
                                    contentDescription = drawableName,
                                    modifier = Modifier.fillMaxSize(),
                                    contentScale = ContentScale.Fit,
                                )
                            }
                        }
                        Text(
                            text = drawableName,
                            style = MiuixTheme.textStyles.footnote2,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}
