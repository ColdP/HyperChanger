// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 btm_m
package btm.m.os4.systemuihook

import android.content.Context
import android.content.SharedPreferences
import android.database.ContentObserver
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.AttributeSet
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CompoundButton
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.RelativeLayout
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import io.github.libxposed.api.XposedInterface.ExceptionMode
import java.lang.ref.WeakReference
import java.lang.reflect.Array as ReflectArray
import java.lang.reflect.Executable
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.Executors
import kotlin.math.roundToInt

internal const val CLOCK_GLASS_LIMIT_KEY = "remove_clock_material_limit"
internal const val CLOCK_EFFECT_GLASS = 5
internal const val CLOCK_EFFECT_LIQUID_GLASS = 6
private const val LIQUID_GLASS_TITLE_RES_ID = android.R.string.untitled
internal fun isClockGlass(effect: Any?) = effect == CLOCK_EFFECT_GLASS

private const val EDITOR = "com.miui.keyguard.editor"
private const val TIME_VIEW_CLASS = "com.miui.clock.allInOne.TimeView"
private const val INJECTED_REFRACTION_SLIDER_TAG = "hyperchanger_clock_glass_refraction_slider"
private const val INJECTED_HIGHLIGHT_SLIDER_TAG = "hyperchanger_clock_glass_highlight_slider"
private const val INJECTED_SHADOW_SWITCH_ROW_TAG = "hyperchanger_clock_shadow_stroke_row"
private const val INJECTED_SHADOW_STRENGTH_SLIDER_TAG = "hyperchanger_clock_shadow_stroke_strength_slider"
private const val HIGHLIGHT_SLOT = 28
private const val REFRACTION_SLOT = 32
private const val REFRACTION_PERSIST_DEBOUNCE_MS = 60L

private enum class GlassSliderKind(
    val tag: String,
    val systemKey: String,
    val titleKey: String,
    val zhLabel: String,
    val enLabel: String,
    val jaLabel: String,
) {
    REFRACTION(
        tag = INJECTED_REFRACTION_SLIDER_TAG,
        systemKey = KEY_LOCKSCREEN_CLOCK_GLASS_REFRACTION_SYSTEM,
        titleKey = "lockscreenClockGlassRefractionTitle",
        zhLabel = "折射强度",
        enLabel = "Refraction strength",
        jaLabel = "屈折強度",
    ),
    HIGHLIGHT(
        tag = INJECTED_HIGHLIGHT_SLIDER_TAG,
        systemKey = KEY_LOCKSCREEN_CLOCK_GLASS_HIGHLIGHT_SYSTEM,
        titleKey = "lockscreenClockGlassHighlightTitle",
        zhLabel = "高光强度",
        enLabel = "Highlight strength",
        jaLabel = "ハイライト強度",
    ),
    ;

    fun read(settings: LockscreenClockGlassRefractionSettings): Int = when (this) {
        REFRACTION -> settings.refraction
        HIGHLIGHT -> settings.highlight
    }

    fun apply(
        settings: LockscreenClockGlassRefractionSettings,
        value: Int,
    ): LockscreenClockGlassRefractionSettings = when (this) {
        REFRACTION -> settings.copy(refraction = value)
        HIGHLIGHT -> settings.copy(highlight = value)
    }.normalized()
}

internal object LockscreenClockStrokeRenderer {
    @Volatile
    var enabled: Boolean = false
        private set

    @Volatile
    var strengthProgress: Int = LOCKSCREEN_CLOCK_SHADOW_STROKE_STRENGTH_DEFAULT
        private set

    private val snapshots = Collections.synchronizedMap(WeakHashMap<View, TimeViewStrokeSnapshot>())
    private val overlays = Collections.synchronizedMap(WeakHashMap<ViewGroup, ClockStrokeOverlayDrawable>())
    private val fieldCache = Collections.synchronizedMap(WeakHashMap<Class<*>, TimeViewStrokeFields>())
    private val mainHandler = Handler(Looper.getMainLooper())

    private class TimeViewStrokeSnapshot {
        var drawTextX: Float = 0f
        var drawTextY: Float = 0f
        var fontAlpha: Float = 1f
        var splitActive: Boolean = false
        var colonAlpha: Float = 1f
        var colonAdvanceWidth: Float = 0f
        val textPath = Path()
        val colonPath = Path()
        val minuteOnlyPath = Path()
        val tempBounds = RectF()
        var lastSig: Long = 0L
    }

    private class TimeViewStrokeFields(
        val textPath: Field,
        val colonPath: Field?,
        val minuteOnlyPath: Field?,
        val drawTextX: Field,
        val drawTextY: Field,
        val fontAlpha: Field,
        val colonAlpha: Field?,
        val colonSplitIndex: Field?,
        val colonAdvanceWidth: Field?,
    )

    fun setEnabled(newEnabled: Boolean) {
        val changed = enabled != newEnabled
        enabled = newEnabled
        if (!newEnabled) {
            val existing = synchronized(overlays) {
                val copy = overlays.entries.map { it.key to it.value }
                overlays.clear()
                copy
            }
            for ((parent, drawable) in existing) {
                runCatching {
                    parent.overlay.remove(drawable)
                    parent.invalidate()
                }
            }
            return
        }
        if (changed) {
            forceRefreshAll()
        }
    }

    fun setStrength(progress: Int) {
        val clamped = progress.coerceIn(0, 100)
        if (strengthProgress == clamped) return
        strengthProgress = clamped
        if (enabled) {
            forceRefreshAll()
        }
    }

    fun forceRefreshAll() {
        val parents = synchronized(overlays) { overlays.keys.toList() }
        for (parent in parents) {
            runCatching { parent.invalidate() }
        }
        val views = synchronized(snapshots) { snapshots.keys.toList() }
        for (view in views) {
            runCatching {
                view.invalidate()
                (view.parent as? View)?.invalidate()
            }
        }
    }

    fun updateFromOemTimeView(view: View) {
        val parent = view.parent as? ViewGroup ?: return
        if (!enabled) {
            detachOverlay(parent)
            return
        }
        val fields = resolveFields(view.javaClass) ?: return
        runCatching {
            val textPath = fields.textPath.get(view) as? Path ?: return
            val colonPath = fields.colonPath?.get(view) as? Path
            val minuteOnlyPath = fields.minuteOnlyPath?.get(view) as? Path
            val drawTextX = fields.drawTextX.getFloat(view)
            val drawTextY = fields.drawTextY.getFloat(view)
            val fontAlpha = fields.fontAlpha.getFloat(view)
            val splitIndex = fields.colonSplitIndex?.getInt(view) ?: 0
            val colonAlpha = fields.colonAlpha?.getFloat(view) ?: 1f
            val colonAdvanceWidth = fields.colonAdvanceWidth?.getFloat(view) ?: 0f
            val splitActive = splitIndex > 0 && colonAlpha < 1f && colonPath != null && minuteOnlyPath != null
            updateSnapshot(
                view = view,
                parent = parent,
                drawTextX = drawTextX,
                drawTextY = drawTextY,
                fontAlpha = fontAlpha,
                splitActive = splitActive,
                colonAlpha = colonAlpha,
                colonAdvanceWidth = colonAdvanceWidth,
                textPath = textPath,
                colonPath = colonPath,
                minuteOnlyPath = minuteOnlyPath,
            )
        }
    }

    fun updateFromCustomDraw(
        view: View,
        drawTextX: Float,
        drawTextY: Float,
        fontAlpha: Float,
        splitActive: Boolean,
        colonAlpha: Float,
        colonAdvanceWidth: Float,
        textPath: Path,
        colonPath: Path,
        minuteOnlyPath: Path,
    ) {
        val parent = view.parent as? ViewGroup ?: return
        if (!enabled) {
            detachOverlay(parent)
            return
        }
        updateSnapshot(
            view = view,
            parent = parent,
            drawTextX = drawTextX,
            drawTextY = drawTextY,
            fontAlpha = fontAlpha,
            splitActive = splitActive,
            colonAlpha = colonAlpha,
            colonAdvanceWidth = colonAdvanceWidth,
            textPath = textPath,
            colonPath = colonPath,
            minuteOnlyPath = minuteOnlyPath,
        )
    }

    private fun updateSnapshot(
        view: View,
        parent: ViewGroup,
        drawTextX: Float,
        drawTextY: Float,
        fontAlpha: Float,
        splitActive: Boolean,
        colonAlpha: Float,
        colonAdvanceWidth: Float,
        textPath: Path,
        colonPath: Path?,
        minuteOnlyPath: Path?,
    ) {
        val snap = synchronized(snapshots) {
            snapshots.getOrPut(view) { TimeViewStrokeSnapshot() }
        }
        val previousSig = snap.lastSig
        snap.drawTextX = drawTextX
        snap.drawTextY = drawTextY
        snap.fontAlpha = fontAlpha
        snap.splitActive = splitActive
        snap.colonAlpha = colonAlpha
        snap.colonAdvanceWidth = colonAdvanceWidth
        snap.textPath.set(textPath)
        if (splitActive && colonPath != null && minuteOnlyPath != null) {
            snap.colonPath.set(colonPath)
            snap.minuteOnlyPath.set(minuteOnlyPath)
        } else {
            snap.colonPath.reset()
            snap.minuteOnlyPath.reset()
        }

        val bounds = snap.tempBounds
        var sig = 17L
        sig = sig * 31L + java.lang.Float.floatToRawIntBits(drawTextX)
        sig = sig * 31L + java.lang.Float.floatToRawIntBits(drawTextY)
        sig = sig * 31L + java.lang.Float.floatToRawIntBits(fontAlpha)
        sig = sig * 31L + if (splitActive) 1L else 0L
        sig = sig * 31L + java.lang.Float.floatToRawIntBits(colonAlpha)
        sig = sig * 31L + java.lang.Float.floatToRawIntBits(colonAdvanceWidth)
        snap.textPath.computeBounds(bounds, true)
        sig = mixRect(sig, bounds)
        if (splitActive) {
            snap.colonPath.computeBounds(bounds, true)
            sig = mixRect(sig, bounds)
            snap.minuteOnlyPath.computeBounds(bounds, true)
            sig = mixRect(sig, bounds)
        }
        val pw = parent.width
        val ph = parent.height
        sig = sig * 31L + pw
        sig = sig * 31L + ph
        snap.lastSig = sig

        var attachedOrResized = false
        val drawable = synchronized(overlays) {
            overlays[parent] ?: ClockStrokeOverlayDrawable(parent).also {
                overlays[parent] = it
                runCatching { parent.overlay.add(it) }
                attachedOrResized = true
            }
        }
        val oldBounds = drawable.bounds
        if (oldBounds.left != 0 || oldBounds.top != 0 || oldBounds.right != pw || oldBounds.bottom != ph) {
            drawable.setBounds(0, 0, pw, ph)
            attachedOrResized = true
        }
        if (attachedOrResized || sig != previousSig) {
            mainHandler.post { parent.invalidate() }
        }
    }

