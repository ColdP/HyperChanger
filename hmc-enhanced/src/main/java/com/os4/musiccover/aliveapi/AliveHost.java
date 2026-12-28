// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 Lewewe (HyperMusicCover-Enhanced, https://github.com/Lewewe/HyperMusicCover-Enhanced)
package com.os4.musiccover.aliveapi;

/** Core host services an alive-lyrics extension needs. */
public interface AliveHost {
    boolean isPlaying();

    boolean hdrEnabled();

    String trackKey();

    int coverTint();

    int highlightColor();

    int highlightSecondary(int base);

    void log(String message);

    void warn(String message);

    /** The playing track's tempo, or 0 while it is not known. */
    default int bpm() {
        return 0;
    }

    /**
     * The last couple of seconds of the music in five bands, bass first, each 0..1 against its
     * recent peak. False, and {@code out} untouched, while nothing is being listened to.
     */
    default boolean spectrum(float[] out) {
        return false;
    }
}
