// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.os4.systemuihook

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.view.WindowManager
import com.android.apksig.ApkSigner
import com.android.tools.smali.dexlib2.AccessFlags
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.Opcodes
import com.android.tools.smali.dexlib2.builder.MutableMethodImplementation
import com.android.tools.smali.dexlib2.builder.instruction.BuilderInstruction10x
import com.android.tools.smali.dexlib2.builder.instruction.BuilderInstruction35c
import com.android.tools.smali.dexlib2.builder.instruction.BuilderInstruction3rc
import com.android.tools.smali.dexlib2.dexbacked.DexBackedDexFile
import com.android.tools.smali.dexlib2.iface.ClassDef
import com.android.tools.smali.dexlib2.iface.DexFile
import com.android.tools.smali.dexlib2.iface.Method
import com.android.tools.smali.dexlib2.iface.MethodImplementation
import com.android.tools.smali.dexlib2.immutable.ImmutableDexFile
import com.android.tools.smali.dexlib2.immutable.ImmutableMethod
import com.android.tools.smali.dexlib2.immutable.reference.ImmutableMethodReference
import com.android.tools.smali.dexlib2.rewriter.DexRewriter
import com.android.tools.smali.dexlib2.rewriter.Rewriter
import com.android.tools.smali.dexlib2.rewriter.RewriterModule
import com.android.tools.smali.dexlib2.rewriter.Rewriters
import com.android.tools.smali.dexlib2.writer.io.FileDataStore
import com.android.tools.smali.dexlib2.writer.pool.DexPool
import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.FilterOutputStream
import java.io.OutputStream
import java.math.BigInteger
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.Properties
import java.util.TimeZone
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

internal object HomeApkSolidifier {
    private const val HOME_PACKAGE = "com.miui.home"
    private const val ENTRY_DESCRIPTOR = "Lbtm/m/os4/hyperpatch/HomeSolidifierEntry;"
    private const val ENTRY_INIT_METHOD = "init"
    private const val FOLDER_LIB_NAME = "libhyperchanger_folder.so"
    private const val SHADOWHOOK_LIB_NAME = "libshadowhook.so"
    private const val HYPERPATCH_LIB_NAME = "libhyperpatch.so"
    private const val DOCK_LIB_NAME = "libhyperchanger_dock.so"
    private const val NATIVE_INIT_LIST_ENTRY = "META-INF/xposed/native_init.list"
    private const val COMPANION_LIBS_ASSET = "assets/hc_home/companion_libs.list"
    private const val CONFIG_FILES_ASSET = "assets/hc_home/config_files.list"
    private val NON_HOME_NATIVE_LIBS = setOf("libhyperchanger_gallery.so", "libhyperchanger_clockfont.so")
    private const val KEYSTORE_NAME = "home_solidifier.p12"
    private const val BACKUP_DIR_NAME = "home_solidifier_backup"
    private const val BACKUP_META_NAME = "backup_meta.properties"
    private const val KEY_ALIAS = "hc_solidifier"
    private val KEYSTORE_PASS = "hyperchanger".toCharArray()
    private const val PAGE_ALIGN = 16384
    internal const val SOLIDIFIED_MARKER_ASSET = "assets/hc_home/solidified"

    private val PREFERRED_RUST_TARGET_LIBS = listOf(
        "lib/arm64-v8a/libapp_launcher.so",
        "lib/arm64-v8a/libresources_frb.so",
        "lib/arm64-v8a/libnative_widget_sdk.so",
    )

    enum class LauncherArchType {
        RUST_NATIVE,
        DEX,
        UNKNOWN,
    }

    data class SolidifyStatus(
        val installed: Boolean,
        val versionName: String? = null,
        val versionCode: Long = 0L,
        val solidified: Boolean = false,
        val archType: LauncherArchType = LauncherArchType.UNKNOWN,
        val isUpdatedSystemApp: Boolean = false,
        val splitCount: Int = 0,
        val bakedLibCount: Int = 0,
        val bakedConfigCount: Int = 0,
        val hasOriginalBackup: Boolean = false,
        val backupVersionName: String? = null,
        val backupTimestampMs: Long? = null,
        val backupSizeBytes: Long = 0L,
    )

    fun isHomeSolidified(context: Context): Boolean = runCatching {
        val info = context.packageManager.getApplicationInfo(
            HOME_PACKAGE,
            PackageManager.ApplicationInfoFlags.of(0),
        )
        isHomeSolidified(info.sourceDir) ||
            info.splitSourceDirs?.any { isHomeSolidified(it) } == true
    }.getOrDefault(false)

    fun isHomeSolidified(sourceApkPath: String?): Boolean {
        if (sourceApkPath.isNullOrBlank()) return false
        return runCatching {
            ZipFile(sourceApkPath).use { zip ->
                zip.getEntry(SOLIDIFIED_MARKER_ASSET) != null ||
                    zip.getEntry("lib/arm64-v8a/$FOLDER_LIB_NAME") != null
            }
        }.getOrDefault(false)
    }

