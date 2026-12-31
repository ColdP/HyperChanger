// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 zyl6932 (HyperMusicCover, https://github.com/zyl6932/HyperMusicCover)
// Modifications Copyright (C) 2026 Lewewe (HyperMusicCover-Enhanced, https://github.com/Lewewe/HyperMusicCover-Enhanced)
// Modifications Copyright (C) 2026 dagu
// Modifications Copyright (C) 2026 puhboo
package com.os4.musiccover

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import kotlin.coroutines.resume
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine

/**
 * The app's only channel to the hook, which lives inside SystemUI's process.
 *
 * There is no shared storage between the two - the module writes its state into SystemUI's own
 * files dir - so the app does not try to read settings from disk. It asks. The same broadcast
 * protocol the adb probe uses carries the commands, and a query goes out as an *ordered*
 * broadcast so the module can answer in the result extras.
 *
 * A reply arriving at all is also how the app knows the module is loaded: no reply within the
 * timeout means LSPosed has not injected it (or SystemUI has not been restarted since).
 */
object ModuleBridge {

    private const val ACTION = "com.os4.musiccover.PROBE"
    private const val TARGET = "com.android.systemui"
    private const val QUERY_TIMEOUT_MS = 1500L


    data class State(
        val alive: Boolean = false,
        /** The version SystemUI runs: behind the app's own from an update until the restart. */
        val build: Int = 0,
        val cover: Boolean = false,
        val auto: Boolean = false,
        val bias: Float = 0.34f,
        val fullBlur: Int = 50,
        val coverStyle: Int = 0,
        val hidePlayerBackground: Boolean = false,
        val lockCover: Boolean = true,
        /** Auto-open the music cover on a fresh lock while music plays; off = normal lock screen. */
        val autoOpenCover: Boolean = true,
        /** Something can show lyrics: the big cover, the Flip's outer screen or a rear extension. */
        val lyricsUsed: Boolean = true,
        val coverOnTap: Boolean = false,
        val splitLyrics: Boolean = false,
        val tabletIslandLeft: Boolean = false,
        val tabletHiButton: Boolean = false,
        val wallpaperDim: Int = 35,
        /**
         * The square's side as a share of the room between the clock and the media card, and
         * where it sits in the height that leaves. Both fixed on the module side and neither
         * adjustable from here; they are still read because the preview draws the square with
         * them, and the two defaults are the module's own.
         *
         * The corners are not here: they are the media card's own radius now, which the preview
         * already has in [Preview.cardRadius].
         */
        val coverCardFill: Float = 1f,
        val coverCardPos: Float = 0.5f,
        /**
         * How tall the collapsed clock's digits are, in dp.
         *
         * A height rather than the coefficient this used to be. The coefficient multiplied each
         * clock style's own glyph box and those differ by more than ten times over, so one
         * number was a different clock on every style - and a different one again on a
         * different screen. A height is the same clock everywhere: the module divides it by the
         * glyphs it measures and scales by what comes out.
         */
        val clockHeightDp: Float = 36f,
        /**
         * The collapsed clock's size as a fraction of the style's full clock, 1 = unchanged.
         * The module reports what the clock is at whether or not anything has set it; 0 = the
         * module has not measured yet - the app's preview draws 0.09 until it does, which is the
         * size the module starts at (Main.DEFAULT_CLOCK_SIZE).
         */
        val clockSize: Float = 0f,
        /** How far the date and clock are moved together, in dp. Positive is down. */
        val clockOffsetDp: Float = 0f,
        /**
         * The cover transition's spring response, in seconds - how long the clock takes to
         * travel. Larger is slower.
         *
         * miuix's own unit for a spring: the module derives stiffness and damping from it, so
         * the number means the same thing on every style and screen, and the card and wallpaper
         * fades are derived from it too. 0.38 is the OEM's own preset for this transition.
         */
        val clockResponse: Float = 0.38f,
        /** The glass clock's end in the OEM's own terms; 0 is fully transparent glass. */
        val glassEnd: Float = 0f,
        val cardShowing: Boolean = false,
        val lockWallpaperOk: Boolean = false,
        /**
         * Whether the clock style loaded right now has a glass channel at all.
         *
         * The liquid-glass morph is AllInOneBase.updateGlassValue(float) and it exists exactly
         * where the glass shader does: the all_in_one family. The rhombus, doodle, oriental and
         * magazine clocks draw vector digits, bitmaps and plain text, and there is nothing on
         * them for the slider to drive. Reported by the module rather than guessed here,
         * because which views carry the channel is the module's business.
         */
        val clockHasGlass: Boolean = false,
        val track: String = "",
        val player: String = "",
        /**
         * Whether the media card's thumbnail is hidden. On, and not a setting on either side any
         * more - see Main.sMcHideArt. Reported because the preview draws the card with the OEM's
         * own picture of it, and what that picture contains depends on this.
         */
        val mcHideArt: Boolean = true,
        /** With [mcHideArt] on, show the thumbnail anyway while the lyrics are up. Also fixed on. */
        val mcArtInLyrics: Boolean = true,
        val mcTitleTap: Boolean = false,
        val mcTitleCenter: Boolean = false,
        val mcFoldNotifs: Boolean = false,
        val hideFingerprint: Boolean = false,
        /** Padlock island round the front camera. See Main.sLockIsland. */
        val lockIsland: Boolean = false,
        /** Battery level fill without the number. See Main.sBatteryFill. */
        val batteryFill: Boolean = false,
        /** Charging island instead of the full-screen charging animation. See Main.sChargeIsland. */
        val chargeIsland: Boolean = false,
        /** Take the fingerprint away (touch area included) after a face unlock. See Main.sFodFace. */
        val fodAfterFace: Boolean = false,
        /** The big cover art turns over on a track change while shrunk. See Main.sCoverFlip. */
        val coverFlip: Boolean = false,
        val maskSwap: Boolean = true,
        val maskStyle: Int = 0,
        /** The colour regions over the big cover's backdrop drift. See Main.sGlowDrift. */
        val glowDrift: Boolean = true,
        /** The moving colours are a mesh gradient. See Main.sMeshBackdrop. */
        val meshBackdrop: Boolean = false,
        /**
         * Keep cover mode's small clock in the full-screen always-on display, instead of letting
         * it grow back into the OEM's own AOD clock. On, and not a setting.
         */
        val aodSmall: Boolean = true,
        /** Draw the big clock's colon on the styles that drop it. */
        val clockBesideDate: Boolean = false,
        /** Bundled HC option: keep the native large clock while the cover/lyrics pages swap. */
        val hideClockOnMusic: Boolean = true,
        val flipStatus: Boolean = true,
        val flipFaceLeft: Boolean = true,
        val flipHingeArt: Boolean = false,
        /** The outer screen's lyric size in sp. */
        val flipLyricSp: Float = 20f,
        /** The outer screen kept on at the back while open, and its seconds before going dark. */
        val flipRear: Boolean = false,
        val flipRearSec: Float = 15f,
        val flipRearDark: Float = 120f,
        val flipRearLevel: Float = 100f,
        val flipRearAuto: Boolean = true,
        val flipRearAlone: Boolean = false,
        val flipVolRing: Boolean = false,
        val flipProgRing: Boolean = false,
        /** The lens rings' calibration: x, y, radius change for the volume ring, then the progress ring. */
        /** The rear screen's brightness right now, in percent; below 0 while it is off. */
        val flipRearNow: Float = -1f,
        val forceColon: Boolean = false,
        /** The depth effect's limits lifted (Extras). On by default. See HyperTweaks.depthOpen. */
        val depthOpen: Boolean = true,
        /** Light the media card's progress bar the way the island's is lit (#49). On by default. */
        val mediaBarGlow: Boolean = true,
        /**
         * Lock screen lyrics, between the collapsed clock and the card. On, and not a setting:
         * the two-finger tap on the lock screen is what asks for the cover instead.
         */
        val lyrics: Boolean = true,
        /** Keep the screen lit while lock screen lyrics are playing. */
        val lyricsKeepOn: Boolean = false,
        /** Let a cover tap close cover mode when this track has no lyrics. Off by default. */
        val closeLyriclessCover: Boolean = false,
        /** Draw the singing words brighter than white on an HDR screen. */
        val lyricsHdr: Boolean = false,
        /** Draw each line's translation under it. On unless the user turns it off. */
        val lyricsTrans: Boolean = true,
        /** Online translation mode: 0 off, 1 original + translation (2 reserved). */
        val lyricOnlineMode: Int = 0,
        /** Missing IDs migrate to the existing custom LibreTranslate-compatible backend. */
        val lyricTranslateProvider: String = TranslationProvider.CUSTOM,
        /** Custom LibreTranslate-compatible endpoint; ignored by official providers. */
        val lyricTranslateEndpoint: String = "",
        /** User-owned API key: optional for custom, required for Google/DeepL. */
        val lyricTranslateApiKey: String = "",

        /** Source language for online translation ("auto" by default). */
        val lyricTranslateSource: String = "auto",
        /** Target language for online translation ("en" by default). */
        val lyricTranslateTarget: String = "en",
        /** Alive lyric effects: 0 off, 1 subtle, 2 dramatic, 3 eye-candy, 4 metaphor. */
        val lyricsAliveFx: Int = 0,
        /** HyperStanza loaded inside SystemUI; empty/0 until it has been loaded there. */
        val stanzaVersion: String = "",
        val stanzaVersionCode: Int = 0,
        val stanzaUpdateTime: Long = 0L,
        val lyricText: String = "",
        val lyricLineStart: Int = 0,
        val lyricLineEnd: Int = 0,
        val lyricPositionMs: Int = 0,
        val lyricPlaying: Boolean = false,
        val lyricsDepthBlur: Int = 100,
        val islandIphoneGestures: Boolean = false,
        val islandIphoneLanding: Boolean = false,
        val islandIphoneTop: Boolean = false,
        val islandIphoneRadius: Int = IslandGesturePolicy.DEFAULT_RADIUS_DP,
        val islandIphoneFocusBlack: Boolean = true,
        val islandRoundPercent: Int = 0,
        val islandRim: Boolean = false,
        val islandLength: Int = 0,
    val clockFullDepth: Boolean = false,
        val amapMap: Boolean = false,
        val lockWidgets: Boolean = false,
        val lockWidgetsTop: Boolean = true,
        val lockWidgetSpec: String = LockWidgetSpec.DEFAULT,
        val lockWidgetsBacked: Boolean = false,
        val providerQq: Boolean = true,
        val providerNetease: Boolean = true,
        val providerKuwo: Boolean = true,
        val providerKugou: Boolean = true,
        val providerLrcLib: Boolean = true,
        val providerBiniLyrics: Boolean = true,
        val providerVariants: Boolean = true,
        val lyricOfflineCache: Boolean = true,
        /** Draw each line's romanisation under it, over the translation. Off by default. */
        val lyricsRoma: Boolean = false,
        /** Enables on-device transliteration using the individually selected script engines. */
        val onDeviceTransliteration: Boolean = false,
        /** 0 absent, 1 downloading, 2 ready, 3 failed; owned by the injected module. */
        val onDeviceTransliterationState: Int = 0,
        /** 0..100 when known, or -1 when the server did not report a size. */
        val onDeviceTransliterationProgress: Int = -1,
        val onDeviceTransliterationError: String = "",
        val localJapanese: Boolean = true,
        val localChinese: Boolean = false,
        val localKorean: Boolean = false,
        val localCyrillic: Boolean = false,
        val localGreek: Boolean = false,
        val localChineseState: Int = 0,
        val localChineseProgress: Int = -1,
        val localChineseError: String = "",
        /** Keep fast lyrics together in small groups instead of scrolling on every line. */
        val hyperGradient: Boolean = false,
        val lyricsGroups: Boolean = false,
        /** Where the lines settle in their column: 0 left, 1 centre, 2 right. */
        val lyricsSearchMode: Int = 0,
        val lyricsAlign: Int = 0,
        /** The lyric band's height as a share of the room between the clock and the card. */
        val lyricFill: Float = 1f,
        /** Where the band sits in the height it leaves: 0 top, 0.5 centre, 1 bottom. */
        val lyricPos: Float = 0.5f,
        val lyricSideDp: Float = 30f,
        val lyricSizeSp: Float = 25f,
        val lyricsTranslationSizeSp: Float = LyricStyle.DEFAULT.translationSizeSp,
        val lyricWeight: Int = 500,
        /**
         * A session has actually carried its own lyric since SystemUI started.
         *
         * Not the same question as whether a provider module is installed, and the difference is
         * the one worth showing the user: LyricInfo is an LSPosed module, and one that is
         * installed but not enabled - or enabled without the player in its scope - writes
         * nothing while still being in the package list.
         */
        val sessionLyric: Boolean = false,
        /**
         * Which route the lyric on the lock screen came from, in the module's own words -
         * "session", "lyricon", "local", "amll", "ttmlhub", "netease", "qq", "kugou", "kuwo",
         * "lrclib" - or "none" when there is no lyric on screen at all.
         *
         * A word rather than an ordinal, and deliberately not translated here: what each one is
         * called on the page is a table in the UI, and the module keeps adding routes. See
         * LockLyrics.srcName.
         */
        val lyricSource: String = "none",
        /**
         * Whether a Lyricon central answered. Not a package check - see LyriconSource.installed -
         * and the other half of the row above: with neither this nor the LyricInfo package
         * installed, there is nothing on the phone that reads a player's lyric.
         */
        val lyriconInstalled: Boolean = false,
        /** 0 system default, 1 never avoid the fingerprint icon, 2 always avoid it. */
        val fpAvoid: Int = 0,
        val mediaCardConfig: String = MediaCardConfig.normalized(null),
        val miniConfig: String = MiniPlayerConfig.defaultJson(),
        val notificationCompactingAvailable: Boolean = false,
        /** SystemUI found an in-display fingerprint sensor (none, or on the power key: false). */
        val fingerprintSensor: Boolean = false,
        /** The lock screen's torch and camera, in px; see MiniPlayerRuntime.shortcutGeometry. */
        val miniShortcuts: FloatArray? = null,
        val geometry: Geometry = Geometry(),
    ) {
        /** "Artist - Title" out of the module's packageName|song|artist key. */
        val trackLabel: String
            get() {
                val parts = track.split("|")
                if (parts.size < 3) return ""
                val song = parts[1].takeIf { it.isNotBlank() && it != "null" } ?: return ""
                val artist = parts[2].takeIf { it.isNotBlank() && it != "null" }
                return if (artist == null) song else "$song — $artist"
            }
    }

