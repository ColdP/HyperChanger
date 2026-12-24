// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 btm_m
package btm.m.os4.systemuihook

import android.graphics.Bitmap
import btm.m.os4.systemuihook.LegendaryControl.*
import android.graphics.ColorSpace
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Deep on-device computational optical & sensor-physics second-stage renderer for
 * Legendary V2 M3 (Monopan 50), M9 (Kodak KAF-18500 CCD), and M10-R (40MP CMOS) photos
 * inside MediaEditor.
 *
 * Unlike a simple 1D/3D LUT filter, this engine performs full multi-scale computational
 * photography in physical linear light:
 * 1. Exact sRGB EOTF/OETF linear-light pipeline + per-image luminance histogram metering
 *    (5th/50th/95th percentiles & dynamic range span) for scene-adaptive tone mapping.
 * 2. Dual-scale Edge-Preserving Fast Guided Filter (He–Sun–Tang O(N) local linear ridge model
 *    `q = a*I + b` with exact per-window variance `Var(I)`):
 *    - Coarse scale: separates global scene illumination from medium-scale 3D subject relief
 *      ("Leica 3D pop") with zero edge halos.
 *    - Fine scale: isolates optical micro-texture & builds the structural variance map `sigma^2`.
 * 3. Perceptual skin-tone & smooth-surface protection mask paired with anti-ringing 5x5
 *    Summicron-M / Summilux-M MTF micro-acutance restoration (sharpens eyes/foliage/masonry
 *    while keeping skin and skies porcelain-smooth).
 * 4. Camera-specific 3x3 linear-light CFA spectral cross-talk matrix & Guided-Base local
 *    tone mapping tailored to M9 CCD, M10-R CMOS, and M3 Monopan 50 panchromatic film.
 * 5. Physical optical lens model: dual-radius linear-light specular halation bloom +
 *    physical `cos^4(theta)` radial illumination falloff.
 * 6. Two-scale Hurter–Driffield density-modulated organic grain + optional chaining into
 *    MediaEditor's native OpenCL `liblegendrefine.so` (`ov.g`) when locally installed.
 */
internal object MediaEditorLegendaryLocalRenderer {
    private const val CAMERA_M3 = 1
    private const val CAMERA_M9 = 2
    private const val CAMERA_M10R = 3

    private const val MAX_GRID_DIM = 1280
    private const val OETF_LUT_SIZE = 4096
    private const val LOG_EPS = 0.004f

    // Precomputed exact sRGB EOTF (0..255 -> linear [0..1]) and OETF (linear [0..1] -> 0..255).
    private val SRGB_TO_LINEAR = FloatArray(256) { i ->
        val s = i / 255.0
        (if (s <= 0.04045) s / 12.92 else ((s + 0.055) / 1.055).pow(2.4)).toFloat()
    }

    private val LINEAR_TO_SRGB_U8 = IntArray(OETF_LUT_SIZE + 1) { i ->
        val l = i.toDouble() / OETF_LUT_SIZE
        val s = if (l <= 0.0031308) 12.92 * l else 1.055 * l.pow(1.0 / 2.4) - 0.055
        (s.coerceIn(0.0, 1.0) * 255.0 + 0.5).toInt()
    }

    private data class SceneMetrics(
        val p05: Float,
        val p50: Float,
        val p95: Float,
        val lowKeyBoost: Float,
        val shadowLiftScale: Float,
        val highlightCompress: Float,
    )

    private data class GuidedPyramid(
        val bw: Int,
        val bh: Int,
        val invDs: Float,
        val coarseA: FloatArray,
        val coarseB: FloatArray,
        val fineA: FloatArray,
        val fineB: FloatArray,
        val localVar: FloatArray,
        val halTight: FloatArray,
        val halWide: FloatArray,
        val halTintR: FloatArray,
        val halTintG: FloatArray,
        val halTintB: FloatArray,
    )

