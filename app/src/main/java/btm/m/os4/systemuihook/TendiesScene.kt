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
    private val docRoots = variant.documents.map { it to archive.parse(it) }
    private val docs = docRoots.map { (path, root) -> Document(path, root, dark) }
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
        require(w in 1..10000 && h in 1..10000 && w.toLong() * h <= 40000000)
        var sample = 1
        if (decoder == null) {
            val maxDim = max(TendiesConverter.WIDTH, TendiesConverter.HEIGHT) * 2
            while (max(w / sample, h / sample) > maxDim && sample < 8) {
                sample *= 2
            }
        }
        val effW = max(1, w / sample)
        val effH = max(1, h / sample)
        decodedPixels += effW.toLong() * effH
        require(decodedPixels <= 96000000)
        decoder?.decode(bytes) ?: requireNotNull(
            BitmapFactory.decodeByteArray(
                bytes,
                0,
                bytes.size,
                BitmapFactory.Options().apply { inSampleSize = sample },
            ),
        )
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
        private val autoreverses = node["autoreverses"] == "1"
        private val start = node.number("beginTime")
        private val timeOffset = node.number("timeOffset")
        private val duration = node.number("duration", 1f).coerceAtLeast(.001f)
        private val speed = node.number("speed", 1f)
        private val vectors: List<List<Float>> = run {
            val fromValues = node.child("values")?.children.orEmpty().mapNotNull { el ->
                el["value"].numbers().takeIf { it.isNotEmpty() }
            }
            if (fromValues.size >= 2) {
                fromValues
            } else {
                val f = (node.child("fromValue")?.get("value") ?: node["fromValue"]).numbers()
                val t = (node.child("toValue")?.get("value") ?: node["toValue"]).numbers()
                if (f.isNotEmpty() && t.isNotEmpty()) listOf(f, t) else fromValues
            }
        }
        private val values: List<Float> = vectors.map { it[0] }
        private val times = node.child("keyTimes")?.children.orEmpty().map { it.number("value") }
        private fun progressAt(time: Float, count: Int): Triple<Int, Float, Float>? {
            if (count < 2) return null
            val fraction = ((time - start).coerceAtLeast(0f) * speed + timeOffset) / duration
            val p = when {
                repeat && autoreverses -> {
                    val cycle = fraction % 2f
                    if (cycle <= 1f) cycle else 2f - cycle
                }
                repeat -> fraction % 1f
                autoreverses -> {
                    val clamped = fraction.coerceIn(0f, 2f)
                    if (clamped <= 1f) clamped else 2f - clamped
                }
                else -> fraction.coerceIn(0f, 1f)
            }
            fun timeAt(i: Int) = if (times.size == count) times[i] else i.toFloat() / (count - 1)
            val i = (1 until count).firstOrNull { timeAt(it) >= p } ?: return Triple(count - 1, 1f, p)
            val t = ((p - timeAt(i - 1)) / (timeAt(i) - timeAt(i - 1)).coerceAtLeast(.0001f)).coerceIn(0f, 1f)
            return Triple(i, t, p)
        }
        fun sample(time: Float): Float? {
            val (i, t, _) = progressAt(time, values.size) ?: return null
            return if (i >= values.size || i == 0) values.last() else mix(values[i - 1], values[i], t)
        }
        fun sampleVector(time: Float): List<Float>? {
            val (i, t, _) = progressAt(time, vectors.size) ?: return null
            val prev = vectors[(i - 1).coerceIn(0, vectors.lastIndex)]
            val curr = vectors[i.coerceIn(0, vectors.lastIndex)]
            val len = min(prev.size, curr.size)
            if (len == 0) return null
            return List(len) { idx -> mix(prev[idx], curr[idx], t) }
        }
    }

    private inner class Layer(val doc: Document, val node: CamlNode) {
        val bounds = node["bounds"].numbers().ifEmpty { listOf(0f,0f,0f,0f) }.also { require(it.size == 4) }
        private val pos = node["position"].numbers().ifEmpty { listOf(0f,0f) }
        private val anchor = node["anchorPoint"].numbers().ifEmpty { listOf(.5f,.5f) }
        private val children = node.child("sublayers")?.children.orEmpty().filter {
            it.tag.endsWith("Layer") && it["hidden"] != "1" && it["name"] != "SCRUB NOISE"
        }.sortedBy { it.number("zPosition") }.map { Layer(doc, it) }
        private val curves: List<Curve> = run {
            val supported = setOf(
                "position", "position.x", "position.y",
                "opacity",
                "bounds", "bounds.size.width", "bounds.size.height",
                "transform.rotation.x", "transform.rotation.y", "transform.rotation.z",
                "transform.scale", "transform.scale.xy", "transform.scale.x", "transform.scale.y",
                "transform.translation.x", "transform.translation.y",
            )
            val collected = mutableListOf<Curve>()
            fun collect(anim: CamlNode) {
                if (anim["enabled"] == "0") return
                if (anim["type"] == "CAAnimationGroup" || anim.tag == "CAAnimationGroup") {
                    anim.child("animations")?.children.orEmpty().forEach(::collect)
                    return
                }
                if (anim["keyPath"] in supported) collected.add(Curve(anim))
            }
            node.child("animations")?.children.orEmpty().forEach(::collect)
            collected
        }
        private val emitter = node.child("emitterCells")?.children?.firstOrNull()
        private val src = (emitter ?: node).child("contents")?.let { contents ->
            contents["src"].takeIf { it.isNotBlank() }
                ?: contents.child("CGImage")?.get("src")?.takeIf { it.isNotBlank() }
                ?: contents.children.firstOrNull { it["src"].isNotBlank() }?.get("src")?.takeIf { it.isNotBlank() }
        }
        val animated: Boolean = emitter != null || curves.any { it.repeat } || children.any { it.animated }
        private val blendMode: BlendMode? = when (node.child("compositingFilter")?.get("filter")) {
            "lightenBlendMode" -> BlendMode.LIGHTEN
            "screenBlendMode" -> BlendMode.SCREEN
            "plusL" -> BlendMode.PLUS
            "multiplyBlendMode" -> BlendMode.MULTIPLY
            "overlayBlendMode" -> BlendMode.OVERLAY
            "colorDodgeBlendMode" -> BlendMode.COLOR_DODGE
            "softLightBlendMode" -> BlendMode.SOFT_LIGHT
            "hardLightBlendMode" -> BlendMode.HARD_LIGHT
            else -> null
        }
        private val color = (node.child("backgroundColor")?.get("value") ?: node["backgroundColor"]).numbers()
        private val stateColors = doc.states.map { st ->
            st[node["id"] to "backgroundColor"]?.numbers()?.takeIf { it.size >= 3 }
        }
        private val transforms = doc.states.map { it[node["id"] to "transform"] ?: node["transform"] }
        private val matrices = transforms.map { if (it.startsWith("matrix(")) it.numbers().takeIf { a -> a.size == 16 } else null }
        private val scale = node["transform"].substringAfter("scale(", "").substringBefore(')').numbers()
        private val shift = node["transform"].substringAfter("translate(", "").substringBefore(')').numbers()
        private val angle = node["transform"].substringAfter("rotate(", "").substringBefore(')').numbers().firstOrNull() ?: 0f
        private val isReplicator = node.tag == "CAReplicatorLayer"
        private val instanceCount = if (isReplicator) node.number("instanceCount", 1f).toInt().coerceIn(1, 64) else 1
        private val instanceDelay = if (isReplicator) node.number("instanceDelay", 0f) else 0f
        private val instanceRotateDeg = if (isReplicator) {
            node["instanceTransform"].substringAfter("rotate(", "").substringBefore(')').numbers().firstOrNull() ?: 0f
        } else 0f
        private val instanceTranslate = if (isReplicator) {
            node["instanceTransform"].substringAfter("translate(", "").substringBefore(')').numbers()
        } else emptyList()
        private val instanceScale = if (isReplicator) {
            node["instanceTransform"].substringAfter("scale(", "").substringBefore(')').numbers()
        } else emptyList()

        fun draw(c: Canvas, state: Float, time: Float, parentAlpha: Float, root: Boolean = false) {
            val a = if (state < 1) 0 else 1
            val t = state - a
            fun value(key: String, default: Float = 0f): Float {
                curves.firstOrNull { it.key == key }?.sample(time)?.let { return it }
                when (key) {
                    "position.x" -> curves.firstOrNull { it.key == "position" }?.sampleVector(time)?.getOrNull(0)?.let { return it }
                    "position.y" -> curves.firstOrNull { it.key == "position" }?.sampleVector(time)?.getOrNull(1)?.let { return it }
                    "bounds.size.width" -> curves.firstOrNull { it.key == "bounds" }?.sampleVector(time)?.getOrNull(2)?.let { return it }
                    "bounds.size.height" -> curves.firstOrNull { it.key == "bounds" }?.sampleVector(time)?.getOrNull(3)?.let { return it }
                }
                fun at(i: Int): Float {
                    doc.states[i][node["id"] to key]?.toFloatOrNull()?.takeIf { it.isFinite() }?.let { return it }
                    when (key) {
                        "position.x" -> doc.states[i][node["id"] to "position"]?.numbers()?.getOrNull(0)?.let { return it }
                        "position.y" -> doc.states[i][node["id"] to "position"]?.numbers()?.getOrNull(1)?.let { return it }
                        "bounds.size.width" -> doc.states[i][node["id"] to "bounds"]?.numbers()?.getOrNull(2)?.let { return it }
                        "bounds.size.height" -> doc.states[i][node["id"] to "bounds"]?.numbers()?.getOrNull(3)?.let { return it }
                    }
                    return default
                }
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
                val rotX = value("transform.rotation.x", 0f)
                val rotY = value("transform.rotation.y", 0f)
                val cosX = cos(rotX).let { if (abs(it) < 0.05f) 0.05f else it }
                val cosY = cos(rotY).let { if (abs(it) < 0.05f) 0.05f else it }
                val factor = value("transform.scale.xy", value("transform.scale", 1f))
                val factorX = value("transform.scale.x", 1f)
                val factorY = value("transform.scale.y", 1f)
                c.scale(
                    factor * factorX * (scale.firstOrNull() ?: 1f) * cosY,
                    factor * factorY * (scale.getOrNull(1) ?: scale.firstOrNull() ?: 1f) * cosX,
                )
                c.translate(-anchor[0]*w, -anchor[1]*h)
            }
            if (node["masksToBounds"] == "1") c.clipRect(0f,0f,w,h)
            val baseColor = color.takeIf { it.size >= 3 }
            val cA = stateColors[a] ?: baseColor
            val cB = stateColors[a + 1] ?: baseColor
            if (cA != null && cB != null) {
                val opacity = node.child("backgroundColor")?.number("opacity", 1f) ?: 1f
                val r = mix(cA[0], cB[0], t).coerceIn(0f, 1f)
                val g = mix(cA[1], cB[1], t).coerceIn(0f, 1f)
                val b = mix(cA[2], cB[2], t).coerceIn(0f, 1f)
                val aCh = mix(cA.getOrElse(3) { opacity }, cB.getOrElse(3) { opacity }, t).coerceIn(0f, 1f)
                paint.color = Color.argb((alpha * aCh).coerceIn(0f, 1f), r, g, b)
                c.drawRect(0f, 0f, w, h, paint)
            }
            if (src != null && w > 0 && h > 0) {
                val bmp = image(archive.asset(doc.path, src))
                paint.alpha = (alpha * 255).roundToInt()
                if (blendMode != null) paint.blendMode = blendMode
                val saved = c.save()
                if (doc.up) c.scale(1f,-1f,0f,h/2)
                c.drawBitmap(bmp,null,RectF(0f,0f,w,h),paint)
                c.restoreToCount(saved)
                paint.blendMode = null
            }
            c.translate(-bounds[0],-bounds[1])
            val childTime = if (node["speed"] == "0") value("timeOffset", node.number("timeOffset")) else time
            if (isReplicator && instanceCount > 1) {
                val cx = anchor[0] * w
                val cy = anchor[1] * h
                val tx = instanceTranslate.getOrNull(0) ?: 0f
                val ty = instanceTranslate.getOrNull(1) ?: 0f
                val sx = instanceScale.getOrNull(0) ?: 1f
                val sy = instanceScale.getOrNull(1) ?: sx
                repeat(instanceCount) { idx ->
                    val instSave = c.save()
                    if (tx != 0f || ty != 0f) c.translate(tx * idx, ty * idx)
                    if (instanceRotateDeg != 0f || sx != 1f || sy != 1f) {
                        c.translate(cx, cy)
                        if (instanceRotateDeg != 0f) c.rotate(instanceRotateDeg * idx)
                        if (sx != 1f || sy != 1f) c.scale(sx.pow(idx), sy.pow(idx))
                        c.translate(-cx, -cy)
                    }
                    val instTime = (childTime - idx * instanceDelay).let { if (it < 0f) 0f else it }
                    children.forEach { it.draw(c, state, instTime, alpha) }
                    c.restoreToCount(instSave)
                }
            } else {
                children.forEach { it.draw(c, state, childTime, alpha) }
            }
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


    /**
     * Scans parsed CAML animation nodes for repeating loop durations (ignoring < 1.0s UI
     * transitions and doubling autoreversing periods), then picks a clean loop length capped
     * at 30s with adaptive FPS to keep MP4 I-frame bundles within safe size limits.
     */
    fun detectLoopSpec(): PersonaTrack.LoopSpec {
        val periods = mutableListOf<Float>()
        fun walk(node: CamlNode) {
            if (node.tag.contains("Animation")) {
                val dur = node.number("duration", 0f)
                val rep = node["repeatCount"].lowercase()
                val isRepeating = rep == "inf" || rep == "huge" || (rep.toFloatOrNull() ?: 0f) >= 2f
                if (dur >= 1.0f && isRepeating) {
                    val autoRev = node["autoreverses"].equals("true", ignoreCase = true) ||
                        node["autoreverses"] == "1"
                    val effective = if (autoRev) dur * 2f else dur
                    if (effective in 1.0f..300f) periods.add(effective)
                }
            }
            node.children.forEach(::walk)
        }
        docRoots.forEach { (_, root) -> walk(root) }
        val targetSec = when {
            periods.isEmpty() -> PersonaTrack.IDLE_SECONDS_LONG
            periods.any { it <= 30f } -> {
                val under30 = periods.filter { it <= 30f }
                val longest = under30.maxOrNull() ?: 12f
                longest.roundToInt().coerceIn(3, 30)
            }
            else -> 30
        }
        val fps = when {
            targetSec <= 6 -> 16
            targetSec <= 12 -> 12
            targetSec <= 24 -> 10
            else -> 8
        }
        return PersonaTrack.LoopSpec(frames = targetSec * fps, fps = fps)
    }

    override fun close() { cache.values.forEach { it.recycle() }; cache.clear() }
}
