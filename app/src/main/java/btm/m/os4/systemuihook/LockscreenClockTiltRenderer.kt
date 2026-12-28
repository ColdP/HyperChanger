// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 btm_m
package btm.m.os4.systemuihook

import android.graphics.Camera
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathIterator
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import java.lang.ref.WeakReference
import java.util.Collections
import java.util.WeakHashMap
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.tan

/**
 * Shared 3D perspective + vertical slope + subtle extrusion renderer for AllInOne TimeView glyphs.
 *
 * Key guarantees:
 * 1. Single world-space Matrix anchored at the shared AllInOneBase clock box center so mHourView,
 *    mColonView, and mMinuteView project onto the exact same 3D plane.
 * 2. Conic-free projective path flattening via PathIterator so native Xiaomi MiGlass (柔光玻璃)
 *    never receives rational conics (which cause triangular white fractures on curved digits).
 * 3. 3D extrusion renders on the parent ViewGroup's background behind all TimeViews so it never
 *    contaminates TimeView's View-level MiGlass RenderNode.
 * 4. Tracks projected visual bounds per AllInOneBase for Date, Signature, and Widget avoidance.
 */
internal object LockscreenClockTiltRenderer {
    private const val EXTRUSION_STEPS = 7
    private const val MAX_FLATTEN_SEG_PX = 3.5f
    private const val MIN_EDGE_LEN_PX = 0.15f

    private val mainHandler = Handler(Looper.getMainLooper())
    private val viewTiltSig = Collections.synchronizedMap(WeakHashMap<View, Int>())
    private val extrusions = Collections.synchronizedMap(WeakHashMap<View, ExtrusionSnapshot>())
    private val parentDrawables = Collections.synchronizedMap(WeakHashMap<ViewGroup, ClockTiltExtrusionDrawable>())
    private val tiltedClockBounds = Collections.synchronizedMap(WeakHashMap<View, RectF>())

    private val camera = Camera()
    private val frontScratchPath = Path()
    private val iterPts = FloatArray(8)
    private val iterMapped = FloatArray(2)
    private val scratchFrontVals = FloatArray(9)
    private val scratchBackVals = FloatArray(9)
    private val scratchInterpVals = FloatArray(9)

    private class ExtrusionSnapshot(
        val textPath: Path = Path(),
        val colonPath: Path = Path(),
        val minuteOnlyPath: Path = Path(),
        val frontLocalMatrix: Matrix = Matrix(),
        val backLocalMatrix: Matrix = Matrix(),
        val frontColonMatrix: Matrix = Matrix(),
        val backColonMatrix: Matrix = Matrix(),
        val frontMinuteMatrix: Matrix = Matrix(),
        val backMinuteMatrix: Matrix = Matrix(),
        var splitActive: Boolean = false,
        var drawTextX: Float = 0f,
        var drawTextY: Float = 0f,
        var colonAdvanceWidth: Float = 0f,
        var fontAlpha: Float = 1f,
        var colonAlpha: Float = 1f,
        var bodyColor: Int = Color.WHITE,
        var isGlass: Boolean = false,
        var depthNorm: Float = 0f,
        var lastSig: Long = 0L,
        val tempBounds: RectF = RectF(),
    )

    fun clearView(view: View) {
        viewTiltSig.remove(view)
        val removed = extrusions.remove(view)
        if (removed != null) {
            val parent = view.parent as? ViewGroup ?: return
            detachIfUnused(parent)
        }
    }

    /** 跟随组件（mTextArea 日期行 / mSignatureTextContainer 签名行）的 3D 世界矩阵；
     *  由父容器 drawChild 变换整个子 View（含背景/裁剪），与时钟数字同一套世界矩阵。 */
    private val componentRowMatrix = Collections.synchronizedMap(WeakHashMap<View, Matrix>())
    private val componentRowWorld = Collections.synchronizedMap(WeakHashMap<View, Matrix>())
    private val lastClockRect = Collections.synchronizedMap(WeakHashMap<View, RectF>())
    private val lastClockParams = Collections.synchronizedMap(WeakHashMap<View, ClockTilt3dParams>())

