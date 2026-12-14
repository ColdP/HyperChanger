// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 btm_m
package btm.m.os4.systemuihook

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import android.os.PowerManager
import android.view.View
import android.view.ViewTreeObserver
import android.view.Window
import android.widget.FrameLayout
import android.widget.TextView
import btm.m.os4.systemuihook.ModuleLog as Log
import io.github.libxposed.api.XposedInterface.ExceptionMode
import io.github.libxposed.api.XposedInterface.HookBuilder
import io.github.libxposed.api.XposedModule
import java.lang.reflect.Executable
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import java.util.Collections
import java.util.WeakHashMap
import kotlin.math.ceil
import kotlin.math.roundToInt

internal class PowerMenuHooks(
    private val module: XposedModule,
    private val hookDeoptimized: (Executable) -> HookBuilder,
    private val logTag: String,
) {
    private val hookedDialogClasses = mutableSetOf<Class<*>>()
    private val hookedSliderClasses = mutableSetOf<Class<*>>()
    private val groupsByCenter = Collections.synchronizedMap(WeakHashMap<View, SliderGroup>())
    private val auxiliarySliders = Collections.synchronizedMap(WeakHashMap<View, Boolean>())

    private data class SliderGroup(
        val center: View,
        val left: FrameLayout,
        val right: FrameLayout,
        val talkbackLayout: FrameLayout,
        val preDrawListener: ViewTreeObserver.OnPreDrawListener,
    ) {
        fun all(): List<View> = listOf(center, left, right)
    }

    fun install(classLoader: ClassLoader, preferences: SharedPreferences) {
        if (!ModuleSafetyRuntime.allows(SafetySection.CONTROL_CENTER)) return

        val dialogClass = runCatching { classLoader.loadClass(DIALOG_CLASS) }.getOrNull()
        val sliderClass = runCatching { classLoader.loadClass(SLIDER_CLASS) }.getOrNull()
        if (dialogClass == null || sliderClass == null) return

        installSliderHooks(sliderClass)
        installDialogHooks(dialogClass, sliderClass, preferences)
    }

    private fun installSliderHooks(sliderClass: Class<*>) {
        synchronized(hookedSliderClasses) {
            if (sliderClass in hookedSliderClasses) return
            hookedSliderClasses.add(sliderClass)
        }

        runCatching {
            val showMethod = sliderClass.getDeclaredMethod("show", Window::class.java).apply { isAccessible = true }
            val dismissMethod = sliderClass.getDeclaredMethod("dismiss").apply { isAccessible = true }
            val dismissNoAnimMethod =
                sliderClass.getDeclaredMethod("dismissWithoutAnimation").apply { isAccessible = true }
            val startBlurMethod = sliderClass.getDeclaredMethod(
                "startBlurAnim",
                Float::class.javaPrimitiveType,
                Float::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
            ).apply { isAccessible = true }

            hookDeoptimized(showMethod).setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("power-menu:slider-show").intercept { chain ->
                    val result = chain.proceed()
                    val center = chain.thisObject as? View ?: return@intercept result
                    if (auxiliarySliders.containsKey(center)) return@intercept result
                    val window = chain.getArg(0) as? Window ?: return@intercept result
                    groupsByCenter[center]?.let { group ->
                        group.all().forEach { it.alpha = 1f }
                        runCatching { showMethod.invoke(group.left, window) }
                        runCatching { showMethod.invoke(group.right, window) }
                    }
                    result
                }

            hookDeoptimized(dismissMethod).setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("power-menu:slider-dismiss").intercept { chain ->
                    val result = chain.proceed()
                    val center = chain.thisObject as? View ?: return@intercept result
                    if (auxiliarySliders.containsKey(center)) return@intercept result
                    groupsByCenter[center]?.let { group ->
                        runCatching { dismissMethod.invoke(group.left) }
                        runCatching { dismissMethod.invoke(group.right) }
                    }
                    result
                }

            hookDeoptimized(dismissNoAnimMethod).setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("power-menu:slider-dismiss-no-anim").intercept { chain ->
                    val result = chain.proceed()
                    val center = chain.thisObject as? View ?: return@intercept result
                    if (auxiliarySliders.containsKey(center)) return@intercept result
                    groupsByCenter[center]?.let { group ->
                        runCatching { dismissNoAnimMethod.invoke(group.left) }
                        runCatching { dismissNoAnimMethod.invoke(group.right) }
                    }
                    result
                }

            hookDeoptimized(startBlurMethod).setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("power-menu:slider-blur-guard").intercept { chain ->
                    val view = chain.thisObject as? View
                    if (view != null && auxiliarySliders.containsKey(view)) {
                        return@intercept null
                    }
                    chain.proceed()
                }
        }.onFailure { error ->
            HookModuleLogger.log(module, Log.WARN, logTag, "Could not install power menu slider hooks", error)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun installDialogHooks(
        dialogClass: Class<*>,
        sliderClass: Class<*>,
        preferences: SharedPreferences,
    ) {
        synchronized(hookedDialogClasses) {
            if (dialogClass in hookedDialogClasses) return
            hookedDialogClasses.add(dialogClass)
        }

        runCatching {
            val callbackClass = sliderClass.classLoader!!.loadClass(SLIDER_CALLBACK_CLASS)
            val sliderCtor = sliderClass.getDeclaredConstructor(
                Context::class.java,
                callbackClass,
                FrameLayout::class.java,
            ).apply { isAccessible = true }

            val contextField = findField(dialogClass, "mContext")
            val talkbackLayoutField = findField(dialogClass, "mTalkbackLayout")
            val centerSliderField = findField(dialogClass, "mSliderView")
            val useMaterialField = findField(dialogClass, "mUseBionicsMaterialBackground")
            val dismissDialogMethod = runCatching {
                dialogClass.getDeclaredMethod("dismiss", Int::class.javaPrimitiveType).apply { isAccessible = true }
            }.getOrNull()

            val setUseMaterialMethod = runCatching {
                sliderClass.getDeclaredMethod("setUseMaterialBackground", Boolean::class.javaPrimitiveType)
                    .apply { isAccessible = true }
            }.getOrNull()
            val setBorderDrawableMethod = sliderClass.declaredMethods.firstOrNull {
                it.name == "setBorderDrawable" && it.parameterCount == 1
            }?.apply { isAccessible = true }

            val darkField = findField(sliderClass, "mDark")
            val rootAlphaField = findField(sliderClass, "mRootAlpha")
            val sliderWidthField = findField(sliderClass, "mSliderWidth")
            val shutdownTextField = findField(sliderClass, "mShutdownTextElement")
            val rebootTextField = findField(sliderClass, "mRebootTextElement")
            val baseElementClass = sliderClass.classLoader!!.loadClass(SLIDER_BASE_ELEMENT_CLASS)
            val elementViewField = findField(baseElementClass, "mView")
            val elementWidthField = findField(baseElementClass, "mWidth")
            val elementLeftField = findField(baseElementClass, "mLeft")

            val initViewsMethod = dialogClass.getDeclaredMethod("initViews").apply { isAccessible = true }
            val sliderViewDismissMethod =
                dialogClass.getDeclaredMethod("sliderViewDismiss").apply { isAccessible = true }

            hookDeoptimized(initViewsMethod).setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("power-menu:dialog-init-views").intercept { chain ->
                    val result = chain.proceed()
                    if (!PowerMenuSettings.isMultiFunctionEnabled(preferences)) {
                        return@intercept result
                    }

                    val dialog = chain.thisObject ?: return@intercept result
                    val context = contextField?.get(dialog) as? Context ?: return@intercept result
                    val talkbackLayout = talkbackLayoutField?.get(dialog) as? FrameLayout ?: return@intercept result
                    val centerSlider = centerSliderField?.get(dialog) as? View ?: return@intercept result
                    if (groupsByCenter.containsKey(centerSlider)) return@intercept result

                    val useMaterial = runCatching { useMaterialField?.getBoolean(dialog) ?: false }.getOrDefault(false)
                    val realDark = runCatching { darkField?.get(centerSlider) as? FrameLayout }.getOrNull()
                        ?: FrameLayout(context)

                    val leftCallback = createSliderCallback(
                        classLoader = sliderClass.classLoader!!,
                        callbackClass = callbackClass,
                        upAction = {
                            rebootWithReason(context, "recovery")
                            runCatching { dismissDialogMethod?.invoke(dialog, 2) }
                        },
                        downAction = {
                            rebootWithReason(context, "bootloader")
                            runCatching { dismissDialogMethod?.invoke(dialog, 2) }
                        },
                    )
                    val rightCallback = createSliderCallback(
                        classLoader = sliderClass.classLoader!!,
                        callbackClass = callbackClass,
                        upAction = {
                            rebootWithReason(context, "fastboot")
                            runCatching { dismissDialogMethod?.invoke(dialog, 2) }
                        },
                        downAction = {
                            rebootWithReason(context, "edl")
                            runCatching { dismissDialogMethod?.invoke(dialog, 2) }
                        },
                    )

                    val leftSlider = sliderCtor.newInstance(context, leftCallback, realDark) as FrameLayout
                    val rightSlider = sliderCtor.newInstance(context, rightCallback, realDark) as FrameLayout

                    auxiliarySliders[leftSlider] = true
                    auxiliarySliders[rightSlider] = true

                    val centerLp = centerSlider.layoutParams as? FrameLayout.LayoutParams
                        ?: return@intercept result
                    val sliderWidth = runCatching { sliderWidthField?.getInt(centerSlider) }
                        .getOrNull()?.takeIf { it > 0 }
                        ?: centerLp.width.takeIf { it > 0 }
                        ?: (96f * context.resources.displayMetrics.density).roundToInt()

                    configureExtraSlider(
                        context = context,
                        slider = leftSlider,
                        centerSlider = centerSlider,
                        sliderWidth = sliderWidth,
                        useMaterial = useMaterial,
                        setUseMaterialMethod = setUseMaterialMethod,
                        setBorderDrawableMethod = setBorderDrawableMethod,
                        topLabel = "Recovery",
                        bottomLabel = "Fastboot",
                        shutdownTextField = shutdownTextField,
                        rebootTextField = rebootTextField,
                        elementViewField = elementViewField,
                        elementWidthField = elementWidthField,
                        elementLeftField = elementLeftField,
                    )
                    configureExtraSlider(
                        context = context,
                        slider = rightSlider,
                        centerSlider = centerSlider,
                        sliderWidth = sliderWidth,
                        useMaterial = useMaterial,
                        setUseMaterialMethod = setUseMaterialMethod,
                        setBorderDrawableMethod = setBorderDrawableMethod,
                        topLabel = "Fastbootd",
                        bottomLabel = "EDL",
                        shutdownTextField = shutdownTextField,
                        rebootTextField = rebootTextField,
                        elementViewField = elementViewField,
                        elementWidthField = elementWidthField,
                        elementLeftField = elementLeftField,
                    )

                    val preDrawListener = ViewTreeObserver.OnPreDrawListener {
                        val darkAlpha = realDark.alpha
                        if (darkAlpha <= 0.01f) {
                            if (centerSlider.alpha != 1f) centerSlider.alpha = 1f
                            if (leftSlider.alpha != 1f) leftSlider.alpha = 1f
                            if (rightSlider.alpha != 1f) rightSlider.alpha = 1f
                        } else if (rootAlphaField != null) {
                            val cAlpha = runCatching { rootAlphaField.getFloat(centerSlider) }.getOrDefault(0f)
                            val lAlpha = runCatching { rootAlphaField.getFloat(leftSlider) }.getOrDefault(0f)
                            val rAlpha = runCatching { rootAlphaField.getFloat(rightSlider) }.getOrDefault(0f)
                            val active = when {
                                lAlpha >= cAlpha && lAlpha >= rAlpha && lAlpha > 0.01f -> leftSlider
                                rAlpha >= cAlpha && rAlpha >= lAlpha && rAlpha > 0.01f -> rightSlider
                                cAlpha > 0.01f -> centerSlider
                                else -> null
                            }
                            if (active != null) {
                                val otherAlpha = (1f - darkAlpha * 1.5f).coerceIn(0f, 1f)
                                if (active !== centerSlider && centerSlider.alpha != otherAlpha) {
                                    centerSlider.alpha = otherAlpha
                                }
                                if (active !== leftSlider && leftSlider.alpha != otherAlpha) {
                                    leftSlider.alpha = otherAlpha
                                }
                                if (active !== rightSlider && rightSlider.alpha != otherAlpha) {
                                    rightSlider.alpha = otherAlpha
                                }
                            }
                        }
                        true
                    }

                    val group = SliderGroup(
                        center = centerSlider,
                        left = leftSlider,
                        right = rightSlider,
                        talkbackLayout = talkbackLayout,
                        preDrawListener = preDrawListener,
                    )
                    groupsByCenter[centerSlider] = group

                    val leftLp = FrameLayout.LayoutParams(centerLp)
                    val rightLp = FrameLayout.LayoutParams(centerLp)
                    talkbackLayout.addView(leftSlider, leftLp)
                    talkbackLayout.addView(rightSlider, rightLp)
                    talkbackLayout.viewTreeObserver.addOnPreDrawListener(preDrawListener)

                    applyHorizontalPlacement(context, talkbackLayout, centerSlider, leftSlider, rightSlider, sliderWidth)
                    centerSlider.addOnLayoutChangeListener { _, left, top, right, bottom, _, _, _, _ ->
                        val currentWidth = (right - left).takeIf { it > 0 } ?: sliderWidth
                        applyHorizontalPlacement(context, talkbackLayout, centerSlider, leftSlider, rightSlider, currentWidth)
                        if (bottom > top) {
                            alignVerticalBounds(leftSlider, top, bottom)
                            alignVerticalBounds(rightSlider, top, bottom)
                        }
                    }

                    result
                }

            hookDeoptimized(sliderViewDismissMethod).setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("power-menu:dialog-dismiss-cleanup").intercept { chain ->
                    val dialog = chain.thisObject
                    val centerSlider = runCatching { dialog?.let { centerSliderField?.get(it) as? View } }.getOrNull()
                    if (centerSlider != null) {
                        groupsByCenter.remove(centerSlider)?.let { group ->
                            runCatching {
                                val vto = group.talkbackLayout.viewTreeObserver
                                if (vto.isAlive) {
                                    vto.removeOnPreDrawListener(group.preDrawListener)
                                }
                            }
                            auxiliarySliders.remove(group.left)
                            auxiliarySliders.remove(group.right)
                        }
                    }
                    chain.proceed()
                }

            HookModuleLogger.log(module, Log.INFO, logTag, "Installed power menu multi-function hooks")
        }.onFailure { error ->
            HookModuleLogger.log(module, Log.WARN, logTag, "Could not install power menu dialog hooks", error)
        }
    }

    private fun applyHorizontalPlacement(
        context: Context,
        talkbackLayout: View,
        centerSlider: View,
        leftSlider: View,
        rightSlider: View,
        sliderWidth: Int,
    ) {
        val density = context.resources.displayMetrics.density
        val parentWidth = talkbackLayout.width.takeIf { it > 0 }
            ?: context.resources.displayMetrics.widthPixels
        val centerLeft = if (centerSlider.width > 0) centerSlider.left else (parentWidth - sliderWidth) / 2
        val desiredGap = (sliderWidth * 0.28f).roundToInt()
            .coerceIn((8f * density).roundToInt(), (28f * density).roundToInt())
        val outerMargin = (12f * density).roundToInt()
        val minGap = (4f * density).roundToInt()
        val maxGapLeft = (centerLeft - outerMargin - sliderWidth).coerceAtLeast(minGap)
        val maxGapRight = (parentWidth - (centerLeft + sliderWidth) - outerMargin - sliderWidth).coerceAtLeast(minGap)
        val gap = desiredGap.coerceAtMost(minOf(maxGapLeft, maxGapRight))
        val offset = (sliderWidth + gap).toFloat()

        if (leftSlider.translationX != -offset) {
            leftSlider.translationX = -offset
        }
        if (rightSlider.translationX != offset) {
            rightSlider.translationX = offset
        }
    }

    private fun alignVerticalBounds(slider: View, top: Int, bottom: Int) {
        if (slider.top != top || slider.bottom != bottom) {
            slider.layout(slider.left, top, slider.right, bottom)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun configureExtraSlider(
        context: Context,
        slider: FrameLayout,
        centerSlider: View,
        sliderWidth: Int,
        useMaterial: Boolean,
        setUseMaterialMethod: Method?,
        setBorderDrawableMethod: Method?,
        topLabel: String,
        bottomLabel: String,
        shutdownTextField: Field?,
        rebootTextField: Field?,
        elementViewField: Field?,
        elementWidthField: Field?,
        elementLeftField: Field?,
    ) {
        slider.clipChildren = false
        slider.clipToPadding = false
        runCatching { setUseMaterialMethod?.invoke(slider, useMaterial) }

        val clonedBg = centerSlider.background?.constantState?.newDrawable(context.resources)?.mutate()
        if (clonedBg != null) {
            clonedBg.alpha = 0
            slider.background = clonedBg
        }

        if (useMaterial && setBorderDrawableMethod != null) {
            applyBorderDrawable(context, slider, setBorderDrawableMethod)
        }

        slider.setOnTouchListener { _, _ -> true }

        updateTextElement(
            element = shutdownTextField?.get(slider),
            label = topLabel,
            sliderWidth = sliderWidth,
            elementViewField = elementViewField,
            elementWidthField = elementWidthField,
            elementLeftField = elementLeftField,
        )
        updateTextElement(
            element = rebootTextField?.get(slider),
            label = bottomLabel,
            sliderWidth = sliderWidth,
            elementViewField = elementViewField,
            elementWidthField = elementWidthField,
            elementLeftField = elementLeftField,
        )
    }

    private fun updateTextElement(
        element: Any?,
        label: String,
        sliderWidth: Int,
        elementViewField: Field?,
        elementWidthField: Field?,
        elementLeftField: Field?,
    ) {
        if (element == null) return
        runCatching {
            val textView = elementViewField?.get(element) as? TextView ?: return
            textView.isSingleLine = true
            textView.text = label
            val textWidth = ceil(textView.paint.measureText(label).toDouble()).toInt() + 2
            elementWidthField?.setInt(element, textWidth)
            elementLeftField?.setInt(element, (sliderWidth - textWidth) / 2)
        }
    }

    private fun applyBorderDrawable(
        context: Context,
        slider: FrameLayout,
        setBorderDrawableMethod: Method,
    ) {
        runCatching {
            val loader = slider.javaClass.classLoader ?: return
            val utilClass = loader.loadClass(GLOBAL_ACTIONS_UTIL_CLASS)
            val res = context.resources
            val pkg = context.packageName
            val arrayId = res.getIdentifier("slider_border_gradient_colors", "array", pkg)
            val widthId = res.getIdentifier("slider_border_width", "dimen", pkg)
            val radiusId = res.getIdentifier("slider_border_radius", "dimen", pkg)
            val colorBgId = res.getIdentifier("color_progress_bg", "color", pkg)
                .takeIf { it != 0 }
                ?: runCatching {
                    loader.loadClass("miui.systemui.quicksettings.common.R\$color")
                        .getField("color_progress_bg")
                        .getInt(null)
                }.getOrDefault(0)
            if (arrayId == 0 || widthId == 0 || radiusId == 0 || colorBgId == 0) return

            val getColorArray = utilClass.getDeclaredMethod(
                "getColorArray",
                android.content.res.Resources::class.java,
                Int::class.javaPrimitiveType,
            ).apply { isAccessible = true }
            val colors = getColorArray.invoke(null, res, arrayId) as? IntArray ?: return

            val addBorder = utilClass.getDeclaredMethod(
                "addBorder",
                View::class.java,
                Int::class.javaPrimitiveType,
                IntArray::class.java,
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
            ).apply { isAccessible = true }
            val border = addBorder.invoke(null, slider, colorBgId, colors, widthId, radiusId) ?: return
            runCatching {
                border.javaClass.getMethod("setAlpha", Int::class.javaPrimitiveType).invoke(border, 0)
            }
            setBorderDrawableMethod.invoke(slider, border)
        }
    }

    private fun createSliderCallback(
        classLoader: ClassLoader,
        callbackClass: Class<*>,
        upAction: () -> Unit,
        downAction: () -> Unit,
    ): Any = Proxy.newProxyInstance(classLoader, arrayOf(callbackClass)) { proxy, method, args ->
        when (method.name) {
            "action" -> {
                val mode = (args?.getOrNull(0) as? Int) ?: -1
                when (mode) {
                    0 -> upAction()
                    1 -> downAction()
                }
                null
            }
            "onConfigChanged", "sliderViewDismiss", "textViewAlphaAnimator" -> null
            "equals" -> proxy === args?.getOrNull(0)
            "hashCode" -> System.identityHashCode(proxy)
            "toString" -> "PowerMenuExtraSliderCallback@${System.identityHashCode(proxy)}"
            else -> null
        }
    }

    private fun rebootWithReason(context: Context, reason: String) {
        Thread {
            val powerRebootOk = runCatching {
                val pm = context.getSystemService(PowerManager::class.java)
                if (pm != null) {
                    pm.reboot(reason)
                    true
                } else {
                    false
                }
            }.getOrDefault(false)
            if (!powerRebootOk) {
                runCatching {
                    ProcessBuilder("su", "-c", "reboot $reason")
                        .redirectErrorStream(true)
                        .start()
                }
                if (reason == "edl") {
                    runCatching {
                        ProcessBuilder("su", "-c", "setprop sys.powerctl reboot,edl")
                            .redirectErrorStream(true)
                            .start()
                    }
                }
            }
        }.start()
    }

    private fun findField(clazz: Class<*>, name: String): Field? {
        var current: Class<*>? = clazz
        while (current != null) {
            runCatching {
                return current.getDeclaredField(name).apply { isAccessible = true }
            }
            current = current.superclass
        }
        return null
    }

    private companion object {
        private const val DIALOG_CLASS = "com.android.systemui.miui.globalactions.MiuiGlobalActionsDialog"
        private const val SLIDER_CLASS = "com.android.systemui.miui.globalactions.SliderView"
        private const val SLIDER_CALLBACK_CLASS = "com.android.systemui.miui.globalactions.SliderView\$Callback"
        private const val SLIDER_BASE_ELEMENT_CLASS = "com.android.systemui.miui.globalactions.SliderView\$BaseElement"
        private const val GLOBAL_ACTIONS_UTIL_CLASS = "com.android.systemui.miui.globalactions.Util"
    }
}
