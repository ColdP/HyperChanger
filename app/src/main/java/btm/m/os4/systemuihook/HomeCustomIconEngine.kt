// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 btm_m
package btm.m.os4.systemuihook

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.graphics.drawable.Drawable
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.util.Locale
import java.util.regex.Pattern
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

internal const val HOME_THEME_ICONS_PATH = "/data/system/theme/icons"
internal const val HOME_THEME_ICONS_BACKUP_PATH = "/data/system/theme/icons.hc_backup"
internal const val HOME_DEFAULT_THEME_ICONS_PATH = "/product/media/theme/default/icons"
internal const val HOME_PROVISION_THEME_ICONS_PATH = "/product/media/theme/provision/icons"
internal const val HOME_LAUNCHER_PACKAGE = "com.miui.home"

private val ICON_PACK_INTENT_ACTIONS = listOf(
    "org.adw.launcher.THEMES",
    "com.novalauncher.THEME",
    "com.teslacoilsw.launcher.THEME",
    "com.gau.go.launcherex.theme",
    "com.anddoes.launcher.THEME",
    "com.fede.launcher.THEME_ICONPACK",
    "ginlemon.smartlauncher.THEMES",
    "com.sonymobile.home.ICON_PACK",
    "com.phonemetra.turbo.launcher.icons.ACTION_PICK_ICON",
)

private val SYSTEM_MASK_FILES = setOf(
    "icon_mask.png",
    "icon_pattern.png",
    "icon_border.png",
    "icon_background.png",
    "transform_config.xml",
)

internal data class HomeLaunchableApp(
    val packageName: String,
    val activityName: String,
    val label: String,
    val isSystemApp: Boolean,
)

internal data class InstalledIconPack(
    val packageName: String,
    val label: String,
    val icon: Bitmap?,
)

internal data class IconPackCatalog(
    val packageName: String,
    val byComponent: Map<String, String>,
    val byPackage: Map<String, String>,
    val allDrawables: List<String>,
) {
    fun resolveDrawable(packageName: String, activityName: String, preferActivity: Boolean): String? {
        val componentKey = if (activityName.isNotBlank()) "$packageName/$activityName" else ""
        return if (preferActivity) {
            if (componentKey.isNotEmpty()) byComponent[componentKey] ?: byPackage[packageName]
            else byPackage[packageName]
        } else {
            byPackage[packageName] ?: if (componentKey.isNotEmpty()) byComponent[componentKey] else null
        }
    }
}

internal data class HomeCustomIconsApplyResult(
    val totalApplied: Int,
    val customCardApplied: Int,
    val iconPackApplied: Int,
)

internal object HomeCustomIconEngine {
    private val componentPattern = Pattern.compile("ComponentInfo\\{([^/}]+)/([^}]+)\\}")

    fun queryLaunchableApps(context: Context): List<HomeLaunchableApp> {
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val resolved = pm.queryIntentActivities(intent, 0)
        val byPackage = LinkedHashMap<String, HomeLaunchableApp>()
        for (ri in resolved) {
            val ai = ri.activityInfo ?: continue
            val pkg = ai.packageName ?: continue
            if (byPackage.containsKey(pkg)) continue
            val label = runCatching { ri.loadLabel(pm).toString() }.getOrNull().orEmpty().ifBlank { pkg }
            val flags = ai.applicationInfo?.flags ?: 0
            val isSystem = (flags and ApplicationInfo.FLAG_SYSTEM) != 0
            byPackage[pkg] = HomeLaunchableApp(
                packageName = pkg,
                activityName = ai.name.orEmpty(),
                label = label,
                isSystemApp = isSystem,
            )
        }
        return byPackage.values.sortedWith(
            compareBy<HomeLaunchableApp> { it.isSystemApp }
                .thenBy { it.label.lowercase(Locale.getDefault()) }
                .thenBy { it.packageName },
        )
    }

    fun queryInstalledIconPacks(context: Context): List<InstalledIconPack> {
        val pm = context.packageManager
        val found = LinkedHashMap<String, InstalledIconPack>()
        for (action in ICON_PACK_INTENT_ACTIONS) {
            val matches = runCatching {
                pm.queryIntentActivities(Intent(action), PackageManager.GET_META_DATA)
            }.getOrDefault(emptyList())
            for (ri in matches) {
                val ai = ri.activityInfo ?: continue
                val pkg = ai.packageName ?: continue
                if (found.containsKey(pkg)) continue
                val label = runCatching { ai.applicationInfo.loadLabel(pm).toString() }.getOrNull().orEmpty().ifBlank { pkg }
                val iconBmp = runCatching {
                    drawableToBitmap(ai.applicationInfo.loadIcon(pm), 128)
                }.getOrNull()
                found[pkg] = InstalledIconPack(
                    packageName = pkg,
                    label = label,
                    icon = iconBmp,
                )
            }
        }
        return found.values.sortedBy { it.label.lowercase(Locale.getDefault()) }
    }

