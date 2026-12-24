// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.os4.systemuihook

import android.content.Context
import dalvik.system.PathClassLoader
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.concurrent.CancellationException
import java.util.zip.ZipFile

internal class OptionalRuntime private constructor(
    private val archive: String,
    val bytes: Long,
    private val digest: String,
    private val libraries: Map<String, String>,
) {
    private fun target(root: File) = File(root, archive.removeSuffix(".zip"))

    private fun hash(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(65536)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                md.update(buffer, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    private fun valid(dir: File) = dir.list()?.toSet() == libraries.keys && libraries.all { (name, expected) ->
        val lib = File(dir, name)
        lib.isFile && !Files.isSymbolicLink(lib.toPath()) && hash(lib) == expected
    }

    @Synchronized fun ready(root: File) = valid(target(root))

    @Synchronized fun remove(root: File): Boolean = !target(root).exists() || target(root).deleteRecursively()

    @Synchronized fun install(
        root: File,
        cancelled: () -> Boolean = { false },
        connection: (HttpURLConnection) -> Unit = {},
        progress: (Long) -> Unit = {},
    ) {
        if (ready(root)) return
        check(root.mkdirs() || root.isDirectory)
        val part = File(root, "$archive.part")
        val stage = File(root, "$archive.tmp")
        val http = URL("https://coldp.github.io/hyperchanger-updateinfo/runtime/$archive").openConnection() as HttpURLConnection
        try {
            connection(http)
            http.connectTimeout = 15000
            http.readTimeout = 30000
            if (cancelled()) throw CancellationException()
            check(http.responseCode == 200 && http.contentLengthLong in listOf(-1L, bytes))
            http.inputStream.use { input ->
                part.outputStream().use { output ->
                    val buf = ByteArray(65536)
                    var count = 0L
                    while (true) {
                        if (cancelled()) throw CancellationException()
                        val n = input.read(buf)
                        if (n < 0) break
                        count += n
                        check(count <= bytes)
                        output.write(buf, 0, n)
                        progress(count)
                    }
                    check(count == bytes)
                }
            }
            check(hash(part) == digest)
            stage.deleteRecursively()
            check(stage.mkdir())
            ZipFile(part).use { zip ->
                check(zip.size() == libraries.size)
                for (name in libraries.keys) {
                    val entry = requireNotNull(zip.getEntry(name))
                    val lib = File(stage, name)
                    zip.getInputStream(entry).use { input -> lib.outputStream().use { input.copyTo(it) } }
                    check(lib.setReadOnly())
                }
            }
            check(valid(stage))
            if (cancelled()) throw CancellationException()
            check(remove(root))
            Files.move(stage.toPath(), target(root).toPath(), StandardCopyOption.ATOMIC_MOVE)
        } finally {
            http.disconnect()
            part.delete()
            stage.deleteRecursively()
        }
    }

    // Only the signed APK supplies bytecode. Route the JNI wrappers through a
    // loader with its own native search path so their loadLibrary calls work.
    private var instance: Any? = null
    @Synchronized fun bridge(context: Context, root: File): Any {
        instance?.let { return it }
        check(ready(root))
        val prefix = if (this === ocr) "com.googlecode." else "com.radzivon.bartoshyk.avif."
        val name = "btm.m.os4.systemuihook." + if (this === ocr) "OcrBridge" else "HeifBridge"
        val loader = object : PathClassLoader(context.applicationInfo.sourceDir, target(root).absolutePath, context.classLoader) {
            @Synchronized override fun loadClass(type: String, resolve: Boolean): Class<*> {
                if (type == name || type.startsWith(prefix)) return findLoadedClass(type) ?: findClass(type)
                return super.loadClass(type, resolve)
            }
        }
        return loader.loadClass(name).getConstructor().newInstance().also { instance = it }
    }

    companion object {
        val ocr = OptionalRuntime(
            "tesseract4android-4.9.0-android-arm64-v8a.zip", 3160951L,
            "de6160f8e9949c3f4b8e2e141fdf9fb5752ede5c29bd740aab39c97ac7b74a5a",
            mapOf(
                "libjpeg.so" to "0e751fcd26f2a60e8b87c2da274473c6c2a26352e5a9071033f1f88a93b39308",
                "libleptonica.so" to "00436d8562bc833a22111a1451cf46147f05aecf8a257751e127689a1ee6e3c4",
                "libpngx.so" to "e70d48e405b56f1df06921c4ebbee0612140a8f2c7b0a2641fbbf6fea53eda4c",
                "libtesseract.so" to "bce8dcca1544d9f8708ac126c1e920bfa92481509672d8472470e8c2eebcd43c",
            ),
        )
        val heif = OptionalRuntime(
            "avif-coder-2.2.0-android-arm64-v8a.zip", 5297497L,
            "66127cff33a26e2673bcd23ee9a59a249db8c20d525e8c42e58d560599d1e685",
            mapOf(
                "libaom.so" to "6cf0e2492a4ea6292ba88188110e84ead7545566d2e14493779a5bb6bffb939d",
                "libcoder.so" to "96b97b44033769ddc046a218669a83b9b4aec27acbbf464da31a691d70c9eda4",
                "libdav1d.so" to "7abc95779b573fbd67011454aabe6e601f360cbdf0445cf6246f43912bb28ba5",
                "libde265.so" to "48f02fc1f19fa3a7958182f566ec28e8976a529e0487b26f110da9ca4c373262",
                "libheif.so" to "ddb1d52cab359d441e0510ca5c80d98cec9aab19865f5f8d78bdd52e462179b2",
                "libx265.so" to "f822137264441373795c1ec518b30bf98997506d8a965f4928583480cb7e77d3",
            ),
        )
    }
}
