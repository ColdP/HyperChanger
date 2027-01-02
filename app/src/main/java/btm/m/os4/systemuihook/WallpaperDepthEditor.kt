// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.os4.systemuihook

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.RectF
import android.graphics.SurfaceTexture
import android.graphics.drawable.BitmapDrawable
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.Toast
import io.github.libxposed.api.XposedInterface.Chain
import java.lang.ref.WeakReference
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.WeakHashMap
import java.util.concurrent.Executor

private const val KG = "com.miui.keyguard.editor"

internal class WallpaperDepthState {
    val selected = mutableSetOf<Int>()
    var texture = WeakReference<TextureView>(null)
    var hierarchy = WeakReference<ImageView>(null)
    var overlay = WeakReference<ImageView>(null)
    lateinit var image: Bitmap
    var top = 0
    var raw: Bitmap? = null
    var aligned: Bitmap? = null
    var background: Bitmap? = null
    var processing = false
    var active = false
    var effect = 0
    var depthBgDirty = false
    var initialRestored = false
    @Volatile var generation = 0
}

/**
 * Handles both:
 * 1. Extended-wallpaper coordinate alignment for the native depth subject (frame.top > 0).
 * 2. Native live-shader depth-background-only mode: keeps the real native MagicType (Blur, Glass,
 *    Wave/Ripple, Striped Lens, Crystallized, etc.) so MiWallpaper preserves 100% of its native
 *    live GL shaders and wake/unlock/AOD animations, while supplying the subject-inpainted
 *    background ONLY to the lockscreen wallpaper and saving the native cropSubject cutout for
 *    SystemUI's deducted_image_view foreground layer.
 */
