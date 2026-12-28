// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 Lewewe (HyperMusicCover-Enhanced, https://github.com/Lewewe/HyperMusicCover-Enhanced)
package com.os4.musiccover;

import android.graphics.Bitmap;
import android.opengl.EGL14;
import android.opengl.EGLContext;
import android.opengl.GLES20;
import android.opengl.GLES30;
import android.opengl.GLUtils;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Choreographer;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;

/**
 * The artwork's colour regions, drawn over the cover backdrop in the wallpaper process.
 *
 * Here and not in SystemUI because the notifications' glass samples this window and not
 * SystemUI's views: drawn there, the regions showed between the notifications and never in them
 * (measured 2026-11-01: a row's pixels did not move by one level as the regions did).
 *
 * The switches and the colours come from CoverGlow; a track's new colours ease in over the old.
 */
final class WallpaperGlow {
    private WallpaperGlow() {}

    /** Floats a region takes in the spec: centre x, y, radius, alpha, red, green, blue. */
    static final int STRIDE = 7;
    static final int REGIONS = 3;
    /** Control colours of the mesh, three floats each; a spec of that length draws the mesh. */
    static final int MESH = 16;
    /** How far a region wanders from the centre, as a share of the screen's width and height. */
    private static final float WANDER = 0.45f;
    /** Time constant of the fade in and out, and of a new track's colours, in seconds. */
    private static final float TAU = 0.2f;
    /** Past this without a drawn frame the GL thread has stopped: the screen is off. */
    private static final long STALL_MS = 2000L;
    /**
     * Shortest gap between drawn frames: 30 a second, every fourth refresh of a 120Hz panel. Every
     * frame also makes the glass over it blur again (SystemUI measured 58% at 60, 31-46% at 30).
     */
    private static final long FRAME_NS = 32_000_000L;
    private static final long IDLE_FRAME_NS = 66_000_000L;
    /** Off every location the OEM's programs use, whose arrays are left as they are. */
    private static final int ATTR = 7;

    private static final String VERTEX =
            "attribute vec2 aPos;\n"
            + "void main() { gl_Position = vec4(aPos, 0.0, 1.0); }\n";
    private static final String FRAGMENT =
            "precision highp float;\n"
            + "uniform float uHeight, uLevel, uEased;\n"
            + "uniform vec2 uSize;\n"
            + "uniform float uBeat, uSweep;\n"
            + "uniform vec2 uCentre[3];\n"
            + "uniform vec4 uAxes[3];\n"
            + "uniform float uRadius[3];\n"
            + "uniform vec4 uColour[3];\n"
            + "void main() {\n"
            + "  vec2 p = vec2(gl_FragCoord.x, uHeight - gl_FragCoord.y);\n"
            + "  vec3 c = vec3(0.0);\n"
            + "  float a = 0.0;\n"
            + "  for (int i = 0; i < 3; i++) {\n"
            + "    vec2 d = p - uCentre[i];\n"
            + "    d = vec2(dot(d, uAxes[i].xy), dot(d, uAxes[i].zw));\n"
            + "    float q = 1.0 - clamp(length(d) / uRadius[i], 0.0, 1.0);\n"
            + "    q = mix(q, q * q * (3.0 - 2.0 * q), uEased);\n"
            + "    float s = uColour[i].a * q;\n"
            + "    c = c * (1.0 - s) + uColour[i].rgb * s;\n"
            + "    a = a + s - a * s;\n"
            + "  }\n"
            + "  vec2 uv = p / max(uSize, vec2(1.0));\n"
            + "  float line = uv.y - (uSweep + (uv.x - 0.5) * 0.30);\n"
            + "  float beam = exp(-line * line * 42.0);\n"
            + "  float halo = exp(-line * line * 9.0);\n"
            + "  vec3 lit = mix(uColour[0].rgb, vec3(1.0), 0.55);\n"
            + "  c = c * (1.0 + 0.02 * uBeat) + lit * (beam * (0.005 + 0.03 * uBeat) + halo * 0.012 * uBeat);\n"
            // Noise of under one level: slow gradients this wide band without it.
            + "  float n = fract(52.9829189 * fract(dot(gl_FragCoord.xy, vec2(0.06711056, 0.00583715))));\n"
            + "  gl_FragColor = vec4((c + (n - 0.5) * a / 255.0) * uLevel, a * uLevel);\n"
            + "}\n";

    /**
     * One bicubic Bezier patch over a 4x4 grid of colours, its coordinates bent by slow waves.
     * A single patch has no seams, and evaluating it here costs no vertex data.
     */
    private static final String MESH_FRAGMENT =
            "precision highp float;\n"
            + "uniform vec2 uSize;\n"
            + "uniform float uLevel, uWarp, uBeat, uSweep;\n"
            + "uniform vec4 uPhase;\n"
            + "uniform vec3 uGrid[16];\n"
            + "vec4 bern(float t) {\n"
            + "  float s = 1.0 - t;\n"
            + "  return vec4(s * s * s, 3.0 * s * s * t, 3.0 * s * t * t, t * t * t);\n"
            + "}\n"
            + "void main() {\n"
            + "  vec2 p = vec2(gl_FragCoord.x, uSize.y - gl_FragCoord.y) / uSize;\n"
            + "  vec2 q = p + uWarp * 0.14 * vec2(sin(p.y * 3.1 + uPhase.x) + 0.5 * sin(p.x * 4.3 + uPhase.y),\n"
            + "                                   sin(p.x * 2.7 + uPhase.z) + 0.5 * sin(p.y * 3.7 + uPhase.w));\n"
            + "  q = clamp(q, 0.0, 1.0);\n"
            + "  vec4 u = bern(q.x), v = bern(q.y);\n"
            + "  vec3 c = vec3(0.0);\n"
            + "  for (int j = 0; j < 4; j++) {\n"
            + "    vec3 row = vec3(0.0);\n"
            + "    for (int i = 0; i < 4; i++) row += u[i] * uGrid[j * 4 + i];\n"
            + "    c += v[j] * row;\n"
            + "  }\n"
            + "  float line = q.y - (uSweep + (q.x - 0.5) * 0.30);\n"
            + "  float beam = exp(-line * line * 36.0);\n"
            + "  float halo = exp(-line * line * 8.0);\n"
            + "  vec3 lit = mix(c, vec3(1.0), 0.55);\n"
            + "  c = c * (1.0 + 0.02 * uBeat) + lit * (beam * (0.005 + 0.03 * uBeat) + halo * 0.012 * uBeat);\n"
            + "  float n = fract(52.9829189 * fract(dot(gl_FragCoord.xy, vec2(0.06711056, 0.00583715))));\n"
            + "  gl_FragColor = vec4((c + (n - 0.5) / 255.0) * uLevel, uLevel);\n"
            + "}\n";

