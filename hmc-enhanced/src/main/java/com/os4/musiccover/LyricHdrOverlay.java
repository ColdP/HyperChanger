// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 Lewewe (HyperMusicCover-Enhanced, https://github.com/Lewewe/HyperMusicCover-Enhanced)
package com.os4.musiccover;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.view.View;

/**
 * The HDR highlight's own view, in a window over the keyguard.
 *
 * The lyrics and their Xiaomi glass material stay in the keyguard's own layer; only the
 * extended-range highlight needs a separate window (its color mode is whole-window). This view
 * has no blend properties, draws only the glowing syllables, and maps the lyric view's full
 * on-screen transform every frame so it stays aligned with it.
 */
final class LyricHdrOverlay extends View {
    private final LyricView source;
    private final Matrix matrix = new Matrix();
    private final int[] loc = new int[2];

    LyricHdrOverlay(Context context, LyricView source) {
        super(context);
        this.source = source;
        setClickable(false);
        setFocusable(false);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        setWillNotDraw(false);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        if (source == null || !LockLyrics.wantsShown() || LockLyrics.lockScreenGone()) return;
        // This window sits above the keyguard's own content, so the PIN pad and the pulled-down
        // control centre would be under it; make way for both.
        if (Main.controlCenterShown() || Main.bouncerShown()) return;
        float alpha = source.overlayAlpha();
        if (alpha <= 0.003f) return;
        matrix.reset();
        source.transformMatrixToGlobal(matrix);
        getLocationOnScreen(loc);
        matrix.postTranslate(-loc[0], -loc[1]);
        int save = canvas.save();
        canvas.concat(matrix);
        source.drawHdrOverlay(canvas, alpha);
        canvas.restoreToCount(save);
    }
}
