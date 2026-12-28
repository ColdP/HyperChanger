// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 Lewewe (HyperMusicCover-Enhanced, https://github.com/Lewewe/HyperMusicCover-Enhanced)
// Modifications Copyright (C) 2026 puhboo
package com.os4.musiccover

import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.ColorFilter
import android.graphics.BlendMode
import android.graphics.BlendModeColorFilter
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.Icon
import android.graphics.drawable.TransitionDrawable
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.MotionEvent
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.animation.LinearInterpolator
import android.widget.ImageView
import android.widget.SeekBar
import android.widget.TextView
import java.lang.ref.WeakReference
import java.util.WeakHashMap
import java.util.concurrent.Executors

/** Appearance only: no notification folding, clock geometry or lyric hooks are replaced. */
object MediaCardRuntime {
    private const val NOTIFICATION = "com.android.systemui.statusbar.notification.mediacontrol.MiuiMediaViewControllerImpl"
    private const val ISLAND = "com.android.systemui.statusbar.notification.mediaisland.MiuiIslandMediaViewBinderImpl"
    /** The MIX Flip outer screen's lock screen card: its own holder, not the inner card's controller. */
    private const val FLIP = "com.android.notification.tinypanel.FlipMediaRowHolder"
    private val main = Handler(Looper.getMainLooper())
    private val worker by lazy { Executors.newSingleThreadExecutor { r ->
        Thread(r, "MCMediaStyle").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }
    } }
    private var values = MediaCardConfig.parse(null)
    private var revision = 0L
    private val states = WeakHashMap<Any, MutableList<CardState>>()
    private val layouts = java.util.Collections.newSetFromMap(WeakHashMap<Any, Boolean>())
    private val islandLayouts = java.util.Collections.newSetFromMap(WeakHashMap<Any, Boolean>())
    private val islandArtSize = WeakHashMap<View, Pair<Int, Int>>()
    private val islandOwnSets = WeakHashMap<View, Any>()
    /** The outer card's progress bars, one per row holder. */
    private val progress = WeakHashMap<Any, FlipProgress>()
    /** The outer card's tap-to-enlarge artwork, one per row holder. */
    private val covers = WeakHashMap<Any, FlipCover>()
    private val islandShader = WeakHashMap<Any, Array<Any?>>()
    private val glassBackgrounds = java.util.Collections.newSetFromMap(WeakHashMap<View, Boolean>())
    private var applying = false
    private var hasOverrides = false
    private const val ISLAND_WINDOW = "miui.systemui.dynamicisland.window.DynamicIslandWindowView"
    private val islandWindowHooks = WeakHashMap<Class<*>, Boolean>()
    private val islandWindowMotion = WeakHashMap<View, IslandMediaLightTouch>()
    private var foldingCards: List<CardState> = emptyList()
    private var sleeping = false
    private var renderer: MediaCardBackgroundRenderer? = null
    private var flowApi: NativeMusicBgApi? = null
    private data class Material(val effect: Any?, val method: java.lang.reflect.Method, val context: Context)
    private val materials = WeakHashMap<Any, Material>()
    /** The outer list moved down under a lone media card (mediaLow): its top then, and by how much. */
    private val lowered = WeakHashMap<View, Pair<Int, Int>>()
    private var refreshedMaterialTheme = 0
    private val materialInFlight = ThreadLocal.withInitial {
        java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Any, Boolean>())
    }
    private val oval = object : ViewOutlineProvider() {
        override fun getOutline(view: View, outline: Outline) { outline.setOval(0, 0, view.width, view.height) }
    }

    @JvmStatic fun circularNotificationArtwork(): Boolean = setting("notification", "cover") in 1..2

    @JvmStatic fun configJson(): String = MediaCardConfig.encode(values)
    @JvmStatic fun configure(json: String?) {
        values = MediaCardConfig.parse(json)
        IslandAudioVisualizer.configure(on("island", "visualizer"), on("island", "hideWaveDevice"))
        MediaOutputVisualizer.configure(outputWavesOn())
        AudioWaveSync.configure(on("island", "btSync"), setting("island", "btOffset"))
        IslandRoundCover.configure(on("island", "roundCover"))
        applyWaveStyle()
        IslandIphoneGestures.styleChanged()
        revision++
        hasOverrides = overrides()
        refresh()
    }

    @JvmStatic fun set(key: String?, value: Int) {
        if (key == null || key !in values) return
        values = values + (key to MediaCardConfig.limitKey(key, value))
        if (waveKey(key)) {
            applyWaveStyle()
            IslandAudioVisualizer.configure(on("island", "visualizer"), on("island", "hideWaveDevice"))
            MediaOutputVisualizer.configure(outputWavesOn())
            AudioWaveSync.configure(on("island", "btSync"), setting("island", "btOffset"))
            IslandRoundCover.configure(on("island", "roundCover"))
            main.post { states.values.strongCopy().flatten().forEach { safely("output wave") { it.applyElements() } } }
            return
        }
        if (key == "notification.style") IslandIphoneGestures.styleChanged()
        revision++
        hasOverrides = overrides()
        refresh()
    }

    private fun overrides(): Boolean = IslandIphoneGestures.topEnabled() ||
        values.any { (key, value) -> !waveKey(key) && value != MediaCardConfig.defaults[key.substringAfter('.')] }

    /** The expanded island at the camera is always black, so its switch changes the theme too. */
    @JvmStatic fun islandThemeForced() {
        revision++
        hasOverrides = overrides()
        refresh()
    }

    // The ColorOS card has its own background, so of the HyperOS ones only the motion applies while it is on.
    private fun setting(scope: String, name: String): Int =
        if (name in MediaCardConfig.hyperOsBackground && colorOs()) MediaCardConfig.defaults.getValue(name)
        else values.getValue("$scope.$name")
    @JvmStatic fun colorOs(): Boolean = values.getValue("notification.style") == MediaCardConfig.STYLE_COLOROS

    /** The forced theme as the notification's numbers have it: 0 native, 1 light, 2 dark. */
    private fun forcedTheme(scope: String): Int =
        if (scope == "island" && IslandIphoneGestures.topEnabled()) MediaCardConfig.ISLAND_THEME_OLED
        else setting(scope, "theme")

    /** The visualizer's own settings: none of them is a card appearance override. */
    private fun waveKey(key: String): Boolean = key.endsWith(".visualizer") || key.endsWith("outputWave") ||
        key.endsWith("lockOutputWave") || key.endsWith("hideWaveDevice") || key.endsWith(".btSync") ||
        key.endsWith(".btOffset") || key.endsWith(".waveColor") || key.endsWith(".waveCustom") || key.endsWith(".roundCover")

    private fun applyWaveStyle() {
        AudioWaveDrawable.style(setting("island", "waveColor"), setting("island", "waveCustom"))
        main.post { IslandAudioVisualizer.redraw(); MediaOutputVisualizer.redraw() }
    }
    /** Audio visualization as a whole, the switch every live wave hangs off. */
    @JvmStatic fun visualizerOn(): Boolean = on("island", "visualizer")

    private fun outputWavesOn(): Boolean = on("island", "visualizer") &&
        (on("notification", "outputWave") || on("notification", "lockOutputWave") || on("island", "outputWave"))

    private fun outputWaveSelected(scope: String): Boolean = on("island", "visualizer") &&
        values.getValue(MediaCardConfig.outputWaveKey(scope, Main.keyguardLocked())) != 0

    // The ColorOS card draws its own corner source icon, so the native badges always hide; the saved hideSource
    // choice comes back with the HyperOS style.
    private fun on(scope: String, name: String) =
        if (name == "hideSource" && colorOs()) true else setting(scope, name) != 0

    @JvmStatic fun install(loader: ClassLoader) {
        // PlayerIslandConstraintLayout also calls start directly on visibility changes.
        safely("island background start") {
            val musicBg = Xp.findClass("com.mi.widget.view.MusicBgView", loader)
            Xp.hookAll(musicBg, "start") { chain ->
                val view = chain.thisObject as? View
                if (view != null && Looper.myLooper() == Looper.getMainLooper() &&
                    glassBackgrounds.contains(view) && colorOs()) null else chain.proceed()
            }
        }
        for ((name, scope) in listOf(NOTIFICATION to "notification", ISLAND to "island")) {
            val clazz = runCatching { Xp.findClass(name, loader) }.getOrNull() ?: continue
            // onFullAodStateChanged puts mediaBg back to the native height on wake; re-apply in the same call,
            // or the stack lays the ColorOS card out at that height for a frame and it jumps (2026-12-10).
            for (method in listOf("attach", "bindMediaData", "setAlbumImage", "setMusicBgShader", "updateForegroundColors", "setSeamless", "onFullAodStateChanged")) {
                if (clazz.declaredMethods.none { it.name == method }) continue
                Xp.hookAll(clazz, method) { chain ->
                    val owner = chain.thisObject
                    if (scope == "island" && method == "setMusicBgShader" && colorOs() && owner != null) {
                        islandShader[owner] = chain.args.toTypedArray()
                        return@hookAll null
                    }
                    val result = chain.proceed()
                    if (!applying) {
                        if (owner != null) safely("$scope.$method") {
                            bind(owner, scope, if (method == "bindMediaData") chain.args.firstOrNull() else null)
                            if (method in listOf("bindMediaData", "setAlbumImage", "setSeamless", "updateForegroundColors")) MediaOutputVisualizer.onMediaChanged()
                        }
                    }
                    result
                }
            }
            // Song text changes in setInfoText (from bindMediaData and the metadata callback).
            if (scope == "notification") Xp.hookAll(clazz, "setInfoText") { chain ->
                val switch = if (colorOs() && !applying)
                    chain.thisObject?.let { owner -> states[owner]?.mapNotNull { runCatching { it.decor.snapshot() }.getOrNull() } } else null
                val result = chain.proceed()
                switch?.forEach { safely("text switch") { it.play() } }
                result
            }
            // Entering and leaving the AOD: animate the ColorOS seek row and card instead of popping them.
            if (scope == "notification") Xp.hookAll(clazz, "onFullAodStateChanged") { chain ->
                val owner = chain.thisObject
                val entering = chain.args.firstOrNull() == true
                if (!entering) states[owner]?.forEach { it.decor.cancelSleep() }
                val holder = owner?.let { o -> runCatching { Xp.getObjectField(o, "holder") }.getOrNull() }
                val seek = holder?.let { runCatching { Xp.getObjectField(it, "seekBar") as? View }.getOrNull() }
                // The card as laid out (the AOD one can differ from the fullAod dimen), so the motion starts where it was.
                val fromHeight = holder?.let { runCatching { (Xp.getObjectField(it, "mediaBg") as? View)?.height }.getOrNull() } ?: 0
                val wasHidden = seek != null && seek.visibility != View.VISIBLE
                val result = chain.proceed()
                if (seek != null && fromHeight > 0 && colorOs() && !applying) {
                    if (entering && !wasHidden) safely("aod sleep") { states[owner]?.forEach { it.decor.sleep(fromHeight) } }
                    if (!entering && wasHidden) safely("aod wake") { states[owner]?.forEach { it.decor.wake(fromHeight) } }
                }
                result
            }
            Xp.hookAll(clazz, "detach") { chain ->
                chain.thisObject?.let { owner ->
                    islandShader.remove(owner)
                    states.remove(owner)?.forEach { it.restore() }
                }
                chain.proceed()
            }
        }
        val layout = runCatching { Xp.findClass("com.android.systemui.statusbar.notification.mediacontrol.MiuiMediaNotificationControllerImpl", loader) }.getOrNull()
        if (layout != null) for (name in listOf("loadLayout", "loadLayout\$1", "updateLayout\$1", "updateLayout\$6")) {
            if (layout.declaredMethods.none { it.name == name && it.parameterCount == 0 }) continue
            Xp.hookAll(layout, name) { chain ->
                if (!applying) chain.thisObject?.let { owner ->
                    layouts.add(owner)
                    safely("layout") { configureLayout(owner) }
                }
                val result = chain.proceed()
                if (!applying) chain.thisObject?.let { owner -> safely("layout") { configureLayout(owner) } }
                result
            }
        }
        // The island loads its constraints once per inflation; give it the same ColorOS layout as the shade card.
        runCatching { Xp.hookAll(Xp.findClass("com.android.systemui.statusbar.notification.mediaisland.MiuiIslandMediaControllerImpl", loader), "resetPlayerHolder") { chain ->
            val result = chain.proceed()
            chain.thisObject?.let { owner -> islandLayouts.add(owner); safely("island layout") { configureIslandLayout(owner) } }
            result
        } }.onFailure { Xp.w("Island layout hook failed: $it") }
        // Theme the native material by its resource-resolution context, including Soft Glass.
        for (name in listOf("MediaViewNormalEffect", "MediaViewBlurEffect", "MediaViewBlurOnKeyguardEffect",
            "MediaViewGlassEffect", "MediaViewGlassOnKeyguardEffect", "MediaViewGlassOnKeyguardLightWallPaperEffect", "MediaViewGlassFullAodEffect")) {
            val clazz = runCatching { Xp.findClass("com.android.systemui.statusbar.notification.style.vieweffect.$name", loader) }.getOrNull() ?: continue
            for (method in clazz.declaredMethods.filter {
                it.name == "apply" && it.parameterTypes.contentEquals(arrayOf(Any::class.java, Context::class.java))
            }) runCatching {
                method.isAccessible = true
                Xp.api().deoptimize(method)
                Xp.api().hook(method).intercept { chain ->
                    val target = chain.args.firstOrNull()
                    val context = chain.args.getOrNull(1) as? Context
                    val inFlight = requireNotNull(materialInFlight.get())
                    if (target == null || context == null || !inFlight.add(target)) chain.proceed()
                    else try {
                        materials[target] = Material(chain.thisObject, method, context)
                        val theme = setting("notification", "theme")
                        if (theme == 0) chain.proceed()
                        else chain.proceed(arrayOf(target, themed(context, theme)))
                    } finally { inFlight.remove(target) }
                }
            }.onFailure { Xp.w("Media material hook failed: $name: $it") }
        }

        // On wake NotifiFullAodController animates the header to qs_media_session_height_expanded, and the stack
        // places the card for that height until the animation ends, then slides it down: aim it at the ColorOS height.
        runCatching { Xp.hookAll(Xp.findClass("com.android.systemui.statusbar.notification.mediacontrol.MiuiMediaHeaderView", loader), "setAnimateHeight") { chain ->
            val height = chain.args.firstOrNull() as? Int
            val res = (chain.thisObject as? View)?.resources
            val id = res?.getIdentifier("qs_media_session_height_expanded", "dimen", "com.android.systemui") ?: 0
            if (height != null && height > 0 && id != 0 && colorOs() && height == res!!.getDimensionPixelSize(id))
                chain.proceed(arrayOf(Math.round(ColorOsMediaCard.HEIGHT_DP * res.displayMetrics.density)))
            else {
                // Going to the AOD: HyperOS hides the seek row only once its fade is over, which its layout hides
                // under the shrinking card but ours (seek row above the buttons) shows, then snaps. Hide it now.
                val aodId = res?.getIdentifier("qs_media_session_height_expanded_fullAod", "dimen", "com.android.systemui") ?: 0
                if (height != null && height > 0 && aodId != 0 && colorOs() && height == res!!.getDimensionPixelSize(aodId))
                    states.filter { (_, cards) -> cards.any { it.scope == "notification" } }.keys.toList().forEach { owner ->
                        safely("aod layout") { Xp.callMethod(owner, "onFullAodStateChanged", true) }
                    }
                chain.proceed()
            }
        } }.onFailure { Xp.w("Media header height hook failed: $it") }

        // A screen transition may happen without any media-data callback.
        for ((clazz, method) in listOf("com.android.systemui.keyguard.WakefulnessLifecycle" to "dispatchStartedGoingToSleep",
            "com.android.systemui.keyguard.WakefulnessLifecycle" to "dispatchFinishedWakingUp")) {
            runCatching { Xp.hookAll(Xp.findClass(clazz, loader), method) { chain ->
                val result = chain.proceed()
                sleeping = method == "dispatchStartedGoingToSleep"
                main.post { refreshMotion() }
                result
            } }
        }
        installFlip(loader)
        Xp.log("Media card customization hooks installed")
    }

    /**
     * The outer screen card takes the inner lock screen card's settings ("notification"): the
     * same cover shape, background, flow and colours, one look for both screens. It names its
     * views differently, so [FlipViews] hands them to [CardState] under the inner card's names.
     */
    private fun installFlip(loader: ClassLoader) {
        val clazz = runCatching { Xp.findClass(FLIP, loader) }.getOrNull() ?: return
        Xp.log("Media card: outer screen card hooked")
        for (method in listOf("onBind", "setArtwork\$1", "setPlayerBg", "setForegroundColors")) {
            if (clazz.declaredMethods.none { it.name == method }) continue
            Xp.hookAll(clazz, method) { chain ->
                val result = chain.proceed()
                val row = chain.thisObject
                if (!applying && row != null) safely("flip.$method") { bindFlip(row) }
                result
            }
        }
        if (clazz.declaredMethods.any { it.name == "onRecycled" }) Xp.hookAll(clazz, "onRecycled") { chain ->
            chain.thisObject?.let { row -> states.remove(row)?.forEach { it.restore() } }
            chain.proceed().also { TinyTemplate.sync() }
        }
        // Music on: the outer list holds the media card alone, and the notifications it held back
        // show as the icons of the three newest ones' apps over the date (TinyTemplate.notifIcons).
        runCatching { Xp.findClass("com.android.notification.tinypanel.FlipNotifDataStore", loader) }.getOrNull()?.let {
            Xp.hookAll(it, "merge") { chain ->
                val result = chain.proceed()
                val rows = result as? List<*>
                val media = chain.args.getOrNull(1)
                if (media == null || rows == null || rows.none { r -> r?.javaClass?.name?.endsWith("FlipMediaEntry") == true }) {
                    TinyTemplate.notifIcons(emptyList())
                    TinyTemplate.mediaHeld(false)
                    return@hookAll result
                }
                TinyTemplate.mediaHeld(true)
                TinyTemplate.notifIcons(heldApps(chain.thisObject, media, chain.args.getOrNull(2) as? List<*>))
                ArrayList(rows.filter { r -> r?.javaClass?.name?.endsWith("FlipMediaEntry") == true })
            }
        }
        // The media card alone on the outer lock screen sits at the bottom of the list's area, not
        // up under the clock. With notifications, the list keeps the OEM's top-down order.
        runCatching { Xp.findClass("com.android.notification.tinypanel.FlipLayoutManager", loader) }.getOrNull()?.let {
            Xp.hookAll(it, "onLayoutChildren") { chain ->
                val result = chain.proceed()
                chain.thisObject?.let { manager -> safely("flip.low") { mediaLow(manager, clazz) } }
                result
            }
        }
    }

    /**
     * The notifications the outer list would have shown, by the OEM's own rule (no group
     * summaries, none the lock screen hides): the apps of the three newest, the player's left out.
     */
    private fun heldApps(store: Any?, media: Any, entries: List<*>?): List<String> {
        val provider = field(store, "mKeyguardNotificationVisibilityProvider")
        val player = field(media, "packageName")?.toString()
        return entries.orEmpty().mapNotNull { entry ->
            if (entry == null) return@mapNotNull null
            if (runCatching { Xp.callMethod(entry, "isSummaryWithChildren") == true }.getOrDefault(false)) return@mapNotNull null
            if (provider != null && runCatching {
                    Xp.callMethod(provider, "shouldHideNotification", entry) == true }.getOrDefault(false)) return@mapNotNull null
            (field(entry, "mSbn") as? android.service.notification.StatusBarNotification)?.takeIf { it.packageName != player }
        }.sortedByDescending { it.postTime }.map { it.packageName }.distinct().take(3)
    }

    private fun mediaLow(manager: Any, media: Class<*>) {
        val list = field(manager, "mRecyclerView") as? ViewGroup ?: return
        val lone = list.childCount == 1 &&
            media.isInstance(Xp.callMethod(list, "getChildViewHolder", list.getChildAt(0)))
        val height = field(manager, "mRecyclerViewHeight") as? Int
        val total = field(manager, "mTotalHeight") as? Int
        // Our own move, kept apart from the translationY the OEM places the list under the clock
        // with. A parent layout puts the list back at its own top, which ends the move.
        val moved = lowered[list]?.takeIf { it.first == list.top }?.second ?: 0
        if (!lone || height == null || total == null || total <= 0 || height <= total) {
            if (lowered.remove(list) != null) {
                if (moved != 0) list.offsetTopAndBottom(-moved)
                // Clipped again: the OEM parks the rows that don't fit just under the list's bottom.
                clip(list, true)
            }
            return
        }
        // Past the list's own bottom, down to the screen's, as far from it as the card is from its
        // nearer side (the left one, or with the screen turned, the right one).
        val at = IntArray(2).also { list.getLocationInWindow(it) }
        val card = list.getChildAt(0)
        val side = minOf(at[0] + card.left, list.rootView.width - at[0] - card.right)
        val below = (list.rootView.height - (at[1] - moved) - height - side).coerceAtLeast(0)
        Xp.callMethod(manager, "offsetChildrenVertical", height - total)
        // The rest of the way the list itself goes down: a card past the list's own bottom took
        // no touches. Its parent spans the screen.
        list.offsetTopAndBottom(below - moved)
        lowered[list] = list.top to below
        // The wake slides the card up from below: down here, that start lies past the list's
        // edge, and the card came in cut off along a line.
        clip(list, false)
    }

    private fun clip(list: ViewGroup, on: Boolean) {
        list.clipChildren = on
        list.clipToPadding = on
        (list.parent as? ViewGroup)?.apply { clipChildren = on; clipToPadding = on }
    }

    private fun bindFlip(row: Any) {
        if (Looper.myLooper() != Looper.getMainLooper()) { main.post { bindFlip(row) }; return }
        val album = field(row, "mAlbumArtImage") as? ImageView ?: return
        // Its artwork is set inside onBind before the rest of the views are looked up; a card
        // taken over then would keep no background for good. The next callback comes with them.
        if (field(row, "mMediaBg") == null || field(row, "mHeaderTitle") == null) return
        val collection = states.getOrPut(row) { mutableListOf() }
        val state = collection.firstOrNull { it.album === album }
            ?: CardState(row, FlipViews(row), "notification", album).also {
                collection.add(it)
                Xp.log("Media card: outer screen card taken over, ${it.geometryReport()}")
            }
        state.media = field(row, "mMediaData")
        state.apply()
        if (row !in progress) {
            val item = field(row, "mItemView") as? ViewGroup
            val end = field(row, "mMediaSeamless") as? View
            val action = field(row, "mAction2") as? ImageView
            val title = field(row, "mHeaderTitle") as? TextView
            // Weakly: the map's value must not keep its key alive.
            val weak = WeakReference(row)
            if (item != null && end != null && action != null && title != null)
                runCatching { progress[row] = FlipProgress(item, album, end, action, title, field(row, "mMediaBg") as? View) { field(weak.get(), "mMediaController") as? android.media.session.MediaController } }
                    .onFailure { Xp.log("Media card: outer seek row failed: $it") }
            val art = field(row, "mAlbumArt") as? View
            // The OEM raises the thumbnail (elevation 30) and it cast a shadow on the card: it keeps the
            // elevation, not the shadow.
            art?.apply { outlineAmbientShadowColor = 0; outlineSpotShadowColor = 0 }
            // A swipe raises the whole card the same way (ItemTouchHelper's drag elevation), and its
            // shadow showed dark through the glass.
            listOfNotNull(item, field(row, "itemView") as? View).forEach {
                it.outlineAmbientShadowColor = 0; it.outlineSpotShadowColor = 0
            }
            val bg = field(row, "mMediaBg") as? View
            if (item != null && bg != null && art != null && row !in covers)
                runCatching { covers[row] = FlipCover(item, art, album, field(row, "mAppIcon") as? View,
                    listOfNotNull(title, field(row, "mHeaderArtist") as? View), bg) { field(weak.get(), "mMediaController") as? android.media.session.MediaController } }
                    .onFailure { Xp.log("Media card: outer cover tap failed: $it") }
        }
        (field(row, "mMediaBg") as? View)?.let {
            runCatching { flipGlass(row, it) }.onFailure { e -> Xp.log("Media card: flip glass failed: $e") }
            TinyTemplate.media(it)
        }
    }

    /**
     * Soft Glass on the outer card, which the OEM leaves on its plain blur or a flat dark fill
     * (FlipMediaRowHolder.setPlayerBg): dressed as the pill is, in the inner card's recorded
     * material with blur through the window on its container. Only over the native background;
     * a custom one is the card's own.
     */
    private fun flipGlass(row: Any, bg: View) {
        if (setting("notification", "background") != 0 || setting("notification", "flow") != 0) return
        MiniPlayerRuntime.material(bg as? ImageView ?: return, row.javaClass.classLoader ?: return, pill = false)
        // A touch on the outer lock screen fades and scales the notification layer
        // (doTinyKeyguardAlphaAndScale); an alpha under 1 drew the card through an offscreen layer
        // the glass cannot see out of, and it flashed bright. The fade goes to each view instead.
        var v = bg.parent as? View
        while (v != null && v.javaClass.simpleName != "TinyKeyguardPanelView") {
            v.forceHasOverlappingRendering(false)
            v = v.parent as? View
        }
    }

    /** The outer card's views under the names [CardState] reads them by. */
    @Suppress("unused")
    private class FlipViews(row: Any) {
        @JvmField val albumImageView = field(row, "mAlbumArtImage")
        @JvmField val albumView = field(row, "mAlbumArt")
        @JvmField val appIcon = field(row, "mAppIcon")
        @JvmField val mediaBg = field(row, "mMediaBg")
        @JvmField val titleText = field(row, "mHeaderTitle")
        @JvmField val artistText = field(row, "mHeaderArtist")
        @JvmField val seamlessIcon = field(row, "mSeamlessIcon")
        @JvmField val seamless = field(row, "mMediaSeamless")
        @JvmField val action1 = field(row, "mAction1")
        @JvmField val action2 = field(row, "mAction2")
        @JvmField val action3 = field(row, "mAction3")
    }

    private fun watchIslandTouch(card: View, decor: ColorOsMediaCard.Decor, seek: SeekBar?) {
        var ancestor = card.parent
        while (ancestor is View && ancestor.javaClass.name != ISLAND_WINDOW) ancestor = ancestor.parent
        val window = ancestor as? View ?: return
        IslandGlassWindow.track(window)
        val type = window.javaClass
        if (!islandWindowHooks.containsKey(type)) {
            Xp.hookAll(type, "dispatchTouchEvent") { chain ->
                val event = chain.args.firstOrNull() as? MotionEvent
                val target = chain.thisObject as? View
                val tracker = if (target != null && colorOs()) islandWindowMotion[target] else null
                val route = if (event != null) tracker?.observe(event) else null
                when (route) {
                    IslandMediaLightTouch.Route.HANDLED -> true
                    IslandMediaLightTouch.Route.CANCEL_NATIVE -> {
                        withIslandTouchCancel(requireNotNull(tracker), requireNotNull(event)) { chain.proceed(arrayOf(it)) }
                        true
                    }
                    else -> chain.proceed()
                }
            }
            islandWindowHooks[type] = true
        }
        islandWindowMotion.getOrPut(window) { IslandMediaLightTouch() }.track(card, decor, seek)
    }

    private inline fun withIslandTouchCancel(tracker: IslandMediaLightTouch, event: MotionEvent, dispatch: (MotionEvent) -> Unit) {
        val cancel = tracker.nativeCancel(event)
        try { dispatch(cancel) } finally { main.post { cancel.recycle() } }
    }

    private fun bind(owner: Any, scope: String, data: Any?) {
        if (Looper.myLooper() != Looper.getMainLooper()) { main.post { bind(owner, scope, data) }; return }
        val holders = listOfNotNull(field(owner, "holder"), if (scope == "island") field(owner, "dummyHolder") else null).distinct()
        val collection = states.getOrPut(owner) { mutableListOf() }
        val media = data ?: field(owner, "mediaData")
        for (holder in holders) {
            val album = field(holder, "albumImageView") as? ImageView ?: continue
            val state = collection.firstOrNull { it.album === album } ?: CardState(owner, holder, scope, album).also { collection.add(it) }
            val changed = data != null && state.updateBoundTrack(data)
            state.media = media
            state.apply()
            if (changed && colorOs() && !sleeping && visible(state.background)) state.decor.artworkLight()
        }
    }

    private fun refresh() {
        if (Looper.myLooper() != Looper.getMainLooper()) { main.post { refresh() }; return }
        if (!colorOs()) islandWindowMotion.values.forEach { it.reset() }
        IslandGlassWindow.refresh()
        IslandShadeMaterial.refresh()
        applying = true
        try {
            // Reload native constraints before applying hidden-element overrides.
            layouts.strongCopy().forEach { owner -> safely("reload layout") {
                val methods = owner.javaClass.declaredMethods
                methods.firstOrNull { it.name in listOf("loadLayout", "loadLayout\$1") && it.parameterCount == 0 }?.apply { isAccessible = true }?.invoke(owner)
                configureLayout(owner)
                methods.firstOrNull { it.name in listOf("updateLayout\$1", "updateLayout\$6") && it.parameterCount == 0 }?.apply { isAccessible = true }?.invoke(owner)
            } }
            islandLayouts.strongCopy().forEach { owner -> safely("island layout") { configureIslandLayout(owner) } }
            val materialTheme = setting("notification", "theme")
            if (refreshedMaterialTheme != materialTheme) {
                refreshedMaterialTheme = materialTheme
                materials.strongCopy().forEach { (view, material) -> safely("refresh material") {
                    material.method.invoke(material.effect, view, material.context)
                } }
            }
            states.values.strongCopy().flatten().forEach { state -> safely("refresh") {
                state.removeAppearance()
                state.requestToken = ""
                state.apply()
            } }
            if (!colorOs()) {
                val deferred = islandShader.strongCopy()
                islandShader.clear()
                deferred.forEach { (owner, args) ->
                    safely("restore island shader") { Xp.callMethod(owner, "setMusicBgShader", *args) }
                }
            }
        } finally { applying = false }
    }

    @JvmStatic fun refreshMotion() {
        if (Looper.myLooper() != Looper.getMainLooper()) { main.post { refreshMotion() }; return }
        states.values.strongCopy().flatten().forEach { it.motion() }
    }

    /** The cover morph owns thumbnail alpha/scale; appearance is reapplied after its pass. */
    @JvmStatic fun afterCardPass(card: View?) {
        if (card == null || !hasOverrides) return
        states.values.strongCopy().flatten().filter { it.scope == "notification" && it.album.rootView === card.rootView }
            .forEach { it.applyElements(); it.motion() }
    }

    @JvmStatic fun describe(): String = states.values.flatten().joinToString("\n") {
        "${it.scope} theme=${setting(it.scope, "theme")} materialCount=${materials.size} clip=${it.overlay?.clipToOutline} attached=${it.album.isAttachedToWindow} shown=${it.album.isShown} background=${setting(it.scope, "background")} flow=${setting(it.scope, "flow")} cover=${setting(it.scope, "cover")} overlay=${it.overlay != null} rotation=${it.rotation?.isRunning == true} token=${it.requestToken.hashCode()} geometry=${it.geometryReport()}"
    }

    /** HyperOS's island set stays untouched: ColorOS applies an edited copy, HyperOS re-applies the original. */
    private fun configureIslandLayout(owner: Any) {
        val native = field(owner, "normalLayoutIsland") ?: return
        val context = field(owner, "context") as? Context ?: return
        val set = if (colorOs()) native.javaClass.getDeclaredConstructor().newInstance().also {
            Xp.callMethod(it, "clone", native)
            ColorOsMediaCard.relayout(it, null, context)
        } else native
        val art = Math.round(44f * ColorOsMediaCard.LAYOUT_SCALE * context.resources.displayMetrics.density)
        for (name in listOf("miuiPlayerHolder", "miuiDummyPlayerHolder")) {
            val holder = field(owner, name) ?: continue
            (field(holder, "player") as? View)?.let { player ->
                // PlayerIslandConstraintLayout re-applies its own copy of the set on every attach: swap that too.
                val own = field(player, "normalLayoutIsland")
                if (own != null) {
                    val original = islandOwnSets.getOrPut(player) { own }
                    runCatching { Xp.setObjectField(player, "normalLayoutIsland", if (colorOs()) set else original) }
                }
                Xp.callMethod(set, "applyTo", player)
            }
            // The cover image inside the island's album frame has a fixed size of its own.
            val image = field(holder, "albumImageView") as? View ?: continue
            val params = image.layoutParams ?: continue
            val size = if (colorOs()) art to art else islandArtSize.remove(image) ?: continue
            if (colorOs()) islandArtSize.putIfAbsent(image, params.width to params.height)
            if (params.width != size.first || params.height != size.second) {
                params.width = size.first; params.height = size.second; image.layoutParams = params
            }
        }
    }

    private fun configureLayout(owner: Any) {
        val layout = field(owner, "normalLayout") ?: return
        val context = field(owner, "context") as? Context ?: return
        fun id(name: String) = context.resources.getIdentifier(name, "id", context.packageName)
        fun hidden(target: Any, name: String, hide: Boolean) {
            if (hide && id(name) != 0) Xp.callMethod(target, "setVisibility", id(name), View.GONE)
        }
        if (colorOs()) ColorOsMediaCard.relayout(layout, field(owner, "normalAlbumLayout"), context)
        if (setting("notification", "cover") == 3) {
            hidden(layout, "album_art", true)
            if (!colorOs()) for ((name, anchor, margin) in listOf(Triple("header_title", 6, 26f), Triple("header_artist", 6, 26f),
                Triple("actions", 3, 67.5f), Triple("action0", 3, 78.5f))) {
                if (id(name) != 0) Xp.callMethod(layout, "setGoneMargin", id(name), anchor, (margin * context.resources.displayMetrics.density).toInt())
            }
        }
        field(owner, "normalAlbumLayout")?.let { hidden(it, "cover_source", on("notification", "hideSource")) }
        hidden(layout, "media_seamless", on("notification", "hideDevice") && !outputWaveSelected("notification"))
    }

    private class CardState(owner: Any, val holder: Any, val scope: String, val album: ImageView) {
        val owner = WeakReference(owner)
        val albumView = field(holder, "albumView") as? View ?: album
        val background = (field(holder, "mediaBg") ?: field(holder, "mediaBgView")) as? View
        var originalOutline = album.outlineProvider
        var originalClip = album.clipToOutline
        var originalParentOutline = albumView.outlineProvider
        var originalParentClip = albumView.clipToOutline
        val originalBackground = background?.background
        val originalAlpha = background?.alpha ?: 1f
        val originalContext = owner.let { field(it, "context") as? Context }
        val originalRotation = album.rotation
        var media: Any? = null
        private var boundTrack: Triple<String?, String?, String?>? = null

        fun updateBoundTrack(data: Any): Boolean {
            val next = Triple(field(data, "song")?.toString(), field(data, "artist")?.toString(),
                field(data, "packageName")?.toString())
            val previous = boundTrack
            boundTrack = next
            return previous != null && previous != next
        }
        var requestToken = ""
        var request = 0L
        var overlay: View? = null
        var overlayMode = -1
        var rendered: Bitmap? = null
        var rotation: ObjectAnimator? = null
        var disposed = false
        var imageVisibility: Int? = null
        var imageWidth: Int? = null

        fun restoreImage() {
            imageWidth?.let { w -> albumView.layoutParams?.let { it.width = w; albumView.layoutParams = it } }
            imageWidth = null
            imageVisibility?.let { albumView.visibility = it }
            imageVisibility = null
        }
        private var roundApplied = false
        private var outputWaveTracked = false
        private var activeColors: Pair<Int, Int>? = null
        private val hidden = WeakHashMap<View, Int>()
        private var glass: android.graphics.drawable.Drawable? = null
        private val shaderAlpha = WeakHashMap<View, Float>()
        private var glassBackground: android.graphics.drawable.Drawable? = null

        /** The ColorOS card sits on the shade card's glass; on the island it replaces HyperOS's artwork shader. */
        private fun islandGlass(on: Boolean) {
            val bg = background ?: return
            if (on) {
                val shadeGlass = runCatching { IslandShadeMaterial.track(bg) }.getOrDefault(false)
                if (shadeGlass && glass != null) {
                    MiniPlayerRuntime.clearMaterial(bg)
                    bg.background = glassBackground
                    glass = null
                    glassBackground = null
                }
                // Preserve the native material as fallback on unsupported plugin versions.
                if (!shadeGlass && (glass == null || bg.background !== glass)) {
                    if (glass == null || bg.background != null) glassBackground = bg.background
                    MiniPlayerRuntime.material(bg, bg.javaClass.classLoader ?: return, pill = false)
                    glass = bg.background
                }
                // MusicBgView draws its artwork shader into a small child it scales up: hide that child.
                (bg as? ViewGroup)?.let { g -> for (i in 0 until g.childCount) g.getChildAt(i).let { child ->
                    if (child.alpha != 0f) { shaderAlpha.putIfAbsent(child, child.alpha); child.alpha = 0f }
                } }
            } else {
                shaderAlpha.forEach { (child, alpha) -> child.alpha = alpha }
                shaderAlpha.clear()
                if (glass != null) {
                    MiniPlayerRuntime.clearMaterial(bg)
                    bg.background = glassBackground
                    glassBackground = null
                    glass = null
                }
            }
        }
        private val textColors = WeakHashMap<TextView, ColorStateList>()
        private val scrollingText = listOf("titleText", "artistText").mapNotNull {
            (field(holder, it) as? TextView)?.let(::MediaTextMarquee)
        }
        private val imageColors = WeakHashMap<ImageView, ColorStateList?>()
        private var seekColors: Array<ColorStateList?>? = null
        private var nativePaused = false
        private val islandTheme = MediaIslandTheme()
        val decor = ColorOsMediaCard.Decor(holder) { overlay }
        private var seekPaint: Paint? = null
        private var originalSeekFilter: ColorFilter? = null
        private var seekShaderColor: Int? = null
        private var lastMotion: Boolean? = null
        private var lastTone: MediaFlowTone? = null
        private val visibilityListener = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            if (hasOverrides) { safely("layout background") { applyBackground() }; motion() }
        }
        private val attachListener = object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) { apply() }
            override fun onViewDetachedFromWindow(v: View) {
                stopMotion()
                decor.stopLight()
                if (scope == "island") background?.let { card -> islandWindowMotion.values.forEach { it.cancel(card) } }
            }
        }
        private val nativeClip = android.graphics.Rect()
        private val overlayClip = android.graphics.Rect()
        private val preDraw = android.view.ViewTreeObserver.OnPreDrawListener {
            if (hasOverrides) { syncBackgroundGeometry(); motion(); decor.sync() }
            true
        }

        fun geometryReport(): String {
            fun bounds(v: View?) = if (v == null) "none" else "${v.javaClass.simpleName}:${v.width}x${v.height},layout=${v.layoutParams?.width}x${v.layoutParams?.height},clip=${v.clipBounds}"
            return "native[${bounds(background)}],custom[${bounds(overlay)}],progress[${bounds(field(holder, "seekBar") as? View)}]"
        }

        private fun syncBackgroundGeometry() {
            val bg = background ?: return
            val view = overlay ?: return
            if (view.parent !== bg.parent) return
            // Native AOD can crop or resize the background independently of its layout params.
            // The custom surface must follow that geometry rather than retain the seek-bar area.
            if (view.left != bg.left || view.top != bg.top || view.right != bg.right || view.bottom != bg.bottom) {
                view.layout(bg.left, bg.top, bg.right, bg.bottom)
            }
            if (view.pivotX != bg.pivotX) view.pivotX = bg.pivotX
            if (view.pivotY != bg.pivotY) view.pivotY = bg.pivotY
            if (view.scaleX != bg.scaleX) view.scaleX = bg.scaleX
            if (view.scaleY != bg.scaleY) view.scaleY = bg.scaleY
            if (view.translationX != bg.translationX) view.translationX = bg.translationX
            if (view.translationY != bg.translationY) view.translationY = bg.translationY
            val clipped = bg.getClipBounds(nativeClip)
            val overlayClipped = view.getClipBounds(overlayClip)
            if (clipped != overlayClipped || (clipped && nativeClip != overlayClip)) {
                view.clipBounds = if (clipped) nativeClip else null
            }
        }

        init {
            album.addOnAttachStateChangeListener(attachListener)
            album.addOnLayoutChangeListener(visibilityListener)
            album.viewTreeObserver.addOnPreDrawListener(preDraw)
        }

        fun apply() {
            if (disposed) return
            applyElements()
            applyTheme()
            applyBackground()
            motion()
            if (scope == "island") safely("island glass") { islandGlass(colorOs()) }
            if (colorOs()) decor.apply(album, playing(), field(media, "artwork") as? Icon,
                field(media, "packageName") as? String, scope == "island") else decor.restore()
            if (scope == "island" && colorOs()) background?.takeIf { it.isAttachedToWindow }?.let {
                safely("island touch light") { watchIslandTouch(it, decor, field(holder, "seekBar") as? SeekBar) }
            }
        }

        fun applyElements() {
            val outputIcon = field(holder, "seamlessIcon") as? ImageView
            val outputButton = field(holder, "seamless") as? View
            if (!outputWaveTracked && outputIcon != null && outputButton != null) {
                outputWaveTracked = true
                val weak = WeakReference(this)
                MediaOutputVisualizer.track(outputIcon, outputButton, album, scope == "notification",
                    { weak.get()?.let { !it.disposed && outputWaveSelected(it.scope) && !AudioSpectrumCapture.casting() } == true },
                    { weak.get()?.let { !it.disposed && AudioSpectrumCapture.mediaPlaying(
                        field(it.media, "packageName") as? String, it.playing()) } == true })
            }
            val cover = setting(scope, "cover")
            val round = cover == 1 || cover == 2
            if (round) {
                // Controllers can be observed before attachment finishes installing native
                // rounding. Capture the live shape when taking ownership, never our own oval.
                if (album.outlineProvider !== oval) {
                    originalOutline = album.outlineProvider
                    originalClip = album.clipToOutline
                }
                if (albumView.outlineProvider !== oval) {
                    originalParentOutline = albumView.outlineProvider
                    originalParentClip = albumView.clipToOutline
                }
            }
            if (round || roundApplied) {
                val imageOutline = if (round) oval else originalOutline
                val parentOutline = if (round) oval else originalParentOutline
                if (album.outlineProvider !== imageOutline) album.outlineProvider = imageOutline
                if (album.clipToOutline != (round || originalClip)) album.clipToOutline = round || originalClip
                if (albumView.outlineProvider !== parentOutline) albumView.outlineProvider = parentOutline
                val parentClip = if (round) false else originalParentClip
                if (albumView.clipToOutline != parentClip) albumView.clipToOutline = parentClip
                if (roundApplied != round) {
                    album.invalidateOutline()
                    albumView.invalidateOutline()
                }
            }
            roundApplied = round
            // ColorOS rounds its 44dp cover at 10dp; HyperOS's shape is kept for every other style.
            if (!round) {
                val colorOsArt = colorOs()
                val shape = if (colorOsArt) ColorOsMediaCard.artOutline else originalOutline
                if (album.outlineProvider !== shape) {
                    album.outlineProvider = shape
                    album.clipToOutline = colorOsArt || originalClip
                    album.invalidateOutline()
                }
            }
            if (cover == 3) {
                if (imageVisibility == null) imageVisibility = albumView.visibility
                if (scope == "island") {
                    // The island's ConstraintLayout hangs the title off the cover's frame: GONE
                    // collapses it to its anchor and the title rose into the buttons (issue 35).
                    // A 1px invisible frame keeps the row and lets the title move left.
                    albumView.layoutParams?.let { lp ->
                        if (imageWidth == null) imageWidth = lp.width
                        if (lp.width != 1) { lp.width = 1; albumView.layoutParams = lp }
                    }
                    if (albumView.visibility != View.INVISIBLE) albumView.visibility = View.INVISIBLE
                } else if (albumView.visibility != View.GONE) albumView.visibility = View.GONE
            } else if (imageVisibility != null) {
                restoreImage()
            }
            for ((fieldName, hide) in listOf("appIcon" to on(scope, "hideSource"), "seamless" to (on(scope, "hideDevice") && !outputWaveSelected(scope)))) {
                val view = field(holder, fieldName) as? View ?: continue
                if (hide) {
                    hidden.putIfAbsent(view, view.visibility)
                    if (view.visibility != View.GONE) view.visibility = View.GONE
                } else hidden.remove(view)?.let { view.visibility = it }
            }
            if (cover != 2) stopRotation()
        }

        private fun applyTheme() {
            val theme = forcedTheme(scope)
            if (scope == "island") safely("island theme") { islandTheme.apply(field(holder, "player") as? View, theme == 2) }
            if (originalContext != null) owner.get()?.let { controller ->
                val desired = if (theme == 0) originalContext else themed(originalContext, theme)
                val current = field(controller, "context") as? Context
                if (current?.resources?.configuration?.uiMode != desired.resources.configuration.uiMode) {
                    runCatching { Xp.setObjectField(controller, "context", desired) }
                    if (scope == "notification") runCatching {
                        applying = true
                        Xp.callMethod(controller, "updateForegroundColors")
                    }.also { applying = false }
                }
            }
            if (theme > 0 && !MediaCardConfig.customBackground(setting(scope, "background"), setting(scope, "flow"))) {
                foreground(if (theme == 1) Color.BLACK else Color.WHITE,
                    if (theme == 1) 0xb3000000.toInt() else 0xccffffff.toInt())
            }
        }

        private fun applyBackground() {
            val bg = background ?: return
            if (scope == "island" && colorOs()) {
                // pause() animates shader parameters but keeps its frame callback alive.
                if (bg.javaClass.name == "com.mi.widget.view.MusicBgView" && bg !in glassBackgrounds) {
                    safely("stop hidden island shader") {
                        Xp.callMethod(bg, "stop")
                        glassBackgrounds.add(bg)
                    }
                }
            } else if (scope == "island" && glassBackgrounds.remove(bg) && !islandShader.containsKey(owner.get())) {
                // A style switch without a new bind has no deferred setMusicBgShader to replay.
                safely("restart island shader") {
                    Xp.callMethod(bg, "start")
                    Xp.callMethod(bg, if (playing() && bg.isShown) "resume" else "pause")
                }
            }
            val style = setting(scope, "background")
            val flow = setting(scope, "flow")
            val pausedRestore = style == 0 && flow in 1..3 && on(scope, "pauseRestore") && !playing()
            if (!MediaCardConfig.customBackground(style, flow) || pausedRestore) {
                if (overlay != null || requestToken.isNotEmpty()) { removeOverlay(); restoreColors(); applyTheme() }
                // The ColorOS card has no native motion to turn off, and hides what is under its glass.
                if (flow == 4 && scope == "island" && !colorOs()) {
                    bg.alpha = 0f
                    pauseNative()
                } else {
                    if (bg.alpha != originalAlpha) bg.alpha = originalAlpha
                    resumeNative()
                }
                return
            }
            val parent = bg.parent as? ViewGroup ?: return
            val w = bg.width.takeIf { it > 0 } ?: parent.width
            val h = bg.height.takeIf { it > 0 } ?: parent.height
            if (w <= 0 || h <= 0) return
            val icon = field(media, "artwork") as? Icon
            val packageName = field(media, "packageName")?.toString().orEmpty()
            val key = "$revision|$w,$h|$style|$flow|$packageName|${field(media, "song")}|${field(media, "artist")}|${System.identityHashCode(icon)}"
            if (key == requestToken) { activeColors?.let { foreground(it.first, it.second) }; return }
            requestToken = key
            val token = ++request
            val snapshot = values
            val weak = WeakReference(this)
            val source = icon ?: album.drawable?.constantState?.newDrawable()?.mutate()
            val loader = owner.get()?.javaClass?.classLoader ?: return
            worker.execute {
                var bitmap: Bitmap? = null
                try {
                    if (weak.get()?.request != token) return@execute
                    val s = weak.get() ?: return@execute
                    val ctx = s.album.context
                    val drawable = when (source) {
                        is Icon -> source.loadDrawable(ctx)
                        is Drawable -> source
                        else -> null
                    } ?: return@execute
                    if (style > 0) {
                        val engine = renderer ?: MediaCardBackgroundRenderer(loader).also { renderer = it }
                        // One scale for both sides: capped apart, the card's shape was lost and the
                        // FIT_XY overlay stretched the cover back out (issue #34).
                        val scale = minOf(1f, 640f / w, 400f / h)
                        val result = engine.renderDrawable(ctx, drawable, packageName, style,
                            snapshot.getValue("$scope.blur"), snapshot.getValue("$scope.invert") != 0,
                            maxOf(1, (w * scale).toInt()),
                            maxOf(1, (h * scale).toInt())) ?: return@execute
                        bitmap = result.bitmap
                        val owned = result.bitmap
                        main.post {
                            val active = weak.get()
                            if (active == null || active.disposed || active.request != token) { owned.recycle(); return@post }
                            active.showStatic(owned, result.colors)
                        }
                        bitmap = null
                    } else {
                        if (flow in 1..2) {
                            val api = flowApi ?: NativeMusicBgApi.create(loader).also { flowApi = it }
                            val palette = if (flow == 1) api.extractSystemPalette(drawable) else {
                                val input = drawableBitmap(drawable) ?: return@execute
                                try {
                                    val color = MediaCardColorExtractor.extractThemePalette(input, 1).onBlackBackground.firstOrNull() ?: return@execute
                                    api.createPalette(color)
                                } finally { input.recycle() }
                            }
                            main.post {
                                val active = weak.get()
                                if (active == null || active.disposed || active.request != token) return@post
                                active.showNativeFlow(api, palette, flow)
                            }
                        } else {
                            val input = drawableBitmap(drawable) ?: return@execute
                            val artwork = try { MediaFlowArtwork.prepare(input, blur = false) } finally { input.recycle() }
                            if (artwork == null) return@execute
                            main.post {
                                val active = weak.get()
                                if (active == null || active.disposed || active.request != token) return@post
                                active.showFlow(artwork, flow)
                            }
                        }
                    }
                } catch (t: Throwable) {
                    Xp.w("Media card rendering failed: $t")
                } finally { bitmap?.recycle() }
            }
        }

        private fun attachOverlay(view: View) {
            val bg = background ?: return
            val parent = bg.parent as? ViewGroup ?: return
            view.isClickable = false
            view.isFocusable = false
            view.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            // BACKGROUND outlines inspect the drawable on their argument. The overlay has no
            // native material drawable, so resolve the shape from the actual OEM background.
            view.outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(target: View, outline: Outline) {
                    bg.outlineProvider?.getOutline(bg, outline)
                    if (outline.isEmpty || outline.radius == 0f) {
                        val parentOutline = Outline()
                        (bg.parent as? View)?.let { it.outlineProvider?.getOutline(it, parentOutline) }
                        if (!parentOutline.isEmpty && parentOutline.radius > 0f) {
                            outline.setRoundRect(0, 0, target.width, target.height, parentOutline.radius)
                        }
                    }
                    if (outline.isEmpty || outline.radius == 0f) {
                        val id = bg.resources.getIdentifier("notification_item_bg_radius", "dimen", "com.android.systemui")
                        val radius = if (id != 0) bg.resources.getDimension(id) else 26f * target.resources.displayMetrics.density
                        outline.setRoundRect(0, 0, target.width, target.height, radius)
                    }
                }
            }
            view.clipToOutline = true
            // Anchor to the native surface instead of copying a fixed height. Otherwise this
            // sibling can keep a wrap-content player tall after AOD removes the progress row.
            val params = (if (bg.id > 0) MediaFlowOverlayLayout.createConstraintFill(bg.layoutParams, bg.id) else null)
                ?: MediaFlowOverlayLayout.copyForOverlay(bg.layoutParams) ?: return
            parent.addView(view, parent.indexOfChild(bg) + 1, params)
            overlay = view
            syncBackgroundGeometry()
            // Moving colors complement the native themed surface. Static artwork replaces it.
            bg.alpha = if (view is ImageView) 0f else originalAlpha
            pauseNative()
            if (colorOs()) decor.resurface()
        }

        private fun showStatic(bitmap: Bitmap, colors: NotificationMediaColorConfig) {
            if (overlay !is ImageView) { removeOverlay(false); attachOverlay(ImageView(album.context).apply { scaleType = ImageView.ScaleType.FIT_XY }); overlayMode = -1 }
            val view = overlay as? ImageView ?: run { bitmap.recycle(); return }
            val drawable = BitmapDrawable(view.resources, bitmap)
            val old = rendered?.let { BitmapDrawable(view.resources, it) }
            if (on(scope, "animate") && old != null) {
                view.setImageDrawable(TransitionDrawable(arrayOf(old, drawable)).apply { isCrossFadeEnabled = true; startTransition(250) })
            } else view.setImageDrawable(drawable)
            // Do not recycle: the transition may first draw much later when the shade opens.
            rendered = bitmap
            foreground(colors.textPrimary, colors.textSecondary)
        }

        private fun showNativeFlow(api: NativeMusicBgApi, palette: MediaAmbientFlowPalette, mode: Int) {
            if (overlay == null || !api.accepts(overlay!!) || overlayMode != mode) {
                removeOverlay(false)
                attachOverlay(api.createView(if (flowTheme() == 0) album.context else themed(album.context, flowTheme())))
                overlayMode = mode
            }
            val view = overlay ?: return
            api.setGradientColor(view, palette.mainColor, palette.colors)
            // Start once before reconciling playback; later updates use pause/resume.
            api.start(view)
            lastMotion = null
            foreground(if (tone() == MediaFlowTone.LIGHT) Color.BLACK else Color.WHITE,
                if (tone() == MediaFlowTone.LIGHT) 0xb3000000.toInt() else 0xccffffff.toInt())
            motion()
        }

        private fun showFlow(artwork: MediaFlowArtwork, mode: Int) {
            if (overlay !is MediaFlowBackgroundView || overlayMode != mode) {
                removeOverlay(false)
                attachOverlay(MediaFlowBackgroundView(album.context, appleMusicStyle = mode == 3))
                overlayMode = mode
            }
            (overlay as? MediaFlowBackgroundView)?.update(artwork, tone(), shouldMove(), on(scope, "animate"))
            foreground(if (tone() == MediaFlowTone.LIGHT) Color.BLACK else Color.WHITE,
                if (tone() == MediaFlowTone.LIGHT) 0xb3000000.toInt() else 0xccffffff.toInt())
        }

        private fun playing() = field(media, "isPlaying") == true
        /** The ColorOS card's text is white in light mode too, so what moves behind it is always dark. */
        private fun flowTheme() = if (colorOs()) 2 else forcedTheme(scope)
        private fun tone(): MediaFlowTone = when (flowTheme()) {
            1 -> MediaFlowTone.LIGHT
            2 -> MediaFlowTone.DARK
            // The Super Island is black whatever the system's mode says (report 38: black text on it).
            else -> if (scope == "island" || (originalContext ?: album.context).resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES)
                MediaFlowTone.DARK else MediaFlowTone.LIGHT
        }
        private fun shouldMove() = MediaCardConfig.animate(playing(), on(scope, "pauseRestore"),
            album.isAttachedToWindow && visible(background),
            !sleeping && Main.screenOnCached())

        private fun updateScrollingText() {
            val enabled = on(scope, "scrollText")
            val awake = !sleeping && Main.screenOnCached()
            scrollingText.forEach { it.update(enabled, awake && visible(it.view) && it.view.alpha > .01f) }
        }

        fun motion() {
            if (disposed) return
            updateScrollingText()
            val visible = visible(album) && !sleeping && Main.screenOnCached()
            if (setting(scope, "cover") == 2 && playing() && visible) {
                if (rotation == null) rotation = ObjectAnimator.ofFloat(album, View.ROTATION, album.rotation, album.rotation + 360f).apply {
                    duration = 20000L; interpolator = LinearInterpolator(); repeatCount = ValueAnimator.INFINITE; start()
                } else if (rotation?.isPaused == true) rotation?.resume()
            } else rotation?.takeIf { it.isRunning }?.pause()
            val move = shouldMove()
            val currentTone = tone()
            if (lastMotion != move || lastTone != currentTone) {
                lastMotion = move; lastTone = currentTone
                (overlay as? MediaFlowBackgroundView)?.update(tone = currentTone, playing = move)
                val native = overlay
                if (native != null && overlayMode in 1..2) safely("native playback") {
                    flowApi?.let { api -> if (move) { api.resume(native); api.ensureFrameLoopEnabled(native) } else api.pause(native) }
                }
            }
        }

        private fun stopMotion() { scrollingText.forEach { it.update(on(scope, "scrollText"), false) }; rotation?.pause(); overlay?.takeIf { overlayMode in 1..2 }?.let { runCatching { flowApi?.pause(it) } }; lastMotion = false; (overlay as? MediaFlowBackgroundView)?.update(tone = tone(), playing = false) }
        private fun stopRotation() { if (rotation != null) { rotation?.cancel(); rotation = null; album.rotation = originalRotation } }

        private fun foreground(primary: Int, secondary: Int) {
            if (colorOs()) return // [decor] colours that card
            activeColors = primary to secondary
            for ((name, color) in listOf("titleText" to primary, "artistText" to secondary,
                "elapsedTimeView" to primary, "totalTimeView" to primary)) {
                val text = field(holder, name) as? TextView ?: continue
                textColors.putIfAbsent(text, text.textColors)
                if (text.currentTextColor != color) text.setTextColor(color)
            }
            val tint = ColorStateList.valueOf(primary)
            val actions = runCatching { Xp.callMethod(holder, "getActionList") as? List<*> }.getOrNull().orEmpty()
            val icons = (listOf(field(holder, "seamlessIcon")) + actions + (0..4).map { field(holder, "action$it") }).filterIsInstance<ImageView>().distinct()
            for (image in icons) { if (!imageColors.containsKey(image)) imageColors[image] = image.imageTintList; image.imageTintList = tint }
            (field(holder, "seekBar") as? SeekBar)?.let { seek ->
                if (seekColors == null) seekColors = arrayOf(seek.thumbTintList, seek.progressTintList, seek.progressBackgroundTintList)
                if (seekPaint == null) {
                    seekPaint = field(seek, "mPaint") as? Paint
                    originalSeekFilter = seekPaint?.colorFilter
                }
                runCatching { Xp.callMethod(seek, "setForegroundPrimaryColor", primary) }
                runCatching { Xp.callMethod(seek, "setBackgroundPrimaryColor", primary and 0x00ffffff or 0x33000000) }
                seekPaint?.let { paint ->
                    if (seekShaderColor != primary || paint.colorFilter == null) {
                        paint.colorFilter = BlendModeColorFilter(primary, BlendMode.SRC_IN); seekShaderColor = primary; seek.invalidate()
                    }
                }
                seek.thumbTintList = tint; seek.progressTintList = tint
                seek.progressBackgroundTintList = ColorStateList.valueOf(primary and 0x00ffffff or 0x33000000)
            }
        }

        fun removeAppearance() { removeOverlay(); restoreColors() }

        fun restoreColors() {
            activeColors = null
            textColors.forEach { (view, color) -> view.setTextColor(color) }; textColors.clear()
            imageColors.forEach { (view, color) -> view.imageTintList = color }; imageColors.clear()
            (field(holder, "seekBar") as? SeekBar)?.let { seek -> seekColors?.let {
                seek.thumbTintList = it[0]; seek.progressTintList = it[1]; seek.progressBackgroundTintList = it[2]
            } }; seekColors = null
            seekPaint?.colorFilter = originalSeekFilter
            seekPaint = null; originalSeekFilter = null; seekShaderColor = null
            owner.get()?.let { controller ->
                val previousApplying = applying
                applying = true
                try {
                    if (scope == "island") runCatching { Xp.callMethod(controller, "updateForegroundColors", holder) }
                    else runCatching { Xp.callMethod(controller, "updateForegroundColors") }
                } finally { applying = previousApplying }
            }
        }

        private fun removeOverlay(cancelPending: Boolean = true) {
            if (cancelPending) { request++; requestToken = "" }
            lastMotion = null; lastTone = null
            (overlay as? MediaFlowBackgroundView)?.update(tone = tone(), playing = false)
            overlay?.takeIf { overlayMode in 1..2 }?.let { view -> runCatching { flowApi?.pause(view) } }
            (overlay?.parent as? ViewGroup)?.removeView(overlay)
            overlay = null
            overlayMode = -1
            if (colorOs()) decor.resurface()
            background?.alpha = originalAlpha
            rendered?.let { if (!it.isRecycled) it.recycle() }; rendered = null
            resumeNative()
        }

        private fun pauseNative() {
            if (!nativePaused && background?.javaClass?.name == "com.mi.widget.view.MusicBgView") {
                runCatching { Xp.callMethod(background, "pause") }; nativePaused = true
            }
        }

        private fun resumeNative() {
            if (nativePaused) {
                background?.let { runCatching { Xp.callMethod(it, "resume") } }
                nativePaused = false
            }
        }

        fun restore() {
            (field(holder, "seamlessIcon") as? ImageView)?.let { MediaOutputVisualizer.detach(it) }
            background?.let { glassBackgrounds.remove(it) }
            if (scope == "island") islandGlass(false)
            islandTheme.restore()
            disposed = true
            scrollingText.forEach { it.restore() }
            stopRotation(); removeOverlay(); restoreColors(); decor.restore()
            hidden.forEach { (view, visibility) -> view.visibility = visibility }; hidden.clear()
            restoreImage()
            album.outlineProvider = originalOutline; album.clipToOutline = originalClip
            albumView.outlineProvider = originalParentOutline; albumView.clipToOutline = originalParentClip
            originalContext?.let { ctx -> owner.get()?.let { runCatching { Xp.setObjectField(it, "context", ctx) } } }
            album.removeOnAttachStateChangeListener(attachListener)
            album.removeOnLayoutChangeListener(visibilityListener)
            if (album.viewTreeObserver.isAlive) album.viewTreeObserver.removeOnPreDrawListener(preDraw)
        }
    }

    private fun visible(view: View?): Boolean {
        if (view == null || !view.isAttachedToWindow || !view.isShown || view.windowVisibility != View.VISIBLE) return false
        var current: View? = view
        while (current != null) {
            // The native background itself has alpha zero while a custom sibling replaces it.
            if (current !== view && current.alpha <= .01f) return false
            current = current.parent as? View
        }
        return true
    }

    private fun themed(context: Context, theme: Int): Context {
        val config = Configuration(context.resources.configuration)
        config.uiMode = config.uiMode and Configuration.UI_MODE_NIGHT_MASK.inv() or
            if (theme == 1) Configuration.UI_MODE_NIGHT_NO else Configuration.UI_MODE_NIGHT_YES
        return context.createConfigurationContext(config)
    }

    private fun drawableBitmap(drawable: Drawable): Bitmap? = runCatching {
        val w = drawable.intrinsicWidth.coerceIn(1, 256)
        val h = drawable.intrinsicHeight.coerceIn(1, 256)
        Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { bitmap ->
            drawable.setBounds(0, 0, w, h); drawable.draw(Canvas(bitmap))
        }
    }.getOrNull()

    private fun field(owner: Any?, name: String): Any? = if (owner == null) null else runCatching { Xp.getObjectField(owner, name) }.getOrNull()
    private inline fun safely(stage: String, action: () -> Unit) { try { action() } catch (t: Throwable) { Xp.w("Media card $stage failed: $t") } }
}
