// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 btm_m
package com.os4.musiccover

import android.content.SharedPreferences
import org.json.JSONObject
import kotlin.math.roundToInt

/** Portable settings for the HyperChanger lockscreen mini player. */
object MiniPlayerConfig {
    const val ENABLED = "enabled"
    const val MEDIA_COLLAPSED_DEFAULT = "mediaCollapsedDefault"
    const val WIDTH = "widthDp"
    const val HEIGHT_RADIUS = "heightRadiusDp"
    const val ART_RADIUS = "artRadiusDp"
    const val BACKGROUND_BLUR = "backgroundBlur"
    const val BACKGROUND_BLUR_RADIUS = "backgroundBlurRadiusDp"
    const val BACKGROUND_BLUR_BRIGHTNESS = "backgroundBlurBrightness"

    @JvmStatic fun blurBrightness(value: Double): Float =
        if (value.isFinite()) value.toFloat().coerceIn(0f, 100f) else 80f

    /** Fade the dark tint into a light tint at high brightness without hiding the sampled blur. */
    @JvmStatic fun blurTint(value: Double): Int {
        val brightness = blurBrightness(value)
        val alpha = ((60f - brightness.coerceAtMost(80f) * 0.5f) * 2.55f).roundToInt()
        val light = ((brightness - 70f) / 30f).coerceIn(0f, 1f)
        val red = (31f + 217f * light).roundToInt()
        val green = (35f + 215f * light).roundToInt()
        val blue = (36f + 216f * light).roundToInt()
        return (alpha shl 24) or (red shl 16) or (green shl 8) or blue
    }

    @JvmStatic fun blurRadius(value: Double): Float =
        if (value.isFinite()) value.toFloat().coerceIn(0f, 80f) else 30f

    /** The row takes the room a switched-off torch or camera leaves (MiniPlayerRuntime.pillRest). */
    const val ADAPTIVE_WIDTH = "adaptiveWidth"

    /** Move lasting lock screen status beside the date while islands are enabled. */
    const val STATUS_AT_DATE = "statusAtDate"

    /**
     * The row's look: [STYLE_COLOROS], ColorOS 16/17's capsule - one island at a time, swiped
     * between with a liquid switch (ColorOsPill) - or [STYLE_HYPEROS], the super island's big
     * island with the next one as a small circle beside it.
     */
    const val PILL_STYLE = "pillStyle"
    const val STYLE_COLOROS = 0
    const val STYLE_HYPEROS = 1

    @JvmStatic fun colorOs(config: JSONObject): Boolean =
        config.optInt(PILL_STYLE, STYLE_COLOROS) == STYLE_COLOROS

    /** A notification island pulled up opens the list without the media player in it. */
    const val LIST_WITHOUT_PLAYER = "listWithoutPlayer"

    /** A notification island's long title and line scroll in the pill; off, they end in "…". */
    const val NOTE_TEXT_SCROLL = "noteTextScroll"

    /** ColorOS's torch, camera and capsule at their full size; the capsule gets shorter to fit. */
    const val COLOROS_FULL_SIZE = "colorOsFullSize"

    /** ColorOS's blur of the wallpaper toward the screen's foot, under the capsule. */
    const val COLOROS_FOOT_BLUR = "colorOsFootBlur"

    /** Only a swipe up on the pill opens the notifications; HyperOS's swipe on the stack is off. */
    const val PILL_ONLY_NOTIFICATIONS = "pillOnlyNotifications"
    const val NOTIFICATION_STYLE = "ordinaryNotifications"
    const val NOTIFICATIONS_CAPSULE = 0
    const val NOTIFICATIONS_LIST = 1
    const val NOTIFICATIONS_STACK = 2
    const val ALLOW_BOTTOM_STACK = "allowBottomStack"
    private const val NOTIFICATION_STYLE_WITHOUT_STACK = "notificationStyleWithoutStack"

    const val CUSTOM_ROW_SIZE = "customRowSize"
    const val PILL_SIZE = "pillSizePercent"
    const val SHORTCUT_SIZE = "shortcutSizePercent"

    fun fullSizeButtons(config: JSONObject): Boolean =
        colorOs(config) && config.optBoolean(COLOROS_FULL_SIZE)

    fun customRowSize(config: JSONObject): Boolean =
        config.optBoolean(CUSTOM_ROW_SIZE) && !fullSizeButtons(config)

    fun rowSizeScale(config: JSONObject, key: String): Float =
        if (customRowSize(config)) rowSize(config.optDouble(key, 100.0)) / 100f else 1f

    fun setBottomStack(config: JSONObject, enabled: Boolean) {
        config.put(ALLOW_BOTTOM_STACK, enabled)
        if (enabled) config.put(NOTIFICATION_STYLE, NOTIFICATIONS_STACK)
    }

    @JvmStatic fun rowSize(value: Double): Float =
        if (value.isFinite()) value.toFloat().coerceIn(80f, 100f) else 100f

    const val COMPACT_NOTIFICATIONS = "compactNotifications"
    const val NOTIFICATION_SIZE = "notificationSizePercent"
    const val NOTIFICATION_DROP = "notificationDropDp"

    @JvmStatic fun notificationSize(value: Double): Float =
        if (value.isFinite()) value.toFloat().coerceIn(70f, 100f) else 80f

    @JvmStatic fun notificationDrop(value: Double): Float =
        if (value.isFinite()) value.toFloat().coerceIn(0f, 32f) else 16f

