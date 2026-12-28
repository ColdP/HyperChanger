// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 Lewewe (HyperMusicCover-Enhanced, https://github.com/Lewewe/HyperMusicCover-Enhanced)
package com.os4.musiccover;

import android.animation.ValueAnimator;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.view.animation.PathInterpolator;

/**
 * The beat companion button's icon: a rounded smiley on the same 24-unit grid as the lyrics
 * sheet. Outlined while the companion is off, filled with the eyes and smile cut out while it is
 * on; between the two it cross-fades with a small dip in size, like a press.
 */
final class CompanionFaceDrawable extends Drawable {
    private static final float CX = 12f, CY = 12f;
    private static final float OUTER = 10f, INNER = 8f;
    private static final float FILL = 0.92f;
    private final Path outline = new Path();
    private final Path filled = new Path();
    private final RectF frame = new RectF();
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private boolean isFilled;
    /** 0 outlined, 1 filled; eased between on a switch. */
    private float fill;
    private int alpha = 255;
    private ValueAnimator anim;
    private static final long SWITCH_MS = 260L;
    private static final float DIP = 0.12f;

    CompanionFaceDrawable() {
        paint.setColor(0xFFFFFFFF);

        Path disk = new Path();
        disk.addCircle(CX, CY, OUTER, Path.Direction.CW);
        Path inner = new Path();
        inner.addCircle(CX, CY, INNER, Path.Direction.CW);

        Path eyes = new Path();
        Path leftEye = new Path();
        leftEye.addCircle(8.7f, 9.6f, 1.45f, Path.Direction.CW);
        Path rightEye = new Path();
        rightEye.addCircle(15.3f, 9.6f, 1.45f, Path.Direction.CW);
        eyes.op(leftEye, Path.Op.UNION);
        eyes.op(rightEye, Path.Op.UNION);

        Path smile = new Path();
        smile.moveTo(7f, 14f);
        smile.lineTo(17f, 14f);
        smile.cubicTo(16.4f, 16.3f, 14.4f, 17.5f, 12f, 17.5f);
        smile.cubicTo(9.6f, 17.5f, 7.6f, 16.3f, 7f, 14f);
        smile.close();

        outline.set(disk);
        outline.op(inner, Path.Op.DIFFERENCE);
        outline.op(eyes, Path.Op.UNION);
        outline.op(smile, Path.Op.UNION);

        filled.set(disk);
        filled.op(eyes, Path.Op.DIFFERENCE);
        filled.op(smile, Path.Op.DIFFERENCE);

        outline.computeBounds(frame, true);
        RectF other = new RectF();
        filled.computeBounds(other, true);
        frame.union(other);
    }

    void setFilled(boolean value) {
        if (isFilled == value) return;
        isFilled = value;
        if (anim != null) anim.cancel();
        // The first state, before anything is drawn, is taken as it is.
        if (getBounds().isEmpty()) { fill = value ? 1f : 0f; invalidateSelf(); return; }
        anim = ValueAnimator.ofFloat(fill, value ? 1f : 0f);
        anim.setDuration(SWITCH_MS);
        anim.setInterpolator(new PathInterpolator(0.25f, 0.1f, 0.25f, 1f));
        anim.addUpdateListener(a -> { fill = (float) a.getAnimatedValue(); invalidateSelf(); });
        anim.start();
    }

    @Override public void draw(Canvas canvas) {
        float side = Math.min(getBounds().width(), getBounds().height());
        if (side <= 0f || frame.isEmpty()) return;
        float k = side * FILL / Math.max(frame.width(), frame.height());
        int save = canvas.save();
        canvas.translate(getBounds().exactCenterX(), getBounds().exactCenterY());
        // Smallest halfway through the switch.
        k *= 1f - DIP * 4f * fill * (1f - fill);
        canvas.scale(k, k);
        canvas.translate(-frame.centerX(), -frame.centerY());
        if (fill < 1f) { paint.setAlpha(Math.round(alpha * (1f - fill))); canvas.drawPath(outline, paint); }
        if (fill > 0f) { paint.setAlpha(Math.round(alpha * fill)); canvas.drawPath(filled, paint); }
        canvas.restoreToCount(save);
    }

    @Override public void setAlpha(int alpha) {
        this.alpha = alpha;
        invalidateSelf();
    }

    @Override public void setColorFilter(ColorFilter filter) {
        paint.setColorFilter(filter);
        invalidateSelf();
    }

    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
}
