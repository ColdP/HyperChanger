package io.github.amadeusssssss.hypertransit.transit
import org.json.JSONArray
import org.json.JSONObject

/**
 * 高德's bus and subway trip, as the GaoDePtIntentEntity ColorOS's SceneService is handed.
 *
 * On ColorOS 高德's script builds that entity itself. Here it sends three other things, on its own
 * wearable channels (see AmapTransitShare), and the entity is put together out of them:
 *
 *  - the plan, `type 24` on bizType 113, sent the moment a navigation starts (and for every plan
 *    a route page shows): `segmentlist[]`, one per ride, each with its line (`bus_key_name`,
 *    `bustype`, `color`, `directionName`, `busid`), `on_station` (with its service hours),
 *    `via_st_list` (names and coordinates), `off_station` (`is_trans`), the exit `outport`, the
 *    walk before it (`footlength` / `foottime`) and the line's two ends (`driver_coord_list`);
 *    the trip's own ends in `spoi` / `epoi`, its walk at the end in `endfootlength` / `endfoottime`,
 *    its length and time in `allLength` / `expensetime`;
 *  - the trip card, bizType 103: `planData[]`, one capsule per leg in order, walks included -
 *    which is what `location.index` counts in - and for the leg under way its words
 *    (`titleItems` 「3站」「后」「 · 」「南村万博」「(B口)」「出站」) and `location.remainStations`;
 *  - the live data, `type 25` on 113: `arriveRemind` (`curStopName`, `remainStopNum`),
 *    `subway[].tripTime` (the next trains), `realtime.buses[]` and `locationData`.
 *
 * The capsules are the legs: a walking capsule becomes a walking leg, and the k-th riding capsule
 * the k-th segment of the plan - when the plan's lines are the capsules' lines, which is what
 * says the plan is this trip's. Without a plan that fits, each leg has only what the capsules and
 * the card say, and the stops the ride has passed (see [Fallback]).
 *
 * Which milestone it is, how many stops are left and which leg is current are AmapTransitShare's
 * to say; this only writes them down.
 */
internal object AmapTransitEntity {

    /** What the ride has told about the leg it is on, beyond the plan. */
    class Live(
        /** Stops left to the leg's end. */
        val remain: Int,
        /** 高德's own share of the leg ridden, 0..1, or -1. */
        val percent: Double,
        /** The stop the vehicle is at or has just left, 「」 when 高德 has not said. */
        val curStop: String,
        /** The next arrivals at the boarding stop, ColorOS's GaoDePtRealtimeItem shape. */
        val arrivals: JSONArray,
    )

    /**
     * For a trip without a plan that fits: the stops the leg has been seen at so far, in order,
     * and how many it has in all as far as is known (0 when not).
     */
    class Fallback(val seen: List<String>, val total: Int)

    /** Whether [plan]'s `segmentlist` includes cycling segments (bustype 102). */
    fun planIncludesBike(plan: JSONObject?): Boolean = planIncludesType(plan, AmapTransitCard.BIKE)

    /** Whether [plan]'s `segmentlist` includes taxi segments (bustype 100 or name containing 「打车」). */
    fun planIncludesTaxi(plan: JSONObject?): Boolean {
        val segs = plan?.optJSONArray("segmentlist") ?: return false
        for (i in 0 until segs.length()) {
            val s = segs.optJSONObject(i) ?: continue
            if (s.optString("bustype").trim() == AmapTransitCard.TAXI) return true
            if (s.optString("bus_key_name").trim().contains("打车")) return true
        }
        return false
    }

    private fun planIncludesType(plan: JSONObject?, bustype: String): Boolean {
        val segs = plan?.optJSONArray("segmentlist") ?: return false
        for (i in 0 until segs.length()) {
            val s = segs.optJSONObject(i) ?: continue
            if (s.optString("bustype").trim() == bustype) return true
        }
        return false
    }

