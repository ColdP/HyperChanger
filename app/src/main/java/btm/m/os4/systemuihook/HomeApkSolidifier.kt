// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.os4.systemuihook

import android.content.Context
import android.content.pm.PackageManager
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
import java.util.TimeZone
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

internal object HomeApkSolidifier {
    private const val HOME_PACKAGE = "com.miui.home"
    private const val ENTRY_DESCRIPTOR = "Lbtm/m/os4/hyperpatch/HomeSolidifierEntry;"
    private const val ENTRY_INIT_METHOD = "init"
    private const val ENTRY_INIT_DESC = "(Landroid/content/Context;)V"
    private const val KEYSTORE_NAME = "home_solidifier.p12"
    private const val KEY_ALIAS = "hc_solidifier"
    private val KEYSTORE_PASS = "hyperchanger".toCharArray()
    private const val PAGE_ALIGN = 16384
    internal const val SOLIDIFIED_MARKER_ASSET = "assets/hc_home/solidified"

    fun isHomeSolidified(context: Context): Boolean = runCatching {
        val info = context.packageManager.getApplicationInfo(
            HOME_PACKAGE,
            PackageManager.ApplicationInfoFlags.of(0),
        )
        isHomeSolidified(info.sourceDir)
    }.getOrDefault(false)

    fun isHomeSolidified(sourceApkPath: String?): Boolean {
        if (sourceApkPath.isNullOrBlank()) return false
        return runCatching {
            ZipFile(sourceApkPath).use { zip ->
                zip.getEntry(SOLIDIFIED_MARKER_ASSET) != null ||
                    zip.getEntry("lib/arm64-v8a/libhyperchanger_folder.so") != null
            }
        }.getOrDefault(false)
    }

    data class Result(
        val success: Boolean,
        val message: String,
    )

