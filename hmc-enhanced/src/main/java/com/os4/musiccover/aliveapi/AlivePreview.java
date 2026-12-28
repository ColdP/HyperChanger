// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 Lewewe (HyperMusicCover-Enhanced, https://github.com/Lewewe/HyperMusicCover-Enhanced)
package com.os4.musiccover.aliveapi;

import android.graphics.Canvas;

/** A self-contained looping preview of one alive mode, supplied by the extension. */
public interface AlivePreview {
    void draw(Canvas canvas, int width, int height, long timeMs);

    /** Optional live lyric from the host; an empty text returns to the built-in sample. */
    default void setLiveLine(String text, int startMs, int endMs, int positionMs, boolean playing) {
    }
}
