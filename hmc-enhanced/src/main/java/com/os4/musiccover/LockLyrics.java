// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 zyl6932 (HyperMusicCover, https://github.com/zyl6932/HyperMusicCover)
// Modifications Copyright (C) 2026 Lewewe (HyperMusicCover-Enhanced, https://github.com/Lewewe/HyperMusicCover-Enhanced)
// Modifications Copyright (C) 2026 Leaf
// Modifications Copyright (C) 2026 dagu
// Modifications Copyright (C) 2026 puhboo
package com.os4.musiccover;

import android.content.Intent;
import android.media.session.MediaController;
import android.media.session.PlaybackState;
import android.os.SystemClock;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;

import com.os4.musiccover.aliveapi.AliveCompanion;

import java.util.Collections;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Lock screen lyrics: which song's lines are loaded, where the singing is, and whether the view
 * should be in the keyguard at all. The drawing is LyricView's; Main only reports events here.
 *
 * Everything runs on SystemUI's main thread except the fetch, which LyricSource does on its own
 * threads and hands back on main.
 *
 * The lines belong to the TRACK, not to cover mode. Leaving cover mode and coming back on the
 * same song - two taps on the cover - keeps them, where the first version dropped them on exit
 * and never looked the same song up again.
 */
final class LockLyrics {
    private LockLyrics() {
    }

    private static final String TAG = "[MCLyric] ";

    static volatile boolean verbose;

    /**
     * Whether the lyrics are the lock screen's to show.
     *
     * ON, and not a switch any more: the app has no row for it and loadState does not read one.
     * The two-finger tap below is how the lock screen is asked to show the cover instead, and it
     * is the one that survives - it is what the setting was for most of its life. It does mean
     * the network fetch happens inside SystemUI without anyone asking for it; that is the trade
     * the setting was removed for, and `op lyrics` still turns it off for the rest of the
     * session.
     */
    static volatile boolean sEnabled = true;

    /**
     * Whether the lock screen's two-finger tap has taken the lyrics away.
     *
     * A view of the switch, not the switch: the app's setting is untouched, and this only says
     * the lock screen shows the cover instead. It stands until the next two-finger tap - across
     * songs, lock screens, the card going away and coming back, and a SystemUI restart (it is in
     * the state file). It used to be dropped on every fresh entry into cover mode, which the user
     * read as the choice being forgotten whenever the media card went.
     *
     * The one other thing that clears it is the app's switch: turning the lyrics on while a tap
     * had hidden them would otherwise leave the switch saying on over a lock screen showing the
     * cover. Written by setEnabled, toggleByTap and the state file, and nowhere else.
     */
    static volatile boolean sTapHidden;

    private static final ArtworkPageState sArtworkPage = new ArtworkPageState();

    private static String sKey = "";
    /** Stable identity for the live track, used only by the persistent queue-ready cache. */
    private static String sReadyPkg = "";
    private static String sReadyMediaId = "";
    private static List<LyricLine> sLines = Collections.emptyList();
    private static int sVersion;
    /** Bumped per lookup, so an answer overtaken by the next song is dropped. */
    private static int sGen;
    private static String sWhy = "";

    private static LyricView sView;
    private static MediaController sController;
    private static volatile PlaybackState sState;
    private static long sStateReadAt;

    /** The user's second switch: keep the screen lit while lyrics are playing on the lock screen. */
    static volatile boolean sKeepOn;
    private static boolean sHolding;

    /**
     * The third switch: a held note's glow brighter than white on an HDR screen.
     *
     * Off by default, and it was off for a reason that has since been fixed: the colour mode is a
     * whole window's, and the lyrics used to share the lock screen's with the clock and the media
     * card, so the card's material was drawn as HDR content and brightened (reported 2026-09-16,
     * still there on 2026-09-29 with the headroom request removed - SurfaceFlinger picks its own
     * 5.00). With this switch on the lyrics have a window of their own, and only it is switched
     * - see {@link LyricWindow}; with it off they stay in the keyguard's layer, since the window
     * costs them the lock screen's z-order (see attach). Off by default until that has been
     * lived with.
     */
    static volatile boolean sHdr = false;
    /**
     * The fourth switch: whether a line's translation is drawn under it.
     *
     * On by default, because it is what the lyrics look like when the source has one: off is for
     * people who read the language and find the second line in the way. It is not a filter on
     * what is fetched - the layout drops the translation's rows, so the lines close up rather
     * than leaving a gap where it was.
     */
    static volatile boolean sTrans = true;
    static final int TR_MODE_OFF = 0;
    static final int TR_MODE_ORIGINAL_AND_TRANSLATION = 1;
    // Translation-only is intentionally not used in this MVP: the renderer's karaoke timing and
    // focus path are owned by the primary text, so this mode currently falls back to dual-line.
    static final int TR_MODE_TRANSLATION_ONLY = 2;
    static volatile int sOnlineTranslateMode = TR_MODE_OFF;
    static volatile String sTranslateProvider = TranslationProvider.CUSTOM;
    static volatile String sTranslateEndpoint = "";
    static volatile String sTranslateApiKey = "";
    static volatile String sTranslateSourceLang = "auto";
    static volatile String sTranslateTargetLang = "en";

    private static volatile int sBpm;
    private static volatile int sTranslateRevision;
    /** Optional motion/effect level for lyric rendering; see AliveLyricsEffects constants. */
    static volatile int sAliveFx = AliveLyricsEffects.OFF;
    static volatile int sDepthBlur = LyricDepthBlur.DEFAULT;
    static volatile boolean sProviderQq = true;
    static volatile boolean sProviderNetease = true;
    static volatile boolean sProviderKuwo = true;
    static volatile boolean sProviderKugou = true;
    static volatile boolean sProviderLrcLib = true;
    static volatile boolean sProviderBiniLyrics = true;
    static volatile boolean sProviderVariants = true;
    static volatile boolean sOfflineCache = true;
    static final int SEARCH_ORIGINAL = 0, SEARCH_EXTENDED = 1, SEARCH_HYBRID = 2;
    static volatile int sSearchMode = SEARCH_ORIGINAL;

    static boolean setSearchMode(int mode) {
        int next = (mode == SEARCH_EXTENDED || mode == SEARCH_HYBRID) ? mode : SEARCH_ORIGINAL;
        if (sSearchMode == next) return false;
        sSearchMode = next;
        return true;
    }

    static void searchModeChanged() {
        NextLyrics.configurationChanged();
        CACHE.clear();
        unpark();
        Main.main().removeCallbacks(SETTLED_LOOKUP);
        if (sDemo || !sEnabled || sKey.isEmpty() || sController == null) return;
        sInfoSeen = LyricSource.infoFor(sController);
        sInfoTries = 0;
        // Keep the current lyrics visible while the selected strategy reads them again.
        lookup(sKey, sController, true);
    }
    /**
     * The fifth: whether a line's romanisation is drawn under it, over the translation. Off by
     * default and apart from the translation's switch - either can be shown alone (#64). Like
     * the translation it is laid out, not fetched: switching it redraws what is already there.
     */
    static volatile boolean sRoma = false;
    /** Downloads and enables the optional local Japanese reading dictionary. */
    static volatile boolean sOnDeviceTransliteration = false;
    /** Small built-in reading engines, individually opt-in from Dictionaries. */
    // Enabled by default to preserve existing Japanese dictionary behavior.
    static volatile boolean sLocalJapanese = true;
    static volatile boolean sLocalChinese = false;
    static volatile boolean sLocalKorean = false;
    static volatile boolean sLocalCyrillic = false;
    static volatile boolean sLocalGreek = false;
    /** Optional retention of quick successive lyrics in readable groups of up to four lines. */
    static volatile boolean sRapidGroups = false;
    /** The two switches together, as LyricLine.under() and the layout read them. */
    static final int BELOW_TRANS = 1, BELOW_ROMA = 2;

    static boolean setTranslateConfig(String provider, String endpoint, String apiKey,
                                      String sourceLang, String targetLang, int mode) {
        String backend = TranslationProvider.normalize(provider);
        String ep = endpoint == null ? "" : endpoint.trim();
        String key = apiKey == null ? "" : apiKey.trim();
        String src = sourceLang == null ? "auto" : sourceLang.trim();
        String dst = targetLang == null ? "en" : targetLang.trim();
        if (src.isEmpty()) src = "auto";
        if (dst.isEmpty()) dst = "en";
        int nextMode = mode <= TR_MODE_OFF ? TR_MODE_OFF : TR_MODE_ORIGINAL_AND_TRANSLATION;
        boolean changed = !backend.equals(sTranslateProvider)
                || !ep.equals(sTranslateEndpoint) || !key.equals(sTranslateApiKey)
                || !src.equals(sTranslateSourceLang) || !dst.equals(sTranslateTargetLang)
                || nextMode != sOnlineTranslateMode;
        sTranslateProvider = backend;
        sTranslateEndpoint = ep;
        sTranslateApiKey = key;
        sTranslateSourceLang = src;
        sTranslateTargetLang = dst;
        sOnlineTranslateMode = nextMode;
        if (changed) sTranslateRevision++;
        return changed;
    }

    /** Online translation, off with the translation line it fills: nobody would see the result. */
    static int onlineMode() {
        return sTrans ? sOnlineTranslateMode : TR_MODE_OFF;
    }

    private static LyricTranslator.Config translationConfig() {
        return new LyricTranslator.Config(sTranslateProvider, sTranslateEndpoint, sTranslateApiKey,
                sTranslateSourceLang, sTranslateTargetLang, onlineMode());
    }

    interface AheadTranslationCallback {
        void onReady(List<LyricLine> lines, boolean translated);
    }

    /** Finishes a queue result off-screen with the user's current translation settings. */
    static void translateAhead(final String trackKey, final List<LyricLine> lines,
                               final NextLyrics.Context context,
                               final AheadTranslationCallback callback) {
        if (!NextLyrics.isCurrent(context)) return;
        final LyricTranslator.Config cfg = translationConfig();
        final int revision = sTranslateRevision;
        if (lines == null || lines.isEmpty() || !cfg.enabled()) {
            callback.onReady(lines, false);
            return;
        }
        TranslationProvider.translator(cfg.provider).translate(trackKey, new ArrayList<>(lines), cfg,
                new LyricTranslator.Callback() {
                    @Override public boolean isCurrent() {
                        return NextLyrics.isCurrent(context) && revision == sTranslateRevision
                                && cfg.sameSettings(translationConfig());
                    }

                    @Override public void onTranslated(String ignored, List<LyricLine> merged,
                                                        boolean fromCache) {
                        callback.onReady(merged == null || merged.isEmpty() ? lines : merged, true);
                    }

                    @Override public void onFailed(String why) {
                        callback.onReady(lines, false);
                    }
                });
    }

    static void translationConfigChanged() {
        NextLyrics.configurationChanged();
        if (sDemo || sKey.isEmpty()) return;
        Cached nativeLyrics = CACHE.get(sKey);
        if (nativeLyrics == null) {
            if (sController != null) lookup(sKey, sController, true);
            return;
        }
        setLines(nativeLyrics.lines, "translation settings changed");
        translateAsync(sKey, nativeLyrics.lines, sGen);
    }

    private static void translateAsync(final String key, final List<LyricLine> lines,
                                       final int generation) {
        if (lines == null || lines.isEmpty()) return;
        final LyricTranslator.Config cfg = translationConfig();
        if (!cfg.enabled()) return;
        final int revision = sTranslateRevision;
        final List<LyricLine> displayedBase = sLines;
        final List<LyricLine> base = new ArrayList<>(lines);
        final String readyPkg = sReadyPkg;
        final String readyMediaId = sReadyMediaId;
        final int readySource = sSource;
        final NextLyrics.Context readyContext = NextLyrics.context();
        TranslationProvider.translator(cfg.provider).translate(key, base, cfg,
                new LyricTranslator.Callback() {
                    @Override
                    public boolean isCurrent() {
                        return revision == sTranslateRevision && generation == sGen
                                && key.equals(sKey) && sLines == displayedBase
                                && !sDemo && cfg.sameSettings(translationConfig());
                    }

                    @Override
                    public void onTranslated(String cacheKey, final List<LyricLine> merged,
                                             boolean fromCache) {
                        if (merged == null || merged.isEmpty()) return;
                        Main.main().post(new Runnable() {
                            @Override
                            public void run() {
                                if (generation != sGen || !key.equals(sKey) || sDemo
                                        || revision != sTranslateRevision
                                        || sLines != displayedBase
                                        || !cfg.sameSettings(translationConfig())) return;
                                setLines(merged, fromCache ? "cached + online translation"
                                        : "online translation");
                                NextLyrics.persistReady(readyPkg, readyMediaId,
                                        titleOf(sController), artistOf(sController), merged,
                                        readySource, true, readyContext);
                            }
                        });
                    }

                    @Override
                    public void onFailed(String why) {
                        Xp.log(TAG + "online translation failed: " + why);
                    }
                });
    }

    static int below() {
        return (sTrans ? BELOW_TRANS : 0) | (sRoma ? BELOW_ROMA : 0);
    }
    /** Where the lines settle in their column: left, centre or right, as the settings offer. */
    static final int ALIGN_LEFT = 0, ALIGN_CENTER = 1, ALIGN_RIGHT = 2;
    /**
     * The alignment pref: one of the three constants above.
     *
     * Unlike the switches this cannot be drawn around once changed - the alignment is baked into
     * every StaticLayout - so LyricView lays the lines out again when this differs from what the
     * layout in use was built with (see its builtAlign). Left is what the lyrics did before the
     * setting existed, and what a state file written before it loads as.
     */
    static volatile int sAlign = ALIGN_LEFT;
    /** Immutable snapshot: the UI, renderer and state loader all use the same validated values. */
    static volatile LyricStyle sStyle = LyricStyle.DEFAULT;

    /**
     * Applies one alignment pref, validated here rather than at the callers: a state file and an
     * adb broadcast are both untrusted, and no screen could have set a fourth value.
     */
    static boolean setAlign(int mode) {
        int next = mode <= ALIGN_LEFT ? ALIGN_LEFT : Math.min(mode, ALIGN_RIGHT);
        if (next == sAlign) return false;
        sAlign = next;
        LyricView view = sView;
        if (view != null) view.kick();
        return true;
    }

    static boolean setStyle(String key, float value) {
        LyricStyle next = sStyle.with(key, value);
        if (next == sStyle) return false;
        sStyle = next;
        LyricView view = sView;
        if (view != null) view.kick();
        return true;
    }

    static boolean setDepthBlur(int percent) {
        int next = LyricDepthBlur.clamp(percent);
        if (next == sDepthBlur) return false;
        sDepthBlur = next;
        LyricView view = sView;
        if (view != null) view.kick();
        // Redraw the frozen lyric frame without refreshing the wallpaper dim or clock scene.
        if (sStill) drawStill();
        return true;
    }

    static boolean setAliveFx(int mode) {
        int next = AliveLyricsEffects.clampMode(mode);
        if (next == sAliveFx) return false;
        sAliveFx = next;
        AliveExtension.refresh(Main.sAppCtx);
        // Metaphor changes the view's home (glass wrapper vs plain layer), so re-attach it.
        if (sView != null) refresh();
        if (sStill) {
            cancelStillWake();
            scheduleStillWake();
        }
        return true;
    }

    static boolean setTranslateMode(int mode) {
        int m = mode <= TR_MODE_OFF ? TR_MODE_OFF : mode;
        if (m == TR_MODE_TRANSLATION_ONLY) m = TR_MODE_ORIGINAL_AND_TRANSLATION;
        if (m > TR_MODE_ORIGINAL_AND_TRANSLATION) m = TR_MODE_ORIGINAL_AND_TRANSLATION;
        if (sOnlineTranslateMode == m) return false;
        sOnlineTranslateMode = m;
        return true;
    }

