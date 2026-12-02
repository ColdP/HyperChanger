// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.os4.systemuihook

import android.content.Context
import android.content.SharedPreferences
import android.database.sqlite.SQLiteDatabase
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.graphics.Rect
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.os.Process
import android.provider.OpenableColumns
import io.github.libxposed.service.XposedService
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlin.math.roundToInt

internal const val MI_SMART_CARD_PACKAGE = "com.miui.tsmclient"
internal const val MI_WALLET_PACKAGE = "com.mipay.wallet"
internal const val MI_SMART_CARD_PUBLIC_PROVIDER = "content://com.miui.tsmclient.provider.public"
internal const val MI_SMART_CARD_QUERY_METHOD = "hc_list_cards"
internal const val MI_SMART_CARD_BACKUP = "mi_smart_card.zip"
internal const val MI_SMART_CARD_SHARE_DIR = "mi_smart_card_exports"
internal const val MI_SMART_CARD_ASPECT = 100f / 63f

internal enum class MiSmartCardSlot(val key: String) {
    TRANSIT("transit"), DOOR("door");

    fun title() = when (this) {
        TRANSIT -> tr("smartCardTransit", "公交卡")
        DOOR -> tr("smartCardDoor", "门禁卡")
    }

    fun allLabel() = when (this) {
        TRANSIT -> tr("smartCardAllTransit", "全部公交卡")
        DOOR -> tr("smartCardAllDoor", "全部门禁卡")
    }
}

internal enum class MiSmartCardScaleMode(val code: Int) {
    CROP(0), STRETCH(1), FIT(2);

    fun title() = when (this) {
        CROP -> tr("smartCardScaleCrop", "居中裁切")
        STRETCH -> tr("smartCardScaleStretch", "拉伸铺满")
        FIT -> tr("smartCardScaleFit", "完整适应")
    }

    companion object {
        fun fromCode(code: Int) = entries.firstOrNull { it.code == code } ?: CROP
    }
}

internal data class MiSmartCardDeviceCard(
    val key: String,
    val slot: MiSmartCardSlot,
    val name: String,
    val subName: String = "",
)

internal data class MiSmartCardDisplayConfig(
    val applyToCardLists: Boolean = true,
    val applyToWallet: Boolean = true,
    val hideCardTitle: Boolean = false,
    val hideCardHighlight: Boolean = false,
    val customCornerRadius: Boolean = false,
    val cornerRadiusDp: Int = 20,
    val cardBrightness: Int = 100,
    val cardSaturation: Int = 100,
    val cardAlpha: Int = 100,
    val scaleMode: Int = MiSmartCardScaleMode.CROP.code,
) {
    fun normalized() = copy(
        cornerRadiusDp = cornerRadiusDp.coerceIn(0, 32),
        cardBrightness = cardBrightness.coerceIn(50, 120),
        cardSaturation = cardSaturation.coerceIn(0, 150),
        cardAlpha = cardAlpha.coerceIn(60, 100),
        scaleMode = MiSmartCardScaleMode.fromCode(scaleMode).code,
    )
}

internal data class MiSmartCardPreset(val id: String, val name: String)
internal data class MiSmartCardLibrary(
    val presets: List<MiSmartCardPreset> = emptyList(),
    val active: Map<MiSmartCardSlot, String> = emptyMap(),
    val cardActive: Map<String, String> = emptyMap(),
) {
    fun cardActiveKey(slot: MiSmartCardSlot, cardKey: String) = "${slot.key}:$cardKey"

    fun presetIdFor(slot: MiSmartCardSlot, cardKey: String?): String? {
        if (!cardKey.isNullOrBlank()) {
            cardActive[cardActiveKey(slot, cardKey)]?.let { return it }
        }
        return active[slot]
    }

    fun directPresetIdFor(slot: MiSmartCardSlot, cardKey: String?): String? =
        if (cardKey.isNullOrBlank()) active[slot] else cardActive[cardActiveKey(slot, cardKey)]

    fun allActivePresetIds(): Set<String> = active.values.toSet() + cardActive.values.toSet()
}