    fun inspect(context: Context): SolidifyStatus {
        val pm = context.packageManager
        val backupDir = File(context.filesDir, BACKUP_DIR_NAME)
        val backupBase = File(backupDir, "base.apk")
        val hasBackup = backupBase.isFile && backupBase.length() > 0L
        var backupVersionName: String? = null
        var backupTimestampMs: Long? = null
        var backupSizeBytes = 0L
        if (hasBackup) {
            val metaFile = File(backupDir, BACKUP_META_NAME)
            if (metaFile.isFile) {
                runCatching {
                    val props = Properties()
                    metaFile.inputStream().use { props.load(it) }
                    backupVersionName = props.getProperty("versionName")?.takeIf { it.isNotBlank() }
                    backupTimestampMs = props.getProperty("timestamp")?.toLongOrNull()
                }
            }
            backupSizeBytes = backupDir.listFiles()
                ?.filter { it.isFile && it.name.endsWith(".apk") }
                ?.sumOf { it.length() }
                ?: 0L
        }

        val pkgInfo = runCatching {
            pm.getPackageInfo(HOME_PACKAGE, PackageManager.PackageInfoFlags.of(0))
        }.getOrNull()
        val homeInfo = pkgInfo?.applicationInfo
            ?: return SolidifyStatus(
                installed = false,
                hasOriginalBackup = hasBackup,
                backupVersionName = backupVersionName,
                backupTimestampMs = backupTimestampMs,
                backupSizeBytes = backupSizeBytes,
            )

        val splitPaths = homeInfo.splitSourceDirs?.filter { File(it).isFile }.orEmpty()
        val allApks = buildList {
            if (!homeInfo.sourceDir.isNullOrBlank()) add(homeInfo.sourceDir)
            addAll(splitPaths)
        }
        val solidified = allApks.any { isHomeSolidified(it) }
        val isUpdated = (homeInfo.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0

        var hasDex = false
        var hasArm64So = false
        val bakedLibs = hashSetOf<String>()
        var bakedConfigCount = 0

        for (apkPath in allApks) {
            runCatching {
                ZipFile(apkPath).use { zip ->
                    if (!hasDex && zip.entries().asSequence().any { it.name.matches(Regex("classes\\d*\\.dex")) }) {
                        hasDex = true
                    }
                    if (!hasArm64So && zip.entries().asSequence().any {
                            it.name.startsWith("lib/arm64-v8a/") && it.name.endsWith(".so")
                        }
                    ) {
                        hasArm64So = true
                    }
                    if (solidified) {
                        zip.entries().asSequence()
                            .map { it.name }
                            .filter {
                                it.startsWith("lib/arm64-v8a/") &&
                                    it.endsWith(".so") &&
                                    (it.startsWith("lib/arm64-v8a/libhyperchanger_") ||
                                        it == "lib/arm64-v8a/$HYPERPATCH_LIB_NAME" ||
                                        it == "lib/arm64-v8a/$SHADOWHOOK_LIB_NAME")
                            }
                            .forEach(bakedLibs::add)
                        val cfgEntry = zip.getEntry(CONFIG_FILES_ASSET)
                        if (cfgEntry != null && bakedConfigCount == 0) {
                            bakedConfigCount = zip.getInputStream(cfgEntry).bufferedReader().useLines { lines ->
                                lines.count { it.isNotBlank() }
                            }
                        }
                    }
                }
            }
        }

        val archType = when {
            hasDex -> LauncherArchType.DEX
            hasArm64So -> LauncherArchType.RUST_NATIVE
            else -> LauncherArchType.UNKNOWN
        }

        return SolidifyStatus(
            installed = true,
            versionName = pkgInfo.versionName,
            versionCode = pkgInfo.longVersionCode,
            solidified = solidified,
            archType = archType,
            isUpdatedSystemApp = isUpdated,
            splitCount = splitPaths.size,
            bakedLibCount = bakedLibs.size,
            bakedConfigCount = bakedConfigCount,
            hasOriginalBackup = hasBackup,
            backupVersionName = backupVersionName,
            backupTimestampMs = backupTimestampMs,
            backupSizeBytes = backupSizeBytes,
        )
    }

    fun deleteOriginalBackup(context: Context): Boolean = runCatching {
        val backupDir = File(context.filesDir, BACKUP_DIR_NAME)
        val tempDir = File(context.filesDir, "${BACKUP_DIR_NAME}.tmp")
        tempDir.deleteRecursively()
        if (backupDir.exists()) backupDir.deleteRecursively() else true
    }.getOrDefault(false)

    data class Result(
        val success: Boolean,
        val message: String,
    )

    private fun backupOriginalIfClean(
        context: Context,
        homeInfo: ApplicationInfo,
        pkgInfo: PackageInfo,
        onProgress: (String) -> Unit,
    ) {
        val sourceApk = File(homeInfo.sourceDir)
        val splitPaths = homeInfo.splitSourceDirs?.filter { File(it).isFile }.orEmpty()
        val alreadySolidified = isHomeSolidified(sourceApk.absolutePath) ||
            splitPaths.any { isHomeSolidified(it) }
        if (alreadySolidified) return

        onProgress(tr("home_solidify_backing_up", "正在备份原版桌面 APK..."))
        val tempDir = File(context.filesDir, "${BACKUP_DIR_NAME}.tmp").apply {
            deleteRecursively()
            mkdirs()
        }
        val backupDir = File(context.filesDir, BACKUP_DIR_NAME)
        try {
            sourceApk.inputStream().use { input ->
                FileOutputStream(File(tempDir, "base.apk")).use { output -> input.copyTo(output) }
            }
            splitPaths.forEachIndexed { idx, path ->
                File(path).inputStream().use { input ->
                    FileOutputStream(File(tempDir, "split_$idx.apk")).use { output -> input.copyTo(output) }
                }
            }
            val props = Properties().apply {
                setProperty("versionName", pkgInfo.versionName ?: "")
                setProperty("versionCode", pkgInfo.longVersionCode.toString())
                setProperty("timestamp", System.currentTimeMillis().toString())
            }
            FileOutputStream(File(tempDir, BACKUP_META_NAME)).use { out ->
                props.store(out, "HyperChanger Original Launcher Backup")
            }
            if (backupDir.exists()) backupDir.deleteRecursively()
            check(tempDir.renameTo(backupDir)) { "Failed to finalize original launcher backup" }
        } catch (t: Throwable) {
            tempDir.deleteRecursively()
            throw t
        }
    }

    private fun buildSignedPatchedApks(
        context: Context,
        workDir: File,
        onProgress: (String) -> Unit,
    ): Pair<File, List<File>> {
        val pm = context.packageManager
        val homeInfo = pm.getApplicationInfo(HOME_PACKAGE, PackageManager.ApplicationInfoFlags.of(0))
        val sourceApk = File(homeInfo.sourceDir)
        check(sourceApk.isFile) { "Cannot read $HOME_PACKAGE base APK: ${homeInfo.sourceDir}" }

        onProgress(tr("home_solidify_step_prepare", "正在读取配置与原生库..."))
        val bakedAssets = buildBakedAssets(context)
        val nativeLibs = loadRequiredNativeLibs(context)

        val splitPaths = homeInfo.splitSourceDirs?.filter { File(it).isFile }.orEmpty()
        val hasBaseDex = hasDexEntries(sourceApk)
        val baseHasTargetLib = findTargetArm64Lib(sourceApk) != null

        val unsignedBase = File(workDir, "unsigned_base.apk")
        val signedBase = File(workDir, "signed_base.apk")
        val unsignedSplits = mutableListOf<File>()

        if (hasBaseDex) {
            onProgress(tr("home_solidify_step_dex", "正在提取引导类并修补桌面 DEX..."))
            val appClassName = homeInfo.className?.takeIf { it.isNotBlank() }
                ?: "com.miui.home.launcher.Application"
            val appDescriptor = "L${appClassName.replace('.', '/')};"
            val entryClassDef = extractEntryClassDef(context)
            val dexPatched = patchDexApk(
                sourceApk = sourceApk,
                outputApk = unsignedBase,
                workDir = workDir,
                appDescriptor = appDescriptor,
                entryClassDef = entryClassDef,
                nativeLibs = nativeLibs,
                bakedAssets = bakedAssets,
            )
            if (!dexPatched) {
                check(baseHasTargetLib || splitPaths.any { findTargetArm64Lib(File(it)) != null }) {
                    "Application class $appDescriptor not found in $HOME_PACKAGE DEX files"
                }
                // Fallback to native ELF injection if DEX lacked the expected Application class.
                patchNativeBaseOrSplits(
                    sourceApk = sourceApk,
                    splitPaths = splitPaths,
                    unsignedBase = unsignedBase,
                    workDir = workDir,
                    nativeLibs = nativeLibs,
                    bakedAssets = bakedAssets,
                    onProgress = onProgress,
                    outUnsignedSplits = unsignedSplits,
                )
            } else {
                splitPaths.forEachIndexed { idx, path ->
                    unsignedSplits += copyStripMetaInf(File(path), File(workDir, "unsigned_split_$idx.apk"))
                }
            }
        } else {
            onProgress(tr("home_solidify_step_native", "检测到 Rust 原生桌面，正在注入原生入口..."))
            patchNativeBaseOrSplits(
                sourceApk = sourceApk,
                splitPaths = splitPaths,
                unsignedBase = unsignedBase,
                workDir = workDir,
                nativeLibs = nativeLibs,
                bakedAssets = bakedAssets,
                onProgress = onProgress,
                outUnsignedSplits = unsignedSplits,
            )
        }

        onProgress(tr("home_solidify_step_sign", "正在签名 APK..."))
        var (privateKey, cert) = loadOrCreateSigningIdentity(context)
        try {
            signApk(unsignedBase, signedBase, privateKey, cert)
        } catch (_: Throwable) {
            File(context.filesDir, KEYSTORE_NAME).delete()
            val fresh = loadOrCreateSigningIdentity(context)
            privateKey = fresh.first
            cert = fresh.second
            signApk(unsignedBase, signedBase, privateKey, cert)
        }
        val finalSignedSplits = unsignedSplits.mapIndexed { idx, unsignedSplit ->
            val signedSplit = File(workDir, "signed_split_$idx.apk")
            signApk(unsignedSplit, signedSplit, privateKey, cert)
            signedSplit
        }
        return signedBase to finalSignedSplits
    }

    fun solidifyAndInstall(context: Context, onProgress: (String) -> Unit = {}): Result = runCatching {
        val pm = context.packageManager
        val pkgInfo = pm.getPackageInfo(HOME_PACKAGE, PackageManager.PackageInfoFlags.of(0))
        val homeInfo = pkgInfo.applicationInfo
            ?: error("Cannot read $HOME_PACKAGE application info")

        backupOriginalIfClean(context, homeInfo, pkgInfo, onProgress)

        val workDir = File(context.cacheDir, "home_solidifier").apply {
            deleteRecursively()
            mkdirs()
        }
        try {
            val (signedBase, finalSignedSplits) = buildSignedPatchedApks(context, workDir, onProgress)

            onProgress(tr("home_solidify_step_config", "正在写入桌面配置文件..."))
            val prefs = context.getSharedPreferences(REMOTE_PREFERENCE_GROUP, Context.MODE_PRIVATE)
            stageHomeRecentsNativeConfig(context, readHomeRecentsSettings(prefs))

            onProgress(tr("home_solidify_step_install", "正在通过 Root 安装覆盖桌面..."))
            installPatchedApk(signedBase, finalSignedSplits)

            stageHomeRecentsNativeConfig(context, readHomeRecentsSettings(prefs))
            runRoot("am force-stop $HOME_PACKAGE")
        } finally {
            workDir.deleteRecursively()
        }

        Result(
            success = true,
            message = tr(
                "home_solidify_success_msg",
                "桌面固化并安装成功！之后即使卸载 HyperChanger，桌面仍会保留已固化的全部功能（配置文件位于 /data/user/0/com.miui.home/files/）。",
            ),
        )
    }.getOrElse { error ->
        Result(
            success = false,
            message = error.message ?: error.javaClass.simpleName,
        )
    }

    fun exportSolidifiedApk(
        context: Context,
        outputUri: Uri,
        onProgress: (String) -> Unit = {},
    ): Result = runCatching {
        val workDir = File(context.cacheDir, "home_solidifier_export").apply {
            deleteRecursively()
            mkdirs()
        }
        val exportedSplitCount: Int
        try {
            val (signedBase, signedSplits) = buildSignedPatchedApks(context, workDir, onProgress)
            exportedSplitCount = signedSplits.size
            onProgress(tr("home_solidify_step_export", "正在导出安装包..."))
            val outStream = context.contentResolver.openOutputStream(outputUri)
                ?: error("Cannot open destination URI for writing")
            outStream.use { dest ->
                if (signedSplits.isEmpty()) {
                    signedBase.inputStream().use { it.copyTo(dest) }
                } else {
                    ZipOutputStream(dest).use { zos ->
                        val baseEntry = ZipEntry("base.apk")
                        zos.putNextEntry(baseEntry)
                        signedBase.inputStream().use { it.copyTo(zos) }
                        zos.closeEntry()
                        signedSplits.forEachIndexed { idx, split ->
                            val entry = ZipEntry("split_$idx.apk")
                            zos.putNextEntry(entry)
                            split.inputStream().use { it.copyTo(zos) }
                            zos.closeEntry()
                        }
                    }
                }
            }
        } finally {
            workDir.deleteRecursively()
        }
        val msg = if (exportedSplitCount == 0) {
            tr("home_solidify_export_apk_success", "已导出固化版桌面 APK")
        } else {
            tr("home_solidify_export_zip_success", "已导出固化版桌面分包 ZIP（包含 base.apk 与 split APK）")
        }
        Result(success = true, message = msg)
    }.getOrElse { error ->
        Result(
            success = false,
            message = error.message ?: error.javaClass.simpleName,
        )
    }

    fun syncConfigOnly(context: Context, onProgress: (String) -> Unit = {}): Result = runCatching {
        onProgress(tr("home_solidify_step_config", "正在写入桌面配置文件..."))
        val prefs = context.getSharedPreferences(REMOTE_PREFERENCE_GROUP, Context.MODE_PRIVATE)
        val ok = stageHomeRecentsNativeConfig(context, readHomeRecentsSettings(prefs))
        check(ok) { tr("home_solidify_sync_failed", "写入桌面配置失败，请确认 Root 权限已授予。") }
        runRoot("am force-stop $HOME_PACKAGE")
        Result(
            success = true,
            message = tr("home_solidify_sync_success", "当前配置已同步至桌面并重启生效。"),
        )
    }.getOrElse { error ->
        Result(
            success = false,
            message = error.message ?: error.javaClass.simpleName,
        )
    }

    fun cleanupStagedLauncherConfigs(context: Context) {
        val launcherDataDir = runCatching {
            context.packageManager.getApplicationInfo(
                HOME_PACKAGE,
                PackageManager.ApplicationInfoFlags.of(0),
            ).dataDir
        }.getOrNull()?.takeIf { it.isNotBlank() } ?: "/data/user/0/$HOME_PACKAGE"
        val filesDir = "$launcherDataDir/files"
        val targets = listOf(
            "$filesDir/hyperpatch.bin",
            "$filesDir/hyperchanger-safety",
            "$filesDir/hyperdock-reveal-duration",
            "$filesDir/hyperchanger-launch-tilt",
            "$filesDir/$HOME_ICON_NO_CLIP_FLAG_NAME",
            "$filesDir/$HOME_NIGHT_ICONS_FLAG_NAME",
            "$filesDir/$HOME_APP_NOMASK_FILE_NAME",
            "$filesDir/hyperchanger-shortcut-nomask",
            "/data/adb/hyperpatch.bin",
        ).joinToString(" ") { shellQuote(it) }
        val shortcutDir = shellQuote("$filesDir/$HOME_SHORTCUT_ICONS_SUBDIR_NAME")
        runRoot("rm -f $targets && rm -rf $shortcutDir")
    }

    fun restoreOriginalBackup(
        context: Context,
        cleanConfig: Boolean,
        onProgress: (String) -> Unit = {},
    ): Result = runCatching {
        val backupDir = File(context.filesDir, BACKUP_DIR_NAME)
        val backupBase = File(backupDir, "base.apk")
        check(backupBase.isFile && backupBase.length() > 0L) {
            tr("home_solidify_backup_missing", "未找到本地原版桌面备份。")
        }
        val backupSplits = backupDir.listFiles()
            ?.filter { it.isFile && it.name.matches(Regex("split_\\d+\\.apk")) }
            ?.sortedBy { it.name.removePrefix("split_").removeSuffix(".apk").toIntOrNull() ?: 0 }
            .orEmpty()

        onProgress(tr("home_solidify_step_restore_backup", "正在恢复原版桌面备份..."))
        try {
            installPatchedApk(backupBase, backupSplits)
        } catch (t: Throwable) {
            val detail = t.message ?: t.javaClass.simpleName
            val hint = tr(
                "home_solidify_restore_corepatch_hint",
                "若提示签名不一致，请确认已开启核心破解（CorePatch）后重试，或选择回退系统内置版。",
            )
            throw IllegalStateException("$detail\n$hint", t)
        }

        if (cleanConfig) {
            onProgress(tr("home_solidify_step_clean_config", "正在清理固化配置文件..."))
            runCatching { cleanupStagedLauncherConfigs(context) }
        }
        runRoot("am force-stop $HOME_PACKAGE")
        Result(
            success = true,
            message = tr("home_solidify_restore_backup_success", "已恢复原版桌面备份并重启桌面。"),
        )
    }.getOrElse { error ->
        Result(
            success = false,
            message = error.message ?: error.javaClass.simpleName,
        )
    }

    fun uninstallSystemUpdates(
        context: Context,
        cleanConfig: Boolean,
        onProgress: (String) -> Unit = {},
    ): Result = runCatching {
        onProgress(tr("home_solidify_step_uninstall_updates", "正在卸载桌面更新并回退系统内置版..."))
        runRoot("pm uninstall-system-updates $HOME_PACKAGE")
        if (cleanConfig) {
            onProgress(tr("home_solidify_step_clean_config", "正在清理固化配置文件..."))
            runCatching { cleanupStagedLauncherConfigs(context) }
        }
        runRoot("am force-stop $HOME_PACKAGE")
        Result(
            success = true,
            message = tr("home_solidify_uninstall_updates_success", "已卸载桌面更新并回退至系统内置版本。"),
        )
    }.getOrElse { error ->
        Result(
            success = false,
            message = error.message ?: error.javaClass.simpleName,
        )
    }

    private fun patchNativeBaseOrSplits(
        sourceApk: File,
        splitPaths: List<String>,
        unsignedBase: File,
        workDir: File,
        nativeLibs: Map<String, ByteArray>,
        bakedAssets: Map<String, ByteArray>,
        onProgress: (String) -> Unit,
        outUnsignedSplits: MutableList<File>,
    ) {
        val baseTargetLib = findTargetArm64Lib(sourceApk)
        if (baseTargetLib != null) {
            onProgress("正在修补 ${baseTargetLib.substringAfterLast('/')}...")
            patchNativeApk(
                sourceApk = sourceApk,
                outputApk = unsignedBase,
                targetElfEntryName = baseTargetLib,
                nativeLibs = nativeLibs,
                bakedAssets = bakedAssets,
            )
            splitPaths.forEachIndexed { idx, path ->
                outUnsignedSplits += copyStripMetaInf(File(path), File(workDir, "unsigned_split_$idx.apk"))
            }
            return
        }

        // Split APK layout: keep bakedAssets in base.apk, patch the arm64 split APK.
        patchNativeApk(
            sourceApk = sourceApk,
            outputApk = unsignedBase,
            targetElfEntryName = null,
            nativeLibs = emptyMap(),
            bakedAssets = bakedAssets,
        )
        var patchedAnySplit = false
        splitPaths.forEachIndexed { idx, path ->
            val splitFile = File(path)
            val unsignedSplit = File(workDir, "unsigned_split_$idx.apk")
            val splitTargetLib = if (!patchedAnySplit) findTargetArm64Lib(splitFile) else null
            if (splitTargetLib != null) {
                onProgress("正在修补 ${splitTargetLib.substringAfterLast('/')}...")
                patchNativeApk(
                    sourceApk = splitFile,
                    outputApk = unsignedSplit,
                    targetElfEntryName = splitTargetLib,
                    nativeLibs = nativeLibs,
                    bakedAssets = emptyMap(),
                )
                patchedAnySplit = true
            } else {
                copyStripMetaInf(splitFile, unsignedSplit)
            }
            outUnsignedSplits += unsignedSplit
        }
        check(patchedAnySplit) {
            "No arm64-v8a native library found in $HOME_PACKAGE APK"
        }
    }

    private fun hasDexEntries(apkFile: File): Boolean = ZipFile(apkFile).use { zip ->
        zip.entries().asSequence().any { it.name.matches(Regex("classes\\d*\\.dex")) }
    }

    private fun findTargetArm64Lib(apkFile: File): String? = ZipFile(apkFile).use { zip ->
        for (preferred in PREFERRED_RUST_TARGET_LIBS) {
            if (zip.getEntry(preferred) != null) return@use preferred
        }
        zip.entries().asSequence()
            .map { it.name }
            .firstOrNull { name ->
                name.startsWith("lib/arm64-v8a/") &&
                    name.endsWith(".so") &&
                    name != "lib/arm64-v8a/$FOLDER_LIB_NAME" &&
                    name != "lib/arm64-v8a/$SHADOWHOOK_LIB_NAME" &&
                    name != "lib/arm64-v8a/$HYPERPATCH_LIB_NAME" &&
                    name != "lib/arm64-v8a/$DOCK_LIB_NAME" &&
                    !name.startsWith("lib/arm64-v8a/libhyperchanger_") &&
                    !name.startsWith("lib/arm64-v8a/libhyperpatch")
            }
    }

    private fun buildBakedAssets(context: Context): Map<String, ByteArray> {
        val local = context.getSharedPreferences(REMOTE_PREFERENCE_GROUP, Context.MODE_PRIVATE)
        val safety = readModuleSafety(local)
        val desktopAllowed = safety.allows(SafetySection.DESKTOP)
        val glassAllowed = safety.allows(SafetySection.GLASS)

        val settings = readHomeRecentsSettings(local)
        val folderSettings = readHomeFolderSettings(local)
        val materialSettings = readHomeMaterialSettings(local)
        val nativeDock = readHomeNativeDockSettings(local)
        val multiSplitSettings = readLocalHomeMultiSplitSettings(context)
        val folderViewport = readHomeFolderViewport(local)
        val launchAnim = readHomeLaunchAnimationSettings(local)
        val widgets = readWidgetSettings(local)
        val appearance = readHomeAppearance(local)
        val menu = resolveShortcutMenu(local)

        val blob = if (!desktopAllowed) {
            buildHomeLauncherBlob(0, 0, fullGlass = HomeGlassNativeSettings())
        } else {
            buildHomeLauncherBlob(
                settings.clearMode.value,
                folderSettings.effectiveColumns,
                folderSettings.rowSpacing,
                folderSettings.rowSpacingEnabled,
                if (glassAllowed) materialSettings else HomeMaterialSettings(),
                nativeDock,
                multiSplitSettings.enabled,
                if (glassAllowed) resolveHomeGlassNativeSettings(local) else HomeGlassNativeSettings(),
                widgets.copy(androidGlass = glassAllowed && widgets.androidGlass),
                folderViewport,
                appearance,
                if (glassAllowed) menu else menu.copy(glass = HomeGlassNativeRecord()),
            )
        }

        val assets = linkedMapOf<String, ByteArray>()
        assets[SOLIDIFIED_MARKER_ASSET] = "1".toByteArray()
        assets["assets/hc_home/hyperpatch.bin"] = blob
        assets["assets/hc_home/hyperchanger-safety"] = moduleSafetyNativeFlags(local).toString().toByteArray()

        val revealEnabled = desktopAllowed && nativeDock.enabled && nativeDock.glass &&
            local.getBoolean(KEY_DOCK_ENTRY_ANIMATION, true)
        if (revealEnabled) {
            assets["assets/hc_home/hyperdock-reveal-duration"] = "follow".toByteArray()
        }

        if (desktopAllowed && launchAnim.enabled) {
            val bounds = runCatching {
                context.getSystemService(WindowManager::class.java)?.maximumWindowMetrics?.bounds
            }.getOrNull()
            val dispW = if (bounds != null) minOf(bounds.width(), bounds.height()) else 0
            val dispH = if (bounds != null) maxOf(bounds.width(), bounds.height()) else 0
            val payload = launchAnim.toNativeConfigPayload(dispW, dispH)
            if (payload.isNotEmpty()) {
                assets["assets/hc_home/hyperchanger-launch-tilt"] = payload.toByteArray()
            }
        }
        val customIcons = readHomeCustomIconSettings(local)
        if (desktopAllowed && customIcons.disableLaunchIconFill && customIcons.lastAppliedCount > 0) {
            assets["assets/hc_home/$HOME_ICON_NO_CLIP_FLAG_NAME"] = "1\n".toByteArray()
        }
        if (desktopAllowed && customIcons.writeNightModeIcons && customIcons.lastAppliedCount > 0) {
            assets["assets/hc_home/$HOME_NIGHT_ICONS_FLAG_NAME"] = "1\n".toByteArray()
        }
        if (desktopAllowed && customIcons.lastAppliedCount > 0) {
            val launcherDataDir = runCatching {
                context.packageManager.getApplicationInfo(
                    HOME_LAUNCHER_PACKAGE,
                    PackageManager.ApplicationInfoFlags.of(0L),
                ).dataDir
            }.getOrNull()?.takeIf { it.isNotBlank() && !it.contains('\'') && !it.contains('\n') }
                ?: "/data/user/0/$HOME_LAUNCHER_PACKAGE"
            for (maskConfigName in listOf(HOME_APP_NOMASK_FILE_NAME, "hyperchanger-shortcut-nomask")) {
                val stagedBytes = HomeCustomIconEngine.runRootBytes(
                    "if [ -f '$launcherDataDir/files/$maskConfigName' ] && [ -s '$launcherDataDir/files/$maskConfigName' ]; then cat '$launcherDataDir/files/$maskConfigName'; else exit 1; fi",
                    timeoutMs = 3_000L,
                )
                if (stagedBytes != null && stagedBytes.isNotEmpty() && stagedBytes.size <= 512 * 1024) {
                    assets["assets/hc_home/$maskConfigName"] = stagedBytes
                }
            }
        }
        val configNames = assets.keys
            .filter { it.startsWith("assets/hc_home/") && it != SOLIDIFIED_MARKER_ASSET }
            .map { it.removePrefix("assets/hc_home/") }
        if (configNames.isNotEmpty()) {
            assets[CONFIG_FILES_ASSET] = configNames.joinToString("\n").toByteArray()
        }
        val companionLibs = discoverCompanionNativeLibs(context)
        if (companionLibs.isNotEmpty()) {
            assets[COMPANION_LIBS_ASSET] = companionLibs.joinToString("\n").toByteArray()
        }
        return assets
    }

    private fun discoverCompanionNativeLibs(context: Context): List<String> {
        val discovered = linkedSetOf<String>()
        runCatching {
            ZipFile(context.applicationInfo.sourceDir).use { zip ->
                val entry = zip.getEntry(NATIVE_INIT_LIST_ENTRY) ?: return@use
                zip.getInputStream(entry).bufferedReader().useLines { lines ->
                    lines.map { it.trim() }
                        .filter { it.isNotEmpty() && it.endsWith(".so") }
                        .filter { it != FOLDER_LIB_NAME && it != SHADOWHOOK_LIB_NAME && it !in NON_HOME_NATIVE_LIBS }
                        .forEach(discovered::add)
                }
            }
        }
        discovered.add(HYPERPATCH_LIB_NAME)
        discovered.add(DOCK_LIB_NAME)
        return discovered.toList()
    }

    private fun loadRequiredNativeLibs(context: Context): Map<String, ByteArray> {
        val required = listOf(FOLDER_LIB_NAME, SHADOWHOOK_LIB_NAME)
        val optional = discoverCompanionNativeLibs(context)
        val allLibs = required + optional
        val found = linkedMapOf<String, ByteArray>()
        val nativeDir = File(context.applicationInfo.nativeLibraryDir)
        for (libName in allLibs) {
            val direct = File(nativeDir, libName)
            if (direct.isFile) {
                found["lib/arm64-v8a/$libName"] = direct.readBytes()
            }
        }
        if (found.size < allLibs.size) {
            val candidateApks = buildList {
                add(context.applicationInfo.sourceDir)
                context.applicationInfo.splitSourceDirs?.let(::addAll)
            }.distinct()
            for (apkPath in candidateApks) {
                ZipFile(apkPath).use { zip ->
                    for (libName in allLibs) {
                        val entryPath = "lib/arm64-v8a/$libName"
                        if (found.containsKey(entryPath)) continue
                        val entry = zip.getEntry(entryPath) ?: continue
                        found[entryPath] = zip.getInputStream(entry).use { it.readBytes() }
                    }
                }
            }
        }
        for (libName in required) {
            check(found.containsKey("lib/arm64-v8a/$libName")) {
                "Missing required native library $libName in HyperChanger APK"
            }
        }
        return found
    }

    private fun extractEntryClassDef(context: Context): ClassDef {
        val opcodes = Opcodes.forApi(35)
        ZipFile(context.applicationInfo.sourceDir).use { zip ->
            val dexEntries = zip.entries().asSequence()
                .filter { it.name.matches(Regex("classes\\d*\\.dex")) }
                .sortedBy { it.name }
                .toList()
            for (entry in dexEntries) {
                val dexFile = zip.getInputStream(entry).use {
                    DexBackedDexFile.fromInputStream(opcodes, BufferedInputStream(it))
                }
                val match = dexFile.classes.firstOrNull { it.type == ENTRY_DESCRIPTOR }
                if (match != null) return match
            }
        }
        error("Could not locate $ENTRY_DESCRIPTOR in HyperChanger DEX")
    }

    private fun patchNativeApk(
        sourceApk: File,
        outputApk: File,
        targetElfEntryName: String?,
        nativeLibs: Map<String, ByteArray>,
        bakedAssets: Map<String, ByteArray>,
    ) {
        ZipFile(sourceApk).use { srcZip ->
            val countingOut = CountingOutputStream(FileOutputStream(outputApk))
            ZipOutputStream(countingOut).use { zos ->
                val writtenNames = hashSetOf<String>()
                for (entry in srcZip.entries().asSequence()) {
                    val name = entry.name
                    if (name.startsWith("META-INF/")) continue
                    if (nativeLibs.containsKey(name) || bakedAssets.containsKey(name)) continue
                    var bytes = srcZip.getInputStream(entry).use { it.readBytes() }
                    if (name == "AndroidManifest.xml") {
                        bytes = stripConflictingPermissionsFromManifest(bytes)
                    } else if (name == targetElfEntryName) {
                        bytes = patchElfAddNeeded(bytes, FOLDER_LIB_NAME)
                    }
                    val storeUncompressed = entry.method == ZipEntry.STORED ||
                        name == "resources.arsc" ||
                        name.endsWith(".so")
                    val align = if (name.endsWith(".so")) PAGE_ALIGN else 4
                    writeZipEntry(
                        zos = zos,
                        countingOut = countingOut,
                        name = name,
                        data = bytes,
                        stored = storeUncompressed,
                        alignment = align,
                    )
                    writtenNames.add(name)
                }
                for ((name, bytes) in nativeLibs) {
                    if (writtenNames.add(name)) {
                        writeZipEntry(
                            zos = zos,
                            countingOut = countingOut,
                            name = name,
                            data = bytes,
                            stored = true,
                            alignment = PAGE_ALIGN,
                        )
                    }
                }
                for ((name, bytes) in bakedAssets) {
                    if (writtenNames.add(name)) {
                        writeZipEntry(
                            zos = zos,
                            countingOut = countingOut,
                            name = name,
                            data = bytes,
                            stored = true,
                            alignment = 4,
                        )
                    }
                }
            }
        }
    }

    private fun copyStripMetaInf(sourceApk: File, outputApk: File): File {
        ZipFile(sourceApk).use { srcZip ->
            val countingOut = CountingOutputStream(FileOutputStream(outputApk))
            ZipOutputStream(countingOut).use { zos ->
                for (entry in srcZip.entries().asSequence()) {
                    val name = entry.name
                    if (name.startsWith("META-INF/")) continue
                    val bytes = srcZip.getInputStream(entry).use { it.readBytes() }
                    val storeUncompressed = entry.method == ZipEntry.STORED ||
                        name == "resources.arsc" ||
                        name.endsWith(".so")
                    val align = if (name.endsWith(".so")) PAGE_ALIGN else 4
                    writeZipEntry(zos, countingOut, name, bytes, storeUncompressed, align)
                }
            }
        }
        return outputApk
    }

    private fun patchDexApk(
        sourceApk: File,
        outputApk: File,
        workDir: File,
        appDescriptor: String,
        entryClassDef: ClassDef,
        nativeLibs: Map<String, ByteArray>,
        bakedAssets: Map<String, ByteArray>,
    ): Boolean {
        val opcodes = Opcodes.forApi(35)
        ZipFile(sourceApk).use { srcZip ->
            val dexNames = srcZip.entries().asSequence()
                .map { it.name }
                .filter { it.matches(Regex("classes\\d*\\.dex")) }
                .toList()

            var patchedDexName: String? = null
            var patchedDexBytes: ByteArray? = null
            var maxDexIndex = 1

            for (dexName in dexNames) {
                val idx = dexName.removePrefix("classes").removeSuffix(".dex").toIntOrNull() ?: 1
                if (idx > maxDexIndex) maxDexIndex = idx
                if (patchedDexBytes != null) continue

                val dexFile = srcZip.getInputStream(srcZip.getEntry(dexName)).use {
                    DexBackedDexFile.fromInputStream(opcodes, BufferedInputStream(it))
                }
                val targetApp = dexFile.classes.firstOrNull { it.type == appDescriptor } ?: continue
                val rewritten = injectBootstrapIntoApplication(dexFile, targetApp, opcodes)
                val outDexFile = File(workDir, "patched_$dexName")
                DexPool.writeTo(FileDataStore(outDexFile), rewritten)
                patchedDexName = dexName
                patchedDexBytes = outDexFile.readBytes()
            }

            if (patchedDexBytes == null) return false

            val entryDexName = "classes${maxDexIndex + 1}.dex"
            val entryDexFile = File(workDir, entryDexName)
            DexPool.writeTo(
                FileDataStore(entryDexFile),
                ImmutableDexFile(opcodes, listOf(entryClassDef)),
            )
            val entryDexBytes = entryDexFile.readBytes()

            val countingOut = CountingOutputStream(FileOutputStream(outputApk))
            ZipOutputStream(countingOut).use { zos ->
                val writtenNames = hashSetOf<String>()

                for (entry in srcZip.entries().asSequence()) {
                    val name = entry.name
                    if (name.startsWith("META-INF/")) continue
                    if (nativeLibs.containsKey(name) || bakedAssets.containsKey(name) || name == entryDexName) {
                        continue
                    }
                    var bytes = if (name == patchedDexName) {
                        patchedDexBytes
                    } else {
                        srcZip.getInputStream(entry).use { it.readBytes() }
                    }
                    if (name == "AndroidManifest.xml") {
                        bytes = stripConflictingPermissionsFromManifest(bytes)
                    }
                    val storeUncompressed = entry.method == ZipEntry.STORED ||
                        name == "resources.arsc" ||
                        name.endsWith(".so")
                    val align = if (name.endsWith(".so")) PAGE_ALIGN else 4
                    writeZipEntry(
                        zos = zos,
                        countingOut = countingOut,
                        name = name,
                        data = bytes,
                        stored = storeUncompressed,
                        alignment = align,
                    )
                    writtenNames.add(name)
                }

                if (writtenNames.add(entryDexName)) {
                    writeZipEntry(
                        zos = zos,
                        countingOut = countingOut,
                        name = entryDexName,
                        data = entryDexBytes,
                        stored = false,
                        alignment = 4,
                    )
                }
                for ((name, bytes) in nativeLibs) {
                    if (writtenNames.add(name)) {
                        writeZipEntry(
                            zos = zos,
                            countingOut = countingOut,
                            name = name,
                            data = bytes,
                            stored = true,
                            alignment = PAGE_ALIGN,
                        )
                    }
                }
                for ((name, bytes) in bakedAssets) {
                    if (writtenNames.add(name)) {
                        writeZipEntry(
                            zos = zos,
                            countingOut = countingOut,
                            name = name,
                            data = bytes,
                            stored = true,
                            alignment = 4,
                        )
                    }
                }
            }
        }
        return true
    }

    /**
     * Injects a DT_NEEDED entry into an ELF64 little-endian shared library by appending a new
     * 16KB-aligned PT_LOAD segment (repurposing PT_NOTE) that holds the extended .dynstr and
     * .dynamic tables. Idempotent if [libName] is already present in DT_NEEDED.
     */
    /**
     * Removes `<permission>` declarations not owned by `com.miui.home` / `com.android.launcher`
     * (e.g. `com.miui.securitycenter.POWER_CENTER_COMMON_PERMISSION` owned by `com.miui.rom`)
     * so re-signing with HyperChanger's key does not fail with INSTALL_FAILED_DUPLICATE_PERMISSION.
     */
    private fun stripConflictingPermissionsFromManifest(axml: ByteArray): ByteArray {
        if (axml.size < 16) return axml
        val buf = ByteBuffer.wrap(axml).order(ByteOrder.LITTLE_ENDIAN)
        val magic = buf.getInt(0)
        if (magic != 0x00080003) return axml

        val spType = buf.getShort(8).toInt() and 0xFFFF
        if (spType != 0x0001) return axml
        val spHdrSz = buf.getShort(10).toInt() and 0xFFFF
        val spSz = buf.getInt(12)
        val strCnt = buf.getInt(16)
        val flags = buf.getInt(24)
        val strStart = buf.getInt(28)
        val isUtf8 = (flags and 0x100) != 0

        val poolBase = 8 + strStart
        val strings = ArrayList<String>(strCnt)
        for (i in 0 until strCnt) {
            val strOff = buf.getInt(8 + spHdrSz + i * 4)
            var p = poolBase + strOff
            if (isUtf8) {
                if ((axml[p++].toInt() and 0x80) != 0) p++
                val b2 = axml[p++].toInt() and 0xFF
                val u8Len = if ((b2 and 0x80) != 0) ((b2 and 0x7F) shl 8) or (axml[p++].toInt() and 0xFF) else b2
                strings.add(String(axml, p, u8Len, Charsets.UTF_8))
            } else {
                var u16Len = buf.getShort(p).toInt() and 0xFFFF
                p += 2
                if ((u16Len and 0x8000) != 0) {
                    val low = buf.getShort(p).toInt() and 0xFFFF
                    p += 2
                    u16Len = ((u16Len and 0x7FFF) shl 16) or low
                }
                strings.add(String(axml, p, u16Len * 2, Charsets.UTF_16LE))
            }
        }

        val out = ByteArrayOutputStream(axml.size)
        val headerAndPoolEnd = 8 + spSz
        out.write(axml, 0, headerAndPoolEnd)

        var pos = headerAndPoolEnd
        var skipDepth = 0
        while (pos + 8 <= axml.size) {
            val cType = buf.getShort(pos).toInt() and 0xFFFF
            val cSz = buf.getInt(pos + 4)
            if (cSz < 8 || pos + cSz > axml.size) return axml

            if (cType == 0x0102) { // START_TAG
                if (skipDepth > 0) {
                    skipDepth++
                    pos += cSz
                    continue
                }
                val nameIdx = buf.getInt(pos + 20)
                val tagName = strings.getOrNull(nameIdx)
                if (tagName == "permission") {
                    val attrCnt = buf.getShort(pos + 28).toInt() and 0xFFFF
                    var permName: String? = null
                    for (a in 0 until attrCnt) {
                        val aOff = pos + 36 + a * 20
                        if (aOff + 20 > pos + cSz) break
                        val aNameIdx = buf.getInt(aOff + 4)
                        if (strings.getOrNull(aNameIdx) == "name") {
                            val vType = (buf.getInt(aOff + 12) ushr 24) and 0xFF
                            val vData = buf.getInt(aOff + 16)
                            if (vType == 3) {
                                permName = strings.getOrNull(vData)
                            }
                        }
                    }
                    if (permName != null &&
                        !permName.startsWith("com.miui.home.") &&
                        !permName.startsWith("com.android.launcher.")
                    ) {
                        skipDepth = 1
                        pos += cSz
                        continue
                    }
                }
            } else if (cType == 0x0103) { // END_TAG
                if (skipDepth > 0) {
                    skipDepth--
                    pos += cSz
                    continue
                }
            }
            out.write(axml, pos, cSz)
            pos += cSz
        }

        val result = out.toByteArray()
        ByteBuffer.wrap(result).order(ByteOrder.LITTLE_ENDIAN).putInt(4, result.size)
        return result
    }

    internal fun patchElfAddNeeded(elfBytes: ByteArray, libName: String): ByteArray {
        check(elfBytes.size >= 64) { "Invalid ELF: too small" }
        check(
            elfBytes[0] == 0x7F.toByte() &&
                elfBytes[1] == 'E'.code.toByte() &&
                elfBytes[2] == 'L'.code.toByte() &&
                elfBytes[3] == 'F'.code.toByte() &&
                elfBytes[4] == 2.toByte() && // ELFCLASS64
                elfBytes[5] == 1.toByte(), // ELFDATA2LSB
        ) { "Unsupported ELF format (expected ELF64 LE)" }

        val hdr = ByteBuffer.wrap(elfBytes).order(ByteOrder.LITTLE_ENDIAN)
        val ePhOff = hdr.getLong(32)
        val eShOff = hdr.getLong(40)
        val ePhEntSize = hdr.getShort(54).toInt() and 0xFFFF
        val ePhNum = hdr.getShort(56).toInt() and 0xFFFF
        val eShEntSize = hdr.getShort(58).toInt() and 0xFFFF
        val eShNum = hdr.getShort(60).toInt() and 0xFFFF

        val ptLoad = 1
        val ptDynamic = 2
        val ptNote = 4
        val pfR = 4
        val pfW = 2

        data class Phdr(
            val hdrOff: Int,
            val type: Int,
            val flags: Int,
            val offset: Long,
            val vaddr: Long,
            val paddr: Long,
            val filesz: Long,
            val memsz: Long,
            val align: Long,
        )

        val phdrs = ArrayList<Phdr>(ePhNum)
        var maxVaddr = 0L
        var dynPhdr: Phdr? = null
        var notePhdr: Phdr? = null

        for (i in 0 until ePhNum) {
            val off = (ePhOff + i.toLong() * ePhEntSize).toInt()
            val p = Phdr(
                hdrOff = off,
                type = hdr.getInt(off),
                flags = hdr.getInt(off + 4),
                offset = hdr.getLong(off + 8),
                vaddr = hdr.getLong(off + 16),
                paddr = hdr.getLong(off + 24),
                filesz = hdr.getLong(off + 32),
                memsz = hdr.getLong(off + 40),
                align = hdr.getLong(off + 48),
            )
            phdrs.add(p)
            if (p.type == ptLoad) {
                val end = p.vaddr + p.memsz
                if (end > maxVaddr) maxVaddr = end
            } else if (p.type == ptDynamic) {
                dynPhdr = p
            } else if (p.type == ptNote && notePhdr == null) {
                notePhdr = p
            }
        }

        val dyn = checkNotNull(dynPhdr) { "ELF missing PT_DYNAMIC" }

        fun vaddrToOffset(vaddr: Long): Int {
            for (p in phdrs) {
                if (p.type == ptLoad && vaddr >= p.vaddr && vaddr < p.vaddr + p.filesz) {
                    return (p.offset + (vaddr - p.vaddr)).toInt()
                }
            }
            error("ELF vaddr 0x${vaddr.toString(16)} not mapped in any PT_LOAD")
        }

        val dtNull = 0L
        val dtNeeded = 1L
        val dtStrtab = 5L
        val dtStrsz = 10L

        val dynEntries = ArrayList<Pair<Long, Long>>()
        var strtabVaddr = -1L
        var strsz = -1L
        var pos = dyn.offset.toInt()
        val dynEnd = pos + dyn.filesz.toInt()
        while (pos + 16 <= dynEnd) {
            val tag = hdr.getLong(pos)
            val value = hdr.getLong(pos + 8)
            dynEntries.add(tag to value)
            if (tag == dtStrtab) strtabVaddr = value
            if (tag == dtStrsz) strsz = value
            if (tag == dtNull) break
            pos += 16
        }
        check(strtabVaddr >= 0L && strsz > 0L) { "ELF missing DT_STRTAB / DT_STRSZ" }

        val strtabOff = vaddrToOffset(strtabVaddr)
        val oldStrtab = elfBytes.copyOfRange(strtabOff, strtabOff + strsz.toInt())

        // Idempotent check: skip if already injected.
        val neededBytes = libName.toByteArray(Charsets.UTF_8) + 0.toByte()
        for ((tag, value) in dynEntries) {
            if (tag == dtNeeded && value >= 0L && value < oldStrtab.size) {
                val start = value.toInt()
                var end = start
                while (end < oldStrtab.size && oldStrtab[end] != 0.toByte()) end++
                if (String(oldStrtab, start, end - start, Charsets.UTF_8) == libName) {
                    return elfBytes
                }
            }
        }

        val note = checkNotNull(notePhdr) { "ELF missing PT_NOTE slot for PT_LOAD injection" }
        val newStrOffset = oldStrtab.size.toLong()
        val newStrtab = oldStrtab + neededBytes

        fun alignUp(value: Long, align: Long): Long = (value + align - 1L) and (align - 1L).inv()

        val page = PAGE_ALIGN.toLong()
        val newSegOff = alignUp(elfBytes.size.toLong(), page)
        val newSegVaddr = alignUp(maxVaddr, page)
        val newStrtabVaddr = newSegVaddr

        val newDynEntries = ArrayList<Pair<Long, Long>>(dynEntries.size + 1)
        var inserted = false
        for ((tag, value) in dynEntries) {
            when {
                tag == dtStrtab -> newDynEntries.add(dtStrtab to newStrtabVaddr)
                tag == dtStrsz -> newDynEntries.add(dtStrsz to newStrtab.size.toLong())
                tag == dtNull && !inserted -> {
                    newDynEntries.add(dtNeeded to newStrOffset)
                    newDynEntries.add(dtNull to 0L)
                    inserted = true
                }
                else -> newDynEntries.add(tag to value)
            }
        }
        if (!inserted) {
            newDynEntries.add(dtNeeded to newStrOffset)
            newDynEntries.add(dtNull to 0L)
        }

        val strtabPaddedLen = alignUp(newStrtab.size.toLong(), 16L).toInt()
        val newDynOff = newSegOff + strtabPaddedLen
        val newDynVaddr = newSegVaddr + strtabPaddedLen
        val newDynSz = newDynEntries.size.toLong() * 16L
        val newSegSz = strtabPaddedLen.toLong() + newDynSz
        val totalSize = (newSegOff + newSegSz).toInt()

        val out = ByteArray(totalSize)
        System.arraycopy(elfBytes, 0, out, 0, elfBytes.size)
        System.arraycopy(newStrtab, 0, out, newSegOff.toInt(), newStrtab.size)

        val outBuf = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN)
        var writePos = newDynOff.toInt()
        for ((tag, value) in newDynEntries) {
            outBuf.putLong(writePos, tag)
            outBuf.putLong(writePos + 8, value)
            writePos += 16
        }

        // Update PT_DYNAMIC
        outBuf.putInt(dyn.hdrOff, ptDynamic)
        outBuf.putInt(dyn.hdrOff + 4, pfR or pfW)
        outBuf.putLong(dyn.hdrOff + 8, newDynOff)
        outBuf.putLong(dyn.hdrOff + 16, newDynVaddr)
        outBuf.putLong(dyn.hdrOff + 24, newDynVaddr)
        outBuf.putLong(dyn.hdrOff + 32, newDynSz)
        outBuf.putLong(dyn.hdrOff + 40, newDynSz)
        outBuf.putLong(dyn.hdrOff + 48, 8L)

        // Repurpose PT_NOTE into PT_LOAD for the appended segment
        outBuf.putInt(note.hdrOff, ptLoad)
        outBuf.putInt(note.hdrOff + 4, pfR)
        outBuf.putLong(note.hdrOff + 8, newSegOff)
        outBuf.putLong(note.hdrOff + 16, newSegVaddr)
        outBuf.putLong(note.hdrOff + 24, newSegVaddr)
        outBuf.putLong(note.hdrOff + 32, newSegSz)
        outBuf.putLong(note.hdrOff + 40, newSegSz)
        outBuf.putLong(note.hdrOff + 48, page)

        // Update .dynstr and .dynamic section headers if present
        if (eShOff > 0L && eShNum > 0) {
            for (i in 0 until eShNum) {
                val soff = (eShOff + i.toLong() * eShEntSize).toInt()
                if (soff + 40 > out.size) break
                val shType = outBuf.getInt(soff + 4)
                val shAddr = outBuf.getLong(soff + 16)
                if (shType == 3 && shAddr == strtabVaddr) {
                    outBuf.putLong(soff + 16, newStrtabVaddr)
                    outBuf.putLong(soff + 24, newSegOff)
                    outBuf.putLong(soff + 32, newStrtab.size.toLong())
                } else if (shType == 6 && shAddr == dyn.vaddr) {
                    outBuf.putLong(soff + 16, newDynVaddr)
                    outBuf.putLong(soff + 24, newDynOff)
                    outBuf.putLong(soff + 32, newDynSz)
                }
            }
        }
        return out
    }

