// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 zyl6932 (HyperMusicCover, https://github.com/zyl6932/HyperMusicCover)
// Modifications Copyright (C) 2026 Lewewe (HyperMusicCover-Enhanced, https://github.com/Lewewe/HyperMusicCover-Enhanced)
package com.os4.musiccover.ui.screen.about

import android.content.Context
import com.os4.musiccover.ui.component.AppCardRadius
import com.os4.musiccover.ui.component.GlassTextButton
import com.os4.musiccover.ui.util.LocalPopupBackdrop
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.os4.musiccover.BuildConfig
import com.os4.musiccover.R
import com.os4.musiccover.updater.InstallOutcome
import com.os4.musiccover.updater.UpdateApi
import com.os4.musiccover.updater.UpdateCheck
import com.os4.musiccover.ui.component.markdown.MarkdownContent
import com.os4.musiccover.updater.UpdateInfo
import com.os4.musiccover.updater.UpdateInstaller
import kotlinx.coroutines.delay
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.LinearProgressIndicator
import top.yukonga.miuix.kmp.basic.Text as MiuixText
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.theme.LocalDismissState
import top.yukonga.miuix.kmp.theme.MiuixTheme.colorScheme
import top.yukonga.miuix.kmp.glass.GlassDialog

private const val POLL_MS = 200L

/** Manual updates and feedback belong to the Enhanced fork. */
private const val RELEASES_PAGE = "https://github.com/Lewewe/HyperMusicCover-Enhanced/releases"
private const val FEEDBACK_PAGE = "https://github.com/Lewewe/HyperMusicCover-Enhanced/issues"

/**
 * Every piece of state the updater needs.
 *
 * This app has no ViewModel and this is not the place to introduce one, but the update state does
 * not belong to the page's content composable either: the dialogs render outside the Scaffold,
 * the install runs in a process-scoped coroutine, and its verdict arrives on a broadcast
 * receiver. One holder beats threading eight parameters through two composables.
 */
@Stable
internal class UpdateStates {
    var update by mutableStateOf<UpdateInfo?>(null)
    var installing by mutableStateOf(false)
    /** Download progress in 0..1, or null while unknown; see [UpdateInstaller.progress]. */
    var progress by mutableStateOf<Float?>(null)
    /** What the last attempt has to say, shown in a dialog. Null while there is nothing to say. */
    var status by mutableStateOf<String?>(null)
    var notes by mutableStateOf(false)
    /** The "already on the latest version" dialog, opened from the version number. */
    var latest by mutableStateOf(false)
    var links by mutableStateOf(false)
}

/** What the page reads, and the three things it can ask for. */
@Stable
class UpdateController internal constructor(internal val states: UpdateStates) {

    val update: UpdateInfo? get() = states.update
    val installing: Boolean get() = states.installing
    val progress: Float? get() = states.progress
    val status: String? get() = states.status

    val showNotes: () -> Unit = { states.notes = true }
    val showLinks: () -> Unit = { states.links = true }

    /**
     * Tapping the version number: the changelog when there is a release to read, otherwise the
     * "already on the latest" dialog. The latter is its own dialog rather than a [status] string
     * because it is not an error - it deserves the changelog's own title/summary/body shape.
     */
    fun showVersionNotes() {
        if (states.update != null) states.notes = true else states.latest = true
    }

    /**
     * Download the release being offered and hand it to the system installer.
     *
     * Nothing here reports through a Toast. Toasts are silently dropped for any app whose
     * notifications are off, and this app never asks for `POST_NOTIFICATIONS`, so a Toast-drawn
     * failure looks exactly like nothing happening - which is how the first version of this
     * behaved on the device it was built for. Every message below lands in [states] instead, and
     * the About page renders it itself.
     */
    fun directUpdate(context: Context) {
        val target = states.update ?: return
        if (states.installing) return
        states.installing = true
        states.status = null
        UpdateInstaller.start(
            context,
            target.apkUrl,
            com.os4.musiccover.updater.UpdateApi.apkFileName(target.versionName),
        )
    }

