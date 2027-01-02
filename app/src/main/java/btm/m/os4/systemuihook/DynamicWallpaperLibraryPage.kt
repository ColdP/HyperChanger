// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 btm_m
package btm.m.os4.systemuihook

import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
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
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import btm.m.os4.systemuihook.InterfaceSwitchPreference as SwitchPreference
import btm.m.os4.systemuihook.SeamlessCard as Card
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.*
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Add
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import top.yukonga.miuix.kmp.symbol.toImageVector
import top.yukonga.miuix.kmp.theme.MiuixTheme
import ui.feice.mochi.basic.MochiChip
import ui.feice.mochi.basic.MochiChipGroup
import java.util.Locale

private const val FILTER_ALL = "__all__"

private data class PendingVideoImport(
    val uri: Uri,
    val fileName: String,
    val probe: DynamicWallpaperVideoProbe,
)

@Composable
internal fun DynamicWallpaperLibraryPage(
    onOpenCloud: () -> Unit,
    back: () -> Unit,
) {
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val service by HookApplication.service.collectAsState()
    val library = remember(context) { DynamicWallpaperLibrary(context) }
    val store = remember(context) { DynamicWallpaperPortSettingsStore(context) }
    var settings by remember { mutableStateOf(store.settings) }
    var packs by remember { mutableStateOf<List<DynamicWallpaperPack>>(emptyList()) }
    var selectedFilter by remember { mutableStateOf(FILTER_ALL) }
    var busy by remember { mutableStateOf(false) }
    var syncing by remember { mutableStateOf(false) }
    var statusMessage by remember { mutableStateOf<String?>(null) }

    // Wallpaper detail / rename / delete sheets
    var inspectedEntry by remember { mutableStateOf<DynamicWallpaperEntry?>(null) }
    var renamingEntry by remember { mutableStateOf<DynamicWallpaperEntry?>(null) }
    var renameText by remember { mutableStateOf("") }
    var deletingEntry by remember { mutableStateOf<DynamicWallpaperEntry?>(null) }

    // Custom group create / manage / rename / delete / export state
    var showCreateGroupSheet by remember { mutableStateOf(false) }
    var createGroupName by remember { mutableStateOf("") }
    var createGroupSyncEnabled by remember { mutableStateOf(true) }
    var createGroupAodEnabled by remember { mutableStateOf(true) }

    var managingGroup by remember { mutableStateOf<DynamicWallpaperPack?>(null) }
    var renamingGroup by remember { mutableStateOf<DynamicWallpaperPack?>(null) }
    var renameGroupText by remember { mutableStateOf("") }
    var deletingGroup by remember { mutableStateOf<DynamicWallpaperPack?>(null) }
    var exportingPack by remember { mutableStateOf<DynamicWallpaperPack?>(null) }

    // Import sheet state
    var showImportSheet by remember { mutableStateOf(false) }
    var pendingVideo by remember { mutableStateOf<PendingVideoImport?>(null) }
    var importTitle by remember { mutableStateOf("") }
    var importTargetGroupId by remember { mutableStateOf<String?>(null) }
    var importNewGroupName by remember { mutableStateOf("") }
    var importCoverUri by remember { mutableStateOf<Uri?>(null) }
    var importAllKeyFrame by remember { mutableStateOf(false) }

    val changed = LocalNotificationSettingsChanged.current

    fun autoSyncNow(force: Boolean = false, toastText: String? = null) {
        if (!store.settings.enabled) return
        scope.launch {
            syncing = true
            runCatching {
                withContext(Dispatchers.IO) {
                    library.syncToSandbox(store, service, force = force)
                }
            }.onSuccess { stage ->
                settings = store.settings
                statusMessage = tr("dyn_wp_auto_synced", "已自动同步 %d 个分组 · %d 款壁纸到系统沙盒")
                    .format(stage.stagedGroupCount, stage.stagedCount)
                if (toastText != null) {
                    Toast.makeText(context, toastText, Toast.LENGTH_SHORT).show()
                }
            }.onFailure { err ->
                val msg = tr("dyn_wp_stage_failed", "资源同步失败") + ": " + (err.message ?: tr("未知错误", "未知错误"))
                statusMessage = msg
                Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
            }
            syncing = false
        }
    }

    LaunchedEffect(library) {
        packs = withContext(Dispatchers.IO) { library.listPacks() }
        if (store.settings.enabled) {
            syncing = true
            runCatching {
                withContext(Dispatchers.IO) { library.syncToSandbox(store, service, force = false) }
            }.onSuccess { stage ->
                settings = store.settings
                statusMessage = tr("dyn_wp_auto_synced", "已自动同步 %d 个分组 · %d 款壁纸到系统沙盒")
                    .format(stage.stagedGroupCount, stage.stagedCount)
            }
            syncing = false
        }
    }

    LaunchedEffect(service) {
        service?.let { svc ->
            withContext(Dispatchers.IO) { store.syncRemote(svc) }
            settings = store.settings
        }
    }

    fun runTask(errorPrefix: String, block: suspend () -> Unit) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                block()
            } catch (c: CancellationException) {
                throw c
            } catch (e: Throwable) {
                val msg = "$errorPrefix: ${e.message ?: tr("未知错误", "未知错误")}"
                statusMessage = msg
                Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
            } finally {
                busy = false
            }
        }
    }

    val videoPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        runTask(tr("dyn_wp_probe_failed", "无法解析所选视频")) {
            val loaded = withContext(Dispatchers.IO) {
                val name = appearanceAssetDisplayName(context, uri).ifBlank { "DynamicWallpaper.mp4" }
                val probe = library.probeVideoUri(uri)
                PendingVideoImport(uri = uri, fileName = name, probe = probe)
            }
            pendingVideo = loaded
            importTitle = loaded.fileName.substringBeforeLast('.').trim().take(60).ifBlank { loaded.fileName.take(60) }
            val customGroups = packs.filterNot { it.isBuiltIn }
            if (importTargetGroupId == null || customGroups.none { it.id == importTargetGroupId }) {
                val currentSelectedCustom = customGroups.firstOrNull { it.id == selectedFilter }
                importTargetGroupId = currentSelectedCustom?.id ?: customGroups.firstOrNull()?.id
            }
            if (importTargetGroupId == null && importNewGroupName.isBlank()) {
                importNewGroupName = tr("dyn_wp_group_imported", "我的导入")
            }
            importCoverUri = null
            importAllKeyFrame = false
        }
    }

    val coverPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) importCoverUri = uri
    }

    var conversion by remember { mutableStateOf<String?>(null) }
    fun importArchive(uri: Uri, tendies: Boolean) {
        runTask(tr("dyn_wp_zip_import_failed", "壁纸包导入失败")) {
            val (imported, stage) = withContext(Dispatchers.IO) {
                val res = if (tendies || appearanceAssetDisplayName(context, uri).endsWith(".tendies", true)) {
                    val job = kotlinx.coroutines.currentCoroutineContext()[kotlinx.coroutines.Job]
                    try {
                        listOf(library.importTendies(uri) { index, total, percent ->
                            if (job?.isActive == false) throw CancellationException()
                            conversion = tr("dyn_wp_tendies_progress", "正在转换交互壁纸 %1\$d/%2\$d · %3\$d%%").format(index, total, percent)
                        })
                    } catch (e: CancellationException) { throw e }
                    catch (e: Throwable) {
                        android.util.Log.e("HyperChangerTendies", "Failed to import .tendies", e)
                        val detail = "${e::class.java.simpleName}: ${e.message.orEmpty().take(120)}"
                        throw IllegalArgumentException(tr("dyn_wp_tendies_error", "无法转换交互壁纸，请检查网络连接、文件格式和剩余空间。") + "\n($detail)", e)
                    }
                    finally { conversion = null }
                } else library.importPackZip(uri)
                // Newly imported packs default to enabled and auto-sync to system sandbox immediately.
                val s = if (store.settings.enabled) {
                    library.syncToSandbox(store, service, force = false)
                } else null
                res to s
            }
            settings = store.settings
            packs = withContext(Dispatchers.IO) { library.listPacks() }
            showImportSheet = false
            imported.firstOrNull()?.let { selectedFilter = it.id }
            val count = imported.sumOf { it.entries.size }
            val msg = tr("dyn_wp_zip_import_ok", "已导入 %d 款动态壁纸").format(count)
            statusMessage = stage?.let {
                tr("dyn_wp_auto_synced", "已自动同步 %d 个分组 · %d 款壁纸到系统沙盒")
                    .format(it.stagedGroupCount, it.stagedCount)
            } ?: msg
            changed()
            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
        }
    }

    val zipPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) importArchive(uri, false)
    }
    val tendiesPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) importArchive(uri, true)
    }

    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/zip"),
    ) { uri ->
        val pack = exportingPack
        exportingPack = null
        if (uri == null || pack == null) return@rememberLauncherForActivityResult
        runTask(tr("dyn_wp_export_failed", "导出失败")) {
            withContext(Dispatchers.IO) { library.exportPackToUri(pack, uri) }
            Toast.makeText(context, tr("dyn_wp_export_ok", "已导出壁纸包"), Toast.LENGTH_SHORT).show()
        }
    }

    val builtInPacks = remember(packs) { packs.filter { it.isBuiltIn } }
    val customGroups = remember(packs) { packs.filterNot { it.isBuiltIn } }
    val cards = remember(packs, settings.disabledEntryIds) {
        packs.associate { pack ->
            pack.id to pack.entries.groupBy { if (it.isInteractive) it.colorFamily ?: it.id else it.id }.values.map { colors ->
                colors.firstOrNull { it.id !in settings.disabledEntryIds } ?: colors.first()
            }
        }
    }
    val allEntries = remember(cards) { cards.values.flatten() }
    val packById = remember(packs) { packs.associateBy { it.id } }

    val effectiveFilter = remember(packs, selectedFilter) {
        if (selectedFilter == FILTER_ALL || packs.any { it.id == selectedFilter }) selectedFilter else FILTER_ALL
    }
    val selectedPack = remember(packs, effectiveFilter) {
        if (effectiveFilter == FILTER_ALL) null else packById[effectiveFilter]
    }
    val filteredEntries = remember(cards, effectiveFilter) {
        when (effectiveFilter) {
            FILTER_ALL -> allEntries
            else -> cards[effectiveFilter].orEmpty()
        }
    }

    fun openImportForGroup(groupId: String?) {
        pendingVideo = null
        importTitle = ""
        importTargetGroupId = groupId ?: customGroups.firstOrNull()?.id
        importNewGroupName = if (importTargetGroupId == null) tr("dyn_wp_group_imported", "我的导入") else ""
        importCoverUri = null
        importAllKeyFrame = false
        showImportSheet = true
    }

    AppPage(
        title = tr("dyn_wp_library_title", "动态壁纸库"),
        onBack = back,
        restartScopes = setOf(
            ScopeApplication.WALLPAPER,
            ScopeApplication.THEME_MANAGER,
            ScopeApplication.AOD,
            ScopeApplication.SYSTEM_UI,
        ),
        floatingToolbarPosition = ToolbarPosition.BottomCenter,
        floatingToolbar = {
            Box(Modifier.fillMaxWidth().padding(end = 20.dp), contentAlignment = Alignment.CenterEnd) {
                GlassActionButton(
                    enabled = !busy,
                    onClick = {
                        val preselected = selectedPack?.takeUnless { it.isBuiltIn }?.id
                        openImportForGroup(preselected)
                    },
                    size = 60.dp,
                    surfaceColor = MiuixTheme.colorScheme.primary,
                ) {
                    Icon(
                        rememberSymbolPainter(MiuixIcons.Symbol.Add),
                        tr("dyn_wp_import_button", "导入动态壁纸"),
                        Modifier.size(24.dp),
                        tint = MiuixTheme.colorScheme.onPrimary,
                    )
                }
            }
        },
        content = { padding, scroll ->
            AppList(padding, scroll, 112) {
                // 1. Master Toggle + Cloud Wallpapers Card (same card, Cloud entry directly under toggle)
                item(key = "master_card") {
                    Card(Modifier.fillMaxWidth(), cornerRadius = 26.dp) {
                        SwitchPreference(
                            title = tr("dyn_wp_enable_title", "启用动态壁纸导入"),
                            summary = tr(
                                "dyn_wp_enable_summary_v3",
                                "默认开启；云端下载与本地导入的动态壁纸会自动下发到系统沙盒，请在系统主题壁纸或锁屏编辑中选用",
                            ),
                            checked = settings.enabled,
                            enabled = !busy,
                            onCheckedChange = { enable ->
                                store.update(service) { it.copy(enabled = enable) }
                                settings = store.settings
                                changed()
                                if (enable) {
                                    autoSyncNow(force = false)
                                } else {
                                    statusMessage = null
                                }
                            },
                        )
                        SwitchPreference(
                            title = tr("dyn_wp_tendies_live_title", "测试版实时渲染"),
                            summary = tr(
                                "dyn_wp_tendies_live_summary",
                                "绕过 MP4 循环，用硬件 Canvas + 120Hz VSync 实时直绘交互壁纸（需重新导入 .tendies；耗电较高）",
                            ),
                            checked = settings.tendiesLiveRender,
                            enabled = !busy,
                            onCheckedChange = { enable ->
                                store.update(service) { it.copy(tendiesLiveRender = enable) }
                                settings = store.settings
                                changed()
                            },
                        )
                        SharedViewArrowPreference(
                            title = tr("dyn_wp_cloud_title", "云端壁纸"),
                            summary = tr(
                                "dyn_wp_cloud_entry_summary",
                                "在线浏览和下载动态壁纸与交互壁纸，支持换源",
                            ),
                            enabled = !busy,
                            onClick = onOpenCloud,
                        )
                        InterfaceArrowPreference(
                            title = tr("dyn_wp_tendies_site", "下载交互壁纸"),
                            summary = tr("dyn_wp_tendies_site_info", "在 Cowabunga 下载 .tendies 文件，再点「+」导入"),
                            enabled = !busy,
                            onClick = {
                                runCatching {
                                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://cowabun.ga/wallpapers")))
                                }.onFailure { Toast.makeText(context, tr("dyn_wp_tendies_browser", "无法打开下载页面"), Toast.LENGTH_SHORT).show() }
                            },
                        )
                    }
                }

                if (syncing || statusMessage != null) {
                    item(key = "status_note") {
                        Text(
                            text = if (syncing) tr("dyn_wp_syncing", "正在自动同步壁纸库到系统沙盒…") else statusMessage.orEmpty(),
                            style = MiuixTheme.textStyles.footnote1,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                        )
                    }
                }

                // 2. Mochi Compose Selection Chips (matching Aura-Player Lyric Bookmarks style)
                item(key = "filter_chips") {
                    AppMochiTheme {
                        MochiChipGroup(
                            modifier = Modifier.fillMaxWidth().selectableGroup(),
                            contentPadding = PaddingValues(0.dp),
                            bleed = 16.dp,
                        ) {
                            MochiChip(
                                label = tr("dyn_wp_filter_all", "全部 (%d)").format(allEntries.size),
                                selected = effectiveFilter == FILTER_ALL,
                                onClick = { selectedFilter = FILTER_ALL },
                            )
                            builtInPacks.forEach { pack ->
                                key(pack.id) {
                                    MochiChip(
                                        label = "${pack.displayTitle()} (${pack.entries.size})",
                                        selected = effectiveFilter == pack.id,
                                        onClick = { selectedFilter = pack.id },
                                    )
                                }
                            }
                            customGroups.forEach { group ->
                                key(group.id) {
                                    CustomGroupChip(
                                        label = "${group.displayTitle()} (${cards[group.id].orEmpty().size})",
                                        selected = effectiveFilter == group.id,
                                        onClick = { selectedFilter = group.id },
                                        onManage = {
                                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                            managingGroup = group
                                        },
                                    )
                                }
                            }
                            CreateGroupPill(
                                label = tr("dyn_wp_new_group_tab", "新建"),
                                onClick = {
                                    createGroupName = ""
                                    createGroupSyncEnabled = true
                                    createGroupAodEnabled = true
                                    showCreateGroupSheet = true
                                },
                            )
                        }
                    }
                }

                // 3. Selected Pack / Group Settings Card (Built-in pack toggle OR Full Custom Group Settings)
                selectedPack?.let { pack ->
                    val packImportOn = settings.isPackImportEnabled(pack.id)
                    item(key = "group_settings_${pack.id}") {
                        Card(Modifier.fillMaxWidth(), cornerRadius = 26.dp) {
                            if (pack.isBuiltIn) {
                                SwitchPreference(
                                    title = tr("dyn_wp_group_import_toggle", "同步「%s」到系统主题壁纸").format(pack.displayTitle()),
                                    summary = tr(
                                        "dyn_wp_builtin_group_hint",
                                        "Xiaomi 18 Pro Max 原生内置分组（不参与自定义分组）",
                                    ),
                                    checked = packImportOn,
                                    enabled = !busy,
                                    onCheckedChange = { checked ->
                                        store.update(service) { s ->
                                            val next = if (checked) s.disabledPackIds - pack.id else s.disabledPackIds + pack.id
                                            s.copy(disabledPackIds = next)
                                        }
                                        settings = store.settings
                                        changed()
                                        autoSyncNow(force = false)
                                    },
                                )
                            } else {
                                SwitchPreference(
                                    title = tr("dyn_wp_group_import_toggle", "同步「%s」到系统主题壁纸").format(pack.displayTitle()),
                                    summary = tr(
                                        "dyn_wp_custom_group_sync_hint",
                                        "开启后将在系统主题壁纸中同步显示「%s」分组；长按上方分组标签也可管理",
                                    ).format(pack.displayTitle()),
                                    checked = packImportOn,
                                    enabled = !busy,
                                    onCheckedChange = { checked ->
                                        store.update(service) { s ->
                                            val next = if (checked) s.disabledPackIds - pack.id else s.disabledPackIds + pack.id
                                            s.copy(disabledPackIds = next)
                                        }
                                        settings = store.settings
                                        changed()
                                        autoSyncNow(force = false)
                                    },
                                )
                                SharedViewArrowPreference(
                                    title = tr("dyn_wp_group_manage_action", "分组设置与管理"),
                                    summary = tr(
                                        "dyn_wp_group_manage_summary",
                                        "重命名、全屏 AOD 标记、导入视频、导出或删除分组",
                                    ),
                                    enabled = !busy,
                                    onClick = { managingGroup = pack },
                                )
                            }
                        }
                    }
                }

                // 4. Visual 2-Column Wallpaper Library Grid
                if (filteredEntries.isEmpty()) {
                    item(key = "empty_gallery") {
                        Card(
                            Modifier.fillMaxWidth(),
                            cornerRadius = 26.dp,
                            insideMargin = PaddingValues(horizontal = 20.dp, vertical = 26.dp),
                        ) {
                            Column(
                                Modifier.fillMaxWidth(),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Text(
                                    tr("dyn_wp_empty_group", "当前分组还没有动态壁纸"),
                                    style = MiuixTheme.textStyles.headline1,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    tr(
                                        "dyn_wp_empty_group_hint_v2",
                                        "可前往「云端壁纸」下载 Xiaomi 18 Pro Max 等动态壁纸，或点击右下角 + 按钮导入本地 MP4 / MOV / MKV 视频与壁纸包 ZIP。",
                                    ),
                                    style = MiuixTheme.textStyles.body2,
                                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    Box(
                                        modifier = Modifier
                                            .clip(CircleShape)
                                            .background(MiuixTheme.colorScheme.primary)
                                            .clickable(enabled = !busy) { onOpenCloud() }
                                            .padding(horizontal = 18.dp, vertical = 9.dp),
                                    ) {
                                        Text(
                                            tr("dyn_wp_open_cloud_btn", "浏览云端壁纸"),
                                            style = MiuixTheme.textStyles.footnote1,
                                            fontWeight = FontWeight.SemiBold,
                                            color = MiuixTheme.colorScheme.onPrimary,
                                        )
                                    }
                                    if (selectedPack != null && !selectedPack.isBuiltIn) {
                                        Box(
                                            modifier = Modifier
                                                .clip(CircleShape)
                                                .background(MiuixTheme.colorScheme.secondaryContainer)
                                                .clickable(enabled = !busy) { openImportForGroup(selectedPack.id) }
                                                .padding(horizontal = 16.dp, vertical = 9.dp),
                                        ) {
                                            Text(
                                                tr("dyn_wp_import_into_group", "导入视频到此分组"),
                                                style = MiuixTheme.textStyles.footnote1,
                                                fontWeight = FontWeight.SemiBold,
                                                color = MiuixTheme.colorScheme.onSecondaryContainer,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                } else {
                    val rows = filteredEntries.chunked(2)
                    items(rows.size, key = { idx -> "row_${effectiveFilter}_$idx" }) { idx ->
                        val pair = rows[idx]
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            pair.forEach { entry ->
                                val pack = packById[entry.packId]
                                val imported = settings.isEntryImportEnabled(entry.packId, entry.id)
                                DynamicWallpaperGridTile(
                                    entry = entry,
                                    packTitle = pack?.displayTitle().orEmpty(),
                                    sourceDevice = pack?.sourceDevice.orEmpty(),
                                    importEnabled = imported,
                                    library = library,
                                    modifier = Modifier.weight(1f),
                                    onClick = { if (!busy) inspectedEntry = entry },
                                )
                            }
                            if (pair.size == 1) {
                                Spacer(Modifier.weight(1f))
                            }
                        }
                    }
                }

                // 5. Playback & Transition Settings (concise, uncluttered)
                item(key = "settings_playback") {
                    Group(tr("dyn_wp_group_playback", "播放与过渡")) {
                        OverlayDropdownPreference(
                            title = tr("dyn_wp_playback_mode", "播放模式"),
                            items = listOf(
                                tr("dyn_wp_mode_all_keyframe", "全关键帧丝滑过渡"),
                                tr("dyn_wp_mode_loop", "循环播放"),
                                tr("dyn_wp_mode_once", "亮屏播放一次"),
                            ),
                            selectedIndex = settings.playbackMode,
                            enabled = !busy,
                            onSelectedIndexChange = { mode ->
                                store.update(service) { it.copy(playbackMode = mode) }
                                settings = store.settings
                                changed()
                            },
                        )
                        ParameterIntSlide(
                            title = tr("dyn_wp_playback_speed", "播放速度"),
                            value = settings.playbackSpeedPercent,
                            range = 50..200,
                            suffix = "%",
                            defaultValue = 100,
                            enabled = !busy,
                        ) { speed ->
                            store.update(service) { it.copy(playbackSpeedPercent = speed) }
                            settings = store.settings
                            changed()
                        }
                        SwitchPreference(
                            title = tr("dyn_wp_fullscreen_aod_compat", "全屏息屏显示兼容"),
                            summary = tr("dyn_wp_fullscreen_aod_compat_summary", "为移植与导入壁纸标记支持全屏 AOD 过渡能力"),
                            checked = settings.fullScreenAodCompat,
                            enabled = !busy,
                            onCheckedChange = { v ->
                                store.update(service) { it.copy(fullScreenAodCompat = v) }
                                settings = store.settings
                                changed()
                                autoSyncNow(force = false)
                            },
                        )
                        AnimatedVisibility(
                            visible = settings.playbackMode == DYN_WP_PLAYBACK_ALL_KEYFRAME,
                            enter = fadeIn(tween(180)) + scaleIn(tween(180), initialScale = .96f),
                            exit = fadeOut(tween(140)) + scaleOut(tween(140), targetScale = .96f),
                        ) {
                            SwitchPreference(
                                title = tr("dyn_wp_force_reverse", "强开息屏倒放过渡"),
                                summary = tr(
                                    "dyn_wp_force_reverse_summary",
                                    "针对未开启系统全屏息屏的机型，息屏时强制触发全关键帧丝滑倒放",
                                ),
                                checked = settings.forceReverseTransition,
                                enabled = !busy,
                                onCheckedChange = { v ->
                                    store.update(service) { it.copy(forceReverseTransition = v) }
                                    settings = store.settings
                                    changed()
                                },
                            )
                        }
                    }
                }

                // 6. System Integration Settings
                item(key = "settings_integration") {
                    Group(tr("dyn_wp_group_integration", "系统集成与兼容")) {
                        SwitchPreference(
                            title = tr("dyn_wp_inject_theme", "注入到系统主题壁纸库"),
                            summary = tr(
                                "dyn_wp_inject_theme_summary_v2",
                                "将云端下载与本地自定义分组同步注入系统“主题壁纸”与“锁屏编辑”",
                            ),
                            checked = settings.injectIntoThemeManager,
                            enabled = !busy,
                            onCheckedChange = { v ->
                                store.update(service) { it.copy(injectIntoThemeManager = v) }
                                settings = store.settings
                                changed()
                            },
                        )
                        SwitchPreference(
                            title = tr("dyn_wp_bypass_validation", "绕过主题壁纸视频校验"),
                            summary = tr(
                                "dyn_wp_bypass_validation_summary",
                                "跳过 4K/8K、杜比、60fps 与高码率视频在主题壁纸和锁屏编辑中的拦截弹窗",
                            ),
                            checked = settings.bypassVideoValidation,
                            enabled = !busy,
                            onCheckedChange = { v ->
                                store.update(service) { it.copy(bypassVideoValidation = v) }
                                settings = store.settings
                                changed()
                            },
                        )
                    }
                }
            }
        },
    )

    // Wallpaper Detail Sheet (Import Toggle + Custom Group Assignment for imported items — NO Apply button)
    inspectedEntry?.let { entry ->
        val pack = packById[entry.packId]
        val colors = if (entry.isInteractive && entry.colorFamily != null) pack?.entries.orEmpty().filter {
            it.isInteractive && it.colorFamily == entry.colorFamily
        } else emptyList()
        val hasColors = colors.size > 1
        val thumb by produceState<Bitmap?>(null, entry.id) {
            value = withContext(Dispatchers.IO) { library.decodeThumbnail(entry, maxSide = 720) }
        }
        val packImportOn = settings.isPackImportEnabled(entry.packId)
        val entryImportOn = settings.isEntryImportEnabled(entry.packId, entry.id)
        val fullTitle = if (pack != null) "${pack.displayTitle()} · ${entry.displayTitle()}" else entry.displayTitle()

        AppActionSheet(
            show = deletingEntry == null && renamingEntry == null,
            title = fullTitle,
            enableDropdownNavigation = hasColors,
            summary = formatWallpaperSpecs(entry),
            onDismissRequest = { if (!busy) inspectedEntry = null },
            dismissEnabled = !busy,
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
                            .background(parseAccentColor(entry.accentHex).copy(alpha = 0.25f)),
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
                            text = pack?.sourceDevice?.takeIf { it.isNotBlank() } ?: "Xiaomi 18 Pro Max",
                            style = MiuixTheme.textStyles.body2,
                            fontWeight = FontWeight.SemiBold,
                            color = MiuixTheme.colorScheme.primary,
                        )
                        Text(
                            text = if (entry.isInteractive && service == null) {
                                tr("dyn_wp_interactive_offline", "尚未连接 LSPosed，当前仅可预览。")
                            } else if (entry.isInteractive && entryImportOn && settings.enabled) {
                                tr("dyn_wp_interactive_guide", "在 LSPosed 勾选「息屏与锁屏」「主题壁纸」「壁纸」和「系统界面」。进入「锁屏搭配 → 交互壁纸」，编辑后点「应用」。全屏息屏请选择「和锁屏一致」。")
                            } else if (entry.isInteractive) {
                                tr("dyn_wp_interactive_paused", "请开启动态壁纸导入，并启用该分组和壁纸。")
                            } else if (entryImportOn && settings.enabled) {
                                tr("dyn_wp_detail_synced_tip", "已纳入系统主题壁纸同步列表，请直接在系统主题壁纸或锁屏编辑中应用。")
                            } else {
                                tr("dyn_wp_detail_paused_tip", "已暂停同步到系统主题壁纸，开启下方开关后将自动下发。")
                            },
                            style = MiuixTheme.textStyles.footnote1,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            if (entry.isInteractive) SmallMetaBadge(tr("dyn_wp_badge_interactive", "交互"))
                            if (entry.allKeyFrame) SmallMetaBadge(tr("dyn_wp_badge_all_kf", "全关键帧"))
                            if (entry.supportFullScreenAod) SmallMetaBadge(tr("dyn_wp_badge_aod", "全屏 AOD"))
                            if (entry.cmfCode.isNotBlank()) SmallMetaBadge("CMF ${entry.cmfCode}")
                        }
                    }
                }

                if (hasColors) AppSheetListCard {
                    OverlayDropdownPreference(
                        title = tr("dyn_wp_tendies_preview", "预览颜色"),
                        items = colors.map { it.displayTitle() },
                        selectedIndex = colors.indexOfFirst { it.id == entry.id },
                        showValueOnEnd = true,
                        enabled = !busy,
                        onSelectedIndexChange = { inspectedEntry = colors[it] },
                    )
                    val title = tr("dyn_wp_tendies_colors", "锁屏搭配中的颜色")
                    MochiSheetPageLink(title, !busy, anchor = { open, enabled ->
                        InterfaceArrowPreference(
                            title = title,
                            summary = tr("dyn_wp_tendies_count", "已选 %1\$d / %2\$d 种颜色")
                                .format(colors.count { it.id !in settings.disabledEntryIds }, colors.size),
                            enabled = enabled, onClick = open,
                        )
                    }) {
                        Text(tr("dyn_wp_tendies_hint", "可多选。取消勾选只会隐藏对应的锁屏搭配，不会删除壁纸或更改当前锁屏。"),
                            style = MiuixTheme.textStyles.footnote1, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                        AppSheetListCard {
                            colors.forEach { color ->
                                val checked = color.id !in settings.disabledEntryIds
                                val cover by produceState<Bitmap?>(null, color.id) {
                                    value = withContext(Dispatchers.IO) { library.decodeThumbnail(color, 160) }
                                }
                                MochiSheetListRow(
                                    title = color.displayTitle(), checked = checked,
                                    leading = {
                                        cover?.let { Image(it.asImageBitmap(), null,
                                            Modifier.size(40.dp).clip(RoundedCornerShape(10.dp)), contentScale = ContentScale.Crop) }
                                    },
                                    onClick = {
                                        store.update(service) { s ->
                                            if (checked) s.copy(disabledEntryIds = s.disabledEntryIds + color.id)
                                            else s.copy(disabledEntryIds = s.disabledEntryIds - color.id,
                                                disabledPackIds = s.disabledPackIds - color.packId)
                                        }
                                        settings = store.settings
                                        changed()
                                    },
                                )
                            }
                        }
                    }
                }
                if (entry.isInteractive) key(entry.id) { InteractiveWallpaperPreview(entry) }

                // Custom group switcher ONLY for user-imported wallpapers (built-in 18PM excluded)
                if (!hasColors && !entry.isBuiltIn && customGroups.size > 1) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            tr("dyn_wp_move_group_label", "所属自定义分组（点击切换）"),
                            style = MiuixTheme.textStyles.footnote1,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                        AppMochiTheme {
                            MochiChipGroup(
                                modifier = Modifier.fillMaxWidth().selectableGroup(),
                                contentPadding = PaddingValues(0.dp),
                                bleed = 0.dp,
                            ) {
                                customGroups.forEach { targetGroup ->
                                    key(targetGroup.id) {
                                        MochiChip(
                                            label = targetGroup.displayTitle(),
                                            selected = entry.packId == targetGroup.id,
                                            onClick = {
                                                if (entry.packId == targetGroup.id || busy) return@MochiChip
                                                runTask(tr("操作失败", "操作失败")) {
                                                    val moved = withContext(Dispatchers.IO) {
                                                        val res = library.moveEntryToCustomGroup(entry, targetGroup.id)
                                                        store.update(service) { s ->
                                                            val wasDisabled = entry.id in s.disabledEntryIds
                                                            val cleaned = s.disabledEntryIds - entry.id
                                                            s.copy(disabledEntryIds = if (wasDisabled) cleaned + res.id else cleaned)
                                                        }
                                                        if (store.settings.enabled) {
                                                            library.syncToSandbox(store, service, force = false)
                                                        }
                                                        res
                                                    }
                                                    settings = store.settings
                                                    packs = withContext(Dispatchers.IO) { library.listPacks() }
                                                    inspectedEntry = moved
                                                    changed()
                                                    Toast.makeText(
                                                        context,
                                                        tr("dyn_wp_moved_to_group", "已移动到「%s」并自动同步")
                                                            .format(targetGroup.displayTitle()),
                                                        Toast.LENGTH_SHORT,
                                                    ).show()
                                                }
                                            },
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                AppSheetListCard {
                    if (!hasColors) MochiSheetListRow(
                        title = if (entry.isInteractive) {
                            if (entryImportOn) tr("dyn_wp_interactive_enabled", "在锁屏搭配中显示（已开启）")
                            else tr("dyn_wp_interactive_disabled", "在锁屏搭配中显示（已关闭）")
                        } else if (entryImportOn) {
                            tr("dyn_wp_item_import_on", "导入到系统主题壁纸：已开启")
                        } else {
                            tr("dyn_wp_item_import_off", "导入到系统主题壁纸：已关闭")
                        },
                        chevron = false,
                        enabled = !busy,
                        onClick = {
                            store.update(service) { s ->
                                if (entryImportOn) {
                                    s.copy(disabledEntryIds = s.disabledEntryIds + entry.id)
                                } else {
                                    s.copy(
                                        disabledPackIds = if (!packImportOn) s.disabledPackIds - entry.packId else s.disabledPackIds,
                                        disabledEntryIds = s.disabledEntryIds - entry.id,
                                    )
                                }
                            }
                            settings = store.settings
                            changed()
                            autoSyncNow(force = false)
                        },
                    )
                    if (pack != null) {
                        MochiSheetListRow(
                            title = tr("dyn_wp_export_pack", "导出当前分组为壁纸包 (.zip)"),
                            chevron = true,
                            enabled = !busy,
                            onClick = {
                                exportingPack = pack
                                exportLauncher.launch("${pack.id}.zip")
                            },
                        )
                    }
                    if (!entry.isBuiltIn && !entry.isInteractive) {
                        MochiSheetListRow(
                            title = if (entry.allKeyFrame) {
                                tr("dyn_wp_unmark_all_kf", "取消全关键帧标记")
                            } else {
                                tr("dyn_wp_mark_all_kf", "标记为全关键帧视频")
                            },
                            chevron = false,
                            enabled = !busy,
                            onClick = {
                                runTask(tr("操作失败", "操作失败")) {
                                    withContext(Dispatchers.IO) {
                                        library.toggleEntryAllKeyFrame(entry, !entry.allKeyFrame)
                                        if (store.settings.enabled) library.syncToSandbox(store, service, force = false)
                                    }
                                    settings = store.settings
                                    packs = withContext(Dispatchers.IO) { library.listPacks() }
                                    inspectedEntry = library.findEntry(entry.id)
                                }
                            },
                        )
                    }
                    if (!entry.isBuiltIn) {
                        MochiSheetListRow(
                            title = tr("lockscreen_clock_font_rename", "重命名"),
                            chevron = true,
                            enabled = !busy,
                            onClick = {
                                renameText = entry.defaultTitle
                                renamingEntry = entry
                            },
                        )
                        MochiSheetListRow(
                            title = tr("删除", "删除"),
                            destructive = true,
                            enabled = !busy,
                            onClick = { deletingEntry = entry },
                        )
                    }
                }
            }
        }
    }

    // Create Custom Group Sheet ("+ 新建" Tab)
    if (showCreateGroupSheet) {
        AppMochiSheet(
            show = true,
            onDismissRequest = { if (!busy) showCreateGroupSheet = false },
            dismissEnabled = !busy,
            initiallyExpanded = true,
        ) {
            AppMochiSheetHeader(
                title = tr("dyn_wp_create_group_title", "新建自定义分组"),
                onClose = { if (!busy) showCreateGroupSheet = false },
                onConfirm = {
                    val trimmed = createGroupName.trim()
                    if (trimmed.isEmpty()) return@AppMochiSheetHeader
                    runTask(tr("dyn_wp_create_group_failed", "创建分组失败")) {
                        val created = withContext(Dispatchers.IO) {
                            val group = library.createCustomGroup(
                                title = trimmed,
                                supportFullScreenAod = createGroupAodEnabled,
                            )
                            store.update(service) { s ->
                                val next = if (createGroupSyncEnabled) s.disabledPackIds - group.id else s.disabledPackIds + group.id
                                s.copy(disabledPackIds = next)
                            }
                            group
                        }
                        settings = store.settings
                        packs = withContext(Dispatchers.IO) { library.listPacks() }
                        selectedFilter = created.id
                        showCreateGroupSheet = false
                        changed()
                        Toast.makeText(
                            context,
                            tr("dyn_wp_create_group_ok", "已创建分组「%s」").format(created.displayTitle()),
                            Toast.LENGTH_SHORT,
                        ).show()
                    }
                },
                closeEnabled = !busy,
                confirmEnabled = createGroupName.isNotBlank() && !busy,
                confirmLabel = tr("dyn_wp_create_confirm", "创建"),
            )
            AppMochiSheetContent(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Text(
                    tr(
                        "dyn_wp_create_group_hint",
                        "新建的自定义分组会以相同名称同步到系统“主题壁纸”应用中（内置 Xiaomi 18 Pro Max 壁纸不参与自定义分组）。",
                    ),
                    style = MiuixTheme.textStyles.body2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
                MochiFormField(
                    value = createGroupName,
                    onValueChange = { createGroupName = it.take(48) },
                    label = tr("dyn_wp_group_label", "分组名称"),
                    singleLine = true,
                    enabled = !busy,
                )
                AppSheetListCard {
                    MochiSheetListRow(
                        title = if (createGroupSyncEnabled) {
                            tr("dyn_wp_group_sync_on", "同步到系统主题壁纸：开启")
                        } else {
                            tr("dyn_wp_group_sync_off", "同步到系统主题壁纸：关闭")
                        },
                        chevron = false,
                        enabled = !busy,
                        onClick = { createGroupSyncEnabled = !createGroupSyncEnabled },
                    )
                    MochiSheetListRow(
                        title = if (createGroupAodEnabled) {
                            tr("dyn_wp_group_aod_on", "全屏息屏显示过渡：开启")
                        } else {
                            tr("dyn_wp_group_aod_off", "全屏息屏显示过渡：关闭")
                        },
                        chevron = false,
                        enabled = !busy,
                        onClick = { createGroupAodEnabled = !createGroupAodEnabled },
                    )
                }
            }
        }
    }

    // Manage Custom Group Sheet (from Group Settings card or Long-Press on MochiChip)
    managingGroup?.let { group ->
        val groupSyncOn = settings.isPackImportEnabled(group.id)
        AppActionSheet(
            show = renamingGroup == null && deletingGroup == null,
            title = group.displayTitle(),
            summary = tr("dyn_wp_group_item_count", "共 %d 款动态壁纸").format(group.entries.size),
            onDismissRequest = { if (!busy) managingGroup = null },
            dismissEnabled = !busy,
            showCloseButton = true,
            initiallyExpanded = true,
        ) {
            AppSheetListCard {
                MochiSheetListRow(
                    title = if (groupSyncOn) {
                        tr("dyn_wp_group_sync_on", "同步到系统主题壁纸：开启")
                    } else {
                        tr("dyn_wp_group_sync_off", "同步到系统主题壁纸：关闭")
                    },
                    chevron = false,
                    enabled = !busy,
                    onClick = {
                        store.update(service) { s ->
                            val next = if (groupSyncOn) s.disabledPackIds + group.id else s.disabledPackIds - group.id
                            s.copy(disabledPackIds = next)
                        }
                        settings = store.settings
                        changed()
                        autoSyncNow(force = false)
                    },
                )
                MochiSheetListRow(
                    title = if (group.supportFullScreenAod) {
                        tr("dyn_wp_group_aod_on", "全屏息屏显示过渡：开启")
                    } else {
                        tr("dyn_wp_group_aod_off", "全屏息屏显示过渡：关闭")
                    },
                    chevron = false,
                    enabled = !busy,
                    onClick = {
                        runTask(tr("操作失败", "操作失败")) {
                            val updated = withContext(Dispatchers.IO) {
                                val u = library.updateCustomGroupAodSupport(group.id, !group.supportFullScreenAod)
                                if (store.settings.enabled) library.syncToSandbox(store, service, force = false)
                                u
                            }
                            settings = store.settings
                            packs = withContext(Dispatchers.IO) { library.listPacks() }
                            managingGroup = updated
                            changed()
                        }
                    },
                )
                MochiSheetListRow(
                    title = tr("dyn_wp_import_into_group", "导入视频到此分组"),
                    chevron = true,
                    enabled = !busy,
                    onClick = {
                        managingGroup = null
                        openImportForGroup(group.id)
                    },
                )
                MochiSheetListRow(
                    title = tr("dyn_wp_group_rename", "重命名分组"),
                    chevron = true,
                    enabled = !busy,
                    onClick = {
                        renameGroupText = group.defaultTitle
                        renamingGroup = group
                    },
                )
                if (group.entries.isNotEmpty()) {
                    MochiSheetListRow(
                        title = tr("dyn_wp_export_pack", "导出当前分组为壁纸包 (.zip)"),
                        chevron = true,
                        enabled = !busy,
                        onClick = {
                            managingGroup = null
                            exportingPack = group
                            exportLauncher.launch("${group.id}.zip")
                        },
                    )
                }
                MochiSheetListRow(
                    title = tr("dyn_wp_group_delete", "删除分组"),
                    destructive = true,
                    enabled = !busy,
                    onClick = { deletingGroup = group },
                )
            }
        }
    }

    // Rename Custom Group Sheet
    renamingGroup?.let { group ->
        AppInputSheet(
            show = true,
            title = tr("dyn_wp_group_rename", "重命名分组"),
            onDismissRequest = { if (!busy) renamingGroup = null },
            dismissEnabled = !busy,
            onConfirm = {
                val trimmed = renameGroupText.trim()
                if (trimmed.isEmpty()) return@AppInputSheet
                runTask(tr("操作失败", "操作失败")) {
                    val updated = withContext(Dispatchers.IO) {
                        val u = library.renameCustomGroup(group.id, trimmed)
                        if (store.settings.enabled) library.syncToSandbox(store, service, force = false)
                        u
                    }
                    settings = store.settings
                    packs = withContext(Dispatchers.IO) { library.listPacks() }
                    managingGroup = updated
                    renamingGroup = null
                    changed()
                }
            },
            confirmEnabled = renameGroupText.isNotBlank() && !busy,
            confirmLabel = tr("保存", "保存"),
        ) {
            MochiFormField(
                value = renameGroupText,
                onValueChange = { renameGroupText = it.take(48) },
                label = tr("dyn_wp_group_label", "分组名称"),
                singleLine = true,
                enabled = !busy,
            )
        }
    }

    // Delete Custom Group Confirmation
    deletingGroup?.let { group ->
        WindowDialog(
            show = true,
            title = tr("dyn_wp_group_delete_confirm", "确定删除这个分组吗？"),
            summary = tr("dyn_wp_group_delete_summary", "分组「%s」内的 %d 款导入壁纸将一并移除并同步更新系统壁纸库。")
                .format(group.displayTitle(), group.entries.size),
            onDismissRequest = { if (!busy) deletingGroup = null },
        ) {
            Column(Modifier.fillMaxWidth().padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                GlassDialogButton(
                    onClick = {
                        runTask(tr("操作失败", "操作失败")) {
                            withContext(Dispatchers.IO) {
                                library.deleteCustomGroup(group.id)
                                store.update(service) { s ->
                                    s.copy(
                                        disabledPackIds = s.disabledPackIds - group.id,
                                        disabledEntryIds = s.disabledEntryIds.filterNot { it.startsWith("${group.id}:") }.toSet(),
                                    )
                                }
                                if (store.settings.enabled) library.syncToSandbox(store, service, force = false)
                                else service?.let { InteractiveWallpaperRemote.publish(context, it) }
                            }
                            settings = store.settings
                            packs = withContext(Dispatchers.IO) { library.listPacks() }
                            if (selectedFilter == group.id) selectedFilter = FILTER_ALL
                            deletingGroup = null
                            managingGroup = null
                            changed()
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !busy,
                ) { Text(tr("删除", "删除"), color = Color(0xFFD32F2F)) }
                GlassDialogButton(
                    onClick = { deletingGroup = null },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !busy,
                ) { Text(tr("取消", "取消")) }
            }
        }
    }

    // Import Sheet (Unified Interface: Local Video + Wallpaper Pack ZIP; auto-syncs immediately)
    if (showImportSheet) {
        val pv = pendingVideo
        AppMochiSheet(
            show = true,
            onDismissRequest = { if (!busy) showImportSheet = false },
            dismissEnabled = !busy,
            initiallyExpanded = pv != null,
        ) {
            AppMochiSheetHeader(
                title = tr("dyn_wp_import_title", "导入动态壁纸"),
                onClose = { if (!busy) showImportSheet = false },
                onConfirm = {
                    val chosen = pv ?: return@AppMochiSheetHeader
                    runTask(tr("dyn_wp_video_import_failed", "视频导入失败")) {
                        val (added, stage) = withContext(Dispatchers.IO) {
                            val entry = library.importVideoFile(
                                videoUri = chosen.uri,
                                title = importTitle,
                                targetPackId = importTargetGroupId,
                                fallbackGroupTitle = importNewGroupName,
                                customCoverUri = importCoverUri,
                                allKeyFrame = importAllKeyFrame,
                                supportFullScreenAod = true,
                            )
                            val s = if (store.settings.enabled) {
                                library.syncToSandbox(store, service, force = false)
                            } else null
                            entry to s
                        }
                        settings = store.settings
                        packs = withContext(Dispatchers.IO) { library.listPacks() }
                        pendingVideo = null
                        showImportSheet = false
                        selectedFilter = added.packId
                        statusMessage = stage?.let {
                            tr("dyn_wp_auto_synced", "已自动同步 %d 个分组 · %d 款壁纸到系统沙盒")
                                .format(it.stagedGroupCount, it.stagedCount)
                        }
                        changed()
                        Toast.makeText(
                            context,
                            tr("dyn_wp_video_import_ok", "已导入「%s」并自动同步").format(added.displayTitle()),
                            Toast.LENGTH_SHORT,
                        ).show()
                    }
                },
                closeEnabled = !busy,
                confirmEnabled = pv != null && importTitle.isNotBlank() &&
                    (importTargetGroupId != null || importNewGroupName.isNotBlank()) && !busy,
                confirmLabel = tr("保存", "保存"),
            )
            AppMochiSheetContent(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                if (pv == null) {
                    Text(
                        conversion ?: tr("dyn_wp_tendies_info", "支持 MP4、MOV、MKV、ZIP 和 .tendies。交互壁纸在本机转换，首次处理 HEIC、HEIF 或 AVIF 图层时需联网下载约 5.3 MB 解码库。"),
                        style = MiuixTheme.textStyles.body2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier = Modifier
                                .width(72.dp)
                                .aspectRatio(9f / 19.5f)
                                .clip(RoundedCornerShape(14.dp))
                                .background(MiuixTheme.colorScheme.surfaceVariant),
                            contentAlignment = Alignment.Center,
                        ) {
                            pv.probe.previewBitmap?.let { bmp ->
                                Image(
                                    bitmap = bmp.asImageBitmap(),
                                    contentDescription = pv.fileName,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize(),
                                )
                            }
                        }
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                pv.fileName,
                                style = MiuixTheme.textStyles.body2,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                buildString {
                                    if (pv.probe.width > 0 && pv.probe.height > 0) {
                                        append("${pv.probe.width}×${pv.probe.height} · ")
                                    }
                                    append("${pv.probe.fps}fps")
                                    if (pv.probe.durationMs > 0) {
                                        append(String.format(Locale.US, " · %.1fs", pv.probe.durationMs / 1000f))
                                    }
                                    if (pv.probe.sizeBytes > 0) {
                                        append(String.format(Locale.US, " · %.1f MB", pv.probe.sizeBytes / 1048576f))
                                    }
                                },
                                style = MiuixTheme.textStyles.footnote1,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            )
                        }
                    }
                    MochiFormField(
                        value = importTitle,
                        onValueChange = { importTitle = it.take(64) },
                        label = tr("dyn_wp_name_label", "壁纸名称"),
                        singleLine = true,
                        enabled = !busy,
                    )
                    if (customGroups.isNotEmpty()) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                tr("dyn_wp_choose_custom_group", "选择所属自定义分组"),
                                style = MiuixTheme.textStyles.footnote1,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            )
                            AppMochiTheme {
                                MochiChipGroup(
                                    modifier = Modifier.fillMaxWidth().selectableGroup(),
                                    contentPadding = PaddingValues(0.dp),
                                    bleed = 0.dp,
                                ) {
                                    customGroups.forEach { group ->
                                        key(group.id) {
                                            MochiChip(
                                                label = group.displayTitle(),
                                                selected = importTargetGroupId == group.id,
                                                onClick = { importTargetGroupId = group.id },
                                            )
                                        }
                                    }
                                    MochiChip(
                                        label = tr("dyn_wp_new_group_inline", "+ 新建分组"),
                                        selected = importTargetGroupId == null,
                                        onClick = { importTargetGroupId = null },
                                    )
                                }
                            }
                        }
                    }
                    if (importTargetGroupId == null) {
                        MochiFormField(
                            value = importNewGroupName,
                            onValueChange = { importNewGroupName = it.take(48) },
                            label = tr("dyn_wp_group_label", "新分组名称"),
                            singleLine = true,
                            enabled = !busy,
                        )
                    }
                    AppSheetListCard {
                        MochiSheetListRow(
                            title = if (importAllKeyFrame) {
                                tr("dyn_wp_all_kf_on", "全关键帧过渡：已开启")
                            } else {
                                tr("dyn_wp_all_kf_off", "全关键帧过渡：关闭（普通视频）")
                            },
                            chevron = false,
                            enabled = !busy,
                            onClick = { importAllKeyFrame = !importAllKeyFrame },
                        )
                        MochiSheetListRow(
                            title = if (importCoverUri != null) {
                                tr("dyn_wp_cover_picked", "自定义封面图（已选择）")
                            } else {
                                tr("dyn_wp_pick_cover", "可选：自定义静态封面图")
                            },
                            chevron = true,
                            enabled = !busy,
                            onClick = { coverPicker.launch(arrayOf("image/*")) },
                        )
                    }
                }
                AppSheetListCard {
                    MochiSheetListRow(
                        title = tr("dyn_wp_pick_video", "选择本地视频 (.mp4 / .mov / .mkv)"),
                        chevron = true,
                        enabled = !busy,
                        onClick = { videoPicker.launch(arrayOf("video/mp4", "video/*", "*/*")) },
                    )
                    MochiSheetListRow(
                        title = tr("dyn_wp_tendies_pick", "导入交互壁纸 (.tendies)"),
                        chevron = true,
                        enabled = !busy,
                        onClick = { tendiesPicker.launch(arrayOf("*/*")) },
                    )
                    MochiSheetListRow(
                        title = tr("dyn_wp_pick_zip", "导入壁纸包压缩档 (.zip)"),
                        chevron = true,
                        enabled = !busy,
                        onClick = { zipPicker.launch(arrayOf("application/zip", "application/octet-stream", "*/*")) },
                    )
                }
            }
        }
    }

    // Rename Entry Sheet
    renamingEntry?.let { entry ->
        AppInputSheet(
            show = true,
            title = tr("lockscreen_clock_font_rename", "重命名"),
            onDismissRequest = { if (!busy) renamingEntry = null },
            dismissEnabled = !busy,
            onConfirm = {
                val trimmed = renameText.trim()
                if (trimmed.isEmpty()) return@AppInputSheet
                runTask(tr("操作失败", "操作失败")) {
                    withContext(Dispatchers.IO) { library.renameEntry(entry, trimmed) }
                    packs = withContext(Dispatchers.IO) { library.listPacks() }
                    inspectedEntry = library.findEntry(entry.id)
                    renamingEntry = null
                }
            },
            confirmEnabled = renameText.isNotBlank() && !busy,
            confirmLabel = tr("保存", "保存"),
        ) {
            MochiFormField(
                value = renameText,
                onValueChange = { renameText = it.take(64) },
                label = tr("dyn_wp_name_label", "壁纸名称"),
                singleLine = true,
                enabled = !busy,
            )
        }
    }

    // Delete Entry Confirmation
    deletingEntry?.let { entry ->
        WindowDialog(
            show = true,
            title = tr("dyn_wp_delete_confirm", "确定删除这款动态壁纸吗？"),
            summary = entry.displayTitle(),
            onDismissRequest = { if (!busy) deletingEntry = null },
        ) {
            Column(Modifier.fillMaxWidth().padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                GlassDialogButton(
                    onClick = {
                        runTask(tr("操作失败", "操作失败")) {
                            withContext(Dispatchers.IO) {
                                library.deleteEntry(entry)
                                store.update(service) { s -> s.copy(disabledEntryIds = s.disabledEntryIds - entry.id) }
                                if (store.settings.enabled) library.syncToSandbox(store, service, force = false)
                                else service?.let { InteractiveWallpaperRemote.publish(context, it) }
                            }
                            settings = store.settings
                            packs = withContext(Dispatchers.IO) { library.listPacks() }
                            deletingEntry = null
                            inspectedEntry = null
                            changed()
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !busy,
                ) { Text(tr("删除", "删除"), color = Color(0xFFD32F2F)) }
                GlassDialogButton(
                    onClick = { deletingEntry = null },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !busy,
                ) { Text(tr("取消", "取消")) }
            }
        }
    }
}

@Composable
private fun CustomGroupChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    onManage: () -> Unit,
) {
    val manageLabel = tr("dyn_wp_group_manage_action", "分组设置与管理")
    val manage by rememberUpdatedState(onManage)
    var longPressed by remember { mutableStateOf(false) }
    MochiChip(
        label = label,
        selected = selected,
        onClick = { if (!longPressed) onClick() },
        modifier = Modifier
            .semantics {
                onLongClick(label = manageLabel) {
                    manage()
                    true
                }
            }
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(pass = PointerEventPass.Initial)
                    awaitPointerEvent(PointerEventPass.Final)
                    awaitLongPressOrCancellation(down.id) ?: return@awaitEachGesture
                    longPressed = true
                    try {
                        manage()
                        while (awaitPointerEvent(PointerEventPass.Final).changes.any { it.pressed }) {
                            // Wait for pointers to lift before clearing.
                        }
                    } finally {
                        longPressed = false
                    }
                }
            },
    )
}

@Composable
private fun CreateGroupPill(
    label: String,
    onClick: () -> Unit,
) {
    val primary = MiuixTheme.colorScheme.primary
    Row(
        modifier = Modifier
            .clip(CircleShape)
            .background(primary.copy(alpha = .12f))
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Image(
            imageVector = MiuixIcons.Symbol.Add.toImageVector(),
            contentDescription = label,
            modifier = Modifier.size(13.dp),
            colorFilter = ColorFilter.tint(primary),
        )
        Text(
            text = label,
            color = primary,
            fontSize = 12.5.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
        )
    }
}

@Composable
private fun SmallMetaBadge(text: String) {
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

@Composable
private fun DynamicWallpaperGridTile(
    entry: DynamicWallpaperEntry,
    packTitle: String,
    sourceDevice: String,
    importEnabled: Boolean,
    library: DynamicWallpaperLibrary,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val thumb by produceState<Bitmap?>(null, entry.id) {
        value = withContext(Dispatchers.IO) { library.decodeThumbnail(entry, maxSide = 480) }
    }
    val accent = remember(entry.accentHex) { parseAccentColor(entry.accentHex) }
    val shape = RoundedCornerShape(22.dp)
    Box(
        modifier = modifier
            .aspectRatio(9f / 16f)
            .clip(shape)
            .alpha(if (importEnabled) 1f else 0.55f)
            .background(accent.copy(alpha = 0.24f))
            .border(0.8.dp, MiuixTheme.colorScheme.dividerLine.copy(alpha = 0.35f), shape)
            .clickable(onClick = onClick),
    ) {
        if (thumb != null) {
            Image(
                bitmap = thumb!!.asImageBitmap(),
                contentDescription = entry.displayTitle(),
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.42f)
                .align(Alignment.BottomCenter)
                .background(
                    Brush.verticalGradient(
                        listOf(Color.Transparent, Color.Black.copy(alpha = 0.72f)),
                    ),
                ),
        )
        Box(
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(10.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(Color.Black.copy(alpha = 0.42f))
                .padding(horizontal = 7.dp, vertical = 3.dp),
        ) {
            Text(
                text = when {
                    entry.isInteractive -> tr("dyn_wp_badge_interactive", "交互")
                    entry.isBuiltIn || sourceDevice.contains("18 Pro Max", ignoreCase = true) -> "18PM"
                    entry.packId.startsWith("cloud_") -> tr("dyn_wp_tag_cloud", "云端")
                    else -> tr("dyn_wp_tag_custom", "导入")
                },
                fontSize = 10.sp,
                fontWeight = FontWeight.SemiBold,
                color = Color.White,
            )
        }
        Box(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(10.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(
                    if (importEnabled) MiuixTheme.colorScheme.primary.copy(alpha = 0.88f)
                    else Color.Black.copy(alpha = 0.52f),
                )
                .padding(horizontal = 7.dp, vertical = 3.dp),
        ) {
            Text(
                text = if (importEnabled) tr("dyn_wp_tag_synced", "已导入") else tr("dyn_wp_tag_paused", "未导入"),
                fontSize = 10.sp,
                fontWeight = FontWeight.SemiBold,
                color = if (importEnabled) MiuixTheme.colorScheme.onPrimary else Color.White.copy(alpha = 0.82f),
            )
        }
        Column(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 11.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Box(
                    Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(accent),
                )
                Text(
                    text = if (entry.colorFamily != null) packTitle else entry.displayTitle(),
                    style = MiuixTheme.textStyles.body2,
                    fontWeight = FontWeight.SemiBold,
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                text = buildString {
                    if (entry.colorFamily != null) append(entry.displayTitle()).append(" · ")
                    else if (packTitle.isNotBlank()) append(packTitle).append(" · ")
                    if (entry.fps > 0) append("${entry.fps}fps")
                    if (entry.allKeyFrame) append(" · ").append(tr("dyn_wp_badge_all_kf", "全关键帧"))
                },
                fontSize = 11.sp,
                color = Color.White.copy(alpha = 0.78f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

private fun parseAccentColor(hex: String): Color = runCatching {
    Color(android.graphics.Color.parseColor(hex))
}.getOrDefault(Color(0xFF5C63E5))

private fun formatWallpaperSpecs(entry: DynamicWallpaperEntry): String = buildString {
    if (entry.width > 0 && entry.height > 0) append("${entry.width}×${entry.height}")
    if (entry.fps > 0) {
        if (isNotEmpty()) append(" · ")
        append("${entry.fps} FPS")
    }
    if (entry.durationMs > 0) {
        if (isNotEmpty()) append(" · ")
        append(String.format(Locale.US, "%.1fs", entry.durationMs / 1000f))
    }
    if (entry.sizeBytes > 0) {
        if (isNotEmpty()) append(" · ")
        append(String.format(Locale.US, "%.1f MB", entry.sizeBytes / 1048576f))
    }
}