internal class WallpaperDepthEditor(
    private val loader: ClassLoader,
    private val theme: Boolean,
    private val worker: Executor,
    private val report: (Throwable) -> Unit,
    private val bind: (Method, (Chain) -> Any?) -> Unit,
    private val state: (View) -> WallpaperDepthState?,
    private val refresh: (View) -> Unit,
) {
    private class ActiveApply(
        val owner: WeakReference<View>,
        val depthBgActive: Boolean,
        val background: Bitmap?,
        val imageWidth: Int,
        val imageHeight: Int,
        val forceWallpaperUpdate: Boolean,
    )

    private val applier = loader.loadClass("$KG.edit.base.TemplateApplier")
    private val base = loader.loadClass("$KG.edit.base.BaseTemplateView")
    private val template = loader.loadClass("$KG.edit.base.EffectsTemplateView")
    private val texture = loader.loadClass("$KG.edit.wallpaper.GLTextureView")
    private val hierarchy = loader.loadClass("$KG.edit.wallpaper.HierarchyImageView")
    private val segment = loader.loadClass("$KG.utils.segment.SegmentInfo")
    private val callback = loader.loadClass("$KG.edit.base.WallpaperChangedCallBack")
    private val config = loader.loadClass("$KG.data.bean.CommonConfig")
    private val info = loader.loadClass("$KG.data.bean.WallpaperInfo")
    private val position = loader.loadClass("$KG.data.bean.WallpaperPositionInfo")
    private val magicTypeClass = loader.loadClass("$KG.data.bean.MagicType")
    private val templateApiImpl = loader.loadClass("$KG.data.template.TemplateApiImpl")
    private val hierarchyEnableClass = runCatching {
        loader.loadClass("$KG.data.bean.LargeScreenHierarchyEnable")
    }.getOrNull()
    private val hierarchyEnableCtor = runCatching {
        hierarchyEnableClass?.getDeclaredConstructor()?.apply { isAccessible = true }
    }.getOrNull()
    private val crop = loader.loadClass("$KG.edit.wallpaper.GestureManager")
        .getDeclaredMethod(if (theme) "h" else "getCropMatrix").apply { isAccessible = true }
    private val getManager = texture.getMethod("getGestureManager")
    private val getSubject = template.getMethod("getSubjectInfo")
    private val getBitmap = segment.getMethod(if (theme) "k" else "getBitmap")
    private val getId = segment.getMethod(if (theme) "toq" else "getId")
    private val makeSegment = segment.getDeclaredConstructor(Long::class.javaPrimitiveType, Bitmap::class.java, RectF::class.java)
    private val values = FloatArray(9)
    private val surfaces = WeakHashMap<View, WallpaperDepthState>()
    private val layers = WeakHashMap<View, WallpaperDepthState>()
    @Volatile private var activeApply: ActiveApply? = null
    private val forceDepthForCropSubject = ThreadLocal<Boolean>()

    private val renderer by lazy {
        texture.declaredFields.single { it.type.name == "com.miui.miwallpaper.opengl.GlassRenderer" }
            .apply { isAccessible = true }
    }
    private val updateTexture by lazy {
        renderer.type.getMethod(if (theme) "s" else "setBitmap", Bitmap::class.java, BooleanArray::class.java)
    }
    private val enqueue by lazy { texture.getMethod(if (theme) "hb" else "queueEvent", Runnable::class.java) }
    private val render by lazy { texture.getMethod(if (theme) "o" else "requestRender") }

    fun install() {
        bind(hierarchy.getDeclaredMethod("onDraw", Canvas::class.java)) { chain ->
            val layer = chain.thisObject as ImageView
            val frame = layers[layer]
            if (frame?.active == true && frame.overlay.get()?.parent != null) {
                // Native closeHierarchy fades out asynchronously on shader selection.
                // Our clear subject overlay occupies this exact z-order during preview.
                null
            } else {
                if (frame != null && frame.top > 0) {
                    runCatching { alignLayer(frame, layer) }.onFailure(report)
                }
                chain.proceed()
            }
        }
        bind(texture.getDeclaredMethod("onSurfaceTextureUpdated", SurfaceTexture::class.java)) { chain ->
            val result = chain.proceed()
            surfaces[chain.thisObject]?.let { frame ->
                runCatching { sync(frame) }.onFailure(report)
            }
            result
        }
        bind(getSubject) { chain ->
            val original = chain.proceed()
            val owner = chain.thisObject as View
            val frame = state(owner)
            val applying = runCatching { owner.read("getApplying") == true }.getOrDefault(false)
            if (frame == null || !applying || (frame.top == 0 && activeApply?.depthBgActive != true)) {
                original
            } else {
                runCatching {
                    val sourceSubject = original?.let { getBitmap.invoke(it) as? Bitmap }
                        ?: frame.raw
                        ?: return@runCatching original
                    val subject = aligned(frame, sourceSubject)
                    makeSegment.newInstance(original?.let { getId.invoke(it) } ?: 0L, subject, null)
                }.onFailure(report).getOrDefault(original)
            }
        }

        installHierarchyEnableHooks()
        installNativeApplyPipelineHooks()

        bind(applier.getDeclaredMethod(if (theme) "zurt" else "applyTemplate",
            base, Boolean::class.javaPrimitiveType)) { chain ->
            val owner = chain.getArg(0) as View
            val frame = state(owner)
            val appContext = owner.context.applicationContext ?: owner.context
            if (frame != null && frame.active) {
                val bg = frame.background?.takeUnless { it.isRecycled }
                if (bg == null) {
                    Toast.makeText(
                        owner.context,
                        UnlockIslandRuntime.tr(owner.context, "wallpaperDepthPending", "正在处理景深背景，请稍后再试"),
                        Toast.LENGTH_SHORT,
                    ).show()
                    return@bind null
                }
                runCatching { prepareNativeDepthBgMetadata(owner) }.onFailure(report)
                activeApply = ActiveApply(
                    owner = WeakReference(owner),
                    depthBgActive = true,
                    background = bg,
                    imageWidth = frame.image.width,
                    imageHeight = frame.image.height,
                    forceWallpaperUpdate = true,
                )
                persistDepthBgActiveFlag(appContext, true)
            } else {
                val dirty = frame?.depthBgDirty == true
                activeApply = if (dirty) {
                    ActiveApply(
                        owner = WeakReference(owner),
                        depthBgActive = false,
                        background = null,
                        imageWidth = 0,
                        imageHeight = 0,
                        forceWallpaperUpdate = true,
                    )
                } else {
                    null
                }
                persistDepthBgActiveFlag(appContext, false)
            }
            try {
                chain.proceed()
            } finally {
                if (runCatching { owner.read("getApplying") != true }.getOrDefault(true)) {
                    if (activeApply?.owner?.get() === owner) activeApply = null
                }
            }
        }

        bind(base.declaredMethods.single { it.name == "onApplied" && it.parameterCount == 3 }) { chain ->
            val owner = chain.thisObject as View
            val frame = state(owner)
            try {
                chain.proceed()
            } finally {
                if (activeApply?.owner?.get() === owner) {
                    activeApply = null
                }
                frame?.depthBgDirty = false
            }
        }

        val context = callback.declaredFields.single { it.type == WeakReference::class.java }
            .apply { isAccessible = true }
        bind(callback.getDeclaredMethod(if (theme) "zy" else "doCallBack", segment)) { chain ->
            val result = chain.proceed()
            // ImageSegmentEditor assigns its field *after* doCallBack returns.
            val owner = (context.get(chain.thisObject) as? WeakReference<*>)?.get() as? View
            owner?.post {
                runCatching {
                    state(owner)?.let { frame ->
                        trackLayer(owner, frame)
                        sync(frame)
                    }
                    refresh(owner)
                }.onFailure(report)
            }
            result
        }
    }

    /**
     * Hooks TemplateApiImpl's native save flow so depth-background-only keeps the REAL native
     * MagicType (preserving all MiWallpaper GL shaders & animations), saves cropSubject natively,
     * and passes the subject-inpainted background ONLY to the lockscreen wallpaper (leaving the
     * desktop wallpaper intact with the subject).
     */
    private fun installNativeApplyPipelineHooks() {
        // 1. MagicType.isDepth(Integer) -> returns true only inside the cropSubject save lambda.
        runCatching {
            val isDepth = magicTypeClass.declaredMethods.firstOrNull {
                it.name == "isDepth" && it.parameterCount == 1
            }
            if (isDepth != null) {
                bind(isDepth) { chain ->
                    if (forceDepthForCropSubject.get() == true) true else chain.proceed()
                }
            }
        }.onFailure(report)

        // 2. TemplateApiImpl's static cropSubject lambda (AOD: applyEditPageTemplate$lambda$50$lambda$44,
        //    ThemeManager: bz2). Matched cleanly by its unique 7-parameter signature.
        runCatching {
            val cropSubjectLambda = templateApiImpl.declaredMethods.firstOrNull { m ->
                Modifier.isStatic(m.modifiers) && m.parameterCount == 7 &&
                    m.parameterTypes[0] == position &&
                    m.parameterTypes[1] == info &&
                    m.parameterTypes[2] == templateApiImpl &&
                    m.parameterTypes[3] == Bitmap::class.java &&
                    m.parameterTypes[4] == config &&
                    m.parameterTypes[5] == String::class.java
            }
            if (cropSubjectLambda != null) {
                bind(cropSubjectLambda) { chain ->
                    if (activeApply?.depthBgActive == true) {
                        forceDepthForCropSubject.set(true)
                        try {
                            chain.proceed()
                        } finally {
                            forceDepthForCropSubject.remove()
                        }
                    } else {
                        chain.proceed()
                    }
                }
            }
        }.onFailure(report)

        // 3. TemplateApiImpl.applyImageWallpaper (AOD: applyImageWallpaper, ThemeManager: bek6).
        //    Unique 11-parameter signature where arg 0 = cropped bitmap, arg 3 = WallpaperInfo,
        //    arg 5 = isLock, arg 7 = optional composed bitmap.
        runCatching {
            val applyImage = templateApiImpl.declaredMethods.firstOrNull { m ->
                m.parameterCount == 11 &&
                    m.parameterTypes[0] == Bitmap::class.java &&
                    m.parameterTypes[1] == Boolean::class.javaPrimitiveType &&
                    m.parameterTypes[2] == String::class.java &&
                    m.parameterTypes[3] == info &&
                    m.parameterTypes[4] == Boolean::class.javaPrimitiveType &&
                    m.parameterTypes[5] == Boolean::class.javaPrimitiveType &&
                    m.parameterTypes[6] == Boolean::class.javaPrimitiveType &&
                    m.parameterTypes[7] == Bitmap::class.java
            }
            if (applyImage != null) {
                bind(applyImage) { chain ->
                    val current = activeApply
                    val isLock = chain.getArg(5) == true
                    val bg = current?.background?.takeUnless { it.isRecycled }
                    if (current != null && current.depthBgActive && isLock && bg != null) {
                        val origBitmap = chain.getArg(0) as? Bitmap
                        val wpInfo = chain.getArg(3)
                        val cropInfo = runCatching { wpInfo?.read("getPositionInfo") }.getOrNull()
                        if (origBitmap != null && !origBitmap.isRecycled) {
                            val croppedBg = runCatching {
                                if (cropInfo != null) {
                                    val left = position.getMethod("getLeft").invoke(cropInfo) as Float
                                    val top = position.getMethod("getTop").invoke(cropInfo) as Float
                                    val right = position.getMethod("getRight").invoke(cropInfo) as Float
                                    val bottom = position.getMethod("getBottom").invoke(cropInfo) as Float
                                    WallpaperDepth.cropBackground(
                                        background = bg,
                                        imageWidth = current.imageWidth,
                                        imageHeight = current.imageHeight,
                                        left = left,
                                        top = top,
                                        right = right,
                                        bottom = bottom,
                                        targetWidth = origBitmap.width,
                                        targetHeight = origBitmap.height,
                                    )
                                } else {
                                    WallpaperDepth.cropBackground(
                                        background = bg,
                                        imageWidth = current.imageWidth,
                                        imageHeight = current.imageHeight,
                                        left = 0f,
                                        top = 0f,
                                        right = current.imageWidth.toFloat(),
                                        bottom = current.imageHeight.toFloat(),
                                        targetWidth = origBitmap.width,
                                        targetHeight = origBitmap.height,
                                    )
                                }
                            }.onFailure(report).getOrNull()
                            if (croppedBg != null) {
                                val args = chain.args.toTypedArray()
                                args[0] = croppedBg
                                args[7] = null
                                return@bind chain.proceed(args)
                            }
                        }
                    }
                    chain.proceed()
                }
            }
        }.onFailure(report)

        // 4. Force wallpaper re-push when toggling depth-background-only ON or OFF on the same photo.
        runCatching {
            val changedMethods = templateApiImpl.declaredMethods.filter { m ->
                m.returnType == Boolean::class.javaPrimitiveType && m.parameterCount == 2 && (
                    (m.parameterTypes[0] == config && m.parameterTypes[1] == config) ||
                        (m.parameterTypes[0] == info && m.parameterTypes[1] == info && m.name == "isWallpaperFileChanged")
                    )
            }
            for (method in changedMethods) {
                bind(method) { chain ->
                    if (activeApply?.forceWallpaperUpdate == true) true else chain.proceed()
                }
            }
        }.onFailure(report)
    }

    private fun installHierarchyEnableHooks() {
        runCatching {
            val avoidController = loader.loadClass("$KG.utils.HierarchyImageAvoidController")
            val viewField = avoidController.declaredFields.firstOrNull { it.type == hierarchy }
                ?.apply { isAccessible = true }
            val isEnabled = avoidController.declaredMethods.firstOrNull {
                it.name in setOf("isHierarchyEnable", "qrj") &&
                    it.parameterCount == 0 &&
                    it.returnType == java.lang.Boolean.TYPE
            }
            if (isEnabled != null) {
                bind(isEnabled) { chain ->
                    if (activeApply?.depthBgActive == true) return@bind true
                    val bound = viewField?.get(chain.thisObject) as? View
                    if (bound != null && layers[bound]?.active == true) return@bind true
                    chain.proceed()
                }
            }
        }.onFailure(report)

        runCatching {
            val screenshotSourceKt = loader.loadClass("$KG.data.bean.ScreenshotSourceKt")
            val createEnable = screenshotSourceKt.declaredMethods.firstOrNull {
                it.name == "createScreenHierarchyEnable" && it.parameterCount == 1
            }
            if (createEnable != null) {
                bind(createEnable) { chain ->
                    if (activeApply?.depthBgActive == true) {
                        newHierarchyEnable() ?: chain.proceed()
                    } else {
                        chain.proceed()
                    }
                }
            }
        }.onFailure(report)

        runCatching {
            val updateFrom = hierarchyEnableClass?.declaredMethods?.firstOrNull {
                it.name == "updateFrom" && it.parameterCount == 1
            }
            if (updateFrom != null) {
                bind(updateFrom) { chain ->
                    if (activeApply?.depthBgActive == true) null else chain.proceed()
                }
            }
        }.onFailure(report)
    }

    private fun prepareNativeDepthBgMetadata(owner: View) {
        val data = owner.read("getWallpaperInfo") ?: return
        info.getMethod("setSupportSubject", Boolean::class.javaPrimitiveType).invoke(data, true)
        if (hierarchyEnableClass != null) {
            newHierarchyEnable()?.let {
                info.getMethod("setLargeScreenHierarchyEnable", hierarchyEnableClass).invoke(data, it)
            }
        }
    }

    private fun persistDepthBgActiveFlag(appContext: Context, active: Boolean) {
        val value = if (active) 1 else 0
        if (writeLockscreenClockGlassIntSystem(appContext, KEY_LOCKSCREEN_DEPTH_BG_ACTIVE_SYSTEM, value, allowRootFallback = false)) {
            return
        }
        worker.execute {
            writeLockscreenClockGlassIntSystem(appContext, KEY_LOCKSCREEN_DEPTH_BG_ACTIVE_SYSTEM, value, allowRootFallback = true)
        }
    }

    private fun newHierarchyEnable(): Any? = runCatching {
        hierarchyEnableCtor?.newInstance()
    }.getOrNull()

    private fun Any.read(name: String) = javaClass.getMethod(name).invoke(this)

    private fun trackLayer(owner: View, frame: WallpaperDepthState) {
        val layer = owner.read("getHierarchyLayer") as? ImageView ?: return
        if (frame.hierarchy.get() !== layer) {
            frame.hierarchy.get()?.let { layers.remove(it) }
            layers[layer] = frame
            frame.hierarchy = WeakReference(layer)
        }
    }

    fun attach(owner: View, view: TextureView, frame: WallpaperDepthState, image: Bitmap, top: Int) {
        frame.texture.get()?.let { surfaces.remove(it) }
        frame.texture = WeakReference(view)
        surfaces[view] = frame
        trackLayer(owner, frame)
        frame.image = image
        frame.top = top
        frame.generation++
        frame.processing = false
        frame.aligned = null
        frame.background = null
        if (frame.active) {
            val subject = frame.raw
            if (subject != null) activate(owner, frame, subject)
        }
        sync(frame, force = true)
    }

    fun detach(frame: WallpaperDepthState) {
        frame.generation++
        frame.texture.get()?.let { surfaces.remove(it) }
        frame.hierarchy.get()?.let { layers.remove(it) }
        removeOverlay(frame)
    }

    fun deactivateIfActive(frame: WallpaperDepthState) {
        if (frame.active) deactivate(frame)
    }

    private fun matrix(frame: WallpaperDepthState): Matrix? {
        val view = frame.texture.get() ?: return null
        val manager = getManager.invoke(view) ?: return null
        return crop.invoke(manager) as? Matrix
    }

    private fun alignLayer(frame: WallpaperDepthState, layer: ImageView) {
        val drawable = layer.drawable ?: return
        val bitmap = (drawable as? BitmapDrawable)?.bitmap ?: return
        val transform = matrix(frame) ?: return
        val image = frame.image
        val top = if (bitmap.width == image.width && bitmap.height == image.height) 0 else frame.top
        if (drawable.intrinsicWidth <= 0 || drawable.intrinsicHeight <= 0) return
        transform.getValues(values)
        WallpaperFrame.mapSubject(values, image.width, image.height, top,
            drawable.intrinsicWidth, drawable.intrinsicHeight)
        transform.setValues(values)
        layer.scaleType = ImageView.ScaleType.MATRIX
        layer.imageMatrix = transform
    }

    private fun sync(frame: WallpaperDepthState, force: Boolean = false) {
        if (frame.active) {
            val overlay = frame.overlay.get() ?: return
            alignLayer(frame, overlay)
        } else if (force || frame.top > 0) {
            frame.hierarchy.get()?.let {
                if (it.visibility == View.VISIBLE) {
                    alignLayer(frame, it)
                    if (force) it.invalidate()
                }
            }
        }
    }

    private fun aligned(frame: WallpaperDepthState, raw: Bitmap): Bitmap {
        if (raw === frame.aligned) return raw
        if (raw !== frame.raw) {
            frame.raw = raw
            frame.aligned = null
            frame.background = null
            frame.generation++
            frame.processing = false
        }
        return frame.aligned ?: WallpaperDepth.align(raw, frame.image, frame.top).also { frame.aligned = it }
    }

    fun select(owner: View, frame: WallpaperDepthState, id: Int): Boolean {
        if (frame.effect != id) {
            frame.effect = id
        }
        val wanted = id in frame.selected
        if (!wanted && frame.active) deactivate(frame)
        if (id == 0) return false
        trackLayer(owner, frame)
        val raw = (getSubject.invoke(owner)?.let { getBitmap.invoke(it) } as? Bitmap
            ?: owner.read("getWallpaperInfo")?.read("getSubjectBitmap") as? Bitmap
            ?: (frame.hierarchy.get()?.drawable as? BitmapDrawable)?.bitmap)
            ?.takeUnless { it.isRecycled }
        if (raw == null) {
            if (frame.active) deactivate(frame)
            return false
        }
        if (wanted && (!frame.active || raw !== frame.raw)) activate(owner, frame, raw)
        return true
    }

    private fun activate(owner: View, frame: WallpaperDepthState, raw: Bitmap) {
        val view = frame.texture.get() ?: return
        val subject = aligned(frame, raw)
        val layer = frame.hierarchy.get()
        val parent = (layer?.parent ?: view.parent) as? ViewGroup ?: return
        val overlay = frame.overlay.get()?.takeIf { it.parent === parent } ?: run {
            removeOverlay(frame)
            ImageView(parent.context).apply {
                scaleType = ImageView.ScaleType.MATRIX
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                val index = parent.indexOfChild(if (layer?.parent === parent) layer else view)
                parent.addView(this, index + 1, ViewGroup.LayoutParams(-1, -1))
                frame.overlay = WeakReference(this)
            }
        }
        overlay.setImageBitmap(subject)
        frame.active = true
        sync(frame)
        layer?.invalidate()
        if (frame.processing) return
        frame.processing = true
        val source = frame.image
        val generation = frame.generation
        val weak = WeakReference(owner)
        worker.execute {
            val result = runCatching { WallpaperDepth.background(source, subject) }.onFailure(report).getOrNull()
            weak.get()?.post {
                val target = weak.get() ?: return@post
                if (state(target) !== frame || generation != frame.generation) return@post
                frame.processing = false
                frame.background = result
                if (!frame.active) return@post
                runCatching {
                    if (result != null) upload(frame, result)
                    else {
                        frame.selected.clear()
                        deactivate(frame)
                        refresh(target)
                    }
                }.onFailure(report)
            }
        }
    }

    private fun removeOverlay(frame: WallpaperDepthState) {
        frame.overlay.get()?.let { (it.parent as? ViewGroup)?.removeView(it) }
        frame.overlay.clear()
        frame.hierarchy.get()?.invalidate()
    }

    private fun deactivate(frame: WallpaperDepthState) {
        frame.active = false
        frame.generation++
        removeOverlay(frame)
        if (frame.background != null) upload(frame, frame.image)
        frame.background = null
        frame.aligned = null
        frame.processing = false
        sync(frame, force = true)
    }

    // Change only the GL texture. Rebuilding the native gesture manager here
    // would drop the current pinch and make the clear subject jump.
    private fun upload(frame: WallpaperDepthState, image: Bitmap) {
        val view = frame.texture.get() ?: return
        val target = renderer.get(view) ?: return
        val generation = frame.generation
        enqueue.invoke(view, Runnable {
            runCatching {
                if (frame.generation != generation || image.isRecycled || renderer.get(view) !== target) return@runCatching
                updateTexture.invoke(target, image, booleanArrayOf(true))
                render.invoke(view)
            }.onFailure(report)
        })
    }
}
