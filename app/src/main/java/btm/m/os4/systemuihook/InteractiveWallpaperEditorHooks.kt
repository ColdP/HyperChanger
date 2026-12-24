// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 btm_m
package btm.m.os4.systemuihook

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.Toast
import android.widget.TextView
import io.github.libxposed.api.XposedInterface.ExceptionMode
import org.json.JSONObject
import java.io.File

/** Add a separate preset to the editor. Filtering the library never changes the active wallpaper. */
internal class InteractiveWallpaperEditorHooks(private val module: HyperSystemUiModule) {
    private val prefix = "hc_persona3_v1_"
    private val standalone = "classic"
    private val folder = "hc_persona3_v1"
    // Separate from Android (0x01) and the host (0x7f) resource namespaces.
    private val titleId = 0x7e503352
    private val trackFile = "linkage-aod.mp4"
    private val editor = "com.miui.keyguard.editor."
    private val directories = java.util.concurrent.ConcurrentHashMap<String, File>()
    private fun sceneFolder(id: String) = if (id == PersonaTrack.LEGACY) folder else "$folder/$id"
    private fun template(id: String, base: String) = prefix + if (id == PersonaTrack.LEGACY) base else "${id}_$base"
    private fun sourceId(path: Any?, frame: String): String? {
        if (path == "$folder/$frame") return PersonaTrack.LEGACY
        if (path !is String || !path.startsWith("$folder/")) return null
        val id = path.removePrefix("$folder/").substringBefore('/')
        return id.takeIf { PersonaTrack.idPattern.matches(it) && path == "$folder/$it/$frame" }
    }
    private fun source(id: String) = checkNotNull(PersonaSource.find(module, id))
    private var installed = false
    private val foregrounds = java.util.concurrent.ConcurrentHashMap<String, Boolean>()
    private val depthPreview = "depth-preview.mp4"
    private val depthTrack = "depth-linkage.mp4"
    private val topPreset = "kg_all_in_one_plus1_style1"
    private var depthSupported = false
    private fun hasForeground(id: String) = depthSupported && foregrounds[id] == true

    private fun warn(step: String, error: Throwable) {
        HookModuleLogger.log(module, ModuleLog.WARN, "HyperSystemUiHook", "P3R editor $step", error)
    }

    private fun reportApplyFailure(context: Context) {
        Handler(Looper.getMainLooper()).post {
            runCatching {
                val message = UnlockIslandRuntime.tr(context, "dyn_wp_interactive_apply_failed",
                    "交互壁纸应用失败，请检查壁纸库中的下载状态和 LSPosed 连接。")
                Toast.makeText(context, message, Toast.LENGTH_LONG).show()
            }.onFailure { warn("apply message", it) }
        }
    }

    @Synchronized
    private fun prepare(context: Context, apply: Boolean = false,
                        source: PersonaSource, depth: Boolean = false): File {
        val dir = File(File(context.filesDir, folder), source.hash)
        check(dir.isDirectory || dir.mkdirs() || dir.isDirectory)
        val names = if (apply) listOf("linkage.mp4", "lock.jpg", "home.jpg")
            else listOf("lock.jpg", "home.jpg", "preview.mp4")
        source.open().use { bundle ->
            if (depthSupported && !apply && !foregrounds.containsKey(source.id)) {
                foregrounds[source.id] = runCatching { bundle.hasForeground() }.getOrDefault(false)
            }
            for (name in names) {
                val marked = depth && name.endsWith(".mp4")
                val target = File(dir, when {
                    name == "linkage.mp4" -> if (marked) depthTrack else trackFile
                    marked -> depthPreview
                    else -> name
                })
                if (target.length() == bundle.length(name).toLong()) continue
                val staged = File.createTempFile("hc-", ".part", dir)
                try {
                    staged.outputStream().use { bundle.copy(name, it) }
                    if (marked) PersonaTrack.markDepth(staged, name.substringBefore('.'), source.id)
                    check(staged.renameTo(target))
                } finally {
                    staged.delete()
                }
            }
        }
        directories[source.id] = dir
        return dir
    }

