// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.os4.systemuihook

import android.content.Context
import android.content.SharedPreferences
import io.github.libxposed.service.XposedService
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

internal const val CC_TILE_GROUP_ID = "tile_group"
internal const val CC_TILE_GROUP_SPEC = "custom_tile_group"
internal const val KEY_CC_TILE_GROUP = "control_center_tile_group_v1"
internal const val CC_TILE_GROUP_MAX_PRESETS = 30
internal const val CC_TILE_GROUP_SLOT_COUNT = 10
internal const val CC_TILE_GROUP_DIRECT_COUNT = 3

private val savedGroupId = Regex("tile_group_[0-9a-f]{32}")
internal fun isCcSavedGroupId(id: String) = savedGroupId.matches(id)
internal fun ccGroupIdForSpec(spec: Any?): String? = (spec as? String)?.removePrefix("custom_")
    ?.takeIf { spec == "custom_$it" && (it == CC_TILE_GROUP_ID || isCcSavedGroupId(it)) }
internal fun isCcWidgetId(id: String) = id == "connectivity" || id == CC_TILE_GROUP_ID || isCcSavedGroupId(id)
internal fun isCcWidgetSpec(spec: Any?) = spec == CC_CONNECTIVITY_TILE_SPEC || ccGroupIdForSpec(spec) != null
internal fun newCcTileGroupId() = "tile_group_" + UUID.randomUUID().toString().replace("-", "")

internal val ccTileGroupCatalog by lazy {
    CcTileCatalog.entries.filter { !isCcWidgetId(it.id) && it.id !in setOf("media", "brightness", "volume") } +
        CcCatalogTile("batterysaver", "省电模式") + CcCatalogTile("sync", "同步")
}

internal enum class CcGroupExpandedStyle { PILL, COMPACT, SQUARE }

private val mixedGroupStyles = List(CC_TILE_GROUP_SLOT_COUNT) {
    if (it in 1..4) CcGroupExpandedStyle.SQUARE else CcGroupExpandedStyle.PILL
}
private val defaultGroupOrder = (0 until CC_TILE_GROUP_SLOT_COUNT).toList()

internal data class CcTileGroup(
    val slots: List<String?> = listOf("airplane", "misharetile", "wlan", "data", "bt", "hotspot", "gps", null, null, null),
    val gapPercent: Int = 8,
    val iconPercent: Int = 52,
    val expandedStyles: List<CcGroupExpandedStyle> = mixedGroupStyles,
    val expandedOrder: List<Int> = defaultGroupOrder,
    val activeColors: List<Int?> = List(CC_TILE_GROUP_SLOT_COUNT) { null },
    val showStatus: Boolean = true,
    val directLongPress: Boolean = false,
    val miniDirect: Boolean = true,
    val hideMiniCluster: Boolean = false,
) {
    fun assign(index: Int, id: String?): CcTileGroup = copy(slots = slots.toMutableList().apply {
        val oldIndex = indexOf(id)
        if (id != null && oldIndex >= 0) this[oldIndex] = this[index]
        this[index] = id
    })

    fun expandedRows(): List<List<Int>> {
        val rows = mutableListOf<List<Int>>()
        var half: Int? = null
        expandedOrder.filter { slots[it] != null }.forEach { index ->
            val previous = half
            if (expandedStyles[index] == CcGroupExpandedStyle.PILL) {
                if (previous != null) rows.add(listOf(previous))
                rows.add(listOf(index))
                half = null
            } else if (previous == null) {
                half = index
            } else {
                rows.add(listOf(previous, index))
                half = null
            }
        }
        half?.let { rows.add(listOf(it)) }
        return rows
    }

    fun encode() = JSONObject()
        .put("slots", JSONArray(slots.map { it ?: JSONObject.NULL }))
        .put("gap", gapPercent)
        .put("icon", iconPercent)
        .put("expandedStyles", JSONArray(expandedStyles.map { it.name }))
        .put("expandedOrder", JSONArray(expandedOrder))
        .put("activeColors", JSONArray(activeColors.map { it ?: JSONObject.NULL }))
        .put("status", showStatus)
        .put("longPress", directLongPress)
        .put("miniDirect", miniDirect)
        .put("hideMiniCluster", hideMiniCluster)
}

internal data class CcTileGroupPreset(val id: String, val name: String, val group: CcTileGroup)

internal data class ControlCenterTileGroupSettings(
    val active: CcTileGroup = CcTileGroup(),
    val activeName: String? = null,
    val presets: List<CcTileGroupPreset> = emptyList(),
) {
    fun group(id: String?) = when (id) {
        CC_TILE_GROUP_ID -> active
        else -> presets.firstOrNull { it.id == id }?.group
    }
    fun availableTiles(tiles: List<CcTile>): List<CcTile> = tiles.filter {
        !isCcSavedGroupId(it.id) || group(it.id) != null
    }
    fun availableSizes(sizes: Map<String, Pair<Int, Int>>) = sizes.filterKeys {
        !isCcSavedGroupId(it) || group(it) != null
    }

    fun encode(): String = JSONObject()
        .put("active", active.encode())
        .put("activeName", activeName ?: JSONObject.NULL)
        .put("presets", JSONArray(presets.map {
            JSONObject().put("id", it.id).put("name", it.name).put("group", it.group.encode())
        }))
        .toString()
}