    fun getComponentRowMatrix(row: View): Matrix? = componentRowMatrix[row]
    fun getComponentRowWorld(row: View): Matrix? = componentRowWorld[row]
    fun clearAllFollowRows() {
        componentRowMatrix.clear()
        componentRowWorld.clear()
    }
    fun recordClockTilt(clockRoot: View, rect: RectF, params: ClockTilt3dParams) {
        lastClockRect[clockRoot] = RectF(rect)
        lastClockParams[clockRoot] = params
    }
    fun clearClockTilt(clockRoot: View) {
        lastClockRect.remove(clockRoot)
        lastClockParams.remove(clockRoot)
    }
    fun lastClockTilt(clockRoot: View): Pair<RectF, ClockTilt3dParams>? {
        val r = lastClockRect[clockRoot] ?: return null
        val p = lastClockParams[clockRoot] ?: return null
        return RectF(r) to p
    }

    /**
     * 组件行跟随时钟 3D 形变：用与时钟数字完全相同的 frontWorld 矩阵，
     * 并存一份「行局部坐标」版本（buildLocalMatrix(world, row.left, row.top)），
     * 使整个容器（文字 + 背景 + 裁剪）一起斜，且斜率严格贴着时钟上边。
     */
    fun applyComponentRowTilt(
        row: View,
        clockRect: RectF,
        canvasW: Float,
        params: ClockTilt3dParams,
    ) {
        val world = buildWorldMatrix(clockRect, canvasW, params.normalized())
        componentRowWorld[row] = world
        componentRowMatrix[row] = buildLocalMatrix(world, row.left.toFloat(), row.top.toFloat())
    }

    fun clearComponentRowTilt(row: View) {
        componentRowMatrix.remove(row)
        componentRowWorld.remove(row)
    }

    fun tiltKeySuffix(view: View): String {
        val sig = viewTiltSig[view] ?: return ""
        return "#tilt:$sig"
    }

    fun recordTiltedClockBounds(clockRoot: View, bounds: RectF) {
        if (!bounds.left.isFinite() || !bounds.top.isFinite() || !bounds.right.isFinite() || !bounds.bottom.isFinite()) {
            return
        }
        synchronized(tiltedClockBounds) {
            val existing = tiltedClockBounds[clockRoot]
            if (existing != null) {
                existing.set(bounds)
            } else {
                tiltedClockBounds[clockRoot] = RectF(bounds)
            }
        }
    }

    fun clearClockBounds(clockRoot: View) {
        tiltedClockBounds.remove(clockRoot)
    }

    fun getTiltedClockBounds(clockRoot: View): RectF? {
        val bounds = synchronized(tiltedClockBounds) { tiltedClockBounds[clockRoot] } ?: return null
        return RectF(bounds)
    }

    fun hasAnyActiveTilt(): Boolean = synchronized(tiltedClockBounds) {
        tiltedClockBounds.isNotEmpty()
    }

    /**
     * Computes the tight 2D bounding box enclosing all projected corners of the tilted clock
     * (including extruded back-face corners when depthNorm > 0).
     */
    fun computeProjectedClockBounds(
        clockRect: RectF,
        canvasW: Float,
        params: ClockTilt3dParams,
        density: Float,
    ): RectF {
        val norm = params.normalized()
        val frontWorld = buildWorldMatrix(clockRect, canvasW, norm)
        val pts = floatArrayOf(
            clockRect.left, clockRect.top,
            clockRect.right, clockRect.top,
            clockRect.right, clockRect.bottom,
            clockRect.left, clockRect.bottom,
        )
        frontWorld.mapPoints(pts)
        var minX = Float.POSITIVE_INFINITY
        var minY = Float.POSITIVE_INFINITY
        var maxX = Float.NEGATIVE_INFINITY
        var maxY = Float.NEGATIVE_INFINITY
        for (i in 0 until 4) {
            val x = pts[i * 2]
            val y = pts[i * 2 + 1]
            if (x.isFinite() && y.isFinite()) {
                if (x < minX) minX = x
                if (x > maxX) maxX = x
                if (y < minY) minY = y
                if (y > maxY) maxY = y
            }
        }
        if (norm.depthNorm > 0.01f) {
            val backWorld = buildBackWorldMatrix(clockRect, canvasW, norm, density)
            val backPts = floatArrayOf(
                clockRect.left, clockRect.top,
                clockRect.right, clockRect.top,
                clockRect.right, clockRect.bottom,
                clockRect.left, clockRect.bottom,
            )
            backWorld.mapPoints(backPts)
            for (i in 0 until 4) {
                val x = backPts[i * 2]
                val y = backPts[i * 2 + 1]
                if (x.isFinite() && y.isFinite()) {
                    if (x < minX) minX = x
                    if (x > maxX) maxX = x
                    if (y < minY) minY = y
                    if (y > maxY) maxY = y
                }
            }
        }
        return if (minX.isFinite() && minY.isFinite() && maxX.isFinite() && maxY.isFinite()) {
            RectF(minX, minY, maxX, maxY)
        } else {
            RectF(clockRect)
        }
    }

