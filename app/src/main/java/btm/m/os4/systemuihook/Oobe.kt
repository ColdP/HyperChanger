package btm.m.os4.systemuihook

import android.content.Context
import android.os.Build
import androidx.activity.BackEventCompat
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.libxposed.service.XposedService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.ui.state.ToggleableState
import btm.m.liquidglass.hook.DampedDragAnimation
import btm.m.liquidglass.hook.InteractiveHighlight
import top.yukonga.miuix.kmp.basic.*
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Camera2
import top.yukonga.miuix.kmp.icon.symbol.ChevronBackward
import top.yukonga.miuix.kmp.icon.symbol.ChevronForward
import top.yukonga.miuix.kmp.icon.symbol.Close1
import top.yukonga.miuix.kmp.icon.symbol.ControlCenter
import top.yukonga.miuix.kmp.icon.symbol.LockScreen
import top.yukonga.miuix.kmp.icon.symbol.Next
import top.yukonga.miuix.kmp.icon.symbol.NotificationsStatusBar
import top.yukonga.miuix.kmp.symbol.VariableSymbol
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import btm.m.os4.systemuihook.InterfaceArrowPreference as ArrowPreference
import btm.m.os4.systemuihook.InterfaceSwitchPreference as SwitchPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme
import com.kyant.backdrop.backdrops.LayerBackdrop
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.vibrancy
import com.kyant.backdrop.shadow.Shadow
import top.yukonga.miuix.kmp.blur.layerBackdrop as miuixLayerBackdrop
import top.yukonga.miuix.kmp.blur.rememberLayerBackdrop as rememberMiuixLayerBackdrop
import top.yukonga.miuix.kmp.glass.GlassTopAppBarDefaults
import top.yukonga.miuix.kmp.glass.glassPanel
import top.yukonga.miuix.kmp.material.GlassShadows
import top.yukonga.miuix.kmp.material.GlassShape
import kotlinx.coroutines.CancellationException
import kotlin.math.abs
import kotlin.math.sin
import kotlin.random.Random

private const val BRAND_BLUE = 0xFF0088FF
private const val OOBE_PREDICTIVE_BACK_MAX_PROGRESS = .8f
private val OobePagerPages = listOf(OobePage.FEATURES, OobePage.PREPARATION, OobePage.AGREEMENTS, OobePage.APPEARANCE)

private enum class OobePage { WELCOME, FEATURES, PREPARATION, AGREEMENTS, APPEARANCE, COMPLETE }
internal enum class LegalPage { AGREEMENT, DISCLAIMER, PRIVACY }
private data class OobeDestination(val page: OobePage, val legalPage: LegalPage? = null)

