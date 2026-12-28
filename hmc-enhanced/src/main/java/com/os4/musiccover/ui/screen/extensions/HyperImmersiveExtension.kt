// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 Lewewe (HyperMusicCover-Enhanced, https://github.com/Lewewe/HyperMusicCover-Enhanced)
package com.os4.musiccover.ui.screen.extensions

import android.content.Context
import android.os.Bundle
import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.os4.musiccover.HyperCanvasBridge
import com.os4.musiccover.HyperImmersiveBridge
import com.os4.musiccover.HyperImmersiveSetup
import com.os4.musiccover.HyperImmersiveSetup.Step
import com.os4.musiccover.ModuleBridge
import com.os4.musiccover.R
import com.os4.musiccover.ui.component.DropdownItem
import com.os4.musiccover.ui.component.MenuPopupDefaults
import com.os4.musiccover.ui.util.PageScaffold
import com.os4.musiccover.updater.HyperImmersiveRelease
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.ListPopupColumn
import top.yukonga.miuix.kmp.basic.PopupPositionProvider
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.overlay.OverlayListPopup
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.preference.WindowDropdownPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme

internal val HyperImmersiveInfo = ExtensionInfo("HyperImmersive", "Beta", HyperImmersiveRelease,
    R.drawable.ic_extension_hyperimmersive, R.string.hyperimmersive_downloading)

/** System UI takes this long to come back and load a new hook; the setup step waits for it. */
private const val STANDBY_RESTART_MS = 20_000L

/** Calendar and the watcher's notification are left out: StandBy opens and plays without them. */
private fun standbyPermissionsReady(state: Bundle) = state.getBoolean("notificationAccess") &&
    state.getBoolean("backgroundStart") && state.getBoolean("lockScreen")

/** HyperImmersive as the Extensions tab knows it: its state, read every couple of seconds, and its setup. */
@Stable
internal class HyperImmersiveModel(private val context: Context, private val scope: CoroutineScope) {
    val release = ReleaseState(HyperImmersiveInfo)
    var state by mutableStateOf(Bundle())
        private set
    private var verifyUntil by mutableLongStateOf(0L)
    private var now by mutableLongStateOf(SystemClock.elapsedRealtime())
    private var manualScope by mutableStateOf(false)
    private var returningFromLsposed = false
    private var setupMessage by mutableStateOf("")
    /** Tries to wake it since the tab was last opened. */
    var wakes = 0
    /** Installed, but every try to wake it failed: HyperOS blocks it and there is no root. */
    private var silent by mutableStateOf(false)

    private val hook get() = if (state.containsKey("hookActive")) state.getBoolean("hookActive") else null
    val permissionsReady get() = if (state.containsKey("notificationAccess")) standbyPermissionsReady(state) else null
    private val scopeState get() = state.getString("scopeState")
    private val step get() = HyperImmersiveSetup.step(state.getBoolean("installed"), scopeState, hook,
        permissionsReady, manualScope, now < verifyUntil)

    val enabled get() = state.getBoolean("enabled")
    val canOpen get() = release.installedVersion != null && step == Step.READY
    val status get() = when {
        !canOpen -> ExtensionStatus.SETUP
        state.getBoolean("watching") -> ExtensionStatus.RUNNING
        else -> ExtensionStatus.OFF
    }

    private var setupBusy by mutableStateOf(false)

    val cardSetup: CardSetup get() {
        if (silent) return CardSetup(false, run = ::openAutostart, label = R.string.extension_allow_autostart,
            hint = R.string.extension_autostart_hint, message = setupMessage)
        val current = step
        val ready = when {
            release.installedVersion == null || current == Step.CHECKING -> null
            else -> current == Step.READY
        }
        val hint = when (current) {
            Step.ENABLE -> R.string.hyperimmersive_setup_permissions_summary
            Step.REQUEST_SCOPE -> R.string.hyperimmersive_setup_request_scope
            Step.APPROVAL -> R.string.hyperimmersive_setup_scope_pending
            Step.RESTART -> R.string.hyperimmersive_setup_restart_summary
            Step.VERIFY -> R.string.extension_setup_verifying
            Step.GRANT -> R.string.hyperimmersive_grant
            else -> null
        }
        return CardSetup(ready, busy = setupBusy || current == Step.APPROVAL || current == Step.VERIFY,
            run = if (ready == false) ::runSetupStep else null,
            label = when (current) {
                Step.RESTART -> R.string.extension_restart_scopes
                Step.GRANT -> R.string.extension_grant
                else -> R.string.extension_set_up
            },
            message = setupMessage.ifEmpty {
                if (current == Step.REQUEST_SCOPE && scopeState == "approval-failed") {
                    context.getString(R.string.extension_setup_scope_failed)
                } else ""
            }, hint = hint)
    }