    fun install(loader: ClassLoader, preferences: SharedPreferences) {
        if (installed || !ModuleSafetyRuntime.allows(SafetySection.LOCKSCREEN)) return
        installed = true
        runCatching { installApply(loader) }.onFailure { warn("apply", it) }.getOrElse { return }
        runCatching { installDepthButton(loader); depthSupported = true }.onFailure { warn("depth button", it) }
        runCatching { installApplyButton(loader) }.onFailure { warn("apply button hook", it) }
        runCatching { installValidation(loader) }.onFailure { warn("validation hook", it) }
        runCatching { installVideoChange(loader) }.onFailure { warn("video hook", it) }
        runCatching {
            val util = loader.loadClass(editor + "data.template.TemplateDataUtil")
            val paths = loader.loadClass(editor + "data.template.TemplateFilePathGenerator\$Companion")
            val api = loader.loadClass(editor + "data.template.TemplateApiImpl")
            runCatching { installReopen(loader, api) }.onFailure { warn("reopen", it) }
            val files = loader.loadClass(editor + "utils.FileUtil")
            val read = files.declaredMethods.single { it.name in setOf("readFileFromAssets", "ncyb") &&
                it.parameterTypes.contentEquals(arrayOf(Context::class.java, String::class.java)) }
            val resolve = paths.declaredMethods.single { it.name in setOf("getPresetWallpaperAbsolutePath", "q") &&
                it.parameterTypes.contentEquals(arrayOf(String::class.java)) }
            val load = api.declaredMethods.single { it.name in setOf("loadTemplateWallpaper", "h") &&
                it.parameterCount == 2 && it.parameterTypes[0].name == editor + "data.bean.WallpaperInfo" &&
                it.parameterTypes[1] == Boolean::class.javaPrimitiveType }
            val groups = util.declaredMethods.single { it.name in setOf("getPresetTemplateGroup", "qrj") &&
                it.parameterTypes.contentEquals(arrayOf(Context::class.java)) && it.returnType == List::class.java }

            // Both TitleDescController and LockScreenTransformerLayer bind the same integer.
            // Only our own group uses this token. Never rename the host's Classic resource.
            module.hookDeoptimized(TextView::class.java.getDeclaredMethod("setText", Int::class.javaPrimitiveType))
                .setExceptionMode(ExceptionMode.PROTECTIVE).setId("hc-persona-category").intercept { chain ->
                    if (chain.getArg(0) != titleId) return@intercept chain.proceed()
                    val title = chain.thisObject as TextView
                    title.text = UnlockIslandRuntime.tr(title.context, "dyn_wp_interactive_title", "交互壁纸")
                    null
                }
            module.hookDeoptimized(resolve).setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("hc-persona-path").intercept { chain ->
                    val path = chain.getArg(0) as? String
                    val id = sourceId(path, "lock.jpg") ?: sourceId(path, "home.jpg")
                    val dir = id?.let { directories[it] }
                    if (path != null && dir != null) {
                        File(dir, path.substringAfterLast('/')).absolutePath
                    } else if (path != null && (path.endsWith("/preview.mp4") || path.endsWith("/$depthPreview")) &&
                        directories.values.any { File(it, path.substringAfterLast('/')).absolutePath == path }) {
                        path
                    } else chain.proceed()
                }
            module.hookDeoptimized(read).setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("hc-persona-config").intercept { chain ->
                    val path = chain.getArg(1) as? String
                    if (path == null || !path.startsWith("config/$prefix") || !path.endsWith(".json"))
                        return@intercept chain.proceed()
                    val key = path.removePrefix("config/$prefix").removeSuffix(".json")
                    val id = key.substringBefore('_').takeIf { PersonaTrack.idPattern.matches(it) } ?: PersonaTrack.LEGACY
                    val base = if (id == PersonaTrack.LEGACY) key else key.substringAfter('_')
                    if (!base.matches(Regex("[a-zA-Z0-9_]+"))) return@intercept chain.proceed()
                    val context = chain.getArg(0) as Context
                    val json = if (base == standalone) {
                        // ThemeManager ships the classic clock drawable but can omit the preset JSON directory.
                        JSONObject().put("version", 4).put("lockscreenInfo", JSONObject().put("version", 4)
                            .put("clockInfo", JSONObject().put("templateId", "all_in_one").put("style", 1)
                                .put("isAutoPrimaryColor", true).put("isAutoSecondaryColor", true)
                                .put("clockWeight", 550).put("fontStyle", 22).put("classicLine1", 103)
                                .put("primaryColor", -1).put("secondaryColor", -1).put("isColonShow", true)))
                            .toString()
                    } else chain.proceed(arrayOf(context, "config/$base.json")) as? String ?: return@intercept null
                    runCatching { config(json, base, prepare(context, source = source(id)), id) }
                        .onFailure { warn("config", it) }.getOrNull()
                }
            module.hookDeoptimized(load).setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("hc-persona-video").intercept { chain ->
                    val result = chain.proceed()
                    if (chain.getArg(1) == true) runCatching {
                        val info = chain.getArg(0) ?: return@runCatching
                        val source = info.javaClass.getMethod("getSource").invoke(info)
                        val id = sourceId(source, "lock.jpg") ?: sourceId(source, "home.jpg")
                        if (id != null) {
                            val path = info.javaClass.getMethod("getOriginResourcePath").invoke(info) as? String
                            if (PersonaTrack.selection(path, "preview") == PersonaTrack.Selection(id, true))
                                return@runCatching
                            val dir = directories[id] ?: return@runCatching
                            info.javaClass.getMethod("setOriginResourcePath", String::class.java)
                                .invoke(info, File(dir, "preview.mp4").absolutePath)
                        }
                    }.onFailure { warn("preview", it) }
                    result
                }
            module.hookDeoptimized(groups).setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("hc-persona-presets").intercept { chain ->
                    val original = chain.proceed() as? List<*> ?: return@intercept null
                    runCatching {
                        val context = chain.getArg(0) as Context
                        val ids = PersonaSource.all(module, readDynamicWallpaperPortSettings(preferences)).mapNotNull {
                            runCatching { prepare(context, source = it); it.id }.onFailure { e -> warn("card", e) }.getOrNull()
                        }
                        if (ids.isEmpty()) original else addPreset(loader, context, original, ids)
                    }
                        .onFailure { warn("preset", it) }.getOrDefault(original)
                }
        }.onFailure { warn("installation", it) }
    }

