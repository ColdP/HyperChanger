// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 btm_m
package btm.m.os4.systemuihook

import android.content.Context
import android.content.SharedPreferences
import android.content.res.Configuration
import android.database.ContentObserver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.view.Gravity
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.UserHandle
import android.provider.Settings
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.CompoundButton
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.RelativeLayout
import android.widget.SeekBar
import android.widget.TextView
import btm.m.os4.systemuihook.ModuleLog as Log
import io.github.libxposed.api.XposedInterface.ExceptionMode
import org.json.JSONObject
import java.io.File
import java.lang.ref.WeakReference
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.util.Collections
import java.util.Locale
import java.util.WeakHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Owns:
 * 1. Injecting imported custom fonts directly into AOD Lockscreen Clock Editor's font selector lists
 *    (AllInOneFontEditor + FontEditor) and resolving styleId >= 10000 in AOD & SystemUI without
 *    overwriting built-in OEM fonts.
 * 2. Samsung-style per-glyph lockscreen clock contour avoidance (SystemUI + AOD editor live preview)
 *    with strict adherence to the user's dragged clock box length, pixel-aligned editor/lockscreen
 *    mapping, calibrated per-font HGHT shortening, and bidirectional Depth Effect conflict handling.
 * 3. Native SlidingSwitch rows injected into AOD Clock Editor's Font Tab (FontFilterView):
 *    - 时钟避让 (Clock Avoidance)
 *    - 解除时钟水平移动限制 (Unlock Horizontal Clock Move)
 */
