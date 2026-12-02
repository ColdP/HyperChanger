// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.os4.systemuihook

import android.content.Context
import android.graphics.drawable.Drawable
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import kotlin.math.roundToInt
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.ColorPalette
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Add
import top.yukonga.miuix.kmp.icon.symbol.ChevronBackward
import top.yukonga.miuix.kmp.icon.symbol.ChevronForward
import top.yukonga.miuix.kmp.icon.symbol.Delete
import top.yukonga.miuix.kmp.icon.symbol.Ok
import top.yukonga.miuix.kmp.symbol.VariableSymbol
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import top.yukonga.miuix.kmp.theme.MiuixTheme

private val tileGroupPresetColors = listOf(
    0xFF0D84FF.toInt(),
    0xFF30D158.toInt(),
    0xFFFF9F0A.toInt(),
    0xFFBF5AF2.toInt(),
    0xFFFF453A.toInt(),
    0xFF32ADE6.toInt(),
)

private val tileGroupPreviewSizes = listOf(
    2 to 2,
    2 to 1,
    3 to 1,
    4 to 1,
    1 to 2,
    3 to 2,
    4 to 2,
)

@Composable
internal fun ControlCenterTileGroupPage(back: () -> Unit) = AppPage(
    tr("cc_tile_group_title", "组合磁贴"), back, restartScopes = setOf(ScopeApplication.SYSTEM_UI),
) { padding, scroll ->
    val context = LocalContext.current
    val service by HookApplication.service.collectAsState()
    val local = remember(context) { context.getSharedPreferences(REMOTE_PREFERENCE_GROUP, Context.MODE_PRIVATE) }
    val store = remember(local) { ControlCenterTileGroupStore(local) }
    var settings by remember(local) { mutableStateOf(readControlCenterTileGroupSettings(local)) }
    var draft by remember(local) { mutableStateOf(settings.active) }
    var editingName by remember(local) { mutableStateOf(settings.activeName) }
    var previewTab by remember { mutableIntStateOf(0) }
    var previewGrid by remember { mutableStateOf(2 to 2) }
    var editingSlot by remember { mutableStateOf<Int?>(null) }
    var showAllSlots by remember { mutableStateOf(false) }
    var showSavedPresets by remember { mutableStateOf(false) }
    var showSaveSheet by remember { mutableStateOf(false) }
    var confirmNewGroup by remember { mutableStateOf(false) }
    var pendingDelete by remember { mutableStateOf<String?>(null) }
    val icons = remember(context) { CcTileCatalog.previewIcons(context) }
    val services = remember(context) { CcTileCatalog.serviceBindings(context).keys }
    val available = remember(local, services) {
        val enabledIds = CcTileCatalog.available(local).mapTo(HashSet()) { it.id }
        ccTileGroupCatalog.filter { tile ->
            (tile.id in enabledIds || tile.id !in CcTileCatalog.ids) && (tile.spec != null || tile.id in services)
        }
    }
    val byId = remember { ccTileGroupCatalog.associateBy { it.id } }

    fun update(transform: (ControlCenterTileGroupSettings) -> ControlCenterTileGroupSettings) {
        store.update(service, transform)
        settings = readControlCenterTileGroupSettings(local)
    }

    LaunchedEffect(service) { service?.let(store::syncRemote) }

    val assignedCount = draft.slots.count { it != null }
    val referenceGroup = editingName?.let { name -> settings.presets.firstOrNull { it.name == name }?.group } ?: settings.active
    val isModified = draft != referenceGroup
    val currentLabel = editingName ?: tr("cc_tile_group_default", "默认组合")

    AppList(padding, scroll, 28) {
        item {
            Card(Modifier.fillMaxWidth(), cornerRadius = 22.5.dp) {
                Column(
                    Modifier.fillMaxWidth().padding(16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.weight(1f),
                        ) {
                            Text(
                                text = currentLabel,
                                style = MiuixTheme.textStyles.title4,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (isModified) {
                                Text(
                                    text = tr("cc_tile_group_modified", "未保存"),
                                    style = MiuixTheme.textStyles.footnote1,
                                    color = MiuixTheme.colorScheme.primary,
                                    modifier = Modifier
                                        .clip(CircleShape)
                                        .background(MiuixTheme.colorScheme.primary.copy(alpha = .12f))
                                        .padding(horizontal = 8.dp, vertical = 2.dp),
                                )
                            }
                        }
                        Text(
                            text = "$assignedCount/$CC_TILE_GROUP_SLOT_COUNT",
                            style = MiuixTheme.textStyles.footnote1,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                    }

                    TileGroupCapsuleTabRow(
                        tabs = listOf(
                            tr("cc_tile_group_preview", "收起预览"),
                            tr("cc_tile_group_expanded_layout", "展开布局"),
                        ),
                        selectedTabIndex = previewTab,
                        onTabSelected = { previewTab = it },
                        modifier = Modifier.fillMaxWidth(),
                    )

                    AnimatedContent(
                        targetState = previewTab,
                        label = "tileGroupPreviewMode",
                    ) { tab ->
                        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                            if (tab == 0) {
                                TileGroupPreview(
                                    group = draft,
                                    catalog = byId,
                                    icons = icons,
                                    gridW = previewGrid.first,
                                    gridH = previewGrid.second,
                                    onGridChange = { w, h -> previewGrid = w to h },
                                    onPick = { editingSlot = it },
                                )
                            } else {
                                TileGroupExpandedPreview(draft, byId, icons) { editingSlot = it }
                            }
                        }
                    }

                    Text(
                        text = tr("cc_tile_group_preview_hint", "点按槽位配置磁贴、颜色与展开样式；拖动右下角可切换预览布局。"),
                        style = MiuixTheme.textStyles.body2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        modifier = Modifier.fillMaxWidth(),
                    )

                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        GlassDialogButton(
                            onClick = {
                                update { current ->
                                    val name = current.presets.firstOrNull { it.name == editingName && it.group == draft }?.name
                                    current.copy(active = draft, activeName = name)
                                }
                            },
                            enabled = draft != settings.active,
                            modifier = Modifier.weight(1f),
                            colors = ButtonDefaults.buttonColorsPrimary(),
                        ) {
                            Text(
                                tr("cc_tile_group_apply_default", "应用到默认组合"),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        GlassDialogButton(
                            onClick = { showSaveSheet = true },
                            enabled = settings.presets.size < CC_TILE_GROUP_MAX_PRESETS || editingName != null,
                            modifier = Modifier.weight(1f),
                        ) {
                            Text(
                                tr("cc_tile_group_save", "保存组合"),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
                if (previewTab == 0) {
                    OverlayDropdownPreference(
                        title = tr("cc_tile_group_preview_size", "预览布局"),
                        items = tileGroupPreviewSizes.map { "${it.first}×${it.second}" },
                        selectedIndex = tileGroupPreviewSizes.indexOf(previewGrid).coerceAtLeast(0),
                        showValueOnEnd = true,
                        onSelectedIndexChange = { index ->
                            tileGroupPreviewSizes.getOrNull(index)?.let { previewGrid = it }
                        },
                    )
                }
            }
        }

        item {
            Group(tr("cc_tile_group_manage", "组合与槽位")) {
                InterfaceArrowPreference(
                    title = tr("cc_tile_group_new", "新建组合"),
                    onClick = {
                        if (isModified) {
                            confirmNewGroup = true
                        } else {
                            draft = CcTileGroup(slots = List(CC_TILE_GROUP_SLOT_COUNT) { null })
                            editingName = null
                        }
                    },
                )
                InterfaceArrowPreference(
                    title = tr("cc_tile_group_saved", "已保存的组合"),
                    summary = if (settings.presets.isEmpty()) {
                        tr("cc_tile_group_no_presets", "保存后可在磁贴布局页面添加多个组合。")
                    } else {
                        tr("cc_tile_group_saved_summary", "已保存 %d 个组合").format(settings.presets.size)
                    },
                    onClick = { showSavedPresets = true },
                )
                InterfaceArrowPreference(
                    title = tr("cc_tile_group_slots", "磁贴配置"),
                    summary = tr("cc_tile_group_slots_summary", "已配置 %d/%d 个槽位").format(assignedCount, CC_TILE_GROUP_SLOT_COUNT),
                    onClick = { showAllSlots = true },
                )
                InterfaceArrowPreference(
                    title = tr("cc_tile_group_reset", "恢复默认组合"),
                    onClick = { draft = CcTileGroup(); editingName = null },
                )
            }
        }

        item {
            Group(tr("cc_tile_group_appearance", "显示与操作")) {
                ParameterIntSlide(
                    title = tr("cc_tile_group_gap", "收起按钮间距"),
                    value = draft.gapPercent, range = 4..16, suffix = "%", defaultValue = 8,
                ) { draft = draft.copy(gapPercent = it) }
                ParameterIntSlide(
                    title = tr("cc_tile_group_icon_size", "收起图标大小"),
                    value = draft.iconPercent, range = 36..68, suffix = "%", defaultValue = 52,
                ) { draft = draft.copy(iconPercent = it) }
                InterfaceSwitchPreference(
                    title = tr("cc_tile_group_hide_mini_cluster", "隐藏小图标分组"),
                    summary = tr("cc_tile_group_hide_mini_cluster_hint", "开启后收起态仅显示大按钮，不再折叠为 2×2 小图标；仍可长按展开完整组合。"),
                    checked = draft.hideMiniCluster,
                    onCheckedChange = { draft = draft.copy(hideMiniCluster = it) },
                )
                if (!draft.hideMiniCluster) {
                    InterfaceSwitchPreference(
                        title = tr("cc_tile_group_mini_direct", "点按小图标直接操作"),
                        summary = tr("cc_tile_group_mini_direct_hint", "关闭后，点按右下角图标区会展开组合。"),
                        checked = draft.miniDirect,
                        onCheckedChange = { draft = draft.copy(miniDirect = it) },
                    )
                }
                InterfaceSwitchPreference(
                    title = tr("cc_tile_group_status", "显示展开状态"),
                    checked = draft.showStatus,
                    onCheckedChange = { draft = draft.copy(showStatus = it) },
                )
                InterfaceSwitchPreference(
                    title = tr("cc_tile_group_long_press", "长按大按钮执行磁贴操作"),
                    summary = tr("cc_tile_group_long_press_hint", "关闭后，长按大按钮会展开组合。"),
                    checked = draft.directLongPress,
                    onCheckedChange = { draft = draft.copy(directLongPress = it) },
                )
            }
        }

        item {
            Text(
                text = tr("cc_tile_group_placement_hint", "在磁贴布局自定义中，将默认组合或已保存的组合拖至上方。拖动右下角可调整宽高。"),
                modifier = Modifier.padding(horizontal = 20.dp),
                style = MiuixTheme.textStyles.body2,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
        }
    }

    TileGroupSlotEditorSheet(
        slot = editingSlot,
        group = draft,
        available = available,
        byId = byId,
        icons = icons,
        onDismiss = { editingSlot = null },
        onUpdateGroup = { draft = it },
    )

    TileGroupAllSlotsSheet(
        show = showAllSlots,
        group = draft,
        byId = byId,
        icons = icons,
        onDismiss = { showAllSlots = false },
        onSelectSlot = { index ->
            showAllSlots = false
            editingSlot = index
        },
    )

    TileGroupSavedPresetsSheet(
        show = showSavedPresets,
        settings = settings,
        editingName = editingName,
        byId = byId,
        onDismiss = { showSavedPresets = false },
        onSelectDefault = {
            draft = settings.active
            editingName = settings.activeName
            showSavedPresets = false
        },
        onSelectPreset = { preset ->
            draft = preset.group
            editingName = preset.name
            showSavedPresets = false
        },
        onRequestDelete = { name -> pendingDelete = name },
        onRequestSave = {
            showSavedPresets = false
            showSaveSheet = true
        },
    )

    TileGroupSaveSheet(
        show = showSaveSheet,
        settings = settings,
        editingName = editingName,
        onDismiss = { showSaveSheet = false },
        onSave = { name ->
            update { current ->
                val existing = current.presets.firstOrNull { it.name == name }
                val presets = if (existing != null) current.presets.map { if (it.id == existing.id) it.copy(group = draft) else it }
                    else current.presets + CcTileGroupPreset(newCcTileGroupId(), name, draft)
                current.copy(presets = presets)
            }
            editingName = name
            showSaveSheet = false
        },
    )

    pendingDelete?.let { name ->
        PresetDeleteConfirmationDialog(name, { pendingDelete = null }) {
            update { current ->
                current.copy(
                    activeName = current.activeName.takeUnless { it == name },
                    presets = current.presets.filterNot { it.name == name },
                )
            }
            if (editingName == name) editingName = null
            pendingDelete = null
        }
    }

    WindowDialog(
        show = confirmNewGroup,
        title = tr("cc_tile_group_new_confirm_title", "放弃未保存的更改？"),
        summary = tr("cc_tile_group_new_confirm_summary", "当前组合有尚未保存的修改，新建组合将清空当前编辑内容，是否继续？"),
        titleTextAlign = TextAlign.Start,
        summaryTextAlign = TextAlign.Start,
        onDismissRequest = { confirmNewGroup = false },
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            GlassDialogButton(
                onClick = { confirmNewGroup = false },
                modifier = Modifier.weight(1f),
            ) {
                Text(tr("取消", "取消"))
            }
            GlassDialogButton(
                onClick = {
                    draft = CcTileGroup(slots = List(CC_TILE_GROUP_SLOT_COUNT) { null })
                    editingName = null
                    confirmNewGroup = false
                },
                modifier = Modifier.weight(1f),
                colors = ButtonDefaults.buttonColorsPrimary(),
            ) {
                Text(tr("确定", "确定"))
            }
        }
    }
}

@Composable
private fun TileGroupCapsuleTabRow(
    tabs: List<String>,
    selectedTabIndex: Int,
    onTabSelected: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MiuixTheme.colorScheme
    Row(
        modifier = modifier
            .clip(CircleShape)
            .background(scheme.onSurface.copy(alpha = .07f))
            .padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        tabs.forEachIndexed { index, label ->
            val selected = index == selectedTabIndex
            val bgColor by animateColorAsState(
                targetValue = if (selected) scheme.primary else Color.Transparent,
                animationSpec = tween(200),
                label = "capsuleTabBg",
            )
            val textColor by animateColorAsState(
                targetValue = if (selected) scheme.onPrimary else scheme.onSurface.copy(alpha = .75f),
                animationSpec = tween(200),
                label = "capsuleTabText",
            )
            Box(
                modifier = Modifier
                    .weight(1f)
                    .clip(CircleShape)
                    .background(bgColor)
                    .clickable { onTabSelected(index) }
                    .padding(vertical = 9.dp, horizontal = 12.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = label,
                    style = MiuixTheme.textStyles.body2,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                    color = textColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun TileGroupPreview(
    group: CcTileGroup,
    catalog: Map<String, CcCatalogTile>,
    icons: Map<String, Drawable?>,
    gridW: Int,
    gridH: Int,
    onGridChange: (Int, Int) -> Unit,
    onPick: (Int) -> Unit,
) {
    val scheme = MiuixTheme.colorScheme
    val density = LocalDensity.current
    val currentGridW by rememberUpdatedState(gridW)
    val currentGridH by rememberUpdatedState(gridH)
    val currentOnGridChange by rememberUpdatedState(onGridChange)
    var dragging by remember { mutableStateOf(false) }

    BoxWithConstraints(
        modifier = Modifier.fillMaxWidth(),
        contentAlignment = Alignment.Center,
    ) {
        val unit = ((maxWidth - 28.dp) / 4.42f).coerceIn(52.dp, 76.dp)
        val interGap = unit * 0.14f
        val stepPx = with(density) { (unit + interGap).toPx() }.coerceAtLeast(1f)
        val targetW = unit * gridW + interGap * (gridW - 1)
        val targetH = unit * gridH + interGap * (gridH - 1)
        val animW by animateDpAsState(targetW, spring(dampingRatio = 0.82f, stiffness = 420f), label = "previewW")
        val animH by animateDpAsState(targetH, spring(dampingRatio = 0.82f, stiffness = 420f), label = "previewH")
        val corner = if (gridH == 1) 24.dp else 28.dp

        BoxWithConstraints(
            Modifier
                .width(animW)
                .height(animH)
                .clip(RoundedCornerShape(corner))
                .background(scheme.primary.copy(alpha = .08f))
                .pointerInput(stepPx) {
                    var startW = 2
                    var startH = 2
                    var accX = 0f
                    var accY = 0f
                    detectDragGestures(
                        onDragStart = {
                            dragging = true
                            startW = currentGridW
                            startH = currentGridH
                            accX = 0f
                            accY = 0f
                        },
                        onDragEnd = { dragging = false },
                        onDragCancel = { dragging = false },
                        onDrag = { change, dragAmount ->
                            change.consume()
                            accX += dragAmount.x
                            accY += dragAmount.y
                            var nextW = (startW + accX / stepPx).roundToInt().coerceIn(1, 4)
                            var nextH = (startH + accY / stepPx).roundToInt().coerceIn(1, 2)
                            if (nextW == 1 && nextH == 1) {
                                if (startW == 1) nextH = 2 else nextW = 2
                            }
                            if (nextW != currentGridW || nextH != currentGridH) {
                                currentOnGridChange(nextW, nextH)
                            }
                        },
                    )
                },
        ) {
            val layout = ccGroupLayout(maxWidth.value, maxHeight.value, group.gapPercent, gridW, gridH, group.hideMiniCluster)
            layout.placements.forEach { placement ->
                if (placement.slotIndex < 0) {
                    Box(
                        Modifier
                            .offset(placement.x.dp, placement.y.dp)
                            .size(placement.size.dp)
                            .clip(CircleShape)
                            .background(scheme.primary.copy(alpha = .06f)),
                    )
                } else {
                    val index = placement.slotIndex
                    val id = group.slots[index]
                    val title = id?.let { catalog[it]?.title() } ?: tr("cc_tile_group_empty", "空槽位")
                    val label = "${tileGroupSlotTitle(index)} · $title"
                    val customColor = group.activeColors[index].takeIf { id != null }
                    val extra = if (placement.compact) .06f else 0f
                    Box(
                        Modifier
                            .offset(placement.x.dp, placement.y.dp)
                            .size(placement.size.dp)
                            .clip(CircleShape)
                            .background(customColor?.let { Color(it) } ?: scheme.primary.copy(alpha = if (id == null) .07f else .20f))
                            .clickable { onPick(index) }
                            .semantics { contentDescription = label },
                        contentAlignment = Alignment.Center,
                    ) {
                        if (id != null) {
                            TileGroupIcon(
                                icons[id],
                                Modifier.size(placement.size.dp * (group.iconPercent / 100f + extra)),
                                if (customColor == null) scheme.primary else Color.White,
                            )
                        } else {
                            Icon(
                                painter = rememberSymbolPainter(MiuixIcons.Symbol.Add),
                                contentDescription = null,
                                modifier = Modifier.size((placement.size * 0.42f).dp),
                                tint = scheme.primary.copy(alpha = .45f),
                            )
                        }
                    }
                }
            }

            // Bottom-right drag handle indicator matching CcLayoutEditorView
            Canvas(
                Modifier
                    .align(Alignment.BottomEnd)
                    .padding(6.dp)
                    .size(18.dp),
            ) {
                val stroke = 3.dp.toPx()
                val pad = stroke / 2f
                val r = size.width - pad
                val b = size.height - pad
                val path = Path().apply {
                    moveTo(r, b - size.height * 0.65f)
                    lineTo(r, b - size.height * 0.45f)
                    quadraticTo(r, b, r - size.width * 0.45f, b)
                    lineTo(r - size.width * 0.65f, b)
                }
                drawPath(
                    path = path,
                    color = scheme.onSurface.copy(alpha = if (dragging) .85f else .38f),
                    style = Stroke(width = stroke, cap = StrokeCap.Round, join = StrokeJoin.Round),
                )
            }

            if (dragging) {
                Text(
                    text = "${gridW}×${gridH}",
                    style = MiuixTheme.textStyles.footnote1,
                    fontWeight = FontWeight.SemiBold,
                    color = scheme.surface,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(8.dp)
                        .clip(CircleShape)
                        .background(scheme.onSurface.copy(alpha = .82f))
                        .padding(horizontal = 8.dp, vertical = 2.dp),
                )
            }
        }
    }
}

@Composable
private fun TileGroupMiniPreview(group: CcTileGroup, modifier: Modifier = Modifier) {
    val scheme = MiuixTheme.colorScheme
    BoxWithConstraints(
        modifier.size(40.dp).clip(RoundedCornerShape(10.dp)).background(scheme.primary.copy(alpha = .09f)),
    ) {
        val layout = ccGroupLayout(maxWidth.value, maxHeight.value, group.gapPercent, gridW = 2, gridH = 2, hideMiniCluster = group.hideMiniCluster)
        layout.placements.forEach { placement ->
            val id = placement.slotIndex.takeIf { it >= 0 }?.let { group.slots[it] }
            val customColor = placement.slotIndex.takeIf { it >= 0 && id != null }?.let { group.activeColors[it] }
            val color = customColor?.let { Color(it) } ?: scheme.primary.copy(alpha = if (id == null) .10f else .35f)
            Box(
                Modifier.offset(placement.x.dp, placement.y.dp).size(placement.size.dp)
                    .clip(CircleShape).background(color),
            )
        }
    }
}

private fun tileGroupSlotTitle(index: Int): String = if (index < CC_TILE_GROUP_DIRECT_COUNT) {
    tr("cc_tile_group_direct_slot", "大按钮 %d").format(index + 1)
} else {
    tr("cc_tile_group_mini_slot", "小槽位 %d").format(index + 1 - CC_TILE_GROUP_DIRECT_COUNT)
}

private fun CcGroupExpandedStyle.title() = when (this) {
    CcGroupExpandedStyle.PILL -> tr("cc_tile_group_style_pill", "通栏横条")
    CcGroupExpandedStyle.COMPACT -> tr("cc_tile_group_style_compact", "紧凑双列")
    CcGroupExpandedStyle.SQUARE -> tr("cc_tile_group_style_square", "双列方形")
}

@Composable
private fun TileGroupExpandedPreview(
    group: CcTileGroup,
    catalog: Map<String, CcCatalogTile>,
    icons: Map<String, Drawable?>,
    onPick: (Int) -> Unit,
) {
    val scheme = MiuixTheme.colorScheme
    val rows = group.expandedRows()
    if (rows.isEmpty()) {
        Box(
            Modifier.fillMaxWidth().height(120.dp)
                .clip(RoundedCornerShape(24.dp))
                .background(scheme.primary.copy(alpha = .06f)),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                tr("cc_tile_group_empty", "空槽位"),
                style = MiuixTheme.textStyles.body2,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
        }
        return
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        rows.forEach { slots ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                slots.forEach { index ->
                    val id = group.slots[index] ?: return@forEach
                    val style = group.expandedStyles[index]
                    val square = style == CcGroupExpandedStyle.SQUARE
                    val pill = style == CcGroupExpandedStyle.PILL
                    val shape = RoundedCornerShape(if (square) 22.dp else 26.dp)
                    val size = if (square) Modifier.aspectRatio(1.18f) else Modifier.height(54.dp)
                    val customColor = group.activeColors[index]
                    val icon: @Composable () -> Unit = {
                        Box(
                            Modifier.size(if (square) 36.dp else 30.dp)
                                .background(customColor?.let { Color(it) } ?: scheme.primary.copy(alpha = .18f), CircleShape),
                            contentAlignment = Alignment.Center,
                        ) {
                            TileGroupIcon(icons[id], Modifier.size(18.dp), if (customColor == null) scheme.primary else Color.White)
                        }
                    }
                    val label: @Composable () -> Unit = {
                        Text(
                            catalog[id]?.title().orEmpty(),
                            style = MiuixTheme.textStyles.body2,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    val tile = Modifier
                        .weight(1f)
                        .then(size)
                        .clip(shape)
                        .background(scheme.primary.copy(alpha = .08f))
                        .clickable { onPick(index) }
                        .padding(10.dp)
                    if (square) Column(tile, verticalArrangement = Arrangement.SpaceBetween) {
                        icon()
                        label()
                    } else Row(
                        tile,
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        icon()
                        label()
                    }
                    if (!pill && slots.size == 1) Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun TileGroupIcon(drawable: Drawable?, modifier: Modifier, tint: Color = MiuixTheme.colorScheme.primary) {
    val bitmap = remember(drawable) {
        (drawable?.constantState?.newDrawable()?.mutate() ?: drawable)?.toBitmap(width = 72, height = 72)?.asImageBitmap()
    }
    if (bitmap != null) Image(bitmap, null, modifier, colorFilter = ColorFilter.tint(tint))
}

@Composable
private fun TileGroupSlotEditorSheet(
    slot: Int?,
    group: CcTileGroup,
    available: List<CcCatalogTile>,
    byId: Map<String, CcCatalogTile>,
    icons: Map<String, Drawable?>,
    onDismiss: () -> Unit,
    onUpdateGroup: (CcTileGroup) -> Unit,
) {
    var previousSlot by remember { mutableIntStateOf(0) }
    SideEffect { if (slot != null) previousSlot = slot }
    val index = slot ?: previousSlot
    val currentId = group.slots[index]
    var pickingTile by remember(slot) { mutableStateOf(currentId == null) }
    var query by remember(slot, pickingTile) { mutableStateOf("") }
    var showCustomPalette by remember(slot) { mutableStateOf(false) }

    val scheme = MiuixTheme.colorScheme
    val tileTitle = currentId?.let { byId[it]?.title() }
    val assignedOrder = group.expandedOrder.filter { group.slots[it] != null }
    val expandedPos = assignedOrder.indexOf(index)

    GlassBottomSheet(
        show = slot != null,
        title = tileGroupSlotTitle(index),
        subtitle = if (pickingTile || currentId == null) {
            tr("cc_tile_group_pick_tile", "选择磁贴")
        } else {
            tileTitle
        },
        onDismissRequest = onDismiss,
        headerEndAction = if (pickingTile && currentId != null) {
            {
                SheetPillAction(
                    text = tr("返回", "返回"),
                    onClick = { pickingTile = false },
                )
            }
        } else null,
    ) {
        if (pickingTile || currentId == null) {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                TextField(
                    value = query,
                    onValueChange = { query = it },
                    label = tr("cc_tile_group_search", "搜索磁贴"),
                    useLabelAsPlaceholder = true,
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                val filtered = remember(available, query) {
                    val trimmed = query.trim()
                    if (trimmed.isEmpty()) available else available.filter { it.title().contains(trimmed, ignoreCase = true) }
                }
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().heightIn(max = 360.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    item(key = "__empty__") {
                        SheetRowItem(
                            title = tr("cc_tile_group_empty", "空槽位"),
                            selected = currentId == null,
                            leading = {
                                Box(
                                    Modifier.size(34.dp).clip(CircleShape).background(scheme.onSurface.copy(alpha = .08f)),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        rememberSymbolPainter(MiuixIcons.Symbol.Delete),
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp),
                                        tint = scheme.onSurfaceVariantSummary,
                                    )
                                }
                            },
                            onClick = {
                                onUpdateGroup(group.assign(index, null))
                                onDismiss()
                            },
                        )
                    }
                    items(filtered, key = { it.id }) { tile ->
                        val existing = group.slots.indexOf(tile.id)
                        SheetRowItem(
                            title = tile.title(),
                            summary = if (existing >= 0) tileGroupSlotTitle(existing) else null,
                            selected = tile.id == currentId,
                            leading = {
                                Box(
                                    Modifier.size(34.dp).clip(CircleShape)
                                        .background(scheme.primary.copy(alpha = if (tile.id == currentId) .22f else .10f)),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    TileGroupIcon(icons[tile.id], Modifier.size(18.dp), scheme.primary)
                                }
                            },
                            onClick = {
                                onUpdateGroup(group.assign(index, tile.id))
                                pickingTile = false
                            },
                        )
                    }
                }
            }
        } else {
            val activeColor = group.activeColors[index]
            val currentStyle = group.expandedStyles[index]
            Column(
                modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                // Current tile summary card with quick Replace / Clear actions
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(20.dp))
                        .background(scheme.onSurface.copy(alpha = .06f))
                        .padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Box(
                        Modifier.size(42.dp).clip(CircleShape)
                            .background(activeColor?.let { Color(it) } ?: scheme.primary.copy(alpha = .20f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        TileGroupIcon(
                            icons[currentId],
                            Modifier.size(22.dp),
                            if (activeColor == null) scheme.primary else Color.White,
                        )
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            tileTitle.orEmpty(),
                            style = MiuixTheme.textStyles.headline1,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            if (expandedPos >= 0) "${currentStyle.title()} · #${expandedPos + 1}" else currentStyle.title(),
                            style = MiuixTheme.textStyles.footnote1,
                            color = scheme.onSurfaceVariantSummary,
                        )
                    }
                    SheetPillAction(
                        text = tr("cc_tile_group_change_tile", "更换"),
                        highlighted = true,
                        onClick = { pickingTile = true },
                    )
                    SheetPillAction(
                        text = tr("cc_tile_group_clear_slot", "清空"),
                        onClick = {
                            onUpdateGroup(group.assign(index, null))
                            onDismiss()
                        },
                    )
                }

                // Expanded style selector (3 chips)
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        tr("cc_tile_group_expanded_style", "展开样式"),
                        style = MiuixTheme.textStyles.body2,
                        color = scheme.onSurfaceVariantSummary,
                    )
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        CcGroupExpandedStyle.entries.forEach { style ->
                            val selected = style == currentStyle
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(if (selected) scheme.primary else scheme.onSurface.copy(alpha = .07f))
                                    .clickable {
                                        onUpdateGroup(
                                            group.copy(
                                                expandedStyles = group.expandedStyles.toMutableList().apply {
                                                    this[index] = style
                                                },
                                            ),
                                        )
                                    }
                                    .padding(vertical = 10.dp, horizontal = 6.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = style.title(),
                                    style = MiuixTheme.textStyles.footnote1,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                    color = if (selected) scheme.onPrimary else scheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }

                // Expanded order controls
                if (assignedOrder.size > 1 && expandedPos >= 0) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(18.dp))
                            .background(scheme.onSurface.copy(alpha = .06f))
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column {
                            Text(
                                tr("cc_tile_group_expanded_position", "展开顺序"),
                                style = MiuixTheme.textStyles.body1,
                                fontWeight = FontWeight.Medium,
                            )
                            Text(
                                "${expandedPos + 1} / ${assignedOrder.size}",
                                style = MiuixTheme.textStyles.footnote1,
                                color = scheme.onSurfaceVariantSummary,
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            val canMoveUp = expandedPos > 0
                            val canMoveDown = expandedPos < assignedOrder.lastIndex
                            SheetIconChip(
                                icon = MiuixIcons.Symbol.ChevronBackward,
                                enabled = canMoveUp,
                                onClick = {
                                    val order = assignedOrder.toMutableList().apply {
                                        removeAt(expandedPos)
                                        add(expandedPos - 1, index)
                                    }
                                    onUpdateGroup(group.copy(expandedOrder = order + group.expandedOrder.filterNot { it in order }))
                                },
                            )
                            SheetIconChip(
                                icon = MiuixIcons.Symbol.ChevronForward,
                                enabled = canMoveDown,
                                onClick = {
                                    val order = assignedOrder.toMutableList().apply {
                                        removeAt(expandedPos)
                                        add(expandedPos + 1, index)
                                    }
                                    onUpdateGroup(group.copy(expandedOrder = order + group.expandedOrder.filterNot { it in order }))
                                },
                            )
                        }
                    }
                }

                // Active tile color swatches + expandable custom palette
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            tr("cc_tile_group_color", "开启时的磁贴颜色"),
                            style = MiuixTheme.textStyles.body2,
                            color = scheme.onSurfaceVariantSummary,
                        )
                        Text(
                            if (activeColor == null) tr("系统默认", "系统默认") else "#%06X".format(activeColor and 0xFFFFFF),
                            style = MiuixTheme.textStyles.footnote1,
                            color = scheme.onSurfaceVariantSummary,
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        SheetPillAction(
                            text = tr("系统默认", "系统默认"),
                            highlighted = activeColor == null,
                            onClick = {
                                showCustomPalette = false
                                onUpdateGroup(
                                    group.copy(activeColors = group.activeColors.toMutableList().apply { this[index] = null }),
                                )
                            },
                        )
                        tileGroupPresetColors.forEach { swatch ->
                            val selected = activeColor == swatch
                            Box(
                                modifier = Modifier
                                    .size(32.dp)
                                    .clip(CircleShape)
                                    .background(Color(swatch))
                                    .then(
                                        if (selected) Modifier.border(2.5.dp, scheme.onSurface, CircleShape)
                                        else Modifier
                                    )
                                    .clickable {
                                        onUpdateGroup(
                                            group.copy(activeColors = group.activeColors.toMutableList().apply { this[index] = swatch }),
                                        )
                                    },
                                contentAlignment = Alignment.Center,
                            ) {
                                if (selected) {
                                    Icon(
                                        rememberSymbolPainter(MiuixIcons.Symbol.Ok),
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp),
                                        tint = Color.White,
                                    )
                                }
                            }
                        }
                        SheetPillAction(
                            text = tr("cc_tile_group_custom_color", "自定义"),
                            highlighted = showCustomPalette || (activeColor != null && activeColor !in tileGroupPresetColors),
                            onClick = { showCustomPalette = !showCustomPalette },
                        )
                    }
                    AnimatedVisibility(visible = showCustomPalette) {
                        var paletteColor by remember(index, activeColor) {
                            mutableStateOf(Color(activeColor ?: 0xFF0D84FF.toInt()))
                        }
                        ColorPalette(
                            color = paletteColor,
                            onColorChanged = { newColor ->
                                paletteColor = newColor
                                val argb = newColor.toArgb() or 0xFF000000.toInt()
                                onUpdateGroup(
                                    group.copy(activeColors = group.activeColors.toMutableList().apply { this[index] = argb }),
                                )
                            },
                            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TileGroupAllSlotsSheet(
    show: Boolean,
    group: CcTileGroup,
    byId: Map<String, CcCatalogTile>,
    icons: Map<String, Drawable?>,
    onDismiss: () -> Unit,
    onSelectSlot: (Int) -> Unit,
) {
    val scheme = MiuixTheme.colorScheme
    val assignedOrder = group.expandedOrder.filter { group.slots[it] != null }
    GlassBottomSheet(
        show = show,
        title = tr("cc_tile_group_slots", "磁贴配置"),
        subtitle = tr("cc_tile_group_slots_sheet_hint", "点按任意槽位进行详细配置"),
        onDismissRequest = onDismiss,
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxWidth().heightIn(max = 420.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(CC_TILE_GROUP_SLOT_COUNT, key = { it }) { index ->
                val id = group.slots[index]
                val customColor = group.activeColors[index].takeIf { id != null }
                val pos = assignedOrder.indexOf(index)
                val summary = if (id != null) {
                    val styleName = group.expandedStyles[index].title()
                    if (pos >= 0) "$styleName · #${pos + 1}" else styleName
                } else {
                    tr("cc_tile_group_empty", "空槽位")
                }
                SheetRowItem(
                    title = "${tileGroupSlotTitle(index)} · ${id?.let { byId[it]?.title() } ?: tr("cc_tile_group_empty", "空槽位")}",
                    summary = summary,
                    leading = {
                        Box(
                            Modifier.size(36.dp).clip(CircleShape)
                                .background(customColor?.let { Color(it) } ?: scheme.primary.copy(alpha = if (id == null) .08f else .18f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (id != null) {
                                TileGroupIcon(
                                    icons[id],
                                    Modifier.size(18.dp),
                                    if (customColor == null) scheme.primary else Color.White,
                                )
                            } else {
                                Icon(
                                    rememberSymbolPainter(MiuixIcons.Symbol.Add),
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                    tint = scheme.primary.copy(alpha = .6f),
                                )
                            }
                        }
                    },
                    trailing = {
                        Icon(
                            rememberSymbolPainter(MiuixIcons.Symbol.ChevronForward),
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                            tint = scheme.onSurfaceVariantSummary,
                        )
                    },
                    onClick = { onSelectSlot(index) },
                )
            }
        }
    }
}

@Composable
private fun TileGroupSavedPresetsSheet(
    show: Boolean,
    settings: ControlCenterTileGroupSettings,
    editingName: String?,
    byId: Map<String, CcCatalogTile>,
    onDismiss: () -> Unit,
    onSelectDefault: () -> Unit,
    onSelectPreset: (CcTileGroupPreset) -> Unit,
    onRequestDelete: (String) -> Unit,
    onRequestSave: () -> Unit,
) {
    val scheme = MiuixTheme.colorScheme
    GlassBottomSheet(
        show = show,
        title = tr("cc_tile_group_saved", "已保存的组合"),
        subtitle = if (settings.presets.isEmpty()) {
            tr("cc_tile_group_no_presets", "保存后可在磁贴布局页面添加多个组合。")
        } else {
            "${settings.presets.size} / $CC_TILE_GROUP_MAX_PRESETS"
        },
        onDismissRequest = onDismiss,
        headerEndAction = if (settings.presets.size < CC_TILE_GROUP_MAX_PRESETS || editingName != null) {
            {
                SheetPillAction(
                    text = tr("cc_tile_group_save", "保存组合"),
                    highlighted = true,
                    onClick = onRequestSave,
                )
            }
        } else null,
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxWidth().heightIn(max = 380.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item(key = "__default__") {
                SheetRowItem(
                    title = tr("cc_tile_group_default", "默认组合"),
                    summary = if (settings.activeName == null) tr("cc_tile_group_active", "当前使用")
                    else settings.active.slots.take(CC_TILE_GROUP_DIRECT_COUNT).filterNotNull()
                        .mapNotNull { byId[it]?.title() }.joinToString(" · ")
                        .ifBlank { tr("cc_tile_group_empty", "空槽位") },
                    selected = editingName == null,
                    leading = { TileGroupMiniPreview(settings.active) },
                    onClick = onSelectDefault,
                )
            }
            items(settings.presets, key = { it.id }) { preset ->
                val summary = if (preset.name == settings.activeName) {
                    tr("cc_tile_group_active", "当前使用")
                } else {
                    preset.group.slots.take(CC_TILE_GROUP_DIRECT_COUNT).filterNotNull()
                        .mapNotNull { byId[it]?.title() }.joinToString(" · ")
                        .ifBlank { tr("cc_tile_group_empty", "空槽位") }
                }
                SheetRowItem(
                    title = preset.name,
                    summary = summary,
                    selected = preset.name == editingName,
                    leading = { TileGroupMiniPreview(preset.group) },
                    trailing = {
                        IconButton(onClick = { onRequestDelete(preset.name) }) {
                            Icon(
                                rememberSymbolPainter(MiuixIcons.Symbol.Delete),
                                contentDescription = tr("删除", "删除"),
                                tint = scheme.onSurfaceVariantSummary,
                            )
                        }
                    },
                    onClick = { onSelectPreset(preset) },
                )
            }
        }
    }
}

@Composable
private fun TileGroupSaveSheet(
    show: Boolean,
    settings: ControlCenterTileGroupSettings,
    editingName: String?,
    onDismiss: () -> Unit,
    onSave: (String) -> Unit,
) {
    var name by remember(show, editingName) { mutableStateOf(editingName.orEmpty()) }
    val trimmed = name.trim()
    val exists = settings.presets.any { it.name == trimmed }
    val updating = exists && trimmed == editingName
    val canSave = trimmed.isNotEmpty() && (updating || (!exists && settings.presets.size < CC_TILE_GROUP_MAX_PRESETS))
    GlassBottomSheet(
        show = show,
        title = if (updating) tr("cc_tile_group_update", "更新组合") else tr("cc_tile_group_save", "保存组合"),
        onDismissRequest = onDismiss,
    ) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            TextField(
                value = name,
                onValueChange = { name = it.take(40) },
                label = tr("cc_tile_group_name", "组合名称"),
                useLabelAsPlaceholder = true,
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            if (exists && !updating) {
                Text(
                    tr("cc_tile_group_name_exists", "已存在同名组合。"),
                    style = MiuixTheme.textStyles.body2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                GlassDialogButton(onDismiss, Modifier.weight(1f)) { Text(tr("取消", "取消")) }
                GlassDialogButton(
                    { onSave(trimmed) },
                    Modifier.weight(1f),
                    enabled = canSave,
                    colors = ButtonDefaults.buttonColorsPrimary(),
                ) {
                    Text(if (updating) tr("cc_tile_group_update", "更新组合") else tr("cc_tile_group_save", "保存组合"))
                }
            }
        }
    }
}

@Composable
private fun SheetRowItem(
    title: String,
    summary: String? = null,
    selected: Boolean = false,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
    onClick: () -> Unit,
) {
    val scheme = MiuixTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(if (selected) scheme.primary.copy(alpha = .14f) else scheme.onSurface.copy(alpha = .05f))
            .clickable(onClick = onClick)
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
private fun SheetPillAction(
    text: String,
    highlighted: Boolean = false,
    onClick: () -> Unit,
) {
    val scheme = MiuixTheme.colorScheme
    Box(
        modifier = Modifier
            .clip(CircleShape)
            .background(if (highlighted) scheme.primary.copy(alpha = .16f) else scheme.onSurface.copy(alpha = .08f))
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
private fun SheetIconChip(
    icon: VariableSymbol,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val scheme = MiuixTheme.colorScheme
    Box(
        modifier = Modifier
            .size(34.dp)
            .clip(CircleShape)
            .background(scheme.onSurface.copy(alpha = if (enabled) .09f else .04f))
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            painter = rememberSymbolPainter(icon),
            contentDescription = null,
            modifier = Modifier.size(16.dp),
            tint = scheme.onSurface.copy(alpha = if (enabled) 1f else .30f),
        )
    }
}
