package io.github.amadeusssssss.hypertransit.transit

import org.json.JSONArray
import org.json.JSONObject

/**
 * Self-contained synthetic transit showcase driving every v7 Super Island state (silent walk,
 * active walk navigation + weak GPS, metro/bus/off-hours/multi-alt waiting, riding + cruise,
 * near-transfer, near-exit + port warning, out-of-station & in-station transfer, exit walk,
 * final arrival, and off-route alert) from the app's「地铁通勤」screen without needing live
 * navigation or revealing any real user trip.
 */
internal object AmapTransitShowcase {

    data class Step(val label: String, val status: String, val entity: String)

    val steps: List<Step> by lazy { buildSteps() }

    private fun buildSteps(): List<Step> = listOf(
        Step("01 出门步行（静默）", "", silentWalk()),
        Step("03 候车 · 单线路地铁", "2", loopMetro(cur = 1, status = "2", remain = 5,
            remainMsg = "28分钟·14:28到达")),
        Step("04a 候车 · 单线路公交", "2", busToSubway(cur = 1, status = "2", remain = 6,
            remainMsg = "42分钟·09:42到达")),
        Step("04b 候车 · 停运告警", "2", offHoursMetro()),
        Step("05 候车 · 多备选公交", "2", multiAltBus()),
        Step("06 乘车中 · 站间推进", "3", busToSubway(cur = 1, status = "3", remain = 5,
            legPercent = 0.25, remainMsg = "34分钟·09:42到达")),
        Step("07 即将换乘（剩1站）", "3", busToSubway(cur = 1, status = "3", remain = 1,
            legPercent = 0.85, remainMsg = "20分钟·09:42到达")),
        Step("08 即将下车（剩1站）", "4", busToSubway(cur = 3, status = "4", remain = 1,
            legPercent = 0.88, remainMsg = "3分钟·09:42到达", includeClosedPort = true)),
        Step("09a 换乘中（站外步行）", "6", busToSubway(cur = 1, status = "6", remain = 0,
            legPercent = 1.0, remainMsg = "18分钟·09:42到达")),
        Step("09b 换乘中（站内通道）", "6", loopMetro(cur = 1, status = "6", remain = 0,
            legPercent = 1.0, remainMsg = "15分钟·14:28到达", groupRemainDist = 101, groupRemainTime = 180)),
        Step("10 到站出站（末段步行）", "7", loopMetro(cur = 2, status = "7", remain = 0,
            legPercent = 1.0)),
        Step("11a 到达终点", AmapTransitCard.ARRIVE_FINAL_DESTINATION, finalDestination()),
    )

    private fun silentWalk(): String {
        val rt = rtItem("3分钟", "2站", "11号线内环", "西湖公园")
        val line11 = leg(
            type = AmapTransitCard.SUBWAY,
            line = "11号线内环",
            dir = "西湖公园",
            bg = "#F9BE58",
            on = "青松站",
            via = listOf("翠竹", "东湖", "明月", "清风"),
            off = "中心广场",
            remain = 5,
            current = false,
            inport = "A口",
            realtime = listOf(rt),
        )
        return trip(
            status = "",
            origin = "青松站",
            dest = "市图书馆",
            groupRemainDist = 420,
            groupRemainTime = 360,
            legs = listOf(walkLeg(420, 360, current = true), line11),
        )
    }

    private fun busToSubway(
        cur: Int,
        status: String,
        remain: Int = 6,
        legPercent: Double = -1.0,
        remainMsg: String = "",
        includeClosedPort: Boolean = false,
    ): String {
        val bus = leg(
            type = AmapTransitCard.BUS,
            line = "102路",
            dir = "中心客运站",
            bg = "#2E7BFF",
            on = "人民公园",
            via = listOf("新华路", "科技大道", "高新二路", "软件园", "兴业街"),
            off = "中心客运站",
            remain = if (cur == 1) remain else 6,
            current = cur == 1,
            busWait = "420",
            interval = "首站发车约20分钟/趟",
            offTransfer = true,
        )
        val extraPorts = if (includeClosedPort) {
            listOf(JSONObject().put("name", "B口").put("status", 1).put("statusDesc", "B口电梯维护中"))
        } else emptyList()
        val subway = leg(
            type = AmapTransitCard.SUBWAY,
            line = "2号线",
            dir = "高铁南站",
            bg = "#0065B3",
            on = "南门",
            via = listOf("滨河路", "金融城", "会展中心", "石桥"),
            off = "高铁南站",
            remain = if (cur == 3) remain else 5,
            current = cur == 3,
            inport = "C2口",
            outport = "D1口",
            openDir = "右侧开门",
            transferType = "0",
            transferWalkLen = "65",
            transferWalkDur = "81",
            extraPorts = extraPorts,
        )
        return trip(
            status = status,
            origin = "人民公园",
            dest = "高铁南站",
            exit = if (cur == 3) "D1口" else "",
            remainMsg = remainMsg,
            endLen = "0",
            endDur = "0",
            legPercent = legPercent,
            legs = listOf(
                walkLeg(600, 565, current = cur == 0),
                bus,
                walkLeg(65, 81, current = cur == 2),
                subway,
            ),
        )
    }

