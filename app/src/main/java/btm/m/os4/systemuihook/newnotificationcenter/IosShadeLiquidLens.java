package btm.m.os4.systemuihook.newnotificationcenter;

import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RenderEffect;
import android.graphics.RenderNode;
import android.graphics.RecordingCanvas;
import android.graphics.RuntimeShader;
import android.graphics.Shader;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;

import btm.m.os4.systemuihook.hypermusiccover.Xp;

/** Distance-field liquid optics, over refreshed hardware frames in screen coordinates. */
final class IosShadeLiquidLens {
    // Keep the optical silhouette at display resolution even when the scene is heavily blurred.
    private static final int HALF_SCALE_BLUR_PX = 12;
    private static final long REFRESH_INTERVAL_MS = 100L;
    private static final int STRIP_HEIGHT_BUCKET = 256;

    private static final String OPTICS = """
            uniform shader content;
            uniform float2 size, sceneSize, contentScale;
            uniform float radius, density, outputTop, sampleOffsetY;

            // Some RenderEffect inputs snap fractional coordinates even when the source
            // BitmapShader is linear. Interpolate premultiplied samples at texel centers.
            half4 sampleScene(float2 uv) {
                float2 hi = sceneSize - 0.5;
                float2 pos = clamp(uv * contentScale, float2(0.5), hi) - 0.5;
                float2 a = floor(pos) + 0.5;
                float2 b = min(a + 1.0, hi);
                float2 f = fract(pos);
                float4 upper = mix(float4(content.eval(a)), float4(content.eval(float2(b.x, a.y))), f.x);
                float4 lower = mix(float4(content.eval(float2(a.x, b.y))), float4(content.eval(b)), f.x);
                return half4(mix(upper, lower, f.y));
            }

            half4 main(float2 local) {
                float2 p = local + float2(0.0, outputTop);
                float2 hs = size * 0.5;
                float band = min(20.0 * density, min(hs.x, hs.y) * 0.85);
                float bottom = smoothstep(size.y - radius - 2.0 * band,
                                          size.y - radius - band + 2.0 * density, p.y);
                if (bottom <= 0.0) return half4(0.0);

                float2 cc = p - hs;
                float2 q = abs(cc) - hs + radius;
                float2 arc = max(q, float2(0.0));
                float len = length(arc);
                float inside = radius - len - min(max(q.x, q.y), 0.0);
                float edge = max(0.35 * density, 0.5);
                if (inside < -edge || inside >= band) return half4(0.0);

                // Use the actual outline normal. A center-directed component pulls straight
                // edges sideways on wide displays. Limit the outer slope of the circular bend.
                float2 side = q.x > q.y ? float2(1.0, 0.0) : float2(0.0, 1.0);
                float2 n = sign(cc) * (len > 0.001 ? arc / max(len, 0.001) : side);
                float t = clamp(1.0 - inside / band, 0.0, 1.0);
                float bend = (1.0 - sqrt(1.0 - 0.96 * t * t)) * 1.25;
                float2 shift = n * (3.0 * band * bend * smoothstep(0.0, 1.0, t));
                float2 uv = local + float2(0.0, sampleOffsetY) - shift;
                float position = abs(cc.x * cc.y) / max(hs.x * hs.y, 1.0);
                float2 split = shift * (0.3 * (0.4 + 0.6 * position));
                half4 red = sampleScene(uv - split);
                half4 green = sampleScene(uv);
                half4 blue = sampleScene(uv + split);
                half a = min(red.a, min(green.a, blue.a));
                half3 rgb = half3(red.r / max(red.a, half(0.001)), green.g / max(green.a, half(0.001)),
                                  blue.b / max(blue.a, half(0.001)));
                half luma = dot(rgb, half3(0.2126, 0.7152, 0.0722));
                rgb = clamp(mix(half3(luma), rgb, half(1.3)), 0.0, 1.0);
                float light = dot(n, float2(0.70710678));
                float rim = 1.0 - smoothstep(0.0, min(band, 3.0 * density), inside);
                float highlight = (0.08 + 0.13 * pow(abs(light), 4.0)) * rim;
                rgb = mix(rgb, half3(1.0), half(highlight));
                float coverage = smoothstep(-edge, edge, inside) * bottom * smoothstep(0.0, 0.85, t);
                a *= half(coverage);
                return half4(rgb * a, a);
            }
            """;

