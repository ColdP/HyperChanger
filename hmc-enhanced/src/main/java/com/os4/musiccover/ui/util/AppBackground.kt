// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 Lewewe (HyperMusicCover-Enhanced, https://github.com/Lewewe/HyperMusicCover-Enhanced)
package com.os4.musiccover.ui.util

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import com.os4.musiccover.MediaFlowArtwork
import java.io.File
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * The picture the user put behind the app's own pages: a copy of theirs in the app's files, with how
 * blurred and how dark they want it.
 */
object AppBackground {
    const val DIM = 30
    const val CARDS_NORMAL = 0
    const val CARDS_SOFT = 1
    const val CARDS_FROSTED = 2
    const val CARDS_LIQUID = 3
    private var loaded = false
    private var sharp: Bitmap? = null

    /** The picture as the page shows it. */
    var picture by mutableStateOf<ImageBitmap?>(null)
        private set

    /** The same, blurred hard: what a card shows of it, as frosted glass would. */
    var frosted by mutableStateOf<ImageBitmap?>(null)
        private set
    /** Blurred only a little: what soft glass lets through. */
    var soft by mutableStateOf<ImageBitmap?>(null)
        private set
    var blur by mutableStateOf(0)
        private set
    var dim by mutableStateOf(DIM)
        private set

    /** How every card looks, one of the CARDS_ constants. */
    var cards by mutableStateOf(CARDS_FROSTED)
        private set

    private fun prefs(context: Context) = context.getSharedPreferences("app_background", Context.MODE_PRIVATE)

    private fun file(context: Context) = File(context.filesDir, "app_background")

    fun load(context: Context) {
        if (loaded) return
        loaded = true
        blur = prefs(context).getInt("blur", 0)
        dim = prefs(context).getInt("dim", DIM)
        cards = prefs(context).getInt("cards", CARDS_FROSTED)
        sharp = decode(file(context))
        render()
    }

    fun setBlur(context: Context, percent: Int) {
        if (percent == blur) return
        blur = percent
        prefs(context).edit().putInt("blur", percent).apply()
        render()
    }

    fun setDim(context: Context, percent: Int) {
        dim = percent
        prefs(context).edit().putInt("dim", percent).apply()
    }

    fun setCards(context: Context, style: Int) {
        cards = style
        prefs(context).edit().putInt("cards", style).apply()
    }

    private fun render() {
        val source = sharp
        // Blurred copies are small and drawn scaled up: cheap enough to redo while the slider moves.
        val page = source?.let { if (blur == 0) it else soften(it, 480 - blur * 3, 1 + blur / 12) }
        picture = page?.asImageBitmap()
        soft = page?.let { soften(it, 300, 3).asImageBitmap() }
        frosted = page?.let { soften(it, 120, 6).asImageBitmap() }
    }

    private fun soften(source: Bitmap, width: Int, radius: Int): Bitmap {
        val height = max(1, width * source.height / source.width)
        val small = Bitmap.createScaledBitmap(source, width, height, true)
        var pixels = IntArray(width * height).also { small.getPixels(it, 0, width, 0, 0, width, height) }
        // Twice over: one box blur alone leaves square edges.
        repeat(2) { pixels = MediaFlowArtwork.boxBlur(pixels, width, height, radius) }
        return Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
    }

    /** False when [uri] is not a picture Android can read; the old background stays. */
    suspend fun set(context: Context, uri: Uri): Boolean {
        val bitmap = withContext(Dispatchers.IO) {
            runCatching {
                val next = File(context.filesDir, "app_background.new")
                context.contentResolver.openInputStream(uri)!!.use { input -> next.outputStream().use(input::copyTo) }
                decode(next)?.takeIf { next.renameTo(file(context)) }
            }.getOrNull()
        } ?: return false
        sharp = bitmap
        render()
        return true
    }

    fun clear(context: Context) {
        file(context).delete()
        sharp = null
        render()
    }

    // No wider than a screen needs, so a huge photo does not sit in memory at full size.
    private fun decode(file: File): Bitmap? = if (!file.exists()) null else runCatching {
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
            decoder.setTargetSampleSize(max(1, minOf(info.size.width, info.size.height) / 1200))
            // Read back pixel by pixel to blur it, which a hardware bitmap does not allow.
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
    }.getOrNull()
}

@Composable
fun appBackground(): ImageBitmap? {
    AppBackground.load(LocalContext.current)
    return AppBackground.picture
}

/**
 * Draws [picture] where the window has it, not where this element is: it stays still while pages and
 * cards move over it, and every one of them shows its own part of the same picture.
 */
@Composable
fun Modifier.pinnedPicture(picture: ImageBitmap): Modifier {
    var at by remember { mutableStateOf(Offset.Zero) }
    var window by remember { mutableStateOf(IntSize.Zero) }
    val dim = AppBackground.dim / 100f
    // On the light theme the page colour goes over it too, so dark titles stay readable.
    val surface = MiuixTheme.colorScheme.surface
    val veil = if (surface.luminance() > .5f) surface.copy(alpha = .35f) else Color.Transparent
    return onGloballyPositioned {
        at = it.positionInRoot()
        window = it.findRootCoordinates().size
    }.drawBehind {
        if (window.width == 0) return@drawBehind
        clipRect { drawWindowPicture(picture, at, window, dim, veil) }
    }
}

/** The part of [picture], laid over the whole [window], that lies under something placed [at]. */
fun DrawScope.drawWindowPicture(picture: ImageBitmap, at: Offset, window: IntSize, dim: Float, veil: Color) =
    translate(-at.x, -at.y) {
        val scale = max(window.width.toFloat() / picture.width, window.height.toFloat() / picture.height)
        val w = (picture.width * scale).roundToInt()
        val h = (picture.height * scale).roundToInt()
        drawImage(picture, dstOffset = IntOffset((window.width - w) / 2, (window.height - h) / 2),
            dstSize = IntSize(w, h))
        val whole = Size(window.width.toFloat(), window.height.toFloat())
        drawRect(Color.Black.copy(alpha = dim), Offset.Zero, whole)
        drawRect(veil, Offset.Zero, whole)
    }
