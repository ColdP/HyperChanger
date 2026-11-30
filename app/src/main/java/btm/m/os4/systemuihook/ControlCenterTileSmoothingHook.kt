// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.os4.systemuihook

import android.content.SharedPreferences
import android.graphics.Outline
import android.graphics.Path
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.View
import android.view.ViewOutlineProvider
import io.github.libxposed.api.XposedInterface.ExceptionMode
import java.lang.ref.WeakReference
import java.lang.reflect.Field
import java.util.WeakHashMap

internal class ControlCenterTileSmoothingHook(private val module: HyperSystemUiModule) {
    private companion object {
        private const val TILE_ICON = "miui.systemui.controlcenter.qs.tileview.QSTileItemIconView"
        private const val TILE_CARD = "miui.systemui.controlcenter.qs.tileview.QSCardItemView"
        private const val MATERIAL_CLIP_FLAGS = 0x3000
    }

    private val installed = mutableSetOf<Class<*>>()
    // Only the view owns its outline provider. The native provider can reference the tile itself.
    private val views = WeakHashMap<View, TileDrawables?>()
    private val handler = Handler(Looper.getMainLooper())
    @Volatile private var smoothing = 0
    @Volatile private var smallTileRadius = 0
    private var listening = false
    private val refresh = Runnable { views.keys.toList().forEach(::applyShape) }
    private val onSizeChanged = View.OnLayoutChangeListener { view, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
        if (right - left != oldRight - oldLeft || bottom - top != oldBottom - oldTop) applyShape(view)
    }
    private val blurFlags = runCatching { View::class.java.getMethod("getMiBackgroundBlurEnhanceFlag") }.getOrNull()
    private val viewBlurMode = runCatching { View::class.java.getMethod("getMiViewBlurMode") }.getOrNull()
    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { prefs, key ->
        if (key == null || key == KEY_CC_TILE_CORNER_SMOOTHING ||
            key == KEY_CC_RADIUS_ENABLED || key == KEY_CC_SMALL_TILE_RADIUS
        ) {
            readSettings(prefs)
            handler.removeCallbacks(refresh)
            handler.post(refresh)
        }
    }

    private fun readSettings(prefs: SharedPreferences) {
        smoothing = readControlCenterTileSmoothing(prefs)
        smallTileRadius = if (prefs.getBoolean(KEY_CC_RADIUS_ENABLED, false)) {
            readControlCenterSmallTileRadius(prefs)
        } else 0
    }

    fun install(loader: ClassLoader, prefs: SharedPreferences) {
        for (name in listOf(TILE_ICON, TILE_CARD)) {
            runCatching { loader.loadClass(name) }.getOrNull()?.let { onClassLoaded(it, prefs) }
        }
    }

    fun onClassLoaded(type: Class<*>, prefs: SharedPreferences) {
        if (type.name != TILE_ICON && type.name != TILE_CARD) return
        synchronized(installed) {
            if (!installed.add(type)) return
            if (!listening) {
                prefs.registerOnSharedPreferenceChangeListener(listener)
                readSettings(prefs)
                listening = true
            }
        }

        runCatching {
            val getIcon = if (type.name == TILE_ICON) type.getMethod("getIcon") else null
            val isCard = getIcon?.let { type.getDeclaredField("card").apply { isAccessible = true } }
            val enabledBg = getIcon?.let { type.getDeclaredField("enabledBg").apply { isAccessible = true } }
            val disabledBg = getIcon?.let { type.getDeclaredField("disabledBg").apply { isAccessible = true } }
            fun target(owner: Any?): View? =
                if (getIcon == null) owner as? View else owner?.let { getIcon.invoke(it) as? View }
            fun trackOwner(owner: Any?, view: View) {
                track(view) {
                    if (owner is View && isCard?.getBoolean(owner) == false && enabledBg != null && disabledBg != null) {
                        TileDrawables(owner, enabledBg, disabledBg)
                    } else null
                }
            }

            for (constructor in type.declaredConstructors) {
                module.hook(constructor).setExceptionMode(ExceptionMode.PROTECTIVE)
                    .setId("cc-tile-smoothing:view").intercept { chain ->
                        val result = chain.proceed()
                        target(chain.thisObject)?.let { trackOwner(chain.thisObject, it) }
                        result
                    }
            }
            for (method in type.declaredMethods) {
                when (method.name) {
                    "updateBackground", "updateIconInternal", "setCornerRadius", "setEnabledBg", "setDisabledBg" -> {
                        if (getIcon == null && method.name != "updateBackground" && method.name != "setCornerRadius") continue
                        module.hookDeoptimized(method).setExceptionMode(ExceptionMode.PROTECTIVE)
                            .setId("cc-tile-smoothing:outline").intercept { chain ->
                                val owner = chain.thisObject
                                val view = target(owner)
                                // The native setter may write the same value as our last override.
                                if (view != null && method.name == "setCornerRadius" && Looper.myLooper() == Looper.getMainLooper()) {
                                    views[view]?.restore()
                                }
                                val result = chain.proceed()
                                if (view != null && (smoothing != 0 || smallTileRadius != 0)) trackOwner(owner, view)
                                result
                            }
                    }
                    "updateBackgroundBlurEnhanceFlag" -> {
                        module.hookDeoptimized(method).setExceptionMode(ExceptionMode.PROTECTIVE)
                            .setId("cc-tile-smoothing:blur-clip").intercept { chain ->
                                val view = target(chain.thisObject)
                                val outline = view?.outlineProvider as? TileOutline
                                if (view != null && outline != null) view.clipToOutline = outline.nativeClip
                                try {
                                    chain.proceed()
                                } finally {
                                    if (view != null && outline != null) outline.nativeClip = view.clipToOutline
                                    if (view != null) trackOwner(chain.thisObject, view)
                                }
                            }
                    }
                }
            }
        }.onFailure {
            HookModuleLogger.log(module, Log.DEBUG, "HyperChanger", "Tile smoothing unavailable for ${type.name}", it)
        }
    }

