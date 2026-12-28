// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 Lewewe (HyperMusicCover-Enhanced, https://github.com/Lewewe/HyperMusicCover-Enhanced)
package com.os4.musiccover.ui.screen.extensions

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.os4.musiccover.ModuleBridge
import com.os4.musiccover.R
import com.os4.musiccover.ui.component.GlassPanel
import com.os4.musiccover.ui.screen.features.SearchBar
import com.os4.musiccover.ui.util.PageScaffold
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.SmallTitle

/**
 * The Extensions tab: every extension's card, and the page of the one opened. Each extension's
 * state lives here, read once for both, while the tab is shown.
 */
@Composable
internal fun ExtensionsPageView(canvas: HyperCanvasModel, standby: HyperImmersiveModel, rear: HyperRearModel,
    alive: HyperStanzaModel, isBlurEnabled: Boolean, isCurrent: Boolean, extraBottomPadding: Dp) {
    val context = LocalContext.current
    HyperCanvasUpdates(canvas, isCurrent)
    HyperImmersiveUpdates(standby, isCurrent)
    HyperRearUpdates(rear, isCurrent)
    HyperStanzaUpdates(alive, isCurrent)
    val mask = remember { ReleaseState(HyperMaskInfo) }
    var module by remember { mutableStateOf(ModuleBridge.State()) }
    LaunchedEffect(isCurrent) {
        if (isCurrent) {
            mask.refreshLocal(context)
            module = ModuleBridge.queryAlive(context)
            canvas.release.refreshLocal(context)
            standby.release.refreshLocal(context)
            rear.release.refreshLocal(context)
            alive.release.refreshLocal(context)
            canvas.release.check(context)
            standby.release.check(context)
            rear.release.check(context) // Unsupported phones too: its changelog is still readable.
            alive.release.check(context)
            mask.check(context)
        }
    }
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    BackHandler(enabled = isCurrent && selected != null) { selected = null }
    var query by rememberSaveable { mutableStateOf("") }
    @Composable
    fun shows(name: String, summary: Int) =
        "$name ${stringResource(summary)}".contains(query.trim(), ignoreCase = true)
    val canvasShown = shows(HyperCanvasInfo.name, R.string.hypercanvas_list_summary)
    val standbyShown = shows(HyperImmersiveInfo.name, R.string.hyperimmersive_list_summary)
    val aliveShown = shows(HyperStanzaInfo.name, R.string.hyperstanza_list_summary)
    val rearShown = shows(HyperRearInfo.name, R.string.hyperrear_list_summary)
    val oceanShown = shows("HyperOcean", R.string.hyperocean_list_summary)
    val maskShown = shows(HyperMaskInfo.name, R.string.hypermask_list_summary)
    val setMask = { on: Boolean ->
        module = module.copy(maskSwap = on)
        ModuleBridge.setMaskSwap(context, on)
    }
    val setMaskStyle = { style: Int ->
        module = module.copy(maskStyle = style)
        ModuleBridge.setMaskStyle(context, style)
    }
    AnimatedContent(targetState = selected, label = "Extension navigation",
        transitionSpec = {
            val direction = if (targetState != null) 1 else -1
            (slideInHorizontally(tween(280)) { it / 6 * direction } + fadeIn(tween(220))) togetherWith
                (slideOutHorizontally(tween(280)) { -it / 8 * direction } + fadeOut(tween(160)))
        }) { page ->
        val back = { selected = null }
        when (page) {
            HyperCanvasInfo.name -> HyperCanvasPage(canvas, isBlurEnabled, extraBottomPadding, back)
            HyperImmersiveInfo.name -> HyperImmersivePage(standby, isBlurEnabled, extraBottomPadding, back)
            HyperRearInfo.name -> HyperRearPage(rear, isBlurEnabled, extraBottomPadding, back)
            HyperStanzaInfo.name -> HyperStanzaPage(alive, isBlurEnabled, extraBottomPadding, back)
            HyperMaskInfo.name -> HyperMaskPage(mask, module, setMask, setMaskStyle, isBlurEnabled, extraBottomPadding, back)
            else -> PageScaffold(title = stringResource(R.string.tab_extensions), isBlurEnabled = isBlurEnabled,
                extraBottomPadding = extraBottomPadding, onBack = null) {
                // Keyed: a filtered card must not take over another card's remembered icon.
                item(key = "search") {
                    SearchBar(query, { query = it }, Modifier.padding(horizontal = 12.dp).padding(vertical = 12.dp),
                        hint = R.string.search_extensions)
                }
                if (!(canvasShown || standbyShown || aliveShown || rearShown || maskShown || oceanShown)) item(key = "none") {
                    GlassPanel(Modifier.padding(horizontal = 12.dp)) {
                        BasicComponent(summary = stringResource(R.string.search_no_extension))
                    }
                }
                if (canvasShown) item(key = "canvas") {
                    ExtensionHeroCard(HyperCanvasInfo, canvas.release, stringResource(R.string.hypercanvas_list_summary),
                        canvas.cardSetup, onOpen = { if (canvas.canOpen) selected = HyperCanvasInfo.name },
                        needsScoped = canvas.scoped, animateButton = isCurrent)
                }
                if (standbyShown) item(key = "standby") {
                    ExtensionHeroCard(HyperImmersiveInfo, standby.release, stringResource(R.string.hyperimmersive_list_summary),
                        standby.cardSetup, onOpen = { if (standby.canOpen) selected = HyperImmersiveInfo.name },
                        animateButton = isCurrent)
                }
                if (aliveShown) item(key = "alive") {
                    ExtensionHeroCard(HyperStanzaInfo, alive.release, stringResource(R.string.hyperstanza_list_summary),
                        alive.cardSetup, onOpen = { if (alive.canOpen) selected = HyperStanzaInfo.name },
                        animateButton = isCurrent,
                        lines = if (alive.restartNeeded) listOf(stringResource(R.string.hyperstanza_restart_needed) to Color(0xFFE0A100)) else emptyList())
                }
                if (rearShown) item(key = "rear") {
                    ExtensionHeroCard(HyperRearInfo, rear.release, stringResource(R.string.hyperrear_list_summary),
                        rear.cardSetup, onOpen = { if (rear.canOpen) selected = HyperRearInfo.name },
                        animateButton = isCurrent,
                        lines = listOfNotNull(rear.hookNote, rear.rootNote).map { (text, color) -> stringResource(text) to color },
                        offerDownload = rearSupported)
                }
                if (maskShown) item(key = "mask") {
                    ExtensionHeroCard(HyperMaskInfo, mask, stringResource(R.string.hypermask_list_summary),
                        CardSetup(ready = true), onOpen = { selected = HyperMaskInfo.name },
                        animateButton = isCurrent)
                }
                if (oceanShown) item(key = "soon") { SmallTitle(text = stringResource(R.string.extension_coming_soon)) }
                if (oceanShown) item(key = "ocean") {
                    ComingSoonCard("HyperOcean", R.drawable.ic_extension_hyperocean,
                        stringResource(R.string.hyperocean_list_summary))
                }
            }
        }
    }
}
