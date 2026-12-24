// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 btm_m
package btm.m.os4.systemuihook

import android.content.SharedPreferences
import android.content.pm.ShortcutInfo
import android.os.ParcelFileDescriptor
import android.os.UserHandle
import android.system.Os
import android.system.OsConstants
import android.util.Log
import io.github.libxposed.api.XposedInterface.ExceptionMode
import org.json.JSONObject
import java.io.File
import java.lang.reflect.Constructor
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Intercepts launcher shortcut queries inside `system_server` (`LauncherAppsService$LauncherAppsImpl`)
 * so pinned desktop shortcuts (both `FLAG_HAS_ICON_FILE` and `FLAG_HAS_ICON_RES` / `FLAG_HAS_ICON_URI`)
 * can serve custom rendered PNG icons staged by [HomeCustomIconEngine] without mutating
 * `ShortcutService`'s persisted XML or original bitmaps on disk.
 */
internal object HomeShortcutIconHook {
    private const val TAG = "HyperChangerShortcutIcon"
    private const val INDEX_PATH = HOME_SHORTCUT_ICONS_INDEX_PATH
    private const val ICONS_DIR_PATH = HOME_SHORTCUT_ICONS_DIR

    private val installed = AtomicBoolean(false)
    @Volatile private var enabled = true
    @Volatile private var prefListener: SharedPreferences.OnSharedPreferenceChangeListener? = null
    @Volatile private var cachedSnapshot: IndexSnapshot = IndexSnapshot.EMPTY
    private val indexLock = Any()

    private data class ShortcutOverrideEntry(
        val file: File,
        val updatedAt: Long,
    )

    private data class IndexSnapshot(
        val inode: Long,
        val mtimeSec: Long,
        val mtimeNsec: Long,
        val fileLength: Long,
        val updatedAt: Long,
        val entries: Map<String, ShortcutOverrideEntry>,
        val packages: Set<String>,
    ) {
        companion object {
            val EMPTY = IndexSnapshot(0L, 0L, 0L, 0L, 0L, emptyMap(), emptySet())
        }
    }

    private class FrameworkApi(loader: ClassLoader) {
        val launcherAppsImplClass: Class<*> =
            loader.loadClass("com.android.server.pm.LauncherAppsService\$LauncherAppsImpl")
        val parceledListSliceClass: Class<*> =
            loader.loadClass("android.content.pm.ParceledListSlice")
        val parceledListSliceGetList: Method = parceledListSliceClass.getMethod("getList")
        val parceledListSliceCtor: Constructor<*> = parceledListSliceClass.getConstructor(List::class.java)

        val shortcutInfoClass: Class<*> = ShortcutInfo::class.java
        val shortcutInfoClone: Method? = runCatching {
            shortcutInfoClass.getDeclaredMethod("clone", Int::class.javaPrimitiveType).apply {
                isAccessible = true
            }
        }.getOrNull()

        val flagsField: Field = shortcutInfoClass.getDeclaredField("mFlags").apply { isAccessible = true }
        val iconResIdField: Field? = runCatching {
            shortcutInfoClass.getDeclaredField("mIconResourceId").apply { isAccessible = true }
        }.getOrNull()
        val iconResNameField: Field? = runCatching {
            shortcutInfoClass.getDeclaredField("mIconResName").apply { isAccessible = true }
        }.getOrNull()
        val iconUriField: Field? = runCatching {
            shortcutInfoClass.getDeclaredField("mIconUri").apply { isAccessible = true }
        }.getOrNull()
        val iconField: Field? = runCatching {
            shortcutInfoClass.getDeclaredField("mIcon").apply { isAccessible = true }
        }.getOrNull()
        val bitmapPathField: Field? = runCatching {
            shortcutInfoClass.getDeclaredField("mBitmapPath").apply { isAccessible = true }
        }.getOrNull()
        val timestampField: Field? = runCatching {
            shortcutInfoClass.getDeclaredField("mLastChangedTimestamp").apply { isAccessible = true }
        }.getOrNull()

