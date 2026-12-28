// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 Lewewe (HyperMusicCover-Enhanced, https://github.com/Lewewe/HyperMusicCover-Enhanced)
package com.os4.musiccover.aliveapi;

import android.graphics.Canvas;
import android.text.StaticLayout;
import android.text.TextPaint;

/**
 * Core services the alive extension's word-timed renderer uses to draw into a lyric line.
 * The core owns layout, tint, HDR colour and glyph drawing; the extension decides when and how
 * alive effects move, glow and stage each word.
 */
public interface AliveKaraokeHost {
    float density();

    int ms();

    int mode();

    boolean eyeCandy();

    boolean playing();

    boolean still();

    boolean inHeldAod();

    boolean screenOn();

    int focus();

    int rowLeadIndex();

    boolean isFocus(AliveLyricLine line);

    /** True when the line is the backing vocal of the row currently being drawn. */
    boolean isBacking(AliveLyricLine line);

    float liftPx();

    float rowUnsungA();

    float rowAt();

    void setRowAt(float at);

    long ink(float alpha, float whiteness);

    long hdrColor(float alpha, float gain);

    /** Grapheme cluster ends for this line, or null when it cannot be split. */
    int[] clusterEnds(AliveLyricLine line);

    /** Core's shaped-run draw, honouring the paint state the extension leaves behind. */
    void drawRun(Canvas canvas, AliveLyricLine line, StaticLayout layout, TextPaint paint,
                 float[] xs, int cs, int ce, int rs, int re, float baseline,
                 boolean colorFill, float gain);
}
