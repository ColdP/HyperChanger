// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 btm_m
package btm.m.os4.systemuihook

import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Locale

/**
 * Wraps emulated Legendary V2 photos (M9 / M10-R) taken on non-Xiaomi-18 devices into the
 * Xiaomi 18 Pro Max (`madrid`) MiContainer XMP + LegendMetaProto$M9Msg tail format expected
 * by Xiaomi's `/aiPhotoCloud/api/legendV2/create` backend.
 *
 * Sets `aisp_sensormode=1`, `aisp_sensortype=1 ("W")`, `aisp_iso=16000`, `aisp_adrcgain=1.0`,
 * and `aisp_motionspeed=25` so the cloud backend takes its `go_backup` main-JPEG processing
 * route rather than requiring a sensor-native MIPI RAW10 buffer.
 */
internal object MediaEditorLegendaryContainer {
    private const val XMP_HEADER = "http://ns.adobe.com/xap/1.0/\u0000"
    private const val PRIMARY_SHA_MAX_BYTES = 3_000_000
    private const val TAIL_SHA_LENGTH = 1000
    private const val DUMMY_RAW_LENGTH = 1024
    private const val LSC_ROWS = 13
    private const val LSC_COLS = 17

    fun wrapForCloudUpload(
        context: Context,
        sourceUri: Uri,
        cameraMode: Int,
        log: (String) -> Unit,
    ): Uri? {
        val legendName = when (cameraMode) {
            2 -> "Legend.M9"
            3 -> "Legend.M10R"
            else -> return null
        }
        val jpegBytes = readUriBytes(context, sourceUri) ?: return null
        if (jpegBytes.size < 4 || (jpegBytes[0].toInt() and 0xFF) != 0xFF || (jpegBytes[1].toInt() and 0xFF) != 0xD8) {
            return null
        }
        // Real Xiaomi 18 Legendary V2 photos already carry a MiContainer directory; leave untouched.
        if (containsAscii(jpegBytes, "http://ns.xiaomi.com/photos/1.0/container/") ||
            containsAscii(jpegBytes, "MiContainer:Directory")
        ) {
            return null
        }

        val sosPos = findSosOffset(jpegBytes)
        if (sosPos < 0) {
            log("LegendV2 wrap skipped: SOS marker not found for $sourceUri")
            return null
        }
        val mainEoiEnd = findMainEoiEnd(jpegBytes, sosPos)
        if (mainEoiEnd <= sosPos) {
            log("LegendV2 wrap skipped: main EOI not found for $sourceUri")
            return null
        }

        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(jpegBytes, 0, mainEoiEnd, bounds)
        val width = bounds.outWidth.coerceAtLeast(1)
        val height = bounds.outHeight.coerceAtLeast(1)
        val orientDeg = parseExifOrientationDegrees(jpegBytes)
        val centerBrightness = computeCenterBrightness(jpegBytes, mainEoiEnd)

        val primaryShaLen = (mainEoiEnd - sosPos).coerceAtMost(PRIMARY_SHA_MAX_BYTES)
        val primarySha = sha256Hex(jpegBytes, sosPos, primaryShaLen)

        val rawBytes = ByteArray(DUMMY_RAW_LENGTH) { 0x80.toByte() }
        val rawSha = sha256Hex(rawBytes, 0, TAIL_SHA_LENGTH)
        val stride = ((width * 10 / 8) + 63) and 63.inv()

        val imgName = sourceUri.lastPathSegment?.substringAfterLast('/')?.ifBlank { "IMG_LEGEND.jpg" }
            ?: "IMG_LEGEND.jpg"
        val metaBytes = buildM9MsgProtobuf(
            imgName = imgName,
            width = width,
            height = height,
            orientDeg = orientDeg,
        )
        val metaShaLen = metaBytes.size.coerceAtMost(TAIL_SHA_LENGTH)
        val metaSha = sha256Hex(metaBytes, 0, metaShaLen)

        val metaOffsetFromEof = metaBytes.size
        val rawOffsetFromEof = rawBytes.size + metaBytes.size
        val miContainerBlock = buildMiContainerDescription(
            legendName = legendName,
            primaryShaLen = primaryShaLen,
            primarySha = primarySha,
            rawLength = rawBytes.size,
            rawOffset = rawOffsetFromEof,
            orientDeg = orientDeg,
            width = width,
            height = height,
            stride = stride,
            rawShaLen = TAIL_SHA_LENGTH,
            rawSha = rawSha,
            metaLength = metaBytes.size,
            metaOffset = metaOffsetFromEof,
            metaShaLen = metaShaLen,
            metaSha = metaSha,
            centerBrightness = centerBrightness,
        )

        val withXmp = injectMiContainerIntoXmp(jpegBytes, miContainerBlock) ?: run {
            log("LegendV2 wrap skipped: XMP injection failed for $sourceUri")
            return null
        }

        val cacheDir = File(context.cacheDir, "legend_clean").apply { if (!exists()) mkdirs() }
        val key = "$sourceUri#$legendName#emulated_v2_gobackup_v1#${jpegBytes.size}"
        val outFile = File(cacheDir, "emulated_${Integer.toHexString(key.hashCode())}.jpg")
        FileOutputStream(outFile).use { fos ->
            fos.write(withXmp)
            fos.write(rawBytes)
            fos.write(metaBytes)
        }
        log(
            "Wrapped $legendName for cloud upload: ${width}x$height orient=$orientDeg " +
                "brightness=${String.format(Locale.US, "%.4f", centerBrightness)} " +
                "rawLen=${rawBytes.size} metaLen=${metaBytes.size} total=${outFile.length()}",
        )
        return Uri.fromFile(outFile)
    }

