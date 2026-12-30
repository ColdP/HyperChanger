// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 zyl6932 (HyperMusicCover, https://github.com/zyl6932/HyperMusicCover)
// Modifications Copyright (C) 2026 Lewewe (HyperMusicCover-Enhanced, https://github.com/Lewewe/HyperMusicCover-Enhanced)
// Modifications Copyright (C) 2026 dagu
package com.os4.musiccover

import android.content.Context
import org.json.JSONObject

/**
 * Export and import of everything the user has set, which lives in two places.
 *
 * [AppSettings] owns how the app looks. The module's own parameters - where the cover sits, what
 * it does to the card and to the fingerprint, which of the lyric options are on - belong to the
 * hook inside SystemUI, and
 * [AppSettings] deliberately keeps no copy of them so there is only ever one truth. That is why
 * exporting has to ask the module for them and importing has to hand them back, rather than
 * reading and writing a local mirror.
 *
 * A file written before the module's values were included still imports: the keys are simply
 * absent and nothing is pushed. One written after the settings were trimmed imports too, minus
 * everything that is no longer settable - see the note in export.
 */
object SettingsBackup {

    private const val KEY_BIAS = "coverBias"
    private const val KEY_FULL_BLUR = "coverFullBlur"
    private const val KEY_COVER_STYLE = "coverStyle"
    /** The size as a fraction of the style's full clock; the same key the trimmed builds dropped. */
    private const val KEY_CLOCK_SIZE = "clockSizeFraction"
    private const val KEY_CARD_TITLE_TAP = "cardTitleTap"
    private const val KEY_CARD_TITLE_CENTER = "cardTitleCenter"
    private const val KEY_CARD_FOLD_NOTIFS = "cardFoldNotifs"
    private const val KEY_HIDE_FINGERPRINT = "hideFingerprint"
    private const val KEY_LOCK_ISLAND = "lockIsland"
    private const val KEY_BATTERY_FILL = "batteryFill"
    private const val KEY_CHARGE_ISLAND = "chargeIsland"
    private const val KEY_FOD_AFTER_FACE = "fingerprintAfterFace"
    private const val KEY_COVER_FLIP = "coverFlip"
    private const val KEY_GLOW_DRIFT = "glowDrift"
    private const val KEY_MESH_BACKDROP = "meshBackdrop"
    private const val KEY_DEPTH_OPEN = "depthLimitRemoved"
    private const val KEY_CLOCK_BESIDE_DATE = "clockBesideDate"
    private const val KEY_FORCE_COLON = "forceClockColon"
    private const val KEY_MEDIA_BAR_GLOW = "mediaBarGlow"
    private const val KEY_LYRICS_KEEP_ON = "lyricsKeepOn"
    private const val KEY_LYRICS_HDR = "lyricsHdr"
    private const val KEY_LYRICS_TRANS = "lyricsTranslation"
    private const val KEY_LYRICS_TRANSLATE_MODE = "lyricsTranslateMode"
    private const val KEY_LYRICS_TRANSLATE_PROVIDER = "lyricsTranslateProvider"
    private const val KEY_LYRICS_TRANSLATE_ENDPOINT = "lyricsTranslateEndpoint"
    private const val KEY_LYRICS_TRANSLATE_SOURCE = "lyricsTranslateSource"
    private const val KEY_LYRICS_TRANSLATE_TARGET = "lyricsTranslateTarget"
    private const val KEY_LYRICS_ALIVE_FX = "lyricsAliveEffects"
    private const val KEY_LYRICS_DEPTH_BLUR = "lyricsDepthBlur"
    private const val KEY_ISLAND_IPHONE_GESTURES = "islandIphoneGestures"
    private const val KEY_ISLAND_IPHONE_LANDING = "islandIphoneLanding"
    private const val KEY_ISLAND_IPHONE_TOP = "islandIphoneTop"
    private const val KEY_ISLAND_IPHONE_RADIUS = "islandIphoneRadius"
    private const val KEY_ISLAND_IPHONE_FOCUS_BLACK = "islandIphoneFocusBlack"
    private const val KEY_ISLAND_ROUND_ENDS = "islandRoundEnds"
    private const val KEY_ISLAND_ROUND_PERCENT = "islandRoundPercent"
    private const val KEY_ISLAND_RIM = "islandRim"
    private const val KEY_CLOCK_FULL_DEPTH = "clockFullDepth"
    private const val KEY_AMAP_MAP = "amapMap"
    private const val KEY_LOCK_WIDGETS = "lockWidgets"
    private const val KEY_LOCK_WIDGETS_TOP = "lockWidgetsTop"
    private const val KEY_LOCK_WIDGET_SPEC = "lockWidgetSpec"
    private const val KEY_LOCK_WIDGETS_BACKED = "lockWidgetsBackground"
    private const val KEY_LYRICS_ROMA = "lyricsRomanisation"
    private const val KEY_HYPER_GRADIENT = "hyperGradient"
    private const val KEY_LYRICS_GROUPS = "lyricsGentleFlow"
    private const val KEY_LYRICS_SEARCH = "lyricsSearchMode"
    private val LYRIC_PROVIDER_KEYS = linkedMapOf(
        "lyricsProviderQq" to "qq",
        "lyricsProviderNetease" to "netease",
        "lyricsProviderKuwo" to "kuwo",
        "lyricsProviderKugou" to "kugou",
        "lyricsProviderLrcLib" to "lrclib",
        "lyricsProviderBiniLyrics" to "binilyrics",
        "lyricsProviderVariants" to "variants",
    )

