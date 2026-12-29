// SPDX-License-Identifier: AGPL-3.0-only
package com.os4.musiccover;

import android.content.Context;
import android.hardware.display.DisplayManager;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.view.Display;
import android.view.View;

/**
 * Keeps 高德's map surface visible through a HyperOS FULL-SCREEN always-on display: the whole
 * lock screen stays up but dimmed. The panel is frozen in DOZE_SUSPEND after a while, so a beat
 * briefly takes {@link PowerManager#DRAW_WAKE_LOCK} and invalidates the veil to let one
 * composition (and 高德's remote buffer) reach the panel.
 *
 * The plain AOD (a clock on black) is deliberately not served: the keyguard views are dimmed
 * away and a third-party SurfaceView is not part of that layer, so the map stays hidden there.
 *
 * Self-contained in :hmc-enhanced (it cannot depend on the app module's ImmersiveHost), but the
 * timing and the hidden wake lock mirror the proven doze handling in HyperChanger's
 * ImmersiveHost, measured on a Xiaomi 15 Ultra / HyperOS 4.
 */
final class AodKeep {

    /** Black veil over the map while the full-screen AOD dims the lock screen. First guess, by eye. */
    static final float DOZE_VEIL = 0.6f;

    private static final long TICK_MS = 1000L;
    /** One lift holds the draw lock only this long; the lock's own timeout is the fallback. */
    private static final long LIFT_MAX_MS = 400L;
    /** Let the remote (高德) process's next buffer be composed after our invalidate. */
    private static final long LIFT_REMOTE_MS = 80L;
    /** PowerManager.DRAW_WAKE_LOCK, hidden from the SDK; SystemUI holds DEVICE_POWER. */
    private static final int DRAW_WAKE_LOCK = 0x80;

    private final Context ctx;
    private final View veil;
    private final DisplayManager dm;
    private final Runnable onChanged;
    private final Handler main = new Handler(Looper.getMainLooper());

    private boolean registered;
    private boolean dozing;
    private boolean fullAod;
    private boolean beat;
    private int lastState = Display.STATE_UNKNOWN;
    private int lifts;
    private boolean lockWarned;
    private PowerManager.WakeLock drawLock;

    private final DisplayManager.DisplayListener listener = new DisplayManager.DisplayListener() {
        @Override public void onDisplayAdded(int id) {}
        @Override public void onDisplayRemoved(int id) {}
        @Override public void onDisplayChanged(int id) {
            Display d = dm.getDisplay(Display.DEFAULT_DISPLAY);
            if (d == null || d.getDisplayId() != id) return;
            onState(d.getState());
        }
    };

    AodKeep(Context ctx, View veil, Runnable onChanged) {
        Context app = ctx.getApplicationContext();
        this.ctx = app != null ? app : ctx;
        this.veil = veil;
        this.onChanged = onChanged;
        this.dm = (DisplayManager) this.ctx.getSystemService(Context.DISPLAY_SERVICE);
    }

    void start() {
        if (registered || dm == null) return;
        try {
            dm.registerDisplayListener(listener, main);
            registered = true;
            Display d = dm.getDisplay(Display.DEFAULT_DISPLAY);
            if (d != null) onState(d.getState());
            Xp.log("[MCAmap] aod keep started state=" + stateText(lastState)
                    + " fullAod=" + fullAod);
        } catch (Throwable t) {
            Xp.w("[MCAmap] aod display listener failed: " + t);
        }
    }

    void release() {
        setBeat(false);
        if (registered && dm != null) {
            try {
                dm.unregisterDisplayListener(listener);
            } catch (Throwable ignored) {
                // Already unregistered.
            }
        }
        registered = false;
        releaseLock();
    }

    boolean isDozing() {
        return dozing;
    }

    boolean isFullAod() {
        return fullAod;
    }

    String stateText() {
        return stateText(lastState) + " doze=" + dozing + " full=" + fullAod;
    }

    private static String stateText(int st) {
        switch (st) {
            case Display.STATE_ON: return "ON";
            case Display.STATE_OFF: return "OFF";
            case Display.STATE_DOZE: return "DOZE";
            case Display.STATE_DOZE_SUSPEND: return "DOZE_SUSPEND";
            default: return "STATE_" + st;
        }
    }

