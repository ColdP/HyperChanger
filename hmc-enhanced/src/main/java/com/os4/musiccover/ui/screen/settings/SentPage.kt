// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 Lewewe (HyperMusicCover-Enhanced, https://github.com/Lewewe/HyperMusicCover-Enhanced)
package com.os4.musiccover.ui.screen.settings

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.media.MediaMetadataRetriever
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.os4.musiccover.R
import com.os4.musiccover.SentReports
import com.os4.musiccover.ui.component.GlassTextButton
import kotlinx.coroutines.CancellationException
import com.os4.musiccover.ui.component.GlassPanel
import com.os4.musiccover.ui.util.LocalPopupBackdrop
import com.os4.musiccover.ui.util.PageScaffold
import java.io.File
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.glass.GlassDialog
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Close1
import top.yukonga.miuix.kmp.icon.symbol.Ok
import top.yukonga.miuix.kmp.icon.symbol.Refresh
import top.yukonga.miuix.kmp.icon.symbol.Send
import top.yukonga.miuix.kmp.symbol.toImageVector
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.theme.LocalDismissState
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** An attachment as it was sent: the photo, a video's first frame, or its name if neither can be read. */
@Composable
private fun SentMedia(file: File, name: String) {
    val bitmap by produceState<Bitmap?>(null, file) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
                    decoder.setTargetSampleSize(maxOf(1, info.size.width / 1080))
                }
            }.getOrElse {
                runCatching {
                    MediaMetadataRetriever().use { video -> video.setDataSource(file.path); video.frameAtTime }
                }.getOrNull()
            }
        }
    }
    val shown = bitmap
    if (shown == null) Text(name, Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        color = MiuixTheme.colorScheme.onSurface)
    else Image(shown.asImageBitmap(), contentDescription = name,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)
            .heightIn(max = 360.dp).clip(RoundedCornerShape(12.dp)),
        contentScale = ContentScale.Fit)
}

