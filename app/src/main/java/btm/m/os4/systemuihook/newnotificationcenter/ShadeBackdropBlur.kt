// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 btm_m
package btm.m.os4.systemuihook.newnotificationcenter

import android.view.View
import btm.m.os4.systemuihook.hypermusiccover.Xp
import io.github.libxposed.api.XposedInterface
import java.lang.ref.WeakReference
import java.lang.reflect.Field
import java.lang.reflect.Method
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Applies a smoothstep gesture envelope to the native window blur without changing row materials.
 * Deduplicates integer radius writes so unchanged blur steps never trigger redundant
 * ViewRootImpl / SurfaceFlinger BlurUtils transactions on 120 Hz frames.
 */
object ShadeBackdropBlur {
    private var ownedRoot: View? = null
    private var requestedRadius = 0
    private var peakViewRadius = 0
    private var lastWrittenViewRadius = -1
    private var setter: Method? = null
    private var getter: Method? = null
    private var writing = false
    private var amount = 1f
    private var wallpaperAlpha = 0f

    private var surfaceRoot = WeakReference<View>(null)
    private var surfaceRadius = 0
    private var requestedSurfaceRadius = 0
    private var peakSurfaceRadius = 0
    private var lastWrittenSurfaceRadius = -1
    private var surfaceController = WeakReference<Any>(null)
    private var surfaceTarget = WeakReference<Any>(null)
    private var surfaceApply: Method? = null
    private var writingSurface = false

    private var viewRootGetView: Method? = null
    private var lastTargetField: Field? = null
    private var lastAppliedBlurField: Field? = null

    fun install(loader: ClassLoader) {
        try {
            val s = View::class.java.getDeclaredMethod("setMiBackgroundBlurRadius", Int::class.javaPrimitiveType).apply {
                isAccessible = true
            }
            val g = View::class.java.getDeclaredMethod("getMiBackgroundBlurRadius").apply {
                isAccessible = true
            }
            setter = s
            getter = g
            Xp.api().hook(s)
                .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                .intercept { chain ->
                    if (writing || chain.thisObject !== ownedRoot) return@intercept chain.proceed()
                    val arg0 = chain.args.firstOrNull() as? Int ?: return@intercept chain.proceed()
                    requestedRadius = arg0
                    if (arg0 > peakViewRadius) peakViewRadius = arg0
                    val scaled = scaledRadius()
                    lastWrittenViewRadius = scaled
                    val args = chain.args.toTypedArray()
                    args[0] = scaled
                    chain.proceed(args)
                }
        } catch (error: Throwable) {
            setter = null
            getter = null
            Xp.log("[ImmersiveShade] staged backdrop blur control unavailable: $error")
        }

        try {
            val blurUtilsClass = Xp.findClass("com.android.systemui.statusbar.BlurUtils", loader)
            val viewRootClass = Xp.findClass("android.view.ViewRootImpl", loader)
            val apply = blurUtilsClass.getDeclaredMethod("applyBlur", viewRootClass, Int::class.javaPrimitiveType).apply {
                isAccessible = true
            }
            surfaceApply = apply
            viewRootGetView = ShadeReflect.findMethod(viewRootClass, "getView")
            lastTargetField = ShadeReflect.findField(blurUtilsClass, "lastTargetViewRootImpl")
            lastAppliedBlurField = ShadeReflect.findField(blurUtilsClass, "lastAppliedBlur")

            Xp.api().hook(apply)
                .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                .intercept { chain ->
                    if (!ImmersiveShadeController.isEnabled() && ownedRoot == null) {
                        return@intercept chain.proceed()
                    }
                    val target = chain.args.getOrNull(0)
                    val view = if (target != null) {
                        try { viewRootGetView?.invoke(target) as? View } catch (_: Throwable) { null }
                    } else null
                    val arg1 = chain.args.getOrNull(1) as? Int
                    var modifiedArgs: Array<Any?>? = null
                    if (!writingSurface && view != null && arg1 != null) {
                        surfaceRoot = WeakReference(view)
                        surfaceController = WeakReference(chain.thisObject)
                        surfaceTarget = WeakReference(target)
                        requestedSurfaceRadius = arg1
                        if (view === ownedRoot) {
                            if (arg1 > peakSurfaceRadius) peakSurfaceRadius = arg1
                            val scaled = scaledSurfaceRadius()
                            lastWrittenSurfaceRadius = scaled
                            modifiedArgs = chain.args.toTypedArray()
                            modifiedArgs[1] = scaled
                        }
                    }
                    val result = if (modifiedArgs != null) chain.proceed(modifiedArgs) else chain.proceed()
                    try {
                        val controller = chain.thisObject
                        if (target != null && lastTargetField?.get(controller) === target) {
                            if (surfaceRoot.get() === view) {
                                val applied = ShadeReflect.readInt(lastAppliedBlurField, controller)
                                surfaceRadius = max(0, applied)
                            }
                        }
                    } catch (_: Throwable) {}
                    result
                }
        } catch (error: Throwable) {
            Xp.log("[ImmersiveShade] window blur radius observation unavailable: $error")
        }
    }