    /**
     * The lock screen's own measurements, in screen pixels, so the preview on the features page
     * can be drawn to scale.
     *
     * None of it is knowable from this side: the media card and the clock belong to SystemUI,
     * every number is device- and clock-style-specific, and the card's position in particular is
     * only meaningful while the keyguard is up. So the module measures and reports, and anything
     * it has not measured yet comes back as zero for the preview to substitute for.
     */
    data class Geometry(
        val screenW: Int = 0,
        val screenH: Int = 0,
        val cardL: Int = 0,
        val cardT: Int = 0,
        val cardW: Int = 0,
        val cardH: Int = 0,
        /**
         * The collapsed clock's glyph box at scale 1, padded by [clockPad] on every side, and
         * the screen y the GLYPHS' top is pinned to - the phone pivots the collapse there, so
         * the pad sits above it and has to be scaled off with everything else.
         */
        val clockW: Float = 0f,
        val clockH: Float = 0f,
        val clockY: Float = 0f,
        val clockPad: Float = 0f,
        /**
         * The box's left at scale 1, and the x the phone scales about. Not always the middle of
         * the screen: the classic clock style is left-aligned under a left-aligned date, and it
         * has to stay left as it shrinks.
         */
        val clockX: Float = 0f,
        val clockPivotX: Float = 0f,
        /**
         * How many times the captured glyphs must be scaled to be the style's full clock - more
         * than 1 when the OEM is squeezing them. 0 = not reported.
         */
        val clockFull: Float = 0f,
    ) {
        val hasScreen: Boolean get() = screenW > 0 && screenH > 0
        val hasCard: Boolean get() = cardW > 0 && cardH > 0
        val hasClock: Boolean get() = clockW > 0f && clockH > 0f
    }

