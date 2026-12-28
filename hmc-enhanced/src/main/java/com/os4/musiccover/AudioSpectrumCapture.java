// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 Lewewe (HyperMusicCover-Enhanced, https://github.com/Lewewe/HyperMusicCover-Enhanced)
// Modifications Copyright (C) 2026 puhboo
package com.os4.musiccover;

import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.AudioPlaybackConfiguration;
import android.media.audiofx.Visualizer;
import android.media.session.MediaController;
import android.os.PowerManager;
import android.media.session.PlaybackState;
import android.os.SystemClock;
import java.util.ArrayList;

/** One playback capture shared by the BPM companion and all live music waves. */
final class AudioSpectrumCapture {
    /** power: unrounded power per bin from the internal capture, null from the output mix. */
    interface Listener { void onFft(Lease source, byte[] fft, int rate, float[] power); }
    private static final ArrayList<Lease> clients = new ArrayList<>();
    /** The output mix, for a phone where the playback capture will not start. */
    private static Visualizer effect;
    private static InternalAudioCapture playback;
    private static int fftPeak;
    private static long nonzeroSamples;
    private static long lastRestartMs;
    private static int recoveries;
    /** A media player playing on the phone, as AudioWaveSync's playback callback last said. */
    private static volatile boolean activeMedia;
    private static MediaController stateController;
    private static PlaybackState liveState;
    private static boolean liveRemote;
    /** Since when the session has said playing with nothing playing on the phone, or 0. */
    private static long silentSince;
    /** The track that silence was counted on. */
    private static String silentTrack;
    /** Silence this long, the session still saying playing, reads as playback elsewhere. */
    private static final long CASTING_SILENCE_MS = 3000L;
    private static long stateCheckedAt;
    /** How long the capture outlives its last client once the music stops or the screen goes dark. */
    private static final long LINGER_MS = 30_000L;
    private static long idleSince;

    /** Native island/media data can retain PAUSED across an automatic track change. */
    static boolean mediaPlaying(String packageName, boolean fallback) {
        MediaController controller = Main.miniPlayerSession();
        if (controller == null || (packageName != null && !packageName.equals(controller.getPackageName())))
            return fallback;
        pollState(controller);
        return liveState == null ? fallback : liveState.getState() == PlaybackState.STATE_PLAYING;
    }

    /** Playback sent to another device (Spotify Connect, Cast): nothing local to show, so the native waves stay. */
    static boolean casting() {
        MediaController controller = Main.miniPlayerSession();
        if (controller == null) return false;
        pollState(controller);
        return liveRemote;
    }

    private static void pollState(MediaController controller) {
        long now = SystemClock.uptimeMillis();
        // All display consumers call this on the UI thread. Avoid a Binder query per frame.
        if (controller == stateController && now - stateCheckedAt < 200L) return;
        stateController = controller;
        stateCheckedAt = now;
        // The watched session's callbacks already carry both: two binder calls fewer per poll.
        Main.SessionState cached = Main.watchedState(controller);
        boolean remote;
        if (cached != null) {
            liveState = cached.state;
            remote = cached.remote;
        } else {
            try { liveState = controller.getPlaybackState(); }
            catch (Throwable ignored) { liveState = null; }
            try { remote = controller.getPlaybackInfo().getPlaybackType() == MediaController.PlaybackInfo.PLAYBACK_TYPE_REMOTE; }
            catch (Throwable ignored) { remote = false; }
        }
        // Spotify Connect keeps a local session that says playing while the audio plays on
        // another device: nothing plays on the phone. A track change has the same gap briefly,
        // and a slow start can run past it: the count starts again with each track.
        boolean silent = !remote && liveState != null
                && liveState.getState() == PlaybackState.STATE_PLAYING && !mediaPlayingHere();
        String track = Main.sTrackKey;
        if (!silent || !java.util.Objects.equals(track, silentTrack)) silentSince = 0L;
        if (silent && silentSince == 0L) silentSince = now;
        silentTrack = track;
        liveRemote = remote || (silentSince != 0L && now - silentSince >= CASTING_SILENCE_MS);
    }

