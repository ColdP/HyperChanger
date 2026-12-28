// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 Lewewe (HyperMusicCover-Enhanced, https://github.com/Lewewe/HyperMusicCover-Enhanced)
// The data readers follow HyperChanger's lock screen widgets (btm_m, AGPL-3.0-or-later,
// https://github.com/ColdP/HyperChanger): SystemUI's own DataUtils for the weather.
// Portions Copyright 2026 btm_m
package com.os4.musiccover

import android.app.AlarmManager
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.os.BatteryManager
import android.os.Bundle
import android.text.TextPaint
import android.text.TextUtils
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import android.widget.LinearLayout
import java.lang.ref.WeakReference
import java.util.Calendar
import kotlin.math.abs
import kotlin.math.round

/** One widget in the row: what it shows, 1x2 (wide) or 1x1, and a battery's Bluetooth device (empty: this phone). */
data class LockWidgetSlot(val id: String, val wide: Boolean, val device: String = "") {
    val units get() = if (wide) 2 else 1
    /** Without a background unless every widget is given one: the weather, and the batteries, all ring or bar. */
    val bareByDefault get() = id != LockWidgetSpec.ALARM
}

/** The row as the app stores it: "battery:2,alarm:1". Shared by the app and SystemUI. */
object LockWidgetSpec {
    const val BATTERY = "battery"
    const val ALARM = "alarm"
    const val WEATHER = "weather"
    val IDS = listOf(BATTERY, ALARM, WEATHER)
    /** Four 1x1 places, like iOS: a 1x2 takes two. */
    const val MAX_UNITS = 4
    const val DEFAULT = "battery:1,alarm:1,weather:2"
    private val DEVICE = Regex("[0-9a-f]{8}")

    /** Unknown ids and anything past four units are dropped; the same widget may come more than once. */
    fun parse(s: String?): List<LockWidgetSlot> {
        val out = ArrayList<LockWidgetSlot>()
        var units = 0
        for (part in s.orEmpty().split(',')) {
            val bits = part.trim().split(':')
            val id = bits[0]
            if (id !in IDS) continue
            val device = bits.getOrNull(2)?.takeIf { id == BATTERY && DEVICE.matches(it) }.orEmpty()
            val slot = LockWidgetSlot(id, bits.getOrNull(1) == "2", device)
            if (units + slot.units > MAX_UNITS) continue
            units += slot.units
            out += slot
        }
        return out
    }

    fun encode(slots: List<LockWidgetSlot>): String =
        slots.joinToString(",") { "${it.id}:${it.units}" + if (it.device.isEmpty()) "" else ":${it.device}" }

    fun units(slots: List<LockWidgetSlot>) = slots.sumOf { it.units }
}

/** One device's battery: this phone's, or a paired Bluetooth device's (no name once unpaired). */
class LockWidgetPower(val level: Int = -1, val charging: Boolean = false, val name: String = "", val icon: Drawable? = null,
                      val iconName: String = "", val connected: Boolean = true)

/** What the cells show. Filled in SystemUI from the system; the app's preview fills its own. */
class LockWidgetData {
    var phone = LockWidgetPower()
    /** The paired devices, by [LockWidgetSlot.device]. */
    var bluetooth = emptyMap<String, LockWidgetPower>()
    var noDevice = LockWidgetPower(connected = false)

    fun battery(slot: LockWidgetSlot) = if (slot.device.isEmpty()) phone else bluetooth[slot.device] ?: noDevice
    /** The next alarm's time, or 0 for none. */
    var alarmAt = 0L
    var temperature: Int? = null
    var condition = ""
    var high: Int? = null
    var low: Int? = null
    var weatherIcon: Drawable? = null
}

/**
 * One widget, drawn by hand so SystemUI needs none of the app's resources, and the app's preview
 * hosts the same view. Monochrome white, the iOS lock screen look, on the [LockWidgetRow]'s glass
 * or, in the preview, a light fill of its own.
 */
