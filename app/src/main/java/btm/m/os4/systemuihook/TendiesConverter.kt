// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.os4.systemuihook

import android.graphics.Bitmap
import android.graphics.Canvas
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

internal object TendiesConverter {
    const val WIDTH = 864
    const val HEIGHT = 1872

    fun convert(context: android.content.Context, archive: TendiesArchive, variant: TendiesArchive.Variant, dark: Boolean,
                work: File, target: File, cover: File, embedSource: File? = null, variantIndex: Int = 0,
                progress: (Int, Int) -> Unit): String {
        val frame = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(frame)
            val encoder = TendiesEncoder(frame)
            TendiesScene(context, archive, variant, dark).use { scene ->
                val id = scene.mode + UUID.randomUUID().toString().replace("-", "")
                val lock = PersonaTrack.lock(id)
                val home = PersonaTrack.home(id)
                val loopSpec = scene.detectLoopSpec()
                val idleFrames = loopSpec.frames
                val idleFps = loopSpec.fps
                val count = when (scene.mode) {
                    "p" -> PersonaTrack.COUNT
                    "b" -> home + 1 + idleFrames * 2
                    else -> home + 1
                }
                fun save(name: String, state: Float, foreground: Boolean = false) {
                    scene.render(canvas, state, 0f, foreground)
                    File(work, name).outputStream().buffered().use {
                        check(frame.compress(if (foreground) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG, 95, it))
                    }
                }
                save("lock.jpg", 1f)
                save("home.jpg", 2f)
                save("aod.jpg", 0f)
                save("foreground.png", 1f, true)
                File(work, "lock.jpg").copyTo(cover)
                val preview = File(work, "preview.mp4")
                val linkage = File(work, "linkage.mp4")
                val previewCount = when (scene.mode) { "b" -> idleFrames; "p" -> 16; else -> 4 }
                val previewFps = when (scene.mode) { "b" -> idleFps; "p" -> 16; else -> 4 }
                encoder.encode(preview, previewCount, previewFps, false) { i ->
                    if (i == 0 || previewCount > 4) scene.render(canvas, 1f, i / previewFps.toFloat())
                }
                encoder.encode(linkage, count, 30, true) { i ->
                    if (i % 4 == 0 || i == count - 1) progress(i+1, count)
                    when {
                        i <= lock -> scene.render(canvas, i.toFloat()/lock, i / 30f)
                        i <= home -> scene.render(canvas, 1f + (i-lock).toFloat()/(home-lock), i / 30f)
                        scene.mode == "b" -> scene.render(
                            canvas,
                            if (i < home + 1 + idleFrames) 1f else 2f,
                            ((i - home - 1) % idleFrames) / idleFps.toFloat(),
                        )
                        i <= home + 6 -> scene.render(canvas, 1f, (i-home)/48f)
                        else -> scene.render(canvas, 2f, (i-home-7)/15f)
                    }
                }
                appendMarker(preview, PersonaTrack.marker(id, "preview"))
                if (embedSource != null && embedSource.isFile && scene.mode == "b") {
                    TendiesLivePayload.appendToLinkageMp4(linkage, embedSource, variantIndex)
                }
                if (scene.mode == "b") PersonaTrack.appendLoopSpec(linkage, loopSpec)
                appendMarker(linkage, PersonaTrack.marker(id, "linkage"))
                val parts = PersonaBundle.sceneParts.map { File(work, it) }
                val bytes = parts.drop(1).sumOf { it.length() } + 8 + parts.size * 4 + id.length + PersonaBundle.sceneMarker.size
                require(bytes < 192L * 1024 * 1024)
                DataOutputStream(target.outputStream().buffered()).use { out ->
                    preview.inputStream().use { it.copyTo(out) }
                    out.writeInt(bytes.toInt())
                    out.writeBytes("free")
                    parts.drop(1).forEach { part -> part.inputStream().use { it.copyTo(out) } }
                    parts.forEach { out.writeInt(it.length().toInt()) }
                    out.writeBytes(id)
                    out.write(PersonaBundle.sceneMarker)
                }
                PersonaBundle.open(target).use { check(it.id == id) }
                return id
            }
        } finally { frame.recycle() }
    }

    private fun appendMarker(file: File, marker: ByteArray) {
        DataOutputStream(FileOutputStream(file,true)).use {
            it.writeInt(marker.size + 8)
            it.writeBytes("free")
            it.write(marker)
        }
    }
}
