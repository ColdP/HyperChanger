// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 btm_m
package btm.m.os4.systemuihook

import android.app.Application
import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.os.Build
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.lang.reflect.Constructor
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.nio.ByteOrder
import java.nio.file.Path
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentHashMap

/**
 * Provides genuine Leica M9 / M3 Monopan / M10-R color & optical rendering for Camera 6.8's
 * Legendary Mode (0x100) on devices whose Camera HAL lacks native legendMode support.
 *
 * Architecture:
 * - Devices with native HAL support (`com.xiaomi.legendMode.capsInfo` or session key
 *   `com.xiaomi.sessionparams.legendMode`) are left completely untouched.
 * - On unsupported HALs, we bridge Camera 6.8's own CloudFilterItem -> OpenGL 3D LUT preview
 *   + MIVIRenderTag/MIVILutSaver capture pipeline using calibrated LUTs extracted from Xiaomi
 *   18 Pro Max (madrid), preserving full-resolution capture, UltraHDR, watermarks, and Live Photo.
 */
internal class CameraLegendaryHooks(
    private val module: XposedModule,
    private val enabled: () -> Boolean,
    private val leicaUi: () -> Boolean,
    readSettings: () -> LegendaryImageSettings,
    private val log: (String) -> Unit,
) {
    // MIVI caches LUT names until process exit. Keep preview and capture on the same revision.
    private val settings by lazy(readSettings)
    private val installed = mutableSetOf<Method>()
    private val nativeSupportCache = WeakHashMap<Any, Boolean>()
    private val attachedPreviewModules = WeakHashMap<Any, Boolean>()
    private val pictureInfoSubModes = WeakHashMap<Any, Int>()
    private val exifSubModes = WeakHashMap<Any, Int>()
    private val subModeTimeline = ArrayDeque<Pair<Long, Int>>()
    private val cloudItems = ConcurrentHashMap<Int, Any>()
    @Volatile private var legendaryEmulationActive = false
    @Volatile private var activeSyntheticFilterId = 0
    @Volatile private var lastSelectedSubMode = 1
    @Volatile private var loggedSupportState: Boolean? = null

    private fun recordSubMode(subMode: Int, timestampMs: Long = System.currentTimeMillis()) {
        val clamped = subMode.coerceIn(1, 3)
        synchronized(subModeTimeline) {
            val last = subModeTimeline.lastOrNull()
            if (last == null || last.second != clamped || timestampMs - last.first >= 250L) {
                subModeTimeline.addLast(timestampMs to clamped)
                while (subModeTimeline.size > 64) {
                    subModeTimeline.removeFirst()
                }
            }
        }
    }

    private fun lookupTimelineSubMode(captureTimeMs: Long): Int? {
        if (captureTimeMs <= 0L) return null
        synchronized(subModeTimeline) {
            for (idx in subModeTimeline.indices.reversed()) {
                val (ts, mode) = subModeTimeline[idx]
                if (ts <= captureTimeMs + 500L) {
                    return mode
                }
            }
        }
        return null
    }

    fun install(loader: ClassLoader) {
        val intType = Int::class.javaPrimitiveType!!
        val boolType = Boolean::class.javaPrimitiveType!!

        val camera2Module = runCatching {
            Class.forName("com.android.camera.module.Camera2Module", false, loader)
        }.getOrElse {
            log("Legendary emulation skipped: Camera2Module unavailable ($it)")
            return
        }
        val moduleIndexField = findField(camera2Module, "mModuleIndex") ?: run {
            log("Legendary emulation skipped: mModuleIndex unavailable")
            return
        }
        val cameraManagerField = findField(camera2Module, "mCameraManager")
        val callbackField = findField(camera2Module, "mCallback")

        val baseModuleClass = runCatching {
            Class.forName("com.android.camera.module.t", false, loader)
        }.getOrNull()
        val rendererTypeClass = runCatching {
            Class.forName("Ku.d", false, loader)
        }.getOrNull()
        val rendererFilterEnum = runCatching {
            rendererTypeClass?.getDeclaredField("f")?.apply { isAccessible = true }?.get(null)
        }.getOrNull()
        val renderEngineClass = runCatching {
            Class.forName("F8.l", false, loader)
        }.getOrNull()
        val addLocalRenderer = runCatching {
            if (renderEngineClass != null && rendererTypeClass != null) {
                renderEngineClass.getDeclaredMethod("V0", rendererTypeClass)
            } else null
        }.getOrNull()
        val removeLocalRenderer = runCatching {
            if (renderEngineClass != null && rendererTypeClass != null) {
                renderEngineClass.getDeclaredMethod("c1", rendererTypeClass)
            } else null
        }.getOrNull()

        val effectController = Class.forName("com.xiaomi.camera.effect.EffectController", false, loader)
        val effectGetInstance = effectController.getDeclaredMethod("u")
        val effectCurrentFilter = effectController.getDeclaredMethod("n")
        val effectSetFilter = effectController.getDeclaredMethod("e0", intType, intType)
        val effectSetCvStyle = effectController.getDeclaredMethod("b0", intType)

        val filterInfoClass = Class.forName("i3.b", false, loader)
        val filterNoneField = filterInfoClass.getDeclaredField("Q").apply { isAccessible = true }
        val cvStyleNoneField = filterInfoClass.getDeclaredField("S").apply { isAccessible = true }

        val cloudFilterClass = Class.forName("com.xiaomi.camera.cloudfilter.entity.CloudFilterItem", false, loader)
        val cloudFilterCtor = resolveCloudFilterConstructor(cloudFilterClass) ?: run {
            log("Legendary emulation skipped: CloudFilterItem constructor unavailable")
            return
        }

        val filterManager = Class.forName("si.c", false, loader)
        val resolveCloudFilter = filterManager.getDeclaredMethod("b", intType, intType)

        val lutSaver = Class.forName("com.xiaomi.camera.mivi.filter.MIVILutSaver", false, loader)
        val saveLutByFilterId = lutSaver.getDeclaredMethod("saveLutByFilterId", intType)

        val updateFilter2 = camera2Module.getDeclaredMethod("updateFilter", intType, intType)
        val updateFilter0 = camera2Module.getDeclaredMethod("updateFilter")
        val onInactive = camera2Module.getDeclaredMethod("onInactive")

        val legendaryComponentClass = Class.forName("r2.B", false, loader)
        val dataRepoMethod = Class.forName("g2.a", false, loader).getDeclaredMethod("a")
        val resolveComponent = dataRepoMethod.returnType.getMethod("x", Class::class.java)
        val getComponentValue = legendaryComponentClass.getMethod("getComponentValue", intType)

        val capsClass = Class.forName("l9.g", false, loader)
        val capsHasTag = capsClass.getDeclaredMethod("S0", String::class.java)
        val capsCharsField = capsClass.getDeclaredField("d").apply { isAccessible = true }

        fun filterNoneId(): Int = filterNoneField.getInt(null)
        fun cvStyleNoneId(): Int = cvStyleNoneField.getInt(null)

        fun resolveActiveProfile(): CameraLegendaryLutData.Profile {
            val selected = runCatching {
                val repo = dataRepoMethod.invoke(null)
                val component = resolveComponent.invoke(repo, legendaryComponentClass)
                if (component != null) getComponentValue.invoke(component, CameraLegendaryLutData.MODE_LEGENDARY) as? String
                else null
            }.getOrNull()
            return CameraLegendaryLutData.profileForKey(selected)
        }

        fun resolveCapabilities(moduleObj: Any?): Any? {
            if (moduleObj != null && cameraManagerField != null) {
                runCatching {
                    val manager = cameraManagerField.get(moduleObj)
                    if (manager != null) return manager.javaClass.getMethod("c").invoke(manager)
                }
            }
            return runCatching {
                val holder = Class.forName("v6.e", false, loader).getDeclaredMethod("R").invoke(null)
                holder?.javaClass?.getMethod("N")?.invoke(holder)
            }.getOrNull()
        }

        fun hasNativeLegendarySupport(moduleObj: Any?): Boolean? {
            val caps = resolveCapabilities(moduleObj) ?: return null
            synchronized(nativeSupportCache) {
                nativeSupportCache[caps]?.let { return it }
            }
            val nativeSupported = runCatching {
                val hasCapsInfo = capsHasTag.invoke(caps, "com.xiaomi.legendMode.capsInfo") as? Boolean == true
                if (hasCapsInfo) return@runCatching true
                val chars = capsCharsField.get(caps) as? CameraCharacteristics ?: return@runCatching false
                chars.availableSessionKeys?.any { it.name == "com.xiaomi.sessionparams.legendMode" } == true
            }.getOrDefault(false)
            synchronized(nativeSupportCache) {
                nativeSupportCache[caps] = nativeSupported
            }
            if (loggedSupportState != nativeSupported) {
                loggedSupportState = nativeSupported
                log("Legendary HAL native support=$nativeSupported (device=${Build.DEVICE}); " +
                    if (nativeSupported) "keeping native HAL pipeline" else "enabling Madrid 3D LUT pipeline")
            }
            return nativeSupported
        }

        fun shouldEmulate(moduleObj: Any?): Boolean {
            if (!enabled()) return false
            val nativeSupported = hasNativeLegendarySupport(moduleObj) ?: return false
            return !nativeSupported
        }

        fun currentApplication(): Application? = runCatching {
            Class.forName("android.app.ActivityThread").getMethod("currentApplication").invoke(null) as? Application
        }.getOrNull()

        fun ensureLutsMaterialized(): Boolean {
            val filesDir = currentApplication()?.filesDir ?: return false
            return runCatching { CameraLegendaryLutData.materializeIfNeeded(filesDir, settings) }
                .onFailure { log("Legendary LUT materialization failed: $it") }
                .getOrDefault(false)
        }

        fun resolveRenderEngine(moduleObj: Any?): Any? {
            if (moduleObj == null || callbackField == null) return null
            return runCatching {
                val callback = callbackField.get(moduleObj) ?: return null
                callback.javaClass.getMethod("xi").invoke(callback)
            }.getOrNull()
        }

        fun ensurePreviewFilterRendererAttached(moduleObj: Any?) {
            if (moduleObj == null || rendererFilterEnum == null || addLocalRenderer == null) return
            val engine = resolveRenderEngine(moduleObj) ?: return
            runCatching {
                addLocalRenderer.invoke(engine, rendererFilterEnum)
                synchronized(attachedPreviewModules) {
                    attachedPreviewModules[moduleObj] = true
                }
            }.onFailure { log("Legendary preview FilterBasicRender attach failed: $it") }
        }

        fun detachPreviewFilterRenderer(moduleObj: Any?) {
            if (moduleObj == null || rendererFilterEnum == null || removeLocalRenderer == null) return
            val wasAttached = synchronized(attachedPreviewModules) {
                attachedPreviewModules.remove(moduleObj) == true
            }
            if (!wasAttached) return
            val engine = resolveRenderEngine(moduleObj) ?: return
            runCatching {
                removeLocalRenderer.invoke(engine, rendererFilterEnum)
            }.onFailure { log("Legendary preview FilterBasicRender detach failed: $it") }
        }

        fun getOrCreateCloudItem(profile: CameraLegendaryLutData.Profile): Any =
            cloudItems.computeIfAbsent(profile.filterId) {
                cloudFilterCtor.newInstance(
                    0,                          // cameraId
                    "Legendary",                // modeName
                    1,                          // modeType
                    3,                          // categoryType
                    profile.extra,              // extra
                    profile.filterId,           // filterId
                    profile.slot,               // generalId
                    "",                         // imgUrl
                    "",                         // newImgUrl
                    "100",                      // initValue
                    profile.name,               // name
                    profile.nameId,             // nameId
                    "LUT",                      // renderType
                    "",                         // resUrl
                    "",                         // stringResUrl
                    true,                       // isLeicaFilter
                    "leica_support_devices",    // filterType
                    null,                       // filterTypeIconUrl
                    listOf("*"),                // supportDeviceList
                    emptyList<String>(),        // unSupportDeviceList
                )
            }

        // 1. Central CloudFilterItem resolver used by GPU preview, MIVIRenderTag, and MIVILutSaver.
        register(resolveCloudFilter, "legendary-cloud-filter") { chain ->
            val filterId = (chain.getArg(1) as? Int) ?: return@register chain.proceed()
            val profile = CameraLegendaryLutData.profileForFilterId(filterId)
                ?: return@register chain.proceed()
            runCatching {
                ensureLutsMaterialized()
                getOrCreateCloudItem(profile)
            }.onFailure {
                log("Legendary CloudFilterItem synthesis failed for $filterId: $it")
            }.getOrElse { chain.proceed() }
        }

        // 2. Intercept Camera2Module.updateFilter(int, int) in Legendary mode (0x100) to inject
        //    the calibrated Madrid 3D LUT and pre-upload it to the MIVI LUT directory.
        register(updateFilter2, "legendary-update-filter") { chain ->
            val moduleObj = chain.thisObject
            val mode = runCatching { moduleIndexField.getInt(moduleObj) }.getOrDefault(-1)
            if (mode != CameraLegendaryLutData.MODE_LEGENDARY) {
                legendaryEmulationActive = false
                activeSyntheticFilterId = 0
                return@register chain.proceed()
            }
            if (!shouldEmulate(moduleObj)) {
                legendaryEmulationActive = false
                activeSyntheticFilterId = 0
                return@register chain.proceed()
            }
            if (!ensureLutsMaterialized()) {
                return@register chain.proceed()
            }
            val profile = resolveActiveProfile()
            legendaryEmulationActive = true
            activeSyntheticFilterId = profile.filterId
            lastSelectedSubMode = profile.momentSubMode
            recordSubMode(profile.momentSubMode)
            ensurePreviewFilterRendererAttached(moduleObj)
            runCatching { saveLutByFilterId.invoke(null, profile.filterId) }
                .onFailure { log("Legendary MIVI LUT pre-save failed: $it") }
            runCatching {
                val controller = effectGetInstance.invoke(null)
                effectSetCvStyle.invoke(controller, cvStyleNoneId())
            }.onFailure { log("Legendary CV style clear failed: $it") }
            val args = chain.args.toTypedArray().also {
                it[0] = profile.filterId
                it[1] = 100
            }
            chain.proceed(args)
        }

        // 2b. LegendaryModule inherits BaseModule (com.android.camera.module.t) without overriding
        //     onRenderEngineCreate(), so RENDERER_FILTER (Ku.d.f) is never attached for live preview
        //     on devices lacking native ISP/HAL legendMode preview rendering. Attach Ku.d.f on create
        //     (and idempotently in updateFilter above) and detach on destroy.
        if (baseModuleClass != null && rendererFilterEnum != null && addLocalRenderer != null) {
            runCatching {
                val onRenderCreate = baseModuleClass.getDeclaredMethod("onRenderEngineCreate")
                register(onRenderCreate, "legendary-preview-render-create") { chain ->
                    val result = chain.proceed()
                    val moduleObj = chain.thisObject
                    val mode = runCatching { moduleIndexField.getInt(moduleObj) }.getOrDefault(-1)
                    if (mode == CameraLegendaryLutData.MODE_LEGENDARY && hasNativeLegendarySupport(moduleObj) != true) {
                        ensurePreviewFilterRendererAttached(moduleObj)
                    }
                    result
                }
            }.onFailure { log("Legendary onRenderEngineCreate hook unavailable: $it") }
            runCatching {
                val onRenderDestroy = baseModuleClass.getDeclaredMethod("onRenderEngineDestroy")
                register(onRenderDestroy, "legendary-preview-render-destroy") { chain ->
                    val moduleObj = chain.thisObject
                    val mode = runCatching { moduleIndexField.getInt(moduleObj) }.getOrDefault(-1)
                    if (mode == CameraLegendaryLutData.MODE_LEGENDARY) {
                        detachPreviewFilterRenderer(moduleObj)
                    }
                    chain.proceed()
                }
            }.onFailure { log("Legendary onRenderEngineDestroy hook unavailable: $it") }
        }

        // 3. Ensure LegendaryModule.onActive() applies the synthetic filter when entering 0x100.
        runCatching {
            val legendaryModule = Class.forName("com.android.camera.features.mode.legendary.LegendaryModule", false, loader)
            val onActive = legendaryModule.getDeclaredMethod("onActive")
            register(onActive, "legendary-on-active") { chain ->
                val result = chain.proceed()
                val moduleObj = chain.thisObject
                if (shouldEmulate(moduleObj)) {
                    runCatching {
                        val profile = resolveActiveProfile()
                        lastSelectedSubMode = profile.momentSubMode
                        recordSubMode(profile.momentSubMode)
                        ensurePreviewFilterRendererAttached(moduleObj)
                        val controller = effectGetInstance.invoke(null)
                        val current = (effectCurrentFilter.invoke(controller) as? Int) ?: -1
                        if (current != profile.filterId) {
                            updateFilter0.invoke(moduleObj)
                        }
                    }.onFailure { log("Legendary onActive filter sync failed: $it") }
                }
                result
            }
        }.onFailure { log("LegendaryModule.onActive hook unavailable: $it") }

        // 4. Clean up synthetic filter state when leaving Legendary mode so other modes stay unaffected.
        register(onInactive, "legendary-on-inactive") { chain ->
            val moduleObj = chain.thisObject
            val mode = runCatching { moduleIndexField.getInt(moduleObj) }.getOrDefault(-1)
            if (mode == CameraLegendaryLutData.MODE_LEGENDARY && legendaryEmulationActive) {
                legendaryEmulationActive = false
                activeSyntheticFilterId = 0
                runCatching {
                    val controller = effectGetInstance.invoke(null)
                    val current = (effectCurrentFilter.invoke(controller) as? Int) ?: -1
                    if (CameraLegendaryLutData.isSyntheticFilterId(current)) {
                        effectSetFilter.invoke(controller, filterNoneId(), 100)
                    }
                }.onFailure { log("Legendary onInactive cleanup failed: $it") }
            }
            chain.proceed()
        }

        // 5. Prevent AiSceneManager.setAiSceneEffect (m6.b.j) from resetting EffectController.h
        //    back to FILTER_NONE right after updateFilter(int, int) applies our Legendary LUT.
        runCatching {
            val aiSceneMgr = Class.forName("m6.b", false, loader)
            val moduleRefField = aiSceneMgr.getDeclaredField("a").apply { isAccessible = true }
            val setAiSceneEffect = aiSceneMgr.getDeclaredMethod("j", intType)
            register(setAiSceneEffect, "legendary-block-ai-filter-reset") { chain ->
                if (legendaryEmulationActive) {
                    val inLegendary = runCatching {
                        val ref = moduleRefField.get(chain.thisObject) as? java.lang.ref.Reference<*>
                        val mod = ref?.get()
                        val mode = mod?.javaClass?.getMethod("getModuleIndex")?.invoke(mod) as? Int
                        if (mode == CameraLegendaryLutData.MODE_LEGENDARY) true
                        else {
                            val current = (effectCurrentFilter.invoke(effectGetInstance.invoke(null)) as? Int) ?: -1
                            CameraLegendaryLutData.isSyntheticFilterId(current)
                        }
                    }.getOrDefault(false)
                    if (inLegendary) return@register null
                }
                chain.proceed()
            }
        }.onFailure { log("Legendary AI scene filter guard unavailable: $it") }

        // 6. Prevent Leica Authentic/Vibrant CV style (EffectController.b0) from stacking over
        //    M9 / M3 / M10-R while our synthetic Legendary filter is active.
        register(effectSetCvStyle, "legendary-block-cv-style-stack") { chain ->
            if (legendaryEmulationActive) {
                val incoming = (chain.getArg(0) as? Int) ?: cvStyleNoneId()
                val none = cvStyleNoneId()
                if (incoming != none) {
                    val current = runCatching {
                        (effectCurrentFilter.invoke(chain.thisObject) as? Int) ?: -1
                    }.getOrDefault(-1)
                    if (CameraLegendaryLutData.isSyntheticFilterId(current) || activeSyntheticFilterId != 0) {
                        return@register chain.proceed(arrayOf(none))
                    }
                }
            }
            chain.proceed()
        }

        // 6b. Capture the exact shutter-time M9/M3/M10-R subMode on each PictureInfo (rh.f) so
        //     asynchronous / out-of-order MIVI JPEG saves stamp the style active at capture time
        //     rather than whatever style the user switched to while MIVI was still processing.
        runCatching {
            val getPictureInfo = camera2Module.getDeclaredMethod("getPictureInfo", boolType)
            register(getPictureInfo, "legendary-capture-picture-info") { chain ->
                val result = chain.proceed()
                val moduleObj = chain.thisObject
                if (result != null && moduleObj != null) {
                    val mode = runCatching { moduleIndexField.getInt(moduleObj) }.getOrDefault(-1)
                    if (mode == CameraLegendaryLutData.MODE_LEGENDARY && shouldEmulate(moduleObj)) {
                        val subMode = CameraLegendaryLutData.profileForFilterId(activeSyntheticFilterId)?.momentSubMode
                            ?: runCatching { resolveActiveProfile().momentSubMode }.getOrDefault(lastSelectedSubMode)
                        synchronized(pictureInfoSubModes) {
                            pictureInfoSubModes[result] = subMode
                        }
                        recordSubMode(subMode)
                    }
                }
                result
            }
        }.onFailure { log("Legendary getPictureInfo hook unavailable: $it") }

        // 6c. Expose simulated camera model name ("M9" / "M3" / "M10-R") through EffectController.r(Context, int)
        //     so Leica watermarks (leica/89 vertical border & leica/88 bottom looks badge) and EXIF
        //     XiaomiAuxiliaryInfo.filterName render LEICA M9 / LEICA M3 / LEICA M10-R automatically.
        runCatching {
            val getFilterName = effectController.getDeclaredMethod("r", Context::class.java, intType)
            register(getFilterName, "legendary-watermark-filter-name") { chain ->
                val filterId = (chain.getArg(1) as? Int) ?: return@register chain.proceed()
                val label = CameraLegendaryWatermarkBadge.labelForFilterId(filterId)
                    ?: if (legendaryEmulationActive && filterId == filterNoneId()) {
                        CameraLegendaryWatermarkBadge.labelForSubMode(lastSelectedSubMode)
                    } else null
                label ?: chain.proceed()
            }
        }.onFailure { log("Legendary EffectController.r hook unavailable: $it") }

        // 6d. Materialize `leica_looks_{m3,m9,m10-r,m10r}_{black,white}.webp` inside `watermarks/leica/88/`
        //     before Camera resolves `@type_leica_looks` in `com.xiaomi.cam.watermark.a.w0(String)`.
        runCatching {
            val watermarkItem = Class.forName("com.xiaomi.cam.watermark.a", false, loader)
            val folderField = watermarkItem.getField("a")
            val applyFilterMethod = watermarkItem.getDeclaredMethod("w0", String::class.java)
            register(applyFilterMethod, "legendary-watermark-badge-materialize") { chain ->
                val filterArg = chain.getArg(0) as? String
                if (!filterArg.isNullOrBlank()) {
                    runCatching {
                        val dir = (folderField.get(chain.thisObject) as? Path)?.toFile()
                        if (dir != null) CameraLegendaryWatermarkBadge.materializeInLeica88(dir)
                    }
                }
                chain.proceed()
            }
        }.onFailure { log("Legendary watermark badge hook unavailable: $it") }

        // 7. Stamp authentic Xiaomi 18 Legendary EXIF + Xiaomi MakerNote metadata on photos shot in
        //    Legendary mode (0x100) so Gallery shows the "徕卡一瞬" (Leica LCC UI on, MomentType=1)
        //    or "传奇一瞬" (Leica LCC UI off, MomentType=0) badge and opens MediaEditor's
        //    LegendaryActivity screen with the exact per-shot M9/M3/M10-R mode.
        installLegendaryExifHooks(
            loader = loader,
            hasNativeSupport = { hasNativeLegendarySupport(null) },
            resolveSubMode = { pictureInfo, captureTimeMs, exifObj ->
                val fromPictureInfo = if (pictureInfo != null) {
                    synchronized(pictureInfoSubModes) { pictureInfoSubModes[pictureInfo] }
                } else null
                val fromExifCache = synchronized(exifSubModes) { exifSubModes[exifObj] }
                val fromTimeline = lookupTimelineSubMode(captureTimeMs)
                val fromActive = CameraLegendaryLutData.profileForFilterId(activeSyntheticFilterId)?.momentSubMode
                fromPictureInfo
                    ?: fromExifCache
                    ?: fromTimeline
                    ?: fromActive
                    ?: runCatching { resolveActiveProfile().momentSubMode }.getOrDefault(lastSelectedSubMode)
            },
        )

        // Verify constructor boolType usage isn't dropped if inspected later.
        check(boolType == Boolean::class.javaPrimitiveType)
        log("Installed Legendary mode real-LUT + preview + EXIF pipeline hooks (M9/M3/M10-R)")
    }

    private fun installLegendaryExifHooks(
        loader: ClassLoader,
        hasNativeSupport: () -> Boolean?,
        resolveSubMode: (pictureInfo: Any?, captureTimeMs: Long, exifObj: Any) -> Int,
    ) {
        val intType = Int::class.javaPrimitiveType!!
        val exifClass = runCatching { Class.forName("vf.b", false, loader) }.getOrNull() ?: return
        val makerNoteClass = runCatching { Class.forName("vf.g", false, loader) }.getOrNull() ?: return
        val exifAttrClass = runCatching { Class.forName("vf.b\$d", false, loader) }.getOrNull() ?: return
        val exifOutClass = runCatching { Class.forName("vf.b\$c", false, loader) }.getOrNull() ?: return

        val exifGetAttr = runCatching { exifClass.getMethod("f", String::class.java) }.getOrNull() ?: return
        val exifGetMakerNote = runCatching { exifClass.getDeclaredMethod("B") }.getOrNull() ?: return
        val exifIfdMapsField = runCatching { exifClass.getDeclaredField("f").apply { isAccessible = true } }.getOrNull() ?: return

        val makerNoteCtor = runCatching { makerNoteClass.getDeclaredConstructor(ByteArray::class.java).apply { isAccessible = true } }.getOrNull() ?: return
        val makerNoteGet = runCatching { makerNoteClass.getDeclaredMethod("a", String::class.java) }.getOrNull() ?: return
        val makerNoteSet = runCatching { makerNoteClass.getDeclaredMethod("c", String::class.java, String::class.java) }.getOrNull() ?: return
        val makerNoteWrite = runCatching { makerNoteClass.getDeclaredMethod("d", exifOutClass) }.getOrNull() ?: return

        val exifOutCtor = runCatching {
            exifOutClass.getDeclaredConstructor(OutputStream::class.java, ByteOrder::class.java).apply { isAccessible = true }
        }.getOrNull() ?: return
        val exifAttrCtor = runCatching {
            exifAttrClass.getDeclaredConstructor(intType, intType, ByteArray::class.java).apply { isAccessible = true }
        }.getOrNull() ?: return

        fun parseExifDateTimeMs(exifObj: Any): Long = runCatching {
            val dateStr = (exifGetAttr.invoke(exifObj, "DateTimeOriginal") as? String)
                ?: (exifGetAttr.invoke(exifObj, "DateTime") as? String)
                ?: return@runCatching -1L
            val parsed = SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US).parse(dateStr)?.time
                ?: return@runCatching -1L
            val subSecRaw = (exifGetAttr.invoke(exifObj, "SubSecTimeOriginal") as? String)
                ?: (exifGetAttr.invoke(exifObj, "SubSecTime") as? String)
            val millis = subSecRaw?.trim()?.take(3)?.padEnd(3, '0')?.toLongOrNull()?.coerceIn(0L, 999L) ?: 0L
            parsed + millis
        }.getOrDefault(-1L)

        fun stampLegendaryExif(
            exifObj: Any?,
            modeStart: Int,
            modeEnd: Int,
            pictureInfo: Any?,
            captureTimeMs: Long,
            source: String,
        ) {
            if (exifObj == null || !enabled()) return
            if (hasNativeSupport() == true) return
            runCatching {
                val modeStr = exifGetAttr.invoke(exifObj, "mode") as? String
                val modeNum = modeStr?.toIntOrNull()
                val isLegendary = modeNum == CameraLegendaryLutData.MODE_LEGENDARY ||
                    modeStart == CameraLegendaryLutData.MODE_LEGENDARY ||
                    modeEnd == CameraLegendaryLutData.MODE_LEGENDARY
                if (!isLegendary) return

                // Gallery 5.4.3.12 (libapp_gallery.so 0x12c1348..0x12c17c4):
                // MomentType=0 -> 0x439 (xiaomiEssential / "传奇一瞬") -> uses method_is_xm_legend_available.
                // MomentType=1 -> 0x436 (essential / "徕卡一瞬") -> uses method_is_legend_available.
                val targetMomentType = if (leicaUi()) 1 else 0
                val existing = exifGetMakerNote.invoke(exifObj)
                if (existing != null) {
                    val ver = (makerNoteGet.invoke(existing, "MomentVersion") as? String)?.toIntOrNull() ?: 0
                    val type = (makerNoteGet.invoke(existing, "MomentType") as? String)?.toIntOrNull() ?: -1
                    val sub = (makerNoteGet.invoke(existing, "MomentSubMode") as? String)?.toIntOrNull() ?: 0
                    if (ver >= 2 && type == targetMomentType && sub in 1..3) return
                }

                val effectiveTimeMs = if (captureTimeMs > 0L) captureTimeMs else parseExifDateTimeMs(exifObj)
                val subMode = resolveSubMode(pictureInfo, effectiveTimeMs, exifObj).coerceIn(1, 3)
                synchronized(exifSubModes) {
                    exifSubModes[exifObj] = subMode
                }
                val makerNote = existing ?: makerNoteCtor.newInstance(null as ByteArray?)
                makerNoteSet.invoke(makerNote, "MomentVersion", "2")
                makerNoteSet.invoke(makerNote, "MomentType", targetMomentType.toString())
                makerNoteSet.invoke(makerNote, "MomentSubMode", subMode.toString())
                makerNoteSet.invoke(makerNote, "MomentPro", "0")

                val baos = ByteArrayOutputStream()
                val out = exifOutCtor.newInstance(baos, ByteOrder.BIG_ENDIAN)
                makerNoteWrite.invoke(makerNote, out)
                val bytes = baos.toByteArray()
                if (bytes.isNotEmpty()) {
                    @Suppress("UNCHECKED_CAST")
                    val ifdMaps = exifIfdMapsField.get(exifObj) as? Array<MutableMap<String, Any>>
                    ifdMaps?.getOrNull(1)?.put("MakerNote", exifAttrCtor.newInstance(7, bytes.size, bytes))
                }
                log("Stamped Legendary EXIF (MomentVersion=2, MomentType=$targetMomentType, MomentSubMode=$subMode) at $source")
            }.onFailure {
                log("Legendary EXIF stamp skipped at $source: ${it.javaClass.simpleName}: ${it.message}")
            }
        }

        runCatching {
            val exifBuilder = Class.forName("l7.e\$a", false, loader)
            val exifField = exifBuilder.getDeclaredField("b").apply { isAccessible = true }
            val dateTakenField = exifBuilder.getDeclaredField("c").apply { isAccessible = true }
            val pictureInfoField = exifBuilder.getDeclaredField("f").apply { isAccessible = true }
            val modeStartField = exifBuilder.getDeclaredField("u").apply { isAccessible = true }
            val modeEndField = exifBuilder.getDeclaredField("v").apply { isAccessible = true }
            val buildMethod = exifBuilder.getDeclaredMethod("d")
            register(buildMethod, "legendary-exif-build") { chain ->
                val result = chain.proceed()
                val builder = chain.thisObject
                if (builder != null) {
                    stampLegendaryExif(
                        exifObj = exifField.get(builder),
                        modeStart = modeStartField.getInt(builder),
                        modeEnd = modeEndField.getInt(builder),
                        pictureInfo = pictureInfoField.get(builder),
                        captureTimeMs = dateTakenField.getLong(builder),
                        source = "l7.e\$a.d",
                    )
                }
                result
            }
        }.onFailure { log("Legendary EXIF build hook unavailable: $it") }

        runCatching {
            val writeMethod = exifClass.getDeclaredMethod("e0", exifOutClass)
            register(writeMethod, "legendary-exif-write") { chain ->
                stampLegendaryExif(chain.thisObject, -1, -1, null, -1L, "vf.b.e0")
                chain.proceed()
            }
        }.onFailure { log("Legendary EXIF write hook unavailable: $it") }

        runCatching {
            val parserClass = Class.forName("vf.a", false, loader)
            val jpegClass = Class.forName("Vh.f", false, loader)
            val parseWriteMethod = parserClass.getDeclaredMethod("j", jpegClass, exifClass)
            register(parseWriteMethod, "legendary-exif-parser") { chain ->
                stampLegendaryExif(chain.getArg(1), -1, -1, null, -1L, "vf.a.j")
                chain.proceed()
            }
        }.onFailure { log("Legendary EXIF parser hook unavailable: $it") }
    }

    private fun resolveCloudFilterConstructor(type: Class<*>): Constructor<*>? {
        val intType = Int::class.javaPrimitiveType!!
        val boolType = Boolean::class.javaPrimitiveType!!
        val strType = String::class.java
        val listType = List::class.java
        return runCatching {
            type.getDeclaredConstructor(
                intType, strType, intType, intType, strType, intType, intType,
                strType, strType, strType, strType, strType, strType, strType, strType,
                boolType, strType, strType, listType, listType,
            ).apply { isAccessible = true }
        }.getOrNull()
    }

    private fun findField(type: Class<*>, name: String): Field? =
        generateSequence(type as Class<*>?) { it.superclass }
            .mapNotNull { runCatching { it.getDeclaredField(name) }.getOrNull() }
            .firstOrNull()?.apply { isAccessible = true }

    private fun register(method: Method, id: String, callback: (XposedInterface.Chain) -> Any?) = synchronized(installed) {
        if (method !in installed) {
            method.isAccessible = true
            module.hook(method)
                .setPriority(XposedInterface.PRIORITY_HIGHEST)
                .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                .setId("camera2090:$id")
                .intercept { chain -> if (enabled()) callback(chain) else chain.proceed() }
            installed.add(method)
            log("Installed $id: $method")
        }
    }
}