    private fun mixRect(seed: Long, rect: RectF): Long {
        var sig = seed
        sig = sig * 31L + java.lang.Float.floatToRawIntBits(rect.left)
        sig = sig * 31L + java.lang.Float.floatToRawIntBits(rect.top)
        sig = sig * 31L + java.lang.Float.floatToRawIntBits(rect.right)
        sig = sig * 31L + java.lang.Float.floatToRawIntBits(rect.bottom)
        return sig
    }

    private fun detachOverlay(parent: ViewGroup) {
        val drawable = synchronized(overlays) { overlays.remove(parent) } ?: return
        runCatching {
            parent.overlay.remove(drawable)
            parent.invalidate()
        }
    }

    private fun resolveFields(cls: Class<*>): TimeViewStrokeFields? {
        synchronized(fieldCache) {
            if (fieldCache.containsKey(cls)) return fieldCache[cls]
        }
        fun find(primary: String, alias: String): Field? =
            runCatching { cls.getDeclaredField(primary).apply { isAccessible = true } }.getOrNull()
                ?: runCatching { cls.getDeclaredField(alias).apply { isAccessible = true } }.getOrNull()

        val textPath = find("mTextPath", "i") ?: return null
        val drawTextX = find("mDrawTextX", "t") ?: return null
        val drawTextY = find("mDrawTextY", "r") ?: return null
        val fontAlpha = find("fontAlpha", "p") ?: return null
        val resolved = TimeViewStrokeFields(
            textPath = textPath,
            colonPath = find("mColonPath", "e"),
            minuteOnlyPath = find("mMinuteOnlyPath", "j"),
            drawTextX = drawTextX,
            drawTextY = drawTextY,
            fontAlpha = fontAlpha,
            colonAlpha = find("mColonAlpha", "m"),
            colonSplitIndex = find("mColonSplitIndex", "o"),
            colonAdvanceWidth = find("mColonAdvanceWidth", "b"),
        )
        synchronized(fieldCache) {
            fieldCache[cls] = resolved
        }
        return resolved
    }

    private class ClockStrokeOverlayDrawable(parent: ViewGroup) : Drawable() {
        private val parentRef = WeakReference(parent)
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeJoin = Paint.Join.ROUND
            strokeCap = Paint.Cap.ROUND
        }

        override fun draw(canvas: Canvas) {
            if (!enabled) return
            val host = parentRef.get() ?: return
            for (i in 0 until host.childCount) {
                val child = host.getChildAt(i) ?: continue
                if (child.visibility != View.VISIBLE || child.alpha <= 0f) continue
                val snap = snapshots[child] ?: continue
                val saved = canvas.save()
                try {
                    canvas.translate(child.left.toFloat(), child.top.toFloat())
                    if (!child.matrix.isIdentity) {
                        canvas.concat(child.matrix)
                    }
                    paint.strokeWidth = 2f * clockShadowStrokeWeightDp(strengthProgress) * child.resources.displayMetrics.density
                    canvas.translate(snap.drawTextX, snap.drawTextY)
                    if (!snap.splitActive) {
                        drawOutsidePath(canvas, snap.textPath, snap.fontAlpha * child.alpha)
                    } else {
                        if (snap.colonAlpha > 0f) {
                            drawOutsidePath(
                                canvas,
                                snap.colonPath,
                                snap.fontAlpha * snap.colonAlpha * child.alpha,
                            )
                        }
                        canvas.translate(snap.colonAdvanceWidth, 0f)
                        drawOutsidePath(canvas, snap.minuteOnlyPath, snap.fontAlpha * child.alpha)
                    }
                } finally {
                    canvas.restoreToCount(saved)
                }
            }
        }

        private fun drawOutsidePath(canvas: Canvas, path: Path, alphaFactor: Float) {
            if (path.isEmpty) return
            val alpha = (clockShadowStrokeOpacity(strengthProgress) * 255f * alphaFactor).roundToInt().coerceIn(0, 255)
            if (alpha <= 0) return
            paint.color = Color.argb(alpha, 0, 0, 0)
            val clipSave = canvas.save()
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    canvas.clipOutPath(path)
                }
                canvas.drawPath(path, paint)
            } finally {
                canvas.restoreToCount(clipSave)
            }
        }

        override fun setAlpha(alpha: Int) {}

        override fun setColorFilter(colorFilter: ColorFilter?) {}

        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }
}