    /** The blurred artwork itself, drifting in three slow layers with a beat-lit band. */
    private static final String FLOW_FRAGMENT =
            "precision highp float;\n"
            + "uniform sampler2D uArt;\n"
            + "uniform sampler2D uArtTo;\n"
            + "uniform vec2 uResolution;\n"
            + "uniform float uLevel, uTime, uBeat, uSweep, uDim, uMix;\n"
            + "uniform vec2 uBand, uOff1, uOff2;\n"
            + "uniform vec3 uCos, uSin;\n"
            + "vec2 layerUv(vec2 uv, float c, float s, float zoom, vec2 offset) {\n"
            + "  vec2 p = uv - 0.5;\n"
            + "  p = vec2(p.x * c - p.y * s, p.x * s + p.y * c) / zoom + 0.5 + offset;\n"
            + "  return clamp(p, vec2(0.002), vec2(0.998));\n"
            + "}\n"
            + "vec3 sampleArt(vec2 uv) {\n"
            + "  if (uMix >= 0.999) return texture2D(uArtTo, uv).rgb;\n"
            + "  if (uMix <= 0.001) return texture2D(uArt, uv).rgb;\n"
            + "  return mix(texture2D(uArt, uv).rgb, texture2D(uArtTo, uv).rgb, uMix);\n"
            + "}\n"
            + "void main() {\n"
            + "  vec2 uv = vec2(gl_FragCoord.x, uResolution.y - gl_FragCoord.y) / uResolution;\n"
            + "  float turn = 6.2831853;\n"
            + "  float t = uTime;\n"
            + "  vec2 p = uv * 2.0 - 1.0;\n"
            + "  float w1 = sin(p.y * 2.4 + t * 0.23 + 1.2 * p.x);\n"
            + "  float w2 = cos(p.x * 2.7 - t * 0.19 + 1.1 * p.y);\n"
            + "  vec2 q = clamp(uv + vec2(w1, w2) * 0.09, vec2(0.002), vec2(0.998));\n"
            + "  vec3 l0 = sampleArt(layerUv(q, uCos.x, uSin.x, 1.04, vec2(0.0)));\n"
            + "  vec3 l1 = sampleArt(layerUv(q, uCos.y, uSin.y, 1.68, uOff1));\n"
            + "  vec3 l2 = sampleArt(layerUv(q, uCos.z, uSin.z, 2.08, uOff2));\n"
            + "  float s1 = sin(dot(uv, vec2(2.4, 1.5)) * 3.14159 + t * 0.09 + w1 * 1.4);\n"
            + "  float b1 = 0.22 + 0.20 * (0.5 + 0.5 * s1);\n"
            + "  float b2 = 0.12 + 0.14 * (0.5 + 0.5 * cos(dot(uv, vec2(-1.4, 2.7)) * 3.14159 - t * 0.08 + w2 * 1.4));\n"
            + "  b2 = min(0.55, b2 + 0.25 * uBeat);\n"
            + "  vec3 c = mix(mix(l0, l1, b1), l2, b2);\n"
            + "  float lum = dot(c, vec3(0.2126, 0.7152, 0.0722));\n"
            + "  c = mix(vec3(lum), c, 1.10);\n"
            + "  float light = 0.5 + 0.5 * s1;\n"
            + "  c *= (0.96 + 0.04 * light) * uDim;\n"
            + "  float line = uv.y - (uSweep + (uv.x - 0.5) * 0.30);\n"
            + "  float beam = exp(-line * line * 36.0);\n"
            + "  float halo = exp(-line * line * 8.0);\n"
            + "  vec3 lit = mix(c, vec3(1.0), 0.35);\n"
            + "  c = c * (1.0 + 0.03 * uBeat) + lit * (beam * (0.002 + 0.035 * uBeat) + halo * 0.015 * uBeat);\n"
            + "  float band = 0.0;\n"
            + "  if (uBand.y > uBand.x) {\n"
            + "    float f = 0.025;\n"
            + "    band = smoothstep(uBand.x - f, uBand.x + f, uv.y) * (1.0 - smoothstep(uBand.y - f, uBand.y + f, uv.y));\n"
            + "  }\n"
            + "  float vis = (1.0 - band) * uLevel;\n"
            + "  gl_FragColor = vec4(clamp(c, 0.0, 1.0) * vis, vis);\n"
            + "}\n";