internal class LockscreenClockCustomHooks(
    private val module: HyperSystemUiModule,
    private val logTag: String,
) {
    private val bgExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "hc-clock-contour").apply { isDaemon = true }
    }
    private val mainHandler = Handler(Looper.getMainLooper())

    // --- Hook installation guards ---
    private val systemUiInstalled = AtomicBoolean(false)
    private val aodInstalled = AtomicBoolean(false)
    private val themeManagerInstalled = AtomicBoolean(false)
    private val hookedAdapterClasses = Collections.synchronizedSet(HashSet<String>())

    // --- Custom font catalog & typeface cache (keyed by styleId >= 10000) ---
    private val fontCacheLock = Any()
    private var cachedCatalogVersion: Long = -1L
    private var cachedCatalogEntries: List<RemoteClockFontEntry> = emptyList()
    private var cachedEntryByStyleId: Map<Int, RemoteClockFontEntry> = emptyMap()
    private val cachedTypefaceByStyleId = HashMap<Int, Pair<Typeface, FontVariableAxesInfo?>>()
    private val cachedThumbByKey = HashMap<String, Bitmap>()

    // --- SystemUI contour & depth state ---
    @Volatile private var sysUiContour: SubjectContourProfile? = null
    @Volatile private var sysUiCropPathLoaded: String = ""
    @Volatile private var sysUiCropMtimeLoaded: Long = -1L
    @Volatile private var sysUiDepthInteractorRef: WeakReference<Any>? = null
    @Volatile private var sysUiObserverRegistered = false
    @Volatile private var sysUiContextRef: WeakReference<Context>? = null
    @Volatile private var cachedTemplateJson: String? = null
    @Volatile private var cachedTemplateExtraFlag: Int = 0
    private val activeSystemUiTimeViews = Collections.newSetFromMap(WeakHashMap<View, Boolean>())

    // --- Preference listener state ---
    @Volatile private var prefListenerRegistered = false
    private var prefChangeListener: SharedPreferences.OnSharedPreferenceChangeListener? = null

    // --- Per-wallpaper ClockStyleInfo extraFlag cache ---
    private val clockStyleInfoExtraFlags = Collections.synchronizedMap(WeakHashMap<Any, Int>())

    // --- Baseline OEM margins & container heights for Date, Signature & MiGlass tilt avoidance ---
    private data class BaseDateSigMargins(
        val baseRect: Rect,
        val dateTopMargin: Int?,
        val sigTopMargin: Int?,
        val blurContainerHeight: Int?,
        val animContainerHeight: Int?,
    )
    private val baseDateSigMargins = Collections.synchronizedMap(WeakHashMap<View, BaseDateSigMargins>())
    private val pendingDateSigUpdates = Collections.synchronizedSet(Collections.newSetFromMap(WeakHashMap<View, Boolean>()))

    // --- AOD editor contour, depth, tilt & switch state ---
    @Volatile private var aodActiveEditorRef: WeakReference<View>? = null
    @Volatile private var aodCachedSubjectBitmapRef: WeakReference<Bitmap>? = null
    @Volatile private var aodCachedContour: SubjectContourProfile? = null
    @Volatile private var aodCachedContourKey: Long = 0L
    @Volatile private var aodSuppressSwitchCallback = false
    @Volatile private var aodAutoDisablingDepth = false
    private val aodAvoidSwitches = Collections.synchronizedMap(WeakHashMap<View, CompoundButton>())
    private val aodTiltSwitches = Collections.synchronizedMap(WeakHashMap<View, CompoundButton>())
    private val aodHorizontalSwitches = Collections.synchronizedMap(WeakHashMap<View, CompoundButton>())
    private val aodComponentRowFollowSwitches = Collections.synchronizedMap(WeakHashMap<View, CompoundButton>())
    private val aodFullAodKeepTiltSwitches = Collections.synchronizedMap(WeakHashMap<View, CompoundButton>())
    @Volatile private var aodSettingsRootRef: java.lang.ref.WeakReference<View>? = null
    @Volatile private var sPreferences: SharedPreferences? = null
    private val activeClockRoots = Collections.synchronizedMap(WeakHashMap<View, Boolean>())
    private var lastFollowLogAt = 0L

    init {
        registerExtraFlagProvider { view -> resolveTimeViewExtraFlag(view, false) }
        registerFullAodKeepTiltReader {
            isFullAodKeepTiltEnabled()
        }
        registerFullAodKeepTiltWriter { enabled ->
            val ctx = aodSettingsRootRef?.get()?.context
                ?: synchronized(activeClockRoots) { activeClockRoots.keys.firstOrNull()?.context }
            if (ctx != null) {
                setFullAodKeepTiltState(ctx, enabled)
                writeFullAodKeepTiltToTemplate(ctx, enabled)
            } else {
                sFullAodKeepTiltCached = enabled
            }
        }
        registerComponentRowMatrixSync { base -> syncComponentRowMatrix(base) }
        registerClockRootsInvalidator {
            synchronized(activeClockRoots) {
                activeClockRoots.keys.forEach { root ->
                    runCatching {
                        syncComponentRowMatrix(root)
                        root.postInvalidate()
                    }
                }
            }
        }
    }

    /** 按当前 sTiltRecovery 同步日期/签名容器矩阵；setClockViewRect 与动画每帧都会调用。 */
    private fun syncComponentRowMatrix(base: View) {
        val rect = runCatching {
            findField(base.javaClass, "mClockViewRect")?.get(base) as? Rect
        }.getOrNull() ?: return
        val followRows = listOfNotNull(
            runCatching { findField(base.javaClass, "mTextArea")?.get(base) as? View }.getOrNull(),
            runCatching { findField(base.javaClass, "mSignatureTextContainer")?.get(base) as? View }.getOrNull(),
        )
        if (followRows.isEmpty()) return
        val flag = resolveTimeViewExtraFlag(base, false)
        val info = runCatching {
            findField(base.javaClass, "mClockStyleInfo")?.get(base)
        }.getOrNull()
        val displayType = info?.let { runCatching {
            findField(it.javaClass, "displayType")?.getInt(it)
        }.getOrNull() } ?: 0
        val aodInfo = runCatching {
            val cls = base.javaClass.classLoader!!
                .loadClass("com.miui.clock.module.ClockStyleInfo")
            val aod = cls.getMethod("isAODType", Int::class.javaPrimitiveType)
                .invoke(null, displayType) as? Boolean == true
            val fullAod = cls.getMethod("isFullAODType", Int::class.javaPrimitiveType)
                .invoke(null, displayType) as? Boolean == true
            Triple(aod, fullAod, flag)
        }.getOrNull()
        val inAodPreview = base.context?.packageName == "com.miui.aod"
        val forceFlatAod = if (inAodPreview) {
            !isFullAodKeepTiltEnabled()
        } else aodInfo?.let { (aod, fullAod, _) ->
            aod && !(fullAod && isFullAodKeepTiltEnabled())
        } == true
        val follow = LockscreenClockExtraFlags.isComponentRowFollowTilt(flag)
        val rec = if (forceFlatAod) 0f else sTiltRecovery
        val tiltModuleOn = rec > 0f && isClockTilt3dModuleEnabled(sPreferences)
        val tilt3d = if (tiltModuleOn && LockscreenClockExtraFlags.isTilt3dEnabled(flag))
            LockscreenClockExtraFlags.readTiltParams(flag) else null
        val effective = if (!forceFlatAod && follow && rec > 0f && tilt3d != null)
            (if (rec >= 0.999f) tilt3d else ClockTilt3dParams(
                yawIndex = ClockTilt3dParams.CENTER_YAW_INDEX +
                    ((tilt3d.yawIndex - ClockTilt3dParams.CENTER_YAW_INDEX) * rec).roundToInt(),
                slopeIndex = ClockTilt3dParams.CENTER_SLOPE_INDEX +
                    ((tilt3d.slopeIndex - ClockTilt3dParams.CENTER_SLOPE_INDEX) * rec).roundToInt(),
                depthIndex = (tilt3d.depthIndex * rec).roundToInt(),
            ).normalized()) else null
        if (effective != null) {
            val canvasW = base.width.takeIf { it > 0 }?.toFloat()
                ?: base.resources.displayMetrics.widthPixels.toFloat().coerceAtLeast(1f)
            for (row in followRows) {
                LockscreenClockTiltRenderer.applyComponentRowTilt(
                    row, RectF(rect), canvasW, effective,
                )
            }
        } else {
            for (row in followRows) {
                LockscreenClockTiltRenderer.clearComponentRowTilt(row)
            }
        }
    }
    private val activeAodTimeViews = Collections.newSetFromMap(WeakHashMap<View, Boolean>())
    private val editorFontMap = Collections.synchronizedMap(WeakHashMap<Any, List<RemoteClockFontEntry>>())
    private val editorBaseCountMap = Collections.synchronizedMap(WeakHashMap<Any, Int>())
    private val adapterToEditorMap = Collections.synchronizedMap(WeakHashMap<Any, Any>())
    @Volatile private var paintVariationOverrideMethodResolved = false
    @Volatile private var paintVariationOverrideMethod: Method? = null
    private val reenteringCustomRectLayout = ThreadLocal<Boolean>()
    private val customTimeViewScaleY = Collections.synchronizedMap(WeakHashMap<View, Float>())
    private var themeManagerClockClassLoader: ClassLoader? = null

    // --- Public entry points ---

    fun installSystemUi(classLoader: ClassLoader, preferences: SharedPreferences) {
        if (!ModuleSafetyRuntime.allows(SafetySection.LOCKSCREEN)) return
        sPreferences = preferences
        if (!systemUiInstalled.compareAndSet(false, true)) return
        ensurePreferenceListenerRegistered(preferences)
        installPerWallpaperExtraFlagHooks(classLoader, preferences, "systemui", isEditor = false)
        installFontResolutionHooks(classLoader, preferences, "systemui")
        installTimeViewAvoidanceHook(classLoader, preferences, isEditor = false)
        installSystemUiDepthConflictHooks(classLoader, preferences)
        HookModuleLogger.log(module, Log.INFO, logTag, "Installed SystemUI clock avoidance, 3D tilt & custom font hooks")
    }

    fun installAod(classLoader: ClassLoader, preferences: SharedPreferences) {
        if (!ModuleSafetyRuntime.allows(SafetySection.LOCKSCREEN)) return
        sPreferences = preferences
        if (!aodInstalled.compareAndSet(false, true)) return
        ensurePreferenceListenerRegistered(preferences)
        installPerWallpaperExtraFlagHooks(classLoader, preferences, "aod", isEditor = true)
        installFontResolutionHooks(classLoader, preferences, "aod")
        installAodFontSelectorInjectionHooks(classLoader, preferences)
        installTimeViewAvoidanceHook(classLoader, preferences, isEditor = true)
        installAodFontTabSwitchHooks(classLoader, preferences, "aod")
        installEditorTrackingHooks(classLoader, preferences, "aod")
        installAodDepthConflictAndApplyHooks(classLoader, preferences)
        installFullAodKeepTiltSettingsRow(classLoader, module)
        HookModuleLogger.log(module, Log.INFO, logTag, "Installed AOD clock avoidance, 3D tilt & custom font hooks")
    }

    fun installThemeManager(classLoader: ClassLoader, preferences: SharedPreferences) {
        if (!ModuleSafetyRuntime.allows(SafetySection.LOCKSCREEN)) return
        if (!themeManagerInstalled.compareAndSet(false, true)) return
        val base = runCatching { classLoader.loadClass("com.miui.clock.allInOne.AllInOneBase") }.getOrNull()
        if (base?.declaredMethods?.any {
                it.name == "wlev" && it.parameterTypes.contentEquals(arrayOf(Int::class.javaPrimitiveType))
            } == true
        ) {
            themeManagerClockClassLoader = base.classLoader
        }
        ensurePreferenceListenerRegistered(preferences)
        installPerWallpaperExtraFlagHooks(classLoader, preferences, "thememanager", isEditor = true)
        installFontResolutionHooks(classLoader, preferences, "thememanager")
        installTimeViewAvoidanceHook(classLoader, preferences, isEditor = true, renderOnly = true)
        installAodFontSelectorInjectionHooks(classLoader, preferences)
        installAodFontTabSwitchHooks(classLoader, preferences, "thememanager")
        installEditorTrackingHooks(classLoader, preferences, "thememanager")
    }

    private fun ensurePreferenceListenerRegistered(preferences: SharedPreferences) {
        if (prefListenerRegistered) return
        synchronized(this) {
            if (prefListenerRegistered) return
            val watchedKeys = setOf(
                KEY_LOCKSCREEN_CLOCK_AVOIDANCE_ENABLED,
                KEY_LOCKSCREEN_CLOCK_TILT_3D_ENABLED,
            )
            val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
                if (key !in watchedKeys) return@OnSharedPreferenceChangeListener
                mainHandler.post {
                    invalidateTrackedTimeViews(activeSystemUiTimeViews)
                    invalidateTrackedTimeViews(activeAodTimeViews)
                    val ctx = sysUiContextRef?.get()
                    val interactor = sysUiDepthInteractorRef?.get()
                    if (key == KEY_LOCKSCREEN_CLOCK_AVOIDANCE_ENABLED && ctx != null && interactor != null) {
                        if (isClockAvoidanceModuleEnabled(preferences) && isSystemUiCurrentWallpaperAvoidanceEnabled(ctx)) {
                            suppressSystemUiDepthForeground(interactor)
                            scheduleSystemUiContourReload(ctx, force = true)
                        } else {
                            restoreSystemUiDepthForeground(interactor)
                        }
                    }
                }
            }
            prefChangeListener = listener
            runCatching {
                preferences.registerOnSharedPreferenceChangeListener(listener)
                prefListenerRegistered = true
            }
        }
    }

    // =========================================================================
    // 0. Per-Wallpaper ClockInfo.extraFlag Persistence Hooks
    // =========================================================================

    private fun installPerWallpaperExtraFlagHooks(
        classLoader: ClassLoader,
        preferences: SharedPreferences,
        scope: String,
        isEditor: Boolean,
    ) {
        // 1. All processes: capture ClockBean.extraFlag into WeakHashMap keyed by ClockStyleInfo
        runCatching {
            val styleInfoClass = classLoader.loadClass("com.miui.clock.module.ClockStyleInfo")
            val beanClass = classLoader.loadClass("com.miui.clock.module.ClockBean")
            val ctor = styleInfoClass.getDeclaredConstructor(beanClass, Int::class.javaPrimitiveType!!)
                .apply { isAccessible = true }
            module.hookDeoptimized(ctor)
                .setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("lockscreen-clock-extraflag-styleinfo:$scope")
                .intercept { chain ->
                    val result = chain.proceed()
                    val bean = chain.getArg(0)
                    if (bean != null) {
                        val flag = invokeGetExtraFlag(bean)
                        clockStyleInfoExtraFlags[chain.thisObject] = flag
                    }
                    result
                }
        }.onFailure { err ->
            HookModuleLogger.log(module, Log.DEBUG, logTag, "ClockStyleInfo extraFlag ctor hook skipped ($scope)", err)
        }

        if (!isEditor) return

        // 2. Editor: copy ClockInfo.extraFlag -> ClockBean(s) during BaseClockView.initTemplateBean / u
        runCatching {
            val baseClockClass = classLoader.loadClass("com.miui.keyguard.editor.edit.base.BaseClockView")
            baseClockClass.declaredMethods
                .filter {
                    (it.name == "initTemplateBean" || it.name == "u") &&
                        it.parameterCount == 1 &&
                        it.parameterTypes[0].name.endsWith("TemplateConfig")
                }
                .forEachIndexed { idx, method ->
                    method.isAccessible = true
                    module.hookDeoptimized(method)
                        .setExceptionMode(ExceptionMode.PROTECTIVE)
                        .setId("lockscreen-clock-extraflag-init:$scope:${method.name}:$idx")
                        .intercept { chain ->
                            val clockView = chain.thisObject
                            val templateConfig = chain.getArg(0)
                            val flag = readExtraFlagFromTemplateConfig(templateConfig)
                            if (flag != null) {
                                applyExtraFlagToClockViewBeans(clockView, flag)
                            }
                            val result = chain.proceed()
                            if (flag != null) {
                                applyExtraFlagToClockViewBeans(clockView, flag)
                            }
                            result
                        }
                }
        }.onFailure { err ->
            HookModuleLogger.log(module, Log.DEBUG, logTag, "BaseClockView extraFlag init hook skipped ($scope)", err)
        }

        // 3. Editor: copy ClockBean.extraFlag -> ClockInfo during applyTemplateInfo / fn3e
        listOf(
            "com.miui.keyguard.editor.edit.base.BaseClockView",
            "com.miui.keyguard.editor.edit.allinone.AllInOneTemplateView",
        ).forEach { className ->
            runCatching {
                val cls = classLoader.loadClass(className)
                cls.declaredMethods
                    .filter {
                        (it.name == "applyTemplateInfo" || it.name == "fn3e") &&
                            it.parameterCount == 1 &&
                            it.parameterTypes[0].name.endsWith("TemplateConfig")
                    }
                    .forEachIndexed { idx, method ->
                        method.isAccessible = true
                        module.hookDeoptimized(method)
                            .setExceptionMode(ExceptionMode.PROTECTIVE)
                            .setId("lockscreen-clock-extraflag-apply:$scope:${cls.simpleName}:${method.name}:$idx")
                            .intercept { chain ->
                                val result = chain.proceed()
                                val clockView = chain.thisObject
                                val templateConfig = chain.getArg(0)
                                val currentBean = invokeNoArg(clockView, "getCurrentClockBean")
                                val clockInfo = invokeNoArg(templateConfig, "getClockInfo")
                                if (currentBean != null && clockInfo != null) {
                                    invokeSetExtraFlag(clockInfo, invokeGetExtraFlag(currentBean))
                                }
                                result
                            }
                    }
            }.onFailure { err ->
                HookModuleLogger.log(module, Log.DEBUG, logTag, "$className extraFlag apply hook skipped ($scope)", err)
            }
        }

        // 4. AOD: preserve extraFlag in AllInOneTemplateConfig.copyExtendedInfoToClockBean(ClockBean, ClockInfo)
        runCatching {
            val cfgClass = classLoader.loadClass("com.miui.aod.template.data.template.classicclock.AllInOneTemplateConfig")
            cfgClass.declaredMethods
                .firstOrNull { it.name == "copyExtendedInfoToClockBean" && it.parameterCount == 2 }
                ?.apply { isAccessible = true }
                ?.let { method ->
                    module.hookDeoptimized(method)
                        .setExceptionMode(ExceptionMode.PROTECTIVE)
                        .setId("lockscreen-clock-extraflag-copy-ext:$scope")
                        .intercept { chain ->
                            val result = chain.proceed()
                            val bean = chain.getArg(0)
                            val info = chain.getArg(1)
                            if (bean != null && info != null) {
                                invokeSetExtraFlag(bean, invokeGetExtraFlag(info))
                            }
                            result
                        }
                }
        }.onFailure { err ->
            HookModuleLogger.log(module, Log.DEBUG, logTag, "AllInOneTemplateConfig extraFlag hook skipped ($scope)", err)
        }

        // 5. Preserve extraFlag across OTA migrations in CommonConfig$Companion
        runCatching {
            val companionClass = classLoader.loadClass("com.miui.keyguard.editor.data.bean.CommonConfig\$Companion")
            companionClass.declaredMethods
                .firstOrNull { it.name == "buildClockBeanFromClockInfo" && it.parameterCount == 1 }
                ?.apply { isAccessible = true }
                ?.let { method ->
                    module.hookDeoptimized(method)
                        .setExceptionMode(ExceptionMode.PROTECTIVE)
                        .setId("lockscreen-clock-extraflag-ota-build:$scope")
                        .intercept { chain ->
                            val result = chain.proceed()
                            val info = chain.getArg(0)
                            if (result != null && info != null) {
                                invokeSetExtraFlag(result, invokeGetExtraFlag(info))
                            }
                            result
                        }
                }
            companionClass.declaredMethods
                .firstOrNull { it.name == "applyClockBeanToClockInfo" && it.parameterCount == 2 }
                ?.apply { isAccessible = true }
                ?.let { method ->
                    module.hookDeoptimized(method)
                        .setExceptionMode(ExceptionMode.PROTECTIVE)
                        .setId("lockscreen-clock-extraflag-ota-apply:$scope")
                        .intercept { chain ->
                            val result = chain.proceed()
                            val bean = chain.getArg(0)
                            val info = chain.getArg(1)
                            if (bean != null && info != null) {
                                invokeSetExtraFlag(info, invokeGetExtraFlag(bean))
                            }
                            result
                        }
                }
        }.onFailure { err ->
            HookModuleLogger.log(module, Log.DEBUG, logTag, "CommonConfig OTA extraFlag hook skipped ($scope)", err)
        }
    }

    // =========================================================================
    // 1. Custom Clock Font Remote Catalog & Typeface Resolution (by styleId)
    // =========================================================================

    private fun loadRemoteCatalog(preferences: SharedPreferences): List<RemoteClockFontEntry> {
        val version = preferences.getLong(KEY_LOCKSCREEN_CLOCK_CUSTOM_FONT_VERSION, 0L)
        synchronized(fontCacheLock) {
            if (cachedCatalogVersion == version && version > 0L) {
                return cachedCatalogEntries
            }
        }
        val entries = runCatching {
            module.openRemoteFile(LOCKSCREEN_CLOCK_FONT_REMOTE_INDEX).use { pfd ->
                ParcelFileDescriptor.AutoCloseInputStream(pfd).use { input ->
                    decodeLockscreenClockFontCatalog(input.readBytes())
                }
            }
        }.getOrDefault(emptyList())

        synchronized(fontCacheLock) {
            if (cachedCatalogVersion != version) {
                cachedTypefaceByStyleId.clear()
                cachedThumbByKey.clear()
            }
            cachedCatalogVersion = version
            cachedCatalogEntries = entries
            cachedEntryByStyleId = entries.associateBy { it.styleId }
        }
        return entries
    }

    private fun resolveCustomFontByStyleId(
        styleId: Int,
        preferences: SharedPreferences,
    ): Pair<Typeface, FontVariableAxesInfo?>? {
        if (styleId < LOCKSCREEN_CLOCK_FONT_STYLE_ID_BASE) return null
        loadRemoteCatalog(preferences)
        val entry = synchronized(fontCacheLock) {
            cachedTypefaceByStyleId[styleId]?.let { return it }
            cachedEntryByStyleId[styleId]
        } ?: return null

        val loaded = runCatching {
            val remoteName = lockscreenClockFontRemoteFile(entry.fileId)
            var rawBytes: ByteArray? = null
            module.openRemoteFile(remoteName).use { pfd ->
                rawBytes = ParcelFileDescriptor.AutoCloseInputStream(
                    ParcelFileDescriptor.dup(pfd.fileDescriptor),
                ).use { it.readBytes() }
            }
            val bytes = rawBytes ?: return@runCatching null
            val axes = runCatching { ClockFontParser.inspect(bytes) }.getOrNull()
            val tf = module.openRemoteFile(remoteName).use { pfd ->
                ClockFontParser.buildTypefaceFromPfd(pfd)
            } ?: return@runCatching null
            tf to axes
        }.onFailure { err ->
            HookModuleLogger.log(module, Log.WARN, logTag, "Failed loading custom font styleId=$styleId", err)
        }.getOrNull() ?: return null

        synchronized(fontCacheLock) {
            cachedTypefaceByStyleId[styleId] = loaded
        }
        return loaded
    }

    /**
     * Resolves custom fonts ONLY when fontStyle >= 10000 so built-in OEM fonts (21..26) stay untouched,
     * and applies ink-bounds-based layout for third-party fonts that do not follow HyperOS's bespoke
     * 3-axis (wght / wdth 10..100 / HGHT 10..100) font_set.xml specification.
     */
    private fun installFontResolutionHooks(
        classLoader: ClassLoader,
        preferences: SharedPreferences,
        scope: String,
    ) {

        // 1. AOD's AllInOneBase.updateFontType(int)
        runCatching {
            val allInOneClass = classLoader.loadClass("com.miui.clock.allInOne.AllInOneBase")
            findClockMethod(allInOneClass, "updateFontType", Int::class.javaPrimitiveType!!)
                ?.let { method ->
                    module.hookDeoptimized(method)
                        .setExceptionMode(ExceptionMode.PROTECTIVE)
                        .setId("lockscreen-clock-font-update-type:$scope")
                        .intercept { chain ->
                            val base = chain.thisObject
                            val styleId = chain.getArg(0) as? Int ?: return@intercept chain.proceed()
                            if (styleId < LOCKSCREEN_CLOCK_FONT_STYLE_ID_BASE) {
                                val wasCustom = readAllInOneCurrentFontStyle(base) >= LOCKSCREEN_CLOCK_FONT_STYLE_ID_BASE
                                val result = chain.proceed()
                                if (wasCustom) {
                                    restoreBuiltInAllInOneAfterCustomFont(base)
                                }
                                return@intercept result
                            }
                            val custom = resolveCustomFontByStyleId(styleId, preferences)
                                ?: return@intercept chain.proceed()
                            applyTypefaceToAllInOneBase(base, custom.first, custom.second, styleId)
                            relayoutAllInOneForCustomFontIfReady(base, custom.first, custom.second, styleId)
                            null
                        }
                }

            // 2. SystemUI & AOD AllInOneBase.setClockStyleInfo(ClockStyleInfo) — SystemUI inlines the font switch here
            allInOneClass.declaredMethods
                .filter { it.name == "setClockStyleInfo" && it.parameterCount == 1 }
                .forEachIndexed { idx, method ->
                    method.isAccessible = true
                    module.hookDeoptimized(method)
                        .setExceptionMode(ExceptionMode.PROTECTIVE)
                        .setId("lockscreen-clock-font-style-info:$scope:$idx")
                        .intercept { chain ->
                            val base = chain.thisObject
                            val wasCustom = readAllInOneCurrentFontStyle(base) >= LOCKSCREEN_CLOCK_FONT_STYLE_ID_BASE
                            val result = chain.proceed()
                            val styleId = readAllInOneInfoFontStyle(base)
                            if (styleId >= LOCKSCREEN_CLOCK_FONT_STYLE_ID_BASE) {
                                resolveCustomFontByStyleId(styleId, preferences)?.let { custom ->
                                    applyTypefaceToAllInOneBase(base, custom.first, custom.second, styleId)
                                    relayoutAllInOneForCustomFontIfReady(base, custom.first, custom.second, styleId)
                                }
                            } else if (wasCustom && scope == "systemui") {
                                restoreBuiltInAllInOneAfterCustomFont(base)
                            }
                            result
                        }
                }

            // 3. SystemUI & AOD AllInOneBase.setClockViewRect(Rect) — adapt non-HyperOS custom fonts cleanly
            allInOneClass.declaredMethods
                .firstOrNull { it.name == "setClockViewRect" && it.parameterCount == 1 && it.parameterTypes[0] == Rect::class.java }
                ?.apply { isAccessible = true }
                ?.let { method ->
                    module.hookDeoptimized(method)
                        .setExceptionMode(ExceptionMode.PROTECTIVE)
                        .setId("lockscreen-clock-font-rect-layout:$scope")
                        .intercept { chain ->
                            val result = chain.proceed()
                            if (reenteringCustomRectLayout.get() == true) {
                                return@intercept result
                            }
                            val base = chain.thisObject
                            val styleId = readAllInOneInfoFontStyle(base).takeIf { it >= LOCKSCREEN_CLOCK_FONT_STYLE_ID_BASE }
                                ?: readAllInOneCurrentFontStyle(base)
                            if (styleId >= LOCKSCREEN_CLOCK_FONT_STYLE_ID_BASE) {
                                val custom = resolveCustomFontByStyleId(styleId, preferences)
                                if (custom != null) {
                                    applyTypefaceToAllInOneBase(base, custom.first, custom.second, styleId)
                                    if (!isHyperOsStandardClockFont(custom.second)) {
                                        val rect = (runCatching {
                                            findField(base.javaClass, "mClockViewRect")?.get(base) as? Rect
                                        }.getOrNull() ?: chain.getArg(0) as? Rect)
                                        if (rect != null && rect.width() > 0 && rect.height() > 0) {
                                            layoutNonHyperCustomFontInAllInOne(
                                                base = base,
                                                rect = rect,
                                                typeface = custom.first,
                                                axes = custom.second,
                                                styleId = styleId,
                                            )
                                        }
                                    }
                                }
                            }
                            if (base is View) {
                                val rect = runCatching {
                                    findField(base.javaClass, "mClockViewRect")?.get(base) as? Rect
                                }.getOrNull() ?: (chain.getArg(0) as? Rect)
                                if (rect != null && rect.width() > 0 && rect.height() > 0) {
                                    captureBaselineDateSigMargins(base, rect)
                                    val tiltParams = resolveAllInOneTiltParams(base, preferences, isEditor = scope != "systemui")
                                    if (tiltParams != null) {
                                        val canvasW = base.width.takeIf { it > 0 }?.toFloat()
                                            ?: base.resources.displayMetrics.widthPixels.toFloat().coerceAtLeast(1f)
                                        val baseRectF = RectF(rect)
                                        val projected = LockscreenClockTiltRenderer.computeProjectedClockBounds(
                                            clockRect = baseRectF,
                                            canvasW = canvasW,
                                            params = tiltParams,
                                            density = base.resources.displayMetrics.density,
                                        )
                                        LockscreenClockTiltRenderer.recordTiltedClockBounds(base, projected)
                                        applyDateAndSignatureTiltAvoidance(base, baseRectF, projected, postToHandler = false)
                                    } else {
                                        LockscreenClockTiltRenderer.clearClockBounds(base)
                                    }

                                    // 组件行/签名行跟随 3D：OEM 在 setClockViewRect 内调用
                                    // updateTextAreaAndSignaturePosition，所以 proceed() 之后
                                    // mTextArea / mSignatureTextContainer 的最终位置已确定，直接同步矩阵。
                                    activeClockRoots[base] = java.lang.Boolean.TRUE
                                    val dateRow = runCatching {
                                        findField(base.javaClass, "mTextArea")?.get(base) as? View
                                    }.getOrNull()
                                    val sigRow = runCatching {
                                        findField(base.javaClass, "mSignatureTextContainer")?.get(base) as? View
                                    }.getOrNull()
                                    syncComponentRowMatrix(base)
                                }
                            }
                            result
                        }
                }

            // 3.6 (已合并进 setClockViewRect，OEM 在其中调用 updateTextAreaAndSignaturePosition)：
            // OEM 算完 mTextArea 最终位置后同步组件行 3D 矩阵；AOD 终态强制清掉，
            // 使组件行在亮屏跟随时钟形变、息屏/AOD 摆正，且不会闪一帧错位。
            allInOneClass.declaredMethods
                .filter { it.name == "updateTextAreaAndSignaturePosition" && it.parameterCount == 1 }
                .forEachIndexed { idx, method ->
                    method.isAccessible = true
                    module.hookDeoptimized(method)
                        .setExceptionMode(ExceptionMode.PROTECTIVE)
                        .setId("lockscreen-clock-component-row-position:$scope:$idx")
                        .intercept { chain ->
                            val result = chain.proceed()
                            val base = chain.thisObject as? View ?: return@intercept result
                            activeClockRoots[base] = java.lang.Boolean.TRUE
                            val dateRow = runCatching {
                                findField(base.javaClass, "mTextArea")?.get(base) as? View
                            }.getOrNull()
                            val sigRow = runCatching {
                                findField(base.javaClass, "mSignatureTextContainer")?.get(base) as? View
                            }.getOrNull()
                            val followRows = listOfNotNull(dateRow, sigRow)
                            if (followRows.isEmpty()) return@intercept result
                            val info = runCatching {
                                findField(base.javaClass, "mClockStyleInfo")?.get(base)
                            }.getOrNull()
                            val flag = invokeGetExtraFlag(info)
                            val displayType = info?.let { runCatching {
                                findField(it.javaClass, "displayType")?.getInt(it)
                            }.getOrNull() } ?: 0
                            val isAod = runCatching {
                                val cls = base.javaClass.classLoader!!
                                    .loadClass("com.miui.clock.module.ClockStyleInfo")
                                val aod = cls.getMethod("isAODType", Int::class.javaPrimitiveType)
                                    .invoke(null, displayType) as? Boolean == true
                                val fullAod = cls.getMethod("isFullAODType", Int::class.javaPrimitiveType)
                                    .invoke(null, displayType) as? Boolean == true
                                aod && !(fullAod && isFullAodKeepTiltEnabled())
                            }.getOrDefault(false) == true
                            val follow = LockscreenClockExtraFlags.isComponentRowFollowTilt(flag)
                            // 不依赖 TimeView.onDraw 的 lastClockTilt（本 hook 先于 onDraw 执行），
                            // 直接从 mClockViewRect + extraFlag 现场算同一套世界矩阵。
                            val clockRect = runCatching {
                                findField(base.javaClass, "mClockViewRect")?.get(base) as? Rect
                            }.getOrNull()?.let { RectF(it) }
                            val tilt3d = if (LockscreenClockExtraFlags.isTilt3dEnabled(flag))
                                LockscreenClockExtraFlags.readTiltParams(flag) else null
                            val rec = sTiltRecovery
                            if (scope == "systemui") {
                                val now = android.os.SystemClock.elapsedRealtime()
                                if (now - lastFollowLogAt > 1500L) {
                                    lastFollowLogAt = now
                                    HookModuleLogger.log(module, Log.INFO, logTag,
                                        "followRow diag flag=0x${flag.toString(16)} follow=$follow rec=$rec aod=$isAod rows=${followRows.size} rect=$clockRect tilt3d=$tilt3d")
                                }
                            }
                            val effective = if (!isAod && follow && rec > 0f && clockRect != null && tilt3d != null)
                                (if (rec >= 0.999f) tilt3d else ClockTilt3dParams(
                                    yawIndex = ClockTilt3dParams.CENTER_YAW_INDEX +
                                        ((tilt3d.yawIndex - ClockTilt3dParams.CENTER_YAW_INDEX) * rec).roundToInt(),
                                    slopeIndex = ClockTilt3dParams.CENTER_SLOPE_INDEX +
                                        ((tilt3d.slopeIndex - ClockTilt3dParams.CENTER_SLOPE_INDEX) * rec).roundToInt(),
                                    depthIndex = (tilt3d.depthIndex * rec).roundToInt(),
                                ).normalized()) else null
                            if (effective != null) {
                                val canvasW = base.width.takeIf { it > 0 }?.toFloat()
                                    ?: base.resources.displayMetrics.widthPixels.toFloat().coerceAtLeast(1f)
                                for (row in followRows) {
                                    LockscreenClockTiltRenderer.applyComponentRowTilt(
                                        row, clockRect!!, canvasW, effective,
                                    )
                                }
                            } else {
                                for (row in followRows) {
                                    LockscreenClockTiltRenderer.clearComponentRowTilt(row)
                                }
                            }
                            result
                        }
                }

            // 4. SystemUI AllInOneBase.updateViewsLayoutParams() — re-expand mBlurBlendContainer / mAnimationContainer
            if (scope == "systemui") {
                allInOneClass.declaredMethods
                    .filter { it.name == "updateViewsLayoutParams" && it.parameterCount == 0 }
                    .forEachIndexed { idx, method ->
                        method.isAccessible = true
                        module.hookDeoptimized(method)
                            .setExceptionMode(ExceptionMode.PROTECTIVE)
                            .setId("lockscreen-clock-tilt-container-bounds:$scope:$idx")
                            .intercept { chain ->
                                val result = chain.proceed()
                                val base = chain.thisObject as? View ?: return@intercept result
                                val rect = runCatching {
                                    findField(base.javaClass, "mClockViewRect")?.get(base) as? Rect
                                }.getOrNull()
                                if (rect != null && rect.width() > 0 && rect.height() > 0) {
                                    captureBaselineDateSigMargins(base, rect, forceContainerHeights = true)
                                    val tiltParams = resolveAllInOneTiltParams(base, preferences, isEditor = false)
                                    if (tiltParams != null) {
                                        val canvasW = base.width.takeIf { it > 0 }?.toFloat()
                                            ?: base.resources.displayMetrics.widthPixels.toFloat().coerceAtLeast(1f)
                                        val baseRectF = RectF(rect)
                                        val projected = LockscreenClockTiltRenderer.computeProjectedClockBounds(
                                            clockRect = baseRectF,
                                            canvasW = canvasW,
                                            params = tiltParams,
                                            density = base.resources.displayMetrics.density,
                                        )
                                        LockscreenClockTiltRenderer.recordTiltedClockBounds(base, projected)
                                        applyDateAndSignatureTiltAvoidance(base, baseRectF, projected, postToHandler = false)
                                    } else {
                                        LockscreenClockTiltRenderer.clearClockBounds(base)
                                    }
                                }
                                result
                            }
                    }
            }
        }.onFailure { err ->
            HookModuleLogger.log(module, Log.DEBUG, logTag, "AllInOneBase custom font hooks skipped ($scope)", err)
        }

        // 4. Classic / ClassicPlus / ClassicMax font loaders (only when style >= 10000)
        runCatching {
            val classicUtils = classLoader.loadClass("com.miui.clock.utils.ClassicClockTimeUtils")
            classicUtils.declaredMethods
                .filter {
                    it.returnType == Typeface::class.java &&
                        (it.name == "getClassicMaxTypeface" || it.name == "getBigFontTypeface" ||
                            (it.declaringClass.classLoader == themeManagerClockClassLoader && it.name in setOf("fn3e", "n")))
                }
                .forEachIndexed { idx, method ->
                    method.isAccessible = true
                    module.hookDeoptimized(method)
                        .setExceptionMode(ExceptionMode.PROTECTIVE)
                        .setId("lockscreen-clock-classic-custom-font:$scope:${method.name}:$idx")
                        .intercept { chain ->
                            val styleId = when (method.name) {
                                "getClassicMaxTypeface", "fn3e" -> chain.args.getOrNull(1) as? Int ?: 0
                                "getBigFontTypeface", "n" -> chain.args.getOrNull(0) as? Int ?: 0
                                else -> 0
                            }
                            if (styleId >= LOCKSCREEN_CLOCK_FONT_STYLE_ID_BASE) {
                                resolveCustomFontByStyleId(styleId, preferences)?.first ?: chain.proceed()
                            } else {
                                chain.proceed()
                            }
                        }
                }
        }.onFailure { err ->
            HookModuleLogger.log(module, Log.DEBUG, logTag, "ClassicClockTimeUtils custom font hook skipped ($scope)", err)
        }
    }

    private fun isHyperOsStandardClockFont(axes: FontVariableAxesInfo?): Boolean {
        if (axes == null || !axes.hasHeightAxis || axes.heightAxisTag != "HGHT" || !axes.hasWidthAxis) return false
        return axes.widthMin <= 20f && axes.widthMax >= 90f &&
            axes.heightMin <= 20f && axes.heightMax >= 90f
    }

    private fun readAllInOneInfoFontStyle(base: Any): Int {
        val info = runCatching { findField(base.javaClass, "mClockStyleInfo")?.get(base) }.getOrNull() ?: return 0
        return readIntFieldOrGetter(info, "fontStyle", "getFontStyle")
    }

    private fun readAllInOneCurrentFontStyle(base: Any): Int {
        val hourView = runCatching { findField(base.javaClass, "mHourView")?.get(base) as? View }.getOrNull() ?: return 0
        return runCatching { findField(hourView.javaClass, "mFontStyle")?.getInt(hourView) ?: 0 }.getOrDefault(0)
    }

    private fun applyTypefaceToAllInOneBase(
        base: Any,
        typeface: Typeface,
        axes: FontVariableAxesInfo?,
        styleId: Int,
    ) {
        val isDoubleRow = runCatching {
            findField(base.javaClass, "mDoubleRow")?.getBoolean(base) ?: false
        }.getOrDefault(false)
        val featureSettings = if (isHyperOsStandardClockFont(axes)) {
            if (isDoubleRow) "tnum" else null
        } else {
            if (isDoubleRow) "lnum, tnum" else "lnum"
        }
        listOf("mHourView", "mMinuteView", "mColonView").forEach { fieldName ->
            val tv = runCatching { findField(base.javaClass, fieldName)?.get(base) as? View }.getOrNull() ?: return@forEach
            runCatching {
                tv.javaClass.getMethod("setTypeface", Typeface::class.java).invoke(tv, typeface)
            }
            runCatching {
                tv.javaClass.getMethod("setFontStyle", Int::class.javaPrimitiveType).invoke(tv, styleId)
            }
            runCatching {
                val paint = findField(tv.javaClass, "textPaint")?.get(tv) as? Paint
                if (paint != null) {
                    paint.fontFeatureSettings = featureSettings
                    if (!isHyperOsStandardClockFont(axes)) {
                        val w = findField(tv.javaClass, "weight")?.getFloat(tv) ?: (axes?.weightDefault ?: 400f)
                        val wd = axes?.widthDefault ?: 100f
                        val h = axes?.heightDefault ?: 28f
                        applyCustomFontVariation(paint, axes, w, wd, h)
                    }
                }
            }
            tv.invalidate()
        }
        runCatching {
            val measurePaint = findField(base.javaClass, "mTextMeasurePaint")?.get(base) as? Paint
            if (measurePaint != null) {
                measurePaint.typeface = typeface
                measurePaint.fontFeatureSettings = featureSettings
            }
        }
    }

    private fun relayoutAllInOneForCustomFontIfReady(
        base: Any,
        typeface: Typeface,
        axes: FontVariableAxesInfo?,
        styleId: Int,
    ) {
        val rect = runCatching {
            findField(base.javaClass, "mClockViewRect")?.get(base) as? Rect
        }.getOrNull() ?: return
        if (rect.width() <= 0 || rect.height() <= 0) return
        if (!isHyperOsStandardClockFont(axes)) {
            layoutNonHyperCustomFontInAllInOne(base, Rect(rect), typeface, axes, styleId)
        } else {
            runCatching {
                reenteringCustomRectLayout.set(true)
                try {
                    base.javaClass.getMethod("setClockViewRect", Rect::class.java).invoke(base, Rect(rect))
                } finally {
                    reenteringCustomRectLayout.set(false)
                }
            }
        }
    }

    private fun restoreBuiltInAllInOneAfterCustomFont(base: Any) {
        val isDoubleRow = runCatching {
            findField(base.javaClass, "mDoubleRow")?.getBoolean(base) ?: false
        }.getOrDefault(false)
        listOf("mHourView", "mMinuteView", "mColonView").forEach { fieldName ->
            val tv = runCatching { findField(base.javaClass, fieldName)?.get(base) as? View }.getOrNull() ?: return@forEach
            customTimeViewScaleY.remove(tv)
            runCatching {
                val paint = findField(tv.javaClass, "textPaint")?.get(tv) as? Paint
                if (paint != null) {
                    paint.fontFeatureSettings = if (isDoubleRow) "tnum" else null
                    applyVariationStringToPaint(paint, null)
                }
            }
        }
        val rect = runCatching {
            findField(base.javaClass, "mClockViewRect")?.get(base) as? Rect
        }.getOrNull() ?: return
        if (rect.width() <= 0 || rect.height() <= 0) return
        runCatching {
            reenteringCustomRectLayout.set(true)
            try {
                base.javaClass.getMethod("setClockViewRect", Rect::class.java).invoke(base, Rect(rect))
            } finally {
                reenteringCustomRectLayout.set(false)
            }
        }
    }

    /**
     * Ink-bounds-based layout solver for custom fonts that do not follow HyperOS's 3-axis font_set.xml
     * specification. Eliminates tiny glyphs, horizontal clipping, crushed 'wdth', and fontMetrics.top
     * vertical drift in both single-row and double-row layouts across AOD Editor and SystemUI.
     */
    private fun layoutNonHyperCustomFontInAllInOne(
        base: Any,
        rect: Rect,
        typeface: Typeface,
        axes: FontVariableAxesInfo?,
        styleId: Int,
    ) {
        runCatching {
            val rectW = rect.width().toFloat()
            val rectH = rect.height().toFloat()
            if (rectW <= 4f || rectH <= 4f) return

            val hourView = findField(base.javaClass, "mHourView")?.get(base) as? View
            val minuteView = findField(base.javaClass, "mMinuteView")?.get(base) as? View
            val colonView = findField(base.javaClass, "mColonView")?.get(base) as? View
            val density = (base as? View)?.resources?.displayMetrics?.density
                ?: hourView?.resources?.displayMetrics?.density
                ?: 3f

            val isDoubleRow = findField(base.javaClass, "mDoubleRow")?.getBoolean(base) ?: false
            val is24Hour = findField(base.javaClass, "m24HourFormat")?.getBoolean(base) ?: true
            val colonShow = findField(base.javaClass, "mColonShow")?.getBoolean(base) ?: true
            val inNotif = findField(base.javaClass, "mInNotificationState")?.getBoolean(base) ?: false
            val rawWeight = findField(base.javaClass, "mAllInOneWeight")?.getFloat(base) ?: -1f
            val showColon = !isDoubleRow && (!is24Hour || colonShow)

            val hourText = hourView?.let { findField(it.javaClass, "mText")?.get(it) as? String }
                ?.takeIf { it.isNotEmpty() } ?: "12"
            val rawMinText = minuteView?.let { findField(it.javaClass, "mText")?.get(it) as? String }
                ?.takeIf { it.isNotEmpty() } ?: "00"
            val minuteDigits = rawMinText.removePrefix(":").ifEmpty { "00" }
            val fullText = if (showColon) "$hourText:$minuteDigits" else "$hourText$minuteDigits"

            val effectiveWeight = when {
                axes?.hasWeightAxis == true && rawWeight > 0f -> {
                    val w = if (inNotif) rawWeight * 0.85f else rawWeight
                    w.coerceIn(axes.weightMin, axes.weightMax)
                }
                axes?.hasWeightAxis == true -> axes.weightDefault.coerceIn(axes.weightMin, axes.weightMax)
                rawWeight > 0f -> rawWeight
                else -> 400f
            }

            val featureSettings = if (isDoubleRow) "lnum, tnum" else "lnum"
            val measurePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
                this.typeface = typeface
                this.fontFeatureSettings = featureSettings
            }

            var chosenHeight = axes?.heightDefault ?: 28f
            var chosenWidth = axes?.widthDefault ?: 100f
            val probeSize = 200f
            val reference = if (isDoubleRow) "00" else if (showColon) "00:00" else "0000"
            val availW = rectW * if (isDoubleRow) 0.90f else 0.95f
            val availH = rectH * if (isDoubleRow) 0.465f else 0.94f
            val targetAspect = availW / availH
            measurePaint.textSize = probeSize

            fun measureVariation(width: Float, height: Float): RectF {
                applyCustomFontVariation(measurePaint, axes, effectiveWeight, width, height)
                return measureTextInkBounds(measurePaint, reference)
            }

            fun RectF.aspect(): Float = width().coerceAtLeast(1f) / height().coerceAtLeast(1f)

            val normal = measureVariation(chosenWidth, chosenHeight)
            var nativeHeight = false
            var tallestHeight = chosenHeight
            if (axes?.hasHeightAxis == true) {
                val atMin = measureVariation(chosenWidth, axes.heightMin)
                val atMax = measureVariation(chosenWidth, axes.heightMax)
                val tallest = if (atMax.height() >= atMin.height()) atMax else atMin
                tallestHeight = if (tallest === atMax) axes.heightMax else axes.heightMin
                nativeHeight = maxOf(normal.height(), atMin.height(), atMax.height()) -
                    minOf(normal.height(), atMin.height(), atMax.height()) >= 1f
                if (tallest.aspect() >= normal.aspect() || tallest.height() <= normal.height()) {
                    tallestHeight = chosenHeight
                }
            }
            if (axes?.hasWidthAxis == true) {
                val aspect = measureVariation(chosenWidth, tallestHeight).aspect()
                if (aspect > targetAspect && measureVariation(axes.widthMin, tallestHeight).aspect() < aspect) {
                    chosenWidth = fitVariationAxis(chosenWidth, axes.widthMin) { width ->
                        measureVariation(width, tallestHeight).aspect() <= targetAspect
                    }
                }
            }
            if (nativeHeight && tallestHeight != chosenHeight) {
                chosenHeight = fitVariationAxis(chosenHeight, tallestHeight) { height ->
                    measureVariation(chosenWidth, height).aspect() <= targetAspect
                }
            }
            applyCustomFontVariation(measurePaint, axes, effectiveWeight, chosenWidth, chosenHeight)

            if (!isDoubleRow) {
                measurePaint.textSize = probeSize
                val refStr = if (showColon) "00:00" else "0000"
                val fullProbeBounds = measureTextInkBounds(measurePaint, fullText)
                val refProbeBounds = measureTextInkBounds(measurePaint, refStr)
                val fitW = max(fullProbeBounds.width(), refProbeBounds.width() * 0.92f).coerceAtLeast(1f)
                val fitH = max(fullProbeBounds.height(), refProbeBounds.height()).coerceAtLeast(1f)
                var textSizePx = min(probeSize * (availW / fitW), probeSize * (availH / fitH))
                    .coerceIn(2f, 2000f)

                measurePaint.textSize = textSizePx
                var actualInk = measureTextInkBounds(measurePaint, fullText)
                if (actualInk.width() > rectW * 0.97f && actualInk.width() > 1f) {
                    textSizePx = (textSizePx * (rectW * 0.96f / actualInk.width())).coerceAtLeast(2f)
                    measurePaint.textSize = textSizePx
                    actualInk = measureTextInkBounds(measurePaint, fullText)
                }
                val zeroInk = measureTextInkBounds(measurePaint, "0")
                val refTop = if (!zeroInk.isEmpty) min(actualInk.top, zeroInk.top) else actualInk.top
                val refBottom = if (!zeroInk.isEmpty) max(actualInk.bottom, zeroInk.bottom) else actualInk.bottom
                val refH = (refBottom - refTop).coerceAtLeast(actualInk.height().coerceAtLeast(1f))

                val charWidths = FloatArray(fullText.length)
                measurePaint.getTextWidths(fullText, charWidths)
                var hourAdv = 0f
                for (i in 0 until min(hourText.length, charWidths.size)) hourAdv += charWidths[i]
                val colonAdv = if (showColon && hourText.length < charWidths.size) charWidths[hourText.length] else 0f
                var minuteAdv = 0f
                val minStart = hourText.length + if (showColon) 1 else 0
                for (i in minStart until charWidths.size) minuteAdv += charWidths[i]

                val drawX = rect.left + (rectW - actualInk.width()) * 0.5f - actualInk.left
                val scaleY = if (nativeHeight) 1f else (availH / refH).coerceIn(1f, 2.2f)
                val extraH = (rectH - refH * scaleY).coerceAtLeast(0f)
                val topOffset = min(extraH * 0.44f, max(extraH * 0.14f, 28f * density))
                val drawY = rect.top + topOffset - refTop * scaleY

                if (hourView != null && hourView.visibility != View.GONE) {
                    updateTimeViewCustomMetrics(
                        tv = hourView,
                        typeface = typeface,
                        styleId = styleId,
                        featureSettings = featureSettings,
                        axes = axes,
                        weight = effectiveWeight,
                        width = chosenWidth,
                        height = chosenHeight,
                        scaleY = scaleY,
                        textSizePx = textSizePx,
                        advanceWidth = hourAdv,
                        colonAdvanceWidth = null,
                        drawX = drawX,
                        drawY = drawY,
                    )
                }
                if (minuteView != null && minuteView.visibility != View.GONE) {
                    updateTimeViewCustomMetrics(
                        tv = minuteView,
                        typeface = typeface,
                        styleId = styleId,
                        featureSettings = featureSettings,
                        axes = axes,
                        weight = effectiveWeight,
                        width = chosenWidth,
                        height = chosenHeight,
                        scaleY = scaleY,
                        textSizePx = textSizePx,
                        advanceWidth = if (showColon) colonAdv + minuteAdv else minuteAdv,
                        colonAdvanceWidth = if (showColon) colonAdv else 0f,
                        drawX = drawX + hourAdv,
                        drawY = drawY,
                    )
                }
                if (colonView != null) {
                    updateTimeViewCustomMetrics(
                        tv = colonView,
                        typeface = typeface,
                        styleId = styleId,
                        featureSettings = featureSettings,
                        axes = axes,
                        weight = effectiveWeight,
                        width = chosenWidth,
                        height = chosenHeight,
                        scaleY = scaleY,
                        textSizePx = textSizePx,
                        advanceWidth = colonAdv,
                        colonAdvanceWidth = null,
                        drawX = drawX + hourAdv,
                        drawY = drawY,
                    )
                }
            } else {
                // Double-row layout: fit hour and minute cleanly with identical optical size and harmonious row gap
                measurePaint.textSize = probeSize
                val hourProbe = measureTextInkBounds(measurePaint, hourText)
                val minProbe = measureTextInkBounds(measurePaint, minuteDigits)
                val refProbe = measureTextInkBounds(measurePaint, "00")
                val fitW = max(max(hourProbe.width(), minProbe.width()), refProbe.width() * 0.92f).coerceAtLeast(1f)
                val fitH = max(max(hourProbe.height(), minProbe.height()), refProbe.height()).coerceAtLeast(1f)
                var textSizePx = min(probeSize * (availW / fitW), probeSize * (availH / fitH))
                    .coerceIn(2f, 2000f)

                measurePaint.textSize = textSizePx
                var hourInk = measureTextInkBounds(measurePaint, hourText)
                var minInk = measureTextInkBounds(measurePaint, minuteDigits)
                val maxInkW = max(hourInk.width(), minInk.width())
                if (maxInkW > rectW * 0.94f && maxInkW > 1f) {
                    textSizePx = (textSizePx * (rectW * 0.92f / maxInkW)).coerceAtLeast(2f)
                    measurePaint.textSize = textSizePx
                    hourInk = measureTextInkBounds(measurePaint, hourText)
                    minInk = measureTextInkBounds(measurePaint, minuteDigits)
                }

                val hourAdv = measurePaint.measureText(hourText)
                val minAdv = measurePaint.measureText(minuteDigits)
                val rowH = max(hourInk.height(), minInk.height()).coerceAtLeast(1f)
                val gap = min(rectH * 0.10f, max(rectH * 0.06f, 4f * density))
                val scaleY = if (nativeHeight) 1f else
                    (min(availH, (rectH - gap) * 0.5f) / rowH).coerceIn(1f, 2.2f)
                val totalH = (hourInk.height() + minInk.height()) * scaleY + gap
                val extraH = (rectH - totalH).coerceAtLeast(0f)
                val blockTop = rect.top + min(extraH * 0.45f, max(extraH * 0.15f, 24f * density))

                val hourX = rect.left + (rectW - hourInk.width()) * 0.5f - hourInk.left
                val hourY = blockTop - hourInk.top * scaleY
                val minX = rect.left + (rectW - minInk.width()) * 0.5f - minInk.left
                val minY = blockTop + hourInk.height() * scaleY + gap - minInk.top * scaleY

                if (hourView != null && hourView.visibility != View.GONE) {
                    updateTimeViewCustomMetrics(
                        tv = hourView,
                        typeface = typeface,
                        styleId = styleId,
                        featureSettings = featureSettings,
                        axes = axes,
                        weight = effectiveWeight,
                        width = chosenWidth,
                        height = chosenHeight,
                        scaleY = scaleY,
                        textSizePx = textSizePx,
                        advanceWidth = hourAdv,
                        colonAdvanceWidth = null,
                        drawX = hourX,
                        drawY = hourY,
                    )
                }
                if (minuteView != null && minuteView.visibility != View.GONE) {
                    updateTimeViewCustomMetrics(
                        tv = minuteView,
                        typeface = typeface,
                        styleId = styleId,
                        featureSettings = featureSettings,
                        axes = axes,
                        weight = effectiveWeight,
                        width = chosenWidth,
                        height = chosenHeight,
                        scaleY = scaleY,
                        textSizePx = textSizePx,
                        advanceWidth = minAdv,
                        colonAdvanceWidth = 0f,
                        drawX = minX,
                        drawY = minY,
                    )
                }
            }
        }.onFailure { err ->
            HookModuleLogger.log(module, Log.DEBUG, logTag, "Custom font layout fallback", err)
        }
    }

    /** Find the nearest fitting coordinate along the measured direction of an axis. */
    private inline fun fitVariationAxis(start: Float, end: Float, fits: (Float) -> Boolean): Float {
        if (fits(start)) return start
        if (!fits(end)) return end
        var outside = start
        var inside = end
        repeat(8) {
            val midpoint = (outside + inside) * 0.5f
            if (fits(midpoint)) inside = midpoint else outside = midpoint
        }
        return inside
    }

    private fun measureTextInkBounds(paint: Paint, text: String): RectF {
        val path = Path()
        val bounds = RectF()
        if (text.isNotEmpty()) {
            paint.getTextPath(text, 0, text.length, 0f, 0f, path)
            path.computeBounds(bounds, true)
        }
        return bounds
    }

    private fun updateTimeViewCustomMetrics(
        tv: View,
        typeface: Typeface,
        styleId: Int,
        featureSettings: String?,
        axes: FontVariableAxesInfo?,
        weight: Float,
        width: Float,
        height: Float,
        scaleY: Float,
        textSizePx: Float,
        advanceWidth: Float,
        colonAdvanceWidth: Float?,
        drawX: Float,
        drawY: Float,
    ) {
        val cls = tv.javaClass
        runCatching { cls.getMethod("setTypeface", Typeface::class.java).invoke(tv, typeface) }
        runCatching { cls.getMethod("setFontStyle", Int::class.javaPrimitiveType).invoke(tv, styleId) }
        runCatching {
            val paint = findField(cls, "textPaint")?.get(tv) as? Paint
            if (paint != null) {
                paint.fontFeatureSettings = featureSettings
                applyCustomFontVariation(paint, axes, weight, width, height)
            }
        }
        runCatching {
            cls.getMethod(
                "setClockParamsInternal",
                Float::class.javaPrimitiveType,
                Float::class.javaPrimitiveType,
                Float::class.javaPrimitiveType,
            ).invoke(tv, weight, width, height)
        }
        runCatching {
            cls.getMethod("setSizeInternal", Float::class.javaPrimitiveType).invoke(tv, textSizePx)
        }
        runCatching {
            cls.getMethod("setAdvanceWidth", Float::class.javaPrimitiveType).invoke(tv, advanceWidth)
        }
        if (colonAdvanceWidth != null) {
            runCatching {
                cls.getMethod("setColonAdvanceWidth", Float::class.javaPrimitiveType).invoke(tv, colonAdvanceWidth)
            }
        }
        runCatching { findField(cls, "mDrawTextX")?.setFloat(tv, drawX) }
        runCatching { findField(cls, "mDrawTextY")?.setFloat(tv, drawY) }
        customTimeViewScaleY[tv] = scaleY
        tv.invalidate()
    }

    // =========================================================================
    // 2. Inject Custom Fonts into AOD Lockscreen Clock Editor Font Selectors
    // =========================================================================

    private fun installAodFontSelectorInjectionHooks(
        classLoader: ClassLoader,
        preferences: SharedPreferences,
    ) {
        // A. AllInOneFontEditor
        runCatching {
            val editorClass = classLoader.loadClass("com.miui.keyguard.editor.edit.allinone.AllInOneFontEditor")
            editorClass.declaredConstructors.forEachIndexed { idx, ctor ->
                ctor.isAccessible = true
                module.hookDeoptimized(ctor)
                    .setExceptionMode(ExceptionMode.PROTECTIVE)
                    .setId("aod-allinone-font-editor-ctor:$idx")
                    .intercept { chain ->
                        val result = chain.proceed()
                        injectCustomFontsIntoAllInOneFontEditor(chain.thisObject, preferences)
                        result
                    }
            }
            // Hook isFontStyleSupportHollow so custom fonts gracefully disable hollow instead of breaking
            findClockMethod(editorClass, "isFontStyleSupportHollow")
                ?.let { method ->
                    module.hookDeoptimized(method)
                        .setExceptionMode(ExceptionMode.PROTECTIVE)
                        .setId("aod-allinone-font-hollow-support")
                        .intercept { chain ->
                            val editor = chain.thisObject
                            val selected = runCatching {
                                findField(editor.javaClass, "selectedFontStyle")?.getInt(editor) ?: 21
                            }.getOrDefault(21)
                            if (selected >= LOCKSCREEN_CLOCK_FONT_STYLE_ID_BASE) false else chain.proceed()
                        }
                }
        }.onFailure { err ->
            HookModuleLogger.log(module, Log.DEBUG, logTag, "AllInOneFontEditor injection hook skipped", err)
        }

        // B. Classic / ClassicPlus / ClassicMax FontEditor
        runCatching {
            val fontEditorClass = classLoader.loadClass("com.miui.keyguard.editor.edit.base.FontEditor")
            fontEditorClass.declaredConstructors.forEachIndexed { idx, ctor ->
                ctor.isAccessible = true
                module.hookDeoptimized(ctor)
                    .setExceptionMode(ExceptionMode.PROTECTIVE)
                    .setId("aod-classic-font-editor-ctor:$idx")
                    .intercept { chain ->
                        val result = chain.proceed()
                        val selectedStyle = chain.args.getOrNull(1) as? Int ?: 21
                        injectCustomFontsIntoClassicFontEditor(chain.thisObject, selectedStyle, preferences)
                        result
                    }
            }
        }.onFailure { err ->
            HookModuleLogger.log(module, Log.DEBUG, logTag, "Classic FontEditor injection hook skipped", err)
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun injectCustomFontsIntoAllInOneFontEditor(editor: Any, preferences: SharedPreferences) {
        val customFonts = loadRemoteCatalog(preferences)
        if (customFonts.isEmpty()) return
        runCatching {
            val adapter = findField(editor.javaClass, "fontAdapter")?.get(editor) ?: return
            val data = findField(adapter.javaClass, "data")?.get(adapter) as? MutableList<Int> ?: return
            if (editor in editorFontMap) return
            val baseCount = data.size
            editorFontMap[editor] = customFonts
            editorBaseCountMap[editor] = baseCount
            adapterToEditorMap[adapter] = editor

            installFontAdapterHooksIfNeeded(adapter.javaClass, isAllInOne = true, preferences = preferences)

            for (i in customFonts.indices) {
                data.add(-(i + 1))
            }
            val selectedFontStyle = findField(editor.javaClass, "selectedFontStyle")?.getInt(editor) ?: 21
            val customIdx = customFonts.indexOfFirst { it.styleId == selectedFontStyle }
            if (customIdx >= 0) {
                val targetIndex = baseCount + customIdx
                findClockMethod(adapter.javaClass, "setSelectedIndex", Int::class.javaPrimitiveType!!)
                    ?.invoke(adapter, targetIndex)
            }
            adapter.javaClass.methods
                .firstOrNull { it.name == "notifyDataSetChanged" && it.parameterCount == 0 }
                ?.invoke(adapter)
            if (customIdx >= 0) {
                val selectorView = findField(editor.javaClass, "selectorView")?.get(editor)
                val targetIndex = baseCount + customIdx
                selectorView?.javaClass?.methods
                    ?.firstOrNull { it.name == "scrollToPosition" && it.parameterCount == 1 }
                    ?.invoke(selectorView, targetIndex)
            }
        }.onFailure { err ->
            HookModuleLogger.log(module, Log.WARN, logTag, "Failed appending custom fonts to AllInOneFontEditor", err)
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun injectCustomFontsIntoClassicFontEditor(
        editor: Any,
        selectedStyle: Int,
        preferences: SharedPreferences,
    ) {
        val customFonts = loadRemoteCatalog(preferences)
        if (customFonts.isEmpty()) return
        runCatching {
            val adapter = findField(editor.javaClass, "adapter")?.get(editor) ?: return
            val data = findField(adapter.javaClass, "data")?.get(adapter) as? MutableList<Int> ?: return
            if (editor in editorFontMap) return
            val baseCount = data.size
            editorFontMap[editor] = customFonts
            editorBaseCountMap[editor] = baseCount
            adapterToEditorMap[adapter] = editor

            installFontAdapterHooksIfNeeded(adapter.javaClass, isAllInOne = false, preferences = preferences)

            for (i in customFonts.indices) {
                data.add(-(i + 1))
            }
            val customIdx = customFonts.indexOfFirst { it.styleId == selectedStyle }
            if (customIdx >= 0) {
                val targetIndex = baseCount + customIdx
                findClockMethod(adapter.javaClass, "setSelectedIndex", Int::class.javaPrimitiveType!!)
                    ?.invoke(adapter, targetIndex)
            }
            adapter.javaClass.methods
                .firstOrNull { it.name == "notifyDataSetChanged" && it.parameterCount == 0 }
                ?.invoke(adapter)
        }.onFailure { err ->
            HookModuleLogger.log(module, Log.DEBUG, logTag, "Failed appending custom fonts to FontEditor", err)
        }
    }

    private fun installFontAdapterHooksIfNeeded(
        adapterClass: Class<*>,
        isAllInOne: Boolean,
        preferences: SharedPreferences,
    ) {
        if (!hookedAdapterClasses.add(adapterClass.name)) return

        val themeManager = adapterClass.classLoader == themeManagerClockClassLoader
        val indexType = Int::class.javaPrimitiveType!!
        findClockMethod(adapterClass, if (themeManager) "c" else "onBind", View::class.java, indexType)
            ?.let { onBindMethod ->
                module.hookDeoptimized(onBindMethod)
                    .setExceptionMode(ExceptionMode.PROTECTIVE)
                    .setId("aod-font-adapter-bind:${adapterClass.simpleName}")
                    .intercept { chain ->
                        val adapter = chain.thisObject
                        val view = chain.getArg(0) as? View
                        val index = chain.getArg(1) as? Int ?: return@intercept chain.proceed()
                        val editor = adapterToEditorMap[adapter] ?: return@intercept chain.proceed()
                        val baseCount = editorBaseCountMap[editor] ?: return@intercept chain.proceed()
                        val customFonts = editorFontMap[editor] ?: return@intercept chain.proceed()
                        if (index < baseCount || index - baseCount >= customFonts.size) {
                            return@intercept chain.proceed()
                        }
                        if (view != null) {
                            val entry = customFonts[index - baseCount]
                            bindCustomFontSelectorItem(adapter, view, index, entry, preferences)
                        }
                        null
                    }
            }

        findClockMethod(adapterClass, if (themeManager) "hb" else "onItemSelect", View::class.java, indexType)
            ?.let { onSelectMethod ->
                module.hookDeoptimized(onSelectMethod)
                    .setExceptionMode(ExceptionMode.PROTECTIVE)
                    .setId("aod-font-adapter-select:${adapterClass.simpleName}")
                    .intercept { chain ->
                        val adapter = chain.thisObject
                        val view = chain.getArg(0) as? View
                        val index = chain.getArg(1) as? Int ?: return@intercept chain.proceed()
                        val editor = adapterToEditorMap[adapter] ?: return@intercept chain.proceed()
                        val baseCount = editorBaseCountMap[editor] ?: return@intercept chain.proceed()
                        val customFonts = editorFontMap[editor] ?: return@intercept chain.proceed()
                        if (index < baseCount || index - baseCount >= customFonts.size) {
                            return@intercept chain.proceed()
                        }
                        val entry = customFonts[index - baseCount]
                        selectCustomFontSelectorItem(adapter, editor, view, index, entry, isAllInOne)
                        null
                    }
            }
    }

    private fun bindCustomFontSelectorItem(
        adapter: Any,
        itemView: View,
        index: Int,
        entry: RemoteClockFontEntry,
        preferences: SharedPreferences,
    ) {
        val selectedIndex = runCatching {
            findField(adapter.javaClass, "selectedIndex")?.getInt(adapter) ?: -1
        }.getOrDefault(-1)
        val isSelected = index == selectedIndex

        // Sync FilterIconLayout selection border & corner radius identically to OEM items
        val changedSelect = runCatching {
            itemView.javaClass.methods
                .firstOrNull { it.name == "changeSelect" && it.parameterCount == 2 }
                ?.invoke(itemView, isSelected, false)
            true
        }.getOrDefault(false)
        if (!changedSelect) {
            itemView.isSelected = isSelected
        }
        if (isSelected) {
            runCatching { findField(adapter.javaClass, "selectedItemView")?.set(adapter, itemView) }
        }
        runCatching {
            val radiusId = itemView.resources.getIdentifier(
                "kg_classic_clock_font_select_radius",
                "dimen",
                itemView.context.packageName,
            )
            if (radiusId != 0) {
                val radius = itemView.resources.getDimensionPixelSize(radiusId)
                itemView.javaClass.methods
                    .firstOrNull { it.name == "setRadius" && it.parameterCount == 1 }
                    ?.invoke(itemView, radius)
            }
        }

        // Render crisp "12" preview thumbnail in this custom font's actual Typeface
        val iconId = itemView.resources.getIdentifier(
            "drawable_selector_item_icon",
            "id",
            itemView.context.packageName,
        )
        val imageView = (if (iconId != 0) itemView.findViewById<ImageView>(iconId) else null)
            ?: findFirstImageView(itemView)
        if (imageView != null) {
            val isDark = (itemView.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                Configuration.UI_MODE_NIGHT_YES
            val tf = resolveCustomFontByStyleId(entry.styleId, preferences)?.first
            val thumb = renderCustomFontThumbnail(entry, tf, isDark)
            imageView.scaleType = ImageView.ScaleType.FIT_CENTER
            imageView.setImageBitmap(thumb)
            imageView.contentDescription = entry.name
        }
    }

    private fun renderCustomFontThumbnail(
        entry: RemoteClockFontEntry,
        typeface: Typeface?,
        isDark: Boolean,
    ): Bitmap {
        val key = "${entry.id}:${if (isDark) 1 else 0}"
        synchronized(fontCacheLock) {
            cachedThumbByKey[key]?.takeIf { !it.isRecycled }?.let { return it }
        }
        val size = 160
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val fgColor = if (isDark) Color.WHITE else Color.rgb(28, 28, 30)
        val subColor = if (isDark) Color.argb(175, 255, 255, 255) else Color.argb(150, 28, 28, 30)

        // Draw "12" sample in upper/middle area optically centered by actual Path ink bounds
        val samplePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = fgColor
            textSize = 84f
            fontFeatureSettings = "lnum"
            if (typeface != null) this.typeface = typeface
        }
        val samplePath = Path()
        val sampleBounds = RectF()
        samplePaint.getTextPath("12", 0, 2, 0f, 0f, samplePath)
        samplePath.computeBounds(sampleBounds, true)
        if (!sampleBounds.isEmpty && sampleBounds.width() > 1f && sampleBounds.height() > 1f) {
            val maxW = size * 0.78f
            val maxH = size * 0.50f
            val scale = min(maxW / sampleBounds.width(), maxH / sampleBounds.height()).coerceAtMost(1.35f)
            samplePaint.textSize *= scale
            samplePath.reset()
            samplePaint.getTextPath("12", 0, 2, 0f, 0f, samplePath)
            samplePath.computeBounds(sampleBounds, true)
            val dx = size * 0.5f - sampleBounds.centerX()
            val dy = size * 0.41f - sampleBounds.centerY()
            val saveCount = canvas.save()
            canvas.translate(dx, dy)
            canvas.drawPath(samplePath, samplePaint)
            canvas.restoreToCount(saveCount)
        } else {
            samplePaint.textAlign = Paint.Align.CENTER
            canvas.drawText("12", size * 0.5f, size * 0.52f, samplePaint)
        }

        // Draw compact font name below sample so multiple imported fonts are instantly distinguishable
        val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = subColor
            textAlign = Paint.Align.CENTER
            textSize = 22f
            this.typeface = Typeface.DEFAULT
        }
        val shortName = if (entry.name.length > 7) entry.name.take(6) + "…" else entry.name
        canvas.drawText(shortName, size * 0.5f, size * 0.86f, labelPaint)

        synchronized(fontCacheLock) {
            cachedThumbByKey[key] = bmp
        }
        return bmp
    }

    private fun selectCustomFontSelectorItem(
        adapter: Any,
        editor: Any,
        itemView: View?,
        index: Int,
        entry: RemoteClockFontEntry,
        isAllInOne: Boolean,
    ) {
        val currentIdx = runCatching {
            findField(adapter.javaClass, "selectedIndex")?.getInt(adapter) ?: -1
        }.getOrDefault(-1)
        if (currentIdx == index) return

        // Update selection visuals matching StyleSelectorAdapter.onItemSelect
        val prevView = runCatching {
            findField(adapter.javaClass, "selectedItemView")?.get(adapter) as? View
        }.getOrNull()
        if (itemView != null) {
            val handled = runCatching {
                itemView.javaClass.methods
                    .firstOrNull { it.name == "changeSelect" && it.parameterCount == 2 }
                    ?.invoke(itemView, true, true)
                prevView?.javaClass?.methods
                    ?.firstOrNull { it.name == "changeSelect" && it.parameterCount == 2 }
                    ?.invoke(prevView, false, true)
                true
            }.getOrDefault(false)
            if (!handled) {
                prevView?.isSelected = false
                itemView.isSelected = true
            }
            runCatching { findField(adapter.javaClass, "selectedItemView")?.set(adapter, itemView) }
        }
        runCatching { findField(adapter.javaClass, "selectedIndex")?.setInt(adapter, index) }

        val editCallback = runCatching {
            findClockMethod(editor.javaClass, "getEditCallback")?.invoke(editor)
        }.getOrNull() ?: return

        if (isAllInOne) {
            runCatching { findField(editor.javaClass, "selectedFontStyle")?.setInt(editor, entry.styleId) }
            runCatching {
                editCallback.javaClass.methods
                    .firstOrNull { it.name == "onEdited" && it.parameterCount == 2 }
                    ?.apply { isAccessible = true }?.invoke(editCallback, 232, entry.styleId)
            }
            runCatching {
                findClockMethod(editor.javaClass, "updateHollowStyleAvailability")?.invoke(editor)
            }
            // Reset hollow to 0 (none) cleanly for custom font
            runCatching {
                val hollowAdapter = findField(editor.javaClass, "hollowAdapter")?.get(editor)
                val hollowIdx = hollowAdapter?.let {
                    findClockMethod(it.javaClass, "getSelectedIndex")?.invoke(it) as? Int
                } ?: 0
                if (hollowIdx > 0) {
                    findField(editor.javaClass, "restoreHollowIndexAfterFontBack")?.setInt(editor, hollowIdx)
                    editCallback.javaClass.methods
                        .firstOrNull { it.name == "onEdited" && it.parameterCount == 2 }
                        ?.apply { isAccessible = true }?.invoke(editCallback, 231, 1)
                    editor.javaClass.methods
                        .firstOrNull {
                            it.parameterCount == 2 && (it.name == "select" ||
                                (editor.javaClass.classLoader == themeManagerClockClassLoader && it.name == "c"))
                        }
                        ?.invoke(editor, hollowAdapter, 0)
                }
            }
        } else {
            runCatching {
                editCallback.javaClass.methods
                    .firstOrNull { it.name == "onEdited" && it.parameterCount == 2 }
                    ?.apply { isAccessible = true }?.invoke(editCallback, 20, entry.styleId)
            }
        }
    }

    // =========================================================================
    // 3. Samsung-style Per-Glyph Clock Contour Avoidance (TimeView.onDraw)
    // =========================================================================

    private fun installTimeViewAvoidanceHook(
        classLoader: ClassLoader,
        preferences: SharedPreferences,
        isEditor: Boolean,
        renderOnly: Boolean = false,
    ) {
        // 组件行（日期 mTextArea / 签名 mSignatureTextContainer）跟随时钟 3D 形变：
        // hook ViewGroup.drawChild，对整个子 View 应用与时钟数字相同的 frontWorld 矩阵
        // （含背景/文字/自身裁剪），临时关闭父容器 clipChildren 避免旋转后被裁。
        runCatching {
            val drawChild = ViewGroup::class.java.getDeclaredMethod(
                "drawChild", Canvas::class.java, View::class.java, Long::class.javaPrimitiveType,
            )
            drawChild.isAccessible = true
            module.hookDeoptimized(drawChild)
                .setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("lockscreen-clock-component-row-drawchild:${if (isEditor) "editor" else "systemui"}")
                .intercept { chain ->
                    val parent = chain.thisObject as? ViewGroup
                    val canvas = chain.getArg(0) as? Canvas
                    val child = chain.getArg(1) as? View
                    val world = child?.let { LockscreenClockTiltRenderer.getComponentRowWorld(it) }
                    if (parent != null && canvas != null && child != null && world != null) {
                        val savedClipChildren = parent.clipChildren
                        val savedClipToPadding = parent.clipToPadding
                        val saved = canvas.save()
                        try {
                            parent.clipChildren = false
                            parent.clipToPadding = false
                            canvas.concat(world)
                            chain.proceed()
                        } finally {
                            canvas.restoreToCount(saved)
                            parent.clipChildren = savedClipChildren
                            parent.clipToPadding = savedClipToPadding
                        }
                    } else chain.proceed()
                }
        }.onFailure { err ->
            HookModuleLogger.log(module, Log.DEBUG, logTag, "component row drawChild hook skipped", err)
        }

        runCatching {
            val timeViewClass = classLoader.loadClass(TIME_VIEW_CLASS)
            val textMeasureClass = runCatching {
                classLoader.loadClass("com.miui.clock.allInOne.TextMeasureUtils")
            }.getOrNull()
            val miuiBlurClass = runCatching {
                classLoader.loadClass("com.miui.clock.utils.MiuiBlurUtils")
            }.getOrNull()

            val applyVariationMethod = textMeasureClass?.declaredMethods?.firstOrNull {
                it.name == "applyFontVariation" && it.parameterCount == 4
            }?.apply { isAccessible = true }
            val paintFirstInVariation = applyVariationMethod?.parameterTypes?.getOrNull(0) == Paint::class.java

            val simplifyPathMethod = miuiBlurClass?.let { cls ->
                cls.declaredMethods.firstOrNull { it.name == "simplifyPath" && it.parameterCount == 2 }
                    ?.apply { isAccessible = true }
                    ?: findClockMethod(cls, "simplifyPath", Paint::class.java, Path::class.java)
            }
            val paintFirstInSimplify = simplifyPathMethod?.parameterTypes?.getOrNull(0) == Paint::class.java

            val setGlassEffectMethod = miuiBlurClass?.let { cls ->
                findClockMethod(cls, "setPaintGlassEffect", Paint::class.java, Boolean::class.javaPrimitiveType!!)
            }
            val glassEffectField = miuiBlurClass?.let { findField(it, "M_SET_GLASS_EFFECT") }
            val glassClipField = miuiBlurClass?.let { findField(it, "M_SET_MI_GLASS_CLIP") }
            val floatType = Float::class.javaPrimitiveType!!
            val setMiGlassClipMethod = miuiBlurClass?.let { cls ->
                findClockMethod(cls, "setMiGlassClip", View::class.java, floatType, floatType, floatType, floatType)
            }
            val setMiGlassMethod = miuiBlurClass?.let { cls ->
                findClockMethod(cls, "setMiGlass", View::class.java, FloatArray::class.java)
            }

            val onDraw = timeViewClass.getDeclaredMethod("onDraw", Canvas::class.java)
                .apply { isAccessible = true }
            val scope = if (renderOnly) "thememanager" else if (isEditor) "aod" else "systemui"

            module.hookDeoptimized(onDraw)
                .setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("lockscreen-clock-avoidance-draw:$scope")
                .intercept { chain ->
                    val view = chain.thisObject as? View ?: return@intercept chain.proceed()
                    val canvas = chain.getArg(0) as? Canvas ?: return@intercept chain.proceed()
                    if (isEditor && !renderOnly) {
                        activeAodTimeViews.add(view)
                    } else if (isEditor && renderOnly && isInsideEffectsTemplateEditor(view)) {
                        activeAodTimeViews.add(view)
                    } else if (!isEditor) {
                        activeSystemUiTimeViews.add(view)
                        sysUiContextRef = WeakReference(view.context.applicationContext ?: view.context)
                        ensureSystemUiObserverRegistered(view.context, preferences)
                    }

                    // Ensure custom font is bound ONLY if this TimeView's mFontStyle is a custom styleId (>= 10000)
                    val fontStyle = findField(timeViewClass, "mFontStyle")?.getInt(view) ?: 21
                    val customFont = if (fontStyle >= LOCKSCREEN_CLOCK_FONT_STYLE_ID_BASE) {
                        resolveCustomFontByStyleId(fontStyle, preferences)
                    } else null
                    val paint = findField(timeViewClass, "textPaint")?.get(view) as? Paint
                    if (paint != null && customFont != null && paint.typeface !== customFont.first) {
                        paint.typeface = customFont.first
                    }

                    val wpExtraFlag = resolveTimeViewExtraFlag(view, isEditor)
                    val avoidModuleOn = isClockAvoidanceModuleEnabled(preferences)
                    // 常规锁屏 3D 倾斜与 HMC 开关无关；由睡眠/唤醒事件驱动 sTiltRecovery：
                    // 灭屏 1→0（斜→平，交给 OEM SystemUI 接力摆正），亮屏 0→1（AOD 平钟→斜钟）。
                    // AOD 类型硬兜底 rec=0，保证 AOD 终态一定是平的。
                    val aodInfo = if (!isEditor) runCatching {
                        val parent = findAncestorByClassName(view, "com.miui.clock.allInOne.AllInOneBase")
                        val info = parent?.let { findField(it.javaClass, "mClockStyleInfo")?.get(it) }
                        val displayType = info?.let { findField(it.javaClass, "displayType")?.getInt(it) ?: 0 } ?: 0
                        val infoClass = view.javaClass.classLoader!!
                            .loadClass("com.miui.clock.module.ClockStyleInfo")
                        val isAod = infoClass.getMethod("isAODType", Int::class.javaPrimitiveType)
                            .invoke(null, displayType) as? Boolean == true
                        val isFullAod = infoClass.getMethod("isFullAODType", Int::class.javaPrimitiveType)
                            .invoke(null, displayType) as? Boolean == true
                        Triple(isAod, isFullAod, wpExtraFlag)
                    }.getOrNull() else null
                    // 全屏 AOD + 「保持3D时钟」开 → 保持倾斜；其余 AOD 一律摆正。
                    // 息屏预览页（com.miui.aod）同样跟随这个开关：关 → 平铺，开 → 3D。
                    val inAodPreview = view.context?.packageName == "com.miui.aod"
                    val forceFlatAod = if (inAodPreview && !isEditor) {
                        !isFullAodKeepTiltEnabled()
                    } else aodInfo?.let { (isAod, isFullAod, _) ->
                        isAod && !(isFullAod && isFullAodKeepTiltEnabled())
                    } == true
                    val rec = when {
                        isEditor && inAodPreview -> if (isFullAodKeepTiltEnabled()) 1f else 0f
                        isEditor -> 1f
                        forceFlatAod -> 0f
                        else -> sTiltRecovery
                    }
                    val tiltModuleOn = rec > 0f && isClockTilt3dModuleEnabled(preferences)

                    val avoidEnabledForWp = avoidModuleOn &&
                        LockscreenClockExtraFlags.isAvoidanceEnabled(wpExtraFlag) &&
                        (!renderOnly || isInsideEffectsTemplateEditor(view))
                    val tiltEnabledForWp = tiltModuleOn &&
                        LockscreenClockExtraFlags.isTilt3dEnabled(wpExtraFlag) &&
                        isEligibleForTilt3d(view, isEditor)
                    val tiltParams = if (tiltEnabledForWp) {
                        val base = LockscreenClockExtraFlags.readTiltParams(wpExtraFlag)
                        if (rec >= 0.999f) base else ClockTilt3dParams(
                            yawIndex = ClockTilt3dParams.CENTER_YAW_INDEX +
                                ((base.yawIndex - ClockTilt3dParams.CENTER_YAW_INDEX) * rec).roundToInt(),
                            slopeIndex = ClockTilt3dParams.CENTER_SLOPE_INDEX +
                                ((base.slopeIndex - ClockTilt3dParams.CENTER_SLOPE_INDEX) * rec).roundToInt(),
                            depthIndex = (base.depthIndex * rec).roundToInt(),
                        ).normalized()
                    } else null
                    // 记录时钟 3D 状态；组件行矩阵统一在 updateTextAreaAndSignaturePosition 里
                    // 按最终布局同步更新，避免 §drawChild 先于 §TimeView.onDraw 导致一帧错位/闪一下。
                    val parentAllInOne = findAncestorByClassName(view, "com.miui.clock.allInOne.AllInOneBase")
                    if (tiltParams != null && parentAllInOne != null) {
                        val clockRect = runCatching {
                            findField(parentAllInOne.javaClass, "mClockViewRect")?.get(parentAllInOne) as? Rect
                        }.getOrNull()?.let { RectF(it) } ?: RectF(view.left.toFloat(), view.top.toFloat(),
                            view.right.toFloat(), view.bottom.toFloat())
                        LockscreenClockTiltRenderer.recordClockTilt(parentAllInOne, clockRect, tiltParams)
                    }

                    if (tiltParams == null) {
                        LockscreenClockTiltRenderer.clearView(view)
                        parentAllInOne?.let { p ->
                            LockscreenClockTiltRenderer.clearClockTilt(p)
                            LockscreenClockTiltRenderer.clearClockBounds(p)
                            // 3D 关闭 / AOD 归位时清掉日期/签名残留矩阵，确保完全平铺
                            listOfNotNull(
                                runCatching { findField(p.javaClass, "mTextArea")?.get(p) as? View }.getOrNull(),
                                runCatching { findField(p.javaClass, "mSignatureTextContainer")?.get(p) as? View }.getOrNull(),
                            ).forEach { LockscreenClockTiltRenderer.clearComponentRowTilt(it) }
                            restoreDateAndSignatureTiltAvoidance(p)
                        }
                    }

                    val contour = if (avoidEnabledForWp && isEligibleForAvoidance(view, isEditor)) {
                        if (isEditor) resolveEditorContour(view) else resolveSystemUiContour(view.context)
                    } else null

                    if (contour != null && contour.hasValidSubject) {
                        val handled = runCatching {
                            drawContourAvoidedTimeView(
                                view = view,
                                timeViewClass = timeViewClass,
                                canvas = canvas,
                                contour = contour,
                                customFontAxes = customFont?.second,
                                isCustomFont = customFont != null,
                                tiltParams = tiltParams,
                                applyVariationMethod = applyVariationMethod,
                                paintFirstInVariation = paintFirstInVariation,
                                simplifyPathMethod = simplifyPathMethod,
                                paintFirstInSimplify = paintFirstInSimplify,
                                setGlassEffectMethod = setGlassEffectMethod,
                                glassEffectField = glassEffectField,
                                glassClipField = glassClipField,
                                setMiGlassClipMethod = setMiGlassClipMethod,
                                setMiGlassMethod = setMiGlassMethod,
                            )
                        }.onFailure { err ->
                            HookModuleLogger.log(module, Log.DEBUG, logTag, "Clock avoidance draw fallback ($scope)", err)
                        }.getOrDefault(false)
                        if (handled) return@intercept null
                    }

                    // Handle custom fonts AND/OR 3D tilted built-in OEM fonts in a single unified path.
                    if (customFont != null || tiltParams != null) {
                        val handledCustomOrTilt = runCatching {
                            drawCustomOrTiltedTimeView(
                                view = view,
                                timeViewClass = timeViewClass,
                                canvas = canvas,
                                customFontAxes = customFont?.second,
                                isCustomFont = customFont != null,
                                tiltParams = tiltParams,
                                applyVariationMethod = applyVariationMethod,
                                paintFirstInVariation = paintFirstInVariation,
                                simplifyPathMethod = simplifyPathMethod,
                                paintFirstInSimplify = paintFirstInSimplify,
                                setGlassEffectMethod = setGlassEffectMethod,
                                glassEffectField = glassEffectField,
                                glassClipField = glassClipField,
                                setMiGlassClipMethod = setMiGlassClipMethod,
                                setMiGlassMethod = setMiGlassMethod,
                            )
                        }.onFailure { err ->
                            HookModuleLogger.log(module, Log.DEBUG, logTag, "Custom/tilt font draw fallback ($scope)", err)
                        }.getOrDefault(false)
                        if (handledCustomOrTilt) return@intercept null
                    }

                    chain.proceed()
                }
        }.onFailure { err ->
            HookModuleLogger.log(module, Log.WARN, logTag, "Could not install TimeView avoidance hook", err)
        }
    }

    private fun isEligibleForAvoidance(timeView: View, isEditor: Boolean): Boolean {
        val parentAllInOne = findAncestorByClassName(timeView, "com.miui.clock.allInOne.AllInOneBase") ?: return false
        val inNotif = runCatching {
            findField(parentAllInOne.javaClass, "mInNotificationState")?.getBoolean(parentAllInOne) ?: false
        }.getOrDefault(false)
        if (inNotif) return false

        val isDoubleRow = runCatching {
            findField(parentAllInOne.javaClass, "mDoubleRow")?.getBoolean(parentAllInOne) ?: false
        }.getOrDefault(false)
        if (isDoubleRow) return false

        if (!isEditor) {
            val styleInfo = runCatching {
                findField(parentAllInOne.javaClass, "mClockStyleInfo")?.get(parentAllInOne)
            }.getOrNull()
            if (styleInfo != null) {
                val displayType = runCatching {
                    findField(styleInfo.javaClass, "displayType")?.getInt(styleInfo) ?: 0
                }.getOrDefault(0)
                val flag = resolveTimeViewExtraFlag(parentAllInOne, false)
                if (timeView.context?.packageName == "com.miui.aod" && !isFullAodKeepTiltEnabled()) return false
                if (isAodBlockingTilt(timeView.javaClass.classLoader!!, displayType, flag)) return false
            }
        }
        return true
    }

    /** 息屏设置页开关变化时刷新预览：只清矩阵 + 重绘，不调 setClockViewRect（会触发 OEM 水平偏移）。 */
    private fun refreshAodPreview(root: View, ctx: Context) {
        root.post {
            val aioClass = runCatching { ctx.classLoader.loadClass("com.miui.clock.allInOne.AllInOneBase") }.getOrNull()
            val tvClass = runCatching { ctx.classLoader.loadClass(TIME_VIEW_CLASS) }.getOrNull()
            fun walk(v: View) {
                if (aioClass?.isInstance(v) == true) {
                    val base = v
                    syncComponentRowMatrix(base)
                    listOfNotNull(
                        runCatching { findField(base.javaClass, "mTextArea")?.get(base) as? View }.getOrNull(),
                        runCatching { findField(base.javaClass, "mSignatureTextContainer")?.get(base) as? View }.getOrNull(),
                    ).forEach { it.postInvalidate() }
                    base.postInvalidate()
                }
                if (tvClass?.isInstance(v) == true) {
                    LockscreenClockTiltRenderer.clearView(v)
                    v.postInvalidate()
                }
                if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
            }
            walk(root)
        }
    }

    /** 息屏显示页轻量 SlidingSwitch 行；走 HookSwitches（Settings.Global），三进程共享且热生效。 */
    private fun installFullAodKeepTiltSettingsRow(classLoader: ClassLoader, module: HyperSystemUiModule) {
        runCatching {
            val settingsViewClass = classLoader.loadClass("com.miui.aod.settings.SettingsView")
            val onFinishInflate = settingsViewClass.getDeclaredMethod("onFinishInflate")
            onFinishInflate.isAccessible = true
            module.hookDeoptimized(onFinishInflate)
                .setExceptionMode(io.github.libxposed.api.XposedInterface.ExceptionMode.PROTECTIVE)
                .setId("aod-full-aod-keep-tilt-row")
                .intercept { chain ->
                    val result = chain.proceed()
                    val view = chain.thisObject as? LinearLayout ?: return@intercept result
                    val ctx = view.context
                    val rowTag = "hyperchanger_full_aod_keep_tilt_row"
                    if (view.findViewWithTag<View>(rowTag) != null) return@intercept result
                    val notifId = ctx.resources.getIdentifier("show_notification_container", "id", ctx.packageName)
                    val titleId = ctx.resources.getIdentifier("aod_notification_title", "id", ctx.packageName)
                    val btnId = ctx.resources.getIdentifier("notification_slide_btn", "id", ctx.packageName)
                    val notifRow = if (notifId != 0) view.findViewById<View>(notifId) else null
                    val nativeTitle = if (titleId != 0) view.findViewById<TextView>(titleId) else null
                    val nativeBtn = if (btnId != 0) view.findViewById<CompoundButton>(btnId) else null

                    // 复用系统原生「显示通知」行的视觉属性，不 inflate settings_item（避免递归卡死）
                    val sw = runCatching {
                        nativeBtn?.javaClass?.getConstructor(Context::class.java)
                            ?.newInstance(ctx) as? CompoundButton
                    }.getOrNull() ?: runCatching {
                        val cls = ctx.classLoader.loadClass("miuix.slidingwidget.widget.SlidingSwitch")
                        cls.getConstructor(Context::class.java).newInstance(ctx) as CompoundButton
                    }.getOrElse { android.widget.Switch(ctx) }
                    sw.isChecked = readFullAodKeepTiltState(ctx)
                    sw.setOnCheckedChangeListener { _, checked ->
                        setFullAodKeepTiltState(ctx, checked)
                        writeFullAodKeepTiltToTemplate(ctx, checked)
                        onTiltRecoveryFrame()
                        refreshAodPreview(view.rootView, ctx)
                    }
                    val row = LinearLayout(ctx).apply {
                        tag = rowTag
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        if (notifRow != null) {
                            // 原生行实测 205px（≈59dp），onFinishInflate 时还没测量，直接用 px 常量
                            val h = (59f * ctx.resources.displayMetrics.density).roundToInt()
                            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, h)
                            background = notifRow.background
                            if (notifRow is ViewGroup) {
                                setPadding(notifRow.paddingLeft, notifRow.paddingTop,
                                    notifRow.paddingRight, notifRow.paddingBottom)
                            }
                        }
                        setOnClickListener { sw.performClick() }
                    }
                    row.addView(TextView(ctx).apply {
                        text = "保持3D时钟"
                        if (nativeTitle != null) {
                            setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, nativeTitle.textSize)
                            setTextColor(nativeTitle.textColors)
                            typeface = nativeTitle.typeface
                            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                        } else {
                            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                        }
                    })
                    // 原生按钮实测 179×117px（≈51×33dp），行高 59dp 内居中
                    val d = ctx.resources.displayMetrics.density
                    row.addView(sw, LinearLayout.LayoutParams(
                        (51f * d).roundToInt(), (33f * d).roundToInt(),
                    ).apply { gravity = Gravity.END or Gravity.CENTER_VERTICAL })
                    val idx = if (notifRow != null) view.indexOfChild(notifRow) + 1 else view.childCount
                    view.addView(row, idx.coerceIn(0, view.childCount))
                    aodSettingsRootRef = java.lang.ref.WeakReference(view.rootView)
                    row.visibility = notifRow?.visibility ?: View.VISIBLE
                    result
                }
            registerFullAodKeepTiltChangeListener {
                onTiltRecoveryFrame()
                aodSettingsRootRef?.get()?.let { root -> refreshAodPreview(root, root.context) }
            }
            // 原生 updateSpinnerState() 会在全屏/自定义样式切换时更新「显示通知」行可见性；
            // 我们的行始终与它保持同步，只在「和锁屏样式一致」（全屏样式）显示。
            val updateSpinnerState = settingsViewClass.getDeclaredMethod("updateSpinnerState")
            updateSpinnerState.isAccessible = true
            module.hookDeoptimized(updateSpinnerState)
                .setExceptionMode(io.github.libxposed.api.XposedInterface.ExceptionMode.PROTECTIVE)
                .setId("aod-full-aod-keep-tilt-visibility")
                .intercept { chain ->
                    val result = chain.proceed()
                    val view = chain.thisObject as? LinearLayout ?: return@intercept result
                    val notifId = view.context.resources.getIdentifier("show_notification_container", "id", view.context.packageName)
                    val notifVis = if (notifId != 0) view.findViewById<View>(notifId)?.visibility else null
                    view.findViewWithTag<View>("hyperchanger_full_aod_keep_tilt_row")?.visibility =
                        notifVis ?: View.GONE
                    result
                }
        }.onFailure { ignored -> }
    }

    /** 直接更新 Settings.Secure.constant_template_editor_info 里的 clockInfo.extraFlag bit 29。 */
    private fun writeFullAodKeepTiltToTemplate(context: Context, enabled: Boolean) {
        runCatching {
            val raw = Settings.Secure.getString(context.contentResolver, "constant_template_editor_info")
                ?: return@runCatching
            val root = JSONObject(raw)
            val lock = root.optJSONObject("lockscreenInfo") ?: return@runCatching
            val clockInfo = lock.optJSONObject("clockInfo") ?: return@runCatching
            val cur = clockInfo.optInt("extraFlag", 0)
            val next = LockscreenClockExtraFlags.withFullAodKeepTilt(cur, enabled)
            clockInfo.put("extraFlag", next)
            val out = root.toString()
            Settings.Secure.putString(context.contentResolver, "constant_template_editor_info", out)
            cachedTemplateJson = null
            cachedTemplateExtraFlag = next
            HookModuleLogger.log(module, Log.INFO, logTag, "fullAodKeepTilt written=$enabled extraFlag=0x${next.toString(16)}")
        }
    }

    /** 是否因为 AOD 类型禁止 3D；全屏 AOD + 「保持3D时钟」开关放行。 */
    private fun isAodBlockingTilt(loader: ClassLoader, displayType: Int, flag: Int): Boolean = runCatching {
        val cls = loader.loadClass("com.miui.clock.module.ClockStyleInfo")
        val aod = cls.getMethod("isAODType", Int::class.javaPrimitiveType)
            .invoke(null, displayType) as? Boolean == true
        val fullAod = cls.getMethod("isFullAODType", Int::class.javaPrimitiveType)
            .invoke(null, displayType) as? Boolean == true
        aod && !(fullAod && isFullAodKeepTiltEnabled())
    }.getOrDefault(false)

    private fun isEligibleForTilt3d(timeView: View, isEditor: Boolean): Boolean {
        val parentAllInOne = findAncestorByClassName(timeView, "com.miui.clock.allInOne.AllInOneBase") ?: return false
        val inNotif = runCatching {
            findField(parentAllInOne.javaClass, "mInNotificationState")?.getBoolean(parentAllInOne) ?: false
        }.getOrDefault(false)
        if (inNotif) return false

        if (!isEditor) {
            val styleInfo = runCatching {
                findField(parentAllInOne.javaClass, "mClockStyleInfo")?.get(parentAllInOne)
            }.getOrNull()
            if (styleInfo != null) {
                val displayType = runCatching {
                    findField(styleInfo.javaClass, "displayType")?.getInt(styleInfo) ?: 0
                }.getOrDefault(0)
                val flag = resolveTimeViewExtraFlag(parentAllInOne, false)
                if (timeView.context?.packageName == "com.miui.aod" && !isFullAodKeepTiltEnabled()) return false
                if (isAodBlockingTilt(timeView.javaClass.classLoader!!, displayType, flag)) return false
            }
        }
        return true
    }

    private fun isInsideEffectsTemplateEditor(view: View): Boolean =
        findAncestorByClassName(view, "com.miui.keyguard.editor.edit.base.EffectsTemplateView") != null

    /**
     * Unified renderer for custom fonts (styleId >= 10000) and/or 3D tilted clocks (both custom
     * and built-in OEM fonts) when contour avoidance is inactive.
     * Supports empty-clip capture passes from LockscreenClockGlassHooks in SystemUI.
     */
    private fun drawCustomOrTiltedTimeView(
        view: View,
        timeViewClass: Class<*>,
        canvas: Canvas,
        customFontAxes: FontVariableAxesInfo?,
        isCustomFont: Boolean,
        tiltParams: ClockTilt3dParams?,
        applyVariationMethod: Method?,
        paintFirstInVariation: Boolean,
        simplifyPathMethod: Method?,
        paintFirstInSimplify: Boolean,
        setGlassEffectMethod: Method?,
        glassEffectField: Field?,
        glassClipField: Field?,
        setMiGlassClipMethod: Method?,
        setMiGlassMethod: Method?,
    ): Boolean {
        val text = findField(timeViewClass, "mText")?.get(view) as? String ?: return false
        if (text.isEmpty()) return false
        val paint = findField(timeViewClass, "textPaint")?.get(view) as? Paint ?: return false
        val textPath = findField(timeViewClass, "mTextPath")?.get(view) as? Path ?: return false
        val colonPath = findField(timeViewClass, "mColonPath")?.get(view) as? Path ?: return false
        val minuteOnlyPath = findField(timeViewClass, "mMinuteOnlyPath")?.get(view) as? Path ?: return false
        val textBounds = findField(timeViewClass, "mTextBounds")?.get(view) as? RectF ?: return false

        val weight = findField(timeViewClass, "weight")?.getFloat(view) ?: (customFontAxes?.weightDefault ?: 700f)
        val width = findField(timeViewClass, "width")?.getFloat(view) ?: (customFontAxes?.widthDefault ?: 100f)
        val height = findField(timeViewClass, "height")?.getFloat(view) ?: (customFontAxes?.heightDefault ?: 28f)
        val textSizePx = findField(timeViewClass, "textSizePx")?.getFloat(view) ?: 0f
        if (textSizePx <= 1f) return false

        val drawTextX = findField(timeViewClass, "mDrawTextX")?.getFloat(view) ?: 0f
        val drawTextY = findField(timeViewClass, "mDrawTextY")?.getFloat(view) ?: 0f
        val fontAlpha = findField(timeViewClass, "fontAlpha")?.getFloat(view) ?: 1f
        val colonAlpha = findField(timeViewClass, "mColonAlpha")?.getFloat(view) ?: 1f
        val colonSplitIndex = findField(timeViewClass, "mColonSplitIndex")?.getInt(view) ?: 0
        val colonAdvanceWidth = findField(timeViewClass, "mColonAdvanceWidth")?.getFloat(view) ?: 0f
        val fontStyle = findField(timeViewClass, "mFontStyle")?.getInt(view) ?: 21
        val isGlass = findField(timeViewClass, "isMiGlassEffectEnable")?.getBoolean(view) ?: false
        val glassData = findField(timeViewClass, "glassData")?.get(view) as? FloatArray

        val isEmptyClip = isCanvasEmptyClipped(canvas)
        val effectiveGlass = isGlass || (isEmptyClip && LockscreenClockLiquidGlassRenderer.enabled)

        if (isCustomFont) {
            val isHyperStandard = isHyperOsStandardClockFont(customFontAxes)
            if (!isHyperStandard) {
                val currentFeat = paint.fontFeatureSettings
                if (currentFeat == null || currentFeat.contains("ss01")) {
                    paint.fontFeatureSettings = if (currentFeat?.contains("tnum") == true) "lnum, tnum" else "lnum"
                }
            }
            applyCustomFontVariation(paint, customFontAxes, weight, width, height)
        } else {
            invokeApplyFontVariation(applyVariationMethod, paintFirstInVariation, paint, weight, width, height)
        }
        applyPaintGlassEffect(paint, isGlass, setGlassEffectMethod, glassEffectField)
        paint.textSize = textSizePx

        val splitActive = colonSplitIndex > 0 && colonAlpha < 1f
        val colonPos = text.indexOf(':')
        val shouldOpticalCenterColon = isCustomFont && !isHyperOsStandardClockFont(customFontAxes) && colonPos >= 0

        if (shouldOpticalCenterColon) {
            val zeroBounds = measureTextInkBounds(paint, "0")
            val digitCenterY = if (!zeroBounds.isEmpty) zeroBounds.centerY() else 0f
            val digitH = zeroBounds.height().coerceAtLeast(1f)

            val singleColonPath = Path()
            paint.getTextPath(":", 0, 1, 0f, 0f, singleColonPath)
            val colonInk = RectF()
            singleColonPath.computeBounds(colonInk, true)
            var colonDy = if (!zeroBounds.isEmpty && !colonInk.isEmpty) {
                digitCenterY - colonInk.centerY()
            } else 0f
            if (abs(colonDy) <= digitH * 0.03f) {
                colonDy = 0f
            } else {
                colonDy = colonDy.coerceIn(-digitH * 0.35f, digitH * 0.35f)
            }

            if (text == ":") {
                textPath.reset()
                textPath.addPath(singleColonPath)
                if (colonDy != 0f) textPath.offset(0f, colonDy)
            } else if (colonPos == 0) {
                val advColon = if (colonAdvanceWidth > 0f) colonAdvanceWidth else paint.measureText(":")
                colonPath.reset()
                colonPath.addPath(singleColonPath)
                if (colonDy != 0f) colonPath.offset(0f, colonDy)

                minuteOnlyPath.reset()
                if (text.length > 1) {
                    paint.getTextPath(text, 1, text.length, 0f, 0f, minuteOnlyPath)
                }

                textPath.reset()
                textPath.addPath(colonPath)
                if (text.length > 1) {
                    val shiftedMin = Path(minuteOnlyPath)
                    shiftedMin.offset(advColon, 0f)
                    textPath.addPath(shiftedMin)
                }
            } else {
                val beforeW = paint.measureText(text, 0, colonPos)
                val colonW = paint.measureText(text, colonPos, colonPos + 1)
                textPath.reset()
                val tmp = Path()
                paint.getTextPath(text, 0, colonPos, 0f, 0f, tmp)
                textPath.addPath(tmp)
                singleColonPath.offset(beforeW, colonDy)
                textPath.addPath(singleColonPath)
                if (colonPos + 1 < text.length) {
                    tmp.reset()
                    paint.getTextPath(text, colonPos + 1, text.length, beforeW + colonW, 0f, tmp)
                    textPath.addPath(tmp)
                }
                if (splitActive) {
                    colonPath.reset()
                    paint.getTextPath(text, 0, colonSplitIndex, 0f, 0f, colonPath)
                    minuteOnlyPath.reset()
                    paint.getTextPath(text, colonSplitIndex, text.length, 0f, 0f, minuteOnlyPath)
                }
            }
        } else {
            textPath.reset()
            paint.getTextPath(text, 0, text.length, 0f, 0f, textPath)
            if (splitActive) {
                colonPath.reset()
                paint.getTextPath(text, 0, colonSplitIndex, 0f, 0f, colonPath)
                minuteOnlyPath.reset()
                paint.getTextPath(text, colonSplitIndex, text.length, 0f, 0f, minuteOnlyPath)
            }
        }

        if (isCustomFont) {
            val scaleY = customTimeViewScaleY[view] ?: 1f
            if (scaleY != 1f) {
                val stretch = Matrix().apply { setScale(1f, scaleY) }
                textPath.transform(stretch)
                if (splitActive) {
                    colonPath.transform(stretch)
                    minuteOnlyPath.transform(stretch)
                }
            }
        }

        val needSimplify = effectiveGlass && (isCustomFont || tiltParams != null || fontStyle == 23 || fontStyle == 24 || fontStyle == 25)
        if (needSimplify && simplifyPathMethod != null) {
            invokeSimplifyPath(simplifyPathMethod, paintFirstInSimplify, paint, textPath)
            if (splitActive) {
                invokeSimplifyPath(simplifyPathMethod, paintFirstInSimplify, paint, colonPath)
                invokeSimplifyPath(simplifyPathMethod, paintFirstInSimplify, paint, minuteOnlyPath)
            }
        }

        val parentClockForTilt = if (tiltParams != null) {
            findAncestorByClassName(view, "com.miui.clock.allInOne.AllInOneBase")
        } else null
        var tiltBaseRect: RectF? = null
        var tiltProjectedRect: RectF? = null
        if (tiltParams != null) {
            textPath.computeBounds(textBounds, true)
            val canvasW = view.width.takeIf { it > 0 }?.toFloat()
                ?: view.resources.displayMetrics.widthPixels.toFloat().coerceAtLeast(1f)
            val canvasH = view.height.takeIf { it > 0 }?.toFloat()
                ?: view.resources.displayMetrics.heightPixels.toFloat().coerceAtLeast(1f)
            val clockRect = resolveClockRectForTilt(parentClockForTilt, drawTextX, drawTextY, textBounds, canvasW, canvasH)
            val density = view.resources.displayMetrics.density
            LockscreenClockTiltRenderer.applyAndPrepareExtrusion(
                view = view,
                clockRect = clockRect,
                canvasW = canvasW,
                params = tiltParams,
                drawTextX = drawTextX,
                drawTextY = drawTextY,
                fontAlpha = fontAlpha,
                splitActive = splitActive,
                colonAlpha = colonAlpha,
                colonAdvanceWidth = colonAdvanceWidth,
                textPath = textPath,
                colonPath = colonPath,
                minuteOnlyPath = minuteOnlyPath,
                bodyColor = paint.color,
                isGlass = effectiveGlass,
                density = density,
            )
            tiltBaseRect = clockRect
            tiltProjectedRect = LockscreenClockTiltRenderer.computeProjectedClockBounds(clockRect, canvasW, tiltParams, density)
        }

        textPath.computeBounds(textBounds, true)
        findField(timeViewClass, "textTop")?.setInt(view, (textBounds.top + drawTextY).toInt())

        if (tiltParams != null && parentClockForTilt != null && tiltBaseRect != null && tiltProjectedRect != null) {
            val inkBounds = RectF(textBounds).apply { offset(drawTextX, drawTextY) }
            if (!inkBounds.isEmpty && inkBounds.width() > 2f && inkBounds.height() > 2f) {
                tiltProjectedRect.top = min(tiltProjectedRect.top, inkBounds.top)
                tiltProjectedRect.bottom = max(tiltProjectedRect.bottom, inkBounds.bottom)
            }
            LockscreenClockTiltRenderer.recordTiltedClockBounds(parentClockForTilt, tiltProjectedRect)
            applyDateAndSignatureTiltAvoidance(parentClockForTilt, tiltBaseRect, tiltProjectedRect, postToHandler = true)
        }

        if (isEmptyClip) {
            // Outer LockscreenClockGlassHooks owns drawing Liquid Glass on the unclipped canvas.
            return true
        }

        LockscreenClockLiquidGlassRenderer.ensureSynced(view.context)
        val useLiquidGlass = LockscreenClockLiquidGlassRenderer.isActiveForView(view, isGlass)
        if (!useLiquidGlass && isGlass && glassData != null) {
            val clipRect = RectF(textBounds)
            clipRect.offset(drawTextX, drawTextY)
            invokeGlassClip(
                view = view,
                left = clipRect.left - 50f,
                top = clipRect.top - 50f,
                right = clipRect.right + 50f,
                bottom = clipRect.bottom + 50f,
                glassClipField = glassClipField,
                setMiGlassClipMethod = setMiGlassClipMethod,
            )
            runCatching { setMiGlassMethod?.invoke(null, view, glassData) }
        }

        if (glassData != null && glassData.size > 20) {
            paint.strokeWidth = glassData[19]
            paint.strokeMiter = glassData[20]
        }

        if (useLiquidGlass) {
            LockscreenClockLiquidGlassRenderer.drawFromCustomDraw(
                view = view,
                canvas = canvas,
                drawTextX = drawTextX,
                drawTextY = drawTextY,
                fontAlpha = fontAlpha,
                splitActive = splitActive,
                colonAlpha = colonAlpha,
                colonAdvanceWidth = colonAdvanceWidth,
                textPath = textPath,
                colonPath = colonPath,
                minuteOnlyPath = minuteOnlyPath,
                glassData = glassData,
                textKey = text + LockscreenClockTiltRenderer.tiltKeySuffix(view),
            )
        } else {
            val saveCount = canvas.save()
            try {
                if (!splitActive) {
                    paint.alpha = (fontAlpha * 255f).roundToInt().coerceIn(0, 255)
                    canvas.translate(drawTextX, drawTextY)
                    canvas.drawPath(textPath, paint)
                } else {
                    canvas.translate(drawTextX, drawTextY)
                    if (colonAlpha > 0f) {
                        paint.alpha = (fontAlpha * colonAlpha * 255f).roundToInt().coerceIn(0, 255)
                        canvas.drawPath(colonPath, paint)
                    }
                    paint.alpha = (fontAlpha * 255f).roundToInt().coerceIn(0, 255)
                    canvas.translate(colonAdvanceWidth, 0f)
                    canvas.drawPath(minuteOnlyPath, paint)
                }
            } finally {
                canvas.restoreToCount(saveCount)
            }
        }
        LockscreenClockStrokeRenderer.updateFromCustomDraw(
            view = view,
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
        return true
    }

    /**
     * Unified logical-canvas per-glyph contour avoidance:
     * - Strictly obeys the user's chosen clock box length (no digit EVER stretches past userBottom).
     * - Works identically in both AOD Editor (scaled preview card) and SystemUI Lockscreen because
     *   both use TimeView's unscaled logical viewport dimensions (view.width x view.height).
     * - Uses calibrated per-font HGHT shortening (<= baseHght) with 1-step measured-bounds refinement
     *   to keep stroke weights uniform and prevent broken/morphed glyphs on thin/MiHaus fonts.
     */
    private fun drawContourAvoidedTimeView(
        view: View,
        timeViewClass: Class<*>,
        canvas: Canvas,
        contour: SubjectContourProfile,
        customFontAxes: FontVariableAxesInfo?,
        isCustomFont: Boolean,
        tiltParams: ClockTilt3dParams?,
        applyVariationMethod: Method?,
        paintFirstInVariation: Boolean,
        simplifyPathMethod: Method?,
        paintFirstInSimplify: Boolean,
        setGlassEffectMethod: Method?,
        glassEffectField: Field?,
        glassClipField: Field?,
        setMiGlassClipMethod: Method?,
        setMiGlassMethod: Method?,
    ): Boolean {
        val text = findField(timeViewClass, "mText")?.get(view) as? String ?: return false
        if (text.isEmpty()) return false
        val paint = findField(timeViewClass, "textPaint")?.get(view) as? Paint ?: return false
        val textPath = findField(timeViewClass, "mTextPath")?.get(view) as? Path ?: return false
        val colonPath = findField(timeViewClass, "mColonPath")?.get(view) as? Path ?: return false
        val minuteOnlyPath = findField(timeViewClass, "mMinuteOnlyPath")?.get(view) as? Path ?: return false
        val textBounds = findField(timeViewClass, "mTextBounds")?.get(view) as? RectF ?: return false

        val weight = findField(timeViewClass, "weight")?.getFloat(view) ?: 700f
        val width = findField(timeViewClass, "width")?.getFloat(view) ?: 100f
        val baseHght = findField(timeViewClass, "height")?.getFloat(view) ?: 28f
        val textSizePx = findField(timeViewClass, "textSizePx")?.getFloat(view) ?: 0f
        if (textSizePx <= 1f) return false

        // Use TimeView's own logical full-screen canvas size so Editor & SystemUI match 1:1
        val canvasW = view.width.takeIf { it > 0 }?.toFloat()
            ?: view.resources.displayMetrics.widthPixels.toFloat().coerceAtLeast(1f)
        val canvasH = view.height.takeIf { it > 0 }?.toFloat()
            ?: view.resources.displayMetrics.heightPixels.toFloat().coerceAtLeast(1f)

        val drawTextX = findField(timeViewClass, "mDrawTextX")?.getFloat(view) ?: 0f
        val drawTextY = findField(timeViewClass, "mDrawTextY")?.getFloat(view) ?: 0f
        val fontAlpha = findField(timeViewClass, "fontAlpha")?.getFloat(view) ?: 1f
        val colonAlpha = findField(timeViewClass, "mColonAlpha")?.getFloat(view) ?: 1f
        val colonSplitIndex = findField(timeViewClass, "mColonSplitIndex")?.getInt(view) ?: 0
        val colonAdvanceWidth = findField(timeViewClass, "mColonAdvanceWidth")?.getFloat(view) ?: 0f
        val fontStyle = findField(timeViewClass, "mFontStyle")?.getInt(view) ?: 21
        val isGlass = findField(timeViewClass, "isMiGlassEffectEnable")?.getBoolean(view) ?: false
        val glassData = findField(timeViewClass, "glassData")?.get(view) as? FloatArray

        // Include any horizontal translationX on TimeView / parent AllInOneBase for exact X alignment
        val parentClock = findAncestorByClassName(view, "com.miui.clock.allInOne.AllInOneBase")
        val extraTx = view.translationX + (parentClock?.translationX ?: 0f)

        applyPaintGlassEffect(paint, isGlass, setGlassEffectMethod, glassEffectField)
        paint.textSize = textSizePx
        val supportsHghtAxis = !isCustomFont || (customFontAxes?.hasHeightAxis == true)

        if (isCustomFont) {
            if (!isHyperOsStandardClockFont(customFontAxes)) {
                val currentFeat = paint.fontFeatureSettings
                if (currentFeat == null || currentFeat.contains("ss01")) {
                    paint.fontFeatureSettings = if (currentFeat?.contains("tnum") == true) "lnum, tnum" else "lnum"
                }
            }
            applyCustomFontVariation(paint, customFontAxes, weight, width, baseHght)
        } else {
            invokeApplyFontVariation(applyVariationMethod, paintFirstInVariation, paint, weight, width, baseHght)
        }

        // Measure reference digit "0" at base params so mHourView & mMinuteView share an identical top & max height
        val refPath = Path()
        val refBounds = RectF()
        paint.getTextPath("0", 0, 1, 0f, 0f, refPath)
        refPath.computeBounds(refBounds, true)
        val customScaleY = if (isCustomFont) customTimeViewScaleY[view] ?: 1f else 1f
        val refTop = refBounds.top * customScaleY
        val baseDigitHeight = (refBounds.height() * customScaleY).coerceAtLeast(24f)

        val clockTopInCanvas = drawTextY + refTop
        // STRICT ceiling: never stretch below the user's dragged clock box bottom!
        val userClockBottom = clockTopInCanvas + baseDigitHeight

        fun measureAxisHeight(coordinate: Float): Float {
            if (isCustomFont) {
                applyCustomFontVariation(paint, customFontAxes, weight, width, coordinate)
            } else {
                invokeApplyFontVariation(applyVariationMethod, paintFirstInVariation, paint, weight, width, coordinate)
            }
            refPath.reset()
            paint.getTextPath("0", 0, 1, 0f, 0f, refPath)
            refPath.computeBounds(refBounds, true)
            return (refBounds.height() * customScaleY).coerceAtLeast(16f)
        }
        var shortestCoordinate = baseHght
        var minAxisHeight = baseDigitHeight
        if (supportsHghtAxis) {
            val candidates = if (isCustomFont && customFontAxes != null) {
                floatArrayOf(customFontAxes.heightMin, customFontAxes.heightMax)
            } else {
                floatArrayOf(10f)
            }
            for (coordinate in candidates) {
                if (abs(coordinate - baseHght) <= 0.001f || (!isCustomFont && coordinate >= baseHght)) continue
                val candidateHeight = measureAxisHeight(coordinate)
                if (candidateHeight < minAxisHeight) {
                    shortestCoordinate = coordinate
                    minAxisHeight = candidateHeight
                }
            }
            if (isCustomFont) {
                applyCustomFontVariation(paint, customFontAxes, weight, width, baseHght)
            } else {
                invokeApplyFontVariation(applyVariationMethod, paintFirstInVariation, paint, weight, width, baseHght)
            }
        }

        // Compute per-character advance widths at base variation
        val advances = FloatArray(text.length)
        paint.getTextWidths(text, advances)

        val density = view.resources.displayMetrics.density
        val marginPx = 12f * density
        // Keep shortened digits comfortably legible (at least 42% of user box height and >= 46dp)
        val minAllowedHeight = min(baseDigitHeight, max(baseDigitHeight * 0.42f, 46f * density))

        // Check whether ANY part of the full clock box actually intersects the subject silhouette
        val fullClockSpan = resolveFullClockHorizontalSpan(parentClock, drawTextX + extraTx, advances.sum(), canvasW)
        val spanSubjectY = contour.percentileYInRange(
            (fullClockSpan.first / canvasW).coerceIn(0f, 1f),
            (fullClockSpan.second / canvasW).coerceIn(0f, 1f),
            percentile = 0.08f,
        ) * canvasH
        if (spanSubjectY < clockTopInCanvas + 36f * density) {
            // Subject occupies the very top of the clock -> fall back to unmodified OEM clock
            return false
        }
        if (spanSubjectY - marginPx >= userClockBottom) {
            // User's clock box is already completely above the subject -> zero distortion needed!
            return false
        }

        // Compute per-character target heights strictly within [minAllowedHeight, baseDigitHeight]
        val charTargets = FloatArray(text.length)
        var anyShortened = false
        var cursorX = 0f
        for (idx in text.indices) {
            val adv = advances[idx]
            val charLeft = drawTextX + extraTx + cursorX
            // Sample the inner core [14%..86%] of each digit using 15th percentile to avoid choppy edge spikes
            val inset = adv * 0.14f
            val subY = contour.percentileYInRange(
                ((charLeft + inset) / canvasW).coerceIn(0f, 1f),
                ((charLeft + adv - inset) / canvasW).coerceIn(0f, 1f),
                percentile = 0.15f,
            ) * canvasH
            val desiredBottom = min(userClockBottom, subY - marginPx)
            val targetH = (desiredBottom - clockTopInCanvas).coerceIn(minAllowedHeight, baseDigitHeight)
            if (targetH < baseDigitHeight - 2f) {
                anyShortened = true
            }
            charTargets[idx] = targetH
            cursorX += adv
        }

        if (!anyShortened) {
            return false
        }

        // Smooth colon against adjacent digits so it stays cleanly lifted above peaks
        for (idx in text.indices) {
            if (text[idx] == ':') {
                val leftNeighborH = if (idx > 0) charTargets[idx - 1] else {
                    val probeW = advances[idx].coerceAtLeast(16f) * 1.6f
                    val subY = contour.percentileYInRange(
                        ((drawTextX + extraTx - probeW) / canvasW).coerceIn(0f, 1f),
                        ((drawTextX + extraTx) / canvasW).coerceIn(0f, 1f),
                        percentile = 0.15f,
                    ) * canvasH
                    (min(userClockBottom, subY - marginPx) - clockTopInCanvas)
                        .coerceIn(minAllowedHeight, baseDigitHeight)
                }
                val rightNeighborH = if (idx + 1 < text.length) charTargets[idx + 1] else leftNeighborH
                val neighborCap = (leftNeighborH + rightNeighborH) * 0.5f
                charTargets[idx] = min(charTargets[idx], neighborCap).coerceIn(minAllowedHeight, baseDigitHeight)
            }
        }

        // Build combined Path (plus split colon/minute paths when colon fade animation is active)
        textPath.reset()
        val splitActive = colonSplitIndex > 0 && colonAlpha < 1f
        if (splitActive) {
            colonPath.reset()
            minuteOnlyPath.reset()
        }

        val charPath = Path()
        val charBounds = RectF()
        val transformMatrix = Matrix()
        cursorX = 0f

        for (idx in text.indices) {
            val ch = text[idx]
            val targetH = charTargets[idx]
            charPath.reset()

            if (isCustomFont && shortestCoordinate != baseHght) {
                val coordinate = if (ch == ':') baseHght else fitVariationAxis(baseHght, shortestCoordinate) { height ->
                    applyCustomFontVariation(paint, customFontAxes, weight, width, height)
                    charPath.reset()
                    paint.getTextPath(text, idx, idx + 1, 0f, 0f, charPath)
                    charPath.computeBounds(charBounds, true)
                    charBounds.height() * customScaleY <= targetH
                }
                applyCustomFontVariation(paint, customFontAxes, weight, width, coordinate)
                charPath.reset()
                paint.getTextPath(text, idx, idx + 1, 0f, 0f, charPath)
                charPath.computeBounds(charBounds, true)
            } else if (!isCustomFont && shortestCoordinate != baseHght) {
                val spanH = (baseDigitHeight - minAxisHeight).coerceAtLeast(1f)
                val t = ((targetH - minAxisHeight) / spanH).coerceIn(0f, 1f)
                val chosenHght = shortestCoordinate + t * (baseHght - shortestCoordinate)
                invokeApplyFontVariation(applyVariationMethod, paintFirstInVariation, paint, weight, width, chosenHght)
                paint.getTextPath(text, idx, idx + 1, 0f, 0f, charPath)
                charPath.computeBounds(charBounds, true)

                // Single refinement pass if font curve is non-linear (e.g. piecewise slope at HGHT=50)
                if (ch != ':' && !charBounds.isEmpty && charBounds.height() > 1f &&
                    targetH >= minAxisHeight && abs(charBounds.height() * customScaleY - targetH) > 4f
                ) {
                    val errRatio = targetH / (charBounds.height() * customScaleY)
                    val refined = (chosenHght * errRatio).coerceIn(shortestCoordinate, baseHght)
                    if (abs(refined - chosenHght) > 0.3f) {
                        invokeApplyFontVariation(applyVariationMethod, paintFirstInVariation, paint, weight, width, refined)
                        charPath.reset()
                        paint.getTextPath(text, idx, idx + 1, 0f, 0f, charPath)
                        charPath.computeBounds(charBounds, true)
                    }
                }
            } else {
                paint.getTextPath(text, idx, idx + 1, 0f, 0f, charPath)
                charPath.computeBounds(charBounds, true)
            }

            if (customScaleY != 1f) {
                transformMatrix.setScale(1f, customScaleY)
                charPath.transform(transformMatrix)
                charPath.computeBounds(charBounds, true)
            }

            if (!charBounds.isEmpty && charBounds.height() > 1f) {
                if (ch == ':') {
                    val actualH = charBounds.height()
                    val maxColonH = targetH * 0.72f
                    val scaleY = if (actualH > maxColonH) (maxColonH / actualH).coerceIn(0.65f, 1f) else 1f
                    transformMatrix.reset()
                    if (scaleY < 0.99f) {
                        transformMatrix.setScale(1f, scaleY, 0f, charBounds.top)
                        charPath.transform(transformMatrix)
                        charPath.computeBounds(charBounds, true)
                    }
                    val desiredColonTop = refTop + (targetH - charBounds.height()) * 0.45f
                    transformMatrix.reset()
                    transformMatrix.setTranslate(cursorX, desiredColonTop - charBounds.top)
                    charPath.transform(transformMatrix)
                } else {
                    val actualH = charBounds.height()
                    val ratio = targetH / actualH
                    // Only apply gentle corrective scaleY if targetH fell below hghtMin (or for static fonts)
                    val scaleY = if (supportsHghtAxis) {
                        if (ratio < 0.97f) ratio.coerceIn(0.72f, 1f)
                        else if (!isCustomFont && ratio > 1.03f) ratio.coerceIn(1f, 1.06f)
                        else 1f
                    } else {
                        ratio.coerceIn(0.68f, 1f)
                    }
                    transformMatrix.reset()
                    if (abs(scaleY - 1f) > 0.01f) {
                        transformMatrix.setScale(1f, scaleY, 0f, charBounds.top)
                        charPath.transform(transformMatrix)
                        charPath.computeBounds(charBounds, true)
                    }
                    // Pin top of every digit cleanly to refTop
                    transformMatrix.reset()
                    transformMatrix.setTranslate(cursorX, refTop - charBounds.top)
                    charPath.transform(transformMatrix)
                }
            }

            textPath.addPath(charPath)
            if (splitActive) {
                if (idx < colonSplitIndex) {
                    colonPath.addPath(charPath)
                } else {
                    val shifted = Path(charPath)
                    shifted.offset(-colonAdvanceWidth, 0f)
                    minuteOnlyPath.addPath(shifted)
                }
            }
            cursorX += advances[idx]
        }

        if (supportsHghtAxis) {
            if (isCustomFont) {
                applyCustomFontVariation(paint, customFontAxes, weight, width, baseHght)
            } else {
                invokeApplyFontVariation(applyVariationMethod, paintFirstInVariation, paint, weight, width, baseHght)
            }
        }

        val isEmptyClip = isCanvasEmptyClipped(canvas)
        val effectiveGlass = isGlass || (isEmptyClip && LockscreenClockLiquidGlassRenderer.enabled)
        val needSimplify = effectiveGlass && (isCustomFont || tiltParams != null || fontStyle == 23 || fontStyle == 24 || fontStyle == 25)
        if (needSimplify && simplifyPathMethod != null) {
            invokeSimplifyPath(simplifyPathMethod, paintFirstInSimplify, paint, textPath)
            if (splitActive) {
                invokeSimplifyPath(simplifyPathMethod, paintFirstInSimplify, paint, colonPath)
                invokeSimplifyPath(simplifyPathMethod, paintFirstInSimplify, paint, minuteOnlyPath)
            }
        }

        var tiltBaseRect: RectF? = null
        var tiltProjectedRect: RectF? = null
        if (tiltParams != null) {
            textPath.computeBounds(textBounds, true)
            val clockRect = resolveClockRectForTilt(parentClock, drawTextX, drawTextY, textBounds, canvasW, canvasH)
            LockscreenClockTiltRenderer.applyAndPrepareExtrusion(
                view = view,
                clockRect = clockRect,
                canvasW = canvasW,
                params = tiltParams,
                drawTextX = drawTextX,
                drawTextY = drawTextY,
                fontAlpha = fontAlpha,
                splitActive = splitActive,
                colonAlpha = colonAlpha,
                colonAdvanceWidth = colonAdvanceWidth,
                textPath = textPath,
                colonPath = colonPath,
                minuteOnlyPath = minuteOnlyPath,
                bodyColor = paint.color,
                isGlass = effectiveGlass,
                density = density,
            )
            tiltBaseRect = clockRect
            tiltProjectedRect = LockscreenClockTiltRenderer.computeProjectedClockBounds(clockRect, canvasW, tiltParams, density)
        }

        textPath.computeBounds(textBounds, true)
        findField(timeViewClass, "textTop")?.setInt(view, (textBounds.top + drawTextY).toInt())

        if (tiltParams != null && parentClock != null && tiltBaseRect != null && tiltProjectedRect != null) {
            val inkBounds = RectF(textBounds).apply { offset(drawTextX, drawTextY) }
            if (!inkBounds.isEmpty && inkBounds.width() > 2f && inkBounds.height() > 2f) {
                tiltProjectedRect.top = min(tiltProjectedRect.top, inkBounds.top)
                tiltProjectedRect.bottom = max(tiltProjectedRect.bottom, inkBounds.bottom)
            }
            LockscreenClockTiltRenderer.recordTiltedClockBounds(parentClock, tiltProjectedRect)
            applyDateAndSignatureTiltAvoidance(parentClock, tiltBaseRect, tiltProjectedRect, postToHandler = true)
        }

        if (isEmptyClip) {
            return true
        }

        LockscreenClockLiquidGlassRenderer.ensureSynced(view.context)
        val useLiquidGlass = LockscreenClockLiquidGlassRenderer.isActiveForView(view, isGlass)
        if (!useLiquidGlass && isGlass && glassData != null) {
            val clipRect = RectF(textBounds)
            clipRect.offset(drawTextX, drawTextY)
            invokeGlassClip(
                view = view,
                left = clipRect.left - 50f,
                top = clipRect.top - 50f,
                right = clipRect.right + 50f,
                bottom = clipRect.bottom + 50f,
                glassClipField = glassClipField,
                setMiGlassClipMethod = setMiGlassClipMethod,
            )
            runCatching { setMiGlassMethod?.invoke(null, view, glassData) }
        }

        if (glassData != null && glassData.size > 20) {
            paint.strokeWidth = glassData[19]
            paint.strokeMiter = glassData[20]
        }

        if (useLiquidGlass) {
            LockscreenClockLiquidGlassRenderer.drawFromCustomDraw(
                view = view,
                canvas = canvas,
                drawTextX = drawTextX,
                drawTextY = drawTextY,
                fontAlpha = fontAlpha,
                splitActive = splitActive,
                colonAlpha = colonAlpha,
                colonAdvanceWidth = colonAdvanceWidth,
                textPath = textPath,
                colonPath = colonPath,
                minuteOnlyPath = minuteOnlyPath,
                glassData = glassData,
                textKey = text + LockscreenClockTiltRenderer.tiltKeySuffix(view),
            )
        } else {
            val saveCount = canvas.save()
            try {
                if (!splitActive) {
                    paint.alpha = (fontAlpha * 255f).roundToInt().coerceIn(0, 255)
                    canvas.translate(drawTextX, drawTextY)
                    canvas.drawPath(textPath, paint)
                } else {
                    canvas.translate(drawTextX, drawTextY)
                    if (colonAlpha > 0f) {
                        paint.alpha = (fontAlpha * colonAlpha * 255f).roundToInt().coerceIn(0, 255)
                        canvas.drawPath(colonPath, paint)
                    }
                    paint.alpha = (fontAlpha * 255f).roundToInt().coerceIn(0, 255)
                    canvas.translate(colonAdvanceWidth, 0f)
                    canvas.drawPath(minuteOnlyPath, paint)
                }
            } finally {
                canvas.restoreToCount(saveCount)
            }
        }
        LockscreenClockStrokeRenderer.updateFromCustomDraw(
            view = view,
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
        return true
    }

    private fun resolveFullClockHorizontalSpan(
        allInOneBase: View?,
        fallbackLeft: Float,
        fallbackWidth: Float,
        canvasWidth: Float,
    ): Pair<Float, Float> {
        if (allInOneBase != null) {
            val rect = runCatching {
                findField(allInOneBase.javaClass, "mClockViewRect")?.get(allInOneBase) as? Rect
            }.getOrNull()
            if (rect != null && rect.width() > 0) {
                val tx = allInOneBase.translationX
                val l = (rect.left + tx).coerceIn(0f, canvasWidth)
                val r = (rect.right + tx).coerceIn(l + 1f, canvasWidth)
                return l to r
            }
        }
        val left = (fallbackLeft - fallbackWidth * 0.4f).coerceIn(0f, canvasWidth)
        val right = (fallbackLeft + fallbackWidth * 1.4f).coerceIn(left + 1f, canvasWidth)
        return left to right
    }

    // =========================================================================
    // 4. SystemUI Depth Conflict Suppression & Contour Mask Loading
    // =========================================================================

    private fun installSystemUiDepthConflictHooks(
        classLoader: ClassLoader,
        preferences: SharedPreferences,
    ) {
        runCatching {
            val interactorClass = classLoader.loadClass("com.android.keyguard.depth.KeyguardDepthInteractor")
            interactorClass.declaredMethods
                .filter {
                    it.name in setOf(
                        "updateDeductedImageView",
                        "updateAvoidStatus",
                        "updateDepthViewVisibility",
                        "setActualDisplayDepth",
                    )
                }
                .forEachIndexed { idx, method ->
                    method.isAccessible = true
                    module.hookDeoptimized(method)
                        .setExceptionMode(ExceptionMode.PROTECTIVE)
                        .setId("lockscreen-clock-avoid-depth-interactor:${method.name}:$idx")
                        .intercept { chain ->
                            val interactor = chain.thisObject
                            sysUiDepthInteractorRef = WeakReference(interactor)
                            val ctx = runCatching {
                                findField(interactorClass, "context")?.get(interactor) as? Context
                            }.getOrNull()
                            val result = chain.proceed()
                            if (isClockAvoidanceModuleEnabled(preferences) &&
                                ctx != null &&
                                isSystemUiCurrentWallpaperAvoidanceEnabled(ctx)
                            ) {
                                suppressSystemUiDepthForeground(interactor)
                                scheduleSystemUiContourReload(ctx, force = false)
                            }
                            result
                        }
                }
        }.onFailure { err ->
            HookModuleLogger.log(module, Log.DEBUG, logTag, "KeyguardDepthInteractor hook partial/skipped", err)
        }

        runCatching {
            val panelClass = classLoader.loadClass("com.android.keyguard.panel.KeyguardPanelViewController")
            panelClass.declaredMethods
                .filter { it.name == "updateShowDepthState" }
                .forEachIndexed { idx, method ->
                    method.isAccessible = true
                    module.hookDeoptimized(method)
                        .setExceptionMode(ExceptionMode.PROTECTIVE)
                        .setId("lockscreen-clock-avoid-panel-depth:$idx")
                        .intercept { chain ->
                            val result = chain.proceed()
                            val panel = chain.thisObject
                            val interactor = runCatching {
                                findField(panelClass, "keyguardDepthInteractor")?.get(panel)
                            }.getOrNull()
                            if (interactor != null) {
                                sysUiDepthInteractorRef = WeakReference(interactor)
                                val ctx = runCatching {
                                    findField(interactor.javaClass, "context")?.get(interactor) as? Context
                                }.getOrNull()
                                if (isClockAvoidanceModuleEnabled(preferences) &&
                                    ctx != null &&
                                    isSystemUiCurrentWallpaperAvoidanceEnabled(ctx)
                                ) {
                                    suppressSystemUiDepthForeground(interactor)
                                    scheduleSystemUiContourReload(ctx, force = false)
                                }
                            }
                            result
                        }
                }
        }.onFailure { err ->
            HookModuleLogger.log(module, Log.DEBUG, logTag, "KeyguardPanelViewController depth hook skipped", err)
        }
    }

    private fun suppressSystemUiDepthForeground(interactor: Any) {
        runCatching {
            listOf("deductedImageView", "mDeductedImageView", "foregroundTextureView", "keyguardForegroundLayer").forEach { fieldName ->
                val v = findField(interactor.javaClass, fieldName)?.get(interactor) as? View
                if (v != null && v.visibility != View.GONE) {
                    v.visibility = View.GONE
                    v.alpha = 0f
                }
            }
            val holder = findField(interactor.javaClass, "videoDepthSurfaceHolder")?.get(interactor)
            if (holder != null) {
                val fg = findField(holder.javaClass, "foregroundTextureView")?.get(holder) as? View
                if (fg != null) {
                    fg.visibility = View.GONE
                    fg.alpha = 0f
                }
            }
        }
    }

    private fun restoreSystemUiDepthForeground(interactor: Any) {
        runCatching {
            val depthEnabled = findField(interactor.javaClass, "depthEffectEnableInner")
                ?.getBoolean(interactor) ?: false
            if (depthEnabled) {
                findField(interactor.javaClass, "deductedImageView")?.get(interactor)?.let { v ->
                    if (v is View) {
                        v.visibility = View.VISIBLE
                        v.alpha = 1f
                    }
                }
            }
            interactor.javaClass.declaredMethods
                .firstOrNull { it.name == "updateDeductedImageView" && it.parameterCount == 0 }
                ?.apply { isAccessible = true }
                ?.invoke(interactor)
        }
    }

    private fun ensureSystemUiObserverRegistered(context: Context, preferences: SharedPreferences) {
        if (sysUiObserverRegistered) return
        sysUiObserverRegistered = true
        val appContext = context.applicationContext ?: context
        sysUiContextRef = WeakReference(appContext)
        runCatching {
            val observer = object : ContentObserver(mainHandler) {
                override fun onChange(selfChange: Boolean) {
                    cachedTemplateJson = null
                    val avoidActive = isClockAvoidanceModuleEnabled(preferences) &&
                        isSystemUiCurrentWallpaperAvoidanceEnabled(appContext)
                    val interactor = sysUiDepthInteractorRef?.get()
                    if (avoidActive) {
                        interactor?.let(::suppressSystemUiDepthForeground)
                        scheduleSystemUiContourReload(appContext, force = true)
                    } else {
                        interactor?.let(::restoreSystemUiDepthForeground)
                        invalidateTrackedTimeViews(activeSystemUiTimeViews)
                    }
                }
            }
            val cr = appContext.contentResolver
            cr.registerContentObserver(
                Settings.System.getUriFor(KEY_LOCKSCREEN_CLOCK_HORIZONTAL_ENABLED_SYSTEM),
                false,
                observer,
            )
            cr.registerContentObserver(
                Settings.System.getUriFor(KEY_LOCKSCREEN_CLOCK_HORIZONTAL_OFFSET),
                false,
                observer,
            )
            cr.registerContentObserver(
                Settings.Secure.getUriFor("constant_template_editor_info"),
                false,
                observer,
            )
            cr.registerContentObserver(
                Settings.Secure.getUriFor("wallpaper_effect_type_2"),
                false,
                observer,
            )
        }
        scheduleSystemUiContourReload(appContext, force = true)
    }

    private fun resolveSystemUiContour(context: Context): SubjectContourProfile? {
        val current = sysUiContour
        val candidatePath = resolveCropSubjectPath(context)
        if (candidatePath != null) {
            val file = File(candidatePath)
            val mtime = if (file.isFile) file.lastModified() else -1L
            if (current == null || sysUiCropPathLoaded != candidatePath || sysUiCropMtimeLoaded != mtime) {
                scheduleSystemUiContourReload(context, force = false)
            }
        }
        return sysUiContour
    }

    private fun resolveCropSubjectPath(context: Context): String? {
        val fromSettings = runCatching {
            val raw = Settings.Secure.getString(context.contentResolver, "constant_template_editor_info")
                ?.takeIf { it.isNotBlank() }
                ?: Settings.Secure.getString(context.contentResolver, "constant_lockscreen_info")
            if (raw.isNullOrBlank()) return@runCatching null
            val root = JSONObject(raw)
            val lock = root.optJSONObject("lockscreenInfo") ?: root
            val wp = lock.optJSONObject("wallpaperInfo")
            wp?.optString("cropSubject")?.takeIf { it.isNotBlank() && File(it).isFile }
        }.getOrNull()
        if (fromSettings != null) return fromSettings

        val uid = runCatching {
            UserHandle::class.java.getMethod("myUserId").invoke(null) as? Int
        }.getOrDefault(0) ?: 0
        val canonical = "/data/system/theme_magic/users/$uid/wallpaper/crop_subject"
        return canonical.takeIf { File(it).isFile }
    }

    private fun scheduleSystemUiContourReload(context: Context, force: Boolean) {
        bgExecutor.execute {
            runCatching {
                val path = resolveCropSubjectPath(context)
                if (path == null) {
                    sysUiContour = null
                    sysUiCropPathLoaded = ""
                    sysUiCropMtimeLoaded = -1L
                    mainHandler.post { invalidateTrackedTimeViews(activeSystemUiTimeViews) }
                    return@runCatching
                }
                val file = File(path)
                val mtime = file.lastModified()
                if (!force && sysUiCropPathLoaded == path && sysUiCropMtimeLoaded == mtime && sysUiContour != null) {
                    return@runCatching
                }
                val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(path, opts)
                if (opts.outWidth <= 0 || opts.outHeight <= 0) return@runCatching
                val sample = max(1, min(opts.outWidth / 240, opts.outHeight / 420))
                val decodeOpts = BitmapFactory.Options().apply {
                    inSampleSize = sample
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                }
                val bmp = BitmapFactory.decodeFile(path, decodeOpts) ?: return@runCatching
                try {
                    val profile = SubjectContourProfile.fromBitmap(bmp, null, bmp.width, bmp.height)
                    sysUiContour = profile
                    sysUiCropPathLoaded = path
                    sysUiCropMtimeLoaded = mtime
                } finally {
                    bmp.recycle()
                }
                mainHandler.post { invalidateTrackedTimeViews(activeSystemUiTimeViews) }
            }.onFailure { err ->
                HookModuleLogger.log(module, Log.DEBUG, logTag, "SystemUI contour reload failed", err)
            }
        }
    }

    // =========================================================================
    // 5. AOD & ThemeManager Font Tab Switch Injection
    //    - Clock Avoidance (gated by module switch, state stored per-wallpaper)
    //    - 3D Tilted Clock + sliders (gated by module switch, state stored per-wallpaper)
    //    - Unlock Horizontal Clock Move
    // =========================================================================

    private fun installAodFontTabSwitchHooks(
        classLoader: ClassLoader,
        preferences: SharedPreferences,
        scope: String,
    ) {
        runCatching {
            val fontFilterClass = classLoader.loadClass("com.miui.keyguard.editor.view.FontFilterView")
            val initBase = fontFilterClass.declaredMethods.firstOrNull {
                it.name == "initBaseConfig" && it.parameterCount == 2
            } ?: return@runCatching
            initBase.isAccessible = true
            module.hookDeoptimized(initBase)
                .setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("aod-font-tab-switches:$scope")
                .intercept { chain ->
                    val result = chain.proceed()
                    val filterView = chain.thisObject as? ViewGroup ?: return@intercept result
                    val target = chain.getArg(0)?.toString().orEmpty()
                    if (target == "SECONDARY_PART") {
                        filterView.findViewWithTag<View>(INJECTED_AVOID_ROW_TAG)?.visibility = View.GONE
                        filterView.findViewWithTag<View>(INJECTED_TILT_ROW_TAG)?.visibility = View.GONE
                        filterView.findViewWithTag<View>(INJECTED_TILT_SLIDERS_TAG)?.visibility = View.GONE
                        filterView.findViewWithTag<View>(INJECTED_HORIZONTAL_ROW_TAG)?.visibility = View.GONE
                        filterView.findViewWithTag<View>(INJECTED_COMPONENT_ROW_FOLLOW_TAG)?.visibility = View.GONE
                        filterView.findViewWithTag<View>(INJECTED_FULL_AOD_KEEP_TILT_TAG)?.visibility = View.GONE
                        return@intercept result
                    }

                    val wpExtraFlag = readEditorExtraFlag(filterView)
                    val avoidModuleOn = isClockAvoidanceModuleEnabled(preferences)
                    val avoidChecked = LockscreenClockExtraFlags.isAvoidanceEnabled(wpExtraFlag)
                    val tiltModuleOn = isClockTilt3dModuleEnabled(preferences)
                    val tiltChecked = LockscreenClockExtraFlags.isTilt3dEnabled(wpExtraFlag)
                    val tiltParams = LockscreenClockExtraFlags.readTiltParams(wpExtraFlag)

                    val container = findField(filterView.javaClass, "fontFilterContainer")?.get(filterView) as? LinearLayout
                        ?: return@intercept result

                    // Row 1: Clock Avoidance (only visible when module switch is ON)
                    if (avoidModuleOn) {
                        injectOrUpdateSwitchRow(
                            filterView = filterView,
                            classLoader = classLoader,
                            rowTag = INJECTED_AVOID_ROW_TAG,
                            label = localizedClockAvoidanceLabel(),
                            checked = avoidChecked,
                            registry = aodAvoidSwitches,
                            insertAfterTag = null,
                            onToggle = { enabled -> onAodClockAvoidanceToggled(filterView, enabled) },
                        )
                    } else {
                        container.findViewWithTag<View>(INJECTED_AVOID_ROW_TAG)?.visibility = View.GONE
                    }

                    // Row 2: 3D Tilted Clock + collapsible sliders (directly below Clock Avoidance)
                    if (tiltModuleOn) {
                        val tiltRow = injectOrUpdateSwitchRow(
                            filterView = filterView,
                            classLoader = classLoader,
                            rowTag = INJECTED_TILT_ROW_TAG,
                            label = localizedTilt3dLabel(),
                            checked = tiltChecked,
                            registry = aodTiltSwitches,
                            insertAfterTag = INJECTED_AVOID_ROW_TAG,
                            onToggle = { enabled -> onAodTilt3dToggled(filterView, container, enabled) },
                        )
                        if (tiltRow != null) {
                            injectOrUpdateTiltSliders(
                                filterView = filterView,
                                container = container,
                                anchorRow = tiltRow,
                                visible = tiltChecked,
                                params = tiltParams,
                            )
                        }
                    } else {
                        container.findViewWithTag<View>(INJECTED_TILT_ROW_TAG)?.visibility = View.GONE
                        container.findViewWithTag<View>(INJECTED_TILT_SLIDERS_TAG)?.visibility = View.GONE
                    }

                    // Row 3: Unlock Horizontal Clock Move
                    injectOrUpdateSwitchRow(
                        filterView = filterView,
                        classLoader = classLoader,
                        rowTag = INJECTED_HORIZONTAL_ROW_TAG,
                        label = localizedHorizontalMoveLabel(),
                        checked = readLockscreenClockHorizontalEnabled(filterView.context, preferences),
                        registry = aodHorizontalSwitches,
                        insertAfterTag = INJECTED_TILT_SLIDERS_TAG,
                        onToggle = { enabled -> onAodHorizontalMoveToggled(filterView, enabled) },
                    )

                    // Row 4: 组件行跟随时钟形变（默认关）
                    if (tiltModuleOn) {
                        injectOrUpdateSwitchRow(
                            filterView = filterView,
                            classLoader = classLoader,
                            rowTag = INJECTED_COMPONENT_ROW_FOLLOW_TAG,
                            label = localizedComponentRowFollowLabel(),
                            checked = LockscreenClockExtraFlags.isComponentRowFollowTilt(wpExtraFlag),
                            registry = aodComponentRowFollowSwitches,
                            insertAfterTag = INJECTED_HORIZONTAL_ROW_TAG,
                            onToggle = { enabled ->
                                val nextFlag = LockscreenClockExtraFlags.withComponentRowFollowTilt(
                                    readEditorExtraFlag(filterView), enabled,
                                )
                                writeEditorExtraFlag(filterView, nextFlag)
                                invalidateTrackedTimeViews(activeAodTimeViews)
                            },
                        )
                    } else {
                        container.findViewWithTag<View>(INJECTED_COMPONENT_ROW_FOLLOW_TAG)?.visibility = View.GONE
                    }

                    // Row 5: 保持3D时钟（全屏 AOD 保持倾斜，默认关）
                    if (tiltModuleOn) {
                        injectOrUpdateSwitchRow(
                            filterView = filterView,
                            classLoader = classLoader,
                            rowTag = INJECTED_FULL_AOD_KEEP_TILT_TAG,
                            label = localizedFullAodKeepTiltLabel(),
                            checked = LockscreenClockExtraFlags.isFullAodKeepTilt(wpExtraFlag),
                            registry = aodFullAodKeepTiltSwitches,
                            insertAfterTag = INJECTED_COMPONENT_ROW_FOLLOW_TAG,
                            onToggle = { enabled ->
                                val nextFlag = LockscreenClockExtraFlags.withFullAodKeepTilt(
                                    readEditorExtraFlag(filterView), enabled,
                                )
                                writeEditorExtraFlag(filterView, nextFlag)
                                writeFullAodKeepTiltToTemplate(filterView.context, enabled)
                                invalidateTrackedTimeViews(activeAodTimeViews)
                                setFullAodKeepTilt(enabled)   // 热生效
                            },
                        )
                    } else {
                        container.findViewWithTag<View>(INJECTED_FULL_AOD_KEEP_TILT_TAG)?.visibility = View.GONE
                    }

                    // If Clock Avoidance is active for this wallpaper, enforce Depth OFF immediately
                    if (avoidModuleOn && avoidChecked) {
                        disableEditorDepthFromViewModel(filterView)
                    }
                    result
                }
        }.onFailure { err ->
            HookModuleLogger.log(module, Log.WARN, logTag, "Could not hook FontFilterView ($scope)", err)
        }
    }

    private fun injectOrUpdateSwitchRow(
        filterView: ViewGroup,
        classLoader: ClassLoader,
        rowTag: String,
        label: String,
        checked: Boolean,
        registry: MutableMap<View, CompoundButton>,
        insertAfterTag: String?,
        onToggle: (Boolean) -> Unit,
    ): View? {
        return runCatching {
            val container = findField(filterView.javaClass, "fontFilterContainer")?.get(filterView) as? LinearLayout
                ?: return null
            val existingRow = container.findViewWithTag<View>(rowTag)
            if (existingRow != null) {
                existingRow.visibility = View.VISIBLE
                registry[existingRow]?.let { sw ->
                    aodSuppressSwitchCallback = true
                    try {
                        sw.isChecked = checked
                    } finally {
                        aodSuppressSwitchCallback = false
                    }
                }
                return existingRow
            }

            val context = filterView.context
            val splitContainer = findField(filterView.javaClass, "splitContainer")?.get(filterView) as? RelativeLayout
            val splitTitle = findField(filterView.javaClass, "splitTitle")?.get(filterView) as? TextView

            val row = RelativeLayout(context).apply {
                tag = rowTag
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
                    val h = dp(filterView, 24f).roundToInt()
                    lp.topMargin = dp(filterView, 16f).roundToInt()
                    lp.marginStart = h
                    lp.marginEnd = h
                }
                layoutParams = lp
                val padTop = splitContainer?.paddingTop ?: dp(filterView, 10f).roundToInt()
                val padBottom = splitContainer?.paddingBottom ?: dp(filterView, 10f).roundToInt()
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
                android.widget.Switch(context)
            }
            switchWidget.layoutParams = RelativeLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                addRule(RelativeLayout.ALIGN_PARENT_END)
                addRule(RelativeLayout.CENTER_VERTICAL)
            }
            switchWidget.contentDescription = label
            aodSuppressSwitchCallback = true
            try {
                switchWidget.isChecked = checked
            } finally {
                aodSuppressSwitchCallback = false
            }
            switchWidget.setOnCheckedChangeListener { _, isChecked ->
                if (aodSuppressSwitchCallback) return@setOnCheckedChangeListener
                onToggle(isChecked)
            }
            row.addView(switchWidget)
            row.setOnClickListener { switchWidget.performClick() }

            val insertIdx = resolveRowInsertIndex(container, rowTag, insertAfterTag)
            if (insertIdx in 0..container.childCount) {
                container.addView(row, insertIdx)
            } else {
                container.addView(row)
            }
            registry[row] = switchWidget
            row
        }.onFailure { err ->
            HookModuleLogger.log(module, Log.WARN, logTag, "Failed injecting switch row ($rowTag)", err)
        }.getOrNull()
    }

    private fun resolveRowInsertIndex(
        container: LinearLayout,
        rowTag: String,
        insertAfterTag: String?,
    ): Int {
        if (insertAfterTag != null) {
            container.findViewWithTag<View>(insertAfterTag)?.let { prev ->
                val idx = container.indexOfChild(prev)
                if (idx >= 0) return idx + 1
            }
        }
        if (rowTag == INJECTED_AVOID_ROW_TAG) {
            val next = container.findViewWithTag<View>(INJECTED_TILT_ROW_TAG)
                ?: container.findViewWithTag<View>(INJECTED_HORIZONTAL_ROW_TAG)
            if (next != null) {
                val idx = container.indexOfChild(next)
                if (idx >= 0) return idx
            }
        } else if (rowTag == INJECTED_TILT_ROW_TAG) {
            container.findViewWithTag<View>(INJECTED_HORIZONTAL_ROW_TAG)?.let { next ->
                val idx = container.indexOfChild(next)
                if (idx >= 0) return idx
            }
        } else if (rowTag == INJECTED_HORIZONTAL_ROW_TAG) {
            container.findViewWithTag<View>(INJECTED_COMPONENT_ROW_FOLLOW_TAG)?.let { next ->
                val idx = container.indexOfChild(next)
                if (idx >= 0) return idx
            }
        } else if (rowTag == INJECTED_COMPONENT_ROW_FOLLOW_TAG) {
            container.findViewWithTag<View>(INJECTED_FULL_AOD_KEEP_TILT_TAG)?.let { next ->
                val idx = container.indexOfChild(next)
                if (idx >= 0) return idx
            }
        }
        return container.childCount
    }

    private class TiltSliderViews(
        val slopeTitle: TextView?,
        val slopeBar: SeekBar,
        val yawTitle: TextView?,
        val yawBar: SeekBar,
        val depthTitle: TextView?,
        val depthBar: SeekBar,
    )

    private val tiltSliderViewsMap = Collections.synchronizedMap(WeakHashMap<View, TiltSliderViews>())

    private fun injectOrUpdateTiltSliders(
        filterView: ViewGroup,
        container: LinearLayout,
        anchorRow: View,
        visible: Boolean,
        params: ClockTilt3dParams,
    ) {
        runCatching {
            val existing = container.findViewWithTag<View>(INJECTED_TILT_SLIDERS_TAG)
            val existingViews = existing?.let { tiltSliderViewsMap[it] }
            if (existing != null && existingViews != null) {
                existing.visibility = if (visible) View.VISIBLE else View.GONE
                syncTiltSliderViews(existingViews, params)
                return
            }
            existing?.let { container.removeView(it) }

            val context = filterView.context
            val transparencySlider = findField(filterView.javaClass, "transparencySlider")?.get(filterView) as? View
            val transparencySeekBar = findField(filterView.javaClass, "seekBar")?.get(filterView) as? SeekBar

            val group = LinearLayout(context).apply {
                tag = INJECTED_TILT_SLIDERS_TAG
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                )
                visibility = if (visible) View.VISIBLE else View.GONE
            }

            fun makeSlider(
                maxValue: Int,
                initialValue: Int,
                onChanged: (Int) -> Unit,
            ): Pair<TextView?, SeekBar>? {
                val cloned = if (transparencySlider != null) {
                    cloneTransparencySliderFromXml(context, transparencySlider, transparencySeekBar)
                        ?: buildFallbackTiltSlider(context, transparencySlider, transparencySeekBar)
                } else {
                    buildMinimalTiltSlider(context)
                } ?: return null
                val (sliderBox, titleView, seekBar) = cloned
                sliderBox.setOnClickListener {}
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    seekBar.min = 0
                }
                seekBar.max = maxValue
                seekBar.progress = initialValue.coerceIn(0, maxValue)
                seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                        if (!fromUser) return
                        onChanged(progress.coerceIn(0, maxValue))
                    }
                    override fun onStartTrackingTouch(sb: SeekBar?) {}
                    override fun onStopTrackingTouch(sb: SeekBar?) {}
                })
                group.addView(sliderBox)
                return titleView to seekBar
            }

            val slopePair = makeSlider(ClockTilt3dParams.MAX_SLOPE_INDEX, params.slopeIndex) { progress ->
                val curFlag = readEditorExtraFlag(filterView)
                val nextParams = LockscreenClockExtraFlags.readTiltParams(curFlag).copy(slopeIndex = progress).normalized()
                writeEditorExtraFlag(filterView, LockscreenClockExtraFlags.withTiltParams(curFlag, nextParams))
                tiltSliderViewsMap[group]?.let { syncTiltSliderViews(it, nextParams) }
                invalidateTrackedTimeViews(activeAodTimeViews)
            } ?: return

            val yawPair = makeSlider(ClockTilt3dParams.MAX_YAW_INDEX, params.yawIndex) { progress ->
                val curFlag = readEditorExtraFlag(filterView)
                val nextParams = LockscreenClockExtraFlags.readTiltParams(curFlag).copy(yawIndex = progress).normalized()
                writeEditorExtraFlag(filterView, LockscreenClockExtraFlags.withTiltParams(curFlag, nextParams))
                tiltSliderViewsMap[group]?.let { syncTiltSliderViews(it, nextParams) }
                invalidateTrackedTimeViews(activeAodTimeViews)
            } ?: return

            val depthPair = makeSlider(ClockTilt3dParams.MAX_DEPTH_INDEX, params.depthIndex) { progress ->
                val curFlag = readEditorExtraFlag(filterView)
                val nextParams = LockscreenClockExtraFlags.readTiltParams(curFlag).copy(depthIndex = progress).normalized()
                writeEditorExtraFlag(filterView, LockscreenClockExtraFlags.withTiltParams(curFlag, nextParams))
                tiltSliderViewsMap[group]?.let { syncTiltSliderViews(it, nextParams) }
                invalidateTrackedTimeViews(activeAodTimeViews)
            } ?: return

            val views = TiltSliderViews(
                slopeTitle = slopePair.first,
                slopeBar = slopePair.second,
                yawTitle = yawPair.first,
                yawBar = yawPair.second,
                depthTitle = depthPair.first,
                depthBar = depthPair.second,
            )
            syncTiltSliderViews(views, params)
            tiltSliderViewsMap[group] = views

            val anchorIdx = container.indexOfChild(anchorRow)
            if (anchorIdx >= 0) {
                container.addView(group, anchorIdx + 1)
            } else {
                container.addView(group)
            }
        }.onFailure { err ->
            HookModuleLogger.log(module, Log.WARN, logTag, "Failed injecting 3D tilt sliders", err)
        }
    }

    private fun syncTiltSliderViews(views: TiltSliderViews, params: ClockTilt3dParams) {
        val slopeDeg = params.slopeDeg.roundToInt()
        val slopeSign = if (slopeDeg > 0) "+" else ""
        val slopeLabel = "${localizedTiltSlopeLabel()}  $slopeSign${slopeDeg}°"
        views.slopeTitle?.text = slopeLabel
        views.slopeBar.contentDescription = slopeLabel
        if (views.slopeBar.progress != params.slopeIndex) {
            views.slopeBar.progress = params.slopeIndex
        }

        val yawDeg = params.yawDeg
        val yawStr = if (abs(yawDeg - yawDeg.roundToInt()) < 0.05f) {
            val yi = yawDeg.roundToInt()
            "${if (yi > 0) "+" else ""}${yi}°"
        } else {
            String.format(Locale.US, "%+.1f°", yawDeg)
        }
        val yawLabel = "${localizedTiltYawLabel()}  $yawStr"
        views.yawTitle?.text = yawLabel
        views.yawBar.contentDescription = yawLabel
        if (views.yawBar.progress != params.yawIndex) {
            views.yawBar.progress = params.yawIndex
        }

        val depthLabel = "${localizedTiltDepthLabel()}  ${params.depthPercent}%"
        views.depthTitle?.text = depthLabel
        views.depthBar.contentDescription = depthLabel
        if (views.depthBar.progress != params.depthIndex) {
            views.depthBar.progress = params.depthIndex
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
        clonedContainer.id = View.NO_ID
        clonedTitle?.id = View.NO_ID
        clonedSeekBar.id = View.NO_ID
        clonedContainer.visibility = View.VISIBLE
        Triple(clonedContainer as View, clonedTitle, clonedSeekBar)
    }.getOrNull()

    private fun buildFallbackTiltSlider(
        context: Context,
        transparencySlider: View,
        transparencySeekBar: SeekBar?,
    ): Triple<View, TextView?, SeekBar>? = runCatching {
        val srcContainer = transparencySlider as? ViewGroup
        val srcTitle = srcContainer?.let(::findFirstTextView)
        val res = context.resources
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
                        TypedValue.COMPLEX_UNIT_DIP, 12f, res.displayMetrics,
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
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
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
        val seekBar = SeekBar(context).apply {
            layoutParams = (transparencySeekBar?.layoutParams as? LinearLayout.LayoutParams)
                ?.let { LinearLayout.LayoutParams(it) }
                ?: LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                )
        }
        container.addView(seekBar)
        Triple(container as View, titleView, seekBar)
    }.getOrNull()

    private fun buildMinimalTiltSlider(context: Context): Triple<View, TextView?, SeekBar> {
        val dm = context.resources.displayMetrics
        val h = (24f * dm.density).roundToInt()
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                topMargin = (12f * dm.density).roundToInt()
                marginStart = h
                marginEnd = h
            }
        }
        val titleView = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
        }
        val seekBar = SeekBar(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
        }
        container.addView(titleView)
        container.addView(seekBar)
        return Triple(container, titleView, seekBar)
    }

    private fun findFirstSeekBar(view: View): SeekBar? {
        if (view is SeekBar) return view
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                findFirstSeekBar(view.getChildAt(i))?.let { return it }
            }
        }
        return null
    }

    private fun findFirstTextView(view: View): TextView? {
        if (view is TextView) return view
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                findFirstTextView(view.getChildAt(i))?.let { return it }
            }
        }
        return null
    }

    private fun onAodClockAvoidanceToggled(filterView: View, enabled: Boolean) {
        val curFlag = readEditorExtraFlag(filterView)
        val nextFlag = LockscreenClockExtraFlags.withAvoidance(curFlag, enabled)
        writeEditorExtraFlag(filterView, nextFlag)
        if (enabled) {
            disableEditorDepthFromViewModel(filterView)
            hideEditorHierarchyLayer()
        }
        aodCachedContourKey = 0L
        invalidateTrackedTimeViews(activeAodTimeViews)
    }

    private fun onAodTilt3dToggled(filterView: View, container: LinearLayout, enabled: Boolean) {
        val curFlag = readEditorExtraFlag(filterView)
        var nextFlag = LockscreenClockExtraFlags.withTilt3d(curFlag, enabled)
        if (enabled && !LockscreenClockExtraFlags.hasCustomTiltParams(curFlag)) {
            val estimatedSlope = estimateInitialSlopeForActiveEditor()
            val initialParams = if (estimatedSlope != null) {
                val yawIdx = if (estimatedSlope < -4f) {
                    ClockTilt3dParams.yawDegToIndex(-20f)
                } else {
                    ClockTilt3dParams.DEFAULT_YAW_INDEX
                }
                ClockTilt3dParams(
                    yawIndex = yawIdx,
                    slopeIndex = ClockTilt3dParams.slopeDegToIndex(estimatedSlope),
                    depthIndex = ClockTilt3dParams.DEFAULT_DEPTH_INDEX,
                ).normalized()
            } else {
                ClockTilt3dParams()
            }
            nextFlag = LockscreenClockExtraFlags.withTiltParams(nextFlag, initialParams)
        }
        writeEditorExtraFlag(filterView, nextFlag)
        val sliderGroup = container.findViewWithTag<View>(INJECTED_TILT_SLIDERS_TAG)
        if (sliderGroup != null) {
            sliderGroup.visibility = if (enabled) View.VISIBLE else View.GONE
            if (enabled) {
                tiltSliderViewsMap[sliderGroup]?.let {
                    syncTiltSliderViews(it, LockscreenClockExtraFlags.readTiltParams(nextFlag))
                }
            }
        }
        invalidateTrackedTimeViews(activeAodTimeViews)
    }

    private fun estimateInitialSlopeForActiveEditor(): Float? = runCatching {
        val contour = synchronized(activeAodTimeViews) {
            activeAodTimeViews.firstOrNull { isInsideEffectsTemplateEditor(it) }
        }?.let(::resolveEditorContour) ?: aodCachedContour ?: return null
        if (!contour.hasValidSubject) return null
        contour.estimateTiltSlopeDeg()
    }.getOrNull()

    private fun onAodHorizontalMoveToggled(filterView: View, enabled: Boolean) {
        writeLockscreenClockHorizontalEnabledSystem(filterView.context, enabled)
        if (!enabled) {
            writeLockscreenClockHorizontalOffset(filterView.context, 0f)
        }
        invalidateTrackedTimeViews(activeAodTimeViews)
    }

    private fun disableEditorDepthFromViewModel(owner: Any) {
        runCatching {
            val viewModel = findField(owner.javaClass, "viewModel")?.get(owner) ?: run {
                val editor = aodActiveEditorRef?.get() ?: return
                val fragment = editor.javaClass.methods
                    .firstOrNull { it.name == "getEditFragment" && it.parameterCount == 0 }
                    ?.invoke(editor) ?: return
                val vmCompanion = editor.javaClass.classLoader!!
                    .loadClass("com.miui.keyguard.editor.viewmodel.EditFragmentViewModel\$Companion")
                val companionInstance = editor.javaClass.classLoader!!
                    .loadClass("com.miui.keyguard.editor.viewmodel.EditFragmentViewModel")
                    .getDeclaredField("Companion").apply { isAccessible = true }.get(null)
                vmCompanion.methods
                    .firstOrNull { it.name == "getViewModel" && it.parameterCount == 1 }
                    ?.invoke(companionInstance, fragment)
            } ?: return

            val statusWrapper = viewModel.javaClass.methods
                .firstOrNull { it.name == "getHierarchyStatus" && it.parameterCount == 0 }
                ?.invoke(viewModel)
            val currentStatus = statusWrapper?.javaClass?.methods
                ?.firstOrNull { it.name == "getIntValue" && it.parameterCount == 0 }
                ?.invoke(statusWrapper) as? Int ?: 2
            val disableStatus = when (currentStatus) {
                1, 3 -> 2 // static image depth OFF
                5 -> 6    // video depth OFF
                else -> -1
            }
            if (disableStatus != -1) {
                aodAutoDisablingDepth = true
                try {
                    invokeUpdateHierarchyStatus(viewModel, disableStatus)
                } finally {
                    aodAutoDisablingDepth = false
                }
            }
        }.onFailure { err ->
            HookModuleLogger.log(module, Log.DEBUG, logTag, "Could not auto-disable editor depth", err)
        }
    }

    private fun hideEditorHierarchyLayer() {
        runCatching {
            val editor = aodActiveEditorRef?.get() ?: return
            val hierarchy = editor.javaClass.methods
                .firstOrNull { it.name == "getHierarchyLayer" && it.parameterCount == 0 }
                ?.invoke(editor) as? View
            hierarchy?.visibility = View.GONE
        }
    }

    // =========================================================================
    // 6. AOD Depth Conflict Handling & crop_subject Preservation
    // =========================================================================

    private fun installEditorTrackingHooks(
        classLoader: ClassLoader,
        preferences: SharedPreferences,
        scope: String,
    ) {
        // Track active EffectsTemplateView in both AOD and ThemeManager editors
        runCatching {
            val effectsClass = classLoader.loadClass("com.miui.keyguard.editor.edit.base.EffectsTemplateView")
            effectsClass.declaredMethods
                .filter { it.name in setOf("initTemplateBean", "initHierarchyButton", "onLayout") }
                .forEachIndexed { idx, method ->
                    method.isAccessible = true
                    module.hookDeoptimized(method)
                        .setExceptionMode(ExceptionMode.PROTECTIVE)
                        .setId("aod-clock-avoid-effects-track:$scope:${method.name}:$idx")
                        .intercept { chain ->
                            val view = chain.thisObject as? View
                            if (view != null) {
                                aodActiveEditorRef = WeakReference(view)
                            }
                            val result = chain.proceed()
                            if (method.name == "initHierarchyButton" && view != null &&
                                isClockAvoidanceModuleEnabled(preferences) &&
                                LockscreenClockExtraFlags.isAvoidanceEnabled(readEditorExtraFlag(view))
                            ) {
                                mainHandler.post {
                                    disableEditorDepthFromViewModel(view)
                                    hideEditorHierarchyLayer()
                                    invalidateTrackedTimeViews(activeAodTimeViews)
                                }
                            }
                            result
                        }
                }
        }.onFailure { err ->
            HookModuleLogger.log(module, Log.DEBUG, logTag, "EffectsTemplateView tracking hook skipped ($scope)", err)
        }
    }

    private fun installAodDepthConflictAndApplyHooks(
        classLoader: ClassLoader,
        preferences: SharedPreferences,
    ) {
        // 1. Capture subject bitmap & matrix updates from HierarchyImageView
        runCatching {
            val hierarchyClass = classLoader.loadClass("com.miui.keyguard.editor.edit.wallpaper.HierarchyImageView")
            hierarchyClass.declaredMethods
                .firstOrNull { it.name == "setImageBitmap" && it.parameterCount == 1 && it.parameterTypes[0] == Bitmap::class.java }
                ?.apply { isAccessible = true }
                ?.let { setBitmapMethod ->
                    module.hookDeoptimized(setBitmapMethod)
                        .setExceptionMode(ExceptionMode.PROTECTIVE)
                        .setId("aod-clock-avoid-capture-subject")
                        .intercept { chain ->
                            val bmp = chain.getArg(0) as? Bitmap
                            if (bmp != null && !bmp.isRecycled) {
                                aodCachedSubjectBitmapRef = WeakReference(bmp)
                                aodCachedContourKey = 0L
                            }
                            val result = chain.proceed()
                            invalidateTrackedTimeViews(activeAodTimeViews)
                            result
                        }
                }
            hierarchyClass.declaredMethods
                .firstOrNull { it.name == "onChanged" && it.parameterCount == 1 && it.parameterTypes[0] == Matrix::class.java }
                ?.apply { isAccessible = true }
                ?.let { onChangedMethod ->
                    module.hookDeoptimized(onChangedMethod)
                        .setExceptionMode(ExceptionMode.PROTECTIVE)
                        .setId("aod-clock-avoid-matrix-change")
                        .intercept { chain ->
                            val result = chain.proceed()
                            aodCachedContourKey = 0L
                            invalidateTrackedTimeViews(activeAodTimeViews)
                            result
                        }
                }
        }.onFailure { err ->
            HookModuleLogger.log(module, Log.DEBUG, logTag, "AOD HierarchyImageView hook skipped", err)
        }

        // 2. Enforce Depth OFF when editor updates hierarchy button while Clock Avoidance is ON for this wallpaper
        runCatching {
            val effectsClass = classLoader.loadClass("com.miui.keyguard.editor.edit.base.EffectsTemplateView")
            effectsClass.declaredMethods
                .firstOrNull { it.name == "updateHierarchyButton" && it.parameterCount == 1 && it.parameterTypes[0] == Int::class.javaPrimitiveType }
                ?.apply { isAccessible = true }
                ?.let { method ->
                    module.hookDeoptimized(method)
                        .setExceptionMode(ExceptionMode.PROTECTIVE)
                        .setId("aod-clock-avoid-enforce-depth-off")
                        .intercept { chain ->
                            val view = chain.thisObject as? View
                            val status = chain.getArg(0) as? Int ?: 0
                            val result = chain.proceed()
                            if (!aodAutoDisablingDepth && view != null &&
                                (status == 1 || status == 3 || status == 5) &&
                                isClockAvoidanceModuleEnabled(preferences) &&
                                LockscreenClockExtraFlags.isAvoidanceEnabled(readEditorExtraFlag(view))
                            ) {
                                mainHandler.post {
                                    if (isClockAvoidanceModuleEnabled(preferences) &&
                                        LockscreenClockExtraFlags.isAvoidanceEnabled(readEditorExtraFlag(view))
                                    ) {
                                        disableEditorDepthFromViewModel(view)
                                        hideEditorHierarchyLayer()
                                    }
                                }
                            }
                            result
                        }
                }
        }.onFailure { err ->
            HookModuleLogger.log(module, Log.DEBUG, logTag, "AOD EffectsTemplateView depth enforce hook skipped", err)
        }

        // 3. Bidirectional mutual exclusion: when user explicitly taps Depth ON (status 1 or 5, onlySet=false),
        //    automatically turn Clock Avoidance OFF for THIS wallpaper only!
        runCatching {
            val vmClass = classLoader.loadClass("com.miui.keyguard.editor.viewmodel.EditFragmentViewModel")
            vmClass.declaredMethods
                .filter { it.name == "updateHierarchyStatus" && it.parameterCount >= 1 && it.parameterTypes[0] == Int::class.javaPrimitiveType }
                .forEachIndexed { idx, method ->
                    method.isAccessible = true
                    module.hookDeoptimized(method)
                        .setExceptionMode(ExceptionMode.PROTECTIVE)
                        .setId("aod-clock-avoid-mutual-exclusion:$idx")
                        .intercept { chain ->
                            val newStatus = chain.getArg(0) as? Int ?: 0
                            val onlySet = if (chain.args.size >= 2) (chain.getArg(1) as? Boolean ?: false) else false
                            if (!aodAutoDisablingDepth && !onlySet && (newStatus == 1 || newStatus == 5)) {
                                val editor = aodActiveEditorRef?.get()
                                if (editor != null && isClockAvoidanceModuleEnabled(preferences)) {
                                    val curFlag = readEditorExtraFlag(editor)
                                    if (LockscreenClockExtraFlags.isAvoidanceEnabled(curFlag)) {
                                        writeEditorExtraFlag(editor, LockscreenClockExtraFlags.withAvoidance(curFlag, false))
                                        syncAodAvoidSwitches(false)
                                        invalidateTrackedTimeViews(activeAodTimeViews)
                                    }
                                }
                            }
                            chain.proceed()
                        }
                }
        }.onFailure { err ->
            HookModuleLogger.log(module, Log.DEBUG, logTag, "AOD ViewModel mutual exclusion hook skipped", err)
        }

        // 4. Preserve crop_subject export in TemplateApiImpl ONLY when Clock Avoidance module is ON
        //    AND this specific template has EXTRA_FLAG_AVOIDANCE set.
        runCatching {
            val apiClass = classLoader.loadClass("com.miui.keyguard.editor.data.template.TemplateApiImpl")
            val cropLambda = apiClass.declaredMethods.firstOrNull { method ->
                method.parameterCount == 7 &&
                    method.parameterTypes[0].name.endsWith("WallpaperPositionInfo") &&
                    method.parameterTypes[1].name.endsWith("WallpaperInfo") &&
                    method.parameterTypes[2].name.endsWith("TemplateApiImpl") &&
                    method.parameterTypes[3] == Bitmap::class.java &&
                    method.parameterTypes[4].name.endsWith("CommonConfig") &&
                    method.parameterTypes[5] == String::class.java
            }
            if (cropLambda != null) {
                cropLambda.isAccessible = true
                module.hookDeoptimized(cropLambda)
                    .setExceptionMode(ExceptionMode.PROTECTIVE)
                    .setId("aod-clock-avoid-preserve-crop-subject")
                    .intercept { chain ->
                        val posInfo = chain.getArg(0)
                        val wpInfo = chain.getArg(1)
                        val bmp = chain.getArg(3) as? Bitmap
                        val commonConfig = chain.getArg(4)
                        val objectRef = chain.getArg(6)
                        val templateFlag = readExtraFlagFromCommonConfig(commonConfig) ?: 0
                        val avoidOn = isClockAvoidanceModuleEnabled(preferences) &&
                            LockscreenClockExtraFlags.isAvoidanceEnabled(templateFlag)
                        if (!avoidOn || posInfo == null || wpInfo == null || bmp == null || bmp.isRecycled) {
                            return@intercept chain.proceed()
                        }
                        val magicField = findField(wpInfo.javaClass, "magicType")
                        val originalMagic = runCatching { magicField?.getInt(wpInfo) }.getOrNull()
                        if (originalMagic == null || originalMagic == 20000) {
                            return@intercept chain.proceed()
                        }
                        val elementField = objectRef?.let { findField(it.javaClass, "element") }
                        val originalElement = runCatching { elementField?.get(objectRef) }.getOrNull()
                        try {
                            magicField?.setInt(wpInfo, 20000)
                            chain.proceed()
                        } finally {
                            runCatching { magicField?.setInt(wpInfo, originalMagic) }
                            runCatching { elementField?.set(objectRef, originalElement) }
                        }
                    }
                HookModuleLogger.log(module, Log.INFO, logTag, "Installed AOD crop_subject preservation hook (${cropLambda.name})")
            }
        }.onFailure { err ->
            HookModuleLogger.log(module, Log.WARN, logTag, "Could not install AOD crop_subject preservation hook", err)
        }
    }

    /**
     * Resolves the editor subject contour in the EXACT same viewport coordinates as TimeView and
     * TemplateApiImpl.cropBitmap, pre-scaling wallpaperMatrix when subjectBitmap dimensions differ
     * from originBitmap dimensions.
     */
    private fun resolveEditorContour(timeView: View): SubjectContourProfile? {
        val editor = findAncestorByClassName(timeView, "com.miui.keyguard.editor.edit.base.EffectsTemplateView")
            ?: aodActiveEditorRef?.get()
            ?: return null

        val wpLayer = runCatching {
            editor.javaClass.methods
                .firstOrNull { it.name == "getWallpaperLayer" && it.parameterCount == 0 }
                ?.invoke(editor)
        }.getOrNull()
        val wpLayerView = runCatching {
            wpLayer?.javaClass?.methods
                ?.firstOrNull { it.name == "wallpaperLayerView" && it.parameterCount == 0 }
                ?.invoke(wpLayer) as? View
        }.getOrNull() ?: (wpLayer as? View)

        val viewportW = wpLayerView?.width?.takeIf { it > 0 }
            ?: timeView.width.takeIf { it > 0 }
            ?: timeView.resources.displayMetrics.widthPixels.coerceAtLeast(1)
        val viewportH = wpLayerView?.height?.takeIf { it > 0 }
            ?: timeView.height.takeIf { it > 0 }
            ?: timeView.resources.displayMetrics.heightPixels.coerceAtLeast(1)

        val subjectBitmap: Bitmap = runCatching {
            val segEditor = findField(editor.javaClass, "segmentEditor")?.get(editor)
            val segInfo = segEditor?.javaClass?.methods
                ?.firstOrNull { it.name == "getSubjectInfo" && it.parameterCount == 0 }
                ?.invoke(segEditor)
            val segBmp = segInfo?.javaClass?.methods
                ?.firstOrNull { it.name == "getBitmap" && it.parameterCount == 0 }
                ?.invoke(segInfo) as? Bitmap
            if (segBmp != null && !segBmp.isRecycled) return@runCatching segBmp

            val cfg = findField(editor.javaClass, "templateConfig")?.get(editor)
            val lock = cfg?.javaClass?.methods?.firstOrNull { it.name == "getLockscreenInfo" && it.parameterCount == 0 }?.invoke(cfg)
            val wp = lock?.javaClass?.methods?.firstOrNull { it.name == "getWallpaperInfo" && it.parameterCount == 0 }?.invoke(lock)
            val wpBmp = wp?.javaClass?.methods?.firstOrNull { it.name == "getSubjectBitmap" && it.parameterCount == 0 }?.invoke(wp) as? Bitmap
            if (wpBmp != null && !wpBmp.isRecycled) return@runCatching wpBmp

            val hierarchyView = editor.javaClass.methods
                .firstOrNull { it.name == "getHierarchyLayer" && it.parameterCount == 0 }
                ?.invoke(editor) as? ImageView
            val drawBmp = (hierarchyView?.drawable as? BitmapDrawable)?.bitmap
            if (drawBmp != null && !drawBmp.isRecycled) return@runCatching drawBmp

            aodCachedSubjectBitmapRef?.get()?.takeIf { !it.isRecycled }
        }.getOrNull() ?: return null

        // Align subjectBitmap -> viewport using wallpaperMatrix pre-scaled by (originW/subjectW, originH/subjectH)
        val mappedMatrix: Matrix? = runCatching {
            val wpMatrix = wpLayer?.javaClass?.methods
                ?.firstOrNull { it.name == "getWallpaperMatrix" && it.parameterCount == 0 }
                ?.invoke(wpLayer) as? Matrix
            if (wpMatrix != null && !wpMatrix.isIdentity) {
                val originBmp = wpLayer?.javaClass?.methods
                    ?.firstOrNull { it.name == "getOriginBitmap" && it.parameterCount == 0 }
                    ?.invoke(wpLayer) as? Bitmap
                val m = Matrix(wpMatrix)
                if (originBmp != null && !originBmp.isRecycled && originBmp.width > 0 && originBmp.height > 0 &&
                    (originBmp.width != subjectBitmap.width || originBmp.height != subjectBitmap.height)
                ) {
                    val sx = originBmp.width.toFloat() / subjectBitmap.width.toFloat()
                    val sy = originBmp.height.toFloat() / subjectBitmap.height.toFloat()
                    m.preScale(sx, sy)
                }
                return@runCatching m
            }
            val hierarchyView = editor.javaClass.methods
                .firstOrNull { it.name == "getHierarchyLayer" && it.parameterCount == 0 }
                ?.invoke(editor) as? ImageView
            hierarchyView?.imageMatrix?.takeIf { !it.isIdentity }?.let(::Matrix)
        }.getOrNull()

        val matrixValues = FloatArray(9)
        mappedMatrix?.getValues(matrixValues)
        var key = System.identityHashCode(subjectBitmap).toLong() * 31L + viewportW * 17L + viewportH
        if (mappedMatrix != null) {
            for (v in matrixValues) key = key * 31L + (v * 100f).roundToInt()
        }
        val cached = aodCachedContour
        if (cached != null && aodCachedContourKey == key) return cached

        val profile = SubjectContourProfile.fromBitmap(subjectBitmap, mappedMatrix, viewportW, viewportH)
        aodCachedContour = profile
        aodCachedContourKey = key
        return profile
    }

    private fun invokeUpdateHierarchyStatus(viewModel: Any, status: Int) {
        val methods = viewModel.javaClass.declaredMethods.filter { it.name == "updateHierarchyStatus" }
        val fourArg = methods.firstOrNull { it.parameterCount == 4 }
        if (fourArg != null) {
            fourArg.isAccessible = true
            // z=false (not onlySet), z2=true (synchronous setValue on main thread), z3=false
            fourArg.invoke(viewModel, status, false, Looper.myLooper() == Looper.getMainLooper(), false)
            return
        }
        val oneArg = methods.firstOrNull { it.parameterCount == 1 }
        if (oneArg != null) {
            oneArg.isAccessible = true
            oneArg.invoke(viewModel, status)
        }
    }

    private fun syncAodAvoidSwitches(checked: Boolean) {
        mainHandler.post {
            aodSuppressSwitchCallback = true
            try {
                synchronized(aodAvoidSwitches) {
                    aodAvoidSwitches.values.forEach { sw -> sw.isChecked = checked }
                }
            } finally {
                aodSuppressSwitchCallback = false
            }
        }
    }

    // =========================================================================
    // Reflection & Drawing Helpers
    // =========================================================================

    private fun resolvePaintVariationOverrideMethod(paint: Paint): Method? {
        if (paintVariationOverrideMethodResolved) return paintVariationOverrideMethod
        val resolved = runCatching {
            paint.javaClass.declaredMethods.firstOrNull {
                (it.name == "setFontVariationOverride" || it.name == "setCustomVariationOverride") &&
                    it.parameterCount == 1 &&
                    it.parameterTypes[0] == String::class.java
            }?.apply { isAccessible = true }
        }.getOrNull()
        paintVariationOverrideMethod = resolved
        paintVariationOverrideMethodResolved = true
        return resolved
    }

    private fun applyVariationStringToPaint(paint: Paint, variation: String?) {
        val overrideMethod = resolvePaintVariationOverrideMethod(paint)
        if (overrideMethod != null) {
            runCatching { overrideMethod.invoke(paint, variation) }.onFailure {
                if (variation == null) runCatching { overrideMethod.invoke(paint, "") }
            }
        }
        runCatching { paint.fontVariationSettings = variation }
    }

    private fun applyCustomFontVariation(
        paint: Paint,
        axes: FontVariableAxesInfo?,
        weight: Float,
        width: Float,
        height: Float,
    ) {
        if (axes == null || !axes.isVariable) {
            applyVariationStringToPaint(paint, null)
            return
        }
        val parts = ArrayList<String>(3)
        if (axes.hasWeightAxis) {
            val clamped = weight.coerceIn(axes.weightMin, axes.weightMax)
            parts.add(String.format(Locale.US, "'wght' %.2f", clamped))
        }
        if (axes.hasWidthAxis) {
            val clamped = width.coerceIn(axes.widthMin, axes.widthMax)
            parts.add(String.format(Locale.US, "'wdth' %.2f", clamped))
        }
        if (axes.hasHeightAxis) {
            val clamped = height.coerceIn(axes.heightMin, axes.heightMax)
            parts.add(String.format(Locale.US, "'%s' %.2f", axes.heightAxisTag, clamped))
        }
        val setting = if (parts.isEmpty()) null else parts.joinToString(", ")
        applyVariationStringToPaint(paint, setting)
    }

    private fun invokeApplyFontVariation(
        method: Method?,
        paintFirst: Boolean,
        paint: Paint,
        weight: Float,
        width: Float,
        height: Float,
    ) {
        if (method != null) {
            runCatching {
                if (paintFirst) method.invoke(null, paint, weight, width, height)
                else method.invoke(null, weight, width, height, paint)
                return
            }
        }
        runCatching {
            paint.fontVariationSettings = String.format(Locale.US, "'wght' %.2f, 'wdth' %.2f, 'HGHT' %.2f", weight, width, height)
        }
    }

    private fun invokeSimplifyPath(method: Method, paintFirst: Boolean, paint: Paint, path: Path) {
        runCatching {
            if (paintFirst) method.invoke(null, paint, path)
            else method.invoke(null, path, paint)
        }
    }

    private fun applyPaintGlassEffect(
        paint: Paint,
        enabled: Boolean,
        setGlassEffectMethod: Method?,
        glassEffectField: Field?,
    ) {
        runCatching {
            if (setGlassEffectMethod != null) {
                setGlassEffectMethod.invoke(null, paint, enabled)
                return
            }
            val nativeMethod = glassEffectField?.get(null) as? Method
            nativeMethod?.invoke(paint, enabled)
        }
    }

    private fun invokeGlassClip(
        view: View,
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        glassClipField: Field?,
        setMiGlassClipMethod: Method?,
    ) {
        runCatching {
            if (setMiGlassClipMethod != null) {
                setMiGlassClipMethod.invoke(null, view, left, top, right, bottom)
                return
            }
            val nativeMethod = glassClipField?.get(null) as? Method
            nativeMethod?.invoke(view, left, top, right, bottom)
        }
    }

    private fun invalidateTrackedTimeViews(set: MutableSet<View>) {
        synchronized(set) {
            set.toList().forEach { v -> runCatching { v.invalidate() } }
        }
    }

    private fun findFirstImageView(view: View): ImageView? {
        if (view is ImageView) return view
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                findFirstImageView(view.getChildAt(i))?.let { return it }
            }
        }
        return null
    }

    private fun readIntFieldOrGetter(target: Any, fieldName: String, getterName: String): Int {
        runCatching {
            findField(target.javaClass, fieldName)?.let { return it.getInt(target) }
        }
        return runCatching {
            findClockMethod(target.javaClass, getterName)?.invoke(target) as? Int ?: 0
        }.getOrDefault(0)
    }

    private fun findAncestorByClassName(view: View, targetClassName: String): View? {
        var current: View? = view.parent as? View
        while (current != null) {
            var cls: Class<*>? = current.javaClass
            while (cls != null && cls != Any::class.java) {
                if (cls.name == targetClassName) return current
                cls = cls.superclass
            }
            current = current.parent as? View
        }
        return null
    }

    private fun dp(view: View, value: Float): Float = value * view.resources.displayMetrics.density

    private fun isCanvasEmptyClipped(canvas: Canvas): Boolean {
        val clip = Rect()
        if (!canvas.getClipBounds(clip)) return true
        return clip.isEmpty
    }

    private fun resolveClockRectForTilt(
        parentClock: View?,
        drawTextX: Float,
        drawTextY: Float,
        textBounds: RectF,
        canvasW: Float,
        canvasH: Float,
    ): RectF {
        val extraTx = parentClock?.translationX ?: 0f
        val rawRect = parentClock?.let {
            runCatching { findField(it.javaClass, "mClockViewRect")?.get(it) as? Rect }.getOrNull()
        }
        if (parentClock != null) {
            val rect = runCatching {
                findField(parentClock.javaClass, "mClockViewRect")?.get(parentClock) as? Rect
            }.getOrNull()
            if (rect != null && rect.width() > 20 && rect.height() > 20) {
                return RectF(
                    rect.left + extraTx,
                    rect.top.toFloat(),
                    rect.right + extraTx,
                    rect.bottom.toFloat(),
                )
            }
        }
        if (!textBounds.isEmpty && textBounds.width() > 10f && textBounds.height() > 10f) {
            return RectF(textBounds).apply { offset(drawTextX + extraTx, drawTextY) }
        }
        return RectF(canvasW * 0.1f, canvasH * 0.15f, canvasW * 0.9f, canvasH * 0.45f)
    }

    // --- Per-wallpaper extraFlag reflection helpers ---

    private fun invokeNoArg(target: Any?, methodName: String): Any? {
        if (target == null) return null
        return runCatching {
            findClockMethod(target.javaClass, methodName)?.invoke(target)
        }.getOrNull()
    }

    private fun invokeGetExtraFlag(target: Any?): Int {
        if (target == null) return 0
        return runCatching {
            findClockMethod(target.javaClass, "getExtraFlag")?.invoke(target) as? Int ?: 0
        }.getOrDefault(0)
    }

    private fun invokeSetExtraFlag(target: Any?, flag: Int) {
        if (target == null) return
        runCatching {
            findClockMethod(target.javaClass, "setExtraFlag", Int::class.javaPrimitiveType!!)
                ?.invoke(target, flag)
        }
    }

    private fun readExtraFlagFromTemplateConfig(templateConfig: Any?): Int? {
        val clockInfo = invokeNoArg(templateConfig, "getClockInfo") ?: return null
        return invokeGetExtraFlag(clockInfo)
    }

    private fun readExtraFlagFromCommonConfig(commonConfig: Any?): Int? {
        val lockInfo = invokeNoArg(commonConfig, "getLockscreenInfo") ?: return null
        return readExtraFlagFromTemplateConfig(lockInfo)
    }

    private fun applyExtraFlagToClockViewBeans(clockView: Any?, flag: Int) {
        if (clockView == null) return
        invokeNoArg(clockView, "getCurrentClockBean")?.let { invokeSetExtraFlag(it, flag) }
        invokeNoArg(clockView, "getForeClockBean")?.let { invokeSetExtraFlag(it, flag) }
        invokeNoArg(clockView, "getMiuiClockView")?.let { mv ->
            invokeNoArg(mv, "getClockStyleInfo")?.let { info ->
                clockStyleInfoExtraFlags[info] = flag
            }
        }
        invokeNoArg(clockView, "getForeMiuiClockView")?.let { mv ->
            invokeNoArg(mv, "getClockStyleInfo")?.let { info ->
                clockStyleInfoExtraFlags[info] = flag
            }
        }
    }

    private fun readEditorExtraFlag(owner: View?): Int {
        val editor = (owner?.let {
            if (it.javaClass.name.endsWith("EffectsTemplateView")) it
            else findAncestorByClassName(it, "com.miui.keyguard.editor.edit.base.EffectsTemplateView")
        }) ?: aodActiveEditorRef?.get() ?: return 0

        val clockLayer = invokeNoArg(editor, "getClockLayer")
        val currentBean = invokeNoArg(clockLayer, "getCurrentClockBean")
        if (currentBean != null) return invokeGetExtraFlag(currentBean)

        val commonCfg = invokeNoArg(editor, "getTemplateConfig")
        return readExtraFlagFromCommonConfig(commonCfg) ?: 0
    }

    private fun writeEditorExtraFlag(owner: View?, newFlag: Int) {
        val editor = (owner?.let {
            if (it.javaClass.name.endsWith("EffectsTemplateView")) it
            else findAncestorByClassName(it, "com.miui.keyguard.editor.edit.base.EffectsTemplateView")
        }) ?: aodActiveEditorRef?.get() ?: return

        val clockLayer = invokeNoArg(editor, "getClockLayer")
        applyExtraFlagToClockViewBeans(clockLayer, newFlag)

        val commonCfg = invokeNoArg(editor, "getTemplateConfig")
        val lockInfo = invokeNoArg(commonCfg, "getLockscreenInfo")
        val clockInfo = invokeNoArg(lockInfo, "getClockInfo")
        if (clockInfo != null) {
            invokeSetExtraFlag(clockInfo, newFlag)
        }

        // Sync cached flag for every tracked TimeView inside this editor instance.
        val views = synchronized(activeAodTimeViews) { activeAodTimeViews.toList() }
        for (tv in views) {
            val tvEditor = findAncestorByClassName(tv, "com.miui.keyguard.editor.edit.base.EffectsTemplateView")
            if (tvEditor === editor) {
                val allInOne = findAncestorByClassName(tv, "com.miui.clock.allInOne.AllInOneBase")
                val info = allInOne?.let {
                    runCatching { findField(it.javaClass, "mClockStyleInfo")?.get(it) }.getOrNull()
                }
                if (info != null) {
                    clockStyleInfoExtraFlags[info] = newFlag
                }
            }
        }

        // Mark editor dirty so pressing Done/Apply persists ClockInfo.extraFlag.
        invokeNoArg(editor, "markEdited")
    }

    private fun resolveTimeViewExtraFlag(view: View, isEditor: Boolean): Int {
        if (isEditor) {
            val editor = findAncestorByClassName(view, "com.miui.keyguard.editor.edit.base.EffectsTemplateView")
            if (editor != null) {
                return readEditorExtraFlag(editor)
            }
        }
        val parentAllInOne = findAncestorByClassName(view, "com.miui.clock.allInOne.AllInOneBase")
        val styleInfo = parentAllInOne?.let {
            runCatching { findField(it.javaClass, "mClockStyleInfo")?.get(it) }.getOrNull()
        }
        if (styleInfo != null) {
            clockStyleInfoExtraFlags[styleInfo]?.let { return it }
        }
        if (!isEditor) {
            return readSystemUiTemplateExtraFlag(view.context)
        }
        return 0
    }

    private fun readSystemUiTemplateExtraFlag(context: Context): Int = runCatching {
        val raw = Settings.Secure.getString(context.contentResolver, "constant_template_editor_info")
        if (raw.isNullOrBlank()) return 0
        if (raw == cachedTemplateJson) return cachedTemplateExtraFlag
        val root = JSONObject(raw)
        val lock = root.optJSONObject("lockscreenInfo") ?: root
        val clockInfo = lock.optJSONObject("clockInfo")
        val flag = clockInfo?.optInt("extraFlag", 0) ?: 0
        cachedTemplateJson = raw
        cachedTemplateExtraFlag = flag
        flag
    }.getOrDefault(0)

    private fun isSystemUiCurrentWallpaperAvoidanceEnabled(context: Context): Boolean =
        LockscreenClockExtraFlags.isAvoidanceEnabled(readSystemUiTemplateExtraFlag(context))

    private fun resolveAllInOneTiltParams(
        allInOne: View,
        preferences: SharedPreferences,
        isEditor: Boolean,
    ): ClockTilt3dParams? {
        if (!isClockTilt3dModuleEnabled(preferences)) return null
        val inNotif = runCatching {
            findField(allInOne.javaClass, "mInNotificationState")?.getBoolean(allInOne) ?: false
        }.getOrDefault(false)
        if (inNotif) return null
        if (!isEditor) {
            val styleInfo = runCatching {
                findField(allInOne.javaClass, "mClockStyleInfo")?.get(allInOne)
            }.getOrNull()
            if (styleInfo != null) {
                val displayType = runCatching {
                    findField(styleInfo.javaClass, "displayType")?.getInt(styleInfo) ?: 0
                }.getOrDefault(0)
                val flag = resolveTimeViewExtraFlag(allInOne, false)
                if (isAodBlockingTilt(allInOne.javaClass.classLoader!!, displayType, flag)) return null
            }
        }
        val extraFlag = if (isEditor) {
            val editor = findAncestorByClassName(allInOne, "com.miui.keyguard.editor.edit.base.EffectsTemplateView")
            if (editor != null) readEditorExtraFlag(editor)
            else {
                val styleInfo = runCatching {
                    findField(allInOne.javaClass, "mClockStyleInfo")?.get(allInOne)
                }.getOrNull()
                styleInfo?.let { clockStyleInfoExtraFlags[it] } ?: 0
            }
        } else {
            val styleInfo = runCatching {
                findField(allInOne.javaClass, "mClockStyleInfo")?.get(allInOne)
            }.getOrNull()
            styleInfo?.let { clockStyleInfoExtraFlags[it] } ?: readSystemUiTemplateExtraFlag(allInOne.context)
        }
        return if (LockscreenClockExtraFlags.isTilt3dEnabled(extraFlag)) {
            LockscreenClockExtraFlags.readTiltParams(extraFlag)
        } else null
    }

    private fun captureBaselineDateSigMargins(
        allInOne: View,
        rect: Rect,
        forceContainerHeights: Boolean = false,
    ) {
        val dateView = runCatching { findField(allInOne.javaClass, "mTextArea")?.get(allInOne) as? View }.getOrNull()
        val sigView = runCatching { findField(allInOne.javaClass, "mSignatureTextContainer")?.get(allInOne) as? View }.getOrNull()
        val blurContainer = runCatching { findField(allInOne.javaClass, "mBlurBlendContainer")?.get(allInOne) as? View }.getOrNull()
        val animContainer = runCatching { findField(allInOne.javaClass, "mAnimationContainer")?.get(allInOne) as? View }.getOrNull()
        val dateTop = (dateView?.layoutParams as? ViewGroup.MarginLayoutParams)?.topMargin
        val sigTop = (sigView?.layoutParams as? ViewGroup.MarginLayoutParams)?.topMargin
        val existing = baseDateSigMargins[allInOne]
        val keepExistingContainers = !forceContainerHeights && existing != null && existing.baseRect == rect
        val blurH = if (keepExistingContainers) existing.blurContainerHeight else blurContainer?.layoutParams?.height
        val animH = if (keepExistingContainers) existing.animContainerHeight else animContainer?.layoutParams?.height
        baseDateSigMargins[allInOne] = BaseDateSigMargins(Rect(rect), dateTop, sigTop, blurH, animH)
    }

    private fun resolveStatusBarHeightPx(context: Context): Int = runCatching {
        val res = context.resources
        val id = res.getIdentifier("status_bar_height", "dimen", "android")
        if (id != 0) res.getDimensionPixelSize(id) else (36f * res.displayMetrics.density).roundToInt()
    }.getOrDefault((36f * context.resources.displayMetrics.density).roundToInt())

    private fun applyDateAndSignatureTiltAvoidance(
        allInOne: View,
        baseRect: RectF,
        projectedRect: RectF,
        postToHandler: Boolean,
    ) {
        val baseline = baseDateSigMargins[allInOne] ?: run {
            val r = Rect(
                baseRect.left.roundToInt(),
                baseRect.top.roundToInt(),
                baseRect.right.roundToInt(),
                baseRect.bottom.roundToInt(),
            )
            captureBaselineDateSigMargins(allInOne, r)
            baseDateSigMargins[allInOne] ?: return
        }

        val density = allInOne.resources.displayMetrics.density
        val deltaTop = (projectedRect.top - baseRect.top).coerceAtMost(0f)
        val deltaBottom = (projectedRect.bottom - baseRect.bottom).coerceAtLeast(0f)
        val extraTopPad = if (deltaTop < -1f) 6f * density else 0f
        val extraBottomPad = if (deltaBottom > 1f) 6f * density else 0f
        val statusBarH = resolveStatusBarHeightPx(allInOne.context)
        val minSafeDateTop = (statusBarH + 14f * density).roundToInt()
        val canvasH = allInOne.height.takeIf { it > 0 } ?: allInOne.resources.displayMetrics.heightPixels
        val maxSafeSigTop = (canvasH - 110f * density).roundToInt().coerceAtLeast(minSafeDateTop)

        // 跟随组件行开启时，日期/签名位置完全交给 OEM 的 updateTextAreaAndSignaturePosition，
        // 视觉倾斜由 drawChild 容器矩阵完成；不再叠加 margin 避让，否则会被推到框外。
        val followTilt = LockscreenClockExtraFlags.isComponentRowFollowTilt(
            resolveTimeViewExtraFlag(allInOne, false)
        )
        val targetDateTop = if (followTilt) null else baseline.dateTopMargin?.let { orig ->
            min(orig, (orig + deltaTop - extraTopPad).roundToInt().coerceAtLeast(minSafeDateTop))
        }
        val targetSigTop = if (followTilt) null else baseline.sigTopMargin?.let { orig ->
            max(orig, (orig + deltaBottom + extraBottomPad).roundToInt().coerceAtMost(maxSafeSigTop))
        }

        val applyBlock = {
            runCatching {
                // 日期栏 topMargin 完全交给 OEM 的 updateTextAreaAndSignaturePosition 独占，
                // 我们改它会在 AOD 接力阶段和 OEM 抢同一个字段，导致顶部日期栏突然跳一下。
                val sigView = findField(allInOne.javaClass, "mSignatureTextContainer")?.get(allInOne) as? View
                val sigLp = sigView?.layoutParams as? ViewGroup.MarginLayoutParams
                if (sigView != null && sigLp != null && targetSigTop != null && abs(sigLp.topMargin - targetSigTop) >= 2) {
                    sigLp.topMargin = targetSigTop
                    sigView.requestLayout()
                }
                val sigHeight = sigView?.height?.takeIf { it > 0 && sigView.visibility == View.VISIBLE } ?: 0
                val bottomContentY = max(projectedRect.bottom, ((targetSigTop ?: 0) + sigHeight).toFloat())
                val screenH = allInOne.height.takeIf { it > 0 } ?: allInOne.resources.displayMetrics.heightPixels
                val neededContainerH = ceil(bottomContentY + 64f * density).toInt().coerceIn(1, screenH)
                listOf("mBlurBlendContainer", "mAnimationContainer").forEach { fieldName ->
                    val containerView = findField(allInOne.javaClass, fieldName)?.get(allInOne) as? View
                    val lp = containerView?.layoutParams
                    if (containerView != null && lp != null && lp.height > 0 && lp.height < neededContainerH) {
                        lp.height = neededContainerH
                        containerView.requestLayout()
                    }
                }
            }
        }

        if (!postToHandler) {
            applyBlock()
        } else if (pendingDateSigUpdates.add(allInOne)) {
            allInOne.post {
                pendingDateSigUpdates.remove(allInOne)
                applyBlock()
            }
        }
    }

    private fun restoreDateAndSignatureTiltAvoidance(allInOne: View) {
        val baseline = baseDateSigMargins[allInOne] ?: return
        val dateView = runCatching { findField(allInOne.javaClass, "mTextArea")?.get(allInOne) as? View }.getOrNull()
        val sigView = runCatching { findField(allInOne.javaClass, "mSignatureTextContainer")?.get(allInOne) as? View }.getOrNull()
        val blurContainer = runCatching { findField(allInOne.javaClass, "mBlurBlendContainer")?.get(allInOne) as? View }.getOrNull()
        val animContainer = runCatching { findField(allInOne.javaClass, "mAnimationContainer")?.get(allInOne) as? View }.getOrNull()
        val dateLp = dateView?.layoutParams as? ViewGroup.MarginLayoutParams
        val sigLp = sigView?.layoutParams as? ViewGroup.MarginLayoutParams
        val blurLp = blurContainer?.layoutParams
        val animLp = animContainer?.layoutParams
        val baseDateTop = baseline.dateTopMargin
        val baseSigTop = baseline.sigTopMargin
        val baseBlurH = baseline.blurContainerHeight
        val baseAnimH = baseline.animContainerHeight
        // 日期栏 topMargin 由 OEM 独占，不恢复；只恢复签名和容器高度
        val needSig = sigView != null && sigLp != null && baseSigTop != null &&
            abs(sigLp.topMargin - baseSigTop) >= 2
        val needBlur = blurContainer != null && blurLp != null && baseBlurH != null && baseBlurH > 0 &&
            blurLp.height > 0 && blurLp.height != baseBlurH
        val needAnim = animContainer != null && animLp != null && baseAnimH != null && baseAnimH > 0 &&
            animLp.height > 0 && animLp.height != baseAnimH
        if (!needSig && !needBlur && !needAnim) return
        if (!pendingDateSigUpdates.add(allInOne)) return
        allInOne.post {
            pendingDateSigUpdates.remove(allInOne)
            runCatching {
                if (needSig && sigView != null && sigLp != null && baseSigTop != null) {
                    sigLp.topMargin = baseSigTop
                    sigView.requestLayout()
                }
                if (needBlur && blurContainer != null && blurLp != null && baseBlurH != null) {
                    blurLp.height = baseBlurH
                    blurContainer.requestLayout()
                }
                if (needAnim && animContainer != null && animLp != null && baseAnimH != null) {
                    animLp.height = baseAnimH
                    animContainer.requestLayout()
                }
            }
        }
    }

    // ThemeManager 11.5.2.0 ships a separately obfuscated copy of the clock and editor.
    private val themeClockFields = mapOf(
        "com.miui.clock.allInOne.AllInOneBase" to mapOf(
            "mClockStyleInfo" to "ac", "mClockViewRect" to "as", "mTextMeasurePaint" to "uj84",
            "mHourView" to "bv", "mMinuteView" to "an", "mColonView" to "id",
            "mAllInOneWeight" to "ax", "m24HourFormat" to "bq",
            "mDoubleRow" to "bg", "mColonShow" to "az", "mInNotificationState" to "ba",
            "mTextArea" to "ad", "mSignatureTextContainer" to "ay",
        ),
        TIME_VIEW_CLASS to mapOf(
            "textPaint" to "u", "mFontStyle" to "v", "mText" to "z", "weight" to "q",
            "width" to "n", "height" to "g", "textSizePx" to "s",
            "mTextPath" to "i", "mColonPath" to "e", "mMinuteOnlyPath" to "j", "mTextBounds" to "h",
            "mDrawTextX" to "t", "mDrawTextY" to "r", "textTop" to "a", "fontAlpha" to "p",
            "mColonAlpha" to "m", "mColonSplitIndex" to "o", "mColonAdvanceWidth" to "b",
            "isMiGlassEffectEnable" to "d", "glassData" to "w",
        ),
        "com.miui.keyguard.editor.edit.allinone.AllInOneFontEditor" to mapOf(
            "fontAdapter" to "b", "hollowAdapter" to "a", "selectorView" to "t",
            "selectedFontStyle" to "p", "restoreHollowIndexAfterFontBack" to "o",
        ),
        "com.miui.keyguard.editor.edit.base.FontEditor" to mapOf("adapter" to "l"),
        "com.miui.keyguard.editor.edit.base.BaseClockView" to mapOf("currentClockBean" to "f51967s"),
        "com.miui.keyguard.editor.edit.view.StyleSelectorAdapter" to mapOf(
            "data" to "k", "selectedIndex" to "n", "selectedItemView" to "q",
        ),
    )

    private val themeClockMethods = mapOf(
        "com.miui.clock.allInOne.AllInOneBase" to mapOf("updateFontType" to "wlev"),
        "com.miui.clock.module.ClockStyleInfo" to mapOf("getFontStyle" to "t"),
        "com.miui.clock.utils.MiuiBlurUtils" to mapOf(
            "simplifyPath" to "o", "setPaintGlassEffect" to "nn86", "setMiGlassClip" to "lrht", "setMiGlass" to "f",
        ),
        "com.miui.keyguard.editor.edit.base.AbstractEditor" to mapOf("getEditCallback" to "zy"),
        "com.miui.keyguard.editor.edit.allinone.AllInOneFontEditor" to mapOf(
            "isFontStyleSupportHollow" to "l", "updateHollowStyleAvailability" to "uv6",
        ),
        "com.miui.keyguard.editor.edit.view.StyleSelectorAdapter" to mapOf(
            "getSelectedIndex" to "hyr", "setSelectedIndex" to "j",
        ),
    )

    private fun findClockMethod(type: Class<*>, name: String, vararg parameters: Class<*>): Method? {
        var current: Class<*>? = type
        while (current != null && current != Any::class.java) {
            val owner = current
            val alias = if (owner.classLoader == themeManagerClockClassLoader) themeClockMethods[owner.name]?.get(name) else null
            val method = runCatching { owner.getDeclaredMethod(alias ?: name, *parameters) }.getOrNull()
            if (method != null) return method.apply { isAccessible = true }
            current = owner.superclass
        }
        return null
    }

    private fun findField(type: Class<*>, name: String): Field? {
        var current: Class<*>? = type
        while (current != null && current != Any::class.java) {
            runCatching {
                val alias = if (current.classLoader == themeManagerClockClassLoader) themeClockFields[current.name]?.get(name) else null
                return current.getDeclaredField(alias ?: name).apply { isAccessible = true }
            }
            current = current.superclass
        }
        return null
    }

    private fun localizedClockAvoidanceLabel(): String {
        val lang = Locale.getDefault().language
        return when {
            lang.equals("ja", ignoreCase = true) -> "時計の回避"
            lang.equals("zh", ignoreCase = true) -> "时钟避让"
            else -> "Clock Avoidance"
        }
    }

    private fun localizedHorizontalMoveLabel(): String {
        val lang = Locale.getDefault().language
        return when {
            lang.equals("ja", ignoreCase = true) -> "時計の水平移動制限を解除"
            lang.equals("zh", ignoreCase = true) -> "解除时钟水平移动限制"
            else -> "Unlock Horizontal Clock Move"
        }
    }

    private fun localizedTilt3dLabel(): String {
        val lang = Locale.getDefault().language
        return when {
            lang.equals("ja", ignoreCase = true) -> "3D 傾斜時計"
            lang.equals("zh", ignoreCase = true) -> "3D 倾斜时钟"
            else -> "3D Tilted Clock"
        }
    }

    private fun localizedTiltSlopeLabel(): String {
        val lang = Locale.getDefault().language
        return when {
            lang.equals("ja", ignoreCase = true) -> "傾き角度"
            lang.equals("zh", ignoreCase = true) -> "倾斜角度"
            else -> "Slope"
        }
    }

    private fun localizedTiltYawLabel(): String {
        val lang = Locale.getDefault().language
        return when {
            lang.equals("ja", ignoreCase = true) -> "3D 回転"
            lang.equals("zh", ignoreCase = true) -> "3D 旋转"
            else -> "3D Yaw"
        }
    }

    private fun localizedTiltDepthLabel(): String {
        val lang = Locale.getDefault().language
        return when {
            lang.equals("ja", ignoreCase = true) -> "立体厚み"
            lang.equals("zh", ignoreCase = true) -> "立体厚度"
            else -> "3D Depth"
        }
    }

    private fun localizedComponentRowFollowLabel(): String {
        val lang = Locale.getDefault().language
        return when {
            lang.equals("ja", ignoreCase = true) -> "コンポーネント行が時計の変形に追従"
            lang.equals("zh", ignoreCase = true) -> "组件行跟随时钟形变"
            else -> "Component Row Follows Clock Tilt"
        }
    }

    private fun localizedFullAodKeepTiltLabel(): String {
        val lang = Locale.getDefault().language
        return when {
            lang.equals("ja", ignoreCase = true) -> "3D時計を保持"
            lang.equals("zh", ignoreCase = true) -> "保持3D时钟"
            else -> "Keep 3D Clock in Full AOD"
        }
    }

    companion object {
        private const val SW_FULL_AOD_KEEP_TILT = "lockscreen.clock_full_aod_keep_tilt"
        private const val TIME_VIEW_CLASS = "com.miui.clock.allInOne.TimeView"
        private const val INJECTED_AVOID_ROW_TAG = "hyperchanger_clock_avoidance_row"
        private const val INJECTED_TILT_ROW_TAG = "hyperchanger_clock_tilt_3d_row"
        private const val INJECTED_TILT_SLIDERS_TAG = "hyperchanger_clock_tilt_3d_sliders"
        private const val INJECTED_HORIZONTAL_ROW_TAG = "hyperchanger_clock_horizontal_row"
        private const val INJECTED_COMPONENT_ROW_FOLLOW_TAG = "hyperchanger_clock_component_row_follow"
        private const val KEY_COMPONENT_ROW_FOLLOWS_TILT = "lockscreen_clock_component_row_follows_tilt"
        private const val INJECTED_FULL_AOD_KEEP_TILT_TAG = "hyperchanger_clock_full_aod_keep_tilt"
        /** 1f = 完整 3D 倾斜，0f = 完全摆平；独立于 HMC，只由睡眠/唤醒事件驱动。 */
        @Volatile private var sTiltRecovery = 1f
        @Volatile private var sTiltRecoveryTarget = 1f
        private var sTiltRecoveryAnimator: android.animation.ValueAnimator? = null
        @Volatile private var sFullAodKeepTiltCached: Boolean = false
        private val sFullAodKeepTiltListeners = java.util.concurrent.CopyOnWriteArrayList<() -> Unit>()

        internal fun registerFullAodKeepTiltChangeListener(listener: () -> Unit) {
            sFullAodKeepTiltListeners.addIfAbsent(listener)
        }

        internal fun readFullAodKeepTiltState(context: Context?): Boolean {
            if (context != null) {
                runCatching {
                    sFullAodKeepTiltCached = Settings.System.getInt(
                        context.contentResolver,
                        KEY_FULL_AOD_KEEP_TILT_SYSTEM,
                        if (sFullAodKeepTiltCached) 1 else 0,
                    ) != 0
                }
            }
            return sFullAodKeepTiltCached
        }

        internal fun setFullAodKeepTiltState(context: Context?, enabled: Boolean) {
            sFullAodKeepTiltCached = enabled
            if (context != null) {
                runCatching {
                    Settings.System.putInt(
                        context.contentResolver,
                        KEY_FULL_AOD_KEEP_TILT_SYSTEM,
                        if (enabled) 1 else 0,
                    )
                }
            }
            sFullAodKeepTiltListeners.forEach { runCatching { it() } }
        }

        private const val KEY_FULL_AOD_KEEP_TILT_SYSTEM = "hyperchanger_lockscreen_clock_full_aod_keep_tilt"

        @JvmStatic fun isFullAodKeepTiltEnabled(): Boolean = sFullAodKeepTiltCached

        /** 给 Main.sleep 判断全屏 AOD「保持3D时钟」用：取当前壁纸的 extraFlag。 */
        @Volatile private var sCurrentExtraFlag: ((View) -> Int)? = null
        fun registerExtraFlagProvider(cb: (View) -> Int) { sCurrentExtraFlag = cb }
        @JvmStatic fun currentExtraFlag(view: View): Int = sCurrentExtraFlag?.invoke(view) ?: 0
        @Volatile private var sReadFullAodKeepTilt: (() -> Boolean)? = null
        fun registerFullAodKeepTiltReader(cb: () -> Boolean) { sReadFullAodKeepTilt = cb }
        @JvmStatic fun currentFullAodKeepTilt(): Boolean = sReadFullAodKeepTilt?.invoke() ?: false
        @Volatile private var sFullAodKeepTiltWriter: ((Boolean) -> Unit)? = null
        fun registerFullAodKeepTiltWriter(cb: (Boolean) -> Unit) { sFullAodKeepTiltWriter = cb }
        @JvmStatic fun setFullAodKeepTilt(enabled: Boolean) {
            sFullAodKeepTiltWriter?.invoke(enabled)
            onTiltRecoveryFrame()   // 热生效：立即重算矩阵并刷新活动时钟
        }

        @Volatile private var sInvalidateClockRoots: (() -> Unit)? = null
        fun registerClockRootsInvalidator(cb: () -> Unit) { sInvalidateClockRoots = cb }
        @Volatile private var sSyncComponentRowMatrix: ((View) -> Unit)? = null
        fun registerComponentRowMatrixSync(cb: (View) -> Unit) { sSyncComponentRowMatrix = cb }
        /** 动画每帧先同步组件行矩阵（不等 OEM 重排），再 invalidate 触发绘制。 */
        fun onTiltRecoveryFrame() {
            runCatching { sInvalidateClockRoots?.invoke() }
        }

        /**
         * 对称连贯过渡：灭屏 1→0（120ms，斜→平，对齐锁屏→AOD SystemUI 接力），
         * 亮屏 0→1（160ms，平→斜）。AOD 终态由 isAodClockType 硬拦 rec=0 兜底，
         * 所以过渡能看到动画，到位后一定是平的。
         */
        @JvmStatic fun setTiltRecovery(value: Float) {
            val target = value.coerceIn(0f, 1f)
            sTiltRecoveryTarget = target
            val apply = fun() {
                sTiltRecoveryAnimator?.cancel()
                sTiltRecoveryAnimator = null
                val from = sTiltRecovery
                if (kotlin.math.abs(from - target) < 0.001f) {
                    sTiltRecovery = target
                    onTiltRecoveryFrame()
                    return
                }
                sTiltRecoveryAnimator = android.animation.ValueAnimator.ofFloat(from, target).apply {
                    duration = if (target <= 0.001f) 120L else 160L
                    interpolator = android.view.animation.PathInterpolator(0.25f, 0.1f, 0.25f, 1f)
                    addUpdateListener { a ->
                        sTiltRecovery = a.animatedValue as Float
                        onTiltRecoveryFrame()
                    }
                    start()
                }
            }
            if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
                apply()
            } else {
                android.os.Handler(android.os.Looper.getMainLooper()).post(apply)
            }
        }
    }
}

