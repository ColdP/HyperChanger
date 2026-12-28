// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 Lewewe (HyperMusicCover-Enhanced, https://github.com/Lewewe/HyperMusicCover-Enhanced)
package com.os4.musiccover;

/** Expanded content and unknown OEM states keep their own controls. */
public final class IslandGesturePolicy {
    /**
     * Concentric with the Xiaomi 17 Pro's screen corners, as iPhone's expanded island is: a
     * 190 px display corner less the card's even 29 px margin, at 3.25 px per dp.
     */
    public static final int DEFAULT_RADIUS_DP = 50;
    public static final int MIN_RADIUS_DP = 12;
    public static final int MAX_RADIUS_DP = 64;
    /** A held island grows steadily until it expands, as measured on iOS 27. */
    private static final float HOLD_GROW = 0.15f;

    private IslandGesturePolicy() {
    }

    static boolean remap(boolean enabled, String state) {
        return enabled && ("BigIsland".equals(state) || "SmallIsland".equals(state)
                || "ShowOnceBigIsland".equals(state));
    }

    public static int radius(int dp) {
        return Math.max(MIN_RADIUS_DP, Math.min(MAX_RADIUS_DP, dp));
    }

    public static final int MAX_EXTRA_LENGTH_DP = 100;

    public static int extraLength(int dp) {
        return Math.max(0, Math.min(MAX_EXTRA_LENGTH_DP, dp));
    }

    /** How far in from the bottom edge a corner of [radius] reaches, [x] in from the side. */
    static float cornerReach(float radius, float x) {
        if (x >= radius) return 0f;
        float dx = radius - Math.max(0f, x);
        return radius - (float) Math.sqrt(radius * radius - dx * dx);
    }

    /**
     * Upward shift that keeps a box ending at [bottom] inside both bottom corners of a card
     * [width] by [height]; zero when the box already clears them.
     */
    static float bottomCornerLift(float radius, float width, float height, float left, float right,
                                  float bottom) {
        float reach = Math.max(cornerReach(radius, left), cornerReach(radius, width - right));
        return Math.max(0f, bottom - (height - reach));
    }

    /** How far a row starting at [contentTop] must move down to sit [gap] below the lens. */
    static float cameraPadding(float lensBottom, float contentTop, float gap) {
        return Math.max(0f, lensBottom + gap - contentTop);
    }

    /**
     * HyperOS sizes an updated card by the height it was last laid out at, which may be one this
     * module gave it, even after the module took it back: a hidden card lays out late. [given]
     * maps each height given to the one HyperOS had asked for. Taken as new, the card grew on
     * every update (a hotspot's count, a download's progress) or stayed tall once switched off.
     */
    static int nativeHeight(int measured, java.util.Map<Integer, Integer> given) {
        Integer asked = given == null ? null : given.get(measured);
        return asked != null ? asked : measured;
    }

    /** How much a held island has grown, reaching its limit as it expands. */
    static float holdScale(long ms, long holdMs) {
        return 1f + HOLD_GROW * Math.max(0f, Math.min(1f, ms / (float) holdMs));
    }

    // An app thrown at the camera, after an iPhone measured frame by frame; ms from the start of
    // the close. The window slides behind the camera, which swells black as it swallows it, shrinks
    // back to the island's height, and only then shoots out sideways.
    static final long FLIGHT_MS = 400L;
    private static final long FLIGHT_TILT_MS = 80L;
    private static final float FLIGHT_MAX_DEGREES = 30f;
    private static final float FLIGHT_STRAIGHT = 0.12f;
    private static final float FLIGHT_BLUR = 22f;
    private static final float FLIGHT_BLUR_SMALL = 260f;
    private static final long[] LAND_AT = {210L, 400L, 560L};
    static final long LAND_START_MS = LAND_AT[0];
    /** Before the camera is back to size, so that the island never stands still as a dot. */
    static final long LAND_OPEN_MS = 510L;
    static final long LAND_END_MS = 1080L;
    private static final long LAND_CONTENT_MS = 590L;
    private static final float[] LAND_HEIGHT = {1.28f, 1f};
    private static final double OPEN_DAMPING = 0.76;
    private static final double OPEN_SPEED = 17.4;

    private static float ease(float p) {
        float c = Math.max(0f, Math.min(1f, p));
        return c * c * (3f - 2f * c);
    }

