// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 Lewewe (HyperMusicCover-Enhanced, https://github.com/Lewewe/HyperMusicCover-Enhanced)
package com.os4.musiccover

import android.content.Context
import android.provider.Settings
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RenderEffect
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.Animatable
import android.graphics.drawable.Drawable
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.display.DisplayManager
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.PlaybackState
import android.os.BatteryManager
import android.os.SystemClock
import android.view.Display
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextClock
import android.widget.TextView
import java.lang.reflect.Proxy
import java.util.concurrent.Executor
import kotlin.math.roundToInt

/**
 * The MIX Flip's outer screen kept on, at the back, while the phone is open: the clock, the
 * player and its lyrics, laid out as the outer lock screen is turned 180°, which is how the outer
 * screen faces while the inner one is in use. Dimmed; dark after a while of no touch, and woken
 * again by a double tap. It is never a way in: there is no unlock on it.
 *
 * The phone has the posture for it already: OPENED_PRESENTATION (device state 5) keeps the inner
 * screen as it is and turns the outer one on as a second display, which nothing draws on. This
 * asks for that state while the phone is open, and puts one window of its own on that display.
 */
internal object RearScreen {
    private const val OPENED = 3
    private const val PRESENTATION = 5
    /** DeviceStateRequest.FLAG_CANCEL_WHEN_BASE_CHANGES: folding, or half-folding, ends it. */
    private const val CANCEL_WHEN_BASE_CHANGES = 1
    private const val DSM = "android.hardware.devicestate.DeviceStateManager"
    private const val TAG = "[Rear] "

    private var ctx: Context? = null
    private var dsm: Any? = null
    private var state = -1
    private var requested = false
    /**
     * The system ended the request with the phone still open (not a fold): not asked again until
     * the posture changes, or it would be asked and ended over and over.
     */
    private var refused = false
    private var retried = false
    private var askedAt = 0L
    private const val RETRY_MS = 2000L
    private var ui: RearUi? = null
    private const val WATCH_MS = 1000L
    private const val IDLE_MS = 10_000L
    private var lastPlaying = -IDLE_MS
    private val watch = Runnable { sync() }

    private fun playing() =
        runCatching { Main.watched()?.playbackState?.state == PlaybackState.STATE_PLAYING }.getOrDefault(false)

    private val main get() = Main.main()
    private val onMain = Executor { main.post(it) }

    fun start(c: Context) {
        if (ctx != null || android.os.Build.DEVICE != "ruyi" && android.os.Build.DEVICE != "bixi") return
        ctx = c
        // A value left by a SystemUI that died with the rear screen up: the inner screen's again.
        backlight(c, -1f)
        stayOn(c, false)
        main.post {
            runCatching {
                val m = c.getSystemService(Class.forName(DSM)) ?: return@runCatching
                dsm = m
                val cbCls = Class.forName("$DSM\$DeviceStateCallback")
                val cb = proxy(cbCls) { name, args ->
                    when (name) {
                        "onDeviceStateChanged" -> args?.get(0)?.let { s -> onState(s.javaClass.getMethod("getIdentifier").invoke(s) as Int) }
                        "onStateChanged" -> onState(args!![0] as Int)
                    }
                }
                m.javaClass.getMethod("registerCallback", Executor::class.java, cbCls).invoke(m, onMain, cb)
            }.onFailure { Xp.w(TAG + "no device state callback: $it") }
            c.getSystemService(DisplayManager::class.java)?.registerDisplayListener(object : DisplayManager.DisplayListener {
                override fun onDisplayAdded(id: Int) = sync()
                override fun onDisplayRemoved(id: Int) = sync()
                override fun onDisplayChanged(id: Int) {
                    val u = ui
                    if (u != null && id == u.displayId) u.displayChanged() else sync()
                }
            }, main)
        }
    }

    /** A proxy for one of the device state interfaces; only its void callbacks are of interest. */
    private fun proxy(cls: Class<*>, on: (String, Array<Any?>?) -> Unit): Any =
        Proxy.newProxyInstance(cls.classLoader, arrayOf(cls)) { self, method, args ->
            when (method.name) {
                "equals" -> self === args?.get(0)
                "hashCode" -> System.identityHashCode(self)
                "toString" -> "RearScreen"
                else -> { on(method.name, args); null }
            }
        }

    private fun onState(id: Int) {
        if (id != OPENED && id != PRESENTATION) { refused = false; retried = false }
        state = id
        sync()
    }