    /**
     * Builds the shared world-space 3D perspective + slope Matrix for a clock box.
     * - Positive yawDeg: left side closer/larger, right side farther/smaller.
     * - Negative yawDeg: right side closer/larger, left side farther/smaller.
     * - Positive slopeDeg: baseline slopes down-right (vertical strokes stay upright).
     * - Negative slopeDeg: baseline slopes up-right (vertical strokes stay upright).
     */
    fun buildWorldMatrix(
        clockRect: RectF,
        canvasW: Float,
        params: ClockTilt3dParams,
        zOffsetWorldPx: Float = 0f,
        extraBiasX: Float = 0f,
        extraBiasY: Float = 0f,
    ): Matrix {
        val cx = clockRect.centerX()
        val cy = clockRect.centerY()
        val clockW = clockRect.width().coerceAtLeast(100f)
        val clockH = clockRect.height().coerceAtLeast(80f)
        val yaw = params.yawDeg
        val slope = params.slopeDeg

        // Camera distance in Android Camera units (1 unit == 72px) keeps w strictly positive.
        val camDistUnits = -(max(clockW, clockH) * 1.8f) / 72f
        val matrix = Matrix()
        synchronized(camera) {
            camera.save()
            camera.setLocation(0f, 0f, camDistUnits)
            if (zOffsetWorldPx != 0f) {
                camera.translate(0f, 0f, zOffsetWorldPx)
            }
            camera.rotateY(yaw)
            camera.getMatrix(matrix)
            camera.restore()
        }

        matrix.preTranslate(-cx, -cy)
        // Gently compensate horizontal foreshortening so wide yaw angles remain bold & readable.
        val cosYaw = cos(Math.toRadians(yaw.toDouble())).toFloat().coerceAtLeast(0.55f)
        val xComp = (1f / (0.68f + 0.32f * cosYaw)).coerceIn(1f, 1.18f)
        matrix.postScale(xComp, 1f)
        matrix.postTranslate(cx, cy)

        if (abs(slope) > 0.01f) {
            val tanSlope = tan(Math.toRadians(slope.toDouble())).toFloat()
            matrix.postSkew(0f, tanSlope, cx, cy)
        }
        if (extraBiasX != 0f || extraBiasY != 0f) {
            matrix.postTranslate(extraBiasX, extraBiasY)
        }

        // Prevent extreme tilt angles from clipping outside the horizontal viewport.
        if (canvasW > 64f && zOffsetWorldPx == 0f && extraBiasX == 0f && extraBiasY == 0f) {
            val safeScale = computeHorizontalClampScale(clockRect, matrix, canvasW, cx)
            if (safeScale < 0.995f) {
                matrix.postScale(safeScale, safeScale, cx, cy)
            }
        }
        // 3D 透视（Camera.rotateY）会让投影包围盒中心偏离旋转中心
        //（真机 1440 宽、yaw=24°：投影中心 656.6 vs 屏幕中心 719，左偏 62px）。
        // 按投影包围盒中心补一次水平平移，保证收窄后仍居中排版。
        if (canvasW > 64f && zOffsetWorldPx == 0f && extraBiasX == 0f && extraBiasY == 0f) {
            val corners = floatArrayOf(
                clockRect.left, clockRect.top,
                clockRect.right, clockRect.top,
                clockRect.right, clockRect.bottom,
                clockRect.left, clockRect.bottom,
            )
            matrix.mapPoints(corners)
            var minX = Float.POSITIVE_INFINITY
            var maxX = Float.NEGATIVE_INFINITY
            for (i in 0 until 4) {
                val x = corners[i * 2]
                if (!x.isFinite()) return matrix
                if (x < minX) minX = x
                if (x > maxX) maxX = x
            }
            val projectedCenter = (minX + maxX) / 2f
            val desiredCenter = canvasW / 2f
            val dx = desiredCenter - projectedCenter
            if (abs(dx) > 0.5f) matrix.postTranslate(dx, 0f)
        }
        return matrix
    }