    private fun injectBootstrapIntoApplication(
        dexFile: DexFile,
        targetApp: ClassDef,
        opcodes: Opcodes,
    ): DexFile {
        val initRef = ImmutableMethodReference(
            ENTRY_DESCRIPTOR,
            ENTRY_INIT_METHOD,
            listOf("Landroid/content/Context;"),
            "V",
        )
        val hasOnCreate = targetApp.methods.any {
            it.name == "onCreate" && it.parameters.isEmpty() && it.returnType == "V"
        }

        val rewriter = DexRewriter(object : RewriterModule() {
            override fun getClassDefRewriter(rewriters: Rewriters): Rewriter<ClassDef> {
                val base = super.getClassDefRewriter(rewriters)
                return Rewriter { classDef ->
                    if (classDef.type != targetApp.type) return@Rewriter base.rewrite(classDef)
                    val rewrittenClass = base.rewrite(classDef)
                    if (hasOnCreate) return@Rewriter rewrittenClass

                    val superOnCreate = ImmutableMethodReference(
                        rewrittenClass.superclass ?: "Landroid/app/Application;",
                        "onCreate",
                        emptyList(),
                        "V",
                    )
                    val impl = MutableMethodImplementation(1)
                    impl.addInstruction(BuilderInstruction35c(Opcode.INVOKE_SUPER, 1, 0, 0, 0, 0, 0, superOnCreate))
                    impl.addInstruction(BuilderInstruction35c(Opcode.INVOKE_STATIC, 1, 0, 0, 0, 0, 0, initRef))
                    impl.addInstruction(BuilderInstruction10x(Opcode.RETURN_VOID))
                    val synthOnCreate = ImmutableMethod(
                        rewrittenClass.type,
                        "onCreate",
                        emptyList(),
                        "V",
                        AccessFlags.PUBLIC.value,
                        null,
                        null,
                        impl,
                    )
                    object : ClassDef by rewrittenClass {
                        override fun getMethods(): Iterable<Method> =
                            rewrittenClass.methods.toList() + synthOnCreate
                    }
                }
            }

            override fun getMethodRewriter(rewriters: Rewriters): Rewriter<Method> {
                val base = super.getMethodRewriter(rewriters)
                return Rewriter { method ->
                    if (!hasOnCreate ||
                        method.definingClass != targetApp.type ||
                        method.name != "onCreate" ||
                        method.parameters.isNotEmpty()
                    ) {
                        return@Rewriter base.rewrite(method)
                    }
                    val existingImpl = method.implementation ?: return@Rewriter base.rewrite(method)
                    val mutable = MutableMethodImplementation(existingImpl)
                    val p0Reg = (existingImpl.registerCount - 1).coerceAtLeast(0)
                    val invokeInit = if (p0Reg <= 15) {
                        BuilderInstruction35c(Opcode.INVOKE_STATIC, 1, p0Reg, 0, 0, 0, 0, initRef)
                    } else {
                        BuilderInstruction3rc(Opcode.INVOKE_STATIC_RANGE, p0Reg, 1, initRef)
                    }
                    mutable.addInstruction(0, invokeInit)
                    val rewrittenMethod = base.rewrite(method)
                    object : Method by rewrittenMethod {
                        override fun getImplementation(): MethodImplementation = mutable
                    }
                }
            }
        })
        return rewriter.dexFileRewriter.rewrite(dexFile)
    }

