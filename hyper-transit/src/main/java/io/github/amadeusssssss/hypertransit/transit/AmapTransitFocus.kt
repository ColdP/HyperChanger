package io.github.amadeusssssss.hypertransit.transit

import android.app.PendingIntent
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Icon
import android.util.LruCache
import android.util.TypedValue
import android.view.View
import android.widget.RemoteViews
import io.github.amadeusssssss.hypertransit.BuildConfig
import io.github.amadeusssssss.hypertransit.R
import java.util.Calendar
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.tan

/**
 * Presentation model, dual-mode (day/night) RemoteViews builder, multi-segment proportional track
 * renderer, and visual-state fingerprint for the HyperOS 4 Super Island transit card.
 *
 * All formatting helpers are pure Kotlin/JVM functions so they can be unit-tested without Android.
 */
internal object AmapTransitFocus {

    const val BUS_COLOR = 0xff246bff.toInt()
    private const val BUS_SOFT_WHITE_DARK = 0xffedf2fa.toInt()
    private const val BUS_SOFT_WHITE_LIGHT = 0xffe5ecf6.toInt()
    private const val BUS_TRACK_LIGHT = 0xffc4d3e8.toInt()
    private const val BUS_TEXT_NAVY = 0xff14223d.toInt()
    private const val EXIT_COLOR = 0xff2e7bff.toInt()
    private const val FLAG_COLOR = 0xff2bc48a.toInt()
    private const val ALERT_COLOR = 0xffff8a00.toInt()
    private const val TAXI_COLOR = 0xffffc107.toInt()
    private const val INK_DARK_BG = 0xffffffff.toInt()
    private const val INK_LIGHT_BG = 0xff11141a.toInt()
    private const val WARN_DARK = 0xffffb454.toInt()
    private const val WARN_LIGHT = 0xffc96a00.toInt()
    private const val DANGER_DARK = 0xffff6b6b.toInt()
    private const val DANGER_LIGHT = 0xffd93025.toInt()

    /** Whether waiting collapsed capsules show condensed countdown («7分钟») or split direction. */
    @Volatile var waitCountdownInPill: Boolean = true

    /**
     * Small LRU cache for static/semi-static badges, pills, glyphs, and CTA buttons. Lazy so the
     * pure formatting helpers below stay usable in JVM unit tests (android.jar is a stub there).
     */
    private val cache by lazy { LruCache<String, Bitmap>(24) }
    @Volatile private var cacheUsed = false

    fun clearCache() {
        if (cacheUsed) cache.evictAll()
    }

    enum class Glyph { NONE, WALK, CLOCK, DOOR, BUS }

    enum class BadgeKind { LINE, WALK, BIKE, TAXI, TURN, EXIT, FLAG, ALERT }

    enum class PillIconKind { NONE, CHIP, WALK, BIKE, TAXI, METRO, BUS, TURN, EXIT, FLAG, ALERT }

    data class PillSpec(val text: String, val color: Int, val isBus: Boolean = false)

    data class TrackSegment(
        val shortName: String,
        val color: Int,
        val stops: Int,
        val isBus: Boolean,
    )

    data class TrackSpec(
        val segments: List<TrackSegment>,
        val doneStops: Float,
        val atTransfer: Boolean,
    )

    data class Countdown(
        val icon1: Glyph = Glyph.NONE,
        val text1: String = "",
        val warn1: Boolean = false,
        val icon2: Glyph = Glyph.NONE,
        val text2: String = "",
    ) {
        val nonEmpty: Boolean get() = text1.isNotEmpty() || text2.isNotEmpty()
    }

    /** Complete, theme-independent visual state for both collapsed pill and expanded focus card. */
    data class Model(
        // Collapsed status-bar capsule
        val pillIconKind: PillIconKind = PillIconKind.NONE,
        val pillIconColor: Int = BUS_COLOR,
        val pillLeftChip: String = "",
        val pillLeftChipColor: Int = BUS_COLOR,
        val pillLeftChipBus: Boolean = false,
        val pillLeftText: String = "",
        val pillRightText: String = "",
        val pillTurnIcon: Int = 0,

        // Expanded card left 48dp icon
        val badgeKind: BadgeKind = BadgeKind.LINE,
        val iconMain: String = "",
        val iconSub: String = "",
        val iconColor: Int = BUS_COLOR,
        val iconBus: Boolean = false,
        val turnIcon: Int = 0,

        // Line 1: prefix + main title + optional exit pill + top-right ETA
        val prefix: String = "",
        val title: String = "",
        val titlePill: PillSpec? = null,
        val eta: String = "",

        // Line 2: optional mini icon + pre text + optional inline pill + post text
        val contentIcon: Glyph = Glyph.NONE,
        val contentPre: String = "",
        val contentPill: PillSpec? = null,
        val contentPost: String = "",
        val contentWarn: Boolean = false,
        val contentDanger: Boolean = false,

        // Line 3: optional metadata row (pure text, no mini icons)
        val subIcon1: Glyph = Glyph.NONE,
        val subText1: String = "",
        val subWarn1: Boolean = false,
        val subIcon2: Glyph = Glyph.NONE,
        val subText2: String = "",

        // Optional 36dp walk-navigation CTA button
        val actionButton: String = "",

        // Optional multi-segment proportional track (22dp minimalist Plan 1)
        val track: TrackSpec? = null,

        // Optional full-width footer strip (upcoming transit on walk / 2nd bus alternative)
        val footerPill: PillSpec? = null,
        val footerDir: String = "",
        val footerCountdown: Countdown? = null,
    ) {
        val pillLeftWalker: Boolean get() = pillIconKind == PillIconKind.WALK || pillIconKind == PillIconKind.BIKE || pillIconKind == PillIconKind.TAXI
        val iconWalker: Boolean get() = badgeKind == BadgeKind.WALK || badgeKind == BadgeKind.BIKE || badgeKind == BadgeKind.TAXI

        /** Compact single-line summary of capsule + 3 card lines for ADB log inspection. */
        fun summary(): String {
            val pillLeft = listOf(pillLeftChip, pillLeftText).filter { it.isNotEmpty() }.joinToString(" ")
            val pill = if (pillLeft.isNotEmpty() || pillRightText.isNotEmpty()) {
                "pill=[$pillLeft | $pillRightText]"
            } else ""
            val l1Body = buildString {
                if (prefix.isNotEmpty()) append(prefix).append(' ')
                append(title)
                if (titlePill != null && titlePill.text.isNotEmpty()) append(" [").append(titlePill.text).append(']')
                if (eta.isNotEmpty()) append(" eta=").append(eta)
            }.trim()
            val l1 = if (l1Body.isNotEmpty()) "L1=[$l1Body]" else ""
            val l2Body = listOf(contentPre, contentPill?.text.orEmpty(), contentPost)
                .filter { it.isNotEmpty() }.joinToString(" ")
            val l2 = if (l2Body.isNotEmpty()) "L2=[$l2Body]" else ""
            val l3Parts = listOf(subText1, subText2).filter { it.isNotEmpty() }
            val l3 = if (l3Parts.isNotEmpty()) "L3=[${l3Parts.joinToString(" / ")}]" else ""
            val footerParts = listOf(
                footerPill?.text.orEmpty(),
                footerDir,
                footerCountdown?.text1.orEmpty(),
                footerCountdown?.text2.orEmpty(),
            ).filter { it.isNotEmpty() }
            val footer = if (footerParts.isNotEmpty()) "footer=[${footerParts.joinToString(" ")}]" else ""
            return listOf(pill, l1, l2, l3, footer).filter { it.isNotEmpty() }.joinToString(" ")
        }

        /**
         * Stable visual fingerprint for skipping redundant Bitmap draws & NotificationManager IPC.
         * Track progress is quantized to 2% steps so minor GPS jitter never triggers a redraw.
         */
        fun fingerprint(): String {
            val totalStops = track?.segments?.sumOf { it.stops }?.coerceAtLeast(1) ?: 1
            val quantizedTrack = track?.let {
                val pctStep = ((it.doneStops / totalStops) * 50f).roundToInt()
                "${it.segments.joinToString(",") { s -> "${s.shortName}:${s.stops}:${s.color}:${s.isBus}" }}|$pctStep|${it.atTransfer}"
            }.orEmpty()
            return listOf(
                pillIconKind, pillIconColor, pillLeftChip, pillLeftChipColor, pillLeftChipBus,
                pillLeftText, pillRightText, pillTurnIcon,
                badgeKind, iconMain, iconSub, iconColor, iconBus, turnIcon,
                prefix, title, titlePill, eta,
                contentIcon, contentPre, contentPill, contentPost, contentWarn, contentDanger,
                subIcon1, subText1, subWarn1, subIcon2, subText2,
                actionButton, quantizedTrack,
                footerPill, footerDir, footerCountdown,
            ).joinToString("|")
        }
    }

    // ------------------------------------------------------------------ pure formatting helpers

    /** Unified short line label: strips 「地铁」 prefix and 「号线」/「线」/「路」 suffix, keeps 内环/外环. */
    fun shortLineChip(lineName: String, isBus: Boolean): String {
        var s = lineName.trim()
        if (s.isEmpty()) return ""
        if (s.startsWith("地铁")) s = s.removePrefix("地铁").trim()
        if (isBus) {
            return if (s.endsWith("路") && s.length > 1) s.dropLast(1) else s
        }
        val loopSuffix = when {
            s.endsWith("内环") -> "内环"
            s.endsWith("外环") -> "外环"
            else -> ""
        }
        if (loopSuffix.isNotEmpty()) {
            val base = s.removeSuffix(loopSuffix).removeSuffix("号线").removeSuffix("线").trim()
            return base + loopSuffix
        }
        return when {
            s.endsWith("号线") && s.length > 2 -> s.removeSuffix("号线")
            s.endsWith("线") && s.length > 1 -> s.removeSuffix("线")
            else -> s
        }
    }

    /** Splits 「11内环」 into ("11", "内环") for the 2-line 48dp expanded badge. */
    fun splitLoopBadge(shortChip: String): Pair<String, String> = when {
        shortChip.endsWith("内环") && shortChip.length > 2 -> shortChip.removeSuffix("内环") to "内环"
        shortChip.endsWith("外环") && shortChip.length > 2 -> shortChip.removeSuffix("外环") to "外环"
        else -> shortChip to ""
    }

    /** Splits bus express/branch/special suffixes for 48dp 2-line badge; delegates metro to [splitLoopBadge]. */
    internal fun splitLineBadge(shortChip: String, isBus: Boolean): Pair<String, String> {
        if (!isBus) return splitLoopBadge(shortChip)
        for (sfx in arrayOf("快线", "支线", "专线")) {
            if (shortChip.endsWith(sfx)) {
                val base = shortChip.removeSuffix(sfx).removeSuffix("路").trim()
                if (base.isNotEmpty()) return base to sfx
            }
        }
        return shortChip to ""
    }

    /** Tiered collapsed capsule chip label: e.g. 「B7路快线」 -> 「B7快」, 「11内环」 -> 「11」. */
    internal fun capsuleChipLabel(shortChip: String, isBus: Boolean): String {
        if (!isBus) return splitLoopBadge(shortChip).first
        val (main, sub) = splitLineBadge(shortChip, true)
        return if (sub.isNotEmpty()) main + sub.first() else shortChip
    }

    private val NORMAL_PORT_STATUS = setOf("正常", "开放", "正常开放", "通行正常")

    /** Returns true for positive/normal port status descriptions that should not trigger red L3 alerts. */
    internal fun isNormalPortStatus(desc: String): Boolean = desc.trim() in NORMAL_PORT_STATUS

    /** Station name with optional subway entrance: 「青松站」 + 「C口」 -> 「青松站(C口)」. */
    fun stationWithPort(station: String, port: String): String {
        val s = station.trim()
        val p = port.trim().trim('(', ')', '（', '）')
        if (s.isEmpty()) return p
        if (p.isEmpty() || s.contains(p)) return s
        return "$s($p)"
    }

    /** Compact station+port for narrow capsules: 「南门」+「C2口」->「南门·C2」, 「青松站」+「北口」->「青松站·北口」. */
    fun stationWithPortCompact(station: String, port: String): String {
        val s = station.trim()
        val rawPort = port.trim().trim('(', ')', '（', '）')
        if (s.isEmpty()) return rawPort
        if (rawPort.isEmpty()) return s
        val bareStation = s.replace(Regex("[（(]${Regex.escape(rawPort)}[）)]$"), "").trim()
        if (bareStation.contains(rawPort)) return bareStation
        val compactPort = if (Regex("^[A-Za-z][A-Za-z0-9]*口$").matches(rawPort)) {
            rawPort.dropLast(1)
        } else {
            rawPort
        }
        return "$bareStation·$compactPort"
    }

    /** Rejects misparsed direction strings such as 「西湖方向」 when extracting station exit. */
    fun cleanExit(raw: String): String {
        val s = raw.trim().trim('(', ')', '（', '）').trim()
        if (s.isEmpty() || s.endsWith("方向")) return ""
        return s
    }

    /** Extracts 「00:52到达」 from remainMessage or computes from pathRemainTime seconds. */
    fun extractEta(remainMessage: String, pathRemainTime: Int, nowMs: Long = System.currentTimeMillis()): String {
        val m = Regex("(\\d{1,2}:\\d{2})\\s*到达").find(remainMessage)
        if (m != null) return m.groupValues[1] + "到达"
        if (pathRemainTime <= 0) return ""
        val cal = Calendar.getInstance().apply { timeInMillis = nowMs + pathRemainTime * 1000L }
        return String.format(Locale.ROOT, "%02d:%02d到达",
            cal.get(Calendar.HOUR_OF_DAY), cal.get(Calendar.MINUTE))
    }