    private fun intent(op: String): Intent = Intent(ACTION).apply {
        setPackage(TARGET)
        addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
        putExtra("op", op)
    }

    /**
     * One setting, sent so that it cannot be lost.
     *
     * It goes out ordered and the module answers it with [OP_ACK]. A setting sent while SystemUI
     * is down - or up, but before the module's receiver exists, which is seconds after a restart -
     * still comes back, only with the 0 it left with, and a plain broadcast could not tell that
     * from success. That was how a switch turned off on a page left open across a restart came
     * back on: the page showed it off, the module never heard, and the file still said on.
     *
     * A setting that is not acknowledged is kept, newest per setting, and sent again by the next
     * [query] that finds the module; [lost] ticks so an open page stops drawing values the module
     * does not hold. A module from before the receipt never acknowledges anything, so for one of
     * those this stays what it was - sent and hoped for.
     *
     * One setting has at most one broadcast in flight. A slider sends on every frame of a drag,
     * and a queue of receipts backed up behind each other would run out the timeout and read as
     * the module gone; values that arrive meanwhile collapse to the newest, sent when the one in
     * flight comes back.
     */
    fun send(context: Context, op: String, extras: Intent.() -> Unit = {}) {
        val app = context.applicationContext
        val intent = intent(op).apply(extras)
        scope.launch {
            if (!moduleAcks) {
                ProbeGuard.send(app, intent)
                return@launch
            }
            val key = pendingKey(intent)
            queued[key] = Pending(++sendSeq, intent)
            if (inFlight.add(key)) {
                try {
                    pump(app, key)
                } finally {
                    inFlight.remove(key)
                }
            }
        }
    }

    private suspend fun pump(app: Context, key: String) {
        while (true) {
            val p = queued.remove(key) ?: return
            if (deliver(app, p.intent)) {
                // A newer value that got through settles any older one still waiting.
                if ((pending[key]?.seq ?: Long.MAX_VALUE) <= p.seq) pending.remove(key)
            } else {
                // Whatever arrived behind it would meet the same nobody; the newest waits instead.
                val newest = queued.remove(key)?.takeIf { it.seq > p.seq } ?: p
                if ((pending[key]?.seq ?: Long.MIN_VALUE) < newest.seq) pending[key] = newest
                markLost()
                return
            }
        }
    }

    /**
     * Ticks whenever something shows the module has gone - an unacknowledged setting, a preview
     * nobody answered. A page keyed on it greys itself out and asks again until it comes back.
     */
    val lost: StateFlow<Int> get() = lostFlow

    /** Something saw the module go. It is most likely SystemUI restarting, so wait for it as for one. */
    fun markLost() {
        restartingSince = SystemClock.elapsedRealtime()
        lostFlow.value = lostFlow.value + 1
    }

    /** What the module answers an op with. The app sends 0; see Main.OP_ACK. */
    private const val OP_ACK = 1

    private class Pending(val seq: Long, val intent: Intent)

    // All of the below is only touched on the main thread: [scope] is the main dispatcher and
    // [query] is called from composition.
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val pending = LinkedHashMap<String, Pending>()
    private val queued = HashMap<String, Pending>()
    private val inFlight = HashSet<String>()
    private var sendSeq = 0L
    private val lostFlow = MutableStateFlow(0)

    /** Whether the module that last answered acknowledges ops. Learned from [query]. */
    @Volatile private var moduleAcks = false

    /** The last answer [query] gave, good or bad, and null until someone asks in this process. */
    @Volatile private var lastQuery: State? = null

    /**
     * The last answer any page got, or null while nobody has asked yet.
     *
     * A page the pager throws away and builds again (MainActivity's beyondViewportPageCount keeps
     * one page either side, so the home page dies whenever the user is two tabs away) has nothing
     * of its own to draw until a fresh answer lands - and the state it would otherwise start from
     * says the module is dead, which is a red card for as long as the broadcast takes. KernelSU
     * holds the same answer in a ViewModel its home page cannot take down with it (HomeViewModel);
     * this is that idea without a ViewModel, in the one object every page already asks.
     */
    fun lastAnswer(): State? = lastQuery

    /** When SystemUI was last restarted from here, or seen to go; see [queryAlive]. */
    @Volatile private var restartingSince = 0L

    /**
     * Which setting an intent sets, so a newer value replaces an older one in [pending]. The op
     * alone is not enough: mediastyle carries its setting as "key", and mediacard sets whichever
     * of its switches it carries.
     */
    private fun pendingKey(intent: Intent): String {
        val names = intent.extras?.keySet()?.sorted()?.joinToString(",") ?: ""
        return intent.getStringExtra("op") + "|" + (intent.getStringExtra("key") ?: "") + "|" + names
    }

    private suspend fun deliver(app: Context, intent: Intent): Boolean =
        broadcast(app, Intent(intent), OP_TIMEOUT_MS)?.code == OP_ACK

    /**
     * Longer than a query's: a query that misses is asked again anyway, where a setting that
     * misses greys the page out, and SystemUI's main thread can be busy for a second on its own.
     */
    private const val OP_TIMEOUT_MS = 3000L

    /** Sends what is waiting, oldest first. True if anything got through. */
    private suspend fun flush(app: Context): Boolean {
        var any = false
        for ((key, p) in pending.entries.toList()) {
            // A newer value for the same setting is on its way already; sending this one now
            // could land after it.
            if (key in inFlight || key in queued || pending[key]?.seq != p.seq) continue
            if (!deliver(app, p.intent)) break
            if (pending[key]?.seq == p.seq) pending.remove(key)
            any = true
        }
        return any
    }

    fun setAuto(context: Context, on: Boolean) = send(context, "auto") { putExtra("on", on) }

    suspend fun applyHidePlayerBackground(context: Context, on: Boolean): Boolean {
        val command = intent("hideplayerbackground").putExtra("on", on)
        if (!deliver(context.applicationContext, command)) return false
        HyperCanvasBridge.synchronizeBlock(context, on)
        return true
    }

    fun setWallpaperDim(context: Context, value: Int) =
        send(context, "wallpaperdim") { putExtra("v", value) }

    fun setHidePlayerBackground(context: Context, on: Boolean) =
        send(context, "hideplayerbackground") { putExtra("on", on) }

    fun setLockCover(context: Context, on: Boolean) =
        send(context, "lockcover") { putExtra("on", on) }

    fun setAutoOpenCover(context: Context, on: Boolean) =
        send(context, "autoopen") { putExtra("on", on) }

