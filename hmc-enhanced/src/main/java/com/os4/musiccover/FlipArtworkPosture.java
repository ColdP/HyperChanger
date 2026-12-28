// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 Lewewe (HyperMusicCover-Enhanced, https://github.com/Lewewe/HyperMusicCover-Enhanced)
package com.os4.musiccover;

import android.content.Context;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;

/** The non-wakeup hinge sensor is watched only while the inner lock-screen cover needs it. */
final class FlipArtworkPosture implements SensorEventListener {
    private final Context context;
    private final Runnable changed;
    private SensorManager manager;
    private Sensor sensor;
    private boolean checked, listening, halfOpen;
    private float angle = Float.NaN;

    FlipArtworkPosture(Context context, Runnable changed) {
        this.context = context;
        this.changed = changed;
    }

    void listen(boolean wanted) {
        String device = android.os.Build.DEVICE;
        wanted &= "ruyi".equals(device) || "bixi".equals(device);
        if (wanted == listening) return;
        if (!wanted) {
            if (manager != null) manager.unregisterListener(this);
            listening = false;
            halfOpen = false;
            angle = Float.NaN;
            return;
        }
        if (!checked) {
            checked = true;
            manager = context.getSystemService(SensorManager.class);
            if (manager != null) sensor = manager.getDefaultSensor(Sensor.TYPE_HINGE_ANGLE, false);
            if (sensor == null) Xp.w("MCFold: hinge sensor unavailable");
        }
        if (sensor != null) listening = manager.registerListener(this, sensor,
                SensorManager.SENSOR_DELAY_NORMAL, Main.main());
    }

    boolean halfOpen() { return halfOpen; }

    @Override public void onSensorChanged(SensorEvent event) {
        if (!listening || event.values.length == 0) return;
        angle = event.values[0];
        boolean next = FlipArtworkPolicy.halfOpen(angle, halfOpen);
        if (next == halfOpen) return;
        halfOpen = next;
        Xp.log("MCFold: half=" + halfOpen + " angle=" + angle);
        changed.run();
    }

    @Override public void onAccuracyChanged(Sensor sensor, int accuracy) {}

    String describe() { return "listening=" + listening + " angle=" + angle + " half=" + halfOpen; }
}