    /** Whether [plan]'s segments are the capsules' rides (and bikes/taxis when present in [plan]), in order. */
    fun fits(plan: JSONObject?, capsules: JSONArray?): Boolean {
        val segs = plan?.optJSONArray("segmentlist") ?: return false
        val includeBike = planIncludesBike(plan)
        val includeTaxi = planIncludesTaxi(plan)
        val caps = segmentCapsules(capsules, includeBike, includeTaxi)
        if (caps.isEmpty() || caps.size != segs.length()) return false
        for (i in caps.indices) {
            val s = segs.optJSONObject(i) ?: return false
            if (cycling(caps[i])) {
                val ok = s.optString("bustype").trim() == AmapTransitCard.BIKE ||
                    sameLine(caps[i].optString("text").trim(), s.optString("bus_key_name").trim())
                if (!ok) return false
                continue
            }
            if (taxi(caps[i])) {
                val ok = s.optString("bustype").trim() == AmapTransitCard.TAXI ||
                    s.optString("bus_key_name").trim().contains("打车") ||
                    sameLine(caps[i].optString("text").trim(), s.optString("bus_key_name").trim())
                if (!ok) return false
                continue
            }
            val name = caps[i].optString("text").trim()
            if (!sameLine(name, s.optString("bus_key_name").trim()) &&
                !sameLine(name, s.optString("busname").trim())) return false
        }
        return true
    }

    /**
     * The entity.
     *
     * [current] is the capsule the trip is on; [status] the milestone (empty on a walking leg);
     * [live] what the ride says about that leg when it is a ride. [exit] is the exit 高德 named for
     * the stop the riding leg ends at, [guide] its sentence.
     */
    fun build(
        plan: JSONObject?,
        capsules: JSONArray,
        card: JSONObject?,
        current: Int,
        status: String,
        live: Live?,
        fallback: Fallback?,
        exit: String,
        guide: String,
        id: String,
        walkNavi: JSONObject? = null,
        nextArrivals: JSONArray? = null,
        groupRemainDist: Int = -1,
        groupRemainTime: Int = -1,
        altArrivals: JSONArray? = null,
    ): JSONObject {
        val fits = fits(plan, capsules)
        val segs = if (fits) plan!!.optJSONArray("segmentlist") else null
        val bikeInSegs = fits && planIncludesBike(plan)
        val taxiInSegs = fits && planIncludesTaxi(plan)
        val navi = JSONArray()
        var ride = 0
        val n = capsules.length()
        for (i in 0 until n) {
            val c = capsules.optJSONObject(i) ?: continue
            val leg = when {
                walking(c) -> walk(c, segs, ride, i == n - 1, plan, connectSeg = null)
                cycling(c) -> {
                    val bikeSeg = if (bikeInSegs) segs?.optJSONObject(ride)?.also { ride++ } else null
                    walk(c, segs, ride, i == n - 1, plan, connectSeg = bikeSeg)
                }
                taxi(c) -> {
                    val taxiSeg = if (taxiInSegs) segs?.optJSONObject(ride)?.also { ride++ } else null
                    walk(c, segs, ride, i == n - 1, plan, connectSeg = taxiSeg)
                }
                else -> {
                    val seg = segs?.optJSONObject(ride)
                    ride++
                    if (seg != null) fromPlan(seg, c) else fromCapsule(c)
                }
            }
            leg.put("isCurrent", i == current)
            navi.put(leg)
        }
        // The legs after a ride that is a transfer: its stop is where the next ride starts.
        markTransfers(navi)
        val leg = navi.optJSONObject(current)
        if (leg != null && AmapTransitCard.busOrSubway(leg.optString("transportType"))) {
            live(leg, live, fallback, card, exit, plan != null && fits)
            if (altArrivals != null && altArrivals.length() > 0) {
                leg.put("alternatives", altArrivals)
            }
        } else if (nextArrivals != null && nextArrivals.length() > 0) {
            // Walk-to-station: attach live arrivals for the upcoming ride so the expanded card can show countdown.
            for (k in current + 1 until navi.length()) {
                val nextLeg = navi.optJSONObject(k) ?: continue
                if (AmapTransitCard.busOrSubway(nextLeg.optString("transportType"))) {
                    nextLeg.optJSONObject("on_station")
                        ?.put("waitInfo", JSONObject().put("realTime", nextArrivals))
                    break
                }
            }
        }
        // The exit named for the leg being ridden: 高德's card words when they name one, else the
        // plan's own `outport` for the stop the ride ends at. Either source can be missing - the
        // 7号线 leg of 10-05 named 「(B口)」 in its card with no outport in the plan - so both are
        // asked. AmapTransitCard.arrivalCard draws the chip even where ColorOS does not.
        val named = exit.ifEmpty { offPort(leg) }
        val epoi = if (fits) plan!!.optJSONObject("epoi") else null
        val spoi = if (fits) plan!!.optJSONObject("spoi") else null
        // Without a plan the trip's end is only named by the card for the walk to it (or the one
        // saying it has been reached); the walk to the first station names that station instead.
        val title = card?.optString("title")?.trim().orEmpty()
        val last = current == n - 1 || status == AmapTransitCard.ARRIVE_FINAL_DESTINATION
        val dest = epoi?.optString("name")?.trim().orEmpty()
            .ifEmpty { if (last) destName(title) else "" }
        val o = JSONObject()
            .put("status", status)
            .put("entityId", id)
            .put("naviInfo", navi)
            .put("originStation", spoi?.optString("name")?.trim().orEmpty())
            .put("destStation", dest)
            .put("exitName", named)
            .put("guideInfo", guide)
            .put("deepLink", card?.optString("scheme").orEmpty())
            .put("offRoute", card?.optBoolean("offRoute", false) == true)
            .put("arrived", status == AmapTransitCard.ARRIVE_FINAL_DESTINATION)
            .put("isPublic", true)
            .put("legPercent", live?.percent ?: -1.0)
        card?.let {
            if (it.has("gpsSignalStatus")) o.put("gpsSignalStatus", it.optInt("gpsSignalStatus"))
            val remainMsg = it.optString("remainMessage").trim()
            if (remainMsg.isNotEmpty()) o.put("remainMessage", remainMsg)
            val remainSec = it.optInt("pathRemainTime", -1)
            if (remainSec > 0) o.put("pathRemainTime", remainSec)
        }
        // 高德's walking navigation of the current walk, its channel 101 body (AmapTransitCard.WalkNavi).
        walkNavi?.let { o.put("walkNavi", it) }
        if (groupRemainDist >= 0) o.put("groupRemainDist", groupRemainDist)
        if (groupRemainTime >= 0) o.put("groupRemainTime", groupRemainTime)
        if (fits) {
            plan!!.optString("allLength").trim().let { if (it.isNotEmpty()) o.put("totalDistance", it) }
            plan.optString("expensetime").trim().toDoubleOrNull()?.let { o.put("totalDuration", it) }
            plan.optString("endfootlength").trim().let { if (it.isNotEmpty()) o.put("endFootLength", it) }
            plan.optString("endfoottime").trim().let { if (it.isNotEmpty()) o.put("endFootDuration", it) }
        }
        epoi?.optJSONObject("coord")?.let { c ->
            c.optString("lat").toDoubleOrNull()?.let { o.put("destLatitude", it) }
            c.optString("lon").toDoubleOrNull()?.let { o.put("destLongitude", it) }
        }
        return o
    }