    fun setCoverOnTap(context: Context, on: Boolean) =
        send(context, "coverontap") { putExtra("on", on) }

    fun setSplitLyrics(context: Context, on: Boolean) =
        send(context, "splitlyrics") { putExtra("on", on) }

    fun setTabletIslandLeft(context: Context, on: Boolean) =
        send(context, "tabletislandleft") { putExtra("on", on) }

    fun setTabletHiButton(context: Context, on: Boolean) =
        send(context, "tablethibutton") { putExtra("on", on) }

    fun setCover(context: Context, on: Boolean) = send(context, "pushart") { putExtra("on", on) }

    fun setBias(context: Context, v: Float) = send(context, "bias") { putExtra("v", v) }
    fun setFullBlur(context: Context, v: Int) = send(context, "fullBlur") { putExtra("v", v) }

    fun setCoverStyle(context: Context, key: String, value: Float) =
        send(context, "coverstyle") {
            putExtra("key", key)
            putExtra("v", value)
        }


    /**
     * The ops behind settings that no longer have a row in the app: the clock's size, its offset
     * and the height it used to be worked out from, the glass end, the spring, and the two media
     * card switches.
     *
     * Kept rather than deleted, because the ops themselves are still there on the module side and
     * still do something - they move the value for the rest of the session, and nothing writes it
     * down, so a restart puts it back. Deleting these would leave the app unable to reach a
     * protocol it is still party to. None of them is called from this app any more; the settings
     * pages and [SettingsBackup] between them no longer offer the values.
     */
    fun setClockHeight(context: Context, dp: Float) =
        send(context, "clockscale") { putExtra("v", dp) }

    fun setClockSize(context: Context, fraction: Float) =
        send(context, "clocksize") { putExtra("v", fraction) }

    fun setClockOffset(context: Context, dp: Float) =
        send(context, "clockoffset") { putExtra("v", dp) }

    fun setGlassEnd(context: Context, v: Float) = send(context, "glassend") { putExtra("v", v) }

    fun setClockResponse(context: Context, seconds: Float) =
        send(context, "clockspring") { putExtra("v", seconds) }

    fun setCardArtInLyrics(context: Context, on: Boolean) =
        send(context, "mediacard") { putExtra("lyricart", on) }

    fun setCardHideArt(context: Context, on: Boolean) =
        send(context, "mediacard") { putExtra("hideart", on) }

    fun setCardFoldNotifs(context: Context, on: Boolean) =
        send(context, "mediacard") { putExtra("foldnotifs", on) }

    fun setCardTitleCenter(context: Context, on: Boolean) =
        send(context, "mediacard") { putExtra("titlecenter", on) }

    fun setCardTitleTap(context: Context, on: Boolean) =
        send(context, "mediacard") { putExtra("titletap", on) }

    // Its own op rather than a third extra on "mediacard": the switch sits under the card
    // options on screen, but it has nothing to do with the card, and grouping it there on the
    // wire would make moving it later a protocol change.
    fun setHideFingerprint(context: Context, on: Boolean) =
        send(context, "hidefp") { putExtra("on", on) }

    fun setLockIsland(context: Context, on: Boolean) =
        send(context, "lockisland") { putExtra("on", on) }

    fun setBatteryFill(context: Context, on: Boolean) =
        send(context, "batteryfill") { putExtra("on", on) }

    fun setChargeIsland(context: Context, on: Boolean) =
        send(context, "chargeisland") { putExtra("on", on) }

    fun setFodAfterFace(context: Context, on: Boolean) =
        send(context, "fodface") { putExtra("on", on) }

    fun setCoverFlip(context: Context, on: Boolean) =
        send(context, "coverflip") { putExtra("on", on) }

    fun setMaskSwap(context: Context, on: Boolean) =
        send(context, "maskswap") { putExtra("on", on) }

    fun setMaskStyle(context: Context, style: Int) =
        send(context, "maskstyle") { putExtra("value", style) }

    fun setGlowDrift(context: Context, on: Boolean) =
        send(context, "glowdrift") { putExtra("on", on) }

    fun setMeshBackdrop(context: Context, on: Boolean) =
        send(context, "meshbackdrop") { putExtra("on", on) }

    /** See the note above [setClockHeight]: no row offers this any more, the op still works. */
    fun setAodSmall(context: Context, on: Boolean) =
        send(context, "aodclock") { putExtra("small", on) }

    /** MIX Flip switches: status, faceleft (outer screen), hingeart (inner screen). */
    fun setFlip(context: Context, what: String, on: Boolean) =
        send(context, "flip") { putExtra("what", what); putExtra("on", on) }

    fun setFlipLyricSize(context: Context, sp: Float) =
        send(context, "fliplyricsize") { putExtra("sp", sp) }

    fun setFlipRearSeconds(context: Context, sec: Float) =
        send(context, "fliprearsec") { putExtra("sec", sec) }

    fun setFlipRearDark(context: Context, sec: Float) =
        send(context, "flipreardark") { putExtra("sec", sec) }

    fun setFlipRearLevel(context: Context, level: Float) =
        send(context, "fliprearlevel") { putExtra("level", level) }

    fun setClockBesideDate(context: Context, on: Boolean) =
        send(context, "clockbesidedate") { putExtra("on", on) }

    fun setHideClockOnMusic(context: Context, on: Boolean) =
        send(context, "hideclockonmusic") { putExtra("on", on) }

    fun setForceColon(context: Context, on: Boolean) =
        send(context, "colon") { putExtra("on", on) }

    fun setDepthOpen(context: Context, on: Boolean) =
        send(context, "depthopen") { putExtra("on", on) }

    fun setMediaCardStyle(context: Context, key: String, value: Int) =
        send(context, "mediastyle") { putExtra("key", key); putExtra("v", value) }

    fun setMediaCardConfig(context: Context, json: String) =
        send(context, "mediastyle") { putExtra("json", MediaCardConfig.normalized(json)) }

    fun setMediaBarGlow(context: Context, on: Boolean) =
        send(context, "seekglow") { putExtra("on", on) }

    /** The lyrics are always on now; this is how they are turned off for a session. */
    fun setLyrics(context: Context, on: Boolean) =
        send(context, "lyrics") { putExtra("on", on) }

    fun setLyricsHdr(context: Context, on: Boolean) =
        send(context, "lyrichdr") { putExtra("on", on) }

    fun setLyricsKeepOn(context: Context, on: Boolean) =
        send(context, "lyrickeep") { putExtra("on", on) }

    fun setCloseLyriclessCover(context: Context, on: Boolean) =
        send(context, "lyriclessclose") { putExtra("on", on) }

    fun setLyricsTrans(context: Context, on: Boolean) =
        send(context, "lyrictrans") { putExtra("on", on) }

    fun setLyricTranslateConfig(
        context: Context,
        endpoint: String,
        apiKey: String,
        source: String,
        target: String,
        mode: Int,
        provider: String = TranslationProvider.CUSTOM,
    ) = send(context, "lyrictrcfg") {
        putExtra("provider", TranslationProvider.normalize(provider))
        putExtra("endpoint", endpoint)
        putExtra("apikey", apiKey)
        putExtra("source", source)
        putExtra("target", target)
        putExtra("mode", mode)
    }

    /** Re-read the companion settings the extension stores; its UI just changed them. */
    fun refreshCompanion(context: Context) =
        send(context, "companionrefresh") { }
    fun setLyricsRoma(context: Context, on: Boolean) =
        send(context, "lyricroma") { putExtra("on", on) }
    fun setOnDeviceTransliteration(context: Context, on: Boolean) =
        send(context, "lyriclocalroma") { putExtra("on", on) }
    fun manageJapaneseDictionary(context: Context, action: String) =
        send(context, "jdict") { putExtra("action", action) }
    fun manageChineseDictionary(context: Context, action: String) =
        send(context, "cdict") { putExtra("action", action) }
    fun setLocalRomanizer(context: Context, script: String, on: Boolean) =
        send(context, "localromanizer") { putExtra("script", script); putExtra("on", on) }