    /** Whether any media player is playing on this phone right now. */
    private static boolean mediaPlayingHere() {
        // Kept by the playback callback the waves already register: no query per poll.
        if (AudioWaveSync.listening()) return activeMedia;
        try {
            AudioManager audio = Main.appContext().getSystemService(AudioManager.class);
            for (AudioPlaybackConfiguration config : audio.getActivePlaybackConfigurations()) {
                if (config.getAudioAttributes().getUsage() == AudioAttributes.USAGE_MEDIA
                        && (int) Xp.callMethod(config, "getPlayerState") == 2) return true;
            }
            return false;
        } catch (Throwable ignored) {
            return true; // Unknown: keep our waves rather than hide them.
        }
    }

    static final class Lease {
        private final Listener listener;
        private final boolean visual;
        private volatile boolean closed;
        private volatile long everyMs;
        private Lease(boolean visual, Listener listener) { this.visual = visual; this.listener = listener; }
        /** The client only reads a frame this often; the capture slows to its fastest client. */
        void every(long ms) {
            synchronized (AudioSpectrumCapture.class) { everyMs = ms; retune(); }
        }
        void release() {
            synchronized (AudioSpectrumCapture.class) {
                if (closed) return;
                closed = true;
                clients.remove(this);
                retune();
                // Keep the playback capture registered while music plays: stopping and
                // re-registering the policy re-routes media, which stutters the audio.
                // Idle it (no transforms) and let checkHealth() release it. The output-mix
                // fallback re-routes nothing, so it goes at once.
                if (clients.isEmpty()) {
                    if (playback != null) playback.setIdle(true);
                    else shutdown();
                }
            }
        }
    }

    private static void retune() {
        if (playback == null) return;
        long ms = Long.MAX_VALUE;
        for (Lease client : clients) ms = Math.min(ms, client.everyMs);
        playback.setInterval(ms == Long.MAX_VALUE ? 0L : ms);
    }

    private static void shutdown() {
        InternalAudioCapture oldPlayback = playback;
        playback = null;
        if (oldPlayback != null) oldPlayback.stop();
        Visualizer old = effect;
        effect = null;
        if (old != null) {
            try { old.setEnabled(false); } catch (Throwable ignored) { }
            try { old.release(); } catch (Throwable ignored) { }
        }
        fftPeak = 0;
        idleSince = 0L;
        AudioWaveSync.stop();
    }

    private static boolean interactive() {
        PowerManager power = Main.appContext() == null ? null : Main.appContext().getSystemService(PowerManager.class);
        return power != null && power.isInteractive();
    }

    /** Call off the UI thread; samples are ephemeral and never recorded to disk. */
    static synchronized Lease acquire(Listener listener) {
        return acquire(false, listener);
    }

    static synchronized Lease acquire(boolean visual, Listener listener) {
        if (effect == null && playback == null) {
            try { playback = InternalAudioCapture.start(Main.appContext(), AudioSpectrumCapture::dispatch); }
            catch (Throwable t) { Xp.w("Using output-mix spectrum fallback: " + t); }
            if (playback == null) openOutputMix();
        } else if (playback != null && playback.isIdle()) {
            playback.setIdle(false);
        }
        idleSince = 0L;
        Lease client = new Lease(visual, listener);
        clients.add(client);
        retune();
        if (visual) AudioWaveSync.start(Main.appContext());
        return client;
    }

