// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 puhboo
package com.os4.musiccover;

import android.content.Context;
import android.graphics.Canvas;
import android.view.View;
import android.view.ViewGroup;

/**
 * Draws the companion above the lyric view without wearing Xiaomi's lyric blend material, which
 * turns the sprite's alpha into a single-colour silhouette.
 */
final class LyricCompanionOverlay extends View {
    private final LyricView source;

    private LyricCompanionOverlay(Context context, LyricView source) {
        super(context);
        this.source = source;
        setClickable(false);
        setFocusable(false);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        setWillNotDraw(false);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        LyricView v = source;
        if (v == null || v.getVisibility() != VISIBLE) return;
        int save = canvas.save();
        // Side lyrics move the view sideways; this sibling has to follow it.
        canvas.translate(v.getTranslationX(), v.getTranslationY());
        canvas.scale(v.getScaleX(), v.getScaleY(), v.getPivotX(), v.getPivotY());
        v.drawCompanionOverlay(canvas);
        canvas.restoreToCount(save);
    }

    static void attach(LyricView view, ViewGroup home) {
        if (view == null || home == null) return;
        detach(view);
        LyricCompanionOverlay overlay = new LyricCompanionOverlay(view.getContext(), view);
        home.addView(overlay, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        view.setCompanionOverlay(overlay);
    }

    static void detach(LyricView view) {
        if (view == null) return;
        LyricCompanionOverlay overlay = view.companionOverlay();
        if (overlay == null) return;
        view.setCompanionOverlay(null);
        if (overlay.getParent() instanceof ViewGroup) {
            ((ViewGroup) overlay.getParent()).removeView(overlay);
        }
    }
}
