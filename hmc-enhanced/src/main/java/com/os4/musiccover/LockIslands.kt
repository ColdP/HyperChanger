// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 zyl6932 (HyperMusicCover, https://github.com/zyl6932/HyperMusicCover)
// Modifications Copyright (C) 2026 Lewewe (HyperMusicCover-Enhanced, https://github.com/Lewewe/HyperMusicCover-Enhanced)
package com.os4.musiccover

import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.service.notification.StatusBarNotification
import android.view.View
import java.lang.ref.WeakReference
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The lock screen's notification islands: the notifications the keyguard would show in its
 * stack, shown in the mini player's row instead and taken out of the stack while the row shows.
 *
 * The keyguard decides what its stack shows in one place, KeyguardCoordinator's finalize filter
 * (it asks KeyguardNotificationVisibilityProviderImpl.shouldHideNotification). Hooking that
 * filter does both halves at once. Everything it would have let through - and that is not the
 * media card's own notification - is an island candidate; while [active], those are filtered
 * out, which is the stack's own way of leaving a notification off the lock screen: no row to
 * hide by hand, the AOD, the heads-up and the unlocked shade untouched. A pipeline run ends
 * with Pluggable.onCleanup, which is where the candidates of that run become [notes].
 *
 * The row (MiniPlayerController) turns [active] on only while it is showing; with it off the
 * notifications go straight back to the stack - in the cover, under the control centre, with
 * the feature off - rather than vanishing.
 */
internal object LockIslands {
    /** The one island every notification but the focus ones shares (stackMembers). */
    const val STACK_KEY = "mc:stack"

    /** One notification as an island. */
    class Note(
        val key: String,
        val pkg: String,
        val title: CharSequence,
        val text: CharSequence,
        val icon: Drawable?,
        val focus: Boolean,
        val time: Long,
        val intent: PendingIntent?,
        val group: String?,
        val summary: Boolean,
        /** Shown as the lock screen shows it: the public version. */
        val redacted: Boolean = false,
        /**
         * The super island's own ranking of it, from the focus notification's param_island:
         * islandProperty, islandPriority (1 and 1 without one, as FocusNotifUtils fills in), and
         * islandOrder - whether each update makes it the newest again (DynamicIslandWindowView
         * .updateTime).
         */
        val property: Int = 1,
        val priority: Int = 1,
        val order: Boolean = false,
        /**
         * When it became an island, wall clock: the entry's creation, as the super island's time
         * is its view's making - and for one with islandOrder, its latest update (postTime).
         */
        val since: Long = 0L,
        /** The focus template's timer, the row's chronometer; null for one with none. */
        val timer: Timer? = null,
        /** The focus template's moving picture, the row's Lottie; null for a still one. */
        val anim: Anim? = null,
        /** The focus template's picture when it is a view of the plugin's, shown over [icon]. */
        val live: Live? = null,
        /** The focus template's buttons, in the row's order: the last is its main one. */
        val buttons: List<Button> = emptyList(),
        /** For `op mini`: where [icon] came from (focusPicture), "app" for the app's own. */
        val iconFrom: String = "",
        /** The stack island's notifications, shown as "n+" at the pill's right end; 1 for any other. */
        val count: Int = 1,
    )

    /**
     * A focus template's button as the plugin builds it (ModuleButtonViewHolder.buildAction),
     * the same rule for every app: [iconName] its picture's name - actionIcon(Dark), else the
     * name the app gave its Notification.Action ("icon_name"), else the action's key - looked
     * up in the plugin's own pictures; its plate [bg] and [press] (the dark ones: the lock screen
     * draws the template dark); and what it does, a Notification.Action kept in the extras'
     * miui.focus.actions or an intent URI of [intentType] 1 activity, 2 broadcast, 3 service.
     * [index] is its place in the row (focus_button_icon1, 2, 3), whose own button a tap presses.
     */
    class Button(
        val index: Int,
        val iconName: String?,
        val label: CharSequence?,
        val action: Notification.Action?,
        val intentUri: String?,
        val intentType: Int,
        val bg: Int?,
        val press: Int?,
        val picture: android.graphics.drawable.Icon?,
        val row: WeakReference<View?>,
        val postTime: Long,
        /** 0 a picture, 1 a picture in a progress ring, 2 its title on its plate. */
        val type: Int = 0,
        val titleColor: Int? = null,
        val progress: Progress? = null,
        /** 1-based place in the template's textButton array, 0 for any other button. */
        val textSlot: Int = 0,
    )

    /**
     * A progress button's ring (ActionInfo.progressInfo): [value] 0 to 100, or run by the
     * template's timer when [auto]; anticlockwise when [ccw]; from [color] to [colorEnd].
     */
    class Progress(val value: Int, val auto: Boolean, val ccw: Boolean, val color: Int?, val colorEnd: Int?)

    /**
     * A focus template's animIconInfo: [src] the plugin's name for one of its own Lottie files
     * (LottieResUtils.getLottieRes), played on a loop - [number] times, or for ever - when
     * [autoplay], held still when not (ModuleAnimationTextViewHolder.playAnimation). [row] is
     * the notification's row, whose picture view carries the plugin's context and classes.
     */
    class Anim(val src: String, val number: Int, val autoplay: Boolean, val row: WeakReference<View>) {
        val repeat get() = if (number > 0) number else -1
    }

    /**
     * A focus template's timerInfo, as the plugin runs its chronometer (ModuleViewHolder
     * .initTimerData / setTimerData, TimerSystemCurrentUtils): above 0 it counts up from
     * [whenMs], below 0 down to it; 1, -1, 3 and -3 are running, the rest held at [systemMs].
     */
    class Timer(val type: Int, val whenMs: Long, val systemMs: Long, val totalMs: Long = 0L) {
        val running get() = type == 1 || type == -1 || type == 3 || type == -3

        /** ±3 and ±4 read in minutes and seconds only, the minutes past sixty (NotificationTimeKeeper). */
        val minutes get() = type == 3 || type == 4 || type == -3 || type == -4

        /** Its share of its total, 0 to 100, as a progress button's ring runs it; -1 with no total. */
        fun progress(now: Long = System.currentTimeMillis()): Float =
            if (totalMs > 0L) elapsedMs(now).toFloat() / totalMs * 100f else -1f

        /** What the chronometer reads now, in milliseconds. */
        fun elapsedMs(now: Long = System.currentTimeMillis()): Long {
            val at = if (running) now else systemMs
            return (if (type > 0) at - whenMs else whenMs - at).coerceAtLeast(0L)
        }

        /** As the chronometer draws it: M:SS, or H:MM:SS past the hour; MM:SS for the minute kinds. */
        fun text(now: Long = System.currentTimeMillis()): String {
            val s = elapsedMs(now) / 1000L
            return if (minutes) String.format(java.util.Locale.ROOT, "%02d:%02d", s / 60, s % 60)
            else android.text.format.DateUtils.formatElapsedTime(s)
        }
    }

    /** An island's standing for a place in the row, as the super island's compareState reads it. */
    class Rank(val property: Int, val priority: Int, val time: Long)

    /**
     * This lock screen's islands in the super island's order: the one it would put in the big
     * island first (see [rankOf]).
     */
    @Volatile var notes: List<Note> = emptyList()
        private set

    private val main = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    private var filter: WeakReference<Any>? = null
    private var active = false
    private var focusCheck: java.lang.reflect.Method? = null

    /** Candidates of the pipeline run in progress, in the order the filter saw them. */
    private val pending = LinkedHashMap<String, Note>()
    /** This run found the lock screen: its candidates are all there is, and the rest are gone. */
    private var lockedRun = false

    /** Put back in the stack by a tap: an island no more until the lock screen goes. */
    private val released = HashSet<String>()

    /**
     * Every notification that is not a focus one is one island, [STACK_KEY] (2026-09-25, the
     * user's rule: QQ and WeChat made an island of every message). These are its notifications,
     * the newest - the one it shows - first, whether it is in the row or out in the stack.
     */
    @Volatile var stackMembers: List<String> = emptyList()
        private set

    /** The stack island as the row shows it; null with no notification in it. */
    private var stackNote: Note? = null
    private var stackFrom: List<Note> = emptyList()

    /** The stack island tapped open: all of its notifications back in the stack, new ones too. */
    private var stackOut = false

    /** The ordinary notifications are in the island, not out as the stack's list. */
    fun stackInIsland(): Boolean = active && !stackOut

    /**
     * For NumStateProbe: ordinary notifications left in the stack instead of the stack island,
     * so the stack's own "N notifications" state can be looked at with them in it. Not saved.
     */
    @Volatile private var probeNormalsInStack = false

    @JvmStatic fun setProbeNormalsInStack(on: Boolean) {
        probeNormalsInStack = on
        invalidate("probe: ordinary notifications ${if (on) "in the stack" else "in the island"}")
    }

    /**
     * The stack island folds the ordinary notifications ColorOS's way (NumState, 2026-09-30):
     * their rows stay in the stack, the stack folded to its "N个通知" state hides them, and the
     * island stands where that line was - shown while the stack is folded, gone while it is open
     * as its list. Opening it is the stack scrolling to its list; closing it, back. None of the
     * old way's taking rows out of the pipeline and giving them back (release/recapture), and
     * none of its flights for these rows.
     *
     * Only with NumState's hooks in; without them, the old way.
     */
    private val nativeStack get() = NumState.available
    @Volatile private var notificationDefault = "NUMBER"
    @Volatile private var allowBottomStack = false
    private var applyNotificationDefault = true

    fun allowsBottomStack(): Boolean = allowBottomStack && stackMembers.size > 1
    fun foldsOnSwipe(): Boolean = notificationDefault != "NUMBER"

    private fun collectsOrdinary(): Boolean =
        !(offBesidePlayer && playerAlone()) && (!foldsOnSwipe() || nativeStack)

    /** Request 15: beside the player alone, notifications are HyperOS's own. */
    @Volatile private var offBesidePlayer = false
    /** The media card is out on the lock screen, not put away into the capsule. */
    @Volatile private var playerCard = false
    private var playerWasAlone = false

    fun setOffBesidePlayer(on: Boolean) {
        if (offBesidePlayer == on) return
        offBesidePlayer = on
        playerWasAlone = playerAlone()
        main.post { collectionChanged("capsule off beside the player: $on") }
    }

    /** The player is there, with neither the big cover nor the lyrics. */
    private fun playerAlone(): Boolean =
        if (Main.coverModeOn()) LockLyrics.playerPage() else playerCard

    fun setPlayerCard(out: Boolean) {
        playerCard = out
        syncPlayer()
    }

    /** Asked wherever that can change; does nothing until it has. */
    @JvmStatic fun syncPlayer() {
        if (!offBesidePlayer) return
        val alone = playerAlone()
        if (alone == playerWasAlone) return
        playerWasAlone = alone
        main.post { collectionChanged(if (alone) "player alone" else "player alone no more") }
    }

    /** The island took the ordinary notifications, or gave them back to the stack. */
    private fun collectionChanged(why: String) {
        applyNotificationDefault = true
        endArrival(why)
        arrived.clear()
        val collects = collectsOrdinary()
        if (!collects) {
            stackMembers = emptyList()
            stackNote = null
        }
        updateFolding()
        publish()
        invalidate(why)
        // The stack stays where it was scrolled to: take it to the folded count, or back to the
        // state HyperOS's own setting asks for.
        main.post { if (Main.onKeyguardNow()) NumState.goTo(
            if (collects) notificationDefault else NumState.systemDefault(), why = why) }
    }

