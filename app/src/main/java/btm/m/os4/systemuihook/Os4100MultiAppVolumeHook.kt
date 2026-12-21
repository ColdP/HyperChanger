// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 btm_m
package btm.m.os4.systemuihook

import android.app.ActivityManager
import android.content.ContentValues
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.os.UserHandle
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import btm.m.os4.systemuihook.ModuleLog as Log
import io.github.libxposed.api.XposedInterface.ExceptionMode
import io.github.libxposed.api.XposedModule
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.util.Collections
import java.util.IdentityHashMap
import java.util.LinkedHashMap
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.roundToInt

/**
 * Ports OS 4.100's expanded multi-app volume adjustment optimization from MIUISystemUIPlugin
 * (`com.android.systemui.miui.multiapp.*` + `VolumeColumnsPager` + `VolumeColumnPaging`)
 * to older OS 4 MIUISystemUIPlugin builds.
 *
 * Uses the exact system APIs from OS 4.100:
 * - AudioManager.getActivePlaybackConfigurations()
 * - AudioPlaybackConfiguration.getClientUid / getPlayerState / getPlayerInterfaceId / getLastActiveElapsedTimeMillis
 * - AudioManager.getPlayerVolume(String) / setPlayerVolume(AudioPlaybackConfiguration, float)
 * - content://com.miui.misound.AppVolumeProvider/assistant
 * - Real system VolumeColumn instances inserted at index 1 in the expanded volume panel
 *   with 4-column-per-page horizontal paging and page indicator dots.
 */