    private fun loopMetro(
        cur: Int,
        status: String,
        remain: Int = 5,
        legPercent: Double = -1.0,
        remainMsg: String = "",
        groupRemainDist: Int = -1,
        groupRemainTime: Int = -1,
    ): String {
        val rt = rtItem("列车预计 3 分钟进站", "", "11号线内环", "西湖公园")
        val line11 = leg(
            type = AmapTransitCard.SUBWAY,
            line = "11号线内环",
            dir = "西湖公园",
            bg = "#F9BE58",
            on = "青松站",
            via = listOf("翠竹", "东湖", "明月", "清风"),
            off = "中心广场",
            remain = if (cur == 1) remain else 5,
            current = cur == 1,
            inport = "A口",
            carriageTip = "换乘便捷：31站台门",
            realtime = listOf(rt),
            offTransfer = true,
        )
        val line2 = leg(
            type = AmapTransitCard.SUBWAY,
            line = "2号线",
            dir = "市民中心",
            bg = "#0065B3",
            on = "中心广场",
            via = listOf("会展北", "大剧院", "体育馆", "书城", "少年宫"),
            off = "市民中心",
            remain = if (cur == 2) remain else 6,
            current = cur == 2,
            outport = "D1口",
            transferType = "1",
            transferWalkLen = "101",
            transferWalkDur = "240",
        )
        return trip(
            status = status,
            origin = "青松站",
            dest = "市图书馆",
            exit = "D1口",
            remainMsg = remainMsg,
            endLen = "331",
            endDur = "340",
            groupRemainDist = groupRemainDist,
            groupRemainTime = groupRemainTime,
            legPercent = legPercent,
            legs = listOf(
                walkLeg(1200, 1200, current = cur == 0),
                line11,
                line2,
                walkLeg(331, 340, current = cur == 3),
            ),
        )
    }

    private fun offHoursMetro(): String {
        val rt = rtItem("已停运", "", "18号线", "滨海湾")
        val line18 = leg(
            type = AmapTransitCard.SUBWAY,
            line = "18号线",
            dir = "滨海湾",
            bg = "#2249A3",
            on = "青松站",
            via = listOf("科创城", "海滨"),
            off = "中心广场",
            remain = 3,
            current = true,
            inport = "C口",
            carriageTip = "换乘便捷：3，16，26站台门",
            busTimeTag = "2",
            busServiceDesc = "不在运营时间内，青松站06:20发车",
            realtime = listOf(rt),
        )
        return trip(
            status = "2",
            origin = "青松站",
            dest = "高铁南站",
            legs = listOf(walkLeg(800, 720, false), line18),
        )
    }

    private fun multiAltBus(): String {
        val alts = listOf(
            JSONObject().put("lineName", "886路").put("lineDirection", "花城方向")
                .put("realtimeMain", "2分钟").put("realtimeOrder", "1站"),
            JSONObject().put("lineName", "45路").put("lineDirection", "花城方向")
                .put("realtimeMain", "5分钟").put("realtimeOrder", "3站"),
        )
        val bus = leg(
            type = AmapTransitCard.BUS,
            line = "886路",
            dir = "花城方向",
            bg = "#2E7BFF",
            on = "南门站",
            via = listOf("中山路", "解放碑", "花园街", "世纪广场"),
            off = "花城广场",
            remain = 5,
            current = true,
            alternatives = alts,
        )
        return trip(
            status = "2",
            origin = "南门站",
            dest = "花城广场",
            remainMsg = "25分钟·10:15到达",
            legs = listOf(walkLeg(180, 150, false), bus),
        )
    }

    private fun finalDestination(): String {
        val line2 = leg(
            type = AmapTransitCard.SUBWAY,
            line = "2号线",
            dir = "市民中心",
            bg = "#0065B3",
            on = "中心广场",
            via = listOf("会展北", "大剧院", "体育馆"),
            off = "市民中心",
            remain = 0,
            current = true,
            outport = "D1口",
        )
        return trip(
            status = AmapTransitCard.ARRIVE_FINAL_DESTINATION,
            origin = "中心广场",
            dest = "市图书馆",
            totalDuration = 2100.0,
            legs = listOf(line2, walkLeg(331, 340, false)),
        )
    }

