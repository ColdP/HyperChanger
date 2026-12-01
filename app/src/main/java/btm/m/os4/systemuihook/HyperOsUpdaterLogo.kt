// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 btm_m
package btm.m.os4.systemuihook

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import androidx.core.graphics.PathParser
import kotlin.math.min

/**
 * Official Xiaomi HyperOS vector wordmark extracted from HyperOS System Updater
 * (`v15_xiaomi_logo_light.xml` / `v15_xiaomi_logo_dark.xml`, viewport 3457 x 491).
 *
 * Automatically switches between light-surface (`#FF000000` + `#FF2655FF`) and
 * dark-surface (`#FFFFFFFF` + `#FF2050FF`) palettes, or monochrome overrides.
 */
internal object HyperOsUpdaterLogo {
    const val VIEWPORT_WIDTH = 3457f
    const val VIEWPORT_HEIGHT = 491f
    const val ASPECT_RATIO = VIEWPORT_WIDTH / VIEWPORT_HEIGHT

    private const val WORDMARK_PATH =
        "M2466.2,219.9C2471,188.5 2494.3,166.7 2528.9,166.7C2563.5,166.7 2585.3,188.5 2588.5,219.9H2466.2Z" +
            "M2407.4,242.4C2407.4,326.9 2465.4,371.1 2528.9,371.1C2575.6,371.1 2615.8,351.8 2638.4,312.4L2593.3,281.8C2580.4,309.2 2558.7,320.4 2532.1,320.4C2498.4,320.4 2467.8,297.9 2466.2,263.3H2640.8C2640.8,263.3 2644,252.8 2644,235.9C2644,170 2602.2,114.4 2528.9,114.4C2446.1,114.4 2407.4,183.6 2407.4,242.4Z" +
            "M2192.6,244.8C2192.6,198.1 2217.5,167.5 2259.4,167.5C2298.8,167.5 2324.6,198.1 2324.6,245.6C2324.6,289 2298,318.8 2257.8,318.8C2217.5,318.8 2192.6,289 2192.6,244.8Z" +
            "M2134.6,482.2H2193.4V346.2H2195C2218.3,363.1 2243.3,371.1 2268.2,371.1C2329.4,371.1 2385.7,323.7 2385.7,242.4C2385.7,161.1 2339.8,114.4 2270.6,114.4C2240.1,114.4 2213.5,126.5 2195,145H2193.4V121.7H2134.6V482.2Z" +
            "M1822.4,121.7L1943.9,355.8L1886,482.2H1948.8L2115.3,121.7H2051.8L1974.5,290.7L1887.6,121.7H1822.4Z" +
            "M1526.3,364.7H1585.1V218.2H1749.2V364.7H1808V21.9H1749.2V162.7H1585.1V21.9H1526.3V364.7Z" +
            "M1315.5,364.7H1371V121.7H1315.5V364.7Z" +
            "M1308.3,52.5C1308.3,33.2 1325.2,17.1 1342.9,17.1C1363.8,17.1 1378.3,33.2 1378.3,52.5C1378.3,71.8 1363.8,87.1 1342.9,87.1C1325.2,87.1 1308.3,71 1308.3,52.5Z" +
            "M926.9,364.7V121.7H982.4V151.5H984.8C998.5,128.9 1025.8,114.4 1054,114.4C1093.4,114.4 1112.7,138.6 1120,156.3H1122.4C1132.8,138.6 1158.6,114.4 1203.7,114.4C1258.4,114.4 1284.1,157.1 1284.1,211.8V364.7H1228.6V222.3C1228.6,193.3 1213.3,166.7 1185.2,166.7C1149.8,166.7 1132.1,194.1 1132.1,226.3V364.7H1077.3V222.3C1077.3,194.9 1064.5,166.7 1034.7,166.7C1001.7,166.7 982.4,193.3 982.4,226.3V364.7H926.9Z" +
            "M725.7,245.6C725.7,285 740.2,324.5 784.4,324.5C826.3,324.5 844.8,286.6 844.8,245.6C844.8,195.7 826.3,161.1 784.4,161.1C745.8,161.1 725.7,190.9 725.7,245.6Z" +
            "M669.4,245.6C669.4,154.7 726.5,114.4 784.4,114.4C851.2,114.4 899.5,161.1 899.5,245.6C899.5,317.2 856.9,371.1 784.4,371.1C718.5,371.1 669.4,321.2 669.4,245.6Z" +
            "M490.7,297.1C490.7,317.2 510,324.5 529.4,324.5C562.4,324.5 588.1,306.8 588.1,268.1V259.3H563.2C531.8,259.3 490.7,265.7 490.7,297.1Z" +
            "M435.2,301.1C435.2,242.4 485.9,214.2 551.9,214.2H588.1V207C588.1,174 563.2,161.1 538.2,161.1C514.9,161.1 498.8,172.4 486.7,189.3L448.1,161.1C473.8,127.3 500.4,114.4 542.2,114.4C598.6,114.4 642,148.2 642,207V364.7H588.1V343.8H586.5C574.4,360.7 545.5,371.1 516.5,371.1C470.6,371.1 435.2,345.4 435.2,301.1Z" +
            "M343.5,364.7H399V121.7H343.5V364.7Z" +
            "M336.2,52.5C336.2,33.2 353.1,17.1 371.6,17.1C391.8,17.1 406.2,33.2 406.2,52.5C406.2,71.8 391.8,87.1 371.6,87.1C353.1,87.1 336.2,71 336.2,52.5Z" +
            "M0.7,364.7H65.9L153.6,239.2L240.5,364.7H305.7L185.8,192.5L304.9,21.9H238.9L153.6,145L67.5,21.9H1.5L120.6,192.5L0.7,364.7Z" +
            "M2729.3,243.2V364.7H2671.4V121.7H2729.3V159.5H2730.9C2751.8,124.1 2782.4,114.4 2825.1,114.4H2834.7V171.6H2825.1C2757.5,171.6 2729.3,195.7 2729.3,243.2Z"