private fun decodeTileGroup(json: JSONObject): CcTileGroup {
    val selected = json.optJSONArray("slots") ?: return CcTileGroup()
    val allowed = ccTileGroupCatalog.mapTo(HashSet()) { it.id }
    val used = HashSet<String>()
    val styles = json.optJSONArray("expandedStyles")
    val colors = json.optJSONArray("activeColors")
    val order = json.optJSONArray("expandedOrder")
    val legacyGrid = json.optBoolean("grid", true)
    return CcTileGroup(
        slots = List(CC_TILE_GROUP_SLOT_COUNT) { index ->
            (selected.opt(index) as? String)?.takeIf { it in allowed && used.add(it) }
        },
        gapPercent = json.optInt("gap", 8).coerceIn(4, 16),
        iconPercent = json.optInt("icon", 52).coerceIn(36, 68),
        expandedStyles = List(CC_TILE_GROUP_SLOT_COUNT) { index ->
            CcGroupExpandedStyle.entries.firstOrNull { it.name == styles?.optString(index) }
                ?: if (legacyGrid) mixedGroupStyles[index] else CcGroupExpandedStyle.PILL
        },
        expandedOrder = run {
            val rawOrder = (0 until (order?.length() ?: 0))
                .mapNotNull { order?.opt(it) as? Int }
                .filter { it in 0 until CC_TILE_GROUP_SLOT_COUNT }
                .distinct()
            if (rawOrder.isNotEmpty()) rawOrder + defaultGroupOrder.filterNot { it in rawOrder } else defaultGroupOrder
        },
        activeColors = List(CC_TILE_GROUP_SLOT_COUNT) { (colors?.opt(it) as? Int)?.or(0xFF000000.toInt()) },
        showStatus = json.optBoolean("status", true),
        directLongPress = json.optBoolean("longPress", false),
        miniDirect = json.optBoolean("miniDirect", true),
        hideMiniCluster = json.optBoolean("hideMiniCluster", false),
    )
}

private fun decodeTileGroupSettings(raw: String?): ControlCenterTileGroupSettings = runCatching {
    val json = JSONObject(raw ?: "{}")
    val array = json.optJSONArray("presets") ?: JSONArray()
    val presets = (0 until minOf(array.length(), CC_TILE_GROUP_MAX_PRESETS)).mapNotNull { index ->
        val entry = array.optJSONObject(index) ?: return@mapNotNull null
        val name = (entry.opt("name") as? String)?.trim()?.take(40)?.takeIf { it.isNotEmpty() }
            ?: return@mapNotNull null
        val group = entry.optJSONObject("group") ?: return@mapNotNull null
        val id = (entry.opt("id") as? String)?.takeIf(::isCcSavedGroupId)
            ?: "tile_group_" + UUID.nameUUIDFromBytes(name.toByteArray(Charsets.UTF_8)).toString().replace("-", "")
        CcTileGroupPreset(id, name, decodeTileGroup(group))
    }.distinctBy { it.name }.distinctBy { it.id }
    val active = json.optJSONObject("active")?.let(::decodeTileGroup) ?: CcTileGroup()
    val activeName = (json.opt("activeName") as? String)?.takeIf { name ->
        presets.any { it.name == name && it.group == active }
    }
    ControlCenterTileGroupSettings(active, activeName, presets)
}.getOrDefault(ControlCenterTileGroupSettings())

internal fun readControlCenterTileGroupSettings(p: SharedPreferences) =
    decodeTileGroupSettings(runCatching { p.getString(KEY_CC_TILE_GROUP, null) }.getOrNull())

internal fun completeControlCenterTileGroupPreset(values: JSONObject) {
    val raw = values.optJSONObject(KEY_CC_TILE_GROUP)?.opt("value") as? String
    values.put(KEY_CC_TILE_GROUP, JSONObject().put("type", "string")
        .put("value", decodeTileGroupSettings(raw).encode()))
}

internal class ControlCenterTileGroupStore(private val local: SharedPreferences) {
    constructor(context: Context) : this(context.getSharedPreferences(REMOTE_PREFERENCE_GROUP, Context.MODE_PRIVATE))

    fun syncRemote(service: XposedService) {
        write(service.getRemotePreferences(REMOTE_PREFERENCE_GROUP), readControlCenterTileGroupSettings(local).encode())
    }

    fun update(service: XposedService?, transform: (ControlCenterTileGroupSettings) -> ControlCenterTileGroupSettings) {
        val encoded = transform(readControlCenterTileGroupSettings(local)).encode()
        write(local, encoded)
        service?.let { write(it.getRemotePreferences(REMOTE_PREFERENCE_GROUP), encoded) }
    }

    private fun write(p: SharedPreferences, encoded: String) {
        p.edit().putString(KEY_CC_TILE_GROUP, encoded).apply()
    }
}