    /** Formats walking distance & time with unified middle-dot syntax: 「步行 600米 · 约10分钟」. */
    fun formatWalk(metres: Int, seconds: Int, prefix: String = ""): String {
        val d = formatDistance(metres)
        val t = formatApproxMinutes(seconds)
        val body = when {
            d.isNotEmpty() && t.isNotEmpty() -> "$d · $t"
            d.isNotEmpty() -> d
            else -> t
        }
        if (body.isEmpty()) return ""
        return if (prefix.isEmpty()) body else "$prefix $body"
    }

    /** Quantizes live walking metres (5m steps below 50m, 10m steps above) to prevent pill jitter. */
    fun quantizeWalkDistance(metres: Int): Int {
        if (metres <= 0) return 0
        return if (metres < 50) ((metres + 2) / 5) * 5 else ((metres + 5) / 10) * 10
    }

    /** Unified direction copy across capsule & expanded card: always 「往XX」 without 「开往」/「方向」. */
    fun formatDirection(raw: String): String = AmapTransitCard.x(raw)

    fun formatDistance(metres: Int): String {
        if (metres <= 0) return ""
        if (metres < 1000) return "${metres}米"
        val km = metres / 1000.0
        val v = if (km % 1.0 == 0.0) km.toInt().toString() else String.format(Locale.ROOT, "%.1f", km)
        return "${v}公里"
    }

    fun formatApproxMinutes(seconds: Int): String {
        if (seconds <= 0) return ""
        val m = max(1, ceil(seconds / 60.0).toInt())
        return if (m < 60) "约${m}分钟" else {
            val h = m / 60
            val r = m % 60
            if (r > 0) "约${h}小时${r}分钟" else "约${h}小时"
        }
    }

    /** Strips verbose prefix from Amap carriage tip while keeping raw door text: 「31站台门」. */
    fun cleanDoorTip(raw: String): String {
        val s = raw.trim()
        if (s.isEmpty()) return ""
        return s.replace(Regex("^(?:换乘便捷|便捷换乘|推荐车厢)[：:\\s]*"), "")
            .replace('，', ',')
            .trim()
    }

    /** Compacts 「首站发车约20分钟/趟」 -> 「约20分/趟」 or 「约20分钟/趟」. */
    fun cleanInterval(raw: String, compact: Boolean): String {
        val s = raw.trim().replace(Regex("^首站发车"), "")
        if (s.isEmpty()) return ""
        return if (compact) s.replace("分钟/趟", "分/趟") else s
    }

    /** Builds countdown metadata for a waiting or upcoming riding leg (never prepends 「预计」). */
    fun countdownFor(leg: AmapTransitCard.Leg, compact: Boolean = false): Countdown {
        val isBus = AmapTransitCard.bus(leg.type)
        val firstRt = leg.realtime.firstOrNull()
        val rtMain = firstRt?.mainTitle?.trim().orEmpty()
        val rtOrder = firstRt?.orderTip?.trim().orEmpty()

        // 1. Off-hours / suspended service
        val suspended = leg.busTimeTag.trim() == "2" || rtMain.contains("停运") || leg.busServiceDesc.contains("不在运营")
        if (suspended) {
            val firstTime = Regex("(\\d{2}:\\d{2})").find(leg.busServiceDesc)?.groupValues?.get(1)
                ?: leg.startTime.trim()
            val label = when {
                firstTime.isNotEmpty() && compact -> "已停运 · 首$firstTime"
                firstTime.isNotEmpty() -> "已停运(首$firstTime)"
                else -> "已停运"
            }
            return Countdown(icon1 = Glyph.NONE, text1 = label, warn1 = true)
        }

        // 2. Live realtime arrival (ignore bare numeric Amap status codes such as "400")
        if (rtMain.isNotEmpty() && !rtMain.all { it.isDigit() }) {
            val min = Regex("(\\d+)\\s*分钟").find(rtMain)?.groupValues?.get(1)
            val stripped = rtMain.replace(Regex("^(?:列车预计|预计|约)\\s*"), "").trim()
            val timeText = when {
                min != null -> "${min}分钟"
                stripped.contains("即将进站") -> "即将进站"
                stripped.contains("即将到站") -> "即将到站"
                stripped == "即将" -> if (isBus) "即将到站" else "即将进站"
                else -> stripped.replace("进站", "").trim().ifEmpty { stripped }
            }
            if (isBus && rtOrder.isNotEmpty()) {
                val stopsText = if (rtOrder.startsWith("距")) rtOrder else "距$rtOrder"
                return Countdown(text1 = timeText, text2 = stopsText)
            }
            return Countdown(text1 = timeText)
        }

        // 3. Bus fallback: busWaitTime (seconds) + interval_desc (never 「预计」)
        val waitSec = leg.busWaitTime.trim().toDoubleOrNull()?.roundToInt() ?: 0
        val interval = cleanInterval(leg.intervalDesc, compact)
        if (waitSec > 0) {
            val mins = max(1, ceil(waitSec / 60.0).toInt())
            return Countdown(text1 = "${mins}分钟", text2 = interval)
        }
        if (interval.isNotEmpty()) {
            return Countdown(text1 = interval)
        }

        // 4. Service hours fallback
        val st = leg.startTime.trim()
        val et = leg.endTime.trim()
        val hours = when {
            st.isNotEmpty() && et.isNotEmpty() -> "首$st 末$et"
            st.isNotEmpty() -> "首$st"
            else -> ""
        }
        return if (hours.isNotEmpty()) Countdown(text1 = hours) else Countdown()
    }

    /** Luminance-based foreground colour on solid subway/pill backgrounds. */
    fun fgFor(bg: Int): Int =
        if (luminance(bg) > 0.65) 0xff14161a.toInt() else 0xffffffff.toInt()

    /** Perceived luminance 0..1, pure bit math (no android.graphics.Color, JVM-testable). */
    fun luminance(c: Int): Double {
        val r = (c shr 16) and 0xff
        val g = (c shr 8) and 0xff
        val b = c and 0xff
        return (0.299 * r + 0.587 * g + 0.114 * b) / 255.0
    }

    /**
     * Keeps the line's authentic hue (H) & saturation (S), clamping perceptual lightness (L) so
     * segment-centered track labels achieve WCAG AA contrast on both dark and light card surfaces.
     */
    fun readableLineText(color: Int, dark: Boolean): Int {
        val r = ((color shr 16) and 0xff) / 255f
        val g = ((color shr 8) and 0xff) / 255f
        val b = (color and 0xff) / 255f
        val mx = max(r, max(g, b))
        val mn = min(r, min(g, b))
        var h = 0f
        var s = 0f
        var l = (mx + mn) / 2f
        if (mx != mn) {
            val d = mx - mn
            s = if (l > 0.5f) d / (2f - mx - mn) else d / (mx + mn)
            h = when (mx) {
                r -> (g - b) / d + (if (g < b) 6f else 0f)
                g -> (b - r) / d + 2f
                else -> (r - g) / d + 4f
            } * 60f
        }
        val isYellowLime = h in 35f..115f
        if (dark) {
            val minL = if (isYellowLime) 0.58f else 0.74f
            l = max(l, minL)
            s = s.coerceIn(0.72f, 0.96f)
        } else {
            val maxL = if (isYellowLime) 0.33f else 0.40f
            l = min(l, maxL)
            s = s.coerceIn(0.75f, 0.96f)
        }
        return hslToColor(h, s, l)
    }

    private fun hslToColor(h: Float, s: Float, l: Float): Int {
        val c = (1f - kotlin.math.abs(2f * l - 1f)) * s
        val x = c * (1f - kotlin.math.abs((h / 60f) % 2f - 1f))
        val m = l - c / 2f
        val (r1, g1, b1) = when {
            h < 60f -> Triple(c, x, 0f)
            h < 120f -> Triple(x, c, 0f)
            h < 180f -> Triple(0f, c, x)
            h < 240f -> Triple(0f, x, c)
            h < 300f -> Triple(x, 0f, c)
            else -> Triple(c, 0f, x)
        }
        val r = ((r1 + m) * 255f).roundToInt().coerceIn(0, 255)
        val g = ((g1 + m) * 255f).roundToInt().coerceIn(0, 255)
        val b = ((b1 + m) * 255f).roundToInt().coerceIn(0, 255)
        return (0xff shl 24) or (r shl 16) or (g shl 8) or b
    }

    // ------------------------------------------------------------------ model construction

    /**
     * Builds the v6 presentation [Model] from [trip] & [card] across all 11 transit stages
     * (including active walk navigation, final destination, and off-route alerts).
     */
    fun modelOf(
        trip: AmapTransitCard.Trip,
        card: AmapTransitCard.Card,
        nowMs: Long = System.currentTimeMillis(),
        cruisePill: Boolean = false,
        transferArriving: Boolean = false,
    ): Model? {
        val etaRaw = extractEta(trip.remainMessage, trip.pathRemainTime, nowMs)
        return when (card.kind) {
            AmapTransitCard.Card.KIND_WALK -> buildWalk(trip, card)
            AmapTransitCard.Card.KIND_WALK_NAVI -> buildWalkNavi(trip, card)
            AmapTransitCard.Card.KIND_WAITING -> buildWaiting(trip, card, etaRaw)
            AmapTransitCard.Card.KIND_RIDING -> buildRiding(trip, card, etaRaw, cruisePill)
            AmapTransitCard.Card.KIND_TRANSFER -> buildTransfer(trip, card, etaRaw, transferArriving)
            AmapTransitCard.Card.KIND_ARRIVAL -> buildArrival(trip, card)
            AmapTransitCard.Card.KIND_FINAL -> buildFinal(trip, card)
            AmapTransitCard.Card.KIND_OFF_ROUTE -> buildOffRoute(card)
            else -> null
        }
    }

    private fun lineColor(leg: AmapTransitCard.Leg?): Int {
        if (leg == null) return BUS_COLOR
        if (AmapTransitCard.bus(leg.type)) return BUS_COLOR
        return AmapTransitCard.color(AmapTransitCard.L(leg.lineBg))
    }

    private fun nextTransitLeg(trip: AmapTransitCard.Trip, fromIdx: Int): AmapTransitCard.Leg? {
        for (i in fromIdx + 1 until trip.navi.size) {
            val l = trip.navi[i]
            if (AmapTransitCard.transit(l.type) && l.lineName.trim().isNotEmpty()) return l
        }
        return null
    }

    private fun nextTaxiLeg(trip: AmapTransitCard.Trip, fromIdx: Int): AmapTransitCard.Leg? {
        for (i in fromIdx + 1 until trip.navi.size) {
            val l = trip.navi[i]
            if (AmapTransitCard.TAXI == l.type.trim()) return l
            if (AmapTransitCard.transit(l.type)) return null
        }
        return null
    }

    private fun buildWalk(trip: AmapTransitCard.Trip, card: AmapTransitCard.Card): Model {
        val idx = trip.currentIndex()
        val cur = trip.current
        val isBike = cur != null && AmapTransitCard.BIKE == cur.type.trim()
        val isTaxi = cur != null && AmapTransitCard.TAXI == cur.type.trim()
        val mode = when {
            isTaxi -> "打车"
            isBike -> "骑行"
            else -> "步行"
        }
        val next = if (idx >= 0) nextTransitLeg(trip, idx) else null
        val target = if (next != null) {
            stationWithPort(next.onName, if (AmapTransitCard.subway(next.type)) next.inportName else "")
                .ifEmpty { card.rightWhite.trim() }
        } else {
            cur?.offName?.trim().orEmpty()
                .ifEmpty { trip.destStation.trim() }
                .ifEmpty { card.rightWhite.trim() }
        }
        val pillTarget = if (next != null) {
            stationWithPortCompact(next.onName, if (AmapTransitCard.subway(next.type)) next.inportName else "")
                .ifEmpty { card.rightWhite.trim() }
        } else {
            target
        }
        val rawLen = if (trip.groupRemainDist > 0) trip.groupRemainDist
            else (cur?.walkLength?.trim()?.toDoubleOrNull()?.roundToInt() ?: 0)
        val len = quantizeWalkDistance(rawLen)
        val dur = if (trip.groupRemainTime > 0) trip.groupRemainTime
            else (cur?.walkDuration?.trim()?.toDoubleOrNull()?.roundToInt() ?: 0)
        val walkText = formatWalk(len, dur).ifEmpty { card.lockSubtitle }
        val nextBus = next != null && AmapTransitCard.bus(next.type)
        val footerPill = next?.let {
            val chipLabel = if (nextBus) shortLineChip(it.lineName, true) else it.lineName.trim()
            PillSpec(chipLabel, lineColor(it), nextBus)
        }
        val footerDir = next?.let { formatDirection(it.lineDirection) }.orEmpty()
        val footerCountdown = next?.let { countdownFor(it, compact = true) }?.takeIf { it.nonEmpty }

        return Model(
            pillIconKind = when {
                isTaxi -> PillIconKind.TAXI
                isBike -> PillIconKind.BIKE
                else -> PillIconKind.WALK
            },
            pillIconColor = if (isTaxi) TAXI_COLOR else BUS_COLOR,
            pillLeftText = "${mode}至",
            pillRightText = pillTarget,
            badgeKind = when {
                isTaxi -> BadgeKind.TAXI
                isBike -> BadgeKind.BIKE
                else -> BadgeKind.WALK
            },
            iconColor = if (isTaxi) TAXI_COLOR else BUS_COLOR,
            prefix = "${mode}至",
            title = target,
            eta = "",
            contentPre = walkText,
            actionButton = if (isTaxi) "" else card.button.ifEmpty { "${mode}导航" },
            footerPill = footerPill,
            footerDir = footerDir,
            footerCountdown = footerCountdown,
        )
    }