internal class MiSmartCardSettings(context: Context) {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences(REMOTE_PREFERENCE_GROUP, Context.MODE_PRIVATE)
    private val libraryPrefs = app.getSharedPreferences("mi_smart_card_library", Context.MODE_PRIVATE)
    private val directory = File(app.filesDir, "mi_smart_card")

    var grid: Boolean
        get() = prefs.getBoolean(KEY_GRID, true)
        set(value) { prefs.edit().putBoolean(KEY_GRID, value).apply() }

    fun displayConfig(): MiSmartCardDisplayConfig = readDisplayConfig(prefs)

    fun saveDisplayConfig(config: MiSmartCardDisplayConfig, service: XposedService?): MiSmartCardDisplayConfig = synchronized(lock) {
        val normalized = config.normalized()
        writeDisplayConfig(prefs, normalized)
        if (service != null) {
            writeDisplayConfig(service.getRemotePreferences(REMOTE_GROUP), normalized)
        }
        normalized
    }

    fun cachedDeviceCards(): List<MiSmartCardDeviceCard> {
        val raw = libraryPrefs.getString(KEY_DEVICE_CARDS, null) ?: return emptyList()
        return runCatching { decodeDeviceCards(raw) }.getOrDefault(emptyList())
    }

    fun refreshDeviceCards(): Pair<List<MiSmartCardDeviceCard>, Boolean> = synchronized(lock) {
        val rootCards = readDeviceCardsViaRoot()
        if (rootCards != null) {
            libraryPrefs.edit().putString(KEY_DEVICE_CARDS, encodeDeviceCards(rootCards)).apply()
            return@synchronized rootCards to true
        }
        val providerJson = runCatching {
            app.contentResolver.call(
                Uri.parse(MI_SMART_CARD_PUBLIC_PROVIDER),
                MI_SMART_CARD_QUERY_METHOD,
                null,
                null,
            )?.getString("cards_json")
        }.getOrNull()
        if (providerJson != null) {
            val parsed = runCatching { decodeDeviceCards(providerJson) }.getOrDefault(emptyList())
            libraryPrefs.edit().putString(KEY_DEVICE_CARDS, encodeDeviceCards(parsed)).apply()
            return@synchronized parsed to true
        }
        cachedDeviceCards() to false
    }

    private fun readDeviceCardsViaRoot(): List<MiSmartCardDeviceCard>? {
        val tmpDir = File(app.cacheDir, "mi_smart_card_db_tmp")
        return try {
            tmpDir.deleteRecursively()
            tmpDir.mkdirs()
            val userId = Process.myUid() / 100_000
            val primaryDir = "/data/user/$userId/$MI_SMART_CARD_PACKAGE/databases"
            val fallbackDir = "/data/data/$MI_SMART_CARD_PACKAGE/databases"
            val srcDir = resolveRootDbDir(primaryDir, fallbackDir) ?: return null
            val dbFile = File(tmpDir, "tsmclient.db")
            if (!streamRootFile("$srcDir/tsmclient.db", dbFile)) return null
            streamRootFile("$srcDir/tsmclient.db-wal", File(tmpDir, "tsmclient.db-wal"))
            streamRootFile("$srcDir/tsmclient.db-shm", File(tmpDir, "tsmclient.db-shm"))
            parseTsmClientDatabase(dbFile)
        } catch (error: Exception) {
            ModuleLog.w("MiSmartCard", "Root database card query failed", error)
            null
        } finally {
            runCatching { tmpDir.deleteRecursively() }
        }
    }

    private fun resolveRootDbDir(primaryDir: String, fallbackDir: String): String? {
        val process = ProcessBuilder(
            "su", "-c",
            "if [ -f '$primaryDir/tsmclient.db' ]; then echo '$primaryDir'; " +
                "elif [ -f '$fallbackDir/tsmclient.db' ]; then echo '$fallbackDir'; fi",
        ).redirectErrorStream(true).start()
        val out = process.inputStream.bufferedReader().use { it.readText() }.trim()
        return if (process.waitFor() == 0 && out.isNotEmpty()) out.lineSequence().first().trim() else null
    }

