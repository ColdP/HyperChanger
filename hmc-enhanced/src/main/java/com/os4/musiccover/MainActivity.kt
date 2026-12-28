// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 zyl6932 (HyperMusicCover, https://github.com/zyl6932/HyperMusicCover)
// Modifications Copyright (C) 2026 Lewewe (HyperMusicCover-Enhanced, https://github.com/Lewewe/HyperMusicCover-Enhanced)
package com.os4.musiccover

import android.content.Context
import android.content.Intent
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.ViewTreeObserver
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.core.animate
import androidx.compose.foundation.MutatePriority
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.ui.draw.alpha
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.shadow
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.width
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.os4.musiccover.ui.component.PagerNavigationSpringSpec
import com.os4.musiccover.ui.component.liquid.IosLiquidGlassNavigationBar
import com.os4.musiccover.ui.screen.experiments.ExperimentsPageView
import com.os4.musiccover.ui.screen.experiments.ExperimentsUnlock
import androidx.compose.runtime.collectAsState
import com.os4.musiccover.ui.screen.about.AboutPageContent
import com.os4.musiccover.ui.screen.features.FeaturesPageView
import com.os4.musiccover.ui.screen.home.HomePageView
import com.os4.musiccover.ui.screen.settings.SettingsPageView
import com.os4.musiccover.ui.theme.AppTheme
import com.os4.musiccover.ui.util.LocalHasPopupHost
import com.os4.musiccover.ui.util.LocalPopupBackdrop
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.NavigationBar
import top.yukonga.miuix.kmp.basic.VerticalDivider
import top.yukonga.miuix.kmp.basic.NavigationRailItem
import top.yukonga.miuix.kmp.basic.NavigationBarItem
import top.yukonga.miuix.kmp.basic.NavigationItem
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.blur.BlendColorEntry
import top.yukonga.miuix.kmp.blur.BlurDefaults
import top.yukonga.miuix.kmp.blur.LayerBackdrop
import top.yukonga.miuix.kmp.glass.GlassNavigationBar
import top.yukonga.miuix.kmp.glass.GlassNavigationBarDefaults
import top.yukonga.miuix.kmp.glass.glassPanel
import top.yukonga.miuix.kmp.material.GlassShadows
import top.yukonga.miuix.kmp.material.GlassShape
import top.yukonga.miuix.kmp.glass.GlassNavigationItem
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.blur.rememberLayerBackdrop
import top.yukonga.miuix.kmp.blur.textureBlur
import top.yzc26623.hyperliquidglass.compose.GlassBackdropState
import top.yzc26623.hyperliquidglass.compose.glassBackdrop
import top.yzc26623.hyperliquidglass.compose.rememberGlassBackdrop
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.symbol.toImageVector
import top.yukonga.miuix.kmp.icon.symbol.GridView
import com.os4.musiccover.ui.screen.extensions.ExtensionsPageView
import com.os4.musiccover.ui.screen.extensions.HyperStanzaModel
import com.os4.musiccover.ui.screen.extensions.HyperCanvasModel
import com.os4.musiccover.ui.screen.extensions.HyperImmersiveModel
import com.os4.musiccover.ui.screen.extensions.HyperRearModel
import top.yukonga.miuix.kmp.icon.symbol.HomeScreen
import top.yukonga.miuix.kmp.icon.symbol.Info
import top.yukonga.miuix.kmp.icon.symbol.Settings
import top.yukonga.miuix.kmp.icon.symbol.Tune
import top.yukonga.miuix.kmp.icon.symbol.VerticalSplit
import top.yukonga.miuix.kmp.theme.ColorSchemeMode
import top.yukonga.miuix.kmp.theme.MiuixTheme

class MainActivity : ComponentActivity() {

    override fun attachBaseContext(newBase: Context) {
        val language = LocaleHelper.getSavedLanguage(newBase)
        super.attachBaseContext(LocaleHelper.wrapContext(newBase, language))
    }

    /** Set once the first composition has run, so the splash can hand over to real content. */
    @Volatile
    private var uiReady = false