    /**
     * Dismisses the download dialog and aborts the download in flight.
     *
     * The download's coroutine reports [InstallOutcome.Cancelled], which the poll loop swallows
     * without a message - cancelling is the user's own action, not an error to explain.
     */
    fun cancelUpdate() {
        if (!states.installing) return
        UpdateInstaller.cancel()
        states.installing = false
    }
}

/**
 * Builds the controller and runs everything that has to happen on its behalf.
 *
 * The effects live here rather than in the page because they belong to the updater's lifetime,
 * not the page's: the check is cached across visits, the recovery answer is read once per process,
 * and the install outlives the composition that started it.
 */
@Composable
fun rememberUpdateController(isCurrent: () -> Boolean): UpdateController {
    val context = LocalContext.current
    // LocalResources, not context.getString: the latter is not configuration-aware, and lint
    // fails the build on it (LocalContextGetResourceValueCall).
    val resources = LocalResources.current
    // Package eligibility is checked here; downloaded APK identity is checked before installation.
    // There is no switch for it - checking for updates is not something this app turns off.
    val allowed = remember { UpdateApi.enabled(context) }
    val states = remember {
        UpdateStates().apply {
            update = UpdateCheck.result
            installing = UpdateInstaller.inFlight
        }
    }

    // Home asks as the app opens, since its card is the answer; this picks up what is already
    // known and re-asks only if it has gone stale - the interval in UpdateCheck is what keeps that
    // from being a request per visit.
    //
    // Keyed on whether this page is the one on screen, not on a counter the tab bar bumps: the
    // counter made every page's effects restart on every tab change, so passing through to About
    // was enough to send this one. It only runs while the page is actually in front now.
    val current = isCurrent()
    LaunchedEffect(current, allowed) {
        if (!current) return@LaunchedEffect
        states.update = UpdateCheck.result
        if (!allowed) return@LaunchedEffect
        UpdateCheck.refresh(context)
        states.update = UpdateCheck.result
    }

    // The install itself is the installer app's business; all this waits for is the moment the
    // APK has been handed over, or the reason it could not be. There is no deadline any more -
    // nothing here depends on a confirmation screen coming back.
    LaunchedEffect(states.installing, allowed) {
        if (!states.installing || !allowed) return@LaunchedEffect
        while (true) {
            states.progress = UpdateInstaller.progress
            when (val outcome = UpdateInstaller.lastOutcome) {
                is InstallOutcome.NoInstaller -> {
                    states.installing = false
                    states.status = resources.getString(R.string.update_no_installer)
                    return@LaunchedEffect
                }

                is InstallOutcome.SavedToDownloads -> {
                    states.installing = false
                    states.status = resources.getString(R.string.update_saved_to_downloads, outcome.name)
                    return@LaunchedEffect
                }

                is InstallOutcome.NotOurs -> {
                    states.installing = false
                    states.status = resources.getString(R.string.update_not_ours)
                    return@LaunchedEffect
                }

                is InstallOutcome.Failed -> {
                    states.installing = false
                    states.status = resources.getString(R.string.update_failed, outcome.message)
                    return@LaunchedEffect
                }

                is InstallOutcome.Installed, is InstallOutcome.HandedOff -> {
                    states.installing = false
                    return@LaunchedEffect
                }

                is InstallOutcome.Cancelled -> {
                    states.installing = false
                    return@LaunchedEffect
                }

                null -> Unit
            }
            if (!UpdateInstaller.inFlight) {
                states.installing = false
                return@LaunchedEffect
            }
            delay(POLL_MS)
        }
    }

    return remember { UpdateController(states) }
}

/**
 * `有可用更新：x.y.z`, and it is a button.
 *
 * InstallerX Revived's About page has this same line as plain text, because it has nowhere to take a
 * tap: its release JSON never deserializes the notes and its update dialog is a pair of links out
 * to GitHub. Here the line is the way into the release notes, so the one thing a person wants
 * after reading "there is a new version" - what changed - is one tap away.
 */