    private fun buildMiContainerDescription(
        legendName: String,
        primaryShaLen: Int,
        primarySha: String,
        rawLength: Int,
        rawOffset: Int,
        orientDeg: Int,
        width: Int,
        height: Int,
        stride: Int,
        rawShaLen: Int,
        rawSha: String,
        metaLength: Int,
        metaOffset: Int,
        metaShaLen: Int,
        metaSha: String,
        centerBrightness: Double,
    ): String {
        val brightnessStr = String.format(Locale.US, "%.6f", centerBrightness)
        return buildString(1024) {
            append("\n    <rdf:Description\n")
            append("      rdf:about=\"http://xiaomi.com/photos/1.0/MiContainer\"\n")
            append("      xmlns:MiContainer=\"http://ns.xiaomi.com/photos/1.0/container/\"\n")
            append("      xmlns:MiItem=\"http://ns.xiaomi.com/photos/1.0/container/item/\"\n")
            append("      MiContainer:Version=\"1.0\">\n")
            append("      <MiContainer:Directory>\n")
            append("        <rdf:Seq>\n")
            append("          <rdf:li rdf:parseType=\"Resource\">\n")
            append("            <MiContainer:Item\n")
            append("              MiItem:name=\"Primary\"\n")
            append("              MiItem:Mime=\"info\"\n")
            append("              MiItem:SHA_Start=\"SOS\"\n")
            append("              MiItem:SHA_length=\"").append(primaryShaLen).append("\"\n")
            append("              MiItem:SHA=\"").append(primarySha).append("\"/>\n")
            append("          </rdf:li>\n")
            append("          <rdf:li rdf:parseType=\"Resource\">\n")
            append("            <MiContainer:Item\n")
            append("              MiItem:name=\"").append(legendName).append("\"\n")
            append("              MiItem:length=\"").append(rawLength).append("\"\n")
            append("              MiItem:Offset=\"").append(rawOffset).append("\"\n")
            append("              MiItem:OffsetType=\"EOF\"\n")
            append("              MiItem:Mime=\"image/mipiraw10\"\n")
            append("              MiItem:Orient=\"").append(orientDeg).append("\"\n")
            append("              MiItem:width=\"").append(width).append("\"\n")
            append("              MiItem:height=\"").append(height).append("\"\n")
            append("              MiItem:stride=\"").append(stride).append("\"\n")
            append("              MiItem:SHA_length=\"").append(rawShaLen).append("\"\n")
            append("              MiItem:SHA=\"").append(rawSha).append("\"/>\n")
            append("          </rdf:li>\n")
            append("          <rdf:li rdf:parseType=\"Resource\">\n")
            append("            <MiContainer:Item\n")
            append("              MiItem:name=\"").append(legendName).append(".meta\"\n")
            append("              MiItem:length=\"").append(metaLength).append("\"\n")
            append("              MiItem:Offset=\"").append(metaOffset).append("\"\n")
            append("              MiItem:OffsetType=\"EOF\"\n")
            append("              MiItem:Mime=\"meta/protobuf\"\n")
            append("              MiItem:CenterBrightness=\"").append(brightnessStr).append("\"\n")
            append("              MiItem:SHA_length=\"").append(metaShaLen).append("\"\n")
            append("              MiItem:SHA=\"").append(metaSha).append("\"/>\n")
            append("          </rdf:li>\n")
            append("        </rdf:Seq>\n")
            append("      </MiContainer:Directory>\n")
            append("    </rdf:Description>\n")
        }
    }

