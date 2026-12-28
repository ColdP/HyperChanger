// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 zyl6932 (HyperMusicCover, https://github.com/zyl6932/HyperMusicCover)
// Modifications Copyright (C) 2026 Lewewe (HyperMusicCover-Enhanced, https://github.com/Lewewe/HyperMusicCover-Enhanced)
package com.os4.musiccover;

import android.content.Context;
import android.graphics.PixelFormat;
import android.util.Log;
import android.view.View;
import android.view.WindowManager;

/**
 * The window the HDR highlight is drawn in.
 *
 * The lyrics themselves stay in the lock screen's own foreground layer, with their Xiaomi glass
 * material, exactly as they do with the highlight off: a separate window containing the glass
 * loses MIUI's blur registration when the keyguard goes away on unlock, leaving the glyphs drawn
 * but blended to nothing. Only the extended-range highlight needs the window (its color mode is
 * whole-window), so the window holds a plain overlay view that redraws just the glowing pass,
 * aligned to the lyric view in the keyguard tree.
 */
final class LyricWindow {
    private static final String TAG = "MC lyricwin";

    /**
     * How far above SDR white the window may go: exactly what the text asks for
     * (`LyricView.HDR_GAIN` is 3), and no more. The request is the *display's* ceiling as well,
     * and SurfaceFlinger picks 5.00 on this panel when nothing is asked for.
     */
    private static final float HDR_HEADROOM = 3f;

    private static LyricView sSource;
    private static View sRoot;
    private static WindowManager sWm;
    private static WindowManager.LayoutParams sLp;
    private static boolean sHdr;

    private LyricWindow() {
    }

    static boolean active() {
        return sRoot != null;
    }

    /** Brings the HDR overlay window up over [source], aligned to it every frame. */
    static void add(View anchor, LyricView source) {
        if (sRoot != null && sSource == source) return;
        remove();
        if (anchor == null || anchor.getWindowToken() == null || source == null) return;
        try {
            Context ctx = anchor.getContext().getApplicationContext();
            WindowManager wm = (WindowManager) ctx.getSystemService(Context.WINDOW_SERVICE);
            if (wm == null) {
                Xp.log(TAG + "no WindowManager");
                return;
            }
            LyricHdrOverlay overlay = new LyricHdrOverlay(ctx, source);
            final WindowManager.LayoutParams lp = layoutParams(anchor);
            sHdr = LockLyrics.hdrWanted();
            colourMode(lp, sHdr);
            wm.addView(overlay, lp);
            sSource = source;
            sRoot = overlay;
            sWm = wm;
            sLp = lp;
            source.setHdrOverlay(overlay);
            Xp.log(TAG + "HDR overlay window added, hdr=" + sHdr);
        } catch (Throwable t) {
            sSource = null;
            sRoot = null;
            sWm = null;
            sLp = null;
            sHdr = false;
            Xp.log(TAG + "HDR overlay window could not be added: " + Log.getStackTraceString(t));
        }
    }

    static void remove() {
        LyricView source = sSource;
        View root = sRoot;
        WindowManager wm = sWm;
        sSource = null;
        sRoot = null;
        sWm = null;
        sLp = null;
        sHdr = false;
        if (source != null) source.setHdrOverlay(null);
        if (root == null) return;
        try {
            if (wm != null) wm.removeView(root);
            Xp.log(TAG + "HDR overlay window removed");
        } catch (Throwable t) {
            Xp.w(TAG + "HDR overlay window remove failed: " + t);
        }
    }

    /**
     * The window's colour mode: on, and the canvas has room above SDR white for the glow; off,
     * and this is an ordinary SDR window - which is what the lock screen's window is either way,
     * so the media card's material never sees it.
     */
    static void setHdr(boolean on) {
        if (sRoot == null || sLp == null || sHdr == on) return;
        sHdr = on;
        colourMode(sLp, on);
        try {
            sWm.updateViewLayout(sRoot, sLp);
            Xp.log(TAG + "HDR " + (on ? "on" : "off"));
        } catch (Throwable t) {
            Xp.w(TAG + "HDR update failed: " + t);
        }
    }

    /**
     * HDR asks for headroom and gets a window whose canvas can exceed white; SDR asks for none
     * (1.0 - "extended range brightness is not being used") and puts the default back.
     */
    private static void colourMode(WindowManager.LayoutParams lp, boolean on) {
        lp.setColorMode(on
                ? android.content.pm.ActivityInfo.COLOR_MODE_HDR
                : android.content.pm.ActivityInfo.COLOR_MODE_DEFAULT);
        lp.setDesiredHdrHeadroom(on ? HDR_HEADROOM : 1f);
    }

    private static WindowManager.LayoutParams layoutParams(View anchor) {
        // A sub-window OF THE LOCK SCREEN'S, so it is composited above its parent's content and
        // goes wherever the lock screen goes.
        final WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_PANEL,
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        lp.layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
        lp.setFitInsetsTypes(0);
        lp.setTitle("MusicCoverLyrics");
        // A sub-window is admitted against its parent's window token, and a view inside the
        // lock screen carries it: without this the add is a BadTokenException.
        lp.token = anchor.getWindowToken();
        try {
            WindowManager.LayoutParams.class.getMethod("setTrustedOverlay").invoke(lp);
        } catch (Throwable t) {
            Xp.w(TAG + "setTrustedOverlay unavailable: " + t);
        }
        return lp;
    }

    /** For the probe: what this window is, in one line. */
    static String describe() {
        if (sRoot == null) return "win=down";
        return "win=up hdr=" + (sHdr ? 1 : 0) + " hw=" + (sRoot.isHardwareAccelerated() ? 1 : 0)
                + " " + sRoot.getWidth() + "x" + sRoot.getHeight()
                + " overlay=1";
    }
}