    /** Asks for the posture, or gives it back, and puts up or takes down the window, as things stand. */
    fun sync() {
        if (ctx == null) return
        val open = Main.sFlipRear && (state == OPENED || state == PRESENTATION)
        main.removeCallbacks(watch)
        if (open) main.postDelayed(watch, WATCH_MS)
        if (playing()) lastPlaying = SystemClock.elapsedRealtime()
        // Only with music: nothing playing (a pause included) for a while, and it goes off.
        val want = open && SystemClock.elapsedRealtime() - lastPlaying < IDLE_MS
        if (want && state == OPENED && !requested && !refused) request()
        if (!want && requested) cancel()
        val d = if (want && state == PRESENTATION) outerDisplay() else null
        if (d == null || ui?.displayId != d.displayId) { ui?.detach(); ui = null }
        if (d != null && ui == null) ui = runCatching { RearUi(ctx!!, d).also { it.attach() } }
            .onFailure { Xp.w(TAG + "window failed: $it") }.getOrNull()
    }

    /** The outer panel as the second display: a presentation display named as the built-in one. */
    private fun outerDisplay(): Display? {
        val dm = ctx?.getSystemService(DisplayManager::class.java) ?: return null
        val inner = dm.getDisplay(Display.DEFAULT_DISPLAY) ?: return null
        return dm.displays.firstOrNull {
            it.displayId != Display.DEFAULT_DISPLAY && it.flags and Display.FLAG_PRESENTATION != 0
                && it.name == inner.name
        }
    }

    private fun request() {
        val m = dsm ?: return
        runCatching {
            val reqCls = Class.forName("android.hardware.devicestate.DeviceStateRequest")
            val b = reqCls.getMethod("newBuilder", Int::class.javaPrimitiveType).invoke(null, PRESENTATION)!!
            b.javaClass.getMethod("setFlags", Int::class.javaPrimitiveType).invoke(b, CANCEL_WHEN_BASE_CHANGES)
            val req = b.javaClass.getMethod("build").invoke(b)
            val cbCls = Class.forName("android.hardware.devicestate.DeviceStateRequest\$Callback")
            val cb = proxy(cbCls) { name, _ ->
                if (name == "onRequestCanceled" && requested) {
                    requested = false
                    // Ended by a fold the posture callback says so too and clears this. Ended with
                    // the phone still open (the hinge settling while it opens ends it too) it is
                    // asked once more shortly; ended again soon after that, not until the posture changes.
                    refused = true
                    val held = SystemClock.elapsedRealtime() - askedAt
                    if (!retried || held > RETRY_MS) {
                        retried = true
                        main.postDelayed({ refused = false; sync() }, RETRY_MS)
                    }
                    Xp.log(TAG + "request ended after ${held}ms")
                    sync()
                }
            }
            m.javaClass.getMethod("requestState", reqCls, Executor::class.java, cbCls).invoke(m, req, onMain, cb)
            requested = true
            askedAt = SystemClock.elapsedRealtime()
            Xp.log(TAG + "asked for the outer screen")
        }.onFailure { Xp.w(TAG + "request failed: $it") }
    }

    private fun cancel() {
        requested = false
        runCatching { dsm!!.javaClass.getMethod("cancelStateRequest").invoke(dsm) }
            .onFailure { Xp.w(TAG + "cancel failed: $it") }
    }

    fun describe() = "state=$state requested=$requested refused=$refused on=${Main.sFlipRear} ui=${ui?.describe()}"

    fun levelChanged() { main.post { ui?.levelChanged() } }

    /** RearBacklight is in this boot's system_server (it marks the boot it runs in). */
    fun hooked(c: Context): Boolean = runCatching {
        val cr = c.contentResolver
        Settings.Global.getInt(cr, RearBacklight.HOOKED_KEY, -1) == Settings.Global.getInt(cr, Settings.Global.BOOT_COUNT, 0)
    }.getOrDefault(false)

    /** The rear screen's brightness now, in percent, for the MIX Flip page's slider; -1 while it is off. */
    @Volatile var percent = -1f

    private var sentBacklight = Float.NaN

    /** The rear backlight for RearBacklight to hand over, 0..1; below 0 gives it back to the inner screen's. */
    fun backlight(c: Context, v: Float) {
        val value = if (v < 0f) -1f else v
        if (value == sentBacklight || (value >= 0f && sentBacklight >= 0f && kotlin.math.abs(value - sentBacklight) < 0.005f)) return
        sentBacklight = value
        runCatching { Settings.System.putFloat(c.contentResolver, RearBacklight.KEY, value) }
            .onFailure { Xp.w(TAG + "backlight: $it") }
    }

    private var sentOn: Boolean? = null

    /** For RearBacklight: keep the outer screen on with the inner one asleep (lit or at its AOD light). */
    fun stayOn(c: Context, on: Boolean) {
        if (on == sentOn) return
        sentOn = on
        runCatching { Settings.System.putInt(c.contentResolver, RearBacklight.ON_KEY, if (on) 1 else 0) }
            .onFailure { Xp.w(TAG + "stayOn: $it") }
    }

    /** Test hook (op rear): wake it, or put it dark now. */
    fun poke(dark: Boolean) { ui?.let { if (dark) it.sleep() else it.wake() } }
}