@Composable
fun SentPageContent(onBack: () -> Unit, isBlurEnabled: Boolean) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    var items by remember { mutableStateOf(SentReports.list(context)) }
    var expanded by remember { mutableStateOf<String?>(null) }
    var deleting by remember { mutableStateOf<SentReports.Item?>(null) }
    var removing by remember { mutableStateOf(false) }
    // Settled ones too: a reply can come after the verdict.
    if (items.isNotEmpty() && !removing) LaunchedEffect(lifecycle, items) {
        lifecycle.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            var offset = 0
            var retry = 2_000L
            while (true) {
                val batch = items.drop(offset).take(100)
                try {
                    val started = android.os.SystemClock.elapsedRealtime()
                    val updated = SentReports.sync(context, batch)
                    if (updated != items) {
                        items = updated
                        break
                    }
                    offset = if (offset + batch.size >= items.size) 0 else offset + batch.size
                    retry = 2_000L
                    // Older relays return unchanged data immediately.
                    delay(if (android.os.SystemClock.elapsedRealtime() - started < 1_000L) 15_000L else 500L)
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (_: Exception) {
                    delay(retry)
                    retry = (retry * 2).coerceAtMost(60_000L)
                }
            }
        }
    }

    PageScaffold(title = stringResource(R.string.sent_title), isBlurEnabled = isBlurEnabled, onBack = onBack,
        actions = {
            deleting?.let { item ->
                val kind = stringResource(if (item.request) R.string.sent_request else R.string.sent_report)
                val label = if (item.n > 0) "$kind #${item.n}" else kind
                var open by remember(item.id) { mutableStateOf(true) }
                GlassDialog(backdrop = LocalPopupBackdrop.current, show = open,
                    title = stringResource(R.string.sent_delete_title, label),
                    summary = stringResource(R.string.sent_delete_summary),
                    onDismissRequest = { open = false }, onDismissFinished = { deleting = null }) {
                    val dismiss = LocalDismissState.current
                    Row(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        GlassTextButton(modifier = Modifier.weight(1f), text = stringResource(android.R.string.cancel),
                            onClick = { dismiss?.invoke() })
                        GlassTextButton(modifier = Modifier.weight(1f), text = stringResource(R.string.sent_delete),
                            onClick = {
                                if (!removing && open) {
                                    removing = true
                                    dismiss?.invoke()
                                    scope.launch {
                                        try {
                                            if (SentReports.delete(context, item)) items = SentReports.list(context)
                                            else Toast.makeText(context, R.string.sent_delete_failed, Toast.LENGTH_SHORT).show()
                                        } finally { removing = false }
                                    }
                                }
                            })
                    }
                }
            }
        }) {
        if (items.isEmpty()) item {
            GlassPanel(Modifier.padding(horizontal = 12.dp).padding(top = 12.dp)) {
                BasicComponent(summary = stringResource(R.string.sent_empty))
            }
        }
        items(items.size, key = { items[it].id }) { index ->
            val item = items[index]
            val kind = stringResource(if (item.request) R.string.sent_request else R.string.sent_report)
            val state = stringResource(when (item.state) {
                "ok" -> R.string.sent_state_ok
                "no" -> R.string.sent_state_no
                "again" -> R.string.sent_state_again
                else -> R.string.sent_state_waiting
            })
            val time = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(item.time))
            GlassPanel(Modifier.padding(horizontal = 12.dp).padding(top = 12.dp)) {
                ArrowPreference(
                    title = if (item.n > 0) "$kind #${item.n}" else kind,
                    summary = "$state · $time" +
                        if (item.replies.isEmpty()) "" else " · " + stringResource(R.string.sent_replied),
                    startAction = {
                        val (icon, tint) = when (item.state) {
                            "ok" -> MiuixIcons.Symbol.Ok to Color(0xFF34C759)
                            "no" -> MiuixIcons.Symbol.Close1 to Color(0xFFFF453A)
                            "again" -> MiuixIcons.Symbol.Refresh to Color(0xFFFF9F0A)
                            else -> MiuixIcons.Symbol.Send to MiuixTheme.colorScheme.onSurfaceVariantSummary
                        }
                        // The state is in the summary's words too, so the icon needs none of its own.
                        Icon(icon.toImageVector(), contentDescription = null, tint = tint,
                            modifier = Modifier.padding(end = 4.dp).size(24.dp))
                    },
                    onClick = { expanded = item.id.takeIf { it != expanded } },
                )
                if (expanded == item.id) {
                    Text(listOfNotNull(
                        item.reason.ifEmpty { null },
                        item.name.ifEmpty { null }?.let { stringResource(R.string.sent_from, it) },
                        item.contact.ifEmpty { null }?.let { stringResource(R.string.sent_contact, it) },
                    ).joinToString("\n\n"), Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                        color = MiuixTheme.colorScheme.onSurface)
                    if (item.replies.isNotEmpty()) Text(
                        stringResource(R.string.sent_reply, item.replies.joinToString("\n\n")),
                        Modifier.padding(horizontal = 16.dp, vertical = 8.dp), color = MiuixTheme.colorScheme.primary)
                    item.media.forEachIndexed { i, name -> SentMedia(SentReports.media(context, item, i), name) }
                    if (!item.request) ArrowPreference(
                        title = stringResource(R.string.sent_log),
                        onClick = {
                            // The copy the share sheet may read: the provider only hands out cache/logs.
                            val file = File(context.cacheDir, "logs").apply { mkdirs() }.resolve("HyperMusicCover_log.txt")
                            if (runCatching { SentReports.log(context, item).copyTo(file, overwrite = true) }.isSuccess) {
                                val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
                                context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain")
                                    .putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), null))
                            }
                        },
                    )
                    ArrowPreference(title = stringResource(R.string.sent_delete), enabled = !removing,
                        onClick = { deleting = item })
                }
            }
        }
    }
}