    private fun runSetupStep() {
        val current = step
        runSetupAction {
            when (current) {
                Step.ENABLE -> {
                    returningFromLsposed = true
                    if (!HyperCanvasBridge.openLsposed(context, HyperImmersiveRelease.PACKAGE)) {
                        returningFromLsposed = false
                        setupMessage = context.getString(R.string.hyperimmersive_setup_open_failed)
                    }
                }
                Step.REQUEST_SCOPE -> {
                    val answer = HyperImmersiveBridge.requestScope(context)
                    if (answer.isEmpty) setupMessage = context.getString(R.string.extension_setup_scope_failed)
                    else accept(answer)
                }
                Step.RESTART -> {
                    if (extensionRestartHasRoot(context)) {
                        manualScope = false
                        now = SystemClock.elapsedRealtime()
                        verifyUntil = now + STANDBY_RESTART_MS
                        if (!withContext(Dispatchers.IO + NonCancellable) { ModuleBridge.restartSystemUi() }) {
                            verifyUntil = 0L
                            setupMessage = context.getString(R.string.hyperimmersive_setup_restart_failed)
                        }
                    }
                }
                Step.GRANT -> if (!grant()) setupMessage = context.getString(R.string.hyperimmersive_grant_failed)
                else -> Unit
            }
        }
    }

    private fun openAutostart() { HyperImmersiveBridge.openAppInfo(context) }

    fun onResume() {
        // Back from its app info page, maybe with Autostart on: try again.
        if (silent) {
            silent = false
            wakes = 0
        }
        if (!returningFromLsposed) return
        scope.launch {
            // The launch call can still be returning when Android dispatches ON_RESUME.
            while (setupBusy) delay(50L)
            if (!returningFromLsposed) return@launch
            returningFromLsposed = false
            runSetupAction {
                accept(HyperImmersiveBridge.query(context))
                if (scopeState == "enable-module" && hook != true) {
                    HyperImmersiveBridge.refreshActivation()
                    accept(HyperImmersiveBridge.query(context))
                }
                manualScope = state.getBoolean("installed") && scopeState == null
            }
        }
    }

    private fun runSetupAction(action: suspend () -> Unit) {
        if (setupBusy) return
        setupBusy = true
        setupMessage = ""
        scope.launch {
            try { action() } finally { setupBusy = false }
        }
    }

    suspend fun poll() {
        if (setupBusy) return
        var answer = HyperImmersiveBridge.query(context)
        // Installed but silent: HyperOS will not let this app start it. A few tries: the new
        // process can abort in zygote before any of its code runs (seen right after a force
        // stop), and a copy signed by someone else stays silent however awake it is.
        // First through its activity (no root needed; HyperOS may ask the user to allow it, one
        // dialog per start, so once only), then root; after that, ask for Autostart.
        val installed = HyperImmersiveRelease.installedVersion(context) != null
        if (answer.isEmpty && wakes < 5 && installed) {
            wakes++
            if (wakes > 1 || !HyperImmersiveBridge.wakeWithoutRoot(context)) HyperImmersiveBridge.wake()
            delay(500L)
            answer = HyperImmersiveBridge.query(context)
        }
        silent = answer.isEmpty && wakes >= 5 && installed
        if (setupBusy) return
        accept(answer)
        now = SystemClock.elapsedRealtime()
        if (verifyUntil != 0L && (hook == true || now >= verifyUntil)) {
            verifyUntil = 0L
            if (hook != true) setupMessage = context.getString(R.string.hyperimmersive_setup_hook_missing)
        }
    }

