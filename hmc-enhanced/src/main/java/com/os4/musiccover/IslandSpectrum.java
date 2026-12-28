// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 Lewewe (HyperMusicCover-Enhanced, https://github.com/Lewewe/HyperMusicCover-Enhanced)
package com.os4.musiccover;

/**
 * Five real FFT bands weighted the way iPhone's Now Playing bars are, measured from an iOS
 * screen recordings of two songs against their own audio (2026-12-23).
 *
 * - Each bar is one band against the whole mix's recent peak, so a quiet passage stays quiet.
 * - Each band has its own gain and curve: the bass bar is nearly linear and swings from a dot,
 *   the upper bars are lifted hard and compressed, which keeps them tall and lively.
 * - Unrounded power. The internal capture hands over each bin's power before the Visualizer
 *   byte format rounds it; in bytes, quiet treble is 0.
 */
final class IslandSpectrum {
    // iOS's six bands folded into five bars: its fourth and fifth are one here.
    private static final float[] EDGES = {20f, 60f, 180f, 700f, 5600f, 20000f};
    private static final float[] GAIN = {6.5f, .87f, 1.76f, 3f, 10.4f};
    private static final double[] CURVE = {.8, 1.2, .5, .6, .6};
    /** Below the iOS fit on purpose: at the fitted gains the bars sat high on the island (report #48). */
    private static final float TRIM = .45f;
    private static final double PEAK_RELEASE_NS = 5_000_000_000d;
    /** Integrated amplitude, in byte-format units, below which the capture is silence. */
    private static final float SILENCE = .8f;
    private final float[] energy = new float[5];
    private final float[] levels = new float[5];
    private float peak = 3f;
    private long lastSampleNs = Long.MIN_VALUE;

    synchronized void sample(byte[] fft, int rateMilliHz) {
        sample(fft, rateMilliHz, null, System.nanoTime());
    }

    synchronized void sample(byte[] fft, int rateMilliHz, float[] power) {
        sample(fft, rateMilliHz, power, System.nanoTime());
    }

    synchronized void sample(byte[] fft, int rateMilliHz, long nowNs) {
        sample(fft, rateMilliHz, null, nowNs);
    }

    synchronized void sample(byte[] fft, int rateMilliHz, float[] power, long nowNs) {
        java.util.Arrays.fill(energy, 0f);
        if (fft == null || fft.length < 4 || rateMilliHz <= 0) {
            java.util.Arrays.fill(levels, 0f); return;
        }
        // The unrounded power only when it is the same transform's, bin for bin.
        if (power != null && power.length != fft.length / 2) power = null;
        float binWidth = rateMilliHz / (1000f * fft.length);
        for (int bin = 1; bin < fft.length / 2; bin++) {
            float hz = bin * binWidth;
            for (int band = 0; band < 5; band++) if (hz >= EDGES[band] && hz < EDGES[band + 1]) {
                if (power != null) {
                    energy[band] += power[bin];
                } else {
                    int real = fft[bin * 2], imaginary = fft[bin * 2 + 1];
                    energy[band] += real * real + imaginary * imaginary;
                }
                break;
            }
        }
        float total = 0f;
        for (int band = 0; band < 5; band++) {
            // Integrate each band's power: averaging across its bins would unfairly attenuate
            // the wider bands.
            total += energy[band];
            energy[band] = (float) Math.sqrt(energy[band]);
        }
        total = (float) Math.sqrt(total);
        // Use elapsed time so AOD's lower sample rate does not change the gain response.
        double elapsedNs = lastSampleNs == Long.MIN_VALUE ? 0d : Math.max(0d, (double) nowNs - lastSampleNs);
        lastSampleNs = nowNs;
        peak = Math.max(3f, Math.max(total, peak * (float) Math.exp(-elapsedNs / PEAK_RELEASE_NS)));
        for (int band = 0; band < 5; band++) {
            levels[band] = total < SILENCE ? 0f
                    : (float) Math.min(1d, Math.pow(energy[band] / peak * GAIN[band] * TRIM,CURVE[band]));
        }
    }

    synchronized void copyTo(float[] destination) { System.arraycopy(levels, 0, destination, 0, 5); }
    synchronized void reset() {
        java.util.Arrays.fill(levels, 0f);
        peak = 3f;
        lastSampleNs = Long.MIN_VALUE;
    }
}