    fun setNotificationStyle(style: Int, allowStack: Boolean) {
        val default = when (style) {
            MiniPlayerConfig.NOTIFICATIONS_LIST -> "LIST"
            MiniPlayerConfig.NOTIFICATIONS_STACK -> "STACK"
            else -> "NUMBER"
        }
        if (notificationDefault == default && allowBottomStack == allowStack) return
        applyNotificationDefault = notificationDefault != default || applyNotificationDefault
        notificationDefault = default
        allowBottomStack = allowStack
        endArrival("notification mode changed")
        arrived.clear()
        if (!collectsOrdinary()) {
            stackMembers = emptyList()
            stackNote = null
        }
        if (active || !collectsOrdinary()) updateFolding()
        publish()
        invalidate("notification mode changed")
    }

    private fun updateFolding() {
        NumState.setFolding(collectsOrdinary(), notificationDefault)
    }

    /** For the controller: the stack island opens as the stack's list (openStack), no flight. */
    fun foldsNatively(): Boolean = nativeStack

    /** Folded, as the stack last said; read from it when it has not said yet. */
    private fun stackFolded(): Boolean = NumState.inNumber ?: (NumState.state() == "NUMBER")

    /** The stack island stands for the folded stack right now (NumState's hands-up asks). */
    fun foldsToCount(): Boolean = nativeStack && collectsOrdinary() &&
        (active || spreading) && stackMembers.isNotEmpty()

    /**
     * The whole row is out as the lock screen's own cards while the stack is its list (the
     * controller's Spread, ColorOS's list state): every focus notification's row in the stack
     * with the ordinary ones, the islands' views morphing into them and back. The row still
     * stands for them (active is left alone), so nothing about the islands is rebuilt meanwhile.
     */
    @Volatile private var spreading = false

    /** For NumState: the list is the spread's, not a pile to fold. */
    fun spreadingNow(): Boolean = spreading

    fun setSpread(on: Boolean) {
        if (spreading == on) return
        spreading = on
        if (on) beginNotificationListArtwork()
        NumState.trace("spread=$on")
        // Over: the island stands as the stack does. A pull let go before the stack ever left its
        // fold said nothing (no exitNumState), and the island taken out for it stayed out.
        if (!on && nativeStack) stackOut = !stackFolded()
        publish()
        invalidate(if (on) "row spread out as the list" else "row folded back")
    }

    /** The focus islands of the last run, before the stack island is put with them (publish). */
    private var focusShown: List<Note> = emptyList()

    fun install(classLoader: ClassLoader) {
        focusCheck = runCatching {
            Xp.findClass("com.android.systemui.statusbar.notification.utils.FocusUtils", classLoader)
                .getDeclaredMethod("isFocusNotification", Notification::class.java)
                .also { it.isAccessible = true }
        }.getOrNull()
        val filterClass = runCatching {
            Xp.findClass("com.android.systemui.statusbar.notification.collection.coordinator." +
                "KeyguardCoordinator\$notifFilter\$1", classLoader)
        }.getOrElse {
            Xp.w("MCIsland: keyguard filter unavailable, no notification islands: $it")
            return
        }
        runCatching {
            Xp.hookAll(filterClass, "shouldFilterOut") { chain ->
                val hidden = chain.proceed() as Boolean
                runCatching { consider(chain.thisObject, chain.args, hidden) }
                    .getOrDefault(hidden)
            }
        }.onFailure { Xp.w("MCIsland: filter hook failed: $it"); return }
        runCatching {
            val pluggable = Xp.findClass("com.android.systemui.statusbar.notification.collection." +
                "listbuilder.pluggable.Pluggable", classLoader)
            Xp.hookAll(pluggable, "onCleanup") { chain ->
                val result = chain.proceed()
                if (chain.thisObject === filter?.get()) runCatching { commit() }
                result
            }
        }.onFailure { Xp.w("MCIsland: run end unavailable: $it") }
        NumState.install(classLoader)
        NumState.addListener { folded ->
            if (!nativeStack) return@addListener
            main.post { followStack("stack ${if (folded) "folded" else "opened"}") }
        }
    }

    /**
     * The stack island follows the stack: in the row while the stack is folded, out while it is
     * open. The islands put together again without a pipeline run - nothing in the stack changed.
     */
    private fun followStack(why: String) {
        val open = !stackFolded()
        // Pulled down: the new ones go into the island with the rest. (Not on LIST: with one row
        // out, the pile reads as the list.)
        if (!open) endArrival(why)
        // The new ones out alone leave the island where it stands (the user, 2026-11-20).
        val out = open && !arrivalOut
        if (out != stackOut) {
            stackOut = out
            NumState.trace("$why: island ${if (out) "out" else "in"}")
        }
        publish()
    }

    /** For `op mini`: what the filter has, and whether the stack is leaving it out. */
    fun describe(): String = "islands active=$active cover=$cover filter=${filter?.get() != null} " +
        "released=${released.size} stack=${stackMembers.size}${if (stackOut) "/out" else ""} notes=" + notes.joinToString(",") {
            (if (it.focus) "F:" else "") + (if (it.redacted) "R:" else "") + it.pkg +
                (if (!it.focus || it.redacted) "<${it.iconFrom}>" else "") +
                "[${it.property}/${it.priority}${if (it.order) "/o" else ""} " +
                "t=-${(System.currentTimeMillis() - it.since) / 1000}s]" +
                (if (it.focus && !it.redacted) "{${it.timer?.let { t -> "timer ${t.type} ${t.text()} " } ?: ""}" +
                    "'${it.title.take(20)}'/'${it.text.take(20)}' icon=${it.icon?.javaClass?.simpleName}<${it.iconFrom}> " +
                    "anim=${it.anim?.let { a -> "${a.src}/${a.autoplay}/row=${a.row.get() != null}" }} " +
                    (it.live?.let { l -> "live=${l.id} " } ?: "") +
                    "btn=${it.buttons.joinToString("/") { b -> "${b.index}:t${b.type}:${b.iconName}" }}}" else "")
        } + (if (creationUnreadable) " creation=unreadable" else "") +
        (if (nativeStack) " || ${NumState.describe()}" else "")

    fun addListener(listener: () -> Unit) {
        listeners.addIfAbsent(listener)
    }

    fun removeListener(listener: () -> Unit) {
        listeners.remove(listener)
    }

    /**
     * Whether the row is showing the islands, and so whether the stack should leave them out.
     * A change runs the pipeline again at once, so the stack follows the row.
     */
    fun setActive(value: Boolean) {
        if (active == value) return
        active = value
        // The row has the islands again: the cover's hold on the focus ones is over.
        if (value && cover) {
            main.removeCallbacks(coverOff)
            cover = false
        }
        if (nativeStack) {
            // On for good once the islands have shown (off only with the feature: stopFolding).
            if (value) {
                updateFolding()
                NumState.foldIfPiled("row showing")
            }
            followStack("row ${if (value) "showing" else "gone"}")
        }
        invalidate("row ${if (value) "showing" else "gone"}")
    }

    /** The islands are off altogether: the stack folds as the user's own setting says again. */
    fun stopFolding() {
        NumState.setFolding(false)
    }

    /**
     * The music's cover is up: the lock screen is the media card's alone, and the focus
     * notifications (a timer, navigation) stay out of its stack as they stay out of it when the
     * row shows them - the user asked for the card alone in the cover (2026-09-25). Leaving the
     * cover, they stay out until the row has them again (setActive) or a moment has passed:
     * let back in at once, their rows stood in the stack for the frames before the row took them.
     *
     * With the row showing, [active] already keeps every one of them out, so the cover changes
     * nothing the filter decides and the pipeline is not run for it: that run was a whole list
     * rebuild on the first frame of every entry, and a dropped frame each time (traced
     * 2026-09-25, 22 entries out of 22). [setActive] runs it if the row goes while the cover is up.
     */
    private var cover = false

    fun setCoverMode(value: Boolean) {
        syncPlayer()
        if (value) {
            main.removeCallbacks(coverOff)
            if (!cover) {
                cover = true
                notificationArtworkNavigation.reset()
                if (!active) invalidate("cover up")
            }
            updateNotificationArtwork()
        } else if (cover) {
            main.removeCallbacks(notificationArtworkUpdate)
            notificationArtworkQueued = false
            notificationArtworkTouching = false
            artworkGestureDirection.clearTouch()
            artworkMotionUntil = 0L
            requestedArtworkListAt = 0L
            previousArtworkScroll = null
            notificationArtworkNavigation.reset()
            main.removeCallbacks(coverOff)
            main.postDelayed(coverOff, COVER_RELEASE_MS)
        }
    }

    private val coverOff = Runnable {
        if (cover) {
            cover = false
            if (!active) invalidate("cover gone")
        }
    }

    private const val COVER_RELEASE_MS = 1500L

    /** A tapped island goes back into the stack, for the rest of this lock screen. */
    fun release(key: String) { android.os.Trace.beginSection("MC li.release"); try {
        if (key == STACK_KEY && nativeStack) {
            openStack("released")
            return
        }
        if (key == STACK_KEY) {
            if (!stackOut) {
                stackOut = true
                invalidate("stack released")
            }
            return
        }
        if (released.add(key)) invalidate("island $key released")
    } finally { android.os.Trace.endSection() } }

    /** A notification put back in the stack comes back into the row: collapsed into it. */
    fun recapture(key: String) { android.os.Trace.beginSection("MC li.recapture"); try {
        if (key == STACK_KEY && nativeStack) {
            NumState.goTo("NUMBER", why = "recaptured")
            return
        }
        if (key == STACK_KEY) {
            if (stackOut) {
                stackOut = false
                invalidate("stack recaptured")
            }
            return
        }
        if (released.remove(key)) invalidate("island $key recaptured")
    } finally { android.os.Trace.endSection() } }

    /**
     * The stack island opened: the stack scrolled out to its list, and the island out of the
     * row at once rather than when the stack says it has left its fold - a frame or two later,
     * with the pill showing a notification whose rows are already coming out under it.
     */
    fun openStack(why: String, scroll: Boolean = true) {
        // Not scrolled (no model to ask): the island stays, or nothing would be left to tap.
        // [scroll] false: a finger scrolls it (the spread pulled open) - only the island goes.
        if (scroll) beginNotificationListArtwork()
        if (scroll && !NumState.goTo("LIST", why = why).startsWith("scrollY")) {
            notificationArtworkNavigation.reset()
            updateNotificationArtwork()
            return
        }
        if (!stackOut) {
            stackOut = true
            NumState.trace("$why: island out")
            publish()
        }
    }

    /**
     * Folded natively, the stack island's rows are the stack's own, never let out or taken back:
     * nothing of the old way's (a pull on a released row, the pile, the list's rest scroll)
     * should take them for released ones.
     */
    fun isReleased(key: String): Boolean =
        if (key == STACK_KEY) stackOut && !nativeStack else key in released

    fun releasedKeys(): List<String> =
        released.toList() + if (stackOut && !nativeStack) listOf(STACK_KEY) else emptyList()

    /** A notification as last read, released or not: what a row collapsing back will show. */
    fun noteFor(key: String): Note? = if (key == STACK_KEY) stackNote else readCache[key]?.second

    /**
     * The stack island's newest notification, when every notification in it is one app's and
     * that one opens something: tapped, the island opens it as its row would, rather than
     * spreading the stack out to show one app's notifications (the user, 2026-10-07). Null for
     * more than one app, or nothing to open.
     */
    fun stackSingleAppLead(): String? {
        val members = stackFrom
        val lead = members.firstOrNull() ?: return null
        if (lead.intent == null || members.any { it.pkg != lead.pkg }) return null
        return lead.key
    }

