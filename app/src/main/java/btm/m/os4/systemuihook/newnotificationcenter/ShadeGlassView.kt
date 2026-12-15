// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 btm_m
package btm.m.os4.systemuihook.newnotificationcenter

import android.content.Context
import android.content.res.Resources
import android.graphics.Canvas
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import btm.m.os4.systemuihook.hypermusiccover.Xp
import java.util.WeakHashMap
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * A translucent glass sheet with event-driven liquid edge refraction over a live backdrop.
 *
 * Stays consistently in the clear translucent + liquid refraction appearance without flashing
 * the milky native setMiGlass fallback while the first async frame loads or during reversals.
 */
class ShadeGlassView(context: Context) : View(context) {
    private val marker = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt() }
    private val border = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x66FFFFFF
        style = Paint.Style.STROKE
        strokeWidth = context.resources.displayMetrics.density
    }
    private val veil = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x08FFFFFF }
    private val shell = Path()
    private val backdrop: View

    private var root: ViewGroup? = null
    private var active = false
    private var ready = false
    private var failed = false
    private var exiting = false
    private var refractionEnabled = true
    private var materialReady = false
    private var clipWidth = 0
    private var clipHeight = 0
    private var radius = 0f
    private var backdropReady: Runnable? = null
    private var sheetOffset = 0f

    private val liquidLens = ShadeLiquidLens(this, Runnable {
        if (ready) {
            try {
                applyRefraction()
            } catch (_: Throwable) {
                clearRefraction()
            }
        }
        backdropReady?.run()
    })

    init {
        visualOnly(this)
        setWillNotDraw(false)
        clipToOutline = true
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setRoundRect(0, 0, view.width, view.height, corner())
            }
        }
        backdrop = object : View(context) {
            override fun onDraw(canvas: Canvas) {
                canvas.drawPoint(-1f, -1f, veil)
            }
        }.apply {
            visualOnly(this)
            setWillNotDraw(false)
            visibility = INVISIBLE
        }
        visibility = INVISIBLE
    }

    fun backdropView(): View = backdrop
    fun hasBackdrop(): Boolean = ready || liquidLens.hasFrame()
    fun setOnBackdropReady(listener: Runnable?) { backdropReady = listener }

    fun setRefractionEnabled(enabled: Boolean) {
        if (refractionEnabled == enabled) return
        refractionEnabled = enabled
        if (ready) {
            try {
                applyRefraction()
            } catch (error: Throwable) {
                clearRefraction()
                Xp.log("[ImmersiveShade] glass refraction update unavailable: $error")
            }
        }
        updateLiquidLens()
        if (alpha > 0.001f) invalidate()
    }

    override fun setAlpha(alpha: Float) {
        super.setAlpha(alpha)
        updateLiquidLens()
    }

    private fun lensAllowed(): Boolean =
        active && refractionEnabled && !ShadePresentation.isLowPowerMode()

    private fun updateLiquidLens() {
        liquidLens.update(root, sheetOffset, radius, lensAllowed())
    }

    fun setExiting(value: Boolean) {
        if (exiting == value) return
        exiting = value
        liquidLens.onExitingChanged(value)
        if (alpha > 0.001f) invalidate()
    }

    fun update(window: ViewGroup?, sheetOffset: Float, cornerRadius: Float, visible: Boolean) {
        if (!visible || window == null) {
            reset()
            return
        }
        if (root !== window) {
            reset()
            root = window
        }
        var changed = !active || this.sheetOffset != sheetOffset
        active = true
        this.sheetOffset = sheetOffset
        if (abs(radius - cornerRadius) >= 0.25f) {
            radius = cornerRadius
            invalidateOutline()
            changed = true
        }
        if (backdrop.visibility != VISIBLE) backdrop.visibility = VISIBLE
        if (visibility != VISIBLE) {
            visibility = VISIBLE
            changed = true
        }
        if (!ready && !failed && width > 0 && height > 0) {
            initialize()
            changed = true
        }
        if (ready && (clipWidth != width || clipHeight != height)) {
            updateClip()
            changed = true
        }
        updateLiquidLens()
        if (changed && alpha > 0.001f) invalidate()
    }

    private fun initialize() {
        try {
            mSetPassWindowBlur?.invoke(backdrop, true) ?: Xp.callMethod(backdrop, "setPassWindowBlurEnabled", true)
            mDisableContainBelow?.invoke(backdrop, false) ?: Xp.callMethod(backdrop, "disableMiBackgroundContainBelow", false)
            mSetBgBlurMode?.invoke(backdrop, 1) ?: Xp.callMethod(backdrop, "setMiBackgroundBlurMode", 1)
            mSetViewBlurMode?.invoke(backdrop, 0) ?: Xp.callMethod(backdrop, "setMiViewBlurMode", 0)
            mSetBgBlurScale?.invoke(backdrop, 0f) ?: Xp.callMethod(backdrop, "setMiBackgroundBlurScaleRatio", 0f)
            mSetBgBlurRadius?.invoke(backdrop, 24) ?: Xp.callMethod(backdrop, "setMiBackgroundBlurRadius", 24)
            mSetGlassBlurRadius?.invoke(backdrop, 8, 24) ?: Xp.callMethod(backdrop, "setMiGlassBlurRadius", 8, 24)
            applyRefraction()
            ready = true
            backdropReady?.run()
        } catch (error: Throwable) {
            failed = true
            releaseNative()
            Xp.log("[ImmersiveShade] live glass unavailable: $error")
        }
    }

    private fun applyRefraction() {
        // Stay clear and avoid flashing the milky native setMiGlass sheet while liquidLens is
        // loading or active; only fall back to native setMiGlass if liquidLens is genuinely unavailable.
        if (!refractionEnabled || (!ShadePresentation.isLowPowerMode() && !liquidLens.isUnavailable()) || liquidLens.hasFrame()) {
            clearRefraction()
            return
        }
        mSetPassWindowBlur?.invoke(this, false) ?: Xp.callMethod(this, "setPassWindowBlurEnabled", false)
        mChooseBgContainer?.invoke(this, backdrop) ?: Xp.callMethod(this, "chooseBackgroundBlurContainer", backdrop)
        mSetBgBlurMode?.invoke(this, 0) ?: Xp.callMethod(this, "setMiBackgroundBlurMode", 0)
        mSetViewBlurMode?.invoke(this, 3) ?: Xp.callMethod(this, "setMiViewBlurMode", 3)
        mSetViewMaterialType?.invoke(this, 1) ?: Xp.callMethod(this, "setMiViewMaterialType", 1)
        try { mSetCustomSurfaceColorType?.invoke(this, 16) } catch (_: Throwable) {}
        mSetGlassBlurRadius?.invoke(this, 8, 24) ?: Xp.callMethod(this, "setMiGlassBlurRadius", 8, 24)
        updateClip()
        val data = cachedRecipe(resources)
        marker.strokeWidth = data[19]
        marker.strokeMiter = data[20]
        mSetMiGlass?.invoke(this, data) ?: Xp.callMethod(this, "setMiGlass", data as Any)
        materialReady = true
    }

    private fun updateClip() {
        clipWidth = width
        clipHeight = height
        try {
            mSetMiGlassClip?.invoke(this, 0f, 0f, clipWidth.toFloat(), clipHeight.toFloat())
                ?: Xp.callMethod(this, "setMiGlassClip", 0f, 0f, clipWidth.toFloat(), clipHeight.toFloat())
        } catch (_: Throwable) {}
    }

    private fun corner(): Float = radius.coerceIn(0f, min(width, height) * 0.5f)

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (!active || alpha <= 0.001f) return
        val r = corner()
        val w = width.toFloat()
        val h = height.toFloat()
        if (materialReady) {
            shell.rewind()
            shell.addRoundRect(0f, 0f, w, h, r, r, Path.Direction.CW)
            canvas.drawPath(shell, marker)
        } else {
            canvas.drawRoundRect(0f, 0f, w, h, r, r, veil)
        }
        liquidLens.draw(canvas)
        val inset = border.strokeWidth * 0.5f
        val innerR = max(0f, r - inset)
        canvas.drawRoundRect(inset, inset, w - inset, h - inset, innerR, innerR, border)
    }

    fun reset() {
        liquidLens.reset()
        if (active || ready || failed) releaseNative()
        active = false
        ready = false
        failed = false
        exiting = false
        root = null
        clipWidth = 0
        clipHeight = 0
        if (visibility != INVISIBLE) visibility = INVISIBLE
        if (backdrop.visibility != INVISIBLE) backdrop.visibility = INVISIBLE
    }

    override fun onDetachedFromWindow() {
        reset()
        super.onDetachedFromWindow()
    }

    private fun clearRefraction() {
        materialReady = false
        try { mChooseBgContainer?.invoke(this, null) } catch (_: Throwable) {}
        try { mSetMiGlass?.invoke(this, null) } catch (_: Throwable) {}
        try { mSetViewMaterialType?.invoke(this, 0) } catch (_: Throwable) {}
        try { mSetViewBlurMode?.invoke(this, 0) } catch (_: Throwable) {}
        try { mSetGlassBlurRadius?.invoke(this, 0, 0) } catch (_: Throwable) {}
    }

    private fun releaseNative() {
        clearRefraction()
        try { mSetPassWindowBlur?.invoke(backdrop, false) } catch (_: Throwable) {}
        try { mSetBgBlurMode?.invoke(backdrop, 0) } catch (_: Throwable) {}
        try { mSetBgBlurRadius?.invoke(backdrop, 0) } catch (_: Throwable) {}
        try { mSetGlassBlurRadius?.invoke(backdrop, 0, 0) } catch (_: Throwable) {}
    }

    companion object {
        private val RECIPE_CACHE = WeakHashMap<Resources, FloatArray>()

        private val mSetPassWindowBlur = ShadeReflect.findMethod(View::class.java, "setPassWindowBlurEnabled", Boolean::class.javaPrimitiveType!!)
        private val mDisableContainBelow = ShadeReflect.findMethod(View::class.java, "disableMiBackgroundContainBelow", Boolean::class.javaPrimitiveType!!)
        private val mSetBgBlurMode = ShadeReflect.findMethod(View::class.java, "setMiBackgroundBlurMode", Int::class.javaPrimitiveType!!)
        private val mSetViewBlurMode = ShadeReflect.findMethod(View::class.java, "setMiViewBlurMode", Int::class.javaPrimitiveType!!)
        private val mSetBgBlurScale = ShadeReflect.findMethod(View::class.java, "setMiBackgroundBlurScaleRatio", Float::class.javaPrimitiveType!!)
        private val mSetBgBlurRadius = ShadeReflect.findMethod(View::class.java, "setMiBackgroundBlurRadius", Int::class.javaPrimitiveType!!)
        private val mSetGlassBlurRadius = ShadeReflect.findMethod(View::class.java, "setMiGlassBlurRadius", Int::class.javaPrimitiveType!!, Int::class.javaPrimitiveType!!)
        private val mChooseBgContainer = ShadeReflect.findMethod(View::class.java, "chooseBackgroundBlurContainer", View::class.java)
        private val mSetViewMaterialType = ShadeReflect.findMethod(View::class.java, "setMiViewMaterialType", Int::class.javaPrimitiveType!!)
        private val mSetCustomSurfaceColorType = ShadeReflect.findMethod(View::class.java, "setMiCustomSurfaceColorType", Int::class.javaPrimitiveType!!)
        private val mSetMiGlass = ShadeReflect.findMethod(View::class.java, "setMiGlass", FloatArray::class.java)
        private val mSetMiGlassClip = ShadeReflect.findMethod(
            View::class.java,
            "setMiGlassClip",
            Float::class.javaPrimitiveType!!,
            Float::class.javaPrimitiveType!!,
            Float::class.javaPrimitiveType!!,
            Float::class.javaPrimitiveType!!,
        )

        private fun cachedRecipe(resources: Resources): FloatArray {
            RECIPE_CACHE[resources]?.let { return it }
            var data: FloatArray? = null
            try {
                val id = resources.getIdentifier("notification_glass_params_normal", "array", "com.android.systemui")
                if (id != 0) {
                    val values = resources.getStringArray(id)
                    if (values.size >= 42) {
                        data = FloatArray(42) { values[it].toFloat() }
                    }
                }
            } catch (_: Throwable) {}
            val out = data ?: floatArrayOf(
                0.5f, 1f, 0f, 1f, 0.2f, 2f, 0.2f, 0f, 0.6f, 0.8f, 0.04f, 0.9f, 0.9f, 0.9f,
                1f, 0f, 1f, 1f, 1f, 30f, 2f, 80f, 400f, 1f, 0.8f, -0.4f, 0.6f, -0.8f,
                1.4f, 0.7f, 0.8f, 1.15f, 1.33f, 1f, 0f, 1f, 0f, 1f, 1f, 1f, 1f, 1f,
            )
            out[19] = 30f
            out[20] = 2f
            out[21] = 80f
            out[22] = 400f
            out[32] = 1.33f
            RECIPE_CACHE[resources] = out
            return out
        }

        private fun visualOnly(view: View) {
            view.isClickable = false
            view.isFocusable = false
            view.isEnabled = false
            view.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }
    }
}