@Composable
internal fun OobeFlow(
    service: XposedService?,
    themeMode: String,
    onThemeModeChanged: (String) -> Unit,
    appThemeStore: AppThemeSettingsStore,
    onLanguageChanged: () -> Unit,
    onFinished: () -> Unit,
) {
    val serviceConnected = service != null
    var page by rememberSaveable { mutableStateOf(OobePage.WELCOME) }
    var completionVisit by remember { mutableIntStateOf(0) }
    var legalPage by remember { mutableStateOf<LegalPage?>(null) }
    var agreementsAccepted by remember { mutableStateOf(false) }
    var captchaVerified by remember { mutableStateOf(false) }
    var showCaptcha by remember { mutableStateOf(false) }
    var navigatingForward by remember { mutableStateOf(true) }
    var predictiveHandoffDestination by remember { mutableStateOf<OobeDestination?>(null) }
    val captcha = remember { (100000..999999).random().toString() }
    val os = remember { OsCompatibility.versionCode() }
    val android = remember { Build.VERSION.RELEASE.substringBefore('.').toIntOrNull() }
    val preparationCanContinue = os.isNotBlank() && android != null && android > 15
    val background = if (MiuixTheme.colorScheme.background.luminance() < .5f) Color.Black else MiuixTheme.colorScheme.surface
    val pagerBackdrop = rememberLayerBackdrop()
    val pagerMiuixBackdrop = rememberMiuixLayerBackdrop(backgroundColor = background)
    val go: (OobePage) -> Unit = { next ->
        if (next == OobePage.COMPLETE && page != OobePage.COMPLETE) completionVisit++
        navigatingForward = next.ordinal >= page.ordinal
        predictiveHandoffDestination = null
        page = next
    }
    val canNavigateBack = page != OobePage.WELCOME || legalPage != null
    val navigateBack: () -> Unit = {
        navigatingForward = false
        if (legalPage != null) legalPage = null else go(OobePage.entries[page.ordinal - 1])
    }
    val pagerIndex = OobePagerPages.indexOf(page)
    val showPagerChrome = legalPage == null && pagerIndex >= 0
    val canGoNext = when (page) {
        OobePage.PREPARATION -> preparationCanContinue
        OobePage.AGREEMENTS -> agreementsAccepted
        OobePage.FEATURES, OobePage.APPEARANCE -> true
        else -> false
    }
    val goPrevious: () -> Unit = {
        navigatingForward = false
        predictiveHandoffDestination = null
        if (legalPage != null) legalPage = null
        else if (page.ordinal > 0) go(OobePage.entries[page.ordinal - 1])
    }
    val goNext: () -> Unit = {
        if (canGoNext && page.ordinal < OobePage.entries.lastIndex) go(OobePage.entries[page.ordinal + 1])
    }
    val renderDestination: @Composable (OobeDestination) -> Unit = { destination ->
        destination.legalPage?.let { legal ->
            LegalDocumentPage(legal, captcha) {
                navigatingForward = false
                predictiveHandoffDestination = null
                legalPage = null
            }
        } ?: when (destination.page) {
            OobePage.WELCOME -> WelcomePage { go(OobePage.FEATURES) }
            OobePage.FEATURES -> FeaturesPage()
            OobePage.PREPARATION -> PreparationPage(serviceConnected, onLanguageChanged)
            OobePage.AGREEMENTS -> AgreementsPage(
                accepted = agreementsAccepted,
                captchaVerified = captchaVerified,
                captcha = captcha,
                showCaptcha = showCaptcha,
                open = {
                    navigatingForward = true
                    predictiveHandoffDestination = null
                    legalPage = it
                },
                requestVerification = { showCaptcha = true },
                dismissVerification = { showCaptcha = false },
                verificationConfirmed = { captchaVerified = true; showCaptcha = false },
                toggleAcceptance = { agreementsAccepted = !agreementsAccepted },
            )
            OobePage.APPEARANCE -> AppearancePreferencesPage(service, themeMode, onThemeModeChanged, appThemeStore)
            OobePage.COMPLETE -> CompletePage(completionVisit, { go(OobePage.APPEARANCE) }, onFinished)
        }
    }
    val currentDestination = OobeDestination(page, legalPage)
    val predictiveProgress = remember { Animatable(0f) }
    val predictivePreviewBlur = remember { Animatable(14f) }
    var predictivePreview by remember { mutableStateOf<OobeDestination?>(null) }
    var predictiveSwipeEdge by remember { mutableIntStateOf(BackEventCompat.EDGE_LEFT) }
    var predictiveGestureActive by remember { mutableStateOf(false) }

    PredictiveBackHandler(enabled = canNavigateBack) { events ->
        predictivePreviewBlur.snapTo(14f)
        predictivePreview = if (legalPage != null) {
            OobeDestination(page)
        } else {
            OobeDestination(OobePage.entries[page.ordinal - 1])
        }
        predictiveGestureActive = true
        try {
            events.collect { event ->
                predictiveSwipeEdge = event.swipeEdge
                predictiveProgress.snapTo(
                    event.progress.coerceAtMost(OOBE_PREDICTIVE_BACK_MAX_PROGRESS),
                )
                predictivePreviewBlur.snapTo(
                    14f - 10f *
                        (predictiveProgress.value / OOBE_PREDICTIVE_BACK_MAX_PROGRESS).coerceIn(0f, 1f),
                )
            }
            val completionDuration = ((1f - predictiveProgress.value) * 240f).toInt().coerceAtLeast(1)
            coroutineScope {
                launch {
                    predictiveProgress.animateTo(
                        1f,
                        tween(completionDuration, easing = FastOutSlowInEasing),
                    )
                }
                launch {
                    predictivePreviewBlur.animateTo(
                        0f,
                        tween(300, easing = FastOutSlowInEasing),
                    )
                }
            }
            val handoffDestination = predictivePreview
            navigateBack()
            predictiveHandoffDestination = handoffDestination
            withFrameNanos { }
        } catch (_: CancellationException) {
            predictiveProgress.animateTo(0f, tween(180, easing = FastOutSlowInEasing))
        } finally {
            predictiveGestureActive = false
            predictivePreview = null
            predictiveProgress.snapTo(0f)
            predictivePreviewBlur.snapTo(14f)
        }
    }
    CompositionLocalProvider(
        LocalToolbarBackdrop provides pagerBackdrop,
        LocalMiuixBackdrop provides pagerMiuixBackdrop,
    ) {
    Box(Modifier.fillMaxSize().background(background)) {
        val progress = predictiveProgress.value.coerceIn(0f, 1f)
        val swipeDirection = if (predictiveSwipeEdge == BackEventCompat.EDGE_LEFT) 1f else -1f
        Box(Modifier.fillMaxSize().layerBackdrop(pagerBackdrop).miuixLayerBackdrop(pagerMiuixBackdrop)) {
            if (predictiveGestureActive) {
                predictivePreview?.let { preview ->
                    Box(
                        Modifier.fillMaxSize().graphicsLayer {
                            translationX = -swipeDirection * size.width * (1f - progress) / 7f
                            scaleX = .975f + .025f * progress
                            scaleY = scaleX
                            alpha = progress
                        }.blur(predictivePreviewBlur.value.dp),
                    ) {
                        renderDestination(preview)
                    }
                }
            }
            Box(
                Modifier.fillMaxSize().graphicsLayer {
                    translationX = swipeDirection * size.width * progress / 3f
                    scaleX = 1f - .025f * progress
                    scaleY = scaleX
                    alpha = 1f - progress
                },
            ) {
                AnimatedContent(
                    targetState = currentDestination,
                    transitionSpec = {
                        if (predictiveHandoffDestination == targetState) {
                            EnterTransition.None togetherWith ExitTransition.None
                        } else {
                            val forward = when {
                                targetState.legalPage != null && initialState.legalPage == null -> true
                                targetState.legalPage == null && initialState.legalPage != null -> false
                                else -> targetState.page.ordinal >= initialState.page.ordinal
                            }
                            if (forward) {
                                (slideInHorizontally(
                                    animationSpec = tween(560, easing = FastOutSlowInEasing),
                                    initialOffsetX = { it / 7 },
                                ) + fadeIn(tween(420)) + scaleIn(
                                    animationSpec = tween(560, easing = FastOutSlowInEasing),
                                    initialScale = .985f,
                                )) togetherWith (slideOutHorizontally(
                                    animationSpec = tween(460, easing = FastOutSlowInEasing),
                                    targetOffsetX = { -it / 3 },
                                ) + fadeOut(tween(360)) + scaleOut(
                                    animationSpec = tween(460, easing = FastOutSlowInEasing),
                                    targetScale = .975f,
                                ))
                            } else {
                                (slideInHorizontally(
                                    animationSpec = tween(520, easing = FastOutSlowInEasing),
                                    initialOffsetX = { -it / 3 },
                                ) + fadeIn(tween(380)) + scaleIn(
                                    animationSpec = tween(520, easing = FastOutSlowInEasing),
                                    initialScale = .975f,
                                )) togetherWith (slideOutHorizontally(
                                    animationSpec = tween(420, easing = FastOutSlowInEasing),
                                    targetOffsetX = { it / 7 },
                                ) + fadeOut(tween(320)) + scaleOut(
                                    animationSpec = tween(420, easing = FastOutSlowInEasing),
                                    targetScale = .985f,
                                ))
                            }
                        }
                    },
                    label = "oobeNavigation",
                    modifier = Modifier.fillMaxSize().background(background),
                ) { destination ->
                    val navigationBlurRadius by transition.animateFloat(
                        transitionSpec = { tween(520, easing = FastOutSlowInEasing) },
                        label = "oobeNavigationBlur",
                    ) { state ->
                        if (navigatingForward) {
                            if (state == EnterExitState.PostExit) 12f else 0f
                        } else {
                            if (state == EnterExitState.PreEnter) 12f else 0f
                        }
                    }
                    Box(
                        Modifier.fillMaxSize().blur(
                            if (destination == predictiveHandoffDestination) 0.dp else navigationBlurRadius.dp,
                        ),
                    ) {
                        renderDestination(destination)
                    }
                }
            }
        }
        val chromeAlpha by animateFloatAsState(
            targetValue = if (showPagerChrome) 1f - progress * .72f else 0f,
            animationSpec = tween(if (showPagerChrome) 420 else 280, easing = FastOutSlowInEasing),
            label = "oobePagerChromeAlpha",
        )
        AnimatedVisibility(
            visible = showPagerChrome,
            modifier = Modifier.align(Alignment.BottomCenter),
            enter = fadeIn(tween(460, easing = FastOutSlowInEasing)) +
                slideInVertically(tween(520, easing = FastOutSlowInEasing)) { it / 3 } +
                scaleIn(tween(520, easing = FastOutSlowInEasing), initialScale = .9f),
            exit = fadeOut(tween(280, easing = FastOutSlowInEasing)) +
                slideOutVertically(tween(320, easing = FastOutSlowInEasing)) { it / 4 } +
                scaleOut(tween(320, easing = FastOutSlowInEasing), targetScale = .94f),
        ) {
            OobePagerChrome(
                backdrop = pagerBackdrop,
                pageIndex = pagerIndex.coerceAtLeast(0),
                pageCount = OobePagerPages.size,
                canGoNext = canGoNext,
                chromeAlpha = chromeAlpha,
                onPrevious = goPrevious,
                onNext = goNext,
            )
        }
    }
    }
}