    /** [key]'s notifications: the stack island's, or itself. */
    fun membersOf(key: String): List<String> = if (key == STACK_KEY) stackMembers else listOf(key)

    private fun invalidate(reason: String) {
        val f = filter?.get() ?: return
        // Each is a rebuild of the whole notification list on the next frame (3-8ms on the lock
        // screen); named in a system trace, so the ones landing mid-animation can be told apart.
        traced("MC li.invalidate $reason") {
            runCatching { Xp.callMethod(f, "invalidateList", "MusicCover: $reason") }
        }
    }

    /**
     * The screen going off locks it: the pipeline is run then, so the islands are read by the
     * time it wakes. Unlocked runs read nothing, and nothing ran again until the row showed and
     * asked (setActive) - woken from the doze, the pill stood alone for four frames and then
     * narrowed for the small island coming up beside it (filmed 2026-09-26).
     */
    private var screenWatch = false

    private fun watchScreen() {
        if (screenWatch) return
        val ctx = Main.sAppCtx ?: return
        screenWatch = true
        runCatching {
            ctx.registerReceiver(object : android.content.BroadcastReceiver() {
                override fun onReceive(c: android.content.Context, i: android.content.Intent) {
                    endArrival("screen off")
                    // The keyguard locks a moment after the screen goes: once then, once to be sure.
                    for (delay in SCREEN_OFF_READS) main.postDelayed({ invalidate("screen off") }, delay)
                }
            }, android.content.IntentFilter(android.content.Intent.ACTION_SCREEN_OFF))
        }.onFailure { screenWatch = false }
    }

    private val SCREEN_OFF_READS = longArrayOf(150L, 900L)

    /** One filter call: records the candidate, and filters it out if the row has it. */
    private fun consider(filterObject: Any, args: List<Any?>, hidden: Boolean): Boolean {
        if (filter?.get() !== filterObject) filter = WeakReference(filterObject)
        watchScreen()
        if (hidden) return true
        val entry = args.firstOrNull() ?: return false
        if (!lockedOrLocking(filterObject)) {
            postsArmed = false
            applyNotificationDefault = true
            endArrival("unlocked")
            // Unlocked: what a tap put back is an island again on the next lock screen.
            released.clear()
            if (!nativeStack) stackOut = false
            // Unlocking, the keyguard is "not locked" from the first frame of its fade-out,
            // while the row is still drawn on it: letting the islands go then put every one
            // of them in the fading stack at once - a flash of rows on each unlock (filmed
            // 2026-09-25). They stay islands until the lock screen is off the screen; the row
            // turning off after that runs the pipeline again (setActive).
            if (!active || !Main.onKeyguardNow()) return false
            val key = (Xp.getObjectField(entry, "mSbn") as? StatusBarNotification)?.key
            // Folded natively, the stack island's rows were never out of the stack to flash in.
            val held = key != null && notes.any {
                it.key == key || it.key == STACK_KEY && !nativeStack && key in stackMembers
            }
            if (held) watchUnlock()
            return held
        }
        lockedRun = true
        val note = read(entry, redacted(filterObject, entry)) ?: return false
        if (!note.focus && (probeNormalsInStack || !collectsOrdinary())) return false
        // Folded natively, an ordinary notification is read for the stack island and left in
        // the stack: the stack's own fold hides it.
        if (!note.focus && nativeStack) {
            noteArrival(entry)
            pending[note.key] = note
            // While new notifications are out on their own, the rest wait in the island: left
            // out by us, so not weighed for a later filter (dropUnshown would take them for gone).
            if (arrivalOut && note.key !in arrivalKeys) return true
            // Passed here, it can still be left off the lock screen by a filter after this one:
            // weighed once the run is over (commit), by where the run put it.
            pendingEntries[note.key] = entry
            return false
        }
        val out = if (note.focus) note.key in released else stackOut
        // Spread out, every focus row is the list's, the cover's too: tapped open in the cover,
        // the list came up with the ordinary notifications alone (the user, 2026-09-30).
        val kept = !spreading && (active && !out || cover && note.focus && !out)
        // A focus notification whose row is still being inflated has no template yet to say it
        // shows in full: read now, it came up as the redacted "系统界面组件 / 你有一条新消息"
        // with the plugin's icon, and turned into "手电筒 使用中" eight frames later (filmed
        // 2026-09-29). Kept out of the stack but not an island until the inflation's own run.
        if (note.focus && !rowInflated(entry)) return kept
        pending[note.key] = note
        return kept
    }

    /**
     * F1/F7 (the user, 2026-11-20): a notification posted while the lock screen is up shows on
     * its own as a plain row - the stack's pile with every other ordinary notification left out -
     * and goes into the stack island only when pulled down (the stack's own fold). Updates of one
     * already here count only when they alert again (not ongoing, not alert-once).
     */
    private val postSeen = HashMap<String, Long>()
    /** A locked run has filled [postSeen]: what the next one finds new was posted since. */
    private var postsArmed = false
    /** New posts not yet shown out, by key: their post time. */
    private val arrived = HashMap<String, Long>()
    /** The new notifications out on their own, until pulled down into the island. */
    private val arrivalKeys = HashSet<String>()
    @Volatile private var arrivalOut = false
    fun arrivalShown(): Boolean = arrivalOut

    private fun noteArrival(entry: Any) {
        val sbn = Xp.getObjectField(entry, "mSbn") as? StatusBarNotification ?: return
        if (postSeen.size > 300) postSeen.clear()
        val before = postSeen.put(sbn.key, sbn.postTime)
        // Posted a while ago: read late (SystemUI starting, a row coming back), not arriving.
        if (!postsArmed || before == sbn.postTime ||
            System.currentTimeMillis() - sbn.postTime > ARRIVAL_FRESH_MS) return
        val quiet = before != null && (sbn.isOngoing ||
            sbn.notification.flags and Notification.FLAG_ONLY_ALERT_ONCE != 0)
        if (!quiet) arrived[sbn.key] = sbn.postTime
    }

    private const val ARRIVAL_FRESH_MS = 10_000L

    /** The rest of the ordinary notifications back in the stack. */
    private fun endArrival(why: String) {
        if (!arrivalOut) return
        arrivalOut = false
        arrivalKeys.clear()
        NumState.trace("arrival over: $why")
        main.post { invalidate("arrival over: $why") }
    }

    private fun screenOn(): Boolean = runCatching {
        (Main.sAppCtx!!.getSystemService(android.content.Context.POWER_SERVICE) as android.os.PowerManager).isInteractive
    }.getOrDefault(false)

    /** The entry's row is there with its content laid out. Unreadable counts as there. */
    private fun rowInflated(entry: Any): Boolean = runCatching {
        val row = Xp.getObjectField(entry, "row") ?: return false
        val layout = Xp.callMethod(row, "getPrivateLayout") ?: return true
        Xp.callMethod(layout, "getContractedChild") != null
    }.getOrDefault(true)

    /**
     * Islands held through an unlock's fade-out go back the moment the lock screen is off the
     * screen. Nothing else is sure to run the pipeline then - the row stops updating while the
     * keyguard goes away - so this looks, frame-ish, for as long as it takes.
     */
    private fun watchUnlock() {
        if (unlockWatch) return
        unlockWatch = true
        val started = android.os.SystemClock.uptimeMillis()
        main.post(object : Runnable {
            override fun run() {
                val waited = android.os.SystemClock.uptimeMillis() - started
                if (Main.onKeyguardNow() && waited < UNLOCK_WATCH_MS) {
                    main.postDelayed(this, 32L)
                    return
                }
                unlockWatch = false
                invalidate("lock screen off the screen")
            }
        })
    }

    private var unlockWatch = false
    private const val UNLOCK_WATCH_MS = 3000L

    /** The provider's own reading of the keyguard: showing, or about to be. */
    private fun lockedOrLocking(filterObject: Any): Boolean = runCatching {
        val found = provider?.get() ?: Xp.getObjectField(
            Xp.getObjectField(filterObject, "this\$0"), "keyguardNotificationVisibilityProvider")
            .also { provider = WeakReference(it) }
        Xp.callMethod(found, "isLockedOrLocking") as Boolean
    }.getOrElse { Main.keyguardLocked() }

    private var provider: WeakReference<Any>? = null

    /**
     * Whether the lock screen shows this notification's public version, as its row would: the
     * stack's own rule (SensitiveContentCoordinatorImpl.onBeforeRenderList) - the user's lock
     * screen is in public mode and the notification needs redaction. That coordinator only runs
     * on what the stack renders, which an island is not, so the entry's own flag can be stale
     * and the rule is asked again here; the flag still counts (app lock and the like set it).
     *
     * Filmed 2026-09-25: an island showed a QQ group's name and message, and the row it opened
     * into said only "QQ / 你有一条新消息" - the island had shown what the lock screen hides, and
     * the landing jumped from one to the other.
     */
    private fun redacted(filterObject: Any, entry: Any): Boolean {
        // A focus notification whose template is up shows in full whatever the rule says:
        // ExpandableNotificationRow.setHideSensitive shows the public version only when
        // !injector.focusNotificationWithinInflatedView. Redacted by the rule, a stopwatch's
        // island read "你有一条新消息" and its row "1:44:24 秒表" (2026-09-25).
        if (focusTemplateUp(entry)) return false
        val flagged = runCatching {
            Xp.callMethod(Xp.getObjectField(entry, "mSensitive"), "getValue") == true
        }.getOrDefault(false)
        if (flagged) return true
        return runCatching {
            // consider() has just asked the provider about the keyguard, which found it.
            val found = provider?.get() ?: Xp.getObjectField(
                Xp.getObjectField(filterObject, "this\$0"), "keyguardNotificationVisibilityProvider")
            val manager = Xp.getObjectField(found, "lockscreenUserManager")
            @Suppress("DEPRECATION")
            val owner = (Xp.getObjectField(entry, "mSbn") as StatusBarNotification).userId
            val current = runCatching { Xp.getObjectField(manager, "mCurrentUserId") as Int }
                .getOrDefault(owner)
            val public = Xp.callMethod(manager, "isLockscreenPublicMode", current) == true ||
                Xp.callMethod(manager, "isLockscreenPublicMode", owner) == true
            public && (Xp.callMethod(manager, "getRedactionType", entry) as Number).toInt() != 0
        }.getOrElse {
            if (!redactionUnreadable) {
                redactionUnreadable = true
                Xp.log("MCIsland: redaction unreadable, islands show full content: $it")
            }
            false
        }
    }

    private var redactionUnreadable = false

    /** The entry's row has its focus template inflated (the row injector's own flag). */
    private fun focusTemplateUp(entry: Any): Boolean = runCatching {
        val row = Xp.getObjectField(entry, "row") ?: return false
        val injector = rowInjector(row) ?: return false
        Xp.getObjectField(injector, "focusNotificationWithinInflatedView") == true
    }.getOrDefault(false)

    private fun rowInjector(row: Any): Any? {
        runCatching { return Xp.callMethod(row, "getInjector") }
        var c: Class<*>? = row.javaClass
        while (c != null && c != Any::class.java) {
            for (f in c.declaredFields) {
                if (!f.type.name.endsWith("Injector")) continue
                f.isAccessible = true
                val v = f.get(row) ?: continue
                if (hasField(v.javaClass, "focusNotificationWithinInflatedView")) return v
            }
            c = c.superclass
        }
        return null
    }

    private fun hasField(start: Class<*>, name: String): Boolean {
        var c: Class<*>? = start
        while (c != null && c != Any::class.java) {
            if (c.declaredFields.any { it.name == name }) return true
            c = c.superclass
        }
        return false
    }

