// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 btm_m
package btm.m.os4.systemuihook

import android.content.Context
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.DrawableWrapper
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.RotateDrawable
import java.util.Calendar
import java.util.Locale
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Metadata parsed from `<dynamic-clock ... />` in third-party icon packs
 * (AOSP Launcher3 `ClockDrawableWrapper` / Lawnchair / Kvaesitso standard).
 */
internal data class DynamicClockSpec(
    val drawable: String,
    val hourLayerIndex: Int,
    val minuteLayerIndex: Int,
    val secondLayerIndex: Int,
    val defaultHour: Int,
    val defaultMinute: Int,
    val defaultSecond: Int,
)

/**
 * Translated HyperOS/MIUI MAML dynamic icon payload staged under `fancy_icons/<folderName>/`
 * inside `/data/system/theme/icons`, paired with static fallback bitmaps for `res/drawable-*`.
 */
internal data class DynamicFancyIconBundle(
    val folderName: String,
    val entries: Map<String, ByteArray>,
    val fallbackDayPng: ByteArray,
    val fallbackNightPng: ByteArray?,
)

/**
 * Translates standard third-party icon pack dynamic icons (`<calendar>` and `<dynamic-clock>`)
 * into native MIUI/HyperOS MAML `fancy_icons/<pkg>/manifest.xml` packages so the system launcher
 * (`com.miui.home`) renders live dates and ticking clock hands natively.
 */
internal object HomeDynamicPackIconTranslator {
    // Logical HyperOS MAML icon canvas (scales cleanly across 1080p / 1.5K / 2K via screenWidth + extraResources).
    private const val MAML_CANVAS_SIZE = 168
    private const val MAML_HALF_SIZE = 84f
    // Cap MAML dynamic layer textures at 256px (still supersampled on 2K launchers) to bound RAM and ZIP size.
    private const val MAML_MAX_LAYER_SIZE_PX = 256
    private const val ADAPTIVE_EXTRA_INSET_FRACTION = 0.25f

    private data class ClockLayerEntry(
        val fileName: String,
        val nightFileName: String?,
        val rotationExpr: String?,
    )

    fun translateCalendar(
        context: Context,
        packageName: String,
        packPackage: String,
        prefix: String,
        renderSize: Int,
        settings: HomeCustomIconSettings,
        overrideParams: HomeIconAppOverride?,
    ): DynamicFancyIconBundle? {
        if (packageName.isBlank() || packPackage.isBlank() || prefix.isBlank()) return null

        val packRes = runCatching { context.packageManager.getResourcesForApplication(packPackage) }.getOrNull()
            ?: return null
        val hasNight = settings.writeNightModeIcons
        val entries = LinkedHashMap<String, ByteArray>(if (hasNight) 63 else 32)
        val densityDpi = context.resources.displayMetrics.densityDpi.coerceAtLeast(480)
        val layerSize = renderSize.coerceIn(48, MAML_MAX_LAYER_SIZE_PX)
        var zeroPad = false

        for (day in 1..31) {
            val raw = loadCalendarDayBitmap(packRes, packPackage, prefix, day, layerSize, densityDpi, zeroPad)
                ?: when {
                    day == 1 -> loadCalendarDayBitmap(packRes, packPackage, prefix, day, layerSize, densityDpi, zeroPad = true)
                        ?.also { zeroPad = true }
                    day < 10 -> loadCalendarDayBitmap(packRes, packPackage, prefix, day, layerSize, densityDpi, !zeroPad)
                    else -> null
                }
                ?: return null
            try {
                val rendered = HomeCustomIconEngine.renderCustomIconBitmap(
                    source = raw,
                    globalParams = settings.renderParams,
                    appOverride = overrideParams,
                    overrideSizePx = layerSize,
                    nightDimPercent = null,
                )
                val dayBytes = try {
                    HomeCustomIconEngine.bitmapToPngBytes(rendered)
                } finally {
                    rendered.recycle()
                }
                entries["day_$day.png"] = dayBytes

                if (hasNight) {
                    val nightBmp = HomeCustomIconEngine.renderCustomIconBitmap(
                        source = raw,
                        globalParams = settings.renderParams,
                        appOverride = overrideParams,
                        overrideSizePx = layerSize,
                        nightDimPercent = settings.nightModeDimPercent,
                    )
                    val nightBytes = try {
                        HomeCustomIconEngine.bitmapToPngBytes(nightBmp)
                    } finally {
                        nightBmp.recycle()
                    }
                    entries["night_day_$day.png"] = nightBytes
                }
            } finally {
                raw.recycle()
            }
        }

        val manifest = buildCalendarManifest(hasNight = hasNight)
        entries["manifest.xml"] = manifest.toByteArray(Charsets.UTF_8)

        val today = Calendar.getInstance().get(Calendar.DAY_OF_MONTH).coerceIn(1, 31)
        val fallbackDay = entries["day_$today.png"] ?: entries["day_1.png"] ?: return null
        val fallbackNight = if (hasNight) entries["night_day_$today.png"] ?: entries["night_day_1.png"] else null

        return DynamicFancyIconBundle(
            folderName = packageName,
            entries = entries,
            fallbackDayPng = fallbackDay,
            fallbackNightPng = fallbackNight,
        )
    }