    private fun buildBackWorldMatrix(
        clockRect: RectF,
        canvasW: Float,
        norm: ClockTilt3dParams,
        density: Float,
    ): Matrix {
        val clockW = clockRect.width().coerceAtLeast(100f)
        val clockH = clockRect.height().coerceAtLeast(80f)
        val maxDepthPx = (28f * density).coerceAtLeast(14f)
        val depthWorldPx = (norm.depthNorm * min(clockW, clockH) * 0.14f).coerceIn(0f, maxDepthPx)
        val nearPureSlope = abs(norm.yawDeg) < 4f
        val biasX = if (nearPureSlope) -depthWorldPx * 0.35f else 0f
        val biasY = if (nearPureSlope) depthWorldPx * 0.25f else 0f

        val backWorld = buildWorldMatrix(
            clockRect = clockRect,
            canvasW = canvasW,
            params = norm,
            zOffsetWorldPx = depthWorldPx,
            extraBiasX = biasX,
            extraBiasY = biasY,
        )
        // Apply same horizontal clamp scale to back face if front face was clamped.
        val cx = clockRect.centerX()
        val cy = clockRect.centerY()
        val frontUnclamped = buildWorldMatrix(clockRect, Float.MAX_VALUE, norm)
        val clampScale = computeHorizontalClampScale(clockRect, frontUnclamped, canvasW, cx)
        if (clampScale < 0.995f) {
            backWorld.postScale(clampScale, clampScale, cx, cy)
        }
        return backWorld
    }

    private fun computeHorizontalClampScale(
        clockRect: RectF,
        matrix: Matrix,
        canvasW: Float,
        cx: Float,
    ): Float {
        val pts = floatArrayOf(
            clockRect.left, clockRect.top,
            clockRect.right, clockRect.top,
            clockRect.right, clockRect.bottom,
            clockRect.left, clockRect.bottom,
        )
        matrix.mapPoints(pts)
        var minX = Float.POSITIVE_INFINITY
        var maxX = Float.NEGATIVE_INFINITY
        for (i in 0 until 4) {
            val x = pts[i * 2]
            val y = pts[i * 2 + 1]
            if (!x.isFinite() || !y.isFinite()) return 1f
            if (x < minX) minX = x
            if (x > maxX) maxX = x
        }
        val margin = 8f
        val leftOverflow = if (minX < margin) (cx - margin) / (cx - minX).coerceAtLeast(1f) else 1f
        val rightOverflow = if (maxX > canvasW - margin) ((canvasW - margin) - cx) / (maxX - cx).coerceAtLeast(1f) else 1f
        return min(leftOverflow, rightOverflow).coerceIn(0.65f, 1f)
    }

    fun buildLocalMatrix(worldMatrix: Matrix, offsetX: Float, offsetY: Float): Matrix =
        Matrix(worldMatrix).apply {
            preTranslate(offsetX, offsetY)
            postTranslate(-offsetX, -offsetY)
        }