/** The window on the outer display, and what is in it. */
private class RearUi(base: Context, display: Display) {
    val displayId = display.displayId
    @android.annotation.SuppressLint("WrongConstant") // The rear lock screen uses an internal system window type.
    private val window: Context = base.createDisplayContext(display).createWindowContext(TYPE_REAR, null)
    private val wm = window.getSystemService(WindowManager::class.java)
    /**
     * As a second display the panel reports 520 dpi; its lock screen, as the main one, lays out at
     * 444dp across. Everything here, the lyrics and the big cover included, at the lock screen's.
     */
    private val c: Context = window.createConfigurationContext(android.content.res.Configuration(window.resources.configuration).apply {
        val w = minOf(window.resources.displayMetrics.widthPixels, window.resources.displayMetrics.heightPixels)
        densityDpi = (w * 160f / OUTER_WIDTH_DP).roundToInt()
    })
    private val density = c.resources.displayMetrics.density
    private fun px(dp: Float) = (dp * density).roundToInt()

    private var dark = false
    private var displayOn = display.state == Display.STATE_ON
    private val taps = GestureDetector(c, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true
        override fun onDoubleTap(e: MotionEvent): Boolean {
            // Dark, it wakes as usual. Lit, a double tap off the card swaps the usual light for the
            // lowest (AOD-like) and back.
            if (dark) wake()
            else if (aod) { aod = false; applyDim(FADE_MS); poke() }
            else if (!onCard(e)) { aod = true; applyDim(FADE_MS); poke() }
            return true
        }
    })

    private val root = object : FrameLayout(c) {
        override fun dispatchTouchEvent(e: MotionEvent): Boolean {
            // Dark or at its AOD light, the screen only listens for its double tap, anywhere; lit,
            // every touch keeps it lit.
            taps.onTouchEvent(e)
            if (dark || aod) return true
            poke()
            return super.dispatchTouchEvent(e)
        }
    }

    /** At its lowest light: the double tap's AOD look, until a double tap or waking from dark. */
    private var aod = false

    private fun onCard(e: MotionEvent): Boolean {
        if (card.visibility != View.VISIBLE) return false
        val at = IntArray(2).also { card.getLocationInWindow(it) }
        return e.x >= at[0] && e.x < at[0] + card.width && e.y >= at[1] && e.y < at[1] + card.height
    }

    fun levelChanged() { if (!dark) applyDim(0L) }

    private fun applyDim(ms: Long) {
        // Auto, the back light sensor decides; off, the slider. Either way that share is what the
        // slider shows (RearScreen.percent).
        val share = if (Main.sFlipRearAuto) {
            if (RearScreen.hooked(c)) backlightFor(lux) else 1f - dimFor(lux)
        } else Main.sFlipRearLevel / 100f
        RearScreen.percent = share * 100f
        RearScreen.stayOn(c, Main.sFlipRearAlone && RearScreen.hooked(c))
        if (RearScreen.hooked(c)) {
            // A backlight of its own (RearBacklight): no black over it, the panel itself dims.
            RearScreen.backlight(c, if (aod) 0f else share * PANEL_MAX)
            dim.animate().alpha(0f).setDuration(ms).start()
            return
        }
        // Without it, black over the inner screen's light.
        val lit = 1f - share
        dim.animate().alpha(if (aod) maxOf(AOD_DIM, lit) else lit).setDuration(ms).start()
    }

    /** The hook marking its boot (the first hand-over after the rear screen comes up): switch over. */
    private val hookWatch = object : android.database.ContentObserver(android.os.Handler(android.os.Looper.getMainLooper())) {
        override fun onChange(self: Boolean) { if (!dark) applyDim(0L) }
    }
    private val content = FrameLayout(c)
    private val dim = View(c)
    private val backdrop = ImageView(c)
    private val host = FrameLayout(c)
    private val list = FrameLayout(c)
    private val card = FrameLayout(c)
    private val cardBg = View(c)
    private val art = ImageView(c)
    private val title = text(16f, 0xFFFFFFFF.toInt(), true)
    private val artist = text(15f, 0x99FFFFFF.toInt(), false)
    private val elapsed = text(13f, 0x99FFFFFF.toInt(), false)
    private val remaining = text(13f, 0x99FFFFFF.toInt(), false)
    private val bar = Progress(c) { f ->
        val ctl = controller() ?: return@Progress
        val duration = runCatching { ctl.metadata?.getLong(MediaMetadata.METADATA_KEY_DURATION) }.getOrNull() ?: 0L
        if (duration > 0) ctl.transportControls.seekTo((duration * f).toLong())
        root.postDelayed({ refresh() }, 300L)
    }
    /**
     * HyperOS's own transport icons, SystemUI's (this window is in SystemUI): the animated vectors
     * its media card uses, as HyperImmersive's player has them. Drawn ones if one is missing.
     */
    private fun hyperIcon(name: String): Drawable? = runCatching {
        val id = c.resources.getIdentifier(name, "drawable", "com.android.systemui")
        if (id == 0) null else c.getDrawable(id)?.mutate()?.apply { setTint(0xFFFFFFFF.toInt()) }
    }.getOrNull()

    private val prev: ImageView = button(hyperIcon("ic_media_prev") ?: TransportIcon(TransportIcon.PREV)) { controller()?.transportControls?.skipToPrevious() }
    private val playIcon = TransportIcon(TransportIcon.PAUSE)
    /** Which state the play button shows: a change puts up the other morph and plays it. */
    private var playShown: Boolean? = null
    private val play: ImageView = button(playIcon) {
        val c = controller() ?: return@button
        if (c.playbackState?.state == PlaybackState.STATE_PLAYING) c.transportControls.pause() else c.transportControls.play()
    }
    private val next: ImageView = button(hyperIcon("ic_media_next") ?: TransportIcon(TransportIcon.NEXT)) { controller()?.transportControls?.skipToNext() }
    private val battery = text(18f, 0xFFFFFFFF.toInt(), false)
    private var shownArt: Bitmap? = null
    private var shownKey: String? = null
    private var cover: FlipCover? = null

    private val params = WindowManager.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT,
        TYPE_REAR,
        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
            or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
        PixelFormat.OPAQUE,
    ).apply {
        title = "HMCE rear screen"
        layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        setFitInsetsTypes(0)
        preferredRefreshRate = LIT_HZ    }

    private val tick = object : Runnable {
        override fun run() {
            refresh()
            if (!dark && root.isAttachedToWindow) root.postDelayed(this, TICK_MS)
        }
    }
    // Untouched for "AOD after" it drops to AOD; AOD goes dark after "Dark after".
    private val timeout = Runnable { aod = true; applyDim(FADE_MS); poke() }
    private val aodEnd = Runnable { sleep() }

    init {
        root.setBackgroundColor(0xFF000000.toInt())
        backdrop.scaleType = ImageView.ScaleType.CENTER_CROP
        backdrop.setRenderEffect(RenderEffect.createBlurEffect(px(60f).toFloat(), px(60f).toFloat(), Shader.TileMode.CLAMP))
        backdrop.alpha = 0.3f
        content.addView(backdrop, FrameLayout.LayoutParams(-1, -1))

        // The clock column, in the room left of the card, as on the outer lock screen turned round.
        val clockCol = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            addView(clock("M/d EEE", 18f, Typeface.create("sans-serif", Typeface.NORMAL)))
            addView(clock(if (android.text.format.DateFormat.is24HourFormat(c)) "HH:mm" else "h:mm", 44f,
                Typeface.create("sans-serif-light", Typeface.NORMAL)))
            addView(battery)
            for (i in 0 until childCount) (getChildAt(i) as TextView).gravity = Gravity.CENTER_HORIZONTAL
        }
        content.addView(clockCol, FrameLayout.LayoutParams(px(CLOCK_COL_DP), -2, Gravity.BOTTOM or Gravity.START)
            .apply { bottomMargin = px(56f) })

        // host > list > card: the outer card's own nesting, which FlipCover lays its square and
        // the lyric page out against.
        val gd = android.graphics.drawable.GradientDrawable().apply {
            cornerRadius = px(CARD_RADIUS_DP).toFloat(); setColor(0x33FFFFFF)
            setStroke(px(1f), 0x22FFFFFF)
        }
        cardBg.background = gd
        card.addView(cardBg, FrameLayout.LayoutParams(-1, -1))
        art.scaleType = ImageView.ScaleType.CENTER_CROP
        art.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(v: View, o: Outline) = o.setRoundRect(0, 0, v.width, v.height, px(10f).toFloat())
        }
        art.clipToOutline = true
        art.setBackgroundColor(0x33FFFFFF)
        card.addView(art, FrameLayout.LayoutParams(px(36f), px(36f)).apply { leftMargin = px(14f); topMargin = px(14f) })
        card.addView(title, FrameLayout.LayoutParams(-1, -2).apply { leftMargin = px(62f); rightMargin = px(16f); topMargin = px(12f) })
        card.addView(artist, FrameLayout.LayoutParams(-1, -2).apply { leftMargin = px(62f); rightMargin = px(16f); topMargin = px(34f) })
        card.addView(elapsed, FrameLayout.LayoutParams(-2, -2).apply { leftMargin = px(14f); topMargin = px(64f) })
        card.addView(remaining, FrameLayout.LayoutParams(-2, -2, Gravity.END).apply { rightMargin = px(14f); topMargin = px(64f) })
        // 28dp tall to be easy to grab; it draws its 6dp track in the middle, where the 16dp one was.
        // Its head's glow and the grown bar spill over it: the card does not clip them.
        card.clipChildren = false
        card.addView(bar, FrameLayout.LayoutParams(-1, px(28f)).apply { leftMargin = px(60f); rightMargin = px(60f); topMargin = px(59f) })
        val controls = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            for (b in listOf(prev, play, next)) addView(b, LinearLayout.LayoutParams(0, px(48f), 1f))
        }
        card.addView(controls, FrameLayout.LayoutParams(-1, px(48f)).apply { topMargin = px(92f); leftMargin = px(8f); rightMargin = px(8f) })
        list.addView(card, FrameLayout.LayoutParams(-1, px(CARD_HEIGHT_DP)))
        host.addView(list, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply { bottomMargin = px(CARD_MARGIN_DP) })
        content.addView(host, FrameLayout.LayoutParams(-1, -1).apply {
            leftMargin = px(CLOCK_COL_DP); rightMargin = px(CARD_MARGIN_DP)
        })
        // Dimmed, as a screen at the back should be, by its own light (see lux).
        dim.setBackgroundColor(0xFF000000.toInt())
        dim.alpha = dimFor(LUX_UNKNOWN)
        content.addView(dim, FrameLayout.LayoutParams(-1, -1))
        root.addView(content, FrameLayout.LayoutParams(-1, -1))
    }

    fun attach() {
        wm.addView(root, params)
        runCatching {
            c.contentResolver.registerContentObserver(
                android.provider.Settings.Global.getUriFor(RearBacklight.HOOKED_KEY), false, hookWatch)
        }
        cover = runCatching { FlipCover(card, art, art, null, listOf(title, artist), cardBg, pinned = true) { controller() } }.getOrNull()
        wake()
    }

    fun detach() {
        runCatching { c.contentResolver.unregisterContentObserver(hookWatch) }
        RearScreen.backlight(c, -1f)
        RearScreen.stayOn(c, false)
        RearScreen.percent = -1f
        listenLight(false)
        listenNear(false)
        root.removeCallbacks(uncovered)
        root.removeCallbacks(tick)
        root.removeCallbacks(timeout)
        root.removeCallbacks(aodEnd)
        runCatching { wm.removeViewImmediate(root) }
    }

    fun describe() = "display=$displayId dark=$dark on=$displayOn hz=${params.preferredRefreshRate} " +
        "lux=$lux dim=${dim.alpha} aod=$aod sensor=${backLight != null} near=${near != null}/$nearListening"

    /** The display turning on again (the phone woken): it comes back lit. */
    fun displayChanged() {
        val on = runCatching { c.display!!.state == Display.STATE_ON }.getOrDefault(true)
        if (on && !displayOn) wake()
        displayOn = on
    }

    fun wake(low: Boolean = false) {
        dark = false
        aod = low
        applyDim(0L)
        root.removeCallbacks(uncovered)
        content.visibility = View.VISIBLE
        content.animate().alpha(1f).setDuration(FADE_MS).start()
        setHz(LIT_HZ)
        root.removeCallbacks(tick)
        root.post(tick)
        listenLight(true)
        listenNear(true)
        poke()
    }

    /** Dark; [covered] keeps the back proximity sensor on, so it can come back lit if uncovered soon. */
    fun sleep(covered: Boolean = false) {
        dark = true
        RearScreen.stayOn(c, false)
        listenLight(false)
        listenNear(covered)
        root.removeCallbacks(timeout)
        root.removeCallbacks(aodEnd)
        root.removeCallbacks(uncovered)
        if (covered) root.postDelayed(uncovered, COVER_GRACE_MS)
        content.animate().alpha(0f).setDuration(if (covered) 0L else FADE_MS)
            .withEndAction { if (dark) content.visibility = View.INVISIBLE }.start()
        setHz(DARK_HZ)
    }

    /**
     * Laid face down on a table, or in a pocket: dark at once. Uncovered within [COVER_GRACE_MS] it
     * comes back at its lowest light; later than that it stays dark.
     */
    private val near: Sensor? by lazy { sensors?.getDefaultSensor(BACK_PROX_TYPE) }
    private var nearListening = false
    private val uncovered = Runnable { listenNear(false) }
    private val proximity = object : SensorEventListener {
        override fun onSensorChanged(e: SensorEvent) {
            val s = near ?: return
            val isNear = (e.values.firstOrNull() ?: return) < minOf(s.maximumRange, NEAR_CM)
            if (isNear && !dark) sleep(covered = true)
            else if (!isNear && dark) wake(low = true)
        }
        override fun onAccuracyChanged(s: Sensor?, a: Int) {}
    }

    private fun listenNear(on: Boolean) {
        val s = near ?: return
        if (on == nearListening) return
        nearListening = on
        if (on) sensors?.registerListener(proximity, s, SensorManager.SENSOR_DELAY_NORMAL)
        else sensors?.unregisterListener(proximity)
    }

    /**
     * The panel's backlight follows the inner screen's (it is that display's brightness follower,
     * set in system_server), so its own light can only take it down from there: by the back light
     * sensor, darker in a dark room, not at all in daylight.
     */
    private val sensors = c.getSystemService(SensorManager::class.java)
    private val backLight: Sensor? = sensors?.getDefaultSensor(BACK_LUX_TYPE)
    private var lux = LUX_UNKNOWN
    private var listening = false
    private val light = object : SensorEventListener {
        override fun onSensorChanged(e: SensorEvent) {
            val l = e.values.getOrNull(BACK_LUX_INDEX) ?: return
            if (lux != LUX_UNKNOWN && kotlin.math.abs(l - lux) < maxOf(1f, lux * 0.1f)) return
            lux = l
            if (!aod) applyDim(LIGHT_MS)
        }
        override fun onAccuracyChanged(s: Sensor?, a: Int) {}
    }

    private fun listenLight(on: Boolean) {
        val s = backLight ?: return
        if (on == listening) return
        listening = on
        if (on) sensors?.registerListener(light, s, SensorManager.SENSOR_DELAY_NORMAL)
        else sensors?.unregisterListener(light)
    }

    private fun poke() {
        root.removeCallbacks(timeout)
        root.removeCallbacks(aodEnd)
        if (aod) { if (Main.sFlipRearDark > 0f) root.postDelayed(aodEnd, (Main.sFlipRearDark * 1000f).toLong()) }
        else if (Main.sFlipRearSec > 0f) root.postDelayed(timeout, (Main.sFlipRearSec * 1000f).toLong())
    }

    private fun setHz(hz: Float) {
        if (params.preferredRefreshRate == hz) return
        params.preferredRefreshRate = hz
        if (root.isAttachedToWindow) runCatching { wm.updateViewLayout(root, params) }
    }

    private fun controller(): MediaController? = Main.watched()

    private fun refresh() {
        val ctl = controller()
        val md = runCatching { ctl?.metadata }.getOrNull()
        val st = runCatching { ctl?.playbackState }.getOrNull()
        card.visibility = if (ctl == null || md == null) View.INVISIBLE else View.VISIBLE
        battery.text = runCatching {
            "${c.getSystemService(BatteryManager::class.java).getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)}%"
        }.getOrDefault("")
        if (md == null) return
        title.text = md.getString(MediaMetadata.METADATA_KEY_TITLE).orEmpty()
        artist.text = (md.getString(MediaMetadata.METADATA_KEY_ARTIST) ?: md.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)).orEmpty()
        val bmp = md.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART) ?: md.getBitmap(MediaMetadata.METADATA_KEY_ART)
            ?: md.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)
        // Every read of the metadata hands over a new copy of the same picture, and a new bitmap
        // is a new song to FlipCover (it turns over): the art changes with the track only, or when
        // it comes in late or sharper.
        val key = "${title.text}|${artist.text}|${md.getString(MediaMetadata.METADATA_KEY_ALBUM)}"
        val old = shownArt
        val changed = key != shownKey || (old == null) != (bmp == null)
            || (old != null && bmp != null && (old.width != bmp.width || old.height != bmp.height))
        // The title, artist and album can come in one at a time: the same picture again is no new song.
        if (changed && old != null && bmp != null && !old.isRecycled && !bmp.isRecycled
            && old.width == bmp.width && old.height == bmp.height && old.sameAs(bmp)) shownKey = key
        else if (changed && bmp?.isRecycled != true) {
            val same = key == shownKey
            shownKey = key
            shownArt = bmp
            art.setImageBitmap(bmp)
            backdrop.setImageBitmap(bmp)
            // A new song turns the cover once; its art coming in again later must not turn it twice.
            if (same) cover?.sameSong()
        }
        val playing = st?.state == PlaybackState.STATE_PLAYING
        if (playShown != playing) {
            playShown = playing
            val d = hyperIcon(if (playing) "ic_media_pause_animation" else "ic_media_play_animation")
            if (d != null) { play.setImageDrawable(d); (d as? Animatable)?.start() }
            else playIcon.kind = if (playing) TransportIcon.PAUSE else TransportIcon.PLAY
        }
        val duration = md.getLong(MediaMetadata.METADATA_KEY_DURATION)
        var pos = st?.position ?: 0L
        if (playing && st != null) pos += ((SystemClock.elapsedRealtime() - st.lastPositionUpdateTime) * st.playbackSpeed).toLong()
        pos = if (duration > 0) pos.coerceIn(0L, duration) else pos.coerceAtLeast(0L)
        elapsed.text = time(pos)
        remaining.text = if (duration > 0) time(duration) else ""
        if (!bar.dragging) bar.fraction = if (duration > 0) pos.toFloat() / duration else 0f
    }

    private fun time(ms: Long): String {
        val s = ms / 1000
        return String.format(java.util.Locale.ROOT, "%02d:%02d", s / 60, s % 60)
    }

    private fun text(sp: Float, color: Int, bold: Boolean) = TextView(c).apply {
        textSize = sp
        setTextColor(color)
        maxLines = 1
        ellipsize = android.text.TextUtils.TruncateAt.END
        typeface = Typeface.create("sans-serif", if (bold) Typeface.BOLD else Typeface.NORMAL)
    }

    private fun clock(format: String, sp: Float, face: Typeface) = TextClock(c).apply {
        format12Hour = format
        format24Hour = format
        textSize = sp
        typeface = face
        setTextColor(0xFFFFFFFF.toInt())
        includeFontPadding = false
    }

    private fun button(icon: Drawable, onTap: () -> Unit): ImageView = ImageView(c).apply {
        setImageDrawable(icon)
        scaleType = ImageView.ScaleType.CENTER_INSIDE
        val p = px(9f)
        setPadding(p, p, p, p)
        isClickable = true
        setOnClickListener {
            performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY)
            // Previous/next play their nudge on a tap; play/pause morphs when the state turns.
            if (this !== play) ((drawable as? Animatable)?.run { stop(); start() })
            onTap()
            root.postDelayed({ refresh() }, 300L)
        }
    }

    /**
     * The track's progress, as HyperOS's media card seek bar (HyperProgressSeekBar) draws it and
     * HyperImmersive's player copies it: SystemUI's own track shader (raw/music_player_tracker)
     * with its glowing head (miuix_hyper_progressbar_light_head), a 6dp capsule that grows to
     * 12dp under a finger. A plain capsule if SystemUI's pieces cannot be had.
     */
    private class Progress(c: Context, val onSeek: (Float) -> Unit) : View(c) {
        var fraction = 0f
            set(v) { if (field != v) { field = v; invalidate() } }
        /** Held by a finger: the song's own position does not move it meanwhile. */
        var dragging = false
            private set
        private val dens = resources.displayMetrics.density
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        /** 0..1 how far grown under a finger. */
        private var grip = 0f
            set(v) { field = v; invalidate() }

        private val shader: android.graphics.RuntimeShader? = runCatching {
            val res = c.resources
            val raw = res.getIdentifier("music_player_tracker", "raw", "com.android.systemui")
            val img = res.getIdentifier("miuix_hyper_progressbar_light_head", "drawable", "com.android.systemui")
            val src = res.openRawResource(raw).bufferedReader().use { it.readText() }
            val head = android.graphics.BitmapFactory.decodeResource(res, img)
            android.graphics.RuntimeShader(src).apply {
                setInputShader("uTex", android.graphics.BitmapShader(head, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP))
                setFloatUniform("uHeadSize", head.width.toFloat(), head.height.toFloat())
                setFloatUniform("uHeadGlowAlpha", GLOW / BAR_GAIN)
                setFloatUniform("uTime", 0f)
                setIntUniform("uIsRtl", 0)
            }
        }.getOrNull()
        /** The shader fills dim on a dark backdrop: lifted as HyperImmersive does (premultiplied white). */
        private val gain = android.graphics.ColorMatrixColorFilter(android.graphics.ColorMatrix(floatArrayOf(
            BAR_GAIN, 0f, 0f, 0f, 0f, 0f, BAR_GAIN, 0f, 0f, 0f, 0f, 0f, BAR_GAIN, 0f, 0f, 0f, 0f, 0f, BAR_GAIN, 0f)))

        private fun grow(on: Boolean) {
            android.animation.ValueAnimator.ofFloat(grip, if (on) 1f else 0f).apply {
                duration = 220
                interpolator = android.view.animation.PathInterpolator(0.25f, 0.1f, 0.25f, 1f)
                addUpdateListener { grip = it.animatedValue as Float }
                start()
            }
        }

        override fun onTouchEvent(e: MotionEvent): Boolean {
            if (width == 0) return false
            fraction = (e.x / width).coerceIn(0f, 1f)
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { dragging = true; grow(true); parent?.requestDisallowInterceptTouchEvent(true) }
                MotionEvent.ACTION_UP -> { dragging = false; grow(false); onSeek(fraction) }
                MotionEvent.ACTION_CANCEL -> { dragging = false; grow(false) }
            }
            return true
        }

        override fun onDraw(canvas: Canvas) {
            val thick = dens * (6f + 6f * grip)
            val f = fraction.coerceIn(0f, 1f)
            val w = width.toFloat()
            val cy = height / 2f
            val rs = shader
            if (rs != null) {
                // The widget is 38dp tall around a 6dp track; the head's glow fills that height.
                val ch = thick * 38f / 6f
                rs.setFloatUniform("uResolution", w, ch)
                rs.setFloatUniform("uTrackCanvasSize", w, ch)
                rs.setFloatUniform("uTrackPosition", 0f, ch / 2f)
                rs.setFloatUniform("uTrackSize", w, thick)
                rs.setFloatUniform("uTrackProgress", f)
                paint.shader = rs
                paint.colorFilter = gain
                canvas.save()
                canvas.translate(0f, cy - ch / 2f)
                canvas.drawRect(0f, 0f, w, ch, paint)
                canvas.restore()
                return
            }
            paint.shader = null
            paint.colorFilter = null
            paint.color = 0x4DFFFFFF
            canvas.drawRoundRect(0f, cy - thick / 2f, w, cy + thick / 2f, thick / 2f, thick / 2f, paint)
            paint.color = 0xFFFFFFFF.toInt()
            canvas.drawRoundRect(0f, cy - thick / 2f, maxOf(thick, w * f), cy + thick / 2f, thick / 2f, thick / 2f, paint)
        }
    }

    private companion object {
        /**
         * WindowManager.LayoutParams.TYPE_SYSTEM_DIALOG, under SystemUI's INTERNAL_SYSTEM_WINDOW. Not
         * the secure system overlay: the window manager makes those untouchable.
         */
        const val TYPE_REAR = 2008
        const val OUTER_WIDTH_DP = 444f
        const val LIT_HZ = 120f
        const val DARK_HZ = 60f
        const val TICK_MS = 500L
        const val FADE_MS = 300L
        /**
         * xiaomi.sensor.back_cct, CIT's "BackDAC": the colour sensor by the outer screen, its lux
         * at [BACK_LUX_INDEX] (after the colour temperature).
         */
        const val BACK_LUX_TYPE = 33171058
        const val BACK_LUX_INDEX = 3
        const val LUX_UNKNOWN = -1f
        /** Proximity Back: the proximity sensor by the outer screen. */
        const val BACK_PROX_TYPE = 33171123
        const val NEAR_CM = 5f
        const val COVER_GRACE_MS = 5000L
        const val AOD_DIM = 0.85f
        const val LIGHT_MS = 800L

        /** How much black over it: 0.6 in the dark, none from 1000 lux up, along log10 of the light. */
        /**
         * The panel's top before high brightness mode, as its DisplayBrightnessController reports
         * it (mCurrentMaxBrightness 0.4999 on the MIX Flip 2, both screens).
         * shortcut: measured on ruyi, read it from the display's config if bixi differs.
         */
        const val PANEL_MAX = 0.5f
        /** HyperImmersive's: how much brighter than SystemUI's shader the bar is drawn, and the head's glow after that. */
        const val BAR_GAIN = 1.45f
        const val GLOW = 0.5f

        /** The backlight wanted for the light at the back: 1% in the dark, full from 10000 lux. */
        fun backlightFor(lux: Float): Float =
            if (lux < 0f) 0.1f
            else Math.pow((kotlin.math.log10(lux + 1f) / 4f).toDouble(), 1.5).toFloat().coerceIn(0.01f, 1f)

        fun dimFor(lux: Float): Float =
            if (lux < 0f) 0.25f else 0.6f * (1f - (kotlin.math.log10(maxOf(lux, 1f)) / 3f)).coerceIn(0f, 1f)
        // Measured off the outer lock screen turned 180° (1208 x 1392 px at 2.72).
        const val CLOCK_COL_DP = 164f
        const val CARD_MARGIN_DP = 18f
        const val CARD_HEIGHT_DP = 142f
        const val CARD_RADIUS_DP = 28f
    }
}

