// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.os4.systemuihook

import android.app.AlertDialog
import android.app.TimePickerDialog
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.unit.Density
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import btm.m.liquidglass.AppColorMode
import btm.m.liquidglass.LabelMode
import btm.m.liquidglass.NavigationStyle
import btm.m.liquidglass.hook.CustomNavigation
import btm.m.liquidglass.hook.HostTab
import com.kyant.backdrop.backdrops.rememberCanvasBackdrop
import kotlinx.coroutines.delay
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Checkbox
import top.yukonga.miuix.kmp.basic.ColorPalette
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.InputField
import top.yukonga.miuix.kmp.basic.SearchBar
import top.yukonga.miuix.kmp.basic.PullToRefresh
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.basic.rememberPullToRefreshState
import top.yukonga.miuix.kmp.blur.Backdrop
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.HomeScreen
import top.yukonga.miuix.kmp.icon.symbol.More
import top.yukonga.miuix.kmp.icon.symbol.Settings
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import top.yukonga.miuix.kmp.symbol.toImageVector
import top.yukonga.miuix.kmp.theme.MiuixTheme

private enum class InterfacePreview {
    MESSAGE, INPUT, SELECTION, COLOR, SHEET, SCROLLING_SHEET, ANDROID_ALERT, TIME
}

@Composable
internal fun InterfaceElementsPage(back: () -> Unit) {
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    var preview by rememberSaveable { mutableStateOf<InterfacePreview?>(null) }
    var filter by rememberSaveable { mutableStateOf("") }
    var editing by rememberSaveable { mutableStateOf(false) }
    var title by rememberSaveable { mutableStateOf("") }
    var message by rememberSaveable { mutableStateOf("") }
    var confirm by rememberSaveable { mutableStateOf("") }
    var cancel by rememberSaveable { mutableStateOf("") }
    var refreshing by remember { mutableStateOf(false) }
    var input by rememberSaveable { mutableStateOf("") }
    var time by rememberSaveable { mutableIntStateOf(9 * 60) }
    val defaultTitle = tr("interfaceMessageDialog", "提示弹窗")
    val defaultMessage = tr("interfaceDialogSample", "这是一条示例消息。")
    val defaultConfirm = tr("确定", "确定")
    val defaultCancel = tr("取消", "取消")
    val dialogTitle = title.ifBlank { defaultTitle }
    val dialogMessage = message.ifBlank { defaultMessage }
    val confirmLabel = confirm.ifBlank { defaultConfirm }
    val cancelLabel = cancel.ifBlank { defaultCancel }
    val dismiss = { preview = null }
    val showToast = {
        Toast.makeText(context, tr("interfaceToastSample", "预览操作已触发"), Toast.LENGTH_SHORT).show()
    }

    fun open(sample: InterfacePreview) {
        focus.clearFocus()
        preview = sample
    }

    LaunchedEffect(refreshing) {
        if (refreshing) {
            delay(800)
            refreshing = false
        }
    }

    val groups = listOf(
        listOf(
            tr("interfaceOverlays", "弹窗与浮层"), tr("interfaceEditDialog", "自定义弹窗内容"),
            defaultTitle, tr("interfaceInputDialog", "输入弹窗"), tr("interfaceSelectionDialog", "多选弹窗"),
            tr("选择颜色", "选择颜色"), tr("interfaceBottomSheet", "底部面板"),
            tr("interfaceScrollingSheet", "渐进模糊底部面板"), tr("interfaceAndroidAlert", "系统提示弹窗"),
            tr("interfaceTimePicker", "时间选择器"), tr("interfaceToast", "Toast 提示"), tr("interfaceRefresh", "下拉刷新"),
        ),
        listOf(
            tr("interfacePreferences", "偏好项"), tr("interfaceArrow", "箭头偏好项"),
            tr("interfaceSwitch", "开关"), tr("interfaceDropdown", "下拉菜单"), tr("interfaceSlider", "滑块"),
            tr("interfaceCheckbox", "复选框"), tr("interfaceDisabled", "禁用状态"),
        ),
        listOf(
            tr("interfaceInputs", "输入与搜索"), tr("interfaceTextField", "文本输入框"),
            tr("interfaceMiuixSearch", "MIUIX 搜索框"), tr("interfaceSearchBox", "胶囊搜索框"),
        ),
        listOf(
            tr("interfaceButtons", "按钮"), tr("interfaceButton", "普通按钮"),
            tr("interfacePrimaryButton", "主按钮"), tr("interfaceTextButton", "文字按钮"),
            tr("interfaceIconButton", "图标按钮"), tr("interfaceGlassButton", "玻璃按钮"),
        ),
        listOf(tr("interfaceNavigation", "导航与分段切换"), tr("navigation_style", "底部导航栏样式")),
    )
    val query = filter.trim()
    val visibleGroups = groups.map { labels -> labels.any { it.contains(query, ignoreCase = true) } }

    AppPage(
        title = tr("interfaceElements", "界面元素"),
        onBack = back,
        floatingToolbar = {
            NavigationAppSearchField(
                query = filter,
                onQueryChange = { filter = it },
                hint = tr("interfaceFilter", "搜索界面元素"),
            )
        },
        actions = {
            GlassToolbarIconButton(
                icon = MiuixIcons.Symbol.More,
                description = defaultTitle,
                onClick = { open(InterfacePreview.MESSAGE) },
            )
        },
        overlay = {
            InterfacePreviewDialogs(
                preview = preview,
                title = dialogTitle,
                message = dialogMessage,
                confirm = confirmLabel,
                cancel = cancelLabel,
                input = input,
                onInputChange = { input = it },
                time = time,
                onTimeChange = { time = it },
                onDismiss = dismiss,
            )
        },
    ) { padding, scroll ->
        val listPadding = PaddingValues(
            top = padding.calculateTopPadding(),
            bottom = maxOf(
                padding.calculateBottomPadding(),
                WindowInsets.ime.asPaddingValues().calculateBottomPadding(),
            ),
        )
        PullToRefresh(
            isRefreshing = refreshing,
            onRefresh = { refreshing = true },
            modifier = Modifier.fillMaxSize(),
            pullToRefreshState = rememberPullToRefreshState(refreshThreshold = NAVIGATION_REFRESH_THRESHOLD),
        ) {
            // A list backdrop can include these same controls when it records the page.
            CompositionLocalProvider(LocalToolbarBackdrop provides null, LocalMiuixBackdrop provides null) {
                AppList(listPadding, scroll) {
                    if (visibleGroups[0]) item("overlays") {
                        Group(tr("interfaceOverlays", "弹窗与浮层")) {
                            InterfaceArrowPreference(
                                title = tr("interfaceEditDialog", "自定义弹窗内容"),
                                summary = tr("interfaceEditDialogHint", "修改标题、正文和按钮文案"),
                                onClick = {
                                    focus.clearFocus()
                                    editing = !editing
                                },
                            )
                            if (editing) {
                                Column(
                                    Modifier.fillMaxWidth().padding(16.dp),
                                    verticalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    InterfacePreviewField(tr("interfaceDialogTitle", "弹窗标题"), title, { title = it }, defaultTitle)
                                    InterfacePreviewField(tr("interfaceDialogMessage", "弹窗正文"), message, { message = it }, defaultMessage, singleLine = false)
                                    InterfacePreviewField(tr("interfaceConfirmLabel", "确定按钮文案"), confirm, { confirm = it }, defaultConfirm)
                                    InterfacePreviewField(tr("interfaceCancelLabel", "取消按钮文案"), cancel, { cancel = it }, defaultCancel)
                                    TextButton(
                                        text = tr("重置", "重置"),
                                        onClick = {
                                            title = ""
                                            message = ""
                                            confirm = ""
                                            cancel = ""
                                        },
                                    )
                                }
                            }
                            InterfaceArrowPreference(title = defaultTitle, onClick = { open(InterfacePreview.MESSAGE) })
                            InterfaceArrowPreference(
                                title = tr("interfaceInputDialog", "输入弹窗"),
                                summary = input.takeIf { it.isNotBlank() },
                                onClick = { open(InterfacePreview.INPUT) },
                            )
                            InterfaceArrowPreference(title = tr("interfaceSelectionDialog", "多选弹窗"), onClick = { open(InterfacePreview.SELECTION) })
                            InterfaceArrowPreference(title = tr("选择颜色", "选择颜色"), onClick = { open(InterfacePreview.COLOR) })
                            InterfaceArrowPreference(title = tr("interfaceBottomSheet", "底部面板"), onClick = { open(InterfacePreview.SHEET) })
                            InterfaceArrowPreference(title = tr("interfaceScrollingSheet", "渐进模糊底部面板"), onClick = { open(InterfacePreview.SCROLLING_SHEET) })
                            InterfaceArrowPreference(title = tr("interfaceAndroidAlert", "系统提示弹窗"), onClick = { open(InterfacePreview.ANDROID_ALERT) })
                            InterfaceArrowPreference(
                                title = tr("interfaceTimePicker", "时间选择器"),
                                summary = interfacePreviewTime(time),
                                onClick = { open(InterfacePreview.TIME) },
                            )
                            InterfaceArrowPreference(title = tr("interfaceToast", "Toast 提示"), onClick = showToast)
                            InterfaceArrowPreference(title = tr("interfaceRefresh", "下拉刷新"), onClick = { refreshing = true })
                        }
                    }
                    if (visibleGroups[1]) item("preferences") { InterfacePreferenceSamples { open(InterfacePreview.MESSAGE) } }
                    if (visibleGroups[2]) item("inputs") { InterfaceInputSamples() }
                    if (visibleGroups[3]) item("buttons") {
                        Group(tr("interfaceButtons", "按钮")) {
                            Row(
                                Modifier.fillMaxWidth().padding(16.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Button(onClick = showToast, modifier = Modifier.weight(1f)) {
                                    Text(tr("interfaceButton", "普通按钮"))
                                }
                                Button(
                                    onClick = showToast,
                                    modifier = Modifier.weight(1f),
                                    colors = ButtonDefaults.buttonColorsPrimary(),
                                ) { Text(tr("interfacePrimaryButton", "主按钮")) }
                            }
                            Row(
                                Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                TextButton(text = tr("interfaceTextButton", "文字按钮"), onClick = showToast)
                                IconButton(onClick = showToast) {
                                    Icon(rememberSymbolPainter(MiuixIcons.Symbol.More), tr("interfaceIconButton", "图标按钮"))
                                }
                                GlassActionButton(onClick = showToast) {
                                    Icon(rememberSymbolPainter(MiuixIcons.Symbol.More), tr("interfaceGlassButton", "玻璃按钮"))
                                }
                            }
                        }
                    }
                    if (visibleGroups[4]) item("navigation") { InterfaceNavigationSamples() }
                    if (visibleGroups.none { it }) item("empty") {
                        Text(tr("interfaceNoResults", "没有匹配的选项"), modifier = Modifier.padding(16.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun InterfacePreferenceSamples(openDialog: () -> Unit) {
    var checked by rememberSaveable { mutableStateOf(true) }
    var selected by rememberSaveable { mutableIntStateOf(0) }
    var value by rememberSaveable { mutableFloatStateOf(50f) }
    var included by rememberSaveable { mutableStateOf(false) }
    Group(tr("interfacePreferences", "偏好项")) {
        InterfaceArrowPreference(
            title = tr("interfaceArrow", "箭头偏好项"),
            onClick = openDialog,
        )
        InterfaceSwitchPreference(
            title = tr("interfaceSwitch", "开关"),
            checked = checked,
            onCheckedChange = { checked = it },
        )
        OverlayDropdownPreference(
            title = tr("interfaceDropdown", "下拉菜单"),
            items = interfacePreviewOptions(),
            selectedIndex = selected,
            onSelectedIndexChange = { selected = it },
        )
        EditableSliderPreference(
            title = tr("interfaceSlider", "滑块"),
            value = value,
            valueText = "${value.toInt()}%",
            valueRange = 0f..100f,
            steps = 99,
            defaultValue = 50f,
            onValueChange = { value = it },
            onValueChangeFinished = {},
        )
        InterfacePreviewCheckbox(tr("interfaceCheckbox", "复选框"), included) { included = !included }
        InterfaceArrowPreference(title = tr("interfaceDisabled", "禁用状态"), enabled = false, onClick = openDialog)
    }
}

@Composable
private fun InterfaceInputSamples() {
    val focus = LocalFocusManager.current
    var text by rememberSaveable { mutableStateOf("") }
    var query by rememberSaveable { mutableStateOf("") }
    val options = interfacePreviewOptions()
    Group(tr("interfaceInputs", "输入与搜索")) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            InterfacePreviewField(tr("interfaceTextField", "文本输入框"), text, { text = it })
            Text(tr("interfaceMiuixSearch", "MIUIX 搜索框"), style = MiuixTheme.textStyles.body2)
            SearchBar(
                modifier = Modifier.fillMaxWidth(),
                insideMargin = DpSize(0.dp, 0.dp),
                inputField = {
                    InputField(
                        query = query,
                        onQueryChange = { query = it },
                        onSearch = { focus.clearFocus() },
                        expanded = false,
                        onExpandedChange = {},
                        label = tr("interfaceSearch", "搜索示例选项"),
                    )
                },
                onExpandedChange = {},
                expanded = false,
            ) {}
            Text(tr("interfaceSearchBox", "胶囊搜索框"), style = MiuixTheme.textStyles.body2)
            CatalogSearchField(query, { query = it }, tr("interfaceSearch", "搜索示例选项"))
            if (query.isNotBlank()) {
                val matches = options.filter { it.contains(query.trim(), ignoreCase = true) }
                if (matches.isEmpty()) Text(tr("interfaceNoResults", "没有匹配的选项"))
                else matches.forEach { Text(it) }
            }
        }
    }
}

@Composable
private fun InterfaceNavigationSamples() {
    var segment by rememberSaveable { mutableIntStateOf(0) }
    var style by rememberSaveable { mutableStateOf(NavigationStyle.HYPER_OS_FLOATING) }
    val selected = rememberSaveable { mutableIntStateOf(0) }
    val styles = NavigationStyle.entries
    val view = LocalView.current
    val options = interfacePreviewOptions()
    val labels = listOf(tr("tab_home", "首页"), tr("tab_settings", "设置"))
    val icons = remember { listOf(MiuixIcons.Symbol.HomeScreen.toImageVector(), MiuixIcons.Symbol.Settings.toImageVector()) }
    val surface = MiuixTheme.colorScheme.surfaceContainer
    val backdrop = rememberCanvasBackdrop { drawRect(surface) }
    val miuixBackdrop = remember(surface) { PreviewColorBackdrop(surface) }
    Group(tr("interfaceNavigation", "导航与分段切换")) {
        SoftGlassHeaderTabs(options, segment) { segment = it }
        OverlayDropdownPreference(
            title = tr("navigation_style", "底部导航栏样式"),
            items = styles.map { tr(it.displayName, it.displayName) },
            selectedIndex = styles.indexOf(style),
            onSelectedIndexChange = { style = styles[it] },
        )
        Box(Modifier.fillMaxWidth().height(108.dp)) {
            CustomNavigation(
                sourceView = view,
                tabs = labels.mapIndexed { index, label -> HostTab(label, "interface.$index") { selected.intValue = index } },
                selectedIndex = selected,
                blurRadius = if (style == NavigationStyle.LIQUID_GLASS) 3 else 18,
                labelMode = LabelMode.DEFAULT_VALUE,
                navigationStyle = style.preferenceValue,
                advancedMaterial = true,
                colorMode = AppColorMode.DEFAULT_VALUE,
                adaptiveFloatingWidth = true,
                adaptiveLiquidWidth = true,
                applyNavigationBarInsets = false,
                onHostPreDraw = {},
                backdropOverride = backdrop,
                miuixBackdropOverride = miuixBackdrop,
                tabImageVector = { icons[it] },
            )
        }
    }
}

private class PreviewColorBackdrop(private val color: Color) : Backdrop {
    override val isCoordinatesDependent = false

    override fun DrawScope.drawBackdrop(
        density: Density,
        coordinates: LayoutCoordinates?,
        layerBlock: (GraphicsLayerScope.() -> Unit)?,
        downscaleFactor: Float,
    ) {
        drawRect(color)
    }
}

@Composable
internal fun CatalogSearchField(
    query: String,
    onQueryChange: (String) -> Unit,
    hint: String,
    modifier: Modifier = Modifier,
) {
    NavigationAppSearchField(
        query = query,
        onQueryChange = onQueryChange,
        hint = hint,
        modifier = modifier.fillMaxWidth().background(MiuixTheme.colorScheme.surfaceContainer, RoundedCornerShape(50)),
        floating = false,
        drawSurface = false,
    )
}

@Composable
private fun InterfacePreviewDialogs(
    preview: InterfacePreview?,
    title: String,
    message: String,
    confirm: String,
    cancel: String,
    input: String,
    onInputChange: (String) -> Unit,
    time: Int,
    onTimeChange: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val paletteDefault = MiuixTheme.colorScheme.primary.toArgb()
    val options = interfacePreviewOptions()
    var draftInput by rememberSaveable { mutableStateOf(input) }
    var draftSelection by rememberSaveable { mutableIntStateOf(1) }
    var draftColor by rememberSaveable { mutableIntStateOf(paletteDefault) }
    val messageOnly = preview == InterfacePreview.MESSAGE

    WindowDialog(
        show = messageOnly,
        title = title,
        summary = message,
        onDismissRequest = onDismiss,
    ) {
        Box(Modifier.fillMaxWidth().padding(top = 12.dp)) {
            InterfaceDialogActions(confirm, cancel, onDismiss, onDismiss)
        }
    }
    AppInputSheet(
        show = preview == InterfacePreview.INPUT,
        title = tr("interfaceInputDialog", "输入弹窗"),
        onDismissRequest = onDismiss,
        onDismissFinished = { draftInput = input },
        onConfirm = {
            onInputChange(draftInput)
            onDismiss()
        },
        confirmLabel = confirm,
    ) {
        MochiFormField(
            value = draftInput,
            onValueChange = { draftInput = it },
            label = tr("interfaceTextField", "文本输入框"),
            singleLine = true,
        )
    }
    AppMochiSheet(
        show = preview == InterfacePreview.SELECTION,
        onDismissRequest = onDismiss,
    ) {
        AppMochiSheetHeader(
            title = tr("interfaceSelectionDialog", "多选弹窗"),
            onClose = onDismiss,
            onConfirm = onDismiss,
            confirmLabel = confirm,
        )
        AppMochiSheetContent {
            AppSheetListCard {
                options.forEachIndexed { index, label ->
                    val checked = (draftSelection and (1 shl index)) != 0
                    MochiSheetListRow(
                        title = label,
                        checked = checked,
                        onClick = { draftSelection = draftSelection xor (1 shl index) },
                    )
                }
            }
        }
    }
    AppMochiSheet(
        show = preview == InterfacePreview.COLOR,
        onDismissRequest = onDismiss,
    ) {
        AppMochiSheetHeader(
            title = tr("选择颜色", "选择颜色"),
            onClose = onDismiss,
            onConfirm = onDismiss,
            confirmLabel = confirm,
        )
        AppMochiSheetContent {
            ColorPalette(
                color = Color(draftColor),
                onColorChanged = { draftColor = it.toArgb() },
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
    AppActionSheet(
        show = preview == InterfacePreview.SHEET,
        title = title,
        summary = message,
        onDismissRequest = onDismiss,
        showCloseButton = true,
    ) {
        AppSheetListCard {
            MochiSheetListRow(title = confirm, onClick = onDismiss)
        }
    }
    GlassProgressiveBlurBottomSheet(
        show = preview == InterfacePreview.SCROLLING_SHEET,
        title = tr("interfaceScrollingSheet", "渐进模糊底部面板"),
        maxHeight = 360.dp,
        onDismissRequest = onDismiss,
    ) { contentPadding ->
        val rows = listOf(
            tr("interfacePreferences", "偏好项"),
            tr("interfaceArrow", "箭头偏好项"),
            tr("interfaceSwitch", "开关"),
            tr("interfaceDropdown", "下拉菜单"),
            tr("interfaceSlider", "滑块"),
            tr("interfaceCheckbox", "复选框"),
            tr("interfaceInputs", "输入与搜索"),
            tr("interfaceButtons", "按钮"),
            tr("interfaceNavigation", "导航与分段切换"),
        )
        LazyColumn(Modifier.fillMaxSize(), contentPadding = contentPadding) {
            items(rows) { BasicComponent(title = it) }
        }
    }
    if (preview == InterfacePreview.ANDROID_ALERT || preview == InterfacePreview.TIME) {
        DisposableEffect(context, preview) {
            val dialog = if (preview == InterfacePreview.ANDROID_ALERT) {
                AlertDialog.Builder(context)
                    .setTitle(title)
                    .setMessage(message)
                    .setPositiveButton(confirm, null)
                    .setNegativeButton(cancel, null)
                    .create()
            } else {
                TimePickerDialog(context, { _, hour, minute -> onTimeChange(hour * 60 + minute) }, time / 60, time % 60, true)
            }
            dialog.setOnDismissListener { onDismiss() }
            dialog.show()
            onDispose {
                dialog.setOnDismissListener(null)
                dialog.dismiss()
            }
        }
    }
}

@Composable
private fun InterfaceMessageContent(title: String, message: String, confirm: String, cancel: String, dismiss: () -> Unit) {
    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(title, style = MiuixTheme.textStyles.title3)
        Text(message, style = MiuixTheme.textStyles.body1)
        InterfaceDialogActions(confirm, cancel, dismiss, dismiss)
    }
}

@Composable
private fun InterfaceDialogActions(confirm: String, cancel: String, onCancel: () -> Unit, onConfirm: () -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        GlassDialogButton(onCancel, Modifier.weight(1f)) { Text(cancel) }
        GlassDialogButton(onConfirm, Modifier.weight(1f), colors = ButtonDefaults.buttonColorsPrimary()) { Text(confirm) }
    }
}

@Composable
private fun InterfacePreviewField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String = label,
    singleLine: Boolean = true,
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label, style = MiuixTheme.textStyles.body2)
        TextField(
            value = value,
            onValueChange = onValueChange,
            label = placeholder,
            useLabelAsPlaceholder = true,
            singleLine = singleLine,
            maxLines = if (singleLine) 1 else 4,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun InterfacePreviewCheckbox(label: String, checked: Boolean, toggle: () -> Unit) {
    BasicComponent(
        title = label,
        onClick = toggle,
        endActions = {
            Checkbox(state = if (checked) ToggleableState.On else ToggleableState.Off, onClick = toggle)
        },
    )
}

private fun interfacePreviewOptions() = listOf(
    tr("跟随系统", "跟随系统"),
    tr("浅色", "浅色"),
    tr("深色", "深色"),
)

private fun interfacePreviewTime(minutes: Int): String =
    String.format(java.util.Locale.getDefault(), "%02d:%02d", minutes / 60, minutes % 60)