    private class CountingOutputStream(out: OutputStream) : FilterOutputStream(out) {
        var bytesWritten: Long = 0L
            private set

        override fun write(b: Int) {
            out.write(b)
            bytesWritten++
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            out.write(b, off, len)
            bytesWritten += len
        }
    }

    private fun writeZipEntry(
        zos: ZipOutputStream,
        countingOut: CountingOutputStream,
        name: String,
        data: ByteArray,
        stored: Boolean,
        alignment: Int,
    ) {
        val entry = ZipEntry(name)
        if (stored) {
            entry.method = ZipEntry.STORED
            entry.size = data.size.toLong()
            entry.compressedSize = data.size.toLong()
            entry.crc = CRC32().apply { update(data) }.value
            zos.flush()
            val currentOffset = countingOut.bytesWritten
            val nameBytesLen = name.toByteArray(Charsets.UTF_8).size
            val headerEnd = currentOffset + 30L + nameBytesLen
            val rem = ((headerEnd % alignment) + alignment) % alignment
            if (rem != 0L) {
                val pad = (alignment - rem).toInt()
                entry.extra = ByteArray(pad)
            }
        } else {
            entry.method = ZipEntry.DEFLATED
        }
        zos.putNextEntry(entry)
        zos.write(data)
        zos.closeEntry()
    }

