// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.os4.systemuihook

import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import kotlin.math.roundToInt

/** The editor and MiWallpaper rename their copies. Keep the same scene ID inside both MP4s. */
internal object PersonaTrack {
    const val LOCK = 48
    const val HOME = 144
    const val COUNT = 332
    const val LEGACY = "p3r"
    const val IDLE_SECONDS_DEFAULT = 3
    const val IDLE_FPS_DEFAULT = 16
    const val IDLE_FRAMES_DEFAULT = 48
    const val IDLE_SECONDS_LONG = 12
    const val IDLE_FPS_LONG = 12
    const val IDLE_FRAMES_LONG = 144

    data class LoopSpec(val frames: Int, val fps: Int) {
        val durationMs: Long get() = (frames.toLong() * 1000L / fps.coerceAtLeast(1)).coerceAtLeast(1000L)
    }

    private val LOOP_MAGIC = "HC:Loop:v1!!".toByteArray(Charsets.US_ASCII) // 12 bytes
    const val LOOP_BOX_SIZE = 28 // 4(len) + 4("free") + 4(frames) + 4(fps) + 12(magic)

    val idPattern = Regex("[stbp][0-9a-f]{32}")
    fun isPersona(id: String) = id == LEGACY || id.startsWith("p")
    fun lock(id: String) = when {
        isPersona(id) -> LOCK
        id.startsWith("s") -> 1
        else -> 16
    }
    fun home(id: String) = if (id.startsWith("s")) 2 else lock(id) * 3
    // Both the native player and the notification shade seek the same lock-to-home segment.
    fun seek(id: String, unlock: Float): Int {
        val start = lock(id)
        return start + ((home(id) - start) * unlock.coerceIn(0f, 1f)).roundToInt()
    }

    fun idle(id: String, anchor: Int, now: Long, idlePerSide: Int = IDLE_FRAMES_DEFAULT): Int {
        val home = home(id)
        if (anchor != home && anchor != lock(id)) return anchor
        if (id.startsWith("b")) {
            val frames = idlePerSide.coerceAtLeast(1)
            val isLong = frames >= IDLE_FRAMES_LONG - 2
            val durationMs = if (isLong) IDLE_SECONDS_LONG * 1000L else frames * 1000L / IDLE_FPS_DEFAULT
            val fps = if (isLong) IDLE_FPS_LONG else IDLE_FPS_DEFAULT
            return home + 1 + (if (anchor == home) frames else 0) +
                ((now % durationMs) * fps / 1000L).toInt().coerceIn(0, frames - 1)
        }
        if (!isPersona(id)) return anchor
        if (anchor == home) return 151 + (now % 12000L * 15 / 1000).toInt()
        val pulse = ((posterPulse(now) - 1f) * 120f).roundToInt().coerceIn(0, 6)
        return if (pulse == 0) anchor else home + pulse
    }

    fun idle(id: String, anchor: Int, now: Long, spec: LoopSpec): Int {
        val home = home(id)
        if (anchor != home && anchor != lock(id)) return anchor
        if (id.startsWith("b")) {
            val frames = spec.frames.coerceAtLeast(1)
            val fps = spec.fps.coerceAtLeast(1)
            val durationMs = spec.durationMs
            return home + 1 + (if (anchor == home) frames else 0) +
                ((now % durationMs) * fps / 1000L).toInt().coerceIn(0, frames - 1)
        }
        return idle(id, anchor, now, spec.frames)
    }

    fun appendLoopSpec(linkageMp4: File, spec: LoopSpec) {
        DataOutputStream(FileOutputStream(linkageMp4, true)).use { out ->
            out.writeInt(LOOP_BOX_SIZE)
            out.writeBytes("free")
            out.writeInt(spec.frames)
            out.writeInt(spec.fps)
            out.write(LOOP_MAGIC)
        }
    }

    fun readLoopSpec(mp4Path: String?, id: String): LoopSpec? {
        if (mp4Path.isNullOrBlank()) return null
        val file = File(mp4Path)
        if (!file.isFile) return null
        return runCatching {
            val markerBoxSize = marker(id, "linkage").size.toLong() + 8L
            RandomAccessFile(file, "r").use { raf ->
                val magicPos = raf.length() - markerBoxSize - LOOP_MAGIC.size
                if (magicPos < 16L) return null
                raf.seek(magicPos)
                val buf = ByteArray(LOOP_MAGIC.size)
                raf.readFully(buf)
                if (!buf.contentEquals(LOOP_MAGIC)) return null
                raf.seek(magicPos - 8L)
                val frames = raf.readInt()
                val fps = raf.readInt()
                if (frames !in 1..2000 || fps !in 1..120) return null
                LoopSpec(frames, fps)
            }
        }.getOrNull()
    }

    fun marker(id: String, kind: String) = (if (id == LEGACY) "HyperChanger:P3R:v1:$kind"
        else "HyperChanger:Scene:v2:$kind:$id").toByteArray()

    // The flag belongs to this editor export. Keep the MP4 free box length and scene ID
    // unchanged so a copied/renamed history file can restore the choice independently.
    data class Selection(val id: String, val depth: Boolean = false)

    private fun depthMarker(id: String, kind: String) = "HyperChanger:Depth:v2:$kind:$id".toByteArray()

    fun markDepth(staged: File, kind: String, id: String) {
        require(!isPersona(id) && selection(staged.path, kind) == Selection(id))
        val tag = depthMarker(id, kind)
        RandomAccessFile(staged, "rw").use { file ->
            file.seek(file.length() - tag.size)
            file.write(tag)
        }
    }

    fun identity(path: String?, kind: String): String? = selection(path, kind)?.id

    fun selection(path: String?, kind: String): Selection? {
        if (path == null || !File(path).isFile) return null
        return runCatching {
            RandomAccessFile(path, "r").use { file ->
                fun tail(n: Int): ByteArray {
                    if (file.length() < n) return byteArrayOf()
                    file.seek(file.length() - n)
                    return ByteArray(n).also { file.readFully(it) }
                }
                val legacy = marker(LEGACY, kind)
                if (tail(legacy.size).contentEquals(legacy)) return Selection(LEGACY)
                val id = String(tail(33), Charsets.US_ASCII)
                if (!idPattern.matches(id)) return null
                val tag = marker(id, kind)
                val actual = tail(tag.size)
                when {
                    actual.contentEquals(tag) -> Selection(id)
                    !isPersona(id) && actual.contentEquals(depthMarker(id, kind)) -> Selection(id, true)
                    else -> null
                }
            }
        }.getOrNull()
    }

    fun matches(path: String?, kind: String) = identity(path, kind) != null
}