@Composable
private fun OobeFrame(back: (() -> Unit)? = null, title: String? = null, bottom: (@Composable () -> Unit)? = null, backgroundBackdrop: LayerBackdrop? = null, content: @Composable ColumnScope.() -> Unit) {
    val background = if (MiuixTheme.colorScheme.background.luminance() < .5f) Color.Black else MiuixTheme.colorScheme.surface
    Scaffold(containerColor = background) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            Box(Modifier.fillMaxSize().background(background).then(if (backgroundBackdrop != null) Modifier.layerBackdrop(backgroundBackdrop) else Modifier))
            Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).padding(horizontal = 28.dp)) {
                Row(Modifier.fillMaxWidth().height(76.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (back != null) Image(rememberSymbolPainter(MiuixIcons.Symbol.ChevronBackward), tr("返回", "返回"), Modifier.size(38.dp).clickable(onClick = back), colorFilter = ColorFilter.tint(MiuixTheme.colorScheme.onBackground))
                }
                if (title != null) Text(title, modifier = Modifier.fillMaxWidth().padding(top = 40.dp, bottom = 42.dp), textAlign = TextAlign.Center, fontSize = 36.sp, fontWeight = FontWeight.Bold)
                Column(Modifier.weight(1f).fillMaxWidth(), content = content)
                bottom?.let { Box(Modifier.fillMaxWidth().padding(bottom = 18.dp)) { it() } }
            }
        }
    }
}

@Composable
private fun WelcomePage(next: () -> Unit) {
    val backdrop = rememberLayerBackdrop()
    val animationScope = rememberCoroutineScope()
    val drag = remember(animationScope) {
        DampedDragAnimation(
            animationScope = animationScope,
            initialValue = 0f,
            valueRange = -1f..1f,
            visibilityThreshold = .001f,
            initialScale = 1f,
            pressedScale = 1.08f,
            onDragStopped = { animateToValue(0f) },
            onDrag = { size, amount ->
                updateValue((targetValue + amount.x / size.width.coerceAtLeast(1)).coerceIn(-1f, 1f))
            },
        )
    }
    val highlight = remember(animationScope) {
        InteractiveHighlight(animationScope) { size, offset ->
            Offset(offset.x.coerceIn(0f, size.width), offset.y.coerceIn(0f, size.height))
        }
    }
    OobeFrame(backgroundBackdrop = backdrop) {
    Spacer(Modifier.weight(.37f))
    Text(tr("欢迎使用", "欢迎使用"), fontSize = 36.sp, fontWeight = FontWeight.Bold)
    Text("HyperChanger", color = Color(BRAND_BLUE), fontSize = 39.sp, fontWeight = FontWeight.Bold)
    Text(tr("framework_oobe_intro", "一个开源的\n面向 HyperOS 4 的\nXposed 模块"), modifier = Modifier.padding(top = 25.dp), fontSize = 27.sp, lineHeight = 38.sp, fontWeight = FontWeight.SemiBold)
    Box(
        Modifier.padding(top = 40.dp).size(65.dp)
            .then(highlight.gestureModifier)
            .then(drag.modifier)
            .clip(CircleShape)
            .drawAppGlassBackdrop(
                backdrop = backdrop,
                shape = { CircleShape },
                effects = {
                    vibrancy()
                    blur(TOOLBAR_GLASS_BLUR_RADIUS.toPx())
                    toolbarGlassLens(drag.pressProgress)
                },
                highlight = { toolbarGlassHighlight(drag.pressProgress) },
                shadow = { Shadow.Default.copy(radius = 5.dp, color = Color.Black, alpha = .24f) },
                innerShadow = null,
                layerBlock = {
                    scaleX = drag.scaleX
                    scaleY = drag.scaleY
                    val velocity = abs(drag.velocity.coerceIn(-1f, 1f))
                    scaleX *= 1f + velocity * .12f
                    scaleY /= 1f + velocity * .08f
                    translationX = drag.value * 5.dp.toPx()
                },
                onDrawSurface = { drawCircle(Color(BRAND_BLUE).copy(alpha = .92f)) },
            )
            .then(highlight.modifier)
            .clickable(interactionSource = null, indication = null, onClick = next),
        contentAlignment = Alignment.Center,
    ) {
        Image(rememberSymbolPainter(MiuixIcons.Symbol.ChevronForward), tr("继续", "继续"), Modifier.size(34.dp), colorFilter = ColorFilter.tint(Color.White))
    }
    Spacer(Modifier.weight(.63f))
    }
}