    private fun streamRootFile(remotePath: String, destination: File): Boolean {
        val process = ProcessBuilder("su", "-c", "if [ -f '$remotePath' ]; then cat '$remotePath'; else exit 2; fi")
            .start()
        var wrote = false
        try {
            process.inputStream.use { input ->
                val first = input.read()
                if (first != -1) {
                    destination.outputStream().buffered().use { output ->
                        output.write(first)
                        input.copyTo(output)
                    }
                    wrote = true
                }
            }
            process.errorStream.bufferedReader().use { it.readText() }
        } finally {
            if (process.waitFor() != 0 || !wrote) {
                destination.delete()
                return false
            }
        }
        return destination.isFile && destination.length() > 0L
    }

    private fun parseTsmClientDatabase(dbFile: File): List<MiSmartCardDeviceCard> {
        val rows = mutableListOf<Pair<String, String>>()
        val products = mutableMapOf<String, JSONObject>()
        SQLiteDatabase.openDatabase(
            dbFile.path,
            null,
            SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.NO_LOCALIZED_COLLATORS,
        ).use { db ->
            db.rawQuery("SELECT key, value FROM cache", null).use { cursor ->
                val keyIdx = cursor.getColumnIndex("key")
                val valIdx = cursor.getColumnIndex("value")
                if (keyIdx < 0 || valIdx < 0) return emptyList()
                while (cursor.moveToNext()) {
                    val key = cursor.getString(keyIdx)?.trim().orEmpty()
                    val value = cursor.getString(valIdx)?.trim().orEmpty()
                    if (key.isEmpty() || value.isEmpty()) continue
                    if (key.startsWith("product_")) {
                        runCatching { products[key] = JSONObject(value) }
                    } else {
                        rows += key to value
                    }
                }
            }
        }
        val seen = mutableSetOf<String>()
        val result = mutableListOf<MiSmartCardDeviceCard>()
        fun addCardObject(rowKey: String, obj: JSONObject) {
            val slot = when {
                rowKey == "MIFARE_ENTRANCE" -> MiSmartCardSlot.DOOR
                rowKey in NON_TRANSIT_CARD_KEYS -> null
                obj.optBoolean("has_issue", false) -> MiSmartCardSlot.TRANSIT
                else -> null
            } ?: return
            val productName = products["product_$rowKey"]?.optString("product_name")?.trim().orEmpty()
            val doorProductName = obj.optString("door_card_product_name").trim()
            val rawName = obj.optString("title").trim()
                .ifEmpty { doorProductName }
                .ifEmpty { obj.optString("product_name").trim() }
                .ifEmpty { productName }
                .ifEmpty { obj.optString("cardName").trim() }
                .ifEmpty { rowKey }
            val name = cleanName(rawName)
            val aid = obj.optString("aid").trim()
            val cardKey = aid.ifEmpty { "$rowKey:$name" }
            if (cardKey.isEmpty() || name.isEmpty() || !seen.add("${slot.key}:$cardKey")) return
            val rawSub = when (slot) {
                MiSmartCardSlot.DOOR -> doorProductName.takeIf { it.isNotEmpty() && it != name }
                    ?: obj.optString("card_sub_name").trim().takeIf { it.isNotEmpty() && it != name }
                    ?: productName.takeIf { it.isNotEmpty() && it != name }.orEmpty()
                MiSmartCardSlot.TRANSIT -> obj.optString("card_sub_name").trim().takeIf { it.isNotEmpty() && it != name }
                    ?: productName.takeIf { it.isNotEmpty() && it != name }
                    ?: if (obj.has("card_balance")) {
                        val fen = obj.optInt("card_balance", Int.MIN_VALUE)
                        if (fen != Int.MIN_VALUE) "¥%.2f".format(fen / 100.0) else ""
                    } else ""
            }
            result += MiSmartCardDeviceCard(
                key = cardKey,
                slot = slot,
                name = name,
                subName = cleanName(rawSub),
            )
        }
        rows.forEach { (key, rawValue) ->
            runCatching {
                when (val parsed = JSONTokener(rawValue).nextValue()) {
                    is JSONObject -> addCardObject(key, parsed)
                    is JSONArray -> {
                        for (i in 0 until parsed.length()) {
                            parsed.optJSONObject(i)?.let { addCardObject(key, it) }
                        }
                    }
                }
            }
        }
        return result
    }