    /** A lookup is in the air; the blur is held rather than dropped while it is. */
    private static boolean sLoading;
    /**
     * Which route the lines on screen came from, as a LyricSource.SRC_ constant.
     *
     * Kept so the session can win later: anything short of the session's own lyric is provisional
     * and is replaced if one turns up, because a provider module writes it seconds after the
     * track starts and the key cannot see the difference.
     */
    private static int sSource = LyricSource.SRC_NONE;
    /**
     * What the wallpaper process was last told about the blur, and when that answer was made.
     * 0 = nothing decided yet, which is what makes the first one always go.
     *
     * Volatile because every cover push reads it off the push thread: a track change carries the
     * answer with it, which is what settles a switch the other process missed.
     *
     * The answer and its time are one long - bit 0 the answer, bit 1 the darker lyric frosting,
     * the rest the uptime it was decided at - because they are read as a pair by a push that is
     * built on another thread. As two fields a decision landing between the reads would send one
     * answer with another's time, and the time is what the wallpaper process uses to drop an
     * answer older than the one in hand.
     */
    private static volatile long sBlurSent;

    /**
     * How long the lyrics hold back to let the background blur transition settle.
     * Measured on device: wallpaper FastPlayer reload takes ~150ms-250ms (total ~266ms from broadcast),
     * and TransitionDrawable / crossfade takes ~300ms-370ms.
     */
    private static final long BLUR_ENTER_DELAY_MS = 280L;
    private static final long BLUR_ENTER_MIN_MS = 96L;
    private static volatile long sLocalFrostAt;
    static void videoFrostReady() {
        if (!Main.sVideoWallpaper || !blurWanted()) return;
        sLocalFrostAt = SystemClock.uptimeMillis();
        scheduleBlurKick(BLUR_ENTER_MIN_MS);
    }

    private static volatile long sBlurStartedAt;
    private static volatile long sTrackChangedAt;
    private static volatile boolean sBlurVideoReloaded;

    private static final Runnable BLUR_KICK = new Runnable() {
        @Override
        public void run() {
            LyricView v = sView;
            if (v != null) v.kick();
            if (Main.sVideoWallpaper && !blurSettled()) {
                long remaining=BLUR_ENTER_DELAY_MS-(SystemClock.uptimeMillis()-Math.max(sBlurStartedAt,sTrackChangedAt));
                if (remaining>0 && remaining<=BLUR_ENTER_DELAY_MS) scheduleBlurKick(remaining+16L);
            }
        }
    };

    private static void scheduleBlurKick(long delayMs) {
        Main.main().removeCallbacks(BLUR_KICK);
        Main.main().postDelayed(BLUR_KICK, Math.max(16L, delayMs));
    }

    static void onVideoReload() {
        sBlurVideoReloaded = true;
        if (Main.sVideoWallpaper && blurWanted()) scheduleBlurKick(Math.max(16L, BLUR_ENTER_MIN_MS - (SystemClock.uptimeMillis()-Math.max(sBlurStartedAt,sTrackChangedAt))));
        LyricView v = sView;
        if (v != null) v.kick();
    }

    /**
     * The wallpaper process has started the still cover's frosting that the blur turning on
     * asked for (WallpaperProbe.tellBlurShown); [seq] is the decision it answers.
     */
    static void onBlurShown(long seq) {
        if (seq < sBlurOnSeq) return;
        sBlurShown = true;
        LyricView v = sView;
        if (v != null) v.kick();
    }

    /** The decision that last turned the blur on, and whether the wallpaper has shown it. */
    private static volatile long sBlurOnSeq;
    private static volatile boolean sBlurShown = true;

    /**
     * The longest the lyrics wait for a still cover's frosting: frosting it (~150ms, measured
     * 2026-10-06), then the cover's own fade still running (up to 370ms entering), then a frame
     * or two. Past it they come in without, as before.
     */
    private static final long STILL_BLUR_WAIT_MS = 1200L;

    static boolean blurSettled() {
        if (!blurWanted()) return true;
        long now = SystemClock.uptimeMillis();
        if (!Main.sVideoWallpaper) {
            // A still cover frosts on the composer and then waits out the fade in the air, so
            // lyrics that arrived after the cover came in 0.3-0.9s ahead of their blur (#57).
            // Held only when the blur is turning on: through a track change it stays on, and
            // holding there made the band blink out on every song.
            long e = now - sBlurStartedAt;
            return sBlurShown || sBlurStartedAt <= 0L || e < 0 || e >= STILL_BLUR_WAIT_MS;
        }
        long ready = sLocalFrostAt;
        android.widget.ImageView layer = Main.sCover;
        android.graphics.Bitmap blurred = Main.sCoverBlurBitmap;
        if (ready > 0 && ready >= Math.max(sBlurStartedAt,sTrackChangedAt)
                && now-ready >= BLUR_ENTER_MIN_MS && Main.sVideoCoverBlurred
                && blurred != null && !blurred.isRecycled() && layer != null
                && layer.isShown() && layer.getAlpha() >= .35f
                && CoverPush.sOwedSwap == null && !CoverPush.sCoverFadeWaiting) return true;
        long blurElapsed = now - sBlurStartedAt;
        if (sBlurStartedAt > 0L && blurElapsed >= 0 && blurElapsed < BLUR_ENTER_DELAY_MS) {
            return sBlurVideoReloaded && blurElapsed >= BLUR_ENTER_MIN_MS;
        }
        long trackElapsed = now - sTrackChangedAt;
        if (sTrackChangedAt > 0L && trackElapsed >= 0 && trackElapsed < BLUR_ENTER_DELAY_MS) {
            return sBlurVideoReloaded && trackElapsed >= BLUR_ENTER_MIN_MS;
        }
        return true;
    }

    /**
     * Attached and only waiting out the video window's reload (blurSettled). The lyrics are
     * coming, so for anything that lays itself out around them - the card's thumbnail - they
     * are already up: answered by wantsShown() alone, the thumbnail went out and the title
     * slid to the middle on every entry, then both came back when the band did.
     */
    static boolean heldForBlur() {
        return wantsAttached() && !blurSettled();
    }

    /** Whether the cover should be frosted right now, for a push to carry over. */
    static boolean blurWanted() {
        return (sBlurSent & 1L) != 0L;
    }

    /**
     * Puts this process's answer, and when it was made, on a cover push.
     *
     * The push is built on the worker while the answer is decided on the main thread, so the
     * answer a push reads can be one a tap has already replaced - and the push, being the slow
     * half, arrives after the switch that replaced it. Without the time on it the wallpaper
     * process has no way to tell which of the two is the newer answer and takes the last one to
     * arrive: the cover comes in sharp under its lyrics and stays that way for the song, because
     * both sides believe they agree. See WallpaperProbe.takeBlurDecision.
     */
    static void putBlurOn(Intent out) {
        long state = sBlurSent;      // one read: the answer and its time travel together
        out.putExtra("lyricblur", (state & 1L) != 0L);
        out.putExtra("blurdim", (state & 2L) != 0L);
        out.putExtra("blurseq", state >>> 2);
    }

    /** Writes an answer down, timed on the clock both processes share, and answers with it. */
    private static long setBlurSent(boolean on, boolean dim) {
        sBlurSent = SystemClock.uptimeMillis() << 2 | (dim ? 2L : 0L) | (on ? 1L : 0L);
        return sBlurSent;
    }

    private static boolean sDemo;
    private static long sDemoT0;

    private static View sCard;
    private static long sCardLookAt;

    /**
     * A session has carried its own lyric at some point since SystemUI started.
     *
     * The settings page asks, to tell "a provider module is installed" apart from "a provider
     * module is working". Those are different: LyricInfo is an LSPosed module, and one that is
     * installed but not enabled, or enabled without the player in its scope, writes nothing at
     * all while still being present in the package list. Only having read a real lyric off a
     * session proves the whole chain.
     */
    static boolean sSawSessionLyric;

    /** Lines plus the route they came by - a cache hit has to answer both. */
    private static final class Cached {
        final List<LyricLine> lines;
        final int source;

        Cached(List<LyricLine> lines, int source) {
            this.lines = lines;
            this.source = source;
        }
    }