@Composable
private fun FeaturesPage() {
    val hyperStyle = LocalAppInterfaceStyle.current == AppInterfaceStyle.HYPER
    val features = listOf(
        OobeFeature(
            title = tr("状态栏与控制中心", "状态栏与控制中心"),
            summary = tr("category_search_status_description", "调整状态栏图标、信号显示和控制中心布局。"),
            hyperIcon = MiuixIcons.Symbol.ControlCenter,
            colorIcon = R.drawable.hc_home_statusbar,
        ),
        OobeFeature(
            title = tr("超级岛", "超级岛"),
            summary = tr("category_search_island_description", "调整通知下沉、指纹图标和超级岛相关功能。"),
            hyperIcon = MiuixIcons.Symbol.NotificationsStatusBar,
            colorIcon = R.drawable.hc_home_island,
        ),
        OobeFeature(
            title = tr("锁屏", "锁屏"),
            summary = tr("category_search_lockscreen_description", "调整锁屏时钟、壁纸、小组件、歌词和锁屏胶囊。"),
            hyperIcon = MiuixIcons.Symbol.LockScreen,
            colorIcon = R.drawable.hc_home_lockscreen,
        ),
        OobeFeature(
            title = tr("相机", "相机"),
            summary = tr("category_search_camera_description", "调整相机、相册和媒体编辑器的功能。"),
            hyperIcon = MiuixIcons.Symbol.Camera2,
            colorIcon = R.drawable.hc_home_camera,
        ),
    )
    AppPage(title = "", compactTopBar = true) { padding, scroll ->
        AppList(padding, scroll, 132) {
            item { OobeSectionTitle(tr("特性", "特性")) }
            features.forEach { feature ->
                item { OobeFeatureCard(feature, hyperStyle) }
            }
        }
    }
}

private data class OobeFeature(
    val title: String,
    val summary: String,
    val hyperIcon: VariableSymbol,
    val colorIcon: Int,
)

@Composable
private fun OobeFeatureCard(feature: OobeFeature, hyperStyle: Boolean) {
    Card(Modifier.fillMaxWidth(), cornerRadius = 26.dp, insideMargin = PaddingValues(18.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(48.dp).clip(RoundedCornerShape(14.dp)).background(MiuixTheme.colorScheme.primary.copy(alpha = .12f)),
                contentAlignment = Alignment.Center,
            ) {
                if (hyperStyle) {
                    Image(
                        rememberSymbolPainter(feature.hyperIcon),
                        null,
                        Modifier.size(26.dp),
                        colorFilter = ColorFilter.tint(MiuixTheme.colorScheme.primary),
                    )
                } else {
                    Image(painterResource(feature.colorIcon), null, Modifier.size(28.dp))
                }
            }
            Column(Modifier.padding(start = 14.dp).weight(1f)) {
                Text(feature.title, style = MiuixTheme.textStyles.body1, fontWeight = FontWeight.Bold)
                Text(
                    feature.summary,
                    style = MiuixTheme.textStyles.body2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    modifier = Modifier.padding(top = 3.dp),
                )
            }
        }
    }
}

@Composable
private fun PreparationPage(serviceConnected: Boolean, onLanguageChanged: () -> Unit) {
    val context = LocalContext.current
    val os = remember { OsCompatibility.versionCode() }
    val android = remember { Build.VERSION.RELEASE.substringBefore('.').toIntOrNull() }
    var rootGranted by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { rootGranted = withContext(Dispatchers.IO) { runCatching { ProcessBuilder("su", "-c", "id").start().waitFor() == 0 }.getOrDefault(false) } }
    AppPage(
        title = "",
        compactTopBar = true,
    ) { padding, scroll ->
        AppList(padding, scroll, 132) {
            item { OobeSectionTitle(tr("模块预备工作", "模块预备工作")) }
            item { StatusCard(tr("HyperOS 版本", "HyperOS 版本"), os.ifBlank { tr("未检测到", "未检测到") }, when { os.isBlank() -> -1; os == "4" -> 1; else -> 2 }) }
            item { StatusCard(tr("Android 版本", "Android 版本"), android?.let { "$it / API ${Build.VERSION.SDK_INT}" } ?: tr("未检测到", "未检测到"), when { android == null || android <= 15 -> -1; android == 17 -> 1; else -> 2 }) }
            item { StatusCard(tr("framework_oobe_activate", "在 Vector 或 LSPosed 管理器中激活模块"), null, if (serviceConnected) 1 else 2) }
            item { StatusCard(tr("给予模块超级用户权限", "给予模块超级用户权限"), null, if (rootGranted) 1 else 2) }
            item { LanguageCard(context, onLanguageChanged) }
        }
    }
}

@Composable
private fun StatusCard(title: String, summary: String?, status: Int) {
    Card(
        Modifier.fillMaxWidth().then(if (summary == null) Modifier.height(64.dp) else Modifier),
        cornerRadius = 26.dp,
        insideMargin = if (summary == null) PaddingValues(0.dp) else PaddingValues(18.dp),
    ) {
        Row(
            Modifier.fillMaxWidth()
                .then(if (summary == null) Modifier.height(64.dp).padding(horizontal = 18.dp) else Modifier),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    title,
                    style = MiuixTheme.textStyles.body1,
                    fontWeight = FontWeight.Bold,
                )
                summary?.let {
                    Text(
                        it,
                        style = MiuixTheme.textStyles.body2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        modifier = Modifier.padding(top = 3.dp),
                    )
                }
            }
            when (status) {
                1 -> Image(rememberSymbolPainter(MiuixIcons.Symbol.Check), null, Modifier.size(26.dp), colorFilter = ColorFilter.tint(Color(BRAND_BLUE)))
                0 -> Image(painterResource(R.drawable.ic_oobe_question), null, Modifier.width(16.dp).height(28.dp))
                -1 -> Image(rememberSymbolPainter(MiuixIcons.Symbol.Close1), null, Modifier.size(26.dp), colorFilter = ColorFilter.tint(Color(0xFFE53935)))
            }
        }
    }
}

@Composable
private fun LanguageCard(context: Context, changed: () -> Unit) {
    val prefs = remember { context.getSharedPreferences("languages", Context.MODE_PRIVATE) }
    val values = listOf("system", "zh", "en", "ja")
    val labels = listOf(tr("跟随系统", "跟随系统"), tr("中文", "中文"), "English", "日本語")
    var selected by remember { mutableIntStateOf(values.indexOf(prefs.getString("selected", "system")).coerceAtLeast(0)) }
    Card(Modifier.fillMaxWidth(), cornerRadius = 26.dp) {
        OverlayDropdownPreference(
            title = tr("语言", "语言"),
            items = labels,
            selectedIndex = selected,
            showValueOnEnd = true,
            onSelectedIndexChange = { index -> selected = index; prefs.edit().putString("selected", values[index]).apply(); changed() },
        )
    }
}