    /**
     * Read notes by key, kept while the notification is unchanged: the filter runs for every
     * notification on every pipeline run, and loading an icon each time is not free. Redacted
     * and not are two readings of one notification, and the stamp tells them apart.
     */
    private val readCache = HashMap<String, Pair<Long, Note>>()

    /**
     * Each focus notification's last picture of its own (not the row's), by key: an update read
     * before its pictures draw keeps the one it had instead of the row's app icon.
     */
    private val lastPicture = HashMap<String, Pair<Drawable, String>>()

    /**
     * The ordinary notifications this run left in the stack, by key: their entries, to see at
     * the run's end whether the lock screen shows them at all (dropUnshown).
     */
    private val pendingEntries = HashMap<String, Any>()

    /** For `op mini`: the notifications the lock screen itself left out, and by which filter. */
    @Volatile private var systemHidden = ""

    /** For `op numstate` too (`op mini` answers nothing when it is long). */
    fun systemHiddenForProbe(): String = systemHidden

    /**
     * An ordinary notification this filter let through that the run still left off the lock
     * screen: HyperOS filters what the lock screen may show after this one - Nagram, whose
     * notifications never show there, stood in the stack island and in its apps' picture (the
     * user, 2026-09-30). Read at the run's end, where the run put it: no parent is not in the
     * list - excluded by a later filter (its attach state names which), or pruned with its group.
     * Unreadable, it stays: an island too many is better than a notification lost.
     */
    private fun dropUnshown() {
        if (pendingEntries.isEmpty()) return
        val dropped = StringBuilder()
        for ((key, entry) in pendingEntries) {
            val state = runCatching { Xp.getObjectField(entry, "attachState") }.getOrNull() ?: continue
            val parent = runCatching { Xp.getObjectField(state, "parent") }.getOrElse { continue }
            if (parent != null) continue
            pending.remove(key)
            val by = runCatching { Xp.getObjectField(state, "excludingFilter") }.getOrNull()
                ?.let { f -> runCatching { Xp.callMethod(f, "getName") as String }.getOrNull() ?: f.javaClass.simpleName }
                ?: "pruned"
            dropped.append(key.substringAfter('|').substringBefore('|')).append(':').append(by).append(' ')
        }
        pendingEntries.clear()
        systemHidden = dropped.toString().trim()
    }

    /** The run is over: its candidates are the islands. */
    private fun commit() {
        dropUnshown()
        val all = pending.values.toList()
        pending.clear()
        stamp(all, lockedRun)
        // Only the island's own: a group's summary, reposted with each child, is never a row here.
        val fresh = if (postsArmed) arrived.keys.filter { k -> all.any { it.key == k && !it.focus && !it.summary } }.toSet()
            else emptySet()
        // A new row is often not in the list yet on its first run (dropUnshown): it waits for the
        // next one, as long as it is still fresh.
        arrived.keys.removeAll(fresh)
        val now = System.currentTimeMillis()
        arrived.values.removeAll { now - it > ARRIVAL_FRESH_MS }
        if (lockedRun) postsArmed = true
        lockedRun = false
        // A group shows as its children; its summary only when it has none here.
        val grouped = all.filter { !it.summary && it.group != null }.mapNotNull { it.group }.toSet()
        val shown = all.filter { !(it.summary && it.group in grouped) }
        // Every notification but the focus ones in one island, the newest in front.
        val members = shown.filter { !it.focus }.sortedWith(bigFirst)
        stackMembers = members.map { it.key }
        stackNote = aggregate(members)
        // Which notification fronts the stack island, each time that changes: after a fold the
        // capsule showed the older one for ~0.4 s before the newest (recording 2026-10-24).
        val front = members.firstOrNull()?.key
        if (front != lastFrontKey) {
            lastFrontKey = front
            MiniPlayerRuntime.noteTouch("stack front -> ${front?.substringAfter('|')?.substringBefore('|') ?: "none"} " +
                "of ${members.size} (${members.joinToString(",") { m -> rankOf(m.key)?.let { "${it.property}/${it.priority}/${it.time % 100000}" } ?: "-" }})")
        }
        focusShown = shown.filter { it.focus && it.key !in released }
        if (nativeStack) {
            // The stack said nothing yet this lock screen: read where it is.
            stackOut = !stackFolded() && !arrivalOut
            // Not the spread's own run (its focus rows coming in): the stack is on its way to
            // the list, and read as a pile on the way it was folded back (2026-09-30).
            if (fresh.isNotEmpty()) NumState.trace("arrival ${fresh.size} active=$active spread=$spreading " +
                "n=${members.size} folded=${stackFolded()} on=${screenOn()} out=$arrivalOut")
            if (foldsOnSwipe()) {
                if (active && !spreading && members.isNotEmpty() && screenOn()) {
                    updateFolding()
                    val target = notificationDefault
                    if (NumState.state() != target &&
                        (applyNotificationDefault || fresh.isNotEmpty() && stackFolded())) {
                        main.post {
                            if (notificationDefault == target && active && !spreading && screenOn()) {
                                NumState.goTo(target, why = "lock screen notification default")
                            }
                        }
                    }
                    applyNotificationDefault = false
                }
            } else if (arrivalOut) {
                // Dismissed, or gone: the rest come back. Another new one joins the ones out.
                arrivalKeys.retainAll(stackMembers.toSet())
                if (arrivalKeys.addAll(fresh)) main.post {
                    invalidate("another new notification out")
                    main.post { if (stackFolded()) NumState.goTo("STACK", why = "another new notification") }
                }
                if (arrivalKeys.isEmpty()) endArrival("its notifications gone")
            } else if (fresh.isNotEmpty() && active && !spreading && stackFolded() && screenOn()) {
                arrivalOut = true
                arrivalKeys.addAll(fresh)
                // Not from inside the pipeline's run: the rest left out on the next run, and the
                // stack scrolled to its pile once that one has laid out.
                main.post {
                    invalidate("new notification out alone")
                    main.post { NumState.goTo("STACK", why = "new notification") }
                }
            } else if (active && !spreading && members.isNotEmpty()) NumState.foldIfPiled("notifications changed")
        }
        publish()
    }

    /** The stack island's front notification last published, for its trace. */
    private var lastFrontKey: String? = null

    /** Keep HyperOS's intermediate pile while the cover owns the media scene. */
    fun keepsCoverStack(): Boolean = Main.coverModeOn() && stackMembers.size > 1

    /**
     * Folding stops at that pile first (HyperOS's two steps). ColorOS's capsule has none: the
     * list and the pile go down into it in one (the maintainer, 2026-10-24).
     */
    fun keepsPileOnFold(): Boolean = keepsCoverStack() && !MiniPlayerRuntime.colorOsStyle()

    fun notificationArtworkExpanded(): Boolean {
        if (stackMembers.size <= 1) return false
        val state = NumState.state()
        return spreading || stackOut || state == "STACK" || state == "LIST"
    }

    private val notificationArtworkNavigation = NotificationArtworkPolicy()
    private val artworkGestureDirection = ArtworkGestureDirection()
    private var previousArtworkScroll: Int? = null
    private var requestedArtworkListAt = 0L
    private var artworkMotionUntil = 0L
    private var notificationArtworkQueued = false
    private var notificationArtworkDue = 0L
    private var notificationArtworkTouching = false
    private var notificationArtworkRunning = false
    private var notificationArtworkSamples = 0L
    private var notificationArtworkState: String? = null

    /** Read-only counters let the probe verify that an idle pile has no polling timer. */
    fun notificationArtworkSampling(): String = "samples=$notificationArtworkSamples" +
            " queued=$notificationArtworkQueued running=$notificationArtworkRunning touching=$notificationArtworkTouching state=$notificationArtworkState"

    private var artworkPerfOn = false
    private var artworkPerfSamples = 0L
    private var artworkPerfGeometry = 0L
    private var artworkPerfWallNs = 0L
    private var artworkPerfCpuNs = 0L
    private var artworkPerfMaxNs = 0L
    private var artworkPerfStarted = 0L

    /** Timing is enabled only during an explicit probe, with no per-frame logging. */
    fun notificationArtworkPerf(reset: Boolean, finish: Boolean): String {
        if (reset) {
            artworkPerfSamples = 0L
            artworkPerfGeometry = 0L
            artworkPerfWallNs = 0L
            artworkPerfCpuNs = 0L
            artworkPerfMaxNs = 0L
            artworkPerfStarted = android.os.SystemClock.uptimeMillis()
            artworkPerfOn = true
        }
        val result = org.json.JSONObject()
            .put("elapsedMs", android.os.SystemClock.uptimeMillis() - artworkPerfStarted)
            .put("samples", artworkPerfSamples).put("geometryQueries", artworkPerfGeometry)
            .put("wallNs", artworkPerfWallNs).put("cpuNs", artworkPerfCpuNs)
            .put("maxWallNs", artworkPerfMaxNs).put("queued", notificationArtworkQueued)
            .put("touching", notificationArtworkTouching).put("state", notificationArtworkState)
            .put("eligible", tracksNotificationArtwork()).toString()
        if (finish) artworkPerfOn = false
        return result
    }

    fun tracksNotificationArtwork(): Boolean = keepsCoverStack()
            && Main.keyguardLocked() && Main.screenOnCached()

    /** Capture the idle baseline before the native setter moves it; never discard it at rest. */
    fun notificationArtworkMotion(before: Int?) {
        if (!tracksNotificationArtwork()) return
        if (!notificationArtworkQueued && !notificationArtworkRunning) {
            artworkGestureDirection.reset()
            if (before != null) previousArtworkScroll = before
        }
        val now = android.os.SystemClock.uptimeMillis()
        artworkMotionUntil = now + 200L
        if (notificationArtworkRunning) return
        val delay = NotificationArtworkPolicy.wakeDelay(notificationArtworkQueued, notificationArtworkDue, now)
        if (delay >= 0L) queueNotificationArtwork(delay)
    }

    /** Observe the whole shade window so a gesture starting on the media card is included. */
    fun notificationArtworkTouch(event: android.view.MotionEvent) {
        val action = event.actionMasked
        if (action == android.view.MotionEvent.ACTION_UP || action == android.view.MotionEvent.ACTION_CANCEL) {
            if (action == android.view.MotionEvent.ACTION_UP) artworkGestureDirection.updateTouch(event.rawY)
            notificationArtworkTouching = false
            notificationArtworkMotion(null)
            return
        }
        if (!tracksNotificationArtwork()) {
            notificationArtworkTouching = false
            artworkGestureDirection.clearTouch()
            return
        }
        if (action == android.view.MotionEvent.ACTION_DOWN) {
            notificationArtworkMotion(NumState.position())
            artworkGestureDirection.beginTouch(event.rawY)
            notificationArtworkTouching = true
        } else if (action == android.view.MotionEvent.ACTION_MOVE) {
            artworkGestureDirection.updateTouch(event.rawY)
        }
    }

    /** Reconcile a wake without replaying the thumbnail-to-cover morph completed in AOD. */
    fun reconcileNotificationArtworkAfterAod() {
        notificationArtworkNavigation.reset()
        requestedArtworkListAt = 0L
        artworkGestureDirection.reset()
        artworkGestureDirection.clearTouch()
        notificationArtworkTouching = false
        previousArtworkScroll = NumState.position()
        artworkMotionUntil = android.os.SystemClock.uptimeMillis() + 200L
        updateNotificationArtwork()
    }

    private fun beginNotificationListArtwork() {
        if (!keepsCoverStack()) return
        requestedArtworkListAt = android.os.SystemClock.uptimeMillis()
        notificationArtworkNavigation.requestList()
        Main.notificationListArtwork(true, stackMembers.size)
    }

