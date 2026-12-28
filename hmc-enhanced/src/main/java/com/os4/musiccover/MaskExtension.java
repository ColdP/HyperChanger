// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 Lewewe (HyperMusicCover-Enhanced, https://github.com/Lewewe/HyperMusicCover-Enhanced)
package com.os4.musiccover;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;

import com.os4.musiccover.maskapi.MaskEngine;

import dalvik.system.DexClassLoader;

/** Loads the optional HyperMask extension APK into this process, as AliveExtension does HyperStanza. */
final class MaskExtension {
    private static final String PACKAGE = "com.yzc26623.HyperMask";
    private static final String ENGINE_CLASS = "com.yzc26623.HyperMask.CardStack";

    private static MaskEngine sEngine;
    private static String sKey;

    private MaskExtension() {
    }

    /** Null when it is not installed, not signed like this app, or fails to load. */
    static synchronized MaskEngine engine(Context context) {
        try {
            PackageManager pm = context.getPackageManager();
            PackageInfo info = pm.getPackageInfo(PACKAGE, 0);
            String key = info.applicationInfo.sourceDir + ":" + info.lastUpdateTime;
            if (key.equals(sKey)) return sEngine;
            sKey = key;
            sEngine = null;
            // Its code runs inside SystemUI, so the package name alone is not enough.
            if (pm.checkSignatures(BuildConfig.APPLICATION_ID, PACKAGE) != PackageManager.SIGNATURE_MATCH) {
                Xp.w("HyperMask rejected: not signed like this app");
                return null;
            }
            sEngine = (MaskEngine) new DexClassLoader(info.applicationInfo.sourceDir, null, null,
                    MaskExtension.class.getClassLoader()).loadClass(ENGINE_CLASS).getDeclaredConstructor().newInstance();
        } catch (PackageManager.NameNotFoundException e) {
            sEngine = null;
            sKey = null;
        } catch (Throwable t) {
            Xp.w("HyperMask failed to load: " + t);
        }
        return sEngine;
    }
}