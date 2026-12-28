// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 Lewewe (HyperMusicCover-Enhanced, https://github.com/Lewewe/HyperMusicCover-Enhanced)
package com.os4.musiccover

import android.Manifest
import android.app.NotificationManager
import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import top.yukonga.miuix.kmp.icon.symbol.Send
import android.content.Context
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedContent
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.runtime.key
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.animation.core.LinearEasing
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.graphics.vector.ImageVector
import top.yukonga.miuix.kmp.icon.symbol.ChevronBackward
import top.yukonga.miuix.kmp.icon.symbol.Lock
import top.yukonga.miuix.kmp.icon.symbol.Settings as SettingsSymbol
import top.yukonga.miuix.kmp.icon.symbol.Refresh
import top.yukonga.miuix.kmp.icon.symbol.Ok
import top.yukonga.miuix.kmp.icon.symbol.Close1
import androidx.activity.SystemBarStyle
import android.graphics.Color as AColor
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.doOnLayout
import kotlinx.coroutines.delay
import androidx.compose.ui.unit.IntOffset
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.edit
import androidx.core.graphics.drawable.toBitmap
import com.os4.musiccover.ui.screen.extensions.hasRoot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.os4.musiccover.ui.theme.AppTheme
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.symbol.toImageVector
import top.yukonga.miuix.kmp.theme.ColorSchemeMode
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * First-run setup in the shape of HyperOS's own: welcome, root, LSPosed, done.
 * Sizes are measured off HyperOS setup. Most
 * reports of "nothing works" are a missing root grant or module scope, so both get a page.
 */
class SetupActivity : ComponentActivity() {

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(LocaleHelper.wrapContext(newBase, LocaleHelper.getSavedLanguage(newBase)))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Every page is light, as HyperOS setup's are, so the bars keep dark icons in dark mode too.
        val bars = SystemBarStyle.light(AColor.TRANSPARENT, AColor.TRANSPARENT)
        enableEdgeToEdge(bars, bars)
        LsposedService.init(this)
        val mode = runCatching { ColorSchemeMode.valueOf(AppSettings.load(this).themeMode) }
            .getOrDefault(ColorSchemeMode.System)
        setContent {
            AppTheme(themeMode = mode) {
                var page by rememberSaveable { mutableIntStateOf(0) }
                var welcomed by rememberSaveable { mutableStateOf(false) }
                BackHandler(page > 0) { page-- }
                // Pages 1 and 2 share one frame (StepsHost), so only entering or leaving it pushes.
                AnimatedContent(
                    targetState = when (page) { 0 -> 0; 3 -> 2; else -> 1 },
                    transitionSpec = {
                        val dir = if (targetState > initialState) 1 else -1
                        // HyperOS setup's page change (17 Pro recording, 120fps): a full-width push,
                        // the new page in from the right as the old one leaves left, ~450ms ease-out.
                        val ease = tween<IntOffset>(450, easing = PageEase)
                        slideInHorizontally(ease) { it * dir } togetherWith slideOutHorizontally(ease) { -it * dir }
                    },
                    // Light under every page, so a crossfade never dips through the dark window.
                    modifier = Modifier.background(Color(0xFFF7F5F6)),
                    label = "setup",
                ) { group ->
                    when (group) {
                        0 -> WelcomePage(intro = !welcomed) { welcomed = true; page = 1 }
                        1 -> StepsHost(page.coerceIn(1, 2), onBack = { page-- }, onNext = { page++ })
                        else -> DonePage {
                            markDone(this@SetupActivity)
                            if (isTaskRoot) startActivity(Intent(this@SetupActivity, MainActivity::class.java))
                            finish()
                        }
                    }
                }
            }
        }
    }

    companion object {
        private const val KEY = "setup_done"
        /** Done once finished, and for anyone updating over an earlier install: setup is for new installs only. */
        fun isDone(context: Context): Boolean {
            val prefs = context.getSharedPreferences(AppSettings.PREFS_NAME, Context.MODE_PRIVATE)
            val updated = context.packageManager.getPackageInfo(context.packageName, 0).let { it.lastUpdateTime > it.firstInstallTime }
            return !com.os4.musiccover.updater.PackageMigrationPolicy.needsSetup(
                prefs.getBoolean(KEY, false), updated,
                prefs.getBoolean(com.os4.musiccover.updater.PackageMigrationPolicy.SETUP_PENDING, false))
        }
        fun markDone(context: Context) =
            context.getSharedPreferences(AppSettings.PREFS_NAME, Context.MODE_PRIVATE).edit {
                putBoolean(KEY, true)
                remove(com.os4.musiccover.updater.PackageMigrationPolicy.SETUP_PENDING)
            }
    }
}

