// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 Lewewe (HyperMusicCover-Enhanced, https://github.com/Lewewe/HyperMusicCover-Enhanced)
// Modifications Copyright (C) 2026 puhboo
package com.os4.musiccover;

/** A queue prediction belongs to one push generation and its still-confirmed outgoing song. */
final class ArtworkPredictionPolicy {
    private ArtworkPredictionPolicy() {}

    static boolean canSpeculate(String packageName) {
        return true;
    }

    static boolean canConfirm(int generation, int currentGeneration,
                              boolean matchingPrediction, boolean matchingTrack) {
        return generation == currentGeneration && matchingPrediction && matchingTrack;
    }

    static boolean canPublish(int generation, int currentGeneration, boolean confirmedTrack,
                              boolean predictedTrack, boolean outgoingTrack) {
        return generation == currentGeneration
                && (confirmedTrack || predictedTrack && outgoingTrack);
    }
}
