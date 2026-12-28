// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 Lewewe (HyperMusicCover-Enhanced, https://github.com/Lewewe/HyperMusicCover-Enhanced)
package com.os4.musiccover.ui.component

import android.content.Context
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.os4.musiccover.ModuleBridge
import com.os4.musiccover.R
import com.os4.musiccover.ui.screen.features.ValueSlider
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yzc26623.hyperliquidglass.GlassStyle

/**
 * Hidden tuning of the liquid glass, opened from the line at the bottom of the A/B page.
 * Until then every value is the original one.
 * Order: bevel dp, refraction dp, blur dp, dispersion, saturation, tint, highlight, light angle.
 */
object GlassDebug {
    val ranges = listOf(0f..60f, 0f..80f, 0f..30f, 0f..1f, 0f..3f, 0f..1f, 0f..1f, 0f..360f)

    private val cardStart = listOf(20f, 28f, 2f, .05f, 1.5f, 0f, 0f, 225f)
    private val barStart = listOf(24f, 24f, 4f, 0f, 1.5f, .4f, 0f, 225f)
    private val dotStart = listOf(10f, 14f, 0f, .1f, 1f, 0f, 0f, 225f)
    /** Lock screen parts: barely blurred so the lens shows, a little dark so white text reads. */
    private val systemStart = listOf(24f, 40f, 0f, .03f, 1.3f, -.15f, .8f, 270f)
    /** The system tint also goes below zero, to darken. */
    fun range(group: Group, index: Int) = if (index == 5 && group in system) -.6f..1f else ranges[index]

    /** [parts] are the hook's names for what one group covers. */
    class Group(val key: String, val defaults: List<Float>, val parts: List<String> = listOf(key)) {
        val values = mutableStateListOf<Float>().apply { addAll(defaults) }
    }

    /** Same order as R.array.glass_groups. */
    private val app = listOf(Group("card", cardStart), Group("bar", barStart), Group("indicator", dotStart))

    private const val FROST_BLUR = 10f

    /** Index, clear glass, frosted glass. */
    private val frostEnds = listOf(
        Triple(2, 0f, FROST_BLUR), Triple(4, systemStart[4], 1.7f), Triple(5, systemStart[5], .2f))

    private val system = listOf(
        Group("lock", systemStart, listOf("notification", "media", "capsule")),
        // The capsule's glass. 15 is how wide its curve comes out on the capsule itself, which is
        // wider than a digit's stroke: cut down to the stroke it could not be seen.
        // It starts half frosted, as iOS does: the middle of what the slider moves.
        Group("clock", systemStart.toMutableList().also {
            it[0] = 15f
            for ((i, clear, full) in frostEnds) it[i] = (clear + full) / 2
        }),
        Group("control", systemStart, listOf("cc_tiles", "cc_sliders", "volume", "shade_cards")),
    )

    val cardGroup get() = app[0]
    val barGroup get() = app[1]
    val card: List<Float> get() = app[0].values
    val bar: List<Float> get() = app[1].values
    val indicator: List<Float> get() = app[2].values

    /** The system parts, in the order of R.array.glass_groups after the app's. */
    val systemGroups: List<Group> get() = system
    val appGroupCount get() = app.size

    /** Which system parts are switched on; all off until asked for. */
    private val on = mutableStateMapOf<String, Boolean>()

    fun isOn(group: Group) = on[group.key] == true

    fun setOn(context: Context, group: Group, value: Boolean) {
        on[group.key] = value
        prefs(context).edit().putBoolean("on_${group.key}", value).apply()
        push(context, group)
    }

    /** The system parts are drawn by the hook: it keeps its own copy of what it is told. */
    private fun push(context: Context, group: Group) {
        if (group !in system) return
        val enabled = isOn(group)
        val numbers = group.values.toFloatArray()
        for (part in group.parts) ModuleBridge.send(context, "glass") {
            putExtra("key", part)
            putExtra("on", enabled)
            putExtra("v", numbers)
        }
    }

    var unlocked by mutableStateOf(false)
        private set
    private var loaded = false

    private fun prefs(context: Context) = context.getSharedPreferences("glass_debug", Context.MODE_PRIVATE)

    fun load(context: Context) {
        if (loaded) return
        loaded = true
        val saved = prefs(context)
        // Values are saved only by the two settings pages, so untouched ones stay original.
        unlocked = saved.getBoolean("unlocked", false)
        for (group in system) on[group.key] = saved.getBoolean("on_${group.key}", false)
        for (group in app + system)
            for (i in group.values.indices)
                group.values[i] = saved.getFloat("${group.key}$i", group.defaults[i])
    }

    fun unlock(context: Context) {
        prefs(context).edit().putBoolean("unlocked", true).apply()
        unlocked = true
    }

    fun set(context: Context, group: Group, index: Int, value: Float) {
        group.values[index] = value
        prefs(context).edit().putFloat("${group.key}$index", value).apply()
        push(context, group)
    }

    val clockGroup get() = system[1]

    /** The clock's one control, as on iOS: 0 is clear glass, 1 is frosted. */
    fun frost(group: Group) = (group.values[2] / FROST_BLUR).coerceIn(0f, 1f)

    fun setFrost(context: Context, group: Group, frost: Float) {
        val edit = prefs(context).edit()
        // Blur, saturation and tint move together; the rest of the glass stays as it is.
        for ((i, clear, full) in frostEnds) {
            group.values[i] = clear + (full - clear) * frost
            edit.putFloat("${group.key}$i", group.values[i])
        }
        edit.apply()
        push(context, group)
    }

    fun reset(context: Context, group: Group) {
        val edit = prefs(context).edit()
        group.defaults.forEachIndexed { i, original ->
            group.values[i] = original
            edit.remove("${group.key}$i")
        }
        edit.apply()
        push(context, group)
    }

    fun DrawScope.style(k: List<Float>, radius: Float, tint: Color = Color.White, press: Float = 1f) = GlassStyle(
        cornerRadius = radius,
        bevel = k[0].dp.toPx() * press, refraction = k[1].dp.toPx() * press, blur = k[2].dp.toPx(),
        dispersion = k[3], saturation = k[4], tint = tint.copy(alpha = k[5]).toArgb(),
        highlight = k[6], lightAngle = k[7],
    )

    @Composable
    fun Sliders(context: Context, systemTab: Boolean) {
        load(context)
        val titles = stringArrayResource(R.array.glass_groups)
        val names = stringArrayResource(R.array.glass_slider_names)
        // One group open at a time: all of them unfolded is a hundred sliders.
        var open by rememberSaveable { mutableStateOf<String?>(null) }
        (if (systemTab) system else app).forEachIndexed { g, group ->
            GlassPanel(Modifier.padding(horizontal = 12.dp).padding(top = if (g == 0) 12.dp else 0.dp, bottom = 12.dp)) {
                ArrowPreference(title = titles[if (systemTab) app.size + g else g],
                    onClick = { open = if (open == group.key) null else group.key })
                if (open != group.key) return@GlassPanel
                ArrowPreference(title = stringResource(R.string.glass_reset), onClick = { reset(context, group) })
                names.forEachIndexed { i, name ->
                    ValueSlider(title = name, value = group.values[i], valueRange = range(group, i), enabled = true,
                        detent = group.defaults[i], decimal = ranges[i].endInclusive <= 3f) {
                        set(context, group, i, it)
                    }
                }
            }
        }
    }
}
