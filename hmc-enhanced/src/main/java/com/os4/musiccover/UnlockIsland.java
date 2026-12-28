// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 Lewewe (HyperMusicCover-Enhanced, https://github.com/Lewewe/HyperMusicCover-Enhanced)
package com.os4.musiccover;

import android.animation.ValueAnimator;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.Icon;
import android.os.Bundle;
import android.view.View;
import android.view.animation.DecelerateInterpolator;
import android.widget.ImageView;
import android.widget.RemoteViews;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * The lock island (Extras, Main.sLockIsland): on the lock screen HyperOS's own Dynamic Island
 * comes out with a padlock in it; an unlock opens the padlock, and the island then goes back the
 * way the system takes any island away.
 *
 * The island is the system's, not drawn here: SystemUI posts itself a silent focus notification
 * whose island holds a padlock picture, and the opening is a few frames of that picture posted in
 * turn. Done the way HyperIsland's face unlock island does it (1812z/HyperIsland,
 * FaceUnlockFocusController, MIT): the same focus parameters, 8 frames 70ms apart, eased out.
 *
 * The face unlock icon goes: its face and ring images are clipped to nothing, so the view keeps
 * its place, its touch (tap to retry) and the OEM's own state machine. On the MIX Flip's outer
 * screen there is no island (show), and the padlock is drawn where the face icon was instead.
 */
final class UnlockIsland {

    private UnlockIsland() {
    }

    private static final String CLS_FACE =
            "com.miui.keyguard.biometrics.faceunlock.MiuiKeyguardFaceUnlockView";
    private static final String CLS_BIO_INJECTOR =
            "com.android.keyguard.injector.BiometricUnlockControllerInjector";
    private static final Rect NOTHING = new Rect();

    private static final String CHANNEL = "hmce_lock_island";
    private static final int NOTIFICATION_ID = 0x4D434C49;
    private static final long TURN_REPOST_MS = 400L;
    private static boolean sWatchingTurns;
    private static int sOrientation;
    /**
     * The iPhone's shackle flips open in about four frames at 30fps (130ms); twelve posts 20ms
     * apart, about as fast as the focus plugin inflates them, so it reads smooth.
     */
    private static final int FRAMES = 12;
    private static final long FRAME_MS = 20L;
    /** Screen on to the island: the lock screen settles first, as HyperIsland waits too. */
    private static final long WAKE_DELAY_MS = 250L;
    /** The open padlock stays this long before the island goes (about 9 frames in the video). */
    private static final long OPEN_HOLD_MS = 300L; // iPhone close-up video: 9 frames at 30fps
    /** The blur-out: five fading frames 20ms apart, then the island goes (2-3 video frames). */
    private static final int FADE_FRAMES = 6;
    /** Drawn live: the opening and the blur-out, as long as the video shows them. */
    private static final long OPEN_MS = 100L;
    private static final long FADE_MS = 100L; // 3 frames at 30fps

    private static final Set<View> sFaces = Collections.newSetFromMap(new WeakHashMap<>());
    /** Outer screen face views and the padlock drawn in place of each one's icon. */
    private static final WeakHashMap<View, Padlock> sOuter = new WeakHashMap<>();

    /** Bumped on every state change; a frame or removal from an older one is dropped. */
    private static int sGeneration;
    private static long sSequence;
    /** The island is up (closed or opening). */
    private static boolean sPosted;
    /** The padlock has been opened in this cycle. */
    private static boolean sOpened;
    /** A face or print unlocked this wake, maybe before the island was even up. */
    private static boolean sAuthed;
    private static long sAuthedAt;
    private static long sShownAt;
    /** From its views first on screen, the island is shown at least this long before it blurs out. */
    private static final long MIN_SHOWN_MS = 1200L;
    /** From its views first found until the padlock fades in on the growing island (17 Pro: ~4 frames at 30fps). */
    private static final long GROW_MS = 150L;
    private static boolean sChannelReady;
    private static final Bitmap[] sFrames = new Bitmap[FRAMES];