    private fun track(view: View, tileDrawables: () -> TileDrawables?) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            handler.post { track(view, tileDrawables) }
            return
        }
        if (!views.containsKey(view)) {
            val backgrounds = tileDrawables()
            views[view] = backgrounds
            if (backgrounds != null) view.addOnLayoutChangeListener(onSizeChanged)
        }
        applyShape(view)
    }

    private fun applyShape(view: View) {
        val backgrounds = views[view]
        val radiusAdjustment = if (backgrounds != null) smallTileRadius else 0
        backgrounds?.applyRadius(view, radiusAdjustment)
        val provider = view.outlineProvider ?: return
        val outline = provider as? TileOutline
        if (smoothing == 0 && radiusAdjustment == 0) {
            if (outline != null) {
                view.outlineProvider = outline.nativeProvider
                view.clipToOutline = outline.nativeClip
            }
            return
        }
        val activeOutline = outline ?: TileOutline(provider, view.clipToOutline, backgrounds).also {
            view.outlineProvider = it
        }
        val materialFlags = materialClipFlags(view)
        view.clipToOutline = materialFlags == 0 || activeOutline.nativeClip
        view.invalidateOutline()
    }

    private fun materialClipFlags(view: View): Int =
        runCatching { (blurFlags?.invoke(view) as? Int ?: 0) and MATERIAL_CLIP_FLAGS }.getOrDefault(0)

    private fun usesNativeMaterial(view: View): Boolean =
        materialClipFlags(view) != 0 ||
            runCatching { (viewBlurMode?.invoke(view) as? Int ?: 0) != 0 }.getOrDefault(false)

    private inner class TileOutline(
        val nativeProvider: ViewOutlineProvider,
        var nativeClip: Boolean,
        private val backgrounds: TileDrawables?,
    ) : ViewOutlineProvider() {
        private val bounds = Rect()
        private val path = Path()

        override fun getOutline(view: View, outline: Outline) {
            nativeProvider.getOutline(view, outline)
            val nativeRadius = outline.radius
            if (nativeRadius < 0f || !outline.getRect(bounds) || bounds.isEmpty) return
            val halfSide = minOf(bounds.width(), bounds.height()) / 2f
            val radiusAdjustment = if (backgrounds != null) smallTileRadius else 0
            val radius = if (backgrounds?.hasAdjustedOutlineRadius() == true) {
                nativeRadius.coerceIn(0f, halfSide)
            } else {
                adjustedSmallTileRadius(nativeRadius, halfSide, radiusAdjustment)
            }
            val strength = if (radiusAdjustment == CC_SMALL_TILE_RADIUS_RANGE.last) 0f else smoothing / 100f
            val alpha = outline.alpha
            if (strength > 0f && radius > 0f && !usesNativeMaterial(view)) {
                path.setSmoothTileOutline(bounds, radius, strength)
                outline.setPath(path)
            } else {
                // Xiaomi's native material uses the round-rect geometry to build its mask.
                // Keep that geometry and tune the corner continuously from the native radius.
                val materialRadius = radius * (1f - 0.18f * strength)
                outline.setRoundRect(bounds, materialRadius)
            }
            outline.alpha = alpha
        }
    }

    private class TileDrawables(owner: View, private val enabledBg: Field, private val disabledBg: Field) {
        private data class Radius(val original: Float, val adjusted: Float)

        private val ownerRef = WeakReference(owner)
        private val radii = WeakHashMap<GradientDrawable, Radius>()

        fun restore() {
            radii.forEach { (drawable, radius) ->
                if (drawable.cornerRadius == radius.adjusted && radius.original != radius.adjusted) {
                    drawable.cornerRadius = radius.original
                }
            }
            radii.clear()
        }

        fun hasAdjustedOutlineRadius(): Boolean {
            val owner = ownerRef.get() ?: return false
            val drawable = enabledBg.get(owner) as? GradientDrawable ?: disabledBg.get(owner) as? GradientDrawable
            return drawable != null && radii.containsKey(drawable)
        }

        fun applyRadius(view: View, adjustment: Int) {
            if (adjustment == 0) {
                restore()
                return
            }
            val halfSide = minOf(view.width, view.height) / 2f
            if (halfSide <= 0f) return
            val owner = ownerRef.get() ?: return
            for (field in arrayOf(enabledBg, disabledBg)) {
                val drawable = field.get(owner) as? GradientDrawable ?: continue
                if (drawable.shape != GradientDrawable.RECTANGLE || drawable.cornerRadii != null) continue
                val current = drawable.cornerRadius
                val original = radii[drawable]?.takeIf { current == it.adjusted }?.original ?: current
                val adjusted = adjustedSmallTileRadius(original, halfSide, adjustment)
                if (adjusted != current) {
                    drawable.mutate()
                    drawable.cornerRadius = adjusted
                }
                radii[drawable] = Radius(original, adjusted)
            }
        }
    }
}

