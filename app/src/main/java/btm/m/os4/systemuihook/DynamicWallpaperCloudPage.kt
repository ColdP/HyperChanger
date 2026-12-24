// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 btm_m
package btm.m.os4.systemuihook

import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import btm.m.os4.systemuihook.SeamlessCard as Card
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.*
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Download
import top.yukonga.miuix.kmp.icon.symbol.Ok
import top.yukonga.miuix.kmp.symbol.toImageVector
import top.yukonga.miuix.kmp.theme.MiuixTheme
import ui.feice.mochi.basic.MochiChip
import ui.feice.mochi.basic.MochiChipGroup
import java.util.Locale

private const val CLOUD_FILTER_ALL = "__cloud_all__"

private data class CloudDownloadProgress(
    val itemUniqueId: String,
    val categoryId: String,
    val downloadedBytes: Long,
    val totalBytes: Long,
    val batchIndex: Int = 0,
    val batchTotal: Int = 0,
) {
    val percent: Int
        get() = if (totalBytes > 0L) ((downloadedBytes * 100L) / totalBytes).toInt().coerceIn(0, 100) else -1
}

@Composable
internal fun DynamicWallpaperCloudPage(back: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val service by HookApplication.service.collectAsState()
    val library = remember(context) { DynamicWallpaperLibrary(context) }
    val store = remember(context) { DynamicWallpaperPortSettingsStore(context) }
    val changed = LocalNotificationSettingsChanged.current
    val langTag = tr("dyn_wp_lang_tag", "zh")

    var mirror by remember { mutableStateOf(DynamicWallpaperCloudMirror.fromId(store.settings.cloudMirror)) }
    var requestToken by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(true) }
    var loadError by remember { mutableStateOf<String?>(null) }
    var categories by remember { mutableStateOf<List<CloudDynamicWallpaperCategory>>(emptyList()) }
    var selectedCategoryFilter by remember { mutableStateOf(CLOUD_FILTER_ALL) }
    var installedRevision by remember { mutableIntStateOf(0) }
    var installedLookup by remember { mutableStateOf<Set<String>>(emptySet()) }
    var activeDownload by remember { mutableStateOf<CloudDownloadProgress?>(null) }
    var inspectedPair by remember { mutableStateOf<Pair<CloudDynamicWallpaperCategory, CloudDynamicWallpaperItem>?>(null) }
    var showRepoSheet by remember { mutableStateOf(false) }

    fun recomputeInstalled(cats: List<CloudDynamicWallpaperCategory>): Set<String> = buildSet {
        for (cat in cats) {
            for (item in cat.items) {
                if (library.isCloudEntryInstalled(cat.id, item.key, item.sha1)) {
                    add(item.uniqueId)
                }
            }
        }
    }

    LaunchedEffect(mirror, requestToken) {
        loading = true
        loadError = null
        try {
            val loaded = withContext(Dispatchers.IO) {
                DynamicWallpaperCloudClient.fetchCatalog(mirror)
            }
            categories = loaded
            installedLookup = withContext(Dispatchers.IO) { recomputeInstalled(loaded) }
        } catch (c: CancellationException) {
            throw c
        } catch (t: Throwable) {
            loadError = t.message ?: tr("未知错误", "未知错误")
        } finally {
            loading = false
        }
    }

    LaunchedEffect(installedRevision, categories) {
        if (categories.isNotEmpty()) {
            installedLookup = withContext(Dispatchers.IO) { recomputeInstalled(categories) }
        }
    }

    fun downloadSingle(category: CloudDynamicWallpaperCategory, item: CloudDynamicWallpaperItem) {
        if (activeDownload != null) return
        scope.launch {
            activeDownload = CloudDownloadProgress(
                itemUniqueId = item.uniqueId,
                categoryId = category.id,
                downloadedBytes = 0L,
                totalBytes = item.sizeBytes,
            )
            try {
                withContext(Dispatchers.IO) {
                    library.installCloudEntry(
                        category = category,
                        item = item,
                        mirror = mirror,
                        langTag = langTag,
                        onProgress = { dl, total ->
                            activeDownload = CloudDownloadProgress(
                                itemUniqueId = item.uniqueId,
                                categoryId = category.id,
                                downloadedBytes = dl,
                                totalBytes = if (total > 0L) total else item.sizeBytes,
                            )
                        },
                    )
                    if (item.isInteractive) {
                        service?.let { InteractiveWallpaperRemote.publish(context, it) }
                    } else if (store.settings.enabled) {
                        library.syncToSandbox(store, service, force = false)
                    }
                }
                installedRevision++
                changed()
                Toast.makeText(
                    context,
                    if (item.isInteractive) tr("dyn_wp_interactive_download", "已下载「%s」，请在动态壁纸库中查看").format(item.localizedTitle(langTag))
                    else tr("dyn_wp_cloud_download_ok", "已下载「%s」并自动同步到系统主题壁纸")
                        .format(item.localizedTitle(langTag)),
                    Toast.LENGTH_SHORT,
                ).show()
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                Toast.makeText(
                    context,
                    tr("dyn_wp_cloud_download_failed", "下载失败，可尝试切换下载源后重试") +
                        (t.message?.let { " ($it)" }.orEmpty()),
                    Toast.LENGTH_LONG,
                ).show()
            } finally {
                activeDownload = null
            }
        }
    }

    fun downloadCategory(category: CloudDynamicWallpaperCategory) {
        if (activeDownload != null) return
        val pending = category.items.filter { it.uniqueId !in installedLookup }.ifEmpty { category.items }
        scope.launch {
            var okCount = 0
            try {
                withContext(Dispatchers.IO) {
                    pending.forEachIndexed { idx, item ->
                        activeDownload = CloudDownloadProgress(
                            itemUniqueId = item.uniqueId,
                            categoryId = category.id,
                            downloadedBytes = 0L,
                            totalBytes = item.sizeBytes,
                            batchIndex = idx + 1,
                            batchTotal = pending.size,
                        )
                        library.installCloudEntry(
                            category = category,
                            item = item,
                            mirror = mirror,
                            langTag = langTag,
                            onProgress = { dl, total ->
                                activeDownload = CloudDownloadProgress(
                                    itemUniqueId = item.uniqueId,
                                    categoryId = category.id,
                                    downloadedBytes = dl,
                                    totalBytes = if (total > 0L) total else item.sizeBytes,
                                    batchIndex = idx + 1,
                                    batchTotal = pending.size,
                                )
                            },
                        )
                        okCount++
                    }
                    if (pending.all { it.isInteractive }) {
                        service?.let { InteractiveWallpaperRemote.publish(context, it) }
                    } else if (store.settings.enabled && okCount > 0) {
                        library.syncToSandbox(store, service, force = false)
                    }
                }
                installedRevision++
                changed()
                Toast.makeText(
                    context,
                    if (pending.all { it.isInteractive }) tr("dyn_wp_interactive_download", "已下载「%s」，请在动态壁纸库中查看")
                        .format(category.localizedTitle(langTag))
                    else tr("dyn_wp_cloud_batch_ok", "已下载「%s」共 %d 款壁纸并自动同步")
                        .format(category.localizedTitle(langTag), okCount),
                    Toast.LENGTH_SHORT,
                ).show()
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                if (okCount > 0) {
                    runCatching {
                        withContext(Dispatchers.IO) {
                            if (store.settings.enabled) library.syncToSandbox(store, service, force = false)
                        }
                    }
                    installedRevision++
                    changed()
                }
                Toast.makeText(
                    context,
                    tr("dyn_wp_cloud_download_failed", "下载失败，可尝试切换下载源后重试") +
                        (t.message?.let { " ($it)" }.orEmpty()),
                    Toast.LENGTH_LONG,
                ).show()
            } finally {
                activeDownload = null
            }
        }
    }

    val effectiveFilter = remember(categories, selectedCategoryFilter) {
        if (selectedCategoryFilter == CLOUD_FILTER_ALL || categories.any { it.id == selectedCategoryFilter }) {
            selectedCategoryFilter
        } else CLOUD_FILTER_ALL
    }
    val visibleCategories = remember(categories, effectiveFilter) {
        if (effectiveFilter == CLOUD_FILTER_ALL) categories
        else categories.filter { it.id == effectiveFilter }
    }
    val mirrorEntries = remember { DynamicWallpaperCloudMirror.entries }

    AppPage(
        title = tr("dyn_wp_cloud_title", "云端壁纸"),
        onBack = back,
        restartScopes = setOf(
            ScopeApplication.WALLPAPER,
            ScopeApplication.THEME_MANAGER,
            ScopeApplication.AOD,
        ),
        content = { padding, scroll ->
            AppList(padding, scroll, 32) {
                // 1. Mirror Source Switcher Card (GitHub Direct / Domestic Mirrors / CDN)
                item(key = "cloud_source_card") {
                    Card(Modifier.fillMaxWidth(), cornerRadius = 26.dp) {
                        OverlayDropdownPreference(
                            title = tr("dyn_wp_cloud_mirror_title", "下载源"),
                            items = mirrorEntries.map { it.label() },
                            selectedIndex = mirrorEntries.indexOf(mirror).coerceAtLeast(0),
                            enabled = activeDownload == null,
                            onSelectedIndexChange = { idx ->
                                val chosen = mirrorEntries.getOrNull(idx) ?: return@OverlayDropdownPreference
                                if (chosen != mirror) {
                                    mirror = chosen
                                    store.update(service) { it.copy(cloudMirror = chosen.id) }
                                    changed()
                                }
                            },
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 16.dp, end = 16.dp, top = 2.dp, bottom = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = when {
                                    loading -> tr("dyn_wp_cloud_loading", "正在从云端拉取壁纸目录…")
                                    loadError != null -> tr("dyn_wp_cloud_load_failed_short", "目录加载失败，请切换下载源或重试")
                                    else -> tr("dyn_wp_cloud_stats", "共 %d 个分类 · %d 款动态壁纸")
                                        .format(categories.size, categories.sumOf { it.items.size })
                                },
                                style = MiuixTheme.textStyles.footnote1,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f).padding(end = 10.dp),
                            )
                            Box(
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background(MiuixTheme.colorScheme.primary.copy(alpha = 0.12f))
                                    .clickable(enabled = !loading && activeDownload == null) { requestToken++ }
                                    .padding(horizontal = 12.dp, vertical = 5.dp),
                            ) {
                                Text(
                                    text = tr("dyn_wp_cloud_refresh", "刷新"),
                                    style = MiuixTheme.textStyles.footnote2,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MiuixTheme.colorScheme.primary,
                                )
                            }
                        }
                    }
                }

                // 2. Category Quick-Filter Chips (Mochi Compose)
                if (!loading && loadError == null && categories.size > 1) {
                    item(key = "cloud_category_chips") {
                        AppMochiTheme {
                            MochiChipGroup(
                                modifier = Modifier.fillMaxWidth().selectableGroup(),
                                contentPadding = PaddingValues(0.dp),
                                bleed = 16.dp,
                            ) {
                                MochiChip(
                                    label = tr("dyn_wp_filter_all", "全部 (%d)")
                                        .format(categories.sumOf { it.items.size }),
                                    selected = effectiveFilter == CLOUD_FILTER_ALL,
                                    onClick = { selectedCategoryFilter = CLOUD_FILTER_ALL },
                                )
                                categories.forEach { cat ->
                                    key(cat.id) {
                                        MochiChip(
                                            label = "${cat.localizedTitle(langTag)} (${cat.items.size})",
                                            selected = effectiveFilter == cat.id,
                                            onClick = { selectedCategoryFilter = cat.id },
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // 3. Loading / Error / Empty Card
                if (loading || loadError != null || visibleCategories.isEmpty()) {
                    item(key = "cloud_state_card") {
                        Card(
                            Modifier.fillMaxWidth(),
                            cornerRadius = 26.dp,
                            insideMargin = PaddingValues(horizontal = 20.dp, vertical = 22.dp),
                        ) {
                            Column(
                                Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Text(
                                    text = when {
                                        loading -> tr("dyn_wp_cloud_loading", "正在从云端拉取壁纸目录…")
                                        loadError != null -> tr("dyn_wp_cloud_load_failed", "云端壁纸目录加载失败")
                                        else -> tr("dyn_wp_cloud_empty", "当前云端仓库暂无可用壁纸")
                                    },
                                    style = MiuixTheme.textStyles.headline1,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    text = when {
                                        loading -> mirror.subtitle()
                                        loadError != null -> tr(
                                            "dyn_wp_cloud_mirror_hint",
                                            "如果 GitHub 直连超时，请在上方“下载源”切换为国内镜像源后重试。",
                                        ) + "\n$loadError"
                                        else -> tr("dyn_wp_cloud_repo_tip", "欢迎向官方云端壁纸仓库投稿更多动态壁纸包。")
                                    },
                                    style = MiuixTheme.textStyles.body2,
                                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                )
                                if (!loading) {
                                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                        GlassDialogButton(onClick = { requestToken++ }) {
                                            Text(tr("重试", "重试"))
                                        }
                                        if (mirror == DynamicWallpaperCloudMirror.GITHUB_DIRECT && loadError != null) {
                                            GlassDialogButton(
                                                onClick = {
                                                    mirror = DynamicWallpaperCloudMirror.CN_GHFAST
                                                    store.update(service) { it.copy(cloudMirror = mirror.id) }
                                                    changed()
                                                },
                                            ) {
                                                Text(tr("dyn_wp_cloud_try_cn_mirror", "切至国内镜像"))
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                } else {
                    // 4. One Category = One Card + One Horizontal Scrolling Row
                    items(visibleCategories, key = { "cat_${it.id}" }) { category ->
                        val catInstalledCount = category.items.count { it.uniqueId in installedLookup }
                        val allInstalled = catInstalledCount >= category.items.size
                        val isBatchingThisCat = activeDownload?.categoryId == category.id && (activeDownload?.batchTotal ?: 0) > 0

                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            cornerRadius = 26.dp,
                            insideMargin = PaddingValues(vertical = 16.dp),
                        ) {
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(14.dp),
                            ) {
                                // Category Header
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 16.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Column(
                                        modifier = Modifier.weight(1f).padding(end = 10.dp),
                                        verticalArrangement = Arrangement.spacedBy(3.dp),
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        ) {
                                            Text(
                                                text = category.localizedTitle(langTag),
                                                style = MiuixTheme.textStyles.headline1,
                                                fontWeight = FontWeight.SemiBold,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            Box(
                                                modifier = Modifier
                                                    .clip(RoundedCornerShape(8.dp))
                                                    .background(MiuixTheme.colorScheme.secondaryContainer)
                                                    .padding(horizontal = 7.dp, vertical = 2.dp),
                                            ) {
                                                Text(
                                                    text = "$catInstalledCount/${category.items.size}",
                                                    style = MiuixTheme.textStyles.footnote2,
                                                    color = MiuixTheme.colorScheme.onSecondaryContainer,
                                                    fontWeight = FontWeight.Medium,
                                                )
                                            }
                                        }
                                        val sub = category.localizedSubtitle(langTag)
                                        if (sub.isNotBlank()) {
                                            Text(
                                                text = sub,
                                                style = MiuixTheme.textStyles.footnote1,
                                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                    }

                                    val pillBg = when {
                                        isBatchingThisCat -> MiuixTheme.colorScheme.primary
                                        allInstalled -> MiuixTheme.colorScheme.secondaryContainer
                                        else -> MiuixTheme.colorScheme.primary.copy(alpha = 0.13f)
                                    }
                                    val pillFg = when {
                                        isBatchingThisCat -> MiuixTheme.colorScheme.onPrimary
                                        allInstalled -> MiuixTheme.colorScheme.onSecondaryContainer
                                        else -> MiuixTheme.colorScheme.primary
                                    }
                                    Box(
                                        modifier = Modifier
                                            .clip(CircleShape)
                                            .background(pillBg)
                                            .clickable(enabled = activeDownload == null) {
                                                downloadCategory(category)
                                            }
                                            .padding(horizontal = 12.dp, vertical = 6.dp),
                                    ) {
                                        Text(
                                            text = when {
                                                isBatchingThisCat -> {
                                                    val p = activeDownload
                                                    tr("dyn_wp_cloud_downloading_batch", "下载 %d/%d")
                                                        .format(p?.batchIndex ?: 1, p?.batchTotal ?: category.items.size)
                                                }
                                                allInstalled -> tr("dyn_wp_cloud_all_installed", "已全部下载")
                                                else -> tr("dyn_wp_cloud_download_all", "全部下载")
                                            },
                                            style = MiuixTheme.textStyles.footnote2,
                                            fontWeight = FontWeight.SemiBold,
                                            color = pillFg,
                                            maxLines = 1,
                                        )
                                    }
                                }

                                // Horizontal Scrolling Row of Portrait Wallpaper Cards
                                LazyRow(
                                    modifier = Modifier.fillMaxWidth(),
                                    contentPadding = PaddingValues(horizontal = 16.dp),
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    items(category.items, key = { it.uniqueId }) { item ->
                                        val isInstalled = item.uniqueId in installedLookup
                                        val itemProgress = activeDownload?.takeIf { it.itemUniqueId == item.uniqueId }
                                        CloudWallpaperHorizontalTile(
                                            item = item,
                                            mirror = mirror,
                                            langTag = langTag,
                                            installed = isInstalled,
                                            progress = itemProgress,
                                            onClick = { inspectedPair = category to item },
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // 5. Community Repository / Contribution Card
                item(key = "cloud_repo_card") {
                    Card(Modifier.fillMaxWidth(), cornerRadius = 26.dp) {
                        SharedViewArrowPreference(
                            title = tr("dyn_wp_cloud_repo_entry", "云端壁纸仓库与投稿"),
                            summary = "github.com/ColdP/HyperChanger-Wallpaper-Library",
                            onClick = { showRepoSheet = true },
                        )
                    }
                }
            }
        },
    )

    // Detail Sheet for Inspecting & Downloading a Cloud Wallpaper
    inspectedPair?.let { (category, item) ->
        val thumb by produceState<Bitmap?>(null, item.uniqueId, mirror.id) {
            value = withContext(Dispatchers.IO) {
                DynamicWallpaperCloudClient.loadThumbnail(context, mirror, item, maxSide = 720)
            }
        }
        val isInstalled = item.uniqueId in installedLookup
        val itemProgress = activeDownload?.takeIf { it.itemUniqueId == item.uniqueId }
        val isBusyDownloading = activeDownload != null
        val fullTitle = "${category.localizedTitle(langTag)} · ${item.localizedTitle(langTag)}"

        AppActionSheet(
            show = true,
            title = fullTitle,
            summary = formatCloudItemSpecs(item),
            onDismissRequest = { if (!isBusyDownloading) inspectedPair = null },
            dismissEnabled = !isBusyDownloading,
            showCloseButton = true,
            initiallyExpanded = true,
        ) {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .width(92.dp)
                            .aspectRatio(9f / 19.5f)
                            .clip(RoundedCornerShape(18.dp))
                            .background(parseCloudAccent(item.accentHex).copy(alpha = 0.25f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        thumb?.let { bmp ->
                            Image(
                                bitmap = bmp.asImageBitmap(),
                                contentDescription = fullTitle,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                    }
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = category.sourceDevice.ifBlank { tr("dyn_wp_cloud_title", "云端壁纸") },
                            style = MiuixTheme.textStyles.body2,
                            fontWeight = FontWeight.SemiBold,
                            color = MiuixTheme.colorScheme.primary,
                        )
                        Text(
                            text = if (item.isInteractive) {
                                tr("dyn_wp_interactive_cloud", "下载并启用后，在系统「锁屏搭配 → 交互壁纸」中编辑和应用。")
                            } else if (isInstalled) {
                                tr("dyn_wp_cloud_detail_installed", "已下载到本地壁纸库，可在系统主题壁纸或锁屏编辑中选用。")
                            } else {
                                tr("dyn_wp_cloud_detail_ready", "下载后将自动归入「%s」分组并同步到系统主题壁纸。")
                                    .format(category.localizedTitle(langTag))
                            },
                            style = MiuixTheme.textStyles.footnote1,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            if (item.isInteractive) CloudSmallBadge(tr("dyn_wp_badge_interactive", "交互"))
                            if (item.allKeyFrame) CloudSmallBadge(tr("dyn_wp_badge_all_kf", "全关键帧"))
                            if (item.supportFullScreenAod) CloudSmallBadge(tr("dyn_wp_badge_aod", "全屏 AOD"))
                            if (item.cmf.isNotBlank()) CloudSmallBadge("CMF ${item.cmf}")
                        }
                    }
                }

                if (itemProgress != null) {
                    val fraction = if (itemProgress.percent >= 0) itemProgress.percent / 100f else 0.25f
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = tr("dyn_wp_cloud_downloading", "正在下载动态壁纸…"),
                                style = MiuixTheme.textStyles.footnote1,
                                color = MiuixTheme.colorScheme.primary,
                                fontWeight = FontWeight.Medium,
                            )
                            Text(
                                text = if (itemProgress.percent >= 0) "${itemProgress.percent}%" else "...",
                                style = MiuixTheme.textStyles.footnote1,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            )
                        }
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(6.dp)
                                .clip(CircleShape)
                                .background(MiuixTheme.colorScheme.secondaryContainer),
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth(fraction.coerceIn(0.05f, 1f))
                                    .fillMaxHeight()
                                    .clip(CircleShape)
                                    .background(MiuixTheme.colorScheme.primary),
                            )
                        }
                    }
                }

                AppSheetListCard {
                    MochiSheetListRow(
                        title = if (isInstalled) {
                            tr("dyn_wp_cloud_redownload_item", "重新下载并覆盖同步")
                        } else {
                            tr("dyn_wp_cloud_download_item", "下载并同步到系统主题壁纸")
                        },
                        chevron = true,
                        enabled = !isBusyDownloading,
                        onClick = { downloadSingle(category, item) },
                    )
                    if (category.items.size > 1) {
                        val remaining = category.items.count { it.uniqueId !in installedLookup }
                        MochiSheetListRow(
                            title = if (remaining > 0) {
                                tr("dyn_wp_cloud_download_cat_rest", "下载「%s」剩余 %d 款壁纸")
                                    .format(category.localizedTitle(langTag), remaining)
                            } else {
                                tr("dyn_wp_cloud_download_cat_all", "重新下载整个「%s」分类")
                                    .format(category.localizedTitle(langTag))
                            },
                            chevron = true,
                            enabled = !isBusyDownloading,
                            onClick = {
                                inspectedPair = null
                                downloadCategory(category)
                            },
                        )
                    }
                }
            }
        }
    }

    if (showRepoSheet) {
        AppActionSheet(
            show = true,
            title = tr("dyn_wp_cloud_repo_dialog_title", "HyperChanger 云端壁纸仓库"),
            summary = "github.com/ColdP/HyperChanger-Wallpaper-Library",
            onDismissRequest = { showRepoSheet = false },
            showCloseButton = true,
        ) {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Text(
                    text = tr(
                        "dyn_wp_cloud_repo_dialog_msg",
                        "您可以在 GitHub 仓库中查看动态壁纸包开发规范（docs/wallpaper-pack-spec.md），并通过 Pull Request 提交新的动态壁纸分类包，审核合并后将自动出现在云端壁纸列表中。",
                    ),
                    style = MiuixTheme.textStyles.body2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
                AppSheetListCard {
                    MochiSheetListRow(
                        title = tr("dyn_wp_cloud_open_github", "前往 GitHub 仓库"),
                        chevron = true,
                        onClick = {
                            showRepoSheet = false
                            runCatching {
                                context.startActivity(
                                    Intent(Intent.ACTION_VIEW, Uri.parse(DYN_WP_CLOUD_REPO_URL))
                                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                                )
                            }
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun CloudWallpaperHorizontalTile(
    item: CloudDynamicWallpaperItem,
    mirror: DynamicWallpaperCloudMirror,
    langTag: String,
    installed: Boolean,
    progress: CloudDownloadProgress?,
    onClick: () -> Unit,
) {
    val context = LocalContext.current
    val thumb by produceState<Bitmap?>(null, item.uniqueId, mirror.id) {
        value = withContext(Dispatchers.IO) {
            DynamicWallpaperCloudClient.loadThumbnail(context, mirror, item, maxSide = 420)
        }
    }
    val accent = remember(item.accentHex) { parseCloudAccent(item.accentHex) }
    val shape = RoundedCornerShape(20.dp)

    Box(
        modifier = Modifier
            .width(132.dp)
            .aspectRatio(9f / 16f)
            .clip(shape)
            .background(accent.copy(alpha = 0.24f))
            .border(0.8.dp, MiuixTheme.colorScheme.dividerLine.copy(alpha = 0.35f), shape)
            .clickable(onClick = onClick),
    ) {
        if (thumb != null) {
            Image(
                bitmap = thumb!!.asImageBitmap(),
                contentDescription = item.localizedTitle(langTag),
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.45f)
                .align(Alignment.BottomCenter)
                .background(
                    Brush.verticalGradient(
                        listOf(Color.Transparent, Color.Black.copy(alpha = 0.76f)),
                    ),
                ),
        )
        // Top-left technical tag
        val leftTag = when {
            item.isInteractive -> tr("dyn_wp_badge_interactive", "交互")
            item.cmf.isNotBlank() -> item.cmf
            item.allKeyFrame -> "All-I"
            else -> ""
        }
        if (leftTag.isNotBlank()) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(8.dp)
                    .clip(RoundedCornerShape(9.dp))
                    .background(Color.Black.copy(alpha = 0.44f))
                    .padding(horizontal = 6.dp, vertical = 2.dp),
            ) {
                Text(
                    text = leftTag,
                    fontSize = 9.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = Color.White,
                )
            }
        }
        // Top-right download / installed status pill
        Box(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(8.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(
                    when {
                        progress != null -> MiuixTheme.colorScheme.primary
                        installed -> MiuixTheme.colorScheme.primary.copy(alpha = 0.90f)
                        else -> Color.Black.copy(alpha = 0.46f)
                    },
                )
                .padding(horizontal = if (progress != null) 7.dp else 6.dp, vertical = 4.dp),
            contentAlignment = Alignment.Center,
        ) {
            when {
                progress != null -> Text(
                    text = if (progress.percent >= 0) "${progress.percent}%" else "…",
                    fontSize = 9.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MiuixTheme.colorScheme.onPrimary,
                )
                installed -> Image(
                    imageVector = MiuixIcons.Symbol.Ok.toImageVector(),
                    contentDescription = tr("dyn_wp_cloud_installed_tag", "已下载"),
                    modifier = Modifier.size(12.dp),
                    colorFilter = ColorFilter.tint(MiuixTheme.colorScheme.onPrimary),
                )
                else -> Image(
                    imageVector = MiuixIcons.Symbol.Download.toImageVector(),
                    contentDescription = tr("下载", "下载"),
                    modifier = Modifier.size(12.dp),
                    colorFilter = ColorFilter.tint(Color.White),
                )
            }
        }
        // Bottom metadata
        Column(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 9.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Box(
                    Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(accent),
                )
                Text(
                    text = item.localizedTitle(langTag),
                    style = MiuixTheme.textStyles.footnote1,
                    fontWeight = FontWeight.SemiBold,
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                text = buildString {
                    if (item.fps > 0) append("${item.fps}fps")
                    if (item.sizeBytes > 0L) {
                        if (isNotEmpty()) append(" · ")
                        append(String.format(Locale.US, "%.1f MB", item.sizeBytes / 1048576f))
                    }
                },
                fontSize = 10.sp,
                color = Color.White.copy(alpha = 0.80f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun CloudSmallBadge(text: String) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(MiuixTheme.colorScheme.primary.copy(alpha = 0.12f))
            .padding(horizontal = 7.dp, vertical = 3.dp),
    ) {
        Text(
            text = text,
            style = MiuixTheme.textStyles.footnote2,
            color = MiuixTheme.colorScheme.primary,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
        )
    }
}

private fun parseCloudAccent(hex: String): Color = runCatching {
    Color(android.graphics.Color.parseColor(hex))
}.getOrDefault(Color(0xFF5C63E5))

private fun formatCloudItemSpecs(item: CloudDynamicWallpaperItem): String = buildString {
    if (item.width > 0 && item.height > 0) append("${item.width}×${item.height}")
    if (item.fps > 0) {
        if (isNotEmpty()) append(" · ")
        append("${item.fps} FPS")
    }
    if (item.durationMs > 0L) {
        if (isNotEmpty()) append(" · ")
        append(String.format(Locale.US, "%.1fs", item.durationMs / 1000f))
    }
    if (item.sizeBytes > 0L) {
        if (isNotEmpty()) append(" · ")
        append(String.format(Locale.US, "%.1f MB", item.sizeBytes / 1048576f))
    }
}
