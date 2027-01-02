// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.os4.systemuihook

import android.content.Context
import android.content.SharedPreferences
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
internal fun UpdaterRetroPage(back: () -> Unit) = AppPage(
    tr("retroUpdater", "怀旧选项"), back, restartScopes = setOf(ScopeApplication.SETTINGS, ScopeApplication.SYSTEM_UPDATE),
) { padding, scroll ->
    val context = LocalContext.current
    val service by HookApplication.service.collectAsState()
    val prefs = remember(context) { context.getSharedPreferences(REMOTE_PREFERENCE_GROUP, Context.MODE_PRIVATE) }
    val store = remember(context) { UpdaterRetroStore(context) }
    val assets = remember(context) { SystemUpdateUiStore(context) }
    var state by remember(store) { mutableStateOf(store.settings) }
    var ui by remember(assets) { mutableStateOf(assets.settings) }
    LaunchedEffect(service) {
        service?.let { store.syncRemote(it) }
        state = store.settings
    }
    DisposableEffect(prefs) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == KEY_UPDATER_RETRO || key == null) state = store.settings
            if (key == KEY_SYSTEM_UPDATE_UI || key == null) {
                assets.reload()
                ui = assets.settings
            }
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    fun save(next: UpdaterRetroSettings) {
        state = next
        store.save(service, next)
    }

    AppList(padding, scroll, 28) {
        item {
            Card(Modifier.fillMaxWidth(), cornerRadius = 26.dp) {
                InterfaceSwitchPreference(
                    title = tr("retroEnabled", "启用怀旧界面"),
                    summary = tr("retroHint", "优先于自定义界面。请勾选「设置」和「系统更新」作用域，重启这两个应用后生效。"),
                    checked = state.enabled,
                    onCheckedChange = { save(state.copy(enabled = it)) },
                )
            }
        }
        if (state.enabled) {
            item {
                Group(tr("sys_update_ui_group_hero", "头部标识与版本信息")) {
                    RetroPreview(state, ui)
                    OverlayDropdownPreference(
                        title = tr("retroLogo", "标识样式"),
                        items = listOf(tr("retro14", "MIUI 14"), tr("retro13", "MIUI 13"), tr("自定义图片", "自定义图片"), tr("HyperOS", "HyperOS")),
                        selectedIndex = state.style,
                        onSelectedIndexChange = { save(state.copy(style = it)) },
                    )
                    if (state.style == 2) {
                        UpdaterAssetPreferenceGroup(ui, APPEARANCE_SLOT_UPDATER_LOGO, tr("自定义LOGO", "自定义LOGO"), true) {
                            assets.update(service, it)
                            ui = assets.settings
                        }
                        Text(
                            tr("retroShared", "与自定义界面共用图片。未选择图片时使用 MIUI 14 标识。"),
                            modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp),
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            style = MiuixTheme.textStyles.body2,
                        )
                    }
                    PortalSlider(tr("retroSize", "标识大小"), state.size, 72..176, 128, "dp") {
                        save(state.copy(size = it))
                    }
                    if (state.style != RETRO_HYPER_OS) {
                        InterfaceSwitchPreference(
                            title = tr("retroMark", "显示 MIUI 字标"),
                            checked = state.wordmark,
                            onCheckedChange = { save(state.copy(wordmark = it)) },
                        )
                        if (state.wordmark) {
                            PortalSlider(tr("retroGap", "图标与字标间距"), state.gap, 0..48, 28, "dp") {
                                save(state.copy(gap = it))
                            }
                        }
                    }
                    InterfaceSwitchPreference(
                        title = tr("retroDetails", "应用到新版本详情页"),
                        checked = state.details,
                        onCheckedChange = { save(state.copy(details = it)) },
                    )
                }
            }
        }
    }
}

@Composable
private fun RetroPreview(state: UpdaterRetroSettings, ui: SystemUpdateUiSettings) {
    val context = LocalContext.current
    if (state.style == RETRO_HYPER_OS) {
        val dark = isSystemInDarkTheme()
        val image = remember(dark) {
            val width = 840
            val height = (width / HyperOsUpdaterLogo.ASPECT_RATIO).toInt()
            android.graphics.Bitmap.createBitmap(width, height, android.graphics.Bitmap.Config.ARGB_8888).also {
                HyperOsUpdaterLogo.createDrawable(dark).apply {
                    setBounds(0, 0, width, height)
                    draw(android.graphics.Canvas(it))
                }
            }.asImageBitmap()
        }
        Box(Modifier.fillMaxWidth().height(206.dp), contentAlignment = Alignment.Center) {
            Image(image, null, Modifier.width((state.size * 2.1f * .72f).dp).aspectRatio(HyperOsUpdaterLogo.ASPECT_RATIO))
        }
        return
    }
    val slot = ui.effectiveSlot(APPEARANCE_SLOT_UPDATER_LOGO, isSystemInDarkTheme())
    val version = if (state.style == 1) 13 else 14
    val head = remember(version) {
        val id = if (version == 13) R.drawable.updater_retro_head13 else R.drawable.updater_retro_head14
        BitmapFactory.decodeResource(context.resources, id)
    }
    val mark = remember(version) { BitmapFactory.decodeResource(context.resources, retroMarkId(version)) }
    val custom by produceState<android.graphics.Bitmap?>(null, slot, ui.assetVersion(slot), state.style) {
        value = if (state.style == 2 && ui.assetMime(slot).isNotBlank()) withContext(Dispatchers.IO) {
            loadPreviewBitmap(context, Uri.fromFile(appearanceFile(context, slot)))
        } else null
    }
    Column(
        Modifier.fillMaxWidth().height(206.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        (custom ?: head)?.let {
            Image(it.asImageBitmap(), null, Modifier.size((state.size * .72f).dp))
        }
        if (state.wordmark && mark != null) {
            Spacer(Modifier.height((state.gap * .72f).dp))
            Image(mark.asImageBitmap(), null, Modifier.width(92.dp), colorFilter = ColorFilter.tint(MiuixTheme.colorScheme.onSurface))
        }
    }
}