    private val notificationArtworkUpdate = object : Runnable {
        override fun run() {
            notificationArtworkQueued = false
            if (!Main.coverModeOn() || !Main.keyguardLocked() || !Main.screenOnCached()) {
                previousArtworkScroll = null
                notificationArtworkTouching = false
                artworkGestureDirection.clearTouch()
                return
            }
            notificationArtworkRunning = true
            notificationArtworkSamples++
            val perf = artworkPerfOn
            val wallStart = if (perf) System.nanoTime() else 0L
            val cpuStart = if (perf) android.os.Debug.threadCpuTimeNanos() else 0L
            try {
                if (stackMembers.size <= 1) {
                    notificationArtworkNavigation.reset()
                    requestedArtworkListAt = 0L
                    Main.notificationListArtwork(false, stackMembers.size)
                    return
                }
                val open = spreading || stackOut
                val position = NumState.position()
                val previous = previousArtworkScroll
                // Accumulate sub-threshold steps instead of losing a slow drag one pixel at a time.
                if (previous == null || NotificationArtworkPolicy.needsMotionGeometry(position, previous)) {
                    previousArtworkScroll = position
                }
                // Native strategy geometry is needed only for a meaningful scroll delta.
                // A downward pull's spring rebound is not an upward finger gesture.
                val towardList = if (artworkGestureDirection.allowsListMotion()
                        && NotificationArtworkPolicy.needsMotionGeometry(position, previous)) {
                    var direction = artworkGestureDirection.forMembers(stackMembers.size)
                    if (direction == 0) {
                        if (perf) artworkPerfGeometry++
                        val listY = NumState.listScroll()
                        val numberY = NumState.scrollTo("NUMBER")
                        artworkGestureDirection.remember(listY, numberY, stackMembers.size)
                        direction = artworkGestureDirection.forMembers(stackMembers.size)
                    }
                    position != null && previous != null
                        && (position.toLong() - previous.toLong()) * direction > 2
                } else false
                val now = android.os.SystemClock.uptimeMillis()
                if (requestedArtworkListAt != 0L && now - requestedArtworkListAt > 1200L) {
                    requestedArtworkListAt = 0L
                    notificationArtworkNavigation.expireRequest()
                }
                // Read state after native strategy queries, which can update native state.
                val state = NumState.state()
                notificationArtworkState = state
                val busy = NumState.busy()
                // A new notification out on its own is the pile, not the list (one row reads as
                // LIST): the cover makes room as for the pile instead of turning thumbnail.
                val list = notificationArtworkNavigation.listOpen(open,
                    if (arrivalOut && state == "LIST") "STACK" else state, busy,
                    towardList && !arrivalOut && (state == "LIST" || NotificationArtworkPolicy.pastHalfway(
                        position, NumState.scrollTo("STACK"), NumState.listScroll())))
                val moving = notificationArtworkTouching || busy || now < artworkMotionUntil
                val settled = !moving && ClockCollapse.phase() != ClockCollapse.Phase.ENTER
                Main.notificationListArtwork(list, stackMembers.size, settled)
                if (NotificationArtworkPolicy.shouldPoll(state == "LIST", moving,
                        requestedArtworkListAt != 0L || Main.notificationArtworkWakePending())
                        && tracksNotificationArtwork()) {
                    queueNotificationArtwork(if (moving) 32L else 128L)
                }
                // A settled pile stops here, retaining its last position for the next gesture.
            } finally {
                if (perf) {
                    val wall = System.nanoTime() - wallStart
                    artworkPerfSamples++
                    artworkPerfWallNs += wall
                    artworkPerfCpuNs += android.os.Debug.threadCpuTimeNanos() - cpuStart
                    artworkPerfMaxNs = maxOf(artworkPerfMaxNs, wall)
                }
                notificationArtworkRunning = false
            }
        }
    }

    private fun updateNotificationArtwork() {
        // Coalesce reentrant native callbacks; a real motion callback advances a pending sample.
        if (notificationArtworkRunning) return
        queueNotificationArtwork(0L)
    }

    private fun queueNotificationArtwork(delay: Long) {
        main.removeCallbacks(notificationArtworkUpdate)
        notificationArtworkQueued = true
        notificationArtworkDue = android.os.SystemClock.uptimeMillis() + delay
        main.postDelayed(notificationArtworkUpdate, delay)
    }

    /** The islands put together from the last run: the focus ones and the stack island. */
    private fun publish() {
        updateNotificationArtwork()
        val stack = stackNote?.takeIf { !stackOut }
        // Spread out, the count stays hidden too: the row folding back comes into its place. So
        // with the stack opened its own way: the pill now grows back in from nothing, and the
        // count line showed through ("2 notifications") until it had (recording 2026-10-24).
        if (nativeStack) NumState.hideCount(collectsOrdinary() && (spreading || active && stackNote != null))
        val next = (focusShown + listOfNotNull(stack)).sortedWith(bigFirst)
        // Unchanged is the same reading (read() hands back the cached note): by key and time, a
        // stopwatch paused or resumed - its `when` the same - never reached the island.
        if (next.size == notes.size && next.indices.all { next[it] === notes[it] }) return
        notes = next
        main.post { listeners.forEach { runCatching { it() } } }
    }

    /**
     * Each island's last reading, released ones included, for [rankOf]. Its time is the note's
     * own ([Note.since]): stamped here at first sight it was wiped by every unlock - the
     * unlocked runs read nothing - and on the next lock screen every island had the same time,
     * a tie compareState gives to whichever is asked about second (2026-09-25). A stopwatch is
     * not reposted every second either: its timerInfo counts by itself, and only start, pause
     * and lap update it. So the unlocked runs leave the readings be.
     */
    private val lastRead = HashMap<String, Note>()

    private fun stamp(all: List<Note>, locked: Boolean) {
        for (note in all) lastRead[note.key] = note
        if (locked) {
            val keys = all.mapTo(HashSet()) { it.key }
            lastRead.keys.retainAll(keys)
        }
    }

    /**
     * The stack island: its newest notification's picture, title and line, with how many there
     * are when more than one. The same object while its notifications are the same readings, so
     * an unchanged run changes nothing (commit).
     */
    private fun aggregate(members: List<Note>): Note? {
        if (members.isEmpty()) {
            stackFrom = emptyList()
            return null
        }
        val cached = stackNote
        if (cached != null && members.size == stackFrom.size && members.indices.all { members[it] === stackFrom[it] }) {
            return cached
        }
        stackFrom = members
        val lead = members.first()
        val n = members.size
        // From more than one app, the newest one's picture alone read as that app's pile (the
        // user, 2026-09-30): the apps' pictures together, newest first, as a folder shows them.
        val apps = members.distinctBy { it.pkg }
        val icon = if (apps.size > 1) AppsIcon(apps.mapNotNull { it.icon }) else lead.icon
        return Note(STACK_KEY, lead.pkg, lead.title, stackText(lead, n),
            icon, focus = false, time = lead.time, intent = lead.intent, group = null,
            summary = false, redacted = lead.redacted, since = members.maxOf { it.since },
            iconFrom = if (apps.size > 1) "apps${apps.size}" else lead.iconFrom,
            count = n)
    }

    private fun hiddenLine(lead: Note) = lead.redacted && android.text.TextUtils.equals(lead.text, hiddenText())

    /** Preserve the redacted wording; localize the fallback without exposing notification content. */
    private fun stackText(lead: Note, n: Int): CharSequence {
        // The count is not in the line any more: "n+" at the pill's right end (Note.count). Read
        // "16 notifications · ..." the line began with a number (the user, 2026-10-22).
        if (!hiddenLine(lead)) return lead.text
        if (SystemUiLanguage.isChinese()) return if (n <= 1) lead.text else "你有多条新消息"
        return if (n <= 1) SystemUiLanguage.text("你有一条新消息", "New notification", "Thông báo mới")
        else SystemUiLanguage.text("你有多条新消息", "New notifications", "Có nhiều thông báo mới")
    }

    /** A notification island's standing, released or not; null for one this lock screen has not got. */
    fun rankOf(key: String): Rank? {
        val note = (if (key == STACK_KEY) stackNote else lastRead[key]) ?: return null
        return Rank(note.property, note.priority, note.since)
    }

    /**
     * The super island's compareState (StateHandler): whether [origin] takes the place [cur]
     * holds - the big island's when [big], the small one's when not. Read from the plugin's own
     * code (2026-09-25): islandProperty first, the big place going to 1 over 2 and the small one
     * to 2 over 1; then the lower islandPriority; then the newer island.
     */
    fun takesPlace(cur: Rank, origin: Rank, big: Boolean): Boolean {
        if (cur.property != origin.property) {
            return if (big) origin.property == 1 && cur.property == 2
            else cur.property == 1 && origin.property == 2
        }
        if (cur.priority != origin.priority) return cur.priority > origin.priority
        return cur.time <= origin.time
    }

    /** The big place's order: the island that would take it from every other first. */
    private val bigFirst = Comparator<Note> { a, b ->
        val ra = rankOf(a.key) ?: return@Comparator 1
        val rb = rankOf(b.key) ?: return@Comparator -1
        when {
            ra.property != rb.property -> if (ra.property == 1) -1 else if (rb.property == 1) 1 else 0
            ra.priority != rb.priority -> ra.priority.compareTo(rb.priority)
            else -> rb.time.compareTo(ra.time)
        }
    }

    /** A notification as an island, or null for one that is not: the media card's own. */
    private fun read(entry: Any, redacted: Boolean): Note? {
        val sbn = Xp.getObjectField(entry, "mSbn") as? StatusBarNotification ?: return null
        val n = sbn.notification ?: return null
        val stamp = (sbn.postTime * 31 + n.`when`) * 2 + if (redacted) 1 else 0
        readCache[sbn.key]?.let { (at, note) -> if (at == stamp) return note }
        return readFresh(sbn, n, redacted, createdAt(entry, sbn), entry)?.also {
            if (readCache.size > 200) readCache.clear()
            // A focus note with only the row's picture, or none, is read again next run: its own
            // pictures, or the row's template, may not have drawn yet (a new or rebuilt row, as
            // after SystemUI restarts). Kept, its app icon stood in until the next update.
            readCache[sbn.key] = (if (it.focus && !it.redacted && weakPicture(it.iconFrom)) Long.MIN_VALUE else stamp) to it
        }
    }

    /**
     * The entry's creation as wall clock. This HyperOS build has no getCreationTime(); the
     * field is looked up by name, creationTime or mCreationTime, and holds elapsedRealtime (read
     * as uptime it was hours in the future, the time the phone slept). Without it the
     * notification's latest post stands in.
     */
    private fun createdAt(entry: Any, sbn: StatusBarNotification): Long {
        val field = creationField ?: if (creationUnreadable) null else findCreationField(entry.javaClass)
        val elapsed = field?.let { runCatching { it.getLong(entry) }.getOrNull() }
        if (elapsed == null || elapsed <= 0L) {
            creationUnreadable = true
            return sbn.postTime
        }
        return System.currentTimeMillis() - (android.os.SystemClock.elapsedRealtime() - elapsed)
    }

    private fun findCreationField(start: Class<*>): java.lang.reflect.Field? {
        var c: Class<*>? = start
        while (c != null && c != Any::class.java) {
            c.declaredFields.firstOrNull {
                it.type == Long::class.javaPrimitiveType &&
                    (it.name == "creationTime" || it.name == "mCreationTime")
            }?.let { it.isAccessible = true; creationField = it; return it }
            c = c.superclass
        }
        creationUnreadable = true
        Xp.log("MCIsland: no creation time on ${start.name}, islands rank by their latest post")
        return null
    }

    private var creationField: java.lang.reflect.Field? = null
    private var creationUnreadable = false

