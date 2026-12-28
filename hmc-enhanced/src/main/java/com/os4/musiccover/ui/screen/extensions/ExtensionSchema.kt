// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 Lewewe (HyperMusicCover-Enhanced, https://github.com/Lewewe/HyperMusicCover-Enhanced)
package com.os4.musiccover.ui.screen.extensions

import com.os4.musiccover.ui.component.GlassPanel
import com.os4.musiccover.ui.component.GlassTextButton
import android.os.Bundle
import com.os4.musiccover.ui.util.LocalPopupBackdrop
import com.os4.musiccover.ui.util.PageTabRow
import com.os4.musiccover.ui.util.TabContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.os4.musiccover.ui.screen.features.ValueSlider
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.glass.GlassDropdownPreference
import top.yukonga.miuix.kmp.glass.GlassDialog
import top.yukonga.miuix.kmp.theme.LocalDismissState

/**
 * An extension's settings drawn from the `schema` its provider returns, so a new or changed
 * setting needs no HMC-E release. Values come from [state] (its `query`), a change goes to
 * [onSet] (its `configure`), and an action to [onAction] (a provider method).
 *
 * The schema: `groups`, a list of {`tab`?, `title`?, `items`}. Groups with a `tab` (its label)
 * are shown under a tab row, one tab per label, in order. Every item has a `type`; most have a `key`
 * (its value is in the state; the item waits until it is), `title` and `summary`. Optional on any:
 * `requires`, a String or String[] of rules that must all hold ("key": that switch is on,
 * "key=N": that int is N); `locked` (always grey); `restartHost` (the extension's host is
 * restarted after a change). Types:
 * - `switch`: a Boolean.
 * - `time`: seconds, `min`..`max` (0 is always allowed, meaning never; `warning` shows then).
 * - `choice`: an Int, the index into `choices` (String list).
 * - `slider`: an Int, `min`..`max`, snapping at `detent`, with `unit` after it.
 * - `multi`: a String list of selected `values`; `choices` are their labels, `all` is shown
 *   when nothing is selected, `done` closes the picker and `empty` is shown with no choices.
 * - `action`: a row that calls the provider's `method`.
 * - `text`: `text`, with the key's value in place of its format argument when there is a key;
 *   hidden while its `requires` does not hold.
 * [available] false greys every item, for what only HMC-E knows (say, the extension is blocked).
 */
@Suppress("DEPRECATION") // Bundle.get/getParcelableArrayList(String): the typed ones are API 33+, and these are Bundles.
internal fun LazyListScope.extensionSchemaItems(schema: Bundle, state: Bundle, available: Boolean = true,
    onAction: (method: String) -> Unit = {}, onSet: (key: String, value: Any, restartHost: Boolean) -> Unit) {
    val groups = schema.getParcelableArrayList<Bundle>("groups") ?: return
    @Composable
    fun Group(group: Bundle) = Column {
        group.getString("title")?.let { SmallTitle(text = it) }
        GlassPanel(Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
            group.getParcelableArrayList<Bundle>("items")?.forEach { SchemaItem(it, state, available, onAction, onSet) }
        }
    }
    // Groups naming a tab share one tab row, where the first of them stands; the others stay outside it.
    val tabs = groups.mapNotNull { it.getString("tab") }.distinct()
    val firstTabbed = groups.indexOfFirst { it.getString("tab") != null }
    groups.forEachIndexed { index, group ->
        if (group.getString("tab") == null) item(key = "schema-$index") { Group(group) }
        else if (index == firstTabbed) item(key = "schema-tabs") {
            var picked by rememberSaveable { mutableIntStateOf(0) }
            val tab = picked.coerceIn(0, tabs.lastIndex)
            Column {
                PageTabRow(tabs, tab) { picked = it }
                TabContent(tab) { t -> groups.filter { it.getString("tab") == tabs[t] }.forEach { Group(it) } }
            }
        }
    }
}