    fun setHyperGradient(context: Context, on: Boolean) =
        send(context, "hypergradient") { putExtra("on", on) }

    fun setLyricsGroups(context: Context, on: Boolean) =
        send(context, "lyricgroups") { putExtra("on", on) }

    fun setLyricsSearchMode(context: Context, mode: Int) =
        send(context, "lyricsearch") { putExtra("v", mode) }

    fun setLyricsAlign(context: Context, mode: Int) =
        send(context, "lyricalign") { putExtra("v", mode) }

    fun setIslandIphoneGestures(context: Context, on: Boolean) =
        send(context, "islandiphonegestures") { putExtra("on", on) }

    fun setIslandIphoneLanding(context: Context, on: Boolean) =
        send(context, "islandiphoneland") { putExtra("on", on) }

    fun setIslandIphoneTop(context: Context, on: Boolean) =
        send(context, "islandiphonetop") { putExtra("on", on) }

    fun setIslandIphoneFocusBlack(context: Context, on: Boolean) =
        send(context, "islandiphonefocusblack") { putExtra("on", on) }

    fun setLockWidgets(context: Context, on: Boolean, top: Boolean, spec: String, backed: Boolean) =
        send(context, "lockwidgets") {
            putExtra("on", on); putExtra("top", top); putExtra("spec", spec); putExtra("bg", backed)
        }

    /** The lock screen as it is set up, for the widgets' preview: px on the screen. See Main.lockFaceBundle. */
    class LockFace(val clock: Shot?, val lift: Float, val row: FloatArray?)

    suspend fun lockFace(context: Context): LockFace? {
        val b = ask(context, "lockface") ?: return null
        return LockFace(shot(b, "clock"), b.getFloat("lift", 0f), b.getFloatArray("row")?.takeIf { it.size == 8 })
    }

    /** The lock screen's wallpaper, small, read by SystemUI: an app may not. */
    suspend fun lockWallpaper(context: Context): android.graphics.Bitmap? =
        ask(context, "lockwallpaper")?.getByteArray("jpg")?.let { android.graphics.BitmapFactory.decodeByteArray(it, 0, it.size) }

    /** The phone's paired Bluetooth devices, read by SystemUI, for the battery widgets. */
    suspend fun lockWidgetDevices(context: Context): Map<String, LockWidgetPower> {
        val b = ask(context, "lockwidgetdevices") ?: return emptyMap()
        val ids = b.getStringArray("id") ?: return emptyMap()
        val names = b.getStringArray("name")!!
        val icons = b.getStringArray("icon")!!
        val levels = b.getIntArray("level")!!
        val charging = b.getBooleanArray("charging")!!
        val connected = b.getBooleanArray("connected")!!
        return ids.indices.associate {
            ids[it] to LockWidgets.devicePower(context, levels[it], charging[it], names[it], icons[it], connected[it])
        }
    }

    fun setClockFullDepth(context: Context, on: Boolean) =
        send(context, "clockfulldepth") { putExtra("on", on) }

    fun setAmapMap(context: Context, on: Boolean) =
        send(context, "amapmap") { putExtra("on", on) }

    fun setIslandLength(context: Context, dp: Int) =
        send(context, "islandlength") { putExtra("v", IslandGesturePolicy.extraLength(dp)) }

    fun setIslandRoundPercent(context: Context, percent: Int) =
        send(context, "islandroundends") { putExtra("v", percent) }

    fun setIslandRim(context: Context, on: Boolean) =
        send(context, "islandrim") { putExtra("on", on) }

    fun setIslandIphoneRadius(context: Context, dp: Int) =
        send(context, "islandiphoneradius") { putExtra("v", IslandGesturePolicy.radius(dp)) }

    fun setLyricsDepthBlur(context: Context, percent: Int) =
        send(context, "lyricdepthblur") { putExtra("v", percent.coerceIn(0, 200)) }

    fun setLyricsAliveFx(context: Context, mode: Int) =
        send(context, "lyricalive") { putExtra("v", mode) }


    fun setLyricProviders(context: Context, state: State) =
        setLyricProviders(context, mapOf(
            "qq" to state.providerQq,
            "netease" to state.providerNetease,
            "kuwo" to state.providerKuwo,
            "kugou" to state.providerKugou,
            "lrclib" to state.providerLrcLib,
            "binilyrics" to state.providerBiniLyrics,
            "variants" to state.providerVariants,
        ))

    /** Partial restores change only the provider fields present in the backup. */
    fun setLyricProviders(context: Context, values: Map<String, Boolean>) =
        send(context, "lyricproviders") {
            for (key in listOf("qq", "netease", "kuwo", "kugou", "lrclib", "binilyrics", "variants")) {
                values[key]?.let { putExtra(key, it) }
            }
        }

    fun setLyricOfflineCache(context: Context, on: Boolean) =
        send(context, "lyricofflinecache") { putExtra("on", on) }

    fun setLyricsTranslationSize(context: Context, value: Float) =
        send(context, "lyricstyle") {
            putExtra("key", LyricStyle.TRANSLATION_SIZE)
            putExtra("v", value)
        }

    fun setFingerprintAvoid(context: Context, mode: Int) =
        send(context, "fpavoid") { putExtra("mode", mode) }

    fun setMiniConfig(context: Context, json: String) =
        send(context, "minicfg") { putExtra("json", MiniPlayerConfig.normalizedJson(json)) }

    /** The lyrics SystemUI is showing, as LRC text; null when there are none or no answer. */
    suspend fun lyricsLrc(context: Context): String? =
        broadcast(context.applicationContext, intent("lyricexport"))?.data

    /**
     * Asks the module for everything at once. Returns a dead State rather than throwing when the
     * module is not there - "not installed" is a normal thing for this screen to display.
     */
    suspend fun query(context: Context): State {
        val b = ask(context, "query")
        var state = fromBundle(b)
        // Kept whether or not the module answered. A dead answer is an answer: it is what the
        // next page to be built should draw instead of its own default, which is dead too.
        if (!state.alive) return state.also { lastQuery = it }
        moduleAcks = b?.getBoolean("acks", false) == true
        // Whatever was set while it was away goes first, and the answer is asked for again so
        // the page shows those settings rather than the values they replaced.
        if (pending.isNotEmpty() && flush(context.applicationContext)) {
            state = fromBundle(ask(context, "query"))
        }
        lastQuery = state
        return state
    }

    /**
     * The same question, asked again until it is answered.
     *
     * One query is a 1.5s shot at a process that may be on its way up. "重启全部作用域" kills
     * SystemUI, and the module's receiver is not registered until the keyguard's clock container
     * attaches - seconds later, and not at all until the keyguard is built. A screen that asks
     * once and keeps the answer therefore shows a DEAD module for as long as it stays open, with
     * every value on it drawn from a default rather than from a setting, and the settings the
     * user then appears to change go nowhere.
     *
     * Widening gaps and then it gives up: "the module is not installed" has to stay a state this
     * settles into, not a poll that runs for as long as the screen is open. Except straight after
     * a restart: SystemUI's keyguard can take 20s to come up cold, longer than those gaps add up
     * to, and a page that gave up inside that told the user to go and restart SystemUI - which
     * starts the wait over. So for [RESTART_WAIT_MS] after one it keeps asking, and only then
     * counts down the gaps.
     */
    suspend fun queryAlive(context: Context): State {
        var state = query(context)
        var tries = 0
        while (!state.alive) {
            val gap = if (restarting()) RESTART_POLL_MS
                      else RETRY_GAPS_MS.getOrNull(tries++) ?: return state
            kotlinx.coroutines.delay(gap)
            state = query(context)
        }
        return state
    }