    private fun signApk(
        unsignedApk: File,
        signedApk: File,
        privateKey: PrivateKey,
        cert: X509Certificate,
    ) {
        val signerConfig = ApkSigner.SignerConfig.Builder(KEY_ALIAS, privateKey, listOf(cert)).build()
        runCatching {
            ApkSigner.Builder(listOf(signerConfig))
                .setInputApk(unsignedApk)
                .setOutputApk(signedApk)
                .setV1SigningEnabled(false)
                .setV2SigningEnabled(true)
                .setV3SigningEnabled(true)
                .setMinSdkVersion(35)
                .build()
                .sign()
        }.recoverCatching {
            ApkSigner.Builder(listOf(signerConfig))
                .setInputApk(unsignedApk)
                .setOutputApk(signedApk)
                .setV1SigningEnabled(false)
                .setV2SigningEnabled(true)
                .setV3SigningEnabled(true)
                .setMinSdkVersion(35)
                .build()
                .sign()
        }.getOrElse { err ->
            val root = generateSequence(err) { it.cause }.last()
            throw IllegalStateException("${err.message} (${root.javaClass.simpleName}: ${root.message})", err)
        }
    }

    private fun installPatchedApk(signedApk: File, signedSplits: List<File>) {
        if (signedSplits.isEmpty()) {
            runRoot("pm install -r -d ${shellQuote(signedApk.absolutePath)}")
            return
        }
        val createOut = runRoot("pm install-create -r -d").trim()
        val sessionId = Regex("\\[(\\d+)\\]").find(createOut)?.groupValues?.get(1)
            ?: error("Could not create pm install session: $createOut")
        runCatching {
            runRoot("pm install-write -S ${signedApk.length()} $sessionId base.apk ${shellQuote(signedApk.absolutePath)}")
            signedSplits.forEachIndexed { index, split ->
                if (split.isFile) {
                    runRoot("pm install-write -S ${split.length()} $sessionId split_$index.apk ${shellQuote(split.absolutePath)}")
                }
            }
            runRoot("pm install-commit $sessionId")
        }.onFailure {
            runCatching { runRoot("pm install-abandon $sessionId") }
        }.getOrThrow()
    }