    private fun readFresh(sbn: StatusBarNotification, n: Notification, redacted: Boolean,
                          created: Long, entry: Any): Note? {
        if (n.extras.containsKey(Notification.EXTRA_MEDIA_SESSION)) return null
        // Redacted, the row is built from the public version, or from nothing but the app.
        val shown = if (redacted) n.publicVersion else n
        val extras = shown?.extras
        val title = extras?.getCharSequence(Notification.EXTRA_TITLE_BIG)
            ?: extras?.getCharSequence(Notification.EXTRA_TITLE)
            ?: if (redacted) appLabel(sbn.packageName) else ""
        val text = (if (redacted) null else extras?.let(::lastMessage))
            ?: extras?.getCharSequence(Notification.EXTRA_TEXT)
            ?: (if (redacted) null else extras?.getCharSequence(Notification.EXTRA_BIG_TEXT))
            ?: if (redacted) hiddenText() else ""
        val focus = runCatching { focusCheck?.invoke(null, n) as? Boolean }.getOrNull() == true
        val island = islandParams(n)
        val order = island?.optBoolean("islandOrder", false) ?: false
        // Shown in full, a focus notification's row is its template, not its title and text:
        // the island shows what the row does, so the landing is one and the same.
        val template = if (focus && !redacted) focusTemplate(n) ?: rowTemplate(entry) else null
        var picture = template?.let { focusPicture(n, sbn, entry, it.pics + islandPics(island)) }
        if (focus && !redacted) {
            if (picture?.icon != null && !weakPicture(picture.from)) {
                if (lastPicture.size > 200) lastPicture.clear()
                lastPicture[sbn.key] = picture.icon!! to picture.from
            } else lastPicture[sbn.key]?.let { (d, from) ->
                picture = Picture(d, picture?.anim, picture?.live, "$from/kept")
            }
        }
        val icon = picture?.icon ?: iconOf(sbn, shown ?: n, redacted)
        val iconFrom = picture?.from ?: lastIconFrom
        val round = roundIcon(icon)
        return Note(
            key = sbn.key,
            pkg = sbn.packageName,
            title = template?.title?.takeIf { it.isNotEmpty() || template.timer != null } ?: title,
            text = template?.text ?: text,
            icon = round ?: icon,
            iconFrom = if (round != null) "$iconFrom/round" else iconFrom,
            timer = template?.timer,
            buttons = if (template != null) focusButtons(n, sbn, entry) else emptyList(),
            anim = picture?.anim,
            live = picture?.live,
            focus = focus,
            time = if (n.`when` > 0) n.`when` else sbn.postTime,
            intent = n.contentIntent,
            group = if (sbn.isGroup) sbn.groupKey else null,
            summary = n.flags and Notification.FLAG_GROUP_SUMMARY != 0,
            redacted = redacted,
            property = island?.optInt("islandProperty", 1) ?: 1,
            priority = island?.optInt("islandPriority", 1) ?: 1,
            order = order,
            // A restart of SystemUI makes every entry anew at once, all with one creation time:
            // one posted before it counts from its post.
            since = if (order) maxOf(created, sbn.postTime) else minOf(created, sbn.postTime),
        )
    }