    private fun restarting(): Boolean =
        restartingSince != 0L && SystemClock.elapsedRealtime() - restartingSince < RESTART_WAIT_MS

    /**
     * The waits between [queryAlive]'s attempts. An attempt at a process with no receiver comes
     * back at once; only one that is there and slow costs up to the timeout.
     */
    private val RETRY_GAPS_MS = longArrayOf(1000L, 2000L, 4000L, 8000L)
    private const val RESTART_POLL_MS = 2000L
    private const val RESTART_WAIT_MS = 60_000L

    /**
     * A picture of one of SystemUI's own views, with the screen rectangle it occupies.
     *
     * The preview paints these where they belong instead of drawing its own idea of them: the
     * media card's text, seek bar, buttons and thumbnail are the real ones, and so are the torch
     * and camera shortcuts, whose icons are whatever the user has assigned to them.
     */
    data class Shot(val bitmap: Bitmap, val l: Int, val t: Int, val w: Int, val h: Int)

    /**
     * Where the album art goes on the card and how rounded it is, as FRACTIONS of the card.
     *
     * The artwork is cut out of the captured card and painted back by the app - a software
     * canvas does not apply a view's outline clip, so leaving it in the capture put a
     * hard-cornered square where the OEM draws a rounded one.
     *
     * Fractions rather than pixels because the card is not always the size it is on the lock
     * screen: pull the shade down over the app and the same view is laid out for the shade, and
     * a capture taken there gets stretched to the lock screen's width when it is drawn.
     */
    data class ArtSlot(val l: Float, val t: Float, val w: Float, val h: Float, val radius: Float)

    /**
     * What the preview needs and cannot get for itself. [artUnchanged] means keep the artwork
     * you already have; [shortcuts] are only filled in when they were asked for.
     */
    data class Preview(
        /** False when nothing answered - the module is gone, not merely without a picture. */
        val alive: Boolean = true,
        val track: String = "",
        val art: Bitmap? = null,
        val artUnchanged: Boolean = false,
        val card: Shot? = null,
        val cardRadius: Float = 0f,
        val artSlot: ArtSlot? = null,
        /** The two clock trees: the hour is drawn in one, the minute in the other. */
        val clockHour: Bitmap? = null,
        val clockMinute: Bitmap? = null,
        /** The date line above the clock, with the place cover mode pins it to. */
        val date: Shot? = null,
        /**
         * The clock's geometry, carried with the pictures rather than only in a query: it
         * changes whenever the lock screen clock style does, and a stale one leaves the app
         * holding a clock it has nowhere to put.
         */
        val clockGeometry: Geometry? = null,
        /** See State.clockHasGlass - a property of the style, so it rides with every reply. */
        val clockHasGlass: Boolean = false,
        /** See State.clockSize. */
        val clockSize: Float = 0f,
        /** See State.lyricSource. Carried with the pictures so the row keeps up mid-track. */
        val lyricSource: String = "",
        val left: Shot? = null,
        val right: Shot? = null,
    )

    /**
     * Asks the module for a picture of the lock screen's moving parts.
     *
     * [have] is the track whose artwork the caller already holds - a poller passes it and gets
     * a few hundred bytes back instead of the same JPEG. [shortcuts] asks for the torch and
     * camera buttons, which never change, so it is worth passing once and then not again.
     * [shots] false asks for the state fields alone, with no picture drawn on SystemUI's side.
     */
    suspend fun preview(
        context: Context,
        have: String = "",
        shortcuts: Boolean = false,
        shots: Boolean = true,
    ): Preview {
        val reply = broadcast(context.applicationContext, intent("preview").apply {
            putExtra("have", have)
            putExtra("shortcuts", shortcuts)
            putExtra("shots", shots)
        })
        // Back without extras is nobody there; not back at all is a SystemUI too busy to answer
        // within the timeout, which is not a reason to grey the page out.
        val b = reply?.extras ?: return Preview(alive = reply == null)
        val same = b.getBoolean("same", false)
        return Preview(
            track = if (same) have else (b.getString("track") ?: ""),
            art = if (same) null else decode(b.getByteArray("jpg")),
            artUnchanged = same,
            card = shot(b, "card"),
            cardRadius = b.getFloat("cardradius", 0f),
            artSlot = artSlot(b),
            clockHour = decode(b.getByteArray("clock0")),
            clockMinute = decode(b.getByteArray("clock1")),
            date = shot(b, "date"),
            left = shot(b, "sl"),
            right = shot(b, "sr"),
            clockGeometry = if (b.getFloat("clockw", 0f) > 0f) clockGeometry(b) else null,
            clockHasGlass = b.getBoolean("clockglass", false),
            clockSize = sizeOf(b),
            lyricSource = b.getString("lyricsrc") ?: "",
        )
    }

    private fun clockGeometry(b: Bundle) = Geometry(
        clockW = b.getFloat("clockw", 0f),
        clockH = b.getFloat("clockh", 0f),
        clockY = b.getFloat("clocky", 0f),
        clockPad = b.getFloat("clockpad", 0f),
        clockX = b.getFloat("clockx", 0f),
        clockPivotX = b.getFloat("clockpivotx", 0f),
        clockFull = fullOf(b),
    )

    private fun artSlot(b: Bundle): ArtSlot? {
        val r = b.getFloatArray("artfrac") ?: return null
        if (r.size != 4 || r[2] <= 0f || r[3] <= 0f) return null
        return ArtSlot(r[0], r[1], r[2], r[3], b.getFloat("artradius", 0f))
    }

    private fun shot(b: Bundle, key: String): Shot? {
        val bitmap = decode(b.getByteArray(key)) ?: return null
        val r = b.getIntArray(key + "rect") ?: return null
        if (r.size != 4 || r[2] <= 0 || r[3] <= 0) return null
        return Shot(bitmap, r[0], r[1], r[2], r[3])
    }

    private fun decode(bytes: ByteArray?): Bitmap? {
        if (bytes == null) return null
        return try {
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        } catch (_: Throwable) {
            null
        }
    }

    /**
     * One ordered broadcast, answered in the result extras. Returns null rather than throwing
     * when nothing answers: "the module is not loaded" is a state this app displays, not an
     * error it recovers from.
     */
    private suspend fun ask(
        context: Context,
        op: String,
        extras: Intent.() -> Unit = {},
    ): Bundle? = broadcast(context.applicationContext, intent(op).apply(extras))?.extras

    private class Reply(val code: Int, val extras: Bundle?, val data: String? = null)

    /**
     * The ordered broadcast under both [ask] and [send]. It comes back even when no receiver is
     * registered - with the 0 it was sent with and no extras - so null here means only that the
     * timeout ran out first.
     */
    private suspend fun broadcast(
        app: Context,
        intent: Intent,
        timeoutMs: Long = QUERY_TIMEOUT_MS,
    ): Reply? =
        suspendCancellableCoroutine { cont ->
            var done = false
            val handler = Handler(Looper.getMainLooper())

            val receiver = object : BroadcastReceiver() {
                override fun onReceive(c: Context?, i: Intent?) {
                    if (done) return
                    done = true
                    handler.removeCallbacksAndMessages(null)
                    cont.resume(Reply(resultCode, getResultExtras(false), resultData))
                }
            }
            // Nothing back within the timeout; do not leave the caller hanging on it.
            handler.postDelayed({
                if (!done) {
                    done = true
                    cont.resume(null)
                }
            }, timeoutMs)

            try {
                // With the app's identity: the module answers no one else (ProbeGuard).
                app.sendOrderedBroadcast(intent, null, ProbeGuard.options(), receiver, handler,
                    0, null, null)
            } catch (_: Throwable) {
                if (!done) {
                    done = true
                    cont.resume(null)
                }
            }
        }

