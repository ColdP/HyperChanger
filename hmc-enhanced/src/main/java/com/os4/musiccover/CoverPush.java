// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 zyl6932 (HyperMusicCover, https://github.com/zyl6932/HyperMusicCover)
// Modifications Copyright (C) 2026 Lewewe (HyperMusicCover-Enhanced, https://github.com/Lewewe/HyperMusicCover-Enhanced)
// Modifications Copyright (C) 2026 puhboo
package com.os4.musiccover;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.os.HandlerThread;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.util.Log;
import android.view.View;
import android.view.ViewTreeObserver;

/**
 * Getting the album art into the wallpaper, and keeping the lock wallpaper fit to take it.
 *
 * Split out of Main so that the push pipeline - compose, share the file, tell the wallpaper
 * process, and the video-wallpaper path that bypasses it - reads as one piece. Nothing here
 * decides WHETHER the cover should be on; Main does that and calls in.
 */
final class CoverPush {
    /** A cover has reached its place in this process; a restart of SystemUI forgets it. */
    private static volatile boolean sArtDelivered;

    static boolean artDelivered() {
        return sArtDelivered;
    }


    private CoverPush() {
    }

    /** Keyed on the artwork itself, so the app can re-ask as often as it likes for free. */
    private static volatile int sThumbPrint;
    private static volatile byte[] sThumbJpg;

    /**
     * The current artwork, small, as a JPEG. Runs on the receiver's thread - the main one - so
     * it stays deliberately cheap: one downscale and one encode of a picture a few hundred
     * pixels wide, and nothing at all when the artwork has not changed since the last ask.
     */
    static byte[] artThumbnail(Context ctx, int max) {
        Bitmap b = Main.albumArt(ctx);
        if (b == null) return null;
        int print = artPrint(b);
        byte[] cached = sThumbJpg;
        if (cached != null && print != 0 && print == sThumbPrint) return cached;
        try {
            int w = b.getWidth(), h = b.getHeight();
            float k = Math.min(1f, max / (float) Math.max(w, h));
            Bitmap small = k < 1f ? Bitmap.createScaledBitmap(b,
                    Math.max(1, Math.round(w * k)), Math.max(1, Math.round(h * k)), true) : b;
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            small.compress(Bitmap.CompressFormat.JPEG, 88, bos);
            if (small != b) small.recycle();
            byte[] jpg = bos.toByteArray();
            sThumbPrint = print;
            sThumbJpg = jpg;
            return jpg;
        } catch (Throwable t) {
            Xp.w(Main.TAG + "art thumbnail failed: " + t);
            return null;
        }
    }

    /**
     * Hands the album art to the wallpaper process. It cannot read the media session itself, and
     * a full-screen bitmap is far past the binder limit, so send it as a JPEG the size of the
     * screen - already composed here, where we know the screen metrics.
     *
     * Composing costs a full-screen bitmap and a multi-pass blur, so callers go through
     * pushArtAsync() rather than calling this on the main thread.
     */
    private static void pushArtToWallpaper(Context ctx, boolean on) {
        pushArtToWallpaper(ctx, on, on ? Main.albumArt(ctx) : null);
    }

    // Worker-owned original for the temporary thumbnail treatment. Never retain or recycle
    // the player's bitmap: the fallback below owns a separate software copy.
    private static Bitmap sUnsoftenedArt;
    private static int sSoftArtGen = -1;
    private static final ArtworkQualityState sAcceptedArtwork = new ArtworkQualityState();
    private static final Runnable sSoftArtFallback = new Runnable() {
        @Override public void run() {
            finishArtworkQualityWatch(Main.sAppCtx, sSoftArtGen, Main.sTrackKey);
        }
    };

    static boolean shouldSoftenArtwork(int width, int height) {
        // Only true thumbnails wait for a sharper bitmap; players publish their final artwork
        // anywhere from 360px (NetEase, KuGou) to 400px (md3music) and up, never upgraded.
        if (width <= 0 || height <= 0) return false;
        return Math.max(width, height) < 300;
    }

    /** Big enough to stop looking for a larger copy (Salt publishes 500x500, YouTube 480x270). */
    static boolean fullSizeArtwork(int width, int height) {
        return Math.max(width, height) >= 480;
    }

    private static void clearSoftArtwork() {
        Main.worker().removeCallbacks(sSoftArtFallback);
        if (sUnsoftenedArt != null && !sUnsoftenedArt.isRecycled()) {
            sUnsoftenedArt.recycle();
        }
        sUnsoftenedArt = null;
        sSoftArtGen = -1;
    }

    private static void pushArtToWallpaper(Context ctx, boolean on, Bitmap art) {
        pushArtToWallpaper(ctx, on, art, Main.sPushGen, null);
    }

    static boolean currentPush(int gen, String key) {
        return ArtworkPredictionPolicy.canPublish(gen, Main.sPushGen,
                key == null || Main.sameTrack(key, Main.sTrackKey),
                gen == sPredictedRequestGen && Main.sameTrack(key, sPredictedArtworkKey),
                Main.sameTrack(Main.sTrackKey, sPredictedOutgoingKey));
    }

    private static void pushArtToWallpaper(Context ctx, boolean on, Bitmap art,
                                           int gen, String key) {
        if (!currentPush(gen, key)) return;
        clearSoftArtwork();
        if (!on || art == null || !shouldSoftenArtwork(art.getWidth(), art.getHeight())
                || sAcceptedArtwork.accepted(key == null ? Main.sTrackKey : key,
                    artPrint(art), art.getWidth(), art.getHeight())) {
            pushRenderedArtToWallpaper(ctx, on, art, false, gen, key);
            return;
        }
        Bitmap original = null;
        Bitmap soft = null;
        try {
            original = art.copy(Bitmap.Config.ARGB_8888, false);
            // A single small-radius pass softens thumbnail edges while retaining detail.
            int smallWidth = Math.max(1, Math.min(128, original.getWidth() / 2));
            soft = CoverCompose.blur(original, smallWidth, 1, 1);
        } catch (Throwable t) {
            if (soft != null && !soft.isRecycled()) soft.recycle();
            if (original != null && !original.isRecycled()) original.recycle();
            Xp.log(Main.TAG + "thumbnail softening failed: " + t);
            pushRenderedArtToWallpaper(ctx, on, art, false, gen, key);
            return;
        }
        try {
            if (!currentPush(gen, key)) return;
            pushRenderedArtToWallpaper(ctx, true, soft, true, gen, key);
            if (!currentPush(gen, key)) return;
            sUnsoftenedArt = original;
            sSoftArtGen = gen;
            original = null;
            // Also bound late callback upgrades and manual pushes that have no polling loop.
            Main.worker().postDelayed(sSoftArtFallback, 5000L);
        } finally {
            if (soft != sUnsoftenedArt && !soft.isRecycled()) soft.recycle();
            if (original != null && !original.isRecycled()) original.recycle();
        }
    }

    private static void finishArtworkQualityWatch(Context ctx, int gen, String key) {
        if (ctx == null || gen != Main.sPushGen || !artworkRefreshActive()
                || !Main.sameTrack(key, Main.sTrackKey)
                || sSoftArtGen != gen || sUnsoftenedArt == null) return;
        Main.worker().removeCallbacks(sSoftArtFallback);
        Bitmap original = sUnsoftenedArt;
        sUnsoftenedArt = null;
        sSoftArtGen = -1;
        try {
            // Some players never publish a larger bitmap. Keep its readiness across pill entry.
            sAcceptedArtwork.accept(key, artPrint(original), original.getWidth(), original.getHeight());
            pushRenderedArtToWallpaper(ctx, true, original, false, gen, key);
        } finally {
            if (!original.isRecycled()) original.recycle();
        }
    }

    private static void pushRenderedArtToWallpaper(
            Context ctx, boolean on, Bitmap art, boolean temporaryThumbnail, int gen, String key) {
        if (!currentPush(gen, key)) return;
        long t0 = android.os.SystemClock.uptimeMillis();
        // A small private copy for an extension's backdrop (ExtensionSpectrum): the source
        // itself is recycled with the composition it feeds.
        if (on && art != null && !temporaryThumbnail) ExtensionSpectrum.noteArtwork(art, key);
        Intent out = wallpaperIntent("art");
        out.putExtra("cardmode", Main.effectiveCoverStyle().mode == CoverCardStyle.CARD);
        // The blur travels with the cover. A lyricblur broadcast is one shot - dropped, or
        // overtaken on the other side - and nothing else ever corrected it, so a song could play
        // out sharp under its lyrics. This makes every track change an agreement between the two
        // processes, and it also saves the new cover fading in sharp and frosting a beat later.
        //
        // It carries when the answer was decided as well, because this push is built on the
        // worker while the answer is decided on the main thread: a tap out of cover mode and
        // quickly back in has this push holding the answer from before the tap, and - being the
        // slow half, composed before it is sent - it reaches the wallpaper after the lyric switch
        // has said the opposite. The time is what lets that side drop the older of the two
        // instead of taking whichever arrived last. See LockLyrics.putBlurOn.
        LockLyrics.putBlurOn(out);
        CoverBackdrop.putState(out);
        // This side's half of the timeline, for `op timing` over there. See sCtTrack.
        out.putExtra("t0", Main.sCtTrack);
        out.putExtra("tskip", sSkipAt);
        out.putExtra("skipdir", sSkipDir);
        out.putExtra("tburst", Main.sCtBurst);
        out.putExtra("skips", Main.sCtSkips);
        out.putExtra("tart", Main.sCtArt);
        out.putExtra("checkms", Main.sCtCheckMs);
        out.putExtra("tries", Main.sCtTries);
        // Only a request. The wallpaper process falls back to the one-frame swap whenever it
        // does not hold both ends of the fade - after its own restart, most of all. Never with
        // the display off: the frames would be composed and uploaded into a screen nobody is
        // looking at, and the clock is not springing either.
        out.putExtra("fade", Main.sFadeWp && Main.screenOn());
        if (!on) {
            CoverCardLayer.clear();
            if (Main.sVideoWallpaper) showVideoCover(ctx, false, null, null, 0, gen, key);
            out.putExtra("off", true);
            if (CanvasHostBridge.keepPaletteBackdrop()) {
                CanvasHostBridge.backdropRetained();
                // The window keeps this very cover, so the reload the video cover's fade-out is
                // held for never comes: it sat out its whole 1.8s timeout on every tap out.
                if (Main.sVideoWallpaper) Main.main().post(
                        () -> releaseCoverFadeWait("the cover stays on the wallpaper window"));
            } else ProbeGuard.send(ctx, out);
            if (!CanvasHostBridge.keepPaletteBackdrop()) Main.sTrackKey = "";
            // Nothing behind the clock any more, so nothing to take a colour from. The repaint
            // that hands the OEM's own colours back happens with the rest of cover mode.
            // The wallpaper cover is gone, but Canvas still needs the artwork's clock palette.
            if (!CanvasHostBridge.ownsVideoBackdrop() && !CanvasHostBridge.nativeClockScene()) Main.sCoverTint = 0;
            // This branch is the single funnel for leaving cover mode - the tap, the dismissed
            // card, the release path and the cover op all end up here.
            sArtDelivered = false;
            Xp.log(Main.TAG + "pushart off");
            return;
        }
        if (art == null) { Xp.log(Main.TAG + "pushart: no album art"); return; }
        if (Main.sCoverMode && Main.effectiveCoverStyle().mode == CoverCardStyle.CARD) {
            CoverCardLayer.publish(art, temporaryThumbnail, gen, key);
        }
        if (!currentPush(gen, key)) return;
        int w = Main.sScreenW, h = Main.sScreenH;
        final boolean videoPush = Main.sVideoWallpaper;
        boolean videoSourceSent = false;
        if (Main.sWpComposes) {
            // The source goes over instead of the composed picture, and the wallpaper process
            // composes it for itself. Measured before this, on the path below: composing took
            // 27-94ms and the JPEG 47-185ms, all of it in front of the broadcast, and the other
            // side then spent 14-36ms decoding. The player's artwork is 512x512, so its raw
            // pixels are a 1MB write and no encode at all, and composing it in the wallpaper
            // process also takes that work off SystemUI while the clock is springing.
            Bitmap src = null;
            String shared = null;
            try {
                android.os.Trace.beginSection("MC push.source");
                src = CoverCompose.prepareSource(art, w);
                shared = writeSharedSource(src, w, h, Main.sBias, Main.sFullBlur);
            } catch (Throwable t) {
                Xp.w(Main.TAG + "source hand-over failed, sending the composed JPEG instead: " + t);
            } finally {
                android.os.Trace.endSection();
            }
            if (shared != null) {
                if (!currentPush(gen, key)) {
                    if (src != null && src != art) src.recycle();
                    return;
                }
                out.putExtra("src", shared);
                if (videoPush) out.putExtra("vfade", Main.sVideoFade);
                out.putExtra("tsent", android.os.SystemClock.uptimeMillis());
                ProbeGuard.send(ctx, out);
                if (videoPush) {
                    // Start the wallpaper engine alongside the local fade, before full-screen JPEG.
                    videoSourceSent = true;
                    if (src != art) src.recycle();
                } else {
                    long sent = android.os.SystemClock.uptimeMillis();
                    // Still composed here, but now after the send: the clock's tint and the shade
                    // both need the picture, and neither of them is what the user is waiting on.
                    // Same source, size, bias and blur as the wallpaper process got, so the same pixels.
                    //
                    // The tint is all this copy is for, and it only depends on what is in the key:
                    // a run of taps in and out of cover mode on one song composed the same full-screen
                    // picture every time (trace 2026-09-30), so the same key takes the last answer.
                    String tintKey = artPrint(src) + ":" + src.getWidth() + "x" + src.getHeight()
                            + ":" + w + "x" + h + ":" + Main.sBias + ":" + Main.sFullBlur
                            + ":" + Main.bandKey() + ":" + Main.effectiveCoverStyle().mode;
                    boolean reused = tintKey.equals(sTintKey);
                    if (reused) {
                        Main.sCoverTint = sTintValue;
                        Main.sLastArtworkTint = sTintValue;
                    } else {
                        Bitmap full;
                        android.os.Trace.beginSection("MC push.compose");
                        try {
                            full = composeWallpaper(src, w, h, Main.sBias, Main.sFullBlur);
                        } catch (Throwable t) {
                            Xp.w(Main.TAG + "composeWallpaper failed after the hand-over: " + t);
                            return;
                        } finally {
                            android.os.Trace.endSection();
                        }
                        Main.measureCover(full);
                        full.recycle();
                        sTintKey = tintKey;
                        sTintValue = Main.sCoverTint;
                    }
                    if (Main.sCoverMode || CanvasHostBridge.active()) Main.recolorClock();
                    sArtDelivered = true;
                    Xp.log(Main.TAG + "pushart " + w + "x" + h + " bias=" + Main.sBias + " as a "
                            + src.getWidth() + "x" + src.getHeight() + " source, sent in "
                            + (sent - t0) + "ms, own copy " + (reused ? "reused" : "composed") + " in "
                            + (android.os.SystemClock.uptimeMillis() - sent) + "ms");
                    return;
                }
            }
        }
        // The video path's view shows the frosted copy, and that is made from the source and the
        // layout alone (CoverCompose.frostedFor) - nothing it needs waits on the composition. So it
        // is made alongside it rather than after it and the JPEG, which put 60ms of encoding for
        // the OTHER process in front of this one's own view on every entry.
        java.util.concurrent.FutureTask<Bitmap> frostTask = null;
        if (Main.sVideoWallpaper) {
            final Bitmap srcArt = art;
            final int fw = w, fh = h;
            final boolean cardMode = Main.effectiveCoverStyle().mode == CoverCardStyle.CARD;
            final float fb = cardMode ? 0.5f : Main.sBias;
            frostTask = new java.util.concurrent.FutureTask<>(
                    () -> CoverCompose.frostedFor(srcArt, fw, fh, fb, cardMode));
            new Thread(frostTask, "mc-cover-frost").start();
        }
        Bitmap full;
        try {
            full = composeWallpaper(art, w, h, Main.sBias, Main.sFullBlur);
        } catch (Throwable t) {
            // This runs on a HandlerThread, and an uncaught throw on one reaches
            // KillApplicationHandler - so an OutOfMemoryError composing a full-screen cover
            // took SystemUI down with it. The shade's copy is what raises the steady-state
            // heap, which narrows the window rather than creating it; catching is cheap next
            // to a dead process, and the cost of catching is one track without a cover.
            Xp.w(Main.TAG + "composeWallpaper failed, no cover this round: " + t);
            return;
        }
        Main.measureCover(full);
        if (Main.sCoverMode || CanvasHostBridge.active()) Main.recolorClock();
        if (frostTask != null) {
            // Up before the JPEG: the view is this process's own, and only reads `full`, which
            // the encode below only reads too.
            Bitmap frosted = null;
            try {
                frosted = frostTask.get();
            } catch (Throwable t) {
                Xp.w(Main.TAG + "frosted video cover failed: " + t);
            }
            showVideoCover(ctx, true, full, frosted, artPrint(art), gen, key);
        }
        if (videoSourceSent) {
            if (currentPush(gen, key)) sArtDelivered = true;
            return;
        }
        long tc = android.os.SystemClock.uptimeMillis();
        java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
        int q = 95;
        byte[] jpg;
        do {
            bos.reset();
            full.compress(Bitmap.CompressFormat.JPEG, q, bos);
            jpg = bos.toByteArray();
            q -= 15;
        } while (jpg.length > 700 * 1024 && q > 25);
        // The cover video's own crossfade is built in the wallpaper process out of this, so
        // whether to ask for it has to travel with the push. See sVideoFade.
        out.putExtra("vfade", Main.sVideoFade);
        // By path, not by value, and that is not an optimisation.
        //
        // Measured on this phone: the largest cover in the library composes to 612KB, the
        // broadcast carrying it fails on the way out with `Binder transaction failure ...
        // error: -28 (No space left on device - Binder buffer full)`, system_server gives up on
        // the send, and Android kills the wallpaper process for a broadcast that could not be
        // delivered. Everything smaller went through, so size is the whole of the difference.
        // The process comes back, restores the previous track's cover from its own disk and
        // never asks for the right one, because as far as it knows it has art - which is the
        // album cover from the track before, on the lock screen, for the whole track.
        //
        // The byte path stays as the fallback: a build whose SELinux refuses the write still
        // has to work, and that is what it worked with before.
        String shared = writeSharedArt(jpg);
        if (!currentPush(gen, key)) {
            if (!Main.sVideoWallpaper) full.recycle();
            return;
        }
        if (shared != null) out.putExtra("file", shared);
        else out.putExtra("jpg", jpg);
        // Send broadcast first so wallpaper process begins decoding/encoding immediately!
        out.putExtra("tsent", android.os.SystemClock.uptimeMillis());
        ProbeGuard.send(ctx, out);
        sArtDelivered = true;
        Xp.log(Main.TAG + "pushart " + w + "x" + h + " bias=" + Main.sBias
                + " as " + jpg.length + "B jpeg, draw " + (tc - t0) + "ms encode "
                + (android.os.SystemClock.uptimeMillis() - tc) + "ms");

        // On the video path `full` went to the view above, which owns it now.
        if (!Main.sVideoWallpaper) full.recycle();
    }

