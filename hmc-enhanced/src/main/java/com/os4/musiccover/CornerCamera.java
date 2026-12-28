// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 Lewewe (HyperMusicCover-Enhanced, https://github.com/Lewewe/HyperMusicCover-Enhanced)
package com.os4.musiccover;

import android.animation.ValueAnimator;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.RenderEffect;
import android.graphics.Shader;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;

/**
 * The MIX Flip outer screen's camera page, the Xiaomi 17 Pro rear screen's way: a black camera
 * page with the shutter and gallery drawn on it slides in from the lenses' side under the finger,
 * the lock screen behind it blurring as it comes. The OEM's own drag runs underneath, hidden,
 * and still decides whether the camera opens; this is only what is seen.
 */
final class CornerCamera {

    private CornerCamera() {
    }

    private static Page sPage;
    private static boolean sFromRight;
    private static float sProgress;
    /** The page's size: 0.9 of the screen under the finger, the 17 Pro's, full once it opens. */
    private static final float DRAG_SCALE = 0.9f;
    private static float sScale = DRAG_SCALE;
    private static ValueAnimator sSettle;
    /** The screen the page last opened the camera on: its way back runs there. */
    private static java.lang.ref.WeakReference<View> sRoot = new java.lang.ref.WeakReference<>(null);
    private static boolean sOpened;

    /** A swipe went down beside the lenses: the page waits off the screen on their side. */
    static void down(View root, boolean fromRight) {
        if (!(root instanceof ViewGroup)) return;
        if (sSettle != null) sSettle.cancel();
        sFromRight = fromRight;
        sRoot = new java.lang.ref.WeakReference<>(root);
        if (sPage == null || sPage.getParent() != root) {
            remove();
            sPage = new Page(root);
            ((ViewGroup) root).addView(sPage, new ViewGroup.LayoutParams(-1, -1));
        }
        sPage.bringToFront();
        sPage.fromRight = fromRight;
        sScale = DRAG_SCALE;
        set(0f);
    }

    /** The finger [dist] px in from where it went down, towards the screen's middle. */
    static void move(float dist) {
        if (sPage == null) return;
        if (sSettle != null) sSettle.cancel();
        set(Math.max(0f, Math.min(1f, dist / Math.max(1, sPage.getWidth()))));
    }

    /** The finger left: the page fills the screen for the camera opening, or goes back. */
    static void up(boolean open) {
        settle(open, open ? 260L : 220L);
    }

    /** How long the page stays full on the way out before it folds back. */
    private static final long EXIT_HOLD = 300L;

    /**
     * The camera closed and the lock screen is back: the page, full, holds a moment, settled
     * over the camera's going, then folds back into the lenses' side, as on the 17 Pro.
     */
    static void back() {
        if (!sOpened) return;
        sOpened = false;
        View root = sRoot.get();
        if (root == null || !root.isAttachedToWindow()) return;
        // The twin over the camera (see lift()) takes over from the page in the lock screen.
        Page twin = sTwin;
        sTwin = null;
        if (twin != null && twin.isAttachedToWindow() && sPage != null && sPage.getParent() instanceof ViewGroup) {
            ViewGroup host = (ViewGroup) sPage.getParent();
            host.removeView(sPage);
            sPage = twin;
            sBlurHost = host;
        } else if (twin != null) {
            removeWindow(twin);
        }
        // Made again if the screen went off.
        if (sPage == null) down(root, sFromRight);
        final Page page = sPage;
        page.setAlpha(1f);
        sScale = 1f;
        set(1f);
        page.postDelayed(() -> {
            if (sPage == page) settle(false, 380L);
        }, EXIT_HOLD);
    }

    /**
     * The camera is closing (its unocclude animation has started): the twin shows at once, ahead
     * of back(), which comes some frames later.
     */
    static void closing() {
        if (sOpened && sTwin != null) sTwin.setAlpha(1f);
    }

    /** The page's twin, out of sight in a window of its own over the camera (see lift()). */
    private static Page sTwin;

