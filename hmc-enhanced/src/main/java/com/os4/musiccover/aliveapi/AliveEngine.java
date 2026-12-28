// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 Lewewe (HyperMusicCover-Enhanced, https://github.com/Lewewe/HyperMusicCover-Enhanced)
package com.os4.musiccover.aliveapi;

import android.content.Context;
import android.graphics.Canvas;
import android.text.StaticLayout;
import android.text.TextPaint;

/** Entry point implemented by the alive-lyrics extension. */
public interface AliveEngine {
    int OFF = 0;
    int SUBTLE = 1;
    int DRAMATIC = 2;
    int EYE_CANDY = 3;
    int METAPHOR = 4;

    int clampMode(int mode);

    boolean enabled(int mode);

    boolean eyeCandy(int mode);

    boolean metaphor(int mode);

    float glowMultiplier(int mode);

    float wordTrailIntensity(int mode, int nowMs, int sylEndMs, int sylDurMs, int glowMinMs);

    float glowWidthScale(int mode, int sylDurMs, int glowMinMs, float glow);

    float translationFade(int mode, boolean playing, boolean still, long elapsedMs);

    float translationLiftDp(int mode, float fade);

    boolean translationNeedsFrame(int mode, boolean playing, boolean still,
                                  long startedAt, long now);

    boolean suppressLineBlur(int mode);

    boolean hideBackingUntilStart(int mode);

    int visibleThrough(int mode, int indexAtMs, int total);

    boolean interludeTakeover(int mode);

    boolean interludeDelayed(int mode);

    boolean interludePreview(int mode);

    float interludeFaceScale(int mode);

    boolean interludeFollowsLyrics(int mode);

    boolean translationReveal(int mode);

    int wordTailMs(int mode, int defaultMinMs);

    /** Draws one alive word-timed syllable/cluster run through the core's shaped-run hook. */
    void drawSyllableInk(AliveKaraokeHost host, Canvas canvas, AliveLyricLine line,
                         StaticLayout layout, TextPaint paint, float[] xs,
                         int cs, int ce, int rs, int re, int syllable, int start, int end,
                         float baseline, float whiteness, boolean lead, float gain);

    AliveMetaphorRenderer createMetaphorRenderer(Context context, float density, AliveHost host);

    AlivePreview createPreview(Context context, float density, int mode);

    AliveCompanion createCompanion(Context context, float density);
}
