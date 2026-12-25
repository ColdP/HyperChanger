// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 btm_m
package btm.m.os4.systemuihook

import android.app.KeyguardManager
import android.app.WallpaperManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.ContentObserver
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorSpace
import android.graphics.HardwareBufferRenderer
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.graphics.drawable.BitmapDrawable
import android.hardware.HardwareBuffer
import android.hardware.SyncFence
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.ImageView
import androidx.annotation.RequiresApi
import java.lang.ref.WeakReference
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.time.Duration
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Renders Figma-style Liquid Glass on lockscreen clock TimeView glyphs using the
 * HyperLight-1.2.6 direct-shader architecture:
 * - Direct Paint.setShader(RuntimeShader) + Canvas.drawPath(viewPath, paint): shades only
 *   pixels inside the vector glyph silhouette with zero RenderNode/RenderEffect overhead.
 * - Single process-wide full-display backdrop capture in SystemUI (shared by Hour/Minute/Colon),
 *   plus per-wallpaper-view shared cache in AOD Editor and ThemeManager previews.
 * - 3-slot HardwareBufferRenderer pre-blur ring (API 34+) so frosted transparency blurs once
 *   per capture/radius change instead of every frame.
 * - Fast synchronous translation-decoupled SDF with reusable scratch buffers.
 */
internal object LockscreenClockLiquidGlassRenderer {
    private const val MAX_SDF_TEXELS = 20f
    private const val SDF_PAD_TEXELS = 12
    private const val EDITOR_CAPTURE_INTERVAL_MS = 66L
    private const val EDITOR_LIVE_REFRESH_MS = 100L
    private const val SYSTEMUI_SETTLE_INTERVAL_MS = 200L
    private const val SYSTEMUI_LIVE_INTERVAL_MS = 250L
    private const val SYSTEMUI_SETTLE_CAPTURES = 2
    private const val SYSTEMUI_WALLPAPER_CHANGE_SETTLE_CAPTURES = 3
    private const val WALLPAPER_ID_CHECK_INTERVAL_MS = 500L
    private const val ACTION_MIUI_WALLPAPER_CHANGE = "miui.intent.action.WALLPAPER_CHANGE"
    private const val ACTION_MIWALLPAPER_CHANGED = "com.miui.miwallpaper.WALLPAPER_CHANGED"
    private const val RETRY_BASE_MS = 80L
    private const val EDITOR_LOOKUP_RETRY_MS = 120L
    private const val LIVE_WP_CACHE_MS = 2000L
    private const val DISPLAY_CAPTURE_SCALE = 0.5f
    private const val MIN_DISPERSION_REFRACTION = 0.01f
    private const val SYSTEMUI_PACKAGE = "com.android.systemui"
    private const val MAX_CAPTURE_FAILURES = 6
    private const val MAX_BLANK_RETRIES = 10

    private val DIRECT_EXECUTOR = Executor { it.run() }

    private val HYPERLIGHT_EXCLUDE_LAYERS = arrayOf(
        "NotificationShade#",
        "StatusBar#",
        "NavigationBar0#",
        "ShellDropTarget#",
        "MiuiShellDropTarget#",
        "NotificationModalWindowManager#",
        "gxzw_anim#",
        "gxzw_touch#",
        "StatusBar1#",
        "DynamicIslandWindow#",
        "VolumePanelDialogController#",
        "SecondaryHomeHandle0#",
    )

    private val PREVIEW_WALLPAPER_IDS = setOf(
        "lock_screen_card_wp_img",
        "lock_screen_preview_bg_img",
        "wallpaperview",
        "wallpaper_pager",
        "converse_mode_image",
        "converse_mode_image1",
    )

    private const val LIQUID_GLASS_AGSL = """
        uniform shader backdrop;
        uniform shader sdfTex;
        uniform float2 sdfOrigin;
        uniform float2 sdfSize;
        uniform float2 sdfTexSize;
        uniform float2 backdropOrigin;
        uniform float2 backdropScale;
        uniform float2 backdropSize;
        uniform float maxSdfDist;
        uniform float density;
        uniform float transparency;
        uniform float refraction;
        uniform float highlight;
        uniform half4 tintColor;
        uniform float fontAlpha;
        uniform float hasBackdrop;

        half4 sampleBackdrop(float2 viewPos) {
            float2 uv = (viewPos - backdropOrigin) * backdropScale;
            uv = clamp(uv, float2(0.5), max(backdropSize - 0.5, float2(0.5)));
            return backdrop.eval(uv);
        }

        half4 main(float2 coord) {
            float2 localUv = (coord - sdfOrigin) / max(sdfSize, float2(1.0));
            if (localUv.x < 0.0 || localUv.x > 1.0 || localUv.y < 0.0 || localUv.y > 1.0) {
                return half4(0.0);
            }
            float2 sdfCoord = clamp(localUv * sdfTexSize, float2(0.5), max(sdfTexSize - 0.5, float2(0.5)));
            half4 sdfSample = sdfTex.eval(sdfCoord);
            float signedDist = (float(sdfSample.r) - 0.5) * 2.0 * maxSdfDist;

            float2 n = float2(sdfSample.g, sdfSample.b) * 2.0 - 1.0;
            float nLen = length(n);
            n = nLen > 0.001 ? n / nLen : float2(0.0, -1.0);

            float insideDist = max(-signedDist, 0.0);
            float bevelWidth = clamp(10.0 * density, 14.0, max(14.0, min(sdfSize.x, sdfSize.y) * 0.16));
            float edgeT = clamp(1.0 - insideDist / bevelWidth, 0.0, 1.0);

            // Restrained bevel-confined lens refraction (0.0 = flat clear glass, 1.0 = max ~15dp).
            float refractNorm = clamp(refraction * 0.25, 0.0, 1.0);
            float lensCurve = edgeT * edgeT * edgeT;
            float dispMag = min(refractNorm * 15.0 * density, bevelWidth * 1.45) * lensCurve;
            float2 shift = n * dispMag;

            // Clean crystal body veil matching Figma Fill #FFFFFF ~34% / Frost 0 baseline.
            float tClamped = clamp(transparency, 0.0, 1.0);
            float bodyVeil = mix(0.14, 0.56, tClamped);

            // Strong directional specular highlight (-64 deg top-left key + ~35% opposite bounce).
            float2 keyLight = float2(-0.438371, -0.898794);
            float2 oppLight = float2(0.438371, 0.898794);
            float kDot = max(dot(n, keyLight), 0.0);
            float oDot = max(dot(n, oppLight), 0.0);
            float dirSpec = pow(kDot, 3.2) + 0.35 * pow(oDot, 3.8);
            float rimSharp = 1.0 - smoothstep(0.0, 1.45 * density, insideDist);
            float rimTight = 1.0 - smoothstep(0.0, 3.2 * density, insideDist);
            float hiScale = clamp(highlight, 0.0, 2.5);
            float spec = (rimSharp * (0.03 + 0.82 * dirSpec) + rimTight * 0.16 * pow(kDot, 4.5)) * hiScale;
            float innerShadow = (1.0 - smoothstep(0.0, 2.8 * density, insideDist)) * pow(oDot, 2.2) * 0.07;

            if (hasBackdrop > 0.5) {
                half3 glassRgb;
                if (refractNorm > 0.005 && edgeT > 0.08) {
                    float2 uvG = coord - shift;
                    // Keep RGB dispersion strictly inside the outermost refraction bevel.
                    float dispMask = pow(edgeT, 3.5);
                    float2 chroma = n * (min(dispMag, 10.0 * density) * 0.16 * dispMask);
                    half4 sR = sampleBackdrop(uvG - chroma);
                    half4 sG = sampleBackdrop(uvG);
                    half4 sB = sampleBackdrop(uvG + chroma);
                    glassRgb = half3(sR.r, sG.g, sB.b);
                } else {
                    glassRgb = sampleBackdrop(coord).rgb;
                }
                half luma = dot(glassRgb, half3(0.2126, 0.7152, 0.0722));
                glassRgb = clamp(mix(half3(luma), glassRgb, half(1.03)), half(0.0), half(1.0));

                half3 tintMix = tintColor.a > half(0.01) ? tintColor.rgb : half3(1.0);
                float tintAmt = float(tintColor.a) * mix(0.16, 0.52, tClamped);
                glassRgb = mix(glassRgb, half3(1.0), half(bodyVeil));
                glassRgb = mix(glassRgb, tintMix, half(tintAmt));
                glassRgb = glassRgb * half(1.0 - innerShadow) + half3(half(spec));
                glassRgb = clamp(glassRgb, half(0.0), half(1.0));

                half outA = half(clamp(fontAlpha, 0.0, 1.0));
                return half4(glassRgb * outA, outA);
            } else {
                // Translucent crystal placeholder while the first live backdrop arrives (never opaque gray).
                float fillA = mix(0.18, 0.44, tClamped);
                half3 baseRgb = tintColor.a > half(0.01)
                    ? mix(half3(1.0), tintColor.rgb, tintColor.a * half(0.5))
                    : half3(1.0);
                float fa = clamp(fontAlpha, 0.0, 1.0);
                half outA = half(clamp((fillA + spec * 0.85) * fa, 0.0, 1.0));
                half3 premul = baseRgb * half(fillA * fa) + half3(half(spec * 0.85 * fa));
                return half4(clamp(premul, half3(0.0), half3(outA)), outA);
            }
        }
    """

    @Volatile
    var enabled: Boolean = false
        private set

    @Volatile
    var refractionProgress: Int = LOCKSCREEN_CLOCK_GLASS_REFRACTION_DEFAULT
        private set

    @Volatile
    var highlightProgress: Int = LOCKSCREEN_CLOCK_GLASS_HIGHLIGHT_DEFAULT
        private set

    @Volatile
    var syncSettingsCallback: ((Context) -> Unit)? = null