    private static float keyed(long ms, float from, float[] values) {
        float value = from;
        for (int i = 0; i < values.length; i++)
            value += (values[i] - value) * ease((ms - LAND_AT[i]) / (float) (LAND_AT[i + 1] - LAND_AT[i]));
        return value;
    }

    private static float spring(double seconds) {
        return spring(seconds, OPEN_DAMPING, OPEN_SPEED);
    }

    private static float spring(double seconds, double damping, double speed) {
        if (seconds <= 0) return 0f;
        double swing = speed * Math.sqrt(1 - damping * damping);
        double decay = damping * speed;
        return (float) (1 - Math.exp(-decay * seconds)
            * (Math.cos(swing * seconds) + decay / swing * Math.sin(swing * seconds)));
    }

    /** The island's width out of its own; {@code round} is its height out of that width. */
    static float landWidth(long ms, float hole, float round) {
        float dot = keyed(ms, hole, new float[] {Math.min(1f, 1.6f * round), Math.min(1f, 1.05f * round)});
        return dot + (1f - dot) * spring((ms - LAND_OPEN_MS) / 1000.0);
    }

    static float landHeight(long ms, float hole) {
        return keyed(ms, hole, LAND_HEIGHT);
    }

    // iOS 27, measured frame by frame: a card closing, and two islands running together.
    static final long CLOSE_END_MS = 760L;
    static final long OPEN_END_MS = 720L;
    /** A card closes to this much of its pill's width before it opens out to it. */
    static final float CLOSE_PAST = 0.74f;
    /** How far it rises meanwhile, out of the screen's width. */
    static final float CLOSE_LIFT = 7f / 720f;
    /** Two islands become one this wide, out of the wider one, before it bursts open. */
    static final float MERGED = 0.9f;
    /** How far two islands reach for each other, out of the height of the lower one. */
    static final float NECK = 0.48f;
    private static final long REOPEN_MS = 290L;
    private static final long BURST_MS = 140L;

    /** How much of the way from card to pill is left. */
    static float closeLeft(long ms) {
        return 1f - spring(ms / 1000.0, 0.8, 12.5);
    }

    static float reopen(long ms) {
        return spring((ms - REOPEN_MS) / 1000.0);
    }

    static float cardOut(long ms) {
        return 1f - ease(ms / 150f);
    }

    /** The pill's own content: only as it opens out when alone, as the card leaves beside another. */
    static float pillIn(long ms, boolean alone) {
        return ease((ms - (alone ? REOPEN_MS + 40 : 130)) / 200f);
    }

    static float merge(long ms) {
        return ease(ms / 190f);
    }

    static float burst(long ms) {
        return spring((ms - BURST_MS) / 1000.0);
    }

    static float cardIn(long ms) {
        return ease((ms - BURST_MS - 50) / 200f);
    }

    /** How far towards a closing card the other island still is: it barely moves, the card leaves it. */
    static float apart(long ms) {
        return 0.12f * (1f - spring((ms - 180) / 1000.0));
    }

    /** How far an island is drawn into the camera while an app lands there. */
    static float landPull(long ms) {
        return ease((ms - 60) / 260f) * (1f - landOpen(ms));
    }

    /** iOS 27's island taking an app in beside another: up to its peak in 80ms, back by 250ms, a touch past. */
    static float landBounce(long ms) {
        double t = (ms - 260) / 1000.0;
        return t <= 0 ? 0f : (float) (Math.exp(-8 * t) * Math.sin(12.5 * t) / 0.443);
    }

    /** iOS 27: the small island comes out of the main one smaller than it, then grows to its height. */
    static float besideHeight(long ms) {
        return 0.6f + 0.4f * Math.min(1f, landOpen(ms));
    }

    static float landOpen(long ms) {
        return spring((ms - LAND_OPEN_MS) / 1000.0);
    }

    /** How strongly two islands that part still hold together. */
    static float neckLeft(long ms) {
        return 1f - ease((ms - 260) / 200f);
    }

    /** How much more than its height the island swells as its app leaves from under it. */
    static float launchSwell(float p) {
        return 0.45f * (p < 0.3f ? ease(p / 0.3f) : 1f - ease((p - 0.3f) / 0.5f));
    }

    /** How much of the island's cover and waveform shows. */
    /**
     * Whether an incoming island outranks the one held, the music first unless the other has a
     * higher priority; null when neither or both are music, so HyperOS's own rule decides.
     */
    static Boolean musicRanks(boolean heldMusic, boolean incomingMusic, int heldPriority, int incomingPriority) {
        if (heldMusic == incomingMusic) return null;
        if (incomingMusic) return incomingPriority >= heldPriority ? Boolean.TRUE : null;
        return heldPriority >= incomingPriority ? Boolean.FALSE : null;
    }

