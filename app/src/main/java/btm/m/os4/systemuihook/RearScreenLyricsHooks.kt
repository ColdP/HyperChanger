// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.os4.systemuihook

import android.content.Context
import android.content.SharedPreferences
import android.graphics.text.LineBreakConfig
import android.media.MediaMetadata
import android.media.session.MediaController
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.text.SpannableString
import android.text.Spanned
import android.text.StaticLayout
import android.text.TextPaint
import android.text.style.CharacterStyle
import android.text.style.RelativeSizeSpan
import android.util.Log
import btm.m.os4.systemuihook.hypermusiccover.next.lyrics.LyricSource
import btm.m.os4.systemuihook.hypermusiccover.next.lyrics.LyriconSource
import io.github.libxposed.api.XposedInterface.ExceptionMode
import io.github.libxposed.api.XposedInterface.HookBuilder
import io.github.libxposed.api.XposedModule
import java.lang.reflect.Constructor
import java.lang.reflect.Executable
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.util.Collections
import java.util.LinkedHashMap
import java.util.WeakHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * Enhances com.xiaomi.subscreencenter's MAML back-screen lyrics by reusing HyperChanger's
 * lockscreen lyric pipeline (via SettingsAppearanceProvider so network access works even though
 * subscreencenter lacks INTERNET permission), supporting bilingual translation & romanization,
 * unlocking the hardcoded 6-app lyric whitelist, and scaling lyric font size.
 */
