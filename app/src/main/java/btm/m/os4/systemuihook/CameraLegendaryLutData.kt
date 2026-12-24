// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 btm_m
package btm.m.os4.systemuihook

import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Base64
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.Inflater
import kotlin.math.pow
import btm.m.os4.systemuihook.LegendaryControl.*

/**
 * Calibrated Leica M9 / M3 Monopan / M10-R 3D LUT payloads extracted from
 * Xiaomi 18 Pro Max (madrid, OS4.0.100.2.XEOCNXM) camera HAL assets:
 * - M9: /odm/etc/camera/leica_filter_param_m9_preview.bin (dominant 17^3 LUT, md5 31de342a)
 * - M3: /odm/etc/camera/videofilter/132_MonochromeHighContrast.png (17^3 subgrid, <0.5 LSB mean err)
 * - M10-R: /odm/etc/camera/leica_filter_param_m10r_preview.bin (17^3 LUT, md5 8ca89718)
 *
 * Payloads are stored as plane-separated R-axis modulo-256 deltas compressed with zlib + Base64
 * and materialized once into Camera 6.8's native cloud-filter 512x512 (64^3 8x8 Hald) PNG layout
 * under <filesDir>/filter_resource/filter_table/<slot>.
 */
internal object CameraLegendaryLutData {
    const val VERSION = 3
    const val MODE_LEGENDARY = 256

    // Category 1 (0x10000) keeps EffectController.n() active across all CV modes while
    // lower 12-bit slots 3851..3853 stay disjoint from Xiaomi's cloud filter IDs (1..500)
    // and invalidate any cached v1 MIVI LUT files on upgrade.
    const val FILTER_ID_M9 = 0x10F0B
    const val FILTER_ID_M3 = 0x10F0C
    const val FILTER_ID_M10R = 0x10F0D

    private const val LUT17_SIZE = 17
    private const val LUT17_BYTES = LUT17_SIZE * LUT17_SIZE * LUT17_SIZE * 3
    private const val LUT64_SIZE = 64
    private const val PNG_DIM = 512

    private val materializeLock = Any()

    internal data class Profile(
        val key: String,
        val filterId: Int,
        val name: String,
        val nameId: String,
        val extra: String,
        val payloadBase64: String,
    ) {
        val slot: Int get() = filterId and 0xFFF
        val momentSubMode: Int
            get() = when (filterId) {
                FILTER_ID_M9 -> 1
                FILTER_ID_M3 -> 2
                else -> 3
            }
    }

    val PROFILES: List<Profile> = listOf(
        Profile(
            key = "M9",
            filterId = FILTER_ID_M9,
            name = "Leica M9",
            nameId = "legendary_mode_m9",
            extra = "LutSize=512;NeedDark=true;NeedNoise=true;NeedSharpen=false;BlackSoft=false;WhiteSoft=false;SoftFocus=false;ExtraParam=1.18,0.85,0.16,0.72,0.12,0.22;",
            payloadBase64 = LUT_M9_B64,
        ),
        Profile(
            key = "M3",
            filterId = FILTER_ID_M3,
            name = "Leica M3",
            nameId = "legendary_mode_m3",
            extra = "LutSize=512;NeedDark=true;NeedNoise=true;NeedSharpen=false;BlackSoft=false;WhiteSoft=false;SoftFocus=false;ExtraParam=1.15,0.82,0.15,0.84,0.42,0.45;",
            payloadBase64 = LUT_M3_B64,
        ),
        Profile(
            key = "M10R",
            filterId = FILTER_ID_M10R,
            name = "Leica M10-R",
            nameId = "legendary_mode_m10r",
            extra = "LutSize=512;NeedDark=true;NeedNoise=false;NeedSharpen=false;BlackSoft=false;WhiteSoft=false;SoftFocus=false;ExtraParam=1.22,0.88,0.18,0.68,0.0,0.0;",
            payloadBase64 = LUT_M10R_B64,
        ),
    )

    private val byFilterId: Map<Int, Profile> = PROFILES.associateBy { it.filterId }
    private val byKey: Map<String, Profile> = PROFILES.associateBy { it.key }

    fun profileForFilterId(filterId: Int): Profile? = byFilterId[filterId]

    fun profileForKey(key: String?): Profile = byKey[key] ?: byKey.getValue("M9")

    fun isSyntheticFilterId(filterId: Int): Boolean = filterId in byFilterId

    private var lastMaterialized: Pair<File, LegendaryImageSettings>? = null