    private static final String BLIT_FRAGMENT =
            "precision mediump float;\n"
            + "uniform sampler2D uTexture;\n"
            + "uniform vec2 uResolution;\n"
            + "void main() { gl_FragColor = texture2D(uTexture, gl_FragCoord.xy / uResolution); }\n";

    // Main thread.
    private static boolean sOn, sDrift, sLooping, sFlowOn, sFlowAnimate = true;
    private static float[] sTarget;
    private static long sLastTick, sLastRequest;
    private static float sBeatStrength, sBeatSmooth;
    private static long sBeatAt;
    private static long sLastPushBeatAt;
    private static float sPushKick;
    private static final float PUSH_GAIN = 3.2f;
    private static final float PUSH_DECAY_S = 0.085f;

    // Read by the GL thread.
    private static volatile float sLevel, sFlowLevel;
    private static volatile boolean sFlowRestart = true;
    /** Uptime until which a frozen flow still redraws to crossfade onto new artwork. */
    private static volatile long sFlowMixUntil;
    private static volatile boolean sDrawDrift;
    private static volatile float[] sSpec;
    private static volatile long sLastDraw;
    private static volatile float sAnimTime, sBeatLevel, sBeatPush;

    // GL thread.
    private static volatile boolean sBroken;
    private static EGLContext sCtx, sFlowCtx;
    private static int sProgram, uHeight, uLevel, uEased, uCentre, uAxes, uRadius, uColour;
    private static int uRegionSize, uRegionBeat, uRegionSweep;
    private static int sMeshProgram, uMeshSize, uMeshLevel, uMeshWarp, uMeshPhase, uMeshGrid, uMeshBeat, uMeshSweep;
    private static int sFlowProgram, uFlowArt, uFlowArtTo, uFlowMix, uFlowResolution, uFlowTime, uFlowBeat, uFlowSweep, uFlowLevel;
    private static int uFlowDim, uFlowBand, uFlowOff1, uFlowOff2, uFlowCos, uFlowSin;
    private static int sFlowBlitProgram, uFlowBlitTex, uFlowBlitRes;
    private static int sFlowFbo, sFlowFboTex, sFlowFboW, sFlowFboH;
    private static int sFlowTexture, sFlowTextureNext;
    private static Bitmap sFlowTextureBitmap, sFlowTextureNextBitmap;
    private static long sFlowMixStart;
    private static final long FLOW_MIX_MS = 1200L;
    private static final float[] sCentres = new float[2 * REGIONS];
    private static final float[] sAxesV = new float[4 * REGIONS];
    private static final float[] sRadii = new float[REGIONS];
    private static final float[] sColours = new float[4 * REGIONS];
    private static final int[] sInt = new int[1];
    private static final int[] sBlend = new int[4];
    private static final int[] sViewport = new int[4];
    private static final FloatBuffer QUAD = ByteBuffer.allocateDirect(8 * 4)
            .order(ByteOrder.nativeOrder()).asFloatBuffer()
            .put(new float[]{-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f});

    /** From CoverGlow's message. A null or short spec keeps the colours there are. */
    static void set(final boolean on, final boolean drift, final float[] spec) {
        set(on, drift, spec, 0f, 0L);
    }

    /** From CoverGlow's message, with an optional beat pulse to light and speed the flow. */
    static void set(final boolean on, final boolean drift, final float[] spec,
            final float beat, final long beatAt) {
        new Handler(Looper.getMainLooper()).post(() -> {
            sOn = on;
            sDrift = drift;
            sDrawDrift = drift;
            if (spec != null && (spec.length == REGIONS * STRIDE || spec.length == MESH * 3)) {
                sTarget = spec;
                // Regions and mesh do not ease into each other; a switch simply cuts over.
                if (sSpec == null || sLevel <= 0f || sSpec.length != spec.length) sSpec = spec.clone();
            }
            if (beatAt != 0L && beat > 0f) {
                sBeatStrength = beat;
                sBeatAt = beatAt;
            }
            startLoop();
        });
    }

    static void setFlow(final boolean on, final boolean animate, final float beat, final long beatAt) {
        new Handler(Looper.getMainLooper()).post(() -> {
            sFlowOn = on;
            sFlowAnimate = animate;
            if (beatAt != 0L && beat > 0f) {
                sBeatStrength = beat;
                sBeatAt = beatAt;
            }
            startLoop();
        });
    }

    /**
     * New artwork reached the wallpaper. A frozen flow still redraws while it crossfades onto it,
     * then the loop goes quiet again.
     */
    static void artChanged() {
        sFlowMixUntil = SystemClock.uptimeMillis() + FLOW_MIX_MS + 150L;
        if (Looper.myLooper() == Looper.getMainLooper()) startLoop();
        else new Handler(Looper.getMainLooper()).post(WallpaperGlow::startLoop);
    }

    private static void startLoop() {
        if (sLooping || (sTarget == null && !sFlowOn && sFlowLevel <= 0f) || sBroken) return;
        sLooping = true;
        sLastTick = 0L;
        sLastDraw = SystemClock.uptimeMillis();
        Choreographer.getInstance().postFrameCallback(WallpaperGlow::tick);
    }