    fun translateClock(
        context: Context,
        packageName: String,
        packPackage: String,
        drawableName: String,
        spec: DynamicClockSpec,
        renderSize: Int,
        settings: HomeCustomIconSettings,
        overrideParams: HomeIconAppOverride?,
    ): DynamicFancyIconBundle? {
        if (packageName.isBlank() || packPackage.isBlank() || drawableName.isBlank()) return null

        val densityDpi = context.resources.displayMetrics.densityDpi.coerceAtLeast(480)
        val packRes = runCatching { context.packageManager.getResourcesForApplication(packPackage) }.getOrNull()
            ?: return null
        val rawDrawable = HomeCustomIconEngine.loadPackDrawable(packRes, packPackage, drawableName, densityDpi)
            ?: return null
        val hasSupportedStructure = when (rawDrawable) {
            is AdaptiveIconDrawable -> findLayerDrawable(rawDrawable.foreground) != null
            else -> findLayerDrawable(rawDrawable) != null
        }
        if (!hasSupportedStructure) return null

        // Render default resting pose (level=0, e.g. 10:10:30) from an isolated clone as static fallback.
        val fallbackDrawable = cloneDrawable(rawDrawable, packRes)
        val fallbackRaw = HomeCustomIconEngine.drawableToBitmap(fallbackDrawable, renderSize)
        val fallbackDay: ByteArray
        val fallbackNight: ByteArray?
        try {
            val rendered = HomeCustomIconEngine.renderCustomIconBitmap(
                source = fallbackRaw,
                globalParams = settings.renderParams,
                appOverride = overrideParams,
                overrideSizePx = renderSize,
                nightDimPercent = null,
            )
            fallbackDay = try {
                HomeCustomIconEngine.bitmapToPngBytes(rendered)
            } finally {
                rendered.recycle()
            }
            fallbackNight = if (settings.writeNightModeIcons) {
                val nightBmp = HomeCustomIconEngine.renderCustomIconBitmap(
                    source = fallbackRaw,
                    globalParams = settings.renderParams,
                    appOverride = overrideParams,
                    overrideSizePx = renderSize,
                    nightDimPercent = settings.nightModeDimPercent,
                )
                try {
                    HomeCustomIconEngine.bitmapToPngBytes(nightBmp)
                } finally {
                    nightBmp.recycle()
                }
            } else {
                null
            }
        } finally {
            fallbackRaw.recycle()
        }

        // Clone once so background/foreground/child drawables are fully isolated from cached Resources.
        val workDrawable = cloneDrawable(rawDrawable, packRes)
        val workAdaptive = workDrawable as? AdaptiveIconDrawable
        val isAdaptive = workAdaptive != null
        val layerHost: Drawable = if (workAdaptive != null) {
            workAdaptive.foreground ?: return null
        } else {
            workDrawable
        }
        val layerList = findLayerDrawable(layerHost) ?: return null
        val layerCount = layerList.numberOfLayers
        if (layerCount <= 0) return null

        val layerSize = renderSize.coerceIn(48, MAML_MAX_LAYER_SIZE_PX)
        val layerBounds = if (isAdaptive) {
            val inset = (layerSize * ADAPTIVE_EXTRA_INSET_FRACTION).roundToInt()
            Rect(-inset, -inset, layerSize + inset, layerSize + inset)
        } else {
            Rect(0, 0, layerSize, layerSize)
        }
        // Apply bounds on the outer host (LayerDrawable or DrawableWrapper such as InsetDrawable)
        // so wrapper insets and XML <layer-list> item insets/gravity both propagate into child bounds.
        layerHost.bounds = layerBounds

        val entries = LinkedHashMap<String, ByteArray>()
        val mamlLayers = ArrayList<ClockLayerEntry>(layerCount + 1)
        var hasBaseLayer = false

        // 1) Adaptive background dial layer (receives full background/shape/shadow/border render params).
        workAdaptive?.background?.let { bgDrawable ->
            val rawBg = renderLayerToBitmap(bgDrawable.mutate(), layerSize, layerBounds, preRotateDeg = 0f)
            try {
                if (!isBitmapTransparent(rawBg)) {
                    val dayBytes = renderLayerBytes(rawBg, layerSize, settings, overrideParams, nightDim = null, isOverlay = false)
                    entries["bg.png"] = dayBytes
                    val nightName = if (settings.writeNightModeIcons) {
                        val nightBytes = renderLayerBytes(rawBg, layerSize, settings, overrideParams, nightDim = settings.nightModeDimPercent, isOverlay = false)
                        entries["night_bg.png"] = nightBytes
                        "night_bg.png"
                    } else {
                        null
                    }
                    mamlLayers += ClockLayerEntry(fileName = "bg.png", nightFileName = nightName, rotationExpr = null)
                    hasBaseLayer = true
                }
            } finally {
                rawBg.recycle()
            }
        }

        // Exact AOSP ClockDrawableWrapper levels that align each hand to 12:00 (0 deg),
        // making translation independent of whether the pack drew raw artwork at 12:00 or 10:10.
        val hourLevel12 = ((12 - floorMod(spec.defaultHour, 12)) % 12) * 60
        val minuteLevel12 = (60 - floorMod(spec.defaultMinute, 60)) % 60
        val secondLevel12 = ((60 - floorMod(spec.defaultSecond, 60)) % 60) * 10

        var hasMovingHand = false
        var hasSecondHand = false

        // 2) LayerDrawable items in exact z-order (dial/hands/static overlays such as center cap).
        for (i in 0 until layerCount) {
            val positionedChild = layerList.getDrawable(i) ?: continue
            val childBounds = Rect(positionedChild.bounds).takeIf { !it.isEmpty } ?: layerBounds
            val child = positionedChild.mutate()
            val roleName: String
            val rotationExpr: String?
            var preRotateDeg = 0f
            when (i) {
                spec.hourLayerIndex -> {
                    if (containsRotateDrawable(child)) {
                        child.level = hourLevel12
                    } else {
                        preRotateDeg = -(floorMod(spec.defaultHour, 12) * 30f)
                    }
                    roleName = "hour"
                    rotationExpr = "#hour12*30+#minute*0.5"
                }
                spec.minuteLayerIndex -> {
                    if (containsRotateDrawable(child)) {
                        child.level = minuteLevel12
                    } else {
                        preRotateDeg = -(floorMod(spec.defaultMinute, 60) * 6f)
                    }
                    roleName = "minute"
                    rotationExpr = "#minute*6"
                }
                spec.secondLayerIndex -> {
                    if (containsRotateDrawable(child)) {
                        child.level = secondLevel12
                    } else {
                        preRotateDeg = -(floorMod(spec.defaultSecond, 60) * 6f)
                    }
                    roleName = "second"
                    rotationExpr = "#second*6"
                }
                else -> {
                    roleName = "layer_$i"
                    rotationExpr = null
                }
            }

            val rawLayer = renderLayerToBitmap(child, layerSize, childBounds, preRotateDeg)
            try {
                if (isBitmapTransparent(rawLayer)) continue
                val fileName = "$roleName.png"
                // First non-rotating dial layer acts as the base layer when no adaptive background is present;
                // rotating hands and upper overlays always skip shape clipping/shadow/border.
                val isOverlay = rotationExpr != null || hasBaseLayer
                val dayBytes = renderLayerBytes(rawLayer, layerSize, settings, overrideParams, nightDim = null, isOverlay = isOverlay)
                entries[fileName] = dayBytes
                val nightName = if (settings.writeNightModeIcons) {
                    val nName = "night_$fileName"
                    val nightBytes = renderLayerBytes(rawLayer, layerSize, settings, overrideParams, nightDim = settings.nightModeDimPercent, isOverlay = isOverlay)
                    entries[nName] = nightBytes
                    nName
                } else {
                    null
                }
                mamlLayers += ClockLayerEntry(fileName = fileName, nightFileName = nightName, rotationExpr = rotationExpr)
                if (!isOverlay) hasBaseLayer = true
                if (rotationExpr != null) hasMovingHand = true
                if (i == spec.secondLayerIndex) hasSecondHand = true
            } finally {
                rawLayer.recycle()
            }
        }

        if (!hasMovingHand) return null

        val ov = if (overrideParams?.enabled == true) overrideParams else null
        // Mirror renderCustomIconBitmap's frameRect (minus shadowInset) + postTranslate + postRotate
        // so the MAML rotation pivot matches the rendered dial hub exactly under any render params.
        val shadowInsetFraction = if (settings.renderParams.shadowEnabled) {
            (settings.renderParams.shadowRadiusPercent / 100f) * 0.65f
        } else {
            0f
        }
        val frameSpan = MAML_CANVAS_SIZE * (1f - 2f * shadowInsetFraction)
        val offsetXPct = ov?.offsetXPercent ?: settings.renderParams.offsetXPercent
        val offsetYPct = ov?.offsetYPercent ?: settings.renderParams.offsetYPercent
        val rotationDeg = ov?.rotationDegrees ?: settings.renderParams.rotationDegrees
        val dx = frameSpan * (offsetXPct / 100f)
        val dy = frameSpan * (offsetYPct / 100f)
        val rad = Math.toRadians(rotationDeg.toDouble())
        val rotDx = (dx * cos(rad) - dy * sin(rad)).toFloat()
        val rotDy = (dx * sin(rad) + dy * cos(rad)).toFloat()
        val pivotX = formatCoord(MAML_HALF_SIZE + rotDx)
        val pivotY = formatCoord(MAML_HALF_SIZE + rotDy)

        val manifest = buildClockManifest(
            layers = mamlLayers,
            hasSecond = hasSecondHand,
            hasNight = settings.writeNightModeIcons,
            pivotX = pivotX,
            pivotY = pivotY,
        )
        entries["manifest.xml"] = manifest.toByteArray(Charsets.UTF_8)

        return DynamicFancyIconBundle(
            folderName = packageName,
            entries = entries,
            fallbackDayPng = fallbackDay,
            fallbackNightPng = fallbackNight,
        )
    }