    /**
     * Transforms a Path through a projective (perspective) Matrix WITHOUT emitting rational conics.
     * Straight lines map cleanly to lines; quad/conic/cubic curves are adaptively subdivided in
     * pre-transform space and mapped vertex-by-vertex, deduplicating degenerate near-zero edges.
     */
    private fun transformPathProjectiveSafe(
        src: Path,
        matrix: Matrix,
        dst: Path,
        ptsBuf: FloatArray = iterPts,
        mapBuf: FloatArray = iterMapped,
    ) {
        dst.reset()
        dst.fillType = src.fillType
        if (src.isEmpty) return

        val iter = src.pathIterator
        var hasPoint = false
        var lastX = 0f
        var lastY = 0f
        var startX = 0f
        var startY = 0f

        fun mapAndEmitLine(sx: Float, sy: Float, force: Boolean = false) {
            mapBuf[0] = sx
            mapBuf[1] = sy
            matrix.mapPoints(mapBuf)
            val mx = mapBuf[0]
            val my = mapBuf[1]
            if (!mx.isFinite() || !my.isFinite()) return
            if (!hasPoint) {
                dst.moveTo(mx, my)
                hasPoint = true
                lastX = mx
                lastY = my
                startX = mx
                startY = my
                return
            }
            if (force || hypot(mx - lastX, my - lastY) >= MIN_EDGE_LEN_PX) {
                dst.lineTo(mx, my)
                lastX = mx
                lastY = my
            }
        }

        while (true) {
            val verb = iter.next(ptsBuf, 0)
            when (verb) {
                PathIterator.VERB_MOVE -> {
                    mapBuf[0] = ptsBuf[0]
                    mapBuf[1] = ptsBuf[1]
                    matrix.mapPoints(mapBuf)
                    val mx = mapBuf[0]
                    val my = mapBuf[1]
                    if (mx.isFinite() && my.isFinite()) {
                        dst.moveTo(mx, my)
                        hasPoint = true
                        lastX = mx
                        lastY = my
                        startX = mx
                        startY = my
                    } else {
                        hasPoint = false
                    }
                }
                PathIterator.VERB_LINE -> {
                    mapAndEmitLine(ptsBuf[2], ptsBuf[3])
                }
                PathIterator.VERB_QUAD -> {
                    val x0 = ptsBuf[0]; val y0 = ptsBuf[1]
                    val x1 = ptsBuf[2]; val y1 = ptsBuf[3]
                    val x2 = ptsBuf[4]; val y2 = ptsBuf[5]
                    val approxLen = hypot(x1 - x0, y1 - y0) + hypot(x2 - x1, y2 - y1)
                    val steps = ceil(approxLen / MAX_FLATTEN_SEG_PX).toInt().coerceIn(4, 28)
                    for (i in 1..steps) {
                        val t = i.toFloat() / steps.toFloat()
                        val inv = 1f - t
                        val bx = inv * inv * x0 + 2f * inv * t * x1 + t * t * x2
                        val by = inv * inv * y0 + 2f * inv * t * y1 + t * t * y2
                        mapAndEmitLine(bx, by, force = i == steps)
                    }
                }
                PathIterator.VERB_CONIC -> {
                    val x0 = ptsBuf[0]; val y0 = ptsBuf[1]
                    val x1 = ptsBuf[2]; val y1 = ptsBuf[3]
                    val x2 = ptsBuf[4]; val y2 = ptsBuf[5]
                    val w = ptsBuf[6]
                    val approxLen = hypot(x1 - x0, y1 - y0) + hypot(x2 - x1, y2 - y1)
                    val steps = ceil(approxLen / MAX_FLATTEN_SEG_PX).toInt().coerceIn(4, 28)
                    for (i in 1..steps) {
                        val t = i.toFloat() / steps.toFloat()
                        val inv = 1f - t
                        val b0 = inv * inv
                        val b1 = 2f * inv * t * w
                        val b2 = t * t
                        val denom = (b0 + b1 + b2).coerceAtLeast(1e-6f)
                        val bx = (b0 * x0 + b1 * x1 + b2 * x2) / denom
                        val by = (b0 * y0 + b1 * y1 + b2 * y2) / denom
                        mapAndEmitLine(bx, by, force = i == steps)
                    }
                }
                PathIterator.VERB_CUBIC -> {
                    val x0 = ptsBuf[0]; val y0 = ptsBuf[1]
                    val x1 = ptsBuf[2]; val y1 = ptsBuf[3]
                    val x2 = ptsBuf[4]; val y2 = ptsBuf[5]
                    val x3 = ptsBuf[6]; val y3 = ptsBuf[7]
                    val approxLen = hypot(x1 - x0, y1 - y0) + hypot(x2 - x1, y2 - y1) + hypot(x3 - x2, y3 - y2)
                    val steps = ceil(approxLen / MAX_FLATTEN_SEG_PX).toInt().coerceIn(6, 32)
                    for (i in 1..steps) {
                        val t = i.toFloat() / steps.toFloat()
                        val inv = 1f - t
                        val b0 = inv * inv * inv
                        val b1 = 3f * inv * inv * t
                        val b2 = 3f * inv * t * t
                        val b3 = t * t * t
                        val bx = b0 * x0 + b1 * x1 + b2 * x2 + b3 * x3
                        val by = b0 * y0 + b1 * y1 + b2 * y2 + b3 * y3
                        mapAndEmitLine(bx, by, force = i == steps)
                    }
                }
                PathIterator.VERB_CLOSE -> {
                    if (hasPoint) {
                        dst.close()
                        lastX = startX
                        lastY = startY
                        hasPoint = false
                    }
                }
                PathIterator.VERB_DONE -> break
            }
        }
    }