    private static void openOutputMix() {
        Visualizer created = new Visualizer(0);
        try {
            check(created.setScalingMode(Visualizer.SCALING_MODE_NORMALIZED));
            check(created.setCaptureSize(Visualizer.getCaptureSizeRange()[1]));
            check(created.setDataCaptureListener(new Visualizer.OnDataCaptureListener() {
                public void onWaveFormDataCapture(Visualizer source, byte[] data, int rate) { }
                public void onFftDataCapture(Visualizer source, byte[] data, int rate) { dispatch(source, data, rate, null); }
            }, Visualizer.getMaxCaptureRate(), false, true));
            effect = created;
            check(created.setEnabled(true));
        } catch (Throwable t) {
            effect = null;
            created.release();
            throw t;
        }
    }

    private static void check(int status) {
        if (status != Visualizer.SUCCESS) throw new IllegalStateException("Audio spectrum status " + status);
    }

    private static void dispatch(Object source, byte[] data, int rate, float[] power) {
        Lease[] targets;
        boolean internal;
        synchronized (AudioSpectrumCapture.class) {
            if (source != effect && source != playback) return;
            internal = source == playback;
            fftPeak = 0;
            for (int bin = 2; bin < data.length; bin++) fftPeak = Math.max(fftPeak, Math.abs((int) data[bin]));
            if (fftPeak > 0) nonzeroSamples++;
            targets = clients.toArray(new Lease[0]);
        }
        boolean delayed = internal && AudioWaveSync.enqueue(source, data, rate, power);
        for (Lease client : targets) if (!client.closed && (!delayed || !client.visual)) {
            try { client.listener.onFft(client, data, rate, power); }
            catch (Throwable t) { Xp.w("Audio spectrum consumer failed: " + t); }
        }
    }

    static void deliverDelayed(Object source, byte[] data, int rate, float[] power) {
        Lease[] targets;
        // Current clients, so one that joined after the frame was queued is fed at once.
        synchronized (AudioSpectrumCapture.class) {
            if (source != playback) return;
            targets = clients.toArray(new Lease[0]);
        }
        for (Lease client : targets) if (!client.closed && client.visual) {
            try { client.listener.onFft(client, data, rate, power); }
            catch (Throwable t) { Xp.w("Delayed spectrum consumer failed: " + t); }
        }
    }

    static synchronized void notePlaybackEpoch(long signature) {
        activeMedia = signature != 0;
    }

    static synchronized void checkHealth() {
        if (playback == null) return;
        long now = SystemClock.uptimeMillis();
        if (clients.isEmpty()) {
            // Stay registered (idle) while a media player is playing on the lit screen. Dark with
            // no wave to show it is let go after a while: draining the mix costs the battery for
            // as long as the music plays, but a short sleep still does not re-route audio.
            if (activeMedia && interactive()) idleSince = 0L;
            else if (idleSince == 0L) idleSince = now;
            if (idleSince != 0L && now - idleSince >= LINGER_MS) shutdown();
            return;
        }
        idleSince = 0L;
        // Only rebuild the capture when its read thread has actually died. Silence after a
        // player/session change is not a failure, and restarting the policy would hitch audio.
        if (playback.isRunning()) return;
        if (now - lastRestartMs < 3000L) return;
        lastRestartMs = now;
        InternalAudioCapture old = playback;
        playback = null;
        old.stop();
        try {
            playback = InternalAudioCapture.start(Main.appContext(), AudioSpectrumCapture::dispatch);
            recoveries++;
            retune();
        } catch (Throwable t) {
            Xp.w("Playback capture recovery failed: " + t);
            try { openOutputMix(); } catch (Throwable fallback) { Xp.w("Spectrum fallback failed: " + fallback); }
        }
    }

    static synchronized String describe() {
        return "audioCapture source=" + (playback != null ? "internal-playback" : effect != null ? "output-mix" : "none")
                + " fftPeak=" + fftPeak + " nonzeroSamples=" + nonzeroSamples + " clients=" + clients.size()
                + " recoveries=" + recoveries + " session=" + (stateController == null ? "none" : stateController.getPackageName())
                + " state=" + (liveState == null ? -1 : liveState.getState()) + "\n" + AudioWaveSync.describe();
    }
}
