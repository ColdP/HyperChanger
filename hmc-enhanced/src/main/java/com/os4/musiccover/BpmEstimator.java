// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 puhboo
// Modifications Copyright (C) 2026 Lewewe (HyperMusicCover-Enhanced, https://github.com/Lewewe/HyperMusicCover-Enhanced)
package com.os4.musiccover;

import android.media.session.PlaybackState;

import java.util.LinkedHashMap;
import java.util.Map;

/** Local, low-fidelity tempo estimate from the system output mix. It never records audio to disk. */
final class BpmEstimator {
    private BpmEstimator() { }
    private static final long WINDOW_MS = 15_000L;
    private static final long MIN_BEAT_GAP_MS = 130L;
    /** How fast the recent-hit level fades, in ms; a quiet passage lowers the bar with it. */
    private static final float PEAK_FADE_MS = 2000f;
    private static final float LOW_HZ = 30f;
    private static final float HIGH_HZ = 250f;
    private static final float[] BAND_EDGES = {30f, 60f, 120f, 250f};
    private static final float[] BAND_WEIGHTS = {.55f, .30f, .15f};
    private static final Map<String, Integer> CACHE = new LinkedHashMap<String, Integer>(32, .75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, Integer> e) { return size() > 80; }
    };
    private static volatile AudioSpectrumCapture.Lease visualizer;
    private static volatile long generation;
    private static volatile long captureGeneration;
    private static volatile String requestedTrack = "";
    private static android.os.Handler worker;
    private static Runnable analysis;
    private static String track = "";
    /** Low-band onset envelope; no audio samples are retained. */
    private static final BpmSampleWindow envelope = new BpmSampleWindow(420, WINDOW_MS);
    private static volatile float energy;
    /** Five bands smoothed over about 1.5 s, for extensions that pick a style to suit the music. */
    private static final IslandSpectrum bands = new IslandSpectrum();
    private static final float[] frameBands = new float[5], heardBands = new float[5];
    private static long bandsAt;
    private static final float[] previousBands = new float[3];
    private static final float[] bandBaselines = new float[3];
    /** Upper-band transient energy for small hit hops between kicks. */
    private static float previousHigh, highBaseline;
    private static volatile long bounceAt, lastBounceAt, lastKickAt;
    private static volatile float bounceStrength, lastBounceVolume;
    /** Strong low-band hits (kicks, bass drops) only; high-band hits do not move this. */
    private static volatile long lowBounceAt;
    private static volatile float lowBounceStrength;
    /** 16ms for lyric/kaomoji pages, 32ms on plain cover pages. */
    private static volatile long preferredIntervalMs = 16L;
    /** Slow-held recent low-band loudness and a decaying boost for sudden drops. */
    private static float lowHold, dropBoost;
    private static long lastLowAt;
    private static volatile long lastBeatAt;
    private static long lastFlipAt;
    private static float fluxPeak;
    private static long fluxPeakAt;
    private static volatile long beatAt;
    private static volatile long beatCount;
    private static volatile int beatDirection = 1;
    private static volatile boolean analysisReady;
    private static volatile float confidence;
    private static int lastPlaybackState = PlaybackState.STATE_NONE;
    private static long lastMediaPosition;
    private static long lastMediaPositionAt;
    private static float lastPlaybackSpeed = 1f;
    private static boolean resultDelivered;
    private static final float[] tempoSupport = new float[221];
    private static int stableBpm;
    private static int challengerBpm;
    private static int challengerObservations;
    private static boolean publishedTempo;
    private static synchronized android.os.Handler worker() {
        if (worker == null) {
            android.os.HandlerThread thread = new android.os.HandlerThread("MCBpm",
                    android.os.Process.THREAD_PRIORITY_BACKGROUND);
            thread.start();
            worker = new android.os.Handler(thread.getLooper());
        }
        return worker;
    }

    static boolean runningFor(String key) { return key != null && key.equals(requestedTrack); }
    static boolean capturing() { return visualizer != null && captureGeneration == generation && !requestedTrack.isEmpty(); }

    static void setHighRate(boolean high) {
        long ms = high ? 16L : 32L;
        preferredIntervalMs = ms;
        AudioSpectrumCapture.Lease v = visualizer;
        if (v != null) v.every(ms);
    }

    private static void notifyBeat() {
        Main.main().post(CoverGlow::onBeat);
    }

    static void start(String key, final Callback cb) { start(key, 0, cb); }

    static void start(String key, int publishedBpm, final Callback cb) {
        stop();
        final long token = ++generation;
        requestedTrack = key == null ? "" : key;
        final String wanted = requestedTrack;
        worker().post(() -> startOnWorker(wanted, publishedBpm, cb, token));
    }

    private static void deliver(Callback cb, int bpm, long token) {
        Main.main().post(() -> {
            if (token == generation && !requestedTrack.isEmpty()) cb.onEstimated(bpm);
        });
    }

    private static void releaseCapture() {
        if (analysis != null) worker().removeCallbacks(analysis);
        analysis = null;
        AudioSpectrumCapture.Lease old = visualizer;
        visualizer = null;
        if (old != null) {
            try { old.release(); } catch (Throwable ignored) { }
        }
        envelope.clear();
        energy = 0f;
        bands.reset();
        synchronized (heardBands) { bandsAt = 0L; }
        bounceAt = lastBounceAt = lastKickAt = 0L;
        bounceStrength = lastBounceVolume = 0f;
        lowBounceAt = 0L;
        lowBounceStrength = 0f;
        lowHold = dropBoost = 0f;
        lastLowAt = 0L;
        previousHigh = highBaseline = 0f;
        lastBeatAt = beatAt = beatCount = 0L;
        fluxPeak = 0f;
        java.util.Arrays.fill(bandBaselines, 0f);
        lastFlipAt = 0L;
        beatDirection = 1;
        analysisReady = false;
        confidence = 0f;
    }

    private static void startOnWorker(String key, int publishedBpm, Callback cb, long token) {
        if (token != generation || key.isEmpty()) return;
        releaseCapture();
        track = key;
        Integer cached;
        synchronized (CACHE) { cached = CACHE.get(track); }
        int trustedBpm = validBpm(publishedBpm);
        AudioSpectrumCapture.Lease created = null;
        try {
            // Visual: over Bluetooth its frames wait out the output delay like the waves, so the face beats with what is heard.
            final AudioSpectrumCapture.Lease v = AudioSpectrumCapture.acquire(true, (source, fft, rate, power) -> {
                if (!BpmCompanionPolicy.captureCallback(token, generation, source, visualizer)) return;
                if (android.os.Looper.myLooper() == worker().getLooper()) {
                    sample(fft, rate, power);
                } else if (fft != null) {
                    byte[] owned = fft.clone();
                    float[] ownedPower = power == null ? null : power.clone();
                    worker().post(() -> {
                        if (BpmCompanionPolicy.captureCallback(token, generation, source, visualizer)) {
                            sample(owned, rate, ownedPower);
                        }
                    });
                }
            });
            created = v;
            v.every(preferredIntervalMs);
            java.util.Arrays.fill(previousBands, 0f);
            lastPlaybackState = PlaybackState.STATE_NONE;
            lastMediaPosition = 0L;
            lastMediaPositionAt = 0L;
            lastPlaybackSpeed = 1f;
            stableBpm = trustedBpm > 0 ? trustedBpm : cached == null ? 0 : cached;
            challengerBpm = challengerObservations = 0;
            publishedTempo = trustedBpm > 0;
            java.util.Arrays.fill(tempoSupport, 0f);
            analysisReady = stableBpm > 0;
            resultDelivered = false;
            if (token != generation) { v.release(); return; }
            captureGeneration = token;
            visualizer = v;
            resultDelivered = stableBpm > 0;
            // Wake the renderer once capture starts, even before the first tempo is known.
            deliver(cb, stableBpm, token);
            if (!publishedTempo) {
                analysis = new Runnable() {
                    @Override public void run() {
                        if (token != generation || visualizer != v) return;
                        int bpm = estimate();
                        if (token != generation || visualizer != v) return;
                        if (bpm > 0) {
                            int previousStable = stableBpm;
                            addTempoObservation(bpm);
                            stableBpm = consistentTempo();
                            synchronized (CACHE) {
                                if (token != generation) return;
                                CACHE.put(key, stableBpm);
                            }
                            analysisReady = true;
                            if (!resultDelivered || stableBpm != previousStable) {
                                resultDelivered = true;
                                deliver(cb, stableBpm, token);
                            }
                        }
                        worker().postDelayed(this, 5_000L);
                    }
                };
                worker().postDelayed(analysis, 5_000L);
            }
        } catch (Throwable t) {
            if (created != null && created != visualizer) {
                try { created.release(); } catch (Throwable ignored) { }
            }
            releaseCapture();
            Xp.w("BPM visualizer unavailable: " + t);
            if (token == generation) deliver(cb, 0, token);
        }
    }
    private static int validBpm(int bpm) {
        return bpm >= 40 && bpm <= 220 ? bpm : 0;
    }
    static boolean estimating() { return capturing() && !analysisReady; }
    static float confidence() { return capturing() ? confidence : 0f; }
    static float pulse() { return capturing() ? energy : 0f; }
    static void clearCache() {
        stop();
        synchronized (CACHE) { CACHE.clear(); }
    }
    static void stop() {
        if (requestedTrack.isEmpty() && visualizer == null) return;
        requestedTrack = "";
        final long token = ++generation;
        energy = 0f;
        lastBeatAt = beatAt = beatCount = 0L;
        beatDirection = 1;
        analysisReady = false;
        confidence = 0f;
        if (worker != null) worker().post(() -> {
            if (token == generation) releaseCapture();
        });
    }

    static void onPlaybackState(PlaybackState state) {
        final long token = generation;
        if (state == null || requestedTrack.isEmpty()) return;
        worker().post(() -> {
            if (token == generation) playbackOnWorker(state);
        });
    }

    private static void playbackOnWorker(PlaybackState state) {
        if (state == null) return;
        int next = state.getState();
        long now = android.os.SystemClock.elapsedRealtime();
        long position = Math.max(0L, state.getPosition());
        if (next == PlaybackState.STATE_PLAYING && state.getLastPositionUpdateTime() > 0L) {
            position += (long) (Math.max(0L, now - state.getLastPositionUpdateTime()) * state.getPlaybackSpeed());
        }
        boolean changed = lastPlaybackState != PlaybackState.STATE_NONE
                && next != lastPlaybackState;
        boolean jumped = lastMediaPositionAt != 0L
                && Math.abs(position - lastMediaPosition - (lastPlaybackState == PlaybackState.STATE_PLAYING
                        ? (long) ((now - lastMediaPositionAt) * lastPlaybackSpeed) : 0L)) > 1500L;
        if (changed || jumped) {
            envelope.clear();
            java.util.Arrays.fill(previousBands, 0f);
            lastBeatAt = 0L;
            fluxPeak = 0f;
            java.util.Arrays.fill(bandBaselines, 0f);
            lastFlipAt = 0L;
            beatAt = 0L;
            beatCount = 0L;
            bounceAt = lastBounceAt = lastKickAt = 0L;
            bounceStrength = lastBounceVolume = 0f;
            lowBounceAt = 0L;
            lowBounceStrength = 0f;
            lowHold = dropBoost = 0f;
            lastLowAt = 0L;
            previousHigh = highBaseline = 0f;
            confidence = 0f;
            analysisReady = next != PlaybackState.STATE_PLAYING;
        }
        lastPlaybackState = next;
        lastMediaPosition = position;
        lastMediaPositionAt = now;
        lastPlaybackSpeed = state.getPlaybackSpeed();
    }
    private static void hear(byte[] fft, int rateMilliHz, float[] power) {
        bands.sample(fft, rateMilliHz, power);
        bands.copyTo(frameBands);
        long now = android.os.SystemClock.uptimeMillis();
        synchronized (heardBands) {
            float keep = bandsAt == 0L ? 0f : (float) Math.exp(-(now - bandsAt) / 1500d);
            for (int i = 0; i < 5; i++) heardBands[i] = heardBands[i] * keep + frameBands[i] * (1f - keep);
            bandsAt = now;
        }
    }

    static boolean spectrum(float[] out) {
        if (!capturing() || out == null || out.length < 5) return false;
        synchronized (heardBands) {
            if (bandsAt == 0L) return false;
            System.arraycopy(heardBands, 0, out, 0, 5);
        }
        return true;
    }

    private static void sample(byte[] fft, int rateMilliHz, float[] power) {
        if (fft == null || fft.length < 4 || visualizer == null) return;
        hear(fft, rateMilliHz, power);
        int bins = fft.length / 2;
        float sampleRate = rateMilliHz > 0 ? rateMilliHz / 1000f : 44100f;
        float binWidth = sampleRate / (bins * 2f);
        int from = Math.max(1, (int) Math.ceil(LOW_HZ / binWidth));
        int to = Math.min(bins - 1, (int) Math.floor(HIGH_HZ / binWidth));
        if (from > to) return;

        float[] bands = new float[3];
        float highBand = 0f;
        for (int bin = 1; bin < bins; bin++) {
            float hz = bin * binWidth;
            float magnitude = magnitude(fft, power, bin);
            for (int band = 0; band < 3; band++) {
                if (hz >= BAND_EDGES[band] && hz < BAND_EDGES[band + 1]) {
                    bands[band] += magnitude;
                    break;
                }
            }
            if (hz >= HIGH_HZ && hz < 4000f) highBand += magnitude;
        }
        long now = android.os.SystemClock.uptimeMillis();
        float dt = lastLowAt == 0L ? 16f : Math.max(1f, Math.min(200f, now - lastLowAt));
        // Time-based baseline decay keeps the threshold's feel independent of capture frame rate.
        float baselineDecay = (float) Math.exp(-dt / 1050f);
        float baselineWeight = 1f - baselineDecay;
        float flux = 0f;
        float lowEnergy = 0f;
        float kickFlux = 0f, kickThreshold = 0f, threshold = 0f;
        float kickWeight = BAND_WEIGHTS[0] + BAND_WEIGHTS[1];
        for (int band = 0; band < 3; band++) {
            float normalized = previousBands[band] <= 0f ? 0f
                    : Math.max(0f, bands[band] - previousBands[band])
                    / (previousBands[band] + 8f);
            bandBaselines[band] = bandBaselines[band] == 0f ? normalized
                    : bandBaselines[band] * baselineDecay + normalized * baselineWeight;
            float bandThreshold = Math.max(.002f, bandBaselines[band] * 1.8f);
            flux += BAND_WEIGHTS[band] * normalized;
            threshold += BAND_WEIGHTS[band] * bandThreshold;
            if (band < 2) {
                kickFlux += BAND_WEIGHTS[band] * normalized;
                kickThreshold += BAND_WEIGHTS[band] * bandThreshold;
            }
            lowEnergy += BAND_WEIGHTS[band] * Math.min(1f, bands[band] / 500f);
            previousBands[band] = bands[band];
        }
        kickFlux /= kickWeight;
        kickThreshold /= kickWeight;
        float highNorm = previousHigh <= 0f ? 0f
                : Math.max(0f, highBand - previousHigh) / (previousHigh + 8f);
        previousHigh = highBand;
        highBaseline = highBaseline == 0f ? highNorm
                : highBaseline * baselineDecay + highNorm * baselineWeight;
        float highThreshold = Math.max(.002f, highBaseline * 1.8f);
        fluxPeak = Math.max(flux, fluxPeak * (float) Math.exp(-(now - fluxPeakAt) / PEAK_FADE_MS));
        fluxPeakAt = now;
        // Compare this kick against a slowly fading recent loudness so a drop after a quieter
        // passage stands out from the normal beat, while continuous kicks still bounce.
        float lowVolume = bands[0] + bands[1] + bands[2];
        lastLowAt = now;
        float held = lowHold * (float) Math.exp(-dt / 1500f);
        float drop = held <= .001f ? 1f : lowVolume / held;
        lowHold = Math.max(lowVolume, held);
        dropBoost *= (float) Math.exp(-dt / 1200f);
        boolean dropHit = drop > 1.20f;
        if (dropHit) dropBoost = Math.max(dropBoost, Math.min(1f, (drop - 1f) * 1.1f));
        // Low-band onsets are kicks and hop big; upper-band transients (snare/hat/vocal hits)
        // hop small. A kick wins over a nearby small hit so the big hop is never swallowed.
        // Short fixed gaps only to dedupe one onset spanning frames: a half-time tempo estimate
        // must not swallow every other kick.
        long kickGap = 90L;
        long hitGap = 75L;
        boolean kickNow = kickFlux > kickThreshold && now - lastKickAt >= kickGap;
        boolean dropNow = dropHit && now - lastBounceAt >= hitGap;
        if (kickNow || dropNow) {
            float ratio = lastBounceVolume <= .001f ? 1f : lowVolume / lastBounceVolume;
            float bump = Math.max(0f, ratio - 1f);
            bounceStrength = Math.max(dropNow ? .60f : .50f, Math.min(1f,
                    .50f + .22f * bump + .45f * dropBoost));
            bounceAt = now;
            lastBounceAt = now;
            lastKickAt = now;
            lastBounceVolume = lowVolume;
            lowBounceAt = now;
            lowBounceStrength = bounceStrength;
            notifyBeat();
        } else if ((flux > threshold || highNorm > highThreshold)
                && now - lastBounceAt >= hitGap) {
            float hit = highNorm / Math.max(.02f, highThreshold * 3f);
            bounceStrength = .16f + .12f * Math.min(1f, Math.max(0f, hit));
            bounceAt = now;
            lastBounceAt = now;
            notifyBeat();
        }
        if (showsBeat(flux, threshold, fluxPeak, now - lastBeatAt, stableBpm)) {
            lastBeatAt = now;
            beatAt = now;
            beatCount++;
            // The face's beat test can catch a kick the tighter bounce test passed over.
            if (lastBounceAt != now) {
                float rel = fluxPeak > .001f ? flux / fluxPeak : 0f;
                bounceStrength = Math.max(.50f, Math.min(.95f,
                        .40f + .40f * rel + .25f * dropBoost));
                bounceAt = now;
                lastBounceAt = now;
                lowBounceAt = now;
                lowBounceStrength = bounceStrength;
                notifyBeat();
            }
            // A hit close behind the last flip only bounces the face, so it bops instead of
            // turning back and forth.
            if (flips(now - lastFlipAt, stableBpm)) {
                beatDirection = -beatDirection;
                lastFlipAt = now;
            }
        }
        energy = Math.min(1f, energy * .65f + lowEnergy * .35f);
        envelope.add(flux, now);
    }
    /**
     * Whether a low-band onset is a beat worth showing: at least half as strong as the recent
     * hits, so soft bass notes and ghost kicks between them drop out, and no faster than about two
     * per beat of the known tempo, so rolls do not make the face flicker.
     */
    static boolean showsBeat(float flux, float threshold, float peak, long sinceLast, int bpm) {
        long gap = bpm > 0 ? Math.max(MIN_BEAT_GAP_MS, Math.round(60000f / bpm * .45f)) : 250L;
        return flux > threshold && flux >= peak * .5f && sinceLast >= gap;
    }

    /** Whether a beat turns the face rather than only bouncing it: about one turn per 3/4 beat. */
    static boolean flips(long sinceFlip, int bpm) {
        return sinceFlip >= (bpm > 0 ? Math.round(60000f / bpm * .75f) : 400L);
    }

    private static float magnitude(byte[] fft, float[] power, int bin) {
        if (power != null && bin < power.length) {
            return (float) Math.sqrt(Math.max(0f, power[bin]));
        }
        int offset = bin * 2;
        if (offset + 1 >= fft.length) return 0f;
        return (float) Math.hypot(fft[offset], fft[offset + 1]);
    }


    static long bounceAt() { return capturing() ? bounceAt : 0L; }
    static float bounceStrength() { return capturing() ? bounceStrength : 0f; }
    static long lowBounceAt() { return capturing() ? lowBounceAt : 0L; }
    static float lowBounceStrength() { return capturing() ? lowBounceStrength : 0f; }

    static long beatAt() { return capturing() ? beatAt : 0L; }
    static long beatCount() { return capturing() ? beatCount : 0L; }
    static int beatDirection() { return capturing() ? beatDirection : 1; }
    static int bpm() { return capturing() ? stableBpm : 0; }
    private static void addTempoObservation(int bpm) {
        if (bpm < 40 || bpm > 220) return;
        for (int candidate = Math.max(40, bpm - 2); candidate <= Math.min(220, bpm + 2); candidate++) {
            tempoSupport[candidate] += 1f / (1f + Math.abs(candidate - bpm));
        }
    }
    private static int mostConsistentTempo() {
        int best = stableBpm;
        float score = best >= 40 && best <= 220 ? tempoSupport[best] : -1f;
        for (int bpm = 40; bpm <= 220; bpm++) {
            if (tempoSupport[bpm] > score + .15f) {
                score = tempoSupport[bpm];
                best = bpm;
            }
        }
        return best;
    }
    private static int consistentTempo() {
        int candidate = mostConsistentTempo();
        if (stableBpm == 0 || candidate == stableBpm) {
            challengerBpm = 0;
            challengerObservations = 0;
            return candidate;
        }
        float currentSupport = tempoSupport[Math.max(40, Math.min(220, stableBpm))];
        float candidateSupport = tempoSupport[candidate];
        if (candidateSupport < currentSupport + 1.25f) {
            challengerBpm = 0;
            challengerObservations = 0;
            return stableBpm;
        }
        if (Math.abs(candidate - challengerBpm) <= 2) {
            challengerObservations++;
        } else {
            challengerBpm = candidate;
            challengerObservations = 1;
        }
        if (challengerObservations < 3) return stableBpm;
        challengerBpm = 0;
        challengerObservations = 0;
        return candidate;
    }
    private static int estimate() {
        float[] onset = envelope.samples();
        return estimateTempo(onset, envelope.sampleRate());
    }

    static int estimateTempo(float[] onset, float samplesPerSecond) {
        final int n = onset.length;
        if (n < 36 || samplesPerSecond <= 0f) return 0;
        float mean = 0f;
        for (float value : onset) mean += value;
        mean /= n;
        float variance = 0f;
        for (float value : onset) { float d = value - mean; variance += d * d; }
        if (variance < .00002f) return 0;

        int best = 0;
        float bestScore = -.01f;
        float secondScore = -.01f;
        float[] scores = new float[201];
        for (int bpm = 75; bpm <= 190; bpm++) {
            int lag = Math.round(samplesPerSecond * 60f / bpm);
            if (lag < 2 || lag >= n - 8) continue;
            float xy = 0f, xx = 0f, yy = 0f;
            for (int i = lag; i < n; i++) {
                float x = onset[i] - mean, y = onset[i - lag] - mean;
                xy += x * y; xx += x * x; yy += y * y;
            }
            float correlation = xy / (float) Math.sqrt(Math.max(.0000001f, xx * yy));
            // A tempo comb rewards repeated beat spacing and its subdivisions. The shorter
            // period gets a small preference when both beat and half-time periods correlate.
            float score = correlation + .12f * harmonicScore(onset, mean, samplesPerSecond, bpm, n);
            scores[bpm] = score;
            if (score > bestScore) {
                secondScore = bestScore;
                bestScore = score;
                best = bpm;
            } else if (score > secondScore) {
                secondScore = score;
            }
        }
        // A kick pattern can make the half-time period correlate slightly better. Prefer its
        // beat-level double when it remains coherent, which is the useful visual tempo.
        if (best > 0 && best < 105) {
            int lo = Math.max(50, best * 2 - 8), hi = Math.min(200, best * 2 + 8);
            int doubleBest = 0;
            float doubleScore = -Float.MAX_VALUE;
            for (int bpm = lo; bpm <= hi; bpm++) {
                if (scores[bpm] > doubleScore) { doubleScore = scores[bpm]; doubleBest = bpm; }
            }
            if (doubleBest > 0 && doubleScore >= bestScore * .35f) {
                best = doubleBest;
                bestScore = doubleScore;
            }
        }
        if (best >= 140) {
            int half = 0;
            float slowGrid = 0f;
            for (int candidate = 75; candidate <= 120; candidate++) {
                float score = beatGridScore(onset, mean, samplesPerSecond, candidate, n);
                if (score > slowGrid) {
                    slowGrid = score;
                    half = candidate;
                }
            }
            if (half > 0) {
                float fastGrid = beatGridScore(onset, mean, samplesPerSecond, best, n);
                // A genuinely fast beat has comparable accents on its short grid. Guitar,
                // arpeggios and hi-hat subdivisions instead tend to alternate strong and weak
                // attacks; their longer grid is the musical beat.
                if (slowGrid > fastGrid * 1.30f) {
                    best = half;
                    bestScore = Math.max(bestScore, slowGrid);
                }
            }
        }
        confidence = bestScore <= 0f ? 0f
                : Math.min(1f, Math.max(0f, (bestScore - secondScore) * 3f));
        // Keep the established score floor for compatibility with sparse but periodic material.
        // Confidence is retained for future UI gating; adjacent BPM bins can be nearly tied when
        // a short window quantizes the same pulse into neighboring lags.
        return bestScore >= .10f ? best : 0;
    }
    private static float beatGridScore(float[] onset, float mean, float rate,
                                       int bpm, int n) {
        float period = rate * 60f / bpm;
        if (period < 2f) return 0f;
        float total = 0f;
        int count = 0;
        for (float phase = 0f; phase < period; phase += Math.max(1f, period / 8f)) {
            float score = 0f;
            int hits = 0;
            for (float expected = phase; expected < n; expected += period) {
                int centre = Math.round(expected);
                float peak = 0f;
                for (int offset = -2; offset <= 2; offset++) {
                    int index = centre + offset;
                    if (index >= 0 && index < n) {
                        peak = Math.max(peak, Math.max(0f, onset[index] - mean));
                    }
                }
                score += peak;
                hits++;
            }
            if (hits > 0) total = Math.max(total, score / hits);
        }
        return total;
    }
    private static float harmonicScore(float[] onset, float mean, float rate, int bpm, int n) {
        int halfLag = Math.round(rate * 30f / bpm);
        if (halfLag < 1) return 0f;
        float score = 0f;
        int count = 0;
        for (int i = halfLag; i < n; i += halfLag) {
            score += Math.max(0f, onset[i] - mean);
            count++;
        }
        return count == 0 ? 0f : score / count;
    }
    interface Callback { void onEstimated(int bpm); }
}
