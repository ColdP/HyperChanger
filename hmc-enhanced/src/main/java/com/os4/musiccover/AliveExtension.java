// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 Lewewe (HyperMusicCover-Enhanced, https://github.com/Lewewe/HyperMusicCover-Enhanced)
package com.os4.musiccover;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;

import com.os4.musiccover.aliveapi.AliveCompanion;
import com.os4.musiccover.aliveapi.AliveEngine;
import com.os4.musiccover.aliveapi.AliveHost;
import com.os4.musiccover.aliveapi.AliveMetaphorRenderer;
import com.os4.musiccover.aliveapi.AlivePreview;

import java.io.File;

import dalvik.system.DexClassLoader;

/**
 * Loads the optional HyperStanza extension APK into this process. Its engine implements the
 * interfaces in {@link com.os4.musiccover.aliveapi}, which resolve from this class's loader
 * because the extension loader's parent is this loader.
 */
final class AliveExtension {
    static final String PACKAGE = "com.puhboo.hyperstanza";
    private static final String ENGINE_CLASS = "com.os4.alive.AliveEngineImpl";

    private static final byte[] SIGNER = bytes(com.os4.musiccover.updater.HyperCanvasReleaseKt.HYPERSTANZA_SIGNER);

    private static volatile AliveEngine sEngine;
    private static volatile String sLoadedKey;
    private static volatile String sLoadedVersionName;
    private static volatile int sLoadedVersionCode;
    private static volatile long sLoadedUpdateTime;
    private static volatile AliveMetaphorRenderer sMetaphor;
    private static volatile String sMetaphorKey;
    private static volatile AlivePreview sPreview;
    private static volatile String sPreviewKey;
    private static volatile AliveCompanion sCompanion;
    private static volatile String sCompanionKey;
    private static volatile boolean sCompanionUnsupported;
    private static volatile Context sCtx;

    private AliveExtension() {
    }

    private static byte[] bytes(String hex) {
        byte[] out = new byte[hex.length() / 2];
        for (int i = 0; i < out.length; i++) out[i] = (byte) Integer.parseInt(hex.substring(2 * i, 2 * i + 2), 16);
        return out;
    }

    static AliveEngine engine() {
        return sEngine;
    }

    static String loadedVersionName() {
        return sEngine != null ? sLoadedVersionName : null;
    }

    static int loadedVersionCode() {
        return sEngine != null ? sLoadedVersionCode : 0;
    }

    static long loadedUpdateTime() {
        return sEngine != null ? sLoadedUpdateTime : 0L;
    }

    private static void clearLoaded() {
        sEngine = null;
        sLoadedVersionName = null;
        sLoadedVersionCode = 0;
        sLoadedUpdateTime = 0L;
        sMetaphor = null;
        sMetaphorKey = null;
        sPreview = null;
        sPreviewKey = null;
        sCompanion = null;
        sCompanionKey = null;
        sCompanionUnsupported = false;
    }