    fun solidifyAndInstall(context: Context, onProgress: (String) -> Unit = {}): Result = runCatching {
        val pm = context.packageManager
        val homeInfo = pm.getApplicationInfo(HOME_PACKAGE, PackageManager.ApplicationInfoFlags.of(0))
        val sourceApk = File(homeInfo.sourceDir)
        check(sourceApk.isFile) { "Cannot read $HOME_PACKAGE base APK: ${homeInfo.sourceDir}" }

        val appClassName = homeInfo.className?.takeIf { it.isNotBlank() }
            ?: "com.miui.home.launcher.Application"
        val appDescriptor = "L${appClassName.replace('.', '/')};"

        val workDir = File(context.cacheDir, "home_solidifier").apply {
            deleteRecursively()
            mkdirs()
        }

        onProgress("正在读取配置与原生库...")
        val bakedAssets = buildBakedAssets(context)
        val nativeLibs = loadRequiredNativeLibs(context)

        onProgress("正在提取引导类...")
        val entryClassDef = extractEntryClassDef(context)

        onProgress("正在修补桌面 DEX...")
        val unsignedApk = File(workDir, "unsigned.apk")
        val signedApk = File(workDir, "signed.apk")
        patchApk(
            sourceApk = sourceApk,
            outputApk = unsignedApk,
            workDir = workDir,
            appDescriptor = appDescriptor,
            entryClassDef = entryClassDef,
            nativeLibs = nativeLibs,
            bakedAssets = bakedAssets,
        )

        onProgress("正在签名 APK...")
        val (privateKey, cert) = loadOrCreateSigningIdentity(context)
        val signerConfig = ApkSigner.SignerConfig.Builder(KEY_ALIAS, privateKey, listOf(cert)).build()
        ApkSigner.Builder(listOf(signerConfig))
            .setInputApk(unsignedApk)
            .setOutputApk(signedApk)
            .setV1SigningEnabled(true)
            .setV2SigningEnabled(true)
            .setV3SigningEnabled(true)
            .setMinSdkVersion(35)
            .build()
            .sign()

        onProgress("正在通过 Root 安装覆盖桌面...")
        installPatchedApk(signedApk, homeInfo.splitSourceDirs)

        // Also sync live config files into /data/user/0/com.miui.home/files/
        val prefs = context.getSharedPreferences(REMOTE_PREFERENCE_GROUP, Context.MODE_PRIVATE)
        stageHomeRecentsNativeConfig(context, readHomeRecentsSettings(prefs))
        runRoot("am force-stop $HOME_PACKAGE")

        workDir.deleteRecursively()
        Result(
            success = true,
            message = "桌面固化并安装成功！之后即使卸载 HyperChanger，桌面仍会保留已固化的全部功能（配置文件位于 /data/user/0/com.miui.home/files/）。",
        )
    }.getOrElse { error ->
        Result(
            success = false,
            message = error.message ?: error.javaClass.simpleName,
        )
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
        val folderBackground = readHomeFolderBackground(local)
        val folderViewport = readHomeFolderViewport(local)
        val launchAnim = readHomeLaunchAnimationSettings(local)
        val widgets = readWidgetSettings(local)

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
                folderBackground.enabled,
                folderBackground.radius,
                folderBackground.scale,
                folderBackground.fullscreenBlur,
                folderViewport,
            )
        }

        val assets = linkedMapOf<String, ByteArray>()
        assets[SOLIDIFIED_MARKER_ASSET] = "1".toByteArray()
        assets["assets/hc_home/hyperpatch.bin"] = blob
        assets["assets/hc_home/hyperchanger-safety"] = moduleSafetyNativeFlags(local).toString().toByteArray()

        val revealEnabled = desktopAllowed && nativeDock.enabled && nativeDock.glass &&
            local.getBoolean(KEY_DOCK_ENTRY_ANIMATION, true)
        if (revealEnabled) {
            assets["assets/hc_home/hyperdock-reveal-duration"] = "1".toByteArray()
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
        return assets
    }

    private fun loadRequiredNativeLibs(context: Context): Map<String, ByteArray> {
        val needed = listOf("libhyperchanger_folder.so", "libshadowhook.so")
        val found = linkedMapOf<String, ByteArray>()
        val nativeDir = File(context.applicationInfo.nativeLibraryDir)
        for (libName in needed) {
            val direct = File(nativeDir, libName)
            if (direct.isFile) {
                found["lib/arm64-v8a/$libName"] = direct.readBytes()
            }
        }
        if (found.size < needed.size) {
            val candidateApks = buildList {
                add(context.applicationInfo.sourceDir)
                context.applicationInfo.splitSourceDirs?.let(::addAll)
            }.distinct()
            for (apkPath in candidateApks) {
                ZipFile(apkPath).use { zip ->
                    for (libName in needed) {
                        val entryPath = "lib/arm64-v8a/$libName"
                        if (found.containsKey(entryPath)) continue
                        val entry = zip.getEntry(entryPath) ?: continue
                        found[entryPath] = zip.getInputStream(entry).use { it.readBytes() }
                    }
                }
            }
        }
        for (libName in needed) {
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

    private fun patchApk(
        sourceApk: File,
        outputApk: File,
        workDir: File,
        appDescriptor: String,
        entryClassDef: ClassDef,
        nativeLibs: Map<String, ByteArray>,
        bakedAssets: Map<String, ByteArray>,
    ) {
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

            check(patchedDexBytes != null) {
                "Application class $appDescriptor not found in $HOME_PACKAGE DEX files"
            }

            val entryDexName = "classes${maxDexIndex + 1}.dex"
            val entryDexFile = File(workDir, entryDexName)
            DexPool.writeTo(
                FileDataStore(entryDexFile),
                ImmutableDexFile(opcodes, listOf(entryClassDef)),
            )
            val entryDexBytes = entryDexFile.readBytes()

            ZipOutputStream(FileOutputStream(outputApk)).use { zos ->
                var currentOffset = 0L
                val writtenNames = hashSetOf<String>()

                for (entry in srcZip.entries().asSequence()) {
                    val name = entry.name
                    if (name.startsWith("META-INF/")) continue
                    if (nativeLibs.containsKey(name) || bakedAssets.containsKey(name) || name == entryDexName) {
                        continue
                    }
                    val bytes = if (name == patchedDexName) {
                        patchedDexBytes
                    } else {
                        srcZip.getInputStream(entry).use { it.readBytes() }
                    }
                    val storeUncompressed = entry.method == ZipEntry.STORED ||
                        name == "resources.arsc" ||
                        name.endsWith(".so")
                    val align = if (name.endsWith(".so")) PAGE_ALIGN else 4
                    currentOffset = writeZipEntry(
                        zos = zos,
                        currentOffset = currentOffset,
                        name = name,
                        data = bytes,
                        stored = storeUncompressed,
                        alignment = align,
                    )
                    writtenNames.add(name)
                }

                if (writtenNames.add(entryDexName)) {
                    currentOffset = writeZipEntry(
                        zos = zos,
                        currentOffset = currentOffset,
                        name = entryDexName,
                        data = entryDexBytes,
                        stored = false,
                        alignment = 4,
                    )
                }
                for ((name, bytes) in nativeLibs) {
                    if (writtenNames.add(name)) {
                        currentOffset = writeZipEntry(
                            zos = zos,
                            currentOffset = currentOffset,
                            name = name,
                            data = bytes,
                            stored = true,
                            alignment = PAGE_ALIGN,
                        )
                    }
                }
                for ((name, bytes) in bakedAssets) {
                    if (writtenNames.add(name)) {
                        currentOffset = writeZipEntry(
                            zos = zos,
                            currentOffset = currentOffset,
                            name = name,
                            data = bytes,
                            stored = false,
                            alignment = 4,
                        )
                    }
                }
            }
        }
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

    private fun writeZipEntry(
        zos: ZipOutputStream,
        currentOffset: Long,
        name: String,
        data: ByteArray,
        stored: Boolean,
        alignment: Int,
    ): Long {
        val entry = ZipEntry(name)
        if (stored) {
            entry.method = ZipEntry.STORED
            entry.size = data.size.toLong()
            entry.compressedSize = data.size.toLong()
            entry.crc = CRC32().apply { update(data) }.value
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
        return if (stored) {
            val extraLen = entry.extra?.size ?: 0
            currentOffset + 30L + name.toByteArray(Charsets.UTF_8).size + extraLen + data.size
        } else {
            currentOffset + 30L + name.toByteArray(Charsets.UTF_8).size + entry.compressedSize.coerceAtLeast(0L)
        }
    }

    private fun installPatchedApk(signedApk: File, splitPaths: Array<String>?) {
        if (splitPaths.isNullOrEmpty()) {
            runRoot("pm install -r -d ${shellQuote(signedApk.absolutePath)}")
            return
        }
        val createOut = runRoot("pm install-create -r -d").trim()
        val sessionId = Regex("\\[(\\d+)\\]").find(createOut)?.groupValues?.get(1)
            ?: error("Could not create pm install session: $createOut")
        runCatching {
            runRoot("pm install-write -S ${signedApk.length()} $sessionId base.apk ${shellQuote(signedApk.absolutePath)}")
            splitPaths.forEachIndexed { index, path ->
                val split = File(path)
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
