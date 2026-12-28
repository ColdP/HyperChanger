// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 Lewewe (HyperMusicCover-Enhanced, https://github.com/Lewewe/HyperMusicCover-Enhanced)
package com.os4.musiccover;

/** Ignore temporary buffering from a seek only while the same song remains active. */
final class ArtworkSeekPolicy {
    private ArtworkSeekPolicy() {}

    static boolean suppressTransient(boolean transientState, long now, long until,
                                     boolean sameSong) {
        return transientState && sameSong && now < until;
    }
}