    private static void tick(long nowNs) {
        sLooping = false;
        if (sBroken) return;
        float dt = sLastTick == 0L ? 0f : Math.min(0.1f, (nowNs - sLastTick) / 1e9f);
        sLastTick = nowNs;
        float k = dt <= 0f ? 0f : (float) (1.0 - Math.exp(-dt / TAU));

        float want = sOn ? 1f : 0f;
        float level = sLevel + (want - sLevel) * k;
        if (Math.abs(want - level) < 0.004f) level = want;
        sLevel = level;
        float flowWant = sFlowOn ? 1f : 0f;
        float flowLevel = sFlowLevel + (flowWant - sFlowLevel) * k;
        if (Math.abs(flowWant - flowLevel) < 0.004f) flowLevel = flowWant;
        sFlowLevel = flowLevel;

        boolean moving = false;
        float[] have = sSpec, target = sTarget;
        if (have != null && target != null && have != target) {
            float[] next = new float[have.length];
            for (int i = 0; i < have.length; i++) {
                next[i] = have[i] + (target[i] - have[i]) * k;
                if (Math.abs(target[i] - next[i]) < 0.002f) next[i] = target[i];
                moving |= next[i] != target[i];
            }
            sSpec = moving ? next : target;
        }

        long nowMs = SystemClock.uptimeMillis();
        float rawBeat = 0f;
        if (sBeatAt != 0L && sBeatStrength > 0f) {
            long since = Math.max(0L, nowMs - sBeatAt);
            rawBeat = sBeatStrength * (float) Math.exp(-since / 160.0);
            if (rawBeat < 0.002f) rawBeat = 0f;
        }
        if (dt > 0f) {
            float rate = rawBeat > sBeatSmooth
                    ? (float) (1.0 - Math.exp(-dt / 0.07))
                    : (float) (1.0 - Math.exp(-dt / 0.18));
            sBeatSmooth += (rawBeat - sBeatSmooth) * rate;
        }
        if (sBeatSmooth < 0.002f) sBeatSmooth = 0f;
        if (flowLevel <= 0f && flowWant <= 0f) sFlowRestart = true;
        float beat = sBeatSmooth;
        // Typical kicks arrive around 0.5 strength; curve up so normals read as clearly as drops.
        float beatLevel = Math.min(1f, beat * 1.8f);
        sBeatLevel = sFlowAnimate ? beatLevel : 0f;
        if (sFlowAnimate) {
            sAnimTime += dt * (1f + 1.8f * beat);
            // Each beat is a short forward impulse rather than a sustained speed-up. The phase
            // only advances, so after the push the flow settles to normal drift without reversing.
            if (sBeatAt == 0L) {
                sLastPushBeatAt = 0L;
            } else if (sBeatAt != sLastPushBeatAt) {
                sLastPushBeatAt = sBeatAt;
                sPushKick = Math.max(sPushKick, sBeatStrength);
            }
            if (dt > 0f) {
                sBeatPush += dt * sPushKick * PUSH_GAIN;
                sPushKick *= (float) Math.exp(-dt / PUSH_DECAY_S);
                if (sPushKick < 0.001f) sPushKick = 0f;
            }
        }
        boolean crossfading = sFlowMixUntil != 0L && nowMs < sFlowMixUntil;
        boolean transitioning = level != want || flowLevel != flowWant || moving
                || (flowLevel > 0f && crossfading);
        boolean more = transitioning
                || (level > 0f && (sDrift || beat > 0f))
                || (flowLevel > 0f && sFlowAnimate);
        // Fades need every display frame; the steady drift can keep its lower drawing budget.
        long interval = frameInterval(transitioning, beat);
        if (!more || nowNs - sLastRequest >= interval) {
            sLastRequest = nowNs;
            WallpaperProbe.requestFrame(true);
        }
        if (!more) return;
        if (SystemClock.uptimeMillis() - sLastDraw > STALL_MS) {
            // Nothing asked for has been drawn. CoverGlow's own message ends or restarts this.
            if (want <= 0f) sLevel = 0f;
            if (flowWant <= 0f) sFlowLevel = 0f;
            return;
        }
        sLooping = true;
        Choreographer.getInstance().postFrameCallback(WallpaperGlow::tick);
    }

    static long frameInterval(boolean transitioning, float beat) {
        return transitioning ? 0L : beat > 0.02f ? FRAME_NS : IDLE_FRAME_NS;
    }

    /** A fade's progress: eased out with the clock's spring, or eased both ways for a track change. */
    static float ease(float t, boolean smooth) {
        return smooth ? t * t * (3f - 2f * t) : 1f - (1f - t) * (1f - t) * (1f - t);
    }

    /** On the GL thread, after the OEM has drawn the picture. Never fatal to the wallpaper. */
    static void draw() {
        float level = sLevel;
        float[] spec = sSpec;
        float flowLevel = sFlowLevel;
        boolean glow = level > 0f && spec != null;
        boolean flow = flowLevel > 0f;
        if ((!glow && !flow) || sBroken) return;
        sLastDraw = SystemClock.uptimeMillis();
        try {
            if (flow) drawFlow(flowLevel);
            // The colour style (regions vs mesh gradient) is its own pass over the backdrop.
            if (glow) drawNow(level, spec);
        } catch (Throwable t) {
            sBroken = true;
            Xp.w("MCWallpaperGlow: drawing failed, off from now on: " + t);
        }
    }

