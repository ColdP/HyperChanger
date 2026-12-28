// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 Lewewe (HyperMusicCover-Enhanced, https://github.com/Lewewe/HyperMusicCover-Enhanced)
package com.os4.musiccover.ui.screen.settings

import android.media.MediaMetadataRetriever
import android.net.Uri
import android.text.format.Formatter
import android.util.Size
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.ui.window.DialogProperties
import android.widget.VideoView
import com.os4.musiccover.LogExport
import com.os4.musiccover.LogSender
import com.os4.musiccover.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Checkbox
import top.yukonga.miuix.kmp.basic.LinearProgressIndicator
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.theme.LocalDismissState
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.glass.GlassDialog
import top.yukonga.miuix.kmp.glass.GlassTextField
import com.os4.musiccover.ui.component.GlassTextButton
import com.os4.musiccover.ui.util.LocalPopupBackdrop

/**
 * Send logs: any photos or videos, what went wrong, and Send. Send waits for a reason or
 * the "no reason" tick, so a report never arrives with nothing to go on. Settings and the home
 * screen shortcut (SendLogsActivity) both open this. With [request] it is the feature
 * request popup: the same boxes, and no log goes with it.
 */
@Composable
fun SendLogsDialog(onDismiss: () -> Unit, request: Boolean = false) {
    val context = LocalContext.current
    val uploading by LogSender.state.collectAsState()
    var waitSeconds by remember { mutableStateOf(LogSender.remaining(context)) }
    LaunchedEffect(uploading == null) {
        waitSeconds = LogSender.remaining(context)
        while (waitSeconds > 0) {
            kotlinx.coroutines.delay(1000L)
            waitSeconds = LogSender.remaining(context)
        }
    }
    var media by remember { mutableStateOf(listOf<Uri>()) }
    var reason by remember { mutableStateOf("") }
    var noReason by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf("") }
    var contact by remember { mutableStateOf("") }
    var preview by remember { mutableStateOf<Uri?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(MAX_PICKS)) { picked ->
        media = (media + picked).distinct().take(MAX_PICKS)
    }
    val size by produceState(0L, media) {
        value = withContext(Dispatchers.IO) { media.sumOf { LogExport.mediaSize(context, it).coerceAtLeast(0L) } }
    }
    val tooBig = size > LogExport.MAX_MEDIA
    var open by remember { mutableStateOf(true) } // false plays the exit animation; the caller drops it after
    GlassDialog(backdrop = LocalPopupBackdrop.current,
        show = open,
        title = stringResource(if (request) R.string.request_feature else R.string.logs_send),
        summary = stringResource(if (request) R.string.request_popup_summary else R.string.logs_send_popup_summary),
        onDismissRequest = { open = false },
        onDismissFinished = onDismiss,
    ) {
        val dismiss = LocalDismissState.current
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
            if (media.isNotEmpty()) {
                Row(Modifier.fillMaxWidth().padding(bottom = 8.dp).horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    media.forEach { uri -> key(uri) { Thumb(uri, onOpen = { preview = uri }, onRemove = { media = media - uri }) } }
                }
            }
            preview?.let { Preview(it, onClose = { preview = null }) }
            GlassTextButton(text = stringResource(R.string.logs_media_add), modifier = Modifier.fillMaxWidth(),
                enabled = media.size < MAX_PICKS,
                onClick = { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)) })
            if (media.isNotEmpty()) {
                Text(text = Formatter.formatShortFileSize(context, size) + " / " +
                        Formatter.formatShortFileSize(context, LogExport.MAX_MEDIA), fontSize = 13.sp,
                    color = if (tooBig) MiuixTheme.colorScheme.error else MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    modifier = Modifier.padding(top = 6.dp))
                if (tooBig) {
                    Text(text = stringResource(R.string.logs_media_too_big), fontSize = 13.sp,
                        color = MiuixTheme.colorScheme.error)
                }
            }
            GlassTextField(
                value = reason,
                onValueChange = { reason = it },
                label = stringResource(if (request) R.string.request_hint else R.string.logs_reason_hint),
                enabled = !noReason, // ticked: greyed out, and what was typed stays out of the report
                minLines = 3,
                maxLines = 6,
                modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
            )
            if (!request) Tick(stringResource(R.string.logs_no_reason), noReason) { noReason = it }
            GlassTextField(
                value = name,
                onValueChange = { name = it },
                label = stringResource(R.string.logs_name_hint),
                singleLine = true,
                modifier = Modifier.fillMaxWidth().padding(top = if (request) 12.dp else 4.dp),
            )
            GlassTextField(
                value = contact,
                onValueChange = { contact = it },
                label = stringResource(R.string.logs_contact_hint),
                singleLine = true,
                modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
            )
            GlassTextButton(
                text = if (waitSeconds > 0) stringResource(R.string.feedback_wait, waitSeconds)
                    else stringResource(R.string.logs_send_action),
                enabled = uploading == null && waitSeconds == 0 && (reason.isNotBlank() || noReason) && !tooBig,
                primary = true,
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                onClick = {
                    LogSender.start(context, if (noReason) "" else reason.trim(), name.trim(), contact.trim(), media, request)
                    dismiss?.invoke()
                },
            )
            GlassTextButton(text = stringResource(android.R.string.cancel), modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                onClick = { dismiss?.invoke() })
        }
    }
}