internal class LockscreenClockGlassHooks(private val module: HyperSystemUiModule) {
    private val installed = mutableSetOf<Executable>()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val bgExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "hc-clock-glass-refract").apply { isDaemon = true }
    }
    private val renderers = Collections.synchronizedList(mutableListOf<ClockGlassRenderer>())
    private val trackedTimeViews = Collections.synchronizedMap(WeakHashMap<View, Boolean>())
    private val glassDataFields = Collections.synchronizedMap(WeakHashMap<Class<*>, Field>())
    private val onDrawHandlesCache = Collections.synchronizedMap(WeakHashMap<Class<*>, TimeViewOnDrawHandles>())
    private val filterCallbackOwners = Collections.synchronizedMap(WeakHashMap<Any, WeakReference<ViewGroup>>())

    private class TimeViewOnDrawHandles(
        val glassField: Field?,
        val glassGetter: Method?,
        val glassSetter: Method?,
    )
    private val glassSeekBars = Collections.synchronizedMap(WeakHashMap<View, Pair<GlassSliderKind, SeekBar>>())
    private val shadowSwitches = Collections.synchronizedMap(WeakHashMap<View, CompoundButton>())
    private val shadowStrengthSeekBars = Collections.synchronizedMap(WeakHashMap<View, SeekBar>())
    private val pendingPersistRunnables = HashMap<String, Runnable>()

    @Volatile private var liveGlassSettings: LockscreenClockGlassRefractionSettings? = null
    @Volatile private var liveGlassSettingsHasSystem = false
    @Volatile private var observerRegistered = false
    @Volatile private var prefListenerRegistered = false
    @Volatile private var suppressShadowSwitchCallback = false
    private var prefChangeListener: SharedPreferences.OnSharedPreferenceChangeListener? = null
    private var observedContext: Context? = null

    @Synchronized
    fun install(loader: ClassLoader, prefs: SharedPreferences, editor: Boolean) {
        if (!ModuleSafetyRuntime.allows(SafetySection.LOCKSCREEN)) return
        LockscreenClockLiquidGlassRenderer.syncSettingsCallback = { ctx ->
            syncFromExternalDraw(ctx, prefs)
        }
        fun enabled() = prefs.getBoolean(CLOCK_GLASS_LIMIT_KEY, false)
        part("clock rendering") {
            val renderer = ClockGlassRenderer(
                loader = loader,
                opticsProvider = { currentGlassSettings(observedContext, prefs).toOptics() },
            ) {
                HookModuleLogger.log(module, ModuleLog.WARN, "ClockGlass", "Cannot apply clock glass", it)
            }
            renderer.install(::enabled, ::bind)
            renderers.add(renderer)
        }
        part("clock glass refraction") {
            installTimeViewRefraction(loader, prefs)
        }
        part("liquid glass blur guard") {
            installSetGlassMethodGuard(loader)
        }
        if (!editor) {
            part("liquid glass wallpaper refresh") {
                installLiquidGlassWallpaperRefreshHook(loader)
            }
            return
        }
        part("clock glass refraction slider") {
            installEditorRefractionSlider(loader, prefs)
        }
        part("clock style changes") {
            val template = loader.loadClass("$EDITOR.edit.base.BaseTemplateView")
            val clock = loader.loadClass("$EDITOR.edit.base.BaseClockView")
            val adjust = template.declaredMethods.single {
                it.name in setOf("adjustClockEffect", "hyr", "c") && it.returnType == Integer.TYPE &&
                    it.parameterTypes.contentEquals(arrayOf(Integer.TYPE, String::class.java, clock))
            }
            bind(adjust) { chain ->
                val id = chain.getArg(0)
                if (enabled() && isClockGlass(id)) id else chain.proceed()
            }
        }
        part("doodle material") { installDoodle(loader, ::enabled) }
        part("clock effect picker") {
            installEffectPickerHooks(loader, prefs, ::enabled)
        }
    }

    private fun installLiquidGlassWallpaperRefreshHook(loader: ClassLoader) {
        val callbackClass = loader.loadClass(
            "com.android.keyguard.clock.KeyguardClockContainer\$mMiuiKeyguardUpdateMonitorCallback\$1",
        )
        val method = callbackClass.getDeclaredMethod(
            "onLockWallpaperChange",
            Boolean::class.javaPrimitiveType,
        )
        bind(method) { chain ->
            val result = chain.proceed()
            LockscreenClockLiquidGlassRenderer.invalidateDisplayBackdrop(wallpaperChanged = true)
            result
        }
    }

    private fun installSetGlassMethodGuard(loader: ClassLoader) {
        val blurClass = loader.loadClass("com.miui.clock.utils.MiuiBlurUtils")
        val floatType = java.lang.Float.TYPE
        val guarded = blurClass.declaredMethods.filter { m ->
            val p = m.parameterTypes
            when (m.name) {
                "setGlassEffectMethod", "o1t", "setMiGlass", "f" ->
                    p.contentEquals(arrayOf(View::class.java, FloatArray::class.java))
                "setMiGlassClip", "lrht" ->
                    p.contentEquals(arrayOf(View::class.java, floatType, floatType, floatType, floatType))
                else -> false
            }
        }
        for (method in guarded) {
            bind(method) { chain ->
                val view = chain.getArg(0) as? View
                if (view != null && LockscreenClockLiquidGlassRenderer.isActiveForTimeView(view)) {
                    LockscreenClockLiquidGlassRenderer.markNativeGlassDirty(view)
                    LockscreenClockLiquidGlassRenderer.ensureNativeGlassCleared(view)
                    return@bind null
                }
                chain.proceed()
            }
        }
    }

    private fun installEffectPickerHooks(
        loader: ClassLoader,
        prefs: SharedPreferences,
        glassUnlockEnabled: () -> Boolean,
    ) {
        val picker = loader.loadClass("$EDITOR.view.FontFilterView")
        val filters = ClockFilterRows(loader)
        picker.declaredMethods.filter {
            (it.name == "setFontFilterData" && it.parameterCount == 8 ||
                it.name == "resetFontFilterData" && it.parameterCount == 2) &&
                it.parameterTypes[0] == filters.filter
        }.forEach { method ->
            bind(method) { chain ->
                val args = chain.args.toTypedArray()
                if (args.size == 8 && args[7]?.toString() == "SECONDARY_PART") {
                    return@bind chain.proceed()
                }
                val filterView = chain.thisObject as? View
                ensureGlassOpticsObservers(filterView?.context, prefs)
                val unlock = glassUnlockEnabled()
                val liquidFeatureEnabled = currentGlassSettings(filterView?.context, prefs).liquidGlass
                if (!unlock && !liquidFeatureEnabled) {
                    return@bind chain.proceed()
                }
                val expanded = runCatching {
                    filters.expand(
                        args[0]!!,
                        unlockGlassLimit = unlock,
                        injectLiquidGlass = liquidFeatureEnabled,
                    )
                }.onFailure {
                    HookModuleLogger.log(module, ModuleLog.WARN, "ClockGlass", "Cannot extend clock filters", it)
                }.getOrNull() ?: return@bind chain.proceed()
                args[0] = expanded
                if (unlock && args.size == 8) args[4] = false
                chain.proceed(args)
            }
        }

        // Rename the sentinel title resource to localized "液态玻璃" inside FontFilterTitleAdapter.
        runCatching {
            val adapterClass = loader.loadClass("$EDITOR.homepage.view.adapter.FontFilterTitleAdapter")
            val bindMethod = adapterClass.declaredMethods.firstOrNull {
                it.parameterCount == 2 &&
                    it.parameterTypes[1] == Integer.TYPE &&
                    it.returnType == Void.TYPE &&
                    (it.name == "onBindViewHolder" || it.name == "vyq")
            } ?: return@runCatching
            bind(bindMethod) { chain ->
                val result = chain.proceed()
                runCatching {
                    val adapter = chain.thisObject ?: return@runCatching
                    val titleList = (readField(adapter, "titleResData") ?: readField(adapter, "k")) as? List<*>
                        ?: return@runCatching
                    val pos = chain.getArg(1) as? Int ?: return@runCatching
                    if (pos in titleList.indices && titleList[pos] == LIQUID_GLASS_TITLE_RES_ID) {
                        val holder = chain.getArg(0) ?: return@runCatching
                        val itemView = holder.javaClass.getField("itemView").get(holder) as? ViewGroup
                            ?: return@runCatching
                        val btn = findFirstButton(itemView) ?: return@runCatching
                        btn.text = localizedLiquidGlassLabel(btn.context)
                        btn.visibility = View.VISIBLE
                    }
                }
                result
            }
        }

        // Pre-select "液态玻璃" (6) when re-opening editor with liquid glass active and OEM effect == 5.
        picker.declaredMethods.firstOrNull {
            it.name == "initColorSelectionInfo" && it.parameterCount == 0
        }?.let { initColorInfo ->
            bind(initColorInfo) { chain ->
                runCatching {
                    val filterView = chain.thisObject as? View ?: return@runCatching
                    ensureGlassOpticsObservers(filterView.context, prefs)
                    val settings = currentGlassSettings(filterView.context, prefs)
                    if (!settings.isLiquidGlassActive) return@runCatching
                    val selectInfo = readField(filterView, "currentSelectFilter") ?: return@runCatching
                    val currentId = readFilterIdFromSelectInfo(selectInfo) ?: return@runCatching
                    if (currentId == CLOCK_EFFECT_GLASS) {
                        writeFilterIdToSelectInfo(selectInfo, CLOCK_EFFECT_LIQUID_GLASS)
                    }
                }
                chain.proceed()
            }
        }

        // Persist liquidGlassSelected flag and translate 6 -> 5 before ViewModel/ClockBean sees it.
        picker.declaredMethods.firstOrNull {
            it.name == "updateFontFilter" && it.parameterCount == 2
        }?.let { updateFilter ->
            bind(updateFilter) { chain ->
                runCatching {
                    val filterView = chain.thisObject as? View ?: return@runCatching
                    val data = chain.getArg(1) ?: return@runCatching
                    val filterId = readFilterIdFromFontFilterData(data) ?: return@runCatching
                    val appContext = filterView.context.applicationContext ?: filterView.context
                    ensureGlassOpticsObservers(appContext, prefs)
                    val current = currentGlassSettings(appContext, prefs)
                    if (filterId == CLOCK_EFFECT_LIQUID_GLASS) {
                        val updated = current.copy(liquidGlassSelected = true)
                        liveGlassSettings = updated
                        LockscreenClockLiquidGlassRenderer.updateConfig(
                            enabled = updated.isLiquidGlassActive,
                            refraction = updated.refraction,
                            highlight = updated.highlight,
                        )
                        refreshAllGlassClocks(updated.toOptics(), forceInvalidate = true)
                        persistBoolParam(appContext, KEY_LOCKSCREEN_CLOCK_LIQUID_GLASS_SELECTED_SYSTEM, true)
                        writeFilterIdToFontFilterData(data, CLOCK_EFFECT_GLASS)
                    } else if (current.liquidGlassSelected) {
                        val updated = current.copy(liquidGlassSelected = false)
                        liveGlassSettings = updated
                        LockscreenClockLiquidGlassRenderer.updateConfig(
                            enabled = false,
                            refraction = updated.refraction,
                            highlight = updated.highlight,
                        )
                        refreshAllGlassClocks(updated.toOptics(), forceInvalidate = true)
                        persistBoolParam(appContext, KEY_LOCKSCREEN_CLOCK_LIQUID_GLASS_SELECTED_SYSTEM, false)
                    }
                }
                chain.proceed()
            }
        }
    }

    private fun readFilterIdFromSelectInfo(selectInfo: Any): Int? {
        val m = selectInfo.javaClass.methods.firstOrNull {
            (it.name == "getCurrentFilterId" || it.name == "ki") &&
                it.parameterTypes.contentEquals(arrayOf(Integer.TYPE))
        } ?: return null
        return runCatching { m.invoke(selectInfo, 0) as? Int }.getOrNull()
    }

    private fun writeFilterIdToSelectInfo(selectInfo: Any, filterId: Int) {
        val m = selectInfo.javaClass.methods.firstOrNull {
            (it.name == "setCurrentFilterId" || it.name == "a9") &&
                it.parameterTypes.contentEquals(arrayOf(Integer.TYPE))
        } ?: return
        runCatching { m.invoke(selectInfo, filterId) }
    }

    private fun readFilterIdFromFontFilterData(data: Any): Int? {
        val m = data.javaClass.methods.firstOrNull {
            (it.name == "getFilterId" || it.name == "s") && it.parameterCount == 0
        } ?: return null
        return runCatching { m.invoke(data) as? Int }.getOrNull()
    }

    private fun writeFilterIdToFontFilterData(data: Any, filterId: Int) {
        val m = data.javaClass.methods.firstOrNull {
            (it.name == "setFilterId" || it.name == "ld6") &&
                it.parameterTypes.contentEquals(arrayOf(Integer.TYPE))
        } ?: return
        runCatching { m.invoke(data, filterId) }
    }

    private fun findFirstButton(group: ViewGroup): Button? {
        for (i in 0 until group.childCount) {
            val child = group.getChildAt(i)
            if (child is Button) return child
            if (child is ViewGroup) findFirstButton(child)?.let { return it }
        }
        return null
    }

    private fun localizedLiquidGlassLabel(context: Context): String {
        val lang = context.resources.configuration.locales.get(0)?.language.orEmpty()
        val fallback = when {
            lang.equals("ja", ignoreCase = true) -> "リキッドガラス"
            lang.equals("zh", ignoreCase = true) -> "液态玻璃"
            else -> "Liquid Glass"
        }
        return UnlockIslandRuntime.tr(context, "lockscreenClockLiquidGlassTitle", fallback)
    }

    private fun localizedShadowStrengthLabel(context: Context): String {
        val lang = context.resources.configuration.locales.get(0)?.language.orEmpty()
        val fallback = when {
            lang.equals("ja", ignoreCase = true) -> "シャドウ強度"
            lang.equals("zh", ignoreCase = true) -> "阴影强度"
            else -> "Shadow strength"
        }
        return UnlockIslandRuntime.tr(context, "lockscreenClockShadowStrokeStrengthTitle", fallback)
    }

    private fun currentGlassSettings(
        context: Context?,
        prefs: SharedPreferences,
    ): LockscreenClockGlassRefractionSettings {
        val cached = liveGlassSettings
        if (cached != null && (liveGlassSettingsHasSystem || context == null)) {
            return cached
        }
        return readLockscreenClockGlassAllSettings(context, prefs).also {
            liveGlassSettings = it
            if (context != null) {
                liveGlassSettingsHasSystem = true
            }
        }
    }

    private fun syncFromExternalDraw(context: Context, prefs: SharedPreferences) {
        ensureGlassOpticsObservers(context, prefs)
        val settings = currentGlassSettings(context, prefs)
        LockscreenClockStrokeRenderer.setEnabled(settings.shadowStroke)
        LockscreenClockStrokeRenderer.setStrength(settings.shadowStrokeStrength)
        LockscreenClockLiquidGlassRenderer.updateConfig(
            enabled = settings.isLiquidGlassActive,
            refraction = settings.refraction,
            highlight = settings.highlight,
        )
    }

    private fun resolveGlassDataField(cls: Class<*>): Field? {
        synchronized(glassDataFields) {
            if (glassDataFields.containsKey(cls)) return glassDataFields[cls]
        }
        val field = cls.declaredFields.firstOrNull {
            it.name == "glassData" && it.type == FloatArray::class.java
        } ?: cls.declaredFields.singleOrNull {
            it.type == FloatArray::class.java
        }
        field?.isAccessible = true
        if (field != null) {
            synchronized(glassDataFields) {
                glassDataFields[cls] = field
            }
        }
        return field
    }

    private fun applyOpticsToTimeView(
        view: View,
        optics: ClockGlassOptics,
        invalidate: Boolean,
        forceInvalidate: Boolean = false,
    ) {
        val field = resolveGlassDataField(view.javaClass) ?: run {
            if (forceInvalidate) view.invalidate()
            return
        }
        val data = runCatching { field.get(view) as? FloatArray }.getOrNull() ?: run {
            if (forceInvalidate) view.invalidate()
            return
        }
        if (data.size <= REFRACTION_SLOT) {
            if (forceInvalidate) view.invalidate()
            return
        }
        val changed =
            data[HIGHLIGHT_SLOT] != optics.highlight ||
                data[REFRACTION_SLOT] != optics.refractionIor
        if (!changed) {
            if (forceInvalidate) view.invalidate()
            return
        }
        // Mutate glassData in place so HyperMusicCover's setMiGlass guard preserves the updated values.
        data[HIGHLIGHT_SLOT] = optics.highlight
        data[REFRACTION_SLOT] = optics.refractionIor
        if (invalidate || forceInvalidate) {
            view.invalidate()
        }
    }

    private fun refreshAllGlassClocks(
        optics: ClockGlassOptics,
        forceInvalidate: Boolean = false,
    ) {
        val views = synchronized(trackedTimeViews) { trackedTimeViews.keys.toList() }
        for (view in views) {
            runCatching {
                applyOpticsToTimeView(
                    view,
                    optics,
                    invalidate = true,
                    forceInvalidate = forceInvalidate,
                )
            }
        }
        val activeRenderers = synchronized(renderers) { renderers.toList() }
        for (renderer in activeRenderers) {
            runCatching { renderer.refreshApplied() }
        }
    }

    private fun ensureGlassOpticsObservers(context: Context?, prefs: SharedPreferences) {
        val appContext = context?.applicationContext ?: context
        if (appContext != null && observedContext == null) {
            observedContext = appContext
        }
        if (appContext != null && !liveGlassSettingsHasSystem) {
            val updated = readLockscreenClockGlassAllSettings(appContext, prefs)
            liveGlassSettings = updated
            liveGlassSettingsHasSystem = true
            LockscreenClockStrokeRenderer.setEnabled(updated.shadowStroke)
            LockscreenClockStrokeRenderer.setStrength(updated.shadowStrokeStrength)
            LockscreenClockLiquidGlassRenderer.updateConfig(
                enabled = updated.isLiquidGlassActive,
                refraction = updated.refraction,
                highlight = updated.highlight,
            )
        }
        if (appContext != null && !observerRegistered) {
            synchronized(this) {
                if (!observerRegistered) {
                    runCatching {
                        val observer = object : ContentObserver(mainHandler) {
                            override fun onChange(selfChange: Boolean) {
                                val previousShadow = LockscreenClockStrokeRenderer.enabled
                                val previousStrength = LockscreenClockStrokeRenderer.strengthProgress
                                val previousLiquid = LockscreenClockLiquidGlassRenderer.enabled
                                val updated = readLockscreenClockGlassAllSettings(appContext, prefs)
                                liveGlassSettings = updated
                                liveGlassSettingsHasSystem = true
                                LockscreenClockStrokeRenderer.setEnabled(updated.shadowStroke)
                                LockscreenClockStrokeRenderer.setStrength(updated.shadowStrokeStrength)
                                LockscreenClockLiquidGlassRenderer.updateConfig(
                                    enabled = updated.isLiquidGlassActive,
                                    refraction = updated.refraction,
                                    highlight = updated.highlight,
                                )
                                refreshAllGlassClocks(
                                    updated.toOptics(),
                                    forceInvalidate = previousShadow != updated.shadowStroke ||
                                        previousStrength != updated.shadowStrokeStrength ||
                                        previousLiquid != updated.isLiquidGlassActive,
                                )
                                syncAllGlassSeekBars(updated)
                                syncAllShadowSwitches(updated.shadowStroke, updated.shadowStrokeStrength)
                            }
                        }
                        val resolver = appContext.contentResolver
                        for (kind in GlassSliderKind.entries) {
                            resolver.registerContentObserver(
                                Settings.System.getUriFor(kind.systemKey),
                                false,
                                observer,
                            )
                        }
                        resolver.registerContentObserver(
                            Settings.System.getUriFor(KEY_LOCKSCREEN_CLOCK_SHADOW_STROKE_SYSTEM),
                            false,
                            observer,
                        )
                        resolver.registerContentObserver(
                            Settings.System.getUriFor(KEY_LOCKSCREEN_CLOCK_SHADOW_STROKE_STRENGTH_SYSTEM),
                            false,
                            observer,
                        )
                        resolver.registerContentObserver(
                            Settings.System.getUriFor(KEY_LOCKSCREEN_CLOCK_LIQUID_GLASS_SYSTEM),
                            false,
                            observer,
                        )
                        resolver.registerContentObserver(
                            Settings.System.getUriFor(KEY_LOCKSCREEN_CLOCK_LIQUID_GLASS_SELECTED_SYSTEM),
                            false,
                            observer,
                        )
                        observerRegistered = true
                    }.onFailure {
                        HookModuleLogger.log(module, ModuleLog.WARN, "ClockGlass", "Cannot register glass optics observer", it)
                    }
                }
            }
        }
        if (!prefListenerRegistered) {
            synchronized(this) {
                if (!prefListenerRegistered) {
                    val watchedKeys = setOf(
                        KEY_LOCKSCREEN_CLOCK_GLASS_REFRACTION,
                        KEY_LOCKSCREEN_CLOCK_GLASS_HIGHLIGHT,
                        KEY_LOCKSCREEN_CLOCK_SHADOW_STROKE,
                        KEY_LOCKSCREEN_CLOCK_SHADOW_STROKE_STRENGTH,
                        KEY_LOCKSCREEN_CLOCK_LIQUID_GLASS,
                        KEY_LOCKSCREEN_CLOCK_LIQUID_GLASS_SELECTED,
                    )
                    val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
                        if (key !in watchedKeys) return@OnSharedPreferenceChangeListener
                        val ctx = observedContext
                        val previousShadow = LockscreenClockStrokeRenderer.enabled
                        val previousStrength = LockscreenClockStrokeRenderer.strengthProgress
                        val previousLiquid = LockscreenClockLiquidGlassRenderer.enabled
                        val updated = readLockscreenClockGlassAllSettings(ctx, prefs)
                        liveGlassSettings = updated
                        if (ctx != null) liveGlassSettingsHasSystem = true
                        mainHandler.post {
                            LockscreenClockStrokeRenderer.setEnabled(updated.shadowStroke)
                            LockscreenClockStrokeRenderer.setStrength(updated.shadowStrokeStrength)
                            LockscreenClockLiquidGlassRenderer.updateConfig(
                                enabled = updated.isLiquidGlassActive,
                                refraction = updated.refraction,
                                highlight = updated.highlight,
                            )
                            refreshAllGlassClocks(
                                updated.toOptics(),
                                forceInvalidate = previousShadow != updated.shadowStroke ||
                                    previousStrength != updated.shadowStrokeStrength ||
                                    previousLiquid != updated.isLiquidGlassActive,
                            )
                            syncAllGlassSeekBars(updated)
                            syncAllShadowSwitches(updated.shadowStroke, updated.shadowStrokeStrength)
                        }
                    }
                    prefChangeListener = listener
                    runCatching {
                        prefs.registerOnSharedPreferenceChangeListener(listener)
                        prefListenerRegistered = true
                    }
                }
            }
        }
    }

    private fun syncAllGlassSeekBars(settings: LockscreenClockGlassRefractionSettings) {
        val entries = synchronized(glassSeekBars) { glassSeekBars.entries.toList() }
        for ((container, pair) in entries) {
            val (kind, sb) = pair
            val target = kind.read(settings)
            if (container.visibility == View.VISIBLE && sb.progress != target) {
                sb.progress = target
            }
        }
    }

    private fun syncAllShadowSwitches(enabled: Boolean, strength: Int) {
        val switches = synchronized(shadowSwitches) { shadowSwitches.values.toList() }
        suppressShadowSwitchCallback = true
        try {
            for (sw in switches) {
                if (sw.isChecked != enabled) {
                    sw.isChecked = enabled
                }
            }
        } finally {
            suppressShadowSwitchCallback = false
        }
        val bars = synchronized(shadowStrengthSeekBars) { shadowStrengthSeekBars.entries.toList() }
        for ((container, sb) in bars) {
            container.visibility = if (enabled) View.VISIBLE else View.GONE
            if (enabled && sb.progress != strength) {
                sb.progress = strength
            }
        }
    }

    private fun installTimeViewRefraction(loader: ClassLoader, prefs: SharedPreferences) {
        val timeViewClass = loader.loadClass(TIME_VIEW_CLASS)
        val ctor = timeViewClass.declaredConstructors.firstOrNull {
            it.parameterTypes.contentEquals(arrayOf(Context::class.java, AttributeSet::class.java, Integer.TYPE))
        }
        ctor?.let {
            bind(it) { chain ->
                val result = chain.proceed()
                runCatching {
                    val view = chain.thisObject as? View ?: return@runCatching
                    trackedTimeViews[view] = true
                    ensureGlassOpticsObservers(view.context, prefs)
                    val settings = currentGlassSettings(view.context, prefs)
                    LockscreenClockStrokeRenderer.setEnabled(settings.shadowStroke)
                    LockscreenClockStrokeRenderer.setStrength(settings.shadowStrokeStrength)
                    LockscreenClockLiquidGlassRenderer.updateConfig(
                        enabled = settings.isLiquidGlassActive,
                        refraction = settings.refraction,
                        highlight = settings.highlight,
                    )
                    applyOpticsToTimeView(
                        view,
                        settings.toOptics(),
                        invalidate = false,
                    )
                }
                result
            }
        }
        val onDraw = timeViewClass.declaredMethods.firstOrNull {
            it.name == "onDraw" && it.parameterTypes.contentEquals(arrayOf(Canvas::class.java))
        }
        onDraw?.let {
            bind(it) { chain ->
                val view = chain.thisObject as? View
                val canvas = chain.getArg(0) as? Canvas
                if (view != null) {
                    val isNew = trackedTimeViews.put(view, true) == null
                    if (isNew || !liveGlassSettingsHasSystem || !observerRegistered) {
                        runCatching {
                            ensureGlassOpticsObservers(view.context, prefs)
                            val settings = currentGlassSettings(view.context, prefs)
                            LockscreenClockStrokeRenderer.setEnabled(settings.shadowStroke)
                            LockscreenClockStrokeRenderer.setStrength(settings.shadowStrokeStrength)
                            LockscreenClockLiquidGlassRenderer.updateConfig(
                                enabled = settings.isLiquidGlassActive,
                                refraction = settings.refraction,
                                highlight = settings.highlight,
                            )
                            applyOpticsToTimeView(
                                view,
                                settings.toOptics(),
                                invalidate = false,
                            )
                        }
                    }
                }
                if (view != null && canvas != null && LockscreenClockLiquidGlassRenderer.isActiveForTimeView(view)) {
                    LockscreenClockLiquidGlassRenderer.ensureNativeGlassCleared(view)
                    val handles = resolveOnDrawHandles(view.javaClass)
                    val savedGlass = runCatching {
                        (handles.glassGetter?.invoke(view) as? Boolean)
                            ?: handles.glassField?.getBoolean(view)
                            ?: true
                    }.getOrDefault(true)
                    val savedCanvas = canvas.save()
                    try {
                        // Clip to empty rect so TimeView.onDraw still updates mTextPath/mTextBounds/textTop
                        // without drawing pixels or invoking setFontAlpha() (which triggers invalidate()).
                        canvas.clipRect(0f, 0f, 0f, 0f)
                        runCatching {
                            when {
                                handles.glassField != null -> handles.glassField.setBoolean(view, false)
                                handles.glassSetter != null -> handles.glassSetter.invoke(view, false)
                            }
                        }
                        chain.proceed()
                    } finally {
                        runCatching {
                            when {
                                handles.glassField != null -> handles.glassField.setBoolean(view, savedGlass)
                                handles.glassSetter != null -> handles.glassSetter.invoke(view, savedGlass)
                            }
                        }
                        canvas.restoreToCount(savedCanvas)
                    }
                    runCatching {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            LockscreenClockLiquidGlassRenderer.drawFromOemTimeView(view, canvas)
                        }
                    }
                    runCatching {
                        LockscreenClockStrokeRenderer.updateFromOemTimeView(view)
                    }
                    return@bind null
                }
                val result = chain.proceed()
                if (view != null) {
                    runCatching {
                        LockscreenClockStrokeRenderer.updateFromOemTimeView(view)
                    }
                }
                result
            }
        }
    }

    private fun resolveOnDrawHandles(cls: Class<*>): TimeViewOnDrawHandles {
        synchronized(onDrawHandlesCache) {
            onDrawHandlesCache[cls]?.let { return it }
        }
        val resolved = TimeViewOnDrawHandles(
            glassField = resolveTimeViewField(cls, "isMiGlassEffectEnable", "d"),
            glassGetter = resolveTimeViewMethod(cls, "isMiGlassEffectEnable"),
            glassSetter = resolveTimeViewMethod(cls, "setIsMiGlassEffectEnable", java.lang.Boolean.TYPE)
                ?: resolveTimeViewMethod(cls, "setMiGlassEffectEnable", java.lang.Boolean.TYPE),
        )
        synchronized(onDrawHandlesCache) {
            onDrawHandlesCache[cls] = resolved
        }
        return resolved
    }

    private fun resolveTimeViewMethod(cls: Class<*>, name: String, vararg paramTypes: Class<*>): Method? =
        runCatching { cls.getMethod(name, *paramTypes).apply { isAccessible = true } }.getOrNull()

    private fun resolveTimeViewField(cls: Class<*>, primary: String, alias: String): Field? =
        runCatching { cls.getDeclaredField(primary).apply { isAccessible = true } }.getOrNull()
            ?: runCatching { cls.getDeclaredField(alias).apply { isAccessible = true } }.getOrNull()

    private fun installEditorRefractionSlider(loader: ClassLoader, prefs: SharedPreferences) {
        val picker = loader.loadClass("$EDITOR.view.FontFilterView")
        picker.declaredMethods.firstOrNull {
            it.name == "initBaseConfig" && it.parameterCount == 2
        }?.let { initBase ->
            bind(initBase) { chain ->
                val result = chain.proceed()
                runCatching {
                    val filterView = chain.thisObject as? ViewGroup ?: return@bind result
                    val target = chain.getArg(0)?.toString().orEmpty()
                    if (target == "SECONDARY_PART") {
                        filterView.findViewWithTag<View>(INJECTED_SHADOW_SWITCH_ROW_TAG)?.visibility = View.GONE
                        filterView.findViewWithTag<View>(INJECTED_SHADOW_STRENGTH_SLIDER_TAG)?.visibility = View.GONE
                        return@bind result
                    }
                    injectOrUpdateShadowSwitchRow(filterView, loader, prefs)
                }.onFailure {
                    HookModuleLogger.log(module, ModuleLog.WARN, "ClockGlass", "Cannot inject shadow stroke switch", it)
                }
                result
            }
        }
        picker.declaredMethods.firstOrNull {
            it.name == "initFilterTypeList" &&
                it.parameterTypes.contentEquals(arrayOf(java.lang.Boolean.TYPE, java.lang.Boolean.TYPE))
        }?.let { initList ->
            bind(initList) { chain ->
                val result = chain.proceed()
                runCatching {
                    val filterView = chain.thisObject as? ViewGroup
                    ensureTransparencySliderForLiquidGlass(filterView, invokeInitCallback = false)
                    syncGlassSliders(filterView, prefs)
                }.onFailure {
                    HookModuleLogger.log(module, ModuleLog.WARN, "ClockGlass", "Cannot sync glass sliders on init", it)
                }
                result
            }
        }
        picker.declaredMethods.firstOrNull {
            it.name == "createFilterSelectCallback" && it.parameterCount == 0
        }?.let { createCb ->
            bind(createCb) { chain ->
                val callback = chain.proceed()
                val owner = chain.thisObject as? ViewGroup
                if (callback != null && owner != null) {
                    filterCallbackOwners[callback] = WeakReference(owner)
                    val onSelect = callback.javaClass.declaredMethods.firstOrNull {
                        it.parameterCount == 2 &&
                            it.parameterTypes[0] == Integer.TYPE &&
                            View::class.java.isAssignableFrom(it.parameterTypes[1])
                    }
                    if (onSelect != null) {
                        synchronized(this) {
                            bind(onSelect) { selectChain ->
                                val selectResult = selectChain.proceed()
                                runCatching {
                                    val target = filterCallbackOwners[selectChain.thisObject]?.get()
                                    ensureTransparencySliderForLiquidGlass(target, invokeInitCallback = true)
                                    syncGlassSliders(target, prefs)
                                }.onFailure {
                                    HookModuleLogger.log(module, ModuleLog.WARN, "ClockGlass", "Cannot sync glass sliders on select", it)
                                }
                                selectResult
                            }
                        }
                    }
                }
                callback
            }
        }
    }

    private fun ensureTransparencySliderForLiquidGlass(
        filterView: ViewGroup?,
        invokeInitCallback: Boolean,
    ) {
        if (filterView == null) return
        val selectInfo = readField(filterView, "currentSelectFilter") ?: return
        val currentId = readFilterIdFromSelectInfo(selectInfo) ?: return
        if (currentId != CLOCK_EFFECT_LIQUID_GLASS) return
        val transparencySlider = readField(filterView, "transparencySlider") as? View
            ?: runCatching { filterView.javaClass.getMethod("getTransparencySlider").invoke(filterView) as? View }.getOrNull()
            ?: return
        transparencySlider.visibility = View.VISIBLE
        val seekBar = readField(filterView, "seekBar") as? SeekBar
            ?: runCatching { filterView.javaClass.getMethod("getSeekBar").invoke(filterView) as? SeekBar }.getOrNull()
        val raw = runCatching {
            filterView.javaClass.getDeclaredField("currentGlassTransparency").apply { isAccessible = true }.getFloat(filterView)
        }.getOrDefault(0.15f)
        val value = if (invokeInitCallback && raw == 0f) 0.15f else raw
        seekBar?.progress = (value * 100f).toInt().coerceIn(0, 100)
        if (invokeInitCallback) {
            runCatching {
                val cb = readField(filterView, "onGlassTransparencyInit") ?: return@runCatching
                cb.javaClass.methods.firstOrNull { it.name == "invoke" && it.parameterCount == 1 }
                    ?.invoke(cb, value)
            }
        }
    }

    private fun injectOrUpdateShadowSwitchRow(
        filterView: ViewGroup,
        classLoader: ClassLoader,
        prefs: SharedPreferences,
    ) {
        ensureGlassOpticsObservers(filterView.context, prefs)
        val container = readField(filterView, "fontFilterContainer") as? LinearLayout ?: return
        val settings = currentGlassSettings(filterView.context, prefs)
        val checked = settings.shadowStroke
        val existingRow = container.findViewWithTag<View>(INJECTED_SHADOW_SWITCH_ROW_TAG)
        if (existingRow != null) {
            existingRow.visibility = View.VISIBLE
            shadowSwitches[existingRow]?.let { sw ->
                suppressShadowSwitchCallback = true
                try {
                    sw.isChecked = checked
                } finally {
                    suppressShadowSwitchCallback = false
                }
            }
            injectOrUpdateShadowStrengthSlider(filterView, container, existingRow, checked, settings.shadowStrokeStrength, prefs)
            return
        }

        val context = filterView.context
        val appContext = context.applicationContext ?: context
        val splitContainer = readField(filterView, "splitContainer") as? RelativeLayout
        val splitTitle = readField(filterView, "splitTitle") as? TextView
        val label = localizedShadowStrokeLabel(context)
        val density = context.resources.displayMetrics.density

        val row = RelativeLayout(context).apply {
            tag = INJECTED_SHADOW_SWITCH_ROW_TAG
            isFocusable = true
            isClickable = true
            val lp = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
            val splitLp = splitContainer?.layoutParams as? ViewGroup.MarginLayoutParams
            if (splitLp != null) {
                lp.topMargin = splitLp.topMargin
                lp.marginStart = splitLp.marginStart
                lp.marginEnd = splitLp.marginEnd
            } else {
                val h = (24f * density).roundToInt()
                lp.topMargin = (16f * density).roundToInt()
                lp.marginStart = h
                lp.marginEnd = h
            }
            layoutParams = lp
            val padTop = splitContainer?.paddingTop ?: (10f * density).roundToInt()
            val padBottom = splitContainer?.paddingBottom ?: (10f * density).roundToInt()
            setPaddingRelative(0, padTop, 0, padBottom)
        }

        val titleView = TextView(context).apply {
            text = label
            if (splitTitle != null) {
                setTextSize(TypedValue.COMPLEX_UNIT_PX, splitTitle.textSize)
                setTextColor(splitTitle.textColors)
                typeface = splitTitle.typeface
            } else {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            }
            layoutParams = RelativeLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                addRule(RelativeLayout.ALIGN_PARENT_START)
                addRule(RelativeLayout.CENTER_VERTICAL)
            }
        }
        row.addView(titleView)

        val switchWidget: CompoundButton = runCatching {
            val slidingClass = classLoader.loadClass("miuix.slidingwidget.widget.SlidingSwitch")
            slidingClass.getConstructor(Context::class.java).newInstance(context) as CompoundButton
        }.getOrElse {
            Switch(context)
        }
        switchWidget.layoutParams = RelativeLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply {
            addRule(RelativeLayout.ALIGN_PARENT_END)
            addRule(RelativeLayout.CENTER_VERTICAL)
        }
        switchWidget.contentDescription = label
        suppressShadowSwitchCallback = true
        try {
            switchWidget.isChecked = checked
        } finally {
            suppressShadowSwitchCallback = false
        }
        switchWidget.setOnCheckedChangeListener { _, isChecked ->
            if (suppressShadowSwitchCallback) return@setOnCheckedChangeListener
            val updated = currentGlassSettings(appContext, prefs).copy(shadowStroke = isChecked)
            liveGlassSettings = updated
            LockscreenClockStrokeRenderer.setEnabled(isChecked)
            container.findViewWithTag<View>(INJECTED_SHADOW_STRENGTH_SLIDER_TAG)?.let { slider ->
                slider.visibility = if (isChecked) View.VISIBLE else View.GONE
                if (isChecked) {
                    shadowStrengthSeekBars[slider]?.let { sb ->
                        if (sb.progress != updated.shadowStrokeStrength) {
                            sb.progress = updated.shadowStrokeStrength
                        }
                    }
                }
            }
            refreshAllGlassClocks(updated.toOptics(), forceInvalidate = true)
            LockscreenClockStrokeRenderer.forceRefreshAll()
            persistBoolParam(appContext, KEY_LOCKSCREEN_CLOCK_SHADOW_STROKE_SYSTEM, isChecked)
        }
        row.addView(switchWidget)
        row.setOnClickListener { switchWidget.performClick() }

        container.addView(row)
        shadowSwitches[row] = switchWidget
        injectOrUpdateShadowStrengthSlider(filterView, container, row, checked, settings.shadowStrokeStrength, prefs)
    }

    private fun injectOrUpdateShadowStrengthSlider(
        filterView: ViewGroup,
        fontFilterContainer: LinearLayout,
        switchRow: View,
        visible: Boolean,
        currentStrength: Int,
        prefs: SharedPreferences,
    ) {
        var injected = fontFilterContainer.findViewWithTag<View>(INJECTED_SHADOW_STRENGTH_SLIDER_TAG)
        var injectedSeekBar = injected?.let { shadowStrengthSeekBars[it] }
        if (injected == null || injectedSeekBar == null) {
            injected?.let { fontFilterContainer.removeView(it) }
            val transparencySlider = readField(filterView, "transparencySlider") as? View
                ?: runCatching { filterView.javaClass.getMethod("getTransparencySlider").invoke(filterView) as? View }.getOrNull()
                ?: return
            val transparencySeekBar = readField(filterView, "seekBar") as? SeekBar
                ?: runCatching { filterView.javaClass.getMethod("getSeekBar").invoke(filterView) as? SeekBar }.getOrNull()
            val context = filterView.context
            val appContext = context.applicationContext ?: context
            val label = localizedShadowStrengthLabel(context)
            val pair = cloneTransparencySliderFromXml(context, transparencySlider, transparencySeekBar)
                ?: buildFallbackRefractionSlider(context, transparencySlider, transparencySeekBar)
                ?: return
            val (sliderContainer, titleView, seekBar) = pair
            sliderContainer.tag = INJECTED_SHADOW_STRENGTH_SLIDER_TAG
            sliderContainer.setOnClickListener {}
            titleView?.text = label
            seekBar.contentDescription = label
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                seekBar.min = 0
            }
            seekBar.max = 100
            seekBar.progress = currentStrength
            seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (!fromUser) return
                    val clamped = progress.coerceIn(0, 100)
                    val updated = currentGlassSettings(appContext, prefs).copy(shadowStrokeStrength = clamped)
                    liveGlassSettings = updated
                    LockscreenClockStrokeRenderer.setStrength(clamped)
                    schedulePersistGlassParam(
                        appContext,
                        KEY_LOCKSCREEN_CLOCK_SHADOW_STROKE_STRENGTH_SYSTEM,
                        clamped,
                    )
                }

                override fun onStartTrackingTouch(sb: SeekBar?) {}

                override fun onStopTrackingTouch(sb: SeekBar?) {
                    val clamped = (sb?.progress ?: return).coerceIn(0, 100)
                    val updated = currentGlassSettings(appContext, prefs).copy(shadowStrokeStrength = clamped)
                    liveGlassSettings = updated
                    LockscreenClockStrokeRenderer.setStrength(clamped)
                    pendingPersistRunnables.remove(KEY_LOCKSCREEN_CLOCK_SHADOW_STROKE_STRENGTH_SYSTEM)?.let {
                        mainHandler.removeCallbacks(it)
                    }
                    persistGlassParam(
                        appContext,
                        KEY_LOCKSCREEN_CLOCK_SHADOW_STROKE_STRENGTH_SYSTEM,
                        clamped,
                    )
                }
            })
            val insertIndex = fontFilterContainer.indexOfChild(switchRow)
                .let { if (it >= 0) it + 1 else fontFilterContainer.childCount }
            fontFilterContainer.addView(sliderContainer, insertIndex)
            injected = sliderContainer
            injectedSeekBar = seekBar
            shadowStrengthSeekBars[sliderContainer] = seekBar
        }
        injected.visibility = if (visible) View.VISIBLE else View.GONE
        if (visible && injectedSeekBar.progress != currentStrength) {
            injectedSeekBar.progress = currentStrength
        }
    }

    private fun persistBoolParam(appContext: Context, systemKey: String, enabled: Boolean) {
        if (writeLockscreenClockGlassBoolSystem(appContext, systemKey, enabled, allowRootFallback = false)) {
            return
        }
        bgExecutor.execute {
            writeLockscreenClockGlassBoolSystem(appContext, systemKey, enabled, allowRootFallback = true)
        }
    }

    private fun localizedShadowStrokeLabel(context: Context): String {
        val lang = context.resources.configuration.locales.get(0)?.language.orEmpty()
        val fallback = when {
            lang.equals("ja", ignoreCase = true) -> "シャドウを追加"
            lang.equals("zh", ignoreCase = true) -> "添加阴影"
            else -> "Add shadow"
        }
        return UnlockIslandRuntime.tr(context, "lockscreenClockShadowStrokeTitle", fallback)
    }

    private fun syncGlassSliders(filterView: ViewGroup?, prefs: SharedPreferences) {
        if (filterView == null) return
        ensureGlassOpticsObservers(filterView.context, prefs)
        val containerField = runCatching {
            filterView.javaClass.getDeclaredField("fontFilterContainer").apply { isAccessible = true }
        }.getOrNull() ?: return
        val fontFilterContainer = containerField.get(filterView) as? LinearLayout ?: return
        val transparencySlider = readField(filterView, "transparencySlider") as? View
            ?: runCatching { filterView.javaClass.getMethod("getTransparencySlider").invoke(filterView) as? View }.getOrNull()
            ?: return
        val transparencySeekBar = readField(filterView, "seekBar") as? SeekBar
            ?: runCatching { filterView.javaClass.getMethod("getSeekBar").invoke(filterView) as? SeekBar }.getOrNull()

        val settings = currentGlassSettings(filterView.context, prefs)
        val baseIndex = fontFilterContainer.indexOfChild(transparencySlider)
        for ((offset, kind) in GlassSliderKind.entries.withIndex()) {
            var injected = fontFilterContainer.findViewWithTag<View>(kind.tag)
            var injectedSeekBar = injected?.let { glassSeekBars[it]?.second }
            if (injected == null || injectedSeekBar == null) {
                injected?.let { fontFilterContainer.removeView(it) }
                val created = createGlassSlider(
                    kind = kind,
                    context = filterView.context,
                    transparencySlider = transparencySlider,
                    transparencySeekBar = transparencySeekBar,
                    prefs = prefs,
                ) ?: continue
                injected = created.first
                injectedSeekBar = created.second
                val insertIndex = if (baseIndex >= 0) {
                    (baseIndex + 1 + offset).coerceAtMost(fontFilterContainer.childCount)
                } else {
                    fontFilterContainer.childCount
                }
                fontFilterContainer.addView(injected, insertIndex)
                glassSeekBars[injected] = kind to injectedSeekBar
            }

            injected.visibility = transparencySlider.visibility
            if (injected.visibility == View.VISIBLE) {
                val target = kind.read(settings)
                if (injectedSeekBar.progress != target) {
                    injectedSeekBar.progress = target
                }
            }
        }
    }

    private fun createGlassSlider(
        kind: GlassSliderKind,
        context: Context,
        transparencySlider: View,
        transparencySeekBar: SeekBar?,
        prefs: SharedPreferences,
    ): Pair<View, SeekBar>? {
        val label = localizedGlassSliderLabel(context, kind)
        val cloned = cloneTransparencySliderFromXml(context, transparencySlider, transparencySeekBar)
        val pair = cloned ?: buildFallbackRefractionSlider(context, transparencySlider, transparencySeekBar)
            ?: return null
        val (container, titleView, seekBar) = pair

        container.tag = kind.tag
        container.setOnClickListener {}
        titleView?.text = label
        seekBar.contentDescription = label
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            seekBar.min = LOCKSCREEN_CLOCK_GLASS_REFRACTION_MIN
        }
        seekBar.max = LOCKSCREEN_CLOCK_GLASS_REFRACTION_MAX
        seekBar.progress = kind.read(currentGlassSettings(context, prefs))
        val appContext = context.applicationContext ?: context
        seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                val clamped = progress.coerceIn(
                    LOCKSCREEN_CLOCK_GLASS_REFRACTION_MIN,
                    LOCKSCREEN_CLOCK_GLASS_REFRACTION_MAX,
                )
                val updated = kind.apply(currentGlassSettings(appContext, prefs), clamped)
                liveGlassSettings = updated
                refreshAllGlassClocks(updated.toOptics())
                schedulePersistGlassParam(appContext, kind.systemKey, clamped)
            }

            override fun onStartTrackingTouch(sb: SeekBar?) {}

            override fun onStopTrackingTouch(sb: SeekBar?) {
                val clamped = (sb?.progress ?: return).coerceIn(
                    LOCKSCREEN_CLOCK_GLASS_REFRACTION_MIN,
                    LOCKSCREEN_CLOCK_GLASS_REFRACTION_MAX,
                )
                val updated = kind.apply(currentGlassSettings(appContext, prefs), clamped)
                liveGlassSettings = updated
                pendingPersistRunnables.remove(kind.systemKey)?.let { mainHandler.removeCallbacks(it) }
                persistGlassParam(appContext, kind.systemKey, clamped)
            }
        })
        return container to seekBar
    }

    private fun schedulePersistGlassParam(appContext: Context, systemKey: String, progress: Int) {
        pendingPersistRunnables.remove(systemKey)?.let { mainHandler.removeCallbacks(it) }
        val task = Runnable {
            pendingPersistRunnables.remove(systemKey)
            persistGlassParam(appContext, systemKey, progress)
        }
        pendingPersistRunnables[systemKey] = task
        mainHandler.postDelayed(task, REFRACTION_PERSIST_DEBOUNCE_MS)
    }

    private fun persistGlassParam(appContext: Context, systemKey: String, progress: Int) {
        if (writeLockscreenClockGlassIntSystem(appContext, systemKey, progress, allowRootFallback = false)) {
            return
        }
        bgExecutor.execute {
            writeLockscreenClockGlassIntSystem(appContext, systemKey, progress, allowRootFallback = true)
        }
    }

    private fun cloneTransparencySliderFromXml(
        context: Context,
        transparencySlider: View,
        transparencySeekBar: SeekBar?,
    ): Triple<View, TextView?, SeekBar>? = runCatching {
        if (transparencySlider.id == View.NO_ID) return null
        val res = context.resources
        val pkg = res.getResourcePackageName(transparencySlider.id)
        val layoutId = res.getIdentifier("kg_font_filter_view", "layout", pkg)
        if (layoutId == 0) return null
        val tempRoot = FrameLayout(context)
        LayoutInflater.from(context).inflate(layoutId, tempRoot, true)
        val clonedContainer = tempRoot.findViewById<ViewGroup>(transparencySlider.id) ?: return null
        val clonedSeekBar = transparencySeekBar?.id?.takeIf { it != View.NO_ID }
            ?.let { clonedContainer.findViewById<SeekBar>(it) }
            ?: findFirstSeekBar(clonedContainer)
            ?: return null
        val clonedTitle = findFirstTextView(clonedContainer)
        (clonedContainer.parent as? ViewGroup)?.removeView(clonedContainer)
        // Clear IDs so FontFilterView.findViewById never resolves to the injected slider.
        clonedContainer.id = View.NO_ID
        clonedTitle?.id = View.NO_ID
        clonedSeekBar.id = View.NO_ID
        Triple(clonedContainer as View, clonedTitle, clonedSeekBar)
    }.getOrNull()

    private fun buildFallbackRefractionSlider(
        context: Context,
        transparencySlider: View,
        transparencySeekBar: SeekBar?,
    ): Triple<View, TextView?, SeekBar>? = runCatching {
        val srcContainer = transparencySlider as? ViewGroup
        val srcTitle = srcContainer?.let(::findFirstTextView)
        val res = context.resources
        val theme = context.theme

        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val srcLp = transparencySlider.layoutParams as? LinearLayout.LayoutParams
            layoutParams = if (srcLp != null) {
                LinearLayout.LayoutParams(srcLp)
            } else {
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply {
                    topMargin = TypedValue.applyDimension(
                        TypedValue.COMPLEX_UNIT_DIP, 17f, res.displayMetrics,
                    ).toInt()
                }
            }
            setPaddingRelative(
                transparencySlider.paddingStart,
                transparencySlider.paddingTop,
                transparencySlider.paddingEnd,
                transparencySlider.paddingBottom,
            )
        }

        val titleView = TextView(context).apply {
            val srcLp = srcTitle?.layoutParams as? LinearLayout.LayoutParams
            layoutParams = if (srcLp != null) {
                LinearLayout.LayoutParams(srcLp)
            } else {
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                )
            }
            if (srcTitle != null) {
                setTextSize(TypedValue.COMPLEX_UNIT_PX, srcTitle.textSize)
                setTextColor(srcTitle.textColors)
                typeface = srcTitle.typeface
                gravity = srcTitle.gravity
                setPaddingRelative(
                    srcTitle.paddingStart,
                    srcTitle.paddingTop,
                    srcTitle.paddingEnd,
                    srcTitle.paddingBottom,
                )
            }
        }
        container.addView(titleView)

        val seekBar = createStyledFallbackSeekBar(context, transparencySeekBar, res, theme)
        container.addView(seekBar)
        Triple(container as View, titleView, seekBar)
    }.getOrNull()

    private fun createStyledFallbackSeekBar(
        context: Context,
        src: SeekBar?,
        res: android.content.res.Resources,
        theme: android.content.res.Resources.Theme?,
    ): SeekBar {
        val progressCopy = src?.progressDrawable?.constantState?.newDrawable(res, theme)?.mutate()
        val thumbCopy = src?.let { findThumbDrawable(it) }?.constantState?.newDrawable(res, theme)?.mutate()
        val instance: SeekBar = if (src != null && src.javaClass.name.startsWith("miuix.")) {
            runCatching {
                val sb = src.javaClass.getConstructor(Context::class.java).newInstance(context) as SeekBar
                // Clear miuix.SeekBar's mOvalDrawable (GradientDrawable) so setThumbScale won't cast a VectorDrawable thumb to LayerDrawable.
                for (field in sb.javaClass.declaredFields) {
                    if (!Drawable::class.java.isAssignableFrom(field.type)) continue
                    field.isAccessible = true
                    val value = runCatching { field.get(sb) as? Drawable }.getOrNull()
                    if (value is GradientDrawable && value !== progressCopy) {
                        runCatching { field.set(sb, null) }
                    }
                }
                sb
            }.getOrElse { SeekBar(context) }
        } else {
            SeekBar(context)
        }
        val srcLp = src?.layoutParams as? LinearLayout.LayoutParams
        instance.layoutParams = if (srcLp != null) {
            LinearLayout.LayoutParams(srcLp)
        } else {
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
        }
        if (src != null) {
            instance.setPaddingRelative(src.paddingStart, src.paddingTop, src.paddingEnd, src.paddingBottom)
            instance.thumbOffset = src.thumbOffset
            instance.splitTrack = src.splitTrack
        }
        if (progressCopy != null) {
            instance.progressDrawable = progressCopy
        }
        if (thumbCopy != null) {
            instance.thumb = thumbCopy
            if (instance.javaClass.name.startsWith("miuix.")) {
                // Keep miuix mThumbDrawable populated while preventing AbsSeekBar double-draw.
                instance.thumb = null
            }
        }
        return instance
    }

    private fun findThumbDrawable(seekBar: SeekBar): Drawable? {
        seekBar.thumb?.let { return it }
        val progress = seekBar.progressDrawable
        var cls: Class<*>? = seekBar.javaClass
        while (cls != null && cls != SeekBar::class.java) {
            for (field in cls.declaredFields) {
                if (!Drawable::class.java.isAssignableFrom(field.type)) continue
                field.isAccessible = true
                val drawable = runCatching { field.get(seekBar) as? Drawable }.getOrNull() ?: continue
                if (drawable !== progress && drawable.javaClass.name.contains("Vector")) {
                    return drawable
                }
            }
            cls = cls.superclass
        }
        cls = seekBar.javaClass
        while (cls != null && cls != SeekBar::class.java) {
            for (field in cls.declaredFields) {
                if (!Drawable::class.java.isAssignableFrom(field.type)) continue
                field.isAccessible = true
                val drawable = runCatching { field.get(seekBar) as? Drawable }.getOrNull() ?: continue
                if (drawable !== progress) return drawable
            }
            cls = cls.superclass
        }
        return null
    }

    private fun findFirstTextView(group: ViewGroup): TextView? {
        for (i in 0 until group.childCount) {
            val child = group.getChildAt(i)
            if (child is TextView) return child
            if (child is ViewGroup) findFirstTextView(child)?.let { return it }
        }
        return null
    }

    private fun findFirstSeekBar(group: ViewGroup): SeekBar? {
        for (i in 0 until group.childCount) {
            val child = group.getChildAt(i)
            if (child is SeekBar) return child
            if (child is ViewGroup) findFirstSeekBar(child)?.let { return it }
        }
        return null
    }

    private fun readField(target: Any, name: String): Any? = runCatching {
        target.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(target)
    }.getOrNull()

    private fun localizedGlassSliderLabel(context: Context, kind: GlassSliderKind): String {
        val lang = context.resources.configuration.locales.get(0)?.language.orEmpty()
        val fallback = when {
            lang.equals("ja", ignoreCase = true) -> kind.jaLabel
            lang.equals("zh", ignoreCase = true) -> kind.zhLabel
            else -> kind.enLabel
        }
        return UnlockIslandRuntime.tr(context, kind.titleKey, fallback)
    }

    // The doodle handler normally copies only foreground and decoration colors.
    private fun installDoodle(loader: ClassLoader, enabled: () -> Boolean) {
        val handler = loader.loadClass("$EDITOR.edit.color.handler.DoodleColorPickHandler")
        val data = loader.loadClass("$EDITOR.edit.color.ColorSelectBean")
        val doodle = loader.loadClass("$EDITOR.edit.doodleclock.DoodleTemplateView")
        val config = loader.loadClass("$EDITOR.data.bean.TemplateConfig")
        val clock = loader.loadClass("com.miui.clock.module.ClockBean")
        val getEffect = clock.getMethod("getClockEffect")
        val setEffect = clock.getMethod("setClockEffect", Integer.TYPE)
        val select = handler.declaredMethods.single {
            it.name in setOf("onColorSelected", "n7h") && it.parameterTypes.contentEquals(arrayOf(data))
        }
        val theme = select.name == "n7h"
        val getBean = handler.superclass.getDeclaredMethod(if (theme) "q" else "getClockBean").apply { isAccessible = true }
        val filterId = data.getMethod(if (theme) "s" else "getFontFilterId")
        val current = doodle.superclass.getDeclaredMethod("getCurrentClockBean").apply { isAccessible = true }
        val info = config.getMethod("getClockInfo")
        val savedEffect = info.returnType.getMethod("getClockEffect")
        fun sync(bean: Any, effect: Any?) {
            if (isClockGlass(effect) || isClockGlass(getEffect.invoke(bean))) setEffect.invoke(bean, effect)
        }
        bind(select) { chain ->
            if (enabled()) runCatching { sync(getBean.invoke(chain.thisObject), filterId.invoke(chain.getArg(0))) }
            chain.proceed()
        }
        val init = doodle.declaredMethods.single {
            it.name in setOf("initTemplateBean", "u", "bo") && it.parameterTypes.contentEquals(arrayOf(config))
        }
        bind(init) { chain ->
            if (enabled()) runCatching {
                sync(current.invoke(chain.thisObject), savedEffect.invoke(info.invoke(chain.getArg(0))))
            }
            chain.proceed()
        }
    }

    private fun part(name: String, action: () -> Unit) {
        runCatching(action).onFailure {
            HookModuleLogger.log(module, ModuleLog.WARN, "ClockGlass", "Cannot install $name", it)
        }
    }

    private fun bind(method: Executable, callback: (io.github.libxposed.api.XposedInterface.Chain) -> Any?) {
        if (method in installed) return
        method.isAccessible = true
        module.hookDeoptimized(method).setExceptionMode(ExceptionMode.PROTECTIVE)
            .setId("clock-glass-" + method.name).intercept { chain -> callback(chain) }
        installed.add(method)
    }
}