    static float landContent(long ms) {
        return ease((ms - LAND_CONTENT_MS) / 180f);
    }

    /** The tilt of a window dragged this far sideways: upright around the middle, then its top leans towards the camera. */
    static float flightDegrees(float moved, int screenWidth) {
        if (screenWidth <= 0) return 0f;
        float past = Math.max(0f, Math.abs(moved) / screenWidth - FLIGHT_STRAIGHT);
        return -Math.signum(moved) * Math.min(FLIGHT_MAX_DEGREES, 200f * past);
    }

    /** Leans at once, fastest at first, and is still leaning when the camera takes it. */
    static float flightTilt(long ms) {
        float left = 1f - Math.max(0f, Math.min(1f, ms / (float) FLIGHT_TILT_MS));
        return 1f - left * left;
    }

    /**
     * Strongest once the window is down to a fifth of the screen. SurfaceFlinger multiplies a blur by its layer's alpha, and the launcher fades the window out
     * as exp(-0.00054 ms^1.5), measured on a 17 Pro: ask for that much more.
     */
    /** Each of {@code layers} blur layers' share: stacked, their radii add up as squares. */
    static int flightBlur(long ms, int layers) {
        // In the window's own pixels, so it shrinks along with it: as on iPhone, its content still shows through.
        float blur = FLIGHT_BLUR * flightTilt(ms) + FLIGHT_BLUR_SMALL * ease(ms / 360f);
        return (int) Math.min(400, blur / Math.sqrt(Math.max(1, layers))); // HyperOS takes no more than 400
    }

    /** The window comes in upright, and small enough to end up behind the swollen camera. */
    static float flightWidth(float islandHeight) {
        return islandHeight * 0.95f;
    }

    /** How much of the window is left beside another island: gone into the camera before it turns see-through. */
    /** Beside another island the window fades as it reaches it, so none of it shows below. */
    static float flightFade(long ms) {
        return 1f - ease((ms - 190) / 90f);
    }

    static float flightSwallow(long ms) {
        return 1f - 0.75f * ease((ms - 215) / 120f);
    }

    // iOS 27's artwork in the card, measured frame by frame.
    static final long ART_PAUSE_MS = 520L;
    static final long FLIP_MS = 830L;
    /** Degrees turned, one every 30th of a second. */
    private static final float[] FLIP_TURN =
        {0f, 10f, 27f, 47f, 70f, 90f, 111f, 130f, 146f, 159f, 169.5f, 175f, 178f, 180f};

    /** How far the artwork is on its way into or out of its paused look; passes the end and returns. */
    static float artPause(long ms) {
        return spring(ms / 1000.0, 0.667, 16.5);
    }

    static float flipTurn(long ms) {
        float at = Math.max(0f, ms * 30f / 1000f);
        int i = (int) at;
        return i >= FLIP_TURN.length - 1 ? 180f : FLIP_TURN[i] + (FLIP_TURN[i + 1] - FLIP_TURN[i]) * (at - i);
    }

    /** The picture's blur out of its width: the old one softens, the new one comes in far softer and clears. */
    static float flipBlur(long ms, boolean turned) {
        return turned ? 0.1f * (1f - ease((ms - 230) / 570f)) : 0.035f * ease(ms / 130f);
    }

    /** How much white lies over the new picture as it comes round. */
    static float flipLift(long ms) {
        return 0.3f * (1f - ease((ms - 200) / 270f));
    }

    static float flightProgress(long ms) {
        float left = 1f - Math.max(0f, Math.min(1f, ms / (float) FLIGHT_MS));
        return 1f - left * left;
    }

    /**
     * Clip radius while the island morphs between pill and expanded card. A radius at least the
     * pill's half height simply caps the native min(height / 2, radius); a smaller one eases in
     * from the pill so the compact island never loses its round ends.
     */
    static float clipRadius(float height, float pillHeight, float expandedHeight, float radius) {
        float half = height / 2f;
        float pillHalf = pillHeight / 2f;
        if (radius >= pillHalf) return Math.min(half, radius);
        float span = expandedHeight - pillHeight;
        float p = span <= 0f ? 1f : Math.max(0f, Math.min(1f, (height - pillHeight) / span));
        return Math.min(half, pillHalf + (radius - pillHalf) * p);
    }
}
