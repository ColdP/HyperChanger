// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 btm_m
package btm.m.os4.systemuihook

import android.app.Activity
import android.content.Context
import android.content.SharedPreferences
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.RenderEffect
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IInterface
import android.os.Looper
import android.text.Html
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import btm.m.os4.systemuihook.ModuleLog as Log
import io.github.libxposed.api.XposedInterface.ExceptionMode
import io.github.libxposed.api.XposedModule
import java.lang.ref.WeakReference
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.util.WeakHashMap
import java.util.concurrent.Executors
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Full-coverage UI restyler for HyperOS System Updater (`com.android.updater.UpdateActivity`).
 *
 * Preserves the native UpdateActivity hierarchy and UpdateService AIDL bindings underneath while
 * projecting a live, reactive ColorOS / iOS / OneUI interface styled strictly with HyperOS
 * branding (official extracted HyperOS vector logo adapting to light/dark mode) across all states:
 * checking, up-to-date, update available (OTA/Patch/XMS/COTA/APEX), downloading, paused,
 * verifying/checking local package, installing/optimizing/merging, ready to reboot, and network
 * error.
 */
internal class SystemUpdateUiHook(
    private val module: XposedModule,
    private val logTag: String = "SystemUpdateUiHook",
) {
    private val controllers = WeakHashMap<Activity, UpdaterOverlayController>()
    private val ioExecutor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())

    fun install(classLoader: ClassLoader, preferences: SharedPreferences) {
        val updateActivityClass = runCatching {
            classLoader.loadClass("com.android.updater.UpdateActivity")
        }.getOrNull() ?: return

        hookMethod(updateActivityClass, "onCreate", arrayOf(Bundle::class.java), "create") { activity ->
            val settings = readSystemUpdateUiSettings(preferences)
            if (!settings.isActive) detachController(activity)
            else attachOrRefresh(activity, preferences, settings)
        }

        hookMethod(updateActivityClass, "onResume", emptyArray(), "resume") { activity ->
            val settings = readSystemUpdateUiSettings(preferences)
            if (!settings.isActive) detachController(activity)
            else attachOrRefresh(activity, preferences, settings)
        }

        hookMethod(updateActivityClass, "onConfigurationChanged", arrayOf(Configuration::class.java), "config") { activity ->
            val settings = readSystemUpdateUiSettings(preferences)
            if (!settings.isActive) detachController(activity)
            else attachOrRefresh(activity, preferences, settings)
        }

        hookMethod(updateActivityClass, "onDestroy", emptyArray(), "destroy") { activity ->
            detachController(activity)
        }

        hookMethod(
            updateActivityClass,
            "setDownloadUIProgress",
            arrayOf(Int::class.javaPrimitiveType!!, String::class.java, Int::class.javaPrimitiveType!!),
            "progress",
        ) { activity ->
            controllers[activity]?.scheduleSync()
        }

        updateActivityClass.declaredMethods.forEach { method ->
            val name = method.name
            val params = method.parameterTypes
            val shouldTrack = when {
                name == "S3" && params.size == 1 && params[0] == Int::class.javaPrimitiveType -> true
                name == "O1" && params.isEmpty() -> true
                name == "T4" && params.isEmpty() -> true
                name == "v4" && params.size >= 7 -> true
                name == "L4" && params.size == 1 -> true
                name == "P4" && params.size == 2 -> true
                name == "onNewIntent" && params.size == 1 -> true
                else -> false
            }
            if (shouldTrack) {
                runCatching {
                    module.hook(method)
                        .setExceptionMode(ExceptionMode.PROTECTIVE)
                        .setId("system-update-ui:track-$name")
                        .intercept { chain ->
                            val result = chain.proceed()
                            (chain.thisObject as? Activity)?.let { act ->
                                controllers[act]?.scheduleSync()
                            }
                            result
                        }
                }
            }
        }

        runCatching {
            val textProgressClass = classLoader.loadClass("com.android.updater.widget.TextProgress")
            textProgressClass.declaredMethods
                .filter { it.name == "setName" || it.name == "setProgress" }
                .forEachIndexed { idx, method ->
                    module.hook(method)
                        .setExceptionMode(ExceptionMode.PROTECTIVE)
                        .setId("system-update-ui:tp-$idx")
                        .intercept { chain ->
                            val result = chain.proceed()
                            val view = chain.thisObject as? View
                            findActivity(view?.context)?.let { act ->
                                controllers[act]?.scheduleSync()
                            }
                            result
                        }
                }
        }
    }

    private fun hookMethod(
        clazz: Class<*>,
        name: String,
        params: Array<Class<*>>,
        id: String,
        after: (Activity) -> Unit,
    ) {
        val method = runCatching { clazz.getDeclaredMethod(name, *params) }.getOrNull() ?: return
        runCatching {
            module.hook(method)
                .setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("system-update-ui:$id")
                .intercept { chain ->
                    val result = chain.proceed()
                    (chain.thisObject as? Activity)?.let { act ->
                        mainHandler.post { runCatching { after(act) } }
                    }
                    result
                }
        }.onFailure { error ->
            HookModuleLogger.log(module, Log.WARN, logTag, "Could not hook UpdateActivity.$name", error)
        }
    }

    private fun attachOrRefresh(
        activity: Activity,
        preferences: SharedPreferences,
        settings: SystemUpdateUiSettings,
    ) {
        if (activity.isFinishing || activity.isDestroyed) return
        val existing = controllers[activity]
        if (existing != null) {
            existing.updateSettings(settings)
            existing.scheduleSync(immediate = true)
            return
        }
        val controller = UpdaterOverlayController(activity, preferences, settings, ioExecutor, mainHandler)
        controllers[activity] = controller
        controller.attach()
    }

    private fun detachController(activity: Activity) {
        controllers.remove(activity)?.detach()
    }

    private fun findActivity(context: Context?): Activity? {
        var ctx = context
        while (ctx is android.content.ContextWrapper) {
            if (ctx is Activity) return ctx
            ctx = ctx.baseContext
        }
        return ctx as? Activity
    }
}

private enum class UpdaterUiState {
    CHECKING,
    UP_TO_DATE,
    UPDATE_AVAILABLE,
    DOWNLOADING,
    PAUSED,
    INSTALLING,
    READY_TO_REBOOT,
    ERROR,
}

private data class ChangelogEntry(
    val title: String,
    val body: String,
    val isNotice: Boolean = false,
)

private data class NativeSnapshot(
    val state: UpdaterUiState,
    val rawVersionLine: String,
    val versionCode: String,
    val packageSize: String,
    val progressRatio: Float,
    val progressIndeterminate: Boolean,
    val progressLabel: String,
    val progressClickable: Boolean,
    val primaryButtonVisible: Boolean,
    val primaryButtonText: String,
    val delayButtonVisible: Boolean,
    val delayButtonText: String,
    val errorText: String,
    val changelog: List<ChangelogEntry>,
    val systemLogoDrawable: Drawable?,
    val hasOverflowMenu: Boolean,
)