private val Ink = Color(0xFF000000)
private val Arrow = Color(0xFF6B5A42)
private val LogoShadow = TextStyle(shadow = Shadow(Color(0x403A3F8C), Offset(0f, 2f), 16f))

/** The app's name as the logo, white, its centre at 41% of the height as HyperOS setup places its own. */
@Composable
private fun Logo(height: Dp, modifier: Modifier = Modifier) {
    Text(stringResource(R.string.app_name), fontSize = 24.sp, fontWeight = FontWeight.Medium,
        color = Color.White, textAlign = TextAlign.Center, maxLines = 1, style = LogoShadow,
        modifier = Modifier.fillMaxWidth().offset(y = height * 0.41f - 16.dp).then(modifier))
}

@Composable
private fun WelcomePage(intro: Boolean, onNext: () -> Unit) {
    // The screen opens from black, the logo rises in after 300ms on spring(0.9, 0.9) and the
    // button enters 700ms in on spring(0.9, 0.78). Coming back from the next page skips all that.
    val glow = remember { GlowIntro(done = !intro) }
    val logo = remember { Animatable(if (intro) 0f else 1f) }
    val btn = remember { Animatable(if (intro) 0f else 1f) }
    LaunchedEffect(Unit) {
        if (!intro) return@LaunchedEffect
        launch { glow.play() }
        launch { delay(300); logo.animateTo(1f, hyperSpring(0.9f, 0.9f)) }
        delay(700)
        btn.animateTo(1f, hyperSpring(0.9f, 0.78f))
    }
    Box(Modifier.fillMaxSize()) {
        SetupGlow(glow)
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val h = maxHeight
            Logo(h, Modifier.graphicsLayer {
                val v = logo.value
                alpha = v.coerceIn(0f, 1f)
                scaleX = 0.848f + 0.152f * v
                scaleY = scaleX
                translationY = 234f * (1f - v)
            })
            // A 96dp glass circle whose bottom sits at 79% of the height.
            val shade = Color(0x80998FEF)
            Box(
                Modifier.align(Alignment.TopCenter).offset(y = h * 0.79f - 96.dp)
                    .graphicsLayer {
                        alpha = btn.value.coerceIn(0f, 1f)
                        scaleX = 0.8f + 0.2f * btn.value
                        scaleY = scaleX
                    }
                    .size(96.dp).shadow(18.dp, CircleShape, ambientColor = shade, spotColor = shade)
                    .clip(CircleShape).background(Color(0xD9FFFFFF))
                    .border(BorderStroke(0.7.dp, Color.White), CircleShape)
                    .clickable(onClick = onNext),
                contentAlignment = Alignment.Center,
            ) {
                Canvas(Modifier.size(30.dp)) {
                    val w = 2.4.dp.toPx()
                    val head = 13.dp.toPx() * 0.7071f
                    val y = size.height / 2
                    val tip = Offset(size.width, y)
                    drawLine(Arrow, Offset(0f, y), tip, w, StrokeCap.Round)
                    drawLine(Arrow, tip, Offset(tip.x - head, y - head), w, StrokeCap.Round)
                    drawLine(Arrow, tip, Offset(tip.x - head, y + head), w, StrokeCap.Round)
                }
            }
        }
    }
}

// HyperOS setup's content pages, measured off a 17 Pro recording (1220px wide, ~3px/dp): always
// light, a lavender-to-white wash, a 46dp glass back button, a blue line icon, a 30sp title, then
// white 24dp-corner option cards 28dp in from the edges and a blue 50dp button 40dp off the bottom.
private val PBlue = Color(0xFF3482FF)
private val PageWash = Brush.verticalGradient(listOf(Color(0xFFE2EAFE), Color(0xFFEBEFF9), Color(0xFFF7F5F6)))

private val PageEase = CubicBezierEasing(0.2f, 0.9f, 0.3f, 1f)

