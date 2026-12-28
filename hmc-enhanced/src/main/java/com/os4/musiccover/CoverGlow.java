// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 Lewewe (HyperMusicCover-Enhanced, https://github.com/Lewewe/HyperMusicCover-Enhanced)
package com.os4.musiccover;

import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.view.Choreographer;

/**
 * Decides what the wallpaper process draws over the big cover's blurred backdrop: WallpaperGlow.
 *
 * With the drift on, the artwork's colour regions roam while the lock screen is lit and fade out
 * with the screen going to the AOD. With it off the same regions stand still, the AOD included.
 */
final class CoverGlow {
    private CoverGlow() {}

    /**
     * The regions (CoverBackdropPalette) were sized and toned for a still image: huge and faint,
     * a drift of them could not be seen. Smaller and stronger when they move.
     */
    private static final float RADIUS_SCALE = 0.65f;
    private static final float ALPHA_SCALE = 2.0f;
    /** Beats arrive event-driven; this only watches slow scene changes. */
    private static final long POLL_MS = 250L;

    private static Bitmap sArt;
    private static float[][] sRegions;
    private static volatile int[] sColors;
    private static volatile String sColorsTrack = "";
    private static float[] sSpec;
    private static boolean sSpecDrift, sSpecMesh;
    private static volatile int[] sSample;
    private static boolean sPolling;
    private static boolean sSentOn, sSentDrift, sSentFlowOn, sSentFlowAnimate;
    private static float[] sSentSpec;
    private static long sSentBeatAt;

    /** BpmEstimator found a beat: send it right away instead of waiting for a poll. */
    static void onBeat() { kick(); }

    /** Something it goes by may have changed. Main thread. */
    static void kick() {
        Bitmap now = CoverCardLayer.currentArt();
        if (now != sArt) {
            sArt = now;
            if (now != null && !now.isRecycled()) palette(now);
        }
        boolean base = now != null && !now.isRecycled() && sRegions != null && Main.coverModeOn()
                && Main.effectiveCoverStyle().mode == CoverCardStyle.CARD
                && !CoverBackdrop.hidden();
        boolean drift = Main.sGlowDrift;
        // The mesh is a way of moving the colours; standing still they are always the regions.
        boolean mesh = drift && Main.sMeshBackdrop;
        // Stay on whenever the blurred artwork backdrop is visible, including while lyrics play.
        boolean on = base && (!drift || (Main.screenOnCached() && Main.keyguardLocked()
                && ClockCollapse.phase() != ClockCollapse.Phase.AOD));
        if (sRegions != null && (sSpec == null || sSpecDrift != drift || sSpecMesh != mesh)) {
            sSpec = mesh ? meshSpec() : spec();
            sSpecDrift = drift;
            sSpecMesh = mesh;
        }
        // The flow belongs to the lyrics/companion page; the cover and compact player keep the
        // static artwork backdrop, and the flow fades in over it when the page opens.
        boolean flowOn = drift && Main.coverModeOn() && !CoverBackdrop.hidden()
                && (LockLyrics.lyricsShowing() || LockLyrics.companionPage())
                && Main.screenOnCached() && Main.keyguardLocked()
                && ClockCollapse.phase() != ClockCollapse.Phase.AOD
                && !LockLyrics.underList() && !Main.coverFlowOccluded();
        // The background reacts to kicks, bass drops and strong low hits only; high-frequency
        // hits are left to the kaomoji's small bounce.
        long bounceAt = LockLyrics.bpmLowBounceAt();
        float bounceStrength = LockLyrics.bpmLowBounceStrength();
        boolean beatEvent = bounceAt != 0L && bounceStrength > 0f && bounceAt != sSentBeatAt;
        boolean beat = beatEvent && (on || flowOn);
        boolean changed = on != sSentOn || drift != sSentDrift || sSpec != sSentSpec;
        boolean glowBeat = beat && on;
        if (changed || glowBeat) {
            if (changed) {
                sSentOn = on;
                sSentDrift = drift;
                sSentSpec = sSpec;
            }
            if (beat) sSentBeatAt = bounceAt;
            send("glow", on, drift, changed ? sSpec : null,
                    glowBeat ? bounceStrength : 0f, glowBeat ? bounceAt : 0L);
        }
        // Full-screen cover without lyrics or the companion is a still frame; lyrics and the
        // companion bring the motion back. Song changes still crossfade the colours.
        boolean animate = Main.effectiveCoverStyle().mode != CoverCardStyle.FULL
                || LockLyrics.lyricsShowing() || LockLyrics.companionPage();
        boolean flowChanged = flowOn != sSentFlowOn || animate != sSentFlowAnimate;
        boolean flowBeat = beat && flowOn && animate && !glowBeat;
        if (flowChanged || flowBeat) {
            if (flowChanged) {
                sSentFlowOn = flowOn;
                sSentFlowAnimate = animate;
            }
            if (flowBeat) sSentBeatAt = bounceAt;
            sendFlow(flowOn, drift, animate,
                    flowBeat ? bounceStrength : 0f, flowBeat ? bounceAt : 0L);
        }
        // A beat can arrive at any time: poll while the glow or flow is on.
        if ((on || flowOn) && !sPolling) {
            sPolling = true;
            Choreographer.getInstance().postFrameCallbackDelayed(frame -> {
                sPolling = false;
                kick();
            }, POLL_MS);
        }
    }