    fun render(
        source: Bitmap,
        cameraMode: Int,
        settings: LegendaryImageSettings,
        loader: ClassLoader,
        onProgress: (Int) -> Unit,
        log: (String) -> Unit,
    ): Bitmap? {
        if (source.isRecycled || source.width <= 0 || source.height <= 0) return null
        // vv.a.n() uses editor IDs, distinct from the camera EXIF MomentSubMode.
        val model = when (cameraMode) {
            CAMERA_M9 -> LegendaryModel.M9
            CAMERA_M10R -> LegendaryModel.M10R
            else -> LegendaryModel.M3
        }
        val controls = settings.profile(model, local = true)
        if (controls[STRENGTH] == 0f) return source.copy(Bitmap.Config.ARGB_8888, true)
        val startMs = System.currentTimeMillis()
        onProgress(12)

        val workSrc = if (source.config == Bitmap.Config.ARGB_8888) {
            source
        } else {
            source.copy(Bitmap.Config.ARGB_8888, false) ?: return null
        }
        val ownWorkSrc = workSrc !== source

        val w = workSrc.width
        val h = workSrc.height
        val colorSpace = workSrc.colorSpace ?: ColorSpace.get(ColorSpace.Named.SRGB)
        val pixels = IntArray(w * h)
        workSrc.getPixels(pixels, 0, w, 0, 0, w, h)
        if (ownWorkSrc) workSrc.recycle()

        onProgress(22)

        // Stage 1: Downsampled linear-light log-luminance, scene metering & specular extraction.
        val ds = max(1, (max(w, h) + MAX_GRID_DIM - 1) / MAX_GRID_DIM)
        val bw = ((w + ds - 1) / ds).coerceAtLeast(2)
        val bh = ((h + ds - 1) / ds).coerceAtLeast(2)
        val gridCount = bw * bh

        val logGuide = FloatArray(gridCount)
        val halTight = FloatArray(gridCount)
        val halWide = FloatArray(gridCount)
        val halTintR = FloatArray(gridCount)
        val halTintG = FloatArray(gridCount)
        val halTintB = FloatArray(gridCount)
        val hist = IntArray(256)

        val halThresh = when (cameraMode) {
            CAMERA_M9 -> 0.56f
            CAMERA_M3 -> 0.58f
            else -> 0.66f
        }
        val invHalSpan = 1f / (1f - halThresh)

        for (by in 0 until bh) {
            val sy = (by * ds + ds / 2).coerceAtMost(h - 1)
            val rowOff = sy * w
            val bRow = by * bw
            for (bx in 0 until bw) {
                val sx = (bx * ds + ds / 2).coerceAtMost(w - 1)
                val c = pixels[rowOff + sx]
                val lr = SRGB_TO_LINEAR[(c ushr 16) and 0xFF]
                val lg = SRGB_TO_LINEAR[(c ushr 8) and 0xFF]
                val lb = SRGB_TO_LINEAR[c and 0xFF]
                val linY = 0.2126f * lr + 0.7152f * lg + 0.0722f * lb
                val srgbY = linearToSrgbFloat(linY)
                hist[(srgbY * 255f + 0.5f).toInt().coerceIn(0, 255)]++

                val idx = bRow + bx
                logGuide[idx] = ln((linY + LOG_EPS).toDouble()).toFloat()

                if (linY > halThresh) {
                    val t = ((linY - halThresh) * invHalSpan).coerceIn(0f, 1f)
                    val energy = t * t
                    halTight[idx] = energy
                    halWide[idx] = energy
                    // Preserve physical source chromaticity in specular bloom (e.g., tungsten/neon/sun).
                    val norm = 1f / max(linY, 0.05f)
                    halTintR[idx] = (lr * norm).coerceIn(0.45f, 1.55f) * energy
                    halTintG[idx] = (lg * norm).coerceIn(0.45f, 1.55f) * energy
                    halTintB[idx] = (lb * norm).coerceIn(0.45f, 1.55f) * energy
                }
            }
        }

        val metrics = analyzeSceneHistogram(hist, gridCount, cameraMode)
        onProgress(34)

        // Stage 2: Dual-Scale Edge-Preserving Fast Guided Filter + Multi-Radius Halation Blur.
        val shortGrid = min(bw, bh)
        val fineRadius = (shortGrid / 60).coerceIn(3, 14)
        val coarseRadius = (shortGrid / 14).coerceIn(10, 48)
        val fineEps = when (cameraMode) {
            CAMERA_M10R -> 0.018f
            CAMERA_M3 -> 0.024f
            else -> 0.022f
        }
        val coarseEps = when (cameraMode) {
            CAMERA_M10R -> 0.14f
            CAMERA_M3 -> 0.16f
            else -> 0.12f
        }

        val fineA = FloatArray(gridCount)
        val fineB = FloatArray(gridCount)
        val localVar = FloatArray(gridCount)
        val coarseA = FloatArray(gridCount)
        val coarseB = FloatArray(gridCount)
        val scratch1 = FloatArray(gridCount)
        val scratch2 = FloatArray(gridCount)

        computeSelfGuidedCoefficients(
            guide = logGuide,
            outA = fineA,
            outB = fineB,
            outVar = localVar,
            tmp1 = scratch1,
            tmp2 = scratch2,
            w = bw,
            h = bh,
            radius = fineRadius,
            eps = fineEps,
        )
        computeSelfGuidedCoefficients(
            guide = logGuide,
            outA = coarseA,
            outB = coarseB,
            outVar = null,
            tmp1 = scratch1,
            tmp2 = scratch2,
            w = bw,
            h = bh,
            radius = coarseRadius,
            eps = coarseEps,
        )

        val halTightR = (shortGrid / 80).coerceIn(2, 10)
        val halWideR = (shortGrid / 22).coerceIn(6, 32)
        boxBlur2Pass(halTight, scratch1, bw, bh, halTightR)
        boxBlur2Pass(halWide, scratch1, bw, bh, halWideR)
        boxBlur2Pass(halTintR, scratch1, bw, bh, halWideR)
        boxBlur2Pass(halTintG, scratch1, bw, bh, halWideR)
        boxBlur2Pass(halTintB, scratch1, bw, bh, halWideR)

        val pyramid = GuidedPyramid(
            bw = bw,
            bh = bh,
            invDs = 1f / ds.toFloat(),
            coarseA = coarseA,
            coarseB = coarseB,
            fineA = fineA,
            fineB = fineB,
            localVar = localVar,
            halTight = halTight,
            halWide = halWide,
            halTintR = halTintR,
            halTintG = halTintG,
            halTintB = halTintB,
        )

        onProgress(52)

        // Check if Xiaomi's local OpenCL `liblegendrefine.so` is already downloaded so we avoid double grain.
        // The optional native pass bakes in its own grain and cannot blend back to the original.
        val nativeRefineReady = controls[GRAIN] == 1f && controls[STRENGTH] == 1f && isNativeRefineReady(loader)
        val grainStrength = when {
            nativeRefineReady && (cameraMode == CAMERA_M9 || cameraMode == CAMERA_M10R) -> 0f
            cameraMode == CAMERA_M3 -> 0.036f
            cameraMode == CAMERA_M9 -> 0.024f
            else -> 0.010f
        }

        // Stage 3-6: Multi-threaded in-place linear-light computational pass with zero extra full-res buffer.
        val workers = Runtime.getRuntime().availableProcessors().coerceIn(2, 6)
        val rowsPerWorker = (h + workers - 1) / workers

        // Snapshot 2-row boundary luma halos around each stripe seam so parallel in-place writes are 100% race-free.
        val topHalos = Array(workers) { t ->
            val yStart = t * rowsPerWorker
            Array(2) { k -> extractRowLinearLuma(pixels, w, (yStart - 2 + k).coerceIn(0, h - 1)) }
        }
        val bottomHalos = Array(workers) { t ->
            val yEnd = min(h, (t + 1) * rowsPerWorker)
            Array(2) { k -> extractRowLinearLuma(pixels, w, (yEnd + k).coerceIn(0, h - 1)) }
        }

        val executor = Executors.newFixedThreadPool(workers)
        val latch = CountDownLatch(workers)
        try {
            for (t in 0 until workers) {
                val yStart = t * rowsPerWorker
                val yEnd = min(h, yStart + rowsPerWorker)
                if (yStart >= yEnd) {
                    latch.countDown()
                    continue
                }
                executor.execute {
                    try {
                        processStripeInPlace(
                            pixels = pixels,
                            w = w,
                            h = h,
                            yStart = yStart,
                            yEnd = yEnd,
                            topHalo = topHalos[t],
                            bottomHalo = bottomHalos[t],
                            pyramid = pyramid,
                            metrics = metrics,
                            cameraMode = cameraMode,
                            grainStrength = grainStrength * controls[GRAIN],
                            controls = controls,
                        )
                    } finally {
                        latch.countDown()
                    }
                }
            }
            latch.await()
        } finally {
            executor.shutdownNow()
        }

        onProgress(82)

        val opticalBitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888, true, colorSpace)
        opticalBitmap.setPixels(pixels, 0, w, 0, 0, w, h)