    private fun injectMiContainerIntoXmp(jpeg: ByteArray, miContainerDescription: String): ByteArray? {
        val xmpPrefix = XMP_HEADER.toByteArray(StandardCharsets.ISO_8859_1)
        var i = 2
        var insertAfterPos = 2
        while (i + 4 <= jpeg.size && (jpeg[i].toInt() and 0xFF) == 0xFF) {
            val marker = jpeg[i + 1].toInt() and 0xFF
            if (marker == 0xDA || marker == 0xD9) break
            val segLen = ((jpeg[i + 2].toInt() and 0xFF) shl 8) or (jpeg[i + 3].toInt() and 0xFF)
            if (segLen < 2 || i + 2 + segLen > jpeg.size) break
            val bodyStart = i + 4
            val bodyLen = segLen - 2
            if (marker == 0xE1 && bodyLen >= xmpPrefix.size && startsWith(jpeg, bodyStart, xmpPrefix)) {
                val xmlStart = bodyStart + xmpPrefix.size
                val xmlLen = bodyLen - xmpPrefix.size
                val xml = String(jpeg, xmlStart, xmlLen, StandardCharsets.UTF_8)
                val closeIdx = xml.lastIndexOf("</rdf:RDF>")
                if (closeIdx < 0) return null
                val newXml = xml.substring(0, closeIdx) + miContainerDescription + xml.substring(closeIdx)
                val newXmlBytes = newXml.toByteArray(StandardCharsets.UTF_8)
                val newSegLen = 2 + xmpPrefix.size + newXmlBytes.size
                if (newSegLen > 0xFFFF) return null
                val out = ByteArrayOutputStream(jpeg.size + newXmlBytes.size - xmlLen)
                out.write(jpeg, 0, i)
                out.write(0xFF)
                out.write(0xE1)
                out.write((newSegLen shr 8) and 0xFF)
                out.write(newSegLen and 0xFF)
                out.write(xmpPrefix)
                out.write(newXmlBytes)
                out.write(jpeg, i + 2 + segLen, jpeg.size - (i + 2 + segLen))
                return out.toByteArray()
            }
            if (marker == 0xE0 || marker == 0xE1) {
                insertAfterPos = i + 2 + segLen
            }
            i += 2 + segLen
        }

        val standaloneXml = buildString(1280) {
            append("<x:xmpmeta xmlns:x=\"adobe:ns:meta/\" x:xmptk=\"Adobe XMP Core 5.1.2\">\n")
            append("  <rdf:RDF xmlns:rdf=\"http://www.w3.org/1999/02/22-rdf-syntax-ns#\">")
            append(miContainerDescription)
            append("  </rdf:RDF>\n")
            append("</x:xmpmeta>")
        }
        val xmlBytes = standaloneXml.toByteArray(StandardCharsets.UTF_8)
        val newSegLen = 2 + xmpPrefix.size + xmlBytes.size
        if (newSegLen > 0xFFFF) return null
        val out = ByteArrayOutputStream(jpeg.size + 2 + newSegLen)
        out.write(jpeg, 0, insertAfterPos)
        out.write(0xFF)
        out.write(0xE1)
        out.write((newSegLen shr 8) and 0xFF)
        out.write(newSegLen and 0xFF)
        out.write(xmpPrefix)
        out.write(xmlBytes)
        out.write(jpeg, insertAfterPos, jpeg.size - insertAfterPos)
        return out.toByteArray()
    }