    fun materializeIfNeeded(filesDir: File, settings: LegendaryImageSettings): Boolean = synchronized(materializeLock) {
        val dir = File(filesDir, "filter_resource/filter_table")
        if (!dir.isDirectory && !dir.mkdirs()) return false
        if (lastMaterialized == (dir to settings) && PROFILES.all { File(dir, it.slot.toString()).length() > 1024 }) {
            return true
        }
        lastMaterialized = null
        for (profile in PROFILES) {
            val controls = settings.profile(LegendaryModel.valueOf(profile.key), local = false)
            val target = File(dir, profile.slot.toString())
            val stamp = File(dir, ".hc_legendary_${profile.slot}")
            val revision = "$VERSION:${controls.stamp()}"
            if (target.length() > 1024 && stamp.isFile && stamp.readText() == revision) continue
            val stage = File.createTempFile(".${profile.slot}.", ".hc-tmp", dir)
            try {
                val lut = enhanceLeicaOpticalLut17(profile.filterId, decodeLut17(profile.payloadBase64))
                adjustLut(lut, controls)
                stage.writeBytes(encodeHald64Png(lut))
                // Invalidate before replacement so an interrupted write cannot validate stale pixels.
                if (stamp.exists() && !stamp.delete()) return false
                Files.move(stage.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
                stamp.writeText(revision)
            } finally {
                stage.delete()
            }
        }
        lastMaterialized = dir to settings
        true
    }

    private fun adjustLut(lut: ByteArray, controls: LegendaryAdjustments) {
        if (controls.isDefault) return
        val exposure = 2.0.pow(controls[EXPOSURE] / 2.2)
        val contrast = controls[CONTRAST]
        for (i in lut.indices step 3) {
            val r = (lut[i].toInt() and 255) / 255.0
            val g = (lut[i + 1].toInt() and 255) / 255.0
            val b = (lut[i + 2].toInt() and 255) / 255.0
            val y = .299 * r + .587 * g + .114 * b
            val dark = (1 - y) * (1 - y)
            val bright = y * y
            val mid = 4 * y * (1 - y)
            val tone = .18 * mid * (controls[SHADOWS] * dark * 2 + controls[MIDTONES] * mid +
                controls[HIGHLIGHTS] * bright * 2) + .12 * (controls[BLACKS] * dark * dark +
                controls[WHITES] * bright * bright)

            // M3 channel sensitivity uses the original cube coordinates, before monochrome conversion.
            val index = i / 3
            val red = (index % 17) / 16.0
            val green = (index / 17 % 17) / 16.0
            val blue = (index / 289) / 16.0
            val mean = (red + green + blue) / 3
            val mix = .3 * ((red - mean) * controls[RED] + (green - mean) * controls[GREEN] +
                (blue - mean) * controls[BLUE])
            val chroma = maxOf(r, g, b) - minOf(r, g, b)
            val saturation = controls[SATURATION] * (1 + .8 * controls[VIBRANCE] * (1 - chroma))
            val warmth = .10 * mid * (controls[WARMTH] + controls[SHADOW_WARMTH] * dark * 2 +
                controls[HIGHLIGHT_WARMTH] * bright * 2)
            val tint = .07 * mid * controls[TINT]
            fun channel(value: Double, offset: Double): Byte {
                val adjusted = ((y + (value - y) * saturation + mix) * exposure - .5) * contrast +
                    .5 + tone + offset
                return (adjusted.coerceIn(0.0, 1.0) * 255 + .5).toInt().toByte()
            }
            lut[i] = channel(r, warmth + tint)
            lut[i + 1] = channel(g, -tint)
            lut[i + 2] = channel(b, -warmth + tint)
        }
    }

    internal fun decodeLut17(payloadBase64: String): ByteArray {
        val compressed = Base64.getDecoder().decode(payloadBase64)
        val inflater = Inflater()
        val planes = ByteArray(LUT17_BYTES)
        try {
            inflater.setInput(compressed)
            var offset = 0
            while (offset < LUT17_BYTES && !inflater.finished()) {
                val n = inflater.inflate(planes, offset, LUT17_BYTES - offset)
                if (n == 0) {
                    if (inflater.needsInput() || inflater.needsDictionary()) break
                }
                offset += n
            }
            check(offset == LUT17_BYTES) { "Decoded LUT17 length mismatch: $offset != $LUT17_BYTES" }
        } finally {
            inflater.end()
        }
        val rgb = ByteArray(LUT17_BYTES)
        var idx = 0
        for (c in 0 until 3) {
            for (b in 0 until LUT17_SIZE) {
                for (g in 0 until LUT17_SIZE) {
                    var prev = 0
                    for (r in 0 until LUT17_SIZE) {
                        val v = (prev + (planes[idx++].toInt() and 0xFF)) and 0xFF
                        rgb[((b * LUT17_SIZE + g) * LUT17_SIZE + r) * 3 + c] = v.toByte()
                        prev = v
                    }
                }
            }
        }
        return rgb
    }

    /**
     * Composes authentic Leica optical character onto Madrid's base 17^3 color LUTs to compensate
     * for the absent hardware `com.xiaomi.plugin.legendST` NPU style-transfer node:
     * - M9: Kodak CCD KAF-18500 tonal punch (deeper Leica blacks, rich crimson/amber density,
     *   cool deep-shadow separation, classic filmic S-curve).
     * - M3: High-contrast Monopan 50 silver-halide B&W (red-weighted panchromatic luminance,
     *   deep obsidian shadow toe, steep punchy midtone contrast, subtle warm selenium tint).
     * - M10-R: Velvety Leica CMOS tonal depth (rich shadow roll-off, refined contrast S-curve,
     *   warm highlight glow with cool deep shadows, natural Leica red/green density).
     */
    private fun enhanceLeicaOpticalLut17(filterId: Int, lut17: ByteArray): ByteArray {
        val out = ByteArray(lut17.size)
        for (bi in 0 until LUT17_SIZE) {
            for (gi in 0 until LUT17_SIZE) {
                for (ri in 0 until LUT17_SIZE) {
                    val idx = ((bi * LUT17_SIZE + gi) * LUT17_SIZE + ri) * 3
                    var r = (lut17[idx].toInt() and 0xFF) / 255.0
                    var g = (lut17[idx + 1].toInt() and 0xFF) / 255.0
                    var b = (lut17[idx + 2].toInt() and 0xFF) / 255.0

                    when (filterId) {
                        FILTER_ID_M9 -> {
                            // 1. Filmic Leica S-curve with deep Authentic shadow toe & glowing highlights.
                            r = leicaSCurve(r, shadowCrush = 0.24, contrast = 1.24, highlightRolloff = 0.06)
                            g = leicaSCurve(g, shadowCrush = 0.24, contrast = 1.24, highlightRolloff = 0.06)
                            b = leicaSCurve(b, shadowCrush = 0.26, contrast = 1.26, highlightRolloff = 0.08)

                            // 2. Kodak CCD saturation & warm-amber highlight / cool-cyan shadow split.
                            val luma = 0.299 * r + 0.587 * g + 0.114 * b
                            val sat = 1.18
                            r = luma + (r - luma) * sat
                            g = luma + (g - luma) * (sat * 0.96)
                            b = luma + (b - luma) * (sat * 1.04)

                            val shadowWeight = (1.0 - luma).let { it * it }
                            val hiWeight = luma * luma * (1.0 - 0.35 * luma)
                            val redness = (r - maxOf(g, b)).coerceAtLeast(0.0)
                            r += 0.045 * hiWeight + 0.055 * redness - 0.025 * shadowWeight
                            g += 0.015 * hiWeight - 0.012 * redness - 0.012 * shadowWeight
                            b -= 0.042 * hiWeight + 0.020 * redness - 0.026 * shadowWeight
                        }

                        FILTER_ID_M3 -> {
                            // Red/orange-biased panchromatic Monopan 50 luminance (luminous skin, dark skies).
                            val srcR = ri / 16.0
                            val srcG = gi / 16.0
                            val srcB = bi / 16.0
                            val panLuma = 0.44 * srcR + 0.44 * srcG + 0.12 * srcB
                            val baseLuma = 0.299 * r + 0.587 * g + 0.114 * b
                            var y = 0.62 * baseLuma + 0.38 * panLuma
                            // Steep silver-halide push-process S-curve with deep obsidian blacks.
                            y = leicaSCurve(y, shadowCrush = 0.34, contrast = 1.38, highlightRolloff = 0.05)
                            // Subtle warm-silver selenium midtone whisper.
                            val midWeight = 4.0 * y * (1.0 - y)
                            r = y + 0.012 * midWeight
                            g = y + 0.004 * midWeight
                            b = y - 0.014 * midWeight
                        }

                        else -> {
                            // Leica M10-R: velvety Leica shadow depth, refined S-curve, editorial color density.
                            r = leicaSCurve(r, shadowCrush = 0.20, contrast = 1.18, highlightRolloff = 0.07)
                            g = leicaSCurve(g, shadowCrush = 0.20, contrast = 1.18, highlightRolloff = 0.07)
                            b = leicaSCurve(b, shadowCrush = 0.22, contrast = 1.20, highlightRolloff = 0.08)

                            val luma = 0.299 * r + 0.587 * g + 0.114 * b
                            val sat = 1.13
                            r = luma + (r - luma) * sat
                            g = luma + (g - luma) * sat
                            b = luma + (b - luma) * (sat * 1.02)

                            val shadowWeight = (1.0 - luma).let { it * it }
                            val hiWeight = luma * luma * (1.0 - 0.3 * luma)
                            val redness = (r - maxOf(g, b)).coerceAtLeast(0.0)
                            r += 0.030 * hiWeight + 0.032 * redness - 0.020 * shadowWeight
                            g += 0.010 * hiWeight - 0.008 * shadowWeight
                            b -= 0.026 * hiWeight - 0.022 * shadowWeight
                        }
                    }

                    out[idx] = (r.coerceIn(0.0, 1.0) * 255.0 + 0.5).toInt().toByte()
                    out[idx + 1] = (g.coerceIn(0.0, 1.0) * 255.0 + 0.5).toInt().toByte()
                    out[idx + 2] = (b.coerceIn(0.0, 1.0) * 255.0 + 0.5).toInt().toByte()
                }
            }
        }
        return out
    }

    private fun leicaSCurve(x: Double, shadowCrush: Double, contrast: Double, highlightRolloff: Double): Double {
        val v = x.coerceIn(0.0, 1.0)
        val toe = v * v / (v * v + (1.0 - v) * (1.0 - v) * (1.0 + shadowCrush) + 1e-9)
        val blended = v + (toe - v) * (contrast - 1.0).coerceIn(0.0, 0.85)
        val shadowPull = shadowCrush * 0.22 * (1.0 - blended) * (1.0 - blended) * blended
        val hiSoft = highlightRolloff * blended * blended * (1.0 - blended)
        return (blended - shadowPull + hiSoft).coerceIn(0.0, 1.0)
    }

    /**
     * Trilinearly upsamples a 17^3 RGB8 cube (R-fastest) to Camera 6.8's 512x512 (64^3 8x8 Hald)
     * RGB8 PNG (`x = (b % 8) * 64 + r`, `y = (b / 8) * 64 + g`).
     */
    internal fun encodeHald64Png(lut17: ByteArray): ByteArray {
        check(lut17.size == LUT17_BYTES) { "Invalid LUT17 size: ${lut17.size}" }
        val i0 = IntArray(LUT64_SIZE)
        val i1 = IntArray(LUT64_SIZE)
        val frac = FloatArray(LUT64_SIZE)
        for (i in 0 until LUT64_SIZE) {
            val f = i * 16.0f / 63.0f
            val lo = f.toInt()
            i0[i] = lo
            i1[i] = if (lo < 16) lo + 1 else 16
            frac[i] = f - lo
        }

        val scanlineStride = 1 + PNG_DIM * 3
        val raw = ByteArray(PNG_DIM * scanlineStride)
        val rowRgb = ByteArray(PNG_DIM * 3)
        var outPos = 0

        for (y in 0 until PNG_DIM) {
            val bRow = y ushr 6
            val g = y and 63
            val g0 = i0[g]
            val g1 = i1[g]
            val dg = frac[g]
            val wg0 = 1.0f - dg

            var rowPos = 0
            for (bCol in 0 until 8) {
                val b = (bRow shl 3) or bCol
                val b0 = i0[b]
                val b1 = i1[b]
                val db = frac[b]
                val wb0 = 1.0f - db

                val base00 = (b0 * 17 + g0) * 17
                val base01 = (b0 * 17 + g1) * 17
                val base10 = (b1 * 17 + g0) * 17
                val base11 = (b1 * 17 + g1) * 17

                val w00 = wb0 * wg0
                val w01 = wb0 * dg
                val w10 = db * wg0
                val w11 = db * dg

                for (r in 0 until LUT64_SIZE) {
                    val r0 = i0[r]
                    val r1 = i1[r]
                    val dr = frac[r]
                    val wr0 = 1.0f - dr

                    val p000 = (base00 + r0) * 3
                    val p001 = (base00 + r1) * 3
                    val p010 = (base01 + r0) * 3
                    val p011 = (base01 + r1) * 3
                    val p100 = (base10 + r0) * 3
                    val p101 = (base10 + r1) * 3
                    val p110 = (base11 + r0) * 3
                    val p111 = (base11 + r1) * 3

                    for (c in 0 until 3) {
                        val c00 = (lut17[p000 + c].toInt() and 0xFF) * wr0 + (lut17[p001 + c].toInt() and 0xFF) * dr
                        val c01 = (lut17[p010 + c].toInt() and 0xFF) * wr0 + (lut17[p011 + c].toInt() and 0xFF) * dr
                        val c10 = (lut17[p100 + c].toInt() and 0xFF) * wr0 + (lut17[p101 + c].toInt() and 0xFF) * dr
                        val c11 = (lut17[p110 + c].toInt() and 0xFF) * wr0 + (lut17[p111 + c].toInt() and 0xFF) * dr
                        val value = (c00 * w00 + c01 * w01 + c10 * w10 + c11 * w11 + 0.5f).toInt().coerceIn(0, 255)
                        rowRgb[rowPos++] = value.toByte()
                    }
                }
            }

            // PNG Sub filter (type 1, bpp = 3) for fast, compact lossless encoding.
            raw[outPos++] = 1
            for (i in 0 until PNG_DIM * 3) {
                val cur = rowRgb[i].toInt() and 0xFF
                val left = if (i >= 3) rowRgb[i - 3].toInt() and 0xFF else 0
                raw[outPos++] = ((cur - left) and 0xFF).toByte()
            }
        }

        val idat = ByteArrayOutputStream(65536)
        val deflater = Deflater(Deflater.BEST_SPEED)
        try {
            deflater.setInput(raw)
            deflater.finish()
            val buf = ByteArray(16384)
            while (!deflater.finished()) {
                val n = deflater.deflate(buf)
                if (n > 0) idat.write(buf, 0, n)
            }
        } finally {
            deflater.end()
        }

        val png = ByteArrayOutputStream(idat.size() + 128)
        png.write(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))
        val ihdr = ByteArray(13)
        writeIntBE(ihdr, 0, PNG_DIM)
        writeIntBE(ihdr, 4, PNG_DIM)
        ihdr[8] = 8 // 8-bit depth
        ihdr[9] = 2 // RGB truecolor (matches Camera 6.8 native LUT PNGs)
        ihdr[10] = 0
        ihdr[11] = 0
        ihdr[12] = 0
        writeChunk(png, "IHDR", ihdr)
        writeChunk(png, "IDAT", idat.toByteArray())
        writeChunk(png, "IEND", ByteArray(0))
        return png.toByteArray()
    }

