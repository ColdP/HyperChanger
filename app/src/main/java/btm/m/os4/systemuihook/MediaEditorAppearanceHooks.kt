// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.os4.systemuihook

import android.app.Activity
import android.app.Application
import android.app.Instrumentation
import android.content.SharedPreferences
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.ViewTreeObserver
import io.github.libxposed.api.XposedInterface.ExceptionMode
import io.github.libxposed.api.XposedModule
import java.util.IdentityHashMap
import kotlin.math.min

internal class MediaEditorAppearanceHooks(
    private val module: XposedModule,
    private val preferences: () -> SharedPreferences?,
) : Application.ActivityLifecycleCallbacks {
    private val windows = IdentityHashMap<Activity, EditorWindow>()
    private var installed = false
    private var application: Application? = null
    private val gradient by lazy {
        runCatching { GradientBlur() }.onFailure {
            HookModuleLogger.log(module, ModuleLog.WARN, TAG, "Title blur is unavailable on this ROM", it)
        }.getOrNull()
    }

    private fun settings() = preferences()?.readMediaEditorAppearance() ?: MediaEditorAppearanceSettings()

    @Synchronized
    fun install() {
        if (installed) return
        val settings = settings()
        if (!settings.paletteNavigation && !settings.titleBlur) return
        runCatching {
            val boundary = Instrumentation::class.java.getDeclaredMethod("callApplicationOnCreate", Application::class.java)
            module.hook(boundary).setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("media-editor:appearance:application")
                .intercept { chain ->
                    (chain.getArg(0) as? Application)?.let(::attach)
                    chain.proceed()
                }
            installed = true
            val current = Class.forName("android.app.ActivityThread")
                .getMethod("currentApplication").invoke(null) as? Application
            current?.let(::attach)
        }.onFailure {
            HookModuleLogger.log(module, ModuleLog.WARN, TAG, "Could not register appearance hooks", it)
        }
    }

    @Synchronized
    private fun attach(app: Application) {
        if (app.packageName != CameraModuleConfig.MEDIA_EDITOR_PACKAGE || application === app) return
        application?.unregisterActivityLifecycleCallbacks(this)
        app.registerActivityLifecycleCallbacks(this)
        application = app
    }

    private fun sync(activity: Activity) {
        if (activity.packageName != CameraModuleConfig.MEDIA_EDITOR_PACKAGE ||
            activity.isFinishing || activity.isDestroyed) return
        val options = settings()
        if (!options.paletteNavigation && !options.titleBlur) {
            windows.remove(activity)?.close()
            return
        }
        windows.getOrPut(activity) { EditorWindow(activity) }.update(options)
    }

    override fun onActivityPostCreated(activity: Activity, savedInstanceState: Bundle?) = sync(activity)
    override fun onActivityResumed(activity: Activity) = sync(activity)
    override fun onActivityStopped(activity: Activity) {
        windows.remove(activity)?.close()
    }
    override fun onActivityDestroyed(activity: Activity) {
        windows.remove(activity)?.close()
    }
    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
    override fun onActivityStarted(activity: Activity) = Unit
    override fun onActivityPaused(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit

    private inner class EditorWindow(activity: Activity) : ViewTreeObserver.OnPreDrawListener {
        private val decor = activity.window.decorView
        private val isPhotoEditor = activity.javaClass.name == PHOTO_EDITOR
        private val titleIds = listOf(
            "top_bar_container", "title_bar_layout", "photo_editor_title_layout",
            "action_bar_container",
        ).associateWith { activity.resources.getIdentifier(it, "id", activity.packageName) }
        private val photoTitleId = resourceId(activity, "title_gradient_panel")
        private val photoBottomId = resourceId(activity, "bottom_gradient_panel")
        private val previewLayerId = resourceId(activity, "layer_container")
        private val photoContentId = resourceId(activity, "home_container")
        private val isEditorHome = activity.javaClass.name == "com.miui.mediaeditor.MainActivity"
        private val listIds = listOf(
            "function_recycler_view", "settings_recycle_view", "rv_algorithm_info", "recycler_view",
        ).map { resourceId(activity, it) } + android.R.id.list
        private val paletteId = resourceId(activity, "filter_param_panel")
        private val paletteColorControlId = resourceId(activity, "filter_param_panel_color_card")
        private val paletteFill = ColorDrawable()
        private var paletteFillAttached = false
        private val panelRect = Rect()
        private val panelPosition = IntArray(2)
        private val decorPosition = IntArray(2)
        private val titlePosition = IntArray(2)
        private var observer: ViewTreeObserver? = null
        private var title: TitleLayer? = null
        private var topEdge: BoundEdge? = null
        private var bottomEdge: BoundEdge? = null
        private var imageView: View? = null
        private var imageGetter: java.lang.reflect.Method? = null
        private var failedTitle: View? = null
        private var options = MediaEditorAppearanceSettings()

        fun update(options: MediaEditorAppearanceSettings) {
            this.options = options
            if (observer == null) {
                observer = decor.viewTreeObserver.also { it.addOnPreDrawListener(this) }
            }
            onPreDraw()
        }

        override fun onPreDraw(): Boolean {
            val content = decor.findViewById<View>(android.R.id.content) ?: return true
            if (!content.isLaidOut || content.height == 0) return true
            if (isPhotoEditor && options.paletteNavigation) {
                updatePaletteFill(content.findViewById(paletteId))
            } else removePaletteFill()
            if (options.titleBlur && isPhotoEditor) {
                updatePhotoEdges(content)
            } else if (options.titleBlur) {
                val list = listIds.firstNotNullOfOrNull { id ->
                    content.findViewById<View>(id)?.takeIf { it.isShown && it.height > 0 && it !== content }
                }
                if (list != null) updateListEdges(content, list) else updateOtherTitle(content)
            } else {
                clearEdges()
                title?.close()
                title = null
            }
            return true
        }

        private fun updatePaletteFill(panel: View?) {
            val insets = decor.rootWindowInsets
            val navigation = insets?.getInsets(WindowInsets.Type.navigationBars())
            val background = panel?.background as? GradientDrawable
            val color = background?.color
            if (panel == null || !panel.isShown || panel.alpha <= 0f || color == null ||
                panel.findViewById<View>(paletteColorControlId) == null ||
                navigation == null || navigation.bottom <= 0 ||
                insets.isVisible(WindowInsets.Type.ime()) ||
                !panel.getLocalVisibleRect(panelRect) || panelRect.bottom != panel.height) {
                removePaletteFill()
                return
            }
            decor.getLocationInWindow(decorPosition)
            panel.getLocationInWindow(panelPosition)
            panelRect.offset(panelPosition[0] - decorPosition[0], panelPosition[1] - decorPosition[1])
            val gap = decor.height - panelRect.bottom
            if (gap !in 1..navigation.bottom || panelRect.width() < decor.width - navigation.left - navigation.right) {
                removePaletteFill()
                return
            }
            val fillColor = color.getColorForState(panel.drawableState, color.defaultColor)
            val alpha = (Color.alpha(fillColor) * panel.alpha).toInt()
            val compositedColor = (fillColor and 0x00ffffff) or (alpha shl 24)
            if (paletteFill.color != compositedColor) paletteFill.color = compositedColor
            paletteFill.setBounds(panelRect.left, panelRect.bottom, panelRect.right, decor.height)
            if (!paletteFillAttached) {
                decor.overlay.add(paletteFill)
                paletteFillAttached = true
            }
        }

        private fun removePaletteFill() {
            if (paletteFillAttached) {
                decor.overlay.remove(paletteFill)
                paletteFillAttached = false
            }
        }

        private fun updatePhotoEdges(content: View) {
            val root = content.findViewById<View>(photoContentId)
            val preview = root?.findViewById<View>(previewLayerId)
            if (preview == null || !preview.isShown || !preview.isHardwareAccelerated) {
                clearEdges()
                return
            }
            if (imageView?.isAttachedToWindow != true || imageView?.isShown != true) {
                imageView = findImageView(preview)
                imageGetter = runCatching { imageView?.javaClass?.getMethod("getImageBitmap") }.getOrNull()
            }
            val bitmap = runCatching { imageGetter?.invoke(imageView) as? Bitmap }.getOrNull()
                ?.takeUnless { it.isRecycled }
            if (bitmap == null) {
                clearEdges()
                return
            }
            topEdge = bindEdge(topEdge, root.findViewById(photoTitleId), preview, false, bitmap)
            bottomEdge = bindEdge(bottomEdge, root.findViewById(photoBottomId), preview, true, bitmap)
        }

        private fun findImageView(view: View): View? {
            if (view.javaClass.name == "j50.p" && view.isShown) return view
            if (view is ViewGroup) {
                for (index in 0 until view.childCount) {
                    findImageView(view.getChildAt(index))?.let { return it }
                }
            }
            return null
        }

        private fun updateListEdges(content: View, list: View) {
            val barId = titleIds["action_bar_container"] ?: 0
            val bar = decor.findViewById<View>(barId)?.takeIf {
                it.isShown && it.height in 1..(content.height / 3)
            }
            title?.close()
            title = null
            topEdge = bindEdge(topEdge, bar ?: content.takeIf { isEditorHome }, list, false, overlay = bar == null)
            bottomEdge = bindEdge(bottomEdge, content.takeIf { isEditorHome }, list, true, overlay = true)
        }

        private fun bindEdge(
            current: BoundEdge?, host: View?, source: View, bottom: Boolean,
            bitmap: Bitmap? = null, overlay: Boolean = false,
        ): BoundEdge? {
            if (host == null || !host.isShown || !host.isHardwareAccelerated || host.height <= 0) {
                current?.close()
                return null
            }
            val edge = if (current?.host === host && current.source === source && current.isAttached) {
                current
            } else {
                current?.close()
                BoundEdge(host, source, bottom, overlay)
            }
            edge.update(bitmap)
            return edge
        }

        private fun clearEdges() {
            topEdge?.close()
            bottomEdge?.close()
            topEdge = null
            bottomEdge = null
        }

        private fun updateOtherTitle(content: View) {
            clearEdges()
            val blur = gradient ?: return
            decor.getLocationInWindow(decorPosition)
            val active = titleIds.entries.firstNotNullOfOrNull { (name, id) ->
                if (id == 0) return@firstNotNullOfOrNull null
                // MIUIX's toolbar is a sibling of android.R.id.content.
                val root = if (name == "action_bar_container") decor else content
                val view = root.findViewById<View>(id) ?: return@firstNotNullOfOrNull null
                view.getLocationInWindow(titlePosition)
                val top = titlePosition[1] - decorPosition[1]
                if (!view.isShown || !view.isHardwareAccelerated || view.alpha == 0f || view.height <= 0 ||
                    view.height > content.height / 3 || top !in 0..(content.height / 3)) {
                    return@firstNotNullOfOrNull null
                }
                view
            }
            if (title?.host !== active) {
                title?.close()
                title = if (active != null && active !== failedTitle) TitleLayer(active, blur) else null
            }
            val layer = title ?: return
            runCatching { layer.update() }.onFailure {
                failedTitle = layer.host
                layer.close()
                title = null
                HookModuleLogger.log(module, ModuleLog.WARN, TAG, "Keeping native title background", it)
            }
        }

        fun close() {
            observer?.let { if (it.isAlive) it.removeOnPreDrawListener(this) }
            observer = null
            title?.close()
            title = null
            clearEdges()
            removePaletteFill()
        }
    }

    private class BoundEdge(
        val host: View,
        val source: View,
        private val bottom: Boolean,
        private val overlay: Boolean,
    ) {
        private val original = host.background
        private val primary = if (!overlay && host.javaClass.name == MIUIX_ACTION_BAR)
            host.javaClass.getMethod("getPrimaryBackground") else null
        private val setPrimary = primary?.let {
            host.javaClass.getMethod("setPrimaryBackground", Drawable::class.java)
        }
        private val originalPrimary = primary?.invoke(host) as? Drawable
        private val transparentPrimary = ColorDrawable(Color.TRANSPARENT)
        private val drawable: MediaEditorProgressiveBlur
        val isAttached: Boolean get() = overlay || host.background === drawable

        init {
            val resources = host.resources
            val dark = resources.configuration.uiMode and
                Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
            val colorId = resources.getIdentifier("surface_high", "color", host.context.packageName)
            val color = if (colorId != 0) host.context.getColor(colorId)
                else if (dark) 0xff191919.toInt() else 0xfff3f3f3.toInt()
            val fallback = if (overlay) null else originalPrimary ?: original
            drawable = MediaEditorProgressiveBlur(source, bottom, color, fallback)
            if (overlay) {
                host.overlay.add(drawable)
            } else {
                // MIUIX treats an explicit primary as a replacement for its stock mask.
                setPrimary?.invoke(host, transparentPrimary)
                host.background = drawable
            }
        }

        fun update(bitmap: Bitmap?) {
            if (overlay) {
                val density = host.resources.displayMetrics.density
                val type = if (bottom) WindowInsets.Type.navigationBars() else WindowInsets.Type.statusBars()
                val insets = host.rootWindowInsets?.getInsets(type)
                val inset = if (bottom) insets?.bottom else insets?.top
                val extent = ((inset ?: 0) + (56 * density).toInt()).coerceAtMost(host.height)
                val top = if (bottom) host.height - extent else 0
                drawable.setBounds(0, top, host.width, top + extent)
            }
            drawable.update(host, bitmap)
        }

        fun close() {
            if (overlay) {
                host.overlay.remove(drawable)
            } else {
                if (host.background === drawable) host.background = original
                if (primary?.invoke(host) === transparentPrimary) setPrimary?.invoke(host, originalPrimary)
            }
            drawable.release()
        }
    }

    private class TitleLayer(val host: View, private val blur: GradientBlur) {
        private val child = (host as? ViewGroup)?.let {
            View(host.context).apply {
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                isClickable = false
                isFocusable = false
            }
        }
        private val surface = child ?: host
        private val primaryBackground = if (host.javaClass.name == MIUIX_ACTION_BAR) {
            runCatching {
                host.javaClass.getMethod("getPrimaryBackground") to
                    host.javaClass.getMethod("setPrimaryBackground", Drawable::class.java)
            }.getOrNull()
        } else null
        private var plainBackground: Drawable? = null
        private var lastHeight = 0
        private var lastRadius = 0f
        private var applied = false

        fun update() {
            val height = host.height
            val radius = min(10f * host.resources.displayMetrics.density, height * .5f)
            if (child != null && child.parent == null) {
                (host as ViewGroup).addView(child, 0, ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT,
                ))
            }
            if (height != lastHeight || radius != lastRadius) {
                blur.apply(surface, height, radius)
                lastHeight = height
                lastRadius = radius
            }
            val current = background()
            if (!applied || current != null) {
                plainBackground = current
                setBackground(null)
            }
            applied = true
        }

        private fun background(): Drawable? = primaryBackground?.let {
            it.first.invoke(host) as? Drawable
        } ?: if (primaryBackground == null) host.background else null

        private fun setBackground(value: Drawable?) {
            val methods = primaryBackground
            if (methods == null) host.background = value else methods.second.invoke(host, value)
        }

        fun close() {
            blur.clear(surface)
            if (child != null) (child.parent as? ViewGroup)?.removeView(child)
            if (applied) runCatching {
                if (background() == null) setBackground(plainBackground)
            }
        }
    }

    private class GradientBlur {
        private val type = View::class.java.getMethod("setMiBackgroundBlurType", Int::class.javaPrimitiveType)
        private val mode = View::class.java.getMethod("setMiBackgroundBlurMode", Int::class.javaPrimitiveType)
        private val viewMode = View::class.java.getMethod("setMiViewBlurMode", Int::class.javaPrimitiveType)
        private val gradient = View::class.java.getMethod(
            "setBackgroundGradientBlurParams", FloatArray::class.java, Int::class.javaPrimitiveType,
        )

        fun apply(view: View, height: Int, radius: Float) {
            mode.invoke(view, 1)
            viewMode.invoke(view, 1)
            type.invoke(view, 2)
            gradient.invoke(view, floatArrayOf(0f, 0f, radius, 0f, height.toFloat(), 0f), 1)
        }

        fun clear(view: View) {
            runCatching { type.invoke(view, 0) }
            runCatching { viewMode.invoke(view, 0) }
            runCatching { mode.invoke(view, 0) }
        }
    }

    private companion object {
        const val TAG = "MediaEditorAppearance"
        const val MIUIX_ACTION_BAR = "miuix.appcompat.internal.app.widget.ActionBarContainer"
        const val PHOTO_EDITOR = "com.miui.gallery.editor.photo.app.PhotoEditor"

        fun resourceId(activity: Activity, name: String): Int =
            activity.resources.getIdentifier(name, "id", activity.packageName)
    }
}
