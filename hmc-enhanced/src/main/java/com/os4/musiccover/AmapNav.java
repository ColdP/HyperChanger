// SPDX-License-Identifier: AGPL-3.0-only
// The LiveAlert protocol is taken from zyl6932/HyperMusicCover (AmapNavScene, LiveAlertScene).
package com.os4.musiccover;

import java.util.ArrayList;
import java.util.List;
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
import android.text.TextUtils;
import android.animation.ValueAnimator;
import android.view.animation.DecelerateInterpolator;
import android.os.Messenger;
import android.service.notification.StatusBarNotification;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.SurfaceControlViewHost;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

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
    /** Which page is on top when map and music coexist: map by default, music after tapping the card. */
    private static volatile boolean sMapPageSelected = true;
    private static TextView sBackToMapPill;
    private static boolean sPillPosLogged;
    private static float sTapX, sTapY;
    private static long sTapAt;
    private static LinearLayout sNavCard;
    private static TextView sNavPrimary;
    private static TextView sNavSecondary;
    private static String sNotifTitle = "";
    private static String sNotifText = "";
    private static String sNotifSub = "";
    private static String sLastNotifLog = "";
    private static boolean sNavCardDozeState;
    private static View sHiddenCard;
    private static View sHiddenCardParent;
    private static TextView sNavMusicBtn;
    private static ValueAnimator sTransitionAnim;
    private static boolean sTransitioning;
    /** True for the whole map->music dissolve: lyrics stay suppressed until the map is gone. */
    private static boolean sMusicReveal;
    private static ViewTreeObserver sPosObserver;
    private static View sObservedRoot;
    private static final Runnable SYNC_LOOP = new Runnable() {
        @Override public void run() {
            if (!sEnabled || !sNavigating) return;
            try { applyVisibility(); } catch (Throwable ignored) {}
            MAIN.postDelayed(this, 220L);
        }
    };

    public static boolean wanted() {
        return sEnabled;
    }

    /** True while AMap navigation is actively reported with our bundled map switch on. */
    static boolean navigationActive() {
        return sEnabled && sNavigating;
    }

    /** Called from Main when navigation is active: stay on the map page instead of stock lock. */
    static void ensureMapPage() {
        MAIN.post(new Runnable() {
            @Override
            public void run() {
                if (!navigationActive()) return;
                if (!sMapPageSelected || !sShown) switchToPage(true);
                else applyVisibility();
            }
        });
    }

    private static boolean hasMusicForSwitch() {
        try { return Main.hasMusicForNavSwitch(); } catch (Throwable ignored) { return false; }
    }

    private static void switchToMusicIfAvailable() {
        if (!hasMusicForSwitch()) return;
        if (sMapPageSelected) switchToPage(false);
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
        try {
            Xp.hookAll(LyricView.class, "onDraw", chain -> {
                if (mapOverlayActive()) return null;
                return chain.proceed();
            });
        } catch (Throwable t) {
            Xp.w(TAG + "lyric hide hook failed: " + t);
        }
    }

    /**
     * True while the map page is covering the lock screen (lyrics & media card must not draw over it).
     * Also held for the whole map->music dissolve: the map is still fading out, so releasing the
     * lyrics on frame one made them pop before the album background was revealed (reported
     * 2026-12-30). The flag clears with the transition end, in the same pass that hides the slot.
     */
    static boolean mapOverlayActive() {
        return (sMapPageSelected && sShown) || sMusicReveal;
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

    private static String extraText(android.os.Bundle b, String key) {
        if (b == null) return "";
        CharSequence cs = b.getCharSequence(key);
        if (cs == null) {
            Object o = b.get(key);
            cs = o == null ? null : String.valueOf(o);
        }
        if (cs == null) return "";
        String s = cs.toString().trim();
        return ("null".equals(s)) ? "" : s;
    }

    private static void seen(Object arg, boolean posted) {
        if (!(arg instanceof StatusBarNotification)) return;
        StatusBarNotification n = (StatusBarNotification) arg;
        if (!PKG.equals(n.getPackageName())) return;
        final boolean isMain = n.getId() == NAV_ID;
        final String title, text, sub;
        if (posted) {
            android.os.Bundle ex = n.getNotification() == null ? null : n.getNotification().extras;
            title = extraText(ex, "android.title");
            text = extraText(ex, "android.text");
            sub = extraText(ex, "android.subText");
        } else {
            title = ""; text = ""; sub = "";
        }
        MAIN.post(() -> {
            if (posted) {
                String key = n.getId() + "|" + title + "|" + text + "|" + sub;
                if (!key.equals(sLastNotifLog)) {
                    sLastNotifLog = key;
                    Xp.log(TAG + "notif id=" + n.getId() + " title=" + title + " text=" + text + " sub=" + sub);
                }
                // Prefer the island navigation notification's fields; fill blanks from other AMap posts.
                if (isMain || sNotifText.isEmpty()) {
                    if (!text.isEmpty()) sNotifText = text;
                    if (!title.isEmpty() && !"高德地图".equals(title)) sNotifTitle = title;
                    if (!sub.isEmpty()) sNotifSub = sub;
                }
            }
            if (!isMain) {
                MAIN.post(AmapNav::refreshNavCardContent);
                return;
            }
            if (posted && !sNavigating) sMapPageSelected = true;
            sNavigating = posted;
            if (!posted) {
                sNotifTitle = ""; sNotifText = ""; sNotifSub = "";
                sMapPageSelected = true;
            }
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
        // Sit just below keyguard_root_view (clock, lyrics and media card draw above us) and
        // above keyguard_background_layer (wallpaper + cover artwork). At root index 0 with
        // Z=-10 the map sat UNDER the opaque background layer and never showed in AOD or cover mode.
        int kgRootId = root.getResources().getIdentifier("keyguard_root_view", "id", "com.android.systemui");
        View kgRoot = kgRootId == 0 ? null : root.findViewById(kgRootId);
        if (kgRoot != null && kgRoot.getParent() instanceof ViewGroup) {
            ViewGroup host = (ViewGroup) kgRoot.getParent();
            host.addView(slot, host.indexOfChild(kgRoot), new ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        } else {
            ViewGroup bgLayer = CoverPush.coverLayer();
            if (bgLayer != null) bgLayer.addView(slot, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            else ((ViewGroup) root).addView(slot, 0, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }

        SurfaceView view = new SurfaceView(ctx);
        // With an id: a view without one in a ConstraintLayout crashes SystemUI.
        view.setId(View.generateViewId());
        view.getHolder().setFormat(PixelFormat.TRANSLUCENT);
        view.setVisibility(View.INVISIBLE);
        slot.addView(view, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        View scrim = new View(ctx);
        scrim.setId(View.generateViewId());
        scrim.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0xB3000000, 0x66000000, 0}));
        scrim.setVisibility(View.INVISIBLE);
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
        MAIN.removeCallbacks(SYNC_LOOP);
        MAIN.post(SYNC_LOOP);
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
    /**
     * Keep the clock's MAP owner across sleeps, AOD and wakes so LockHold.clockHeld() never drops
     * to false mid-navigation. Released only on unlock (keyguard no longer showing), navigation
     * end, or when the user switches to the music page.
     */
    private static void syncMapClockHold() {
        boolean want = sEnabled && sNavigating && sMapPageSelected && Main.keyguardShowing();
        boolean has = LockHold.heldBy(LockHold.Owner.MAP);
        if (want && !has) {
            LockHold.take(LockHold.Owner.MAP, true, "amap");
        } else if (!want && has) {
            LockHold.give(LockHold.Owner.MAP, Main.screenOnCached());
        }
    }

    private static void applyVisibility() {
        syncMapClockHold();
        SurfaceView view = sView;
        if (view == null) return;
        boolean locked = Main.onKeyguardNow() && Main.keyguardShowing() && !Main.bouncerShown();
        boolean doze = sAod != null && sAod.isDozing();
        if (sEnabled && sNavigating && locked && !sMapPageSelected && !hasMusicForSwitch()) {
            sMapPageSelected = true;
        }
        boolean show = sMapPageSelected && locked;
        if (!locked && sTransitioning) cancelTransition();

        if (sTransitioning) {
            updateOverlayWidgets(locked, doze);
            if (sAod != null) sAod.setBeat(false);
            updatePill(locked && !doze && Main.screenOn() && !sMapPageSelected && sNavigating);
            return;
        }
        int wantVis = show ? View.VISIBLE : View.INVISIBLE;
        if (view.getVisibility() != wantVis) view.setVisibility(wantVis);
        if (sScrim != null && sScrim.getVisibility() != wantVis) sScrim.setVisibility(wantVis);
        if (show != sShown) {
            sShown = show;
            Bundle data = extras(view);
            data.putInt("state", show ? 1 : 2);
            send(MSG_STATE, data);
            Xp.log(TAG + "visibility " + (show ? "show" : "hide")
                    + (doze ? " (doze)" : "") + " "
                    + (sAod == null ? "no-aod" : sAod.stateText()));
        }
        if (sVeil != null) {
            float target = (show && (doze || !Main.screenOn())) ? AodKeep.DOZE_VEIL : 0f;
            if (sVeil.getAlpha() != target) sVeil.setAlpha(target);
        }
        updateOverlayWidgets(locked, doze);
        if (sAod != null) sAod.setBeat(show && (doze || !Main.screenOn()));
        updatePill(locked && !doze && Main.screenOn() && !sMapPageSelected && sNavigating);
        if (sEnabled && sNavigating && !sMapPageSelected && locked) {
            MAIN.removeCallbacks(PILL_TICK);
            MAIN.postDelayed(PILL_TICK, 300L);
        } else {
            MAIN.removeCallbacks(PILL_TICK);
        }
    }

    private static final Runnable PILL_TICK = new Runnable() {
        @Override public void run() {
            if (sEnabled && sNavigating && !sMapPageSelected) applyVisibility();
        }
    };

    private static int dp(float v) {
        float d = sSlot != null ? sSlot.getResources().getDisplayMetrics().density : 3f;
        return Math.round(v * d);
    }

    private static GradientDrawable roundBg(int color, float radiusDp, int strokeColor) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(radiusDp));
        if (strokeColor != 0) g.setStroke(Math.max(1, dp(1f)), strokeColor);
        return g;
    }

    private static void ensureNavCard() {
        View root = Main.sContainer == null ? null : Main.sContainer.getRootView();
        if (!(root instanceof ViewGroup)) return;
        ViewGroup vg = (ViewGroup) root;
        if (sNavCard != null && sNavCard.getParent() == vg) {
            observePositionRoot(root);
            return;
        }
        if (sNavCard != null && sNavCard.getParent() instanceof ViewGroup) {
            ((ViewGroup) sNavCard.getParent()).removeView(sNavCard);
        }
        Context ctx = root.getContext();
        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setPadding(dp(20), dp(12), dp(18), dp(12));
        card.setBackground(roundBg(0xC418202C, 26f, 0x55FFFFFF));
        card.setElevation(dp(6f));
        card.setVisibility(View.GONE);

        LinearLayout col = new LinearLayout(ctx);
        col.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);

        TextView primary = new TextView(ctx);
        primary.setTextColor(0xFFFFFFFF);
        primary.setTextSize(20f);
        primary.setTypeface(primary.getTypeface(), android.graphics.Typeface.BOLD);
        primary.setMaxLines(1);
        primary.setEllipsize(TextUtils.TruncateAt.END);
        primary.setText("导航进行中");
        col.addView(primary);

        TextView secondary = new TextView(ctx);
        secondary.setTextColor(0xD9FFFFFF);
        secondary.setTextSize(13f);
        secondary.setMaxLines(1);
        secondary.setEllipsize(TextUtils.TruncateAt.END);
        secondary.setText("点按卡片切换音乐锁屏");
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sp.setMargins(0, dp(4), 0, 0);
        col.addView(secondary, sp);

        TextView musicBtn = new TextView(ctx);
        musicBtn.setText("♪ 音乐");
        musicBtn.setTextColor(0xFFFFFFFF);
        musicBtn.setTextSize(14f);
        musicBtn.setGravity(Gravity.CENTER);
        musicBtn.setBackground(roundBg(0x33FFFFFF, 18f, 0x40FFFFFF));
        musicBtn.setPadding(dp(12), dp(7), dp(12), dp(7));
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bp.setMargins(dp(10), 0, 0, 0);

        android.view.View.OnClickListener toMusic = v -> {
            if (!hasMusicForSwitch()) {
                Xp.log(TAG + "nav card music switch ignored: no music session");
                return;
            }
            Xp.log(TAG + "nav card music button clicked -> switch to music lockscreen");
            switchToPage(false);
        };
        musicBtn.setOnClickListener(toMusic);
        card.setOnClickListener(toMusic);
        // Consume touch on the card itself so keyguard never treats it as "open music app".
        android.view.View.OnTouchListener consumeTouch = (v, ev) -> {
            if (ev.getActionMasked() == MotionEvent.ACTION_UP) {
                v.performClick();
            }
            return true;
        };
        card.setOnTouchListener(consumeTouch);
        musicBtn.setOnTouchListener((v, ev) -> {
            if (ev.getActionMasked() == MotionEvent.ACTION_UP) v.performClick();
            return true;
        });

        card.addView(col, cp);
        card.addView(musicBtn, bp);

        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(96), Gravity.TOP);
        int side = Math.round(root.getWidth() > 0 ? root.getWidth() * 0.06f : 64f);
        lp.leftMargin = side;
        lp.rightMargin = side;
        lp.topMargin = Math.round((root.getHeight() > 0 ? root.getHeight() : 2400) * 0.58f);
        vg.addView(card, lp);

        sNavCard = card;
        sNavPrimary = primary;
        sNavSecondary = secondary;
        sNavMusicBtn = musicBtn;
        observePositionRoot(root);
        positionNavCard();
        Xp.log(TAG + "nav card attached to top root " + root.getClass().getSimpleName());
    }

    private static void observePositionRoot(View root) {
        if (sObservedRoot == root && sPosObserver != null && sPosObserver.isAlive()) return;
        if (sPosObserver != null && sPosObserver.isAlive()) {
            try { sPosObserver.removeOnPreDrawListener(POS_PRE_DRAW); } catch (Throwable ignored) {}
        }
        sObservedRoot = root;
        sPosObserver = root.getViewTreeObserver();
        sPosObserver.addOnPreDrawListener(POS_PRE_DRAW);
    }

    private static final ViewTreeObserver.OnPreDrawListener POS_PRE_DRAW = () -> {
        try {
            positionPill(sBackToMapPill);
            if (mapOverlayActive()) {
                positionNavCard();
            }
            if (sMapPageSelected && sEnabled && sNavigating) {
                enforceHiddenCardsOnMap();
            }
        } catch (Throwable ignored) {}
        return true;
    };

    private static void positionNavCard() {
        View card = sNavCard;
        if (card == null || !(card.getParent() instanceof ViewGroup)) return;
        ViewGroup vg = (ViewGroup) card.getParent();
        int w = vg.getWidth(), h = vg.getHeight();
        if (w <= 0 || h <= 0) return;
        ViewGroup.LayoutParams raw = card.getLayoutParams();
        if (!(raw instanceof FrameLayout.LayoutParams)) return;
        FrameLayout.LayoutParams flp = (FrameLayout.LayoutParams) raw;
        int top = Math.round(h * 0.58f);
        int side = Math.round(w * 0.06f), ch = dp(92);
        if (flp.topMargin != top || flp.leftMargin != side || flp.height != ch) {
            flp.topMargin = top; flp.leftMargin = side; flp.rightMargin = side; flp.height = ch;
            card.setLayoutParams(flp);
        }
    }

    private static void refreshNavCardContent() {
        if (sNavPrimary == null || sNavSecondary == null) return;
        String line1 = !sNotifText.isEmpty() ? sNotifText : (!sNotifTitle.isEmpty() ? sNotifTitle : "步行导航进行中");
        StringBuilder sb = new StringBuilder();
        if (!sNotifTitle.isEmpty() && !sNotifTitle.equals(line1)) sb.append(sNotifTitle);
        if (!sNotifSub.isEmpty()) {
            if (sb.length() > 0) sb.append("  ·  ");
            sb.append(sNotifSub);
        }
        boolean music = hasMusicForSwitch();
        String line2 = sb.length() > 0 ? sb.toString() : (music ? "点按卡片切换音乐锁屏" : "导航进行中");
        if (line2.equals(line1)) line2 = music ? "点按卡片切换音乐锁屏" : "导航进行中";
        sNavPrimary.setText(line1);
        sNavSecondary.setText(line2);
    }

    private static void updateOverlayWidgets(boolean locked, boolean doze) {
        ensureNavCard();
        refreshNavCardContent();
        // Keep compact navigation card visible in AOD doze as well; only hide when leaving map page.
        boolean navVisible = locked && sShown && sMapPageSelected && !sTransitioning;
        if (sNavCard != null && !sTransitioning) {
            int wantVis = navVisible ? View.VISIBLE : View.GONE;
            if (sNavCard.getVisibility() != wantVis) sNavCard.setVisibility(wantVis);
            if (sNavCard.getAlpha() != 1f) sNavCard.setAlpha(1f);
            if (sNavMusicBtn != null) {
                int mvis = hasMusicForSwitch() ? View.VISIBLE : View.GONE;
                if (sNavMusicBtn.getVisibility() != mvis) sNavMusicBtn.setVisibility(mvis);
            }
        }

        View root = Main.sContainer == null ? null : Main.sContainer.getRootView();
        View card = root != null ? findMediaCard(root) : null;
        if (sMapPageSelected && sShown && locked) {
            if (sHiddenCard != card) {
                // A detached old instance can be recycled and re-attached by the notification row;
                // restore its alpha/clip even mid-transition so the zero clip / mid alpha cannot
                // follow the reused view. An attached old card is left to the running fade.
                if (!sTransitioning || (sHiddenCard != null && !sHiddenCard.isAttachedToWindow())) {
                    restoreMediaCard();
                }
                sHiddenCard = card;
                View p = card != null && card.getParent() instanceof View ? (View) card.getParent() : null;
                if (p != null && card != null && p.getWidth() == card.getWidth() && p.getHeight() == card.getHeight()) {
                    sHiddenCardParent = p;
                }
            }
            if (!sTransitioning) {
                clipZero(sHiddenCardParent);
                clipZero(sHiddenCard);
            }
        } else if (!sTransitioning) {
            restoreMediaCard();
        }
        suppressForeignMapCards(mapOverlayActive() && locked && !sTransitioning);
    }

    private static View findMediaCard(View root) {
        try {
            View v = Main.findLockScreenView("mi_media_controls");
            if (v != null) return v;
        } catch (Throwable ignored) {
        }
        if (root != null) {
            int id = root.getResources().getIdentifier("mi_media_controls", "id", root.getContext().getPackageName());
            if (id != 0) return root.findViewById(id);
        }
        return null;
    }

    private static void restoreMediaCard() {
        boolean had = sHiddenCard != null || sHiddenCardParent != null || !sHiddenForeign.isEmpty();
        restoreForeignMapCards();
        restoreCardAlpha(sHiddenCard);
        unclipView(sHiddenCard);
        sHiddenCard = null;
        restoreCardAlpha(sHiddenCardParent);
        unclipView(sHiddenCardParent);
        sHiddenCardParent = null;
        if (had) Xp.log(TAG + "restore media card alpha/clip");
    }

    // --- Suppress native focus-notification / transit RemoteViews card via empty clipBounds ---
    // Clipping to a 0x0 rect hides background, text and arrow inside the RenderNode without
    // touching alpha, so OEM pre-draw alpha animations can never fight us (no per-frame flicker).
    private static final android.graphics.Rect ZERO_CLIP = new android.graphics.Rect(0, 0, 0, 0);
    private static final List<View> sHiddenForeign = new ArrayList<>();
    private static final java.util.Map<View, android.graphics.Rect> sOrigClips =
            new java.util.HashMap<>();
    // Alpha written by the map<->music cross-fade. The fade leaves the card at 0 on map entry
    // and at 1 on music entry; a cancelled transition must be able to put it back to the OEM value.
    private static final java.util.Map<View, Float> sAlphaOrig = new java.util.WeakHashMap<>();

    private static void saveCardAlpha(View v) {
        if (v == null || sAlphaOrig.containsKey(v)) return;
        try { sAlphaOrig.put(v, v.getAlpha()); } catch (Throwable ignored) {}
    }

    private static void restoreCardAlpha(View v) {
        if (v == null) return;
        Float orig = sAlphaOrig.remove(v);
        try {
            float target = orig != null ? orig : 1f;
            if (v.getAlpha() != target) v.setAlpha(target);
        } catch (Throwable ignored) {}
    }

    private static void clipZero(View v) {
        if (v == null || !v.isAttachedToWindow()) return;
        if (!sOrigClips.containsKey(v)) {
            android.graphics.Rect cur = v.getClipBounds();
            // An already-empty clip is not a real OEM crop: remember null so restore clears it.
            sOrigClips.put(v, (cur == null || cur.isEmpty()) ? null : new android.graphics.Rect(cur));
        }
        android.graphics.Rect cb = v.getClipBounds();
        if (cb == null || !cb.isEmpty()) v.setClipBounds(ZERO_CLIP);
    }

    private static void unclipView(View v) {
        if (v == null || !sOrigClips.containsKey(v)) return;
        android.graphics.Rect orig = sOrigClips.remove(v);
        try {
            android.graphics.Rect cb = v.getClipBounds();
            // Restore even when detached: the same View instance can be recycled and re-attached
            // by the notification row / keyguard, and a leftover 0x0 clip would hide the card until
            // SystemUI restarts. setClipBounds on a detached View is retained for re-attach.
            if (cb != null && cb.isEmpty()) v.setClipBounds(orig);
        } catch (Throwable ignored) {}
    }

    private static void suppressForeignMapCards(boolean mapPage) {
        if (!mapPage) {
            restoreForeignMapCards();
            return;
        }
        View c = Main.sContainer;
        View root = c == null ? null : c.getRootView();
        if (!(root instanceof ViewGroup)) return;
        int sh = root.getHeight() > 0 ? root.getHeight()
                : root.getResources().getDisplayMetrics().heightPixels;
        int sw = root.getWidth() > 0 ? root.getWidth()
                : root.getResources().getDisplayMetrics().widthPixels;
        List<View> found = new ArrayList<>();
        try { collectForeignCards(root, found, sh, sw); } catch (Throwable ignored) {}
        for (int i = sHiddenForeign.size() - 1; i >= 0; i--) {
            View v = sHiddenForeign.get(i);
            boolean keep = false;
            for (View f : found) if (f == v) { keep = true; break; }
            if (!keep || v == null || !v.isAttachedToWindow()) {
                unclipView(v);
                sHiddenForeign.remove(i);
            }
        }
        for (View v : found) {
            if (v == null) continue;
            if (!sHiddenForeign.contains(v)) sHiddenForeign.add(v);
            clipZero(v);
        }
        enforceHiddenCardsOnMap();
    }

    private static void restoreForeignMapCards() {
        for (View v : sHiddenForeign) unclipView(v);
        sHiddenForeign.clear();
    }

    private static void enforceHiddenCardsOnMap() {
        try {
            clipZero(sHiddenCard);
            clipZero(sHiddenCardParent);
            for (View v : sHiddenForeign) clipZero(v);
        } catch (Throwable ignored) {}
    }

    private static void collectForeignCards(View v, List<View> out, int sh, int sw) {
        if (v == null || v == sSlot || v == sNavCard || v == sBackToMapPill
                || v == sHiddenCard || v == sHiddenCardParent) return;
        if (v.getVisibility() != View.VISIBLE && !sHiddenForeign.contains(v)) return;
        String entry = "";
        try {
            if (v.getId() != View.NO_ID) {
                entry = v.getResources().getResourceEntryName(v.getId()).toLowerCase();
            }
        } catch (Throwable ignored) {}
        if (entry.contains("clock") || entry.contains("status_bar")) return;
        String cls = v.getClass().getSimpleName();
        String clsL = cls.toLowerCase();
        int[] loc = new int[2];
        v.getLocationOnScreen(loc);
        boolean inLowerArea = loc[1] > sh * 0.28f && v.getHeight() > 0 && v.getHeight() < sh * 0.45f;
        boolean wideEnough = v.getWidth() > sw * 0.42f;
        boolean looksFocus = inLowerArea && wideEnough && (
                entry.contains("mc_transit_focus") || entry.contains("focus_notification")
                || entry.contains("focusnotification") || entry.contains("lockscreen_focus")
                || entry.contains("island_notification") || entry.contains("focus_card")
                || clsL.contains("focusnotification") || cls.contains("FocusNotification")
                || cls.contains("NotificationRow"));
        if (looksFocus) {
            View target = v;
            int hops = 0;
            while (hops < 4 && target.getParent() instanceof ViewGroup) {
                ViewGroup p = (ViewGroup) target.getParent();
                if (p == sSlot) break;
                String pEntry = "";
                try {
                    if (p.getId() != View.NO_ID) {
                        pEntry = p.getResources().getResourceEntryName(p.getId()).toLowerCase();
                    }
                } catch (Throwable ignored) {}
                if (pEntry.contains("keyguard_root") || pEntry.contains("notification_stack")
                        || pEntry.contains("notification_list") || pEntry.contains("shade")) break;
                if (p.getHeight() > 0 && p.getHeight() <= sh * 0.45f && p.getWidth() >= target.getWidth()) {
                    target = p;
                    hops++;
                } else break;
            }
            if (!out.contains(target)) out.add(target);
            return;
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                collectForeignCards(g.getChildAt(i), out, sh, sw);
            }
        }
    }

    private static void setBlur(View v, float radius, float[] lastBlur) {
        if (android.os.Build.VERSION.SDK_INT < 31 || v == null) return;
        float r = Math.max(0f, radius);
        if (lastBlur != null && Math.abs(lastBlur[0] - r) < 0.6f) return;
        if (lastBlur != null) lastBlur[0] = r;
        try {
            if (r <= 0.2f) {
                v.setRenderEffect(null);
            } else {
                v.setRenderEffect(android.graphics.RenderEffect.createBlurEffect(
                        r, r, android.graphics.Shader.TileMode.CLAMP));
            }
        } catch (Throwable ignored) {
        }
    }

    private static void cancelTransition() {
        ValueAnimator a = sTransitionAnim;
        if (a != null) {
            sTransitionAnim = null;
            a.cancel();
        }
        sTransitioning = false;
        sMusicReveal = false;
        if (sSlot != null) { sSlot.setAlpha(1f); setBlur(sSlot, 0f, null); }
        if (sBackToMapPill != null) sBackToMapPill.setAlpha(1f);
        // NOTE: do not restore the media card here. Unlock callers run updateOverlayWidgets()
        // immediately afterwards (which restores alpha/clip when unlocked), while switchToPage()
        // re-entry starts a new fade that owns the alpha. The cancelled animator's end callback is
        // skipped by the generation check, so the terminal restore lives in those callers.
    }

    /** Switch between navigation map and music lock screen with a soft blur cross-fade. */
    private static void switchToPage(final boolean toMap) {
        if (sTransitionAnim != null) cancelTransition();
        ensureNavCard();
        final FrameLayout slot = sSlot;
        final SurfaceView view = sView;
        sMapPageSelected = toMap;
        boolean locked = Main.onKeyguardNow() && Main.keyguardShowing() && !Main.bouncerShown();
        if (slot == null || view == null || !locked) {
            applyVisibility();
            return;
        }
        final View root = Main.sContainer == null ? null : Main.sContainer.getRootView();
        final View card = root != null ? findMediaCard(root) : null;
        final View cardP = card != null && card.getParent() instanceof View ? (View) card.getParent() : null;

        sTransitioning = true;
        if (toMap) {
            sShown = true;
            view.setVisibility(View.VISIBLE);
            view.setAlpha(1f);
            if (sScrim != null) sScrim.setVisibility(View.VISIBLE);
            LockHold.take(LockHold.Owner.MAP, Main.screenOnCached(), "amap");
            if (card != null) {
                sHiddenCard = card;
                if (cardP != null && cardP.getWidth() == card.getWidth() && cardP.getHeight() == card.getHeight()) {
                    sHiddenCardParent = cardP;
                }
            }
            if (sNavCard != null) {
                positionNavCard();
                sNavCard.setVisibility(View.VISIBLE);
            }
            // The "导航" chip rides on the music card: hide it immediately on map entry
            // instead of leaving it pinned over the fading card until the next sync tick.
            updatePill(false);
        } else {
            // Keep map visible over the returning music page while it blurs and dissolves out.
            view.setVisibility(View.VISIBLE);
            ensureNavCard();
            if (sNavCard != null) sNavCard.setVisibility(View.VISIBLE);
            // Keep lyrics suppressed until the map has dissolved; they are released in
            // onAnimationEnd together with the fully revealed music background.
            sMusicReveal = true;
            updatePill(true);
            if (sBackToMapPill != null) sBackToMapPill.setAlpha(0f);
        }
        final long revealStart = android.os.SystemClock.uptimeMillis();
        Xp.log(TAG + "switchToPage start toMap=" + toMap
                + " cover=" + Main.coverModeOn()
                + " lyrics=" + LockLyrics.hasLyrics()
                + " backdrop=" + CoverBackdrop.describe()
                + " card=" + (card != null) + " slot=" + (slot != null));

        ValueAnimator anim = ValueAnimator.ofFloat(0f, 1f);
        anim.setDuration(toMap ? 380L : 340L);
        anim.setInterpolator(new DecelerateInterpolator());
        final float[] lastBlur = { -1f };
        final float baseScale = 1f;
        anim.addUpdateListener(a -> {
            float t = (Float) a.getAnimatedValue();
            try {
                saveCardAlpha(card);
                saveCardAlpha(sHiddenCardParent);
                if (toMap) {
                    slot.setAlpha(t);
                    slot.setScaleX(baseScale + (1f - t) * 0.04f);
                    slot.setScaleY(baseScale + (1f - t) * 0.04f);
                    setBlur(slot, (1f - t) * 34f, lastBlur);
                    if (card != null) card.setAlpha(1f - t);
                    if (sHiddenCardParent != null) sHiddenCardParent.setAlpha(1f - t);
                    if (sNavCard != null) sNavCard.setAlpha(Math.max(0f, (t - 0.15f) / 0.85f));
                } else {
                    slot.setAlpha(1f - t);
                    slot.setScaleX(baseScale + t * 0.04f);
                    slot.setScaleY(baseScale + t * 0.04f);
                    setBlur(slot, t * 30f, lastBlur);
                    if (card != null) card.setAlpha(t);
                    if (sHiddenCardParent != null) sHiddenCardParent.setAlpha(t);
                    if (sNavCard != null) sNavCard.setAlpha(1f - t);
                    if (sBackToMapPill != null) sBackToMapPill.setAlpha(t);
                }
            } catch (Throwable ignored) {}
        });
        anim.addListener(new android.animation.AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(android.animation.Animator animation) {
                if (sTransitionAnim != anim) return;
                sTransitionAnim = null;
                sTransitioning = false;
                sMusicReveal = false;
                slot.setAlpha(1f);
                slot.setScaleX(1f);
                slot.setScaleY(1f);
                setBlur(slot, 0f, null);
                if (sBackToMapPill != null) {
                    sBackToMapPill.setAlpha(1f);
                    if (toMap) sBackToMapPill.setVisibility(View.GONE);
                }
                restoreMediaCard();
                applyVisibility();
                Xp.log(TAG + "switchToPage end toMap=" + toMap
                        + " cost=" + (android.os.SystemClock.uptimeMillis() - revealStart) + "ms"
                        + " cover=" + Main.coverModeOn()
                        + " lyrics=" + LockLyrics.hasLyrics()
                        + " backdrop=" + CoverBackdrop.describe());
            }
        });
        sTransitionAnim = anim;
        anim.start();
    }

    private static void updatePill(boolean want) {
        View root = Main.sContainer == null ? null : Main.sContainer.getRootView();
        if (!(root instanceof ViewGroup)) return;
        if (!want) {
            if (sBackToMapPill != null && sBackToMapPill.getVisibility() != View.GONE) {
                sBackToMapPill.setVisibility(View.GONE);
            }
            sPillPlaced = false;
            Main.reserveCardTitleRight(0);
            return;
        }
        if (sBackToMapPill == null || sBackToMapPill.getParent() != root) {
            if (sBackToMapPill != null && sBackToMapPill.getParent() instanceof ViewGroup) {
                ((ViewGroup) sBackToMapPill.getParent()).removeView(sBackToMapPill);
            }
            Context ctx = root.getContext();
            TextView pill = new TextView(ctx);
            pill.setText("导航");
            pill.setTextColor(0xFFFFFFFF);
            pill.setTextSize(13f);
            pill.setTypeface(pill.getTypeface(), android.graphics.Typeface.BOLD);
            pill.setGravity(Gravity.CENTER);
            // Same frosted-white chip language as the map page "♪ 音乐" button, so it blends
            // into the translucent music card instead of reading as a separate dark solid block.
            pill.setBackground(roundBg(0x33FFFFFF, 18f, 0x40FFFFFF));
            pill.setElevation(dp(2f));
            pill.setPadding(dp(12), dp(6), dp(12), dp(6));
            pill.setClickable(true);
            pill.setOnClickListener(v -> {
                Xp.log(TAG + "map page selected from nav pill (blur transition)");
                switchToPage(true);
            });
            pill.setOnTouchListener((v, ev) -> {
                if (ev.getActionMasked() == MotionEvent.ACTION_UP) v.performClick();
                return true;
            });
            ((ViewGroup) root).addView(pill, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            sBackToMapPill = pill;
            observePositionRoot(root);
            pill.post(() -> positionPill(pill));
        }
        TextView pill = sBackToMapPill;
        pill.bringToFront();
        if (pill.getVisibility() != View.VISIBLE) pill.setVisibility(View.VISIBLE);
        positionPill(pill);
    }

    private static boolean sPillPlaced;

    /** Place the nav switch pill inside the title row at the top-right of the music media card. */
    private static void positionPill(TextView pill) {
        if (pill == null || pill.getVisibility() != View.VISIBLE || !(pill.getParent() instanceof View)) return;
        View parent = (View) pill.getParent();
        if (parent.getWidth() <= 0 || pill.getWidth() <= 0) return;
        View card = findMediaCard(parent);
        float px, py;
        int[] pxy = new int[2];
        parent.getLocationOnScreen(pxy);
        if (card != null && card.getHeight() > dp(80) && card.getWidth() > 0) {
            int[] cxy = new int[2];
            card.getLocationOnScreen(cxy);
            px = (cxy[0] - pxy[0]) + card.getWidth() - pill.getWidth() - dp(12f);
            py = (cxy[1] - pxy[1]) + dp(12f);
            sPillPlaced = true;
            // Reserve the title's trailing space so the song name never runs under the pill.
            Main.reserveCardTitleRight(pill.getWidth() + dp(22f));
        } else {
            // The card is temporarily missing (rebind): never float at 58% height, which is the
            // lyric zone. Hide until the card is back; keep the last good position otherwise.
            if (!sPillPlaced) {
                pill.setVisibility(View.GONE);
                Main.reserveCardTitleRight(0);
            }
            return;
        }
        if (Math.abs(pill.getX() - px) > 0.5f || Math.abs(pill.getY() - py) > 0.5f) {
            pill.setX(px);
            pill.setY(py);
            if (!sPillPosLogged) {
                sPillPosLogged = true;
                Xp.log(TAG + "nav pill placed at " + px + "," + py + " cardFound=" + (card != null));
            }
        }
    }

    static void onShadeTouch(MotionEvent ev) {
        try {
            if (ev == null || !(sEnabled && sMapPageSelected && sShown)) return;
            int act = ev.getActionMasked();
            if (act == MotionEvent.ACTION_DOWN) {
                sTapX = ev.getRawX();
                sTapY = ev.getRawY();
                sTapAt = android.os.SystemClock.uptimeMillis();
            } else if (act == MotionEvent.ACTION_UP && sTapAt > 0L) {
                long dt = android.os.SystemClock.uptimeMillis() - sTapAt;
                sTapAt = 0L;
                float x = ev.getRawX(), y = ev.getRawY();
                if (dt > 600L || Math.hypot(x - sTapX, y - sTapY) > 36f) return;
                View root = Main.sContainer == null ? null : Main.sContainer.getRootView();
                if (root == null) return;
                View card = findMediaCard(root);
                if (card == null || !hasMusicForSwitch()) return;
                // Include the card's container bounds if its direct parent wraps it tightly.
                View bounds = (card.getParent() instanceof ViewGroup && ((View) card.getParent()).getHeight() > card.getHeight())
                        ? (View) card.getParent() : card;
                int[] xy = new int[2];
                bounds.getLocationOnScreen(xy);
                // Exclude the transport button row (bottom 26% of the card).
                float top = xy[1], bottom = xy[1] + bounds.getHeight();
                float buttonsTop = top + (bottom - top) * 0.74f;
                if (x >= xy[0] && x <= xy[0] + bounds.getWidth() && y >= top && y <= buttonsTop) {
                    Xp.log(TAG + "music area tapped over map -> switch to music page");
                    MAIN.post(() -> switchToPage(false));
                }
            }
        } catch (Throwable ignored) {
        }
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
                // Only once there is a map and the map page is selected.
                if (sMapPageSelected) LockHold.take(LockHold.Owner.MAP, Main.screenOnCached(), "amap");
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
        MAIN.removeCallbacks(PILL_TICK);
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
        if (sBackToMapPill != null) {
            if (sBackToMapPill.getParent() instanceof ViewGroup) {
                ((ViewGroup) sBackToMapPill.getParent()).removeView(sBackToMapPill);
            }
            sBackToMapPill = null;
            sPillPlaced = false;
            Main.reserveCardTitleRight(0);
        }
        sTapAt = 0L;
        MAIN.removeCallbacks(SYNC_LOOP);
        cancelTransition();
        if (sPosObserver != null && sPosObserver.isAlive()) {
            try { sPosObserver.removeOnPreDrawListener(POS_PRE_DRAW); } catch (Throwable ignored) {}
        }
        sPosObserver = null;
        sObservedRoot = null;
        sNavMusicBtn = null;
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
        restoreMediaCard();
        if (sNavCard != null && sNavCard.getParent() instanceof ViewGroup) {
            ((ViewGroup) sNavCard.getParent()).removeView(sNavCard);
        }
        sNavCard = null;
        sNavPrimary = null;
        sNavSecondary = null;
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