/** Build picker-local arrays. MIUI uses the visible title index to address both color rows. */
private class ClockFilterRows(loader: ClassLoader) {
    val filter = loader.loadClass("$EDITOR.data.preset.FontFilter")
    private val group = loader.loadClass("$EDITOR.data.preset.FilterGroup")
    private val color = loader.loadClass("$EDITOR.data.preset.FilterColor")
    private val theme = filter.methods.none { it.name == "getFilterGroups" }
    private val rows = filter.getMethod(if (theme) "s" else "getFilterGroups")
    private val targets = filter.getMethod(if (theme) "x2" else "getTargetTitleResId")
    private val mutable = filter.getMethod(if (theme) "ld6" else "getTargetMutable")
    private val different = filter.getMethod(if (theme) "p" else "getSupportDifferentColor")
    private val id = group.getMethod(if (theme) "s" else "getFilterId")
    private val supported = group.getMethod(if (theme) "x2" else "isSupport")
    private val colors = group.getMethod(if (theme) "y" else "getColorData")
    private val newFilter = filter.declaredConstructors.single { it.parameterCount == 3 }
    private val newGroup = group.declaredConstructors.single { it.parameterCount == 5 }
    private val copyColor = color.declaredMethods.single {
        Modifier.isStatic(it.modifiers) && it.returnType == color && it.parameterCount == 10
    }
    private val glassTitle = loader.loadClass("$EDITOR.R\$string")
        .getField(if (theme) "x0c" else "kg_font_filter_group_label_glass").getInt(null)
    private val defaultFilter = loader.loadClass("$EDITOR.data.preset.FontFilterKt")
        .getMethod(if (theme) "n5r1" else "getALL_IN_ONE_FONT_FILTER")