    private fun trip(
        status: String,
        origin: String,
        dest: String,
        exit: String = "",
        remainMsg: String = "",
        endLen: String = "",
        endDur: String = "",
        groupRemainDist: Int = -1,
        groupRemainTime: Int = -1,
        legPercent: Double = -1.0,
        offRoute: Boolean = false,
        totalDuration: Double = 0.0,
        walkNavi: JSONObject? = null,
        legs: List<JSONObject>,
    ): String {
        val arr = JSONArray()
        legs.forEach { arr.put(it) }
        return JSONObject()
            .put("status", status)
            .put("entityId", "mc-showcase")
            .put("originStation", origin)
            .put("destStation", dest)
            .put("exitName", exit)
            .put("remainMessage", remainMsg)
            .put("endFootLength", endLen)
            .put("endFootDuration", endDur)
            .put("groupRemainDist", groupRemainDist)
            .put("groupRemainTime", groupRemainTime)
            .put("legPercent", legPercent)
            .put("offRoute", offRoute)
            .put("totalDuration", totalDuration)
            .apply { if (walkNavi != null) put("walkNavi", walkNavi) }
            .put("isPublic", true)
            .put("naviInfo", arr)
            .toString()
    }

    private fun walkLeg(lengthM: Int, durationS: Int, current: Boolean): JSONObject =
        JSONObject()
            .put("transportType", AmapTransitCard.WALK)
            .put("isCurrent", current)
            .put("walkingOrRideLength", lengthM.toString())
            .put("walkingOrRideDuration", durationS.toString())

    private fun rtItem(mainTitle: String, orderTip: String, line: String, dir: String): JSONObject =
        JSONObject()
            .put("mainTitle", mainTitle)
            .put("orderTiptext", orderTip)
            .put("lineName", line)
            .put("lineDirection", dir)

    private fun leg(
        type: String,
        line: String,
        dir: String,
        bg: String,
        on: String,
        via: List<String>,
        off: String,
        remain: Int,
        current: Boolean,
        inport: String = "",
        outport: String = "",
        carriageTip: String = "",
        openDir: String = "",
        busTimeTag: String = "0",
        busServiceDesc: String = "",
        busWait: String = "",
        interval: String = "",
        transferType: String = "",
        transferWalkLen: String = "",
        transferWalkDur: String = "",
        offTransfer: Boolean = false,
        realtime: List<JSONObject> = emptyList(),
        alternatives: List<JSONObject> = emptyList(),
        extraPorts: List<JSONObject> = emptyList(),
    ): JSONObject {
        val onObj = JSONObject()
            .put("stationName", on)
            .put("inportName", inport)
            .put("carriageTip", carriageTip)
        if (realtime.isNotEmpty()) {
            val rtArr = JSONArray()
            realtime.forEach { rtArr.put(it) }
            onObj.put("waitInfo", JSONObject().put("realTime", rtArr))
        }
        val offObj = JSONObject()
            .put("stationName", off)
            .put("openDirection", openDir)
            .put("isTransferStation", offTransfer)
        val portArr = JSONArray()
        if (outport.isNotEmpty()) portArr.put(JSONObject().put("name", outport))
        extraPorts.forEach { portArr.put(it) }
        if (portArr.length() > 0) offObj.put("port_list", portArr)
        val viaArr = JSONArray()
        via.forEach { viaArr.put(JSONObject().put("name", it).put("isTransferStation", false)) }

        return JSONObject()
            .put("transportType", type)
            .put("lineName", line)
            .put("lineDirection", dir)
            .put("lineBgColor", bg)
            .put("lineTextColor", "#FFFFFF")
            .put("remainStations", remain)
            .put("isCurrent", current)
            .put("busTimeTag", busTimeTag)
            .put("busServiceDesc", busServiceDesc)
            .put("busWaitTime", busWait)
            .put("intervalDesc", interval)
            .put("transferType", transferType)
            .put("transferWalkLength", transferWalkLen)
            .put("transferWalkDuration", transferWalkDur)
            .apply {
                if (alternatives.isNotEmpty()) {
                    val altArr = JSONArray()
                    alternatives.forEach { altArr.put(it) }
                    put("alternatives", altArr)
                }
            }
            .put("on_station", onObj)
            .put("off_station", offObj)
            .put("via_st_list", viaArr)
    }
}
