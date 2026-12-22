// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 btm_m
package btm.m.os4.systemuihook

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.os.Bundle
import io.github.libxposed.api.XposedInterface.ExceptionMode
import org.json.JSONObject
import java.io.File
import java.lang.reflect.Field
import java.lang.reflect.Modifier
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Ports Xiaomi 18 Pro Max (and user-imported) all-keyframe dynamic wallpapers to other HyperOS
 * devices via runtime hooks in MiWallpaper, ThemeManager, and Keyguard Editor (AOD) without
 * modifying any system partition.
 */
internal class DynamicWallpaperPortHooks(
    private val module: HyperSystemUiModule,
) {
    private val installedMiWallpaper = AtomicBoolean(false)
    private val installedThemeManager = AtomicBoolean(false)
    private val installedAod = AtomicBoolean(false)

    fun installMiWallpaper(loader: ClassLoader, preferences: SharedPreferences) {
        if (!ModuleSafetyRuntime.allows(SafetySection.LOCKSCREEN)) return
        if (!installedMiWallpaper.compareAndSet(false, true)) return

        installSetWallpaper3Hook(loader, preferences)
        installManagerServiceQueryHooks(loader, preferences)
        installFastPlayerSpeedHook(loader, preferences)
        installVideoEngineTransitionHook(loader, preferences)
        installPresetCmfDepthHook(loader, preferences)

        HookModuleLogger.log(module, ModuleLog.INFO, "DynamicWallpaperPort", "MiWallpaper dynamic wallpaper hooks installed")
    }

    fun installThemeManager(
        loader: ClassLoader,
        preferences: SharedPreferences,
        customDepthHooks: CustomDepthWallpaperHooks,
    ) {
        if (!ModuleSafetyRuntime.allows(SafetySection.LOCKSCREEN)) return
        if (!installedThemeManager.compareAndSet(false, true)) return

        runCatching { customDepthHooks.installVideoValidationBypass(loader) }
        installComprehensiveVideoValidationBypass(loader, preferences, "thememanager")
        installThemeCatalogHook(loader, preferences)
        installThemeFileProviderUriBridgeHook(loader, preferences)
        installThemeApplierBuilderHook(loader, preferences, "thememanager")
        installEditorCmfDynamicHook(loader, preferences)

        HookModuleLogger.log(module, ModuleLog.INFO, "DynamicWallpaperPort", "ThemeManager dynamic wallpaper hooks installed")
    }

    fun installAod(
        loader: ClassLoader,
        preferences: SharedPreferences,
        customDepthHooks: CustomDepthWallpaperHooks,
    ) {
        if (!ModuleSafetyRuntime.allows(SafetySection.LOCKSCREEN)) return
        if (!installedAod.compareAndSet(false, true)) return

        runCatching { customDepthHooks.installVideoValidationBypass(loader) }
        installComprehensiveVideoValidationBypass(loader, preferences, "aod")
        installThemeApplierBuilderHook(loader, preferences, "aod")
        installEditorCmfDynamicHook(loader, preferences)
    }

    /**
     * Bypasses the additional Lockscreen Editor / ThemeManager 4K/8K/Dolby/FPS video checks that
     * show "当前视频属于4k/8k/杜比视频，暂不支持设置视频壁纸" (VideoSizeConfirm.k) or fail on
     * staged non-/system paths in BaseEditFunctionController$checkVideoValid$2 and
     * VideoCheckForDepthInterceptor$checkVideo$2.
     */
    private fun installComprehensiveVideoValidationBypass(
        loader: ClassLoader,
        preferences: SharedPreferences,
        tag: String,
    ) {
        fun bypassEnabled(): Boolean {
            val s = readDynamicWallpaperPortSettings(preferences)
            return s.enabled && s.bypassVideoValidation
        }

        // 1. BaseEditFunctionController$checkVideoValid$2.invokeSuspend(Object) -> Boolean.TRUE
        runCatching {
            val cls = loader.loadClass("com.android.thememanager.BaseEditFunctionController\$checkVideoValid\$2")
            cls.declaredMethods.filter { it.name == "invokeSuspend" && it.parameterCount == 1 }.forEach { m ->
                module.hookDeoptimized(m)
                    .setExceptionMode(ExceptionMode.PROTECTIVE)
                    .setId("hyperchanger:dyn-wp-check-video-valid-2:$tag")
                    .intercept { chain ->
                        if (bypassEnabled()) java.lang.Boolean.TRUE else chain.proceed()
                    }
            }
        }

        // 2. BaseEditFunctionController.d2ok(String, String, Continuation) -> Boolean.TRUE
        runCatching {
            val cls = loader.loadClass("com.android.thememanager.BaseEditFunctionController")
            cls.declaredMethods.filter {
                it.name == "d2ok" && it.parameterCount == 3 &&
                    it.parameterTypes[0] == String::class.java &&
                    it.parameterTypes[1] == String::class.java
            }.forEach { m ->
                module.hookDeoptimized(m)
                    .setExceptionMode(ExceptionMode.PROTECTIVE)
                    .setId("hyperchanger:dyn-wp-check-video-d2ok:$tag")
                    .intercept { chain ->
                        if (bypassEnabled()) java.lang.Boolean.TRUE else chain.proceed()
                    }
            }
        }

        // 3. BaseVideoDetailFragment.s31() -> 0 (valid) & VideoDetailFragment.sok(int, int) -> false
        runCatching {
            val cls = loader.loadClass("com.android.thememanager.activity.BaseVideoDetailFragment")
            cls.declaredMethods.filter {
                it.name == "s31" && it.parameterCount == 0 && it.returnType == Int::class.javaPrimitiveType
            }.forEach { m ->
                module.hookDeoptimized(m)
                    .setExceptionMode(ExceptionMode.PROTECTIVE)
                    .setId("hyperchanger:dyn-wp-detail-s31:$tag")
                    .intercept { chain ->
                        if (bypassEnabled()) 0 else chain.proceed()
                    }
            }
        }
        runCatching {
            val cls = loader.loadClass("com.android.thememanager.activity.VideoDetailFragment")
            cls.declaredMethods.filter {
                it.name == "sok" && it.parameterCount == 2 && it.returnType == Boolean::class.javaPrimitiveType
            }.forEach { m ->
                module.hookDeoptimized(m)
                    .setExceptionMode(ExceptionMode.PROTECTIVE)
                    .setId("hyperchanger:dyn-wp-detail-sok:$tag")
                    .intercept { chain ->
                        if (bypassEnabled()) false else chain.proceed()
                    }
            }
        }

        // 4. VideoCheckForDepthInterceptor$checkVideo$2.invokeSuspend -> CheckVideoResult$Success
        fun hookCheckVideoCoroutine(interceptorCoroutineName: String, successClassName: String, idSuffix: String) {
            runCatching {
                val cls = loader.loadClass(interceptorCoroutineName)
                val successCls = loader.loadClass(successClassName)
                val successInstance = successCls.declaredFields.firstOrNull {
                    Modifier.isStatic(it.modifiers) && successCls.isAssignableFrom(it.type)
                }?.apply { isAccessible = true }?.get(null) ?: return@runCatching
                cls.declaredMethods.filter { it.name == "invokeSuspend" && it.parameterCount == 1 }.forEach { m ->
                    module.hookDeoptimized(m)
                        .setExceptionMode(ExceptionMode.PROTECTIVE)
                        .setId("hyperchanger:dyn-wp-check-video-coro:$idSuffix:$tag")
                        .intercept { chain ->
                            if (bypassEnabled()) successInstance else chain.proceed()
                        }
                }
            }
        }
        hookCheckVideoCoroutine(
            "com.personalizedEditor.interceptor.VideoCheckForDepthInterceptor\$checkVideo\$2",
            "com.android.thememanager.util.VideoCheckUtils\$CheckVideoResult\$Success",
            "personalized",
        )
        hookCheckVideoCoroutine(
            "com.miui.keyguard.editor.video.VideoCheckForDepthInterceptor\$checkVideo\$2",
            "com.miui.keyguard.editor.video.VideoCheckUtils\$CheckVideoResult\$Success",
            "keyguard",
        )

        // 5. Keyguard Editor VideoCheckUtils$Companion.g(int, int) [is >= 4K] -> false
        runCatching {
            val cls = loader.loadClass("com.miui.keyguard.editor.video.VideoCheckUtils\$Companion")
            cls.declaredMethods.filter {
                it.name == "g" &&
                    it.parameterTypes.contentEquals(arrayOf(Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)) &&
                    it.returnType == Boolean::class.javaPrimitiveType
            }.forEach { m ->
                module.hookDeoptimized(m)
                    .setExceptionMode(ExceptionMode.PROTECTIVE)
                    .setId("hyperchanger:dyn-wp-kg-4k-check:$tag")
                    .intercept { chain ->
                        if (bypassEnabled()) false else chain.proceed()
                    }
            }
        }

        // 6. Keyguard Editor BaseTemplateView.checkVideoValid(Integer, String) -> skip rejection popup
        runCatching {
            val cls = loader.loadClass("com.miui.keyguard.editor.edit.base.BaseTemplateView")
            cls.declaredMethods.filter {
                it.name == "checkVideoValid" && it.parameterCount == 2 && it.returnType == Void.TYPE
            }.forEach { m ->
                module.hookDeoptimized(m)
                    .setExceptionMode(ExceptionMode.PROTECTIVE)
                    .setId("hyperchanger:dyn-wp-template-check-video:$tag")
                    .intercept { chain ->
                        val path = chain.args.getOrNull(1) as? String
                        if (bypassEnabled() && (path.isNullOrBlank() || path.contains(DYN_WP_STAGED_SUBDIR))) {
                            null
                        } else {
                            chain.proceed()
                        }
                    }
            }
        }
    }

    /**
     * Ensures setWallpaper3 receives accurate all_key_frame and loop_video extras whenever a
     * dynamic wallpaper from our library is applied via ThemeManager or Lockscreen Editor.
     */
    private fun installSetWallpaper3Hook(loader: ClassLoader, preferences: SharedPreferences) {
        val remoteServiceClass = runCatching {
            loader.loadClass("com.miui.miwallpaper.server.MiuiWallPaperControllerService\$MiuiWallpaperRemoteService")
        }.getOrNull() ?: return
        val method = remoteServiceClass.declaredMethods.firstOrNull {
            it.name == "setWallpaper3" && it.parameterCount == 5 && it.parameterTypes[4] == Bundle::class.java
        } ?: return

        module.hookDeoptimized(method)
            .setExceptionMode(ExceptionMode.PROTECTIVE)
            .setId("hyperchanger:dyn-wp-setwallpaper3")
            .intercept { chain ->
                val settings = readDynamicWallpaperPortSettings(preferences)
                if (settings.enabled) {
                    val type = chain.args.getOrNull(1) as? String
                    val bundle = chain.args.getOrNull(4) as? Bundle
                    if (type == "video" && bundle != null) {
                        val vPath = bundle.getString("video_path").orEmpty()
                        if (isManagedWallpaperPath(vPath, settings)) {
                            val wantsAllKf = settings.effectiveAllKeyFrame(resolveAllKeyFrameHint(vPath))
                            bundle.putInt("all_key_frame", if (wantsAllKf) 1 else 0)
                            bundle.putBoolean("loop_video", settings.effectiveLoop())
                        }
                    }
                }
                chain.proceed()
            }
    }

    /**
     * Hooks MiuiWallpaperManagerService.m(which) [allKeyFrame] and q(which) [loop] so playback
     * mode changes apply cleanly to active ported dynamic wallpapers.
     */
    private fun installManagerServiceQueryHooks(loader: ClassLoader, preferences: SharedPreferences) {
        val svcClass = runCatching {
            loader.loadClass("com.miui.miwallpaper.server.MiuiWallpaperManagerService")
        }.getOrNull() ?: return

        val dataMapField: Field? = svcClass.declaredFields.firstOrNull {
            it.name == "C" && Map::class.java.isAssignableFrom(it.type)
        }?.apply { isAccessible = true }

        val allKeyFrameMethod = svcClass.declaredMethods.firstOrNull {
            it.name == "m" && it.parameterCount == 1 &&
                it.parameterTypes[0] == Int::class.javaPrimitiveType &&
                it.returnType == Int::class.javaPrimitiveType
        }
        if (allKeyFrameMethod != null) {
            module.hookDeoptimized(allKeyFrameMethod)
                .setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("hyperchanger:dyn-wp-allkeyframe")
                .intercept { chain ->
                    val orig = (chain.proceed() as? Int) ?: 0
                    val settings = readDynamicWallpaperPortSettings(preferences)
                    if (!settings.enabled) return@intercept orig
                    val which = (chain.args.getOrNull(0) as? Int) ?: return@intercept orig
                    if (!isManagedActiveSlot(chain.thisObject, dataMapField, which, settings, orig == 1)) {
                        return@intercept orig
                    }
                    if (settings.effectiveAllKeyFrame(true)) 1 else 0
                }
        }

        val loopMethod = svcClass.declaredMethods.firstOrNull {
            it.name == "q" && it.parameterCount == 1 &&
                it.parameterTypes[0] == Int::class.javaPrimitiveType &&
                it.returnType == Boolean::class.javaPrimitiveType
        }
        if (loopMethod != null) {
            module.hookDeoptimized(loopMethod)
                .setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("hyperchanger:dyn-wp-loop")
                .intercept { chain ->
                    val orig = (chain.proceed() as? Boolean) ?: false
                    val settings = readDynamicWallpaperPortSettings(preferences)
                    if (!settings.enabled) return@intercept orig
                    val which = (chain.args.getOrNull(0) as? Int) ?: return@intercept orig
                    if (!isManagedActiveSlot(chain.thisObject, dataMapField, which, settings, false)) {
                        return@intercept orig
                    }
                    settings.effectiveLoop()
                }
        }
    }

    /** Scales FastPlayer normal playback speed (1.0f) according to user's playbackSpeedPercent. */
    private fun installFastPlayerSpeedHook(loader: ClassLoader, preferences: SharedPreferences) {
        val fastPlayerClass = runCatching {
            loader.loadClass("com.miui.fastplayer.FastPlayer")
        }.getOrNull() ?: return
        val method = fastPlayerClass.declaredMethods.firstOrNull {
            it.name == "setPlayerSpeed" &&
                it.parameterCount == 2 &&
                it.parameterTypes[0] == Float::class.javaPrimitiveType &&
                it.parameterTypes[1] == Int::class.javaPrimitiveType
        } ?: return

        module.hookDeoptimized(method)
            .setExceptionMode(ExceptionMode.PROTECTIVE)
            .setId("hyperchanger:dyn-wp-playback-speed")
            .intercept { chain ->
                val settings = readDynamicWallpaperPortSettings(preferences)
                if (settings.enabled && settings.playbackSpeedPercent != 100) {
                    val speed = (chain.args.getOrNull(0) as? Float) ?: 1.0f
                    if (speed in 0.98f..1.02f) {
                        val custom = (settings.playbackSpeedPercent / 100f).coerceIn(0.5f, 2.0f)
                        return@intercept chain.proceed(arrayOf(custom, chain.args[1]))
                    }
                }
                chain.proceed()
            }
    }

    /**
     * Allows opting into smooth reverse-scrubbing transition (VideoEngineImpl.Q()) even on devices
     * where support_aod_fullscreen is disabled, when the active wallpaper is an all-keyframe video.
     */
    private fun installVideoEngineTransitionHook(loader: ClassLoader, preferences: SharedPreferences) {
        val engineClass = runCatching {
            loader.loadClass("com.miui.miwallpaper.wallpaperservice.impl.VideoEngineImpl")
        }.getOrNull() ?: return
        val qMethod = engineClass.declaredMethods.firstOrNull {
            it.name == "Q" && it.parameterCount == 0 && it.returnType == Boolean::class.javaPrimitiveType
        } ?: return
        val playerField = engineClass.declaredFields.firstOrNull {
            it.name == "f2797e" || it.type.name.endsWith("VideoPlayer")
        }?.apply { isAccessible = true }
        val fastPlayerImplClass = runCatching {
            loader.loadClass("com.miui.miwallpaper.container.video.FastPlayerImpl")
        }.getOrNull()

        module.hookDeoptimized(qMethod)
            .setExceptionMode(ExceptionMode.PROTECTIVE)
            .setId("hyperchanger:dyn-wp-reverse-transition")
            .intercept { chain ->
                val orig = (chain.proceed() as? Boolean) ?: false
                val settings = readDynamicWallpaperPortSettings(preferences)
                if (!settings.enabled) return@intercept orig
                if (settings.playbackMode != DYN_WP_PLAYBACK_ALL_KEYFRAME) return@intercept false
                if (orig || !settings.forceReverseTransition) return@intercept orig
                val player = runCatching { playerField?.get(chain.thisObject) }.getOrNull()
                if (player != null && fastPlayerImplClass != null && fastPlayerImplClass.isInstance(player)) {
                    val playbackEnabled = runCatching {
                        fastPlayerImplClass.getDeclaredField("D").apply { isAccessible = true }.getBoolean(player)
                    }.getOrDefault(false)
                    if (playbackEnabled) return@intercept true
                }
                orig
            }
    }

    /**
     * Supplies our staged Xiaomi 18 Pro Max CMF dynamic wallpaper config through PresetDepthUtil.b()
     * when CustomDepthWallpaper is not active.
     */
    private fun installPresetCmfDepthHook(loader: ClassLoader, preferences: SharedPreferences) {
        val util = runCatching {
            loader.loadClass("com.miui.miwallpaper.container.videodepth.PresetDepthUtil")
        }.getOrNull() ?: return
        val bMethod = util.declaredMethods.firstOrNull {
            it.name == "b" && it.parameterCount == 0 && it.returnType.name.endsWith("PresetDepthVideo")
        } ?: return
        val cMethod = util.declaredMethods.firstOrNull {
            it.name == "c" && it.parameterCount == 1 && it.parameterTypes[0] == String::class.java
        }?.apply { isAccessible = true } ?: return

        module.hookDeoptimized(bMethod)
            .setExceptionMode(ExceptionMode.PROTECTIVE)
            .setId("hyperchanger:dyn-wp-preset-cmf")
            .intercept { chain ->
                val customDepth = readCustomDepthWallpaperSettings(preferences)
                if (customDepth.enabled && customDepth.activePack.equals("snoopy", true)) {
                    return@intercept chain.proceed()
                }
                val settings = readDynamicWallpaperPortSettings(preferences)
                val cfgPath = settings.stagedCmfConfigPath
                if (settings.enabled && cfgPath.isNotBlank() && File(cfgPath).isFile) {
                    runCatching { cMethod.invoke(null, cfgPath) }.getOrNull() ?: chain.proceed()
                } else {
                    chain.proceed()
                }
            }
    }

    /**
     * Injects staged built-in (Xiaomi 18 Pro Max 浮光 / 光绘) and custom user groups (preserving
     * exact user group titles) into ThemeManager's native WallpaperLoadHelper catalog.
     */
    private fun installThemeCatalogHook(loader: ClassLoader, preferences: SharedPreferences) {
        val helper = runCatching {
            loader.loadClass("com.android.thememanager.settings.WallpaperLoadHelper")
        }.getOrNull() ?: return
        val fu4 = helper.declaredMethods.firstOrNull {
            it.name == "fu4" &&
                it.parameterTypes.contentEquals(
                    arrayOf(Boolean::class.javaPrimitiveType, Boolean::class.javaPrimitiveType, String::class.java),
                )
        }?.apply { isAccessible = true } ?: return

        helper.declaredMethods.filter { m ->
            m.parameterTypes.contentEquals(
                arrayOf(Boolean::class.javaPrimitiveType, Boolean::class.javaPrimitiveType),
            ) && List::class.java.isAssignableFrom(m.returnType) &&
                m.name in setOf("cdj", "ni7", "o1t")
        }.forEach { method ->
            module.hookDeoptimized(method)
                .setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("hyperchanger:dyn-wp-theme-catalog:${method.name}")
                .intercept { chain ->
                    val original = chain.proceed()
                    val settings = readDynamicWallpaperPortSettings(preferences)
                    if (!settings.enabled || !settings.injectIntoThemeManager ||
                        settings.stagedThemeRoot.isBlank() || original !is List<*>
                    ) {
                        return@intercept original
                    }
                    val rootDir = File(settings.stagedThemeRoot)
                    if (!rootDir.isDirectory) return@intercept original
                    val withSlide = (chain.args.getOrNull(0) as? Boolean) ?: false
                    val parseOrder = (chain.args.getOrNull(1) as? Boolean) ?: false
                    val injected = runCatching {
                        fu4.invoke(null, withSlide, parseOrder, rootDir.absolutePath) as? List<*>
                    }.getOrNull().orEmpty().filterNotNull()
                    if (injected.isEmpty()) return@intercept original

                    normalizeInjectedVideoResources(injected, settings)
                    val merged = ArrayList<Any?>(original.size + injected.size)
                    val existingTitles = original.mapNotNull { readGroupTitle(it) }.toMutableSet()
                    val toPrepend = injected.filter { group ->
                        val t = readGroupTitle(group)
                        t == null || existingTitles.add(t)
                    }
                    merged.addAll(toPrepend)
                    merged.addAll(original)
                    merged
                }
        }
    }

    /**
     * Ensures BaseEditFunctionController.vyq() always resolves a valid FileProvider URI for our
     * staged dynamic wallpapers (even if staged path used /data/media/0/...) and grants explicit
     * READ URI permission to com.miui.aod + sets FLAG_GRANT_READ_URI_PERMISSION on the handoff
     * Intent in bf2() so Lockscreen Editor (CommonEditorActivity / EditFragment) can always read
     * and load the selected video wallpaper.
     */
    private fun installThemeFileProviderUriBridgeHook(loader: ClassLoader, preferences: SharedPreferences) {
        val controllerClass = runCatching {
            loader.loadClass("com.android.thememanager.BaseEditFunctionController")
        }.getOrNull() ?: return

        controllerClass.declaredMethods.filter {
            it.name == "vyq" &&
                it.parameterCount == 2 &&
                Context::class.java.isAssignableFrom(it.parameterTypes[0]) &&
                it.parameterTypes[1] == File::class.java
        }.forEach { method ->
            module.hookDeoptimized(method)
                .setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("hyperchanger:dyn-wp-theme-file-to-uri")
                .intercept { chain ->
                    val settings = readDynamicWallpaperPortSettings(preferences)
                    val ctx = chain.args.getOrNull(0) as? Context
                    val file = chain.args.getOrNull(1) as? File
                    if (!settings.enabled || ctx == null || file == null || !isManagedWallpaperPath(file.path, settings)) {
                        return@intercept chain.proceed()
                    }
                    var uri = chain.proceed() as? Uri
                    if (uri == null) {
                        val canonical = normalizeToExternalEmulatedPath(file.path)
                        if (canonical != file.path && File(canonical).exists()) {
                            uri = chain.proceed(arrayOf(ctx, File(canonical))) as? Uri
                        }
                    }
                    if (uri != null) {
                        runCatching {
                            ctx.grantUriPermission("com.miui.aod", uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        runCatching {
                            ctx.grantUriPermission("com.miui.miwallpaper", uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                    }
                    uri
                }
        }

        controllerClass.declaredMethods.filter {
            it.name == "bf2" &&
                it.parameterCount == 3 &&
                it.parameterTypes[0] == String::class.java &&
                it.parameterTypes[1] == Intent::class.java
        }.forEach { method ->
            module.hookDeoptimized(method)
                .setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("hyperchanger:dyn-wp-theme-intent-grant")
                .intercept { chain ->
                    val settings = readDynamicWallpaperPortSettings(preferences)
                    val intent = chain.args.getOrNull(1) as? Intent
                    if (settings.enabled && intent != null) {
                        val resPath = intent.getStringExtra("resourcePath").orEmpty()
                        if (intent.data != null && isManagedWallpaperPath(resPath, settings)) {
                            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                    }
                    chain.proceed()
                }
        }
    }

    /**
     * ThemeManager 11.5's WallpaperController.gyi() calls WallpaperApplierBuilder.zurt(bitmap, videoPath, loop)
     * without setting allKeyFrame. Intercept zurt() so applying any staged dynamic wallpaper from
     * ThemeManager or Lockscreen Editor automatically carries allKeyFrame = 1 and honors playbackMode.
     */
    private fun installThemeApplierBuilderHook(
        loader: ClassLoader,
        preferences: SharedPreferences,
        tag: String,
    ) {
        val builderClass = runCatching {
            loader.loadClass("com.miui.miwallpaper.MiuiWallpaperManager\$WallpaperApplierBuilder")
        }.getOrNull() ?: return
        val zurt = builderClass.declaredMethods.firstOrNull {
            it.name == "zurt" &&
                it.parameterCount == 3 &&
                it.parameterTypes[1] == String::class.java &&
                it.parameterTypes[2] == Boolean::class.javaPrimitiveType
        } ?: return
        val allKeyFrameField = runCatching {
            builderClass.getDeclaredField("f56178z").apply { isAccessible = true }
        }.getOrNull()

        module.hookDeoptimized(zurt)
            .setExceptionMode(ExceptionMode.PROTECTIVE)
            .setId("hyperchanger:dyn-wp-theme-applier:$tag")
            .intercept { chain ->
                val settings = readDynamicWallpaperPortSettings(preferences)
                val videoPath = chain.args.getOrNull(1) as? String
                if (settings.enabled && !videoPath.isNullOrBlank() && isManagedWallpaperPath(videoPath, settings)) {
                    val loop = settings.effectiveLoop()
                    val result = chain.proceed(arrayOf(chain.args[0], videoPath, loop))
                    val wantsAllKf = settings.effectiveAllKeyFrame(resolveAllKeyFrameHint(videoPath))
                    runCatching {
                        allKeyFrameField?.setInt(chain.thisObject, if (wantsAllKf) 1 else 0)
                    }
                    return@intercept result
                }
                chain.proceed()
            }
    }

    /**
     * Hooks Keyguard Editor's WallpaperController.Companion.fu4() so the Lockscreen Editor also
     * recognizes our staged Xiaomi 18 Pro Max CMF dynamic wallpaper entries.
     */
    private fun installEditorCmfDynamicHook(loader: ClassLoader, preferences: SharedPreferences) {
        val companionClass = runCatching {
            loader.loadClass("com.miui.keyguard.editor.edit.wallpaper.WallpaperController\$Companion")
        }.getOrNull() ?: return
        val entryClass = runCatching {
            loader.loadClass("com.miui.keyguard.editor.edit.wallpaper.WallpaperController\$Companion\$CmfDynamicWallpaperEntry")
        }.getOrNull() ?: return
        val fu4 = companionClass.declaredMethods.firstOrNull {
            it.name == "fu4" && it.parameterCount == 0 && List::class.java.isAssignableFrom(it.returnType)
        } ?: return
        val entryCtor = entryClass.declaredConstructors.firstOrNull {
            it.parameterCount == 3 &&
                it.parameterTypes[0] == String::class.java &&
                it.parameterTypes[1] == String::class.java &&
                List::class.java.isAssignableFrom(it.parameterTypes[2])
        }?.apply { isAccessible = true } ?: return

        module.hookDeoptimized(fu4)
            .setExceptionMode(ExceptionMode.PROTECTIVE)
            .setId("hyperchanger:dyn-wp-editor-cmf")
            .intercept { chain ->
                val original = chain.proceed() as? List<*>
                val settings = readDynamicWallpaperPortSettings(preferences)
                if (!settings.enabled || settings.stagedCmfConfigPath.isBlank()) return@intercept original
                val cfgFile = File(settings.stagedCmfConfigPath)
                if (!cfgFile.isFile) return@intercept original
                val extras = runCatching {
                    val arr = JSONObject(cfgFile.readText(Charsets.UTF_8)).optJSONArray("wallpapers") ?: return@runCatching emptyList<Any>()
                    buildList {
                        for (i in 0 until arr.length()) {
                            val o = arr.optJSONObject(i) ?: continue
                            val cmf = o.optString("cmf").takeIf { it.isNotBlank() }
                            val video = o.optString("videoPath").takeIf { it.isNotBlank() }
                            val previews = listOfNotNull(
                                o.optString("previewPath").takeIf { it.isNotBlank() },
                                o.optString("thumbPath").takeIf { it.isNotBlank() },
                                o.optString("originPath").takeIf { it.isNotBlank() },
                            ).distinct()
                            if (video != null || previews.isNotEmpty()) {
                                add(entryCtor.newInstance(cmf, video, previews))
                            }
                        }
                    }
                }.getOrDefault(emptyList())
                if (extras.isEmpty()) return@intercept original
                val merged = ArrayList<Any>((original?.size ?: 0) + extras.size)
                original?.filterNotNull()?.let(merged::addAll)
                merged.addAll(extras)
                merged
            }
    }

    /**
     * Normalizes injected ThemeManager Resource entries so VideoInfoUtils.fromResource() always
     * resolves the real .mp4 video file via getContentPath() (keeping thumbnails[0] pointing to
     * the crisp .jpg cover for OneImageViewHolder) and propagates Fullscreen AOD support.
     */
    private fun normalizeInjectedVideoResources(groups: List<Any>, settings: DynamicWallpaperPortSettings) {
        for (group in groups) {
            val list = runCatching {
                group.javaClass.getField("list").get(group) as? List<*>
            }.getOrNull() ?: continue
            for (res in list) {
                if (res == null) continue
                runCatching {
                    val cls = res.javaClass
                    val category = cls.getMethod("getCategory").invoke(res) as? String
                    if (category == "videowallpaper") {
                        val videoPath = (cls.getMethod("getVideoPath").invoke(res) as? String).orEmpty()
                        val contentPath = (cls.getMethod("getContentPath").invoke(res) as? String).orEmpty()
                        val normalizedVideo = normalizeToExternalEmulatedPath(videoPath)
                        if (normalizedVideo.isNotBlank() &&
                            (contentPath != normalizedVideo || !contentPath.endsWith(".mp4", ignoreCase = true))
                        ) {
                            cls.getMethod("setContentPath", String::class.java).invoke(res, normalizedVideo)
                            cls.getMethod("setMetaPath", String::class.java).invoke(res, normalizedVideo)
                            if (normalizedVideo != videoPath) {
                                cls.getMethod("setVideoPath", String::class.java).invoke(res, normalizedVideo)
                            }
                        }
                    }
                    if (settings.fullScreenAodCompat) {
                        cls.getMethod("setSupportFullScreenAod", Boolean::class.javaPrimitiveType)
                            .invoke(res, true)
                    }
                }
            }
        }
    }

    private fun normalizeToExternalEmulatedPath(path: String): String = when {
        path.startsWith("/data/media/0/") -> "/storage/emulated/0/" + path.removePrefix("/data/media/0/")
        path.startsWith("/mnt/pass_through/0/emulated/0/") ->
            "/storage/emulated/0/" + path.removePrefix("/mnt/pass_through/0/emulated/0/")
        else -> path
    }

    private fun readGroupTitle(group: Any?): String? = runCatching {
        group?.javaClass?.getField("title")?.get(group) as? String
    }.getOrNull()

    private fun isManagedWallpaperPath(path: String, settings: DynamicWallpaperPortSettings): Boolean {
        if (path.isBlank()) return false
        if (path.contains(DYN_WP_STAGED_SUBDIR)) return true
        if (settings.stagedMiRoot.isNotBlank() && path.startsWith(settings.stagedMiRoot)) return true
        if (settings.stagedThemeRoot.isNotBlank() && path.startsWith(settings.stagedThemeRoot)) return true
        return false
    }

    private fun resolveAllKeyFrameHint(videoPath: String): Boolean {
        val parentCfg = runCatching { File(File(videoPath).parentFile, "wallpaper_config.json") }.getOrNull()
        if (parentCfg != null && parentCfg.isFile) {
            val found = runCatching {
                val arr = JSONObject(parentCfg.readText(Charsets.UTF_8)).optJSONArray("wallpapers") ?: return@runCatching null
                val targetName = File(videoPath).name
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val vp = o.optString("videoPath")
                    if (vp == videoPath || File(vp).name == targetName) {
                        return@runCatching o.optInt("allKeyFrame", 1) == 1
                    }
                }
                null
            }.getOrNull()
            if (found != null) return found
        }
        return true
    }

    private fun isManagedActiveSlot(
        managerService: Any?,
        dataMapField: Field?,
        which: Int,
        settings: DynamicWallpaperPortSettings,
        alreadyAllKeyFrame: Boolean,
    ): Boolean {
        if (managerService == null || dataMapField == null) return false
        val map = runCatching { dataMapField.get(managerService) as? Map<*, *> }.getOrNull() ?: return false
        val data = map[which] ?: return false
        val type = runCatching {
            data.javaClass.getField("f2252b").get(data) as? String
        }.getOrNull()
        if (type != "video" && type != "default") return false
        if (alreadyAllKeyFrame) return true
        val paths = runCatching {
            data.javaClass.getField("f2259i").get(data) as? List<*>
        }.getOrNull().orEmpty()
        return paths.any { it is String && isManagedWallpaperPath(it, settings) }
    }
}