internal class RearScreenLyricsHooks(
    private val module: XposedModule,
    private val hookDeoptimized: (Executable) -> HookBuilder,
    private val logTag: String,
) {
    private var installed = false
    @Volatile private var settings = RearScreenLyricsSettings()
    @Volatile private var lyriconAttached = false
    private var prefListener: SharedPreferences.OnSharedPreferenceChangeListener? = null

    private val worker = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "hc-rear-lyrics").apply { isDaemon = true }
    }

    private class ElementState {
        var lastSongKey: String? = null
        var lastTrackKey: String? = null
        val token = AtomicInteger(0)
    }

    private data class CachedLyric(
        val times: IntArray,
        val texts: List<String>,
        val translations: List<String>,
        val romas: List<String>,
        val why: String,
    )

    private val elementStates = Collections.synchronizedMap(WeakHashMap<Any, ElementState>())
    private val styledLayouts = Collections.synchronizedMap(WeakHashMap<Any, StaticLayout>())
    private val lyricCache = object : LinkedHashMap<String, CachedLyric>(CACHE_MAX + 1, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CachedLyric>?): Boolean =
            size > CACHE_MAX
    }

    private class SubLineAlphaSpan(private val factor: Float) : CharacterStyle() {
        override fun updateDrawState(tp: TextPaint) {
            tp.alpha = (tp.alpha * factor).toInt().coerceIn(0, 255)
        }
    }

    private class Reflection(loader: ClassLoader) {
        val musicControlClass: Class<*> = loader.loadClass("com.miui.maml.elements.MusicControlScreenElement")
        val initMethod: Method = musicControlClass.getDeclaredMethod("init")
        val finishMethod: Method = musicControlClass.getDeclaredMethod("finish")
        val resetAllMethod: Method = musicControlClass.getDeclaredMethod("resetAll").apply { isAccessible = true }
        val readPackageNameMethod: Method = musicControlClass.getDeclaredMethod("readPackageName").apply { isAccessible = true }
        val handleLyricMethod: Method = musicControlClass.getDeclaredMethod("handleLyric", MediaMetadata::class.java).apply { isAccessible = true }
        val handleProgressMethod: Method = musicControlClass.getDeclaredMethod("handleProgress", MediaMetadata::class.java).apply { isAccessible = true }
        val handlerMethod: Method = musicControlClass.getDeclaredMethod("handler").apply { isAccessible = true }

        val lyricClass: Class<*> = loader.loadClass("com.miui.maml.music.Lyric")
        val lyricHeaderClass: Class<*> = loader.loadClass("com.miui.maml.music.LyricHeader")
        val lyricEntityClass: Class<*> = loader.loadClass("com.miui.maml.music.LyricEntity")
        val lyricHeaderCtor: Constructor<*> = lyricHeaderClass.getConstructor()
        val lyricEntityCtor: Constructor<*> = lyricEntityClass.getConstructor(Int::class.javaPrimitiveType, String::class.java)
        val lyricCtor: Constructor<*> = lyricClass.getConstructor(lyricHeaderClass, ArrayList::class.java)
        val lyricGetTimeArr: Method = lyricClass.getMethod("getTimeArr")
        val lyricGetStringArr: Method = lyricClass.getMethod("getStringArr")
        val lyricSet: Method = lyricClass.getMethod("set", IntArray::class.java, ArrayList::class.java)

        val updateLyricMethod: Method = musicControlClass.getDeclaredMethod("updateLyric", lyricClass).apply { isAccessible = true }
        val getVariablesMethod: Method = musicControlClass.getMethod("getVariables")
        val getContextMethod: Method = musicControlClass.getMethod("getContext")
        val variablesPutDouble: Method = loader.loadClass("com.miui.maml.data.Variables")
            .getMethod("put", String::class.java, Double::class.javaPrimitiveType)
        val screenContextField: Field = loader.loadClass("com.miui.maml.ScreenContext").getField("mContext")
        val rootRequestUpdate: Method = loader.loadClass("com.miui.maml.ScreenElementRoot").getMethod("requestUpdate")

        val mMusicControllerField: Field = musicControlClass.getDeclaredField("mMusicController").apply { isAccessible = true }
        val mMetadataField: Field = musicControlClass.getDeclaredField("mMetadata").apply { isAccessible = true }
        val mLastRawLyricField: Field = musicControlClass.getDeclaredField("mLastRawLyric").apply { isAccessible = true }
        val mLyricField: Field = musicControlClass.getDeclaredField("mLyric").apply { isAccessible = true }
        val mRootField: Field = findField(musicControlClass, "mRoot")
        val mcGetMediaController: Method = loader.loadClass("com.miui.maml.elements.MusicController").getMethod("getMediaController")
        val mcGetClientPkg: Method = loader.loadClass("com.miui.maml.elements.MusicController").getMethod("getClientPackageName")

        val varAssignClass: Class<*> = loader.loadClass("com.miui.maml.ActionCommand\$VariableAssignmentCommand")
        val varAssignDoPerform: Method = varAssignClass.getDeclaredMethod("doPerform")
        val varAssignNameField: Field = varAssignClass.getDeclaredField("mName").apply { isAccessible = true }
        val varAssignVarField: Field = varAssignClass.getDeclaredField("mVar").apply { isAccessible = true }

        val permClass: Class<*> = loader.loadClass("com.miui.maml.ActionCommand\$PermanenceCommand")
        val permDoPerform: Method = permClass.getDeclaredMethod("doPerform")
        val permNameField: Field = permClass.getDeclaredField("mName").apply { isAccessible = true }
        val permVarField: Field = permClass.getDeclaredField("mVar").apply { isAccessible = true }
        val indexedVarSetDouble: Method = loader.loadClass("com.miui.maml.data.IndexedVariable")
            .getMethod("set", Double::class.javaPrimitiveType)

        val textClass: Class<*> = loader.loadClass("com.miui.maml.elements.TextScreenElement")
        val textUpdateSizeMethod: Method = textClass.getDeclaredMethod("updateTextSize").apply { isAccessible = true }
        val textDoTickMethod: Method = textClass.getDeclaredMethod("doTick", Long::class.javaPrimitiveType)
        val textDescaleMethod: Method = textClass.getMethod("descale", Double::class.javaPrimitiveType)
        val textNameField: Field = findField(textClass, "mName")
        val textHasNameField: Field = findField(textClass, "mHasName")
        val textField: Field = textClass.getDeclaredField("mText").apply { isAccessible = true }
        val textSizeField: Field = textClass.getDeclaredField("mTextSize").apply { isAccessible = true }
        val textPaintField: Field = textClass.getDeclaredField("mPaint").apply { isAccessible = true }
        val textLayoutField: Field = textClass.getDeclaredField("mTextLayout").apply { isAccessible = true }
        val textHeightField: Field = textClass.getDeclaredField("mTextHeight").apply { isAccessible = true }
        val textHeightVarField: Field = textClass.getDeclaredField("mTextHeightVar").apply { isAccessible = true }
        val textLeftVarField: Field = textClass.getDeclaredField("mTextLeftVar").apply { isAccessible = true }
        val textSpacingAddField: Field = textClass.getDeclaredField("mSpacingAdd").apply { isAccessible = true }
        val textSpacingMultField: Field = textClass.getDeclaredField("mSpacingMult").apply { isAccessible = true }
        val textLineBreakConfigField: Field = textClass.getDeclaredField("mLineBreakConfig").apply { isAccessible = true }

        private fun findField(start: Class<*>, name: String): Field {
            var current: Class<*>? = start
            while (current != null) {
                runCatching { return current.getDeclaredField(name).apply { isAccessible = true } }
                current = current.superclass
            }
            throw NoSuchFieldException("$name in ${start.name}")
        }
    }

    fun install(classLoader: ClassLoader, preferences: SharedPreferences) {
        if (installed) return
        runCatching {
            val r = Reflection(classLoader)
            settings = readRearScreenLyricsSettings(preferences)
            val listener = SharedPreferences.OnSharedPreferenceChangeListener { prefs, key ->
                if (key == null || key == KEY_REAR_SCREEN_LYRICS) {
                    val next = readRearScreenLyricsSettings(prefs)
                    if (next != settings) {
                        settings = next
                        styledLayouts.clear()
                        refreshActiveElements(r)
                    }
                }
            }
            prefListener = listener
            preferences.registerOnSharedPreferenceChangeListener(listener)

            installMusicControlHooks(r)
            installLyricAppSupportHooks(r)
            installTextRenderingHooks(r)
            installed = true
            HookModuleLogger.log(module, Log.INFO, logTag, "Installed rear-screen lyrics hooks")
        }.onFailure { error ->
            HookModuleLogger.log(module, Log.WARN, logTag, "Could not install rear-screen lyrics hooks", error)
        }
    }

    private fun installMusicControlHooks(r: Reflection) {
        hookDeoptimized(r.initMethod).setExceptionMode(ExceptionMode.PROTECTIVE)
            .setId("rear-lyrics:init").intercept { chain ->
                val out = chain.proceed()
                val element = chain.thisObject ?: return@intercept out
                stateOf(element)
                if (settings.moreSources) {
                    forceLyricAppSupported(r, element)
                    ensureLyriconAttached(r, element)
                }
                out
            }

        hookDeoptimized(r.readPackageNameMethod).setExceptionMode(ExceptionMode.PROTECTIVE)
            .setId("rear-lyrics:read-package").intercept { chain ->
                val out = chain.proceed()
                val element = chain.thisObject ?: return@intercept out
                if (settings.moreSources) {
                    forceLyricAppSupported(r, element)
                }
                out
            }

        hookDeoptimized(r.resetAllMethod).setExceptionMode(ExceptionMode.PROTECTIVE)
            .setId("rear-lyrics:reset").intercept { chain ->
                chain.thisObject?.let { element ->
                    val state = stateOf(element)
                    state.token.incrementAndGet()
                    state.lastSongKey = null
                    state.lastTrackKey = null
                }
                chain.proceed()
            }

        hookDeoptimized(r.finishMethod).setExceptionMode(ExceptionMode.PROTECTIVE)
            .setId("rear-lyrics:finish").intercept { chain ->
                chain.thisObject?.let { element ->
                    elementStates.remove(element)?.token?.incrementAndGet()
                }
                chain.proceed()
            }

        hookDeoptimized(r.handleLyricMethod).setExceptionMode(ExceptionMode.PROTECTIVE)
            .setId("rear-lyrics:handle-lyric").intercept { chain ->
                val element = chain.thisObject ?: return@intercept chain.proceed()
                val metadata = chain.getArg(0) as? MediaMetadata ?: return@intercept chain.proceed()
                val current = settings
                if (!current.moreSources && !current.translation && !current.romanization) {
                    stateOf(element).apply {
                        token.incrementAndGet()
                        lastSongKey = null
                        lastTrackKey = null
                    }
                    return@intercept chain.proceed()
                }
                if (current.moreSources) {
                    forceLyricAppSupported(r, element)
                    ensureLyriconAttached(r, element)
                }
                handleEnhancedLyric(r, element, metadata, current) { chain.proceed() }
            }
    }

    private fun installLyricAppSupportHooks(r: Reflection) {
        hookDeoptimized(r.varAssignDoPerform).setExceptionMode(ExceptionMode.PROTECTIVE)
            .setId("rear-lyrics:unlock-var").intercept { chain ->
                val out = chain.proceed()
                if (settings.moreSources) {
                    val cmd = chain.thisObject ?: return@intercept out
                    val name = r.varAssignNameField.get(cmd) as? String
                    if (name == "lyricAppPkgSupported" || name == "lyricAppSupported") {
                        r.varAssignVarField.get(cmd)?.let { r.indexedVarSetDouble.invoke(it, 1.0) }
                    }
                }
                out
            }

        hookDeoptimized(r.permDoPerform).setExceptionMode(ExceptionMode.PROTECTIVE)
            .setId("rear-lyrics:unlock-perm").intercept { chain ->
                val out = chain.proceed()
                if (settings.moreSources) {
                    val cmd = chain.thisObject ?: return@intercept out
                    val name = r.permNameField.get(cmd) as? String
                    if (name == "lyricAppSupported") {
                        r.permVarField.get(cmd)?.let { r.indexedVarSetDouble.invoke(it, 1.0) }
                    }
                }
                out
            }
    }

    private fun installTextRenderingHooks(r: Reflection) {
        hookDeoptimized(r.textUpdateSizeMethod).setExceptionMode(ExceptionMode.PROTECTIVE)
            .setId("rear-lyrics:text-size").intercept { chain ->
                val out = chain.proceed()
                val scale = settings.textScale
                if (scale == 1f) return@intercept out
                val element = chain.thisObject ?: return@intercept out
                val name = r.textNameField.get(element) as? String ?: return@intercept out
                if (!name.startsWith("lyric_text")) return@intercept out
                val scaled = r.textSizeField.getFloat(element) * scale
                r.textSizeField.setFloat(element, scaled)
                (r.textPaintField.get(element) as? TextPaint)?.textSize = scaled
                out
            }

        hookDeoptimized(r.textDoTickMethod).setExceptionMode(ExceptionMode.PROTECTIVE)
            .setId("rear-lyrics:subline-style").intercept { chain ->
                val out = chain.proceed()
                val element = chain.thisObject ?: return@intercept out
                val name = r.textNameField.get(element) as? String ?: return@intercept out
                if (!name.startsWith("lyric_text")) return@intercept out
                val text = r.textField.get(element) as? String ?: return@intercept out
                val marker = text.indexOf(SUB_LINE_MARKER)
                if (marker < 0) return@intercept out
                val currentLayout = r.textLayoutField.get(element) as? StaticLayout ?: return@intercept out
                if (styledLayouts[element] === currentLayout) return@intercept out
                val paint = r.textPaintField.get(element) as? TextPaint ?: return@intercept out
                val width = currentLayout.width.coerceAtLeast(1)

                val display = text.replace(SUB_LINE_MARKER, "\n")
                val spanned = SpannableString(display).apply {
                    val subStart = (marker + 1).coerceAtMost(length)
                    if (subStart < length) {
                        setSpan(RelativeSizeSpan(SUB_LINE_SIZE_RATIO), subStart, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        setSpan(SubLineAlphaSpan(SUB_LINE_ALPHA_RATIO), subStart, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    }
                }
                val spacingAdd = r.textSpacingAddField.getFloat(element)
                val spacingMult = r.textSpacingMultField.getFloat(element)
                val builder = StaticLayout.Builder.obtain(spanned, 0, spanned.length, paint, width)
                    .setAlignment(currentLayout.alignment)
                    .setLineSpacing(spacingAdd, spacingMult)
                    .setIncludePad(false)
                    .setUseLineSpacingFromFallbacks(true)
                (r.textLineBreakConfigField.get(element) as? LineBreakConfig)?.let {
                    builder.setLineBreakConfig(it)
                }
                val styled = builder.build()
                r.textLayoutField.set(element, styled)
                val height = styled.getLineTop(styled.lineCount).toFloat()
                r.textHeightField.setFloat(element, height)
                if (r.textHasNameField.getBoolean(element)) {
                    val descaledH = r.textDescaleMethod.invoke(element, height.toDouble()) as Double
                    val descaledLeft = r.textDescaleMethod.invoke(element, styled.getLineLeft(0).toDouble()) as Double
                    r.textHeightVarField.get(element)?.let { r.indexedVarSetDouble.invoke(it, descaledH) }
                    r.textLeftVarField.get(element)?.let { r.indexedVarSetDouble.invoke(it, descaledLeft) }
                }
                styledLayouts[element] = styled
                out
            }
    }

    private fun handleEnhancedLyric(
        r: Reflection,
        element: Any,
        metadata: MediaMetadata,
        current: RearScreenLyricsSettings,
        proceedStock: () -> Any?,
    ): Any? {
        val rawLyric = metadata.getString("android.media.metadata.DISPLAY_DESCRIPTION")
            ?.takeIf { it.isNotEmpty() }
            ?: metadata.getString("android.media.metadata.LYRIC")
        val musicController = r.mMusicControllerField.get(element)
        val controller = musicController?.let { runCatching { r.mcGetMediaController.invoke(it) as? MediaController }.getOrNull() }
        val pkg = controller?.packageName
            ?: musicController?.let { runCatching { r.mcGetClientPkg.invoke(it) as? String }.getOrNull() }
            ?: ""
        val title = metadata.getString("android.media.metadata.CUSTOM_FIELD_TITLE")
            ?.takeIf { it.isNotEmpty() }
            ?: metadata.getString(MediaMetadata.METADATA_KEY_TITLE).orEmpty()
        val artist = metadata.getString(MediaMetadata.METADATA_KEY_ARTIST).orEmpty()
        val album = metadata.getString(MediaMetadata.METADATA_KEY_ALBUM).orEmpty()
        val duration = runCatching { metadata.getLong(MediaMetadata.METADATA_KEY_DURATION) }.getOrDefault(0L)

        // When only translation/romanization is enabled (moreSources=false) and there is no native lyric,
        // keep stock behavior untouched.
        if (!current.moreSources && rawLyric.isNullOrBlank()) {
            stateOf(element).apply {
                token.incrementAndGet()
                lastSongKey = null
                lastTrackKey = null
            }
            return proceedStock()
        }

        val songKey = "$pkg|$title|$artist|$album|$duration"
        val rawHash = rawLyric?.hashCode() ?: 0
        val trackKey = "$songKey|$rawHash|${current.moreSources}|${current.translation}|${current.romanization}"
        val state = stateOf(element)
        if (state.lastTrackKey == trackKey) {
            return false
        }

        val songChanged = state.lastSongKey != songKey
        state.lastSongKey = songKey
        state.lastTrackKey = trackKey
        val token = state.token.incrementAndGet()

        val cached = synchronized(lyricCache) { lyricCache[trackKey] }
        if (cached != null) {
            r.mLastRawLyricField.set(element, rawLyric)
            return applyCachedLyric(r, element, metadata, cached, current)
        }

        // If native lyrics already exist, let stock render immediately while we asynchronously
        // parse bilingual lines / borrow translations so there is zero blank flash.
        val stockResult = if (!rawLyric.isNullOrBlank()) {
            proceedStock()
        } else {
            if (songChanged) {
                r.mLastRawLyricField.set(element, null)
                r.mLyricField.set(element, null)
                r.updateLyricMethod.invoke(element, null)
            }
            true
        }

        val context = runCatching {
            val screenCtx = r.getContextMethod.invoke(element)
            r.screenContextField.get(screenCtx) as? Context
        }.getOrNull() ?: return stockResult
        val handler = runCatching { r.handlerMethod.invoke(element) as? Handler }.getOrNull()
            ?: return stockResult

        val req = LyricSource.extractSyncRequest(
            controller, pkg, title, artist, album, duration, rawLyric,
            current.moreSources, current.translation, current.romanization,
        )

        worker.execute {
            if (state.token.get() != token) return@execute
            val resolved = resolveViaHostOrLyricon(context, req, current)
            synchronized(lyricCache) {
                lyricCache[trackKey] = resolved
            }
            handler.post {
                if (state.token.get() != token) return@post
                val activeMetadata = r.mMetadataField.get(element) as? MediaMetadata ?: metadata
                if (resolved.times.isNotEmpty()) {
                    r.mLastRawLyricField.set(element, rawLyric)
                    applyCachedLyric(r, element, activeMetadata, resolved, settings)
                } else if (rawLyric.isNullOrBlank()) {
                    r.mLyricField.set(element, null)
                    r.updateLyricMethod.invoke(element, null)
                    runCatching { r.rootRequestUpdate.invoke(r.mRootField.get(element)) }
                }
            }
        }
        return stockResult
    }

    private fun resolveViaHostOrLyricon(
        context: Context,
        req: LyricSource.SyncRequest,
        current: RearScreenLyricsSettings,
    ): CachedLyric {
        // Fast in-process Lyricon check when moreSources is enabled; if translations/romanization
        // are requested and missing, pass Lyricon's LRC as native_raw so the host provider can
        // borrow translations onto Lyricon's exact timings.
        var fallbackRaw = req.nativeRawLyric
        if (current.moreSources && lyriconAttached) {
            val bridgeLines = runCatching {
                LyriconSource.linesFor(req.title, req.artist, req.pkg)
            }.getOrNull()
            if (!bridgeLines.isNullOrEmpty()) {
                val bridgeResult = LyricSource.toSyncResult(bridgeLines, "Lyricon bridge")
                val hasTrans = bridgeResult.translations.any { it.isNotEmpty() }
                val hasRoma = bridgeResult.romas.any { it.isNotEmpty() }
                val needBorrow = (current.translation && !hasTrans) || (current.romanization && !hasRoma)
                if (!needBorrow) {
                    return CachedLyric(
                        bridgeResult.times,
                        bridgeResult.texts,
                        bridgeResult.translations,
                        bridgeResult.romas,
                        bridgeResult.why,
                    )
                }
                if (fallbackRaw.isNullOrBlank()) {
                    fallbackRaw = formatAsLrc(bridgeResult)
                }
            }
        }

        // Delegate full waterfall (lyric library, session parse, AMLL, TTML Hub, QQ, NetEase,
        // Kuwo, KuGou, LrcLib, and translation/romanization borrowing) to HyperChanger's host
        // ContentProvider, which holds INTERNET permission and owns LyricLibraryStore.
        val extras = Bundle().apply {
            putString(SettingsAppearanceProvider.EXTRA_LYRIC_PKG, req.pkg)
            putString(SettingsAppearanceProvider.EXTRA_LYRIC_TITLE, req.title)
            putString(SettingsAppearanceProvider.EXTRA_LYRIC_ARTIST, req.artist)
            putString(SettingsAppearanceProvider.EXTRA_LYRIC_ALBUM, req.album)
            putLong(SettingsAppearanceProvider.EXTRA_LYRIC_DURATION, req.durationMs)
            putString(SettingsAppearanceProvider.EXTRA_LYRIC_ID, req.id)
            putString(SettingsAppearanceProvider.EXTRA_LYRIC_DIR, req.dir)
            putString(SettingsAppearanceProvider.EXTRA_LYRIC_QQ_ID, req.qqId)
            putString(SettingsAppearanceProvider.EXTRA_LYRIC_SESSION_INFO, req.sessionInfo)
            putString(SettingsAppearanceProvider.EXTRA_LYRIC_NATIVE_RAW, fallbackRaw)
            putBoolean(SettingsAppearanceProvider.EXTRA_LYRIC_MORE_SOURCES, req.moreSources)
            putBoolean(SettingsAppearanceProvider.EXTRA_LYRIC_WANT_TRANS, req.wantTranslation)
            putBoolean(SettingsAppearanceProvider.EXTRA_LYRIC_WANT_ROMA, req.wantRomanization)
        }
        val reply = runCatching {
            context.contentResolver.call(
                PROVIDER_URI,
                SettingsAppearanceProvider.METHOD_RESOLVE_REAR_LYRICS,
                null,
                extras,
            )
        }.onFailure { error ->
            HookModuleLogger.log(module, Log.WARN, logTag, "Rear lyrics provider lookup failed", error)
        }.getOrNull()

        if (reply != null) {
            val times = reply.getIntArray(SettingsAppearanceProvider.RESULT_LYRIC_TIMES) ?: IntArray(0)
            val texts = reply.getStringArrayList(SettingsAppearanceProvider.RESULT_LYRIC_TEXTS).orEmpty()
            val trans = reply.getStringArrayList(SettingsAppearanceProvider.RESULT_LYRIC_TRANSLATIONS).orEmpty()
            val romas = reply.getStringArrayList(SettingsAppearanceProvider.RESULT_LYRIC_ROMAS).orEmpty()
            val why = reply.getString(SettingsAppearanceProvider.RESULT_LYRIC_WHY).orEmpty()
            if (times.isNotEmpty() && times.size == texts.size) {
                return CachedLyric(times, texts, trans, romas, why)
            }
        }
        return EMPTY_LYRIC
    }

    private fun applyCachedLyric(
        r: Reflection,
        element: Any,
        metadata: MediaMetadata,
        cached: CachedLyric,
        current: RearScreenLyricsSettings,
    ): Boolean {
        if (cached.times.isEmpty()) return false
        val entities = ArrayList<Any>(cached.times.size)
        for (i in cached.times.indices) {
            val main = sanitizeLine(cached.texts.getOrNull(i).orEmpty())
            if (main.isEmpty()) continue
            val subParts = ArrayList<String>(2)
            if (current.romanization) {
                val roma = sanitizeLine(cached.romas.getOrNull(i).orEmpty())
                if (roma.isNotEmpty() && roma != main) subParts.add(roma)
            }
            if (current.translation) {
                val tr = sanitizeLine(cached.translations.getOrNull(i).orEmpty())
                if (tr.isNotEmpty() && tr != main) subParts.add(tr)
            }
            val formatted = if (subParts.isEmpty()) {
                main
            } else {
                main + SUB_LINE_MARKER + subParts.joinToString("\n")
            }
            entities.add(r.lyricEntityCtor.newInstance(cached.times[i], formatted))
        }
        if (entities.isEmpty()) return false

        val header = r.lyricHeaderCtor.newInstance()
        val lyric = r.lyricCtor.newInstance(header, entities)
        // Always populate LyricLocator immediately so it is ready whether lyric page is currently
        // visible or entered later.
        val timeArr = r.lyricGetTimeArr.invoke(lyric)
        val strArr = r.lyricGetStringArr.invoke(lyric)
        r.lyricSet.invoke(lyric, timeArr, strArr)
        r.mLyricField.set(element, lyric)
        r.updateLyricMethod.invoke(element, lyric)
        runCatching { r.handleProgressMethod.invoke(element, metadata) }
        runCatching { r.rootRequestUpdate.invoke(r.mRootField.get(element)) }
        return true
    }

    private fun refreshActiveElements(r: Reflection) {
        val snapshot = synchronized(elementStates) { elementStates.keys.toList() }
        val current = settings
        for (element in snapshot) {
            val handler = runCatching { r.handlerMethod.invoke(element) as? Handler }.getOrNull() ?: continue
            handler.post {
                runCatching {
                    val state = stateOf(element)
                    state.lastTrackKey = null
                    if (current.moreSources) {
                        forceLyricAppSupported(r, element)
                        ensureLyriconAttached(r, element)
                    }
                    val metadata = r.mMetadataField.get(element) as? MediaMetadata
                    if (metadata != null) {
                        // Reset mLastRawLyric so turning all toggles off cleanly re-parses stock lyrics.
                        r.mLastRawLyricField.set(element, null)
                        r.handleLyricMethod.invoke(element, metadata)
                        r.handleProgressMethod.invoke(element, metadata)
                    }
                    r.rootRequestUpdate.invoke(r.mRootField.get(element))
                }
            }
        }
    }

    private fun forceLyricAppSupported(r: Reflection, element: Any) {
        runCatching {
            val vars = r.getVariablesMethod.invoke(element) ?: return
            r.variablesPutDouble.invoke(vars, "lyricAppPkgSupported", 1.0)
            r.variablesPutDouble.invoke(vars, "lyricAppSupported", 1.0)
        }
    }

    private fun ensureLyriconAttached(r: Reflection, element: Any) {
        if (lyriconAttached) return
        val ctx = runCatching {
            val screenCtx = r.getContextMethod.invoke(element)
            (r.screenContextField.get(screenCtx) as? Context)?.applicationContext
        }.getOrNull() ?: return
        lyriconAttached = true
        runCatching { LyriconSource.attach(ctx) }
    }

    private fun stateOf(element: Any): ElementState = synchronized(elementStates) {
        elementStates.getOrPut(element) { ElementState() }
    }

    private fun sanitizeLine(raw: String): String =
        raw.replace("\r\n", " ").replace('\r', ' ').replace('\n', ' ').trim()

    private fun formatAsLrc(result: LyricSource.SyncResult): String = buildString {
        for (i in result.times.indices) {
            val text = sanitizeLine(result.texts.getOrNull(i).orEmpty())
            if (text.isEmpty()) continue
            val ms = result.times[i].coerceAtLeast(0)
            val min = ms / 60000
            val sec = (ms % 60000) / 1000
            val cs = (ms % 1000) / 10
            append('[')
            if (min < 10) append('0')
            append(min).append(':')
            if (sec < 10) append('0')
            append(sec).append('.')
            if (cs < 10) append('0')
            append(cs).append(']').append(text).append('\n')
        }
    }

    companion object {
        private const val CACHE_MAX = 16
        private const val SUB_LINE_MARKER = "\n\u200B"
        private const val SUB_LINE_SIZE_RATIO = 0.76f
        private const val SUB_LINE_ALPHA_RATIO = 0.76f
        private val PROVIDER_URI: Uri = Uri.parse("content://$SETTINGS_APPEARANCE_AUTHORITY")
        private val EMPTY_LYRIC = CachedLyric(IntArray(0), emptyList(), emptyList(), emptyList(), "")
    }
}