    private fun renderLayerBytes(
        source: Bitmap,
        renderSize: Int,
        settings: HomeCustomIconSettings,
        overrideParams: HomeIconAppOverride?,
        nightDim: Int?,
        isOverlay: Boolean,
    ): ByteArray {
        val rendered = HomeCustomIconEngine.renderCustomIconBitmap(
            source = source,
            globalParams = settings.renderParams,
            appOverride = overrideParams,
            overrideSizePx = renderSize,
            nightDimPercent = nightDim,
            isOverlayLayer = isOverlay,
        )
        return try {
            HomeCustomIconEngine.bitmapToPngBytes(rendered)
        } finally {
            rendered.recycle()
        }
    }

    private fun loadCalendarDayBitmap(
        packRes: Resources,
        packPackage: String,
        prefix: String,
        day: Int,
        renderSize: Int,
        densityDpi: Int,
        zeroPad: Boolean,
    ): Bitmap? {
        val drawableName = if (zeroPad && day < 10) {
            String.format(Locale.US, "%s%02d", prefix, day)
        } else {
            "$prefix$day"
        }
        return HomeCustomIconEngine.loadPackBitmap(packRes, packPackage, drawableName, renderSize, densityDpi)
    }

    private fun cloneDrawable(drawable: Drawable, res: Resources): Drawable {
        val state = drawable.constantState
        val cloned = state?.newDrawable(res) ?: drawable
        return cloned.mutate()
    }