class LockWidgetCell(context: Context, val slot: LockWidgetSlot, private val data: LockWidgetData,
                     scale: Float = 1f, private val filled: Boolean = true,
                     backed: Boolean = false) : View(context) {
    /** No background; the 1x1 battery's ring is then the whole widget. */
    val bare = slot.bareByDefault && !backed

    /** dp, times the preview's scale. */
    private val d = resources.displayMetrics.density * scale
    /** The cells do not grow with the font size, so the text only follows it a little. */
    private val sp = minOf(resources.displayMetrics.scaledDensity, resources.displayMetrics.density * 1.1f) * scale
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(0x38, 255, 255, 255) }
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND
    }
    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(0x4D, 255, 255, 255) }
    /** The gap around the charging bolt. */
    private val cut = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL_AND_STROKE; strokeJoin = Paint.Join.ROUND; strokeWidth = 3f
        xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR)
    }
    private val text = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }
    private val icon = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val box = RectF()

    // iOS 26: the wallpaper shows a little through the widget itself, not only through its glass.
    init { alpha = 0.82f }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val h = (LockWidgets.CELL_DP * d).toInt()
        val w = if (slot.wide) (2 * LockWidgets.CELL_DP * d + LockWidgets.GAP_DP * d).toInt() else h
        setMeasuredDimension(w, h)
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        box.set(0f, 0f, w, h)
        val r = if (slot.wide) LockWidgets.WIDE_CORNER_DP * d else h / 2f
        if (filled && !bare) c.drawRoundRect(box, r, r, fill)
        when (slot.id) {
            LockWidgetSpec.BATTERY -> battery(c, w, h, data.battery(slot))
            LockWidgetSpec.ALARM -> alarm(c, w, h)
            LockWidgetSpec.WEATHER -> weather(c, w, h)
        }
    }

    /** A device's battery: all ring around its icon, or 1x2 the icon and level, its name and a bar. */
    private fun battery(c: Canvas, w: Float, h: Float, p: LockWidgetPower) {
        val alpha = if (p.connected) 255 else 110
        ring.alpha = 255
        if (slot.wide) {
            val k = if (bare) 1f else 0.82f
            val x = if (bare) 0f else 14f * d
            val y = h / 2f - 16.5f * k * d
            drawableIcon(c, p.icon, x + 8.5f * k * d, y, 17f * k, alpha)
            var tx = x + 21f * k * d
            if (p.charging) {
                drawPath(c, BOLT, tx + 4f * k * d, y, 15f * k)
                tx += 10f * k * d
            }
            label(c, if (p.level < 0) "--" else "${p.level}%", tx, y, 16f * k, true, left = true)
            label(c, p.name.ifBlank { SystemUiLanguage.forLanguage(resources.configuration.locales[0].language, "未连接", "Not connected", "Chưa kết nối") }, x, h / 2f, 13f * k, false, left = true)
            LockWidgets.barBox(w, h, d, bare, box)
            val r = box.height() / 2f
            if (!bare || filled) c.drawRoundRect(box, r, r, track)
            if (p.level > 0) {
                box.right = box.left + maxOf(box.width() * p.level / 100f, box.height())
                c.drawRoundRect(box, r, r, icon)
            }
            return
        }
        ring.strokeWidth = (if (bare) LockWidgets.RING_DP else 3.5f) * d
        val radius = if (bare) (h - ring.strokeWidth) / 2f else h / 2f - 6.5f * d
        val cx = w / 2f
        box.set(cx - radius, h / 2f - radius, cx + radius, h / 2f + radius)
        // Charging, the bolt sits in a gap of the ring's top: cut in a layer of its own.
        val layer = if (p.charging) c.saveLayer(0f, 0f, w, h, null) else 0
        ring.color = Color.argb(0x4D, 255, 255, 255)
        // Bare in SystemUI: the track is the glass itself (LockWidgetRow).
        if (!bare || filled) c.drawOval(box, ring)
        ring.color = Color.WHITE
        if (p.level > 0) c.drawArc(box, -90f, 360f * p.level / 100f, false, ring)
        if (p.charging) {
            val size = 9f
            val y = h / 2f - radius + ring.strokeWidth / 2f
            drawPath(c, BOLT, cx, y, size, cut)
            c.restoreToCount(layer)
            drawPath(c, BOLT, cx, y, size)
        }
        drawableIcon(c, p.icon, cx, h / 2f, if (bare) 23f else 19f, alpha)
    }

    private fun alarm(c: Canvas, w: Float, h: Float) {
        val time = if (data.alarmAt > 0) clock(data.alarmAt) else "--"
        if (!slot.wide) {
            drawPath(c, ALARM_ICON, w / 2f, h / 2f - 8f * d, 16f)
            label(c, time, w / 2f, h / 2f + 11f * d, 12f, true)
            return
        }
        drawPath(c, ALARM_ICON, h / 2f, h / 2f, 22f)
        val x = h - 2f * d
        label(c, time, x, h / 2f - 8f * d, 18f, true, left = true)
        val sub = if (data.alarmAt > 0) day(data.alarmAt) else SystemUiLanguage.forLanguage(resources.configuration.locales[0].language, "无闹钟", "No alarm", "Chưa đặt báo thức")
        label(c, sub, x, h / 2f + 9.5f * d, 12f, false, left = true)
    }

    private fun weather(c: Canvas, w: Float, h: Float) {
        val temp = data.temperature?.let { "$it°" } ?: "--°"
        if (!slot.wide) {
            weatherIcon(c, w / 2f, h / 2f - 8f * d, 20f)
            label(c, temp, w / 2f, h / 2f + 12f * d, 14f, true)
            return
        }
        // As iOS has it: the icon and the temperature, the condition, the range, all from one left edge.
        // On a background the three lines need room over and under them.
        val k = if (bare) 1f else 0.82f
        val iconSize = 19f * k
        val tempX = iconSize * d + 5f * k * d
        val lines = listOfNotNull(data.condition.ifBlank { null },
            if (data.high != null && data.low != null) "H:${data.high}° L:${data.low}°" else null)
        val x = if (bare) 0f else 14f * d
        var y = h / 2f - lines.size * 8.25f * k * d
        weatherIcon(c, x + iconSize * d / 2f, y, iconSize)
        label(c, temp, x + tempX, y, 16f * k, true, left = true)
        for (line in lines) {
            y += 16.5f * k * d
            label(c, line, x, y, 13f * k, false, left = true)
        }
    }

    private fun weatherIcon(c: Canvas, cx: Float, cy: Float, sizeDp: Float) =
        if (data.weatherIcon == null) drawPath(c, SUN, cx, cy, sizeDp) else drawableIcon(c, data.weatherIcon, cx, cy, sizeDp)

    private fun drawableIcon(c: Canvas, drawable: Drawable?, cx: Float, cy: Float, sizeDp: Float, alpha: Int = 255) {
        drawable ?: return
        val half = sizeDp * d / 2f
        drawable.setBounds((cx - half).toInt(), (cy - half).toInt(), (cx + half).toInt(), (cy + half).toInt())
        drawable.setTint(Color.WHITE)
        drawable.alpha = alpha
        drawable.draw(c)
    }

    private fun label(c: Canvas, s: String, x: Float, baselineMid: Float, sp: Float, bold: Boolean,
                      left: Boolean = false) {
        text.textSize = sp * this.sp
        text.alpha = if (bold) 255 else 190
        text.isFakeBoldText = bold
        text.textAlign = if (left) Paint.Align.LEFT else Paint.Align.CENTER
        val fm = text.fontMetrics
        val room = width - x - if (bare) 0f else 10f * d
        val shown = if (left) TextUtils.ellipsize(s, text, room, TextUtils.TruncateAt.END) else s
        c.drawText(shown, 0, shown.length, x, baselineMid - (fm.ascent + fm.descent) / 2f, text)
    }

    /** A 24-unit Material path, centred at (cx, cy) and sized dp. */
    private fun drawPath(c: Canvas, path: Path, cx: Float, cy: Float, sizeDp: Float, paint: Paint = icon) {
        val s = sizeDp * d / 24f
        c.save()
        c.translate(cx - 12f * s, cy - 12f * s)
        c.scale(s, s)
        c.drawPath(path, paint)
        c.restore()
    }

    private fun clock(at: Long): String {
        val cal = Calendar.getInstance().apply { timeInMillis = at }
        val h24 = android.text.format.DateFormat.is24HourFormat(context)
        val hour = cal.get(Calendar.HOUR_OF_DAY).let { if (h24) it else (it + 11) % 12 + 1 }
        return "%d:%02d".format(hour, cal.get(Calendar.MINUTE))
    }

    private fun day(at: Long): String {
        val pattern = if (android.text.format.DateFormat.is24HourFormat(context)) "EEE" else "EEE a"
        return android.text.format.DateFormat.format(pattern, at).toString()
    }

    companion object {
        private fun p(data: String): Path = androidx.core.graphics.PathParser.createPathFromPathData(data)
        private val BOLT by lazy { p("M14.5,2L5,13.5h6L9.5,22L19,10.5h-6z") }
        private val ALARM_ICON by lazy { p("M22,5.72l-4.6,-3.86 -1.29,1.53 4.6,3.86L22,5.72zM7.88,3.39L6.6,1.86 2,5.71l1.29,1.53 4.59,-3.85zM12.5,8L11,8v6l4.75,2.85 0.75,-1.23 -4,-2.37L12.5,8zM12,4c-4.97,0 -9,4.03 -9,9s4.02,9 9,9c4.97,0 9,-4.03 9,-9s-4.03,-9 -9,-9zM12,20c-3.87,0 -7,-3.13 -7,-7s3.13,-7 7,-7 7,3.13 7,7 -3.13,7 -7,7z") }
        private val SUN by lazy { p("M6.76,4.84l-1.8,-1.79 -1.41,1.41 1.79,1.79 1.42,-1.41zM4,10.5L1,10.5v2h3v-2zM13,0.55h-2L11,3.5h2L13,0.55zM20.45,4.46l-1.41,-1.41 -1.79,1.79 1.41,1.41 1.79,-1.79zM17.24,18.16l1.79,1.8 1.41,-1.41 -1.8,-1.79 -1.4,1.4zM20,10.5v2h3v-2h-3zM12,5.5c-3.31,0 -6,2.69 -6,6s2.69,6 6,6 6,-2.69 6,-6 -2.69,-6 -6,-6zM11,22.45h2L13,19.5h-2v2.95zM3.55,18.54l1.41,1.41 1.79,-1.8 -1.41,-1.41 -1.79,1.8z") }
    }
}

