// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 btm_m
package btm.m.os4.systemuihook

import android.content.SharedPreferences
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Path
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.view.View
import android.view.ViewTreeObserver
import android.view.WindowManager
import java.util.WeakHashMap
import kotlin.math.roundToInt

/** The handle view spans more than the pill. Restrict the compositor to its actual draw path. */
internal class GestureHandleBlurMaterial(preferences: SharedPreferences) {
    private val handles = WeakHashMap<View, Layer?>()
    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == null || key == KEY_HIDE_GLOBAL_GESTURE_HANDLE || key.startsWith("gesture_handle_")) {
            synchronized(handles) { handles.keys.toList() }.forEach { it.postInvalidateOnAnimation() }
        }
    }

    init {
        runCatching { preferences.registerOnSharedPreferenceChangeListener(listener) }
    }

    fun attach(handle: View) {
        synchronized(handles) { handles[handle] = null }
    }

    fun detach(handle: View) {
        clear(handle)
        synchronized(handles) { handles.remove(handle) }
    }

    fun clear(handle: View) {
        val layer = synchronized(handles) {
            val previous = handles[handle] ?: return
            handles[handle] = null
            previous
        }
        layer.release()
    }

    fun draw(handle: View, canvas: Canvas, bounds: RectF, corner: Float, blur: Int) {
        if (blur == 0 || bounds.isEmpty || corner <= 0f || !handle.isAttachedToWindow) {
            clear(handle)
            return
        }
        if (!canvas.isHardwareAccelerated) return
        val layer = synchronized(handles) {
            handles[handle] ?: Layer(handle).also { handles[handle] = it }
        }
        layer.draw(canvas, bounds, corner, blur * 120 / 100)
    }

    private class Layer(private val handle: View) : ViewTreeObserver.OnPreDrawListener {
        private var region: Drawable? = null
        private var useVendorBlur = false
        private var failed = false
        private val lastBounds = RectF()
        private var lastCorner = 0f
        private var lastRadius = 0

        fun draw(canvas: Canvas, bounds: RectF, corner: Float, radius: Int) {
            if (failed) return
            if (!useVendorBlur) {
                try {
                    drawWindowBlur(canvas, bounds, corner, radius)
                    return
                } catch (error: Throwable) {
                    releaseRegion()
                    ModuleLog.w("GestureHandleBlur", "Window blur unavailable, trying MiBlur", error)
                    useVendorBlur = true
                    lastRadius = 0
                }
            }
            if (lastBounds == bounds && lastCorner == corner && lastRadius == radius) return
            runCatching {
                val path = Path().apply { addRoundRect(bounds, corner, corner, Path.Direction.CW) }
                val view = View::class.java
                view.getMethod("setMiBackgroundBlurPath", Path::class.java).invoke(handle, path)
                if (lastRadius != radius) {
                    HyperOsBackdropMaterial.apply(handle, 0, radius, Color.TRANSPARENT, false)
                    check(view.getMethod("getPassWindowBlurEnabled").invoke(handle) == true) {
                        "Navigation window declined MiBlur sampling"
                    }
                    if (lastRadius == 0) ModuleLog.i("GestureHandleBlur", "MiBlur enabled for navigation handle")
                }
                lastBounds.set(bounds)
                lastCorner = corner
                lastRadius = radius
            }.onFailure {
                failed = true
                clearVendorBlur()
                ModuleLog.w("GestureHandleBlur", "MiBlur unavailable, using adaptive tint only", it)
            }
        }

        // The navigation window is translucent. Register a rounded region with its own
        // ViewRootImpl so SurfaceFlinger samples the app below the window.
        private fun drawWindowBlur(canvas: Canvas, bounds: RectF, corner: Float, radius: Int) {
            val drawable = region ?: run {
                val wm = handle.context.getSystemService(WindowManager::class.java)
                check(wm?.isCrossWindowBlurEnabled == true) { "Cross-window blur disabled" }
                val root = checkNotNull(View::class.java.getMethod("getViewRootImpl").invoke(handle))
                val created = root.javaClass.getMethod("createBackgroundBlurDrawable").invoke(root) as Drawable
                region = created
                handle.viewTreeObserver.addOnPreDrawListener(this)
                created
            }
            val changed = lastRadius != radius || lastCorner != corner || lastBounds != bounds
            if (changed) {
                if (lastRadius != radius) {
                    drawable.javaClass.getMethod("setBlurRadius", Int::class.javaPrimitiveType).invoke(drawable, radius)
                }
                if (lastCorner != corner) {
                    drawable.javaClass.getMethod("setCornerRadius", Float::class.javaPrimitiveType).invoke(drawable, corner)
                }
                drawable.setBounds(bounds.left.roundToInt(), bounds.top.roundToInt(),
                    bounds.right.roundToInt(), bounds.bottom.roundToInt())
                if (lastRadius == 0) ModuleLog.i("GestureHandleBlur", "Window blur registered for $bounds, radius=$radius")
                lastBounds.set(bounds)
                lastCorner = corner
                lastRadius = radius
                // The window collects blur regions in pre-draw, before this onDraw.
                handle.postInvalidateOnAnimation()
            }
            drawable.draw(canvas)
        }

        override fun onPreDraw(): Boolean {
            val drawable = region ?: return true
            // View alpha can animate without re-recording onDraw. Blur alpha belongs
            // to the window, while the user opacity controls the adaptive tint.
            val alpha = if (handle.isShown) (handle.alpha * 255).roundToInt().coerceIn(0, 255) else 0
            if (drawable.alpha != alpha) {
                drawable.alpha = alpha
                handle.invalidate()
            }
            return true
        }

        fun release() {
            releaseRegion()
            if (useVendorBlur && !failed) clearVendorBlur()
        }

        private fun releaseRegion() {
            val drawable = region ?: return
            region = null
            handle.viewTreeObserver.takeIf { it.isAlive }?.removeOnPreDrawListener(this)
            drawable.alpha = 0
            drawable.setVisible(false, false)
            handle.postInvalidateOnAnimation()
        }

        private fun clearVendorBlur() {
            HyperOsBackdropMaterial.clear(handle)
            runCatching {
                View::class.java.getMethod("setMiBackgroundBlurRadius", Int::class.javaPrimitiveType).invoke(handle, 0)
                View::class.java.getMethod("setMiBackgroundBlurPath", Path::class.java).invoke(handle, Path())
            }
        }
    }
}