    private fun buildWalkNavi(trip: AmapTransitCard.Trip, card: AmapTransitCard.Card): Model {
        val w = trip.walkNavi
        val isBike = (w?.bike == true) || (trip.current != null && AmapTransitCard.BIKE == trip.current.type.trim())
        val mode = if (isBike) "骑行" else "步行"
        val weakGps = w?.gpsSignalStatus != null && w.gpsSignalStatus == 0
        val remainDist = quantizeWalkDistance(w?.routeRemain ?: w?.remainLength ?: 0)
        val remainTime = w?.routeRemainTime ?: 0
        val remainStr = formatWalk(remainDist, remainTime, "剩余")
        val stepDist = formatDistance(w?.remainLength ?: 0)
        val first = w?.firstDesc?.trim().orEmpty()
        val second = w?.secondDesc?.trim().orEmpty()
        val (turnPre, turnAction) = if (second.isEmpty() && first.contains('#')) {
            first.substringBefore('#').trim() to first.substringAfter('#').trim()
        } else {
            val m = Regex("^(\\d+\\s*[米公里mkm]+后)\\s*(.+)$").find(first)
            if (m != null) m.groupValues[1].replace(" ", "") to m.groupValues[2].trim()
            else "" to first.ifEmpty { card.primary.ifEmpty { "${mode}导航" } }
        }
        val target = run {
            val idx = trip.currentIndex()
            val next = if (idx >= 0) nextTransitLeg(trip, idx) else null
            if (next != null) stationWithPort(next.onName, if (AmapTransitCard.subway(next.type)) next.inportName else "")
            else trip.destStation.trim().ifEmpty { "目的地" }
        }
        val etaStr = w?.etaDesc?.trim().orEmpty().let {
            if (it.isNotEmpty() && !it.endsWith("到达") && Regex("\\d{1,2}:\\d{2}").matches(it)) "${it}到达" else it
        }
        val turnCode = w?.icon ?: 0

        return if (weakGps) {
            Model(
                pillIconKind = PillIconKind.TURN,
                pillIconColor = BUS_COLOR,
                pillLeftText = "${mode}至",
                pillRightText = target,
                pillTurnIcon = turnCode,
                badgeKind = if (isBike) BadgeKind.BIKE else BadgeKind.WALK,
                iconColor = BUS_COLOR,
                prefix = "${mode}至",
                title = target,
                eta = etaStr,
                contentPre = "信号弱，请${mode}到开阔地带",
                contentWarn = true,
                subText1 = remainStr,
            )
        } else {
            Model(
                pillIconKind = PillIconKind.TURN,
                pillIconColor = BUS_COLOR,
                pillLeftText = stepDist.ifEmpty { mode },
                pillRightText = turnAction,
                pillTurnIcon = turnCode,
                badgeKind = BadgeKind.TURN,
                iconColor = BUS_COLOR,
                turnIcon = turnCode,
                prefix = turnPre,
                title = turnAction,
                eta = etaStr,
                contentPre = second,
                subText1 = remainStr,
            )
        }
    }

    /** Drops leading 「往」 when bare destination is 5+ chars so waiting capsule halves balance. */
    fun pillDirection(dir: String): String {
        val bare = dir.trim().removePrefix("往").trim()
        if (bare.isEmpty()) return dir.trim()
        return if (bare.length >= 5) bare else "往$bare"
    }

    private fun shortWaitPill(cd: Countdown): String {
        if (cd.warn1) return "已停运"
        Regex("(\\d+)\\s*分钟").find(cd.text1)?.groupValues?.get(1)?.let { return "${it}分钟" }
        if (cd.text1.contains("进站")) return "即将进站"
        if (cd.text1.contains("到站")) return "即将到站"
        return "候车中"
    }

    private fun countdownForAlt(alt: AmapTransitCard.AltLine): Countdown {
        val main = alt.realtimeMain.trim()
        val order = alt.realtimeOrder.trim()
        if (main.isNotEmpty() && !main.all { it.isDigit() }) {
            val min = Regex("(\\d+)\\s*分钟").find(main)?.groupValues?.get(1)
            val stripped = main.replace(Regex("^(?:列车预计|预计|约)\\s*"), "").trim()
            val t1 = when {
                min != null -> "${min}分钟"
                stripped.contains("即将到站") -> "即将到站"
                stripped.contains("即将进站") -> "即将进站"
                stripped == "即将" -> "即将到站"
                else -> stripped.replace("进站", "").trim().ifEmpty { stripped }
            }
            val t2 = if (order.isNotEmpty()) (if (order.startsWith("距")) order else "距$order") else ""
            return Countdown(text1 = t1, text2 = t2)
        }
        val waitSec = alt.busWaitTime.trim().toDoubleOrNull()?.roundToInt() ?: 0
        val interval = cleanInterval(alt.intervalDesc, compact = true)
        if (waitSec > 0) {
            return Countdown(text1 = "${max(1, ceil(waitSec / 60.0).toInt())}分钟", text2 = interval)
        }
        return if (interval.isNotEmpty()) Countdown(text1 = interval) else Countdown()
    }

    private fun buildWaiting(trip: AmapTransitCard.Trip, card: AmapTransitCard.Card, eta: String): Model {
        val cur = trip.current ?: return Model(title = card.primary)
        val isBus = AmapTransitCard.bus(cur.type)
        val color = lineColor(cur)
        val alts = if (isBus) cur.alternatives else emptyList()
        val primaryAlt = alts.firstOrNull()
        val activeLineName = primaryAlt?.lineName?.trim().orEmpty().ifEmpty { cur.lineName }
        val chip = shortLineChip(activeLineName, isBus)
        val chipPill = capsuleChipLabel(chip, isBus)
        val (badgeMain, badgeSub) = splitLineBadge(chip, isBus)
        val station = stationWithPort(cur.onName.ifEmpty { card.primary }, if (!isBus) cur.inportName else "")
        val dirRaw = primaryAlt?.lineDirection?.trim().orEmpty().ifEmpty { cur.lineDirection }
        val dir = formatDirection(dirRaw).ifEmpty { formatDirection(card.direction) }
        val cd = if (primaryAlt != null) countdownForAlt(primaryAlt) else countdownFor(cur, compact = false)
        val door = if (!isBus) cleanDoorTip(cur.carriageTip) else ""

        val bareDir = dir.removePrefix("往").trim().ifEmpty { dir }
        val (pillLeftText, pillRightText) = when {
            cd.warn1 -> "已停运" to pillDirection(dir)
            waitCountdownInPill -> shortWaitPill(cd) to pillDirection(dir)
            else -> "往" to bareDir
        }

        val subText2 = if (door.isNotEmpty()) door else cd.text2
        val secondAlt = alts.getOrNull(1)
        val footerPill = secondAlt?.let {
            PillSpec(shortLineChip(it.lineName, true), BUS_COLOR, true)
        }
        val footerDir = secondAlt?.let { formatDirection(it.lineDirection) }.orEmpty()
        val footerCd = secondAlt?.let { countdownForAlt(it) }?.takeIf { it.nonEmpty }

        return Model(
            pillIconKind = PillIconKind.CHIP,
            pillLeftChip = chipPill,
            pillLeftChipColor = color,
            pillLeftChipBus = isBus,
            pillLeftText = pillLeftText,
            pillRightText = pillRightText,
            badgeKind = BadgeKind.LINE,
            iconMain = badgeMain,
            iconSub = badgeSub,
            iconColor = color,
            iconBus = isBus,
            title = station,
            eta = compactEtaIfNeeded(eta, station.length),
            contentPre = dir,
            subText1 = cd.text1,
            subWarn1 = cd.warn1,
            subText2 = subText2,
            footerPill = footerPill,
            footerDir = footerDir,
            footerCountdown = footerCd,
        )
    }

    private fun buildRiding(
        trip: AmapTransitCard.Trip,
        card: AmapTransitCard.Card,
        eta: String,
        cruisePill: Boolean = false,
    ): Model {
        val idx = trip.currentIndex()
        val cur = trip.current ?: return Model(title = card.primary)
        val next = if (idx >= 0) nextTransitLeg(trip, idx) else null
        val isBus = AmapTransitCard.bus(cur.type)
        val color = lineColor(cur)
        val chip = shortLineChip(cur.lineName, isBus)
        val (badgeMain, badgeSub) = splitLineBadge(chip, isBus)
        val remain = cur.remain ?: (cur.via.size + 1)
        val stopName = card.rightWhite.trim().ifEmpty { AmapTransitCard.e0(trip, cur, card.status) }
        val track = buildTrack(trip, cur, atTransfer = false)
        val ridePillKind = if (isBus) PillIconKind.BUS else PillIconKind.METRO

        // Case A: 1 stop left before transfer
        if (remain == 1 && next != null) {
            val nextBus = AmapTransitCard.bus(next.type)
            val nextColor = lineColor(next)
            val nextPillText = if (nextBus) shortLineChip(next.lineName, true) else next.lineName.trim()
            val nextPill = PillSpec(nextPillText, nextColor, nextBus)
            val off = cur.offName.trim().ifEmpty { stopName }
            val differentStation = next.transferType.trim() == "0" ||
                (next.onName.trim().isNotEmpty() && next.onName.trim() != off)
            val rawWalkLen = next.transferWalkLength.trim().toDoubleOrNull()?.roundToInt() ?: 0
            val walkDist = formatDistance(rawWalkLen)
            val nextBoard = stationWithPort(next.onName, if (!nextBus) next.inportName else "")
            val openDir = cur.openDirection.trim()

            return if (differentStation && nextBoard.isNotEmpty()) {
                val walkPhrase = when {
                    rawWalkLen in 1..15 -> "就近步行至"
                    walkDist.isNotEmpty() -> "步行 ${walkDist} 至"
                    else -> "步行至"
                }
                Model(
                    pillIconKind = ridePillKind,
                    pillIconColor = color,
                    pillLeftText = "即将换乘",
                    pillRightText = off,
                    badgeKind = BadgeKind.LINE,
                    iconMain = badgeMain,
                    iconSub = badgeSub,
                    iconColor = color,
                    iconBus = isBus,
                    prefix = "即将换乘",
                    title = off,
                    eta = compactEtaIfNeeded(eta, 4 + off.length),
                    contentPre = walkPhrase,
                    contentPill = nextPill,
                    contentPost = nextBoard,
                    subText1 = openDir,
                    track = track,
                )
            } else {
                Model(
                    pillIconKind = ridePillKind,
                    pillIconColor = color,
                    pillLeftText = "即将换乘",
                    pillRightText = off,
                    badgeKind = BadgeKind.LINE,
                    iconMain = badgeMain,
                    iconSub = badgeSub,
                    iconColor = color,
                    iconBus = isBus,
                    prefix = "即将换乘",
                    title = off,
                    eta = compactEtaIfNeeded(eta, 4 + off.length),
                    contentPre = "",
                    contentPill = nextPill,
                    contentPost = formatDirection(next.lineDirection),
                    subText1 = openDir,
                    track = track,
                )
            }
        }

        val totalStops = cur.via.size + 1
        val clearlyEarly = totalStops >= 3 && trip.legPercent in 0.0..0.30

        // Case B: 1 stop left before final alighting (NEXT_DESTINATION or remain == 1 with no next ride)
        if (!clearlyEarly && (remain == 1 || card.status == AmapTransitCard.NEXT_DESTINATION) && next == null) {
            val off = cur.offName.trim().ifEmpty { stopName }
            val exit = cleanExit(trip.exitName)
            val openDir = cur.openDirection.trim()
            val exitText = if (!isBus && exit.isNotEmpty()) "${exit}出站" else ""
            val contentPre = when {
                exitText.isNotEmpty() && openDir.isNotEmpty() -> "$exitText · $openDir"
                exitText.isNotEmpty() -> exitText
                openDir.isNotEmpty() -> openDir
                else -> "下一站请准备下车"
            }
            val closedPort = cur.ports.firstOrNull {
                it.status > 0 && it.statusDesc.trim().isNotEmpty() && !isNormalPortStatus(it.statusDesc)
            }
            val portWarn = closedPort?.statusDesc?.trim().orEmpty()
            return Model(
                pillIconKind = ridePillKind,
                pillIconColor = color,
                pillLeftText = "即将下车",
                pillRightText = off,
                badgeKind = BadgeKind.LINE,
                iconMain = badgeMain,
                iconSub = badgeSub,
                iconColor = color,
                iconBus = isBus,
                prefix = "即将下车",
                title = off,
                eta = compactEtaIfNeeded(eta, 4 + off.length),
                contentPre = contentPre,
                subText1 = portWarn,
                subWarn1 = portWarn.isNotEmpty(),
                track = track,
            )
        }

        // Case C: Normal riding (下一站 / 当前站) — switch collapsed pill to cruise count after delay.
        val word = if (card.status == AmapTransitCard.ARRIVE_COMMON_STATION) "当前站" else "下一站"
        val off = cur.offName.trim().ifEmpty { trip.destStation.trim() }
        val effectiveRemain = if (clearlyEarly && remain <= 1) totalStops else max(remain, 1)
        val useCruise = cruisePill && card.status == AmapTransitCard.NEXT_STATION && off.isNotEmpty()
        val (contentPre, contentPill) = if (next != null) {
            val nextBus = AmapTransitCard.bus(next.type)
            val nextPillText = if (nextBus) shortLineChip(next.lineName, true) else next.lineName.trim()
            val verb = if (off.length >= 6) "换" else "换乘"
            "${effectiveRemain}站后 ${off}$verb" to PillSpec(nextPillText, lineColor(next), nextBus)
        } else if (idx >= 0 && nextTaxiLeg(trip, idx) != null) {
            val verb = if (off.length >= 6) "换" else "换乘"
            "${effectiveRemain}站后 ${off}$verb" to PillSpec("打车", TAXI_COLOR, false)
        } else {
            val pre = if (off.isNotEmpty()) "${effectiveRemain}站后 ${off}下车" else "${effectiveRemain}站后下车"
            pre to null
        }

        return Model(
            pillIconKind = ridePillKind,
            pillIconColor = color,
            pillLeftText = if (useCruise) "${effectiveRemain}站后" else word,
            pillRightText = if (useCruise) off else stopName,
            badgeKind = BadgeKind.LINE,
            iconMain = badgeMain,
            iconSub = badgeSub,
            iconColor = color,
            iconBus = isBus,
            prefix = word,
            title = stopName,
            eta = compactEtaIfNeeded(eta, word.length + stopName.length),
            contentPre = contentPre,
            contentPill = contentPill,
            track = track,
        )
    }