    private val mainHandler = Handler(Looper.getMainLooper())
    private val viewStates = Collections.synchronizedMap(WeakHashMap<View, LiquidViewState>())
    private val editorCaches = Collections.synchronizedMap(WeakHashMap<View, EditorBackdropCache>())
    private val nativeCleared = Collections.synchronizedMap(WeakHashMap<View, Boolean>())
    private val timeViewFieldCache = Collections.synchronizedMap(WeakHashMap<Class<*>, TimeViewLiquidFields>())

    private val sharedDisplay = SharedDisplayBackdrop()
    private val mainSdfScratch = SdfScratchBuffers()

    private val captureWorker = ThreadPoolExecutor(
        1,
        1,
        0L,
        TimeUnit.MILLISECONDS,
        ArrayBlockingQueue(1),
        { r -> Thread(r, "hc-clock-lg-backdrop").apply { isDaemon = true } },
        { task, executor ->
            val discarded = executor.queue.poll()
            if (discarded is CaptureTask) discarded.discard()
            if (!executor.isShutdown) executor.execute(task)
            else if (task is CaptureTask) task.discard()
        },
    )

    private var cachedKeyguardManager: KeyguardManager? = null
    private var cachedPowerManager: PowerManager? = null
    private var cachedLiveWpActive = false
    private var cachedLiveWpCheckedMs = 0L
    @Volatile
    private var displayObserversRegistered = false
    private var wallpaperIdsInitialized = false
    private var lastLockWallpaperId = Int.MIN_VALUE
    private var lastSystemWallpaperId = Int.MIN_VALUE
    private var lastWallpaperIdCheckMs = 0L

    private var viewMethodsResolved = false
    private var chooseBackgroundBlurContainerMethod: Method? = null
    private var setMiViewMaterialTypeMethod: Method? = null
    private var setMiViewBlurModeMethod: Method? = null
    private var setMiGlassMethod: Method? = null
    private var setMiGlassBlurRadiusMethod: Method? = null
    private var setMiCustomSurfaceColorTypeMethod: Method? = null

