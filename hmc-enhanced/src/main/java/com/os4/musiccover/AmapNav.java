// SPDX-License-Identifier: AGPL-3.0-only
// The LiveAlert protocol is taken from zyl6932/HyperMusicCover (AmapNavScene, LiveAlertScene).
package com.os4.musiccover;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Message;
import android.os.Messenger;
import android.service.notification.StatusBarNotification;
import android.view.SurfaceControlViewHost;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.widget.FrameLayout;

/**
 * 高德's navigation map behind the lock screen. Nothing runs inside 高德: its own service draws the
 * map and hands SystemUI the surface, and its navigation notification says when to ask for it.
 * The surface sits under the shade window, so it takes no touches.
 */
public final class AmapNav {
    private AmapNav() {}

    private static final String TAG = "[MCAmap] ";
    private static final String PKG = "com.autonavi.minimap";
    private static final String SERVICE = PKG + ".immersenavi.AMapImmerseNaviService";
    /** The navigation island 高德 re-posts every second while it guides. */
    private static final int NAV_ID = 1236;
    /** SHA-256 of 高德's signing certificate: another app under its name is never bound. */
    private static final String CERT =
            "B36C0B80CB2417E7FE4C3DF01A2D163A7D8443604DD276A2BC1AB0D325102E3E";
    private static final String CARD = "536879184";
    private static final int MSG_BIND = 11, MSG_STATE = 13, MSG_UNBIND = 14, MSG_SURFACE = 21;

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static volatile boolean sEnabled;
    private static boolean sNavigating;
    private static SurfaceView sView;
    private static ViewTreeObserver sObserver;
    private static ServiceConnection sConnection;
    private static Messenger sServer;
    private static boolean sAsked;
    private static boolean sShown;
    /** Shades the top of the map so the small clock reads over a light one. */
    private static View sScrim;
    /** Holds map + scrim + AOD veil together, at the bottom of the keyguard root. */
    private static FrameLayout sSlot;
    /** Black dimmer over the map in a full-screen AOD doze. */
    private static View sVeil;
    /** Full-screen AOD detection and doze frame lifts. */
    private static AodKeep sAod;

    public static boolean wanted() {
        return sEnabled;
    }

    static void configure(boolean on) {
        sEnabled = on;
        MAIN.post(AmapNav::sync);
    }

    static void install(ClassLoader cl) {
        try {
            Class<?> listener = Xp.findClass(
                    "com.android.systemui.statusbar.notification.MiuiNotificationListener", cl);
            hookUp(listener, "onNotificationPosted", true);
            hookUp(listener, "onNotificationRemoved", false);
        } catch (Throwable t) {
            Xp.w(TAG + "notification hook failed: " + t);
        }
    }

    /** The listener inherits some of these: hooked on the class that declares them. */
    private static void hookUp(Class<?> c, String name, boolean posted) throws Throwable {
        while (c != null && java.util.Arrays.stream(c.getDeclaredMethods())
                .noneMatch(m -> m.getName().equals(name))) {
            c = c.getSuperclass();
        }
        Xp.hookAll(c, name, chain -> {
            seen(chain.getArgs().get(0), posted);
            return chain.proceed();
        });
        Xp.log(TAG + name + " on " + c.getName());
    }

    private static void seen(Object arg, boolean posted) {
        if (!(arg instanceof StatusBarNotification)) return;
        StatusBarNotification n = (StatusBarNotification) arg;
        if (n.getId() != NAV_ID || !PKG.equals(n.getPackageName())) return;
        MAIN.post(() -> {
            sNavigating = posted;
            sync();
        });
    }

