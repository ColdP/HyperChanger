// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 Lewewe (HyperMusicCover-Enhanced, https://github.com/Lewewe/HyperMusicCover-Enhanced)
package com.os4.musiccover.ui.screen.extensions

import android.content.Context
import android.graphics.Canvas
import android.os.Bundle
import android.os.SystemClock
import android.view.View
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.os4.musiccover.HyperStanzaBridge
import com.os4.musiccover.ModuleBridge
import com.os4.musiccover.R
import com.os4.musiccover.aliveapi.AlivePreview
import com.os4.musiccover.ui.component.GlassPanel
import com.os4.musiccover.ui.util.PageScaffold
import com.os4.musiccover.updater.HyperStanzaRelease
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.theme.MiuixTheme

internal val HyperStanzaInfo = ExtensionInfo("HyperStanza", "Alpha", HyperStanzaRelease,
    R.drawable.ic_extension_hyperstanza, R.string.hyperstanza_downloading)

/** HyperStanza as the Extensions tab knows it: installed, configured through its own provider. */
@Stable
internal class HyperStanzaModel(private val context: Context, private val scope: CoroutineScope) {
    val release = ReleaseState(HyperStanzaInfo)
    var state by mutableStateOf(Bundle())
        private set
    var schema by mutableStateOf<Bundle?>(null)
        private set
    var restartNeeded by mutableStateOf(false)
        private set
    var restarting by mutableStateOf(false)
        private set
    var restartFailed by mutableStateOf(false)
        private set
    private var wakes = 0
    private var syncedVersion: String? = null

    val canOpen get() = release.installedVersion != null && state.size() > 0
    val status get() = when {
        !canOpen -> ExtensionStatus.SETUP
        state.getInt("mode", 0) > 0 -> ExtensionStatus.RUNNING
        else -> ExtensionStatus.OFF
    }

    val cardSetup: CardSetup get() = CardSetup(
        ready = when {
            release.installedVersion == null -> null
            else -> state.size() > 0
        },
        run = if (release.installedVersion != null && state.size() == 0) ::openAutostart else null,
        label = R.string.extension_allow_autostart,
        hint = if (release.installedVersion != null && state.size() == 0) R.string.extension_autostart_hint else null)

    private fun openAutostart() { HyperStanzaBridge.openAppInfo(context) }

    fun onResume() {
        wakes = 0
    }

    suspend fun poll() {
        var answer = HyperStanzaBridge.query(context)
        val installed = HyperStanzaRelease.installedVersion(context) != null
        if (answer.isEmpty && wakes < 5 && installed) {
            wakes++
            if (wakes > 1 || !HyperStanzaBridge.wakeWithoutRoot(context)) HyperStanzaBridge.wake()
            delay(500L)
            answer = HyperStanzaBridge.query(context)
        }
        release.refreshLocal(context)
        if (answer.size() > 0) {
            state = answer
            // Keep the module's mode in step with the extension's stored choice, once per install.
            val version = release.installedVersion
            if (version != null && version != syncedVersion) {
                syncedVersion = version
                ModuleBridge.setLyricsAliveFx(context, answer.getInt("mode", 0))
            }
        }
        if (installed) {
            val module = runCatching { ModuleBridge.query(context) }.getOrNull()
            val needed = module != null && HyperStanzaBridge.needsSystemUiRestart(context, module)
            restartNeeded = needed
            if (!needed) restartFailed = false
        } else {
            restartNeeded = false
        }
        if (installed && schema == null) {
            loadSchema(context.resources.configuration.locales[0].toLanguageTag())
        }
    }

    fun restartSystemUi() {
        if (restarting) return
        restarting = true
        restartFailed = false
        scope.launch {
            val ok = withContext(Dispatchers.IO + NonCancellable) {
                hasRoot() && ModuleBridge.restartSystemUi()
            }
            restartFailed = !ok
            restarting = false
        }
    }

    suspend fun loadSchema(locale: String) { schema = HyperStanzaBridge.schema(context, locale) }

    fun set(key: String, value: Any, @Suppress("UNUSED_PARAMETER") restartHost: Boolean) {
        val values = Bundle().apply {
            when (value) {
                is Boolean -> putBoolean(key, value)
                is Int -> putInt(key, value)
                is List<*> -> putStringArrayList(key, ArrayList(value.filterIsInstance<String>()))
            }
        }
        state = Bundle(state).apply { putAll(values) }
        scope.launch {
            HyperStanzaBridge.configure(context, values).takeIf { it.size() > 0 }?.let { state = it }
            if (key == "mode" && value is Int) ModuleBridge.setLyricsAliveFx(context, value)
            if (key == "companion" || key == "companionPlayers") {
                ModuleBridge.refreshCompanion(context)
            }
        }
    }
}

