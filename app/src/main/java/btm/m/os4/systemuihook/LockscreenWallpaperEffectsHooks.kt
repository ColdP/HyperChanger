// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.os4.systemuihook

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.Matrix
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.TextureView
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.CompoundButton
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView
import io.github.libxposed.api.XposedInterface.Chain
import io.github.libxposed.api.XposedInterface.ExceptionMode
import java.lang.ref.WeakReference
import java.lang.reflect.Method
import java.util.WeakHashMap
import java.util.concurrent.Executors
import kotlin.math.roundToInt

private const val EDITOR = "com.miui.keyguard.editor"
private const val ROW_TAG = "hyperchanger_extend_wallpaper"
private const val DEPTH_TAG = "hyperchanger_depth_background"
private const val BLUR_PERSIST_DEBOUNCE_MS = 60L

internal class LockscreenWallpaperEffectsHooks(private val module: HyperSystemUiModule) {
    private val installed = mutableSetOf<Method>()
    private val worker by lazy { Executors.newSingleThreadExecutor() }
    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }

    @Synchronized
    fun install(loader: ClassLoader, preferences: SharedPreferences) {
        if (!ModuleSafetyRuntime.allows(SafetySection.LOCKSCREEN)) return
        val base = runCatching { loader.loadClass("$EDITOR.edit.base.BaseTemplateView") }.getOrNull() ?: return
        runCatching {
            // Lift both BaseTemplateView.isGlassClockEffect() and MagicType.isMagicTypeSupportGlassClockEffect()
            // so glass clocks and wallpaper effects remain freely combinable in either selection order.
            bind(base.getDeclaredMethod("isGlassClockEffect")) { chain ->
                if (preferences.getBoolean(KEY_GLASS_CLOCK_WALLPAPER_EFFECTS, false)) false else chain.proceed()
            }
            val magicType = loader.loadClass("$EDITOR.data.bean.MagicType")
            magicType.declaredMethods.firstOrNull {
                it.name == "isMagicTypeSupportGlassClockEffect" && it.parameterCount == 1
            }?.let { supportGlass ->
                bind(supportGlass) { chain ->
                    if (preferences.getBoolean(KEY_GLASS_CLOCK_WALLPAPER_EFFECTS, false)) true else chain.proceed()
                }
            }
        }.onFailure(::report)
        val settings = readLockscreenWallpaperEffects(preferences)
        if (!settings.extend && !settings.depthBackgroundOnly && !settings.wallpaperBlurStrength) return
        runCatching {
            Editor(
                loader = loader,
                base = base,
                extendAtInstall = settings.extend,
                depthBgAtInstall = settings.depthBackgroundOnly,
                blurAtInstall = settings.wallpaperBlurStrength,
                preferences = preferences,
            ).install()
        }.onFailure(::report)
    }

    private fun report(error: Throwable) {
        HookModuleLogger.log(module, ModuleLog.WARN, "WallpaperEffects", "Editor hook unavailable", error)
    }

    private fun bind(method: Method, action: (Chain) -> Any?) {
        if (method in installed) return
        method.isAccessible = true
        module.hookDeoptimized(method).setExceptionMode(ExceptionMode.PROTECTIVE)
            .setId("wallpaper-effects-" + method.name).intercept { action(it) }
        installed.add(method)
    }

    private class Touch(val x: Float, val y: Float, val slop: Int)

    private class PanelBinding(
        var ownerRef: WeakReference<View>,
        var filters: List<*>,
        var baseHeight: Int? = null,
    )

    private class Photo(val original: Bitmap, val width: Int, val height: Int) {
        val depth = WallpaperDepthState()
        var extension: WallpaperExtension? = null
        var disabled = false
        var down: Touch? = null
        var automatic = false
        var showing = false
        fun owns(bitmap: Bitmap) = bitmap === original || bitmap === extension?.image
    }

    // Each editor copy has its own classes. ThemeManager obfuscates the gesture
    // methods, but keeps the bean accessors and the wallpaper filter sheet API.
    private inner class Editor(
        private val loader: ClassLoader,
        private val base: Class<*>,
        private val extendAtInstall: Boolean,
        private val depthBgAtInstall: Boolean,
        private val blurAtInstall: Boolean,
        private val preferences: SharedPreferences,
    ) {
        private val template = loader.loadClass("$EDITOR.edit.base.EffectsTemplateView")
        private val sheet = loader.loadClass("$EDITOR.view.WallpaperFilterView")
        private val texture = loader.loadClass("$EDITOR.edit.wallpaper.GLTextureView")
        private val combined = loader.loadClass("$EDITOR.edit.wallpaper.CombinedWallpaperView")
        private val gesture = loader.loadClass("$EDITOR.edit.wallpaper.GestureManager")
        private val magic = loader.loadClass("$EDITOR.edit.wallpaper.MagicWallpaperGestureManager")
        private val info = loader.loadClass("$EDITOR.data.bean.WallpaperInfo")
        private val type = loader.loadClass("$EDITOR.data.bean.WallpaperTypeInfo")
        private val position = loader.loadClass("$EDITOR.data.bean.WallpaperPositionInfo")
        private val wallpaperEditor = loader.loadClass("$EDITOR.edit.base.WallpaperEditor")
        private val theme = texture.declaredMethods.none { it.name == "onSwitchWallpaperBitmap" }
        private val layerView = combined.getMethod(if (theme) "zurt" else "wallpaperLayerView")
        private val convert = wallpaperEditor.getMethod(if (theme) "qrj" else "convertToWallpaperTypeInfo", info)
        private val switch = texture.getMethod(if (theme) "nn86" else "onSwitchWallpaperBitmap", type)
        private val getEditor = base.getDeclaredMethod("getWallpaperEditor").apply { isAccessible = true }
        private val getPosition = base.getDeclaredMethod("getPositionInfo", info).apply { isAccessible = true }
        private val matrix = gesture.getDeclaredMethod(if (theme) "mcp" else "getMScaleMatrix").apply { isAccessible = true }
        private val pending = ThreadLocal<Pair<Bitmap, Any>>()
        private var replaying = false
        private val photos = WeakHashMap<View, Photo>()
        private val activeManagers = WeakHashMap<Any, Photo>()
        private val panelBindings = WeakHashMap<LinearLayout, PanelBinding>()
        private val transformValues = FloatArray(9)

        private val depth by lazy {
            WallpaperDepthEditor(loader, theme, worker, ::report, ::bind,
                { photos[it]?.depth }, { refreshPanel(it) })
        }
        private val filterIndex = sheet.getDeclaredField("currentSelectFilter").apply { isAccessible = true }
        private val filterId = loader.loadClass("$EDITOR.data.preset.WallpaperFilter")
            .getMethod(if (theme) "s" else "getFilterId")

        private fun isExtendEnabled() = extendAtInstall && preferences.getBoolean(KEY_EXTEND_WALLPAPER, false)
        private fun isDepthBgEnabled() = depthBgAtInstall && preferences.getBoolean(KEY_WALLPAPER_DEPTH_BACKGROUND_ONLY, false)
        private fun isBlurStrengthEnabled() = blurAtInstall && preferences.getBoolean(KEY_WALLPAPER_BLUR_STRENGTH, false)

        fun install() {
            if (extendAtInstall || depthBgAtInstall) {
                runCatching { depth.install() }.onFailure(::report)
            }
            if (blurAtInstall) {
                runCatching { installBlurStrength() }.onFailure(::report)
            }
            installSheet()
            bind(base.getDeclaredMethod("onFirstBindWallpaper", Bitmap::class.java)) { chain ->
                val result = chain.proceed()
                val owner = chain.thisObject as View
                if (blurAtInstall) syncBlurStrengthFromContext(owner.context)
                runCatching { prepare(owner) }.onFailure(::report)
                result
            }
            if (!extendAtInstall) return
            runCatching { installHomeFollow() }.onFailure(::report)
            // onSwitchWallpaperBitmap retains the previous bitmap. Supply a translated
            // crop to the new gesture manager before it computes its initial matrix.
            bind(texture.getDeclaredMethod("setImageAndPosition", Bitmap::class.java, position,
                String::class.java, String::class.java)) { chain ->
                val requested = pending.get()
                if (requested != null && requested.first === chain.getArg(0)) {
                    chain.proceed(arrayOf(requested.first, requested.second, chain.getArg(2), chain.getArg(3)))
                } else chain.proceed()
            }
            bind(magic.getDeclaredMethod(if (theme) "ek5k" else "removeBorderAndTranslationCenter",
                Matrix::class.java)) { chain ->
                val manager = chain.thisObject
                activeManagers[manager]?.let { photo ->
                    runCatching { constrain(matrix.invoke(manager) as Matrix, photo) }.onFailure(::report)
                }
                chain.proceed()
            }
            bind(texture.getDeclaredMethod("onTouchEvent", MotionEvent::class.java)) { chain ->
                val event = chain.getArg(0) as? MotionEvent
                if (!replaying && event != null && isExtendEnabled()) {
                    runCatching { touch(chain.thisObject as View, event) }.onFailure(::report)
                }
                chain.proceed()
            }
            // The parent can consume UP itself for taps or stationary pinches.
            bind(combined.getDeclaredMethod("dispatchTouchEvent", MotionEvent::class.java)) { chain ->
                val action = (chain.getArg(0) as? MotionEvent)?.actionMasked
                val result = chain.proceed()
                if ((action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) && isExtendEnabled()) {
                    runCatching { finish(chain.thisObject as View) }.onFailure(::report)
                }
                result
            }
        }

        @Volatile private var blurStrength = 100
        @Volatile private var blurStrengthLoaded = false
        private val blurRadii = WeakHashMap<Any, Pair<Float, Int>>()
        private var updatingBlur = false
        private var pendingBlurPersist: Runnable? = null

        private fun effectiveBlurStrength(): Int =
            if (isBlurStrengthEnabled()) blurStrength else 100

        private fun syncBlurStrengthFromContext(context: Context) {
            if (!isBlurStrengthEnabled()) return
            val value = LockscreenEditorSlider.WALLPAPER_BLUR.read(context, preferences)
            blurStrength = value
            blurStrengthLoaded = true
        }

        private fun scheduleBlurPersist(appContext: Context, value: Int) {
            pendingBlurPersist?.let { mainHandler.removeCallbacks(it) }
            val task = Runnable {
                pendingBlurPersist = null
                persistBlurStrength(appContext, value)
            }
            pendingBlurPersist = task
            mainHandler.postDelayed(task, BLUR_PERSIST_DEBOUNCE_MS)
        }

        private fun persistBlurStrength(appContext: Context, value: Int) {
            if (LockscreenEditorSlider.WALLPAPER_BLUR.save(appContext, value, allowRootFallback = false)) return
            worker.execute {
                LockscreenEditorSlider.WALLPAPER_BLUR.save(appContext, value, allowRootFallback = true)
            }
        }

        private fun installBlurStrength() {
            if (!blurStrengthLoaded) {
                blurStrength = preferences.getInt(LockscreenEditorSlider.WALLPAPER_BLUR.key, 100).coerceIn(0, 100)
            }
            val program = loader.loadClass("com.miui.miwallpaper.opengl.guass.BlurGlassAnimGLProgram")
            val radius = program.getDeclaredMethod(if (theme) "yz" else "setRadius", Float::class.javaPrimitiveType)
            val draw = program.getDeclaredMethod(if (theme) "n7h" else "commonDraw",
                Boolean::class.javaPrimitiveType, Integer.TYPE, Boolean::class.javaPrimitiveType)
            bind(radius) { chain ->
                val native = chain.getArg(0) as Float
                val level = effectiveBlurStrength()
                synchronized(blurRadii) {
                    if (!updatingBlur) blurRadii[chain.thisObject] = native to level
                }
                chain.proceed(arrayOf(native * level / 100f))
            }
            bind(draw) { chain ->
                val target = chain.thisObject
                val level = effectiveBlurStrength()
                runCatching {
                    synchronized(blurRadii) {
                        val last = blurRadii[target]
                        if (last != null && last.second != level) {
                            updatingBlur = true
                            try {
                                radius.invoke(target, last.first)
                                if (target != null) blurRadii[target] = last.first to level
                            } finally { updatingBlur = false }
                        }
                    }
                }.onFailure(::report)
                chain.proceed()
            }
        }

        private fun installSheet() {
            bind(sheet.getDeclaredMethod("setWallpaperFilterData", List::class.java, base,
                loader.loadClass("$EDITOR.viewmodel.EditFragmentViewModel"))) { chain ->
                val result = chain.proceed()
                val panel = chain.thisObject as LinearLayout
                val owner = chain.getArg(1) as View
                runCatching { inject(panel, owner, chain.getArg(0) as List<*>) }.onFailure(::report)
                result
            }
            for (method in sheet.declaredMethods.filter {
                it.name in setOf("onShow", "updateExtraFilter", "updateWallpaperFilterId")
            }) {
                bind(method) { chain ->
                    val result = chain.proceed()
                    runCatching { refresh(chain.thisObject as LinearLayout) }.onFailure(::report)
                    result
                }
            }
            bind(template.getDeclaredMethod("onEdited", Int::class.javaPrimitiveType, Any::class.java)) { chain ->
                val owner = chain.thisObject as View
                if (chain.getArg(0) == 30) {
                    runCatching { photos.remove(owner)?.let { if (extendAtInstall || depthBgAtInstall) depth.detach(it.depth) } }.onFailure(::report)
                }
                val result = chain.proceed()
                if (chain.getArg(0) == 10 || chain.getArg(0) == 40 || chain.getArg(0) == 30) {
                    owner.post { runCatching { refreshPanel(owner) }.onFailure(::report) }
                }
                result
            }
        }

        private fun View.read(name: String) = javaClass.getMethod(name).invoke(this)
        private fun current(data: Any) = info.getMethod("getCurrentWallpaper").invoke(data) as? Bitmap

        private fun eligible(owner: View): Any? {
            if (!template.isInstance(owner) || owner.read("editable") != true ||
                owner.read("isGalleryOpened") == true || owner.read("isInThirdPartyWallpaperService") == true) return null
            val data = owner.read("getWallpaperInfo") ?: return null
            if (info.getMethod("getResourceType").invoke(data) != "image" ||
                info.getMethod("getVideoType").invoke(data) != 0) return null
            return data
        }

        private fun surface(owner: View): TextureView? {
            val layer = owner.read("getWallpaperLayer") ?: return null
            if (!combined.isInstance(layer)) return null
            val view = layerView.invoke(layer) as? View ?: return null
            return view.takeIf { texture.isInstance(it) && it.width > 0 && it.height > 0 } as? TextureView
        }

        private fun prepare(owner: View): Photo? {
            val data = eligible(owner) ?: return null
            val view = surface(owner) ?: return null
            val bitmap = current(data)?.takeUnless { it.isRecycled } ?: return null
            photos[owner]?.takeIf { it.owns(bitmap) }?.let {
                if ((extendAtInstall || depthBgAtInstall) && it.depth.texture.get() !== view) {
                    depth.attach(owner, view, it.depth, bitmap, if (it.showing) it.extension?.top ?: 0 else 0)
                }
                return it
            }
            val photo = Photo(bitmap, view.width, view.height)
            photos.put(owner, photo)?.let { if (extendAtInstall || depthBgAtInstall) depth.detach(it.depth) }
            if (extendAtInstall || depthBgAtInstall) {
                depth.attach(owner, view, photo.depth, bitmap, 0)
            }
            if (!isExtendEnabled() || photo.height <= photo.width) return photo
            photo.automatic = info.getMethod("getPositionInfo").invoke(data) == null &&
                bitmap.height.toFloat() / bitmap.width < .995f * photo.height / photo.width
            val weak = WeakReference(owner)
            worker.execute {
                val rendered = runCatching { WallpaperExtension.render(bitmap, photo.width, photo.height) }
                    .onFailure(::report).getOrNull() ?: return@execute
                weak.get()?.post {
                    val target = weak.get() ?: return@post
                    if (photos[target] !== photo || bitmap.isRecycled) return@post
                    runCatching {
                        if (eligible(target)?.let(::current) !== bitmap) return@runCatching
                        photo.extension = rendered
                        if (photo.automatic && !photo.disabled && photo.down == null && isExtendEnabled()) {
                            show(target, photo, extend = true, preserve = false)
                        }
                        refreshPanel(target)
                    }.onFailure(::report)
                }
            }
            return photo
        }

        private fun touch(view: View, event: MotionEvent) {
            val action = event.actionMasked
            if (action != MotionEvent.ACTION_DOWN && action != MotionEvent.ACTION_POINTER_DOWN &&
                action != MotionEvent.ACTION_MOVE) return
            val owner = view.read("getWallpaperCallback") as? View ?: return
            if (action == MotionEvent.ACTION_DOWN) {
                if (view.read("getScaleable") != true) return
                val photo = prepare(owner) ?: return
                photo.down = Touch(event.x, event.y, ViewConfiguration.get(view.context).scaledTouchSlop)
                return
            }
            val photo = photos[owner] ?: return
            val down = photo.down ?: return
            if (photo.showing || photo.disabled || photo.extension == null) return
            if (action == MotionEvent.ACTION_MOVE && (event.pointerCount != 1 || event.y - down.y <= down.slop)) return
            photo.down = null
            photo.automatic = false
            if (!show(owner, photo, extend = true, preserve = true)) return
            // Switching textures creates fresh native detectors. Seed them with
            // the first pointer before the original MOVE / POINTER_DOWN arrives.
            val first = MotionEvent.obtain(event.downTime, event.downTime, MotionEvent.ACTION_DOWN,
                down.x, down.y, event.metaState)
            try {
                replaying = true
                view.onTouchEvent(first)
            } finally {
                replaying = false
                first.recycle()
            }
        }

        private fun finish(view: View) {
            val owner = view.read("getWallpaperCallback") as? View ?: return
            val photo = photos[owner] ?: return
            photo.down = null
            if (photo.automatic && !photo.disabled && !photo.showing && photo.extension != null) {
                show(owner, photo, extend = true, preserve = false)
                return
            }
            if (!photo.showing) return
            val data = eligible(owner) ?: return
            if (current(data) !== photo.extension?.image) return
            val crop = getPosition.invoke(owner, data) ?: return
            val top = position.getMethod("getTop").invoke(crop) as Float
            if (top >= (photo.extension ?: return).top) {
                // Nothing above the source edge is visible. Do not save a padded
                // photo for a normal pan, zoom-in or tap.
                show(owner, photo, extend = false, preserve = true)
            } else {
                info.getMethod("setPositionInfo", position).invoke(data, crop)
                base.getMethod("setWallpaperChanged", Boolean::class.javaPrimitiveType).invoke(owner, true)
            }
        }

        private fun show(owner: View, photo: Photo, extend: Boolean, preserve: Boolean): Boolean {
            val data = eligible(owner) ?: return false
            val view = surface(owner) ?: return false
            val extra = photo.extension ?: return false
            val old = current(data) ?: return false
            val next = if (extend) extra.image else photo.original
            if (!photo.owns(old) || next.isRecycled || old.isRecycled) return false
            if (old === next) return true
            val crop = when {
                preserve -> {
                    val original = getPosition.invoke(owner, data) ?: return false
                    translate(original, old, next, if (extend) extra.top else -extra.top)
                }
                extend -> initialCrop(photo, extra)
                else -> null // Native center-crop covers all four sides of the original.
            }
            val selection = convert.invoke(getEditor.invoke(owner), data) ?: return false
            type.getMethod("setBitmap", Bitmap::class.java).invoke(selection, next)
            val before = view.read("getGestureManager")
            if (crop != null) pending.set(next to crop)
            try {
                switch.invoke(view, selection)
            } finally {
                pending.remove()
            }
            val after = view.read("getGestureManager") ?: return false
            if (before === after) return false
            activeManagers.remove(before)
            if (extend) activeManagers[after] = photo
            photo.showing = extend
            photo.automatic = false
            info.getMethod("setCurrentWallpaper", Bitmap::class.java).invoke(data, next)
            info.getMethod("setPositionInfo", position).invoke(data, getPosition.invoke(owner, data))
            // The native follow listener sends only a matrix. Its texture is
            // still the old size until we explicitly switch the desktop too.
            runCatching { syncHome(owner, photo) }.onFailure(::report)
            depth.attach(owner, view, photo.depth, next, if (extend) extra.top else 0)
            refreshPanel(owner)
            if (!preserve) {
                base.getMethod("setWallpaperChanged", Boolean::class.javaPrimitiveType).invoke(owner, true)
                base.getMethod("markEdited").invoke(owner)
            }
            return true
        }

        private val home by lazy { loader.loadClass("$EDITOR.edit.base.HomeTemplateView") }
        private val follow by lazy { home.getDeclaredMethod("getFollowStatus").apply { isAccessible = true } }
        private val homeMatrix by lazy {
            home.getDeclaredMethod(if (theme) "o05" else "onMatrixChanged", Matrix::class.java)
                .apply { isAccessible = true }
        }
        private val desktopImages = WeakHashMap<View, Bitmap>()
        private var syncingHome = false

        private fun peer(view: View, getter: String): View? {
            var parent = view.parent
            while (parent is View) {
                if (parent.javaClass.name == "$EDITOR.edit.base.CombineEditView") return parent.read(getter) as? View
                parent = parent.parent
            }
            val fragment = view.read("getEditFragment") ?: return null
            return fragment.javaClass.getMethod("getCombineEditView").invoke(fragment)
                ?.let { it.javaClass.getMethod(getter).invoke(it) as? View }
        }

        private fun installHomeFollow() {
            bind(homeMatrix) { chain ->
                val desktop = chain.thisObject as View
                if (!syncingHome) runCatching {
                    val lock = peer(desktop, "getLockTemplateView") ?: return@runCatching
                    val photo = photos[lock] ?: return@runCatching
                    if (photo.showing && desktopImages[desktop] !== photo.extension?.image) {
                        syncHome(lock, photo, sendMatrix = false)
                    }
                }.onFailure(::report)
                chain.proceed()
            }
            // CombineEditView asks HomeTemplateView to save first. In follow
            // mode it copies the lock bitmap, then asks the desktop gesture
            // manager for its crop. A mismatched drawable returns null and
            // TemplateApplier rejects both screens before opening its dialog.
            bind(home.getDeclaredMethod("applyTemplateInfo")) { chain ->
                val desktop = chain.thisObject as View
                val lock = peer(desktop, "getLockTemplateView")
                val photo = photos[lock]
                val managed = lock != null && photo != null &&
                    (photo.showing || desktopImages.containsKey(desktop))
                if (managed) runCatching { syncHome(lock!!, photo!!) }.onFailure(::report)
                val result = chain.proceed()
                if (managed) runCatching {
                    val mode = follow.invoke(desktop) as Int
                    if (mode != 1 && mode != 2) return@runCatching
                    val data = desktop.read("getWallpaperInfo") ?: return@runCatching
                    if (mode == 1 && info.getMethod("getPositionInfo").invoke(data) != null) return@runCatching
                    val source = lock!!.read("getWallpaperInfo") ?: return@runCatching
                    val image = current(source) ?: return@runCatching
                    if (!photo!!.owns(image)) return@runCatching
                    val crop = getPosition.invoke(lock, source)
                        ?: info.getMethod("getPositionInfo").invoke(source) ?: return@runCatching
                    info.getMethod("setCurrentWallpaper", Bitmap::class.java).invoke(data, image)
                    info.getMethod("setPositionInfo", position).invoke(data,
                        position.getMethod("deepCopy").invoke(crop))
                }.onFailure(::report)
                result
            }
        }

        private fun syncHome(owner: View, photo: Photo, sendMatrix: Boolean = true) {
            val desktop = peer(owner, "getHomeTemplateView") ?: return
            val mode = follow.invoke(desktop) as Int
            if (mode != 1 && mode != 2) {
                desktopImages.remove(desktop)
                return
            }
            val target = surface(desktop) ?: return
            val data = owner.read("getWallpaperInfo") ?: return
            val image = current(data) ?: return
            if (!photo.owns(image) || image.isRecycled) return
            val crop = getPosition.invoke(owner, data) ?: info.getMethod("getPositionInfo").invoke(data) ?: return
            syncingHome = true
            try {
                if (target.read("getOriginBitmap") !== image && desktopImages[desktop] !== image) {
                    val selection = convert.invoke(getEditor.invoke(owner), data) ?: return
                    pending.set(image to crop)
                    try { switch.invoke(target, selection) } finally { pending.remove() }
                }
                desktopImages[desktop] = image
                if (mode == 2 && sendMatrix) {
                    val values = position.getMethod("getMatrixArr").invoke(crop) as? FloatArray ?: return
                    homeMatrix.invoke(desktop, Matrix().apply { setValues(values) })
                }
            } finally {
                syncingHome = false
            }
        }

        private fun initialCrop(photo: Photo, extra: WallpaperExtension): Any {
            val image = extra.image
            val scale = maxOf(photo.width.toFloat() / image.width, photo.height.toFloat() / image.height)
            val width = photo.width / scale
            val height = photo.height / scale
            val left = (image.width - width) * .5f
            val top = WallpaperFrame.startY(height, image.height, extra.top)
            val values = floatArrayOf(scale, 0f, -left * scale, 0f, scale, -top * scale, 0f, 0f, 1f)
            return position.constructors.single { it.parameterCount == 8 }.newInstance(
                left, top, left + width, top + height, values, false, null, 1,
            )
        }

        private fun translate(crop: Any, old: Bitmap, next: Bitmap, padding: Int): Any {
            val scale = next.width.toFloat() / old.width
            for (edge in listOf("Left", "Right", "Top", "Bottom")) {
                val value = position.getMethod("get" + edge).invoke(crop) as Float
                val horizontal = edge == "Left" || edge == "Right"
                val mapped = when {
                    horizontal -> value * scale
                    padding > 0 -> value * scale + padding
                    else -> (value + padding) * scale
                }
                position.getMethod("set" + edge, Float::class.javaPrimitiveType)
                    .invoke(crop, mapped.coerceIn(0f, (if (horizontal) next.width else next.height).toFloat()))
            }
            val values = position.getMethod("getMatrixArr").invoke(crop) as FloatArray
            values[Matrix.MSCALE_X] = values[Matrix.MSCALE_Y] / scale
            values[Matrix.MSCALE_Y] = values[Matrix.MSCALE_X]
            return crop
        }

        // MagicWallpaperGestureManager normally lets a pinch expose all four
        // borders until release. Keep the texture covering the viewport throughout.
        private fun constrain(transform: Matrix, photo: Photo) {
            val image = photo.extension?.image ?: return
            val values = transformValues
            transform.getValues(values)
            WallpaperFrame.constrain(values, image.width, image.height, photo.width, photo.height)
            transform.setValues(values)
        }

        private fun inject(panel: LinearLayout, owner: View, filters: List<*>) {
            if (!template.isInstance(owner)) return
            val binding = panelBindings[panel]
            if (binding == null) {
                val baseHeight = panel.layoutParams?.height?.takeIf { it > 0 }
                panelBindings[panel] = PanelBinding(WeakReference(owner), filters, baseHeight)
            } else {
                binding.ownerRef = WeakReference(owner)
                binding.filters = filters
                if (binding.baseHeight == null) {
                    binding.baseHeight = panel.layoutParams?.height?.takeIf { it > 0 }
                }
            }
            val context = panel.context
            if (isExtendEnabled()) {
                addRow(panel, ROW_TAG, UnlockIslandRuntime.tr(context, "extendWallpaper", "延展壁纸"))
            }
            if (isDepthBgEnabled()) {
                addRow(panel, DEPTH_TAG,
                    UnlockIslandRuntime.tr(context, "wallpaperDepthBackgroundOnly", "仅对景深背景生效"))
            }
            refresh(panel)
        }

        private fun readSheetField(panel: LinearLayout, name: String): Any? = runCatching {
            sheet.getDeclaredField(name).apply { isAccessible = true }.get(panel)
        }.getOrNull()

        private fun addRow(panel: LinearLayout, key: String, label: String): LinearLayout {
            val context = panel.context
            return panel.findViewWithTag<LinearLayout>(key) ?: LinearLayout(context).apply {
                tag = key
                visibility = View.GONE
                gravity = Gravity.CENTER_VERTICAL
                val density = resources.displayMetrics.density
                val matteContainer = readSheetField(panel, "matteContainer") as? ViewGroup
                val matteLp = matteContainer?.layoutParams as? ViewGroup.MarginLayoutParams
                val startInset = matteLp?.marginStart?.takeIf { it > 0 } ?: (28 * density).roundToInt()
                val endInset = matteLp?.marginEnd?.takeIf { it > 0 } ?: (28 * density).roundToInt()
                setPaddingRelative(startInset, 0, endInset, 0)
                val sample = (readSheetField(panel, "matteLabel") as? TextView)
                    ?: (0 until panel.childCount).map { panel.getChildAt(it) }
                        .filterIsInstance<ViewGroup>().firstNotNullOfOrNull { group ->
                            (0 until group.childCount).map { group.getChildAt(it) }.filterIsInstance<TextView>().firstOrNull()
                        }
                addView(TextView(context).apply {
                    text = label
                    if (sample != null) {
                        setTextSize(TypedValue.COMPLEX_UNIT_PX, sample.textSize)
                        setTextColor(sample.textColors)
                        typeface = sample.typeface
                    } else {
                        textSize = 17f
                    }
                }, LinearLayout.LayoutParams(0, -2, 1f))
                val toggle = runCatching {
                    loader.loadClass("miuix.slidingwidget.widget.SlidingSwitch")
                        .getConstructor(Context::class.java).newInstance(context) as CompoundButton
                }.getOrElse { Switch(context) }
                toggle.contentDescription = label
                addView(toggle, LinearLayout.LayoutParams(-2, -2))
                setOnClickListener { toggle.performClick() }
                val rowHeight = (readSheetField(panel, "extraFilterAreaHeight") as? Int)
                    ?.takeIf { it > 0 } ?: (56 * density).roundToInt()
                panel.addView(this, LinearLayout.LayoutParams(-1, rowHeight))
            }
        }

        private fun refreshPanel(owner: View) {
            val panel = owner.read("getWallpaperFilterView") as? LinearLayout ?: return
            val binding = panelBindings[panel] ?: return
            if (binding.ownerRef.get() === owner) refresh(panel)
        }

        private fun refresh(panel: LinearLayout) {
            val binding = panelBindings[panel] ?: return
            val owner = binding.ownerRef.get() ?: return
            val filters = binding.filters
            val id = filters.getOrNull(filterIndex.getInt(panel))?.let { filterId.invoke(it) as Int } ?: 0
            val photo = prepare(owner)

            val depthRow = panel.findViewWithTag<LinearLayout>(DEPTH_TAG)
            if (isDepthBgEnabled()) {
                val targetRow = depthRow ?: addRow(
                    panel,
                    DEPTH_TAG,
                    UnlockIslandRuntime.tr(panel.context, "wallpaperDepthBackgroundOnly", "仅对景深背景生效"),
                )
                val effect = id > 0 && id != 20000 && id != 100000
                // Restore the toggle state when re-opening a template that was applied with depth-bg-only.
                if (effect && photo != null && !photo.depth.initialRestored) {
                    photo.depth.initialRestored = true
                    val savedActive = runCatching {
                        Settings.System.getInt(panel.context.contentResolver, KEY_LOCKSCREEN_DEPTH_BG_ACTIVE_SYSTEM, 0) == 1
                    }.getOrDefault(false)
                    val savedCrop = runCatching {
                        owner.read("getWallpaperInfo")?.let { info.getMethod("getCropSubject").invoke(it) as? String }
                    }.getOrNull()
                    if (savedActive && !savedCrop.isNullOrBlank()) {
                        photo.depth.selected.add(id)
                    }
                }
                val available = photo != null && depth.select(owner, photo.depth, if (effect) id else 0)
                configureRow(targetRow, effect, available, photo?.depth?.selected?.contains(id) == true) { checked ->
                    if (photo == null) return@configureRow
                    if (checked) photo.depth.selected.add(id) else photo.depth.selected.remove(id)
                    photo.depth.depthBgDirty = true
                    depth.select(owner, photo.depth, id)
                    base.getMethod("setWallpaperChanged", Boolean::class.javaPrimitiveType).invoke(owner, true)
                    base.getMethod("markEdited").invoke(owner)
                }
            } else {
                depthRow?.visibility = View.GONE
                photo?.depth?.let {
                    it.selected.clear()
                    if (extendAtInstall || depthBgAtInstall) depth.deactivateIfActive(it)
                }
            }

            val blur = LockscreenEditorSlider.WALLPAPER_BLUR
            var slider = panel.findViewWithTag<View>(blur.key)
            val showBlur = isBlurStrengthEnabled() && id == 30000
            if (showBlur) {
                syncBlurStrengthFromContext(panel.context)
                if (slider == null) {
                    val appContext = panel.context.applicationContext ?: panel.context
                    slider = editorSlider(
                        context = panel.context,
                        slider = blur,
                        value = blurStrength,
                        loader = loader,
                        onStop = { value ->
                            blurStrength = value
                            pendingBlurPersist?.let { mainHandler.removeCallbacks(it) }
                            pendingBlurPersist = null
                            persistBlurStrength(appContext, value)
                        },
                    ) { value ->
                        blurStrength = value
                        val currentOwner = panelBindings[panel]?.ownerRef?.get()
                        if (currentOwner != null) {
                            runCatching {
                                val wallpaper = surface(currentOwner) ?: return@runCatching
                                texture.getMethod(if (theme) "o" else "requestRender").invoke(wallpaper)
                                base.getMethod("markEdited").invoke(currentOwner)
                            }.onFailure(::report)
                        }
                        scheduleBlurPersist(appContext, value)
                    }?.also { created ->
                        val lp = (created.layoutParams as? LinearLayout.LayoutParams)
                            ?: LinearLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.WRAP_CONTENT,
                            )
                        val bottomPad = (12f * panel.resources.displayMetrics.density).roundToInt()
                        if (lp.bottomMargin < bottomPad) lp.bottomMargin = bottomPad
                        created.layoutParams = lp
                        created.visibility = View.GONE
                        panel.addView(created)
                    }
                } else {
                    findSliderSeekBar(slider)?.let { sb ->
                        if (sb.progress != blurStrength) sb.progress = blurStrength
                    }
                }
            }
            slider?.visibility = if (showBlur) View.VISIBLE else View.GONE

            val extendRow = panel.findViewWithTag<LinearLayout>(ROW_TAG)
            if (isExtendEnabled()) {
                val targetExtend = extendRow ?: addRow(
                    panel,
                    ROW_TAG,
                    UnlockIslandRuntime.tr(panel.context, "extendWallpaper", "延展壁纸"),
                )
                configureRow(targetExtend, true, photo?.extension != null, photo?.showing == true) { checked ->
                    if (photo != null && show(owner, photo, checked, preserve = false)) {
                        photo.disabled = !checked
                    } else refresh(panel)
                }
            } else {
                extendRow?.visibility = View.GONE
            }

            syncPanelHeight(panel, binding)
        }

        private fun configureRow(
            row: LinearLayout,
            visible: Boolean,
            enabled: Boolean,
            checked: Boolean,
            change: (Boolean) -> Unit,
        ) {
            row.visibility = if (visible) View.VISIBLE else View.GONE
            val toggle = row.getChildAt(1) as CompoundButton
            toggle.setOnCheckedChangeListener(null)
            row.isEnabled = enabled
            toggle.isEnabled = enabled
            row.alpha = if (enabled) 1f else .45f
            toggle.isChecked = checked
            if (enabled) toggle.setOnCheckedChangeListener { _, value ->
                runCatching { change(value) }.onFailure(::report)
            }
        }

        // Recompute panel height from the original base height plus all currently visible
        // injected rows so repeated filter switches never drift or accumulate height.
        private fun syncPanelHeight(panel: LinearLayout, binding: PanelBinding) {
            val baseHeight = binding.baseHeight ?: return
            val lp = panel.layoutParams ?: return
            if (lp.height <= 0) return
            val injectedTags = listOf(ROW_TAG, DEPTH_TAG, LockscreenEditorSlider.WALLPAPER_BLUR.key)
            val panelWidth = panel.width.takeIf { it > 0 } ?: panel.resources.displayMetrics.widthPixels
            var extraHeight = 0
            for (tag in injectedTags) {
                val row = panel.findViewWithTag<View>(tag) ?: continue
                if (row.visibility != View.VISIBLE) continue
                val rowParams = row.layoutParams as? LinearLayout.LayoutParams ?: continue
                val contentHeight = if (rowParams.height >= 0) rowParams.height else {
                    val availableWidth = panelWidth - panel.paddingLeft - panel.paddingRight -
                        rowParams.leftMargin - rowParams.rightMargin
                    row.measure(
                        View.MeasureSpec.makeMeasureSpec(availableWidth.coerceAtLeast(0), View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
                    )
                    row.measuredHeight
                }
                extraHeight += contentHeight + rowParams.topMargin + rowParams.bottomMargin
            }
            val desired = baseHeight + extraHeight
            if (lp.height != desired) {
                lp.height = desired
                panel.layoutParams = lp
            }
        }
    }
}