@Composable
fun UpdateHint(modifier: Modifier = Modifier, update: UpdateInfo?, onShowNotes: () -> Unit) {
    if (update == null) return
    MiuixText(
        // The touch target is the whole width, but the press feedback is off: clickable would
        // otherwise paint its indication across that full width, which on a line of text reads as
        // a band of shadow appearing under the finger rather than as the text being pressed.
        modifier = modifier
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onShowNotes,
            )
            .padding(vertical = 8.dp),
        color = colorScheme.primary,
        text = stringResource(R.string.update_available, update.versionName),
        fontSize = 14.sp,
        textAlign = TextAlign.Center,
    )
}

/** Where to get it by hand. Installing it directly is the Home page's update card. */
@Composable
fun UpdateRows(onGetUpdate: () -> Unit) {
    ArrowPreference(
        title = stringResource(R.string.get_update),
        summary = stringResource(R.string.get_update_detail),
        onClick = onGetUpdate,
    )
}

/**
 * All four dialogs, rendered together after the page's Scaffold.
 *
 * They open their own windows, so they must not be nested inside the page's content - and three
 * independent flags drive them rather than one, because they are three different things: what
 * changed, where else to get it, and which mirror to fetch through.
 */
@Composable
fun UpdateDialogs(controller: UpdateController) {
    val states = controller.states
    val context = LocalContext.current
    UpdateNotesDialog(
        show = states.notes,
        update = controller.update,
        onDismiss = { states.notes = false },
        onConfirm = {
            states.notes = false
            controller.directUpdate(context)
        },
    )
    UpdateLinksDialog(states.links) { states.links = false }
    UpdateStatusDialog(controller.status) { states.status = null }
    UpdateLatestDialog(states.latest) { states.latest = false }
    UpdateProgressDialog(states.installing, controller.progress, controller::cancelUpdate)
}

/** Everything the install has to say, shown in the page rather than in a Toast. */
@Composable
internal fun UpdateStatusDialog(status: String?, onDismiss: () -> Unit) {
    if (status == null) return
    var open by remember { mutableStateOf(true) } // false plays the exit animation; the caller drops it after
    GlassDialog(backdrop = LocalPopupBackdrop.current,
        show = open,
        title = stringResource(R.string.update_status_title),
        onDismissRequest = { open = false },
        onDismissFinished = onDismiss,
    ) {
        val dismiss = LocalDismissState.current
        Column {
            MiuixText(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 320.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(bottom = 8.dp),
                text = status,
                fontSize = 14.sp,
                color = colorScheme.onSurface,
            )
            GlassTextButton(
                modifier = Modifier.fillMaxWidth(),
                text = stringResource(R.string.update_close),
                onClick = { dismiss?.invoke() },
            )
        }
    }
}

/**
 * "Already on the latest version", opened from the version number when nothing newer is offered.
 *
 * Kept in the same [GlassDialog] shape as the changelog - a title, a version summary, a body,
 * and a close button - rather than routed through [UpdateStatusDialog], because that one is for
 * things that went wrong and this one is not an error. HyperNavBar's UpdateDialog is the model.
 */
@Composable
private fun UpdateLatestDialog(show: Boolean, onDismiss: () -> Unit) {
    GlassDialog(backdrop = LocalPopupBackdrop.current,
        show = show,
        title = stringResource(R.string.update_status_title),
        summary = stringResource(R.string.update_current_version, BuildConfig.VERSION_NAME),
        onDismissRequest = onDismiss,
    ) {
        val dismiss = LocalDismissState.current
        Column {
            MiuixText(
                modifier = Modifier.padding(bottom = 8.dp),
                text = stringResource(R.string.update_latest),
                fontSize = 14.sp,
                color = colorScheme.onSurface,
            )
            GlassTextButton(
                modifier = Modifier.fillMaxWidth(),
                text = stringResource(R.string.update_close),
                onClick = { dismiss?.invoke() },
            )
        }
    }
}

/**
 * The download itself, as a dialog rather than an inline bar.
 *
 * Copied from KernelSU's Miuix dialogs: the standard dialog ([GlassDialog] now) with its own title and a
 * `Column(Modifier.fillMaxWidth())` body - no custom title alignment, no custom corner radius.
 * Dismissing it (tap outside or back) cancels the download rather than just hiding the dialog.
 */