    fun image(preset: MiSmartCardPreset) = File(directory, "${preset.id}.png")

    fun library(): MiSmartCardLibrary {
        val stored = libraryPrefs.getString(KEY_LIBRARY, null) ?: return MiSmartCardLibrary()
        return decodeLibrary(stored)
    }

    fun import(uri: Uri, fallback: String): MiSmartCardLibrary = synchronized(lock) {
        val name = app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null }.orEmpty()
        val current = library()
        val additions = mutableListOf<MiSmartCardPreset>()
        try {
            requireNotNull(app.contentResolver.openInputStream(uri)).buffered().use { input ->
                input.mark(4)
                val signature = input.readNBytes(4)
                input.reset()
                fun add(label: String, bytes: ByteArray) {
                    require(current.presets.size + additions.size < MAX_CARDS)
                    val preset = MiSmartCardPreset(UUID.randomUUID().toString(), cleanName(label).ifBlank { fallback })
                    additions += preset
                    writeImage(preset, bytes)
                }
                if (signature.contentEquals(byteArrayOf(80, 75, 3, 4))) {
                    ZipInputStream(input).use { zip ->
                        var entry = zip.nextEntry
                        var entries = 0
                        var total = 0
                        while (entry != null) {
                            require(++entries <= MAX_CARDS * 4)
                            val label = entry.name.substringAfterLast('/').substringAfterLast('\\')
                            val bytes = zip.boundedBytes(MAX_INPUT)
                            total += bytes.size
                            require(total <= MAX_ARCHIVE)
                            if (!entry.isDirectory && label.substringAfterLast('.', "").lowercase() in IMAGE_EXTENSIONS) {
                                add(label.substringBeforeLast('.'), bytes)
                            }
                            entry = zip.nextEntry
                        }
                    }
                } else {
                    add(name.substringBeforeLast('.'), input.boundedBytes(MAX_INPUT))
                }
            }
            require(additions.isNotEmpty())
            current.copy(presets = additions + current.presets).also(::save)
        } catch (error: Exception) {
            additions.forEach { image(it).delete() }
            throw error
        }
    }

    fun rename(id: String, name: String): MiSmartCardLibrary = synchronized(lock) {
        val label = cleanName(name)
        require(label.isNotEmpty())
        val current = library()
        current.copy(presets = current.presets.map { if (it.id == id) it.copy(name = label) else it }).also(::save)
    }

    fun select(slot: MiSmartCardSlot, id: String?, service: XposedService?, cardKey: String? = null): MiSmartCardLibrary = synchronized(lock) {
        val current = library()
        require(id == null || current.presets.any { it.id == id && image(it).isFile })
        val next = if (cardKey.isNullOrBlank()) {
            val active = if (id == null) current.active - slot else current.active + (slot to id)
            current.copy(active = active)
        } else {
            val mapKey = current.cardActiveKey(slot, cardKey)
            val cardActive = if (id == null) current.cardActive - mapKey else current.cardActive + (mapKey to id)
            current.copy(cardActive = cardActive)
        }
        next.also { update(it, service) }
    }

    fun delete(id: String, service: XposedService?): MiSmartCardLibrary = synchronized(lock) {
        val current = library()
        val removed = current.presets.first { it.id == id }
        val next = current.copy(
            presets = current.presets - removed,
            active = current.active.filterValues { it != id },
            cardActive = current.cardActive.filterValues { it != id },
        )
        update(next, service)
        image(removed).delete()
        next
    }

    fun writeExport(output: OutputStream, id: String?, zip: Boolean) = synchronized(lock) {
        val presets = library().presets.filter { id == null || it.id == id }
        require(presets.isNotEmpty())
        if (!zip) {
            image(presets.single()).inputStream().use { it.copyTo(output) }
        } else {
            val used = mutableSetOf<String>()
            ZipOutputStream(output).use { archive ->
                presets.forEach { preset ->
                    val stem = preset.name.replace(unsafeFilename, "_").trim(' ', '.').ifEmpty { preset.id }
                    var name = "$stem.png"
                    var suffix = 2
                    while (!used.add(name.lowercase())) name = "$stem (${suffix++}).png"
                    archive.putNextEntry(ZipEntry(name))
                    image(preset).inputStream().use { it.copyTo(archive) }
                    archive.closeEntry()
                }
            }
        }
    }

    fun backup(): ByteArray? = synchronized(lock) {
        val state = library()
        if (state.presets.isEmpty() && !libraryPrefs.contains(KEY_LIBRARY)) return@synchronized null
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { zip ->
            zip.putNextEntry(ZipEntry("library"))
            zip.write(encodeLibrary(state).toByteArray(Charsets.UTF_8))
            zip.closeEntry()
            state.presets.forEach { preset ->
                zip.putNextEntry(ZipEntry("${preset.id}.png"))
                image(preset).inputStream().use { it.copyTo(zip) }
                zip.closeEntry()
            }
        }
        bytes.toByteArray()
    }

    fun restore(bytes: ByteArray, service: XposedService?) = synchronized(lock) {
        val previous = library()
        val staged = mutableListOf<MiSmartCardPreset>()
        try {
            val next = ZipInputStream(bytes.inputStream()).use { zip ->
                require(zip.nextEntry?.name == "library")
                val state = decodeLibrary(zip.boundedBytes(64 * 1024).toString(Charsets.UTF_8))
                val byId = state.presets.associateBy { it.id }
                val remapped = mutableMapOf<String, MiSmartCardPreset>()
                var entry = zip.nextEntry
                while (entry != null) {
                    val id = entry.name.removeSuffix(".png")
                    require(entry.name == "$id.png" && id !in remapped)
                    val preset = requireNotNull(byId[id]).copy(id = UUID.randomUUID().toString())
                    staged += preset
                    writeImage(preset, zip.boundedBytes(MAX_PNG))
                    remapped[id] = preset
                    entry = zip.nextEntry
                }
                require(remapped.size == byId.size)
                MiSmartCardLibrary(
                    presets = state.presets.map { remapped.getValue(it.id) },
                    active = state.active.mapValues { remapped.getValue(it.value).id },
                    cardActive = state.cardActive.mapValues { remapped.getValue(it.value).id },
                )
            }
            update(next, service)
        } catch (error: Exception) {
            staged.forEach { image(it).delete() }
            throw error
        }
        previous.presets.forEach { image(it).delete() }
    }

    fun reset(service: XposedService?) = synchronized(lock) {
        update(MiSmartCardLibrary(), service)
        writeDisplayConfig(prefs, MiSmartCardDisplayConfig())
        if (service != null) writeDisplayConfig(service.getRemotePreferences(REMOTE_GROUP), MiSmartCardDisplayConfig())
        directory.deleteRecursively()
    }

    fun syncRemote(service: XposedService) = synchronized(lock) {
        publish(library(), service)
        writeDisplayConfig(service.getRemotePreferences(REMOTE_GROUP), displayConfig())
    }

    private fun update(state: MiSmartCardLibrary, service: XposedService?) {
        if (service != null) publish(state, service)
        try {
            save(state)
        } catch (error: Exception) {
            if (service != null) runCatching { publish(library(), service) }
            throw error
        }
    }

    private fun publish(state: MiSmartCardLibrary, service: XposedService) {
        val remote = service.getRemotePreferences(REMOTE_GROUP)
        val old = allRemoteActiveIds(remote)
        val needed = state.allActivePresetIds()
        val existing = service.listRemoteFiles().toSet()
        needed.forEach { id ->
            val name = remoteImage(id)
            if (name !in existing || id !in old) {
                val preset = state.presets.first { it.id == id }
                ParcelFileDescriptor.AutoCloseOutputStream(service.openRemoteFile(name)).use { output ->
                    image(preset).inputStream().use { it.copyTo(output) }
                }
            }
        }
        val editor = remote.edit()
        MiSmartCardSlot.entries.forEach { slot -> editor.putString(slot.key, state.active[slot]) }
        val cardMapJson = JSONObject().apply {
            state.cardActive.forEach { (k, v) -> put(k, v) }
        }.toString()
        editor.putString(KEY_CARD_ACTIVE_JSON, cardMapJson)
        editor.apply()
        val keep = needed.map(::remoteImage).toSet()
        existing.filter { it.startsWith(REMOTE_PREFIX) && it !in keep }.forEach {
            runCatching { service.deleteRemoteFile(it) }
        }
    }

    private fun save(state: MiSmartCardLibrary) {
        check(libraryPrefs.edit().putString(KEY_LIBRARY, encodeLibrary(state)).commit())
    }

    private fun writeImage(preset: MiSmartCardPreset, bytes: ByteArray) {
        val source = ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { decoder, info, _ ->
            val width = info.size.width
            val height = info.size.height
            require(width > 0 && height > 0 && width.toLong() * height <= 160_000_000L)
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val scale = minOf(1f, 1600f / maxOf(width, height))
            decoder.setTargetSize((width * scale).roundToInt().coerceAtLeast(1), (height * scale).roundToInt().coerceAtLeast(1))
        }
        val art = Bitmap.createBitmap(1200, 756, Bitmap.Config.ARGB_8888)
        try {
            val scale = maxOf(art.width.toFloat() / source.width, art.height.toFloat() / source.height)
            val width = (source.width * scale).roundToInt()
            val height = (source.height * scale).roundToInt()
            val left = (art.width - width) / 2
            val top = (art.height - height) / 2
            Canvas(art).apply {
                drawColor(Color.BLACK)
                drawBitmap(source, null, Rect(left, top, left + width, top + height), Paint(Paint.FILTER_BITMAP_FLAG))
            }
            directory.mkdirs()
            image(preset).outputStream().use { check(art.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        } finally {
            source.recycle()
            art.recycle()
        }
    }

    companion object {
        private val lock = Any()
        private const val KEY_GRID = "mi_smart_card_grid"
        private const val KEY_LIBRARY = "library"
        private const val KEY_DEVICE_CARDS = "device_cards"
        private const val KEY_CARD_ACTIVE_JSON = "card_active"

        private const val KEY_APPLY_LISTS = "mi_smart_card_apply_lists"
        private const val KEY_APPLY_WALLET = "mi_smart_card_apply_wallet"
        private const val KEY_HIDE_TITLE = "mi_smart_card_hide_title"
        private const val KEY_HIDE_HIGHLIGHT = "mi_smart_card_hide_highlight"
        private const val KEY_CUSTOM_RADIUS = "mi_smart_card_custom_radius"
        private const val KEY_CORNER_RADIUS = "mi_smart_card_corner_radius"
        private const val KEY_BRIGHTNESS = "mi_smart_card_brightness"
        private const val KEY_SATURATION = "mi_smart_card_saturation"
        private const val KEY_ALPHA = "mi_smart_card_alpha"
        private const val KEY_SCALE_MODE = "mi_smart_card_scale_mode"

        private const val MAX_CARDS = 24
        private const val MAX_INPUT = 12 * 1024 * 1024
        private const val MAX_PNG = 4 * 1024 * 1024
        private const val MAX_ARCHIVE = MAX_CARDS * MAX_PNG
        private const val REMOTE_PREFIX = "hc_smart_card_"
        const val REMOTE_GROUP = "mi_smart_card"
        private val IMAGE_EXTENSIONS = setOf("png", "jpg", "jpeg", "webp", "heic", "heif", "avif", "bmp", "gif")
        private val NON_TRANSIT_CARD_KEYS = setOf(
            "ALL", "BANKCARD", "QRBANKCARD", "MIFARE_ENTRANCE", "EID", "DCEPCARD",
            "DIGITALKEY", "TRADITIONALCARKEYCARD", "BLECAR", "ICCOADIGITALKEY", "DUMMY", "VSIM",
        )
        private val uuid = Regex("[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}")
        private val unsafeFilename = Regex("""[\\/:*?"<>|\p{Cntrl}]""")

        fun completePreset(values: JSONObject) {
            fun putBool(key: String, default: Boolean) {
                val value = values.optJSONObject(key)?.optBoolean("value", default) ?: default
                values.put(key, JSONObject().put("type", "boolean").put("value", value))
            }
            fun putInt(key: String, default: Int) {
                val value = values.optJSONObject(key)?.optInt("value", default) ?: default
                values.put(key, JSONObject().put("type", "int").put("value", value))
            }
            putBool(KEY_GRID, true)
            putBool(KEY_APPLY_LISTS, true)
            putBool(KEY_APPLY_WALLET, true)
            putBool(KEY_HIDE_TITLE, false)
            putBool(KEY_HIDE_HIGHLIGHT, false)
            putBool(KEY_CUSTOM_RADIUS, false)
            putInt(KEY_CORNER_RADIUS, 20)
            putInt(KEY_BRIGHTNESS, 100)
            putInt(KEY_SATURATION, 100)
            putInt(KEY_ALPHA, 100)
            putInt(KEY_SCALE_MODE, MiSmartCardScaleMode.CROP.code)
        }

        fun readDisplayConfig(prefs: SharedPreferences): MiSmartCardDisplayConfig = MiSmartCardDisplayConfig(
            applyToCardLists = prefs.getBoolean(KEY_APPLY_LISTS, true),
            applyToWallet = prefs.getBoolean(KEY_APPLY_WALLET, true),
            hideCardTitle = prefs.getBoolean(KEY_HIDE_TITLE, false),
            hideCardHighlight = prefs.getBoolean(KEY_HIDE_HIGHLIGHT, false),
            customCornerRadius = prefs.getBoolean(KEY_CUSTOM_RADIUS, false),
            cornerRadiusDp = prefs.getInt(KEY_CORNER_RADIUS, 20),
            cardBrightness = prefs.getInt(KEY_BRIGHTNESS, 100),
            cardSaturation = prefs.getInt(KEY_SATURATION, 100),
            cardAlpha = prefs.getInt(KEY_ALPHA, 100),
            scaleMode = prefs.getInt(KEY_SCALE_MODE, MiSmartCardScaleMode.CROP.code),
        ).normalized()

        private fun writeDisplayConfig(prefs: SharedPreferences, config: MiSmartCardDisplayConfig) {
            val normalized = config.normalized()
            prefs.edit()
                .putBoolean(KEY_APPLY_LISTS, normalized.applyToCardLists)
                .putBoolean(KEY_APPLY_WALLET, normalized.applyToWallet)
                .putBoolean(KEY_HIDE_TITLE, normalized.hideCardTitle)
                .putBoolean(KEY_HIDE_HIGHLIGHT, normalized.hideCardHighlight)
                .putBoolean(KEY_CUSTOM_RADIUS, normalized.customCornerRadius)
                .putInt(KEY_CORNER_RADIUS, normalized.cornerRadiusDp)
                .putInt(KEY_BRIGHTNESS, normalized.cardBrightness)
                .putInt(KEY_SATURATION, normalized.cardSaturation)
                .putInt(KEY_ALPHA, normalized.cardAlpha)
                .putInt(KEY_SCALE_MODE, normalized.scaleMode)
                .apply()
        }

        fun activeId(prefs: SharedPreferences, slot: MiSmartCardSlot): String? =
            prefs.getString(slot.key, null)?.takeIf(uuid::matches)

        fun cardActiveMap(prefs: SharedPreferences): Map<String, String> {
            val raw = prefs.getString(KEY_CARD_ACTIVE_JSON, null) ?: return emptyMap()
            return runCatching {
                val obj = JSONObject(raw)
                buildMap {
                    val keys = obj.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        val v = obj.optString(k)
                        if (uuid.matches(v)) put(k, v)
                    }
                }
            }.getOrDefault(emptyMap())
        }

        fun resolveActiveId(prefs: SharedPreferences, slot: MiSmartCardSlot?, cardKey: String?): String? {
            if (slot == null) return null
            if (!cardKey.isNullOrBlank()) {
                val perCard = cardActiveMap(prefs)["${slot.key}:$cardKey"]
                if (perCard != null) return perCard
            }
            return activeId(prefs, slot)
        }

        fun allRemoteActiveIds(prefs: SharedPreferences): Set<String> =
            MiSmartCardSlot.entries.mapNotNull { activeId(prefs, it) }.toSet() + cardActiveMap(prefs).values.toSet()

        fun remoteImage(id: String) = "$REMOTE_PREFIX$id.png"

        fun decodePreview(file: File, large: Boolean): Bitmap? = BitmapFactory.decodeFile(
            file.path,
            BitmapFactory.Options().apply { inSampleSize = if (large) 1 else 4 },
        )

        private fun cleanName(name: String) = name.filterNot(Char::isISOControl).trim().take(48)

        private fun encodeDeviceCards(cards: List<MiSmartCardDeviceCard>): String = JSONArray().apply {
            cards.forEach { card ->
                put(
                    JSONObject()
                        .put("key", card.key)
                        .put("slot", card.slot.key)
                        .put("name", card.name)
                        .put("subName", card.subName),
                )
            }
        }.toString()

        private fun decodeDeviceCards(raw: String): List<MiSmartCardDeviceCard> {
            val arr = JSONArray(raw)
            val seen = mutableSetOf<String>()
            return buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val key = obj.optString("key").trim()
                    val slotKey = obj.optString("slot")
                    val slot = MiSmartCardSlot.entries.firstOrNull { it.key == slotKey } ?: continue
                    val name = cleanName(obj.optString("name"))
                    val subName = cleanName(obj.optString("subName"))
                    if (key.isNotEmpty() && name.isNotEmpty() && seen.add("${slot.key}:$key")) {
                        add(MiSmartCardDeviceCard(key, slot, name, subName))
                    }
                }
            }
        }

        private fun encodeLibrary(state: MiSmartCardLibrary) = JSONObject().apply {
            put("presets", JSONArray().apply {
                state.presets.forEach { put(JSONObject().put("id", it.id).put("name", it.name)) }
            })
            MiSmartCardSlot.entries.forEach { put(it.key, state.active[it]) }
            put("cardActive", JSONObject().apply {
                state.cardActive.forEach { (k, v) -> put(k, v) }
            })
        }.toString()

        private fun decodeLibrary(value: String): MiSmartCardLibrary {
            val root = JSONObject(value)
            val entries = root.getJSONArray("presets")
            require(entries.length() <= MAX_CARDS)
            val ids = mutableSetOf<String>()
            val presets = List(entries.length()) { index ->
                val entry = entries.getJSONObject(index)
                val id = entry.getString("id")
                val name = cleanName(entry.getString("name"))
                require(uuid.matches(id) && ids.add(id) && name.isNotEmpty())
                MiSmartCardPreset(id, name)
            }
            val active = MiSmartCardSlot.entries.mapNotNull { slot ->
                root.optString(slot.key).takeIf { it in ids }?.let { slot to it }
            }.toMap()
            val cardActive = buildMap {
                val obj = root.optJSONObject("cardActive")
                if (obj != null) {
                    val keys = obj.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        val v = obj.optString(k)
                        if (v in ids) put(k, v)
                    }
                }
            }
            return MiSmartCardLibrary(presets, active, cardActive)
        }

        private fun InputStream.boundedBytes(max: Int): ByteArray = readNBytes(max + 1).also { require(it.size <= max) }
    }
}