private class UpdaterOverlayController(
    activity: Activity,
    private val preferences: SharedPreferences,
    private var settings: SystemUpdateUiSettings,
    private val ioExecutor: java.util.concurrent.ExecutorService,
    private val mainHandler: Handler,
) {
    private val activityRef = WeakReference(activity)
    private var overlayRoot: FrameLayout? = null
    private var bgAmbientView: AmbientBackdropView? = null
    private var bgImageView: ImageView? = null
    private var bgDimView: View? = null

    private var topBar: LinearLayout? = null
    private var backContainer: LinearLayout? = null
    private var backButton: FrameLayout? = null
    private var backIconView: ImageView? = null
    private var backLabelView: TextView? = null
    private var topTitleView: TextView? = null
    private var moreButton: FrameLayout? = null
    private var moreIconView: ImageView? = null

    private var scrollView: ScrollView? = null
    private var scrollContent: LinearLayout? = null
    private var heroTopSpacer: View? = null
    private var heroContainer: LinearLayout? = null
    private var heroPrimaryView: TextView? = null
    private var heroLogoImage: ImageView? = null
    private var heroSecondaryView: TextView? = null
    private var heroDeviceView: TextView? = null
    private var heroSubStatusView: TextView? = null
    private var heroCheckingSpinner: ProgressBar? = null
    private var heroBottomSpacer: View? = null

    private var cardWrapper: FrameLayout? = null
    private var cardContainer: LinearLayout? = null
    private var cardHeaderRow: LinearLayout? = null
    private var cardBadgeView: ImageView? = null
    private var cardHeaderTextCol: LinearLayout? = null
    private var cardTitleView: TextView? = null
    private var cardSubtitleView: TextView? = null

    private var progressSection: LinearLayout? = null
    private var progressStatusView: TextView? = null
    private var progressPercentView: TextView? = null
    private var progressTrack: FrameLayout? = null
    private var progressFill: View? = null
    private var progressIndeterminateBar: ProgressBar? = null

    private var changelogDivider: View? = null
    private var changelogHeaderTitle: TextView? = null
    private var changelogBodyContainer: LinearLayout? = null
    private var iosLearnMoreLink: TextView? = null

    private var cardActionsDivider: View? = null
    private var cardInlineButton: TextView? = null
    private var cardInlineSecondaryButton: TextView? = null
    private var iosFooterCaption: TextView? = null

    private var bottomBar: LinearLayout? = null
    private var primaryCtaButton: TextView? = null
    private var secondaryCtaButton: TextView? = null

    private var changelogExpanded: Boolean = settings.changelogDefaultExpanded
    private var userToggledChangelog = false
    private var lastChangelogKey = ""
    private var loadedBgKey = ""
    private var loadedBgBitmap: Bitmap? = null
    private var loadedLogoKey = ""
    private var loadedLogoDrawable: Drawable? = null
    private var lastStatusBarInset = 0
    private var lastNavBarInset = 0
    private var syncScheduled = false
    private var layoutListener: ViewTreeObserver.OnGlobalLayoutListener? = null
    private var periodicSyncRunnable: Runnable? = null

    private val syncRunnable = Runnable {
        syncScheduled = false
        syncFromNative()
    }

    fun updateSettings(newSettings: SystemUpdateUiSettings) {
        val styleChanged = settings.style != newSettings.style || settings.themeMode != newSettings.themeMode
        settings = newSettings
        if (styleChanged || !userToggledChangelog) {
            changelogExpanded = newSettings.changelogDefaultExpanded
        }
        applyThemeAndStaticStyle()
    }

    fun attach() {
        val activity = activityRef.get() ?: return
        val decor = activity.window?.decorView as? ViewGroup ?: return
        if (overlayRoot != null) return

        setupEdgeToEdge(activity)
        // Keep the native MIUIX ActionBar alive & laid out behind our full-screen overlay
        // (do NOT call bar.hide()), so its EndActionMenuPresenter retains valid top-right anchor
        // bounds and pops up the genuine HyperOS / MIUIX system overflow menu when triggered.

        val root = FrameLayout(activity).apply {
            tag = OVERLAY_TAG
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
            isClickable = true
            isFocusable = true
            elevation = dp(activity, 32f)
        }
        overlayRoot = root

        buildHierarchy(activity, root)
        decor.addView(root)

        root.setOnApplyWindowInsetsListener { _, insets ->
            val sb = insets.getInsets(WindowInsets.Type.statusBars()).top
            val nb = insets.getInsets(WindowInsets.Type.navigationBars()).bottom
            if (sb != lastStatusBarInset || nb != lastNavBarInset) {
                lastStatusBarInset = sb
                lastNavBarInset = nb
                applyInsets()
            }
            insets
        }
        root.requestApplyInsets()

        val contentRoot = activity.findViewById<View>(android.R.id.content)
        val listener = ViewTreeObserver.OnGlobalLayoutListener { scheduleSync() }
        layoutListener = listener
        contentRoot?.viewTreeObserver?.addOnGlobalLayoutListener(listener)

        val heartbeat = object : Runnable {
            override fun run() {
                val act = activityRef.get()
                if (act == null || act.isFinishing || act.isDestroyed || overlayRoot == null) return
                syncFromNative()
                mainHandler.postDelayed(this, 450L)
            }
        }
        periodicSyncRunnable = heartbeat
        mainHandler.postDelayed(heartbeat, 300L)

        applyThemeAndStaticStyle()
        scheduleSync(immediate = true)
    }

    fun detach() {
        periodicSyncRunnable?.let { mainHandler.removeCallbacks(it) }
        periodicSyncRunnable = null
        mainHandler.removeCallbacks(syncRunnable)
        val activity = activityRef.get()
        if (activity != null) {
            val contentRoot = activity.findViewById<View>(android.R.id.content)
            layoutListener?.let {
                runCatching { contentRoot?.viewTreeObserver?.removeOnGlobalLayoutListener(it) }
            }
            overlayRoot?.let { view ->
                (view.parent as? ViewGroup)?.removeView(view)
            }
        }
        layoutListener = null
        overlayRoot = null
    }

    fun scheduleSync(immediate: Boolean = false) {
        if (immediate) {
            mainHandler.removeCallbacks(syncRunnable)
            syncScheduled = false
            syncFromNative()
            return
        }
        if (syncScheduled) return
        syncScheduled = true
        mainHandler.postDelayed(syncRunnable, 50L)
    }

    private fun isDarkEffective(context: Context): Boolean = when (settings.themeMode) {
        UPDATER_THEME_LIGHT -> false
        UPDATER_THEME_DARK -> true
        else -> (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
    }

    private fun isColorOsCosmicDark(dark: Boolean): Boolean =
        settings.style == SYSTEM_UPDATE_UI_STYLE_COLOROS &&
            (dark || settings.backgroundMode == UPDATER_BG_MODE_STYLE_DEFAULT)

    private fun setupEdgeToEdge(activity: Activity) {
        runCatching {
            val window = activity.window ?: return
            @Suppress("DEPRECATION")
            window.setDecorFitsSystemWindows(false)
            @Suppress("DEPRECATION")
            window.statusBarColor = Color.TRANSPARENT
            @Suppress("DEPRECATION")
            window.navigationBarColor = Color.TRANSPARENT
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                window.isNavigationBarContrastEnforced = false
            }
            updateSystemBarAppearance(activity)
        }
    }

    private fun updateSystemBarAppearance(activity: Activity) {
        runCatching {
            val dark = isDarkEffective(activity)
            val lightIcons = dark || isColorOsCosmicDark(dark)
            val controller = activity.window?.insetsController ?: return
            val flags = if (lightIcons) 0 else (
                WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                    WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
                )
            controller.setSystemBarsAppearance(
                flags,
                WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                    WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS,
            )
        }
    }

    private fun buildHierarchy(activity: Activity, root: FrameLayout) {
        // 1. Background stack
        val ambient = AmbientBackdropView(activity).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            )
        }
        bgAmbientView = ambient
        root.addView(ambient)

        val bgImg = ImageView(activity).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            )
            scaleType = ImageView.ScaleType.MATRIX
            visibility = View.GONE
        }
        bgImageView = bgImg
        root.addView(bgImg)

        val dim = View(activity).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            )
            visibility = View.GONE
        }
        bgDimView = dim
        root.addView(dim)

        // 2. Main column
        val mainColumn = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            )
        }
        root.addView(mainColumn)

        // Top bar
        val bar = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
            setPadding(dpInt(activity, 14f), dpInt(activity, 8f), dpInt(activity, 14f), dpInt(activity, 8f))
        }
        topBar = bar
        mainColumn.addView(bar)

        // Back button container (icon + optional iOS "Back"/"返回" label)
        val backGroup = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
            isClickable = true
            isFocusable = true
            setOnClickListener {
                @Suppress("DEPRECATION")
                activityRef.get()?.onBackPressed()
            }
        }
        backContainer = backGroup

        val backBtn = createTopBarIconButton(activity, isBack = true)
        backButton = backBtn
        backIconView = backBtn.getChildAt(0) as ImageView
        backGroup.addView(backBtn)

        val backLabel = TextView(activity).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                marginStart = dpInt(activity, -4f)
            }
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            typeface = Typeface.create("sans-serif", Typeface.NORMAL)
            visibility = View.GONE
        }
        backLabelView = backLabel
        backGroup.addView(backLabel)
        bar.addView(backGroup)

        val titleTv = TextView(activity).apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dpInt(activity, 8f)
                marginEnd = dpInt(activity, 8f)
            }
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        }
        topTitleView = titleTv
        bar.addView(titleTv)

        val moreBtn = createTopBarIconButton(activity, isBack = false).apply {
            setOnClickListener { triggerNativeOverflowMenu() }
        }
        moreButton = moreBtn
        moreIconView = moreBtn.getChildAt(0) as ImageView
        bar.addView(moreBtn)

        // Scrollable content body
        val scroll = ScrollView(activity).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f,
            )
            isFillViewport = true
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_ALWAYS
        }
        scrollView = scroll
        mainColumn.addView(scroll)

        val contentCol = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
            )
            clipChildren = false
            clipToPadding = false
        }
        scrollContent = contentCol
        scroll.addView(contentCol)

        // Top flexible spacer (centers hero cleanly in OneUI & iOS idle states)
        val topSpacer = View(activity).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 0.9f)
            visibility = View.GONE
        }
        heroTopSpacer = topSpacer
        contentCol.addView(topSpacer)

        // Hero section
        val hero = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
            setPadding(dpInt(activity, 24f), dpInt(activity, 24f), dpInt(activity, 24f), dpInt(activity, 16f))
            setOnClickListener {
                if (settings.preserveSevenTapUnlock) triggerNativeSevenTap()
            }
        }
        heroContainer = hero
        contentCol.addView(hero)

        val primaryTv = TextView(activity).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
            includeFontPadding = false
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            gravity = Gravity.CENTER
            visibility = View.GONE
        }
        heroPrimaryView = primaryTv
        hero.addView(primaryTv)

        val logoImg = ImageView(activity).apply {
            layoutParams = LinearLayout.LayoutParams(
                dpInt(activity, 224f),
                dpInt(activity, 34f),
            )
            scaleType = ImageView.ScaleType.FIT_CENTER
            adjustViewBounds = true
            visibility = View.GONE
        }
        heroLogoImage = logoImg
        hero.addView(logoImg)

        val secondaryTv = TextView(activity).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
            includeFontPadding = false
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            gravity = Gravity.CENTER
            visibility = View.GONE
        }
        heroSecondaryView = secondaryTv
        hero.addView(secondaryTv)

        val deviceTv = TextView(activity).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
            typeface = Typeface.create("sans-serif", Typeface.NORMAL)
            gravity = Gravity.CENTER
            visibility = View.GONE
        }
        heroDeviceView = deviceTv
        hero.addView(deviceTv)

        val subStatusRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                topMargin = dpInt(activity, 10f)
            }
        }
        val spinner = ProgressBar(activity, null, android.R.attr.progressBarStyleSmall).apply {
            layoutParams = LinearLayout.LayoutParams(dpInt(activity, 18f), dpInt(activity, 18f)).apply {
                marginEnd = dpInt(activity, 8f)
            }
            isIndeterminate = true
            visibility = View.GONE
        }
        heroCheckingSpinner = spinner
        subStatusRow.addView(spinner)

        val subStatusTv = TextView(activity).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
            gravity = Gravity.CENTER
            visibility = View.GONE
        }
        heroSubStatusView = subStatusTv
        subStatusRow.addView(subStatusTv)
        hero.addView(subStatusRow)

        val bottomSpacer = View(activity).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1.1f)
            visibility = View.GONE
        }
        heroBottomSpacer = bottomSpacer
        contentCol.addView(bottomSpacer)

        // Content Card
        val cWrapper = FrameLayout(activity).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
            clipChildren = true
            clipToPadding = false
        }
        cardWrapper = cWrapper
        contentCol.addView(cWrapper)

        val card = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
            )
            setPadding(dpInt(activity, 20f), dpInt(activity, 20f), dpInt(activity, 20f), dpInt(activity, 20f))
        }
        cardContainer = card
        cWrapper.addView(card)

        // Card Header Row (iOS 26 Liquid Glass Squircle Badge + Title/Subtitle)
        val headerRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
        }
        cardHeaderRow = headerRow
        card.addView(headerRow)

        val badge = ImageView(activity).apply {
            layoutParams = LinearLayout.LayoutParams(dpInt(activity, 56f), dpInt(activity, 56f)).apply {
                marginEnd = dpInt(activity, 14f)
            }
            scaleType = ImageView.ScaleType.FIT_XY
            visibility = View.GONE
        }
        cardBadgeView = badge
        headerRow.addView(badge)

        val headerCol = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        cardHeaderTextCol = headerCol
        headerRow.addView(headerCol)

        val cTitle = TextView(activity).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        }
        cardTitleView = cTitle
        headerCol.addView(cTitle)

        val cSub = TextView(activity).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                topMargin = dpInt(activity, 4f)
            }
            setLineSpacing(dp(activity, 2.5f), 1f)
        }
        cardSubtitleView = cSub
        headerCol.addView(cSub)

        // Progress section
        val progSec = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                topMargin = dpInt(activity, 16f)
            }
            visibility = View.GONE
            setOnClickListener { triggerNativeProgressClick() }
        }
        progressSection = progSec
        card.addView(progSec)

        val progRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
        }
        progSec.addView(progRow)

        val progStatus = TextView(activity).apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        }
        progressStatusView = progStatus
        progRow.addView(progStatus)

        val progPct = TextView(activity).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        }
        progressPercentView = progPct
        progRow.addView(progPct)

        val track = FrameLayout(activity).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dpInt(activity, 8f),
            ).apply {
                topMargin = dpInt(activity, 10f)
            }
        }
        progressTrack = track
        progSec.addView(track)

        val fill = View(activity).apply {
            layoutParams = FrameLayout.LayoutParams(0, FrameLayout.LayoutParams.MATCH_PARENT)
        }
        progressFill = fill
        track.addView(fill)

        val indBar = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dpInt(activity, 12f),
            ).apply {
                topMargin = dpInt(activity, 6f)
            }
            isIndeterminate = true
            visibility = View.GONE
        }
        progressIndeterminateBar = indBar
        progSec.addView(indBar)

        // Changelog section (NO ugly circular collapse button!)
        val div = View(activity).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                max(1, dpInt(activity, 0.7f)),
            ).apply {
                topMargin = dpInt(activity, 16f)
                bottomMargin = dpInt(activity, 14f)
            }
            visibility = View.GONE
        }
        changelogDivider = div
        card.addView(div)

        val clTitle = TextView(activity).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            visibility = View.GONE
        }
        changelogHeaderTitle = clTitle
        card.addView(clTitle)

        val clBody = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                topMargin = dpInt(activity, 10f)
            }
            visibility = View.GONE
        }
        changelogBodyContainer = clBody
        card.addView(clBody)

        // Authentic iOS 26 blue "Learn more..." / "了解更多..." inline link
        val learnMore = TextView(activity).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                topMargin = dpInt(activity, 10f)
            }
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f)
            typeface = Typeface.create("sans-serif", Typeface.NORMAL)
            visibility = View.GONE
            setOnClickListener {
                userToggledChangelog = true
                changelogExpanded = !changelogExpanded
                updateChangelogExpansionUi()
            }
        }
        iosLearnMoreLink = learnMore
        card.addView(learnMore)

        // Divider above inline buttons (used by iOS 26 card)
        val actDiv = View(activity).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                max(1, dpInt(activity, 0.7f)),
            ).apply {
                topMargin = dpInt(activity, 16f)
                bottomMargin = dpInt(activity, 16f)
            }
            visibility = View.GONE
        }
        cardActionsDivider = actDiv
        card.addView(actDiv)

        // Card inline primary button (ColorOS idle button & iOS 26 "Update Now" pill inside card!)
        val inlineBtn = TextView(activity).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dpInt(activity, 48f),
            )
            gravity = Gravity.CENTER
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            visibility = View.GONE
        }
        cardInlineButton = inlineBtn
        card.addView(inlineBtn)

        // Card inline secondary button (iOS 26 borderless blue "Update Tonight" text button inside card!)
        val inlineSecBtn = TextView(activity).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dpInt(activity, 44f),
            ).apply {
                topMargin = dpInt(activity, 8f)
            }
            gravity = Gravity.CENTER
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            visibility = View.GONE
        }
        cardInlineSecondaryButton = inlineSecBtn
        card.addView(inlineSecBtn)

        // Muted footer caption below iOS 26 card
        val footerCap = TextView(activity).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                marginStart = dpInt(activity, 24f)
                marginEnd = dpInt(activity, 24f)
                topMargin = dpInt(activity, 2f)
                bottomMargin = dpInt(activity, 16f)
            }
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setLineSpacing(dp(activity, 2.5f), 1f)
            visibility = View.GONE
        }
        iosFooterCaption = footerCap
        contentCol.addView(footerCap)

        // 3. Bottom Floating Action Bar (used by ColorOS active, OneUI, and iOS idle)
        val bBar = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
            setPadding(dpInt(activity, 24f), dpInt(activity, 10f), dpInt(activity, 24f), dpInt(activity, 18f))
        }
        bottomBar = bBar
        mainColumn.addView(bBar)

        val primaryBtn = TextView(activity).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dpInt(activity, 50f),
            )
            gravity = Gravity.CENTER
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            visibility = View.GONE
        }
        primaryCtaButton = primaryBtn
        bBar.addView(primaryBtn)

        val secondaryBtn = TextView(activity).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dpInt(activity, 44f),
            ).apply {
                topMargin = dpInt(activity, 10f)
            }
            gravity = Gravity.CENTER
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
            visibility = View.GONE
        }
        secondaryCtaButton = secondaryBtn
        bBar.addView(secondaryBtn)
    }

    private fun createTopBarIconButton(activity: Activity, isBack: Boolean): FrameLayout {
        val size = dpInt(activity, 40f)
        val frame = FrameLayout(activity).apply {
            layoutParams = LinearLayout.LayoutParams(size, size)
            isClickable = !isBack
            isFocusable = !isBack
        }
        val icon = ImageView(activity).apply {
            layoutParams = FrameLayout.LayoutParams(dpInt(activity, 22f), dpInt(activity, 22f), Gravity.CENTER)
            scaleType = ImageView.ScaleType.FIT_CENTER
            setImageDrawable(createVectorGlyphDrawable(activity, isBack))
        }
        frame.addView(icon)
        return frame
    }

    private fun applyInsets() {
        val activity = activityRef.get() ?: return
        topBar?.setPadding(
            dpInt(activity, 14f),
            lastStatusBarInset + dpInt(activity, 8f),
            dpInt(activity, 14f),
            dpInt(activity, 8f),
        )
        val extraBottom = dpInt(activity, 18f + settings.buttonBottomOffset.toFloat())
        bottomBar?.setPadding(
            dpInt(activity, 24f),
            dpInt(activity, 10f),
            dpInt(activity, 24f),
            max(dpInt(activity, 8f), lastNavBarInset + extraBottom),
        )
    }

    private fun applyThemeAndStaticStyle() {
        val activity = activityRef.get() ?: return
        val dark = isDarkEffective(activity)
        val isIos = settings.style == SYSTEM_UPDATE_UI_STYLE_IOS
        updateSystemBarAppearance(activity)
        applyInsets()

        val palette = resolvePalette(settings.style, dark)

        // 1. Background
        bgAmbientView?.configure(
            style = settings.style,
            isDark = dark,
            backgroundMode = settings.backgroundMode,
            pureColor = settings.backgroundPureColor,
            ambientGlowEnabled = settings.ambientGlowEnabled,
            primaryColor = settings.ambientPrimaryColor,
            secondaryColor = settings.ambientSecondaryColor,
            intensity = settings.ambientGlowIntensity / 100f,
        )
        if (settings.backgroundMode == UPDATER_BG_MODE_CUSTOM_IMAGE) {
            loadCustomBackgroundAsync(activity, dark)
        } else {
            bgImageView?.visibility = View.GONE
            bgImageView?.setImageBitmap(null)
        }
        bgDimView?.apply {
            val dimAlpha = (settings.backgroundDim.coerceIn(0, 80) * 255 / 100)
            if (dimAlpha > 0) {
                visibility = View.VISIBLE
                setBackgroundColor(Color.argb(dimAlpha, 0, 0, 0))
            } else {
                visibility = View.GONE
            }
        }

        // 2. Top bar
        val effectiveTopBtnStyle = if (settings.topBarButtonStyle == UPDATER_TOPBAR_BTN_DEFAULT) {
            when (settings.style) {
                SYSTEM_UPDATE_UI_STYLE_COLOROS -> UPDATER_TOPBAR_BTN_GLASS_CIRCLE
                else -> UPDATER_TOPBAR_BTN_MINIMAL
            }
        } else {
            settings.topBarButtonStyle
        }
        val iconTint = when {
            isIos && effectiveTopBtnStyle == UPDATER_TOPBAR_BTN_MINIMAL -> palette.accent
            else -> palette.onBackground
        }
        listOf(backButton to backIconView, moreButton to moreIconView).forEach { (btn, icon) ->
            if (btn != null && icon != null) {
                if (effectiveTopBtnStyle == UPDATER_TOPBAR_BTN_GLASS_CIRCLE) {
                    btn.background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(if (dark || isColorOsCosmicDark(dark)) Color.argb(56, 255, 255, 255) else Color.argb(32, 0, 0, 0))
                        setStroke(max(1, dpInt(activity, 0.8f)), Color.argb(55, 255, 255, 255))
                    }
                } else {
                    btn.background = null
                }
                icon.setImageDrawable(createVectorGlyphDrawable(activity, btn === backButton))
                icon.colorFilter = PorterDuffColorFilter(iconTint, PorterDuff.Mode.SRC_IN)
            }
        }

        backLabelView?.apply {
            val showIosBackText = isIos && effectiveTopBtnStyle == UPDATER_TOPBAR_BTN_MINIMAL
            visibility = if (showIosBackText) View.VISIBLE else View.GONE
            text = localizedText(activity, "返回", "Back")
            setTextColor(palette.accent)
        }

        topTitleView?.apply {
            setTextColor(palette.onBackground)
            val baseSp = if (isIos) 17.5f else 19f
            setTextSize(TypedValue.COMPLEX_UNIT_SP, baseSp * scaleFactor(settings.topBarTitleScale))
            gravity = if (isIos) Gravity.CENTER else (Gravity.START or Gravity.CENTER_VERTICAL)
        }

        // 3. Hero styling
        val heroGravity = when (settings.logoAlignment) {
            0 -> Gravity.START
            2 -> Gravity.END
            else -> Gravity.CENTER_HORIZONTAL
        }
        heroContainer?.gravity = heroGravity

        val heroTextColor = when (settings.heroTextColorMode) {
            1 -> Color.WHITE
            2 -> Color.parseColor("#FF141418")
            else -> palette.heroPrimary
        }
        val heroSecondaryColor = when (settings.heroTextColorMode) {
            1 -> Color.argb(225, 255, 255, 255)
            2 -> Color.argb(200, 20, 20, 24)
            else -> palette.heroSecondary
        }

        val textScale = scaleFactor(settings.heroTextScale)
        val logoScale = scaleFactor(settings.logoScale)
        heroPrimaryView?.apply {
            setTextColor(heroTextColor)
            val baseSp = when (settings.style) {
                SYSTEM_UPDATE_UI_STYLE_COLOROS -> 84f
                SYSTEM_UPDATE_UI_STYLE_ONEUI -> 40f
                else -> 32f
            }
            setTextSize(TypedValue.COMPLEX_UNIT_SP, baseSp * textScale)
            letterSpacing = if (settings.style == SYSTEM_UPDATE_UI_STYLE_COLOROS) -0.04f else -0.02f
            translationX = dp(activity, settings.logoX.toFloat())
            translationY = dp(activity, settings.logoY.toFloat())
            gravity = heroGravity
        }
        heroLogoImage?.apply {
            val baseWidthDp = when (settings.style) {
                SYSTEM_UPDATE_UI_STYLE_COLOROS -> 182f
                SYSTEM_UPDATE_UI_STYLE_ONEUI -> 244f
                else -> 212f
            }
            val targetW = dpInt(activity, (baseWidthDp * logoScale).coerceIn(96f, 340f))
            val targetH = (targetW / HyperOsUpdaterLogo.ASPECT_RATIO).roundToInt().coerceAtLeast(dpInt(activity, 24f))
            layoutParams = LinearLayout.LayoutParams(targetW, targetH).apply {
                if (settings.style == SYSTEM_UPDATE_UI_STYLE_COLOROS) {
                    topMargin = dpInt(activity, (-2f + settings.heroLineSpacing).coerceAtLeast(-20f))
                }
            }
            translationX = dp(activity, settings.logoX.toFloat())
            translationY = dp(activity, settings.logoY.toFloat())
        }
        heroSecondaryView?.apply {
            setTextColor(heroSecondaryColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, (if (isIos) 16f else 18f) * textScale)
            (layoutParams as? LinearLayout.LayoutParams)?.topMargin = dpInt(activity, 8f + settings.heroLineSpacing)
            translationX = dp(activity, settings.logoX.toFloat())
            translationY = dp(activity, settings.logoY.toFloat())
            gravity = heroGravity
        }
        heroDeviceView?.apply {
            setTextColor(Color.argb(195, Color.red(heroSecondaryColor), Color.green(heroSecondaryColor), Color.blue(heroSecondaryColor)))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f * textScale)
            (layoutParams as? LinearLayout.LayoutParams)?.topMargin = dpInt(activity, 6f + settings.heroLineSpacing * 0.4f)
            translationX = dp(activity, settings.logoX.toFloat())
            translationY = dp(activity, settings.logoY.toFloat())
            gravity = heroGravity
        }
        heroSubStatusView?.apply {
            setTextColor(heroSecondaryColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f * textScale)
        }
        if (settings.logoSource == UPDATER_LOGO_SOURCE_CUSTOM_IMAGE) {
            loadCustomLogoAsync(activity, dark)
        }

        // 4. Card styling
        cardWrapper?.apply {
            val marginH = dpInt(activity, settings.cardHorizontalMargin.toFloat())
            val lp = (layoutParams as? LinearLayout.LayoutParams)
                ?: LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            lp.marginStart = marginH
            lp.marginEnd = marginH
            lp.topMargin = if (isIos) dpInt(activity, 10f) else 0
            lp.bottomMargin = dpInt(activity, if (settings.compactLayout) 8f else 14f)
            layoutParams = lp
            applyCardSurface(activity, this, palette, dark)
        }

        cardTitleView?.apply {
            setTextColor(palette.cardPrimaryText)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, if (isIos) 20f else 19f)
        }
        cardSubtitleView?.apply {
            setTextColor(palette.cardSecondaryText)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, if (isIos) 15f else 13.5f)
        }
        changelogDivider?.setBackgroundColor(palette.divider)
        changelogHeaderTitle?.setTextColor(palette.cardPrimaryText)
        cardActionsDivider?.setBackgroundColor(palette.divider)
        iosLearnMoreLink?.setTextColor(palette.accent)
        iosFooterCaption?.setTextColor(palette.cardMutedText)

        progressStatusView?.setTextColor(palette.cardPrimaryText)
        progressPercentView?.setTextColor(palette.accent)
        progressTrack?.apply {
            val h = dpInt(activity, settings.progressBarHeight.toFloat())
            (layoutParams as? LinearLayout.LayoutParams)?.height = h
            background = GradientDrawable().apply {
                cornerRadius = h / 2f
                setColor(palette.progressTrack)
            }
        }
        progressFill?.background = GradientDrawable().apply {
            cornerRadius = dp(activity, settings.progressBarHeight / 2f)
            setColor(palette.accent)
        }
    }

    private fun applyCardSurface(
        activity: Activity,
        target: View,
        palette: UpdaterPalette,
        dark: Boolean,
    ) {
        val radiusPx = dp(activity, settings.cardCornerRadius.toFloat())
        val baseColor = if (settings.cardColor != 0) settings.cardColor else palette.cardSurface
        // iOS 26 card is opaque white/dark-surface by default unless user lowers opacity or picks glass
        val effectiveOpacity = if (settings.style == SYSTEM_UPDATE_UI_STYLE_IOS && settings.cardMaterial == UPDATER_MATERIAL_SOLID) {
            settings.cardOpacity.coerceIn(70, 100)
        } else {
            settings.cardOpacity.coerceIn(0, 100)
        }
        val alpha = (effectiveOpacity * 255 / 100)
        val strokeColor = if (settings.cardHighlight) palette.cardStroke else Color.TRANSPARENT

        HyperOsBackdropMaterial.clear(target)

        target.background = GradientDrawable().apply {
            cornerRadius = radiusPx
            setColor(Color.argb(alpha, Color.red(baseColor), Color.green(baseColor), Color.blue(baseColor)))
            if (strokeColor != Color.TRANSPARENT) {
                setStroke(max(1, dpInt(activity, 0.8f)), strokeColor)
            }
        }
        target.clipToOutline = true
        target.outlineProvider = android.view.ViewOutlineProvider.BACKGROUND

        when (settings.cardMaterial) {
            UPDATER_MATERIAL_ADVANCED -> {
                if (settings.style != SYSTEM_UPDATE_UI_STYLE_IOS || settings.cardColor != 0) {
                    runCatching {
                        HyperOsBackdropMaterial.apply(
                            view = target,
                            opacity = settings.cardOpacity.coerceIn(10, 96),
                            blurRadius = settings.cardBlurRadius.coerceIn(0, 120),
                            color = baseColor,
                            showHighlight = settings.cardHighlight,
                        )
                    }
                }
            }
            UPDATER_MATERIAL_SOFT_GLASS -> {
                applySoftGlassToView(target, settings.resolveGlass(), dark)
            }
        }
    }

    private fun applyActionButtonStyle(
        activity: Activity,
        button: TextView,
        palette: UpdaterPalette,
        isPrimary: Boolean,
        isOneUiIdle: Boolean = false,
        insideCard: Boolean = false,
    ) {
        val dark = isDarkEffective(activity)
        val radiusPx = dp(activity, settings.buttonCornerRadius.toFloat())
        val baseHeight = if (isPrimary) 50f else 44f
        val heightPx = dpInt(activity, (baseHeight * scaleFactor(settings.buttonHeightScale)).coerceIn(34f, 76f))
        val textSp = (if (isPrimary) 16f else 15f) * scaleFactor(settings.buttonTextScale)
        button.setTextSize(TypedValue.COMPLEX_UNIT_SP, textSp)

        val widthFraction = (1f + settings.buttonWidthScale / 100f).coerceIn(0.45f, 1f)
        val parentWidth = (overlayRoot?.width ?: activity.resources.displayMetrics.widthPixels) - dpInt(activity, 48f)
        val targetWidth = when {
            insideCard -> LinearLayout.LayoutParams.MATCH_PARENT
            isOneUiIdle && settings.buttonWidthScale == 0 -> dpInt(activity, 248f)
            widthFraction < 0.99f -> (parentWidth * widthFraction).roundToInt()
            else -> LinearLayout.LayoutParams.MATCH_PARENT
        }
        val lp = (button.layoutParams as? LinearLayout.LayoutParams)
            ?: LinearLayout.LayoutParams(targetWidth, heightPx)
        lp.width = targetWidth
        lp.height = heightPx
        lp.gravity = Gravity.CENTER_HORIZONTAL
        button.layoutParams = lp

        HyperOsBackdropMaterial.clear(button)

        val fillColor = when {
            isPrimary && isOneUiIdle && settings.accentColor == 0 -> palette.oneUiIdleButtonBg
            isPrimary -> palette.accent
            else -> palette.secondaryButtonBg
        }
        val textColor = when {
            isPrimary && isOneUiIdle && settings.accentColor == 0 -> palette.oneUiIdleButtonText
            isPrimary -> palette.onAccent
            else -> palette.secondaryButtonText
        }
        button.setTextColor(textColor)

        val drawable = if (isPrimary && settings.style == SYSTEM_UPDATE_UI_STYLE_COLOROS && !isOneUiIdle && settings.buttonMaterial == UPDATER_BUTTON_MATERIAL_DEFAULT) {
            GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(lightenColor(fillColor, 0.14f), fillColor, darkenColor(fillColor, 0.08f)),
            ).apply {
                cornerRadius = radiusPx
                setStroke(max(1, dpInt(activity, 0.7f)), Color.argb(65, 255, 255, 255))
            }
        } else {
            GradientDrawable().apply {
                cornerRadius = radiusPx
                val effectiveAlpha = if (settings.buttonMaterial == UPDATER_BUTTON_MATERIAL_DEFAULT) Color.alpha(fillColor) else 190
                setColor(Color.argb(effectiveAlpha, Color.red(fillColor), Color.green(fillColor), Color.blue(fillColor)))
                if (!isPrimary || settings.buttonMaterial != UPDATER_BUTTON_MATERIAL_DEFAULT) {
                    setStroke(max(1, dpInt(activity, 0.8f)), palette.cardStroke)
                }
            }
        }
        button.background = drawable
        button.clipToOutline = true
        button.outlineProvider = android.view.ViewOutlineProvider.BACKGROUND

        when (settings.buttonMaterial) {
            UPDATER_BUTTON_MATERIAL_ADVANCED -> {
                runCatching {
                    HyperOsBackdropMaterial.apply(
                        view = button,
                        opacity = if (isPrimary) 72 else 40,
                        blurRadius = 36,
                        color = fillColor,
                        showHighlight = true,
                    )
                }
            }
            UPDATER_BUTTON_MATERIAL_SOFT_GLASS -> {
                applySoftGlassToView(button, settings.resolveGlass(), dark)
            }
        }
    }

    private fun applySoftGlassToView(view: View, glass: SoftGlassSettings, dark: Boolean) {
        runCatching {
            val baseRecipe = defaultSoftGlassRecipe(dark)
            val tuned = tuneSoftGlass(baseRecipe, glass.copy(enabled = true), standaloneBackground = true)
            View::class.java.getMethod("setMiGlass", FloatArray::class.java).invoke(view, tuned)
            View::class.java.getMethod("setMiViewMaterialType", Int::class.javaPrimitiveType).invoke(view, 1)
            if (view.width > 0 && view.height > 0) {
                runCatching {
                    View::class.java.getMethod(
                        "setMiGlassSdfMaxSize",
                        Float::class.javaPrimitiveType,
                        Float::class.javaPrimitiveType,
                    ).invoke(view, view.width.toFloat(), view.height.toFloat())
                }
            }
        }
    }

    private fun syncFromNative() {
        val activity = activityRef.get() ?: return
        if (activity.isFinishing || activity.isDestroyed || overlayRoot == null) return

        val snap = readNativeSnapshot(activity)
        val dark = isDarkEffective(activity)
        val palette = resolvePalette(settings.style, dark)
        val isIos = settings.style == SYSTEM_UPDATE_UI_STYLE_IOS
        val isOneUi = settings.style == SYSTEM_UPDATE_UI_STYLE_ONEUI

        // Top bar title
        val defaultTitle = when {
            isIos && snap.state in setOf(
                UpdaterUiState.UPDATE_AVAILABLE,
                UpdaterUiState.DOWNLOADING,
                UpdaterUiState.PAUSED,
                UpdaterUiState.INSTALLING,
                UpdaterUiState.READY_TO_REBOOT,
            ) -> localizedText(activity, "可用更新", "Available Update")
            else -> localizedText(activity, "软件更新", "Software Update")
        }
        topTitleView?.text = settings.topBarTitle.ifBlank { defaultTitle }
        val showTitle = settings.showTopBarTitle && (
            !isOneUi || snap.state != UpdaterUiState.UP_TO_DATE || settings.topBarTitle.isNotBlank()
            )
        topTitleView?.visibility = if (showTitle) View.VISIBLE else View.INVISIBLE
        moreButton?.visibility = if (snap.hasOverflowMenu) View.VISIBLE else View.INVISIBLE

        renderHero(activity, snap, dark)
        renderStateContent(activity, snap, palette, dark)
    }

    private fun renderHero(activity: Activity, snap: NativeSnapshot, dark: Boolean) {
        val isOneUi = settings.style == SYSTEM_UPDATE_UI_STYLE_ONEUI
        val isColorOs = settings.style == SYSTEM_UPDATE_UI_STYLE_COLOROS
        val isIos = settings.style == SYSTEM_UPDATE_UI_STYLE_IOS
        val isIdle = snap.state == UpdaterUiState.UP_TO_DATE || snap.state == UpdaterUiState.CHECKING
        val isIosCardFocus = isIos && !isIdle && snap.state != UpdaterUiState.ERROR

        // Authentic iOS 26 Update Available/Downloading/Ready screen puts everything inside the card (no hero above!)
        heroContainer?.visibility = if (isIosCardFocus) View.GONE else View.VISIBLE
        if (isIosCardFocus) {
            heroTopSpacer?.visibility = View.GONE
            heroBottomSpacer?.visibility = View.GONE
            return
        }

        val centerHeroVertically = (isOneUi || isIos) && isIdle
        heroTopSpacer?.visibility = if (centerHeroVertically) View.VISIBLE else View.GONE
        heroBottomSpacer?.visibility = if (centerHeroVertically || (isColorOs && (isIdle || snap.state == UpdaterUiState.ERROR))) View.VISIBLE else View.GONE

        val compactFactor = if (settings.compactLayout) 0.72f else 1f
        val dynamicTop = when {
            centerHeroVertically -> 0f
            isColorOs && isIdle -> 42f * compactFactor
            isColorOs -> 18f * compactFactor
            isOneUi -> 24f * compactFactor
            else -> 28f * compactFactor
        }
        heroContainer?.setPadding(
            dpInt(activity, 24f),
            max(dpInt(activity, 4f), dpInt(activity, dynamicTop + settings.heroTopSpacing)),
            dpInt(activity, 24f),
            dpInt(activity, if (isIdle) 16f else 12f),
        )

        val majorVer = extractMajorVersion(snap.versionCode.ifBlank { snap.rawVersionLine })
        val displayDevice = settings.customDeviceName.ifBlank { resolveDeviceDisplayName() }
        val darkLogoSurface = dark || isColorOsCosmicDark(dark)
        val hyperOsLogo = HyperOsUpdaterLogo.createDrawable(
            darkSurface = darkLogoSurface,
            colorMode = settings.logoColorMode,
        )

        when (settings.logoSource) {
            UPDATER_LOGO_SOURCE_HIDDEN -> {
                heroPrimaryView?.visibility = View.GONE
                heroLogoImage?.visibility = View.GONE
                heroSecondaryView?.visibility = View.GONE
            }
            UPDATER_LOGO_SOURCE_SYSTEM -> {
                heroPrimaryView?.visibility = View.GONE
                heroLogoImage?.apply {
                    setImageDrawable(snap.systemLogoDrawable ?: hyperOsLogo)
                    colorFilter = when (settings.logoColorMode) {
                        1 -> PorterDuffColorFilter(Color.WHITE, PorterDuff.Mode.SRC_IN)
                        2 -> PorterDuffColorFilter(Color.parseColor("#FF141418"), PorterDuff.Mode.SRC_IN)
                        else -> null
                    }
                    visibility = View.VISIBLE
                }
                heroSecondaryView?.apply {
                    val sec = settings.heroSecondaryText
                    text = sec
                    visibility = if (sec.isNotBlank()) View.VISIBLE else View.GONE
                }
            }
            UPDATER_LOGO_SOURCE_CUSTOM_IMAGE -> {
                heroPrimaryView?.apply {
                    val pri = settings.heroPrimaryText
                    text = pri
                    visibility = if (pri.isNotBlank()) View.VISIBLE else View.GONE
                }
                heroLogoImage?.apply {
                    if (loadedLogoDrawable != null) {
                        setImageDrawable(loadedLogoDrawable)
                        colorFilter = when (settings.logoColorMode) {
                            1 -> PorterDuffColorFilter(Color.WHITE, PorterDuff.Mode.SRC_IN)
                            2 -> PorterDuffColorFilter(Color.parseColor("#FF141418"), PorterDuff.Mode.SRC_IN)
                            else -> null
                        }
                        visibility = View.VISIBLE
                    } else {
                        visibility = View.GONE
                    }
                }
                heroSecondaryView?.apply {
                    val sec = settings.heroSecondaryText
                    text = sec
                    visibility = if (sec.isNotBlank()) View.VISIBLE else View.GONE
                }
            }
            UPDATER_LOGO_SOURCE_CUSTOM_TEXT -> {
                heroLogoImage?.visibility = View.GONE
                heroPrimaryView?.apply {
                    text = settings.heroPrimaryText.ifBlank { "HyperOS ${majorVer.ifBlank { "4" }}" }
                    visibility = View.VISIBLE
                }
                heroSecondaryView?.apply {
                    val sec = settings.heroSecondaryText
                    text = sec
                    visibility = if (sec.isNotBlank()) View.VISIBLE else View.GONE
                }
            }
            else -> {
                // Style preset default — ALWAYS Xiaomi HyperOS (NEVER iOS / ColorOS / OneUI text!)
                when (settings.style) {
                    SYSTEM_UPDATE_UI_STYLE_COLOROS -> {
                        // Big version numeral + official Xiaomi HyperOS vector logo + device model
                        heroPrimaryView?.apply {
                            text = settings.heroPrimaryText.ifBlank { majorVer.ifBlank { "4" } }
                            visibility = View.VISIBLE
                        }
                        if (settings.heroSecondaryText.isNotBlank()) {
                            heroLogoImage?.visibility = View.GONE
                            heroSecondaryView?.apply {
                                text = settings.heroSecondaryText
                                visibility = View.VISIBLE
                            }
                        } else {
                            heroLogoImage?.apply {
                                setImageDrawable(hyperOsLogo)
                                colorFilter = null
                                visibility = View.VISIBLE
                            }
                            heroSecondaryView?.visibility = View.GONE
                        }
                    }
                    else -> {
                        // OneUI & iOS idle: Official Xiaomi HyperOS vector logo (auto Light/Dark!)
                        if (settings.heroPrimaryText.isNotBlank()) {
                            heroLogoImage?.visibility = View.GONE
                            heroPrimaryView?.apply {
                                text = settings.heroPrimaryText
                                visibility = View.VISIBLE
                            }
                        } else {
                            heroPrimaryView?.visibility = View.GONE
                            heroLogoImage?.apply {
                                setImageDrawable(hyperOsLogo)
                                colorFilter = null
                                visibility = View.VISIBLE
                            }
                        }
                        val defaultSec = if (isIdle) {
                            settings.customVersionText.ifBlank { snap.versionCode.ifBlank { snap.rawVersionLine } }
                        } else ""
                        val sec = settings.heroSecondaryText.ifBlank { defaultSec }
                        heroSecondaryView?.apply {
                            text = sec
                            visibility = if (sec.isNotBlank()) View.VISIBLE else View.GONE
                        }
                    }
                }
            }
        }

        // Device name line
        val showDevice = settings.deviceNameVisible && displayDevice.isNotBlank() && (
            isColorOs || settings.customDeviceName.isNotBlank()
            )
        heroDeviceView?.apply {
            text = displayDevice
            visibility = if (showDevice) View.VISIBLE else View.GONE
        }

        // Checking spinner & clean idle sub-status (OneUI & iOS)
        val showSpinner = snap.state == UpdaterUiState.CHECKING && (isIos || isOneUi)
        heroCheckingSpinner?.visibility = if (showSpinner) View.VISIBLE else View.GONE
        val heroSubText = when {
            snap.state == UpdaterUiState.CHECKING && (isIos || isOneUi) ->
                localizedText(activity, "正在检查更新…", "Checking for Update…")
            snap.state == UpdaterUiState.UP_TO_DATE && isIos ->
                localizedText(activity, "已是最新版本", "HyperOS is up to date")
            else -> ""
        }
        heroSubStatusView?.apply {
            text = heroSubText
            visibility = if (heroSubText.isNotBlank()) View.VISIBLE else View.GONE
        }
    }

    private fun renderStateContent(
        activity: Activity,
        snap: NativeSnapshot,
        palette: UpdaterPalette,
        dark: Boolean,
    ) {
        val isColorOs = settings.style == SYSTEM_UPDATE_UI_STYLE_COLOROS
        val isIos = settings.style == SYSTEM_UPDATE_UI_STYLE_IOS
        val isOneUi = settings.style == SYSTEM_UPDATE_UI_STYLE_ONEUI
        val displayVersion = settings.customVersionText.ifBlank { snap.rawVersionLine.ifBlank { snap.versionCode } }
        val majorVer = extractMajorVersion(snap.versionCode.ifBlank { snap.rawVersionLine }).ifBlank { "4" }
        val hasChangelog = snap.changelog.isNotEmpty()

        // STRICT RULE: OneUI & iOS NEVER display the ColorOS "已是最新版本" card in UP_TO_DATE or CHECKING!
        val showCard = when {
            (isOneUi || isIos) && (snap.state == UpdaterUiState.UP_TO_DATE || snap.state == UpdaterUiState.CHECKING) -> false
            else -> true
        }
        cardWrapper?.visibility = if (showCard) View.VISIBLE else View.GONE

        // Should changelog be displayed inside the card?
        val showChangelog = showCard && hasChangelog && (
            snap.state != UpdaterUiState.UP_TO_DATE || (isColorOs && settings.showChangelogWhenUpToDate)
            )

        // iOS 26 Liquid Glass Squircle Icon inside update card
        val showIosBadge = isIos && showCard && snap.state in setOf(
            UpdaterUiState.UPDATE_AVAILABLE,
            UpdaterUiState.DOWNLOADING,
            UpdaterUiState.PAUSED,
            UpdaterUiState.INSTALLING,
            UpdaterUiState.READY_TO_REBOOT,
        )
        cardBadgeView?.apply {
            visibility = if (showIosBadge) View.VISIBLE else View.GONE
            if (showIosBadge) {
                setImageDrawable(createLiquidGlassSquircleBadge(activity, majorVer, palette.accent))
            }
        }

        // Card title & subtitle
        when (snap.state) {
            UpdaterUiState.CHECKING -> {
                cardTitleView?.text = localizedText(activity, "正在检查更新", "Checking for updates")
                cardSubtitleView?.text = displayVersion.ifBlank { localizedText(activity, "请稍候…", "Please wait…") }
            }
            UpdaterUiState.UP_TO_DATE -> {
                cardTitleView?.text = localizedText(activity, "已是最新版本", "Up to date")
                cardSubtitleView?.text = displayVersion
            }
            UpdaterUiState.UPDATE_AVAILABLE -> {
                if (isIos) {
                    cardTitleView?.text = settings.heroPrimaryText.ifBlank { "HyperOS $majorVer" }
                    cardSubtitleView?.text = snap.packageSize.ifBlank { displayVersion }
                } else {
                    cardTitleView?.text = if (isColorOs) {
                        localizedText(activity, "软件版本", "Software version")
                    } else {
                        localizedText(activity, "有可用的软件更新", "Software update available")
                    }
                    cardSubtitleView?.text = displayVersion
                }
            }
            UpdaterUiState.DOWNLOADING -> {
                cardTitleView?.text = if (isIos) {
                    settings.heroPrimaryText.ifBlank { "HyperOS $majorVer" }
                } else {
                    localizedText(activity, "正在下载更新", "Downloading update")
                }
                cardSubtitleView?.text = if (isIos) snap.packageSize.ifBlank { displayVersion } else displayVersion
            }
            UpdaterUiState.PAUSED -> {
                cardTitleView?.text = localizedText(activity, "下载已暂停", "Download paused")
                cardSubtitleView?.text = displayVersion
            }
            UpdaterUiState.INSTALLING -> {
                cardTitleView?.text = snap.progressLabel.ifBlank { localizedText(activity, "正在准备更新", "Preparing update") }
                cardSubtitleView?.text = displayVersion
            }
            UpdaterUiState.READY_TO_REBOOT -> {
                cardTitleView?.text = if (isIos) {
                    settings.heroPrimaryText.ifBlank { "HyperOS $majorVer" }
                } else {
                    localizedText(activity, "更新已准备就绪", "Ready to install")
                }
                cardSubtitleView?.text = if (isIos) {
                    localizedText(activity, "已下载，准备安装", "Downloaded, ready to install")
                } else displayVersion
            }
            UpdaterUiState.ERROR -> {
                cardTitleView?.text = localizedText(activity, "无法检查更新", "Unable to check for update")
                cardSubtitleView?.text = snap.errorText.ifBlank {
                    localizedText(activity, "请检查网络连接后重试", "Please check your network connection")
                }
            }
        }
        cardSubtitleView?.visibility = if (cardSubtitleView?.text.isNullOrBlank()) View.GONE else View.VISIBLE

        // Progress section
        val showProgress = showCard && snap.state in setOf(
            UpdaterUiState.CHECKING,
            UpdaterUiState.DOWNLOADING,
            UpdaterUiState.PAUSED,
            UpdaterUiState.INSTALLING,
        )
        progressSection?.visibility = if (showProgress) View.VISIBLE else View.GONE
        if (showProgress) {
            val isIndeterminate = snap.state == UpdaterUiState.CHECKING || snap.progressIndeterminate
            progressStatusView?.text = when (snap.state) {
                UpdaterUiState.CHECKING -> localizedText(activity, "正在连接服务器…", "Connecting…")
                else -> snap.progressLabel.ifBlank {
                    when (snap.state) {
                        UpdaterUiState.DOWNLOADING -> localizedText(activity, "正在下载…", "Downloading…")
                        UpdaterUiState.PAUSED -> localizedText(activity, "已暂停（点击继续）", "Paused (tap to resume)")
                        else -> localizedText(activity, "正在处理…", "Processing…")
                    }
                }
            }
            val pct = (snap.progressRatio.coerceIn(0f, 1f) * 100f).roundToInt()
            progressPercentView?.apply {
                visibility = if (!isIndeterminate && settings.showProgressPercentage) View.VISIBLE else View.GONE
                text = "$pct%"
            }
            progressTrack?.visibility = if (isIndeterminate) View.GONE else View.VISIBLE
            progressIndeterminateBar?.visibility = if (isIndeterminate) View.VISIBLE else View.GONE
            if (!isIndeterminate) {
                progressTrack?.post {
                    val trackWidth = progressTrack?.width ?: 0
                    if (trackWidth > 0) {
                        val fillWidth = (trackWidth * snap.progressRatio.coerceIn(0f, 1f)).roundToInt()
                        progressFill?.layoutParams = FrameLayout.LayoutParams(
                            max(dpInt(activity, 6f), fillWidth),
                            FrameLayout.LayoutParams.MATCH_PARENT,
                        )
                    }
                }
            }
        }

        // Changelog section (NO ugly circular collapse button anywhere!)
        if (showChangelog) {
            // In iOS 26 card, release notes flow directly under the icon+title row without an extra divider or "更新说明" heading!
            changelogDivider?.visibility = if (isIos) View.GONE else View.VISIBLE
            changelogHeaderTitle?.apply {
                visibility = if (isIos) View.GONE else View.VISIBLE
                text = localizedChangelogHeading(activity)
            }
            val key = snap.changelog.joinToString("\u0001") { "${it.title}\u0002${it.body}" } +
                "|${settings.changelogTextScale}|${settings.style}|$dark|$changelogExpanded"
            if (key != lastChangelogKey) {
                lastChangelogKey = key
                rebuildChangelogViews(activity, snap.changelog, palette, isIos)
            }
            updateChangelogExpansionUi()
        } else {
            changelogDivider?.visibility = View.GONE
            changelogHeaderTitle?.visibility = View.GONE
            changelogBodyContainer?.visibility = View.GONE
            iosLearnMoreLink?.visibility = View.GONE
        }

        renderButtons(activity, snap, palette, isColorOs, isOneUi, isIos, showCard, showChangelog)
    }

    private fun renderButtons(
        activity: Activity,
        snap: NativeSnapshot,
        palette: UpdaterPalette,
        isColorOs: Boolean,
        isOneUi: Boolean,
        isIos: Boolean,
        showCard: Boolean,
        showChangelog: Boolean,
    ) {
        val actDiv = cardActionsDivider
        val inlineBtn = cardInlineButton
        val inlineSecBtn = cardInlineSecondaryButton
        val footerCap = iosFooterCaption
        val primaryBtn = primaryCtaButton
        val secondaryBtn = secondaryCtaButton
        val bBar = bottomBar

        actDiv?.visibility = View.GONE
        inlineBtn?.visibility = View.GONE
        inlineSecBtn?.visibility = View.GONE
        footerCap?.visibility = View.GONE
        primaryBtn?.visibility = View.GONE
        secondaryBtn?.visibility = View.GONE
        bBar?.visibility = View.GONE

        // Authentic iOS 26 Card-Embedded Actions (Update Available / Downloading / Paused / Ready / Error)
        if (isIos && showCard) {
            when (snap.state) {
                UpdaterUiState.UPDATE_AVAILABLE -> {
                    actDiv?.visibility = View.VISIBLE
                    inlineBtn?.apply {
                        visibility = View.VISIBLE
                        text = snap.primaryButtonText.ifBlank { localizedText(activity, "立即更新", "Update Now") }
                        applyActionButtonStyle(activity, this, palette, isPrimary = true, insideCard = true)
                        setOnClickListener { triggerNativePrimaryClick() }
                    }
                    if (settings.showSecondaryButton && snap.delayButtonVisible) {
                        showIosInlineSecondary(activity, palette, snap.delayButtonText.ifBlank { localizedText(activity, "今晚更新", "Update Tonight") }) {
                            triggerNativeDelayClick()
                        }
                        showIosUpdateTonightFooter(activity)
                    }
                }
                UpdaterUiState.DOWNLOADING, UpdaterUiState.PAUSED -> {
                    actDiv?.visibility = View.VISIBLE
                    inlineBtn?.apply {
                        visibility = View.VISIBLE
                        text = if (snap.state == UpdaterUiState.PAUSED) {
                            localizedText(activity, "继续下载", "Resume Download")
                        } else {
                            localizedText(activity, "暂停下载", "Pause Download")
                        }
                        applyActionButtonStyle(activity, this, palette, isPrimary = snap.state == UpdaterUiState.PAUSED, insideCard = true)
                        setOnClickListener { triggerNativeProgressClick() }
                    }
                }
                UpdaterUiState.READY_TO_REBOOT -> {
                    actDiv?.visibility = View.VISIBLE
                    inlineBtn?.apply {
                        visibility = View.VISIBLE
                        text = snap.primaryButtonText.ifBlank { localizedText(activity, "立即安装", "Install Now") }
                        applyActionButtonStyle(activity, this, palette, isPrimary = true, insideCard = true)
                        setOnClickListener { triggerNativePrimaryClick() }
                    }
                    if (settings.showSecondaryButton && snap.delayButtonVisible) {
                        showIosInlineSecondary(activity, palette, snap.delayButtonText.ifBlank { localizedText(activity, "今晚更新", "Update Tonight") }) {
                            triggerNativeDelayClick()
                        }
                        showIosUpdateTonightFooter(activity)
                    }
                }
                UpdaterUiState.ERROR -> {
                    actDiv?.visibility = View.VISIBLE
                    inlineBtn?.apply {
                        visibility = View.VISIBLE
                        text = snap.primaryButtonText.ifBlank { localizedText(activity, "重试", "Try Again") }
                        applyActionButtonStyle(activity, this, palette, isPrimary = true, insideCard = true)
                        setOnClickListener {
                            if (snap.primaryButtonVisible) triggerNativePrimaryClick()
                            else triggerNativeCheckUpdate()
                        }
                    }
                }
                else -> Unit
            }
            return
        }

        // Standard ColorOS / OneUI / iOS-Idle button flows (NO "进入社区讨论" button!)
        when (snap.state) {
            UpdaterUiState.UP_TO_DATE -> {
                if (isColorOs && showCard) {
                    inlineBtn?.apply {
                        visibility = View.VISIBLE
                        (layoutParams as? LinearLayout.LayoutParams)?.topMargin = dpInt(activity, 18f)
                        text = localizedText(activity, "检查更新", "Check for updates")
                        setTextColor(Color.parseColor("#FF141418"))
                        background = GradientDrawable().apply {
                            cornerRadius = dp(activity, settings.buttonCornerRadius.toFloat())
                            setColor(Color.parseColor("#FFE8EAEE"))
                        }
                        setOnClickListener { triggerNativeCheckUpdate() }
                    }
                } else {
                    // OneUI & iOS Up-to-Date: Single clean "检查更新" pill button (NO community button!)
                    bBar?.visibility = View.VISIBLE
                    primaryBtn?.apply {
                        visibility = View.VISIBLE
                        text = localizedText(activity, "检查更新", "Check for updates")
                        applyActionButtonStyle(activity, this, palette, isPrimary = true, isOneUiIdle = isOneUi)
                        setOnClickListener { triggerNativeCheckUpdate() }
                    }
                }
            }
            UpdaterUiState.CHECKING -> Unit
            UpdaterUiState.UPDATE_AVAILABLE -> {
                bBar?.visibility = View.VISIBLE
                primaryBtn?.apply {
                    visibility = View.VISIBLE
                    text = snap.primaryButtonText.ifBlank { localizedText(activity, "下载并安装", "Download and install") }
                    applyActionButtonStyle(activity, this, palette, isPrimary = true)
                    setOnClickListener { triggerNativePrimaryClick() }
                }
            }
            UpdaterUiState.DOWNLOADING, UpdaterUiState.PAUSED -> {
                bBar?.visibility = View.VISIBLE
                primaryBtn?.apply {
                    visibility = View.VISIBLE
                    text = if (snap.state == UpdaterUiState.PAUSED) {
                        localizedText(activity, "继续下载", "Resume download")
                    } else {
                        localizedText(activity, "暂停下载", "Pause download")
                    }
                    applyActionButtonStyle(activity, this, palette, isPrimary = snap.state == UpdaterUiState.PAUSED)
                    setOnClickListener { triggerNativeProgressClick() }
                }
            }
            UpdaterUiState.INSTALLING -> Unit
            UpdaterUiState.READY_TO_REBOOT -> {
                bBar?.visibility = View.VISIBLE
                primaryBtn?.apply {
                    visibility = View.VISIBLE
                    text = snap.primaryButtonText.ifBlank { localizedText(activity, "立即重启", "Restart now") }
                    applyActionButtonStyle(activity, this, palette, isPrimary = true)
                    setOnClickListener { triggerNativePrimaryClick() }
                }
                if (settings.showSecondaryButton && snap.delayButtonVisible) {
                    secondaryBtn?.apply {
                        visibility = View.VISIBLE
                        text = snap.delayButtonText.ifBlank { localizedText(activity, "今晚更新", "Install tonight") }
                        applyActionButtonStyle(activity, this, palette, isPrimary = false)
                        setOnClickListener { triggerNativeDelayClick() }
                    }
                }
            }
            UpdaterUiState.ERROR -> {
                bBar?.visibility = View.VISIBLE
                primaryBtn?.apply {
                    visibility = View.VISIBLE
                    text = snap.primaryButtonText.ifBlank { localizedText(activity, "重试", "Retry") }
                    applyActionButtonStyle(activity, this, palette, isPrimary = true)
                    setOnClickListener {
                        if (snap.primaryButtonVisible) triggerNativePrimaryClick()
                        else triggerNativeCheckUpdate()
                    }
                }
            }
        }
    }

    private fun showIosInlineSecondary(
        activity: Activity,
        palette: UpdaterPalette,
        label: String,
        onClick: () -> Unit,
    ) {
        cardInlineSecondaryButton?.apply {
            visibility = View.VISIBLE
            text = label
            setTextColor(palette.accent)
            background = null
            setOnClickListener { onClick() }
        }
    }

    private fun showIosUpdateTonightFooter(activity: Activity) {
        iosFooterCaption?.apply {
            visibility = View.VISIBLE
            text = localizedText(
                activity,
                "如果选择“今晚更新”，设备将在锁屏且电量充足时自动尝试更新。",
                "If you select Update Tonight, your device will try to update when locked and the battery has enough charge.",
            )
        }
    }

    private fun updateChangelogExpansionUi() {
        val isIos = settings.style == SYSTEM_UPDATE_UI_STYLE_IOS
        changelogBodyContainer?.visibility = View.VISIBLE
        if (isIos && settings.changelogCollapsible) {
            iosLearnMoreLink?.apply {
                visibility = View.VISIBLE
                text = if (changelogExpanded) {
                    localizedText(context, "收起", "Show less")
                } else {
                    localizedText(context, "了解更多…", "Learn more...")
                }
            }
        } else {
            iosLearnMoreLink?.visibility = View.GONE
        }
    }

    private fun rebuildChangelogViews(
        activity: Activity,
        entries: List<ChangelogEntry>,
        palette: UpdaterPalette,
        isIos: Boolean,
    ) {
        val container = changelogBodyContainer ?: return
        container.removeAllViews()
        val scale = scaleFactor(settings.changelogTextScale)
        val effectiveEntries = if (isIos && settings.changelogCollapsible && !changelogExpanded) {
            entries.take(2)
        } else {
            entries
        }
        effectiveEntries.forEachIndexed { idx, entry ->
            if (entry.title.isNotBlank() && !isIos) {
                val titleTv = TextView(activity).apply {
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).apply {
                        if (idx > 0) topMargin = dpInt(activity, 14f)
                        bottomMargin = dpInt(activity, 6f)
                    }
                    text = entry.title
                    setTextColor(palette.cardPrimaryText)
                    typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f * scale)
                }
                container.addView(titleTv)
            }
            val bodyText = if (isIos && entry.title.isNotBlank() && entry.body.isNotBlank()) {
                "${entry.title}\n${formatChangelogText(entry.body)}"
            } else if (entry.body.isNotBlank()) {
                formatChangelogText(entry.body)
            } else {
                entry.title
            }
            if (bodyText.isNotBlank()) {
                val bodyTv = TextView(activity).apply {
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).apply {
                        if (idx > 0 && isIos) topMargin = dpInt(activity, 8f)
                        if (entry.isNotice) topMargin = dpInt(activity, 10f)
                        bottomMargin = dpInt(activity, 4f)
                    }
                    text = bodyText
                    setTextColor(
                        when {
                            entry.isNotice -> palette.cardMutedText
                            isIos -> palette.cardPrimaryText
                            else -> palette.cardSecondaryText
                        },
                    )
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, (if (entry.isNotice) 12.5f else if (isIos) 15.5f else 14f) * scale)
                    setLineSpacing(dp(activity, if (isIos) 4.5f else 4f), 1.05f)
                    if (isIos && settings.changelogCollapsible && !changelogExpanded) {
                        maxLines = 8
                        ellipsize = TextUtils.TruncateAt.END
                    }
                }
                container.addView(bodyTv)
            }
        }
    }

    private fun formatChangelogText(raw: String): CharSequence {
        val trimmed = raw.trim()
        return if (trimmed.contains("<") && trimmed.contains(">")) {
            runCatching { Html.fromHtml(trimmed, Html.FROM_HTML_MODE_COMPACT).toString().trim() }
                .getOrDefault(trimmed)
        } else {
            trimmed
        }
    }

    // -------------------------------------------------------------------------
    // Native HyperOS UpdateActivity state inspection & action forwarding
    // -------------------------------------------------------------------------

    private fun readNativeSnapshot(activity: Activity): NativeSnapshot {
        val errContainer = findViewByName(activity, "update_err_cl")
        val errTv = findViewByName(activity, "update_err_tv") as? TextView
        val rv = findViewByName(activity, "update_detail_rv")
        val headLogo = findViewByName(activity, "head_title_iv") as? ImageView
        val headVersion = findViewByName(activity, "head_version_tv") as? TextView
        val headDelay = findViewByName(activity, "head_delay_update_tv") as? TextView
        val progressView = findViewByName(activity, "download_progress") as? ProgressBar
        val checkBtn = findViewByName(activity, "check_btn") as? Button
        val discussBtn = findViewByName(activity, "discuss_btn") as? Button

        val errVisible = errContainer?.visibility == View.VISIBLE
        val errText = errTv?.text?.toString().orEmpty().trim()
        val rawVersion = headVersion?.text?.toString().orEmpty().trim()
        val parts = rawVersion.split("|").map { it.trim() }
        val versionCode = parts.firstOrNull().orEmpty()
        val packageSize = parts.getOrNull(1).orEmpty()

        val progressVisible = progressView?.visibility == View.VISIBLE
        val progressMax = (progressView?.max ?: 10000).coerceAtLeast(1)
        val progressRaw = progressView?.progress ?: 0
        val progressIndeterminate = progressRaw < 0 || (progressView?.isIndeterminate == true)
        val progressRatio = if (progressIndeterminate) 0f else (progressRaw.toFloat() / progressMax.toFloat()).coerceIn(0f, 1f)
        val progressLabel = extractTextProgressLabel(progressView)
        val progressClickable = progressView?.isClickable == true

        val checkVisible = checkBtn?.visibility == View.VISIBLE
        val checkText = checkBtn?.text?.toString().orEmpty().trim()
        val discussVisible = discussBtn?.visibility == View.VISIBLE
        val delayVisible = headDelay?.visibility == View.VISIBLE
        val delayText = headDelay?.text?.toString().orEmpty().trim()

        val checkingHint = resolveNativeString(activity, "on_checking")
        val rebootHint1 = resolveNativeString(activity, "button_text_reboot")
        val rebootHint2 = resolveNativeString(activity, "button_text_reboot_hm")
        val isCheckingText = rawVersion.isNotBlank() && (
            (checkingHint.isNotBlank() && rawVersion.contains(checkingHint, ignoreCase = true)) ||
                rawVersion.contains("检查更新") ||
                rawVersion.contains("Checking", ignoreCase = true)
            )

        val internalState = readNativeUpdateState(activity)
        val state = when {
            errVisible -> UpdaterUiState.ERROR
            progressVisible -> when {
                internalState == 3 || progressLabel.contains("暂停") || progressLabel.contains("Pause", ignoreCase = true) ->
                    UpdaterUiState.PAUSED
                internalState == 2 || internalState == 20 || progressClickable ->
                    UpdaterUiState.DOWNLOADING
                else -> UpdaterUiState.INSTALLING
            }
            internalState == 6 || delayVisible ||
                (checkVisible && (
                    (rebootHint1.isNotBlank() && checkText == rebootHint1) ||
                        (rebootHint2.isNotBlank() && checkText == rebootHint2) ||
                        checkText.contains("重启") ||
                        checkText.contains("Reboot", ignoreCase = true) ||
                        checkText.contains("Restart", ignoreCase = true)
                    )) -> UpdaterUiState.READY_TO_REBOOT
            isCheckingText || (!checkVisible && !discussVisible && rawVersion.isBlank()) -> UpdaterUiState.CHECKING
            checkVisible -> UpdaterUiState.UPDATE_AVAILABLE
            else -> UpdaterUiState.UP_TO_DATE
        }

        return NativeSnapshot(
            state = state,
            rawVersionLine = if (isCheckingText) "" else rawVersion,
            versionCode = if (isCheckingText) "" else versionCode,
            packageSize = packageSize,
            progressRatio = progressRatio,
            progressIndeterminate = progressIndeterminate,
            progressLabel = progressLabel,
            progressClickable = progressClickable,
            primaryButtonVisible = checkVisible,
            primaryButtonText = checkText,
            delayButtonVisible = delayVisible,
            delayButtonText = delayText,
            errorText = errText,
            changelog = extractNativeChangelog(rv),
            systemLogoDrawable = headLogo?.drawable,
            hasOverflowMenu = true,
        )
    }

    private fun readNativeUpdateState(activity: Activity): Int {
        return runCatching {
            var cls: Class<*>? = activity.javaClass
            while (cls != null && cls != Activity::class.java) {
                for (field in cls.declaredFields) {
                    if (field.type.name == "com.android.updater.N0") {
                        field.isAccessible = true
                        val vm = field.get(activity) ?: continue
                        val getter = vm.javaClass.methods.firstOrNull {
                            it.name == "l" && it.parameterCount == 0 && it.returnType == Int::class.javaPrimitiveType
                        }
                        val v = getter?.invoke(vm) as? Int
                        if (v != null) return@runCatching v
                    }
                }
                cls = cls.superclass
            }
            -1
        }.getOrDefault(-1)
    }

    private fun extractTextProgressLabel(progressBar: ProgressBar?): String {
        if (progressBar == null) return ""
        return runCatching {
            for (field in progressBar.javaClass.declaredFields) {
                if (field.type == String::class.java) {
                    field.isAccessible = true
                    val v = field.get(progressBar) as? String
                    if (!v.isNullOrBlank()) return@runCatching v.replace("%s", "").trim()
                }
            }
            ""
        }.getOrDefault("")
    }

    private fun extractNativeChangelog(recyclerView: View?): List<ChangelogEntry> {
        if (recyclerView == null) return emptyList()
        val result = mutableListOf<ChangelogEntry>()

        runCatching {
            val adapter = recyclerView.javaClass.methods
                .firstOrNull { it.name == "getAdapter" && it.parameterCount == 0 }
                ?.invoke(recyclerView)
            if (adapter != null) {
                val items = findListField(adapter.javaClass)?.get(adapter) as? List<*>
                if (items != null) {
                    var pendingTitle = ""
                    for (item in items) {
                        if (item == null) continue
                        val extracted = extractItemTexts(item)
                        if (extracted.title.isBlank() && extracted.body.isBlank()) continue
                        if (extracted.title.isNotBlank() && extracted.body.isBlank()) {
                            if (pendingTitle.isNotBlank()) result.add(ChangelogEntry(pendingTitle, ""))
                            pendingTitle = extracted.title
                        } else if (extracted.title.isBlank() && extracted.body.isNotBlank()) {
                            result.add(ChangelogEntry(pendingTitle, extracted.body, extracted.isNotice))
                            pendingTitle = ""
                        } else {
                            if (pendingTitle.isNotBlank()) {
                                result.add(ChangelogEntry(pendingTitle, ""))
                                pendingTitle = ""
                            }
                            result.add(extracted)
                        }
                    }
                    if (pendingTitle.isNotBlank()) result.add(ChangelogEntry(pendingTitle, ""))
                }
            }
        }
        if (result.isNotEmpty()) return result

        if (recyclerView is ViewGroup) {
            val lines = mutableListOf<String>()
            val headId = recyclerView.resources.getIdentifier("head_version_tv", "id", recyclerView.context.packageName)
            val delayId = recyclerView.resources.getIdentifier("head_delay_update_tv", "id", recyclerView.context.packageName)
            collectChildTexts(recyclerView, headId, delayId, lines)
            if (lines.isNotEmpty()) result.add(ChangelogEntry("", lines.joinToString("\n")))
        }
        return result
    }

    private fun findListField(clazz: Class<*>): Field? {
        var cur: Class<*>? = clazz
        while (cur != null && cur != Any::class.java) {
            for (field in cur.declaredFields) {
                if (List::class.java.isAssignableFrom(field.type)) {
                    field.isAccessible = true
                    return field
                }
            }
            cur = cur.superclass
        }
        return null
    }

    private fun extractItemTexts(item: Any): ChangelogEntry {
        var title = ""
        var body = ""
        var cardType = 0
        var cls: Class<*>? = item.javaClass
        while (cls != null && cls != Any::class.java) {
            for (field in cls.declaredFields) {
                field.isAccessible = true
                when (field.name) {
                    "f10523c" -> (field.get(item) as? String)?.trim()?.takeIf { it.isNotEmpty() }?.let { title = it }
                    "f10524d" -> (field.get(item) as? String)?.trim()?.takeIf { it.isNotEmpty() }?.let { body = it }
                    "f10521a" -> (field.get(item) as? Int)?.let { cardType = it }
                    else -> {
                        if (field.type.name == "com.android.updater.changelog.CardInfo") {
                            val card = field.get(item)
                            if (card != null) {
                                runCatching {
                                    val txt = card.javaClass.getField("txtValue").get(card) as? String
                                    if (!txt.isNullOrBlank() && body.isBlank()) body = txt.trim()
                                }
                            }
                        }
                    }
                }
            }
            cls = cls.superclass
        }
        return ChangelogEntry(title = title, body = body, isNotice = cardType == 8)
    }

    private fun collectChildTexts(group: ViewGroup, skipId1: Int, skipId2: Int, out: MutableList<String>) {
        for (i in 0 until group.childCount) {
            val child = group.getChildAt(i)
            if (child.visibility != View.VISIBLE) continue
            if (child.id == skipId1 || child.id == skipId2) continue
            if (child is TextView) {
                val t = child.text?.toString()?.trim().orEmpty()
                if (t.isNotEmpty()) out.add(t)
            } else if (child is ViewGroup) {
                collectChildTexts(child, skipId1, skipId2, out)
            }
        }
    }

    private fun triggerNativePrimaryClick() {
        val activity = activityRef.get() ?: return
        findViewByName(activity, "check_btn")?.performClick()
        scheduleSync()
    }

    private fun triggerNativeDelayClick() {
        val activity = activityRef.get() ?: return
        findViewByName(activity, "head_delay_update_tv")?.performClick()
        scheduleSync()
    }

    private fun triggerNativeProgressClick() {
        val activity = activityRef.get() ?: return
        val progress = findViewByName(activity, "download_progress") ?: return
        if (progress.isClickable) {
            progress.performClick()
            scheduleSync()
        }
    }

    private fun triggerNativeSevenTap() {
        val activity = activityRef.get() ?: return
        findViewByName(activity, "head_title_iv")?.performClick()
    }

    private fun triggerNativeCheckUpdate() {
        val activity = activityRef.get() ?: return
        val invoked = runCatching {
            val o1 = findMethodInHierarchy(activity.javaClass, "O1")
            val n1 = findMethodInHierarchy(activity.javaClass, "N1", Int::class.javaPrimitiveType!!)
            if (o1 != null && n1 != null) {
                o1.isAccessible = true
                n1.isAccessible = true
                o1.invoke(activity)
                n1.invoke(activity, 1)
                true
            } else false
        }.getOrDefault(false)
        if (!invoked) {
            // Generic fallback across updater builds: find UpdateService binder + callback field and invoke check(cb, 1)
            val binderInvoked = runCatching {
                var serviceObj: Any? = null
                var callbackObj: Any? = null
                var cls: Class<*>? = activity.javaClass
                while (cls != null && cls != Activity::class.java) {
                    for (f in cls.declaredFields) {
                        f.isAccessible = true
                        val v = f.get(activity) ?: continue
                        if (serviceObj == null && v is IInterface && f.type.name.startsWith("com.android.updater.")) {
                            serviceObj = v
                        } else if (callbackObj == null && v is IInterface && v !== serviceObj && f.type.name.startsWith("com.android.updater.")) {
                            callbackObj = v
                        }
                    }
                    cls = cls.superclass
                }
                val svc = serviceObj ?: return@runCatching false
                val cb = callbackObj ?: return@runCatching false
                val checkMethod = svc.javaClass.methods.firstOrNull { m ->
                    m.parameterCount == 2 &&
                        m.parameterTypes[0].isInstance(cb) &&
                        m.parameterTypes[1] == Int::class.javaPrimitiveType
                } ?: return@runCatching false
                checkMethod.invoke(svc, cb, 1)
                true
            }.getOrDefault(false)
            if (!binderInvoked) {
                findViewByName(activity, "check_btn")?.performClick()
            }
        }
        scheduleSync()
    }

    private fun triggerNativeOverflowMenu() {
        val activity = activityRef.get() ?: return
        val decor = activity.window?.decorView as? ViewGroup

        // 1. Trigger the genuine MIUIX EndActionMenuPresenter popup directly via ActionBarView
        //    (keeps native HyperOS blur, styling, 7-tap unlocked entries, and onOptionsItemSelected).
        val openedViaActionBar = if (decor != null) {
            runCatching {
                val actionBarView = findViewByClassName(decor, "miuix.appcompat.internal.app.widget.ActionBarView")
                if (actionBarView != null) {
                    // Prefer clicking the laid-out EndActionMenuItemView / overflow button first
                    val overflowBtn = findOverflowMenuButton(actionBarView)
                    if (overflowBtn != null && overflowBtn.performClick()) {
                        return@runCatching true
                    }
                    // Otherwise invoke MIUIX ActionBarView.r2() (showEndOverflowMenu) or x() (showOverflowMenu)
                    val candidates = listOf("showEndOverflowMenu", "r2", "showOverflowMenu", "x")
                    for (name in candidates) {
                        val m = runCatching { actionBarView.javaClass.getMethod(name) }.getOrNull() ?: continue
                        if (m.returnType == Boolean::class.javaPrimitiveType) {
                            val shown = m.invoke(actionBarView) as? Boolean
                            if (shown == true) return@runCatching true
                        }
                    }
                }
                false
            }.getOrDefault(false)
        } else false

        if (openedViaActionBar) return

        // 2. Fallback: search entire native decorView for any MIUIX overflow button
        val clickedNative = if (decor != null) {
            runCatching {
                val target = findOverflowMenuButton(decor)
                target != null && target.performClick()
            }.getOrDefault(false)
        } else false

        if (clickedNative) return

        // 3. Final fallback: standard options menu
        runCatching { activity.openOptionsMenu() }
    }

    private fun findViewByClassName(group: ViewGroup, fullClassName: String): ViewGroup? {
        for (i in 0 until group.childCount) {
            val child = group.getChildAt(i)
            if (child.tag == OVERLAY_TAG) continue
            if (child is ViewGroup) {
                if (child.javaClass.name == fullClassName) return child
                findViewByClassName(child, fullClassName)?.let { return it }
            }
        }
        return null
    }

    private fun findOverflowMenuButton(group: ViewGroup): View? {
        for (i in 0 until group.childCount) {
            val child = group.getChildAt(i)
            if (child.tag == OVERLAY_TAG) continue
            val desc = child.contentDescription?.toString().orEmpty()
            val clsName = child.javaClass.name
            if (clsName.contains("EndActionMenuItemView", ignoreCase = true) ||
                clsName.contains("OverflowMenuButton", ignoreCase = true) ||
                (child.isClickable && (desc.contains("更多", ignoreCase = true) || desc.contains("More", ignoreCase = true)))
            ) {
                return child
            }
            if (child is ViewGroup) {
                // Inside EndActionMenuView, the last clickable child is the overflow button
                if (clsName.contains("EndActionMenuView", ignoreCase = true)) {
                    for (j in child.childCount - 1 downTo 0) {
                        val item = child.getChildAt(j)
                        if (item.visibility == View.VISIBLE && item.isClickable) return item
                    }
                }
                findOverflowMenuButton(child)?.let { return it }
            }
        }
        return null
    }

    // -------------------------------------------------------------------------
    // Async asset loading from HyperChanger's SettingsAppearanceProvider
    // -------------------------------------------------------------------------

    private fun loadCustomBackgroundAsync(activity: Activity, dark: Boolean) {
        val slot = settings.effectiveSlot(APPEARANCE_SLOT_UPDATER_BACKGROUND, dark)
        val ver = settings.assetVersion(slot)
        val key = "$slot:$ver"
        if (key == loadedBgKey && loadedBgBitmap != null) {
            applyBackgroundBitmap(activity, loadedBgBitmap!!)
            return
        }
        loadedBgKey = key
        val appContext = activity.applicationContext
        ioExecutor.execute {
            val bmp = runCatching {
                appContext.contentResolver.openInputStream(updaterAssetProviderUri(slot))?.use { stream ->
                    BitmapFactory.decodeStream(stream)
                }
            }.getOrNull()
            mainHandler.post {
                val act = activityRef.get() ?: return@post
                if (loadedBgKey != key || act.isFinishing || act.isDestroyed) return@post
                loadedBgBitmap = bmp
                if (bmp != null) applyBackgroundBitmap(act, bmp)
                else bgImageView?.visibility = View.GONE
            }
        }
    }

    private fun applyBackgroundBitmap(activity: Activity, bitmap: Bitmap) {
        val img = bgImageView ?: return
        img.visibility = View.VISIBLE
        img.setImageBitmap(bitmap)
        img.post {
            val vw = img.width.toFloat()
            val vh = img.height.toFloat()
            if (vw <= 0f || vh <= 0f) return@post
            val bw = bitmap.width.toFloat().coerceAtLeast(1f)
            val bh = bitmap.height.toFloat().coerceAtLeast(1f)
            val s = max(vw / bw, vh / bh) * scaleFactor(settings.backgroundScale)
            val dx = (vw - bw * s) / 2f + dp(activity, settings.backgroundX.toFloat())
            val dy = (vh - bh * s) / 2f + dp(activity, settings.backgroundY.toFloat())
            img.imageMatrix = Matrix().apply {
                setScale(s, s)
                postTranslate(dx, dy)
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val blurPx = dp(activity, settings.backgroundBlur * 0.45f)
            img.setRenderEffect(
                if (blurPx > 0.5f) RenderEffect.createBlurEffect(blurPx, blurPx, Shader.TileMode.CLAMP)
                else null,
            )
        }
    }

    private fun loadCustomLogoAsync(activity: Activity, dark: Boolean) {
        val slot = settings.effectiveSlot(APPEARANCE_SLOT_UPDATER_LOGO, dark)
        val ver = settings.assetVersion(slot)
        val key = "$slot:$ver"
        if (key == loadedLogoKey && loadedLogoDrawable != null) {
            heroLogoImage?.setImageDrawable(loadedLogoDrawable)
            return
        }
        loadedLogoKey = key
        val appContext = activity.applicationContext
        ioExecutor.execute {
            val drawable = runCatching {
                appContext.contentResolver.openInputStream(updaterAssetProviderUri(slot))?.use { it.readBytes() }
                    ?.let { LogoDrawableLoader.loadBytes(appContext, it) }
            }.getOrNull()
            mainHandler.post {
                val act = activityRef.get() ?: return@post
                if (loadedLogoKey != key || act.isFinishing || act.isDestroyed) return@post
                loadedLogoDrawable = drawable
                if (drawable != null && settings.logoSource == UPDATER_LOGO_SOURCE_CUSTOM_IMAGE) {
                    heroLogoImage?.setImageDrawable(drawable)
                    heroLogoImage?.visibility = View.VISIBLE
                }
            }
        }
    }

    // -------------------------------------------------------------------------
    // Helpers, Palettes & Custom Vector Glyphs
    // -------------------------------------------------------------------------

    private data class UpdaterPalette(
        val onBackground: Int,
        val heroPrimary: Int,
        val heroSecondary: Int,
        val cardSurface: Int,
        val cardStroke: Int,
        val cardPrimaryText: Int,
        val cardSecondaryText: Int,
        val cardMutedText: Int,
        val divider: Int,
        val accent: Int,
        val onAccent: Int,
        val secondaryButtonBg: Int,
        val secondaryButtonText: Int,
        val oneUiIdleButtonBg: Int,
        val oneUiIdleButtonText: Int,
        val progressTrack: Int,
    )

    private fun resolvePalette(style: Int, dark: Boolean): UpdaterPalette {
        val accentOverride = settings.accentColor
        return when (style) {
            SYSTEM_UPDATE_UI_STYLE_COLOROS -> {
                val accent = if (accentOverride != 0) accentOverride else Color.parseColor("#FF1683FF")
                if (isColorOsCosmicDark(dark)) {
                    UpdaterPalette(
                        onBackground = Color.WHITE,
                        heroPrimary = Color.parseColor("#FFF8F5FF"),
                        heroSecondary = Color.parseColor("#FFE8E4F8"),
                        cardSurface = Color.parseColor("#FF1D1B2C"),
                        cardStroke = Color.argb(58, 255, 255, 255),
                        cardPrimaryText = Color.WHITE,
                        cardSecondaryText = Color.argb(205, 240, 240, 248),
                        cardMutedText = Color.argb(150, 220, 220, 232),
                        divider = Color.argb(38, 255, 255, 255),
                        accent = accent,
                        onAccent = Color.WHITE,
                        secondaryButtonBg = Color.argb(46, 255, 255, 255),
                        secondaryButtonText = Color.WHITE,
                        oneUiIdleButtonBg = Color.parseColor("#FFE8EAEE"),
                        oneUiIdleButtonText = Color.parseColor("#FF141418"),
                        progressTrack = Color.argb(48, 255, 255, 255),
                    )
                } else {
                    UpdaterPalette(
                        onBackground = Color.parseColor("#FF141418"),
                        heroPrimary = Color.parseColor("#FF141418"),
                        heroSecondary = Color.parseColor("#FF4A4A56"),
                        cardSurface = Color.WHITE,
                        cardStroke = Color.argb(26, 0, 0, 0),
                        cardPrimaryText = Color.parseColor("#FF141418"),
                        cardSecondaryText = Color.parseColor("#FF585864"),
                        cardMutedText = Color.parseColor("#FF8A8A96"),
                        divider = Color.argb(24, 0, 0, 0),
                        accent = accent,
                        onAccent = Color.WHITE,
                        secondaryButtonBg = Color.argb(22, 0, 0, 0),
                        secondaryButtonText = Color.parseColor("#FF141418"),
                        oneUiIdleButtonBg = Color.parseColor("#FFE8EAEE"),
                        oneUiIdleButtonText = Color.parseColor("#FF141418"),
                        progressTrack = Color.argb(28, 0, 0, 0),
                    )
                }
            }
            SYSTEM_UPDATE_UI_STYLE_ONEUI -> {
                val accent = if (accentOverride != 0) accentOverride else Color.parseColor("#FF387AFF")
                if (dark) {
                    UpdaterPalette(
                        onBackground = Color.parseColor("#FFFCFCFF"),
                        heroPrimary = Color.parseColor("#FFE6E6EE"),
                        heroSecondary = Color.parseColor("#FFA6A6AE"),
                        cardSurface = Color.parseColor("#FF252528"),
                        cardStroke = Color.argb(32, 255, 255, 255),
                        cardPrimaryText = Color.parseColor("#FFFCFCFF"),
                        cardSecondaryText = Color.parseColor("#FFB7B7BB"),
                        cardMutedText = Color.parseColor("#FF848487"),
                        divider = Color.argb(30, 255, 255, 255),
                        accent = accent,
                        onAccent = Color.WHITE,
                        secondaryButtonBg = Color.parseColor("#FF3A3A3D"),
                        secondaryButtonText = Color.parseColor("#FFFCFCFF"),
                        oneUiIdleButtonBg = Color.parseColor("#FFA5ADC4"),
                        oneUiIdleButtonText = Color.WHITE,
                        progressTrack = Color.argb(45, 252, 252, 255),
                    )
                } else {
                    UpdaterPalette(
                        onBackground = Color.parseColor("#FF010102"),
                        heroPrimary = Color.parseColor("#FF17171A"),
                        heroSecondary = Color.parseColor("#FF636368"),
                        cardSurface = Color.parseColor("#FFFCFCFF"),
                        cardStroke = Color.argb(20, 0, 0, 0),
                        cardPrimaryText = Color.parseColor("#FF010102"),
                        cardSecondaryText = Color.parseColor("#FF636368"),
                        cardMutedText = Color.parseColor("#FF848487"),
                        divider = Color.parseColor("#FFE4E4E7"),
                        accent = accent,
                        onAccent = Color.WHITE,
                        secondaryButtonBg = Color.parseColor("#FFE4E4E7"),
                        secondaryButtonText = Color.parseColor("#FF010102"),
                        oneUiIdleButtonBg = Color.parseColor("#FF387AFF"),
                        oneUiIdleButtonText = Color.WHITE,
                        progressTrack = Color.parseColor("#FFC9C9CC"),
                    )
                }
            }
            else -> {
                // Authentic iOS 26 Settings -> Software Update palette
                val accent = if (accentOverride != 0) accentOverride else Color.parseColor("#FF007AFF")
                if (dark) {
                    UpdaterPalette(
                        onBackground = Color.WHITE,
                        heroPrimary = Color.WHITE,
                        heroSecondary = Color.parseColor("#FF8E8E93"),
                        cardSurface = Color.parseColor("#FF1C1C1E"),
                        cardStroke = Color.argb(26, 255, 255, 255),
                        cardPrimaryText = Color.WHITE,
                        cardSecondaryText = Color.parseColor("#FFAEAEB2"),
                        cardMutedText = Color.parseColor("#FF8E8E93"),
                        divider = Color.parseColor("#FF38383A"),
                        accent = accent,
                        onAccent = Color.WHITE,
                        secondaryButtonBg = Color.parseColor("#FF2C2C2E"),
                        secondaryButtonText = accent,
                        oneUiIdleButtonBg = accent,
                        oneUiIdleButtonText = Color.WHITE,
                        progressTrack = Color.parseColor("#FF3A3A3C"),
                    )
                } else {
                    UpdaterPalette(
                        onBackground = Color.BLACK,
                        heroPrimary = Color.BLACK,
                        heroSecondary = Color.parseColor("#FF6C6C70"),
                        cardSurface = Color.WHITE,
                        cardStroke = Color.argb(14, 0, 0, 0),
                        cardPrimaryText = Color.BLACK,
                        cardSecondaryText = Color.parseColor("#FF3C3C43"),
                        cardMutedText = Color.parseColor("#FF8E8E93"),
                        divider = Color.parseColor("#FFE5E5EA"),
                        accent = accent,
                        onAccent = Color.WHITE,
                        secondaryButtonBg = Color.parseColor("#FFE5E5EA"),
                        secondaryButtonText = accent,
                        oneUiIdleButtonBg = accent,
                        oneUiIdleButtonText = Color.WHITE,
                        progressTrack = Color.parseColor("#FFE5E5EA"),
                    )
                }
            }
        }
    }

    private fun extractMajorVersion(version: String): String {
        val match = Regex("""(?:OS|HyperOS|MIUI|V|Android)?\s*(\d{1,2})\.\d+""").find(version)
        return match?.groupValues?.getOrNull(1).orEmpty()
    }

    private fun resolveDeviceDisplayName(): String {
        val market = readSystemProperty("ro.product.marketname")
            .ifBlank { readSystemProperty("ro.product.vendor.marketname") }
            .ifBlank { readSystemProperty("ro.product.odm.marketname") }
        return market.ifBlank { Build.MODEL.orEmpty() }
    }

    private fun readSystemProperty(key: String): String = runCatching {
        val cls = Class.forName("android.os.SystemProperties")
        (cls.getMethod("get", String::class.java).invoke(null, key) as? String).orEmpty().trim()
    }.getOrDefault("")

    private fun findViewByName(activity: Activity, idName: String): View? {
        val id = activity.resources.getIdentifier(idName, "id", activity.packageName)
        if (id == 0) return null
        return activity.findViewById(id)
    }

    private fun resolveNativeString(activity: Activity, name: String): String = runCatching {
        val id = activity.resources.getIdentifier(name, "string", activity.packageName)
        if (id != 0) activity.getString(id) else ""
    }.getOrDefault("")

    private fun findMethodInHierarchy(clazz: Class<*>, name: String, vararg params: Class<*>): Method? {
        var cur: Class<*>? = clazz
        while (cur != null && cur != Any::class.java) {
            runCatching { return cur.getDeclaredMethod(name, *params) }
            cur = cur.superclass
        }
        return null
    }

    private fun isChineseLocale(context: Context): Boolean =
        context.resources.configuration.locales[0]?.language?.startsWith("zh", ignoreCase = true) == true

    private fun localizedText(context: Context, zh: String, en: String): String =
        if (isChineseLocale(context)) zh else en

    private fun localizedChangelogHeading(context: Context): String = when (settings.style) {
        SYSTEM_UPDATE_UI_STYLE_ONEUI -> localizedText(context, "新功能", "What's new")
        else -> localizedText(context, "更新说明", "Release notes")
    }

    private fun scaleFactor(percentDelta: Int): Float = (1f + percentDelta / 100f).coerceIn(0.4f, 2.2f)
    private fun dp(context: Context, value: Float): Float = value * context.resources.displayMetrics.density
    private fun dpInt(context: Context, value: Float): Int = dp(context, value).roundToInt()

    private fun lightenColor(color: Int, factor: Float): Int {
        val r = (Color.red(color) + (255 - Color.red(color)) * factor).roundToInt().coerceIn(0, 255)
        val g = (Color.green(color) + (255 - Color.green(color)) * factor).roundToInt().coerceIn(0, 255)
        val b = (Color.blue(color) + (255 - Color.blue(color)) * factor).roundToInt().coerceIn(0, 255)
        return Color.argb(Color.alpha(color), r, g, b)
    }

    private fun darkenColor(color: Int, factor: Float): Int {
        val r = (Color.red(color) * (1f - factor)).roundToInt().coerceIn(0, 255)
        val g = (Color.green(color) * (1f - factor)).roundToInt().coerceIn(0, 255)
        val b = (Color.blue(color) * (1f - factor)).roundToInt().coerceIn(0, 255)
        return Color.argb(Color.alpha(color), r, g, b)
    }

    private fun defaultSoftGlassRecipe(dark: Boolean): FloatArray = floatArrayOf(
        1f, 0f, 0f, 0f,
        if (dark) 0.55f else 0.72f,
        1.15f,
        if (dark) -0.05f else 0.08f,
        0f, 0f, 0f, 0f, 0f, 0f, 0f,
        if (dark) 0.55f else 0.65f,
        0f, 0f, 0f, 0f,
        18f, 0f, 36f, 160f, 0f, 0.55f, 0f, 0f, 0f, 0.75f,
        0f, 0f, 0f, 1.45f, 1.10f,
        if (dark) 0.02f else 0.08f,
        0.05f, 0f, 0f, 0f, 0f, 0f, 0f,
    )

    /**
     * Liquid Glass style squircle badge (matching iOS 26 Software Update icon) displaying
     * the HyperOS version numeral in translucent layered typography.
     */
    private fun createLiquidGlassSquircleBadge(
        context: Context,
        majorNumber: String,
        accent: Int,
    ): Drawable {
        val density = context.resources.displayMetrics.density
        return object : Drawable() {
            private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
            private val orbPaint = Paint(Paint.ANTI_ALIAS_FLAG)
            private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(230, 255, 255, 255)
                textAlign = Paint.Align.CENTER
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            }
            private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = 1.2f * density
                color = Color.argb(120, 255, 255, 255)
            }
            private val rect = RectF()

            override fun draw(canvas: Canvas) {
                val b = bounds
                val w = b.width().toFloat()
                val h = b.height().toFloat()
                if (w <= 0f || h <= 0f) return
                val radius = w * 0.25f
                rect.set(b.left.toFloat(), b.top.toFloat(), b.right.toFloat(), b.bottom.toFloat())

                val save = canvas.save()
                val clipPath = android.graphics.Path().apply { addRoundRect(rect, radius, radius, android.graphics.Path.Direction.CW) }
                canvas.clipPath(clipPath)

                // Layered cyan / sky / deep cobalt liquid-glass backdrop
                bgPaint.shader = LinearGradient(
                    rect.left, rect.top, rect.right, rect.bottom,
                    intArrayOf(
                        Color.parseColor("#FF7AE5E6"),
                        accent,
                        Color.parseColor("#FF1946D2"),
                    ),
                    floatArrayOf(0f, 0.55f, 1f),
                    Shader.TileMode.CLAMP,
                )
                canvas.drawRect(rect, bgPaint)

                // Soft luminous glass specular waves
                orbPaint.shader = RadialGradient(
                    rect.left + w * 0.25f, rect.top + h * 0.85f, w * 0.72f,
                    intArrayOf(Color.argb(185, 148, 255, 232), Color.TRANSPARENT),
                    null, Shader.TileMode.CLAMP,
                )
                canvas.drawCircle(rect.left + w * 0.25f, rect.top + h * 0.85f, w * 0.72f, orbPaint)

                orbPaint.shader = RadialGradient(
                    rect.left + w * 0.78f, rect.top + h * 0.22f, w * 0.62f,
                    intArrayOf(Color.argb(170, 56, 130, 255), Color.TRANSPARENT),
                    null, Shader.TileMode.CLAMP,
                )
                canvas.drawCircle(rect.left + w * 0.78f, rect.top + h * 0.22f, w * 0.62f, orbPaint)

                // Translucent glossy HyperOS version numeral
                textPaint.textSize = w * 0.54f
                val fm = textPaint.fontMetrics
                val baseline = rect.centerY() - (fm.ascent + fm.descent) / 2f
                canvas.drawText(majorNumber, rect.centerX(), baseline, textPaint)

                canvas.restoreToCount(save)
                canvas.drawRoundRect(rect, radius, radius, strokePaint)
            }

            override fun setAlpha(alpha: Int) {}
            override fun setColorFilter(colorFilter: android.graphics.ColorFilter?) {}
            @Deprecated("Deprecated in Java")
            override fun getOpacity(): Int = android.graphics.PixelFormat.TRANSLUCENT
        }
    }

    private fun createVectorGlyphDrawable(context: Context, isBack: Boolean): Drawable {
        val density = context.resources.displayMetrics.density
        val styleSnapshot = settings.style
        return object : Drawable() {
            private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                style = Paint.Style.STROKE
                strokeWidth = 2.0f * density
                strokeCap = Paint.Cap.ROUND
                strokeJoin = Paint.Join.ROUND
            }
            private val thinStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                style = Paint.Style.STROKE
                strokeWidth = 1.6f * density
            }
            private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                style = Paint.Style.FILL
            }

            override fun draw(canvas: Canvas) {
                val b = bounds
                val cx = b.exactCenterX()
                val cy = b.exactCenterY()
                val w = b.width().toFloat()
                val h = b.height().toFloat()
                if (isBack) {
                    if (styleSnapshot == SYSTEM_UPDATE_UI_STYLE_COLOROS) {
                        val left = cx - w * 0.28f
                        val right = cx + w * 0.28f
                        canvas.drawLine(left, cy, right, cy, paint)
                        canvas.drawLine(left, cy, left + w * 0.22f, cy - h * 0.22f, paint)
                        canvas.drawLine(left, cy, left + w * 0.22f, cy + h * 0.22f, paint)
                    } else {
                        val tipX = cx - w * 0.16f
                        val tailX = cx + w * 0.16f
                        paint.strokeWidth = (if (styleSnapshot == SYSTEM_UPDATE_UI_STYLE_IOS) 2.4f else 2.0f) * density
                        canvas.drawLine(tailX, cy - h * 0.30f, tipX, cy, paint)
                        canvas.drawLine(tipX, cy, tailX, cy + h * 0.30f, paint)
                    }
                } else {
                    if (styleSnapshot == SYSTEM_UPDATE_UI_STYLE_IOS) {
                        // Authentic iOS ellipsis.circle icon (horizontal 3 dots inside clean circle!)
                        val circleR = w * 0.44f
                        canvas.drawCircle(cx, cy, circleR, thinStroke)
                        val dotR = max(1.35f * density, w * 0.065f)
                        val gap = w * 0.21f
                        canvas.drawCircle(cx - gap, cy, dotR, dotPaint)
                        canvas.drawCircle(cx, cy, dotR, dotPaint)
                        canvas.drawCircle(cx + gap, cy, dotR, dotPaint)
                    } else {
                        val r = max(1.6f * density, w * 0.075f)
                        val gap = h * 0.26f
                        canvas.drawCircle(cx, cy - gap, r, dotPaint)
                        canvas.drawCircle(cx, cy, r, dotPaint)
                        canvas.drawCircle(cx, cy + gap, r, dotPaint)
                    }
                }
            }

            override fun setAlpha(alpha: Int) {
                paint.alpha = alpha
                thinStroke.alpha = alpha
                dotPaint.alpha = alpha
            }

            override fun setColorFilter(colorFilter: android.graphics.ColorFilter?) {
                paint.colorFilter = colorFilter
                thinStroke.colorFilter = colorFilter
                dotPaint.colorFilter = colorFilter
            }

            @Deprecated("Deprecated in Java")
            override fun getOpacity(): Int = android.graphics.PixelFormat.TRANSLUCENT
        }
    }

    companion object {
        private const val OVERLAY_TAG = "hc_system_update_ui_overlay"
    }
}