    /**
     * The camera is up: a twin of the page waits in a window of its own, on top and transparent.
     * The window manager keeps the lock screen's window hidden a few frames past the camera's
     * going, the outer launcher showing through, and the page in it is hidden with it; the twin
     * only has to turn opaque. The page itself stays where it is meanwhile: taken out before the
     * twin's window first drew, the blurred lock screen showed between the two.
     */
    private static void lift(Page page) {
        if (sTwin != null || !(page.getParent() instanceof ViewGroup)) return;
        ViewGroup host = (ViewGroup) page.getParent();
        Page twin = new Page(host);
        twin.fromRight = page.fromRight;
        twin.setAlpha(0f);
        twin.setVisibility(View.VISIBLE);
        try {
            android.view.WindowManager.LayoutParams lp = new android.view.WindowManager.LayoutParams(
                    -1, -1, 2015 /* TYPE_SECURE_SYSTEM_OVERLAY */,
                    android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                            | android.view.WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                            | android.view.WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                    android.graphics.PixelFormat.TRANSLUCENT);
            lp.layoutInDisplayCutoutMode = android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
            lp.setFitInsetsTypes(0);
            lp.setTitle("HMCCameraPage");
            host.getContext().getSystemService(android.view.WindowManager.class).addView(twin, lp);
            sTwin = twin;
        } catch (Throwable t) {
            Xp.log(Main.TAG + "camera page window not added: " + t);
        }
    }

    private static void removeWindow(View v) {
        if (!v.isAttachedToWindow()) return;
        try {
            v.getContext().getSystemService(android.view.WindowManager.class).removeViewImmediate(v);
        } catch (Throwable t) {
            Xp.log(Main.TAG + "camera page window not removed: " + t);
        }
    }

    /** The lock screen the page blurs while it is in a window of its own (see back()). */
    private static ViewGroup sBlurHost;

    private static void settle(boolean open, long duration) {
        if (sPage == null) return;
        if (sSettle != null) sSettle.cancel();
        sOpened = open;
        final float from = sProgress, to = open ? 1f : 0f;
        final float fromScale = sScale, toScale = open ? 1f : DRAG_SCALE;
        ValueAnimator a = ValueAnimator.ofFloat(0f, 1f);
        a.setDuration(duration);
        a.setInterpolator(new DecelerateInterpolator(1.6f));
        a.addUpdateListener(an -> {
            float t = (float) an.getAnimatedValue();
            sScale = fromScale + (toScale - fromScale) * t;
            set(from + (to - from) * t);
        });
        a.addListener(new android.animation.AnimatorListenerAdapter() {
            private boolean cancelled;

            @Override
            public void onAnimationCancel(android.animation.Animator an) {
                cancelled = true;
            }

            @Override
            public void onAnimationEnd(android.animation.Animator an) {
                if (cancelled) return;
                // Opening: kept, out of sight over the camera, for the way back (see back()).
                if (!open) remove();
                else if (sPage != null) lift(sPage);
            }
        });
        sSettle = a;
        a.start();
    }

    private static void set(float p) {
        sProgress = p;
        Page page = sPage;
        if (page == null) return;
        float w = page.getWidth();
        page.setScaleX(sScale);
        page.setScaleY(sScale);
        page.setTranslationX((sFromRight ? 1f : -1f) * (1f - p) * w);
        page.setVisibility(p <= 0f ? View.INVISIBLE : View.VISIBLE);
        float r = p * 40f * page.getResources().getDisplayMetrics().density;
        RenderEffect blur = r < 1f ? null : RenderEffect.createBlurEffect(r, r, Shader.TileMode.CLAMP);
        ViewGroup root = sBlurHost != null ? sBlurHost
                : page.getParent() instanceof ViewGroup ? (ViewGroup) page.getParent() : null;
        if (root == null) return;
        for (int i = 0; i < root.getChildCount(); i++) {
            View v = root.getChildAt(i);
            if (v != page) v.setRenderEffect(blur);
        }
    }

    /** The page is out or the camera it opened is up. */
    static boolean busy() {
        return sOpened || sPage != null;
    }

    /** The screen went off: nothing left over a lock screen nobody is looking at. */
    static void reset() {
        if (sSettle != null) sSettle.cancel();
        sOpened = false;
        remove();
    }