@Composable
private fun AgreementsPage(
    accepted: Boolean,
    captchaVerified: Boolean,
    captcha: String,
    showCaptcha: Boolean,
    open: (LegalPage) -> Unit,
    requestVerification: () -> Unit,
    dismissVerification: () -> Unit,
    verificationConfirmed: () -> Unit,
    toggleAcceptance: () -> Unit,
) {
    AppPage(
        title = "",
        compactTopBar = true,
    ) { padding, scroll ->
        AppList(padding, scroll, 132) {
            item { OobeSectionTitle(tr("协议与声明", "协议与声明")) }
            item {
                Card(Modifier.fillMaxWidth(), cornerRadius = 26.dp) {
                    ArrowPreference(title = tr("用户协议", "用户协议"), onClick = { open(LegalPage.AGREEMENT) })
                    ArrowPreference(title = tr("免责声明", "免责声明"), onClick = { open(LegalPage.DISCLAIMER) })
                    ArrowPreference(title = tr("隐私政策", "隐私政策"), onClick = { open(LegalPage.PRIVACY) })
                }
            }
            item {
                Card(Modifier.fillMaxWidth(), cornerRadius = 26.dp) {
                    ArrowPreference(
                        title = tr("输入动态验证码", "输入动态验证码"),
                        summary = if (captchaVerified) tr("验证完成", "验证完成") else tr("验证后即可勾选协议", "验证后即可勾选协议"),
                        onClick = requestVerification,
                    )
                }
            }
            item {
                Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 10.dp), verticalAlignment = Alignment.Top) {
                    Checkbox(state = if (accepted) ToggleableState.On else ToggleableState.Off, onClick = if (captchaVerified) toggleAcceptance else null, enabled = captchaVerified)
                    Text(
                        tr("我已阅读并同意《用户协议》《免责声明》及《隐私政策》，知晓本模块仅适用于 HyperOS 4，了解在非目标系统运行引发的崩溃与无法开机等风险，自愿承担相应责任。", "我已阅读并同意《用户协议》《免责声明》及《隐私政策》，知晓本模块仅适用于 HyperOS 4，了解在非目标系统运行引发的崩溃与无法开机等风险，自愿承担相应责任。"),
                        Modifier.padding(start = 12.dp),
                        style = MiuixTheme.textStyles.body2,
                        fontSize = 14.7.sp,
                        lineHeight = 21.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MiuixTheme.colorScheme.onSurface.copy(alpha = if (captchaVerified) 1f else .45f),
                    )
                }
            }
        }
        CaptchaDialog(showCaptcha, captcha, dismissVerification, verificationConfirmed)
    }
}

@Composable
private fun OobeSectionTitle(title: String) {
    Text(title, modifier = Modifier.fillMaxWidth().padding(top = 52.dp, bottom = 42.dp), textAlign = TextAlign.Center, fontSize = 32.sp, fontWeight = FontWeight.Bold)
}

@Composable
private fun CaptchaDialog(show: Boolean, captcha: String, dismiss: () -> Unit, confirmed: () -> Unit) {
    var input by remember { mutableStateOf(TextFieldValue("")) }
    LaunchedEffect(show) { if (show) input = TextFieldValue("") }
    WindowDialog(
        show = show,
        title = tr("动态验证码", "动态验证码"),
        summary = "${tr("请输入动态验证码以确认你已阅读、理解并同意协议与声明。", "请输入动态验证码以确认你已阅读、理解并同意协议与声明。")}\n${tr("动态验证码可以在协议页获取", "动态验证码可以在协议页获取")}",
        onDismissRequest = dismiss,
        imeBottomSafetyFraction = .175f,
    ) {
        Column(Modifier.fillMaxWidth().padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            TextField(
                value = input,
                onValueChange = { value ->
                    val digits = value.text.filter(Char::isDigit).take(6)
                    input = TextFieldValue(digits, TextRange(digits.length))
                },
                label = tr("动态验证码", "动态验证码"),
                useLabelAsPlaceholder = true,
                singleLine = true,
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                    keyboardType = androidx.compose.ui.text.input.KeyboardType.Number,
                    imeAction = androidx.compose.ui.text.input.ImeAction.Done,
                ),
                cornerRadius = 999.dp,
                modifier = Modifier.fillMaxWidth(),
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                GlassDialogButton(onClick = confirmed, modifier = Modifier.weight(1f), enabled = input.text == captcha, colors = ButtonDefaults.buttonColorsPrimary()) { Text(tr("确认", "确认")) }
                GlassDialogButton(onClick = dismiss, modifier = Modifier.weight(1f)) { Text(tr("取消", "取消")) }
            }
        }
    }
}

@Composable
internal fun LegalDocumentPage(
    page: LegalPage,
    captcha: String,
    showVerificationCode: Boolean = true,
    back: () -> Unit,
) {
    val context = LocalContext.current
    val title = when (page) { LegalPage.AGREEMENT -> tr("用户协议", "用户协议"); LegalPage.DISCLAIMER -> tr("免责声明", "免责声明"); LegalPage.PRIVACY -> tr("隐私政策", "隐私政策") }
    val assetName = when (page) { LegalPage.AGREEMENT -> "user_agreement.txt"; LegalPage.DISCLAIMER -> "disclaimer.txt"; LegalPage.PRIVACY -> "privacy.txt" }
    val fallback = remember(assetName) { context.assets.open("legal/zh/$assetName").bufferedReader().use { it.readText() } }
    val content = when (page) { LegalPage.AGREEMENT -> tr("oobe_user_agreement_content", fallback); LegalPage.DISCLAIMER -> tr("oobe_disclaimer_content", fallback); LegalPage.PRIVACY -> tr("oobe_privacy_content", fallback) }
    AppPage(title, back) { padding, scroll ->
        AppList(padding, scroll, 28) {
            legalDocumentItems(content)
            if (showVerificationCode) {
                item {
                    LegalReadingCard {
                        Text(tr("本次验证码：", "本次验证码：") + captcha, color = Color(BRAND_BLUE), style = MiuixTheme.textStyles.title4, fontWeight = FontWeight.Bold)
                        Text(tr("阅读完成后返回上一页输入此验证码。", "阅读完成后返回上一页输入此验证码。"), color = MiuixTheme.colorScheme.onSurfaceVariantSummary, style = MiuixTheme.textStyles.body2)
                    }
                }
            }
        }
    }
}

