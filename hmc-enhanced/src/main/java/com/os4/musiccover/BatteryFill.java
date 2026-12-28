// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 Lewewe (HyperMusicCover-Enhanced, https://github.com/Lewewe/HyperMusicCover-Enhanced)
package com.os4.musiccover;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.Xfermode;
import android.graphics.Path;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * Battery fill (Extras, Main.sBatteryFill): HyperOS's number-in-the-battery icon keeps its level
 * fill but drops the number, as iOS 27 draws it; while charging the bolt sits inside the battery
 * instead of beside it.
 *
 * MiuiHollowBatteryMeterIconView draws the fill as bitmaps, then the number twice: punched out
 * with a CLEAR paint, then painted with textPaint. Both paints draw with DST for the frame, so
 * nothing of the number lands. MiuiBatteryMeterView shows its own bolt view beside the icon.
 * In Control Center's status bar (layout tag 6) the level shows as a number beside it, in the
 * meter's own percent view, which only style 3 shows otherwise.
 */
final class BatteryFill {

    private BatteryFill() {
    }

    private static final String PKG = "com.android.systemui.statusbar.views.";
    private static final Xfermode KEEP = new PorterDuffXfermode(PorterDuff.Mode.DST);

    private static final Set<View> sIcons = Collections.newSetFromMap(new WeakHashMap<>());
    private static final Set<View> sMeters = Collections.newSetFromMap(new WeakHashMap<>());