    /**
     * Transforms textPath (and split colon/minute paths when active) into conic-free 3D perspective
     * space, and updates the parent-background 3D extrusion underlay strictly behind all TimeViews.
     */
    fun applyAndPrepareExtrusion(
        view: View,
        clockRect: RectF,
        canvasW: Float,
        params: ClockTilt3dParams,
        drawTextX: Float,
        drawTextY: Float,
        fontAlpha: Float,
        splitActive: Boolean,
        colonAlpha: Float,
        colonAdvanceWidth: Float,
        textPath: Path,
        colonPath: Path,
        minuteOnlyPath: Path,
        bodyColor: Int,
        isGlass: Boolean,
        density: Float,
    ) {
        val norm = params.normalized()
        viewTiltSig[view] = norm.signature

        val frontWorld = buildWorldMatrix(clockRect, canvasW, norm)
        val frontLocal = buildLocalMatrix(frontWorld, drawTextX, drawTextY)
        val frontColon = if (splitActive) buildLocalMatrix(frontWorld, drawTextX, drawTextY) else frontLocal
        val frontMinute = if (splitActive) {
            buildLocalMatrix(frontWorld, drawTextX + colonAdvanceWidth, drawTextY)
        } else frontLocal

        val depthNorm = norm.depthNorm
        val parent = view.parent as? ViewGroup
        if (depthNorm > 0.01f && parent != null) {
            val backWorld = buildBackWorldMatrix(clockRect, canvasW, norm, density)
            val backLocal = buildLocalMatrix(backWorld, drawTextX, drawTextY)
            val backColon = if (splitActive) buildLocalMatrix(backWorld, drawTextX, drawTextY) else backLocal
            val backMinute = if (splitActive) {
                buildLocalMatrix(backWorld, drawTextX + colonAdvanceWidth, drawTextY)
            } else backLocal

            val snap = synchronized(extrusions) {
                extrusions.getOrPut(view) { ExtrusionSnapshot() }
            }
            val prevSig = snap.lastSig
            snap.textPath.set(textPath)
            if (splitActive) {
                snap.colonPath.set(colonPath)
                snap.minuteOnlyPath.set(minuteOnlyPath)
            } else {
                snap.colonPath.reset()
                snap.minuteOnlyPath.reset()
            }
            snap.frontLocalMatrix.set(frontLocal)
            snap.backLocalMatrix.set(backLocal)
            snap.frontColonMatrix.set(frontColon)
            snap.backColonMatrix.set(backColon)
            snap.frontMinuteMatrix.set(frontMinute)
            snap.backMinuteMatrix.set(backMinute)
            snap.splitActive = splitActive
            snap.drawTextX = drawTextX
            snap.drawTextY = drawTextY
            snap.colonAdvanceWidth = colonAdvanceWidth
            snap.fontAlpha = fontAlpha
            snap.colonAlpha = colonAlpha
            snap.bodyColor = bodyColor
            snap.isGlass = isGlass
            snap.depthNorm = depthNorm

            val pw = parent.width
            val ph = parent.height
            var sig = 17L
            sig = sig * 31L + norm.signature
            sig = sig * 31L + java.lang.Float.floatToRawIntBits(drawTextX)
            sig = sig * 31L + java.lang.Float.floatToRawIntBits(drawTextY)
            sig = sig * 31L + java.lang.Float.floatToRawIntBits(fontAlpha)
            sig = sig * 31L + if (splitActive) 1L else 0L
            sig = sig * 31L + java.lang.Float.floatToRawIntBits(colonAlpha)
            sig = sig * 31L + java.lang.Float.floatToRawIntBits(colonAdvanceWidth)
            sig = sig * 31L + bodyColor.toLong()
            sig = sig * 31L + if (isGlass) 1L else 0L
            sig = sig * 31L + pw
            sig = sig * 31L + ph
            snap.textPath.computeBounds(snap.tempBounds, true)
            sig = mixRect(sig, snap.tempBounds)
            frontLocal.getValues(scratchFrontVals)
            for (v in scratchFrontVals) sig = sig * 31L + java.lang.Float.floatToRawIntBits(v)
            backLocal.getValues(scratchBackVals)
            for (v in scratchBackVals) sig = sig * 31L + java.lang.Float.floatToRawIntBits(v)
            snap.lastSig = sig

            val attached = ensureParentBackgroundAttached(parent)
            if (attached || sig != prevSig) {
                mainHandler.post { parent.invalidate() }
            }
        } else {
            val removed = extrusions.remove(view)
            if (removed != null && parent != null) {
                detachIfUnused(parent)
            }
        }

        // Transform the live TimeView paths into conic-free 3D front-face coordinates.
        synchronized(frontScratchPath) {
            transformPathProjectiveSafe(textPath, frontLocal, frontScratchPath)
            textPath.set(frontScratchPath)
            if (splitActive) {
                transformPathProjectiveSafe(colonPath, frontColon, frontScratchPath)
                colonPath.set(frontScratchPath)
                transformPathProjectiveSafe(minuteOnlyPath, frontMinute, frontScratchPath)
                minuteOnlyPath.set(frontScratchPath)
            }
        }
    }