    private fun findLayerDrawable(drawable: Drawable?): LayerDrawable? {
        var cur = drawable
        var depth = 0
        while (cur != null && depth < 4) {
            if (cur is LayerDrawable) return cur
            cur = if (cur is DrawableWrapper) cur.drawable else null
            depth++
        }
        return null
    }

    private fun containsRotateDrawable(drawable: Drawable?): Boolean {
        var cur = drawable
        var depth = 0
        while (cur != null && depth < 4) {
            if (cur is RotateDrawable) return true
            cur = if (cur is DrawableWrapper) cur.drawable else null
            depth++
        }
        return false
    }

    private fun renderLayerToBitmap(
        layer: Drawable,
        targetSizePx: Int,
        bounds: Rect,
        preRotateDeg: Float,
    ): Bitmap {
        val bitmap = Bitmap.createBitmap(targetSizePx, targetSizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        if (preRotateDeg != 0f) {
            canvas.rotate(preRotateDeg, targetSizePx / 2f, targetSizePx / 2f)
        }
        layer.bounds = bounds
        layer.draw(canvas)
        return bitmap
    }

    private fun isBitmapTransparent(bitmap: Bitmap): Boolean {
        val w = bitmap.width
        val h = bitmap.height
        if (w <= 0 || h <= 0) return true
        val row = IntArray(w)
        // Stride by 2px for fast check without missing slim hands (>= 4px at 192-512px).
        val step = if (minOf(w, h) >= 128) 2 else 1
        var y = 0
        while (y < h) {
            bitmap.getPixels(row, 0, w, 0, y, w, 1)
            var x = 0
            while (x < w) {
                if ((row[x] ushr 24) > 2) return false
                x += step
            }
            y += step
        }
        return true
    }

    private fun floorMod(value: Int, modulus: Int): Int = ((value % modulus) + modulus) % modulus

    private fun formatCoord(value: Float): String {
        val rounded = value.roundToInt().toFloat()
        return if (kotlin.math.abs(value - rounded) < 0.01f) {
            rounded.toInt().toString()
        } else {
            String.format(Locale.US, "%.2f", value)
        }
    }

    private fun buildCalendarManifest(hasNight: Boolean): String = buildString {
        append("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n")
        append(
            "<Icon version=\"2\" frameRate=\"0\" width=\"$MAML_CANVAS_SIZE\" height=\"$MAML_CANVAS_SIZE\" " +
                "screenWidth=\"1080\" resDensity=\"480\" extraResources=\"sw1440:den560:1\" " +
                "scaleByDensity=\"false\" useVariableUpdater=\"DateTime.Day\" type=\"awesome\">\n",
        )
        append("    <ExternalCommands>\n")
        append("        <Trigger action=\"init,resume\">\n")
        append("            <FrameRateCommand rate=\"10\" />\n")
        append("            <FrameRateCommand rate=\"0\" delay=\"100\" />\n")
        append("        </Trigger>\n")
        append("    </ExternalCommands>\n")
        if (!hasNight) {
            append("    <Image x=\"0\" y=\"0\" w=\"$MAML_CANVAS_SIZE\" h=\"$MAML_CANVAS_SIZE\" src=\"day.png\" srcid=\"#date\" antiAlias=\"true\" />\n")
        } else {
            append("    <Var name=\"darkModeWatcher\" expression=\"#__darkmode\" threshold=\"1\" type=\"number\">\n")
            append("        <Trigger>\n")
            append("            <FrameRateCommand rate=\"10\" />\n")
            append("            <FrameRateCommand rate=\"0\" delay=\"100\" />\n")
            append("        </Trigger>\n")
            append("    </Var>\n")
            append("    <Image x=\"0\" y=\"0\" w=\"$MAML_CANVAS_SIZE\" h=\"$MAML_CANVAS_SIZE\" src=\"day.png\" srcid=\"#date\" visibility=\"not(#__darkmode)\" antiAlias=\"true\" />\n")
            append("    <Image x=\"0\" y=\"0\" w=\"$MAML_CANVAS_SIZE\" h=\"$MAML_CANVAS_SIZE\" src=\"night_day.png\" srcid=\"#date\" visibility=\"#__darkmode\" antiAlias=\"true\" />\n")
        }
        append("</Icon>\n")
    }

    private fun buildClockManifest(
        layers: List<ClockLayerEntry>,
        hasSecond: Boolean,
        hasNight: Boolean,
        pivotX: String,
        pivotY: String,
    ): String {
        val updater = if (hasSecond) "DateTime.Second" else "DateTime.Minute"
        return buildString {
            append("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n")
            append(
                "<Icon version=\"2\" frameRate=\"0\" width=\"$MAML_CANVAS_SIZE\" height=\"$MAML_CANVAS_SIZE\" " +
                    "screenWidth=\"1080\" resDensity=\"480\" extraResources=\"sw1440:den560:1\" " +
                    "scaleByDensity=\"false\" useVariableUpdater=\"$updater\" type=\"awesome\">\n",
            )
            append("    <ExternalCommands>\n")
            append("        <Trigger action=\"init,resume\">\n")
            append("            <FrameRateCommand rate=\"10\" />\n")
            append("            <FrameRateCommand rate=\"0\" delay=\"100\" />\n")
            append("        </Trigger>\n")
            append("    </ExternalCommands>\n")

            if (hasNight) {
                append("    <Var name=\"darkModeWatcher\" expression=\"#__darkmode\" threshold=\"1\" type=\"number\">\n")
                append("        <Trigger>\n")
                append("            <FrameRateCommand rate=\"10\" />\n")
                append("            <FrameRateCommand rate=\"0\" delay=\"100\" />\n")
                append("        </Trigger>\n")
                append("    </Var>\n")
                append("    <Group x=\"0\" y=\"0\" w=\"$MAML_CANVAS_SIZE\" h=\"$MAML_CANVAS_SIZE\" visibility=\"not(#__darkmode)\">\n")
                appendClockLayers(layers, useNight = false, indent = "        ", pivotX = pivotX, pivotY = pivotY)
                append("    </Group>\n")
                append("    <Group x=\"0\" y=\"0\" w=\"$MAML_CANVAS_SIZE\" h=\"$MAML_CANVAS_SIZE\" visibility=\"#__darkmode\">\n")
                appendClockLayers(layers, useNight = true, indent = "        ", pivotX = pivotX, pivotY = pivotY)
                append("    </Group>\n")
            } else {
                appendClockLayers(layers, useNight = false, indent = "    ", pivotX = pivotX, pivotY = pivotY)
            }
            append("</Icon>\n")
        }
    }

    private fun StringBuilder.appendClockLayers(
        layers: List<ClockLayerEntry>,
        useNight: Boolean,
        indent: String,
        pivotX: String,
        pivotY: String,
    ) {
        for (layer in layers) {
            val src = if (useNight) (layer.nightFileName ?: layer.fileName) else layer.fileName
            if (layer.rotationExpr != null) {
                append(
                    "$indent<Group x=\"0\" y=\"0\" w=\"$MAML_CANVAS_SIZE\" h=\"$MAML_CANVAS_SIZE\" " +
                        "pivotX=\"$pivotX\" pivotY=\"$pivotY\" rotation=\"${layer.rotationExpr}\">\n",
                )
                append("$indent    <Image x=\"0\" y=\"0\" w=\"$MAML_CANVAS_SIZE\" h=\"$MAML_CANVAS_SIZE\" src=\"$src\" antiAlias=\"true\" />\n")
                append("$indent</Group>\n")
            } else {
                append("$indent<Image x=\"0\" y=\"0\" w=\"$MAML_CANVAS_SIZE\" h=\"$MAML_CANVAS_SIZE\" src=\"$src\" antiAlias=\"true\" />\n")
            }
        }
    }
}