    /** Draws the looping blurred-artwork flow, replacing the static frosted backdrop. */
    private static void drawFlow(float level) {
        Bitmap art = WallpaperProbe.flowBitmap();
        if (art != null && art.isRecycled()) art = null;
        EGLContext ctx = EGL14.eglGetCurrentContext();
        if (!ctx.equals(sFlowCtx) || !isOurs(sFlowProgram, "uArtTo")) {
            sFlowProgram = buildFlow();
            sFlowBlitProgram = buildFlowBlit();
            sFlowFbo = 0;
            sFlowFboTex = 0;
            sFlowFboW = sFlowFboH = 0;
            sFlowTexture = 0;
            sFlowTextureNext = 0;
            sFlowTextureBitmap = null;
            sFlowTextureNextBitmap = null;
            sFlowMixStart = 0L;
            sFlowCtx = ctx;
        }
        if (sFlowTexture == 0 && sFlowTextureNext == 0 && art == null) return;
        // Starting again after flow was off: wait for the current art rather than showing the
        // previous track's texture.
        if (sFlowRestart && art == null) return;
        int[] one = sInt;
        GLES20.glGetIntegerv(GLES20.GL_CURRENT_PROGRAM, one, 0);
        int oldProgram = one[0];
        GLES20.glGetIntegerv(GLES20.GL_ACTIVE_TEXTURE, one, 0);
        int oldActive = one[0];
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        GLES20.glGetIntegerv(GLES20.GL_TEXTURE_BINDING_2D, one, 0);
        int oldTexture0 = one[0];
        GLES20.glActiveTexture(GLES20.GL_TEXTURE1);
        GLES20.glGetIntegerv(GLES20.GL_TEXTURE_BINDING_2D, one, 0);
        int oldTexture1 = one[0];
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        GLES20.glGetIntegerv(GLES20.GL_ARRAY_BUFFER_BINDING, one, 0);
        int oldBuffer = one[0];
        GLES20.glGetIntegerv(GLES20.GL_VIEWPORT, sViewport, 0);
        GLES20.glGetIntegerv(GLES20.GL_FRAMEBUFFER_BINDING, one, 0);
        int oldFbo = one[0];
        boolean blend = GLES20.glIsEnabled(GLES20.GL_BLEND);
        GLES20.glGetIntegerv(GLES20.GL_BLEND_SRC_RGB, one, 0);
        sBlend[0] = one[0];
        GLES20.glGetIntegerv(GLES20.GL_BLEND_DST_RGB, one, 0);
        sBlend[1] = one[0];
        GLES20.glGetIntegerv(GLES20.GL_BLEND_SRC_ALPHA, one, 0);
        sBlend[2] = one[0];
        GLES20.glGetIntegerv(GLES20.GL_BLEND_DST_ALPHA, one, 0);
        sBlend[3] = one[0];

        if (sFlowTexture == 0) {
            sFlowTexture = createFlowTexture();
            sFlowTextureBitmap = null;
        }
        if (sFlowRestart) {
            sFlowRestart = false;
            sFlowMixStart = 0L;
            sFlowTextureNextBitmap = null;
            uploadFlowTexture(sFlowTexture, art);
            sFlowTextureBitmap = art;
        } else if (art != null && art != sFlowTextureBitmap && art != sFlowTextureNextBitmap) {
            if (sFlowTextureBitmap == null) {
                uploadFlowTexture(sFlowTexture, art);
                sFlowTextureBitmap = art;
            } else {
                if (sFlowTextureNextBitmap != null) {
                    int swap = sFlowTexture;
                    sFlowTexture = sFlowTextureNext;
                    sFlowTextureNext = swap;
                    sFlowTextureBitmap = sFlowTextureNextBitmap;
                    sFlowTextureNextBitmap = null;
                }
                if (sFlowTextureNext == 0) sFlowTextureNext = createFlowTexture();
                uploadFlowTexture(sFlowTextureNext, art);
                sFlowTextureNextBitmap = art;
                sFlowMixStart = SystemClock.uptimeMillis();
                sFlowMixUntil = sFlowMixStart + FLOW_MIX_MS + 150L;
            }
        }
        float mix = 1f;
        if (sFlowMixStart != 0L && sFlowTextureNextBitmap != null) {
            long elapsed = Math.max(0L, SystemClock.uptimeMillis() - sFlowMixStart);
            float linear = Math.min(1f, elapsed / (float) FLOW_MIX_MS);
            mix = linear * linear * (3f - 2f * linear);
            if (linear >= 1f) {
                int swap = sFlowTexture;
                sFlowTexture = sFlowTextureNext;
                sFlowTextureNext = swap;
                sFlowTextureBitmap = sFlowTextureNextBitmap;
                sFlowTextureNextBitmap = null;
                sFlowMixStart = 0L;
                mix = 1f;
            }
        }
        int fullW = sViewport[2], fullH = sViewport[3];
        int halfW = Math.max(1, fullW / 2), halfH = Math.max(1, fullH / 2);
        boolean fbo = sFlowBlitProgram != 0 && ensureFlowFbo(halfW, halfH);
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, oldFbo);

        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, sFlowTexture);
        GLES20.glActiveTexture(GLES20.GL_TEXTURE1);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D,
                mix < 1f && sFlowTextureNextBitmap != null && sFlowTextureNext != 0
                        ? sFlowTextureNext : sFlowTexture);
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        GLES20.glUseProgram(sFlowProgram);
        GLES20.glUniform1i(uFlowArt, 0);
        GLES20.glUniform1i(uFlowArtTo, 1);
        GLES20.glUniform1f(uFlowMix, mix);
        GLES20.glUniform2f(uFlowResolution, fbo ? halfW : fullW, fbo ? halfH : fullH);
        GLES20.glUniform1f(uFlowLevel, level);
        GLES20.glUniform1f(uFlowTime, sAnimTime);
        GLES20.glUniform1f(uFlowBeat, sBeatLevel);
        GLES20.glUniform1f(uFlowSweep, sweep(sAnimTime));
        GLES20.glUniform1f(uFlowDim, WallpaperProbe.flowDim());
        GLES20.glUniform2f(uFlowBand, WallpaperProbe.flowCutTop(), WallpaperProbe.flowCutBottom());
        double flowT = sAnimTime;
        double turn = 2.0 * Math.PI;
        // A beat advances the layers along the direction they are already drifting; the push
        // phase is accumulated so the layers never travel backwards when the beat fades.
        double push = sBeatPush;
        double a0 = flowT * turn / 42.0 + push * 0.55;
        double a1 = -flowT * turn / 25.0 + 1.7 - push * 1.05;
        double a2 = -flowT * turn / 15.0 + 3.8 - push * 1.50;
        GLES20.glUniform3f(uFlowCos, (float) Math.cos(a0), (float) Math.cos(a1), (float) Math.cos(a2));
        GLES20.glUniform3f(uFlowSin, (float) Math.sin(a0), (float) Math.sin(a1), (float) Math.sin(a2));
        GLES20.glUniform2f(uFlowOff1,
                -0.13f + 0.10f * (float) Math.sin(flowT * 0.17),
                -0.10f + 0.10f * (float) Math.cos(flowT * 0.13));
        GLES20.glUniform2f(uFlowOff2,
                0.12f + 0.10f * (float) Math.sin(flowT * 0.13 + 1.3),
                0.13f + 0.10f * (float) Math.cos(flowT * 0.16 + 2.1));

        one[0] = 0;
        GLES20.glGetIntegerv(GLES30.GL_VERTEX_ARRAY_BINDING, one, 0);
        int oldVao = one[0];
        if (oldVao != 0) GLES30.glBindVertexArray(0);
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0);
        GLES20.glEnableVertexAttribArray(ATTR);
        QUAD.position(0);
        GLES20.glVertexAttribPointer(ATTR, 2, GLES20.GL_FLOAT, false, 0, QUAD);
        if (fbo) {
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, sFlowFbo);
            GLES20.glViewport(0, 0, halfW, halfH);
            GLES20.glDisable(GLES20.GL_BLEND);
            GLES20.glClearColor(0f, 0f, 0f, 0f);
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
        } else {
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, oldFbo);
            GLES20.glEnable(GLES20.GL_BLEND);
            GLES20.glBlendFuncSeparate(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA,
                    GLES20.GL_ZERO, GLES20.GL_ONE);
        }
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
        if (fbo) {
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, oldFbo);
            GLES20.glViewport(sViewport[0], sViewport[1], fullW, fullH);
            GLES20.glUseProgram(sFlowBlitProgram);
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, sFlowFboTex);
            GLES20.glUniform1i(uFlowBlitTex, 0);
            GLES20.glUniform2f(uFlowBlitRes, fullW, fullH);
            GLES20.glEnable(GLES20.GL_BLEND);
            GLES20.glBlendFuncSeparate(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA,
                    GLES20.GL_ZERO, GLES20.GL_ONE);
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
        }

        GLES20.glDisableVertexAttribArray(ATTR);
        GLES20.glBlendFuncSeparate(sBlend[0], sBlend[1], sBlend[2], sBlend[3]);
        if (!blend) GLES20.glDisable(GLES20.GL_BLEND);
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, oldFbo);
        GLES20.glViewport(sViewport[0], sViewport[1], sViewport[2], sViewport[3]);
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, oldBuffer);
        if (oldVao != 0) GLES30.glBindVertexArray(oldVao);
        GLES20.glUseProgram(oldProgram);
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, oldTexture0);
        GLES20.glActiveTexture(GLES20.GL_TEXTURE1);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, oldTexture1);
        GLES20.glActiveTexture(oldActive);
    }

    private static boolean ensureFlowFbo(int w, int h) {
        if (sFlowFbo != 0 && sFlowFboW == w && sFlowFboH == h) return true;
        if (sFlowFbo != 0) {
            GLES20.glDeleteFramebuffers(1, new int[]{sFlowFbo}, 0);
            sFlowFbo = 0;
        }
        if (sFlowFboTex != 0) {
            GLES20.glDeleteTextures(1, new int[]{sFlowFboTex}, 0);
            sFlowFboTex = 0;
        }
        int[] t = new int[1];
        GLES20.glGenTextures(1, t, 0);
        sFlowFboTex = t[0];
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, sFlowFboTex);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, w, h, 0,
                GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null);
        GLES20.glGenFramebuffers(1, t, 0);
        sFlowFbo = t[0];
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, sFlowFbo);
        GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0,
                GLES20.GL_TEXTURE_2D, sFlowFboTex, 0);
        if (GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER)
                != GLES20.GL_FRAMEBUFFER_COMPLETE) {
            GLES20.glDeleteFramebuffers(1, new int[]{sFlowFbo}, 0);
            GLES20.glDeleteTextures(1, new int[]{sFlowFboTex}, 0);
            sFlowFbo = sFlowFboTex = 0;
            return false;
        }
        sFlowFboW = w;
        sFlowFboH = h;
        return true;
    }

    private static int buildFlowBlit() {
        int p = link(BLIT_FRAGMENT);
        uFlowBlitTex = GLES20.glGetUniformLocation(p, "uTexture");
        uFlowBlitRes = GLES20.glGetUniformLocation(p, "uResolution");
        return p;
    }

    private static int createFlowTexture() {
        int[] texture = new int[1];
        GLES20.glGenTextures(1, texture, 0);
        int id = texture[0];
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, id);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
        return id;
    }

    private static void uploadFlowTexture(int texture, Bitmap art) {
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texture);
        int tw = Math.min(160, art.getWidth());
        int th = Math.max(1, Math.round(tw * art.getHeight() / (float) art.getWidth()));
        Bitmap small = null;
        try {
            small = Bitmap.createScaledBitmap(art, tw, th, true);
            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, small, 0);
        } finally {
            if (small != null && small != art) small.recycle();
        }
    }

    private static void drawNow(float level, float[] spec) {
        EGLContext ctx = EGL14.eglGetCurrentContext();
        if (!ctx.equals(sCtx) || !isOurs(sProgram, "uCentre")) {
            // A program goes with its context, and the engine rebuilds the context at will.
            sProgram = build();
            sMeshProgram = buildMesh();
            sCtx = ctx;
        }

        int[] one = sInt;
        GLES20.glGetIntegerv(GLES20.GL_CURRENT_PROGRAM, one, 0);
        int oldProgram = one[0];
        GLES20.glGetIntegerv(GLES20.GL_ARRAY_BUFFER_BINDING, one, 0);
        int oldBuffer = one[0];
        boolean blend = GLES20.glIsEnabled(GLES20.GL_BLEND);
        GLES20.glGetIntegerv(GLES20.GL_BLEND_SRC_RGB, one, 0);
        sBlend[0] = one[0];
        GLES20.glGetIntegerv(GLES20.GL_BLEND_DST_RGB, one, 0);
        sBlend[1] = one[0];
        GLES20.glGetIntegerv(GLES20.GL_BLEND_SRC_ALPHA, one, 0);
        sBlend[2] = one[0];
        GLES20.glGetIntegerv(GLES20.GL_BLEND_DST_ALPHA, one, 0);
        sBlend[3] = one[0];
        GLES20.glGetIntegerv(GLES20.GL_VIEWPORT, sViewport, 0);

        double t = sAnimTime;
        float beat = sBeatLevel;
        float sweep = sweep(t);
        if (spec.length == MESH * 3) {
            GLES20.glUseProgram(sMeshProgram);
            GLES20.glUniform2f(uMeshSize, sViewport[2], sViewport[3]);
            GLES20.glUniform1f(uMeshLevel, level);
            GLES20.glUniform1f(uMeshWarp, sDrawDrift ? 1f : 0f);
            GLES20.glUniform1f(uMeshBeat, beat);
            GLES20.glUniform1f(uMeshSweep, sweep);
            // Worked out here so the shader's floats never see a large time.
            GLES20.glUniform4f(uMeshPhase, phase(t, 37.0), phase(t, 53.0), phase(t, 43.0), phase(t, 29.0));
            GLES20.glUniform3fv(uMeshGrid, MESH, spec, 0);
        } else {
            pose(spec, sViewport[2], sViewport[3], sDrawDrift, t, beat);
            GLES20.glUseProgram(sProgram);
            GLES20.glUniform1f(uHeight, sViewport[3]);
            GLES20.glUniform1f(uLevel, level);
            GLES20.glUniform1f(uEased, sDrawDrift ? 1f : 0f);
            GLES20.glUniform2f(uRegionSize, sViewport[2], sViewport[3]);
            GLES20.glUniform1f(uRegionBeat, beat);
            GLES20.glUniform1f(uRegionSweep, sweep);
            GLES20.glUniform2fv(uCentre, REGIONS, sCentres, 0);
            GLES20.glUniform4fv(uAxes, REGIONS, sAxesV, 0);
            GLES20.glUniform1fv(uRadius, REGIONS, sRadii, 0);
            GLES20.glUniform4fv(uColour, REGIONS, sColours, 0);
        }

        // MiWallpaper draws from VAOs and leaves one bound. Under it a client-side pointer is
        // refused and the quad came out of stale vertices: a diagonal cut through the glow.
        one[0] = 0;
        GLES20.glGetIntegerv(GLES30.GL_VERTEX_ARRAY_BINDING, one, 0);
        int oldVao = one[0];
        if (oldVao != 0) GLES30.glBindVertexArray(0);
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0);
        GLES20.glEnableVertexAttribArray(ATTR);
        QUAD.position(0);
        GLES20.glVertexAttribPointer(ATTR, 2, GLES20.GL_FLOAT, false, 0, QUAD);
        GLES20.glEnable(GLES20.GL_BLEND);
        GLES20.glBlendFuncSeparate(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA,
                GLES20.GL_ZERO, GLES20.GL_ONE);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);

        GLES20.glDisableVertexAttribArray(ATTR);
        GLES20.glBlendFuncSeparate(sBlend[0], sBlend[1], sBlend[2], sBlend[3]);
        if (!blend) GLES20.glDisable(GLES20.GL_BLEND);
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, oldBuffer);
        if (oldVao != 0) GLES30.glBindVertexArray(oldVao);
        GLES20.glUseProgram(oldProgram);
    }

    /** Where the regions are this frame: the spec's own places, or roaming. */
    private static void pose(float[] spec, int w, int h, boolean drift, double t, float beat) {
        float side = Math.max(w, h);
        for (int i = 0; i < REGIONS; i++) {
            int s = i * STRIDE;
            float cx = spec[s] * w, cy = spec[s + 1] * h;
            double cos = 1.0, sin = 0.0;
            float sx = 1f, sy = 1f;
            if (drift) {
                // Two out-of-step waves per axis (periods 23-61s) never repeat a path: each region
                // roams the whole screen slowly. The phases hold across a track change.
                double ax = 0.9 + i * 2.1, ay = 2.3 + i * 1.3;
                cx = w * (0.5f + WANDER * (0.6f * wave(t, 41.0 + 11.0 * i, ax) + 0.4f * wave(t, 23.0 + 5.0 * i, ay)));
                cy = h * (0.5f + WANDER * (0.6f * wave(t, 47.0 + 7.0 * i, ay) + 0.4f * wave(t, 29.0 + 9.0 * i, ax)));
                // Stretched and slowly turning, so it reads as a wash of colour, not a circle.
                double angle = 2.0 * Math.PI * ((t / (53.0 + 17.0 * i)) % 1.0) + i * 1.05;
                cos = Math.cos(angle);
                sin = Math.sin(angle);
                sx = 1.5f;
                sy = 0.75f;
            }
            sCentres[2 * i] = cx;
            sCentres[2 * i + 1] = cy;
            sAxesV[4 * i] = (float) (cos / sx);
            sAxesV[4 * i + 1] = (float) (sin / sx);
            sAxesV[4 * i + 2] = (float) (-sin / sy);
            sAxesV[4 * i + 3] = (float) (cos / sy);
            sRadii[i] = Math.max(1f, spec[s + 2] * side * (1f + 0.04f * beat));
            sColours[4 * i] = spec[s + 4];
            sColours[4 * i + 1] = spec[s + 5];
            sColours[4 * i + 2] = spec[s + 6];
            sColours[4 * i + 3] = spec[s + 3];
        }
    }

    private static float wave(double t, double period, double phase) {
        return (float) Math.sin(2.0 * Math.PI * ((t / period) % 1.0) + phase);
    }

    private static float sweep(double t) {
        return (float) (0.5 + 0.18 * Math.sin(t * 0.26));
    }

    private static float phase(double t, double period) {
        return (float) (2.0 * Math.PI * ((t / period) % 1.0));
    }

    private static int buildFlow() {
        int p = link(FLOW_FRAGMENT);
        uFlowArt = GLES20.glGetUniformLocation(p, "uArt");
        uFlowArtTo = GLES20.glGetUniformLocation(p, "uArtTo");
        uFlowMix = GLES20.glGetUniformLocation(p, "uMix");
        uFlowResolution = GLES20.glGetUniformLocation(p, "uResolution");
        uFlowLevel = GLES20.glGetUniformLocation(p, "uLevel");
        uFlowTime = GLES20.glGetUniformLocation(p, "uTime");
        uFlowBeat = GLES20.glGetUniformLocation(p, "uBeat");
        uFlowSweep = GLES20.glGetUniformLocation(p, "uSweep");
        uFlowDim = GLES20.glGetUniformLocation(p, "uDim");
        uFlowBand = GLES20.glGetUniformLocation(p, "uBand");
        uFlowOff1 = GLES20.glGetUniformLocation(p, "uOff1");
        uFlowOff2 = GLES20.glGetUniformLocation(p, "uOff2");
        uFlowCos = GLES20.glGetUniformLocation(p, "uCos");
        uFlowSin = GLES20.glGetUniformLocation(p, "uSin");
        return p;
    }

    private static int buildMesh() {
        int p = link(MESH_FRAGMENT);
        uMeshSize = GLES20.glGetUniformLocation(p, "uSize");
        uMeshLevel = GLES20.glGetUniformLocation(p, "uLevel");
        uMeshWarp = GLES20.glGetUniformLocation(p, "uWarp");
        uMeshPhase = GLES20.glGetUniformLocation(p, "uPhase");
        uMeshGrid = GLES20.glGetUniformLocation(p, "uGrid");
        uMeshBeat = GLES20.glGetUniformLocation(p, "uBeat");
        uMeshSweep = GLES20.glGetUniformLocation(p, "uSweep");
        return p;
    }

    /**
     * Whether `program` is still the one of ours with `uniform`. A context rebuilt after an idle
     * second can sit at the old one's address and compare equal, where the number is nobody's or
     * the OEM's own: its shader drew the far picture over one triangle, a cut across every fade.
     */
    private static boolean isOurs(int program, String uniform) {
        return GLES20.glIsProgram(program) && GLES20.glGetUniformLocation(program, uniform) >= 0;
    }

    private static int link(String fragment) {
        int vs = compile(GLES20.GL_VERTEX_SHADER, VERTEX);
        int fs = compile(GLES20.GL_FRAGMENT_SHADER, fragment);
        int p = GLES20.glCreateProgram();
        GLES20.glAttachShader(p, vs);
        GLES20.glAttachShader(p, fs);
        GLES20.glBindAttribLocation(p, ATTR, "aPos");
        GLES20.glLinkProgram(p);
        GLES20.glDeleteShader(vs);
        GLES20.glDeleteShader(fs);
        GLES20.glGetProgramiv(p, GLES20.GL_LINK_STATUS, sInt, 0);
        if (sInt[0] == 0) throw new IllegalStateException("link: " + GLES20.glGetProgramInfoLog(p));
        return p;
    }

    private static int build() {
        int p = link(FRAGMENT);
        uHeight = GLES20.glGetUniformLocation(p, "uHeight");
        uLevel = GLES20.glGetUniformLocation(p, "uLevel");
        uEased = GLES20.glGetUniformLocation(p, "uEased");
        uRegionSize = GLES20.glGetUniformLocation(p, "uSize");
        uRegionBeat = GLES20.glGetUniformLocation(p, "uBeat");
        uRegionSweep = GLES20.glGetUniformLocation(p, "uSweep");
        uCentre = GLES20.glGetUniformLocation(p, "uCentre");
        uAxes = GLES20.glGetUniformLocation(p, "uAxes");
        uRadius = GLES20.glGetUniformLocation(p, "uRadius");
        uColour = GLES20.glGetUniformLocation(p, "uColour");
        return p;
    }

    private static int compile(int type, String source) {
        int s = GLES20.glCreateShader(type);
        GLES20.glShaderSource(s, source);
        GLES20.glCompileShader(s);
        GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, sInt, 0);
        if (sInt[0] == 0) throw new IllegalStateException("compile: " + GLES20.glGetShaderInfoLog(s));
        return s;
    }
}
