// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 Lewewe (HyperMusicCover-Enhanced, https://github.com/Lewewe/HyperMusicCover-Enhanced)
package com.os4.musiccover;

import android.graphics.Canvas;

import com.os4.musiccover.aliveapi.AliveCompanion;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.util.function.Consumer;

/**
 * The companion is extension code running on SystemUI's draw and touch paths, so anything it
 * throws would take SystemUI down. After one failure it counts as switched off until the
 * extension is loaded again.
 */
final class CompanionGuard {
    private CompanionGuard() {}

    static AliveCompanion wrap(AliveCompanion target, Consumer<Throwable> onFailure) {
        boolean[] broken = {false};
        return (AliveCompanion) Proxy.newProxyInstance(AliveCompanion.class.getClassLoader(),
                new Class<?>[]{AliveCompanion.class}, (proxy, method, args) -> {
                    Object off = method.getReturnType() == boolean.class ? Boolean.FALSE : null;
                    if (broken[0]) return off;
                    // A draw that throws halfway must not leave its transforms on our canvas.
                    Canvas canvas = args != null && args[0] instanceof Canvas ? (Canvas) args[0] : null;
                    int save = canvas != null ? canvas.save() : 0;
                    try {
                        return method.invoke(target, args);
                    } catch (InvocationTargetException e) {
                        broken[0] = true;
                        onFailure.accept(e.getCause());
                        return off;
                    } finally {
                        if (canvas != null) canvas.restoreToCount(save);
                    }
                });
    }
}
