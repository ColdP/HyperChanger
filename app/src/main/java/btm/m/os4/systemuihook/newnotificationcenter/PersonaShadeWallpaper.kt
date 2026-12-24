// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 btm_m
package btm.m.os4.systemuihook.newnotificationcenter

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.media.MediaMetadataRetriever
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.widget.ImageView
import btm.m.os4.systemuihook.PersonaSource
import btm.m.os4.systemuihook.PersonaTrack
import btm.m.os4.systemuihook.PosterClockEffect
import btm.m.os4.systemuihook.WallpaperClockDepth
import java.lang.ref.WeakReference
import java.util.concurrent.Executors
import kotlin.math.roundToInt

/** ShadeLayer owns the full-size lock bitmap. Keep its identity and ImageView crop throughout a pull. */
internal object PersonaShadeWallpaper {
    private class Scene(val source: PersonaSource, base: Bitmap, val home: Bitmap?) {
        val lock = WeakReference(base)
    }

    @Volatile private var scene: Scene? = null
    @Volatile var source: (() -> PersonaSource?)? = null
    var depth: WallpaperClockDepth? = null
    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private var player: Player? = null

    // Called on the host's wallpaper worker. Home doubles as the first frame during decoder startup.
    fun load(): Bitmap? = runCatching {
        val selected = source?.invoke() ?: return null
        selected.open().use { bundle ->
            val base = bundle.bitmap("lock.jpg")
            val home = runCatching { bundle.bitmap("home.jpg", 2) }.getOrNull()
            scene = Scene(selected, base, home)
            base
        }
    }.getOrNull()

    fun matches(view: ImageView): Boolean {
        val bitmap = (view.drawable as? BitmapDrawable)?.bitmap ?: return false
        return !bitmap.isRecycled && bitmap === scene?.lock?.get()
    }

    fun bind(view: ImageView, progress: Float, clock: View?) {
        val selected = scene ?: return pause()
        val base = selected.lock.get() ?: return pause()
        if (player?.drawable !== view.drawable) pause()
        val current = player ?: Player(view, selected, base).also { player = it }
        if (clock != null) depth?.attach(clock, view) else depth?.detach()
        current.update(progress, clock, ShadePresentation.isLowPowerMode())
    }

    fun pause() {
        val current = player ?: return
        player = null
        current.close()
        depth?.detach()
    }

    fun clear() {
        pause()
        scene = null
    }

    private class Frame(view: ImageView, base: Bitmap) : BitmapDrawable(view.resources, base) {
        var image: Bitmap? = null
            set(value) {
                if (field === value) return
                field = value
                invalidateSelf()
            }

        override fun draw(canvas: Canvas) {
            if (bitmap.isRecycled) return
            val current = image ?: return super.draw(canvas)
            canvas.drawBitmap(current, null, bounds, paint)
        }
    }

    private class Player(private val view: ImageView, private val scene: Scene, base: Bitmap) : Runnable {
        val drawable = Frame(view, base)
        private val id = scene.source.id
        private val lock = PersonaTrack.lock(id)
        private val home = PersonaTrack.home(id)
        private val persona = PersonaTrack.isPersona(id)
        private val loop = id.startsWith("b")
        private val width = minOf(base.width, if (loop) 648 else 720)
        private val height = (width.toFloat() * base.height / base.width).roundToInt()
        private var clock: View? = null
        private var effect: PosterClockEffect? = null
        private var wanted = -1
        private var shown = -1
        private var idle = false
        private var decoderRequested = false
        private val releaseIfStill = Runnable { releaseDecoder() }
        // P3R repeats just six flash samples. Retain them only while the shade is visible.
        private val flashes = if (persona) arrayOfNulls<Bitmap>(6) else null
        private var busy = false
        private var failed = false
        @Volatile private var closed = false
        // Accessed only on worker. At most one outstanding frame and one latest target.
        private var decoder: MediaMetadataRetriever? = null

        init { view.setImageDrawable(drawable) }