    private val defaults = linkedMapOf<String, Any>(
        ENABLED to false,
        MEDIA_COLLAPSED_DEFAULT to false,
        WIDTH to 221f,
        HEIGHT_RADIUS to 27f,
        ART_RADIUS to 12f,
        ADAPTIVE_WIDTH to false,
        STATUS_AT_DATE to true,
        PILL_STYLE to STYLE_COLOROS,
        LIST_WITHOUT_PLAYER to false,
        NOTE_TEXT_SCROLL to true,
        COLOROS_FULL_SIZE to false,
        COLOROS_FOOT_BLUR to true,
        COMPACT_NOTIFICATIONS to false,
        PILL_ONLY_NOTIFICATIONS to false,
        NOTIFICATION_STYLE to NOTIFICATIONS_CAPSULE,
        ALLOW_BOTTOM_STACK to false,
        NOTIFICATION_STYLE_WITHOUT_STACK to NOTIFICATIONS_CAPSULE,
        CUSTOM_ROW_SIZE to false,
        PILL_SIZE to 100f,
        SHORTCUT_SIZE to 100f,
        NOTIFICATION_SIZE to 80f,
        NOTIFICATION_DROP to 16f,
        BACKGROUND_BLUR to false,
        BACKGROUND_BLUR_RADIUS to 30f,
        BACKGROUND_BLUR_BRIGHTNESS to 80f,
    )

    /** Automatic entry requires an island to return to; explicit scene restoration bypasses it. */
    @JvmStatic fun mediaCollapsedByDefault(raw: String?): Boolean {
        val config = JSONObject(normalizedJson(raw))
        return config.getBoolean(ENABLED) && config.getBoolean(MEDIA_COLLAPSED_DEFAULT)
    }

    @JvmStatic fun defaultJson(): String = normalizedJson(null)

    /**
     * Preserve feature switches and bounded background blur controls. The three size keys
     * always use the fixed values above.
     *
     * The sizes were sliders and are not settings any more - the app has no rows for them - so a
     * config that still carries one is not obeyed, whoever wrote it. They stay in the JSON all
     * the same: the module's runtime, `MiniPlayerGeometry` and the state file all read this map
     * by key, and a missing key would be read as zero rather than as the default wherever a
     * caller used `getDouble` directly.
     *
     * The values themselves were never arbitrary: 221dp is what fits between the two shortcut
     * discs on this screen, and both of the others are held to the pill's own height. See
     * MiniPlayerRuntime, which clamps them again against the room it actually has.
     *
     * [ART_RADIUS] is not read at all: the picture is the small island's circle now, its share of
     * the height, and a corner setting has nothing left to say (2026-09-28). The key stays in the
     * JSON for the reason above.
     */
    @JvmStatic fun normalizedJson(raw: String?): String {
        val input = runCatching { JSONObject(raw.orEmpty()) }.getOrDefault(JSONObject())
        val out = JSONObject()
        val style = input.optInt(NOTIFICATION_STYLE, NOTIFICATIONS_CAPSULE)
        val allowStack = input.optBoolean(ALLOW_BOTTOM_STACK, style == NOTIFICATIONS_STACK)
        val withoutStack = if (style == NOTIFICATIONS_LIST || style == NOTIFICATIONS_STACK &&
            input.optInt(NOTIFICATION_STYLE_WITHOUT_STACK) == NOTIFICATIONS_LIST
        ) NOTIFICATIONS_LIST else NOTIFICATIONS_CAPSULE
        defaults.forEach { (key, fallback) ->
            out.put(key, if (key == ALLOW_BOTTOM_STACK) {
                allowStack
            } else if (fallback is Boolean) {
                runCatching { input.getBoolean(key) }.getOrDefault(fallback)
            } else if (key == PILL_STYLE) {
                input.optInt(key, STYLE_COLOROS).coerceIn(STYLE_COLOROS, STYLE_HYPEROS)
            } else if (key == NOTIFICATION_STYLE) {
                when (style) {
                    NOTIFICATIONS_LIST -> style
                    NOTIFICATIONS_STACK -> if (allowStack) style else withoutStack
                    else -> NOTIFICATIONS_CAPSULE
                }
            } else if (key == NOTIFICATION_STYLE_WITHOUT_STACK) {
                withoutStack
            } else if (key == PILL_SIZE || key == SHORTCUT_SIZE) {
                rowSize(input.optDouble(key, 100.0))
            } else if (key == NOTIFICATION_SIZE) {
                notificationSize(input.optDouble(key, 80.0))
            } else if (key == NOTIFICATION_DROP) {
                notificationDrop(input.optDouble(key, 16.0))
            } else if (key == BACKGROUND_BLUR_RADIUS) {
                blurRadius(input.optDouble(key, 30.0))
            } else if (key == BACKGROUND_BLUR_BRIGHTNESS) {
                blurBrightness(input.optDouble(key, 80.0))
            } else {
                fallback
            })
        }
        return out.toString()
    }

    @JvmStatic fun fromPreferences(prefs: SharedPreferences): String =
        normalizedJson(prefs.getString("config", null))

    @JvmStatic fun apply(prefs: SharedPreferences, raw: String?): String {
        val normalized = normalizedJson(raw)
        prefs.edit().putString("config", normalized).apply()
        return normalized
    }

    /** The original height setting is a shortcut radius, so the visible pill uses its diameter. */
    @JvmStatic fun visibleHeightDp(raw: String?): Float =
        MiniPlayerGeometry.heightDp(JSONObject(normalizedJson(raw))
            .getDouble(HEIGHT_RADIUS).toFloat())
}
