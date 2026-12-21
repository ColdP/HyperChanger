// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 btm_m
package btm.m.os4.systemuihook

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Text
import btm.m.os4.systemuihook.InterfaceArrowPreference as ArrowPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
internal fun IslandSimulationImagePreference(type: IslandSimulationType, slot: IslandSimulationImageSlot) {
    val context = LocalContext.current
    val store = remember(context, type, slot) { IslandSimulationImageStore(context, type, slot) }
    var saved by remember(store) { mutableStateOf(store.load()) }
    var show by remember(store) { mutableStateOf(false) }
    ArrowPreference(
        title = slot.title(type),
        summary = saved?.name ?: tr("island_sim_image_none", "未导入"),
        onClick = { show = true },
    )
    if (show) IslandSimulationImageDialog(store, saved,
        cover = type == IslandSimulationType.RESERVATION && slot == IslandSimulationImageSlot.PRIMARY,
        onSaved = { saved = it; show = false }, onDismiss = { show = false })
}

@Composable
private fun IslandSimulationImageDialog(
    store: IslandSimulationImageStore,
    saved: IslandSimulationImage?,
    cover: Boolean,
    onSaved: (IslandSimulationImage?) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var draft by remember { mutableStateOf(saved) }
    var busy by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            busy = true
            try {
                draft = withContext(Dispatchers.IO) { store.read(uri) }
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                Toast.makeText(context, tr("island_sim_image_read_failed", "无法读取图片，请选择其他图片"), Toast.LENGTH_SHORT).show()
            } finally {
                busy = false
            }
        }
    }
    AppMochiSheet(show = true, onDismissRequest = { if (!busy) onDismiss() }, dismissEnabled = !busy) {
        AppMochiSheetHeader(
            title = tr("island_sim_image", "超级岛图片"),
            onClose = onDismiss,
            onConfirm = {
                val selected = draft
                scope.launch {
                    busy = true
                    try {
                        withContext(Dispatchers.IO) { store.save(selected) }
                        onSaved(selected)
                    } catch (error: Exception) {
                        if (error is CancellationException) throw error
                        Toast.makeText(context, tr("island_sim_image_save_failed", "图片保存失败，请重试"), Toast.LENGTH_SHORT).show()
                    } finally {
                        busy = false
                    }
                }
            },
            closeEnabled = !busy,
            confirmEnabled = !busy,
            confirmLabel = tr("保存", "保存"),
        )
        AppMochiSheetContent(verticalArrangement = Arrangement.spacedBy(14.dp)) {
            val picture = draft
            Box(
                Modifier.fillMaxWidth()
                    .clip(SmoothRoundedCornerShape(22.dp, smoothing = 0.6f))
                    .background(MiuixTheme.colorScheme.surfaceContainer)
                    .padding(vertical = 20.dp),
                contentAlignment = Alignment.Center,
            ) {
                if (picture == null) {
                    Text(
                        tr("island_sim_image_none", "未导入"),
                        style = MiuixTheme.textStyles.body2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                } else {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Image(
                            bitmap = picture.bitmap.asImageBitmap(),
                            contentDescription = tr("island_sim_image", "超级岛图片"),
                            modifier = Modifier.size(112.dp, if (cover) 144.dp else 112.dp).clip(SmoothRoundedCornerShape(24.dp, smoothing = 0.6f)),
                            contentScale = ContentScale.Crop,
                        )
                        Text(picture.name, style = MiuixTheme.textStyles.body2, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                    }
                }
            }
            AppSheetListCard {
                MochiSheetListRow(
                    title = tr("选择图片", "选择图片"),
                    chevron = true,
                    enabled = !busy,
                    onClick = { picker.launch(arrayOf("image/*")) },
                )
                MochiSheetListRow(
                    title = tr("清除", "清除"),
                    destructive = true,
                    enabled = !busy && draft != null,
                    onClick = { draft = null },
                )
            }
        }
    }
}