/** The player's previous, play, pause and next marks, drawn in white. */
private class TransportIcon(kind: Int) : Drawable() {
    var kind = kind
        set(v) { if (field != v) { field = v; invalidateSelf() } }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt() }
    private val path = Path()

    override fun draw(canvas: Canvas) {
        val b = bounds
        val s = minOf(b.width(), b.height()).toFloat()
        val l = b.exactCenterX() - s / 2f
        val t = b.exactCenterY() - s / 2f
        val r = s * 0.08f
        path.reset()
        when (kind) {
            PLAY -> { path.moveTo(l + s * 0.2f, t); path.lineTo(l + s * 0.95f, t + s / 2f); path.lineTo(l + s * 0.2f, t + s); path.close() }
            PAUSE -> {
                path.addRoundRect(l + s * 0.18f, t, l + s * 0.4f, t + s, r, r, Path.Direction.CW)
                path.addRoundRect(l + s * 0.6f, t, l + s * 0.82f, t + s, r, r, Path.Direction.CW)
            }
            PREV, NEXT -> {
                path.addRoundRect(l, t + s * 0.1f, l + s * 0.14f, t + s * 0.9f, r, r, Path.Direction.CW)
                path.moveTo(l + s, t + s * 0.1f); path.lineTo(l + s * 0.2f, t + s / 2f); path.lineTo(l + s, t + s * 0.9f); path.close()
            }
        }
        val save = canvas.save()
        if (kind == NEXT) canvas.scale(-1f, 1f, b.exactCenterX(), b.exactCenterY())
        canvas.drawPath(path, paint)
        canvas.restoreToCount(save)
    }

    override fun setAlpha(alpha: Int) { paint.alpha = alpha }
    override fun setColorFilter(cf: ColorFilter?) { paint.colorFilter = cf }
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT

    companion object {
        const val PREV = 0
        const val PLAY = 1
        const val PAUSE = 2
        const val NEXT = 3
    }
}
