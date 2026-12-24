// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.os4.systemuihook

import android.graphics.*
import kotlin.math.*

private val numberPattern = Regex("""[-+]?(?:\d*\.)?\d+(?:[Ee][-+]?\d+)?""")
private fun String.numbers() = numberPattern.findAll(this).take(20).map { it.value.toFloat().also { f -> require(f.isFinite()) } }.toList()
private fun mix(a: Float, b: Float, t: Float) = a + (b - a) * t

/** State indices follow Sleep → Lock → Home. Core Animation's default coordinate space is y-up. */
internal class TendiesScene(
    context: android.content.Context,
    private val archive: TendiesArchive,
    private val variant: TendiesArchive.Variant,
    dark: Boolean,
) : java.io.Closeable {
    private val heifDecoder by lazy {
        val runtime = OptionalRuntime.heif
        val root = java.io.File(context.noBackupFilesDir, "wallpaper-codecs")
        runtime.install(root)
        runtime.bridge(context, root) as HeifDecoder
    }
    private val cache = mutableMapOf<String, Bitmap>()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val docs = variant.documents.map { Document(it, archive.parse(it), dark) }
    private var decodedPixels = 0L
    private var maskOnly = false
    private val persona = variant.images.any { it.endsWith("/gekkoukan_symbol_full.png") } &&
        variant.images.any { it.endsWith("/Vector 4.png") }
    private val plain = if (docs.isEmpty()) variant.images.filterNot { it.contains("thumbnail", true) } else emptyList()
    private fun floating(path: String) = path.contains("floating", true) || path.contains("foreground", true)
    val mode = when {
        persona -> "p"
        docs.any { it.layer.animated } -> "b"
        docs.any { it.states.distinct().size > 1 } || plain.size > 1 -> "t"
        else -> "s"
    }

    private fun image(path: String): Bitmap = cache.getOrPut(path) {
        val bytes = archive.bytes(path)
        val heif = path.substringAfterLast('.').lowercase() in setOf("heic", "heif", "avif")
        val decoder = if (heif) heifDecoder else null
        val (w, h) = if (decoder != null) {
            val size = decoder.size(bytes)
            size.width to size.height
        } else {
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
            opts.outWidth to opts.outHeight
        }
        require(w in 1..10000 && h in 1..10000 && w.toLong() * h <= 32000000)
        decodedPixels += w.toLong() * h
        require(decodedPixels <= 54000000)
        decoder?.decode(bytes) ?: requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
    }

    fun render(canvas: Canvas, state: Float, seconds: Float, foregroundOnly: Boolean = false) {
        maskOnly = foregroundOnly
        canvas.drawColor(if (foregroundOnly) Color.TRANSPARENT else Color.BLACK, PorterDuff.Mode.SRC)
        if (docs.isEmpty()) {
            val backs = plain.filterNot(::floating)
            fun side(key: String) = backs.firstOrNull { it.substringAfterLast('/').contains(key, true) }
            val lock = side("lock") ?: backs.firstOrNull()
            val end = if (state < 1) side("aod") else side("home")
            if (!foregroundOnly) {
                lock?.let { fill(canvas, image(it), 1f) }
                end?.let { fill(canvas, image(it), abs(state - 1)) }
            }
            plain.firstOrNull(::floating)?.let { fill(canvas, image(it), 1f) }
        } else {
            if (!foregroundOnly) docs.filterNot { floating(it.path) }.forEach { it.draw(canvas, state, seconds) }
            docs.filter { floating(it.path) }.forEach { it.draw(canvas, state, seconds) }
        }
        require(cache.isNotEmpty() || foregroundOnly)
    }

    private fun fill(c: Canvas, bmp: Bitmap, opacity: Float) {
        val scale = max(c.width.toFloat()/bmp.width, c.height.toFloat()/bmp.height)
        val x = (c.width - bmp.width * scale) / 2
        val y = (c.height - bmp.height * scale) / 2
        paint.alpha = (opacity * 255).roundToInt()
        c.drawBitmap(bmp, null, RectF(x, y, c.width - x, c.height - y), paint)
    }

    private inner class Document(val path: String, root: CamlNode, dark: Boolean) {
        val states = root.stateValues(dark)
        val layer = Layer(this, root)
        val up = root["geometryFlipped"] != "1"
        private val phone = Regex("""(\d+)w-(\d+)h@(\d+)x~iphone""").find(path)?.groupValues
        fun draw(c: Canvas, state: Float, seconds: Float) {
            val w = layer.bounds[2]
            val h = layer.bounds[3]
            val scale = if (w == h && phone != null) {
                max(c.width / phone[1].toFloat(), c.height / phone[2].toFloat()) / phone[3].toFloat()
            } else if (w == h) c.height / h else max(c.width / w, c.height / h)
            require(scale.isFinite() && scale > 0)
            val save = c.save()
            c.translate(c.width / 2f, c.height / 2f)
            c.scale(scale, if (up) -scale else scale)
            c.translate(-w/2, -h/2)
            layer.draw(c, state, seconds, 1f, true)
            c.restoreToCount(save)
        }
    }

    private class Curve(node: CamlNode) {
        val key = node["keyPath"]
        val repeat = node["repeatCount"] == "inf"
        private val start = node.number("beginTime")
        private val duration = node.number("duration", 1f).coerceAtLeast(.001f)
        private val speed = node.number("speed", 1f)
        private val values = node.child("values")?.children.orEmpty().map { it.number("value") }
        private val times = node.child("keyTimes")?.children.orEmpty().map { it.number("value") }
        fun sample(time: Float): Float? {
            if (values.size < 2) return null
            val fraction = (time - start).coerceAtLeast(0f) * speed / duration
            val p = if (repeat) fraction % 1f else fraction.coerceIn(0f, 1f)
            fun timeAt(i: Int) = if (times.size == values.size) times[i] else i.toFloat() / values.lastIndex
            val i = (1..values.lastIndex).firstOrNull { timeAt(it) >= p } ?: return values.last()
            val t = ((p - timeAt(i - 1)) / (timeAt(i) - timeAt(i - 1)).coerceAtLeast(.0001f)).coerceIn(0f, 1f)
            return mix(values[i - 1], values[i], t)
        }
    }

    private inner class Layer(val doc: Document, val node: CamlNode) {
        val bounds = node["bounds"].numbers().ifEmpty { listOf(0f,0f,0f,0f) }.also { require(it.size == 4) }
        private val pos = node["position"].numbers().ifEmpty { listOf(0f,0f) }
        private val anchor = node["anchorPoint"].numbers().ifEmpty { listOf(.5f,.5f) }
        private val children = node.child("sublayers")?.children.orEmpty().filter {
            it.tag.endsWith("Layer") && it["hidden"] != "1" && it["name"] != "SCRUB NOISE"
        }.sortedBy { it.number("zPosition") }.map { Layer(doc, it) }
        private val curves = node.child("animations")?.children.orEmpty().filter {
            it["enabled"] != "0" && it["keyPath"] in setOf("position.x","position.y","opacity","transform.rotation.z","transform.scale.xy")
        }.map(::Curve)
        private val emitter = node.child("emitterCells")?.children?.firstOrNull()
        private val src = (emitter ?: node).child("contents")?.get("src")?.takeIf { it.isNotBlank() }
        val animated: Boolean = emitter != null || curves.any { it.repeat } || children.any { it.animated }
        private val lighten = node.child("compositingFilter")?.get("filter") == "lightenBlendMode"
        private val color = (node.child("backgroundColor")?.get("value") ?: node["backgroundColor"]).numbers()
        private val transforms = doc.states.map { it[node["id"] to "transform"] ?: node["transform"] }
        private val matrices = transforms.map { if (it.startsWith("matrix(")) it.numbers().takeIf { a -> a.size == 16 } else null }
        private val scale = node["transform"].substringAfter("scale(", "").substringBefore(')').numbers()
        private val shift = node["transform"].substringAfter("translate(", "").substringBefore(')').numbers()
        private val angle = node["transform"].substringAfter("rotate(", "").substringBefore(')').numbers().firstOrNull() ?: 0f

        fun draw(c: Canvas, state: Float, time: Float, parentAlpha: Float, root: Boolean = false) {
            val a = if (state < 1) 0 else 1
            val t = state - a
            fun value(key: String, default: Float = 0f): Float {
                curves.firstOrNull { it.key == key }?.sample(time)?.let { return it }
                fun at(i: Int) = doc.states[i][node["id"] to key]?.toFloatOrNull()?.takeIf { it.isFinite() } ?: default
                return mix(at(a), at(a + 1), t)
            }
            val alpha = parentAlpha * value("opacity", node.number("opacity", 1f)).coerceIn(0f,1f)
            if (alpha <= 0f) return
            // A moving sprite cannot use the static lock mask without leaving a hole in the clock.
            if (maskOnly && (emitter != null || curves.any { it.repeat })) return
            if (emitter != null && src != null) {
                particles(c, image(archive.asset(doc.path, src)), emitter, time, alpha)
                return
            }
            val w = value("bounds.size.width", bounds[2])
            val h = value("bounds.size.height", bounds[3])
            val save = c.save()
            if (!root) {
                c.translate(value("position.x",pos[0]) + value("transform.translation.x",shift.getOrNull(0) ?: 0f),
                    value("position.y",pos[1]) + value("transform.translation.y",shift.getOrNull(1) ?: 0f))
                val m = matrices[a]
                val n = matrices[a+1]
                if (m != null && n != null) {
                    fun v(i: Int) = mix(m[i], n[i], t)
                    c.concat(Matrix().apply { setValues(floatArrayOf(v(0),v(4),v(12),v(1),v(5),v(13),v(3),v(7),v(15))) })
                }
                c.rotate(value("transform.rotation.z", angle * PI.toFloat()/180f) * 180f / PI.toFloat())
                val factor = value("transform.scale.xy", 1f)
                c.scale(factor * (scale.firstOrNull() ?: 1f), factor * (scale.getOrNull(1) ?: scale.firstOrNull() ?: 1f))
                c.translate(-anchor[0]*w, -anchor[1]*h)
            }
            if (node["masksToBounds"] == "1") c.clipRect(0f,0f,w,h)
            if (color.size >= 3) {
                val opacity = node.child("backgroundColor")?.number("opacity", 1f) ?: 1f
                paint.color = Color.argb(alpha * opacity, color[0], color[1], color[2])
                c.drawRect(0f,0f,w,h,paint)
            }
            if (src != null && w > 0 && h > 0) {
                val bmp = image(archive.asset(doc.path, src))
                paint.alpha = (alpha * 255).roundToInt()
                if (lighten) paint.blendMode = BlendMode.LIGHTEN
                val saved = c.save()
                if (doc.up) c.scale(1f,-1f,0f,h/2)
                c.drawBitmap(bmp,null,RectF(0f,0f,w,h),paint)
                c.restoreToCount(saved)
                paint.blendMode = null
            }
            c.translate(-bounds[0],-bounds[1])
            val childTime = if (node["speed"] == "0") value("timeOffset", node.number("timeOffset")) else time
            children.forEach { it.draw(c, state, childTime, alpha) }
            c.restoreToCount(save)
        }

        // Deterministic looping sprites. Never load scriptObject from a downloaded archive.
        private fun particles(c: Canvas, bmp: Bitmap, cell: CamlNode, time: Float, alpha: Float) {
            val saved = c.save()
            c.setMatrix(null)
            val clouds = cell.number("velocity") == 0f
            val count = if (clouds) 3 else (cell.number("birthRate", 4f)*3).toInt().coerceIn(4,80)
            paint.alpha = (alpha * 255).roundToInt()
            repeat(count) { i ->
                val p = (time/3f + .618034f*i) % 1f
                val q = ((i*37 + i*i*13 + 41) % 101) / 101f
                val size = c.width * (if (clouds) .35f else .085f + (i%5)*.015f)
                val frame = c.save()
                if (clouds) c.translate((1.3f-1.6f*p)*c.width, (.22f + i*.045f)*c.height)
                else {
                    c.translate((q + .1f*sin(p*6.28f))*c.width, (1.2f*p-.1f)*c.height)
                    c.rotate(p*360f*(i%3+1))
                }
                val half = size*.5f
                val height = half*bmp.height/bmp.width
                c.drawBitmap(bmp,null,RectF(-half,-height,half,height),paint)
                c.restoreToCount(frame)
            }
            c.restoreToCount(saved)
        }
    }

    override fun close() { cache.values.forEach { it.recycle() }; cache.clear() }
}