@Composable
internal fun HyperStanzaUpdates(model: HyperStanzaModel, isCurrent: Boolean) {
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, model, isCurrent) {
        val observer = LifecycleEventObserver { _, event ->
            if (isCurrent && event == Lifecycle.Event.ON_RESUME) model.onResume()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(isCurrent) {
        if (isCurrent) while (true) {
            model.poll()
            delay(2000L)
        }
    }
}

@Composable
internal fun HyperStanzaPage(model: HyperStanzaModel, isBlurEnabled: Boolean, extraBottomPadding: Dp, onBack: () -> Unit) {
    val context = LocalContext.current
    val state = model.state
    val locale = LocalConfiguration.current.locales[0].toLanguageTag()
    LaunchedEffect(model.release.installedVersion) { if (model.release.installedVersion == null) onBack() }
    LaunchedEffect(model.release.installedVersion, locale) { model.loadSchema(locale) }
    PageScaffold(title = HyperStanzaInfo.name, isBlurEnabled = isBlurEnabled,
        extraBottomPadding = extraBottomPadding, onBack = onBack,
        topGlow = rememberExtensionGlow(HyperStanzaInfo, model.release.installedVersion)) {
        item { ExtensionHeader(HyperStanzaInfo, state.getString("version") ?: model.release.installedVersion, model.status) }
        if (model.restartNeeded) item { HyperStanzaRestartCard(model) }
        item {
            AlivePreviewCard(state.getInt("mode", 0),
                state.getString("version") ?: model.release.installedVersion, model.schema)
        }
        model.schema?.let { extensionSchemaItems(it, state, onSet = model::set) }
        item {
            ExtensionManageGroup(HyperStanzaInfo, model.release, R.string.hyperstanza_uninstall_summary,
                R.string.hyperstanza_removed, R.string.hyperstanza_removed,
                R.string.hyperstanza_remove_failed, uninstall = { c -> HyperStanzaBridge.uninstall(c) },
                onRemoved = onBack)
        }
    }
}

/** Shown while SystemUI still runs an older HyperStanza than the installed APK. */
@Composable
private fun HyperStanzaRestartCard(model: HyperStanzaModel) {
    GlassPanel(Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
        Column(Modifier.fillMaxWidth().padding(16.dp)) {
            Text(stringResource(R.string.hyperstanza_restart_needed),
                fontSize = 15.sp, fontWeight = FontWeight.Medium)
            Text(
                text = stringResource(if (model.restartFailed) R.string.hyperstanza_restart_failed else R.string.hyperstanza_restart_summary),
                fontSize = 13.sp,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                modifier = Modifier.padding(top = 6.dp, bottom = 12.dp),
            )
            TextButton(
                text = stringResource(R.string.restart_systemui),
                enabled = !model.restarting,
                modifier = Modifier.fillMaxWidth(),
                onClick = model::restartSystemUi,
            )
        }
    }
}

/** Looping showcase of the current mode, drawn by the extension's own renderer. */
@Composable
internal fun AlivePreviewCard(mode: Int, version: String?, schema: Bundle?) {
    val context = LocalContext.current
    val density = LocalDensity.current.density
    var previewMode by rememberSaveable { mutableIntStateOf(mode.coerceAtLeast(0)) }
    LaunchedEffect(mode) { previewMode = mode.coerceAtLeast(0) }
    var preview by remember { mutableStateOf<AlivePreview?>(null) }
    LaunchedEffect(previewMode, version) {
        preview = withContext(Dispatchers.IO) { HyperStanzaBridge.preview(context, density, previewMode) }
    }
    var live by remember { mutableStateOf<ModuleBridge.State?>(null) }
    LaunchedEffect(Unit) {
        while (true) {
            live = runCatching { ModuleBridge.query(context) }.getOrNull()
                ?.takeIf { it.alive && it.lyricText.isNotEmpty() && it.lyricPlaying }
            delay(600L)
        }
    }
    LaunchedEffect(preview, live) {
        val p = preview ?: return@LaunchedEffect
        val l = live
        p.setLiveLine(l?.lyricText ?: "", l?.lyricLineStart ?: 0,
            l?.lyricLineEnd ?: 0, l?.lyricPositionMs ?: 0, l?.lyricPlaying ?: false)
    }
    // The extension's own settings page names its modes, in order: a new style needs no app update.
    val tabs = schema?.getParcelableArrayList<Bundle>("groups").orEmpty()
        .flatMap { it.getParcelableArrayList<Bundle>("items").orEmpty() }
        .firstOrNull { it.getString("key") == "mode" }
        ?.getStringArrayList("choices").orEmpty()
    GlassPanel(Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
        Column(Modifier.fillMaxWidth().padding(10.dp)) {
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                tabs.forEachIndexed { value, label ->
                    val selected = previewMode == value
                    val colors = MiuixTheme.colorScheme
                    Box(Modifier.height(28.dp).clip(RoundedCornerShape(50))
                        .background(if (selected) colors.primary else colors.onSurfaceVariantSummary.copy(alpha = .16f))
                        .clickable { previewMode = value }
                        .padding(horizontal = 12.dp), contentAlignment = Alignment.Center) {
                        Text(label,
                            color = if (selected) Color.White else colors.onSurface,
                            fontSize = 12.sp, fontWeight = FontWeight.Medium, maxLines = 1)
                    }
                }
            }
            Box(Modifier.padding(top = 10.dp).fillMaxWidth().height(180.dp).clip(RoundedCornerShape(16.dp))) {
                preview?.let { current ->
                    AndroidView(modifier = Modifier.fillMaxSize(),
                        factory = { ctx -> AlivePreviewView(ctx).apply { this.preview = current } },
                        update = { it.preview = current })
                }
            }
        }
    }
}

private class AlivePreviewView(context: Context) : View(context) {
    var preview: AlivePreview? = null
        set(value) {
            field = value
            started = SystemClock.uptimeMillis()
            invalidate()
        }
    private var started = SystemClock.uptimeMillis()

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val p = preview ?: return
        p.draw(canvas, width, height, SystemClock.uptimeMillis() - started)
        if (isAttachedToWindow) postInvalidateOnAnimation()
    }
}