    /** A restarted wallpaper process has forgotten all of it. */
    static void resend() {
        sSentSpec = null;
        sSentFlowOn = !sSentFlowOn;
        sSentFlowAnimate = !sSentFlowAnimate;
        kick();
    }

    /**
     * The cover colour the Xiaomi HDR highlight uses: the most frequent chromatic colour in the
     * cover's palette (the same colours the flow backdrop draws from), falling back to the
     * composed cover's average tint when no palette is available.
     */
    static int lyricHighlightColor() {
        int[] colors = sColors;
        if (colors != null && Main.sTrackKey.equals(sColorsTrack)) {
            float[] hsv = new float[3];
            for (int c : colors) {
                Color.colorToHSV(c, hsv);
                if (hsv[1] >= 0.12f && hsv[2] >= 0.15f) return c & 0x00ffffff;
            }
        }
        return Main.coverTint() & 0x00ffffff;
    }

    /**
     * A second cover colour near the highlight hue for long held notes: same palette, but only
     * a hue-adjacent, chromatic candidate so it cannot introduce a clashing accent.
     */
    static int lyricHighlightSecondary(int base) {
        int[] colors = sColors;
        if (colors == null || !Main.sTrackKey.equals(sColorsTrack)) return 0;
        float[] baseHsv = new float[3], hsv = new float[3];
        Color.colorToHSV(base & 0x00ffffff, baseHsv);
        for (int c : colors) {
            int rgb = c & 0x00ffffff;
            if (rgb == (base & 0x00ffffff)) continue;
            Color.colorToHSV(rgb, hsv);
            if (hsv[1] < 0.25f || hsv[2] < 0.2f) continue;
            float d = Math.abs(hsv[0] - baseHsv[0]);
            if (d > 180f) d = 360f - d;
            if (d >= 12f && d <= 40f) return rgb;
        }
        return 0;
    }

    private static void palette(Bitmap src) {
        Bitmap sample = Bitmap.createScaledBitmap(src, 32, 32, true);
        int[] pixels = new int[32 * 32];
        sample.getPixels(pixels, 0, 32, 0, 0, 32, 32);
        if (sample != src) sample.recycle();
        sSample = pixels;
        sColors = CoverBackdropPalette.colors(pixels);
        sColorsTrack = Main.sTrackKey;
        sRegions = CoverBackdropPalette.regions(sColors);
        sSpec = null;
    }

