// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 puhboo
package com.os4.musiccover;

/** Room the companion page needs between the clock and the media card. */
final class CompanionLayout {
    private CompanionLayout() {}

    /** Leave a small readable block plus both cover-sized gaps below an oversized clock. */
    static float clockRoom(float currentRoom, float mediaTop, float density) {
        if (!Float.isFinite(mediaTop) || !Float.isFinite(density) || density <= 0f) return currentRoom;
        // Room for the mascot and its line at full size; the clock shrinks to make it.
        float limit = mediaTop - (72f + 2f * CoverCardStyle.GAP_DP) * density;
        return Float.isFinite(currentRoom) ? Math.min(currentRoom, limit) : limit;
    }

    static float fitScale(float width, float height, float contentWidth, float contentHeight) {
        if (!Float.isFinite(width) || !Float.isFinite(height) || !Float.isFinite(contentWidth)
                || !Float.isFinite(contentHeight) || width <= 0f || height <= 0f
                || contentWidth <= 0f || contentHeight <= 0f) return 0f;
        return Math.min(1f, Math.min(width / contentWidth, height / contentHeight));
    }
}