        // Optional Stage 7: Chain MediaEditor's native OpenCL `liblegendrefine.so` (`ov.g`) when ready.
        if (nativeRefineReady && (cameraMode == CAMERA_M9 || cameraMode == CAMERA_M10R)) {
            val refined = tryRunNativeLegendRefine(opticalBitmap, cameraMode, loader, log)
            if (refined != null && refined !== opticalBitmap) {
                opticalBitmap.recycle()
                onProgress(96)
                log(
                    "Computational Leica mode=$cameraMode + native OpenCL liblegendrefine complete " +
                        "(${w}x$h, key=${"%.2f".format(metrics.p50)}, ${System.currentTimeMillis() - startMs}ms)",
                )
                return refined
            }
            // Native refine returned null -> apply 2-scale physical grain fallback in-place.
            val fallbackGrain = if (cameraMode == CAMERA_M9) 0.024f else 0.010f
            applyTwoScaleOrganicGrainInPlace(pixels, w, h, fallbackGrain, cameraMode == CAMERA_M9)
            opticalBitmap.setPixels(pixels, 0, w, 0, 0, w, h)
        }

        onProgress(96)
        log(
            "Computational Leica mode=$cameraMode complete (${w}x$h, grid=${bw}x$bh, " +
                "p05=${"%.2f".format(metrics.p05)}, key=${"%.2f".format(metrics.p50)}, p95=${"%.2f".format(metrics.p95)}, " +
                "nativeOpenCL=$nativeRefineReady, ${System.currentTimeMillis() - startMs}ms)",
        )
        return opticalBitmap
    }

    private fun analyzeSceneHistogram(hist: IntArray, total: Int, cameraMode: Int): SceneMetrics {
        if (total <= 0) {
            return SceneMetrics(0.06f, 0.45f, 0.90f, 0f, 1f, 1f)
        }
        fun percentile(q: Float): Float {
            val target = (total * q).toInt().coerceIn(0, total - 1)
            var acc = 0
            for (i in 0..255) {
                acc += hist[i]
                if (acc > target) return i / 255f
            }
            return 1f
        }
        val p05 = percentile(0.05f)
        val p50 = percentile(0.50f)
        val p95 = percentile(0.95f)

        // Low-key / night scenes (p50 < 0.34) preserve shadow floor & avoid over-crushing blacks.
        val lowKeyBoost = ((0.36f - p50) * 2.2f).coerceIn(0f, 1f)
        // High-contrast backlit scenes (wide p95-p05 and dark p05) get smoother M10-R shadow recovery.
        val shadowLiftScale = when (cameraMode) {
            CAMERA_M10R -> (0.85f + 0.55f * ((0.18f - p05) * 4f).coerceIn(0f, 1f))
            CAMERA_M9 -> (0.65f + 0.35f * lowKeyBoost)
            else -> (0.75f + 0.25f * lowKeyBoost)
        }
        val highlightCompress = (0.85f + 0.50f * ((p95 - 0.80f) * 5f).coerceIn(0f, 1f))
        return SceneMetrics(p05, p50, p95, lowKeyBoost, shadowLiftScale, highlightCompress)
    }

    /**
     * Exact O(W*H) Fast Guided Filter (self-guided: `p = I`) producing spatially smoothed
     * ridge-regression coefficients `(meanA, meanB)` so `q(x,y) = meanA * I(x,y) + meanB`
     * reconstructs an edge-preserving base layer at full resolution with zero haloing.
     */
    private fun computeSelfGuidedCoefficients(
        guide: FloatArray,
        outA: FloatArray,
        outB: FloatArray,
        outVar: FloatArray?,
        tmp1: FloatArray,
        tmp2: FloatArray,
        w: Int,
        h: Int,
        radius: Int,
        eps: Float,
    ) {
        val n = w * h
        // meanI -> outB temporarily
        boxMean(guide, outB, tmp1, w, h, radius)
        // guide^2 -> tmp2, then mean(I^2) -> outA temporarily
        for (i in 0 until n) {
            val v = guide[i]
            tmp2[i] = v * v
        }
        boxMean(tmp2, outA, tmp1, w, h, radius)

        // varI = max(0, mean(I^2) - meanI^2); a = varI / (varI + eps); b = meanI - a * meanI
        for (i in 0 until n) {
            val meanI = outB[i]
            val varI = max(0f, outA[i] - meanI * meanI)
            if (outVar != null) outVar[i] = varI
            val a = varI / (varI + eps)
            val b = meanI - a * meanI
            tmp2[i] = a
            outA[i] = b
        }

        // Smooth a -> outA, smooth b -> outB
        boxMean(outA, outB, tmp1, w, h, radius)
        boxMean(tmp2, outA, tmp1, w, h, radius)
    }

    private fun extractRowLinearLuma(pixels: IntArray, w: Int, y: Int): FloatArray {
        val row = FloatArray(w)
        val off = y * w
        for (x in 0 until w) {
            val c = pixels[off + x]
            val lr = SRGB_TO_LINEAR[(c ushr 16) and 0xFF]
            val lg = SRGB_TO_LINEAR[(c ushr 8) and 0xFF]
            val lb = SRGB_TO_LINEAR[c and 0xFF]
            row[x] = 0.2126f * lr + 0.7152f * lg + 0.0722f * lb
        }
        return row
    }

    private fun processStripeInPlace(
        pixels: IntArray,
        w: Int,
        h: Int,
        yStart: Int,
        yEnd: Int,
        topHalo: Array<FloatArray>,
        bottomHalo: Array<FloatArray>,
        pyramid: GuidedPyramid,
        metrics: SceneMetrics,
        cameraMode: Int,
        grainStrength: Float,
        controls: LegendaryAdjustments,
    ) {
        val invW = 1f / w.toFloat()
        val invH = 1f / h.toFloat()
        val aspect = w.toFloat() / h.toFloat()
        val aspectScaleX = if (aspect > 1f) 1f else aspect
        val aspectScaleY = if (aspect > 1f) 1f / aspect else 1f

        val bw = pyramid.bw
        val bh = pyramid.bh
        val invDs = pyramid.invDs
        val coarseA = pyramid.coarseA
        val coarseB = pyramid.coarseB
        val fineA = pyramid.fineA
        val fineB = pyramid.fineB
        val localVar = pyramid.localVar
        val halTight = pyramid.halTight
        val halWide = pyramid.halWide
        val halTintR = pyramid.halTintR
        val halTintG = pyramid.halTintG
        val halTintB = pyramid.halTintB

        // Camera optical parameters tuned to each Leica body & lens signature.
        val isM9 = cameraMode == CAMERA_M9
        val isM3 = cameraMode == CAMERA_M3
        val reliefGain = when (cameraMode) {
            CAMERA_M9 -> 0.32f      // Bold Kodak CCD 3D subject pop
            CAMERA_M3 -> 0.36f      // Sculptural Monopan B&W micro-relief
            else -> 0.24f           // Velvety M10-R editorial relief
        } * controls[CLARITY]
        val fineDetailGain = when (cameraMode) {
            CAMERA_M9 -> 0.14f
            CAMERA_M3 -> 0.22f
            else -> 0.25f           // 40MP Summicron-M crisp micro-texture
        } * controls[DETAIL]
        val mtfAcutanceGain = when (cameraMode) {
            CAMERA_M9 -> 0.12f
            CAMERA_M3 -> 0.19f
            else -> 0.22f           // Directional MTF optical restoration
        } * controls[SHARPNESS]
        val halTightGain = when (cameraMode) {
            CAMERA_M9 -> 0.075f
            CAMERA_M3 -> 0.055f
            else -> 0.036f
        } * controls[HALATION]
        val halWideGain = when (cameraMode) {
            CAMERA_M9 -> 0.068f
            CAMERA_M3 -> 0.048f
            else -> 0.028f
        } * controls[BLOOM]
        // Physical cos^4(theta) lens illumination falloff angle factor.
        val lensAngle = when (cameraMode) {
            CAMERA_M9 -> 0.44f      // Summilux-M 35/50 classic vignette
            CAMERA_M3 -> 0.48f      // Vintage M3 rangefinder optical falloff
            else -> 0.35f           // Modern Summicron-M APO gentle falloff
        }

        val strength = controls[STRENGTH]
        val skinProtection = controls[SKIN_PROTECTION]
        val colorDensity = controls[COLOR_DENSITY]
        val shadowLift = .28f * controls[SHADOW_LIFT]
        val highlightCompression = metrics.highlightCompress * controls[HIGHLIGHT_COMPRESSION]
        val vignette = controls[VIGNETTE]

        // Maintain a 5-row rolling buffer of original linear luma: [y-2, y-1, y, y+1, y+2]
        // so we can perform full 5x5 optical MTF acutance while writing output in-place.
        val ring = Array(5) { FloatArray(w) }
        fun fillRingSlot(slot: Int, rowY: Int) {
            val dst = ring[slot]
            when {
                rowY < yStart -> {
                    val idx = (rowY - (yStart - 2)).coerceIn(0, 1)
                    System.arraycopy(topHalo[idx], 0, dst, 0, w)
                }
                rowY >= yEnd -> {
                    val idx = (rowY - yEnd).coerceIn(0, 1)
                    System.arraycopy(bottomHalo[idx], 0, dst, 0, w)
                }
                else -> {
                    val off = rowY * w
                    for (x in 0 until w) {
                        val c = pixels[off + x]
                        val lr = SRGB_TO_LINEAR[(c ushr 16) and 0xFF]
                        val lg = SRGB_TO_LINEAR[(c ushr 8) and 0xFF]
                        val lb = SRGB_TO_LINEAR[c and 0xFF]
                        dst[x] = 0.2126f * lr + 0.7152f * lg + 0.0722f * lb
                    }
                }
            }
        }

        for (k in 0..4) {
            fillRingSlot(k, yStart - 2 + k)
        }
        var centerSlot = 2

        for (y in yStart until yEnd) {
            val rowOff = y * w
            val rM2 = ring[(centerSlot + 3) % 5]
            val rM1 = ring[(centerSlot + 4) % 5]
            val r0 = ring[centerSlot]
            val rP1 = ring[(centerSlot + 1) % 5]
            val rP2 = ring[(centerSlot + 2) % 5]

            val ny = ((y + 0.5f) * invH - 0.5f) * 2f * aspectScaleY
            val ny2 = ny * ny

            val fy = (y * invDs).coerceIn(0f, (bh - 1).toFloat())
            val y0 = fy.toInt()
            val y1 = min(y0 + 1, bh - 1)
            val wy = fy - y0
            val oneMinusWy = 1f - wy
            val bRow0 = y0 * bw
            val bRow1 = y1 * bw

            for (x in 0 until w) {
                val c = pixels[rowOff + x]
                val alpha = c and -0x1000000
                var lr = SRGB_TO_LINEAR[(c ushr 16) and 0xFF]
                var lg = SRGB_TO_LINEAR[(c ushr 8) and 0xFF]
                var lb = SRGB_TO_LINEAR[c and 0xFF]

                val linY = r0[x]
                val logY = ln((linY + LOG_EPS).toDouble()).toFloat()

                // Bilinear interpolation of dual-scale Guided Filter coefficients & halation fields.
                val fx = (x * invDs).coerceIn(0f, (bw - 1).toFloat())
                val x0 = fx.toInt()
                val x1 = min(x0 + 1, bw - 1)
                val wx = fx - x0
                val oneMinusWx = 1f - wx

                val i00 = bRow0 + x0
                val i10 = bRow0 + x1
                val i01 = bRow1 + x0
                val i11 = bRow1 + x1
                val w00 = oneMinusWx * oneMinusWy
                val w10 = wx * oneMinusWy
                val w01 = oneMinusWx * wy
                val w11 = wx * wy

                val cA = coarseA[i00] * w00 + coarseA[i10] * w10 + coarseA[i01] * w01 + coarseA[i11] * w11
                val cB = coarseB[i00] * w00 + coarseB[i10] * w10 + coarseB[i01] * w01 + coarseB[i11] * w11
                val fA = fineA[i00] * w00 + fineA[i10] * w10 + fineA[i01] * w01 + fineA[i11] * w11
                val fB = fineB[i00] * w00 + fineB[i10] * w10 + fineB[i01] * w01 + fineB[i11] * w11
                val lVar = localVar[i00] * w00 + localVar[i10] * w10 + localVar[i01] * w01 + localVar[i11] * w11

                // Edge-preserving log-luminance decomposition:
                //   baseCoarse = coarse illumination
                //   midRelief  = baseFine - baseCoarse (halo-free 3D subject form)
                //   fineTex    = logY - baseFine (optical micro-texture)
                val baseCoarse = cA * logY + cB
                val baseFine = fA * logY + fB
                val midRelief = (baseFine - baseCoarse).coerceIn(-0.65f, 0.65f)
                val fineTex = (logY - baseFine).coerceIn(-0.45f, 0.45f)

                // Stage 3: Skin-tone & smooth-surface variance protection mask.
                // Smooth low-variance surfaces (skin, clean sky) get damped micro-sharpening to avoid noise.
                val structConf = (lVar / (lVar + 0.008f)).coerceIn(0f, 1f)
                val skinMask = if (isM3) 0f else computeSkinMaskLinear(lr, lg, lb, linY) * skinProtection
                val texMask = ((0.18f + 0.82f * structConf) * (1f - 0.68f * skinMask)).coerceIn(0.12f, 1f)

                // Anti-ringing 5x5 dual-ring optical MTF micro-acutance restoration.
                val xm1 = if (x > 0) x - 1 else 0
                val xp1 = if (x + 1 < w) x + 1 else w - 1
                val xm2 = if (x > 1) x - 2 else 0
                val xp2 = if (x + 2 < w) x + 2 else w - 1
                val ring1 = (r0[xm1] + r0[xp1] + rM1[x] + rP1[x]) * 0.25f
                val ring2 = (rM1[xm1] + rM1[xp1] + rP1[xm1] + rP1[xp1] + r0[xm2] + r0[xp2] + rM2[x] + rP2[x]) * 0.125f
                val localBlur5 = 0.62f * ring1 + 0.38f * ring2
                val rawEdge = (linY - localBlur5) / (linY + 0.035f)
                // Soft hyperbolic clamp prevents bright/dark halos along hard step edges.
                val softEdge = (rawEdge / (1f + 3.2f * kotlin.math.abs(rawEdge))).coerceIn(-0.22f, 0.22f)

                // Stage 4a: Scene-adaptive Guided-Base local tone mapping in log-linear space.
                val baseLinY = max(0f, exp(baseCoarse.toDouble()).toFloat() - LOG_EPS)
                val baseSrgb = linearToSrgbFloat(baseLinY)
                val midWeight = (4f * baseSrgb * (1f - baseSrgb)).coerceIn(0f, 1f)
                val shadowRegion = ((0.34f - baseSrgb) * 3.0f).coerceIn(0f, 1f)
                val highRegion = ((baseSrgb - 0.62f) * 2.6f).coerceIn(0f, 1f)

                val baseLogShift = when (cameraMode) {
                    CAMERA_M9 -> {
                        // Deep Authentic black anchor + luminous mid-high presence + smooth highlight knee.
                        val toeAnchor = -0.10f * shadowRegion * (1f - 0.55f * metrics.lowKeyBoost)
                        val hiKnee = -0.075f * highRegion * highlightCompression
                        toeAnchor + hiKnee
                    }
                    CAMERA_M3 -> {
                        // Ansel Adams Zone-System compression: deep obsidian Zone II, rich Zone V-VII.
                        val toeAnchor = -0.14f * shadowRegion * (1f - 0.45f * metrics.lowKeyBoost)
                        val hiSilver = -0.06f * highRegion * highlightCompression
                        toeAnchor + hiSilver
                    }
                    else -> {
                        // M10-R 40MP high-DR local tone mapping: clean shadow detail recovery + velvety shoulder.
                        val shadowRec = 0.095f * shadowRegion * (1f - shadowRegion * 0.45f) * metrics.shadowLiftScale
                        val hiShoulder = -0.070f * highRegion * highlightCompression
                        shadowRec + hiShoulder
                    }
                }

                val targetLogY = baseCoarse + baseLogShift + shadowLift * shadowRegion +
                    midRelief * (1f + reliefGain * (0.45f + 0.55f * midWeight) * (1f - 0.35f * skinMask)) +
                    fineTex * (1f + fineDetailGain * texMask) +
                    softEdge * mtfAcutanceGain * texMask

                val targetLinY = max(0f, exp(targetLogY.toDouble()).toFloat() - LOG_EPS)
                val gainY = if (linY > 0.0004f) (targetLinY / linY).coerceIn(0.45f, 1.95f) else 1f
                lr *= gainY
                lg *= gainY
                lb *= gainY

                // Stage 4b: Camera-specific linear-light CFA spectral matrix & color volume sculpture.
                if (isM3) {
                    // Panchromatic Monopan 50 orange-yellow spectral filter response in linear light.
                    var mono = (0.46f * lr + 0.44f * lg + 0.10f * lb).coerceAtLeast(0f)
                    // Filmic Hurter-Driffield characteristic S-curve in linear-perceptual space.
                    val s = m3ZoneCurve(linearToSrgbFloat(mono))
                    mono = srgbFloatToLinear(s)
                    // Subtle warm selenium-silver midtone whisper.
                    val mw = (4f * s * (1f - s)).coerceIn(0f, 1f)
                    lr = mono * (1f + 0.022f * mw)
                    lg = mono * (1f + 0.006f * mw)
                    lb = mono * (1f - 0.028f * mw)
                } else if (isM9) {
                    // Kodak KAF-18500 CCD 3x3 linear-light spectral cross-talk matrix:
                    // Deepens crimson & cobalt dye separation, restrains synthetic phone neon greens.
                    val mr = 1.075f * lr - 0.055f * lg - 0.020f * lb
                    val mg = -0.018f * lr + 1.012f * lg + 0.006f * lb
                    val mb = -0.024f * lr - 0.048f * lg + 1.072f * lb
                    lr = max(0f, mr)
                    lg = max(0f, mg)
                    lb = max(0f, mb)

                    // Linear-light chromatic density & classic Kodak warm-ivory / cool-slate split.
                    val curY = 0.2126f * lr + 0.7152f * lg + 0.0722f * lb
                    val perY = linearToSrgbFloat(curY)
                    val redPure = ((lr - max(lg, lb)) / (curY + 0.06f)).coerceIn(0f, 1f)
                    val bluePure = ((lb - max(lr, lg)) / (curY + 0.06f)).coerceIn(0f, 1f)
                    val greenPure = ((lg - max(lr, lb)) / (curY + 0.06f)).coerceIn(0f, 1f)

                    // Deepen CCD dye density on pure reds and cobalt blues; keep skin natural.
                    val density = 1f - (0.085f * bluePure + 0.055f * redPure * (1f - 0.7f * skinMask))
                    val chroma = (1.06f + 0.08f * redPure * (1f - 0.75f * skinMask) + 0.06f * bluePure - 0.06f * greenPure) * colorDensity
                    lr = max(0f, (curY + (lr - curY) * chroma) * density)
                    lg = max(0f, (curY + (lg - curY) * (chroma * 0.97f)) * density)
                    lb = max(0f, (curY + (lb - curY) * (chroma * 1.02f)) * density)

                    // Cool-slate shadow depth & warm golden-amber highlight sheen in linear light.
                    val sh = ((0.35f - perY) * 2.8f).coerceIn(0f, 1f)
                    val hi = ((perY - 0.55f) * 2.2f).coerceIn(0f, 1f)
                    lr = lr * (1f + 0.042f * hi - 0.025f * sh)
                    lg = lg * (1f + 0.014f * hi - 0.008f * sh)
                    lb = lb * (1f - 0.048f * hi + 0.045f * sh)
                } else {
                    // Leica M10-R 40MP CMOS editorial 3x3 linear-light color matrix:
                    // Refined ruby & neutral luminous whites, natural olive-emerald foliage.
                    val mr = 1.042f * lr - 0.030f * lg - 0.012f * lb
                    val mg = -0.008f * lr + 1.004f * lg + 0.004f * lb
                    val mb = -0.012f * lr - 0.024f * lg + 1.036f * lb
                    lr = max(0f, mr)
                    lg = max(0f, mg)
                    lb = max(0f, mb)

                    val curY = 0.2126f * lr + 0.7152f * lg + 0.0722f * lb
                    val perY = linearToSrgbFloat(curY)
                    val redPure = ((lr - max(lg, lb)) / (curY + 0.06f)).coerceIn(0f, 1f)
                    val greenPure = ((lg - max(lr, lb)) / (curY + 0.06f)).coerceIn(0f, 1f)
                    val bluePure = ((lb - max(lr, lg)) / (curY + 0.06f)).coerceIn(0f, 1f)

                    val chroma = (1.035f + 0.045f * redPure * (1f - 0.7f * skinMask) + 0.035f * bluePure - 0.05f * greenPure) * colorDensity
                    lr = max(0f, curY + (lr - curY) * chroma)
                    lg = max(0f, curY + (lg - curY) * (chroma * 0.985f))
                    lb = max(0f, curY + (lb - curY) * chroma)

                    // Subtle porcelain-warm highlight & crisp neutral-cool shadow separation.
                    val sh = ((0.30f - perY) * 3.0f).coerceIn(0f, 1f)
                    val hi = ((perY - 0.60f) * 2.5f).coerceIn(0f, 1f)
                    lr = lr * (1f + 0.024f * hi - 0.012f * sh)
                    lg = lg * (1f + 0.010f * hi)
                    lb = lb * (1f - 0.022f * hi + 0.022f * sh)
                }

                // Stage 5a: Dual-radius physical linear-light specular halation bloom.
                val hT = halTight[i00] * w00 + halTight[i10] * w10 + halTight[i01] * w01 + halTight[i11] * w11
                val hW = halWide[i00] * w00 + halWide[i10] * w10 + halWide[i01] * w01 + halWide[i11] * w11
                if (hT > 0.0005f || hW > 0.0005f) {
                    val invHW = 1f / max(hW, 0.001f)
                    val tR = ((halTintR[i00] * w00 + halTintR[i10] * w10 + halTintR[i01] * w01 + halTintR[i11] * w11) * invHW).coerceIn(0.6f, 1.35f)
                    val tG = ((halTintG[i00] * w00 + halTintG[i10] * w10 + halTintG[i01] * w01 + halTintG[i11] * w11) * invHW).coerceIn(0.6f, 1.35f)
                    val tB = ((halTintB[i00] * w00 + halTintB[i10] * w10 + halTintB[i01] * w01 + halTintB[i11] * w11) * invHW).coerceIn(0.6f, 1.35f)
                    val tightAmt = hT * halTightGain
                    val wideAmt = hW * halWideGain
                    if (isM3) {
                        val glow = tightAmt + wideAmt
                        lr += glow * 1.01f
                        lg += glow
                        lb += glow * 0.98f
                    } else if (isM9) {
                        // Warm film-base red-amber scatter on M9 wide halation.
                        lr += tightAmt * tR + wideAmt * (tR * 1.16f)
                        lg += tightAmt * tG + wideAmt * (tG * 0.96f)
                        lb += tightAmt * tB + wideAmt * (tB * 0.78f)
                    } else {
                        lr += tightAmt * tR + wideAmt * (tR * 1.04f)
                        lg += tightAmt * tG + wideAmt * tG
                        lb += tightAmt * tB + wideAmt * (tB * 0.94f)
                    }
                }

                // Stage 5b: Physical cos^4(theta) Summilux-M / Summicron-M radial lens illumination falloff.
                val nx = ((x + 0.5f) * invW - 0.5f) * 2f * aspectScaleX
                val rad2 = nx * nx + ny2
                if (rad2 > 0.04f) {
                    val theta = sqrt(rad2) * lensAngle
                    val cTheta = cos(theta.toDouble()).toFloat()
                    val c2 = cTheta * cTheta
                    val falloff = (c2 * c2).coerceIn(0.62f, 1f)
                    val vig = if (vignette == 1f) falloff else 1f - (1f - falloff) * vignette
                    lr *= vig
                    lg *= vig
                    lb *= vig
                }

                // Filmic linear-light highlight shoulder compression (prevents hard channel clipping & hue shift).
                lr = filmicHighlightRoll(lr, if (isM9) 0.78f else 0.82f)
                lg = filmicHighlightRoll(lg, if (isM9) 0.78f else 0.82f)
                lb = filmicHighlightRoll(lb, if (isM9) 0.78f else 0.82f)

                // Exact OETF back to perceptual sRGB for final optical tone-anchor & physical grain.
                var sr = linearToSrgbFloat(lr)
                var sg = linearToSrgbFloat(lg)
                var sb = linearToSrgbFloat(lb)

                if (!isM3) {
                    if (isM9) {
                        sr = m9FinalToneCurve(sr)
                        sg = m9FinalToneCurve(sg)
                        sb = m9FinalToneCurve(sb)
                    } else {
                        sr = m10rFinalToneCurve(sr)
                        sg = m10rFinalToneCurve(sg)
                        sb = m10rFinalToneCurve(sb)
                    }
                }

                // Stage 6: Two-scale Hurter-Driffield density-modulated physical grain.
                if (grainStrength > 0f) {
                    val yNow = (0.2627f * sr + 0.6780f * sg + 0.0593f * sb).coerceIn(0f, 1f)
                    // Hurter-Driffield grain envelope: peaks in Zone IV-VI midtones, tapers in D-max & specular white.
                    val hdEnv = (4f * yNow * (1f - yNow)).pow(0.62f) * (0.72f + 0.48f * (1f - yNow))
                    val fineN = fastTriangularNoise(x, y, 0x27D4EB2D)
                    val clumpN = fastTriangularNoise(x ushr 1, y ushr 1, 0x165667B1)
                    val grain = (0.64f * fineN + 0.36f * clumpN) * grainStrength * hdEnv
                    if (isM9) {
                        // Subtle organic CCD/dye micro-variation on M9.
                        val chromaN = fastTriangularNoise(x ushr 1, y ushr 1, 0x517CC1B7) * grainStrength * 0.16f * hdEnv
                        sr += grain + chromaN
                        sg += grain
                        sb += grain - chromaN * 0.8f
                    } else {
                        sr += grain
                        sg += grain
                        sb += grain
                    }
                }

                if (strength < 1f) {
                    val original = (1f - strength) / 255f
                    sr = ((c ushr 16) and 255) * original + strength * sr.coerceIn(0f, 1f)
                    sg = ((c ushr 8) and 255) * original + strength * sg.coerceIn(0f, 1f)
                    sb = (c and 255) * original + strength * sb.coerceIn(0f, 1f)
                }
                val ri = (sr.coerceIn(0f, 1f) * 255f + 0.5f).toInt()
                val gi = (sg.coerceIn(0f, 1f) * 255f + 0.5f).toInt()
                val bi = (sb.coerceIn(0f, 1f) * 255f + 0.5f).toInt()
                pixels[rowOff + x] = alpha or (ri shl 16) or (gi shl 8) or bi
            }

            // Advance 5-row rolling luma buffer for next row (reuse oldest slot `y - 2` for `y + 3`).
            if (y + 1 < yEnd) {
                val reuseSlot = (centerSlot + 3) % 5
                fillRingSlot(reuseSlot, y + 3)
                centerSlot = (centerSlot + 1) % 5
            }
        }
    }

    /**
     * Perceptual linear-light skin-tone probability in [0, 1] used to protect facial skin
     * from excessive micro-acutance and dye oversaturation.
     */
    private fun computeSkinMaskLinear(lr: Float, lg: Float, lb: Float, linY: Float): Float {
        if (linY < 0.015f || linY > 0.88f || lr <= lg || lg <= lb) return 0f
        val rgRatio = lr / max(lg, 0.001f)
        val gbRatio = lg / max(lb, 0.001f)
        if (rgRatio !in 1.06f..2.35f || gbRatio !in 1.04f..2.45f) return 0f
        val rgScore = (1f - kotlin.math.abs(rgRatio - 1.48f) / 0.85f).coerceIn(0f, 1f)
        val gbScore = (1f - kotlin.math.abs(gbRatio - 1.45f) / 0.95f).coerceIn(0f, 1f)
        return (rgScore * gbScore).coerceIn(0f, 1f)
    }

    private fun filmicHighlightRoll(v: Float, knee: Float): Float {
        if (v <= knee) return max(0f, v)
        val over = v - knee
        val span = 1f - knee
        // Smooth asymptotic shoulder compressing arbitrary linear highlights > 1.0 cleanly into [knee, 1.0].
        return knee + span * (over / (over + span))
    }

    private fun m9FinalToneCurve(v: Float): Float {
        val x = v.coerceIn(0f, 1f)
        val toe = x - 0.018f * x * (1f - x) * (1f - x) * (1f - x) * 5.8f
        val s = toe + 0.032f * kotlin.math.sin((toe * 2.0 - 1.0) * Math.PI).toFloat() * 0.5f
        return s.coerceIn(0f, 1f)
    }

    private fun m10rFinalToneCurve(v: Float): Float {
        val x = v.coerceIn(0f, 1f)
        val s = x + 0.022f * kotlin.math.sin((x * 2.0 - 1.0) * Math.PI).toFloat() * 0.5f
        return s.coerceIn(0f, 1f)
    }

    private fun m3ZoneCurve(v: Float): Float {
        val x = v.coerceIn(0f, 1f)
        val toe = x - 0.026f * x * (1f - x) * (1f - x) * (1f - x) * 6.8f
        val s = toe + 0.056f * kotlin.math.sin((toe * 2.0 - 1.0) * Math.PI).toFloat() * 0.5f
        return s.coerceIn(0f, 1f)
    }

    private fun linearToSrgbFloat(l: Float): Float {
        val clamped = l.coerceIn(0f, 1f)
        val idx = (clamped * OETF_LUT_SIZE + 0.5f).toInt().coerceIn(0, OETF_LUT_SIZE)
        return LINEAR_TO_SRGB_U8[idx] * (1f / 255f)
    }

    private fun srgbFloatToLinear(s: Float): Float {
        val clamped = s.coerceIn(0f, 1f)
        val idx = (clamped * 255f + 0.5f).toInt().coerceIn(0, 255)
        return SRGB_TO_LINEAR[idx]
    }

    private fun applyTwoScaleOrganicGrainInPlace(
        pixels: IntArray,
        w: Int,
        h: Int,
        strength: Float,
        chromaHint: Boolean,
    ) {
        for (y in 0 until h) {
            val rowOff = y * w
            for (x in 0 until w) {
                val c = pixels[rowOff + x]
                val a = c and -0x1000000
                var r = ((c ushr 16) and 0xFF) * (1f / 255f)
                var g = ((c ushr 8) and 0xFF) * (1f / 255f)
                var b = (c and 0xFF) * (1f / 255f)
                val yNow = (0.2627f * r + 0.6780f * g + 0.0593f * b).coerceIn(0f, 1f)
                val hdEnv = (4f * yNow * (1f - yNow)).pow(0.62f) * (0.72f + 0.48f * (1f - yNow))
                val fineN = fastTriangularNoise(x, y, 0x27D4EB2D)
                val clumpN = fastTriangularNoise(x ushr 1, y ushr 1, 0x165667B1)
                val grain = (0.64f * fineN + 0.36f * clumpN) * strength * hdEnv
                if (chromaHint) {
                    val cn = fastTriangularNoise(x ushr 1, y ushr 1, 0x517CC1B7) * strength * 0.16f * hdEnv
                    r = (r + grain + cn).coerceIn(0f, 1f)
                    g = (g + grain).coerceIn(0f, 1f)
                    b = (b + grain - cn * 0.8f).coerceIn(0f, 1f)
                } else {
                    r = (r + grain).coerceIn(0f, 1f)
                    g = (g + grain).coerceIn(0f, 1f)
                    b = (b + grain).coerceIn(0f, 1f)
                }
                pixels[rowOff + x] = a or
                    ((r * 255f + 0.5f).toInt() shl 16) or
                    ((g * 255f + 0.5f).toInt() shl 8) or
                    (b * 255f + 0.5f).toInt()
            }
        }
    }

    private fun fastTriangularNoise(x: Int, y: Int, seed: Int): Float {
        var h1 = (x * 374761393) xor (y * 668265263) xor seed
        h1 = (h1 xor (h1 ushr 13)) * 1274126177
        h1 = h1 xor (h1 ushr 16)
        val u1 = (h1 and 0xFFFF) * (1f / 65535f)
        val u2 = ((h1 ushr 16) and 0xFFFF) * (1f / 65535f)
        return (u1 + u2) - 1f
    }

    /** Single-pass separable box mean for exact O(W*H) Fast Guided Filter window statistics. */
    private fun boxMean(src: FloatArray, dst: FloatArray, tmp: FloatArray, w: Int, h: Int, radius: Int) {
        if (radius <= 0 || w <= 1 || h <= 1) {
            System.arraycopy(src, 0, dst, 0, w * h)
            return
        }
        boxBlurH(src, tmp, w, h, radius)
        boxBlurV(tmp, dst, w, h, radius)
    }

    /** Two-pass separable box blur approximating a clean Gaussian PSF in O(W*H). */
    private fun boxBlur2Pass(data: FloatArray, tmp: FloatArray, w: Int, h: Int, radius: Int) {
        if (radius <= 0 || w <= 1 || h <= 1) return
        repeat(2) {
            boxBlurH(data, tmp, w, h, radius)
            boxBlurV(tmp, data, w, h, radius)
        }
    }

    private fun boxBlurH(src: FloatArray, dst: FloatArray, w: Int, h: Int, r: Int) {
        val inv = 1f / (2 * r + 1)
        for (y in 0 until h) {
            val row = y * w
            var sum = src[row] * (r + 1)
            for (k in 1..r) sum += src[row + min(k, w - 1)]
            for (x in 0 until w) {
                dst[row + x] = sum * inv
                val addIdx = min(x + r + 1, w - 1)
                val subIdx = max(x - r, 0)
                sum += src[row + addIdx] - src[row + subIdx]
            }
        }
    }

    private fun boxBlurV(src: FloatArray, dst: FloatArray, w: Int, h: Int, r: Int) {
        val inv = 1f / (2 * r + 1)
        for (x in 0 until w) {
            var sum = src[x] * (r + 1)
            for (k in 1..r) sum += src[min(k, h - 1) * w + x]
            for (y in 0 until h) {
                dst[y * w + x] = sum * inv
                val addY = min(y + r + 1, h - 1)
                val subY = max(y - r, 0)
                sum += src[addY * w + x] - src[subY * w + x]
            }
        }
    }

    private fun isNativeRefineReady(loader: ClassLoader): Boolean = runCatching {
        val legendDir = Class.forName("ov.f", false, loader)
            .getDeclaredMethod("d").invoke(null) as? String
        val monopanDir = Class.forName("vq.j", false, loader)
            .getDeclaredMethod("e").invoke(null) as? String
        return@runCatching (!legendDir.isNullOrEmpty() && !monopanDir.isNullOrEmpty())
    }.getOrDefault(false)

    private fun tryRunNativeLegendRefine(
        bitmap: Bitmap,
        cameraMode: Int,
        loader: ClassLoader,
        log: (String) -> Unit,
    ): Bitmap? = runCatching {
        val protoBytes = MediaEditorLegendaryContainer.buildM9MsgProtobuf(
            imgName = "IMG_LOCAL.jpg",
            width = bitmap.width,
            height = bitmap.height,
            orientDeg = 0,
        )
        val processorClass = Class.forName("ov.g", false, loader)
        val ctor = processorClass.getDeclaredConstructor(Int::class.javaPrimitiveType!!)
        val initMethod = processorClass.getDeclaredMethod("a", ByteArray::class.java)
        val processMethod = processorClass.getDeclaredMethod("b", Bitmap::class.java)
        val releaseMethod = processorClass.getDeclaredMethod("c")
        val proc = ctor.newInstance(cameraMode)
        try {
            val ok = initMethod.invoke(proc, protoBytes) as? Boolean == true
            if (!ok) {
                log("Native OpenCL liblegendrefine init returned false for camera=$cameraMode; using computational grain")
                return@runCatching null
            }
            processMethod.invoke(proc, bitmap) as? Bitmap
        } finally {
            runCatching { releaseMethod.invoke(proc) }
        }
    }.onFailure { err ->
        log("Native OpenCL liblegendrefine skipped for camera=$cameraMode: ${err.javaClass.simpleName}: ${err.message}")
    }.getOrNull()
}
