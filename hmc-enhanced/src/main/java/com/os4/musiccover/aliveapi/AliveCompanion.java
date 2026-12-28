// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 Lewewe (HyperMusicCover-Enhanced, https://github.com/Lewewe/HyperMusicCover-Enhanced)
package com.os4.musiccover.aliveapi;

import android.graphics.Canvas;

/**
 * The lyricless beat companion supplied by the alive extension. The host owns audio capture and
 * decides when the companion page is up; the extension owns its look, text and beat animation.
 */
public interface AliveCompanion {
    /** Whether the companion is switched on in the extension's settings. */
    boolean enabled();

    /** Whether the companion may run for the given player package (null means no player). */
    boolean allowsPlayer(String packageName);

    /** Drops cached settings after the host changed them. */
    void invalidate();

    /** Draws the companion page block (mascot and message) centred in the lyric band. */
    void drawPage(Canvas canvas, int width, float bandTop, float bandBottom, float textPx,
                  int seed, float alpha, boolean searching, boolean still, long nowMs,
                  long bassAt, float bassStrength, long beatAt, long beatCount,
                  int backgroundTint);

    /**
     * Whether the extension can draw the page in two passes so the host can keep the mascot out
     * of its lyric glass material while the message keeps it.
     */
    default boolean splitsPageText() {
        return false;
    }

    /** Draws only the mascot of the lyricless companion page. */
    default void drawPageMascot(Canvas canvas, int width, float bandTop, float bandBottom,
                                float textPx, int seed, float alpha, boolean searching,
                                boolean still, long nowMs, long bassAt, float bassStrength,
                                long beatAt, long beatCount, int backgroundTint) {
    }

    /** Draws only the message pill and text of the lyricless companion page. */
    default void drawPageText(Canvas canvas, int width, float bandTop, float bandBottom,
                              float textPx, int seed, float alpha, boolean searching,
                              boolean still, long nowMs, long bassAt, float bassStrength,
                              long beatAt, long beatCount, int backgroundTint) {
    }

    /**
     * Draws the mascot in a square interlude slot spanning [top, top + size], centred on cx.
     * The host has already applied the slot's position, fade and scale. {@code focused} is true
     * only for the interlude currently in progress; preview slots stay bare of countdown text.
     */
    void drawInterlude(Canvas canvas, float cx, float top, float size, int seed,
                       long remainingMs, int bpm, int backgroundTint, float textPx,
                       float alpha, boolean focused, boolean still, long nowMs, long bassAt,
                       float bassStrength, long beatAt, long beatCount);

    /** Whether view coordinates (x, y) hit the last drawn companion page block. */
    boolean pageHit(float x, float y);
}