    private final View host;
    private final Runnable frameReady;
    private final Paint filtered = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Runnable refresh = this::capture;
    private RuntimeShader shader;
    private ViewGroup root;
    private Bitmap frame;
    private BitmapShader texture;
    private RenderNode optics;
    private RenderEffect sourceEffect, blurredSource;
    private int appliedBlur = -1, renderWidth, renderHeight;
    private float outputTop = Float.NaN, appliedDensity = Float.NaN;
    private boolean effectDirty;
    private int sourceTop, sourceCropWidth, sourceCropHeight;
    private float minSampleBottom, maxSampleBottom, appliedSampleBottom;
    private boolean running, pending, unavailable;
    private int generation, failures, width, height, sheetWidth, sheetHeight;
    private float offsetY, radius;
    private long requestedAt;

    IosShadeLiquidLens(View host, Runnable frameReady) { this.host = host; this.frameReady = frameReady; }

    boolean hasFrame() { return frame != null && shader != null; }

    void update(ViewGroup window, float offset, float corner, boolean visible) {
        if (window != root) { reset(); root = window; }
        if (window == null) return;
        if (radius != corner) effectDirty = true;
        offsetY = offset;
        radius = corner;
        int w = window.getWidth(), h = window.getHeight();
        boolean resized = width != w || height != h || sheetWidth != host.getWidth() || sheetHeight != host.getHeight();
        if (resized) {
            width = w; height = h;
            sheetWidth = host.getWidth(); sheetHeight = host.getHeight();
            generation++;
            pending = false;
            failures = 0;
            host.removeCallbacks(refresh);
            effectDirty = true;
        }
        if (!visible || w <= 0 || h <= 0 || sheetWidth <= 0 || sheetHeight <= 0) {
            if (running) { generation++; pending = false; }
            running = false;
            host.removeCallbacks(refresh);
            return;
        }
        if (unavailable) return;
        if (shader == null) {
            try {
                shader = new RuntimeShader(OPTICS);
                optics = new RenderNode("IosShadeEdgeOptics");
                filtered.setColor(0xFFFFFFFF);
                effectDirty = true;
            } catch (Throwable error) {
                fail(error);
                return;
            }
        }
        boolean starting = !running;
        running = true;
        if (starting || resized) {
            host.removeCallbacks(refresh);
            capture();
        }
    }

    private void prepareEffect() {
        float density = host.getResources().getDisplayMetrics().density;
        float corner = Math.max(0f, Math.min(radius, Math.min(sheetWidth, sheetHeight) * .5f));
        float scaleX = (float) frame.getWidth() / Math.max(1, sourceCropWidth);
        float scaleY = (float) frame.getHeight() / Math.max(1, sourceCropHeight);
        int blur = IosShadeBlurEffects.quantize(IosShadeBackdropBlur.currentRadius(root) * scaleY);
        // The input must fit in the effect bounds, but its origin is independent of the
        // output. Anchor the native-resolution strip to the sheet throughout a fast pull.
        int nodeHeight = Math.max(frame.getHeight(), (int) Math.ceil(corner + 40f * density + 1f));
        int nodeWidth = Math.max(frame.getWidth(), sheetWidth);
        float top = sheetHeight - nodeHeight;
        if (renderWidth != nodeWidth || renderHeight != nodeHeight) {
            renderWidth = nodeWidth; renderHeight = nodeHeight;
            optics.setPosition(0, 0, renderWidth, renderHeight);
            RecordingCanvas recording = optics.beginRecording(renderWidth, renderHeight);
            recording.drawRect(0f, 0f, renderWidth, renderHeight, filtered);
            optics.endRecording();
            effectDirty = true;
        }
        if (top != outputTop || appliedDensity != density) {
            outputTop = top;
            optics.setTranslationY(top);
            effectDirty = true;
            appliedDensity = density;
        }
        if (blurredSource == null || appliedBlur != blur) {
            // Blur the scaled source pixels first, so every displaced/chromatic sample is blurred.
            blurredSource = blur > 0 ? RenderEffect.createBlurEffect(blur, blur, sourceEffect, Shader.TileMode.CLAMP) : sourceEffect;
            appliedBlur = blur;
            effectDirty = true;
        }
        // If the gesture outruns the asynchronous crop, hold the nearest usable patch
        // until the next frame arrives. Clamping each UV alone stretches a single row.
        float sampleBottom = Math.max(minSampleBottom, Math.min(maxSampleBottom, offsetY + sheetHeight));
        if (!effectDirty && sampleBottom == appliedSampleBottom) return;
        appliedSampleBottom = sampleBottom;
        shader.setFloatUniform("size", (float) sheetWidth, (float) sheetHeight);
        shader.setFloatUniform("sceneSize", (float) frame.getWidth(), (float) frame.getHeight());
        shader.setFloatUniform("contentScale", scaleX, scaleY);
        shader.setFloatUniform("sampleOffsetY", sampleBottom - sourceTop - renderHeight);
        shader.setFloatUniform("radius", corner);
        shader.setFloatUniform("density", density);
        shader.setFloatUniform("outputTop", outputTop);
        // Runtime effects snapshot uniforms. Rebuild after geometry/source changes,
        // keeping the Gaussian source effect cached while its frame/radius are stable.
        optics.setRenderEffect(RenderEffect.createChainEffect(
                RenderEffect.createRuntimeShaderEffect(shader, "content"), blurredSource));
        effectDirty = false;
    }