    fun loadIconPackCatalog(context: Context, packPackage: String): IconPackCatalog? {
        if (packPackage.isBlank()) return null
        val pm = context.packageManager
        val res = runCatching { pm.getResourcesForApplication(packPackage) }.getOrNull() ?: return null
        val byComponent = LinkedHashMap<String, String>()
        val byPackage = LinkedHashMap<String, String>()
        val allDrawables = LinkedHashSet<String>()

        var stream: InputStream? = null
        try {
            val xmlId = res.getIdentifier("appfilter", "xml", packPackage)
            val parser: XmlPullParser = if (xmlId != 0) {
                res.getXml(xmlId)
            } else {
                val packContext = context.createPackageContext(packPackage, 0)
                stream = packContext.assets.open("appfilter.xml")
                XmlPullParserFactory.newInstance().newPullParser().apply {
                    setInput(stream, "utf-8")
                }
            }
            var ev = parser.eventType
            while (ev != XmlPullParser.END_DOCUMENT) {
                if (ev == XmlPullParser.START_TAG && parser.name.equals("item", ignoreCase = true)) {
                    val component = parser.getAttributeValue(null, "component")
                    val drawable = parser.getAttributeValue(null, "drawable")?.trim()
                    if (!drawable.isNullOrEmpty()) {
                        allDrawables.add(drawable)
                        if (!component.isNullOrBlank()) {
                            val matcher = componentPattern.matcher(component)
                            if (matcher.find()) {
                                val pkg = matcher.group(1).orEmpty()
                                var cls = matcher.group(2).orEmpty()
                                if (cls.startsWith(".")) cls = pkg + cls
                                if (pkg.isNotEmpty() && cls.isNotEmpty()) {
                                    byComponent.putIfAbsent("$pkg/$cls", drawable)
                                    byPackage.putIfAbsent(pkg, drawable)
                                }
                            }
                        }
                    }
                }
                ev = parser.next()
            }
        } catch (_: Exception) {
            if (byComponent.isEmpty() && byPackage.isEmpty() && allDrawables.isEmpty()) return null
        } finally {
            runCatching { stream?.close() }
        }

        return IconPackCatalog(
            packageName = packPackage,
            byComponent = byComponent,
            byPackage = byPackage,
            allDrawables = allDrawables.sorted(),
        )
    }

    fun loadPackDrawable(
        context: Context,
        packPackage: String,
        drawableName: String,
        densityDpi: Int = 480,
    ): Drawable? {
        if (packPackage.isBlank() || drawableName.isBlank()) return null
        return runCatching {
            val res: Resources = context.packageManager.getResourcesForApplication(packPackage)
            var id = res.getIdentifier(drawableName, "drawable", packPackage)
            if (id == 0) id = res.getIdentifier(drawableName, "mipmap", packPackage)
            if (id == 0) return null
            res.getDrawableForDensity(id, densityDpi, null) ?: res.getDrawable(id, null)
        }.getOrNull()
    }

    fun loadPackBitmap(
        context: Context,
        packPackage: String,
        drawableName: String,
        sizePx: Int = 192,
    ): Bitmap? {
        val d = loadPackDrawable(context, packPackage, drawableName) ?: return null
        return drawableToBitmap(d, sizePx)
    }

    fun loadAppSystemBitmap(context: Context, packageName: String, sizePx: Int = 192): Bitmap? {
        return runCatching {
            val d = context.packageManager.getApplicationIcon(packageName)
            drawableToBitmap(d, sizePx)
        }.getOrNull()
    }

