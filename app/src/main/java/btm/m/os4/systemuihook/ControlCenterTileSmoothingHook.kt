// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.os4.systemuihook

import android.content.SharedPreferences
import android.graphics.Outline
import android.graphics.Path
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.View
import android.view.ViewOutlineProvider
import io.github.libxposed.api.XposedInterface.ExceptionMode
import java.util.WeakHashMap

internal class ControlCenterTileSmoothingHook(private val module: HyperSystemUiModule) {
    private companion object {
        private const val TILE_ICON = "miui.systemui.controlcenter.qs.tileview.QSTileItemIconView"
        private const val TILE_CARD = "miui.systemui.controlcenter.qs.tileview.QSCardItemView"
    }

    private val installed = mutableSetOf<Class<*>>()
    // Only the view owns its outline provider. The native provider can reference the tile itself.
    private val views = WeakHashMap<View, Unit>()
    private val handler = Handler(Looper.getMainLooper())
    @Volatile private var smoothing = 0
    private var listening = false
    private val refresh = Runnable { views.keys.toList().forEach(::applySmoothing) }
    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { prefs, key ->
        if (key == null || key == KEY_CC_TILE_CORNER_SMOOTHING) {
            smoothing = readControlCenterTileSmoothing(prefs)
            handler.removeCallbacks(refresh)
            handler.post(refresh)
        }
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
                smoothing = readControlCenterTileSmoothing(prefs)
                listening = true
            }
        }

        runCatching {
            val getIcon = if (type.name == TILE_ICON) type.getMethod("getIcon") else null
            fun target(owner: Any?): View? =
                if (getIcon == null) owner as? View else owner?.let { getIcon.invoke(it) as? View }

            for (constructor in type.declaredConstructors) {
                module.hook(constructor).setExceptionMode(ExceptionMode.PROTECTIVE)
                    .setId("cc-tile-smoothing:view").intercept { chain ->
                        val result = chain.proceed()
                        target(chain.thisObject)?.let(::track)
                        result
                    }
            }
            for (method in type.declaredMethods) {
                when (method.name) {
                    "updateBackground", "setCornerRadius" -> {
                        module.hookDeoptimized(method).setExceptionMode(ExceptionMode.PROTECTIVE)
                            .setId("cc-tile-smoothing:outline").intercept { chain ->
                                val result = chain.proceed()
                                if (smoothing != 0) target(chain.thisObject)?.let(::track)
                                result
                            }
                    }
                    "updateBackgroundBlurEnhanceFlag" -> {
                        module.hookDeoptimized(method).setExceptionMode(ExceptionMode.PROTECTIVE)
                            .setId("cc-tile-smoothing:blur-clip").intercept { chain ->
                                val view = if (smoothing != 0) target(chain.thisObject) else null
                                val outline = view?.outlineProvider as? TileOutline
                                if (view != null && outline != null) view.clipToOutline = outline.nativeClip
                                try {
                                    chain.proceed()
                                } finally {
                                    if (view != null && outline != null) outline.nativeClip = view.clipToOutline
                                    view?.let(::track)
                                }
                            }
                    }
                }
            }
        }.onFailure {
            HookModuleLogger.log(module, Log.DEBUG, "HyperChanger", "Tile smoothing unavailable for ${type.name}", it)
        }
    }

    private fun track(view: View) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            handler.post { track(view) }
            return
        }
        views[view] = Unit
        applySmoothing(view)
    }

    private fun applySmoothing(view: View) {
        val provider = view.outlineProvider ?: return
        val outline = provider as? TileOutline
        if (smoothing == 0) {
            if (outline != null) {
                view.outlineProvider = outline.nativeProvider
                view.clipToOutline = outline.nativeClip
            }
            return
        }
        if (outline == null) view.outlineProvider = TileOutline(provider, view.clipToOutline)
        view.clipToOutline = true
        view.invalidateOutline()
    }

    private inner class TileOutline(
        val nativeProvider: ViewOutlineProvider,
        var nativeClip: Boolean,
    ) : ViewOutlineProvider() {
        private val bounds = Rect()
        private val path = Path()

        override fun getOutline(view: View, outline: Outline) {
            nativeProvider.getOutline(view, outline)
            val radius = outline.radius
            val strength = smoothing / 100f
            if (strength == 0f || radius <= 0f || !outline.getRect(bounds) || bounds.isEmpty) return
            val alpha = outline.alpha
            path.setSmoothTileOutline(bounds, radius, strength)
            outline.setPath(path)
            outline.alpha = alpha
        }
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
