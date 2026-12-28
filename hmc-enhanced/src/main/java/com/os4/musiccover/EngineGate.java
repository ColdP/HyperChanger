// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 HyperChanger merge.
//
// Mutual exclusion between the host's legacy music runtime
// (btm.m.os4.systemuihook.hypermusiccover.Main, driven together with HyperSystemUiModule)
// and the merged HyperMusicCover-Enhanced engine (com.os4.musiccover.Main). Both hook the same
// SystemUI media/cover/clock/island surfaces, so exactly one engine may install.
//
// The choice lives in the host's remote-preferences group "hyper_system_ui_hook" (the same
// group the legacy engine already reads), written by the HyperChanger settings screen and
// synced to the SystemUI process by LSPosed. The default is LEGACY so an install without an
// explicit switch keeps every existing behaviour; the HMCE settings entry flips it to
// ENHANCED and asks the user to restart SystemUI.
package com.os4.musiccover;

import android.content.SharedPreferences;

import io.github.libxposed.api.XposedInterface;

public final class EngineGate {

    public static final String PREFS_GROUP = "hyper_system_ui_hook";
    public static final String KEY = "hmc_engine";
    public static final String LEGACY = "legacy";
    public static final String ENHANCED = "enhanced";

    private EngineGate() {
    }

    /** True when the merged HMCE engine should own the music/cover/island hooks. */
    public static boolean isEnhanced(SharedPreferences prefs) {
        if (prefs == null) return false;
        try {
            return ENHANCED.equals(prefs.getString(KEY, LEGACY));
        } catch (Throwable t) {
            // Preferences unavailable (framework/scope timing): fail safe to the legacy
            // engine rather than installing two competing hook sets.
            return false;
        }
    }

    /** True when the merged HMCE engine should own the music/cover/island hooks. */
    public static boolean isEnhanced(XposedInterface api) {
        if (api == null) return false;
        try {
            return isEnhanced(api.getRemotePreferences(PREFS_GROUP));
        } catch (Throwable t) {
            // Remote preferences unavailable: fail safe to the legacy engine.
            return false;
        }
    }

    /** True when the legacy HyperChanger music runtime should stay active. */
    public static boolean isLegacy(SharedPreferences prefs) {
        return !isEnhanced(prefs);
    }

    /** True when the legacy HyperChanger music runtime should stay active. */
    public static boolean isLegacy(XposedInterface api) {
        return !isEnhanced(api);
    }
}