/**
 * Procedural atmospheric backdrop view rendering authentic ColorOS 17 glowing dual-sphere bokeh,
 * OneUI 9.0 centered blue-amber ambient aura, or pure clean iOS 26 grouped surface.
 */
private class AmbientBackdropView(context: Context) : View(context) {
    private var style: Int = SYSTEM_UPDATE_UI_STYLE_COLOROS
    private var isDark: Boolean = true
    private var backgroundMode: Int = UPDATER_BG_MODE_STYLE_DEFAULT
    private var pureColor: Int = Color.parseColor("#FF0E1020")
    private var ambientGlowEnabled: Boolean = true
    private var primaryColor: Int = 0
    private var secondaryColor: Int = 0
    private var intensity: Float = 1f

    private val basePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val orbPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    fun configure(
        style: Int,
        isDark: Boolean,
        backgroundMode: Int,
        pureColor: Int,
        ambientGlowEnabled: Boolean,
        primaryColor: Int,
        secondaryColor: Int,
        intensity: Float,
    ) {
        this.style = style
        this.isDark = isDark
        this.backgroundMode = backgroundMode
        this.pureColor = pureColor
        this.ambientGlowEnabled = ambientGlowEnabled
        this.primaryColor = primaryColor
        this.secondaryColor = secondaryColor
        this.intensity = intensity.coerceIn(0f, 2f)
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        if (backgroundMode == UPDATER_BG_MODE_PURE_COLOR) {
            canvas.drawColor(pureColor)
        } else {
            when (style) {
                SYSTEM_UPDATE_UI_STYLE_COLOROS -> {
                    basePaint.shader = LinearGradient(
                        0f, 0f, 0f, h,
                        intArrayOf(
                            Color.parseColor("#FF0B0A22"),
                            Color.parseColor("#FF1D184E"),
                            Color.parseColor("#FF251A50"),
                            Color.parseColor("#FF100E24"),
                        ),
                        floatArrayOf(0f, 0.36f, 0.72f, 1f),
                        Shader.TileMode.CLAMP,
                    )
                    canvas.drawRect(0f, 0f, w, h, basePaint)
                }
                SYSTEM_UPDATE_UI_STYLE_ONEUI -> {
                    canvas.drawColor(if (isDark) Color.parseColor("#FF1A1717") else Color.parseColor("#FFF3F3F5"))
                }
                else -> {
                    // Pure clean iOS 26 grouped background (#F2F2F7 light / #000000 dark)
                    canvas.drawColor(if (isDark) Color.parseColor("#FF000000") else Color.parseColor("#FFF2F2F7"))
                }
            }
        }

        if (!ambientGlowEnabled || intensity <= 0.01f) return

        when (style) {
            SYSTEM_UPDATE_UI_STYLE_COLOROS -> drawColorOsOrbs(canvas, w, h)
            SYSTEM_UPDATE_UI_STYLE_ONEUI -> drawOneUiAura(canvas, w, h)
            SYSTEM_UPDATE_UI_STYLE_IOS -> {
                // Authentic iOS 26 has a clean pure grouped background; only draw glow if user explicitly chose custom glow colors
                if (primaryColor != 0 || secondaryColor != 0) {
                    val baseAlpha = if (isDark) 58f else 32f
                    if (primaryColor != 0) drawRadialOrb(canvas, w * 0.5f, h * 0.24f, w * 0.56f, primaryColor, (baseAlpha * intensity).roundToInt())
                    if (secondaryColor != 0) drawRadialOrb(canvas, w * 0.72f, h * 0.32f, w * 0.42f, secondaryColor, ((baseAlpha * 0.7f) * intensity).roundToInt())
                }
            }
        }
    }