        val userHandleGetIdentifier: Method? = runCatching {
            UserHandle::class.java.getMethod("getIdentifier")
        }.getOrNull()

        val flagHasIconRes: Int = readStaticInt(shortcutInfoClass, "FLAG_HAS_ICON_RES", 1 shl 2)
        val flagHasIconFile: Int = readStaticInt(shortcutInfoClass, "FLAG_HAS_ICON_FILE", 1 shl 3)
        val flagAdaptiveBitmap: Int = readStaticInt(shortcutInfoClass, "FLAG_ADAPTIVE_BITMAP", 1 shl 9)
        val flagHasIconUri: Int = readStaticInt(shortcutInfoClass, "FLAG_HAS_ICON_URI", 1 shl 15)

        private fun readStaticInt(cls: Class<*>, fieldName: String, fallback: Int): Int = runCatching {
            cls.getDeclaredField(fieldName).apply { isAccessible = true }.getInt(null)
        }.getOrDefault(fallback)
    }

    fun install(module: HyperSystemUiModule, loader: ClassLoader, prefs: SharedPreferences) {
        enabled = prefs.getBoolean(KEY_HOME_CUSTOM_ICONS_ADAPT_SHORTCUTS, true)
        if (prefListener == null) {
            val listener = SharedPreferences.OnSharedPreferenceChangeListener { shared, key ->
                if (key == null || key == KEY_HOME_CUSTOM_ICONS_ADAPT_SHORTCUTS) {
                    enabled = shared.getBoolean(KEY_HOME_CUSTOM_ICONS_ADAPT_SHORTCUTS, true)
                }
            }
            prefs.registerOnSharedPreferenceChangeListener(listener)
            prefListener = listener
        }
        if (!installed.compareAndSet(false, true)) return

        val api = runCatching { FrameworkApi(loader) }.onFailure { error ->
            installed.set(false)
            HookModuleLogger.log(module, Log.WARN, TAG, "Could not resolve shortcut framework APIs", error)
        }.getOrNull() ?: return

        val hookedNames = ArrayList<String>()

        // 1. Rewrite returned ShortcutInfo clones so ICON_RES / ICON_URI shortcuts route to getShortcutIconFd
        //    and launcher DeepShortcutCheck refreshes cached icons on apply/restore.
        api.launcherAppsImplClass.declaredMethods
            .filter { method ->
                method.name == "getShortcuts" &&
                    (method.returnType == api.parceledListSliceClass || List::class.java.isAssignableFrom(method.returnType))
            }
            .forEachIndexed { idx, method ->
                val userArgIndex = method.parameterTypes.indexOfFirst { it == UserHandle::class.java }
                    .takeIf { it >= 0 }
                    ?: method.parameterTypes.indexOfLast { it == Int::class.javaPrimitiveType }
                module.installHook(method)
                    .setExceptionMode(ExceptionMode.PROTECTIVE)
                    .setId("hyperchanger:shortcut-icons-get-shortcuts-$idx")
                    .intercept { chain ->
                        val result = chain.proceed() ?: return@intercept null
                        if (!enabled || !ModuleSafetyRuntime.allows(SafetySection.FRAMEWORK)) {
                            return@intercept result
                        }
                        val targetUserId = if (userArgIndex >= 0) {
                            extractUserIdArg(chain.getArg(userArgIndex), api)
                        } else {
                            0
                        }
                        if (targetUserId != 0) return@intercept result

                        val snapshot = loadIndexSnapshot()
                        if (snapshot.entries.isEmpty() && snapshot.updatedAt <= 0L) {
                            return@intercept result
                        }

                        rewriteShortcutsResult(result, snapshot, api)
                    }
                hookedNames += "getShortcuts(${method.parameterCount})"
            }

        // 2. Serve the staged custom PNG ParcelFileDescriptor after original permission checks succeed.
        api.launcherAppsImplClass.declaredMethods
            .filter { method ->
                method.name == "getShortcutIconFd" &&
                    method.returnType == ParcelFileDescriptor::class.java &&
                    method.parameterCount >= 4 &&
                    method.parameterTypes[0] == String::class.java &&
                    method.parameterTypes[1] == String::class.java &&
                    method.parameterTypes[2] == String::class.java
            }
            .forEachIndexed { idx, method ->
                module.installHook(method)
                    .setExceptionMode(ExceptionMode.PROTECTIVE)
                    .setId("hyperchanger:shortcut-icons-get-fd-$idx")
                    .intercept { chain ->
                        val orig = chain.proceed() as? ParcelFileDescriptor
                        if (!enabled || !ModuleSafetyRuntime.allows(SafetySection.FRAMEWORK)) {
                            return@intercept orig
                        }
                        val packageName = chain.getArg(1) as? String ?: return@intercept orig
                        val shortcutId = chain.getArg(2) as? String ?: return@intercept orig
                        val userId = extractUserIdArg(chain.getArg(3), api)
                        if (userId != 0) return@intercept orig

                        val snapshot = loadIndexSnapshot()
                        if (packageName !in snapshot.packages) return@intercept orig
                        val entry = snapshot.entries[indexKey(packageName, shortcutId)]
                            ?: return@intercept orig
                        if (!entry.file.isFile) return@intercept orig

                        val customFd = runCatching {
                            ParcelFileDescriptor.open(entry.file, ParcelFileDescriptor.MODE_READ_ONLY)
                        }.onFailure { error ->
                            HookModuleLogger.log(
                                module,
                                Log.WARN,
                                TAG,
                                "Failed to open custom shortcut icon FD for $packageName/$shortcutId",
                                error,
                            )
                        }.getOrNull() ?: return@intercept orig

                        runCatching { orig?.close() }
                        customFd
                    }
                hookedNames += "getShortcutIconFd(${method.parameterCount})"
            }

        // 3. Clear resource/URI icon lookups when a custom shortcut PNG override is active.
        api.launcherAppsImplClass.declaredMethods
            .filter { method ->
                method.name == "getShortcutIconResId" &&
                    method.returnType == Int::class.javaPrimitiveType &&
                    method.parameterCount >= 4 &&
                    method.parameterTypes[1] == String::class.java &&
                    method.parameterTypes[2] == String::class.java
            }
            .forEachIndexed { idx, method ->
                module.installHook(method)
                    .setExceptionMode(ExceptionMode.PROTECTIVE)
                    .setId("hyperchanger:shortcut-icons-get-res-$idx")
                    .intercept { chain ->
                        val orig = chain.proceed()
                        if (!enabled || !ModuleSafetyRuntime.allows(SafetySection.FRAMEWORK)) {
                            return@intercept orig
                        }
                        val packageName = chain.getArg(1) as? String ?: return@intercept orig
                        val shortcutId = chain.getArg(2) as? String ?: return@intercept orig
                        if (extractUserIdArg(chain.getArg(3), api) != 0) return@intercept orig
                        if (hasActiveOverride(packageName, shortcutId)) 0 else orig
                    }
                hookedNames += "getShortcutIconResId(${method.parameterCount})"
            }

        api.launcherAppsImplClass.declaredMethods
            .filter { method ->
                method.name == "getShortcutIconUri" &&
                    method.returnType == String::class.java &&
                    method.parameterCount >= 4 &&
                    method.parameterTypes[1] == String::class.java &&
                    method.parameterTypes[2] == String::class.java
            }
            .forEachIndexed { idx, method ->
                module.installHook(method)
                    .setExceptionMode(ExceptionMode.PROTECTIVE)
                    .setId("hyperchanger:shortcut-icons-get-uri-$idx")
                    .intercept { chain ->
                        val orig = chain.proceed()
                        if (!enabled || !ModuleSafetyRuntime.allows(SafetySection.FRAMEWORK)) {
                            return@intercept orig
                        }
                        val packageName = chain.getArg(1) as? String ?: return@intercept orig
                        val shortcutId = chain.getArg(2) as? String ?: return@intercept orig
                        if (extractUserIdArg(chain.getArg(3), api) != 0) return@intercept orig
                        if (hasActiveOverride(packageName, shortcutId)) null else orig
                    }
                hookedNames += "getShortcutIconUri(${method.parameterCount})"
            }

        HookModuleLogger.log(
            module,
            Log.INFO,
            TAG,
            "Installed shortcut icon hooks (${hookedNames.joinToString(", ")})",
        )
    }

