// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 Lewewe (HyperMusicCover-Enhanced, https://github.com/Lewewe/HyperMusicCover-Enhanced)
package com.os4.musiccover;

/** Wake at the renderer's actual next transition, including rapid groups and interludes. */
final class LyricTickPolicy {
    private LyricTickPolicy() {}

    static long delay(int position, long nextMove) {
        if (nextMove < 0) return 500L;
        return Math.max(1L, Math.min(500L, nextMove - position));
    }
}