    private fun addPreset(loader: ClassLoader, context: Context, groups: List<*>, ids: List<String>): List<*> {
        val available = context.assets.list("config")?.toSet().orEmpty()
        val topClock = context.resources.getIdentifier("${topPreset}_clock_layer", "drawable", context.packageName)
        fun clockLayer(id: String, fallback: Int) = if (hasForeground(id) && topClock != 0) topClock else fallback
        if (groups.any { it != null && it.javaClass.getMethod("getTitle").invoke(it) == titleId }) return groups
        for ((index, group) in groups.withIndex()) {
            if (group == null) continue
            val items = group.javaClass.getMethod("getTemplates").invoke(group) as List<*>
            fun Any.get(name: String) = javaClass.getMethod("get$name").invoke(this)
            val templates = items.filterNotNull()
            if (templates.any { (it.get("TemplateName") as String).startsWith(prefix) }) return groups
            val candidates = templates.filter { it.get("DepthVideo") == false &&
                "${it.get("TemplateName")}.json" in available }
            val base = candidates.firstOrNull { it.get("Depth") == false } ?: candidates.firstOrNull() ?: continue
            val name = base.get("TemplateName") as String
            val copy = base.javaClass.methods.single { it.name == "copy" && it.parameterCount == 9 }
            val cards = ids.map { id ->
                val preset = if (hasForeground(id) && "$topPreset.json" in available) topPreset else name
                val item = copy.invoke(base, template(id, preset), sceneFolder(id) + "/lock.jpg", null,
                    false, false, true, null, 0xff102a69.toInt(), base.get("TemplateId"))
                item.javaClass.getMethod("setClockLayerResId", Int::class.javaPrimitiveType)
                    .invoke(item, clockLayer(id, base.get("ClockLayerResId") as Int))
                item
            }
            val newGroup = group.javaClass.methods.single { it.name == "copy" && it.parameterCount == 3 }
                .invoke(group, titleId, 0, cards)
            return groups.toMutableList<Any?>().apply { add(index + 1, newGroup) }
        }
        val resources = context.resources
        val clock = resources.getIdentifier("kg_all_in_one_max_style2_1_clock_layer", "drawable", context.packageName)
        if (clock == 0) return groups
        val itemType = loader.loadClass(editor + "data.bean.TemplateItemConfig")
        val constructor = itemType.constructors.single { it.parameterCount == 9 }
        val cards = ids.map { id ->
            val item = constructor.newInstance(template(id, standalone), sceneFolder(id) + "/lock.jpg",
                null, false, false, true, null, 0xff102a69.toInt(), "all_in_one")
            itemType.getMethod("setClockLayerResId", Int::class.javaPrimitiveType).invoke(item, clockLayer(id, clock))
            item
        }
        val group = loader.loadClass(editor + "data.bean.TemplateGroupConfig").constructors
            .single { it.parameterCount == 3 }.newInstance(titleId, 0, cards)
        return groups + group
    }

