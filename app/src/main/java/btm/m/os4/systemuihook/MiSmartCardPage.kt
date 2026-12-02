// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.os4.systemuihook

import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.*
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.More
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.io.File
import kotlin.math.roundToInt

@Composable
internal fun MiSmartCardPage(
    openDisplaySettings: () -> Unit,
    back: () -> Unit,
) {
    val context = LocalContext.current
    val store = remember(context) { MiSmartCardSettings(context) }
    val service by HookApplication.service.collectAsStateWithLifecycle()
    val coroutine = rememberCoroutineScope()
    var library by remember(store) { mutableStateOf(store.library()) }
    var displayConfig by remember(store) { mutableStateOf(store.displayConfig()) }
    var deviceCards by remember(store) { mutableStateOf(store.cachedDeviceCards()) }
    var grid by remember(store) { mutableStateOf(store.grid) }
    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    var selectedTransitKey by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedDoorKey by rememberSaveable { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var refreshingCards by remember { mutableStateOf(false) }
    var showImportDialog by rememberSaveable { mutableStateOf(false) }
    var showExportDialog by rememberSaveable { mutableStateOf(false) }
    var selectedId by rememberSaveable { mutableStateOf<String?>(null) }
    var exportId by rememberSaveable { mutableStateOf<String?>(null) }
    var renaming by rememberSaveable { mutableStateOf(false) }
    var deleting by rememberSaveable { mutableStateOf(false) }
    var name by rememberSaveable { mutableStateOf("") }

    val slots = MiSmartCardSlot.entries
    val currentSlot = slots[selectedTab.coerceIn(0, slots.lastIndex)]
    val slotCards = remember(deviceCards, currentSlot) { deviceCards.filter { it.slot == currentSlot } }
    val currentCardKey = when (currentSlot) {
        MiSmartCardSlot.TRANSIT -> selectedTransitKey?.takeIf { key -> slotCards.any { it.key == key } }
        MiSmartCardSlot.DOOR -> selectedDoorKey?.takeIf { key -> slotCards.any { it.key == key } }
    }
    val currentDeviceCard = remember(slotCards, currentCardKey) {
        slotCards.firstOrNull { it.key == currentCardKey }
    }
    val currentTargetLabel = currentDeviceCard?.name ?: currentSlot.allLabel()
    val effectivePresetId = library.presetIdFor(currentSlot, currentCardKey)
    val directPresetId = library.directPresetIdFor(currentSlot, currentCardKey)
    val effectivePreset = library.presets.firstOrNull { it.id == effectivePresetId }
    val isInheritedFromSlot = currentCardKey != null && directPresetId == null && effectivePresetId != null

    fun setSelectedCardKey(key: String?) {
        when (currentSlot) {
            MiSmartCardSlot.TRANSIT -> selectedTransitKey = key
            MiSmartCardSlot.DOOR -> selectedDoorKey = key
        }
    }

    fun refreshCards(showToast: Boolean) {
        if (refreshingCards) return
        refreshingCards = true
        coroutine.launch {
            try {
                val (cards, ok) = withContext(Dispatchers.IO) { store.refreshDeviceCards() }
                deviceCards = cards
                if (showToast) {
                    val msg = if (ok) {
                        tr("smartCardReadSuccess", "已读取 %1\$d 张卡片").format(cards.size)
                    } else {
                        tr("smartCardReadFailed", "未能读取卡片，请确认已授予 Root 权限")
                    }
                    Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                }
            } finally {
                refreshingCards = false
            }
        }
    }

    LaunchedEffect(Unit) {
        displayConfig = store.displayConfig()
        refreshCards(showToast = false)
    }

    fun perform(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        coroutine.launch {
            try {
                block()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                ModuleLog.w("MiSmartCard", "Card face library operation failed", error)
                Toast.makeText(context, tr("smartCardError", "操作失败，请检查文件格式、空间或模块连接"), Toast.LENGTH_LONG).show()
            } finally {
                busy = false
            }
        }
    }

    fun updateLibrary(change: () -> MiSmartCardLibrary, after: () -> Unit = {}) = perform {
        library = withContext(Dispatchers.IO) { change() }
        after()
    }

    fun export(uri: Uri, id: String?, zip: Boolean) = perform {
        withContext(Dispatchers.IO) {
            requireNotNull(context.contentResolver.openOutputStream(uri)).use { store.writeExport(it, id, zip) }
        }
        Toast.makeText(context, tr("smartCardExported", "卡面已导出"), Toast.LENGTH_SHORT).show()
    }

    fun share(id: String?) = perform {
        val uri = withContext(Dispatchers.IO) {
            val folder = File(context.cacheDir, MI_SMART_CARD_SHARE_DIR).apply { mkdirs() }
            folder.listFiles()?.filter { it.lastModified() < System.currentTimeMillis() - 86_400_000L }?.forEach { it.delete() }
            val file = File.createTempFile("card-faces-", if (id == null) ".zip" else ".png", folder)
            try {
                file.outputStream().use { store.writeExport(it, id, zip = id == null) }
                FileProvider.getUriForFile(context, "${context.packageName}.devicepresets", file)
            } catch (error: Exception) {
                file.delete()
                throw error
            }
        }
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = if (id == null) "application/zip" else "image/png"
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newRawUri(null, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, tr("分享", "分享")))
    }

    val openImage = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) updateLibrary({ store.import(uri, tr("smartCardImported", "导入的卡面")) })
    }
    val openZip = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) updateLibrary({ store.import(uri, tr("smartCardImported", "导入的卡面")) })
    }
    val saveImage = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("image/png")) { uri ->
        val id = exportId
        exportId = null
        if (uri != null && id != null) export(uri, id, zip = false)
    }
    val saveZip = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri != null) export(uri, null, zip = true)
    }

    AppPage(
        title = tr("小米智能卡", "小米智能卡"),
        onBack = back,
        restartScopes = setOf(ScopeApplication.MI_SMART_CARD, ScopeApplication.XIAOMI_WALLET),
        restartDialogExtra = { dismiss ->
            GlassDialogButton(
                onClick = {
                    dismiss()
                    refreshCards(showToast = true)
                },
                modifier = Modifier.fillMaxWidth(),
                enabled = !refreshingCards,
            ) {
                Text(if (refreshingCards) tr("smartCardReadingCards", "读取中…") else tr("smartCardReadCards", "读取卡片"))
            }
        },
        actions = {
            GridListToolbarButton(grid) {
                grid = !grid
                store.grid = grid
            }
        },
        header = {
            SoftGlassHeaderTabs(
                tabs = slots.map { it.title() },
                selected = selectedTab,
                onSelected = { selectedTab = it },
            )
        },
    ) { padding, scroll ->
        LazyVerticalGrid(
            columns = if (grid) GridCells.Adaptive(148.dp) else GridCells.Fixed(1),
            modifier = Modifier.fillMaxSize().nestedScroll(scroll.nestedScrollConnection),
            contentPadding = PaddingValues(16.dp, padding.calculateTopPadding() + 4.dp, 16.dp, padding.calculateBottomPadding() + 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                MiSmartCardPreviewSection(
                    slot = currentSlot,
                    slotCards = slotCards,
                    selectedCardKey = currentCardKey,
                    targetLabel = currentTargetLabel,
                    effectivePreset = effectivePreset,
                    hasDirectOverride = directPresetId != null,
                    isInheritedFromSlot = isInheritedFromSlot,
                    displayConfig = displayConfig,
                    store = store,
                    offline = service == null,
                    busy = busy,
                    refreshingCards = refreshingCards,
                    onSelectCardKey = ::setSelectedCardKey,
                    onRefreshCards = { refreshCards(showToast = true) },
                    onPreviewClick = { if (!busy && effectivePreset != null) selectedId = effectivePreset.id },
                    onRestoreOriginal = { updateLibrary({ store.select(currentSlot, null, service, currentCardKey) }) },
                )
            }
            item(span = { GridItemSpan(maxLineSpan) }) {
                SeamlessCard(Modifier.fillMaxWidth(), cornerRadius = 22.5.dp) {
                    SharedViewArrowPreference(
                        title = tr("smartCardImport", "导入卡面"),
                        summary = tr("smartCardImportMergedHint", "导入单张图片或 ZIP 预设压缩包"),
                        onClick = { if (!busy) showImportDialog = true },
                    )
                    if (library.presets.isNotEmpty()) {
                        SharedViewArrowPreference(
                            title = tr("smartCardExportShare", "导出与分享"),
                            summary = tr("smartCardExportShareHint", "导出或分享全部已导入的卡面预设"),
                            onClick = { if (!busy) showExportDialog = true },
                        )
                    }
                    SharedViewArrowPreference(
                        title = tr("smartCardDisplaySettings", "卡面外观与显示"),
                        summary = tr("smartCardDisplaySettingsHint", "生效范围、元素显隐、圆角与色彩调节"),
                        onClick = openDisplaySettings,
                    )
                }
            }
            item(span = { GridItemSpan(maxLineSpan) }) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    SmallTitle(
                        tr("smartCardLibrary", "卡片预设库"),
                        insideMargin = PaddingValues(start = 12.dp, top = 4.dp, end = 12.dp, bottom = 0.dp),
                    )
                    if (busy || library.presets.isEmpty()) {
                        Text(
                            if (busy) tr("smartCardWorking", "正在处理卡面…") else tr("smartCardEmpty", "导入一张图片即可创建第一个卡面预设。"),
                            Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            style = MiuixTheme.textStyles.body2,
                        )
                    }
                }
            }
            items(library.presets, key = { it.id }) { preset ->
                val isCurrentTargetActive = directPresetId == preset.id
                val usageSummary = buildPresetUsageSummary(preset.id, library, deviceCards)
                val cardShape = RoundedCornerShape(18.dp)
                SeamlessCard(
                    modifier = Modifier
                        .fillMaxWidth()
                        .then(
                            if (isCurrentTargetActive) Modifier.border(1.5.dp, MiuixTheme.colorScheme.primary, cardShape)
                            else Modifier,
                        ),
                    cornerRadius = 18.dp,
                ) {
                    val onCardClick = {
                        if (isCurrentTargetActive) {
                            selectedId = preset.id
                        } else {
                            updateLibrary({ store.select(currentSlot, preset.id, service, currentCardKey) })
                        }
                    }
                    val cardModifier = Modifier
                        .fillMaxWidth()
                        .clickable(enabled = !busy, onClick = onCardClick)
                        .padding(10.dp)
                    if (grid) {
                        Column(cardModifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            MiSmartCardImage(store.image(preset), Modifier.fillMaxWidth(), cornerRadius = 12.dp)
                            Row(
                                Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                MiSmartCardLabel(preset.name, usageSummary, Modifier.weight(1f))
                                IconButton(
                                    onClick = { if (!busy) selectedId = preset.id },
                                    modifier = Modifier.size(32.dp),
                                ) {
                                    Icon(
                                        rememberSymbolPainter(MiuixIcons.Symbol.More),
                                        contentDescription = tr("smartCardManage", "管理卡面"),
                                        tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            }
                        }
                    } else {
                        Row(
                            cardModifier,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            MiSmartCardImage(store.image(preset), Modifier.width(116.dp), cornerRadius = 10.dp)
                            MiSmartCardLabel(preset.name, usageSummary, Modifier.weight(1f))
                            IconButton(
                                onClick = { if (!busy) selectedId = preset.id },
                                modifier = Modifier.size(36.dp),
                            ) {
                                Icon(
                                    rememberSymbolPainter(MiuixIcons.Symbol.More),
                                    contentDescription = tr("smartCardManage", "管理卡面"),
                                    tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    // Import mode picker dialog
    if (showImportDialog) {
        WindowDialog(show = true, insideMargin = DpSize(24.dp, 24.dp), onDismissRequest = { showImportDialog = false }) {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(tr("smartCardImport", "导入卡面"), fontWeight = FontWeight.Bold)
                Text(
                    tr("smartCardImportDialogHint", "选择导入单张图片，或批量导入包含图片的 ZIP 压缩包。图片将居中裁切为 100:63 卡面比例。"),
                    style = MiuixTheme.textStyles.body2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
                GlassDialogButton(
                    onClick = {
                        showImportDialog = false
                        openImage.launch(arrayOf("image/*"))
                    },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !busy,
                ) { Text(tr("smartCardImportImage", "导入图片")) }
                GlassDialogButton(
                    onClick = {
                        showImportDialog = false
                        openZip.launch(arrayOf("application/zip", "application/x-zip-compressed"))
                    },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !busy,
                ) { Text(tr("smartCardImportZip", "导入卡面压缩包（ZIP）")) }
                GlassDialogButton(
                    onClick = { showImportDialog = false },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(tr("取消", "取消")) }
            }
        }
    }

    // Export / Share mode picker dialog
    if (showExportDialog) {
        WindowDialog(show = true, insideMargin = DpSize(24.dp, 24.dp), onDismissRequest = { showExportDialog = false }) {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(tr("smartCardExportShare", "导出与分享"), fontWeight = FontWeight.Bold)
                GlassDialogButton(
                    onClick = {
                        showExportDialog = false
                        saveZip.launch("HyperChanger-card-faces.zip")
                    },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !busy,
                ) { Text(tr("smartCardExportAll", "导出全部卡面（ZIP）")) }
                GlassDialogButton(
                    onClick = {
                        showExportDialog = false
                        share(null)
                    },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !busy,
                ) { Text(tr("smartCardShareAll", "分享全部卡面（ZIP）")) }
                GlassDialogButton(
                    onClick = { showExportDialog = false },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(tr("取消", "取消")) }
            }
        }
    }

    val preset = library.presets.firstOrNull { it.id == selectedId } ?: return
    fun close() { selectedId = null; renaming = false; deleting = false }
    WindowDialog(show = true, insideMargin = DpSize(24.dp, 24.dp), onDismissRequest = { if (!busy) close() }) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(preset.name, fontWeight = FontWeight.Bold)
            MiSmartCardImage(store.image(preset), Modifier.fillMaxWidth(), large = true, cornerRadius = 16.dp)
            when {
                renaming -> {
                    TextField(value = name, onValueChange = { name = it.take(48) }, label = tr("smartCardName", "卡面名称"))
                    GlassDialogButton(
                        { updateLibrary({ store.rename(preset.id, name) }) { renaming = false } },
                        Modifier.fillMaxWidth(),
                        enabled = !busy && name.isNotBlank(),
                    ) { Text(tr("保存", "保存")) }
                }
                deleting -> {
                    Text(tr("smartCardDeleteConfirm", "删除此预设后，使用它的卡片将恢复原卡面。"))
                    GlassDialogButton(
                        { updateLibrary({ store.delete(preset.id, service) }, ::close) },
                        Modifier.fillMaxWidth(),
                        enabled = !busy,
                    ) { Text(tr("删除", "删除")) }
                }
                else -> {
                    val appliedToCurrent = directPresetId == preset.id
                    GlassDialogButton(
                        { updateLibrary({ store.select(currentSlot, if (appliedToCurrent) null else preset.id, service, currentCardKey) }) },
                        Modifier.fillMaxWidth(),
                        enabled = !busy,
                    ) {
                        Text(
                            if (appliedToCurrent) tr("smartCardRestoreSlot", "恢复%1\$s原卡面").format(currentTargetLabel)
                            else tr("smartCardApplySlot", "用于%1\$s").format(currentTargetLabel),
                        )
                    }
                    if (currentCardKey != null) {
                        val appliedToAllInSlot = library.active[currentSlot] == preset.id
                        GlassDialogButton(
                            { updateLibrary({ store.select(currentSlot, if (appliedToAllInSlot) null else preset.id, service, null) }) },
                            Modifier.fillMaxWidth(),
                            enabled = !busy,
                        ) {
                            Text(
                                if (appliedToAllInSlot) tr("smartCardRestoreSlot", "恢复%1\$s原卡面").format(currentSlot.allLabel())
                                else tr("smartCardApplySlot", "用于%1\$s").format(currentSlot.allLabel()),
                            )
                        }
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        GlassDialogButton(
                            { exportId = preset.id; saveImage.launch("HyperChanger-card-face.png") },
                            Modifier.weight(1f),
                            enabled = !busy,
                        ) { Text(tr("smartCardExportPng", "导出 PNG")) }
                        GlassDialogButton(
                            { share(preset.id) },
                            Modifier.weight(1f),
                            enabled = !busy,
                        ) { Text(tr("分享", "分享")) }
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        GlassDialogButton(
                            { name = preset.name; renaming = true },
                            Modifier.weight(1f),
                            enabled = !busy,
                        ) { Text(tr("smartCardRename", "重命名")) }
                        GlassDialogButton(
                            { deleting = true },
                            Modifier.weight(1f),
                            enabled = !busy,
                        ) { Text(tr("删除", "删除")) }
                    }
                }
            }
            GlassDialogButton(
                { if (renaming || deleting) { renaming = false; deleting = false } else close() },
                Modifier.fillMaxWidth(),
                enabled = !busy,
            ) { Text(tr("取消", "取消")) }
        }
    }
}

@Composable
private fun MiSmartCardPreviewSection(
    slot: MiSmartCardSlot,
    slotCards: List<MiSmartCardDeviceCard>,
    selectedCardKey: String?,
    targetLabel: String,
    effectivePreset: MiSmartCardPreset?,
    hasDirectOverride: Boolean,
    isInheritedFromSlot: Boolean,
    displayConfig: MiSmartCardDisplayConfig,
    store: MiSmartCardSettings,
    offline: Boolean,
    busy: Boolean,
    refreshingCards: Boolean,
    onSelectCardKey: (String?) -> Unit,
    onRefreshCards: () -> Unit,
    onPreviewClick: () -> Unit,
    onRestoreOriginal: () -> Unit,
) {
    val scheme = MiuixTheme.colorScheme
    val previewCornerRadius = if (displayConfig.customCornerRadius) displayConfig.cornerRadiusDp.dp else 20.dp
    val dropdownItems = remember(slot, slotCards) {
        listOf(slot.allLabel()) + slotCards.map { card ->
            if (card.subName.isNotEmpty()) "${card.name} (${card.subName})" else card.name
        }
    }
    val selectedIndex = remember(slotCards, selectedCardKey) {
        if (selectedCardKey == null) 0
        else (slotCards.indexOfFirst { it.key == selectedCardKey } + 1).coerceAtLeast(0)
    }

    SeamlessCard(Modifier.fillMaxWidth(), cornerRadius = 22.5.dp) {
        Column(Modifier.fillMaxWidth()) {
            OverlayDropdownPreference(
                title = tr("smartCardSelectCard", "当前卡片"),
                items = dropdownItems,
                selectedIndex = selectedIndex,
                showValueOnEnd = true,
                onSelectedIndexChange = { index ->
                    onSelectCardKey(if (index <= 0) null else slotCards.getOrNull(index - 1)?.key)
                },
            )
            Column(
                Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, top = 4.dp, bottom = 14.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                AnimatedContent(
                    targetState = Triple(slot, selectedCardKey, effectivePreset),
                    label = "smartCardPreview",
                ) { (targetSlot, _, targetPreset) ->
                    val cardShape = RoundedCornerShape(previewCornerRadius)
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(MI_SMART_CARD_ASPECT)
                            .clip(cardShape)
                            .then(
                                if (!displayConfig.hideCardHighlight) {
                                    Modifier.border(1.dp, Color.White.copy(alpha = 0.22f), cardShape)
                                } else {
                                    Modifier
                                },
                            )
                            .clickable(enabled = !busy && targetPreset != null, onClick = onPreviewClick),
                    ) {
                        if (targetPreset != null) {
                            MiSmartCardImage(
                                file = store.image(targetPreset),
                                modifier = Modifier.fillMaxSize(),
                                large = true,
                                cornerRadius = previewCornerRadius,
                                displayConfig = displayConfig,
                            )
                            if (!displayConfig.hideCardTitle) {
                                Text(
                                    text = targetLabel,
                                    style = MiuixTheme.textStyles.title4,
                                    fontWeight = FontWeight.SemiBold,
                                    color = Color.White,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier
                                        .align(Alignment.TopStart)
                                        .padding(horizontal = 18.dp, vertical = 16.dp),
                                )
                            }
                        } else {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .background(
                                        Brush.linearGradient(
                                            listOf(
                                                scheme.surfaceVariant,
                                                scheme.primary.copy(alpha = 0.10f),
                                            ),
                                        ),
                                    )
                                    .border(1.dp, scheme.outline.copy(alpha = 0.25f), cardShape)
                                    .padding(18.dp),
                            ) {
                                Column(
                                    Modifier.align(Alignment.BottomStart),
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Text(
                                        text = targetLabel,
                                        style = MiuixTheme.textStyles.title4,
                                        fontWeight = FontWeight.SemiBold,
                                        color = scheme.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = tr("smartCardOriginal", "原卡面"),
                                        style = MiuixTheme.textStyles.body2,
                                        color = scheme.onSurfaceVariantSummary,
                                    )
                                }
                            }
                        }
                    }
                }
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = targetLabel,
                            style = MiuixTheme.textStyles.footnote1,
                            color = scheme.onSurfaceVariantSummary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        val statusText = when {
                            effectivePreset == null -> tr("smartCardOriginal", "原卡面")
                            isInheritedFromSlot -> tr("smartCardInherited", "%1\$s（继承默认）").format(effectivePreset.name)
                            else -> effectivePreset.name
                        }
                        Text(
                            text = statusText,
                            style = MiuixTheme.textStyles.body1,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (slotCards.isEmpty()) {
                        Button(
                            onClick = onRefreshCards,
                            enabled = !refreshingCards,
                            cornerRadius = 999.dp,
                        ) {
                            Text(if (refreshingCards) tr("smartCardReadingCards", "读取中…") else tr("smartCardReadCards", "读取卡片"))
                        }
                    }
                    if (hasDirectOverride) {
                        Button(
                            onClick = onRestoreOriginal,
                            enabled = !busy,
                            cornerRadius = 999.dp,
                        ) {
                            Text(tr("smartCardRestoreOriginal", "恢复原卡面"))
                        }
                    }
                }
                if (offline) {
                    Text(
                        text = tr("smartCardOffline", "模块服务未连接。选用的卡面会在连接后同步。"),
                        style = MiuixTheme.textStyles.body2,
                        color = scheme.onSurfaceVariantSummary,
                    )
                }
            }
        }
    }
}

@Composable
internal fun MiSmartCardDisplayPage(back: () -> Unit) {
    val context = LocalContext.current
    val store = remember(context) { MiSmartCardSettings(context) }
    val service by HookApplication.service.collectAsStateWithLifecycle()
    val coroutine = rememberCoroutineScope()
    var config by remember(store) { mutableStateOf(store.displayConfig()) }
    val scaleModes = MiSmartCardScaleMode.entries
    val isDefault = config == MiSmartCardDisplayConfig()

    fun update(transform: (MiSmartCardDisplayConfig) -> MiSmartCardDisplayConfig) {
        val next = transform(config).normalized()
        config = next
        coroutine.launch(Dispatchers.IO) {
            store.saveDisplayConfig(next, service)
        }
    }

    AppPage(
        title = tr("smartCardDisplaySettings", "卡面外观与显示"),
        onBack = back,
        restartScopes = setOf(ScopeApplication.MI_SMART_CARD, ScopeApplication.XIAOMI_WALLET),
    ) { padding, scroll ->
        AppList(padding, scroll, 28) {
            item {
                SmallTitle(
                    tr("smartCardDisplayScope", "生效范围"),
                    insideMargin = PaddingValues(start = 12.dp, top = 4.dp, end = 12.dp, bottom = 4.dp),
                )
                SeamlessCard(Modifier.fillMaxWidth(), cornerRadius = 22.5.dp) {
                    InterfaceSwitchPreference(
                        checked = config.applyToCardLists,
                        onCheckedChange = { checked -> update { it.copy(applyToCardLists = checked) } },
                        title = tr("smartCardApplyCardLists", "同步应用到应用内卡片列表"),
                        summary = tr("smartCardApplyCardListsHint", "除快捷刷卡页外，同时替换门禁卡、交通卡列表与详情页卡面"),
                    )
                    InterfaceSwitchPreference(
                        checked = config.applyToWallet,
                        onCheckedChange = { checked -> update { it.copy(applyToWallet = checked) } },
                        title = tr("smartCardApplyWallet", "同步应用到小米钱包"),
                        summary = tr("smartCardApplyWalletHint", "同时替换小米钱包内交通卡与门卡·钥匙入口卡片背景"),
                    )
                }
            }
            item {
                SmallTitle(
                    tr("smartCardDisplayElements", "卡面元素"),
                    insideMargin = PaddingValues(start = 12.dp, top = 4.dp, end = 12.dp, bottom = 4.dp),
                )
                SeamlessCard(Modifier.fillMaxWidth(), cornerRadius = 22.5.dp) {
                    InterfaceSwitchPreference(
                        checked = config.hideCardTitle,
                        onCheckedChange = { checked -> update { it.copy(hideCardTitle = checked) } },
                        title = tr("smartCardHideTitle", "隐藏卡面文字"),
                        summary = tr("smartCardHideTitleHint", "使用自定义卡面时隐藏叠加在卡面上的卡片名称"),
                    )
                    InterfaceSwitchPreference(
                        checked = config.hideCardHighlight,
                        onCheckedChange = { checked -> update { it.copy(hideCardHighlight = checked) } },
                        title = tr("smartCardHideHighlight", "隐藏卡面高光边框"),
                        summary = tr("smartCardHideHighlightHint", "移除快捷刷卡页卡面顶层的反光高光遮罩"),
                    )
                }
            }
            item {
                SmallTitle(
                    tr("smartCardDisplayGeometry", "几何与缩放"),
                    insideMargin = PaddingValues(start = 12.dp, top = 4.dp, end = 12.dp, bottom = 4.dp),
                )
                SeamlessCard(Modifier.fillMaxWidth(), cornerRadius = 22.5.dp) {
                    OverlayDropdownPreference(
                        title = tr("smartCardScaleMode", "卡面缩放模式"),
                        items = scaleModes.map { it.title() },
                        selectedIndex = scaleModes.indexOfFirst { it.code == config.scaleMode }.coerceAtLeast(0),
                        showValueOnEnd = true,
                        onSelectedIndexChange = { idx ->
                            scaleModes.getOrNull(idx)?.let { mode -> update { it.copy(scaleMode = mode.code) } }
                        },
                    )
                    InterfaceSwitchPreference(
                        checked = config.customCornerRadius,
                        onCheckedChange = { checked -> update { it.copy(customCornerRadius = checked) } },
                        title = tr("smartCardCustomRadius", "自定义卡面圆角"),
                        summary = tr("smartCardCustomRadiusHint", "自定义快捷刷卡页卡面容器圆角大小（默认 20dp）"),
                    )
                    if (config.customCornerRadius) {
                        EditableSliderPreference(
                            value = config.cornerRadiusDp.toFloat(),
                            onValueChange = { v -> update { it.copy(cornerRadiusDp = v.roundToInt()) } },
                            onValueChangeFinished = {},
                            title = tr("smartCardCornerRadius", "卡面圆角半径"),
                            valueText = "${config.cornerRadiusDp} dp",
                            valueRange = 0f..32f,
                            steps = 31,
                            defaultValue = 20f,
                        )
                    }
                }
            }
            item {
                SmallTitle(
                    tr("smartCardDisplayColor", "色彩与亮度"),
                    insideMargin = PaddingValues(start = 12.dp, top = 4.dp, end = 12.dp, bottom = 4.dp),
                )
                SeamlessCard(Modifier.fillMaxWidth(), cornerRadius = 22.5.dp) {
                    EditableSliderPreference(
                        value = config.cardBrightness.toFloat(),
                        onValueChange = { v -> update { it.copy(cardBrightness = v.roundToInt()) } },
                        onValueChangeFinished = {},
                        title = tr("smartCardBrightness", "卡面亮度"),
                        valueText = "${config.cardBrightness}%",
                        valueRange = 50f..120f,
                        steps = 69,
                        defaultValue = 100f,
                    )
                    EditableSliderPreference(
                        value = config.cardSaturation.toFloat(),
                        onValueChange = { v -> update { it.copy(cardSaturation = v.roundToInt()) } },
                        onValueChangeFinished = {},
                        title = tr("smartCardSaturation", "卡面饱和度"),
                        valueText = "${config.cardSaturation}%",
                        valueRange = 0f..150f,
                        steps = 149,
                        defaultValue = 100f,
                    )
                    EditableSliderPreference(
                        value = config.cardAlpha.toFloat(),
                        onValueChange = { v -> update { it.copy(cardAlpha = v.roundToInt()) } },
                        onValueChangeFinished = {},
                        title = tr("smartCardAlpha", "卡面不透明度"),
                        valueText = "${config.cardAlpha}%",
                        valueRange = 60f..100f,
                        steps = 39,
                        defaultValue = 100f,
                    )
                }
            }
            if (!isDefault) {
                item {
                    Button(
                        onClick = { update { MiSmartCardDisplayConfig() } },
                        modifier = Modifier.fillMaxWidth(),
                        cornerRadius = 999.dp,
                    ) {
                        Text(tr("smartCardResetDisplay", "重置显示参数"))
                    }
                }
            }
        }
    }
}

private fun buildPresetUsageSummary(
    presetId: String,
    library: MiSmartCardLibrary,
    deviceCards: List<MiSmartCardDeviceCard>,
): String? {
    val labels = mutableListOf<String>()
    library.active.filterValues { it == presetId }.keys.forEach { slot ->
        labels += slot.allLabel()
    }
    library.cardActive.filterValues { it == presetId }.keys.forEach { compound ->
        val slotKey = compound.substringBefore(':')
        val cardKey = compound.substringAfter(':', "")
        val cardName = deviceCards.firstOrNull { it.slot.key == slotKey && it.key == cardKey }?.name
        labels += cardName ?: cardKey
    }
    if (labels.isEmpty()) return null
    return tr("smartCardInUse", "使用中 · %1\$s").format(labels.joinToString(" / "))
}

@Composable
private fun MiSmartCardLabel(
    name: String,
    usageSummary: String?,
    modifier: Modifier = Modifier,
) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(name, maxLines = 2, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Medium)
        if (!usageSummary.isNullOrEmpty()) Text(
            text = usageSummary,
            color = MiuixTheme.colorScheme.primary,
            fontSize = 12.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun MiSmartCardImage(
    file: File,
    modifier: Modifier,
    large: Boolean = false,
    cornerRadius: Dp = 10.dp,
    displayConfig: MiSmartCardDisplayConfig? = null,
) {
    val bitmap by produceState<ImageBitmap?>(null, file, large) {
        value = withContext(Dispatchers.IO) { MiSmartCardSettings.decodePreview(file, large)?.asImageBitmap() }
    }
    val contentScale = when (displayConfig?.let { MiSmartCardScaleMode.fromCode(it.scaleMode) }) {
        MiSmartCardScaleMode.STRETCH -> ContentScale.FillBounds
        MiSmartCardScaleMode.FIT -> ContentScale.Fit
        else -> ContentScale.Crop
    }
    val colorFilter = remember(displayConfig?.cardBrightness, displayConfig?.cardSaturation) {
        if (displayConfig == null || (displayConfig.cardBrightness == 100 && displayConfig.cardSaturation == 100)) {
            null
        } else {
            val matrix = ColorMatrix()
            if (displayConfig.cardSaturation != 100) {
                matrix.setToSaturation(displayConfig.cardSaturation / 100f)
            }
            if (displayConfig.cardBrightness != 100) {
                val b = displayConfig.cardBrightness / 100f
                val bMatrix = ColorMatrix(
                    floatArrayOf(
                        b, 0f, 0f, 0f, 0f,
                        0f, b, 0f, 0f, 0f,
                        0f, 0f, b, 0f, 0f,
                        0f, 0f, 0f, 1f, 0f,
                    ),
                )
                matrix.timesAssign(bMatrix)
            }
            ColorFilter.colorMatrix(matrix)
        }
    }
    val imageAlpha = (displayConfig?.cardAlpha ?: 100) / 100f
    Box(
        modifier
            .aspectRatio(MI_SMART_CARD_ASPECT)
            .clip(RoundedCornerShape(cornerRadius))
            .background(MiuixTheme.colorScheme.surfaceVariant),
    ) {
        bitmap?.let {
            Image(
                bitmap = it,
                contentDescription = null,
                modifier = Modifier.fillMaxSize().alpha(imageAlpha),
                contentScale = contentScale,
                colorFilter = colorFilter,
            )
        }
    }
}
