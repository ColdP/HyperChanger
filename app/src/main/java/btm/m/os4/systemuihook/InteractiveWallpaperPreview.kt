// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 btm_m
package btm.m.os4.systemuihook

import android.os.SystemClock
import android.graphics.Bitmap
import android.graphics.Paint
import android.graphics.Color
import android.graphics.Typeface
import android.text.format.DateFormat
import android.graphics.RectF
import android.media.MediaMetadataRetriever
import kotlin.math.roundToInt
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
internal fun InteractiveWallpaperPreview(entry: DynamicWallpaperEntry) {
    val context = LocalContext.current
    val title = entry.displayTitle()
    val motion = remember { PosterMotion() }
    var state by remember { mutableStateOf(PosterState.LOCKED) }
    var scene by remember { mutableStateOf<PersonaWallpaperScene?>(null) }
    var converted by remember { mutableStateOf<Bitmap?>(null) }
    var anchor by remember { mutableIntStateOf(-1) }
    var clockColor by remember { mutableIntStateOf(Color.WHITE) }
    val clockStyle = remember {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
            textAlign = Paint.Align.CENTER
        }
    }
    val paint = remember { Paint(Paint.FILTER_BITMAP_FLAG) }
    val time = remember(context) { DateFormat.getTimeFormat(context).format(java.util.Date()) }
    var failed by remember { mutableStateOf(false) }
    var frame by remember { mutableLongStateOf(0L) }
    fun select(next: PosterState) {
        state = next
        motion.moveTo(next, SystemClock.uptimeMillis())
        frame = SystemClock.uptimeMillis()
    }
    LaunchedEffect(context, entry.videoSource) {
        val file = (entry.videoSource as DynamicWallpaperAssetSource.LocalFile).file
        select(state)
        try {
            withContext(Dispatchers.IO) {
                PersonaBundle.open(file).use { bundle ->
                    if (bundle.legacy) {
                        scene = PersonaWallpaperScene(context, bundle)
                        return@withContext
                    }
                    val id = bundle.id
                    val lock = PersonaTrack.lock(id)
                    val home = PersonaTrack.home(id)
                    MediaMetadataRetriever().use { decoder ->
                        bundle.bindTrack(decoder)
                        var previous = -1
                        while (true) {
                            val index = withContext(Dispatchers.Main) {
                                val now = SystemClock.uptimeMillis()
                                val moving = motion.sample(now)
                                val anchor = (motion.lock * lock + motion.home * home).roundToInt().coerceIn(0, home)
                                if (moving) anchor else PersonaTrack.idle(id, anchor, now)
                            }
                            if (index != previous) {
                                val bitmap = checkNotNull(decoder.getScaledFrameAtTime(index * 1000000L / 30,
                                    MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 432, 936))
                                if (index == lock || previous == -1) {
                                    val brightness = (1..8).map { x ->
                                        Color.luminance(bitmap.getPixel(x * bitmap.width / 9, bitmap.height / 6))
                                    }.average()
                                    clockColor = if (brightness > .57) Color.BLACK else Color.WHITE
                                }
                                anchor = when {
                                    index == 0 -> 0
                                    index == lock || (index > home && index <= home + (if (id.startsWith("p")) 6 else 48)) -> 1
                                    else -> -1
                                }
                                converted = bitmap
                                previous = index
                            }
                            delay(if (index == 0) 90L else 40L)
                        }
                    }
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (_: Exception) { failed = true }
    }
    val height = (LocalConfiguration.current.screenHeightDp * .39f).dp.coerceAtMost(550.dp)
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(14.dp)) {
        LaunchedEffect(scene, state) {
            if (scene == null) return@LaunchedEffect
            while (true) {
                val moving = withFrameMillis {
                    val now = SystemClock.uptimeMillis()
                    val running = motion.sample(now)
                    frame = now
                    running
                }
                if (!moving && state == PosterState.SLEEP) break
                delay(12)
            }
        }
        if (failed) {
            Text(tr("dyn_wp_interactive_failed", "无法加载交互壁纸"))
        } else {
            Canvas(Modifier.height(height).aspectRatio(POSTER_WIDTH / POSTER_HEIGHT)
                .clip(RoundedCornerShape(24.dp)).background(MiuixTheme.colorScheme.surfaceVariant)
                .semantics { contentDescription = title }
                .pointerInput(motion) {
                    var fraction = 0f
                    detectVerticalDragGestures(
                        onDragStart = {
                            if (state == PosterState.SLEEP) select(PosterState.LOCKED)
                            fraction = motion.home
                        },
                        onDragCancel = { select(state) },
                        onDragEnd = { select(if (fraction >= .5f) PosterState.HOME else PosterState.LOCKED) },
                    ) { change, dy ->
                        change.consume()
                        fraction = (fraction - dy / (size.height * .32f)).coerceIn(0f, 1f)
                        motion.seek(fraction)
                        frame = SystemClock.uptimeMillis()
                    }
                }) {
                converted?.let { bitmap ->
                    val canvas = drawContext.canvas.nativeCanvas
                    val rect = RectF(0f, 0f, size.width, size.height)
                    canvas.drawBitmap(bitmap, null, rect, paint)
                    if (anchor == 0) canvas.drawColor(0x99000000.toInt())
                    if (anchor >= 0) {
                        clockStyle.color = if (anchor == 0) Color.WHITE else clockColor
                        clockStyle.textSize = size.width * .32f
                        clockStyle.textSize *= minOf(1f, size.width * .9f / clockStyle.measureText(time))
                        canvas.drawText(time, size.width / 2f, size.height * .225f, clockStyle)
                    }
                }
                scene?.draw(drawContext.canvas.nativeCanvas, motion, frame, size.width, size.height)
            }
        }
        Text(tr("dyn_wp_interactive_hint", "上下滑动预览解锁和回锁，或点选下方状态。"),
            style = MiuixTheme.textStyles.footnote1, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val labels = listOf(tr("dyn_wp_interactive_sleep", "息屏"), tr("dyn_wp_interactive_lock", "锁屏"),
                tr("dyn_wp_interactive_home", "桌面"))
            PosterState.entries.forEach { option ->
                val active = state == option
                val colors = MiuixTheme.colorScheme
                Box(Modifier.weight(1f).clip(RoundedCornerShape(18.dp))
                    .background(if (active) colors.primary else colors.surfaceVariant)
                    .semantics { selected = active }
                    .clickable(role = Role.RadioButton) { select(option) }
                    .padding(vertical = 13.dp), contentAlignment = Alignment.Center) {
                    Text(labels[option.ordinal], color = if (active) colors.onPrimary else colors.onSurface)
                }
            }
        }
    }
}