@Composable
private fun CompletePage(confettiKey: Int, back: () -> Unit, finish: () -> Unit) {
    Box(Modifier.fillMaxSize()) {
        AppPage(
            title = "",
            onBack = back,
            navigationIcon = { OobeBackButton(back) },
            compactTopBar = true,
            floatingToolbar = {
                Box(Modifier.fillMaxWidth().padding(horizontal = 24.dp)) {
                    OobeButton(tr("开始使用", "开始使用"), true, finish)
                }
            },
        ) { padding, _ ->
            Column(Modifier.fillMaxSize().padding(padding).padding(horizontal = 28.dp)) {
                Spacer(Modifier.weight(.32f))
                Text(tr("设置完成！", "设置完成！"), fontSize = 36.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(54.dp))
                Text(tr("欢迎使用", "欢迎使用"), fontSize = 36.sp, fontWeight = FontWeight.Bold)
                Text("HyperChanger", color = Color(BRAND_BLUE), fontSize = 39.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.weight(.68f))
            }
        }
        CompletionConfetti(confettiKey, Modifier.fillMaxSize())
    }
}

private data class ConfettiPiece(
    val xFraction: Float,
    val delay: Float,
    val drift: Float,
    val frequency: Float,
    val phase: Float,
    val width: Float,
    val height: Float,
    val rotation: Float,
    val rotationTurns: Float,
    val color: Color,
    val round: Boolean,
    val restingProgress: Float?,
)

@Composable
internal fun CompletionConfetti(
    playKey: Int,
    modifier: Modifier = Modifier,
    pieceCount: Int = 54,
    restingCountRange: IntRange = 1..3,
    durationMillis: Int = 3_800,
) {
    val progress = remember { Animatable(0f) }
    val pieces = remember(playKey) {
        val random = Random(System.nanoTime())
        val count = pieceCount.coerceAtLeast(1)
        val restingCount = random.nextInt(
            restingCountRange.first.coerceAtLeast(0),
            restingCountRange.last.coerceAtLeast(restingCountRange.first) + 1,
        ).coerceAtMost(count)
        val palette = listOf(
            Color(0xFFFF3B30),
            Color(0xFFFFCC00),
            Color(0xFF34C759),
            Color(0xFF00A7FF),
            Color(0xFF5856D6),
            Color(0xFFFF2D8D),
        )
        List(count) { index ->
            ConfettiPiece(
                xFraction = random.nextFloat(),
                delay = random.nextFloat() * .3f,
                drift = 18f + random.nextFloat() * 54f,
                frequency = 1.5f + random.nextFloat() * 2.5f,
                phase = random.nextFloat() * 6.28318f,
                width = 5f + random.nextFloat() * 6f,
                height = 9f + random.nextFloat() * 9f,
                rotation = random.nextFloat() * 360f,
                rotationTurns = 1.5f + random.nextFloat() * 3.5f,
                color = palette[random.nextInt(palette.size)],
                round = random.nextInt(5) == 0,
                restingProgress = if (index < restingCount) .52f + random.nextFloat() * .2f else null,
            )
        }
    }
    LaunchedEffect(playKey) {
        progress.snapTo(0f)
        progress.animateTo(1f, tween(durationMillis, easing = LinearEasing))
    }
    Canvas(modifier) {
        val timeline = progress.value
        val overlayAlpha = when {
            timeline < .08f -> timeline / .08f
            timeline > .82f -> ((1f - timeline) / .18f).coerceIn(0f, 1f)
            else -> 1f
        }
        pieces.forEach { piece ->
            val localProgress = ((timeline - piece.delay) / (1f - piece.delay)).coerceIn(0f, 1f)
            if (localProgress <= 0f || overlayAlpha <= 0f) return@forEach
            val fallProgress = piece.restingProgress?.let { localProgress.coerceAtMost(it) } ?: localProgress
            val x = size.width * piece.xFraction +
                sin(fallProgress * piece.frequency * 6.28318f + piece.phase) * piece.drift.dp.toPx()
            val pieceHeight = piece.height.dp.toPx()
            val y = -pieceHeight + (size.height + pieceHeight * 2f) * fallProgress
            val alpha = overlayAlpha * (localProgress * 9f).coerceAtMost(1f)
            rotate(
                degrees = piece.rotation + localProgress * 360f * piece.rotationTurns,
                pivot = Offset(x, y),
            ) {
                if (piece.round) {
                    drawCircle(piece.color.copy(alpha = alpha), radius = piece.width.dp.toPx() * .58f, center = Offset(x, y))
                } else {
                    val width = piece.width.dp.toPx()
                    drawRect(
                        color = piece.color.copy(alpha = alpha),
                        topLeft = Offset(x - width / 2f, y - pieceHeight / 2f),
                        size = Size(width, pieceHeight),
                    )
                }
            }
        }
    }
}

@Composable
private fun OobeBackButton(onClick: () -> Unit) {
    Box(Modifier.size(48.dp).clickable(onClick = onClick), contentAlignment = Alignment.Center) {
        Image(rememberSymbolPainter(MiuixIcons.Symbol.ChevronBackward), tr("返回", "返回"), Modifier.size(27.dp), colorFilter = ColorFilter.tint(MiuixTheme.colorScheme.onSurface))
    }
}

@Composable
private fun OobeButton(text: String, enabled: Boolean, click: () -> Unit, modifier: Modifier = Modifier.fillMaxWidth()) = UpdateToolbarButton(click, text, modifier.height(58.dp), primary = true, enabled = enabled)

