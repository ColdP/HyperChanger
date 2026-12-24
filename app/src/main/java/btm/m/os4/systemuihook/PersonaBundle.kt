// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 btm_m
package btm.m.os4.systemuihook

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.ParcelFileDescriptor
import java.io.Closeable
import java.io.DataInputStream
import java.io.File
import java.io.FileInputStream
import java.io.OutputStream

/** A playable preview followed by one MP4 free box. Its footer indexes the fixed v1 parts.
 * No path names from an imported file are used for extraction. */
internal class PersonaBundle private constructor(private val input: FileInputStream) : Closeable {
    companion object {
        const val TYPE = "persona3-v1"
        private val marker = "HyperChanger:P3R:v1:bundle".toByteArray()
        const val SCENE_TYPE = "tendies-v2"
        val sceneMarker = "HyperChanger:Scene:v2:bundle".toByteArray()
        val sceneParts = listOf("preview.mp4", "lock.jpg", "home.jpg", "aod.jpg", "foreground.png", "linkage.mp4")
        private val legacyNames = listOf("preview.mp4", "lock.jpg", "home.jpg", "aod.jpg", "background.png",
            "paper.png", "swipe.png", "crest.png", "flash.png", "linkage.mp4")

        fun open(file: File) = open(file.inputStream())
        fun open(input: FileInputStream): PersonaBundle = try {
            PersonaBundle(input)
        } catch (e: Throwable) {
            input.close()
            throw e
        }

        fun recognizes(file: File): Boolean = runCatching {
            open(file).use { true }
        }.getOrDefault(false)

        fun type(file: File) = open(file).use { if (it.legacy) TYPE else SCENE_TYPE }

        private fun DataInputStream.readMarker(expected: ByteArray): Boolean =
            ByteArray(expected.size).also { readFully(it) }.contentEquals(expected)
    }

    private val data = DataInputStream(input)
    private val parts: Map<String, Pair<Long, Int>>

    val id: String
    val legacy: Boolean get() = id == PersonaTrack.LEGACY

    init {
        val size = input.channel.size()
        require(size in 100..(96L * 1024 * 1024))
        input.channel.position(size - marker.size)
        val v1 = data.readMarker(marker)
        val names = if (v1) legacyNames else sceneParts
        val tag = if (v1) marker else sceneMarker
        val footer = size - tag.size - 4L * names.size - if (v1) 0 else 33
        if (!v1) {
            input.channel.position(size - tag.size)
            require(data.readMarker(tag))
        }
        require(footer > 8 && size <= (if (v1) 64L else 96L) * 1024 * 1024)
        input.channel.position(footer)
        var offset = 0L
        parts = names.associateWith { name ->
            val length = data.readInt()
            val max = if (name == "linkage.mp4") (if (v1) 48 else 72) else 8
            require(length in 32..max * 1024 * 1024)
            val start = offset
            offset += length
            if (name == "preview.mp4") offset += 8
            start to length
        }
        id = if (v1) PersonaTrack.LEGACY else String(ByteArray(33).also { data.readFully(it) }, Charsets.US_ASCII)
        require((v1 || PersonaTrack.idPattern.matches(id)) && offset == footer && data.readMarker(tag))
        val previewSize = length("preview.mp4").toLong()
        input.channel.position(previewSize)
        require(data.readInt().toLong() == size - previewSize && data.readInt() == 0x66726565)
        for (kind in listOf("preview", "linkage")) {
            val (start, length) = parts.getValue("$kind.mp4")
            val tail = PersonaTrack.marker(id, kind)
            require(length >= tail.size)
            input.channel.position(start + length - tail.size)
            require(data.readMarker(tail))
        }
    }

    fun bindTrack(retriever: android.media.MediaMetadataRetriever) {
        val (start, length) = parts.getValue("linkage.mp4")
        retriever.setDataSource(input.fd, start, length.toLong())
    }

    fun length(name: String) = parts.getValue(name).second

    fun copy(name: String, out: OutputStream) {
        val (start, length) = parts.getValue(name)
        input.channel.position(start)
        val buffer = ByteArray(65536)
        var remaining = length
        while (remaining > 0) {
            val n = minOf(buffer.size, remaining)
            data.readFully(buffer, 0, n)
            out.write(buffer, 0, n)
            remaining -= n
        }
    }

    fun hasForeground(): Boolean {
        if (PersonaTrack.isPersona(id)) return false
        val mask = bitmap("foreground.png", 16)
        try {
            val pixels = IntArray(mask.width * mask.height)
            mask.getPixels(pixels, 0, mask.width, 0, 0, mask.width, mask.height)
            return pixels.any { it ushr 24 >= 32 } && pixels.any { it ushr 24 < 32 }
        } finally { mask.recycle() }
    }

    fun bitmap(name: String): Bitmap = bitmap(name, 1)

    fun bitmap(name: String, sample: Int): Bitmap {
        val (start, length) = parts.getValue(name)
        input.channel.position(start)
        val bytes = ByteArray(length).also { data.readFully(it) }
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, length, options)
        require(options.outWidth in 1..8192 && options.outHeight in 1..8192 &&
            options.outWidth.toLong() * options.outHeight <= 16000000L)
        options.inJustDecodeBounds = false
        options.inSampleSize = sample
        return requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, length, options))
    }

    override fun close() = input.close()
}

internal const val PERSONA_CATALOG = "hc_p3r_catalog"
internal fun personaRemoteFile(hash: String) = "hc_p3r_$hash.mp4"

internal class PersonaSource(private val module: HyperSystemUiModule, val hash: String, val id: String) {
    fun open() = PersonaBundle.open(ParcelFileDescriptor.AutoCloseInputStream(module.openRemoteFile(personaRemoteFile(hash))))
        .also { if (it.id != id) { it.close(); error("Scene identity mismatch") } }

    companion object {
        fun all(module: HyperSystemUiModule, settings: DynamicWallpaperPortSettings? = null): List<PersonaSource> {
            if (settings?.enabled == false) return emptyList()
            return runCatching {
                ParcelFileDescriptor.AutoCloseInputStream(module.openRemoteFile(PERSONA_CATALOG)).bufferedReader().useLines { lines ->
                    lines.mapNotNull { line ->
                        val hash = line.substringBefore(' ')
                        val rest = line.substringAfter(' ', "")
                        val key = rest.substringBefore(' ')
                        val id = if (PersonaTrack.idPattern.matches(key)) key else PersonaTrack.LEGACY
                        val entry = if (id == PersonaTrack.LEGACY) rest else rest.substringAfter(' ')
                        if (!hash.matches(Regex("[0-9a-f]{64}")) || ':' !in entry ||
                            settings?.isEntryImportEnabled(entry.substringBefore(':'), entry) == false) null
                        else PersonaSource(module, hash, id)
                    }.distinctBy { it.id }.toList()
                }
            }.getOrDefault(emptyList())
        }
        fun find(module: HyperSystemUiModule, id: String = PersonaTrack.LEGACY) =
            all(module).firstOrNull { it.id == id }
    }
}
