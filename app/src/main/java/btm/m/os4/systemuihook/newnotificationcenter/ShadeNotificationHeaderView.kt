// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 btm_m
package btm.m.os4.systemuihook.newnotificationcenter

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.Base64
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import btm.m.os4.systemuihook.hypermusiccover.Xp
import java.lang.reflect.Method
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Scrollable notification header bar with customizable left content and glass clear button. */
internal class ShadeNotificationHeaderView(
    context: Context,
    private val onClearRequested: () -> Unit,
) : FrameLayout(context) {

    data class Config(
        val clearStyle: Int = 0,
        val clearMaterial: Int = 0,
        val clearRadius: Float = 22f,
        val clearPureColor: Int = 0x66FFFFFF,
        val clearAdvancedColor: Int = Color.WHITE,
        val clearAdvancedOpacity: Int = 14,
        val clearAdvancedBlur: Int = 36,
        val clearAdvancedHighlight: Boolean = false,
        val clearSoftColor: Int = Color.WHITE,
        val clearSoftOpacity: Int = 10,
        val clearSoftBackdropBlur: Int = 80,
        val clearSoftBlur: Int = 36,
        val clearSoftLuminance: Float = 0.14f,
        val clearSoftRefraction: Int = 0,
        val contentMode: Int = 0,
        val contentText: String = "",
        val contentIcon: String = "",
        val builtinIcon: String = "",
        val iconScale: Int = 100,
        val textScale: Int = 100,
        val iconTextSpacing: Int = 8,
    )

    private val title: TextView
    private val leftIcon: ImageView
    val clear: ClearButtonView
    private val glassSurface: View
    private val background = GradientDrawable()
    private var currentConfig = Config()

    init {
        clipChildren = false
        clipToPadding = false

        title = TextView(context).apply {
            text = localized(context, "通知中心", "Notification Center", "通知センター")
            setTextColor(Color.WHITE)
            textSize = 20f
            setTypeface(Typeface.DEFAULT, Typeface.BOLD)
            gravity = Gravity.CENTER_VERTICAL or Gravity.START
            setPadding((24.5f * resources.displayMetrics.density).roundToInt(), 0, dp(12), 0)
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        }
        addView(title, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT, Gravity.START))

        leftIcon = ImageView(context).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            visibility = GONE
        }
        addView(
            leftIcon,
            LayoutParams(dp(24), dp(24), Gravity.START or Gravity.CENTER_VERTICAL).apply {
                leftMargin = dp(24)
            },
        )

        glassSurface = View(context).apply {
            isClickable = false
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            addOnLayoutChangeListener { view, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
                if (right - left != oldRight - oldLeft || bottom - top != oldBottom - oldTop) {
                    applyNativeMaterial(view)
                }
            }
        }
        addView(
            glassSurface,
            LayoutParams(dpScaled(84), dpScaled(40), Gravity.END or Gravity.CENTER_VERTICAL).apply {
                rightMargin = dp(23)
            },
        )

        clear = ClearButtonView(context).apply {
            setOnClickListener { onClearRequested() }
            ShadeClearController.bindClear(this)
            contentDescription = localized(context, "清除", "Clear", "消去")
        }
        setOnTouchListener { _, event ->
            if (!isInsideClear(event.x, event.y)) return@setOnTouchListener false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> true
                MotionEvent.ACTION_UP -> {
                    onClearRequested()
                    true
                }
                else -> true
            }
        }
        addView(
            clear,
            LayoutParams(dp(84), dpScaled(40), Gravity.END or Gravity.CENTER_VERTICAL).apply {
                rightMargin = dp(23)
            },
        )
        setClearEnabled(false)
    }

    private fun isInsideClear(x: Float, y: Float): Boolean =
        x >= clear.left && x < clear.right && y >= clear.top && y < clear.bottom

    fun setClearEnabled(enabled: Boolean) {
        if (clear.isEnabled != enabled) clear.isEnabled = enabled
        val a = if (enabled) 1f else 0.45f
        if (clear.alpha != a) clear.alpha = a
    }

    fun applySettings(config: Config) {
        currentConfig = config
        applyLeftContent(config)
        clear.applyStyle(
            config.clearStyle,
            localized(context, "清除", "Clear", "消去"),
            13.5f * 0.92f,
        )
        val params = clear.layoutParams as LayoutParams
        var glassHeight = notificationTextHeight()
        val glassWidth: Int
        if (config.clearStyle == 1) {
            glassHeight = (glassHeight * 1.18f).roundToInt()
            glassWidth = glassHeight
        } else {
            glassWidth = (glassHeight * clearButtonAspectRatio(config.clearStyle) * 1.22f).roundToInt()
        }
        params.width = glassWidth
        params.height = dpScaled(40)
        params.rightMargin = dp(23)
        clear.layoutParams = params

        val surfaceParams = glassSurface.layoutParams as LayoutParams
        surfaceParams.height = glassHeight
        surfaceParams.width = glassWidth
        surfaceParams.rightMargin = params.rightMargin
        glassSurface.layoutParams = surfaceParams

        val radiusScale = if (config.clearStyle == 1) 1.18f else 1f
        background.cornerRadius = dpFloat(config.clearRadius * 0.92f * radiusScale)
        val color = if (config.clearMaterial == 2) config.clearPureColor else Color.argb(1, 255, 255, 255)
        background.setColor(color)
        if (config.clearAdvancedHighlight && config.clearMaterial == 1) {
            background.setStroke(dp(1), Color.argb(90, 255, 255, 255))
        } else {
            background.setStroke(0, Color.TRANSPARENT)
        }
        glassSurface.background = background
        clear.setBackgroundColor(Color.TRANSPARENT)
        applyNativeMaterial(glassSurface)
    }

    private fun applyLeftContent(config: Config) {
        title.text = localized(context, "通知中心", "Notification Center", "通知センター")
        title.visibility = VISIBLE
        leftIcon.visibility = GONE
        title.textSize = 20f
        title.setPadding((24.5f * resources.displayMetrics.density).roundToInt(), 0, dp(12), 0)
        val defaultIconParams = leftIcon.layoutParams as LayoutParams
        defaultIconParams.width = dp(24)
        defaultIconParams.height = dp(24)
        defaultIconParams.leftMargin = dp(24)
        leftIcon.layoutParams = defaultIconParams

        if (config.contentMode == 1) {
            title.visibility = GONE
            return
        }
        val composite = config.contentMode == 5 || config.contentMode == 6
        if (config.contentMode == 2 || config.contentMode == 4 || composite) {
            try {
                val customIcon = config.contentMode == 4 || config.contentMode == 6
                var iconData = if (!customIcon) config.builtinIcon else config.contentIcon
                if (iconData.isEmpty()) iconData = config.builtinIcon
                var bitmap: Bitmap? = null
                if (iconData.isNotEmpty()) {
                    val cached = cachedHeaderIconBitmap
                    if (iconData == cachedHeaderIconData && cached != null && !cached.isRecycled) {
                        bitmap = cached
                    } else {
                        val bytes = Base64.decode(iconData, Base64.DEFAULT)
                        bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                        if (bitmap != null) {
                            cachedHeaderIconData = iconData
                            cachedHeaderIconBitmap = bitmap
                        }
                    }
                }
                if (bitmap != null) {
                    leftIcon.setImageBitmap(bitmap)
                    leftIcon.visibility = VISIBLE
                    if (!composite) {
                        title.visibility = GONE
                        return
                    }
                }
            } catch (_: Throwable) {}
        }
        if (composite) {
            if (config.contentMode == 6 && config.contentText.trim().isNotEmpty()) {
                title.text = config.contentText.trim()
            }
            title.textSize = 20f * (100 + config.textScale) / 100f
            val iconSize = dp((24f * (100 + config.iconScale) / 100f).roundToInt())
            val iconParams = leftIcon.layoutParams as LayoutParams
            iconParams.width = iconSize
            iconParams.height = iconSize
            iconParams.leftMargin = dp(24)
            leftIcon.layoutParams = iconParams
            title.setPadding(dp(24) + iconSize + dp(config.iconTextSpacing), 0, dp(12), 0)
        } else if (config.contentMode == 3 && config.contentText.trim().isNotEmpty()) {
            title.text = config.contentText.trim()
        }
    }

    private fun applyNativeMaterial(view: View) {
        val config = currentConfig
        val glass = config.clearMaterial != 2
        Xp.tryCallMethod(view, "clearMiBackgroundBlendColor")
        Xp.tryCallMethod(view, "setPassWindowBlurEnabled", glass)
        Xp.tryCallMethod(view, "setMiViewBlurMode", if (glass) 1 else 0)
        Xp.tryCallMethod(view, "setMiBackgroundBlurMode", if (glass) 1 else 0)
        Xp.tryCallMethod(
            view,
            "setMiBackgroundBlurRadius",
            if (config.clearMaterial == 0) config.clearSoftBackdropBlur else config.clearAdvancedBlur,
        )
        if (glass) {
            val blur = config.clearSoftBlur
            if (config.clearMaterial == 0) {
                Xp.tryCallMethod(view, "setMiGlassBlurRadius", blur, min(500, blur * 2))
            } else if (config.clearAdvancedHighlight) {
                Xp.tryCallMethod(
                    view,
                    "setMiBloomStroke",
                    floatArrayOf(
                        3f, 180f, 1f, 1f, 1f, 0.05f, 8f, 0.5f, 0.5f, -0.5f, 1f,
                        1f, 1f, 0.6f, 0.5f, 0.95f, -0.5f, 1f, 1f, 1f, 0.35f,
                    ),
                )
            }
            val tint = if (config.clearMaterial == 0) config.clearSoftColor else config.clearAdvancedColor
            val opacity = if (config.clearMaterial == 0) config.clearSoftOpacity else config.clearAdvancedOpacity
            Xp.tryCallMethod(view, "clearMiBackgroundBlendColor")
            Xp.tryCallMethod(view, "addMiBackgroundBlendColor", withOpacity(tint, opacity), 101)
            if (config.clearMaterial == 0) {
                applySystemGlassMaterial(view, blur, config.clearSoftLuminance, config.clearSoftRefraction)
            }
        }
    }

    private fun applySystemGlassMaterial(view: View, blurRadius: Int, luminance: Float, refraction: Int) {
        try {
            ensureMiGlassCompat(view)
            val setRadius = mCompatSetRadius ?: throw ClassNotFoundException("MiGlassCompat")
            val setType = mCompatSetType ?: throw ClassNotFoundException("MiGlassCompat")
            val setGlass = mCompatSetGlass ?: throw ClassNotFoundException("MiGlassCompat")
            val smallBlur = blurRadius.coerceIn(0, 100)
            val parameters = floatArrayOf(
                0.67f, 0.16f, 0.09f, 0f, luminance.coerceIn(0f, 0.4f), 1.4f,
                -0.02f, 0.3f, 0.6f, 1f, 0.03f, 1f, 1f, 1f, 0.1f, 0.2f, 0.3f, 1f, 1f,
                72f, 3.8f, 80f, 800f, 1.2f, 1f, -0.4f, 0.6f, -0.8f, 1.4f, 0.7f,
                0.8f, 1.15f, 4f, 2f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f,
            )
            parameters[32] += refraction.coerceIn(-100, 100) / 100f
            setRadius.invoke(null, view, smallBlur, min(500, smallBlur * 2))
            setType.invoke(null, 1, view)
            try {
                mCompatSetSdfMaxSize?.invoke(null, view, view.width.toFloat(), view.height.toFloat())
            } catch (_: Throwable) {}
            setGlass.invoke(null, view, parameters)
        } catch (error: Throwable) {
            Xp.log("[ImmersiveShade] clear button MiGlass unavailable: $error")
        }
    }

    private fun withOpacity(color: Int, opacity: Int): Int =
        Color.argb((255f * opacity / 100f).roundToInt(), Color.red(color), Color.green(color), Color.blue(color))

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).roundToInt()
    private fun dpScaled(value: Int): Int = (value * resources.displayMetrics.density * 0.92f).roundToInt()
    private fun dpFloat(value: Float): Float = value * resources.displayMetrics.density

    private fun notificationTextHeight(): Int {
        val metrics = title.paint.fontMetrics
        val measured = metrics.descent - metrics.ascent
        return max(dp(1), (if (measured > 0f) measured else dp(20).toFloat()).roundToInt())
    }

    private fun clearButtonAspectRatio(style: Int): Float = when (style) {
        1 -> 1f
        2 -> 68f / 40f
        else -> 84f / 40f
    }

    private fun localized(context: Context, zh: String, en: String, ja: String): String {
        val locales = context.resources.configuration.locales
        val language = if (locales.isEmpty) "zh" else locales[0].language
        return when (language) {
            "en" -> en
            "ja" -> ja
            else -> zh
        }
    }

    class ClearButtonView(context: Context) : LinearLayout(context) {
        private val icon: CloseIconView
        private val label: TextView

        init {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER
            clipChildren = false
            icon = CloseIconView(context)
            label = TextView(context).apply {
                setTextColor(Color.WHITE)
                setTypeface(Typeface.DEFAULT, Typeface.BOLD)
                gravity = Gravity.CENTER
            }
            addView(icon, LayoutParams(1, 1))
            addView(label, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT))
        }

        fun applyStyle(style: Int, text: String, textSizeSp: Float) {
            label.text = text
            label.setTextSize(TypedValue.COMPLEX_UNIT_SP, textSizeSp)
            val iconOnly = style == 1
            val textOnly = style == 2
            icon.visibility = if (textOnly) GONE else VISIBLE
            label.visibility = if (iconOnly) GONE else VISIBLE
            val iconSize = max(1, (label.textSize * 0.95f).roundToInt())
            icon.setIconSize(iconSize)
            val iconParams = icon.layoutParams as LayoutParams
            iconParams.width = iconSize
            iconParams.height = iconSize
            iconParams.rightMargin = if (textOnly || iconOnly) 0 else (iconSize * 0.28f).roundToInt()
            icon.layoutParams = iconParams
        }
    }

    class CloseIconView(context: Context) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }
        private var iconSize = 1

        fun setIconSize(size: Int) {
            iconSize = max(1, size)
            paint.strokeWidth = iconSize * 0.14f
            requestLayout()
            invalidate()
        }

        override fun onMeasure(widthSpec: Int, heightSpec: Int) {
            setMeasuredDimension(iconSize, iconSize)
        }

        override fun onDraw(canvas: Canvas) {
            val pad = iconSize * 0.14f
            val end = iconSize - pad
            canvas.drawLine(pad, pad, end, end, paint)
            canvas.drawLine(end, pad, pad, end, paint)
        }
    }

    companion object {
        private var cachedHeaderIconData: String? = null
        private var cachedHeaderIconBitmap: Bitmap? = null

        private var compatResolved = false
        private var mCompatSetRadius: Method? = null
        private var mCompatSetType: Method? = null
        private var mCompatSetSdfMaxSize: Method? = null
        private var mCompatSetGlass: Method? = null

        private fun ensureMiGlassCompat(view: View) {
            if (compatResolved) return
            compatResolved = true
            val loaders = arrayOf(
                view.context.classLoader,
                view.javaClass.classLoader,
                Thread.currentThread().contextClassLoader,
            )
            var compat: Class<*>? = null
            for (loader in loaders) {
                if (loader == null) continue
                try {
                    compat = Class.forName("com.miui.systemui.util.MiGlassCompat", false, loader)
                    break
                } catch (_: Throwable) {}
            }
            if (compat == null) return
            try {
                mCompatSetRadius = compat.getMethod(
                    "setMiGlassBlurRadius",
                    View::class.java,
                    Int::class.javaPrimitiveType,
                    Int::class.javaPrimitiveType,
                )
                mCompatSetType = compat.getMethod("setMiViewMaterialTypeCompat", Int::class.javaPrimitiveType, View::class.java)
                mCompatSetGlass = compat.getMethod("setMiGlassCompat", View::class.java, FloatArray::class.java)
                mCompatSetSdfMaxSize = try {
                    compat.getMethod(
                        "setMiGlassSdfMaxSizeCompat",
                        View::class.java,
                        Float::class.javaPrimitiveType,
                        Float::class.javaPrimitiveType,
                    )
                } catch (_: Throwable) {
                    null
                }
            } catch (_: Throwable) {}
        }
    }
}