private fun adjustedSmallTileRadius(radius: Float, halfSide: Float, adjustment: Int): Float {
    val original = radius.coerceIn(0f, halfSide)
    return when {
        adjustment < 0 -> original * (1f + adjustment.toFloat() / -CC_SMALL_TILE_RADIUS_RANGE.first)
        adjustment > 0 -> original + (halfSide - original) * (adjustment.toFloat() / CC_SMALL_TILE_RADIUS_RANGE.last)
        else -> original
    }
}

private fun Path.setSmoothTileOutline(bounds: Rect, radius: Float, strength: Float) {
    val halfSide = minOf(bounds.width(), bounds.height()) / 2f
    val r = radius.coerceAtMost(halfSide)
    // Blend two circular-arc cubics into a corner with zero curvature at the straight edges.
    // Keep the curve inside the stock rounded rectangle so its drawable fills the whole clip.
    val extent = r + (minOf(r * 1.45f, halfSide) - r) * strength
    val tangentX = extent - r * (0.2652165f + (0.23f - 0.2652165f) * strength)
    val diagonal = r * (0.2928932f + (0.34f - 0.2928932f) * strength)
    val diagonalTangent = r * (0.1875364f + (0.34f - 0.1875364f) * strength)
    val controlX = diagonal + diagonalTangent
    val controlY = diagonal - diagonalTangent

    rewind()
    for (corner in 0..3) {
        val x = if (corner == 0 || corner == 1) bounds.right.toFloat() else bounds.left.toFloat()
        val y = if (corner == 0 || corner == 3) bounds.top.toFloat() else bounds.bottom.toFloat()
        val sx = if (corner == 0 || corner == 1) -1 else 1
        val sy = if (corner == 0 || corner == 3) 1 else -1
        val swap = corner % 2 != 0
        fun px(u: Float, v: Float) = x + sx * if (swap) v else u
        fun py(u: Float, v: Float) = y + sy * if (swap) u else v
        if (corner == 0) moveTo(px(extent, 0f), py(extent, 0f))
        else lineTo(px(extent, 0f), py(extent, 0f))
        cubicTo(
            px(tangentX, 0f), py(tangentX, 0f),
            px(controlX, controlY), py(controlX, controlY),
            px(diagonal, diagonal), py(diagonal, diagonal),
        )
        cubicTo(
            px(controlY, controlX), py(controlY, controlX),
            px(0f, tangentX), py(0f, tangentX),
            px(0f, extent), py(0f, extent),
        )
    }
    close()
}