    /**
     * [d] cut to the small island's circle when it is a picture that fills its box - an app's
     * adaptive icon (this build's icon mask is a square: the pickup-code notification's came
     * out a rectangle beside QQ's round one, 2026-09-26), a photo, an avatar; null for one
     * left whole, as the super island leaves it - a glyph (the stopwatch, an arrow), a picture
     * already round, anything the circle would cut into its see-through edges. Filled is read
     * off the picture: the middles of its four edges opaque. A picture not square is cut from
     * its middle.
     */
    private fun roundIcon(d: Drawable?): Drawable? = runCatching {
        if (d == null) return null
        val res = (Main.sAppCtx ?: return null).resources
        val side = (48 * res.displayMetrics.density).toInt()
        val src = android.graphics.Bitmap.createBitmap(side, side, android.graphics.Bitmap.Config.ARGB_8888)
        val w = d.intrinsicWidth
        val h = d.intrinsicHeight
        // Its bounds put back: the drawable may be one SystemUI draws elsewhere too.
        val old = d.copyBounds()
        if (w > 0 && h > 0 && w != h) {
            val k = side.toFloat() / minOf(w, h)
            val dw = (w * k).toInt()
            val dh = (h * k).toInt()
            d.setBounds((side - dw) / 2, (side - dh) / 2, (side + dw) / 2, (side + dh) / 2)
        } else {
            d.setBounds(0, 0, side, side)
        }
        d.draw(android.graphics.Canvas(src))
        d.bounds = old
        val m = side / 2
        val e = (side * 0.04f).toInt().coerceAtLeast(1)
        val filled = listOf(m to e, m to side - 1 - e, e to m, side - 1 - e to m)
            .all { (x, y) -> android.graphics.Color.alpha(src.getPixel(x, y)) >= 200 }
        if (!filled) {
            src.recycle()
            return null
        }
        val out = android.graphics.Bitmap.createBitmap(side, side, android.graphics.Bitmap.Config.ARGB_8888)
        android.graphics.Canvas(out).drawCircle(m.toFloat(), m.toFloat(), m.toFloat(),
            android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                shader = android.graphics.BitmapShader(src, android.graphics.Shader.TileMode.CLAMP,
                    android.graphics.Shader.TileMode.CLAMP)
            })
        src.recycle()
        android.graphics.drawable.BitmapDrawable(res, out)
    }.getOrNull()

    /** [pics]: the pictures its first area names, in the order the plugin would try them. */
    private class Template(val title: CharSequence, val text: CharSequence, val timer: Timer?, val pics: List<Pic>)

    /**
     * A focus template's words as its row draws them. MIUI's protocol puts markup in them -
     * Taobao Shangou's delivery notice carries `<font color='#0FAD50'>预计34分钟送达</font>` - and
     * the plugin runs every one of its text modules through Html.fromHtml (the forty-odd moduleV3
     * holders all call it). Taken raw, the pill showed the tag itself (the user, 2026-09-28).
     *
     * Only the tags that protocol uses are read as markup; anything else is left exactly as it is.
     * A plain notification's own title and text are not put through this: SystemUI never parses
     * those (no class of its calls Html.fromHtml for a notification), so its row shows them raw
     * and the island has to show what the row shows.
     */
    private fun html(s: String): CharSequence =
        if (HTML_TAG.containsMatchIn(s)) android.text.Html.fromHtml(s, android.text.Html.FROM_HTML_MODE_LEGACY)
        else s

    private val HTML_TAG = Regex("</?(font|b|i|u|big|small|a|br)(\\s[^>]*)?>", RegexOption.IGNORE_CASE)

    /**
     * A picture a focus notification names, and how the plugin draws a name of its [kind]:
     * [BUNDLE] one of the notification's own (miui.focus.pics, else FocusIconCache); [LOTTIE]
     * one of the plugin's Lottie files (LottieResUtils), its still (StaticResUtils) when it does
     * not move; [SHADER] the island's shader icon (IslandIconViewHolder.showShaderIcon), a
     * plugin drawable for the names it knows, else one of the notification's own; [VIDEO] and
     * [FLASH] no picture but a view of the plugin's (a [Live]).
     */
    private class Pic(val kind: Int, val name: String, val number: Int = 0, val autoplay: Boolean = false,
                      val loop: Boolean = true) {
        override fun toString() = "${KINDS[kind]}:$name"

        companion object {
            const val BUNDLE = 0
            const val LOTTIE = 1
            const val SHADER = 2
            const val VIDEO = 3
            const val FLASH = 4
            val KINDS = arrayOf("pic", "lottie", "shader", "video", "flash")
        }
    }

    /**
     * A picture that is one of the plugin's own views, running itself once it is in a window:
     * [FLASH] the torch's light (FlashLightView, a RuntimeShader), [VIDEO] a clip by its name
     * (TextureVideoView, VideoResUtils), looped when [loop]. Each place that shows it makes its
     * own (MiniPlayerRuntime.liveArt): a view has one parent.
     */
    class Live(val kind: String, val src: String, val loop: Boolean, val row: WeakReference<View?>) {
        val id get() = "$kind#$src#$loop"

        companion object {
            const val FLASH = "flash"
            const val VIDEO = "video"
        }
    }

    /** What the pill shows for a focus notification, and where it came from (for `op mini`). */
    private class Picture(val icon: Drawable?, val anim: Anim?, val live: Live?, val from: String)

    /**
     * What a focus notification's row shows in its first area, read as the plugin's
     * TemplateFactoryV3.chooseModule picks it: animTextInfo, else coverInfo, iconTextInfo,
     * baseInfo, highlightInfo, chatInfo. Each has a title and content; a timerInfo takes the
     * title's line (the animation text module's chronometer, focus_title gone). Null for a
     * notification with no param_v2. One that draws its own row (miui.focus.rv) is read from
     * miui.focus.param.custom ([customTemplate]).
     */
    private fun focusTemplate(n: Notification): Template? = runCatching {
        val raw = n.extras.getString("miui.focus.param") ?: return customTemplate(n)
        val root = org.json.JSONObject(raw)
        fun str(o: org.json.JSONObject, k: String) = if (o.isNull(k)) "" else o.optString(k, "")
        fun timerOf(t: org.json.JSONObject?): Timer? = t?.let {
            val type = it.optInt("timerType", 0)
            if (type == 0) null else Timer(type,
                it.optLong("timerWhen", System.currentTimeMillis()),
                it.optLong("timerSystemCurrent", System.currentTimeMillis()),
                it.optLong("timerTotal", 0L))
        }
        // The notification's own pictures by these names, dark first as the lock screen draws.
        fun named(o: org.json.JSONObject, vararg keys: String) =
            keys.map { str(o, it) }.filter { it.isNotEmpty() }.map { Pic(Pic.BUNDLE, it) }
        // What it gives the status bar and the AOD: a last resort before the row's picture.
        fun ticker(o: org.json.JSONObject) = named(o, "tickerPicDark", "tickerPic", "aodPic")
        // The flat template, the first protocol's and a param_v2 with no first-area module
        // (a navigation's "直行98米 / 高德导航中"): its title, content and timer at the top, its
        // picture the one it gives the status bar.
        fun flat(o: org.json.JSONObject): Template? {
            val title = html(str(o, "title"))
            val content = html(str(o, "content"))
            val timer = timerOf(o)
            if (title.isEmpty() && content.isEmpty() && timer == null) return null
            val card = o.optJSONObject("picInfo")?.let { named(it, "picDark", "pic") }.orEmpty()
            return Template(title, content, timer, ticker(o) + named(o, "picFunction") + card)
        }
        val v2 = root.optJSONObject("param_v2") ?: return flat(root)
        val area = FOCUS_AREA_A.firstOrNull { v2.optJSONObject(it) != null } ?: return flat(v2) ?: flat(root)
        val info = v2.getJSONObject(area)
        val timer = timerOf(info.optJSONObject("timerInfo"))
        // Each first-area module's own picture, as its view holder (moduleV3) reads it.
        val icon = info.optJSONObject("animIconInfo")
        val pics = when (area) {
            // ModuleAnimationTextViewHolder: a plugin Lottie by src, its still when it has none.
            "animTextInfo" -> icon?.let { listOf(Pic(Pic.LOTTIE, str(it, "src"), it.optInt("number", 0),
                it.optBoolean("autoplay", false))) }.orEmpty()
            "coverInfo" -> named(info, "picCover")
            // ModuleNewImageTextViewHolder.showEffects: type 1 plays a looped video by src, type 2
            // is the torch's light (FlashLightView); else one of its own pictures.
            "iconTextInfo" -> when (icon?.optInt("type", 0)) {
                null -> emptyList()
                1 -> listOf(Pic(Pic.VIDEO, str(icon, "src")))
                2 -> listOf(Pic(Pic.FLASH, "light"))
                else -> named(icon, "srcDark", "src")
            }
            "highlightInfo" -> named(info, "picFunctionDark", "picFunction")
            "chatInfo" -> named(info, "picProfileDark", "picProfile")
            else -> named(info, "picFunction")
        }.filter { it.name.isNotEmpty() }
        // The card's own picture module beside the first area (Template.getPicInfo): a base card
        // with progress bars carries its picture only here. Without it the row's first image was
        // taken instead - the app's small icon until the card had once been opened.
        val card = v2.optJSONObject("picInfo")?.let { named(it, "picDark", "pic") }.orEmpty()
        Template(html(str(info, "title")),
            html(str(info, "content").ifEmpty { str(info, "subContent") }), timer, pics + card + ticker(v2))
    }.getOrNull()

    /**
     * A focus notification that draws its own row (miui.focus.rv, the assistant's train and
     * flight cards): its layout is the app's, but what it gives its super island
     * (miui.focus.param.custom's param_island) is the same card said in a pill's words - the
     * train number, then its state ("检票中", "检票口 A5"). Its texts in the big island's
     * order, left, middle, right, the first the title; else what it gives the AOD (aodTitle).
     * Its picture the island's, then the AOD's. Null with neither, and the row is read.
     */
    private fun customTemplate(n: Notification): Template? = runCatching {
        val root = org.json.JSONObject(n.extras.getString("miui.focus.param.custom") ?: return null)
        fun str(o: org.json.JSONObject?, k: String) = if (o == null || o.isNull(k)) "" else o.optString(k, "")
        val island = root.optJSONObject("param_island")
        val big = island?.optJSONObject("bigIslandArea")
        val lines = ArrayList<String>()
        fun text(t: org.json.JSONObject?) {
            if (t == null) return
            lines += listOf(str(t, "frontTitle"), str(t, "title")).filter { it.isNotEmpty() }.joinToString(" ")
            lines += str(t, "content")
        }
        // IslandTextViewHolder and the digit modules: frontTitle and title on one line, content after.
        text(big?.optJSONObject("imageTextInfoLeft")?.optJSONObject("textInfo"))
        text(big?.optJSONObject("textInfo"))
        text(big?.optJSONObject("progressTextInfo")?.optJSONObject("textInfo"))
        for (k in listOf("sameWidthDigitInfo", "fixedWidthDigitInfo")) big?.optJSONObject(k)?.let {
            lines += str(it, "digit")
            lines += str(it, "content")
        }
        text(big?.optJSONObject("imageTextInfoRight")?.optJSONObject("textInfo"))
        lines.removeAll { it.isBlank() }
        if (lines.isEmpty()) str(root, "aodTitle").takeIf { it.isNotEmpty() }?.let { lines += it }
        if (lines.isEmpty()) return null
        val pics = listOf("tickerPicDark", "tickerPic", "aodPic").map { str(root, it) }
            .filter { it.isNotEmpty() }.map { Pic(Pic.BUNDLE, it) }
        Template(html(lines[0]), html(lines.drop(1).joinToString(" ")), null, islandPics(island) + pics)
    }.getOrNull()

    /**
     * The pictures a focus notification gives its super island (param_island), as
     * IslandIconViewHolder.bind reads a picInfo's type: 1, 4 and 5 one of its own, 2 and 7 a
     * plugin Lottie, 3 a shader icon, 6 a video (setMP4Icon). The big island's left picture first,
     * the one beside its text as the pill's is, then its only picture, the small island's, and
     * its right one.
     */
    private fun islandPics(island: org.json.JSONObject?): List<Pic> {
        if (island == null) return emptyList()
        val big = island.optJSONObject("bigIslandArea")
        return listOfNotNull(
            big?.optJSONObject("imageTextInfoLeft")?.optJSONObject("picInfo"),
            big?.optJSONObject("picInfo"),
            island.optJSONObject("smallIslandArea")?.optJSONObject("picInfo"),
            big?.optJSONObject("imageTextInfoRight")?.optJSONObject("picInfo"),
        ).mapNotNull { p ->
            val name = if (p.isNull("pic")) "" else p.optString("pic", "")
            if (name.isEmpty()) return@mapNotNull null
            when (p.optInt("type", 0)) {
                1, 4, 5 -> Pic(Pic.BUNDLE, name)
                // Played unless it says autoplay false (IslandIconViewHolder.playAnimation).
                2, 7 -> Pic(Pic.LOTTIE, name, p.optInt("number", -1), p.optBoolean("autoplay", true))
                3 -> Pic(Pic.SHADER, name)
                6 -> Pic(Pic.VIDEO, name, loop = p.optBoolean("loop", false))
                else -> null
            }
        }
    }

    /**
     * The picture for the pill: the first of [pics] that draws, and on the way the first that
     * lives - a plugin view, else a Lottie - which is shown in its place, the still kept for
     * whatever needs a picture (a flight's copy, the thumbnail). Past them, the picture the row
     * draws. Null with none, and the app's icon stands in.
     */
    private fun focusPicture(n: Notification, sbn: StatusBarNotification, entry: Any, pics: List<Pic>): Picture? {
        val row = runCatching { Xp.getObjectField(entry, "row") as? View }.getOrNull()
        val plugin = pluginOf(row)
        var anim: Anim? = null
        var live: Live? = null
        val from = ArrayList<String>()
        for (p in pics) {
            when (p.kind) {
                Pic.VIDEO -> if (live == null && anim == null && p.name.isNotEmpty()) {
                    live = Live(Live.VIDEO, p.name, p.loop, WeakReference(row))
                    from += p.toString()
                }
                Pic.FLASH -> if (live == null && anim == null) {
                    live = Live(Live.FLASH, p.name, true, WeakReference(row))
                    from += p.toString()
                }
                Pic.LOTTIE -> if (live == null && anim == null && row != null && plugin != null &&
                    runCatching { plugin.call(LOTTIE_RES, "getLottieRes", p.name, p.number) as Int }.getOrDefault(-1) > 0) {
                    anim = Anim(p.name, p.number, p.autoplay, WeakReference(row))
                    from += p.toString()
                }
            }
            val still = runCatching { still(p, n, sbn, plugin) }.getOrNull() ?: continue
            if (from.lastOrNull() != p.toString()) from += p.toString()
            return Picture(still, anim, live, from.joinToString("+"))
        }
        runCatching { rowIcon(entry) }.getOrNull()?.let { return Picture(it, anim, live, (from + "row").joinToString("+")) }
        return if (anim != null || live != null) Picture(null, anim, live, from.joinToString("+")) else null
    }

    /** [p] as a still, or null when it does not draw here. */
    private fun still(p: Pic, n: Notification, sbn: StatusBarNotification, plugin: Plugin?): Drawable? = when (p.kind) {
        Pic.LOTTIE -> plugin?.let { pl ->
            (pl.call(STATIC_RES, "getStaticRes", p.name) as Int).takeIf { it > 0 }?.let { pl.ctx.getDrawable(it) }
        }
        Pic.VIDEO, Pic.FLASH -> null
        Pic.SHADER -> SHADER_PICTURES[p.name]?.let { plugin?.drawable(it) } ?: ownPicture(n, sbn, p.name, plugin)
        else -> ownPicture(n, sbn, p.name, plugin)
    }

    /**
     * One of the notification's own pictures by name: in its miui.focus.pics, else where the
     * plugin keeps those an update left out (ModuleViewHolder.getIcon, FocusIconCache).
     */
    private fun ownPicture(n: Notification, sbn: StatusBarNotification, name: String, plugin: Plugin?): Drawable? {
        val ctx: Context = Main.sAppCtx ?: return null
        @Suppress("DEPRECATION")
        val icon = n.extras.getBundle("miui.focus.pics")?.get(name) as? android.graphics.drawable.Icon
            ?: plugin?.let { runCatching { it.call(ICON_CACHE, "get", sbn.key, name) }.getOrNull() }
                as? android.graphics.drawable.Icon
            ?: return null
        return runCatching { icon.loadDrawable(ctx) }.getOrNull()
    }

    /** The shader icons' pictures, by the name the island gives them (showShaderIcon). */
    private val SHADER_PICTURES = mapOf("flash_light_icon" to "flash_light_icon", "call" to "call_icon")
    private const val LOTTIE_RES = "miui.systemui.util.LottieResUtils"
    private const val STATIC_RES = "miui.systemui.util.StaticResUtils"
    private const val ICON_CACHE = "miui.systemui.notification.focus.FocusIconCache"

    /** The plugin's context (its resources) and classes. */
    class Plugin(val ctx: Context, val loader: ClassLoader) {
        /** One of its Kotlin objects' methods, found by name and argument count. */
        fun call(cls: String, method: String, vararg args: Any?): Any? {
            val c = loader.loadClass(cls)
            val instance = runCatching { c.getField("INSTANCE").get(null) }.getOrNull()
            return c.methods.first { it.name == method && it.parameterTypes.size == args.size }.invoke(instance, *args)
        }

        fun drawable(name: String): Drawable? {
            val id = ctx.resources.getIdentifier(name, "drawable", PLUGIN)
            return if (id == 0) null else runCatching { ctx.getDrawable(id) }.getOrNull()
        }
    }

    private const val PLUGIN = "miui.systemui.plugin"

    /**
     * The plugin as [row] has it - a view of the plugin's in it, whose context and classes are
     * the running plugin's, its FocusIconCache the one it fills - else the plugin's package.
     */
    fun pluginOf(row: View?): Plugin? {
        // Not SystemUI's, not the framework's, not ours: the plugin's.
        val others = setOf(row?.javaClass?.classLoader, View::class.java.classLoader, LockIslands::class.java.classLoader)
        if (row != null) {
            val queue = ArrayDeque<View>()
            queue.add(row)
            while (queue.isNotEmpty()) {
                val v = queue.removeFirst()
                val loader = v.javaClass.classLoader
                if (loader != null && others.none { it === loader }) {
                    return Plugin(v.context, loader)
                }
                if (v is android.view.ViewGroup) for (i in 0 until v.childCount) queue.add(v.getChildAt(i))
            }
        }
        return pluginPackage?.let { Plugin(it, it.classLoader) }
    }

    private val pluginPackage: Context? by lazy {
        runCatching {
            Main.sAppCtx!!.createPackageContext(PLUGIN, Context.CONTEXT_INCLUDE_CODE or Context.CONTEXT_IGNORE_SECURITY)
        }.getOrNull()
    }

    private fun focusButtons(n: Notification, sbn: StatusBarNotification, entry: Any): List<Button> = runCatching {
        val root = org.json.JSONObject(n.extras.getString("miui.focus.param") ?: return emptyList())
        val list = root.optJSONObject("param_v2")?.optJSONArray("actions") ?: root.optJSONArray("actions")
        val bundle = n.extras.getBundle("miui.focus.actions")
        val pics = n.extras.getBundle("miui.focus.pics")
        val row = WeakReference(runCatching { Xp.getObjectField(entry, "row") as? View }.getOrNull())
        fun str(o: org.json.JSONObject, k: String) = if (o.isNull(k)) "" else o.optString(k, "")
        fun color(o: org.json.JSONObject, vararg keys: String): Int? =
            keys.map { str(o, it) }.firstOrNull { it.isNotEmpty() }
                ?.let { runCatching { android.graphics.Color.parseColor(it) }.getOrNull() }
        @Suppress("DEPRECATION")
        fun picture(name: String?) = name?.let { pics?.get(it) as? android.graphics.drawable.Icon }
        val out = ArrayList<Button>()
        // textButton is a second array the row draws as words only; the icon an app hangs on
        // such an action is for the plain notification (OppoPods: a red ic_delete on 断开连接).
        val texts = root.optJSONObject("param_v2")?.optJSONArray("textButton")
        if (list != null || texts != null) {
            val plain = list?.length() ?: 0
            for (i in 0 until plain + (texts?.length() ?: 0)) {
                val slot = if (i < plain) 0 else i - plain + 1
                val o = (if (slot == 0) list?.optJSONObject(i) else texts?.optJSONObject(slot - 1)) ?: continue
                val key = str(o, "action")
                @Suppress("DEPRECATION")
                val action = if (key.isEmpty()) null else bundle?.get(key) as? Notification.Action
                val uri = str(o, "actionIntent").ifEmpty { null }
                if (action == null && uri == null) continue
                val name = if (slot > 0) null else str(o, "actionIconDark").ifEmpty { str(o, "actionIcon") }
                    .ifEmpty { action?.extras?.getString("icon_name").orEmpty() }.ifEmpty { key }.ifEmpty { null }
                val ring = o.optJSONObject("progressInfo")?.let { pi ->
                    Progress(pi.optInt("progress", 0), pi.optBoolean("isAutoProgress", false),
                        pi.optBoolean("isCCW", false), color(pi, "colorProgressDark", "colorProgress"),
                        color(pi, "colorProgressEndDark", "colorProgressEnd"))
                }
                out += Button(i, name, str(o, "actionTitle").ifEmpty { null } ?: action?.title, action, uri,
                    o.optInt("actionIntentType", 1), color(o, "actionBgColorDark", "actionBgColor"),
                    color(o, "actionBgPressColorDark", "actionBgPressColor"), picture(name), row, sbn.postTime,
                    if (slot > 0) 2 else o.optInt("type", 0),
                    color(o, "actionTitleColorDark", "actionTitleColor"), ring, slot)
            }
        } else if (bundle != null) {
            // Protocol 1 names no buttons: its actions are the bundle's, in their keys' order.
            for (key in bundle.keySet().sorted()) {
                @Suppress("DEPRECATION")
                val action = bundle.get(key) as? Notification.Action ?: continue
                val name = action.extras?.getString("icon_name") ?: key
                out += Button(out.size, name, action.title, action, null, 1, null, null, picture(name), row, sbn.postTime)
            }
        }
        out
    }.getOrDefault(emptyList())

    private val FOCUS_AREA_A = listOf("animTextInfo", "coverInfo", "iconTextInfo", "baseInfo",
        "highlightInfo", "chatInfo")

    /**
     * The row's focus template picture view: a Lottie view or a still. Found by its name, not by
     * an id looked up in SystemUI - the ids are the plugin's own, and SystemUI has none of them.
     */
    fun focusIconView(row: View): android.widget.ImageView? {
        val queue = ArrayDeque<View>()
        queue.add(row)
        while (queue.isNotEmpty()) {
            val v = queue.removeFirst()
            if (v is android.widget.ImageView && v.id != View.NO_ID && v.visibility == View.VISIBLE) {
                val name = runCatching { v.resources.getResourceEntryName(v.id) }.getOrNull()
                if (name in FOCUS_ICON_NAMES) return v
            }
            if (v is android.view.ViewGroup) for (i in 0 until v.childCount) queue.add(v.getChildAt(i))
        }
        return null
    }

    /** The picture the row's focus template shows now, drawn once into a bitmap of its own. */
    private fun rowIcon(entry: Any): Drawable? {
        val row = Xp.getObjectField(entry, "row") as? View ?: return null
        val view = focusIconView(row) ?: anyRowPicture(row) ?: return null
        val d = view.drawable ?: return null
        val side = maxOf(view.width, d.intrinsicWidth, 1).coerceAtMost(512)
        val bitmap = android.graphics.Bitmap.createBitmap(side, side, android.graphics.Bitmap.Config.ARGB_8888)
        val old = android.graphics.Rect(d.bounds)
        d.setBounds(0, 0, side, side)
        d.draw(android.graphics.Canvas(bitmap))
        d.bounds = old
        return android.graphics.drawable.BitmapDrawable(row.resources, bitmap)
    }

    private val FOCUS_ICON_NAMES = listOf("focus_animation", "focus_animation_static", "focus_icon",
        "focus_large_icon", "focus_small_icon")

    /**
     * Whatever the row's focus template shows when its parameters say nothing this reads: an
     * app's own layout, a protocol not known here. Its first two lines, buttons left out.
     */
    private fun rowTemplate(entry: Any): Template? = runCatching {
        val row = Xp.getObjectField(entry, "row") as? View ?: return null
        val lines = ArrayList<String>()
        val queue = ArrayDeque<View>()
        queue.add(row)
        while (queue.isNotEmpty() && lines.size < 2) {
            val v = queue.removeFirst()
            if (v.visibility != View.VISIBLE) continue
            val name = runCatching { if (v.id != View.NO_ID) v.resources.getResourceEntryName(v.id) else "" }.getOrDefault("")
            if (name.startsWith("focus_button") || name == "veto") continue
            if (v is android.widget.TextView && v !is android.widget.Button) {
                v.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let { lines += it }
            }
            if (v is android.view.ViewGroup) for (i in 0 until v.childCount) queue.add(v.getChildAt(i))
        }
        if (lines.isEmpty()) null else Template(lines[0], lines.getOrElse(1) { "" }, null, emptyList())
    }.getOrNull()

    /** Past the named ones, any picture the template shows: not a button's, not its backdrop. */
    private fun anyRowPicture(row: View): android.widget.ImageView? {
        val queue = ArrayDeque<View>()
        queue.add(row)
        while (queue.isNotEmpty()) {
            val v = queue.removeFirst()
            if (v.visibility != View.VISIBLE) continue
            val name = runCatching { if (v.id != View.NO_ID) v.resources.getResourceEntryName(v.id) else "" }.getOrDefault("")
            if (name.startsWith("focus_button") || name.endsWith("bg_image") || name == "veto") continue
            if (v is android.widget.ImageView && v.drawable != null && v.width > 0) return v
            if (v is android.view.ViewGroup) for (i in 0 until v.childCount) queue.add(v.getChildAt(i))
        }
        return null
    }

    /**
     * The focus notification's param_island, where the plugin looks for it (FocusNotifUtils):
     * in miui.focus.param's param_v2 (a stopwatch's), at its top level, or in
     * miui.focus.param.custom. Null for a notification with none, which ranks as 1 and 1.
     */
    private fun islandParams(n: Notification): org.json.JSONObject? = runCatching {
        n.extras.getString("miui.focus.param")?.let { raw ->
            val root = org.json.JSONObject(raw)
            root.optJSONObject("param_v2")?.optJSONObject("param_island")?.let { return@runCatching it }
            root.optJSONObject("param_island")?.let { return@runCatching it }
        }
        n.extras.getString("miui.focus.param.custom")?.let {
            org.json.JSONObject(it).optJSONObject("param_island")
        }
    }.getOrNull()

    /** A messaging notification's newest line, which its plain text often is not. */
    private fun lastMessage(extras: android.os.Bundle): CharSequence? {
        val messages = extras.getParcelableArray(Notification.EXTRA_MESSAGES) ?: return null
        val last = messages.lastOrNull() as? android.os.Bundle ?: return null
        return last.getCharSequence("text")
    }

    /**
     * The notification's own picture if it has one, else its app's icon. Redacted, only the
     * public version's own picture counts: the private one is a contact's face.
     */
    private fun iconOf(sbn: StatusBarNotification, n: Notification, redacted: Boolean): Drawable? {
        val ctx: Context = Main.sAppCtx ?: return null
        n.getLargeIcon()?.takeIf { !redacted || n !== sbn.notification }?.let { icon ->
            runCatching { icon.loadDrawable(ctx) }.getOrNull()?.let { lastIconFrom = "large"; return it }
        }
        // HyperIsland posts from SystemUI's own process, so the row's app icon is SystemUI's (a
        // grey grid on HyperOS). The app it posts for is named in its extras.
        sourcePackage(sbn)?.let { pkg ->
            runCatching { ctx.packageManager.getApplicationIcon(pkg) }.getOrNull()
                ?.let { lastIconFrom = "source"; return it }
        }
        rowAppIcon(sbn, ctx)?.let { lastIconFrom = "row-app"; return it }
        lastIconFrom = "app"
        return runCatching { ctx.packageManager.getApplicationIcon(sbn.packageName) }.getOrNull()
    }

    /** A picture that is only the row's, or its app's icon: not one the notification named. */
    private fun weakPicture(from: String?): Boolean = from?.removeSuffix("/round").let {
        it == null || it == "app" || it == "row-app" || it == "source" || it == "row" || it.endsWith("+row")
    }

    /** The app a SystemUI-posted proxy (HyperIsland's dispatcher) stands for, else null. */
    private fun sourcePackage(sbn: StatusBarNotification): String? =
        sbn.notification.extras.getString("hyperisland_source_pkg")
            ?.takeIf { it.isNotEmpty() && it != sbn.packageName }

    /** Where the last [iconOf] found its picture, for `op mini`. */
    private var lastIconFrom = "app"

    /**
     * The app icon the notification's own row shows, by SystemUI's own hand
     * (NotifImageUtil.applyAppIconAllowCustom, what every Miui row wrapper binds its app_icon
     * with), drawn into a view of ours: a system sender's own picture (miui.appIcon, for the
     * senders on SystemUI's config_canCustomNotificationAppIcon - the hotspot's, where "android"
     * as an app is a blank robot), the entry's app icon, a dual app's badge, the small icon last.
     */
    private fun rowAppIcon(sbn: StatusBarNotification, ctx: Context): Drawable? = runCatching {
        val util = appIconUtil ?: sbn.javaClass.classLoader!!.loadClass(NOTIF_IMAGE_UTIL)
            .methods.first { it.name == "applyAppIconAllowCustom" && it.parameterTypes.size == 4 }
            .also { appIconUtil = it }
        val view = android.widget.ImageView(ctx)
        util.invoke(null, ctx, sbn, view, true)
        view.drawable
    }.onFailure {
        if (!appIconUnreadable) {
            appIconUnreadable = true
            Xp.log("MCIsland: row app icon unreadable: $it")
        }
    }.getOrNull()

    private var appIconUtil: java.lang.reflect.Method? = null
    private var appIconUnreadable = false
    private const val NOTIF_IMAGE_UTIL = "com.android.systemui.statusbar.notification.utils.NotifImageUtil"

    private fun appLabel(pkg: String): CharSequence = runCatching {
        val pm = Main.sAppCtx!!.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0))
    }.getOrDefault(pkg)

    /**
     * The line a redacted row shows for its content: SystemUI's own notification_hidden_text
     * ("你有一条新消息"), not the framework's of the same name ("新通知") - taking the framework's,
     * the island said one thing and the row it opened into another (filmed 2026-09-25).
     *
     * It is also how the stack island knows its content is hidden (stackText): a redacted
     * notification whose public version has nothing to say reads exactly this.
     */
    private fun hiddenText(): CharSequence {
        val ctx = Main.sAppCtx
        for ((res, pkg) in listOfNotNull(ctx?.let { it.resources to it.packageName },
            android.content.res.Resources.getSystem() to "android")) {
            val id = res.getIdentifier("notification_hidden_text", "string", pkg)
            if (id != 0) runCatching { return res.getText(id) }
        }
        return ""
    }
}
