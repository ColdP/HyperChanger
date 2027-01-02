// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.os4.systemuihook

import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.view.Choreographer
import android.view.Surface
import android.view.SurfaceHolder
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import kotlin.math.abs
import kotlin.math.exp

/**
 * Beta real-time 120Hz renderer for .tendies interactive wallpapers.
 *
 * Raw .tendies archive bytes are embedded inside a standard MP4 `free` box right before the
 * trailing PersonaTrack marker box so com.miui.miwallpaper can read them directly from
 * `home_wallpaper_video.mp4` without extra cross-app permissions or SELinux rules.
 */
internal object TendiesLivePayload {
    private val MAGIC = "HC:TendiesLive:v1:TAIL!!".toByteArray(Charsets.US_ASCII) // 24 bytes
    private const val MAX_BYTES = 128L * 1024L * 1024L
    private const val MARKER_BOX_HEADER = 8L

    data class Extracted(val archiveFile: File, val variantIndex: Int)

    /** Appends a standard MP4 `free` box containing the raw .tendies archive, variant index, length, and magic. */
    fun appendToLinkageMp4(linkageMp4: File, sourceTendies: File, variantIndex: Int) {
        val payloadLen = sourceTendies.length()
        if (payloadLen <= 0L || payloadLen > MAX_BYTES) return
        val boxTotalSize = 8L + payloadLen + 4L + 8L + MAGIC.size.toLong()
        if (boxTotalSize > Int.MAX_VALUE) return
        DataOutputStream(FileOutputStream(linkageMp4, true).buffered()).use { out ->
            out.writeInt(boxTotalSize.toInt())
            out.writeBytes("free")
            sourceTendies.inputStream().buffered().use { src ->
                val buf = ByteArray(65536)
                while (true) {
                    val n = src.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                }
            }
            out.writeInt(variantIndex)
            out.writeLong(payloadLen)
            out.write(MAGIC)
        }
    }

    /** Extracts the embedded .tendies payload into `cacheDir` (or reuses the cached file if present). */
    fun extract(mp4Path: String?, id: String, cacheDir: File): Extracted? {
        if (mp4Path.isNullOrBlank()) return null
        val file = File(mp4Path)
        if (!file.isFile) return null
        return runCatching {
            val markerSize = PersonaTrack.marker(id, "linkage").size.toLong() + MARKER_BOX_HEADER
            val loopBoxSkip = if (PersonaTrack.readLoopSpec(mp4Path, id) != null) PersonaTrack.LOOP_BOX_SIZE.toLong() else 0L
            RandomAccessFile(file, "r").use { raf ->
                val len = raf.length()
                val magicPos = len - markerSize - loopBoxSkip - MAGIC.size
                if (magicPos < 16L) return null
                raf.seek(magicPos)
                val magicBuf = ByteArray(MAGIC.size)
                raf.readFully(magicBuf)
                if (!magicBuf.contentEquals(MAGIC)) return null

                raf.seek(magicPos - 12L)
                val variantIndex = raf.readInt()
                val payloadLen = raf.readLong()
                if (payloadLen <= 0L || payloadLen > MAX_BYTES) return null
                val dataStart = magicPos - 12L - payloadLen
                if (dataStart < 8L) return null

                cacheDir.mkdirs()
                val cached = File(cacheDir, "hc_tendies_live_$id.tendies")
                if (!cached.isFile || cached.length() != payloadLen) {
                    // Clean up older live-render cache files to keep disk usage bounded.
                    cacheDir.listFiles()?.forEach { old ->
                        if (old.name.startsWith("hc_tendies_live_") && old.name != cached.name) {
                            old.delete()
                        }
                    }
                    val tmp = File(cacheDir, "hc_tendies_live_${id}.tmp")
                    raf.seek(dataStart)
                    FileOutputStream(tmp).buffered().use { dst ->
                        val buf = ByteArray(65536)
                        var remaining = payloadLen
                        while (remaining > 0L) {
                            val toRead = minOf(buf.size.toLong(), remaining).toInt()
                            val n = raf.read(buf, 0, toRead)
                            if (n < 0) error("Unexpected EOF extracting tendies payload")
                            dst.write(buf, 0, n)
                            remaining -= n
                        }
                    }
                    if (!tmp.renameTo(cached)) {
                        tmp.copyTo(cached, overwrite = true)
                        tmp.delete()
                    }
                }
                Extracted(cached, variantIndex.coerceAtLeast(0))
            }
        }.getOrNull()
    }
}