    /** Brings the map's window slot up or down to match the setting and the navigation. */
    private static void sync() {
        boolean want = sEnabled && sNavigating;
        if (!want) {
            drop();
            return;
        }
        if (sView != null && sView.isAttachedToWindow()) return;
        drop();
        View c = Main.sContainer;
        View root = c == null ? null : c.getRootView();
        if (!(root instanceof ViewGroup) || !genuine(root.getContext())) return;
        Context ctx = root.getContext();
        FrameLayout slot = new FrameLayout(ctx);
        slot.setId(View.generateViewId());
        slot.setTranslationZ(-10f);
        ((ViewGroup) root).addView(slot, 0, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        SurfaceView view = new SurfaceView(ctx);
        // With an id: a view without one in a ConstraintLayout crashes SystemUI.
        view.setId(View.generateViewId());
        view.getHolder().setFormat(PixelFormat.TRANSLUCENT);
        view.setVisibility(View.INVISIBLE);
        view.setTranslationZ(-10f);
        slot.addView(view, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        View scrim = new View(ctx);
        scrim.setId(View.generateViewId());
        scrim.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0xB3000000, 0x66000000, 0}));
        scrim.setVisibility(View.INVISIBLE);
        scrim.setTranslationZ(-10f);
        slot.addView(scrim, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                Math.round(root.getResources().getDisplayMetrics().heightPixels * 0.4f)));

        // Over the map, under the system clock (the slot sits below every keyguard view): dims
        // the surface to the full-AOD brightness. It stays transparent in the lit lock screen,
        // and the map is never shown in the plain AOD, so the veil is only ever used in a doze.
        View veil = new View(ctx);
        veil.setId(View.generateViewId());
        veil.setBackgroundColor(0xFF000000);
        veil.setAlpha(0f);
        slot.addView(veil, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        sSlot = slot;
        sVeil = veil;
        sScrim = scrim;
        sView = view;
        sAod = new AodKeep(ctx, veil, () -> MAIN.post(AmapNav::applyVisibility));
        sAod.start();
        sObserver = root.getViewTreeObserver();
        sObserver.addOnPreDrawListener(PRE_DRAW);
        bind(ctx);
    }

    private static boolean genuine(Context ctx) {
        byte[] sha = new byte[CERT.length() / 2];
        for (int i = 0; i < sha.length; i++) {
            sha[i] = (byte) Integer.parseInt(CERT.substring(i * 2, i * 2 + 2), 16);
        }
        boolean ok = ctx.getPackageManager()
                .hasSigningCertificate(PKG, sha, PackageManager.CERT_INPUT_SHA256);
        if (!ok) Xp.w(TAG + "not 高德's signature, not bound");
        return ok;
    }

    private static void bind(Context ctx) {
        sConnection = new ServiceConnection() {
            @Override
            public void onServiceConnected(ComponentName name, IBinder binder) {
                sServer = new Messenger(binder);
                sAsked = false;
                if (sView != null) sView.invalidate();
            }

            @Override
            public void onServiceDisconnected(ComponentName name) {
                sServer = null;
            }
        };
        try {
            if (!ctx.bindService(new Intent().setComponent(new ComponentName(PKG, SERVICE)),
                    sConnection, Context.BIND_AUTO_CREATE)) {
                Xp.w(TAG + "bind refused");
            }
        } catch (Throwable t) {
            Xp.w(TAG + "bind failed: " + t);
        }
    }

    private static final ViewTreeObserver.OnPreDrawListener PRE_DRAW = () -> {
        SurfaceView view = sView;
        if (view == null) return true;
        if (!sAsked && sServer != null && view.getWidth() > 0 && view.getHostToken() != null) {
            sAsked = true;
            Bundle data = extras(view);
            data.putBinder("hostToken", view.getHostToken());
            send(MSG_BIND, data);
        }
        applyVisibility();
        return true;
    };

    /**
     * Lit lock screen, or a FULL-SCREEN AOD doze (the dimmed lock screen still up). The plain AOD
     * - a clock on black - hides the map: the panel is frozen and the keyguard views are dimmed
     * away, so a third-party surface cannot be shown there. Called every pre-draw while lit and
     * from the display listener while dozing (no frames are produced then).
     */
    private static void applyVisibility() {
        SurfaceView view = sView;
        if (view == null) return;
        boolean locked = !Main.sCoverMode && Main.onKeyguardNow() && Main.keyguardShowing()
                && !Main.bouncerShown();
        boolean doze = sAod != null && sAod.isDozing();
        boolean fullAod = sAod != null && sAod.isFullAod();
        boolean show = doze ? (locked && fullAod) : (locked && Main.screenOn());

        if (show != sShown) {
            sShown = show;
            view.setVisibility(show ? View.VISIBLE : View.INVISIBLE);
            if (sScrim != null) sScrim.setVisibility(show ? View.VISIBLE : View.INVISIBLE);
            Bundle data = extras(view);
            data.putInt("state", show ? 1 : 2);
            send(MSG_STATE, data);
            Xp.log(TAG + "visibility " + (show ? "show" : "hide")
                    + (doze ? " (full-aod)" : "") + " "
                    + (sAod == null ? "no-aod" : sAod.stateText()));
        }

        if (sVeil != null) {
            float target = (doze && show) ? AodKeep.DOZE_VEIL : 0f;
            if (doze) {
                // No frames are produced in DOZE_SUSPEND: set the dim immediately, no animation.
                sVeil.setAlpha(target);
            } else if (sVeil.getAlpha() != target) {
                sVeil.animate().alpha(target).setDuration(300L).start();
            }
        }
        if (sAod != null) sAod.setBeat(doze && show);
    }

    private static Bundle extras(SurfaceView view) {
        int w = view.getWidth(), h = view.getHeight();
        Bundle card = new Bundle();
        card.putString("cardKey", CARD);
        Bundle display = new Bundle();
        display.putInt("width", w);
        display.putInt("height", h);
        display.putInt("orientation", view.getResources().getConfiguration().orientation);
        // Where 高德 keeps its information, and the you-are-here box inside it.
        int bottom = Math.round(h * 0.703f);
        display.putParcelable("infoBounds", new Rect(Math.round(w * 0.052f),
                Math.round(h * 0.231f), Math.round(w * 0.948f), bottom));
        int half = Math.round(w * 50f / 1080f);
        int cy = Math.min(Math.round(h * 0.6f), bottom - half);
        display.putParcelable("criticalBounds",
                new Rect(w / 2 - half, cy - half, w / 2 + half, cy + half));
        Bundle extra = new Bundle();
        extra.putBundle("livealert.immersive.card", card);
        extra.putBundle("livealert.immersive.display", display);
        Bundle data = new Bundle();
        data.putBundle("extra", extra);
        return data;
    }

    private static final Messenger REPLIES = new Messenger(new Handler(Looper.getMainLooper(), m -> {
        if (m.what == MSG_SURFACE && sView != null) {
            SurfaceControlViewHost.SurfacePackage page = m.getData()
                    .getParcelable("SurfacePackage", SurfaceControlViewHost.SurfacePackage.class);
            if (page != null) {
                sView.setChildSurfacePackage(page);
                // Only once there is a map: a navigation 高德 draws none for keeps its clock.
                LockHold.take(LockHold.Owner.MAP, Main.screenOnCached(), "amap");
            }
            Xp.log(TAG + "map surface " + (page != null));
        }
        return true;
    }));

    private static void send(int what, Bundle data) {
        if (sServer == null) return;
        Message m = Message.obtain(null, what);
        m.setData(data);
        m.replyTo = REPLIES;
        try {
            sServer.send(m);
        } catch (Throwable t) {
            Xp.w(TAG + "send " + what + " failed: " + t);
        }
    }

    private static void drop() {
        SurfaceView view = sView;
        if (view == null) return;
        if (sAsked && view.getHostToken() != null) {
            Bundle data = new Bundle();
            data.putBinder("hostToken", view.getHostToken());
            send(MSG_UNBIND, data);
        }
        if (sObserver != null && sObserver.isAlive()) sObserver.removeOnPreDrawListener(PRE_DRAW);
        if (sConnection != null) {
            try {
                view.getContext().unbindService(sConnection);
            } catch (Throwable ignored) {
                // Never connected.
            }
        }
        if (sAod != null) {
            sAod.release();
            sAod = null;
        }
        LockHold.give(LockHold.Owner.MAP, Main.screenOnCached());
        view.clearChildSurfacePackage();
        if (sSlot != null) {
            ViewGroup slotParent = (ViewGroup) sSlot.getParent();
            if (slotParent != null) slotParent.removeView(sSlot);
        } else {
            ViewGroup scrimParent = sScrim == null ? null : (ViewGroup) sScrim.getParent();
            if (scrimParent != null) scrimParent.removeView(sScrim);
            ViewGroup parent = (ViewGroup) view.getParent();
            if (parent != null) parent.removeView(view);
        }
        sSlot = null;
        sVeil = null;
        sScrim = null;
        sView = null;
        sObserver = null;
        sConnection = null;
        sServer = null;
        sAsked = false;
        sShown = false;
    }
}