    static void install(ClassLoader cl) {
        try {
            Xp.hookAll(Xp.findClass(PKG + "MiuiHollowBatteryMeterIconView", cl), "onDraw", chain -> {
                View icon = (View) chain.getThisObject();
                sIcons.add(icon);
                if (!Main.sBatteryFill) return chain.proceed();
                Paint text = (Paint) Xp.getObjectField(icon, "textPaint");
                Paint hollow = (Paint) Xp.getObjectField(icon, "hollowTextPaint");
                Xfermode t = text.getXfermode(), h = hollow.getXfermode();
                text.setXfermode(KEEP);
                hollow.setXfermode(KEEP);
                Canvas c = (Canvas) chain.getArgs().get(0);
                Fade f = sFades.get(icon);
                float p = f == null ? 1f : Math.min(1f, (SystemClock.uptimeMillis() - f.start) / (float) FADE_MS);
                if (p >= 1f) sFades.remove(icon);
                // Mid fade the new look draws in a layer of its own at p, the old picture over it.
                int save = p < 1f ? c.saveLayerAlpha(0, 0, icon.getWidth(), icon.getHeight(), Math.round(255 * p)) : -1;
                Object r;
                try {
                    r = chain.proceed();
                } finally {
                    text.setXfermode(t);
                    hollow.setXfermode(h);
                }
                if (Boolean.TRUE.equals(Xp.getObjectField(icon, "charging")) || Boolean.TRUE.equals(Xp.getObjectField(icon, "quickCharging"))) {
                    bolt(icon, c, tint(icon, text.getColor()));
                }
                if (save >= 0) {
                    c.restoreToCount(save);
                    Paint old = new Paint(Paint.FILTER_BITMAP_FLAG);
                    old.setAlpha(Math.round(255 * (1f - p)));
                    c.drawBitmap(f.old, 0, 0, old);
                    icon.postInvalidateOnAnimation();
                }
                return r;
            });
            Class<?> meterCls = Xp.findClass(PKG + "MiuiBatteryMeterView", cl);
            // Each state the meter hands its icon, and the icon fields it lands in, in order.
            String[][] states = {
                    {"onChargeStateChanged", "charging", "quickCharging"},
                    {"onPowerSaveChanged", "powerSave"},
                    {"onPerformanceModeChanged", "performanceMode"},
                    {"onBatteryLevelChanged", "level"},
            };
            for (String[] st : states) {
                Xp.hookAll(meterCls, st[0], chain -> {
                    if (Main.sBatteryFill) fadeFrom(chain.getThisObject(), st, chain.getArgs());
                    return chain.proceed();
                });
            }
            Xp.hookAll(meterCls, "updateChargeAndText", chain -> {
                Object r = chain.proceed();
                View meter = (View) chain.getThisObject();
                sMeters.add(meter);
                // Style 1 is the number-in-the-battery one, the only style with this icon.
                if (Main.sBatteryFill && (Integer) Xp.getObjectField(meter, "mBatteryStyle") == 1) {
                    ((View) Xp.getObjectField(meter, "mBatteryChargingView")).setVisibility(View.GONE);
                    if (inControlCenter(meter)) {
                        View percent = (View) Xp.getObjectField(meter, "mBatteryPercentContainer");
                        percent.setAlpha(1f);
                        percent.setVisibility(View.VISIBLE);
                        meter.requestLayout();
                    }
                }
                return r;
            });
            // The meter only measures its percent view in style 3; onLayout already puts it after the icon.
            Xp.hookAll(meterCls, "onMeasure", chain -> {
                Object r = chain.proceed();
                View meter = (View) chain.getThisObject();
                if (Main.sBatteryFill && (Integer) Xp.getObjectField(meter, "mBatteryStyle") == 1 && inControlCenter(meter)) {
                    View percent = (View) Xp.getObjectField(meter, "mBatteryPercentContainer");
                    if (percent.getVisibility() != View.GONE) {
                        int any = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED);
                        percent.measure(any, any);
                        ViewGroup.MarginLayoutParams lp = (ViewGroup.MarginLayoutParams) percent.getLayoutParams();
                        Xp.callMethod(meter, "setMeasuredDimension",
                                meter.getMeasuredWidth() + percent.getMeasuredWidth() + lp.leftMargin + lp.rightMargin,
                                Math.max(meter.getMeasuredHeight(), percent.getMeasuredHeight() + meter.getPaddingTop() + meter.getPaddingBottom()));
                    }
                }
                return r;
            });
            // The bolt takes its colour from the percent view, which this retints; redraw it after.
            Xp.hookAll(meterCls, "onDarkChangedInternal", chain -> {
                Object r = chain.proceed();
                if (Main.sBatteryFill) ((View) Xp.getObjectField(chain.getThisObject(), "mHollowBatteryIconView")).invalidate();
                return r;
            });
            Xp.log(Main.TAG + "battery fill hooked");
        } catch (Throwable t) {
            Xp.log(Main.TAG + "battery fill not hooked: " + t);
        }
    }

    private static final long FADE_MS = 300;

    /** An icon crossfading from [old], what it looked like, since [start]. */
    private static final class Fade {
        final Bitmap old;
        final long start = SystemClock.uptimeMillis();

        Fade(Bitmap old) {
            this.old = old;
        }
    }

    private static final Map<View, Fade> sFades = new WeakHashMap<>();

    /** A state is about to change on the meter's icon: keep its picture to fade from. */
    private static void fadeFrom(Object meter, String[] st, java.util.List<Object> args) {
        try {
            View icon = (View) Xp.getObjectField(meter, "mHollowBatteryIconView");
            boolean same = true;
            for (int i = 1; i < st.length; i++) {
                same &= String.valueOf(Xp.getObjectField(icon, st[i])).equals(String.valueOf(args.get(i - 1)));
            }
            if (same || !icon.isShown() || icon.getWidth() <= 0 || icon.getHeight() <= 0) return;
            Bitmap b = Bitmap.createBitmap(icon.getWidth(), icon.getHeight(), Bitmap.Config.ARGB_8888);
            // Through onDraw and its hook: the fill, the bolt, a fade still running, as on screen.
            icon.draw(new Canvas(b));
            sFades.put(icon, new Fade(b));
            icon.invalidate();
        } catch (Throwable t) {
            Xp.log(Main.TAG + "battery fade: " + t);
        }
    }

    /**
     * Control Center's status bar (tag 6). Not the stand-in for the phone's status bar it slides
     * down from (5): with the number there it popped in on the first frame, while this one fades in.
     */
    private static boolean inControlCenter(Object meter) {
        return (Integer) Xp.getObjectField(meter, "mLayoutFromTag") == 6;
    }

    /**
     * The colour the other status bar icons have right now, light or dark: the meter's percent
     * text gets it on every change. [fallback] if the icon is not in a meter.
     */
    private static int tint(View icon, int fallback) {
        for (ViewParent v = icon.getParent(); v != null; v = v.getParent()) {
            if (v.getClass().getName().equals(PKG + "MiuiBatteryMeterView")) {
                return ((TextView) Xp.getObjectField(v, "mBatteryPercentView")).getCurrentTextColor();
            }
        }
        return fallback;
    }

    /** iOS 27's bolt on a unit box, x by its height: top right down to bottom left. */
    private static final float[] BOLT = {
            0.40f, 0f, 0.02f, 0.58f, 0.27f, 0.58f, 0.20f, 1f, 0.60f, 0.40f, 0.35f, 0.40f};

    /**
     * A bolt that fits snugly in the body, outline and all, in its middle (its width less the cap), with a
     * clear outline knocked out of the fill round it, as iOS 27 draws it. The view draws in a
     * layer of its own (its number is knocked out the same way), so CLEAR shows what is behind.
     */
    private static void bolt(View icon, Canvas c, int color) {
        int bodyW = icon.getWidth() - (Integer) Xp.getObjectField(icon, "batteryLevelTranX");
        // HyperOS's body is about 0.6 as tall as it is wide (MIX Flip: 64 x 38 px).
        float bodyH = Math.min(icon.getHeight(), bodyW * 0.6f);
        float h = bodyH * 0.76f; // with its outline, just inside the body
        float l = (bodyW - 0.62f * h) / 2f, t = (icon.getHeight() - h) / 2f;
        Path path = new Path();
        for (int i = 0; i < BOLT.length; i += 2) {
            float x = l + BOLT[i] * h, y = t + BOLT[i + 1] * h;
            if (i == 0) path.moveTo(x, y);
            else path.lineTo(x, y);
        }
        path.close();
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setStyle(Paint.Style.FILL_AND_STROKE);
        p.setStrokeJoin(Paint.Join.ROUND);
        p.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.CLEAR));
        p.setStrokeWidth(bodyH * 0.16f);
        c.drawPath(path, p);
        p.setXfermode(null);
        p.setColor(color);
        p.setStrokeWidth(bodyH * 0.04f); // rounds the tips a little
        c.drawPath(path, p);
    }

    /** The switch flipped: every meter re-decides its bolt, every icon redraws. */
    static void apply() {
        Main.main().post(() -> {
            for (View m : new ArrayList<>(sMeters)) {
                try {
                    m.getClass().getMethod("updateChargeAndText").invoke(m);
                } catch (Throwable t) {
                    Xp.log(Main.TAG + "battery fill refresh: " + t);
                }
            }
            for (View i : new ArrayList<>(sIcons)) i.invalidate();
        });
    }
}