    private fun newGlassGroup(base: Any, effectId: Int, titleResId: Int): Any {
        val palette = colors.invoke(base) as Array<*>
        val copy = ReflectArray.newInstance(color, palette.size)
        for ((index, entry) in palette.withIndex()) {
            ReflectArray.set(copy, index, copyColor.invoke(null, entry, 0, 0, 0, 0, 0, false, false, 127, null))
        }
        return newGroup.newInstance(effectId, titleResId, copy, true, true)
    }

    fun expand(input: Any, unlockGlassLimit: Boolean, injectLiquidGlass: Boolean): Any? {
        val source = if ((rows.invoke(input) as Array<*>).isEmpty()) defaultFilter.invoke(null) else input
        val data = rows.invoke(source) as Array<*>
        if (data.isEmpty()) return null
        val byId = data.map { row -> (row as Array<*>).filterNotNull().associateBy { id.invoke(it) as Int } }
        val order = byId.first().filterValues { supported.invoke(it) == true }.keys.toMutableList()
        if (unlockGlassLimit && CLOCK_EFFECT_GLASS !in order) order.add(CLOCK_EFFECT_GLASS)
        val glassIndex = order.indexOf(CLOCK_EFFECT_GLASS)
        if (injectLiquidGlass && glassIndex >= 0 && CLOCK_EFFECT_LIQUID_GLASS !in order) {
            order.add(glassIndex + 1, CLOCK_EFFECT_LIQUID_GLASS)
        }
        val result = ReflectArray.newInstance(group, data.size, order.size)
        for ((index, row) in byId.withIndex()) {
            val base = row[CLOCK_EFFECT_GLASS] ?: row[1] ?: row[0] ?: return null
            for ((column, effect) in order.withIndex()) {
                val entry = row[effect] ?: when (effect) {
                    CLOCK_EFFECT_GLASS -> newGlassGroup(base, CLOCK_EFFECT_GLASS, glassTitle)
                    CLOCK_EFFECT_LIQUID_GLASS -> newGlassGroup(base, CLOCK_EFFECT_LIQUID_GLASS, LIQUID_GLASS_TITLE_RES_ID)
                    else -> return null
                }
                ReflectArray.set(ReflectArray.get(result, index), column, entry)
            }
        }
        val expanded = newFilter.newInstance(targets.invoke(source), result, different.invoke(source))
        val flags = mutable.invoke(source) as Array<*>
        System.arraycopy(flags, 0, mutable.invoke(expanded), 0, flags.size)
        return expanded
    }
}