/**
 * HyperOS setup's content pages share one frame: the back button and the header (icon + title) stay
 * put and change by a left-to-right wipe (right-to-left going back), while the cards and the Next
 * button push in from the side like whole pages do.
 */
@Composable
private fun StepsHost(step: Int, onBack: () -> Unit, onNext: () -> Unit) {
    Column(Modifier.fillMaxSize().background(PageWash).statusBarsPadding()) {
        Box(
            Modifier.padding(start = 12.dp, top = 14.dp).size(46.dp).clip(CircleShape)
                .background(Color.White.copy(alpha = 0.6f)).border(0.5.dp, Color.White, CircleShape)
                .clickable(onClick = onBack),
            contentAlignment = Alignment.Center,
        ) {
            Icon(MiuixIcons.Symbol.ChevronBackward.toImageVector(), stringResource(R.string.setup_back), tint = Ink,
                modifier = Modifier.size(26.dp))
        }
        Wipe(step, Modifier.fillMaxWidth()) { s ->
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                HeaderIcon(if (s == 1) RootGlyph else LsposedGlyph, PBlue,
                    Modifier.size(70.dp))
                Text(stringResource(if (s == 1) R.string.setup_root_title else R.string.setup_lsposed_title),
                    fontSize = 30.sp, color = Ink, textAlign = TextAlign.Center, maxLines = 1,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 46.dp))
            }
        }
        // LSPosed's Next waits for the module: without its hooks the rest of the app does nothing.
        var hooked by remember { mutableStateOf(false) }
        AnimatedContent(
            targetState = step,
            transitionSpec = {
                val dir = if (targetState > initialState) 1 else -1
                val ease = tween<IntOffset>(450, easing = PageEase)
                slideInHorizontally(ease) { it * dir } togetherWith slideOutHorizontally(ease) { -it * dir }
            },
            modifier = Modifier.weight(1f),
            label = "step",
        ) { s ->
            Column(Modifier.fillMaxSize()) {
                Column(
                    Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState())
                        .padding(horizontal = 28.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    if (s == 1) { RootCards(); NotifyCard(); AutoStartCard() } else LsposedCards { hooked = it }
                }
                val canNext = s != 2 || hooked
                Box(
                    Modifier.padding(start = 28.dp, end = 28.dp, top = 16.dp, bottom = 38.dp)
                        .fillMaxWidth().height(50.dp).clip(RoundedCornerShape(18.dp))
                        .background(if (canNext) PBlue else PBlue.copy(alpha = 0.4f))
                        .clickable(enabled = canNext, onClick = onNext),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(stringResource(R.string.setup_next), fontSize = 17.sp, color = Color.White)
                }
            }
        }
    }
}

/** Swaps [content] for [target]'s in place behind a moving vertical edge, as HyperOS setup's header does. */
@Composable
private fun Wipe(target: Int, modifier: Modifier, content: @Composable (Int) -> Unit) {
    var shown by remember { mutableIntStateOf(target) }
    var old by remember { mutableStateOf<Int?>(null) }
    val p = remember { Animatable(1f) }
    LaunchedEffect(target) {
        if (target == shown) return@LaunchedEffect
        old = shown
        shown = target
        p.snapTo(0f)
        p.animateTo(1f, tween(320, easing = PageEase))
        old = null
    }
    val o = old
    val ltr = o == null || shown > o
    // Forward: the new header covers from the left edge; back: from the right.
    fun Modifier.half(isNew: Boolean) = drawWithContent {
        val x = size.width * (if (ltr) p.value else 1f - p.value)
        if (isNew == ltr) clipRect(right = x) { this@drawWithContent.drawContent() }
        else clipRect(left = x) { this@drawWithContent.drawContent() }
    }
    Box(modifier) {
        if (o != null) key(o) { Box(Modifier.half(isNew = false)) { content(o) } }
        key(shown) { Box(Modifier.half(isNew = true)) { content(shown) } }
    }
}

/**
 * One of HyperOS setup's option cards; [selected] turns it blue with a tick, as its chosen row does,
 * and [failed] puts a red cross where the tick would be.
 */