    private fun ensureParentBackgroundAttached(parent: ViewGroup): Boolean {
        synchronized(parentDrawables) {
            val existing = parentDrawables[parent]
            if (existing != null && parent.background === existing) {
                return false
            }
            val original = if (parent.background is ClockTiltExtrusionDrawable) {
                (parent.background as ClockTiltExtrusionDrawable).originalBackground
            } else {
                parent.background
            }
            val wrapper = ClockTiltExtrusionDrawable(parent, original)
            parentDrawables[parent] = wrapper
            parent.setWillNotDraw(false)
            parent.background = wrapper
            return true
        }
    }

    private fun detachIfUnused(parent: ViewGroup) {
        val anyRemaining = synchronized(extrusions) {
            extrusions.keys.any { it.parent === parent }
        }
        if (anyRemaining) {
            mainHandler.post { parent.invalidate() }
            return
        }
        val wrapper = synchronized(parentDrawables) { parentDrawables.remove(parent) } ?: return
        mainHandler.post {
            if (parent.background === wrapper) {
                parent.background = wrapper.originalBackground
            }
            parent.invalidate()
        }
    }

    private fun mixRect(seed: Long, rect: RectF): Long {
        var sig = seed
        sig = sig * 31L + java.lang.Float.floatToRawIntBits(rect.left)
        sig = sig * 31L + java.lang.Float.floatToRawIntBits(rect.top)
        sig = sig * 31L + java.lang.Float.floatToRawIntBits(rect.right)
        sig = sig * 31L + java.lang.Float.floatToRawIntBits(rect.bottom)
        return sig
    }

    private class ClockTiltExtrusionDrawable(
        parent: ViewGroup,
        val originalBackground: Drawable?,
    ) : Drawable() {
        private val parentRef = WeakReference(parent)
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }
        private val drawPath = Path()
        private val drawMatrix = Matrix()
        private val frontVals = FloatArray(9)
        private val backVals = FloatArray(9)
        private val interpVals = FloatArray(9)
        private val ptsBuf = FloatArray(8)
        private val mapBuf = FloatArray(2)