    private fun config(json: String, base: String, dir: File, id: String): String {
        val root = JSONObject(json)
        fun wallpaper(name: String) = JSONObject().apply {
            put("source", sceneFolder(id) + "/$name.jpg")
            put("resourceType", "video")
            put("originResourcePath", File(dir, "preview.mp4").absolutePath)
            put("videoName", "hc_${id}_preview.mp4")
            put("positionInfo", JSONObject().put("left", 0).put("top", 0)
                .put("right", if (id == PersonaTrack.LEGACY) 1080 else TendiesConverter.WIDTH)
                .put("bottom", if (id == PersonaTrack.LEGACY) 2338 else TendiesConverter.HEIGHT))
            put("magicType", 0)
            put("isSupportLoop", true)
            put("isSupportFullScreenAod", true)
            put("isDepthVideo", false)
        }
        root.getJSONObject("lockscreenInfo").apply {
            put("templateName", template(id, base))
            // Only new presets get the top-aligned single row. History keeps the user's clock.
            if (hasForeground(id)) optJSONObject("clockInfo")?.takeIf {
                it.optString("templateId") == "all_in_one"
            }?.apply {
                put("style", 2).put("clockDepthType", 0).put("isDoubleRow", false)
                put("clockTopRatio", 0).put("clockBottomRatio", 1)
                put("timeWidth", 334).put("timeHeight", 108)
            }
            put("wallpaperInfo", wallpaper("lock"))
            remove("wallpaperInfoForVideo")
        }
        val home = root.optJSONObject("homeInfo") ?: JSONObject().put("followStatus", 2)
        home.put("wallpaperInfo", wallpaper("home"))
        home.remove("wallpaperInfoForVideo")
        return root.put("homeInfo", home).toString()
    }

    // The stock video editor only retrieves an origin path for type "video". Never feed the
    // seek track (including its reserved frames) into the editor's looping preview player.
    private fun installReopen(loader: ClassLoader, api: Class<*>) {
        val base = loader.loadClass(editor + "utils.BaseWallpaperController")
        val controller = loader.loadClass(editor + "edit.wallpaper.WallpaperController")
        val companion = controller.declaredFields.single { it.type.name == controller.name + "\$Companion" }
            .apply { isAccessible = true }
        val instance = companion.type.declaredMethods.single { it.name in setOf("getInstance", "qrj") &&
            it.parameterTypes.contentEquals(arrayOf(Context::class.java)) && it.returnType == controller }
        val manager = base.declaredMethods.single { it.name in setOf("getMiuiWallpaperManager", "eqxt") &&
            it.parameterCount == 0 }.apply { isAccessible = true }
        val type = manager.returnType.declaredMethods.single { it.name in setOf("getMiuiWallpaperType", "qo") &&
            it.parameterCount == 1 && it.returnType == String::class.java }
        val path = manager.returnType.declaredMethods.single { it.name in setOf("getMiuiWallpaperPath", "xwq3") &&
            it.parameterCount == 4 && it.returnType == String::class.java }
        val appContext = manager.returnType.declaredFields.single { it.type == Context::class.java }
            .apply { isAccessible = true }
        fun activeScene(host: Any, which: Int): PersonaTrack.Selection? {
            if (which !in 1..2 || type.invoke(host, which) != "linkage_video") return null
            val video = path.invoke(host, null, which, false, false) as? String
            return PersonaTrack.selection(video, "linkage")
        }
        fun preview(host: Any, which: Int): File? {
            val scene = activeScene(host, which) ?: return null
            val depth = which == 2 && scene.depth
            val dir = prepare(appContext.get(host) as Context, source = source(scene.id), depth = depth)
            return File(dir, if (depth) depthPreview else "preview.mp4")
        }
        // FullAodTemplateView uses CurrentTemplateApi, not the editor's video player.
        // Supply frame zero to its normal image pipeline. The host still owns clock, tint and dim.
        val aod = runCatching { loader.loadClass("com.miui.aod.template.CurrentTemplateApi") }.getOrNull()
        if (aod != null) runCatching {
            val ctx = aod.getDeclaredField("context").apply { isAccessible = true }
            module.hookDeoptimized(aod.getDeclaredMethod("getCurrentLockWallpaperPreview"))
                .setExceptionMode(ExceptionMode.PROTECTIVE).setId("hc-persona-aod-preview").intercept { chain ->
                    val frame = runCatching {
                        val context = ctx.get(chain.thisObject) as Context
                        val active = instance.invoke(companion.get(null), context)
                        val host = manager.invoke(active) ?: return@runCatching null
                        val id = activeScene(host, 2)?.id ?: return@runCatching null
                        PersonaSource.find(module, id)?.open()?.use { it.bitmap("aod.jpg") }
                    }.onFailure { warn("AOD frame", it) }.getOrNull()
                    frame ?: chain.proceed()
                }
        }.onFailure { warn("AOD preview", it) }
        val origin = base.declaredMethods.single { it.name in setOf("getVideoWallpaperOriginPathImpl", "l") &&
            it.parameterCount == 1 && it.parameterTypes[0].name == editor + "data.bean.WallpaperWhich" }
        module.hookDeoptimized(origin).setExceptionMode(ExceptionMode.PROTECTIVE)
            .setId("hc-persona-history").intercept { chain ->
                val original = chain.proceed()
                if (!(original as? String).isNullOrEmpty()) return@intercept original
                runCatching {
                    val slot = chain.getArg(0) ?: return@runCatching null
                    val which = slot.javaClass.getMethod("getWhich").invoke(slot) as Int
                    preview(manager.invoke(chain.thisObject) ?: return@runCatching null, which)?.absolutePath
                }.onFailure { warn("history", it) }.getOrNull() ?: original
            }
        val context = api.declaredFields.single { it.type == Context::class.java }.apply { isAccessible = true }
        val current = api.declaredMethods.single { it.name in setOf("currentTemplate", "f7l8") &&
            it.parameterCount == 7 && it.parameterTypes[4].name == editor + "data.bean.WallpaperTypeInfo" &&
            it.returnType.name == editor + "data.bean.CommonConfig" }
        module.hookDeoptimized(current).setExceptionMode(ExceptionMode.PROTECTIVE)
            .setId("hc-persona-current").intercept { chain ->
                val config = chain.proceed() ?: return@intercept null
                runCatching {
                    val active = instance.invoke(companion.get(null), context.get(chain.thisObject))
                    val host = manager.invoke(active) ?: return@runCatching
                    for (which in 1..2) {
                        val file = preview(host, which) ?: continue
                        val getter = if (which == 2) "getLockscreenInfo" else "getHomeInfo"
                        val side = config.javaClass.getMethod(getter).invoke(config) ?: continue
                        val info = side.javaClass.getMethod("getWallpaperInfo").invoke(side) ?: continue
                        info.javaClass.getMethod("setResourceType", String::class.java).invoke(info, "video")
                        info.javaClass.getMethod("setOriginResourcePath", String::class.java).invoke(info, file.absolutePath)
                        info.javaClass.getMethod("setSupportFullScreenAod", Boolean::class.javaObjectType).invoke(info, true)
                    }
                }.onFailure { warn("current", it) }
                config
            }
    }