    /** Export preferences only; provider and translation credentials stay on the device. */
    internal fun writeLyricProviders(json: JSONObject, module: ModuleBridge.State) {
        val values = listOf(module.providerQq, module.providerNetease, module.providerKuwo,
            module.providerKugou, module.providerLrcLib, module.providerBiniLyrics, module.providerVariants)
        LYRIC_PROVIDER_KEYS.keys.forEachIndexed { index, key -> json.put(key, values[index]) }
    }

    /** Missing or malformed fields must not reset preferences when restoring older backups. */
    internal fun readLyricProviders(json: JSONObject): Map<String, Boolean> = buildMap {
        for ((key, extra) in LYRIC_PROVIDER_KEYS) {
            if (!json.has(key)) continue
            val value = runCatching { json.getBoolean(key) }.getOrNull() ?: continue
            put(extra, value)
        }
    }
    private const val KEY_LYRICS_ALIGN = "lyricsAlignment"
    private const val KEY_LYRICS_TRANSLATION_SIZE = "lyricsTranslationSizeSp"
    private const val KEY_FP_AVOID = "fingerprintAvoid"
    private const val KEY_MINI = "lockscreenMiniPlayer"

    suspend fun export(context: Context): String {
        val json = JSONObject(AppSettings.load(context).toJson())
        // With the module not answering there are no real values to write down, and writing the
        // defaults would quietly turn an export into a reset for whoever imports it.
        val module = ModuleBridge.query(context)
        if (module.alive) {
            // The settings that are no longer settings are not written, and not read back on
            // import either: the square's size and place, the clock's offset, the glass
            // end, the spring, the two media card switches, the small AOD clock, the lyrics
            // switch and the five values the lyric band and its type were. Each is fixed where it
            // is used now, so a backup that carries one is a backup of something that can no
            // longer be set - see Main and LyricStyle. The keys are gone from this file rather
            // than kept for compatibility: importing a value nothing can hold is the one outcome
            // worse than not importing it.
            json.put(KEY_BIAS, module.bias.toDouble())
            json.put(KEY_FULL_BLUR, module.fullBlur)
            json.put(KEY_COVER_STYLE, module.coverStyle)
            json.put("hidePlayerBackground", module.hidePlayerBackground)
            json.put("coverOnTap", module.coverOnTap)
            json.put("lockCover", module.lockCover)
            json.put("autoOpenCover", module.autoOpenCover)
            json.put("islandLength", module.islandLength)
            json.put("wallpaperDim", module.wallpaperDim)
            if (module.clockSize > 0f) json.put(KEY_CLOCK_SIZE, module.clockSize.toDouble())
            json.put(KEY_CARD_TITLE_TAP, module.mcTitleTap)
        json.put(KEY_CARD_TITLE_CENTER, module.mcTitleCenter)
        json.put(KEY_CARD_FOLD_NOTIFS, module.mcFoldNotifs)
            json.put(KEY_HIDE_FINGERPRINT, module.hideFingerprint)
            json.put(KEY_LOCK_ISLAND, module.lockIsland)
            json.put(KEY_BATTERY_FILL, module.batteryFill)
            json.put(KEY_CHARGE_ISLAND, module.chargeIsland)
            json.put(KEY_FOD_AFTER_FACE, module.fodAfterFace)
            json.put(KEY_COVER_FLIP, module.coverFlip)
            json.put(KEY_GLOW_DRIFT, module.glowDrift)
            json.put(KEY_MESH_BACKDROP, module.meshBackdrop)
            json.put(KEY_CLOCK_BESIDE_DATE, module.clockBesideDate)
            json.put(KEY_FORCE_COLON, module.forceColon)
            json.put(KEY_DEPTH_OPEN, module.depthOpen)
            json.put(KEY_MEDIA_BAR_GLOW, module.mediaBarGlow)
            json.put(KEY_LYRICS_KEEP_ON, module.lyricsKeepOn)
            json.put(KEY_LYRICS_HDR, module.lyricsHdr)
            json.put(KEY_LYRICS_TRANS, module.lyricsTrans)
            json.put(KEY_LYRICS_TRANSLATE_MODE, module.lyricOnlineMode)
            json.put(KEY_LYRICS_TRANSLATE_PROVIDER, module.lyricTranslateProvider)
            // Credentials deliberately stay on-device, never in exported JSON.
            json.put(KEY_LYRICS_TRANSLATE_ENDPOINT, module.lyricTranslateEndpoint)
            json.put(KEY_LYRICS_TRANSLATE_SOURCE, module.lyricTranslateSource)
            json.put(KEY_LYRICS_TRANSLATE_TARGET, module.lyricTranslateTarget)
            json.put(KEY_LYRICS_ALIVE_FX, module.lyricsAliveFx)
            json.put(KEY_LYRICS_DEPTH_BLUR, module.lyricsDepthBlur)
            json.put(KEY_ISLAND_IPHONE_GESTURES, module.islandIphoneGestures)
            json.put(KEY_ISLAND_IPHONE_LANDING, module.islandIphoneLanding)
            json.put(KEY_ISLAND_IPHONE_TOP, module.islandIphoneTop)
            json.put(KEY_ISLAND_IPHONE_RADIUS, module.islandIphoneRadius)
            json.put(KEY_ISLAND_IPHONE_FOCUS_BLACK, module.islandIphoneFocusBlack)
        json.put(KEY_ISLAND_ROUND_PERCENT, module.islandRoundPercent)
        json.put(KEY_ISLAND_RIM, module.islandRim)
        json.put(KEY_CLOCK_FULL_DEPTH, module.clockFullDepth)
        json.put(KEY_AMAP_MAP, module.amapMap)
        json.put(KEY_LOCK_WIDGETS, module.lockWidgets)
        json.put(KEY_LOCK_WIDGETS_TOP, module.lockWidgetsTop)
        json.put(KEY_LOCK_WIDGET_SPEC, module.lockWidgetSpec)
        json.put(KEY_LOCK_WIDGETS_BACKED, module.lockWidgetsBacked)
            json.put(KEY_LYRICS_ROMA, module.lyricsRoma)
            json.put(KEY_HYPER_GRADIENT, module.hyperGradient)
            json.put(KEY_LYRICS_GROUPS, module.lyricsGroups)
            json.put(KEY_LYRICS_SEARCH, module.lyricsSearchMode)
            writeLyricProviders(json, module)
            json.put(KEY_LYRICS_ALIGN, module.lyricsAlign)
            json.put(KEY_LYRICS_TRANSLATION_SIZE, module.lyricsTranslationSizeSp.toDouble())
            json.put(KEY_FP_AVOID, module.fpAvoid)
            json.put("mediaCardCustomization", JSONObject(module.mediaCardConfig))
            json.put(KEY_MINI, JSONObject(module.miniConfig))
        }
        return json.toString(2)
    }