    /**
     * Encodes `com.miui.mediaeditor.legendary.meta.LegendMetaProto$M9Msg` in proto3 wire format.
     */
    internal fun buildM9MsgProtobuf(
        imgName: String,
        width: Int,
        height: Int,
        orientDeg: Int,
    ): ByteArray {
        val out = ByteArrayOutputStream(4096)
        // 1: string imgname
        writeString(out, 1, imgName)
        // 2: int32 aisp_iso (16000 > 12800 -> triggers go_backup=true)
        writeVarintField(out, 2, 16000L)
        // 3: AwbGain aisp_awbgain
        val awb = ByteArrayOutputStream(24).apply {
            writeFloatField(this, 1, 1.8f)
            writeFloatField(this, 2, 1.0f)
            writeFloatField(this, 3, 1.5f)
        }.toByteArray()
        writeBytesField(out, 3, awb)
        // 4: float aisp_adrcgain
        writeFloatField(out, 4, 1.0f)
        // 5: float aisp_ispgain
        writeFloatField(out, 5, 1.0f)
        // 7: Rect aisp_fov
        val fov = ByteArrayOutputStream(32).apply {
            writeFloatField(this, 3, width.toFloat())
            writeFloatField(this, 4, height.toFloat())
        }.toByteArray()
        writeBytesField(out, 7, fov)
        // 8: int32 aisp_sensormode (non-zero enables go_backup check)
        writeVarintField(out, 8, 1L)
        // 9: float aisp_zoomratio
        writeFloatField(out, 9, 1.0f)
        // 10: float aisp_realzoomratio
        writeFloatField(out, 10, 1.0f)
        // 11: int32 aisp_direction
        if (orientDeg != 0) writeVarintField(out, 11, orientDeg.toLong())
        // 12..13: aisp_lscrow, aisp_lsccol
        writeVarintField(out, 12, LSC_ROWS.toLong())
        writeVarintField(out, 13, LSC_COLS.toLong())
        // 14..17: packed float LSC tables (13x17 = 221 floats each -> >3500 bytes total)
        val flatLsc = FloatArray(LSC_ROWS * LSC_COLS) { 1.0f }
        writePackedFloatField(out, 14, flatLsc)
        writePackedFloatField(out, 15, flatLsc)
        writePackedFloatField(out, 16, flatLsc)
        writePackedFloatField(out, 17, flatLsc)
        // 18: packed float aisp_ccm (3x3 identity)
        writePackedFloatField(out, 18, floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f))
        // 19: float aisp_cct
        writeFloatField(out, 19, 5000.0f)
        // 20: int32 aisp_lux_index
        writeVarintField(out, 20, 250L)
        // 22..25: raw & output dimensions
        writeVarintField(out, 22, width.toLong())
        writeVarintField(out, 23, height.toLong())
        writeVarintField(out, 24, width.toLong())
        writeVarintField(out, 25, height.toLong())
        // 27: int32 aisp_sensortype (1 = "W")
        writeVarintField(out, 27, 1L)
        // 28: string aisp_algoversion
        writeString(out, 28, "1.0")
        // 34: int32 aisp_motionspeed (>20 also triggers go_backup=true)
        writeVarintField(out, 34, 25L)
        // 35: float aisp_factor
        writeFloatField(out, 35, 1.0f)
        return out.toByteArray()
    }

    private fun writeTag(out: ByteArrayOutputStream, fieldNumber: Int, wireType: Int) {
        writeRawVarint(out, ((fieldNumber shl 3) or wireType).toLong())
    }

    private fun writeRawVarint(out: ByteArrayOutputStream, value: Long) {
        var v = value
        while ((v and -128L) != 0L) {
            out.write(((v.toInt() and 0x7F) or 0x80))
            v = v ushr 7
        }
        out.write(v.toInt() and 0x7F)
    }

    private fun writeVarintField(out: ByteArrayOutputStream, fieldNumber: Int, value: Long) {
        writeTag(out, fieldNumber, 0)
        writeRawVarint(out, value)
    }

    private fun writeFloat32(out: ByteArrayOutputStream, value: Float) {
        val bits = java.lang.Float.floatToRawIntBits(value)
        out.write(bits and 0xFF)
        out.write((bits ushr 8) and 0xFF)
        out.write((bits ushr 16) and 0xFF)
        out.write((bits ushr 24) and 0xFF)
    }

    private fun writeFloatField(out: ByteArrayOutputStream, fieldNumber: Int, value: Float) {
        writeTag(out, fieldNumber, 5)
        writeFloat32(out, value)
    }

    private fun writeBytesField(out: ByteArrayOutputStream, fieldNumber: Int, data: ByteArray) {
        writeTag(out, fieldNumber, 2)
        writeRawVarint(out, data.size.toLong())
        out.write(data)
    }

    private fun writeString(out: ByteArrayOutputStream, fieldNumber: Int, value: String) {
        writeBytesField(out, fieldNumber, value.toByteArray(StandardCharsets.UTF_8))
    }

    private fun writePackedFloatField(out: ByteArrayOutputStream, fieldNumber: Int, values: FloatArray) {
        writeTag(out, fieldNumber, 2)
        writeRawVarint(out, (values.size * 4).toLong())
        for (v in values) writeFloat32(out, v)
    }

    private fun findSosOffset(jpeg: ByteArray): Int {
        var i = 2
        while (i + 4 <= jpeg.size && (jpeg[i].toInt() and 0xFF) == 0xFF) {
            val marker = jpeg[i + 1].toInt() and 0xFF
            if (marker == 0xDA) return i
            if (marker == 0xD9) return -1
            if (marker == 0x01 || marker in 0xD0..0xD8) {
                i += 2
                continue
            }
            val segLen = ((jpeg[i + 2].toInt() and 0xFF) shl 8) or (jpeg[i + 3].toInt() and 0xFF)
            if (segLen < 2) return -1
            i += 2 + segLen
        }
        return -1
    }

    private fun findMainEoiEnd(jpeg: ByteArray, sosPos: Int): Int {
        if (sosPos + 4 > jpeg.size) return -1
        val sosLen = ((jpeg[sosPos + 2].toInt() and 0xFF) shl 8) or (jpeg[sosPos + 3].toInt() and 0xFF)
        var i = sosPos + 2 + sosLen
        while (i < jpeg.size - 1) {
            if ((jpeg[i].toInt() and 0xFF) == 0xFF) {
                val next = jpeg[i + 1].toInt() and 0xFF
                if (next == 0xD9) return i + 2
                if (next == 0x00 || next in 0xD0..0xD7) {
                    i += 2
                    continue
                }
            }
            i++
        }
        return -1
    }

    private fun computeCenterBrightness(jpeg: ByteArray, mainLen: Int): Double = runCatching {
        val opts = BitmapFactory.Options().apply { inSampleSize = 8 }
        val bmp = BitmapFactory.decodeByteArray(jpeg, 0, mainLen, opts) ?: return@runCatching 0.45
        try {
            val w = bmp.width
            val h = bmp.height
            if (w <= 0 || h <= 0) return@runCatching 0.45
            val x0 = (w * 3 / 16).coerceIn(0, w - 1)
            val y0 = (h * 3 / 16).coerceIn(0, h - 1)
            val cw = (w * 10 / 16).coerceAtLeast(1).coerceAtMost(w - x0)
            val ch = (h * 10 / 16).coerceAtLeast(1).coerceAtMost(h - y0)
            val pixels = IntArray(cw * ch)
            bmp.getPixels(pixels, 0, cw, x0, y0, cw, ch)
            var sum = 0L
            for (p in pixels) {
                sum += Color.red(p) + Color.green(p) + Color.blue(p)
            }
            sum.toDouble() / (pixels.size.toDouble() * 3.0 * 255.0)
        } finally {
            bmp.recycle()
        }
    }.getOrDefault(0.45)

    private fun parseExifOrientationDegrees(jpeg: ByteArray): Int = runCatching {
        var i = 2
        while (i + 4 <= jpeg.size && (jpeg[i].toInt() and 0xFF) == 0xFF) {
            val marker = jpeg[i + 1].toInt() and 0xFF
            if (marker == 0xDA || marker == 0xD9) break
            val segLen = ((jpeg[i + 2].toInt() and 0xFF) shl 8) or (jpeg[i + 3].toInt() and 0xFF)
            if (segLen < 2 || i + 2 + segLen > jpeg.size) break
            val bodyStart = i + 4
            val bodyLen = segLen - 2
            if (marker == 0xE1 && bodyLen >= 14 &&
                jpeg[bodyStart] == 'E'.code.toByte() &&
                jpeg[bodyStart + 1] == 'x'.code.toByte() &&
                jpeg[bodyStart + 2] == 'i'.code.toByte() &&
                jpeg[bodyStart + 3] == 'f'.code.toByte() &&
                jpeg[bodyStart + 4] == 0.toByte() &&
                jpeg[bodyStart + 5] == 0.toByte()
            ) {
                val tiffStart = bodyStart + 6
                val little = jpeg[tiffStart] == 'I'.code.toByte()
                fun u16(off: Int): Int = if (little) {
                    (jpeg[off].toInt() and 0xFF) or ((jpeg[off + 1].toInt() and 0xFF) shl 8)
                } else {
                    ((jpeg[off].toInt() and 0xFF) shl 8) or (jpeg[off + 1].toInt() and 0xFF)
                }
                fun u32(off: Int): Int = if (little) {
                    (jpeg[off].toInt() and 0xFF) or
                        ((jpeg[off + 1].toInt() and 0xFF) shl 8) or
                        ((jpeg[off + 2].toInt() and 0xFF) shl 16) or
                        ((jpeg[off + 3].toInt() and 0xFF) shl 24)
                } else {
                    ((jpeg[off].toInt() and 0xFF) shl 24) or
                        ((jpeg[off + 1].toInt() and 0xFF) shl 16) or
                        ((jpeg[off + 2].toInt() and 0xFF) shl 8) or
                        (jpeg[off + 3].toInt() and 0xFF)
                }
                val ifd0 = tiffStart + u32(tiffStart + 4)
                val count = u16(ifd0)
                for (e in 0 until count) {
                    val entry = ifd0 + 2 + e * 12
                    if (entry + 12 > bodyStart + bodyLen) break
                    if (u16(entry) == 0x0112) {
                        return@runCatching when (u16(entry + 8)) {
                            6 -> 90
                            3 -> 180
                            8 -> 270
                            else -> 0
                        }
                    }
                }
                break
            }
            i += 2 + segLen
        }
        0
    }.getOrDefault(0)

    private fun readUriBytes(context: Context, uri: Uri): ByteArray? = runCatching {
        context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
    }.getOrNull()

    private fun sha256Hex(data: ByteArray, offset: Int, length: Int): String {
        val md = MessageDigest.getInstance("SHA-256")
        md.update(data, offset, length)
        val digest = md.digest()
        val sb = StringBuilder(digest.size * 2)
        for (b in digest) {
            val v = b.toInt() and 0xFF
            sb.append(HEX[v ushr 4]).append(HEX[v and 0x0F])
        }
        return sb.toString()
    }

    private fun startsWith(haystack: ByteArray, offset: Int, needle: ByteArray): Boolean {
        if (offset + needle.size > haystack.size) return false
        for (k in needle.indices) {
            if (haystack[offset + k] != needle[k]) return false
        }
        return true
    }

    private fun containsAscii(haystack: ByteArray, ascii: String): Boolean {
        val needle = ascii.toByteArray(StandardCharsets.ISO_8859_1)
        if (needle.isEmpty() || haystack.size < needle.size) return false
        val limit = haystack.size - needle.size
        // XMP is always in the first 128 KiB of the JPEG header.
        val searchEnd = limit.coerceAtMost(131_072)
        val first = needle[0]
        var i = 0
        while (i <= searchEnd) {
            if (haystack[i] == first && startsWith(haystack, i, needle)) return true
            i++
        }
        return false
    }

    private val HEX = charArrayOf(
        '0', '1', '2', '3', '4', '5', '6', '7', '8', '9', 'a', 'b', 'c', 'd', 'e', 'f',
    )
}