    private var fallbackBitmap: Bitmap? = null
    private var fallbackShader: BitmapShader? = null
    private val swFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val swRimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }

    /**
     * 3-slot HardwareBufferRenderer pre-blur ring modeled after HyperLight-1.2.6 ei.java.
     * Sharp frames return the direct BitmapShader; frosted frames blur once per (bitmap, radius)
     * change into a reusable HardwareBuffer.
     */
    private class BackdropBlurCache {
        private class Slot {
            var buffer: HardwareBuffer? = null
            var renderer: HardwareBufferRenderer? = null
            var bitmap: Bitmap? = null
            var shader: BitmapShader? = null
        }

        private val slots = Array(3) { Slot() }
        private var slotIdx = 0
        private var bufW = 0
        private var bufH = 0
        private var bufCs: ColorSpace? = null
        private var blurNode: RenderNode? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            RenderNode("ClockGlassBackdropBlur")
        } else {
            null
        }
        private val blurPaint = Paint(Paint.FILTER_BITMAP_FLAG)
        private var cachedBlurEffect: RenderEffect? = null
        private var cachedBlurEffectHalfPx = Int.MIN_VALUE

        private var sharpSrcBmp: Bitmap? = null
        private var sharpShader: BitmapShader? = null

        private var lastBlurSrcBmp: Bitmap? = null
        private var lastBlurHalfPx = Int.MIN_VALUE
        private var lastBlurShader: BitmapShader? = null

        fun getShader(src: Bitmap, blurPx: Float): BitmapShader {
            val sharp = getOrCreateSharpShader(src)
            val halfPx = (blurPx * 2f).roundToInt()
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE || halfPx < 1) {
                return sharp
            }
            val cachedBlur = lastBlurShader
            if (lastBlurSrcBmp === src && lastBlurHalfPx == halfPx && cachedBlur != null) {
                return cachedBlur
            }
            val blurred = renderBlurredApi34(src, halfPx * 0.5f)
            if (blurred != null) {
                lastBlurSrcBmp = src
                lastBlurHalfPx = halfPx
                lastBlurShader = blurred
                return blurred
            }
            return sharp
        }

        private fun getOrCreateSharpShader(src: Bitmap): BitmapShader {
            val cachedSharp = sharpShader
            if (sharpSrcBmp === src && cachedSharp != null) return cachedSharp
            val sh = BitmapShader(src, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    filterMode = BitmapShader.FILTER_MODE_LINEAR
                }
            }
            sharpSrcBmp = src
            sharpShader = sh
            return sh
        }

        @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
        private fun renderBlurredApi34(src: Bitmap, radius: Float): BitmapShader? = runCatching {
            val w = src.width
            val h = src.height
            if (w <= 0 || h <= 0) return null
            val cs = src.colorSpace ?: ColorSpace.get(ColorSpace.Named.SRGB)
            if (w != bufW || h != bufH || cs != bufCs) {
                for (s in slots) releaseSlot(s)
                bufW = w
                bufH = h
                bufCs = cs
                slotIdx = 0
            }
            val slot = slots[slotIdx]
            slotIdx = (slotIdx + 1) % slots.size
            val hb = slot.buffer
            val rnd = slot.renderer
            if (hb == null || hb.isClosed || rnd == null || rnd.isClosed || slot.bitmap == null || slot.shader == null) {
                releaseSlot(slot)
                val newHb = HardwareBuffer.create(
                    w,
                    h,
                    HardwareBuffer.RGBA_8888,
                    1,
                    HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE or HardwareBuffer.USAGE_GPU_COLOR_OUTPUT,
                )
                val newRnd = HardwareBufferRenderer(newHb)
                val wrapped = Bitmap.wrapHardwareBuffer(newHb, cs) ?: run {
                    newRnd.close()
                    newHb.close()
                    return null
                }
                val sh = BitmapShader(wrapped, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
                    filterMode = BitmapShader.FILTER_MODE_LINEAR
                }
                slot.buffer = newHb
                slot.renderer = newRnd
                slot.bitmap = wrapped
                slot.shader = sh
            }

            val node = blurNode ?: return null
            val halfPx = (radius * 2f).roundToInt()
            val effect = if (cachedBlurEffect != null && cachedBlurEffectHalfPx == halfPx) {
                cachedBlurEffect
            } else {
                RenderEffect.createBlurEffect(radius, radius, Shader.TileMode.CLAMP).also {
                    cachedBlurEffect = it
                    cachedBlurEffectHalfPx = halfPx
                }
            }
            node.setRenderEffect(effect)
            node.setPosition(0, 0, w, h)
            val rec = node.beginRecording(w, h)
            try {
                rec.drawBitmap(src, 0f, 0f, blurPaint)
            } finally {
                node.endRecording()
            }

            val renderer = slot.renderer ?: return null
            renderer.setContentRoot(node)
            val latch = CountDownLatch(1)
            val holder = arrayOfNulls<HardwareBufferRenderer.RenderResult>(1)
            val req = renderer.obtainRenderRequest()
            req.setColorSpace(cs)
            req.draw(DIRECT_EXECUTOR) { res ->
                holder[0] = res
                latch.countDown()
            }
            if (!latch.await(60L, TimeUnit.MILLISECONDS)) return null
            val result = holder[0] ?: return null
            if (result.status != HardwareBufferRenderer.RenderResult.SUCCESS) return null
            val fence: SyncFence? = result.fence
            if (fence != null) {
                try {
                    if (fence.isValid) {
                        fence.await(Duration.ofMillis(40L))
                    }
                } finally {
                    fence.close()
                }
            }
            slot.shader
        }.getOrNull()

        private fun releaseSlot(slot: Slot) {
            slot.shader = null
            slot.bitmap = null
            runCatching {
                val r = slot.renderer
                if (r != null && !r.isClosed) r.close()
            }
            slot.renderer = null
            runCatching {
                val b = slot.buffer
                if (b != null && !b.isClosed) b.close()
            }
            slot.buffer = null
        }

        fun release() {
            for (s in slots) releaseSlot(s)
            bufW = 0
            bufH = 0
            bufCs = null
            sharpSrcBmp = null
            sharpShader = null
            lastBlurSrcBmp = null
            lastBlurHalfPx = Int.MIN_VALUE
            lastBlurShader = null
            cachedBlurEffect = null
            cachedBlurEffectHalfPx = Int.MIN_VALUE
        }
    }

    private class SharedDisplayBackdrop {
        var bitmap: Bitmap? = null
        var isFallbackWallpaper: Boolean = false
        var scaleX: Float = 1f
        var scaleY: Float = 1f
        var lastCaptureMs: Long = 0L
        var capturePending: Boolean = false
        var captureGen: Int = 0
        var captureFailures: Int = 0
        var settleRemaining: Int = SYSTEMUI_SETTLE_CAPTURES
        val blurCache = BackdropBlurCache()
        val attachedViews = Collections.synchronizedMap(WeakHashMap<View, Boolean>())
        var refreshScheduled: Boolean = false
        var refreshRunnable: Runnable? = null
    }

    private class EditorBackdropCache {
        var bitmap: Bitmap? = null
        var screenX: Int = 0
        var screenY: Int = 0
        var scaleX: Float = 1f
        var scaleY: Float = 1f
        var lastWidth: Int = 0
        var lastHeight: Int = 0
        var lastScreenW: Int = 0
        var lastScreenH: Int = 0
        var lastDrawableIdentity: Int = 0
        var lastCaptureMs: Long = 0L
        var blankRetries: Int = 0
        val blurCache = BackdropBlurCache()
        val locBuffer = IntArray(2)
    }

    private class SdfScratchBuffers {
        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.WHITE
        }
        val transform = Matrix()
        var pixels = IntArray(0)
        var distOut = FloatArray(0)
        var distIn = FloatArray(0)
        var signedDist = FloatArray(0)
        var smoothH = FloatArray(0)
        var smoothDist = FloatArray(0)
        var outPixels = IntArray(0)
        var edtF = FloatArray(0)
        var edtD = FloatArray(0)
        var edtV = IntArray(0)
        var edtZ = FloatArray(0)

        fun ensureCapacity(total: Int, maxDim: Int) {
            if (pixels.size < total) {
                pixels = IntArray(total)
                distOut = FloatArray(total)
                distIn = FloatArray(total)
                signedDist = FloatArray(total)
                smoothH = FloatArray(total)
                smoothDist = FloatArray(total)
                outPixels = IntArray(total)
            }
            if (edtF.size < maxDim) {
                edtF = FloatArray(maxDim)
                edtD = FloatArray(maxDim)
                edtV = IntArray(maxDim)
                edtZ = FloatArray(maxDim + 1)
            }
        }
    }

    private class CaptureTask(
        private val action: Callable<Bitmap?>,
        private val onDone: (Bitmap?) -> Unit,
    ) : Runnable {
        override fun run() {
            val bmp = runCatching { action.call() }.getOrNull()
            mainHandler.post { onDone(bmp) }
        }

        fun discard() {
            mainHandler.post { onDone(null) }
        }
    }

    private class TimeViewLiquidFields(
        val glassEnabledGetter: Method?,
        val glassEnabledField: Field?,
        val glassDataGetter: Method?,
        val glassDataField: Field?,
        val textGetter: Method?,
        val textField: Field?,
        val textPath: Field?,
        val colonPath: Field?,
        val minuteOnlyPath: Field?,
        val drawTextXGetter: Method?,
        val drawTextXField: Field?,
        val drawTextYGetter: Method?,
        val drawTextYField: Field?,
        val fontAlphaGetter: Method?,
        val fontAlphaField: Field?,
        val colonAlpha: Field?,
        val colonSplitIndex: Field?,
        val colonAdvanceWidth: Field?,
    )

    private class SdfCache {
        var sig: Long = 0L
        var bitmap: Bitmap? = null
        var shader: BitmapShader? = null
        var originX: Float = 0f
        var originY: Float = 0f
        var worldW: Float = 0f
        var worldH: Float = 0f
        var texW: Int = 0
        var texH: Int = 0
        var maxDistWorld: Float = 1f
    }

    private class LiquidPassState {
        val sdf = SdfCache()
        var shader: RuntimeShader? = null
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    }

    private class LiquidViewState {
        val primary = LiquidPassState()
        val colon = LiquidPassState()
        var lastLookupMs: Long = 0L
        val tempPath = Path()
        val tempBounds = RectF()
        val locBuffer = IntArray(2)
        val wpLocBuffer = IntArray(2)
        var editorWallpaperRef: WeakReference<View>? = null
        var fallbackBmp: Bitmap? = null
        var fallbackScaleX: Float = 1f
        var fallbackScaleY: Float = 1f
        val fallbackBlurCache = BackdropBlurCache()
        var viewRef: WeakReference<View>? = null
        var attachListenerRegistered: Boolean = false
        var refreshScheduled: Boolean = false
        var refreshRunnable: Runnable? = null
    }

    fun ensureSynced(context: Context?) {
        if (context == null) return
        runCatching { syncSettingsCallback?.invoke(context) }
    }

    fun invalidateDisplayBackdrop(wallpaperChanged: Boolean = true) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { invalidateDisplayBackdrop(wallpaperChanged) }
            return
        }
        cachedLiveWpCheckedMs = 0L
        sharedDisplay.captureFailures = 0
        sharedDisplay.lastCaptureMs = 0L
        if (wallpaperChanged) {
            sharedDisplay.captureGen++
            sharedDisplay.capturePending = false
            sharedDisplay.bitmap = null
            sharedDisplay.isFallbackWallpaper = true
            sharedDisplay.settleRemaining = SYSTEMUI_WALLPAPER_CHANGE_SETTLE_CAPTURES
            cancelSharedRefresh()
            val views = synchronized(sharedDisplay.attachedViews) {
                sharedDisplay.attachedViews.keys.toList()
            }
            for (v in views) {
                if (v.isAttachedToWindow) {
                    v.invalidate()
                }
            }
            scheduleSharedRefresh(350L)
        } else {
            sharedDisplay.settleRemaining = max(sharedDisplay.settleRemaining, 1)
            scheduleSharedRefresh(120L)
        }
    }

    private fun checkWallpaperIdChanged(context: Context, now: Long, force: Boolean = false): Boolean {
        if (!force && lastWallpaperIdCheckMs != 0L && now - lastWallpaperIdCheckMs < WALLPAPER_ID_CHECK_INTERVAL_MS) {
            return false
        }
        lastWallpaperIdCheckMs = now
        val appCtx = context.applicationContext ?: context
        val ids = runCatching {
            val wm = WallpaperManager.getInstance(appCtx)
            wm.getWallpaperId(WallpaperManager.FLAG_LOCK) to wm.getWallpaperId(WallpaperManager.FLAG_SYSTEM)
        }.getOrNull() ?: return false
        val (lockId, sysId) = ids
        if (!wallpaperIdsInitialized) {
            wallpaperIdsInitialized = true
            lastLockWallpaperId = lockId
            lastSystemWallpaperId = sysId
            return false
        }
        val changed = lockId != lastLockWallpaperId || sysId != lastSystemWallpaperId
        if (changed) {
            lastLockWallpaperId = lockId
            lastSystemWallpaperId = sysId
        }
        return changed
    }

    private fun ensureDisplayChangeObservers(context: Context) {
        if (displayObserversRegistered) return
        val appCtx = context.applicationContext ?: context
        if (appCtx.packageName != SYSTEMUI_PACKAGE) return
        synchronized(this) {
            if (displayObserversRegistered) return
            displayObserversRegistered = true
        }
        checkWallpaperIdChanged(appCtx, SystemClock.uptimeMillis(), force = true)
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                val action = intent?.action ?: return
                when (action) {
                    Intent.ACTION_WALLPAPER_CHANGED,
                    ACTION_MIUI_WALLPAPER_CHANGE,
                    ACTION_MIWALLPAPER_CHANGED,
                    -> {
                        checkWallpaperIdChanged(appCtx, SystemClock.uptimeMillis(), force = true)
                        invalidateDisplayBackdrop(wallpaperChanged = true)
                    }
                    Intent.ACTION_SCREEN_ON -> {
                        val idChanged = checkWallpaperIdChanged(appCtx, SystemClock.uptimeMillis(), force = true)
                        invalidateDisplayBackdrop(wallpaperChanged = idChanged)
                    }
                }
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_WALLPAPER_CHANGED)
            addAction(ACTION_MIUI_WALLPAPER_CHANGE)
            addAction(ACTION_MIWALLPAPER_CHANGED)
            addAction(Intent.ACTION_SCREEN_ON)
        }
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                appCtx.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
            } else {
                appCtx.registerReceiver(receiver, filter)
            }
        }
        runCatching {
            val uri = Settings.Secure.getUriFor("constant_template_editor_info") ?: return@runCatching
            appCtx.contentResolver.registerContentObserver(
                uri,
                false,
                object : ContentObserver(mainHandler) {
                    override fun onChange(selfChange: Boolean) {
                        invalidateDisplayBackdrop(wallpaperChanged = true)
                    }
                },
            )
        }
    }

    private fun findDrawableIdentity(root: View): Int {
        if (root is ImageView) {
            val d = root.drawable
            if (d != null) return System.identityHashCode(d)
        }
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) {
                val child = root.getChildAt(i) ?: continue
                if (child.visibility != View.VISIBLE) continue
                val id = findDrawableIdentity(child)
                if (id != 0) return id
            }
        }
        return 0
    }

    fun onViewDetached(view: View) {
        sharedDisplay.attachedViews.remove(view)
        val state = synchronized(viewStates) { viewStates[view] } ?: return
        cancelViewRefresh(state)
        synchronized(nativeCleared) { nativeCleared.remove(view) }
    }

    fun updateConfig(enabled: Boolean, refraction: Int, highlight: Int) {
        val wasEnabled = this.enabled
        val changed = wasEnabled != enabled ||
            this.refractionProgress != refraction ||
            this.highlightProgress != highlight
        this.enabled = enabled
        this.refractionProgress = refraction.coerceIn(
            LOCKSCREEN_CLOCK_GLASS_REFRACTION_MIN,
            LOCKSCREEN_CLOCK_GLASS_REFRACTION_MAX,
        )
        this.highlightProgress = highlight.coerceIn(0, 100)
        if (!changed) return

        if (!enabled && wasEnabled) {
            cancelSharedRefresh()
            sharedDisplay.captureGen++
            sharedDisplay.capturePending = false
            val states = synchronized(viewStates) { viewStates.values.toList() }
            for (state in states) {
                cancelViewRefresh(state)
            }
            val cleared = synchronized(nativeCleared) {
                val list = nativeCleared.keys.toList()
                nativeCleared.clear()
                list
            }
            for (view in cleared) {
                runCatching { restoreNativeGlass(view) }
                runCatching { view.invalidate() }
            }
            val tracked = synchronized(viewStates) { viewStates.keys.toList() }
            for (view in tracked) {
                runCatching { view.invalidate() }
            }
            return
        }

        if (enabled) {
            val tracked = synchronized(viewStates) { viewStates.keys.toList() }
            for (view in tracked) {
                runCatching { view.invalidate() }
            }
        }
    }

    fun isActiveForView(view: View, isGlass: Boolean): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && enabled && isGlass

    fun isActiveForTimeView(view: View): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || !enabled) return false
        return isGlassEnabledOnTimeView(view)
    }

    fun ensureNativeGlassCleared(view: View) {
        synchronized(nativeCleared) {
            if (nativeCleared[view] == true) return
        }
        resolveViewMethods()
        runCatching {
            chooseBackgroundBlurContainerMethod?.invoke(view, null as View?)
            setMiGlassMethod?.invoke(view, null as FloatArray?)
            setMiViewMaterialTypeMethod?.invoke(view, 0)
            setMiViewBlurModeMethod?.invoke(view, 0)
            setMiGlassBlurRadiusMethod?.invoke(view, 0, 0)
            setMiCustomSurfaceColorTypeMethod?.invoke(view, 0)
            synchronized(nativeCleared) { nativeCleared[view] = true }
        }
    }

    fun markNativeGlassDirty(view: View) {
        synchronized(nativeCleared) { nativeCleared.remove(view) }
    }

    private fun restoreNativeGlass(view: View) {
        val fields = resolveTimeViewFields(view.javaClass) ?: return
        val isGlass = readGlassEnabled(view, fields)
        if (!isGlass) return
        val data = readGlassData(view, fields) ?: return
        resolveViewMethods()
        runCatching {
            setMiViewMaterialTypeMethod?.invoke(view, 1)
            setMiGlassMethod?.invoke(view, data)
            setMiViewBlurModeMethod?.invoke(view, 3)
            setMiCustomSurfaceColorTypeMethod?.invoke(view, 16)
        }
    }

    private fun isGlassEnabledOnTimeView(view: View): Boolean {
        val fields = resolveTimeViewFields(view.javaClass) ?: return false
        return readGlassEnabled(view, fields)
    }

    private fun readGlassEnabled(view: View, fields: TimeViewLiquidFields): Boolean {
        val viaMethod = fields.glassEnabledGetter?.let {
            runCatching { it.invoke(view) as? Boolean }.getOrNull()
        }
        if (viaMethod != null) return viaMethod
        return runCatching { fields.glassEnabledField?.getBoolean(view) == true }.getOrDefault(false)
    }

    private fun readGlassData(view: View, fields: TimeViewLiquidFields): FloatArray? {
        val viaMethod = fields.glassDataGetter?.let {
            runCatching { it.invoke(view) as? FloatArray }.getOrNull()
        }
        if (viaMethod != null) return viaMethod
        return runCatching { fields.glassDataField?.get(view) as? FloatArray }.getOrNull()
    }

    private fun readFloat(view: View, getter: Method?, field: Field?, default: Float): Float {
        val viaMethod = getter?.let {
            runCatching { (it.invoke(view) as? Number)?.toFloat() }.getOrNull()
        }
        if (viaMethod != null) return viaMethod
        return runCatching { field?.getFloat(view) ?: default }.getOrDefault(default)
    }

    private fun readTimeViewText(view: View, fields: TimeViewLiquidFields): String {
        val viaMethod = fields.textGetter?.let {
            runCatching { it.invoke(view) as? String }.getOrNull()
        }
        if (viaMethod != null) return viaMethod
        return runCatching { fields.textField?.get(view) as? String }.getOrNull().orEmpty()
    }

    private fun resolveActiveTextPath(view: View, fields: TimeViewLiquidFields): Path? {
        val primary = runCatching { fields.textPath?.get(view) as? Path }.getOrNull()
        if (primary != null && !primary.isEmpty) return primary
        if (!readGlassEnabled(view, fields)) return primary
        var cur: Class<*>? = view.javaClass
        while (cur != null && cur != View::class.java) {
            for (f in cur.declaredFields) {
                if (f.type != Path::class.java) continue
                if (f === fields.colonPath || f === fields.minuteOnlyPath) continue
                val candidate = runCatching {
                    f.isAccessible = true
                    f.get(view) as? Path
                }.getOrNull()
                if (candidate != null && !candidate.isEmpty) return candidate
            }
            cur = cur.superclass
        }
        return primary
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    fun drawFromOemTimeView(view: View, canvas: Canvas) {
        if (!enabled) return
        val fields = resolveTimeViewFields(view.javaClass) ?: return
        val textPath = resolveActiveTextPath(view, fields) ?: return
        val colonPath = runCatching { fields.colonPath?.get(view) as? Path }.getOrNull()
        val minuteOnlyPath = runCatching { fields.minuteOnlyPath?.get(view) as? Path }.getOrNull()
        val drawTextX = readFloat(view, fields.drawTextXGetter, fields.drawTextXField, 0f)
        val drawTextY = readFloat(view, fields.drawTextYGetter, fields.drawTextYField, 0f)
        val fontAlpha = readFloat(view, fields.fontAlphaGetter, fields.fontAlphaField, 1f)
        val splitIndex = runCatching { fields.colonSplitIndex?.getInt(view) ?: 0 }.getOrDefault(0)
        val colonAlpha = runCatching { fields.colonAlpha?.getFloat(view) ?: 1f }.getOrDefault(1f)
        val colonAdvanceWidth = runCatching { fields.colonAdvanceWidth?.getFloat(view) ?: 0f }.getOrDefault(0f)
        val glassData = readGlassData(view, fields)
        val textKey = readTimeViewText(view, fields) + LockscreenClockTiltRenderer.tiltKeySuffix(view)
        val splitActive = splitIndex > 0 && colonAlpha < 1f && colonPath != null && minuteOnlyPath != null
        drawFromCustomDraw(
            view = view,
            canvas = canvas,
            drawTextX = drawTextX,
            drawTextY = drawTextY,
            fontAlpha = fontAlpha,
            splitActive = splitActive,
            colonAlpha = colonAlpha,
            colonAdvanceWidth = colonAdvanceWidth,
            textPath = textPath,
            colonPath = colonPath ?: textPath,
            minuteOnlyPath = minuteOnlyPath ?: textPath,
            glassData = glassData,
            textKey = textKey,
        )
    }

    fun drawFromCustomDraw(
        view: View,
        canvas: Canvas,
        drawTextX: Float,
        drawTextY: Float,
        fontAlpha: Float,
        splitActive: Boolean,
        colonAlpha: Float,
        colonAdvanceWidth: Float,
        textPath: Path,
        colonPath: Path,
        minuteOnlyPath: Path,
        glassData: FloatArray?,
        textKey: String = "",
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || !enabled) return
        if (fontAlpha <= 0.001f) return
        ensureNativeGlassCleared(view)

        val state = synchronized(viewStates) {
            viewStates.getOrPut(view) { LiquidViewState() }
        }
        ensureAttachListener(view, state)

        val backdrop = resolveBackdrop(view, state)

        val transparency = if (glassData != null && glassData.size > 17) {
            ((1.5f - glassData[17]) / 1.1f).coerceIn(0f, 1f)
        } else {
            0.15f
        }
        val tintR = if (glassData != null && glassData.size > 14) glassData[11] else 1f
        val tintG = if (glassData != null && glassData.size > 14) glassData[12] else 1f
        val tintB = if (glassData != null && glassData.size > 14) glassData[13] else 1f
        val tintA = if (glassData != null && glassData.size > 14) glassData[14] else 0f
        val refraction = clockGlassRefractionToIor(refractionProgress)
        val highlight = highlightProgress.coerceIn(0, 100) / 50f

        if (!splitActive || colonAlpha >= 0.99f) {
            renderPass(
                view = view,
                canvas = canvas,
                state = state,
                pass = state.primary,
                backdrop = backdrop,
                glyphPath = textPath,
                offsetX = drawTextX,
                offsetY = drawTextY,
                alpha = fontAlpha,
                transparency = transparency,
                refraction = refraction,
                highlight = highlight,
                tintR = tintR,
                tintG = tintG,
                tintB = tintB,
                tintA = tintA,
                textKey = textKey,
            )
        } else {
            if (colonAlpha > 0.001f) {
                renderPass(
                    view = view,
                    canvas = canvas,
                    state = state,
                    pass = state.colon,
                    backdrop = backdrop,
                    glyphPath = colonPath,
                    offsetX = drawTextX,
                    offsetY = drawTextY,
                    alpha = fontAlpha * colonAlpha,
                    transparency = transparency,
                    refraction = refraction,
                    highlight = highlight,
                    tintR = tintR,
                    tintG = tintG,
                    tintB = tintB,
                    tintA = tintA,
                    textKey = "$textKey:c",
                )
            }
            renderPass(
                view = view,
                canvas = canvas,
                state = state,
                pass = state.primary,
                backdrop = backdrop,
                glyphPath = minuteOnlyPath,
                offsetX = drawTextX + colonAdvanceWidth,
                offsetY = drawTextY,
                alpha = fontAlpha,
                transparency = transparency,
                refraction = refraction,
                highlight = highlight,
                tintR = tintR,
                tintG = tintG,
                tintB = tintB,
                tintA = tintA,
                textKey = "$textKey:m",
            )
        }
    }

    private class ResolvedBackdrop(
        val bitmap: Bitmap?,
        val screenX: Int,
        val screenY: Int,
        val scaleX: Float,
        val scaleY: Float,
        val blurCache: BackdropBlurCache?,
    )

    private fun resolveBackdrop(view: View, state: LiquidViewState): ResolvedBackdrop {
        val now = SystemClock.uptimeMillis()
        // ALWAYS check editor/ThemeManager wallpaper FIRST — the AOD editor runs inside
        // com.android.systemui while KeyguardManager.isKeyguardLocked is false!
        val editorWp = findEditorWallpaperView(view, state, now)
        if (editorWp != null) {
            sharedDisplay.attachedViews.remove(view)
            val cache = synchronized(editorCaches) {
                editorCaches.getOrPut(editorWp) { EditorBackdropCache() }
            }
            captureEditorWallpaper(view, editorWp, cache, now)
            return ResolvedBackdrop(
                bitmap = cache.bitmap,
                screenX = cache.screenX,
                screenY = cache.screenY,
                scaleX = cache.scaleX,
                scaleY = cache.scaleY,
                blurCache = cache.blurCache,
            )
        }

        if (view.context.packageName == SYSTEMUI_PACKAGE) {
            sharedDisplay.attachedViews[view] = true
            ensureSharedSystemUiBackdrop(view, state, now)
            return ResolvedBackdrop(
                bitmap = sharedDisplay.bitmap,
                screenX = 0,
                screenY = 0,
                scaleX = sharedDisplay.scaleX,
                scaleY = sharedDisplay.scaleY,
                blurCache = sharedDisplay.blurCache,
            )
        }

        // Non-SystemUI processes (ThemeManager / standalone AOD) never call captureDisplay.
        if (state.fallbackBmp == null) {
            loadWallpaperManagerFallback(view.context)?.let { (bmp, sx, sy) ->
                state.fallbackBmp = bmp
                state.fallbackScaleX = sx
                state.fallbackScaleY = sy
            }
        }
        if (view.isAttachedToWindow && view.isShown && view.hasWindowFocus()) {
            scheduleViewRefresh(view, state, EDITOR_LOOKUP_RETRY_MS)
        }
        return ResolvedBackdrop(
            bitmap = state.fallbackBmp,
            screenX = 0,
            screenY = 0,
            scaleX = state.fallbackScaleX,
            scaleY = state.fallbackScaleY,
            blurCache = state.fallbackBlurCache,
        )
    }

    private fun ensureAttachListener(view: View, state: LiquidViewState) {
        if (state.attachListenerRegistered) return
        state.attachListenerRegistered = true
        state.viewRef = WeakReference(view)
        view.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {
                sharedDisplay.settleRemaining = SYSTEMUI_SETTLE_CAPTURES
                sharedDisplay.captureFailures = 0
                v.invalidate()
            }

            override fun onViewDetachedFromWindow(v: View) {
                onViewDetached(v)
            }
        })
    }

    private fun isRealLockscreenVisible(view: View): Boolean {
        if (!view.isAttachedToWindow || !view.isShown || view.windowVisibility != View.VISIBLE) return false
        if (view.alpha <= 0.01f) return false
        var cur: View? = view.parent as? View
        while (cur != null) {
            if (cur.visibility != View.VISIBLE || cur.alpha <= 0.01f) return false
            cur = cur.parent as? View
        }
        val appCtx = view.context.applicationContext ?: view.context
        val km = cachedKeyguardManager ?: (appCtx.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager)
            ?.also { cachedKeyguardManager = it }
        if (km != null && !km.isKeyguardLocked) return false
        val pm = cachedPowerManager ?: (appCtx.getSystemService(Context.POWER_SERVICE) as? PowerManager)
            ?.also { cachedPowerManager = it }
        if (pm != null && !pm.isInteractive) return false
        return true
    }

    private fun isLiveWallpaperActive(context: Context): Boolean {
        val now = SystemClock.uptimeMillis()
        if (cachedLiveWpCheckedMs != 0L && now - cachedLiveWpCheckedMs < LIVE_WP_CACHE_MS) {
            return cachedLiveWpActive
        }
        cachedLiveWpCheckedMs = now
        val appCtx = context.applicationContext ?: context
        cachedLiveWpActive = runCatching {
            WallpaperManager.getInstance(appCtx).wallpaperInfo != null
        }.getOrDefault(false)
        return cachedLiveWpActive
    }

    private fun scheduleViewRefresh(view: View, state: LiquidViewState, delayMs: Long) {
        if (!enabled || !view.isAttachedToWindow || !view.isShown || view.windowVisibility != View.VISIBLE) return
        state.viewRef = WeakReference(view)
        val runnable = state.refreshRunnable ?: Runnable {
            state.refreshScheduled = false
            val target = state.viewRef?.get() ?: return@Runnable
            if (enabled && target.isAttachedToWindow && target.isShown && target.windowVisibility == View.VISIBLE) {
                target.invalidate()
            }
        }.also { state.refreshRunnable = it }
        if (state.refreshScheduled) return
        state.refreshScheduled = true
        mainHandler.postDelayed(runnable, delayMs.coerceAtLeast(32L))
    }

    private fun cancelViewRefresh(state: LiquidViewState) {
        state.refreshRunnable?.let { mainHandler.removeCallbacks(it) }
        state.refreshScheduled = false
    }

    private fun scheduleSharedRefresh(delayMs: Long) {
        if (!enabled || sharedDisplay.refreshScheduled) return
        val runnable = sharedDisplay.refreshRunnable ?: Runnable {
            sharedDisplay.refreshScheduled = false
            if (!enabled) return@Runnable
            val views = synchronized(sharedDisplay.attachedViews) {
                sharedDisplay.attachedViews.keys.toList()
            }
            for (v in views) {
                if (v.isAttachedToWindow && (isRealLockscreenVisible(v) || v.hasWindowFocus())) {
                    v.invalidate()
                }
            }
        }.also { sharedDisplay.refreshRunnable = it }
        sharedDisplay.refreshScheduled = true
        mainHandler.postDelayed(runnable, delayMs.coerceAtLeast(60L))
    }

    private fun cancelSharedRefresh() {
        sharedDisplay.refreshRunnable?.let { mainHandler.removeCallbacks(it) }
        sharedDisplay.refreshScheduled = false
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private fun renderPass(
        view: View,
        canvas: Canvas,
        state: LiquidViewState,
        pass: LiquidPassState,
        backdrop: ResolvedBackdrop,
        glyphPath: Path,
        offsetX: Float,
        offsetY: Float,
        alpha: Float,
        transparency: Float,
        refraction: Float,
        highlight: Float,
        tintR: Float,
        tintG: Float,
        tintB: Float,
        tintA: Float,
        textKey: String,
    ) {
        if (glyphPath.isEmpty) return
        val glyphBounds = state.tempBounds
        glyphPath.computeBounds(glyphBounds, true)
        if (glyphBounds.width() < 2f || glyphBounds.height() < 2f) return
        val density = view.resources.displayMetrics.density

        val viewPath = state.tempPath
        viewPath.set(glyphPath)
        viewPath.offset(offsetX, offsetY)

        if (!canvas.isHardwareAccelerated) {
            drawSoftwareFallback(canvas, viewPath, alpha, transparency, highlight, tintR, tintG, tintB, tintA, density)
            return
        }

        val sdf = pass.sdf
        ensureSdf(glyphPath, glyphBounds, density, textKey, sdf)
        val sdfShader = sdf.shader ?: return
        val runtimeShader = pass.shader ?: runCatching {
            RuntimeShader(LIQUID_GLASS_AGSL).also { pass.shader = it }
        }.getOrNull() ?: return

        view.getLocationOnScreen(state.locBuffer)
        val viewScreenX = state.locBuffer[0].toFloat()
        val viewScreenY = state.locBuffer[1].toFloat()
        val (viewScaleX, viewScaleY) = computeViewToScreenScale(view)

        val backdropBmp = backdrop.bitmap
        val hasBackdrop = backdropBmp != null && !backdropBmp.isRecycled &&
            backdropBmp.width > 0 && backdropBmp.height > 0 && backdrop.blurCache != null

        val activeBackdropShader: BitmapShader
        val activeBackdropW: Float
        val activeBackdropH: Float
        if (hasBackdrop) {
            val frostT = ((transparency - 0.25f) / 0.75f).coerceIn(0f, 1f)
            val blurPxTex = if (frostT > 0.01f) {
                (frostT * 8f * density * backdrop.scaleX).coerceIn(0f, 16f)
            } else {
                0f
            }
            activeBackdropShader = backdrop.blurCache.getShader(backdropBmp, blurPxTex)
            activeBackdropW = backdropBmp.width.toFloat()
            activeBackdropH = backdropBmp.height.toFloat()
        } else {
            activeBackdropShader = ensureFallbackShader()
            activeBackdropW = 1f
            activeBackdropH = 1f
        }

        runtimeShader.setInputShader("backdrop", activeBackdropShader)
        runtimeShader.setInputShader("sdfTex", sdfShader)
        runtimeShader.setFloatUniform("sdfOrigin", sdf.originX + offsetX, sdf.originY + offsetY)
        runtimeShader.setFloatUniform("sdfSize", sdf.worldW, sdf.worldH)
        runtimeShader.setFloatUniform("sdfTexSize", sdf.texW.toFloat(), sdf.texH.toFloat())
        runtimeShader.setFloatUniform(
            "backdropOrigin",
            (backdrop.screenX - viewScreenX) / viewScaleX,
            (backdrop.screenY - viewScreenY) / viewScaleY,
        )
        runtimeShader.setFloatUniform(
            "backdropScale",
            viewScaleX * backdrop.scaleX,
            viewScaleY * backdrop.scaleY,
        )
        runtimeShader.setFloatUniform("backdropSize", activeBackdropW, activeBackdropH)
        runtimeShader.setFloatUniform("maxSdfDist", sdf.maxDistWorld)
        runtimeShader.setFloatUniform("density", density)
        runtimeShader.setFloatUniform("transparency", transparency)
        runtimeShader.setFloatUniform("refraction", if (refraction < MIN_DISPERSION_REFRACTION) 0f else refraction)
        runtimeShader.setFloatUniform("highlight", highlight)
        runtimeShader.setFloatUniform("tintColor", tintR, tintG, tintB, tintA)
        runtimeShader.setFloatUniform("fontAlpha", alpha.coerceIn(0f, 1f))
        runtimeShader.setFloatUniform("hasBackdrop", if (hasBackdrop) 1f else 0f)

        pass.paint.shader = runtimeShader
        canvas.drawPath(viewPath, pass.paint)
    }

    private fun drawSoftwareFallback(
        canvas: Canvas,
        viewPath: Path,
        alpha: Float,
        transparency: Float,
        highlight: Float,
        tintR: Float,
        tintG: Float,
        tintB: Float,
        tintA: Float,
        density: Float,
    ) {
        val fa = alpha.coerceIn(0f, 1f)
        val tClamped = transparency.coerceIn(0f, 1f)
        val fillA = (0.20f + 0.30f * tClamped) * fa
        val tintMix = tintA.coerceIn(0f, 1f) * 0.5f
        val r = ((1f - tintMix) + tintR.coerceIn(0f, 1f) * tintMix).coerceIn(0f, 1f)
        val g = ((1f - tintMix) + tintG.coerceIn(0f, 1f) * tintMix).coerceIn(0f, 1f)
        val b = ((1f - tintMix) + tintB.coerceIn(0f, 1f) * tintMix).coerceIn(0f, 1f)
        swFillPaint.color = Color.argb(
            (fillA * 255f).roundToInt().coerceIn(0, 255),
            (r * 255f).roundToInt().coerceIn(0, 255),
            (g * 255f).roundToInt().coerceIn(0, 255),
            (b * 255f).roundToInt().coerceIn(0, 255),
        )
        val rimA = (0.55f * highlight.coerceIn(0f, 1.8f) * fa).coerceIn(0f, 1f)
        swRimPaint.strokeWidth = max(1f, 1.2f * density)
        swRimPaint.color = Color.argb((rimA * 255f).roundToInt().coerceIn(0, 255), 255, 255, 255)
        val saveCount = canvas.save()
        try {
            canvas.clipPath(viewPath)
            canvas.drawPath(viewPath, swFillPaint)
            canvas.translate(0.6f * density, 0.9f * density)
            canvas.drawPath(viewPath, swRimPaint)
        } finally {
            canvas.restoreToCount(saveCount)
        }
    }

    private fun ensureFallbackShader(): BitmapShader {
        fallbackShader?.let { return it }
        val bmp = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888).apply {
            setPixel(0, 0, Color.TRANSPARENT)
        }
        val sh = BitmapShader(bmp, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        fallbackBitmap = bmp
        fallbackShader = sh
        return sh
    }

    private fun ensureSdf(
        glyphPath: Path,
        bounds: RectF,
        density: Float,
        textKey: String,
        cache: SdfCache,
    ) {
        var sig = 17L
        sig = sig * 31L + textKey.hashCode().toLong()
        sig = sig * 31L + (density * 100f).roundToInt().toLong()
        // Quantize raw un-offset bounds to 0.5px so translations never rebuild the SDF.
        sig = sig * 31L + (bounds.left * 2f).roundToInt().toLong()
        sig = sig * 31L + (bounds.top * 2f).roundToInt().toLong()
        sig = sig * 31L + (bounds.right * 2f).roundToInt().toLong()
        sig = sig * 31L + (bounds.bottom * 2f).roundToInt().toLong()
        if (cache.shader != null && cache.sig == sig) return

        val bw = bounds.width().coerceAtLeast(1f)
        val bh = bounds.height().coerceAtLeast(1f)
        val scale = min(0.5f, 280f / max(bw, bh)).coerceAtLeast(0.18f)
        val padWorld = max(SDF_PAD_TEXELS / scale, 18f * density)
        val padTex = ceil(padWorld * scale).toInt().coerceAtLeast(SDF_PAD_TEXELS)
        val texW = (ceil(bw * scale).toInt() + padTex * 2).coerceIn(16, 320)
        val texH = (ceil(bh * scale).toInt() + padTex * 2).coerceIn(16, 320)
        val actualPadWorld = padTex / scale
        val originX = bounds.left - actualPadWorld
        val originY = bounds.top - actualPadWorld
        val worldW = texW / scale
        val worldH = texH / scale

        val scratch = mainSdfScratch
        val maskBmp = Bitmap.createBitmap(texW, texH, Bitmap.Config.ARGB_8888)
        val maskCanvas = Canvas(maskBmp)
        scratch.transform.setTranslate(-originX, -originY)
        scratch.transform.postScale(scale, scale)
        val scaledPath = Path(glyphPath).apply { transform(scratch.transform) }
        maskCanvas.drawPath(scaledPath, scratch.fillPaint)

        val total = texW * texH
        scratch.ensureCapacity(total, max(texW, texH))
        val pixels = scratch.pixels
        maskBmp.getPixels(pixels, 0, texW, 0, 0, texW, texH)
        maskBmp.recycle()

        val inf = 1e12f
        val distOut = scratch.distOut
        val distIn = scratch.distIn
        for (i in 0 until total) {
            val inside = (pixels[i] ushr 24) >= 128
            distOut[i] = if (inside) 0f else inf
            distIn[i] = if (inside) inf else 0f
        }
        edt2d(distOut, texW, texH, scratch)
        edt2d(distIn, texW, texH, scratch)

        val signedDist = scratch.signedDist
        for (i in 0 until total) {
            val sd = sqrt(distOut[i]) - sqrt(distIn[i])
            val alpha = pixels[i] ushr 24
            signedDist[i] = if (alpha in 1..254) {
                val sub = 0.5f - alpha / 255f
                sd * 0.35f + sub * 0.65f
            } else {
                sd
            }
        }

        val smoothH = scratch.smoothH
        for (y in 0 until texH) {
            val row = y * texW
            for (x in 0 until texW) {
                val xm = max(0, x - 1)
                val xp = min(texW - 1, x + 1)
                smoothH[row + x] = (signedDist[row + xm] + 2f * signedDist[row + x] + signedDist[row + xp]) * 0.25f
            }
        }
        val smoothDist = scratch.smoothDist
        for (y in 0 until texH) {
            val ym = max(0, y - 1)
            val yp = min(texH - 1, y + 1)
            for (x in 0 until texW) {
                smoothDist[y * texW + x] = (
                    smoothH[ym * texW + x] + 2f * smoothH[y * texW + x] + smoothH[yp * texW + x]
                    ) * 0.25f
            }
        }

        val outPixels = scratch.outPixels
        val invTwoMax = 1f / (2f * MAX_SDF_TEXELS)
        for (y in 0 until texH) {
            val ym = max(0, y - 1)
            val yp = min(texH - 1, y + 1)
            for (x in 0 until texW) {
                val xm = max(0, x - 1)
                val xp = min(texW - 1, x + 1)
                val idx = y * texW + x
                val sd = signedDist[idx]
                val dx = (
                    (smoothDist[ym * texW + xp] + 2f * smoothDist[y * texW + xp] + smoothDist[yp * texW + xp]) -
                        (smoothDist[ym * texW + xm] + 2f * smoothDist[y * texW + xm] + smoothDist[yp * texW + xm])
                    )
                val dy = (
                    (smoothDist[yp * texW + xm] + 2f * smoothDist[yp * texW + x] + smoothDist[yp * texW + xp]) -
                        (smoothDist[ym * texW + xm] + 2f * smoothDist[ym * texW + x] + smoothDist[ym * texW + xp])
                    )
                val len = sqrt(dx * dx + dy * dy)
                val nx = if (len > 1e-4f) dx / len else 0f
                val ny = if (len > 1e-4f) dy / len else -1f
                val r = ((0.5f + sd * invTwoMax).coerceIn(0f, 1f) * 255f).roundToInt()
                val g = ((nx * 0.5f + 0.5f).coerceIn(0f, 1f) * 255f).roundToInt()
                val b = ((ny * 0.5f + 0.5f).coerceIn(0f, 1f) * 255f).roundToInt()
                outPixels[idx] = Color.argb(255, r, g, b)
            }
        }

        val sdfBmp = Bitmap.createBitmap(texW, texH, Bitmap.Config.ARGB_8888)
        sdfBmp.setPixels(outPixels, 0, texW, 0, 0, texW, texH)
        val shader = BitmapShader(sdfBmp, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                filterMode = BitmapShader.FILTER_MODE_LINEAR
            }
        }
        cache.sig = sig
        cache.bitmap = sdfBmp
        cache.shader = shader
        cache.originX = originX
        cache.originY = originY
        cache.worldW = worldW
        cache.worldH = worldH
        cache.texW = texW
        cache.texH = texH
        cache.maxDistWorld = MAX_SDF_TEXELS / scale
    }

    /** Exact Felzenszwalb-Huttenlocher 2D squared Euclidean Distance Transform (in-place). */
    private fun edt2d(grid: FloatArray, width: Int, height: Int, scratch: SdfScratchBuffers) {
        val f = scratch.edtF
        val d = scratch.edtD
        val v = scratch.edtV
        val z = scratch.edtZ
        for (x in 0 until width) {
            for (y in 0 until height) f[y] = grid[y * width + x]
            edt1d(f, height, d, v, z)
            for (y in 0 until height) grid[y * width + x] = d[y]
        }
        for (y in 0 until height) {
            val rowOff = y * width
            for (x in 0 until width) f[x] = grid[rowOff + x]
            edt1d(f, width, d, v, z)
            for (x in 0 until width) grid[rowOff + x] = d[x]
        }
    }

    private fun edt1d(f: FloatArray, n: Int, d: FloatArray, v: IntArray, z: FloatArray) {
        var k = 0
        v[0] = 0
        z[0] = Float.NEGATIVE_INFINITY
        z[1] = Float.POSITIVE_INFINITY
        for (q in 1 until n) {
            var s = ((f[q] + q * q) - (f[v[k]] + v[k] * v[k])) / (2f * (q - v[k]))
            while (k > 0 && s <= z[k]) {
                k--
                s = ((f[q] + q * q) - (f[v[k]] + v[k] * v[k])) / (2f * (q - v[k]))
            }
            k++
            v[k] = q
            z[k] = s
            z[k + 1] = Float.POSITIVE_INFINITY
        }
        k = 0
        for (q in 0 until n) {
            while (z[k + 1] < q) k++
            val dx = (q - v[k]).toFloat()
            d[q] = dx * dx + f[v[k]]
        }
    }

    private fun findMethodInHierarchy(cls: Class<*>, name: String): Method? {
        var cur: Class<*>? = cls
        while (cur != null && cur != Any::class.java) {
            val found = cur.declaredMethods.firstOrNull { it.name == name && it.parameterCount == 0 }
                ?: cur.methods.firstOrNull { it.name == name && it.parameterCount == 0 }
            if (found != null) {
                found.isAccessible = true
                return found
            }
            cur = cur.superclass
        }
        return null
    }

    // Do NOT reject alpha <= 0.01f so ThemeManager LockScreenCardView fade-ins are detected.
    private fun isUsableWallpaperView(candidate: View?): Boolean =
        candidate != null &&
            candidate.isAttachedToWindow &&
            candidate.visibility == View.VISIBLE &&
            candidate.width > 0 &&
            candidate.height > 0

    private fun getResourceEntryNameLower(view: View): String {
        val id = view.id
        if (id == View.NO_ID) return ""
        return runCatching { view.resources.getResourceEntryName(id).lowercase() }.getOrDefault("")
    }

    private fun matchesPreviewWallpaperSibling(child: View, parentW: Int, parentH: Int): Boolean {
        val clsName = child.javaClass.name
        if (clsName.contains("Wallpaper") || clsName.contains("LockScreenImageView")) return true
        val resName = getResourceEntryNameLower(child)
        if (resName.isNotEmpty() && (
                resName in PREVIEW_WALLPAPER_IDS ||
                    resName.contains("wallpaper") ||
                    resName.contains("bg_img")
                )
        ) {
            return true
        }
        if ((child is ImageView || child is TextureView) && parentW > 0 && parentH > 0) {
            if (child.width >= parentW * 0.6f && child.height >= parentH * 0.6f) {
                return true
            }
        }
        return false
    }

    private fun findEditorWallpaperView(view: View, state: LiquidViewState, now: Long): View? {
        state.editorWallpaperRef?.get()?.let {
            if (isUsableWallpaperView(it)) return it
            state.editorWallpaperRef = null
        }
        if (state.lastLookupMs != 0L && now - state.lastLookupMs < EDITOR_LOOKUP_RETRY_MS) {
            return null
        }
        state.lastLookupMs = now

        var childBranch: View = view
        var cur: View? = view.parent as? View
        while (cur != null) {
            val layerWp = runCatching {
                val m = findMethodInHierarchy(cur.javaClass, "getWallpaperLayer") ?: return@runCatching null
                val layer = m.invoke(cur) ?: return@runCatching null
                val resolved = findMethodInHierarchy(layer.javaClass, "wallpaperLayerView")
                    ?.let { runCatching { it.invoke(layer) as? View }.getOrNull() }
                    ?: findMethodInHierarchy(layer.javaClass, "zurt")
                        ?.let { runCatching { it.invoke(layer) as? View }.getOrNull() }
                    ?: (layer as? View)
                if (isUsableWallpaperView(resolved)) resolved else (layer as? View)?.takeIf(::isUsableWallpaperView)
            }.getOrNull()
            if (layerWp != null && layerWp !== view) {
                state.editorWallpaperRef = WeakReference(layerWp)
                return layerWp
            }
            if (cur is ViewGroup) {
                val branchIndex = cur.indexOfChild(childBranch)
                val limit = if (branchIndex >= 0) branchIndex else cur.childCount
                for (i in (limit - 1) downTo 0) {
                    val sibling = cur.getChildAt(i) ?: continue
                    if (sibling === view || !isUsableWallpaperView(sibling)) continue
                    if (matchesPreviewWallpaperSibling(sibling, cur.width, cur.height)) {
                        state.editorWallpaperRef = WeakReference(sibling)
                        return sibling
                    }
                }
            }
            childBranch = cur
            cur = cur.parent as? View
        }
        return null
    }

    private fun computeViewToScreenScale(view: View): Pair<Float, Float> {
        var sx = 1f
        var sy = 1f
        var cur: View? = view
        while (cur != null) {
            sx *= cur.scaleX
            sy *= cur.scaleY
            cur = cur.parent as? View
        }
        return sx.coerceAtLeast(0.05f) to sy.coerceAtLeast(0.05f)
    }

    private fun getRealScreenSize(context: Context): Pair<Int, Int> {
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
        if (wm != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = wm.maximumWindowMetrics.bounds
            if (bounds.width() > 0 && bounds.height() > 0) {
                return bounds.width() to bounds.height()
            }
        }
        val dm = context.resources.displayMetrics
        return dm.widthPixels.coerceAtLeast(1) to dm.heightPixels.coerceAtLeast(1)
    }

    private fun isBitmapMostlyTransparent(bmp: Bitmap): Boolean {
        if (bmp.config == Bitmap.Config.HARDWARE) return false
        val w = bmp.width
        val h = bmp.height
        if (w <= 0 || h <= 0) return true
        val steps = 5
        for (sy in 0 until steps) {
            val y = ((sy + 0.5f) * h / steps).toInt().coerceIn(0, h - 1)
            for (sx in 0 until steps) {
                val x = ((sx + 0.5f) * w / steps).toInt().coerceIn(0, w - 1)
                if (Color.alpha(bmp.getPixel(x, y)) >= 8) {
                    return false
                }
            }
        }
        return true
    }

    private fun captureEditorWallpaper(
        hostView: View,
        wpView: View,
        cache: EditorBackdropCache,
        now: Long,
    ) {
        val w = wpView.width
        val h = wpView.height
        if (w <= 0 || h <= 0) return
        val (wpScaleX, wpScaleY) = computeViewToScreenScale(wpView)
        val screenW = (w * wpScaleX).coerceAtLeast(1f)
        val screenH = (h * wpScaleY).coerceAtLeast(1f)
        val screenWi = screenW.roundToInt()
        val screenHi = screenH.roundToInt()
        wpView.getLocationOnScreen(cache.locBuffer)
        cache.screenX = cache.locBuffer[0]
        cache.screenY = cache.locBuffer[1]

        val sizeChanged = cache.lastWidth != w || cache.lastHeight != h ||
            abs(cache.lastScreenW - screenWi) > 2 || abs(cache.lastScreenH - screenHi) > 2
        val drawableId = findDrawableIdentity(wpView)
        val drawableChanged = drawableId != 0 && drawableId != cache.lastDrawableIdentity
        val tv = findFirstAvailableTextureView(wpView)
        if (cache.bitmap != null && !sizeChanged && !drawableChanged && (tv == null || now - cache.lastCaptureMs < EDITOR_CAPTURE_INTERVAL_MS)) {
            if (tv != null && hostView.isAttachedToWindow && hostView.isShown && hostView.hasWindowFocus()) {
                val state = synchronized(viewStates) { viewStates[hostView] }
                if (state != null) scheduleViewRefresh(hostView, state, EDITOR_LIVE_REFRESH_MS)
            }
            return
        }
        cache.lastCaptureMs = now
        val scale = min(0.6f, 1080f / max(w, h).toFloat()).coerceAtLeast(0.25f)
        val bmpW = max(1, (w * scale).roundToInt())
        val bmpH = max(1, (h * scale).roundToInt())
        val bmp = runCatching {
            if (tv != null) {
                tv.getBitmap(bmpW, bmpH)
            } else {
                val out = Bitmap.createBitmap(bmpW, bmpH, Bitmap.Config.ARGB_8888)
                val c = Canvas(out)
                c.scale(bmpW.toFloat() / w, bmpH.toFloat() / h)
                wpView.draw(c)
                out
            }
        }.getOrNull()
        if (bmp == null || isBitmapMostlyTransparent(bmp)) {
            if (cache.blankRetries < MAX_BLANK_RETRIES && hostView.isAttachedToWindow && hostView.isShown) {
                cache.blankRetries++
                val delay = (RETRY_BASE_MS + (cache.blankRetries - 1) * 25L).coerceAtMost(300L)
                val state = synchronized(viewStates) { viewStates[hostView] }
                if (state != null) scheduleViewRefresh(hostView, state, delay)
            }
            return
        }
        cache.blankRetries = 0
        cache.lastWidth = w
        cache.lastHeight = h
        cache.lastScreenW = screenWi
        cache.lastScreenH = screenHi
        cache.lastDrawableIdentity = drawableId
        cache.bitmap = bmp
        cache.scaleX = bmp.width.toFloat() / screenW
        cache.scaleY = bmp.height.toFloat() / screenH
        if (tv != null && hostView.isAttachedToWindow && hostView.isShown && hostView.hasWindowFocus()) {
            val state = synchronized(viewStates) { viewStates[hostView] }
            if (state != null) scheduleViewRefresh(hostView, state, EDITOR_LIVE_REFRESH_MS)
        }
    }

    private fun findFirstAvailableTextureView(root: View): TextureView? {
        if (root is TextureView && root.isAvailable) return root
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) {
                val child = root.getChildAt(i) ?: continue
                findFirstAvailableTextureView(child)?.let { return it }
            }
        }
        return null
    }

    private fun ensureSharedSystemUiBackdrop(view: View, state: LiquidViewState, now: Long) {
        ensureDisplayChangeObservers(view.context)
        if (checkWallpaperIdChanged(view.context, now)) {
            invalidateDisplayBackdrop(wallpaperChanged = true)
        }
        if (sharedDisplay.bitmap == null) {
            loadWallpaperManagerFallback(view.context)?.let { (bmp, sx, sy) ->
                sharedDisplay.bitmap = bmp
                sharedDisplay.isFallbackWallpaper = true
                sharedDisplay.scaleX = sx
                sharedDisplay.scaleY = sy
            }
        }

        val lockVisible = isRealLockscreenVisible(view)
        if (!lockVisible) {
            // While unlocked in SystemUI (e.g. AOD editor plugin before its wallpaper layer attaches),
            // retry briefly only when this window actually holds focus.
            if (view.isAttachedToWindow && view.isShown && view.hasWindowFocus()) {
                scheduleViewRefresh(view, state, EDITOR_LOOKUP_RETRY_MS)
            } else {
                cancelSharedRefresh()
            }
            return
        }

        val liveWp = isLiveWallpaperActive(view.context)
        val minInterval = if (sharedDisplay.settleRemaining > 0) {
            SYSTEMUI_SETTLE_INTERVAL_MS
        } else {
            SYSTEMUI_LIVE_INTERVAL_MS
        }
        val needCapture = sharedDisplay.bitmap == null ||
            sharedDisplay.isFallbackWallpaper ||
            sharedDisplay.settleRemaining > 0 ||
            liveWp
        if (!needCapture) return
        if (sharedDisplay.capturePending) return
        if (!sharedDisplay.isFallbackWallpaper && now - sharedDisplay.lastCaptureMs < minInterval) {
            scheduleSharedRefresh(minInterval - (now - sharedDisplay.lastCaptureMs))
            return
        }

        val displayId = view.display?.displayId ?: 0
        val (realW, realH) = getRealScreenSize(view.context)
        sharedDisplay.capturePending = true
        sharedDisplay.lastCaptureMs = now
        val gen = ++sharedDisplay.captureGen
        val scale = DISPLAY_CAPTURE_SCALE
        captureWorker.execute(
            CaptureTask(
                action = Callable { captureDisplayHardware(displayId, scale) },
                onDone = { bmp ->
                    if (gen != sharedDisplay.captureGen) return@CaptureTask
                    sharedDisplay.capturePending = false
                    if (bmp != null) {
                        sharedDisplay.captureFailures = 0
                        sharedDisplay.isFallbackWallpaper = false
                        sharedDisplay.bitmap = bmp
                        sharedDisplay.scaleX = bmp.width.toFloat() / realW.coerceAtLeast(1)
                        sharedDisplay.scaleY = bmp.height.toFloat() / realH.coerceAtLeast(1)
                        if (sharedDisplay.settleRemaining > 0) {
                            sharedDisplay.settleRemaining--
                        }
                        var anyVisible = false
                        var liveNeeded = false
                        val views = synchronized(sharedDisplay.attachedViews) {
                            sharedDisplay.attachedViews.keys.toList()
                        }
                        for (v in views) {
                            if (v.isAttachedToWindow && isRealLockscreenVisible(v)) {
                                anyVisible = true
                                if (!liveNeeded && isLiveWallpaperActive(v.context)) {
                                    liveNeeded = true
                                }
                                v.invalidate()
                            }
                        }
                        if (enabled && anyVisible) {
                            when {
                                sharedDisplay.settleRemaining > 0 ->
                                    scheduleSharedRefresh(SYSTEMUI_SETTLE_INTERVAL_MS)
                                liveNeeded ->
                                    scheduleSharedRefresh(SYSTEMUI_LIVE_INTERVAL_MS)
                            }
                        }
                    } else {
                        sharedDisplay.captureFailures++
                        if (enabled && sharedDisplay.captureFailures < MAX_CAPTURE_FAILURES) {
                            val delay = (RETRY_BASE_MS shl min(sharedDisplay.captureFailures - 1, 3))
                                .coerceAtMost(500L)
                            scheduleSharedRefresh(delay)
                        }
                    }
                },
            ),
        )
    }

    private fun loadWallpaperManagerFallback(context: Context): Triple<Bitmap, Float, Float>? = runCatching {
        val wm = WallpaperManager.getInstance(context)
        val drawable = runCatching { wm.getDrawable(WallpaperManager.FLAG_LOCK) }.getOrNull()
            ?: wm.peekDrawable()
        val src = (drawable as? BitmapDrawable)?.bitmap ?: return null
        if (src.isRecycled || src.width <= 0 || src.height <= 0) return null
        val (realW, realH) = getRealScreenSize(context)
        val targetW = max(1, (realW * DISPLAY_CAPTURE_SCALE).roundToInt())
        val targetH = max(1, (realH * DISPLAY_CAPTURE_SCALE).roundToInt())
        val bmp = Bitmap.createScaledBitmap(src, targetW, targetH, true)
        Triple(bmp, bmp.width.toFloat() / realW.coerceAtLeast(1), bmp.height.toFloat() / realH.coerceAtLeast(1))
    }.getOrNull()

    /**
     * Full-display hardware capture matching HyperLight-1.2.6 (iv.java + cs0.r):
     * no source crop, no surface.isValid gate, full system layer exclusion list.
     */
    private fun captureDisplayHardware(displayId: Int, scale: Float): Bitmap? {
        val captureClass = runCatching { Class.forName("android.window.ScreenCaptureInternal") }
            .getOrElse { Class.forName("android.window.ScreenCapture") }
        val builderClass = Class.forName("${captureClass.name}\$CaptureArgs\$Builder")
        val builder = builderClass.getDeclaredConstructor().apply { isAccessible = true }.newInstance()
        val scaleTwoArgs = runCatching {
            builderClass.getMethod("setFrameScale", java.lang.Float.TYPE, java.lang.Float.TYPE)
                .invoke(builder, scale, scale)
        }
        if (scaleTwoArgs.isFailure) {
            invokeNamed(builder, "setFrameScale", scale)
        }
        runCatching {
            builderClass.getMethod("setCaptureMode", Integer.TYPE).invoke(builder, 1)
        }
        runCatching {
            builderClass.getMethod("setMiCaptureMode", Integer.TYPE).invoke(builder, 1)
        }
        runCatching {
            builderClass.getMethod("setExcludeOrIncludeLayerNames", Array<String>::class.java)
                .invoke(builder, HYPERLIGHT_EXCLUDE_LAYERS)
        }
        val args = invokeNamed(builder, "build") ?: return null
        val listener = captureClass.getMethod("createSyncCaptureListener").invoke(null) ?: return null
        val wms = Class.forName("android.view.WindowManagerGlobal")
            .getMethod("getWindowManagerService")
            .invoke(null) ?: return null
        invokeNamed(wms, "captureDisplay", displayId, args, listener)
        val buffer = invokeNamed(listener, "getBuffer") ?: return null
        val nativeBuffer = runCatching { invokeNamed(buffer, "getHardwareBuffer") as? HardwareBuffer }.getOrNull()
        return try {
            invokeNamed(buffer, "asBitmap") as? Bitmap
        } finally {
            nativeBuffer?.close()
        }
    }

    private fun invokeNamed(target: Any, name: String, vararg args: Any?): Any? {
        val candidates = target.javaClass.methods.filter { it.name == name && it.parameterCount == args.size }
        for (m in candidates) {
            val res = runCatching { m.invoke(target, *args) }
            if (res.isSuccess) return res.getOrNull()
        }
        error("Method $name(${args.size}) failed on ${target.javaClass.name}")
    }

    private fun resolveViewMethods() {
        if (viewMethodsResolved) return
        viewMethodsResolved = true
        val vc = View::class.java
        chooseBackgroundBlurContainerMethod = runCatching {
            vc.getMethod("chooseBackgroundBlurContainer", View::class.java)
        }.getOrNull()
        setMiViewMaterialTypeMethod = runCatching { vc.getMethod("setMiViewMaterialType", Integer.TYPE) }.getOrNull()
        setMiViewBlurModeMethod = runCatching { vc.getMethod("setMiViewBlurMode", Integer.TYPE) }.getOrNull()
        setMiGlassMethod = runCatching { vc.getMethod("setMiGlass", FloatArray::class.java) }.getOrNull()
        setMiGlassBlurRadiusMethod = runCatching { vc.getMethod("setMiGlassBlurRadius", Integer.TYPE, Integer.TYPE) }.getOrNull()
        setMiCustomSurfaceColorTypeMethod = runCatching { vc.getMethod("setMiCustomSurfaceColorType", Integer.TYPE) }.getOrNull()
    }

    private fun resolveTimeViewFields(cls: Class<*>): TimeViewLiquidFields? {
        synchronized(timeViewFieldCache) {
            if (timeViewFieldCache.containsKey(cls)) return timeViewFieldCache[cls]
        }
        fun findField(primary: String, alias: String): Field? =
            runCatching { cls.getDeclaredField(primary).apply { isAccessible = true } }.getOrNull()
                ?: runCatching { cls.getDeclaredField(alias).apply { isAccessible = true } }.getOrNull()

        fun findMethod(name: String): Method? =
            cls.methods.firstOrNull { it.name == name && it.parameterCount == 0 }
                ?.apply { isAccessible = true }

        val glassDataField = findField("glassData", "w")
            ?: cls.declaredFields.singleOrNull { it.type == FloatArray::class.java }?.apply { isAccessible = true }

        val resolved = TimeViewLiquidFields(
            glassEnabledGetter = findMethod("isMiGlassEffectEnable"),
            glassEnabledField = findField("isMiGlassEffectEnable", "d"),
            glassDataGetter = findMethod("getGlassData"),
            glassDataField = glassDataField,
            textGetter = findMethod("getText"),
            textField = findField("mText", "z"),
            textPath = findField("mTextPath", "i"),
            colonPath = findField("mColonPath", "e"),
            minuteOnlyPath = findField("mMinuteOnlyPath", "j"),
            drawTextXGetter = findMethod("getDrawTextX"),
            drawTextXField = findField("mDrawTextX", "t"),
            drawTextYGetter = findMethod("getDrawTextY"),
            drawTextYField = findField("mDrawTextY", "r"),
            fontAlphaGetter = findMethod("getFontAlpha"),
            fontAlphaField = findField("fontAlpha", "p"),
            colonAlpha = findField("mColonAlpha", "m"),
            colonSplitIndex = findField("mColonSplitIndex", "o"),
            colonAdvanceWidth = findField("mColonAdvanceWidth", "b"),
        )
        synchronized(timeViewFieldCache) {
            timeViewFieldCache[cls] = resolved
        }
        return resolved
    }
}