    private fun rewriteShortcutsResult(result: Any, snapshot: IndexSnapshot, api: FrameworkApi): Any {
        val isSlice = api.parceledListSliceClass.isInstance(result)
        val list: List<*> = when {
            isSlice -> runCatching { api.parceledListSliceGetList.invoke(result) as? List<*> }.getOrNull()
            result is List<*> -> result
            else -> null
        } ?: return result
        if (list.isEmpty()) return result

        var rewritten: ArrayList<Any?>? = null
        fun ensureRewritten(copyCount: Int): ArrayList<Any?> {
            rewritten?.let { return it }
            val created = ArrayList<Any?>(list.size)
            for (j in 0 until copyCount) {
                created.add(list[j])
            }
            rewritten = created
            return created
        }

        for (i in 0 until list.size) {
            val item = list[i]
            val si = item as? ShortcutInfo
            if (si == null) {
                rewritten?.add(item)
                continue
            }
            val entry = if (si.`package` in snapshot.packages) {
                snapshot.entries[indexKey(si.`package`, si.id)]
            } else {
                null
            }
            val replacement = if (entry != null) {
                patchShortcutInfoForCustomFile(si, entry, api)
            } else if (snapshot.updatedAt > 0L && si.isPinned && si.lastChangedTimestamp < snapshot.updatedAt) {
                bumpShortcutTimestamp(si, snapshot.updatedAt, api)
            } else {
                null
            }
            if (replacement != null) {
                ensureRewritten(i).add(replacement)
            } else {
                rewritten?.add(si)
            }
        }
        val out = rewritten ?: return result

        return if (isSlice) {
            runCatching { api.parceledListSliceCtor.newInstance(out) }.getOrDefault(result)
        } else {
            out
        }
    }