    private fun runRoot(command: String): String {
        val process = ProcessBuilder("su", "-M", "-c", command).redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().use { it.readText() }
        val exitCode = process.waitFor()
        check(exitCode == 0) { "Root command failed ($exitCode): $command\n$output" }
        return output
    }

    private fun shellQuote(value: String): String = "'${value.replace("'", "'\\''")}'"

    private fun loadOrCreateSigningIdentity(context: Context): Pair<PrivateKey, X509Certificate> {
        val ksFile = File(context.filesDir, KEYSTORE_NAME)
        val ks = KeyStore.getInstance("PKCS12")
        if (ksFile.isFile) {
            ksFile.inputStream().use { ks.load(it, KEYSTORE_PASS) }
            val key = ks.getKey(KEY_ALIAS, KEYSTORE_PASS) as? PrivateKey
            val cert = ks.getCertificate(KEY_ALIAS) as? X509Certificate
            if (key != null && cert != null) return key to cert
        }
        val kpg = KeyPairGenerator.getInstance("RSA").apply { initialize(2048, SecureRandom()) }
        val pair = kpg.generateKeyPair()
        val cert = generateSelfSignedX509(pair.public.encoded, pair.private)
        ks.load(null, KEYSTORE_PASS)
        ks.setKeyEntry(KEY_ALIAS, pair.private, KEYSTORE_PASS, arrayOf(cert))
        ksFile.outputStream().use { ks.store(it, KEYSTORE_PASS) }
        return pair.private to cert
    }