    /** Songs recently shown, so skipping back and forth does not go to the network each time. */
    private static final Map<String, Cached> CACHE =
            new LinkedHashMap<String, Cached>(16, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, Cached> e) {
                    return size() > 12;
                }
            };


    // ------------------------------------------------------------------ for the view

    static int version() {
        return sVersion;
    }

    static List<LyricLine> lines() {
        return sLines;
    }

    /** Rebuild current readings and invalidate stale prefetch results after local settings change. */
    static void localRomanizationChanged() {
        LocalRomanizer.invalidateReadings(sLines);
        NextLyrics.configurationChanged();
        setLines(sLines, "local transliteration settings changed");
    }

    /** An optional reading dictionary has finished downloading in SystemUI's storage. */
    static void localRomanizationReady() {
        if (!sOnDeviceTransliteration || sLines == null || sLines.isEmpty()) return;
        localRomanizationChanged();
    }

    /**
     * Whether the lyrics are wanted at all: the switch says so, and no tap has taken them away.
     * A demo asks for them itself, whatever the switch says.
     */
    private static boolean wanted() {
        return sEnabled && !sTapHidden || sDemo;
    }

    /**
     * Whether this track has lyrics to show - the lyric page is only the page while it does, and
     * a track without (a Douyin or Bilibili video, a song no source has) keeps the cover. It was
     * the page whenever the switch was on, and in card mode that hid the square over nothing.
     *
     * Through a lookup the last answer stands, the same hold the cover's blur has: a song with
     * lyrics followed by one still being looked up keeps the lyric page rather than flashing the
     * cover up for the length of the lookup, and a song without keeps the cover.
     *
     * The cache counts as well as the lines on screen: a two-finger tap that hides the lyrics
     * drops the lines, and the song still has them to bring back.
     */
    static boolean hasLyrics() {
        return hasCurrentLyrics() || (sLoading && sHadLyrics);
    }

    /** A button must not inherit the previous song's availability while a lookup is pending. */
    static boolean hasCurrentLyrics() {
        return sDemo || !sLines.isEmpty() || CACHE.containsKey(sKey);
    }

    /**
     * Content that can occupy the lyric page.  The BPM companion deliberately only joins this
     * once lookup has settled with no rows, so a normal song never briefly opens its companion
     * while its lyrics are still loading.
     */
    static boolean hasDisplayContent() {
        return hasLyrics() || hasBpmCompanion() || bpmSearchingLyrics();
    }

    /** Whether the last settled answer - not one still loading - had lines. See hasLyrics(). */
    private static boolean sHadLyrics;

    /** Temporary split presentation; it never writes the user's lyric/cover page choice. */
    static boolean foldedArtwork() {
        return FlipArtworkPolicy.showLyrics(CoverCardLayer.halfFolded(), Main.coverModeOn(),
                Main.screenOnCached(), sEnabled, sNotificationCompact) && hasLyrics();
    }

    static LyricStyle displayStyle() {
        LyricStyle style = Main.sHyperGradient ? sStyle.hyper() : sStyle;
        return foldedArtwork() ? style.folded() : style;
    }

    static void foldedArtworkChanged() {
        if (foldedArtwork() && sLines.isEmpty()) {
            Cached hit = CACHE.get(sKey);
            if (hit != null && !hit.lines.isEmpty()) {
                sSource = hit.source;
                setLines(hit.lines, "half-fold lyrics restored from cache");
                translateAsync(sKey, hit.lines, sGen);
            }
        }
        Main.refreshMediaCardForMorph();
        refresh();
    }

    /** Whether the view belongs in the keyguard right now. */
    static boolean wantsAttached() {
        return !Main.aodClockArtworkCompact() && !Main.aodArtworkExpanded() && !sNotificationCompact
                && Main.coverModeOn()
                && (foldedArtwork() && hasLyrics()
                    || !sPlayerChosen && wanted() && hasDisplayContent()
                    // Lyrics switched away but the cover not up: the companion, not an empty page.
                    || sEnabled && hasBpmCompanion() && !sPlayerChosen
                        && compactWithoutLyricsOnEntry()
                    // An explicit face-button choice opens the BPM companion independently of
                    // the player's compact-artwork preference.
                    || sEnabled && sBpmCompanionChosen
                        && (hasBpmCompanion() || bpmSearchingLyrics()));
    }

    /** The lyrics themselves are on screen, not the companion in their place. */
    static boolean lyricsShowing() {
        return wantsWindow() && !sLines.isEmpty();
    }

    /** The companion keeps the native clock and fits itself into the remaining room. */
    static boolean companionPage() {
        return wantsAttached() && (hasBpmCompanion() || bpmSearchingLyrics());
    }

    /** The extension's companion renderer, or null when it is not loaded. */
    static AliveCompanion companion() {
        return AliveExtension.companion(Main.appContext(), Main.density());
    }

    /** Whether the extension has the companion on and allows the current player. */
    static boolean companionAllowed() {
        AliveCompanion c = companion();
        return c != null && c.enabled()
                && c.allowsPlayer(sController == null ? null : sController.getPackageName());
    }

    /** The chibi companion takes the interlude dots' place, for the players it is on for. */
    static boolean companionInterludes() {
        return companionAllowed();
    }

    static boolean bpmCompanionAvailable() {
        return companionAllowed() && !sKey.isEmpty() && sLines.isEmpty()
                && !hiddenLyrics();
    }

    static boolean hasBpmCompanion() {
        return bpmCompanionAvailable() && !sBpmCompanionOff;
    }

    static boolean bpmSearchingLyrics() {
        return hasBpmCompanion() && sLoading;
    }

    static boolean bpmCompanionShown() {
        return hasBpmCompanion() && wantsAttached();
    }
    /** Hidden by the user, the rows are dropped but the song has them: not a song without lyrics. */
    private static boolean hiddenLyrics() {
        Cached hit = CACHE.get(sKey);
        return hit != null && !hit.lines.isEmpty();
    }
    // The beat accessors stay quiet when the capture is only there for an extension's style.
    static long bpmLowBounceAt() { return companionInterludes() ? BpmEstimator.lowBounceAt() : 0L; }
    static float bpmLowBounceStrength() { return companionInterludes() ? BpmEstimator.lowBounceStrength() : 0f; }
    static long bpmBeatAt() { return companionInterludes() ? BpmEstimator.beatAt() : 0L; }
    static long bpmBeatCount() { return companionInterludes() ? BpmEstimator.beatCount() : 0L; }
    static int bpmStableBpm() { return BpmEstimator.bpm(); }
    static int bpmPresentationSeed() {
        return sKey == null ? 0 : sKey.hashCode() & Integer.MAX_VALUE;
    }
    /** Whether a raw screen tap lands on the companion drawn on the companion page. */
    static boolean companionPageHit(float x, float y) {
        LyricView v = sView;
        return v != null && companionPage() && v.isShown() && v.companionFaceHit(x, y);
    }
    private static void requestBpm(final String key, MediaController controller) {
        BpmEstimator.stop();
        sBpm = 0;
    }

    static boolean companionAnimating() {
        return BpmCompanionPolicy.capture(hasBpmCompanion() && !bpmSearchingLyrics(),
                wantsShown(), sView != null && sView.isAttachedToWindow(),
                Main.screenOnCached(), !lockScreenGone(), playing(), still())
                && BpmEstimator.capturing();
    }

    /** Reconcile capture when the page, lock screen, display, track or playback changes. */
    static void syncBpmCapture() {
        boolean metaphor = AliveLyricsEffects.metaphor(sAliveFx);
        boolean interlude = !metaphor && companionInterludes() && sView != null && sView.dotsLive();
        // Only beat-reactive pages need the tighter spectrum cadence.
        BpmEstimator.setHighRate(lyricsShowing() || companionPage() || interlude);
        // Lyrics and the animated cover backdrop react to the same beats as the kaomoji, and only
        // where the beat companion is on: listening to the output all the time costs battery.
        // Metaphor's ink is now transparent over the cover backdrop, so the flow/beats are live
        // for it too; it still never uses the kaomoji face (interlude stays false).
        // An extension's own styles (above Metaphor) pick their look from the music.
        boolean styled = sAliveFx > AliveLyricsEffects.METAPHOR && BpmCompanionPolicy.capture(
                lyricsShowing(), wantsShown(), sView != null && sView.isAttachedToWindow(),
                Main.screenOnCached(), !lockScreenGone(), playing(), still());
        boolean capture = styled || companionInterludes() && (BpmCompanionPolicy.capture(
                hasBpmCompanion() && !bpmSearchingLyrics() || interlude || lyricsShowing(),
                wantsShown(), sView != null && sView.isAttachedToWindow(),
                Main.screenOnCached(), !lockScreenGone(), playing(), still())
                || Main.coverModeOn() && !CoverBackdrop.hidden()
                    && sKey != null && !sKey.isEmpty()
                    && Main.screenOnCached() && Main.keyguardLocked()
                    && ClockCollapse.phase() != ClockCollapse.Phase.AOD
                    && !lockScreenGone() && playing() && !still());
        if (!capture) {
            BpmEstimator.stop();
            return;
        }
        if (BpmEstimator.runningFor(sKey)) return;
        final String key = sKey;
        BpmEstimator.start(key, publishedBpm(sController), bpm -> {
            if (!key.equals(sKey)) return;
            sBpm = bpm;
            refresh();
        });
        BpmEstimator.onPlaybackState(sState);
    }

    /**
     * Some players expose a catalog tempo in metadata extras. It is preferable to a mix-level
     * estimate because FFT accents can represent a half-time drop or a double-time subdivision.
     * Unknown metadata is deliberately ignored; the estimator remains the fallback.
     */
    private static int publishedBpm(MediaController controller) {
        android.media.MediaMetadata metadata = Main.sessionMetadata(controller);
        if (metadata == null) return 0;
        android.os.Bundle extras = controller == null ? null : controller.getExtras();
        String[] keys = {
                "android.media.metadata.BPM",
                "com.google.android.music.metainfo.BPM",
                "bpm",
                "tempo"
        };
        for (String key : keys) {
            int direct = metadataBpm(metadata, key);
            if (direct >= 40 && direct <= 220) return direct;
            int bpm = metadataBpm(extras, key);
            if (bpm >= 40 && bpm <= 220) return bpm;
        }
        return 0;
    }

    private static int metadataBpm(android.media.MediaMetadata metadata, String key) {
        if (!metadata.containsKey(key)) return 0;
        long integer = metadata.getLong(key);
        if (integer != 0L) return (int) integer;
        String text = metadata.getString(key);
        if (text == null) return 0;
        try {
            return Math.round(Float.parseFloat(text.trim()));
        } catch (NumberFormatException ignored) {
            return 0;
        }
    }

    private static int metadataBpm(android.os.Bundle extras, String key) {
        if (extras == null || !extras.containsKey(key)) return 0;
        Object value = extras.get(key);
        if (value instanceof Number) return Math.round(((Number) value).floatValue());
        if (value instanceof CharSequence) {
            try {
                return Math.round(Float.parseFloat(value.toString().trim()));
            } catch (NumberFormatException ignored) {
                return 0;
            }
        }
        return 0;
    }

    /** Re-check the companion after its settings changed in the extension. */
    static void refreshCompanion() {
        AliveExtension.invalidateCompanion();
        AliveCompanion c = companion();
        if (c == null || !c.enabled()) {
            BpmEstimator.clearCache();
            sBpm = 0;
            refresh();
            return;
        }
        requestBpm(sKey, sController);
        refresh();
    }

    /** The native media player keeps its thumbnail without opening an empty lyric view. */
    static boolean compactWithoutLyrics() {
        return Main.coverModeOn() && compactWithoutLyricsOnEntry();
    }

    static boolean compactWithoutLyricsOnEntry() {
        if (Main.aodClockArtworkCompact()) return true;
        // With the BPM companion available the lyricless page is the companion over the cover,
        // not the compact player: a compact preference left by the previous lyric track must
        // not collapse the cover on the handoff.
        return !Main.aodArtworkExpanded()
                && (sNotificationCompact || sPlayerChosen
                    || !hasBpmCompanion()
                        && sArtworkPage.compactWithoutLyrics(sEnabled, hasLyrics()));
    }

    /**
     * The media player pulled up out of the pill: the player alone over the cover's blurred
     * artwork, not the big cover and not the lyrics. Until the artwork is tapped open or the
     * cover is left; the next tap on the pill opens the cover as before.
     */
    private static boolean sPlayerChosen;
    private static boolean sBpmCompanionChosen;
    /** The face toggled this lyricless companion off for now. */
    private static boolean sBpmCompanionOff;

    static void setPlayerChosen(boolean chosen) {
        sPlayerChosen = chosen;
        LockIslands.syncPlayer();
        if (chosen) sBpmCompanionChosen = false;
    }

    static boolean playerChosen() {
        return sPlayerChosen;
    }

    static boolean bpmCompanionChosen() {
        return sBpmCompanionChosen;
    }

    static void clearBpmCompanionChoice() {
        sBpmCompanionChosen = false;
        sBpmCompanionOff = false;
    }

    /** The player alone by the user's choice: picked, or the lyricless cover folded away. */
    static boolean playerPage() {
        return sPlayerChosen || !hasBpmCompanion()
                && sArtworkPage.compactWithoutLyrics(sEnabled, hasLyrics());
    }

    /**
     * The big cover tapped on a song whose lyrics are hidden: the player alone over the blurred
     * artwork, a long press on its thumbnail there to show them, rather than out of the cover
     * altogether.
     */
    static void choosePlayer() {
        sPlayerChosen = true;
        LockIslands.syncPlayer();
        Main.refreshMediaCardForMorph();
        refresh();
    }

    // Notification expansion is temporary and never changes the chosen artwork page.
    private static boolean sNotificationCompact;

    static boolean notificationCompact() {
        return sNotificationCompact;
    }

    static void setNotificationCompact(boolean compact) {
        sNotificationCompact = compact;
    }

    /**
     * A list of more than one notification is open over the lock screen: a long one ran over
     * the lines, which showed between its cards (CoolApk B7, 2026-11-19). Only the lines fade
     * (LyricView.showTarget); in wantsShown() it took the card's thumbnail with them.
     */
    private static boolean sUnderList;

    static boolean underList() {
        return sUnderList;
    }

    static void setUnderList(boolean under) {
        if (sUnderList == under) return;
        sUnderList = under;
        refresh();
    }

    /** The user's page choice, before temporary notification or AOD overrides. */
    static boolean userWantsCompactArtwork() {
        if (SplitLyrics.split()) return false;
        // The player alone is a choice too: without it a notification that came in grew the
        // square back in the doze, and only on the sleeps that had one.
        return wanted() && hasLyrics()
                || !hasBpmCompanion() && sArtworkPage.compactWithoutLyrics(sEnabled, hasLyrics())
                || sPlayerChosen;
    }

    static boolean wantsCompactArtwork() {
        // Side lyrics keep the big cover up beside them (SplitLyrics).
        if (SplitLyrics.split()) return false;
        // The BPM companion overlays whichever artwork page is already chosen. It must not
        // turn a full cover into compact artwork merely by being selected.
        if (!hasLyrics() && (hasBpmCompanion() || bpmSearchingLyrics())) {
            return !foldedArtwork() && compactWithoutLyrics();
        }
        return !foldedArtwork() && (wantsAttached() || compactWithoutLyrics());
    }

    static void setArtworkCompact(boolean compact) {
        if (!sEnabled || hasLyrics()) return;
        if (compact) {
            // Closing the cover with the clock tap also closes an open kaomoji page.
            sBpmCompanionChosen = false;
            sArtworkPage.preferCompact();
        } else sArtworkPage.preferCover();
        // Artwork taps and two-finger toggles must select the same companion page.
        sTapHidden = !compact;
        // Retarget the thumbnail immediately instead of waiting for an unrelated redraw.
        Main.refreshMediaCardForMorph();
        refresh();
    }

    /**
     * Whether the lyric page should be *drawn* right now: the cover's answer, and the lock screen
     * actually being the thing in front.
     *
     * The second half is new with the window. The view used to be a child of the keyguard, so it
     * went away with it for free; a window of its own does not, and cover mode outlives the lock
     * screen (the media card is the switch, and the card is still there in the unlocked shade).
     * Without this the lyrics hang over the desktop after an unlock (user, 2026-09-29).
     *
     * Drawing only - NOT the window's lifetime, which is wantsAttached()'s. Detaching on an
     * unlock was the first try and cost the page until the next track change: the window came down
     * and cover mode had not exited, so nothing ever called attach() again on the way back to the
     * lock screen (user, 2026-09-29). Left up and empty instead, the view's own tick is still
     * running when the lock screen returns, and it brings the lines back by itself.
     */
    static boolean wantsWindow() {
        if (!wantsAttached()) return false;
        // In the keyguard's own layer the lock screen going takes the view with it, as it always
        // did; only the window needs telling.
        if (!sHdr) return true;
        return !lockScreenGone();
    }

    /**
     * The lock screen has gone, or has said it is going: the keyguard reads unlocked, or one of
     * the leaving hooks fired within the last LEAVING_MAX_MS. This is what the window's page is
     * cut on (LyricView.step's `gone`) - both halves, because the hook fires while the keyguard
     * still reads locked, and that stretch is exactly the residue the cut is for.
     */
    static boolean lockScreenGone() {
        if (!Main.keyguardLocked()) {
            // The keyguard's own answer has caught up: whatever "leaving" was for is spent.
            sLeaving = false;
            return true;
        }
        if (sLeaving && SystemClock.uptimeMillis() - sLeavingAt > LEAVING_MAX_MS) {
            // Told the lock screen was leaving, and it did not: a false alarm must not keep the
            // page out for the rest of the session.
            sLeaving = false;
        }
        return sLeaving;
    }

    /**
     * The lock screen is leaving, as told by whoever sees it start (Main hooks the keyguard
     * service's exit animation and MIUI's own injector, and names which in the probe).
     *
     * Deliberately not the KeyguardManager reading: at the start of the OEM's exit animation that
     * answer can still be "locked" for a few hundred ms - the animation is the dismissal - and the
     * page has to go *with* the lock screen rather than after it. This is also why the page is
     * cut rather than faded here (LyricView.step's `gone`): there is no lock screen left to fade
     * against, only the desktop behind it.
     */
    static void lockScreenLeaving(String by) {
        BpmEstimator.stop();
        sLeavingBy = by;
        sLeavingAt = SystemClock.uptimeMillis();
        sLastLeave = by + "@" + sLeavingAt;
        sLeaving = true;
    }

    /** When and by which door the lock screen last left, for the probe. Survives the clear. */
    static String lastLeave() {
        return sLastLeave.isEmpty() ? "none" : sLastLeave;
    }

    private static volatile String sLastLeave = "";

    /**
     * A light heartbeat while the page is up.
     *
     * It asks the keyguard question - cached for 150ms, so this is not a binder call every time -
     * and wakes the view the moment the answer changes what the page should do. Without it the
     * page only finds out on its next frame, and an idle page has none: it waits for the tick, up
     * to 500ms. That gap is exactly the "一瞬间的残留" an unlock left over the desktop (user,
     * 2026-09-29): the trace in `op lyricstate` caught the cut landing on a frame where the
     * keyguard already read unlocked, and `lastLeave=` says whether one of the leaving hooks saw
     * the lock screen go before the keyguard did.
     */
    private static final long WATCH_MS = 120L;
    /** The same beat in a doze, where it does nothing but keep the beat. See WATCH. */
    private static final long WATCH_AOD_MS = 1000L;
    private static final Runnable WATCH = new Runnable() {
        @Override
        public void run() {
            LyricView v = sView;
            if (v == null) return;
            // A doze (or a screen that is off) asks nothing and wakes nothing: an unlock cannot
            // happen without a wake, the wake path re-reads the keyguard anyway, and eight wakeups
            // a second under a display that is trying to sit still is exactly what the AOD's own
            // 1Hz discipline is there to avoid (see aod-still-mode-lyrics). The beat stays because
            // the page is still up in there - the lyrics are shown in the held AOD.
            boolean doze = !Main.screenOnCached() || inHeldAod();
            if (!doze && v.pageWanted() != wantsWindow()) v.kick();
            // Unlocked and lit: the page is out and there is nothing left to watch for until the
            // lock screen comes back, which is a screen off (resumeWatch) or an attach. Beating on
            // here would be two binder calls every other beat for as long as music plays with
            // the phone in use - cover mode outlives the unlock.
            if (!doze && !Main.keyguardLocked()) return;
            Main.main().postDelayed(this, doze ? WATCH_AOD_MS : WATCH_MS);
        }
    };

    /** (Re)starts the heartbeat - only the window needs one; see WATCH. */
    private static void watch() {
        Main.main().removeCallbacks(WATCH);
        if (sHdr && LyricWindow.active()) Main.main().postDelayed(WATCH, WATCH_MS);
    }

    /** The screen went off or on: the lock screen may be back, so the heartbeat is too. */
    static void resumeWatch() {
        if (sView != null) watch();
    }

    /**
     * Which of the doorways into "the lock screen is going" armed, for the probe: `+tag` armed,
     * `!tag` did not. Which one fires on an unlock is a question only the phone answers, and the
     * answer is the difference between a working signal and a hook that quietly is not there.
     */
    static void armed(String tag) {
        sHooks = sHooks.isEmpty() ? tag : sHooks + " " + tag;
    }

    static String hooks() {
        return sHooks.isEmpty() ? "none" : sHooks;
    }

    private static volatile String sHooks = "";

    /** For the probe: who said so, or `-`. */
    static String leavingWhy() {
        return sLeaving ? "leave" + sLeavingBy : "-";
    }

    /**
     * How long "the lock screen is leaving" is believed without the keyguard agreeing. Short: it
     * only has to outlive the walk from the hook to the page, and a signal that fired on something
     * else has to give the page back quickly rather than keep it out until the next unlock.
     */
    private static final long LEAVING_MAX_MS = 800L;
    private static volatile boolean sLeaving;
    private static volatile long sLeavingAt;
    private static volatile String sLeavingBy = "?";

    /**
     * Where the lyrics grow out of on their next arrival: the music's island, as the entry from
     * it began - ColorOS's capsule-to-immersive entry (see LyricView.startPop). Screen pixels,
     * and the uptime it was taken at: an arrival later than POP_ORIGIN_MS is not this entry's.
     */
    private static volatile float sPopX = Float.NaN, sPopY = Float.NaN;
    private static volatile long sPopAt;
    private static final long POP_ORIGIN_MS = 1500L;

    /** An entry from the mini player: centre is the island's on screen, or null if not up. */
    static void notePopOrigin(float[] centre) {
        if (centre == null) {
            sPopAt = 0L;
            return;
        }
        sPopX = centre[0];
        sPopY = centre[1];
        sPopAt = SystemClock.uptimeMillis();
    }

    /** The origin, once: out[0..1] on screen. False when there is none or it is stale. */
    static boolean takePopOrigin(float[] out) {
        long at = sPopAt;
        sPopAt = 0L;
        if (at == 0L || SystemClock.uptimeMillis() - at > POP_ORIGIN_MS) return false;
        out[0] = sPopX;
        out[1] = sPopY;
        return true;
    }

    /** The other way: where the island will be as the cover goes back into it. */
    private static volatile float sPopToX = Float.NaN, sPopToY = Float.NaN;
    private static volatile long sPopToAt;

    /** An exit into the mini player: centre is the island's home on screen, or null. */
    static void notePopTarget(float[] centre) {
        if (centre == null) {
            sPopToAt = 0L;
            return;
        }
        sPopToX = centre[0];
        sPopToY = centre[1];
        sPopToAt = SystemClock.uptimeMillis();
    }

    static boolean takePopTarget(float[] out) {
        long at = sPopToAt;
        sPopToAt = 0L;
        if (at == 0L || SystemClock.uptimeMillis() - at > POP_ORIGIN_MS) return false;
        out[0] = sPopToX;
        out[1] = sPopToY;
        return true;
    }

    /** The lyric page a tap into cover mode will land on. */
    static boolean willAttachOnEntry() {
        return hasDisplayContent()
                && CoverMorphRoute.lyricsAfterEntry(sEnabled, sTapHidden, sDemo);
    }

    static boolean willAttachAfterTapToggle() {
        return hasDisplayContent()
                && CoverMorphRoute.lyricsAfterToggle(sEnabled, sTapHidden, sDemo);
    }

    /**
     * Whether it should be visible: attached, lit, and the clock settled small.
     *
     * Through ENTER as well, wake or toggle alike: they come up with the clock rather than after
     * it (user, 2026-09-16 - waiting for the landing made them turn up late). An early version
     * held them back because a recording (02:23) had them arriving on top of the full-size clock;
     * that was the band being stale, and it is measured from the clock's live ink every frame
     * now, so through the flight they follow it down instead.
     */
    static boolean wantsShown() {
        if (!wantsWindow()) return false;
        // Hold the band back until the cover's blur transition has settled, so it does not
        // land over an artwork that is still sharpening. blurSettled() answers true when there
        // is no blur pending, so the held-AOD path below still shows through untouched.
        if (!blurSettled()) return false;
        ClockCollapse.Phase p = ClockCollapse.phase();
        if (p == ClockCollapse.Phase.ON || p == ClockCollapse.Phase.ENTER) {
            return Main.screenOnCached();
        }
        return inHeldAod();
    }

    /**
     * The full-screen always-on display that kept cover mode's clock - the lock screen, dimmed.
     *
     * The lyrics belong to it for the same reason the clock does: it is this lock screen being
     * shown, not the OEM's own doze, and both the clock's ink and the media card are still laid
     * out for the lyrics to sit between. Only that one doze: with the clock handed back to the
     * OEM there is nothing measured to sit under, and `inkBottomOnScreen()` says NaN.
     *
     * No switch of its own. The one that decides this is "keep the small clock in the full-screen
     * AOD", which is what makes the doze this lock screen; where that is on, carrying the lyrics
     * through is what the lock screen was showing.
     */
    static boolean inHeldAod() {
        return ClockCollapse.aodHeld() && !Main.screenOnCached();
    }

    /**
     * The media card, looked up again only when the one we hold has left the window.
     *
     * "Left the window" now includes "is not being shown": the card can be up in the tree and
     * hidden for a whole song - see cardTopOnScreen() - and a card nobody can see is a card whose
     * position nothing should be measured from, so the lookup is retried rather than held. What
     * comes back is still whatever the tree holds, shown or not: describe() reports whether the
     * card is up, and answering "none" there would lose the difference between "hidden" and
     * "not there at all".
     *
     * The lookup is findLockScreenView rather than findSysuiView for the same reason: the id is
     * declared by the media card and by both media island layouts, and the first match in the
     * tree is only the card while no island copy is up.
     */
    static View card() {
        View c = sCard;
        if (c != null && c.isShown() && c.isAttachedToWindow()) return c;
        long now = SystemClock.uptimeMillis();
        if (now - sCardLookAt < 500L) return c;
        sCardLookAt = now;
        sCard = Main.findLockScreenView("mi_media_controls");
        return sCard;
    }

    /** The band stops above the card the lock screen is showing, read off it this frame. */
    private static final int BAND_LIVE = 0;
    /** ... at the same edge off the last card rectangle on record. */
    private static final int BAND_RECORDED = 1;
    /** ... off the card fraction LockPreview.kt carries for a phone nothing was measured on. */
    private static final int BAND_DEFAULT = 2;
    /**
     * The card's own share of the screen - the same fraction the app's preview falls back to
     * (LockPreview.kt's SAMPLE_CARD_T), so that a phone which has never had a card measured puts
     * the module's band and the app's preview in the same place.
     */
    private static final float CARD_TOP_FRACTION = 1700f / 2608f;
    /** Which of the three answered last; -1 until one has. */
    private static volatile int sBandSrc = -1;

    /**
     * Where the band's lower edge sits on screen, in pixels: the media card's own top edge.
     *
     * All three routes answer that same edge, and the sameness is the point. The band is the room
     * between the clock and the card and the block is centred in it, so an answer that moves by a
     * card's height moves the lyrics by half of one. The other two routes used to answer the
     * card's BOTTOM, deliberately: with no card drawn the band took the whole block the card would
     * have filled. That was for HyperLight's music capsule, which hooks
     * MiuiMediaHeaderView.setVisibility and rewrites the OEM's VISIBLE into GONE (measured
     * 2026-09-21) - and the lyrics used to give up entirely there, the band being unmeasurable.
     *
     * It cost a card's height every time the route changed, and a wake is exactly when the route
     * changes. Measured off a screen recording of the wake, 2026-09-28 (30fps, 880x1920 of a
     * 2608-tall screen): the block held still to within 12px for the whole recording except for
     * one step up of 230px of recording, three frames long, about a second after the screen came
     * on - and 230px of recording is 278px on the screen, which is 557/2, the half card that only
     * a route changing by a whole one can cost. The live card is what is missing for that first
     * second (see card()); which fallback answered instead is what `op lyricstate`'s bandSrc
     * names on the next wake. Reported as "the lyrics hide behind the media card, then jump up".
     *
     * The module has its own lock screen island now and no longer reserves the block for a card
     * that somebody else hid - where the card is taken away the lyrics keep the place they have
     * when it is up, which is also what makes the block hold still across every card appearance
     * and disappearance. So the fallbacks answer the top as well, and a route change can only
     * ever be the few pixels between a live reading and a recorded one.
     *
     * The recorded rectangle lags - the card is not sampled while it is hidden or dozing, and
     * onLockTap's notes record a reading of 1360 against a card actually at 1700 - so the route is
     * logged and reported rather than passed off as a measurement.
     *
     * Nothing on record at all leaves the fraction the app's preview uses, which is that same
     * edge: a phone that has never measured a card does not move when the first one arrives.
     */
    static float bandBottomOnScreen() {
        View c = card();
        int y = Integer.MIN_VALUE;
        if (c != null && c.isShown() && c.isAttachedToWindow()) {
            int[] loc = new int[2];
            c.getLocationOnScreen(loc);
            y = loc[1];
            // Below the clock, like the card. Anything higher is the shade's copy or an island,
            // and neither is what the band is measured against.
            if (loc[1] >= Main.screenHeight() / 3) {
                if (sBandSrc != BAND_LIVE && sBandSrc != -1) noteBandMiss("back live y=" + y);
                setBandSource(BAND_LIVE);
                return loc[1];
            }
        }
        // Only at the moment the live route is lost, so a card hidden for a whole song costs one
        // entry rather than one a frame.
        if (sBandSrc == BAND_LIVE) noteBandMiss(missReason(c, y));
        float recorded = Main.sampledCardTop();
        if (!Float.isNaN(recorded)) {
            setBandSource(BAND_RECORDED);
            return recorded;
        }
        setBandSource(BAND_DEFAULT);
        return Main.screenHeight() * CARD_TOP_FRACTION;
    }

    /**
     * PROBE: the last few times the band lost the live card, and why - no view, a hidden one (and
     * which ancestor hides it), no height, or one found above the clock - with the phase and the
     * screen at that moment. For `op lyricstate`'s bandMiss=; this phone keeps no log.
     */
    private static final String[] sBandMiss = new String[8];
    private static int sBandMissN;

    private static void noteBandMiss(String what) {
        int n = ++sBandMissN;
        sBandMiss[(n - 1) % sBandMiss.length] = "#" + n + "@"
                + (SystemClock.uptimeMillis() / 100) / 10f + "s " + ClockCollapse.phase()
                + (Main.screenOnCached() ? " lit " : " dark ") + what;
    }

    private static String missReason(View c, int y) {
        if (c == null) return "no view";
        String id = " view@" + Integer.toHexString(System.identityHashCode(c))
                + " h=" + c.getHeight();
        if (!c.isAttachedToWindow()) return "detached" + id;
        if (!c.isShown()) {
            String by = c.getVisibility() != View.VISIBLE ? "itself" : "?";
            for (android.view.ViewParent p = c.getParent(); p instanceof View; p = p.getParent()) {
                View v = (View) p;
                if (v.getVisibility() != View.VISIBLE) {
                    by = Main.idOf(v) + "=" + v.getVisibility();
                    break;
                }
            }
            return "hidden by " + by + id;
        }
        return "above the clock y=" + y + id;
    }

    private static String bandMisses() {
        StringBuilder sb = new StringBuilder();
        int n = sBandMissN, len = sBandMiss.length;
        for (int i = Math.max(0, n - len); i < n; i++) sb.append(" | ").append(sBandMiss[i % len]);
        return sb.toString();
    }

    /** Which route answered bandBottomOnScreen(), as something readable in a broadcast result. */
    static String bandSource() {
        switch (sBandSrc) {
            case BAND_LIVE:
                return "live";
            case BAND_RECORDED:
                return "recorded";
            case BAND_DEFAULT:
                return "default";
            default:
                return "?";
        }
    }

    /**
     * Written once a frame from the band, so it only speaks when the answer changes: a card that
     * stays hidden for the whole song would otherwise log its line with every pre-draw.
     */
    private static void setBandSource(int src) {
        if (src == sBandSrc) return;
        sBandSrc = src;
        Xp.log(TAG + "band anchored to the " + bandSource() + " card position");
    }

    /** The line around the current playback position, for the settings preview. */
    static LyricLine previewLine() {
        List<LyricLine> lines = sLines;
        if (lines == null || lines.isEmpty()) return null;
        int pos = positionMs();
        LyricLine current = null;
        for (LyricLine line : lines) {
            if (line.start <= pos) current = line;
            else break;
        }
        return current != null ? current : lines.get(0);
    }

    /** Where the singing is, extrapolated from the last position the session reported. */
    static int positionMs() {
        if (sDemo) {
            long t = SystemClock.uptimeMillis() - sDemoT0;
            return t < 0 ? 0 : (int) t;
        }
        PlaybackState s = sState;
        if (s == null) return 0;
        long pos = s.getPosition();
        if (s.getState() == PlaybackState.STATE_PLAYING) {
            long dt = SystemClock.elapsedRealtime() - s.getLastPositionUpdateTime();
            if (dt > 0) pos += (long) (dt * s.getPlaybackSpeed());
        }
        return pos < 0 ? 0 : (int) Math.min(pos, Integer.MAX_VALUE);
    }

    /** The title of the track the lyric belongs to, for an extension to match its own against. */
    static String activeTitle() {
        MediaController controller = sController;
        if (sDemo || controller == null) return "";
        try {
            android.media.MediaMetadata md = Main.sessionMetadata(controller);
            String t = md == null ? null : md.getString(android.media.MediaMetadata.METADATA_KEY_TITLE);
            return t == null ? "" : t;
        } catch (Throwable t) {
            return "";
        }
    }

    static String activePlayerPackage() {
        if (sDemo) return "";
        MediaController controller = sController;
        if (controller == null) return "";
        String pkg = controller.getPackageName();
        return pkg == null ? "" : pkg;
    }

    /** The track's length from the session's metadata; 0 when it gives none. */
    static long durationMs() {
        MediaController controller = sController;
        if (controller == null) return 0L;
        try {
            android.media.MediaMetadata md = Main.sessionMetadata(controller);
            return md == null ? 0L : Math.max(0L, md.getLong(android.media.MediaMetadata.METADATA_KEY_DURATION));
        } catch (Throwable t) {
            return 0L;
        }
    }

    /** A track is up, playing or paused. */
    static boolean loaded() {
        PlaybackState s = sState;
        return s != null && (s.getState() == PlaybackState.STATE_PLAYING || s.getState() == PlaybackState.STATE_PAUSED);
    }

    static boolean playing() {
        if (sDemo) return true;
        PlaybackState s = sState;
        return s != null && s.getState() == PlaybackState.STATE_PLAYING;
    }

    /** Waiting on the network mid-song: not a pause, and no reason to let the screen go. */
    private static boolean buffering() {
        PlaybackState s = sState;
        return s != null && s.getState() == PlaybackState.STATE_BUFFERING;
    }

    // ------------------------------------------------------------------ from Main

    /** The card is showing a track. Same key as last time is a no-op. */
    static void onTrack(String key, MediaController c) {
        key = lyricKey(key, c);
        sController = c;
        sReadyPkg = c == null || c.getPackageName() == null ? "" : c.getPackageName();
        sReadyMediaId = mediaIdOf(c);
        readState(true);
        if (sDemo) {
            if (verbose) Xp.log(TAG + "demo is held, not looking " + key + " up");
            return;
        }
        if (key.equals(sKey)) {
            // Same song - but not necessarily the same evidence. A provider module (LyricInfo
            // and the ColorOS ones write the whole lyric to the session; the player itself may
            // too) cannot publish a lyric until it knows what is playing, so it writes one into
            // a session that already exists. None of the fields this key is built from change
            // when it does, which is the point of the key - so without this, the lyric a module
            // just went and fetched would sit on the session unread for the whole song, and
            // whatever we settled for in the first second would stand.
            //
            // The question is "is the session carrying a payload this song has not been read
            // against", not "did we settle for something worse than the session's own". The
            // second one cannot be asked of the case it most needs to catch: a payload read
            // during the track change belongs to the song before it as often as not, and once
            // one of those has been recorded as the session's own lyric, a gate that only fires
            // when the source is something else can never replace it. Asking after the payload
            // instead both fires for that and cannot loop, because each payload is tried once.
            rereadIfNewPayload(key, c);
            return;
        }
        String lastKey = sKey;
        boolean hadLyrics = hasCurrentLyrics() || sHadLyrics;
        sKey = key;
        sLoading = sEnabled && !key.isEmpty();
        sArtworkPage.onTrackChanged(wantsAttached(), key.isEmpty());
        // Leaving a lyric track, the page preference it left compact must not turn the next
        // lyricless song into the player page: the BPM companion opens over the cover instead.
        if (hadLyrics) sArtworkPage.preferCover();
        requestBpm(key, c);
        long lastChange = sTrackAt;
        sTrackChangedAt = SystemClock.uptimeMillis();
        sTrackAt = sTrackChangedAt;
        Main.main().removeCallbacks(SETTLED_LOOKUP);
        unpark();
        sBlurVideoReloaded = false;
        if (sEnabled && !key.isEmpty()) scheduleBlurKick(BLUR_ENTER_DELAY_MS + 16L);
        // A different song: the budget above is per track, and so is the payload it was spent on.
        sInfoSeen = null;
        sInfoTries = 0;
        // The previous song's route says nothing about this one, and leaving it set would let a
        // track that follows a session-lyric track skip the upgrade check entirely.
        sSource = LyricSource.SRC_NONE;
        // Set before the lines are emptied, so the blur is held across the lookup instead of
        // being dropped by the empty set and put back when the answer lands.
        //
        // A cached answer counts as a lookup too, short as it is. Excluding it meant the empty
        // set below sent the blur off and the cache hit one line later sent it straight back on
        // - two messages, in the middle of the track change's crossfade, which is exactly when
        // the wallpaper process holds a switch back to wait for the fade. Those two could then
        // land in the wrong order and leave the cover sharp.
        setLines(Collections.<LyricLine>emptyList(), "track changed");
        if (!sEnabled || key.isEmpty()) return;
        NextLyrics.Lyrics ahead = NextLyrics.take(c);
        if (ahead != null) {
            settlePrefetched(key, ahead);
            return;
        }
        final String awaitedKey = key;
        final int waitingGen = sGen + 1;
        if (NextLyrics.await(c, new NextLyrics.LyricsCallback() {
            @Override public void onReady(final NextLyrics.Lyrics result) {
                Main.main().post(new Runnable() {
                    @Override public void run() {
                        if (waitingGen != sGen || !awaitedKey.equals(sKey) || sDemo) return;
                        if (result != null && !result.lines.isEmpty()) {
                            settlePrefetched(awaitedKey, result);
                        } else {
                            // A future queue miss has no duration or session payload behind it.
                            // Resolve the now-live track once before recording any real miss.
                            sInfoSeen = LyricSource.infoFor(c);
                            lookup(awaitedKey, c, false);
                        }
                    }
                });
            }
        })) {
            sGen = waitingGen;
            Main.main().postDelayed(LOOKUP_WATCHDOG, LOOKUP_TIMEOUT_MS);
            return;
        }
        Cached hit = CACHE.get(key);
        if (hit != null) {
            sSource = hit.source;
            sLoading = false;
            setLines(hit.lines, "cached");
            refresh();
            translateAsync(key, hit.lines, sGen);
            NextLyrics.onLyricsFinal();
            return;
        }
        // A SystemUI restart empties CACHE; the disk copy saves the network. Never over the
        // session's own lyric, or a file player's local one, which outrank any stored copy.
        final int restoreGen = sGen + 1;
        if (!LyricSource.usable(LyricSource.infoFor(c))
                && NextLyrics.restoreCurrent(c, new NextLyrics.LyricsCallback() {
            @Override public void onReady(final NextLyrics.Lyrics result) {
                if (restoreGen != sGen || !awaitedKey.equals(sKey) || sDemo) return;
                // Settings changed during the read: settlePrefetched would drop it, so look up.
                if (result != null && !result.lines.isEmpty() && NextLyrics.isCurrent(result.context)
                        // A stored online copy would stand in for the file's own lyric.
                        && (result.source == LyricSource.SRC_LOCAL || LyricSource.streaming(pkgOf(awaitedKey)))) {
                    settlePrefetched(awaitedKey, result);
                    return;
                }
                sInfoSeen = LyricSource.infoFor(c);
                if (sInfoSeen == null
                        && ((lastChange > 0L && sTrackAt - lastChange < BURST_MS)
                        || staleDuration(lastKey, awaitedKey))) {
                    Main.main().postDelayed(SETTLED_LOOKUP, SETTLE_MS);
                    return;
                }
                lookup(awaitedKey, c, false);
            }
        })) {
            sGen = restoreGen;
            Main.main().postDelayed(LOOKUP_WATCHDOG, LOOKUP_TIMEOUT_MS);
            return;
        }
        // What the lookup about to start will read the session as, so a payload that turns up
        // after it - the provider module's real one - can be told apart from this one.
        sInfoSeen = LyricSource.infoFor(c);
        // The wait is for the network's sake. A lyric the session already carries for this song
        // costs nothing to read and is the best answer there is, so it is read at once: waited
        // for, QQ's own lyric came up SETTLE_MS late on every track (2026-10-06, 1.2s a track).
        if (sInfoSeen == null
                && ((lastChange > 0L && sTrackAt - lastChange < BURST_MS) || staleDuration(lastKey, key))) {
            Main.main().postDelayed(SETTLED_LOOKUP, SETTLE_MS);
            return;
        }
        lookup(key, c, false);
    }

    /**
     * A track change hard on the heels of another waits for the session to stop moving.
     *
     * QQ 音乐 publishes a new track several times over in its first second - measured
     * 2026-10-06, the durations 60000, 168000 and 237720 for one song, the artist going back and
     * forth between "Simyee陈芯怡" and "爱意侵占计划 (粤语版)-Simyee陈芯怡" - and every one was a
     * key of its own. Each started a lookup, each answer was thrown away as "arrived after the
     * track changed", and the one that counted started last, against the network the others
     * were still holding. A change on its own still looks up at once; one inside a burst waits
     * until nothing has moved for SETTLE_MS, and looks the settled key up once.
     */
    private static final long BURST_MS = 1500L;
    private static final long SETTLE_MS = 250L;

    /**
     * A new song carrying the old one's duration: QQ 音乐 publishes the next track's name a
     * half second before its duration (measured 2026-10-06: 反着爱一场 came in as 237226ms, the
     * song before it, then 173225ms). Looked up at once, the right song scored 60 against the
     * stale duration and was turned down. Waited for instead, like a burst; a song that really
     * is as long as the last one loses SETTLE_MS.
     */
    private static boolean staleDuration(String lastKey, String key) {
        if (lastKey == null || lastKey.isEmpty() || !pkgOf(lastKey).equals(pkgOf(key))) return false;
        String a = lastKey.substring(lastKey.lastIndexOf('|') + 1);
        String b = key.substring(key.lastIndexOf('|') + 1);
        return !a.isEmpty() && !"0".equals(a) && a.equals(b) && a.matches("[0-9]+");
    }

    private static final Runnable SETTLED_LOOKUP = new Runnable() {
        @Override
        public void run() {
            String key = sKey;
            MediaController c = sController;
            if (!sEnabled || sDemo || key.isEmpty()) return;
            Cached hit = CACHE.get(key);
            if (hit != null) {
                sSource = hit.source;
                sLoading = false;
                setLines(hit.lines, "cached");
                refresh();
                translateAsync(key, hit.lines, sGen);
                NextLyrics.onLyricsFinal();
                return;
            }
            sInfoSeen = LyricSource.infoFor(c);
            lookup(key, c, false);
        }
    };

    /**
     * Re-reads `key` when the session carries a payload it has not been read against. See the
     * same-song half of onTrack().
     *
     * Asked from two places: the same-song track update, and the end of every lookup. The second
     * is for a payload that lands while a lookup is running - which at a track change is the usual
     * case, not a rare one: our own Apple hook writes the lyric half a second after the track
     * changes, and the lookup takes one to three. The track update that brings it is turned away
     * because a lookup is in flight, and nothing else asks again until the card is rebuilt. When
     * the network had the song that cost only the better copy; when it did not, the song played
     * with no lyrics until a relock (user, 2026-09-30; log 07:52:01, payload at +0.5s, lookup
     * done at +2s, read only at the next entry at +5s).
     */
    private static void rereadIfNewPayload(String key, MediaController c) {
        // Parked is loading only in name: nothing is running, it is waiting for exactly this.
        // A lookup still running with nothing on screen is no reason to wait either: it is on
        // the network by now, and the session's own lyric outranks anything it can find. Turned
        // away, Apple's lyric - on the session 0.55s after the track change - waited out ten
        // seconds of catalogues that had nothing (2026-10-06, Here's to Never Growing Up).
        if (!sEnabled || key.isEmpty() || sDemo) return;
        if (sLoading && sParked == null && !sLines.isEmpty()) return;
        if (sParked != null && sParked.rereading) return;
        String info = LyricSource.infoFor(c);
        if (info == null || info.equals(sInfoSeen) || !LyricSource.usable(info)
                || sInfoTries >= MAX_INFO_TRIES) {
            return;
        }
        sInfoSeen = info;
        sInfoTries++;
        Xp.log(TAG + "the session is carrying a lyric " + key
                + " has not been read against; re-reading (" + sInfoTries + ")");
        CACHE.remove(key);
        // The lines already up are NOT cleared. A re-read is looking for something
        // better than what is on screen, and the first version emptied the view before
        // it knew whether there was any: a re-read that came back with nothing left the
        // song with no lyrics at all for the rest of its play. lookup() keeps them. With
        // none up it is the track's own lookup again, the running one superseded by it.
        lookup(key, c, !sLines.isEmpty());
        if (sParked != null) sParked.rereading = true;
    }

    /** How many times one song may be re-read because the session published something new. */
    private static final int MAX_INFO_TRIES = 3;
    private static final long LOOKUP_TIMEOUT_MS = 25000L;
    /** The payload the lookup for sKey was started against, so the next one can be recognised. */
    private static String sInfoSeen;
    /** How much of MAX_INFO_TRIES this song has spent. */
    private static int sInfoTries;

    /**
     * Starts the lookup for `key` and puts whatever it finds on screen.
     *
     * `keepCurrent` is the whole difference between the two callers. A track change has already
     * emptied the view, so anything found is an improvement on nothing and an empty answer costs
     * nothing to apply. A re-read is looking for something better than what is already up, and
     * an empty answer there must not be applied at all - the lines on screen are the best that
     * has been found for this song and there is nothing to replace them with.
     */
    private static void lookup(final String want, MediaController c, final boolean keepCurrent) {
        final int gen = ++sGen;
        sLoading = true;
        Main.main().removeCallbacks(LOOKUP_WATCHDOG);
        Main.main().postDelayed(LOOKUP_WATCHDOG, LOOKUP_TIMEOUT_MS);
        LyricSource.load(c, new LyricSource.Callback() {
            @Override
            public void onLines(List<LyricLine> lines, String why, int source) {
                if (gen != sGen || !want.equals(sKey) || sDemo) {
                    Xp.log(TAG + "lyrics for " + want + " arrived after the track changed");
                    return;
                }
                Main.main().removeCallbacks(LOOKUP_WATCHDOG);
                Parked parked = sParked;
                if (parked != null && parked.rereading) {
                    // The re-read the parked answer was waiting for. Whatever it found goes up in
                    // one change; if it found nothing, the parked answer does.
                    unpark();
                    if (lines.isEmpty()) {
                        Xp.log(TAG + "the session's lyric read as nothing (" + why
                                + "); putting up the parked answer");
                        settle(want, parked.lines, parked.why, parked.source);
                        return;
                    }
                    settle(want, lines, why, source);
                    return;
                }
                if (lines.isEmpty() && keepCurrent) {
                    sLoading = false;
                    Xp.log(TAG + "the re-read found nothing (" + why + "); keeping the "
                            + sLines.size() + " lines already up");
                    // Not setLines: the lines have not changed. The blur still has to be told,
                    // because sLoading was what was holding it across the lookup.
                    refresh();
                    rereadIfNewPayload(want, sController);
                    return;
                }
                if (!keepCurrent && source != LyricSource.SRC_LYRIC_INFO
                        && pkgOf(want).equals(sSessionPkg)) {
                    long left = sTrackAt + SESSION_WAIT_MS - SystemClock.uptimeMillis();
                    if (left > 0L) {
                        park(want, lines, why, source, left);
                        // It may be on the session already, having landed during the lookup.
                        rereadIfNewPayload(want, sController);
                        return;
                    }
                }
                settle(want, lines, why, source);
            }

            @Override public void onFinished(boolean empty) {
                if (gen != sGen || !want.equals(sKey) || sDemo) return;
                NextLyrics.onLyricsFinal();
            }
        });
    }

    /** Puts a lookup's answer up: the one place lines found for `want` reach the screen. */
    private static void settle(String want, List<LyricLine> lines, String why, int source) {
        // Loading UniDic touches a sizeable dictionary. Keep it off SystemUI's main thread and
        // do not briefly show the provider's character-spaced roma before the local reading wins.
        if (LocalRomanizer.needsApply(lines)) {
            final int generation = sGen;
            final List<LyricLine> pending = lines;
            NextLyrics.romanizeAsync(pending, new Runnable() {
                @Override public void run() {
                    if (generation == sGen && want.equals(sKey) && !sDemo) {
                        settle(want, pending, why, source);
                    }
                }
            });
            return;
        }
        Main.main().removeCallbacks(LOOKUP_WATCHDOG);
        sSource = source;
        // What the LAST lookup found, not what any lookup ever found.
        //
        // It has to fall as well as rise. Written once and kept, it said "a provider
        // module is working" for as long as the file lasted - so disabling the module
        // and restarting left the settings page still convinced, and the advice that
        // should have appeared never did.
        //
        // SRC_NONE is deliberately not an answer either way: finding nothing can mean
        // the network was down or the song simply has no lyrics anywhere, neither of
        // which says anything about the provider.
        //
        // Nor is SRC_LOCAL, for the opposite reason. The file's own lyric outranks the
        // session's, so a song that has one never reports what the session was carrying
        // - the module may have been working perfectly and simply not been needed.
        // Neither answer is available, so the last real one stands.
        if (source != LyricSource.SRC_NONE && source != LyricSource.SRC_LOCAL) {
            boolean fromSession = source == LyricSource.SRC_LYRIC_INFO;
            if (fromSession != sSawSessionLyric) {
                sSawSessionLyric = fromSession;
                Main.saveState();
            }
        }
        if (source == LyricSource.SRC_LYRIC_INFO) sSessionPkg = pkgOf(want);
        if (!lines.isEmpty()) {
            CACHE.put(want, new Cached(lines, source));
            persistReady(lines, source, false);
        }
        sLoading = false;
        setLines(lines, why);
        refresh();
        translateAsync(want, lines, sGen);
        // A payload that turned up while this was looking. See rereadIfNewPayload().
        rereadIfNewPayload(want, sController);
    }

    /** Applies a complete queue result without starting a second provider or translation request. */
    private static void settlePrefetched(String want, NextLyrics.Lyrics ahead) {
        if (!NextLyrics.isCurrent(ahead.context)) return;
        Main.main().removeCallbacks(LOOKUP_WATCHDOG);
        sSource = ahead.source;
        CACHE.put(want, new Cached(QueuedLyricCache.withoutOnline(ahead.lines), ahead.source));
        NextLyrics.persistReady(sReadyPkg, sReadyMediaId, titleOf(sController),
                artistOf(sController), ahead.lines,
                ahead.source, ahead.translated, ahead.context);
        sLoading = false;
        setLines(ahead.lines, ahead.translated ? "prefetched + online translation"
                : "prefetched lyrics");
        refresh();
        NextLyrics.onLyricsFinal();
        if (!ahead.translated) translateAsync(want, CACHE.get(want).lines, sGen);

        rereadIfNewPayload(want, sController);
    }

    /**
     * A network lookup is allowed to outlive its result, but never the cover transition.
     * Individual providers have their own budgets; this is the final guard for a worker or
     * callback that gets stuck outside those budgets.
     */
    private static final Runnable LOOKUP_WATCHDOG = new Runnable() {
        @Override
        public void run() {
            if (!sLoading || sKey.isEmpty() || sDemo) return;
            sLoading = false;
            Xp.log(TAG + "lyric lookup watchdog released the cover after "
                    + LOOKUP_TIMEOUT_MS + "ms");
            refresh();
        }
    };

    /*
     * Waiting for the session's lyric instead of swapping to it.
     *
     * A player whose lyric comes through its own session publishes it a little after the track
     * changes - our Apple hook half a second later (measured 0.5-0.65s, 2026-09-30) - and a .lrc
     * beside the file answers in 50ms. Put up at once, the .lrc was on screen for half a second
     * and then replaced by the session's copy: other lines, other breaks, word timings where
     * there were none, which reads as the lyrics jumping. So when this player's last song came
     * from its session, an answer from anywhere else is held until the session's arrives, or
     * until SESSION_WAIT_MS after the track change, whichever is first. The page is held the way
     * any lookup holds it (sLoading), so there is no cover in between.
     *
     * A wait that runs out says the player stopped publishing - a song Apple has no lyric for,
     * the hook broken by an update - and the next song does not wait, until a session answer is
     * seen again.
     */

    /** The player whose last settled answer came from its session: its next one is expected. */
    private static String sSessionPkg;
    private static final long SESSION_WAIT_MS = 1200L;
    /** When sKey became the track; sTrackChangedAt is the blur's and is zeroed with it. */
    private static long sTrackAt;

    private static final class Parked {
        final String key;
        final List<LyricLine> lines;
        final String why;
        final int source;
        /** The session's payload is being read; its answer decides, not the timer. */
        boolean rereading;

        Parked(String key, List<LyricLine> lines, String why, int source) {
            this.key = key;
            this.lines = lines;
            this.why = why;
            this.source = source;
        }
    }

    private static Parked sParked;

    private static final Runnable RELEASE_PARKED = new Runnable() {
        @Override
        public void run() {
            Parked p = sParked;
            if (p == null || p.rereading) return;
            unpark();
            if (!p.key.equals(sKey) || sDemo) return;
            Xp.log(TAG + "no session lyric within " + SESSION_WAIT_MS + "ms; putting up "
                    + p.why + ", and not waiting for " + sSessionPkg + " again");
            sSessionPkg = null;
            settle(p.key, p.lines, p.why, p.source);
        }
    };

    private static void park(String key, List<LyricLine> lines, String why, int source,
                             long left) {
        sParked = new Parked(key, lines, why, source);
        Main.main().removeCallbacks(RELEASE_PARKED);
        Main.main().postDelayed(RELEASE_PARKED, left);
        Xp.log(TAG + "holding " + why + " up to " + left + "ms for the session's lyric");
    }

    private static void unpark() {
        sParked = null;
        Main.main().removeCallbacks(RELEASE_PARKED);
    }

    /** The player a key names: every key, the card's and lyricKey's alike, starts with it. */
    private static String pkgOf(String key) {
        int bar = key.indexOf('|');
        return bar < 0 ? key : key.substring(0, bar);
    }

    private static String mediaIdOf(MediaController controller) {
        if (controller == null) return "";
        try {
            android.media.MediaMetadata metadata = Main.sessionMetadata(controller);
            String id = metadata == null ? null
                    : metadata.getString(android.media.MediaMetadata.METADATA_KEY_MEDIA_ID);
            return id == null ? "" : id;
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static void persistReady(List<LyricLine> lines, int source, boolean translated) {
        NextLyrics.persistReady(sReadyPkg, sReadyMediaId, titleOf(sController),
                artistOf(sController), lines, source,
                translated, NextLyrics.context());
    }

    /** The session's title, which a stored lyric is checked against. See QueuedLyricCache. */
    private static String titleOf(MediaController controller) {
        android.media.MediaMetadata metadata = Main.sessionMetadata(controller);
        return metadata == null ? null
                : metadata.getString(android.media.MediaMetadata.METADATA_KEY_TITLE);
    }

    private static String artistOf(MediaController controller) {
        android.media.MediaMetadata metadata = Main.sessionMetadata(controller);
        return metadata == null ? null
                : metadata.getString(android.media.MediaMetadata.METADATA_KEY_ARTIST);
    }

    /**
     * Which song the lyrics belong to - deliberately without the title.
     *
     * Salt Player writes the line being sung INTO the title (for car and status bar lyrics) and
     * moves "artist - title" into the artist field. Keyed on the title, every line of every song
     * was a new track: the lines were thrown away and parsed again a line at a time, which on
     * screen was the lyrics blinking out and back (state log 2026-09-16 02:42). Artist, album
     * and duration hold still across a song under either convention.
     *
     * Except on 汽水 and QQ, which spell the artist two ways in one song - the singer, then
     * "歌名 — 歌手" or "歌名-歌手" while a line is in the title - so the artist is its singer here
     * (TrackName.singer). Read as published, that switch emptied the lyrics mid-song (#56).
     */
    private static String lyricKey(String cardKey, MediaController c) {
        String fallback = cardKey == null ? "" : cardKey;
        if (c == null || fallback.isEmpty()) return fallback;
        try {
            android.media.MediaMetadata md = Main.sessionMetadata(c);
            if (md == null) return fallback;
            String album = md.getString(android.media.MediaMetadata.METADATA_KEY_ALBUM);
            String artist = TrackName.singer(c.getPackageName(),
                    md.getString(android.media.MediaMetadata.METADATA_KEY_ARTIST), album);
            long dur = md.getLong(android.media.MediaMetadata.METADATA_KEY_DURATION);
            if (artist == null && album == null && dur <= 0) return fallback;
            return c.getPackageName() + "|" + artist + "|" + album + "|" + dur;
        } catch (Throwable t) {
            return fallback;
        }
    }

    static void onPlaybackState(PlaybackState s) {
        sState = s;
        sStateReadAt = SystemClock.uptimeMillis();
        syncBpmCapture();
        BpmEstimator.onPlaybackState(s);
        LyricView v = sView;
        if (v != null) v.kick();
    }

    /**
     * Cover mode came on. Puts the view in the keyguard's foreground layer if the switch is on,
     * and, with the HDR highlight on, brings up the overlay window that draws just the glow (see
     * {@link LyricWindow}). Flipping the switch refreshes `lyrichdr` and lands here.
     */
    static void attach() {
        updateBlur();
        // wantsAttached(), not wantsWindow(): the view's life is the cover's, and whether the
        // lines are drawn is also the lock screen's. See wantsWindow().
        if (!wantsAttached()) return;
        final View anchor = Main.sContainer;
        if (anchor == null) return;
        try {
            // The lyrics always stay in the keyguard's own layer, glass and all; only the HDR
            // highlight moves into a window of its own (see LyricWindow).
            LyricView v = inLayer(anchor);
            if (v == null) return;
            sView = v;
            if (sHdr) LyricWindow.add(anchor, v);
            else LyricWindow.remove();
            v.kick();
            startTick();
            watch();
        } catch (Throwable t) {
            Xp.w(TAG + "attach failed: " + Log.getStackTraceString(t));
        }
    }

    /** The keyguard's foreground layer: where the lyrics and their glass material live. */
    private static LyricView inLayer(View anchor) {
        int id = anchor.getResources().getIdentifier(
                "keyguard_foreground_layer", "id", "com.android.systemui");
        View layer = id == 0 ? null : anchor.getRootView().findViewById(id);
        if (!(layer instanceof ViewGroup)) {
            Xp.log(TAG + "keyguard_foreground_layer not found");
            return null;
        }
        if (sView != null && sView.getContext() != anchor.getContext()) {
            LyricWindow.remove();
            if (sView.getParent() instanceof ViewGroup) {
                ((ViewGroup) sView.getParent()).removeView(sView);
            }
            sView = null;
        }
        if (sView == null) {
            sView = new LyricView(anchor.getContext());
        }
        LyricView v = sView;
        // Resolve any alive mode restored before the extension was installed or loaded.
        AliveExtension.refresh(Main.sAppCtx);
        boolean metaphor = AliveLyricsEffects.metaphor(LockLyrics.sAliveFx);
        boolean glass = Main.sHyperGradient && !metaphor;
        ViewGroup home;
        boolean wear;
        if (metaphor) {
            // The full-screen ink page sits behind the clock and the card, like the square cover.
            ViewGroup bg = CoverPush.coverLayer();
            home = bg != null ? bg : (ViewGroup) layer;
            wear = false;
        } else if (glass) {
            home = LyricGlass.over((ViewGroup) layer);
            wear = true;
        } else {
            home = (ViewGroup) layer;
            wear = false;
        }
        if (v.getParent() != home) {
            LyricCompanionOverlay.detach(v);
            if (v.getParent() instanceof ViewGroup) ((ViewGroup) v.getParent()).removeView(v);
            home.addView(v, new ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            LyricGlass.wear(v, wear);
            Xp.log(TAG + "view attached, " + sLines.size() + " lines");
        }
        // The companion draws above the unworn sibling so the glass blend does not flatten it.
        if (glass) {
            if (v.companionOverlay() == null) LyricCompanionOverlay.attach(v, home);
        } else {
            LyricCompanionOverlay.detach(v);
        }
        return v;
    }

    /**
     * Takes a view out of whichever home it is in, and lets go of the screen if it was the one
     * holding it - the flag is the view's, so the view that replaces it has to ask again, and the
     * tick does.
     */
    private static void unhost(LyricView v) {
        BpmEstimator.stop();
        if (v == null) return;
        LyricCompanionOverlay.detach(v);
        if (sHolding) {
            sHolding = false;
            v.setKeepScreenOn(false);
        }
        // With no view the tick stops and would never let the sensor go.
        watchProximity(false);
        if (LyricWindow.active()) LyricWindow.remove();
        if (v.getParent() instanceof ViewGroup) {
            // The layer's view is kept and put back by the next attach, as it always was.
            ((ViewGroup) v.getParent()).removeView(v);
            Xp.log(TAG + "view detached");
        }
    }

    /** Called by the view itself once it has faded out with no reason to stay. */
    static void detach(LyricView v) {
        if (wantsAttached()) return;
        unhost(v);
        Main.main().removeCallbacks(TICK);
        Main.main().removeCallbacks(WATCH);
    }

    private static int sLyricsButtonState = -1;

    /** The media card was measured again; on a tablet the lyric column follows its width. */
    static void cardMoved() {
        LyricView v = sView;
        if (v != null && LyricView.tablet(v.getResources())) v.relayout();
    }

    /** The side-lyrics spring moved: the column rides it to the right half. */
    static void splitMoved() {
        LyricView v = sView;
        if (v == null) return;
        v.setTranslationX(SplitLyrics.shift(v));
        LyricCompanionOverlay overlay = v.companionOverlay();
        if (overlay != null) overlay.invalidate();
    }

    /** Anything that may change whether the view should be showing. */
    static void refresh() {
        LockIslands.syncPlayer();
        SplitLyrics.sync();
        ClockCollapse.refreshArtworkSize();
        updateBlur();
        updateHdr();
        if (wantsAttached()) attach();
        syncBpmCapture();
        LyricView v = sView;
        if (v != null) v.kick();
        // A new song or a switch in the still AOD: nothing is shown until the display is let up.
        if (sStill) drawStill();
        CoverCardLayer.refresh();
        CoverGlow.kick();
        int buttonState = (sEnabled ? 1 : 0) | (hasDisplayContent() ? 2 : 0)
                | (wantsCompactArtwork() ? 4 : 0) | (lyricsShowing() ? 8 : 0);
        if (buttonState != sLyricsButtonState) {
            sLyricsButtonState = buttonState;
            Main.refreshLyricsButton();
        }
    }

    /** The app's switch. The setting: it is written to the state file and the app reads it back. */
    static void setEnabled(boolean on, String key, MediaController c) {
        sEnabled = on;
        sArtworkPage.preferCover();
        // The switch is the master, so it takes the tap's answer with it. Switching the lyrics
        // off and on again brings them back; without this, turning them on while a previous tap
        // had hidden them would leave the lock screen on the cover with the switch saying on.
        sTapHidden = false;
        Xp.log(TAG + "lyrics " + (on ? "on" : "off"));
        show(on, key, c, "switched off");
    }

    /** Canvas hides the page while retaining this track's parsed lyrics and cache identity. */
    static void setCanvasLyricsVisible(boolean visible, String key, MediaController c) {
        if (!sEnabled) return;
        // Before anything loads: setLines() drops the rows while the page still counts as hidden.
        sTapHidden = !visible;
        if (visible) {
            sPlayerChosen = false;
            sArtworkPage.preferCompact();
        } else sArtworkPage.preferCover();
        if (visible && key != null && !key.isEmpty()) onTrack(key, c);
        if (visible && sLines.isEmpty()) {
            // An artwork tap may have cleared the rows without changing the track identity.
            Cached hit = CACHE.get(sKey);
            if (hit != null && !hit.lines.isEmpty()) {
                sSource = hit.source;
                sLoading = false;
                setLines(hit.lines, "Canvas lyrics restored from cache");
                translateAsync(sKey, hit.lines, sGen);
            }
        }
        refresh();
        Main.saveState();
    }

    /** Toggle the BPM companion on/off; the face button and the kaomoji itself both do this. */
    static void toggleBpmCompanion() {
        if (!sEnabled || !bpmCompanionAvailable()) return;
        boolean showing = bpmCompanionShown() || sBpmCompanionChosen;
        if (showing) {
            sBpmCompanionOff = true;
            sBpmCompanionChosen = false;
            // Turning the companion off leaves the full cover, unless the player page was chosen.
            if (!sPlayerChosen) sArtworkPage.preferCover();
        } else {
            sBpmCompanionOff = false;
            sBpmCompanionChosen = true;
            sPlayerChosen = false;
            sTapHidden = false;
        }
        refresh();
        Main.refreshLyricsButton();
        Main.saveState();
    }

    /** The lyrics button under the companion: look again, and the lyrics take over if found. */
    static void searchLyrics(String key, MediaController c) {
        if (sLoading) return;
        sPlayerChosen = false;
        sTapHidden = false;
        sArtworkPage.preferCompact();
        show(true, key, c, "searched from the button");
        Main.saveState();
    }

    /**
     * The lock screen's two-finger tap: the cover and the lyrics, swapped until the next one.
     * The app's switch is not touched - a tap that was not meant would otherwise read as the
     * setting turning itself off - but the page it picked is saved, see sTapHidden.
     *
     * With the switch off the tap does nothing at all rather than turning the lyrics on: that
     * would be the lock screen writing the app's setting, which is what it no longer does.
     */
    static void toggleByTap(String key, MediaController c) {
        if (!sEnabled || foldedArtwork()) return;
        sTapHidden = !sTapHidden;
        if (sTapHidden) sArtworkPage.preferCover();
        else sArtworkPage.preferCompact();
        Xp.log(TAG + "two-finger tap: lyrics " + (sTapHidden ? "hidden" : "shown"));
        show(!sTapHidden, key, c, "hidden by the two-finger tap");
        Main.saveState();
    }

    /**
     * Deterministic cover&lt;-&gt;lyrics page switch for the fixed right-hand action key bundled in
     * HyperChanger. Unlike the gesture entry points it never routes through the player-only /
     * split-lyrics / BPM-companion branches: show=true lands on the lyrics page (artwork folds to
     * the thumbnail), show=false returns to the big cover. Returns false when lyrics are disabled.
     */
    static boolean setLyricsPage(boolean show, String key, MediaController c) {
        if (!sEnabled) return false;
        if (show) {
            sPlayerChosen = false;
            sBpmCompanionChosen = false;
            sTapHidden = false;
            sArtworkPage.preferCompact();
            show(true, key, c, "fixed page button open");
        } else {
            sTapHidden = true;
            sArtworkPage.preferCover();
            show(false, key, c, "fixed page button close");
        }
        refresh();
        Main.saveState();
        return true;
    }

    /**
     * The show/hide half, shared by the switch and the tap; they differ only in whether the
     * answer is written down. Off is where the two part company in the log: the reason says
     * which of them did it and one of them is a setting.
     */
    private static void show(boolean on, String key, MediaController c, String why) {
        if (on) {
            sKey = "";
            onTrack(key, c);
        } else if (!sDemo) {
            // A tap lets a lookup still out finish: its answer in the cache is what keeps the
            // lyrics button up. Dropped, the button stayed away for the whole song (report 38).
            if (!sTapHidden || !sLoading) {
                sGen++;
                unpark();
                sLoading = false;
            }
            setLines(Collections.<LyricLine>emptyList(), why);
        }
        refresh();
    }

    /**
     * Plays a lyric file by database id on its own clock, whatever is playing - so the look can
     * be judged without a player that publishes an id, or a song the database has.
     */
    static void demo(String id, boolean apple) {
        sDemo = true;
        unpark();
        final int gen = ++sGen;
        sLoading = true;
        sKey = "demo:" + id;
        sTrackChangedAt = SystemClock.uptimeMillis();
        sBlurVideoReloaded = false;
        scheduleBlurKick(BLUR_ENTER_DELAY_MS + 16L);
        setLines(Collections.<LyricLine>emptyList(), "demo loading");
        LyricSource.loadById(id, apple, new LyricSource.Callback() {
            @Override
            public void onLines(List<LyricLine> lines, String why, int source) {
                if (gen != sGen || !sDemo) return;
                sLoading = false;
                sDemoT0 = SystemClock.uptimeMillis();
                setLines(lines, "demo " + why);
                refresh();
            }
        });
        refresh();
    }

    static void endDemo(String key, MediaController c) {
        if (!sDemo) return;
        sDemo = false;
        sKey = "";
        onTrack(key, c);
        refresh();
    }

    /**
     * The route this track's lyric came from, as the settings page names it.
     *
     * [srcName]'s words - "session", "local", "qq" and the rest - or "none" when there is no
     * lyric to speak of. A string rather than the SRC_ constant because the reader is the app in
     * another process, and it does one thing with it: puts it in a row that says where the words
     * on the lock screen came from.
     */
    static String sourceName() {
        return sLines.isEmpty() ? "none" : srcName(sSource);
    }

    /** The SRC_ constant as something readable in a broadcast result. */
    static String srcName(int source) {
        switch (source) {
            case LyricSource.SRC_LYRIC_INFO:
                return "session";
            case LyricSource.SRC_LOCAL:
                return "local";
            case LyricSource.SRC_LYRICON:
                return "lyricon";
            case LyricSource.SRC_DATABASE:
                return "amll";
            case LyricSource.SRC_NETEASE:
                return "netease";
            case LyricSource.SRC_KUGOU:
                return "kugou";
            case LyricSource.SRC_LRCLIB:
                return "lrclib";
            case LyricSource.SRC_QQ:
                return "qq";
            case LyricSource.SRC_KUWO:
                return "kuwo";
            case LyricSource.SRC_HUB:
                return "ttmlhub";
            case LyricSource.SRC_BINILYRICS:
                return "binilyrics";
            default:
                return "none";
        }
    }

    static String describe() {
        LyricView v = sView;
        View c = Main.sContainer;
        View card = card();
        return "enabled=" + sEnabled + " tap=" + (sTapHidden ? "hidden" : "shown") + " halfFold=" + foldedArtwork()
                + " demo=" + sDemo + " key=" + sKey + " lines=" + sLines.size()
                + " has=" + hasLyrics() + " loading=" + sLoading
                + " companionAllowed=" + companionAllowed()
                + " bpmCapture=" + BpmEstimator.capturing() + " bpm=" + sBpm
                + " (" + sWhy + ") src=" + srcName(sSource)
                + " compact=" + compactWithoutLyrics()
                + " sessionHasLyric=" + LyricSource.hasLyricInfo(sController)
                + " pos=" + positionMs() + " playing=" + playing()
                + " cover=" + Main.coverModeOn() + " screen=" + Main.screenOnCached()
                // What the wallpaper process was last told, and when: the other side prints the
                // answer it holds and when it was decided, so the two readings side by side say
                // whether a switch was lost on the way rather than guessing at the cover.
                + " blur=" + (blurWanted() ? "on" : "off") + "@" + (sBlurSent >>> 2)
                + " phase=" + ClockCollapse.phase()
                + " inAod=" + inHeldAod() + " held=" + ClockCollapse.aodHeld()
                + " still=" + sStill + " display=" + displayState()
                + " stillLog=[" + sStillLog + "]"
                + " cardP=" + Main.cardProgress()
                + " container=" + (c == null ? "none" : c.getAlpha() + "/shown=" + c.isShown())
                + " card=" + (card == null ? "none" : "shown=" + card.isShown())
                // Where the band's lower edge came from: live is the card's own top this frame,
                // recorded is that edge off the last card rectangle on record (what a hidden card
                // leaves behind), default is the fraction. All three are the same edge, so a card
                // that is hidden shows up here as which route placed the lyrics rather than as a
                // missing reading.
                + " bandSrc=" + bandSource()
                + " bandMiss=[" + bandMisses() + " ]"
                + " clockBottom=" + ClockCollapse.contentBottomOnScreen()
                + " ink=" + ClockCollapse.inkBottomOnScreen()
                + " shown=" + wantsShown() + " blurSettled=" + blurSettled() + " blurShown=" + sBlurShown + "@" + sBlurOnSeq
                + " blurElapsed=" + (sBlurStartedAt > 0 ? (SystemClock.uptimeMillis() - sBlurStartedAt) + "ms" : "none")
                + " tick=" + sTicking
                + " hooks=" + hooks()
                + " " + LyricWindow.describe()
                + " view={" + (v == null ? "none" : v.describe()) + "}";
    }

    /** Bounded parsed-lyric dump for diagnosing provider timing and character mapping. */
    static String dumpLines(int from, int count) {
        int start = Math.max(0, from);
        int end = Math.min(sLines.size(), start + Math.max(1, Math.min(count, 20)));
        StringBuilder out = new StringBuilder(256);
        out.append("source=").append(srcName(sSource))
                .append(" total=").append(sLines.size())
                .append(" range=").append(start).append("..").append(end).append('\n');
        for (int i = start; i < end; i++) {
            LyricLine line = sLines.get(i);
            out.append('#').append(i)
                    .append(" [").append(line.start).append(',').append(line.end).append("] ")
                    .append('{').append(line.text).append('}')
                    .append(" starts=").append(java.util.Arrays.toString(line.sylStart))
                    .append(" ends=").append(java.util.Arrays.toString(line.sylEnd))
                    .append(" chars=").append(java.util.Arrays.toString(line.charEnd));
            if (line.bg != null) {
                out.append(" bg=[")
                        .append(line.bg.start).append(',').append(line.bg.end).append("] {")
                        .append(line.bg.text).append('}')
                        .append(" starts=").append(java.util.Arrays.toString(line.bg.sylStart))
                        .append(" ends=").append(java.util.Arrays.toString(line.bg.sylEnd))
                        .append(" chars=").append(java.util.Arrays.toString(line.bg.charEnd));
            }
            out.append('\n');
        }
        return out.toString();
    }

    /**
     * The wallpaper process restarted, or may have: tell it again.
     *
     * Told again rather than forgotten: the answer is still the answer, and this only skips the
     * "already sent that" short circuit below. What it must not do is make the answer look older
     * than the last one it gave - the other side drops those - so the clock it is timed on runs
     * on from here like any other decision.
     */
    static void resendBlur() {
        updateBlur(true);
    }

    /**
     * Frosts the cover while there are lyrics on it, so they read over any artwork.
     *
     * Held through a track change's lookup rather than dropped and re-applied, which would pulse
     * the cover sharp and back on every song. Nothing is sent while cover mode is off: leaving
     * it fades the cover out whole, and the wallpaper process clears the blur with it. The
     * decision itself is written down either way, because a cover push carries it.
     */
    private static void updateBlur() {
        updateBlur(false);
    }

    /** Whether the blur is under lyric/companion content and should use the darker frosting. */
    static boolean blurDimmed() {
        boolean on = wanted() || foldedArtwork();
        return on && (!sLines.isEmpty() || (sLoading && blurWanted()))
                || sEnabled && wantsAttached() && (hasBpmCompanion() || bpmSearchingLyrics());
    }

    /** again = tell the other side even when the answer has not changed. */
    private static void updateBlur(boolean again) {
        CoverBackdrop.sync(again);
        if (!Main.coverModeOn()) {
            setBlurSent(false, false);
            return;
        }
        boolean dimWant = blurDimmed();
        boolean want = compactWithoutLyrics() || dimWant;
        boolean dim = want && dimWant;
        long cur = sBlurSent;
        boolean wasOn = (cur & 1L) != 0L;
        boolean wasDim = (cur & 2L) != 0L;
        if (!again && cur != 0L && wasOn == want && (!want || wasDim == dim)) return;
        boolean turningOn = want && !wasOn;
        long state = setBlurSent(want, dim);
        // Video wallpaper needs a moment to reload and cross-fade before the band lands over it;
        // arm the settle timer when blur turns on, and clear it when it turns off. blurSettled()
        // reads these to hold wantsShown() back through the transition.
        if (turningOn) {
            sBlurStartedAt = SystemClock.uptimeMillis();
            sBlurVideoReloaded = false;
            sBlurOnSeq = state >>> 2;
            sBlurShown = false;
            scheduleBlurKick((Main.sVideoWallpaper ? BLUR_ENTER_DELAY_MS : STILL_BLUR_WAIT_MS) + 16L);
        } else if (!want) {
            Main.main().removeCallbacks(BLUR_KICK);
            sBlurStartedAt = 0L;
            sTrackChangedAt = 0L;
            sBlurVideoReloaded = false;
        }
        CoverPush.sendBlurToWallpaper(want, dim, state >>> 2);
        CoverPush.updateVideoCoverBlur(want);
        Xp.log(TAG + "cover blur " + (want ? (dim ? "on" : "soft") : "off")
                + (again ? " (told again)" : ""));
    }

    // ------------------------------------------------------------------ internals

    private static void setLines(List<LyricLine> lines, String why) {
        // Current/memory-cache answers bypass settle(), so give them the same off-main-thread
        // local reading pass as fresh provider answers. The version check prevents an older
        // callback from replacing a translation result that arrived while it was working.
        if (LocalRomanizer.needsApply(lines)) {
            final int generation = sGen;
            final int expectedVersion = sVersion + 1;
            final List<LyricLine> pending = lines;
            NextLyrics.romanizeAsync(pending, new Runnable() {
                @Override public void run() {
                    if (generation == sGen && sVersion == expectedVersion) {
                        setLines(pending, why + " + local romaji");
                    }
                }
            });
        }
        boolean foundLyrics = lines != null && !lines.isEmpty();
        if (foundLyrics) sBpmCompanionOff = false;
        if (foundLyrics && sBpmCompanionChosen) {
            // A lyric track following an open kaomoji page opens straight into its lyrics:
            // clear the companion mode and any player/hidden page that would mask them.
            sBpmCompanionChosen = false;
            sPlayerChosen = false;
            sTapHidden = false;
        }
        // Found while switched away, they wait in the cache and the companion keeps the page.
        sLines = companionInterludes() && sTapHidden && !sDemo && !foldedArtwork()
                ? Collections.<LyricLine>emptyList() : displayLines(lines);
        if (!sLines.isEmpty()) sBpmCompanionChosen = false;
        if (!sLines.isEmpty() && wanted()) sArtworkPage.preferCompact();
        // Only a settled answer: the empty set a track change puts up while it looks is not one.
        if (!sLoading) sHadLyrics = !sLines.isEmpty();
        sVersion++;
        sWhy = why;
        Xp.log(TAG + sLines.size() + " lines: " + why);
        refresh();
    }

    /**
     * The lyrics on screen as an LRC file, for the app's export button; null when there are none.
     * A translation goes on its own line under the same timestamp, which most players read as a
     * second line rather than a new one.
     */
    static String exportLrc() {
        List<LyricLine> lines = sLines;
        if (lines == null || lines.isEmpty()) return null;
        StringBuilder sb = new StringBuilder();
        MediaController mc = sController;
        android.media.MediaMetadata md = mc == null ? null : mc.getMetadata();
        if (md != null) {
            String ti = md.getString(android.media.MediaMetadata.METADATA_KEY_TITLE);
            String ar = md.getString(android.media.MediaMetadata.METADATA_KEY_ARTIST);
            if (ti != null) sb.append("[ti:").append(ti).append("]\n");
            if (ar != null) sb.append("[ar:").append(ar).append("]\n");
        }
        for (LyricLine l : lines) {
            String stamp = lrcStamp(l.start);
            sb.append(stamp).append(l.text).append('\n');
            String tr = l.onlineTranslation != null ? l.onlineTranslation : l.translation;
            if (tr != null && !tr.isEmpty()) sb.append(stamp).append(tr).append('\n');
        }
        return sb.toString();
    }

    static String lrcStamp(int ms) {
        ms = Math.max(0, ms);
        return String.format(java.util.Locale.ROOT, "[%02d:%02d.%02d]",
                ms / 60000, ms / 1000 % 60, ms % 1000 / 10);
    }

    /**
     * The source list remains in the cache untouched, but online mode must never hand a
     * provider's translation to the renderer. Romanisation is retained as optional presentation
     * data, placed beneath the online result when the user enables it. This keeps the display
     * contract independent of which provider/parser produced the line and restores the source
     * data automatically when online mode is switched off.
     */
    static List<LyricLine> displayLines(List<LyricLine> source) {
        if (source == null || source.isEmpty()) return Collections.emptyList();
        // Online translation is preferred when it exists, not a reason to discard a provider's
        // translation. While the online request is warming (or when it fails), the native row is
        // still a useful translation and belongs under the local romaji.
        // Also drop structural section labels from older disk-cached lyrics, which were parsed
        // before the parsers started filtering them.
        ArrayList<LyricLine> out = null;
        for (int i = 0; i < source.size(); i++) {
            LyricLine line = source.get(i);
            boolean drop = line != null && SectionHeader.isHeader(line.text);
            if (drop && out == null) {
                out = new ArrayList<>(source.size());
                for (int k = 0; k < i; k++) out.add(source.get(k));
            }
            if (!drop && out != null) out.add(line);
        }
        return out == null ? source : out;
    }

    /** The session's position is re-read now and then, not per frame: it is a binder call. */
    private static void readState(boolean force) {
        MediaController c = sController;
        if (c == null || sDemo) return;
        long now = SystemClock.uptimeMillis();
        if (!force && now - sStateReadAt < 1000L) return;
        sStateReadAt = now;
        try {
            sState = c.getPlaybackState();
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------------ the MIX Flip outer screen

    /**
     * Whether the outer screen's copy of the page (FlipCover) has lines to show: the same switch
     * and lines as the lock screen's own page. Not the inner page's lyrics-or-cover choice: the
     * outer screen makes its own, a tap on its artwork opening the big cover over the lines.
     */
    static boolean outerWanted() {
        return (sEnabled || sDemo) && !sLines.isEmpty();
    }

    /**
     * The outer copy's tick, the TICK's for a view that is not sView: fresh playback state, a
     * wake for the view, and how long until the next line moves.
     */
    static long outerTick(LyricView v) {
        if (sLines.isEmpty()) return 1000L;
        readState(false);
        v.kick();
        return playing() ? LyricTickPolicy.delay(positionMs(), v.nextMoveAfter(positionMs())) : 1000L;
    }

    private static boolean sTicking;

    /**
     * Also called by the view whenever it is attached to a window: a keyguard rebuilt around the
     * view re-attaches it without going through attach(), and the tick stops when it finds the
     * view detached - with it stopped, a line-timed song never moves on to its next line.
     */
    static void startTick() {
        Main.main().removeCallbacks(TICK);
        Main.main().post(TICK);
    }

    /**
     * Wakes the view at the next line start, or twice a second, whichever is sooner - the view
     * asks for no frames of its own while nothing moves, so this is what moves the focus on a
     * line-timed file.
     */
    private static final Runnable TICK = new Runnable() {
        @Override
        public void run() {
            LyricView v = sView;
            sTicking = v != null && v.isAttachedToWindow();
            if (!sTicking) {
                BpmEstimator.stop();
                watchProximity(false);
                return;
            }
            long delay = 1000L;
            holdScreen(v);
            AliveExtension.refresh(Main.sAppCtx);
            updateHdr();
            updateStill();
            syncBpmCapture();
            if (sStill) {
                // The AOD alarm owns still-mode redraws. It acquires the draw wake lock and
                // advances word-timed lyrics before releasing it; a Handler tick cannot do that
                // reliably while the panel is in DOZE_SUSPEND.
                if (!sStillWakeSet && !sLines.isEmpty()) {
                    readState(false);
                    scheduleStillWake();
                }
            } else if ((Main.screenOnCached() || inHeldAod()) && !sLines.isEmpty()) {
                readState(false);
                v.kick();
                if (playing()) {
                    int pos = positionMs();
                    // The renderer owns lead times, rapid-group boundaries and interlude ends.
                    // Assuming a one-second lead can miss quick lines while the view is idle.
                    delay = LyricTickPolicy.delay(pos, v.nextMoveAfter(pos));
                }
            }
            Main.main().postDelayed(this, delay);
        }
    };

    // ------------------------------------------------------------------ the AOD's still mode

    /**
     * The full-screen AOD has put the panel into its low-power still mode. Normal lyric modes draw
     * one settled picture at a time; Eye-candy may request throttled karaoke-step redraws, never a
     * continuous animation loop.
     *
     * How the AOD refreshes, read off com.miui.aod (DozeMachine.State.screenState and
     * DozeScreenState): the doze starts with the display ON for about 6s, then the plugin asks for
     * Display.STATE_DOZE_SUSPEND. In that state the panel holds its last frame on its own and the
     * CPU is free to sleep - which is what froze the lyrics: the tick is a Handler and the view's
     * frames are vsync callbacks, and neither runs again until something wakes the phone. The OEM's
     * own clock gets through the same way this does: an exact wake-up alarm at the moment the
     * picture has to change, and a DRAW_WAKE_LOCK held over the redraw, which the power manager
     * answers by lifting the display from DOZE_SUSPEND to DOZE until it is let go.
     *
     * Latched: the display reads DOZE while our own draw lock is held, and that is not the AOD
     * leaving its still mode. Cleared only when the doze ends.
     */
    private static boolean sStill;

    /**
     * Measurement only (op stilloff): the still mode is entered as usual but never redraws, so the
     * lyrics hold still exactly as they did before it existed. Comparing the battery current with
     * and without it is what prices the per-line redraw.
     */
    static volatile boolean sStillOff;

    /**
     * The redraw is driven by the display, not by a clock: take the lock, wait until the display
     * is actually in DOZE, draw one frame, wait for that frame to be committed, give the panel
     * STILL_PANEL_MS to show it, let go. Measured 2026-09-24: DOZE arrives 10-54ms after the lock
     * and a frame is on the panel 10-20ms after it is ready. The first version held the display up
     * for a fixed 300ms and drew three frames in it - one before the display was up, one
     * redundant - and cost about 60mA over the same AOD with the lyrics standing still.
     */
    private static final long STILL_PANEL_MS = 40L;
    /** Drawn anyway if DOZE has not been seen by then; not counted as the frame that was shown. */
    private static final long STILL_UP_FALLBACK_MS = 100L;
    /** The lock's own timeout, for whatever step fails to happen. */
    private static final long STILL_LOCK_MAX_MS = 400L;

    /** The display has been seen in DOZE since the current lock was taken. */
    private static boolean sStillUp;
    /** A frame was drawn after that, and releasing waits only on its commit. */
    private static boolean sStillDrawnUp;

    /** Late by this much on purpose, so the frame lands after the move rather than before it. */
    private static final long STILL_WAKE_SLACK_MS = 30L;

    /** PowerManager.DRAW_WAKE_LOCK, which the SDK hides. SystemUI holds DEVICE_POWER. */
    private static final int DRAW_WAKE_LOCK = 0x80;

    private static android.os.PowerManager.WakeLock sDrawLock;
    private static boolean sStillWakeSet;
    private static boolean sDisplayWatched;

    /** The lyric view's display state, for the probe: 2 ON, 3 DOZE, 4 DOZE_SUSPEND. */
    private static int displayState() {
        LyricView v = sView;
        android.view.Display d = v == null ? null : v.getDisplay();
        return d == null ? -1 : d.getState();
    }

    /**
     * The still mode's recent events, for the probe: each draw lock, each display state the
     * listener saw and each frame the view drew, in ms after the lock that preceded it. What it
     * answers is how long the lock has to be held for a frame to reach the panel.
     */
    private static final StringBuilder sStillLog = new StringBuilder();
    private static long sStillLockAt;

    static void noteStill(String what) {
        if (!sStill) return;
        long now = SystemClock.uptimeMillis();
        if ("acq".equals(what)) {
            sStillLockAt = now;
            sStillLog.append(" |");
        }
        sStillLog.append(' ').append(what).append('@').append(now - sStillLockAt);
        if (sStillLog.length() > 1500) sStillLog.delete(0, sStillLog.length() - 1200);
    }

    /**
     * Whether the AOD is showing at all. It goes dark on its own while the doze goes on (the
     * plugin sets Display.STATE_OFF), and the still mode stays latched through that, since the
     * doze has not ended; waking the phone per line to draw onto a display that is off
     * was measured going on every few seconds (2026-09-24). The display listener picks it up
     * again when the AOD comes back.
     */
    private static boolean stillVisible() {
        int s = displayState();
        return s == android.view.Display.STATE_DOZE || s == android.view.Display.STATE_DOZE_SUSPEND;
    }

    /** Whether AOD still mode is active; the view uses scheduled redraws instead of a frame loop. */
    static boolean still() {
        return sStill;
    }

    /**
     * The next move, two ways at once. The alarm alone was not enough: the alarm manager holds
     * every app uid's alarms at least min_futurity (5s here) out, SystemUI's included, so a fast
     * song moved on only every 5s. The handler is exact and runs whenever the CPU is up - which
     * it is for as long as music plays, measured - and the alarm is the floor for a CPU that
     * went to sleep anyway. Whichever comes first draws, and sets both again.
     */
    private static final android.app.AlarmManager.OnAlarmListener STILL_WAKE =
            new android.app.AlarmManager.OnAlarmListener() {
                @Override
                public void onAlarm() {
                    onStillWake("al");
                }
            };

    private static final Runnable STILL_WAKE_NOW = new Runnable() {
        @Override
        public void run() {
            onStillWake("h");
        }
    };

    /** When the wake that is set is due, so the log can say how late it came and by which way. */
    private static long sStillDueAt;

    private static void onStillWake(String by) {
        noteStill(by + "+" + (SystemClock.uptimeMillis() - sStillDueAt));
        cancelStillWake();
        updateStill();
        if (sStill) drawStill();
    }

    /**
     * The display changing state is when the still mode starts, and the picture it holds from
     * then on is whatever the last frame happened to be - often a line half way through its
     * scroll. Caught here so a settled one replaces it at once, not at the next line.
     */
    private static void watchDisplay() {
        if (sDisplayWatched || Main.sAppCtx == null) return;
        try {
            android.hardware.display.DisplayManager dm = Main.sAppCtx.getSystemService(
                    android.hardware.display.DisplayManager.class);
            dm.registerDisplayListener(new android.hardware.display.DisplayManager.DisplayListener() {
                @Override
                public void onDisplayAdded(int id) {
                }

                @Override
                public void onDisplayRemoved(int id) {
                }

                @Override
                public void onDisplayChanged(int id) {
                    LyricView v = sView;
                    android.view.Display d = v == null ? null : v.getDisplay();
                    if (d == null || d.getDisplayId() != id) return;
                    noteStill("s" + d.getState());
                    if (d.getState() == android.view.Display.STATE_DOZE && sDrawLock != null
                            && sDrawLock.isHeld() && !sStillUp) {
                        sStillUp = true;
                        drawStillFrame();
                    }
                    boolean was = sStill;
                    updateStill();
                    syncBpmCapture();
                    // Entering, and coming back after the AOD went dark: either way nothing is
                    // set to wake it, and the picture on the panel is whatever was there last.
                    // Not on every 3/4 flip - our own draw lock makes those, with a wake set.
                    if (sStill && (!was || (!sStillWakeSet && playing() && stillVisible()))) {
                        drawStill();
                    }
                }
            }, Main.main());
            sDisplayWatched = true;
        } catch (Throwable t) {
            Xp.w(TAG + "display listener failed: " + t);
        }
    }

    /** Enters the still mode when the display has gone to DOZE_SUSPEND, leaves it with the doze. */
    private static void updateStill() {
        watchDisplay();
        if (!inHeldAod()) {
            if (sStill) {
                sStill = false;
                cancelStillWake();
                Xp.log(TAG + "AOD still mode off");
                LyricView v = sView;
                if (v != null) v.kick();
            }
            return;
        }
        if (sStill) return;
        LyricView v = sView;
        android.view.Display d = v == null ? null : v.getDisplay();
        if (d != null && d.getState() == android.view.Display.STATE_DOZE_SUSPEND) {
            sStill = true;
            Xp.log(TAG + "AOD still mode on");
        }
    }

    /** One settled frame, with the display let up long enough to show it; then the next wake. */
    private static void drawStill() {
        if (sStillOff || !stillVisible()) return;
        LyricView v = sView;
        if (v == null || !v.isAttachedToWindow()) return;
        try {
            if (sDrawLock == null) {
                android.os.PowerManager pm = Main.sAppCtx.getSystemService(
                        android.os.PowerManager.class);
                sDrawLock = pm.newWakeLock(DRAW_WAKE_LOCK, "MusicCover:lyricDraw");
                sDrawLock.setReferenceCounted(false);
            }
            sDrawLock.acquire(STILL_LOCK_MAX_MS);
            noteStill("acq");
        } catch (Throwable t) {
            Xp.w(TAG + "draw wake lock failed: " + t);
        }
        readState(true);
        sStillDrawnUp = false;
        Main.main().removeCallbacks(STILL_UP_FALLBACK);
        Main.main().removeCallbacks(STILL_RELEASE);
        // Already up - the OEM's own lock can be holding it there - or not yet, in which case the
        // display listener draws the moment it is.
        sStillUp = displayState() == android.view.Display.STATE_DOZE;
        if (sStillUp) {
            drawStillFrame();
        } else {
            Main.main().postDelayed(STILL_UP_FALLBACK, STILL_UP_FALLBACK_MS);
        }
        scheduleStillWake();
    }

    /**
     * The one frame, and once it is committed the release. Only a frame drawn with the display up
     * releases the lock early; the fallback's frame may never have reached the panel, so after it
     * the lock waits for the display to come up and draw again, or runs out.
     */
    private static void drawStillFrame() {
        LyricView v = sView;
        if (v == null || !v.isAttachedToWindow() || sStillDrawnUp) return;
        final boolean up = sStillUp;
        sStillDrawnUp = up;
        Main.main().removeCallbacks(STILL_UP_FALLBACK);
        v.getViewTreeObserver().registerFrameCommitCallback(new Runnable() {
            @Override
            public void run() {
                noteStill(up ? "commit" : "commit-early");
                if (up) Main.main().postDelayed(STILL_RELEASE, STILL_PANEL_MS);
            }
        });
        v.redraw();
    }

    private static final Runnable STILL_UP_FALLBACK = new Runnable() {
        @Override
        public void run() {
            noteStill("fallback");
            drawStillFrame();
        }
    };

    private static final Runnable STILL_RELEASE = new Runnable() {
        @Override
        public void run() {
            android.os.PowerManager.WakeLock l = sDrawLock;
            if (l != null && l.isHeld()) {
                l.release();
                noteStill("rel");
            }
        }
    };

    /** A wake at the next line/dot move or Eye-candy karaoke step. See STILL_WAKE. */
    private static void scheduleStillWake() {
        LyricView v = sView;
        if (!sStill || sStillOff || v == null || sLines.isEmpty() || !playing()
                || !stillVisible()) {
            cancelStillWake();
            return;
        }
        int pos = positionMs();
        long at = v.nextMoveAfter(pos);
        if (at < 0) {
            cancelStillWake();
            return;
        }
        long delay = at - pos + STILL_WAKE_SLACK_MS;
        Main.main().removeCallbacks(STILL_WAKE_NOW);
        Main.main().postDelayed(STILL_WAKE_NOW, delay);
        sStillDueAt = SystemClock.uptimeMillis() + delay;
        sStillWakeSet = true;
        try {
            android.app.AlarmManager am = Main.sAppCtx.getSystemService(
                    android.app.AlarmManager.class);
            // Replaces the one already set: the same listener is one alarm.
            am.setExact(android.app.AlarmManager.ELAPSED_REALTIME_WAKEUP,
                    SystemClock.elapsedRealtime() + delay, "MusicCover:lyric", STILL_WAKE,
                    Main.main());
            sStillWakeSet = true;
        } catch (Throwable t) {
            Xp.w(TAG + "still wake failed: " + t);
        }
    }

    private static void cancelStillWake() {
        if (!sStillWakeSet) return;
        sStillWakeSet = false;
        Main.main().removeCallbacks(STILL_WAKE_NOW);
        try {
            Main.sAppCtx.getSystemService(android.app.AlarmManager.class).cancel(STILL_WAKE);
        } catch (Throwable ignored) {
        }
    }

    /**
     * Keeps the lock screen lit while the lyrics are playing, and lets it sleep again once they
     * are not - paused, hidden, switched off.
     *
     * keepScreenOn on the view is the whole mechanism. The keyguard's auto-sleep is not a timer of
     * SystemUI's own: NotificationShadeWindowControllerImpl.apply() sets the shade window's
     * userActivityTimeout to 10s on the lock screen (5s in the editor), and nothing else in
     * SystemUI puts the phone to sleep on a clock. The view's flag becomes FLAG_KEEP_SCREEN_ON on
     * that same window, for which the window manager holds a screen wake lock - and a held wake
     * lock outranks a user activity timeout. Nothing is faked as a touch.
     */
    private static void holdScreen(LyricView v) {
        // NOT in a doze, and this is the one that has to be got right: setKeepScreenOn on this
        // view is the whole mechanism above, and the view is in the SHADE window - so asking for
        // it while the display is dozing takes a screen wake lock and pulls the phone out of the
        // AOD at full brightness. Called from the tick, which never stops, so this would have
        // fired within a second of the screen going off.
        boolean bpmDancerVisible = hasBpmCompanion();
        boolean asked = BpmCompanionPolicy.keepAwake(sKeepOn, wantsShown(), inHeldAod(),
                !sLines.isEmpty() || bpmDancerVisible, playing() || buffering());
        // Not in a pocket or face down: with nothing to stop it, a song playing kept the screen
        // lit and the lyrics drawing at 60Hz wherever the phone was put, for as long as it
        // played. Covered, the lock screen's own 10s timeout takes it again.
        watchProximity(asked);
        boolean want = asked && !sCovered;
        if (want == sHolding) return;
        sHolding = want;
        v.setKeepScreenOn(want);
        Xp.log(TAG + (want ? "holding the screen on" : "screen may sleep again"));
    }

    private static android.hardware.SensorEventListener sProximity;
    /** The proximity sensor reads near: the phone is in a pocket or face down. */
    private static boolean sCovered;

    /** Listens only while the screen is being held, so a sleeping phone keeps no sensor on. */
    private static void watchProximity(boolean on) {
        if (on == (sProximity != null)) return;
        android.hardware.SensorManager sm = Main.sAppCtx == null ? null
                : Main.sAppCtx.getSystemService(android.hardware.SensorManager.class);
        if (sm == null) return;
        if (!on) {
            sm.unregisterListener(sProximity);
            sProximity = null;
            sCovered = false;
            return;
        }
        final android.hardware.Sensor sensor =
                sm.getDefaultSensor(android.hardware.Sensor.TYPE_PROXIMITY);
        if (sensor == null) return;
        sProximity = new android.hardware.SensorEventListener() {
            @Override
            public void onSensorChanged(android.hardware.SensorEvent e) {
                // As the power manager reads it: near is anything short of the range, up to 5cm.
                float d = e.values[0];
                boolean near = d >= 0f && d < Math.min(sensor.getMaximumRange(), 5f);
                if (near == sCovered) return;
                sCovered = near;
                Xp.log(TAG + "proximity " + (near ? "covered" : "clear"));
                LyricView v = sView;
                if (v != null) holdScreen(v);
            }

            @Override
            public void onAccuracyChanged(android.hardware.Sensor s, int accuracy) {
            }
        };
        sm.registerListener(sProximity, sensor,
                android.hardware.SensorManager.SENSOR_DELAY_NORMAL, Main.main());
    }

    /** Whether the singing words should be drawn in HDR right now. */
    static boolean hdrWanted() {
        // Never in a doze: the window would go bright and ask the display for headroom, which is
        // the opposite of what a display that has just dimmed itself wants. The glow that arms
        // this needs the lyrics on screen, so without this the AOD would ask for HDR too.
        return sHdr && sGlowing && wantsShown() && !inHeldAod() && !sLines.isEmpty();
    }

    private static boolean sGlowing;
    private static long sGlowEndAt;

    /**
     * The view says whether a held note is glowing. The window only goes HDR for those; it is
     * let go a moment after the last one, so two notes close together do not flip it twice.
     */
    static void setGlowing(boolean glowing) {
        long now = SystemClock.uptimeMillis();
        if (glowing) {
            sGlowEndAt = 0L;
            if (!sGlowing) {
                sGlowing = true;
                updateHdr();
            }
        } else if (sGlowing) {
            if (sGlowEndAt == 0L) sGlowEndAt = now;
            if (now - sGlowEndAt >= 1400L) {
                sGlowing = false;
                sGlowEndAt = 0L;
                updateHdr();
            }
        }
    }

    /**
     * Asks the HDR overlay window for HDR, or for plain SDR again.
     *
     * This used to be written into the lock screen window's pending attributes from inside the
     * OEM's own apply, which is exactly what made the media card brighten: the colour mode is the
     * whole window's and the card is in it. Now it is one window's own layout params, and that
     * window holds nothing but the overlay - see {@link LyricWindow}. The dedupe lives there too.
     */
    static void updateHdr() {
        LyricWindow.setHdr(hdrWanted());
    }

    /** Every string in the session's metadata, and lyricInfo written to a file whole. */
    // "lyricInfo" is the players' own key, not a framework one - see LyricSource.lyricInfoOf.
    @android.annotation.SuppressLint("WrongConstant")
    static String dumpMetadata(android.content.Context ctx, MediaController c) {
        if (c == null) return "no session";
        StringBuilder sb = new StringBuilder(c.getPackageName());
        try {
            android.media.MediaMetadata md = Main.sessionMetadata(c);
            if (md == null) return sb.append(" no metadata").toString();
            for (String k : md.keySet()) {
                CharSequence v = md.getText(k);
                sb.append(" | ").append(k).append('=');
                if (v == null) {
                    sb.append("(non-text)");
                } else {
                    String t = v.toString();
                    sb.append(t.length() > 80 ? t.substring(0, 80) + "...(" + t.length() + ")" : t);
                }
            }
            String info = md.getString("lyricInfo");
            if (info != null) {
                java.io.File f = new java.io.File(ctx.getFilesDir(), "mc_lyricinfo.json");
                java.io.FileOutputStream out = new java.io.FileOutputStream(f);
                out.write(info.getBytes("UTF-8"));
                out.close();
                f.setReadable(true, false);
                sb.append(" | written ").append(f.getAbsolutePath());
            }
        } catch (Throwable t) {
            sb.append(" | failed: ").append(t);
        }
        return sb.toString();
    }

}
