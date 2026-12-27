// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.os4.systemuihook

import dalvik.system.DexFile
import java.lang.reflect.Modifier

/**
 * Tablet / channel-build diagnostic for the toolbox sidebar.
 *
 * The phone V14_2_1 obfuscation mapping in [SidebarTargets] only proves the phone build.
 * Tablets may report the same SecurityCenter versionName/versionCode while shipping a
 * different gamebooster/dock component (different obfuscated class, field and method names),
 * which makes [SidebarTargets.resolve] fail and aborts sidebar installation.
 *
 * On such a failure we enumerate the loaded dex and dump the exact signatures of the
 * TurboLayout / Dock / Apps / Window types so a tablet mapping can be added without the APK.
 * Read-only reflection, runs on a daemon thread, every call guarded; never touches UI.
 */
internal object SidebarDiagnostics {
    private const val TAG = "SidebarDiag"
    private const val MAX_METHODS_PER_CLASS = 140
    private const val MAX_CLASSES_DUMP = 28
    private const val CHUNK = 3400

    fun dumpAsync(loader: ClassLoader, stage: String = "", log: (String) -> Unit) {
        Thread({
            runCatching { dump(loader, log, stage) }
                .onFailure { emit(log, "diag fatal: ${it.javaClass.simpleName}: ${it.message}") }
        }, "hc-sidebar-diag").apply { isDaemon = true }.start()
    }

    private fun dump(loader: ClassLoader, log: (String) -> Unit, stage: String) {
        emit(log, "==== $TAG begin stage=$stage ====")
        val turbo = runCatching {
            loader.loadClass("com.miui.gamebooster.windowmanager.newbox.TurboLayout")
        }.getOrNull()
        emit(log, "TurboLayout class=${turbo?.name ?: "NOT FOUND"}")

        val interesting = enumerateClasses(loader, log)

        val anchors = linkedSetOf<String>()
        turbo?.name?.let { anchors.add(it) }
        runCatching { turbo?.getDeclaredMethod("getDockLayout")?.returnType?.name }.getOrNull()
            ?.let { anchors.add(it) }
        runCatching { turbo?.getDeclaredMethod("getAppsLayout")?.returnType?.name }.getOrNull()
            ?.let { anchors.add(it) }
        runCatching { turbo?.getDeclaredMethod("getDockWindowType")?.returnType?.name }.getOrNull()
            ?.let { anchors.add(it) }
        interesting.filter { n ->
            val l = n.lowercase()
            l.contains("docklayout") || l.contains("appslayout") || l.contains("dockwindow") ||
                l.contains("turbolayout") || l.contains("sidebar.") || l.contains("toolbox")
        }.forEach { anchors.add(it) }

        var dumped = 0
        for (name in anchors) {
            if (dumped >= MAX_CLASSES_DUMP) {
                emit(log, "...dump class cap $MAX_CLASSES_DUMP reached; remaining anchors=${anchors.size - dumped}")
                break
            }
            val c = runCatching { loader.loadClass(name) }.getOrNull() ?: continue
            dumpClass(c, log)
            dumped++
        }
        emit(log, "==== $TAG end ====")
    }

    private fun enumerateClasses(loader: ClassLoader, log: (String) -> Unit): List<String> {
        val out = ArrayList<String>()
        runCatching {
            val pathListField = Class.forName("dalvik.system.BaseDexClassLoader")
                .getDeclaredField("pathList").apply { isAccessible = true }
            val pathList = pathListField.get(loader) ?: return@runCatching
            val dexElementsField = pathList.javaClass.getDeclaredField("dexElements")
                .apply { isAccessible = true }
            val elements = dexElementsField.get(pathList) as? Array<*> ?: return@runCatching
            for (element in elements) {
                val dexFile = element?.javaClass?.declaredFields
                    ?.firstOrNull { DexFile::class.java.isAssignableFrom(it.type) }
                    ?.apply { isAccessible = true }
                    ?.get(element) as? DexFile ?: continue
                val entries = runCatching { dexFile.entries() }.getOrNull() ?: continue
                while (entries.hasMoreElements()) {
                    val cn = entries.nextElement() ?: continue
                    val lc = cn.lowercase()
                    if (lc.contains("gamebooster/windowmanager/newbox") ||
                        lc.contains("com/miui/dock") ||
                        lc.contains("turbolayout") ||
                        (lc.contains("sidebar") && (lc.contains("dock") || lc.contains("toolbox"))) ||
                        lc.contains("toolboxsidebar")
                    ) {
                        out.add(cn)
                    }
                }
            }
        }.onFailure { emit(log, "dex enum failed: ${it.javaClass.simpleName}: ${it.message}") }
        out.sort()
        emit(log, "interesting classes=${out.size}")
        out.forEach { emit(log, "CLS $it") }
        return out
    }

    private fun dumpClass(c: Class<*>, log: (String) -> Unit) {
        emit(log, "---- CLASS ${c.name} super=${c.superclass?.name ?: "-"}")
        val fields = c.declaredFields
            .filter { !Modifier.isStatic(it.modifiers) }
            .joinToString(",") { "${it.name}:${it.type.simpleName}" }
        if (fields.isNotEmpty()) chunked(log, "  FIELD ", fields)
        val methods = c.declaredMethods
            .filter { m ->
                val n = m.name.lowercase()
                n.contains("glass") || n.contains("background") || n.contains("shadow") ||
                    n.contains("dock") || n.contains("layout") || n.contains("window") ||
                    n.contains("material") || n.contains("apply") || n == "f" || n == "d"
            }
            .sortedBy { it.name }
            .take(MAX_METHODS_PER_CLASS)
            .joinToString(",") { m ->
                "${m.name}(${m.parameterTypes.joinToString(",") { p -> p.simpleName }})->${m.returnType.simpleName}"
            }
        if (methods.isNotEmpty()) chunked(log, "  METHOD ", methods)
    }

    private fun chunked(log: (String) -> Unit, prefix: String, body: String) {
        if (body.length <= CHUNK) {
            emit(log, prefix + body)
            return
        }
        var i = 0
        var part = 1
        while (i < body.length) {
            val end = minOf(i + CHUNK, body.length)
            emit(log, "$prefix#$part " + body.substring(i, end))
            i = end
            part++
        }
    }

    private fun emit(log: (String) -> Unit, msg: String) {
        runCatching { log(msg) }
    }
}