@Composable
private fun AppearancePreferencesPage(
    service: XposedService?,
    themeMode: String,
    onThemeModeChanged: (String) -> Unit,
    appThemeStore: AppThemeSettingsStore,
) {
    val appTheme = appThemeStore.settings
    val systemDark = isSystemInDarkTheme()
    val followSystem = themeMode == "system"
    val lightSelected = themeMode == "light" || (followSystem && !systemDark)
    val darkSelected = themeMode == "dark" || (followSystem && systemDark)
    val colorThemeItems = buildList {
        add(APP_COLOR_SYSTEM)
        addAll(appColorPresets.map { it.id })
        add(APP_COLOR_CUSTOM)
    }
    val selectedColorTheme = appTheme.colorTheme
    AppPage(
        title = tr("外观偏好", "外观偏好"),
        compactTopBar = false,
        showLargeTitle = true,
        navigationIcon = {},
    ) { padding, scroll ->
        AppList(padding, scroll, 132) {
            item {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    OobeThemePreviewCard(
                        dark = false,
                        selected = lightSelected,
                        modifier = Modifier.weight(1f),
                        onClick = { onThemeModeChanged("light") },
                    )
                    OobeThemePreviewCard(
                        dark = true,
                        selected = darkSelected,
                        modifier = Modifier.weight(1f),
                        onClick = { onThemeModeChanged("dark") },
                    )
                }
            }
            item {
                Card(Modifier.fillMaxWidth(), cornerRadius = 26.dp) {
                    SwitchPreference(
                        title = tr("跟随系统", "跟随系统"),
                        checked = followSystem,
                        onCheckedChange = { enabled ->
                            onThemeModeChanged(
                                if (enabled) "system" else if (systemDark) "dark" else "light",
                            )
                        },
                    )
                }
            }
            item {
                Group(tr("颜色", "颜色")) {
                    SwitchPreference(
                        title = tr("Monet 取色", "Monet 取色"),
                        summary = tr("monet_color_summary", "使用 Miuix 动态颜色生成主题色"),
                        checked = appTheme.monetEnabled,
                        onCheckedChange = { enabled ->
                            appThemeStore.update(service, appTheme.copy(monetEnabled = enabled))
                        },
                    )
                    AnimatedVisibility(
                        visible = appTheme.monetEnabled,
                        enter = fadeIn(tween(220, easing = FastOutSlowInEasing)) + scaleIn(tween(220, easing = FastOutSlowInEasing), initialScale = .96f),
                        exit = fadeOut(tween(160, easing = FastOutSlowInEasing)) + scaleOut(tween(160, easing = FastOutSlowInEasing), targetScale = .96f),
                    ) {
                        Column {
                            OverlayDropdownPreference(
                                title = tr("颜色主题", "颜色主题"),
                                items = colorThemeItems.map { id ->
                                    when (id) {
                                        APP_COLOR_SYSTEM -> tr("followSystem", "跟随系统")
                                        APP_COLOR_CUSTOM -> tr("custom", "自定义")
                                        else -> appColorPresets.first { it.id == id }.let { tr(it.labelKey, it.name) }
                                    }
                                },
                                selectedIndex = colorThemeItems.indexOf(selectedColorTheme).coerceAtLeast(0),
                                onSelectedIndexChange = { index ->
                                    appThemeStore.previewColor = null
                                    appThemeStore.update(service, appTheme.copy(colorTheme = colorThemeItems[index]))
                                },
                            )
                            OverlayDropdownPreference(
                                title = tr("monet_palette", "调色盘"),
                                items = AppMonetPalette.entries.map { tr(it.labelKey, it.label) },
                                selectedIndex = AppMonetPalette.entries.indexOf(appThemeStore.monetPalette.effectivePalette(appTheme.colorTheme)),
                                onSelectedIndexChange = { index ->
                                    appThemeStore.monetPalette.update(service, AppMonetPalette.entries[index])
                                },
                            )
                            OverlayDropdownPreference(
                                title = tr("monet_color_spec", "色彩规范"),
                                items = AppMonetColorSpec.entries.map { tr(it.labelKey, it.label) },
                                selectedIndex = AppMonetColorSpec.entries.indexOf(appThemeStore.monetColorSpec.effectiveSpec),
                                onSelectedIndexChange = { index ->
                                    appThemeStore.monetColorSpec.update(service, AppMonetColorSpec.entries[index])
                                },
                            )
                            AnimatedVisibility(
                                visible = selectedColorTheme == APP_COLOR_CUSTOM,
                                enter = fadeIn(tween(180)) + scaleIn(tween(180), initialScale = .96f),
                                exit = fadeOut(tween(140)) + scaleOut(tween(140), targetScale = .96f),
                            ) {
                                ThemeSeedColorPreference(
                                    title = tr("选择颜色", "选择颜色"),
                                    color = appThemeStore.previewColor ?: appTheme.customColor,
                                    onPreviewColor = { appThemeStore.previewColor = it },
                                    onDismissPreview = { appThemeStore.previewColor = null },
                                    onColorChange = { color ->
                                        appThemeStore.update(service, appTheme.copy(customColor = color, colorTheme = APP_COLOR_CUSTOM))
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun OobeThemePreviewCard(
    dark: Boolean,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val borderColor by animateColorAsState(
        targetValue = if (selected) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.outline.copy(alpha = .28f),
        animationSpec = tween(280, easing = FastOutSlowInEasing),
        label = "oobeThemeBorder",
    )
    val scale by animateFloatAsState(
        targetValue = if (selected) 1f else .975f,
        animationSpec = spring(dampingRatio = .82f, stiffness = 420f),
        label = "oobeThemeScale",
    )
    val previewSurface = if (dark) Color(0xFF1C1C1E) else Color(0xFFF4F5F8)
    val previewCard = if (dark) Color(0xFF2C2C2E) else Color.White
    val lineMuted = if (dark) Color(0xFF48484A) else Color(0xFFD9DCE3)
    val lineSoft = if (dark) Color(0xFF3A3A3C) else Color(0xFFE6E8EE)
    val accent = Color(BRAND_BLUE)
    Column(
        modifier.graphicsLayer {
            scaleX = scale
            scaleY = scale
        },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier.fillMaxWidth()
                .aspectRatio(1f)
                .clip(RoundedCornerShape(28.dp))
                .background(previewSurface)
                .border(if (selected) 2.5.dp else 1.dp, borderColor, RoundedCornerShape(28.dp))
                .clickable(onClick = onClick)
                .padding(16.dp),
        ) {
            Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(
                    Modifier.fillMaxWidth().height(18.dp).clip(RoundedCornerShape(9.dp)).background(previewCard),
                )
                Box(
                    Modifier.fillMaxWidth().weight(1f).clip(RoundedCornerShape(22.dp)).background(previewCard),
                ) {
                    Column(Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Box(Modifier.fillMaxWidth(.62f).height(8.dp).clip(CircleShape).background(accent.copy(alpha = .88f)))
                        Box(Modifier.fillMaxWidth().height(8.dp).clip(CircleShape).background(lineMuted))
                        Box(Modifier.fillMaxWidth(.8f).height(8.dp).clip(CircleShape).background(lineSoft))
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(Modifier.weight(1f).height(28.dp).clip(RoundedCornerShape(14.dp)).background(previewCard))
                    Box(Modifier.weight(1f).height(28.dp).clip(RoundedCornerShape(14.dp)).background(accent.copy(alpha = .9f)))
                }
            }
        }
        Text(
            if (dark) tr("深色模式", "深色模式") else tr("浅色模式", "浅色模式"),
            modifier = Modifier.padding(top = 10.dp),
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            color = if (selected) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurface,
        )
    }
}

@Composable
private fun OobePagerChrome(
    backdrop: LayerBackdrop,
    pageIndex: Int,
    pageCount: Int,
    canGoNext: Boolean,
    chromeAlpha: Float,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
) {
    val chromeBlur by animateFloatAsState(
        targetValue = if (chromeAlpha > .92f) 0f else 10f * (1f - chromeAlpha),
        animationSpec = tween(280, easing = FastOutSlowInEasing),
        label = "oobePagerChromeBlur",
    )
    Row(
        Modifier.fillMaxWidth()
            .windowInsetsPadding(WindowInsets.navigationBars)
            .padding(horizontal = 22.dp, vertical = 16.dp)
            .graphicsLayer { alpha = chromeAlpha }
            .blur(chromeBlur.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        OobePagerButton(backdrop, previous = true, enabled = true, onClick = onPrevious)
        OobeProgressPill(backdrop, pageIndex, pageCount)
        OobePagerButton(backdrop, previous = false, enabled = canGoNext, onClick = onNext)
    }
}

@Composable
private fun OobePagerButton(
    backdrop: LayerBackdrop,
    previous: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val animationScope = rememberCoroutineScope()
    val drag = remember(animationScope) {
        DampedDragAnimation(
            animationScope = animationScope,
            initialValue = 0f,
            valueRange = -1f..1f,
            visibilityThreshold = .001f,
            initialScale = 1f,
            pressedScale = 1.08f,
            onDragStopped = { animateToValue(0f) },
            onDrag = { size, amount ->
                updateValue((targetValue + amount.x / size.width.coerceAtLeast(1)).coerceIn(-1f, 1f))
            },
        )
    }
    val highlight = remember(animationScope) {
        InteractiveHighlight(animationScope) { size, offset ->
            Offset(offset.x.coerceIn(0f, size.width), offset.y.coerceIn(0f, size.height))
        }
    }
    val enabledAlpha by animateFloatAsState(
        targetValue = if (enabled) 1f else .38f,
        animationSpec = tween(260, easing = FastOutSlowInEasing),
        label = "oobePagerButtonEnabled",
    )
    Box(
        Modifier.size(46.dp)
            .graphicsLayer { alpha = enabledAlpha }
            .then(if (enabled) highlight.gestureModifier else Modifier)
            .then(if (enabled) drag.modifier else Modifier)
            .oobeTitleBarGlass(
                backdrop = backdrop,
                shape = CircleShape,
                circle = true,
                pressProgress = drag.pressProgress,
                layerBlock = {
                    scaleX = drag.scaleX
                    scaleY = drag.scaleY
                    val velocity = abs(drag.velocity.coerceIn(-1f, 1f))
                    scaleX *= 1f + velocity * .12f
                    scaleY /= 1f + velocity * .08f
                    translationX = drag.value * 5.dp.toPx()
                },
            )
            .then(if (enabled) highlight.modifier else Modifier)
            .clickable(enabled = enabled, interactionSource = null, indication = null, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Image(
            rememberSymbolPainter(MiuixIcons.Symbol.Next),
            if (previous) tr("上一页", "上一页") else tr("下一页", "下一页"),
            Modifier.size(30.dp).graphicsLayer { rotationZ = if (previous) 180f else 0f },
            colorFilter = ColorFilter.tint(MiuixTheme.colorScheme.onSurface),
        )
    }
}

@Composable
private fun OobeProgressPill(backdrop: LayerBackdrop, pageIndex: Int, pageCount: Int) {
    val pillShape = RoundedCornerShape(50)
    Box(
        Modifier.height(36.dp)
            .oobeTitleBarGlass(
                backdrop = backdrop,
                shape = pillShape,
                circle = false,
            )
            .padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center,
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            repeat(pageCount) { index ->
                val active = index == pageIndex
                val width by animateDpAsState(
                    targetValue = if (active) 22.dp else 8.dp,
                    animationSpec = spring(dampingRatio = .78f, stiffness = 380f),
                    label = "oobeProgressWidth$index",
                )
                val color by animateColorAsState(
                    targetValue = if (active) Color(BRAND_BLUE) else MiuixTheme.colorScheme.onSurface.copy(alpha = .18f),
                    animationSpec = tween(280, easing = FastOutSlowInEasing),
                    label = "oobeProgressColor$index",
                )
                Box(Modifier.width(width).height(8.dp).clip(CircleShape).background(color))
            }
        }
    }
}

@Composable
private fun Modifier.oobeTitleBarGlass(
    backdrop: LayerBackdrop,
    shape: Shape,
    circle: Boolean,
    pressProgress: Float = 0f,
    layerBlock: (androidx.compose.ui.graphics.GraphicsLayerScope.() -> Unit)? = null,
): Modifier {
    val glassTint = MiuixTheme.colorScheme.surface.copy(alpha = .80f)
    return if (isHyperOsGlassEnabled()) {
        val glassShape = remember(shape) {
            when (shape) {
                is RoundedCornerShape -> GlassShape(shape.topStart, shape.topEnd, shape.bottomEnd, shape.bottomStart)
                else -> GlassShape(CornerSize(50), CornerSize(50), CornerSize(50), CornerSize(50))
            }
        }
        glassPanel(
            backdrop = LocalMiuixBackdrop.current,
            shape = glassShape,
            material = GlassTopAppBarDefaults.buttonMaterial().translucentHyperGlass(),
            stroke = GlassTopAppBarDefaults.buttonStroke(),
            shadow = null,
            shading = false,
            fallback = Modifier.clip(glassShape).background(GlassTopAppBarDefaults.buttonFill(), glassShape),
        )
    } else {
        drawAppGlassBackdrop(
            backdrop = backdrop,
            shape = { shape },
            effects = {
                vibrancy()
                blur(TOOLBAR_GLASS_BLUR_RADIUS.toPx())
                toolbarGlassLens(pressProgress)
            },
            highlight = { toolbarGlassHighlight(pressProgress) },
            shadow = null,
            innerShadow = null,
            layerBlock = layerBlock,
            onDrawSurface = { if (circle) drawCircle(glassTint) else drawRoundRect(glassTint) },
        )
    }
}