    private fun buildTransfer(
        trip: AmapTransitCard.Trip,
        card: AmapTransitCard.Card,
        eta: String,
        transferArriving: Boolean = false,
    ): Model {
        val idx = trip.currentIndex()
        val cur = trip.current ?: return Model(title = card.primary)
        val next = if (idx >= 0) nextTransitLeg(trip, idx) else null
        val target = next ?: cur
        val targetBus = AmapTransitCard.bus(target.type)
        val color = lineColor(target)
        val chip = shortLineChip(target.lineName, targetBus)
        val chipPill = capsuleChipLabel(chip, targetBus)
        val (badgeMain, badgeSub) = splitLineBadge(chip, targetBus)
        val dir = formatDirection(target.lineDirection)
        val outOfStation = next != null && (next.transferType.trim() == "0" ||
            (next.onName.trim().isNotEmpty() && next.onName.trim() != cur.offName.trim()))
        val nextStation = next?.let {
            stationWithPort(it.onName, if (!targetBus) it.inportName else "")
        }.orEmpty()
        val nextStationPill = next?.let {
            stationWithPortCompact(it.onName, if (!targetBus) it.inportName else "")
        }.orEmpty()
        val liveWalk = quantizeWalkDistance(trip.groupRemainDist)
        val walkLen = next?.transferWalkLength?.trim()?.toDoubleOrNull()?.roundToInt() ?: 0
        val walkDur = next?.transferWalkDuration?.trim()?.toDoubleOrNull()?.roundToInt() ?: 0
        val effectiveDist = if (!outOfStation && liveWalk > 0) liveWalk else walkLen
        val subWalk = when {
            !outOfStation && transferArriving -> "站内换乘 · 即将到达"
            effectiveDist in 1..15 -> if (outOfStation) "就近换乘" else "同站换乘"
            !outOfStation && liveWalk > 0 -> "站内换乘 剩 ${liveWalk}米"
            else -> formatWalk(walkLen, walkDur, if (outOfStation) "站外步行" else "站内换乘")
        }
        val track = buildTrack(trip, cur, atTransfer = true)

        return if (outOfStation && nextStation.isNotEmpty()) {
            Model(
                pillIconKind = PillIconKind.CHIP,
                pillLeftChip = chipPill,
                pillLeftChipColor = color,
                pillLeftChipBus = targetBus,
                pillLeftText = "请换乘",
                pillRightText = nextStationPill,
                badgeKind = BadgeKind.LINE,
                iconMain = badgeMain,
                iconSub = badgeSub,
                iconColor = color,
                iconBus = targetBus,
                prefix = "请换乘",
                title = nextStation,
                eta = "",
                contentPre = dir,
                subText1 = subWalk,
                actionButton = "步行导航",
                track = track,
            )
        } else {
            val stop = cur.offName.trim().ifEmpty { card.primary }
            val right = dir.ifEmpty { stop }
            Model(
                pillIconKind = PillIconKind.CHIP,
                pillLeftChip = chipPill,
                pillLeftChipColor = color,
                pillLeftChipBus = targetBus,
                pillLeftText = "请换乘",
                pillRightText = right,
                badgeKind = BadgeKind.LINE,
                iconMain = badgeMain,
                iconSub = badgeSub,
                iconColor = color,
                iconBus = targetBus,
                prefix = "请换乘",
                title = stop,
                eta = compactEtaIfNeeded(eta, 3 + stop.length),
                contentPre = dir,
                subText1 = subWalk,
                track = track,
            )
        }
    }

    private fun buildArrival(trip: AmapTransitCard.Trip, card: AmapTransitCard.Card): Model {
        val cur = trip.current ?: return Model(title = card.primary)
        val isBus = AmapTransitCard.bus(cur.type)
        val stop = cur.offName.trim().ifEmpty { card.primary }
        val exit = cleanExit(trip.exitName)
        val openDir = cur.openDirection.trim()
        val liveWalk = quantizeWalkDistance(trip.groupRemainDist)
        val endLen = if (liveWalk > 0) liveWalk else (trip.endFootLength.trim().toDoubleOrNull()?.roundToInt() ?: 0)
        val endDur = if (trip.groupRemainTime > 0) trip.groupRemainTime
            else (trip.endFootDuration.trim().toDoubleOrNull()?.roundToInt() ?: 0)
        val dest = trip.destStation.trim()
        val hasExitWalk = endLen > 0 && dest.isNotEmpty()
        val hasSubwayExit = !isBus && exit.isNotEmpty()
        val pillRightText = if (hasSubwayExit) stationWithPortCompact(stop, exit) else stop
        val fixedAction = if (hasSubwayExit) "请出站" else "已到站"
        val expandedTitle = if (hasSubwayExit) stationWithPort(stop, exit) else stop

        return if (hasExitWalk) {
            Model(
                pillIconKind = PillIconKind.EXIT,
                pillIconColor = EXIT_COLOR,
                pillLeftText = fixedAction,
                pillRightText = pillRightText,
                badgeKind = BadgeKind.EXIT,
                iconColor = EXIT_COLOR,
                prefix = fixedAction,
                title = expandedTitle,
                eta = "",
                contentPre = "步行至 $dest",
                subText1 = formatWalk(endLen, endDur),
                actionButton = "步行导航",
            )
        } else {
            Model(
                pillIconKind = PillIconKind.EXIT,
                pillIconColor = EXIT_COLOR,
                pillLeftText = fixedAction,
                pillRightText = pillRightText,
                badgeKind = BadgeKind.EXIT,
                iconColor = EXIT_COLOR,
                prefix = fixedAction,
                title = expandedTitle,
                eta = "",
                contentPre = if (openDir.isNotEmpty()) openDir else "请准备下车",
            )
        }
    }

    private fun buildFinal(trip: AmapTransitCard.Trip, card: AmapTransitCard.Card): Model {
        val dest = trip.destStation.trim().ifEmpty { card.rightWhite.trim() }.ifEmpty { "目的地" }
        val dur = if (trip.totalDuration > 0) "全程约 ${AmapTransitCard.duration(trip.totalDuration.roundToInt())} · 本次行程结束"
            else "本次行程结束"
        return Model(
            pillIconKind = PillIconKind.FLAG,
            pillIconColor = FLAG_COLOR,
            pillLeftText = "已到达",
            pillRightText = dest,
            badgeKind = BadgeKind.FLAG,
            iconColor = FLAG_COLOR,
            prefix = "已到达",
            title = dest,
            contentPre = dur,
        )
    }

    private fun buildOffRoute(card: AmapTransitCard.Card): Model = Model(
        pillIconKind = PillIconKind.ALERT,
        pillIconColor = ALERT_COLOR,
        pillLeftText = "已偏航",
        pillRightText = "重新规划",
        badgeKind = BadgeKind.ALERT,
        iconColor = ALERT_COLOR,
        title = card.lockTitle.ifEmpty { "已偏航" },
        contentPre = "已偏离当前方案，点击返回高德重新规划",
        contentDanger = true,
    )

    internal fun compactEtaIfNeeded(eta: String, titleChars: Int): String {
        if (eta.isEmpty()) return ""
        return if (titleChars >= 12) eta.removeSuffix("到达") else eta
    }

    /**
     * Lockscreen bottom island copy aligned with the status-bar capsule (`pillLeftText` on line 1,
     * `pillRightText` on line 2), while keeping waiting's line 2 as full direction (`contentPre`)
     * and leaving the expanded RemoteViews card untouched.
     */
    internal fun lockscreenText(model: Model, cardKind: String): Pair<String, String> = when (cardKind) {
        AmapTransitCard.Card.KIND_WAITING -> {
            val t1 = if (model.pillLeftText.isNotEmpty() && model.pillLeftText != "往") {
                model.pillLeftText
            } else {
                model.subText1.ifEmpty { model.title }
            }
            val t2 = model.contentPre.ifEmpty { model.pillRightText }
            t1 to t2
        }
        else -> {
            val defaultTitle = listOf(model.prefix, model.title).filter { it.isNotEmpty() }.joinToString(" ")
            val defaultContent = listOf(model.contentPre, model.contentPill?.text.orEmpty(), model.contentPost)
                .filter { it.isNotEmpty() }.joinToString(" ")
            if (model.pillLeftText.isNotEmpty() || model.pillRightText.isNotEmpty()) {
                model.pillLeftText.ifEmpty { defaultTitle } to model.pillRightText.ifEmpty { defaultContent }
            } else {
                defaultTitle to defaultContent
            }
        }
    }

    private fun buildTrack(trip: AmapTransitCard.Trip, cur: AmapTransitCard.Leg, atTransfer: Boolean): TrackSpec? {
        val rideLegs = trip.navi.filter { AmapTransitCard.busOrSubway(it.type) }
        if (rideLegs.isEmpty()) return null
        val curRideIdx = rideLegs.indexOf(cur).takeIf { it >= 0 } ?: 0
        val segments = ArrayList<TrackSegment>(rideLegs.size)
        var done = 0f
        for (i in rideLegs.indices) {
            val l = rideLegs[i]
            val stops = max(1, l.via.size + 1)
            val isBus = AmapTransitCard.bus(l.type)
            val short = if (isBus) l.lineName.trim() else {
                val c = shortLineChip(l.lineName, false)
                if (c.endsWith("内环") || c.endsWith("外环") || c.any { !it.isDigit() }) c else l.lineName.trim()
            }
            segments.add(TrackSegment(short.ifEmpty { l.lineName.trim() }, lineColor(l), stops, isBus))
            when {
                i < curRideIdx -> done += stops
                i == curRideIdx -> {
                    done += if (atTransfer) {
                        stops.toFloat()
                    } else {
                        val remain = (l.remain ?: stops).coerceIn(0, stops)
                        val byStops = (stops - remain).toFloat()
                        val byPct = if (trip.legPercent in 0.0..1.0) (trip.legPercent * stops).toFloat() else -1f
                        if (byPct >= 0f) byPct.coerceIn(0.15f, stops - 0.15f)
                        else (byStops + 0.35f).coerceIn(0.15f, stops - 0.15f)
                    }
                }
            }
        }
        return TrackSpec(segments, done, atTransfer)
    }

    // ------------------------------------------------------------------ RemoteViews rendering

    fun buildCards(
        model: Model,
        openTap: PendingIntent,
        walkTap: PendingIntent?,
        nativeTurnIcon: Icon? = null,
    ): Pair<RemoteViews, RemoteViews> {
        val d = Resources.getSystem().displayMetrics.density
        return buildCard(model, openTap, walkTap, dark = false, d = d, nativeTurnIcon = nativeTurnIcon) to
            buildCard(model, openTap, walkTap, dark = true, d = d, nativeTurnIcon = nativeTurnIcon)
    }

    /**
     * Back-screen card pair. SubScreenCenter reads `miui.rear.rv` / `miui.rear.rvAOD` instead of
     * the foreground `miui.focus.*` keys, so the card must be built against a rear layout.
     */
    fun buildRearCards(
        model: Model,
        openTap: PendingIntent,
        walkTap: PendingIntent?,
        nativeTurnIcon: Icon? = null,
    ): Pair<RemoteViews, RemoteViews> {
        val d = Resources.getSystem().displayMetrics.density
        return buildCard(model, openTap, walkTap, dark = false, d = d, nativeTurnIcon = nativeTurnIcon,
            target = CardTarget.REAR) to
            buildCard(model, openTap, walkTap, dark = true, d = d, nativeTurnIcon = nativeTurnIcon,
                target = CardTarget.REAR)
    }

    internal fun shouldUseRearCenter(model: Model): Boolean =
        model.footerPill == null && !model.subWarn1

    private enum class CardTarget { FRONT, REAR }

