// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 Lewewe (HyperMusicCover-Enhanced, https://github.com/Lewewe/HyperMusicCover-Enhanced)
// Modifications Copyright (C) 2026 puhboo
package com.os4.musiccover;

import android.content.Intent;
import android.os.SystemClock;

/** Keep the artwork itself cached while the compact player shows the normal wallpaper. */
final class CoverBackdrop {
    private static volatile long decision;
    private static android.view.View dimLayer;
    /** The keyguard root the dim sits beside; null where the cover layer had none above it. */
    private static android.view.View dimRoot;
    private static float dimTarget = Float.NaN;
    private static boolean nativeWallpaper;

    /** Small live snapshot for diagnosing dim visibility without dumping the view tree. */
    static String describe() {
        android.view.View view = dimLayer;
        String state = "hidden=" + hidden() + " cover=" + Main.coverModeOn()
                + " locked=" + Main.keyguardLocked() + " dim=" + Main.sWallpaperDim
                + " target=" + dimTarget + " compact=" + LockLyrics.wantsCompactArtwork()
                + " lyrics=" + LockLyrics.hasLyrics() + " window=" + LockLyrics.wantsWindow();
        if (view == null) return state + " layer=none";
        state += " alpha=" + view.getAlpha() + " shown=" + view.isShown()
                + " size=" + view.getWidth() + "x" + view.getHeight();
        for (Object current = view; current instanceof android.view.View;
                current = ((android.view.View) current).getParent()) {
            android.view.View v = (android.view.View) current;
            state += " [" + v.getClass().getSimpleName() + " a=" + v.getAlpha()
                    + " vis=" + v.getVisibility() + "]";
        }
        return state;
    }

    static boolean hidden() {
        return Main.sHidePlayerBackground || Main.coverOnTapResting();
    }

    static boolean nativeWallpaperScene() {
        return Main.coverModeOn() && hidden() && LockLyrics.compactWithoutLyrics()
                && (!LockLyrics.hasLyrics() || Main.coverOnTapResting());
    }

    static void sync(boolean force) {
        syncClock();
        TinyTemplate.sync();
        updateDim();
        boolean wallpaper = nativeWallpaperScene();
        if (force || wallpaper != nativeWallpaper) {
            nativeWallpaper = wallpaper;
            StatusBarArtwork.refresh();
        }
        boolean next = hidden();
        long previous = decision;
        if (!force && previous != 0L && ((previous & 1L) != 0L) == next) return;
        long sequence = Math.max((previous >>> 1) + 1L, SystemClock.uptimeMillis());
        decision = sequence << 1 | (next ? 1L : 0L);
        Xp.log(Main.TAG + "HMCBACKDROP sync hidden=" + next + " force=" + force
                + " seq=" + sequence + " coverMode=" + Main.coverModeOn()
                + " lyrics=" + LockLyrics.hasLyrics()
                + " nav=" + AmapNav.mapOverlayActive()
                + " at=" + SystemClock.uptimeMillis());
        Intent out = CoverPush.wallpaperIntent("backdrop");
        putState(out);
        if (Main.sAppCtx != null) ProbeGuard.send(Main.sAppCtx, out);
        if (Main.sVideoWallpaper && Main.sCover != null)
            Main.sCover.setVisibility(CoverPush.videoCoverSuppressed()
                    ? android.view.View.INVISIBLE : android.view.View.VISIBLE);
    }

    private static boolean compactPlayer() {
        return LockLyrics.playerPage() && !LockLyrics.wantsAttached();
    }

    static boolean compactClockResting() {
        return Main.sClockBesideDate && hidden() && compactPlayer();
    }

    static boolean blurredCompactPlayer() {
        return !hidden() && compactPlayer();
    }

    /** The compact player can hand back the clock independently of its backdrop. */
    static void syncClock() {
        if (!Main.coverModeOn()) return;
        boolean nativeScene = nativeWallpaperScene() || compactClockResting();
        boolean held = LockHold.heldBy(LockHold.Owner.COVER);
        if (nativeScene && held) {
            LockHold.give(LockHold.Owner.COVER, Main.screenOnCached());
        } else if (!nativeScene && !held) {
            LockHold.take(LockHold.Owner.COVER, Main.screenOnCached(), "wallpaper artwork");
        }
    }