/**
 * 1D horizontal top-contour profile of the lockscreen foreground subject silhouette.
 * Each bin stores the normalized Y coordinate [0f..1f] of the topmost opaque foreground pixel
 * (1f = no subject present in that horizontal column).
 */
internal class SubjectContourProfile private constructor(
    private val topY: FloatArray,
    val hasValidSubject: Boolean,
) {
    /** Returns a robust low-percentile Y across [startNormX, endNormX] to ignore 1px stray edge hairs. */
    fun percentileYInRange(startNormX: Float, endNormX: Float, percentile: Float = 0.15f): Float {
        if (topY.isEmpty()) return 1f
        val last = topY.size - 1
        val i0 = (startNormX * last).roundToInt().coerceIn(0, last)
        val i1 = (endNormX * last).roundToInt().coerceIn(i0, last)
        val count = i1 - i0 + 1
        if (count == 1) return topY[i0]
        val slice = FloatArray(count) { topY[i0 + it] }
        slice.sort()
        val idx = (percentile * (count - 1)).roundToInt().coerceIn(0, count - 1)
        return slice[idx]
    }

    /**
     * Estimates a dominant subject edge slope in degrees via linear regression across [0.18..0.82].
     * Returns null when there are too few valid silhouette columns or the slope is nearly flat.
     */
    fun estimateTiltSlopeDeg(): Float? {
        if (!hasValidSubject || topY.isEmpty()) return null
        val n = topY.size
        val i0 = (n * 0.18f).toInt().coerceIn(0, n - 1)
        val i1 = (n * 0.82f).toInt().coerceIn(i0, n - 1)
        var count = 0
        var sumX = 0.0
        var sumY = 0.0
        var sumXX = 0.0
        var sumXY = 0.0
        for (i in i0..i1) {
            val y = topY[i]
            if (y >= 0.98f || y <= 0.05f) continue
            val x = i.toDouble() / (n - 1).coerceAtLeast(1)
            // Aspect-approximate Y into screen width units (typical phone ~1:2.2).
            val yScaled = y.toDouble() * 2.2
            sumX += x
            sumY += yScaled
            sumXX += x * x
            sumXY += x * yScaled
            count++
        }
        if (count < n / 8) return null
        val denom = count * sumXX - sumX * sumX
        if (abs(denom) < 1e-6) return null
        val slope = (count * sumXY - sumX * sumY) / denom
        val deg = Math.toDegrees(atan(slope)).toFloat()
        if (!deg.isFinite() || abs(deg) < 2.5f) return null
        return deg.coerceIn(-20f, 20f)
    }

    companion object {
        private const val BINS = 160
        private const val ROWS = 240
        private const val ALPHA_THRESHOLD = 112

        fun fromBitmap(
            bitmap: Bitmap,
            matrix: Matrix?,
            viewportWidth: Int,
            viewportHeight: Int,
        ): SubjectContourProfile {
            val bw = bitmap.width
            val bh = bitmap.height
            if (bw <= 0 || bh <= 0 || viewportWidth <= 0 || viewportHeight <= 0) {
                return SubjectContourProfile(FloatArray(BINS) { 1f }, false)
            }

            val invMatrix = Matrix()
            val hasInverse = if (matrix != null && !matrix.isIdentity) {
                matrix.invert(invMatrix)
            } else {
                val scale = max(viewportWidth.toFloat() / bw, viewportHeight.toFloat() / bh)
                val dx = (viewportWidth - bw * scale) * 0.5f
                val dy = (viewportHeight - bh * scale) * 0.5f
                val centerCrop = Matrix().apply {
                    setScale(scale, scale)
                    postTranslate(dx, dy)
                }
                centerCrop.invert(invMatrix)
            }

            val sampleW = min(bw, 256)
            val sampleH = min(bh, 480)
            val sampled = if (bw == sampleW && bh == sampleH && bitmap.config == Bitmap.Config.ARGB_8888) {
                bitmap
            } else {
                Bitmap.createScaledBitmap(bitmap, sampleW, sampleH, true)
            }
            val ownedSample = sampled !== bitmap
            val pixels = IntArray(sampleW * sampleH)
            try {
                sampled.getPixels(pixels, 0, sampleW, 0, 0, sampleW, sampleH)
            } finally {
                if (ownedSample) sampled.recycle()
            }

            val sxScale = sampleW.toFloat() / bw
            val syScale = sampleH.toFloat() / bh
            val raw = FloatArray(BINS) { 1f }
            val pt = FloatArray(2)
            var opaqueColumns = 0

            for (bx in 0 until BINS) {
                val vx = (bx + 0.5f) / BINS * viewportWidth
                var consecutive = 0
                var foundRow = -1
                val startRow = (ROWS * 0.03f).toInt()
                for (ry in startRow until ROWS) {
                    val vy = (ry + 0.5f) / ROWS * viewportHeight
                    val sx: Int
                    val sy: Int
                    if (hasInverse) {
                        pt[0] = vx
                        pt[1] = vy
                        invMatrix.mapPoints(pt)
                        sx = (pt[0] * sxScale).toInt()
                        sy = (pt[1] * syScale).toInt()
                    } else {
                        sx = (bx * sampleW) / BINS
                        sy = (ry * sampleH) / ROWS
                    }
                    val alpha = if (sx in 0 until sampleW && sy in 0 until sampleH) {
                        (pixels[sy * sampleW + sx] ushr 24) and 0xFF
                    } else {
                        0
                    }
                    if (alpha >= ALPHA_THRESHOLD) {
                        consecutive++
                        if (consecutive >= 2) {
                            foundRow = ry - 1
                            break
                        }
                    } else {
                        consecutive = 0
                    }
                }
                if (foundRow >= 0) {
                    raw[bx] = foundRow.toFloat() / ROWS
                    opaqueColumns++
                }
            }

            // 5-tap median smoothing for organic silhouette transitions
            val smoothed = FloatArray(BINS) { i ->
                val win = FloatArray(5) { k -> raw[(i + k - 2).coerceIn(0, BINS - 1)] }
                win.sort()
                win[2]
            }

            val hasValid = opaqueColumns >= BINS / 16
            return SubjectContourProfile(smoothed, hasValid)
        }
    }
}