    @JvmStatic
    fun update(root: View?, enabled: Boolean, @Suppress("UNUSED_PARAMETER") progress: Float) {
        if (root === ownedRoot && enabled) {
            updateAmount()
            return
        }
        release()
        val g = getter
        if (!enabled || root == null || setter == null || g == null) return
        try {
            requestedRadius = (g.invoke(root) as Number).toInt()
            peakViewRadius = max(0, requestedRadius)
            peakSurfaceRadius = max(0, requestedSurfaceRadius)
            ownedRoot = root
            // Keep the translucent glass drag phase completely clear (0 blur) in both pull-down
            // and swipe-up directions so OEM's 200px expandHeight threshold never toggles window
            // blur mid-drag. Smoothly ramp blur only when the wallpaper fades in.
            amount = wallpaperAlpha
            lastWrittenViewRadius = -1
            lastWrittenSurfaceRadius = -1
            val wantedView = scaledRadius()
            write(root, wantedView)
            lastWrittenViewRadius = wantedView
            replaySurface(root, scaled = true, force = true)
        } catch (_: Throwable) {
            release()
        }
    }

    private fun scaledRadius(): Int {
        if (amount <= 0.001f) return 0
        return (max(requestedRadius, peakViewRadius) * amount).roundToInt()
    }

    private fun scaledSurfaceRadius(): Int {
        if (amount <= 0.001f) return 0
        return (max(requestedSurfaceRadius, peakSurfaceRadius) * amount).roundToInt()
    }

    fun setWallpaperReveal(root: View?, alpha: Float) {
        if (root == null || root !== ownedRoot) return
        wallpaperAlpha = if (alpha.isFinite()) alpha.coerceIn(0f, 1f) else 0f
        updateAmount()
    }

    private fun updateAmount() {
        val next = wallpaperAlpha
        if (amount == next) return
        amount = next
        val root = ownedRoot ?: return
        val wantedView = scaledRadius()
        if (wantedView != lastWrittenViewRadius) {
            try {
                write(root, wantedView)
                lastWrittenViewRadius = wantedView
            } catch (_: Throwable) {}
        }
        replaySurface(root, scaled = true, force = false)
    }

    private fun replaySurface(root: View?, scaled: Boolean, force: Boolean) {
        val apply = surfaceApply ?: return
        if (root == null || surfaceRoot.get() !== root) return
        val controller = surfaceController.get() ?: return
        val target = surfaceTarget.get() ?: return
        val wanted = if (scaled) scaledSurfaceRadius() else requestedSurfaceRadius
        if (!force && wanted == lastWrittenSurfaceRadius) return
        val previous = writingSurface
        writingSurface = true
        try {
            apply.invoke(controller, target, wanted)
            lastWrittenSurfaceRadius = wanted
        } catch (_: Throwable) {
        } finally {
            writingSurface = previous
        }
    }

    /** Both radii are already in pixels; never multiply them by display density again. */
    fun currentRadius(root: View?): Int {
        if (root == null || root !== ownedRoot) return 0
        return max(max(0, scaledRadius()), if (surfaceRoot.get() === root) surfaceRadius else 0)
    }

    @JvmStatic
    fun release() {
        val previous = ownedRoot
        ownedRoot = null
        wallpaperAlpha = 0f
        peakViewRadius = 0
        peakSurfaceRadius = 0
        lastWrittenViewRadius = -1
        lastWrittenSurfaceRadius = -1
        if (previous == null) return
        try {
            write(previous, requestedRadius)
        } catch (_: Throwable) {}
        replaySurface(previous, scaled = false, force = true)
    }

    private fun write(view: View, radius: Int) {
        val s = setter ?: return
        val previous = writing
        writing = true
        try {
            s.invoke(view, radius)
        } finally {
            writing = previous
        }
    }
}
