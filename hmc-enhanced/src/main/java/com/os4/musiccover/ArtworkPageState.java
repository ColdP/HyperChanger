// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 Lewewe (HyperMusicCover-Enhanced, https://github.com/Lewewe/HyperMusicCover-Enhanced)
package com.os4.musiccover;

/** Keeps the artwork in the media player when the selected lyric page has no words. */
final class ArtworkPageState {
    private boolean compactPreferred;

    void preferCompact() { compactPreferred = true; }

    void preferCover() { compactPreferred = false; }

    void onTrackChanged(boolean lyricsWereVisible, boolean sessionEnded) {
        if (sessionEnded) compactPreferred = false;
        else if (lyricsWereVisible) compactPreferred = true;
    }

    boolean compactWithoutLyrics(boolean lyricsEnabled, boolean hasLyrics) {
        return lyricsEnabled && !hasLyrics && compactPreferred;
    }
}
