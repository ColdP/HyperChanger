// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 Lewewe (HyperMusicCover-Enhanced, https://github.com/Lewewe/HyperMusicCover-Enhanced)
package com.os4.musiccover

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.app.ActivityOptions
import android.app.PendingIntent
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.service.notification.StatusBarNotification
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.animation.PathInterpolator
import java.lang.ref.WeakReference
import java.util.WeakHashMap

/** Remap compact native islands while retaining HyperOS expansion, launch and touch handling. */
object IslandIphoneGestures {
    private const val CONTENT = "miui.systemui.dynamicisland.window.content.DynamicIslandContentView"
    private const val WINDOW = "miui.systemui.dynamicisland.window.DynamicIslandWindowView"
    private const val TOUCH = "miui.systemui.dynamicisland.touch.domain.interactor.DynamicIslandTouchInteractor"
    private val EXPANDED_Y_CALLERS = listOf(
    "miui.systemui.dynamicisland.anim.DynamicIslandAnimationDelegate",
    "miui.systemui.dynamicisland.anim.ui.animator.FakeViewAnimator",
    "miui.systemui.dynamicisland.anim.ui.animator.IslandAnimStateFactory",
    "miui.systemui.dynamicisland.anim.ui.animator.IslandGestureAnimator",
    "miui.systemui.dynamicisland.anim.ui.animator.IslandSwipeAnimator",
    "miui.systemui.dynamicisland.device.strategy.PhoneDynamicIslandAnimationDelegateHelper",
    "miui.systemui.dynamicisland.event.DynamicIslandEventCoordinator",
    "miui.systemui.dynamicisland.window.DynamicIslandWindowView",
    "miui.systemui.dynamicisland.window.content.DynamicIslandBaseContentView",
    "miui.systemui.dynamicisland.window.content.DynamicIslandContentFakeView",
    "miui.systemui.dynamicisland.window.content.DynamicIslandContentView",
    // containerClipRadius() is inlined the same way, so the 50dp corner never reached the outline.
    "miui.systemui.dynamicisland.anim.ui.animator.IslandPropertyUpdater",
    "miui.systemui.dynamicisland.anim.ui.animator.IslandPropertyUpdater\$updateContainer\$1",
    "miui.systemui.dynamicisland.anim.ui.animator.IslandPropertyUpdater\$updateContainer\$2",
)
private const val BASE ="miui.systemui.dynamicisland.window.content.DynamicIslandBaseContentView"
    private const val COORDINATOR = "miui.systemui.dynamicisland.event.DynamicIslandEventCoordinator"
    private const val UPDATER = "miui.systemui.dynamicisland.anim.ui.animator.IslandPropertyUpdater"
    private const val DELEGATE = "miui.systemui.dynamicisland.anim.DynamicIslandAnimationDelegate"
    private const val CAMERA_GAP_DP = 6f
    private const val GESTURE = "miui.systemui.dynamicisland.anim.ui.animator.IslandGestureAnimator"
    private const val MEDIA_BINDER =
        "com.android.systemui.statusbar.notification.mediaisland.MiuiIslandMediaViewBinderImpl"
    private const val FAKE_ANIMATOR = "miui.systemui.dynamicisland.anim.ui.animator.FakeViewAnimator"
    private const val HOLD_LIMIT_MS = 3000L
    private const val HOLD_SETTLE_MS = 220f
    /** From the parting of a closing card to that of two islands under a landed app. */
    private const val LAND_PART_MS = 330L
    // iPhone's artwork while paused, measured frame by frame from a recording.
    private const val PAUSED_SCALE = 0.798f
    private const val PAUSED_DIM = 0.5f
    private const val SKIP_SETTLE_MS = 2000L
    /** Far enough that a turning artwork keeps its height. */
    private const val FLIP_CAMERA = 13000f
    // ConstraintLayout.LayoutParams.UNSET and PARENT_ID.
    private const val UNSET = -1
    private const val PARENT = 0
    // iPhone's expanded player, measured: a 1111 px card with 202 px artwork 67 px in, corners of
    // 48, and text 55 px from it, title and artist both of about 50.
    private const val ART_WIDTH = 202f / 1111f
    private const val ART_INSET = 67f / 1111f
    private const val ART_RADIUS = 48f / 202f
    private const val TEXT_GAP = 55f / 1111f
    private const val TEXT_SIZE = 50f / 1111f
    // The waveform's centre sits at 153 on iPhone's card and 123.5 on HyperOS's, both 1161 px wide.
    private const val WAVE_DROP = 29.5f / 1161f
    // The 60 px iPhone keeps under the artwork, less the 9 left under it on a 1161 px card.
    private const val CARD_EXTRA = 51f / 1161f
    /** How far the progress row and the buttons move up, closing in on the artwork and each other. */
    private const val BAR_UP = 2f / 1161f
    private const val BUTTONS_UP = 16f / 1161f
    // iPhone's times: 11 pt on a 371 pt card, 28 px of 424 in from its edges, close to the bar.
    private const val TIME_SIZE = 11f / 371f
    private const val TIME_EDGE = 28f / 424f
    private const val TIME_GAP = 10f / 424f
    private val SIDES = arrayOf("leftToLeft", "leftToRight", "rightToLeft", "rightToRight")
    private const val SEEK_APPLIER =
        "com.android.systemui.statusbar.notification.mediacontrol.MiuiSeekBarRenderStateApplier"
    private const val ALBUM_FLIP =
        "com.android.systemui.statusbar.notification.mediacontrol.MiuiMediaAlbumAnimationUtils"
    private const val MEDIA_CARD =
        "com.android.systemui.statusbar.notification.mediaisland.PlayerIslandConstraintLayout"
    private const val STATE_HANDLER = "miui.systemui.dynamicisland.event.handler.StateHandler"
    private const val ANIM = "com.android.systemui.statusbar.notification.DynamicIslandWindowAnimController"
    private const val PIN = "com.android.systemui.statusbar.notification.utils.DynamicIslandMiniWindowHelper"
    /** Long enough for SystemUI's open-app callback, short enough not to style a later launch. */
    private const val LAUNCH_WINDOW_MS = 1500L
    private const val GHOST_MS = 430L
    /** Above HyperOS's big pill at 3 and its glow one above that. */
    private const val CARD_Z = 5f
    private const val OTHERS_OUT_MS = 120L
    private const val OTHERS_BACK_DELAY_MS = 150L
    private const val OTHERS_BACK_MS = 200L
    private val loaders = java.util.Collections.newSetFromMap(WeakHashMap<ClassLoader, Boolean>())
    private val main = Handler(Looper.getMainLooper())
    private val expanding = ThreadLocal<Any>()
    private val releaseClicks = WeakHashMap<Any, Boolean>()
    @Volatile private var active = false
    @Volatile private var landing = false
    @Volatile private var top = false
    @Volatile private var focusBlack = true
    @Volatile private var radiusDp = IslandGesturePolicy.DEFAULT_RADIUS_DP
    private var loaderWatch = false
    private val hostLoaders = java.util.Collections.newSetFromMap(WeakHashMap<ClassLoader, Boolean>())

    /** A compact tap's island bounds, consumed by SystemUI's default open-app animation. */
    private class Launch(val pkg: String, view: View, val bounds: Rect, val at: Long) {
        val view = WeakReference(view)
    }
    @Volatile private var launch: Launch? = null