    private fun generateSelfSignedX509(spkiDer: ByteArray, privateKey: PrivateKey): X509Certificate {
        val now = System.currentTimeMillis()
        val notBefore = Date(now - 86_400_000L)
        val notAfter = Date(now + 3650L * 86_400_000L)
        val sha256WithRsaAlg = derSequence(
            derOid(intArrayOf(1, 2, 840, 113549, 1, 1, 11)), // sha256WithRSAEncryption
            byteArrayOf(0x05, 0x00), // NULL
        )
        val cnAttr = derSet(
            derSequence(
                derOid(intArrayOf(2, 5, 4, 3)), // CN
                derUtf8String("HyperChanger Solidifier"),
            ),
        )
        val dn = derSequence(cnAttr)
        val validity = derSequence(derUtcTime(notBefore), derUtcTime(notAfter))
        val serial = derInteger(BigInteger(64, SecureRandom()).abs())
        val version = derTagged(0, derInteger(BigInteger.valueOf(2))) // v3

        val tbs = derSequence(
            version,
            serial,
            sha256WithRsaAlg,
            dn,
            validity,
            dn,
            spkiDer,
        )
        val sig = Signature.getInstance("SHA256withRSA").run {
            initSign(privateKey)
            update(tbs)
            sign()
        }
        val certDer = derSequence(tbs, sha256WithRsaAlg, derBitString(sig))
        return CertificateFactory.getInstance("X.509")
            .generateCertificate(ByteArrayInputStream(certDer)) as X509Certificate
    }