    // ------------------------------------------------------------------ the legs

    /** The riding capsules, in order (excluding walks, cycling, and taxi). */
    fun rides(capsules: JSONArray?): List<JSONObject> = segmentCapsules(capsules, includeBike = false, includeTaxi = false)

    private fun segmentCapsules(
        capsules: JSONArray?,
        includeBike: Boolean,
        includeTaxi: Boolean = false,
    ): List<JSONObject> {
        val out = ArrayList<JSONObject>()
        for (i in 0 until (capsules?.length() ?: 0)) {
            val c = capsules!!.optJSONObject(i) ?: continue
            val skip = walking(c) || (!includeBike && cycling(c)) || (!includeTaxi && taxi(c))
            if (!skip) out.add(c)
        }
        return out
    }

    /** A walking capsule: the foot icon, or capsuleType 0. 「13」 on it is minutes. */
    fun walking(c: JSONObject): Boolean =
        c.optString("icon").startsWith("bus_foot") || c.optString("capsuleType").trim() == "0"

    /** A cycling capsule: bike/ride/cycle icon, capsuleType 102, or text starting with 「骑行」. */
    fun cycling(c: JSONObject): Boolean {
        val icon = c.optString("icon").trim().lowercase()
        if (icon.contains("bike") || icon.contains("ride") || icon.contains("cycle")) return true
        val capType = c.optString("capsuleType").trim()
        if (capType == AmapTransitCard.BIKE) return true
        return c.optString("text").trim().startsWith("骑行")
    }

    /** A taxi connecting capsule: taxi/car icon, capsuleType 100, or text containing 「打车」. */
    fun taxi(c: JSONObject): Boolean {
        val icon = c.optString("icon").trim().lowercase()
        if (icon.contains("taxi") || icon.contains("car")) return true
        val capType = c.optString("capsuleType").trim()
        if (capType == AmapTransitCard.TAXI) return true
        return c.optString("text").trim().contains("打车")
    }

