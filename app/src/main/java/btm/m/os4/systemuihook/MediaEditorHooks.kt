// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.os4.systemuihook

import android.content.Context
import android.content.ComponentName
import android.content.SharedPreferences
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import java.lang.reflect.Executable

internal class MediaEditorHooks(
    private val module: XposedModule,
    private val preferences: () -> SharedPreferences?,
) {
    private val installed = mutableSetOf<Executable>()
    private val appearance = MediaEditorAppearanceHooks(module, preferences)
    private val buildingAiNavigation = ThreadLocal<Boolean>()
    private val booleanType = Boolean::class.javaPrimitiveType!!
    private val intType = Int::class.javaPrimitiveType!!
    private val longType = Long::class.javaPrimitiveType!!

    private fun filtersEnabled() = preferences()?.readMediaEditorAllFilters() == true
    private fun watermarksEnabled() =
        preferences()?.getBoolean(CameraModuleConfig.KEY_GALLERY_ALL_WATERMARKS, true) ?: true
    private fun aiAndPaletteEnabled() =
        preferences()?.getBoolean(CameraModuleConfig.KEY_GALLERY_PALETTE_UNLOCKED, false) == true
    private fun legendaryEnabled(): Boolean {
        val prefs = preferences()
        val master = prefs?.getBoolean(CameraModuleConfig.KEY_MASTER_ENABLED, true) ?: true
        if (!master) return false
        val xiaomi18 = prefs?.getBoolean(CameraModuleConfig.KEY_ALL_XIAOMI18_FEATURES, true) ?: true
        return xiaomi18 || aiAndPaletteEnabled()
    }

    fun install(loader: ClassLoader) {
        appearance.install()
        if (filtersEnabled()) installFilters(loader)
        if (watermarksEnabled()) installWatermarks(loader)
        if (aiAndPaletteEnabled()) {
            installAdjustments(loader)
            installAi(loader)
        }
        if (legendaryEnabled()) {
            installLegendary(loader)
        }
    }

    private fun installFilters(loader: ClassLoader) {
        // The classic Leica branch supplies all six packaged LUTs on devices
        // without a native Leica catalog. The existing LCC branch runs first.
        method(loader, "jt.b", "a", booleanType) { chain ->
            if (filtersEnabled()) true else chain.proceed()
        }
        val string = String::class.java
        val list = List::class.java
        // The following pairs are supportDeviceList and unSupportDeviceList.
        // Keep processing type, photo/video scope, time windows and resources.
        register("b00.d.<init>") {
            val constructor = loader.resolve("b00.d").getDeclaredConstructor(
                intType, intType, string, intType, string, string, string, string, string, string,
                list, list, list, longType, longType, intType,
            )
            bind(constructor) { chain -> filterDeviceLists(chain, 11) }
        }
        register("we0.d.<init>") {
            val constructor = loader.resolve("we0.d").getDeclaredConstructor(
                intType, string, string, string, string, intType, string, string, string,
                list, list, list, longType, longType,
            )
            bind(constructor) { chain -> filterDeviceLists(chain, 10) }
        }
    }

    private fun filterDeviceLists(chain: XposedInterface.Chain, allowIndex: Int): Any? {
        if (!filtersEnabled()) return chain.proceed()
        val args = chain.args.toTypedArray()
        args[allowIndex] = listOf("*")
        args[allowIndex + 1] = emptyList<String>()
        return chain.proceed(args)
    }

    private fun installWatermarks(loader: ClassLoader) {
        register("y60.x0.a") {
            val config = loader.resolve("e70.c")
            bind(loader.resolve("y60.x0").getDeclaredMethod("a", config, List::class.java)) { chain ->
                if (watermarksEnabled()) chain.getArg(0) else chain.proceed()
            }
        }
        register("y60.e1.a") {
            val target = loader.resolve("y60.e1").getDeclaredMethod(
                "a", loader.resolve("k70.d"), String::class.java,
                loader.resolve("qc.b"), loader.resolve("q80.g"),
            )
            val success = loader.resolve("g70.a\$a").getDeclaredField("a").apply {
                isAccessible = true
            }.get(null)
            check(target.returnType.isInstance(success))
            bind(target) { chain ->
                if (watermarksEnabled() && chain.getArg(1) != null) success else chain.proceed()
            }
        }
        // The native catalog filter can delete a rejected template directory.
        // Its normal editor initializer already opts out of the filter.
        method(loader, "ml0.n0", "b", Void.TYPE, booleanType) { chain ->
            if (watermarksEnabled()) null else chain.proceed()
        }
    }

    private fun installAdjustments(loader: ClassLoader) {
        for (name in listOf("s1", "t1", "u1", "v1", "w1", "k1", "l1", "m1", "n1", "r1")) {
            method(loader, "uw.$name", "test", booleanType, Any::class.java) { chain ->
                if (aiAndPaletteEnabled()) false else chain.proceed()
            }
        }
    }

    private fun installAi(loader: ClassLoader) {
        // Use the native full navigation branch on lite and intermediate devices.
        method(loader, "s60.k", "v", Any::class.java, Any::class.java) { chain ->
            if (!aiAndPaletteEnabled() || buildingAiNavigation.get() == true) {
                chain.proceed()
            } else {
                buildingAiNavigation.set(true)
                try {
                    chain.proceed()
                } finally {
                    buildingAiNavigation.remove()
                }
            }
        }
        for (name in listOf("b", "c")) {
            method(loader, "tt.a", name, booleanType) { chain ->
                if (buildingAiNavigation.get() == true) false else chain.proceed()
            }
        }
        installAiNavigationFilter(loader)
        installAssistantWhitelist(loader)
        for ((owner, name) in listOf(
            "ht.a" to "a", "ht.d" to "b", "ht.f" to "a", "ht.g" to "a",
            "ht.i0" to "a", "ht.k" to "a", "ht.c0" to "a",
        )) {
            method(loader, owner, name, booleanType) { chain ->
                if (aiAndPaletteEnabled()) true else chain.proceed()
            }
        }
        installAiModelCatalog(loader)
        installAiProviders(loader)
    }

    private fun installAssistantWhitelist(loader: ClassLoader) {
        register("ht.b.a") {
            val owner = loader.resolve("ht.b")
            val whitelistField = owner.getDeclaredField("a").apply { isAccessible = true }
            val target = owner.getDeclaredMethod("a")
            check(target.returnType == booleanType && whitelistField.type == Set::class.java)
            bind(target) { chain ->
                val device = Build.DEVICE
                if (!aiAndPaletteEnabled() || device.isNullOrBlank() || !hasAssistantHost()) {
                    chain.proceed()
                } else {
                    @Suppress("UNCHECKED_CAST")
                    val whitelist = whitelistField.get(null) as MutableSet<String>
                    synchronized(whitelist) {
                        val added = whitelist.add(device)
                        try {
                            chain.proceed()
                        } finally {
                            if (added) whitelist.remove(device)
                        }
                    }
                }
            }
        }
    }

    private fun hasAssistantHost(): Boolean = runCatching {
        val context = Class.forName("android.app.ActivityThread")
            .getMethod("currentApplication").invoke(null) as? Context ?: return false
        val manager = context.packageManager
        val bot = manager.getApplicationInfo("com.aios.osbot", 0)
        val service = manager.getServiceInfo(
            ComponentName("com.miui.voiceassist", "com.aios.osbot.external.ExternalAgentService"), 0,
        )
        bot.enabled && service.applicationInfo.enabled && service.enabled && service.exported &&
            service.permission == ASSISTANT_PERMISSION &&
            context.checkSelfPermission(ASSISTANT_PERMISSION) == PackageManager.PERMISSION_GRANTED
    }.getOrDefault(false)

    private fun installAiNavigationFilter(loader: ClassLoader) {
        register("kt.c.b") {
            val path = loader.resolve("kt.c\$a").getDeclaredField("a").apply { isAccessible = true }
            bind(loader.resolve("kt.c").getDeclaredMethod("b", ArrayList::class.java)) { chain ->
                if (!aiAndPaletteEnabled()) {
                    chain.proceed()
                } else {
                    @Suppress("UNCHECKED_CAST")
                    val entries = chain.getArg(0) as ArrayList<Any>
                    val entriesBeforeFiltering = entries.toList()
                    val result = chain.proceed()
                    val retained = entries.toSet()
                    entries.clear()
                    entries.addAll(entriesBeforeFiltering.filter { it in retained || path.get(it) in AI_MENU_PATHS })
                    result
                }
            }
        }
    }

    private fun installAiModelCatalog(loader: ClassLoader) {
        register("jo.j.<init>") {
            val constructor = loader.resolve("jo.j").getDeclaredConstructor(
                loader.resolve("jo.i\$a"), intType, loader.resolve("jo.b"), intType,
                booleanType, booleanType, String::class.java, intType,
            )
            bind(constructor) { chain ->
                val model = (chain.getArg(0) as? Enum<*>)?.name
                // Empty model keys are placeholders, including the cloud action router.
                if (!aiAndPaletteEnabled() || model !in AI_MODELS || (chain.getArg(6) as? String).isNullOrEmpty()) {
                    chain.proceed()
                } else {
                    val args = chain.args.toTypedArray()
                    args[5] = true
                    chain.proceed(args)
                }
            }
        }
    }

    private fun installAiProviders(loader: ClassLoader) {
        method(loader, "com.miui.mediaeditor.provider.AiActionProvider", "a", booleanType, String::class.java) { chain ->
            val action = (chain.getArg(0) as? String)
                ?.takeIf { it.startsWith(PHOTO_ACTION_PREFIX) }
                ?.substringAfter(PHOTO_ACTION_PREFIX)
                ?.substringBefore("]:")
            val result = chain.proceed()
            if (aiAndPaletteEnabled() && action in AI_PHOTO_ACTIONS) true else result
        }
        installGalleryProviderHook(loader)
    }

    private fun installGalleryProviderHook(loader: ClassLoader) {
        method(
            loader, "com.miui.mediaeditor.provider.MediaEditorProviderForGallery", "call", Bundle::class.java,
            String::class.java, String::class.java, Bundle::class.java,
        ) { chain ->
            val result = chain.proceed() as? Bundle
            val methodName = chain.getArg(0) as? String
            if (result != null) {
                val aiKey = GALLERY_DEVICE_QUERIES[methodName]
                if (aiAndPaletteEnabled() && aiKey != null && result.containsKey(aiKey)) {
                    result.putBoolean(aiKey, true)
                }
                if (legendaryEnabled()) {
                    when (methodName) {
                        "method_is_xm_legend_available" -> {
                            result.putBoolean("key_common_is_available", true)
                        }
                        "method_is_device_support_capabilities" -> {
                            if (result.containsKey("method_is_xm_legend_available")) {
                                result.putBoolean("method_is_xm_legend_available", true)
                            }
                        }
                    }
                }
            }
            result
        }
    }

    private fun installLegendary(loader: ClassLoader) {
        // 1. Unlock XM_LEGEND ("传奇一瞬") availability check (ht.t.a), which gates Gallery
        //    badge/provider queries, LegendaryActivity branding, and recent-tasks registration.
        register("ht.t.a") {
            val isLeicaPhone = runCatching {
                loader.resolve("tt.a").getDeclaredMethod("g")
            }.getOrNull()
            val target = loader.resolve("ht.t").getDeclaredMethod("a")
            check(target.returnType == booleanType)
            bind(target) { chain ->
                val result = chain.proceed()
                if (!legendaryEnabled()) return@bind result
                val nativeLeicaPhone = runCatching { isLeicaPhone?.invoke(null) as? Boolean == true }.getOrDefault(false)
                if (nativeLeicaPhone) result else true
            }
        }

        // 2. Ensure Gallery queries receive method_is_xm_legend_available=true even when AI unlock is off.
        installGalleryProviderHook(loader)

        // 3. Adapt non-Xiaomi-18 Build.DEVICE in CreateLegendV2TaskParams and PreCheckBillingParam
        //    to "madrid" so both Xiaomi's billing pre-check (which unlocks the cloud render button
        //    for M9/M10-R in LegendaryMiFragment) and cloud Legendary V2 task creation accept requests
        //    from emulated Legendary photos.
        register("CreateLegendV2TaskParams.<init>") {
            val str = String::class.java
            val ctor = loader.resolve("com.miui.mediaeditor.aigc.cloud.internal.legend.api.entity.CreateLegendV2TaskParams")
                .getDeclaredConstructor(
                    str, str, str, str, str, intType,
                    Float::class.javaObjectType, Integer::class.javaObjectType, Integer::class.javaObjectType,
                )
            bind(ctor) { chain ->
                if (!legendaryEnabled()) return@bind chain.proceed()
                val deviceName = chain.getArg(4) as? String
                if (deviceName != null && deviceName in LEGEND_V2_SUPPORTED_DEVICES) {
                    chain.proceed()
                } else {
                    val args = chain.args.toTypedArray()
                    args[4] = "madrid"
                    chain.proceed(args)
                }
            }
        }
        register("PreCheckBillingParam.<init>") {
            val str = String::class.java
            val ctor = loader.resolve("com.miui.mediaeditor.aicr.ai_points.internal.api.entity.PreCheckBillingParam")
                .getDeclaredConstructor(str, str, intType, str)
            bind(ctor) { chain ->
                if (!legendaryEnabled()) return@bind chain.proceed()
                val taskType = chain.getArg(3) as? String
                val deviceName = chain.getArg(1) as? String
                if (taskType == "legendV2" && (deviceName == null || deviceName !in LEGEND_V2_SUPPORTED_DEVICES)) {
                    val args = chain.args.toTypedArray()
                    args[1] = "madrid"
                    chain.proceed(args)
                } else {
                    chain.proceed()
                }
            }
        }

        // 4. For emulated Legendary V2 photos (MomentVersion>=2, MomentSubMode in 1..3) without
        //    dual-file XMP LegendInfo, synthesize a main-image LegendInfo (meta=null) so:
        //    - M3 (subMode=2) passes LegendaryActivity's m3-check and decodes the main JPEG locally;
        //    - M9 (subMode=1) and M10-R (subMode=3) expose their exact Legend.M9 / Legend.M10R type
        //      for UI & telemetry while meta=null keeps V2RefineRenderProcess uploading the main JPEG
        //      directly and returning the cloud-rendered bitmap cleanly.
        register("com.miui.gallery.editor.photo.app.a.p") {
            val draftManager = loader.resolve("com.miui.gallery.editor.photo.app.a")
            val getExtraInfo = draftManager.getDeclaredMethod("p")
            val getExif = draftManager.getDeclaredMethod("m")
            val xmpInfoClass = loader.resolve("sw.u")
            val legendInfoField = xmpInfoClass.getDeclaredField("l").apply { isAccessible = true }
            val legendInfoClass = loader.resolve("d30.g")
            val legendInfoCtor = legendInfoClass.getDeclaredConstructor(
                intType, intType, intType, intType, String::class.java,
                intType, booleanType, intType, String::class.java,
                loader.resolve("d30.i"), loader.resolve("d30.h"),
            ).apply { isAccessible = true }
            val exifGetMakerNote = loader.resolve("qc.b").getDeclaredMethod("B")
            val makerNoteGet = loader.resolve("qc.g").getDeclaredMethod("a", String::class.java)
            bind(getExtraInfo) { chain ->
                val info = chain.proceed()
                if (!legendaryEnabled() || info == null) return@bind info
                runCatching {
                    if (legendInfoField.get(info) != null) return@runCatching
                    val exif = getExif.invoke(chain.thisObject) ?: return@runCatching
                    val makerNote = exifGetMakerNote.invoke(exif) ?: return@runCatching
                    val ver = (makerNoteGet.invoke(makerNote, "MomentVersion") as? String)?.toIntOrNull() ?: 0
                    val sub = (makerNoteGet.invoke(makerNote, "MomentSubMode") as? String)?.toIntOrNull() ?: 0
                    val legendType = if (ver >= 2) {
                        when (sub) {
                            1 -> "Legend.M9"
                            2 -> "Legend.MONOPAN"
                            3 -> "Legend.M10R"
                            else -> null
                        }
                    } else null
                    if (legendType != null) {
                        val synthetic = legendInfoCtor.newInstance(
                            0, 0, 0, 0, legendType, 0, true, 0, "", null, null,
                        )
                        legendInfoField.set(info, synthetic)
                    }
                }
                info
            }
        }

        // 5. Wrap emulated M9 / M10-R photos (missing Xiaomi 18 MiContainer XMP + M9Msg protobuf)
        //    into a spec-compliant container JPEG (with go_backup=true) right before uploading to
        //    Xiaomi's `/aiPhotoCloud/api/legendV2/create` backend so the server accepts the main JPEG
        //    instead of failing with errCode=21 ("该图片暂不支持").
        register("vv.d0.k") {
            val refineProcess = loader.resolve("vv.d0")
            val cloudUpload = refineProcess.getDeclaredMethod("k", Uri::class.java)
            val getCameraMode = loader.resolve("vv.a").getDeclaredMethod("n")
            bind(cloudUpload) { chain ->
                if (!legendaryEnabled()) return@bind chain.proceed()
                val uploadUri = chain.getArg(0) as? Uri ?: return@bind chain.proceed()
                val mode = runCatching { getCameraMode.invoke(chain.thisObject) as? Int }.getOrNull() ?: 0
                if (mode != 2 && mode != 3) return@bind chain.proceed()
                val context = runCatching {
                    Class.forName("android.app.ActivityThread")
                        .getMethod("currentApplication").invoke(null) as? Context
                }.getOrNull() ?: return@bind chain.proceed()
                val wrapped = runCatching {
                    MediaEditorLegendaryContainer.wrapForCloudUpload(context, uploadUri, mode) { msg ->
                        HookModuleLogger.log(module, ModuleLog.INFO, TAG, msg)
                    }
                }.onFailure { err ->
                    HookModuleLogger.log(module, ModuleLog.WARN, TAG, "LegendV2 upload wrap failed", err)
                }.getOrNull()
                if (wrapped != null) {
                    chain.proceed(arrayOf(wrapped))
                } else {
                    chain.proceed()
                }
            }
        }
    }

    private fun method(
        loader: ClassLoader, owner: String, name: String, returnType: Class<*>,
        vararg parameters: Class<*>, callback: (XposedInterface.Chain) -> Any?,
    ) = register("$owner.$name") {
        val target = loader.resolve(owner).getDeclaredMethod(name, *parameters)
        check(target.returnType == returnType)
        bind(target, callback)
    }

    private fun bind(target: Executable, callback: (XposedInterface.Chain) -> Any?) {
        synchronized(installed) {
            if (target in installed) return
            target.isAccessible = true
            module.hook(target)
                .setPriority(XposedInterface.PRIORITY_HIGHEST)
                .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                .setId("media-editor-2.10.43.3.4:${target.declaringClass.name}:${target.name}")
                .intercept { callback(it) }
            installed.add(target)
        }
        HookModuleLogger.log(module, ModuleLog.INFO, TAG, "Installed $target")
    }

    private inline fun register(target: String, block: () -> Unit) {
        try {
            block()
        } catch (error: ReflectiveOperationException) {
            HookModuleLogger.log(module, ModuleLog.WARN, TAG, "Unable to resolve $target", error)
        } catch (error: RuntimeException) {
            HookModuleLogger.log(module, ModuleLog.WARN, TAG, "Unable to install $target", error)
        } catch (error: LinkageError) {
            HookModuleLogger.log(module, ModuleLog.WARN, TAG, "Unable to link $target", error)
        }
    }

    private fun ClassLoader.resolve(name: String): Class<*> = Class.forName(name, false, this)

    companion object {
        private const val TAG = "MediaEditor"
        private const val ASSISTANT_PERMISSION = "com.aios.osbot.permission.EXTERNAL_AGENT"
        private const val PHOTO_ACTION_PREFIX = "urn:aiot-spec-v3:com.mi.phones:action:[com.miui.mediaeditor/photo/"
        private val AI_MENU_PATHS = setOf(
            "/ai_camera_movement/provider", "/ai_composition/provider",
            "/bokeh/provider", "/matting/provider", "/sky/provider", "/beautification/provider",
            "/deblur/provider", "/certificates/provider", "/superportrait/provider",
            "/outpaint/provider", "/image_enhancer/provider",
            "/virtualization/provider", "/aiemote/provider", "/eliminate/provider",
            "/ai_beautify/provider", "/aibeauty/provider", "/facebeauty/provider",
            "/faceshape/provider", "/bodybeauty/provider",
        )
        private val AI_MODELS = setOf(
            "INOUTPAINT", "IMAGE_EDGE_CLOUD", "IMAGE_EDGE_CLOUD_ENHANCE", "AIBEAUTIFY", "ELIMINATE",
            "AI_EMOTE_EDGE_CLOUD", "AUTO_ENHANCE", "MAGIC_MATTING", "IMAGE_BOKEH", "CHANGES_SKY",
            "AI_REMOVER", "VIRTUALIZATION", "MODULE_GLARE", "DEBLUR", "AI_COMPOSITION",
        )
        private val AI_PHOTO_ACTIONS = setOf(
            "auto-beauty", "face-beauty", "face-beauty-acne", "face-beauty-skin", "face-shape",
            "face-shape-extra", "body-beauty", "body-beauty-slim", "body-beauty-extra",
            "virtualization-portrait", "magic-sky", "reflection-eliminate", "super-portrait",
            "image-quality-restoration", "ai-cloud-function", "ai-cloud-function-super-editor",
        )
        private val GALLERY_DEVICE_QUERIES = mapOf(
            "method_is_device_support_magic_matting" to "key_common_is_support",
            "method_is_device_support_id_photo" to "key_common_is_support",
            "method_is_device_support_art_still" to "key_common_is_support",
        )
        private val LEGEND_V2_SUPPORTED_DEVICES = setOf("madrid", "hongkong", "nezha")

        @JvmStatic
        fun matches(info: ApplicationInfo): Boolean {
            if (info.packageName != CameraModuleConfig.MEDIA_EDITOR_PACKAGE) return false
            return runCatching {
                val activityThread = Class.forName("android.app.ActivityThread")
                val thread = activityThread.getMethod("currentActivityThread").invoke(null)
                val context = activityThread.getMethod("getSystemContext").invoke(thread) as Context
                val apk = context.packageManager.getPackageArchiveInfo(info.sourceDir, 0)
                apk?.packageName == CameraModuleConfig.MEDIA_EDITOR_PACKAGE &&
                    apk.versionName == "2.10.43.3.4" && apk.longVersionCode == 210994334L
            }.getOrDefault(false)
        }
    }
}