    // Only the selected preview copy carries the choice. Cancelling a draft never changes
    // the installed linkage video, even when editing the same scene in two activities.
    private class DepthBinding(val id: String, var path: String, var enabled: Boolean) {
        var effect: WallpaperClockDepth? = null
        fun clear() {
            effect?.dispose()
            effect = null
        }
    }

    private val bindings = java.util.WeakHashMap<View, DepthBinding>()
    private fun Any.property(name: String): Any? = javaClass.getMethod("get$name").invoke(this)

    private fun View.lockInfo() = property("TemplateConfig")?.property("LockscreenInfo")?.property("WallpaperInfo")

    private fun binding(lock: View): DepthBinding? {
        val state = bindings[lock] ?: return null
        val info = lock.lockInfo()
        if (info?.property("ResourceType") == "video" && info.property("OriginResourcePath") == state.path)
            return state
        bindings.remove(lock)?.clear()
        return null
    }

    private fun DepthBinding.status() = when {
        !hasForeground(id) -> 0 // disabled
        enabled -> 5 // checked, without asking HyperOS to segment the video
        else -> 6
    }

    private fun showDepth(lock: View, state: DepthBinding) {
        state.clear()
        if (state.status() == 5) {
            val clock = lock.property("ClockLayer") as? View ?: return
            val wallpaper = lock.property("WallpaperLayer") as? View ?: lock
            state.effect = WallpaperClockDepth(module, state.id).also { it.attach(clock, wallpaper) }
        }
    }

    private fun bindDepth(lock: View, path: String?) {
        bindings.remove(lock)?.clear()
        if (!depthSupported || path == null || !lock.isAttachedToWindow) return
        val scene = PersonaTrack.selection(path, "preview") ?: return
        if (PersonaTrack.isPersona(scene.id)) return
        if (!foregrounds.containsKey(scene.id)) prepare(lock.context, source = source(scene.id))
        val state = DepthBinding(scene.id, path, scene.depth && hasForeground(scene.id))
        bindings[lock] = state
        lock.javaClass.getMethod("updateHierarchyButton", Int::class.javaPrimitiveType).invoke(lock, state.status())
        showDepth(lock, state)
    }