    fun walkOrBike(c: JSONObject): Boolean = walking(c) || cycling(c)

    fun nonTransit(c: JSONObject): Boolean = walking(c) || cycling(c) || taxi(c)

    /** The walk, bike, or taxi connecting leg before ride [ride] of the plan, or after the last one. */
    private fun walk(
        c: JSONObject,
        segs: JSONArray?,
        ride: Int,
        last: Boolean,
        plan: JSONObject?,
        connectSeg: JSONObject? = null,
    ): JSONObject {
        val bike = cycling(c)
        val isTaxi = taxi(c)
        val type = when {
            isTaxi -> AmapTransitCard.TAXI
            bike -> AmapTransitCard.BIKE
            else -> AmapTransitCard.WALK
        }
        val o = JSONObject().put("transportType", type)
        if (isTaxi && connectSeg != null) {
            val onName = connectSeg.optJSONObject("on_station")?.optString("name")?.trim().orEmpty()
            val offName = connectSeg.optJSONObject("off_station")?.optString("name")?.trim().orEmpty()
            if (onName.isNotEmpty()) o.put("on_station", JSONObject().put("stationName", onName))
            if (offName.isNotEmpty()) o.put("off_station", JSONObject().put("stationName", offName))
        }
        val seg = segs?.optJSONObject(ride)
        val (rawLength, rawTime) = when {
            (bike || isTaxi) && connectSeg != null -> {
                connectSeg.optString("driverlength").trim()
                    .ifEmpty { connectSeg.optString("bikelength").trim() }
                    .ifEmpty { connectSeg.optString("footlength").trim() } to
                    connectSeg.optString("drivertime").trim()
                        .ifEmpty { connectSeg.optString("busDriveTime").trim() }
                        .ifEmpty { connectSeg.optString("biketime").trim() }
                        .ifEmpty { connectSeg.optString("busWaitTime").trim() }
                        .ifEmpty { connectSeg.optString("foottime").trim() }
            }
            seg != null -> if (bike) {
                seg.optString("bikelength").trim()
                    .ifEmpty { seg.optString("ridelength").trim() }
                    .ifEmpty { seg.optString("footlength").trim() } to
                    seg.optString("biketime").trim()
                        .ifEmpty { seg.optString("ridetime").trim() }
                        .ifEmpty { seg.optString("foottime").trim() }
            } else {
                seg.optString("footlength").trim() to seg.optString("foottime").trim()
            }
            last && segs != null -> if (bike) {
                plan!!.optString("endbikelength").trim()
                    .ifEmpty { plan.optString("endridelength").trim() }
                    .ifEmpty { plan.optString("endfootlength").trim() } to
                    plan.optString("endbiketime").trim()
                        .ifEmpty { plan.optString("endridetime").trim() }
                        .ifEmpty { plan.optString("endfoottime").trim() }
            } else {
                plan!!.optString("endfootlength").trim() to plan.optString("endfoottime").trim()
            }
            else -> "" to ""
        }
        val length = rawLength.ifEmpty { if (bike || isTaxi) parseDistanceMeters(c.optString("text")) else "" }
        val minutes = c.optString("subText").trim().toIntOrNull()
        o.put("walkingOrRideLength", length)
        o.put("walkingOrRideDuration", rawTime.ifEmpty { minutes?.let { (it * 60).toString() }.orEmpty() })
        return o
    }

    private fun parseDistanceMeters(text: String): String {
        val m = Regex("(\\d+(?:\\.\\d+)?)\\s*(公里|km|米|m)", RegexOption.IGNORE_CASE)
            .find(text.trim()) ?: return ""
        val value = m.groupValues[1].toDoubleOrNull() ?: return ""
        val unit = m.groupValues[2].lowercase()
        val meters = if (unit == "公里" || unit == "km") value * 1000.0 else value
        val rounded = kotlin.math.round(meters).toInt()
        return if (rounded > 0) rounded.toString() else ""
    }

