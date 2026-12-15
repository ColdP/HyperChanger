// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 btm_m
package btm.m.os4.systemuihook.newnotificationcenter

import android.graphics.Bitmap
import android.graphics.Rect
import android.hardware.HardwareBuffer
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import btm.m.os4.systemuihook.hypermusiccover.Xp
import java.lang.reflect.Array as ReflectArray
import java.lang.reflect.Constructor
import java.lang.reflect.Method
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.Callable
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** Async hardware frames for the optical edge; the shade window is always excluded. */
internal object ShadeBackdropCapture {
    private val ui = Handler(Looper.getMainLooper())
    private val locationBuf = IntArray(2)
    private val worker = ThreadPoolExecutor(
        1,
        1,
        0L,
        TimeUnit.MILLISECONDS,
        ArrayBlockingQueue(1),
        { task -> Thread(task, "immersive-shade-backdrop").apply { isDaemon = true } },
        { task, executor ->
            val discarded = executor.queue.poll()
            if (discarded is CaptureTask) discarded.discard()
            if (!executor.isShutdown) executor.execute(task)
            else if (task is CaptureTask) task.discard()
        },
    )

    @Volatile private var warned = false
    private val excludeLayerNames = arrayOf(
        "NotificationShade#",
        "StatusBar#",
        "NavigationBar0#",
        "DynamicIslandWindow#",
    )

    // Cached reflection handles resolved once on first capture.
    private var apiResolved = false
    private var getViewRootImpl: Method? = null
    private var getSurfaceControl: Method? = null
    private var surfaceIsValid: Method? = null
    private var surfaceControlClass: Class<*>? = null
    private var builderCtor: Constructor<*>? = null
    private var setSourceCrop: Method? = null
    private var setFrameScale: Method? = null
    private var setExcludeLayers: Method? = null
    private var setMiCaptureMode: Method? = null
    private var setExcludeOrIncludeLayerNames: Method? = null
    private var buildArgs: Method? = null
    private var createSyncCaptureListener: Method? = null
    private var getWindowManagerService: Method? = null
    private var captureDisplay: Method? = null
    private var getBuffer: Method? = null
    private var getHardwareBuffer: Method? = null
    private var asBitmap: Method? = null

    fun request(root: ViewGroup, top: Int, bottom: Int, scale: Float, callback: (Bitmap?) -> Unit) {
        try {
            val width = root.width
            val height = root.height
            if (width <= 0 || height <= 0 || root.display == null) {
                callback(null)
                return
            }
            val vrMethod = getViewRootImpl ?: ShadeReflect.findMethod(View::class.java, "getViewRootImpl").also {
                getViewRootImpl = it
            }
            val viewRoot = vrMethod?.invoke(root)
            if (viewRoot == null) {
                callback(null)
                return
            }
            val scMethod = getSurfaceControl ?: ShadeReflect.findMethod(viewRoot.javaClass, "getSurfaceControl").also {
                getSurfaceControl = it
            }
            val surface = scMethod?.invoke(viewRoot)
            if (surface == null) {
                callback(null)
                return
            }
            val validMethod = surfaceIsValid ?: ShadeReflect.findMethod(surface.javaClass, "isValid").also {
                surfaceIsValid = it
            }
            if (validMethod?.invoke(surface) != true) {
                callback(null)
                return
            }
            val displayId = root.display.displayId
            root.getLocationOnScreen(locationBuf)
            val crop = Rect(
                locationBuf[0],
                locationBuf[1] + top,
                locationBuf[0] + width,
                locationBuf[1] + bottom,
            )
            val boundedScale = if (scale.isFinite() && scale > 0f) scale.coerceAtMost(1f) else 1f
            worker.execute(CaptureTask({ capture(displayId, crop, boundedScale, surface) }, callback))
        } catch (error: Throwable) {
            warn(error)
            callback(null)
        }
    }

    private class CaptureTask(
        private val capture: Callable<Bitmap?>,
        private val callback: (Bitmap?) -> Unit,
    ) : Runnable {
        override fun run() {
            val result = try {
                capture.call()
            } catch (error: Throwable) {
                warn(error)
                null
            }
            ui.post { callback(result) }
        }

        fun discard() {
            ui.post { callback(null) }
        }
    }