/** The row as a view: the cells side by side, centred. [glass]: on the capsule's glass, in SystemUI
 * only; [backed]: every widget has a background. */
class LockWidgetRow(context: Context, slots: List<LockWidgetSlot>, data: LockWidgetData,
                    scale: Float, backed: Boolean) : LinearLayout(context) {
    private val glasses = ArrayList<() -> Unit>()

    init {
        orientation = HORIZONTAL
        val gap = (LockWidgets.GAP_DP * resources.displayMetrics.density * scale).toInt()
        slots.forEachIndexed { i, s ->
            val cell = LockWidgetCell(context, s, data, scale, filled = false, backed = backed)
            addView(if (!(cell.bare && s.id == LockWidgetSpec.WEATHER)) onGlass(cell, scale) else cell,
                LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)
                .apply { if (i > 0) marginStart = gap })
        }
    }

    private fun onGlass(cell: LockWidgetCell, scale: Float): View {
        cell.measure(0, 0)
        val size = FrameLayout.LayoutParams(cell.measuredWidth, cell.measuredHeight)
        if (cell.bare) {
            val d = resources.displayMetrics.density * scale
            val w = cell.measuredWidth.toFloat()
            val inner = w / 2f - LockWidgets.RING_DP * d
            val track = GooGlass(context)
            track.setPath(Path().apply {
                fillType = Path.FillType.EVEN_ODD
                if (cell.slot.wide) {
                    val bar = LockWidgets.barBox(w, cell.measuredHeight.toFloat(), d, true, RectF())
                    addRoundRect(bar, bar.height() / 2f, bar.height() / 2f, Path.Direction.CW)
                    return@apply
                }
                addCircle(w / 2f, w / 2f, w / 2f, Path.Direction.CW)
                addCircle(w / 2f, w / 2f, inner, Path.Direction.CW)
            }, 0f, 0f)
            glasses += { MiniPlayerRuntime.dress(track) }
            return FrameLayout(context).apply { addView(track, size); addView(cell) }
        }
        val corner = if (cell.slot.wide) LockWidgets.WIDE_CORNER_DP * resources.displayMetrics.density * scale else Float.MAX_VALUE
        val disc = ShortcutDisc(context, corner).apply { setShape(cell.measuredWidth, cell.measuredHeight) }
        glasses += { MiniPlayerRuntime.dress(disc) }
        return FrameLayout(context).apply {
            addView(disc, size)
            addView(cell)
        }
    }

    /** The glass follows the capsule's style and settings; cheap when nothing changed. */
    fun dress() = glasses.forEach { it() }

    fun redraw() {
        for (i in 0 until childCount) getChildAt(i).let { (it as? ViewGroup)?.getChildAt(1) ?: it }.invalidate()
    }

    // The fade goes to each piece: the blur behind a glass is lost in a layer of its own.
    override fun hasOverlappingRendering() = false
}