    /** A ride, as the plan's segment has it. */
    private fun fromPlan(seg: JSONObject, capsule: JSONObject): JSONObject {
        val type = type(capsule, seg)
        val color = hexColor(seg.optString("color")).ifEmpty { capsuleColor(capsule) }
        val ends = seg.optJSONObject("driver_coord_list")
        val onSrc = seg.optJSONObject("on_station")
        val offSrc = seg.optJSONObject("off_station")
        val inportName = seg.optJSONObject("inport")?.optString("name")?.trim().orEmpty()
        val carriageTip = onSrc?.optJSONObject("carriage_info")?.optString("desc")?.trim().orEmpty()
        val openDirection = offSrc?.optString("open_direction")?.trim().orEmpty()
        val on = JSONObject()
            .put("stationName", onSrc?.optString("name")?.trim().orEmpty())
            .put("coord", coord(ends?.optJSONObject("start")))
            .put("start_time", onSrc?.optString("start_time").orEmpty())
            .put("end_time", onSrc?.optString("end_time").orEmpty())
            .put("inportName", inportName)
            .put("carriageTip", carriageTip)
        val off = JSONObject()
            .put("stationName", offSrc?.optString("name")?.trim().orEmpty())
            .put("coord", coord(ends?.optJSONObject("end")))
            .put("port_list", ports(seg.optJSONObject("outport")))
            .put("openDirection", openDirection)
        val via = JSONArray()
        val list = seg.optJSONArray("via_st_list")
        for (i in 0 until (list?.length() ?: 0)) {
            val v = list!!.optJSONObject(i) ?: continue
            via.put(JSONObject()
                .put("name", v.optString("name").trim())
                .put("coord", coord(v.optJSONObject("coord")))
                .put("isTransferStation", false))
        }
        val text = hexColor(seg.optString("line_name_color"))
        val alts = JSONArray()
        val rawAlts = seg.optJSONArray("alterlist")
        for (i in 0 until (rawAlts?.length() ?: 0)) {
            val a = rawAlts!!.optJSONObject(i) ?: continue
            val altName = a.optString("bus_key_name").trim().ifEmpty { a.optString("busname").trim() }
            if (altName.isEmpty()) continue
            alts.put(JSONObject()
                .put("busId", a.optString("busid").trim())
                .put("lineName", altName)
                .put("lineDirection", a.optString("directionName").trim())
                .put("busWaitTime", a.optString("busWaitTime").trim())
                .put("intervalDesc", a.optString("interval_desc").trim()))
        }
        return JSONObject()
            .put("transportType", type)
            .put("lineName", seg.optString("bus_key_name").trim().ifEmpty { capsule.optString("text").trim() })
            .put("lineDirection", seg.optString("directionName").trim())
            .put("lineBgColor", color)
            .put("lineTextColor", text.ifEmpty { "#FFFFFF" })
            .put("busId", seg.optString("busid").trim())
            .put("remainStations", via.length() + 1)
            .put("busTimeTag", seg.optString("bus_time_tag").trim())
            .put("busServiceDesc", seg.optString("bus_des").trim())
            .put("busWaitTime", seg.optString("busWaitTime").trim())
            .put("intervalDesc", seg.optString("interval_desc").trim())
            .put("transferType", seg.optString("transfertype").trim())
            .put("transferWalkLength", seg.optString("footlength").trim())
            .put("transferWalkDuration", seg.optString("foottime").trim())
            .put("on_station", on)
            .put("off_station", off)
            .put("via_st_list", via)
            .apply { if (alts.length() > 0) put("alternatives", alts) }
    }

    /** A ride with nothing but its capsule: the line's name, kind and colour. */
    private fun fromCapsule(c: JSONObject): JSONObject = JSONObject()
        .put("transportType", type(c, null))
        .put("lineName", c.optString("text").trim())
        .put("lineDirection", "")
        .put("lineBgColor", capsuleColor(c))
        .put("lineTextColor", "#FFFFFF")
        .put("on_station", JSONObject().put("stationName", ""))
        .put("off_station", JSONObject().put("stationName", ""))
        .put("via_st_list", JSONArray())

    /**
     * The stop a ride ends at is a transfer when another ride follows it: that is where the trip
     * changes line (高德's `is_trans` says the station is an interchange at all, which a stop the
     * trip only passes through can be too).
     */
    private fun markTransfers(navi: JSONArray) {
        for (i in 0 until navi.length()) {
            val leg = navi.optJSONObject(i) ?: continue
            if (!AmapTransitCard.transit(leg.optString("transportType"))) continue
            var later = false
            for (k in i + 1 until navi.length()) {
                if (AmapTransitCard.transit(navi.optJSONObject(k)?.optString("transportType"))) {
                    later = true
                    break
                }
            }
            leg.optJSONObject("off_station")?.put("isTransferStation", later)
        }
    }