    fun syncAppsWithIconPack(
        apps: List<HomeCustomAppIconEntry>,
        packEnabled: Boolean,
        catalog: IconPackCatalog?,
        preferActivity: Boolean,
    ): List<HomeCustomAppIconEntry> {
        if (!packEnabled || catalog == null) {
            return apps.map { entry ->
                if (entry.selectionType == HomeIconSelectionType.ICON_PACK) {
                    val hasValidCustom = entry.selectedCustomImageId.isNotBlank() &&
                        entry.customImages.any { it.id == entry.selectedCustomImageId }
                    entry.copy(
                        selectionType = if (hasValidCustom) HomeIconSelectionType.CUSTOM_IMAGE else HomeIconSelectionType.SYSTEM,
                    )
                } else {
                    entry
                }
            }
        }

        val drawableSet = catalog.allDrawables.toHashSet()
        return apps.map { entry ->
            val matched = catalog.resolveDrawable(entry.packageName, entry.activityName, preferActivity)
            if (matched != null) {
                entry.copy(
                    selectionType = HomeIconSelectionType.ICON_PACK,
                    selectedPackDrawable = matched,
                )
            } else if (entry.selectionType == HomeIconSelectionType.ICON_PACK) {
                if (entry.selectedPackDrawable.isNotBlank() && entry.selectedPackDrawable in drawableSet) {
                    entry
                } else {
                    val hasValidCustom = entry.selectedCustomImageId.isNotBlank() &&
                        entry.customImages.any { it.id == entry.selectedCustomImageId }
                    entry.copy(
                        selectionType = if (hasValidCustom) HomeIconSelectionType.CUSTOM_IMAGE else HomeIconSelectionType.SYSTEM,
                        selectedPackDrawable = "",
                    )
                }
            } else {
                entry.copy(
                    selectedPackDrawable = if (entry.selectedPackDrawable in drawableSet) entry.selectedPackDrawable else "",
                )
            }
        }
    }

    fun drawableToBitmap(drawable: Drawable, sizePx: Int): Bitmap {
        val target = sizePx.coerceIn(32, 1024)
        val bitmap = Bitmap.createBitmap(target, target, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val mutated = drawable.constantState?.newDrawable()?.mutate() ?: drawable
        mutated.setBounds(0, 0, target, target)
        mutated.draw(canvas)
        return bitmap
    }

    fun renderCustomIconBitmap(
        source: Bitmap,
        globalParams: HomeCustomIconRenderParams,
        appOverride: HomeIconAppOverride? = null,
        overrideSizePx: Int? = null,
        nightDimPercent: Int? = null,
    ): Bitmap {
        val ov = if (appOverride?.enabled == true) appOverride else null
        val size = (overrideSizePx ?: globalParams.outputSizePx).coerceIn(48, 1024)
        val scalePct = ov?.scalePercent ?: globalParams.scalePercent
        val paddingPct = ov?.paddingPercent ?: globalParams.paddingPercent
        val offsetXPct = ov?.offsetXPercent ?: globalParams.offsetXPercent
        val offsetYPct = ov?.offsetYPercent ?: globalParams.offsetYPercent
        val rotationDeg = ov?.rotationDegrees ?: globalParams.rotationDegrees
        val fitMode = globalParams.fitMode
        val shapeMode = ov?.shapeMode ?: globalParams.shapeMode
        val cornerRadiusPct = if (ov != null && ov.cornerRadiusPercent >= 0) ov.cornerRadiusPercent else globalParams.cornerRadiusPercent
        val bgEnabled = ov?.backgroundEnabled ?: globalParams.backgroundEnabled
        val bgColor = ov?.backgroundColor ?: globalParams.backgroundColor
        val borderEnabled = globalParams.borderEnabled
        val borderWidthPct = globalParams.borderWidthPercent
        val borderColor = globalParams.borderColor
        val shadowEnabled = globalParams.shadowEnabled
        val shadowRadiusPct = globalParams.shadowRadiusPercent
        val shadowAlphaPct = globalParams.shadowAlphaPercent
        val brightness = ov?.brightness ?: globalParams.brightness
        val contrastPct = ov?.contrastPercent ?: globalParams.contrastPercent
        val saturationPct = ov?.saturationPercent ?: globalParams.saturationPercent
        val hueDeg = globalParams.hueDegrees
        val opacityPct = globalParams.opacityPercent
        val tintEnabled = globalParams.tintEnabled
        val tintColor = globalParams.tintColor
        val tintStrengthPct = globalParams.tintStrengthPercent
        val grayscale = globalParams.grayscale
        val hq = globalParams.highQualityFiltering

        val out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)

        val shadowInset = if (shadowEnabled) (size * (shadowRadiusPct / 100f) * 0.65f) else 0f
        val frameRect = RectF(
            shadowInset,
            shadowInset,
            size - shadowInset,
            size - shadowInset,
        )
        val shapePath = buildShapePath(frameRect, shapeMode, cornerRadiusPct)

        if (shadowEnabled && shadowAlphaPct > 0) {
            val blurRadius = (size * shadowRadiusPct / 100f).coerceAtLeast(1f)
            val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.FILL
                color = Color.argb((shadowAlphaPct * 255 / 100).coerceIn(0, 255), 0, 0, 0)
                maskFilter = BlurMaskFilter(blurRadius, BlurMaskFilter.Blur.NORMAL)
            }
            canvas.save()
            canvas.translate(0f, blurRadius * 0.25f)
            canvas.drawPath(shapePath, shadowPaint)
            canvas.restore()
        }

