// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.os4.systemuihook

import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.HardwareRenderer
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RenderNode
import android.graphics.RuntimeShader
import android.hardware.HardwareBuffer
import android.media.Image
import android.media.ImageReader
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import kotlinx.coroutines.isActive
import top.yukonga.miuix.kmp.theme.MiuixTheme
import kotlin.math.roundToInt

@Composable
internal fun AboutMaterialBackground(modifier: Modifier = Modifier, monetEnabled: Boolean = false) {
    val scheme = MiuixTheme.colorScheme
    val dark = scheme.surface.luminance() < .5f
    val colors = if (monetEnabled) {
        // Use the resolved theme so wallpaper, presets, custom and monochrome colors
        // all follow the same palette and light/dark mode as the rest of the app.
        val targets = listOf(
            lerp(scheme.surface, scheme.primary, if (dark) .64f else .42f),
            lerp(scheme.surface, scheme.primaryContainer, .90f),
            lerp(scheme.surface, scheme.secondaryVariant, .86f),
            lerp(scheme.surface, scheme.primary, if (dark) .40f else .22f),
        )
        val animated = targets.mapIndexed { index, target ->
            animateColorAsState(target, tween(600), label = "aboutMonetColor$index").value
        }
        remember(animated) {
            FloatArray(16).apply {
                animated.forEachIndexed { index, color ->
                    this[index * 4] = color.red
                    this[index * 4 + 1] = color.green
                    this[index * 4 + 2] = color.blue
                    this[index * 4 + 3] = 1f
                }
            }
        }
    } else {
        if (dark) ABOUT_DARK_COLORS else ABOUT_LIGHT_COLORS
    }
    val shader = remember { RuntimeShader(ABOUT_BACKGROUND_SHADER) }
    val paint = remember { Paint(Paint.ANTI_ALIAS_FLAG).apply { this.shader = shader } }
    val rasterizer = remember { FlowingBackgroundRasterizer() }
    var animationTime by remember { mutableFloatStateOf(0f) }
    var viewport by remember { mutableStateOf(IntSize.Zero) }
    var frameBitmap by remember { mutableStateOf<ImageBitmap?>(null) }
    val currentColors by rememberUpdatedState(colors)
    val currentDark by rememberUpdatedState(dark)
    val currentViewport by rememberUpdatedState(viewport)
    DisposableEffect(rasterizer) {
        onDispose { rasterizer.close() }
    }
    LaunchedEffect(rasterizer, shader, paint) {
        var lastFrame = withFrameNanos { it }
        var direction = 1f
        while (isActive) {
            val frame = withFrameNanos { it }
            animationTime += ((frame - lastFrame) * 1e-9f).coerceIn(0f, .05f) * direction
            if (animationTime >= 120f) direction = -1f else if (animationTime <= 0f) direction = 1f
            lastFrame = frame
            val size = currentViewport
            if (size.width > 0 && size.height > 0) {
                val darkTheme = currentDark
                shader.setFloatUniform("uResolution", size.width.toFloat(), size.height.toFloat())
                shader.setFloatUniform("uAnimTime", animationTime)
                shader.setFloatUniform("uPoints", ABOUT_POINTS)
                shader.setFloatUniform("uColors", currentColors)
                shader.setFloatUniform("uNoiseScale", 1.5f)
                shader.setFloatUniform("uPointOffset", if (darkTheme) .4f else .2f)
                shader.setFloatUniform("uSaturateOffset", if (darkTheme) .17f else .2f)
                shader.setFloatUniform("uLightOffset", if (darkTheme) 0f else .1f)
                rasterizer.rasterize(size.width, size.height, paint)?.let { bitmap ->
                    frameBitmap = bitmap.asImageBitmap()
                }
            }
        }
    }
    Canvas(modifier.onSizeChanged { viewport = it }) {
        val image = frameBitmap ?: return@Canvas
        drawImage(
            image = image,
            dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt()),
        )
    }
}

/**
 * Backdrop records page content into a GraphicsLayer. A RuntimeShader painted through
 * nativeCanvas is not a reliable sample source for that capture, so the same AGSL
 * flowing background is rendered offscreen and presented as a bitmap.
 */
private class FlowingBackgroundRasterizer : AutoCloseable {
    private var imageReader: ImageReader? = null
    private var hardwareRenderer: HardwareRenderer? = null
    private var renderNode: RenderNode? = null
    private var width = 0
    private var height = 0
    private var currentImage: Image? = null
    private var currentBitmap: Bitmap? = null
    private var previousImage: Image? = null
    private var previousBitmap: Bitmap? = null