    /** Lifecycle/scene transitions own visibility, not a condition inside the cached drawing. */
    static void refreshVisibility() {
        if (dimLayer == null) return;
        int visibility = Main.keyguardLocked() ? android.view.View.VISIBLE : android.view.View.INVISIBLE;
        if (dimLayer.getVisibility() == visibility) return;
        dimLayer.setVisibility(visibility);
        Xp.d(Main.TAG + "wallpaper dim " + (visibility == android.view.View.VISIBLE ? "shown" : "hidden"));
    }

    /**
     * Unlocking fades the keyguard root out, but the dim sits beside it, not in it: it stayed
     * dark until the unlock landed and then vanished at once. Its colour follows the root's alpha
     * instead, so it fades out with the lock screen; the view's own alpha stays the dim level.
     */
    private static void followRoot() {
        android.graphics.drawable.Drawable bg = dimLayer.getBackground();
        int a = dimRoot == null ? 255 : Math.round(255 * Math.max(0f, Math.min(1f, dimRoot.getAlpha())));
        if (bg != null && bg.getAlpha() != a) bg.setAlpha(a);
    }

    private static void updateDim() {
        if (dimLayer == null && !hidden()) return;
        android.view.ViewGroup layer = CoverPush.coverLayer();
        if (layer == null) return;
        android.view.ViewGroup parent = layer;
        android.view.View below = null;
        int rootId = layer.getResources().getIdentifier("keyguard_root_view", "id", "com.android.systemui");
        // AOD scales and clips the keyguard root. A sibling covers the original wallpaper bounds.
        for (Object current = layer; rootId != 0 && current instanceof android.view.View;
                current = ((android.view.View) current).getParent()) {
            android.view.View view = (android.view.View) current;
            if (view.getId() == rootId && view.getParent() instanceof android.view.ViewGroup) {
                parent = (android.view.ViewGroup) view.getParent();
                below = view;
                break;
            }
        }
        if (dimLayer == null || dimLayer.getParent() != parent) {
            if (dimLayer != null && dimLayer.getParent() instanceof android.view.ViewGroup)
                ((android.view.ViewGroup) dimLayer.getParent()).removeView(dimLayer);
            // Keep the display list independent of lock state. A conditional draw can cache
            // an empty background while unlocked and retain it when lyrics no longer blur.
            dimLayer = new android.view.View(parent.getContext());
            dimLayer.setTag("HMCWallpaperDim");
            dimLayer.setBackgroundColor(android.graphics.Color.BLACK);
            dimLayer.setClickable(false);
            dimLayer.setImportantForAccessibility(android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            dimLayer.setAlpha(0f);
            // A fingerprint unlock from the AOD can finish after every lifecycle signal has read
            // "locked", leaving the dim over the pulled-down shade (CoolApk repro, 2026-12-03).
            // The shade redraws as it is pulled, so check there; only while the dim is showing.
            android.view.View layerRef = dimLayer;
            dimLayer.getViewTreeObserver().addOnPreDrawListener(() -> {
                if (layerRef != dimLayer) return true;
                if (layerRef.getVisibility() == android.view.View.VISIBLE && !Main.keyguardLocked()) refreshVisibility();
                followRoot();
                return true;
            });
            int index = below != null ? parent.indexOfChild(below) : parent.getChildCount();
            if (below == null) for (int i = 0; i < parent.getChildCount(); i++) {
                if (parent.getChildAt(i) instanceof CoverCardLayer) { index = i; break; }
            }
            parent.addView(dimLayer, index, new android.view.ViewGroup.LayoutParams(-1, -1));
            dimRoot = below;
            dimTarget = Float.NaN;
        }
        refreshVisibility();
        boolean dimScene = Main.coverModeOn() && (!LockLyrics.wantsCompactArtwork()
                || LockLyrics.hasLyrics() && LockLyrics.wantsWindow());
        float alpha = hidden() && dimScene ? Main.sWallpaperDim / 100f : 0f;
        if (alpha == dimTarget) return;
        dimTarget = alpha;
        dimLayer.animate().cancel();
        if (Main.screenOnCached()) dimLayer.animate().alpha(alpha).setDuration(240L).start();
        else dimLayer.setAlpha(alpha);
    }

    static void putState(Intent out) {
        long state = decision;
        out.putExtra("backdrophidden", (state & 1L) != 0L);
        out.putExtra("backdropseq", state >>> 1);
    }
}