    @JvmStatic fun enabled(): Boolean = active
    @JvmStatic fun topEnabled(): Boolean = top
    /** The saved switch: apps closing into the camera. Held off where the card at the camera is. */
    @JvmStatic fun landingWanted(): Boolean = landing
    @JvmStatic fun configureLanding(on: Boolean) { landing = on }
    private val tablet by lazy { Main.sysProp("ro.build.characteristics").contains("tablet") }
    @JvmStatic fun landingEnabled(): Boolean = landing && !tablet && !MediaCardRuntime.colorOs()
    @Volatile private var wantTop = false
    /** The saved switch, which is what is stored and shown even while the ColorOS style holds it off. */
    @JvmStatic fun topWanted(): Boolean = wantTop
    /** The player style moved: re-decide with the saved switch, doing nothing if the answer is the same. */
    @JvmStatic fun styleChanged() = applyTop(wantTop, always = false)
    /** Read on every expansion, so a change applies from the next one without a restart. */
    @JvmStatic fun configureTop(want: Boolean) = applyTop(want, always = true)
    private fun applyTop(want: Boolean, always: Boolean) {
        wantTop = want
        // Never on a tablet: its island sits by the clock on the left, not at a camera. Nor under the
        // ColorOS 17 player style, whose island card has its own layout; the saved choice comes back with HyperOS.
        val on = want && !Main.sysProp("ro.build.characteristics").contains("tablet") && !MediaCardRuntime.colorOs()
        if (!always && top == on) return
        val changed = top != on
        top = on
        // Before the player style lays the card out again: given back after, HyperOS's own places
        // landed on top of the ColorOS 17 card's.
        if (!on) {
            if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) giveBackCards()
            else main.post { giveBackCards() }
        }
        if (changed) MediaCardRuntime.islandThemeForced()
        main.post {
            blackenAllFocus()
            islandWindows.strongCopy().forEach(::syncOthers)
        }
        main.post { resizeFullWidthCards() }
        replaceAllText()
    }
    @JvmStatic fun focusBlack(): Boolean = focusBlack
    @JvmStatic fun configureFocusBlack(on: Boolean) {
        focusBlack = on
        main.post {
            blackenAllFocus()
            islandWindows.strongCopy().forEach(::syncOthers)
        }
    }
    @JvmStatic fun radiusDp(): Int = radiusDp
    @JvmStatic fun configureRadius(dp: Int) {
        radiusDp = IslandGesturePolicy.radius(dp)
        main.post { resizeFullWidthCards() }
        replaceAllText()
    }
    @JvmStatic fun configure(on: Boolean) {
        active = on
        if (!on) main.post { releaseClicks.clear() }
    }

    @JvmStatic @Synchronized fun install(loader: ClassLoader) {
        installLaunchAnimation(loader)
        IslandFlight.install(loader)
        installMediaCardWidth(loader)
        tryInstall(loader)
        if (loaders.isNotEmpty() || loaderWatch) return
        loaderWatch = true
        runCatching {
            Xp.hookAllConstructors(Class.forName("dalvik.system.BaseDexClassLoader")) { chain ->
                val result = chain.proceed()
                if (loaders.isEmpty()) (chain.thisObject as? ClassLoader)?.let(::tryInstall)
                result
            }
        }.onFailure { Xp.w("Island gestures loader unavailable: $it") }
    }

    @Synchronized private fun tryInstall(loader: ClassLoader) {
        if (loader in loaders) return
        val content = runCatching { Xp.findClass(CONTENT, loader) }.getOrNull() ?: return
        // The plugin's loader, found here, is the one the round ends need; it works without gestures.
        IslandRoundEnds.install(loader)
        IslandLength.install(loader)
        val window = runCatching { Xp.findClass(WINDOW, loader) }.getOrNull() ?: return
        val touch = runCatching { Xp.findClass(TOUCH, loader) }.getOrNull() ?: return
        // Resolve the native entry points before installing anything on an unknown OEM build.
        // All required entry points or none: a partial set could swallow taps or leave a stale
        // release-click consumer without the touch hook that clears it.
        if (!declares(content, "handleOpenApp") || !declares(content, "onIslandClick") ||
            !declares(window, "onLongPress") || !declares(window, "dispatchTouchEvent") ||
            !declares(touch, "performLongClick")) {
            Xp.w("Island gestures unsupported on this SystemUI plugin build")
            return
        }
        loaders.add(loader)
        runCatching {
            Xp.hookAll(content, "onIslandClick") { chain ->
                val owner = chain.thisObject ?: return@hookAll chain.proceed()
                if (!active || expanding.get() === owner) return@hookAll chain.proceed()
                if (releaseClicks.remove(owner) == true) return@hookAll null
                if (!compact(owner)) return@hookAll chain.proceed()
                val data = call(owner, "getCurrentIslandData") ?: return@hookAll chain.proceed()
                val extras = call(data, "getExtras") as? Bundle ?: return@hookAll chain.proceed()
                val notification = runCatching {
                    extras.getParcelable("miui.sbn", StatusBarNotification::class.java)
                }.getOrNull()
                val pending = runCatching {
                    extras.getParcelable("miui.pending.intent", PendingIntent::class.java)
                }.getOrNull()
                if (notification?.notification?.contentIntent == null && pending == null)
                    return@hookAll chain.proceed()
                if (!clickAllowed(owner)) return@hookAll null
                rememberLaunch(owner, extras.getString("miui.pkg.name"))
                // Captured before the launch: HyperOS hides the island as soon as the app opens.
                val ghost = launch?.let { snapshot(owner as View, it.bounds) }
                // OEM launch handles keyguard dismissal, PendingIntent and its app animation.
                try {
                    Xp.callMethod(owner, "handleOpenApp", notification)
                    ghost?.let { dissolve(owner as View, it) }
                    null
                }
                catch (t: Throwable) {
                    launch = null
                    Xp.w("Island gestures app launch failed: $t")
                    chain.proceed()
                }
            }
            Xp.hookAll(touch, "performLongClick") { chain ->
                val interactor = chain.thisObject ?: return@hookAll chain.proceed()
                if (!active || field(interactor, "downInExpanded") == true)
                    return@hookAll chain.proceed()
                val nativeWindow = field(interactor, "windowView") ?: return@hookAll chain.proceed()
                val owner = when {
                    field(interactor, "downInShowOnceIsland") == true ->
                        call(call(field(interactor, "showOnceIslandHandler"), "get"), "getCurrent")
                    field(interactor, "downInBigIsland") == true -> call(nativeWindow, "getCurrentBigIslandState")
                    field(interactor, "downInSmallIsland") == true -> call(nativeWindow, "getCurrentSmallIslandState")
                    else -> null
                } ?: return@hookAll chain.proceed()
                // Do not inherit the OEM region/share restriction on its long-press action.
                if (!canExpand(owner)) return@hookAll chain.proceed()
                val oldLongClick = field(interactor, "longClickReceived") as? Boolean
                    ?: return@hookAll chain.proceed()
                // Native gesture bookkeeping must see the hold, or its release becomes a tap.
                if (!setFlag(interactor, "longClickReceived", true)) return@hookAll chain.proceed()
                val coordinator = call(owner, "getDynamicIslandEventCoordinator")
                if (coordinator != null) runCatching { Xp.callMethod(coordinator, "resetPress",
                    field(interactor, "downInBigIsland") == true,
                    field(interactor, "downInSmallIsland") == true, false) }
                if (expand(owner)) true else {
                    setFlag(interactor, "longClickReceived", oldLongClick)
                    chain.proceed()
                }
            }
            Xp.hookAll(window, "onLongPress") { chain ->
                if (!active) return@hookAll chain.proceed()
                val owner = chain.args.getOrNull(1) ?: chain.args.firstOrNull()
                    ?: return@hookAll chain.proceed()
                if (!canExpand(owner)) return@hookAll chain.proceed()
                // This path has no long-click handler of HyperOS's to give the feedback.
                if (expand(owner)) {
                    (owner as? View)?.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                    null
                } else chain.proceed()
            }
            // Optional: builds without direct-intent routing already expand on onIslandClick.
            if (declares(content, "interceptClickForDirectIntent"))
                Xp.hookAll(content, "interceptClickForDirectIntent") { chain ->
                    if (active && expanding.get() === chain.thisObject) false else chain.proceed()
                }
            Xp.hookAll(window, "dispatchTouchEvent") { chain ->
                val event = chain.args.firstOrNull() as? MotionEvent
                // A tap while the app is still flying in would open an island that is not there yet.
                if (event?.actionMasked == MotionEvent.ACTION_DOWN) landingTouch = SystemClock.uptimeMillis() < opensAt
                if (landingTouch) return@hookAll true
                if (releaseClicks.isEmpty()) return@hookAll chain.proceed()
                if (event?.actionMasked == MotionEvent.ACTION_DOWN) releaseClicks.clear()
                val result = chain.proceed()
                if (releaseClicks.isNotEmpty() && (event?.actionMasked == MotionEvent.ACTION_UP ||
                        event?.actionMasked == MotionEvent.ACTION_CANCEL)) {
                    val owners = releaseClicks.keys.strongCopy()
                    // Native click delivery may be posted; consume only the hold's release.
                    main.postDelayed({ owners.forEach { releaseClicks.remove(it) } }, 150L)
                }
                result
            }
            installExpandedTop(loader)
            installMiniWindowDrag(loader)
            installHold(loader)
            installLanding(loader)
            installRanking(loader)
        installOpenFromSmall(loader)
            IslandMorph.install(loader)
            TabletIslandLeft.install(loader)
            Xp.log("Island gestures installed")
        }.onFailure { Xp.w("Island gestures hooks unavailable: $it") }
    }

    /**
     * iPhone keeps the music as the main island, whichever came last: an app closed into the camera
     * next to it, a timer or a stopwatch, becomes the small one and the music keeps its cover and
     * waveform. HyperOS ranks those ongoing islands above the music; one of higher priority, a call,
     * still wins.
     */
    /**
     * HyperOS opens an app out of the camera unless its island is expanded, so one tapped in the small island burst out
     * of the main one as a black blob. It opens out of the small island now, which HyperOS stretches into it.
     */
    private fun installOpenFromSmall(loader: ClassLoader) {
        runCatching {
            val controller = Xp.findClass("miui.systemui.dynamicisland.window.DynamicIslandWindowViewController", loader)
            Xp.hookAll(controller, "sendWindowAnimEventForLinkage") { chain ->
                val out = chain.proceed()
                val event = chain.args.getOrNull(0) as? String
                val position = out as? android.os.Bundle
                if (!iphoneMotion() || event != "request_open_position" || position == null) return@hookAll out
                runCatching {
                    val pkg = (chain.args.getOrNull(3) as? android.os.Bundle)?.getString("packageName") ?: return@runCatching
                    val content = (Xp.callMethod(call(chain.thisObject, "getView"), "requestHasIsland", pkg) as? List<*>)
                        ?.firstOrNull() ?: return@runCatching
                    if (call(content, "getState")?.javaClass?.simpleName != "SmallIsland") return@runCatching
                    val small = call(content, "getSmallIslandView") as? View ?: return@runCatching
                    val from = position.getParcelable("position", Rect::class.java) ?: return@runCatching
                    val at = IntArray(2).also(small::getLocationOnScreen)
                    from.offset(at[0] + small.width / 2 - from.centerX(), at[1] + small.height / 2 - from.centerY())
                    position.putParcelable("position", from)
                }.onFailure { Xp.w("Island open position failed: $it") }
                out
            }
        }.onFailure { Xp.w("Island open position unavailable: $it") }
    }

    private fun installRanking(loader: ClassLoader) {
        val handler = runCatching { Xp.findClass(STATE_HANDLER, loader) }.getOrNull() ?: return
        if (!declares(handler, "compareState")) return
        runCatching {
            Xp.hookAll(handler, "compareState") { chain ->
                val held = chain.args.getOrNull(0)
                val incoming = chain.args.getOrNull(1)
                if (!iphoneMotion() || held == null || incoming == null) return@hookAll chain.proceed()
                runCatching {
                    fun data(v: Any, name: String) = call(call(v, "getCurrentIslandData"), name)
                    fun music(v: Any) = (data(v, "getExtras") as? android.os.Bundle)?.getBundle("miui.focus.pics")
                        ?.containsKey("miui_media_album_icon") == true
                    IslandGesturePolicy.musicRanks(music(held), music(incoming),
                        data(held, "getPriority") as? Int ?: 1, data(incoming, "getPriority") as? Int ?: 1)
                }.onFailure { Xp.w("Island ranking failed: $it") }.getOrNull() ?: chain.proceed()
            }
        }.onFailure { Xp.w("Island ranking unavailable: $it") }
    }

    /** The island being held, or settling after it. */
    private class Hold(val view: View, val start: Long, val duration: Long) {
        var released = 0L
        var animator: ValueAnimator? = null
        var mate: View? = null
    }

    private val holds = WeakHashMap<View, Hold>()
    /** When the island of the app flying in starts to open; 0 with none on its way. */
    private var opensAt = 0L
    private var landingTouch = false

    /** iPhone's shapes for an island opening, closing and parting: with its gestures, on a phone. */
    @JvmStatic fun iphoneMotion(): Boolean = active && !tablet && !MediaCardRuntime.colorOs()

    /**
     * A held compact island grows steadily about its middle until it bursts open, as on iPhone,
     * in place of the shrink HyperOS plays on press. Released or expanding, it settles back.
     */
    private fun installHold(loader: ClassLoader) {
        val gesture = runCatching { Xp.findClass(GESTURE, loader) }.getOrNull() ?: return
        if (!declares(gesture, "onPress") || !declares(gesture, "resetPress")) return
        runCatching {
            Xp.hookAll(gesture, "onPress") { chain ->
                val view = chain.args.firstOrNull() as? View ?: return@hookAll chain.proceed()
                if (!compact(view)) return@hookAll chain.proceed()
                startHold(view)
                null
            }
            Xp.hookAll(gesture, "resetPress") { chain ->
                (chain.args.firstOrNull() as? View)?.let { holds[it]?.let(::releaseHold) }
                chain.proceed()
            }
        }.onFailure { Xp.w("Island hold animation unavailable: $it") }
    }

    private fun startHold(view: View) {
        holds[view]?.animator?.cancel()
        val hold = Hold(view, SystemClock.uptimeMillis(),
            android.view.ViewConfiguration.getLongPressTimeout().toLong())
        holds[view] = hold
        if (iphoneMotion()) hold.mate = IslandMorph.mate(view)
        islandBounds(view)?.let {
            view.pivotX = it.exactCenterX()
            view.pivotY = it.exactCenterY()
        }
        hold.animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 1000L
            repeatCount = ValueAnimator.INFINITE
            addUpdateListener { stepHold(hold) }
            start()
        }
    }

    /**
     * As on iPhone, an app closing into its island slides behind the camera, which swells black
     * over it, shrinks back to the island's height and then shoots out sideways. HyperOS keeps the
     * real island hidden until about 0.9 s into the close and draws a copy on the shrinking app
     * instead, so the real one is shown early and the copy is not.
     */
    private fun installLanding(loader: ClassLoader) {
        val fake = runCatching { Xp.findClass(FAKE_ANIMATOR, loader) }.getOrNull() ?: return
        runCatching {
            for (name in listOf("fakeViewToBigIsland", "fakeViewToSmallIsland")) if (declares(fake, name))
                Xp.hookAll(fake, name) { chain ->
                    val result = chain.proceed()
                    val view = chain.args.getOrNull(0) as? View
                    val delegate = field(chain.thisObject!!, "delegate")
                    if (view != null && delegate != null && landsHere(view) && chain.args.getOrNull(1) == true &&
                        call(delegate, "getIslandWindowAnimRunning") == true)
                        runCatching { land(view, delegate) }.onFailure { Xp.w("Island landing failed: $it") }
                    result
                }
        }.onFailure { Xp.w("Island landing animation unavailable: $it") }
    }

    private fun land(view: View, delegate: Any) {
        // Still as small as the camera here: HyperOS widens it while the app comes in.
        var bounds = islandBounds(view) ?: return
        val small = call(view, "getState")?.javaClass?.simpleName == "SmallIsland"
        // Beside another island both run together at the camera and part again, as on iPhone.
        val mate = if (iphoneMotion()) IslandMorph.mate(view) else null
        val content = call(view, if (small) "getSmallIslandView" else "getBigIslandView") as? View
        val copy = call(view, "getFakeView") as? View
        holds[view]?.animator?.cancel()
        val hold = Hold(view, SystemClock.uptimeMillis(), 0L)
        holds[view] = hold
        opensAt = hold.start + IslandGesturePolicy.LAND_OPEN_MS
        val at = IntArray(2).also(view::getLocationOnScreen)
        val lens = if (mate == null) null
            else cutout(view.rootView, Rect(0, bounds.top, view.width, bounds.bottom)).exactCenterX()
        val camera = cutout(view, bounds)
        // A small island is its whole view moved aside, which HyperOS may still be animating.
        fun cameraX() = lens?.let { it - view.translationX } ?: camera.exactCenterX()
        if (lens != null) camera.offsetTo((cameraX() - camera.width() / 2f).toInt(), camera.top)
        mate?.let { IslandMorph.landing(it, lens!!, hold.start) }
        val flight = IslandFlight.start(call(view, "getPkgName") as? String,
            Rect(camera).apply { offset(at[0], at[1]) }, view.rootView.width)
        view.pivotY = bounds.exactCenterY()
        // Opened by clipping, not stretching, so its ends stay round.
        var native = view.outlineProvider
        var open = 0f
        val opening = object : android.view.ViewOutlineProvider() {
            override fun getOutline(v: View, o: android.graphics.Outline) {
                // HyperOS keeps the island's bounds up to date from its own outline.
                native?.getOutline(v, o)
                islandBounds(v)?.let { bounds = it }
                val r = bounds.height() / 2f
                val cx = cameraX()
                o.setRoundRect((cx - r + (bounds.left - cx + r) * open).toInt(), bounds.top,
                    (cx + r + (bounds.right - cx - r) * open).toInt(), bounds.bottom, r)
            }
        }
        // The cover and the waveform, which ride on the two ends.
        val left = if (small) null else call(view, "getBigIslandAreaLeft") as? View
        val right = if (small) null else call(view, "getBigIslandAreaRight") as? View
        val ride = android.graphics.Matrix()
        var shown = false
        var swallowed = false
        // HyperOS puts its own back with every step of its closing animation, in some frames after
        // ours, which showed the island at its full width: the last word is just before drawing.
        val clip = android.view.ViewTreeObserver.OnPreDrawListener {
            if (shown) {
                if (view.outlineProvider !== opening) {
                    native = view.outlineProvider
                    view.outlineProvider = opening
                    view.clipToOutline = true
                }
                view.invalidateOutline()
            }
            true
        }
        val tree = view.viewTreeObserver
        tree.addOnPreDrawListener(clip)
        // Transition alpha, because HyperOS animates the ordinary one of these views itself.
        copy?.transitionAlpha = 0f
        content?.transitionAlpha = 0f
        hold.animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = IslandGesturePolicy.LAND_END_MS
            repeatCount = ValueAnimator.INFINITE
            addUpdateListener {
                val ms = android.view.animation.AnimationUtils.currentAnimationTimeMillis() - hold.start
                // Reopened, or swiped again on its way, which makes HyperOS cut the close short.
                if (ms >= IslandGesturePolicy.LAND_END_MS || !landsHere(view) || !view.isAttachedToWindow ||
                    !shown && call(delegate, "getIslandWindowAnimRunning") != true) {
                    cancel()
                    return@addUpdateListener
                }
                islandBounds(view)?.let { bounds = it }
                if (ms < IslandGesturePolicy.FLIGHT_MS) flight?.let { IslandFlight.frame(it, ms, mate != null) }
                else if (!swallowed) {
                    swallowed = true
                    flight?.let(IslandFlight::hide)
                }
                if (ms < IslandGesturePolicy.LAND_START_MS) return@addUpdateListener
                if (!shown) {
                    shown = true
                    view.visibility = View.VISIBLE
                    (call(view, "getBackgroundView") as? View)?.visibility = View.VISIBLE
                }
                // Sized after the whole island: its bounds are still on their way there.
                val full = IslandFlight.island ?: bounds
                // Beside another island it stays inside that one's shape, which does the bounce.
                val height = (IslandGesturePolicy.landHeight(ms, camera.height() / full.height().toFloat()) *
                    full.height() / bounds.height()).let { if (mate != null) minOf(it, 1f, IslandGesturePolicy.besideHeight(ms)) else it }
                val width = IslandGesturePolicy.landWidth(ms, camera.width() / full.width().toFloat(),
                    full.height() / full.width().toFloat()) * full.width() / bounds.width() / height
                val round = bounds.height() / bounds.width().toFloat()
                open = if (small) IslandGesturePolicy.landOpen(ms) else ((width - round) / (1f - round)).coerceIn(0f, 1f)
                val shut = 1f - open
                val cx = cameraX()
                val half = bounds.height() / 2f
                // Not their translation, which HyperOS animates itself.
                left?.setAnimationMatrix(ride.apply { setTranslate(shut * (cx - half - bounds.left), 0f) })
                right?.setAnimationMatrix(ride.apply { setTranslate(shut * (cx + half - bounds.right), 0f) })
                view.pivotX = cx
                view.scaleX = height * if (small) 1f else maxOf(1f, width)
                view.scaleY = height
                val sharp = IslandGesturePolicy.landContent(ms)
                content?.transitionAlpha = sharp
                val blur = (1f - sharp) * bounds.height() / 8f
                content?.setRenderEffect(if (blur < 0.5f) null else
                    android.graphics.RenderEffect.createBlurEffect(blur, blur, android.graphics.Shader.TileMode.DECAL))
                if (mate != null) IslandMorph.join(view, mate, IslandGesturePolicy.neckLeft(ms - LAND_PART_MS), RectF(
                    cx - half + (bounds.left - cx + half) * open, bounds.top.toFloat(),
                    cx + half + (bounds.right - cx - half) * open, bounds.bottom.toFloat()))
                // The window comes up into the one beside it like a drop, before it fades.
                if (mate != null && flight != null && ms < IslandGesturePolicy.FLIGHT_MS) IslandFlight.drop(ms)?.let {
                    IslandMorph.joinDrop(mate, it, IslandGesturePolicy.flightFade(ms))
                }
            }
            // Cancelled too when a press or the next close takes over the same island.
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    opensAt = 0L
                    if (tree.isAlive) tree.removeOnPreDrawListener(clip)
                    flight?.let(IslandFlight::end)
                    if (mate != null) {
                        IslandMorph.cancel(mate)
                        IslandMorph.drop(view)
                    }
                    if (shown) {
                        if (view.outlineProvider === opening) view.outlineProvider = native
                        content?.setRenderEffect(null)
                        left?.setAnimationMatrix(null)
                        right?.setAnimationMatrix(null)
                    }
                    if (holds[view] === hold) holds.remove(view)
                    view.scaleX = 1f
                    view.scaleY = 1f
                    copy?.transitionAlpha = 1f
                    content?.transitionAlpha = 1f
                }
            })
            start()
        }
    }

    private fun releaseHold(hold: Hold) {
        if (hold.released == 0L) hold.released = SystemClock.uptimeMillis()
    }

    private fun stepHold(hold: Hold) {
        val now = SystemClock.uptimeMillis()
        val ms = now - hold.start
        // shortcut: a press HyperOS never resets settles after this long, rather than held for good.
        if (ms > HOLD_LIMIT_MS) releaseHold(hold)
        val settled = if (hold.released == 0L) 0f else (now - hold.released) / HOLD_SETTLE_MS
        if (settled >= 1f) {
            hold.animator?.cancel()
            holds.remove(hold.view)
            hold.view.scaleX = 1f
            hold.view.scaleY = 1f
            hold.mate?.let { IslandMorph.drop(hold.view) }
            return
        }
        val left = (1f - settled) * (1f - settled)
        val scale = 1f + (IslandGesturePolicy.holdScale(ms, hold.duration) - 1f) * left
        hold.view.scaleX = scale
        hold.view.scaleY = scale
        // Opening, the two are already running together in IslandMorph.
        // Only into a card at the camera: HyperOS's own, below it, leaves the two apart.
        hold.mate?.takeIf { compact(hold.view) && top }?.let {
            IslandMorph.join(hold.view, it, (ms / hold.duration.toFloat()).coerceIn(0f, 1f) * left, null)
        }
    }

    /**
     * HyperOS opens a compact island's app with ActivityOptions.makeBasic(): the island vanishes
     * and the app simply appears. For our tap only, grow the app from the island instead. Pin
     * mode, keyguard, element transitions and every native expanded-island launch are untouched.
     */
    private fun installLaunchAnimation(loader: ClassLoader) {
        if (loader in hostLoaders) return
        val anim = runCatching { Xp.findClass(ANIM, loader) }.getOrNull() ?: return
        if (!declares(anim, "openAppUseDefaultAnim")) return
        hostLoaders.add(loader)
        runCatching {
            Xp.hookAll(anim, "openAppUseDefaultAnim") { chain ->
                val pkg = chain.args.getOrNull(0) as? String
                val intent = chain.args.getOrNull(1) as? PendingIntent
                val source = takeLaunch(pkg)
                if (!active || source == null || intent == null || !intent.isActivity)
                    return@hookAll chain.proceed()
                val view = source.view.get()
                if (view == null || !view.isAttachedToWindow) return@hookAll chain.proceed()
                // Native swaps pinned apps to a launcher intent; keep that path entirely native.
                val pinned = runCatching {
                    Xp.findClass(PIN, loader).getMethod("isPinMode", String::class.java,
                        PendingIntent::class.java).invoke(null, pkg, intent) as Boolean
                }.getOrNull()
                if (pinned != false) return@hookAll chain.proceed()
                val options = runCatching {
                    val b = source.bounds
                    ActivityOptions.makeScaleUpAnimation(view, b.left, b.top, b.width(), b.height()).also {
                        // The same launch policy as native makeBasic() in this method.
                        Xp.callMethod(it, "setPendingIntentLaunchFlags", Intent.FLAG_ACTIVITY_NEW_TASK)
                        it.setPendingIntentBackgroundActivityStartMode(
                            @Suppress("DEPRECATION") ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
                    }
                }.getOrElse {
                    Xp.w("Island launch animation unavailable: $it")
                    return@hookAll chain.proceed()
                }
                runCatching { Xp.setObjectField(chain.thisObject!!, "mPendingIntent", intent) }
                try {
                    intent.send(null, 0, null, null, null, null, options.toBundle())
                } catch (e: PendingIntent.CanceledException) {
                    Xp.w("Island launch PendingIntent canceled: $e")
                }
                null
            }
            Xp.log("Island launch animation installed")
        }.onFailure { Xp.w("Island launch animation hook unavailable: $it") }
    }

    /** The expanded card at the camera: the pill's top and height, the lens and the radius. */
    private class TopLayout(val pillTop: Int, val pillHeight: Int, val lens: Rect, val radius: Float,
        val gap: Float)

    private fun topLayout(view: View): TopLayout? {
        if (!top) return null
        val pillTop = field(view, "islandViewMarginTop") as? Int ?: return skipTop("no islandViewMarginTop")
        val pillHeight = field(view, "islandViewHeight") as? Int ?: return skipTop("no islandViewHeight")
        if (pillTop <= 0 || pillHeight <= 0) return skipTop("pill top=$pillTop height=$pillHeight")
        val density = view.resources.displayMetrics.density
        val root = view.rootView ?: view
        // Before its first layout the island view is 0 wide, and a 1px pill at the left edge never
        // met a centred camera (17 Pro, OS4.0.10): fall back to the window, then the screen.
        val width = view.width.takeIf { it > 0 } ?: root.width.takeIf { it > 0 }
            ?: view.resources.displayMetrics.widthPixels
        val pill = Rect(0, pillTop, width, pillTop + pillHeight)
        // Wherever a camera sits in the top edge under the pill, whatever the screen's width or
        // display size: a phone set to a small display size went past the old 600dp check. Turned
        // sideways, the cutout leaves the top edge and the card goes back to HyperOS's place.
        if (topHole(root, pill) == null) return skipTop("no top cutout under pill $pill, cutout " +
            runCatching { root.rootWindowInsets?.displayCutout?.boundingRectTop }.getOrNull())
        val lens = cutout(root, pill)
        return TopLayout(pillTop, pillHeight, lens, radiusDp * density, CAMERA_GAP_DP * density)
    }

    @Volatile private var lastTopSkip: String? = null

    /** Why the card stays where HyperOS puts it, logged once per reason: reports showed nothing. */
    private fun skipTop(why: String): TopLayout? {
        if (lastTopSkip != why) {
            lastTopSkip = why
            Xp.log("Island at camera skipped: $why")
        }
        return null
    }

    /** Only when HyperOS would place the card lower, as getExpandedViewY() below decides. */
    private fun liftedLayout(view: View): TopLayout? {
        val layout = topLayout(view) ?: return null
        val native = field(view, "expandedViewY") as? Int ?: return null
        return layout.takeIf { it.pillTop < native }
    }

    /**
     * Every expanded placement - card, touch region, open/close and swipe animations, blur -
     * reads getExpandedViewY(), so answering with the pill's own top moves the card up to the
     * camera consistently; the compact window height reads the field and is left alone. As on
     * iPhone the card keeps its size: only text under the lens moves down, and text in a bottom
     * corner moves up when a rounder corner would cut it. Tablets and landscape keep HyperOS
     * placement.
     */
    private fun installExpandedTop(loader: ClassLoader) {
        val base = runCatching { Xp.findClass(BASE, loader) }.getOrNull() ?: return
        val updater = runCatching { Xp.findClass(UPDATER, loader) }.getOrNull()
        if (!declares(base, "getExpandedViewY")) {
            Xp.log("Island at camera unavailable: no getExpandedViewY")
            return
        }
        runCatching {
            Xp.hookAll(base, "getExpandedViewY") { chain ->
                val y = chain.proceed()
                if (y !is Int) return@hookAll y
                val layout = topLayout(chain.thisObject as? View ?: return@hookAll y)
                    ?: return@hookAll y
                minOf(y, layout.pillTop)
            }
            // ART inlines this one-line getter into its compiled callers (OS4.0.10), which then
            // never reach the hook: run every caller interpreted so each read goes through it.
            for (name in EXPANDED_Y_CALLERS) {
                val clazz = runCatching { Xp.findClass(name, loader) }.getOrNull() ?: continue
                for (m in clazz.declaredMethods) if (!java.lang.reflect.Modifier.isAbstract(m.modifiers))
                    runCatching { Xp.api().deoptimize(m) }
            }
            // Called when an island's expanded content is set or resized, not every frame.
            if (declares(base, "updateExpandedSize")) Xp.hookAll(base, "updateExpandedSize") { chain ->
                val owner = chain.thisObject as? View
                val args = chain.args.toTypedArray()
                val content = call(chain.args.getOrNull(2), "getView") as? View
                if (owner != null) runCatching {
                    (args.getOrNull(0) as? Int)?.let { askedWidth[owner] = it }
                    (args.getOrNull(1) as? Int)?.let {
                        val native = IslandGesturePolicy.nativeHeight(it, givenHeights[content])
                        askedHeight[owner] = native
                        args[1] = native
                    }
                    // Every card at the camera takes the even width, as on iPhone, whatever it asked.
                    if (evenMargins(owner) != null) args[0] = field(owner, "expandedViewMaxWidth")
                }.onFailure { Xp.w("Island expanded width failed: $it") }
                if (owner != null && content != null) runCatching {
                    // HyperOS clamps to this maximum; only a music card at the camera passes it.
                    nativeMaxHeight.remove(owner)?.let { Xp.setObjectField(owner, "expandedViewMaxHeight", it) }
                    val lifted = liftedLayout(owner) != null
                    val native: Int
                    val height: Int
                    if (content.javaClass.name == MEDIA_CARD) {
                        native = nativeCardHeight(content)
                        val width = args.getOrNull(0) as? Int ?: return@runCatching
                        height = if (lifted) native + cardExtra(width) else native
                    } else {
                        native = args.getOrNull(1) as? Int ?: return@runCatching
                        height = if (lifted) native + (grown[owner] ?: 0) else native
                    }
                    args[1] = height
                    if (height != native) {
                        givenHeights.getOrPut(content) { HashMap() }[height] = native
                        nativeMaxHeight[owner] = field(owner, "expandedViewMaxHeight") as Int
                        Xp.setObjectField(owner, "expandedViewMaxHeight", height)
                    }
                }.onFailure { Xp.w("Island expanded height failed: $it") }
                val result = chain.proceed(args)
                if (owner != null && content != null) {
                    // A grown card's content may keep its size, so nothing else re-places it.
                    if (content.javaClass.name != MEDIA_CARD) main.post { runCatching { placeText(owner, content) } }
                    watchContent(owner, content)
                    runCatching { blackenFocus(owner, content) }.onFailure { Xp.w("Island focus theme failed: $it") }
                }
                result
            }
            if (declares(base, "setState")) Xp.hookAll(base, "setState") { chain ->
                val result = chain.proceed()
                (chain.thisObject as? View)?.let { view -> main.post {
                    runCatching { windowOf(view)?.let(::syncOthers) }.onFailure { Xp.w("Island sync failed: $it") }
                } }
                result
            }
            // HyperOS stacks a big pill above the card. At the camera the card opens over the row.
            runCatching { Xp.findClass(DELEGATE, loader) }.getOrNull()?.let { delegate ->
                for (name in listOf("getExpandedAnimState", "getBigIslandAnimState", "getSmallIslandAnimState"))
                    Xp.hookAll(delegate, name) { chain ->
                        val result = chain.proceed()
                        runCatching { stackCard(field(chain.thisObject ?: return@hookAll result, "view") as View, name == "getExpandedAnimState") }
                            .onFailure { Xp.w("Island card stacking failed: $it") }
                        result
                    }
            }
            // A hidden island takes no touch: HyperOS finds who was touched from these rectangles.
            for (name in listOf("getBigIslandRect", "getSmallIslandRect")) if (declares(base, name))
                Xp.hookAll(base, name) { chain ->
                    if (chain.thisObject in hiddenIslands) Rect() else chain.proceed()
                }
            if (updater != null && declares(updater, "updateContainer")) Xp.hookAll(updater, "updateContainer") { chain ->
                val result = chain.proceed()
                if (hiddenIslands.isNotEmpty()) (field(chain.thisObject ?: return@hookAll result, "view") as? View)?.let {
                    if (it in hiddenIslands && !coverOthers) {
                        it.animate().cancel()
                        hiddenIslands[it] = it.alpha
                        it.alpha = 0f
                    }
                }
                result
            }
            // On dark screens HyperOS rims the expanded island: its background is drawn a stroke
            // width beyond the card and outlined in faint white, with its own smaller corners.
            // The card at the camera keeps the rim, so black shows on black (report 33), on the
            // card's corners.
            if (declares(base, "updateDarkLightMode")) Xp.hookAll(base, "updateDarkLightMode") { chain ->
                val result = chain.proceed()
                runCatching {
                    val owner = chain.thisObject as? View ?: return@runCatching
                    val background = call(owner, "getBackgroundView") as? View ?: return@runCatching
                    val expanded = chain.args.getOrNull(0)?.javaClass?.simpleName == "Expanded"
                    setRim(background, liftedLayout(owner)?.takeIf { expanded }?.radius,
                        rim = chain.args.getOrNull(2) == false)
                }.onFailure { Xp.w("Island rim update failed: $it") }
                result
            }
            if (updater != null && declares(updater, "containerClipRadius")) {
                Xp.hookAll(updater, "containerClipRadius") { chain ->
                    val r = chain.proceed()
                    val clipTop = chain.args.getOrNull(0) as? Float ?: return@hookAll r
                    val clipBottom = chain.args.getOrNull(1) as? Float ?: return@hookAll r
                    val view = field(chain.thisObject ?: return@hookAll r, "view") as? View
                        ?: return@hookAll r
                    val layout = liftedLayout(view) ?: return@hookAll r
                    val height = call(view, "getExpandedViewHeight") as? Int ?: return@hookAll r
                    IslandGesturePolicy.clipRadius(clipBottom - clipTop, layout.pillHeight.toFloat(),
                        height.toFloat(), layout.radius)
                }
            }
        }.onFailure { Xp.w("Island expanded top unavailable: $it") }
    }

    /**
     * iPhone's expanded island keeps the same gap above and at both sides. The card already
     * starts at the pill's top; HyperOS derives the card's width, its centring margin, the content
     * and fake-view sizes and the open animation from one maximum width, so that maximum is set
     * to the screen less that gap on each side before HyperOS sizes the card, and given back when
     * the setting is off.
     */
    /** Returns HyperOS's own maximum while the card is widened, null otherwise. */
    private fun evenMargins(owner: View): Int? {
        val layout = liftedLayout(owner)
        val current = field(owner, "expandedViewMaxWidth") as? Int ?: return null
        if (layout == null) {
            nativeMaxWidth.remove(owner)?.let { Xp.setObjectField(owner, "expandedViewMaxWidth", it) }
            return null
        }
        val screen = owner.width.takeIf { it > 0 } ?: owner.resources.displayMetrics.widthPixels
        val width = screen - 2 * layout.pillTop
        if (width <= 0) return null
        if (current == width) return nativeMaxWidth[owner]
        // HyperOS may recompute its maximum on a size change; that fresh value is the native one.
        nativeMaxWidth[owner] = current
        Xp.setObjectField(owner, "expandedViewMaxWidth", width)
        return current
    }

    /**
     * Re-run HyperOS's own sizing with what each card asked for, so the setting applies at once
     * rather than at the island's next update.
     */
    private fun resizeFullWidthCards() {
        val owners = (watched.values.mapNotNull { it.get() } + nativeMaxWidth.keys).toSet()
        for (owner in owners) runCatching {
            val asked = askedWidth[owner] ?: return@runCatching
            val height = askedHeight[owner] ?: return@runCatching
            val data = call(owner, "getCurrentIslandData") ?: return@runCatching
            Xp.callMethod(owner, "updateExpandedSize", asked, height, data)
        }
    }

    /** The theme of each island's card; a music card has its own, in MediaCardRuntime. */
    private val focusThemes = WeakHashMap<View, MediaIslandTheme>()

    private fun blackenFocus(owner: View, content: View) {
        val card = call(owner, "getExpandedView") as? android.view.ViewGroup ?: return
        focusThemes.getOrPut(owner) { MediaIslandTheme() }
            .applyCard(card, focusBlack && content.javaClass.name != MEDIA_CARD && liftedLayout(owner) != null)
    }

    /**
     * Pulling the card's bar down drags it out as a native-styled copy into a mini window, which
     * drops the camera card's look mid-gesture. A card at the camera has no bar and no pull.
     */
    private fun installMiniWindowDrag(loader: ClassLoader) {
        val base = runCatching { Xp.findClass(BASE, loader) }.getOrNull() ?: return
        val coordinator = runCatching { Xp.findClass(COORDINATOR, loader) }.getOrNull() ?: return
        if (!declares(base, "canExpandedViewSlide") || !declares(coordinator, "canExpandedViewTrack")) return
        runCatching {
            // Shows the bar; the pull itself is gated by canExpandedViewTrack.
            Xp.hookAll(base, "canExpandedViewSlide") { chain ->
                if ((chain.args.firstOrNull() as? View)?.let(::liftedLayout) != null) false else chain.proceed()
            }
            Xp.hookAll(coordinator, "canExpandedViewTrack") { chain ->
                if ((chain.args.firstOrNull() as? View)?.let(::liftedLayout) != null) false else chain.proceed()
            }
        }.onFailure { Xp.w("Island mini window block unavailable: $it") }
    }

    private fun blackenAllFocus() = focusThemes.keys.strongCopy().forEach { owner ->
        (call(call(owner, "getCurrentIslandData"), "getView") as? View)?.let { blackenFocus(owner, it) }
    }

    /** The card last opened at the camera, which stays on top until it has closed into its pill. */
    private var frontCard: WeakReference<View>? = null

    private fun stackCard(view: View, expanded: Boolean) {
        if (liftedLayout(view) == null) return
        if (expanded && frontCard?.get() !== view) {
            // Its own next state gives it HyperOS's height again; until then it is below the new card.
            (frontCard?.get()?.let { call(it, "getBackgroundView") } as? View)?.z = 1f
            frontCard = WeakReference(view)
        }
        if (frontCard?.get() === view) (call(view, "getBackgroundView") as? View)?.z = CARD_Z
    }

    @Volatile private var coverOthers = false

    /** Islands hidden for a card at the camera, with the alpha HyperOS last gave each. */
    private val hiddenIslands = WeakHashMap<View, Float>()
    private val islandWindows = java.util.Collections.newSetFromMap(WeakHashMap<View, Boolean>())

    internal fun windowOf(view: View): View? {
        var parent = view.parent as? View
        while (parent != null && parent.javaClass.name != WINDOW) parent = parent.parent as? View
        return parent?.also { islandWindows.add(it) }
    }

    /**
     * At the camera the card opens over the other islands' row, which then takes no touch. A card
     * that can be seen through would show them, so those islands step aside until it closes.
     */
    private fun syncOthers(window: View) {
        val views = (call(window, "getContentViews") as? List<*>)?.filterIsInstance<View>() ?: return
        val card = views.firstOrNull {
            call(it, "getState")?.javaClass?.simpleName == "Expanded" && liftedLayout(it) != null
        }
        coverOthers = card != null && (focusBlack ||
            (call(call(card, "getCurrentIslandData"), "getView") as? View)?.javaClass?.name == MEDIA_CARD)
        for (view in views) {
            val hide = card != null && view !== card &&
                IslandGesturePolicy.remap(true, call(view, "getState")?.javaClass?.simpleName)
            if (hide) {
                val alpha = hiddenIslands.getOrPut(view) { view.alpha }
                view.animate().alpha(if (coverOthers) alpha else 0f).setStartDelay(0L).setDuration(OTHERS_OUT_MS)
            } else if (view in hiddenIslands) {
                view.animate().alpha(hiddenIslands.remove(view) ?: 1f)
                    .setStartDelay(OTHERS_BACK_DELAY_MS).setDuration(OTHERS_BACK_MS)
            }
        }
    }

    /** HyperOS's stroke_color on dark screens. */
    private const val RIM = 0x1FFFFFFF

    /** HyperOS's own stroke width of each island background this module flattened. */
    private val nativeRim = WeakHashMap<View, Int>()

    /**
     * [radius] null gives the background back to HyperOS. Otherwise it follows the card's own
     * corners, since this view sits behind the card's clip and would show its smaller native
     * corners outside the curve: exactly under the card, or with [rim] a stroke width around it.
     */
    private fun setRim(background: View, radius: Float?, rim: Boolean) {
        if (radius == null) {
            // The drawable is chosen and stroked afresh on every update; only the width returns.
            nativeRim.remove(background)?.let { Xp.callMethod(background, "setStokeWidth", it) }
            return
        }
        val width = call(background, "getStokeWidth") as? Int ?: return
        val native = nativeRim.getOrPut(background) { width }
        val stroke = if (rim) native else 0
        Xp.callMethod(background, "setStokeWidth", stroke)
        (call(background, "getDrawable") as? android.graphics.drawable.GradientDrawable)
            ?.mutate()?.let {
                val shape = it as android.graphics.drawable.GradientDrawable
                shape.setStroke(stroke, RIM)
                shape.cornerRadius = radius + stroke
            }
        background.invalidate()
    }

    /** The size each island last asked HyperOS for, before this module's change. */
    private val askedWidth = WeakHashMap<View, Int>()
    private val askedHeight = WeakHashMap<View, Int>()

    /** Every height this module gave each content view, with the one HyperOS had asked for. */
    private val givenHeights = WeakHashMap<View, HashMap<Int, Int>>()

    /** HyperOS's own maximum expanded width of each island this module widened. */
    private val nativeMaxWidth = WeakHashMap<View, Int>()

    /** Content views followed, with their island, and the shift this module gave each text. */
    private val watched = WeakHashMap<View, WeakReference<View>>()
    private val shifted = WeakHashMap<View, Float>()

    /** Re-place text whenever the expanded content lays out; nothing runs between layouts. */
    private fun watchContent(owner: View, content: View) {
        val known = watched[content]?.get()
        watched[content] = WeakReference(owner)
        if (known == null) {
            content.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
                val island = watched[v]?.get() ?: return@addOnLayoutChangeListener
                runCatching { placeText(island, v) }.onFailure { Xp.w("Island text placement failed: $it") }
            }
            keepLowered(content)
        }
        content.post { runCatching { placeText(owner, content) } }
    }

    /** HyperOS resets a lowered card's translation without laying it out (report 43): put it back before drawing. */
    private fun keepLowered(content: View) {
        val keep = android.view.ViewTreeObserver.OnPreDrawListener {
            val group = content as? android.view.ViewGroup
            val last = group?.let { lowered[it] }
            if (last != null && group.translationY != last.ty) lower(group, last.down)
            true
        }
        content.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) = v.viewTreeObserver.addOnPreDrawListener(keep)
            override fun onViewDetachedFromWindow(v: View) = v.viewTreeObserver.removeOnPreDrawListener(keep)
        })
        if (content.isAttachedToWindow) content.viewTreeObserver.addOnPreDrawListener(keep)
    }

    /** A setting changed: re-place text in every followed island without waiting for layout. */
    private fun replaceAllText() = main.post {
        for ((content, owner) in watched.entries.strongCopy()) {
            val island = owner.get() ?: continue
            runCatching { placeText(island, content) }
        }
    }

    private fun placeText(owner: View, content: View) {
        val group = content as? android.view.ViewGroup ?: return
        val texts = ArrayList<android.widget.TextView>()
        collectText(group, texts, 0)
        val layout = liftedLayout(owner)
        if (content.javaClass.name != MEDIA_CARD) {
            texts.forEach { unshift(it) }
            growCard(owner, group, layout)
            return
        }
        if (layout == null) {
            texts.forEach { unshift(it) }
            return
        }
        val width = content.width.toFloat()
        val height = content.height.toFloat()
        // Card coordinates: content sits at the pill's top in the island window.
        val lensLeft = layout.lens.left - (owner.width - content.width) / 2f
        val lensRight = lensLeft + layout.lens.width()
        val lensBottom = layout.lens.bottom - layout.pillTop.toFloat()
        val boxes = texts.map { it to textBox(it, content) }
        // Text whose column runs under the lens moves down together, as title and artist do. The
        // view's full width counts, so a long or scrolling title is placed the same as a short one.
        val under = boxes.filter { (text, b) ->
            val left = viewLeft(text, content)
            left < lensRight && left + text.width > lensLeft && b.centerY() < height / 2f
        }
        val down = under.maxOfOrNull { (_, b) ->
            IslandGesturePolicy.cameraPadding(lensBottom, b.top, layout.gap)
        } ?: 0f
        for ((text, box) in boxes) {
            val shift = if (under.any { it.first === text }) down else -IslandGesturePolicy.bottomCornerLift(
                layout.radius, width, height, box.left, box.right, box.bottom)
            setShift(text, shift)
        }
    }

    private fun collectText(group: android.view.ViewGroup, out: MutableList<android.widget.TextView>, depth: Int,
                            maxDepth: Int = 3) {
        for (i in 0 until group.childCount) {
            val child = group.getChildAt(i)
            if (child.visibility != View.VISIBLE || child.width <= 0) continue
            if (child is android.widget.TextView && child !is android.widget.Button) out += child
            else if (child is android.view.ViewGroup && depth < maxDepth) collectText(child, out, depth + 1, maxDepth)
        }
    }

    /** Extra height each non-music card at the camera takes, and how far its content moved down. */
    private val grown = WeakHashMap<View, Int>()
    private val lowered = WeakHashMap<View, Lowered>()

    /**
     * HyperOS's own templates (focus notifications such as InstallerX's) pack the title against
     * the top and the buttons against the bottom, so at the camera there is no room to move text
     * inside the card. The card grows instead: its content moves just below the lens, and the
     * same inset is added at the bottom and both sides so all four edges keep one gap.
     */
    private fun growCard(owner: View, content: android.view.ViewGroup, layout: TopLayout?) {
        // A replaced content view still lays out once; it must not shrink the card of the new one.
        if (!content.isAttachedToWindow) return
        var down = 0f
        if (layout != null) {
            val lensLeft = layout.lens.left - (owner.width - content.width) / 2f
            val lensRight = lensLeft + layout.lens.width()
            val lensBottom = layout.lens.bottom - layout.pillTop.toFloat()
            val texts = ArrayList<android.widget.TextView>()
            collectText(content, texts, 0, 8)
            // The font's ascent already leaves air above the glyphs: no extra gap, the title sits
            // right under the lens.
            // Empty text (the call card lays a blank TextView over the whole card) draws nothing.
            down = texts.filter { text ->
                val left = viewLeft(text, content)
                !text.text.isNullOrEmpty() && left < lensRight && left + text.width > lensLeft
            }.maxOfOrNull { IslandGesturePolicy.cameraPadding(lensBottom, textBox(it, content).top, 0f) } ?: 0f
        }
        val extra = Math.round(2 * down)
        // Content moves only once the card has the room: a card HyperOS did not resize would cut it.
        val asked = askedHeight[owner]
        val height = call(owner, "getExpandedViewHeight") as? Int
        val room = asked != null && height != null && height - asked >= extra
        lower(content, if (room) down else 0f)
        if ((grown[owner] ?: 0) == extra) return
        if (extra == 0) grown.remove(owner) else grown[owner] = extra
        // Not from inside this layout pass: re-run HyperOS's sizing with what the island asked,
        // then place the content again, as the content itself may not lay out anew.
        main.post { runCatching {
            Xp.callMethod(owner, "updateExpandedSize", askedWidth[owner] ?: return@runCatching,
                asked ?: return@runCatching, call(owner, "getCurrentIslandData") ?: return@runCatching)
            // An open card's background only follows a new height through HyperOS's own change animation.
            if (call(owner, "getState")?.javaClass?.simpleName == "Expanded")
                call(owner, "getAnimatorDelegate")?.let { Xp.callMethod(it, "expandedChangedAnimation", owner) }
            main.post { runCatching { placeText(owner, content) } }
        }.onFailure { Xp.w("Island card grow failed: $it") } }
    }

    /** What this module last set on a content view: its shift and the padding that resulted. */
    private class Lowered(val down: Float, val ty: Float, val left: Int, val right: Int)

    private fun lower(content: android.view.ViewGroup, down: Float) {
        // HyperOS reuses the view and may reset its translation or padding: trust only what is
        // still there.
        val last = lowered[content]
        val oldTy = if (last != null && content.translationY == last.ty) last.down else 0f
        val oldSide = if (last != null && content.paddingLeft == last.left && content.paddingRight == last.right)
            Math.round(last.down) else 0
        if (oldTy == down && oldSide == Math.round(down)) return
        content.translationY = content.translationY - oldTy + down
        val side = Math.round(down) - oldSide
        content.setPadding(content.paddingLeft + side, content.paddingTop, content.paddingRight + side, content.paddingBottom)
        if (down == 0f) lowered.remove(content)
        else lowered[content] = Lowered(down, content.translationY, content.paddingLeft, content.paddingRight)
    }


    private fun viewLeft(view: View, content: View): Float {
        var x = 0f
        var v: View = view
        while (v !== content) {
            x += v.left
            v = v.parent as? View ?: break
        }
        return x
    }

    /** The drawn glyphs, in content coordinates and without this module's own shift. */
    private fun textBox(text: android.widget.TextView, content: View): RectF {
        var x = 0f
        var y = 0f
        var v: View = text
        while (v !== content) {
            x += v.left
            y += v.top
            v = v.parent as? View ?: break
        }
        val line = text.layout
        val metrics = text.paint.fontMetrics
        val baseline = text.baseline.toFloat()
        val left = if (line != null && line.lineCount > 0) text.totalPaddingLeft + line.getLineLeft(0)
            else text.paddingLeft.toFloat()
        val right = if (line != null && line.lineCount > 0) text.totalPaddingLeft + line.getLineRight(0)
            else (text.width - text.paddingRight).toFloat()
        val bottom = if (line != null && line.lineCount > 0)
            text.totalPaddingTop + line.getLineBottom(line.lineCount - 1).toFloat()
            else baseline + metrics.descent
        // Single-line and scrolling layouts can report lines far wider than the view.
        val inner = text.totalPaddingLeft.toFloat()
        val outer = (text.width - text.totalPaddingRight).toFloat()
        return RectF(x + left.coerceIn(inner, outer), y + baseline + metrics.ascent,
            x + right.coerceIn(inner, outer), y + bottom)
    }

    private fun setShift(text: View, shift: Float) {
        val old = shifted[text] ?: 0f
        if (old == shift) return
        text.translationY = text.translationY - old + shift
        if (shift == 0f) shifted.remove(text) else shifted[text] = shift
    }

    private fun unshift(text: View) = setShift(text, 0f)

    /** Media cards whose fixed width this module replaced. */
    private val widenedCards = WeakHashMap<View, Boolean>()

    /**
     * SystemUI's music card measures itself at a width fixed from resources and ignores the size
     * the island gives it. While the card is at the camera it takes the island's exact width, so
     * its artwork background fills the evenly inset card; otherwise HyperOS's own size returns.
     */
    private fun installMediaCardWidth(loader: ClassLoader) {
        val card = runCatching { Xp.findClass(MEDIA_CARD, loader) }.getOrNull() ?: return
        if (!declares(card, "onMeasure") || !declares(card, "calSizeByDensity")) return
        runCatching {
            Xp.hookAll(card, "onMeasure") { chain ->
                val view = chain.thisObject as? View ?: return@hookAll chain.proceed()
                val spec = chain.args.getOrNull(0) as? Int ?: return@hookAll chain.proceed()
                val size = View.MeasureSpec.getSize(spec)
                val exact = View.MeasureSpec.getMode(spec) == View.MeasureSpec.EXACTLY
                val config = view.resources.configuration
                val widen = top && exact && size > 0 &&
                    config.orientation == android.content.res.Configuration.ORIENTATION_PORTRAIT &&
                    config.smallestScreenWidthDp < 600 &&
                    size > (field(view, "calWidth") as? Int ?: Int.MAX_VALUE).let {
                        if (view in widenedCards) 0 else it
                    }
                if (widen) {
                    Xp.setObjectField(view, "calWidth", size)
                    widenedCards[view] = true
                    runCatching { shapeCard(view, size) }
                        .onFailure { Xp.w("Island media card shape failed: $it") }
                }
                chain.proceed()
            }
        }.onFailure { Xp.w("Island media card width unavailable: $it") }
        installArtFlip(loader)
        installTimes(loader)
        val binder = runCatching { Xp.findClass(MEDIA_BINDER, loader) }.getOrNull() ?: return
        if (!declares(binder, "bindMediaData")) return
        runCatching {
            Xp.hookAll(binder, "bindMediaData") { chain ->
                val result = chain.proceed()
                runCatching {
                    val holder = field(chain.thisObject ?: return@runCatching, "holder") ?: return@runCatching
                    val image = field(holder, "albumImageView") as? android.widget.ImageView
                        ?: return@runCatching
                    val paused = field(chain.args.firstOrNull() ?: return@runCatching, "isPlaying") == false
                    val buttons = field(chain.thisObject!!, "miuiMediaActionButtonUtils")
                    val skipped = buttons?.let { field(it, "prevNextTouchTime") } as? Long ?: 0L
                    artPaused(image, paused && top, skipped + SKIP_SETTLE_MS - SystemClock.elapsedRealtime())
                }.onFailure { Xp.w("Island artwork state failed: $it") }
                result
            }
        }.onFailure { Xp.w("Island artwork state unavailable: $it") }
    }

    /** Every card shaped for the camera goes back to HyperOS's own layout. */
    private fun giveBackCards() = widenedCards.keys.strongCopy().forEach { card ->
        widenedCards.remove(card)
        runCatching { Xp.callMethod(card, "calSizeByDensity") }
        runCatching { shapeCard(card, null) }.onFailure { Xp.w("Island media card shape failed: $it") }
    }

    private class Box(val width: Int, val height: Int, val top: Int, val start: Int)

    private fun boxOf(view: View): Box {
        val lp = view.layoutParams as android.view.ViewGroup.MarginLayoutParams
        return Box(lp.width, lp.height, lp.topMargin, lp.marginStart)
    }

    private fun place(view: View, box: Box): Boolean {
        val lp = view.layoutParams as android.view.ViewGroup.MarginLayoutParams
        if (lp.width == box.width && lp.height == box.height && lp.topMargin == box.top &&
            lp.marginStart == box.start) return false
        lp.width = box.width
        lp.height = box.height
        lp.topMargin = box.top
        lp.marginStart = box.start
        // Set back, or the start margin is never resolved into the left one it lays out by.
        view.layoutParams = lp
        return true
    }

    /** A control hung from the artwork's bottom is hung from the card's top instead, or back. */
    private fun hang(view: View, under: Int): Boolean {
        val lp = view.layoutParams
        if (field(lp, "topToBottom") == under) return false
        Xp.setObjectField(lp, "topToBottom", under)
        Xp.setObjectField(lp, "topToTop", if (under == UNSET) PARENT else UNSET)
        return true
    }

    /** The progress bar, which HyperOS centres between the buttons and the card's bottom. */
    private fun hangBar(shape: CardShape, under: Int): Boolean {
        if (!hang(shape.bar, under)) return false
        Xp.setObjectField(shape.bar.layoutParams, "bottomToBottom", if (under == UNSET) UNSET else PARENT)
        return true
    }

    private fun resize(text: android.widget.TextView, px: Float): Boolean {
        if (Math.abs(text.textSize - px) < 0.5f) return false
        text.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, px)
        return true
    }

    /** What a view hangs from at its sides, and its end margin last. */
    private fun sidesOf(view: View): List<Int> = SIDES.map { field(view.layoutParams, it) as Int } +
        (view.layoutParams as android.view.ViewGroup.MarginLayoutParams).marginEnd

    private fun hangSides(view: View, sides: List<Int>): Boolean {
        if (sidesOf(view) == sides) return false
        val lp = view.layoutParams as android.view.ViewGroup.MarginLayoutParams
        SIDES.forEachIndexed { i, side -> Xp.setObjectField(lp, side, sides[i]) }
        lp.marginEnd = sides.last()
        view.layoutParams = lp
        return true
    }

    /** 04:18 as 4:18, the way iPhone writes it, or back. */
    private fun shortTime(view: android.widget.TextView, short: Boolean) {
        val text = view.text
        if (short && text.length == 5 && text[0] == '0') view.text = text.substring(1)
        else if (!short && text.length == 4) view.text = "0$text"
    }

    private fun installTimes(loader: ClassLoader) {
        val applier = runCatching { Xp.findClass(SEEK_APPLIER, loader) }.getOrNull() ?: return
        if (!declares(applier, "apply")) return
        runCatching {
            Xp.hookAll(applier, "apply") { chain ->
                val result = chain.proceed()
                runCatching {
                    cardShapes.values.firstOrNull { it.elapsed === chain.args.getOrNull(1) }?.let { shape ->
                        shortTime(shape.elapsed, true)
                        shortTime(shape.total, true)
                        // Longer times need more room beside the bar.
                        if (shape.timeLength != timeLength(shape)) shape.art.requestLayout()
                    }
                }.onFailure { Xp.w("Island times failed: $it") }
                result
            }
        }.onFailure { Xp.w("Island times unavailable: $it") }
    }

    private fun timeLength(shape: CardShape) = maxOf(shape.elapsed.text.length, shape.total.text.length)

    /** iPhone's progress row: small times at the card's edges and the bar over all that is left. */
    private fun layTimes(shape: CardShape, w: Float): Boolean {
        val times = listOf(shape.elapsed, shape.total)
        times.forEach { shortTime(it, true) }
        var changed = false
        times.forEach { changed = resize(it, w * TIME_SIZE) or changed }
        shape.timeLength = timeLength(shape)
        // Digits differ in width: room for the widest, or the bar would shift as they count.
        val digit = ('0'..'9').maxOf { shape.total.paint.measureText(it.toString()) }
        val colons = if (shape.timeLength > 5) 2 else 1
        val width = Math.ceil((digit * (shape.timeLength - colons) +
            shape.total.paint.measureText(":") * colons).toDouble()).toInt()
        val edge = Math.round(w * TIME_EDGE)
        shape.elapsed.gravity = android.view.Gravity.LEFT or android.view.Gravity.CENTER_VERTICAL
        shape.total.gravity = android.view.Gravity.RIGHT or android.view.Gravity.CENTER_VERTICAL
        changed = place(shape.elapsed, Box(width, shape.elapsedBox.height, shape.elapsedBox.top, edge)) or
            hangSides(shape.elapsed, listOf(PARENT, UNSET, UNSET, UNSET, 0)) or
            place(shape.total, Box(width, shape.totalBox.height, shape.totalBox.top, 0)) or
            hangSides(shape.total, listOf(UNSET, UNSET, UNSET, PARENT, edge)) or changed
        // The bar draws itself this far inside its own view.
        val inset = field(shape.bar, "mProgressPaddingOffset") as? Int ?: 0
        shape.barSide = edge + width + Math.round(w * TIME_GAP) - inset
        return hangSides(shape.bar, listOf(PARENT, UNSET, UNSET, PARENT, shape.barSide)) or changed
    }

    /** HyperOS's own layout of a music card, for giving it back; ConstraintSets reset it too. */
    private class CardShape(val art: View, val image: View, val title: android.widget.TextView,
        val artist: android.widget.TextView, val wave: View, val controls: List<View>, val bar: View,
        val elapsed: android.widget.TextView, val total: android.widget.TextView) {
        val artBox = boxOf(art)
        val imageBox = boxOf(image)
        val titleBox = boxOf(title)
        val artistBox = boxOf(artist)
        val waveBox = boxOf(wave)
        val controlBoxes = controls.map { boxOf(it) }
        val anchors = controls.map { field(it.layoutParams, "topToBottom") as Int }
        val barBox = boxOf(bar)
        val barAnchor = field(bar.layoutParams, "topToBottom") as Int
        val barBottom = (bar.layoutParams as android.view.ViewGroup.MarginLayoutParams).bottomMargin
        val elapsedBox = boxOf(elapsed)
        val totalBox = boxOf(total)
        val rowSides = listOf(elapsed, bar, total).map { sidesOf(it) }
        val timeSize = total.textSize
        val timeGravity = total.gravity
        var timeLength = 0
        var barSide = 0
        val titleSize = title.textSize
        val artistSize = artist.textSize
        val artCamera = art.cameraDistance
        val artOutline = art.outlineProvider
        val imageOutline = image.outlineProvider
        val imageClip = image.clipToOutline
        var width = 0
        var radius = 0f
        val rounded = object : android.view.ViewOutlineProvider() {
            override fun getOutline(view: View, outline: android.graphics.Outline) =
                outline.setRoundRect(0, 0, view.width, view.height, radius)
        }
    }

    private val cardShapes = WeakHashMap<View, CardShape>()

    /**
     * Paused, the image shrinks inside the artwork's clip and needs its own corners. Checked each
     * time rather than once: OS4.0.10.0 hands the image back its own outline and clip after the
     * card is shaped, and the paused artwork came out square.
     */
    private fun roundImage(shape: CardShape) {
        if (shape.image.outlineProvider !== shape.rounded) shape.image.outlineProvider = shape.rounded
        if (!shape.image.clipToOutline) shape.image.clipToOutline = true
    }

    private fun cardView(card: View, name: String): View? = card.findViewById(
        card.resources.getIdentifier(name, "id", card.context.packageName))

    /**
     * Artwork and title as on iPhone's expanded player, in its proportions to the card, with the
     * progress above the controls. [width] is the card's, null gives it all back.
     */
    private fun shapeCard(card: View, width: Int?) {
        val shape = cardShapes[card] ?: run {
            if (width == null) return
            val art = cardView(card, "album_art") ?: return
            val image = cardView(card, "album_art_image") ?: return
            val title = cardView(card, "header_title") as? android.widget.TextView ?: return
            val artist = cardView(card, "header_artist") as? android.widget.TextView ?: return
            val controls = listOf(cardView(card, "actions") ?: return, cardView(card, "action0") ?: return)
            val wave = cardView(card, "media_seamless") ?: return
            val bar = cardView(card, "media_progress_bar") ?: return
            val elapsed = cardView(card, "media_elapsed_time") as? android.widget.TextView ?: return
            val total = cardView(card, "media_total_time") as? android.widget.TextView ?: return
            CardShape(art, image, title, artist, wave, controls, bar, elapsed, total).also { cardShapes[card] = it }
        }
        var changed = false
        val nativeHeight = nativeCardHeight(card)
        if (width == null) {
            cardShapes.remove(card)
            Xp.setObjectField(card, "calHeight", nativeHeight)
            changed = place(shape.art, shape.artBox) or place(shape.image, shape.imageBox) or
                place(shape.title, shape.titleBox) or place(shape.artist, shape.artistBox) or
                place(shape.wave, shape.waveBox) or
                resize(shape.title, shape.titleSize) or resize(shape.artist, shape.artistSize)
            shape.controls.forEachIndexed { i, control ->
                changed = hang(control, shape.anchors[i]) or place(control, shape.controlBoxes[i]) or changed
            }
            changed = hangBar(shape, shape.barAnchor) or place(shape.bar, shape.barBox) or
                place(shape.elapsed, shape.elapsedBox) or place(shape.total, shape.totalBox) or changed
            listOf(shape.elapsed, shape.bar, shape.total).forEachIndexed { i, view ->
                changed = hangSides(view, shape.rowSides[i]) or changed
            }
            listOf(shape.elapsed, shape.total).forEach {
                changed = resize(it, shape.timeSize) or changed
                it.gravity = shape.timeGravity
                shortTime(it, false)
            }
            shape.title.includeFontPadding = true
            shape.artist.includeFontPadding = true
            shape.art.outlineProvider = shape.artOutline
            artFlips[shape.art]?.animator?.end()
            shape.art.cameraDistance = shape.artCamera
            artPaused(shape.image as android.widget.ImageView, false)
            shape.image.outlineProvider = shape.imageOutline
            shape.image.clipToOutline = shape.imageClip
        } else {
            // Open and close animations measure it smaller; the artwork keeps the full card's size.
            shape.width = maxOf(shape.width, width)
            val w = shape.width.toFloat()
            val size = Math.round(w * ART_WIDTH)
            val inset = Math.round(w * ART_INSET)
            // iPhone's two lines sit closer than these fonts' padding allows.
            shape.title.includeFontPadding = false
            shape.artist.includeFontPadding = false
            changed = resize(shape.title, w * TEXT_SIZE) or resize(shape.artist, w * TEXT_SIZE)
            val top = inset + (size - shape.title.lineHeight - shape.artist.lineHeight) / 2
            changed = place(shape.art, Box(size, size, inset, inset)) or
                place(shape.image, Box(size, size, 0, 0)) or
                place(shape.title, Box(shape.titleBox.width, shape.titleBox.height, top, Math.round(w * TEXT_GAP))) or
                place(shape.artist, Box(shape.artistBox.width, shape.artistBox.height, 0, Math.round(w * TEXT_GAP))) or
                place(shape.wave, Box(shape.waveBox.width, shape.waveBox.height,
                    shape.waveBox.top + Math.round(w * WAVE_DROP), shape.waveBox.start)) or
                changed
            // The card grows by what the artwork needs clear below it; the controls move with it.
            val extra = cardExtra(shape.width)
            Xp.setObjectField(card, "calHeight", nativeHeight + extra)
            val bottom = shape.artBox.top + shape.artBox.height + extra
            // iPhone has the progress above the buttons, HyperOS below: the two rows are mirrored
            // between the artwork and the card's end, so each keeps its size and the gaps theirs.
            val height = nativeHeight + extra
            val buttons = shape.controlBoxes.last()
            val bar = shape.barBox
            val barTop = (bottom + buttons.top + buttons.height + bar.top + height - shape.barBottom - bar.height) / 2
            val swapped = shape.bar.visibility != View.GONE
            fun mirror(top: Int, size: Int) = inset + shape.art.layoutParams.height + height - top - size
            shape.controls.forEachIndexed { i, control ->
                val box = shape.controlBoxes[i]
                val top = if (swapped) mirror(bottom + buttons.top, buttons.height) - buttons.top -
                    Math.round(w * BUTTONS_UP)
                    else bottom
                changed = hang(control, UNSET) or
                    place(control, Box(box.width, box.height, top + box.top, box.start)) or changed
            }
            changed = layTimes(shape, w) or changed
            changed = (if (swapped) hangBar(shape, UNSET) or
                place(shape.bar, Box(bar.width, bar.height, mirror(barTop, bar.height) - Math.round(w * BAR_UP),
                    shape.barSide))
                else hangBar(shape, shape.barAnchor) or
                    place(shape.bar, Box(bar.width, bar.height, bar.top, shape.barSide))) or changed
            shape.radius = size * ART_RADIUS
            roundImage(shape)
            if (shape.art.outlineProvider !== shape.rounded) shape.art.outlineProvider = shape.rounded
        }
        // ConstraintLayout rereads its children only when it is itself asked to lay out again.
        if (changed) {
            shape.art.requestLayout()
            card.requestLayout()
        }
    }

    /** HyperOS's own maximum expanded height of each island whose music card passes it. */
    private val nativeMaxHeight = WeakHashMap<View, Int>()

    /** HyperOS's own height of each music card, read before this module first changes it. */
    private val cardHeights = WeakHashMap<View, Int>()

    private fun nativeCardHeight(card: View): Int =
        cardHeights.getOrPut(card) { field(card, "calHeight") as Int }

    private fun cardExtra(width: Int): Int = Math.round(width * CARD_EXTRA)

    /** One card artwork's look: how paused it is, and the white over a picture just turned in. */
    private class ArtLook {
        var paused: Boolean? = null
        var level = 0f
        var lift = 0f
        var later: Runnable? = null
        var animator: ValueAnimator? = null
    }

    private val artLooks = WeakHashMap<View, ArtLook>()

    private fun linear(ms: Long, step: (Long) -> Unit): ValueAnimator = ValueAnimator.ofInt(0, ms.toInt()).apply {
        duration = ms
        interpolator = null
        addUpdateListener { step((it.animatedValue as Int).toLong()) }
    }

    private fun showArt(image: android.widget.ImageView, look: ArtLook) {
        val shape = cardShapes.values.firstOrNull { it.image === image }
        val scale = 1f - (1f - PAUSED_SCALE) * look.level
        if (scale < 1f) shape?.let(::roundImage)
        image.scaleX = minOf(scale, 1f)
        image.scaleY = minOf(scale, 1f)
        // Past full size the artwork's own clip would cut the image, so the artwork itself grows.
        shape?.art?.let {
            it.scaleX = if (it.scaleX < 0f) -maxOf(scale, 1f) else maxOf(scale, 1f)
            it.scaleY = maxOf(scale, 1f)
        }
        val dim = PAUSED_DIM * look.level.coerceIn(0f, 1f)
        val cover = 1f - (1f - dim) * (1f - look.lift)
        if (cover <= 0f) image.clearColorFilter()
        else {
            val grey = Math.round(255 * look.lift / cover)
            image.setColorFilter(android.graphics.Color.argb(Math.round(255 * cover), grey, grey, grey),
                android.graphics.PorterDuff.Mode.SRC_ATOP)
        }
    }

    /**
     * iPhone's artwork steps back and dims while paused, with a small bounce; the first state seen
     * is just placed. Players also report a pause between two songs, so one right after a skip is
     * only believed once it outlasts [wait], as HyperOS does for the play button.
     */
    private fun artPaused(image: android.widget.ImageView, paused: Boolean, wait: Long = 0L) {
        val look = artLooks.getOrPut(image) { ArtLook() }
        look.later?.let(main::removeCallbacks)
        look.later = null
        if (paused && look.paused == false && wait > 0) {
            look.later = Runnable { artPaused(image, true) }.also { main.postDelayed(it, wait) }
            return
        }
        if (look.paused == paused) return
        val first = look.paused == null
        look.paused = paused
        look.animator?.cancel()
        val from = look.level
        val to = if (paused) 1f else 0f
        if (first) {
            look.level = to
            showArt(image, look)
            return
        }
        look.animator = linear(IslandGesturePolicy.ART_PAUSE_MS) { ms ->
            look.level = if (ms >= IslandGesturePolicy.ART_PAUSE_MS) to
                else from + (to - from) * IslandGesturePolicy.artPause(ms)
            showArt(image, look)
        }.apply { start() }
    }

    private class ArtFlip(var swap: (() -> Unit)?, val animator: ValueAnimator) {
        var turn = 0f
    }

    private val artFlips = WeakHashMap<View, ArtFlip>()

    /** HyperOS turns the artwork on a song change by a deep, quick, bouncing flip; iPhone's is flat and calm. */
    private fun installArtFlip(loader: ClassLoader) {
        val flips = runCatching { Xp.findClass(ALBUM_FLIP, loader) }.getOrNull() ?: return
        if (!declares(flips, "startFlipAnimation")) return
        runCatching {
            Xp.hookAll(flips, "startFlipAnimation") { chain ->
                val art = chain.args.getOrNull(0) as? View
                val forward = chain.args.getOrNull(1) as? Boolean
                val listener = chain.args.getOrNull(3)
                val shape = cardShapes.values.firstOrNull { it.art === art }
                if (shape == null || forward == null || listener == null || chain.args[2] != true)
                    return@hookAll chain.proceed()
                runCatching { flipArt(shape, forward) { call(listener, "onFlip") } }.getOrElse {
                    Xp.w("Island artwork flip failed: $it")
                    chain.proceed()
                }
            }
        }.onFailure { Xp.w("Island artwork flip unavailable: $it") }
    }

    private fun flipArt(shape: CardShape, forward: Boolean, swap: () -> Unit) {
        val art = shape.art
        val image = shape.image as android.widget.ImageView
        val running = artFlips[art]
        if (running?.swap != null) {
            // Still showing the old picture: it turns to the newest one instead.
            running.swap = swap
            return
        }
        running?.animator?.cancel()
        // A turned picture is drawn as its mirror, so a flip cut short goes on from where it leans.
        val from = running?.let { minOf(0f, it.turn - 180f) } ?: 0f
        val look = artLooks.getOrPut(image) { ArtLook() }
        art.scaleX = Math.abs(art.scaleX)
        art.cameraDistance = FLIP_CAMERA * art.resources.displayMetrics.density
        lateinit var flip: ArtFlip
        flip = ArtFlip(swap, linear(IslandGesturePolicy.FLIP_MS) { ms ->
            flip.turn = from + (180f - from) * IslandGesturePolicy.flipTurn(ms) / 180f
            if (flip.turn >= 90f) flip.swap?.let { flip.swap = null; it() }
            val turned = flip.swap == null
            val lean = if (turned) flip.turn - 180f else flip.turn
            art.rotationY = if (forward) lean else -lean
            look.lift = if (turned) IslandGesturePolicy.flipLift(ms) else 0f
            showArt(image, look)
            val blur = IslandGesturePolicy.flipBlur(ms, turned) * image.width
            // Only the picture blurs, so its corners are left to the artwork's own crisp clip.
            if (look.level <= 0f) image.clipToOutline = blur < 0.5f
            image.setRenderEffect(if (blur < 0.5f) null
                else android.graphics.RenderEffect.createBlurEffect(blur, blur,
                    android.graphics.Shader.TileMode.CLAMP))
            if (ms >= IslandGesturePolicy.FLIP_MS) artFlips.remove(art)
        })
        artFlips[art] = flip
        flip.animator.start()
    }

    private fun rememberLaunch(owner: Any, pkg: String?) {
        launch = null
        val view = owner as? View ?: return
        if (pkg.isNullOrEmpty()) return
        val bounds = islandBounds(view) ?: return
        launch = Launch(pkg, view, bounds, SystemClock.uptimeMillis())
    }

    private class Ghost(val bitmap: Bitmap, val bounds: Rect)

    /** The pill as drawn now, in window coordinates; null for anything a canvas cannot copy. */
    private fun snapshot(owner: View, bounds: Rect): Ghost? = runCatching {
        if (bounds.isEmpty || !owner.isAttachedToWindow) return null
        val bitmap = Bitmap.createBitmap(bounds.width(), bounds.height(), Bitmap.Config.ARGB_8888)
        Canvas(bitmap).apply {
            // The live pill is clipped by its hardware outline, which a canvas copy does not get.
            val radius = bounds.height() / 2f
            clipPath(Path().apply { addRoundRect(0f, 0f, bounds.width().toFloat(),
                bounds.height().toFloat(), radius, radius, Path.Direction.CW) })
            translate(-bounds.left.toFloat(), -bounds.top.toFloat())
            owner.draw(this)
        }
        val at = IntArray(2).also(owner::getLocationInWindow)
        Ghost(bitmap, Rect(bounds).apply { offset(at[0], at[1]) })
    }.getOrNull()

    /**
     * HyperOS drops the island the moment the app opens. Like its own swipe-to-hide, a copy of
     * the pill in its window's overlay draws in from both ends onto the camera cutout, its content
     * fading first, while the app grows from the same rectangle.
     */
    private fun dissolve(owner: View, ghost: Ghost) {
        val root = owner.rootView ?: return ghost.bitmap.recycle()
        val drawable = CameraShrink(ghost.bitmap, ghost.bounds, cutout(root, ghost.bounds))
        runCatching { root.overlay.add(drawable) }.onFailure { return ghost.bitmap.recycle() }
        // The real pill stays up until HyperOS starts opening; under the narrowing copy the two
        // showed as one black blob hanging below it (report 50).
        val real = listOfNotNull(owner, call(owner, "getBackgroundView") as? View)
        real.forEach { it.transitionAlpha = 0f }
        ValueAnimator.ofFloat(0f, 1f).apply {
            duration = GHOST_MS
            interpolator = PathInterpolator(0.3f, 0f, 0.1f, 1f)
            addUpdateListener {
                drawable.swell = IslandGesturePolicy.launchSwell(it.currentPlayTime / GHOST_MS.toFloat())
                drawable.progress = it.animatedValue as Float
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    runCatching { root.overlay.remove(drawable) }
                    real.forEach { it.transitionAlpha = 1f }
                    ghost.bitmap.recycle()
                }
            })
            start()
        }
    }

    /**
     * The camera lens as a circle in window coordinates. The cutout's bounding rect runs from the
     * screen edge down past the lens, so only its width and horizontal centre are used; the pill
     * is drawn around the lens, so its vertical centre is the lens's.
     */
    /** The display cutout in the top edge, in [root]'s coordinates, when it is under [pill]. */
    private fun topHole(root: View, pill: Rect): Rect? {
        val at = IntArray(2).also(root::getLocationOnScreen)
        return runCatching { root.rootWindowInsets?.displayCutout?.boundingRectTop }.getOrNull()
            ?.takeIf { !it.isEmpty }?.let { Rect(it).apply { offset(-at[0], -at[1]) } }
            ?.takeIf { it.left < pill.right && it.right > pill.left }
    }

    /** The camera's centre across the screen, while iPhone's motions are on. */
    internal fun cameraOnScreen(): Float? = if (!iphoneMotion()) null else runCatching {
        islandWindows.strongCopy().firstOrNull { it.isAttachedToWindow }?.rootWindowInsets?.displayCutout
            ?.boundingRectTop?.takeIf { !it.isEmpty }?.exactCenterX()
    }.getOrNull()

    private fun cutout(root: View, pill: Rect): Rect {
        val hole = topHole(root, pill)
        val cx = hole?.exactCenterX() ?: pill.exactCenterX()
        val cy = pill.exactCenterY()
        val r = minOf(hole?.width() ?: (pill.height() * 0.6f).toInt(), pill.height()) / 2f
        return Rect((cx - r).toInt(), (cy - r).toInt(), (cx + r).toInt(), (cy + r).toInt())
    }

    private class CameraShrink(
        private val bitmap: Bitmap,
        private val from: Rect,
        private val to: Rect,
    ) : android.graphics.drawable.Drawable() {
        private val fill = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.BLACK
        }
        private val image = android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG)
        private val clip = RectF()
        private val path = Path()

        init { bounds = Rect(from).apply { union(to); inset(0, -from.height()) } }

        /** On iPhone the island swells, mostly downwards, as its app comes out from under it. */
        var swell = 0f

        var progress = 0f
            set(value) { field = value; invalidateSelf() }

        override fun draw(canvas: Canvas) {
            val t = progress
            clip.set(lerp(from.left, to.left, t), lerp(from.top, to.top, t),
                lerp(from.right, to.right, t), lerp(from.bottom, to.bottom, t))
            clip.top -= from.height() * swell * 0.1f
            clip.bottom += from.height() * swell * 0.9f
            val radius = minOf(clip.height(), clip.width()) / 2f
            // The last of it melts into the lens rather than popping off.
            fill.alpha = (255 * ((1f - t) / 0.2f).coerceIn(0f, 1f)).toInt()
            canvas.drawRoundRect(clip, radius, radius, fill)
            // Content leaves within the first part of the shrink, as in HyperOS swipe-to-hide.
            val content = (1f - t / 0.45f).coerceIn(0f, 1f)
            if (content <= 0f) return
            path.rewind()
            path.addRoundRect(clip, radius, radius, Path.Direction.CW)
            canvas.save()
            canvas.clipPath(path)
            image.alpha = (255 * content).toInt()
            canvas.drawBitmap(bitmap, from.left.toFloat(), from.top.toFloat(), image)
            canvas.restore()
        }

        private fun lerp(a: Int, b: Int, t: Float) = a + (b - a) * t
        override fun setAlpha(alpha: Int) = Unit
        override fun setColorFilter(filter: android.graphics.ColorFilter?) = Unit
        @Deprecated("Deprecated in Java")
        override fun getOpacity() = android.graphics.PixelFormat.TRANSLUCENT
    }

    private fun takeLaunch(pkg: String?): Launch? {
        val current = launch ?: return null
        launch = null
        val fresh = SystemClock.uptimeMillis() - current.at <= LAUNCH_WINDOW_MS
        return if (fresh && current.pkg == pkg) current else null
    }

    /** The drawn compact pill, relative to the content view; null when HyperOS hides it. */
    private fun islandBounds(owner: View): Rect? {
        (call(owner, "getRoundedRect") as? RectF)?.takeIf { it.width() > 1f && it.height() > 1f }?.let {
            return Rect(it.left.toInt(), it.top.toInt(), it.right.toInt(), it.bottom.toInt())
        }
        val background = call(owner, "getBackgroundView") as? View ?: return null
        if (background.width <= 1 || background.height <= 1) return null
        val at = IntArray(2).also(owner::getLocationOnScreen)
        val bg = IntArray(2).also(background::getLocationOnScreen)
        val left = bg[0] - at[0]
        val top = bg[1] - at[1]
        return Rect(left, top, left + background.width, top + background.height)
    }

    private fun canExpand(owner: Any): Boolean {
        val data = call(owner, "getCurrentIslandData")
        return compact(owner) && clickAllowed(owner) && data != null && call(data, "getView") != null
    }

    private fun expand(owner: Any): Boolean {
        expanding.set(owner)
        return try {
            releaseClicks[owner] = true
            Xp.callMethod(owner, "onIslandClick")
            true
        } catch (t: Throwable) {
            releaseClicks.remove(owner)
            Xp.w("Island gestures expansion failed: $t")
            false
        } finally { expanding.remove() }
    }

    private fun declares(type: Class<*>, name: String): Boolean =
        runCatching { type.declaredMethods.any { it.name == name } }.getOrDefault(false)

    private fun setFlag(owner: Any, name: String, value: Boolean): Boolean =
        runCatching { Xp.setBooleanField(owner, name, value) }.isSuccess

    internal fun field(owner: Any, name: String): Any? =
        runCatching { Xp.getObjectField(owner, name) }.getOrNull()

    internal fun compact(owner: Any): Boolean = IslandGesturePolicy.remap(active,
        call(owner, "getState")?.javaClass?.simpleName)

    private fun landsHere(view: View): Boolean = IslandGesturePolicy.remap(landingEnabled(),
        call(view, "getState")?.javaClass?.simpleName)

    private fun clickAllowed(owner: Any): Boolean {
        val state = call(owner, "getState") ?: return false
        val allowed = runCatching { Xp.callMethod(owner, "canClick", state) as? Boolean }.getOrNull() == true
        val pinning = call(call(owner, "getWindowState"), "getScreenPinning")
        return allowed && call(pinning, "getValue") != true
    }

    internal fun call(owner: Any?, method: String): Any? = owner?.let {
        runCatching { Xp.callMethod(it, method) }.getOrNull()
    }
}
