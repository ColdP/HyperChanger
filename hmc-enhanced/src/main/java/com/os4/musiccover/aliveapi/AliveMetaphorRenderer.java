// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 Lewewe (HyperMusicCover-Enhanced, https://github.com/Lewewe/HyperMusicCover-Enhanced)
package com.os4.musiccover.aliveapi;

import android.graphics.Canvas;

import java.util.List;

/** The Metaphor renderer supplied by the alive extension. */
public interface AliveMetaphorRenderer {
    void draw(Canvas canvas, int width, int height, float bandTop, float bandBottom,
              List<? extends AliveLyricLine> lines, int focus, int dotsFor, int ms, float alpha,
              boolean still, int linesVersion);

    void drawHdr(Canvas canvas, int width, int height, float bandTop, float bandBottom,
                 List<? extends AliveLyricLine> lines, int focus, int dotsFor, int ms, float alpha,
                 int linesVersion);
}