    private fun accept(answer: Bundle) {
        val previous = release.installedVersion
        release.refreshLocal(context)
        if (release.installedVersion != previous || release.installedVersion == null) {
            manualScope = false
            verifyUntil = 0L
            setupMessage = ""
            state = Bundle()
        }
        if (release.installedVersion != null && !answer.isEmpty) state = answer
    }

    var schema by mutableStateOf<Bundle?>(null)
        private set

    suspend fun loadSchema(locale: String) { schema = HyperImmersiveBridge.schema(context, locale) }

    /** A setting changed on its page. */
    fun set(key: String, value: Any, @Suppress("UNUSED_PARAMETER") restartHost: Boolean) {
        when (value) {
            is Boolean -> set(key, value)
            is Int -> set(key, value)
        }
    }

    fun set(key: String, on: Boolean) {
        state = Bundle(state).apply { putBoolean(key, on) }
        scope.launch { HyperImmersiveBridge.configure(context, key, on).takeIf { it.size() > 0 }?.let { state = it } }
    }

    fun set(key: String, value: Int) {
        state = Bundle(state).apply { putInt(key, value) }
        scope.launch { HyperImmersiveBridge.configure(context, key, value).takeIf { it.size() > 0 }?.let { state = it } }
    }

    suspend fun grant(): Boolean {
        val granted = HyperImmersiveBridge.grant()
        val answer = HyperImmersiveBridge.query(context)
        accept(answer)
        return granted && standbyPermissionsReady(answer)
    }
}