internal class TendiesLiveRenderer(
    private val context: Context,
    private val extracted: TendiesLivePayload.Extracted,
    private val dark: Boolean,
    private val dbg: (String, Throwable?) -> Unit,
) : Choreographer.FrameCallback {
    private val thread = HandlerThread("HCTendiesLive").apply { start() }
    private val handler = Handler(thread.looper)

    @Volatile private var closed = false
    @Volatile private var visible = false
    @Volatile private var dozing = false
    @Volatile private var holder: SurfaceHolder? = null
    @Volatile private var state = 1f
    @Volatile private var targetState = 1f
    private var velocity = 0f
    @Volatile private var dragging = false
    private var frameRateSurface: Surface? = null

    private var choreographer: Choreographer? = null
    private var archive: TendiesArchive? = null
    private var scene: TendiesScene? = null
    private var startNanos = 0L
    private var lastFrameNanos = 0L
    private var scheduled = false
    private var frameCount = 0L

    init {
        handler.post {
            if (closed) return@post
            choreographer = Choreographer.getInstance()
            runCatching {
                val arc = TendiesArchive(extracted.archiveFile)
                val variants = arc.variants()
                val variant = variants.getOrNull(extracted.variantIndex) ?: variants.first()
                val scn = TendiesScene(context, arc, variant, dark)
                archive = arc
                scene = scn
                startNanos = System.nanoTime()
                lastFrameNanos = startNanos
                dbg("live loaded variant=${variant.name} mode=${scn.mode} dark=$dark", null)
                updateScheduleLocked()
            }.onFailure {
                dbg("live init failed", it)
                close()
            }
        }
    }

    fun attachHolder(newHolder: SurfaceHolder?) {
        if (closed) return
        handler.post {
            if (closed) return@post
            if (newHolder == null || newHolder.surface?.isValid != true) {
                unscheduleLocked()
                holder = null
                frameRateSurface = null
                return@post
            }
            if (holder !== newHolder) {
                holder = newHolder
            }
            if (frameRateSurface !== newHolder.surface) {
                frameRateSurface = null
            }
            applyFrameRateIfReady()
            drawOnce()
            updateScheduleLocked()
        }
    }

    fun detachHolder() {
        if (closed) return
        handler.post {
            if (closed) return@post
            unscheduleLocked()
            holder = null
            frameRateSurface = null
        }
    }

    fun setVisible(value: Boolean) {
        if (closed) return
        handler.post {
            if (closed) return@post
            visible = value
            if (value) {
                lastFrameNanos = System.nanoTime()
                applyFrameRateIfReady()
                if (!scheduled) drawOnce()
            } else if (dozing) {
                // Screen is already hidden; settle silently to sleep anchor for next wake.
                state = 0f
                targetState = 0f
                velocity = 0f
            }
            updateScheduleLocked()
        }
    }

    fun setDozing(value: Boolean) {
        if (closed) return
        handler.post {
            if (closed) return@post
            dozing = value
            if (value) {
                dragging = false
                targetState = 0f
            }
            updateScheduleLocked()
        }
    }

    fun setAnchorState(newTarget: Float) {
        if (closed) return
        handler.post {
            if (closed) return@post
            dragging = false
            targetState = newTarget.coerceIn(0f, 2f)
            updateScheduleLocked()
        }
    }

    fun snapInitialState(value: Float) {
        if (closed || !value.isFinite()) return
        handler.post {
            if (closed) return@post
            val clamped = value.coerceIn(0f, 2f)
            state = clamped
            targetState = clamped
            velocity = 0f
            updateScheduleLocked()
        }
    }

    fun setDragRatio(ratio: Float, duration: Long = 0L) {
        if (closed || !ratio.isFinite()) return
        handler.post {
            if (closed) return@post
            val clamped = ratio.coerceIn(0f, 1f)
            val activeDrag = duration <= 0L && clamped > 0f && clamped < 1f
            dragging = activeDrag
            targetState = 1f + clamped
            if (activeDrag) {
                // Zero-lag direct follow during live touch drag (no spring lag on top of SystemUI).
                state = targetState
                velocity = 0f
            }
            updateScheduleLocked()
        }
    }

    fun close() {
        if (closed) return
        closed = true
        handler.post {
            unscheduleLocked()
            runCatching { scene?.close() }
            runCatching { archive?.close() }
            scene = null
            archive = null
            holder = null
            frameRateSurface = null
            thread.quitSafely()
        }
    }

    private fun applyFrameRateIfReady() {
        val s = holder?.surface ?: return
        if (!s.isValid || s === frameRateSurface) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val maxHz = runCatching {
                val dm = context.getSystemService(android.hardware.display.DisplayManager::class.java)
                val display = dm?.getDisplay(android.view.Display.DEFAULT_DISPLAY)
                display?.supportedModes?.maxOfOrNull { it.refreshRate }
                    ?: display?.refreshRate
                    ?: 120f
            }.getOrDefault(120f).coerceAtLeast(60f)
            runCatching {
                s.setFrameRate(maxHz, Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE)
                frameRateSurface = s
                dbg("live setFrameRate(${maxHz}f) ok", null)
            }.onFailure {
                dbg("live setFrameRate(${maxHz}f) failed", it)
            }
        }
    }

    private fun updateScheduleLocked() {
        val settlingToSleep = dozing && (abs(targetState - state) > 0.001f || abs(velocity) > 0.004f)
        val shouldRun = !closed && visible && (!dozing || settlingToSleep) && scene != null && holder?.surface?.isValid == true
        if (shouldRun && !scheduled) {
            scheduled = true
            choreographer?.postFrameCallback(this)
        } else if (!shouldRun && scheduled) {
            unscheduleLocked()
        }
    }

    private fun unscheduleLocked() {
        if (scheduled) {
            scheduled = false
            choreographer?.removeFrameCallback(this)
        }
    }

    override fun doFrame(frameTimeNanos: Long) {
        scheduled = false
        val settlingToSleep = dozing && (abs(targetState - state) > 0.001f || abs(velocity) > 0.004f)
        if (closed || !visible || (dozing && !settlingToSleep) || scene == null) return
        if (startNanos <= 0L || frameTimeNanos < startNanos) {
            startNanos = frameTimeNanos
        }
        val dt = ((frameTimeNanos - lastFrameNanos).coerceIn(0L, 50_000_000L)) / 1_000_000_000f
        lastFrameNanos = frameTimeNanos
        if (dt > 0f && (abs(targetState - state) > 0.0005f || abs(velocity) > 0.002f)) {
            val omega = when {
                dragging -> 34f // tight, fluid finger tracking (iPhone-like)
                dozing -> 8.5f  // smooth settle into AOD without flashing
                else -> 12f     // silky critically-damped Lock <-> Home spring
            }
            val decay = exp(-omega * dt)
            val delta = state - targetState
            val temp = (velocity + omega * delta) * dt
            velocity = (velocity - omega * temp) * decay
            state = (targetState + (delta + temp) * decay).coerceIn(0f, 2f)
            if (abs(targetState - state) <= 0.0008f && abs(velocity) <= 0.003f) {
                state = targetState
                velocity = 0f
            }
        }
        drawOnce(frameTimeNanos)
        val keepGoing = !dozing || abs(targetState - state) > 0.001f || abs(velocity) > 0.004f
        if (!closed && visible && keepGoing && holder?.surface?.isValid == true) {
            scheduled = true
            choreographer?.postFrameCallback(this)
        }
    }

    private fun drawOnce(nowNanos: Long = System.nanoTime()) {
        val scn = scene ?: return
        val h = holder ?: return
        val s = h.surface ?: return
        if (!s.isValid) return
        val elapsed = ((nowNanos - startNanos).coerceAtLeast(0L)) / 1_000_000_000f
        val canvas = try {
            h.lockHardwareCanvas()
        } catch (_: Throwable) {
            try { h.lockCanvas() } catch (_: Throwable) { null }
        } ?: return
        try {
            scn.render(canvas, state, elapsed, false)
            frameCount++
            if (frameCount == 1L || frameCount % 240L == 0L) {
                dbg("live frame=$frameCount state=$state t=${"%.2f".format(elapsed)}", null)
            }
        } catch (t: Throwable) {
            dbg("live render error", t)
        } finally {
            if (holder === h && s.isValid) {
                runCatching { h.unlockCanvasAndPost(canvas) }
            }
        }
    }
}