@Composable
private fun UpdateProgressDialog(show: Boolean, progress: Float?, onCancel: () -> Unit) {
    GlassDialog(backdrop = LocalPopupBackdrop.current,
        show = show,
        title = stringResource(R.string.update_downloading),
        onDismissRequest = onCancel,
    ) {
        val percent = progress?.let { (it * 100).toInt().coerceIn(0, 100) }
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                LinearProgressIndicator(progress = progress, modifier = Modifier.weight(1f))
                Spacer(Modifier.width(12.dp))
                MiuixText(
                    text = if (percent != null) stringResource(R.string.update_percent, percent) else "",
                    fontSize = 14.sp,
                    color = colorScheme.onSurfaceVariantSummary,
                )
            }
        }
    }
}

/**
 * What changed in the release being offered, and the way into it.
 *
 * KernelSU's shape, which is what this follows: the changelog is the body of the dialog and the
 * confirm button is the update itself, so reading what is about to be installed and agreeing to
 * it are one step rather than two.
 */
@Composable
internal fun UpdateNotesDialog(
    show: Boolean,
    update: UpdateInfo?,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    if (update == null) return
    ChangelogDialog(show, update.versionName, update.notes, onDismiss, onConfirm)
}

/** [UpdateNotesDialog]'s body for any release: the extensions' cards use it too. */
@Composable
internal fun ChangelogDialog(
    show: Boolean,
    version: String,
    notes: String,
    onDismiss: () -> Unit,
    /** Null: nothing to install, the dialog only closes. */
    onConfirm: (() -> Unit)?,
) {
    GlassDialog(backdrop = LocalPopupBackdrop.current,
        show = show,
        title = stringResource(R.string.update_notes_title),
        summary = version,
        onDismissRequest = onDismiss,
    ) {
        // The documented way out of a GlassDialog from inside its own content; the buttons do
        // not need the callback threaded in to reach it.
        val dismiss = LocalDismissState.current
        Column {
            if (notes.isBlank()) {
                MiuixText(
                    modifier = Modifier.padding(bottom = 8.dp),
                    text = stringResource(R.string.update_notes_empty),
                    fontSize = 14.sp,
                    color = colorScheme.onSurface,
                )
            } else {
                MarkdownContent(
                    modifier = Modifier.padding(bottom = 8.dp),
                    content = notes,
                )
            }
            // The same row KernelSU lays out: the two buttons share the width, the confirm one
            // carries the primary colour, and a 20dp spacer keeps them off each other.
            Row(
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.padding(top = 12.dp),
            ) {
                GlassTextButton(
                    modifier = Modifier.weight(1f),
                    text = stringResource(R.string.update_cancel),
                    onClick = { dismiss?.invoke() },
                )
                if (onConfirm != null) {
                    Spacer(Modifier.width(20.dp))
                    GlassTextButton(
                        modifier = Modifier.weight(1f),
                        text = stringResource(R.string.update_confirm),
                        onClick = onConfirm,
                        primary = true,
                    )
                }
            }
        }
    }
}

/** Where to get it by hand, kept as InstallerX Revived has it: links out, and nothing about this build. */
@Composable
private fun UpdateLinksDialog(show: Boolean, onDismiss: () -> Unit) {
    val uriHandler = LocalUriHandler.current
    GlassDialog(backdrop = LocalPopupBackdrop.current,
        show = show,
        title = stringResource(R.string.get_update),
        onDismissRequest = onDismiss,
    ) {
        val dismiss = LocalDismissState.current
        Column {
            Card(modifier = Modifier.padding(bottom = 8.dp), cornerRadius = AppCardRadius) {
                BasicComponent(
                    title = "GitHub",
                    onClick = {
                        uriHandler.openUri(RELEASES_PAGE)
                        dismiss?.invoke()
                    },
                )
                BasicComponent(
                    title = stringResource(R.string.about_feedback),
                    onClick = {
                        uriHandler.openUri(FEEDBACK_PAGE)
                        dismiss?.invoke()
                    },
                )
            }
            GlassTextButton(
                modifier = Modifier.fillMaxWidth(),
                text = stringResource(R.string.update_cancel),
                onClick = { dismiss?.invoke() },
            )
        }
    }
}