        fun update(progress: Float, hosted: View?, lowPower: Boolean) {
            if (clock !== hosted) {
                effect?.dispose()
                clock = hosted
                effect = if (persona && hosted != null) runCatching { PosterClockEffect(hosted) }.getOrNull() else null
                if (shown >= 0) syncClock()
            }
            val nextIdle = !lowPower && !failed && progress >= 1f && (persona || loop)
            if (idle && nextIdle) return
            if (idle != nextIdle) {
                idle = nextIdle
                main.removeCallbacks(this)
                if (idle) main.postDelayed(this, 80L)
            }
            request(if (lowPower) lock else PersonaTrack.seek(id, 1f - progress))
            if (lowPower) releaseDecoder()
        }

        override fun run() {
            if (closed || !idle) return
            if (view.drawable !== drawable || !view.isShown || !view.isAttachedToWindow ||
                view.windowVisibility != View.VISIBLE || !ImmersiveShadeController.usesPersonaLock()) {
                pause()
                return
            }
            val now = SystemClock.uptimeMillis()
            request(PersonaTrack.idle(id, lock, now))
            val delay = if (loop) 63L else if (now % 500 >= 250) 500 - now % 500 else 25L
            main.postDelayed(this, delay)
        }

        private fun request(index: Int) {
            wanted = index
            if (shown == index) return
            val flash = flashes?.getOrNull(index - home - 1)
            when {
                flash != null -> show(index, flash)
                index == lock || failed -> show(lock, null)
                index == home -> show(home, scene.home)
                else -> {
                    if (shown < 0) {
                        if (index > (lock + home) / 2) show(home, scene.home) else show(lock, null)
                    }
                    if (!busy) decode(index)
                }
            }
        }

        private fun show(index: Int, image: Bitmap?) {
            shown = index
            drawable.image = image
            syncClock()
        }

        private fun syncClock() {
            val unlock = if (shown > home) 0f else (shown - lock).toFloat() / (home - lock)
            val pulse = if (shown > home) 1f + (shown - home) / 120f else 1f
            effect?.renderShade(view, unlock, pulse)
        }

        private fun decode(index: Int) {
            busy = true
            decoderRequested = true
            main.removeCallbacks(releaseIfStill)
            main.postDelayed(releaseIfStill, 1000L)
            worker.execute {
                if (closed) return@execute
                val result = runCatching {
                    val reader = decoder ?: MediaMetadataRetriever().also { next ->
                        decoder = next
                        scene.source.open().use { it.bindTrack(next) }
                    }
                    val fps = if (id == PersonaTrack.LEGACY) 60 else 30
                    val w = if (persona && index > home) minOf(width, 540) else width
                    reader.getScaledFrameAtTime(index * 1_000_000L / fps,
                        MediaMetadataRetriever.OPTION_CLOSEST_SYNC, w, height * w / width)
                }.getOrNull()
                main.post {
                    busy = false
                    if (closed || view.drawable !== drawable || drawable.bitmap.isRecycled) {
                        result?.recycle()
                        if (!closed) pause()
                    } else if (result == null) {
                        failed = true
                        idle = false
                        main.removeCallbacks(this)
                        releaseDecoder()
                        show(lock, null)
                    } else {
                        // Don't starve a fast swipe by requiring an exact match. Discard a late
                        // frame after a reversal, or when an endpoint has already been drawn.
                        val from = if (shown > home) lock else shown
                        val advancing = wanted != shown && wanted in (lock + 1) until home &&
                            index in (lock + 1) until home && index in minOf(from, wanted)..maxOf(from, wanted)
                        if (wanted == index || advancing || (idle && index > home && wanted > home)) {
                            if (index > home) flashes?.set(index - home - 1, result)
                            show(index, result)
                        } else result.recycle()
                        if (shown != wanted) request(wanted)
                    }
                }
            }
        }

        private fun releaseDecoder() {
            if (!decoderRequested) return
            decoderRequested = false
            main.removeCallbacks(releaseIfStill)
            worker.execute {
                runCatching { decoder?.release() }
                decoder = null
            }
        }

        fun close() {
            closed = true
            main.removeCallbacks(this)
            effect?.dispose()
            drawable.image = null
            if (view.drawable === drawable && !drawable.bitmap.isRecycled) view.setImageBitmap(drawable.bitmap)
            releaseDecoder()
        }
    }
}