@Suppress("DEPRECATION")
@Composable
private fun SchemaItem(item: Bundle, state: Bundle, available: Boolean, onAction: (String) -> Unit,
                       onSet: (String, Any, Boolean) -> Unit) {
    val key = item.getString("key")
    // Until its state has been read: no guessed value, and no "never" warning flashing up.
    if (key != null && !state.containsKey(key)) return
    val title = item.getString("title").orEmpty()
    val summary = item.getString("summary")
    val locked = item.getBoolean("locked")
    val requires = when (val rules = item.get("requires")) {
        is String -> listOf(rules)
        is Array<*> -> rules.filterIsInstance<String>()
        else -> emptyList()
    }
    // "always": the way out of a page that is unavailable, so never greyed with it.
    val enabled = (available || item.getBoolean("always")) && !locked && requires.all { rule ->
        val (name, value) = rule.split('=', limit = 2).let { it[0] to it.getOrNull(1) }
        if (value == null) state.getBoolean(name) else state.getInt(name).toString() == value
    }
    fun set(value: Any) { onSet(key ?: return, value, item.getBoolean("restartHost")) }
    when (item.getString("type")) {
        // A locked switch shows off: it cannot do anything here.
        "switch" -> SwitchPreference(title = title, summary = summary, checked = state.getBoolean(key) && !locked,
            enabled = enabled, onCheckedChange = { set(it) })
        "time" -> StandbyTimeRow(title = title, summary = summary.orEmpty(), stored = state.getInt(key),
            range = item.getInt("min", 1)..item.getInt("max", 86_400), enabled = enabled,
            neverWarning = item.getString("warning").orEmpty(), onChange = { set(it) })
        "choice" -> {
            val choices = item.getStringArrayList("choices").orEmpty()
            if (choices.isNotEmpty()) GlassDropdownPreference(backdrop = LocalPopupBackdrop.current, title = title, summary = summary, items = choices,
                selectedIndex = state.getInt(key).coerceIn(0, choices.lastIndex), enabled = enabled,
                onSelectedIndexChange = { set(it) })
        }
        "slider" -> ValueSlider(title = title, summary = summary, value = state.getInt(key).toFloat(),
            valueRange = item.getInt("min").toFloat()..item.getInt("max", 100).toFloat(), enabled = enabled,
            detent = item.getInt("detent").toFloat(), unit = item.getString("unit").orEmpty(),
            onValueChange = { set(it.toInt()) })
        "multi" -> {
            val choices = item.getStringArrayList("choices").orEmpty()
            val values = item.getStringArrayList("values").orEmpty()
            val selected = state.getStringArrayList(key).orEmpty()
            var open by remember { mutableStateOf(false) }
            var mounted by remember { mutableStateOf(false) }
            val shownSummary = if (selected.isEmpty()) {
                item.getString("all")?.takeIf { it.isNotEmpty() } ?: summary.orEmpty()
            } else summary.orEmpty()
            ArrowPreference(title = title, summary = shownSummary, enabled = enabled,
                onClick = { open = true; mounted = true })
            if (mounted) GlassDialog(backdrop = LocalPopupBackdrop.current,
                show = open, title = title, summary = summary,
                onDismissRequest = { open = false },
                onDismissFinished = { mounted = false },
            ) {
                val dismiss = LocalDismissState.current
                var picked by remember(values) { mutableStateOf(selected.toSet()) }
                if (choices.isEmpty()) {
                    Text(item.getString("empty").orEmpty(), modifier = Modifier.padding(16.dp))
                } else {
                    choices.forEachIndexed { index, label ->
                        val value = values.getOrNull(index) ?: return@forEachIndexed
                        SwitchPreference(
                            title = label,
                            summary = value,
                            checked = picked.contains(value),
                            enabled = enabled,
                            onCheckedChange = { checked ->
                                picked = if (checked) picked + value else picked - value
                                val list = java.util.ArrayList<String>()
                                values.filter { picked.contains(it) }.forEach { list.add(it) }
                                key?.let { onSet(it, list, item.getBoolean("restartHost")) }
                            },
                        )
                    }
                }
                GlassTextButton(
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                    text = item.getString("done").orEmpty(),
                    onClick = { dismiss?.invoke() ?: run { open = false; mounted = false } },
                )
            }
        }
        "action" -> ArrowPreference(title = title, summary = summary, enabled = enabled,
            onClick = { item.getString("method")?.let(onAction) })
        "text" -> if (enabled) {
            val text = item.getString("text").orEmpty()
            Text(if (key != null) String.format(text, state.get(key)) else text, modifier = Modifier.padding(16.dp))
        }
    }
}
