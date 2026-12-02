// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.os4.systemuihook

import android.content.SharedPreferences

/**
 * Retained as a no-op entry point for `HyperSystemUiModule`.
 * System Launcher open/close animation is hooked directly at `libgui.so`'s
 * `SurfaceComposerClient::Transaction::startSFAnimation` inside `com.miui.home`
 * (`app/src/main/cpp/targets/home/home_launch_tilt.cpp`).
 */
internal object HomeLaunchAnimationHook {
    fun installLauncherTapTracker(module: HyperSystemUiModule, loader: ClassLoader) {}
    fun install(module: HyperSystemUiModule, loader: ClassLoader, prefs: SharedPreferences) {}
}