        override fun draw(canvas: Canvas) {
            originalBackground?.let { bg ->
                if (bg.bounds != bounds) bg.bounds = bounds
                bg.draw(canvas)
            }
            val host = parentRef.get() ?: return
            for (i in 0 until host.childCount) {
                val child = host.getChildAt(i) ?: continue
                if (child.visibility != View.VISIBLE || child.alpha <= 0f) continue
                val snap = synchronized(extrusions) { extrusions[child] } ?: continue
                if (snap.depthNorm <= 0.01f || snap.fontAlpha <= 0.01f) continue
                val effectiveAlpha = snap.fontAlpha * child.alpha
                val saveCount = canvas.save()
                try {
                    canvas.translate(child.left.toFloat(), child.top.toFloat())
                    if (!child.matrix.isIdentity) {
                        canvas.concat(child.matrix)
                    }
                    canvas.translate(snap.drawTextX, snap.drawTextY)
                    for (step in EXTRUSION_STEPS downTo 1) {
                        val t = step.toFloat() / EXTRUSION_STEPS.toFloat()
                        if (!snap.splitActive) {
                            if (snap.textPath.isEmpty) continue
                            paint.color = computeLayerColor(snap.bodyColor, snap.isGlass, t, effectiveAlpha)
                            interpolateMatrix(snap.frontLocalMatrix, snap.backLocalMatrix, t)
                            transformPathProjectiveSafe(snap.textPath, drawMatrix, drawPath, ptsBuf, mapBuf)
                            canvas.drawPath(drawPath, paint)
                        } else {
                            if (snap.colonAlpha > 0f && !snap.colonPath.isEmpty) {
                                paint.color = computeLayerColor(
                                    snap.bodyColor,
                                    snap.isGlass,
                                    t,
                                    effectiveAlpha * snap.colonAlpha,
                                )
                                interpolateMatrix(snap.frontColonMatrix, snap.backColonMatrix, t)
                                transformPathProjectiveSafe(snap.colonPath, drawMatrix, drawPath, ptsBuf, mapBuf)
                                canvas.drawPath(drawPath, paint)
                            }
                            if (!snap.minuteOnlyPath.isEmpty) {
                                paint.color = computeLayerColor(snap.bodyColor, snap.isGlass, t, effectiveAlpha)
                                interpolateMatrix(snap.frontMinuteMatrix, snap.backMinuteMatrix, t)
                                transformPathProjectiveSafe(snap.minuteOnlyPath, drawMatrix, drawPath, ptsBuf, mapBuf)
                                canvas.save()
                                canvas.translate(snap.colonAdvanceWidth, 0f)
                                canvas.drawPath(drawPath, paint)
                                canvas.restore()
                            }
                        }
                    }
                } finally {
                    canvas.restoreToCount(saveCount)
                }
            }
        }

        private fun interpolateMatrix(front: Matrix, back: Matrix, t: Float) {
            front.getValues(frontVals)
            back.getValues(backVals)
            val invT = 1f - t
            for (i in 0 until 9) {
                interpVals[i] = frontVals[i] * invT + backVals[i] * t
            }
            drawMatrix.setValues(interpVals)
        }

        override fun setAlpha(alpha: Int) {
            originalBackground?.alpha = alpha
        }

        override fun setColorFilter(colorFilter: ColorFilter?) {
            originalBackground?.colorFilter = colorFilter
        }

        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }

    private fun computeLayerColor(bodyColor: Int, isGlass: Boolean, t: Float, alphaFactor: Float): Int {
        return if (isGlass) {
            // Cool translucent frosted glass rim tone, slightly darker toward the back.
            val br = Color.red(bodyColor)
            val bg = Color.green(bodyColor)
            val bb = Color.blue(bodyColor)
            val shade = 1f - 0.28f * t
            val r = (((215 * 0.78f + br * 0.22f) * shade).roundToInt()).coerceIn(0, 255)
            val g = (((232 * 0.78f + bg * 0.22f) * shade).roundToInt()).coerceIn(0, 255)
            val b = (((248 * 0.78f + bb * 0.22f) * shade).roundToInt()).coerceIn(0, 255)
            val a = ((0.28f - 0.12f * t) * alphaFactor * 255f).roundToInt().coerceIn(0, 255)
            Color.argb(a, r, g, b)
        } else {
            val br = Color.red(bodyColor)
            val bg = Color.green(bodyColor)
            val bb = Color.blue(bodyColor)
            val shade = (0.65f - 0.20f * t).coerceIn(0.35f, 0.75f)
            val r = (br * shade).roundToInt().coerceIn(0, 255)
            val g = (bg * shade).roundToInt().coerceIn(0, 255)
            val b = (bb * shade).roundToInt().coerceIn(0, 255)
            val a = ((0.45f - 0.21f * t) * alphaFactor * 255f).roundToInt().coerceIn(0, 255)
            Color.argb(a, r, g, b)
        }
    }
}
