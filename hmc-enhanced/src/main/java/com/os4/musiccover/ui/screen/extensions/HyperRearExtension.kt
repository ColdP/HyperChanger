// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 Lewewe (HyperMusicCover-Enhanced, https://github.com/Lewewe/HyperMusicCover-Enhanced)
package com.os4.musiccover.ui.screen.extensions

import android.content.Context
import android.os.Bundle
import android.os.SystemClock
import androidx.compose.runtime.Composable
import top.yukonga.miuix.kmp.basic.Text
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.os4.musiccover.HyperCanvasBridge
import com.os4.musiccover.HyperImmersiveSetup
import com.os4.musiccover.HyperImmersiveSetup.Step
import com.os4.musiccover.HyperRearBridge
import com.os4.musiccover.R
import com.os4.musiccover.ui.util.PageScaffold
import com.os4.musiccover.updater.HyperRearRelease
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal val HyperRearInfo = ExtensionInfo("HyperRear", "Beta", HyperRearRelease,
    R.drawable.ic_extension_hyperrear, R.string.hyperrear_downloading)

/**
 * The phones with the rear screen HyperRear is made for (17 Pro, 17 Pro Max, 18 Pro, 18 Pro Max), for before it
 * is installed; once it is, its own schema says (HyperRearModel.supported).
 */
private val REAR_DEVICES = setOf("pandora", "popsicle", "hongkong", "madrid")
internal val rearSupported = android.os.Build.DEVICE in REAR_DEVICES

private val GREEN = androidx.compose.ui.graphics.Color(0xFF388E3C)
private val AMBER = androidx.compose.ui.graphics.Color(0xFFE0A100)
private val RED = androidx.compose.ui.graphics.Color(0xFFD64545)

/** The rear launcher is back and has loaded a new hook within this; the setup step waits for it. */
private const val REAR_RESTART_MS = 10_000L

/**
 * HyperRear as the Extensions tab knows it: its state, read every couple of seconds, and its
 * setup. Its steps are HyperImmersive's, with the rear launcher in place of System UI and no
 * permissions of its own to grant.
 */
@Stable
internal class HyperRearModel(private val context: Context, private val scope: CoroutineScope) {
    val release = ReleaseState(HyperRearInfo)
    var state by mutableStateOf(Bundle())
        private set
    private var verifyUntil by mutableLongStateOf(0L)
    private var now by mutableLongStateOf(SystemClock.elapsedRealtime())
    private var manualScope by mutableStateOf(false)
    private var returningFromLsposed = false
    private var setupMessage by mutableStateOf("")
    private var setupBusy by mutableStateOf(false)
    /** Tries to wake it since the tab was last opened. */
    var wakes = 0
    /** Installed, but every try to wake it failed: HyperOS blocks it and there is no root. */
    private var silent by mutableStateOf(false)

    private val hook get() = if (state.containsKey("hookActive")) state.getBoolean("hookActive") else null
    private val scopeState get() = state.getString("scopeState")
    /** HyperRear stayed out of the rear launcher on purpose: "crashed" or "unknownBuild"; null otherwise. */
    private val hookProblem get() = state.getString("hookProblem")?.takeIf { hook != true }
    private val step get() = HyperImmersiveSetup.step(state.getBoolean("installed"), scopeState, hook,
        true, manualScope, now < verifyUntil)

    val canOpen get() = release.installedVersion != null && step == Step.READY

    /**
     * Its card's line on the rear screen app, as HyperCanvas's says whether Spotify is there:
     * hooked (green), not in the scope yet (amber), or not loaded yet (red). On a phone without
     * the rear screen, that instead.
     */
    val hookNote: Pair<Int, androidx.compose.ui.graphics.Color>? get() = when {
        !supported -> R.string.hyperrear_unsupported to RED
        release.installedVersion == null || state.isEmpty -> null
        hook == true -> R.string.hyperrear_hook_ok to GREEN
        hookProblem == "crashed" -> R.string.hyperrear_hook_crashed to RED
        hookProblem != null -> R.string.hyperrear_hook_unknown_build to RED
        scopeState != null && scopeState != "ready" -> R.string.hyperrear_hook_scope to AMBER
        else -> R.string.hyperrear_hook_waiting to RED
    }
    /** HyperRear's own word on this phone, when it is installed and says; an older one does not. */
    val supported get() = schema?.takeIf { it.containsKey("supported") }?.getBoolean("supported") ?: rearSupported

    /** Whether HMC-E has root, asked once (each su call can pop the root manager's toast); null until then. */
    var root by mutableStateOf<Boolean?>(null)
        private set
    val rootNote: Pair<Int, androidx.compose.ui.graphics.Color>? get() = when {
        !supported || release.installedVersion == null -> null
        root == true -> R.string.hyperrear_root_ok to GREEN
        root == false -> R.string.hyperrear_root_missing to AMBER
        else -> null
    }

    val status get() = when {
        !canOpen -> ExtensionStatus.SETUP
        state.getBoolean("enabled") -> ExtensionStatus.RUNNING
        else -> ExtensionStatus.OFF
    }