    private fun buildCard(
        m: Model,
        openTap: PendingIntent,
        walkTap: PendingIntent?,
        dark: Boolean,
        d: Float,
        nativeTurnIcon: Icon? = null,
        target: CardTarget = CardTarget.FRONT,
    ): RemoteViews {
        val layout = when {
            target == CardTarget.FRONT -> R.layout.ht_mc_transit_focus
            shouldUseRearCenter(m) -> R.layout.ht_mc_transit_rear_center
            else -> R.layout.ht_mc_transit_rear
        }
        val rv = RemoteViews(BuildConfig.APPLICATION_ID, layout)
        val primaryInk = if (dark) INK_DARK_BG else INK_LIGHT_BG
        val prefixInk = if (dark) 0x8cffffff.toInt() else 0xff64748b.toInt()
        val contentInk = if (dark) 0xd9ffffff.toInt() else 0xff334155.toInt()
        val subInk = if (dark) 0x94ffffff.toInt() else 0xff64748b.toInt()
        val mutedInk = if (dark) 0x59ffffff.toInt() else 0xff94a3b8.toInt()
        val warnInk = if (dark) WARN_DARK else WARN_LIGHT
        val dangerInk = if (dark) DANGER_DARK else DANGER_LIGHT

        rv.setOnClickPendingIntent(R.id.mc_transit_focus_root, openTap)

        // 1. Left 48dp icon
        if (m.badgeKind == BadgeKind.TURN && nativeTurnIcon != null) {
            rv.setImageViewIcon(R.id.mc_tf_icon, nativeTurnIcon)
        } else {
            val leftBmp = if (m.badgeKind == BadgeKind.LINE) {
                cachedBadge(m.iconMain, m.iconSub, m.iconColor, m.iconBus, dark, d)
            } else {
                cachedCircleIcon(m.badgeKind, m.iconColor, 48f, m.turnIcon, d)
            }
            rv.setImageViewIcon(R.id.mc_tf_icon, Icon.createWithBitmap(leftBmp))
        }

        // 2. Line 1: prefix + title + optional exit pill + ETA
        if (m.prefix.isNotEmpty()) {
            rv.setViewVisibility(R.id.mc_tf_prefix, View.VISIBLE)
            rv.setTextViewText(R.id.mc_tf_prefix, m.prefix)
            rv.setTextColor(R.id.mc_tf_prefix, prefixInk)
        } else {
            rv.setViewVisibility(R.id.mc_tf_prefix, View.GONE)
        }
        rv.setTextViewText(R.id.mc_tf_title, m.title)
        rv.setTextColor(R.id.mc_tf_title, primaryInk)

        if (m.titlePill != null) {
            rv.setViewVisibility(R.id.mc_tf_title_pill, View.VISIBLE)
            rv.setImageViewIcon(R.id.mc_tf_title_pill, Icon.createWithBitmap(cachedPill(m.titlePill, dark, d)))
        } else {
            rv.setViewVisibility(R.id.mc_tf_title_pill, View.GONE)
        }

        if (target == CardTarget.FRONT) {
            if (m.eta.isNotEmpty() && m.actionButton.isEmpty()) {
                rv.setViewVisibility(R.id.mc_tf_eta, View.VISIBLE)
                rv.setTextViewText(R.id.mc_tf_eta, m.eta)
                rv.setTextColor(R.id.mc_tf_eta, subInk)
            } else {
                rv.setViewVisibility(R.id.mc_tf_eta, View.GONE)
            }
        }

        // 3. Line 2: content row
        val hasContent = m.contentPre.isNotEmpty() || m.contentPill != null || m.contentPost.isNotEmpty()
        rv.setViewVisibility(R.id.mc_tf_content_row, if (hasContent) View.VISIBLE else View.GONE)
        if (hasContent) {
            bindGlyph(rv, R.id.mc_tf_content_icon, m.contentIcon, contentInk, d)
            rv.setViewVisibility(R.id.mc_tf_content_pre, if (m.contentPre.isNotEmpty()) View.VISIBLE else View.GONE)
            rv.setTextViewText(R.id.mc_tf_content_pre, m.contentPre)
            val preColor = when {
                m.contentDanger -> dangerInk
                m.contentWarn -> warnInk
                else -> contentInk
            }
            rv.setTextColor(R.id.mc_tf_content_pre, preColor)
            if (m.contentPill != null) {
                rv.setViewVisibility(R.id.mc_tf_content_pill, View.VISIBLE)
                rv.setImageViewIcon(R.id.mc_tf_content_pill, Icon.createWithBitmap(cachedPill(m.contentPill, dark, d)))
            } else {
                rv.setViewVisibility(R.id.mc_tf_content_pill, View.GONE)
            }
            if (m.contentPost.isNotEmpty()) {
                rv.setViewVisibility(R.id.mc_tf_content_post, View.VISIBLE)
                rv.setTextViewText(R.id.mc_tf_content_post, m.contentPost)
                rv.setTextColor(R.id.mc_tf_content_post, contentInk)
            } else {
                rv.setViewVisibility(R.id.mc_tf_content_post, View.GONE)
            }
        }

        // 4. Line 3: optional metadata row
        val hasSub = m.subText1.isNotEmpty() || m.subText2.isNotEmpty()
        rv.setViewVisibility(R.id.mc_tf_sub_row, if (hasSub) View.VISIBLE else View.GONE)
        if (hasSub) {
            bindGlyph(rv, R.id.mc_tf_sub_icon1, m.subIcon1, subInk, d)
            rv.setTextViewText(R.id.mc_tf_sub_text1, m.subText1)
            rv.setTextColor(R.id.mc_tf_sub_text1, if (m.subWarn1) warnInk else subInk)
            val hasSecond = m.subText2.isNotEmpty()
            rv.setViewVisibility(R.id.mc_tf_sub_sep, if (m.subText1.isNotEmpty() && hasSecond) View.VISIBLE else View.GONE)
            rv.setTextColor(R.id.mc_tf_sub_sep, mutedInk)
            bindGlyph(rv, R.id.mc_tf_sub_icon2, if (hasSecond) m.subIcon2 else Glyph.NONE, subInk, d)
            rv.setViewVisibility(R.id.mc_tf_sub_text2, if (hasSecond) View.VISIBLE else View.GONE)
            if (hasSecond) {
                rv.setTextViewText(R.id.mc_tf_sub_text2, m.subText2)
                rv.setTextColor(R.id.mc_tf_sub_text2, subInk)
            }
        }

        // 5. Optional 36dp walk-navi CTA button (foreground card only)
        if (target == CardTarget.FRONT) {
            if (m.actionButton.isNotEmpty() && walkTap != null) {
                rv.setViewVisibility(R.id.mc_tf_action, View.VISIBLE)
                rv.setImageViewIcon(R.id.mc_tf_action, Icon.createWithBitmap(cachedActionButton(m.actionButton, dark, d)))
                rv.setOnClickPendingIntent(R.id.mc_tf_action, walkTap)
            } else {
                rv.setViewVisibility(R.id.mc_tf_action, View.GONE)
            }
        }

        // 6. Multi-segment proportional track
        if (m.track != null) {
            rv.setViewVisibility(R.id.mc_tf_track, View.VISIBLE)
            rv.setImageViewIcon(R.id.mc_tf_track, Icon.createWithBitmap(drawTrack(m.track, dark, d)))
        } else {
            rv.setViewVisibility(R.id.mc_tf_track, View.GONE)
        }

        // 7. Walk-to-station full-width countdown footer
        if (m.footerPill != null) {
            rv.setViewVisibility(R.id.mc_tf_footer, View.VISIBLE)
            rv.setImageViewIcon(R.id.mc_tf_footer_div, Icon.createWithBitmap(cachedDivider(dark)))
            rv.setImageViewIcon(R.id.mc_tf_footer_pill, Icon.createWithBitmap(cachedPill(m.footerPill, dark, d)))
            rv.setTextViewText(R.id.mc_tf_footer_dir, m.footerDir)
            rv.setTextColor(R.id.mc_tf_footer_dir, contentInk)
            val cd = m.footerCountdown
            if (cd != null && cd.nonEmpty) {
                bindGlyph(rv, R.id.mc_tf_footer_icon1, cd.icon1, subInk, d)
                rv.setViewVisibility(R.id.mc_tf_footer_text1, if (cd.text1.isNotEmpty()) View.VISIBLE else View.GONE)
                rv.setTextViewText(R.id.mc_tf_footer_text1, cd.text1)
                rv.setTextColor(R.id.mc_tf_footer_text1, if (cd.warn1) warnInk else subInk)
                val has2 = cd.text2.isNotEmpty()
                rv.setViewVisibility(R.id.mc_tf_footer_sep, if (cd.text1.isNotEmpty() && has2) View.VISIBLE else View.GONE)
                rv.setTextColor(R.id.mc_tf_footer_sep, mutedInk)
                bindGlyph(rv, R.id.mc_tf_footer_icon2, if (has2) cd.icon2 else Glyph.NONE, subInk, d)
                rv.setViewVisibility(R.id.mc_tf_footer_text2, if (has2) View.VISIBLE else View.GONE)
                if (has2) {
                    rv.setTextViewText(R.id.mc_tf_footer_text2, cd.text2)
                    rv.setTextColor(R.id.mc_tf_footer_text2, subInk)
                }
            } else {
                rv.setViewVisibility(R.id.mc_tf_footer_icon1, View.GONE)
                rv.setViewVisibility(R.id.mc_tf_footer_text1, View.GONE)
                rv.setViewVisibility(R.id.mc_tf_footer_sep, View.GONE)
                rv.setViewVisibility(R.id.mc_tf_footer_icon2, View.GONE)
                rv.setViewVisibility(R.id.mc_tf_footer_text2, View.GONE)
            }
        } else {
            rv.setViewVisibility(R.id.mc_tf_footer, View.GONE)
        }

        if (target == CardTarget.REAR) {
            styleRearCard(rv, m, dark, d)
        }

        return rv
    }

    private fun styleRearCard(rv: RemoteViews, m: Model, dark: Boolean, d: Float) {
        rv.setInt(
            R.id.mc_transit_focus_root,
            "setBackgroundColor",
            if (dark) 0xff141414.toInt() else 0xffffffff.toInt(),
        )
        rv.setViewVisibility(R.id.mc_tf_action, View.GONE)
        // The foreground top-right ETA has no room on the rear card; use the chip under the title.
        rv.setViewVisibility(R.id.mc_tf_eta, View.GONE)
        if (m.eta.isNotEmpty()) {
            rv.setViewVisibility(R.id.mc_tf_eta_sub, View.VISIBLE)
            rv.setTextViewText(R.id.mc_tf_eta_sub, m.eta)
            rv.setTextColor(R.id.mc_tf_eta_sub, 0xffffffff.toInt())
        } else {
            rv.setViewVisibility(R.id.mc_tf_eta_sub, View.GONE)
        }
        // No footer: let the spacer push the content block down into the rear safe area.
        rv.setViewVisibility(
            R.id.mc_tf_middle_spacer,
            if (m.footerPill == null) View.VISIBLE else View.GONE,
        )
        // Compact guidance/transfer cards without a footer get slightly larger type; warnings stay compact.
        if (m.footerPill == null && !m.subWarn1 && m.prefix.isNotEmpty() && m.subText1.isNotEmpty()) {
            rv.setViewPadding(R.id.mc_tf_content_row, 0, (16f * d).roundToInt(), 0, 0)
            rv.setViewPadding(R.id.mc_tf_sub_row, 0, (8f * d).roundToInt(), 0, 0)
            rv.setTextViewTextSize(R.id.mc_tf_content_pre, TypedValue.COMPLEX_UNIT_SP, 16f)
            rv.setTextViewTextSize(R.id.mc_tf_sub_text1, TypedValue.COMPLEX_UNIT_SP, 15f)
            rv.setTextViewTextSize(R.id.mc_tf_sub_text2, TypedValue.COMPLEX_UNIT_SP, 15f)
        }
    }

    private fun bindGlyph(rv: RemoteViews, id: Int, glyph: Glyph, color: Int, d: Float) {
        if (glyph == Glyph.NONE) {
            rv.setViewVisibility(id, View.GONE)
        } else {
            rv.setViewVisibility(id, View.VISIBLE)
            rv.setImageViewIcon(id, Icon.createWithBitmap(cachedGlyph(glyph, color, d)))
        }
    }

    // ------------------------------------------------------------------ capsule & badge bitmaps

    /** 3-segment G2 continuous corner path (MIUIX / Figma smoothing: cubic + circular arc + cubic). */
    private fun g2Path(w: Float, h: Float, r: Float, s: Float = 0.6f, inset: Float = 0f): Path {
        if (inset > 0f) {
            return g2Path(w - 2f * inset, h - 2f * inset, (r - inset).coerceAtLeast(0f), s, 0f).apply {
                offset(inset, inset)
            }
        }
        val path = Path()
        val maxR = min(w, h) / 2f
        val rr = min(r, maxR)
        if (abs(w - h) < 0.5f && rr >= maxR - 0.5f) {
            path.addOval(RectF(0f, 0f, w, h), Path.Direction.CW)
            return path
        }
        val p = min(rr * (1f + s), maxR)
        val effS = if (rr > 0f) max(0f, min(s, p / rr - 1f)) else 0f
        if (effS <= 0.02f) {
            path.addRoundRect(RectF(0f, 0f, w, h), rr, rr, Path.Direction.CW)
            return path
        }
        val alphaDeg = (90f * effS) / 2f
        val alphaRad = alphaDeg * PI / 180.0
        val sinA = sin(alphaRad).toFloat()
        val cosA = cos(alphaRad).toFloat()
        val dx1 = rr * (1f - sinA)
        val dy1 = rr * (1f - cosA)
        val l2 = rr * tan(alphaRad / 2.0).toFloat()
        val c2xOff = dx1 + l2 * cosA
        val c1xOff = p - (p - c2xOff) * 0.45f
        val sweep = 90f - 2f * alphaDeg

        path.moveTo(p, 0f)
        path.lineTo(w - p, 0f)
        path.cubicTo(w - c1xOff, 0f, w - c2xOff, 0f, w - dx1, dy1)
        path.arcTo(RectF(w - 2f * rr, 0f, w, 2f * rr), -90f + alphaDeg, sweep, false)
        path.cubicTo(w, c2xOff, w, c1xOff, w, p)
        path.lineTo(w, h - p)
        path.cubicTo(w, h - c1xOff, w, h - c2xOff, w - dy1, h - dx1)
        path.arcTo(RectF(w - 2f * rr, h - 2f * rr, w, h), alphaDeg, sweep, false)
        path.cubicTo(w - c2xOff, h, w - c1xOff, h, w - p, h)
        path.lineTo(p, h)
        path.cubicTo(c1xOff, h, c2xOff, h, dx1, h - dy1)
        path.arcTo(RectF(0f, h - 2f * rr, 2f * rr, h), 90f + alphaDeg, sweep, false)
        path.cubicTo(0f, h - c2xOff, 0f, h - c1xOff, 0f, h - p)
        path.lineTo(0f, p)
        path.cubicTo(0f, c1xOff, 0f, c2xOff, dy1, dx1)
        path.arcTo(RectF(0f, 0f, 2f * rr, 2f * rr), 180f + alphaDeg, sweep, false)
        path.cubicTo(c2xOff, 0f, c1xOff, 0f, p, 0f)
        path.close()
        return path
    }