    private void onState(int st) {
        if (st == lastState) return;
        int prev = lastState;
        lastState = st;
        boolean nowDoze = st == Display.STATE_DOZE || st == Display.STATE_DOZE_SUSPEND;
        boolean wasDoze = prev == Display.STATE_DOZE || prev == Display.STATE_DOZE_SUSPEND;

        if (st == Display.STATE_ON) {
            // Back to the lit lock screen: the next sleep asks the OEM again.
            fullAod = false;
        } else if (nowDoze && !wasDoze) {
            // Asked once per sleep, on the first doze frame; reflection is not per-frame.
            fullAod = fullAodOn(ctx);
            Xp.log("[MCAmap] aod enter " + stateText(st) + " fullAod=" + fullAod
                    + " secure=" + secureFullAod(ctx));
        } else if (st == Display.STATE_OFF) {
            // Proximity/pocket or a real power-off: never lift from OFF.
            setBeat(false);
        }
        dozing = nowDoze;
        Xp.log("[MCAmap] aod display " + stateText(prev) + " -> " + stateText(st)
                + " doze=" + dozing + " full=" + fullAod);
        if (onChanged != null) onChanged.run();
    }

    void setBeat(boolean on) {
        if (on == beat) return;
        beat = on;
        main.removeCallbacks(tick);
        if (on) {
            Xp.log("[MCAmap] aod beat on");
            main.post(tick);
        } else {
            Xp.log("[MCAmap] aod beat off");
            releaseLock();
        }
    }

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (!beat) return;
            lift();
            main.postDelayed(this, TICK_MS);
        }
    };

    private void lift() {
        Display d = dm == null ? null : dm.getDisplay(Display.DEFAULT_DISPLAY);
        int st = d == null ? lastState : d.getState();
        if (st == Display.STATE_OFF) return; // Pocket / screen truly off: do not wake.
        try {
            if (drawLock == null) {
                PowerManager pm = (PowerManager) ctx.getSystemService(Context.POWER_SERVICE);
                if (pm != null) {
                    drawLock = pm.newWakeLock(DRAW_WAKE_LOCK, "HyperChanger:amapAod");
                    drawLock.setReferenceCounted(false);
                }
            }
            if (drawLock != null && !drawLock.isHeld()) drawLock.acquire(LIFT_MAX_MS);
        } catch (Throwable t) {
            if (!lockWarned) {
                lockWarned = true;
                Xp.w("[MCAmap] aod draw wakelock failed (will still invalidate): " + t);
            }
        }
        if (veil != null) {
            veil.invalidate();
            // The map is drawn by 高德's process; give its next buffer a beat to be composed.
            main.postDelayed(() -> {
                if (veil != null) veil.invalidate();
            }, LIFT_REMOTE_MS);
        }
        lifts++;
        if (lifts % 5 == 0) {
            Xp.log("[MCAmap] aod lift #" + lifts + " state=" + stateText(st)
                    + " lock=" + (drawLock != null && drawLock.isHeld()));
        }
    }

    private void releaseLock() {
        if (drawLock != null) {
            try {
                if (drawLock.isHeld()) drawLock.release();
            } catch (Throwable ignored) {
                // Already released.
            }
        }
    }

    /** The OEM answer first (switch + support + doze master + wallpaper/template), Secure fallback. */
    static boolean fullAodOn(Context ctx) {
        try {
            ClassLoader cl = ctx.getClass().getClassLoader();
            Class<?> iface = Class.forName(
                    "com.miui.interfaces.keyguard.IMiuiFullAodManager", false, cl);
            Class<?> iim = Class.forName(
                    "com.miui.systemui.interfacesmanager.InterfacesImplManager", false, cl);
            Object mgr = iim.getMethod("getImpl", Class.class).invoke(null, iface);
            if (mgr != null) {
                Object on = mgr.getClass().getMethod("fullAodEnable").invoke(mgr);
                if (on instanceof Boolean) return (Boolean) on;
            }
        } catch (Throwable ignored) {
            // Fall through to the Secure settings.
        }
        return secureFullAod(ctx);
    }

    private static boolean secureFullAod(Context ctx) {
        if (ctx == null) return false;
        try {
            return Settings.Secure.getInt(ctx.getContentResolver(), "full_screen_aod_on", 0) == 1
                    && Settings.Secure.getInt(ctx.getContentResolver(), "full_screen_aod_support", 0) == 1;
        } catch (Throwable t) {
            return false;
        }
    }
}