private const val MAX_PICKS = 10

/**
 * The upload in a popup, since HyperOS keeps an app's own island hidden while that app is open.
 * It closes itself once the report is through; back, a tap outside or Send in background only
 * hide it, and the island carries on once the app is left.
 */
@Composable
fun SendingDialog() {
    val now by LogSender.state.collectAsState()
    var last by remember { mutableStateOf(now) } // what it shows while fading out
    if (now != null && now != last) last = now
    var hidden by remember { mutableStateOf(false) }
    LaunchedEffect(now == null) { if (now == null) hidden = false }
    GlassDialog(backdrop = LocalPopupBackdrop.current,
        show = now != null && !hidden,
        title = stringResource(if (LogSender.request) R.string.request_sending else R.string.logs_sending),
        onDismissRequest = { hidden = true },
    ) {
        val (title, percent) = last ?: return@GlassDialog
        Column(Modifier.fillMaxWidth()) {
        Text(text = title, fontSize = 14.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            modifier = Modifier.padding(bottom = 10.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            LinearProgressIndicator(progress = percent / 100f, modifier = Modifier.weight(1f))
            Spacer(Modifier.width(12.dp))
            Text(text = stringResource(R.string.update_percent, percent), fontSize = 14.sp,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
        }
        GlassTextButton(text = stringResource(R.string.logs_send_background), modifier = Modifier.fillMaxWidth().padding(top = 16.dp),
            onClick = { hidden = true })
        }
    }
}

/** A checkbox and its label, both tappable, with no pressed shade over the row. */
@Composable
private fun Tick(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 10.dp)
        .clickable(remember { MutableInteractionSource() }, indication = null) { onChange(!checked) },
        verticalAlignment = Alignment.CenterVertically) {
        Checkbox(state = ToggleableState(checked), onClick = { onChange(!checked) })
        Text(text = label, modifier = Modifier.padding(start = 10.dp))
    }
}

/** A picked photo full screen, or a video playing on a loop; a tap or back fades it out. */
@Composable
private fun Preview(uri: Uri, onClose: () -> Unit) {
    val context = LocalContext.current
    val video = remember(uri) { context.contentResolver.getType(uri)?.startsWith("video/") == true }
    val bitmap by produceState<ImageBitmap?>(null, uri) {
        if (!video) value = withContext(Dispatchers.IO) {
            runCatching { context.contentResolver.loadThumbnail(uri, Size(2048, 2048), null).asImageBitmap() }.getOrNull()
        }
    }
    val shown = remember { MutableTransitionState(false).apply { targetState = true } }
    if (shown.isIdle && !shown.currentState) SideEffect(onClose) // faded out
    val close = { shown.targetState = false }
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        AnimatedVisibility(shown, enter = fadeIn() + scaleIn(initialScale = 0.92f),
            exit = fadeOut() + scaleOut(targetScale = 0.92f)) {
        Box(Modifier.fillMaxSize().background(Color.Black)
            .clickable(remember { MutableInteractionSource() }, indication = null, onClick = close),
            contentAlignment = Alignment.Center) {
            if (video) {
                AndroidView({ VideoView(it).apply {
                    setVideoURI(uri)
                    setOnPreparedListener { p -> p.isLooping = true; start() }
                } }, Modifier.fillMaxWidth())
            } else {
                bitmap?.let { Image(it, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize()) }
            }
        }
        }
    }
}

/** One picked photo or video, small and at its own aspect ratio; a tap previews it, the x drops it. */
@Composable
private fun Thumb(uri: Uri, onOpen: () -> Unit, onRemove: () -> Unit) {
    val context = LocalContext.current
    val bitmap by produceState<ImageBitmap?>(null, uri) {
        value = withContext(Dispatchers.IO) {
            runCatching { context.contentResolver.loadThumbnail(uri, Size(480, 480), null) }
                .recoverCatching { // a video the provider has no thumbnail for: its first frame
                    MediaMetadataRetriever().use { r -> r.setDataSource(context, uri); r.frameAtTime!! }
                }.getOrNull()?.asImageBitmap()
        }
    }
    val ratio = bitmap?.let { it.width.toFloat() / it.height }?.coerceIn(0.3f, 3f) ?: 1f
    Box(Modifier.height(110.dp).aspectRatio(ratio).clip(RoundedCornerShape(12.dp))
        .background(MiuixTheme.colorScheme.secondaryContainer).clickable(onClick = onOpen)) {
        bitmap?.let { Image(it, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
        Box(Modifier.align(Alignment.TopEnd).padding(5.dp).size(24.dp).clip(CircleShape)
            .background(Color.Black.copy(alpha = 0.55f)).clickable(onClick = onRemove),
            contentAlignment = Alignment.Center) {
            Text(text = "\u2715", fontSize = 12.sp, color = Color.White)
        }
    }
}