    private const val OS_ACCENT_PATH =
        "M3196,303.5L3241.1,271.4C3260.4,306 3287.7,322 3328,322C3356.9,322 3396.4,312.4 3396.4,274.6C3396.4,239.2 3350.5,226.3 3318.3,217.4C3266,202.1 3204.9,184.4 3204.9,113.6C3204.9,49.3 3260.4,12.3 3330.4,12.3C3381.1,12.3 3426.9,34.8 3452.7,79.8L3409.2,110.4C3390.7,83.1 3361.8,65.4 3329.6,65.4C3299.8,65.4 3264.4,79.8 3264.4,111.2C3264.4,149.8 3307,159.5 3341.6,169.2C3409.2,188.5 3455.9,209.4 3455.9,272.2C3455.9,344.6 3391.5,376.8 3328,376.8C3272.4,376.8 3221.8,353.4 3196,303.5Z" +
            "M2922.4,194.9C2922.4,271.4 2957,324.5 3021.4,324.5C3085.8,324.5 3120.4,272.2 3120.4,194.9C3120.4,125.7 3089.8,67.8 3021.4,67.8C2953,67.8 2922.4,125.7 2922.4,194.9Z" +
            "M2861.3,194.9C2861.3,92.7 2915.2,14.7 3021.4,14.7C3127.6,14.7 3181.5,92.7 3181.5,194.9C3181.5,306 3123.6,377.6 3021.4,377.6C2919.2,377.6 2861.3,306.8 2861.3,194.9Z"

    private val wordmarkBasePath: Path by lazy {
        PathParser.createPathFromPathData(WORDMARK_PATH) ?: Path()
    }
    private val osBasePath: Path by lazy {
        PathParser.createPathFromPathData(OS_ACCENT_PATH) ?: Path()
    }

    /**
     * Creates a crisp vector Drawable for the official Xiaomi HyperOS wordmark.
     *
     * @param darkSurface true when placed over a dark backdrop (renders white + HyperOS blue)
     * @param colorMode 0 = auto light/dark (with blue OS accent), 1 = white monochrome, 2 = dark monochrome
     * @param osAccentColor optional accent override for the "OS" letters (0 = official HyperOS blue)
     */
    fun createDrawable(
        darkSurface: Boolean,
        colorMode: Int = 0,
        osAccentColor: Int = 0,
    ): Drawable {
        val textColor = when (colorMode) {
            1 -> Color.WHITE
            2 -> Color.parseColor("#FF141418")
            else -> if (darkSurface) Color.WHITE else Color.BLACK
        }
        val osColor = when (colorMode) {
            1 -> Color.WHITE
            2 -> Color.parseColor("#FF141418")
            else -> if (osAccentColor != 0) osAccentColor else if (darkSurface) Color.parseColor("#FF4A78FF") else Color.parseColor("#FF2655FF")
        }
        return object : Drawable() {
            private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = textColor
                style = Paint.Style.FILL
            }
            private val osPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = osColor
                style = Paint.Style.FILL
            }
            private val drawWordmark = Path()
            private val drawOs = Path()
            private val matrix = Matrix()

            override fun getIntrinsicWidth(): Int = 346
            override fun getIntrinsicHeight(): Int = 49

            override fun draw(canvas: Canvas) {
                val b = bounds
                val bw = b.width().toFloat()
                val bh = b.height().toFloat()
                if (bw <= 0f || bh <= 0f) return
                val scale = min(bw / VIEWPORT_WIDTH, bh / VIEWPORT_HEIGHT)
                val dx = b.left + (bw - VIEWPORT_WIDTH * scale) / 2f
                val dy = b.top + (bh - VIEWPORT_HEIGHT * scale) / 2f
                matrix.reset()
                matrix.setScale(scale, scale)
                matrix.postTranslate(dx, dy)
                wordmarkBasePath.transform(matrix, drawWordmark)
                osBasePath.transform(matrix, drawOs)
                canvas.drawPath(drawWordmark, textPaint)
                canvas.drawPath(drawOs, osPaint)
            }

            override fun setAlpha(alpha: Int) {
                textPaint.alpha = alpha
                osPaint.alpha = alpha
            }

            override fun setColorFilter(colorFilter: ColorFilter?) {
                textPaint.colorFilter = colorFilter
                osPaint.colorFilter = colorFilter
            }

            @Deprecated("Deprecated in Java")
            override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
        }
    }
}