@Composable
internal fun HyperImmersiveUpdates(model: HyperImmersiveModel, isCurrent: Boolean) {
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, model, isCurrent) {
        val observer = LifecycleEventObserver { _, event ->
            if (isCurrent && event == Lifecycle.Event.ON_RESUME) model.onResume()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(isCurrent) {
        model.wakes = 0
        if (isCurrent) while (true) {
            model.poll()
            delay(2000L)
        }
    }
}

@Composable
private fun StandbyGrantRow(model: HyperImmersiveModel) {
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    var message by remember { mutableStateOf("") }
    var granting by remember { mutableStateOf(false) }
    val state = model.state
    fun yes(key: String) = resources.getString(
        if (state.getBoolean(key)) R.string.hyperimmersive_allowed else R.string.hyperimmersive_missing)
    ArrowPreference(title = stringResource(R.string.hyperimmersive_grant),
        summary = message.ifEmpty {
            stringResource(R.string.hyperimmersive_grant_summary,
                yes("notificationAccess"), yes("backgroundStart"), yes("notifications"), yes("calendar"), yes("lockScreen"))
        },
        enabled = !granting,
        onClick = {
            granting = true
            message = ""
            scope.launch {
                if (!model.grant()) message = resources.getString(R.string.hyperimmersive_grant_failed)
                granting = false
            }
        })
}

@Composable
internal fun HyperImmersivePage(model: HyperImmersiveModel, isBlurEnabled: Boolean, extraBottomPadding: Dp, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state = model.state
    val locale = LocalConfiguration.current.locales[0].toLanguageTag()
    LaunchedEffect(model.release.installedVersion) { if (model.release.installedVersion == null) onBack() }
    LaunchedEffect(model.release.installedVersion, locale) { model.loadSchema(locale) }
    PageScaffold(title = HyperImmersiveInfo.name, isBlurEnabled = isBlurEnabled,
        extraBottomPadding = extraBottomPadding, onBack = onBack,
        topGlow = rememberExtensionGlow(HyperImmersiveInfo, model.release.installedVersion)) {
        item { ExtensionHeader(HyperImmersiveInfo, state.getString("version") ?: model.release.installedVersion, model.status) }
        // An older build sends no schema: its page as it was.
        val schema = model.schema?.let { if (it.isEmpty) LegacySchemas.hyperImmersive(context) else it }
        if (schema != null) extensionSchemaItems(schema, state,
            onAction = { method -> scope.launch { HyperImmersiveBridge.action(context, method) } }, onSet = model::set)
        // Only while something is missing; the list's card asks for the same.
        if (model.permissionsReady == false) item {
            ExtensionGroup(R.string.extension_group_permissions) { StandbyGrantRow(model) }
        }
        item {
            ExtensionManageGroup(HyperImmersiveInfo, model.release, R.string.hyperimmersive_uninstall_summary,
                R.string.hyperimmersive_removed, R.string.hyperimmersive_removed_restart_failed,
                R.string.hyperimmersive_remove_failed, uninstall = { c -> HyperImmersiveBridge.uninstall(c) },
                onRemoved = onBack)
        }
    }
}

/**
 * A delay of StandBy's, in seconds: a number on the left, its unit on the right, both at the
 * row's end. What is typed applies as soon as it is in range; leaving the box puts anything else
 * back in range. 0 means never, with a warning under the row.
 */
@Composable
internal fun StandbyTimeRow(title: String, summary: String, stored: Int, range: IntRange,
                            enabled: Boolean, neverWarning: String,
                            onChange: (Int) -> Unit) {
    var minutes by remember { mutableStateOf(stored % 60 == 0) }
    fun shown(value: Int) = (if (minutes) value / 60 else value).toString()
    var text by remember { mutableStateOf(shown(stored)) }
    var showUnits by remember { mutableStateOf(false) }
    var focused by remember { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    fun typed() = text.toIntOrNull()?.let { if (minutes) it * 60 else it }
    fun settled(): Int {
        val value = typed() ?: stored
        if (value == 0) return 0
        return value.coerceIn(if (minutes) maxOf(range.first, 60) else range.first, range.last)
    }
    fun settle() {
        val value = settled()
        text = shown(value)
        onChange(value)
    }
    // The page reads the state again every couple of seconds: only a real change moves the box.
    LaunchedEffect(stored) {
        if (!focused && typed() != stored) {
            minutes = stored % 60 == 0
            text = shown(stored)
        }
    }
    val unitNames = listOf(stringResource(R.string.hyperimmersive_idle_unit_seconds),
        stringResource(R.string.hyperimmersive_idle_unit_minutes))
    val colors = MiuixTheme.colorScheme
    val shape = RoundedCornerShape(10.dp)
    BasicComponent(title = title, summary = summary, enabled = enabled,
        endActions = {
            Row(Modifier.alpha(if (enabled) 1f else .5f), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                BasicTextField(value = text, enabled = enabled, singleLine = true,
                    onValueChange = { new ->
                        text = new.filter(Char::isDigit).take(5)
                        typed()?.takeIf { it in range || it == 0 }?.let(onChange)
                    },
                    textStyle = TextStyle(color = colors.onSurface, fontSize = 15.sp, textAlign = TextAlign.Center),
                    cursorBrush = SolidColor(colors.primary),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }),
                    modifier = Modifier.width(76.dp).clip(shape).background(colors.secondaryContainer)
                        .padding(vertical = 9.dp)
                        .onFocusChanged {
                            if (focused && !it.isFocused) settle()
                            focused = it.isFocused
                        })
                Box {
                    Text(unitNames[if (minutes) 1 else 0], fontSize = 15.sp, maxLines = 1,
                        modifier = Modifier.clip(shape).background(colors.secondaryContainer)
                            .clickable(enabled = enabled) { focus.clearFocus(); showUnits = true }
                            .padding(horizontal = 12.dp, vertical = 9.dp))
                    OverlayListPopup(show = showUnits,
                        popupPositionProvider = MenuPopupDefaults.MenuPositionProvider,
                        alignment = PopupPositionProvider.Align.TopEnd,
                        onDismissRequest = { showUnits = false }) {
                        ListPopupColumn {
                            unitNames.forEachIndexed { index, name ->
                                DropdownItem(text = name, optionSize = unitNames.size, index = index,
                                    onSelectedIndexChange = {
                                        showUnits = false
                                        minutes = index == 1
                                        settle()
                                    })
                            }
                        }
                    }
                }
            }
        })
    if (stored == 0) Text(neverWarning, color = Color(0xFFD64545), fontSize = 12.sp,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp))
}
