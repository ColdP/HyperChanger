// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 btm_m
package btm.m.os4.systemuihook

import android.content.Context
import android.content.SharedPreferences
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.provider.Settings
import android.util.TypedValue
import btm.m.os4.systemuihook.ModuleLog as Log
import io.github.libxposed.api.XposedInterface.ExceptionMode
import io.github.libxposed.api.XposedModule
import java.lang.reflect.Proxy
import java.util.Locale
import java.util.WeakHashMap

/**
 * Injects OS 4.100's "双卡信号塔样式" (Dual-SIM signal style) DropDownPreference into
 * System Settings -> IconDisplayCustomizationSettings ("图标显示自定义" -> "系统状态")
 * when HyperChanger's stacked signal is enabled in System Implementation mode.
 *
 * Reads and writes the official OS 4.100 system key:
 *   Settings.System "status_bar_mobile_stacked_style" (0 = tiled side-by-side, 1 = stacked)
 */
internal class Os4100StackedSignalSettingsHook(
    private val module: XposedModule,
    private val logTag: String,
) {
    private val injectedPrefs = WeakHashMap<Any, Any>()

    fun install(classLoader: ClassLoader, preferences: SharedPreferences) {
        if (!ModuleSafetyRuntime.allows(SafetySection.SETTINGS)) return
        runCatching {
            val fragmentClass = classLoader.loadClass(ICON_DISPLAY_CUSTOMIZATION_CLASS)
            val onCreate = fragmentClass.getDeclaredMethod("onCreate", Bundle::class.java)
            module.hook(onCreate)
                .setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("os4100-stacked-signal-settings:onCreate")
                .intercept { chain ->
                    val result = chain.proceed()
                    if (isSystemStackedSignalSelected(preferences)) {
                        injectOrUpdatePreference(chain.thisObject, classLoader)
                    }
                    result
                }

            val onResume = fragmentClass.getDeclaredMethod("onResume")
            module.hook(onResume)
                .setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("os4100-stacked-signal-settings:onResume")
                .intercept { chain ->
                    val result = chain.proceed()
                    if (isSystemStackedSignalSelected(preferences)) {
                        injectOrUpdatePreference(chain.thisObject, classLoader)
                    } else {
                        removeInjectedPreference(chain.thisObject)
                    }
                    result
                }

            HookModuleLogger.log(
                module,
                Log.INFO,
                logTag,
                "Installed OS4.100 stacked signal Settings dropdown hook",
            )
        }.onFailure { error ->
            HookModuleLogger.log(
                module,
                Log.WARN,
                logTag,
                "Could not install OS4.100 stacked signal Settings hook",
                error,
            )
        }
    }

    private fun injectOrUpdatePreference(fragment: Any?, classLoader: ClassLoader) {
        fragment ?: return
        runCatching {
            val context = fragment.javaClass.getMethod("getContext").invoke(fragment) as? Context ?: return
            val prefScreen = fragment.javaClass.getMethod("getPreferenceScreen").invoke(fragment) ?: return
            val findPref = prefScreen.javaClass.getMethod("findPreference", CharSequence::class.java)
            // If ROM already natively provides mobile_signal_style (e.g. OS4.100+), leave native UI intact.
            val existingNative = findPref.invoke(prefScreen, PREF_KEY_MOBILE_SIGNAL_STYLE)
            val previouslyInjected = synchronized(injectedPrefs) { injectedPrefs[fragment] }
            if (existingNative != null && existingNative !== previouslyInjected) {
                return
            }

            val systemStateCategory = findPref.invoke(prefScreen, "settings_system_state") ?: return
            val currentStyle = readSystemStackedStyle(context)
            val nightMode = (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                Configuration.UI_MODE_NIGHT_YES

            val pref = previouslyInjected ?: createDropDownPreference(
                fragment = fragment,
                context = context,
                classLoader = classLoader,
                nightMode = nightMode,
            )?.also { created ->
                // Place at the very top of "系统状态" above "实时网速", matching OS 4.100.
                runCatching {
                    created.javaClass.getMethod("setOrder", Int::class.javaPrimitiveType).invoke(created, -1)
                }
                systemStateCategory.javaClass
                    .getMethod("addPreference", classLoader.loadClass("androidx.preference.Preference"))
                    .invoke(systemStateCategory, created)
                synchronized(injectedPrefs) { injectedPrefs[fragment] = created }
            } ?: return

            syncPreferenceState(pref, context, currentStyle, nightMode)
        }.onFailure { error ->
            HookModuleLogger.log(
                module,
                Log.WARN,
                logTag,
                "Failed to inject stacked signal preference into IconDisplayCustomizationSettings",
                error,
            )
        }
    }

    private fun removeInjectedPreference(fragment: Any?) {
        fragment ?: return
        val pref = synchronized(injectedPrefs) { injectedPrefs.remove(fragment) } ?: return
        runCatching {
            val prefScreen = fragment.javaClass.getMethod("getPreferenceScreen").invoke(fragment) ?: return
            val findPref = prefScreen.javaClass.getMethod("findPreference", CharSequence::class.java)
            val systemStateCategory = findPref.invoke(prefScreen, "settings_system_state") ?: return
            val prefBaseClass = pref.javaClass.classLoader!!.loadClass("androidx.preference.Preference")
            systemStateCategory.javaClass.getMethod("removePreference", prefBaseClass)
                .invoke(systemStateCategory, pref)
        }
    }

    private fun createDropDownPreference(
        fragment: Any,
        context: Context,
        classLoader: ClassLoader,
        nightMode: Boolean,
    ): Any? {
        val dropDownClass = classLoader.loadClass("miuix.preference.DropDownPreference")
        val pref = dropDownClass.getConstructor(Context::class.java).newInstance(context)

        dropDownClass.getMethod("setKey", String::class.java).invoke(pref, PREF_KEY_MOBILE_SIGNAL_STYLE)
        dropDownClass.getMethod("setPersistent", Boolean::class.javaPrimitiveType).invoke(pref, false)
        dropDownClass.getMethod("setTitle", CharSequence::class.java).invoke(pref, resolveLocalizedTitle(context))

        val entries = resolveLocalizedEntries(context)
        dropDownClass.getMethod("setEntries", Array<CharSequence>::class.java).invoke(pref, entries)
        dropDownClass.getMethod("setEntryValues", Array<CharSequence>::class.java)
            .invoke(pref, arrayOf<CharSequence>("0", "1"))

        val popupIcons = arrayOf<Drawable>(
            SignalStylePopupDrawable(context, stacked = false, nightMode = nightMode),
            SignalStylePopupDrawable(context, stacked = true, nightMode = nightMode),
        )
        runCatching {
            dropDownClass.getMethod("setEntryIcons", Array<Drawable>::class.java).invoke(pref, popupIcons)
        }
        runCatching {
            dropDownClass.getMethod("setIconOnlyEnabled", Boolean::class.javaPrimitiveType).invoke(pref, true)
        }

        val listenerInterface = classLoader.loadClass("androidx.preference.Preference\$OnPreferenceChangeListener")
        val listener = Proxy.newProxyInstance(
            classLoader,
            arrayOf(listenerInterface),
        ) { _, method, args ->
            if (method.name == "onPreferenceChange" && args != null && args.size >= 2) {
                val newValue = (args[1]?.toString()?.toIntOrNull() ?: 0).coerceIn(0, 1)
                val ctx = runCatching {
                    fragment.javaClass.getMethod("getContext").invoke(fragment) as? Context
                }.getOrNull() ?: context
                runCatching {
                    Settings.System.putInt(ctx.contentResolver, SYSTEM_STACKED_STYLE_KEY, newValue)
                }
                val isNight = (ctx.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                    Configuration.UI_MODE_NIGHT_YES
                syncPreferenceState(pref, ctx, newValue, isNight)
                true
            } else {
                false
            }
        }
        dropDownClass.getMethod("setOnPreferenceChangeListener", listenerInterface).invoke(pref, listener)
        return pref
    }

    private fun syncPreferenceState(pref: Any, context: Context, style: Int, nightMode: Boolean) {
        val index = if (style == 1) 1 else 0
        runCatching {
            pref.javaClass.getMethod("setValueIndex", Int::class.javaPrimitiveType).invoke(pref, index)
        }
        runCatching {
            pref.javaClass.getMethod("setIcon", Drawable::class.java).invoke(
                pref,
                SignalStyleTileIconDrawable(context, stacked = index == 1, nightMode = nightMode),
            )
        }
        runCatching {
            val popupIcons = arrayOf<Drawable>(
                SignalStylePopupDrawable(context, stacked = false, nightMode = nightMode),
                SignalStylePopupDrawable(context, stacked = true, nightMode = nightMode),
            )
            pref.javaClass.getMethod("setEntryIcons", Array<Drawable>::class.java).invoke(pref, popupIcons)
        }
    }

    private fun readSystemStackedStyle(context: Context): Int {
        // If unset in Settings.System while HyperChanger's system stacked mode is active,
        // default to stacked (1) so the feature works out of the box.
        return runCatching {
            Settings.System.getInt(context.contentResolver, SYSTEM_STACKED_STYLE_KEY, 1)
        }.getOrDefault(1).coerceIn(0, 1)
    }

    private fun resolveLocalizedTitle(context: Context): String {
        val locale: Locale = context.resources.configuration.locales[0] ?: Locale.getDefault()
        return when (locale.language) {
            "zh" -> "双卡信号塔样式"
            "ja" -> "デュアルSIM信号アイコンのスタイル"
            else -> "Dual-SIM signal style"
        }
    }

    private fun resolveLocalizedEntries(context: Context): Array<CharSequence> {
        val locale: Locale = context.resources.configuration.locales[0] ?: Locale.getDefault()
        return when (locale.language) {
            "zh" -> arrayOf("并排", "堆叠")
            "ja" -> arrayOf("並列", "スタック")
            else -> arrayOf("Side by side", "Stacked")
        }
    }

    /**
     * 28dp squircle icon matching OS 4.100 setting_signal_tiled.xml / setting_signal_stacked.xml.
     */
    private class SignalStyleTileIconDrawable(
        context: Context,
        private val stacked: Boolean,
        private val nightMode: Boolean,
    ) : Drawable() {
        private val sizePx = dp(context, 28f).toInt()
        private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (nightMode) Color.argb(26, 255, 255, 255) else Color.argb(13, 0, 0, 0)
            style = Paint.Style.FILL
        }
        private val fgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (nightMode) Color.argb(217, 255, 255, 255) else Color.argb(204, 0, 0, 0)
            style = Paint.Style.FILL
        }
        private val rect = RectF()

        override fun getIntrinsicWidth(): Int = sizePx
        override fun getIntrinsicHeight(): Int = sizePx

        override fun draw(canvas: Canvas) {
            val b = bounds
            val scale = minOf(b.width(), b.height()) / 28f
            val tx = b.left + (b.width() - 28f * scale) * 0.5f
            val ty = b.top + (b.height() - 28f * scale) * 0.5f
            canvas.save()
            canvas.translate(tx, ty)
            canvas.scale(scale, scale)

            rect.set(0f, 0f, 28f, 28f)
            canvas.drawRoundRect(rect, 8f, 8f, bgPaint)

            if (stacked) {
                drawStackedBars28(canvas, fgPaint, rect)
            } else {
                drawTiledSingleBars28(canvas, fgPaint, rect)
            }
            canvas.restore()
        }

        override fun setAlpha(alpha: Int) {
            fgPaint.alpha = alpha
        }

        override fun setColorFilter(colorFilter: ColorFilter?) {
            fgPaint.colorFilter = colorFilter
        }

        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }

    /**
     * Dropdown popup preview icon: side-by-side dual signal towers vs single stacked signal tower.
     */
    private class SignalStylePopupDrawable(
        context: Context,
        private val stacked: Boolean,
        private val nightMode: Boolean,
    ) : Drawable() {
        private val widthPx = dp(context, 48f).toInt()
        private val heightPx = dp(context, 24f).toInt()
        private val fgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (nightMode) Color.argb(230, 255, 255, 255) else Color.argb(204, 0, 0, 0)
            style = Paint.Style.FILL
        }
        private val rect = RectF()

        override fun getIntrinsicWidth(): Int = widthPx
        override fun getIntrinsicHeight(): Int = heightPx

        override fun draw(canvas: Canvas) {
            val b = bounds
            val scale = b.height() / 20f
            canvas.save()
            canvas.translate(b.left.toFloat(), b.top.toFloat())
            canvas.scale(scale, scale)
            if (stacked) {
                drawStackedBars20(canvas, fgPaint, rect, offsetX = 1f)
            } else {
                drawTiledSingleBars20(canvas, fgPaint, rect, offsetX = 1f)
                drawTiledSingleBars20(canvas, fgPaint, rect, offsetX = 21f)
            }
            canvas.restore()
        }

        override fun setAlpha(alpha: Int) {
            fgPaint.alpha = alpha
        }

        override fun setColorFilter(colorFilter: ColorFilter?) {
            fgPaint.colorFilter = colorFilter
        }

        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }

    companion object {
        internal const val SYSTEM_STACKED_STYLE_KEY = "status_bar_mobile_stacked_style"
        private const val PREF_KEY_MOBILE_SIGNAL_STYLE = "mobile_signal_style"
        private const val ICON_DISPLAY_CUSTOMIZATION_CLASS =
            "com.android.settings.IconDisplayCustomizationSettings"

        private fun dp(context: Context, value: Float): Float =
            TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, context.resources.displayMetrics)

        private fun drawTiledSingleBars28(canvas: Canvas, paint: Paint, rect: RectF) {
            // Exact bar coordinates from OS 4.100 setting_signal_tiled.xml
            val xs = floatArrayOf(5.376f, 10.054f, 14.731f, 19.409f)
            val tops = floatArrayOf(16.235f, 13.741f, 10.331f, 7.371f)
            val w = 2.729f
            val bottom = 20.628f
            val r = 0.9f
            for (i in 0..3) {
                rect.set(xs[i], tops[i], xs[i] + w, bottom)
                canvas.drawRoundRect(rect, r, r, paint)
            }
        }

        private fun drawStackedBars28(canvas: Canvas, paint: Paint, rect: RectF) {
            // Exact primary + secondary coordinates from OS 4.100 setting_signal_stacked.xml
            val pXs = floatArrayOf(5.38f, 10.038f, 14.737f, 19.42f)
            val pTops = floatArrayOf(13.907f, 12.323f, 9.794f, 7.263f)
            val w = 2.729f
            val pBottom = 16.551f
            val r = 0.9f
            for (i in 0..3) {
                rect.set(pXs[i], pTops[i], pXs[i] + w, pBottom)
                canvas.drawRoundRect(rect, r, r, paint)
            }
            val sXs = floatArrayOf(5.377f, 9.997f, 14.617f, 19.41f)
            for (i in 0..3) {
                rect.set(sXs[i], 18.096f, sXs[i] + w, 20.731f)
                canvas.drawRoundRect(rect, r, r, paint)
            }
        }

        private fun drawTiledSingleBars20(canvas: Canvas, paint: Paint, rect: RectF, offsetX: Float) {
            val xs = floatArrayOf(2.164f, 6.398f, 10.67f, 14.927f)
            val tops = floatArrayOf(11.6f, 9.2f, 6.6f, 4.0f)
            val w = 2.48f
            val bottom = 16.0f
            val r = 0.8f
            for (i in 0..3) {
                rect.set(offsetX + xs[i], tops[i], offsetX + xs[i] + w, bottom)
                canvas.drawRoundRect(rect, r, r, paint)
            }
        }

        private fun drawStackedBars20(canvas: Canvas, paint: Paint, rect: RectF, offsetX: Float) {
            // Exact 20x20 viewport coordinates from OS 4.100 stacked_signal_primary/secondary_level_4.xml
            val pXs = floatArrayOf(2.164f, 6.398f, 10.67f, 14.927f)
            val pTops = floatArrayOf(9.916f, 8.475f, 6.176f, 3.876f)
            val w = 2.48f
            val pBottom = 12.319f
            val r = 0.75f
            for (i in 0..3) {
                rect.set(offsetX + pXs[i], pTops[i], offsetX + pXs[i] + w, pBottom)
                canvas.drawRoundRect(rect, r, r, paint)
            }
            val sXs = floatArrayOf(2.161f, 6.361f, 10.561f, 14.919f)
            for (i in 0..3) {
                rect.set(offsetX + sXs[i], 13.723f, offsetX + sXs[i] + w, 16.119f)
                canvas.drawRoundRect(rect, r, r, paint)
            }
        }
    }
}