    /**
     * The mesh's control colours: the artwork averaged into a 4x4 grid, so a colour sits about
     * where the cover has it. Lifted and kept dark enough for the clock and the glass over it.
     */
    private static float[] meshSpec() {
        float[] out = new float[WallpaperGlow.MESH * 3];
        float[] hsv = new float[3];
        for (int row = 0; row < 4; row++) {
            for (int col = 0; col < 4; col++) {
                int r = 0, g = 0, b = 0;
                for (int y = row * 8; y < (row + 1) * 8; y++) {
                    for (int x = col * 8; x < (col + 1) * 8; x++) {
                        int c = sSample[y * 32 + x];
                        r += Color.red(c);
                        g += Color.green(c);
                        b += Color.blue(c);
                    }
                }
                Color.colorToHSV(Color.rgb(r / 64, g / 64, b / 64), hsv);
                if (hsv[1] > 0.1f) hsv[1] = Math.min(1f, hsv[1] * 1.4f + 0.1f);
                hsv[2] = Math.max(0.28f, Math.min(0.68f, hsv[2]));
                int color = Color.HSVToColor(hsv);
                int s = (row * 4 + col) * 3;
                out[s] = Color.red(color) / 255f;
                out[s + 1] = Color.green(color) / 255f;
                out[s + 2] = Color.blue(color) / 255f;
            }
        }
        return out;
    }

    private static float[] spec() {
        float[] out = new float[WallpaperGlow.REGIONS * WallpaperGlow.STRIDE];
        for (int i = 0; i < WallpaperGlow.REGIONS; i++) {
            float[] region = sRegions[i];
            int s = i * WallpaperGlow.STRIDE;
            int color = sColors[i % sColors.length];
            // Standing still too: the old faint baked regions left a light cover's backdrop much
            // brighter than the one people had got used to with the drift on.
            color = vivid(color, i);
            out[s] = region[0];
            out[s + 1] = region[1];
            out[s + 2] = region[2] * RADIUS_SCALE;
            out[s + 3] = Math.min(0.75f, region[3] * ALPHA_SCALE);
            out[s + 4] = Color.red(color) / 255f;
            out[s + 5] = Color.green(color) / 255f;
            out[s + 6] = Color.blue(color) / 255f;
        }
        return out;
    }

    /**
     * Over a blur of the same artwork its own colours vanish, saturation alone was not enough on a
     * one-hue cover: alternate deep and light regions so the drift reads as light moving.
     */
    private static int vivid(int color, int i) {
        float[] hsv = new float[3];
        Color.colorToHSV(color, hsv);
        hsv[1] = Math.min(1f, hsv[1] * 2f + 0.15f);
        hsv[2] = i % 2 == 0 ? 0.42f : 0.75f;
        return Color.HSVToColor(hsv);
    }

    private static void sendFlow(boolean on, boolean drift, boolean animate, float beat, long beatAt) {
        Context c = Main.sAppCtx;
        if (c == null) return;
        Intent out = CoverPush.wallpaperIntent("flow");
        out.putExtra("on", on);
        out.putExtra("drift", drift);
        out.putExtra("animate", animate);
        if (beatAt != 0L) {
            out.putExtra("beat", beat);
            out.putExtra("beatAt", beatAt);
        }
        ProbeGuard.send(c, out);
    }

    private static void send(String op, boolean on, boolean drift, float[] spec, float beat, long beatAt) {
        Context c = Main.sAppCtx;
        if (c == null) return;
        Intent out = CoverPush.wallpaperIntent(op);
        out.putExtra("on", on);
        out.putExtra("drift", drift);
        if (spec != null) out.putExtra("spec", spec);
        if (beatAt != 0L) {
            out.putExtra("beat", beat);
            out.putExtra("beatAt", beatAt);
        }
        ProbeGuard.send(c, out);
    }
}