    private fun installDepthButton(loader: ClassLoader) {
        val base = loader.loadClass(editor + "edit.base.BaseTemplateView")
        val effects = loader.loadClass(editor + "edit.base.EffectsTemplateView")
        val click = base.getDeclaredMethod("onClickDepthButtonClick")
        val update = effects.getDeclaredMethod("updateHierarchyButton", Int::class.javaPrimitiveType)
        val button = base.getMethod("getHierarchyBtn")
        val checked = button.returnType.getMethod("isChecked")
        module.hookDeoptimized(update).setExceptionMode(ExceptionMode.PROTECTIVE)
            .setId("hc-scene-depth-state").intercept { chain ->
                val lock = chain.thisObject as View
                val state = runCatching { binding(lock) }.getOrNull() ?: return@intercept chain.proceed()
                chain.proceed(arrayOf(state.status()))
            }
        module.hookDeoptimized(click).setExceptionMode(ExceptionMode.PROTECTIVE)
            .setId("hc-scene-depth-click").intercept { chain ->
                val lock = chain.thisObject as View
                val state = runCatching { binding(lock) }.getOrNull() ?: return@intercept chain.proceed()
                runCatching {
                    val enable = hasForeground(state.id) && checked.invoke(button.invoke(lock)) == true
                    if (enable != state.enabled) {
                        val dir = prepare(lock.context, source = source(state.id), depth = enable)
                        val file = File(dir, if (enable) depthPreview else "preview.mp4")
                        check(PersonaTrack.selection(file.path, "preview") == PersonaTrack.Selection(state.id, enable))
                        val info = checkNotNull(lock.lockInfo())
                        info.javaClass.getMethod("setOriginResourcePath", String::class.java).invoke(info, file.path)
                        state.path = file.path
                        state.enabled = enable
                        showDepth(lock, state)
                    }
                }.onFailure { warn("depth toggle", it) }
                runCatching { update.invoke(lock, state.status()) }.onFailure { warn("depth state", it) }
                null
            }
    }

    // MainFragment disables the shared activity button whenever the horizontal index is zero.
    // Our single-card floor has a real preset there. The settings editor reuses that button.
    private fun installApplyButton(loader: ClassLoader) {
        val activity = loader.loadClass(editor + "EditorActivity")
        val common = loader.loadClass(editor + "CommonEditorActivity")
        val enable = activity.declaredMethods.single { it.name in setOf("setApplyButtonEnabled", "a9") &&
            it.parameterTypes.contentEquals(arrayOf(Boolean::class.javaPrimitiveType)) && it.returnType == Void.TYPE }
        val current = activity.declaredMethods.single { it.parameterCount == 0 &&
            it.returnType.name == editor + "EditorActivity\$NavigationActionListener" }.apply { isAccessible = true }
        val edit = loader.loadClass(editor + "edit.EditFragment")
        val combine = loader.loadClass(editor + "edit.base.CombineEditView")
        val boundView = edit.declaredMethods.single { it.parameterCount == 0 && it.returnType == combine }
        val load = combine.declaredMethods.single { it.name in setOf("loadTemplate", "dd", "l") &&
            it.parameterCount == 3 && it.parameterTypes[0].name == editor + "data.bean.CommonConfig" &&
            it.parameterTypes[1].name == editor + "edit.EditFragment\$TemplateData" &&
            it.parameterTypes[2] == Long::class.javaPrimitiveType }

        fun Any.get(name: String) = javaClass.getMethod("get$name").invoke(this)
        fun ready(view: View): Boolean {
            if (!view.isAttachedToWindow || view.get("TemplateStatus") == -1) return false
            val lock = view.get("LockTemplateView") ?: return false
            val config = lock.get("TemplateConfig") ?: return false
            val side = config.get("LockscreenInfo") ?: return false
            val info = side.get("WallpaperInfo") ?: return false
            if (info.get("ResourceType") != "video") return false
            if (sourceId(info.get("Source"), "lock.jpg") == null &&
                !(side.get("TemplateName") as? String).orEmpty().startsWith(prefix)) return false
            return PersonaTrack.matches(info.get("OriginResourcePath") as? String, "preview")
        }

        // Recheck after binding because the pager can send onPageSelected before its holder
        // exists. Never change the separate CommonEditorActivity loading/first-frame gate.
        module.hookDeoptimized(load).setExceptionMode(ExceptionMode.PROTECTIVE)
            .setId("hc-persona-bound-button").intercept { chain ->
                val result = chain.proceed()
                val view = chain.thisObject as View
                val host = view.context
                val config = chain.getArg(0)
                view.post {
                    runCatching {
                        val lock = view.get("LockTemplateView") as? View ?: return@runCatching
                        if (lock.get("TemplateConfig") !== config) return@runCatching
                        val info = config?.get("LockscreenInfo")?.get("WallpaperInfo")
                        bindDepth(lock, info?.get("OriginResourcePath") as? String)
                    }.onFailure { warn("clock foreground", it) }
                }
                if (activity.isInstance(host) && !common.isInstance(host) && chain.getArg(2) == -2L) {
                    view.post {
                        runCatching {
                            val page = current.invoke(host)
                            if (edit.isInstance(page) && boundView.invoke(page) === view && ready(view)) {
                                enable.invoke(host, true)
                                HookModuleLogger.log(module, ModuleLog.INFO, "HyperSystemUiHook", "P3R editor apply button ready")
                            }
                        }.onFailure { warn("bound button", it) }
                    }
                }
                result
            }

        val main = loader.loadClass(editor + "homepage.MainFragment")
        val pager = main.declaredMethods.single { it.parameterCount == 0 &&
            it.returnType.name == editor + "homepage.view.CrossViewPager" }
        val item = loader.loadClass(editor + "homepage.bean.TemplateItemBean")
        val preset = item.declaredMethods.single { it.name in setOf("getPreset", "fn3e") &&
            it.parameterCount == 0 && it.returnType.name == editor + "data.bean.PresetTemplateConfig" }
        val type = item.declaredMethods.single { it.name in setOf("getItemType", "i") &&
            it.parameterCount == 0 && it.returnType == Int::class.javaPrimitiveType }
        module.hookDeoptimized(enable).setExceptionMode(ExceptionMode.PROTECTIVE)
            .setId("hc-persona-pager-button").intercept { chain ->
                val host = chain.thisObject
                if (chain.getArg(0) != false || common.isInstance(host)) return@intercept chain.proceed()
                val restore = runCatching {
                    val page = current.invoke(host)
                    when {
                        main.isInstance(page) -> {
                            val selected = pager.invoke(page)?.get("SelectedItem") ?: return@runCatching false
                            if (type.invoke(selected) != 3) return@runCatching false
                            val path = preset.invoke(selected)?.get("ConfigUri") as? String
                            path != null && path.startsWith("config/$prefix") && path.endsWith(".json")
                        }
                        edit.isInstance(page) -> (boundView.invoke(page) as? View)?.let(::ready) == true
                        else -> false
                    }
                }.onFailure { warn("pager button", it) }.getOrDefault(false)
                if (restore) chain.proceed(arrayOf(true)) else chain.proceed()
            }
    }