    private fun writeIntBE(buf: ByteArray, offset: Int, value: Int) {
        buf[offset] = (value ushr 24).toByte()
        buf[offset + 1] = (value ushr 16).toByte()
        buf[offset + 2] = (value ushr 8).toByte()
        buf[offset + 3] = value.toByte()
    }

    private fun writeChunk(out: ByteArrayOutputStream, type: String, data: ByteArray) {
        val len = ByteArray(4)
        writeIntBE(len, 0, data.size)
        val typeBytes = type.toByteArray(Charsets.US_ASCII)
        val crc = CRC32().apply {
            update(typeBytes)
            update(data)
        }
        val crcBytes = ByteArray(4)
        writeIntBE(crcBytes, 0, crc.value.toInt())
        out.write(len)
        out.write(typeBytes)
        out.write(data)
        out.write(crcBytes)
    }

    private const val LUT_M9_B64 =
        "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"

    private const val LUT_M3_B64 =
        "eNrt0EFx5jAMQGFLsmVbyn/ccwkUQjGUQimUQSEUQiGUwkJYBj2XxcrB8ZKZZPJGdjxfk5Vj7nxc+YjIzDXqukNcufOKP2K9QuSVEXFFPolWWOcrYtfrWcwqrLXrqk3iRU3HcN/ztJp5VRU7Zc61T3oTMbXRfdZUDeV7E1UdvcpYa6Z/iIia9X5Wefj+lKZVKlTxNedXqwnp9W/v7mP5d4U6imn3bjVjf9u9id6rej3+3eHsa2eh2U87pZ3j1VTdv9LkTlZbndgAAggggAACCCCAAAIIIIAAAggggAACCCCAAAIIIIAAAggggAACCCCAAAIIIIAAAggggAACCCCAAAIIIIAAAggggAACCCCA9D9lQJpP"

    private const val LUT_M10R_B64 =
        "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"
}