    private fun ensureCaptureApi() {
        if (apiResolved) return
        val captureClass = try {
            Class.forName("android.window.ScreenCaptureInternal")
        } catch (_: ClassNotFoundException) {
            Class.forName("android.window.ScreenCapture")
        }
        val builderClass = Class.forName("${captureClass.name}\$CaptureArgs\$Builder")
        val scClass = Class.forName("android.view.SurfaceControl")
        surfaceControlClass = scClass
        builderCtor = builderClass.getDeclaredConstructor().apply { isAccessible = true }
        setSourceCrop = ShadeReflect.findMethod(builderClass, "setSourceCrop", Rect::class.java)
        setFrameScale = ShadeReflect.findMethod(builderClass, "setFrameScale", Float::class.javaPrimitiveType!!)
        setExcludeLayers = ShadeReflect.findMethod(builderClass, "setExcludeLayers", ReflectArray.newInstance(scClass, 0).javaClass)
        setMiCaptureMode = ShadeReflect.findMethod(builderClass, "setMiCaptureMode", Int::class.javaPrimitiveType!!)
        setExcludeOrIncludeLayerNames = ShadeReflect.findMethod(builderClass, "setExcludeOrIncludeLayerNames", Array<String>::class.java)
        buildArgs = ShadeReflect.findMethod(builderClass, "build")
        createSyncCaptureListener = captureClass.getMethod("createSyncCaptureListener")
        getWindowManagerService = Class.forName("android.view.WindowManagerGlobal").getMethod("getWindowManagerService")
        apiResolved = true
    }

    private fun capture(displayId: Int, crop: Rect, scale: Float, shadeSurface: Any): Bitmap? {
        ensureCaptureApi()
        val builder = builderCtor!!.newInstance()
        setSourceCrop!!.invoke(builder, crop)
        setFrameScale!!.invoke(builder, scale)
        val excluded = ReflectArray.newInstance(surfaceControlClass!!, 1)
        ReflectArray.set(excluded, 0, shadeSurface)
        setExcludeLayers!!.invoke(builder, excluded)
        // Native name exclusions survive WMS layer conversion so we never sample ourselves.
        setMiCaptureMode!!.invoke(builder, 1)
        setExcludeOrIncludeLayerNames!!.invoke(builder, excludeLayerNames)
        val args = buildArgs!!.invoke(builder)
        val listener = createSyncCaptureListener!!.invoke(null)
        val manager = getWindowManagerService!!.invoke(null)
        val capMethod = captureDisplay ?: manager.javaClass.methods.firstOrNull {
            it.name == "captureDisplay" && it.parameterCount == 3
        }?.also { captureDisplay = it }
        if (capMethod != null) {
            capMethod.invoke(manager, displayId, args, listener)
        } else {
            Xp.callMethod(manager, "captureDisplay", displayId, args, listener)
        }
        val bufMethod = getBuffer ?: ShadeReflect.findMethod(listener.javaClass, "getBuffer").also { getBuffer = it }
        val buffer = bufMethod?.invoke(listener) ?: return null
        var hardware: Bitmap? = null
        var nativeBuffer: HardwareBuffer? = null
        try {
            val hbMethod = getHardwareBuffer ?: ShadeReflect.findMethod(buffer.javaClass, "getHardwareBuffer").also { getHardwareBuffer = it }
            val bmpMethod = asBitmap ?: ShadeReflect.findMethod(buffer.javaClass, "asBitmap").also { asBitmap = it }
            nativeBuffer = hbMethod?.invoke(buffer) as? HardwareBuffer
            hardware = bmpMethod?.invoke(buffer) as? Bitmap
            val result = hardware
            hardware = null
            return result
        } finally {
            hardware?.recycle()
            nativeBuffer?.close()
        }
    }

    @Synchronized
    private fun warn(error: Throwable) {
        if (warned) return
        warned = true
        Xp.log("[ImmersiveShade] edge backdrop unavailable; retaining clear glass highlight: $error")
    }
}