@Composable
private fun OptionCard(
    icon: ImageVector,
    title: String,
    summary: String? = null,
    selected: Boolean = false,
    enabled: Boolean = true,
    failed: Boolean = false,
    onClick: () -> Unit,
) {
    val tint = if (selected) PBlue else Ink
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(Color.White.copy(alpha = 0.85f))
            .clickable(enabled = enabled, onClick = onClick).padding(horizontal = 20.dp, vertical = 24.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = tint, modifier = Modifier.size(26.dp))
        Column(Modifier.weight(1f).padding(start = 18.dp, end = 8.dp)) {
            Text(title, fontSize = 18.sp, color = tint)
            if (summary != null) Text(summary, fontSize = 15.sp, color = Color(0x73000000),
                modifier = Modifier.padding(top = 2.dp))
        }
        if (selected) Icon(MiuixIcons.Symbol.Ok.toImageVector(), null, tint = PBlue, modifier = Modifier.size(24.dp))
        else if (failed) Icon(MiuixIcons.Symbol.Close1.toImageVector(), null, tint = Color(0xFFE94634), modifier = Modifier.size(24.dp))
    }
}

@Composable
private fun RootCards() {
    val scope = rememberCoroutineScope()
    var granted by remember { mutableStateOf<Boolean?>(null) }
    var busy by remember { mutableStateOf(true) }
    // Checked on arrival: an earlier grant confirms at once; otherwise the root manager asks now
    // (a minute for that prompt) and a refusal leaves the red cross, tap to ask again.
    suspend fun check() { busy = true; granted = hasRoot(60); busy = false }
    LaunchedEffect(Unit) { check() }
    OptionCard(
        icon = MiuixIcons.Symbol.Lock.toImageVector(),
        title = stringResource(if (granted == true) R.string.setup_root_ok else R.string.setup_root_grant),
        summary = stringResource(when {
            busy -> R.string.setup_checking
            granted == false -> R.string.setup_root_missing
            else -> R.string.setup_root_summary
        }),
        selected = granted == true,
        failed = granted == false && !busy,
        enabled = !busy && granted != true,
    ) { scope.launch { check() } }
}

/** Optional: without it the update notice and replies to reports stay silent. */
@Composable
private fun NotifyCard() {
    val context = LocalContext.current
    fun allowed() = context.getSystemService(NotificationManager::class.java).areNotificationsEnabled()
    var granted by remember { mutableStateOf(allowed()) }
    var refused by rememberSaveable { mutableStateOf(false) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        granted = allowed()
        refused = !it
    }
    // Root may grant it, and the user may come back from the system settings.
    LaunchedEffect(Unit) {
        while (!granted) {
            delay(1000)
            granted = allowed()
        }
    }
    OptionCard(
        icon = MiuixIcons.Symbol.Send.toImageVector(),
        title = stringResource(if (granted) R.string.setup_notify_ok else R.string.setup_notify_grant),
        summary = if (granted) null else stringResource(R.string.setup_notify_summary),
        selected = granted,
        enabled = !granted,
    ) {
        // After a refusal Android may not ask again, so the next tap opens the app's notification page.
        if (refused) context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
        else ask.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
}

/**
 * Without HyperOS's autostart (op 10008) the hourly reply check and the update check cannot start the
 * app once it is closed. Root turns it on; without root the tap opens HyperOS's own list.
 */
@Composable
private fun AutoStartCard() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val app = "--user $extensionUser ${context.packageName}"
    suspend fun allowed() = withContext(Dispatchers.IO) { suBlocking("appops get $app 10008") { "allow" in it } }
    var granted by remember { mutableStateOf(false) }
    // Root's prompt is the root card's; this only reads once there is an answer.
    LaunchedEffect(Unit) { if (hasRoot(60)) granted = allowed() }
    OptionCard(
        icon = MiuixIcons.Symbol.Refresh.toImageVector(),
        title = stringResource(if (granted) R.string.setup_autostart_ok else R.string.setup_autostart_grant),
        summary = if (granted) null else stringResource(R.string.setup_autostart_summary),
        selected = granted,
        enabled = !granted,
    ) {
        scope.launch {
            if (su("appops set $app 10008 allow") && allowed()) granted = true
            else runCatching {
                context.startActivity(Intent("miui.intent.action.OP_AUTO_START"))
            }
        }
    }
}