    /** Collapsed status-bar capsule chip (always on OLED black pill; B2-2 soft white + bottom blue band for buses). */
    fun capsuleChip(text: String, bg: Int, isBus: Boolean, d: Float): Bitmap {
        val key = "chip5|$text|$bg|$isBus"
        return cached(key) {
            val h = (20f * d).roundToInt().coerceAtLeast(24)
            val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                typeface = Typeface.create("mipro-medium", Typeface.BOLD)
                textSize = 11f * d
                textScaleX = if (text.length >= 4) 0.90f else 1.0f
            }
            val tw = p.measureText(text)
            val pad = 5.5f * d
            val w = max(h.toFloat(), tw + pad * 2f).roundToInt()
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val c = Canvas(bmp)
            val chipR = if (w <= 21f * d) 10f * d else 7.8f * d
            val shape = g2Path(w.toFloat(), h.toFloat(), chipR)
            val fullRect = RectF(0f, 0f, w.toFloat(), h.toFloat())
            val bandH = if (isBus) 2.6f * d else 0f
            if (isBus) {
                c.save()
                c.clipPath(shape)
                p.style = Paint.Style.FILL
                p.color = BUS_SOFT_WHITE_DARK
                c.drawRect(fullRect, p)
                p.color = BUS_COLOR
                c.drawRect(0f, h - bandH, w.toFloat(), h.toFloat(), p)
                c.restore()
                p.color = BUS_TEXT_NAVY
            } else {
                p.style = Paint.Style.FILL
                p.color = bg
                c.drawPath(shape, p)
                p.color = fgFor(bg)
            }
            p.textAlign = Paint.Align.CENTER
            if (isBus) {
                val bounds = Rect()
                p.getTextBounds(text, 0, text.length, bounds)
                val centerY = (h - bandH) / 2f + 0.8f * d
                c.drawText(text, w / 2f, centerY - bounds.exactCenterY(), p)
            } else {
                val fm = p.fontMetrics
                c.drawText(text, w / 2f, h / 2f - (fm.ascent + fm.descent) / 2f, p)
            }
            bmp
        }
    }

    /** Circular capsule-style line chip for lockscreen bottom island and small island (`PIC`). */
    fun cachedCircleChip(text: String, bg: Int, isBus: Boolean, sizeDp: Float = 48f, d: Float): Bitmap {
        val key = "cchip1|$text|$bg|$isBus|$sizeDp"
        return cached(key) {
            val sz = (sizeDp * d).roundToInt().coerceAtLeast(20)
            val bmp = Bitmap.createBitmap(sz, sz, Bitmap.Config.ARGB_8888)
            val c = Canvas(bmp)
            val scale = sizeDp / 48f
            val baseSp = when {
                text.length <= 2 && text.all { it.isDigit() } -> 20f
                text.length <= 2 -> 17f
                text.length == 3 -> 14.5f
                else -> 12f
            }
            val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                typeface = Typeface.create("mipro-medium", Typeface.BOLD)
                textSize = baseSp * scale * d
                textScaleX = if (text.length >= 4) 0.90f else 1.0f
                textAlign = Paint.Align.CENTER
            }
            val r = sz / 2f
            val circle = Path().apply { addCircle(r, r, r, Path.Direction.CW) }
            val bandH = if (isBus) sizeDp * 0.14f * d else 0f
            if (isBus) {
                c.save()
                c.clipPath(circle)
                p.style = Paint.Style.FILL
                p.color = BUS_SOFT_WHITE_DARK
                c.drawRect(0f, 0f, sz.toFloat(), sz.toFloat(), p)
                p.color = BUS_COLOR
                c.drawRect(0f, sz - bandH, sz.toFloat(), sz.toFloat(), p)
                c.restore()
                p.color = BUS_TEXT_NAVY
                val bounds = Rect()
                p.getTextBounds(text, 0, text.length, bounds)
                val centerY = (sz - bandH) / 2f + 1.0f * scale * d
                c.drawText(text, r, centerY - bounds.exactCenterY(), p)
            } else {
                p.style = Paint.Style.FILL
                p.color = bg
                c.drawCircle(r, r, r, p)
                p.color = fgFor(bg)
                val bounds = Rect()
                p.getTextBounds(text, 0, text.length, bounds)
                c.drawText(text, r, r - bounds.exactCenterY(), p)
            }
            bmp
        }
    }

    /** 20dp/48dp circular semantic icon (walk, metro, bus, turn arrow, exit, flag, alert). */
    fun cachedCircleIcon(
        kind: BadgeKind,
        bg: Int,
        sizeDp: Float = 48f,
        turnIcon: Int = 0,
        d: Float,
    ): Bitmap = cached("circle4|$kind|$bg|$sizeDp|$turnIcon") {
        val sz = (sizeDp * d).roundToInt().coerceAtLeast(20)
        val bmp = Bitmap.createBitmap(sz, sz, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        if (kind == BadgeKind.LINE) {
            val sc = sz / 20f
            c.scale(sc, sc)
            if (turnIcon == 1) {
                // Bus Option C: soft-white circle + solid blue bus silhouette (no bottom band)
                val bgFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = BUS_SOFT_WHITE_DARK
                    style = Paint.Style.FILL
                }
                c.drawCircle(10f, 10f, 10f, bgFill)
                val busFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = BUS_COLOR
                    style = Paint.Style.FILL
                }
                c.drawRoundRect(RectF(4.6f, 4.0f, 15.4f, 14.8f), 2.2f, 2.2f, busFill)
                c.drawRoundRect(RectF(3.3f, 6.2f, 4.5f, 9.0f), 0.5f, 0.5f, busFill)
                c.drawRoundRect(RectF(15.5f, 6.2f, 16.7f, 9.0f), 0.5f, 0.5f, busFill)
                c.drawRoundRect(RectF(5.8f, 14.2f, 7.6f, 16.5f), 0.7f, 0.7f, busFill)
                c.drawRoundRect(RectF(12.4f, 14.2f, 14.2f, 16.5f), 0.7f, 0.7f, busFill)
                c.drawRoundRect(RectF(5.7f, 5.2f, 14.3f, 10.1f), 1.1f, 1.1f, bgFill)
                c.drawCircle(6.8f, 12.6f, 0.95f, bgFill)
                c.drawCircle(13.2f, 12.6f, 0.95f, bgFill)
            } else {
                // Metro: line-color circle + solid streamlined metro front + pantograph + splayed rails
                val bgFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = bg
                    style = Paint.Style.FILL
                }
                c.drawCircle(10f, 10f, 10f, bgFill)
                val fg = fgFor(bg)
                val fgFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = fg
                    style = Paint.Style.FILL
                }
                c.drawRoundRect(RectF(7.8f, 2.7f, 12.2f, 3.8f), 0.55f, 0.55f, fgFill)
                c.drawRoundRect(RectF(5.4f, 4.3f, 14.6f, 14.6f), 2.8f, 2.8f, fgFill)
                c.drawRoundRect(RectF(6.6f, 5.6f, 13.4f, 10.0f), 1.5f, 1.5f, bgFill)
                c.drawCircle(7.6f, 12.4f, 0.85f, bgFill)
                c.drawCircle(12.4f, 12.4f, 0.85f, bgFill)
                val railStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = fg
                    style = Paint.Style.STROKE
                    strokeWidth = 1.35f
                    strokeCap = Paint.Cap.ROUND
                }
                c.drawLine(7.8f, 15.0f, 5.9f, 17.5f, railStroke)
                c.drawLine(12.2f, 15.0f, 14.1f, 17.5f, railStroke)
            }
            return@cached bmp
        }
        if (kind == BadgeKind.ALERT) {
            val innerSz = if (sizeDp <= 24f) sz.toFloat() else sz * (44f / 48f)
            val pad = (sz - innerSz) / 2f
            c.translate(pad, pad)
            c.scale(innerSz / 24f, innerSz / 24f)
            val triPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = bg
                style = Paint.Style.FILL
            }
            val triPath = Path().apply {
                moveTo(10.29f, 3.86f)
                lineTo(1.82f, 18f)
                quadTo(0.8f, 21f, 3.53f, 21f)
                lineTo(20.47f, 21f)
                quadTo(23.2f, 21f, 22.18f, 18f)
                lineTo(13.71f, 3.86f)
                quadTo(12f, 1.9f, 10.29f, 3.86f)
                close()
            }
            c.drawPath(triPath, triPaint)
            val whiteFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                style = Paint.Style.FILL
            }
            c.drawRoundRect(RectF(10.9f, 8.8f, 13.1f, 15.0f), 1.1f, 1.1f, whiteFill)
            c.drawCircle(12f, 17.6f, 1.25f, whiteFill)
            return@cached bmp
        }

        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.color = bg
        c.drawCircle(sz / 2f, sz / 2f, sz / 2f, p)
        val fg = fgFor(bg)
        val innerRatio = if (sizeDp <= 24f) 14f / 20f else 28f / 48f
        val pad = sz * (1f - innerRatio) / 2f
        val s = (sz * innerRatio) / 24f
        c.translate(pad, pad)
        c.scale(s, s)
        val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = fg
            style = Paint.Style.STROKE
            strokeWidth = 2.1f
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = fg }
        when (kind) {
            BadgeKind.WALK -> {
                c.drawCircle(13.5f, 3.5f, 2f, fill)
                c.drawPath(Path().apply {
                    moveTo(9.8f, 8.9f)
                    lineTo(7f, 23f)
                    lineTo(9.1f, 23f)
                    lineTo(10.9f, 15f)
                    lineTo(13f, 17f)
                    lineTo(13f, 23f)
                    lineTo(15f, 23f)
                    lineTo(15f, 15.5f)
                    lineTo(12.9f, 13.5f)
                    lineTo(13.5f, 10.5f)
                    cubicTo(14.8f, 12f, 16.8f, 13f, 19f, 13f)
                    lineTo(19f, 11f)
                    cubicTo(17.1f, 11f, 15.5f, 10f, 14.7f, 8.6f)
                    lineTo(13.7f, 7f)
                    cubicTo(13.3f, 6.4f, 12.7f, 6f, 12f, 6f)
                    cubicTo(11.7f, 6f, 11.5f, 6.1f, 11.2f, 6.1f)
                    lineTo(6f, 8.3f)
                    lineTo(6f, 13f)
                    lineTo(8f, 13f)
                    lineTo(8f, 9.6f)
                    lineTo(9.8f, 8.9f)
                    close()
                }, fill)
            }
            BadgeKind.BIKE -> {
                // Solid Material directions_bike silhouette optically centered in 24x24 viewport (Plan B)
                val wheelStroke = Paint(stroke).apply { strokeWidth = 2.0f }
                c.drawCircle(15.5f, 4.6f, 2.0f, fill)
                c.drawCircle(5.6f, 16.4f, 3.5f, wheelStroke)
                c.drawCircle(18.4f, 16.4f, 3.5f, wheelStroke)
                c.drawPath(Path().apply {
                    moveTo(14.9f, 10.7f)
                    lineTo(18.5f, 10.7f)
                    lineTo(18.5f, 8.8f)
                    lineTo(15.7f, 8.8f)
                    lineTo(13.6f, 6.7f)
                    cubicTo(13.0f, 6.1f, 12.1f, 6.1f, 11.5f, 6.7f)
                    lineTo(8.1f, 10.1f)
                    cubicTo(7.5f, 10.7f, 7.6f, 11.7f, 8.3f, 12.1f)
                    lineTo(11.5f, 14.0f)
                    lineTo(11.5f, 18.8f)
                    lineTo(13.5f, 18.8f)
                    lineTo(13.5f, 12.8f)
                    lineTo(10.9f, 11.1f)
                    lineTo(13.0f, 9.0f)
                    lineTo(14.9f, 10.7f)
                    close()
                }, fill)
            }
            BadgeKind.TAXI -> {
                // Standard Material local_taxi silhouette (24x24 viewport)
                c.drawPath(Path().apply {
                    moveTo(18.92f, 6.01f)
                    cubicTo(18.72f, 5.42f, 18.16f, 5f, 17.5f, 5f)
                    lineTo(15f, 5f)
                    lineTo(15f, 3f)
                    lineTo(9f, 3f)
                    lineTo(9f, 5f)
                    lineTo(6.5f, 5f)
                    cubicTo(5.84f, 5f, 5.29f, 5.42f, 5.08f, 6.01f)
                    lineTo(3f, 12f)
                    lineTo(3f, 20f)
                    cubicTo(3f, 20.55f, 3.45f, 21f, 4f, 21f)
                    lineTo(5f, 21f)
                    cubicTo(5.55f, 21f, 6f, 20.55f, 6f, 20f)
                    lineTo(6f, 19f)
                    lineTo(18f, 19f)
                    lineTo(18f, 20f)
                    cubicTo(18f, 20.55f, 18.45f, 21f, 19f, 21f)
                    lineTo(20f, 21f)
                    cubicTo(20.55f, 21f, 21f, 20.55f, 21f, 20f)
                    lineTo(21f, 12f)
                    close()
                }, fill)
                val cutout = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = bg }
                c.drawPath(Path().apply {
                    moveTo(5f, 11f)
                    lineTo(6.5f, 6.5f)
                    lineTo(17.5f, 6.5f)
                    lineTo(19f, 11f)
                    close()
                }, cutout)
                c.drawCircle(6.5f, 14.5f, 1.5f, cutout)
                c.drawCircle(17.5f, 14.5f, 1.5f, cutout)
            }
            BadgeKind.EXIT -> {
                // Optically centered +1px right
                c.drawPath(Path().apply {
                    moveTo(10f, 20f); lineTo(6f, 20f)
                    quadTo(4f, 20f, 4f, 18f); lineTo(4f, 6f)
                    quadTo(4f, 4f, 6f, 4f); lineTo(10f, 4f)
                }, stroke)
                c.drawPath(Path().apply {
                    moveTo(16.5f, 16.5f); lineTo(21f, 12f); lineTo(16.5f, 7.5f)
                }, stroke)
                c.drawLine(21f, 12f, 9.5f, 12f, stroke)
            }
            BadgeKind.FLAG -> {
                // Solid flag pennant (pole at x=7, pennant to x=18)
                c.drawLine(7f, 20f, 7f, 4.5f, stroke)
                val flagBody = Path().apply {
                    moveTo(7f, 4.5f); lineTo(18f, 4.5f); lineTo(15.7f, 8.3f); lineTo(18f, 12f); lineTo(7f, 12f); close()
                }
                c.drawPath(flagBody, fill)
                c.drawPath(flagBody, stroke)
            }
            BadgeKind.ALERT -> Unit
            BadgeKind.TURN -> drawTurnGlyph(c, turnIcon, stroke)
            BadgeKind.LINE -> {
                // Used for collapsed pill metro/bus circular icon
                if (turnIcon == 1) {
                    // Bus
                    c.drawRoundRect(RectF(4.5f, 4.5f, 19.5f, 17.5f), 2.8f, 2.8f, stroke)
                    c.drawLine(4.5f, 11.5f, 19.5f, 11.5f, stroke)
                    c.drawCircle(8.5f, 14.5f, 0.9f, fill)
                    c.drawCircle(15.5f, 14.5f, 0.9f, fill)
                    c.drawLine(7.5f, 17.5f, 7.5f, 19.5f, stroke)
                    c.drawLine(16.5f, 17.5f, 16.5f, 19.5f, stroke)
                } else {
                    // Metro
                    c.drawRoundRect(RectF(5.5f, 3.5f, 18.5f, 17.5f), 3f, 3f, stroke)
                    c.drawLine(5.5f, 11f, 18.5f, 11f, stroke)
                    c.drawCircle(9.2f, 14.3f, 0.9f, fill)
                    c.drawCircle(14.8f, 14.3f, 0.9f, fill)
                    c.drawLine(8.5f, 17.5f, 6.5f, 20.2f, stroke)
                    c.drawLine(15.5f, 17.5f, 17.5f, 20.2f, stroke)
                }
            }
        }
        bmp
    }

    private fun drawTurnGlyph(c: Canvas, icon: Int, stroke: Paint) {
        when (icon) {
            2, -5 -> {
                // Left turn
                c.drawPath(Path().apply { moveTo(9f, 14f); lineTo(4f, 9f); lineTo(9f, 4f) }, stroke)
                c.drawPath(Path().apply { moveTo(4f, 9f); lineTo(14.5f, 9f); quadTo(20f, 9f, 20f, 14.5f); lineTo(20f, 20f) }, stroke)
            }
            3, -6 -> {
                // Right turn
                c.drawPath(Path().apply { moveTo(15f, 14f); lineTo(20f, 9f); lineTo(15f, 4f) }, stroke)
                c.drawPath(Path().apply { moveTo(20f, 9f); lineTo(9.5f, 9f); quadTo(4f, 9f, 4f, 14.5f); lineTo(4f, 20f) }, stroke)
            }
            7, 8 -> {
                // U-turn
                c.drawPath(Path().apply { moveTo(9f, 14f); lineTo(6f, 17f); lineTo(3f, 14f) }, stroke)
                c.drawPath(Path().apply { moveTo(6f, 17f); lineTo(6f, 9f); quadTo(6f, 4f, 12f, 4f); quadTo(18f, 4f, 18f, 9f); lineTo(18f, 20f) }, stroke)
            }
            else -> {
                // Straight ahead
                c.drawPath(Path().apply { moveTo(7.5f, 9.5f); lineTo(12f, 5f); lineTo(16.5f, 9.5f) }, stroke)
                c.drawLine(12f, 5f, 12f, 19.5f, stroke)
            }
        }
    }

    /** 48dp circular walker icon (compat wrapper). */
    fun cachedWalker(d: Float): Bitmap = cachedCircleIcon(BadgeKind.WALK, BUS_COLOR, 48f, 0, d)

    /** 48dp concentric G2 squircle (13dp radius) line badge. Buses use B2-2 (soft white + bottom blue band). */
    private fun cachedBadge(main: String, sub: String, bg: Int, isBus: Boolean, dark: Boolean, d: Float): Bitmap {
        val key = "badge4|$main|$sub|$bg|$isBus|$dark"
        return cached(key) {
            val sz = (48f * d).roundToInt().coerceAtLeast(48)
            val bmp = Bitmap.createBitmap(sz, sz, Bitmap.Config.ARGB_8888)
            val c = Canvas(bmp)
            val r = 13f * d
            val shape = g2Path(sz.toFloat(), sz.toFloat(), r)
            val p = Paint(Paint.ANTI_ALIAS_FLAG)
            val fullRect = RectF(0f, 0f, sz.toFloat(), sz.toFloat())
            val bandH = if (isBus) 5.5f * d else 0f
            val textColor: Int
            if (isBus) {
                c.save()
                c.clipPath(shape)
                p.style = Paint.Style.FILL
                p.color = if (dark) BUS_SOFT_WHITE_DARK else BUS_SOFT_WHITE_LIGHT
                c.drawRect(fullRect, p)
                p.color = BUS_COLOR
                c.drawRect(0f, sz - bandH, sz.toFloat(), sz.toFloat(), p)
                c.restore()
                textColor = BUS_TEXT_NAVY
            } else {
                p.color = bg
                c.drawPath(shape, p)
                val lum = luminance(bg)
                if (dark && lum < 0.25) {
                    p.style = Paint.Style.STROKE
                    p.strokeWidth = 1f * d
                    p.color = 0x38ffffff
                    c.drawPath(g2Path(sz.toFloat(), sz.toFloat(), r, inset = 1f * d), p)
                    p.style = Paint.Style.FILL
                } else if (!dark && lum > 0.72) {
                    p.style = Paint.Style.STROKE
                    p.strokeWidth = 1f * d
                    p.color = 0x18000000
                    c.drawPath(g2Path(sz.toFloat(), sz.toFloat(), r, inset = 1f * d), p)
                    p.style = Paint.Style.FILL
                }
                textColor = fgFor(bg)
            }

            p.color = textColor
            p.textAlign = Paint.Align.CENTER
            p.typeface = Typeface.create("mipro-medium", Typeface.BOLD)
            if (sub.isNotEmpty() && isBus) {
                val usableH = sz - bandH
                val mainSp = when {
                    main.length <= 2 -> 18f
                    main.length == 3 -> 15f
                    else -> 12.5f
                }
                p.textSize = mainSp * d
                val b1 = Rect()
                p.getTextBounds(main, 0, main.length, b1)
                c.drawText(main, sz / 2f, usableH * 0.40f - b1.exactCenterY(), p)
                p.textSize = 9.5f * d
                val b2 = Rect()
                p.getTextBounds(sub, 0, sub.length, b2)
                c.drawText(sub, sz / 2f, usableH * 0.78f - b2.exactCenterY(), p)
            } else if (sub.isNotEmpty()) {
                p.textSize = 18.5f * d
                val fm1 = p.fontMetrics
                c.drawText(main, sz / 2f, sz * 0.44f - (fm1.ascent + fm1.descent) / 2f, p)
                p.textSize = 10f * d
                val fm2 = p.fontMetrics
                c.drawText(sub, sz / 2f, sz * 0.75f - (fm2.ascent + fm2.descent) / 2f, p)
            } else {
                val sp = when {
                    main.length <= 2 && main.all { it.isDigit() } -> 21.5f
                    main.length <= 2 -> 17.5f
                    main.length == 3 -> 15.5f
                    else -> 13f
                }
                p.textSize = sp * d
                if (isBus) {
                    val bounds = Rect()
                    p.getTextBounds(main, 0, main.length, bounds)
                    val centerY = (sz - bandH) / 2f + 0.8f * d
                    c.drawText(main, sz / 2f, centerY - bounds.exactCenterY(), p)
                } else {
                    val fm = p.fontMetrics
                    c.drawText(main, sz / 2f, sz / 2f - (fm.ascent + fm.descent) / 2f, p)
                }
            }
            bmp
        }
    }

    /** Inline semantic G2 squircle pill (e.g. [3号线], [45]). */
    private fun cachedPill(spec: PillSpec, dark: Boolean, d: Float): Bitmap {
        val key = "pill3|${spec.text}|${spec.color}|${spec.isBus}|$dark"
        return cached(key) {
            val h = (18f * d).roundToInt().coerceAtLeast(20)
            val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                typeface = Typeface.create("mipro-medium", Typeface.BOLD)
                textSize = 11f * d
            }
            val pad = 5.5f * d
            val w = (p.measureText(spec.text) + pad * 2f).roundToInt().coerceAtLeast(h)
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val c = Canvas(bmp)
            val r = 6f * d
            val shape = g2Path(w.toFloat(), h.toFloat(), r)
            val fullRect = RectF(0f, 0f, w.toFloat(), h.toFloat())
            val bandH = if (spec.isBus) 2.2f * d else 0f
            if (spec.isBus) {
                c.save()
                c.clipPath(shape)
                p.style = Paint.Style.FILL
                p.color = if (dark) BUS_SOFT_WHITE_DARK else BUS_SOFT_WHITE_LIGHT
                c.drawRect(fullRect, p)
                p.color = BUS_COLOR
                c.drawRect(0f, h - bandH, w.toFloat(), h.toFloat(), p)
                c.restore()
                p.color = BUS_TEXT_NAVY
            } else {
                p.color = spec.color
                c.drawPath(shape, p)
                p.color = fgFor(spec.color)
            }
            p.textAlign = Paint.Align.CENTER
            if (spec.isBus) {
                val bounds = Rect()
                p.getTextBounds(spec.text, 0, spec.text.length, bounds)
                val centerY = (h - bandH) / 2f + 0.5f * d
                c.drawText(spec.text, w / 2f, centerY - bounds.exactCenterY(), p)
            } else {
                val fm = p.fontMetrics
                c.drawText(spec.text, w / 2f, h / 2f - (fm.ascent + fm.descent) / 2f, p)
            }
            bmp
        }
    }

    /** 34dp HyperOS/ColorOS neutral pill CTA button (flat, borderless, text-only). */
    private fun cachedActionButton(label: String, dark: Boolean, d: Float): Bitmap {
        val key = "cta|$label|$dark"
        return cached(key) {
            val h = (34f * d).roundToInt().coerceAtLeast(34)
            val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                typeface = Typeface.create("mipro-medium", Typeface.BOLD)
                textSize = 12.5f * d
            }
            val pad = 14f * d
            val w = (pad * 2f + p.measureText(label)).roundToInt()
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val c = Canvas(bmp)
            val r = h / 2f
            p.color = if (dark) 0x24ffffff else 0x1111141a
            c.drawRoundRect(RectF(0f, 0f, w.toFloat(), h.toFloat()), r, r, p)
            p.color = if (dark) 0xffffffff.toInt() else 0xff14161a.toInt()
            p.textAlign = Paint.Align.CENTER
            val fm = p.fontMetrics
            c.drawText(label, w / 2f, h / 2f - (fm.ascent + fm.descent) / 2f, p)
            bmp
        }
    }

    /** Monochrome outline glyphs (clock, transfer door, bus, walker). */
    private fun cachedGlyph(glyph: Glyph, color: Int, d: Float): Bitmap {
        val key = "glyph|$glyph|$color"
        return cached(key) {
            val sz = (15f * d).roundToInt().coerceAtLeast(16)
            val bmp = Bitmap.createBitmap(sz, sz, Bitmap.Config.ARGB_8888)
            val c = Canvas(bmp)
            val s = sz / 18f
            c.scale(s, s)
            val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                this.color = color
                style = Paint.Style.STROKE
                strokeWidth = 1.55f
                strokeCap = Paint.Cap.ROUND
                strokeJoin = Paint.Join.ROUND
            }
            val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }
            when (glyph) {
                Glyph.CLOCK -> {
                    // Monochrome outline hourglass on the 18x18 grid (same stroke weight as DOOR/BUS).
                    c.drawLine(4.2f, 2.8f, 13.8f, 2.8f, stroke)
                    c.drawLine(4.2f, 15.2f, 13.8f, 15.2f, stroke)
                    c.drawPath(Path().apply {
                        moveTo(5.4f, 2.8f); lineTo(5.4f, 5.4f)
                        quadTo(5.4f, 7.6f, 9f, 9f)
                        quadTo(12.6f, 7.6f, 12.6f, 5.4f); lineTo(12.6f, 2.8f)
                        moveTo(5.4f, 15.2f); lineTo(5.4f, 12.6f)
                        quadTo(5.4f, 10.4f, 9f, 9f)
                        quadTo(12.6f, 10.4f, 12.6f, 12.6f); lineTo(12.6f, 15.2f)
                    }, stroke)
                    c.drawPath(Path().apply {
                        moveTo(7.2f, 14.1f); lineTo(9f, 12.2f); lineTo(10.8f, 14.1f); close()
                    }, fill)
                }
                Glyph.DOOR -> {
                    c.drawPath(Path().apply {
                        moveTo(3.5f, 6.5f); lineTo(14.5f, 6.5f)
                        moveTo(11.5f, 3.8f); lineTo(14.5f, 6.5f); lineTo(11.5f, 9.2f)
                        moveTo(14.5f, 11.5f); lineTo(3.5f, 11.5f)
                        moveTo(6.5f, 8.8f); lineTo(3.5f, 11.5f); lineTo(6.5f, 14.2f)
                    }, stroke)
                }
                Glyph.BUS -> {
                    c.drawRoundRect(RectF(3f, 3f, 15f, 13f), 2.5f, 2.5f, stroke)
                    c.drawLine(3f, 8.5f, 15f, 8.5f, stroke)
                    c.drawCircle(6f, 11f, 0.9f, fill)
                    c.drawCircle(12f, 11f, 0.9f, fill)
                    c.drawLine(5.5f, 13f, 5.5f, 15f, stroke)
                    c.drawLine(12.5f, 13f, 12.5f, 15f, stroke)
                }
                Glyph.WALK -> {
                    c.drawCircle(10f, 3.8f, 1.6f, fill)
                    c.drawLine(9.2f, 6.3f, 8.3f, 10.8f, stroke)
                    c.drawPath(Path().apply { moveTo(5.8f, 9.4f); lineTo(7.4f, 7.2f); lineTo(9.2f, 6.5f); lineTo(11.2f, 8.7f); lineTo(12.8f, 9.2f) }, stroke)
                    c.drawPath(Path().apply { moveTo(8.3f, 10.8f); lineTo(10.2f, 12.9f); lineTo(10.6f, 15.6f) }, stroke)
                    c.drawPath(Path().apply { moveTo(8.3f, 10.8f); lineTo(7.0f, 13.3f); lineTo(5.4f, 15.2f) }, stroke)
                }
                Glyph.NONE -> {}
            }
            bmp
        }
    }

    private fun cachedDivider(dark: Boolean): Bitmap = cached("div|$dark") {
        Bitmap.createBitmap(4, 2, Bitmap.Config.ARGB_8888).apply {
            eraseColor(if (dark) 0x1affffff else 0x1a0f172a)
        }
    }

    // ------------------------------------------------------------------ multi-segment track

    /** Minimalist Plan 1 multi-segment proportional track (22dp high, no duplicate labels). */
    private fun drawTrack(track: TrackSpec, dark: Boolean, d: Float): Bitmap {
        val w = (328f * d).roundToInt().coerceAtLeast(320)
        val h = (22f * d).roundToInt().coerceAtLeast(22)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val segs = track.segments
        if (segs.isEmpty()) return bmp

        val padX = 6f * d
        val barH = 6f * d
        val barTop = (h - barH) / 2f
        val barMidY = h / 2f
        val barR = barH / 2f
        val gap = if (segs.size > 1) 6f * d else 0f
        val usableW = w - padX * 2f - gap * (segs.size - 1)

        val rawTotal = segs.sumOf { it.stops }.coerceAtLeast(1).toFloat()
        val minWeight = if (segs.size <= 2) 0.18f else 0.15f
        val weights = segs.map { max(minWeight, it.stops / rawTotal) }
        val weightSum = weights.sum()

        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        var cursor = padX
        var accStops = 0f
        var thumbX = padX
        var activeSeg = segs.first()

        var activeJunction = -1
        if (track.atTransfer && segs.size > 1) {
            var cum = 0f
            var bestDist = Float.MAX_VALUE
            for (i in 0 until segs.size - 1) {
                cum += segs[i].stops
                val dist = abs(track.doneStops - cum)
                if (dist < bestDist) {
                    bestDist = dist
                    activeJunction = i
                }
            }
        }
        var activeSegIdx = segs.lastIndex
        if (!track.atTransfer) {
            var cum = 0f
            for (i in segs.indices) {
                if (track.doneStops <= cum + segs[i].stops) {
                    activeSegIdx = i
                    break
                }
                cum += segs[i].stops
            }
        }

        data class Placed(val seg: TrackSegment, val left: Float, val width: Float)
        val placed = ArrayList<Placed>(segs.size)

        for (i in segs.indices) {
            val seg = segs[i]
            val segW = (weights[i] / weightSum) * usableW
            val segDone = (track.doneStops - accStops).coerceIn(0f, seg.stops.toFloat())
            val ratio = segDone / seg.stops.toFloat()
            if (track.doneStops >= accStops && track.doneStops <= accStops + seg.stops) {
                thumbX = cursor + ratio * segW
                activeSeg = seg
            }

            // Unridden translucent slot
            val barRect = RectF(cursor, barTop, cursor + segW, barTop + barH)
            p.style = Paint.Style.FILL
            p.color = if (dark) 0x29ffffff else 0x1f11141a
            c.drawRoundRect(barRect, barR, barR, p)

            // Ridden solid segment (dim past completed segments, highlight active segment)
            if (ratio > 0f) {
                val fillW = max(barH, segW * ratio).coerceAtMost(segW)
                val baseColor = if (seg.isBus) (if (dark) BUS_SOFT_WHITE_DARK else BUS_TRACK_LIGHT) else seg.color
                val completed = (track.atTransfer && i <= activeJunction) || (!track.atTransfer && i < activeSegIdx)
                p.color = if (completed) withAlpha(baseColor, 0.45f) else baseColor
                c.drawRoundRect(RectF(cursor, barTop, cursor + fillW, barTop + barH), barR, barR, p)
            }

            placed.add(Placed(seg, cursor, segW))
            cursor += segW + gap
            accStops += seg.stops
        }

        // Transfer junction dots
        var cumStops = 0f
        for (i in 0 until placed.size - 1) {
            cumStops += placed[i].seg.stops
            val tx = placed[i].left + placed[i].width + gap / 2f
            if (track.atTransfer && i == activeJunction) {
                val nextSeg = placed[i + 1].seg
                val nextColor = if (nextSeg.isBus) BUS_COLOR else nextSeg.color
                p.style = Paint.Style.FILL
                p.color = withAlpha(nextColor, 0.30f)
                c.drawCircle(tx, barMidY, 6.8f * d, p)
                p.color = Color.WHITE
                c.drawCircle(tx, barMidY, 4.6f * d, p)
                p.color = nextColor
                c.drawCircle(tx, barMidY, 2.2f * d, p)
            } else if (cumStops <= track.doneStops) {
                p.style = Paint.Style.FILL
                p.color = withAlpha(if (dark) Color.WHITE else 0xff1e293b.toInt(), 0.40f)
                c.drawCircle(tx, barMidY, 2.2f * d, p)
            } else {
                p.style = Paint.Style.FILL
                p.color = withAlpha(if (dark) Color.WHITE else 0xff1e293b.toInt(), 0.75f)
                c.drawCircle(tx, barMidY, 2.5f * d, p)
            }
        }

        // Clean position indicator dot
        if (!track.atTransfer) {
            val clampedX = thumbX.coerceIn(padX + 5.5f * d, w - padX - 5.5f * d)
            p.style = Paint.Style.FILL
            p.color = Color.WHITE
            c.drawCircle(clampedX, barMidY, 5.2f * d, p)
            p.style = Paint.Style.STROKE
            p.strokeWidth = 2f * d
            p.color = if (activeSeg.isBus) BUS_COLOR else activeSeg.color
            c.drawCircle(clampedX, barMidY, 5.2f * d, p)
        }

        return bmp
    }

    private fun drawTransferMarker(c: Canvas, cx: Float, cy: Float, r: Float, dark: Boolean, d: Float) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.color = if (dark) Color.WHITE else 0xff1e293b.toInt()
        c.drawCircle(cx, cy, r, p)
        p.style = Paint.Style.STROKE
        p.strokeWidth = 1.6f * d
        p.color = if (dark) 0xff14161b.toInt() else Color.WHITE
        c.drawCircle(cx, cy, r, p)
        p.strokeWidth = 1.3f * d
        p.strokeCap = Paint.Cap.ROUND
        p.strokeJoin = Paint.Join.ROUND
        p.color = if (dark) 0xff14161b.toInt() else Color.WHITE
        val u = r / 8.5f
        c.drawPath(Path().apply {
            moveTo(cx - 3.2f * u, cy - 1.6f * u); lineTo(cx + 3.2f * u, cy - 1.6f * u)
            moveTo(cx + 1.2f * u, cy - 3.6f * u); lineTo(cx + 3.2f * u, cy - 1.6f * u); lineTo(cx + 1.2f * u, cy + 0.4f * u)
            moveTo(cx + 3.2f * u, cy + 1.8f * u); lineTo(cx - 3.2f * u, cy + 1.8f * u)
            moveTo(cx - 1.2f * u, cy - 0.2f * u); lineTo(cx - 3.2f * u, cy + 1.8f * u); lineTo(cx - 1.2f * u, cy + 3.8f * u)
        }, p)
    }

    private fun drawEndFlag(c: Canvas, cx: Float, cy: Float, r: Float, dark: Boolean, d: Float) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.color = if (dark) 0xff343945.toInt() else 0xffe2e8f0.toInt()
        c.drawCircle(cx, cy, r, p)
        p.style = Paint.Style.STROKE
        p.strokeWidth = 1f * d
        p.color = if (dark) 0x48ffffff else 0x9994a3b8.toInt()
        c.drawCircle(cx, cy, r, p)
        val fg = if (dark) Color.WHITE else 0xff334155.toInt()
        p.color = fg
        p.strokeWidth = 1.1f * d
        p.strokeCap = Paint.Cap.ROUND
        val u = r / 8.5f
        c.drawLine(cx - 2.6f * u, cy + 4.2f * u, cx - 2.6f * u, cy - 4.2f * u, p)
        p.style = Paint.Style.FILL
        c.drawPath(Path().apply {
            moveTo(cx - 2.6f * u, cy - 3.8f * u)
            cubicTo(cx - 0.8f * u, cy - 4.6f * u, cx + 1f * u, cy - 3.2f * u, cx + 3.4f * u, cy - 4.0f * u)
            lineTo(cx + 3.4f * u, cy + 0.6f * u)
            cubicTo(cx + 1f * u, cy + 1.4f * u, cx - 0.8f * u, cy + 0f, cx - 2.6f * u, cy + 0.8f * u)
            close()
        }, p)
    }

    /** Clean modern flat streamlined bullet-nose metro (matching v6 preview). */
    private fun drawFlatMetro(c: Canvas, centerX: Float, topY: Float, lineColor: Int, d: Float) {
        val w = 50f * d
        val s = w / 64f
        c.save()
        c.translate(centerX - w / 2f, topY)
        c.scale(s, s)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        // Subtle rail bogie chassis
        p.color = 0xff475569.toInt()
        c.drawRoundRect(RectF(6f, 18.5f, 52f, 20.9f), 1.2f, 1.2f, p)
        p.color = 0xff334155.toInt()
        for (wx in floatArrayOf(13f, 19f, 40f, 46f)) c.drawCircle(wx, 21f, 1.5f, p)

        // Aerodynamic bullet-nose body
        val body = Path().apply {
            moveTo(5f, 4.5f)
            lineTo(42f, 4.5f)
            cubicTo(49.5f, 4.5f, 56f, 8.8f, 60.5f, 15.2f)
            cubicTo(61.4f, 16.5f, 60.6f, 18.8f, 58.6f, 18.8f)
            lineTo(5f, 18.8f)
            cubicTo(3.4f, 18.8f, 2.5f, 17.8f, 2.5f, 16.4f)
            lineTo(2.5f, 7f)
            cubicTo(2.5f, 5.6f, 3.5f, 4.5f, 5f, 4.5f)
            close()
        }
        p.color = 0xfff8fafc.toInt()
        c.drawPath(body, p)

        c.save()
        c.clipPath(body)
        p.color = lineColor
        c.drawRect(0f, 14.2f, 64f, 16.6f, p)
        p.color = 0xff1e293b.toInt()
        c.drawRoundRect(RectF(7f, 7.6f, 18.5f, 12f), 1.2f, 1.2f, p)
        c.drawRoundRect(RectF(21f, 7.6f, 32.5f, 12f), 1.2f, 1.2f, p)
        c.drawPath(Path().apply {
            moveTo(35.5f, 7.6f)
            lineTo(44.2f, 7.6f)
            cubicTo(48.4f, 7.6f, 51.8f, 9.4f, 54.4f, 12f)
            lineTo(35.5f, 12f)
            close()
        }, p)
        p.color = 0xffcbd5e1.toInt()
        p.strokeWidth = 0.9f
        c.drawLine(33.8f, 6.8f, 33.8f, 18.8f, p)
        c.drawRoundRect(RectF(55f, 16.9f, 58.5f, 18f), 0.55f, 0.55f, p)
        c.restore()

        p.style = Paint.Style.STROKE
        p.strokeWidth = 0.8f
        p.color = 0x5294a3b8
        c.drawPath(body, p)
        c.restore()
    }

    /** Matching clean flat city bus icon. */
    private fun drawFlatBus(c: Canvas, centerX: Float, topY: Float, lineColor: Int, d: Float) {
        val w = 44f * d
        val s = w / 58f
        c.save()
        c.translate(centerX - w / 2f, topY + 0.5f * d)
        c.scale(s, s)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        val body = RectF(3f, 3.5f, 54f, 18.7f)
        p.color = 0xfff8fafc.toInt()
        c.drawRoundRect(body, 3.2f, 3.2f, p)
        p.color = lineColor
        c.drawRect(3.2f, 14.2f, 53.8f, 16.4f, p)
        p.color = 0xff1e293b.toInt()
        c.drawRoundRect(RectF(6.5f, 6.8f, 17f, 12f), 1.1f, 1.1f, p)
        c.drawRoundRect(RectF(19.2f, 6.8f, 29.7f, 12f), 1.1f, 1.1f, p)
        c.drawRoundRect(RectF(32f, 6.8f, 42.5f, 12f), 1.1f, 1.1f, p)
        c.drawRoundRect(RectF(44.8f, 6.4f, 53.8f, 12f), 1.1f, 1.1f, p)
        p.style = Paint.Style.STROKE
        p.strokeWidth = 0.8f
        p.color = 0x5294a3b8
        c.drawRoundRect(body, 3.2f, 3.2f, p)
        p.style = Paint.Style.FILL
        for (wx in floatArrayOf(14.5f, 42.5f)) {
            p.color = 0xff334155.toInt()
            c.drawCircle(wx, 19.3f, 2.7f, p)
            p.color = 0xffcbd5e1.toInt()
            c.drawCircle(wx, 19.3f, 1.1f, p)
        }
        c.restore()
    }

    private fun withAlpha(color: Int, a: Float): Int =
        ((a * 255f).roundToInt().coerceIn(0, 255) shl 24) or (color and 0xffffff)

    private fun cached(key: String, draw: () -> Bitmap): Bitmap {
        cacheUsed = true
        cache.get(key)?.let { return it }
        return draw().also { cache.put(key, it) }
    }
}
