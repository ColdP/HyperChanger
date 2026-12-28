// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 Lewewe (HyperMusicCover-Enhanced, https://github.com/Lewewe/HyperMusicCover-Enhanced)
package com.os4.musiccover;

import java.lang.reflect.Method;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

/**
 * Charging island (Extras, Main.sChargeIsland): plugging in on the lock screen shows HyperOS's
 * own charging island, as it does everywhere else and as an iPhone does, instead of the
 * full-screen charging animation.
 *
 * MiuiChargeController.showChargeAnimation puts the animation up; it is skipped. The island is
 * DeviceNotificationListenerImpl's: its battery and SoC decimal callbacks build the "charge"
 * island but only while the keyguard is not showing, so for their length it is told it is not.
 */
final class ChargeIsland {

    private ChargeIsland() {
    }

    /** Inside the island's battery callback (main thread). */
    private static boolean sInCallback;
    private static final Set<Class<?>> sHooked = Collections.synchronizedSet(new HashSet<>());

    static void install(ClassLoader cl) {
        try {
            Xp.hookAll(Xp.findClass("com.miui.charge.MiuiChargeController", cl), "showChargeAnimation",
                    chain -> Main.sChargeIsland ? null : chain.proceed());
            // The island's two callbacks that stop on the lock screen: the battery one, which puts
            // the island up, and the SoC decimal one, which starts fast charging's watts and
            // decimal level.
            for (String[] cb : new String[][]{{"initBatteryListener$1", "onRefreshBatteryInfo"},
                    {"registerBatteryForSOC$1", "onReceive"}}) {
                Xp.hookAll(Xp.findClass(PKG + "DeviceNotificationListenerImpl$" + cb[0], cl), cb[1], chain -> {
                    if (!Main.sChargeIsland) return chain.proceed();
                    lie(listener(chain.getThisObject()));
                    sInCallback = true;
                    try {
                        return chain.proceed();
                    } finally {
                        sInCallback = false;
                    }
                });
            }
            Xp.log(Main.TAG + "charging island hooked");
        } catch (Throwable t) {
            Xp.log(Main.TAG + "charging island not hooked: " + t);
        }
    }

    private static final String PKG = "com.android.systemui.devicenotification.listener.";

    /** The listener a callback belongs to: the one field of its type (this$0 or a capture). */
    private static Object listener(Object callback) throws IllegalAccessException {
        for (java.lang.reflect.Field f : callback.getClass().getDeclaredFields()) {
            if (f.getType().getName().equals(PKG + "DeviceNotificationListenerImpl")) {
                f.setAccessible(true);
                return f.get(callback);
            }
        }
        throw new IllegalStateException("no listener in " + callback.getClass().getName());
    }

    /** The listener's injector answers isKeyguardShowing false inside a callback, once per class. */
    private static void lie(Object listener) {
        Class<?> c = Xp.getObjectField(listener, "keyguardUpdateMonitorInjector").getClass();
        if (!sHooked.add(c)) return;
        for (Class<?> k = c; k != null; k = k.getSuperclass()) {
            for (Method m : k.getDeclaredMethods()) {
                if (m.getName().equals("isKeyguardShowing") && m.getParameterCount() == 0) {
                    Xp.hook(m, chain -> sInCallback ? Boolean.FALSE : chain.proceed());
                    return;
                }
            }
        }
        Xp.log(Main.TAG + "charging island: no isKeyguardShowing on " + c.getName());
    }
}