    // Both editors immediately validate the two bitmaps and rectangles after this callback.
    // Stock refresh only handles scalable lock images. Never overwrite an edited crop.
    private fun installValidation(loader: ClassLoader) {
        val applier = loader.loadClass(editor + "edit.base.TemplateApplier")
        val refresh = applier.declaredMethods.single { it.name in setOf("refreshPositionInfo", "a9") &&
            it.parameterCount == 2 && it.parameterTypes[0].name == editor + "edit.base.BaseTemplateView" &&
            it.parameterTypes[1].name == editor + "data.bean.CommonConfig" }
        val position = loader.loadClass(editor + "data.bean.WallpaperPositionInfo").constructors
            .single { it.parameterCount == 8 }
        module.hookDeoptimized(refresh).setExceptionMode(ExceptionMode.PROTECTIVE)
            .setId("hc-persona-validate").intercept { chain ->
                val result = chain.proceed()
                val config = chain.getArg(1) ?: return@intercept result
                val context = (chain.getArg(0) as View).context
                var identified = false
                var failed = false
                fun Any.get(name: String) = javaClass.getMethod("get$name").invoke(this)
                for ((getter, frame) in listOf("LockscreenInfo" to "lock.jpg", "HomeInfo" to "home.jpg")) {
                    runCatching {
                        val info = config.get(getter)?.get("WallpaperInfo") ?: return@runCatching
                        if (info.get("ResourceType") != "video") return@runCatching
                        val origin = info.get("OriginResourcePath") as? String
                        val videoId = PersonaTrack.identity(origin, "preview")
                        val marked = videoId != null
                        val id = videoId ?: sourceId(info.get("Source"), frame) ?: return@runCatching
                        // A replacement video chosen in the editor takes precedence.
                        if (!marked && !origin.isNullOrEmpty() && File(origin).isFile &&
                            File(origin).name != frame) return@runCatching
                        identified = true
                        val dir by lazy { prepare(context, source = source(id)) }
                        if (!marked) info.javaClass.getMethod("setOriginResourcePath", String::class.java)
                            .invoke(info, File(dir, "preview.mp4").absolutePath)
                        val current = info.get("CurrentWallpaper") as? Bitmap
                        val bitmap = current?.takeUnless { it.isRecycled } ?: run {
                            val decoded = checkNotNull(BitmapFactory.decodeFile(File(dir, frame).absolutePath))
                            info.javaClass.getMethod("setCurrentWallpaper", Bitmap::class.java).invoke(info, decoded)
                            decoded
                        }
                        val crop = info.get("PositionInfo")
                        fun valid(a: String, b: String): Boolean = crop != null &&
                            (crop.get(a) as Float) < (crop.get(b) as Float)
                        val repair = !valid("Left", "Right") || !valid("Top", "Bottom")
                        if (repair) {
                            val full = position.newInstance(0f, 0f, bitmap.width.toFloat(), bitmap.height.toFloat(),
                                null, null, null, null)
                            info.javaClass.getMethod("setPositionInfo", position.declaringClass).invoke(info, full)
                        }
                        HookModuleLogger.log(module, ModuleLog.INFO, "HyperSystemUiHook",
                            "P3R editor validate $getter restored=${current !== bitmap} cropRepaired=$repair")
                    }.onFailure {
                        failed = true
                        warn("validate $getter", it)
                    }
                }
                if (identified && failed) reportApplyFailure(context)
                result
            }
    }

