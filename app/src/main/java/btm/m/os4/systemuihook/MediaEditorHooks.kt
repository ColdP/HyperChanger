// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.os4.systemuihook

import android.app.Activity
import android.content.Context
import android.content.ComponentName
import android.content.SharedPreferences
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.RelativeLayout
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import org.json.JSONObject
import java.io.InputStream
import java.lang.reflect.Executable
import java.nio.file.Path
import java.util.WeakHashMap

internal class MediaEditorHooks(
    private val module: XposedModule,
    private val preferences: () -> SharedPreferences?,
) {
    private val installed = mutableSetOf<Executable>()
    private val appearance = MediaEditorAppearanceHooks(module, preferences)
    private val buildingAiNavigation = ThreadLocal<Boolean>()
    private val localRenderRequested = WeakHashMap<Any, Boolean>()
    private val localRenderButtons = WeakHashMap<Any, Button>()
    private val leicaLocalRenderButtons = WeakHashMap<Any, Button>()
    private val translationCache = mutableMapOf<String, Map<String, String>>()
    @Volatile private var activeLegendaryMomentType: Int? = null
    private val booleanType = Boolean::class.javaPrimitiveType!!
    private val intType = Int::class.javaPrimitiveType!!
    private val longType = Long::class.javaPrimitiveType!!

    private fun filtersEnabled() = preferences()?.readMediaEditorAllFilters() == true
    private fun watermarksEnabled() =
        preferences()?.getBoolean(CameraModuleConfig.KEY_GALLERY_ALL_WATERMARKS, true) ?: true
    private fun aiAndPaletteEnabled() =
        preferences()?.getBoolean(CameraModuleConfig.KEY_GALLERY_PALETTE_UNLOCKED, false) == true
    private fun leicaUiEnabled() =
        preferences()?.getBoolean(CameraModuleConfig.KEY_LEICA_UI, true) ?: true
    private fun legendaryEnabled(): Boolean {
        val prefs = preferences()
        val master = prefs?.getBoolean(CameraModuleConfig.KEY_MASTER_ENABLED, true) ?: true
        if (!master) return false
        val xiaomi18 = prefs?.getBoolean(CameraModuleConfig.KEY_ALL_XIAOMI18_FEATURES, true) ?: true
        return xiaomi18 || aiAndPaletteEnabled()
    }

    /**
     * Gallery 5.4+ caches `MediaEditorProviderForGallery`'s capability bundle in
     * `SharedPreferences("media_editor_capabilities")` keyed by MediaEditor's `versionCode`.
     * Existing devices that already cached `is_legend_available=false` before installing or
     * updating HyperChanger never re-query the provider, blocking entry from Gallery into
     * "徕卡一瞬" (`MomentType=1`) secondary processing. Sync the cached flags on access.
     */
    fun installGalleryCapabilityCacheHook() {
        register("ContextImpl.getSharedPreferences(media_editor_capabilities)") {
            val contextImpl = Class.forName("android.app.ContextImpl")
            val getPrefs = contextImpl.getDeclaredMethod("getSharedPreferences", String::class.java, intType)
            bind(getPrefs) { chain ->
                val result = chain.proceed()
                if (legendaryEnabled() && chain.getArg(0) == "media_editor_capabilities" && result is SharedPreferences) {
                    if (!result.getBoolean("is_legend_available", false) ||
                        !result.getBoolean("is_xm_legend_available", false)
                    ) {
                        runCatching {
                            result.edit()
                                .putBoolean("is_legend_available", true)
                                .putBoolean("is_xm_legend_available", true)
                                .apply()
                            HookModuleLogger.log(
                                module,
                                ModuleLog.INFO,
                                TAG,
                                "Synced Gallery media_editor_capabilities cache: is_legend_available=true, is_xm_legend_available=true",
                            )
                        }
                    }
                }
                result
            }
        }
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
        if (legendaryEnabled() || watermarksEnabled()) {
            installLegendaryWatermarkHook(loader)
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
                        "method_is_xm_legend_available",
                        "method_is_legend_available" -> {
                            result.putBoolean("key_common_is_available", true)
                        }
                        "method_is_device_support_capabilities" -> {
                            result.putBoolean("method_is_xm_legend_available", true)
                            result.putBoolean("method_is_legend_available", true)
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

        // 2. Ensure Gallery queries receive both method_is_xm_legend_available=true ("传奇一瞬")
        //    and method_is_legend_available=true ("徕卡一瞬") even when AI unlock is off.
        installGalleryProviderHook(loader)

        // 2b. Route LegendaryActivity branding per photo based on EXIF MomentType:
        //     - MomentType=1 (or V1 legendmode) -> LEICA dark UI (`zv.q`, "徕卡一瞬")
        //     - MomentType=0                    -> XM_LEGEND UI (`zv.v`, "传奇一瞬")
        //     Also proactively warm up MediaEditor's native OpenCL refine SDKs (`ov.f` / `vq.j`).
        installLegendaryBrandingAndSdkPrefetch(loader)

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

        // 6. Inject a stacked full-width "Local Process" button below the original cloud start button
        //    in both LegendaryMiFragment (zv.v) and LegendaryLeicaFragment (zv.q) for M9 / M10-R,
        //    hide the free-quota hint line in zv.v, and intercept BaseLegendRenderProcess.e() to
        //    execute deep on-device computational Leica optical + tonal processing natively through
        //    LegendaryJobManager (auto-saving to DCIM and enabling Before/After comparison).
        installLegendaryLocalProcess(loader)
    }

    private fun installLegendaryBrandingAndSdkPrefetch(loader: ClassLoader) {
        val exifClass = runCatching { loader.resolve("qc.b") }.getOrNull()
        val exifStreamCtor = runCatching {
            exifClass?.getDeclaredConstructor(InputStream::class.java, intType)?.apply { isAccessible = true }
        }.getOrNull()
        val exifGetMakerNote = runCatching { exifClass?.getDeclaredMethod("B") }.getOrNull()
        val exifGetAttr = runCatching { exifClass?.getMethod("f", String::class.java) }.getOrNull()
        val makerNoteGet = runCatching { loader.resolve("qc.g").getDeclaredMethod("a", String::class.java) }.getOrNull()

        fun resolveMomentTypeForUri(context: Context, uri: Uri?): Int? {
            if (uri == null || exifStreamCtor == null || exifGetMakerNote == null || makerNoteGet == null) return null
            return runCatching {
                context.contentResolver.openInputStream(uri)?.use { stream ->
                    val exif = exifStreamCtor.newInstance(stream, 0)
                    val makerNote = exifGetMakerNote.invoke(exif)
                    if (makerNote != null) {
                        val ver = (makerNoteGet.invoke(makerNote, "MomentVersion") as? String)?.toIntOrNull() ?: 0
                        val type = (makerNoteGet.invoke(makerNote, "MomentType") as? String)?.toIntOrNull()
                        if (ver >= 2 && (type == 0 || type == 1)) return@use type
                    }
                    val v1 = (exifGetAttr?.invoke(exif, "legendmode") as? String)?.trim()?.toIntOrNull()
                    if (v1 == 1 || v1 == 2) return@use 1
                    null
                }
            }.getOrNull()
        }

        fun prefetchNativeOpenClSdks() {
            runCatching {
                val legendLoaderClass = loader.resolve("ov.f")
                val inst = legendLoaderClass.getDeclaredField("a").apply { isAccessible = true }.get(null)
                legendLoaderClass.getDeclaredMethod("f").invoke(inst)
            }
            runCatching {
                val monopanLoaderClass = loader.resolve("vq.j")
                val inst = monopanLoaderClass.getDeclaredField("a").apply { isAccessible = true }.get(null)
                monopanLoaderClass.getDeclaredMethod("h").invoke(inst)
            }
        }

        register("LegendaryActivity.onCreate") {
            val activityClass = loader.resolve("com.miui.mediaeditor.legendary.LegendaryActivity")
            val onCreate = activityClass.getDeclaredMethod("onCreate", Bundle::class.java)
            bind(onCreate) { chain ->
                if (legendaryEnabled()) {
                    val act = chain.thisObject as? Activity
                    if (act != null) {
                        val detected = resolveMomentTypeForUri(act, act.intent?.data)
                        activeLegendaryMomentType = detected ?: if (leicaUiEnabled()) 1 else 0
                        HookModuleLogger.log(
                            module,
                            ModuleLog.INFO,
                            TAG,
                            "LegendaryActivity onCreate: detectedMomentType=$detected -> active=$activeLegendaryMomentType",
                        )
                    }
                    prefetchNativeOpenClSdks()
                }
                chain.proceed()
            }
        }

        register("com.miui.mediaeditor.legendary.h\$a.a") {
            val brandingEnum = loader.resolve("com.miui.mediaeditor.legendary.h")
            val leicaVal = brandingEnum.getDeclaredField("b").apply { isAccessible = true }.get(null)
            val xmVal = brandingEnum.getDeclaredField("c").apply { isAccessible = true }.get(null)
            val companionClass = loader.resolve("com.miui.mediaeditor.legendary.h\$a")
            val resolveBranding = companionClass.getDeclaredMethod("a")
            bind(resolveBranding) { chain ->
                if (!legendaryEnabled()) return@bind chain.proceed()
                when (activeLegendaryMomentType) {
                    1 -> leicaVal
                    0 -> xmVal
                    else -> chain.proceed()
                }
            }
        }
    }

    private fun installLegendaryWatermarkHook(loader: ClassLoader) {
        register("CloudWatermarkMaker.a") {
            val makerClass = loader.resolve("com.miui.mediaeditor.photo.watermask.CloudWatermarkMaker")
            val watermarkItemClass = loader.resolve("com.xiaomi.cam.watermark.a")
            val target = makerClass.declaredMethods.firstOrNull { m ->
                m.name == "a" && m.parameterCount == 35 && m.parameterTypes[0] == watermarkItemClass
            } ?: return@register

            val folderField = watermarkItemClass.getDeclaredField("a").apply { isAccessible = true }
            val exifClass = loader.resolve("qc.b")
            val exifGetMakerNote = exifClass.getDeclaredMethod("B")
            val exifGetAttr = exifClass.getMethod("f", String::class.java)
            val makerNoteGet = loader.resolve("qc.g").getDeclaredMethod("a", String::class.java)
            val auxClass = loader.resolve("q80.g")
            val auxCtor = auxClass.getDeclaredConstructor().apply { isAccessible = true }
            val auxFilterField = auxClass.getDeclaredField("f").apply { isAccessible = true }

            bind(target) { chain ->
                if (!legendaryEnabled() && !watermarksEnabled()) return@bind chain.proceed()

                val watermarkItem = chain.getArg(0)
                if (watermarkItem != null) {
                    runCatching {
                        val dir = (folderField.get(watermarkItem) as? Path)?.toFile()
                        if (dir != null) CameraLegendaryWatermarkBadge.materializeInLeica88(dir)
                    }
                }

                val exif = chain.getArg(33)
                val aux = chain.getArg(34)
                val existingFilter = runCatching {
                    if (aux != null) auxFilterField.get(aux) as? String else null
                }.getOrNull()

                if (!existingFilter.isNullOrBlank()) {
                    return@bind chain.proceed()
                }

                val subMode = CameraLegendaryWatermarkBadge.resolveSubModeFromExif(
                    exif = exif,
                    exifGetMakerNote = exifGetMakerNote,
                    makerNoteGet = makerNoteGet,
                    exifGetAttr = exifGetAttr,
                )
                val label = if (subMode != null) CameraLegendaryWatermarkBadge.labelForSubMode(subMode) else null
                if (label == null) {
                    return@bind chain.proceed()
                }

                if (aux != null) {
                    val prev = runCatching { auxFilterField.get(aux) }.getOrNull()
                    try {
                        auxFilterField.set(aux, label)
                        return@bind chain.proceed()
                    } finally {
                        runCatching { auxFilterField.set(aux, prev) }
                    }
                } else {
                    val syntheticAux = runCatching {
                        auxCtor.newInstance().also { auxFilterField.set(it, label) }
                    }.getOrNull() ?: return@bind chain.proceed()
                    val args = chain.args.toTypedArray()
                    args[34] = syntheticAux
                    return@bind chain.proceed(args)
                }
            }
        }
    }

    private fun installLegendaryLocalProcess(loader: ClassLoader) {
        val fragmentClass = runCatching { loader.resolve("zv.v") }.getOrNull() ?: return
        val baseFragmentClass = runCatching { loader.resolve("zv.n") }.getOrNull() ?: return
        val bindingClass = runCatching { loader.resolve("rv.b") }.getOrNull() ?: return
        val activityClass = runCatching { loader.resolve("com.miui.mediaeditor.legendary.LegendaryActivity") }.getOrNull() ?: return
        val viewModelClass = runCatching { loader.resolve("com.miui.mediaeditor.legendary.j") }.getOrNull() ?: return
        val jobManagerClass = runCatching { loader.resolve("tv.r") }.getOrNull() ?: return
        val uiStateClass = runCatching { loader.resolve("com.miui.mediaeditor.legendary.f") }.getOrNull() ?: return

        val bindingField = runCatching { fragmentClass.getDeclaredField("M").apply { isAccessible = true } }.getOrNull() ?: return
        val isCloudField = runCatching { fragmentClass.getDeclaredField("U").apply { isAccessible = true } }.getOrNull() ?: return
        val uiStateField = runCatching { baseFragmentClass.getDeclaredField("e").apply { isAccessible = true } }.getOrNull() ?: return
        val getStartBtn = runCatching { baseFragmentClass.getDeclaredMethod("L0") }.getOrNull() ?: return
        val startContainerField = runCatching { bindingClass.getDeclaredField("i").apply { isAccessible = true } }.getOrNull() ?: return
        val startBgField = runCatching { bindingClass.getDeclaredField("h").apply { isAccessible = true } }.getOrNull() ?: return
        val startHintField = runCatching { bindingClass.getDeclaredField("j").apply { isAccessible = true } }.getOrNull()
        val startLoadingField = runCatching { bindingClass.getDeclaredField("k").apply { isAccessible = true } }.getOrNull()

        val getActivityMethod = runCatching { fragmentClass.getMethod("getActivity") }.getOrNull() ?: return
        val getViewModelMethod = runCatching { activityClass.getDeclaredMethod("y0") }.getOrNull() ?: return
        val renderProcessField = runCatching { viewModelClass.getDeclaredField("l").apply { isAccessible = true } }.getOrNull() ?: return
        val startRenderMethod = runCatching {
            viewModelClass.getDeclaredMethod("m0", Bitmap::class.java, booleanType)
        }.getOrNull() ?: return
        val isTaskRunningMethod = runCatching {
            jobManagerClass.getDeclaredMethod("x", Uri::class.java)
        }.getOrNull() ?: return

        val stateReadyClass = runCatching { loader.resolve("com.miui.mediaeditor.legendary.f\$g") }.getOrNull()
        val stateCancelClass = runCatching { loader.resolve("com.miui.mediaeditor.legendary.f\$a") }.getOrNull()
        val stateErrorClass = runCatching { loader.resolve("com.miui.mediaeditor.legendary.f\$b") }.getOrNull()

        fun dp(context: Context, value: Float): Int =
            TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, context.resources.displayMetrics).toInt()

        fun isStartableState(fragment: Any): Boolean {
            val state = runCatching { uiStateField.get(fragment) }.getOrNull() ?: return true
            return (stateReadyClass?.isInstance(state) == true) ||
                (stateCancelClass?.isInstance(state) == true) ||
                (stateErrorClass?.isInstance(state) == true)
        }

        fun hideQuotaHint(fragment: Any) {
            val isCloud = runCatching { isCloudField.getBoolean(fragment) }.getOrDefault(false)
            if (!isCloud) return
            runCatching {
                val binding = bindingField.get(fragment) ?: return@runCatching
                (startHintField?.get(binding) as? View)?.let { hint ->
                    if (hint.visibility != View.GONE) hint.visibility = View.GONE
                    if (hint.alpha != 0f) hint.alpha = 0f
                }
                (startLoadingField?.get(binding) as? View)?.let { loading ->
                    if (loading.visibility != View.GONE) loading.visibility = View.GONE
                }
            }
        }

        fun updateLocalButtonState(fragment: Any) {
            hideQuotaHint(fragment)
            val btn = synchronized(localRenderButtons) { localRenderButtons[fragment] } ?: return
            val isCloud = runCatching { isCloudField.getBoolean(fragment) }.getOrDefault(false)
            if (!isCloud) {
                if (btn.visibility != View.GONE) btn.visibility = View.GONE
                return
            }
            if (btn.visibility != View.VISIBLE) btn.visibility = View.VISIBLE
            val enabled = isStartableState(fragment)
            btn.isEnabled = enabled
            btn.alpha = if (enabled) 1.0f else 0.35f
        }

        fun ensureLocalButtonInjected(fragment: Any) {
            val isCloud = runCatching { isCloudField.getBoolean(fragment) }.getOrDefault(false)
            if (!isCloud) {
                updateLocalButtonState(fragment)
                return
            }
            hideQuotaHint(fragment)
            synchronized(localRenderButtons) {
                if (localRenderButtons[fragment] != null) {
                    updateLocalButtonState(fragment)
                    return
                }
            }
            runCatching {
                val binding = bindingField.get(fragment) ?: return
                val container = startContainerField.get(binding) as? FrameLayout ?: return
                val startBg = startBgField.get(binding) as? ImageView ?: return
                val startBtn = getStartBtn.invoke(fragment) as? Button ?: return
                val context = container.context

                val screenWidth = context.resources.displayMetrics.widthPixels
                val nativeBtnWidth = dp(context, 240f)
                val btnWidth = minOf(nativeBtnWidth, screenWidth - dp(context, 48f))
                val bgWidth = minOf(dp(context, 280f), screenWidth - dp(context, 16f))
                val bgHeight = dp(context, 85f)
                val btnHeight = dp(context, 50f)

                val refocusId = context.resources.getIdentifier("refocus_panel", "id", context.packageName)
                val refocusVisible = refocusId != 0 &&
                    (container.rootView?.findViewById<View>(refocusId)?.visibility == View.VISIBLE)
                val gap = dp(context, if (refocusVisible) 10f else 14f)
                val bottomMargin = dp(context, if (refocusVisible) 8f else 24f)

                container.layoutParams?.let { lp ->
                    lp.width = bgWidth
                    lp.height = ViewGroup.LayoutParams.WRAP_CONTENT
                    if (lp is ViewGroup.MarginLayoutParams) {
                        lp.bottomMargin = bottomMargin
                    }
                    container.layoutParams = lp
                }
                container.clipChildren = false
                container.clipToPadding = false

                // Reparent original glow + full-width start button on top, and stack the full-width
                // local process button directly beneath it to preserve the 240x50 button aspect ratio.
                (startBg.parent as? ViewGroup)?.removeView(startBg)
                (startBtn.parent as? ViewGroup)?.removeView(startBtn)

                val column = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER_HORIZONTAL
                    clipChildren = false
                    clipToPadding = false
                    layoutParams = FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        Gravity.CENTER_HORIZONTAL,
                    )
                }

                val topSlot = FrameLayout(context).apply {
                    clipChildren = false
                    clipToPadding = false
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        btnHeight,
                    )
                }
                startBg.layoutParams = FrameLayout.LayoutParams(
                    bgWidth,
                    bgHeight,
                    Gravity.CENTER,
                )
                startBtn.layoutParams = FrameLayout.LayoutParams(
                    btnWidth,
                    btnHeight,
                    Gravity.CENTER,
                )
                topSlot.addView(startBg)
                topSlot.addView(startBtn)

                val localBtn = Button(context).apply {
                    text = tr(context, "mediaeditor_legendary_local_render", "本地处理")
                    isAllCaps = false
                    isSingleLine = true
                    gravity = Gravity.CENTER
                    typeface = startBtn.typeface
                    setTextSize(TypedValue.COMPLEX_UNIT_PX, startBtn.textSize)
                    val editBgId = context.resources.getIdentifier("legendary_mi_render_edit_bg", "drawable", context.packageName)
                    if (editBgId != 0) {
                        setBackgroundResource(editBgId)
                    } else {
                        background = GradientDrawable().apply {
                            shape = GradientDrawable.RECTANGLE
                            cornerRadius = dp(context, 25f).toFloat()
                            setColor(0x33FFFFFF)
                            setStroke(dp(context, 1f), 0x44FFFFFF)
                        }
                    }
                    val onSurfaceId = context.resources.getIdentifier("on_surface", "color", context.packageName)
                    setTextColor(
                        if (onSurfaceId != 0) context.getColor(onSurfaceId) else Color.WHITE,
                    )
                    setPadding(dp(context, 16f), 0, dp(context, 16f), 0)
                    layoutParams = LinearLayout.LayoutParams(btnWidth, btnHeight).apply {
                        topMargin = gap
                    }
                    setOnClickListener {
                        runCatching {
                            val act = getActivityMethod.invoke(fragment) ?: return@runCatching
                            if (!activityClass.isInstance(act)) return@runCatching
                            val intent = act.javaClass.getMethod("getIntent").invoke(act) as? android.content.Intent
                            val uri = intent?.data
                            if (uri != null && (isTaskRunningMethod.invoke(null, uri) as? Boolean == true)) {
                                return@runCatching
                            }
                            val vm = getViewModelMethod.invoke(act) ?: return@runCatching
                            val process = renderProcessField.get(vm) ?: return@runCatching
                            synchronized(localRenderRequested) {
                                localRenderRequested[process] = true
                            }
                            isEnabled = false
                            alpha = 0.35f
                            val accepted = startRenderMethod.invoke(vm, null, false) as? Boolean == true
                            if (!accepted) {
                                synchronized(localRenderRequested) {
                                    localRenderRequested.remove(process)
                                }
                                updateLocalButtonState(fragment)
                            }
                        }.onFailure { err ->
                            HookModuleLogger.log(module, ModuleLog.WARN, TAG, "Local render click failed", err)
                            updateLocalButtonState(fragment)
                        }
                    }
                }

                column.addView(topSlot)
                column.addView(localBtn)
                container.addView(column)

                synchronized(localRenderButtons) {
                    localRenderButtons[fragment] = localBtn
                }
                updateLocalButtonState(fragment)
                HookModuleLogger.log(module, ModuleLog.INFO, TAG, "Injected stacked full-width local process button in LegendaryMiFragment")
            }.onFailure { err ->
                HookModuleLogger.log(module, ModuleLog.WARN, TAG, "Failed to inject local process button", err)
            }
        }

        register("zv.v.q1") {
            bind(fragmentClass.getDeclaredMethod("q1", booleanType)) { chain ->
                val res = chain.proceed()
                if (legendaryEnabled() && chain.thisObject != null) {
                    ensureLocalButtonInjected(chain.thisObject!!)
                }
                res
            }
        }
        register("zv.v.Z0") {
            bind(fragmentClass.getDeclaredMethod("Z0", uiStateClass)) { chain ->
                val res = chain.proceed()
                if (legendaryEnabled() && chain.thisObject != null) {
                    ensureLocalButtonInjected(chain.thisObject!!)
                    updateLocalButtonState(chain.thisObject!!)
                }
                res
            }
        }
        register("zv.v.s1") {
            bind(fragmentClass.getDeclaredMethod("s1")) { chain ->
                val res = chain.proceed()
                if (legendaryEnabled() && chain.thisObject != null) {
                    updateLocalButtonState(chain.thisObject!!)
                }
                res
            }
        }
        register("zv.v.l1") {
            bind(fragmentClass.getDeclaredMethod("l1")) { chain ->
                val res = chain.proceed()
                if (legendaryEnabled() && chain.thisObject != null) {
                    hideQuotaHint(chain.thisObject!!)
                }
                res
            }
        }

        // Also inject stacked full-width "Local Process" button into LegendaryLeicaFragment (zv.q)
        // for Leica dark UI ("徕卡一瞬") M9 / M10-R photos.
        val leicaFragmentClass = runCatching { loader.resolve("zv.q") }.getOrNull()
        val isCloudMethod = runCatching { viewModelClass.getDeclaredMethod("j0") }.getOrNull()
        val leicaHintField = runCatching { baseFragmentClass.getDeclaredField("n").apply { isAccessible = true } }.getOrNull()

        if (leicaFragmentClass != null && isCloudMethod != null) {
            fun isLeicaCloudMode(fragment: Any): Boolean {
                val act = runCatching { getActivityMethod.invoke(fragment) }.getOrNull() ?: return false
                if (!activityClass.isInstance(act)) return false
                val vm = runCatching { getViewModelMethod.invoke(act) }.getOrNull() ?: return false
                return runCatching { isCloudMethod.invoke(vm) as? Boolean == true }.getOrDefault(false)
            }

            fun updateLeicaLocalButtonState(fragment: Any) {
                val btn = synchronized(leicaLocalRenderButtons) { leicaLocalRenderButtons[fragment] } ?: return
                val startBtn = runCatching { getStartBtn.invoke(fragment) as? Button }.getOrNull()
                val shouldShow = isLeicaCloudMode(fragment) && (startBtn == null || startBtn.visibility == View.VISIBLE)
                val targetVis = if (shouldShow) View.VISIBLE else View.GONE
                if (btn.visibility != targetVis) btn.visibility = targetVis
                if (shouldShow) {
                    val enabled = isStartableState(fragment) && (startBtn?.isEnabled != false)
                    btn.isEnabled = enabled
                    btn.alpha = if (enabled) 1.0f else 0.35f
                }
            }

            fun ensureLeicaLocalButtonInjected(fragment: Any) {
                if (!isLeicaCloudMode(fragment)) {
                    updateLeicaLocalButtonState(fragment)
                    return
                }
                synchronized(leicaLocalRenderButtons) {
                    if (leicaLocalRenderButtons[fragment] != null) {
                        updateLeicaLocalButtonState(fragment)
                        return
                    }
                }
                runCatching {
                    val startBtn = getStartBtn.invoke(fragment) as? Button ?: return
                    val menuArea = startBtn.parent as? RelativeLayout ?: return
                    val context = menuArea.context
                    val btnHeight = dp(context, 50f)
                    val screenWidth = context.resources.displayMetrics.widthPixels
                    val startWidth = startBtn.layoutParams?.width?.takeIf { it > 0 } ?: dp(context, 216f)
                    val btnWidth = minOf(startWidth, screenWidth - dp(context, 48f))

                    // Shift native render_start up to make room for the stacked full-width local button
                    // within the 144dp menu_area: 12dp bottom + 50dp local + 10dp gap + 50dp cloud = 122dp.
                    (startBtn.layoutParams as? RelativeLayout.LayoutParams)?.let { lp ->
                        lp.width = btnWidth
                        lp.height = btnHeight
                        lp.bottomMargin = dp(context, 72f)
                        startBtn.layoutParams = lp
                    }
                    (leicaHintField?.get(fragment) as? View)?.let { hint ->
                        (hint.layoutParams as? ViewGroup.MarginLayoutParams)?.let { hlp ->
                            hlp.bottomMargin = dp(context, 6f)
                            hint.layoutParams = hlp
                        }
                    }

                    val localBtn = Button(context).apply {
                        text = tr(context, "mediaeditor_legendary_local_render", "本地处理")
                        isAllCaps = false
                        isSingleLine = true
                        gravity = Gravity.CENTER
                        typeface = startBtn.typeface
                        setTextSize(TypedValue.COMPLEX_UNIT_PX, startBtn.textSize)
                        val bgId = context.resources.getIdentifier("select_legendary_render_bg", "drawable", context.packageName)
                        if (bgId != 0) {
                            setBackgroundResource(bgId)
                        } else {
                            background = GradientDrawable().apply {
                                shape = GradientDrawable.RECTANGLE
                                cornerRadius = dp(context, 25f).toFloat()
                                setColor(0x2BFFFFFF)
                                setStroke(dp(context, 1f), 0x4DFFFFFF)
                            }
                        }
                        setTextColor(startBtn.textColors)
                        setPadding(dp(context, 20f), 0, dp(context, 20f), 0)
                        layoutParams = RelativeLayout.LayoutParams(btnWidth, btnHeight).apply {
                            addRule(RelativeLayout.ALIGN_PARENT_BOTTOM)
                            addRule(RelativeLayout.CENTER_HORIZONTAL)
                            bottomMargin = dp(context, 12f)
                        }
                        setOnClickListener {
                            runCatching {
                                val act = getActivityMethod.invoke(fragment) ?: return@runCatching
                                if (!activityClass.isInstance(act)) return@runCatching
                                val intent = act.javaClass.getMethod("getIntent").invoke(act) as? android.content.Intent
                                val uri = intent?.data
                                if (uri != null && (isTaskRunningMethod.invoke(null, uri) as? Boolean == true)) {
                                    return@runCatching
                                }
                                val vm = getViewModelMethod.invoke(act) ?: return@runCatching
                                val process = renderProcessField.get(vm) ?: return@runCatching
                                synchronized(localRenderRequested) {
                                    localRenderRequested[process] = true
                                }
                                isEnabled = false
                                alpha = 0.35f
                                val accepted = startRenderMethod.invoke(vm, null, false) as? Boolean == true
                                if (!accepted) {
                                    synchronized(localRenderRequested) {
                                        localRenderRequested.remove(process)
                                    }
                                    updateLeicaLocalButtonState(fragment)
                                }
                            }.onFailure { err ->
                                HookModuleLogger.log(module, ModuleLog.WARN, TAG, "Leica local render click failed", err)
                                updateLeicaLocalButtonState(fragment)
                            }
                        }
                    }

                    menuArea.addView(localBtn)
                    synchronized(leicaLocalRenderButtons) {
                        leicaLocalRenderButtons[fragment] = localBtn
                    }
                    updateLeicaLocalButtonState(fragment)
                    HookModuleLogger.log(module, ModuleLog.INFO, TAG, "Injected stacked full-width local process button in LegendaryLeicaFragment")
                }.onFailure { err ->
                    HookModuleLogger.log(module, ModuleLog.WARN, TAG, "Failed to inject Leica local process button", err)
                }
            }

            register("zv.n.c1") {
                bind(baseFragmentClass.getDeclaredMethod("c1", uiStateClass)) { chain ->
                    val res = chain.proceed()
                    val frag = chain.thisObject
                    if (legendaryEnabled() && frag != null && leicaFragmentClass.isInstance(frag)) {
                        ensureLeicaLocalButtonInjected(frag)
                        updateLeicaLocalButtonState(frag)
                    }
                    res
                }
            }
            register("zv.n.j1") {
                bind(baseFragmentClass.getDeclaredMethod("j1", booleanType)) { chain ->
                    val res = chain.proceed()
                    val frag = chain.thisObject
                    if (legendaryEnabled() && frag != null && leicaFragmentClass.isInstance(frag)) {
                        ensureLeicaLocalButtonInjected(frag)
                        updateLeicaLocalButtonState(frag)
                    }
                    res
                }
            }
            register("zv.q.p1") {
                val modeEnum = loader.resolve("com.miui.mediaeditor.legendary.e")
                bind(leicaFragmentClass.getDeclaredMethod("p1", modeEnum)) { chain ->
                    val res = chain.proceed()
                    val frag = chain.thisObject
                    if (legendaryEnabled() && frag != null) {
                        ensureLeicaLocalButtonInjected(frag)
                        updateLeicaLocalButtonState(frag)
                    }
                    res
                }
            }
        }

        // Intercept BaseLegendRenderProcess.e(Bitmap, Continuation) when local processing was triggered.
        register("vv.a.e") {
            val baseProcessClass = loader.resolve("vv.a")
            val continuationClass = loader.resolve("kp0.f")
            val processMethod = baseProcessClass.getDeclaredMethod("e", Bitmap::class.java, continuationClass)
            val callbackField = baseProcessClass.getDeclaredField("a").apply { isAccessible = true }
            val uriField = baseProcessClass.getDeclaredField("b").apply { isAccessible = true }
            val getCameraMode = baseProcessClass.getDeclaredMethod("n")
            val decodeFromUri = baseProcessClass.getDeclaredMethod("g", Uri::class.java)
            val copyGainmap = baseProcessClass.getDeclaredMethod("b", Bitmap::class.java, Bitmap::class.java)
            val callbackEmit = loader.resolve("vv.h\$b").getDeclaredMethod(
                "a",
                loader.resolve("com.miui.mediaeditor.legendary.entity.BizRenderResult"),
            )
            val loadingCtor = loader.resolve("com.miui.mediaeditor.legendary.entity.BizRenderResult\$Loading")
                .getDeclaredConstructor(intType)
            val successCtor = loader.resolve("com.miui.mediaeditor.legendary.entity.BizRenderResult\$Success")
                .getDeclaredConstructor(android.os.Parcelable::class.java)
            val errorCtor = loader.resolve("com.miui.mediaeditor.legendary.entity.BizRenderResult\$Error")
                .getDeclaredConstructor(intType, String::class.java)
            val handleResultCtor = loader.resolve("com.miui.mediaeditor.legendary.entity.LegendHandleResult")
                .getDeclaredConstructor(Bitmap::class.java, String::class.java, String::class.java)
            val unitInstance = loader.resolve("gp0.c0").getDeclaredField("a").apply { isAccessible = true }.get(null)

            bind(processMethod) { chain ->
                val proc = chain.thisObject ?: return@bind chain.proceed()
                val runLocal = synchronized(localRenderRequested) {
                    localRenderRequested.remove(proc) == true
                }
                if (!legendaryEnabled() || !runLocal) {
                    return@bind chain.proceed()
                }
                val callback = callbackField.get(proc)
                fun emitLoading(pct: Int) {
                    if (callback != null) {
                        runCatching { callbackEmit.invoke(callback, loadingCtor.newInstance(pct)) }
                    }
                }
                try {
                    emitLoading(8)
                    val srcUri = uriField.get(proc) as? Uri
                    val passedBmp = chain.getArg(0) as? Bitmap
                    val originBmp = (if (srcUri != null) {
                        runCatching { decodeFromUri.invoke(proc, srcUri) as? Bitmap }.getOrNull()
                    } else null) ?: passedBmp
                    val ownOrigin = originBmp != null && originBmp !== passedBmp
                    if (originBmp == null || originBmp.isRecycled) {
                        if (callback != null) {
                            callbackEmit.invoke(callback, errorCtor.newInstance(-1, "Decode origin failed"))
                        }
                        return@bind unitInstance
                    }
                    val cameraMode = runCatching { getCameraMode.invoke(proc) as? Int }.getOrNull() ?: 2
                    val rendered = MediaEditorLegendaryLocalRenderer.render(
                        source = originBmp,
                        cameraMode = cameraMode,
                        settings = preferences()?.readLegendaryImageSettings() ?: LegendaryImageSettings(),
                        loader = loader,
                        onProgress = { pct -> emitLoading(pct) },
                        log = { msg -> HookModuleLogger.log(module, ModuleLog.INFO, TAG, msg) },
                    )
                    val finalBmp = if (rendered != null) {
                        runCatching { copyGainmap.invoke(proc, originBmp, rendered) as? Bitmap }.getOrNull() ?: rendered
                    } else null
                    if (ownOrigin && finalBmp !== originBmp && !originBmp.isRecycled) {
                        originBmp.recycle()
                    }
                    if (finalBmp != null && callback != null) {
                        emitLoading(100)
                        val handleResult = handleResultCtor.newInstance(finalBmp, null, null)
                        callbackEmit.invoke(callback, successCtor.newInstance(handleResult))
                    } else if (callback != null) {
                        callbackEmit.invoke(callback, errorCtor.newInstance(-1, "Local render failed"))
                    }
                } catch (err: Throwable) {
                    HookModuleLogger.log(module, ModuleLog.WARN, TAG, "Local Legendary render failed", err)
                    if (callback != null) {
                        runCatching {
                            callbackEmit.invoke(callback, errorCtor.newInstance(-1, err.message ?: "Local render error"))
                        }
                    }
                }
                unitInstance
            }
        }
    }

    private fun tr(context: Context, key: String, fallback: String): String {
        val language = context.resources.configuration.locales.get(0)?.language.orEmpty()
        if (language != "en" && language != "ja") return fallback
        val strings = synchronized(translationCache) {
            translationCache.getOrPut(language) {
                runCatching {
                    val moduleContext = context.createPackageContext(
                        BuildConfig.APPLICATION_ID,
                        Context.CONTEXT_IGNORE_SECURITY,
                    )
                    val json = JSONObject(
                        moduleContext.assets.open("languages/$language.json")
                            .bufferedReader()
                            .use { it.readText() },
                    ).getJSONObject("strings")
                    buildMap {
                        json.keys().forEach { k -> put(k, json.optString(k)) }
                    }
                }.getOrDefault(emptyMap())
            }
        }
        return strings[key].orEmpty().ifEmpty { fallback }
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
