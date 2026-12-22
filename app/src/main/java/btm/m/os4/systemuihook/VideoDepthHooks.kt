// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 btm_m
package btm.m.os4.systemuihook

import android.content.Context
import android.content.SharedPreferences
import io.github.libxposed.api.XposedInterface.ExceptionMode
import java.lang.reflect.Method
import java.lang.reflect.Modifier

/** Video depth generation in the lockscreen editor, including its ThemeManager copy. */
internal class VideoDepthHooks(private val module: HyperSystemUiModule) {
    private val installed = mutableSetOf<Method>()
    private val checkingVideo = ThreadLocal<Boolean>()

    @Synchronized
    fun install(loader: ClassLoader, preferences: SharedPreferences) {
        if (!ModuleSafetyRuntime.allows(SafetySection.LOCKSCREEN)) return
        fun enabled() = videoDepthLimitRemoved(preferences)
        fun installPart(name: String, install: () -> Unit) {
            runCatching(install).onFailure {
                HookModuleLogger.log(module, ModuleLog.DEBUG, "VideoDepth", "Cannot install $name", it)
            }
        }

        installPart("video depth capability") {
            val fileUtil = loader.loadClass("$EDITOR.utils.FileUtil")
            val method = fileUtil.booleanMethod("isSupportVideoDepth", "jp0y")
            check(Modifier.isStatic(method.modifiers))
            once(method) {
                module.hookDeoptimized(method).setExceptionMode(ExceptionMode.PROTECTIVE)
                    .setId("video-depth-capability")
                    .intercept { chain -> if (enabled()) true else chain.proceed() }
            }
        }
        installPart("preset video depth") {
            val view = loader.loadClass("$EDITOR.edit.base.EffectsTemplateView")
            val wallpaper = loader.loadClass("$EDITOR.data.bean.WallpaperInfo")
            val method = view.booleanMethod("isPresetVideoDepthBlocked", "ew", wallpaper)
            once(method) {
                module.hookDeoptimized(method).setExceptionMode(ExceptionMode.PROTECTIVE)
                    .setId("video-depth-preset")
                    .intercept { chain -> if (enabled()) false else chain.proceed() }
            }
        }
        installPart("video editor device check") { installDeviceCheck(loader, preferences) }
        installPart("video depth metadata check") { installMetadataCheck(loader, preferences) }
    }

    // DeviceUtil also controls static wallpaper segmentation. Only override it while the
    // editor checks the video button or constructs its video foreground surface.
    private fun installDeviceCheck(loader: ClassLoader, preferences: SharedPreferences) {
        val device = loader.loadClass("$EDITOR.utils.DeviceUtil")
            .booleanMethod("isSupportHierarchyDevices", "vq")
        val base = loader.loadClass("$EDITOR.edit.base.BaseTemplateView")
        val effects = loader.loadClass("$EDITOR.edit.base.EffectsTemplateView")
        val config = loader.loadClass("$EDITOR.data.bean.TemplateConfig")
        val type = loader.loadClass("$EDITOR.data.bean.WallpaperInfo").getMethod("getResourceType")
        val button = base.getDeclaredMethod("shouldEnableHierarchy")
        val foreground = effects.getDeclaredMethod(
            "createDepthVideoForegroundLayer", Context::class.java, config, Boolean::class.javaPrimitiveType,
        )
        once(device) {
            module.hookDeoptimized(device).setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("video-depth-device")
                .intercept { chain -> if (checkingVideo.get() == true) true else chain.proceed() }
        }
        for (method in listOf(button, foreground)) {
            once(method) {
                val wallpaper = (if (method == button) base else config).getMethod("getWallpaperInfo")
                module.hookDeoptimized(method).setExceptionMode(ExceptionMode.PROTECTIVE)
                    .setId("video-depth-scope-${method.name}")
                    .intercept { chain ->
                        if (!videoDepthLimitRemoved(preferences)) return@intercept chain.proceed()
                        val source = if (method == button) chain.thisObject else chain.getArg(1)
                        val video = runCatching {
                            wallpaper.invoke(source)?.let { type.invoke(it) } == "video"
                        }.getOrDefault(false)
                        if (!video || checkingVideo.get() == true) return@intercept chain.proceed()
                        checkingVideo.set(true)
                        try {
                            chain.proceed()
                        } finally {
                            checkingVideo.remove()
                        }
                    }
            }
        }
    }

    // The first-frame check runs after video selection. Let the extractor release its
    // resources normally and keep failures for unreadable files or missing video tracks.
    private fun installMetadataCheck(loader: ClassLoader, preferences: SharedPreferences) {
        val coroutine = loader.loadClass("$EDITOR.video.VideoCheckForDepthInterceptor\$checkVideo\$4")
        val method = coroutine.getDeclaredMethod("invokeSuspend", Any::class.java)
        once(method) {
            val result = "$EDITOR.video.VideoCheckUtils\$CheckVideoResult"
            val success = loader.loadClass("$result\$Success")
            val successField = success.declaredFields.single {
                Modifier.isStatic(it.modifiers) && it.type == success
            }.apply { isAccessible = true }
            val crop = loader.loadClass("$result\$DurationCrop")
            val invalid = loader.loadClass("$result\$Invalid")
            val code = invalid.declaredMethods.first {
                it.name in setOf("getCode", "k") && it.parameterCount == 0 && it.returnType == Int::class.javaPrimitiveType
            }
            val width = coroutine.getDeclaredField("\$width").apply { isAccessible = true }
            val height = coroutine.getDeclaredField("\$height").apply { isAccessible = true }
            module.hookDeoptimized(method).setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("video-depth-first-frame")
                .intercept { chain ->
                    val original = chain.proceed()
                    if (!videoDepthLimitRemoved(preferences)) return@intercept original
                    runCatching {
                        // 1002 also covers missing dimensions. Compression is already accepted.
                        val restricted = crop.isInstance(original) ||
                            (invalid.isInstance(original) && code.invoke(original) == 1002 &&
                                width.getInt(chain.thisObject) > 0 && height.getInt(chain.thisObject) > 0)
                        if (restricted) successField.get(null) ?: original else original
                    }.getOrDefault(original)
                }
        }
    }

    private fun Class<*>.booleanMethod(name: String, alias: String, vararg args: Class<*>): Method =
        declaredMethods.single {
            (it.name == name || it.name == alias) && it.parameterTypes.contentEquals(args) &&
                it.returnType == Boolean::class.javaPrimitiveType
        }.apply { isAccessible = true }

    private fun once(method: Method, register: () -> Unit) {
        if (method in installed) return
        register()
        installed += method
    }

    private companion object {
        const val EDITOR = "com.miui.keyguard.editor"
    }
}