    private static void remove() {
        Page page = sPage;
        sPage = null;
        ViewGroup root = sBlurHost;
        sBlurHost = null;
        if (sTwin != null) {
            removeWindow(sTwin);
            sTwin = null;
        }
        if (page == null) return;
        if (page.getParent() instanceof ViewGroup) {
            root = (ViewGroup) page.getParent();
            root.removeView(page);
        } else {
            removeWindow(page);
        }
        if (root == null) return;
        for (int i = 0; i < root.getChildCount(); i++) root.getChildAt(i).setRenderEffect(null);
    }

    /** The camera page: black, rounded, the shutter and the gallery at its leading edge. */
    private static final class Page extends View {
        boolean fromRight;
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF box = new RectF();
        private final android.graphics.Path path = new android.graphics.Path();
        private final float[] radii = new float[8];

        /**
         * The screen's own corners: the outer screen reports none in its insets, and its framework
         * dimens give the two ends their own sizes (130 and 50 px on the MIX Flip), the inner
         * screen's way round: upright, the outer screen's top is the 50 px end and its bottom the
         * 130 px one; turned 180 degrees they swap back.
         */
        private float[] radii() {
            android.content.res.Resources sys = android.content.res.Resources.getSystem();
            float top = dimen(sys, "rounded_corner_radius_top"), bottom = dimen(sys, "rounded_corner_radius_bottom");
            if (top <= 0f) top = dimen(sys, "rounded_corner_radius");
            if (bottom <= 0f) bottom = top;
            if (top <= 0f) top = bottom = 44f * dp;
            if (getDisplay() != null && getDisplay().getRotation() != android.view.Surface.ROTATION_180) {
                float t = top;
                top = bottom;
                bottom = t;
            }
            for (int i = 0; i < 4; i++) radii[i] = top;
            for (int i = 4; i < 8; i++) radii[i] = bottom;
            return radii;
        }

        private static float dimen(android.content.res.Resources r, String name) {
            int id = r.getIdentifier(name, "dimen", "android");
            return id == 0 ? 0f : r.getDimension(id);
        }
        private final float dp;

        Page(View root) {
            super(root.getContext());
            dp = getResources().getDisplayMetrics().density;
            line.setStyle(Paint.Style.STROKE);
            line.setStrokeJoin(Paint.Join.ROUND);
            line.setStrokeCap(Paint.Cap.ROUND);
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            setVisibility(INVISIBLE);
        }

        @Override
        protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight();
            fill.setColor(0xFF000000);
            box.set(0, 0, w, h);
            path.reset();
            path.addRoundRect(box, radii(), android.graphics.Path.Direction.CW);
            c.drawPath(path, fill);
            float margin = 16f * dp;
            // The leading edge: the one the page comes in by, away from the lenses.
            float edge = fromRight ? margin : w - margin;
            float dir = fromRight ? 1f : -1f;
            // Shutter: a white disc inside a white ring, at the bottom.
            float r = 26f * dp;
            float cx = edge + dir * r, cy = h - margin - r;
            fill.setColor(0xFFFFFFFF);
            c.drawCircle(cx, cy, r, fill);
            fill.setColor(0xFF000000);
            c.drawCircle(cx, cy, r * 0.9f, fill);
            fill.setColor(0xFFFFFFFF);
            c.drawCircle(cx, cy, r * 0.82f, fill);
            // Gallery: a hill and a sun inside a ring, at the top.
            float g = 18f * dp;
            float gx = edge + dir * g, gy = margin + g;
            line.setColor(0xFFFFFFFF);
            line.setStrokeWidth(1.8f * dp);
            c.drawCircle(gx, gy, g, line);
            android.graphics.Path hill = new android.graphics.Path();
            hill.moveTo(gx - g * 0.72f, gy + g * 0.42f);
            hill.lineTo(gx - g * 0.35f, gy + g * 0.08f);
            hill.lineTo(gx - g * 0.05f, gy + g * 0.38f);
            hill.lineTo(gx + g * 0.3f, gy - g * 0.02f);
            hill.lineTo(gx + g * 0.72f, gy + g * 0.42f);
            c.drawPath(hill, line);
            fill.setColor(0xFFFFFFFF);
            c.drawCircle(gx + g * 0.28f, gy - g * 0.42f, g * 0.11f, fill);
        }
    }
}
