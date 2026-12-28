// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 Lewewe (HyperMusicCover-Enhanced, https://github.com/Lewewe/HyperMusicCover-Enhanced)
package com.os4.musiccover;

import com.os4.musiccover.aliveapi.AliveHost;

/** Binds the hyper-stanza extension's host queries to the core module's state. */
final class CoverAliveHost implements AliveHost {
    static final CoverAliveHost INSTANCE = new CoverAliveHost();

    private CoverAliveHost() {
    }

    @Override public boolean isPlaying() { return LockLyrics.playing(); }

    @Override public boolean hdrEnabled() { return LockLyrics.sHdr; }

    @Override public String trackKey() { return Main.sTrackKey; }

    @Override public int coverTint() { return Main.coverTint(); }

    @Override public int highlightColor() { return CoverGlow.lyricHighlightColor(); }

    @Override public int highlightSecondary(int base) {
        return CoverGlow.lyricHighlightSecondary(base);
    }

    @Override public void log(String message) { Xp.log(message); }

    @Override public void warn(String message) { Xp.w(message); }

    @Override public int bpm() { return BpmEstimator.bpm(); }

    @Override public boolean spectrum(float[] out) { return BpmEstimator.spectrum(out); }
}