    private void capture() {
        if (!running || pending || unavailable || root == null || failures >= 4) return;
        pending = true;
        requestedAt = SystemClock.uptimeMillis();
        int request = generation;
        float density = host.getResources().getDisplayMetrics().density;
        float bottom = offsetY + sheetHeight;
        int blur = IosShadeBackdropBlur.currentRadius(root);
        float captureScale = blur >= HALF_SCALE_BLUR_PX ? 0.5f : 1f;
        float support = Math.min(180f * density, 2.5f * blur);
        // Maximum inward displacement including dispersion is 60dp * 1.3.
        float reach = radius + 80f * density;
        int neededTop = (int) Math.floor(bottom - radius - 96f * density - support);
        int neededEnd = (int) Math.ceil(bottom + 64f * density + support);
        // Quantize the strip height to fixed buckets so Skia Vulkan reuses scratch render targets
        // instead of allocating new multi-megabyte GrVkTextureRenderTargets on every capture.
        int neededHeight = Math.max(1, neededEnd - neededTop);
        int stripHeight = Math.min(height,
                Math.max(STRIP_HEIGHT_BUCKET, ((neededHeight + STRIP_HEIGHT_BUCKET - 1) / STRIP_HEIGHT_BUCKET) * STRIP_HEIGHT_BUCKET));
        int center = (neededTop + neededEnd) / 2;
        int top = Math.max(0, Math.min(height - stripHeight, center - stripHeight / 2));
        int end = Math.min(height, top + stripHeight);
        int cropWidth = width;
        int cropHeight = Math.max(1, end - top);
        IosShadeBackdropCapture.request(root, top, end, captureScale, bitmap -> {
            if (!running || request != generation) {
                // Only unpublished frames are safe to recycle explicitly.
                if (bitmap != null) bitmap.recycle();
                return;
            }
            pending = false;
            if (bitmap != null) {
                boolean first = frame == null;
                failures = 0;
                frame = bitmap;
                sourceTop = top;
                sourceCropWidth = cropWidth;
                sourceCropHeight = cropHeight;
                minSampleBottom = top == 0 ? 0f : top + support + reach;
                maxSampleBottom = end == height ? height : end - support;
                try {
                    texture = new BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
                    texture.setFilterMode(BitmapShader.FILTER_MODE_LINEAR);
                    sourceEffect = RenderEffect.createShaderEffect(texture);
                    blurredSource = null;
                    effectDirty = true;
                    host.invalidate();
                    if (first) frameReady.run();
                } catch (Throwable error) { fail(error); return; }
            } else failures++;
            if (running && request == generation && failures < 4) {
                long delay = failures == 0 ? Math.max(1L, REFRESH_INTERVAL_MS - (SystemClock.uptimeMillis() - requestedAt))
                        : 80L << (failures - 1);
                host.postDelayed(refresh, delay);
            }
        });
    }

    void draw(Canvas canvas) {
        if (running && frame != null && shader != null && canvas.isHardwareAccelerated()) {
            try {
                prepareEffect();
                canvas.drawRenderNode(optics);
            } catch (Throwable error) { fail(error); }
        }
    }

    private void fail(Throwable error) {
        boolean hadFrame = hasFrame();
        unavailable = true;
        running = pending = false;
        generation++;
        host.removeCallbacks(refresh);
        frame = null;
        texture = null;
        releaseEffects();
        filtered.setShader(null);
        if (hadFrame) frameReady.run();
        Xp.log("[IOSShade] liquid optics unavailable: " + error);
    }

    void reset() {
        generation++;
        running = pending = unavailable = false;
        host.removeCallbacks(refresh);
        frame = null;
        root = null;
        failures = width = height = sheetWidth = sheetHeight = 0;
        texture = null;
        releaseEffects();
        filtered.setShader(null);
        shader = null;
    }

    private void releaseEffects() {
        if (optics != null) {
            optics.setRenderEffect(null);
            optics.discardDisplayList();
        }
        optics = null;
        sourceEffect = blurredSource = null;
        appliedBlur = -1;
        renderWidth = renderHeight = 0;
        outputTop = appliedDensity = Float.NaN;
        sourceCropWidth = sourceCropHeight = 0;
        effectDirty = true;
    }
}