    /** Reloads the extension when its installed APK changes; safe to call from the tick. */
    static synchronized void refresh(Context caller) {
        if (caller != null) {
            Context app = caller.getApplicationContext();
            sCtx = app != null ? app : caller;
        }
        Context ctx = sCtx;
        if (ctx == null) return;
        PackageManager pm = ctx.getPackageManager();
        PackageInfo info = null;
        try {
            info = pm.getPackageInfo(PACKAGE, 0);
        } catch (PackageManager.NameNotFoundException ignored) {
        }
        if (info == null || info.applicationInfo == null || info.applicationInfo.sourceDir == null) {
            if (sEngine != null || sLoadedKey != null) {
                clearLoaded();
                sLoadedKey = null;
                android.util.Log.i("MCAlive", "alive extension not installed");
            }
            return;
        }
        String key = info.applicationInfo.sourceDir + ":" + info.versionCode + ":" + info.lastUpdateTime;
        // Also covers a rejected APK or a failed load: do not retry until the installed APK changes.
        if (key.equals(sLoadedKey)) return;
        // Its code runs inside SystemUI, so the package name alone is not enough.
        if (!pm.hasSigningCertificate(PACKAGE, SIGNER, PackageManager.CERT_INPUT_SHA256)) {
            clearLoaded();
            sLoadedKey = key;
            android.util.Log.i("MCAlive", "alive extension not signed by its author");
            return;
        }
        try {
            File code = new File(ctx.getCodeCacheDir(), "hyper-stanza");
            if (!code.exists()) code.mkdirs();
            DexClassLoader loader = new DexClassLoader(info.applicationInfo.sourceDir,
                    code.getAbsolutePath(), null, AliveExtension.class.getClassLoader());
            Class<?> cls = loader.loadClass(ENGINE_CLASS);
            AliveEngine engine = (AliveEngine) cls.getDeclaredConstructor().newInstance();
            sEngine = engine;
            sLoadedVersionName = info.versionName;
            sLoadedVersionCode = info.versionCode;
            sLoadedUpdateTime = info.lastUpdateTime;
            sMetaphor = null;
            sMetaphorKey = null;
            sPreview = null;
            sPreviewKey = null;
            sCompanion = null;
            sCompanionKey = null;
            sCompanionUnsupported = false;
            sLoadedKey = key;
            android.util.Log.i("MCAlive", "alive extension loaded " + info.versionName + " (" + info.versionCode + ")");
        } catch (Throwable t) {
            clearLoaded();
            sLoadedKey = key;
            android.util.Log.w("MCAlive", "alive extension load failed: " + t);
        }
    }

    static synchronized AliveMetaphorRenderer metaphorRenderer(Context ctx, float density,
                                                               AliveHost host) {
        AliveEngine e = sEngine;
        if (e == null) return null;
        String key = System.identityHashCode(e) + ":" + density;
        if (sMetaphor != null && key.equals(sMetaphorKey)) return sMetaphor;
        try {
            AliveMetaphorRenderer r = e.createMetaphorRenderer(ctx, density, host);
            sMetaphor = r;
            sMetaphorKey = key;
            return r;
        } catch (Throwable t) {
            android.util.Log.w("MCAlive", "metaphor renderer failed: " + t);
            return null;
        }
    }

    static synchronized AliveCompanion companion(Context ctx, float density) {
        AliveEngine e = sEngine;
        if (e == null || sCompanionUnsupported) return null;
        String key = System.identityHashCode(e) + ":" + density;
        if (key.equals(sCompanionKey)) return sCompanion;
        try {
            AliveCompanion raw = e.createCompanion(ctx, density);
            AliveCompanion c = raw == null ? null : CompanionGuard.wrap(raw,
                    t -> android.util.Log.w("MCAlive", "companion switched off after it threw", t));
            sCompanion = c;
            sCompanionKey = key;
            return c;
        } catch (AbstractMethodError | NoSuchMethodError t) {
            // An older extension has no companion yet; treat it as disabled until it updates.
            sCompanionUnsupported = true;
            sCompanionKey = key;
            sCompanion = null;
            return null;
        } catch (Throwable t) {
            android.util.Log.w("MCAlive", "companion failed: " + t);
            sCompanionKey = key;
            sCompanion = null;
            return null;
        }
    }

    static synchronized void invalidateCompanion() {
        AliveCompanion c = sCompanion;
        if (c == null) return;
        try {
            c.invalidate();
        } catch (Throwable t) {
            android.util.Log.w("MCAlive", "companion invalidate failed: " + t);
        }
    }

    static synchronized AlivePreview preview(Context ctx, float density, int mode) {
        AliveEngine e = sEngine;
        if (e == null) return null;
        String key = System.identityHashCode(e) + ":" + density + ":" + mode;
        if (sPreview != null && key.equals(sPreviewKey)) return sPreview;
        try {
            AlivePreview p = e.createPreview(ctx, density, mode);
            sPreview = p;
            sPreviewKey = key;
            return p;
        } catch (Throwable t) {
            android.util.Log.w("MCAlive", "preview renderer failed: " + t);
            return null;
        }
    }
}
