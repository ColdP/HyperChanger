// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.os4.systemuihook

import java.io.File
import java.net.URLDecoder
import java.util.zip.ZipFile
import javax.xml.parsers.SAXParserFactory
import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.helpers.DefaultHandler

/** Only declarative data is read. No scripts, external XML resources or archive paths on disk. */
internal class TendiesArchive(file: File) : java.io.Closeable {
    private val zip = ZipFile(file)
    data class Variant(val name: String, val documents: List<String>, val images: List<String>)
    private val image = Regex("(?i).+\\.(png|jpe?g|webp|heic|heif|avif)")

    fun variants(): List<Variant> {
        require(zip.size() in 1..4096)
        val files = zip.entries().asSequence().filterNot { it.isDirectory }.map { it.name }
            .filterNot { it.contains("__MACOSX/") || it.substringAfterLast('/').startsWith(".") }
            .onEach { require(it.length <= 1024 && !it.startsWith("/") && ".." !in it.split('/') && '\\' !in it) }.toList()
        val roots = files.filter { it.endsWith("/Wallpaper.plist", true) }
            .map { it.substringBeforeLast('/') + "/" }.ifEmpty { listOf("") }
        require(roots.size in 1..24)
        return roots.map { root ->
            val members = files.filter { it.startsWith(root) }
            val docs = members.filter { it.endsWith("/main.caml", true) || it == "main.caml" }
            val images = members.filter { image.matches(it) }
            require(images.isNotEmpty() && docs.size <= 16)
            val name = root.dropLast(1).substringAfterLast('/').removeSuffix(".wallpaper")
                .substringAfter('.').substringBefore('-').replace('_', ' ').take(64)
            Variant(name, docs, images)
        }
    }

    fun bytes(path: String, maxBytes: Int = 24 * 1024 * 1024): ByteArray {
        val item = requireNotNull(zip.getEntry(path))
        require(item.size in 1..maxBytes.toLong())
        return zip.getInputStream(item).use { stream ->
            val data = ByteArray(item.size.toInt())
            java.io.DataInputStream(stream).readFully(data)
            require(stream.read() == -1)
            data
        }
    }

    fun parse(path: String): CamlNode {
        val text = bytes(path, 16 * 1024 * 1024).toString(Charsets.UTF_8)
        require("<!DOCTYPE" !in text && "<!ENTITY" !in text)
        val stack = mutableListOf(CamlNode("document", emptyMap()))
        var count = 0
        SAXParserFactory.newInstance().newSAXParser().parse(InputSource(text.reader()), object : DefaultHandler() {
            override fun startElement(uri: String?, local: String?, qName: String, attrs: Attributes) {
                require(++count <= 250000 && stack.size < 128 && attrs.length <= 100)
                val node = CamlNode(qName.substringAfter(':'), (0 until attrs.length).associate {
                    attrs.getQName(it) to attrs.getValue(it)
                })
                stack.last().children.add(node)
                stack.add(node)
            }
            override fun endElement(uri: String?, local: String?, qName: String?) { stack.removeAt(stack.lastIndex) }
        })
        return stack.single().children.single().children.first { it.tag.endsWith("Layer") }
    }

    fun asset(document: String, src: String): String {
        val relative = URLDecoder.decode(src.replace("+", "%2B"), "UTF-8").removePrefix("./")
        require(!relative.startsWith('/') && ".." !in relative.split('/') && image.matches(relative))
        return document.substringBeforeLast('/', "").let { if (it.isEmpty()) relative else "$it/$relative" }
    }

    override fun close() = zip.close()
}

internal class CamlNode(val tag: String, val attributes: Map<String, String>) {
    val children = mutableListOf<CamlNode>()
    operator fun get(key: String) = attributes[key].orEmpty()
    fun child(name: String) = children.firstOrNull { it.tag == name }
    fun number(key: String, default: Float = 0f) = this[key].toFloatOrNull()?.takeIf { it.isFinite() } ?: default
    fun stateValues(dark: Boolean): List<Map<Pair<String, String>, String>> {
        val states = child("states")?.children.orEmpty().filter { it.tag == "LKState" }
        val groups = listOf(setOf("sleep", "aod"), setOf("lock", "locked"), setOf("home", "unlock", "unlocked"))
        return groups.map { names ->
            val chosen = states.filter { it["name"].substringBefore(' ').lowercase() in names }
                .maxByOrNull {
                    val name = it["name"].lowercase()
                    (if ("portraitup" in name) 4 else 0) + (if (name.endsWith(if (dark) "dark" else "light")) 2 else 0)
                }
            chosen?.child("elements")?.children.orEmpty().filter { it.tag == "LKStateSetValue" }
                .associate { (it["targetId"] to it["keyPath"]) to it.child("value")?.get("value").orEmpty() }
        }
    }
}