    private fun derTag(tag: Int, content: ByteArray): ByteArray {
        val lenBytes = encodeDerLength(content.size)
        return ByteBuffer.allocate(1 + lenBytes.size + content.size)
            .order(ByteOrder.BIG_ENDIAN)
            .put(tag.toByte())
            .put(lenBytes)
            .put(content)
            .array()
    }

    private fun derSequence(vararg items: ByteArray): ByteArray = derTag(0x30, concat(*items))
    private fun derSet(vararg items: ByteArray): ByteArray = derTag(0x31, concat(*items))
    private fun derTagged(tagNum: Int, inner: ByteArray): ByteArray = derTag(0xA0 or tagNum, inner)
    private fun derInteger(value: BigInteger): ByteArray = derTag(0x02, value.toByteArray())
    private fun derUtf8String(value: String): ByteArray = derTag(0x0C, value.toByteArray(Charsets.UTF_8))
    private fun derBitString(bytes: ByteArray): ByteArray = derTag(0x03, byteArrayOf(0x00) + bytes)

    private fun derUtcTime(date: Date): ByteArray {
        val fmt = SimpleDateFormat("yyMMddHHmmss'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
        return derTag(0x17, fmt.format(date).toByteArray(Charsets.US_ASCII))
    }

    private fun derOid(arcs: IntArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(arcs[0] * 40 + arcs[1])
        for (i in 2 until arcs.size) {
            var v = arcs[i]
            val stack = ArrayList<Int>()
            stack.add(v and 0x7F)
            v = v ushr 7
            while (v > 0) {
                stack.add((v and 0x7F) or 0x80)
                v = v ushr 7
            }
            for (j in stack.indices.reversed()) out.write(stack[j])
        }
        return derTag(0x06, out.toByteArray())
    }

    private fun encodeDerLength(len: Int): ByteArray {
        if (len < 128) return byteArrayOf(len.toByte())
        val bytes = mutableListOf<Byte>()
        var v = len
        while (v > 0) {
            bytes.add(0, (v and 0xFF).toByte())
            v = v ushr 8
        }
        return byteArrayOf((0x80 or bytes.size).toByte()) + bytes.toByteArray()
    }

    private fun concat(vararg arrays: ByteArray): ByteArray {
        val total = arrays.sumOf { it.size }
        val out = ByteArray(total)
        var pos = 0
        for (arr in arrays) {
            System.arraycopy(arr, 0, out, pos, arr.size)
            pos += arr.size
        }
        return out
    }
}