internal class Os4100MultiAppVolumeHook(
    private val module: XposedModule,
    private val logTag: String,
) {
    private val hookedClasses = Collections.newSetFromMap(ConcurrentHashMap<Class<*>, Boolean>())
    private val appVolumeColumns: MutableSet<Any> = Collections.synchronizedSet(
        Collections.newSetFromMap(IdentityHashMap<Any, Boolean>()),
    )
    private val controllerStates = WeakHashMap<Any, PanelMultiAppState>()

    @Volatile
    private var activeExpandedFullPage: Boolean = false

    @Volatile
    private var activeExpandedHasIndicator: Boolean = false

    @Volatile
    private var savedNotificationSingle: Boolean? = null

    private data class AppVolumeItem(
        val stableId: String,
        val uid: Int,
        val packageName: String,
        val appName: String,
        val icon: Drawable,
        val badgeIcon: Drawable?,
        val volume: Float,
        val config: AudioPlaybackConfiguration,
    )

    private class PanelMultiAppState {
        val activeAppColumns = ArrayList<Any>()
        val itemByColumn = IdentityHashMap<Any, AppVolumeItem>()
        var viewport: VolumePageViewport? = null
        var indicatorLayout: LinearLayout? = null
        var lastWriteTimeMs: Long = 0L
        var lastWrittenId: String? = null
        var lastWrittenVolume: Float = Float.NaN
        var pageCount: Int = 1
        var fullPage: Boolean = false
        var isPagerActive: Boolean = false

        fun beginDismiss(animated: Boolean) {
            if (!isPagerActive) return
            // Preserve measured height until the stock animator finishes using its bounds.
            if (pageCount > 1) indicatorLayout?.visibility = View.INVISIBLE
            viewport?.let { view ->
                view.animate().cancel()
                if (animated) view.animate().alpha(0f).setDuration(120L).start()
                else view.alpha = 0f
            }
        }

        fun showPager() {
            viewport?.let { view ->
                view.animate().cancel()
                view.alpha = 1f
                view.visibility = View.VISIBLE
            }
            indicatorLayout?.visibility = if (pageCount > 1) View.VISIBLE else View.GONE
        }
    }

    private object SystemAudioPort {
        private const val PLAYER_STATE_STARTED = 2
        private const val PLAYER_STATE_PAUSED = 3
        private const val DUAL_APP_USER_ID = 999
        private const val MAX_APP_COLUMN_COUNT = 4
        private val EXCLUDED_PACKAGES = setOf("com.miui.miwallpaper")
        private val APPS_VOLUME_URI: Uri =
            Uri.parse("content://com.miui.misound.AppVolumeProvider/assistant")

        private val mGetClientUid: Method? by lazy {
            runCatching { AudioPlaybackConfiguration::class.java.getMethod("getClientUid") }.getOrNull()
        }
        private val mGetPlayerState: Method? by lazy {
            runCatching { AudioPlaybackConfiguration::class.java.getMethod("getPlayerState") }.getOrNull()
        }
        private val mGetPlayerInterfaceId: Method? by lazy {
            runCatching { AudioPlaybackConfiguration::class.java.getMethod("getPlayerInterfaceId") }.getOrNull()
        }
        private val mGetLastActiveTime: Method? by lazy {
            runCatching {
                AudioPlaybackConfiguration::class.java.getMethod("getLastActiveElapsedTimeMillis")
            }.getOrNull()
        }
        private val mGetPlayerVolume: Method? by lazy {
            runCatching {
                AudioManager::class.java.getMethod("getPlayerVolume", String::class.java)
            }.getOrNull()
        }
        private val mSetPlayerVolume: Method? by lazy {
            runCatching {
                AudioManager::class.java.getMethod(
                    "setPlayerVolume",
                    AudioPlaybackConfiguration::class.java,
                    Float::class.javaPrimitiveType,
                )
            }.getOrNull()
        }

        fun isAvailable(): Boolean =
            mGetClientUid != null &&
                mGetPlayerState != null &&
                mGetPlayerVolume != null &&
                mSetPlayerVolume != null

        private fun getClientUid(config: AudioPlaybackConfiguration): Int? =
            runCatching { mGetClientUid?.invoke(config) as? Int }.getOrNull()

        private fun getPlayerState(config: AudioPlaybackConfiguration): Int? =
            runCatching { mGetPlayerState?.invoke(config) as? Int }.getOrNull()

        private fun getPlayerInterfaceId(config: AudioPlaybackConfiguration): Int? =
            runCatching { mGetPlayerInterfaceId?.invoke(config) as? Int }.getOrNull()

        private fun getLastActiveElapsed(config: AudioPlaybackConfiguration): Long? =
            runCatching { mGetLastActiveTime?.invoke(config) as? Long }.getOrNull()

        private fun isPresentable(config: AudioPlaybackConfiguration): Boolean {
            val state = getPlayerState(config) ?: return false
            if (state != PLAYER_STATE_STARTED && state != PLAYER_STATE_PAUSED) return false
            val attrs: AudioAttributes = config.audioAttributes ?: return false
            return attrs.usage == AudioAttributes.USAGE_MEDIA ||
                attrs.volumeControlStream == AudioManager.STREAM_MUSIC
        }

        private fun storeKey(userId: Int, pkg: String): String =
            if (userId == 0) pkg else "$userId:$pkg"

        private fun getUserId(uid: Int): Int =
            runCatching {
                UserHandle::class.java.getMethod("getUserId", Int::class.javaPrimitiveType)
                    .invoke(null, uid) as? Int
            }.getOrNull() ?: (uid / 100000)

        private fun getCurrentUserId(): Int =
            runCatching {
                ActivityManager::class.java.getMethod("getCurrentUser").invoke(null) as? Int
            }.getOrNull() ?: 0

        fun readVolume(context: Context, audioManager: AudioManager, userId: Int, pkg: String): Float {
            val key = storeKey(userId, pkg)
            val runtime = runCatching {
                mGetPlayerVolume?.invoke(audioManager, key) as? Float
            }.getOrNull()
            if (runtime != null && !runtime.isNaN()) {
                return runtime.coerceIn(0f, 1f)
            }
            val stored = runCatching {
                context.contentResolver.query(
                    APPS_VOLUME_URI,
                    arrayOf("_volume"),
                    "_package_name = ?",
                    arrayOf(key),
                    null,
                )?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val idx = cursor.getColumnIndex("_volume")
                        if (idx >= 0) (cursor.getFloat(idx) / 100f).coerceIn(0f, 1f) else null
                    } else null
                }
            }.getOrNull()
            return stored ?: 1f
        }

        fun writeRuntimeVolume(audioManager: AudioManager, config: AudioPlaybackConfiguration, volume: Float) {
            runCatching {
                mSetPlayerVolume?.invoke(audioManager, config, volume.coerceIn(0f, 1f))
            }
        }

        fun persistVolume(context: Context, userId: Int, pkg: String, volume: Float) {
            val key = storeKey(userId, pkg)
            val percent = (volume.coerceIn(0f, 1f) * 100f).roundToInt()
            runCatching {
                val values = ContentValues().apply {
                    put("_package_name", key)
                    put("_volume", percent)
                }
                val cr = context.contentResolver
                val updated = cr.update(APPS_VOLUME_URI, values, "_package_name = ?", arrayOf(key))
                if (updated <= 0) {
                    cr.insert(APPS_VOLUME_URI, values)
                }
            }
        }

        fun queryActiveApps(context: Context): List<AppVolumeItem> {
            if (!isAvailable()) return emptyList()
            val audioManager = context.getSystemService(AudioManager::class.java) ?: return emptyList()
            val players = runCatching { audioManager.activePlaybackConfigurations }.getOrNull()
                ?: return emptyList()
            if (players.isEmpty()) return emptyList()

            val currentUser = getCurrentUserId()
            val pm = context.packageManager

            data class Candidate(
                val uid: Int,
                val pkg: String,
                val config: AudioPlaybackConfiguration,
                val started: Boolean,
                val lastActive: Long?,
                val piid: Int?,
            )

            val byUid = LinkedHashMap<Int, Candidate>()
            for (config in players) {
                val uid = getClientUid(config) ?: continue
                if (uid < 10000) continue
                if (!isPresentable(config)) continue
                val userId = getUserId(uid)
                val dualAppInHome = currentUser == 0 && userId == DUAL_APP_USER_ID
                if (userId != currentUser && !dualAppInHome) continue

                val started = getPlayerState(config) == PLAYER_STATE_STARTED
                val lastActive = getLastActiveElapsed(config)
                val piid = getPlayerInterfaceId(config)
                val existing = byUid[uid]
                if (existing != null) {
                    val better = if (started != existing.started) {
                        started
                    } else {
                        (lastActive ?: 0L) > (existing.lastActive ?: 0L)
                    }
                    if (better) {
                        byUid[uid] = Candidate(uid, existing.pkg, config, started, lastActive, piid)
                    }
                    continue
                }
                val pkg = runCatching { pm.getPackagesForUid(uid)?.firstOrNull() }.getOrNull() ?: continue
                if (pkg in EXCLUDED_PACKAGES) continue
                byUid[uid] = Candidate(uid, pkg, config, started, lastActive, piid)
            }

            if (byUid.isEmpty()) return emptyList()

            val ordered = byUid.values.sortedWith(
                compareByDescending<Candidate> { it.started }
                    .thenByDescending { it.lastActive ?: Long.MIN_VALUE }
                    .thenByDescending { it.piid ?: Int.MIN_VALUE },
            ).take(MAX_APP_COLUMN_COUNT)

            val items = ArrayList<AppVolumeItem>(ordered.size)
            for (candidate in ordered) {
                runCatching {
                    val appInfo = pm.getApplicationInfo(candidate.pkg, 0)
                    val label = pm.getApplicationLabel(appInfo).toString()
                    val icon = pm.getApplicationIcon(appInfo)
                    val userHandle = UserHandle.getUserHandleForUid(candidate.uid)
                    val badge = if (userHandle != Process.myUserHandle()) {
                        runCatching {
                            val blank = BitmapDrawable(
                                context.resources,
                                Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888),
                            )
                            pm.getUserBadgedIcon(blank, userHandle)
                        }.getOrNull()
                    } else null
                    val userId = getUserId(candidate.uid)
                    val vol = readVolume(context, audioManager, userId, candidate.pkg)
                    items.add(
                        AppVolumeItem(
                            stableId = "${userHandle.hashCode()}:${candidate.pkg}",
                            uid = candidate.uid,
                            packageName = candidate.pkg,
                            appName = label,
                            icon = icon,
                            badgeIcon = badge,
                            volume = vol,
                            config = candidate.config,
                        ),
                    )
                }
            }
            return items
        }
    }

    fun onPluginClassLoaded(loadedClass: Class<*>, preferences: SharedPreferences) {
        if (!ModuleSafetyRuntime.allows(SafetySection.CONTROL_CENTER)) return
        when (loadedClass.name) {
            VOLUME_PANEL_CONTROLLER_CLASS -> installControllerHooks(loadedClass, preferences)
            VOLUME_COLUMN_CLASS -> installColumnHooks(loadedClass, preferences)
            VOLUME_DIALOG_RES_CLASS -> installDialogResHooks(loadedClass, preferences)
        }
    }

    fun installKnown(classLoader: ClassLoader, preferences: SharedPreferences) {
        if (!ModuleSafetyRuntime.allows(SafetySection.CONTROL_CENTER)) return
        listOf(
            VOLUME_PANEL_CONTROLLER_CLASS,
            VOLUME_COLUMN_CLASS,
            VOLUME_DIALOG_RES_CLASS,
        ).forEach { name ->
            runCatching { classLoader.loadClass(name) }
                .getOrNull()
                ?.let { onPluginClassLoaded(it, preferences) }
        }
    }

    private fun installControllerHooks(targetClass: Class<*>, preferences: SharedPreferences) {
        if (!hookedClasses.add(targetClass)) return
        // Skip if ROM already natively ships OS 4.100 AppVolumeController.
        if (runCatching { targetClass.getDeclaredField("mAppVolumeColumnManager") }.isSuccess) {
            HookModuleLogger.log(
                module,
                Log.INFO,
                logTag,
                "Native OS4.100 AppVolumeController detected; skipping multi-app volume port",
            )
            return
        }

        val enabled = { preferences.getBoolean(KEY_OS4100_MULTI_APP_VOLUME_OPT, false) }

        targetClass.declaredMethods
            .filter { it.name == "updateExpandedH" && it.parameterCount == 3 }
            .forEachIndexed { idx, method ->
                module.hook(method)
                    .setExceptionMode(ExceptionMode.PROTECTIVE)
                    .setId("os4100-multiapp-vol:updateExpandedH-$idx")
                    .intercept { chain ->
                        val controller = chain.thisObject
                        val expanded = chain.getArg(0) as? Boolean ?: false
                        val force = chain.getArg(2) as? Boolean ?: false
                        val isEnabled = enabled()
                        if (!isEnabled || !expanded) {
                            val wasExpanded = readBooleanField(controller, "mExpanded") == true
                            val state = synchronized(controllerStates) { controllerStates[controller] }
                            if (state != null && state.isPagerActive) {
                                // Only move columns to expandedContainer if stock updateExpandedH(false)
                                // will actually enter its `if (mExpanded != false || force)` block and
                                // reparent them back to mColumnsCollapsed. Otherwise restore directly to
                                // mColumnsCollapsed so the collapsed volume bar is NEVER left empty.
                                val stockWillReparent = wasExpanded || force
                                cleanupAppColumns(controller, putBackInExpanded = stockWillReparent)
                            }
                            return@intercept chain.proceed()
                        }

                        // Pre-compute app count and paging flags BEFORE stock updateExpandedH runs
                        // so mVolumeView.updateExpanded / MiuiVolumeDialogRes / MiuiRingerModeLayout
                        // allocate 4-column width and indicator height on the very first frame.
                        val apps = precomputeExpandedApps(controller)
                        if (apps.isNotEmpty()) {
                            applyNotificationSingleOverride(controller, activeExpandedFullPage)
                        }
                        val result = chain.proceed()
                        if (apps.isNotEmpty()) {
                            applyExpandedMultiAppLayout(controller, apps)
                        } else {
                            val state = synchronized(controllerStates) { controllerStates[controller] }
                            if (state != null && state.isPagerActive) {
                                cleanupAppColumns(controller, putBackInExpanded = true)
                            }
                        }
                        result
                    }
            }

        targetClass.declaredMethods
            .filter { it.name == "shouldBeVisibleH" && it.parameterCount == 2 }
            .forEachIndexed { idx, method ->
                module.hook(method)
                    .setExceptionMode(ExceptionMode.PROTECTIVE)
                    .setId("os4100-multiapp-vol:shouldBeVisibleH-$idx")
                    .intercept { chain ->
                        val col = chain.getArg(0)
                        if (enabled() && col != null && col in appVolumeColumns) {
                            return@intercept (readBooleanField(chain.thisObject, "mExpanded") == true)
                        }
                        chain.proceed()
                    }
            }

        // dismissH can defer or reject a request. Only the final dismissVolumePanel
        // starts the actual exit. Its completion calls updateExpandedH(false) for cleanup.
        targetClass.declaredMethods
            .firstOrNull { it.name == "dismissVolumePanel" && it.parameterTypes.contentEquals(arrayOf(Integer.TYPE)) }
            ?.let { method ->
                runCatching { module.deoptimize(targetClass.getDeclaredMethod("dismissH", Integer.TYPE)) }
                module.hook(method)
                    .setExceptionMode(ExceptionMode.PROTECTIVE)
                    .setId("os4100-multiapp-vol:dismissVolumePanel")
                    .intercept { chain ->
                        val state = synchronized(controllerStates) { controllerStates[chain.thisObject] }
                        state?.beginDismiss(animated = chain.getArg(0) != 8)
                        chain.proceed()
                    }
            }

        targetClass.declaredMethods
            .filter { it.name == "showVolumePanelH" && it.parameterCount == 1 }
            .forEachIndexed { idx, method ->
                module.hook(method)
                    .setExceptionMode(ExceptionMode.PROTECTIVE)
                    .setId("os4100-multiapp-vol:showVolumePanelH-$idx")
                    .intercept { chain ->
                        val controller = chain.thisObject
                        val state = synchronized(controllerStates) { controllerStates[controller] }
                        if (state?.isPagerActive == true) {
                            if (readBooleanField(controller, "mExpanded") == true) {
                                state.showPager()
                            } else {
                                cleanupAppColumns(controller, putBackInExpanded = false)
                            }
                        }
                        chain.proceed()
                    }
            }

        targetClass.declaredMethods
            .filter { it.name == "updateColumnH" && it.parameterCount == 1 }
            .forEachIndexed { idx, method ->
                module.hook(method)
                    .setExceptionMode(ExceptionMode.PROTECTIVE)
                    .setId("os4100-multiapp-vol:updateColumnH-$idx")
                    .intercept { chain ->
                        val result = chain.proceed()
                        val controller = chain.thisObject
                        if (enabled() && readBooleanField(controller, "mExpanded") == true) {
                            val state = synchronized(controllerStates) { controllerStates[controller] }
                            if (state != null && state.activeAppColumns.isNotEmpty()) {
                                ensureAppColumnsVisible(state)
                            }
                        }
                        result
                    }
            }
    }

    private fun installColumnHooks(targetClass: Class<*>, preferences: SharedPreferences) {
        if (!hookedClasses.add(targetClass)) return
        if (runCatching { targetClass.getDeclaredMethod("isAppVolume") }.isSuccess) return

        val enabled = { preferences.getBoolean(KEY_OS4100_MULTI_APP_VOLUME_OPT, false) }

        listOf("updateIconColor", "updateIcon", "sharedSliderRatio").forEach { methodName ->
            targetClass.declaredMethods
                .filter { it.name == methodName }
                .forEachIndexed { idx, method ->
                    module.hook(method)
                        .setExceptionMode(ExceptionMode.PROTECTIVE)
                        .setId("os4100-multiapp-vol:col-$methodName-$idx")
                        .intercept { chain ->
                            if (enabled() && chain.thisObject in appVolumeColumns) {
                                return@intercept null
                            }
                            chain.proceed()
                        }
                }
        }
    }

    private fun installDialogResHooks(targetClass: Class<*>, preferences: SharedPreferences) {
        if (!hookedClasses.add(targetClass)) return
        val enabled = { preferences.getBoolean(KEY_OS4100_MULTI_APP_VOLUME_OPT, false) }

        targetClass.declaredMethods
            .filter {
                it.name == "getVolumeViewWidth" ||
                    it.name == "getWidth" ||
                    it.name == "getRingerModeLayoutWidth"
            }
            .filter { it.parameterCount == 3 && it.parameterTypes[2] == Boolean::class.javaPrimitiveType }
            .forEachIndexed { idx, method ->
                module.hook(method)
                    .setExceptionMode(ExceptionMode.PROTECTIVE)
                    .setId("os4100-multiapp-vol:res-width-${method.name}-$idx")
                    .intercept { chain ->
                        if (enabled() && activeExpandedFullPage && (chain.getArg(1) as? Boolean == true)) {
                            val args = chain.args.toTypedArray()
                            args[2] = true
                            return@intercept chain.proceed(args)
                        }
                        chain.proceed()
                    }
            }

        targetClass.declaredMethods
            .filter { it.name == "getHeight" && it.parameterCount == 3 }
            .forEachIndexed { idx, method ->
                module.hook(method)
                    .setExceptionMode(ExceptionMode.PROTECTIVE)
                    .setId("os4100-multiapp-vol:res-height-$idx")
                    .intercept { chain ->
                        val base = chain.proceed() as? Int ?: return@intercept 0
                        val context = chain.getArg(0) as? Context
                        val needShowDialog = chain.getArg(1) as? Boolean ?: false
                        val expanded = chain.getArg(2) as? Boolean ?: false
                        if (enabled() && needShowDialog && expanded && activeExpandedHasIndicator && context != null) {
                            base + dp(context, 11f)
                        } else {
                            base
                        }
                    }
            }

        targetClass.declaredMethods
            .filter { it.name == "getRingerModeLayoutMarginTop" && it.parameterCount == 2 }
            .forEachIndexed { idx, method ->
                module.hook(method)
                    .setExceptionMode(ExceptionMode.PROTECTIVE)
                    .setId("os4100-multiapp-vol:res-ringer-mt-$idx")
                    .intercept { chain ->
                        val context = chain.getArg(0) as? Context
                        val needShowDialog = chain.getArg(1) as? Boolean ?: false
                        if (enabled() && needShowDialog && activeExpandedHasIndicator && context != null) {
                            return@intercept dp(context, 4f)
                        }
                        chain.proceed()
                    }
            }
    }

    private fun precomputeExpandedApps(controller: Any?): List<AppVolumeItem> {
        controller ?: return emptyList()
        val needShowDialog = readBooleanField(controller, "mNeedShowDialog") ?: true
        if (!needShowDialog) return emptyList()
        val context = readField(controller, "mContext") as? Context ?: return emptyList()
        val apps = SystemAudioPort.queryActiveApps(context)
        if (apps.isEmpty()) {
            activeExpandedFullPage = false
            activeExpandedHasIndicator = false
            return emptyList()
        }
        // Stock expanded panel typically has 3 visible system columns (Media, Ringtone, Alarm)
        // or 4 when Notification is separated. With >= 1 app column, total is always >= 4.
        val systemVisibleEstimate = (readField(controller, "mColumns") as? List<*>)?.count { col ->
            col != null && col !in appVolumeColumns &&
                runCatching { col.javaClass.getMethod("getImportant").invoke(col) as? Boolean == true }.getOrDefault(false)
        }?.coerceAtLeast(3) ?: 3
        val total = systemVisibleEstimate + apps.size
        activeExpandedFullPage = total >= COLUMNS_PER_PAGE
        activeExpandedHasIndicator = ((total + COLUMNS_PER_PAGE - 1) / COLUMNS_PER_PAGE) > 1
        return apps
    }

    private fun applyExpandedMultiAppLayout(controller: Any?, apps: List<AppVolumeItem>) {
        controller ?: return
        runCatching {
            val needShowDialog = readBooleanField(controller, "mNeedShowDialog") ?: true
            if (!needShowDialog) return
            val context = readField(controller, "mContext") as? Context ?: return
            val columnsList = readField(controller, "mColumns") as? MutableList<Any> ?: return
            val volumeColumnsObj = readField(controller, "mVolumeColumns") ?: return
            val expandedContainer = readField(volumeColumnsObj, "mColumnsExpanded") as? ViewGroup ?: return
            val volumeView = readField(controller, "mVolumeView") as? ViewGroup ?: return
            val workerHandler = readField(controller, "mWorkerHandler") as? Handler
                ?: Handler(Looper.getMainLooper())

            if (apps.isEmpty()) {
                cleanupAppColumns(controller, putBackInExpanded = true)
                return
            }

            val state = synchronized(controllerStates) {
                controllerStates.getOrPut(controller) { PanelMultiAppState() }
            }
            removeExistingAppColumnsFromList(columnsList, state)

            val columnClass = controller.javaClass.classLoader!!.loadClass(VOLUME_COLUMN_CLASS)
            val initColumnMethod = findInitColumnMethod(columnClass)
            val initAnimListenerMethod = controller.javaClass.methods.firstOrNull {
                it.name == "initAnimListener" && it.parameterCount == 1
            }
            val setSeekListenerMethod = columnClass.methods.firstOrNull {
                it.name == "setOnSeekBarChangeListener" && it.parameterCount == 1
            }
            val audioManager = context.getSystemService(AudioManager::class.java) ?: return

            val createdColumns = ArrayList<Any>(apps.size)
            for ((idx, item) in apps.withIndex()) {
                val col = columnClass.getDeclaredConstructor().newInstance()
                appVolumeColumns.add(col)
                val streamId = 1000 + idx
                // Pass expanded=false to initColumn so subsequent setSliderResource(true) &
                // setRadius(true) run the full expanded-state transition and apply rounded
                // outline clipping without leaving square corners on the track/background.
                initColumnMethod?.invoke(col, context, expandedContainer, streamId, true, true, false)
                // CRITICAL: initAnimListener sets MiuiVolumeSeekBar's SeekBarAnimListener;
                // without it, touching the SeekBar throws NullPointerException in updateViewHeight().
                runCatching { initAnimListenerMethod?.invoke(controller, col) }
                // Apply stock expanded slider styling, rounded corners, and blend colors so app
                // columns look identical to native system volume columns.
                applyStockExpandedColumnStyling(col, fullPage = true)
                bindAppVolumeColumn(col, item)
                setSeekListenerMethod?.invoke(
                    col,
                    createAppSeekBarListener(col, item, state, context, audioManager, workerHandler),
                )
                createdColumns.add(col)
                state.activeAppColumns.add(col)
                state.itemByColumn[col] = item
            }

            val insertAt = if (columnsList.isNotEmpty()) 1 else 0
            columnsList.addAll(insertAt, createdColumns)

            // Collect all visible columns in expanded order.
            val visibleCols = ArrayList<Any>()
            for (col in columnsList) {
                val view = getColumnView(col) ?: continue
                if (col in appVolumeColumns) {
                    view.visibility = View.VISIBLE
                    visibleCols.add(col)
                } else if (view.visibility == View.VISIBLE) {
                    visibleCols.add(col)
                }
            }

            val fullPage = visibleCols.size >= COLUMNS_PER_PAGE
            val pageCount = (visibleCols.size + COLUMNS_PER_PAGE - 1) / COLUMNS_PER_PAGE
            state.fullPage = fullPage
            state.pageCount = pageCount
            activeExpandedFullPage = fullPage
            activeExpandedHasIndicator = pageCount > 1

            // Apply 4-column sizing on every visible column (both system and app columns).
            val contentWidth = resolveExpandedContentWidth(controller, context, fullPage)
            val colWidth = resolveColumnWidth(controller, context, fullPage)
            val colsPerPage = if (fullPage) 4 else 3
            val gaps = computeGaps(contentWidth, colWidth, colsPerPage)

            visibleCols.forEachIndexed { index, col ->
                val gapIndex = index % colsPerPage
                val marginRight = if (gapIndex < gaps.size) gaps[gapIndex] else 0
                applyColumnSize(col, fullPage, marginRight)
            }

            // Update mVolumeView & blur_frame & ringer layout width to match 4-column layout.
            volumeView.layoutParams?.let { lp ->
                if (contentWidth > 0 && lp.width != contentWidth) {
                    lp.width = contentWidth
                    volumeView.layoutParams = lp
                }
            }
            (readField(controller, "mExpandBgView") as? View)?.let { bgView ->
                val bgWidth = resolveExpandedBgWidth(controller, context, fullPage)
                val bgHeight = resolveExpandedBgHeight(controller, context)
                bgView.layoutParams?.let { lp ->
                    var changed = false
                    if (bgWidth > 0 && lp.width != bgWidth) {
                        lp.width = bgWidth
                        changed = true
                    }
                    if (bgHeight > 0 && lp.height != bgHeight) {
                        lp.height = bgHeight
                        changed = true
                    }
                    if (changed) bgView.layoutParams = lp
                }
            }

            // Update mRingerModeLayout width so the "滑动定时" capsules stretch to full 4-column width.
            (readField(controller, "mRingerModeLayout") as? View)?.let { ringerLayout ->
                val ringerWidth = resolveRingerLayoutWidth(controller, context, fullPage)
                if (ringerWidth > 0) {
                    ringerLayout.layoutParams?.let { lp ->
                        if (lp.width != ringerWidth) {
                            lp.width = ringerWidth
                            ringerLayout.layoutParams = lp
                        }
                    }
                }
                runCatching {
                    ringerLayout.javaClass.methods
                        .firstOrNull { it.name == "updateResources" && it.parameterCount == 0 }
                        ?.invoke(ringerLayout)
                }
            }

            // Mount horizontal paged container inside expandedContainer's parent.
            val parentGroup = expandedContainer.parent as? ViewGroup ?: return
            val viewport = state.viewport ?: VolumePageViewport(context).also { created ->
                state.viewport = created
            }
            val pager = viewport.pager
            val indicator = state.indicatorLayout ?: createIndicatorLayout(context).also { created ->
                state.indicatorLayout = created
            }

            if (viewport.parent !== parentGroup) {
                (viewport.parent as? ViewGroup)?.removeView(viewport)
                val lp = FrameLayout.LayoutParams(
                    contentWidth.takeIf { it > 0 } ?: ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply {
                    gravity = Gravity.CENTER_HORIZONTAL
                }
                parentGroup.addView(viewport, lp)
            } else {
                viewport.layoutParams?.let { lp ->
                    if (contentWidth > 0 && lp.width != contentWidth) {
                        lp.width = contentWidth
                        viewport.layoutParams = lp
                    }
                }
            }

            if (indicator.parent !== volumeView) {
                (indicator.parent as? ViewGroup)?.removeView(indicator)
                val ringerIdx = findRingerLayoutIndex(volumeView)
                val indicatorLp = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    dp(context, 21f),
                ).apply {
                    gravity = Gravity.CENTER_HORIZONTAL
                }
                if (ringerIdx >= 0) {
                    volumeView.addView(indicator, ringerIdx, indicatorLp)
                } else {
                    volumeView.addView(indicator, indicatorLp)
                }
            }

            expandedContainer.visibility = View.GONE
            state.showPager()
            state.isPagerActive = true
            val pageViews = visibleCols.mapNotNull(::getColumnView)
            pager.bindPages(
                views = pageViews,
                pageWidth = contentWidth.takeIf { it > 0 } ?: dp(context, 312f),
                indicator = indicator,
            )

            // The legacy animator writes screen offsets relative to volume_dialog_columns
            // directly into each child's bounds. Page 2 would get its page offset twice.
            // Only page 1 shares that origin. Keep every column in the controller's list.
            setAnimationColumns(volumeView, if (pageCount > 1) visibleCols.take(COLUMNS_PER_PAGE) else columnsList)

            // Re-run stock volume panel size/layout update so blur_frame & ringer layout align.
            runCatching {
                volumeView.javaClass.methods
                    .firstOrNull { it.name == "updateVolumePanelSize" && it.parameterCount == 0 }
                    ?.invoke(volumeView)
            }
            volumeView.requestLayout()
        }.onFailure { error ->
            HookModuleLogger.log(
                module,
                Log.WARN,
                logTag,
                "Failed to apply OS4.100 expanded multi-app volume layout",
                error,
            )
        }
    }

    private fun setAnimationColumns(volumeView: ViewGroup, columns: List<Any>) {
        runCatching {
            volumeView.javaClass.getMethod("setVolumeColumns", List::class.java).invoke(volumeView, columns)
        }.onFailure { error ->
            HookModuleLogger.log(module, Log.WARN, logTag, "Failed to bind volume animation columns", error)
        }
    }

    private fun applyStockExpandedColumnStyling(col: Any, fullPage: Boolean) {
        val cls = col.javaClass
        runCatching {
            val view = getColumnView(col)
            if (view != null) {
                val isSupported = view.javaClass.methods.firstOrNull {
                    it.name == "isBackdropBlurSupported" && it.parameterCount == 0
                }?.invoke(view) as? Boolean ?: false
                if (isSupported) {
                    view.javaClass.methods.firstOrNull {
                        it.name == "setBlurEnabled" && it.parameterCount == 1
                    }?.invoke(view, false)
                }
            }
        }
        runCatching {
            cls.methods.firstOrNull { it.name == "setSliderResource" && it.parameterCount == 1 }
                ?.invoke(col, true)
        }
        runCatching {
            cls.getDeclaredMethod("setRadius", Boolean::class.javaPrimitiveType)
                .apply { isAccessible = true }
                .invoke(col, true)
        }
        runCatching {
            cls.methods.firstOrNull { it.name == "setSliderTintColorList" && it.parameterCount == 1 }
                ?.invoke(col, true)
        }
        runCatching {
            cls.methods.firstOrNull { it.name == "setSliderBlendColor" && it.parameterCount == 1 }
                ?.invoke(col, true)
        }
        runCatching {
            cls.methods.firstOrNull { it.name == "setSliderSize" && it.parameterCount == 2 }
                ?.invoke(col, true, fullPage)
        }
        runCatching {
            cls.methods.firstOrNull { it.name == "setProgressViewBgSize" && it.parameterCount == 2 }
                ?.invoke(col, true, fullPage)
        }
        runCatching {
            cls.methods.firstOrNull { it.name == "setProgressViewSize" && it.parameterCount == 2 }
                ?.invoke(col, true, fullPage)
        }
        // Clear any leftover flat square background on the root VolumeBlurFrameLayout when expanded.
        runCatching {
            getColumnView(col)?.background = null
        }
    }

    private fun applyNotificationSingleOverride(controller: Any?, fullPage: Boolean) {
        controller ?: return
        runCatching {
            val utilClass = controller.javaClass.classLoader!!.loadClass(VOLUME_UTIL_CLASS)
            val field = utilClass.getDeclaredField("sIsNotificationSingle").apply { isAccessible = true }
            if (savedNotificationSingle == null) {
                savedNotificationSingle = field.getBoolean(null)
            }
            field.setBoolean(null, fullPage)
        }
    }

    private fun restoreNotificationSingleOverride(controller: Any?) {
        val original = savedNotificationSingle ?: return
        savedNotificationSingle = null
        controller ?: return
        runCatching {
            val utilClass = controller.javaClass.classLoader!!.loadClass(VOLUME_UTIL_CLASS)
            val field = utilClass.getDeclaredField("sIsNotificationSingle").apply { isAccessible = true }
            field.setBoolean(null, original)
        }
    }

    private fun resolveRingerLayoutWidth(controller: Any, context: Context, fullPage: Boolean): Int {
        return runCatching {
            val resClass = controller.javaClass.classLoader!!.loadClass(VOLUME_DIALOG_RES_CLASS)
            resClass.getMethod(
                "getRingerModeLayoutWidth",
                Context::class.java,
                Boolean::class.javaPrimitiveType,
                Boolean::class.javaPrimitiveType,
            ).invoke(null, context, true, fullPage) as? Int ?: 0
        }.getOrDefault(0)
    }

    private fun cleanupAppColumns(controller: Any?, putBackInExpanded: Boolean) {
        controller ?: return
        activeExpandedFullPage = false
        activeExpandedHasIndicator = false
        restoreNotificationSingleOverride(controller)
        val state = synchronized(controllerStates) { controllerStates[controller] } ?: return
        state.isPagerActive = false

        runCatching {
            val columnsList = readField(controller, "mColumns") as? MutableList<Any>
            val volumeColumnsObj = readField(controller, "mVolumeColumns")
            val expandedContainer = volumeColumnsObj?.let { readField(it, "mColumnsExpanded") as? ViewGroup }
            val collapsedContainer = volumeColumnsObj?.let { readField(it, "mColumnsCollapsed") as? ViewGroup }
            val volumeView = readField(controller, "mVolumeView") as? ViewGroup

            state.viewport?.let { viewport ->
                viewport.animate().cancel()
                viewport.visibility = View.GONE
                viewport.pager.releaseAllPageChildren()
            }
            state.indicatorLayout?.visibility = View.GONE

            if (columnsList != null) {
                removeExistingAppColumnsFromList(columnsList, state)
                if (volumeView != null) setAnimationColumns(volumeView, columnsList)
                val targetContainer = if (putBackInExpanded) expandedContainer else collapsedContainer
                if (targetContainer != null) {
                    for (col in columnsList) {
                        val v = getColumnView(col) ?: continue
                        if (v.parent !== targetContainer) {
                            (v.parent as? ViewGroup)?.removeView(v)
                            targetContainer.addView(v)
                        }
                    }
                }
            }
            // Restore mVolumeView width to WRAP_CONTENT so collapsed mode lays out cleanly.
            volumeView?.layoutParams?.let { lp ->
                if (lp.width != ViewGroup.LayoutParams.WRAP_CONTENT) {
                    lp.width = ViewGroup.LayoutParams.WRAP_CONTENT
                    volumeView.layoutParams = lp
                }
            }
            expandedContainer?.visibility = View.VISIBLE
            collapsedContainer?.visibility = View.VISIBLE
        }
    }

    private fun removeExistingAppColumnsFromList(columnsList: MutableList<Any>, state: PanelMultiAppState) {
        if (state.activeAppColumns.isEmpty()) return
        for (col in state.activeAppColumns) {
            columnsList.remove(col)
            getColumnView(col)?.let { v -> (v.parent as? ViewGroup)?.removeView(v) }
            runCatching {
                col.javaClass.methods.firstOrNull { it.name == "release" && it.parameterCount == 0 }
                    ?.invoke(col)
            }
            appVolumeColumns.remove(col)
        }
        state.activeAppColumns.clear()
        state.itemByColumn.clear()
    }

    private fun ensureAppColumnsVisible(state: PanelMultiAppState) {
        for (col in state.activeAppColumns) {
            getColumnView(col)?.visibility = View.VISIBLE
        }
    }

    private fun bindAppVolumeColumn(col: Any, item: AppVolumeItem) {
        val icon = runCatching { col.javaClass.getMethod("getIcon").invoke(col) as? ImageView }.getOrNull()
        val slider = runCatching { col.javaClass.getMethod("getSlider").invoke(col) as? SeekBar }.getOrNull()
        val progressView = runCatching { col.javaClass.getMethod("getProgressView").invoke(col) }.getOrNull()

        icon?.apply {
            setImageDrawable(item.icon)
            imageTintList = null
            foreground = item.badgeIcon
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        slider?.apply {
            contentDescription = item.appName
            max = 100
            progress = (item.volume.coerceIn(0f, 1f) * max).roundToInt()
        }
        if (progressView != null && slider != null) {
            runCatching {
                progressView.javaClass.getMethod("setMaxLevel", Int::class.javaPrimitiveType)
                    .invoke(progressView, 100)
            }
            runCatching {
                progressView.javaClass.getMethod(
                    "toProgressWithAnim",
                    Boolean::class.javaPrimitiveType,
                    SeekBar::class.java,
                ).invoke(progressView, false, slider)
            }
        }
    }

    private fun createAppSeekBarListener(
        column: Any,
        item: AppVolumeItem,
        state: PanelMultiAppState,
        context: Context,
        audioManager: AudioManager,
        workerHandler: Handler,
    ): SeekBar.OnSeekBarChangeListener {
        val progressView = runCatching { column.javaClass.getMethod("getProgressView").invoke(column) }.getOrNull()
        val toProgressMethod = progressView?.javaClass?.methods?.firstOrNull {
            it.name == "toProgressWithAnim" && it.parameterCount == 2
        }
        val setTrackingMethod = column.javaClass.methods.firstOrNull {
            it.name == "setTracking" && it.parameterCount == 1
        }
        val setUserAttemptMethod = column.javaClass.methods.firstOrNull {
            it.name == "setUserAttempt" && it.parameterCount == 1
        }
        val userId = runCatching {
            UserHandle::class.java.getMethod("getUserId", Int::class.javaPrimitiveType)
                .invoke(null, item.uid) as? Int
        }.getOrNull() ?: (item.uid / 100000)

        return object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                runCatching { toProgressMethod?.invoke(progressView, fromUser, seekBar) }
                if (!fromUser) return
                val max = seekBar.max.coerceAtLeast(1)
                val ratio = (progress.toFloat() / max.toFloat()).coerceIn(0f, 1f)
                val now = System.currentTimeMillis()
                val sameId = state.lastWrittenId == item.stableId
                val isEdge = ratio == 0f || ratio == 1f
                if (sameId && ratio == state.lastWrittenVolume) return
                if (!isEdge && sameId && now - state.lastWriteTimeMs < WRITE_THROTTLE_MS) return

                state.lastWriteTimeMs = now
                state.lastWrittenId = item.stableId
                state.lastWrittenVolume = ratio
                workerHandler.post {
                    SystemAudioPort.writeRuntimeVolume(audioManager, item.config, ratio)
                }
                if (progress <= seekBar.min || progress >= seekBar.max) {
                    runCatching { seekBar.performHapticFeedback(268435460) }
                }
            }

            override fun onStartTrackingTouch(seekBar: SeekBar) {
                runCatching { setTrackingMethod?.invoke(column, true) }
            }

            override fun onStopTrackingTouch(seekBar: SeekBar) {
                runCatching { setTrackingMethod?.invoke(column, false) }
                runCatching { setUserAttemptMethod?.invoke(column, SystemClock.uptimeMillis()) }
                val max = seekBar.max.coerceAtLeast(1)
                val finalRatio = (seekBar.progress.toFloat() / max.toFloat()).coerceIn(0f, 1f)
                state.lastWriteTimeMs = 0L
                state.lastWrittenId = null
                state.lastWrittenVolume = Float.NaN
                workerHandler.post {
                    SystemAudioPort.writeRuntimeVolume(audioManager, item.config, finalRatio)
                    SystemAudioPort.persistVolume(context, userId, item.packageName, finalRatio)
                }
            }
        }
    }

    private fun resolveExpandedContentWidth(controller: Any, context: Context, fullPage: Boolean): Int {
        return runCatching {
            val resClass = controller.javaClass.classLoader!!.loadClass(VOLUME_DIALOG_RES_CLASS)
            resClass.getMethod(
                "getVolumeViewWidth",
                Context::class.java,
                Boolean::class.javaPrimitiveType,
                Boolean::class.javaPrimitiveType,
            ).invoke(null, context, true, fullPage) as? Int ?: 0
        }.getOrDefault(0)
    }

    private fun resolveExpandedBgWidth(controller: Any, context: Context, fullPage: Boolean): Int {
        return runCatching {
            val resClass = controller.javaClass.classLoader!!.loadClass(VOLUME_DIALOG_RES_CLASS)
            resClass.getMethod(
                "getWidth",
                Context::class.java,
                Boolean::class.javaPrimitiveType,
                Boolean::class.javaPrimitiveType,
            ).invoke(null, context, true, fullPage) as? Int ?: 0
        }.getOrDefault(0)
    }

    private fun resolveExpandedBgHeight(controller: Any, context: Context): Int {
        return runCatching {
            val resClass = controller.javaClass.classLoader!!.loadClass(VOLUME_DIALOG_RES_CLASS)
            resClass.getMethod(
                "getHeight",
                Context::class.java,
                Boolean::class.javaPrimitiveType,
                Boolean::class.javaPrimitiveType,
            ).invoke(null, context, true, true) as? Int ?: 0
        }.getOrDefault(0)
    }

    private fun resolveColumnWidth(controller: Any, context: Context, fullPage: Boolean): Int {
        val exact = runCatching {
            val resClass = controller.javaClass.classLoader!!.loadClass(VOLUME_COLUMN_RES_CLASS)
            resClass.getMethod(
                "getWidth",
                Context::class.java,
                Boolean::class.javaPrimitiveType,
                Boolean::class.javaPrimitiveType,
                Boolean::class.javaPrimitiveType,
            ).invoke(null, context, true, true, fullPage) as? Int
        }.getOrNull()
        if (exact != null && exact > 0) return exact
        val id = context.resources.getIdentifier("miui_volume_column_width", "dimen", "miui.systemui.plugin")
        return if (id != 0) context.resources.getDimensionPixelSize(id) else dp(context, 56f)
    }

    private fun computeGaps(contentWidth: Int, columnWidth: Int, columnsPerPage: Int): IntArray {
        val gapCount = columnsPerPage - 1
        if (gapCount <= 0 || contentWidth <= 0) return IntArray(0)
        val remaining = (contentWidth - columnsPerPage * columnWidth).coerceAtLeast(0)
        val base = remaining / gapCount
        val rem = remaining % gapCount
        return IntArray(gapCount) { i -> if (i < rem) base + 1 else base }
    }

    private fun applyColumnSize(col: Any, fullPage: Boolean, marginRight: Int) {
        runCatching {
            val m3 = col.javaClass.methods.firstOrNull {
                it.name == "setSize" && it.parameterCount == 3
            }
            if (m3 != null) {
                m3.invoke(col, true, fullPage, marginRight)
                return
            }
            val m2 = col.javaClass.methods.firstOrNull {
                it.name == "setSize" && it.parameterCount == 2
            }
            m2?.invoke(col, true, fullPage)
        }
        val view = getColumnView(col) ?: return
        view.visibility = View.VISIBLE
        view.alpha = 1f
        view.translationX = 0f
        view.translationY = 0f
        view.scaleX = 1f
        view.scaleY = 1f
        val lp = view.layoutParams as? ViewGroup.MarginLayoutParams ?: return
        lp.marginStart = 0
        lp.leftMargin = 0
        lp.marginEnd = marginRight
        lp.rightMargin = marginRight
        view.layoutParams = lp
    }

    private fun createIndicatorLayout(context: Context): LinearLayout =
        LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            visibility = View.GONE
            layoutDirection = View.LAYOUT_DIRECTION_LTR
        }

    private fun findRingerLayoutIndex(volumeView: ViewGroup): Int {
        for (i in 0 until volumeView.childCount) {
            val child = volumeView.getChildAt(i) ?: continue
            val name = runCatching { volumeView.resources.getResourceEntryName(child.id) }.getOrNull()
            if (name == "miui_volume_ringer_layout") return i
        }
        return -1
    }

    private fun findInitColumnMethod(columnClass: Class<*>): Method? =
        columnClass.methods.firstOrNull { method ->
            method.name == "initColumn" && method.parameterCount == 6
        }

    private fun getColumnView(col: Any): View? =
        runCatching { col.javaClass.getMethod("getView").invoke(col) as? View }.getOrNull()
            ?: (readField(col, "view") as? View)

    private fun readField(target: Any, name: String): Any? =
        runCatching { findField(target.javaClass, name)?.get(target) }.getOrNull()

    private fun readBooleanField(target: Any, name: String): Boolean? =
        readField(target, name) as? Boolean

    private fun findField(cls: Class<*>, name: String): Field? {
        var cur: Class<*>? = cls
        while (cur != null) {
            val f = runCatching { cur.getDeclaredField(name).apply { isAccessible = true } }.getOrNull()
            if (f != null) return f
            cur = cur.superclass
        }
        return null
    }

    // The plugin disables clipping on volume_dialog_content for expansion animations.
    // Clip the pager in a stationary parent so the clip never follows the scrolled row.
    private class VolumePageViewport(context: Context) : FrameLayout(context) {
        val pager = PagedVolumeScrollView(context)

        init {
            addView(pager, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            clipBounds = Rect(0, 0, w, h)
        }
    }

    private class PagedVolumeScrollView(context: Context) : HorizontalScrollView(context) {
        private val pagesRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            clipChildren = true
            clipToPadding = true
            layoutDirection = View.LAYOUT_DIRECTION_LTR
        }
        private val pageGapPx = dp(context, 30f)
        private var pageStridePx = 1
        private var pageCount: Int = 1
        private var currentPage: Int = 0
        private var indicatorRef: LinearLayout? = null
        private var handledByFling: Boolean = false

        init {
            isHorizontalScrollBarEnabled = false
            clipChildren = true
            clipToPadding = true
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            addView(
                pagesRow,
                LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT),
            )
        }

        fun bindPages(
            views: List<View>,
            pageWidth: Int,
            indicator: LinearLayout,
        ) {
            releaseAllPageChildren()
            indicatorRef = indicator
            val totalPages = ((views.size + COLUMNS_PER_PAGE - 1) / COLUMNS_PER_PAGE).coerceAtLeast(1)
            pageCount = totalPages
            pageStridePx = pageWidth + pageGapPx
            currentPage = 0
            overScrollMode = if (totalPages > 1) OVER_SCROLL_IF_CONTENT_SCROLLS else OVER_SCROLL_NEVER

            for (pageIndex in 0 until totalPages) {
                val start = pageIndex * COLUMNS_PER_PAGE
                val end = minOf(start + COLUMNS_PER_PAGE, views.size)
                val pageContainer = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.START or Gravity.CENTER_VERTICAL
                    clipChildren = false
                    clipToPadding = false
                    layoutDirection = View.LAYOUT_DIRECTION_LTR
                }
                val pageLp = LinearLayout.LayoutParams(pageWidth, LayoutParams.WRAP_CONTENT).apply {
                    if (pageIndex < totalPages - 1) rightMargin = pageGapPx
                }
                for (i in start until end) {
                    val child = views[i]
                    (child.parent as? ViewGroup)?.removeView(child)
                    // Ensure the last column on a page never adds trailing right margin.
                    if (i == end - 1) {
                        (child.layoutParams as? ViewGroup.MarginLayoutParams)?.let { lp ->
                            lp.marginEnd = 0
                            lp.rightMargin = 0
                            child.layoutParams = lp
                        }
                    }
                    pageContainer.addView(child)
                }
                pagesRow.addView(pageContainer, pageLp)
            }

            scrollTo(0, 0)
            rebuildIndicator(indicator, totalPages)
        }

        fun releaseAllPageChildren() {
            for (i in 0 until pagesRow.childCount) {
                (pagesRow.getChildAt(i) as? ViewGroup)?.removeAllViews()
            }
            pagesRow.removeAllViews()
        }

        private fun rebuildIndicator(indicator: LinearLayout, count: Int) {
            indicator.visibility = if (count > 1) View.VISIBLE else View.GONE
            indicator.removeAllViews()
            if (count <= 1) return
            val dotSize = dp(context, 5f)
            val dotGap = dp(context, 4f)
            for (i in 0 until count) {
                val dot = View(context).apply {
                    layoutParams = LinearLayout.LayoutParams(dotSize, dotSize).apply {
                        gravity = Gravity.CENTER_VERTICAL
                        marginStart = if (i == 0) 0 else dotGap
                    }
                    background = createIndicatorDotDrawable()
                    isSelected = i == currentPage
                }
                indicator.addView(dot)
            }
        }

        private fun createIndicatorDotDrawable(): Drawable = StateListDrawable().apply {
            val selected = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.WHITE)
            }
            val normal = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0x4DFFFFFF)
            }
            addState(intArrayOf(android.R.attr.state_selected), selected)
            addState(IntArray(0), normal)
        }

        private fun syncIndicator(page: Int) {
            val indicator = indicatorRef ?: return
            for (i in 0 until indicator.childCount) {
                indicator.getChildAt(i)?.isSelected = (i == page)
            }
        }

        private fun snapToPage(target: Int) {
            val clamped = target.coerceIn(0, pageCount - 1)
            currentPage = clamped
            syncIndicator(clamped)
            smoothScrollTo(clamped * pageStridePx, 0)
        }

        override fun onTouchEvent(ev: MotionEvent): Boolean {
            if (ev.action == MotionEvent.ACTION_DOWN) {
                handledByFling = false
            }
            val handled = super.onTouchEvent(ev)
            if (pageCount > 1 &&
                !handledByFling &&
                (ev.action == MotionEvent.ACTION_UP || ev.action == MotionEvent.ACTION_CANCEL)
            ) {
                val targetPage = ((scrollX + pageStridePx / 2) / pageStridePx)
                    .coerceIn(0, pageCount - 1)
                snapToPage(targetPage)
            }
            return handled
        }

        override fun fling(velocityX: Int) {
            if (pageCount <= 1) return
            handledByFling = true
            val target = when {
                velocityX > 350 -> (currentPage + 1).coerceAtMost(pageCount - 1)
                velocityX < -350 -> (currentPage - 1).coerceAtLeast(0)
                else -> ((scrollX + pageStridePx / 2) / pageStridePx).coerceIn(0, pageCount - 1)
            }
            snapToPage(target)
        }
    }

    companion object {
        private const val COLUMNS_PER_PAGE = 4
        private const val WRITE_THROTTLE_MS = 40L
        private const val VOLUME_PANEL_CONTROLLER_CLASS =
            "com.android.systemui.miui.volume.VolumePanelViewController"
        private const val VOLUME_COLUMN_CLASS =
            "com.android.systemui.miui.volume.VolumeColumn"
        private const val VOLUME_DIALOG_RES_CLASS =
            "com.android.systemui.miui.volume.MiuiVolumeDialogRes"
        private const val VOLUME_COLUMN_RES_CLASS =
            "com.android.systemui.miui.volume.VolumeColumnRes"
        private const val VOLUME_UTIL_CLASS =
            "com.android.systemui.miui.volume.Util"

        private fun dp(context: Context, value: Float): Int =
            TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, context.resources.displayMetrics)
                .roundToInt()
    }
}