    /** Applies both halves. Returns the app settings so the caller can restart the UI with them. */
    suspend fun import(context: Context, json: String): AppSettings {
        val settings = AppSettings.importFromJson(context, json)
        try {
            val obj = JSONObject(json)
            if (obj.has(KEY_BIAS)) ModuleBridge.setBias(context, obj.getDouble(KEY_BIAS).toFloat())
            if (obj.has(KEY_FULL_BLUR)) ModuleBridge.setFullBlur(context, obj.getInt(KEY_FULL_BLUR))
            // Only the mode. The square's size, place and corners are fixed, so a file that still
            // carries coverCardFill, coverCardPos, coverCardCorner or the dp coverCardSizeDp from
            // before them is not read for any of it - the module holds them where they are.
            // Only when the file has one: a file without the module's half (exported while the
            // module did not answer, or from before it was included) used to reset it to FULL.
            if (obj.has("wallpaperDim")) ModuleBridge.setWallpaperDim(context, obj.getInt("wallpaperDim"))
            if (obj.has("lockCover")) ModuleBridge.setLockCover(context, obj.getBoolean("lockCover"))
            if (obj.has("autoOpenCover")) ModuleBridge.setAutoOpenCover(context, obj.getBoolean("autoOpenCover"))
            if (obj.has("islandLength")) ModuleBridge.setIslandLength(context, obj.getInt("islandLength"))
            if (obj.has("coverOnTap")) {
                ModuleBridge.setCoverOnTap(context, obj.getBoolean("coverOnTap"))
            }
            if (obj.has("hidePlayerBackground")) {
                ModuleBridge.setHidePlayerBackground(context, obj.getBoolean("hidePlayerBackground"))
            }
            if (obj.has(KEY_COVER_STYLE)) {
                ModuleBridge.setCoverStyle(context, "mode", obj.getInt(KEY_COVER_STYLE).toFloat())
            }
            if (obj.has(KEY_CLOCK_SIZE)) {
                ModuleBridge.setClockSize(context, obj.getDouble(KEY_CLOCK_SIZE).toFloat())
            }
            if (obj.has(KEY_CARD_FOLD_NOTIFS)) {
                ModuleBridge.setCardFoldNotifs(context, obj.getBoolean(KEY_CARD_FOLD_NOTIFS))
            }
            if (obj.has(KEY_CARD_TITLE_CENTER)) {
                ModuleBridge.setCardTitleCenter(context, obj.getBoolean(KEY_CARD_TITLE_CENTER))
            }
            if (obj.has(KEY_CARD_TITLE_TAP)) {
                ModuleBridge.setCardTitleTap(context, obj.getBoolean(KEY_CARD_TITLE_TAP))
            }
            if (obj.has(KEY_HIDE_FINGERPRINT)) {
                ModuleBridge.setHideFingerprint(context, obj.getBoolean(KEY_HIDE_FINGERPRINT))
            }
            if (obj.has(KEY_LOCK_ISLAND)) {
                ModuleBridge.setLockIsland(context, obj.getBoolean(KEY_LOCK_ISLAND))
            }
            if (obj.has(KEY_BATTERY_FILL)) {
                ModuleBridge.setBatteryFill(context, obj.getBoolean(KEY_BATTERY_FILL))
            }
            if (obj.has(KEY_CHARGE_ISLAND)) {
                ModuleBridge.setChargeIsland(context, obj.getBoolean(KEY_CHARGE_ISLAND))
            }
            if (obj.has(KEY_FOD_AFTER_FACE)) {
                ModuleBridge.setFodAfterFace(context, obj.getBoolean(KEY_FOD_AFTER_FACE))
            }
            if (obj.has(KEY_COVER_FLIP)) {
                ModuleBridge.setCoverFlip(context, obj.getBoolean(KEY_COVER_FLIP))
            }
            if (obj.has(KEY_GLOW_DRIFT)) {
                ModuleBridge.setGlowDrift(context, obj.getBoolean(KEY_GLOW_DRIFT))
            }
            if (obj.has(KEY_MESH_BACKDROP)) {
                ModuleBridge.setMeshBackdrop(context, obj.getBoolean(KEY_MESH_BACKDROP))
            }
            if (obj.has(KEY_CLOCK_BESIDE_DATE)) {
                ModuleBridge.setClockBesideDate(context, obj.getBoolean(KEY_CLOCK_BESIDE_DATE))
            }
            if (obj.has(KEY_FORCE_COLON)) {
                ModuleBridge.setForceColon(context, obj.getBoolean(KEY_FORCE_COLON))
            }
            if (obj.has(KEY_DEPTH_OPEN)) {
                ModuleBridge.setDepthOpen(context, obj.getBoolean(KEY_DEPTH_OPEN))
            }
            if (obj.has(KEY_MEDIA_BAR_GLOW)) {
                ModuleBridge.setMediaBarGlow(context, obj.getBoolean(KEY_MEDIA_BAR_GLOW))
            }
            if (obj.has(KEY_LYRICS_HDR)) {
                ModuleBridge.setLyricsHdr(context, obj.getBoolean(KEY_LYRICS_HDR))
            }
            if (obj.has(KEY_LYRICS_KEEP_ON)) {
                ModuleBridge.setLyricsKeepOn(context, obj.getBoolean(KEY_LYRICS_KEEP_ON))
            }
            if (obj.has(KEY_LYRICS_TRANS)) {
                ModuleBridge.setLyricsTrans(context, obj.getBoolean(KEY_LYRICS_TRANS))
            }
            if (obj.has(KEY_LYRICS_TRANSLATE_MODE)
                || obj.has(KEY_LYRICS_TRANSLATE_PROVIDER)
                || obj.has(KEY_LYRICS_TRANSLATE_ENDPOINT)
                || obj.has(KEY_LYRICS_TRANSLATE_SOURCE)
                || obj.has(KEY_LYRICS_TRANSLATE_TARGET)
            ) {
                val now = ModuleBridge.query(context)
                val provider = TranslationProvider.normalize(
                    obj.optString(KEY_LYRICS_TRANSLATE_PROVIDER,
                        if (obj.has(KEY_LYRICS_TRANSLATE_ENDPOINT)) TranslationProvider.CUSTOM
                        else now.lyricTranslateProvider)
                )
                val endpoint = obj.optString(KEY_LYRICS_TRANSLATE_ENDPOINT, now.lyricTranslateEndpoint)
                // Never hand an existing credential to a different backend or custom host.
                val keepKey = provider == now.lyricTranslateProvider &&
                    (provider != TranslationProvider.CUSTOM || endpoint == now.lyricTranslateEndpoint)
                ModuleBridge.setLyricTranslateConfig(
                    context,
                    endpoint,
                    if (keepKey) now.lyricTranslateApiKey else "",
                    obj.optString(KEY_LYRICS_TRANSLATE_SOURCE, now.lyricTranslateSource),
                    obj.optString(KEY_LYRICS_TRANSLATE_TARGET, now.lyricTranslateTarget),
                    obj.optInt(KEY_LYRICS_TRANSLATE_MODE, now.lyricOnlineMode),
                    provider,
                )
            }
            if (obj.has(KEY_LYRICS_ROMA)) {
                ModuleBridge.setLyricsRoma(context, obj.getBoolean(KEY_LYRICS_ROMA))
            }
            if (obj.has(KEY_HYPER_GRADIENT)) {
                ModuleBridge.setHyperGradient(context, obj.getBoolean(KEY_HYPER_GRADIENT))
            }
            if (obj.has(KEY_LYRICS_GROUPS)) {
                ModuleBridge.setLyricsGroups(context, obj.getBoolean(KEY_LYRICS_GROUPS))
            }
            val providers = readLyricProviders(obj)
            if (providers.isNotEmpty()) ModuleBridge.setLyricProviders(context, providers)
            if (obj.has(KEY_LYRICS_SEARCH)) {
                ModuleBridge.setLyricsSearchMode(context, obj.optInt(KEY_LYRICS_SEARCH, 0))
            }
            if (obj.has(KEY_LYRICS_ALIGN)) {
                ModuleBridge.setLyricsAlign(context, obj.getInt(KEY_LYRICS_ALIGN))
            }
            if (obj.has(KEY_LYRICS_TRANSLATION_SIZE)) {
                ModuleBridge.setLyricsTranslationSize(context, obj.getDouble(KEY_LYRICS_TRANSLATION_SIZE).toFloat())
            }
            if (obj.has(KEY_ISLAND_IPHONE_GESTURES)) {
                ModuleBridge.setIslandIphoneGestures(context, obj.getBoolean(KEY_ISLAND_IPHONE_GESTURES))
            }
            if (obj.has(KEY_ISLAND_IPHONE_LANDING)) {
                ModuleBridge.setIslandIphoneLanding(context, obj.getBoolean(KEY_ISLAND_IPHONE_LANDING))
            }
            if (obj.has(KEY_ISLAND_IPHONE_TOP)) {
                ModuleBridge.setIslandIphoneTop(context, obj.getBoolean(KEY_ISLAND_IPHONE_TOP))
            }
            if (obj.has(KEY_LOCK_WIDGETS)) {
                ModuleBridge.setLockWidgets(context, obj.getBoolean(KEY_LOCK_WIDGETS),
                    obj.optBoolean(KEY_LOCK_WIDGETS_TOP, true),
                    obj.optString(KEY_LOCK_WIDGET_SPEC, LockWidgetSpec.DEFAULT),
                    obj.optBoolean(KEY_LOCK_WIDGETS_BACKED, false))
            }
            if (obj.has(KEY_CLOCK_FULL_DEPTH)) {
                ModuleBridge.setClockFullDepth(context, obj.getBoolean(KEY_CLOCK_FULL_DEPTH))
            }
            if (obj.has(KEY_AMAP_MAP)) {
                ModuleBridge.setAmapMap(context, obj.getBoolean(KEY_AMAP_MAP))
            }
            // KEY_ISLAND_ROUND_ENDS: backups made while this was a switch.
            if (obj.has(KEY_ISLAND_ROUND_PERCENT)) {
                ModuleBridge.setIslandRoundPercent(context, obj.getInt(KEY_ISLAND_ROUND_PERCENT))
            } else if (obj.has(KEY_ISLAND_ROUND_ENDS)) {
                ModuleBridge.setIslandRoundPercent(context, if (obj.getBoolean(KEY_ISLAND_ROUND_ENDS)) 100 else 0)
            }
            if (obj.has(KEY_ISLAND_RIM)) {
                ModuleBridge.setIslandRim(context, obj.getBoolean(KEY_ISLAND_RIM))
            }
            if (obj.has(KEY_ISLAND_IPHONE_FOCUS_BLACK)) {
                ModuleBridge.setIslandIphoneFocusBlack(context, obj.getBoolean(KEY_ISLAND_IPHONE_FOCUS_BLACK))
            }
            if (obj.has(KEY_ISLAND_IPHONE_RADIUS)) {
                ModuleBridge.setIslandIphoneRadius(context, obj.getInt(KEY_ISLAND_IPHONE_RADIUS))
            }
            if (obj.has(KEY_LYRICS_DEPTH_BLUR)) {
                ModuleBridge.setLyricsDepthBlur(context, obj.getInt(KEY_LYRICS_DEPTH_BLUR))
            }
            if (obj.has(KEY_LYRICS_ALIVE_FX)) {
                ModuleBridge.setLyricsAliveFx(context, obj.getInt(KEY_LYRICS_ALIVE_FX))
            }
            if (obj.has(KEY_FP_AVOID)) {
                ModuleBridge.setFingerprintAvoid(context, obj.getInt(KEY_FP_AVOID))
            }
            if (obj.has("mediaCardCustomization")) {
                ModuleBridge.setMediaCardConfig(context, obj.getJSONObject("mediaCardCustomization").toString())
            }
            if (obj.has(KEY_MINI)) {
                ModuleBridge.setMiniConfig(context, obj.getJSONObject(KEY_MINI).toString())
            }
        } catch (_: Exception) {
            // The app half is already applied; a malformed module half is not worth losing it over.
        }
        return settings
    }
}