    static void install(ClassLoader cl) {
        try {
            Xp.hookAllConstructors(Xp.findClass(CLS_FACE, cl), chain -> {
                Object r = chain.proceed();
                View face = (View) chain.getThisObject();
                synchronized (sFaces) {
                    sFaces.add(face);
                }
                face.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
                    @Override
                    public void onViewAttachedToWindow(View v) {
                        dress(v);
                    }

                    @Override
                    public void onViewDetachedFromWindow(View v) {
                    }
                });
                face.addOnLayoutChangeListener((v, l, t, rr, b, ol, ot, or, ob) -> place(v));
                return r;
            });
        } catch (Throwable t) {
            Xp.log(Main.TAG + "lock island: no face view: " + t);
        }
        try {
            // Any biometric that unlocks opens the padlock, face or print.
            Xp.hookAllLambdas(Xp.findClass(CLS_BIO_INJECTOR, cl), "onBiometricAuthenticated", chain -> {
                Object r = chain.proceed();
                Main.main().post(UnlockIsland::authenticated);
                return r;
            });
        } catch (Throwable t) {
            Xp.log(Main.TAG + "lock island: no biometric hook: " + t);
        }
        try {
            // A face unlock that stays on the lock screen (MIX Flip) never reaches the injector.
            Xp.hookAll(Xp.findClass(CLS_FACE + "$2", cl), "onBiometricAuthenticated", chain -> {
                Object r = chain.proceed();
                if ("FACE".equals(String.valueOf(chain.getArgs().get(0)))) {
                    Main.main().post(UnlockIsland::authenticated);
                }
                return r;
            });
        } catch (Throwable t) {
            Xp.log(Main.TAG + "lock island: no face callback: " + t);
        }
        try {
            // The charging island pushes ours off and the plugin never brings it back: posted
            // again once the charging one is gone, still on a locked lock screen.
            Xp.hookAll(Xp.findClass("com.android.systemui.devicenotification.listener.DeviceNotificationListenerImpl", cl),
                    "onIslandStateChanged", chain -> {
                        Object r = chain.proceed();
                        if (Boolean.FALSE.equals(chain.getArgs().get(0)) && Boolean.TRUE.equals(chain.getArgs().get(1))
                                && Main.sLockIsland && !sAuthed && sPosted) {
                            Main.main().post(() -> {
                                if (Main.keyguardLocked()) show();
                            });
                        }
                        return r;
                    });
        } catch (Throwable t) {
            Xp.log(Main.TAG + "lock island: no charging island hook: " + t);
        }
        // The focus plugin lets only listed packages put a custom view in the island, SystemUI
        // itself not among them. Waved through for SystemUI's own package alone, unlike
        // HyperIsland's "all focus" switch, which opens it for every app.
        try {
            Xp.hookAll(Xp.findClass("com.android.systemui.shared.plugins.PluginInstance$PluginFactory", cl),
                    "createPluginContext", chain -> {
                        Object r = chain.proceed();
                        if (r instanceof Context) allowFocus(((Context) r).getClassLoader());
                        return r;
                    });
        } catch (Throwable t) {
            Xp.log(Main.TAG + "lock island: no plugin hook: " + t);
        }
    }

    private static final Set<ClassLoader> sAllowed = Collections.newSetFromMap(new WeakHashMap<>());

    private static void allowFocus(ClassLoader pl) {
        synchronized (sAllowed) {
            if (pl == null || !sAllowed.add(pl)) return;
        }
        String[][] gates = {
                {"miui.systemui.notification.NotificationSettingsManager", "canCustomFocus"},
                {"miui.systemui.notification.NotificationSettingsManager", "canShowFocus"},
                // A template island (no custom view) is checked by signature, then by Xiaomi's XMS
                // auth service, which refuses a package it doesn't know; this skips both.
                {"miui.systemui.notification.NotificationSettingsManager", "canPassXMSPermission"},
                {"miui.systemui.notification.focus.FocusNotifUtils", "canShowFocus"},
        };
        for (String[] g : gates) {
            try {
                Xp.hookAll(Class.forName(g[0], false, pl), g[1], chain -> {
                    for (Object a : chain.getArgs()) {
                        // The app's own island, the Send logs progress (LogSender).
                        if (BuildConfig.APPLICATION_ID.equals(a)) return true;
                        if (Main.sLockIsland && "com.android.systemui".equals(a)) return true;
                    }
                    return chain.proceed();
                });
                Xp.log(Main.TAG + "lock island: " + g[1] + " hooked");
            } catch (Throwable t) {
                // Not every plugin build has every gate.
            }
        }
        // A tap would expand the island into a big empty card: instead it scans the face again,
        // as a tap on the face icon it stands in for does.
        try {
            Xp.hookAll(Class.forName("miui.systemui.dynamicisland.window.content.DynamicIslandContentView", false, pl),
                    "onIslandClick", chain -> {
                        if (ours(chain.getThisObject())) {
                            bounce((View) chain.getThisObject());
                            rescan();
                            return null;
                        }
                        return chain.proceed();
                    });
            Xp.log(Main.TAG + "lock island: tap hooked");
        } catch (Throwable t) {
            Xp.log(Main.TAG + "lock island: no tap hook: " + t);
        }
        // A tablet centres an island between the status bar and the date under it, 29px down:
        // ours sits in the status bar instead, level with its icons (the user, 2026-12-07), and
        // so does the charging island on the lock screen (ChargeIsland), as the pair it is there.
        try {
            Xp.hookAll(Class.forName("miui.systemui.dynamicisland.window.content.DynamicIslandBaseContentView", false, pl),
                    "calculateBigIslandY", chain -> {
                        Object r = chain.proceed();
                        View v = (View) chain.getThisObject();
                        if (v.getResources().getConfiguration().smallestScreenWidthDp >= 600
                                && (ours(v) || lockedCharge(v))) {
                            int bar = (Integer) Xp.getObjectField(v, "statusBarHeight");
                            int h = (Integer) Xp.getObjectField(v, "islandViewHeight");
                            if (bar > h) {
                                Xp.setObjectField(v, "islandViewMarginTop", (bar - h) / 2);
                                Xp.callMethod(v, "updateMarginTop");
                            }
                        }
                        return r;
                    });
        } catch (Throwable t) {
            Xp.log(Main.TAG + "lock island: no tablet placement: " + t);
        }
    }

    /** Whether an island view is showing HyperOS's charging island over the lock screen. */
    private static boolean lockedCharge(View island) {
        try {
            Object data = Xp.callMethod(island, "getCurrentIslandData");
            return "charge".equals(Xp.callMethod(data, "getKey"))
                    && island.getContext().getSystemService(android.app.KeyguardManager.class).isKeyguardLocked();
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** Whether an island view is showing our padlock. */
    private static boolean ours(Object island) {
        try {
            Object data = Xp.callMethod(island, "getCurrentIslandData");
            Bundle x = (Bundle) Xp.callMethod(data, "getExtras");
            android.service.notification.StatusBarNotification sbn = x.getParcelable("miui.sbn");
            return sbn != null && sbn.getId() == NOTIFICATION_ID
                    && CHANNEL.equals(sbn.getNotification().getChannelId());
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** A tap swells the island out and eases it back, never dipping under 1 on the way. */
    private static void bounce(View island) {
        island.animate().cancel();
        // About the island itself: the view is the whole window, and swelling about its middle
        // threw the island up into the screen's edge.
        try {
            island.setPivotX(island.getWidth() / 2f);
            island.setPivotY((Integer) Xp.getObjectField(island, "islandViewMarginTop")
                    + (Integer) Xp.getObjectField(island, "islandViewHeight") / 2f);
        } catch (Throwable ignored) {
        }
        island.animate().scaleX(1.08f).scaleY(1.08f).setDuration(150L)
                .setInterpolator(new android.view.animation.DecelerateInterpolator())
                .withEndAction(() -> island.animate().scaleX(1f).scaleY(1f).setDuration(250L)
                        .setInterpolator(new android.view.animation.AccelerateDecelerateInterpolator()).start())
                .start();
    }

    /** The face icon's own click on the shown one: its bounce (clipped away), then a face auth. */
    private static void rescan() {
        for (View face : faces()) {
            if (!face.isShown()) continue;
            View iv = (View) Xp.getObjectField(face, "mFaceIV");
            if (iv != null) iv.performClick();
            Xp.log(Main.TAG + "lock island: tapped, face scan again");
            return;
        }
    }

    // ------------------------------------------------------------------ signals (main thread)

    /** The switch flipped. */
    static void apply() {
        Main.main().post(() -> {
            for (View face : faces()) dress(face);
            if (Main.sLockIsland && Main.keyguardLocked()) {
                show();
            } else {
                remove();
            }
        });
    }

    /** The screen is waking: the island with a closed padlock, once the lock screen is up. */
    static void wake() {
        // The setting may have been read after the face views attached, at SystemUI's start.
        for (View face : faces()) dress(face);
        if (!Main.sLockIsland) return;
        for (Padlock p : sOuter.values()) p.setOpen(0f);
        // A print in the AOD unlocks before the screen wakes: the phone is already going to the
        // desktop, so no island at all - shown now it lands unlocked and never leaves.
        boolean printFromAod = sAuthed && android.os.SystemClock.uptimeMillis() - sAuthedAt < 1000L;
        sAuthed = false;
        int gen = ++sGeneration;
        if (printFromAod) {
            Xp.log(Main.TAG + "lock island: unlocked from the AOD, not shown");
            return;
        }
        Main.main().postDelayed(() -> {
            if (gen == sGeneration && Main.keyguardLocked()) show();
        }, WAKE_DELAY_MS);
    }

    /** The screen is going off: gone at once, the AOD has its own picture. */
    static void sleep() {
        sAuthed = false;
        remove();
        for (Padlock p : sOuter.values()) p.setOpen(0f);
    }

    /** A biometric unlocked: the padlock opens and stays open until the lock screen leaves. */
    static void authenticated() {
        if (!Main.sLockIsland) return;
        for (Padlock p : sOuter.values()) p.animateOpen();
        sAuthed = true;
        sAuthedAt = android.os.SystemClock.uptimeMillis();
        if (sPosted && !sOpened) leave();
    }

    /** The lock screen is leaving: open if not yet, hold a beat, then let the island go. */
    static void leave() {
        Main.main().post(UnlockIsland::openWhenShown);
    }

    /** Opens as soon as the island's views are up; the blur-out waits for the island to have been seen. */
    private static void openWhenShown() {
        if (!sPosted || sOpened) return;
        // Views not found within 1.5s: open anyway with posted frames.
        if (!adopt() && android.os.SystemClock.uptimeMillis() - sShownAt < 1500L) {
            Main.main().postDelayed(UnlockIsland::openWhenShown, 50L);
            return;
        }
        // Its views are up before the padlock fades in; it swings open as it appears, never shown shut first.
        long grow = sShownAt + GROW_MS - android.os.SystemClock.uptimeMillis();
        if (!sLive.isEmpty() && grow > 0) {
            Main.main().postDelayed(UnlockIsland::openWhenShown, grow);
            return;
        }
        Xp.log(Main.TAG + "lock island: unlocked, opening");
        open();
        int gen = sGeneration;
        long openedAt = android.os.SystemClock.uptimeMillis();
        // Should the island still be rebuilt, its new views take the open padlock too.
        for (long at : new long[]{150L, 350L, 600L}) Main.main().postDelayed(UnlockIsland::adopt, at);
        fadeWhenSeen(gen, openedAt);
    }

    private static void fadeWhenSeen(int gen, long openedAt) {
        if (gen != sGeneration) return;
        long now = android.os.SystemClock.uptimeMillis();
        long wait = Math.max(openedAt + OPEN_MS + OPEN_HOLD_MS, sShownAt + MIN_SHOWN_MS) - now;
        if (wait > 0) Main.main().postDelayed(() -> fadeWhenSeen(gen, openedAt), wait);
        else fadeOut();
    }

    // ------------------------------------------------------------------ the island

    private static void show() {
        // The outer screen has its padlock in the face icon's place: no island there.
        for (View face : faces()) {
            if (face.isShown() && outer(face)) {
                remove();
                return;
            }
        }
        ++sGeneration;
        sOpened = false;
        sLive.clear();
        post(0f, 0f);
        sShownAt = android.os.SystemClock.uptimeMillis();
        if (sAuthed) leave();
        // Then find the padlock the island drew, to animate it in place from here on.
        for (long at : new long[]{120L, 300L, 700L, 1500L}) {
            Main.main().postDelayed(UnlockIsland::adopt, at);
        }
    }

    /**
     * The shackle swinging open: drawn live in the island's own image views when they were found,
     * at the display's frame rate; otherwise one posted frame at a time.
     */
    private static void open() {
        sOpened = true;
        int gen = ++sGeneration;
        if (adopt()) {
            ValueAnimator a = ValueAnimator.ofFloat(0f, 1f).setDuration(OPEN_MS);
            a.setInterpolator(new android.view.animation.LinearInterpolator()); // drawAt eases
            a.addUpdateListener(v -> {
                if (gen != sGeneration) return;
                float f = (float) v.getAnimatedValue();
                for (Padlock p : sLive.values()) p.setOpen(f);
            });
            a.start();
            return;
        }
        for (int i = 1; i < FRAMES; i++) {
            float step = i / (float) (FRAMES - 1); // drawAt eases its own phases
            Main.main().postDelayed(() -> {
                if (gen == sGeneration) post(step, 0f);
            }, i * FRAME_MS);
        }
    }

    /**
     * The open padlock fades out through a widening blur, as the iPhone's does once unlocked, and
     * only then is the island let go; the system's own exit only shrinks it.
     */
    private static void fadeOut() {
        int gen = ++sGeneration;
        boolean live = adopt();
        Xp.log(Main.TAG + "lock island: blur-out, live=" + live);
        if (live) {
            ArrayList<ImageView> views = new ArrayList<>(sLive.keySet());
            ValueAnimator a = ValueAnimator.ofFloat(0f, 1f).setDuration(FADE_MS);
            a.setInterpolator(new android.view.animation.LinearInterpolator());
            a.addUpdateListener(v -> {
                if (gen != sGeneration) return;
                float k = (float) v.getAnimatedValue();
                // The blur comes in fast and the alpha goes late, so it is seen blurring away.
                float blur = 1f - (1f - k) * (1f - k);
                float alpha = 1f - k * k;
                for (ImageView iv : views) {
                    iv.setAlpha(alpha);
                    float b = iv.getHeight() * 0.25f * blur;
                    iv.setRenderEffect(b < 0.5f ? null : android.graphics.RenderEffect.createBlurEffect(
                            b, b, android.graphics.Shader.TileMode.DECAL));
                }
            });
            a.addListener(new android.animation.AnimatorListenerAdapter() {
                @Override
                public void onAnimationEnd(android.animation.Animator x) {
                    if (gen == sGeneration) remove();
                }
            });
            a.start();
            return;
        }
        for (int i = 1; i <= FADE_FRAMES; i++) {
            float k = i / (float) FADE_FRAMES;
            Main.main().postDelayed(() -> {
                if (gen != sGeneration) return;
                if (k >= 1f) remove();
                else post(1f, k);
            }, (i - 1) * FRAME_MS);
        }
    }

    // ------------------------------------------------------------------ the island's own views

    /**
     * Alpha of two corner pixels of every padlock picture posted: what picks our image views out
     * on screen. Alpha, because pixels are stored premultiplied and a near-clear colour is lost.
     */
    private static final int MARK_A = 3, MARK_B = 7;
    /** The island's image views showing our picture (big and small island), each its own padlock. */
    private static final WeakHashMap<ImageView, Padlock> sLive = new WeakHashMap<>();

    /**
     * Finds the image views the island shows our picture in (the plugin runs in SystemUI's own
     * process, so its windows are ours to walk) and swaps the picture for a live padlock. True
     * while at least one attached view is drawing live.
     */
    private static boolean adopt() {
        sLive.keySet().removeIf(v -> !v.isAttachedToWindow());
        if (!sPosted) return false;
        try {
            Class<?> wmg = Class.forName("android.view.WindowManagerGlobal");
            Object g = wmg.getMethod("getInstance").invoke(null);
            String[] names = (String[]) wmg.getMethod("getViewRootNames").invoke(g);
            java.lang.reflect.Method getRoot = wmg.getMethod("getRootView", String.class);
            for (String name : names) {
                if (!name.contains("DynamicIsland")) continue;
                ArrayList<ImageView> found = new ArrayList<>();
                find((View) getRoot.invoke(g, name), found);
                if (sLive.isEmpty() && !found.isEmpty()) sShownAt = android.os.SystemClock.uptimeMillis();
                for (ImageView v : found) {
                    Padlock p = new Padlock(true);
                    p.setOpen(sOpened ? 1f : 0f);
                    v.setImageDrawable(p);
                    sLive.put(v, p);
                }
                if (!found.isEmpty()) Xp.log(Main.TAG + "lock island: drawing live in " + found.size() + " views");
            }
        } catch (Throwable t) {
            Xp.log(Main.TAG + "lock island: windows unreadable: " + t);
        }
        return !sLive.isEmpty();
    }

    private static void find(View v, ArrayList<ImageView> out) {
        if (v instanceof ImageView && v.isAttachedToWindow()) {
            Drawable d = ((ImageView) v).getDrawable();
            if (d instanceof android.graphics.drawable.BitmapDrawable) {
                Bitmap b = ((android.graphics.drawable.BitmapDrawable) d).getBitmap();
                if (b != null && b.getWidth() == 192 && b.getHeight() == 192
                        && b.getConfig() != Bitmap.Config.HARDWARE
                        && (b.getPixel(0, 0) >>> 24) == MARK_A && (b.getPixel(191, 0) >>> 24) == MARK_B) {
                    out.add((ImageView) v);
                }
            }
        }
        if (v instanceof android.view.ViewGroup) {
            android.view.ViewGroup g = (android.view.ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) find(g.getChildAt(i), out);
        }
    }

    /** Marks a padlock picture as ours; see MARK_A. */
    private static void mark(Bitmap b) {
        b.setPixel(0, 0, MARK_A << 24 | 0xFFFFFF);
        b.setPixel(191, 0, MARK_B << 24 | 0xFFFFFF);
    }

    private static void remove() {
        ++sGeneration;
        // Cancelled even when this process never posted it: one left by a SystemUI that was
        // restarted (the wallpaper switch does) would otherwise stay on top for good.
        sPosted = false;
        sOpened = false;
        Context ctx = Main.sAppCtx;
        if (ctx == null) return;
        try {
            ctx.getSystemService(NotificationManager.class).cancel(NOTIFICATION_ID);
        } catch (Throwable t) {
            Xp.log(Main.TAG + "lock island: cancel failed: " + t);
        }
    }

    /** Posts the island with the padlock open by [open], [fade] of the way into its blur-out. */
    @android.annotation.SuppressLint("NotificationPermission") // SystemUI posts with its own context and permission.
    private static void post(float open, float fade) {
        Context ctx = Main.sAppCtx;
        if (ctx == null) return;
        try {
            NotificationManager nm = ctx.getSystemService(NotificationManager.class);
            if (!sChannelReady) {
                NotificationChannel ch = new NotificationChannel(CHANNEL, "Lock island",
                        NotificationManager.IMPORTANCE_HIGH);
                ch.setShowBadge(false);
                ch.setSound(null, null);
                ch.enableVibration(false);
                ch.setLockscreenVisibility(Notification.VISIBILITY_PRIVATE);
                nm.createNotificationChannel(ch);
                sChannelReady = true;
            }
            if (!sWatchingTurns) {
                sWatchingTurns = true;
                sOrientation = ctx.getResources().getConfiguration().orientation;
                // A broadcast, not ComponentCallbacks: SystemUI's application never passes those on.
                ctx.registerReceiver(new android.content.BroadcastReceiver() {
                    @Override
                    public void onReceive(Context c, android.content.Intent i) {
                        int o = c.getResources().getConfiguration().orientation;
                        if (o == sOrientation) return;
                        sOrientation = o;
                        // The plugin drops every island on a turn and never brings ours back.
                        if (sPosted && !sOpened && Main.sLockIsland) {
                            Main.main().postDelayed(() -> {
                                if (sPosted && !sOpened && Main.keyguardLocked()) show();
                            }, TURN_REPOST_MS);
                        }
                    }
                }, new android.content.IntentFilter(android.content.Intent.ACTION_CONFIGURATION_CHANGED),
                        Context.RECEIVER_NOT_EXPORTED);
            }
            Bitmap frame = fade > 0f ? faded(fade) : frame(open);
            long seq = ++sSequence;
            String key = "miui.focus.pic_hmce_lock_" + seq;
            RemoteViews rv = new RemoteViews(BuildConfig.APPLICATION_ID, R.layout.island_lock);
            rv.setImageViewBitmap(R.id.island_lock, frame);
            Bundle pics = new Bundle();
            pics.putParcelable(key, Icon.createWithBitmap(frame));

            JSONObject pic = new JSONObject().put("type", 1).put("pic", key);
            JSONObject left = new JSONObject()
                    .put("type", 1)
                    .put("picInfo", pic)
                    .put("textInfo", new JSONObject().put("title", " ").put("showHighlightColor", false));
            // Never the system's to time out: an open padlock kept on the lock screen (face
            // unlocked, "stay on lock screen") waits for the swipe, and remove() takes it away.
            // Kept until the unlock (the user, 2026-12-07): a day, which no lock screen outlasts.
            int duration = 24 * 60 * 60;
            JSONObject island = new JSONObject()
                    .put("islandProperty", 0)
                    .put("islandPriority", 0)
                    .put("islandTimeout", duration)
                    .put("expandedTime", duration)
                    .put("bigIslandArea", new JSONObject().put("imageTextInfoLeft", left))
                    .put("smallIslandArea", new JSONObject().put("picInfo", pic));
            String param = new JSONObject()
                    .put("ticker", " ")
                    .put("isShowNotification", false)
                    // The focus plugin expands an island on its first post (islandFirstFloat) and on
                    // each update (enableFloat). The lock screen holds that back, but a frame posted
                    // as the unlock lands opened it into the big card; it never expands now.
                    .put("islandFirstFloat", false)
                    .put("enableFloat", false)
                    .put("updatable", true)
                    .put("sequence", seq)
                    .put("timeout", 1)
                    .put("param_island", island)
                    .toString();

            Notification n = new Notification.Builder(ctx, CHANNEL)
                    .setSmallIcon(android.R.drawable.ic_lock_idle_lock)
                    .setContentTitle("Unlock")
                    .setContentText("")
                    .setVisibility(Notification.VISIBILITY_PUBLIC) // secret is re-inflated on unlock, island too
                    .setOnlyAlertOnce(true)
                    .setOngoing(true)
                    .build();
            Bundle x = n.extras;
            x.putParcelable("miui.focus.rv", rv);
            x.putParcelable("miui.focus.rv.island.expand", rv);
            x.putBundle("miui.focus.pics", pics);
            x.putString("miui.focus.ticker", " ");
            x.putString("miui.focus.param.custom", param);
            x.putBoolean("miui.island.firstFloat", false);
            x.putBoolean("miui.enableFloat", false);
            x.putBoolean("show_notification", false);
            nm.notify(NOTIFICATION_ID, n);
            sPosted = true;
        } catch (Throwable t) {
            Xp.log(Main.TAG + "lock island: post failed: " + t);
        }
    }

    /** The padlock at [open], 192px square, white on clear; cached per frame. */
    private static Bitmap frame(float open) {
        int i = Math.round(open * (FRAMES - 1));
        if (Math.abs(i / (float) (FRAMES - 1) - open) > 0.001f) i = -1;
        if (i >= 0 && sFrames[i] != null) return sFrames[i];
        Bitmap b = Bitmap.createBitmap(192, 192, Bitmap.Config.ARGB_8888);
        Padlock p = new Padlock();
        // About 41% of the island's height, as on the iPhone; the body sits left of centre so the
        // flipped-open shackle still fits on its right.
        float h = 130f;
        p.drawAt(new Canvas(b), 50f, (192f - h) / 2f + 6f, h, open);
        mark(b);
        if (i >= 0) sFrames[i] = b;
        return b;
    }

    /** The open padlock [k] of the way through its blur-out: fainter, softer, a little larger. */
    private static Bitmap faded(float k) {
        Bitmap b = Bitmap.createBitmap(192, 192, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        Padlock p = new Padlock();
        float h = 130f;
        p.setAlpha(Math.round(255 * (1f - k)));
        p.blur(0.2f * h * k);
        float s = 1f + 0.1f * k;
        c.scale(s, s, 50f + 0.38f * h, 96f);
        p.drawAt(c, 50f, (192f - h) / 2f + 6f, h, 1f);
        mark(b);
        return b;
    }

    // ------------------------------------------------------------------ the face icon

    private static ArrayList<View> faces() {
        synchronized (sFaces) {
            return new ArrayList<>(sFaces);
        }
    }

    /** Clips the face icon away (or gives it back), and on the outer screen puts the padlock in. */
    private static void dress(View face) {
        boolean on = Main.sLockIsland;
        // The hint too: its "Swipe up to unlock" sits right under the island (MIX Flip, measured).
        for (String f : new String[]{"mFaceIV", "mRingIV", "mHintTV"}) {
            try {
                View iv = (View) Xp.getObjectField(face, f);
                if (iv != null) iv.setClipBounds(on ? NOTHING : null);
            } catch (Throwable ignored) {
            }
        }
        boolean outer = outer(face);
        Padlock p = sOuter.get(face);
        if (on && outer && p == null) {
            p = new Padlock();
            sOuter.put(face, p);
            face.getOverlay().add(p);
            place(face);
        } else if ((!on || !outer) && p != null) {
            face.getOverlay().remove(p);
            sOuter.remove(face);
        }
    }

    /** The outer screen's padlock over where the face image sits. */
    private static void place(View face) {
        Padlock p = sOuter.get(face);
        if (p == null) return;
        try {
            View iv = (View) Xp.getObjectField(face, "mFaceIV");
            int w = iv.getWidth(), h = iv.getHeight();
            int s = Math.round(Math.min(w, h) * 0.62f);
            int cx = iv.getLeft() + w / 2, cy = iv.getTop() + h / 2;
            p.setBounds(cx - s / 2, cy - s / 2, cx + s / 2, cy + s / 2);
        } catch (Throwable ignored) {
        }
    }

    /** Whether this face view is on the MIX Flip's outer screen, under the tiny keyguard. */
    private static boolean outer(View face) {
        for (Object v = face.getParent(); v instanceof View; v = ((View) v).getParent()) {
            if (v.getClass().getName().toLowerCase(java.util.Locale.ROOT).contains("tiny")) return true;
        }
        return false;
    }

    /**
     * A filled white padlock h tall, after the iPhone's (maintainer's screenshots and the 30fps
     * reference video): body 0.76 h wide and 0.52 h tall, shackle 0.52 h wide in a 0.11 h stroke.
     */
    static final class Padlock extends Drawable {
        private final Paint body = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint shackle = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();
        private final Path path = new Path();
        private float open;
        private ValueAnimator anim;
        /** Laid out as the posted 192px picture is, scaled to the bounds; else body-centred. */
        private final boolean picture;

        Padlock() {
            this(false);
        }

        Padlock(boolean picture) {
            this.picture = picture;
            body.setColor(0xFFFFFFFF);
            shackle.setColor(0xFFFFFFFF);
            shackle.setStyle(Paint.Style.STROKE);
            shackle.setStrokeCap(Paint.Cap.ROUND);
        }

        /** Software canvas only: a mask blur of [radius] px on both parts, none at 0. */
        void blur(float radius) {
            android.graphics.MaskFilter m = radius < 0.5f ? null
                    : new android.graphics.BlurMaskFilter(radius, android.graphics.BlurMaskFilter.Blur.NORMAL);
            body.setMaskFilter(m);
            shackle.setMaskFilter(m);
        }

        void setOpen(float f) {
            if (anim != null) anim.cancel();
            open = f;
            invalidateSelf();
        }

        void animateOpen() {
            if (anim != null) anim.cancel();
            anim = ValueAnimator.ofFloat(open, 1f).setDuration(FRAMES * FRAME_MS);
            anim.setInterpolator(new android.view.animation.LinearInterpolator());
            anim.addUpdateListener(a -> {
                open = (float) a.getAnimatedValue();
                invalidateSelf();
            });
            anim.start();
        }

        @Override
        public void draw(Canvas c) {
            Rect b = getBounds();
            if (picture) {
                int save = c.save();
                c.translate(b.left, b.top);
                c.scale(b.width() / 192f, b.height() / 192f);
                drawAt(c, 50f, 37f, 130f, open);
                c.restoreToCount(save);
                return;
            }
            float h = b.height();
            drawAt(c, b.exactCenterX() - h * 0.38f, b.top, h, open);
        }

        @Override
        public int getIntrinsicWidth() {
            return picture ? 192 : -1;
        }

        @Override
        public int getIntrinsicHeight() {
            return picture ? 192 : -1;
        }

        /**
         * The padlock with its body's left edge at [l] and its closed top at [t], [h] tall. [p]
         * runs the opening: the shackle lifts out of the body over the first third, and from a
         * fifth in turns half a turn about its right leg, seen from the front, so at the middle
         * it is edge-on (a single upright bar) and it ends hanging to the right of the body.
         */
        void drawAt(Canvas c, float l, float t, float h, float p) {
            float bw = 0.76f * h, bh = 0.52f * h, stroke = 0.11f * h, sw = 0.52f * h;
            float r = (sw - stroke) / 2f;
            float bodyTop = t + h - bh;
            float xl = l + (bw - sw) / 2f + stroke / 2f;
            float xr = l + bw - (bw - sw) / 2f - stroke / 2f;
            float liftK = easeOut(Math.min(1f, p / 0.35f));
            float rotK = easeOut(Math.max(0f, Math.min(1f, (p - 0.2f) / 0.8f)));
            float lift = 0.10f * h * liftK;
            float cos = (float) Math.cos(Math.PI * rotK);
            float arcY = t + stroke / 2f + r - lift;
            float pivotEnd = bodyTop + 0.05f * h;
            // The free leg draws up out of the body to a short stub.
            float freeEnd = pivotEnd + (arcY + 0.15f * h - pivotEnd) * liftK;
            shackle.setStrokeWidth(stroke);
            path.reset();
            path.moveTo(xr + (xl - xr) * cos, freeEnd);
            float cx = (xl + xr) / 2f;
            for (int i = 0; i <= 24; i++) {
                double a = Math.PI + Math.PI * i / 24;
                float x = cx + r * (float) Math.cos(a);
                path.lineTo(xr + (x - xr) * cos, arcY + r * (float) Math.sin(a));
            }
            path.lineTo(xr, pivotEnd);
            c.drawPath(path, shackle);
            rect.set(l, bodyTop, l + bw, t + h);
            c.drawRoundRect(rect, 0.13f * h, 0.13f * h, body);
        }

        private static float easeOut(float x) {
            return 1f - (1f - x) * (1f - x);
        }

        @Override
        public void setAlpha(int alpha) {
            body.setAlpha(alpha);
            shackle.setAlpha(alpha);
        }

        @Override
        public void setColorFilter(ColorFilter cf) {
        }

        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }
}