    val cardSetup: CardSetup get() {
        if (silent) return CardSetup(false, run = ::openAutostart, label = R.string.extension_allow_autostart,
            hint = R.string.extension_autostart_hint, message = setupMessage)
        // Setting up again cannot help here; a report can (the reason is the hook line above).
        if (hookProblem != null && release.installedVersion != null) return CardSetup(false,
            run = { context.startActivity(android.content.Intent(context, com.os4.musiccover.SendLogsActivity::class.java)
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) },
            label = R.string.extension_report)
        val current = step
        val ready = when {
            release.installedVersion == null || current == Step.CHECKING -> null
            else -> current == Step.READY
        }
        return CardSetup(ready, busy = setupBusy || current == Step.APPROVAL || current == Step.VERIFY,
            run = if (ready == false) ::runSetupStep else null,
            label = if (current == Step.RESTART) R.string.extension_restart_scopes else R.string.extension_set_up,
            message = setupMessage.ifEmpty {
                if (current == Step.REQUEST_SCOPE && scopeState == "approval-failed") {
                    context.getString(R.string.extension_setup_scope_failed)
                } else ""
            },
            hint = when (current) {
                Step.ENABLE -> R.string.hyperrear_setup_permissions_summary
                Step.REQUEST_SCOPE -> R.string.hyperrear_setup_request_scope
                Step.APPROVAL -> R.string.hyperrear_setup_scope_pending
                Step.RESTART -> R.string.hyperrear_setup_restart_summary
                Step.VERIFY -> R.string.extension_setup_verifying
                else -> null
            })
    }

    private fun runSetupStep() {
        val current = step
        runSetupAction {
            when (current) {
                Step.ENABLE -> {
                    returningFromLsposed = true
                    if (!HyperCanvasBridge.openLsposed(context, HyperRearRelease.PACKAGE)) {
                        returningFromLsposed = false
                        setupMessage = context.getString(R.string.hyperrear_setup_open_failed)
                    }
                }
                Step.REQUEST_SCOPE -> {
                    val answer = HyperRearBridge.requestScope(context)
                    if (answer.isEmpty) setupMessage = context.getString(R.string.extension_setup_scope_failed)
                    else accept(answer)
                }
                Step.RESTART -> if (extensionRestartHasRoot(context)) {
                    manualScope = false
                    now = SystemClock.elapsedRealtime()
                    verifyUntil = now + REAR_RESTART_MS
                    if (!HyperRearBridge.restartHost()) {
                        verifyUntil = 0L
                        setupMessage = context.getString(R.string.hyperrear_setup_restart_failed)
                    }
                }
                else -> Unit
            }
        }
    }

    private fun openAutostart() { HyperRearBridge.openAppInfo(context) }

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
                accept(HyperRearBridge.query(context))
                if (scopeState == "enable-module" && hook != true) {
                    HyperRearBridge.refreshActivation()
                    accept(HyperRearBridge.query(context))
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
        var answer = HyperRearBridge.query(context)
        // Installed but silent: HyperOS will not let this app start it. A few tries, first through
        // its activity (no root needed), then root; after that, ask for Autostart.
        val installed = HyperRearRelease.installedVersion(context) != null
        if (answer.isEmpty && wakes < 5 && installed) {
            wakes++
            // Once only: the first time, HyperOS may ask the user to allow it, one dialog per start.
            if (wakes > 1 || !HyperRearBridge.wakeWithoutRoot(context)) HyperRearBridge.wake()
            delay(500L)
            answer = HyperRearBridge.query(context)
        }
        silent = answer.isEmpty && wakes >= 5 && installed
        if (setupBusy) return
        accept(answer)
        if (installed && schema == null) loadSchema(context.resources.configuration.locales[0].toLanguageTag())
        if (installed && root == null) root = hasRoot()
        now = SystemClock.elapsedRealtime()
        if (verifyUntil != 0L && (hook == true || now >= verifyUntil)) {
            verifyUntil = 0L
            if (hook != true) setupMessage = context.getString(R.string.hyperrear_setup_hook_missing)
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

    /** Its settings page, from HyperRear itself; empty until read, or from a HyperRear without one. */
    var schema by mutableStateOf<Bundle?>(null)
        private set

    suspend fun loadSchema(locale: String) { schema = HyperRearBridge.schema(context, locale) }

    /** A setting changed on its page; [restartHost] once HyperRear has it, when the schema asks. */
    fun set(key: String, value: Any, restartHost: Boolean = false) {
        val values = Bundle().apply {
            when (value) {
                is Boolean -> putBoolean(key, value)
                is Int -> putInt(key, value)
            }
        }
        state = Bundle(state).apply { putAll(values) }
        scope.launch {
            HyperRearBridge.configure(context, values).takeIf { it.size() > 0 }?.let { state = it }
            if (restartHost) HyperRearBridge.restartHost()
        }
    }
}

@Composable
internal fun HyperRearUpdates(model: HyperRearModel, isCurrent: Boolean) {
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
internal fun HyperRearPage(model: HyperRearModel, isBlurEnabled: Boolean, extraBottomPadding: Dp, onBack: () -> Unit) {
    val context = LocalContext.current
    val state = model.state
    val locale = LocalConfiguration.current.locales[0].toLanguageTag()
    LaunchedEffect(model.release.installedVersion) { if (model.release.installedVersion == null) onBack() }
    LaunchedEffect(model.release.installedVersion, locale) { model.loadSchema(locale) }
    PageScaffold(title = HyperRearInfo.name, isBlurEnabled = isBlurEnabled,
        extraBottomPadding = extraBottomPadding, onBack = onBack,
        topGlow = rememberExtensionGlow(HyperRearInfo, model.release.installedVersion)) {
        item { ExtensionHeader(HyperRearInfo, state.getString("version") ?: model.release.installedVersion, model.status) }
        // An older build sends no schema: its page as it was.
        val schema = model.schema?.let { if (it.isEmpty) LegacySchemas.hyperRear(context) else it }
        if (schema != null) extensionSchemaItems(schema, state, onSet = model::set)
        item {
            ExtensionManageGroup(HyperRearInfo, model.release, R.string.hyperrear_uninstall_summary,
                R.string.hyperrear_removed, R.string.hyperrear_removed_restart_failed,
                R.string.hyperrear_remove_failed, uninstall = { c -> HyperRearBridge.uninstall(c) },
                onRemoved = onBack)
        }
    }
}