    /**
     * The cover, for a lock screen whose wallpaper is a video (or any other live one).
     *
     * That case looked unreachable - MIUI builds a KeyguardVideoDepthEngineImpl instead of the
     * image engine, so the GL texture this module replaces never exists - but the video does
     * not live in the wallpaper process either. Traced on device: the engine decodes into two
     * SurfaceTextures that SYSTEMUI supplies, drawn by two full-screen TextureViews that
     * com.miui.keyguard.VideoDepthSurfaceHolder puts in keyguard_background_layer (behind the
     * clock) and keyguard_foreground_layer (the cut-out subject, in front of it).
     *
     * So on this path the wallpaper is already inside our own view tree, and the cover is just
     * a view above the background one. The rule that sent this module into the wallpaper
     * process in the first place - that the clock's liquid glass and the card blur sample the
     * wallpaper WINDOW, so an in-SystemUI cover is never picked up by them - does not hold
     * here, because MIUI is not using that window either. Confirmed on device: the glass
     * refracts a video wallpaper normally.
     *
     * Cheaper than the image path, too: no JPEG round trip and no cross-process broadcast, so
     * the composed bitmap goes straight onto the view.
     */
    private static void showVideoCover(Context ctx, boolean on, final Bitmap full,
                                       final Bitmap frosted, final int artPrint,
                                       final int gen, final String key) {
        if (!on) {
            // Held and faded out rather than dropped on the spot: see armCoverFadeOut(). The
            // wallpaper's cut-out subject comes back with the view going, not now - it draws in
            // FRONT of the clock, so handed back at the start of a fade-out that is held for the
            // window's reload (a second, measured) it sat on top of the still-opaque cover:
            // the "mask is wrong" recording, pine branches and a sheep over the album art.
            armCoverFadeOut();
            Main.sVideoCoverBlurred = false;
            Xp.log(Main.TAG + "video cover off");
            return;
        }
        if (full == null) {
            Xp.log(Main.TAG + "video cover: no album art");
            if (frosted != null) frosted.recycle();
            return;
        }
        Main.main().post(new Runnable() {
            @Override
            public void run() {
                if (!currentPush(gen, key)) {
                    full.recycle();
                    if (frosted != null) frosted.recycle();
                    return;
                }
                try {
                    ViewGroup layer = coverLayer();
                    if (layer == null) {
                        Xp.log(Main.TAG + "keyguard_background_layer not found for the video cover");
                        full.recycle();
                        if (frosted != null) frosted.recycle();
                        return;
                    }
                    ImageView iv = Main.sCover;
                    boolean isNew = (iv == null || iv.getParent() != layer);
                    if (isNew) {
                        Main.detachCover();
                        iv = new ImageView(ctx);
                        iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
                        iv.setAlpha(0f);
                        // Added last, so it draws over the video's TextureView. The layer is
                        // ordered, and a TextureView draws in the view hierarchy like any other
                        // view - unlike a SurfaceView, which would punch through whatever we
                        // put above it.
                        layer.addView(iv, new ViewGroup.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.MATCH_PARENT));
                        Main.sCover = iv;
                    }
                    if (Main.effectiveCoverStyle().mode == CoverCardStyle.CARD) {
                        CoverCardLayer.attach(layer);
                        CoverCardLayer.style(Main.effectiveCoverStyle());
                        // The backdrop is this view here, not the wallpaper process, so nothing
                        // over there will say it is up: this line is.
                        CoverCardLayer.releaseHeld();
                    }
                    final Bitmap oldSharp = Main.sCoverBitmap;
                    final Bitmap oldBlur = Main.sCoverBlurBitmap;
                    final Bitmap oldShown = Main.sVideoCoverBlurred && oldBlur != null ? oldBlur : oldSharp;
                    Main.sCoverBitmap = full;
                    Main.sCoverBlurBitmap = frosted;
                    boolean wantBlur = LockLyrics.blurWanted();
                    Main.sVideoCoverBlurred = wantBlur;
                    final Bitmap target = (wantBlur && frosted != null) ? frosted : full;
                    boolean artChanged = artPrint != 0 && artPrint != sShownArtPrint;
                    sShownArtPrint = artPrint;
                    // A new album on a view that is already up is a crossfade INSIDE the view,
                    // not a fade from nothing: the view is opaque over the whole lock screen, so
                    // taking it to alpha 0 for the window's reload showed that reload - the
                    // previous cover, then a frame of the user's own video, then the new cover.
                    // It is held until the window has the new cover too (the same word the way
                    // in waits for), so the view and the glass and cards that sample the window
                    // change together.
                    boolean swap = !isNew && artChanged && sCoverFadingOut == null
                            && sCoverFadeWaitMs <= 0 && iv.getAlpha() > 0f
                            && oldShown != null && !oldShown.isRecycled();
                    if (swap) {
                        armCoverSwap(iv, oldShown, target, oldSharp, oldBlur, full, frosted);
                    } else {
                        iv.setImageBitmap(target);
                        recycleUnless(oldSharp, full, frosted);
                        if (oldBlur != oldSharp) recycleUnless(oldBlur, full, frosted);
                    }
                    // The video's own cut-out subject is a second TextureView in the FOREGROUND
                    // layer, i.e. in front of the clock. Left alone it floats over the cover
                    // exactly the way deducted_image_view did on the image path.
                    Main.setDepthHidden(true);
                    guardVideoCover(iv);
                    if (!swap && wantBlur && frosted != null) LockLyrics.videoFrostReady();
                    iv.setVisibility(videoCoverSuppressed() ? View.INVISIBLE : View.VISIBLE);

                    // Fade in to bridge FastPlayer's first frame render (~120-150ms), so the
                    // background and the card's blur do not change on two different frames. OWED
                    // rather than started - see sCoverFadeWaitMs: this runs on a posted main
                    // thread task, and the cover is very often not on screen yet when it does.
                    if (isNew || sCoverFadingOut == iv || (iv.getAlpha() <= 0f && !swap)) {
                        // A fade-out still in flight is cancelled rather than left to fight this
                        // one: it would drive the alpha back down as this drives it up. Reaching
                        // here mid-fade-out means the user put the cover back before it was gone.
                        boolean reversing = sCoverFadingOut == iv;
                        sCoverFadingOut = null;
                        iv.animate().cancel();
                        if (!reversing) iv.setAlpha(0f);
                        armCoverFade();
                    }
                    Xp.log(Main.TAG + "video cover shown " + Main.sScreenW + "x" + Main.sScreenH
                            + " bias=" + Main.sBias + (isNew ? " (new view)" : "")
                            + (artChanged ? " (new album)" : "")
                            + (wantBlur ? " (frosted)" : " (sharp)")
                            + ", fade " + (sCoverFadeWaitMs > 0 ? "owed" : "not owed"));
                } catch (Throwable t) {
                    Xp.w(Main.TAG + "video cover failed: " + Log.getStackTraceString(t));
                }
            }
        });
    }

    /**
     * Crossfades the video cover ImageView between sharp and frosted copy when lyrics toggle.
     */
    static void updateVideoCoverBlur(final boolean blur) {
        if (!Main.sVideoWallpaper) return;
        Main.main().post(new Runnable() {
            @Override
            public void run() {
                final ImageView iv = Main.sCover;
                if (iv == null || !Main.sCoverMode) return;
                if (Main.sVideoCoverBlurred == blur) return;
                Main.sVideoCoverBlurred = blur;
                final Bitmap sharp = Main.sCoverBitmap;
                final Bitmap frosted = Main.sCoverBlurBitmap;
                if (sharp == null || sharp.isRecycled()) return;
                if (blur && (frosted == null || frosted.isRecycled())) {
                    new Thread(new Runnable() {
                        @Override
                        public void run() {
                            try {
                                final Bitmap f = CoverCompose.frosted(sharp);
                                Main.main().post(new Runnable() {
                                    @Override
                                    public void run() {
                                        if (Main.sVideoCoverBlurred && Main.sCover == iv && Main.sCoverBitmap == sharp && Main.sCoverMode) {
                                            Main.sCoverBlurBitmap = f;
                                            applyVideoCoverCrossfade(iv, sharp, f, true);
                                        } else if (f != null) {
                                            f.recycle();
                                        }
                                    }
                                });
                            } catch (Throwable t) {
                                Xp.w(Main.TAG + "generate frosted on demand failed: " + t);
                            }
                        }
                    }, "mc-cover-blur").start();
                    return;
                }
                Bitmap from = blur ? sharp : (frosted != null ? frosted : sharp);
                Bitmap to = blur ? (frosted != null ? frosted : sharp) : sharp;
                applyVideoCoverCrossfade(iv, from, to, blur);
            }
        });
    }

    /**
     * Puts a crossfade still on the view onto its far end, before its first layer is recycled.
     *
     * A TransitionDrawable only advances while it is drawn, so one started behind a hidden cover
     * - the screen going to the AOD mid track change, the shade - has not begun when the swap
     * gives the old album's bitmaps back, and its first frame after that drew the recycled one:
     * "Canvas: trying to use a recycled bitmap" in ImageView.onDraw, which took SystemUI down
     * (twice on 2026-10-19, both a track change followed by the AOD within half a second).
     */
    private static void settleCrossfade(ImageView iv) {
        android.graphics.drawable.Drawable d = iv.getDrawable();
        if (!(d instanceof android.graphics.drawable.TransitionDrawable)) return;
        android.graphics.drawable.Drawable to =
                ((android.graphics.drawable.TransitionDrawable) d).getDrawable(1);
        Bitmap b = to instanceof android.graphics.drawable.BitmapDrawable
                ? ((android.graphics.drawable.BitmapDrawable) to).getBitmap() : null;
        if (b != null && !b.isRecycled()) iv.setImageBitmap(b);
        else iv.setImageDrawable(null);
    }

    private static void applyVideoCoverCrossfade(ImageView iv, Bitmap from, Bitmap to, boolean blur) {
        if (iv == null || from == null || to == null || from == to || from.isRecycled() || to.isRecycled()) {
            if (iv != null && to != null && !to.isRecycled()) iv.setImageBitmap(to);
            return;
        }
        try {
            android.graphics.drawable.Drawable[] layers = new android.graphics.drawable.Drawable[]{
                    new android.graphics.drawable.BitmapDrawable(iv.getResources(), from),
                    new android.graphics.drawable.BitmapDrawable(iv.getResources(), to)
            };
            android.graphics.drawable.TransitionDrawable td =
                    new android.graphics.drawable.TransitionDrawable(layers);
            td.setCrossFadeEnabled(true);
            iv.setImageDrawable(td);
            int dur = Math.max(150, Math.min(500, (int) coverFadeMs()));
            td.startTransition(dur);
            if (blur) LockLyrics.videoFrostReady();
            Xp.log(Main.TAG + "video cover crossfading to " + (blur ? "blurred" : "sharp")
                    + " over " + dur + "ms");
        } catch (Throwable t) {
            Xp.w(Main.TAG + "video cover blur crossfade failed: " + t);
            iv.setImageBitmap(to);
        }
    }

    /**
     * Keeps the live-wallpaper cover to the lock screen, and only the lock screen.
     *
     * keyguard_background_layer is not the keyguard's alone: MIUI draws it as the backdrop of
     * the Control Center too, the same way the media card view is shared between the lock
     * screen and the shade. So a full-screen ImageView parked in it turns up behind the
     * Control Center - reported from the device as the cover appearing there while music
     * played, and sharp rather than blurred, which is what says it is a VIEW being drawn and
     * not something sampling the wallpaper.
     *
     * The wallpaper's own TextureViews go the other way: they are hidden because our cover is
     * over them, and that is only true on the lock screen, so off it they are left exactly as
     * MIUI has them - see setVideoSurfacesHidden().
     *
     * A pre-draw listener rather than a one-off, for the reason the depth guard has one: this
     * has to be true on every frame something else draws that layer, and nothing tells us when
     * that is. Every write is conditional and visibility-only, so a frame that needs no change
     * costs a comparison.
     */
    static void rebindVideoCover() {
        ImageView cover = Main.sCover;
        if (cover == null) return;
        releaseCoverGuard(cover);
        // Reuse the existing layer when only the clock was reattached. The normal push
        // replaces it if the layer has changed, instead of orphaning an opaque old view.
        if (cover.getParent() != null && cover.getParent() == coverLayer()) guardVideoCover(cover);
    }

    private static void guardVideoCover(final View cover) {
        if (sCoverGuarded == cover && sCoverGuard != null) return;
        releaseCoverGuard(sCoverGuarded);
        sCoverGuard = new ViewTreeObserver.OnPreDrawListener() {
            @Override
            public boolean onPreDraw() { android.os.Trace.beginSection("MC coverGuard"); try {
                if (cover != Main.sCover || cover != sCoverGuarded) return true;
                if (!Main.sVideoWallpaper) {
                    if (cover.getVisibility() != View.INVISIBLE) cover.setVisibility(View.INVISIBLE);
                    return true;
                }
                // Still drawn inside the shrunk layout even counter-scaled: on the wake from the
                // AOD it showed as a smaller box of blur inside the wallpaper window's, top and
                // bottom (2026-11-14). The window is showing the same art full-screen, so while
                // the layout is visibly shrunk the cover stays down and the window is the cover.
                boolean shrunk = counterAodShrink(cover);
                if (Main.sUncoverProbe) {
                    // PROBE `uncover`: our view out of the way, MIUI's layers left hidden, so the
                    // screen shows the wallpaper WINDOW - which is what this probe is for.
                    if (cover.getVisibility() != View.INVISIBLE) cover.setVisibility(View.INVISIBLE);
                    hideVideoSurfaces();
                    return true;
                }
                // keyguard_background_layer is clipped by its scaled parent. A child
                // cannot cover those edges. Leave AOD to the wallpaper window, even
                // during a pending exit or when the OEM scale differs by a float ULP.
                if (VideoCoverPolicy.windowOnly(Main.screenOnCached(),
                        MiniPlayerScene.INSTANCE.getAodActive(), shrunk)) {
                    if (sCoverFadingOut == cover) {
                        dropVideoCover();
                    } else if (cover.getVisibility() == View.VISIBLE || cover.getAlpha() != 0f) {
                        unlockCover = null;
                        cover.animate().cancel();
                        cover.setVisibility(View.INVISIBLE);
                        cover.setAlpha(0f);
                        sCoverFadeWaitMs = coverFadeMs();
                    }
                    return true;
                }
                if (sCoverFadingOut == cover) {
                    // On the way out. Cover mode is already off, so the rule below would hide
                    // this view on this very frame - and it is the only thing still over the
                    // wallpaper window while that window reloads the user's own video. Held up
                    // until its own fade-out ends; the TextureViews stay hidden under it because
                    // it is still covering them.
                    //
                    // The keyguard is still the condition, though, and that is not a formality:
                    // the hold can last a second and a half if the wallpaper process has nothing
                    // to say, and a cover left standing over the desktop is a cover on the
                    // desktop. Unlocking during the hold drops it on the spot - there is nothing
                    // left to mask there either, the window has already been handed back.
                    if (!Main.onKeyguardNow()) {
                        Xp.log(Main.TAG + "left the lock screen while the cover was fading out");
                        dropVideoCover();
                        return true;
                    }
                    if (cover.getVisibility() != View.VISIBLE) cover.setVisibility(View.VISIBLE);
                    hideVideoSurfaces();
                    return true;
                }
                boolean onKeyguard = Main.sCoverMode && Main.onKeyguardNow();
                boolean backdropHidden = CoverBackdrop.hidden();
                VideoCoverPolicy.Scene scene = VideoCoverPolicy.scene(onKeyguard,
                        videoCoverSuppressed(), MiniPlayerScene.INSTANCE.getKeyguardGoingAway(),
                        Main.screenOnCached(), MiniPlayerScene.INSTANCE.getAodActive(), shrunk);
                if (scene == VideoCoverPolicy.Scene.EXIT) {
                    beginVideoUnlock(cover);
                    return true;
                }
                if (unlockCover == cover) {
                    unlockCover = null;
                    cover.animate().cancel();
                    sCoverFadeWaitMs = coverFadeMs();
                }
                if (scene == VideoCoverPolicy.Scene.HIDDEN) {
                    if (cover.getVisibility() == View.VISIBLE || cover.getAlpha() != 0f) {
                        cover.animate().cancel();
                        cover.setVisibility(View.INVISIBLE);
                        cover.setAlpha(0f);
                        sCoverFadeWaitMs = coverFadeMs();
                    }
                    if (onKeyguard && backdropHidden) showVideoBackground();
                    return true;
                }
                if (cover.getVisibility() != View.VISIBLE) cover.setVisibility(View.VISIBLE);
                startCoverFade(cover);
                if (cover.getAlpha() < 0.99f) showVideoBackground();
                else hideVideoSurfaces();
                return true;
            } finally { android.os.Trace.endSection(); } }
        };
        cover.getViewTreeObserver().addOnPreDrawListener(sCoverGuard);
        sCoverGuarded = cover;
        Xp.log(Main.TAG + "video cover guard installed");
    }

    /**
     * The scale the full-screen AOD's doDeductedImageScaleAnim last put on the keyguard's root
     * layout (wallpaperScale - 0.05), recorded by its hook in Main. NaN until it has run.
     */
    static volatile float sAodShrink = Float.NaN;

    /**
     * Keeps the video cover full-screen while the keyguard's root layout is shrunk for the
     * full-screen AOD. The layout carries the clock, the cards and the cover alike, and only the
     * cover must not move: the video wallpaper's window behind it stays at full size, so a
     * shrunk cover shows that window in all four corners. Undone with the inverse scale, around
     * the layout's own pivot expressed in the cover's coordinates. Only that one scale is
     * undone - an ancestor scaled by anything else (the unlock, the shade) is left to carry the
     * cover along as it always has.
     */
    private static boolean counterAodShrink(View cover) {
        float shrink = sAodShrink;
        View scaled = null;
        float offX = cover.getLeft(), offY = cover.getTop();
        for (android.view.ViewParent p = cover.getParent(); p instanceof View; p = p.getParent()) {
            View v = (View) p;
            if (v.getScaleX() != 1f || v.getScaleY() != 1f) {
                scaled = v;
                break;
            }
            offX += v.getLeft();
            offY += v.getTop();
        }
        float want = 1f;
        if (scaled != null && shrink > 0f && shrink < 1f && Math.abs(scaled.getScaleX() - shrink) < 0.001f) {
            want = 1f / shrink;
            cover.setPivotX(scaled.getPivotX() - offX);
            cover.setPivotY(scaled.getPivotY() - offY);
        }
        if (cover.getScaleX() != want) {
            cover.setScaleX(want);
            cover.setScaleY(want);
        }
        // Visibly shrunk only. The wake leaves the layout at 0.99999994, not 1, for as long as
        // the lock screen stays up, and that counted as shrunk would keep the cover down for good.
        return want > 1.001f;
    }

    /**
     * The cover's fade-in, owed rather than started.
     *
     * An alpha animation on a View runs whether or not that View is being drawn, and the guard
     * above hides the cover on every frame the keyguard is not what is in front - the shade, the
     * desktop, a rebuild of the keyguard, a re-entry into it. An animator started when the push
     * happens therefore commonly ran to completion behind an INVISIBLE view, and what the eye got
     * when the cover was shown was a single-frame appearance with the animation already spent.
     * That is the whole of "there is no fade-in on the device": the animator was the module's
     * own, running the whole time, on a view nobody could see.
     *
     * So the length is left here and the fade starts on the first frame the cover is genuinely
     * drawn - from the pre-draw guard, which is the only thing that knows whether it is. Zero
     * means nothing is owed.
     *
     * This only ever moves the module's own ImageView. What the notif card's blur samples is the
     * wallpaper WINDOW, which FastPlayer paints frame by frame and no View animation reaches -
     * see the note on showVideoCover().
     */
    static volatile long sCoverFadeWaitMs;

    /**
     * How long the cover's own fade runs, which is the wallpaper's crossfade length and not a
     * number of its own.
     *
     * The same rule the card's stand-in animator and the still path's crossfade already follow:
     * one fade per transition, derived from the same response curve, so the app's slider moves
     * all of them together. The wallpaper process is handed this same number (pushFadeMs), and
     * the cover video it builds runs its own crossfade over it - so the layer the eye sees and
     * the layer the notif card's blur samples are at least on the same clock, even though the
     * window's half of it starts later, when the player has the file.
     */
    private static long coverFadeMs() {
        return Main.fadeMsFor(Main.sClockResponse);
    }

    /** The fade mode by name, for the log and the state dump. See sFadeMode. */
    static String fadeModeName() {
        int m = Main.sFadeMode;
        return m == Main.FADE_MODE_OFF ? "off" : m == Main.FADE_MODE_STRETCH ? "stretch" : "hold";
    }

    /** Whether the owed fade is being held back for the wallpaper window. See sFadeMode. */
    static volatile boolean sCoverFadeWaiting;
    /** When the owed fade was armed, for the gap measurement and the log line. */
    static volatile long sCoverFadeArmedAt;
    /** How long the wallpaper window was behind the push last time, for FADE_MODE_STRETCH. */
    static volatile long sCoverFadeGapMs;
    /** How often the wallpaper process has said it is reloading, for the state dump. */
    static volatile int sVideoReloadSignals;

    /**
     * How long the owed fade waits for that word before starting anyway.
     *
     * A fallback, not a timer: the cover video's encode is a few hundred milliseconds and the
     * player's own rebuild sits on top of it, so this is comfortably past both. It is here so
     * that a phone whose video engine this module never captures - or whose cover video fails to
     * encode - cannot be left with the cover held at alpha 0 waiting for a message that is not
     * coming. See releaseCoverFadeWait().
     */
    // 1.8s: past the wallpaper process's own first-frame wait (1.5s) so its real signal is
    // the one that releases the held fade, with this timeout only as the stuck-path floor.
    private static final long COVER_FADE_SIGNAL_TIMEOUT_MS = 1800L;

    static final Runnable sCoverFadeTimeout = new Runnable() {
        @Override
        public void run() {
            releaseCoverFadeWait("no word from the wallpaper process");
        }
    };

    /**
     * Owes one fade-in for the cover.
     *
     * Not started here whatever the mode: the frame the fade belongs to is the one the cover is
     * next drawn in, which only the pre-draw guard knows. See sCoverFadeWaitMs.
     */
    private static void armCoverFade() {
        // Started on the cover's first drawn frame, never held for the window. Held, the lock
        // screen sat on the user's video for the whole encode and reload - a third of a second
        // with the clock already collapsing - and then the cover arrived at once: "slow, and no
        // transition". Not stretched to the window's head start either: the window now waits
        // for this fade (WallpaperProbe.putCoverVideo), and the gap it measured included that
        // wait, so every entry dissolved slower than the one before it (2026-11-16).
        long ms = coverFadeMs();
        sCoverFadeWaitMs = ms;
        sCoverFadeArmedAt = android.os.SystemClock.uptimeMillis();
        Main.main().removeCallbacks(sCoverFadeTimeout);
        sCoverFadeWaiting = false;
        Xp.log(Main.TAG + "cover fade armed: " + ms + "ms, last gap=" + sCoverFadeGapMs + "ms");
    }

    /**
     * Lets the owed fade go: the wallpaper window is reloading, or the wait for that word ran
     * out. Idempotent, and it starts the fade rather than only unblocking it, because the guard
     * has no other way to be told that the wait is over.
     */
    private static void releaseCoverFadeWait(String why) {
        if (!sCoverFadeWaiting) return;
        sCoverFadeWaiting = false;
        Main.main().removeCallbacks(sCoverFadeTimeout);
        Xp.log(Main.TAG + "cover fade released after "
                + (android.os.SystemClock.uptimeMillis() - sCoverFadeArmedAt) + "ms ("
                + why + "), owed " + sCoverFadeWaitMs + "ms");
        // Which way the transition runs is whichever the cover is owed: the view on its way out
        // is held by sCoverFadingOut, everything else by the owed fade-in.
        if (sCoverFadingOut != null) {
            startCoverFadeOut((ImageView) sCoverFadingOut);
            return;
        }
        if (sOwedSwap != null) {
            releaseOwedSwap();
            return;
        }
        startCoverFade(Main.sCover);
    }

    /**
     * The one place the wallpaper window's head start is measured: how long after the art was
     * pushed does this process say the player has been rebuilt. Recorded in every mode, because
     * FADE_MODE_STRETCH spends the next transition's length on it and is not itself waited on.
     */
    static void noteVideoReload() {
        sVideoReloadSignals++;
        long gap = android.os.SystemClock.uptimeMillis() - sCoverFadeArmedAt;
        // Only a fresh one counts: a push that armed nothing (a track change on a view that is
        // already up and opaque) leaves the timestamp where it was, and the difference from that
        // would be however long ago the last real transition was.
        // Fresh, and an entry: the way out has no encode in it, so its reload lands sooner and
        // measuring the stretch for the next transition off THAT would make the next cover's
        // dissolve too short.
        if (sCoverFadingOut == null && sCoverFadeArmedAt > 0 && gap > 0 && gap < 5000L) {
            sCoverFadeGapMs = gap;
        }
        releaseCoverFadeWait("the wallpaper window is reloading");
    }

    /**
     * The wallpaper window is about to take a new cover: its player rebuild is some 180ms from a
     * first frame. A track change's crossfade inside the view starts here rather than on
     * videoreload. The window swaps in one frame and the cards and notifications blur the
     * window, so a crossfade begun after the swap left them a whole fade ahead of the background
     * behind them - reported as the card changing before the cover. Begun now, the window's swap
     * lands about half way through the view's.
     */
    static void noteVideoReloading() {
        if (sOwedSwap != null && sCoverFadeWaiting) {
            releaseCoverFadeWait("the wallpaper window is about to reload");
        }
    }

    private static View unlockCover;

    // Reuse the keyguard scene callbacks. No polling, no extra window over Home.
    static void videoKeyguardChanged() {
        if (android.os.Looper.myLooper() != android.os.Looper.getMainLooper()) {
            Main.main().post(CoverPush::videoKeyguardChanged);
            return;
        }
        View cover = Main.sCover;
        if (cover == null || cover != sCoverGuarded || !Main.sVideoWallpaper) return;
        if (MiniPlayerScene.INSTANCE.getKeyguardGoingAway() && Main.sCoverMode
                && Main.screenOnCached() && !MiniPlayerScene.INSTANCE.getAodActive()
                && !videoCoverSuppressed() && Main.onKeyguardNow()) beginVideoUnlock(cover);
        cover.invalidate();
    }

    private static void beginVideoUnlock(View cover) {
        if (unlockCover == cover || sCoverFadingOut == cover) return;
        unlockCover = cover;
        cover.animate().cancel();
        sCoverFadeWaitMs = coverFadeMs();
        if (!cover.isShown() || cover.getAlpha() <= 0f) return;
        // Reveal the native video underneath while the keyguard itself is still moving.
        showVideoBackground();
        cover.animate().alpha(0f).setDuration(170L)
                .setInterpolator(UNLOCK_CURVE).withEndAction(() -> {
                    if (unlockCover == cover && Main.sCover == cover
                            && MiniPlayerScene.INSTANCE.getKeyguardGoingAway())
                        cover.setVisibility(View.INVISIBLE);
                }).start();
    }

    private static final android.view.animation.Interpolator UNLOCK_CURVE =
            new android.view.animation.PathInterpolator(0.32f, 0f, 0.45f, 1f);

    private static final android.view.animation.Interpolator ENTRY_CURVE =
            new android.view.animation.PathInterpolator(0.20f, 0.0f, 0.24f, 1f);

    /** Starts the owed fade, if the cover is on screen for it. See sCoverFadeWaitMs. */
    private static void startCoverFade(final View cover) {
        long ms = sCoverFadeWaitMs;
        if (ms <= 0 || cover == null || unlockCover == cover) return;
        // Held until the wallpaper window says it is reloading, so that the half of the
        // transition the eye sees and the half the cards' blur samples start together.
        if (sCoverFadeWaiting) return;
        if (cover.getVisibility() != View.VISIBLE || !cover.isShown()) return;
        sCoverFadeWaitMs = 0;
        // Reverse a partially completed exit from the current alpha, never restart at zero.
        float remaining = 1f - cover.getAlpha();
        if (remaining <= 0f) return;
        cover.animate()
                .alpha(1f)
                .setDuration(Math.max(16L, Math.round(ms * remaining)))
                .setInterpolator(ENTRY_CURVE)
                .start();
        Xp.log(Main.TAG + "video cover fading in over " + ms + "ms, alpha "
                + Main.r2(cover.getAlpha()) + " -> 1");
    }

    /**
     * What is really on the lock screen in the video path - the one thing a screenshot cannot
     * answer.
     *
     * Our ImageView and MIUI's own TextureViews are children of the SAME layer, and which of them
     * the eye is reading is the order they sit in, not the fact that both are VISIBLE. The same
     * goes for the notif card's blur, which is painted from the wallpaper WINDOW and therefore
     * cannot be moved by anything we animate here. Reported by the state dump so that "the fade
     * is not visible" can be answered from the device instead of argued about.
     */
    static String describeVideoCover() {
        StringBuilder out = new StringBuilder();
        View iv = Main.sCover;
        if (iv == null) {
            out.append("no view");
        } else {
            ViewGroup parent = iv.getParent() instanceof ViewGroup ? (ViewGroup) iv.getParent() : null;
            int index = -1, count = 0;
            if (parent != null) {
                count = parent.getChildCount();
                for (int i = 0; i < count; i++) if (parent.getChildAt(i) == iv) index = i;
            }
            out.append(visOf(iv)).append(" alpha=").append(Main.r2(iv.getAlpha()))
               .append(" ").append(iv.getWidth()).append("x").append(iv.getHeight());
            if (parent != null) {
                out.append(" child ").append(index + 1).append("/").append(count)
                   .append(index == count - 1 ? " (top - ours is the visible one)" : " (NOT top - MIUI's is)");
            } else {
                out.append(" not in a layer");
            }
        }
        out.append("\n  owed fade=").append(sCoverFadeWaitMs).append("ms")
           .append(sCoverFadeWaiting ? " (held for the wallpaper window)" : "")
           .append("; fade mode=").append(fadeModeName())
           // The measured wallpaper head start, which is also the number the stretch mode spends
           // on the next transition's dissolve.
           .append(" (last gap ").append(sCoverFadeGapMs).append("ms)")
           .append(sCoverFadingOut != null ? " (fading out)" : "")
           .append("; reload signals=").append(sVideoReloadSignals)
           .append("; MIUI bg TextureView=").append(visOf(Main.sVideoBg))
           .append(" alpha=").append(Main.r2(alphaOf(Main.sVideoBg)))
           .append(" fg TextureView=").append(visOf(Main.sVideoFg))
           .append(" alpha=").append(Main.r2(alphaOf(Main.sVideoFg)))
           .append("; lock wallpaper=").append(Main.sVideoWallpaper ? "live (fastplayer)" : "still (texture)");
        return out.toString();
    }

    private static String visOf(View v) {
        if (v == null) return "absent";
        if (v.getVisibility() == View.VISIBLE) return "VISIBLE";
        return v.getVisibility() == View.INVISIBLE ? "INVISIBLE" : "GONE";
    }

    private static float alphaOf(View v) {
        return v == null ? -1f : v.getAlpha();
    }

    /**
     * Whether the video cover stays down on the lock screen even in cover mode.
     *
     * Besides wallpaper background mode, that is while Spotify Canvas owns the backdrop. The
     * Canvas is a SurfaceView, composed BEHIND SystemUI's window and seen through a hole in it.
     * On a still wallpaper the cover lives in the wallpaper window, below that, so the Canvas
     * shows; this cover is a view inside SystemUI's window, so it painted over the hole and the
     * lyrics and the card stood on the frosted album art instead (measured on device: the
     * SurfaceView at z=-2 under NotificationShade, the cover view shown above it). The Canvas
     * dims and blurs itself for those scenes, so nothing of ours is needed over it.
     */
    static boolean videoCoverSuppressed() {
        return CoverBackdrop.hidden() || CanvasHostBridge.ownsVideoBackdrop();
    }

    /** The live wallpaper's video, given back while its own wallpaper is the backdrop. */
    private static void showVideoBackground() {
        View bg = Main.sVideoBg;
        if (bg != null && bg.getVisibility() != View.VISIBLE) bg.setVisibility(View.VISIBLE);
    }

    /**
     * MIUI's own two TextureViews, hidden while our cover is over them.
     */
    private static void hideVideoSurfaces() {
        View bg = Main.sVideoBg, fg = Main.sVideoFg;
        if (bg != null && bg.getVisibility() != View.INVISIBLE) {
            bg.setVisibility(View.INVISIBLE);
        }
        if (fg != null && fg.getVisibility() != View.INVISIBLE) {
            fg.setVisibility(View.INVISIBLE);
        }
    }

    /**
     * The cover on the way out: the view that is already on screen is held and faded out, and
     * detached when the fade ends.
     *
     * The way back for a live wallpaper is a reload - the player is pointed at the user's own
     * video again and the window changes in one frame, with nothing in this process able to fade
     * it (the still path has a texture in the wallpaper process it can crossfade there; a video
     * wallpaper has only its player). Done in one frame that is the whole lock screen changing
     * at once while the clock is still springing back, which is the same complaint the way in
     * was fixed for. So the view that is already covering the window is the fade: it is held
     * until WallpaperProbe says the window is reloading, then it dissolves, and the window's own
     * cut happens underneath it while it is still opaque.
     *
     * Detaching immediately, which is what this used to do, is FADE_MODE_OFF.
     */
    private static void armCoverFadeOut() {
        final ImageView iv = Main.sCover;
        if (iv == null || Main.sFadeMode == Main.FADE_MODE_OFF) {
            dropVideoCover();
            return;
        }
        sCoverFadingOut = iv;
        // Nothing is owed to a view that is leaving: the length here is the transition's.
        sCoverFadeWaitMs = 0;
        sCoverFadeArmedAt = android.os.SystemClock.uptimeMillis();
        // Held whatever the mode: on the way out the view has to still be up when the window
        // swaps back, or the swap is a cut. Only FADE_MODE_OFF, above, skips it.
        sCoverFadeWaiting = true;
        Xp.log(Main.TAG + "cover fade-out armed, mode=" + fadeModeName()
                + (sCoverFadeWaiting ? " (held for the wallpaper window)" : ""));
        Main.main().removeCallbacks(sCoverFadeTimeout);
        if (!sCoverFadeWaiting) {
            startCoverFadeOut(iv);
            return;
        }
        Main.main().postDelayed(sCoverFadeTimeout, COVER_FADE_SIGNAL_TIMEOUT_MS);
    }

    /** One fade-out, once. See armCoverFadeOut(). */
    private static void startCoverFadeOut(final ImageView iv) {
        if (iv == null || sCoverFadingOut != iv) return;
        if (!iv.isShown() || iv.getAlpha() <= 0f) {
            sCoverFadingOut = null;
            // Only if it is still the cover: a keyguard rebuild replaces sCover underneath this,
            // and detaching whatever is there now would take the lock screen's cover away. Same
            // guard onCoverFadeOutEnd() has, for the same reason.
            if (Main.sCover == iv) dropVideoCover();
            return;
        }
        long ms = coverFadeMs();
        iv.animate().cancel();
        iv.animate()
                .alpha(0f)
                .setDuration(ms)
                .setInterpolator(new android.view.animation.DecelerateInterpolator())
                .withEndAction(() -> onCoverFadeOutEnd(iv))
                .start();
        Xp.log(Main.TAG + "video cover fading out over " + ms + "ms");
    }

    /**
     * The end of a fade-out. Guarded on the view it was started for: a cover put back up while
     * this one was dissolving owns sCover, and detaching that one would take the lock screen's
     * cover away instead.
     */
    private static void onCoverFadeOutEnd(final View faded) {
        if (sCoverFadingOut != faded) return;
        sCoverFadingOut = null;
        dropVideoCover();
        Xp.log(Main.TAG + "video cover faded out");
    }

    /**
     * The end of a video cover that is going for good: the view comes off, and the wallpaper's
     * cut-out subject comes back with it - unless cover mode has come back in the meantime, in
     * which case the next cover is already hiding it again.
     */
    private static void dropVideoCover() {
        Main.detachCover();
        if (!Main.sCoverMode) Main.setDepthHidden(false);
    }

    /** A track change's crossfade, waiting for the window. See armCoverSwap(). */
    static volatile Runnable sOwedSwap;

    private static void recycleUnless(Bitmap b, Bitmap keep1, Bitmap keep2) {
        if (b != null && b != keep1 && b != keep2 && !b.isRecycled()) b.recycle();
    }

    /**
     * Owes the view a crossfade from the cover it shows to the new one, started when the
     * wallpaper window has the new one as well (or the wait times out). The old bitmaps are the
     * crossfade's first layer, so they are only given back once it has run.
     */
    private static void armCoverSwap(final ImageView iv, final Bitmap from, final Bitmap to,
                                     final Bitmap oldSharp, final Bitmap oldBlur,
                                     final Bitmap full, final Bitmap frosted) {
        final Runnable run = () -> {
            if (Main.sCover != iv || from.isRecycled() || to.isRecycled()) {
                if (!to.isRecycled()) iv.setImageBitmap(to);
            } else {
                applyVideoCoverCrossfade(iv, from, to, Main.sVideoCoverBlurred);
            }
            final long dur = Math.max(150, Math.min(500, coverFadeMs())) + 100L;
            iv.postDelayed(() -> {
                settleCrossfade(iv);
                recycleUnless(oldSharp, Main.sCoverBitmap, Main.sCoverBlurBitmap);
                if (oldBlur != oldSharp) {
                    recycleUnless(oldBlur, Main.sCoverBitmap, Main.sCoverBlurBitmap);
                }
            }, dur);
        };
        Runnable superseded = sOwedSwap;
        sOwedSwap = run;
        if (superseded != null) {
            // A skip before the last one landed: the view jumps to where the last one was going,
            // and this one runs from there. Its old bitmaps are given back by its own runnable.
            superseded.run();
        }
        sCoverFadeArmedAt = android.os.SystemClock.uptimeMillis();
        Main.main().removeCallbacks(sCoverFadeTimeout);
        sCoverFadeWaiting = Main.sFadeMode == Main.FADE_MODE_HOLD;
        if (!sCoverFadeWaiting) {
            releaseOwedSwap();
            return;
        }
        Main.main().postDelayed(sCoverFadeTimeout, COVER_FADE_SIGNAL_TIMEOUT_MS);
        Xp.log(Main.TAG + "cover swap armed, held for the wallpaper window");
    }

    private static void releaseOwedSwap() {
        Runnable r = sOwedSwap;
        sOwedSwap = null;
        if (r != null) r.run();
    }

    /** The view being faded out on the way back to the wallpaper. See armCoverFadeOut(). */
    static volatile View sCoverFadingOut;

    /**
     * Which album is on the cover view, as the 8x8 print artPrint() takes. Compared against the
     * one the next push carries, so that a track change fades and a re-composition of the same
     * album (the app's bias slider, a resend after a keyguard rebuild) does not.
     */
    static volatile int sShownArtPrint;

    /**
     * The live wallpaper's own TextureViews: hidden while the cover is over them, given back
     * when it goes.
     *
     * Giving them back only counts while the lock screen is actually in front.
     * keyguard_background_layer is not the keyguard's alone - the shade draws it as its own
     * backdrop over the desktop, which is how the cover could turn up behind the Control
     * Centre - so writing VISIBLE there off the lock screen leaves a surface on screen that
     * nobody is feeding. Measured on the device: exactly one bad frame, because MIUI sets it
     * straight back the moment that layer is drawn, which is why only the FIRST pull-down
     * after unlocking showed a stray wallpaper frame and the second was clean.
     *
     * So a hand-back we cannot make now is remembered instead, and paid the next time the
     * keyguard is in front (screen on, or a keyguard rebuild). That debt is the safety net the
     * old unconditional restore was: what must never happen is the wallpaper hidden with no
     * cover over it, which is a black lock screen.
     */
    static void setVideoSurfacesHidden(boolean hide, View bg, View fg) {
        if (!hide && !Main.onKeyguardNow()) {
            if (Main.sVideoWallpaper && !Main.sVideoWpOwed) {
                Main.sVideoWpOwed = true;
                Xp.log(Main.TAG + "off the lock screen: leaving the live wallpaper as MIUI left it,"
                        + " hand-back deferred");
            }
            return;
        }
        int vis = hide ? View.INVISIBLE : View.VISIBLE;
        if (bg != null) bg.setVisibility(vis);
        if (fg != null) fg.setVisibility(vis);
        Main.sVideoWpOwed = false;
    }

    static void releaseCoverGuard(View expected) {
        // detachCover posts cleanup. A replacement may own this observer by then.
        if (!VideoCoverPolicy.owns(sCoverGuarded, expected)) return;
        if (unlockCover == expected) {
            unlockCover = null;
            expected.animate().cancel();
        }
        View c = sCoverGuarded;
        ViewTreeObserver.OnPreDrawListener g = sCoverGuard;
        sCoverGuarded = null;
        sCoverGuard = null;
        if (c == null || g == null) return;
        try {
            c.getViewTreeObserver().removeOnPreDrawListener(g);
        } catch (Throwable ignored) {
        }
    }

    private static View sCoverGuarded;
    private static ViewTreeObserver.OnPreDrawListener sCoverGuard;

    /** keyguard_background_layer, which sits behind the whole clock stack. */
    static ViewGroup coverLayer() {
        View v = Main.sContainer;
        if (v == null) return null;
        int id = v.getResources().getIdentifier(
                "keyguard_background_layer", "id", "com.android.systemui");
        View layer = id == 0 ? null : v.getRootView().findViewById(id);
        return layer instanceof ViewGroup ? (ViewGroup) layer : null;
    }

    /**
     * The TextureView a live wallpaper is drawn into, in one of the keyguard's layers. It
     * carries no id - it is added in code by VideoDepthSurfaceHolder - so it is found by type,
     * and there is only ever one per layer.
     */
    static View videoSurfaceView(String layerId) {
        View v = Main.sContainer;
        if (v == null) return null;
        int id = v.getResources().getIdentifier(layerId, "id", "com.android.systemui");
        View layer = id == 0 ? null : v.getRootView().findViewById(id);
        if (!(layer instanceof ViewGroup)) return null;
        ViewGroup g = (ViewGroup) layer;
        for (int i = 0; i < g.getChildCount(); i++) {
            if (g.getChildAt(i) instanceof android.view.TextureView) return g.getChildAt(i);
        }
        return null;
    }

    /** One switch to the wallpaper process, for callers outside this file. */
    static void sendToWallpaper(String op, boolean on) {
        sendToWallpaper(op, on, 0L);
    }

    /**
     * The same, with the time the switch was decided at.
     *
     * For an answer that can also travel on a cover push: the push is built on the worker and
     * this is sent from the main thread, so the two can cross, and the one that arrives last is
     * not the one that was decided last. 0 = no time, for a switch that is not one of those.
     */
    static void sendToWallpaper(String op, boolean on, long decidedAt) {
        Context c = Main.sAppCtx;
        if (c == null) return;
        Intent out = wallpaperIntent(op);
        out.putExtra("on", on);
        if (decidedAt > 0L) out.putExtra("blurseq", decidedAt);
        ProbeGuard.send(c, out);
    }

    static void sendBlurToWallpaper(boolean on, boolean dim, long decidedAt) {
        Context c = Main.sAppCtx;
        if (c == null) return;
        Intent out = wallpaperIntent("lyricblur");
        out.putExtra("on", on);
        out.putExtra("blurdim", dim);
        if (decidedAt > 0L) out.putExtra("blurseq", decidedAt);
        ProbeGuard.send(c, out);
    }

    static Intent wallpaperIntent(String op) {
        Intent out = new Intent("com.os4.musiccover.WPROBE");
        out.setPackage("com.miui.miwallpaper");
        out.addFlags(Intent.FLAG_RECEIVER_FOREGROUND);
        out.putExtra("op", op);
        out.putExtra("reload", true);
        // Which kind of lock wallpaper this push is for. The wallpaper process cannot work it
        // out for itself - it only knows which engines it has BUILT, and those are built once
        // per process - and this side re-reads it before every push anyway. See videoPath().
        out.putExtra("video", Main.sVideoWallpaper);
        return out;
    }

    /**
     * Hands the wallpaper process the crossfade that belongs to the current response.
     *
     * It has to be told. Its own copy is a static that starts at 370 and is never persisted,
     * so a wallpaper process that restarts would fade on the number that goes with 0.38 while
     * the clock, the card and everything else moved on the slider's - which is the desync the
     * two of them were moved together to remove, arriving silently instead.
     *
     * Called when the setting changes, and again on every cover entry so a restart is caught
     * before it can be seen.
     */
    static void pushFadeMs(Context ctx) {
        if (ctx == null) return;
        ProbeGuard.send(ctx, wallpaperIntent("fadems")
                .putExtra("v", (int) Main.fadeMsFor(Main.sClockResponse)));
        Xp.log(Main.TAG + "wallpaper fade = " + Main.fadeMsFor(Main.sClockResponse) + "ms for response "
                + Main.sClockResponse);
    }

    /** Asks the wallpaper process to re-upload the art it already has on disk. */
    static void requestWallpaperReload(Context ctx) {
        ProbeGuard.send(ctx, wallpaperIntent("reload"));
        Xp.log(Main.TAG + "wallpaper reload requested");
    }

    /**
     * Composes and pushes off the main thread.
     *
     * Getting the RIGHT art is the fiddly part of a track change, not getting art at all.
     * Players fill the session bitmap in asynchronously, so at the instant the metadata arrives
     * there is often nothing there - and the media card thumbnail we fall back to is still the
     * PREVIOUS track (verified on device: the wallpaper came up as the last album while the card
     * already read the new one). So attempts are spaced out, the session is preferred over the
     * card until the last one, and artwork identical to what is already on the wallpaper is read
     * as "not updated yet" rather than accepted.
     *
     * That budget only means anything for a player that HAS a bitmap to fill in. One that
     * publishes only an artwork URI never will, and for it the session is not a source at all -
     * Bilibili hands over an i1.hdslb.com URL and no bitmap, on 2309 of the 2690 session reads
     * in a day's log - so every try spent on the session is spent knowing it comes back empty.
     * Measured before this was understood: 143 video switches waited an average of 1.6s, and 128
     * of them burned all fourteen tries, with the wallpaper sitting on the previous video the
     * whole time, before the card thumbnail was ever consulted once.
     */
    private static final int ART_TRIES = 14;
    /**
     * Checking costs a metadata read, so poll rather than wait in lumps: the player usually
     * fills the session bitmap in within a few hundred ms, and 700ms steps meant a track change
     * that missed by 50ms still cost the full 700. Fourteen tries covers the same ~1.6s window.
     */
    private static final long ART_RETRY_MS = 120L;
    /** When a skip was last asked for, and which way. See the TransportControls hook. */
    private static volatile long sSkipAt;
    private static volatile int sSkipDir;

    /** -1 when a skip back was pressed in the last few seconds, else 1 (next, or the song ending). */
    static int recentSkipDir() {
        return sSkipDir < 0 && android.os.SystemClock.uptimeMillis() - sSkipAt < 4000L ? -1 : 1;
    }
    private static volatile String sDeferredPreviousKey;
    private static volatile String sPredictedArtworkKey;
    private static volatile int sPredictedArtworkGen = -1;
    private static volatile int sPredictedRequestGen = -1;
    private static volatile String sPredictedOutgoingKey;

    /**
     * Someone asked the player to change track. Runs on whatever thread made the call, so it does
     * records the request and starts a guarded prediction when cached forward artwork exists.
     */
    static void noteSkip(int dir) {
        sSkipAt = android.os.SystemClock.uptimeMillis();
        sSkipDir = dir;
        if (!Main.sCoverMode || !Main.screenOn()) return;
        // Previous can restart the current song; do not predict its artwork.
        sDeferredPreviousKey = null;
        boolean previousChangesTrack = dir < 0 && Main.shouldAnimatePrevious();
        if (!PreviousArtworkPolicy.shouldAnimateSkip(dir, previousChangesTrack)) {
            if (dir < 0) Main.noteArtworkSeek();
            return;
        }
        Main.clearArtworkSeek();
        if (dir < 0 && !Main.hasPreviousQueueItem()) {
            // A first item may restart, do nothing, or wrap. Wait for actual track identity.
            sDeferredPreviousKey = Main.sTrackKey;
            return;
        }
        CoverCardLayer.beginSkipWait();
        // Previous may restart; only forward skips use the player's prefetched queue artwork.
        if (dir > 0) pushPredictedArtwork();
    }

    private static void pushPredictedArtwork() {
        Context ctx = Main.sAppCtx;
        if (ctx == null) return;
        if (!ArtworkPredictionPolicy.canSpeculate(Main.artworkTrackPackage(Main.sTrackKey))) return;
        Bitmap art = Prefetch.take(1);
        if (art == null) return;
        String predicted = Prefetch.predictedKey();
        String outgoing = Main.sTrackKey;
        if (predicted == null || Main.sameTrack(predicted, outgoing)
                || !Main.artworkTrackPackage(predicted).equals(Main.artworkTrackPackage(outgoing))) {
            art.recycle();
            return;
        }
        int gen = ++Main.sPushGen;
        sPredictedArtworkKey = predicted;
        sPredictedArtworkGen = -1;
        sPredictedOutgoingKey = outgoing;
        sPredictedRequestGen = gen;
        Main.worker().post(() -> {
            try {
                if (!Main.sCoverMode || !currentPush(gen, predicted)) return;
                // The prediction is valid only while its generation and outgoing session agree.
                // Publication carries the predicted key so queued UI work also survives confirmation.
                pushArtToWallpaper(ctx, true, art, gen, predicted);
                if (!currentPush(gen, predicted)) return;
                sArtPrint = artPrint(art);
                sArtPixels = artworkPixels(art);
                sArtW = art.getWidth();
                sArtH = art.getHeight();
                sArtLong = Math.max(sArtW, sArtH);
                sArtKey = predicted;
                sPredictedArtworkGen = gen;
                Main.sCtArt = android.os.SystemClock.uptimeMillis();
            } finally { art.recycle(); }
        });
        Main.worker().postDelayed(() -> {
            // A refused command must not leave a speculative cover on the current song.
            if (Main.sCoverMode && gen == Main.sPushGen
                    && Main.sameTrack(outgoing, Main.sTrackKey)) {
                sPredictedArtworkKey = null;
                pushArtAsync(true, true);
            }
        }, 2000L);
    }

    static boolean confirmPrefetchedArtwork(String key) {
        String predicted = sPredictedArtworkKey;
        boolean matched = Prefetch.wasPredicted(Main.artworkTrackTitle(key));
        sPredictedArtworkKey = null;
        int gen = sPredictedRequestGen;
        if (!ArtworkPredictionPolicy.canConfirm(gen, Main.sPushGen, matched,
                predicted != null && Main.sameTrack(predicted, key))) return false;
        // Metadata can confirm the song while its predicted bitmap is still being composed.
        // Keep that generation alive; the worker below runs after the pending publication.
        Main.worker().post(() -> {
            if (gen != Main.sPushGen || !Main.sameTrack(key, Main.sTrackKey)) return;
            if (sPredictedArtworkGen != gen || !Main.sameTrack(sArtKey, key)) {
                // A failed prediction must still allow the ordinary artwork source to answer.
                pushArtAsync(true, true);
                return;
            }
            sArtKey = key;
            upgradeArtwork(Main.sAppCtx, gen, key);
            startArtworkQualityWatch(Main.sAppCtx, gen, key);
        });
        return true;
    }

    static void confirmPreviousTrack(String key) {
        String outgoing = sDeferredPreviousKey;
        if (outgoing == null || Main.sameTrack(outgoing, key)) return;
        sDeferredPreviousKey = null;
        if (sSkipDir < 0 && android.os.SystemClock.uptimeMillis() - sSkipAt < 4000L) {
            CoverCardLayer.beginSkipWait(outgoing, key);
        }
    }

    /** What the wallpaper currently shows, coarsely, so a stale source can be recognised. */
    private static volatile int sArtPrint;
    private static volatile int[] sArtPixels;
    /** The last composed cover's inputs and the clock tint measured off it. Worker thread only. */
    private static String sTintKey = "";
    private static int sTintValue;
    /**
     * The size of that push, and the track it belonged to, so a WORSE source for the same track
     * can be refused.
     *
     * The fingerprint above cannot see a downgrade: the same cover at another size is a
     * different 8x8 hash, so it reads as a new picture. Measured on bilibili, which publishes an
     * 800x480 copy in its session while the video is in the foreground and later drops it, by
     * which point the media card's thumbnail holds a 144x86 one - the same cover at a fifth of
     * the width, composed into the same 1200x2608 wallpaper as an 8x upscale instead of a 1.5x
     * one. That is a visible loss of sharpness, and it arrives as a "new track", so without this
     * the cover gets worse while the track stays the same.
     */
    private static volatile int sArtW;
    private static volatile int sArtH;
    private static volatile int sArtLong;
    private static volatile String sArtKey = "";
    /**
     * Where a composed cover is handed to the wallpaper process. See writeSharedArt().
     *
     * MIUI's own wallpaper tree: mode 0777 and owned by the wallpaper app, and measured from
     * inside both processes - SystemUI writes and the wallpaper process reads, under Enforcing
     * SELinux and with the file made world-readable.
     */
    static final String SHARE_DIR = "/data/system/theme_magic/users/0/wallpaper";
    static final String SHARE_FILE = "mc_art_shared.jpg";

    /**
     * Puts a composed cover where the wallpaper process can read it, and answers the path - or
     * null when this process cannot write there, which sends the caller back to the broadcast.
     *
     * Readable by everyone on purpose: the two processes do not share a uid.
     */
    private static String writeSharedArt(byte[] jpg) {
        try {
            // Written beside it and renamed over it, as writeSource does: the wallpaper process
            // may still be reading the last track's file when a quick skip writes the next one.
            java.io.File f = new java.io.File(SHARE_DIR, SHARE_FILE);
            java.io.File tmp = new java.io.File(SHARE_DIR, SHARE_FILE + ".tmp");
            try (java.io.FileOutputStream out = new java.io.FileOutputStream(tmp)) {
                out.write(jpg);
            }
            tmp.setReadable(true, false);
            if (!tmp.renameTo(f)) throw new java.io.IOException("rename " + tmp + " -> " + f);
            return f.getAbsolutePath();
        } catch (Throwable t) {
            Xp.w(Main.TAG + "shared art write failed, carrying it in the broadcast: " + t);
            return null;
        }
    }

    static final String SHARE_SOURCE = "mc_src.raw";

    /** The source, where the wallpaper process can read it. See CoverCompose.writeSource(). */
    private static String writeSharedSource(Bitmap src, int w, int h, float bias, int fullBlur)
            throws java.io.IOException {
        java.io.File f = new java.io.File(SHARE_DIR, SHARE_SOURCE);
        CoverCompose.writeSource(f, src, w, h, bias, fullBlur);
        return f.getAbsolutePath();
    }

    static boolean isArtworkUpgrade(
            int oldWidth, int oldHeight, int width, int height) {
        return oldWidth > 0
                && oldHeight > 0
                && width >= oldWidth
                && height >= oldHeight
                && (width > oldWidth || height > oldHeight);
    }

    private static volatile int sMissingArtworkGen = -1;

    // Automatic track changes (a song ending and the player advancing itself) do not go through
    // TransportControls.skipToNext, so noteSkip()/pushPredictedArtwork() never run and there is no
    // predicted cover to bridge the gap. Some players publish the new session bitmap or the card
    // thumbnail a few seconds after the title; the normal 14x120ms retry window can expire while
    // the previous song's picture is still the only one available. A bounded grace window then
    // re-reads every source instead of confirming the old fingerprint as the new track's cover.
    private static volatile int sLateArtRounds;
    private static final int LATE_ART_ROUNDS = 2;
    private static final long LATE_ART_DELAY_MS = 1200L;

    private static boolean artworkRefreshActive() {
        return Main.sCoverMode;
    }

    private static final Runnable sQualityRefresh = new Runnable() {
        @Override
        public void run() {
            if (artworkRefreshActive() && sMissingArtworkGen == Main.sPushGen) {
                tryPushArt(Main.sAppCtx, ART_TRIES - 1, true, Main.sPushGen);
                return;
            }
            upgradeArtwork(
                    Main.sAppCtx,
                    Main.sPushGen,
                    Main.sTrackKey
            );
        }
    };

    private static final Runnable sMetadataArtWatch = new Runnable() {
        @Override public void run() {
            if (!Main.sCoverMode || !ArtworkChangePolicy.isYouTube(Main.sTrackKey)) return;
            upgradeArtwork(Main.sAppCtx, Main.sPushGen, Main.sTrackKey);

        }
    };

    static void refreshArtworkQuality() {
        Main.worker().removeCallbacks(sQualityRefresh);
        Main.worker().post(sQualityRefresh);
    }

    /** Whether the cover currently published belongs to this track identity. */
    static boolean artworkBelongsTo(String key) {
        return Main.sameTrack(key, sArtKey);
    }

    private static volatile long sLastMetadataRetryMs;

    /**
     * Called on every metadata update that resolves to the same track as the one already known.
     * Normally this only upgrades the artwork quality. But after an automatic track change whose
     * first reads still returned the previous song's picture (or no bitmap at all), the published
     * cover is not yet attributed to the new key; a later metadata update can carry the real
     * artwork, so restart a bounded fresh read instead of the quality-only upgrade that would
     * reject it on the key mismatch. Throttled so a metadata storm cannot restart the retry chain.
     */
    static void onMetadataMaybeRefresh(String key) {
        if (!Main.sCoverMode) return;
        if (artworkBelongsTo(key)) {
            refreshArtworkQuality();
            return;
        }
        long now = android.os.SystemClock.uptimeMillis();
        if (now - sLastMetadataRetryMs < 2000L) return;
        sLastMetadataRetryMs = now;
        Xp.log(Main.TAG + "metadata refresh for a track without its cover yet, re-reading artwork");
        pushArtAsync(true, true);
    }

    static void watchMetadataArtwork() {
        Main.worker().post(() -> {
            Main.worker().removeCallbacks(sMetadataArtWatch);
            if (!ArtworkChangePolicy.isYouTube(Main.sTrackKey)) return;
            // The callback already carries the bitmap; do not start a second polling chain.
            Main.worker().post(sMetadataArtWatch);
        });
    }

    private static void upgradeArtwork(Context ctx, int gen, String key) {
        upgradeArtwork(ctx, gen, key, false);
    }

    private static void upgradeArtwork(Context ctx, int gen, String key, boolean fresh) {
        if (ctx == null
                || gen != Main.sPushGen
                || !artworkRefreshActive()
                || !Main.sameTrack(key, Main.sTrackKey)
                || !Main.sameTrack(key, sArtKey)) {
            return;
        }

        try {
            Bitmap art = Main.sessionArtForTrack(ctx, key, fresh);
            if (art == null) return;

            int[] pixels = ArtworkChangePolicy.isYouTube(key) ? artworkPixels(art) : null;
            boolean replacement = ArtworkChangePolicy.changed(key, sArtW, sArtH, sArtPixels,
                    art.getWidth(), art.getHeight(), pixels)
                    || (Prefetch.isSpotifyArtwork(art, key) && artPrint(art) != sArtPrint);
            if (!replacement && !isArtworkUpgrade(
                    sArtW, sArtH,
                    art.getWidth(), art.getHeight())) {
                return;
            }

            if (gen != Main.sPushGen
                    || !Main.sameTrack(key, Main.sTrackKey)) {
                return;
            }

            Xp.log(Main.TAG + (replacement ? "replacing playback artwork " : "upgrading artwork ")
                    + sArtW + "x" + sArtH
                    + " -> " + art.getWidth() + "x" + art.getHeight());

            sArtPrint = artPrint(art);
            sArtPixels = pixels != null ? pixels : artworkPixels(art);
            sArtW = art.getWidth();
            sArtH = art.getHeight();
            sArtLong = Math.max(sArtW, sArtH);

            pushArtToWallpaper(ctx, true, art, gen, key);
        } catch (Throwable t) {
            Xp.log(Main.TAG + "artwork quality refresh failed: " + t);
        }
    }

    // Metadata callbacks still check immediately; polling is only a bounded safety net.
    static final int QUALITY_CHECKS = 10;

    static long artworkQualityDelayMs(int remaining) {
        return 500L;
    }

    private static void startArtworkQualityWatch(Context ctx, int gen, String key) {
        if (sSoftArtGen != gen || !shouldSoftenArtwork(sArtW, sArtH)) return;
        watchArtworkQuality(ctx, gen, key, QUALITY_CHECKS);
    }

    private static void watchArtworkQuality(
            final Context ctx,
            final int gen,
            final String key,
            final int remaining) {
        Main.worker().postDelayed(new Runnable() {
            @Override
            public void run() {
                if (gen != Main.sPushGen
                        || !artworkRefreshActive()
                        || sSoftArtGen != gen
                        || !Main.sameTrack(key, Main.sTrackKey)
                        || !shouldSoftenArtwork(sArtW, sArtH)) {
                    return;
                }

                upgradeArtwork(ctx, gen, key, true);

                if (remaining > 1 && shouldSoftenArtwork(sArtW, sArtH)) {
                    watchArtworkQuality(ctx, gen, key, remaining - 1);
                } else {
                    finishArtworkQualityWatch(ctx, gen, key);
                }
            }
        }, artworkQualityDelayMs(remaining));
    }

    static void pushArtAsync(final boolean on, final boolean fresh) {
        final Context ctx = Main.sAppCtx;
        if (ctx == null) return;
        final int gen = ++Main.sPushGen;
        Xp.log(Main.TAG + "HMCART pushArtAsync on=" + on + " fresh=" + fresh
                + " gen=" + gen + " key=" + Main.sTrackKey + " sArtKey=" + sArtKey
                + " sPrint=" + sArtPrint);
        // A fresh push is a real track change; the late-artwork grace window starts over.
        if (fresh) sLateArtRounds = 0;
        if (!on) {
            sArtPrint = 0;
            sArtPixels = null;
            sArtW = 0;
            sArtH = 0;
            sArtLong = 0;
            sArtKey = "";
            Main.worker().post(() -> pushArtToWallpaper(ctx, false, null, gen, null));
            return;
        }
        // Checked before every push rather than once per process. The user can send the
        // wallpaper back to "follow home" at any moment - from Settings, a theme, the wallpaper
        // carousel - and that silently removes the keyguard renderer this whole thing hangs off.
        // A cached "already fine" would mean the module never noticed and the user had to go
        // press a repair button, which is exactly what should not be necessary.
        Main.worker().post(new Runnable() {
            @Override
            public void run() {
                // Timed because it is the first thing on this worker and the artwork read is
                // queued behind it: whatever it costs, the track change pays before it starts.
                long t = android.os.SystemClock.uptimeMillis();
                android.os.Trace.beginSection("MC push.ensureLock");
                try {
                    ensureLockWallpaper(ctx);
                } finally {
                    android.os.Trace.endSection();
                }
                Main.sCtCheckMs = android.os.SystemClock.uptimeMillis() - t;
            }
        });
        // Not a track change (a bias tweak, a manual pushart): take whatever is there now.
        tryPushArt(ctx, fresh ? 0 : ART_TRIES - 1, fresh, gen);
    }

    private static void tryPushArt(final Context ctx, final int attempt, final boolean fresh,
                                   final int gen) {
        tryPushArt(ctx, attempt, fresh, gen, false);
    }

    /**
     * allowCard travels with the attempt because the first one is where the session gets judged.
     * When it answers with no bitmap there is nothing left to wait for on that side, and the
     * card thumbnail - which until then was read on the very last try only - can answer from the
     * next one instead. The try budget is untouched, so the worst case is exactly what it was;
     * what changes is that the common case stops spending it. The session is still asked first
     * on every attempt, so a player that does fill its bitmap in late is still picked up.
     */
    private static void tryPushArt(final Context ctx, final int attempt, final boolean fresh,
                                   final int gen, final boolean allowCard) {
        Main.worker().postDelayed(new Runnable() {
            @Override
            public void run() {
                if (gen != Main.sPushGen) {
                    Xp.log(Main.TAG + "art push superseded, dropping it");
                    return;
                }
                final String key = Main.sTrackKey;
                boolean last = attempt >= ART_TRIES - 1;
                int[] sessionBits = new int[1];
                android.os.Trace.beginSection("MC push.read");
                Bitmap art;
                int print;
                try {
                    art = Main.albumArtForTrack(ctx, last || allowCard, sessionBits, key);
                    print = art == null ? 0 : artPrint(art);
                } finally {
                    android.os.Trace.endSection();
                }
                // Reading a media session or waiting for the card can span another skip.
                if (gen != Main.sPushGen || !Main.sameTrack(key, Main.sTrackKey)) return;
                boolean presentationChanged = art != null
                        && ArtworkChangePolicy.isYouTube(Main.sTrackKey)
                        && Main.sameTrack(sArtKey, Main.sTrackKey)
                        && ArtworkChangePolicy.changed(Main.sTrackKey, sArtW, sArtH, sArtPixels,
                            art.getWidth(), art.getHeight(), artworkPixels(art));
                boolean awaitingUri = art != null
                        && shouldSoftenArtwork(art.getWidth(), art.getHeight())
                        && Prefetch.currentArtworkPending(key);
                boolean stale = fresh && !presentationChanged
                        && art != null
                        && sArtPrint != 0
                        && print == sArtPrint
                        && !isArtworkUpgrade(
                        sArtW, sArtH,
                        art.getWidth(), art.getHeight());
                // The same track, and the copy being offered is smaller than the one already on
                // the wallpaper. Only on a fresh push: a non-fresh one is an explicit "hand it
                // over again" - after the wallpaper process restarted it may have nothing at all
                // - and refusing there would leave the lock screen with no cover rather than a
                // soft one. "The same track" is sameTrack()'s question, and it has to be asked as
                // loosely as that: the keys one track arrives under disagree about everything but
                // the package and the title.
                boolean worse = fresh && art != null && sArtPrint != 0 && !stale
                        && !presentationChanged && sArtLong > 0 && Main.sameTrack(sArtKey, Main.sTrackKey)
                        && Math.max(art.getWidth(), art.getHeight()) < sArtLong;
                Xp.log(Main.TAG + "HMCART read gen=" + gen + " att=" + attempt + " last=" + last
                        + " key=" + key + " art=" + (art == null ? "null" : art.getWidth() + "x" + art.getHeight())
                        + " print=" + print + " sPrint=" + sArtPrint + " stale=" + stale + " worse=" + worse
                        + " awaitingUri=" + awaitingUri + " sArtKey=" + sArtKey);
                if ((art == null || stale || worse || awaitingUri) && !last) {
                    // 0 is "a session was there and carried no bitmap", which more tries will not
                    // change. -1 is "there was nothing to ask", which more tries might. Once the
                    // card is in it stays in, so this is worth looking at on any attempt - the
                    // session can turn up late - and declaring it once keeps the line off the log.
                    boolean bare = sessionBits[0] == 0 && !allowCard;
                    if (bare) {
                        Xp.log(Main.TAG + "session carries no bitmap at all, reading the card from here");
                    }
                    Xp.log(Main.TAG + "art " + (art == null ? "not ready"
                                    : awaitingUri ? "waiting for current URI" : stale ? "still the old one" : "smaller than the one up")
                            + ", retrying (" + (attempt + 2) + "/" + ART_TRIES + ")");
                    tryPushArt(ctx, attempt + 1, fresh, gen, allowCard || bare);
                    return;
                }
                if (stale) {
                    if (Main.sameTrack(key, sArtKey)) {
                        // The next track off the same album really does have the same cover.
                        Xp.log(Main.TAG + "same artwork as the last track, wallpaper left alone");
                        sArtKey = Main.sTrackKey;
                        startArtworkQualityWatch(ctx, gen, sArtKey);
                        return;
                    }
                    // The track identity changed but the only picture still matches the previous
                    // song: the source is lagging, not an album repeat. Do not relabel the old
                    // bitmap with the new key and do not leave the lock screen on it forever;
                    // re-run the read after a short delay, a bounded number of times.
                    if (sLateArtRounds < LATE_ART_ROUNDS && gen == Main.sPushGen
                            && Main.sameTrack(key, Main.sTrackKey)) {
                        sLateArtRounds++;
                        final int lateGen = gen;
                        final String lateKey = key;
                        Xp.log(Main.TAG + "track changed but artwork is still the previous one, "
                                + "late retry " + sLateArtRounds + "/" + LATE_ART_ROUNDS);
                        Main.worker().postDelayed(new Runnable() {
                            @Override
                            public void run() {
                                if (Main.sCoverMode && lateGen == Main.sPushGen
                                        && Main.sameTrack(lateKey, Main.sTrackKey)) {
                                    tryPushArt(ctx, 0, true, lateGen);
                                }
                            }
                        }, LATE_ART_DELAY_MS);
                    } else {
                        Xp.log(Main.TAG + "late artwork window exhausted for the new track; "
                                + "waiting for the next metadata/URI refresh");
                    }
                    return;
                }
                if (worse) {
                    // Waiting the tries out was the point: the session's own copy is often a
                    // moment behind the card's. It did not turn up, and the wallpaper keeps the
                    // bigger copy it already has - which is this same track's cover.
                    Xp.log(Main.TAG + "art " + art.getWidth() + "x" + art.getHeight()
                            + " is smaller than the " + sArtW + "x" + sArtH
                            + " already up for this track, wallpaper left alone");
                    return;
                }
                // Only when something is really going out. A push with no art leaves the
                // wallpaper showing what it already showed, and recording 0 here would claim it
                // was empty and disarm the stale-art check on the next track change.
                if (!currentPush(gen, key)) return;
                // A later metadata/URI callback must be able to publish the first image too.
                sMissingArtworkGen = art == null ? gen : -1;
                if (art != null) {
                    sArtPrint = print;
                    sArtPixels = artworkPixels(art);
                    sArtW = art.getWidth();
                    sArtH = art.getHeight();
                    sArtLong = Math.max(sArtW, sArtH);
                    sArtKey = key;
                }
                Xp.log(Main.TAG + "HMCART publish gen=" + gen + " key=" + key
                        + " " + sArtW + "x" + sArtH + " print=" + print
                        + " -> pushArtToWallpaper");
                Main.sCtTries = attempt + 1;
                Main.sCtArt = android.os.SystemClock.uptimeMillis();
                pushArtToWallpaper(ctx, true, art, gen, key);

                if (art != null) {
                    startArtworkQualityWatch(ctx, gen, sArtKey);
                }
            }
        }, attempt == 0 ? 0L : ART_RETRY_MS);
    }

    /**
     * The whole cover mechanism rests on the lock screen having a wallpaper of its OWN. MIUI
     * only builds a KeyguardImageEngineImpl - and with it the keyguard renderer whose texture we
     * replace - when the lock screen wallpaper is separate from the home one. Share one between
     * them and the wallpaper process creates a single engine with isLockScreen=false, so there
     * is nothing to hook and the cover silently does nothing at all.
     *
     * This is not hypothetical: the lock wallpaper got reset to "same as home" (dumpsys wallpaper
     * showed an empty "Lock wallpaper state" and mWhich=3), and the module went on reporting
     * cover mode on, art pushed, reload requested - with nowhere to draw it.
     *
     * Copying the current home wallpaper into the lock slot satisfies the requirement without
     * changing what the user sees: the lock screen keeps the same picture, it just owns a copy.
     */
    static boolean ensureLockWallpaper(Context ctx) {
        return ensureLockWallpaper(ctx, false);
    }

    /** When the check below last ran, and what it answered. See ensureLockWallpaper(). */
    private static volatile boolean secureVideo;
    static boolean videoOpening() {
        return secureVideo && Main.sVideoWallpaper && Main.sCoverMode && Main.screenOnCached()
                && !MiniPlayerScene.INSTANCE.getAodActive()
                && !MiniPlayerScene.INSTANCE.getKeyguardGoingAway() && !videoCoverSuppressed();
    }
    private static volatile int wallpaperRevision;
    static void observeLockType(Context ctx) {
        android.content.ContentResolver cr = ctx.getContentResolver();
        android.database.ContentObserver observer = new android.database.ContentObserver(Main.main()) {
            @Override public void onChange(boolean self) {
                try {
                    String type = android.provider.Settings.Secure.getString(cr, "flag_lock_wallpaper_type");
                    final int revision = ++wallpaperRevision;
                    final boolean wasVideo = Main.sVideoWallpaper;
                    secureVideo = "video".equalsIgnoreCase(type);
                    sWpCheckedAt = 0L;
                    if (secureVideo) {
                        Main.sVideoWallpaper = true;
                        Main.resetVideoGlass();
                    }
                    Main.worker().post(() -> {
                        String kind;
                        try { kind = wallpaperKind(ctx, "lock"); }
                        catch (Throwable error) { Xp.w("Lock type unavailable: " + error); return; }
                        if (revision != wallpaperRevision) return;
                        Main.main().post(() -> {
                            if (revision != wallpaperRevision) return;
                            Main.sVideoWallpaper = secureVideo || (kind != null && !Main.KIND_IMAGE.equals(kind));
                            sWpCheckedAt = 0L;
                            if (wasVideo && !Main.sVideoWallpaper && Main.sCover == sCoverGuarded
                                    && sCoverGuarded != null) {
                                sCoverGuarded.setVisibility(View.INVISIBLE);
                                Main.detachCover();
                            }
                            if (wasVideo != Main.sVideoWallpaper && Main.sCoverMode)
                                pushArtAsync(true, false);
                            if (Main.sVideoWallpaper) {
                                Main.resetVideoGlass();
                                Main.refreshVideoDepth();
                            }
                            ClockBackdropContrast.refresh();
                        });
                    });
                } catch (Throwable error) { Xp.w("Lock type refresh: " + error); }
            }
        };
        try {
            cr.registerContentObserver(android.provider.Settings.Secure.getUriFor("flag_lock_wallpaper_type"), false, observer);
        } catch (Throwable error) { Xp.w("Lock type observer: " + error); }
        observer.onChange(false);
    }

    private static volatile long sWpCheckedAt;
    private static volatile boolean sWpCheckedAnswer;

    /**
     * How long that answer stands. The check is the first thing on the worker before every push,
     * and the artwork read is queued behind it, so its cost lands in front of every track change:
     * two wallpaper files opened and their headers decoded, MIUI's records parsed for both slots,
     * and half a dozen binder calls - all to notice something the user changes by hand, at most
     * once in a while.
     *
     * A few seconds is the whole point: pressing next repeatedly is exactly when the delay shows,
     * and it is also exactly when nothing about the wallpaper can have changed. Anything slower
     * than this still gets the full check, and a forced one never consults this at all.
     */
    private static final long WP_CHECK_TTL_MS = 5000L;

    @SuppressLint("MissingPermission")
    static boolean ensureLockWallpaper(Context ctx, boolean force) {
        long now = android.os.SystemClock.uptimeMillis();
        if (!force && sWpCheckedAt != 0L && now - sWpCheckedAt < WP_CHECK_TTL_MS) {
            return sWpCheckedAnswer;
        }
        boolean r = checkLockWallpaper(ctx, force);
        sWpCheckedAt = android.os.SystemClock.uptimeMillis();
        sWpCheckedAnswer = r;
        return r;
    }

    // Runs inside com.android.systemui, which holds SET_WALLPAPER and
    // READ_WALLPAPER_INTERNAL. This APK neither has nor needs them - it is a library
    // for someone else's process, and lint has no way to know that.
    @SuppressLint("MissingPermission")
    private static boolean checkLockWallpaper(Context ctx, boolean force) {
        android.app.WallpaperManager wm = (android.app.WallpaperManager)
                ctx.getSystemService(Context.WALLPAPER_SERVICE);
        if (wm == null) return false;
        wallpaperDiag(ctx, wm, force ? "before forced copy" : "before push");
        // Before anything else, and before `force` too - forcing is the same setBitmap and
        // does the same damage. See wallpaperKind(): a live wallpaper on either slot cannot
        // survive being replaced with a still, and this is the only place that could do it.
        String lockKind = wallpaperKind(ctx, "lock");
        boolean live = secureVideo || (lockKind != null && !Main.KIND_IMAGE.equals(lockKind));
        Main.sVideoWallpaper = live;
        if (live) {
            // Nothing to repair, and nothing that may be written: setBitmap(FLAG_LOCK) would
            // unbind the live wallpaper for good. The cover still works - it just goes into
            // our own keyguard layer instead of the wallpaper process. See showVideoCover().
            Xp.log(Main.TAG + "the lock screen has a " + lockKind + " wallpaper of its own; leaving "
                    + "the wallpaper alone and drawing the cover in the keyguard layer");
            return false;
        }
        if (lockKind == null) {
            // Nothing of its own on the lock slot, so it is showing the home wallpaper - and
            // if that one is live, the lock screen IS that live wallpaper. Copying "the home
            // wallpaper" would get a still frame of it at best and the stock picture at worst,
            // and either way the animation is gone.
            String homeKind = wallpaperKind(ctx, "home");
            if (homeKind != null && !Main.KIND_IMAGE.equals(homeKind)) {
                Xp.log(Main.TAG + "the lock screen is following a " + homeKind + " home wallpaper. "
                        + "Leaving it alone rather than replacing it with a still of itself.");
                return false;
            }
        }
        if (!force) {
            try {
                android.os.ParcelFileDescriptor lock =
                        wm.getWallpaperFile(android.app.WallpaperManager.FLAG_LOCK);
                if (lock != null) {
                    try {
                        lock.close();
                    } catch (Throwable ignored) {
                    }
                    // The slot being populated is all the COVER needs. What the transition out
                    // of it needs as well is for the picture in there to be the size of the
                    // screen - see fitLockWallpaperToScreen().
                    fitLockWallpaperToScreen(wm);
                    return true;
                }
            } catch (Throwable t) {
                Xp.log(Main.TAG + "cannot read the lock wallpaper slot: " + t);
                return false;
            }
            Xp.log(Main.TAG + "lock screen has no wallpaper of its own - the keyguard "
                    + "wallpaper engine cannot exist, so the cover has nowhere to go. Giving it a "
                    + "copy of the home wallpaper.");
        }
        try {
            Bitmap home = homeWallpaper(wm);
            if (home == null) {
                Xp.log(Main.TAG + "no home wallpaper bitmap to copy");
                return false;
            }
            // At the screen's own size, deliberately. Whatever goes in this slot becomes the
            // texture the keyguard uploads, and every track change then has to rescale the
            // composed cover to it - on both sides. The home wallpaper here is 1579x3432, which
            // cost ~100ms a track for nothing: the picture is only ever shown on this screen.
            Bitmap fitted = home.getWidth() == Main.sScreenW && home.getHeight() == Main.sScreenH
                    ? home : centerCrop(home, Main.sScreenW, Main.sScreenH);
            wm.setBitmap(fitted, null, true, android.app.WallpaperManager.FLAG_LOCK);
            if (fitted != home) fitted.recycle();
            home.recycle();
            Xp.log(Main.TAG + "lock wallpaper set at " + Main.sScreenW + "x" + Main.sScreenH
                    + "; the keyguard engine will be rebuilt");
            wallpaperDiag(ctx, wm, "after copying home into lock");
            return true;
        } catch (Throwable t) {
            Xp.log(Main.TAG + "could not set a lock wallpaper: " + Log.getStackTraceString(t));
            return false;
        }
    }

    /**
     * The size of the last lock wallpaper this tried to re-fit, packed w<<32|h.
     *
     * Not a plain "done" flag: the user can change the wallpaper at any point and the next one
     * deserves its own attempt. What this stops is fighting the same picture over and over -
     * ensureLockWallpaper() runs before every art push, so a slot that cannot be rewritten would
     * otherwise be rewritten once per track change, forever.
     */
    private static volatile long sLockWpTried;

    /**
     * Puts an over-sized lock wallpaper back to the size of the screen, so leaving cover mode
     * can crossfade instead of cutting.
     *
     * Every frame of that crossfade re-uploads the WHOLE keyguard texture, and the texture is
     * the lock wallpaper at ITS OWN pixel size, not the screen's. Measured in the wallpaper
     * process, same phone, same 240ms fade, the only difference being the wallpaper's own
     * dimensions:
     *
     *   1200x2608 (= the screen)  12.5MB/frame  fine
     *   1579x3432 (1.7x)          21MB/frame    the GL thread falls behind far enough that the
     *                                           compositor picks up a half-built frame - the
     *                                           cover drawn small on black, in a corner
     *
     * So WallpaperProbe.fadeTooExpensive() refuses to fade above 1.5x the screen and swaps in
     * one frame instead. That is the right call at that point, but from the outside it reads as
     * "the transition only works if your wallpaper happens to be the right resolution", which is
     * not something anyone should have to know. The extra pixels buy nothing either way: the
     * picture is only ever drawn on this screen, and every draw throws them away. Re-fitting is
     * the same centre-crop ensureLockWallpaper() already applies to the copy it writes itself,
     * so both paths leave the slot in the same shape.
     *
     * Two things it will not do:
     *
     * - Touch a wallpaper whose aspect ratio is not the screen's. A picture that much wider is
     *   being used for something - the parallax a scrolling wallpaper pans through - and
     *   cropping it would change what the user SEES rather than only its resolution. A hard cut
     *   is the smaller harm.
     * - Take a second run at the same picture. See sLockWpTried.
     *
     * Runs on the art worker, off the main thread, and only from the branch where the lock slot
     * already holds a still of its own - live wallpapers returned above, long before this.
     */
    // Runs inside com.android.systemui, which holds SET_WALLPAPER and
    // READ_WALLPAPER_INTERNAL. This APK neither has nor needs them.
    @SuppressLint("MissingPermission")
    private static void fitLockWallpaperToScreen(android.app.WallpaperManager wm) {
        // Not while the wallpaper process sizes its texture to the screen (sTexFit, on by
        // default): that solves the same problem - a 2121x4712 wallpaper making every swap upload
        // 38MB and putting the crossfade over its own threshold - without writing anything. The
        // two must not both run, and if this one does, the user's depth cut-out goes with it:
        // MIUI segments the wallpaper the picker set, and nothing re-analyses a file we wrote.
        if (Main.sTexFit) return;
        int sw = Main.sScreenW, sh = Main.sScreenH;
        if (sw <= 0 || sh <= 0) return;
        int w = 0, h = 0;
        try {
            android.os.ParcelFileDescriptor fd =
                    wm.getWallpaperFile(android.app.WallpaperManager.FLAG_LOCK);
            if (fd == null) return;
            java.io.InputStream in = new android.os.ParcelFileDescriptor.AutoCloseInputStream(fd);
            try {
                android.graphics.BitmapFactory.Options b =
                        new android.graphics.BitmapFactory.Options();
                b.inJustDecodeBounds = true;
                android.graphics.BitmapFactory.decodeStream(in, null, b);
                w = b.outWidth;
                h = b.outHeight;
            } finally {
                try {
                    in.close();
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable t) {
            Xp.log(Main.TAG + "cannot measure the lock wallpaper: " + t);
            return;
        }
        if (w <= 0 || h <= 0) return;
        // The same gate the fade uses, and deliberately the same number: anything this leaves
        // alone is something WallpaperProbe will still agree to fade.
        if ((long) w * h * 2 <= (long) sw * sh * 3) return;
        float times = (float) (w * (double) h / (sw * (double) sh));
        // Aspect, to 1%. 1579x3432 and 1200x2608 are one picture at two resolutions; a panorama
        // is not, and centre-cropping one is a change nobody asked for.
        if (Math.abs((long) w * sh - (long) h * sw) * 100L > (long) h * sw) {
            Xp.log(Main.TAG + "lock wallpaper is " + w + "x" + h + ", " + Main.r2(times)
                    + "x the screen but not its shape - leaving it alone;"
                    + " the cover will swap in one frame rather than fade");
            return;
        }
        long size = ((long) w << 32) | (h & 0xffffffffL);
        if (sLockWpTried == size) return;
        sLockWpTried = size;
        Bitmap src = null, fitted = null;
        try {
            android.os.ParcelFileDescriptor fd =
                    wm.getWallpaperFile(android.app.WallpaperManager.FLAG_LOCK);
            if (fd == null) return;
            java.io.InputStream in = new android.os.ParcelFileDescriptor.AutoCloseInputStream(fd);
            try {
                android.graphics.BitmapFactory.Options o =
                        new android.graphics.BitmapFactory.Options();
                // Decoded straight down where a power of two allows it: the full 21MB only ever
                // existed to be thrown away, and this is a phone.
                o.inSampleSize = sampleSizeFor(w, h, sw, sh);
                o.inPreferredConfig = Bitmap.Config.ARGB_8888;
                src = android.graphics.BitmapFactory.decodeStream(in, null, o);
            } finally {
                try {
                    in.close();
                } catch (Throwable ignored) {
                }
            }
            if (src == null) {
                Xp.log(Main.TAG + "lock wallpaper could not be decoded for re-fitting");
                return;
            }
            fitted = src.getWidth() == sw && src.getHeight() == sh ? src : fitKeepingColour(src, sw, sh);
            wm.setBitmap(fitted, null, true, android.app.WallpaperManager.FLAG_LOCK);
            Xp.log(Main.TAG + "lock wallpaper was " + w + "x" + h + " (" + Main.r2(times)
                    + "x the screen) - re-fitted to " + sw + "x" + sh
                    + " so leaving cover mode can crossfade instead of cutting");
        } catch (Throwable t) {
            Xp.log(Main.TAG + "could not re-fit the lock wallpaper: " + Log.getStackTraceString(t));
        } finally {
            if (fitted != null && fitted != src) fitted.recycle();
            if (src != null) src.recycle();
        }
    }

    /**
     * centerCrop() with the source's colour space carried through.
     *
     * The shared one draws into `Bitmap.createBitmap(w, h, ARGB_8888)`, and that bitmap is
     * sRGB. Everywhere else in this module that is exactly right - what goes in is album art
     * that was composed here. Here it is the user's own wallpaper, which on this phone can be
     * a Display P3 photo, and drawing P3 into an sRGB bitmap gamut-clips it: saturated reds and
     * greens come back duller, permanently, in a file the user did not ask to have rewritten.
     * The OEM cares too - its upload path calls BitmapUtils.checkColorSpace() on every bitmap.
     *
     * Everything else about the crop is deliberately identical to centerCrop(), because
     * identical is the point: read off the dex, the OEM maps this texture to the screen with
     * AnimImageGLProgram.changeMvpMatrixCrop(), which is setIdentityM() plus a single scale on
     * whichever axis overflows - a centred scale-to-cover with no translation and no crop hint.
     * So the pixels this bakes into the file are the pixels that were already on screen.
     */
    private static Bitmap fitKeepingColour(Bitmap src, int w, int h) {
        Bitmap out = null;
        try {
            android.graphics.ColorSpace cs = src.getColorSpace();
            if (cs != null && !cs.equals(android.graphics.ColorSpace.get(
                    android.graphics.ColorSpace.Named.SRGB))) {
                out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888, src.hasAlpha(), cs);
                Xp.log(Main.TAG + "keeping the wallpaper's colour space: " + cs.getName());
            }
        } catch (Throwable t) {
            // A colour space the framework will not hand back to createBitmap. sRGB it is -
            // the same thing that happened before this method existed.
            Xp.log(Main.TAG + "cannot carry the wallpaper's colour space over: " + t);
        }
        if (out == null) return centerCrop(src, w, h);
        android.graphics.Canvas cv = new android.graphics.Canvas(out);
        float scale = Math.max((float) w / src.getWidth(), (float) h / src.getHeight());
        float dw = src.getWidth() * scale, dh = src.getHeight() * scale;
        cv.drawBitmap(src, null, new android.graphics.RectF(
                        (w - dw) / 2f, (h - dh) / 2f, (w + dw) / 2f, (h + dh) / 2f),
                new android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG));
        return out;
    }

    /** The largest power of two that still leaves the picture covering the screen. */
    private static int sampleSizeFor(int w, int h, int sw, int sh) {
        int s = 1;
        while (w / (s * 2) >= sw && h / (s * 2) >= sh) s *= 2;
        return s;
    }

    /**
     * What kind of wallpaper is on a slot - "image", "video", "sensor", "super_wallpaper", or
     * null when nothing here can say.
     *
     * This exists because getWallpaperFile(FLAG_LOCK) cannot tell two very different states
     * apart. It returns null when the lock screen follows the home wallpaper, and it returns
     * null when the lock screen has a LIVE wallpaper of its own, because a live wallpaper has
     * no bitmap file anywhere to hand back. ensureLockWallpaper read that null as the first
     * case and wrote a still copy of the home wallpaper into the lock slot - which is a
     * setBitmap(..., FLAG_LOCK), which unbinds the live wallpaper permanently. A user reported
     * exactly that: set a video lock wallpaper, play one track, and from then on the lock
     * screen is a still of the home wallpaper. Nothing here recorded what it replaced, so
     * leaving cover mode could not put it back either.
     *
     * Three sources, most authoritative first, all three read off the device:
     *
     * 1. MIUI's own record at /data/system/theme_magic/users/<u>/wallpaper/data/{lock,home}.xml.
     *    The root element is the answer - `wallpaper_data which="2" type="image"` - and the
     *    rest of the (38KB) tag is colour palettes. The files are 0777, so this needs no root,
     *    let alone the system uid SystemUI happens to have. Seen carrying last_type="video" on
     *    the home slot here, which is where the vocabulary is confirmed from.
     * 2. Settings.Secure `flag_lock_wallpaper_type` - lock only, and there is no home
     *    equivalent: `desktop_wallpaper_type` is unset in all three namespaces.
     * 3. Settings.Secure `constant_template_editor_info`, the lock screen editor's JSON, whose
     *    homeInfo/lockscreenInfo both carry a `resourceType`. The only source that covers home.
     *
     * Deliberately NOT WallpaperManager.getWallpaperInfo(FLAG_LOCK): on MIUI every wallpaper,
     * still or video, is drawn by the same com.miui.miwallpaper ImageWallpaper component, so
     * it answers "live" for all of them and distinguishes nothing.
     *
     * Unknown reads back as null, and null keeps the old behaviour. Being wrong in the shy
     * direction costs the cover on one phone; being wrong the other way costs someone their
     * wallpaper.
     */
    static String wallpaperKind(Context ctx, String slot) {
        boolean lock = "lock".equals(slot);
        String kind = kindFromMiui(lock);
        String from = "MiuiWallpaperManager";
        if (kind == null) {
            kind = kindFromThemeMagic(slot);
            from = "MIUI's " + slot + ".xml";
        }
        if (kind == null && lock) {
            kind = kindFromSettings(ctx, "flag_lock_wallpaper_type");
            from = "flag_lock_wallpaper_type";
        }
        if (kind == null) {
            kind = kindFromEditorInfo(ctx, lock ? "lockscreenInfo" : "homeInfo");
            from = "constant_template_editor_info";
        }
        // On every track change, so only when the answer moves. Which it does: this is
        // checked before each push precisely because the user can change the wallpaper at
        // any moment, and the interesting moment is the one where it just became a video.
        String last = "lock".equals(slot) ? sLockKindLogged : sHomeKindLogged;
        if (!java.util.Objects.equals(last, kind)) {
            Xp.log(Main.TAG + slot + " wallpaper is " + (kind == null ? "unknown" : kind)
                    + (kind == null ? " (neither MIUI's record nor Settings said)"
                                    : " per " + from));
            if ("lock".equals(slot)) sLockKindLogged = kind;
            else sHomeKindLogged = kind;
        }
        return kind;
    }

    private static String sLockKindLogged = "";
    private static String sHomeKindLogged = "";

    /**
     * MIUI's own answer, and the one to prefer: `MiuiWallpaperManager.getMiuiWallpaperType(which)`
     * is what MIUI asks itself, it returns the same vocabulary the files use ("image", "video",
     * "sensor", "super_wallpaper"), and both it and the SystemUI class holding the instance keep
     * their real names through R8 - so unlike everything below it, this should not need a new
     * heuristic per HyperOS version.
     *
     * `which` is 1 for home and 2 for lock, read off MiuiWallpaperManager's own constants rather
     * than assumed - though they do match WallpaperManager's FLAG_SYSTEM/FLAG_LOCK, and the
     * `which=` attribute in MIUI's XML agrees.
     */
    private static String kindFromMiui(boolean lock) {
        Object mgr = Main.sKgWallpaperMgr;
        if (mgr == null) return null;
        try {
            Object wm = Xp.getObjectField(mgr, "mMiuiWallpaperManager");
            if (wm == null) return null;
            int which = miuiWhich(wm.getClass(), lock);
            Object type = Xp.callMethod(wm, "getMiuiWallpaperType", which);
            String s = type == null ? null : type.toString();
            return s == null || s.isEmpty() ? null : s;
        } catch (Throwable t) {
            Xp.log(Main.TAG + "MiuiWallpaperManager could not say what the "
                    + (lock ? "lock" : "home") + " wallpaper is: " + t);
            return null;
        }
    }

    private static int miuiWhich(Class<?> wmCls, boolean lock) {
        String name = lock ? "MI_WALLPAPER_WHICH_LOCK" : "MI_WALLPAPER_WHICH_HOME";
        try {
            java.lang.reflect.Field f = wmCls.getDeclaredField(name);
            f.setAccessible(true);
            return f.getInt(null);
        } catch (Throwable ignored) {
            return lock ? 2 : 1;
        }
    }

    private static String kindFromThemeMagic(String slot) {
        java.io.InputStream in = null;
        try {
            // uid / 100000 is the user id - UserHandle.PER_USER_RANGE, and UserHandle's own
            // accessors for it are all @hide.
            java.io.File f = new java.io.File("/data/system/theme_magic/users/"
                    + (android.os.Process.myUid() / 100000)
                    + "/wallpaper/data/" + slot + ".xml");
            if (!f.canRead()) return null;
            in = new java.io.FileInputStream(f);
            org.xmlpull.v1.XmlPullParser p = android.util.Xml.newPullParser();
            p.setInput(in, null);
            for (int e = p.getEventType(); e != org.xmlpull.v1.XmlPullParser.END_DOCUMENT;
                    e = p.next()) {
                if (e != org.xmlpull.v1.XmlPullParser.START_TAG) continue;
                String type = p.getAttributeValue(null, "type");
                if (type != null && !type.isEmpty()) return type;
            }
        } catch (Throwable t) {
            Xp.log(Main.TAG + "cannot read MIUI's " + slot + " wallpaper record: " + t);
        } finally {
            if (in != null) {
                try {
                    in.close();
                } catch (Throwable ignored) {
                }
            }
        }
        return null;
    }

    private static String kindFromSettings(Context ctx, String key) {
        android.content.ContentResolver cr = ctx.getContentResolver();
        String[] got = new String[3];
        try {
            got[0] = android.provider.Settings.Secure.getString(cr, key);
            got[1] = android.provider.Settings.System.getString(cr, key);
            got[2] = android.provider.Settings.Global.getString(cr, key);
        } catch (Throwable ignored) {
        }
        for (String v : got) {
            if (v != null && !v.isEmpty()) return v;
        }
        return null;
    }

    /**
     * The lock screen editor's own record, which is the only one of these that covers the home
     * slot: there is no `desktop_wallpaper_type` key - checked on device, all three namespaces.
     *
     * `constant_template_editor_info` is a single Settings.Secure JSON blob written by
     * com.miui.aod, with the same shape under `homeInfo` and `lockscreenInfo`. Its
     * `resourceType` uses the same vocabulary as the XML's `type` - "image", "video".
     */
    private static String kindFromEditorInfo(Context ctx, String section) {
        try {
            String raw = android.provider.Settings.Secure.getString(
                    ctx.getContentResolver(), "constant_template_editor_info");
            if (raw == null || raw.isEmpty()) return null;
            org.json.JSONObject info = new org.json.JSONObject(raw)
                    .optJSONObject(section);
            if (info == null) return null;
            org.json.JSONObject wp = info.optJSONObject("wallpaperInfo");
            if (wp == null) return null;
            String type = wp.optString("resourceType", "");
            return type.isEmpty() ? null : type;
        } catch (Throwable t) {
            Xp.log(Main.TAG + "cannot read " + section + " from the editor info: " + t);
            return null;
        }
    }

    /** [diag] The last report, so a push that changes nothing prints nothing. */
    private static String sWallpaperDiag = "";

    /**
     * [diag] Everything the SystemUI side can see about how the two wallpapers are framed, for
     * the "lock screen and desktop do not line up" report: the screen, both slots' kinds and
     * file sizes, and MIUI's own record of each slot minus its colour palettes. The wallpaper
     * process logs the other half - where its renderers put the picture - as [MCWall] [diag].
     */
    // Runs inside com.android.systemui, which holds READ_WALLPAPER_INTERNAL.
    @SuppressLint("MissingPermission")
    private static void wallpaperDiag(Context ctx, android.app.WallpaperManager wm, String why) {
        try {
            StringBuilder sb = new StringBuilder();
            sb.append("screen=").append(Main.sScreenW).append('x').append(Main.sScreenH);
            try {
                android.util.DisplayMetrics dm = ctx.getResources().getDisplayMetrics();
                sb.append(" display=").append(dm.widthPixels).append('x')
                        .append(dm.heightPixels).append('@').append(dm.densityDpi);
            } catch (Throwable ignored) {
            }
            sb.append(" desired=").append(wm.getDesiredMinimumWidth()).append('x')
                    .append(wm.getDesiredMinimumHeight());
            for (String slot : new String[] {"home", "lock"}) {
                int flag = "lock".equals(slot) ? android.app.WallpaperManager.FLAG_LOCK
                                               : android.app.WallpaperManager.FLAG_SYSTEM;
                sb.append("\n  ").append(slot).append(": kind=")
                        .append(wallpaperKind(ctx, slot)).append(" file=");
                try {
                    android.os.ParcelFileDescriptor fd = wm.getWallpaperFile(flag);
                    if (fd == null) {
                        sb.append("none");
                    } else {
                        java.io.InputStream in =
                                new android.os.ParcelFileDescriptor.AutoCloseInputStream(fd);
                        try {
                            android.graphics.BitmapFactory.Options b =
                                    new android.graphics.BitmapFactory.Options();
                            b.inJustDecodeBounds = true;
                            android.graphics.BitmapFactory.decodeStream(in, null, b);
                            sb.append(b.outWidth).append('x').append(b.outHeight);
                        } finally {
                            in.close();
                        }
                    }
                } catch (Throwable t) {
                    sb.append("? (").append(t).append(')');
                }
                try {
                    sb.append(" id=").append(wm.getWallpaperId(flag));
                } catch (Throwable ignored) {
                }
                sb.append("\n  ").append(slot).append(" record: ").append(miuiRecord(slot));
            }
            String report = sb.toString();
            if (report.equals(sWallpaperDiag)) return;
            sWallpaperDiag = report;
            Xp.log(Main.TAG + "[diag] wallpaper (" + why + ")\n  " + report);
        } catch (Throwable t) {
            Xp.w(Main.TAG + "[diag] wallpaper report failed: " + t);
        }
    }

    /** [diag] MIUI's slot record as attributes, the ~100 palette/colour ones left out. */
    private static String miuiRecord(String slot) {
        java.io.InputStream in = null;
        try {
            java.io.File f = new java.io.File("/data/system/theme_magic/users/"
                    + (android.os.Process.myUid() / 100000)
                    + "/wallpaper/data/" + slot + ".xml");
            if (!f.canRead()) return "unreadable";
            in = new java.io.FileInputStream(f);
            org.xmlpull.v1.XmlPullParser p = android.util.Xml.newPullParser();
            p.setInput(in, null);
            for (int e = p.getEventType(); e != org.xmlpull.v1.XmlPullParser.END_DOCUMENT;
                    e = p.next()) {
                if (e != org.xmlpull.v1.XmlPullParser.START_TAG) continue;
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < p.getAttributeCount(); i++) {
                    String n = p.getAttributeName(i);
                    if (n.startsWith("palette") || n.startsWith("color")
                            || n.startsWith("allColors") || n.startsWith("partPalette")
                            || n.startsWith("partIsDeep") || n.startsWith("isDeep")) {
                        continue;
                    }
                    sb.append(n).append('=').append(p.getAttributeValue(i)).append(' ');
                }
                return sb.toString().trim();
            }
            return "empty";
        } catch (Throwable t) {
            return "? (" + t + ")";
        } finally {
            if (in != null) {
                try {
                    in.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    /** The lock screen's wallpaper (the home one when it has none of its own) as a small JPEG, for the app's preview. */
    @SuppressLint("MissingPermission")
    static byte[] lockWallpaperThumbnail(Context ctx, int width) throws java.io.IOException {
        android.app.WallpaperManager wm = (android.app.WallpaperManager)
                ctx.getSystemService(Context.WALLPAPER_SERVICE);
        Bitmap b = null;
        // HyperOS themes keep their current lock image outside WallpaperManager's fallback file.
        if (Main.sKgWallpaperMgr != null) try {
            Object miui = Xp.getObjectField(Main.sKgWallpaperMgr, "mMiuiWallpaperManager");
            if (miui != null) b = (Bitmap) Xp.callMethod(miui, "getFitScreenWallpaperPreview",
                    miuiWhich(miui.getClass(), true), ctx);
        } catch (Throwable t) {
            Xp.w(Main.TAG + "MIUI lock wallpaper preview unavailable: " + t);
        }
        android.os.ParcelFileDescriptor f = b == null
                ? wm.getWallpaperFile(android.app.WallpaperManager.FLAG_LOCK) : null;
        if (f != null) {
            try (java.io.InputStream in = new android.os.ParcelFileDescriptor.AutoCloseInputStream(f)) {
                b = android.graphics.BitmapFactory.decodeStream(in);
            }
        }
        if (b == null) b = homeWallpaper(wm);
        if (b == null) return null;
        float k = Math.min(1f, width / (float) b.getWidth());
        Bitmap small = Bitmap.createScaledBitmap(b, Math.max(1, Math.round(b.getWidth() * k)),
                Math.max(1, Math.round(b.getHeight() * k)), true);
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        small.compress(Bitmap.CompressFormat.JPEG, 85, out);
        return out.toByteArray();
    }

    /** The home wallpaper, decoded no larger than it needs to be for this screen. */
    // Runs inside com.android.systemui, which holds SET_WALLPAPER and
    // READ_WALLPAPER_INTERNAL. This APK neither has nor needs them - it is a library
    // for someone else's process, and lint has no way to know that.
    @SuppressLint("MissingPermission")
    private static Bitmap homeWallpaper(android.app.WallpaperManager wm) {
        try {
            android.os.ParcelFileDescriptor sys =
                    wm.getWallpaperFile(android.app.WallpaperManager.FLAG_SYSTEM);
            if (sys != null) {
                java.io.InputStream in =
                        new android.os.ParcelFileDescriptor.AutoCloseInputStream(sys);
                try {
                    android.graphics.BitmapFactory.Options o =
                            new android.graphics.BitmapFactory.Options();
                    o.inPreferredConfig = Bitmap.Config.ARGB_8888;
                    return android.graphics.BitmapFactory.decodeStream(in, null, o);
                } finally {
                    try {
                        in.close();
                    } catch (Throwable ignored) {
                    }
                }
            }
        } catch (Throwable t) {
            Xp.w(Main.TAG + "reading the home wallpaper file failed: " + t);
        }
        // A live or default home wallpaper has no file; render whatever is showing instead.
        try {
            Drawable d = wm.getDrawable();
            if (d instanceof BitmapDrawable) return ((BitmapDrawable) d).getBitmap();
        } catch (Throwable ignored) {
        }
        return null;
    }

    /**
     * Whether the cover has somewhere to go.
     *
     * Two conditions, and they are not the same one. The lock screen needs a wallpaper entry
     * of its own - about the ENTRY, not the picture: a copy of the home wallpaper counts, and
     * is exactly what ensureLockWallpaper() installs. And that wallpaper has to be a still
     * image, because a video or sensor one is drawn by an engine this module has nothing
     * hooked in, and ensureLockWallpaper will not (must not) convert it to a still.
     */
    // Runs inside com.android.systemui, which holds SET_WALLPAPER and
    // READ_WALLPAPER_INTERNAL. This APK neither has nor needs them - it is a library
    // for someone else's process, and lint has no way to know that.
    @SuppressLint("MissingPermission")
    static boolean hasLockWallpaper(Context ctx) {
        try {
            String kind = wallpaperKind(ctx, "lock");
            if (kind != null && !Main.KIND_IMAGE.equals(kind)) return false;
            android.app.WallpaperManager wm = (android.app.WallpaperManager)
                    ctx.getSystemService(Context.WALLPAPER_SERVICE);
            android.os.ParcelFileDescriptor f =
                    wm.getWallpaperFile(android.app.WallpaperManager.FLAG_LOCK);
            if (f == null) return false;
            try {
                f.close();
            } catch (Throwable ignored) {
            }
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /** Puts the lock screen back to following the home wallpaper. Undoes ensureLockWallpaper. */
    // Runs inside com.android.systemui, which holds SET_WALLPAPER and
    // READ_WALLPAPER_INTERNAL. This APK neither has nor needs them - it is a library
    // for someone else's process, and lint has no way to know that.
    @SuppressLint("MissingPermission")
    static void clearLockWallpaper(Context ctx) {
        try {
            android.app.WallpaperManager wm = (android.app.WallpaperManager)
                    ctx.getSystemService(Context.WALLPAPER_SERVICE);
            wm.clear(android.app.WallpaperManager.FLAG_LOCK);
            Xp.log(Main.TAG + "lock wallpaper cleared, back to following the home one");
        } catch (Throwable t) {
            Xp.w(Main.TAG + "clearLockWallpaper failed: " + t);
        }
    }

    /** A normalized sample makes content comparison independent of source resolution. */
    private static int[] artworkPixels(Bitmap source) {
        Bitmap readable = null, sample = null;
        try {
            readable = source.getConfig() == Bitmap.Config.HARDWARE
                    ? source.copy(Bitmap.Config.ARGB_8888, false) : source;
            sample = Bitmap.createScaledBitmap(readable, 8, 8, true);
            int[] pixels = new int[64];
            sample.getPixels(pixels, 0, 8, 0, 0, 8, 8);
            return pixels;
        } catch (Throwable ignored) {
            return null;
        } finally {
            if (sample != null && sample != readable) sample.recycle();
            if (readable != null && readable != source) readable.recycle();
        }
    }

    /** Coarse identity of an artwork: enough to tell one cover from another, cheap to take. */
    private static int artPrint(Bitmap b) {
        try {
            Bitmap s = Bitmap.createScaledBitmap(b, 8, 8, true);
            int[] px = new int[64];
            s.getPixels(px, 0, 8, 0, 0, 8, 8);
            s.recycle();
            return java.util.Arrays.hashCode(px);
        } catch (Throwable t) {
            return 0;
        }
    }

    /**
     * See CoverCompose.composeWallpaper(); kept here so the call sites read as they did. In card
     * mode the wallpaper is only the blurred backdrop - the square itself is CoverCardLayer.
     */
    private static Bitmap composeWallpaper(Bitmap src, int w, int h, float bias, int fullBlur) {
        return Main.effectiveCoverStyle().mode == CoverCardStyle.CARD
                ? CoverCompose.cardBackground(src, w, h, fullBlur)
                : CoverCompose.composeWallpaper(src, w, h, bias, fullBlur);
    }

    /** Fills w x h from the source without distorting it, the way CENTER_CROP would. */
    private static Bitmap centerCrop(Bitmap src, int w, int h) {
        Bitmap out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        android.graphics.Canvas cv = new android.graphics.Canvas(out);
        float scale = Math.max((float) w / src.getWidth(), (float) h / src.getHeight());
        float dw = src.getWidth() * scale, dh = src.getHeight() * scale;
        android.graphics.RectF dst = new android.graphics.RectF(
                (w - dw) / 2f, (h - dh) / 2f, (w + dw) / 2f, (h + dh) / 2f);
        cv.drawBitmap(src, null, dst, new android.graphics.Paint(
                android.graphics.Paint.FILTER_BITMAP_FLAG));
        return out;
    }
}