    private fun drawColorOsOrbs(canvas: Canvas, w: Float, h: Float) {
        val c1 = if (primaryColor != 0) primaryColor else Color.parseColor("#FF9364FF")
        val c2 = if (secondaryColor != 0) secondaryColor else Color.parseColor("#FFFF6A24")
        drawRadialOrb(canvas, w * 0.80f, h * 0.56f, w * 0.62f, c1, (190 * intensity).roundToInt())
        drawRadialOrb(canvas, w * 0.84f, h * 0.65f, w * 0.44f, c2, (225 * intensity).roundToInt())
        drawRadialOrb(canvas, w * 0.16f, h * 0.74f, w * 0.52f, c2, (215 * intensity).roundToInt())
        drawRadialOrb(canvas, w * 0.48f, h * 0.46f, w * 0.58f, Color.parseColor("#FFC29BFF"), (115 * intensity).roundToInt())
    }

    private fun drawOneUiAura(canvas: Canvas, w: Float, h: Float) {
        val cBlue = if (primaryColor != 0) primaryColor else Color.parseColor("#FF2452F5")
        val cAmber = if (secondaryColor != 0) secondaryColor else Color.parseColor("#FFB0642A")
        val baseAlpha = if (isDark) 135f else 75f
        drawRadialOrb(canvas, w * 0.56f, h * 0.44f, w * 0.46f, cBlue, (baseAlpha * intensity).roundToInt())
        drawRadialOrb(canvas, w * 0.44f, h * 0.54f, w * 0.44f, cAmber, ((baseAlpha * 0.92f) * intensity).roundToInt())
    }

    private fun drawRadialOrb(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        radius: Float,
        color: Int,
        peakAlpha: Int,
    ) {
        val a = peakAlpha.coerceIn(0, 255)
        if (a <= 0) return
        val r = Color.red(color)
        val g = Color.green(color)
        val b = Color.blue(color)
        orbPaint.shader = RadialGradient(
            cx, cy, max(1f, radius),
            intArrayOf(
                Color.argb(a, r, g, b),
                Color.argb((a * 0.45f).roundToInt(), r, g, b),
                Color.argb(0, r, g, b),
            ),
            floatArrayOf(0f, 0.52f, 1f),
            Shader.TileMode.CLAMP,
        )
        canvas.drawCircle(cx, cy, radius, orbPaint)
    }
}
