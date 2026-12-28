// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 Lewewe (HyperMusicCover-Enhanced, https://github.com/Lewewe/HyperMusicCover-Enhanced)
package com.os4.musiccover.maskapi;

/** What the HyperMask extension implements: how the big cover art changes track. */
public interface MaskEngine {
    /**
     * One frame, {@code seconds} into the change of track, in the user's chosen {@code style}.
     * {@code out} takes scale, offset down (in card sides), alpha, blur in dp, offset right (in card
     * sides) and tilt in degrees about the bottom edge: six for the outgoing card, then six for the
     * incoming one. {@code out[12]} above 0.5 draws the outgoing card on top. {@code back} is a
     * change to the previous track.
     *
     * @return false once the change has settled
     */
    boolean frame(int style, float seconds, boolean back, float[] out);
}