@Composable
private fun LsposedCards(onHooked: (Boolean) -> Unit) {
    val context = LocalContext.current
    fun legacyPresent() = !BuildConfig.LEGACY && runCatching {
        context.packageManager.getPackageInfo(com.os4.musiccover.updater.PackageMigrationPolicy.LEGACY, 0)
    }.isSuccess
    var waitingForLegacy by remember { mutableStateOf(legacyPresent()) }
    LaunchedEffect(Unit) {
        while (waitingForLegacy) {
            onHooked(false)
            delay(500)
            waitingForLegacy = legacyPresent()
        }
    }
    if (waitingForLegacy) {
        Text(stringResource(R.string.migrate_wait_for_legacy), fontSize = 15.sp)
        return
    }
    val scope = rememberCoroutineScope()
    var alive by remember { mutableStateOf<Boolean?>(null) }
    var busy by remember { mutableStateOf(true) }
    LaunchedEffect(Unit) { alive = ModuleBridge.queryAlive(context).alive; busy = false }
    LaunchedEffect(alive) { onHooked(alive == true) }
    run {
        OptionCard(MiuixIcons.Symbol.SettingsSymbol.toImageVector(), stringResource(R.string.setup_lsposed_open),
            stringResource(R.string.setup_lsposed_summary)) {
            scope.launch { HyperCanvasBridge.openLsposed(context, context.packageName) }
        }
        // The scope only takes once its apps start again, so the check restarts them all first.
        OptionCard(
            icon = MiuixIcons.Symbol.Refresh.toImageVector(),
            title = stringResource(when (alive) {
                true -> R.string.setup_lsposed_ok
                false -> R.string.setup_lsposed_missing
                null -> R.string.setup_lsposed_recheck
            }),
            // Once hooked there is nothing left to do here, so no line under it and no tap.
            summary = when {
                busy -> stringResource(R.string.setup_checking)
                alive == true -> null
                else -> stringResource(R.string.setup_lsposed_restart)
            },
            selected = alive == true,
            failed = alive == false && !busy,
            enabled = !busy && alive != true,
        ) {
            busy = true
            scope.launch {
                ModuleBridge.restartScopes(context)
                alive = ModuleBridge.queryAlive(context).alive
                busy = false
            }
        }
    }
}

@Composable
private fun DonePage(onFinish: () -> Unit) {
    // The logo rises with the title (1500ms quartOut from 104px down, scale 0.95); the button fades
    // in over 450ms after 1200ms.
    val rise = remember { Animatable(0f) }
    val btn = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        launch { rise.animateTo(1f, tween(1500, easing = CubicBezierEasing(0.25f, 1f, 0.5f, 1f))) }
        delay(1200)
        btn.animateTo(1f, tween(450, easing = CubicBezierEasing(0.61f, 1f, 0.88f, 1f)))
    }
    Box(Modifier.fillMaxSize()) {
        SetupGlow(remember { GlowIntro(done = true) }, tail = true)
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val risen = Modifier.graphicsLayer {
                val v = rise.value
                alpha = v
                scaleX = 0.95f + 0.05f * v
                scaleY = scaleX
                translationY = 104f * (1f - v)
            }
            Logo(maxHeight, risen)
            Text(stringResource(R.string.setup_done_title), fontSize = 24.sp, fontWeight = FontWeight.Medium,
                color = Color.White, textAlign = TextAlign.Center, style = LogoShadow,
                modifier = Modifier.fillMaxWidth().offset(y = maxHeight * 0.41f + 23.5.dp + 13.31.dp).then(risen))
            // White, 16dp corners, 6dp shadow in #2A000000.
            val press = remember { MutableInteractionSource() }
            val scale by animateFloatAsState(if (press.collectIsPressedAsState().value) 0.9f else 1f, label = "press")
            val shade = Color(0x2A000000)
            Box(
                Modifier.align(Alignment.BottomCenter).padding(bottom = 38.dp, start = 28.dp, end = 28.dp)
                    .graphicsLayer { alpha = btn.value; scaleX = scale; scaleY = scale }
                    .widthIn(max = 336.dp).fillMaxWidth().height(50.dp)
                    .shadow(6.dp, RoundedCornerShape(16.dp), ambientColor = shade, spotColor = shade)
                    .clip(RoundedCornerShape(16.dp))
                    .background(Color.White).clickable(press, null, onClick = onFinish),
                contentAlignment = Alignment.Center,
            ) {
                Text(stringResource(R.string.setup_start), fontSize = 17.sp, fontWeight = FontWeight.Medium,
                    color = Color(0xCC000000))
            }
        }
    }
}