    private fun fromBundle(b: Bundle?): State {
        if (b == null || !b.getBoolean("alive", false)) return State()
        return State(
            alive = true,
            build = b.getInt("build", 0),
            cover = b.getBoolean("cover", false),
            auto = b.getBoolean("auto", false),
            bias = b.getFloat("bias", 0.34f),
            fullBlur = b.getInt("fullBlur", 50),
            coverStyle = b.getInt("coverstyle", 0),
            hidePlayerBackground = b.getBoolean("hideplayerbackground", false),
            lockCover = b.getBoolean("lockcover", true),
            autoOpenCover = b.getBoolean("autoopen", true),
            lyricsUsed = b.getBoolean("lyricsused", true),
            coverOnTap = b.getBoolean("coverontap", false),
            splitLyrics = b.getBoolean("splitlyrics", false),
            tabletIslandLeft = b.getBoolean("tabletislandleft", false),
            tabletHiButton = b.getBoolean("tablethibutton", false),
            wallpaperDim = b.getInt("wallpaperdim", 35),
            coverCardFill = b.getFloat("covercardfill", 1f),
            coverCardPos = b.getFloat("covercardpos", 0.5f),
            clockHeightDp = b.getFloat("clock", 36f),
            clockSize = sizeOf(b),
            clockOffsetDp = b.getFloat("clockoff", 0f),
            clockResponse = b.getFloat("spring", 0.38f),
            glassEnd = b.getFloat("glass", 0f),
            cardShowing = b.getBoolean("card", false),
            lockWallpaperOk = b.getBoolean("lockwp", false),
            clockHasGlass = b.getBoolean("clockglass", false),
            track = b.getString("track") ?: "",
            player = b.getString("player") ?: "",
            // The three fixed-on ones fall back to their fixed value here too: the defaults in
            // the bundle are for a module too old to send the key, and there is no longer a
            // version of this that would have them off by choice.
            mcHideArt = b.getBoolean("mcart", true),
            mcArtInLyrics = b.getBoolean("mclyricart", true),
            mcTitleTap = b.getBoolean("mctap", false),
            mcTitleCenter = b.getBoolean("mccenter", false),
            mcFoldNotifs = b.getBoolean("mcfold", false),
            hideFingerprint = b.getBoolean("hidefp", false),
            lockIsland = b.getBoolean("lockisland", false),
            batteryFill = b.getBoolean("batteryfill", false),
            chargeIsland = b.getBoolean("chargeisland", false),
            fodAfterFace = b.getBoolean("fodface", false),
            coverFlip = b.getBoolean("coverflip", false),
            maskSwap = b.getBoolean("maskswap", true),
            maskStyle = b.getInt("maskstyle", 0),
            glowDrift = b.getBoolean("glowdrift", true),
            meshBackdrop = b.getBoolean("meshbackdrop", false),
            aodSmall = b.getBoolean("aodsmall", true),
            clockBesideDate = b.getBoolean("clockbesidedate", false),
            hideClockOnMusic = b.getBoolean("hideclockonmusic", true),
            flipStatus = b.getBoolean("flipstatus", true),
            flipFaceLeft = b.getBoolean("flipfaceleft", true),
            flipHingeArt = b.getBoolean("fliphingeart", false),
            flipLyricSp = b.getFloat("fliplyricsp", 20f),
            flipRear = b.getBoolean("fliprear", false),
            flipRearSec = b.getFloat("fliprearsec", 15f),
            flipRearDark = b.getFloat("flipreardark", 120f),
            flipRearLevel = b.getFloat("fliprearlevel", 100f),
            flipRearAuto = b.getBoolean("flipreara", true),
            flipRearAlone = b.getBoolean("fliprearalone", false),
            flipVolRing = b.getBoolean("flipvolring", false),
            flipProgRing = b.getBoolean("flipprogring", false),
            flipRearNow = b.getFloat("fliprearnow", -1f),
            forceColon = b.getBoolean("colon", false),
            depthOpen = b.getBoolean("depthopen", true),
            mediaBarGlow = b.getBoolean("seekglow", true),
            lyrics = b.getBoolean("lyrics", true),
            lyricsKeepOn = b.getBoolean("lyrickeep", false),
            closeLyriclessCover = b.getBoolean("lyriclessclose", false),
            lyricsHdr = b.getBoolean("lyrichdr", false),
            // Defaults the other way: this one is on for anyone whose module predates the key.
            lyricsTrans = b.getBoolean("lyrictrans", true),
            lyricOnlineMode = b.getInt("lyrictrmode", 0),
            lyricTranslateProvider = TranslationProvider.normalize(b.getString("lyrictrprovider")),
            lyricTranslateEndpoint = b.getString("lyrictrendpoint") ?: "",
            lyricTranslateApiKey = b.getString("lyrictrkey") ?: "",

            lyricTranslateSource = b.getString("lyrictrsource") ?: "auto",
            lyricTranslateTarget = b.getString("lyrictrtarget") ?: "en",
            lyricsAliveFx = b.getInt("lyricalive", 0),
            stanzaVersion = b.getString("stanzaver") ?: "",
            stanzaVersionCode = b.getInt("stanzacode", 0),
            stanzaUpdateTime = b.getLong("stanzatime", 0L),
            lyricText = b.getString("previewlyrictext") ?: "",
            lyricLineStart = b.getInt("previewlyricstart", 0),
            lyricLineEnd = b.getInt("previewlyricend", 0),
            lyricPositionMs = b.getInt("previewlyricpos", 0),
            lyricPlaying = b.getBoolean("previewlyricplaying", false),
            lyricsDepthBlur = b.getInt("lyricdepthblur", 100).coerceIn(0, 200),
            islandIphoneGestures = b.getBoolean("islandiphonegestures", false),
            islandIphoneLanding = b.getBoolean("islandiphoneland", false),
            islandIphoneTop = b.getBoolean("islandiphonetop", false),
            islandIphoneRadius = IslandGesturePolicy.radius(
                b.getInt("islandiphoneradius", IslandGesturePolicy.DEFAULT_RADIUS_DP)),
            islandIphoneFocusBlack = b.getBoolean("islandiphonefocusblack", true),
            islandRoundPercent = b.getInt("islandroundpct", 0),
            islandRim = b.getBoolean("islandrim", false),
            islandLength = IslandGesturePolicy.extraLength(b.getInt("islandlength", 0)),
            clockFullDepth = b.getBoolean("clockfulldepth", false),
            amapMap = b.getBoolean("amapmap", false),
            lockWidgets = b.getBoolean("lockwidgets", false),
            lockWidgetsTop = b.getBoolean("lockwidgetstop", true),
            lockWidgetSpec = b.getString("lockwidgetspec") ?: LockWidgetSpec.DEFAULT,
            lockWidgetsBacked = b.getBoolean("lockwidgetbg", false),
            providerQq = b.getBoolean("providerqq", true),
            providerNetease = b.getBoolean("providernetease", true),
            providerKuwo = b.getBoolean("providerkuwo", true),
            providerKugou = b.getBoolean("providerkugou", true),
            providerLrcLib = b.getBoolean("providerlrclib", true),
            providerBiniLyrics = b.getBoolean("providerbinilyrics", true),
            providerVariants = b.getBoolean("providervariants", true),
            lyricOfflineCache = b.getBoolean("lyricofflinecache", true),
            lyricsRoma = b.getBoolean("lyricroma", false),
            onDeviceTransliteration = b.getBoolean("lyriclocalroma", false),
            onDeviceTransliterationState = b.getInt("lyriclocalromastate", 0),
            onDeviceTransliterationProgress = b.getInt("lyriclocalromaprogress", -1),
            onDeviceTransliterationError = b.getString("lyriclocalromaerror") ?: "",
            localJapanese = b.getBoolean("lyriclocaljapanese", true),
            localChinese = b.getBoolean("lyriclocalchinese", false),
            localKorean = b.getBoolean("lyriclocalkorean", false),
            localCyrillic = b.getBoolean("lyriclocalcyrillic", false),
            localGreek = b.getBoolean("lyriclocalgreek", false),
            localChineseState = b.getInt("lyriclocalchinesestate", 0),
            localChineseProgress = b.getInt("lyriclocalchineseprogress", -1),
            localChineseError = b.getString("lyriclocalchineseerror") ?: "",
            hyperGradient = b.getBoolean("hypergradient", false),
            lyricsGroups = b.getBoolean("lyricgroups", false),
            lyricsSearchMode = b.getInt("lyricsearch", 0),
            lyricsAlign = b.getInt("lyricalign", 0),
            lyricFill = b.getFloat("lyricfill", 1f),
            lyricPos = b.getFloat("lyricpos", 0.5f),
            lyricSideDp = b.getFloat("lyricside", 30f),
            lyricSizeSp = b.getFloat("lyricsize", 25f),
            lyricsTranslationSizeSp = LyricStyle.DEFAULT.with(LyricStyle.TRANSLATION_SIZE,
                b.getFloat("lyrictranslationsize", LyricStyle.DEFAULT.translationSizeSp)).translationSizeSp,
            lyricWeight = b.getInt("lyricweight", 500),
            sessionLyric = b.getBoolean("sessionlyric", false),
            lyricSource = b.getString("lyricsrc") ?: "none",
            lyriconInstalled = b.getBoolean("lyricon", false),
            fpAvoid = b.getInt("fpavoid", 0),
            mediaCardConfig = MediaCardConfig.normalized(b.getString("mediastyle")),
            miniConfig = MiniPlayerConfig.normalizedJson(b.getString("minicfg")),
            notificationCompactingAvailable = b.getBoolean("notificationcompactavailable", false),
            fingerprintSensor = b.getBoolean("fod", false),
            miniShortcuts = b.getFloatArray("minishortcuts")?.takeIf { it.size == 9 },
            geometry = Geometry(
                screenW = b.getInt("sw", 0),
                screenH = b.getInt("sh", 0),
                cardL = b.getInt("cardl", 0),
                cardT = b.getInt("cardt", 0),
                cardW = b.getInt("cardw", 0),
                cardH = b.getInt("cardh", 0),
                clockW = b.getFloat("clockw", 0f),
                clockH = b.getFloat("clockh", 0f),
                clockY = b.getFloat("clocky", 0f),
                clockPad = b.getFloat("clockpad", 0f),
                clockX = b.getFloat("clockx", 0f),
                clockPivotX = b.getFloat("clockpivotx", 0f),
                clockFull = fullOf(b),
            ),
        )
    }