    /** The riding leg under way: its stops left, its arrivals, the stop and exit 高德 named. */
    private fun live(leg: JSONObject, live: Live?, fallback: Fallback?, card: JSONObject?,
                     exit: String, planned: Boolean) {
        val on = leg.getJSONObject("on_station")
        val off = leg.getJSONObject("off_station")
        if (live != null) {
            leg.put("remainStations", live.remain)
            if (live.arrivals.length() > 0) on.put("waitInfo", JSONObject().put("realTime", live.arrivals))
        }
        if (leg.optString("lineDirection").isEmpty()) {
            leg.put("lineDirection", direction(card))
        }
        if (off.optString("stationName").isEmpty()) {
            off.put("stationName", alight(card))
        }
        // The exit 高德 named, kept beside the plan's own (ya.b.N matches the one by the other).
        val ports = off.optJSONArray("port_list") ?: JSONArray().also { off.put("port_list", it) }
        if (exit.isNotEmpty() && ports.length() == 0) ports.put(JSONObject().put("name", exit))
        if (planned || fallback == null) return
        // No plan: the stops seen so far stand in for the ones between, the rest left unnamed so
        // the count of stops still comes out where ColorOS's arithmetic expects it (ya.e.e).
        val firstSeen = fallback.seen.firstOrNull { it.isNotEmpty() && it != "我的位置" }
        if (on.optString("stationName").isEmpty() && firstSeen != null) {
            on.put("stationName", firstSeen)
        }
        val between = fallback.seen.drop(1).filter { it != off.optString("stationName") }
        val count = maxOf(fallback.total - 1, between.size)
        val via = JSONArray()
        for (i in 0 until count) {
            via.put(JSONObject().put("name", between.getOrElse(i) { "" }).put("isTransferStation", false))
        }
        leg.put("via_st_list", via)
    }

    /** 高德's kind of leg: the capsule's when it says bus or subway, else the plan's `bustype`. */
    private fun type(c: JSONObject, seg: JSONObject?): String {
        if (taxi(c)) return AmapTransitCard.TAXI
        when (c.optString("capsuleType").trim()) {
            "1" -> return AmapTransitCard.BUS
            "2" -> return AmapTransitCard.SUBWAY
            "100" -> return AmapTransitCard.TAXI
        }
        when (seg?.optString("bustype")?.trim()) {
            "1" -> return AmapTransitCard.BUS
            "2" -> return AmapTransitCard.SUBWAY
            "100" -> return AmapTransitCard.TAXI
        }
        val name = c.optString("text").trim()
        return if (name.endsWith("号线") || name.endsWith("线")) AmapTransitCard.SUBWAY else AmapTransitCard.BUS
    }

    /** A capsule's colour when it is one: 高德 sends tokens (@Color_...) for buses and walks. */
    private fun capsuleColor(c: JSONObject): String = hexColor(c.optString("bgColor"))

    /** Only accept real 6- or 8-digit hex colours; drop semantic tokens like @Color_Text_Brand. */
    private fun hexColor(raw: String): String {
        val s = raw.trim().removePrefix("#")
        if (s.isEmpty() || s.startsWith("@")) return ""
        if (s.length != 6 && s.length != 8) return ""
        return if (s.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) "#$s" else ""
    }

    /** The exits of the stop a ride ends at, as GaoDePtPort. */
    private fun ports(p: JSONObject?): JSONArray {
        val out = JSONArray()
        val name = p?.optString("name")?.trim().orEmpty()
        if (name.isEmpty()) return out
        out.put(JSONObject()
            .put("name", name)
            .put("shield", p!!.optString("shield").trim())
            .put("status", p.optInt("status", -1))
            .put("statusDesc", p.optString("status_desc").trim())
            .put("coord", coord(p.optJSONObject("coord"))))
        return out
    }

    /** The name of the exit the plan gives the stop [leg] ends at, 「」 when it gives none. */
    private fun offPort(leg: JSONObject?): String =
        leg?.optJSONObject("off_station")?.optJSONArray("port_list")
            ?.optJSONObject(0)?.optString("name")?.trim().orEmpty()

