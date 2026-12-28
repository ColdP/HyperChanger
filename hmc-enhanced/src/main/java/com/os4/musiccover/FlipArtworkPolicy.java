// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 Lewewe (HyperMusicCover-Enhanced, https://github.com/Lewewe/HyperMusicCover-Enhanced)
package com.os4.musiccover;

/** Half-fold hysteresis and the cover's safe region above a horizontal hinge. */
final class FlipArtworkPolicy {
    private FlipArtworkPolicy() {}

    static boolean halfOpen(float degrees, boolean wasHalfOpen) {
        if (!Float.isFinite(degrees) || degrees < 0f || degrees > 180f) return wasHalfOpen;
        return wasHalfOpen ? degrees >= 35f && degrees <= 145f
                : degrees >= 45f && degrees <= 135f;
    }

    static boolean showLyrics(boolean halfFolded, boolean cover, boolean awake,
                              boolean enabled, boolean notificationCompact) {
        return halfFolded && cover && awake && enabled && !notificationCompact;
    }

    static float lyricsTop(float clockBottom, float hingeY) {
        return Float.isFinite(clockBottom) ? Math.max(clockBottom, hingeY) : hingeY;
    }

    static CoverCardStyle.Rect fit(CoverCardStyle.Rect normal, float clockBottom,
                                  float hingeY, float gap, float aspect, float progress) {
        if (normal == null || !(progress > 0f) || !Float.isFinite(hingeY)
                || !Float.isFinite(clockBottom)) return normal;
        float ratio = Math.min(1f, 1f / CoverCardStyle.finite(aspect, 0.5f, 2f, 1f));
        float top = Math.max(0f, clockBottom) + gap;
        float bottom = hingeY - gap;
        float side = Math.min(normal.side, Math.max(0f, bottom - top) / ratio);
        float artHeight = side * ratio;
        float normalTop = normal.y + normal.side * (1f - ratio) / 2f;
        float y = Math.max(top, Math.min(normalTop, bottom - artHeight))
                - (side - artHeight) / 2f;
        float p = Math.min(1f, progress);
        return new CoverCardStyle.Rect(normal.x + (normal.side - side) * 0.5f * p,
                normal.y + (y - normal.y) * p, normal.side + (side - normal.side) * p);
    }
}