    private fun patchShortcutInfoForCustomFile(
        source: ShortcutInfo,
        entry: ShortcutOverrideEntry,
        api: FrameworkApi,
    ): ShortcutInfo? {
        val clone = cloneShortcutInfo(source, api) ?: return null
        val ok = runCatching {
            val origFlags = api.flagsField.getInt(clone)
            val clearMask = api.flagHasIconRes or api.flagHasIconUri or api.flagAdaptiveBitmap
            val nextFlags = (origFlags and clearMask.inv()) or api.flagHasIconFile
            api.flagsField.setInt(clone, nextFlags)
            api.iconResIdField?.setInt(clone, 0)
            api.iconResNameField?.set(clone, null)
            api.iconUriField?.set(clone, null)
            api.iconField?.set(clone, null)
            api.bitmapPathField?.set(clone, entry.file.absolutePath)
            api.timestampField?.let { field ->
                val origTs = field.getLong(clone)
                if (entry.updatedAt > origTs) {
                    field.setLong(clone, entry.updatedAt)
                }
            }
        }.isSuccess
        return if (ok) clone else null
    }

    private fun bumpShortcutTimestamp(
        source: ShortcutInfo,
        updatedAt: Long,
        api: FrameworkApi,
    ): ShortcutInfo? {
        val field = api.timestampField ?: return null
        val clone = cloneShortcutInfo(source, api) ?: return null
        val ok = runCatching {
            val origTs = field.getLong(clone)
            if (updatedAt > origTs) {
                field.setLong(clone, updatedAt)
            }
        }.isSuccess
        return if (ok) clone else null
    }

    private fun cloneShortcutInfo(source: ShortcutInfo, api: FrameworkApi): ShortcutInfo? {
        val cloneMethod = api.shortcutInfoClone ?: return null
        val cloned = runCatching { cloneMethod.invoke(source, 0) as? ShortcutInfo }.getOrNull()
        // Never mutate ShortcutService's live ShortcutInfo instance in place.
        return if (cloned != null && cloned !== source) cloned else null
    }