    // If wallpaperFileChanged is false, the builder only updates effects and skips setWallpaper.
    private fun installVideoChange(loader: ClassLoader) {
        val controller = loader.loadClass(editor + "utils.BaseWallpaperController")
        val video = controller.declaredMethods.single { it.name in setOf("applyVideoWallpaper", "t") &&
            it.parameterCount == 9 && it.parameterTypes[0] == String::class.java &&
            it.parameterTypes[4].name == editor + "data.bean.WallpaperWhich" &&
            it.parameterTypes[5] == Boolean::class.javaPrimitiveType }
        module.hookDeoptimized(video).setExceptionMode(ExceptionMode.PROTECTIVE)
            .setId("hc-persona-file-change").intercept { chain ->
                if (chain.getArg(5) != false || !PersonaTrack.matches(chain.getArg(0) as? String, "preview"))
                    return@intercept chain.proceed()
                chain.proceed(chain.args.toTypedArray().also { it[5] = true })
            }
    }

    private fun installApply(loader: ClassLoader) {
        val manager = loader.loadClass("com.miui.miwallpaper.MiuiWallpaperManager")
        val apply = manager.declaredMethods.single { it.parameterCount == 21 &&
            it.returnType == Int::class.javaPrimitiveType && it.parameterTypes[0] == Int::class.javaPrimitiveType &&
            it.parameterTypes[1] == String::class.java && it.parameterTypes[5] == String::class.java &&
            it.parameterTypes[17].name == "com.miui.miwallpaper.linkage.LinkageVideoParam" }
        val context = manager.declaredFields.single { it.type == Context::class.java }.apply { isAccessible = true }
        val gson = loader.loadClass("com.google.gson.Gson")
        val parse = gson.getMethod("fromJson", String::class.java, Class::class.java)
        val spring = JSONObject().put("type", "spring").put("damping", 1.02).put("response", 0.513)
        fun params(id: String) = JSONObject().put("lockFrame", PersonaTrack.lock(id)).apply {
            for (key in listOf("aodToLock", "lockToAod", "homeToLock", "lockToHome", "homeToAod", "aodToHome"))
                put(key + "Anim", spring)
        }.toString()
        module.hookDeoptimized(apply).setExceptionMode(ExceptionMode.PROTECTIVE)
            .setId("hc-persona-apply").intercept { chain ->
                if (chain.getArg(1) != "video" || (chain.getArg(0) as? Int ?: 0) !in 1..3) return@intercept chain.proceed()
                val scene = PersonaTrack.selection(chain.getArg(5) as? String, "preview") ?: return@intercept chain.proceed()
                val id = scene.id
                val depth = scene.depth && chain.getArg(0) != 1
                val host = context.get(chain.thisObject) as Context
                val args = runCatching {
                    val dir = prepare(host, apply = true, source = source(id), depth = depth)
                    val video = File(dir, if (depth) depthTrack else trackFile).absolutePath
                    check(PersonaTrack.selection(video, "linkage") == PersonaTrack.Selection(id, depth))
                    val param = checkNotNull(parse.invoke(gson.getConstructor().newInstance(), params(id), apply.parameterTypes[17]))
                    chain.args.toTypedArray().also {
                        it[1] = "linkage_video"
                        if (it[2] == null) it[2] = File(dir, if (it[0] == 1) "home.jpg" else "lock.jpg").absolutePath
                        it[5] = video
                        it[7] = false
                        it[17] = param
                        it[20] = 1
                    }
                }.onFailure { warn("linkage", it) }.getOrNull()
                if (args == null) {
                    reportApplyFailure(host)
                    return@intercept 1001
                }
                val result = chain.proceed(args)
                if (result != 0) reportApplyFailure(host)
                HookModuleLogger.log(module, if (result == 0) ModuleLog.INFO else ModuleLog.WARN,
                    "HyperSystemUiHook", "P3R editor apply which=${args[0]} result=$result")
                result
            }
    }
}
