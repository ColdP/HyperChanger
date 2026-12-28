// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.os4.hyperpatch;

import android.content.Context;
import android.content.res.AssetManager;
import android.util.Log;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;

/**
 * Minimal pure-Java bootstrap injected into solidified com.miui.home APKs.
 * Uses only Android framework & java.* APIs so it has zero external dependencies.
 */
public final class HomeSolidifierEntry {
    private static final String TAG = "HyperSolidifier";
    private static final String ASSET_DIR = "hc_home";
    private static final String[] CONFIG_FILES = {
        "hyperpatch.bin",
        "hyperchanger-launch-tilt",
        "hyperchanger-icon-no-clip",
        "hyperchanger-night-icons",
        "hyperchanger-app-nomask",
        "hyperchanger-shortcut-nomask",
        "hyperdock-reveal-duration",
        "hyperchanger-safety"
    };
    private static volatile boolean initialized = false;

    private HomeSolidifierEntry() {}

    public static void init(Context context) {
        if (initialized || context == null) return;
        synchronized (HomeSolidifierEntry.class) {
            if (initialized) return;
            initialized = true;
            try {
                seedFallbackConfigs(context);
            } catch (Throwable t) {
                Log.w(TAG, "Could not seed fallback configs", t);
            }
            try {
                System.loadLibrary("shadowhook");
            } catch (Throwable t) {
                Log.w(TAG, "Could not load libshadowhook.so", t);
            }
            try {
                System.loadLibrary("hyperchanger_folder");
                nativeInit();
            } catch (Throwable t) {
                Log.e(TAG, "Could not initialize solidified hyperchanger_folder", t);
            }
        }
    }

    private static void seedFallbackConfigs(Context context) {
        File filesDir = context.getFilesDir();
        if (filesDir == null) return;
        if (!filesDir.exists()) filesDir.mkdirs();
        AssetManager assets = context.getAssets();
        byte[] buffer = new byte[8192];
        for (String name : CONFIG_FILES) {
            File target = new File(filesDir, name);
            if (target.exists()) continue;
            try (InputStream in = assets.open(ASSET_DIR + "/" + name)) {
                File tmp = new File(filesDir, name + ".tmp");
                try (FileOutputStream out = new FileOutputStream(tmp)) {
                    int read;
                    while ((read = in.read(buffer)) > 0) {
                        out.write(buffer, 0, read);
                    }
                    out.getFD().sync();
                }
                if (!tmp.renameTo(target)) {
                    tmp.delete();
                }
            } catch (Throwable ignored) {
                // Optional asset (e.g. launch-tilt when disabled).
            }
        }
    }

    private static native void nativeInit();
}