    private fun hasActiveOverride(packageName: String, shortcutId: String): Boolean {
        val snapshot = loadIndexSnapshot()
        if (packageName !in snapshot.packages) return false
        val entry = snapshot.entries[indexKey(packageName, shortcutId)] ?: return false
        return entry.file.isFile
    }

    private fun extractUserIdArg(arg: Any?, api: FrameworkApi): Int {
        if (arg is Number) return arg.toInt()
        if (arg is UserHandle) {
            return runCatching { (api.userHandleGetIdentifier?.invoke(arg) as? Number)?.toInt() }
                .getOrNull() ?: 0
        }
        return 0
    }

    private fun loadIndexSnapshot(): IndexSnapshot {
        val st = runCatching { Os.stat(INDEX_PATH) }.getOrNull()
        if (st == null || !OsConstants.S_ISREG(st.st_mode)) {
            if (cachedSnapshot !== IndexSnapshot.EMPTY) cachedSnapshot = IndexSnapshot.EMPTY
            return IndexSnapshot.EMPTY
        }
        val inode = st.st_ino
        val mtimeSec = st.st_mtim.tv_sec
        val mtimeNsec = st.st_mtim.tv_nsec
        val length = st.st_size
        val current = cachedSnapshot
        if (current.inode == inode &&
            current.mtimeSec == mtimeSec &&
            current.mtimeNsec == mtimeNsec &&
            current.fileLength == length
        ) {
            return current
        }
        synchronized(indexLock) {
            val again = cachedSnapshot
            if (again.inode == inode &&
                again.mtimeSec == mtimeSec &&
                again.mtimeNsec == mtimeNsec &&
                again.fileLength == length
            ) {
                return again
            }
            val parsed = runCatching {
                parseIndexFile(File(INDEX_PATH), inode, mtimeSec, mtimeNsec, length)
            }.getOrDefault(IndexSnapshot.EMPTY)
            cachedSnapshot = parsed
            return parsed
        }
    }

    private fun parseIndexFile(
        indexFile: File,
        inode: Long,
        mtimeSec: Long,
        mtimeNsec: Long,
        length: Long,
    ): IndexSnapshot {
        if (length <= 0L || length > 2L * 1024L * 1024L) {
            return IndexSnapshot(inode, mtimeSec, mtimeNsec, length, 0L, emptyMap(), emptySet())
        }
        val root = JSONObject(indexFile.readText(Charsets.UTF_8))
        val fallbackUpdatedAt = mtimeSec * 1000L + mtimeNsec / 1_000_000L
        val updatedAt = root.optLong("updatedAt", fallbackUpdatedAt).coerceAtLeast(0L)
        val arr = root.optJSONArray("entries")
        val map = HashMap<String, ShortcutOverrideEntry>()
        val packages = HashSet<String>()
        if (arr != null) {
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val pkg = obj.optString("packageName").trim()
                val shortcutId = obj.optString("shortcutId").trim()
                val fileName = obj.optString("file").trim()
                if (pkg.isEmpty() || shortcutId.isEmpty() || !isSafeIconFileName(fileName)) continue
                val iconFile = File(ICONS_DIR_PATH, fileName)
                if (!iconFile.isFile) continue
                val entryUpdatedAt = obj.optLong("updatedAt", updatedAt).coerceAtLeast(updatedAt)
                map[indexKey(pkg, shortcutId)] = ShortcutOverrideEntry(
                    file = iconFile,
                    updatedAt = entryUpdatedAt,
                )
                packages.add(pkg)
            }
        }
        return IndexSnapshot(
            inode = inode,
            mtimeSec = mtimeSec,
            mtimeNsec = mtimeNsec,
            fileLength = length,
            updatedAt = updatedAt,
            entries = map,
            packages = packages,
        )
    }

    private fun isSafeIconFileName(name: String): Boolean =
        name.length in 5..80 &&
            name.endsWith(".png") &&
            '/' !in name &&
            ".." !in name &&
            name.all { it.isLetterOrDigit() || it == '_' || it == '-' || it == '.' }

    private fun indexKey(packageName: String, shortcutId: String): String =
        "$packageName\u0000$shortcutId"
}