/**
 * iOS-style lock screen widgets: one row under the clock (top) or over the shortcut buttons
 * (bottom). Both places keep the notifications clear of it - under the clock the stack starts
 * below the row, at the bottom the stack (and the media card in it) ends above it.
 *
 * Shown on the lock screen with the capsule or the media card. A full-screen or square cover
 * fades it out and gives the room back; the lyrics page keeps it only at the top, under the
 * small clock. Never in the AOD.
 */
object LockWidgets {
    // iOS 26's proportions: small cells, far apart.
    const val CELL_DP = 52f
    const val GAP_DP = 34f
    const val WIDE_CORNER_DP = 12f
    /** The 1x1 battery's ring, which is the whole widget. */
    const val RING_DP = 5f

    /** The 1x2 battery's bar, shared by the cell and the glass track under it; [d] px per dp. */
    fun barBox(w: Float, h: Float, d: Float, bare: Boolean, out: RectF): RectF {
        val k = if (bare) 1f else 0.82f
        val side = if (bare) 0f else 14f * d
        val y = h / 2f + 15f * k * d
        out.set(side, y - 3f * k * d, w - side, y + 3f * k * d)
        return out
    }

    /** Between the row and what it sits against. */
    const val EDGE_DP = 14f
    /** Between the bottom row and the buttons under it. */
    const val BUTTONS_DP = 22f

    @Volatile private var enabled = false
    @Volatile private var backed = false
    /** The chosen place, and the one in use: without the capsule the row is always under the clock. */
    @Volatile private var topChosen = true
    @Volatile private var top = true
    @Volatile private var slots: List<LockWidgetSlot> = LockWidgetSpec.parse(LockWidgetSpec.DEFAULT)

    private val data = LockWidgetData()
    private var row: WeakReference<LockWidgetRow>? = null
    private var rowScale = 1f
    private var host: WeakReference<ViewGroup>? = null
    private var shown = false
    /** What the clock container last answered before we added the row's room. */
    @Volatile private var rawClockBottom = -1
    /** The room the row holds, as last pushed: under the clock, and over the buttons. */
    @Volatile private var reserveTop = 0
    /** Row at the bottom: where the stack has to end, in screen px; 0 without one. */
    @Volatile private var stackEnd = 0
    /** Where the notifications start with the row under the clock, in the root's pixels. */
    @Volatile private var notifTop = 0
    /** How far the clock container is lifted to anchor the clock at the top. */
    private var clockShift = 0f
    private var shiftAnim: android.animation.ValueAnimator? = null
    private var boundsVm: Any? = null
    private var boundsArg = 0f
    private var weatherAt = 0L

    @JvmStatic fun enabled() = enabled
    @JvmStatic fun top() = topChosen
    @JvmStatic fun spec(): String = LockWidgetSpec.encode(slots)

    @JvmStatic fun backed() = backed

    @JvmStatic fun configure(on: Boolean, atTop: Boolean, spec: String?, allBacked: Boolean) {
        enabled = on
        backed = allBacked
        topChosen = atTop
        slots = LockWidgetSpec.parse(spec)
        Main.main().post { rebuild() }
    }

    /** The room under the clock the notifications and lyrics have to leave free. */
    @JvmStatic fun reserveTopPx(): Int = reserveTop

    // ------------------------------------------------------------------ hooks

    /** Widgets on top: the clock sits still above them, unsqueezed and unmoved by the OEM. */
    @JvmStatic fun anchorsClock(): Boolean = enabled && top && slots.isNotEmpty()

    /** The lift is on the clock now, so its resting place is the anchor. */
    @JvmStatic fun clockLifted(): Boolean = anchorsClock() && clockShift < 0f

    /** The container's clock bottom is where SystemUI starts the notifications: the row's room is added. */
    @JvmStatic fun install(containerCls: Class<*>, cl: ClassLoader) {
        runCatching {
            Xp.hookAll(containerCls, "getClockBottom") { chain ->
                val r = chain.proceed()
                if (r is Int) {
                    rawClockBottom = r
                    // The notifications start under the row, wherever the anchored clock put it.
                    if (reserveTop > 0 && notifTop > 0) return@hookAll notifTop
                }
                r
            }
        }.onFailure { Xp.w("LockWidgets: no clock bottom: $it") }
        runCatching {
            Xp.hookAll(Xp.findClass("com.android.systemui.keyguard.ui.viewmodel.KeyguardRootViewModel", cl),
                "onNotificationContainerBoundsChanged") { chain ->
                boundsVm = chain.thisObject
                (chain.args.getOrNull(0) as? Number)?.let { boundsArg = it.toFloat() }
                chain.proceed()
            }
        }.onFailure { Xp.w("LockWidgets: no notification bounds: $it") }
        runCatching {
            // Anchored, the OEM must not push the clock up for the stack: it did so in snaps on the
            // cover's exit, and the lift, one frame behind each, showed the clock drop then jump.
            Xp.hookAll(Xp.findClass("com.android.keyguard.clock.animation.ClockTranslationAnimator", cl),
                "computeTranslationY") { chain ->
                if (anchorsClock()) 0f else chain.proceed()
            }
        }.onFailure { Xp.w("LockWidgets: no clock translation: $it") }
    }

