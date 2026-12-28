// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 Lewewe (HyperMusicCover-Enhanced, https://github.com/Lewewe/HyperMusicCover-Enhanced)
package com.os4.musiccover;

import android.animation.ValueAnimator;
import android.content.res.Configuration;
import android.view.View;

/**
 * Tablet Exclusive, side lyrics (the user, 2026-12-07): on a tablet lying on its side, the lyrics
 * open beside the big cover instead of folding it into the player - the cover springs to the left
 * half, the lyrics to the right. A tap on the cover folds it into the player and the lyrics spring
 * back to their own place; a tap on the player's thumbnail flies it out to the left again.
 *
 * Upright it does nothing. One spring, [progress] 0 to 1, moves both: CoverCardLayer shifts its
 * square by -progress of a quarter of the width, the lyric view by +progress.
 */
final class SplitLyrics {

    private SplitLyrics() {
    }

    /** The app's switch. */
    static volatile boolean sEnabled;
    /** With the lyrics showing: beside the cover (true), or under it with the player (false). */
    private static boolean sSide = true;
    private static float sTarget;
    static float progress;
    private static ValueAnimator sAnim;

    private static final float RESPONSE = 0.5f;
    private static final float BOUNCE = 0.15f;

    /** A tablet on its side with the cover up and the switch on: the split is on offer. */
    static boolean available() {
        View c = Main.sContainer;
        if (!sEnabled || c == null || !Main.coverModeOn()) return false;
        Configuration cf = c.getResources().getConfiguration();
        return cf.smallestScreenWidthDp >= 600 && cf.orientation == Configuration.ORIENTATION_LANDSCAPE;
    }

    /** The lyrics are showing beside the cover. */
    static boolean split() {
        return sSide && available() && LockLyrics.wantsAttached();
    }

    /** Where the spring is going: the lyric column takes its width from this, not from the frame. */
    static boolean splitTarget() {
        return sTarget > 0.5f;
    }

    static boolean moving() {
        return sAnim != null && sAnim.isRunning();
    }

    static void side(boolean beside) {
        sSide = beside;
        sync();
    }

    /** Sets the spring going whenever the split comes or goes; cheap when nothing changed. */
    static void sync() {
        float target = split() ? 1f : 0f;
        if (target == sTarget) return;
        sTarget = target;
        Xp.log("[MCLyric] side lyrics " + (target > 0f ? "on" : "off") + " from " + progress
                + (Main.sContainer != null && Main.sContainer.isShown() ? "" : " (not shown)"));
        LockLyrics.cardMoved();
        if (sAnim != null) sAnim.cancel();
        View c = Main.sContainer;
        if (c == null || !c.isShown()) {
            progress = target;
            apply();
            return;
        }
        ValueAnimator a = ValueAnimator.ofFloat(progress, target);
        a.setDuration(PageSpring.durationMs(RESPONSE, BOUNCE));
        a.setInterpolator(PageSpring.interpolator(RESPONSE, BOUNCE));
        a.addUpdateListener(v -> {
            progress = (float) v.getAnimatedValue();
            apply();
        });
        sAnim = a;
        a.start();
    }

    private static void apply() {
        CoverCardLayer.refresh();
        LockLyrics.splitMoved();
    }

    /** How far the lyrics sit right of centre, and the cover left of it, in px. */
    static float shift(View v) {
        return progress * v.getWidth() / 4f;
    }
}