        val layerSave = canvas.saveLayer(0f, 0f, size.toFloat(), size.toFloat(), null)
        canvas.save()
        if (shapeMode != HomeIconShapeMode.ORIGINAL) {
            canvas.clipPath(shapePath)
        }

        if (bgEnabled) {
            val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.FILL
                color = bgColor
            }
            if (shapeMode != HomeIconShapeMode.ORIGINAL) {
                canvas.drawPath(shapePath, bgPaint)
            } else {
                canvas.drawRect(frameRect, bgPaint)
            }
        }

        val padPx = frameRect.width() * (paddingPct / 100f)
        val contentRect = RectF(
            frameRect.left + padPx,
            frameRect.top + padPx,
            frameRect.right - padPx,
            frameRect.bottom - padPx,
        )
        val contentW = contentRect.width().coerceAtLeast(1f)
        val contentH = contentRect.height().coerceAtLeast(1f)
        val srcW = source.width.coerceAtLeast(1).toFloat()
        val srcH = source.height.coerceAtLeast(1).toFloat()

        val scaleFactor = scalePct / 100f
        val matrix = Matrix()
        when (fitMode) {
            HomeIconFitMode.CENTER_CROP -> {
                val base = maxOf(contentW / srcW, contentH / srcH) * scaleFactor
                matrix.setScale(base, base)
                val dx = contentRect.centerX() - (srcW * base) / 2f
                val dy = contentRect.centerY() - (srcH * base) / 2f
                matrix.postTranslate(dx, dy)
            }
            HomeIconFitMode.FIT_CENTER -> {
                val base = minOf(contentW / srcW, contentH / srcH) * scaleFactor
                matrix.setScale(base, base)
                val dx = contentRect.centerX() - (srcW * base) / 2f
                val dy = contentRect.centerY() - (srcH * base) / 2f
                matrix.postTranslate(dx, dy)
            }
            HomeIconFitMode.FILL -> {
                val sx = (contentW / srcW) * scaleFactor
                val sy = (contentH / srcH) * scaleFactor
                matrix.setScale(sx, sy)
                val dx = contentRect.centerX() - (srcW * sx) / 2f
                val dy = contentRect.centerY() - (srcH * sy) / 2f
                matrix.postTranslate(dx, dy)
            }
        }

        if (offsetXPct != 0 || offsetYPct != 0) {
            matrix.postTranslate(
                frameRect.width() * (offsetXPct / 100f),
                frameRect.height() * (offsetYPct / 100f),
            )
        }
        if (rotationDeg != 0) {
            matrix.postRotate(rotationDeg.toFloat(), frameRect.centerX(), frameRect.centerY())
        }

        val colorMatrix = buildColorMatrix(
            brightness = brightness,
            contrastPercent = contrastPct,
            saturationPercent = if (grayscale) 0 else saturationPct,
            hueDegrees = hueDeg,
            nightDimPercent = nightDimPercent,
        )
        val bitmapPaint = Paint(if (hq) Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG else Paint.ANTI_ALIAS_FLAG).apply {
            alpha = (opacityPct * 255 / 100).coerceIn(1, 255)
            colorFilter = colorMatrix?.let { ColorMatrixColorFilter(it) }
        }
        canvas.drawBitmap(source, matrix, bitmapPaint)

        if (tintEnabled && tintStrengthPct > 0) {
            val tintAlpha = (tintStrengthPct * 255 / 100).coerceIn(0, 255)
            val tintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(tintAlpha, Color.red(tintColor), Color.green(tintColor), Color.blue(tintColor))
                xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_ATOP)
            }
            canvas.drawRect(0f, 0f, size.toFloat(), size.toFloat(), tintPaint)
        }

        canvas.restore()
        canvas.restoreToCount(layerSave)

        if (borderEnabled && borderWidthPct > 0) {
            val strokePx = (frameRect.width() * borderWidthPct / 100f).coerceAtLeast(1f)
            val borderRect = RectF(frameRect).apply { inset(strokePx / 2f, strokePx / 2f) }
            val borderPath = buildShapePath(borderRect, shapeMode, cornerRadiusPct)
            val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = strokePx
                color = borderColor
            }
            canvas.drawPath(borderPath, borderPaint)
        }

        return out
    }

    private fun buildShapePath(rect: RectF, shapeMode: HomeIconShapeMode, cornerRadiusPercent: Int): Path {
        val path = Path()
        val w = rect.width()
        val h = rect.height()
        val minSide = min(w, h)
        when (shapeMode) {
            HomeIconShapeMode.ORIGINAL,
            HomeIconShapeMode.SQUARE -> path.addRect(rect, Path.Direction.CW)
            HomeIconShapeMode.CIRCLE -> path.addOval(rect, Path.Direction.CW)
            HomeIconShapeMode.ROUNDED_RECT -> {
                val r = minSide * (cornerRadiusPercent.coerceIn(0, 50) / 100f)
                path.addRoundRect(rect, r, r, Path.Direction.CW)
            }
            HomeIconShapeMode.HYPEROS_SQUIRCLE -> {
                val cx = rect.centerX()
                val cy = rect.centerY()
                val rx = w / 2f
                val ry = h / 2f
                // Continuous superellipse contour approximating HyperOS squircle icons.
                val n = 4.4
                val steps = 96
                for (i in 0..steps) {
                    val theta = (2.0 * Math.PI * i) / steps
                    val cosT = cos(theta)
                    val sinT = sin(theta)
                    val x = cx + rx * (abs(cosT).pow(2.0 / n) * if (cosT < 0) -1.0 else 1.0).toFloat()
                    val y = cy + ry * (abs(sinT).pow(2.0 / n) * if (sinT < 0) -1.0 else 1.0).toFloat()
                    if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
                }
                path.close()
            }
            HomeIconShapeMode.TEARDROP -> {
                val big = minSide * 0.5f
                val small = minSide * 0.14f
                val radii = floatArrayOf(
                    big, big,
                    big, big,
                    small, small,
                    big, big,
                )
                path.addRoundRect(rect, radii, Path.Direction.CW)
            }
            HomeIconShapeMode.DIAMOND -> {
                val cx = rect.centerX()
                val cy = rect.centerY()
                path.moveTo(cx, rect.top)
                path.lineTo(rect.right, cy)
                path.lineTo(cx, rect.bottom)
                path.lineTo(rect.left, cy)
                path.close()
            }
        }
        return path
    }

    private fun buildColorMatrix(
        brightness: Int,
        contrastPercent: Int,
        saturationPercent: Int,
        hueDegrees: Int,
        nightDimPercent: Int?,
    ): ColorMatrix? {
        val hasNight = nightDimPercent != null && nightDimPercent in 1..99
        if (brightness == 0 && contrastPercent == 100 && saturationPercent == 100 && hueDegrees == 0 && !hasNight) {
            return null
        }
        val combined = ColorMatrix()

        if (saturationPercent != 100) {
            val sat = ColorMatrix()
            sat.setSaturation((saturationPercent / 100f).coerceIn(0f, 3f))
            combined.postConcat(sat)
        }

        if (hueDegrees != 0) {
            val angle = Math.toRadians(hueDegrees.toDouble())
            val cosVal = cos(angle).toFloat()
            val sinVal = sin(angle).toFloat()
            val lumR = 0.213f
            val lumG = 0.715f
            val lumB = 0.072f
            val hueMatrix = ColorMatrix(
                floatArrayOf(
                    lumR + cosVal * (1f - lumR) + sinVal * (-lumR),
                    lumG + cosVal * (-lumG) + sinVal * (-lumG),
                    lumB + cosVal * (-lumB) + sinVal * (1f - lumB),
                    0f, 0f,
                    lumR + cosVal * (-lumR) + sinVal * 0.143f,
                    lumG + cosVal * (1f - lumG) + sinVal * 0.140f,
                    lumB + cosVal * (-lumB) + sinVal * (-0.283f),
                    0f, 0f,
                    lumR + cosVal * (-lumR) + sinVal * (-(1f - lumR)),
                    lumG + cosVal * (-lumG) + sinVal * lumG,
                    lumB + cosVal * (1f - lumB) + sinVal * lumB,
                    0f, 0f,
                    0f, 0f, 0f, 1f, 0f,
                ),
            )
            combined.postConcat(hueMatrix)
        }

        if (contrastPercent != 100 || brightness != 0) {
            val c = (contrastPercent / 100f).coerceIn(0.2f, 3f)
            val t = (-0.5f * c + 0.5f) * 255f + (brightness * 1.28f)
            val bc = ColorMatrix(
                floatArrayOf(
                    c, 0f, 0f, 0f, t,
                    0f, c, 0f, 0f, t,
                    0f, 0f, c, 0f, t,
                    0f, 0f, 0f, 1f, 0f,
                ),
            )
            combined.postConcat(bc)
        }

        if (hasNight && nightDimPercent != null) {
            val dim = (nightDimPercent / 100f).coerceIn(0.2f, 1f)
            val nightMatrix = ColorMatrix(
                floatArrayOf(
                    dim, 0f, 0f, 0f, 0f,
                    0f, dim, 0f, 0f, 0f,
                    0f, 0f, dim, 0f, 0f,
                    0f, 0f, 0f, 1f, 0f,
                ),
            )
            combined.postConcat(nightMatrix)
        }

        return combined
    }

    fun applyCustomIcons(
        context: Context,
        store: HomeCustomIconSettingsStore,
        settings: HomeCustomIconSettings,
        onProgress: (done: Int, total: Int) -> Unit,
    ): HomeCustomIconsApplyResult {
        ensureRootAvailable()

        val catalog = if (settings.iconPackEnabled && settings.iconPackPackage.isNotBlank()) {
            loadIconPackCatalog(context, settings.iconPackPackage)
        } else {
            null
        }

        val launchableApps = queryLaunchableApps(context)
        val launchableByPkg = launchableApps.associateBy { it.packageName }
        val cardsByPkg = settings.apps.associateBy { it.packageName }

        // Build complete target map: packageName -> activityName
        val targets = LinkedHashMap<String, String>()
        launchableApps.forEach { targets[it.packageName] = it.activityName }
        settings.apps.forEach { entry ->
            if (!targets.containsKey(entry.packageName)) {
                targets[entry.packageName] = entry.activityName
            } else if (entry.activityName.isNotBlank() && targets[entry.packageName].isNullOrBlank()) {
                targets[entry.packageName] = entry.activityName
            }
        }

        data class PreparedIcon(
            val packageName: String,
            val activityName: String,
            val pngBytes: ByteArray,
            val nightPngBytes: ByteArray?,
            val fromCard: Boolean,
        )

        val prepared = ArrayList<PreparedIcon>()
        var customCardCount = 0
        var packCount = 0
        val totalTargets = targets.size.coerceAtLeast(1)
        var processed = 0

        val renderSize = settings.renderParams.outputSizePx
        for ((pkg, activityName) in targets) {
            processed++
            onProgress(processed, totalTargets)

            val card = cardsByPkg[pkg]
            var rawBitmap: Bitmap? = null
            var fromCard = false
            var fromPack = false

            if (card != null) {
                when (card.selectionType) {
                    HomeIconSelectionType.SYSTEM -> {
                        // Explicitly kept as system default icon.
                        continue
                    }
                    HomeIconSelectionType.CUSTOM_IMAGE -> {
                        if (card.selectedCustomImageId.isNotBlank()) {
                            rawBitmap = store.loadAssetBitmap(card.selectedCustomImageId, maxOf(512, renderSize))
                            fromCard = rawBitmap != null
                        }
                    }
                    HomeIconSelectionType.ICON_PACK -> {
                        if (settings.iconPackEnabled && settings.iconPackPackage.isNotBlank()) {
                            val drawableName = card.selectedPackDrawable.ifBlank {
                                catalog?.resolveDrawable(
                                    pkg,
                                    card.activityName.ifBlank { activityName },
                                    settings.preferActivityMatch,
                                ).orEmpty()
                            }
                            if (drawableName.isNotBlank()) {
                                rawBitmap = loadPackBitmap(context, settings.iconPackPackage, drawableName, renderSize)
                                fromCard = rawBitmap != null
                                fromPack = rawBitmap != null
                            }
                        }
                    }
                }
            } else if (settings.iconPackEnabled && settings.iconPackScope == HomeIconPackScope.ALL_APPS && catalog != null) {
                val drawableName = catalog.resolveDrawable(pkg, activityName, settings.preferActivityMatch)
                if (!drawableName.isNullOrBlank()) {
                    rawBitmap = loadPackBitmap(context, settings.iconPackPackage, drawableName, renderSize)
                    fromPack = rawBitmap != null
                }
            }

            if (rawBitmap == null) continue

            val overrideParams = card?.overrideParams
            val rendered = renderCustomIconBitmap(
                source = rawBitmap,
                globalParams = settings.renderParams,
                appOverride = overrideParams,
                overrideSizePx = renderSize,
                nightDimPercent = null,
            )
            val pngBytes = bitmapToPng(rendered)
            rendered.recycle()

            val nightBytes = if (settings.writeNightModeIcons) {
                val nightBmp = renderCustomIconBitmap(
                    source = rawBitmap,
                    globalParams = settings.renderParams,
                    appOverride = overrideParams,
                    overrideSizePx = renderSize,
                    nightDimPercent = settings.nightModeDimPercent,
                )
                bitmapToPng(nightBmp).also { nightBmp.recycle() }
            } else {
                null
            }
            rawBitmap.recycle()

            val effectiveActivity = card?.activityName?.ifBlank { activityName }
                ?: launchableByPkg[pkg]?.activityName
                ?: activityName

            prepared += PreparedIcon(
                packageName = pkg,
                activityName = effectiveActivity,
                pngBytes = pngBytes,
                nightPngBytes = nightBytes,
                fromCard = fromCard,
            )
            if (fromCard) customCardCount++
            if (fromPack) packCount++
        }

        if (prepared.isEmpty()) {
            error(tr("home_custom_icons_no_icons_to_apply", "没有可应用的自定义图标，请先启用图标包或为应用添加图标"))
        }

        val overriddenKeys = HashSet<String>()
        val overriddenPkgs = HashSet<String>()
        prepared.forEach { item ->
            overriddenPkgs.add(item.packageName)
            overriddenKeys.add(item.packageName)
            if (item.activityName.isNotBlank()) {
                val clsKey = themeClassEntryName(item.packageName, item.activityName)
                overriddenKeys.add(clsKey)
            }
        }

        val tempZip = File(context.cacheDir, "hc_home_icons_stage.zip")
        try {
            val writtenNames = HashSet<String>()
            ZipOutputStream(FileOutputStream(tempZip)).use { zip ->
                if (settings.preserveDefaultTheme) {
                    val defaultZipFile = listOf(
                        File(HOME_DEFAULT_THEME_ICONS_PATH),
                        File(HOME_PROVISION_THEME_ICONS_PATH),
                    ).firstOrNull { it.isFile && it.canRead() }
                    if (defaultZipFile != null) {
                        runCatching {
                            ZipFile(defaultZipFile).use { baseZip ->
                                val entries = baseZip.entries()
                                while (entries.hasMoreElements()) {
                                    val entry = entries.nextElement()
                                    if (entry.isDirectory) continue
                                    val name = entry.name
                                    if (shouldSkipBaseEntry(
                                            entryName = name,
                                            overriddenPkgs = overriddenPkgs,
                                            overriddenKeys = overriddenKeys,
                                            overrideDynamic = settings.overrideDynamicIcons,
                                            disableSystemMask = settings.disableSystemMask,
                                        )
                                    ) {
                                        continue
                                    }
                                    if (writtenNames.add(name)) {
                                        zip.putNextEntry(ZipEntry(name))
                                        baseZip.getInputStream(entry).use { it.copyTo(zip) }
                                        zip.closeEntry()
                                    }
                                }
                            }
                        }
                    }
                }

                for (item in prepared) {
                    val fileKeys = LinkedHashSet<String>()
                    if (item.activityName.isNotBlank()) {
                        fileKeys.add(themeClassEntryName(item.packageName, item.activityName))
                    }
                    fileKeys.add(item.packageName)

                    for (key in fileKeys) {
                        val dayPath = "res/drawable-xxhdpi/$key.png"
                        if (writtenNames.add(dayPath)) {
                            zip.putNextEntry(ZipEntry(dayPath))
                            zip.write(item.pngBytes)
                            zip.closeEntry()
                        }
                        if (item.nightPngBytes != null) {
                            val nightPath = "nightmode/res/drawable-xxhdpi/$key.png"
                            if (writtenNames.add(nightPath)) {
                                zip.putNextEntry(ZipEntry(nightPath))
                                zip.write(item.nightPngBytes)
                                zip.closeEntry()
                            }
                        }
                    }
                }
            }

            installThemeIconsArchive(
                archiveFile = tempZip,
                clearCache = settings.clearLauncherCache,
                restartLauncher = settings.autoRestartLauncher,
            )
        } finally {
            runCatching { tempZip.delete() }
        }

        return HomeCustomIconsApplyResult(
            totalApplied = prepared.size,
            customCardApplied = customCardCount,
            iconPackApplied = packCount,
        )
    }

    fun restoreSystemIcons(clearCache: Boolean, restartLauncher: Boolean) {
        ensureRootAvailable()
        val script = buildString {
            append("set -e; ")
            append("if [ -f '$HOME_THEME_ICONS_BACKUP_PATH' ]; then ")
            append("mv -f '$HOME_THEME_ICONS_BACKUP_PATH' '$HOME_THEME_ICONS_PATH'; ")
            append("(chown system_theme:system_theme '$HOME_THEME_ICONS_PATH' 2>/dev/null || chown system:system '$HOME_THEME_ICONS_PATH' 2>/dev/null || true); ")
            append("chmod 0644 '$HOME_THEME_ICONS_PATH'; ")
            append("(restorecon '$HOME_THEME_ICONS_PATH' 2>/dev/null || true); ")
            append("else rm -f '$HOME_THEME_ICONS_PATH'; fi; ")
            if (clearCache) {
                append("rm -rf /data/user/0/$HOME_LAUNCHER_PACKAGE/cache/* /data/user/0/$HOME_LAUNCHER_PACKAGE/code_cache/* 2>/dev/null || true; ")
            }
            if (restartLauncher) {
                append("am force-stop $HOME_LAUNCHER_PACKAGE; ")
            }
        }
        val result = runSuCommand(script)
        if (result.exitCode != 0) {
            error(result.output.trim().ifBlank { "Exit code ${result.exitCode}" })
        }
    }

    fun checkThemeIconsStatus(): Pair<Boolean, Boolean> {
        val result = runSuCommand(
            "printf '%s:%s' \"$( [ -f '$HOME_THEME_ICONS_PATH' ] && echo 1 || echo 0 )\" \"$( [ -f '$HOME_THEME_ICONS_BACKUP_PATH' ] && echo 1 || echo 0 )\"",
        )
        if (result.exitCode != 0) return false to false
        val parts = result.output.trim().split(":")
        return (parts.getOrNull(0) == "1") to (parts.getOrNull(1) == "1")
    }

    private fun themeClassEntryName(pkg: String, activity: String): String =
        if (activity.startsWith(pkg)) activity else "$pkg#$activity"

    private fun shouldSkipBaseEntry(
        entryName: String,
        overriddenPkgs: Set<String>,
        overriddenKeys: Set<String>,
        overrideDynamic: Boolean,
        disableSystemMask: Boolean,
    ): Boolean {
        val baseName = entryName.substringAfterLast('/')
        if (disableSystemMask && baseName in SYSTEM_MASK_FILES) {
            return true
        }
        if (overrideDynamic) {
            if (entryName.startsWith("fancy_icons/") || entryName.startsWith("layer_animating_icons/")) {
                val remainder = entryName.substringAfter('/')
                val folderOrFile = remainder.substringBefore('/').removeSuffix(".png")
                if (folderOrFile in overriddenPkgs || folderOrFile in overriddenKeys) {
                    return true
                }
            }
        }
        if (entryName.endsWith(".png")) {
            val stem = baseName.removeSuffix(".png")
            if (stem in overriddenKeys || stem in overriddenPkgs) {
                return true
            }
        }
        return false
    }

    private fun installThemeIconsArchive(
        archiveFile: File,
        clearCache: Boolean,
        restartLauncher: Boolean,
    ) {
        val tmpTarget = "$HOME_THEME_ICONS_PATH.hc_tmp"
        val script = buildString {
            append("set -e; ")
            append("mkdir -p /data/system/theme; ")
            append("if [ -f '$HOME_THEME_ICONS_PATH' ] && [ ! -f '$HOME_THEME_ICONS_BACKUP_PATH' ]; then ")
            append("cp -p '$HOME_THEME_ICONS_PATH' '$HOME_THEME_ICONS_BACKUP_PATH'; fi; ")
            append("cat > '$tmpTarget'; ")
            append("(chown system_theme:system_theme '$tmpTarget' 2>/dev/null || chown system:system '$tmpTarget' 2>/dev/null || true); ")
            append("chmod 0644 '$tmpTarget'; ")
            append("mv -f '$tmpTarget' '$HOME_THEME_ICONS_PATH'; ")
            append("(restorecon '$HOME_THEME_ICONS_PATH' 2>/dev/null || true); ")
            if (clearCache) {
                append("rm -rf /data/user/0/$HOME_LAUNCHER_PACKAGE/cache/* /data/user/0/$HOME_LAUNCHER_PACKAGE/code_cache/* 2>/dev/null || true; ")
            }
            if (restartLauncher) {
                append("am force-stop $HOME_LAUNCHER_PACKAGE; ")
            }
        }
        val process = ProcessBuilder("su", "-c", script)
            .redirectErrorStream(true)
            .start()
        try {
            process.outputStream.use { out ->
                archiveFile.inputStream().use { input ->
                    input.copyTo(out)
                }
                out.flush()
            }
        } catch (_: Exception) {
            // Process may exit early on permission errors; capture stderr below.
        }
        val output = process.inputStream.bufferedReader().use { it.readText() }
        val exitCode = process.waitFor()
        if (exitCode != 0) {
            error(output.trim().ifBlank { "Exit code $exitCode" })
        }
    }

    private fun ensureRootAvailable() {
        val check = runSuCommand("id")
        if (check.exitCode != 0 || !check.output.contains("uid=0")) {
            error(tr("未获得 Root 权限（su 被拒绝、未授权或不可用）", "未获得 Root 权限（su 被拒绝、未授权或不可用）"))
        }
    }

    private fun runSuCommand(command: String): SuResult = runCatching {
        val process = ProcessBuilder("su", "-c", command)
            .redirectErrorStream(true)
            .start()
        val output = process.inputStream.bufferedReader().use { it.readText() }
        val code = process.waitFor()
        SuResult(code, output)
    }.getOrElse { error ->
        SuResult(-1, error.message ?: error.javaClass.simpleName)
    }

    private fun bitmapToPng(bitmap: Bitmap): ByteArray {
        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        return out.toByteArray()
    }

    private data class SuResult(val exitCode: Int, val output: String)
}
