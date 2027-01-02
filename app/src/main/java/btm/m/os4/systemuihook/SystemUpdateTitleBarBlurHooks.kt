// SPDX-License-Identifier: MIT
// Adapted from SettingsTitleBarBlurHooks.kt (HyperBackground 1.4.5-beta2, DynamicActionBarHook.kt)
// Modifications Copyright 2026 btm_m: System Updater (com.android.updater) scope,
// R8-resilient split bar detection, custom scroll-alpha bridge for SystemUpdateUiHook,
// 114% gradient blur height and failure recovery.
package btm.m.os4.systemuihook

import android.content.SharedPreferences
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import btm.m.os4.systemuihook.ModuleLog as Log
import io.github.libxposed.api.XposedInterface.ExceptionMode
import io.github.libxposed.api.XposedInterface.HookBuilder
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface.PackageLoadedParam
import org.luckypray.dexkit.DexKitBridge
import java.io.File
import java.lang.reflect.Executable
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.util.Collections
import java.util.WeakHashMap
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Progressive gradient blur for the top MIUIX `ActionBarContainer` inside `com.android.updater`.
 *
 * Works both standalone on the stock HyperOS System Updater screen (following the native overlay
 * mask animation discovered via DexKit) and cooperatively when `SystemUpdateUiHook` is active
 * underneath the native system title bar (driven by the custom ScrollView's scroll progress).
 */
internal class SystemUpdateTitleBarBlurHooks(
    private val module: XposedModule,
    private val hookDeoptimized: (Executable) -> HookBuilder,
) {
    private data class State(
        val blur: View,
        var original: Drawable? = null,
        var cleared: Boolean = false,
        var lastRadius: Float = -1f,
        var lastHeight: Int = -1,
        var lastAlpha: Float = 0f,
        var originalClipChildren: Boolean? = null,
        var failed: Boolean = false,
        var retroLog: Boolean = false,
        var customScrollAlpha: Float? = null,
        var keepTransparent: Boolean = false,
    )

    private data class DiscoveredMask(
        val painter: Method,
        val alphaField: Field,
    )

    private val owned = Collections.synchronizedMap(WeakHashMap<ViewGroup, State>())
    private var installed = false
    private lateinit var preferences: SharedPreferences
    @Volatile private var maskAlpha: Field? = null
    @Volatile private var painterIsDraw: Boolean = false
    private var isSplitField: Field? = null
    private lateinit var getPrimary: Method
    private lateinit var setPrimary: Method
    private lateinit var setType: Method
    private lateinit var setMode: Method
    private lateinit var setViewMode: Method
    private lateinit var setGradient: Method

    fun install(param: PackageLoadedParam, prefs: SharedPreferences) {
        if (installed || param.packageName != UPDATER_PACKAGE) return
        val blurEnabled = readSystemUpdateTitleBarBlurSettings(prefs).enabled
        val customUiEnabled = readSystemUpdateUiSettings(prefs).isActive
        val automatic = blurEnabled || (customUiEnabled && !readUpdaterRetro(prefs).enabled)
        if (!automatic && !readUpdaterRetro(prefs).enabled) return

        val loader = param.defaultClassLoader
        val type = loader.loadClass(BAR)
        // Resolve unobfuscated MIUIX / View methods before registering hooks.
        isSplitField = runCatching { type.getDeclaredField("mIsSplit").apply { isAccessible = true } }.getOrNull()
        setType = View::class.java.getMethod("setMiBackgroundBlurType", Int::class.javaPrimitiveType)
        setMode = View::class.java.getMethod("setMiBackgroundBlurMode", Int::class.javaPrimitiveType)
        setViewMode = View::class.java.getMethod("setMiViewBlurMode", Int::class.javaPrimitiveType)
        setGradient = View::class.java.getMethod("setBackgroundGradientBlurParams", FloatArray::class.java, Int::class.javaPrimitiveType)
        getPrimary = type.getMethod("getPrimaryBackground")
        setPrimary = type.getMethod("setPrimaryBackground", Drawable::class.java)
        val draw = type.getDeclaredMethod("onDraw", Canvas::class.java).apply { isAccessible = true }
        val inflate = type.getDeclaredMethod("onFinishInflate").apply { isAccessible = true }
        val layout = type.getDeclaredMethod(
            "onLayout",
            Boolean::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
        ).apply { isAccessible = true }

        val apk = param.applicationInfo.sourceDir
        val cacheFile = resolveCacheFile(param)
        val fingerprint = apkFingerprint(apk)
        val cached = loadCachedMask(cacheFile, fingerprint, type)
        preferences = prefs
        installed = true

        hookDeoptimized(draw).setExceptionMode(ExceptionMode.PROTECTIVE)
            .setId("hyperchanger:updater-titlebar:draw").intercept { chain ->
                val bar = chain.thisObject as? ViewGroup
                if (automatic && bar != null && !isSplitBar(bar)) {
                    ensure(bar)
                }
                val state = bar?.let { owned[it] }
                val alphaField = maskAlpha
                if (bar != null && state != null) {
                    try {
                        update(bar, state, alphaField)
                    } catch (error: Throwable) {
                        state.failed = true
                        restore(bar, state)
                        HookModuleLogger.log(module, Log.WARN, TAG, "Keeping native Updater title bar", error)
                    }
                }
                if (painterIsDraw && alphaField != null && bar != null && state?.cleared == true && !state.failed) {
                    val original = alphaField.getFloat(bar)
                    try {
                        alphaField.setFloat(bar, 0f)
                        chain.proceed()
                    } finally {
                        alphaField.setFloat(bar, original)
                    }
                } else {
                    chain.proceed()
                }
            }

        hookDeoptimized(inflate).setExceptionMode(ExceptionMode.PROTECTIVE)
            .setId("hyperchanger:updater-titlebar:inflate").intercept { chain ->
                val result = chain.proceed()
                (chain.thisObject as? ViewGroup)?.let { bar ->
                    if (automatic && !isSplitBar(bar)) ensure(bar)
                }
                result
            }

        hookDeoptimized(layout).setExceptionMode(ExceptionMode.PROTECTIVE)
            .setId("hyperchanger:updater-titlebar:layout").intercept { chain ->
                val result = chain.proceed()
                (chain.thisObject as? ViewGroup)?.let { bar ->
                    owned[bar]?.blur?.layout(0, 0, bar.width, gradientHeight(bar))
                }
                result
            }

        if (cached != null) {
            activateMask(cached, draw)
            HookModuleLogger.log(
                module,
                Log.INFO,
                TAG,
                "Installed Updater title bar gradient blur (cached): mask=${cached.painter.name}, alpha=${cached.alphaField.name}",
            )
        } else {
            Thread({
                runCatching {
                    val discovered = discoverMask(type, loader, apk)
                    saveCachedMask(cacheFile, fingerprint, discovered)
                    activateMask(discovered, draw)
                    synchronized(owned) { owned.keys.toList() }.forEach { bar ->
                        bar.post { bar.invalidate() }
                    }
                    HookModuleLogger.log(
                        module,
                        Log.INFO,
                        TAG,
                        "Installed Updater title bar gradient blur: mask=${discovered.painter.name}, alpha=${discovered.alphaField.name}",
                    )
                }.onFailure { error ->
                    HookModuleLogger.log(module, Log.WARN, TAG, "Could not resolve Updater title bar mask", error)
                }
            }, "hc-updater-titlebar-dexkit").apply { isDaemon = true }.start()
        }
    }

    /**
     * Bridges scroll progress from `SystemUpdateUiHook`'s custom ScrollView into the native
     * `ActionBarContainer` gradient blur layer. Pass `null` when detaching to hand control back
     * to the native MIUIX scroll mask animation.
     */
    fun setCustomScrollState(bar: ViewGroup, keepTransparent: Boolean, scrollAlpha: Float?, retroLog: Boolean = false) {
        if (!installed || isSplitBar(bar)) return
        ensure(bar)
        val state = owned[bar] ?: return
        val normalizedAlpha = scrollAlpha?.coerceIn(0f, 1f)
        if (state.retroLog == retroLog && state.keepTransparent == keepTransparent && state.customScrollAlpha == normalizedAlpha) {
            return
        }
        state.retroLog = retroLog
        state.keepTransparent = keepTransparent
        state.customScrollAlpha = normalizedAlpha
        try {
            update(bar, state, maskAlpha)
            if (bar.width > 0 && bar.height > 0) {
                state.blur.layout(0, 0, bar.width, gradientHeight(bar))
            }
            bar.invalidate()
        } catch (error: Throwable) {
            state.failed = true
            restore(bar, state)
            HookModuleLogger.log(module, Log.WARN, TAG, "Keeping native Updater title bar on custom scroll", error)
        }
    }

    fun releaseRetroLog(bar: ViewGroup) {
        val state = owned[bar]?.takeIf { it.retroLog } ?: return
        owned.remove(bar)
        restore(bar, state)
        bar.removeView(state.blur)
    }

    fun isBlurEnabled(): Boolean =
        installed && readSystemUpdateTitleBarBlurSettings(preferences).enabled

    private fun activateMask(mask: DiscoveredMask, draw: Method) {
        if (mask.painter != draw) {
            hookDeoptimized(mask.painter).setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("hyperchanger:updater-titlebar:mask").intercept { chain ->
                    val state = (chain.thisObject as? ViewGroup)?.let { owned[it] }
                    if (state?.cleared == true && !state.failed) null else chain.proceed()
                }
        }
        painterIsDraw = mask.painter == draw
        maskAlpha = mask.alphaField
    }

    private fun isSplitBar(bar: ViewGroup): Boolean {
        isSplitField?.let { field ->
            val split = runCatching { field.getBoolean(bar) }.getOrNull()
            if (split != null) return split
        }
        if (bar.id != View.NO_ID) {
            val entryName = runCatching { bar.resources.getResourceEntryName(bar.id) }.getOrNull()
            if (entryName == "split_action_bar") return true
            if (entryName == "action_bar_container") return false
        }
        val lp = bar.layoutParams as? FrameLayout.LayoutParams
        if (lp != null && (lp.gravity and Gravity.VERTICAL_GRAVITY_MASK) == Gravity.BOTTOM) {
            return true
        }
        return false
    }

    private fun resolveCacheFile(param: PackageLoadedParam): File? {
        val base = param.applicationInfo.deviceProtectedDataDir?.takeIf { it.isNotEmpty() }
            ?: param.applicationInfo.dataDir?.takeIf { it.isNotEmpty() }
            ?: return null
        return File(File(base, "cache"), CACHE_FILE_NAME)
    }

    private fun apkFingerprint(apk: String): String {
        val file = File(apk)
        return "$apk|${file.length()}|${file.lastModified()}"
    }

    private fun loadCachedMask(cacheFile: File?, fingerprint: String, type: Class<*>): DiscoveredMask? {
        if (cacheFile == null || !cacheFile.isFile) return null
        return runCatching {
            val lines = cacheFile.readLines()
            if (lines.size < 3 || lines[0] != fingerprint) return null
            val painterName = lines[1].trim()
            val alphaName = lines[2].trim()
            if (painterName.isEmpty() || alphaName.isEmpty()) return null
            val painter = type.getDeclaredMethod(painterName, Canvas::class.java).apply { isAccessible = true }
            if (painter.returnType != Void.TYPE) return null
            val alphaField = type.getDeclaredField(alphaName).apply { isAccessible = true }
            if (alphaField.type != Float::class.javaPrimitiveType) return null
            DiscoveredMask(painter, alphaField)
        }.getOrNull()
    }

    private fun saveCachedMask(cacheFile: File?, fingerprint: String, mask: DiscoveredMask) {
        if (cacheFile == null) return
        runCatching {
            cacheFile.parentFile?.mkdirs()
            val temp = File(cacheFile.parentFile, "${cacheFile.name}.tmp")
            temp.writeText("$fingerprint\n${mask.painter.name}\n${mask.alphaField.name}\n")
            if (!temp.renameTo(cacheFile)) {
                cacheFile.writeText("$fingerprint\n${mask.painter.name}\n${mask.alphaField.name}\n")
                temp.delete()
            }
        }
    }

    private fun discoverMask(type: Class<*>, loader: ClassLoader, apk: String): DiscoveredMask {
        System.loadLibrary("dexkit")
        DexKitBridge.create(apk).use { bridge ->
            val data = requireNotNull(bridge.getClassData(type))
            val painter = data.methods.filter { method ->
                method.returnTypeName == "void" && method.paramTypeNames == listOf("android.graphics.Canvas") &&
                    method.invokes.any { it.className == "android.graphics.Canvas" && it.name == "drawPath" } &&
                    method.invokes.any { it.className == BAR && it.name == "getCollapsedHeight" }
            }.singleOrNull() ?: error("Updater action bar mask is ambiguous")
            val field = painter.usingFields.map { it.field }.filter { field ->
                field.className == BAR && field.typeName == "float" && field.writers.any { writer ->
                    writer.invokes.any { it.className == "android.animation.ValueAnimator" && it.name == "getAnimatedValue" }
                }
            }.distinctBy { it.descriptor }.singleOrNull() ?: error("Updater action bar mask alpha is ambiguous")
            val alphaField = field.getFieldInstance(loader).apply { isAccessible = true }
            val painterMethod = painter.getMethodInstance(loader).apply { isAccessible = true }
            return DiscoveredMask(painterMethod, alphaField)
        }
    }

    private fun ensure(bar: ViewGroup) {
        if (owned.containsKey(bar)) return
        val child = View(bar.context).apply {
            isClickable = false
            isFocusable = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            visibility = View.INVISIBLE
        }
        bar.addView(child, 0, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        owned[bar] = State(child)
    }

    private fun update(bar: ViewGroup, state: State, alphaField: Field?) {
        if (state.failed) return
        val blurEnabled = state.retroLog || readSystemUpdateTitleBarBlurSettings(preferences).enabled
        val customAlpha = state.customScrollAlpha
        val keepTransparent = state.keepTransparent

        if (!blurEnabled && !keepTransparent) {
            restore(bar, state)
            return
        }

        // In standalone mode (without custom UI scroll alpha), wait for DexKit mask discovery before mutating the bar.
        if (customAlpha == null && alphaField == null && !keepTransparent) {
            return
        }

        if (!state.cleared) {
            state.original = getPrimary.invoke(bar) as? Drawable
            state.cleared = true
        }
        if (getPrimary.invoke(bar) != null) setPrimary.invoke(bar, null)

        if (!blurEnabled) {
            // Custom UI active with progressive blur turned OFF: keep native bar transparent without blur.
            hide(state)
            return
        }

        // Extend only the blur surface to 114%, preserving the title bar's measured height and content.
        if (state.originalClipChildren == null) state.originalClipChildren = bar.clipChildren
        bar.clipChildren = false

        val radius = min(10f * bar.resources.displayMetrics.density, bar.height * 0.5f)
        val height = gradientHeight(bar)
        val alpha = (customAlpha ?: alphaField?.getFloat(bar) ?: 0f).coerceIn(0f, 1f)
        if (radius <= 0f || bar.height <= 0) {
            hide(state)
            return
        }
        if (alpha <= 0f) {
            if (state.lastAlpha != 0f) {
                state.blur.alpha = 0f
                state.lastAlpha = 0f
            }
            return
        }
        if (state.blur.width != bar.width || state.blur.height != height) {
            state.blur.layout(0, 0, bar.width, height)
        }
        if (state.lastRadius != radius || state.lastHeight != height) {
            setMode.invoke(state.blur, 1)
            setViewMode.invoke(state.blur, 1)
            setType.invoke(state.blur, 2)
            setGradient.invoke(state.blur, floatArrayOf(0f, 0f, radius, 0f, height.toFloat(), 0f), 1)
            state.lastRadius = radius
            state.lastHeight = height
        }
        if (state.lastAlpha != alpha) {
            state.blur.alpha = alpha
            state.lastAlpha = alpha
        }
        state.blur.visibility = View.VISIBLE
    }

    private fun restore(bar: ViewGroup, state: State) {
        if (state.cleared) {
            if (getPrimary.invoke(bar) == null) setPrimary.invoke(bar, state.original)
            state.cleared = false
            state.original = null
        }
        hide(state)
        state.originalClipChildren?.let {
            bar.clipChildren = it
            state.originalClipChildren = null
        }
    }

    private fun gradientHeight(bar: ViewGroup): Int = (bar.height * 1.14f).roundToInt()

    private fun hide(state: State) {
        state.blur.visibility = View.INVISIBLE
        if (state.lastRadius >= 0f || state.failed) {
            runCatching { setType.invoke(state.blur, 0) }
            runCatching { setViewMode.invoke(state.blur, 0) }
            runCatching { setMode.invoke(state.blur, 0) }
        }
        state.lastRadius = -1f
        state.lastHeight = -1
        state.lastAlpha = 0f
    }

    private companion object {
        const val UPDATER_PACKAGE = "com.android.updater"
        const val BAR = "miuix.appcompat.internal.app.widget.ActionBarContainer"
        const val TAG = "UpdaterTitleBarBlur"
        const val CACHE_FILE_NAME = "hyperchanger_updater_titlebar_mask_v1.cache"
    }
}