    fun rasterize(targetWidth: Int, targetHeight: Int, paint: Paint): Bitmap? {
        if (targetWidth <= 0 || targetHeight <= 0) return currentBitmap
        if (!ensureSurface(targetWidth, targetHeight)) return currentBitmap
        val node = renderNode ?: return currentBitmap
        val renderer = hardwareRenderer ?: return currentBitmap
        val canvas = node.beginRecording(targetWidth, targetHeight)
        try {
            canvas.drawRect(0f, 0f, targetWidth.toFloat(), targetHeight.toFloat(), paint)
        } finally {
            node.endRecording()
        }
        renderer.createRenderRequest().setWaitForPresent(true).syncAndDraw()
        val nextImage = imageReader?.acquireLatestImage() ?: return currentBitmap
        val hardwareBuffer = nextImage.hardwareBuffer
        if (hardwareBuffer == null) {
            nextImage.close()
            return currentBitmap
        }
        val wrapped = Bitmap.wrapHardwareBuffer(
            hardwareBuffer,
            ColorSpace.get(ColorSpace.Named.SRGB),
        )
        hardwareBuffer.close()
        if (wrapped == null) {
            nextImage.close()
            return currentBitmap
        }
        previousBitmap?.recycle()
        previousImage?.close()
        previousBitmap = currentBitmap
        previousImage = currentImage
        currentBitmap = wrapped
        currentImage = nextImage
        return wrapped
    }

    private fun ensureSurface(targetWidth: Int, targetHeight: Int): Boolean {
        if (imageReader != null && width == targetWidth && height == targetHeight) return true
        releaseSurfaces()
        width = targetWidth
        height = targetHeight
        return runCatching {
            val reader = ImageReader.newInstance(
                targetWidth,
                targetHeight,
                PixelFormat.RGBA_8888,
                3,
                HardwareBuffer.USAGE_GPU_COLOR_OUTPUT or HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE,
            )
            val node = RenderNode("HyperChangerFlowingBackground").apply {
                setPosition(0, 0, targetWidth, targetHeight)
            }
            val renderer = HardwareRenderer().apply {
                setSurface(reader.surface)
                setContentRoot(node)
                setOpaque(true)
            }
            imageReader = reader
            renderNode = node
            hardwareRenderer = renderer
            true
        }.getOrDefault(false)
    }

    override fun close() {
        releaseSurfaces()
    }

    private fun releaseSurfaces() {
        previousBitmap?.recycle()
        currentBitmap?.recycle()
        previousImage?.close()
        currentImage?.close()
        previousBitmap = null
        currentBitmap = null
        previousImage = null
        currentImage = null
        hardwareRenderer?.destroy()
        hardwareRenderer = null
        renderNode?.discardDisplayList()
        renderNode = null
        imageReader?.close()
        imageReader = null
        width = 0
        height = 0
    }
}

private val ABOUT_POINTS = floatArrayOf(.8f, .2f, 1f, .8f, .9f, 1f, .2f, .9f, 1f, .2f, .2f, 1f)
private val ABOUT_LIGHT_COLORS = floatArrayOf(
    .58f, .74f, 1f, 1f, 1f, .9f, .93f, 1f,
    .74f, .76f, 1f, 1f, .97f, .77f, .84f, 1f,
)
private val ABOUT_DARK_COLORS = floatArrayOf(
    .07f, .15f, .79f, .5f, .62f, .21f, .67f, .5f,
    .06f, .25f, .84f, .5f, 0f, .2f, .78f, .5f,
)

private const val ABOUT_BACKGROUND_SHADER = """
uniform float2 uResolution;
uniform float uAnimTime;
uniform float3 uPoints[4];
uniform half4 uColors[4];
uniform float uNoiseScale;
uniform float uPointOffset;
uniform float uSaturateOffset;
uniform float uLightOffset;

float hash(float2 p) {
    float3 p3 = fract(float3(p.xyx) * 0.13);
    p3 += dot(p3, p3.yzx + 3.333);
    return fract((p3.x + p3.y) * p3.z);
}
float perlin(float2 x) {
    float2 i = floor(x); float2 f = fract(x);
    float a = hash(i); float b = hash(i + float2(1.0, 0.0));
    float c = hash(i + float2(0.0, 1.0)); float d = hash(i + float2(1.0, 1.0));
    float2 u = f * f * (3.0 - 2.0 * f);
    return mix(a, b, u.x) + (c - a) * u.y * (1.0 - u.x) + (d - b) * u.x * u.y;
}
float gradientNoise(float2 uv) {
    return fract(52.9829189 * fract(dot(uv, float2(0.06711056, 0.00583715))));
}
half4 main(float2 fragCoord) {
    float2 uv = fragCoord / uResolution; uv.y = 1.0 - uv.y;
    float noiseValue = perlin(uv * uNoiseScale + float2(-uAnimTime));
    half4 color = half4(0.0);
    for (int i = 0; i < 4; i++) {
        half4 pointColor = uColors[i]; pointColor.rgb *= pointColor.a;
        float2 point = uPoints[i].xy;
        point.x += sin(uAnimTime + point.y) * uPointOffset;
        point.y += cos(uAnimTime + point.x) * uPointOffset;
        float pct = smoothstep(uPoints[i].z, 0.0, distance(uv, point));
        color.rgb = mix(color.rgb, pointColor.rgb, pct);
        color.a = mix(color.a, pointColor.a, pct);
    }
    color.rgb /= max(color.a, 0.001);
    float gray = dot(color.rgb, half3(.299, .587, .114));
    color.rgb = mix(color.rgb, half3(gray), noiseValue * uSaturateOffset);
    color.rgb += noiseValue * uLightOffset;
    color.rgb += (10.0 / 255.0) * gradientNoise(fragCoord) - (5.0 / 255.0);
    return half4(color.rgb, 1.0);
}
"""
