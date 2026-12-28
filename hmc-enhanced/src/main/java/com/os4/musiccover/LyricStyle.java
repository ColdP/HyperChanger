// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 zyl6932 (HyperMusicCover, https://github.com/zyl6932/HyperMusicCover)
// Modifications Copyright (C) 2026 Lewewe (HyperMusicCover-Enhanced, https://github.com/Lewewe/HyperMusicCover-Enhanced)
package com.os4.musiccover;

/**
 * User-adjustable values for the module's own lyric view. No OEM classes are involved.
 *
 * The band the lyrics are centred in is set the way the square card is: a height as a share of
 * the room between the clock and the media card, and a place in what that leaves. It was an
 * offset and a gap in dp, and both only ever shrank the band - the offset trimmed the opposite
 * edge by twice itself, so "moving" the lyrics also cut lines off - and both were clamped away
 * silently once the room ran out. The gap is a fixed GAP_DP now.
 */
final class LyricStyle {
    /** Least room kept to the clock and the media card. */
    static final float GAP_DP = 16f;
    static final float MIN_FILL = 0.4f;
    /**
     * The band the lyrics are always drawn in.
     *
     * Every one of these was a slider and none of them is one now: the app has no row for any of
     * the five and loadState does not read them. They are the values this shipped with, except
     * the weight, which comes down from 600 to 500 - the one that was worth changing on the way
     * past. `op lyricstyle` still moves all five for the rest of the session.
     */
    static final String TRANSLATION_SIZE = "translationSize";
    static final LyricStyle DEFAULT = new LyricStyle(1f, 0.5f, 30f, 25f, 500, 12.5f);

    /** The band's height as a share of the room, MIN_FILL..1; never under MIN_ROWS rows. */
    final float fill;
    /** Where the band sits in the height it leaves over: 0 top, 0.5 centre, 1 bottom. */
    final float pos;
    final float sideDp;
    final float sizeSp;
    final int weight;
    final float translationSizeSp;
    private LyricStyle hyper;
    LyricStyle hyper() {
        if (hyper == null) hyper = new LyricStyle(fill, pos, sideDp, sizeSp, 520, translationSizeSp);
        return hyper;
    }

    private LyricStyle folded;

    /** Fit the shorter split-screen band without changing the saved typography. */
    LyricStyle folded() {
        if (folded == null) folded = new LyricStyle(fill, pos, sideDp,
                sizeSp * 0.8f, weight, translationSizeSp * 0.8f);
        return folded;
    }

    private LyricStyle sized;

    /** The same style at another main size, the translation scaled with it (the MIX Flip outer page). */
    LyricStyle sized(float sp) {
        LyricStyle s = sized;
        if (s == null || s.sizeSp != sp) sized = s = new LyricStyle(fill, pos, sideDp,
                sp, weight, translationSizeSp * sp / sizeSp);
        return s;
    }

    /** Rows of the main size the band may not shrink under. LyricView holds the same number. */
    private static final float MIN_ROWS = 2.4f;

    private LyricStyle(float fill, float pos, float sideDp, float sizeSp, int weight,
                       float translationSizeSp) {
        this.fill = fill;
        this.pos = pos;
        this.sideDp = sideDp;
        this.sizeSp = sizeSp;
        this.weight = weight;
        this.translationSizeSp = translationSizeSp;
    }

    /** Non-finite input changes nothing; finite input is kept inside the UI's supported range. */
    LyricStyle with(String key, float value) {
        if (!Float.isFinite(value)) return this;
        float f = fill, p = pos, side = sideDp, size = sizeSp, translation = translationSizeSp;
        int fontWeight = weight;
        if ("fill".equals(key)) f = clamp(value, MIN_FILL, 1f);
        else if ("pos".equals(key)) p = clamp(value, 0f, 1f);
        else if ("side".equals(key)) side = clamp(value, 0f, 64f);
        else if ("size".equals(key)) size = clamp(value, 18f, 36f);
        else if (TRANSLATION_SIZE.equals(key)) translation = clamp(value, 8f, 24f);
        else if ("weight".equals(key)) {
            // MiSans VF, the lock screen's font, has a weight axis that ends at 700.
            fontWeight = Math.max(300, Math.min(700, Math.round(value / 100f) * 100));
        } else return this;
        if (f == fill && p == pos && side == sideDp
                && size == sizeSp && fontWeight == weight && translation == translationSizeSp) return this;
        return new LyricStyle(f, p, side, size, fontWeight, translation);
    }

    boolean sameLayout(LyricStyle other) {
        return other != null && sideDp == other.sideDp && sizeSp == other.sizeSp
                && weight == other.weight && translationSizeSp == other.translationSizeSp;
    }

    /** Safe screen-space clipping band, written into a reusable two-float buffer. */
    boolean writeBand(float clockBottom, float cardTop, float density, float textPx, float[] out) {
        if (!Float.isFinite(clockBottom) || !Float.isFinite(cardTop)
                || !Float.isFinite(density) || !Float.isFinite(textPx)
                || density <= 0f || textPx <= 0f) return false;
        float minimum = MIN_ROWS * textPx;
        float room = cardTop - clockBottom;
        if (room < minimum) return false;
        float gap = Math.min(GAP_DP * density, (room - minimum) / 2f);
        float top = clockBottom + gap;
        float spare = cardTop - gap - top;
        float height = Math.max(minimum, spare * fill);
        top += (spare - height) * pos;
        float bottom = top + height;
        out[0] = top;
        out[1] = bottom;
        return true;
    }

    /**
     * The left edge of the text column; the column is the view's width less twice this.
     *
     * The column is columnPx wide and centred, with sideDp inside it. On a phone that is the
     * short side: upright it is the whole width and nothing changes. On a tablet it is the media
     * card's width plus a phone's card inset - see LyricView.column.
     */
    float sidePx(int viewWidth, int columnPx, float density, float textPx) {
        if (viewWidth <= 0 || density <= 0f) return 0f;
        float column = columnPx > 0 ? Math.min(viewWidth, columnPx) : viewWidth;
        float minTextWidth = Math.min(column, Math.max(120f * density, 4f * textPx));
        float margin = Math.min(sideDp * density, Math.max(0f, (column - minTextWidth) / 2f));
        return (viewWidth - column) / 2f + margin;
    }

    private static float clamp(float value, float min, float max) {
        return Math.max(min, Math.min(max, value));
    }
}
