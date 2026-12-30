package btm.m.os4.systemuihook.newnotificationcenter;

import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.ColorSpace;
import android.graphics.HardwareBufferRenderer;
import android.graphics.Paint;
import android.graphics.RecordingCanvas;
import android.graphics.RenderEffect;
import android.graphics.RenderNode;
import android.graphics.RuntimeShader;
import android.graphics.Shader;
import android.hardware.HardwareBuffer;
import android.hardware.SyncFence;
import android.os.Build;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;

import btm.m.os4.systemuihook.hypermusiccover.Xp;

/** Distance-field liquid optics, over refreshed hardware frames in screen coordinates. */
final class IosShadeLiquidLens {
    // Keep the optical silhouette at display resolution even when the scene is heavily blurred.
    private static final int HALF_SCALE_BLUR_PX = 12;
    private static final long REFRESH_INTERVAL_MS = 100L;
    private static final int STRIP_HEIGHT_BUCKET = 256;
    private static final Executor DIRECT_EXECUTOR = Runnable::run;

    // Direct 3-tap hardware-filtered AGSL shader bound to a linear BitmapShader input.
    // Avoiding 12-tap manual bilinear evals and RenderEffect chains keeps Vulkan SPIR-V
    // pipeline compilation instantaneous on Adreno (prevents RenderThread ANRs on pull-down).
    private static final String OPTICS = """
            uniform shader content;
            uniform float2 size, sceneSize, contentScale;
            uniform float radius, density, sampleOffsetY;

            half4 sampleScene(float2 uv) {
                float2 hi = max(sceneSize - 0.5, float2(0.5));
                float2 pos = clamp(uv * contentScale, float2(0.5), hi);
                return content.eval(pos);
            }

            half4 main(float2 p) {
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
                float2 uv = p + float2(0.0, sampleOffsetY) - shift;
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

    /**
     * 3-slot HardwareBufferRenderer pre-blur ring so frosted captures blur once per
     * (bitmap, quantizedBlur) change instead of chaining RenderEffects every frame.
     */
    private static final class StripBlurCache {
        private static final class Slot {
            HardwareBuffer buffer;
            HardwareBufferRenderer renderer;
            Bitmap bitmap;
            BitmapShader shader;
        }

        private final Slot[] slots = new Slot[]{new Slot(), new Slot(), new Slot()};
        private final Paint blurPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
        private RenderNode blurNode;
        private int slotIndex;
        private int bufWidth, bufHeight;
        private ColorSpace bufColorSpace;
        private Bitmap lastSource;
        private int lastBlur = -1;
        private BitmapShader lastBlurredShader;

        BitmapShader resolve(Bitmap src, BitmapShader sharp, int blur) {
            if (blur <= 0 || Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                return sharp;
            }
            if (lastSource == src && lastBlur == blur && lastBlurredShader != null) {
                return lastBlurredShader;
            }
            BitmapShader blurred = renderBlurred(src, blur);
            if (blurred != null) {
                lastSource = src;
                lastBlur = blur;
                lastBlurredShader = blurred;
                return blurred;
            }
            return sharp;
        }

        private BitmapShader renderBlurred(Bitmap src, int blur) {
            try {
                int w = src.getWidth(), h = src.getHeight();
                if (w <= 0 || h <= 0) return null;
                ColorSpace cs = src.getColorSpace();
                if (cs == null) cs = ColorSpace.get(ColorSpace.Named.SRGB);
                if (w != bufWidth || h != bufHeight || !cs.equals(bufColorSpace)) {
                    for (Slot s : slots) releaseSlot(s);
                    bufWidth = w;
                    bufHeight = h;
                    bufColorSpace = cs;
                    slotIndex = 0;
                }
                Slot slot = slots[slotIndex];
                slotIndex = (slotIndex + 1) % slots.length;
                if (slot.buffer == null || slot.buffer.isClosed()
                        || slot.renderer == null || slot.renderer.isClosed()
                        || slot.bitmap == null || slot.shader == null) {
                    releaseSlot(slot);
                    HardwareBuffer hb = HardwareBuffer.create(
                            w, h, HardwareBuffer.RGBA_8888, 1,
                            HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE | HardwareBuffer.USAGE_GPU_COLOR_OUTPUT);
                    HardwareBufferRenderer rnd = new HardwareBufferRenderer(hb);
                    Bitmap wrapped = Bitmap.wrapHardwareBuffer(hb, cs);
                    if (wrapped == null) {
                        rnd.close();
                        hb.close();
                        return null;
                    }
                    BitmapShader sh = new BitmapShader(wrapped, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
                    sh.setFilterMode(BitmapShader.FILTER_MODE_LINEAR);
                    slot.buffer = hb;
                    slot.renderer = rnd;
                    slot.bitmap = wrapped;
                    slot.shader = sh;
                }
                if (blurNode == null) blurNode = new RenderNode("IosShadeLensPreBlur");
                RenderEffect effect = IosShadeBlurEffects.blur(blur);
                blurNode.setRenderEffect(effect);
                blurNode.setPosition(0, 0, w, h);
                RecordingCanvas rec = blurNode.beginRecording(w, h);
                try {
                    rec.drawBitmap(src, 0f, 0f, blurPaint);
                } finally {
                    blurNode.endRecording();
                }
                slot.renderer.setContentRoot(blurNode);
                CountDownLatch latch = new CountDownLatch(1);
                HardwareBufferRenderer.RenderResult[] holder = new HardwareBufferRenderer.RenderResult[1];
                HardwareBufferRenderer.RenderRequest req = slot.renderer.obtainRenderRequest();
                req.setColorSpace(cs);
                req.draw(DIRECT_EXECUTOR, res -> {
                    holder[0] = res;
                    latch.countDown();
                });
                if (!latch.await(25L, TimeUnit.MILLISECONDS)) return null;
                HardwareBufferRenderer.RenderResult result = holder[0];
                if (result == null || result.getStatus() != HardwareBufferRenderer.RenderResult.SUCCESS) {
                    return null;
                }
                SyncFence fence = result.getFence();
                if (fence != null) {
                    try {
                        if (fence.isValid()) fence.await(Duration.ofMillis(20L));
                    } finally {
                        fence.close();
                    }
                }
                return slot.shader;
            } catch (Throwable ignored) {
                return null;
            }
        }

        private static void releaseSlot(Slot slot) {
            slot.shader = null;
            slot.bitmap = null;
            try {
                if (slot.renderer != null && !slot.renderer.isClosed()) slot.renderer.close();
            } catch (Throwable ignored) {}
            slot.renderer = null;
            try {
                if (slot.buffer != null && !slot.buffer.isClosed()) slot.buffer.close();
            } catch (Throwable ignored) {}
            slot.buffer = null;
        }

        void release() {
            for (Slot s : slots) releaseSlot(s);
            if (blurNode != null) {
                blurNode.setRenderEffect(null);
                blurNode.discardDisplayList();
                blurNode = null;
            }
            bufWidth = bufHeight = 0;
            bufColorSpace = null;
            lastSource = null;
            lastBlur = -1;
            lastBlurredShader = null;
        }
    }

    private final View host;
    private final Runnable frameReady;
    private final Paint lensPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final StripBlurCache blurCache = new StripBlurCache();
    private final Runnable refresh = this::capture;
    private RuntimeShader shader;
    private ViewGroup root;
    private Bitmap frame;
    private BitmapShader sharpTexture;
    private BitmapShader boundShader;
    private int sourceTop, sourceCropWidth, sourceCropHeight;
    private float minSampleBottom, maxSampleBottom;
    private boolean running, pending, unavailable;
    private int generation, failures, width, height, sheetWidth, sheetHeight;
    private float offsetY, radius;
    private long requestedAt;

    IosShadeLiquidLens(View host, Runnable frameReady) { this.host = host; this.frameReady = frameReady; }

    boolean hasFrame() { return frame != null && shader != null; }

    void update(ViewGroup window, float offset, float corner, boolean visible) {
        if (window != root) { reset(); root = window; }
        if (window == null) return;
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
                lensPaint.setShader(shader);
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

    private float bindUniformsAndComputeDrawTop() {
        float density = host.getResources().getDisplayMetrics().density;
        float corner = Math.max(0f, Math.min(radius, Math.min(sheetWidth, sheetHeight) * .5f));
        float scaleX = (float) frame.getWidth() / Math.max(1, sourceCropWidth);
        float scaleY = (float) frame.getHeight() / Math.max(1, sourceCropHeight);
        int blur = IosShadeBlurEffects.quantize(IosShadeBackdropBlur.currentRadius(root) * scaleY);
        BitmapShader activeShader = blurCache.resolve(frame, sharpTexture, blur);
        if (activeShader != boundShader) {
            shader.setInputShader("content", activeShader);
            boundShader = activeShader;
        }
        // If the gesture outruns the asynchronous crop, hold the nearest usable patch
        // until the next frame arrives. Clamping each UV alone stretches a single row.
        float sampleBottom = Math.max(minSampleBottom, Math.min(maxSampleBottom, offsetY + sheetHeight));
        shader.setFloatUniform("size", (float) sheetWidth, (float) sheetHeight);
        shader.setFloatUniform("sceneSize", (float) frame.getWidth(), (float) frame.getHeight());
        shader.setFloatUniform("contentScale", scaleX, scaleY);
        shader.setFloatUniform("sampleOffsetY", sampleBottom - sourceTop - sheetHeight);
        shader.setFloatUniform("radius", corner);
        shader.setFloatUniform("density", density);
        float band = Math.min(20f * density, Math.min(sheetWidth, sheetHeight) * 0.425f);
        return Math.max(0f, (float) Math.floor(sheetHeight - corner - 2f * band - 2f));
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
                    sharpTexture = new BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
                    sharpTexture.setFilterMode(BitmapShader.FILTER_MODE_LINEAR);
                    boundShader = null;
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
        if (running && frame != null && sharpTexture != null && shader != null && canvas.isHardwareAccelerated()) {
            try {
                float drawTop = bindUniformsAndComputeDrawTop();
                if (lensPaint.getShader() != shader) lensPaint.setShader(shader);
                canvas.drawRect(0f, drawTop, sheetWidth, sheetHeight, lensPaint);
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
        sharpTexture = null;
        boundShader = null;
        blurCache.release();
        lensPaint.setShader(null);
        shader = null;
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
        sourceCropWidth = sourceCropHeight = 0;
        sharpTexture = null;
        boundShader = null;
        blurCache.release();
        // Retain the compiled RuntimeShader instance across shade open/close cycles so
        // Skia keeps hitting the cached Vulkan pipeline instead of rebuilding it on pull-down.
    }
}