    /** 高德's {lon, lat} strings as the entity's {lat, lng}. */
    private fun coord(c: JSONObject?): JSONObject {
        val o = JSONObject()
        c?.optString("lat")?.toDoubleOrNull()?.let { o.put("lat", it) }
        c?.optString("lon")?.toDoubleOrNull()?.let { o.put("lng", it) }
        return o
    }

    // ------------------------------------------------------------------ the card's words

    /** 「(美的大道方向)」 -> 「美的大道方向」. */
    private fun direction(card: JSONObject?): String {
        val items = card?.optJSONArray("subTitleItems") ?: return ""
        for (i in 0 until items.length()) {
            val t = items.optJSONObject(i)?.optString("text")?.trim().orEmpty()
            if (t.contains("方向")) return t.trim('(', ')', '（', '）')
        }
        return ""
    }

    /** The stop the card's sentence names: 「3站」「后」「 · 」「南村万博」「(B口)」「出站」. */
    fun alight(card: JSONObject?): String {
        val parts = pieces(card?.optJSONArray("titleItems"))
        val sep = parts.indexOfFirst { it.contains('·') }
        if (sep >= 0) {
            val tail = parts[sep].substringAfter('·').trim()
            if (tail.isNotEmpty()) return station(tail)
            if (sep + 1 < parts.size) return station(parts[sep + 1])
        }
        for (p in parts) {
            if (isCount(p) || isExit(p) || ACTION.containsMatchIn(p) || p == "后") continue
            return station(p)
        }
        return ""
    }

    /** The exit the card names for that stop: 「(B口)」 -> 「B口」. */
    fun exit(card: JSONObject?): String {
        val parts = pieces(card?.optJSONArray("titleItems"))
        return parts.firstOrNull { isExit(it) }?.trim('(', ')', '（', '）')?.trim().orEmpty()
    }

    /** The card's sentence as one line: 「3站后·南村万博(B口)出站」. */
    fun sentence(card: JSONObject?): String =
        pieces(card?.optJSONArray("titleItems")).joinToString("").replace(" ", "")

    /** 「步行至 汕黄牛.牛肉海鲜自助」 / 「骑行至 冼村」 / 「已到达 汕黄牛.牛肉海鲜自助」 -> the place. */
    fun destName(title: String): String =
        Regex("(?:已到达|步行至|骑行至)\\s*(.+)$").find(title.trim())?.groupValues?.get(1)?.trim().orEmpty()

    private fun pieces(items: JSONArray?): List<String> {
        val out = ArrayList<String>()
        for (i in 0 until (items?.length() ?: 0)) {
            val t = items!!.optJSONObject(i)?.optString("text").orEmpty().trim()
            if (t.isNotEmpty()) out.add(t)
        }
        return out
    }

    /** 「3站」 or 「3」: a count of stops, which 高德 puts where a name could be. */
    private fun isCount(t: String): Boolean =
        t.isNotEmpty() && t.length <= 12 && (t.all { it.isDigit() } || (t.contains('站') && t.any { it.isDigit() }))

    private fun isExit(t: String): Boolean {
        if (t.length <= 2) return false
        val wrapped = (t.startsWith("(") && t.endsWith(")")) || (t.startsWith("（") && t.endsWith("）"))
        if (!wrapped) return false
        val inner = t.substring(1, t.length - 1).trim()
        return inner.contains('口') && !inner.endsWith("方向")
    }

    private val ACTION = Regex("(进站|出站|下车|换乘|上车)")

    /** 「大学城南(E口)」 -> 「大学城南」. */
    private fun station(text: String): String =
        text.replace(Regex("[(（][^)）]*[)）]"), "").trim()

    /**
     * Whether [a] and [b] name one line: 「7号线」 and 「地铁7号线(美的大道--燕山)」 do, 「1号线」 and
     * 「11号线」 do not (the character before a match must not be a digit).
     */
    fun sameLine(a: String, b: String): Boolean {
        if (a.isEmpty() || b.isEmpty()) return false
        if (a == b) return true
        return inside(b, a) || inside(a, b)
    }

    private fun inside(name: String, line: String): Boolean {
        var at = name.indexOf(line)
        while (at >= 0) {
            val end = at + line.length
            val before = at == 0 || !name[at - 1].isDigit()
            val after = end >= name.length || !name[end].isDigit()
            if (before && after) return true
            at = name.indexOf(line, at + 1)
        }
        return false
    }
}
