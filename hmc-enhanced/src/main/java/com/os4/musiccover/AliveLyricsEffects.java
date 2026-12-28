// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 Lewewe (HyperMusicCover-Enhanced, https://github.com/Lewewe/HyperMusicCover-Enhanced)
// Modifications Copyright (C) 2026 puhboo
package com.os4.musiccover;

import android.graphics.Canvas;
import android.text.StaticLayout;
import android.text.TextPaint;

import com.os4.musiccover.aliveapi.AliveEngine;
import com.os4.musiccover.aliveapi.AliveKaraokeHost;
import com.os4.musiccover.aliveapi.AliveLyricLine;

/**
 * Core-facing facade for the alive-lyrics extension. Every effect parameter comes from the
 * extension's engine when it is installed and loaded; without it alive lyrics are simply Off.
 */
public final class AliveLyricsEffects {
    private AliveLyricsEffects() {
    }

    public static final int OFF = 0;
    public static final int SUBTLE = 1;
    public static final int DRAMATIC = 2;
    public static final int EYE_CANDY = 3;
    public static final int METAPHOR = 4;

    private static AliveEngine engine() {
        return AliveExtension.engine();
    }

    public static int clampMode(int mode) {
        // No upper bound: the extension lists its own modes, and newer ones must get through.
        return Math.max(mode, OFF);
    }

    public static boolean enabled(int mode) {
        AliveEngine e = engine();
        return e != null && e.enabled(mode);
    }

    public static boolean eyeCandy(int mode) {
        AliveEngine e = engine();
        return e != null && e.eyeCandy(mode);
    }

    public static boolean metaphor(int mode) {
        AliveEngine e = engine();
        return e != null && e.metaphor(mode);
    }

    public static float glowMultiplier(int mode) {
        AliveEngine e = engine();
        return e != null ? e.glowMultiplier(mode) : 1f;
    }

    public static float wordTrailIntensity(int mode, int nowMs, int sylEndMs, int sylDurMs,
                                           int glowMinMs) {
        AliveEngine e = engine();
        return e != null ? e.wordTrailIntensity(mode, nowMs, sylEndMs, sylDurMs, glowMinMs) : 0f;
    }

    public static float glowWidthScale(int mode, int sylDurMs, int glowMinMs, float glow) {
        AliveEngine e = engine();
        return e != null ? e.glowWidthScale(mode, sylDurMs, glowMinMs, glow) : 1f;
    }

    public static float translationFade(int mode, boolean playing, boolean still, long elapsedMs) {
        AliveEngine e = engine();
        return e != null ? e.translationFade(mode, playing, still, elapsedMs) : 1f;
    }

    public static float translationLiftDp(int mode, float fade) {
        AliveEngine e = engine();
        return e != null ? e.translationLiftDp(mode, fade) : 0f;
    }

    public static boolean translationNeedsFrame(int mode, boolean playing, boolean still,
                                                long startedAt, long now) {
        AliveEngine e = engine();
        return e != null && e.translationNeedsFrame(mode, playing, still, startedAt, now);
    }

    public static boolean suppressLineBlur(int mode) {
        AliveEngine e = engine();
        return e != null && e.suppressLineBlur(mode);
    }

    public static boolean hideBackingUntilStart(int mode) {
        AliveEngine e = engine();
        return e != null && e.hideBackingUntilStart(mode);
    }

    public static int visibleThrough(int mode, int indexAtMs, int total) {
        AliveEngine e = engine();
        return e != null ? e.visibleThrough(mode, indexAtMs, total) : total - 1;
    }

    public static boolean interludeTakeover(int mode) {
        AliveEngine e = engine();
        return e != null && e.interludeTakeover(mode);
    }

    public static boolean interludeDelayed(int mode) {
        AliveEngine e = engine();
        return e != null && e.interludeDelayed(mode);
    }

    public static boolean interludePreview(int mode) {
        AliveEngine e = engine();
        return e == null || e.interludePreview(mode);
    }

    public static float interludeFaceScale(int mode) {
        AliveEngine e = engine();
        return e != null ? e.interludeFaceScale(mode) : 0.85f;
    }

    public static boolean interludeFollowsLyrics(int mode) {
        AliveEngine e = engine();
        return e == null || e.interludeFollowsLyrics(mode);
    }

    public static boolean translationReveal(int mode) {
        AliveEngine e = engine();
        return e != null && e.translationReveal(mode);
    }

    public static int wordTailMs(int mode, int defaultMinMs) {
        AliveEngine e = engine();
        return e != null ? e.wordTailMs(mode, defaultMinMs) : defaultMinMs;
    }

    public static void drawSyllableInk(AliveKaraokeHost host, Canvas canvas, AliveLyricLine line,
                                       StaticLayout layout, TextPaint paint, float[] xs,
                                       int cs, int ce, int rs, int re, int syllable, int start,
                                       int end, float baseline, float whiteness, boolean lead,
                                       float gain) {
        AliveEngine e = engine();
        if (e != null) {
            e.drawSyllableInk(host, canvas, line, layout, paint, xs, cs, ce, rs, re,
                    syllable, start, end, baseline, whiteness, lead, gain);
        }
    }
}