    /**
     * Bumped every time this activity comes back to the front, read as a `remember` key in
     * `setContent` below, and handed to the home page as its resume signal.
     *
     * The theme screen is an activity of its own - the house pattern for a sub-screen - so it
     * saves what it changes while this one is stopped, and the settings this page holds were read
     * in `onCreate`. Coming home from a theme change without re-reading them would leave the app
     * drawn in the theme it had on the way out, until the next cold start.
     *
     * The home page reads it for the other half of the same moment: the module can be enabled,
     * disabled or restarted while the app is away, and a page that is up when the app comes back
     * re-asks rather than keeping the answer it had (HomePageView).
     */
    private var settingsEpoch by mutableStateOf(0)

    override fun onResume() {
        super.onResume()
        settingsEpoch++
    }

    /**
     * On a tablet the theme screen opens beside this one, so this activity never pauses and
     * onResume never re-reads what it saved. Re-read on every write to the settings instead.
     */
    private var prefsEpoch by mutableStateOf(0)
    private val prefsListener =
        android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> prefsEpoch++ }

    override fun onDestroy() {
        getSharedPreferences(AppSettings.PREFS_NAME, MODE_PRIVATE)
            .unregisterOnSharedPreferenceChangeListener(prefsListener)
        super.onDestroy()
    }

    /**
     * Deliberately not applied the moment the theme setting changes: it is a configuration
     * change, so the activity is recreated and the switch visibly jumps. Doing it once the app
     * is off screen gets the same result - the splash is right on the next launch - with nobody
     * watching the recreate.
     */
    override fun onStop() {
        super.onStop()
        AppNightMode.apply(this, AppSettings.load(this).themeMode)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        LsposedService.init(this)
        enableEdgeToEdge()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isNavigationBarContrastEnforced = false
        }

        val savedSettings = AppSettings.load(this)
        getSharedPreferences(AppSettings.PREFS_NAME, MODE_PRIVATE)
            .registerOnSharedPreferenceChangeListener(prefsListener)
        com.os4.musiccover.HostEmbed.embedded =
            intent?.getBooleanExtra(com.os4.musiccover.HostEmbed.EXTRA_EMBEDDED, false) == true

        // Merged into HyperChanger (BuildConfig.LEGACY=false): the standalone setup wizard is
        // not part of the host flow. Mark it done so the embedded settings open directly; the
        // wizard Activity stays available from inside HMCE pages if ever needed.
        if (com.os4.musiccover.BuildConfig.LEGACY) {
            if (savedInstanceState == null && !SetupActivity.isDone(this)) {
                startActivity(Intent(this, SetupActivity::class.java))
            }
        } else if (savedInstanceState == null) {
            runCatching { SetupActivity.markDone(this) }
        }

        // Two halves of the same fix for the white flash on launch: paint the window with the
        // colour the UI is about to draw on, and keep the system splash up until it has drawn.
        LaunchBackground.peek(this, savedSettings.themeMode)?.let {
            window.setBackgroundDrawable(ColorDrawable(it))
        }
        // And the third: the splash's own background is a theme attribute, resolved before any
        // of this runs, so it can only be steered through the configuration. Normally a no-op -
        // it only does anything the first launch after the theme mode changes.
        AppNightMode.apply(this, savedSettings.themeMode)
        // Show the UI as soon as Compose is ready, without an icon-animation delay.
        holdSplashUntilContentIsReady()

        setContent {
            // Re-read on the way back from the theme screen, which saves its own changes while
            // this activity is stopped. Keyed on the epoch so the values follow it, and nothing
            // else does - the pager keeps its page and every other page keeps its state.
            val settings = remember(settingsEpoch, prefsEpoch) { AppSettings.load(this@MainActivity) }
            var themeMode by remember(settingsEpoch, prefsEpoch) {
                mutableStateOf(
                    try {
                        ColorSchemeMode.valueOf(settings.themeMode)
                    } catch (_: Exception) {
                        ColorSchemeMode.System
                    }
                )
            }
            var isFloatingNavbar by remember(settingsEpoch, prefsEpoch) { mutableStateOf(settings.isFloatingNavbar) }
            var isLiquidGlass by remember(settingsEpoch, prefsEpoch) { mutableStateOf(settings.isLiquidGlass) }
            var isBlurEnabled by remember(settingsEpoch, prefsEpoch) { mutableStateOf(settings.isBlurEnabled) }

            fun persistState() {
                AppSettings.save(
                    this@MainActivity,
                    AppSettings(
                        themeMode = themeMode.name,
                        isFloatingNavbar = isFloatingNavbar,
                        isLiquidGlass = isLiquidGlass,
                        isBlurEnabled = isBlurEnabled,
                        language = LocaleHelper.getSavedLanguage(this@MainActivity).code,
                    )
                )
            }

            AppTheme(themeMode = themeMode) {
                // What the pages actually draw on. Recording it here is what lets the next cold
                // start paint the same colour before Compose exists - including the Monet modes
                // and a theme forced against the system's.
                val surface = MiuixTheme.colorScheme.surface
                LaunchedEffect(surface, themeMode) {
                    LaunchBackground.remember(this@MainActivity, themeMode.name, surface.toArgb())
                    uiReady = true
                }
                MainScreen(
                    // The icon menu's Settings item lands on Features.
                    startPage = if (intent?.action == ACTION_FEATURES) 1 else 0,
                    themeMode = themeMode,
                    isFloatingNavbar = isFloatingNavbar,
                    isLiquidGlass = isLiquidGlass,
                    isBlurEnabled = isBlurEnabled,
                    resumeKey = settingsEpoch,
                    onThemeModeChange = { themeMode = it; persistState() },
                    onFloatingNavbarChange = { isFloatingNavbar = it; persistState() },
                    onLiquidGlassChange = { isLiquidGlass = it; persistState() },
                    onBlurEnabledChange = { isBlurEnabled = it; persistState() },
                )
            }
        }
    }

    /**
     * Android 12+ shows a splash screen on a cold start and takes it away as soon as the app
     * draws its first frame - which, with Compose, is an empty window. Refusing that first draw
     * until the content is composed keeps the splash up instead, so the launch goes straight
     * from the splash to the UI with nothing blank in between.
     *
     * The timeout is the escape hatch: a launch must never be held hostage by a composition that
     * is slower than expected, so past it the window is shown with whatever it has.
     */
    private fun holdSplashUntilContentIsReady() {
        val content = findViewById<View>(android.R.id.content)
        content.viewTreeObserver.addOnPreDrawListener(
            object : ViewTreeObserver.OnPreDrawListener {
                override fun onPreDraw(): Boolean {
                    // Cancelling the draw makes ViewRootImpl schedule another traversal, so this
                    // re-asks every frame on its own until the UI is ready.
                    if (!uiReady) return false
                    content.viewTreeObserver.removeOnPreDrawListener(this)
                    return true
                }
            }
        )
        content.postDelayed({ uiReady = true }, SPLASH_HOLD_MAX_MS)
    }

    private companion object {
        const val SPLASH_HOLD_MAX_MS = 1500L
    }
}

