// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 Lewewe (HyperMusicCover-Enhanced, https://github.com/Lewewe/HyperMusicCover-Enhanced)
package com.os4.musiccover.aliveapi;

/** Read-only view of a parsed lyric line for alive-lyrics extensions. */
public interface AliveLyricLine {
    String aliveText();

    int aliveStart();

    int aliveEnd();

    int[] aliveSylStart();

    int[] aliveSylEnd();

    int[] aliveCharEnd();

    boolean aliveHasWords();

    AliveLyricLine aliveBacking();

    /** How far through the text the singing is at ms, in characters, fractional mid-syllable. */
    float aliveSungChars(int ms);
}