    /** The module sends NaN for a size it could not work out; that is 0 here. */
    private fun sizeOf(b: Bundle): Float = b.getFloat("clocksize", 0f).let { if (it > 0f) it else 0f }

    private fun fullOf(b: Bundle): Float = b.getFloat("clockfull", 0f).let { if (it > 0f) it else 0f }

    /** Restarting SystemUI is how most module changes are picked up. Needs root. */
    fun restartSystemUi(): Boolean {
        restartingSince = SystemClock.elapsedRealtime()
        return kill("com.android.systemui")
    }

    /**
     * The only scopes any restart touches: SystemUI, the wallpaper, the lock screen editor and the
     * SystemUI plugin. Never the system framework (system_server: killing it is a soft reboot),
     * nor a player the user enabled.
     */
    /** After a module update, how long to leave LSPosed before restarting the scopes (UpdateReceiver). */
    const val UPDATE_RESTART_DELAY_MS = 20_000L
    /** Without root each scope restarts itself; well after the app's go, or the two restart it twice. */
    const val UPDATE_SELF_RESTART_MS = UPDATE_RESTART_DELAY_MS + 10_000L

    val RESTART_SCOPES = listOf("com.android.systemui", "com.miui.miwallpaper", "com.miui.aod", "miui.systemui.plugin")

    /** The fixed scopes ([RESTART_SCOPES]), so a fresh enable takes everywhere. */
    @Suppress("UNUSED_PARAMETER")
    fun restartScopes(context: Context): Boolean = restartScope(context)

    /**
     * SystemUI and the lock screen editor, which judge a wallpaper's depth each with their own
     * copy of the threshold, built once per process (HyperTweaks.openDepthThreshold).
     */
    fun restartDepthProcesses(): Boolean {
        val editor = killTree("com.miui.aod")
        return restartSystemUi() && editor
    }

    /**
     * The wallpaper process is the other half of the module and restarts independently. It is
     * worth its own entry because the texture is read once when the GL surface is created: if a
     * cover ever ends up wrong on screen, this is what re-reads it from disk.
     */
    fun restartWallpaper(): Boolean = kill("com.miui.miwallpaper")

    /** Only the extension's two shipped scopes, after its blocking policy has been persisted. */
    fun restartCanvasScopes(): Boolean {
        val spotify = killTree("com.spotify.music")
        val systemUi = restartSystemUi()
        return spotify && systemUi
    }

    /**
     * The fixed scopes ([RESTART_SCOPES]) in one go: Restart all scoped apps, and every update.
     *
     * It used to be every process LSPosed reported the module running in; with the system scope
     * granted that list held system_server, and an update soft-rebooted the phone (2026-12-06).
     *
     * A package's own name is not enough any more. The lock screen editor runs as
     * `com.miui.aod:keyguardeditor`, and `pidof` matches a process name exactly - so the entry
     * that was added for the editor restarted everything except the editor, which is the one
     * process the hooks on it had to be re-read into. [killTree] takes the sub-processes too.
     */
    @Suppress("UNUSED_PARAMETER")
    fun restartScope(context: Context): Boolean {
        restartingSince = SystemClock.elapsedRealtime()
        // By name, never by what LSPosed reports running: that list has system_server in it once
        // the system scope is granted, under a name that is not "system_server".
        var all = true
        for (pkg in RESTART_SCOPES) if (!killTree(pkg)) all = false
        return all
    }

    /**
     * The package's process and every `package:name` process under it.
     *
     * `pkill -f` matches the whole command line, which for an Android app is its process name,
     * and the anchor stops `com.miui.aod` from also matching a package that merely ends with it.
     * A package with nothing running is not a failure: pkill reports "no match" and the caller
     * only wants to know that nothing refused to die.
     */
    private fun killTree(pkg: String): Boolean = try {
        val p = Runtime.getRuntime().exec(
            arrayOf("su", "-c", "pkill -f '^$pkg(\$|:)' ; true"),
        )
        p.waitFor() == 0
    } catch (_: Throwable) {
        false
    }

    private fun kill(process: String): Boolean = try {
        val p = Runtime.getRuntime().exec(arrayOf("su", "-c", "kill \$(pidof $process)"))
        p.waitFor() == 0
    } catch (_: Throwable) {
        false
    }
}