/** What the home screen icon's Settings item sends. */
private const val ACTION_FEATURES = "com.os4.musiccover.action.FEATURES"

@Composable
private fun MainScreen(
    startPage: Int,
    themeMode: ColorSchemeMode,
    isFloatingNavbar: Boolean,
    isLiquidGlass: Boolean,
    isBlurEnabled: Boolean,
    resumeKey: Int,
    onThemeModeChange: (ColorSchemeMode) -> Unit,
    onFloatingNavbarChange: (Boolean) -> Unit,
    onLiquidGlassChange: (Boolean) -> Unit,
    onBlurEnabledChange: (Boolean) -> Unit,
) {
    val context = LocalContext.current
    // The A/B tab only exists once unlocked from About (ExperimentsUnlock).
    val abUnlocked by remember { ExperimentsUnlock.state(context) }.collectAsState()
    val pageCount = if (abUnlocked == true) 6 else 5
    val embedded = com.os4.musiccover.HostEmbed.embedded
    // Embedded in HyperChanger: land on Features (page 1); standalone keeps its action default.
    val initialPage = if (embedded) 1 else startPage
    val pagerState = rememberPagerState(initialPage = initialPage, pageCount = { pageCount })
    var selectedIndex by remember { mutableIntStateOf(initialPage) }
    var isNavigating by remember { mutableStateOf(false) }
    var navJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    val scope = rememberCoroutineScope()
    val extensionResources = androidx.compose.ui.platform.LocalResources.current
    val canvas = remember(context, extensionResources, scope) { HyperCanvasModel(context, extensionResources, scope) }
    val standby = remember(context, scope) { HyperImmersiveModel(context, scope) }
    val rear = remember(context, scope) { HyperRearModel(context, scope) }
    val alive = remember(context, scope) { HyperStanzaModel(context, scope) }
    LaunchedEffect(canvas, standby, rear, alive) {
        canvas.release.refreshLocal(context)
        standby.release.refreshLocal(context)
        rear.release.refreshLocal(context)
        alive.release.refreshLocal(context)
    }
    val allItems = listOf(
        stringResource(R.string.tab_home),
        stringResource(R.string.tab_features),
        stringResource(R.string.tab_extensions),
        stringResource(R.string.tab_settings),
        stringResource(R.string.tab_about),
        stringResource(R.string.tab_experiments),
    ).take(pageCount)
    // Remembered: a symbol is turned into a vector path by toImageVector, not looked up.
    val allIcons = remember {
        listOf(MiuixIcons.Symbol.HomeScreen, MiuixIcons.Symbol.Tune, MiuixIcons.Symbol.GridView,
            MiuixIcons.Symbol.Settings, MiuixIcons.Symbol.Info, MiuixIcons.Symbol.VerticalSplit)
            .map { it.toImageVector() }
    }.take(pageCount)
    // HyperChanger embedded mode exposes only Features (1) and Settings (3). Home holds donation /
    // update / migration cards, Extensions downloads add-ons and About holds credits/license; those
    // remain available in the standalone app. The pager keeps its original page indices, so the
    // navigation bars map their visible position back through [visiblePages].
    // Host mode ships the Features page only: the Settings tab and its global prefs are hidden
    // (theme/language follow the host/system); each feature still opens its own sub-screen.
    val visiblePages = if (embedded) listOf(1) else allItems.indices.toList()
    val items = visiblePages.map { allItems[it] }
    val icons = visiblePages.map { allIcons[it] }
    val navSelected = visiblePages.indexOf(selectedIndex).coerceAtLeast(0)

    /**
     * One flag per page rather than one counter shared by all pages.
     *
     * The pages re-ask the module when they come to the front, and a single counter bumped on
     * every tab change made that *every* page: a tap re-composed and re-queried the pages nobody
     * asked about, in the same frames the transition was trying to fill, and one of those queries
     * is an ordered broadcast into SystemUI.
     *
     * `derivedStateOf` is what keeps it to the one page. Reading `pagerState.currentPage` from
     * the page would make every page a subscriber to every page change; comparing it here and
     * publishing only the answer means a page hears about it exactly when its own answer flips.
     * The lambdas are remembered so the parameter is the same instance every recomposition -
     * otherwise every page is unskippable and the split buys nothing.
     */
    val onHomePage = remember { derivedStateOf { pagerState.currentPage == 0 } }
    val onAboutPage = remember { derivedStateOf { pagerState.currentPage == 4 } }
    val isHomeCurrent: () -> Boolean = remember(onHomePage) { { onHomePage.value } }
    val isAboutCurrent: () -> Boolean = remember(onAboutPage) { { onAboutPage.value } }

    LaunchedEffect(pagerState.currentPage) {
        if (!isNavigating && selectedIndex != pagerState.currentPage) {
            selectedIndex = pagerState.currentPage
        }
    }

    val surfaceColor = MiuixTheme.colorScheme.surface
    val backdrop = rememberLayerBackdrop(backgroundColor = surfaceColor)
    val navBarMode = if (!isFloatingNavbar) 0 else if (!isLiquidGlass) 1 else 2
    // The liquid bar records the pages for its own glass; the other bars sample miuix's layer.
    val glass = rememberGlassBackdrop()

    fun goToPage(index: Int) {
        if (index == selectedIndex) return
        navJob?.cancel()
        selectedIndex = index
        isNavigating = true
        navJob = scope.launch {
            val myJob = coroutineContext.job
            try {
                pagerState.scroll(MutatePriority.UserInput) {
                    val layoutInfo = pagerState.layoutInfo
                    val pageSize = layoutInfo.pageSize + layoutInfo.pageSpacing
                    val currentDistanceInPages =
                        index - pagerState.currentPage - pagerState.currentPageOffsetFraction
                    val scrollPixels = currentDistanceInPages * pageSize
                    var previousValue = 0f
                    animate(
                        initialValue = 0f,
                        targetValue = scrollPixels,
                        animationSpec = PagerNavigationSpringSpec,
                    ) { currentValue, _ ->
                        previousValue += scrollBy(currentValue - previousValue)
                    }
                }
                if (pagerState.currentPage != index) {
                    pagerState.scrollToPage(index)
                }
            } finally {
                if (navJob == myJob) {
                    isNavigating = false
                    if (pagerState.currentPage != index) {
                        selectedIndex = pagerState.currentPage
                    }
                }
            }
        }
    }

    // Back goes to the first page before it leaves the app, the way KernelSU's does: enabled
    // only off the first page, so on the first one the system handles it as usual. Going through
    // goToPage rather than the pager directly means back and tapping the tab are the same
    // action, down to the refresh the pages do when they come to the front.
    // Embedded mode only ever sits on Features(1)/Settings(3), so it is always off the hidden
    // Home page and the handler stays enabled. On Features it finishes back to HyperChanger; on
    // Settings it first returns to Features. Standalone keeps the original Home-first behaviour.
    BackHandler(enabled = selectedIndex != 0) {
        if (embedded) {
            if (pagerState.currentPage == 3) goToPage(1)
            else (context as? android.app.Activity)?.finish()
        } else {
            goToPage(0)
        }
    }

    // A tablet held sideways gets the side rail HyperOS's own tablet apps use; anything else keeps the bottom bar.
    // Asks the screen, not this window, so the rail stays when a sub-page splits the window in half.
    androidx.compose.ui.platform.LocalConfiguration.current // recompose on rotation
    val screen = context.getSystemService(android.view.WindowManager::class.java).maximumWindowMetrics.bounds
    val density = context.resources.displayMetrics.density
    val useRail = screen.width() > screen.height() && minOf(screen.width(), screen.height()) / density >= 600
    val railItems: @Composable () -> Unit = {
        items.forEachIndexed { index, label ->
            val page = visiblePages[index]
            NavigationRailItem(
                selected = navSelected == index,
                onClick = { goToPage(page) },
                icon = icons[index],
                label = label,
                // miuix's rail draws every item alike; dim the others the way the bottom bar does.
                modifier = Modifier.alpha(if (navSelected == index) 1f else .5f),
            )
        }
    }
    val floatingRail = useRail && navBarMode != 0
    Box(Modifier.fillMaxSize()) {
    // Both rails sit over the pages rather than beside them, so a page's own background (About's)
    // can run under them; every other page keeps clear of the rail with this much at its start.
    val railPad = if (embedded || !useRail) 0.dp else if (floatingRail) 100.dp else 81.dp
    CompositionLocalProvider(
        LocalHasPopupHost provides true,
        LocalPopupBackdrop provides if (isBlurEnabled) backdrop else null,
    ) {
    Row(Modifier.fillMaxSize()) {
    Scaffold(
        modifier = Modifier.weight(1f),
        bottomBar = {
            if (!embedded && !useRail) BottomNavigationBar(
                mode = navBarMode,
                items = items,
                icons = icons,
                selectedIndex = navSelected,
                backdrop = backdrop,
                glass = glass,
                blurActive = isBlurEnabled,
                onItemSelected = { index -> goToPage(visiblePages[index]) },
            )
        }
    ) { globalPadding ->
        val navBarHeight = globalPadding.calculateBottomPadding()
        Box(
            modifier = Modifier
                .fillMaxSize()
                // Gated on the setting, not just on the bar that samples it. Recording a layer
                // is a second render of everything inside it, and with blur off nothing was
                // reading this one - the bar had already switched to its opaque colour.
                .then(when {
                    !isBlurEnabled -> Modifier
                    navBarMode == 2 -> Modifier.glassBackdrop(glass)
                    else -> Modifier.layerBackdrop(backdrop)
                })
                .background(surfaceColor)
        ) {
            HorizontalPager(
                state = pagerState,
                beyondViewportPageCount = if (embedded) 0 else 1,
                overscrollEffect = null,
                // Embedded mode hides Home/Extensions/About; block swipe so they cannot be reached.
                userScrollEnabled = !embedded,
                modifier = Modifier.fillMaxSize(),
            ) { page ->
                Box(Modifier.padding(start = if (page == 4) 0.dp else railPad)) {
                when (page) {
                    0 -> HomePageView(
                        isBlurEnabled = isBlurEnabled,
                        isCurrent = isHomeCurrent,
                        resumeKey = resumeKey,
                        extraBottomPadding = navBarHeight,
                    )

                    1 -> FeaturesPageView(
                        isBlurEnabled = isBlurEnabled,
                        extraBottomPadding = navBarHeight,
                        onSettingsTab = { if (!embedded) goToPage(3) },
                    )

                    2 -> ExtensionsPageView(
                        canvas = canvas,
                        standby = standby,
                        rear = rear,
                        alive = alive,
                        isBlurEnabled = isBlurEnabled,
                        isCurrent = pagerState.settledPage == 2 && !pagerState.isScrollInProgress,
                        extraBottomPadding = navBarHeight,
                    )

                    3 -> SettingsPageView(
                        isBlurEnabled = isBlurEnabled,
                        extraBottomPadding = navBarHeight,
                    )

                    4 -> AboutPageContent(
                        openLicensePage = {
                            context.startActivity(Intent(context, LicenseActivity::class.java))
                        },
                        openCreditsPage = {
                            context.startActivity(Intent(context, CreditsActivity::class.java))
                        },
                        isBlurEnabled = isBlurEnabled,
                        isCurrent = isAboutCurrent,
                        extraBottomPadding = navBarHeight,
                        extraStartPadding = railPad,
                    )
                    5 -> ExperimentsPageView(
                        isBlurEnabled = isBlurEnabled,
                        isCurrent = pagerState.currentPage == 5,
                        resumeKey = resumeKey,
                        extraBottomPadding = navBarHeight,
                    )
                }
                }
            }
        }
    }
    }
    }
    // miuix's NavigationRail scrolls its items from the top; this one centres them.
    if (!embedded && useRail && !floatingRail) Row(Modifier.fillMaxHeight()) {
        Column(
            Modifier.fillMaxHeight().width(80.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) { railItems() }
        VerticalDivider()
    }
    // The floating bar on a tablet: a pill on the left, centred top to bottom. Drawn over the
    // page's backdrop, as the bottom bar is, so the glass has the page's surface behind it and
    // not the window's empty edge, which the lens pulled in as a black rim.
    if (!embedded && floatingRail) Box(
        Modifier.fillMaxHeight().padding(start = 16.dp),
        contentAlignment = Alignment.Center,
    ) {
        val pill = RoundedCornerShape(36.dp)
        if (navBarMode == 2) IosLiquidGlassNavigationBar(
            vertical = true,
            items = List(items.size) { i -> NavigationItem(items[i], icons[i]) },
            selectedIndex = navSelected,
            onItemClick = { pos -> goToPage(visiblePages[pos]) },
            backdrop = glass,
            isBlurActive = isBlurEnabled,
        ) else Column(
            Modifier
                // The rail's items fill the width they are given.
                .width(80.dp)
                // The bottom glass bar's material on a vertical pill. miuix's GlassNavigationRail
                // is a 250dp sidebar that folds into a button, a different layout from this one.
                .glassPanel(
                    backdrop = if (isBlurEnabled) backdrop else null,
                    shape = GlassShape(36.dp),
                    material = GlassNavigationBarDefaults.material(),
                    stroke = GlassNavigationBarDefaults.stroke(),
                    shadow = GlassShadows.Float,
                    // As the bottom glass bar: shading lights the body up, a grey slab in dark mode.
                    shading = false,
                    fallback = Modifier.background(MiuixTheme.colorScheme.surfaceContainer, pill),
                )
                .padding(vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            items.forEachIndexed { index, label ->
                GlassRailItem(navSelected == index, { goToPage(visiblePages[index]) }, icons[index], label)
            }
        }
    }
    }
}

/** A floating rail destination drawn like the glass bottom bar's: one capsule marks the current one. */
@Composable
private fun GlassRailItem(selected: Boolean, onClick: () -> Unit, icon: androidx.compose.ui.graphics.vector.ImageVector, label: String) {
    val color = MiuixTheme.colorScheme.onSurface
    Column(
        Modifier
            .padding(horizontal = 6.dp, vertical = 2.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(24.dp))
            .background(if (selected) GlassNavigationBarDefaults.indicatorColor() else Color.Transparent)
            .clickable(role = Role.Tab, onClick = onClick)
            .semantics { this.selected = selected }
            .padding(vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        top.yukonga.miuix.kmp.basic.Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(26.dp))
        top.yukonga.miuix.kmp.basic.Text(label, color = color, fontSize = 12.sp, maxLines = 1)
    }
}

@Composable
private fun BottomNavigationBar(
    mode: Int,
    items: List<String>,
    icons: List<androidx.compose.ui.graphics.vector.ImageVector>,
    selectedIndex: Int,
    backdrop: LayerBackdrop?,
    glass: GlassBackdropState,
    blurActive: Boolean,
    onItemSelected: (Int) -> Unit,
) {
    when (mode) {
        2 -> {
            val navigationItems = remember(items, icons) {
                List(items.size) { i -> NavigationItem(items[i], icons[i]) }
            }
            IosLiquidGlassNavigationBar(
                items = navigationItems,
                selectedIndex = selectedIndex,
                onItemClick = onItemSelected,
                backdrop = glass,
                isBlurActive = blurActive,
            )
        }

        1 -> {
            // HyperOS 4's floating bar. With blur off it gets no backdrop and draws its own fill.
            val glassItems = remember(items, icons) {
                List(items.size) { i -> GlassNavigationItem(icon = icons[i], label = items[i]) }
            }
            // The bar splits its width evenly and its captions are sized in dp. On a ~376dp phone
            // (MIX Flip) six items leave "Extensions" too little room and it wraps, so a narrow
            // screen draws the whole bar at 90%: same layout, the captions fit on one line.
            val density = LocalDensity.current
            val narrow = androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp < 400
            CompositionLocalProvider(
                LocalDensity provides if (narrow) Density(density.density * .9f, density.fontScale) else density,
            ) {
                GlassNavigationBar(
                    items = glassItems,
                    selectedIndex = selectedIndex,
                    onSelect = onItemSelected,
                    backdrop = if (blurActive) backdrop else null,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = if (narrow) 8.dp else 16.dp),
                )
            }
        }

        else -> {
            val barColor = if (blurActive) Color.Transparent else MiuixTheme.colorScheme.surface
            Box(
                modifier = Modifier
                    .then(
                        if (blurActive && backdrop != null) {
                            Modifier.textureBlur(
                                backdrop = backdrop,
                                shape = RectangleShape,
                                blurRadius = 25f,
                                colors = BlurDefaults.blurColors(
                                    blendColors = listOf(
                                        BlendColorEntry(color = MiuixTheme.colorScheme.surface.copy(0.5f)),
                                    ),
                                ),
                            )
                        } else {
                            Modifier
                        }
                    )
                    .background(barColor)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {},
                    )
            ) {
                NavigationBar(color = barColor) {
                    items.forEachIndexed { index, label ->
                        NavigationBarItem(
                            selected = selectedIndex == index,
                            onClick = { onItemSelected(index) },
                            icon = icons[index],
                            label = label,
                            enabled = true
                        )
                    }
                }
            }
        }
    }
}
