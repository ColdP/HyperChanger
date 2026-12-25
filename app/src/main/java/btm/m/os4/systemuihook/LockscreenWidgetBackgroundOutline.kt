// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.os4.systemuihook

import android.content.pm.ApplicationInfo
import android.graphics.Outline
import android.view.View
import android.view.ViewOutlineProvider
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline as ComposeOutline
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.kyant.shapes.RoundedCornerStyle
import com.kyant.shapes.RoundedRectangle

private val CAPSULE_PREVIEW_SHAPE = CircleShape
private val SMALL_RADIUS_PREVIEW_SHAPE = RoundedRectangle(LockscreenWidgetBackgroundShape.SMALL_RADIUS.radiusDp.dp, RoundedCornerStyle.Continuous)
private val LARGE_RADIUS_PREVIEW_SHAPE = RoundedRectangle(LockscreenWidgetBackgroundShape.LARGE_RADIUS.radiusDp.dp, RoundedCornerStyle.Continuous)

internal fun LockscreenWidgetBackgroundShape.previewShape() = when (this) {
    LockscreenWidgetBackgroundShape.CAPSULE -> CAPSULE_PREVIEW_SHAPE
    LockscreenWidgetBackgroundShape.SMALL_RADIUS -> SMALL_RADIUS_PREVIEW_SHAPE
    LockscreenWidgetBackgroundShape.LARGE_RADIUS -> LARGE_RADIUS_PREVIEW_SHAPE
}

internal fun LockscreenWidgetBackgroundShape.contentInsetDp(wide: Boolean): Int = when (this) {
    LockscreenWidgetBackgroundShape.CAPSULE -> if (wide) 3 else 2
    LockscreenWidgetBackgroundShape.SMALL_RADIUS -> 0
    LockscreenWidgetBackgroundShape.LARGE_RADIUS -> if (wide) 2 else 1
}

internal class LockscreenWidgetBackgroundOutline(
    private val capsuleIsOval: Boolean,
) : ViewOutlineProvider() {
    private var shape = LockscreenWidgetBackgroundShape.CAPSULE
    private var nativeSmooth = false
    private var originalSmooth = false

    fun updateShape(view: View, shape: LockscreenWidgetBackgroundShape) {
        if (this.shape == shape) return
        this.shape = shape
        val rounded = shape != LockscreenWidgetBackgroundShape.CAPSULE
        if (rounded && !nativeSmooth) {
            // HyperOS material takes a round-rect outline and smooths it in the renderer.
            nativeSmooth = runCatching {
                val setter = smoothSetter ?: return@runCatching false
                originalSmooth = (smoothGetter?.invoke(view) as? Boolean)
                    ?: (globalSmoothGetter?.invoke(view.context.applicationInfo) as? Boolean)
                    ?: false
                setter.invoke(view, true)
                true
            }.getOrDefault(false)
        } else if (!rounded && nativeSmooth) {
            runCatching { smoothSetter?.invoke(view, originalSmooth) }
            nativeSmooth = false
        }
        view.invalidateOutline()
    }

    override fun getOutline(view: View, outline: Outline) {
        val width = view.width
        val height = view.height
        if (width <= 0 || height <= 0) return
        if (shape == LockscreenWidgetBackgroundShape.CAPSULE) {
            if (capsuleIsOval) {
                outline.setOval(0, 0, width, height)
            } else {
                outline.setRoundRect(0, 0, width, height, minOf(width, height) / 2f)
            }
            return
        }
        val density = view.resources.displayMetrics.density
        if (!nativeSmooth) {
            val smoothOutline = shape.previewShape().createOutline(
                Size(width.toFloat(), height.toFloat()), LayoutDirection.Ltr, Density(density),
            )
            if (smoothOutline is ComposeOutline.Generic) {
                outline.setPath(smoothOutline.path.asAndroidPath())
                return
            }
        }
        val radius = (shape.radiusDp * density).coerceAtMost(minOf(width, height) / 2f)
        outline.setRoundRect(0, 0, width, height, radius)
    }

    private companion object {
        val smoothSetter by lazy {
            val supported = runCatching {
                Class.forName("android.os.SystemProperties")
                    .getMethod("getBoolean", String::class.java, Boolean::class.javaPrimitiveType)
                    .invoke(null, "persist.sys.support_view_smoothcorner", false) == true
            }.getOrDefault(false)
            if (supported) runCatching {
                View::class.java.getDeclaredMethod("setSmoothCornerEnabled", Boolean::class.javaPrimitiveType)
                    .apply { isAccessible = true }
            }.getOrNull() else null
        }
        val smoothGetter by lazy {
            listOf("isSmoothCornerEnabled", "getSmoothCornerEnabled").firstNotNullOfOrNull { name ->
                runCatching { View::class.java.getDeclaredMethod(name).apply { isAccessible = true } }.getOrNull()
            }
        }
        val globalSmoothGetter by lazy {
            runCatching {
                ApplicationInfo::class.java.getDeclaredMethod("getGlobalSmoothCornerEnabled")
                    .apply { isAccessible = true }
            }.getOrNull()
        }
    }
}
