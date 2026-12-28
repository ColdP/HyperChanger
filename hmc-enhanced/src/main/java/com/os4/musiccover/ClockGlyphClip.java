// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 Lewewe (HyperMusicCover-Enhanced, https://github.com/Lewewe/HyperMusicCover-Enhanced)
package com.os4.musiccover;

import android.view.View;
import java.util.WeakHashMap;

final class ClockGlyphClip {
    private static final WeakHashMap<View, State> states = new WeakHashMap<>();
    private static boolean supported = true;

    static void beforeDraw(View glyph) {
        if (!supported) return;
        try {
            boolean glass = Boolean.TRUE.equals(Xp.getObjectField(glyph, "isMiGlassEffectEnable"));
            State state = states.get(glyph);
            if (state == null) {
                state = new State();
                states.put(glyph, state);
            }
            int width = glyph.getWidth(), height = glyph.getHeight();
            if (!state.needsReset(glass, width, height)) return;
            // TimeView leaves its glyph-sized glass clip behind when glass is disabled.
            Xp.callMethod(glyph, "setMiGlassClip", 0f, 0f, (float) width, (float) height);
            state.applied(width, height);
        } catch (Throwable error) {
            supported = false;
            Xp.w("Clock glass clip reset unavailable: " + error);
        }
    }

    static final class State {
        private int width, height;
        private boolean dirty = true;

        boolean needsReset(boolean glass, int width, int height) {
            if (glass) {
                dirty = true;
                return false;
            }
            return width > 0 && height > 0 && (dirty || width != this.width || height != this.height);
        }

        void applied(int width, int height) {
            this.width = width;
            this.height = height;
            dirty = false;
        }
    }
}