    /**
     * The stack's bound (nsslLockYPosition) comes out as a Triple(_, bottom, _) through this
     * collector: with the row at the bottom it is held above the row, whichever branch (the
     * fingerprint icon's or the indication area's) it came from.
     */
    @JvmStatic fun wrapStackCollector(collector: Any?): Any? {
        if (collector == null) return null
        val iface = collector.javaClass.interfaces.firstOrNull { it.name == "kotlinx.coroutines.flow.FlowCollector" }
            ?: return collector
        return java.lang.reflect.Proxy.newProxyInstance(iface.classLoader, arrayOf(iface)) { _, m, a ->
            val args = a ?: emptyArray()
            if (m.name == "emit" && args.size == 2 && stackEnd > 0) {
                runCatching {
                    val t = args[0]!!
                    val second = Xp.callMethod(t, "getSecond") as Int
                    args[0] = t.javaClass.getConstructor(Any::class.java, Any::class.java, Any::class.java)
                        .newInstance(Xp.callMethod(t, "getFirst"), second.coerceAtMost(stackEnd), Xp.callMethod(t, "getThird"))
                }.onFailure { Xp.w("LockWidgets: stack bound: $it") }
            }
            m.invoke(collector, *args)
        }
    }

    @JvmStatic fun attach(clockContainer: View) {
        val root = clockContainer.rootView as? ViewGroup ?: return
        val id = root.resources.getIdentifier("keyguard_root_view", "id", "com.android.systemui")
        val parent = (if (id != 0) root.findViewById<View>(id) as? ViewGroup else null) ?: root
        if (host?.get() === parent) return
        host = WeakReference(parent)
        listen(parent.context.applicationContext)
        parent.viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                if (host?.get() !== parent) {
                    parent.viewTreeObserver.removeOnPreDrawListener(this)
                    return true
                }
                runCatching { frame(parent) }.onFailure { Xp.w("LockWidgets: frame: $it") }
                return true
            }
        })
        rebuild()
        Xp.log("LockWidgets: attached to $parent")
    }

    /** The capsule was switched on or off. */
    @JvmStatic fun capsuleChanged(context: Context) {
        if (top != placeTop(context)) Main.main().post { rebuild() }
    }

    private fun placeTop(context: Context) = topChosen || !MiniPlayerRuntime.capsuleEnabled(context)

    private fun rebuild() {
        val parent = host?.get() ?: return
        top = placeTop(parent.context)
        row?.get()?.let { parent.removeView(it) }
        row = null
        lastMotion.fill(0f)
        if (!enabled || slots.isEmpty()) {
            setReserve(0, 0)
            shiftClock(0f, animate = true)
            return
        }
        val r = LockWidgetRow(parent.context, slots, data, rowScale, backed = backed).apply {
            // keyguard_root_view is a ConstraintLayout: ConstraintSet.clone throws on a child without one.
            id = View.generateViewId()
            alpha = 0f
            visibility = View.INVISIBLE
            elevation = 1f
        }
        parent.addView(r, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        row = WeakReference(r)
        shown = false
        refreshWeather(parent.context, force = true)
        refreshBluetooth(parent.context)
    }

    /** Where the row goes this frame, and whether it is wanted at all. */
    private fun frame(parent: ViewGroup) {
        val r = row?.get() ?: return
        val dens = parent.resources.displayMetrics.density
        val buttons = if (top) null else MiniPlayerRuntime.rowBoxOnScreen()
        // Over the buttons, a full row reaches from the torch's outer edge to the camera's.
        // shortcut: at most 15% larger, so a wide screen's far-apart buttons are not reached.
        val full = (LockWidgetSpec.MAX_UNITS * (CELL_DP + GAP_DP) - GAP_DP) * dens
        val k = buttons?.width()?.takeIf { it > 0f }?.let { (it / full).coerceIn(0.85f, 1.15f) } ?: 1f
        // Built at that size, not scaled to it: the glass's edge is cut into steps under a scale.
        if (abs(k - rowScale) > 0.001f) {
            rowScale = k
            return rebuild()
        }
        val rowH = r.measuredHeight.takeIf { it > 0 } ?: (CELL_DP * k * dens).toInt()
        val coverOn = Main.coverModeOn()
        // The player alone, blurred backdrop or not, has the room the big cover would take.
        val modeShow = !coverOn || top && (LockLyrics.wantsAttached() || LockLyrics.playerPage())
        val want = modeShow && !MiniPlayerScene.aodActive && Main.keyguardLocked()
        val room = rowH + (2 * EDGE_DP * dens).toInt()
        // Until the buttons are laid out, about where they will be.
        val buttonsTop = buttons?.let { it.top - parentTop(parent) } ?: (parent.height - 80f * dens)
        val over = buttonsTop - BUTTONS_DP * dens - rowH
        setReserve(if (want && top) room else 0,
            if (want && !top) (over + parentTop(parent) - EDGE_DP * dens).toInt() else 0)
        if (want != shown) {
            shown = want
            r.animate().cancel()
            if (want) {
                Xp.log("LockWidgets: show top=$top under=${ClockCollapse.contentBottomFor(r)} drawn=" +
                    "${ClockCollapse.contentBottomDrawn()} raw=$rawClockBottom glyph=${Main.glyphBox(true)}" +
                    " parentTop=${parentTop(parent)} buttons=$buttons scale=$k")
                r.visibility = View.VISIBLE
                r.translationZ = 0f
                r.animate().alpha(1f).setDuration(320).start()
            } else {
                r.animate().alpha(0f).setDuration(220).withEndAction { if (!shown) r.visibility = View.INVISIBLE }.start()
            }
        }
        anchorClock(want)
        if (r.visibility != View.VISIBLE) return
        if (r.width > 0) r.dress()
        // Whole pixels, for the glass's edge too.
        r.x = ((parent.width - r.width) / 2).toFloat()
        val y = round(if (top) {
            val clock = ClockCollapse.contentBottomFor(r).takeIf { !it.isNaN() }
                ?: (ClockCollapse.contentBottomDrawn() - parentTop(parent)).takeIf { !it.isNaN() }
            (clock ?: rawClockBottom.takeIf { it > 0 }?.toFloat() ?: (parent.height * 0.3f)) + EDGE_DP * dens
        } else {
            over
        })
        // The bottom row glides after the pill, which springs when it is lifted off the fingerprint sensor.
        r.y = if (top || r.alpha == 0f || abs(r.y - y) < 1f) y else r.y + (y - r.y) * 0.2f
        val notif = (y + rowH + EDGE_DP * dens).toInt()
        if (top && abs(notif - notifTop) > 2) {
            notifTop = notif
            pushNotificationTop()
        }
        follow(r, parent)
    }

    private val motion = Matrix()
    private val motionValues = FloatArray(9)
    private val lastMotion = FloatArray(9)

    /**
     * Swiping up, and back from the password pad, the row moves and fades with what it sits by:
     * the buttons and the pill, or the clock, whose place it already keeps.
     */
    private fun follow(r: View, parent: ViewGroup) {
        var fade = if (top) null else MiniPlayerRuntime.followButtons(parent, motion)
        if (fade == null) {
            motion.reset()
            val id = parent.resources.getIdentifier("miui_keyguard_clock_container", "id", "com.android.systemui")
            val clock = if (top && id != 0) parent.findViewById<View>(id) else null
            if (clock != null) motion.setScale(clock.scaleX, clock.scaleY, parent.width / 2f, r.y)
            fade = minOf(clock?.transitionAlpha ?: 1f, 1f - Main.bouncerLevel())
        }
        motion.preTranslate(r.left.toFloat(), r.top.toFloat())
        motion.postTranslate(-r.left.toFloat(), -r.top.toFloat())
        motion.getValues(motionValues)
        // Only a real change is written: each write draws the row again.
        if ((0..8).any { abs(motionValues[it] - lastMotion[it]) > if (it == 2 || it == 5) 0.25f else 0.0005f }) {
            motionValues.copyInto(lastMotion)
            r.setAnimationMatrix(motion)
        }
        if (abs(r.transitionAlpha - fade) > 0.002f) r.transitionAlpha = fade
    }
    /**
     * Under the clock, the clock is anchored at the top - on the date line the cover uses - and
     * the row hangs under it, so a clock the user resizes or moves keeps the same gap. Only while
     * the OEM has the clock (ClockCollapse OFF): the cover's own pose is measured through this lift.
     * Back to the OEM's place with the row off or at the bottom.
     */
    private fun anchorClock(want: Boolean) {
        if (!anchorsClock()) {
            shiftClock(0f, animate = true)
            return
        }
        // Kept through the AOD (no jump on every wake), measured again only on the lit lock screen.
        if (MiniPlayerScene.aodActive || ClockCollapse.phase() != ClockCollapse.Phase.OFF
            || shiftAnim?.isRunning == true) return
        val roots = Main.clockRoots()
        if (roots.isEmpty()) return
        // A rebuilt keyguard brings fresh containers at 0: put the lift back on them first.
        for (v in roots) if (v.translationY != clockShift) v.translationY = clockShift
        // Unlocking drops the cover's hold with the clock still squeezed: measured then, the lift was
        // 122px off, and the first cover exit after the next wake landed there and jumped.
        if (clockShift != 0f && (Main.coverModeOn() || !Main.keyguardLocked())) return
        val drawn = ClockCollapse.clockTopDrawn()
        if (drawn.isNaN()) return
        val native = drawn - clockShift
        val target = ClockCollapse.coverDateY(Main.visibleDate())
        val shift = (target - native).coerceAtMost(0f)
        if (abs(shift - clockShift) >= 1f) {
            Xp.log("LockWidgets: lift ${clockShift.toInt()} -> ${shift.toInt()} drawn=${drawn.toInt()} target=${target.toInt()}" +
                " cover=${Main.coverModeOn()} t=${android.os.SystemClock.uptimeMillis()}")
            shiftClock(shift, animate = want && clockShift == 0f)
        }
    }

    /** Both clock layers - the clock and its depth copy in front of the subject - move together. */
    private fun shiftClock(to: Float, animate: Boolean) {
        if (to == clockShift && shiftAnim?.isRunning != true) return
        val roots = Main.clockRoots()
        shiftAnim?.cancel()
        val from = clockShift
        clockShift = to
        if (!animate || roots.isEmpty()) {
            for (v in roots) v.translationY = to
            return
        }
        shiftAnim = android.animation.ValueAnimator.ofFloat(from, to).apply {
            duration = 380
            interpolator = android.view.animation.PathInterpolator(0.2f, 0f, 0f, 1f)
            addUpdateListener { a -> for (v in roots) v.translationY = a.animatedValue as Float }
            start()
        }
    }

    private fun pushNotificationTop() {
        boundsVm?.let { vm ->
            runCatching { Xp.callMethod(vm, "onNotificationContainerBoundsChanged", boundsArg, true) }
                .onFailure { Xp.w("LockWidgets: notification bounds: $it") }
        }
    }

    private fun parentTop(v: View): Float = IntArray(2).also(v::getLocationOnScreen)[1].toFloat()

    private fun setReserve(topPx: Int, endPx: Int) {
        if (topPx == reserveTop && endPx == stackEnd) return
        val topChanged = topPx != reserveTop
        val endChanged = endPx != stackEnd
        reserveTop = topPx
        stackEnd = endPx
        Xp.log("LockWidgets: room top=$topPx stackEnd=$endPx")
        if (topChanged) pushNotificationTop()
        if (endChanged) {
            Main.animateStack()
            host?.get()?.let { MiniPlayerRuntime.limitStackEnd(endPx.takeIf { e -> e > 0 }, it.resources) }
        }
    }

    // ------------------------------------------------------------------ data

    private var receiver: BroadcastReceiver? = null

    private fun listen(ctx: Context) {
        if (receiver != null) return
        val rec = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                when (i.action) {
                    Intent.ACTION_BATTERY_CHANGED -> data.phone = phonePower(c, i)
                    Intent.ACTION_SCREEN_ON -> {
                        refreshWeather(c, force = false)
                        refreshBluetooth(c)
                    }
                    BluetoothDevice.ACTION_ACL_CONNECTED, BluetoothDevice.ACTION_ACL_DISCONNECTED,
                    BluetoothDevice.ACTION_ALIAS_CHANGED, BT_BATTERY -> refreshBluetooth(c)
                }
                alarm(c)
                row?.get()?.redraw()
            }
        }
        receiver = rec
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_BATTERY_CHANGED)
            addAction(AlarmManager.ACTION_NEXT_ALARM_CLOCK_CHANGED)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
            addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
            addAction(BluetoothDevice.ACTION_ALIAS_CHANGED)
            addAction(BT_BATTERY)
        }
        ctx.registerReceiver(rec, filter, Context.RECEIVER_EXPORTED)?.let { data.phone = phonePower(ctx, it) }
        alarm(ctx)
    }

    /** This phone's battery, from an ACTION_BATTERY_CHANGED. The app's preview reads it here too. */
    fun phonePower(ctx: Context, i: Intent): LockWidgetPower {
        val level = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
        val status = i.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        return LockWidgetPower(if (level < 0) -1 else level * 100 / scale,
            status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL,
            android.provider.Settings.Global.getString(ctx.contentResolver, "device_name") ?: android.os.Build.MODEL,
            deviceIcon(ctx, "ic_bt_cellphone"))
    }

    private const val BT_BATTERY = "android.bluetooth.device.action.BATTERY_LEVEL_CHANGED"

    /** SystemUI's own icons for its Bluetooth page; readable from the app as well. */
    fun deviceIcon(ctx: Context, name: String): Drawable? = runCatching {
        val c = if (ctx.packageName == "com.android.systemui") ctx else ctx.createPackageContext("com.android.systemui", 0)
        fun load(n: String) = c.resources.getIdentifier(n, "drawable", "com.android.systemui")
            .takeIf { it != 0 }?.let { c.getDrawable(it)?.mutate() }
        load(name) ?: load("ic_bt_bluetooth")
    }.getOrNull()

    /** [type]: BluetoothClass.getDeviceClass(). */
    fun iconName(type: Int, untethered: Boolean): String = when {
        untethered -> "ic_earbuds_advanced"
        type == BluetoothClass.Device.AUDIO_VIDEO_WEARABLE_HEADSET -> "ic_earbuds_advanced"
        type == BluetoothClass.Device.AUDIO_VIDEO_HANDSFREE -> "ic_bt_headset_hfp"
        type == BluetoothClass.Device.AUDIO_VIDEO_CAR_AUDIO -> "ic_bt_car"
        type == BluetoothClass.Device.AUDIO_VIDEO_LOUDSPEAKER || type == BluetoothClass.Device.AUDIO_VIDEO_PORTABLE_AUDIO
            || type == BluetoothClass.Device.AUDIO_VIDEO_HIFI_AUDIO -> "ic_media_speaker_device"
        else -> when (type and 0x1F00) {
            BluetoothClass.Device.Major.AUDIO_VIDEO -> "ic_bt_headphones_a2dp"
            BluetoothClass.Device.Major.WEARABLE -> "ic_hotspot_watch"
            BluetoothClass.Device.Major.COMPUTER -> "ic_bt_laptop"
            BluetoothClass.Device.Major.PHONE -> "ic_bt_cellphone"
            BluetoothClass.Device.Major.PERIPHERAL ->
                if (type and 0xC0 == 0x80) "ic_bt_pointing_hid" else "ic_bt_misc_hid"
            else -> "ic_bt_bluetooth"
        }
    }

    /** The batteries' chosen Bluetooth devices, off the main thread: every read is a call into the Bluetooth app. */
    private fun refreshBluetooth(ctx: Context) {
        val chosen = slots.mapNotNull { it.device.ifEmpty { null } }.toSet()
        if (chosen.isEmpty()) return
        Thread {
            val read = runCatching { readBluetooth(ctx, chosen) }.onFailure { Xp.w("LockWidgets: bluetooth: $it") }
                .getOrNull().orEmpty()
            val none = devicePower(ctx, -1, false, "", "ic_bt_bluetooth", false)
            Main.main().post {
                data.bluetooth = read
                data.noDevice = none
                row?.get()?.redraw()
            }
        }.start()
    }

    fun devicePower(ctx: Context, level: Int, charging: Boolean, name: String, iconName: String, connected: Boolean) =
        LockWidgetPower(level, charging, name, deviceIcon(ctx, iconName), iconName, connected)

    /** The paired devices by [LockWidgetSlot.device], connected ones first; [only] these when given. */
    @android.annotation.SuppressLint("MissingPermission")
    private fun readBluetooth(ctx: Context, only: Set<String>?): Map<String, LockWidgetPower> {
        val adapter = ctx.getSystemService(BluetoothManager::class.java)?.adapter?.takeIf { it.isEnabled } ?: return fake
        // A hash, not the address: the choice is in the settings, and so in backups and reports.
        return adapter.bondedDevices.orEmpty().map { "%08x".format(it.address.hashCode()) to it }
            .filter { only == null || it.first in only }.map { (id, dev) ->
                // BluetoothDevice.METADATA_*, hidden: untethered 6, left/right battery 10/11, charging 13/14, main 18/19.
                fun meta(key: Int) = runCatching { (Xp.callMethod(dev, "getMetadata", key) as? ByteArray)?.let { String(it) } }.getOrNull()
                fun percent(key: Int) = meta(key)?.toIntOrNull()?.takeIf { it in 0..100 }
                val connected = Xp.callMethod(dev, "isConnected") == true
                // The metadata outlives the connection: an old level is not shown.
                val level = if (!connected) -1 else (Xp.callMethod(dev, "getBatteryLevel") as? Int)?.takeIf { it in 0..100 }
                    ?: listOfNotNull(percent(10), percent(11)).minOrNull() ?: percent(18) ?: -1
                val charging = connected && (meta(19).toBoolean() || meta(13).toBoolean() && meta(14).toBoolean())
                id to devicePower(ctx, level, charging, dev.alias ?: dev.name ?: "Bluetooth",
                    iconName(dev.bluetoothClass?.deviceClass ?: 0, meta(6).toBoolean()), connected)
            }.sortedByDescending { it.second.connected }.toMap() + fake
    }

    /** Every paired device, for the app's picker: it has no Bluetooth permission of its own. */
    @JvmStatic fun devicesBundle(ctx: Context): Bundle = Bundle().apply {
        val all = readBluetooth(ctx, null)
        putStringArray("id", all.keys.toTypedArray())
        putStringArray("name", all.values.map { it.name }.toTypedArray())
        putStringArray("icon", all.values.map { it.iconName }.toTypedArray())
        putIntArray("level", all.values.map { it.level }.toIntArray())
        putBooleanArray("charging", all.values.map { it.charging }.toBooleanArray())
        putBooleanArray("connected", all.values.map { it.connected }.toBooleanArray())
    }

    /** PROBE: pretend devices, battery:1:00000001 and so on, until SystemUI restarts. */
    @Volatile private var fake = emptyMap<String, LockWidgetPower>()
    @JvmStatic fun fakeBluetooth(ctx: Context, type: Int, level: Int, charging: Boolean, name: String) {
        fake = fake + ("%08x".format(fake.size + 1) to devicePower(ctx, level, charging, name, iconName(type, false), level >= 0))
        refreshBluetooth(ctx)
    }

    private fun alarm(ctx: Context) {
        data.alarmAt = runCatching {
            (ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager).nextAlarmClock?.triggerTime ?: 0L
        }.getOrDefault(0L)
    }

    /** SystemUI's own weather (DataUtils, a provider query): off the main thread, every 15 minutes at most. */
    private fun refreshWeather(ctx: Context, force: Boolean) {
        if (slots.none { it.id == LockWidgetSpec.WEATHER }) return
        val now = System.currentTimeMillis()
        if (!force && now - weatherAt < 15 * 60_000L) return
        weatherAt = now
        Thread {
            val read = runCatching { readWeather(ctx) }.onFailure { Xp.w("LockWidgets: weather: $it") }.getOrNull()
            Main.main().post {
                if (read != null) {
                    data.temperature = read.temperature
                    data.condition = read.condition
                    data.high = read.high
                    data.low = read.low
                    data.weatherIcon = read.weatherIcon
                }
                Xp.log("LockWidgets: weather ${data.temperature} ${data.condition} H${data.high} L${data.low} icon=${data.weatherIcon != null}")
                row?.get()?.redraw()
            }
        }.start()
    }

    private fun readWeather(ctx: Context): LockWidgetData? {
        val utils = Class.forName("com.miui.clock.utils.DataUtils", false, ctx.classLoader)
        val getter = utils.getMethod("getWeatherBean", String::class.java, WeakReference::class.java)
        val bean = listOf("2", "1").firstNotNullOfOrNull { t ->
            runCatching { getter.invoke(null, t, WeakReference(ctx)) }.getOrNull()
        } ?: return null
        fun call(name: String, vararg args: Any?): Any? = runCatching {
            bean.javaClass.methods.firstOrNull { it.name == name && it.parameterCount == args.size }?.invoke(bean, *args)
        }.getOrNull()
        val out = LockWidgetData()
        if (call("getTemperatureValid") as? Boolean != false) out.temperature = (call("getTemperature") as? Number)?.toInt()
        out.condition = (call("getDescription") as? String).orEmpty()
        out.high = (call("getHighestTemperature") as? Number)?.toInt()
        out.low = (call("getLowestTemperature") as? Number)?.toInt()
        val now = Calendar.getInstance().let { it.get(Calendar.HOUR_OF_DAY) * 60 + it.get(Calendar.MINUTE) }
        val rise = (call("getSunriseMinuteTime") as? Number)?.toInt() ?: 0
        val set = (call("getSunsetMinuteTime") as? Number)?.toInt() ?: 0
        val night = rise > 0 && set > 0 && (now < rise || now > set)
        out.weatherIcon = (call("getIconResId", night, false) as? Number)?.toInt()?.takeIf { it != 0 }
            ?.let { runCatching { ctx.getDrawable(it)?.mutate() }.getOrNull() }
        return out
    }

    /** For `op` dumps. */
    @JvmStatic fun describe(): String = "on=$enabled top=$top spec=${spec()} shown=$shown shift=$clockShift notif=$notifTop" +
        " room=$reserveTop/$stackEnd rawClock=$rawClockBottom battery=${data.phone.level} bt=${data.bluetooth.values.map { it.level }}" +
        " alarm=${data.alarmAt} temp=${data.temperature}"
}
