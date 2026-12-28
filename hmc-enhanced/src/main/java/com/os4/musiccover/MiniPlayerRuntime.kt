// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 btm_m
// Portions (the ColorOS-style capsule: its update, the notification list spread and fold) are
// Copyright (C) 2026 Lewewe (HyperMusicCover-Enhanced, https://github.com/Lewewe/HyperMusicCover-Enhanced),
// modelled on the behaviour and parameter values of ColorOS 16 (OPPO); no ColorOS code is included.
// Developed with the assistance of OpenAI Codex and Anthropic Claude.
package com.os4.musiccover

import java.util.Collections
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.Path
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.view.Choreographer
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.ViewConfiguration
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.ImageView
import android.widget.TextView
import java.lang.ref.WeakReference
import java.lang.reflect.Method
import java.util.WeakHashMap
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt
import org.json.JSONObject

/** Owns one mini player for each live keyguard shortcut host. */
object MiniPlayerRuntime {
    private data class Held(val left: View, val right: View, val controller: MiniPlayerController)

    /** One thread for scaling artwork, so a track change never decodes on the main thread. */
    internal val artWorker: java.util.concurrent.ExecutorService =
        java.util.concurrent.Executors.newSingleThreadExecutor { r ->
            Thread(r, "MCMiniArt").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }
        }
    private val controllers = WeakHashMap<ViewGroup, Held>()
    private var materialFailed = false
    private val selectionLock = Any()
    private val sessionSelection = MiniPlayerSessionSelection()
    private var prefs: SharedPreferences? = null
    private var loader: ClassLoader? = null
    private var lastRoot: WeakReference<View>? = null
    private var lastShortcutController: WeakReference<Any>? = null
    private var hooksInstalled = false

    private fun prefs(context: Context): SharedPreferences = prefs
        ?: context.applicationContext.getSharedPreferences("hmc_mini", Context.MODE_PRIVATE)
            .also { prefs = it }

    @JvmStatic fun configJson(context: Context): String = MiniPlayerConfig.fromPreferences(prefs(context))

    /** Only automatic cover entry changes; manual entry and existing scenes stay intact. */
    @JvmStatic fun mediaCollapsedByDefault(context: Context?): Boolean =
        context != null && MiniPlayerConfig.mediaCollapsedByDefault(
            prefs(context).getString("config", null))

    /** Whether lasting status belongs beside the date instead of beneath the pill. */
    @JvmStatic fun statusAtDate(context: Context): Boolean = JSONObject(configJson(context)).let {
        it.optBoolean(MiniPlayerConfig.ENABLED) && it.optBoolean(MiniPlayerConfig.STATUS_AT_DATE)
    }

    /** Whether the lock screen capsule is on, which takes the line beneath the pill away. */
    @JvmStatic fun capsuleEnabled(context: Context): Boolean =
        JSONObject(configJson(context)).optBoolean(MiniPlayerConfig.ENABLED)

    @JvmStatic fun applyConfig(context: Context, raw: String?) {
        MiniPlayerConfig.apply(prefs(context), raw)
        DateStatus.configChanged()
        LockWidgets.capsuleChanged(context)
        materialGeneration++
        lastRoot?.get()?.let { root -> root.post { attach(root, lastShortcutController?.get()) } }
        refresh()
    }

    /** A lock screen glass switch or number changed: dress everything again. */
    @JvmStatic fun glassChanged() {
        val card = Main.miniPlayerMediaHeader()?.let { Main.miniPlayerMediaBg(it) }
        card?.post { mediaGlass(card) }
        SystemLiquidGlass.redrawClocks()
        ControlCenterGlass.changed()
        NativeNotificationMaterial.refreshAll()
        materialGeneration++
        refresh()
    }

    /** The lock screen media card in liquid glass, or given its own material back. */
    private fun mediaGlass(bg: View) {
        val was = bg in glassCards
        if (SystemLiquidGlass.on("media")) {
            stripMaterial(bg)
            (bg as? ImageView)?.setImageDrawable(null)
            if (SystemLiquidGlass.wear(bg, "media", SystemLiquidGlass.cornerOf(bg, 24f))) glassCards.add(bg)
        } else if (was) {
            glassCards.remove(bg)
            SystemLiquidGlass.unwear(bg)
            cardRecipe?.forEach { call ->
                val args = call.args.copyOf()
                args[call.viewAt] = bg
                runCatching { call.method.invoke(null, *args) }
            }
        }
    }

    private val glassCards: MutableSet<View> = Collections.newSetFromMap(WeakHashMap<View, Boolean>())

    /** Takes HyperOS's own blur and glass off [view], so they do not draw over ours. */
    private fun stripMaterial(view: View) {
        fun call(name: String, vararg values: Int) = runCatching {
            View::class.java.getMethod(name, *Array(values.size) { Int::class.javaPrimitiveType })
                .invoke(view, *values.toTypedArray())
        }
        call("setMiViewMaterialType", 0)
        call("setMiGlassBlurRadius", 0, 0)
        call("clearMiBackgroundBlendColor")
        call("setMiViewBlurMode", 0)
    }

    @JvmStatic fun refresh() {
        synchronized(controllers) { controllers.values.map { it.controller } }
            .forEach { runCatching { it.refresh() } }
    }

    /**
     * Each hook on its own: a build that renamed one class costs the feature that needed it,
     * not the rest of the mini player.
     */
    @JvmStatic fun install(classLoader: ClassLoader) {
        loader = classLoader
        if (hooksInstalled) return
        hooksInstalled = true
        NativeNotificationMaterial.install(classLoader)
        runCatching {
            val cls = Xp.findClass(
                "com.android.systemui.statusbar.notification.mediacontrol.MiuiMediaHeaderView",
                classLoader,
            )
            Xp.hookAll(cls, "setVisibility") { chain ->
                val args = chain.args.toTypedArray()
                if (args.size == 1 && args[0] == View.VISIBLE && keepNativeHeaderInvisible()) {
                    args[0] = View.INVISIBLE
                }
                chain.proceed(args)
            }
        }.onFailure { Xp.w("MCMini: native header visibility hook unavailable: $it") }
        runCatching {
            val cls = Xp.findClass("com.android.keyguard.shortcut.MiuiShortcutController", classLoader)
            Xp.hookAll(cls, "addShortcutViews") { chain ->
                val result = chain.proceed()
                (chain.args.firstOrNull() as? View)?.let { scheduleInstall(it, chain.thisObject) }
                result
            }
        }.onFailure { Xp.w("MCMini: shortcut hook unavailable, no mini player: $it") }
        // The lock screen's list scrolling under the finger, wherever the gesture started -
        // between rows too, where the card swipe never sees it: the rows are the list's again.
        runCatching {
            val cls = Xp.findClass("com.android.systemui.statusbar.notification.stack.NotificationStackScrollLayout", classLoader)
            Xp.hookAll(cls, "onScrollTouch") { chain ->
                val result = chain.proceed()
                val event = chain.args.firstOrNull() as? MotionEvent
                val stack = chain.thisObject as? View
                if (event?.actionMasked == MotionEvent.ACTION_MOVE && stack != null &&
                    runCatching { Xp.getObjectField(stack, "mIsBeingDragged") == true }.getOrDefault(false)) {
                    live().forEach { it.onNativeListScroll(stack) }
                }
                result
            }
        }.onFailure { Xp.w("MCMini: list scroll hook unavailable: $it") }
        // ColorOS, folded: the empty upper half of the space under the clock no longer pulls the
        // stack's pile out - a swipe there opened it by surprise (the user, 2026-10-25).
        runCatching {
            val cls = Xp.findClass("com.android.systemui.statusbar.notification.stack.NotificationStackScrollLayout", classLoader)
            Xp.hookAll(cls, "dispatchTouchEvent") { chain ->
                val event = chain.args.firstOrNull() as? MotionEvent
                val stack = chain.thisObject as? ViewGroup
                if (event?.actionMasked == MotionEvent.ACTION_DOWN && stack != null && ignoresStackDown(stack, event)) false
                else chain.proceed()
            }
        }.onFailure { Xp.w("MCMini: stack touch zone hook unavailable: $it") }
        // A row given back to its island ahead of its morph home is left to the stack as a
        // transient view: laid out no more, drawn still. The stack takes it away when its own
        // animation ends; the morph's rows are kept until the morph has landed (holdTransient).
        for (name in listOf("com.android.systemui.statusbar.notification.row.ExpandableView",
                "com.android.systemui.statusbar.notification.row.ExpandableNotificationRow")) {
            runCatching {
                Xp.hookAll(Xp.findClass(name, classLoader), "removeFromTransientContainer") { chain ->
                    val v = chain.thisObject as? View
                    if (v != null && !passTransient && heldTransients.containsKey(v) && !reAdding()) {
                        heldTransients[v] = true
                        null
                    } else {
                        // Being added back as a row: the stack takes it out of the transient views
                        // itself first, and held there, addView threw "already has a parent" and
                        // SystemUI went down (2026-09-26). It is the stack's row from here.
                        if (v != null) heldTransients.remove(v)
                        chain.proceed()
                    }
                }
            }.onFailure { Xp.w("MCMini: transient hold unavailable on $name: $it") }
        }
        // The spread's rows past the stack's pile: HyperOS hides them again on every frame of its
        // own (ExpandableNotificationRow.setVisibility), and shown back before each draw ~10 rows
        // flipped twice a frame - 1176 flips in 112 frames, the UI thread over its 8ms at 120Hz
        // and the motion read as 60fps (gfxinfo, 2026-10-26). Kept shown at the source instead.
        runCatching {
            Xp.hookAll(Xp.findClass("com.android.systemui.statusbar.notification.row.ExpandableNotificationRow",
                classLoader), "setVisibility") { chain ->
                val v = chain.thisObject as? View
                val clipping = v?.let { spreadNativeClips[it] }
                if (clipping != null && chain.args.firstOrNull() == View.INVISIBLE) {
                    // Retain an already animated row until its native hide has faded out.
                    clipping.nativeVisible = false
                    null
                } else if (v != null && chain.args.firstOrNull() == View.INVISIBLE && spreadForced.containsKey(v)) {
                    // What the stack wants, kept: it hides the rows past its list's end.
                    stackWantsHidden[v] = android.os.SystemClock.uptimeMillis()
                    null
                } else {
                    if (v != null && chain.args.firstOrNull() == View.VISIBLE) {
                        stackWantsHidden.remove(v)
                        clipping?.nativeVisible = true
                        // Hidden in the same call the stack shows it: a frame later it had been
                        // drawn once already (/1cc/ blinking, 2026-10-26).
                        spreadLateRow?.invoke(v)
                    }
                    chain.proceed()
                }
            }
        }.onFailure { Xp.w("MCMini: spread row visibility hold unavailable: $it") }
        // Keep native pile clips as destinations while our spread owns the row's geometry.
        // Letting them through during a spread, or restoring them only at its end, snapped
        // bottom cards between a full row and the native pile's small visible slice.
        for ((index, name) in listOf("setClipTopAmount", "setClipBottomAmount", "setExtClipBottomAmount").withIndex()) runCatching {
            val rowClass = Xp.findClass("com.android.systemui.statusbar.notification.row.ExpandableNotificationRow", classLoader)
            val owner = rowClass.getMethod(name, Int::class.javaPrimitiveType).declaringClass
            Xp.hookAll(owner, name) { chain ->
                val state = (chain.thisObject as? View)?.let { spreadNativeClips[it] }
                if (state != null && !spreadWritingClip) {
                    val amount = (chain.args.firstOrNull() as? Number)?.toInt() ?: 0
                    when (index) {
                        0 -> state.nativeTop = amount
                        1 -> state.nativeBottom = amount
                        else -> state.nativeExtBottom = amount
                    }
                    null
                } else chain.proceed()
            }
        }.onFailure { Xp.w("MCMini: spread clip hold unavailable ($name): $it") }
        MiniPlayerScene.install(classLoader)
        installCardMaterialHooks(classLoader)
        runCatching { installAodDim(classLoader) }
            .onFailure { Xp.w("MCMini: full-AOD dim unavailable: $it") }
        LockIslands.install(classLoader)
    }

    /** The spread's rows past the stack's pile, kept shown (MiniPlayerController.spreadCardsTo). */
    internal val spreadForced = java.util.WeakHashMap<View, Boolean>()
    /** Native hide requests remain valid until the stack explicitly shows the row again. */
    internal val stackWantsHidden = java.util.WeakHashMap<View, Long>()
    internal val spreadNativeClips = java.util.WeakHashMap<View, ColorOsSpreadClip>()
    internal var spreadWritingClip = false
    /** While a ColorOS opening hands over to the stack: a row it shows now is kept unseen. */
    internal var spreadLateRow: ((View) -> Unit)? = null

    /** Showing a row for our animation must not erase the stack's requested visibility. */
    internal fun showSpreadRow(row: View) {
        val hiddenAt = stackWantsHidden[row] ?: android.os.SystemClock.uptimeMillis()
        spreadForced[row] = true
        row.visibility = View.VISIBLE
        stackWantsHidden[row] = hiddenAt
    }

    /** Rows kept drawn as transient views, and whether the stack has tried to take each away. */
    private val heldTransients = java.util.WeakHashMap<View, Boolean>()
    private var passTransient = false

    /** [row] stays in the stack's transient views until [releaseTransient]. */
    internal fun holdTransient(row: View) {
        if (!heldTransients.containsKey(row)) heldTransients[row] = false
    }

    /**
     * Whether this removal is the pipeline adding the row back (ShadeViewDiffer attaching
     * children), not the stack's animation ending. Only asked for a held row, so rarely.
     */
    private fun reAdding(): Boolean = Throwable().stackTrace.any {
        it.methodName == "addChildAt" || it.methodName == "attachChildren" ||
            it.className.endsWith("ShadeViewDiffer") || it.methodName.startsWith("addContainerView")
    }

    /** [row] is a row in the stack again: nothing to take away, the stack moved it back itself. */
    internal fun forgetTransient(row: View) {
        heldTransients.remove(row)
    }

    /**
     * [row] is the stack's again: taken away now if the stack has already tried, or when its own
     * animation ends. Back in the stack as a row (re-added), there is nothing to take away.
     */
    internal fun releaseTransient(row: View) {
        val tried = heldTransients.remove(row) ?: return
        if (!tried) return
        passTransient = true
        try {
            Xp.callMethod(row, "removeFromTransientContainer")
        } catch (t: Throwable) {
            Xp.w("MCMini: transient release failed: $t")
        } finally {
            passTransient = false
        }
    }

    /**
     * Where the shortcut row was last seen, as a share of the window's height: the row's place
     * for a controller made with both shortcuts switched off (MiniPlayerController.rowCentreY).
     */
    @Volatile internal var rowCentreShare = Float.NaN

    /** `op fod`: a sensor rect to lay the row out against instead of the phone's; empty = none. */
    @Volatile internal var fodProbe: android.graphics.Rect? = null
    private var fodReadAt = 0L
    private var fodRead: android.graphics.Rect? = null

    /**
     * The under-display fingerprint sensor, in screen pixels, on a phone that has one with a
     * finger enrolled; null otherwise. Where it is low enough to meet the row of islands - an
     * optical sensor sits about as low as the torch and camera - the row goes above it: a swipe
     * across the islands began on the sensor, and the sensor took it (#66).
     *
     * SystemUI's own reading (MiuiGxzwUtils.getFodPosition: the vendor's
     * persist.vendor.sys.fp.fod.location.X_Y and size scaled to the screen as set). That answers
     * a default rect on a phone without the sensor, so ro.hardware.fp.fod is asked first.
     * Read again every few seconds at most: it is asked on every layout of the row.
     */
    internal fun fingerprintArea(context: Context): android.graphics.Rect? {
        fodProbe?.let { return it.takeUnless { r -> r.isEmpty } }
        val now = android.os.SystemClock.uptimeMillis()
        if (fodReadAt != 0L && now - fodReadAt < 5000L) return fodRead
        fodReadAt = now
        fodRead = runCatching { readFingerprintArea(context) }
            .onFailure { Xp.log("MCMini: fingerprint area unreadable: $it") }
            .getOrNull()
        return fodRead
    }

    private var fingerprintPlacementReadAt = 0L
    private var fingerprintPlacement: android.graphics.Rect? = null

    @JvmStatic fun notificationCompactingAvailable(context: Context): Boolean {
        val now = android.os.SystemClock.uptimeMillis()
        if (fingerprintPlacementReadAt == 0L || now - fingerprintPlacementReadAt >= 5000L) {
            fingerprintPlacementReadAt = now
            fingerprintPlacement = runCatching { readFingerprintArea(context, false) }.getOrNull()
        }
        val area = fingerprintPlacement ?: return false
        val high = live().firstNotNullOfOrNull { it.highFingerprint(area) } ?: run {
            // Before a controller is laid out, use the normal row's bottom-screen placement.
            val rowTop = context.resources.displayMetrics.heightPixels -
                80f * context.resources.displayMetrics.density
            NotificationPillPolicy.highSensor(area.bottom.toFloat(), rowTop)
        }
        return !high
    }

    /** For the app's Fingerprint settings: an in-display sensor, enrolled or not. */
    @JvmStatic fun hasFingerprintSensor(context: Context): Boolean =
        runCatching { readFingerprintArea(context, false) != null }.getOrDefault(false)

    private fun readFingerprintArea(context: Context, requireEnrolled: Boolean = true): android.graphics.Rect? {
        val props = Class.forName(listOf("android", "os", "SystemProperties").joinToString("."))
        val fod = props.getMethod("getBoolean", String::class.java, Boolean::class.javaPrimitiveType)
            .invoke(null, "ro.hardware.fp.fod", false) as Boolean
        if (!fod) return null
        // No finger enrolled, no print on the lock screen and nothing there to touch.
        // FingerprintManager by name: the SDK this builds against no longer has it.
        val enrolled = runCatching {
            context.getSystemService("fingerprint")
                ?.let { Xp.callMethod(it, "hasEnrolledFingerprints") as Boolean }
        }.getOrNull() ?: true
        if (requireEnrolled && !enrolled) return null
        val utils = Xp.findClass("com.miui.keyguard.biometrics.fod.MiuiGxzwUtils",
            loader ?: context.classLoader)
        val rect = utils.getMethod("getFodPosition", Context::class.java)
            .invoke(null, context) as android.graphics.Rect
        return android.graphics.Rect(rect).takeUnless { it.isEmpty }
    }

    /**
     * Bumped whenever the card is dressed differently; part of the pill's appearance key. Not on
     * every dressing: the OEM dresses the card again on every rebind with the same calls, and
     * each bump rebuilt the pill's material layer and refreshed the whole row (PR #15).
     */
    @Volatile internal var materialGeneration = 0
        private set

    /**
     * The pill's material key: the effect, then the generation after a '#'. The pill builds a
     * new layer only when the effect before the '#' changes (MiniPlayerMaterialState).
     */
    private var materialConfigRaw: String? = null
    private var materialConfigInitialized = false
    private var materialConfigBlur = false

    internal val materialStyleKey: String get() {
        val raw = prefs?.getString("config", null)
        if (!materialConfigInitialized || raw != materialConfigRaw) {
            materialConfigInitialized = true
            materialConfigRaw = raw
            materialConfigBlur = runCatching { JSONObject(raw.orEmpty())
                .optBoolean(MiniPlayerConfig.BACKGROUND_BLUR) }.getOrDefault(false)
        }
        return MiniPlayerMaterialState.styleKey(cardEffect, materialConfigBlur, materialGeneration)
    }
    /** The last recipe's values, for telling a new one from the same one again. */
    private var materialSignature: Any? = null
    private var materialRepeats = 0

    /** Effects run on the main thread only; this counts how deep inside one another they are. */
    private var effectDepth = 0

    /** One material call the card got, to be made again on the pill with the pill put in. */
    private class Recorded(val method: Method, val args: Array<Any?>, val viewAt: Int)

    /** The card's material as it was last dressed: its background, then every call in order. */
    @Volatile private var cardRecipe: List<Recorded>? = null
    @Volatile private var cardBackground: android.graphics.drawable.Drawable.ConstantState? = null
    private var recording: ArrayList<Recorded>? = null
    private var recordTarget: View? = null
    private var recordDepth = 0

    /**
     * The card's material, copied call for call. NotificationViewEffectHelper has eight media
     * card effects - plain, blur, blur on the keyguard, glass, glass on the keyguard, glass on a
     * light wallpaper, glass in the full-screen AOD - and the keyguard ones run the plain blur
     * inside themselves. Copying three of them by hand, the first version saw that inner blur
     * as the card's material and dressed the pill in the shade's dark one. So nothing is
     * copied by hand any more: while an effect dresses the lock screen's card, every material
     * call made on its media_bg is recorded, and the pill gets the same calls, in order.
     */
    private fun installCardMaterialHooks(classLoader: ClassLoader) {
        val effects = runCatching {
            val helper = Xp.findClass(
                "com.android.systemui.statusbar.notification.style.vieweffect.NotificationViewEffectHelper",
                classLoader)
            val field = helper.declaredFields.first { it.name == "mediaViewEffectsMap" }
            field.isAccessible = true
            (field.get(null) as Map<*, *>).values.filterNotNull().map { it.javaClass }.distinct()
        }.getOrElse {
            Xp.w("MCMini: effect map unavailable, naming the effects instead: $it")
            listOf("MediaViewNormalEffect", "MediaViewBlurEffect", "MediaViewBlurOnKeyguardEffect",
                "MediaViewGlassEffect", "MediaViewGlassOnKeyguardEffect",
                "MediaViewGlassOnKeyguardLightWallPaperEffect", "MediaViewGlassFullAodEffect")
                .mapNotNull { name -> runCatching { Xp.findClass(
                    "com.android.systemui.statusbar.notification.style.vieweffect.$name", classLoader)
                }.getOrNull() }
        }
        effects.forEach { cls ->
            runCatching {
                Xp.hookAll(cls, "apply") { chain ->
                    val target = chain.args.firstOrNull() as? View
                    val card = Main.miniPlayerMediaHeader()
                    val mine = effectDepth == 0 && target != null && (card == null || target === card)
                    if (mine) {
                        // The holder's own mediaBg, the view the effect dresses: looked up by
                        // name it was often not found yet, and Soft Glass was never recorded.
                        recordTarget = holderMediaBg(target) ?: Main.miniPlayerMediaBg(target)
                        recording = ArrayList()
                    }
                    effectDepth++
                    val result = try {
                        chain.proceed()
                    } finally {
                        effectDepth--
                    }
                    val recorded = recording
                    if (mine && recorded.isNullOrEmpty()) {
                        // An effect that made no material call on a card background - with no
                        // media card on the lock screen, one on another media view: kept, it
                        // replaced the card's recipe with nothing, and the pill, dressed again
                        // from it, went clear while the discs kept their glass (2026-09-25).
                        recording = null
                        recordTarget = null
                        if (emptyEffect != cls.simpleName) {
                            emptyEffect = cls.simpleName
                            Xp.log("MCMini: ${cls.simpleName} recorded no material calls; recipe kept")
                        }
                    } else if (mine) {
                        val bg = recordTarget
                        recording = null
                        recordTarget = null
                        // Only the keyguard's effects: the same card in the shade keeps its own.
                        if (bg != null && "Keyguard" in cls.simpleName) bg.post { mediaGlass(bg) }
                        else if (bg != null && glassCards.remove(bg)) SystemLiquidGlass.unwear(bg)
                        val signature = materialSignature(cls.name, recorded!!, bg?.background)
                        if (signature != materialSignature) {
                            materialSignature = signature
                            cardRecipe = recorded
                            cardBackground = bg?.background?.constantState
                            runCatching { keepRecipe(target.context, recorded, bg?.background) }
                                .onFailure { Xp.log("MCMini: recipe not kept: $it") }
                            if (cardEffect != cls.simpleName) Xp.log("MCMini: card material -> ${cls.simpleName}")
                            cardEffect = cls.simpleName
                            materialGeneration++
                            refresh()
                        } else materialRepeats++
                    }
                    result
                }
            }.onFailure { Xp.w("MCMini: ${cls.simpleName} hook unavailable: $it") }
        }
        // What the effects call on the card's background: record the outermost of them.
        listOf(
            "com.android.systemui.statusbar.notification.utils.NotificationUtil" to
                setOf("applyElementViewBlend"),
            "com.miui.systemui.util.MiGlassCompat" to setOf("setMiGlassBlurRadius",
                "setMiGlassCompat", "setMiGlassSdfMaxSizeCompat", "setMiViewMaterialTypeCompat"),
            "com.miui.systemui.util.MiBlurCompat" to setOf("addMiBackgroundBlendColorCompat",
                "clearMiBackgroundBlendColorCompat", "setBlurOutlineEnable", "setGlassOutlineEnable",
                "setMiBackgroundBlendColors", "setMiBackgroundBlendColors\$default",
                "setMiBackgroundBlendColorsNew\$default", "setMiBackgroundBlurModeCompat",
                "setMiBackgroundBlurRadiusCompat", "setMiBackgroundBlurScaleRatioCompat",
                "setMiSelfBlurTypeCompat", "setMiViewBlurModeCompat", "setPassWindowBlurEnabledCompat"),
        ).forEach { (className, names) ->
            runCatching {
                val cls = Xp.findClass(className, classLoader)
                cls.declaredMethods.filter {
                    it.name in names && java.lang.reflect.Modifier.isStatic(it.modifiers)
                        && it.parameterTypes.any { p -> View::class.java.isAssignableFrom(p) }
                }.forEach { m ->
                    m.isAccessible = true
                    Xp.api().hook(m).intercept { chain ->
                        val list = recording
                        val bg = recordTarget
                        if (list == null || bg == null || recordDepth > 0) return@intercept chain.proceed()
                        val args = chain.args.toTypedArray()
                        val at = args.indexOfFirst { it === bg }
                        if (at < 0) return@intercept chain.proceed()
                        recordDepth++
                        try {
                            chain.proceed()
                        } finally {
                            recordDepth--
                            // Copied: the OEM hands the same array to the next dressing, changed.
                            list.add(Recorded(m, Array(args.size) { i -> copyArray(args[i]) }, at))
                        }
                    }
                }
            }.onFailure { Xp.w("MCMini: material recorder on $className unavailable: $it") }
        }
    }

    private fun holderMediaBg(header: View): View? = runCatching {
        val holder = header.javaClass.getMethod("getMediaViewHolder").invoke(header) ?: return null
        var c: Class<*>? = holder.javaClass
        while (c != null) {
            c.declaredFields.firstOrNull { it.name == "mediaBg" }?.let {
                it.isAccessible = true
                return it.get(holder) as? View
            }
            c = c.superclass
        }
        null
    }.getOrNull()

    private fun copyArray(value: Any?): Any? = when (value) {
        is IntArray -> value.copyOf()
        is FloatArray -> value.copyOf()
        else -> value
    }

    /** A recipe's values: the effect, the background, and every call with its arguments. */
    private fun materialSignature(effect: String, calls: List<Recorded>,
                                  bg: android.graphics.drawable.Drawable?): Any {
        val background: Any? = when (bg) {
            null -> null
            is GradientDrawable -> listOf(bg.javaClass.name, bg.color?.defaultColor, bg.color?.isStateful,
                bg.cornerRadius, MiniPlayerMaterialState.snapshot(bg.cornerRadii), bg.shape,
                bg.gradientType, bg.orientation, MiniPlayerMaterialState.snapshot(bg.colors))
            is android.graphics.drawable.ColorDrawable -> listOf(bg.javaClass.name, bg.color)
            else -> bg.constantState ?: bg
        }
        return listOf(effect, background, calls.map { call ->
            listOf(call.method, call.viewAt, call.args.mapIndexed { i, arg ->
                if (i == call.viewAt || arg is Context) null else MiniPlayerMaterialState.snapshot(arg)
            })
        })
    }

    // ---- the card's recipe, kept

    /**
     * The recipe is recorded only when the lock screen dresses a media card, and it lived in
     * memory: after SystemUI restarted with no music, there was no card to record from and the
     * row of notification islands was a flat grey fill until music played (2026-09-25). It is
     * kept in SystemUI's own preferences now, call by call - class, method, parameter types and
     * the plain values - and read back the first time a pill is dressed without one.
     */
    private const val RECIPE_KEY = "card_recipe_v1"

    /** The lock screen card's MiGlass values out of dark mode (Xiaomi 17 Pro, HyperOS 2). */
    private val COLOROS_GLASS = floatArrayOf(0f, 2f, .3f, .4f, .15f, 1.4f, .08f, .2f, .6f, 1f, .03f,
        1f, 1f, 1f, .15f, .15f, .4f, 1.2f, 1f, 72f, 3.8f, 80f, 1000f, 1f, .8f, -.4f, .6f, -.8f,
        1.3f, .6f, .8f, 1.15f, 3f, 2.4f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f)
    /** The lock screen card's blend colours out of dark mode, for the ColorOS capsule. */
    @Volatile private var colorOsBlend: IntArray? = null
    private var recipeLoaded = false

    private fun keepRecipe(context: Context, list: List<Recorded>, bg: android.graphics.drawable.Drawable?) {
        val calls = org.json.JSONArray()
        for (r in list) {
            val args = org.json.JSONArray()
            r.args.forEachIndexed { i, a ->
                args.put(when {
                    i == r.viewAt -> JSONObject().put("t", "view")
                    a == null -> JSONObject().put("t", "null")
                    a is Int -> JSONObject().put("t", "i").put("x", a)
                    a is Long -> JSONObject().put("t", "l").put("x", a)
                    a is Float -> JSONObject().put("t", "f").put("x", a.toDouble())
                    a is Double -> JSONObject().put("t", "d").put("x", a)
                    a is Boolean -> JSONObject().put("t", "b").put("x", a)
                    a is String -> JSONObject().put("t", "s").put("x", a)
                    a is IntArray -> JSONObject().put("t", "ia").put("x", org.json.JSONArray(a.toList()))
                    a is FloatArray -> JSONObject().put("t", "fa")
                        .put("x", org.json.JSONArray(a.map { it.toDouble() }))
                    a is Context -> JSONObject().put("t", "ctx")
                    // Anything else cannot be written down: the recipe is not kept at all.
                    else -> error("argument ${a.javaClass.name} of ${r.method.name}")
                })
            }
            calls.put(JSONObject()
                .put("c", r.method.declaringClass.name)
                .put("m", r.method.name)
                .put("p", org.json.JSONArray(r.method.parameterTypes.map { it.name }))
                .put("v", r.viewAt)
                .put("a", args))
        }
        val kept = JSONObject().put("calls", calls)
        when (bg) {
            is GradientDrawable -> kept.put("bg", JSONObject()
                .put("t", "gradient")
                .put("color", bg.color?.defaultColor ?: 0)
                .put("radius", bg.cornerRadius.toDouble()))
            is android.graphics.drawable.ColorDrawable -> kept.put("bg", JSONObject()
                .put("t", "color").put("color", bg.color))
        }
        val text = kept.toString()
        val p = prefs(context)
        if (p.getString(RECIPE_KEY, null) != text) p.edit().putString(RECIPE_KEY, text).apply()
    }

    /** The recipe kept from an earlier dressing, when none has been recorded since SystemUI started. */
    private fun loadRecipe(context: Context, classLoader: ClassLoader) {
        if (recipeLoaded || cardRecipe != null) return
        recipeLoaded = true
        runCatching {
            val text = prefs(context).getString(RECIPE_KEY, null) ?: return
            val kept = JSONObject(text)
            val calls = kept.getJSONArray("calls")
            val list = ArrayList<Recorded>()
            fun type(name: String): Class<*> = when (name) {
                "int" -> Int::class.javaPrimitiveType!!
                "long" -> Long::class.javaPrimitiveType!!
                "float" -> Float::class.javaPrimitiveType!!
                "double" -> Double::class.javaPrimitiveType!!
                "boolean" -> Boolean::class.javaPrimitiveType!!
                else -> Class.forName(name, false, classLoader)
            }
            for (i in 0 until calls.length()) {
                val c = calls.getJSONObject(i)
                val params = c.getJSONArray("p")
                val types = Array(params.length()) { type(params.getString(it)) }
                val method = Class.forName(c.getString("c"), false, classLoader)
                    .getDeclaredMethod(c.getString("m"), *types).apply { isAccessible = true }
                val a = c.getJSONArray("a")
                val args = Array<Any?>(a.length()) { j ->
                    val o = a.getJSONObject(j)
                    when (o.getString("t")) {
                        "view", "null" -> null
                        "i" -> o.getInt("x")
                        "l" -> o.getLong("x")
                        "f" -> o.getDouble("x").toFloat()
                        "d" -> o.getDouble("x")
                        "b" -> o.getBoolean("x")
                        "s" -> o.getString("x")
                        "ia" -> o.getJSONArray("x").let { x -> IntArray(x.length()) { x.getInt(it) } }
                        "fa" -> o.getJSONArray("x").let { x -> FloatArray(x.length()) { x.getDouble(it).toFloat() } }
                        "ctx" -> context
                        else -> error("argument type ${o.getString("t")}")
                    }
                }
                list.add(Recorded(method, args, c.getInt("v")))
            }
            kept.optJSONObject("bg")?.let { bg ->
                cardBackground = when (bg.getString("t")) {
                    "gradient" -> GradientDrawable().apply {
                        setColor(bg.getInt("color"))
                        cornerRadius = bg.getDouble("radius").toFloat()
                    }.constantState
                    "color" -> android.graphics.drawable.ColorDrawable(bg.getInt("color")).constantState
                    else -> null
                }
            }
            cardRecipe = list
            cardEffect = "kept"
            Xp.log("MCMini: card recipe read back from preferences (${list.size} calls)")
        }.onFailure { Xp.log("MCMini: kept recipe unusable: $it") }
    }

    // ---- the full-screen AOD's dim, as the card takes it

    /**
     * Into the full-screen AOD the media card darkens - and the pill, the small island and the
     * discs, dressed in the card's material, did not (2026-09-26). The dim is not an alpha and
     * not an effect: NotifiFullAodController runs a "fullAod" fraction and hands every listener,
     * each frame, blend colours and glass parameters eased between the keyguard's and the AOD's
     * (notification_glass_params_on_keyguard -> _full_aod); the card's own listener
     * (MiuiMediaViewControllerImpl.mediaFullAodListener) puts them on its media_bg with
     * applyElementViewBlend and setMiGlassCompat. That happens outside any effect's apply, so
     * the recipe recorder never sees it. A listener of our own takes the same frames and puts
     * them on every view material() dressed, the way the card's does; once the wake's run is
     * over, each is dressed from the recipe again.
     */
    private val dressedViews: MutableSet<ImageView> =
        java.util.Collections.newSetFromMap(java.util.WeakHashMap())

    /** The last frame's arguments while the AOD's colours are on the views; null otherwise. */
    private var aodDimArgs: Array<Any?>? = null

    /**
     * The last frame as the views take it: the card's own blend and glass eased toward the AOD's
     * by the frame's depth ([dimDepth]). Null to put the frame's own values on as they come.
     */
    private var aodDimLook: Pair<IntArray, FloatArray?>? = null
    private var aodDimDepth = -1f

    /**
     * A frame with the background blur off put the AOD's own flat item background on a view:
     * nothing eases that back, so the wake has to dress it again however deep the run ended.
     */
    private var aodDimFlat = false
    private var aodController: WeakReference<Any>? = null
    private var aodDimFrames = 0
    private var blendMethod: Method? = null
    private var glassMethod: Method? = null
    private var blurOpenedMethod: Method? = null
    private val aodDimHandler by lazy { android.os.Handler(android.os.Looper.getMainLooper()) }
    private val aodDimSettle = Runnable { settleAodDim() }

    private fun installAodDim(classLoader: ClassLoader) {
        val controller = Xp.findClass(
            "com.android.systemui.statusbar.notification.fullaod.NotifiFullAodController", classLoader)
        val listener = Xp.findClass(
            "com.android.systemui.statusbar.notification.fullaod.INotifiFullAodListener", classLoader)
        blendMethod = Xp.findClass("com.android.systemui.statusbar.notification.utils.NotificationUtil",
            classLoader).declaredMethods.first { it.name == "applyElementViewBlend" && it.parameterTypes.size == 5 }
            .apply { isAccessible = true }
        glassMethod = Xp.findClass("com.miui.systemui.util.MiGlassCompat", classLoader)
            .getDeclaredMethod("setMiGlassCompat", View::class.java, FloatArray::class.java)
            .apply { isAccessible = true }
        blurOpenedMethod = runCatching {
            Xp.findClass("com.miui.systemui.notification.MiuiBaseNotifUtil", classLoader)
                .getDeclaredMethod("isBackgroundBlurOpened", Context::class.java).apply { isAccessible = true }
        }.getOrNull()
        val add = controller.getDeclaredMethod("addCallback", listener).apply { isAccessible = true }
        val ours = java.lang.reflect.Proxy.newProxyInstance(classLoader, arrayOf(listener)) { self, m, args ->
            when (m.name) {
                "updateFullAodAnimState" -> { runCatching { onAodDim(args!!) }; null }
                "completeFullAodAnim" -> { dimNote("complete"); runCatching { settleAodDim() }; null }
                "onFullAodChange" -> { dimNote("change dark=${args?.getOrNull(0)} glass=${args?.getOrNull(1)}"); null }
                "hashCode" -> System.identityHashCode(self)
                "equals" -> self === args?.firstOrNull()
                "toString" -> "MusicCover full-AOD dim"
                else -> null
            }
        }
        // The controller is SystemUI's own singleton; the first listener it takes brings us in.
        var added = false
        Xp.hookAll(controller, "addCallback") { chain ->
            val result = chain.proceed()
            aodController = WeakReference(chain.thisObject)
            if (!added) {
                added = true
                runCatching { add.invoke(chain.thisObject, ours) }
                    .onFailure { Xp.log("MCMini: full-AOD listener not added: $it") }
            }
            result
        }
    }

    private fun onAodDim(args: Array<Any?>) {
        aodDimArgs = args
        aodDimFrames++
        val depth = runCatching { dimDepth(args) }.getOrNull()
        aodDimDepth = depth ?: -1f
        aodDimLook = depth?.let { d -> runCatching { dimLook(d) }.getOrNull() }
        run { for (view in dressedViews.strongCopy()) dimView(view, args) }
        dimNote("frame ${Integer.toHexString(args[4] as Int)} ta=${"%.2f".format(args[13] as Float)} " +
            "d=${depth?.let { "%.2f".format(it) } ?: "?"}${if (aodDimLook == null) " raw" else ""}")
        // The run ends in completeFullAodAnim; should it be cut short, the last frame settles it.
        aodDimHandler.removeCallbacks(aodDimSettle)
        aodDimHandler.postDelayed(aodDimSettle, AOD_DIM_SETTLE_MS)
    }

    /** One frame of the AOD's colours on one view, as the card's listener puts them on its media_bg. */
    private fun dimView(view: ImageView, args: Array<Any?>) {
        if (!view.isAttachedToWindow) return
        // The custom backdrop owns its tint and rendering mode, including during style resets.
        // Replaying the OEM AOD glass recipe here can turn its Gaussian blur into a flat fill.
        if (configuredBackdropViews.containsKey(view)) return
        val ctx = view.context
        val blurOpened = blurOpenedMethod?.let { runCatching { it.invoke(null, ctx) as Boolean }.getOrNull() } ?: true
        runCatching {
            if (blurOpened) {
                val look = aodDimLook
                val colours = look?.first ?: IntArray(6) { args[4 + it] as Int }
                blendMethod?.invoke(null, ctx, view, false, colours, false)
                val params = if (look != null) look.second ?: args[10] as? FloatArray else args[10] as? FloatArray
                if (args[12] == true && params != null) glassMethod?.invoke(null, view, params)
            } else {
                val id = ctx.resources.getIdentifier("notification_media_fullaod_item_bg", "drawable",
                    "com.android.systemui")
                val bg = (if (id == 0) null else ctx.getDrawable(id)) as? GradientDrawable ?: return
                bg.mutate()
                bg.setColor(args[2] as Int)
                view.background = bg
                aodDimFlat = true
            }
        }
    }

    /**
     * How far into the AOD's look a frame is, 0 the lock screen's and 1 the AOD's: where its
     * glass parameters stand between the controller's two sets (mGlassParamsOnKeyguard ->
     * mGlassParamsFullAod), whichever way the run goes and for a reset's single frame alike.
     *
     * The frames' own colours end the wake on the focus rows' keyguard blend (ffa0a0a0), not the
     * card's (ff7a7a7a): the pill eased out of the AOD toward one and was dressed back to the
     * other on complete - undimmed, then a second change (2026-09-26, `dimlog`). The depth puts
     * the pill's own material at 0, so neither end of a run jumps.
     */
    private fun dimDepth(args: Array<Any?>): Float? {
        val c = aodController?.get() ?: return null
        val k = Xp.getObjectField(c, "mGlassParamsOnKeyguard") as? FloatArray ?: return null
        val a = Xp.getObjectField(c, "mGlassParamsFullAod") as? FloatArray ?: return null
        val p = args[10] as? FloatArray ?: return null
        if (k.size != a.size || p.size != k.size) return null
        var num = 0.0
        var den = 0.0
        for (i in k.indices) {
            val span = (a[i] - k[i]).toDouble()
            num += (p[i] - k[i]) * span
            den += span * span
        }
        if (den < 1e-9) return null
        return (num / den).toFloat().coerceIn(0f, 1f)
    }

    /**
     * The card's recorded blend and glass eased toward the AOD's by [depth]. The AOD's colours
     * are the controller's focus list's AOD side (mFocusNotifiColorList: origin, target pairs;
     * the target is the AOD's on the way in, the origin on the way out), the ones the card's
     * listener puts on; the blend modes stay the card's.
     */
    private fun dimLook(depth: Float): Pair<IntArray, FloatArray?>? {
        val recipe = cardRecipe ?: return null
        val blend = recipe.firstOrNull { it.method.name == "applyElementViewBlend" }
            ?.args?.firstOrNull { it is IntArray } as? IntArray ?: return null
        if (blend.size != 6) return null
        // The ColorOS capsule eases from its own light look, or the AOD's way out ended on the dark one.
        val light = colorOsStyle()
        val day = colorOsBlend.takeIf { light }
        val c = aodController?.get() ?: return null
        val list = Xp.getObjectField(c, "mFocusNotifiColorList") as? IntArray ?: return null
        if (list.size != 6) return null
        val into = c.javaClass.getField("mEnableFullAod").getBoolean(null)
        val evaluator = android.animation.ArgbEvaluator()
        val colours = blend.copyOf()
        for (j in 0 until 3) {
            val aod = list[2 * j + if (into) 1 else 0]
            colours[2 * j] = evaluator.evaluate(depth, day?.get(j) ?: blend[2 * j], aod) as Int
        }
        val cardGlass = if (light) COLOROS_GLASS else recipe.lastOrNull { it.method.name == "setMiGlassCompat" }
            ?.args?.firstOrNull { it is FloatArray } as? FloatArray
        val aodGlass = Xp.getObjectField(c, "mGlassParamsFullAod") as? FloatArray
        val glass = if (cardGlass != null && aodGlass != null && cardGlass.size == aodGlass.size)
            FloatArray(cardGlass.size) { cardGlass[it] + (aodGlass[it] - cardGlass[it]) * depth }
        else null
        return colours to glass
    }

    /** Out of the AOD for good: every view back to the card's recipe. In the AOD, left as it is. */
    private fun settleAodDim() {
        aodDimHandler.removeCallbacks(aodDimSettle)
        if (aodDimArgs == null || MiniPlayerScene.aodActive) {
            dimNote("settle skipped: ${if (aodDimArgs == null) "not dim" else "in AOD"}")
            return
        }
        aodDimArgs = null
        // Eased all the way back to the card's own material: already dressed as it, and a
        // dressing again only risks a change on a pill that should not change.
        // The views out of their window missed the frames: those are dressed when they return.
        val home = aodDimLook != null && aodDimDepth in 0f..0.01f && !aodDimFlat
        aodDimLook = null
        aodDimFlat = false
        val cl = loader ?: return
        var later = 0
        for (view in dressedViews.strongCopy()) {
            if (view.isAttachedToWindow) {
                if (!home) material(view, cl)
            } else {
                // Out of its window now, dimmed while it was in: dressed again when it comes
                // back, or it came back dark on a lit screen with nothing left to undo it.
                later++
                view.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                    override fun onViewAttachedToWindow(v: View) {
                        v.removeOnAttachStateChangeListener(this)
                        if (aodDimArgs == null) {
                            material(view, cl)
                            dimNote("redressed on attach")
                        }
                    }
                    override fun onViewDetachedFromWindow(v: View) {}
                })
            }
        }
        dimNote("settle: ${if (home) "at the card's own look" else "redressed"}, $later out of window")
    }

    /**
     * The doze is over (MiniPlayerScene). The wake's run of the fraction brings the colours back
     * and ends in settleAodDim; a wake with no run would leave the views dark on a lit screen.
     */
    fun aodEnded() {
        dimNote("aod ended, ${if (aodDimArgs == null) "not dim" else "dim"}")
        if (aodDimArgs == null) return
        aodDimHandler.removeCallbacks(aodDimSettle)
        aodDimHandler.postDelayed(aodDimSettle, AOD_DIM_WAKE_MS)
    }

    /** For `op mini`. */
    private fun describeAodDim(): String = "aodDim=${if (aodDimArgs != null) "on" else "off"}/$aodDimFrames" +
        " dimlog=[${synchronized(dimLog) { dimLog.joinToString(" ; ") }}]"

    /**
     * The dim's events for `op mini`, uptime ms: the listener's frames (the blend's first colour,
     * the rows' transitionAlpha), complete, the OEM's style change, the doze's end, the settle -
     * each with how the widest dressed view (the pill) is seen: its alpha down from the root.
     */
    private val dimLog = ArrayDeque<String>()

    private fun dimNote(what: String) {
        val pill = dressedViews.strongCopy().filter { it.isAttachedToWindow }.maxByOrNull { it.width }
        var seen = 1f
        var v: View? = pill
        while (v != null) {
            seen *= v.alpha * v.transitionAlpha
            v = v.parent as? View
        }
        val line = "${android.os.SystemClock.uptimeMillis() % 100000} $what aod=${MiniPlayerScene.aodActive} " +
            "seen=${if (pill == null) "-" else "%.2f".format(seen)}"
        synchronized(dimLog) {
            dimLog.addLast(line)
            while (dimLog.size > 120) dimLog.removeFirst()
        }
    }

    /** Which effect dressed the card last, for the log and `op mini`. */
    @Volatile private var cardEffect = "none"

    /** The last effect whose empty recording was thrown away, for `op mini`. */
    @Volatile private var emptyEffect = "none"

    /**
     * A tablet has no shortcut row (like a MIX Fold), and may never build one: the keyguard
     * coming up is the pill's cue there instead. Phones keep waiting for addShortcutViews.
     */
    // A tablet's stack ends at the indication area's top less 8dp (nsslLockYPosition), 127px over
    // the pill against 74px under it; with the pill up the end moves down to even the two out, for
    // the big cover (the user, 2026-12-07). Kept with the screen height it was worked out for.
    private var indicationTop: WeakReference<Any>? = null
    private var nativeIndicationTop = 0
    private var indicationScreenH = 0
    @Volatile private var wantedIndicationTop = -1
    @Volatile private var wantedScreenH = 0

    /** KeyguardBottomAreaInjector writes its indication top from these three: each is followed. */
    @JvmStatic fun hookTabletStackEnd(cl: ClassLoader) {
        val p = "com.android.keyguard.injector.KeyguardBottomAreaInjector"
        for ((cls, method) in listOf("\$1" to "onConfigChanged",
                "\$indicationAreaOnLayoutChangeListener\$1" to "onLayoutChange", "\$setView\$2\$1" to "run")) {
            runCatching {
                Xp.hookAll(Xp.findClass(p + cls, cl), method) { chain ->
                    val result = chain.proceed()
                    runCatching {
                        val injector = Xp.getObjectField(chain.thisObject, "this\$0")
                        val flow = Xp.getObjectField(injector, "_indicationAreaTop")
                        nativeIndicationTop = Xp.callMethod(flow, "getValue") as Int
                        indicationScreenH = (Xp.getObjectField(injector, "mIndicationArea") as? View)?.rootView?.height ?: 0
                        indicationTop = WeakReference(flow)
                        pushStackEnd()
                    }.onFailure { Xp.w("MCMini: stack end: $it") }
                    result
                }
            }.onFailure { Xp.w("MCMini: no tablet stack end at $cls: $it") }
        }
    }

    private var stackLimit = Int.MAX_VALUE
    private var capsuleLimit = Int.MAX_VALUE

    /** The stack ends at [end] (screen px) at the lowest, for the widget row under it; null lifts the limit. */
    internal fun limitStackEnd(end: Int?, res: android.content.res.Resources) {
        stackLimit = if (end == null) Int.MAX_VALUE else end + stackEndPadding(res)
        pushStackEnd()
    }

    /** The same for a capsule lifted off the fingerprint sensor: the player goes above it (report 30). */
    internal fun limitStackEndAboveCapsule(end: Int?, res: android.content.res.Resources) {
        val limit = if (end == null) Int.MAX_VALUE else end + stackEndPadding(res)
        if (limit == capsuleLimit) return
        capsuleLimit = limit
        pushStackEnd()
    }

    /** What SystemUI takes off the indication area's top to get the stack's end. */
    internal fun stackEndPadding(res: android.content.res.Resources): Int =
        res.getIdentifier("miui_keyguard_all_in_one_nssl_lock_y_padding", "dimen", "com.android.systemui")
            .takeIf { it != 0 }?.let(res::getDimensionPixelSize) ?: 0

    internal fun wantStackEnd(top: Int, screenH: Int) {
        if (top == wantedIndicationTop && screenH == wantedScreenH) return
        wantedIndicationTop = top
        wantedScreenH = screenH
        Xp.log("MCMini: stack end wanted $top for screen $screenH (have $indicationScreenH)")
        pushStackEnd()
    }

    private fun pushStackEnd() {
        val flow = indicationTop?.get() ?: return
        val wanted = wantedIndicationTop
        // Only lower, and only in the orientation it was worked out for: a rotation recomputes it.
        val end = if (wantedScreenH == indicationScreenH && wanted > nativeIndicationTop) wanted else nativeIndicationTop
        val top = minOf(end, stackLimit, capsuleLimit)
        if (Xp.callMethod(flow, "getValue") != top) {
            Xp.callMethod(flow, "setValue", top)
            Xp.log("MCMini: stack end at $top (native $nativeIndicationTop, screen $indicationScreenH)")
        }
    }

    @JvmStatic fun onKeyguardAttached(clock: View) {
        if (clock.resources.configuration.smallestScreenWidthDp >= 600) {
            scheduleInstall(clock.rootView, null)
        }
    }

    /**
     * A tablet's stand-ins for the buttons: two GONE views in the empty keyguard_shortcut_container,
     * read by the controller as both buttons switched off (the pill centred above the navigation
     * bar), and faded with the bottom area as real buttons would be.
     */
    private fun tabletAnchors(root: View): Pair<View, View>? {
        if (root.resources.configuration.smallestScreenWidthDp < 600) return null
        fun find(name: String) = root.resources.getIdentifier(name, "id", "com.android.systemui")
            .takeIf { it != 0 }?.let { root.findViewById<ViewGroup>(it) }
        val parent = find("keyguard_shortcut_container") ?: find("keyguard_root_view") ?: return null
        fun anchor(side: String): View = parent.findViewWithTag("hmc_tablet_$side")
            ?: View(parent.context).also {
                it.tag = "hmc_tablet_$side"
                it.id = View.generateViewId() // ConstraintSet.clone throws on a child without one
                it.visibility = View.GONE
                parent.addView(it, ViewGroup.LayoutParams(0, 0))
            }
        return anchor("left") to anchor("right")
    }

    /** The shortcut row has just been built: the pill goes between its two buttons. */
    private fun scheduleInstall(root: View, shortcutController: Any?) {
        lastRoot = WeakReference(root)
        lastShortcutController = shortcutController?.let(::WeakReference)
        fun doInstall() = runCatching { attach(root, shortcutController) }
            .onFailure { Xp.w("MCMini: attach failed: $it") }
        doInstall()
        root.post { doInstall() }
        root.postDelayed({ doInstall() }, 250L)
    }

    private fun attach(root: View, shortcutController: Any?) {
        val config = JSONObject(configJson(root.context))
        val host = root.rootView as? ViewGroup ?: return
        val old = synchronized(controllers) { controllers[host] }
        if (!config.getBoolean(MiniPlayerConfig.ENABLED)) {
            old?.controller?.destroy()
            synchronized(controllers) { controllers.remove(host) }
            return
        }
        val (left, right) = resolveShortcuts(shortcutController) ?: findShortcuts(root)
            ?: tabletAnchors(root) ?: return
        if (left === right) return
        if (old != null && old.left === left && old.right === right) {
            old.controller.refresh()
            return
        }
        old?.controller?.destroy()
        val controller = MiniPlayerController(host, left, right, prefs(root.context),
            loader ?: root.context.classLoader)
        Xp.d("MCMini: shortcuts ${describeShortcut(left)} / ${describeShortcut(right)} in ${host.width}x${host.height}")
        synchronized(controllers) { controllers[host] = Held(left, right, controller) }
        host.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) = Unit
            override fun onViewDetachedFromWindow(v: View) {
                synchronized(controllers) {
                    if (controllers[host]?.controller === controller) controllers.remove(host)
                }
                controller.destroy()
                host.removeOnAttachStateChangeListener(this)
            }
        })
    }

    private fun describeShortcut(v: View): String {
        val at = IntArray(2).also(v::getLocationInWindow)
        return "@${Integer.toHexString(System.identityHashCode(v))}" +
            "(${at[0]},${at[1]} ${v.width}x${v.height} attached=${v.isAttachedToWindow} shown=${v.isShown})"
    }

    /** The pill's buttons were dropped (MIX Flip 2, closed or opened): it moves to the shown pair. */
    fun recheckShortcuts(host: ViewGroup) {
        val held = synchronized(controllers) { controllers[host] } ?: return
        val live = findShortcuts(host) ?: return
        if (live.first === held.left && live.second === held.right) return
        if (!live.first.isShown || !live.second.isShown) return
        Xp.d("MCMini: shortcuts gone (${describeShortcut(held.left)}), moving to the live pair")
        held.controller.destroy()
        synchronized(controllers) { controllers.remove(host) }
        runCatching { attach(host, null) }.onFailure { Xp.w("MCMini: re-attach failed: $it") }
    }

    private fun resolveShortcuts(controller: Any?): Pair<View, View>? = runCatching {
        val method = controller?.javaClass?.methods?.firstOrNull {
            it.name == "onSystemUIAction\$1" && it.parameterCount == 2
        } ?: return@runCatching null
        fun get(left: Boolean): View? = method.invoke(controller,
            android.os.Bundle().apply { putBoolean("isLeftShortcutView", left) },
            "getShortcutView") as? View
        val left = get(true) ?: return@runCatching null
        val right = get(false) ?: return@runCatching null
        left to right
    }.getOrNull()

    private fun findShortcuts(root: View): Pair<View, View>? {
        var left: View? = null
        var right: View? = null
        fun visit(view: View) {
            val name = runCatching { view.resources.getResourceEntryName(view.id) }.getOrNull()
            // A tree holding two rows (a foldable's cover screen layout beside the main one)
            // gives the one on screen.
            if (name == "shortcut_view_left_layout" && left?.isShown != true) left = view
            if (name == "shortcut_view_right_layout" && right?.isShown != true) right = view
            if (view is ViewGroup) for (i in 0 until view.childCount) visit(view.getChildAt(i))
        }
        visit(root)
        val l = left ?: return null
        val r = right ?: return null
        return l to r
    }

    @JvmStatic fun wantsNativeArtworkGesture(): Boolean =
        synchronized(controllers) { controllers.values.any { it.controller.wantsNativeArtworkGesture() } }

    /**
     * The card can be swiped down into the pill: when it is up by choice,
     * and in the cover or lyrics - where the card stands in for the pill - whenever the pill
     * is what the lock screen goes back to.
     */
    @JvmStatic fun wantsNativeCardSwipe(): Boolean = live().any { it.wantsCardSwipe() }

    /**
     * The lock screen's notifications are the row's islands: a pull down on the media card
     * brings their rows home into the row with it, so it is not the stack's to fold them away.
     */
    @JvmStatic fun islandsTakeRows(): Boolean = live().any { it.takesRows() }

    /** Only the pill opens the notifications: HyperOS's own swipe on the folded stack is off. */
    @JvmStatic fun pillOnlyNotifications(): Boolean = live().any { it.pillOnlyNotifications() }

    /** The pill is what the lock screen returns to, without starting a morph of its own. */
    @JvmStatic fun preferMini() = live().forEach { it.preferMini() }

    /**
     * The card was swiped down out of the cover or the lyrics. The next swipe up on the pill
     * goes back there rather than to the plain card - which of the two is the entry's own
     * question (LockLyrics.willAttachOnEntry keeps a two-finger dismissal), so it lands where
     * the swipe down left from. Forgotten on unlocking and with the session.
     */
    @Volatile private var restoreScene = false

    /** The scene left was the player alone: pulled back up, it is that page again, not the cover. */
    @Volatile private var restorePlayer = false

    @JvmStatic fun rememberScene() {
        restoreScene = true
        restorePlayer = LockLyrics.playerChosen()
    }

    @JvmStatic fun forgetRestoreScene() {
        restoreScene = false
        restorePlayer = false
    }

    internal fun restoreScenePending(): Boolean = restoreScene

    internal fun takeRestoreScene(): Boolean = (restoreScene && Main.sLockCover).also {
        if (it && restorePlayer) LockLyrics.setPlayerChosen(true)
        restoreScene = false
        restorePlayer = false
    }

    private var routed: WeakReference<MiniPlayerView>? = null

    /**
     * Hands a whole gesture that starts on the pill to the pill and to nothing else. The pill's
     * own requestDisallowInterceptTouchEvent could not stop swipe-to-unlock, which the keyguard
     * decides above the view tree; this runs from the shade window's dispatch, before it.
     */
    @JvmStatic fun routeTouch(ev: MotionEvent): Boolean { android.os.Trace.beginSection("MC t.route"); try {
        val action = ev.actionMasked
        // Native hands-up can fold the list inside dispatch, before onScrollTouch returns.
        stackForProbe()?.let { noteStackSwipe(ev, it) }
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) releasePress()
        lockPull = when (action) {
            MotionEvent.ACTION_MOVE -> ev.rawY - routedY
            else -> 0f
        }
        if (action == MotionEvent.ACTION_DOWN) {
            // A replacement DOWN can arrive without the preceding pull's UP/CANCEL (for
            // example after the input stream is interrupted). Do not leave its finger held.
            if (routedNote) routedOwner?.cancelAbandonedColorOsPull()
            routedX = ev.rawX
            routedY = ev.rawY
            routedDrag = false
            routedSwiped = false
            routedMorph = false
            routedPullRefused = false
            // What the last gesture was, in case it never reached its UP or CANCEL here.
            routedOwner?.stopAnticipating()
            routedIsland = false
            routedNote = false
            routedOwner = null
            routedTracker?.recycle()
            routedTracker = null
            // A morph still moving on its own is taken hold of where it is: a pull, a let-go and
            // a pull again, as often as the finger likes - it used to shut touches off until it
            // had settled, and a finger landing on it meanwhile went to swipe-to-unlock.
            val catcher = live().firstOrNull { it.catchableAt(ev.rawX, ev.rawY) }
            routed = catcher?.pill()?.let(::WeakReference)
            if (catcher != null && routed != null) {
                if (catchDrag(catcher, ev)) {
                    routedTracker = VelocityTracker.obtain()
                    routedDrag = true
                    routedMorph = true
                } else routed = null
            }
            if (routed == null) {
                routed = live().firstNotNullOfOrNull { it.touchTarget(ev.rawX, ev.rawY) }
                    ?.let(::WeakReference)
                routedTracker = if (routed != null) VelocityTracker.obtain() else null
                // A pill still springing home is held where it is, and pulled on from there.
                routed?.get()?.let { pill ->
                    pill.holdNudge()
                    routedBaseX = pill.nudgeX
                    routedBaseY = pill.nudgeY
                }
            }
            // The finger swells what it is on: the pill, or the torch or camera's disc - whose
            // button still takes the touch itself.
            releasePress()
            val pill = routed?.get()
            val pillOwner = pill?.let { p -> live().firstOrNull { it.pill() === p } }
            routedSmall = pillOwner?.smallIslandAt(ev.rawX, ev.rawY) == true
            if (routedSmall && pillOwner != null && !routedMorph) {
                // Taken where it is, the pill's nudge left alone.
                pill.springNudgeBack(0f, 0f)
                pillOwner.holdSmallNudge()
                pillOwner.smallNudgeNow.let { (x, y) -> routedBaseX = x; routedBaseY = y }
            }
            val hit = if (pill != null) pillOwner?.let { it to if (routedSmall) PRESS_SMALL else PRESS_PILL }
                else live().firstNotNullOfOrNull { c -> c.discAt(ev.rawX, ev.rawY)?.let { c to it } }
            hit?.let { (owner, side) ->
                owner.press(side, true)
                pressed = WeakReference(owner)
                pressedSide = side
            }
            noteTouch("down ${ev.rawX.toInt()},${ev.rawY.toInt()} pill=${pill != null} " +
                "small=$routedSmall caught=$routedMorph disc=${hit?.second}" +
                (pillOwner?.smallProbe(ev.rawX, ev.rawY)?.let { " [$it]" } ?: ""))
        }
        // A drag on the lock screen itself - the swipe up to the PIN pad - is the lock screen
        // leaving: the buttons held through the wake are let go so they fade with it.
        if (routed?.get() == null && action == MotionEvent.ACTION_MOVE && !routedSwiped) {
            val dx = ev.rawX - routedX
            val dy = ev.rawY - routedY
            routedSwiped = live().map { it.letGoOnDrag(dx, dy) }.any { it }
        }
        val target = routed?.get() ?: return false
        routedTracker?.addMovement(ev)
        val dx = ev.rawX - routedX
        val dy = ev.rawY - routedY
        val d = target.resources.displayMetrics.density
        if (!routedDrag) {
            val slop = ViewConfiguration.get(target.context).scaledTouchSlop
            if (action == MotionEvent.ACTION_MOVE && kotlin.math.hypot(dx, dy) > slop) {
                // From here the gesture moves the pill; it hears no more of it itself.
                routedDrag = true
                if (!routedSmall) dispatchTo(target, ev, MotionEvent.ACTION_CANCEL)
                // Sideways on a row of islands, the pull is the islands'; alone, it is a skip.
                routedOwner = live().firstOrNull { it.pill() === target }
                routedIsland = routedOwner?.islandCount()?.let { it >= 2 } == true &&
                    routedOwner?.exchangeRunning() != true &&
                    kotlin.math.abs(dx) > kotlin.math.abs(dy)
                // Up on the music: the rows its card takes along are asked for now, so they are
                // there by the time the pull opens it.
                if (!routedIsland && dy < 0f && -dy >= kotlin.math.abs(dx)) {
                    routedOwner?.anticipateRows(routedSmall)
                }
            } else {
                // An exchange running: a tap turns it round or cuts it short, and nothing else.
                val exchanging = live().firstOrNull { it.pill() === target }?.takeIf { it.exchangeRunning() }
                if (exchanging != null) {
                    if (action == MotionEvent.ACTION_UP) exchanging.tapDuringExchange(routedSmall)
                    if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                        // A press the pill heard before the exchange began is let go.
                        if (!routedSmall) dispatchTo(target, ev, MotionEvent.ACTION_CANCEL)
                        endRoute()
                    }
                    return true
                }
                // A tap on the small island is the small island's: it takes the pill.
                if (!routedSmall) dispatchTo(target, ev, action)
                else if (action == MotionEvent.ACTION_UP) {
                    live().firstOrNull { it.pill() === target }?.selectSmallIsland()
                }
                if (action == MotionEvent.ACTION_UP) noteTouch("tap small=$routedSmall ${target.touchState()}")
                if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) endRoute()
                return true
            }
        }
        val nx = pillNudgeX(dx, d)
        when (action) {
            MotionEvent.ACTION_MOVE -> {
                if (!routedMorph && !routedIsland && !routedNote && -dy > DRAG_THRESHOLD_DP * d) {
                    // Pulled far enough up to mean it: the music - the pill, or the small island -
                    // starts turning into the card under the finger, the nudge handed over as it is.
                    val owner = live().firstOrNull { it.canDrag(fromNative = false, small = routedSmall) }
                    if (owner != null && beginDrag(fromNative = false, ev, startY = routedY, small = routedSmall)) {
                        routedMorph = true
                        if (!routedSmall) target.clearNudge()
                        noteTouch("pull up: pill to card (small=$routedSmall)")
                    } else {
                        // A notification island - the pill's or the small one - opens into its row.
                        val o = routedOwner ?: live().firstOrNull { it.pill() === target }
                        val key = o?.noteKeyFor(routedSmall)
                        if (o != null && key != null && o.beginNoteDrag(key, routedSmall, routedY)) {
                            routedNote = true
                            routedOwner = o
                            noteTouch("pull up: note small=$routedSmall")
                        } else if (!routedPullRefused) {
                            routedPullRefused = true
                            noteTouch("pull up: nothing (small=$routedSmall key=${key != null} " +
                                "busy=${o?.noteBusy()})")
                        }
                    }
                }
                if (routedMorph) dragMove(ev, nx)
                else if (routedNote) routedOwner?.noteDragMove(ev.rawY, nx)
                else if (routedIsland) routedOwner?.islandDrag(dx)
                // The small island follows the finger as the pill does, and presses as it does.
                else if (routedSmall) routedOwner?.setSmallNudge(routedBaseX + nx, routedBaseY + pillNudgeY(dy, d))
                else target.setNudge(routedBaseX + nx, routedBaseY + pillNudgeY(dy, d))
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val tracker = routedTracker
                tracker?.computeCurrentVelocity(1000)
                val vx = tracker?.xVelocity ?: 0f
                val vy = tracker?.yVelocity ?: 0f
                val cancelled = action == MotionEvent.ACTION_CANCEL
                if (routedMorph) {
                    dragEnd(ev, cancelled)
                } else if (routedNote) {
                    routedOwner?.noteDragEnd(vy, cancelled)
                    noteTouch("note pull dy=${dy.toInt()} cancelled=$cancelled")
                } else if (routedIsland) {
                    // The super island's threshold: past 50dp (or flung) the switch runs.
                    val commit = !cancelled && (kotlin.math.abs(dx) >= ISLAND_SWIPE_DP * d ||
                        kotlin.math.abs(vx) > 1200f * d)
                    routedOwner?.islandDragEnd(commit, next = dx < 0f, vx = vx)
                    noteTouch("island swipe dx=${dx.toInt()} commit=$commit")
                } else if (routedSmall) {
                    // The small island's nudge only ever springs home: its sideways swipe is
                    // the row's, its pull up its row's.
                    routedOwner?.springSmallNudgeBack(vx, vy)
                } else {
                    // A short drag is only ever a nudge: it springs back and does nothing.
                    // Sideways far enough (or flung) skips; up far enough goes back into the
                    // cover or the lyrics the pill came out of.
                    val sideways = kotlin.math.abs(dx) > kotlin.math.abs(dy)
                    val swipe = kotlin.math.max(48f * d, target.width * 0.15f)
                    val fling = 1200f * d
                    // Not on the ColorOS capsule: its sideways swipe is the row's alone, and with
                    // the music alone it skipped the track with a spin (the user, 2026-11-19).
                    if (!cancelled && sideways && !colorOsStyle()
                        && (kotlin.math.abs(dx) >= swipe || kotlin.math.abs(vx) > fling)) {
                        target.performSkip(next = dx < 0f)
                    } else if (!cancelled && !sideways && restoreScene
                        && (-dy > DRAG_THRESHOLD_DP * d || -vy > fling)) {
                        if (takeRestoreScene()) Main.miniPlayerEnterCover()
                    }
                    target.springNudgeBack(vx, vy)
                }
                endRoute()
            }
        }
        return true
    } finally { android.os.Trace.endSection() } }

    private var routedX = 0f
    private var routedY = 0f
    private var routedBaseX = 0f
    private var routedBaseY = 0f
    private var routedDrag = false
    private var routedMorph = false
    private var routedTracker: VelocityTracker? = null

    /** This gesture, not the pill's, has been past the slop and told the rows (letGoOnDrag). */
    private var routedSwiped = false

    /** The gesture began on the small island, not the pill. */
    private var routedSmall = false

    /** A sideways pull on a row of islands, and the row it pulls on. */
    private var routedIsland = false

    /** An upward pull opening a notification island into its row. */
    private var routedNote = false
    private var routedOwner: MiniPlayerController? = null

    /** The super island's swipe threshold (island_swipe_threshold). */
    private const val ISLAND_SWIPE_DP = 50f

    /** Up past this, a pull stops being a nudge and opens (or goes back into the scene). */
    private const val DRAG_THRESHOLD_DP = 72f

    /** The pull up this gesture could not open anything with has been logged once. */
    private var routedPullRefused = false

    private var pressed: WeakReference<MiniPlayerController>? = null
    private var pressedSide = PRESS_PILL

    private fun releasePress() {
        pressed?.get()?.press(pressedSide, false)
        pressed = null
    }

    /** The side a press is on: the pill, or a disc's index (0 the torch, 1 the camera). */
    internal const val PRESS_PILL = -1
    internal const val PRESS_SMALL = -2

    private fun endRoute() {
        routedOwner?.stopAnticipating()
        routedIsland = false
        routedNote = false
        routedOwner = null
        routed = null
        routedTracker?.recycle()
        routedTracker = null
    }

    /** Up as the card end of a drag measures it, so the hand-over to the morph is seamless. */
    private fun pillNudgeY(dy: Float, d: Float): Float =
        if (dy < 0f) -MiniCardMorph.rubber(-dy, DRAG_NUDGE_DP * d)
        else MiniCardMorph.rubber(dy, 28f * d)

    private const val DRAG_NUDGE_DP = 48f

    private fun dispatchTo(target: View, ev: MotionEvent, action: Int) {
        val xy = IntArray(2).also(target::getLocationOnScreen)
        val copy = MotionEvent.obtain(ev)
        copy.action = action
        copy.offsetLocation(ev.rawX - ev.x - xy[0], ev.rawY - ev.y - xy[1])
        try {
            target.dispatchTouchEvent(copy)
        } finally {
            copy.recycle()
        }
    }

    // ------------------------------------------------------------ the finger-driven switch

    private var dragOwner: MiniPlayerController? = null
    private var dragFromNative = false
    private var dragStartY = 0f
    private var dragSpan = 1f
    private var dragThreshold = 1f
    private var dragNudgeLimit = 1f
    private var dragTracker: VelocityTracker? = null

    /**
     * A finger has started pulling the pill up, or the card down. Nothing is chosen yet: a
     * short pull only nudges the one it started on and springs back; past [dragThreshold] the
     * container starts changing shape under the finger; the lift decides.
     */
    @JvmStatic @JvmOverloads
    fun beginDrag(fromNative: Boolean, ev: MotionEvent, startY: Float = ev.rawY,
                  small: Boolean = false): Boolean { android.os.Trace.beginSection("MC t.beginDrag"); try {
        // The media card pulled down with other islands in the row: the music comes home as a
        // flight, as a notification's row does, and the others make room for it.
        if (fromNative && live().any { it.musicCollapses() }) return collapseRow(MUSIC_ISLAND, ev)
        val owner = live().firstOrNull { it.canDrag(fromNative, small) } ?: return false
        val span = owner.dragSpan() ?: return false
        if (!owner.beginDragMorph(fromNative)) return false
        dragCaught = false
        val density = owner.density()
        dragOwner = owner
        dragFromNative = fromNative
        dragStartY = startY
        dragSpan = span
        dragThreshold = DRAG_THRESHOLD_DP * density
        dragNudgeLimit = DRAG_NUDGE_DP * density
        dragTracker?.recycle()
        dragTracker = VelocityTracker.obtain().also { it.addMovement(ev) }
        return true
    } finally { android.os.Trace.endSection() } }

    @JvmStatic @JvmOverloads
    fun dragMove(ev: MotionEvent, nudgeX: Float = 0f) { android.os.Trace.beginSection("MC t.dragMove"); try {
        val owner = dragOwner
        if (owner == null) {
            // A notification's row pulled down into its island: the same pull, the island's morph.
            noteTracker?.addMovement(ev)
            noteOwner?.noteDragMove(ev.rawY, nudgeX)
            return
        }
        dragTracker?.addMovement(ev)
        if (dragCaught) {
            owner.dragTo(banded(caughtProgress(ev.rawY)), caughtNudge, caughtNudgeX + nudgeX)
            return
        }
        val (progress, nudge) = dragPose(ev.rawY)
        owner.dragTo(progress, nudge, nudgeX)
    } finally { android.os.Trace.endSection() } }

    private var dragCaught = false
    private var caughtBase = 0f
    private var caughtNudge = 0f
    private var caughtNudgeX = 0f
    private var caughtUp = 1f
    private var caughtScene = false

    /** Takes a running morph under the finger: progress follows it from where it was. */
    private fun catchDrag(owner: MiniPlayerController, ev: MotionEvent): Boolean {
        val span = owner.dragSpan() ?: return false
        val grab = owner.grabMorph() ?: return false
        dragOwner = owner
        dragCaught = true
        dragStartY = ev.rawY
        dragSpan = span
        caughtBase = grab.progress
        caughtNudge = grab.nudge
        caughtNudgeX = grab.nudgeX
        caughtScene = owner.morphIsScene()
        // Which way is toward the card: up from the pill, whatever the layout.
        caughtUp = if (owner.cardAbovePill()) 1f else -1f
        dragTracker?.recycle()
        dragTracker = VelocityTracker.obtain().also { it.addMovement(ev) }
        return true
    }

    /**
     * The card pulled down out of the cover, the player or the lyrics: the scene's exit has just
     * started, and the finger takes it from its first frame, as it would one caught moving - so
     * the card follows it down and back up rather than flying into the pill on its own.
     */
    @JvmStatic fun catchSceneExit(ev: MotionEvent): Boolean {
        val owner = live().firstOrNull { it.morphIsScene() } ?: return false
        return catchDrag(owner, ev)
    }

    private fun caughtProgress(y: Float) = caughtBase + caughtUp * (dragStartY - y) / dragSpan

    /** Past either end, the same resistance as a fresh pull. */
    private fun banded(p: Float): Float = when {
        p > 1f -> 1f + MiniCardMorph.rubber(p - 1f, 0.2f)
        p < 0f -> -MiniCardMorph.rubber(-p, 0.2f)
        else -> p
    }

    @JvmStatic fun dragEnd(ev: MotionEvent, cancelled: Boolean) { android.os.Trace.beginSection("MC t.dragEnd"); try {
        val owner = dragOwner
        if (owner == null) {
            val note = noteOwner ?: return
            noteOwner = null
            val tracker = noteTracker
            noteTracker = null
            tracker?.addMovement(ev)
            tracker?.computeCurrentVelocity(1000)
            val vy = tracker?.yVelocity ?: 0f
            tracker?.recycle()
            note.noteDragEnd(vy, cancelled)
            return
        }
        dragOwner = null
        val tracker = dragTracker
        dragTracker = null
        tracker?.addMovement(ev)
        tracker?.computeCurrentVelocity(1000)
        val vy = tracker?.yVelocity ?: 0f
        tracker?.recycle()
        if (dragCaught) {
            dragCaught = false
            val p = caughtProgress(ev.rawY)
            val v = -caughtUp * vy / dragSpan
            val toNative = if (cancelled) p > 0.5f else p + v * 0.18f > 0.5f
            if (!caughtScene) {
                owner.releaseDrag(toNative, v)
                return
            }
            // A scene's morph, caught: where it is let go decides the scene. Up with the cover
            // already off (it was leaving) goes back in; down with it on (it was coming) goes
            // back out; the same way as it was going just carries on.
            owner.releaseMorph(toNative, v)
            if (toNative && !Main.coverModeOn()) {
                if (takeRestoreScene()) Main.miniPlayerTurnScene(true)
            } else if (!toNative && Main.coverModeOn()) {
                preferMini()
                rememberScene()
                Main.miniPlayerTurnScene(false)
            }
            return
        }
        val (toNative, velocity) = lift(pulled(ev.rawY), if (dragFromNative) vy else -vy,
            dragFromNative, dragThreshold, dragSpan, cancelled)
        owner.releaseDrag(toNative, velocity)
    } finally { android.os.Trace.endSection() } }

    /**
     * Where a lift goes, for every island's pull alike - the music's into its card, a
     * notification's into its row, and each back: [pulled] pixels toward the far end, [speed]
     * that way in pixels a second. Past half way, or flung past it, it reaches the far end.
     * Returns whether it ends at the card or row, and the progress speed to hand the spring.
     */
    internal fun lift(pulled: Float, speed: Float, fromNative: Boolean, threshold: Float,
                      span: Float, cancelled: Boolean): Pair<Boolean, Float> {
        val engaged = ((pulled - threshold) / span).coerceAtLeast(0f)
        val projected = engaged + speed / span * 0.18f
        val far = !cancelled && projected > 0.5f
        val toNative = if (fromNative) !far else far
        val velocity = (if (fromNative) -speed else speed) / span
        return toNative to if (engaged > 0f) velocity else 0f
    }

    /** A notification row being pulled down into its island, and its finger's speed. */
    private var noteOwner: MiniPlayerController? = null
    private var noteTracker: VelocityTracker? = null

    /** Pixels the finger has gone toward the far end (negative: the wrong way). */
    private fun pulled(y: Float) = if (dragFromNative) y - dragStartY else dragStartY - y

    /**
     * Finger to (progress, nudge). Short of the threshold only the nudge moves, rubber-banded;
     * past it the progress follows the finger 1:1 over the span while the nudge the threshold
     * left hands over to it, so crossing is seamless; past the far end, rubber again.
     */
    private fun dragPose(y: Float): Pair<Float, Float> =
        pose(pulled(y), dragFromNative, dragThreshold, dragSpan, dragNudgeLimit)

    /**
     * The same for every island's pull, [pulled] pixels toward the far end. The nudge is in
     * MiniCardMorph's sense, toward the card or row: pulled from that end, the finger's way
     * is away from it. Given the far end's sign from a card pulled down, the card went up
     * under a finger going down for the first 72dp.
     */
    internal fun pose(pulled: Float, fromNative: Boolean, threshold: Float, span: Float,
                      nudgeLimit: Float): Pair<Float, Float> {
        val base = if (fromNative) 1f else 0f
        val dir = if (fromNative) -1f else 1f
        if (pulled <= threshold) {
            val nudge = if (pulled >= 0f) MiniCardMorph.rubber(pulled, nudgeLimit)
                else -MiniCardMorph.rubber(-pulled, nudgeLimit * 0.5f)
            return base to dir * nudge
        }
        val held = MiniCardMorph.rubber(threshold, nudgeLimit)
        var p = (pulled - threshold) / span
        if (p > 1f) p = 1f + MiniCardMorph.rubber(p - 1f, 0.2f)
        val nudge = held * (1f - p.coerceIn(0f, 1f))
        return (base + dir * p) to dir * nudge
    }

    /** What a pull's threshold and nudge are, in pixels, for this density. */
    internal fun dragThresholdPx(density: Float) = DRAG_THRESHOLD_DP * density
    internal fun dragNudgePx(density: Float) = DRAG_NUDGE_DP * density

    @JvmStatic fun onNativeCardSwipeDown() {
        synchronized(controllers) { controllers.values.map { it.controller } }
            .firstOrNull { it.wantsNativeArtworkGesture() }
            ?.showMiniPlayer()
    }

    /** The torch button: the lock screen element the pill sits between, for probes. */
    @JvmStatic fun shortcutView(): View? = synchronized(controllers) {
        controllers.values.firstOrNull()?.left
    }

    /**
     * For the settings preview, in px: host width, then the torch's and the camera's laid-out
     * centre and icon size (x, y, w, h each). Null until a shortcut row has been built.
     */
    /** The capsule's row at rest; null with the capsule off. See MiniPlayerController.rowGeometry. */
    @JvmStatic fun rowGeometry(): FloatArray? = live().firstNotNullOfOrNull { it.rowGeometry() }

    @JvmStatic fun shortcutGeometry(): FloatArray? = live().firstNotNullOfOrNull { it.shortcutGeometry() }

    /**
     * The torch, pill and camera as drawn at rest, on screen: their top, and the outer edges of the
     * two buttons (an empty width without both). Null with the capsule off.
     */
    fun rowBoxOnScreen(): android.graphics.RectF? = live().firstNotNullOfOrNull { it.rowBoxOnScreen() }

    /** [MiniPlayerController.followButtons], or null with no buttons to follow. */
    fun followButtons(parent: View, out: android.graphics.Matrix): Float? =
        live().firstNotNullOfOrNull { it.followButtons(parent, out) }

    /** The last touches the row saw and what it made of them, for `op mini`. */
    private val touchLog = ArrayDeque<String>()

    @JvmStatic fun noteTouch(what: String) {
        synchronized(touchLog) {
            touchLog.addLast("${android.os.SystemClock.uptimeMillis() % 100000} $what")
            while (touchLog.size > 40) touchLog.removeFirst()
        }
    }

    /**
     * Every time the pill went, and whether it went back into its circle or in one frame - with
     * each thing that decides that - for `op mini`, first in it so a long reply cannot cut it off.
     * Only one in so many went without its way back (2026-09-29), and not on demand.
     */
    private val goneLog = ArrayDeque<String>()

    @JvmStatic fun noteGone(what: String) {
        synchronized(goneLog) {
            goneLog.addLast("${android.os.SystemClock.uptimeMillis() % 100000} $what")
            while (goneLog.size > 12) goneLog.removeFirst()
        }
    }

    /**
     * For `op rowtree --es key <part>`: every stack row whose key has [match] in it (all of them
     * for an empty one), laid out as the stack draws it - what a focus notification's row shows on
     * the lock screen, next to what its island does.
     */
    @JvmStatic fun rowTree(match: String): String =
        live().firstOrNull()?.rowTree(match) ?: "no controller"

    /** The row spread out as the list is being pulled home (NumState's hands-up folds it). */
    @JvmStatic fun spreadFolding(): Boolean = live().any { it.spreadFolding() }

    /**
     * `op fod`: the fingerprint sensor the row of islands keeps clear of (#66), and where the row
     * is. `--es rect l,t,r,b` (screen pixels) lays it out against that rect instead, to try the
     * lift on a phone whose sensor sits clear of the row; `none` as if there were no sensor;
     * `phone` back to the phone's own. Not saved.
     */
    /** Every row laid out again on the next frame. */
    @JvmStatic fun relayoutAll() = live().forEach { it.relayout() }

    @JvmStatic fun fingerprintProbe(rect: String?): String {
        val note = when (rect?.trim()) {
            null, "" -> ""
            "phone" -> { fodProbe = null; "back to the phone's sensor; " }
            "none" -> { fodProbe = android.graphics.Rect(); "as if there were no sensor; " }
            else -> {
                val n = rect.split(',').map { it.trim().toInt() }
                require(n.size == 4) { "rect wants l,t,r,b" }
                fodProbe = android.graphics.Rect(n[0], n[1], n[2], n[3])
                "laid out against $fodProbe; "
            }
        }
        fodReadAt = 0L
        val rows = live()
        rows.forEach { it.relayout() }
        return note + "probe=${fodProbe ?: "off"} || " +
            rows.joinToString(" || ") { it.describeFingerprint() }.ifEmpty { "no controller" }
    }

    /** The keyguard's notification stack, for NumStateProbe. */
    @JvmStatic fun stackForProbe(): ViewGroup? = live().firstNotNullOfOrNull { it.stackForProbe() }

    internal fun spreadMotionForProbe(): String = live().firstNotNullOfOrNull { it.spreadMotionForProbe() } ?: "idle"

    /** For `op mini`: the pill, the card, and the torch button's chain as they are right now. */
    @JvmStatic fun describe(): String {
        val sb = StringBuilder("gone: " + synchronized(goneLog) { goneLog.joinToString(" ; ") } +
            " || material=$cardEffect gen=$materialGeneration same=$materialRepeats calls=${cardRecipe?.size} empty=$emptyEffect " +
            "aod=${MiniPlayerScene.aodActive} ${describeAodDim()} || ${LockIslands.describe()} || touches: " +
            synchronized(touchLog) { touchLog.joinToString(" ; ") })
        synchronized(controllers) { controllers.values.strongCopy() }.forEach { held ->
            sb.append(" || ").append(held.controller.describe())
            sb.append(" || torch:")
            var v: View? = held.left
            while (v != null) {
                val id = runCatching { v.resources.getResourceEntryName(v.id) }.getOrNull()
                    ?: v.javaClass.simpleName
                sb.append(' ').append(id).append("[v=").append(v.visibility)
                    .append(" a=").append("%.2f".format(v.alpha))
                    .append(" ta=").append("%.2f".format(v.transitionAlpha))
                if (v.scaleX != 1f || v.scaleY != 1f) sb.append(" s=").append("%.3f".format(v.scaleY))
                    .append("@").append(v.pivotY.toInt())
                if (v.translationY != 0f) sb.append(" ty=").append(v.translationY.toInt())
                sb.append(']')
                v = v.parent as? View
            }
        }
        return sb.toString()
    }

    @JvmStatic fun canvasPlayerInPill(): Boolean = live().any { it.canvasPlayerInPill() }

    /** The lock screen row is ColorOS's capsule, not the super island. */
    @JvmStatic fun colorOsStyle(): Boolean = live().any { it.colorOsStyle() }

    @JvmStatic fun nativeHeaderHidden(): Boolean = synchronized(controllers) {
        controllers.values.any { it.controller.nativeHeaderHidden() }
    }

    private fun live(): List<MiniPlayerController> =
        synchronized(controllers) { controllers.values.map { it.controller } }

    private var stackDownY = Float.NaN

    /** The last finger on the lock screen's list: -1 went up, 1 down, past the slop; 0 not yet. */
    private var stackSwipe = 0
    var stackGesture = 0L
        private set

    /**
     * A swipe up the list, never a pull toward the fold however the stack's scroll moves under
     * it (filmed 2026-10-24).
     */
    val stackSwipedUp get() = stackSwipe < 0

    /**
     * The finger has gone down the list. A touch catching the list still scrolling reads as the
     * stack's drag at once, before it moves either way: that folded a list swiped up (2026-10-24).
     */
    val stackPulledDown get() = stackSwipe > 0

    /**
     * How far the finger now on the lock screen has gone down since it touched; 0 with none on
     * it. From routeTouch, which sees every touch: the stack takes none over the empty lock
     * screen above its pile.
     */
    var lockPull = 0f
        private set

    private fun noteStackSwipe(ev: MotionEvent, stack: View) {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> { stackDownY = ev.rawY; stackSwipe = 0; stackGesture++ }
            MotionEvent.ACTION_MOVE -> {
                if (stackDownY.isNaN()) stackDownY = ev.rawY
                val dy = ev.rawY - stackDownY
                val slop = ViewConfiguration.get(stack.context).scaledTouchSlop
                if (dy < -slop) stackSwipe = -1 else if (dy > slop) stackSwipe = 1
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> stackDownY = Float.NaN
        }
    }

    /** Where the music's island is drawn, for the lyrics to grow out of; null when it is not up. */
    @JvmStatic fun musicIslandCentreOnScreen(): FloatArray? =
        live().firstNotNullOfOrNull { it.musicIslandCentreOnScreen() }

    /** A finger down in the top half of the folded stack's empty space, between its top and the pill. */
    private fun ignoresStackDown(stack: ViewGroup, ev: MotionEvent): Boolean {
        if (!colorOsStyle() || NumState.inNumber != true || !Main.keyguardLocked()) return false
        val pillTop = live().firstNotNullOfOrNull { it.pillTopOnScreen() } ?: return false
        val xy = IntArray(2).also(stack::getLocationOnScreen)
        val top = xy[1] + (runCatching { (Xp.callMethod(stack, "getTopPadding") as Number).toFloat() }.getOrNull() ?: 0f)
        if (ev.rawY >= (top + pillTop) / 2f) return false
        // Not over anything drawn there: a card in that space keeps its touches.
        for (i in 0 until stack.childCount) {
            val c = stack.getChildAt(i)
            if (c.visibility != View.VISIBLE || c.alpha <= 0f || c.transitionAlpha <= 0f || c.height <= 0) continue
            c.getLocationOnScreen(xy)
            if (ev.rawX >= xy[0] && ev.rawX < xy[0] + c.width && ev.rawY >= xy[1] && ev.rawY < xy[1] + c.height) return false
        }
        return true
    }

    /** Where the music's island will rest once back from its card, for the lyrics to go into. */
    @JvmStatic fun musicIslandHomeOnScreen(): FloatArray? =
        live().firstNotNullOfOrNull { it.musicIslandHomeOnScreen() }

    /**
     * A tap from the mini player into the cover or lyrics: the pill becomes the card that the
     * scene keeps. False when the mini player is not what is showing, and the OEM card's own
     * route applies.
     */
    /** Captured by morphs created during a music-pill tap, never by a notification spread. */
    internal var musicPillTapActive = false
        private set

    internal fun withMusicPillTap(fromPill: Boolean, action: () -> Unit) {
        val previous = musicPillTapActive
        musicPillTapActive = fromPill
        try { action() } finally { musicPillTapActive = previous }
    }

    /** A Canvas lyrics toggle changes the page while retaining the expanded native player. */
    @JvmStatic fun keepCanvasPlayerExpanded() {
        Main.miniPlayerSession()?.sessionToken?.let { chooseNative(it) }
    }

    @JvmStatic fun prepareSceneEntry(): Boolean =
        live().any { it.beginTransition(toNative = true, scene = true) }

    /** Out of the cover or lyrics: the card shrinks back into the pill. */
    @JvmStatic fun prepareSceneExit(): Boolean =
        live().any { it.beginTransition(toNative = false, scene = true) }

    @JvmStatic fun transitionActive(): Boolean = live().any { it.transitionActive() }

    /** A released notification's row under a point on screen: a swipe down there collapses it. */
    @JvmStatic fun releasedRowAt(x: Float, y: Float): String? =
        live().firstNotNullOfOrNull { it.releasedRowAt(x, y) }

    /**
     * The lock screen's list at its top, where a pull down on a card can fold it home.
     * [readRest]: read where the lock screen rests the list afresh - on the DOWN, once a gesture.
     * With no controller, or nothing readable, true: the pull as it was before this was asked.
     */
    @JvmStatic fun nativeStackAtTop(readRest: Boolean): Boolean =
        live().let { all -> all.isEmpty() || all.any { it.nativeStackAtTop(readRest) } }

    /** For `op mini`'s touch log: the scroll and the rest the last read compared. */
    @JvmStatic fun nativeScrollTrace(): String = live().joinToString { it.lastScrollRead }

    /** The list is being scrolled from a card: a card held where it landed goes with it. */
    @JvmStatic fun releaseNativeScrollPin() = live().forEach { it.releaseNativeScrollPin() }

    @JvmStatic fun prepareForSleep() = live().forEach { it.prepareForSleep() }

    /**
     * That row folds back into the row of islands, following the finger from [ev] on as the
     * media card does when it is pulled down into the pill.
     */
    @JvmStatic fun collapseRow(key: String, ev: MotionEvent): Boolean { android.os.Trace.beginSection("MC t.collapseRowS"); try {
        val owner = live().firstOrNull { it.collapseRow(key, ev.rawY) } ?: return false
        noteOwner = owner
        noteTracker?.recycle()
        noteTracker = VelocityTracker.obtain().also { it.addMovement(ev) }
        return true
    } finally { android.os.Trace.endSection() } }

    /**
     * The top of what the lock screen's stack really lays out, on screen, or NaN with nothing
     * there (or the row of islands not in use). The clock is given this rather than the stack's
     * own figure: the OEM's (NotificationStackingInteractor.calculateKeyguardNotifTop) reserves
     * room for one big notification (miuiBigNotificationHeight) above the stack's bottom however
     * short the rows are, so one row by the pill shrank the clock it came nowhere near
     * (filmed 2026-09-25).
     */
    @JvmStatic fun stackContentTop(): Float =
        live().firstNotNullOfOrNull { it.stackContentTop().takeUnless(Float::isNaN) } ?: Float.NaN

    /**
     * Whether any notification row on the lock screen can be seen: false only when the stack was
     * measured and every row in it is hidden (the media card behind its pill, folded rows, rows
     * let into islands). Unknown - the mini player is off, nothing measured - is true.
     */
    /** Only the media card shows in the stack - see NotifPresence. False when unknown. */
    @JvmStatic fun mediaOnlyShowing(): Boolean {
        val runtime = live().firstOrNull { !it.stackContentTop().isNaN() } ?: return false
        return runtime.contentMediaOnly
    }

    @JvmStatic fun anyRowShowing(): Boolean {
        val runtime = live().firstOrNull { !it.stackContentTop().isNaN() } ?: return true
        return runtime.contentRows
    }

    /** Which row the last stackContentTop came from, and how many hidden rows it passed over, for `op mini`. */
    @JvmStatic fun stackContentSource(): String = live().firstOrNull()?.contentTopFrom ?: "-"

    /** Where a flight from the cover lands, and the corner it lands in. */
    @JvmStatic @JvmName("artworkRestBox") internal fun artworkRestBox(): CoverMorphMotion.Box? =
        live().firstNotNullOfOrNull { it.artworkRestBox() }

    /** The same, while the pill is ColorOS's capsule. */
    @JvmStatic @JvmName("capsuleArtworkBox") internal fun capsuleArtworkBox(): CoverMorphMotion.Box? =
        live().firstNotNullOfOrNull { if (it.colorOs()) it.artworkRestBox() else null }

    @JvmStatic fun artworkRadius(): Float =
        live().firstNotNullOfOrNull { it.artworkRadius() } ?: 0f

    /** CoverMorphLayer draws the artwork itself while it flies to or from the cover. */
    @JvmStatic fun setArtBridged(bridged: Boolean) = live().forEach { it.setArtBridged(bridged) }

    /** How far below where the stack has [card] now the card is held, or is going; 0 for neither. */
    @JvmStatic fun cardHeldDy(card: View): Float =
        live().firstNotNullOfOrNull { it.cardHeldDy(card) } ?: 0f

    private fun keepNativeHeaderInvisible(): Boolean = synchronized(controllers) {
        controllers.values.any { it.controller.hardSuppressionActive() }
    }

    internal fun observeSession(token: Any, packageName: String): Boolean {
        val changed = synchronized(selectionLock) { sessionSelection.observe(token) }
        if (changed) {
            restoreScene = false
            Xp.log("MCMini: media session -> $packageName@${Integer.toHexString(token.hashCode())}; " +
                "dynamic choice reset to mini")
        }
        return changed
    }

    internal fun nativeRequested(token: Any?): Boolean = synchronized(selectionLock) {
        sessionSelection.nativeRequestedFor(token)
    }

    /** The choice is made first; the morph then runs toward it, or turns round if one runs. */
    internal fun selectNative(token: Any) {
        val changed = synchronized(selectionLock) { sessionSelection.requestNative(token) }
        if (changed) Xp.log("MCMini: dynamic choice -> native")
        live().forEach { it.beginTransition(toNative = true, scene = false) }
        refresh()
        CanvasHostBridge.sceneChanged()
    }

    internal fun selectMini(token: Any) {
        val changed = synchronized(selectionLock) { sessionSelection.requestMini(token) }
        if (changed) Xp.log("MCMini: dynamic choice -> mini")
        live().forEach { it.beginTransition(toNative = false, scene = false) }
        refresh()
        CanvasHostBridge.sceneChanged()
    }

    internal fun chooseNative(token: Any) {
        val changed = synchronized(selectionLock) { sessionSelection.requestNative(token) }
        if (changed) Xp.log("MCMini: dynamic choice -> native (pulled)")
        if (changed) Main.main().post { CanvasHostBridge.sceneChanged() }
    }

    internal fun chooseMini(token: Any) {
        val changed = synchronized(selectionLock) { sessionSelection.requestMini(token) }
        if (changed) Xp.log("MCMini: dynamic choice -> mini (out of the scene)")
        if (changed) Main.main().post { CanvasHostBridge.sceneChanged() }
    }

    /** The media card dismissed, its session still alive (Main.sCardRemoved). */
    @JvmStatic fun mediaCardRemoved() {
        resetDynamicChoice("media card dismissed")
        live().forEach { it.onMediaCardRemoved() }
    }

    internal fun resetDynamicChoice(reason: String) {
        val changed = synchronized(selectionLock) { sessionSelection.resetChoice() }
        if (changed) Xp.log("MCMini: dynamic choice reset to mini ($reason)")
    }

    internal fun endSession(token: Any, reason: String) {
        val changed = synchronized(selectionLock) { sessionSelection.end(token) }
        if (changed) Xp.log("MCMini: media session ended ($reason)")
    }

    /**
     * The pill's material: the card's recorded calls replayed on the pill's layer, with the
     * pill itself made the blur container they expect above them.
     *
     * HyperOS notification material has two layers. The card's background is only an element:
     * it tints and shapes a blur that an ancestor container provides, and that container is
     * what blurs through the window to the wallpaper. The pill hangs off the window root with
     * no such ancestor - the element alone drew nothing at all - so the pill is made a
     * container the way ElementSurfaceModel.updateBlurContainer makes one.
     */
    private val backgroundMode by lazy {
        View::class.java.getMethod("setMiBackgroundBlurMode", Int::class.javaPrimitiveType)
    }
    private val backgroundRadius by lazy {
        View::class.java.getMethod("setMiBackgroundBlurRadius", Int::class.javaPrimitiveType)
    }
    private val viewBlurMode by lazy {
        View::class.java.getMethod("setMiViewBlurMode", Int::class.javaPrimitiveType)
    }
    private val passWindowBlur by lazy {
        View::class.java.getMethod("setPassWindowBlurEnabled", Boolean::class.javaPrimitiveType)
    }

    /** Takes off what [material] put on a non-pill view and its container. */
    internal fun clearMaterial(view: View) {
        runCatching {
            for (target in listOfNotNull(view.parent as? View, view)) {
                backgroundMode.invoke(target, 0)
                backgroundRadius.invoke(target, 0)
                viewBlurMode.invoke(target, 0)
                passWindowBlur.invoke(target, false)
            }
        }.onFailure { Xp.log("MCMini: material reset failed: $it") }
    }

    private val suppressedPillBackdrops = WeakHashMap<View, Boolean>()
    private val configuredBackdropViews = WeakHashMap<ImageView, Boolean>()
    private val configuredBackdropRadii = WeakHashMap<View, Int>()
    private val morphBackdropRadii = WeakHashMap<View, Int>()

    /** The custom pill's backdrop lives on its parent, outside materialLayer's alpha. */
    internal fun fadePillBackdrop(view: ImageView, amount: Float) {
        if (configuredBackdropViews[view] != true) return
        val container = view.parent as? View ?: return
        val base = configuredBackdropRadii[container] ?: return
        val radius = (base * amount.coerceIn(0f, 1f)).roundToInt()
        if (morphBackdropRadii[container] == radius) return
        runCatching { backgroundRadius.invoke(container, radius) }
        morphBackdropRadii[container] = radius
    }

    /** A stretched pill must not blur the player underneath its own focus animation. */
    internal fun suppressPillBackdrop(view: ImageView, suppress: Boolean) {
        val container = view.parent as? View ?: return
        if (suppress) suppressedPillBackdrops[container] = true
        else suppressedPillBackdrops.remove(container)
        configuredBackground(view)
    }

    /** Blur the backdrop only; glyphs and shortcut icons remain outside the blurred content. */
    private fun configuredBackground(view: ImageView): Boolean = runCatching {
        val config = JSONObject(configJson(view.context))
        val blur = config.optBoolean(MiniPlayerConfig.BACKGROUND_BLUR)
        // Disabled means replay the OEM recipe without stripping its glass or blend colors.
        if (!blur) return false
        val container = view.parent as? View ?: return false
        val useBlur = blur && suppressedPillBackdrops[container] != true
        val radius = (MiniPlayerConfig.blurRadius(config.optDouble(
            MiniPlayerConfig.BACKGROUND_BLUR_RADIUS, 30.0))
            * view.resources.displayMetrics.density).toInt()
        configuredBackdropRadii[container] = if (useBlur) radius else 0
        morphBackdropRadii.remove(container)
        run {
            // Initialize the same cross-window blur source used by the native pill container.
            Class.forName("miuix.core.util.MiuiBlurUtils", false, loader ?: view.context.classLoader)
                .getMethod("setMiBlurWinType", View::class.java).invoke(null, container)
            // Radius alone does not leave Soft Glass: explicitly select the Gaussian material.
            for (target in listOf(container, view)) {
                View::class.java.getMethod("setMiViewMaterialType", Int::class.javaPrimitiveType)
                    .invoke(target, 0)
                runCatching { View::class.java.getMethod("clearMiBackgroundBlendColor").invoke(target) }
                runCatching { View::class.java.getMethod("setMiGlassBlurRadius",
                    Int::class.javaPrimitiveType, Int::class.javaPrimitiveType).invoke(target, 0, 0) }
                backgroundMode.invoke(target, if (useBlur && target === container) 1 else 0)
                backgroundRadius.invoke(target, if (useBlur && target === container) radius else 0)
                viewBlurMode.invoke(target, if (useBlur) 1 else 0)
                passWindowBlur.invoke(target, useBlur)
            }
        }
        view.background = null
        view.setImageDrawable(GradientDrawable().apply {
            setColor(MiniPlayerConfig.blurTint(config.optDouble(
                MiniPlayerConfig.BACKGROUND_BLUR_BRIGHTNESS, 80.0)))
        })
        dressedViews.add(view)
        configuredBackdropViews[view] = true
        aodDimArgs?.let { run { dimView(view, it) } }
        true
    }.getOrElse {
        Xp.log("MCMini: configured background unavailable: $it")
        false
    }

    /** The pill's and the buttons' glass, for a piece outside their row. */
    internal fun dress(disc: ShortcutDisc) =
        disc.dress(materialGeneration) { material(it, loader ?: disc.context.classLoader) }

    internal fun dress(glass: GooGlass) =
        glass.dress(materialGeneration) { material(it, loader ?: glass.context.classLoader) }

    /** [pill] off: a view that is not the pill's (the MIX Flip's outer card), so not the pill's own blur setting. */
    internal fun material(view: View, classLoader: ClassLoader, pill: Boolean = true) {
        SystemLiquidGlass.unwear(view)
        if (pill && SystemLiquidGlass.on("capsule")) {
            (view.parent as? View)?.let { stripMaterial(it) }
            stripMaterial(view)
            (view as? ImageView)?.setImageDrawable(null)
            view.background = null
            if (SystemLiquidGlass.wear(view, "capsule")) return
        }
        if (pill && view is ImageView && configuredBackground(view)) return
        // Clear only our previous custom blur before replaying the native recipe.
        if (configuredBackdropViews.remove(view as? ImageView) == true) runCatching {
            run {
                for (target in listOfNotNull(view.parent as? View, view)) {
                    backgroundMode.invoke(target, 0)
                    backgroundRadius.invoke(target, 0)
                    viewBlurMode.invoke(target, 0)
                    passWindowBlur.invoke(target, false)
                }
            }
        }.onFailure { Xp.log("MCMini: custom backdrop reset failed: $it") }
        val ctx = view.context
        runCatching {
            val res = ctx.resources
            fun id(type: String, name: String): Int =
                res.getIdentifier(name, type, "com.android.systemui").also {
                    require(it != 0) { "no $type/$name" }
                }
            val util = Class.forName("com.android.systemui.statusbar.notification.utils.NotificationUtil",
                false, classLoader)
            (view.parent as? View)?.let { container -> run {
                // Blur mode 1, the notification container radius, and through the window.
                util.getMethod("applyContainerViewBlur", Context::class.java, View::class.java,
                    Int::class.javaPrimitiveType, Int::class.javaPrimitiveType,
                    Boolean::class.javaPrimitiveType).invoke(null, ctx, container, 0, 0, false)
                View::class.java.getMethod("setMiGlassBlurRadius", Int::class.javaPrimitiveType,
                    Int::class.javaPrimitiveType).invoke(container,
                    res.getDimensionPixelSize(id("dimen", "notification_glass_small_blur_max_radius")),
                    res.getDimensionPixelSize(id("dimen", "notification_glass_big_blur_max_radius")))
                // Not on the outer card: in the lock screen's window, a touch that starts pulling the
                // control center swapped that source and the card flashed white.
                if (pill) runCatching {
                    Class.forName("miuix.core.util.MiuiBlurUtils", false, classLoader)
                        .getMethod("setMiBlurWinType", View::class.java).invoke(null, container)
                }
            } }
            if (cardRecipe == null) loadRecipe(ctx, classLoader)
            val recipe = cardRecipe ?: error("the card has not been dressed yet")
            (view as? ImageView)?.setImageDrawable(null)
            view.background = cardBackground?.newDrawable(res)?.mutate()
            val lightGlass = pill && colorOsStyle()
            // The blend's colours too: kept from the shade in dark mode they stayed grey (MIX Flip).
            val dayBlend = if (lightGlass) colorOsBlend ?: run {
                val cfg = android.content.res.Configuration(res.configuration)
                cfg.uiMode = cfg.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK.inv() or
                    android.content.res.Configuration.UI_MODE_NIGHT_NO
                val day = ctx.createConfigurationContext(cfg)
                IntArray(3) { day.getColor(id("color", "media_notification_element_blend_keyguard_color_${it + 1}")) }
                    .also { colorOsBlend = it }
            } else null
            run {
                recipe.forEach { call ->
                    val args = call.args.copyOf()
                    args[call.viewAt] = view
                    // ColorOS 17's capsule and discs are one light glass in either mode: the
                    // card's dark glass is swapped for its light one, taken from the 17 Pro.
                    if (lightGlass && call.method.name == "setMiGlassCompat")
                        args.indices.firstOrNull { args[it] is FloatArray }?.let { args[it] = COLOROS_GLASS.copyOf() }
                    if (dayBlend != null && call.method.name == "applyElementViewBlend")
                        args.indices.firstOrNull { args[it] is IntArray }?.let { i ->
                            val blend = (args[i] as IntArray).copyOf()
                            if (blend.size == 6) for (j in 0 until 3) blend[2 * j] = dayBlend[j]
                            args[i] = blend
                        }
                    call.method.invoke(null, *args)
                }
            }
            // The outer card is not one: the inner screen's AOD dim, which also runs on a touch of
            // the outer lock screen, flashed it white.
            if (pill && view is ImageView) {
                dressedViews.add(view)
                // Dressed in the AOD - a small island coming up there: dimmed as the rest are.
                aodDimArgs?.let { run { dimView(view, it) } }
            }
        }.onFailure { error ->
            val cause = (error as? java.lang.reflect.InvocationTargetException)?.targetException ?: error
            if (!materialFailed) {
                materialFailed = true
                Xp.w("MCMini: card material unavailable, plain fill instead: $cause")
            }
            val fill = GradientDrawable().apply { setColor(0x9E1F2324.toInt()) }
            if (view is ImageView) { view.background = null; view.setImageDrawable(fill) } else view.background = fill
        }
    }
}

private class MiniPlayerController(
    private val host: ViewGroup,
    private val left: View,
    private val right: View,
    private val prefs: SharedPreferences,
    private val loader: ClassLoader,
) {
    private val context = host.context
    private val handler = Handler(Looper.getMainLooper())
    private val sessions = context.getSystemService(MediaSessionManager::class.java)
    private val audio = context.getSystemService(AudioManager::class.java)
    private var player: MiniPlayerView? = null
    private var controller: MediaController? = null
    private var header: WeakReference<View>? = null
    private val suppressedHeaders = WeakViewOverrideRegistry<View>()
    private var nativeSuppressionRequested = false
    private var morph: MiniCardMorph? = null
    private var morphScene = false
    private var artBridged = false
    /** Whether the pill is bound to the music as refresh last bound it, not to a notification. */
    private var pillShowsMusic = false
    /** Refresh had nothing to bind the pill's island to: it still holds another's picture. */
    private var pillUnbound = false
    private var lastTrack = ""
    private var cachedCover: Bitmap? = null
    private var refreshPosted = false
    private var positionPosted = false
    private var destroyed = false
    private var configuredHeightDp = MiniPlayerConfig.visibleHeightDp(null)
    private var config = JSONObject(MiniPlayerConfig.defaultJson())
    private var forceHeaderRefresh = true
    private var lastPresentationLog = ""
    private var lastActive = false
    private val prefListener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
        configStale = true
        scheduleRefresh()
    }
    /** The config is read from preferences only when they change, not on every refresh. */
    private var configStale = true
    private val sessionListener = MediaSessionManager.OnActiveSessionsChangedListener { scheduleRefresh() }
    private val mediaListener = object : MediaController.Callback() {
        override fun onMetadataChanged(metadata: MediaMetadata?) {
            liveMetadata = metadata
            scheduleRefresh()
        }
        override fun onPlaybackStateChanged(state: PlaybackState?) {
            // Usable up to this very change: the gap is counted from here. Counted from the
            // last refresh that saw it usable, a track played through left that minutes old,
            // and QQ Music's stop between two tracks ended the music every time (#26, log
            // 2026-09-30: ended, and the same session back 220ms later).
            if (playbackUsable(liveState?.state) && !playbackUsable(state?.state)) {
                usableSeenAt = android.os.SystemClock.uptimeMillis()
            }
            liveState = state
            scheduleRefresh()
        }
        override fun onSessionDestroyed() {
            liveFor = null
            usableSeenAt = 0L
            scheduleRefresh()
        }
    }

    /** When the row's session last read as usable (uptime); 0 since it was chosen or destroyed. */
    private var usableSeenAt = 0L
    private val usableGapEnd = Runnable { refresh() }

    /**
     * The registered session's state and metadata, as its callbacks last handed them over.
     * Each read of a MediaController's own is a binder call into the system server - a refresh
     * made four or five, and on the lock screen's slow cores they came to ~2ms of the frame a
     * switch lands on (traced 2026-09-25). Another session's are still asked for.
     */
    private var liveFor: android.media.session.MediaSession.Token? = null
    private var liveState: PlaybackState? = null
    private var liveMetadata: MediaMetadata? = null

    private fun stateOf(c: MediaController): PlaybackState? =
        if (liveFor != null && c.sessionToken == liveFor) liveState else c.playbackState

    private fun metadataOf(c: MediaController): MediaMetadata? =
        if (liveFor != null && c.sessionToken == liveFor) liveMetadata else c.metadata

    /** The callbacks are [c]'s from here: what it has now, and what they bring after. */
    private fun followLive(c: MediaController?) {
        liveFor = null
        usableSeenAt = 0L
        handler.removeCallbacks(usableGapEnd)
        liveState = c?.playbackState
        liveMetadata = c?.metadata
        liveFor = c?.sessionToken
    }
    /** The stack's content top the clock was last given room by (Main.roomForRows). */
    private var clockTopAsked = Float.NaN

    private val preDraw = ViewTreeObserver.OnPreDrawListener { android.os.Trace.beginSection("MC islandsPreDraw"); try {
        recheckIfDetached()
        holdKept()
        holdRows()
        // The rows can settle after the stack last told the clock where they are - a row let out
        // is laid out a frame or more after the list changed. The clock is asked again then.
        val top = stackContentTop()
        if (top.isNaN() != clockTopAsked.isNaN() || kotlin.math.abs(top - clockTopAsked) > 2f) {
            clockTopAsked = top
            Main.reassertClockRoom()
        }
        updateVisibility()
        if (player?.visibility == View.VISIBLE) {
            position()
            followShortcuts()
        }
        updateFootBlur()
        updateDiscs()
        lottiesFollowSight()
        true
    } finally { android.os.Trace.endSection() } }

    private val followRelative = Matrix()
    private val followHost = Matrix()
    private var followRoot: WeakReference<View>? = null
    private var rowHeldOff = false
    private var shortcutRow: WeakReference<View>? = null

    /**
     * The torch and camera's motion and fade, on the pill, every frame. The pill hangs off the
     * window root, outside everything the OEM animates. Swiping up, keyguard_bottom_area fades
     * to a transitionAlpha of 0.05 and zooms to 0.9 (`op alphasweep`, 2026-09-24) - but the two
     * buttons also move on their own inside it, drawing in toward each other and rising less
     * than the row's zoom alone would carry them; following the row, the pill (filmed) rose
     * faster than they did and kept its width while they closed in. So the pill follows the
     * buttons themselves: its centre on the midpoint of where the two are drawn, its scale the
     * ratio of their drawn spacing to their resting spacing.
     *
     * In the full-screen doze the buttons are put away while the pill stays; there it takes only
     * keyguard_root_view's own zoom and fade, and it goes back to the buttons once they have
     * faded all the way back in after the wake - switching earlier, it dropped with their fade
     * and came back: a flash.
     */
    private fun followShortcuts() {
        val view = player ?: return
        // A spread without an island left in the pill owns its frame.
        if (spread != null && spread?.rowSeats == null) {
            view.setAnimationMatrix(null)
            lastFollow.fill(0f)
            return
        }
        // A flight's morph is not the pill's: the pill (and the small island coming up beside
        // it) still ride with the buttons while the flight is out.
        if (pillMorph() != null) {
            view.setAnimationMatrix(null)
            lastFollow.fill(0f)
            // The small island still in its place under the media card's morph: waiting for its
            // row, or coming and going there with no row.
            if (group != null) smallIsland?.let { placeSmallIsland(null, it.transitionAlpha) }
            return
        }
        if (shortcutRow?.get()?.isAttachedToWindow != true) findRow()?.let { shortcutRow = WeakReference(it) }
        val row = shortcutRow?.get() ?: return
        val keyguardRoot = followRoot?.get()
        followHost.reset()
        host.transformMatrixToGlobal(followHost)
        if (!followHost.invert(hostInverse)) return
        var fade = 1f
        var rowFade = 1f
        var aboveRoot = false
        var v: View? = row
        while (v != null && v !== host) {
            if (v === keyguardRoot) aboveRoot = true
            if (aboveRoot) fade *= v.alpha * v.transitionAlpha
            else rowFade *= v.alpha * v.transitionAlpha
            v = v.parent as? View
        }
        // Held with the buttons, for as long as they are: this runs before holdButtonsThroughDoze
        // each frame, and rowFade is whatever was last written - the wake's 0.04, or the 1 the
        // hold wrote a frame ago. Waking, the pill let go on one and took the other: the row
        // dropped to nothing and faded in beside buttons that stayed (filmed 2026-09-26).
        if (MiniPlayerScene.fullScreenAodActive || holdButtons) rowHeldOff = true
        // ...or until the PIN pad is up, which keeps the row's fade down for as long as it is.
        else if (rowHeldOff && (rowFade >= 0.99f || Main.bouncerShown())) rowHeldOff = false
        followRowFade = rowFade
        // The lock screen's editor button, up after a long press on the clock, is where the row
        // is and under it: the row goes as it comes, on its own fade, and comes back as it goes.
        val editShown = editButtonShown(row)
        fade *= 1f - editShown
        view.yieldTouches = editShown > 0.01f
        val matrix = followRelative
        // With a shortcut switched off the row rides on the one left, or on the row's own frame
        // with neither; it used to take only the keyguard's zoom then, and stood still while
        // the swipe up carried the buttons away.
        // Both switched on is not both drawn: with one of them not shown for a frame the pill
        // fell through to the keyguard's zoom alone and stayed down while the swipe up carried
        // the buttons off (#36). It rides on whichever one is drawn then, as with one switched off.
        val lUp = followable(left)
        val rUp = followable(right)
        val single = if (lUp != rUp) (if (lUp) left else right) else null
        if (!rowHeldOff && lUp && rUp) {
            followBranch = "pair"
            fade *= rowFade
            // Where each button is drawn now and where it rests, both in the host's pixels.
            if (!drawnCentre(left, drawnL) || !drawnCentre(right, drawnR)) return
            restCentre(left, restL)
            restCentre(right, restR)
            val restSpan = restR[0] - restL[0]
            if (kotlin.math.abs(restSpan) < 1f) return
            var scale = (drawnR[0] - drawnL[0]) / restSpan
            var mx = (drawnL[0] + drawnR[0]) / 2f - (restL[0] + restR[0]) / 2f
            var my = (drawnL[1] + drawnR[1]) / 2f - (restL[1] + restR[1]) / 2f
            // At rest the arithmetic gives 0.99999 and a hair of shift; writing that every frame
            // invalidated the pill every frame - a redraw that never stopped, blur and all.
            if (kotlin.math.abs(scale - 1f) < 0.0005f) scale = 1f
            if (kotlin.math.abs(mx) < 0.25f) mx = 0f
            if (kotlin.math.abs(my) < 0.25f) my = 0f
            matrix.reset()
            matrix.setTranslate(-(restL[0] + restR[0]) / 2f, -(restL[1] + restR[1]) / 2f)
            matrix.postScale(scale, scale)
            matrix.postTranslate((restL[0] + restR[0]) / 2f + mx, (restL[1] + restR[1]) / 2f + my)
        } else if (!rowHeldOff && single != null) {
            followBranch = if (single === left) "left" else "right"
            fade *= rowFade
            // Moved as its centre is, and zoomed about it as it is.
            if (!drawnCentre(single, drawnL)) return
            restCentre(single, restL)
            var scale = drawnZoom(single)
            var mx = drawnL[0] - restL[0]
            var my = drawnL[1] - restL[1]
            if (kotlin.math.abs(scale - 1f) < 0.0005f) scale = 1f
            if (kotlin.math.abs(mx) < 0.25f) mx = 0f
            if (kotlin.math.abs(my) < 0.25f) my = 0f
            matrix.reset()
            matrix.setTranslate(-restL[0], -restL[1])
            matrix.postScale(scale, scale)
            matrix.postTranslate(restL[0] + mx, restL[1] + my)
        } else if (!rowHeldOff && row.isShown) {
            followBranch = "row"
            fade *= rowFade
            // The row's own zoom and movement, as the keyguard's below.
            matrix.reset()
            row.transformMatrixToGlobal(matrix)
            matrix.postConcat(hostInverse)
            restOrigin(row, restL)
            matrix.preTranslate(-restL[0], -restL[1])
        } else if (keyguardRoot != null) {
            followBranch = if (rowHeldOff) "root/held" else "root"
            // The keyguard's own zoom only, as a matrix from its untransformed slot.
            matrix.reset()
            keyguardRoot.transformMatrixToGlobal(matrix)
            matrix.postConcat(hostInverse)
            restOrigin(keyguardRoot, restL)
            matrix.preTranslate(-restL[0], -restL[1])
        } else {
            followBranch = "none"
            matrix.reset()
        }
        fade = unheldInDoze(fade)
        followFade = fade
        placeSmallIsland(matrix, fade)
        // Into the pill's own frame: conjugated by its slot in the host.
        matrix.preTranslate(view.left.toFloat(), view.top.toFloat())
        matrix.postTranslate(-view.left.toFloat(), -view.top.toFloat())
        // The squeeze, inside that: about the pill's own centre in its slot, its nudge included.
        // In pixels, not shares: with a small island the row the squeeze measured is wider
        // than the pill, and its shares of the row are not the pill's.
        val sx = squeeze.pillScaleX(view.width.toFloat())
        val sy = squeeze.pillScaleY()
        val shift = squeeze.pillShiftPx()
        if (kotlin.math.abs(sx - 1f) > 0.0005f || kotlin.math.abs(sy - 1f) > 0.0005f
            || kotlin.math.abs(shift) > 0.25f) {
            pillSqueeze.setScale(sx, sy, view.translationX + view.width / 2f,
                view.translationY + view.height / 2f)
            pillSqueeze.postTranslate(shift, 0f)
            matrix.preConcat(pillSqueeze)
        }
        // Only a real change is written: each write invalidates the pill.
        matrix.getValues(followValues)
        if (!followValues.contentEquals(lastFollow)) {
            System.arraycopy(followValues, 0, lastFollow, 0, 9)
            if (matrix.isIdentity) view.setAnimationMatrix(null) else view.setAnimationMatrix(matrix)
        }
        // A notification flying out of the pill, or home into it, is the flight: the pill under
        // it stays out of sight until the flight lands on it.
        // Nor is it shown with another island's picture still in it, waiting to be bound.
        val pillFade = if (pillHeld() || exchangeHoldsPill() || pillUnbound) 0f else fade
        followPillFade = pillFade
        if (kotlin.math.abs(view.transitionAlpha - pillFade) > 0.002f) view.transitionAlpha = pillFade
    }

    /**
     * How much of the lock screen's editor entry is up, 0 to 1: its button in the bottom area
     * (custom_lockscreen_button, KeyguardBottomAreaInjector.showCustomLockscreenButton, a long
     * press on the clock), its alpha as it fades in and out. It sits where the row is, and the
     * row, drawn over it, hid it (2026-09-26).
     */
    private fun editButtonShown(row: View): Float {
        val button = editButton?.get()?.takeIf { it.isAttachedToWindow } ?: run {
            val id = row.resources.getIdentifier("custom_lockscreen_button", "id", "com.android.systemui")
            if (id == 0) return 0f
            row.findViewById<View>(id)?.also { editButton = WeakReference(it) } ?: return 0f
        }
        if (!button.isShown) return 0f
        return (button.alpha * button.transitionAlpha).coerceIn(0f, 1f)
    }

    private var editButton: WeakReference<View>? = null

    /** The editor's button is up over the row: its touches are its own. */
    private fun editButtonUp(): Boolean =
        shortcutRow?.get()?.let { editButtonShown(it) > 0.01f } == true

    /** What followShortcuts read and gave the pill last, for the doze trace and `op mini`. */
    private var followBranch = "-"
    private var followRowFade = 1f
    private var followPillFade = 1f
    /** The row's own fade, whatever holds the pill out of sight. */
    private var followFade = 1f

    private var footBlur: ColorOsFootBlur? = null

    /**
     * ColorOS 17 blurs the wallpaper toward the screen's foot while the capsule rests there, and
     * lets it clear as the cards come out of it. Behind everything in the window: only the
     * wallpaper is under it.
     */
    private fun updateFootBlur() {
        val locked = colorOs() && player?.visibility == View.VISIBLE && !MiniPlayerScene.aodActive &&
            !MiniPlayerScene.keyguardGoingAway && Main.keyguardLocked()
        val onLock = locked && !Main.coverSceneActive() &&
            config.optBoolean(MiniPlayerConfig.COLOROS_FOOT_BLUR, true)
        if (!onLock && footBlur == null) return
        val view = footBlur ?: ColorOsFootBlur(context).also {
            footBlur = it
            host.addView(it, 0, ViewGroup.LayoutParams(-1, it.footHeight))
        }
        val s = spread
        val out = s?.phase == SPREAD_OPENING || s?.phase == SPREAD_OPEN || pillMorph()?.toNative == true
        view.place(host.height)
        view.show(onLock && !out, animate = locked)
        // The spread and the pill's morph do not follow the buttons: the row is whole under them.
        view.follow(if (s != null || pillMorph() != null) 1f else followFade)
    }

    private val hostInverse = Matrix()
    private val discToScreen = Matrix()
    private val discInverse = Matrix()
    private val scratch = Matrix()
    private val pillSqueeze = Matrix()
    private val drawnL = FloatArray(2)
    private val drawnR = FloatArray(2)
    private val restL = FloatArray(2)
    private val restR = FloatArray(2)
    private val followValues = FloatArray(9)
    private val lastFollow = FloatArray(9)

    private val parentInverse = Matrix()

    /**
     * The buttons' motion (see followShortcuts) for a neighbour of theirs in [parent], into [out]
     * in its coordinates, and their fade: read apart from the pill, which may not be up.
     */
    fun followButtons(parent: View, out: Matrix): Float? {
        val drawn = listOf(left, right).filter(::followable)
        val first = drawn.firstOrNull() ?: shortcutRow?.get()?.takeIf { it.isShown } ?: return null
        val last = drawn.lastOrNull() ?: first
        out.reset()
        parent.transformMatrixToGlobal(out)
        if (!out.invert(parentInverse)) return null
        if (!drawnCentre(first, drawnL, parentInverse) || !drawnCentre(last, drawnR, parentInverse)) return null
        val origin = FloatArray(2).also { restOrigin(parent, it) }
        val a = restCentre(first)
        val b = restCentre(last)
        val span = b[0] - a[0]
        val scale = if (kotlin.math.abs(span) < 1f) drawnZoom(first, parentInverse) else (drawnR[0] - drawnL[0]) / span
        out.setTranslate(origin[0] - (a[0] + b[0]) / 2f, origin[1] - (a[1] + b[1]) / 2f)
        out.postScale(scale, scale)
        out.postTranslate((drawnL[0] + drawnR[0]) / 2f, (drawnL[1] + drawnR[1]) / 2f)
        var fade = 1f
        var v = if (drawn.isEmpty()) first else first.parent as? View
        while (v != null && v !== parent) {
            fade *= v.alpha * v.transitionAlpha
            v = v.parent as? View
        }
        return fade
    }

    /** A button the pill can take its motion from this frame: switched on, drawn, laid out. */    private fun followable(button: View): Boolean =
        !switchedOff(button) && button.isAttachedToWindow && button.isShown &&
            button.width > 0 && button.height > 0

    /** A view's centre as drawn, every ancestor's transform included, in host pixels. */
    private fun drawnCentre(v: View, out: FloatArray, inverse: Matrix = hostInverse): Boolean {
        if (!v.isAttachedToWindow || v.width <= 0) return false
        scratch.reset()
        v.transformMatrixToGlobal(scratch)
        scratch.postConcat(inverse)
        out[0] = v.width / 2f
        out[1] = v.height / 2f
        scratch.mapPoints(out)
        return true
    }

    /** The same centre with no transform anywhere: layout positions only. */
    private fun restCentre(v: View, out: FloatArray = FloatArray(2)): FloatArray {
        restOrigin(v, out)
        out[0] += v.width / 2f
        out[1] += v.height / 2f
        return out
    }

    private fun restOrigin(v: View, out: FloatArray) {
        var x = 0f
        var y = 0f
        var cur: View? = v
        while (cur != null && cur !== host) {
            val parent = cur.parent as? View
            x += cur.left - (parent?.scrollX ?: 0)
            y += cur.top - (parent?.scrollY ?: 0)
            cur = parent
        }
        out[0] = x
        out[1] = y
    }

    // ------------------------------------------------------------ the islands

    /** The row's islands in order: MUSIC_ISLAND, then notification keys. Set by refreshUnsafe. */
    private var islandKeys: List<String> = emptyList()

    /** The island in the pill. The one after it is the small island beside the pill. */
    private var selectedIsland: String? = null

    private var smallIsland: ShortcutDisc? = null
    private var smallKey: String? = null
    private var smallIconKey: Any? = null
    private val smallRest = FloatArray(2)
    private val smallFollow = Matrix()
    private val smallFollowValues = FloatArray(9)
    private val lastSmallFollow = FloatArray(9)
    private val islandListener: () -> Unit = { refresh() }

    /** The row as it was last laid out: where a notification let out of it had its place. */
    private var islandOrder: List<String> = emptyList()

    /**
     * [key] - let out of the row and not among the notes for now - kept where it was in the row,
     * not at its end. Appended, the island after it was the row's first: with three islands, the
     * second pulled up out of the pill had the first's picture come up in the small place instead
     * of the third's, and it went back to the third's once the notification was home (2026-09-25).
     */
    private fun keptInPlace(base: List<String>, key: String): List<String> {
        if (key in base) return base
        val at = islandOrder.indexOf(key)
        if (at < 0) return base + key
        val before = islandOrder.subList(0, at).toSet()
        val insertAt = base.indexOfLast { it in before } + 1
        return base.toMutableList().apply { add(insertAt, key) }
    }

    /** How many islands the row has while the pill is showing; one is the pill alone. */
    fun islandCount(): Int = if (player?.visibility == View.VISIBLE) islandKeys.size else 0

    fun selectedIsMusic(): Boolean = selectedIsland == MUSIC_ISLAND

    /**
     * The island a pull opens as a flight: the small island's, or the pill's. The music too,
     * once there are other islands in the row to stay behind; alone, it has the media card's
     * own morph (canDrag).
     */
    fun noteKeyFor(small: Boolean): String? =
        (if (small) smallKey else selectedIsland)?.takeIf { it != MUSIC_ISLAND || musicFlies() }

    /** For the touch log: the small island as a DOWN saw it, when there is one. */
    fun smallProbe(x: Float, y: Float): String? {
        val v = smallIsland ?: return null
        val xy = IntArray(2).also(host::getLocationOnScreen)
        val dist = kotlin.math.hypot(x - xy[0] - smallRest[0], y - xy[1] - smallRest[1]).toInt()
        return "sk=${smallKey?.takeLast(12)} v=${v.visibility} grow=$smallGrowing " +
            "at=${(xy[0] + smallRest[0]).toInt()},${(xy[1] + smallRest[1]).toInt()} dist=$dist " +
            "r=${discDiameter() / 2}"
    }

    /** For the touch log: why a notification could not be pulled out. */
    fun noteBusy(): String = "noteMorph=${noteMorphKey != null} morph=${morph != null} " +
        "flight=${flight != null} rowWait=${rowWaitKey != null}"

    /**
     * The row's first island, swiped to the row's right end: alone in the pill, the small
     * island gone. Only while it is still the one in the pill and still first.
     */
    private var aloneFirst: String? = null

    private fun firstAlone(keys: List<String>, selected: String?): Boolean =
        selected != null && aloneFirst == selected && keys.firstOrNull() == selected

    /**
     * Whether there is an island to switch to that way. The row has ends at both sides, each
     * an island alone in a full-width pill (2026-09-25, the user's choice): the first alone,
     * then first and second, second and third ... and the last alone. It used to go round,
     * and no island ever showed without a small one beside it.
     */
    private fun canSwitchIsland(next: Boolean): Boolean {
        val keys = islandKeys
        // Out as the list, the stack leaves only the pill's island to show (2026-11-16).
        if (keys.size < 2 || !rowPages()) return false
        // ColorOS goes round: the brackets either side are there whichever island is in.
        if (colorOs()) return true
        val at = keys.indexOf(selectedIsland).coerceAtLeast(0)
        return if (next) at < keys.size - 1 else at > 0 || !firstAlone(keys, selectedIsland)
    }

    /** The next island (a swipe to the left) or the one before it takes the pill. */
    fun switchIsland(next: Boolean, flingPx: Float = 0f) {
        // One island out as its card or not, a swipe switches the row's own islands: the card
        // stays as it is (2026-09-25).
        val keys = islandKeys
        if (!canSwitchIsland(next)) {
            resetIslandDrag()
            return
        }
        if (colorOs()) {
            if (!gooActive) switchGoo(next)
            return
        }
        val oldBig = selectedIsland
        val oldSmall = smallKey
        val at = keys.indexOf(selectedIsland).coerceAtLeast(0)
        // At the first island the pill keeps it: to the left the second comes out beside it,
        // to the right the one beside it goes into hiding where it is and the pill widens.
        val kept = if (next) firstAlone(keys, oldBig) else at == 0
        // The pill as the finger left it - narrowed, and leaning toward the small island - and
        // the small island as small as the pull had made it: the switch goes on from there.
        // From the rest frame, both jumped back first and the widening started with a hitch that
        // the small island growing into the pill never had (2026-09-25).
        val oldRest = if (kept) player?.let(::drawnPillBox) else null
        val smallSide = smallIsland?.takeIf { kept && islandDragging && it.visibility == View.VISIBLE }
            ?.shapeWidth?.toFloat() ?: 0f
        preferredSmall = null
        if (kept) {
            selectedIsland = keys[0]
            aloneFirst = if (next) null else keys[0]
        } else {
            aloneFirst = null
            selectedIsland = keys[at + if (next) 1 else -1]
        }
        refresh()
        // One goes into hiding and another comes out of it, as the super island's row does
        // (SwipeEventCoordinator) - with two islands too, now that either can be alone.
        startSwap(oldBig, oldSmall, if (next) SWAP_NEXT else SWAP_PREV,
            pillFrom = oldRest, pillStays = kept, pillKept = kept, smallFromSide = smallSide,
            flingPx = flingPx)
    }

    /** The pill's rest frame as islandDrag has it drawn: scaled about its centre, and nudged. */
    private fun drawnPillBox(view: MiniPlayerView): CoverMorphMotion.Box? {
        val r = view.restBoxOnScreen() ?: return null
        if (!islandDragging) return r
        val w = r.w * view.scaleX
        val h = r.h * view.scaleY
        return CoverMorphMotion.Box(r.cx() - w / 2f + view.nudgeX, r.cy() - h / 2f + view.nudgeY, w, h)
    }

    /**
     * A tap on the small island opens what it stands for, as a tap on the pill would: a
     * notification comes out as its own row. The music has no row of its own to open - its
     * small island is the pill's to take, so the tap brings it into the pill.
     */
    fun selectSmallIsland() { android.os.Trace.beginSection("MC t.selectSmall"); try {
        val key = smallKey ?: return
        // The music opens the cover from the small island as from the pill.
        if (key == MUSIC_ISLAND && config.getBoolean(MiniPlayerConfig.ENABLED)) {
            tapIsland(key)
            return
        }
        // With one island out as its card, a tap on another opens it in that one's stead.
        if (key != MUSIC_ISLAND || expandedKey() != null) {
            expandNote(key)
            return
        }
        val oldBig = selectedIsland
        selectedIsland = key
        refresh()
        startSwap(oldBig, key)
    } finally { android.os.Trace.endSection() } }

    /**
     * Whether a point on screen is on the small island's circle, a little slop included - less
     * than the gap to the camera's disc, so a tap on that disc's near edge stays the camera's.
     */
    fun smallIslandAt(x: Float, y: Float): Boolean {
        val v = smallIsland ?: return false
        // Out of sight under an exchange - the place it left, or the one it lands in - the place
        // is still the small island's to tap.
        if ((v.visibility != View.VISIBLE || smallKey == null) &&
            exchange?.seats?.small == null) return false
        val xy = IntArray(2).also(host::getLocationOnScreen)
        val r = discDiameter() / 2f + minOf(dp(6f), dp(MiniPlayerGeometry.DISC_GAP_DP) * 3 / 4)
        val dx = x - (xy[0] + smallRest[0])
        val dy = y - (xy[1] + smallRest[1])
        return dx * dx + dy * dy <= r * r
    }

    /**
     * The small island: the island after the pill's, as a circle of the same glass beside it,
     * showing its picture. It sits under the pill in the host, as the super island's small
     * island sits under its big one.
     */
    private fun updateSmallIsland(music: MediaController?, notes: List<LockIslands.Note>) { android.os.Trace.beginSection("MC updateSmall"); try {
        // ColorOS's capsule shows one island at a time: the others are a swipe away, not a circle.
        if (colorOs()) {
            if (smallKey != null || smallIsland?.visibility == View.VISIBLE) hideSmallIsland()
            return
        }
        // A notification folding back into the small island's place, or pulled out of it and
        // not let go yet, holds that place for as long as its flight is out: whatever was
        // there shrinks away and the flight lands in it. One that has left for good (a tap, a
        // committed pull) frees it: the next island comes up there while the flight is still
        // on its way, and with none the pill takes the room back - the first version held the
        // place empty till the flight had settled, and the next one popped up half a second
        // after (filmed 2026-09-25).
        val flying = noteMorphKey?.takeIf { flight != null }
        val held = flying?.takeIf { !flightOut }
        val keys = if (flying != null && flightOut) islandKeys - flying else islandKeys
        val preferred = preferredSmall?.takeIf { it in keys && it != selectedIsland }
        // A switch running: the small place is whoever the seats give it to - an island still on
        // its way there included, out of sight until it lands (exchangeHoldsSmall) - and nothing
        // else: with two islands, a circle came up beside the pill for every switch (2026-09-25).
        val seated = exchange?.seats
        // Anything else putting another island in the pill ends the first's being alone.
        if (aloneFirst != null && aloneFirst != selectedIsland) aloneFirst = null
        val key = when {
            seated != null -> seated.small?.takeIf { it != selectedIsland && it in islandKeys }
            held != null && held != selectedIsland -> held
            keys.size < 2 -> null
            preferred != null -> preferred
            // The first swiped alone, or the last with none after it: the pill alone (canSwitchIsland).
            firstAlone(keys, selectedIsland) -> null
            else -> keys.getOrNull(keys.indexOf(selectedIsland).coerceAtLeast(0) + 1)
        }
        val previous = smallKey
        smallKey = key
        // Gone from the row: updateVisibility shrinks it away rather than cutting it.
        if (key == null) return
        val d = discDiameter()
        val frame = discFrame(d)
        val view = smallIsland ?: ShortcutDisc(context).also {
            smallIsland = it
            // Right after the lock screen's layer, which puts it just under the pill.
            host.addView(it, lockScreenLayerIndex(), ViewGroup.LayoutParams(frame, frame))
        }
        if (!smallWide && (view.layoutParams.width != frame || view.layoutParams.height != frame)) {
            view.layoutParams = view.layoutParams.apply { width = frame; height = frame }
        }
        view.dress(MiniPlayerRuntime.materialGeneration) { MiniPlayerRuntime.material(it, loader) }
        if (swap == null && !islandDragging && !smallGrowing && landingBox == null) view.setShape(d, d)
        // The one showing, going for a flight coming in, goes as itself: it keeps its picture
        // while it shrinks away. It used to take the incoming one's at once - and, asked only
        // while it still showed, took it anyway on the next refresh, mid-shrink. It takes the
        // flight's picture once the flight is landing on it (flightLanding).
        if (key == held && !flightLanding) return
        val showing = view.visibility == View.VISIBLE && !(smallGrowing && smallGrow.target == 0f)
        val note = if (key == MUSIC_ISLAND) null
            else notes.firstOrNull { it.key == key } ?: LockIslands.noteFor(key)
        // A focus template's own picture for the small island, moving if it moves; bare as the
        // super island draws it.
        // Every notification's picture comes cut or whole already (LockIslands.roundIcon).
        view.setIconBare(note != null)
        // The pill's own Lottie, not the plugin's smaller one for its small island: the two
        // files draw at different sizes on their canvases, and in the same box the small island's
        // stopwatch came out smaller than the pill's (2026-09-25).
        val moving = focusLottie(view, note?.anim)
        view.setLive(liveArt(view, note?.live))
        val picture: Any? = if (key == MUSIC_ISLAND) (thumbShown ?: cachedCover) else moving ?: note?.icon
        // Another island in a small island that is showing, nothing else moving it (a switch
        // animates its own): it comes up anew in the place rather than just changing its picture.
        if (previous != null && previous != key && showing && swap == null && !islandDragging &&
            held == null && !snapSmallOnce) regrowSmall()
        if (picture !== smallIconKey) {
            smallIconKey = picture
            view.setIcon(when (picture) {
                is Bitmap -> android.graphics.drawable.BitmapDrawable(context.resources, picture)
                is android.graphics.drawable.Drawable -> picture
                else -> null
            })
        }
    } finally { android.os.Trace.endSection() } }

    private fun hideSmallIsland() {
        clearSmallNudge()
        smallKey = null
        smallGrowing = false
        smallIsland?.let { if (it.visibility != View.GONE) it.visibility = View.GONE }
    }

    /** A notification just folded back in, not yet given back by the stack: it keeps its place. */
    private val returning = LinkedHashMap<String, Long>()

    /** The notification last folded back in: it stays the small island until the row moves on. */
    private var preferredSmall: String? = null

    /** The next visibility pass shows the small island at once: a flight has just landed there. */
    private var snapSmallOnce = false

    /**
     * The flight has left the small island's place for good - a tap, or a pull let go past
     * the threshold - and the place is the row's again. Until then it is the flight's to come
     * back to.
     */
    private var flightOut = false

    /**
     * The flight is on its last stretch home: the real small island is already in its place
     * under it and the flight fades off it. Swapped only once it had landed, the glass's
     * refraction and the picture both changed on that frame (filmed 2026-09-25).
     */
    private var flightLanding = false

    /**
     * Landing, the small island is the flight's shape frame by frame - through the spring's
     * overshoot and back - and not its own rest circle: the flight fades off an island moving
     * exactly as it does. Put at rest under the flight, the small island stood still while the
     * flight went through the overshoot invisible, and the landing had no give at all, where
     * the pill's has (2026-09-25). On screen; null when not landing.
     */
    private var landingBox: CoverMorphMotion.Box? = null

    /**
     * The small island's pulse, the super island's smallIslandScaleAnimation: when the island out
     * as its card goes back into hiding - no place in the row for it - the small island swells to
     * 1.1 and back, to say the row still holds something (triggerScaleAnimationAfterExpandedHidden,
     * the phone's; a tablet pulses the big island). Each way sinInOut 200ms after 100ms, as
     * FolmeEase.sinInOut(200) with the 100ms delay the plugin gives both halves. Stopped when
     * the small place changes hands.
     */
    private var pulseKey: String? = null
    private var pulseAt = 0L

    private val pulseFrame = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) { android.os.Trace.beginSection("MC pulse"); try {
            if (pulseKey == null) return
            smallPulse()
            followShortcuts()
            if (pulseKey != null) Choreographer.getInstance().postFrameCallback(this)
        } finally { android.os.Trace.endSection() } }
    }

    private fun startSmallPulse(key: String?) {
        if (key == null) return
        pulseKey = key
        pulseAt = android.os.SystemClock.uptimeMillis()
        Choreographer.getInstance().removeFrameCallback(pulseFrame)
        Choreographer.getInstance().postFrameCallback(pulseFrame)
        MiniPlayerRuntime.noteTouch("pulse small=${key.takeLast(6)}")
    }

    /** The pulse's scale now; 1 with none, and ends it once over or once the small place is another's. */
    private fun smallPulse(): Float {
        val key = pulseKey ?: return 1f
        if (smallKey != key) {
            pulseKey = null
            return 1f
        }
        val t = (android.os.SystemClock.uptimeMillis() - pulseAt).toFloat()
        fun sinInOut(x: Float) = (1f - kotlin.math.cos(Math.PI.toFloat() * x.coerceIn(0f, 1f))) / 2f
        val up = PULSE_DELAY_MS + PULSE_MS
        val hold = up + PULSE_DELAY_MS
        return when {
            t < PULSE_DELAY_MS -> 1f
            t < up -> 1f + (PULSE_SCALE - 1f) * sinInOut((t - PULSE_DELAY_MS) / PULSE_MS)
            t < hold -> PULSE_SCALE
            t < hold + PULSE_MS -> PULSE_SCALE - (PULSE_SCALE - 1f) * sinInOut((t - hold) / PULSE_MS)
            else -> {
                pulseKey = null
                1f
            }
        }
    }

    /** The small island on its rest place, carried by the row's motion as the pill is. */
    private fun placeSmallIsland(follow: Matrix?, fade: Float) {
        val v = smallIsland ?: return
        if (v.visibility != View.VISIBLE) return
        // Its frame is centred on its rest place; a switch only widens the frame, never moves it.
        val fw = if (v.width > 0) v.width else v.layoutParams.width
        val fh = if (v.height > 0) v.height else v.layoutParams.height
        landingBox?.let { box ->
            // The flight's shape, where the flight draws it: the morph places both.
            val xy = IntArray(2).also(host::getLocationOnScreen)
            val lw = maxOf(v.layoutParams.width, fw)
            val lh = maxOf(v.layoutParams.height, fh)
            v.translationX = box.cx() - xy[0] - lw / 2f - v.left
            v.translationY = box.cy() - xy[1] - lh / 2f - v.top
            v.scaleX = 1f
            v.scaleY = 1f
            // Whole: it may have been shrinking away for the flight when the flight came in -
            // left at that alpha (0.08), the landing had nothing under the flight (2026-09-25).
            if (v.alpha != 1f) v.alpha = 1f
            v.setIconAlpha(1f)
            v.setShape(box.w.roundToInt().coerceAtLeast(1), box.h.roundToInt().coerceAtLeast(1), 0)
            if (lastSmallFollow.any { it != 0f }) {
                lastSmallFollow.fill(0f)
                v.setAnimationMatrix(null)
            }
            if (kotlin.math.abs(v.transitionAlpha - fade) > 0.002f) v.transitionAlpha = fade
            return
        }
        // The camera pushing on the row takes the small island back first: it is the row's end.
        // A push on it moves it aside.
        val d = discDiameter().toFloat()
        val offX = -squeeze.rowGivePx(1) + smallDx + smallNudgeX() + squeeze.smallShift() * d +
            squeeze.smallPushPx()
        val offY = smallNudgeY()
        var tx = smallRest[0] - fw / 2f - v.left + offX
        var ty = smallRest[1] - fh / 2f - v.top + offY
        // Flattened by the pill, by its shape - a scale would draw its edge jagged - when nothing
        // else is shaping it this frame.
        if (swap == null && !smallGrowing && !islandDragging && group?.inPlace != true) {
            v.setShape((d * squeeze.smallShapeX()).roundToInt().coerceAtLeast(1),
                (d * squeeze.smallShapeY()).roundToInt().coerceAtLeast(1), 0)
        }
        // A finger on it sinks it about its centre, which is its frame's centre; the pulse
        // swells it the same way.
        val swell = squeeze.smallSwell() * smallPulse()
        if (kotlin.math.abs(v.scaleX - swell) > 0.0005f) {
            v.scaleX = swell
            v.scaleY = swell
        }
        // At rest on whole pixels, as the pill and the discs are, or its rim is cut into steps.
        if (offX == 0f && offY == 0f && swell == 1f && (follow == null || follow.isIdentity)) {
            tx = kotlin.math.round(tx)
            ty = kotlin.math.round(ty)
            if (v.translationX != tx) v.translationX = tx
            if (v.translationY != ty) v.translationY = ty
        }
        if (kotlin.math.abs(v.translationX - tx) > 0.25f) v.translationX = tx
        if (kotlin.math.abs(v.translationY - ty) > 0.25f) v.translationY = ty
        if (follow == null || follow.isIdentity) {
            if (lastSmallFollow.any { it != 0f }) {
                lastSmallFollow.fill(0f)
                v.setAnimationMatrix(null)
            }
        } else {
            smallFollow.set(follow)
            smallFollow.preTranslate(v.left.toFloat(), v.top.toFloat())
            smallFollow.postTranslate(-v.left.toFloat(), -v.top.toFloat())
            smallFollow.getValues(smallFollowValues)
            if (!smallFollowValues.contentEquals(lastSmallFollow)) {
                System.arraycopy(smallFollowValues, 0, lastSmallFollow, 0, 9)
                v.setAnimationMatrix(smallFollow)
            }
        }
        if (kotlin.math.abs(v.transitionAlpha - fade) > 0.002f) v.transitionAlpha = fade
    }

    /**
     * The small island under a finger that has not opened or switched anything: it follows,
     * rubber-banded as the pill is, any way round, pressing on the camera and the pill; let go,
     * it springs home. In hundreds of pixels, as the pill's nudge spring runs.
     */
    private val smallNudgeXs = Jelly(SMALL_NUDGE_RESPONSE, SMALL_NUDGE_DAMPING)
    private val smallNudgeYs = Jelly(SMALL_NUDGE_RESPONSE, SMALL_NUDGE_DAMPING)
    private var smallNudging = false
    private var smallNudgeLast = 0L

    private fun smallNudgeX() = smallNudgeXs.value * 100f
    private fun smallNudgeY() = smallNudgeYs.value * 100f

    private val smallNudgeFrame = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) { android.os.Trace.beginSection("MC smallNudge"); try {
            if (!smallNudging) return
            val dt = if (smallNudgeLast == 0L) 1f / 120f
                else ((frameTimeNanos - smallNudgeLast) / 1e9f).coerceIn(0f, 0.05f)
            smallNudgeLast = frameTimeNanos
            smallNudgeXs.step(dt)
            smallNudgeYs.step(dt)
            if (smallNudgeXs.atRest() && smallNudgeYs.atRest()) smallNudging = false
            else Choreographer.getInstance().postFrameCallback(this)
            nudgedSmall()
        } finally { android.os.Trace.endSection() } }
    }

    /** Where the finger has pulled the small island to, in pixels; the caller rubber-bands it. */
    fun setSmallNudge(x: Float, y: Float) {
        holdSmallNudge()
        smallNudgeXs.value = x / 100f; smallNudgeXs.target = smallNudgeXs.value; smallNudgeXs.velocity = 0f
        smallNudgeYs.value = y / 100f; smallNudgeYs.target = smallNudgeYs.value; smallNudgeYs.velocity = 0f
        nudgedSmall()
    }

    /** A finger on a small island still springing home: it stays where it is, under the finger. */
    fun holdSmallNudge() {
        smallNudging = false
        Choreographer.getInstance().removeFrameCallback(smallNudgeFrame)
    }

    val smallNudgeNow: Pair<Float, Float> get() = smallNudgeX() to smallNudgeY()

    /** Home with the finger's own speed, so a fling carries past the place and back. */
    fun springSmallNudgeBack(vx: Float, vy: Float) {
        if (smallNudgeXs.value == 0f && smallNudgeYs.value == 0f) return
        smallNudgeXs.target = 0f
        smallNudgeYs.target = 0f
        smallNudgeXs.velocity = vx / 100f
        smallNudgeYs.velocity = vy / 100f
        if (!smallNudging) {
            smallNudging = true
            smallNudgeLast = 0L
            Choreographer.getInstance().postFrameCallback(smallNudgeFrame)
        }
    }

    /**
     * Straight home: the small island is going, or something else is moving it now. Only the
     * springs: the next frame places it. Laying the row out from here brought the discs back
     * on a controller being destroyed, which removes them first.
     */
    private fun clearSmallNudge() {
        holdSmallNudge()
        for (spring in arrayOf(smallNudgeXs, smallNudgeYs)) {
            spring.value = 0f
            spring.target = 0f
            spring.velocity = 0f
        }
    }

    /** The row again, this frame: the squeeze first, then the small island placed by it. */
    private fun nudgedSmall() {
        updateDiscs()
        if (player?.visibility == View.VISIBLE) followShortcuts()
    }

    private fun removeSmallIsland() {
        clearSmallNudge()
        ghostPill?.let { runCatching { host.removeView(it) } }
        ghostPill = null
        ghostDisc?.let { runCatching { host.removeView(it) } }
        ghostDisc = null
        smallIsland?.let { runCatching { host.removeView(it) } }
        smallIsland = null
        smallKey = null
        smallIconKey = null
    }

    // ------------------------------------------------------------ islands in motion

    /**
     * An island switch in flight, as the super island switches (DynamicIslandAnimationDelegate,
     * CHANGE_EASE): the pill grows into its new island out of where that island was - the
     * small island's circle, or the pill's own left end for one coming back out of the stack -
     * while the island it held shrinks under it into the small island's place. Both are frames
     * changing size, never a scale, so the glass stays at its own pixels.
     */
    private class Swap(
        val pillFrom: CoverMorphMotion.Box,
        val pillTo: CoverMorphMotion.Box,
        /**
         * SMALL_FROM_PILL: the small island forms out of the pill's place (it was the pill's).
         * SMALL_POP: another island comes up in the small place. SMALL_EMERGE: the next one
         * slides out from under the pill's end, as the super island's HiddenToSmallIsland.
         * SMALL_KEPT: it is the one that was there, and the switch leaves it alone.
         */
        val smallMode: Int,
        /** SWAP_PAIR: two islands trading places. SWAP_NEXT / SWAP_PREV: a row of three or more. */
        val kind: Int = SWAP_PAIR,
        /** The pill's place is an expanded switch's card's to land in: the switch leaves its frame alone. */
        val holdPill: Boolean = false,
        /**
         * The pill keeps its island and only its width changes: the row's first island alone
         * gaining a small island beside it, or losing it (switchIsland). Its content stays.
         */
        val pillKept: Boolean = false,
        /**
         * ColorOS: the island leaving the capsule went to its card and the next takes the capsule
         * as a notification comes in - out of the capsule's own middle, scaled up, faded and
         * blurred in (applyPopIn) - not grown out of a circle at its left end, its lines fading
         * in over an empty glass (the user, 2026-10-24).
         */
        val popIn: Boolean = false,
    ) {
        /** The pill's frame: CHANGE_EASE out of the small island, APPEAR_EASE out of the middle. */
        val spring = (if ((kind == SWAP_PREV || popIn) && !pillKept) Jelly(APPEAR_RESPONSE, APPEAR_DAMPING)
            else Jelly(SWAP_RESPONSE, SWAP_DAMPING)).apply { value = 0f; target = 1f }
        /** The small island's part: CHANGE_EASE forming out of the pill, APPEAR_EASE emerging. */
        val small = (if (smallMode == SMALL_EMERGE) Jelly(APPEAR_RESPONSE, APPEAR_DAMPING)
            else Jelly(SWAP_RESPONSE, SWAP_DAMPING)).apply { value = 0f; target = 1f }
        /** Out of the middle, the content comes into focus on HIDDEN_EASE, 100ms late. */
        val contentIn = Jelly(HIDDEN_RESPONSE, HIDDEN_DAMPING).apply { value = 0f; target = 1f }
        /** The old big island into the middle: its frame on SHOW_EASE, its content on ALPHA_EASE. */
        val ghostBox = Jelly(SHOW_RESPONSE, SHOW_DAMPING).apply { value = 0f; target = 1f }
        val ghostContent = Jelly(ALPHA_RESPONSE, ALPHA_DAMPING).apply { value = 0f; target = 1f }
        /** The old small island going into hiding where it is, on HIDDEN_EASE. */
        val ghostDisc = Jelly(HIDDEN_RESPONSE, HIDDEN_DAMPING).apply { value = 0f; target = 1f }
        /** ColorOS: the old big island's stand-in going the way popIn brings one in, backwards. */
        var poppingOut = false

        /** How far popIn would be at this point of the way out: its path played backwards. */
        fun popOutAt(now: Long): Float {
            val i = ((now - started) * POP_PATH_HZ / 1000L).toInt()
            return POP_IN_PATH[(POP_IN_PATH.size - 1 - i).coerceAtLeast(0)]
        }
        var ghostFrom: CoverMorphMotion.Box? = null
        var ghost = false
        var disc = false
        /** The stand-in goes into the small island's place (BigIslandToSmallIsland), on [small]. */
        var ghostSmall = false
        /** The island the stand-in is: the one that left the pill for the small place. */
        var ghostKey: String? = null
        /** The stand-in's second button as it set out: 1 if it was the big island alone. */
        var ghostSecond = 0f
        /** The width the old small island's stand-in starts from; 0 is its whole size. */
        var discFromSide = 0f
        var started = 0L
        var last = 0L

        /**
         * SWAP_UPDATE, ColorOS's MultiWidthAnimController: the width (in capsule heights) set off
         * from the old island's toward the new one's at a kick inward, so it dips and comes back
         * out; the old content goes on [oldScale]/[oldAlpha]/[oldBlur] (0 to 1) from the start, the
         * new one comes into focus on [newBlur] once the width turns round ([grown]).
         */
        val width = Jelly(UPDATE_WIDTH_RESPONSE, UPDATE_WIDTH_DAMPING)
        val oldScale = Jelly(UPDATE_OLD_SCALE_RESPONSE, UPDATE_DAMPING).apply { target = 1f }
        val oldAlpha = Jelly(UPDATE_OLD_ALPHA_RESPONSE, UPDATE_DAMPING).apply { target = 1f }
        val oldBlur = Jelly(UPDATE_OLD_BLUR_RESPONSE, UPDATE_DAMPING).apply { target = 1f }
        val newBlur = Jelly(UPDATE_NEW_BLUR_RESPONSE, UPDATE_DAMPING).apply { target = 1f }
        var grown = false
        /** The capsule as applyUpdate last drew it. */
        var drawn: CoverMorphMotion.Box? = null

        fun step(dt: Float, now: Long) {
            if (kind == SWAP_UPDATE) {
                width.step(dt)
                oldScale.step(dt)
                oldAlpha.step(dt)
                oldBlur.step(dt)
                if (!grown && width.velocity >= 0f) grown = true
                if (grown) newBlur.step(dt)
                return
            }
            spring.step(dt)
            small.step(dt)
            if (now - started >= CONTENT_IN_DELAY_MS) contentIn.step(dt)
            if (ghost) { ghostBox.step(dt); ghostContent.step(dt) }
            if (disc) ghostDisc.step(dt)
        }

        fun atRest(now: Long) = if (kind == SWAP_UPDATE) width.atRest() && grown && newBlur.atRest() &&
            oldAlpha.atRest() else spring.atRest() && small.atRest() &&
            (kind != SWAP_PREV || pillKept || (now - started >= CONTENT_IN_DELAY_MS && contentIn.atRest())) &&
            (!ghost || (ghostBox.atRest() && ghostContent.atRest())) && (!disc || ghostDisc.atRest()) &&
            (!poppingOut || (now - started) * POP_PATH_HZ / 1000L >= POP_IN_PATH.size)
    }

    private var swap: Swap? = null

    private val swapFrame = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) { android.os.Trace.beginSection("MC swap"); try {
            val s = swap ?: return
            val dt = if (s.last == 0L) 1f / 120f
                else ((frameTimeNanos - s.last) / 1e9f).coerceIn(0f, 0.05f)
            s.last = frameTimeNanos
            val now = android.os.SystemClock.uptimeMillis()
            s.step(dt, now)
            applySwap(s)
            if (s.atRest(now)) endSwap() else Choreographer.getInstance().postFrameCallback(this)
        } finally { android.os.Trace.endSection() } }
    }

    /** The small island on screen, at rest. */
    private fun smallBoxOnScreen(): CoverMorphMotion.Box {
        val xy = IntArray(2).also(host::getLocationOnScreen)
        val d = discDiameter().toFloat()
        return CoverMorphMotion.Box(xy[0] + smallRest[0] - d / 2f, xy[1] + smallRest[1] - d / 2f, d, d)
    }

    /**
     * Starts the switch that has just been made - [oldBig] was in the pill, [oldSmall] beside
     * it. Called after the refresh that put the new islands in, so the pill already holds the
     * new one and only its frame is still where the old one was.
     */
    private fun startSwap(oldBig: String?, oldSmall: String?, kind: Int = SWAP_PAIR,
                          intoSmall: Boolean = false,
                          /** One of the two places is an expanded switch's card's to land in (seatAtRest). */
                          holdPill: Boolean = false, holdSmall: Boolean = false,
                          /**
                           * The pill's island stays and goes on from [pillFrom], where a switch
                           * cut short by this one had got it to, to its rest.
                           */
                          pillFrom: CoverMorphMotion.Box? = null, pillStays: Boolean = false,
                          /** The pill's island is the same one: only its width goes (Swap.pillKept). */
                          pillKept: Boolean = false,
                          /** The small island going into hiding starts at this width (0: whole). */
                          smallFromSide: Float = 0f,
                          /** The finger's speed let go, px/s: the pill's frame starts at it. */
                          flingPx: Float = 0f,
                          /** ColorOS: the next island takes the capsule as a notification comes in (Swap.popIn). */
                          popIn: Boolean = false,
                          /** ColorOS: the old big island has nowhere on screen to go, so it pops out where it is. */
                          popOut: Boolean = false) {
        val view = player ?: return
        // A switch cut short goes on from what it was drawing, at its speed - the super island's
        // folme.to from the current value and velocity. Restarted from rest, the pill lost its
        // speed at every tap mid-switch, and an island shrinking into the small place (its
        // stand-in) jumped to a still circle there, or the pill grew out of that circle.
        val prev = swap
        val prevPillVel = prev?.takeIf { !it.holdPill }?.let { velocityOf(it.pillFrom, it.pillTo, it.spring) }
        val ghosting = prev?.takeIf { it.smallMode == SMALL_FROM_GHOST && it.ghostFrom != null &&
            it.ghostKey != null && !it.small.atRest() }
        val ghostNow = ghosting?.let(::ghostSmallBox)
        val ghostVel = ghosting?.let { velocityOf(it.ghostFrom!!, smallBoxOnScreen(), it.small) }
        // Still the small island's, it keeps its stand-in and its spring; decided below, once the
        // new switch's own stand-ins are known - there is one of each.
        val keepGhost = ghosting != null && smallKey == ghosting.ghostKey && !holdSmall &&
            kind != SWAP_NEXT && !intoSmall && !(kind == SWAP_PREV && oldSmall != null && oldSmall != smallKey)
        endSwap(keepGhosts = keepGhost)
        endRow()
        resetIslandDrag()
        clearSmallNudge()
        // A flight's morph is the flight's: the pill still switches under it.
        if (view.visibility != View.VISIBLE || morph != null && flight == null) {
            if (keepGhost) endGhosts()
            return
        }
        // Where the old big island was, before position() lays the pill out for the new row.
        val oldRest = view.restBoxOnScreen()
        val oldSmallBox = smallBoxOnScreen()
        val oldSmallRest = smallRest.copyOf()
        // The pill's size for the new row, as position() is about to lay it out. position() sets
        // the row's spring going toward it; the switch has the frame, so the spring stops again -
        // left running, it drew over the switch every frame and the pill went straight from its
        // old width to its new one instead of growing out of the small island (filmed 2026-09-25).
        position()
        endRow()
        val rest = view.restBoxOnScreen() ?: return
        val d = discDiameter().toFloat()
        val fromSmall = oldSmall != null && selectedIsland == oldSmall
        // The stand-in shrinking into the small place is the one growing into the pill now:
        // it grows from where it has got to.
        val fromGhost = fromSmall && ghostNow != null && selectedIsland == ghosting.ghostKey
        val from = when {
            pillStays -> pillFrom ?: rest
            // Out of hiding, the super island's HiddenToBigIsland: out of the middle.
            kind == SWAP_PREV -> cutoutBox(rest)
            fromGhost -> ghostNow
            fromSmall -> oldSmallBox
            else -> CoverMorphMotion.Box(rest.x, rest.y, d, rest.h)
        }
        val fromVel = when {
            pillStays && pillFrom != null -> prevPillVel
            fromGhost -> ghostVel
            else -> null
        }
        // Growing out of the small island's own circle with nothing to take its place: the circle
        // is the pill from here, not something left behind to shrink away under it.
        if (fromSmall && smallKey == null) setSmallShown(false, animate = false)
        // The pill held for a flight landing on it shows nothing of the island leaving it: that
        // island goes to the small place as a stand-in of itself, content and all, and the
        // small island takes over from it there. Formed out of the pill's place as a bare
        // circle, the island's picture came in only at the end - the music vanished from the
        // pill the moment the row was pulled and came back beside it (filmed 2026-09-25).
        val ghostToSmall = intoSmall && oldBig != null && smallKey == oldBig && oldRest != null
        val mode = when {
            keepGhost -> SMALL_FROM_GHOST
            smallKey == null || holdSmall -> SMALL_KEPT
            ghostToSmall -> SMALL_FROM_GHOST
            smallKey == oldBig -> SMALL_FROM_PILL
            smallKey != oldSmall -> if (kind == SWAP_NEXT) SMALL_EMERGE else SMALL_POP
            else -> SMALL_KEPT
        }
        val s = Swap(if (popIn) rest else from, rest, mode, kind, holdPill, pillKept, popIn)
        s.started = android.os.SystemClock.uptimeMillis()
        fromVel?.let { s.spring.velocity = springVelocity(it, from, rest) }
        if (fromVel == null && flingPx > 0f) {
            // The finger's speed as the frame's: its moving edge goes on at it - growing
            // or narrowing, whichever the switch does, the same way the finger went.
            val dx = rest.cx() - from.cx()
            val dw = rest.w - from.w
            s.spring.velocity = springVelocity(floatArrayOf(
                kotlin.math.sign(dx) * flingPx / 2f, kotlin.math.sign(dw) * flingPx), from, rest)
        }
        if (keepGhost) {
            val g = ghosting
            s.ghostFrom = g.ghostFrom
            s.ghostSmall = g.ghostSmall
            s.ghostKey = g.ghostKey
            s.ghostSecond = g.ghostSecond
            s.small.value = g.small.value
            s.small.velocity = g.small.velocity
            if (g.disc) {
                s.disc = true
                s.ghostDisc.value = g.ghostDisc.value
                s.ghostDisc.velocity = g.ghostDisc.velocity
            }
        }
        swap = s
        // The old big island into hiding (BigIslandToHidden): a stand-in of it, under the
        // row, shrinks into the middle while its content goes out of focus.
        if (kind == SWAP_NEXT && !pillKept && oldRest != null && oldBig != null && startGhost(oldBig, oldRest)) {
            s.ghostFrom = oldRest
            s.ghost = true
        }
        if (ghostToSmall && startGhost(oldBig, oldRest)) {
            s.ghostFrom = oldRest
            s.ghostSmall = true
            s.ghostKey = oldBig
            // Two buttons in the big island: it had them if it was alone there.
            s.ghostSecond = if (oldSmall == null) 1f else 0f
        }
        // Gone in a frame as the card was pulled down or the list folded (the user, 2026-11-18).
        if (popOut && !s.ghost && !s.ghostSmall && oldBig != null && oldBig != selectedIsland &&
            oldRest != null && startGhost(oldBig, oldRest)) {
            s.ghostFrom = oldRest
            s.poppingOut = true
        }
        // The old small island into hiding (SmallIslandToHidden): a stand-in of it, where it is.
        // Also when the island leaving the pill takes the small place from it: with three
        // islands, the small one was simply replaced there, gone in a frame (2026-09-25).
        if ((kind == SWAP_PREV || ghostToSmall) && oldSmall != null && oldSmall != smallKey &&
            startGhostDisc(oldSmall)) {
            s.disc = true
            s.discFromSide = smallFromSide
            if (smallKey == null) {
                // The first island left alone: the pill widens over the place the small island
                // had, which goes into hiding there - its stand-in where it was, the island itself
                // off at once rather than shrinking away a second time under it.
                ghostDisc?.let {
                    it.translationX = oldSmallRest[0] - it.layoutParams.width / 2f - it.left
                    it.translationY = oldSmallRest[1] - it.layoutParams.height / 2f - it.top
                }
                setSmallShown(false, animate = false)
            }
        }
        view.beginMorph(layoutOnly = true)
        if (mode != SMALL_KEPT) {
            // The switch has the small island now: whatever it was growing into, it stops.
            smallGrowing = false
            Choreographer.getInstance().removeFrameCallback(smallGrowFrame)
            smallGrow.value = 1f
            smallGrow.target = 1f
            smallGrow.velocity = 0f
            smallIsland?.let { if (it.visibility != View.VISIBLE) it.visibility = View.VISIBLE }
            widenSmallIsland(rest)
        }
        applySwap(s)
        Choreographer.getInstance().postFrameCallback(swapFrame)
    }

    /** A box moving from [a] to [b] on [spring], in pixels a second: its centre's x and its width. */
    private fun velocityOf(a: CoverMorphMotion.Box, b: CoverMorphMotion.Box, spring: Jelly): FloatArray =
        floatArrayOf(spring.velocity * (b.cx() - a.cx()), spring.velocity * (b.w - a.w))

    /**
     * [v] (velocityOf) as a switch spring's own speed from [from] to [to]: read off whichever
     * of the two moves further, and kept within what a tap mid-switch could have given it.
     */
    private fun springVelocity(v: FloatArray, from: CoverMorphMotion.Box, to: CoverMorphMotion.Box): Float {
        val dx = to.cx() - from.cx()
        val dw = to.w - from.w
        val span = if (kotlin.math.abs(dw) >= kotlin.math.abs(dx)) dw else dx
        if (kotlin.math.abs(span) < dp(4f)) return 0f
        val px = if (span == dw) v[1] else v[0]
        return (px / span).coerceIn(-SWAP_CARRY_MAX, SWAP_CARRY_MAX)
    }

    /** The camera cutout's stand-in: where an island hides, a small capsule mid-row. */
    private fun cutoutBox(rest: CoverMorphMotion.Box): CoverMorphMotion.Box {
        val side = rest.h * CUTOUT_SHARE
        return CoverMorphMotion.Box(rest.cx() - side / 2f, rest.cy() - side / 2f, side, side)
    }

    private fun swapBlurPx() = dp(SWAP_BLUR_DP).toFloat()

    /**
     * ColorOS's capsule taking another island where it stands (CapsuleItemPhysicalAnimator
     * createMultiCardSwapAnim): [old] is the content it showed at [oldRest], recorded before the
     * refresh that bound the new island. Called after that refresh.
     */
    private fun startUpdate(old: android.graphics.Picture?, oldRest: CoverMorphMotion.Box) {
        val view = player ?: return
        if (view.visibility != View.VISIBLE || gooActive || frameTaken() && !updating()) return
        // Taking over a running update: the content it was bringing into focus goes on from as
        // blurred and as faint as it was drawn (the recording has neither).
        val focus = swap?.takeIf { it.kind == SWAP_UPDATE }?.let(::updateFocus) ?: 1f
        endSwap()
        endRow()
        resetIslandDrag()
        clearSmallNudge()
        position()
        endRow()
        val rest = view.restBoxOnScreen() ?: return
        val s = Swap(oldRest, rest, SMALL_KEPT, SWAP_UPDATE)
        s.started = android.os.SystemClock.uptimeMillis()
        s.width.value = oldRest.w / rest.h
        s.width.target = rest.w / rest.h
        s.width.velocity = -dp(UPDATE_KICK_DP) / rest.h
        s.oldBlur.value = 1f - focus
        s.oldAlpha.value = 1f - MiniCardMorph.smooth(0f, 0.4f, focus)
        swap = s
        view.beginMorph(layoutOnly = true)
        // Not lifted to MORPH_Z as a card morph is: the control center or the shade over the
        // lock screen shares the host, and the capsule drew over it for the whole update.
        view.translationZ = 0f
        if (old != null) showOldContent(old, oldRest)
        applySwap(s)
        Choreographer.getInstance().postFrameCallback(swapFrame)
    }

    /** The old island's content over the capsule while it goes (SWAP_UPDATE), room left for its blur. */
    private var oldContent: OldContentView? = null

    private class OldContentView(context: Context, val room: Int) : View(context) {
        var picture: android.graphics.Picture? = null
        override fun onDraw(canvas: android.graphics.Canvas) {
            val p = picture ?: return
            canvas.translate(room.toFloat(), room.toFloat())
            canvas.drawPicture(p)
        }
    }

    private fun showOldContent(picture: android.graphics.Picture, at: CoverMorphMotion.Box) {
        val room = dp(UPDATE_BLUR_DP) * 2
        val w = picture.width + room * 2
        val h = picture.height + room * 2
        val view = oldContent?.takeIf { it.room == room } ?: OldContentView(context, room).also {
            oldContent?.let { old -> runCatching { host.removeView(old) } }
            oldContent = it
            host.addView(it, ViewGroup.LayoutParams(w, h))
        }
        // Right over the capsule, and under whatever is over the capsule (the control center).
        val pillAt = player?.let { host.indexOfChild(it) } ?: -1
        if (pillAt >= 0 && host.indexOfChild(view) != pillAt + 1) {
            host.removeView(view)
            host.addView(view, host.indexOfChild(player) + 1, ViewGroup.LayoutParams(w, h))
        }
        if (view.layoutParams.width != w || view.layoutParams.height != h) {
            view.layoutParams = view.layoutParams.apply { width = w; height = h }
        }
        view.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        view.layout(0, 0, w, h)
        view.picture = picture
        view.translationZ = 0f
        view.visibility = View.VISIBLE
        view.invalidate()
        placeOldContent(view, at.cx(), at.cy())
    }

    private fun placeOldContent(view: View, cx: Float, cy: Float) {
        val xy = IntArray(2).also(host::getLocationOnScreen)
        view.translationX = cx - xy[0] - view.layoutParams.width / 2f - view.left
        view.translationY = cy - xy[1] - view.layoutParams.height / 2f - view.top
    }

    private fun hideOldContent() {
        oldContent?.let {
            it.picture = null
            it.setRenderEffect(null)
            it.visibility = View.GONE
        }
    }

    /** How far the new island's content has come into focus, 0 to 1. */
    private fun updateFocus(s: Swap): Float = if (s.grown) s.newBlur.value.coerceIn(0f, 1f) else 0f

    private fun applyUpdate(s: Swap) {
        val view = player ?: return
        val to = s.pillTo
        val h = to.h
        val w = (s.width.value * h).coerceAtLeast(h)
        // The capsule stays on its place; a new one centred elsewhere gets there as it grows.
        val t = ((android.os.SystemClock.uptimeMillis() - s.started) / UPDATE_MOVE_MS).coerceIn(0f, 1f)
        val cx = lerp(s.pillFrom.cx(), to.cx(), MiniCardMorph.smooth(0f, 1f, t))
        val box = CoverMorphMotion.Box(cx - w / 2f, to.y, w, h)
        s.drawn = box
        if (pillLandingBox == null) view.setMorphFrame(box, h / 2f, 1f)
        val blurPx = dp(UPDATE_BLUR_DP).toFloat()
        val focus = updateFocus(s)
        view.setContentAlpha(MiniCardMorph.smooth(0f, 0.4f, focus))
        view.setContentBlur((1f - focus) * blurPx)
        oldContent?.takeIf { it.visibility == View.VISIBLE }?.let {
            val scale = lerp(1f, UPDATE_OLD_MIN_SCALE, s.oldScale.value.coerceIn(0f, 1f))
            it.scaleX = scale
            it.scaleY = scale
            // Faded with the pill (followPill's transitionAlpha): it is not the pill's child.
            it.alpha = (1f - s.oldAlpha.value).coerceIn(0f, 1f) * view.alpha * view.transitionAlpha
            val r = s.oldBlur.value.coerceIn(0f, 1f) * blurPx
            it.setRenderEffect(if (r < 0.5f) null
                else android.graphics.RenderEffect.createBlurEffect(r, r, android.graphics.Shader.TileMode.DECAL))
            placeOldContent(it, box.cx(), box.cy())
            if (s.oldAlpha.value >= 0.99f) hideOldContent()
        }
        // The brackets keep to the capsule's ends as it narrows and widens.
        if (islandKeys.size >= 2 && rowPages()) {
            gooShape.reset()
            ColorOsPill.neighbourPath(box, right = false, grow = 1f, out = gooOut(), stroke = gooStroke(), into = gooShape)
            ColorOsPill.neighbourPath(box, right = true, grow = 1f, out = gooOut(), stroke = gooStroke(), into = gooShape)
            showGoo(gooShape, box)
        }
    }

    /**
     * A notification's way into the capsule (Swap.popIn): the capsule as it comes up out of
     * nothing (applyAppear), scaled from its own middle, faded and blurred in. Faded as a whole
     * view, as there: the HyperOS backdrop blur ignores the glass layer's own alpha.
     */
    private fun applyPopIn(view: MiniPlayerView, rest: CoverMorphMotion.Box, spring: Float) {
        val p = spring.coerceIn(0f, 1.2f)
        val scale = APPEAR_SCALE + (1f - APPEAR_SCALE) * p
        val w = rest.w * scale
        val h = rest.h * scale
        val a = MiniCardMorph.smooth(APPEAR_FADE_FROM, 1f, p)
        view.alpha = a
        view.setAppearScale(scale)
        view.setMorphFrame(CoverMorphMotion.Box(rest.cx() - w / 2f, rest.cy() - h / 2f, w, h), h / 2f, a)
        view.setContentAlpha(a)
        view.setContentBlur((1f - a) * APPEAR_BLUR_DP * density())
    }

    private fun applySwap(s: Swap) {
        if (s.kind == SWAP_UPDATE) {
            applyUpdate(s)
            return
        }
        val view = player ?: return
        val p = s.spring.value
        val grown = lerpBox(s.pillFrom, s.pillTo, p)
        // Soft as the row's spring is: thinner while it widens fast, a touch taller coming back
        // off its overshoot (applyRow). The widening speed in pixels a second.
        val widening = s.spring.velocity * (s.pillTo.w - s.pillFrom.w)
        val squash = (widening / s.pillTo.w.coerceAtLeast(1f) * ROW_SQUASH)
            .coerceIn(-ROW_SQUASH_MAX, ROW_SQUASH_MAX)
        val h = grown.h * (1f - squash)
        val box = CoverMorphMotion.Box(grown.x, grown.y + (grown.h - h) / 2f, maxOf(grown.w, h), h)
        if (pillLandingBox != null || s.holdPill) {
            // The pill is under a flight landing on it, or waiting for a card to: that has its frame.
        } else if (s.pillKept) {
            view.setMorphFrame(box, box.h / 2f, 1f)
            view.setContentAlpha(1f)
        } else if (s.popIn) {
            applyPopIn(view, s.pillTo, p)
        } else if (s.kind == SWAP_PREV) {
            view.setMorphFrame(box, box.h / 2f, 1f)
            // Out of the middle: the content comes into focus as it arrives.
            val c = s.contentIn.value.coerceIn(0f, 1f)
            view.setContentAlpha(c)
            view.setContentBlur((1f - c) * swapBlurPx())
        } else {
            view.setMorphFrame(box, box.h / 2f, 1f)
            view.setContentAlpha(MiniCardMorph.smooth(0.35f, 0.9f, p))
        }
        applyGhost(s)
        applyGhostDisc(s)
        if (s.smallMode == SMALL_KEPT) return
        val small = smallIsland?.takeIf { it.visibility == View.VISIBLE && smallKey != null } ?: return
        val d = discDiameter().toFloat()
        val q = s.small.value
        if (s.smallMode == SMALL_FROM_GHOST) {
            // Under the stand-in, in its very shape, and in its place once it is there - through
            // the overshoot the stand-in has faded out of. Standing as a still circle under it,
            // the small island hid the overshoot and the landing had no give (2026-09-25).
            val box = ghostSmallBox(s)
            if (box != null) {
                val xy = IntArray(2).also(host::getLocationOnScreen)
                small.setShape(box.w.roundToInt().coerceAtLeast(1), box.h.roundToInt().coerceAtLeast(1),
                    (box.cx() - xy[0] - smallRest[0]).roundToInt())
            } else small.setShape(d.roundToInt(), d.roundToInt(), 0)
            small.setIconAlpha(1f)
            small.alpha = MiniCardMorph.smooth(GHOST_HANDOFF, 1f, q)
            return
        }
        if (s.smallMode == SMALL_EMERGE) {
            // Out from under the pill's end: from 0.6 of its size, sliding out to its place.
            val side = lerp(d * HIDDEN_SCALE, d, q).coerceAtLeast(1f).roundToInt()
            small.setShape(side, side, 0)
            small.setIconAlpha(MiniCardMorph.smooth(0.15f, 0.7f, q))
            small.alpha = MiniCardMorph.smooth(0f, 0.12f, q)
            smallDx = lerp(emergeDx(), 0f, q)
            followShortcuts()
            return
        }
        if (s.smallMode == SMALL_FROM_PILL) {
            val p = q
            // The pill's old island shrinking into the small island's place, under the new one.
            val xy = IntArray(2).also(host::getLocationOnScreen)
            val restCx = s.pillTo.cx() - xy[0]
            val w = lerp(s.pillTo.w, d, p).coerceAtLeast(d * 0.5f)
            val cx = lerp(restCx, smallRest[0], p)
            small.setShape(w.roundToInt(), d.roundToInt(), (cx - smallRest[0]).roundToInt())
            small.setIconAlpha(MiniCardMorph.smooth(0.55f, 1f, p))
            if (small.alpha != 1f) small.alpha = 1f
        } else {
            // A new small island coming up in its own place.
            val p = q
            val side = lerp(d * 0.4f, d, p).coerceAtLeast(1f).roundToInt()
            small.setShape(side, side, 0)
            small.setIconAlpha(MiniCardMorph.smooth(0.3f, 1f, p))
            small.alpha = MiniCardMorph.smooth(0f, 0.5f, p)
        }
    }

    /**
     * [keepGhosts]: a switch taking over this one's stand-ins where they are (startSwap), so
     * they are not put away for the frame between.
     */
    private fun endSwap(keepGhosts: Boolean = false) {
        if (gooActive && !gooHeld && !gooBeginning) endGoo()
        val s = swap ?: return
        swap = null
        Choreographer.getInstance().removeFrameCallback(swapFrame)
        player?.let {
            // A card morph that has taken the pill since keeps its frame: handed back to rest
            // under it, the pill stood bare in its place with the morph still running - its
            // content cleared by the morph, its glass whole (2026-09-25, `op mini` scene trace).
            // One landing on it has its frame, and hands it back itself (endPillLanding).
            if ((morph == null || flight != null) && pillLandingBox == null) it.endMorph()
            it.setContentAlpha(1f)
            it.setContentBlur(0f)
            if (s.popIn) {
                it.setAppearScale(1f)
                it.alpha = 1f
            }
        }
        hideOldContent()
        if (!keepGhosts) endGhosts()
        if (smallDx != 0f) {
            smallDx = 0f
            followShortcuts()
        }
        // A small island the switch left alone may be mid-grow on its own spring: not cut short.
        if (s.smallMode != SMALL_KEPT) restoreSmallIslandShape()
        schedulePosition()
        pendingExpand?.let { key ->
            pendingExpand = null
            if (selectedIsland == key) expandNote(key)
        }
    }

    // ---- the islands going into hiding

    /** A stand-in for the big island a switch sends into hiding: a pill of its own, under the row. */
    private var ghostPill: MiniPlayerView? = null

    /** A stand-in for the small island a switch sends into hiding. */
    private var ghostDisc: ShortcutDisc? = null

    /** The small island's offset from its place while it slides out from under the pill. */
    private var smallDx = 0f

    /** Where an emerging small island starts: its centre under the pill's end. */
    private fun emergeDx(): Float {
        val d = discDiameter().toFloat()
        return -(d * 0.8f + dp(MiniPlayerGeometry.DISC_GAP_DP))
    }

    /** Lowest in the row: under the small island, which is under the pill. */
    private fun ghostIndex(): Int {
        val small = smallIsland?.let { host.indexOfChild(it) }?.takeIf { it >= 0 }
        val pill = player?.let { host.indexOfChild(it) }?.takeIf { it >= 0 }
        return small ?: pill ?: lockScreenLayerIndex()
    }

    private fun startGhost(key: String, from: CoverMorphMotion.Box): Boolean {
        val view = ghostPill ?: MiniPlayerView(context).also {
            ghostPill = it
            host.addView(it, ghostIndex(), ViewGroup.LayoutParams(1, 1))
        }
        val w = from.w.roundToInt().coerceAtLeast(1)
        val h = from.h.roundToInt().coerceAtLeast(1)
        if (view.layoutParams.width != w || view.layoutParams.height != h) {
            view.layoutParams = view.layoutParams.apply { width = w; height = h }
        }
        val music = controller?.takeIf(::isUsable)
        val note = if (key == MUSIC_ISLAND) null
            else LockIslands.notes.firstOrNull { it.key == key } ?: LockIslands.noteFor(key)
        when {
            key == MUSIC_ISLAND && music != null -> bindMusic(view, music, config)
            note != null -> bindNote(view, note, config)
            else -> return false
        }
        view.setInteractionsEnabled(false)
        // At the pill's own content size: ColorOS's shorter capsule (shortcutScale) drew the
        // stand-in's picture and lines a quarter bigger than the pill's (filmed 2026-10-18).
        stylePillFace(view)
        view.visibility = View.VISIBLE
        view.alpha = 1f
        // Laid out now, as the flight is: new, it showed an empty frame until the next pass. Also
        // whenever its pieces changed size (the compact scale above): left to the next pass, the
        // stand-in kept them at its last size - ColorOS's swap showed it a quarter too big.
        if (!view.isLaidOut || view.isLayoutRequested || view.width != w || view.height != h) {
            view.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
            view.layout(0, 0, w, h)
        }
        view.beginMorph(layoutOnly = true)
        // Under the small island and the pill: the super island's hidden layer is the lowest.
        view.translationZ = 0f
        view.setMorphFrame(from, from.h / 2f, 1f)
        return true
    }

    /**
     * The island leaving the pill for the small place, this frame: CHANGE_EASE carries it past
     * the circle and back, and it squeezes with its speed as the pill widening does (applySwap)
     * - a touch taller while it narrows fast.
     */
    private fun ghostSmallBox(s: Swap): CoverMorphMotion.Box? {
        val from = s.ghostFrom ?: return null
        val to = smallBoxOnScreen()
        val g = s.small.value
        val shrunk = lerpBox(from, to, g)
        val narrowing = s.small.velocity * (to.w - from.w)
        val squash = (narrowing / from.w.coerceAtLeast(1f) * ROW_SQUASH)
            .coerceIn(-ROW_SQUASH_MAX, ROW_SQUASH_MAX)
        val h = shrunk.h * (1f - squash)
        return CoverMorphMotion.Box(shrunk.x, shrunk.y + (shrunk.h - h) / 2f, shrunk.w, h)
    }

    private fun applyGhost(s: Swap) {
        if (s.poppingOut) {
            val view = ghostPill ?: return
            applyPopIn(view, s.ghostFrom ?: return, s.popOutAt(android.os.SystemClock.uptimeMillis()))
            return
        }
        if (s.ghostSmall) {
            // BigIslandToSmallIsland, on CHANGE_EASE: the island's own pill shrinks into the
            // small island's circle, its lines going first and its picture staying.
            val view = ghostPill ?: return
            val g = s.small.value
            val box = ghostSmallBox(s) ?: return
            view.setMorphFrame(box, box.h / 2f, 1f)
            // Its second button, there while it was the big island, goes as it shrinks - with
            // the text making room back, the middle island's way (MiniPlayerView.applySecond).
            // Made without it, the stand-in dropped the button the moment the switch began: the
            // stopwatch's left button gone in a frame as the cover was pulled down (2026-09-26).
            view.setSecondProgress(s.ghostSecond * (1f - MiniCardMorph.smooth(0f, 0.5f, g)))
            view.setTextAlpha(1f - MiniCardMorph.smooth(0f, 0.5f, g))
            view.alpha = 1f - MiniCardMorph.smooth(GHOST_HANDOFF, 1f, g)
            return
        }
        if (!s.ghost) return
        val view = ghostPill ?: return
        val from = s.ghostFrom ?: return
        val g = s.ghostBox.value
        val box = lerpBox(from, cutoutBox(s.pillTo), g)
        view.setMorphFrame(box, box.h / 2f, 1f - MiniCardMorph.smooth(0.35f, 0.9f, g))
        val a = s.ghostContent.value.coerceIn(0f, 1f)
        view.setContentAlpha(1f - a)
        view.setContentBlur(a * swapBlurPx())
    }

    private fun startGhostDisc(key: String): Boolean {
        val d = discDiameter()
        val frame = discFrame(d)
        val disc = ghostDisc ?: ShortcutDisc(context).also {
            ghostDisc = it
            host.addView(it, ghostIndex(), ViewGroup.LayoutParams(frame, frame))
        }
        if (disc.layoutParams.width != frame || disc.layoutParams.height != frame) {
            disc.layoutParams = disc.layoutParams.apply { width = frame; height = frame }
        }
        disc.dress(MiniPlayerRuntime.materialGeneration) { MiniPlayerRuntime.material(it, loader) }
        val picture: Any? = if (key == MUSIC_ISLAND) (thumbShown ?: cachedCover)
            else LockIslands.notes.firstOrNull { it.key == key }?.icon ?: LockIslands.noteFor(key)?.icon
        disc.setIconBare(key != MUSIC_ISLAND)
        disc.setIcon(when (picture) {
            is Bitmap -> android.graphics.drawable.BitmapDrawable(context.resources, picture)
            is android.graphics.drawable.Drawable -> picture
            else -> null
        })
        disc.setShape(d, d)
        disc.setIconAlpha(1f)
        disc.alpha = 1f
        disc.translationX = smallRest[0] - frame / 2f - disc.left
        disc.translationY = smallRest[1] - frame / 2f - disc.top
        disc.visibility = View.VISIBLE
        return true
    }

    private fun applyGhostDisc(s: Swap) {
        if (!s.disc) return
        val disc = ghostDisc ?: return
        val d = discDiameter().toFloat()
        val h = s.ghostDisc.value.coerceIn(0f, 1f)
        val start = if (s.discFromSide > 0f) s.discFromSide else d
        val side = lerp(start, d * HIDDEN_SCALE, h).coerceAtLeast(1f).roundToInt()
        disc.setShape(side, side)
        disc.alpha = 1f - h
    }

    private fun endGhosts() {
        ghostPill?.let {
            it.endMorph()
            it.setContentBlur(0f)
            it.setContentAlpha(1f)
            it.setAppearScale(1f)
            it.alpha = 1f
            it.visibility = View.GONE
        }
        ghostDisc?.visibility = View.GONE
    }

    /** Room in the small island's frame for a shape as wide as the pill, where the pill is. */
    private fun widenSmallIsland(rest: CoverMorphMotion.Box) {
        val small = smallIsland ?: return
        val xy = IntArray(2).also(host::getLocationOnScreen)
        val reach = kotlin.math.abs(rest.cx() - xy[0] - smallRest[0]) + rest.w / 2f
        val wide = maxOf(discFrame(discDiameter()), (reach * 2f + dp(16f)).roundToInt())
        resizeSmallIsland(small, wide, small.layoutParams.height)
        smallWide = true
    }

    /**
     * The small island's frame to a new size now, about the centre it is drawn at. Set only in
     * its layout params, the size took the next layout pass, and for the frame before it the
     * island was placed by one size and drawn at the other - a jump sideways as it grew for a
     * flight or went back to its circle. From TakeKazeX's PR #15.
     */
    private fun resizeSmallIsland(small: ShortcutDisc, width: Int, height: Int) {
        if (small.layoutParams.width != width || small.layoutParams.height != height) {
            small.layoutParams = small.layoutParams.apply { this.width = width; this.height = height }
        }
        if (small.width == width && small.height == height) return
        val cx = small.x + small.width / 2f
        val cy = small.y + small.height / 2f
        small.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
        small.layout(small.left, small.top, small.left + width, small.top + height)
        small.translationX = cx - small.left - width / 2f
        small.translationY = cy - small.top - height / 2f
    }

    private var smallWide = false

    private fun restoreSmallIslandShape() {
        val small = smallIsland ?: return
        val d = discDiameter()
        val frame = discFrame(d)
        if (smallWide) resizeSmallIsland(small, frame, frame)
        smallWide = false
        small.setShape(d, d, 0)
        small.setIconAlpha(1f)
        small.alpha = 1f
    }

    private fun lerpBox(a: CoverMorphMotion.Box, b: CoverMorphMotion.Box, t: Float) =
        CoverMorphMotion.Box(lerp(a.x, b.x, t), lerp(a.y, b.y, t),
            maxOf(1f, lerp(a.w, b.w, t)), maxOf(1f, lerp(a.h, b.h, t)))

    private fun lerp(a: Float, b: Float, t: Float) = a + (b - a) * t

    // ---- the row's layout, animated

    /**
     * The pill's place in the row, sprung: every change of the row's layout - a small island
     * coming or going, the pill giving room to a notification folding back in, taking it back
     * when one leaves - runs on the super island's CHANGE_EASE rather than jumping, as its
     * container clip does for each of those transitions. position() sets the target; the pill's
     * own layout is already at the target size, and the frame is drawn at the spring's.
     */
    private val rowLeft = Jelly(SWAP_RESPONSE, ROW_DAMPING)
    private val rowWidth = Jelly(SWAP_RESPONSE, ROW_DAMPING)
    private var rowKnown = false
    private var rowAnimating = false
    private var rowLast = 0L

    private val rowFrame = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) { android.os.Trace.beginSection("MC row"); try {
            if (!rowAnimating) return
            val dt = if (rowLast == 0L) 1f / 120f
                else ((frameTimeNanos - rowLast) / 1e9f).coerceIn(0f, 0.05f)
            rowLast = frameTimeNanos
            rowLeft.step(dt)
            rowWidth.step(dt)
            // Under the media card's morph the morph draws the pill; under a switch the switch does.
            if (group == null && swap == null) applyRow()
            if (rowLeft.atRest() && rowWidth.atRest()) endRow()
            else Choreographer.getInstance().postFrameCallback(this)
        } finally { android.os.Trace.endSection() } }
    }

    /** position(): the pill's rest place in the host is now [left] and [width]. */
    private fun rowTarget(left: Float, width: Float) {
        val view = player
        // A flight's morph moves the flight, not the pill: the pill still gives room on its
        // spring. Counted busy, it jumped to its new width the moment a flight set out.
        // A media card's morph lands on the row as it is laid out, so the row is put there at once.
        val pillMorphing = morph != null && flight == null || group != null
        val busy = swap != null || pillMorphing || view == null || view.visibility != View.VISIBLE
        if (!rowKnown || busy) {
            // Nothing drawn to move from, or another motion owns the frame: straight there.
            rowLeft.value = left; rowLeft.target = left; rowLeft.velocity = 0f
            rowWidth.value = width; rowWidth.target = width; rowWidth.velocity = 0f
            rowKnown = view != null && view.visibility == View.VISIBLE
            if (rowAnimating) endRow()
            return
        }
        if (kotlin.math.abs(rowLeft.target - left) < 0.5f && kotlin.math.abs(rowWidth.target - width) < 0.5f) return
        rowLeft.target = left
        rowWidth.target = width
        if (!rowAnimating) {
            rowAnimating = true
            rowLast = 0L
            applyRow()
            Choreographer.getInstance().postFrameCallback(rowFrame)
        }
    }

    // ---- the row coming up out of nothing, and going back into it

    /**
     * The pill coming up where there was no row at all - the first island on a quiet lock screen,
     * the torch's own focus notification after a double tap on it. It used to be switched on
     * whole in one frame. It grows out of its own middle (applyAppear), faded and blurred in.
     * The row's spring, if the row moves meanwhile, is carried inside it.
     *
     * The last island going - the torch switched off - it goes back the same way, shrinking,
     * fading and blurring away; only then is it GONE. It used to go in one frame too. [appear]'s target says which way; one coming in mid-way turns it round from
     * where it has got to.
     */
    private val appear = Jelly(SWAP_RESPONSE, SWAP_DAMPING)
    private var appearing = false
    private var appearLast = 0L

    /** Since when a pill whose island has gone has been waiting to be on screen to go back (updateVisibility). */
    private var backWaitSince = 0L

    /**
     * The row the pill last stood for on screen; empty once its last island has gone. A pill
     * shown again with this empty is a new row, and grows in even when the screen is not yet
     * back to show it (appearFrame waits); one only hidden a while - the doze, a double press
     * of the power key, the cover - keeps its row and comes back on the lock screen's own fade.
     */
    private var lastShownKeys: List<String> = emptyList()
    private var growHeldSince = 0L

    /** The clock going into the cover or out of it: the row is put away or brought back by that, not by its islands. */
    private fun coverMoving(): Boolean = Main.coverSceneActive() && ClockCollapse.phase().let {
        // The cover's clock only: Canvas moves the same clock and puts nothing away.
        it == ClockCollapse.Phase.ENTER || it == ClockCollapse.Phase.EXIT
    }

    /** The pill is on screen enough to be seen changing: lit or held into the AOD, the keyguard staying. */
    private fun pillSeen(): Boolean = !MiniPlayerScene.keyguardGoingAway && followPillFade > 0.5f &&
        (Main.screenOnCached() || MiniPlayerScene.aodActive)

    /** The way back as it was drawn, for its gone line: frames, frames the pill was in its morph, narrowest, start. */
    private var backFrames = 0
    private var backDrawn = 0
    private var backMinW = Float.NaN
    private var backStartedAt = 0L

    private val appearFrame = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) { android.os.Trace.beginSection("MC appear"); try {
            if (!appearing) return
            val dt = if (appearLast == 0L) 1f / 120f
                else ((frameTimeNanos - appearLast) / 1e9f).coerceIn(0f, 0.05f)
            appearLast = frameTimeNanos
            // A new row come up while the screen is still coming back: its circle fades in with
            // the lock screen, and it grows once it can be seen doing so.
            val held = appear.target == 1f && appear.value == 0f && !pillSeen() &&
                android.os.SystemClock.uptimeMillis() - growHeldSince < BACK_WAIT_MS
            if (!held) appear.step(dt)
            val applied = applyAppear()
            if (!applied && leaving()) MiniPlayerRuntime.noteGone("back cut at ${"%.2f".format(appear.value)}: ${quietWhy()}")
            if (!applied || appear.atRest()) endAppear()
            else Choreographer.getInstance().postFrameCallback(this)
        } finally { android.os.Trace.endSection() } }
    }

    /** Nothing else has the pill's frame or is moving the row: a coming-up of its own is right. */
    private fun rowQuiet(): Boolean = !frameTaken() &&
        !rowHeldOff && followRowFade >= 0.99f && !MiniPlayerScene.aodActive

    /** What keeps the row from being quiet, for `op mini`'s gone lines; "quiet" when nothing does. */
    private fun quietWhy(): String = buildList {
        if (swap != null) add("swap")
        if (morph != null) add("morph")
        if (group != null) add("group")
        if (flight != null) add("flight")
        if (exchange != null) add("exchange")
        noteMorphKey?.let { add("noteMorph=${it.takeLast(6)}") }
        if (pillLandingBox != null) add("landing")
        if (rowHeldOff) add("heldOff")
        if (followRowFade < 0.99f) add("fade=${"%.2f".format(followRowFade)}")
        if (MiniPlayerScene.aodActive) add("aod")
        if (player?.visibility != View.VISIBLE) add("vis=${player?.visibility}")
    }.joinToString(",").ifEmpty { "quiet" }

    /** Another motion is drawing the pill's frame, and ends its own morph when it is done. */
    private fun frameTaken(): Boolean = swap != null || frameTakenBesideSwap()

    private fun frameTakenBesideSwap(): Boolean = morph != null || group != null || flight != null ||
        exchange != null || noteMorphKey != null || pillLandingBox != null || spread != null

    /** A ColorOS update is drawing the capsule and nothing else: another update takes over from it. */
    private fun updating(): Boolean = swap?.kind == SWAP_UPDATE && !frameTakenBesideSwap()

    /** Going back into nothing: set to GONE once it is there (endAppear). */
    private fun leaving(): Boolean = appearing && appear.target == 0f

    private fun startAppear() {
        val view = player ?: return
        if (appearing) {
            // Turned round on its way out: back up from where it is, at the speed it had.
            appear.target = 1f
            return
        }
        appear.value = 0f
        appear.velocity = 0f
        appear.target = 1f
        backFrames = 0
        backDrawn = 0
        backMinW = Float.NaN
        backStartedAt = android.os.SystemClock.uptimeMillis()
        growHeldSince = backStartedAt
        view.beginMorph(layoutOnly = true)
        appearing = true
        appearLast = 0L
        // The row's spring still holds wherever the pill was last shown: set afresh by the next
        // position(), not sprung from there.
        rowKnown = false
        // The first frame drawn is already the small circle, not the whole pill for one frame.
        if (!applyAppear()) view.setContentAlpha(0f)
        Choreographer.getInstance().removeFrameCallback(appearFrame)
        Choreographer.getInstance().postFrameCallback(appearFrame)
    }

    /**
     * The pill's last notification gone, and what is left for the row is nothing it would show:
     * no island, or only the music out as its media card. The pill goes back into its circle
     * with the notification it had. Bound to the music and switched first, the way it would
     * be for a row the music stays in, it put the music in the pill, grew it from its end, and
     * then the row went at once - on a lock screen with a song on its card, the torch's island
     * switched off vanished in a frame (2026-09-29).
     */
    private fun rowGoing(music: MediaController?): Boolean {
        val shown = selectedIsland ?: return false
        if (shown == MUSIC_ISLAND || shown in islandKeys || islandKeys.any { it != MUSIC_ISLAND }) return false
        if (player?.visibility != View.VISIBLE) return false
        return islandKeys.isEmpty() || musicCarded(music)
    }

    /**
     * The music is out of the row as its card: the media card, or the cover - refresh's
     * `carded`. The cover was left out here, so with a song on the cover the torch's island
     * switched off handed the pill to the music, which the cover hides at once: every one went
     * in a frame (2026-09-29, `op mini`: CUT sel=music cover=true after each).
     */
    private fun musicCarded(music: MediaController?): Boolean =
        music != null && (MiniPlayerRuntime.nativeRequested(music.sessionToken) || Main.coverModeOn())

    private fun startDisappear() {
        val view = player ?: return
        if (leaving()) return
        if (!appearing) {
            appear.value = 1f
            appear.velocity = 0f
            view.beginMorph(layoutOnly = true)
            appearing = true
            appearLast = 0L
            rowKnown = false
            Choreographer.getInstance().removeFrameCallback(appearFrame)
            Choreographer.getInstance().postFrameCallback(appearFrame)
        }
        appear.target = 0f
        backFrames = 0
        backDrawn = 0
        backMinW = Float.NaN
        backStartedAt = android.os.SystemClock.uptimeMillis()
        view.setInteractionsEnabled(false)
    }

    /** One frame of it; false when another motion has taken the frame (it is theirs from here). */
    private fun applyAppear(): Boolean {
        val view = player ?: return false
        // Cut only by a motion taking the frame. The doze, the wake's fade and the row held into
        // the AOD only change how much of it is seen; cut by them, the pill went in a frame.
        if (frameTaken() || view.visibility != View.VISIBLE) return false
        val rest = view.restBoxOnScreen() ?: return true
        val xy = IntArray(2).also(host::getLocationOnScreen)
        // The row as its own spring has it, grown out of its own middle: scaled up from
        // APPEAR_SCALE, faded and blurred in, and back the same way (the maintainer's pick,
        // 2026-10-24, over growing out of a circle at its left end).
        val fullW = (if (rowKnown) rowWidth.value else rest.w).coerceAtLeast(rest.h)
        val left = if (rowKnown) xy[0] + rowLeft.value else rest.x
        val p = appear.value.coerceIn(0f, 1.2f)
        val s = APPEAR_SCALE + (1f - APPEAR_SCALE) * p
        val w = fullW * s
        val h = rest.h * s
        // Gone before it is smallest, so the spring's last crawl to rest is never seen. On the
        // whole view: the HyperOS backdrop blur ignores the glass layer's own alpha, and an empty
        // glass pill stood there at the small end (recording 2026-10-24).
        val a = MiniCardMorph.smooth(APPEAR_FADE_FROM, 1f, p)
        view.alpha = a
        backFrames++
        // setMorphFrame does nothing to a pill out of its morph: the way is then not drawn.
        if (view.inMorph()) backDrawn++
        if (backMinW.isNaN() || w < backMinW) backMinW = w
        view.setAppearScale(s)
        view.setMorphFrame(CoverMorphMotion.Box(left + (fullW - w) / 2f, rest.y + (rest.h - h) / 2f, w, h), h / 2f, a)
        view.setContentAlpha(a)
        view.setContentBlur((1f - a) * APPEAR_BLUR_DP * density())
        return true
    }

    private fun endAppear() {
        if (!appearing) return
        val left = appear.target == 0f
        MiniPlayerRuntime.noteGone((if (left) "back" else "up") + " done ${android.os.SystemClock.uptimeMillis() - backStartedAt}ms " +
            "frames=$backFrames drawn=$backDrawn minW=${if (backMinW.isNaN()) "-" else backMinW.toInt().toString()} " +
            "at=${"%.2f".format(appear.value)} pill=${player?.let { "${it.visibility}/t${"%.2f".format(it.transitionAlpha)}/a${"%.2f".format(it.alpha)}" }}")
        appearing = false
        Choreographer.getInstance().removeFrameCallback(appearFrame)
        val view = player ?: return
        view.setContentAlpha(1f)
        view.setAppearScale(1f)
        view.setContentBlur(0f)
        view.alpha = 1f
        if (left) {
            // Gone back into nothing (or cut short there): the row is not there any more. The
            // pill still holds the notification it went with; the refresh puts the row as it now is.
            lastShownKeys = emptyList()
            view.endMorph()
            view.visibility = View.GONE
            scheduleRefresh()
            return
        }
        // Handed on: the row's spring, still running, draws the frame and ends the morph itself;
        // so does any other motion that has taken the frame. Cut short by anything else - the
        // doze, the wake's fade, the row held off - nobody draws it again, and asked whether the
        // row was quiet the pill was left as that frame had it: a circle's width with the title
        // laid out past its end (screenshot 2026-09-29 20:20). It goes to its whole width.
        if (rowAnimating && group == null && swap == null) applyRow()
        else if (!frameTaken() && !rowAnimating) view.endMorph()
    }

    private fun applyRow() {
        val view = player ?: return
        val rest = view.restBoxOnScreen() ?: return
        if (pillLandingBox != null) return
        // Coming up out of nothing: that frame carries the row's spring (applyAppear).
        if (appearing) return
        // Also after a media card's morph has handed the pill back mid-spring.
        if (!view.inMorph()) view.beginMorph(layoutOnly = true)
        val xy = IntArray(2).also(host::getLocationOnScreen)
        // Soft, as the pill is everywhere else: widening fast it thins, and coming back off its
        // overshoot it thickens - a squeeze that follows the width's own speed. On its spring
        // alone the pill slid to its new width like a rigid bar (2026-09-25).
        val squash = (rowWidth.velocity / rest.w.coerceAtLeast(1f) * ROW_SQUASH)
            .coerceIn(-ROW_SQUASH_MAX, ROW_SQUASH_MAX)
        val h = rest.h * (1f - squash)
        val box = CoverMorphMotion.Box(xy[0] + rowLeft.value, rest.y + (rest.h - h) / 2f,
            rowWidth.value.coerceAtLeast(h), h)
        view.setMorphFrame(box, box.h / 2f, 1f)
    }

    /** The row's spring hands the frame back: at rest, or to another motion taking it. */
    private fun endRow() {
        if (!rowAnimating) return
        rowAnimating = false
        Choreographer.getInstance().removeFrameCallback(rowFrame)
        rowLeft.value = rowLeft.target; rowLeft.velocity = 0f
        rowWidth.value = rowWidth.target; rowWidth.velocity = 0f
        // The media card's morph owns the pill's frame: not the row's to hand back. Nor is a
        // coming-up still growing.
        if (group == null && !appearing) player?.endMorph()
    }

    // ---- the row and the lock screen's cards, into each other together

    /**
     * The media card's morph with the row: the card and the notification rows that are the
     * row's islands change into those islands together, each into its own place, and back.
     * Pulled down, the card becomes the music's island - the pill, or the small island - while
     * the notification that is the row's other island comes down out of its row into its place
     * at the same time; pulled up, the reverse. One spring moves them all, the music's: the
     * other morph follows its progress frame by frame (MiniCardMorph.follow), so the two differ
     * only by their ends - a small island's circle, a card's size. The islands with no place
     * in the row (a third one on) have no island to become: their rows go as the stack folds
     * its notifications away (foldRows), and come back as it unfolds them.
     *
     * The first version laid the row out as the pill alone for the morph: the card landed as
     * the whole pill, and only then did the small island come out from under its end and
     * narrow it, while the rows went into their islands on the stack's own animation - one
     * motion after another, where each was to go home at once (2026-09-25).
     */
    private class Group(val musicSmall: Boolean, val down: Boolean) {
        /** The view drawing the small island's place through the morph: the music's, or [other]'s. */
        var smallView: MiniPlayerView? = null
        /** The notification in the row's other place, when there is one. */
        var other: String? = null
        /** ...and that place is the small island's. */
        var otherSmall = false
        /** [other]'s morph with its row, once the row is there. */
        var follower: MiniCardMorph? = null
        /** It set out after the music's, from [joinFrom], and comes up to it over GROUP_JOIN_MS. */
        var joinedAt = 0L
        var joinFrom = 0f
        /** Since when [other]'s row has been waited for. */
        var waitSince = 0L
        /** [other] has no row to go to or come from: its island comes and goes in its place. */
        var inPlace = false
        /** The real small island is under the view landing on it, taking over from it. */
        var smallLanding = false

        /**
         * The rows with no place in the row, as the stack's own fold moves them: down with the
         * finger (FOLD_PULL_RANGE_DP, the stack's friction), back up on the fold's release
         * spring, and out or in on its alpha spring (NormalNotificationsVisibleAnimatorImpl:
         * FolmeEase -2, 1.0, 0.2) once the lift has decided.
         */
        val foldDy = Jelly(FOLD_BACK_RESPONSE, HIDDEN_DAMPING)
        val foldAlpha = Jelly(HIDDEN_RESPONSE, HIDDEN_DAMPING)
        /** How far into the pile they are, 0 laid out to 1 piled (stackRows). */
        val foldK = Jelly(FOLD_BACK_RESPONSE, HIDDEN_DAMPING)
        var foldLast = 0L
        /** Where the card stood when the finger took it, on screen: what the pull is measured from. */
        var cardTop = Float.NaN
        /** Rows moved by the fold, to be given their own place back. */
        val folded = java.util.WeakHashMap<View, Boolean>()
    }

    private var group: Group? = null

    /**
     * A finger is pulling the music up and has not reached the threshold yet: the stack is
     * given the rows now, out of sight, so they are laid out by the time the morph wants them.
     */
    private var rowsAnticipated = false

    /** The stack may still show the rows for a moment after it was asked to leave them out. */
    private var rowsHeldUntil = 0L

    /**
     * The row's islands are the stack's rows for now: the stack is not to leave them out. Never
     * any more: with one island out as its card the others stay in the row, the music's morph
     * into its card or the cover included, and their rows stay out of the stack.
     */
    private fun rowsHeld(): Boolean = false

    /** A scene's exit is bringing the music down into the row: it has its place there again. */
    private var musicComingDown = false

    /** The morph drawing the pill: the media card's, or in a group whichever has the pill. */
    private fun pillMorph(): MiniCardMorph? {
        val g = group ?: return morph?.takeIf { flight == null }
        return if (g.musicSmall) g.follower?.takeIf { !g.otherSmall } else morph
    }

    /** Whether the small island shows while a group runs; null with no group running. */
    private fun groupShowsSmall(): Boolean? {
        val g = group ?: return null
        val drawnByView = g.musicSmall || g.otherSmall && g.follower != null
        return if (drawnByView) g.smallLanding else g.otherSmall
    }

    /** The small island [selected] would have beside it, as updateSmallIsland picks it. */
    private fun smallAfter(keys: List<String>, selected: String): String? {
        if (keys.size < 2) return null
        preferredSmall?.takeIf { it in keys && it != selected }?.let { return it }
        if (firstAlone(keys, selected)) return null
        return keys.getOrNull(keys.indexOf(selected).coerceAtLeast(0) + 1)
    }

    /**
     * Sets the row up for the media card's morph and makes the music's morph, not started yet:
     * [toNative] the music goes up into the card, else the card comes down into the row.
     */
    private fun prepareGroup(native: View, toNative: Boolean): MiniCardMorph? {
        musicComingDown = !toNative
        try {
            return prepareGroupUnsafe(native, toNative)
        } finally {
            musicComingDown = false
        }
    }

    private fun prepareGroupUnsafe(native: View, toNative: Boolean): MiniCardMorph? {
        val view = player ?: return null
        if (controller?.takeIf(::isUsable) == null || noteMorphKey != null || flight != null ||
            exchange != null) return null
        if (toNative && selectedIsland != MUSIC_ISLAND && smallKey != MUSIC_ISLAND) return null
        endSwap()
        endRow()
        resetIslandDrag()
        clearSmallNudge()
        if (!toNative) {
            // Down: the music goes back where it was - the pill, or the small island - unless
            // that is out of sight now (the row moved on while the card was up), or the pill
            // would hold a notification with no row on screen to come down out of.
            // Out as its card with other islands in the row, the music was not in it: the pill
            // just chosen again (a scene's exit) puts it back first.
            if (MUSIC_ISLAND !in islandKeys) refresh()
            val keys = islandKeys
            if (MUSIC_ISLAND !in keys) return null
            val selected = selectedIsland?.takeIf { it in keys } ?: MUSIC_ISLAND
            selectedIsland = if (selected != MUSIC_ISLAND && smallAfter(keys, selected) == MUSIC_ISLAND &&
                rowFor(selected)?.let(::rowReady) == true) selected else MUSIC_ISLAND
        }
        val g = Group(musicSmall = selectedIsland != MUSIC_ISLAND, down = !toNative)
        // Coming down the other rows are there, whole; going up they come out of the fold.
        g.foldAlpha.value = if (toNative) 0f else 1f
        g.foldAlpha.target = g.foldAlpha.value
        // Going up they come out of the pile.
        g.foldK.value = if (toNative) 1f else 0f
        g.foldK.target = g.foldK.value
        group = g
        rowsAnticipated = false
        view.visibility = View.VISIBLE
        updateNativeSuppression(false)
        refresh()
        position()
        // The small place keeps what it holds till the morph is over, whatever comes in meanwhile.
        preferredSmall = smallKey
        // The other islands stay in the row: none goes into its row with the music any more.
        g.other = null
        g.otherSmall = g.other != null && !g.musicSmall
        g.waitSince = android.os.SystemClock.uptimeMillis()
        val lead = if (g.musicSmall) prepareSmallView(MUSIC_ISLAND) else view
        if (lead == null) {
            group = null
            return null
        }
        if (g.musicSmall) {
            // The view is the small island from here, in its very place.
            g.smallView = lead
            smallIsland?.visibility = View.GONE
        }
        val next = MiniCardMorph(lead, native, toNative, morphListener,
            restBox = if (g.musicSmall) { { smallBoxOnScreen() } } else null, circle = g.musicSmall,
            style = pillMorphStyle())
        // The other island's row, if the stack has it laid out already: coming down it always
        // has; going up, only if the pull was seen coming (rowsAnticipated). Otherwise the music
        // sets out alone and the other island joins it the moment its row is there (groupFrame).
        g.other?.let { key ->
            val row = rowFor(key)?.takeIf(::rowReady)
            if (row != null) {
                if (!startFollower(g, row, fromIsland = toNative, joining = false)) g.inPlace = true
            } else if (!toNative) g.inPlace = true
        }
        trace("group ${if (toNative) "up" else "down"} musicSmall=${g.musicSmall} " +
            "other=${g.other?.takeLast(6)} small=${g.otherSmall} follower=${g.follower != null} " +
            "inPlace=${g.inPlace} " + smallState())
        return next
    }

    /**
     * A view of its own for the small island's place through a morph, bound to [key]'s island.
     * [pooled]: one kept from an earlier switch (spareViews) when there is one. A new one cost
     * 7ms - its material put on and its lines laid out for the first time - and a switch takes
     * two, on the frame it starts: the frame dropped on every tap (traced 2026-09-25, 14 of the
     * frame's 19ms). Kept, its material is already on and only what changed is bound again.
     */
    private fun prepareSmallView(key: String, pooled: Boolean = false): MiniPlayerView? {
        val pill = player ?: return null
        val music = controller?.takeIf(::isUsable)
        val note = if (key == MUSIC_ISLAND) null
            else LockIslands.notes.firstOrNull { it.key == key } ?: LockIslands.noteFor(key)
        if (if (key == MUSIC_ISLAND) music == null else note == null) return null
        val w = pill.layoutParams.width.coerceAtLeast(1)
        val h = pill.layoutParams.height.coerceAtLeast(1)
        val spare = if (pooled) takeSpare() else null
        val view = spare ?: traced("MC sv.new") { MiniPlayerView(context) }
        if (spare == null) {
            traced("MC sv.add") { host.addView(view, lockScreenLayerIndex(), ViewGroup.LayoutParams(w, h)) }
        } else view.layoutParams.takeIf { it.width != w || it.height != h }?.let {
            it.width = w
            it.height = h
        }
        traced("MC sv.bind") { if (music != null && note == null) bindMusic(view, music, config) else bindNote(view, note!!, config) }
        // Laid out here and now, as a flight is: its morph starts on this frame.
        if (spare == null || view.isLayoutRequested || view.width != w || view.height != h) traced("MC sv.layout") {
            view.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
            view.layout(0, 0, w, h)
        }
        // Its second button as the pill has it: a pooled view kept whatever its last switch left,
        // and one flying home to the pill came down without its left button and grew it in
        // after landing - gone for every tap of a run of them (filmed 2026-09-26).
        view.setSecondShown(smallKey == null, animate = false)
        view.visibility = View.VISIBLE
        view.alpha = 1f
        return view
    }

    /**
     * [view], landing in the pill, laid out as the pill will be once it is there: the row's width
     * with a small island beside it ([small]) or alone, and the second button that goes with it.
     * A stand-in made when the switch set out was laid out for the row as it was - the stopwatch
     * came into the big island's frame as the middle island, one button beside its text, and on
     * landing turned into the big island in a frame: the left button there whole, the right one
     * jumped to the end, the text let out (filmed 2026-09-26). Laid out mid-morph, it keeps its
     * frame (MiniPlayerView.onLayout); the morph moves what is in it.
     */
    private fun fitToPill(view: MiniPlayerView, small: Boolean) {
        val rest = pillRest(small) ?: return
        val lp = view.layoutParams ?: return
        if (lp.width != rest.width || lp.height != rest.height) {
            lp.width = rest.width
            lp.height = rest.height
            view.layoutParams = lp
        }
        if (view.isLayoutRequested) {
            view.measure(View.MeasureSpec.makeMeasureSpec(rest.width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(rest.height, View.MeasureSpec.EXACTLY))
            view.layout(0, 0, rest.width, rest.height)
        }
        view.setSecondShown(!small, animate = false)
    }

    /** Views a switch has finished with, kept out of sight in the host for the next one. */
    private val spareViews = ArrayList<MiniPlayerView>()

    private fun takeSpare(): MiniPlayerView? {
        while (spareViews.isNotEmpty()) {
            val v = spareViews.removeAt(spareViews.size - 1)
            if (v.parent === host) return v
        }
        return null
    }

    /** Done with [v]: kept for the next switch, or let go if two are kept already. */
    private fun recycleSmallView(v: MiniPlayerView) {
        if (v.parent !== host || spareViews.size >= SPARE_VIEWS || v in spareViews) {
            runCatching { host.removeView(v) }
            return
        }
        v.visibility = View.GONE
        v.alpha = 1f
        v.translationZ = 0f
        v.setArtworkHidden(false)
        spareViews += v
    }

    /**
     * Even one island can open into a card: its flight is made while
     * the thread is idle, bound to an island so their material is on, and laid out, not on the
     * tap's frame.
     */
    private fun prewarmSpares() {
        val wanted = min(islandKeys.size, SPARE_VIEWS)
        if (destroyed || prewarmPosted || spareViews.size >= wanted) return
        prewarmPosted = true
        android.os.Looper.myQueue().addIdleHandler {
            prewarmPosted = false
            if (!destroyed && host.isAttachedToWindow && exchange == null &&
                spareViews.size < min(islandKeys.size, SPARE_VIEWS)) {
                val key = islandKeys.firstOrNull()
                val warmed = traced("MC sv.prewarm") { key?.let(::prepareSmallView) }
                if (warmed != null) {
                    recycleSmallView(warmed)
                    // One a pass; don't keep retrying an island whose content is unavailable.
                    prewarmSpares()
                }
            }
            false
        }
    }

    private var prewarmPosted = false

    /** A notification's row, laid out and on screen above the row of islands. */
    private fun rowReady(row: View): Boolean = row.isAttachedToWindow && row.isLaidOut &&
        row.width > 0 && row.height > 0 && rowOnScreen(row)

    /**
     * The other island goes with the music's morph from here, between its place and [row]:
     * [fromIsland] it starts at its island (going up), else at the row (coming down).
     * [joining] the music's morph is already under way: it comes up to it over a few frames.
     */
    private fun startFollower(g: Group, row: View, fromIsland: Boolean, joining: Boolean): Boolean {
        val key = g.other ?: return false
        val view = (if (g.otherSmall) prepareSmallView(key) else player) ?: return false
        // Out of sight while it waited (holdRows): the morph saves the row's own alpha.
        showRow(row)
        val f = MiniCardMorph(view, row, fromIsland, followerListener, rowLanding(row),
            restBox = if (g.otherSmall) { { smallBoxOnScreen() } } else null, circle = g.otherSmall,
            style = pillMorphStyle())
        if (!f.startDragging()) {
            if (g.otherSmall) runCatching { host.removeView(view) }
            hideRow(row)
            return false
        }
        if (g.otherSmall) {
            g.smallView = view
            smallIsland?.visibility = View.GONE
        }
        g.follower = f
        g.joinFrom = f.progress
        g.joinedAt = if (joining) android.os.SystemClock.uptimeMillis() else 0L
        trace("group follower ${key.takeLast(6)} joining=$joining from=${"%.2f".format(g.joinFrom)}")
        return true
    }

    /** A follower ends with the music's morph: the group finishes it, never its own springs. */
    private val followerListener = object : MiniCardMorph.Listener {
        override fun canSettle(morph: MiniCardMorph, toNative: Boolean) = true
        override fun artBridged() = false
        override fun onSettled(morph: MiniCardMorph, toNative: Boolean, completed: Boolean) {}
    }

    /** Every frame of the music's morph: the rest of the row moves with it. */
    private fun groupFrame(lead: MiniCardMorph) {
        val g = group ?: return
        if (morph !== lead) return
        val now = android.os.SystemClock.uptimeMillis()
        val other = g.other
        // Going up, the other island's row may come a few frames after the music set out. Coming
        // back before it has, the island never left its place and needs none.
        if (other != null && g.follower == null && !g.inPlace && lead.toNative) {
            val row = traced("MC g.findRow") { rowFor(other) }
            if (row != null && rowReady(row)) {
                if (!traced("MC g.startFollower") { startFollower(g, row, fromIsland = true, joining = true) }) g.inPlace = true
            } else if (now - g.waitSince > ROW_WAIT_MS) {
                Xp.log("MCIsland: $other has no row for the card's morph; in place")
                g.inPlace = true
            }
        }
        g.follower?.let { f ->
            val share = if (g.joinedAt == 0L) 1f
                else MiniCardMorph.smooth(0f, 1f, (now - g.joinedAt) / GROUP_JOIN_MS.toFloat())
            if (share >= 1f) g.joinedAt = 0L
            traced("MC g.follow") { f.follow(lead, share, g.joinFrom) }
        }
        traced("MC g.fold") { foldRows(g, lead, now) }
        // The small place: the view drawing it hands over to the real small island on its last
        // stretch home, as a flight does (FLIGHT_HANDOFF), overshoot and all.
        val smallMorph = if (g.musicSmall) lead else g.follower?.takeIf { g.otherSmall }
        val view = g.smallView
        if (smallMorph != null && view != null) {
            val p = smallMorph.progress
            val landing = !lead.toNative && p < FLIGHT_HANDOFF
            if (landing) smallMorph.containerBox()?.let(::landSmall)
            else if (g.smallLanding) unlandSmall()
            g.smallLanding = landing
            val a = if (landing) MiniCardMorph.smooth(0f, FLIGHT_HANDOFF, p) else 1f
            if (kotlin.math.abs(view.alpha - a) > 0.002f) view.alpha = a
        }
        if (g.inPlace && other != null) {
            // No row: the island grows out of its place as the card comes down and shrinks
            // away there as the music goes up, on the same progress.
            val v = (1f - lead.progress).coerceIn(0f, 1f)
            if (g.otherSmall) {
                val small = smallIsland
                if (small != null && smallKey == other) {
                    if (small.visibility != View.VISIBLE) small.visibility = View.VISIBLE
                    smallGrow.value = v
                    applySmallGrow()
                }
            } else player?.let { if (kotlin.math.abs(it.alpha - v) > 0.002f) it.alpha = v }
        }
    }

    /** The real small island in the shape and place of the view landing on it, this frame. */
    private fun landSmall(box: CoverMorphMotion.Box) {
        val small = smallIsland ?: return
        if (small.visibility != View.VISIBLE) {
            small.visibility = View.VISIBLE
            small.alpha = 1f
        }
        landOn(box)
    }

    /** Turned back before landing: the view has the small place to itself again. */
    private fun unlandSmall() {
        if (landingBox != null) {
            landingBox = null
            smallIsland?.iconAtStart = false
            restoreSmallIslandShape()
        }
        smallIsland?.visibility = View.GONE
    }

    /**
     * The music's morph is over, [toNative] at the card: the rows are the stack's again, the
     * islands' views are done. At the row: the islands are in their places, and the stack is
     * let leave their rows out - out of sight until it has taken them away.
     */
    private fun endGroup(toNative: Boolean) {
        val g = group ?: return
        group = null
        g.follower?.cancel()
        g.smallView?.let { runCatching { host.removeView(it) } }
        landingBox = null
        smallIsland?.iconAtStart = false
        if (g.inPlace) {
            player?.alpha = 1f
            smallGrow.value = 1f
            smallGrow.target = 1f
        }
        restoreSmallIslandShape()
        for (row in g.folded.keys) row.setAnimationMatrix(null)
        for (key in rowKeys()) {
            val (row, top) = findRow(key) ?: continue
            if (toNative) {
                showRow(row)
                showRow(top)
            } else hideRowUntilGone(top, key)
        }
        if (!toNative) {
            snapSmallOnce = true
            rowsHeldUntil = android.os.SystemClock.uptimeMillis() + ROW_GONE_MS
        } else rowsHeldUntil = 0L
        trace("group end at=${if (toNative) "card" else "row"} " + smallState())
    }

    /**
     * Before every frame is drawn, the rows the stack has for the row's islands while it has
     * been asked to keep them (rowsHeld): one whose island is still waiting for it stays out
     * of sight; one with no place in the row fades with the card - out as the card comes down,
     * in as the music goes up; one being morphed is its morph's. Just after, whatever the stack
     * still shows of them for a moment is not drawn.
     */
    private fun holdRows() {
        val g = group
        val holding = rowsHeld()
        if (!holding && android.os.SystemClock.uptimeMillis() > rowsHeldUntil) return
        // The row the other island is morphing with: a group holding it is not folded whole.
        val keep = g?.other?.let(::rowFor)
        val done = HashSet<View>()
        val pile = ArrayList<View>()
        for (key in rowKeys()) {
            if (g != null && key == g.other && g.follower != null) continue
            val row = (if (g != null && key == g.other) keep else wholeRowFor(key, keep)) ?: continue
            // Another notification of the app the morph is taking: the same row, which is the morph's.
            if (row === keep && key != g.other) continue
            if (!done.add(row)) continue
            if (!holding) {
                if (row !in hiddenRows) hideRowUntilGone(row, key)
                continue
            }
            hideRow(row)
            val folds = g != null && key != g.other
            val ta = if (folds) (hiddenRows[row] ?: 1f) * g.foldAlpha.value.coerceIn(0f, 1f) else 0f
            if (kotlin.math.abs(row.transitionAlpha - ta) > 0.002f) row.transitionAlpha = ta
            if (folds) pile += row
        }
        if (g != null && pile.isNotEmpty()) stackRows(g, pile)
    }

    /**
     * The rows with no place in the row, piled as the stack piles its cards
     * (NotificationStackingCalculator): the lowest stays in front and shrinks toward 0.934; each
     * one above it slides down behind it, shrinking on through 0.85 to 0.8 the deeper it goes,
     * its top showing notif_stacking_height_2 (12dp), then _1 more (32dp), over the front
     * card. All of it [Group.foldK] of the way, and down by the finger's pull on top. Each is
     * scaled about its own bottom, in the animation matrix over whatever the stack has put there.
     */
    private fun stackRows(g: Group, rows: List<View>) {
        val k = g.foldK.value.coerceIn(0f, 1.2f)
        val xy = IntArray(2)
        // Where the stack has each, on screen, by its parent: the matrix here is not in it.
        val tops = rows.associateWith { row ->
            (row.parent as? View)?.getLocationOnScreen(xy)
            xy[1] + row.top + row.translationY
        }
        val order = rows.sortedBy { tops[it] }
        val frontTop = tops[order.last()] ?: return
        val h1 = stackingHeight(1)
        val h2 = stackingHeight(2)
        for ((i, row) in order.withIndex()) {
            val depth = order.size - 1 - i
            val h = row.height.toFloat()
            val scale: Float
            var dy = g.foldDy.value
            if (depth == 0) {
                scale = firstStackedScale(k)
            } else {
                scale = otherStackedScale(k * (depth + 1))
                val peek = h2 + if (depth >= 2) h1 else 0f
                val top = tops[row] ?: continue
                // Its top, drawn at its scale about its bottom, peeking over the front card.
                val to = frontTop - peek - top - h * (1f - scale)
                dy += to * k.coerceAtMost(1f)
            }
            val m = Matrix()
            m.setScale(scale, scale, row.width / 2f, row.translationY + h)
            m.postTranslate(0f, dy)
            row.setAnimationMatrix(m)
            g.folded[row] = true
        }
    }

    private fun stackingHeight(which: Int): Float {
        val res = context.resources
        val id = res.getIdentifier("notif_stacking_height_" + which, "dimen", "com.android.systemui")
        return if (id != 0) runCatching { res.getDimension(id) }.getOrNull() ?: 0f
            else dp(if (which == 1) 32f else 12f).toFloat()
    }

    /** NotificationStackingCalculator.calculateScaleForFirstStackedCard. */
    private fun firstStackedScale(p: Float): Float = when {
        p < 1f -> lerp(1f, 0.934f, p)
        p < 1.5f -> lerp(0.934f, 0.85f, ((p - 1f) / 0.5f).coerceIn(0f, 1f))
        else -> lerp(0.85f, 0.8f, ((p - 1.5f) / 1.5f).coerceIn(0f, 1f))
    }.coerceAtLeast(0.8f)

    /** The notifications' keys behind the row's islands: the stack island's each, the others themselves. */
    private fun rowKeys(): List<String> = LockIslands.notes.flatMap { LockIslands.membersOf(it.key) }

    /**
     * The stack island's notification whose row it opens into and comes home from: the one
     * pulled down (releasedRowAt), else the newest - the one it shows.
     */
    private var stackLeadKey: String? = null

    private fun stackLead(): String? {
        val members = LockIslands.stackMembers
        val preferred = stackLeadKey?.takeIf { it in members }
        if (preferred != null && hasLaidOutRow(preferred)) return preferred
        // A filter after ours can still keep a member out of the stack: the island opened into a
        // row that was never there, and waited it out, while the others' rows stood ready (PR #15).
        return members.firstOrNull(::hasLaidOutRow)?.also { stackLeadKey = it }
            ?: preferred ?: members.firstOrNull()
    }

    private fun hasLaidOutRow(key: String): Boolean = findRow(key)?.let { (row, top) ->
        row.isAttachedToWindow && row.height > 0 && top.height > 0 &&
            row.visibility == View.VISIBLE && top.visibility == View.VISIBLE
    } == true

    /** The stack island's other rows the pile has moved: their matrix and alpha are ours. */
    private val pileRows = HashSet<View>()

    /** One of those rows on its way out from under the island: its own spring, 0 there, 1 in the stack. */
    private class PileRow(val row: View) {
        val out = Jelly(PILE_RESPONSE, PILE_DAMPING)
        val matrix = Matrix()
        /** Its turn, from the lead: 1 the nearest to it. */
        var turn = 1
    }

    private val piles = HashMap<View, PileRow>()
    private var pileLast = 0L

    /** Where the island was, the last frame the lead drew: the rows go home under it after the lead has landed. */
    private var pileFrom: CoverMorphMotion.Box? = null

    /** The lead's progress the rows follow once it has landed, while they settle (pileSettle). */
    private var pileAt = 0f

    /** When the rows were left to settle on their own (pileSettle), which gives up past PILE_SETTLE_MAX_MS. */
    private var pileSettleSince = 0L

    /**
     * The stack island's other rows as its lead goes out to its row or comes home: each springs
     * out from under the island to where the stack draws it, or back, one after another - as
     * ColorOS lays its notifications out of its capsule (reference filmed 2026-09-26). Each row
     * follows the lead's [progress] a turn later than the one before it, on a spring of its own:
     * out, the nearest comes first; home, the farthest goes first. Turned round - by a finger, a
     * tap, another island - the lead turns and every row turns with it from where it is, at its
     * speed. [from] is the island's end of the lead's morph this frame: the pill, a narrower pill
     * or the small island's circle, whichever the island is.
     *
     * The end is where the stack itself draws the row, pile and all (superTranslationY and
     * superScale, on its render node): the matrix is only the way there from the island. The
     * version before scrolled the rows through the stack's own calculator, followed the lead's
     * progress with none of their own, and came up alone at the card's place before the card.
     */
    private fun pileStack(progress: Float, from: CoverMorphMotion.Box?) = traced("MC pileLookup") {
        Choreographer.getInstance().removeFrameCallback(pileSettle)
        if (from != null) pileFrom = from
        pileAt = progress
        val bucket = (progress * 10f).toInt()
        if (bucket != pileTraceBucket) pileTraceNext = true
        pileTraceBucket = bucket
        observePiles(true)
        // Asked on every touch of a pull, several times a frame: the rows are looked for once a
        // frame at most - each look walks the stack's rows by reflection (2026-09-26, frames
        // dropped pulling the stack island down).
        val now = android.os.SystemClock.uptimeMillis()
        if (now - pileFoundAt < PILE_FIND_MS && !pileTraceNext) return@traced
        pileFoundAt = now
        val lead = stackLead() ?: return@traced
        val stack = notificationStack() ?: return@traced
        val children = (0 until stack.childCount).map { stack.getChildAt(it) }
            .filter { it.javaClass.name.contains("ExpandableNotificationRow") }
        val index = MiniPlayerRowIndex.build(children, ::rowKey, ::childRows,
            kept.filterValues { it.row.isAttachedToWindow }.mapValues { it.value.row })
        val keep = index[lead] ?: return@traced
        val rows = LockIslands.stackMembers.asSequence().filter { it != lead }
            .mapNotNull { index[it] }
            .filter { it !== keep && !isInside(keep, it) }.distinct().toList()
        if (pileTraceNext) trace("pile p=${"%.2f".format(progress)} lead=${shortKey(lead)} keep=${shortName(keep)}" +
            "@${(keep.translationY).toInt()} members=${LockIslands.stackMembers.joinToString(",") { shortKey(it) }} " +
            "rows=${rows.joinToString(",") { shortName(it) + "@" + it.translationY.toInt() }} " +
            "missing=${LockIslands.stackMembers.filter { it != lead && it !in index }.joinToString(",") { shortKey(it) }}")
        if (rows.isEmpty()) return@traced
        // Their turns: the nearest to the lead in the stack first.
        val at = stackTargetY(keep) + keep.top
        rows.map { it to kotlin.math.abs(stackTargetY(it) + it.top - at) }
            .sortedBy { it.second }.forEachIndexed { i, (row, _) ->
            val pile = piles.getOrPut(row) {
                // First seen where the lead is: nothing moves at once.
                PileRow(row).also { it.out.value = pileTarget(progress, i + 1) }
            }
            pile.turn = i + 1
        }
    }

    private var pileFoundAt = 0L
    private var pileTraceNext = false
    private var pileMoving = false

    /**
     * The rows are sprung and placed right before the frame is drawn, not on the lead's frame
     * callback: the stack writes where it draws a row - superTranslationY, superScale - later in
     * the same frame than that callback, so a row read there was placed against the stack's last
     * frame. As the stack laid the pile out again with the lead taken home (0.960 -> 0.885, 9px
     * down over 200ms), the row shook all the way (2026-09-26) - the same as the card's (see
     * MiniCardMorph.preDraw).
     */
    private val pilePreDraw = ViewTreeObserver.OnPreDrawListener {
        android.os.Trace.beginSection("MC pilePreDraw")
        try { pileMoving = stepPiles() } finally { android.os.Trace.endSection() }
        true
    }

    private var pileObserved: View? = null

    private fun observePiles(on: Boolean) {
        if (on && pileObserved?.isAttachedToWindow == true) return
        pileObserved?.viewTreeObserver?.takeIf { it.isAlive }?.removeOnPreDrawListener(pilePreDraw)
        pileObserved = null
        if (!on) return
        val stack = notificationStack() ?: return
        stack.viewTreeObserver.addOnPreDrawListener(pilePreDraw)
        pileObserved = stack
    }

    /** Where row [turn] is headed while the lead is at [progress]: behind it by its turn. */
    private fun pileTarget(progress: Float, turn: Int): Float {
        val lag = (turn * PILE_STAGGER).coerceAtMost(PILE_STAGGER_MAX)
        return ((progress - lag) / (1f - lag)).coerceAtLeast(0f)
    }

    /** Every row's spring a frame on, toward its turn behind the lead, and drawn there. */
    private fun stepPiles(): Boolean {
        val traceIt = pileTraceNext
        pileTraceNext = false
        val now = System.nanoTime()
        val dt = if (pileLast == 0L) 1f / 120f else ((now - pileLast) / 1e9f).coerceIn(0f, 0.05f)
        pileLast = now
        var moving = false
        val xy = IntArray(2)
        val it = piles.values.iterator()
        while (it.hasNext()) {
            val pile = it.next()
            val row = pile.row
            if (!row.isAttachedToWindow) {
                it.remove()
                continue
            }
            hideRow(row)
            pileRows += row
            pile.out.target = pileTarget(pileAt, pile.turn)
            pile.out.step(dt)
            if (!pile.out.atRest()) moving = true
            val u = pile.out.value
            val base = hiddenRows[row] ?: 1f
            val ta = base * MiniCardMorph.smooth(PILE_IN_FROM, PILE_IN_TO, u)
            if (kotlin.math.abs(row.transitionAlpha - ta) > 0.002f) row.transitionAlpha = ta
            // Where the stack draws it: its own place and scale in the pile, on its render node.
            val ty = runCatching { (Xp.callMethod(row, "getSuperTranslationY") as Number).toFloat() }
                .getOrDefault(row.translationY)
            val s = runCatching { (Xp.callMethod(row, "getSuperScaleY") as Number).toFloat() }
                .getOrDefault(row.scaleY).takeIf { it > 0.01f } ?: 1f
            // Its top left before the matrix, in the matrix's space (the parent's, at left/top).
            val mx = row.pivotX * (1f - s)
            val my = ty + row.pivotY * (1f - s)
            (row.parent as? View)?.getLocationOnScreen(xy) ?: continue
            val w = row.width * s
            val h = rowHeight(row) * s
            val native = CoverMorphMotion.Box(xy[0] + row.left + mx, xy[1] + row.top + my, w, h)
            val island = pileFrom
            val m = pile.matrix
            m.reset()
            if (island != null && u < 1f - 0.0005f || u > 1f + 0.0005f) {
                // Out from under the island at its width, centred on it.
                val k0 = if (island != null && w > 0f) island.w / w else 1f
                val start = if (island != null) CoverMorphMotion.Box(island.cx() - w * k0 / 2f,
                    island.cy() - h * k0 / 2f, w * k0, h * k0) else native
                val box = lerpBox(start, native, u)
                val k = if (w > 0f) box.w / w else 1f
                m.setScale(k, k, mx, my)
                m.postTranslate(box.x - native.x, box.y - native.y)
            }
            row.setAnimationMatrix(m)
            if (traceIt) trace("  pile ${shortName(row)} #${pile.turn} u=${"%.2f".format(u)}>" +
                "${"%.2f".format(pile.out.target)} ta=${"%.2f".format(ta)} at=${native.y.toInt()} " +
                "s=${"%.3f".format(s)} from=${island?.let { "${it.cx().toInt()},${it.cy().toInt()} w${it.w.toInt()}" }}")
        }
        return moving
    }

    /** The lead has landed out in its row and the rows are still on their way: they go on on their own. */
    private val pileSettle = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!pileMoving && piles.values.all { it.out.value == 1f }) {
                finishPile(true)
                return
            }
            // The rows are stepped only in the stack's own pre-draw. A stack that no longer
            // draws - the lock screen gone, rebuilt, this runtime destroyed - never steps them
            // home, and this asked for a frame every vsync for as long as SystemUI lived.
            val stack = pileObserved
            if (destroyed || stack?.isShown != true ||
                android.os.SystemClock.uptimeMillis() - pileSettleSince > PILE_SETTLE_MAX_MS) {
                finishPile(true)
                return
            }
            // Stepped and placed before the frame is drawn (pilePreDraw): this only asks for the frame.
            observePiles(true)
            pileObserved?.invalidate()
            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    /** The stack island is on its way back into the row: by a switch, or a morph of its own. */
    private fun stackGoingHome(): Boolean =
        exchange?.movers?.get(STACK_ISLAND)?.headedHome == true ||
            noteMorphKey == STACK_ISLAND && morph?.toNative == false

    /** The last tenth of a pile's progress traced, so a pile is traced ten times, not every frame. */
    private var pileTraceBucket = -1

    private fun shortKey(key: String): String = key.substringAfter('|').substringBefore('|').substringAfterLast('.')

    private fun rowHeight(row: View): Float =
        runCatching { (Xp.callMethod(row, "getActualHeight") as Number).toFloat() }.getOrNull()
            ?.takeIf { it > 0f } ?: row.height.toFloat()

    /**
     * The stack island's lead has landed: out in its row ([toRow]) the rows still on their way
     * go on to theirs, a turn behind; home, whatever is left of them goes with it.
     */
    private fun endPile(toRow: Boolean) {
        trace("pile end toRow=$toRow rows=${pileRows.joinToString(",") { shortName(it) }}")
        pileTraceBucket = -1
        pileAt = if (toRow) 1f else 0f
        if (toRow && piles.values.any { !it.out.atRest() || it.out.value != 1f }) {
            pileMoving = true
            pileSettleSince = android.os.SystemClock.uptimeMillis()
            Choreographer.getInstance().removeFrameCallback(pileSettle)
            Choreographer.getInstance().postFrameCallback(pileSettle)
            return
        }
        finishPile(toRow)
    }

    private fun finishPile(toRow: Boolean) {
        Choreographer.getInstance().removeFrameCallback(pileSettle)
        observePiles(false)
        pileMoving = false
        pileFoundAt = 0L
        for (row in pileRows) {
            row.setAnimationMatrix(null)
            if (toRow) showRow(row)
            else {
                row.transitionAlpha = 0f
                hideRowUntilGone(row, STACK_ISLAND)
            }
        }
        pileRows.clear()
        piles.clear()
        pileLast = 0L
        pileFrom = null
        if (!toRow) stackLeadKey = null
    }

    /** NotificationStackingCalculator.calculateScaleForOtherStackedCards. */
    private fun otherStackedScale(p: Float): Float = when {
        p < 1f -> lerp(1f, 0.934f, p)
        p < 2f -> lerp(0.934f, 0.85f, p - 1f)
        else -> lerp(0.85f, 0.8f, (p - 2f).coerceAtMost(1f))
    }.coerceAtLeast(0.8f)

    /**
     * The rows with no place in the row, this frame, as the stack's fold moves them. Under the
     * finger coming down they follow the card's pull with the stack's own friction, whole; let
     * go, they spring back and go out on the fold's alpha spring if the card is headed for the
     * row, stay if it goes back up. Going up they come in on that spring once the music is on
     * its way into the card for good.
     */
    private fun foldRows(g: Group, lead: MiniCardMorph, now: Long) {
        val dt = if (g.foldLast == 0L) 1f / 120f else ((now - g.foldLast) / 1000f).coerceIn(0f, 0.05f)
        g.foldLast = now
        val box = lead.containerBox()
        if (g.down && g.cardTop.isNaN() && box != null) g.cardTop = box.y
        if (lead.held) {
            if (g.down && box != null) {
                val range = dp(FOLD_PULL_RANGE_DP).toFloat()
                val t = ((box.y - g.cardTop) / range).coerceIn(0f, 1f)
                g.foldDy.value = (t * t * t / 3f - t * t + t) * range
                g.foldDy.target = g.foldDy.value
                g.foldDy.velocity = 0f
                // The pile gathers with the pull, as far as the finger has taken it.
                g.foldK.value = t
                g.foldK.target = t
                g.foldK.velocity = 0f
            }
            return
        }
        g.foldDy.target = 0f
        g.foldAlpha.target = if (lead.toNative) 1f else 0f
        g.foldK.target = if (lead.toNative) 0f else 1f
        g.foldDy.step(dt)
        g.foldAlpha.step(dt)
        g.foldK.step(dt)
    }

    /** A finger has started pulling the music up ([small]: out of the small island). */
    fun anticipateRows(small: Boolean) {
        if (rowsAnticipated || group != null || !canDrag(fromNative = false, small = small)) return
        if (LockIslands.notes.isEmpty()) return
        rowsAnticipated = true
        updateVisibility()
    }

    /** ...and let go without opening anything: the stack leaves the rows out again. */
    fun stopAnticipating() {
        if (!rowsAnticipated) return
        rowsAnticipated = false
        if (group != null) return
        rowsHeldUntil = android.os.SystemClock.uptimeMillis() + ROW_GONE_MS
        for (key in rowKeys()) findRow(key)?.let { hideRowUntilGone(it.second, key) }
        updateVisibility()
    }

    // ---- the small island coming and going

    /** The small island's presence, 0 gone to 1 there, sprung the same way. */
    private val smallGrow = Jelly(SWAP_RESPONSE, SWAP_DAMPING)
    private var smallGrowing = false
    private var smallGrowLast = 0L

    private val smallGrowFrame = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) { android.os.Trace.beginSection("MC smallGrow"); try {
            if (!smallGrowing) return
            val dt = if (smallGrowLast == 0L) 1f / 120f
                else ((frameTimeNanos - smallGrowLast) / 1e9f).coerceIn(0f, 0.05f)
            smallGrowLast = frameTimeNanos
            smallGrow.step(dt)
            applySmallGrow()
            if (smallGrow.atRest()) {
                smallGrowing = false
                if (smallGrow.target == 0f) smallIsland?.visibility = View.GONE
                else restoreSmallIslandShape()
            } else Choreographer.getInstance().postFrameCallback(this)
        } finally { android.os.Trace.endSection() } }
    }

    /**
     * The small island shown or not: coming up it grows out of nothing in its place, going it
     * shrinks away there - unless the row itself is going, when it just goes with it.
     */
    private fun setSmallShown(shown: Boolean, animate: Boolean) {
        val small = smallIsland ?: return
        val visible = small.visibility == View.VISIBLE
        if (visible != shown) {
            trace("small ${if (shown) "show" else "hide"} animate=$animate key=${smallKey?.takeLast(6)} " +
                "noteMorph=${noteMorphKey?.takeLast(6)} out=$flightOut landing=$flightLanding group=${group != null}")
        }
        if (shown && visible && (!smallGrowing || smallGrow.target == 1f)) return
        if (!shown && (!visible || (smallGrowing && smallGrow.target == 0f))) return
        if (!animate || (swap?.smallMode ?: SMALL_KEPT) != SMALL_KEPT) {
            smallGrowing = false
            Choreographer.getInstance().removeFrameCallback(smallGrowFrame)
            smallGrow.value = if (shown) 1f else 0f
            smallGrow.target = smallGrow.value
            small.visibility = if (shown) View.VISIBLE else View.GONE
            if (shown && landingBox == null) restoreSmallIslandShape()
            return
        }
        if (shown && !visible) {
            smallGrow.value = 0f
            smallGrow.velocity = 0f
            small.visibility = View.VISIBLE
        }
        smallGrow.target = if (shown) 1f else 0f
        if (!smallGrowing) {
            smallGrowing = true
            smallGrowLast = 0L
            applySmallGrow()
            Choreographer.getInstance().postFrameCallback(smallGrowFrame)
        }
    }

    /** Another island in the small island's place: it comes up there from nothing. */
    private fun regrowSmall() {
        smallGrow.value = 0f
        smallGrow.velocity = 0f
        smallGrow.target = 1f
        if (!smallGrowing) {
            smallGrowing = true
            smallGrowLast = 0L
            Choreographer.getInstance().postFrameCallback(smallGrowFrame)
        }
        applySmallGrow()
    }

    private fun applySmallGrow() {
        val small = smallIsland ?: return
        val d = discDiameter().toFloat()
        val v = smallGrow.value
        val side = lerp(d * 0.4f, d, v).coerceAtLeast(1f).roundToInt()
        small.setShape(side, side, 0)
        small.setIconAlpha(MiniCardMorph.smooth(0.3f, 1f, v))
        small.alpha = MiniCardMorph.smooth(0f, 0.5f, v)
    }

    // ---- the finger on a row of islands

    private var islandDragging = false

    /**
     * The finger pulling sideways on a row of islands, as the super island follows it
     * (IslandSwipeAnimator): progress is the pull over half the width, times 0.14. The pill
     * narrows by that share; pulled toward the small island it leans that way, pulled away the
     * small island reaches toward it, by a quarter of the pill's width. Neither fades as the
     * super island's do: let go, the switch took over at full opacity and the pill flashed
     * (2026-09-25, the user had the fade taken out).
     */
    fun islandDrag(dx: Float) {
        islandDragStep(dx)
    }

    private fun islandDragStep(dx: Float) {
        val view = player ?: return
        // A switch still settling is finished where it was headed: the finger has the row now.
        if (swap != null) endSwap()
        if (colorOs() && islandKeys.size >= 2 && rowPages()) {
            gooDrag(dx)
            return
        }
        if (!islandDragging) springSmallNudgeBack(0f, 0f)
        islandDragging = true
        // The row's end: nothing to switch to, so the pull takes the pill with it instead - it
        // runs into the torch or the camera there and they give way, as they do for a lone
        // island's pull (the user, 2026-09-29).
        val atEnd = !canSwitchIsland(next = dx < 0f)
        if (atEnd) {
            view.scaleX = 1f
            view.scaleY = 1f
            view.setNudge(pillNudgeX(dx, host.resources.displayMetrics.density), 0f)
            // Back from a pull the other way, the small island leaves the shape it had for it.
            if (smallIsland?.visibility == View.VISIBLE && !smallGrowing) restoreSmallIslandShape()
            return
        }
        val p = (kotlin.math.abs(dx) / (host.width / 2f).coerceAtLeast(1f) * SWIPE_SHARE)
            .coerceAtMost(SWIPE_SHARE * 1.5f)
        val towardSmall = dx > 0f
        view.pivotX = view.width / 2f
        view.pivotY = view.height / 2f
        view.scaleX = 1f - p
        view.scaleY = 1f - p * 0.25f
        val small = smallIsland?.takeIf { it.visibility == View.VISIBLE } ?: return
        val d = discDiameter().toFloat()
        val w = view.width.toFloat()
        if (towardSmall) {
            view.setNudge((smallRest[0] - (view.left + view.translationX + w / 2f)) * p, 0f)
            val side = (d * (1f - 0.2f * p / SWIPE_SHARE)).roundToInt()
            small.setShape(side, side, 0)
        } else {
            view.setNudge(0f, 0f)
            val rest = view.restBoxOnScreen() ?: return
            widenSmallIsland(rest)
            small.setShape((d + w * p * 0.5f).roundToInt(), d.roundToInt(), -(w * p * 0.25f).roundToInt())
            small.alpha = 1f
        }
    }

    /** The finger is off: over the threshold the switch runs, under it the row springs back. */
    fun islandDragEnd(commit: Boolean, next: Boolean, vx: Float = 0f) {
        if (gooActive && gooHeld) {
            // ColorOS decides by where the finger left the gesture, and how fast.
            gooLetGo(vx)
            return
        }
        if (!islandDragging) return
        // Past the row's end there is nothing to switch to: it springs back as from a short pull.
        val switchable = canSwitchIsland(next)
        if (commit && switchable) {
            // A fling the way of the switch hands the switch its speed; one back against it none.
            switchIsland(next, flingPx = if (next == vx < 0f) kotlin.math.abs(vx) else 0f)
            return
        }
        val view = player ?: return
        islandDragging = false
        view.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(SPRING_BACK_MS)
            .setInterpolator(android.view.animation.PathInterpolator(0.2f, 0.9f, 0.3f, 1.05f))
            .start()
        view.springNudgeBack(0f, 0f)
        restoreSmallIslandShape()
    }

    private fun resetIslandDrag() {
        // The finger still holds a ColorOS gesture: only its own let-go (or cancel, through
        // islandDragEnd) ends it. A refresh it starts itself came back here and killed it, and
        // the let-go found nothing to animate - the pill snapped home (filmed 2026-10-18).
        if (gooActive && gooHeld) return
        if (!islandDragging) return
        islandDragging = false
        player?.let {
            it.animate().cancel()
            it.scaleX = 1f
            it.scaleY = 1f
            it.alpha = 1f
            it.clearNudge()
        }
    }

    // ------------------------------------------------------------ ColorOS: one island at a time

    /** MiniPlayerConfig.PILL_STYLE: ColorOS's capsule, or HyperOS's big and small islands. */
    fun colorOs(): Boolean = MiniPlayerConfig.colorOs(config)

    /** The pill-to-card choreography of the row's style; the morph's engine is shared. */
    private fun pillMorphStyle(): PillMorphStyle = PillMorphStyle.of(colorOs())

    fun colorOsStyle(): Boolean = colorOs()

    /**
     * The pill's own face, on every view that wears it - the pill, a switch's stand-in, a
     * flight: ColorOS's capsule picture and content size, or the super island's. A flight left
     * at the view's defaults wore HyperOS's round picture and bigger lines in a ColorOS row, and
     * a pull held part way showed a HyperOS island growing out of the capsule (2026-10-24).
     */
    private fun stylePillFace(view: MiniPlayerView) {
        view.setCompactScale(compactScale() * rowStyleScale() * pillSizeScale())
        view.setFitArtwork(colorOs())
    }

    /**
     * The torch and the camera, circle and glyph, against the capsule's height: ColorOS draws
     * them smaller than the capsule, which balances the row (the user's request, 2026-10-18).
     * At full size they take that room back from the capsule's width (see pillRest).
     */
    private fun rowStyleScale(): Float =
        if (colorOs() && !MiniPlayerConfig.fullSizeButtons(config)) COLOROS_SHORTCUT else 1f

    private fun pillSizeScale(): Float = MiniPlayerConfig.rowSizeScale(config, MiniPlayerConfig.PILL_SIZE)

    private fun shortcutScale(): Float =
        rowStyleScale() * MiniPlayerConfig.rowSizeScale(config, MiniPlayerConfig.SHORTCUT_SIZE)

    private fun shortcutDiameter(): Int = (dp(configuredHeightDp) * shortcutScale()).roundToInt()

    private fun sizedPillWidth(available: Int): Int =
        (available * pillSizeScale()).roundToInt().coerceAtLeast(minOf(available, dp(MiniPlayerGeometry.MIN_PILL_DP)))

    /** The glass of ColorOS's row: the brackets, and through a pull or a switch all of it. */
    private var gooGlass: GooGlass? = null

    /** One switch's islands and frames, from when the drag goes past the pull. */
    private class GooSwitch(val next: Boolean, val oldKey: String, val rest: CoverMorphMotion.Box)

    private var goo: GooSwitch? = null

    /**
     * Touch owns progress while held; the spring owns it only after release. A following
     * spring continued moving even with a stationary finger, making the capsule drift.
     * Release starts at the last rendered pose with the measured touch velocity.
     */
    private val gooP = Jelly(GOO_RESPONSE, GOO_DAMPING)
    private var gooActive = false
    private var gooHeld = false
    private var gooNext = true
    private var gooRest: CoverMorphMotion.Box? = null

    /**
     * The finger's dx at which the island now in the capsule took it: a whole switch done under
     * the finger starts the next pull from there, so one long drag goes through island after
     * island, as ColorOS's does.
     */
    private var gooBase = 0f
    private var gooLast = 0L
    private var gooFrameOn = false
    private var gooBeginning = false
    private val gooShape = Path()

    /** The views' Soft Glass and the liquid glass crossing over (ColorOS fades its card blur about this long). */
    private val GLASS_FADE_MS = 220L

    private fun gooGap(): Float = dp(MiniPlayerGeometry.DISC_GAP_DP).toFloat()

    private fun gooBlurPx(): Float = dp(ColorOsPill.BLUR_DP).toFloat()

    /** Where the brackets stand, out of the capsule's ends: the neighbours come out of them. */
    private fun gooOut(): Float = dp(ColorOsPill.BRACKET_OUT_DP).toFloat()

    private fun gooStroke(): Float =
        ColorOsPill.BRACKET_STROKE_DP * context.resources.displayMetrics.density

    /** The drag that makes a whole switch: the arriving edge's whole way, one to one. */
    // ColorOS scrolls one capsule width per switch.
    private fun gooSpan(rest: CoverMorphMotion.Box): Float = rest.w.coerceAtLeast(1f)

    /** The shared glass as [path] (screen pixels), laid over a band twice the capsule's height. */
    private fun showGoo(path: Path, rest: CoverMorphMotion.Box) {
        hintsDrawn = null
        placeGlass(glassView(merge = false), path, rest)
    }

    /**
     * The two capsules and their neck as one liquid glass at [alpha] (joinStrength), over the
     * views' own Soft Glass at 1 - [alpha]: one blur while they run together, Soft Glass apart.
     */
    private fun showMerge(path: Path, rest: CoverMorphMotion.Box, alpha: Float) {
        mergeAlpha = alpha
        placeGlass(glassView(merge = true), path, rest)
    }

    private fun hideMerge() {
        mergeAlpha = 0f
        mergeGlass?.let { if (it.visibility != View.GONE) { it.clearShape(); it.visibility = View.GONE } }
    }

    private var mergeGlass: GooGlass? = null
    private var mergeAlpha = 0f
    private val mergeShape = Path()

    private fun glassView(merge: Boolean): GooGlass {
        val view = player
        val existing = if (merge) mergeGlass else gooGlass
        if (existing != null) return existing
        return GooGlass(context).also {
            if (merge) mergeGlass = it else gooGlass = it
            // Under the pill and anything a switch puts under it (ghostIndex).
            host.addView(it, maxOf(0, if (view != null) host.indexOfChild(view) else 0), ViewGroup.LayoutParams(1, 1))
            if (!merge) host.viewTreeObserver.addOnPreDrawListener(gooFollow)
        }
    }

    private fun placeGlass(glass: GooGlass, path: Path, rest: CoverMorphMotion.Box) {
        val bandH = (rest.h * 2f).roundToInt()
        if (glass.layoutParams.width != host.width || glass.layoutParams.height != bandH) {
            glass.layoutParams = glass.layoutParams.apply { width = host.width; height = bandH }
            glass.measure(View.MeasureSpec.makeMeasureSpec(host.width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(bandH, View.MeasureSpec.EXACTLY))
            glass.layout(glass.left, glass.top, glass.left + host.width, glass.top + bandH)
        }
        glass.dress(MiniPlayerRuntime.materialGeneration) { MiniPlayerRuntime.material(it, loader) }
        val xy = IntArray(2).also(host::getLocationOnScreen)
        val bandTop = rest.cy() - bandH / 2f
        gooGlassX = -glass.left.toFloat()
        gooGlassY = bandTop - xy[1] - glass.top
        glass.translationX = gooGlassX
        glass.translationY = gooGlassY
        glass.setPath(path, xy[0].toFloat(), bandTop)
        if (glass.visibility != View.VISIBLE) glass.visibility = View.VISIBLE
    }

    private fun hideGoo() {
        hintsDrawn = null
        hideMerge()
        gooGlass?.let {
            if (it.visibility == View.GONE) return
            it.clearShape()
            it.visibility = View.GONE
        }
    }

    private val gooFollowMatrix = Matrix()

    /**
     * The glass goes with the pill whatever moves it: its fade, the buttons' zoom and swipe, the
     * press and the squeeze (the pill's animation matrix, MiniPlayerController.followShortcuts),
     * and a nudge. Hidden whenever that matrix was set, the brackets went the moment the pill
     * was pressed (filmed 2026-10-18).
     */
    private val gooFollow = android.view.ViewTreeObserver.OnPreDrawListener {
        val lift = bracketLift()
        // Each bracket shrinks into its own centre, where it stands: drawn again at that size.
        if (kotlin.math.abs(lift - hintsLift) > 0.01f || lift == 0f && hintsLift != 0f) {
            hintsLift = lift
            placeHints()
        }
        followGlass(gooGlass, 1f, lift)
        followGlass(mergeGlass, mergeAlpha, lift)
        true
    }

    /**
     * How far the capsule has been pulled up off its place, 0 to 1 over BRACKET_LIFT_DP: its
     * brackets shrink, fade and blur away with it and come back as it comes down. They stood
     * whole beside a capsule pulled up into a card (the user, 2026-10-25).
     */
    private fun bracketLift(): Float {
        val view = player ?: return 0f
        if (gooActive) return 0f
        val rest = view.restBoxOnScreen() ?: return 0f
        val top = (spread?.lead?.takeIf { it.active }?.containerBox() ?: morph?.containerBox())?.y
            ?: (rest.y + view.nudgeY)
        return ((rest.y - top) / dp(BRACKET_LIFT_DP)).coerceIn(0f, 1f)
    }

    /** The blur each glass has now, so an unchanged one is not set again. */
    private val bracketBlurOf = java.util.WeakHashMap<View, Float>()

    private fun followGlass(glass: GooGlass?, share: Float, lift: Float = 0f) {
        val view = player
        if (glass != null && view != null && glass.visibility == View.VISIBLE) {
            // The list opening or folding: its stand-in is the capsule, the pill itself is out of sight.
            val shown = when {
                spread?.let { it.leadView != null && it.phase != SPREAD_OPEN } == true -> 1f
                view.visibility == View.VISIBLE -> view.alpha * view.transitionAlpha
                else -> 0f
            }
            val a = shown * share * (1f - lift)
            if (glass.alpha != a) glass.alpha = a
            // In whole pixels: a new blur effect is a new offscreen pass.
            val blur = kotlin.math.round(lift * BRACKET_LIFT_BLUR_DP * density())
            if (bracketBlurOf[glass] != blur) {
                bracketBlurOf[glass] = blur
                glass.setRenderEffect(if (blur < 1f) null
                    else android.graphics.RenderEffect.createBlurEffect(blur, blur, android.graphics.Shader.TileMode.DECAL))
            }
            val m = view.animationMatrix
            if (m == null || m.isIdentity) {
                if (glass.animationMatrix != null) glass.setAnimationMatrix(null)
            } else {
                // The pill's matrix is the host's conjugated into the pill's slot: back into the
                // host's, then into the glass's own slot.
                gooFollowMatrix.set(m)
                gooFollowMatrix.preTranslate(-view.left.toFloat(), -view.top.toFloat())
                gooFollowMatrix.postTranslate(view.left.toFloat(), view.top.toFloat())
                gooFollowMatrix.preTranslate(glass.left.toFloat(), glass.top.toFloat())
                gooFollowMatrix.postTranslate(-glass.left.toFloat(), -glass.top.toFloat())
                // Set again unchanged it still asks for a frame, and this runs on every one.
                if (glass.animationMatrix != gooFollowMatrix) glass.setAnimationMatrix(gooFollowMatrix)
            }
            // At rest the brackets stand about the rest frame; a nudge carries the pill off it.
            // With the list's lead as the capsule they go with the lead: the hidden pill still
            // held the finger's first lift, and they came back 77px up, then jumped (2026-11-18).
            val lead = spread?.lead?.takeIf { it.active }?.containerBox()
            val rest = if (lead != null) view.restBoxOnScreen() else null
            val nx = if (gooActive) 0f else if (lead != null && rest != null) lead.cx() - rest.cx() else view.nudgeX
            val ny = if (gooActive) 0f else if (lead != null && rest != null) lead.y - rest.y else view.nudgeY
            if (glass.translationX != gooGlassX + nx) glass.translationX = gooGlassX + nx
            if (glass.translationY != gooGlassY + ny) glass.translationY = gooGlassY + ny
        }
    }

    /** Where showGoo last put the glass, before any nudge. */
    private var gooGlassX = 0f
    private var gooGlassY = 0f

    /**
     * The finger dragging the capsule sideways with other islands in the row, [dx] from where it
     * went down: a capsule's width is one switch, sampled directly on the next display frame.
     */
    private fun gooDrag(dx: Float) {
        val view = player ?: return
        val starting = !islandDragging
        islandDragging = true
        // A drag is not a press: the pill comes back up from the finger's press as it goes, as
        // ColorOS's does. Left pressed, its squeeze was carried onto the glass - the brackets
        // stood in, and stepped back out at the let-go (filmed 2026-10-19).
        if (starting) squeeze.pressPill(false)
        if (starting) {
            if (gooActive) {
                // A switch still running from a let-go: the finger takes it where it is.
                val rest = gooRest ?: return
                gooHeld = true
                gooBase = dx - gooP.value * gooSpan(rest) * if (gooNext) -1f else 1f
            } else {
                gooRest = view.restBoxOnScreen() ?: return
                gooActive = true
                gooHeld = true
                gooBase = 0f
                gooP.value = 0f
                gooP.velocity = 0f
                gooP.target = 0f
                gooNext = dx < 0f
            }
        }
        val rest = gooRest ?: return
        val local = dx - gooBase
        // The way is the finger's while nothing has come out yet.
        if (goo == null && gooP.value < 0.02f && local != 0f) gooNext = local < 0f
        val along = (if (gooNext) -local else local) / gooSpan(rest)
        gooP.target = along.coerceIn(-0.05f, 1.05f)
        gooRun()
    }

    /** The finger off: on to the end, or back, with the speed the gesture had. */
    private fun gooLetGo(vx: Float) {
        val rest = gooRest ?: run { endGoo(); return }
        islandDragging = false
        gooHeld = false
        gooBase = 0f
        val span = gooSpan(rest)
        val v = (if (gooNext) -vx else vx) / span
        val fling = GOO_FLING_DP * context.resources.displayMetrics.density / span
        val on = v > fling || v > -fling && gooP.value > GOO_COMMIT_AT
        gooP.velocity = v
        gooP.target = if (on) 1f else 0f
        gooP.response = GOO_RESPONSE
        gooRun()
    }

    /** The next island (or the one before it) takes the capsule, run by the spring alone. */
    private fun switchGoo(next: Boolean) {
        val rest = player?.restBoxOnScreen() ?: return
        gooRest = rest
        gooActive = true
        gooHeld = false
        gooNext = next
        gooP.value = 0f
        gooP.velocity = 0f
        gooP.target = 1f
        gooP.response = GOO_RESPONSE
        gooRun()
    }

    private fun gooRun() {
        if (gooFrameOn) return
        gooFrameOn = true
        gooLast = 0L
        Choreographer.getInstance().postFrameCallback(gooFrame)
    }

    private val gooFrame = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) { android.os.Trace.beginSection("MC goo"); try {
            gooFrameOn = false
            if (!gooActive) return
            val rest = gooRest ?: return
            val dt = if (gooLast == 0L) 1f / 120f
                else ((frameTimeNanos - gooLast) / 1e9f).coerceIn(0f, 0.05f)
            gooLast = frameTimeNanos
            if (gooHeld) {
                gooP.value = gooP.target
                gooP.velocity = 0f
            } else {
                gooP.step(dt)
            }
            if (gooHeld && gooP.value >= 1f) {
                // Draw the boundary before committing, even when one move crossed the entire
                // switch. Otherwise no incoming island may have been bound yet.
                gooDraw(1f)
                completeGoo()
                gooBase += gooSpan(rest) * if (gooNext) -1f else 1f
                gooP.value -= 1f
                gooP.target -= 1f
            }
            gooDraw(gooP.value)
            if (!gooHeld && gooP.atRest()) {
                if (gooP.target >= 1f) completeGoo()
                endGoo()
                return
            }
            // A held pose changes only on MOVE; do not animate toward a stationary finger.
            if (!gooHeld) {
                gooFrameOn = true
                Choreographer.getInstance().postFrameCallback(this)
            }
        } finally { android.os.Trace.endSection() } }
    }

    /** The gesture at [p] of its way: the arriving island's edge across the row, with the finger. */
    private fun gooDraw(p: Float) {
        val rest = gooRest ?: return
        val f = ColorOsPill.frame(rest, p, gooNext, gooGap(), gooOut(), gooStroke())
        // Until the arriving island is round it is only glass; from there it has the capsule.
        if (p >= ColorOsPill.roundAt(rest, gooStroke()) && (goo != null || beginGoo())) {
            gooDrawSwitch(goo ?: return, f, p)
            return
        }
        goo?.let(::revertGoo)
        val view = player ?: return
        view.beginMorph(layoutOnly = true)
        // The pill keeps its own glass (Soft Glass draws its rim from the view's own rounded
        // frame; the shared glass, one wide view cut by a path, came out a plain blur until the
        // pill settled, 2026-10-20). The shared glass only draws what no view covers.
        view.suppressBackdropBlur(false)
        view.setMorphFrame(f.old, f.old.h / 2f, 1f)
        gooShrink(view, f.old, rest)
        val (oldSharp, _) = ColorOsPill.oldContent(p)
        view.setContentAlpha(1f)
        view.setContentBlur((1f - oldSharp) * gooBlurPx())
        gooShape.reset()
        ColorOsPill.earGlass(f.new, outerLeft = !gooNext, rest, gooStroke(), gooShape)
        gooBrackets(rest, f)
        showGoo(gooShape, rest)
        resetGlassFade()
    }

    /** The leaving island's content drawn in toward the bracket it hides in, as its glass narrows. */
    private fun gooShrink(view: MiniPlayerView, old: CoverMorphMotion.Box, rest: CoverMorphMotion.Box,
                          toLeft: Boolean = gooNext) {
        // With the glass, not ahead of it: under sqrt half the width still drew 71% of the content,
        // which read as cut off rather than drawn in (filmed 2026-10-20).
        val scale = (old.w / rest.w).coerceIn(0.2f, 1f)
        // The hiding end's centre, the way the finger went: the left end on a swipe left.
        view.setContentScale(scale, if (toLeft) old.h / 2f else old.w - old.h / 2f)
    }

    /** The two ears about [rest], scaled as ColorOS scales its ear views through a switch. */
    private fun gooBrackets(rest: CoverMorphMotion.Box, f: ColorOsPill.Frame) {
        ColorOsPill.neighbourPath(rest, right = gooNext, grow = f.bracket,
            out = gooOut(), stroke = gooStroke(), into = gooShape)
        ColorOsPill.neighbourPath(rest, right = !gooNext, grow = f.oldBracket,
            out = gooOut(), stroke = gooStroke(), into = gooShape)
    }

    private fun gooDrawSwitch(g: GooSwitch, f: ColorOsPill.Frame, p: Float) {
        val view = player ?: return
        val blur = gooBlurPx()
        val (oldSharp, oldSeen) = ColorOsPill.oldContent(p)
        val (newSharp, newSeen) = ColorOsPill.newContent(p, ColorOsPill.roundAt(g.rest, gooStroke()))
        // A capsule while wider than its ear's end; narrower it is drawn as its ear, its content gone.
        val oldGlass = f.oldBean < 0f
        // Joined, the liquid glass takes over from the views' Soft Glass on a short fade of its
        // own: tied to the finger it either lingered half way (each fading rim a ring inside the
        // blur) or snapped (2026-10-20).
        fadeGlassTo(if (ColorOsPill.joinStrength(f.new, if (oldGlass) f.old else null, f.reach) > 0.1f) 1f else 0f)
        val join = glassFade
        ghostPill?.let {
            if (!oldGlass) {
                if (it.visibility == View.VISIBLE) it.visibility = View.INVISIBLE
            } else {
                if (it.visibility != View.VISIBLE) it.visibility = View.VISIBLE
                it.setMorphFrame(f.old, minOf(f.old.w, f.old.h) / 2f, 1f - join)
                gooShrink(it, f.old, g.rest)
                it.setContentBlur((1f - oldSharp) * blur)
                it.setContentAlpha(oldSeen)
            }
        }
        view.setMorphFrame(f.new, f.new.h / 2f, 1f - join)
        // Grown in from the side it arrives on: left at the leaving island's scale, it shrank,
        // then jumped back to full size when the switch ended (2026-10-20).
        gooShrink(view, f.new, g.rest, toLeft = !gooNext)
        view.setContentBlur((1f - newSharp) * blur)
        view.setContentAlpha(newSeen)
        gooShape.reset()
        // The capsules are the views' own Soft Glass; joined, the liquid glass takes them over.
        if (!oldGlass) ColorOsPill.earGlass(f.old, outerLeft = gooNext, g.rest, gooStroke(), gooShape)
        gooBrackets(g.rest, f)
        showGoo(gooShape, g.rest)
        if (join > 0.01f || glassFadeTarget > 0f) {
            mergeShape.reset()
            ColorOsPill.gooPath(f.new, if (oldGlass) f.old else null, mergeShape, f.reach)
            showMerge(mergeShape, g.rest, join)
        } else hideMerge()
    }

    /**
     * The neighbour on the gesture's side takes the capsule: the pill holds it from here, a
     * stand-in the island leaving. False with nothing to switch to.
     */
    private fun beginGoo(): Boolean {
        val view = player ?: return false
        val rest = gooRest ?: return false
        val keys = islandKeys
        if (keys.size < 2 || !rowPages()) return false
        val next = gooNext
        val oldKey = selectedIsland?.takeIf { it in keys } ?: keys[0]
        val at = keys.indexOf(oldKey).coerceAtLeast(0)
        val newKey = keys[(at + if (next) 1 else keys.size - 1) % keys.size]
        val oldFrom = ColorOsPill.frame(rest, ColorOsPill.roundAt(rest, gooStroke()), next, gooGap(),
            gooOut(), gooStroke()).old
        aloneFirst = null
        preferredSmall = null
        selectedIsland = newKey
        // The pill holds the new island from here; its frame is the gesture's. A switch the
        // refresh starts is put away without taking the gesture with it.
        gooBeginning = true
        try {
            refresh()
            if (swap != null) endSwap()
        } finally { gooBeginning = false }
        endRow()
        startGhost(oldKey, oldFrom)
        ghostPill?.let {
            it.suppressBackdropBlur(false)
            it.setMorphFrame(oldFrom, oldFrom.h / 2f, 1f)
        }
        view.beginMorph(layoutOnly = true)
        view.suppressBackdropBlur(false)
        goo = GooSwitch(next, oldKey, rest)
        return true
    }

    /** Back short of the switch: the island that had the capsule has it again. */
    private fun revertGoo(g: GooSwitch) {
        goo = null
        endGhosts()
        if (g.oldKey in islandKeys) {
            selectedIsland = g.oldKey
            gooBeginning = true
            try { refresh() } finally { gooBeginning = false }
        }
    }

    /** A switch done: the stand-in goes, the arriving island has the capsule. */
    private fun completeGoo() {
        if (goo == null) return
        goo = null
        endGhosts()
    }

    /** The gesture over, or cut short: the pill has its own glass and frame back. */
    private var glassFade = 0f
    private var glassFadeTarget = 0f
    private var glassFadeAnim: android.animation.ValueAnimator? = null

    private fun fadeGlassTo(target: Float) {
        if (target == glassFadeTarget) return
        glassFadeTarget = target
        glassFadeAnim?.cancel()
        glassFadeAnim = android.animation.ValueAnimator.ofFloat(glassFade, target).apply {
            duration = (GLASS_FADE_MS * kotlin.math.abs(target - glassFade)).toLong().coerceAtLeast(1L)
            interpolator = android.view.animation.PathInterpolator(0.33f, 0f, 0.67f, 1f)
            addUpdateListener { a ->
                glassFade = a.animatedValue as Float
                player?.setMaterialAlpha(1f - glassFade)
                ghostPill?.setMaterialAlpha(1f - glassFade)
                mergeAlpha = glassFade
                if (glassFade <= 0.01f && glassFadeTarget == 0f) hideMerge() else followGlass(mergeGlass, mergeAlpha)
            }
            start()
        }
    }

    private fun resetGlassFade() {
        glassFadeAnim?.cancel()
        glassFadeAnim = null
        glassFade = 0f
        glassFadeTarget = 0f
        hideMerge()
    }

    private fun endGoo() {
        resetGlassFade()
        Choreographer.getInstance().removeFrameCallback(gooFrame)
        gooFrameOn = false
        val wasActive = gooActive
        gooActive = false
        gooHeld = false
        gooBase = 0f
        if (goo != null) completeGoo()
        islandDragging = false
        player?.let {
            if ((morph == null || flight != null) && pillLandingBox == null) it.endMorph()
            it.setContentAlpha(1f)
            it.setContentBlur(0f)
        }
        if (wasActive) schedulePosition()
        placeHints()
    }

    /** The lift the brackets were last drawn for (bracketLift). */
    private var hintsLift = 0f

    /** What the brackets stand drawn for. Setting the same outline again asks for another frame, for ever. */
    private var hintsDrawn: List<Any>? = null

    /** The row's islands can be swiped through: not with the stack out as its list. */
    // Only while it is open: opening and folding, the brackets go and come with the capsule (bracketLift).
    private fun rowPages(): Boolean = spread?.phase != SPREAD_OPEN

    /** The brackets at rest about the capsule, while there is anything to swipe to. */
    private fun placeHints() {
        // An update draws them about the capsule as it narrows and widens (applyUpdate).
        if (gooActive || swap?.kind == SWAP_UPDATE) return
        val view = player
        val rest = view?.takeIf { colorOs() && islandKeys.size >= 2 && rowPages() && it.visibility == View.VISIBLE }
            ?.restBoxOnScreen()
        if (rest == null) {
            hideGoo()
            return
        }
        val grow = 1f - BRACKET_LIFT_SHRINK * hintsLift
        val now = listOf(rest.x, rest.y, rest.w, rest.h, grow, host.width, MiniPlayerRuntime.materialGeneration)
        if (now == hintsDrawn) return
        gooShape.reset()
        ColorOsPill.neighbourPath(rest, right = false, grow = grow, out = gooOut(),
            stroke = gooStroke(), into = gooShape)
        ColorOsPill.neighbourPath(rest, right = true, grow = grow, out = gooOut(),
            stroke = gooStroke(), into = gooShape)
        showGoo(gooShape, rest)
        hintsDrawn = now
    }

    // ------------------------------------------------------------ one island out as its card

    /**
     * The music has other islands in the row to stay behind when it goes out as its card: it
     * goes out and comes back as a flight, as a notification does, and they keep the row.
     * Alone it has the media card's own morph, the pill and the card one or the other.
     */
    private fun musicFlies(): Boolean = !Main.coverSceneActive() && othersBesideMusic()

    /** There are islands other than the music's, in the row or out as their rows. */
    private fun othersBesideMusic(): Boolean {
        if (controller?.takeIf(::isUsable) == null) return false
        // A notification out as its row counts: the music going out takes its place.
        return LockIslands.notes.isNotEmpty() || islandKeys.any { it != MUSIC_ISLAND } ||
            LockIslands.releasedKeys().any { rowFor(it) != null }
    }

    /**
     * Into the cover or out of it with other islands in the row: the music goes as a flight, as
     * it does pulled up into its card or down out of it - the row's next island grows into the
     * pill as it leaves, and the others make room as it comes back. The pill itself going into
     * the cover, the others stood still and the pill swapped islands in one jump at the end.
     */
    private fun startSceneFlight(native: View, toNative: Boolean): Boolean {
        if (noteMorphKey != null || flight != null || exchange != null) return false
        val view = player?.takeIf { it.visibility == View.VISIBLE } ?: return false
        endSwap()
        endRow()
        resetIslandDrag()
        clearSmallNudge()
        view.clearNudge()
        if (toNative) {
            val fromSmall = selectedIsland != MUSIC_ISLAND
            if (fromSmall && smallKey != MUSIC_ISLAND) return false
            if (prepareFlight(MUSIC_ISLAND) == null) return false
            noteMorphKey = MUSIC_ISLAND
            flightFromSmall = fromSmall
            flightHome = if (fromSmall) HOME_SMALL else HOME_PILL
            flightOut = false
        } else {
            if (prepareFlight(MUSIC_ISLAND) == null) return false
            noteMorphKey = MUSIC_ISLAND
            flightFromSmall = false
            flightOut = false
            flightHome = if (MUSIC_ISLAND in releasedFromSmall) HOME_SMALL else HOME_PILL
            if (flightHome == HOME_PILL) {
                // The pill is the music's again: whatever took it forms into the small place.
                val oldBig = selectedIsland
                val oldSmall = smallKey
                selectedIsland = MUSIC_ISLAND
                refresh()
                startSwap(oldBig, oldSmall, intoSmall = true, popOut = colorOs())
            }
            refresh()
            position()
        }
        morphScene = true
        // The card is the flight's other end: out from under the pill's suppression.
        updateNativeSuppression(false)
        trace("scene flight ${if (toNative) "in" else "out"} home=${if (flightHome == HOME_PILL) "pill" else "small"} " +
            smallState())
        if (!startNoteMorph(MUSIC_ISLAND, native, toRow = toNative)) {
            morphScene = false
            return false
        }
        return true
    }

    /**
     * The media card dismissed while its session lives on: everything of the music's that was
     * waiting on the card lets go of it. A switch waited on a card being laid out that never
     * would be, and the notifications' islands stopped answering with it (PR #15).
     */
    fun onMediaCardRemoved() {
        exchange?.let { x ->
            if (x.expanded == MUSIC_ISLAND) x.expanded = null
            if (x.pending == MUSIC_ISLAND) x.pending = null
            // Out of the movers first: its morph ending must not settle it as a landing.
            x.movers.remove(MUSIC_ISLAND)?.let { m ->
                unland(m)
                m.morph?.cancel()
                recycleSmallView(m.view)
            }
            x.seats = x.seats?.let { s ->
                Seats(s.big?.takeUnless { it == MUSIC_ISLAND }, s.small?.takeUnless { it == MUSIC_ISLAND })
            }
            if (x.pending == null && x.movers.isEmpty()) endSwitch(x)
        }
        if (noteMorphKey == MUSIC_ISLAND || morph != null && noteMorphKey == null) morph?.cancel()
        if (rowWaitKey == MUSIC_ISLAND) abandonNoteMorph(MUSIC_ISLAND)
        releasedFromPill -= MUSIC_ISLAND
        releasedFromSmall -= MUSIC_ISLAND
        returning.remove(MUSIC_ISLAND)
        if (selectedIsland == MUSIC_ISLAND) selectedIsland = null
        if (preferredSmall == MUSIC_ISLAND) preferredSmall = null
        restoreHeader()
        scheduleRefresh()
    }

    /** The music is out as its card - the media card, or the cover - the row holding the others. */
    private fun musicExpanded(includeCover: Boolean): Boolean = MiniPlayerPresentationPolicy.mediaExpanded(
        cardPresent = Main.miniPlayerMediaCardPresent(),
        sessionUsable = controller?.let(::isUsable) == true,
        musicInRow = MUSIC_ISLAND in islandKeys,
        nativeRequested = MiniPlayerRuntime.nativeRequested(controller?.sessionToken),
        coverActive = includeCover && Main.coverModeOn(),
    )

    fun canvasPlayerInPill(): Boolean = config.getBoolean(MiniPlayerConfig.ENABLED) &&
        controller != null && !Main.coverModeOn() &&
        !MiniPlayerRuntime.nativeRequested(controller?.sessionToken)

    /** The music is out as the media card, the row holding the others. */
    private fun musicCarded(): Boolean = musicExpanded(includeCover = false)

    /** A pull down on the media card brings the music home as a flight (musicFlies). */
    fun musicCollapses(): Boolean = config.getBoolean(MiniPlayerConfig.ENABLED) &&
        musicFlies() && musicCarded() && morph == null && exchange == null && noteMorphKey == null &&
        spread == null

    /**
     * The one island out as its card and settled there - the super island's expanded island.
     * Null with every island in the row. Only ever one: another asked out takes its place.
     */
    private fun expandedKey(): String? {
        // The cover is the music's card: another island opened there takes its place, and the
        // cover goes (2026-09-25) - not a row of its own in the cover's stack beside the card.
        if (musicExpanded(includeCover = true)) return MUSIC_ISLAND
        return LockIslands.releasedKeys().firstOrNull { it != noteMorphKey && rowFor(it) != null }
    }

    /**
     * The super island's compareState for this row: whether [origin] takes the place [cur]
     * holds, the big island's when [big]. The music ranks above every notification in both
     * places - the user's call (2026-09-25); the super island's own gives it islandProperty 2,
     * which loses the big place to any focus notification.
     */
    private fun takesPlace(cur: String, origin: String, big: Boolean): Boolean {
        if (origin == MUSIC_ISLAND) return true
        if (cur == MUSIC_ISLAND) return false
        val c = LockIslands.rankOf(cur) ?: return true
        val o = LockIslands.rankOf(origin) ?: return false
        return LockIslands.takesPlace(c, o, big)
    }

    /** Who is in the big place and the small one once an expanded switch is over. */
    private class Seats(val big: String?, val small: String?)

    /**
     * The super island's expanded switch, as ClickEventCoordinator and its state handlers run it
     * (read from the plugin, 2026-09-25). [up] - in the big place if [fromPill], else the small
     * one - goes out as its card, and [down], out now, comes back in. Tapped in the big place,
     * that place is filled first (BigIslandStateHandler.handleFillInState): the small island
     * moves up into it and the next hidden one into the small place. Tapped in the small place,
     * the next hidden one fills that. Then [down] comes in at the big place
     * (handleReplacedState): if it takes the place from what is there, that one moves down to
     * the small place's turn; else [down] tries the small place itself, and whatever loses that
     * goes into hiding. So the card coming down does not simply land where the tapped island
     * was: with three, the third island can change places with it. With nothing out - the one
     * that was is on its way home already - only the place [up] leaves is filled.
     */
    private fun reseat(up: String, down: String?, fromPill: Boolean): Seats {
        val big0 = selectedIsland
        val small0 = smallKey
        val keys = islandKeys
        val at = keys.indexOf(big0).coerceAtLeast(0)
        // The hidden ones, next first: after the small island round the row.
        val hidden = (keys.drop(at) + keys.take(at))
            .filter { it != big0 && it != small0 && it != up && it != down }.toMutableList()
        var big: String?
        var small: String?
        if (fromPill) {
            big = small0?.takeIf { it != up && it != down } ?: hidden.removeFirstOrNull()
            small = hidden.removeFirstOrNull()
        } else {
            big = big0?.takeIf { it != up && it != down }
            small = hidden.removeFirstOrNull()
        }
        fun intoSmall(key: String) {
            val s = small
            when {
                s == null -> small = key
                takesPlace(s, key, big = false) -> { hidden.add(0, s); small = key }
                else -> hidden.add(0, key)
            }
        }
        val b = big
        when {
            down == null -> {}
            b == null -> big = down
            takesPlace(b, down, big = true) -> { big = down; intoSmall(b) }
            else -> intoSmall(down)
        }
        return Seats(big, small)
    }

    /** [key]'s card: the media card for the music, the notification's own row in the stack. */
    private fun nativeFor(key: String): View? = if (key == MUSIC_ISLAND)
        transitionHeader()?.takeIf { Main.miniPlayerMediaCardPresent() } else rowFor(key)

    // ---- a card landing where the stack is settling it

    /**
     * How far down [native] is still to go, on screen: from where the stack has it this frame
     * to where it will have it once [leaving]'s row and the rows already on their way out are
     * gone. The keyguard's stack is laid out from the bottom up, so every row going away under
     * a card moves that card down by the room it took. A card opening while the one it replaces
     * was still in the stack landed above that one's row and was slid down to the bottom by the
     * stack half a second later (filmed 2026-09-25); it lands at the bottom now. The stack's own
     * target (the view state it is animating each row to) is taken, not where it is mid-animation.
     */
    private fun settleDy(native: View, leaving: Collection<String>): Float { return traced("MC settleDy") {
        val stack = notificationStack() ?: return 0f
        if (native.parent !== stack) return 0f
        val gone = HashSet<View>()
        for (k in leaving) if (k != MUSIC_ISLAND) findRow(k)?.let { (row, top) -> if (row === top) gone += top }
        val kids = ArrayList<View>()
        for (i in 0 until stack.childCount) {
            val c = stack.getChildAt(i)
            if (c.visibility == View.GONE || c.height <= 0) continue
            val row = c.javaClass.name.contains("ExpandableNotificationRow")
            if (!row && c !== native) continue
            kids += c
            // Not the stack island's piled rows while it opens: hidden while they come up out of
            // the pile, they stay. Counted as leaving, the island's card flew 244px low, to where
            // WeChat's row was, and was pulled back up when the pile ended. Going home they go
            // with it: kept, a focus card let out in its place landed a row too high (2026-09-26).
            if (row && c !== native && c in hiddenRows && (c !in pileRows || stackGoingHome())) gone += c
        }
        val top = kids.associateWith { stackTargetY(it) + it.top }
        val nativeTop = top[native] ?: return 0f
        var shift = 0f
        var above = Float.NaN
        val now = android.os.SystemClock.uptimeMillis()
        val recordDiagnostic = now - settleDiagnosticAt >= 100L
        val goneTrace = if (recordDiagnostic) StringBuilder() else null
        // Rows given back early are transient views, not among these: what is left here is only
        // a row the stack has not been told about yet, for the frame or two until it has.
        for (c in kids.sortedBy { top[it] }) {
            val t = top[c] ?: continue
            val bottom = t + stackTargetHeight(c)
            if (c in gone && t > nativeTop && !above.isNaN()) shift += bottom - above
            if (c in gone && goneTrace != null) goneTrace.append(if (t > nativeTop) " v" else " ^").append(t.toInt())
                .append('+').append((bottom - t).toInt()).append("/ty").append(c.translationY.toInt())
            above = bottom
        }
        // The stack's own target, plus the room of the rows it has not been told are going yet.
        val stackTarget = stackTargetY(native)
        // Where a card rests alone at the bottom of the pile, learned while the stack is one.
        if (gone.isEmpty() && shift == 0f) learnBottomLine(kids, top)
        // Never past that bottom: the rows going are counted as if the stack were piled from the
        // bottom up, and in the stack island's list they reach below it - the stopwatch, laid out
        // over the list's three rows on its way up, was sent 244px under its place and pulled back
        // up once they had gone (2026-09-26).
        // In the stack's translations, as stackTarget is: the line is laid-out top plus translation.
        val floor = stackBottomLine.takeIf { shift > 0f && !it.isNaN() }
            ?.let { it - stackTargetHeight(native) - native.top }
        val target = if (floor != null) minOf(stackTarget + shift, floor) else stackTarget + shift
        lastGone = gone.size
        lastStackTarget = stackTarget
        if (recordDiagnostic) {
            settleDiagnosticAt = now
            lastSettle = (if (floor != null && stackTarget + shift > floor) "floor=${floor.toInt()} " else "") +
            "t=${target.toInt()} st=${stackTarget.toInt()}${if (targetRead) "" else "?"} " +
            "sh=${shift.toInt()} gone=${gone.size}$goneTrace kept=${kept.size} " +
            "ty=${native.translationY.toInt()} " +
            "rows=${kids.size} mt=${Main.liveMediaTop().let { if (it.isNaN()) "-" else it.toInt().toString() }}"
        }
        return target - native.translationY
    } }

    /**
     * The bottom of the keyguard stack's pile - where a lone card's bottom rests - in the stack's
     * own translation space; NaN until seen. Read off the rows as they are laid out while the
     * stack is a pile (not the island's list, which runs on below it), nothing leaving.
     */
    private var stackBottomLine = Float.NaN
    private var bottomLineAt = 0L

    private fun learnBottomLine(kids: List<View>, top: Map<View, Float>) {
        val now = android.os.SystemClock.uptimeMillis()
        if (now - bottomLineAt < 500L) return
        bottomLineAt = now
        if (stackState() != "STACK") return
        // Laid-out top plus translation, as settleDy's tops are.
        val bottom = kids.mapNotNull { c -> top[c]?.let { it + stackTargetHeight(c) } }.maxOrNull() ?: return
        stackBottomLine = bottom
    }

    /** The last settleDy's count of rows still on their way out. */
    private var lastGone = 0

    /** The stack's own target for the card, as the last settleDy read it. */
    private var lastStackTarget = 0f

    /** The last settleDy reading, for the landing trace. */
    private var lastSettle = ""
    private var settleDiagnosticAt = 0L
    private var contentDiagnosticAt = 0L

    /**
     * The translation the stack is taking [v] to: its view state's mYTranslation, which the
     * stack's animator runs translationY to (ViewState.startYTranslationAnimation) - else where
     * it is. Asked by the AOSP names first, it read where the row was every frame (2026-09-25).
     */
    private fun stackTargetY(v: View): Float = runCatching {
        val state = Xp.callMethod(v, "getViewState")!!
        (Xp.getObjectField(state, "mYTranslation") as Number).toFloat().also { targetRead = true }
    }.getOrElse {
        targetRead = false
        v.translationY
    }

    /** Whether the last stackTargetY read the stack's own target. */
    private var targetRead = false

    private var contentTopAt = 0L
    private var contentTop = Float.NaN
    /** Whether the last stackContentTop found a row that shows, rather than only hidden ones. */
    internal var contentRows = true
        private set
    /** Whether the only rows that show are the media card's (no notification under it). */
    internal var contentMediaOnly = false
        private set

    /**
     * See the static stackContentTop: every row and card in the stack, at the stack's own target -
     * but not the rows this controller has hidden. A notification gone into an island keeps its
     * row in the stack, invisible, and the stack lays out from the bottom up: with the stopwatch
     * let out under it, the hidden QQ row stood 258px above the stopwatch's card and the clock
     * shrank for a row nobody could see (filmed 2026-09-26). settleDy skips them the same way.
     * Nor any child not drawn at all - the media card behind the pill is the other one.
     * With every row hidden, the content starts at the stack's bottom: nothing there to give way to.
     */
    fun stackContentTop(): Float {
        if (!config.getBoolean(MiniPlayerConfig.ENABLED)) return Float.NaN
        // Asked on every frame of the clock's own animation: read once a frame at most.
        val now = android.os.SystemClock.uptimeMillis()
        if (now - contentTopAt < 6L) return contentTop
        contentTopAt = now
        val stack = notificationStack()
        contentTop = if (stack == null || !stack.isAttachedToWindow) Float.NaN else {
            var top = Float.POSITIVE_INFINITY
            var from: View? = null
            var skipped = 0
            // A row that can be seen, for NotifPresence. The media card counts for the clock's
            // room (it is where the music would open) but is not seen while the pill holds the
            // music: counted as seen, the faces were told there was a notification and the
            // rhombus face stood 74px higher lit than in the doze, dropping on every AOD.
            var shown = false
            var shownOther = false
            val stackY = IntArray(2).also(stack::getLocationOnScreen)[1]
            // Every child weighed, for `op mini`: name:target-on-screen/translation and why skipped.
            val recordDiagnostic = now - contentDiagnosticAt >= 100L
            val seen = if (recordDiagnostic) StringBuilder() else null
            // A card a switch is taking home to its island is the morph's, drawn on its way to the
            // row, not where the stack still has it. The media card going back to the pill for a
            // focus notification was pushed up the stack by the row let out under it, 1700 -> 1425,
            // and the clock shrank for it until it went (probe, 2026-09-26).
            val leaving = exchange?.movers?.values?.filter { it.headedHome }?.map { it.native }.orEmpty() +
                // The same for the music's own morph into the pill: pulled down out of the cover,
                // the exit aimed at the card and then jumped to full size as it went (2026-09-26).
                listOfNotNull(transitionHeader()?.takeIf {
                    morph?.toNative == false && (noteMorphKey == null || noteMorphKey == MUSIC_ISLAND)
                })
            // The row spreading out as the list or folding back: where its islands start from.
            val spreadRest = spreadMoving()?.let {
                player?.takeIf { v -> v.isAttachedToWindow }
                    ?.let { v -> (IntArray(2).also(v::getLocationOnScreen)[1] - stackY).toFloat() }
                    ?: stack.height.toFloat()
            }
            for (i in 0 until stack.childCount) {
                val c = stack.getChildAt(i)
                if (c.visibility == View.GONE || c.height <= 0) continue
                val name = c.javaClass.name
                if (!name.contains("ExpandableNotificationRow") && !name.contains("MediaHeader")) continue
                val t = stackTargetY(c) + c.top
                // One of the spread's cards, hidden or drawn at nothing while its island's morph
                // has it: weighed where the morph is taking it, from its island's place to its own
                // by the spread's progress. Skipped as not drawn, the clock kept its size till the
                // whole list was out and then shrank all at once (the user, 2026-09-30).
                val share = if (spreadRest != null) spreadShare(c) else null
                if (share != null) {
                    val from0 = maxOf(spreadRest!!, t)
                    val at = from0 + (t - from0) * share
                    seen?.let { it.append(' ').append(shortName(c)).append(':').append((stackY + at).toInt()).append('S') }
                    if (at < top) { top = at; from = c }
                    shown = true
                    shownOther = true
                    continue
                }
                val home = leaving.any { isInside(it, c) }
                if (seen != null) {
                    seen.append(' ').append(shortName(c)).append(':').append((stackY + t).toInt())
                        .append('/').append((stackY + c.top + c.translationY).toInt())
                    if (c in hiddenRows) seen.append('H')
                    if (c.visibility != View.VISIBLE) seen.append('I')
                    if (c.alpha <= 0.01f) seen.append('A')
                    if (pinned?.get() === c) seen.append('P')
                    if (home) seen.append('L')
                }
                // Hidden only while its morph is being made - a tap has sent it out, the row is
                // there, the morph takes it a frame or two later: it is on its way, and the clock
                // gives way to where it is going. Skipped, the clock grew for the frame or two
                // and shrank back on every tap of a run of them (2026-09-26).
                val coming = c in hiddenRows && rowComingOut(c)
                if (coming) seen?.append('C')
                // The media card the pill stands in for is kept INVISIBLE, still laid out (see
                // the setVisibility hook in install): the clock gave way to it too (2026-09-26).
                // Folded into the stack's "N个通知" state, a row is laid out and drawn at nothing
                // (its numStateAlpha): not there for the clock either. Only while the stack says it
                // is folded - opening, the rows fade in from nothing and count from the first frame.
                val folded = NumState.inNumber == true && foldedAway(c)
                if (folded) seen?.append('F')
                if (home || c in hiddenRows && !coming || c.visibility != View.VISIBLE ||
                    c.alpha <= 0.01f && !coming || folded) { skipped++; continue }
                if (!(name.contains("MediaHeader") && pillShowsMusic && morph == null)) shown = true
                if (!name.contains("MediaHeader")) shownOther = true
                if (t < top) { top = t; from = c }
            }
            if (seen != null) {
                contentDiagnosticAt = now
                contentTopFrom = (from?.let(::shortName) ?: "-") + " skip=$skipped" +
                (if (exchange != null) " X" else "") + (if (morph != null) " M" else "") + " [" + seen.toString().trim() + "]"
            }
            contentRows = shown
            contentMediaOnly = shown && !shownOther
            when {
                from != null -> stackY + top
                skipped > 0 -> (stackY + stack.height).toFloat()
                else -> Float.NaN
            }
        }
        return contentTop
    }

    /** The spread on its way out or back in (not waiting, not open); null otherwise. */
    private fun spreadMoving(): Spread? =
        spread?.takeIf { it.phase == SPREAD_OPENING || it.phase == SPREAD_CLOSING }

    /**
     * [c], a stack child, is one of the moving spread's cards: its progress, 0 at the islands'
     * end. Not a card out from before while the list opens - that one is where it is.
     */
    private fun spreadShare(c: View): Float? {
        val s = spreadMoving() ?: return null
        // The capsule's own spread: its rows come out of the capsule by the spread's progress. At
        // a light let-go they stood at their LIST places for ~100ms before the pile's, and the
        // clock leapt up for a list nobody saw, then came back down (the user, 2026-11-19).
        if (s.items.isEmpty() && s.footerBottom != null)
            return if (c.javaClass.name.endsWith("ExpandableNotificationRow")) s.progress else null
        val item = s.items.firstOrNull { item ->
            item.native?.let { isInside(it, c) } == true && !(item.wasOut && s.phase != SPREAD_CLOSING)
        } ?: return null
        return if (item.native == null) null else s.progress
    }

    /** A stack row the stack's fold has faded to nothing (its injector's numStateAlpha). */
    private fun foldedAway(c: View): Boolean = runCatching {
        (Xp.getObjectField(Xp.callMethod(c, "getInjector"), "numStateAlpha") as Float) <= 0.01f
    }.getOrDefault(false)

    /**
     * [c], a stack child this controller keeps out of sight, is on its way out as a card: the
     * row a tap or a pull is waiting to morph into, the card a switch is waiting to send up, or
     * one of the stack island's other rows while the island opens.
     */
    private fun rowComingOut(c: View): Boolean {
        fun top(key: String?): View? = when (key) {
            null -> null
            MUSIC_ISLAND -> transitionHeader()
            else -> findRow(key)?.second
        }
        if (rowWaitKey != null && top(rowWaitKey) === c) return true
        val pending = exchange?.pending
        if (pending != null && top(pending) === c) return true
        return c in pileRows && !stackGoingHome()
    }

    /** See stackContentSource. */
    var contentTopFrom = "-"
        private set

    private fun shortName(v: View): String =
        rowKey(v)?.substringAfter('|')?.substringBefore('|')?.substringAfterLast('.') ?: v.javaClass.simpleName

    private fun stackTargetHeight(v: View): Float = runCatching {
        (Xp.getObjectField(Xp.callMethod(v, "getViewState")!!, "height") as Number).toFloat()
    }.getOrElse {
        runCatching { (Xp.callMethod(v, "getActualHeight") as Number).toFloat() }.getOrDefault(v.height.toFloat())
    }.takeIf { it > 0f } ?: v.height.toFloat()

    /**
     * A card that has landed where the stack is settling it stays there, drawn, while the stack
     * catches up: the rows under it go and it moves down to the same place underneath.
     */
    private var pinned: WeakReference<View>? = null
    private var pinnedLeaving: Collection<String> = emptyList()
    private var pinnedSince = 0L

    /**
     * [from]: the stack translation the morph let go of it at, when that was not where the stack
     * is settling it - a card come back down out of a turned-round exchange lands where it left.
     */
    private fun pinCard(native: View, leaving: Collection<String>, from: Float? = null) {
        unpinCard()
        pinned = WeakReference(native)
        pinnedLeaving = leaving
        pinnedSince = android.os.SystemClock.uptimeMillis()
        // Where the morph let go of it, in the stack's translation.
        val settle = native.translationY + settleDy(native, leaving)
        pinY.value = from ?: settle
        pinY.target = pinY.value
        pinY.velocity = 0f
        pinWant = pinY.value
        pinLast = 0L
        pinPrevTarget = lastStackTarget
        pinSteady = 0
        observePin(native)
        // Placed now, in the frame the morph lets go of it; the callback carries on from there.
        pinFrame.doFrame(0L)
    }

    /**
     * The list scrolled from the landed card: the pin lets go, or the card stays where it landed
     * while the rest of the list moves. Not a card frozen for a morph about to take it.
     */
    fun releaseNativeScrollPin() {
        if (pinned?.get() == null || pinnedAt != null) return
        MiniPlayerRuntime.noteTouch("pin let go for a list scroll")
        unpinCard()
    }

    /**
     * The stack island opened out as the lock screen's list, and the list scrolling: the rows'
     * places are the list's from here. A morph still bringing the rows out ends where it was
     * going, the pile comes apart into the list and the pin lets go - kept, each of them held
     * its rows against the scroll.
     */
    fun onNativeListScroll(stack: View) {
        if (stack !== notificationStack() || !LockIslands.isReleased(STACK_ISLAND)) return
        val opening = morph?.takeIf { noteMorphKey == STACK_ISLAND && it.toNative }
        val moving = exchange?.movers?.get(STACK_ISLAND)?.morph?.takeIf { it.toNative }
        val held = pinned?.get() != null && pinnedAt == null
        if (opening == null && moving == null && piles.isEmpty() && !held) return
        MiniPlayerRuntime.noteTouch("list scroll takes the rows: open=${opening != null} " +
            "move=${moving != null} pile=${piles.size} pin=$held")
        opening?.cancel()
        moving?.cancel()
        if (piles.isNotEmpty()) finishPile(true)
        // Read again: a flight ended here pins its card where it lands (the flight's onSettled).
        if (pinned?.get() != null && pinnedAt == null) unpinCard()
    }

    /** [keep]: the card stays drawn where the pin had it, for a morph taking it this frame. */
    private fun unpinCard(keep: Boolean = false) {
        val v = pinned?.get()
        pinned = null
        Choreographer.getInstance().removeFrameCallback(pinFrame)
        pinObserved?.get()?.viewTreeObserver?.takeIf { it.isAlive }?.removeOnPreDrawListener(pinPreDraw)
        pinObserved = null
        if (!keep) v?.setAnimationMatrix(null)
        pinnedDy = 0f
        pinnedAt = null
    }

    /**
     * Holds [v] drawn at the stack translation [at], whatever the stack does with it meanwhile:
     * a card about to come down, for the frames before its morph takes it.
     */
    private fun freezeCard(v: View, at: Float) {
        unpinCard(keep = true)
        pinned = WeakReference(v)
        pinnedLeaving = emptyList()
        pinnedAt = at
        pinnedSince = android.os.SystemClock.uptimeMillis()
        observePin(v)
        pinFrame.doFrame(0L)
    }

    /**
     * The pin is written again right before the frame is drawn, against the translation the
     * stack has given the row by then. Written from a frame callback alone, it was against the
     * last frame's: the stack's animator moves the row later in the same frame, and while it
     * slid the row 20px a frame toward the card, the card was drawn off by that much and came
     * back - the shake after every switch (2026-09-25), with the held place itself never moving.
     */
    private val pinPreDraw = android.view.ViewTreeObserver.OnPreDrawListener { android.os.Trace.beginSection("MC pinPreDraw"); try {
        val v = pinned?.get()
        if (v != null) {
            val dy = (pinnedAt ?: pinY.value) - v.translationY
            if (kotlin.math.abs(dy - pinnedDy) > 0.01f) {
                pinnedDy = dy
                pinMatrix.setTranslate(0f, dy)
                v.setAnimationMatrix(pinMatrix)
            }
        }
        true
    } finally { android.os.Trace.endSection() } }

    private var pinObserved: WeakReference<View>? = null

    private fun observePin(v: View) {
        pinObserved?.get()?.viewTreeObserver?.takeIf { it.isAlive }?.removeOnPreDrawListener(pinPreDraw)
        v.viewTreeObserver.addOnPreDrawListener(pinPreDraw)
        pinObserved = WeakReference(v)
    }

    /**
     * [card] - the media card or a view in it - is held below where the stack has it now: by the
     * pin, or as the card an exchange is taking the music up into. The cover lays its artwork
     * out above the card's top, read on screen, which is the stack's place for it: with the row
     * coming down still in the stack under it, a row higher. Into the cover out of an exchange,
     * the artwork flew to a size for that higher card and grew as the stack caught up (filmed
     * 2026-09-25). Null when it is neither.
     */
    fun cardHeldDy(card: View): Float? {
        spread?.takeUnless { it.phase == SPREAD_OPEN }?.let { s -> s.media?.takeIf { viewWithin(it.native, card) }?.let {
            // Native translation can change before the cover's pre-draw reads this offset.
            poseSpreadMedia(s)
            return it.dy
        } }
        pinned?.get()?.takeIf { viewWithin(it, card) }?.let { v ->
            return if (pinnedAt != null) pinnedAt!! - v.translationY else pinY.value - v.translationY
        }
        // The music going up into the cover lands where the stack is settling its card. Coming down
        // out of it - or, turned round, going back up into it - it leaves from and lands at where
        // it was held; the row going up pushes it up in the stack meanwhile, 180px, and the cover
        // was laid out small for that.
        val m = exchange?.movers?.get(MUSIC_ISLAND)?.takeIf { it.morph != null && viewWithin(it.native, card) }
            ?: return null
        return (if (m.fromCard) m.cardAt else m.settleAt) - m.native.translationY
    }

    private fun viewWithin(ancestor: View, v: View): Boolean {
        var p: View? = v
        while (p != null) {
            if (p === ancestor) return true
            p = p.parent as? View
        }
        return false
    }

    /** A frozen card's stack translation (freezeCard); null for one landing (pinCard). */
    private var pinnedAt: Float? = null

    /** The pin's offset this frame, for a morph taking the card from where it is drawn. */
    private var pinnedDy = 0f

    private val pinMatrix = Matrix()

    /**
     * A landed card, held: it goes on its own spring toward where it is to be - the estimate
     * (rows still leaving) until the stack has taken them away and laid the rest out again, then
     * the stack's own target. The estimate can be a few pixels off the stack's final layout; held
     * at it until the hold ran out, the card then jumped those pixels (2026-09-25).
     */
    private val pinY = Jelly(PIN_RESPONSE, HIDDEN_DAMPING)
    private var pinWant = 0f
    private var pinLast = 0L

    /**
     * Where the landed card is to be drawn. It landed where the stack settles it (measured the
     * same, 2024 both, 2026-09-25), so it stays there: the frames while the rows leave are not
     * read for it - the stack's children, their targets and the rows going out are not all
     * updated in one frame, and followed frame by frame the card dipped 12px and came back. Only
     * a target the stack has held for a few frames with nothing leaving is taken, and only if it
     * is somewhere else (the stack itself changed meanwhile).
     */
    private fun landingDy(v: View, now: Long): Float {
        settleDy(v, pinnedLeaving)
        val st = lastStackTarget
        if (lastGone == 0 && kotlin.math.abs(st - pinPrevTarget) < 0.5f) pinSteady++ else pinSteady = 0
        pinPrevTarget = st
        if (pinSteady >= PIN_STEADY_FRAMES) pinWant = st
        val dt = if (pinLast == 0L) 1f / 120f else ((now - pinLast) / 1000f).coerceIn(0f, 0.05f)
        pinLast = now
        pinY.target = pinWant
        pinY.step(dt)
        return pinY.value - v.translationY
    }

    private var pinPrevTarget = 0f
    private var pinSteady = 0

    private val pinFrame = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) { android.os.Trace.beginSection("MC pinFrame"); try {
            val v = pinned?.get() ?: return
            val at = pinnedAt
            val now = android.os.SystemClock.uptimeMillis()
            val dy = if (at != null) at - v.translationY else landingDy(v, now)
            val waited = now - pinnedSince
            val settled = at == null && kotlin.math.abs(dy) < 0.5f && pinY.atRest() &&
                kotlin.math.abs(pinWant - v.translationY) < 0.5f && pinSteady >= PIN_STEADY_FRAMES
            if (!v.isAttachedToWindow || waited > PIN_MS || settled && waited > PIN_SETTLE_MS) {
                trace("pin off ${if (settled) "settled" else if (waited > PIN_MS) "timeout" else "detached"} " +
                    "dy=${"%.1f".format(dy)} $lastSettle")
                unpinCard()
                return
            }
            pinnedDy = dy
            pinMatrix.setTranslate(0f, dy)
            v.setAnimationMatrix(pinMatrix)
            Choreographer.getInstance().postFrameCallback(this)
        } finally { android.os.Trace.endSection() } }
    }

    /**
     * [key] goes out as its card: the music is chosen as the media card, a notification is
     * given back to the stack. The card is kept out of sight until a morph takes it.
     */
    private fun letOut(key: String) { android.os.Trace.beginSection("MC letOut"); try {
        if (key != MUSIC_ISLAND) {
            LockIslands.release(key)
            return
        }
        val token = controller?.sessionToken ?: return
        MiniPlayerRuntime.chooseNative(token)
        updateVisibility()
        transitionHeader()?.let(::hideRow)
    } finally { android.os.Trace.endSection() } }

    /**
     * A row given back to its island before its morph home has landed, and where it was drawn
     * then. The stack lays out the rest without it at once - the card coming out lands where the
     * stack really puts it, nothing estimated - while the row, a transient view now, is drawn on
     * for the morph and held where it was (2026-09-26, the user's plan B).
     */
    private class Kept(val row: View, val ty: Float, val alpha: Float, val since: Long)

    private val kept = HashMap<String, Kept>()

    /** [key] - a notification, or the stack island with all of its rows - back into the row now. */
    private fun takeInEarly(key: String) {
        if (key == MUSIC_ISLAND || !LockIslands.isReleased(key)) return
        val now = android.os.SystemClock.uptimeMillis()
        val rows = StringBuilder()
        for (member in LockIslands.membersOf(key)) {
            val row = findRow(member)?.second ?: continue
            val held = pinned?.get() === row
            kept[member] = kept.values.firstOrNull { it.row === row }
                ?: Kept(row, row.translationY + if (held) pinnedDy else 0f, row.alpha, now)
            MiniPlayerRuntime.holdTransient(row)
            rows.append(' ').append(shortName(row)).append('@').append(row.translationY.toInt())
        }
        trace("early in ${shortKey(key)}$rows")
        takeIn(key)
    }

    /** [key]'s kept rows are the stack's again: landed home, or let out once more. */
    private fun letGo(key: String) {
        val keys = (LockIslands.membersOf(key) + key).filter { it in kept }
        if (keys.isEmpty()) return
        val rows = keys.mapNotNull { kept.remove(it)?.row }.distinct()
        for (row in rows) if (kept.values.none { it.row === row }) MiniPlayerRuntime.releaseTransient(row)
        trace("let go ${shortKey(key)} rows=${rows.size}")
    }

    /**
     * [key] was given back early and is turning round: out again. Its rows stay held until the
     * stack has them back as rows - it moves a transient view back itself when it re-adds it. Let
     * go at once, a removal the stack had asked for meanwhile ran then and there: the row left the
     * window under the morph turning it round, and the stack island's other rows jumped out
     * whole where they were (2026-09-26).
     */
    private fun letOutAgain(key: String) {
        val keys = (LockIslands.membersOf(key) + key).filter { it in kept }
        if (keys.isEmpty()) return
        val now = android.os.SystemClock.uptimeMillis()
        for (row in keys.mapNotNull { kept.remove(it)?.row }.distinct()) {
            if (kept.values.none { it.row === row }) reAdding[row] = now
        }
        letOut(key)
        trace("out again ${shortKey(key)} rows=${reAdding.size}")
    }

    /** Rows let out again, held until the stack has them back (holdKept). */
    private val reAdding = HashMap<View, Long>()

    /**
     * An island turned round on its way home again is told to the stack only once it has kept
     * to that way for TURN_SETTLE_MS; turned back out meanwhile, nothing is told at all. Every release and recapture rebuilds the stack's whole list (ShadeListBuilder, 5-10ms,
     * and two or three smaller passes after it), and taken at once on every turn, a run of taps
     * mid-switch rebuilt it every 150-300ms: the frames dropped with each (traced 2026-09-26).
     * The first move - a tap, a card let go - still goes at once; landing, the island's last
     * way is told at once too (flushTurn).
     */
    private val turnWanted = HashMap<String, Boolean>()

    private val turnApply = Runnable {
        val due = HashMap(turnWanted)
        turnWanted.clear()
        for ((key, out) in due) tellTurn(key, out)
    }

    private fun turnTo(key: String, out: Boolean) {
        // Out again at once: the stack puts its row back with an animation of its own, and told
        // 200ms late, that played mid-way through the card's way up - the stopwatch flashed on
        // a second tap (2026-09-26). At once, the card is still the pill then. Home again is
        // what waits: the row is held where it is drawn meanwhile (holdKept), and a turn out
        // before the wait is up finds it still out, with nothing to tell.
        if (out) {
            turnWanted.remove(key)
            tellTurn(key, true)
            return
        }
        turnWanted[key] = out
        handler.removeCallbacks(turnApply)
        handler.postDelayed(turnApply, TURN_SETTLE_MS)
        trace("turn ${shortKey(key)} ${if (out) "out" else "home"} held")
    }

    /** [key]'s turn not told yet, told now: it has landed, or is being taken over. */
    private fun flushTurn(key: String) {
        val out = turnWanted.remove(key) ?: return
        tellTurn(key, out)
    }

    private fun tellTurn(key: String, out: Boolean) {
        // Back the way it was before the turns: nothing to tell the stack. But a page behind it
        // may have been taken over meanwhile - the map's island going home, the countdown's out,
        // the map's turned out again before its home was told: its row never went back, and the
        // countdown's home, told later, closed the only page open, down to the plain wallpaper
        // (2026-09-30). Released again, it takes its page back; nothing else happens to a key
        // that is released already.
        if (key != MUSIC_ISLAND && out == LockIslands.isReleased(key)) {
            if (out) LockIslands.release(key)
            return
        }
        if (out) {
            letOutAgain(key)
            if (key != MUSIC_ISLAND && !LockIslands.isReleased(key)) letOut(key)
        } else takeInEarly(key)
    }

    /**
     * The kept rows, each frame before it is drawn: where they were when given back, as they
     * were. The stack animates a removed row away on its own; the morph has it now.
     */
    private fun holdKept() {
        val now = android.os.SystemClock.uptimeMillis()
        if (reAdding.isNotEmpty()) {
            val it = reAdding.entries.iterator()
            while (it.hasNext()) {
                val (row, since) = it.next()
                val back = (row.parent as? ViewGroup)?.indexOfChild(row)?.let { i -> i >= 0 } == true
                if (back) MiniPlayerRuntime.forgetTransient(row)
                else if (now - since > REEADD_MAX_MS) MiniPlayerRuntime.releaseTransient(row)
                else continue
                trace("re-added ${shortName(row)} back=$back")
                it.remove()
            }
        }
        if (kept.isEmpty()) return
        val stale = kept.filter { (_, k) -> !k.row.isAttachedToWindow || now - k.since > KEPT_MAX_MS || !Main.keyguardLocked() }
        for (key in stale.keys) {
            trace("kept ${shortKey(key)} dropped: attached=${stale[key]?.row?.isAttachedToWindow}")
            letGo(key)
        }
        for (k in kept.values.distinctBy { System.identityHashCode(it.row) }) {
            if (k.row.translationY != k.ty) k.row.translationY = k.ty
            if (k.row.alpha != k.alpha) k.row.alpha = k.alpha
        }
    }

    /** ...and comes back into the row. */
    private fun takeIn(key: String) { android.os.Trace.beginSection("MC takeIn"); try {
        if (key == MUSIC_ISLAND) controller?.sessionToken?.let(MiniPlayerRuntime::chooseMini)
        else LockIslands.recapture(key)
    } finally { android.os.Trace.endSection() } }

    /** A notification taken back in keeps its place until the stack has given it back. */
    private fun markReturning(key: String) {
        returning[key] = android.os.SystemClock.uptimeMillis()
        // Asked again once the wait is up, in case the stack never gives it back.
        handler.postDelayed({ if (key in returning) refresh() }, RETURN_WAIT_MS + 50L)
    }

    /**
     * The super island's expanded state switching, as its plugin runs it (read 2026-09-25): a tap
     * on an island in the row sends it out as its card and brings the one out now back in, and
     * the row reseats around the two (reseat). Every island on its way between its place in the
     * row and its card is a [Mover]: a stand-in view on a MiniCardMorph of its own, on its own
     * spring.
     *
     * The super island takes a tap at any moment - DynamicIslandContentView.canClick does not wait
     * for its animations - gives it to whoever holds the place tapped (performClick, by the
     * place's rest frame), reseats the row at once, and every island turns toward its new end from
     * where it is and as fast as it is going (IslandTransitionExecutor: folme.to from the current
     * values, no start state). So does this: a mover turns round (MiniCardMorph.aim keeps the
     * spring's speed) and its row end springs to its new place; an island at rest in the row moves
     * with a switch of the pill and the small island (startSwap). The pill and the small island
     * are always the seats' islands, out of sight while the island they hold is still on its way
     * to them, and take over from it on its last stretch, as from a flight.
     *
     * The first version was one pair, the one going up leading and the one coming down following
     * it the other way; a tap on the place turned the two round, a tap anywhere else finished the
     * pair where it was headed at once and started the next - a jump on every such tap.
     */
    private class Mover(val key: String, val view: MiniPlayerView, val native: View) {
        var morph: MiniCardMorph? = null
        /** Its place in the row, from the seats: where it lands once it is headed home. */
        var place = LAND_PILL
        /** The row end on screen: springs from where it was to a new place, on CHANGE_EASE. */
        var endFrom: CoverMorphMotion.Box? = null
        var endTo: CoverMorphMotion.Box? = null
        val endT = Jelly(SWAP_RESPONSE, SWAP_DAMPING).apply { value = 1f; target = 1f }
        /** 0 a pill, 1 the small island's circle: the row end's shape, on the same spring. */
        val round = Jelly(SWAP_RESPONSE, SWAP_DAMPING)
        var endLast = 0L
        /** Came down out of its card: the card is held where it left from and, turned round, lands there. */
        var fromCard = false
        var cardAt = 0f
        /** The stack translation its card is landing at going up, as its morph last read it. */
        var settleAt = 0f
        /** Its card's end is the cover, not the media card chosen. */
        var cover = false
        /** The place's island has taken over from it on its last stretch home. */
        var landed = false
        /** The place it left the row from, for a pull down to bring it back there. */
        var origin = LAND_HIDDEN
        /** What its last trace line was about (moverFrame). */
        var traced = ""
        /** The stack translation it is held at on its way home; null to take it where it is drawn. */
        var homeAt: Float? = null
        /** The offset its card's end had last frame, so a turn starts from where it is drawn. */
        var lastDy = 0f
        val headedHome: Boolean get() = morph?.toNative == false
    }

    private class Switch {
        val movers = LinkedHashMap<String, Mover>()
        /** The island out as its card, or on its way there: the last one tapped. */
        var expanded: String? = null
        /** The row as the last tap reseated it. */
        var seats: Seats? = null
        /** A tapped island whose card is being laid out; nothing moves for it till it is. */
        var pending: String? = null
        var pendingPill = false
        var pendingCover = false
        var waitSince = 0L
        fun has(key: String) = key == expanded || key in movers || key == pending
        fun keys(): List<String> = listOfNotNull(expanded) + movers.keys + listOfNotNull(pending)
        fun homeKeys(): List<String> = movers.values.filter { it.headedHome }.map { it.key }
    }

    private var exchange: Switch? = null

    /** The island a place holds is still on its way to it: the place is out of sight till it lands. */
    private fun switchHolds(key: String?): Boolean {
        val m = exchange?.movers?.get(key ?: return false) ?: return false
        return m.headedHome && !m.landed
    }

    private fun exchangeHoldsPill(): Boolean = exchange?.let { switchHolds(it.seats?.big) } == true

    private fun exchangeHoldsSmall(): Boolean = exchange?.let { switchHolds(it.seats?.small) } == true

    fun exchangeRunning(): Boolean = exchange != null

    /** [up] - the pill's island or the small one - goes out in place of the one out now. */
    private fun startExchange(up: String, toCover: Boolean = false): Boolean { android.os.Trace.beginSection("MC startExchange"); try {
        val down = expandedKey()
        val busy = exchange != null || morph != null || noteMorphKey != null || flight != null || group != null
        if (down == null || down == up || busy) {
            MiniPlayerRuntime.noteTouch("exchange refused: out=${down?.takeLast(6)} busy=$busy")
            return false
        }
        val pill = player?.takeIf { it.visibility == View.VISIBLE } ?: return false
        val inPill = selectedIsland == up
        if (!inPill && smallKey != up) return false
        endSwap()
        endRow()
        resetIslandDrag()
        clearSmallNudge()
        pill.clearNudge()
        val x = Switch()
        x.expanded = down
        x.seats = Seats(selectedIsland, smallKey)
        exchange = x
        requestUp(x, up, inPill, toCover && up == MUSIC_ISLAND)
        return true
    } finally { android.os.Trace.endSection() } }

    /**
     * [key] - in the big place if [fromPill], else the small one - asked out as its card. On its
     * way home still, its card is out yet and it turns round now. Else its card is let out, and
     * the row reseats and everything moves once that card is laid out (switchWait): meanwhile the
     * island stays drawn where it is and the rest goes on as it was.
     */
    private fun requestUp(x: Switch, key: String, fromPill: Boolean, cover: Boolean) {
        if (x.movers[key]?.morph != null) {
            if (!applyUp(x, key, fromPill, cover)) MiniPlayerRuntime.noteTouch("switch $key: no morph")
            return
        }
        // The one out resting in its card is held where it is drawn while the stack makes room
        // for the one coming out: the card the last switch pinned where the stack is settling
        // it, let go, jumped back up to wherever the stack had got to (2026-09-25).
        x.expanded?.takeIf { it !in x.movers }?.let { out ->
            nativeFor(out)?.let { native ->
                freezeCard(native, native.translationY + if (pinned?.get() === native) pinnedDy else 0f)
            }
            // Back into the row now, not once it has landed: the stack lays out the card coming
            // out without it, and that card's place is the stack's own.
            takeInEarly(out)
        }
        x.pending = key
        x.pendingPill = fromPill
        x.pendingCover = cover
        x.waitSince = android.os.SystemClock.uptimeMillis()
        if (cover) {
            // Into the cover the card is shown by the scene, not chosen: out from under the
            // pill's suppression for the morph, and out of sight until the morph takes it.
            updateNativeSuppression(false)
            transitionHeader()?.let(::hideRow)
        } else {
            letOut(key)
            if (key == STACK_ISLAND) showStackAsList("switch")
        }
        refresh()
        trace("switch ask ${key.takeLast(6)} pill=$fromPill out=${x.expanded?.takeLast(6)} " + smallState())
        MiniPlayerRuntime.noteTouch("switch ask ${key.takeLast(6)} pill=$fromPill out=${x.expanded?.takeLast(6)}")
        Choreographer.getInstance().removeFrameCallback(switchWait)
        Choreographer.getInstance().postFrameCallback(switchWait)
    }

    /** Frame by frame until the card asked for is laid out: it has only just been let out. */
    private val switchWait = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) { android.os.Trace.beginSection("MC exchangeWait"); try {
            val x = exchange ?: return
            val key = x.pending ?: return
            val native = traced("MC x.findUp") { nativeFor(key) }
            native?.let(::hideRow)
            if (key == STACK_ISLAND) pileStack(0f, null)
            val out = x.expanded
            // A row given back early is a transient view: detached and re-attached as one, it has
            // lost its laid-out flag and is never laid out again, and the switch waited for it
            // until it gave up - the stack island's rows gone, nothing opened (2026-09-26).
            val outReady = out == null || out in x.movers || nativeFor(out)?.let {
                it.isAttachedToWindow && (it.isLaidOut || kept.values.any { k -> k.row === it }) && it.width > 0
            } == true
            if (native != null && traced("MC x.ready") { rowReady(native) } && outReady) {
                x.pending = null
                if (!traced("MC x.begin") { applyUp(x, key, x.pendingPill, x.pendingCover) }) abandonUp(x, key, "no morph")
                return
            }
            if (android.os.SystemClock.uptimeMillis() - x.waitSince > ROW_WAIT_MS) {
                abandonUp(x, key, when {
                    native == null -> "no card"
                    !outReady -> "card out not ready: " + (out.let(::nativeFor)?.let { "attached=${it.isAttachedToWindow} " +
                        "laid=${it.isLaidOut} w=${it.width} kept=${kept.values.any { k -> k.row === it }}" } ?: "none")
                    else -> "card not on screen: " + offScreenWhy(native)
                })
                return
            }
            Choreographer.getInstance().postFrameCallback(this)
        } finally { android.os.Trace.endSection() } }
    }

    private fun placeOf(key: String, seats: Seats): Int = when (key) {
        seats.big -> LAND_PILL
        seats.small -> LAND_SMALL
        else -> LAND_HIDDEN
    }

    /** A place's rest frame on screen now; hiding is the super island's cutout, mid-row. */
    private fun placeBoxNow(place: Int): CoverMorphMotion.Box? = when (place) {
        LAND_PILL -> player?.restBoxOnScreen()
        LAND_SMALL -> smallBoxOnScreen()
        else -> player?.restBoxOnScreen()?.let(::cutoutBox)
    }

    /** [m]'s row end this frame, its end and shape springs stepped by the real gap. */
    private fun moverEnd(m: Mover): CoverMorphMotion.Box? {
        val now = System.nanoTime()
        if (m.endLast != 0L) {
            val dt = ((now - m.endLast) / 1e9f).coerceIn(0f, 0.05f)
            m.endT.step(dt)
            m.round.step(dt)
        }
        m.endLast = now
        val to = m.endTo ?: return m.endFrom
        val from = m.endFrom ?: return to
        return lerpBox(from, to, m.endT.value)
    }

    /**
     * [m]'s row end heads for [place]: from where it is drawn now, on CHANGE_EASE, unless
     * [snap] (a mover just made there). The shape follows on the same spring.
     */
    private fun aimEnd(m: Mover, place: Int, snap: Boolean = false, at: CoverMorphMotion.Box? = null) {
        val current = if (snap) null else moverEnd(m)
        m.place = place
        m.endTo = at ?: placeBoxNow(place)
        m.endFrom = current
        m.endT.value = if (current == null) 1f else 0f
        m.endT.velocity = 0f
        m.endT.target = 1f
        val round = if (place == LAND_SMALL || place == LAND_HIDDEN) 1f else 0f
        if (snap) {
            m.round.value = round
            m.round.velocity = 0f
        }
        m.round.target = round
    }

    /**
     * The card's end of [m]'s morph, by the way it is headed now. Up: where the stack puts the
     * card, read live - the ones going home are out of its layout already (takeInEarly). Home:
     * held where it was drawn when it turned. Fixed by the way it was made, a card sent home and
     * turned back up flew to where it had left from, and was pulled up from there to the stack's
     * place for it once it landed (2026-09-26).
     */
    private fun moverDy(x: Switch, m: Mover): Float {
        val native = m.native
        // Asked while its morph is being made, it goes the way it was made.
        val dy = if (m.morph?.toNative ?: !m.fromCard) {
            m.homeAt = null
            settleDy(native, x.homeKeys()).also { m.settleAt = native.translationY + it }
        } else {
            val at = m.homeAt ?: (native.translationY + m.lastDy).also { m.homeAt = it }
            at - native.translationY
        }
        m.lastDy = dy
        return dy
    }

    /** [m] is not landing in its place after all: the place's island has its own frame back. */
    private fun unland(m: Mover) {
        if (!m.landed) return
        m.landed = false
        if (m.place == LAND_PILL) endPillLanding()
        else if (landingBox != null) {
            landingBox = null
            smallIsland?.iconAtStart = false
            restoreSmallIslandShape()
        }
        m.view.alpha = 1f
    }

    private fun moverListener(m: Mover) = object : MiniCardMorph.Listener {
        override fun canSettle(morph: MiniCardMorph, toNative: Boolean) = true
        override fun artBridged() = m.key == MUSIC_ISLAND && artBridged
        override fun onFrame(morph: MiniCardMorph, progress: Float) {
            if (m.key == STACK_ISLAND) pileStack(progress, morph.miniEndBox())
            moverFrame(m)
        }
        override fun onSettled(morph: MiniCardMorph, toNative: Boolean, completed: Boolean) {
            if (m.key == STACK_ISLAND) endPile(toNative)
            moverSettled(m, toNative, completed)
        }
    }

    /**
     * [key] the one asked out now, the one out till now coming back in: the row reseated, and
     * every island on its way to its new end.
     */
    private fun applyUp(x: Switch, key: String, fromPill: Boolean, cover: Boolean): Boolean {
        // Nothing out: the one that was is on its way home already (adoptNote).
        val out = x.expanded
        val oldBig = selectedIsland
        val oldSmall = smallKey
        // The pill as drawn now: an island still growing into it is taken from where it has got to.
        val pillDrawn = swap?.takeIf { !it.holdPill }?.let { lerpBox(it.pillFrom, it.pillTo, it.spring.value) }
        // The small island asked for, still shrinking into its place as a stand-in of itself (a
        // collapse onto the pill sends the pill's island there so): it goes up from the stand-in,
        // which goes - left, it drew the island a second time under its own way up.
        val ghostDrawn = swap?.takeIf { !fromPill && it.smallMode == SMALL_FROM_GHOST && it.ghostKey == key &&
            it.ghostFrom != null }?.let(::ghostSmallBox)
        if (ghostDrawn != null) endSwap()
        val seats = reseat(key, out, fromPill)
        // The one asked for: turned round on its way home, or up out of its place.
        val up = x.movers[key]
        if (up != null) {
            unland(up)
            turnTo(key, true)
            up.morph?.aim(true)
            if (up.cover) Main.miniPlayerTurnScene(true)
        } else {
            val native = nativeFor(key) ?: return false
            val view = prepareSmallView(key, pooled = true) ?: return false
            val m = Mover(key, view, native)
            m.origin = if (fromPill) LAND_PILL else LAND_SMALL
            m.cover = cover
            aimEnd(m, m.origin, snap = true, at = if (fromPill) pillDrawn ?: player?.restBoxOnScreen() else ghostDrawn)
            // Out of sight while it waited; the morph saves the card's own alpha.
            showRow(native)
            m.settleAt = native.translationY
            val morph = traced("MC x.upMorph") {
                MiniCardMorph(view, native, true, moverListener(m), landingFor(key, native),
                    { moverEnd(m) }, !fromPill, nativeDy = { moverDy(x, m) }, roundness = { m.round.value },
                    style = pillMorphStyle())
            }
            m.morph = morph
            x.movers[key] = m
            if (!traced("MC x.upStart") { morph.start() }) {
                x.movers.remove(key)
                recycleSmallView(view)
                return false
            }
        }
        if (out != null && !sendDown(x, key, out, seats)) return true
        // Everyone else on the way home: to its new place, from where it is.
        for (m in x.movers.values) {
            if (m.key == key || m.key == out || !m.headedHome) continue
            val place = placeOf(m.key, seats)
            if (place != m.place) {
                unland(m)
                aimEnd(m, place)
            }
        }
        x.expanded = key
        x.seats = seats
        seats.big?.let { selectedIsland = it }
        snapSmallOnce = true
        refresh()
        if (key == STACK_ISLAND) showStackAsList("switched out")
        traced("MC x.seat") { seatAtRest(x, oldBig, oldSmall, pillDrawn) }
        // What comes down into the pill comes down as the pill will be.
        for (m in x.movers.values) if (m.headedHome && m.place == LAND_PILL) fitToPill(m.view, seats.small != null)
        traced("MC x.after") {
            orderMovers(x)
            // The music is drawn by its view from here, not by the place it left.
            applyArtBridge()
            // A place whose island is on its way to it goes out of sight under it this frame.
            updateVisibility()
            followShortcuts()
        }
        val plan = "seats=${seats.big?.takeLast(6)}/${seats.small?.takeLast(6)} " +
            x.movers.values.joinToString(" ") { moverState(it) }
        trace("switch up=${key.takeLast(6)} down=${out?.takeLast(6)} pill=$fromPill $plan " + smallState())
        MiniPlayerRuntime.noteTouch("switch up=${key.takeLast(6)} down=${out?.takeLast(6)} pill=$fromPill $plan")
        return true
    }

    /**
     * [out], the one out till now, on its way to its new place: turned round on its way up, or
     * down out of its card. False when it has no card to come down from: the switch is given up.
     */
    private fun sendDown(x: Switch, key: String, out: String, seats: Seats): Boolean {
        // The one out: turned round on its way up, or down out of its card, to its new place.
        val outPlace = placeOf(out, seats)
        // Into hiding, with no place in the row: the small island pulses (ExpandedToHidden).
        if (outPlace == LAND_HIDDEN) startSmallPulse(seats.small)
        val down = x.movers[out]
        if (down != null) {
            down.homeAt = null
            down.morph?.aim(false)
            turnTo(out, false)
            if (down.cover) Main.miniPlayerTurnScene(false)
            aimEnd(down, outPlace)
        } else {
            val native = nativeFor(out)
            val view = native?.let { prepareSmallView(out, pooled = true) }
            if (native == null || view == null) {
                view?.let(::recycleSmallView)
                abandonMover(x, key)
                return false
            }
            val m = Mover(out, view, native)
            m.fromCard = true
            m.cover = out == MUSIC_ISLAND && Main.coverModeOn()
            // Leaves from where it is drawn and stays there: the row going up into the stack moves
            // it on the stack's side (the stack is laid out from the bottom up), and the pin may
            // still be holding it lower than the stack has it.
            val frozen = pinnedAt?.takeIf { pinned?.get() === native }
                ?: (native.translationY + if (pinned?.get() === native) pinnedDy else 0f)
            if (pinned?.get() === native) unpinCard(keep = true)
            m.cardAt = frozen
            m.homeAt = frozen
            aimEnd(m, outPlace, snap = true)
            val morph = traced("MC x.downMorph") {
                MiniCardMorph(view, native, false, moverListener(m), landingFor(out, native),
                    { moverEnd(m) }, outPlace != LAND_PILL, nativeDy = { moverDy(x, m) }, roundness = { m.round.value },
                    style = pillMorphStyle())
            }
            m.morph = morph
            x.movers[out] = m
            if (!traced("MC x.downStart") { morph.start() }) {
                x.movers.remove(out)
                recycleSmallView(view)
                abandonMover(x, key)
                return false
            }
            // Made anew on its way home - its last morph had already ended, as a turn a moment
            // after a landing does: back into the row now too, or its rows stayed in the stack
            // and the card coming out was laid out above them (2026-09-26).
            takeInEarly(out)
            // Out of the cover: the music coming down is the cover's card, and the cover goes with it.
            if (m.cover) Main.miniPlayerLeaveCover()
        }
        return true
    }

    private fun moverState(m: Mover): String = "${m.key.takeLast(6)}:" +
        (if (m.morph?.toNative == true) "card" else "p${m.place}") + (if (m.landed) "L" else "") +
        "@${"%.2f".format(m.morph?.progress ?: -1f)}"

    /**
     * The islands at rest in the row take their new places as the movers go (seatOthers of the
     * first version): the small island grows into the big place (SmallIslandToBigIsland); the big
     * one shrinks into the small place as itself (BigIslandToSmallIsland, SMALL_FROM_GHOST), or
     * into hiding with the next one out of it (BigIslandToHidden, HiddenToSmallIsland). A place a
     * mover is on its way to is its: out of sight, and the switch leaves it alone. An island still
     * growing into the pill goes on from where it has got to.
     */
    private fun seatAtRest(x: Switch, oldBig: String?, oldSmall: String?, pillDrawn: CoverMorphMotion.Box?) {
        val seats = x.seats ?: return
        val movers = x.movers
        val holdPill = seats.big != null && seats.big in movers
        val holdSmall = seats.small != null && seats.small in movers
        val bigRest = oldBig?.takeIf { it !in movers }
        val smallRest = oldSmall?.takeIf { it !in movers }
        val bigMoves = !holdPill && seats.big != bigRest
        val intoSmall = bigRest != null && seats.small == bigRest
        val bigHides = bigRest != null && bigRest != seats.big && bigRest != seats.small
        val smallChanges = !holdSmall && seats.small != smallRest
        val stillGrowing = !holdPill && pillDrawn != null
        if (!bigMoves && !intoSmall && !bigHides && !smallChanges && !stillGrowing) return
        startSwap(oldBig, if (intoSmall) null else oldSmall, kind = if (bigHides) SWAP_NEXT else SWAP_PAIR,
            intoSmall = intoSmall, holdPill = holdPill, holdSmall = holdSmall,
            pillFrom = if (!bigMoves && !holdPill) pillDrawn else null, pillStays = !bigMoves && !holdPill)
    }

    /**
     * Each in its destination's layer, as the super island stacks its islands' backgrounds - big
     * 3, expanded 2, small 1, hidden 0: one on its way to the big place over everything; one
     * going up to its card over the small island but under an island in the pill; one on its way
     * to the small place or into hiding under both. The pill and the small island are at 0, the
     * stand-ins added under them.
     */
    private fun orderMovers(x: Switch) {
        val pillShown = !exchangeHoldsPill()
        for (m in x.movers.values) {
            val z = when {
                !m.headedHome -> if (pillShown) 0f else 1f
                m.place == LAND_PILL -> 2f
                else -> -1f
            }
            if (m.view.translationZ != z) m.view.translationZ = z
        }
    }

    /** Every frame of [m]: on its last stretch home, its place's island takes over from it. */
    private fun moverFrame(m: Mover) {
        val x = exchange ?: return
        if (x.movers[m.key] !== m) return
        val morph = m.morph ?: return
        // 1 at its card, 0 in its place.
        val p = morph.progress
        val home = !morph.toNative
        // Into hiding, nothing takes over from it: it fades out on the cutout.
        val hiding = home && m.place == LAND_HIDDEN
        val holder = when (m.place) {
            LAND_PILL -> x.seats?.big
            LAND_SMALL -> x.seats?.small
            else -> null
        }
        // Only once its end has got to the place: the place's island is at rest there.
        val landing = home && !hiding && p < handoff(m.place == LAND_PILL) && holder == m.key && m.endT.atRest()
        if (landing != m.landed) {
            if (landing) {
                m.landed = true
                snapSmallOnce = true
            } else unland(m)
            refresh()
            orderMovers(x)
            followShortcuts()
        }
        if (m.landed) morph.containerBox()?.let { if (m.place == LAND_PILL) landOnPill(it) else landOn(it) }
        val a = if (m.landed && m.place == LAND_PILL && colorOs()) 0f
            else if (m.landed || hiding) MiniCardMorph.smooth(0f, FLIGHT_HANDOFF, p) else 1f
        if (kotlin.math.abs(m.view.alpha - a) > 0.002f) m.view.alpha = a
        traced("MC xTrace") {
            // Only as it changes: a tenth of the way, a turn, the stack's target moving. Every
            // frame of two movers filled the whole trace with one switch (2026-09-26).
            val b = morph.containerBox()
            val mark = "${m.key}${morph.toNative}${(p * 10).toInt()}|" + lastStackTarget.toInt() / 3
            if (mark != m.traced) {
                m.traced = mark
                trace("x ${moverState(m)} box=${b?.cx()?.toInt()},${b?.y?.toInt()} " +
                    "${b?.w?.toInt()}x${b?.h?.toInt()} end=${"%.2f".format(m.endT.value)} " +
                    "at=${m.cardAt.toInt()} dty=${m.native.translationY.toInt()} " + lastSettle)
            }
        }
    }

    /** [m] is at an end: out as its card, or home in the row. */
    private fun moverSettled(m: Mover, toNative: Boolean, completed: Boolean) {
        val x = exchange ?: return
        if (x.movers[m.key] !== m) return
        flushTurn(m.key)
        x.movers.remove(m.key)
        unland(m)
        recycleSmallView(m.view)
        val key = m.key
        if (toNative) {
            // Pulled down again, it comes back where it went from.
            when (m.origin) {
                LAND_PILL -> { releasedFromPill += key; releasedFromSmall -= key }
                LAND_SMALL -> { releasedFromSmall += key; releasedFromPill -= key }
            }
            // Held where the stack is settling it until the stack has taken the others away.
            // Turned round, the card that came back up lands where it left, the rows that went
            // up on their way back out of the stack under it: held the same (2026-09-25).
            // Where the stack has it: the rows going home are out of its layout already.
            pinCard(m.native, x.homeKeys())
        } else {
            releasedFromPill -= key
            releasedFromSmall -= key
            if (key != MUSIC_ISLAND) {
                rowFor(key)?.let { hideRowUntilGone(it, key) }
                markReturning(key)
            } else transitionHeader()?.let(::showRow)
            takeIn(key)
            letGo(key)
        }
        trace("switch settled ${key.takeLast(6)} ${if (toNative) "card" else "home"} completed=$completed " +
            "left=${x.movers.size}" + if (completed) "" else " why=" + m.morph?.lastCancel)
        snapSmallOnce = true
        refresh()
        orderMovers(x)
        if (x.movers.isEmpty() && x.pending == null) endSwitch(x)
    }

    /** Everyone is at an end: the row is the seats'. */
    private fun endSwitch(x: Switch) {
        if (exchange !== x) return
        exchange = null
        endPillLanding()
        x.seats?.let { s ->
            s.big?.let { selectedIsland = it }
            preferredSmall = s.small
        }
        snapSmallOnce = true
        refresh()
        trace("exchange end " + smallState())
    }

    /**
     * A tap on the row while a switch runs, the super island's way: it goes to whoever holds the
     * place tapped - landed or still on its way there - and that island goes out as its card,
     * the one out (still going up, or resting in its card) coming back in, all from where they
     * are. Only a card still being laid out for the last tap keeps the next one waiting.
     */
    fun tapDuringExchange(small: Boolean) {
        val x = exchange ?: return
        if (x.pending != null) {
            MiniPlayerRuntime.noteTouch("exchange tap: still waiting")
            return
        }
        val seats = x.seats ?: return
        val key = (if (small) seats.small else seats.big) ?: return
        if (key == x.expanded) return
        if (key == STACK_ISLAND && LockIslands.foldsNatively()) {
            if (!openSingleApp("tap during a switch")) openSpread("tap during a switch")
            return
        }
        trace("switch tap ${key.takeLast(6)} small=$small")
        val wasOut = x.movers[key]?.morph != null
        MiniPlayerRuntime.withMusicPillTap(key == MUSIC_ISLAND && !small) {
            val restorePlayer = key == MUSIC_ISLAND && CanvasHostBridge.hasBackgroundScene() &&
                !MiniPlayerRuntime.restoreScenePending()
            requestUp(x, key, fromPill = !small, cover = key == MUSIC_ISLAND && !restorePlayer)
            // The music opens the cover from any place, as from the pill (tapIsland).
            if (key == MUSIC_ISLAND && !wasOut && !restorePlayer) {
                MiniPlayerRuntime.forgetRestoreScene()
                Main.miniPlayerEnterCover()
            }
        }
    }

    /** What a tap on an island does: the music opens the cover, a notification its row. */
    private fun tapIsland(key: String) {
        if (key == MUSIC_ISLAND) openCover() else expandNote(key)
    }

    /**
     * The music into its cover. With another island out as its card, that one comes down into
     * the music's place as the music goes up - one card at a time; it stood there beside the
     * cover's card before (2026-09-25).
     */
    private fun openCover() {
        MiniPlayerRuntime.withMusicPillTap(selectedIsland == MUSIC_ISLAND) { openCoverFromTap() }
    }

    private fun openCoverFromTap() {
        if (!Main.sLockCover || CanvasHostBridge.hasBackgroundScene() && !MiniPlayerRuntime.restoreScenePending()) {
            // Use the island flight so notifications reseat while music leaves the pill.
            if (othersBesideMusic()) expandNote(MUSIC_ISLAND)
            else controller?.sessionToken?.let(MiniPlayerRuntime::selectNative)
            return
        }
        MiniPlayerRuntime.forgetRestoreScene()
        // A notification still on its way - opening, or springing back out after a pull too
        // short to collapse it - is not "out" yet to expandedKey, and the cover came up over it
        // with the timer's card left standing in the stack under the media card (filmed
        // 2026-09-26). Taken into a switch as it is, it turns home while the music goes up, as
        // the super island does it: the next version waited for it to land and only then opened
        // the cover, one after the other.
        val moving = noteMorphKey?.takeIf { it != MUSIC_ISLAND }
        when {
            moving != null && morph != null -> {
                val m = morph!!
                trace("cover takes ${moving.takeLast(6)} in: p=${"%.2f".format(m.progress)} toRow=${m.toNative} " +
                    "out=$flightOut drag=${noteDrag != null} " + smallState())
                val inPill = selectedIsland == MUSIC_ISLAND
                val x = if (inPill || smallKey == MUSIC_ISLAND) adoptNote(moving) else null
                if (x == null) {
                    MiniPlayerRuntime.noteTouch("cover: ${moving.takeLast(6)} moving, not taken in")
                    return
                }
                requestUp(x, MUSIC_ISLAND, inPill, cover = true)
                MiniPlayerRuntime.noteTouch("cover: ${moving.takeLast(6)} taken in, music up")
            }
            moving != null && rowWaitKey == moving -> {
                noteDrag = null
                abandonNoteMorph(moving)
                MiniPlayerRuntime.noteTouch("cover: ${moving.takeLast(6)} not opened")
            }
            expandedKey()?.let { it != MUSIC_ISLAND } == true -> startExchange(MUSIC_ISLAND, toCover = true)
        }
        Main.miniPlayerEnterCover()
    }

    /**
     * No card to go up into: the one asked for stays in the row, the one out stays out, and
     * whatever was already moving goes on.
     */
    private fun abandonUp(x: Switch, key: String, why: String) {
        if (exchange !== x) return
        x.pending = null
        Xp.log("MCIsland: switch $key not run: $why")
        MiniPlayerRuntime.noteTouch("exchange $why")
        abandonMover(x, key)
    }

    private fun abandonMover(x: Switch, key: String) {
        flushTurn(key)
        x.expanded?.let(::flushTurn)
        // It was given back for the other's sake: out again as it was.
        x.expanded?.takeIf { it !in x.movers }?.let(::letOutAgain)
        // The card that was to come down stays where it was held, while the row that was let out
        // for the other goes back out of the stack under it.
        x.expanded?.takeIf { it !in x.movers }?.let { out ->
            val held = pinned?.get()
            val at = pinnedAt
            if (held != null && at != null && held === nativeFor(out)) pinCard(held, listOf(key), from = at)
            else unpinCard()
        }
        x.movers.remove(key)?.let { m ->
            m.morph?.cancel()
            recycleSmallView(m.view)
        }
        if (key != MUSIC_ISLAND) rowFor(key)?.let { hideRowUntilGone(it, key) }
        else transitionHeader()?.let(::showRow)
        takeIn(key)
        if (key != MUSIC_ISLAND) markReturning(key)
        refresh()
        if (x.movers.isEmpty() && x.pending == null) {
            exchange = null
            refresh()
        }
    }

    /**
     * The notification opening or folding back as the flight, made a [Mover] of a new switch as
     * it is: its morph handed over (MiniCardMorph.handTo) at its progress and speed, the flight
     * its stand-in, its row end where the flight was headed. Out on its way up, it is the switch's
     * island out - the next tap turns it home. On its way home, nothing is out. Null with no
     * flight to take.
     */
    private fun adoptNote(key: String): Switch? {
        val running = morph ?: return null
        val view = flight ?: return null
        if (exchange != null || rowWaitKey != null) return null
        val native = running.card
        flushTurn(key)
        // Let go by no finger yet: from here the switch moves it, on its spring.
        if (running.held) running.release(running.toNative, 0f)
        noteDrag = null
        // Pulled and not let go, it was not out yet: its home is given up now, as a tap's is.
        if (running.toNative) setFlightOut(true) else takeInEarly(key)
        val home = if (flightHome == HOME_PILL) LAND_PILL else LAND_SMALL
        val end = if (home == LAND_PILL) player?.restBoxOnScreen() else smallBoxOnScreen()
        // The flight's landing - the pill or the small island in its shape - is the switch's to
        // make again (moverFrame), once the seats have it.
        endPillLanding()
        if (landingBox != null) {
            landingBox = null
            smallIsland?.iconAtStart = false
            restoreSmallIslandShape()
        }
        val x = Switch()
        val m = Mover(key, view, native)
        m.origin = home
        m.fromCard = !running.toNative
        m.lastDy = if (running.toNative) settleDy(native, emptyList()) else 0f
        m.settleAt = native.translationY + m.lastDy
        aimEnd(m, home, snap = true, at = end)
        m.morph = running
        running.handTo(moverListener(m), { moverEnd(m) }, { moverDy(x, m) }, { m.round.value })
        x.movers[key] = m
        x.expanded = key.takeIf { running.toNative }
        x.seats = Seats(selectedIsland, smallKey)
        if (!running.toNative && home == LAND_PILL) fitToPill(view, smallKey != null)
        // Nothing is the flight's any more.
        morph = null
        noteMorphKey = null
        flight = null
        flightFromSmall = false
        flightHome = HOME_SMALL
        flightOut = false
        flightLanding = false
        exchange = x
        endRow()
        resetIslandDrag()
        clearSmallNudge()
        player?.clearNudge()
        trace("adopt ${key.takeLast(6)} ${moverState(m)} seats=${x.seats?.big?.takeLast(6)}/" +
            "${x.seats?.small?.takeLast(6)} " + smallState())
        refresh()
        orderMovers(x)
        updateVisibility()
        followShortcuts()
        return x
    }

    // ------------------------------------------------------------ the whole row out as the stack's list

    /**
     * The stack island opened ColorOS's way (2026-09-30, the user's call). Opened on its own -
     * the ordinary notifications out of the fold, the other islands left in the row - a card
     * then opened from one of those came up over the list. ColorOS's list state has no capsules
     * at all: so here the whole row goes out as the lock screen's own cards while the stack is its
     * list. The music goes up into the media card, each focus island into its row, the islands
     * with no place in the row fade in with the list, and the stack island's own place fades as
     * its rows come out of the fold. Pulled down, the list folds back and every card comes down
     * into its own place - the old "each to its own island" (Group), for the whole row.
     *
     * One progress runs all of it: where the stack's scroll is between the islands' end (the
     * folded stack, NUMBER) and the cards' end (the list), read every frame. Opening, that is the
     * stack's own scroll to its list; closing, the finger's pull and the stack's own settling
     * after it (NumState's hands-up keeps it from resting half way). So the finger, the list and
     * every island move as one and turn as one, with no spring of their own to disagree.
     */
    /**
     * [wasOut]: already out as its card when the spread began - a focus island tapped open before
     * the stack island was. It is in the list as it is, and folding it goes home with the rest;
     * it stayed behind as a card over the folded stack before (the user, 2026-09-30).
     */
    private class SpreadItem(val key: String, val seat: Int, val wasOut: Boolean = false) {
        /** Its card: the media card, or the notification's row. */
        var native: View? = null
        /** The island's view morphing: the pill, or a stand-in for the small island's place. */
        var view: MiniPlayerView? = null
        var standIn = false
        var morph: MiniCardMorph? = null
    }

    private class SpreadMedia(val native: View, val from: Float) {
        val matrix = Matrix()
        val saved = native.animationMatrix?.let(::Matrix)
        val xy = IntArray(2)
        var dy = 0f
        var top = from
        var closingFrom: Float? = null
        var closeAt = 1f
        var closeOverlap: Float? = null
    }

    private class Spread(val items: List<SpreadItem>, val stackSeat: Int) {
        val rearHandoff = ColorOsSpreadHandoff()
        var notificationCount = 0
        var media: SpreadMedia? = null
        /** A second pull reveals rows outside our resting pile; they must join, not wait hidden. */
        var openedFromPile = false
        var phase = SPREAD_WAIT
        var since = 0L
        /** The stack's scroll at the islands' end and at the cards' end of this motion. */
        var islandsY = 0
        var cardsY = 0
        /** Frames the scroll has stood still, nothing moving it. */
        var still = 0
        var lastY = Int.MIN_VALUE
        var progress = 0f
        /** Stuck between the two, the stack was sent to the nearer end once. */
        var nudged = false
        /** The stack's measured focus rows before the spread's came in (NumState.focusCount). */
        var focusBefore: Int? = null
        /** Open, the list's place was read again and the stack sent there once. */
        var reaimed = false
        /** The stack's own drag was on it last frame; and the let-go already sent it home. */
        var wasDragged = false
        var letGoSent = false
        /** Pulled open by a finger still on the island: it scrolls the stack (followFinger). */
        var finger: SpreadFinger? = null
        /** ColorOS: let go, the progress goes on from the finger's on its own spring (moveSpread). */
        var letGo: Jelly? = null
        var letGoLast = 0L
        /** ColorOS: let go after a light pull, it opens to the stack's pile, not the list. */
        var toStack = false
        /**
         * ColorOS: the capsule is the list's first card (its proxy, scale 1.0 in
         * getStackViewScaleInCapsuleState) - the pill morphs into that row and back.
         */
        var lead: MiniCardMorph? = null
        var leadWhyLogged = false
        var leadRow: View? = null
        /**
         * How far up the finger has the capsule (ColorOS's drag, rubber-banded): held at the
         * commit and gone as the card comes out; let go short, it springs home on [nudgeBack].
         */
        var leadNudge = 0f
        var nudgeBack: Jelly? = null
        var nudgeLast = 0L
        /** The capsule's rest place as the pull began: both ends of the morph are there. */
        var home: CoverMorphMotion.Box? = null
        // Keep the capsule morph off the pill so the music can take its seat.
        var rowSeats: Seats? = null
        var leadView: MiniPlayerView? = null
        var footerBottom: Float? = null
        var footerFill = 0f
        var foldMorphEnd: Float? = null
        /**
         * ColorOS's fold into the capsule, on its own spring (StackToCapsule translationY: bounce
         * 0.25, response 0.35) rather than the stack's scroll: HyperOS piles the rows at the
         * stack's foot as it folds, and the list followed that, not the capsule (2026-10-21).
         */
        var fold: Jelly? = null
        var foldLast = 0L
        /** When the fold last asked the stack for NUMBER (see foldColorOs). */
        var foldAskedAt = 0L
        /** The held media card's offset last frame, and how many frames it has stood there. */
        var foldMediaDy = Float.NaN
        var foldMediaStill = 0
        /** Folding: each card's place in the list as the fold began, centre x and top (closeFrom). */
        var closeFrom: Map<View, FloatArray>? = null
    }

    /**
     * A pull up on the stack island past the threshold: from there the finger has the list, as
     * a pull on the music has its card - it scrolls the stack, and every island rides on the
     * scroll. Opened on the stack's own scroll instead, the finger was heard no more: pulled
     * back down, the list went on opening, stopped half way under the held finger and went to
     * an end on its own a moment later (the user, 2026-09-30).
     */
    private class SpreadFinger(val startY: Float) {
        var y = startY
        /** The pull at the moment the stack started to follow: its scroll's zero. */
        var base = Float.NaN
        var ended = false
        var toList = false
        var toStack = false
        /** The capsule's own lift as the spread took the pull over (ColorOS). */
        var lift = Float.NaN
        fun pulled() = startY - y
    }

    private var spread: Spread? = null

    /** For `op mini`. */
    private fun describeSpread(): String = spread?.let { s ->
        "spread ph=${s.phase} p=${"%.2f".format(s.progress)} y=${s.lastY} ${s.islandsY}->${s.cardsY} " +
            "footer=${s.footerBottom} fill=${"%.2f".format(s.footerFill)} " +
            "stack=${s.stackSeat} focus=${s.focusBefore}->${NumState.focusCount()} items=" + s.items.joinToString(",") {
                "${it.key.takeLast(6)}:${it.seat}${if (it.morph?.active == true) "m" else ""}" +
                    "${if (it.native != null) "n" else ""}${if (it.wasOut) "o" else ""}"
            }
    } ?: "spread none"

    private val spreadListener = object : MiniCardMorph.Listener {
        override fun canSettle(morph: MiniCardMorph, toNative: Boolean) = true
        override fun artBridged() = false
        override fun onSettled(morph: MiniCardMorph, toNative: Boolean, completed: Boolean) {}
    }

    /**
     * The stack island tapped with one app's notifications in it: that app's newest one opened,
     * as a tap on its own row opens it - the row's click (NotificationClicker), which wakes,
     * asks the keyguard to go first where it has to, and starts the notification's intent. A
     * spread out to a list of one app's notifications was a step on the way to the same place.
     * False when there is more than one app, nothing to open, or no row to click: then it opens.
     */
    private fun openSingleApp(why: String): Boolean {
        val key = LockIslands.stackSingleAppLead() ?: return false
        val stack = notificationStack() ?: return false
        var row: View? = null
        for (i in 0 until stack.childCount) {
            val child = stack.getChildAt(i)
            if (!child.javaClass.name.contains("ExpandableNotificationRow")) continue
            // Its own row, never its group's: the group's click expands the group instead.
            row = if (rowKey(child) == key) child else childRows(child).firstOrNull { rowKey(it) == key }
            if (row != null) break
        }
        if (row == null || !row.hasOnClickListeners()) {
            MiniPlayerRuntime.noteTouch("open app ($why): no row for ${key.takeLast(6)}, spread instead")
            return false
        }
        MiniPlayerRuntime.noteTouch("open app ($why): ${key.substringAfter('|').substringBefore('|')}")
        // The row's own listener (ExpandableNotificationRowInjector$1) only posts the click to a
        // flow, whose collector dropped it for a row folded away: tapped, nothing happened
        // (2026-10-07). NotificationClicker, which the flow ends in, is the injector's
        // clickListener (NotificationRowBinderImpl): called straight, as the flow would.
        val clicker = runCatching {
            Xp.getObjectField(Xp.callMethod(row, "getInjector"), "clickListener") as? View.OnClickListener
        }.getOrNull()
        // A folded row's performClick can silently drop the event. Keep the list fallback.
        if (clicker == null) return false
        return runCatching {
            clicker.onClick(row)
            true
        }.getOrElse {
            Xp.log("MCMini: notification click failed; opening the list: $it")
            false
        }
    }

    /**
     * The stack island tapped or pulled open: the whole row out. With another motion under way -
     * a card out, a switch, a flight - only the stack opens, as it did before (openStack).
     */
    private fun openSpread(why: String, finger: SpreadFinger? = null) { android.os.Trace.beginSection("MC openSpread"); try {
        if (spread != null) return
        val busy = morph != null || exchange != null || noteMorphKey != null || group != null ||
            flight != null
        if (busy || player?.visibility != View.VISIBLE) {
            MiniPlayerRuntime.noteTouch("spread refused ($why): busy=$busy; the stack alone")
            LockIslands.openStack(why)
            return
        }
        endSwap()
        endRow()
        resetIslandDrag()
        clearSmallNudge()
        val big = selectedIsland
        val small = smallKey
        fun seatOf(key: String) = when (key) {
            big -> SEAT_BIG
            small -> SEAT_SMALL
            else -> SEAT_HIDDEN
        }
        // Capture the visible card before closing a lyrics/cover scene changes its position.
        val media = transitionHeader()?.takeIf { colorOs() && it.isShown && it.height > 0 }
        val mediaTop = media?.let {
            val xy = IntArray(2)
            it.getLocationOnScreen(xy)
            xy[1] + if (pinned?.get() === it) pinnedDy else 0f
        }
        // Out as their cards already: in the list as they are, and home with the rest when it
        // folds - into no place of the row's, fading with the list as the placeless ones do.
        val out = LockIslands.releasedKeys().filter {
            it != STACK_ISLAND && it !in islandKeys && rowFor(it) != null
        }
        // Pulled up from a notification island, the list can open without the media player in it.
        val noPlayer = big != MUSIC_ISLAND && config.optBoolean(MiniPlayerConfig.LIST_WITHOUT_PLAYER)
        val items = islandKeys.filter { it != STACK_ISLAND && !(noPlayer && it == MUSIC_ISLAND) }
            .map { SpreadItem(it, seatOf(it)) } +
            out.map { SpreadItem(it, SEAT_HIDDEN, wasOut = true) }
        val s = Spread(items, if (STACK_ISLAND in islandKeys) seatOf(STACK_ISLAND) else SEAT_NONE)
        // Before the list moves the row: open, the capsule's rest rode up with the notifications,
        // and the card folded into a capsule 250px over its place, then dropped (2026-10-21).
        s.home = player?.restBoxOnScreen()
        if (colorOs() && noPlayer && MUSIC_ISLAND in islandKeys && s.stackSeat == SEAT_BIG) {
            s.leadView = prepareSmallView(STACK_ISLAND, pooled = true)?.also {
                stylePillFace(it)
                s.home?.let { home ->
                    val xy = IntArray(2).also(host::getLocationOnScreen)
                    it.setBaseTranslation(home.x - xy[0] - it.left, home.y - xy[1] - it.top)
                }
                it.alpha = 0f
            }
            if (s.leadView != null) s.rowSeats = Seats(big, small)
        }
        s.since = android.os.SystemClock.uptimeMillis()
        // Read before the spread's rows come in (setSpread runs the pipeline on the next frame).
        s.focusBefore = NumState.focusCount()
        s.finger = finger
        s.rearHandoff.listOpened(MiniPlayerRuntime.stackGesture)
        spread = s
        // A card held where it landed goes with the list from here.
        releaseNativeScrollPin()
        if (media != null && mediaTop != null && s.items.none { it.key == MUSIC_ISLAND }) {
            s.media = SpreadMedia(media, mediaTop)
            notificationStack()?.let(::keepSpreadShown)
        }
        player?.setInteractionsEnabled(false)
        // Every focus notification's row into the stack, out of sight till its morph takes it.
        LockIslands.setSpread(true)
        spreadTrace("spread asked ($why): " + describeSpread() + " media=${s.media?.from}")
        MiniPlayerRuntime.noteTouch("spread ($why) items=${items.size} stack=${s.stackSeat}")
        Choreographer.getInstance().removeFrameCallback(spreadFrame)
        Choreographer.getInstance().postFrameCallback(spreadFrame)
    } finally { android.os.Trace.endSection() } }

    private val spreadFrame = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) { android.os.Trace.beginSection("MC spread"); try {
            val s = spread ?: return
            if (destroyed || !Main.keyguardLocked() || MiniPlayerScene.keyguardGoingAway) {
                endSpread(folded = s.progress < 0.5f, why = "lock screen gone")
                return
            }
            // A first downward swipe can land on the native pile; only the next folds to the pill.
            // Not once our own fold has asked for NUMBER: a quick swipe down on the list runs the
            // stack's own scroll over ours and it can stop on the pile for a moment - that left
            // an empty space and then HyperOS's pile instead of the capsule (recording
            // 2026-10-23 09:42). foldColorOs asks again instead.
            if (s.fold == null && LockIslands.keepsPileOnFold() && NumState.state() == "STACK"
                && !NumState.busy() && !stackDragged()
                && (s.phase == SPREAD_OPEN || s.phase == SPREAD_CLOSING)) {
                endSpread(folded = false, why = "native pile")
                return
            }
            if (colorOs() && (s.phase == SPREAD_OPENING || s.phase == SPREAD_OPEN) &&
                !s.rearHandoff.scrolling && s.rearHandoff.scroll(MiniPlayerRuntime.stackGesture, MiniPlayerRuntime.stackSwipedUp)) {
                spreadLate.strongCopy().forEach(::showScrolledRow)
                spreadTrace("spread rows released to user scroll while ph=${s.phase}")
            }
            when (s.phase) {
                SPREAD_WAIT -> waitSpread(s)
                SPREAD_OPEN -> watchOpen(s)
                else -> moveSpread(s)
            }
            // Native property updates also run at pre-draw. Once our matrices stop changing,
            // keep traversals alive until handback instead of displaying a stale native pose
            // and revealing its final position when the clips are restored.
            if (s.phase == SPREAD_OPEN && spreadRear.isNotEmpty()) notificationStack()?.invalidate()
            if (spread === s) Choreographer.getInstance().postFrameCallback(this)
        } finally { android.os.Trace.endSection() } }
    }

    /**
     * The focus rows coming into the stack: once they are all laid out - or ROW_WAIT_MS has
     * passed - the stack is asked for its list. Not before: the list's place is worked out once,
     * from the rows there when it is asked for (keyguard-list-state), and asked early it left
     * them out and the cards came up over the list.
     */
    private fun waitSpread(s: Spread) {
        var ready = true
        var coming = 0
        for (item in s.items) {
            // A card out already is in the list as it is.
            if (item.key == MUSIC_ISLAND || item.wasOut) continue
            coming++
            val row = rowFor(item.key)
            if (row == null || !row.isAttachedToWindow || !row.isLaidOut || row.width <= 0 || row.height <= 0) {
                ready = false
                continue
            }
            hideRow(row)
        }
        // Laid out is not yet measured by the stack: its sample (the list's place is worked out
        // from it) counts them a layout pass later. Asked in between, the list's place left them
        // out, and the stack came to rest as its pile - the list one time, the pile the next
        // (the user, 2026-09-30). The sample's count taking them is also the stack's own answer
        // to them coming in (its flows are synchronous): the list asked after that is not undone.
        val measured = s.focusBefore?.let { before -> NumState.focusCount()?.let { it >= before + coming } } ?: true
        val waited = android.os.SystemClock.uptimeMillis() - s.since
        if ((!ready || !measured) && waited < ROW_WAIT_MS) return
        // Let go before the rows were in, short of opening: nothing opened.
        val finger = s.finger
        if (finger != null && finger.ended && !finger.toList) {
            s.toStack = finger.toStack && NumState.scrollTo("STACK") != null
            if (!s.toStack) {
                endSpread(folded = true, why = "let go before the list")
                return
            }
        }
        if (finger?.ended == true) s.finger = null
        val held = s.finger
        s.islandsY = NumState.scrollTo("NUMBER") ?: NumState.position() ?: 0
        // As far as the stack really scrolls: aimed past it, the spread stood short of its end.
        s.cardsY = (if (s.toStack) NumState.scrollTo("STACK") else NumState.listScroll()) ?: s.islandsY
        startSpreadMorphs(s, toCards = true)
        s.phase = SPREAD_OPENING
        // A flick released before row layout still needs the same continuous opening clock.
        if (colorOs() && held == null && s.footerBottom != null && s.stackSeat == SEAT_BIG) {
            val smoothOpen = !s.toStack && (s.items.isEmpty() || s.lead != null)
            s.letGo = Jelly(
                if (smoothOpen) ColorOsNotificationMotion.openingResponse(s.notificationCount) else SPREAD_ROW_RESPONSE,
                if (smoothOpen) ColorOsNotificationMotion.OPEN_DAMPING else SPREAD_FOLD_DAMPING)
                .apply { target = 1f }
        }
        s.since = android.os.SystemClock.uptimeMillis()
        s.still = 0
        s.lastY = Int.MIN_VALUE
        // Under a finger the stack goes where it takes it (followFinger), from where it is now.
        LockIslands.openStack("spread", scroll = held == null && !s.toStack)
        if (s.toStack || s.letGo != null && s.items.isEmpty()) {
            NumState.goTo(if (s.toStack) "STACK" else "LIST", anim = s.letGo == null, why = "spread morph clock")
        }
        if (held != null) held.base = held.pulled()
        applySpread(s, s.letGo?.value ?: spreadProgress(s, NumState.position() ?: s.islandsY))
        spreadTrace("spread out after ${waited}ms ready=$ready measured=$measured: " + describeSpread())
    }

    /**
     * Every island with a place in the row sets out for its card, held at [toCards]'s start and
     * posed by the progress from then on. One with no card, or no place, fades where it is.
     */
    private fun startSpreadMorphs(s: Spread, toCards: Boolean) {
        s.notificationCount = NumState.normalCount() ?: 0
        if (!toCards) beginSpreadMediaFold(s)
        val pill = player
        // Closing, the row is drawn again: its places fade in as the cards come down.
        if (!toCards) pill?.visibility = View.VISIBLE
        for (item in s.items) {
            val native = nativeFor(item.key)
            item.native = native
            if (native == null) continue
            // Out as its card already: it stays as it is while the list opens round it.
            if (toCards && item.wasOut) continue
            if (item.key == MUSIC_ISLAND) {
                // The media card is the spread's: the OEM may show it (hardSuppressionActive).
                updateNativeSuppression(false)
                ensureNativeHeaderVisible()
            }
            if (item.seat == SEAT_HIDDEN) {
                hideRow(native)
                continue
            }
            // Out of sight while it waited: the morph saves the row's own alpha, not ours.
            showRow(native)
            val small = item.seat == SEAT_SMALL
            val view = if (small) prepareSmallView(item.key, pooled = true) else pill
            if (view == null) {
                hideRow(native)
                continue
            }
            view.visibility = View.VISIBLE
            view.alpha = 1f
            val m = MiniCardMorph(view, native, toCards, spreadListener, landingFor(item.key, native),
                restBox = if (small) { { smallBoxOnScreen() } } else null, circle = small,
                style = pillMorphStyle())
            if (!m.startDragging()) {
                if (small) recycleSmallView(view)
                hideRow(native)
                continue
            }
            item.view = view
            item.standIn = small
            item.morph = m
            // The stand-in is the small island's place from here, in its very shape.
            if (small) smallIsland?.visibility = View.GONE
        }
        if (colorOs() && s.stackSeat == SEAT_BIG) startSpreadLead(s, toCards)
    }

    /** The stack's notification rows on screen, top first, but those morphing with an island. */
    private fun spreadRows(s: Spread): List<View> {
        val stack = notificationStack() ?: return emptyList()
        val morphing = s.items.mapNotNull { it.native?.takeIf { _ -> it.morph != null } }.toHashSet()
        val xy = IntArray(2)
        val rows = ArrayList<Pair<View, Float>>()
        for (i in 0 until stack.childCount) {
            val row = stack.getChildAt(i)
            if (row.visibility != View.VISIBLE || row.height <= 0 || row in morphing) continue
            if (!row.javaClass.name.endsWith("ExpandableNotificationRow")) continue
            (row.parent as? View)?.getLocationOnScreen(xy)
            rows += row to xy[1] + row.top + row.translationY
        }
        return rows.sortedBy { it.second }.map { it.first }
    }

    /** ColorOS: the pill turns into the list's first card - its shape, its place - and back. */
    private fun startSpreadLead(s: Spread, toCards: Boolean) {
        s.lead?.cancel()
        s.lead = null
        val pill = s.leadView ?: player ?: return
        // The list's first card, as ColorOS's capsule is (its proxy): every other card comes out
        // below it and folds back up under it. From the newest instead, not always the first,
        // the cards above it flew out over the capsule (recording 2026-10-25). By the stack's
        // order: its rows' places are its pile's while it opens. The capsule's own words come
        // back half way home (MiniCardMorph), so folding from another card no longer swaps them.
        val stack = notificationStack()
        val morphing = s.items.mapNotNull { it.native?.takeIf { _ -> it.morph != null } }.toHashSet()
        val shown = findRow(STACK_ISLAND)?.second
        val row = stack?.let { st ->
            (0 until st.childCount).map(st::getChildAt).firstOrNull {
                it.javaClass.name.endsWith("ExpandableNotificationRow") && it.visibility == View.VISIBLE &&
                    it.height > 0 && it !in morphing
            }
        }
        if (row == null) {
            if (!s.leadWhyLogged) { s.leadWhyLogged = true; spreadTrace("spread lead: no row (stack children=${notificationStack()?.childCount})") }
            return
        }
        pill.visibility = View.VISIBLE
        pill.alpha = 1f
        unholdFolded(row)
        showRow(row)
        NativeNotificationMaterial.restore(row)
        val home = s.home
        if (toCards && s.footerBottom == null) s.footerBottom = NumState.bottomOnKeyguard()
            ?.takeIf { home != null && it < home.y + home.h }
        val leadXY = IntArray(2)
        val leadBounds = android.graphics.RectF()
        // shortcut: focus/media rows have separate slots; keep their live destination until calibrated.
        val fixedTop = toCards && s.items.isEmpty() && NumState.focusCount() == 0
        // Read each frame: a light let-go re-aims cardsY from the list to the pile, and a top kept
        // from the start flew the card up to its list place before it dropped to the pile (2026-11-19).
        fun listTop(): Float? = if (!fixedTop) null
            else s.footerBottom?.minus((s.cardsY - s.islandsY).toFloat())?.takeIf { it > 0f }
        // This capsule summarizes the whole list, not this row. In a notification group,
        // rowLanding can pick a child's line: bridging to it duplicates that line over the
        // group's other messages and rewrites the capsule midway through a slow pull.
        // Keep the same container morph, crossing the two complete faces without pairing.
        val landing = MiniCardMorph.Landing(null, null, null, cardRadius(row), 0f, summary = true)
        val m = MiniCardMorph(pill, row, toCards, spreadListener, landing,
            restBox = home?.let { h -> { h } }, circle = false, style = pillMorphStyle(),
            widthAtY = home?.let { h -> { top ->
                val from = s.closeFrom?.get(row)?.takeIf { !toCards && it.size >= 4 }
                val parent = row.parent as? View
                if (from != null) ColorOsSpreadGeometry.routeWidth(h.y, h.w, from[1], from[2], top, s.notificationCount)
                else if (parent != null) {
                    parent.getLocationOnScreen(leadXY)
                    leadBounds.set(0f, 0f, row.width.toFloat(), rowHeight(row))
                    row.matrix.mapRect(leadBounds)
                    val remaining = s.cardsY - (NumState.position() ?: s.islandsY)
                    ColorOsSpreadGeometry.routeWidth(h.y, h.w,
                        listTop() ?: (leadXY[1] - parent.scrollY + row.top + leadBounds.top - remaining),
                        leadBounds.width(), top + if (toCards) s.leadNudge * (1f - s.progress) else 0f,
                        s.notificationCount)
                } else row.width.toFloat()
            } },
            nativeBox = {
                val from = s.closeFrom?.get(row)
                val footer = s.footerBottom
                val parent = row.parent as? View
                if (toCards && footer != null && parent != null && !s.openedFromPile) {
                    parent.getLocationOnScreen(leadXY)
                    leadBounds.set(0f, 0f, row.width.toFloat(), rowHeight(row))
                    row.matrix.mapRect(leadBounds)
                    // Land at LIST's position, not at an endpoint riding HyperOS's other spring.
                    val remaining = s.cardsY - (NumState.position() ?: s.islandsY)
                    CoverMorphMotion.Box(leadXY[0] - parent.scrollX + row.left + leadBounds.left,
                        // Scrolled by a second gesture: where the stack draws it now. With media playing the
                        // stack scrolls without moving its position, and the first card stood still while
                        // the list left, then the column vanished at hand-back (recording 2026-10-30).
                        if (s.rearHandoff.scrolling) leadXY[1] - parent.scrollY + row.top + leadBounds.top
                        else listTop() ?: (leadXY[1] - parent.scrollY + row.top + leadBounds.top - remaining),
                        leadBounds.width(), leadBounds.height())
                } else if (toCards || s.foldMorphEnd == null || from == null || footer == null) null else
                    CoverMorphMotion.Box(from[0] - from[2] / 2f,
                        lerp(footer - from[3], from[1], s.footerFill), from[2], from[3])
            }, nativeDy = {
                val footer = s.footerBottom
                val parent = row.parent as? View
                if (footer == null || parent == null || s.openedFromPile) 0f else {
                    parent.getLocationOnScreen(leadXY)
                    leadBounds.set(0f, 0f, row.width.toFloat(), rowHeight(row))
                    row.matrix.mapRect(leadBounds)
                    ColorOsSpreadGeometry.footerLeadOffset(
                        leadXY[1] - parent.scrollY + row.top + leadBounds.top,
                        leadBounds.height(), footer, s.footerFill)
                }
            })
        if (!m.startDragging()) {
            if (!s.leadWhyLogged) {
                s.leadWhyLogged = true
                spreadTrace("spread lead: morph refused ${m.lastCancel} pill=${pill.width}x${pill.height} " +
                    "row=${row.width}x${row.height} ta=${row.transitionAlpha} home=$home")
            }
            return
        }
        spreadTrace("spread lead started on ${rowKey(row)?.substringAfter('|')?.substringBefore('|')} " +
            "(the shown one ${if (row === shown) "is first" else if (shown == null) "missing" else "not first"}, toCards=$toCards)")
        pill.clearNudge()
        s.lead = m
        s.leadRow = row
        spreadFront = WeakReference(row)
        if (toCards && s.footerBottom != null && s.items.isEmpty()) stack?.let(::keepSpreadShown)
    }

    /** ColorOS's capsule drag: the finger's pull, slowing toward dragMaxDistance. */
    private fun spreadRubber(pulled: Float): Float {
        val max = SPREAD_DRAG_MAX_PX * density() / COLOROS_DENSITY
        return max * (1f - kotlin.math.exp(-pulled.coerceAtLeast(0f) / max))
    }

    /**
     * Folded, HyperOS drops every row's own numStateAlpha to 0, which getAlpha() does not show:
     * the card went out 0.1 s before the pill came in (120fps on a MIX Flip, 2026-12-20). Its
     * value is given back once the pill has taken over.
     */
    private fun keepLeadDrawn(row: View) {
        runCatching {
            val injector = Xp.callMethod(row, "getInjector") ?: return
            val native = Xp.getObjectField(injector, "numStateAlpha") as Float
            if (native == 1f) return
            leadNumAlpha = native
            Xp.setObjectField(injector, "numStateAlpha", 1f)
            Xp.callMethod(row, "setSuperAlpha", row.alpha)
            Xp.callMethod(row, "scheduleUpdateProperties")
        }
    }

    private var leadNumAlpha = 1f

    private fun endSpreadLead(s: Spread) {
        val had = s.lead != null
        // Still up where the finger left it: the pill's own spring takes it home from there. Cut
        // with the morph, it dropped 36px in one frame (measured on the user's file4.mp4).
        val left = if (had && s.phase != SPREAD_CLOSING && s.progress < 0.5f) s.leadNudge * (1f - s.progress) else 0f
        s.lead?.cancel()
        if (left > 1f) player?.let {
            it.setNudge(0f, -left)
            it.springNudgeBack(0f, 0f)
        // The finger's lift held on the pill (beginNoteDrag) was the morph's to carry: carried
        // home, the pill's own copy stayed, and it sat 77px up once the music pill no longer
        // swapped in under the finger to clear it (the user, 2026-11-18).
        } else if (had) player?.clearNudge()
        s.lead = null
        s.leadView?.alpha = 0f
        // The morph leaves the first card's text in the capsule: its own back at once, not a
        // pipeline run later (the summary popped in 0.15 s after it had landed, 2026-10-21).
        if (had) handler.post { if (spread == null || spread?.phase == SPREAD_OPEN) refresh() }
        val row = s.leadRow
        if (had && row != null && s.phase == SPREAD_CLOSING) {
            // Folded into the capsule: the cancelled morph gives the first card its alpha back while
            // the stack still lays it out above the capsule - it flashed there for 0.1 s (filmed
            // 2026-10-22). Hidden till the stack has put it away; a new spread's lead shows it.
            holdFolded(row)
            if (leadNumAlpha != 1f) runCatching {
                Xp.setObjectField(Xp.callMethod(row, "getInjector")!!, "numStateAlpha", leadNumAlpha)
                Xp.callMethod(row, "scheduleUpdateProperties")
            }
        } else row?.let(::showRow)
        leadNumAlpha = 1f
        s.leadRow = null
    }

    /** 0 at the islands' end, 1 at the cards'. */
    private fun spreadProgress(s: Spread, y: Int): Float {
        val span = (s.cardsY - s.islandsY).toFloat()
        if (kotlin.math.abs(span) < 1f) return if (s.phase == SPREAD_CLOSING) 0f else 1f
        return ((y - s.islandsY) / span).coerceIn(0f, 1f)
    }

    // A short native scroll must not finish the entire morph before a flick's finger lifts.
    private fun spreadOpeningSpan(s: Spread): Float =
        kotlin.math.abs(s.cardsY - s.islandsY).toFloat().let {
            if (colorOs()) it.coerceAtLeast(dp(NOTE_SPAN_MIN_DP * 2f).toFloat()) else it
        }

    /**
     * The music pill takes the seat only once the capsule has gone: let go into the list, or the
     * pile opened. Under the finger it is not yet known which, and on a light pull to the pile it
     * popped in before the capsule had become the pile's card (the user, 2026-11-18).
     */
    private fun seatSpreadRow(s: Spread) {
        val seats = s.rowSeats ?: return
        val music = s.phase == SPREAD_OPEN ||
            // To the pile: half way, once the capsule has mostly become its card; at the open it
            // came 0.6s after the let-go, too late (the user, 2026-11-18).
            s.phase == SPREAD_OPENING && s.letGo?.target == 1f && (!s.toStack || s.progress >= 0.5f)
        val big = if (music) MUSIC_ISLAND else seats.big
        if (selectedIsland == big) return
        val oldBig = selectedIsland
        val oldSmall = smallKey
        selectedIsland = big
        player?.clearNudge()
        refresh()
        startSwap(oldBig, oldSmall, intoSmall = big == seats.big,
            holdPill = big == seats.big, popIn = big == MUSIC_ISLAND, popOut = big == seats.big)
    }

    private fun applySpread(s: Spread, p: Float) {
        s.progress = p
        seatSpreadRow(s)
        for (item in s.items) {
            val m = item.morph
            if (m != null) {
                m.led(p)
                continue
            }
            // Out as its card from before: whole while the list opens, fading only as it folds.
            if (item.wasOut && s.phase != SPREAD_CLOSING) continue
            // No morph: its card fades in with the list, its place fades out, and back.
            item.native?.takeIf { it.isAttachedToWindow }?.let {
                if (kotlin.math.abs(it.transitionAlpha - p) > 0.002f) it.transitionAlpha = p
            }
            fadeSeat(item.seat, 1f - p)
        }
        // From the finger: the pull it set off with goes as the card comes out.
        if (colorOs()) {
            val held = s.finger?.takeIf { !it.ended }
            val back = s.nudgeBack
            // Once the list follows the finger (base set) the capsule's own lift stops growing:
            // both moving with the pull, it jumped up as the list came out (the user, 2026-10-25).
            if (held != null) s.leadNudge = if (!held.lift.isNaN()) held.lift
                else spreadRubber(if (held.base.isNaN()) held.pulled() else held.base)
            else if (back != null) {
                val now = android.os.SystemClock.uptimeMillis()
                back.step(if (s.nudgeLast == 0L) 1f / 120f else ((now - s.nudgeLast) / 1000f).coerceIn(0f, 0.05f))
                s.nudgeLast = now
                s.leadNudge = back.value
            }
        }
        // From the finger, opening only: the pull goes as the card comes out of the capsule. Kept
        // into the fold it lifted the landing capsule by the whole pull, 150px over its place.
        // The stack had no row laid out yet when the spread began (a pull right after a fold):
        // the capsule becomes the first card as soon as there is one. Without, the capsule
        // faded to an empty blurred glass while the row came up at its place in the list.
        if (colorOs() && s.lead == null && s.stackSeat == SEAT_BIG && s.phase != SPREAD_OPEN &&
            s.items.none { it.morph != null }) startSpreadLead(s, toCards = s.phase != SPREAD_CLOSING)
        val foldEnd = s.foldMorphEnd.takeIf { s.phase == SPREAD_CLOSING }
        s.footerFill = if (foldEnd != null) ColorOsSpreadGeometry.foldGather(p, foldEnd)
            else if (s.phase == SPREAD_OPENING && s.rearHandoff.scrolling) 1f else
            s.footerBottom?.takeUnless { s.openedFromPile }?.let { footer ->
            ColorOsSpreadGeometry.footerFill(s.home?.y ?: footer, footer,
                s.leadRow?.let { rowHeight(it) * it.scaleX } ?: 1f, p,
                s.lead?.nativeBoxY()?.takeIf { it >= 0 }?.toFloat()
                    ?: (footer - (s.leadRow?.let { rowHeight(it) * it.scaleX } ?: 1f)))
        } ?: p.coerceIn(0f, 1f)
        // The let-go's bounce past the card (ColorOS 17) moves the lead on, never grows it.
        val over = s.letGo?.takeIf { s.phase == SPREAD_OPENING }?.let { (it.value - 1f).coerceAtLeast(0f) } ?: 0f
        val travel = s.home?.y?.let { h -> s.lead?.nativeBoxY()?.takeIf { it >= 0 }?.let { kotlin.math.abs(h - it) } } ?: 0f
        val nudge = if (s.phase == SPREAD_CLOSING) 0f else s.leadNudge * (1f - p) + over * travel
        s.lead?.takeIf { it.active }?.led(
            if (foldEnd != null) ColorOsSpreadGeometry.foldLeadProgress(p, foldEnd) else p, nudge)
        if (colorOs()) colorOsSpread(s, p) else fadeSeat(s.stackSeat, 1f - p)
        poseSpreadMedia(s)
    }

    private fun poseSpreadMedia(s: Spread) {
        val media = s.media ?: return
        if (s.phase != SPREAD_OPENING && s.phase != SPREAD_CLOSING) return
        val native = media.native
        val parent = native.parent as? View ?: return
        parent.getLocationOnScreen(media.xy)
        val top = media.xy[1] - parent.scrollY + native.top + native.translationY
        val lead = s.lead?.containerBox()
        val closing = s.phase == SPREAD_CLOSING
        val height = rowHeight(native) * native.scaleY
        val gap = dp(8f).toFloat()
        if (closing && lead != null && media.closeOverlap == null) {
            // Keep the overlap the pull left (the card dragged over the notification) until the
            // player reaches its native seat, instead of snapping it back up.
            media.closeOverlap = ((media.closingFrom ?: top) + height + gap -
                lead.y).coerceAtLeast(0f)
        }
        media.dy = ColorOsSpreadGeometry.mediaTop(media.from,
            if (closing) media.closingFrom ?: top else top,
            if (closing) s.progress / media.closeAt else s.progress,
            lead?.y ?: Float.POSITIVE_INFINITY, height, gap,
            if (closing) media.closeOverlap ?: 0f else 0f) - top
        media.top = top + media.dy
        media.matrix.setTranslate(0f, media.dy)
        media.saved?.let { media.matrix.preConcat(it) }
        native.setAnimationMatrix(media.matrix)
    }

    private fun beginSpreadMediaFold(s: Spread) {
        val media = s.media ?: return
        val native = media.native
        val parent = native.parent as? View ?: return
        parent.getLocationOnScreen(media.xy)
        val drawnY = if (pinned?.get() === native) {
            val y = pinnedAt ?: pinY.value
            unpinCard()
            y
        } else native.translationY + media.dy
        media.closingFrom = media.xy[1] - parent.scrollY + native.top + drawnY
        media.closeAt = s.progress.coerceAtLeast(0.001f)
        media.closeOverlap = null
    }

    private fun releaseSpreadMedia(s: Spread) {
        s.media?.let {
            if (pinned?.get() === it.native) unpinCard()
            it.native.setAnimationMatrix(it.saved)
        }
        s.media = null
    }

    /** The stack's rows the ColorOS spread has drawn on (colorOsSpread), to be given back. */
    private val spreadCards = java.util.WeakHashMap<View, Boolean>()
    /** The blur each of them has now, so an unchanged one is not set again. */
    private val spreadBlurOf = java.util.WeakHashMap<View, Float>()
    /** Their own elevation before the pile put each under the one before it. */
    private val spreadZOf = java.util.WeakHashMap<View, Float>()
    /** Their own outline and clipToOutline before the blur clipped them to a rounded card. */
    private val spreadClipOf = java.util.WeakHashMap<View, Pair<android.view.ViewOutlineProvider?, Boolean>>()
    private val spreadMatrix = Matrix()
    private val spreadDrawn = android.graphics.RectF()
    private val spreadSrc = android.graphics.RectF()
    private val spreadDst = android.graphics.RectF()
    private var spreadLast = 0L
    /** The capsule going (1) as the list comes out of it, back (0) as it folds, with no lead. */
    private val spreadPillGone = Jelly(0.3f, 0.89f)

    private val spreadRear = java.util.WeakHashMap<View, ColorOsRearCardMotion>()
    private val spreadBackdrops = NotificationBackdropMorph()
    private val spreadOpeningViewport = java.util.Collections.newSetFromMap(java.util.WeakHashMap<View, Boolean>())
    /** The list open and the stack's own places read: the rear cards go to those from ours. */
    private val spreadReal = Jelly(SPREAD_HANDOFF_RESPONSE, 0.999f)
    /**
     * Toward our own pile (1) rather than the list (0): opened by a light pull, the cards end
     * behind the first one, peeking under it. HyperOS's pile (its STACK scroll) was the list cut
     * off by the screen's foot, three whole cards and the rest under the capsule (2026-10-25).
     */
    private val spreadPile = Jelly(0.35f, 0.9f)
    /** The row the capsule becomes: never a rear card, whatever its morph is doing. */
    private var spreadFront: WeakReference<View>? = null

    /**
     * ColorOS's list out of its capsule (CapsuleCardControl handleStackViewForCapsule and the
     * ExtStateAnimParams springs, read off ColorOS 16's SystemUI): the capsule becomes the first
     * card (its proxy, scale 1); the other cards wait behind the capsule, each cut to its size
     * times 0.85, 0.75, ... and blurred by 70, and open out to their places on springs of their
     * own. The capsule fades when nothing leads (no row to become).
     */
    private fun colorOsSpread(s: Spread, p: Float) {
        val now = android.os.SystemClock.uptimeMillis()
        val dt = if (spreadLast == 0L || now - spreadLast > 100) 1f / 120f else (now - spreadLast) / 1000f
        spreadLast = now
        val opening = s.phase != SPREAD_CLOSING
        val view = player
        val pill = s.home ?: view?.restBoxOnScreen()
        // On its own clock to its end, as ColorOS's capsule alpha (0.11, 0.3 out; 0.9 back): it
        // goes as soon as the list comes out of it, whatever the pull - on the pull it stood as
        // an empty glass under the cards all the way up.
        spreadPillGone.response = if (opening) 0.3f else 0.9f
        spreadPillGone.target = if (opening) 1f else 0f
        spreadPillGone.step(dt)
        val gone = spreadPillGone.value.coerceIn(0f, 1f)
        // The capsule morphing into the first card is that card; without a lead it fades.
        val led = s.lead?.active == true
        // Not while the rows are still coming: the capsule faded to a blurred glass under the
        // finger, then came back sharp and jumped as its morph took it (the user, 2026-10-25).
        if (!led && s.phase != SPREAD_WAIT) {
            val capsule = s.leadView
            if (capsule != null) capsule.alpha = 1f - gone else fadeSeat(s.stackSeat, 1f - gone)
            val blurMax = SPREAD_BLUR_PX * density() / COLOROS_DENSITY
            if (s.stackSeat == SEAT_BIG) (capsule ?: view)?.setContentBlur(gone * blurMax)
        }
        if (pill == null) return
        val skip = s.items.mapNotNull { it.native?.takeIf { _ -> it.morph != null } }.toHashSet()
        spreadFront?.get()?.let { skip += it }
        // Behind the first card wherever its morph has it: they come out from under it.
        val anchor = s.lead?.takeIf { led }?.containerBox() ?: pill
        // Keep following the lead's release spring too; jumping to its destination breaks rhythm.
        val target = if (s.footerBottom != null && (!s.openedFromPile || s.foldMorphEnd != null)) s.footerFill
            else if (opening) p else 0f
        spreadReal.target = 0f
        spreadPile.target = if (s.toStack) 1f else 0f
        if (s.phase == SPREAD_CLOSING && led) s.leadRow?.let(::keepLeadDrawn)
        spreadCardsTo(target, anchor, s.leadRow?.takeIf { led }, skip, if (opening) null else s.closeFrom,
            pill, opening, dt, p)
        // The first card blurred at most 0.3 of the rear cards' blur (more showed the row's square
        // bounds), gone on the capsule's clock as ColorOS's: on the pull's progress a slow pull
        // stayed blurred all the way up (the user, 2026-10-25).
        // No blur on the first card: a RenderEffect draws the row offscreen, and HyperOS's glass
        // behind it (a backdrop blur) went with it - the card turned see-through (the user, 2026-10-26).
    }

    /**
     * The list open: the rear cards finish on their springs, onto the stack's own places, and
     * are given back once there. True on the frame they are.
     */
    private fun settleRearCards(s: Spread): Boolean {
        if (spreadRear.isEmpty()) return false
        val now = android.os.SystemClock.uptimeMillis()
        val dt = if (spreadLast == 0L || now - spreadLast > 100) 1f / 120f else (now - spreadLast) / 1000f
        spreadLast = now
        val home = s.home ?: player?.restBoxOnScreen() ?: return false
        // The pile is ours to its end: handed to the stack, it was HyperOS's pile again.
        // Do not let the native layout replace a rear card with its full-size row before
        // its visible growth is finished. The lead finishing is not the rear cards finishing.
        // Not the rows the stack keeps hidden past its list's end: faded out, they never grow,
        // the hand-off never started and the cards were given back unscaled - the native pile
        // then pulled them together in one frame (probe + the user's recording, 2026-10-26).
        val grown = spreadRear.entries.all { (row, card) ->
            row.visibility != View.VISIBLE || row in MiniPlayerRuntime.stackWantsHidden ||
                row.transitionAlpha < 0.01f || card.revealedSize >= SPREAD_HANDOFF_FROM
        }
        spreadReal.target = s.rearHandoff.target(piled = s.toStack, grown = grown)
        spreadPile.target = if (s.toStack) 1f else 0f
        val skip = HashSet<View>()
        val front = spreadFront?.get()?.takeIf { it.isAttachedToWindow }
        front?.let { skip += it }
        // Off the first card where the stack has it now, as the opening had them off its morph:
        // off the capsule they dropped to its place for a frame (recording 2026-10-25).
        // As drawn, through its own transform: the stack scales its pile's rows, and off its
        // unscaled box the pile's cards hung 80px under the first one (recording 2026-10-26).
        val anchor = front?.let { row ->
            val xy = IntArray(2)
            (row.parent as? View)?.getLocationOnScreen(xy)
            val r = android.graphics.RectF(0f, 0f, row.width.toFloat(), rowHeight(row))
            row.matrix.mapRect(r)
            CoverMorphMotion.Box(xy[0] + row.left + r.left, xy[1] + row.top + r.top, r.width(), r.height())
        } ?: home
        // Given back only once on the stack's own shape, never part way.
        val rest = s.rearHandoff.canReturnToNative(
            cardsRest = spreadCardsTo(1f, anchor, front, skip, null, home, true, dt),
            mix = spreadReal.value, piled = s.toStack, busy = NumState.busy())
        if (rest) settleColorOsSpread(opened = true)
        return rest
    }

    /**
     * The cards behind the first one, each on its springs toward [target] (1 their places, 0 the
     * capsule). ColorOS's capsule state (handleStackViewForCapsule): each card cut - not scaled -
     * to the capsule's size times 0.85, 0.75, ... (getStackViewScaleInCapsuleState), corner the
     * capsule's half height (setAnimationCornerRadius itemHeight/2), blurred by 70, centred on
     * the capsule and so hidden behind it. Its place in the list is under the first card: off
     * [anchor] - the first card as the morph draws it, else the capsule - by its offset from
     * [lead] in the list as the fold found it ([closeFrom]) or as worked out from the rows'
     * heights; the list open, the stack's own places (spreadReal). Each later card responds a
     * little slower out; folding, their geometry shares the lead's response so none trails it.
     * True once every card is at rest at its end.
     */
    private fun spreadCardsTo(target: Float, anchor: CoverMorphMotion.Box, lead: View?, morphing: Set<View>,
                              closeFrom: Map<View, FloatArray>?, home: CoverMorphMotion.Box, opening: Boolean,
                              dt: Float, progress: Float = target): Boolean {
        val stack = notificationStack() ?: return true
        // Every row's parent is the stack: its place read once a frame, not twice a row.
        val xy = spreadXy
        stack.getLocationOnScreen(xy)
        fun screenTop(row: View): Float = xy[1] + row.top + row.translationY
        val rows = ArrayList<View>()
        // Every row of the list in its order, the morphing ones too: their room counts in it.
        val all = ArrayList<View>()
        val openingPull = opening && spread?.phase == SPREAD_OPENING
        val remainingScroll = spread?.let { it.cardsY - (NumState.position() ?: it.islandsY) }?.toFloat() ?: 0f
        val viewportHeight = stack.resources.displayMetrics.heightPixels.toFloat()
        // Bound the work when retaining cards that the native stack hides during a fold.
        var showBudget = SPREAD_SHOW_PER_FRAME
        for (i in 0 until stack.childCount) {
            val row = stack.getChildAt(i)
            if (!row.javaClass.name.endsWith("ExpandableNotificationRow")) continue
            // Native NUMBER/STACK visibility is not the opening list's viewport. Prepare only
            // rows whose unstacked destination fits the screen, before they first draw there.
            if (openingPull && row.height > 0 && (row !in hiddenRows || row in foldHidden) &&
                ColorOsNotificationMotion.entersViewport(screenTop(row),
                    spreadHeightOf(row, intrinsic = false), remainingScroll, viewportHeight)) {
                spreadOpeningViewport += row
                unholdFolded(row)
                if (row.visibility == View.INVISIBLE && showBudget-- > 0) {
                    row.transitionAlpha = 0f
                    MiniPlayerRuntime.showSpreadRow(row)
                    keepSpreadShown(stack)
                }
            }
            // Opening must respect the native list's viewport. Forcing its hidden rows visible
            // exposed extra notifications at the foot, then removed them at the hand-off.
            // Only retain an already animated card while folding it back into the capsule.
            if (!opening && row in spreadRear && row.visibility == View.INVISIBLE &&
                row.height > 0 && row !in hiddenRows && showBudget-- > 0) {
                MiniPlayerRuntime.showSpreadRow(row)
                keepSpreadShown(stack)
            }
            // Its room in the list counts whether shown yet or not: counted only once shown, the
            // ones still waiting their turn were left out, the later cards placed right under
            // the last shown - at the list's foot, under it (after a wake from AOD, when the
            // places from the last opening are gone, 2026-10-26).
            if (row.height > 0 && (row.visibility == View.VISIBLE || row.visibility == View.INVISIBLE && row !in hiddenRows)) all += row
            if (row in morphing) continue
            if (row.visibility != View.VISIBLE || row.height <= 0) {
                // Not laid out yet: kept unseen till a frame here places it. Shown by the stack's
                // layout first, it was drawn whole at its list place for a frame (LSPosed's
                // notifications flashing on the pull, the user, 2026-10-25).
                if (row !in hiddenRows && row.transitionAlpha != 0f) row.transitionAlpha = 0f
                spreadCards[row] = true
                continue
            }
            unholdFolded(row)
            rows += row
        }
        val tops = rows.associateWith(::screenTop)
        val footerFold = !opening && spread?.foldMorphEnd != null
        val footer = spread?.takeUnless { it.openedFromPile && !footerFold }?.footerBottom
        // Each row's place in the list: as the fold found it, else worked out from the rows'
        // own heights and the list's gap. Read off the stack while it opens, it was its folded
        // pile's, and the cards came out above the capsule (recording 2026-10-25).
        val listY = HashMap<View, Float>()
        var y = 0f
        for (row in all) {
            val known = listPlaceOf[row]
            listY[row] = closeFrom?.get(row)?.get(1) ?: known ?: y
            // A group's intrinsic height is all of it expanded (9466px measured): the list
            // shows it collapsed, and every card after it went off the screen (the fifth on).
            y = (known ?: y) + spreadHeightOf(row, intrinsic = footer == null).coerceAtMost(dp(LIST_ROW_MAX_DP).toFloat()) + listGap
        }
        val listTop = { row: View -> listY[row] ?: tops[row] ?: screenTop(row) }
        // In the stack's own order, which is the list's: by their places, one remembered and
        // the next worked out could swap, and a card coming in late took the first one's springs.
        val ordered = rows
        val ref = lead?.let(listTop) ?: ordered.firstOrNull()?.let(listTop) ?: return true
        val leadH = lead?.let { spreadHeightOf(it, intrinsic = opening && footer == null) * if (footer != null) it.scaleX else 1f } ?: anchor.h
        val nativeLeadCenter = lead?.let { row ->
            spreadSrc.set(0f, 0f, row.width.toFloat(), spreadHeightOf(row, intrinsic = false))
            row.matrix.mapRect(spreadSrc)
            xy[1] + row.top + spreadSrc.centerY()
        }
        spreadReal.step(dt)
        spreadPile.step(dt)
        MiniPlayerRuntime.spreadLateRow = if (opening && spreadReal.value > 0f) lateRowHider else null
        // The captured list places own the fold; native layout is already piling underneath.
        val real = if (opening) ColorOsSpreadGeometry.handoffMix(spreadReal.value) else 0f
        val pile = spreadPile.value.coerceIn(0f, 1f)
        var rest = spreadReal.nearRest() && spreadPile.nearRest()
        // The foot of the card drawn before this one, the first card's to begin with.
        var coverFoot = anchor.y + anchor.h
        val screenH = stack.resources.displayMetrics.heightPixels.toFloat()
        // The folded pill fits between the shortcuts; an emerging wide card must clear their top.
        val footBottom = footer ?: if (opening) ColorOsSpreadGeometry.footBottom(
            home.y, home.h, dp(8f).toFloat(), progress) else home.y + home.h
        for ((i, row) in ordered.withIndex()) {
            // A second upward gesture belongs to native scrolling. Rows newly entering its
            // viewport must not wait hidden for the opening springs or the fling to stop.
            if (opening && row !in spreadRear && spread?.rearHandoff?.scrolling == true) {
                showScrolledRow(row)
                continue
            }
            val w = row.width.toFloat()
            // Its drawn height: HyperOS lays rows out far taller than it draws them.
            val h = spreadHeightOf(row, intrinsic = false)
            // The row as the stack draws it, through its own transform: at the list's foot HyperOS
            // scales and tucks its rows into a pile (NotificationStackingCalculator). Ending on its
            // unscaled place, the cards stood whole there and jumped into that pile once given back.
            spreadDrawn.set(0f, 0f, w, h)
            row.matrix.mapRect(spreadDrawn)
            spreadDrawn.offset(xy[0] + row.left.toFloat(), xy[1] + row.top.toFloat())
            // Shown by the stack once its own places have taken over: left to it. Taken on then,
            // our window lifted its pile clip and the card stood whole under the list for a few
            // frames before folding back in (the user's recording, 2026-10-26).
            if (row !in spreadRear && opening && real > 0f && spread?.openedFromPile != true) {
                // Kept out of sight while the stack's own scroll still runs: after a fast fling
                // its foot pile passes through other rows on the way (/1cc/ for ~0.25s, then the
                // card it settles on - the user's recordings, 2026-10-26).
                hideLateRow(row)
                continue
            }
            val card = spreadRear.getOrPut(row) {
                // A fling may already request target=1 before the native row becomes visible.
                // Starting at that destination skipped its entire growth animation. Each new
                // opening row starts small, even if the preceding row has already finished.
                // Past the hand-off, newly visible bottom rows belong to native layout already.
                // Replaying their small pose here pulled the bottom of the list backwards.
                val joiningFromPile = opening && spread?.openedFromPile == true
                ColorOsRearCardMotion(startedOpen = (!opening && closeFrom?.containsKey(row) == true) ||
                    (opening && !joiningFromPile && spread?.rearHandoff?.started == true),
                    growIntoNative = joiningFromPile || row in spreadOpeningViewport)
            }
            val k = i.toFloat()
            // A small, bounded delay keeps the column together, even with many notifications.
            val response = if (opening) ColorOsSpreadGeometry.widthResponse(i) * (if (footer != null) 1.2f else 1f)
                else SPREAD_ROW_RESPONSE
            card.place.response = if (opening) ColorOsSpreadGeometry.positionResponse(i)
                else SPREAD_ROW_RESPONSE
            card.width.response = response; card.height.response = response
            card.blur.response = if (opening) 0.3f else 0.4f
            card.alpha.response = if (opening) 0.16f else 0.3f
            // Sharp on their own clock as soon as the list comes out, as ColorOS's (alpha and blur
            // 0.11, 0.3): on the pull they stayed a blurred heap all the way up (the user, 2026-10-25).
            // Their corners too, now that they show: the capsule's round ends on a small card read as pills.
            // Closing keeps the card legible; only the last part of the shared fold hides it.
            val rowProgress = if (footer != null) ColorOsSpreadGeometry.footerRowProgress(target, i) else target
            card.step(rowProgress, opening, dt)
            // A newly revealed pile row has its own growth clock. The column's hand-off may
            // already be nearly over; inheriting it would draw this row full size immediately.
            val real = card.nativeMix(real)
            val growth = if (opening && footer != null) card.footerGrowth(rowProgress) else rowProgress
            val shapeMix = card.nativeMix(real, growth.takeIf { footer != null && !footerFold })
            // Near enough is given back: waiting out the springs' last pixel held the cards ours
            // for most of a second after the list stood still (the user's recording, 2026-10-26).
            if (card.all.any { !it.nearRest(0.02f) }) rest = false
            val scale = (SPREAD_FIRST_SCALE - SPREAD_SCALE_STEP * k).coerceAtLeast(SPREAD_SCALE_MIN)
            val fold = (if (footer != null) rowProgress else progress).coerceIn(0f, 1f)
            // Let the small natural overshoot settle instead of abruptly stopping at 100%.
            val qp = if (footer != null) rowProgress else if (opening) card.place.value.coerceIn(0f, 1.02f)
                else minOf(card.place.value.coerceAtLeast(0f), fold)
            // In the pile, as HyperOS's own (NotificationStackingCalculator at rest): the second
            // card at 0.934 its foot 32dp under the first's (notif_stacking_height_1), the third
            // at 0.85 another 12dp down (notif_stacking_height_2), the rest hidden behind them.
            val pileScale = if (i == 0) PILE_SCALE_1 else PILE_SCALE_2
            val pileW = w * pileScale
            val pileH = h * pileScale
            val pileFoot = dp(PILE_HEIGHT_1_DP) + if (i == 0) 0 else dp(PILE_HEIGHT_2_DP)
            val pileOff = anchor.h / 2f + pileFoot - pileH / 2f
            val qw = if (footer != null) growth else if (opening) card.revealedSize else card.width.value.coerceIn(0f, fold)
            val qh = card.height.value.coerceIn(0f, if (opening) 1f else fold)
            val foldedW = (if (footer != null) w else home.w) * scale
            val foldedH = (if (footer != null) h else home.h) * scale
            var winW = lerp(foldedW, lerp(w, pileW, pile), qw)
            var winH = if (opening || footer != null) ColorOsSpreadGeometry.windowHeight(foldedW,
                foldedH, lerp(w, pileW, pile), lerp(h, pileH, pile), winW)
                else lerp(home.h * scale, lerp(h, pileH, pile), qh)
            val from = closeFrom?.get(row)?.takeIf { footerFold && it.size >= 4 }
            if (from != null) {
                winW = from[2] * lerp(scale, 1f, qw)
                winH = from[3] * (winW / from[2])
            }
            // Off the first card as drawn, by its offset in the list growing with the progress:
            // lerped toward its list place on its own it fell behind the first card.
            // Keep the same spacing curve on reversal, carried by the live lead on both legs.
            val offset = lerp(listTop(row) - ref + h / 2f - leadH / 2f, pileOff, pile)
            val ours = if (footer != null) lerp(footer + winH / 2f, anchor.cy() + offset, qp)
                else anchor.cy() + qp * offset
            val cx = if (footer != null) spreadDrawn.centerX() else if (opening) lerp(home.cx(), spreadDrawn.centerX(), qp) else anchor.cx() +
                qp * ((closeFrom?.get(row)?.get(0) ?: spreadDrawn.centerX()) -
                    (lead?.let { closeFrom?.get(it)?.get(0) } ?: anchor.cx()))
            var cy = lerp(ours, spreadDrawn.centerY(), real)
            if (opening && footer != null && nativeLeadCenter != null)
                cy = anchor.cy() + spreadDrawn.centerY() - nativeLeadCenter
            if (from != null) {
                val front = lead?.let { closeFrom?.get(it) }
                if (front != null) cy = anchor.cy() + qp * (from[1] + from[3] / 2f - front[1] - front[3] / 2f)
            }
            // Never below the capsule: ColorOS's list grows up out of it, the cards that do not
            // fit yet gathered at its foot, each narrower and peeking a little lower. Ours hung
            // under the capsule as a heap down to the screen's edge (the user, 2026-10-25). Let go
            // as the stack's own places take over (real). Eased in by how far below it would be,
            // not by a step: counted in at a line, each card crossing it jumped in width and
            // moved every card after it a peek lower - a stutter on a slow pull (2026-10-25).
            // The deepest at the capsule's own foot, never below it (the user, 2026-10-26).
            val span = dp(FOOT_SPAN_DP).toFloat()
            val over = cy + winH / 2f - (footBottom - span)
            var footHidden = 0f
            if (over > 0f && footer == null) {
                val t = 1f - kotlin.math.exp(-over / span)
                val narrow = 1f - FOOT_NARROW * ColorOsSpreadGeometry.footNarrowing(t)
                val footW = winW * narrow
                val footH = winH * narrow
                val footCy = footBottom - span + span * t - footH / 2f
                // Not the pile's: its second card stands whole under the first.
                val free = maxOf(real, pile)
                winW = lerp(footW, winW, free)
                winH = lerp(footH, winH, free)
                cy = lerp(footCy, cy, free)
                footHidden = MiniCardMorph.smooth(0.8f, 0.95f, t) * (1f - free)
            }
            // Never wider than the first card at its place in the pile: folding, the first card
            // shrinks with its morph ahead of the rear cards' springs, and they swelled out past
            // it for a moment (the user's recording, 2026-10-26).
            val capW = if (opening) ColorOsNotificationMotion.rearWidthLimit(anchor.w, scale, qp)
                else anchor.w * lerp(1f, pileScale, pile)
            if (!opening && winW > capW) {
                winH *= capW / winW
                winW = capW
            }
            if (opening) cy = maxOf(cy, anchor.y + winH / 2f)
            winW = lerp(winW, spreadDrawn.width(), shapeMix)
            winH = lerp(winH, spreadDrawn.height(), shapeMix)
            if (footer != null) {
                val top = cy - winH / 2f
                val routeW = ColorOsSpreadGeometry.routeWidth(home.y, home.w,
                    from?.get(1) ?: spreadDrawn.top, from?.get(2) ?: spreadDrawn.width(), top,
                    spread?.notificationCount ?: 0)
                if (winW > routeW) {
                    winH *= routeW / winW
                    winW = routeW
                    cy = top + winH / 2f
                }
            }
            // Native shape blending must not widen rear cards past the still-growing lead.
            if (opening && winW > capW) {
                val top = cy - winH / 2f
                winH *= capW / winW
                winW = capW
                cy = top + winH / 2f
            }
            // Each under the one before it: the stack draws its later rows over the earlier.
            if (row !in spreadZOf) spreadZOf[row] = row.elevation
            // Below every row's own: HyperOS raises its later rows, and a late one came out over the card above.
            // By elevation, which HyperOS leaves alone: its translationZ it sets back every frame,
            // and each set rebuilt the row's outline twice a frame (simpleperf, 2026-10-26).
            val z = -(i + 1).toFloat() - 100f - row.translationZ
            if (kotlin.math.abs(row.elevation - z) > 0.01f) row.elevation = z
            // The window: the row's top part, centred across, put on (cx, cy) through the row's
            // own transform - the stack scales its rows as it piles them (recording 2026-10-25).
            clipSpreadRow(row)
            // The background is clipped, not scaled with its content. ColorOS derives its
            // clipped height from the width and centres the separately scaled content in it
            // (OplusExpandableViewExImpl.updateContentScaleAndTranslationY).
            val fit = lerp(1f, spreadDrawn.width() / w, shapeMix).coerceAtLeast(0.01f)
            val lw = winW / fit
            val lh = (winH / fit).coerceIn(1f, maxOf(1f, row.height.toFloat()))
            val l = (w - lw) / 2f
            scaleSpreadContent(row, (lw / w).coerceIn(0.01f, 1f), lh, h)
            // The corner shrinks with the card; a fixed radius turns a short row into a stadium.
            val cardR = (spreadRadiusOf[row] ?: 0f) * minOf(fit, winH / h.coerceAtLeast(1f))
            val r = lerp(home.h * scale / 2f, cardR, card.corner.value.coerceIn(0f, 1f))
                .coerceAtMost(winH / 2f) / fit
            // In the pile, cut where the card before it covers it, by HyperOS's own clip of its
            // stacked rows (setClipTopAmount, which NotificationRowStackingInfo.clipAmount feeds):
            // drawn whole, the third card's words showed through the second's glass. Cut by our
            // outline instead, its rounded top pinched in, and as a path the glass went clear.
            val cut = ((coverFoot - (cy - winH / 2f)) * pile).coerceIn(0f, maxOf(0f, winH - 1f))
            coverFoot = cy + winH / 2f
            if (!clipSpreadAmounts(row, (cut / fit).roundToInt(), shapeMix, dt)) rest = false
            val nativeHeight = (lh - (MiniPlayerRuntime.spreadNativeClips[row]?.bottomAmount ?: 0)).coerceAtLeast(0f)
            // Native geometry can still cross the shortcuts while its own pile clipping catches up.
            val clippedHeight = if (opening || footer != null) ColorOsSpreadGeometry.clipHeightAtFoot(
                nativeHeight, cy - winH / 2f, fit, footBottom) else nativeHeight
            val win = spreadWindowOf.getOrPut(row) { FloatArray(5) }
            if (win[0] != l || win[3] != clippedHeight || win[4] != r) {
                win[0] = l; win[1] = 0f; win[2] = l + lw; win[3] = clippedHeight; win[4] = r
                row.invalidateOutline()
            }
            spreadSrc.set(l, 0f, l + lw, lh)
            row.matrix.mapRect(spreadSrc)
            val ox = xy[0] + row.left
            val oy = xy[1] + row.top
            spreadDst.set(cx - winW / 2f - ox, cy - winH / 2f - oy, cx + winW / 2f - ox, cy + winH / 2f - oy)
            spreadMatrix.setRectToRect(spreadSrc, spreadDst, Matrix.ScaleToFit.FILL)
            // Unchanged, not set again: the pile held still redrew the lock screen every frame.
            if (row.animationMatrix != spreadMatrix) row.setAnimationMatrix(spreadMatrix)
            // Behind the capsule's glass they showed through it (the user, 2026-10-21): gone in
            // the last of the way, tucked in behind it.
            if (row !in hiddenRows) {
                val visible = if (opening) 1f else MiniCardMorph.smooth(SPREAD_FADE_END, SPREAD_FADE_FROM, fold)
                // One the stack still hides (shown only for the spread) goes as its own places
                // take over: there it sits past the list's end - after a wake from AOD at the
                // screen's foot, where it flashed under the list (the user, 2026-10-26).
                // Told by the stack itself: it keeps asking to hide them (held back by our hook).
                val pastEnd = row in spreadForced && row in MiniPlayerRuntime.stackWantsHidden
                if (pastEnd) spreadPastEnd[row] = true else spreadPastEnd.remove(row)
                // Opening, not at all: since the hand-off runs from the start, a row past the end
                // (kept shown from a fold) stood over the third card while it faded with it -
                // /1cc/ for a third of a second (the user's recording, 2026-10-26).
                val handedBack = ColorOsNotificationMotion.retainedVisibility(
                    pastEnd, row in spreadOpeningViewport, opening, real)
                val a = MiniCardMorph.smooth(0f, 1f, card.alpha.value) * visible *
                    (if (footerFold && target <= 0f) 0f else 1f) *
                    (if (i < 2) 1f else 1f - pile) * (1f - footHidden) * handedBack *
                    (MiniPlayerRuntime.spreadNativeClips[row]?.visibilityAmount ?: 1f)
                if (kotlin.math.abs(row.transitionAlpha - a) > 0.002f) row.transitionAlpha = a
            }
            spreadBackdrops.apply(row, l, 0f, lw, clippedHeight, r,
                if (clippedHeight > 0f) row.transitionAlpha else 0f)
            // Unseen (faded out, or off the screen): no blur layer for it. Each blurred row is an
            // offscreen pass a frame, and ten of them kept the render thread past 8ms at 120Hz.
            // All visible emerging cards receive the same content-only focus curve. Hidden
            // and offscreen cards need no blur pass; their native glass remains in the window.
            val seen = row.transitionAlpha > 0.01f &&
                cy + winH / 2f > 0f && cy - winH / 2f < screenH
            // Blurred while small, behind the capsule, as ColorOS's (blur 70 in the capsule
            // state), clear by the time it is full size: prettier, and a small layer is cheap.
            val small = if (opening) ColorOsNotificationMotion.blurRemaining(qw)
                else 1f - MiniCardMorph.smooth(0.25f, 0.95f, winW / w)
            val closingBlur = if (opening) 0f else
                (1f - MiniCardMorph.smooth(SPREAD_FADE_END, SPREAD_BLUR_FROM, fold)) * SPREAD_FOLD_BLUR
            val contentScale = (winW / w).coerceAtLeast(0.1f)
            blurSpreadRow(row, if (seen) spreadBlurRadius(
                (if (opening) small else maxOf(small * SPREAD_SMALL_BLUR, closingBlur * small)) / contentScale) else 0f)
            spreadCards[row] = true
        }
        return rest
    }

    /** Rows the stack showed during the hand-off: unseen till it is over, then faded in. */
    private val spreadLate = java.util.Collections.newSetFromMap(java.util.WeakHashMap<View, Boolean>())
    private val lateRowHider: (View) -> Unit = ::hideLateRow

    private fun hideLateRow(row: View) {
        if (row in spreadRear || row in hiddenRows) return
        if (spread?.rearHandoff?.scrolling == true) {
            showScrolledRow(row)
            return
        }
        // The second pull deliberately reveals more rows. spreadCardsTo gives each its own
        // growth on this frame, instead of withholding it until every other spring settles.
        if (spread?.openedFromPile == true) return
        if (row.transitionAlpha != 0f) row.transitionAlpha = 0f
        spreadLate += row
    }

    /** A viewport entry during user scrolling keeps the native row's geometry and clipping. */
    private fun showScrolledRow(row: View) {
        if (row in spreadRear || row in hiddenRows) return
        spreadLate.remove(row)
        // Older rear cards still have negative elevations until their hand-off finishes.
        // A native viewport entry at elevation 0 otherwise draws over that whole column on
        // reversal (Reddit over the screen-recorder card), then vanishes when native order returns.
        if (spreadRear.isNotEmpty()) {
            if (row !in spreadZOf) spreadZOf[row] = row.elevation
            val z = -(spreadRear.size + 1f) - 100f - row.translationZ
            if (kotlin.math.abs(row.elevation - z) > 0.01f) row.elevation = z
        }
        if (row.transitionAlpha != 1f) row.transitionAlpha = 1f
    }

    /** Rows past the stack's pile shown for the spread (spreadCardsTo), hidden again on a fold. */
    private val spreadForced get() = MiniPlayerRuntime.spreadForced

    private class SpreadContent(val view: View) {
        val matrix = view.animationMatrix?.let(::Matrix)
    }
    private val spreadContent = java.util.WeakHashMap<View, List<SpreadContent>>()
    private val spreadContentMatrix = Matrix()

    private fun scaleSpreadContent(row: View, scale: Float, height: Float, contentHeight: Float) {
        val contents = spreadContent.getOrPut(row) {
            val group = row as? ViewGroup
            if (group == null) emptyList() else (0 until group.childCount).map(group::getChildAt)
                .filter { child ->
                    child is ViewGroup && !child.javaClass.name.let { name ->
                        name.contains("Background") || name.contains("Blur") || name.contains("Shadow")
                    }
                }.map(::SpreadContent)
        }
        val top = ColorOsSpreadGeometry.contentTop(height, contentHeight, scale)
        for (saved in contents) {
            val child = saved.view
            spreadContentMatrix.setScale(scale, scale, row.width / 2f - child.left, 0f)
            spreadContentMatrix.postTranslate(0f, top - child.top * (1f - scale))
            saved.matrix?.let { spreadContentMatrix.preConcat(it) }
            if (child.animationMatrix != spreadContentMatrix) child.setAnimationMatrix(spreadContentMatrix)
        }
    }
    private var spreadShownStack: WeakReference<ViewGroup>? = null

    /** Each draw: the stack's layout put them back INVISIBLE, shown again before it is drawn. */
    private val spreadKeepShown = android.view.ViewTreeObserver.OnPreDrawListener {
        for (row in spreadForced.keys) if (row.visibility == View.INVISIBLE) MiniPlayerRuntime.showSpreadRow(row)
        // Native animations update rows after Choreographer; pose them last on both legs.
        val s = spread
        // applySpread poses the media card too; only otherwise is it posed here.
        if (s != null && s.phase == SPREAD_CLOSING && s.foldMorphEnd != null)
            applySpread(s, s.fold?.value?.coerceAtLeast(-0.05f) ?: s.progress)
        else if (s != null && s.phase == SPREAD_OPENING && s.footerBottom != null && s.items.isEmpty())
            applySpread(s, s.progress)
        else if (s?.media != null) poseSpreadMedia(s)
        true
    }

    private fun keepSpreadShown(stack: ViewGroup) {
        if (spreadShownStack?.get() === stack) return
        spreadShownStack?.get()?.viewTreeObserver?.removeOnPreDrawListener(spreadKeepShown)
        stack.viewTreeObserver.addOnPreDrawListener(spreadKeepShown)
        spreadShownStack = WeakReference(stack)
    }

    /** The stack's rows as drawn, for `op mini`: what our spread may have left on them. */
    private fun describeStackRows(): String {
        val stack = notificationStack() ?: return "rows: none "
        return "rows: " + (0 until stack.childCount).map(stack::getChildAt)
            .filter { it.javaClass.name.endsWith("ExpandableNotificationRow") }.take(9).joinToString(" ") { r ->
                // Read only on the explicit probe, never during drawing: a newly bound row can
                // carry a different native glass/tint from the rows already in the list.
                fun field(owner: Any?, name: String) = owner?.let {
                    runCatching { Xp.getObjectField(it, name) }.getOrNull()
                }
                fun call(owner: Any?, name: String) = owner?.let {
                    runCatching { Xp.callMethod(it, name) }.getOrNull()
                }
                val bg = field(r, "mBackgroundNormal")
                val injector = call(r, "getInjector")
                val vm = field(injector, "viewModel")
                val hun = call(field(vm, "headUpState"), "getValue")
                val tint = (field(r, "mCurrentBackgroundTint") as? Number)?.toInt()?.toUInt()?.toString(16)
                val material = listOf("getMiViewBlurMode", "getMiBackgroundBlurMode", "getMiBackgroundBlurRadius",
                    "getMiViewMaterialType").joinToString("/") { call(bg, it)?.toString() ?: "?" }
                "[${rowKey(r)?.substringAfter('|')?.substringBefore('|')?.takeLast(6)} v=${r.visibility} a=${"%.2f".format(r.alpha)}" +
                    " ta=${"%.2f".format(r.transitionAlpha)} el=${r.elevation.toInt()} tz=${r.translationZ.toInt()}" +
                    " op=${r.outlineProvider?.javaClass?.simpleName} clip=${r.clipToOutline} am=${r.animationMatrix != null}" +
                    " ours=${r in spreadCards}/${r in spreadForced}/${r in foldHidden}/${r in hiddenRows}" +
                    " bg=$tint/$material hun=$hun mat=${NativeNotificationMaterial.describe(r)}]"
            } + " "
    }

    /** Rows shown for the spread that the stack places past the list's end: hidden as it hands them back. */
    private val spreadPastEnd = java.util.WeakHashMap<View, Boolean>()

    /** A row's height in the list, whatever the stack draws of it now. */
    private fun intrinsicHeight(row: View): Float =
        runCatching { (Xp.callMethod(row, "getIntrinsicHeight") as Number).toFloat() }.getOrNull()
            ?.takeIf { it > 0f } ?: rowHeight(row)

    /** The space between two cards of the list, as last measured open (measureListGap). */
    private var listGap = 0f
        get() = if (field > 0f) field else dp(12f).toFloat()

    /** The list open: the gap between its first two cards, for the next opening's places. */
    private fun measureListGap() {
        val stack = notificationStack() ?: return
        val xy = IntArray(2)
        val rows = (0 until stack.childCount).map(stack::getChildAt).filter {
            it.javaClass.name.endsWith("ExpandableNotificationRow") && it.visibility == View.VISIBLE && it.height > 0
        }.map { row ->
            (row.parent as? View)?.getLocationOnScreen(xy)
            row to xy[1] + row.top + row.translationY
        }.sortedBy { it.second }
        if (rows.size < 2) return
        val gap = rows[1].second - rows[0].second - rowHeight(rows[0].first)
        if (gap in 0f..dp(40f).toFloat()) listGap = gap
        Main.notificationRowRadius(rows[0].first).takeIf { it > 0f && it < rowHeight(rows[0].first) / 3f }
            ?.let { listRowRadius = it }
        // Every card's place below the first, for the next opening: the stack has them in its
        // pile while it opens, and worked out from heights the fifth card on went astray.
        listPlaceOf.clear()
        for ((row, top) in rows) listPlaceOf[row] = top - rows[0].second
    }

    /**
     * A card's corner in the open list, measured there (measureListGap). Read off a row in the
     * stack's pile it was the pile's 128-188px on a 234px card, and the capsule became a stadium
     * of a card (probe, 2026-10-26).
     */
    private var listRowRadius = 0f

    private fun cardRadius(row: View): Float =
        if (listRowRadius > 0f) listRowRadius else minOf(Main.notificationRowRadius(row), dp(24f).toFloat())

    /** Each card's place in the last open list, below its first card. */
    private val listPlaceOf = java.util.WeakHashMap<View, Float>()

    /** Each rear card's window this frame, in its own coordinates: left, top, right, bottom, corner. */
    private val spreadWindowOf = java.util.WeakHashMap<View, FloatArray>()
    /** Each clipped row's own corner, read before its outline was ours. */
    private val spreadRadiusOf = java.util.WeakHashMap<View, Float>()

    /** A rear card's window while it has one; else the row as drawn, rounded (the blur's clip). */
    private val spreadOutline = object : android.view.ViewOutlineProvider() {
        override fun getOutline(v: View, o: android.graphics.Outline) {
            val win = spreadWindowOf[v]
            if (win != null) {
                o.setRoundRect(win[0].roundToInt(), win[1].roundToInt(), win[2].roundToInt(), win[3].roundToInt(), win[4])
                return
            }
            // The row's drawn height, not its view's: HyperOS's rows are laid out far taller.
            o.setRoundRect(0, 0, v.width, rowHeight(v).roundToInt().coerceIn(1, maxOf(1, v.height)), spreadRadiusOf[v] ?: 0f)
        }
    }

    private val spreadXy = IntArray(2)
    /** Each row's drawn and list heights for this spread: read by reflection once, not a frame. */
    private val spreadHeights = java.util.WeakHashMap<View, FloatArray>()

    private fun spreadHeightOf(row: View, intrinsic: Boolean): Float {
        val hs = spreadHeights.getOrPut(row) { floatArrayOf(rowHeight(row), intrinsicHeight(row)) }
        return if (intrinsic) hs[1] else hs[0]
    }

    private fun clipSpreadAmounts(row: View, amount: Int, handoff: Float, dt: Float): Boolean {
        val state = MiniPlayerRuntime.spreadNativeClips[row] ?: return true
        // A suppressed INVISIBLE leaves the actual view visible. Read the native destination
        // state as well, so a subsequent native show need not call setVisibility again.
        val hidden = spreadRowStates[row]?.let { native ->
            runCatching { Xp.getObjectField(native, "hidden") as Boolean }.getOrNull()
        }
        val stackedHidden = spreadRowInjectors[row]?.let { injector ->
            runCatching { Xp.getObjectField(injector, "shouldHideDueToStacking") as Boolean }.getOrNull()
        }
        if (hidden != null || stackedHidden != null) state.nativeVisible = hidden != true && stackedHidden != true
        state.step(amount, handoff, dt)
        MiniPlayerRuntime.spreadWritingClip = true
        try {
            if (state.appliedTop != state.topAmount) {
                Xp.callMethod(row, "setClipTopAmount", state.topAmount)
                state.appliedTop = state.topAmount
            }
            if (state.appliedBottom != state.bottomAmount) {
                Xp.callMethod(row, "setClipBottomAmount", state.bottomAmount)
                state.appliedBottom = state.bottomAmount
            }
        } finally { MiniPlayerRuntime.spreadWritingClip = false }
        return state.settled()
    }

    private fun clipSpreadRow(row: View) {
        if (row in spreadClipOf) return
        // A retained row can outlive native AOD/material updates while the capsule owns it.
        // Reapply the actual OEM effect before borrowing its outline, including its original
        // dark/light/glass theme; pill blur settings must never become a notification style.
        NativeNotificationMaterial.restore(row)
        fun clip(name: String) = runCatching {
            (Xp.callMethod(row, name) as Number).toInt()
        }.getOrDefault(0)
        val nativeClip = ColorOsSpreadClip(clip("getClipTopAmount"), clip("getClipBottomAmount"))
        nativeClip.nativeExtBottom = clip("getExtClipBottomAmount")
        MiniPlayerRuntime.spreadNativeClips[row] = nativeClip
        // setExtClipBottomAmount installs HyperOS's own outline. Keep the field neutral while
        // ours owns the window; restore through the setter after the native clip has settled.
        runCatching { Xp.setObjectField(row, "mExtClipBottomAmount", 0) }
        runCatching { Xp.callMethod(row, "getViewState") }.getOrNull()?.let { spreadRowStates[row] = it }
        runCatching { Xp.callMethod(row, "getInjector") }.getOrNull()?.let { spreadRowInjectors[row] = it }
        spreadClipOf[row] = row.outlineProvider to row.clipToOutline
        spreadRadiusOf[row] = cardRadius(row)
        row.outlineProvider = spreadOutline
        row.clipToOutline = true
    }

    private val spreadRowStates = java.util.WeakHashMap<View, Any>()
    private val spreadRowInjectors = java.util.WeakHashMap<View, Any>()

    private val spreadEffects = HashMap<Int, android.graphics.RenderEffect>()

    // One-pixel steps, shared across cards: four-pixel changes were visible on a slow pull.
    private fun spreadBlurRadius(blurred: Float) = if (Main.sPerfOff.contains("spreadblur")) 0f
        else kotlin.math.round(blurred * SPREAD_BLUR_PX * density() / COLOROS_DENSITY).coerceAtMost(dp(40f).toFloat())

    private fun blurSpreadRow(row: View, blur: Float, clip: Boolean = true) {
        if (spreadBlurOf[row] == blur) return
        spreadBlurOf[row] = blur
        // Cut to a rounded card: blurred, the row's own rounding is lost and it showed as a
        // square block - its outline is a plain rectangle (the user, 2026-10-25). Not the first
        // card, which its morph cuts: its cut was saved as the row's own and given back at the
        // end, and the card stayed a stadium, darker, through every spread after (probe 2026-10-26).
        if (!clip) Unit
        else if (blur >= 0.5f) clipSpreadRow(row)
        else if (row !in spreadWindowOf) spreadClipOf.remove(row)?.let { restoreClip(row, it) }
        // Keep the vendor backdrop on the row in the window. Blurring the whole row sends
        // that backdrop through an offscreen pass and changes its colour/transparency.
        val effect = if (blur < 0.5f) null else spreadEffects.getOrPut(blur.roundToInt()) {
            android.graphics.RenderEffect.createBlurEffect(blur, blur, android.graphics.Shader.TileMode.DECAL)
        }
        for (saved in spreadContent[row].orEmpty()) saved.view.setRenderEffect(effect)
    }

    private fun restoreClip(row: View, saved: Pair<android.view.ViewOutlineProvider?, Boolean>) {
        row.outlineProvider = saved.first
        row.clipToOutline = saved.second
    }

    /** At the spread's end the cards are where it left them (an end): given back. */
    private fun settleColorOsSpread(opened: Boolean) {
        val rows = spreadCards.keys.strongCopy()
        // Folded, the stack has them hidden again; open, its scroll shows them where it does.
        // Out of spreadForced first: the visibility hold lets the stack's own hide through again.
        val forced = spreadForced.keys.strongCopy()
        spreadForced.clear()
        val keepVisible = HashSet<View>()
        // Open, the ones the stack still hides go back to it hidden too; left shown, they stood
        // at the screen's foot until its next layout (after a wake from AOD, 2026-10-26).
        for (row in forced) {
            val parent = row.parent as? View
            val xy = IntArray(2)
            parent?.getLocationOnScreen(xy)
            val bounds = android.graphics.RectF(0f, 0f, row.width.toFloat(),
                spreadHeightOf(row, intrinsic = false))
            row.matrix.mapRect(bounds)
            bounds.offset(xy[0] + row.left.toFloat(), xy[1] + row.top.toFloat())
            val inViewport = parent != null && bounds.bottom > 0f &&
                bounds.top < row.resources.displayMetrics.heightPixels
            val drawn = row.visibility == View.VISIBLE && row.transitionAlpha > 0.99f
            val hidden = ColorOsNotificationMotion.restoreHidden(
                row in MiniPlayerRuntime.stackWantsHidden, row in spreadOpeningViewport,
                drawn, inViewport)
            if (opened && !hidden && drawn && inViewport) keepVisible += row
            spreadTrace("handback ${shortName(row)} prepared=${row in spreadOpeningViewport} " +
                "drawn=$drawn viewport=$inViewport native=${MiniPlayerRuntime.spreadNativeClips[row]?.nativeVisible} hidden=$hidden")
            // showSpreadRow preserves the folded hide request. Replaying it after an opening
            // hid the newly grown bottom cards for ~0.12s, until the next native visibility pass.
            if (!opened || hidden) row.visibility = View.INVISIBLE
        }
        spreadPastEnd.clear()
        MiniPlayerRuntime.stackWantsHidden.clear()
        clearColorOsSpread(keepVisible)
        if (opened) {
            rows.filter { it.visibility == View.VISIBLE && it !in hiddenRows }
                .forEach { NativeNotificationMaterial.restore(it) }
            return
        }
        // Folded: given their alpha back while the stack still laid them out above the capsule,
        // the cards behind flashed there (the second one, filmed 2026-10-22). Hidden till the
        // stack has put them away; a new spread takes them back at once (spreadCardsTo).
        for (row in rows) if (row !in hiddenRows) holdFolded(row)
    }

    /** Cards hidden by a fold till the stack has put them away. */
    private val foldHidden = java.util.Collections.newSetFromMap(java.util.WeakHashMap<View, Boolean>())

    /** The stack opened (its own pull, say) before they were given back: given back now. */
    private val showFoldedOnOpen: (Boolean) -> Unit = { folded ->
        // Not in a spread of our own: spreadCardsTo gives them back on its frame there.
        if (!folded) handler.post { if (spread == null) foldHidden.strongCopy().forEach(::unholdFolded) }
    }

    private fun holdFolded(row: View) {
        hideRow(row)
        foldHidden += row
        NumState.addListener(showFoldedOnOpen)
        handler.postDelayed({ unholdFolded(row) }, ROW_GONE_MS)
    }

    private fun unholdFolded(row: View) {
        if (foldHidden.remove(row)) showRow(row)
    }

    private fun clearColorOsSpread(keepVisible: Set<View> = emptySet()) {
        spreadBackdrops.clear()
        for (contents in spreadContent.values) for (saved in contents) {
            saved.view.setRenderEffect(null)
            saved.view.setAnimationMatrix(saved.matrix)
        }
        spreadContent.clear()
        spreadEffects.clear()
        spreadOpeningViewport.clear()
        MiniPlayerRuntime.spreadLateRow = null
        // Still up once the stack has settled: faded in; one it hides meanwhile never shows.
        for (row in spreadLate.strongCopy()) if (row !in spreadCards && row !in hiddenRows)
            android.animation.ValueAnimator.ofFloat(row.transitionAlpha, 1f).apply {
                duration = 160L
                addUpdateListener { a -> row.transitionAlpha = a.animatedValue as Float }
                start()
            }
        spreadLate.clear()
        for (row in spreadCards.keys.strongCopy()) {
            row.setAnimationMatrix(null)
            row.setRenderEffect(null)
            if (row !in hiddenRows) row.transitionAlpha = 1f
        }
        // Native viewport entries can have only their order held, without a spread matrix.
        for ((row, z) in spreadZOf) row.elevation = z
        // The first card too, blurred with them but never one of spreadCards.
        for (row in spreadBlurOf.keys) row.setRenderEffect(null)
        for ((row, saved) in spreadClipOf) restoreClip(row, saved)
        spreadClipOf.clear()
        for ((row, state) in MiniPlayerRuntime.spreadNativeClips.strongCopy()) {
            MiniPlayerRuntime.spreadNativeClips.remove(row)
            if (!state.nativeVisible && row !in keepVisible) row.visibility = View.INVISIBLE
            runCatching { Xp.callMethod(row, "setClipTopAmount", state.nativeTop) }
            runCatching { Xp.callMethod(row, "setClipBottomAmount", state.nativeBottom) }
            runCatching { Xp.callMethod(row, "setExtClipBottomAmount", state.nativeExtBottom) }
        }
        spreadRowStates.clear()
        spreadRowInjectors.clear()
        spreadHeights.clear()
        spreadWindowOf.clear()
        spreadRear.clear()
        spreadForced.clear()
        spreadShownStack?.get()?.viewTreeObserver?.removeOnPreDrawListener(spreadKeepShown)
        spreadShownStack = null
        spreadReal.value = 0f
        spreadReal.velocity = 0f
        spreadPile.value = 0f
        spreadPile.velocity = 0f
        spreadRadiusOf.clear()
        spreadZOf.clear()
        spreadCards.clear()
        spreadBlurOf.clear()
        spreadLast = 0L
        spreadPillGone.value = 0f
        player?.setContentBlur(0f)
    }

    private fun fadeSeat(seat: Int, a: Float) {
        val v: View = when (seat) {
            SEAT_BIG -> player
            SEAT_SMALL -> smallIsland
            else -> null
        } ?: return
        if (a > 0f && v.visibility != View.VISIBLE) v.visibility = View.VISIBLE
        if (kotlin.math.abs(v.alpha - a) > 0.002f) v.alpha = a
    }

    /** Opening or closing: every island on the stack's scroll, until the stack rests at an end. */
    private fun moveSpread(s: Spread) {
        s.finger?.takeIf { !it.ended && s.phase == SPREAD_OPENING }?.let { f ->
            // Scrubbed by the finger on both styles: the capsule turning into the first card step
            // by step, as the media player does. ColorOS's own capsule only follows a little and
            // past dragMaxAction pops the list out by itself, which read as no morph at all (the
            // user, 2026-10-25).
            followFinger(s, f)
        }
        // ColorOS: pulled back down while still opening, it folds the same way as from open.
        if (colorOs() && s.phase == SPREAD_OPENING && s.finger?.ended != false && s.lead != null &&
            s.items.none { it.morph != null } && stackDragged() && MiniPlayerRuntime.stackPulledDown) {
            // Folded as from the list, from where the cards are drawn. Folded on the opening's own
            // fill, the cards behind the first stood whole under it all the way down (the user's videos, 2026-11-18).
            val islandsY = NumState.scrollTo("NUMBER")
            val y = NumState.position()
            if (islandsY != null && y != null) {
                s.lead?.cancel()
                s.lead = null
                closeFromList(s, islandsY, y)
                spreadTrace("spread closing (pulled back opening, as from the list): " + describeSpread())
            }
        }
        if (colorOs() && s.phase == SPREAD_OPENING && s.finger?.ended != false && s.lead != null &&
            s.items.none { it.morph != null } && stackDragged() && MiniPlayerRuntime.stackPulledDown) {
            s.closeFrom = spreadRows(s).associateWith { row ->
                val xy = IntArray(2)
                (row.parent as? View)?.getLocationOnScreen(xy)
                floatArrayOf(xy[0] + row.left + row.translationX + row.width / 2f, xy[1] + row.top + row.translationY)
            }
            beginSpreadMediaFold(s)
            s.phase = SPREAD_CLOSING
            s.since = android.os.SystemClock.uptimeMillis()
            s.fold = null
            spreadTrace("spread closing (pulled back opening): " + describeSpread())
        }
        if (colorOs() && s.phase == SPREAD_CLOSING && s.items.none { it.morph != null }) {
            foldColorOs(s)
            return
        }
        val y = NumState.position() ?: return
        // Held, the finger itself sets the progress: the stack takes our scroll only once it has
        // opened, 0.8s in, and on its scroll the capsule stood still that long, then shot up
        // (frames of 2026-10-25).
        val held = s.finger?.takeIf { colorOs() && !it.ended && !it.base.isNaN() && s.phase == SPREAD_OPENING }
        val span = spreadOpeningSpan(s)
        // Let go, on from where the finger had it: read off the stack, which had not followed yet,
        // the capsule dropped from half way to its place in one frame (the user, 2026-10-25).
        val letGo = s.letGo?.takeIf { s.phase == SPREAD_OPENING }
        val p = if (held != null && span >= 1f) ((held.pulled() - held.base) / span).coerceIn(0f, 1f)
            else if (letGo != null) {
                val now = android.os.SystemClock.uptimeMillis()
                letGo.step(if (s.letGoLast == 0L) 1f / 120f else ((now - s.letGoLast) / 1000f).coerceIn(0f, 0.05f))
                s.letGoLast = now
                letGo.value.coerceIn(0f, 1f)
            } else spreadProgress(s, y)
        if (s.items.any { it.morph?.active == false }) {
            // The lock screen's guard ended a morph (asleep, say): straight to the nearer end.
            endSpread(folded = p < 0.5f, why = "a morph was ended")
            return
        }
        if (s.phase == SPREAD_OPENING && s.footerBottom != null && s.items.isEmpty()) {
            s.progress = p
            notificationStack()?.invalidate()
        } else applySpread(s, p)
        // Held by the finger, it rests where the finger does; the let-go sends it to an end.
        if (s.finger?.ended == false) {
            s.lastY = y
            s.still = 0
            return
        }
        // Native idle is not morph idle: a quick flick can still have half its flight left.
        if (s.phase == SPREAD_OPENING && s.letGo?.let { !it.atRest() } == true) return
        // A finished morph must not hand back to a native scroll still 100px short of LIST.
        if (s.phase == SPREAD_OPENING && s.letGo?.target == 1f && s.footerBottom != null &&
            (s.items.isEmpty() || s.lead != null) && !s.toStack && !s.rearHandoff.scrolling &&
            kotlin.math.abs(y - s.cardsY) > (if (s.items.any { it.key != MUSIC_ISLAND }) 1 else dp(2f)) &&
            android.os.SystemClock.uptimeMillis() - s.since < SPREAD_GIVE_UP_MS) return
        // At an end and the stack already reading that state, no finger on it: done now. The fold
        // overshoots - the scroll ran to -275 and took 700ms coming back to 0 - and waiting for it
        // to stand still held the media card out for all of it after the islands had landed
        // (the user's "pause" on a pull down, 2026-09-30). The finger by the stack's own drag
        // alone: the overshoot is a pull past the scroll too (os= in the frame log), not a finger.
        if (!stackDragged() || s.rearHandoff.scrolling) {
            if (s.phase == SPREAD_CLOSING && p <= 0.02f && NumState.inNumber == true) {
                endSpread(folded = true, why = "folded")
                return
            }
            if (s.phase == SPREAD_OPENING && p >= 0.995f && NumState.state() == (if (s.toStack) "STACK" else "LIST")) {
                finishOpen(s, y)
                return
            }
        }
        // Let go on the way home: sent there now. A fling never reaches the hands-up (NumState),
        // and a fling let go at 0.67 came to rest as the pile (filmed and logged 2026-09-30).
        val dragged = stackDragged()
        if (s.phase == SPREAD_CLOSING && !LockIslands.keepsPileOnFold()
            && s.wasDragged && !dragged && p < SPREAD_FOLD_BELOW && !s.letGoSent) {
            s.letGoSent = true
            NumState.goTo("NUMBER", why = "spread let go folding at ${"%.2f".format(p)}")
        }
        s.wasDragged = dragged
        // Still by the stack's own drag, not its pull: a fling left the pull at 44 for good, and
        // counted as a finger the spread never came to rest and stood half folded for 10s.
        val moving = y != s.lastY || NumState.busy() || dragged
        s.still = if (moving) 0 else s.still + 1
        s.lastY = y
        if (s.still < SPREAD_STILL_FRAMES) return
        val late = android.os.SystemClock.uptimeMillis() - s.since > SPREAD_GIVE_UP_MS
        when {
            p >= 0.98f -> finishOpen(s, y)
            p <= 0.02f -> endSpread(folded = true, why = "folded")
            // Pulled toward home and come to rest short of it: home, whichever end is nearer. Sent
            // to the nearer one, a pull let go at 0.57 was sent back out to the list (filmed
            // 2026-09-30).
            s.phase == SPREAD_CLOSING -> when {
                !s.nudged -> {
                    s.nudged = true
                    s.still = 0
                    NumState.goTo("NUMBER", why = "spread closing stuck at ${"%.2f".format(p)}")
                }
                late -> endSpread(folded = true, why = "gave up closing")
            }
            // Opening and come to rest a good way out, the stack no longer folded: the list ends
            // here - it goes no further than this, whatever its place was worked out to be.
            p >= SPREAD_OPEN_AT && NumState.inNumber != true -> {
                spreadTrace("spread opened short at ${"%.2f".format(p)} ($y of ${s.cardsY})")
                finishOpen(s, y)
            }
            !s.nudged -> {
                // At rest near the fold - a scroll that never came.
                s.nudged = true
                s.still = 0
                NumState.goTo("LIST", why = "spread stuck at ${"%.2f".format(p)}")
            }
            late -> endSpread(folded = true, why = "gave up")
        }
    }

    /** ColorOS: the list into the capsule on [Spread.fold], the stack folding under it on its own. */
    private fun foldColorOs(s: Spread) {
        val now = android.os.SystemClock.uptimeMillis()
        val f = s.fold ?: Jelly(SPREAD_ROW_RESPONSE, SPREAD_ROW_DAMPING).also {
            it.value = s.progress.coerceIn(0f, 1f)
            it.target = 0f
            s.fold = it
            s.foldLast = now
            s.foldAskedAt = now
            if (NumState.inNumber != true) NumState.goTo("NUMBER", why = "colorOS fold")
        }
        f.step(((now - s.foldLast) / 1000f).coerceIn(1f / 240f, 0.05f))
        s.foldLast = now
        // The stack's scroll tied to the fold, frame by frame, as followFinger ties it to the
        // finger. Left to its own folme scroll to NUMBER it was two motions: HyperOS's state
        // machine restarts that scroll from rest as it passes the pile (~scrollY 310), so the
        // media card dropped, stood, then crept the last 47px for 0.2s (recording 2026-10-23
        // 09:52) - and a quick swipe could leave it on the pile altogether. Set every frame,
        // nothing else gets to move it; never while a finger has the stack.
        if (!stackDragged()) {
            val k = f.value.coerceIn(0f, 1f)
            NumState.setScroll(s.islandsY + ((s.cardsY - s.islandsY) * k).roundToInt())
        }
        // Landed with the stack not counted folded: its own scroll asked to finish the job.
        if (f.atRest() && NumState.inNumber != true && now - s.foldAskedAt > FOLD_FINISH_MS) {
            s.foldAskedAt = now
            NumState.goTo("NUMBER", why = "colorOS fold finish")
        }
        if (s.foldMorphEnd == null) applySpread(s, f.value.coerceAtLeast(-0.05f)) else {
            s.progress = f.value.coerceAtLeast(-0.05f)
            notificationStack()?.invalidate()
        }
        // Keep the drawn player until the finger lets go and native layout catches up. With a focus
        // row still in the folded stack the native card rests a few px off the held one (6px,
        // 2026-11-09) and never closes the gap: standing still counts as caught up, or the spread
        // never ended and the card stayed up where the list had it until the next touch.
        val mediaSettled = s.media?.let {
            s.foldMediaStill = if (kotlin.math.abs(it.dy - s.foldMediaDy) < 0.5f) s.foldMediaStill + 1 else 0
            s.foldMediaDy = it.dy
            !it.native.isAttachedToWindow || !stackDragged() &&
                (kotlin.math.abs(it.dy) < dp(1f) || s.foldMediaStill >= SPREAD_STILL_FRAMES)
        } ?: true
        // Landed, and the stack folded under it (or long enough waiting for it).
        if (f.atRest() && mediaSettled && (NumState.inNumber == true || now - s.since > SPREAD_GIVE_UP_MS)) {
            endSpread(folded = true, why = "colorOS folded")
        }
    }

    /** The spread's own events, in `op mini` and in `op numstate`'s frames with its frames. */
    private fun spreadTrace(what: String) {
        trace(what)
        NumState.frame(what.take(160))
    }

    /** For NumState's hands-up: the row spread out is being pulled home. */
    fun spreadFolding(): Boolean {
        val s = spread ?: return false
        return s.phase == SPREAD_CLOSING && s.progress < SPREAD_FOLD_BELOW
    }

    /** The stack scrolled out as far as the finger has pulled past where it started to follow. */
    private fun followFinger(s: Spread, f: SpreadFinger) {
        if (f.base.isNaN()) return
        val span = s.cardsY - s.islandsY
        val p = ((f.pulled() - f.base) / spreadOpeningSpan(s).coerceAtLeast(1f)).coerceIn(0f, 1f)
        // Prepare the short native viewport; the lead morph still follows the finger's progress.
        val scrollP = if (colorOs() && s.items.isEmpty() && kotlin.math.abs(span) < spreadOpeningSpan(s)) 1f else p
        NumState.setScroll(s.islandsY + (span * scrollP).roundToInt())
    }

    /** The finger on a pulled-open spread moved (the pill's route, as noteDragMove). */
    private fun spreadFingerMove(y: Float): Boolean {
        val f = spread?.finger?.takeIf { !it.ended } ?: return false
        f.y = y
        return true
    }

    fun cancelAbandonedColorOsPull() {
        if (colorOs()) spreadFingerEnd(0f, cancelled = true)
    }

    /**
     * The finger let go of a pulled-open spread: flung, the way it was flung; else open once it
     * is a third of the way out, or still waiting for the rows (the pull was past the threshold).
     * The stack is sent to that end on its own spring, and the spread follows it there.
     */
    private fun spreadFingerEnd(velocityY: Float, cancelled: Boolean): Boolean {
        val s = spread ?: return false
        val f = s.finger?.takeIf { !it.ended } ?: return false
        f.ended = true
        val fling = SPREAD_FLING_DP * density()
        f.toList = !cancelled && when {
            velocityY < -fling -> true
            velocityY > fling -> false
            s.phase == SPREAD_WAIT -> true
            else -> s.progress >= SPREAD_OPEN_AT
        }
        f.toStack = colorOs() && LockIslands.allowsBottomStack() && !cancelled &&
            !f.toList && velocityY <= fling && f.pulled() > 0f
        spreadTrace("spread let go p=${"%.2f".format(s.progress)} v=${velocityY.toInt()} list=${f.toList}")
        // Let go: the finger's lift goes on a spring of its own, whichever way the list goes. Kept
        // till the progress took it, a list pulled back mid-way left the capsule lifted by the
        // whole pull while the stack folded under it (the user, 2026-10-21).
        if (colorOs()) s.nudgeBack = Jelly(SPREAD_NUDGE_BACK_RESPONSE, 0.8f).apply {
            value = s.leadNudge
            target = 0f
        }
        // Still waiting for the rows: waitSpread takes the decision when they are in.
        if (s.phase != SPREAD_OPENING) return true
        // ColorOS: a light pull opens to the pile, a strong one (flung, or past SPREAD_OPEN_AT) the
        // list; pulled back to where the list began to follow, it goes home (the user, 2026-10-25).
        // The pile is the end from here, the same morph going on to its cards' places there.
        val stackY = if (f.toStack) NumState.scrollTo("STACK") else null
        if (stackY != null) {
            val stackP = spreadProgress(s, stackY)
            if (stackP in 0.05f..0.95f && s.progress > SPREAD_HOME_BELOW) {
                s.toStack = true
                s.cardsY = stackY
                spreadTrace("spread to the pile at $stackY (pile p=${"%.2f".format(stackP)})")
            }
        }
        val capsuleOpening = s.footerBottom != null && s.stackSeat == SEAT_BIG
        val smoothOpen = capsuleOpening && (s.items.isEmpty() || s.lead != null) && f.toList && !s.toStack
        val response = when {
            smoothOpen -> ColorOsNotificationMotion.openingResponse(s.notificationCount)
            capsuleOpening -> SPREAD_ROW_RESPONSE
            else -> SPREAD_FOLD_RESPONSE
        }
        if (colorOs()) s.letGo = Jelly(response,
            if (smoothOpen) ColorOsNotificationMotion.OPEN_DAMPING else SPREAD_FOLD_DAMPING).apply {
            value = s.progress
            target = if (f.toList || s.toStack) 1f else 0f
            // Continue the finger's motion instead of braking to zero on the release frame.
            val span = spreadOpeningSpan(s)
            if (!cancelled && span >= 1f) velocity = (-velocityY / span).coerceIn(-4f, 4f)
            if (smoothOpen) velocity = ColorOsNotificationMotion.openingVelocity(value, velocity, response)
        }
        s.finger = null
        s.still = 0
        s.nudged = false
        NumState.goTo(if (s.toStack) "STACK" else if (f.toList) "LIST" else "NUMBER",
            // To the pile as well: the held viewport sat at LIST, and folme's 777 -> 395 slid the
            // rear cards from list to pile as they faded in, a jump before the pile (2026-11-18).
            anim = !(colorOs() && s.footerBottom != null && s.items.isEmpty() && (f.toList || s.toStack)),
            why = "spread let go")
        return true
    }

    /** The list is open: the cards are the lock screen's own, the row's views put away. */
    private fun finishOpen(s: Spread, y: Int) {
        s.media?.let {
            // The focus row can reach LIST before the native player reaches its seat.
            if (colorOs() && s.items.any { item -> item.key != MUSIC_ISLAND } &&
                !s.rearHandoff.scrolling && kotlin.math.abs(it.dy) > 0.5f) {
                pinCard(it.native, emptyList(), from = it.native.translationY + it.dy)
            } else it.native.setAnimationMatrix(it.saved)
            it.dy = 0f
        }
        endSpreadLead(s)
        // ColorOS: the rear cards finish on their own springs (settleRearCards in watchOpen).
        if (!colorOs()) settleColorOsSpread(opened = true)
        for (item in s.items) {
            item.morph?.cancel()
            item.morph = null
            item.view?.let { if (item.standIn) recycleSmallView(it) }
            item.view = null
            item.standIn = false
            item.native?.let(::showRow)
        }
        if (s.rowSeats == null) player?.visibility = View.INVISIBLE
        player?.alpha = 1f
        smallIsland?.visibility = View.GONE
        smallIsland?.alpha = 1f
        if (s.items.any { it.key == MUSIC_ISLAND }) ensureNativeHeaderVisible()
        s.phase = SPREAD_OPEN
        seatSpreadRow(s)
        if (s.rowSeats != null) updateVisibility()
        s.rearHandoff.listOpened(MiniPlayerRuntime.stackGesture)
        s.cardsY = y
        s.still = 0
        // The list's place read again, from the stack as it is now: asked from a sample still
        // short of the rows that came in, it was short of the list (the stack's pile). The cards
        // are the stack's own from here, so the rest of the way is its scroll alone.
        val list = NumState.listScroll()
        val state = NumState.state()
        if (!s.toStack && !s.reaimed && list != null && kotlin.math.abs(list - y) > dp(2f) && state != "LIST") {
            s.reaimed = true
            NumState.goTo("LIST", why = "spread re-aimed ($state at $y, list at $list)")
        }
        spreadTrace("spread open ($state): " + describeSpread())
    }

    /** The stack's own finger on it (NotificationStackScrollLayout.mIsBeingDragged). */
    private fun stackDragged(): Boolean = runCatching {
        Xp.getObjectField(notificationStack() ?: return false, "mIsBeingDragged") == true
    }.getOrDefault(false)

    /**
     * The list open: a finger pulling it down toward the fold starts every card home, and the
     * stack folding by itself (a wake to its default state) brings them home at once. Anything
     * else moving it - a notification coming or going - is the list's own: its rest follows.
     */
    private fun watchOpen(s: Spread) {
        // Pulled on from our pile to the stack's list: the cards go to their list places.
        if (colorOs() && s.toStack && NumState.state() == "LIST") {
            s.toStack = false
            s.openedFromPile = true
            spreadTrace("spread pile to the list")
        }
        if (colorOs() && !s.toStack && LockIslands.allowsBottomStack() &&
            NumState.state() == "STACK" && !NumState.busy() && !stackDragged() &&
            MiniPlayerRuntime.stackPulledDown) {
            s.toStack = true
            s.cardsY = NumState.position() ?: s.cardsY
            settleColorOsSpread(opened = true)
            return
        }
        if (colorOs() && settleRearCards(s)) measureListGap()
        val y = NumState.position() ?: return
        val islandsY = NumState.scrollTo("NUMBER") ?: return
        s.lastY = y
        // Measured from the list's top, not from where it was scrolled to: scrolled on down the
        // list and pulled back, the scroll coming back up it is no pull toward the fold (2026-10-24).
        val listY = NumState.listScroll() ?: s.cardsY
        val toward = if (s.cardsY >= islandsY) minOf(s.cardsY, listY) - y else y - maxOf(s.cardsY, listY)
        val folded = NumState.inNumber == true
        // The stack folding on its own (a let-go, a wake to its default) counts as soon as it is
        // on its way, not once it is folded: noticed only at the end, the cards folded the
        // stack's way and the capsule then appeared at once under them (filmed 2026-10-21).
        // ColorOS: the list follows the finger down (HyperOS's own pull) until dragMaxAction
        // (DraggerParams stack 60dp), then goes into the capsule on its own.
        val pullAt = if (colorOs()) dp(SPREAD_LIST_DRAG_ACTION_DP).toFloat() else dp(SPREAD_PULL_DP).toFloat()
        // Only the pull at the top (positive) heads for the fold: a quick swipe up running the
        // list into its end overscrolls the other way and folded it back (filmed 2026-10-24).
        val pulledFar = colorOs() && NumState.overScroll() >= pullAt
        val pulled = (listPulled() || NumState.busy()) && toward > pullAt && !MiniPlayerRuntime.stackSwipedUp
        // ColorOS, opened to the pile: a swipe down anywhere folds it. The stack takes no pull
        // over the empty lock screen above the pile, and the pile stayed (recording 2026-10-25).
        val pileSwiped = colorOs() && s.toStack && MiniPlayerRuntime.lockPull > pullAt
        val letNativeStack = !s.toStack && LockIslands.allowsBottomStack() && !folded
        if (folded || !letNativeStack && (pulledFar || pulled || pileSwiped)) {
            closeFromList(s, islandsY, y)
            spreadTrace("spread closing (${if (folded) "folded" else "pulled"} over=${NumState.overScrollParts()} toward=$toward): " + describeSpread())
            return
        }
        if (!listPulled() && !NumState.busy()) s.cardsY = y
    }

    /** Every card home from where it is drawn in the list: the fold from an open list. */
    private fun closeFromList(s: Spread, islandsY: Int, y: Int) {
        s.islandsY = islandsY
        // The list's places now, before the stack piles them at its foot as it folds. From our
        // pile, its cards fold from where they are drawn (still ours), not the stack's places.
        s.closeFrom = if (colorOs() && !s.toStack) spreadRows(s).associateWith { row ->
            val xy = IntArray(2)
            (row.parent as? View)?.getLocationOnScreen(xy)
            val bounds = android.graphics.RectF(0f, 0f, row.width.toFloat(), rowHeight(row))
            row.matrix.mapRect(bounds)
            floatArrayOf(xy[0] + row.left + bounds.centerX(), xy[1] + row.top + bounds.top,
                bounds.width(), bounds.height())
        } else null
        if (colorOs() && s.stackSeat == SEAT_BIG && !s.toStack) {
            s.footerBottom = NumState.bottomOnKeyguard()
            val footer = s.footerBottom
            val home = s.home
            val front = s.closeFrom?.values?.firstOrNull()
            s.foldMorphEnd = if (footer != null && home != null && front != null && footer < home.y)
                ColorOsSpreadGeometry.foldMorphEnd(home.y, footer, front[1], front[3]) else null
            s.footerFill = 1f
            if (s.foldMorphEnd != null) notificationStack()?.let(::keepSpreadShown)
        }
        startSpreadMorphs(s, toCards = false)
        s.phase = SPREAD_CLOSING
        s.since = android.os.SystemClock.uptimeMillis()
        s.still = 0
        s.nudged = false
        s.wasDragged = stackDragged()
        s.letGoSent = false
        s.fold = null
        s.lastY = Int.MIN_VALUE
        // The captured fold pose already includes the user's downward pull.
        applySpread(s, if (s.foldMorphEnd != null) 1f else spreadProgress(s, y))
    }

    /**
     * A finger on the list: the stack's own drag, or its pull past the scroll - the keyguard's
     * pull down toward the fold is the latter alone, the scroll not moving till the let-go.
     */
    private fun listPulled(): Boolean = stackDragged() || kotlin.math.abs(NumState.overScroll()) > 0.5f

    fun prepareForSleep() {
        // Give the open rows back before HyperOS starts its own AOD fold, as for a media swipe.
        if (colorOs() && spread != null) endSpread(folded = false, why = "native AOD handoff")
    }

    /**
     * Over: [folded] the islands are back in their places and the focus rows go back out of the
     * stack, out of sight while it takes them away; else the cards stay as they are.
     */
    private fun endSpread(folded: Boolean, why: String) {
        val s = spread ?: return
        val media = s.media?.takeIf {
            folded && colorOs() && it.native.isAttachedToWindow &&
                s.items.any { item -> item.key != MUSIC_ISLAND }
        }
        val mediaY = media?.let { it.native.translationY + it.dy }
        releaseSpreadMedia(s)
        spread = null
        Choreographer.getInstance().removeFrameCallback(spreadFrame)
        endSpreadLead(s)
        s.leadView?.let {
            endSwap()
            recycleSmallView(it)
        }
        s.leadView = null
        if (folded) s.rowSeats?.let {
            selectedIsland = it.big
            preferredSmall = it.small
        }
        settleColorOsSpread(opened = !folded)
        for (item in s.items) {
            item.morph?.cancel()
            item.morph = null
            item.view?.let { if (item.standIn) recycleSmallView(it) }
            item.view = null
            val native = item.native
            if (folded && item.wasOut) {
                // Folded with the rest: an island again. The stack gives it back a pipeline run
                // later; till then it keeps its place in the row (returning).
                native?.let { hideRowUntilGone(it, item.key); it.transitionAlpha = 0f }
                LockIslands.recapture(item.key)
                markReturning(item.key)
                releasedFromPill -= item.key
                releasedFromSmall -= item.key
                continue
            }
            if (native == null) continue
            if (folded && item.key != MUSIC_ISLAND) hideRowUntilGone(native, item.key)
            else showRow(native)
        }
        // Focus rows leave a layout pass later. Hold the pose the fold actually reached.
        if (media != null && mediaY != null)
            pinCard(media.native, s.items.map { it.key }, from = mediaY)
        player?.alpha = 1f
        // Whatever a cut-short morph or the capsule's fade left on its content.
        player?.setContentBlur(0f)
        player?.setContentAlpha(1f)
        // Swiped away, the last one leaves nothing to fold into: the pill shown again only faded out (report 54).
        if (folded) player?.visibility =
            if (LockIslands.notes.isEmpty() && MUSIC_ISLAND !in islandKeys) View.GONE else View.VISIBLE
        smallIsland?.alpha = 1f
        // The small island's place as the fold left it: whoever came down into it stays. Nobody
        // did, and a card out from before came home: that one comes up there, growing in (the
        // row's own appearing) - after the pill, next in the row, it would have been left out.
        val cameHome = if (folded) s.items.firstOrNull { it.wasOut }?.key else null
        val smallTaken = s.stackSeat == SEAT_SMALL || s.items.any { it.seat == SEAT_SMALL }
        if (cameHome != null) preferredSmall = if (smallTaken) smallKey else cameHome
        snapSmallOnce = smallTaken || cameHome == null
        spreadTrace("spread end ($why) folded=$folded")
        MiniPlayerRuntime.noteTouch("spread end ($why) folded=$folded")
        LockIslands.setSpread(false)
        // Folded home but the stack left at its pile (a let-go it read as the pile): folded too.
        if (folded) NumState.foldIfPiled("spread folded")
        // The row as it is now: the media card put away again, the small island in its place.
        refresh()
        schedulePosition()
    }

    // ------------------------------------------------------------ notifications out to their rows and back

    /**
     * The notification island on its way out into its row in the stack, or back in from it. The
     * pill keeps showing it until the morph lands, whatever the row's islands have become.
     */
    private var noteMorphKey: String? = null

    /** A small island tapped: it takes the pill first, and opens once it has. */
    private var pendingExpand: String? = null

    private var rowWaitKey: String? = null
    private var rowWaitSince = 0L
    private var stackRef: WeakReference<View>? = null

    /**
     * A tap on a notification island opens it into its own row, as the music island opens into
     * the media card: the stack is given the notification back, and once its row is laid out
     * the island becomes that row - its picture, title and text landing on the row's own.
     *
     * The pill's own island goes out as the pill. A small island goes out as itself: a second
     * pill, the flight, bound to its notification, starts as the small island's circle and grows
     * straight into the row, the pill beside it never changing. The first version switched the
     * small island into the pill and opened it from there - two motions where one was asked for.
     */
    fun expandNote(key: String) { android.os.Trace.beginSection("MC expandNote"); try {
        // Folded natively (LockIslands.nativeStack), the stack island opens as the stack's own
        // list, ColorOS's way: the island leaves the row and the rows come out of the fold where
        // they are. No flight: the rows were never out of the stack for one to land on.
        if (spread != null) return
        if (key == STACK_ISLAND && LockIslands.foldsNatively()) {
            if (!openSingleApp("tap")) openSpread("tap")
            return
        }
        // Pulled down and on its way home still: a tap on its place - its logical place, the
        // pill or the small island it is landing in - turns it round from where it is, as a tap
        // turns a switch (the super island's canClick waits for nothing). It used to do nothing
        // until the flight had landed.
        if (noteMorphKey == key && flight != null && morph?.toNative == false) {
            noteDrag = null
            releaseNote(true, 0f)
            MiniPlayerRuntime.noteTouch("open: ${key.takeLast(6)} turned out on its way home")
            return
        }
        if (noteMorphKey != null || morph != null || exchange != null) return
        // Another island is out as its card: this one goes out in its stead, together.
        if (expandedKey()?.let { it != key } == true) {
            startExchange(key)
            return
        }
        val view = player
        if (view == null || view.visibility != View.VISIBLE) {
            if (key != MUSIC_ISLAND) LockIslands.release(key)
            return
        }
        val fromSmall = selectedIsland != key
        // Out of the pill as out of the small island: a flight of its own, so the island beside
        // it can take the pill the moment it leaves. Going as the pill itself, the pill was the
        // morph's until it had landed on the row, and only then did the next island take the
        // pill - in one jump, from the small island's circle to the whole pill (filmed 2026-09-25).
        if (fromSmall && key != smallKey || prepareFlight(key) == null) {
            if (key != MUSIC_ISLAND) LockIslands.release(key)
            return
        }
        endSwap()
        // Opened, the stack island leads with its newest notification, the one it shows.
        if (key == STACK_ISLAND) stackLeadKey = null
        noteMorphKey = key
        flightFromSmall = fromSmall
        flightHome = if (fromSmall) HOME_SMALL else HOME_PILL
        flightOut = false
        letOut(key)
        // The list asked for now, while the rows are still being laid out: the card flies
        // straight to its place in the list. Asked once the morph had begun, it landed in the
        // pile first and the list opened after (2026-09-26).
        if (key == STACK_ISLAND) showStackAsList("open")
        rowWaitKey = key
        rowWaitSince = android.os.SystemClock.uptimeMillis()
        Choreographer.getInstance().postFrameCallback(rowWait)
    } finally { android.os.Trace.endSection() } }

    /** Frame by frame until the released notification's row is in the stack and laid out. */
    private val rowWait = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) { android.os.Trace.beginSection("MC rowWait"); try {
            val key = rowWaitKey ?: return
            // The stack island's other rows stay out of sight, piled, till the morph moves them.
            if (key == STACK_ISLAND) pileStack(0f, null)
            val row = nativeFor(key)
            // The stack fades a returned row in on its own: seen before the morph took it, it
            // stood there whole, went, and came back as the morph's end (filmed 2026-09-25).
            if (row != null) hideRow(row)
            val flightReady = flight?.let { it.isLaidOut && it.width > 1 } ?: true
            if (row != null && row.isAttachedToWindow && row.isLaidOut && row.height > 0 &&
                row.width > 0 && flightReady && rowOnScreen(row)) {
                rowWaitKey = null
                startNoteMorph(key, row, toRow = true)
                return
            }
            if (android.os.SystemClock.uptimeMillis() - rowWaitSince > ROW_WAIT_MS) {
                // No row to land on in time - none laid out, or one the stack keeps out of
                // sight: folded into its count, or faded out. Opened without a morph, the
                // island went into a stack that did not show it, and was simply gone. It
                // comes back into the row instead, where it was.
                val why = when {
                    row == null -> "no row"
                    !rowOnScreen(row) -> "row hidden: " + offScreenWhy(row)
                    else -> "row not laid out"
                }
                Xp.log("MCIsland: $key not opened: $why")
                MiniPlayerRuntime.noteTouch("open $why")
                rowWaitKey = null
                noteDrag = null
                abandonNoteMorph(key)
                return
            }
            Choreographer.getInstance().postFrameCallback(this)
        } finally { android.os.Trace.endSection() } }
    }

    /**
     * A swipe down on a notification's row that came out of the row of islands: it goes back in,
     * the row becoming the pill, as the media card folds back into it. It comes in as the
     * flight and lands on the pill's place; only then does the pill take it, so nothing in the
     * pill jumps while the row is still on its way.
     */
    fun collapseRow(key: String, startY: Float): Boolean { android.os.Trace.beginSection("MC collapseRow"); try {
        // Out as the list, a pull down is the stack's own, which takes the whole row home.
        if (spread != null) return false
        if (noteMorphKey != null || morph != null || exchange != null) {
            MiniPlayerRuntime.noteTouch("collapse refused: noteMorph=${noteMorphKey != null} " +
                "morph=${morph != null} exchange=${exchange != null}")
            return false
        }
        val row = nativeFor(key) ?: run {
            MiniPlayerRuntime.noteTouch("collapse refused: no row")
            return false
        }
        // Nothing left in the row - the only island was let out - and the notification coming
        // back is all of it: the pill. It used to just go back in there with no motion at all.
        val rowEmpty = player?.visibility != View.VISIBLE
        val flight = prepareFlight(key) ?: run {
            if (rowEmpty) {
                MiniPlayerRuntime.noteTouch("collapse: no pill, recaptured")
                takeIn(key)
                return true
            }
            MiniPlayerRuntime.noteTouch("collapse refused: no flight")
            return false
        }
        endSwap()
        noteMorphKey = key
        flightFromSmall = false
        flightOut = false
        // Back where it came out of: the pill it was in, or the small island. The music, out
        // as its card since before any pull, comes back into the pill - the super island's
        // expanded island folds into its big one.
        flightHome = if (rowEmpty || key in releasedFromPill ||
            key == MUSIC_ISLAND && key !in releasedFromSmall) HOME_PILL else HOME_SMALL
        MiniPlayerRuntime.noteTouch("collapse home=${if (flightHome == HOME_PILL) "pill" else "small"} " +
            "empty=$rowEmpty")
        if (rowEmpty) {
            // The row comes back with this notification in the pill - out of sight under the
            // flight until it lands there.
            selectedIsland = key
            refresh()
            position()
            if (player?.visibility != View.VISIBLE || player?.restBoxOnScreen() == null) {
                MiniPlayerRuntime.noteTouch("collapse: no pill, recaptured")
                noteMorphKey = null
                noteDrag = null
                dropFlight()
                takeIn(key)
                refresh()
                return true
            }
        } else if (flightHome == HOME_PILL) {
            // The pill is its again: whatever took it goes back to being the small island,
            // forming out of the pill's place while the row comes down onto it.
            val oldBig = selectedIsland
            val oldSmall = smallKey
            selectedIsland = key
            refresh()
            startSwap(oldBig, oldSmall, intoSmall = true)
        }
        noteDrag = NoteDrag(key, startY, opening = false,
            MiniPlayerRuntime.dragThresholdPx(density()), MiniPlayerRuntime.dragNudgePx(density()))
        // The row laid out with this notification as its small island: the pill gives it room
        // on its spring while the row comes down, as the super island's big island does.
        refresh()
        position()
        trace("collapse target=${smallBoxOnScreen().cx().toInt()} " + smallState())
        if (flight.isLaidOut && flight.width > 1) return startNoteMorph(key, row, toRow = false)
        // Laid out on the next frame at the earliest; the morph waits for it.
        flight.post { if (noteMorphKey == key && morph == null) startNoteMorph(key, row, toRow = false) }
        return true
    } finally { android.os.Trace.endSection() } }

    /** The flight: a pill of its own, bound to [key]'s notification, laid out at the pill's size. */
    private var flight: MiniPlayerView? = null
    private var flightFromSmall = false

    /** Where the flight's island lives when it is in the row: the pill, or the small island. */
    private var flightHome = HOME_SMALL

    /** Notifications let out of the pill itself: pulled down, their row goes back there. */
    private val releasedFromPill = HashSet<String>()

    /** ...and islands let out of the small place, for the music, which otherwise goes to the pill. */
    private val releasedFromSmall = HashSet<String>()

    /** The pill under a flight landing on it, taking the flight's shape; null otherwise. */
    private var pillLandingBox: CoverMorphMotion.Box? = null

    /** The pill's place is a flight's - out of it and not let go, or coming home to it. */
    private fun pillHeld(): Boolean = spread?.let {
        it.leadView != null && it.phase != SPREAD_WAIT && selectedIsland == it.rowSeats?.big
    } == true || flight != null && flightHome == HOME_PILL &&
        selectedIsland == noteMorphKey && pillLandingBox == null &&
        // Pulled up, the pill itself follows the finger until the row is there to morph into.
        (morph != null || rowWaitKey == null)

    /**
     * The flight has left its home for good ([out]) or is headed back to it. Home is the small
     * island's place: the next island comes up there, or the flight's shrinks away for it. Home
     * is the pill: the island beside it takes the pill, growing out of its circle on the super
     * island's CHANGE_EASE (SmallIslandToBigIsland); coming back, that island shrinks into the
     * small place again (BigIslandToSmallIsland) while the flight lands on the pill.
     */
    private fun setFlightOut(out: Boolean) {
        val key = noteMorphKey
        if (flight == null || key == null || out == flightOut) return
        flightOut = out
        if (flightHome != HOME_PILL) {
            if (out) {
                releasedFromSmall += key
                releasedFromPill -= key
            }
            refresh()
            return
        }
        if (out) {
            releasedFromPill += key
            releasedFromSmall -= key
            val oldSmall = smallKey
            if (selectedIsland == key) {
                selectedIsland = oldSmall ?: islandKeys.firstOrNull { it != key }
                refresh()
                startSwap(key, oldSmall, popIn = colorOs())
            } else refresh()
        } else if (selectedIsland != key) {
            val oldBig = selectedIsland
            val oldSmall = smallKey
            selectedIsland = key
            refresh()
            startSwap(oldBig, oldSmall, intoSmall = true)
        }
    }

    private fun prepareFlight(key: String): MiniPlayerView? { android.os.Trace.beginSection("MC prepareFlight"); try {
        val music = if (key == MUSIC_ISLAND) controller?.takeIf(::isUsable) ?: return null else null
        val note = if (music == null) LockIslands.noteFor(key) ?: return null else null
        val pill = player ?: return null
        // One kept from an earlier flight or switch when there is one: made new, a flight cost
        // 16ms on the touch that starts it - its material put on, its lines laid out for the
        // first time (traced 2026-09-25).
        val view = flight ?: takeSpare()?.also { flight = it } ?: MiniPlayerView(context).also {
            flight = it
            // Under the pill in the host; a morph lifts it above everything with translationZ.
            host.addView(it, lockScreenLayerIndex(), ViewGroup.LayoutParams(1, 1))
        }
        val w = pill.layoutParams.width.coerceAtLeast(1)
        val h = pill.layoutParams.height.coerceAtLeast(1)
        if (view.layoutParams.width != w || view.layoutParams.height != h) {
            view.layoutParams = view.layoutParams.apply { width = w; height = h }
        }
        traced("MC pf.bind") { if (music != null) bindMusic(view, music, config) else bindNote(view, note!!, config) }
        stylePillFace(view)
        // Laid out here and now, not on the next pass: a flight is a new view each time, and
        // its morph waited for that pass - the row stood still under a finger already pulling
        // it down, and the flight then jumped to where the finger had got to (filmed 2026-09-25).
        if (!view.isLaidOut || view.isLayoutRequested || view.width != w || view.height != h) {
            traced("MC pf.layout") {
                view.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
                view.layout(0, 0, w, h)
            }
        }
        // Out of sight until its morph puts it where it starts.
        view.visibility = View.VISIBLE
        view.alpha = 0f
        return view
    } finally { android.os.Trace.endSection() } }

    private fun dropFlight() {
        flight?.let(::recycleSmallView)
        flight = null
        flightFromSmall = false
        flightHome = HOME_SMALL
        flightOut = false
        flightLanding = false
        endPillLanding()
        if (landingBox != null) {
            landingBox = null
            smallIsland?.iconAtStart = false
            restoreSmallIslandShape()
        }
    }

    /** Where an island's picture, title and text land on a notification's row, and its corners. */
    private fun rowLanding(row: View, radius: Float = Main.notificationRowRadius(row)) = MiniCardMorph.Landing(
        // A focus template's own picture before any icon: searched in one pass, the header's
        // small app icon came first in the tree and the picture flew to it. From PR #15.
        findNamed(row, FOCUS_ART_NAMES) { it.width > 0 && it.height > 0 }
            ?: findNamed(row, ICON_NAMES) { it is ImageView },
        findNamed(row, TITLE_NAMES) { it is TextView },
        findNamed(row, TEXT_NAMES) { it is TextView },
        radius,
        dp(8f).toFloat(),
    )

    /** Where [key]'s island lands on its card: the media card's own elements, or its row's. */
    private fun landingFor(key: String, native: View) =
        if (key == MUSIC_ISLAND) MiniCardMorph.Landing.mediaCard(native) else rowLanding(native)

    private fun startNoteMorph(key: String, row: View, toRow: Boolean): Boolean {
        val useFlight = flight != null
        val view = (if (useFlight) flight else player) ?: return false
        val landing = landingFor(key, row)
        // The flight's end, both ways: its home - the small island's circle, or the pill.
        val home = flightHome
        val restBox: (() -> CoverMorphMotion.Box?)? = when {
            !useFlight -> null
            home == HOME_PILL -> { { player?.restBoxOnScreen() } }
            else -> { { smallBoxOnScreen() } }
        }
        view.alpha = 1f
        if (!useFlight) endRow()
        // A focus notification's second button as the pill has it at the flight's home end: the
        // big island's. The flight never set it and went without - out of the pill the button
        // vanished at once, and landing back the pill grew it in anew: a blink each way (2026-09-25).
        if (useFlight) view.setSecondShown(home == HOME_PILL && smallKey == null, animate = false)
        // Kept out of sight while it waited (rowWait); the morph saves the row's own alpha
        // and fades it in from there, in this same frame.
        showRow(row)
        // Opening, it goes to where the stack is settling its card, rows on their way out gone.
        if (toRow) {
            unpinCard()
            }
        openFrames = 0
        val next = MiniCardMorph(view, row, toRow, noteMorphListener(key), landing, restBox,
            circle = useFlight && home == HOME_SMALL,
            nativeDy = if (toRow) { { settleDy(row, emptyList()) } } else null,
            style = pillMorphStyle())
        morph = next
        noteSpan = noteDragSpan(row, useFlight && home == HOME_SMALL)
        val drag = noteDrag?.takeIf { it.key == key }
        if (useFlight && toRow && home == HOME_SMALL) {
            // The flight is the small island from here: one hands over to the other in place.
            smallIsland?.visibility = View.GONE
            smallGrowing = false
            Choreographer.getInstance().removeFrameCallback(smallGrowFrame)
        }
        if (drag != null) drag.span = noteSpan
        // The island's own nudge is the morph's from here, as the pill's is handed to the card's.
        if (drag != null && drag.opening) {
            if (flightFromSmall) clearSmallNudge() else player?.clearNudge()
        }
        val started = if (drag != null) next.startDragging() else next.start()
        if (started && toRow && key == STACK_ISLAND) showStackAsList("open")
        if (!started) {
            morph = null
            noteMorphKey = null
            noteDrag = null
            dropFlight()
            if (!toRow) takeIn(key)
            refresh()
            return false
        }
        if (drag != null) {
            if (drag.ended) {
                // The finger already let go, committed: it opens from where the pull left it.
                noteDrag = null
                val (p, nudge) = notePose(drag)
                next.drag(p, nudge, drag.nudgeX)
                next.release(drag.toRow, noteVelocity(drag))
                if (!drag.toRow) takeInEarly(key)
            } else applyNoteDrag()
        }
        // The small place, the pill's width and the small island's presence follow the flight:
        // freed (the next island comes up, or the pill takes the room back) or held (what is
        // there shrinks away for the flight coming in). A tap, or a pull already let go past
        // the threshold, is gone for good and frees its home at once.
        if (useFlight) {
            refresh()
            if (toRow && (drag == null || drag.ended && drag.toRow)) setFlightOut(true)
        }
        // The pill it left goes out of sight this frame, not the next.
        if (home == HOME_PILL) followShortcuts()
        return true
    }

    /** Frames of an opening note morph traced so far (`op mini`'s "o c=" lines). */
    private var openFrames = 0

    private fun noteMorphListener(key: String) = object : MiniCardMorph.Listener {
        /** The music out of a scene lands once the cover has let go of the lock screen. */
        override fun canSettle(morph: MiniCardMorph, toNative: Boolean) =
            key != MUSIC_ISLAND || toNative || !morphScene || !Main.coverSceneActive()

        override fun artBridged() = key == MUSIC_ISLAND && artBridged

        override fun onFrame(morph: MiniCardMorph, progress: Float) {
            if (key == STACK_ISLAND && this@MiniPlayerController.morph === morph) pileStack(progress, morph.miniEndBox())
            val f = flight ?: return
            if (morph.toNative && openFrames++ < 40) morph.containerBox()?.let { b ->
                trace("o c=${"%.3f".format(progress)} box=${b.cx().toInt()},${b.y.toInt()} ${b.w.toInt()}x${b.h.toInt()} " +
                    "fa=${"%.2f".format(f.alpha)} out=$flightOut nat=${morph.nativeBoxY()}")
            }
            if (this@MiniPlayerController.morph !== morph || flightOut) return
            if (progress > 0f) restFrames = 0 else restFrames++
            if (!morph.toNative && restFrames <= 10) morph.containerBox()?.let { b ->
                trace("f c=${"%.3f".format(progress)} box=${b.cx().toInt()},${b.w.toInt()}x${b.h.toInt()} " +
                    "fa=${"%.2f".format(f.alpha)} land=$flightLanding " + smallState())
            }
            val landing = !morph.toNative && progress < handoff(flightHome == HOME_PILL)
            if (landing != flightLanding) {
                flightLanding = landing
                // Shown at once, whole, with its own picture: it is what the flight becomes.
                if (landing) snapSmallOnce = true
                scheduleRefresh()
            }
            val box = if (landing) morph.containerBox() else null
            if (flightHome == HOME_PILL) {
                if (box != null) landOnPill(box) else endPillLanding()
            } else if (box != null) landOn(box)
            else if (landingBox != null) {
                // Turned back out: the small island goes back to waiting in its place.
                landingBox = null
                smallIsland?.iconAtStart = false
                restoreSmallIslandShape()
            }
            val a = if (landing && flightHome == HOME_PILL && colorOs()) 0f
                else if (landing) MiniCardMorph.smooth(0f, FLIGHT_HANDOFF, progress) else 1f
            if (kotlin.math.abs(f.alpha - a) > 0.002f) f.alpha = a
        }
        override fun onSettled(morph: MiniCardMorph, toNative: Boolean, completed: Boolean) {
            flushTurn(key)
            trace("settled toRow=$toNative completed=$completed " +
                (if (completed) "" else "why=${morph.lastCancel} ") + smallState())
            if (key == STACK_ISLAND) endPile(toNative)
            if (key == MUSIC_ISLAND) morphScene = false
            if (this@MiniPlayerController.morph === morph) this@MiniPlayerController.morph = null
            noteDrag = null
            val flew = flight != null
            val home = flightHome
            val oldSmall = smallKey
            noteMorphKey = null
            flightOut = false
            dropFlight()
            if (toNative) {
                // Out in the stack. From the small island the next one has already come up in
                // its place (updateSmallIsland); from the pill, the pill takes the next island,
                // growing back out of its end, and the small island stays as it is unless the
                // pill took it.
                // A flight - out of the small island, or a collapse let go back to its row -
                // leaves the pill as it is.
                if (!flew) selectedIsland = null
                refresh()
                if (!flew) startSwap(null, oldSmall, popIn = colorOs())
                // Held where it landed until the stack has it there too.
                nativeFor(key)?.let { pinCard(it, emptyList()) }
            } else {
                // Back in the row as the small island it landed as: the stack lets go of its row.
                // The morph has just put the row's alpha back, and the stack takes most of a
                // second to animate a removed row away: it stood there again, whole, after the
                // flight had landed (filmed 2026-09-25). Hidden until it is gone.
                // The music's card is put away by the pill being chosen again (updateVisibility).
                if (key != MUSIC_ISLAND) {
                    rowFor(key)?.let { hideRowUntilGone(it, key) }
                    // The stack gives it back a run of the pipeline later: until then the row
                    // keeps its place, or the small island showed the next one for a frame or two
                    // and then grew this one anew - the icon blinked on landing (2026-09-25).
                    markReturning(key)
                }
                takeIn(key)
                letGo(key)
                releasedFromPill -= key
                releasedFromSmall -= key
                if (flew && home == HOME_SMALL) {
                    preferredSmall = key
                    snapSmallOnce = true
                } else selectedIsland = key
                refresh()
            }
        }
    }

    /**
     * The pill under a flight landing on it: shown, with the notification it is taking back,
     * in the flight's shape frame by frame - the overshoot included - while the flight fades
     * off it, as the small island takes a flight landing on its circle.
     */
    private fun landOnPill(box: CoverMorphMotion.Box) {
        val view = player ?: return
        val first = pillLandingBox == null
        pillLandingBox = box
        if (!view.inMorph()) view.beginMorph(layoutOnly = true)
        view.setMorphFrame(box, box.h / 2f, 1f)
        // Whole on every frame it is landed on, not just the first: whatever was bringing its
        // content in while it was held (the switch that gave it back) is not done with it yet.
        view.setContentAlpha(1f)
        view.setContentBlur(0f)
        // Its second button as the flight landing on it has it: there, not growing in anew.
        if (first) view.setSecondShown(smallKey == null, animate = false)
        if (first) followShortcuts()
    }

    /**
     * How far from its end a flight gives way to the real island. The ColorOS capsule only at the
     * end itself, where the two are the same picture: laid out at rest over a flight still opening,
     * it was a second capsule in one frame, in and out as a held finger crossed the line
     * (120fps on a MIX Flip, 2026-12-20).
     */
    private fun handoff(ontoPill: Boolean) = if (ontoPill && colorOs()) 0.01f else FLIGHT_HANDOFF

    /** The flight has landed, or turned back: the pill's frame is its own again. */
    private fun endPillLanding() {
        if (pillLandingBox == null) return
        pillLandingBox = null
        // Anything else sizing the pill goes on from here; nothing else, its rest frame.
        if (swap == null && !rowAnimating) player?.endMorph()
        followShortcuts()
    }

    /** The small island takes the flight's shape this frame: room for it, then placed on it. */
    private fun landOn(box: CoverMorphMotion.Box) {
        val small = smallIsland ?: return
        val pad = dp(16f)
        val w = maxOf(discFrame(discDiameter()), (box.w + pad).roundToInt())
        val h = maxOf(discFrame(discDiameter()), (box.h + pad).roundToInt())
        // Only ever widened while landing: the shape shrinks inside the room it was given.
        if (landingBox == null || small.layoutParams.width < w || small.layoutParams.height < h) {
            resizeSmallIsland(small, maxOf(small.layoutParams.width, w),
                maxOf(small.layoutParams.height, h))
            smallWide = true
        }
        landingBox = box
        small.iconAtStart = true
        placeSmallIsland(null, small.transitionAlpha)
    }

    // ---- a finger pulling a notification island out

    /**
     * A notification island - the pill's or the small one - pulled up by the finger into its
     * row, as the music pill is pulled up into the media card. The row only exists once the
     * stack has been given the notification back, a frame or two later, so the finger is
     * followed from the start and the morph picks up wherever it has got to when the row is
     * there. Let go before then, the pull's own distance and speed decide.
     */
    private class NoteDrag(
        val key: String,
        val startY: Float,
        /** Up out of the island into its row; false for a row pulled down into its island. */
        val opening: Boolean,
        val threshold: Float,
        val nudgeLimit: Float,
    ) {
        var y = startY
        var nudgeX = 0f
        var ended = false
        /** The stack's list asked for: the pull went past its threshold. */
        var listAsked = false
        /** Where the lift sends it: its row (true) or its island. */
        var toRow = false
        /** Toward the far end, in pixels per second, as the lift measured it. */
        var speed = 0f
        /** The pull's length, from the island to the row: unknown (0) until the row is there. */
        var span = 0f

        fun pulled() = if (opening) startY - y else y - startY
    }

    private var noteDrag: NoteDrag? = null

    /** The running notification morph's pull length: what a finger catching it moves over. */
    private var noteSpan = 0f

    private fun spanOf(drag: NoteDrag) = drag.span.takeIf { it > 0f } ?: NOTE_SPAN_MIN_DP * density()

    /** The pull as the music's is posed (MiniPlayerRuntime.pose): progress, then nudge. */
    private fun notePose(drag: NoteDrag): Pair<Float, Float> = MiniPlayerRuntime.pose(drag.pulled(),
        !drag.opening, drag.threshold, spanOf(drag), drag.nudgeLimit)

    /** The lift's speed as the morph's progress speed. */
    private fun noteVelocity(drag: NoteDrag): Float =
        (if (drag.opening) drag.speed else -drag.speed) / spanOf(drag)

    /** A notification's morph, let go by a finger that caught it: to its row or its island. */
    private fun releaseNote(toRow: Boolean, velocity: Float) {
        morph?.release(toRow, velocity)
        noteMorphKey?.let { turnTo(it, toRow) }
        if (toRow && noteMorphKey == STACK_ISLAND) showStackAsList("turned out")
        // A flight headed out frees its home; headed home, it holds it again.
        setFlightOut(toRow)
    }

    fun beginNoteDrag(key: String, fromSmall: Boolean, startY: Float): Boolean {
        // Folded natively, a pull past the threshold opens the stack's list as a tap does; the
        // pull is taken (true) so nothing else runs under it, and the island springs back as it
        // goes.
        if (spread != null) return false
        if (key == STACK_ISLAND && LockIslands.foldsNatively()) {
            val finger = SpreadFinger(startY)
            // ColorOS: the capsule stays lifted where the finger has it and the morph carries that
            // lift on. Sprung home here and lifted again by the morph, it jumped (the user, 2026-10-25).
            if (colorOs()) player?.let { it.holdNudge(); finger.lift = -it.nudgeY } else player?.springNudgeBack(0f, 0f)
            springSmallNudgeBack(0f, 0f)
            MiniPlayerRuntime.noteTouch("spread pull lift=${"%.1f".format(finger.lift)}")
            openSpread("pull", finger)
            return true
        }
        if (noteMorphKey != null || morph != null || exchange != null) return false
        val view = player ?: return false
        if (view.visibility != View.VISIBLE) return false
        if (fromSmall && key != smallKey) return false
        if (!fromSmall && selectedIsland != key) return false
        // Another island out as its card: the pull opens this one in its stead, the two
        // exchanged on their own spring (not under the finger, which only asked for it).
        if (expandedKey()?.let { it != key } == true) {
            player?.springNudgeBack(0f, 0f)
            springSmallNudgeBack(0f, 0f)
            // The music left the cover for the island out now (a page opened from it): pulled
            // back up it goes into the cover, as a tap does. Exchanged as a plain card it came
            // up over the wallpaper with the cover still held off (#63).
            if (key == MUSIC_ISLAND && MiniPlayerRuntime.takeRestoreScene()) {
                openCover()
                return true
            }
            return startExchange(key)
        }
        if (prepareFlight(key) == null) return false
        // Rows still held hidden after a ColorOS fold keep the stack from laying the card out: it
        // sat 5000px down till their hold ran out, the flight waiting on it (traced 2026-10-25).
        foldHidden.strongCopy().forEach(::unholdFolded)
        endSwap()
        resetIslandDrag()
        // The island keeps following the finger until its row is there to morph into; its
        // nudge is handed to the morph then (startNoteMorph), as the pill's is to the card's.
        noteMorphKey = key
        flightFromSmall = fromSmall
        flightHome = if (fromSmall) HOME_SMALL else HOME_PILL
        flightOut = false
        noteDrag = NoteDrag(key, startY, opening = true,
            MiniPlayerRuntime.dragThresholdPx(density()), MiniPlayerRuntime.dragNudgePx(density()))
        letOut(key)
        rowWaitKey = key
        rowWaitSince = android.os.SystemClock.uptimeMillis()
        Choreographer.getInstance().postFrameCallback(rowWait)
        return true
    }

    fun noteDragMove(y: Float, nudgeX: Float = 0f) { android.os.Trace.beginSection("MC t.noteDragMove"); try {
        if (spreadFingerMove(y)) return
        val drag = noteDrag ?: return
        drag.y = y
        drag.nudgeX = nudgeX
        applyNoteDrag()
    } finally { android.os.Trace.endSection() } }

    /**
     * The finger is off: the music's lift decides (MiniPlayerRuntime.lift). Let go before the
     * row was there, the decision takes the shortest span a pull can have and the real one
     * sets the speed once the row is laid out (startNoteMorph) - with a 1px span, the flight
     * was once flung hundreds of times too fast (filmed 2026-09-25).
     */
    fun noteDragEnd(velocityY: Float, cancelled: Boolean) {
        if (spreadFingerEnd(velocityY, cancelled)) return
        val drag = noteDrag ?: return
        drag.ended = true
        val speed = if (drag.opening) -velocityY else velocityY
        val (toRow, _) = MiniPlayerRuntime.lift(drag.pulled(), speed, !drag.opening, drag.threshold,
            spanOf(drag), cancelled)
        drag.toRow = toRow
        drag.speed = if (drag.pulled() > drag.threshold) speed else 0f
        // Pulled up, the music opens on the cover's way in: back into the scene it came down
        // from, or else the player alone over the cover's blurred artwork - as the bare card it
        // stood over the plain wallpaper (the user, 2026-10-22). Decided at the let-go, as the
        // super island's releaseDrag does: entered as the pull began, the card jumped up with
        // the finger still on it (2026-10-24). Canvas keeps its own player.
        if (toRow && drag.opening && drag.key == MUSIC_ISLAND && !CanvasHostBridge.hasBackgroundScene() &&
            Main.sLockCover && Main.miniPlayerCanShow()) {
            if (!MiniPlayerRuntime.takeRestoreScene()) LockLyrics.setPlayerChosen(true)
            handler.post { Main.miniPlayerEnterCover() }
        }
        // Flung open short of the threshold: the list now, not once the card is there.
        if (toRow && drag.opening && drag.key == STACK_ISLAND && !drag.listAsked) {
            drag.listAsked = true
            showStackAsList("flung")
        }
        val running = morph
        if (running != null) {
            noteDrag = null
            releaseNote(toRow, noteVelocity(drag))
            return
        }
        if (!toRow && drag.opening) {
            // Let go short, before the row was even there: nothing opened.
            noteDrag = null
            abandonNoteMorph(drag.key)
        }
        // Headed for the row: its arrival opens it on its own.
    }

    private fun applyNoteDrag() {
        val drag = noteDrag ?: return
        // The list only once the pull means it: a pull let go short would have pressed the
        // clock down and let it back up for nothing.
        if (drag.key == STACK_ISLAND && drag.opening && !drag.listAsked && drag.pulled() > drag.threshold) {
            drag.listAsked = true
            showStackAsList("pulled")
        }
        if (drag.ended) return
        val running = morph
        if (running != null) {
            val (p, nudge) = notePose(drag)
            running.drag(p, nudge, drag.nudgeX)
            return
        }
        if (!drag.opening) return
        // No row to morph into yet: the island itself goes on following the finger, as far as
        // the morph would have carried it - rubber-banded to the threshold, then one to one.
        val pulled = drag.pulled()
        val up = if (pulled <= drag.threshold) MiniCardMorph.rubber(pulled.coerceAtLeast(0f), drag.nudgeLimit)
            else MiniCardMorph.rubber(drag.threshold, drag.nudgeLimit) + (pulled - drag.threshold)
        if (flightFromSmall) setSmallNudge(drag.nudgeX, -up) else player?.setNudge(drag.nudgeX, -up)
    }

    /** The row's arrival: how far the pull has to go, from the island's place to the row's. */
    private fun noteDragSpan(row: View, fromSmall: Boolean): Float {
        val start = (if (fromSmall) smallBoxOnScreen() else player?.restBoxOnScreen())?.y ?: return 1f
        val xy = IntArray(2).also(row::getLocationOnScreen)
        return kotlin.math.abs(start - xy[1]).coerceAtLeast(NOTE_SPAN_MIN_DP * density())
    }

    /** A notification that set out and did not open: back in the row as it was. */
    private fun abandonNoteMorph(key: String) {
        flushTurn(key)
        if (key == STACK_ISLAND) endPile(toRow = false)
        // Whatever the finger had pulled goes home.
        player?.springNudgeBack(0f, 0f)
        springSmallNudgeBack(0f, 0f)
        if (key != MUSIC_ISLAND) rowFor(key)?.let { hideRowUntilGone(it, key) }
        else transitionHeader()?.let(::showRow)
        rowWaitKey = null
        noteMorphKey = null
        dropFlight()
        takeIn(key)
        letGo(key)
        refresh()
    }

    /** A released notification's row under a point on screen, by key. */
    fun releasedRowAt(x: Float, y: Float): String? {
        val xy = IntArray(2)
        for (key in LockIslands.releasedKeys()) {
            // The stack island's rows are all its: the one under the finger leads it home.
            for (member in LockIslands.membersOf(key)) {
                val row = findRow(member)?.first ?: continue
                if (!row.isShown || row.width <= 0) continue
                row.getLocationOnScreen(xy)
                if (x >= xy[0] && x < xy[0] + row.width && y >= xy[1] && y < xy[1] + row.height) {
                    if (key == STACK_ISLAND && noteMorphKey != STACK_ISLAND) stackLeadKey = member
                    return key
                }
            }
        }
        return null
    }

    /** The list's own scroll: NSSL keeps it in mOwnScrollY, not in View.scrollY. Null unread. */
    private fun nativeScrollY(): Int? {
        val stack = notificationStack() ?: return null
        return (runCatching { Xp.callMethod(stack, "getOwnScrollY") }.getOrNull() as? Number)?.toInt()
            ?: (runCatching { Xp.getObjectField(stack, "mOwnScrollY") }.getOrNull() as? Number)?.toInt()
    }

    /** Where the lock screen rests the list, as the gesture's DOWN read it. */
    private var restScrollY: Float? = 0f
    private var listTopStrategy: Any? = null
    /** For the touch log: the scroll and rest last compared. */
    var lastScrollRead = "unread"
        private set

    /**
     * The list at its top ([MiniPlayerCollapseGesture.atListTop]). Its rest is 0 except with the
     * stack island opened out as the list, where the lock screen scrolls it down under the clock.
     */
    fun nativeStackAtTop(readRest: Boolean): Boolean {
        if (readRest) restScrollY = if (LockIslands.isReleased(STACK_ISLAND)) listRestScroll() else 0f
        val scrollY = nativeScrollY()
        lastScrollRead = "own=$scrollY/rest=$restScrollY"
        return MiniPlayerCollapseGesture.atListTop(scrollY, restScrollY)
    }

    /**
     * The LIST's resting scroll, as the lock screen works it out for a tap on its pile
     * (KeyguardNotificationClickToListStateStrategy): the list's origin less the target it
     * places the list's top at. Null when any of it cannot be read.
     */
    private fun listRestScroll(): Float? = runCatching {
        val model = containerModel() ?: return@runCatching null
        val sample = Xp.callMethod(Xp.callMethod(model, "getOnUpdateChildSampleStackInfo"), "getValue")
        val event = Xp.findClass("com.miui.systemui.notification.view.strategy.KeyguardStackStateChangeEvent", loader)
            .getField("CLICK_SHOW_LIST").get(null)
        val info = Xp.callMethod(model, "getKeyguardStackStatusInfo", sample, event)
        val focusHeight = (Xp.getObjectField(info, "focusNotifsHeight") as Number).toFloat()
        val origin = (Xp.callMethod(model, "positionWithoutMinScrollRange", focusHeight) as Number).toFloat()
        val strategy = listTopStrategy ?: Xp.findClass(
            "com.miui.systemui.notification.view.strategy.KeyguardNotificationClickToListStateStrategy", loader)
            .getDeclaredConstructor().newInstance().also { listTopStrategy = it }
        val top = (Xp.callMethod(strategy, "calculateTargetYPosition", info) as Number).toFloat()
        (origin - top).takeIf { it.isFinite() }?.coerceAtLeast(0f)
    }.onFailure { MiniPlayerRuntime.noteTouch("list rest unread: $it") }.getOrNull()

    /** The lock screen's notification stack, found once in the window. */
    private fun notificationStack(): ViewGroup? {
        (stackRef?.get() as? ViewGroup)?.takeIf { it.isAttachedToWindow }?.let { return it }
        val queue = ArrayDeque<View>()
        queue.add(host)
        while (queue.isNotEmpty()) {
            val v = queue.removeFirst()
            if (v.javaClass.name.endsWith("NotificationStackScrollLayout") && v is ViewGroup) {
                stackRef = WeakReference(v)
                return v
            }
            if (v is ViewGroup) for (i in 0 until v.childCount) queue.add(v.getChildAt(i))
        }
        return null
    }

    /** A notification's row in the stack, by its key. */
    private fun rowFor(key: String): View? = findRow(key)?.first

    /** [notificationStack], for MiniPlayerRuntime.stackForProbe. */
    fun stackForProbe(): ViewGroup? = notificationStack()

    fun spreadMotionForProbe(): String? {
        val pin = pinned?.get()?.let { "${it.translationY + pinnedDy},${it.translationY},$pinWant" }
        val s = spread ?: return pin?.let { "idle pin=$it" }
        val box = s.lead?.containerBox()
        val row = s.leadRow
        return "ph=${s.phase} p=${s.progress} fill=${s.footerFill} scroll=${NumState.position()} " +
            "goal=${s.cardsY} count=${s.notificationCount} held=${s.finger?.ended == false} v=${s.letGo?.velocity} " +
            "box=${box?.y},${box?.w},${box?.h} dest=${s.lead?.nativeBoxY()} " +
            "native=${row?.translationY},${row?.scaleX},${row?.transitionAlpha} " +
            "gesture=${MiniPlayerRuntime.stackGesture} up=${MiniPlayerRuntime.stackSwipedUp} " +
            "down=${MiniPlayerRuntime.stackPulledDown} drag=${stackDragged()} scrolling=${s.rearHandoff.scrolling} " +
            "over=${NumState.overScroll()} media=${s.media?.let { "${it.top},${it.dy},${rowHeight(it.native)}" }}" + " pin=$pin art=${CoverMorphLayer.motionForProbe()}"
    }

    fun rowTree(match: String): String {
        val stack = notificationStack() ?: return "no stack"
        val sb = StringBuilder()
        fun rows(v: View): List<View> = listOf(v) + childRows(v)
        for (i in 0 until stack.childCount) {
            val child = stack.getChildAt(i)
            if (!child.javaClass.name.contains("ExpandableNotificationRow")) continue
            for (row in rows(child)) {
                val key = rowKey(row) ?: continue
                if (match.isNotEmpty() && !key.contains(match)) continue
                val pub = runCatching { Xp.callMethod(row, "isShowingPublic") }.getOrNull()
                val sens = runCatching { Xp.callMethod(row, "getSensitive") }.getOrNull()
                sb.append("ROW ").append(key).append(" public=").append(pub).append(" sensitive=")
                    .append(sens).append(" top=").append(row.translationY.toInt()).appendLine()
                dumpTree(row, 1, sb)
                if (sb.length > 60000) return sb.append("...cut").toString()
            }
        }
        return if (sb.isEmpty()) "no row matches '$match'" else sb.toString()
    }

    private fun dumpTree(v: View, depth: Int, sb: StringBuilder) {
        if (depth > 22) return
        sb.append(" ".repeat(depth)).append(v.javaClass.simpleName)
        val id = runCatching { if (v.id > 0) v.resources.getResourceEntryName(v.id) else null }.getOrNull()
        if (id != null) sb.append(" #").append(id)
        sb.append(when (v.visibility) { View.VISIBLE -> ""; View.INVISIBLE -> " INV"; else -> " GONE" })
        if (v.alpha < 1f) sb.append(" a=").append("%.2f".format(v.alpha))
        if (v.transitionAlpha < 1f) sb.append(" ta=").append("%.2f".format(v.transitionAlpha))
        sb.append(' ').append(v.width).append('x').append(v.height)
            .append('@').append(v.left).append(',').append(v.top)
        when (v) {
            is android.widget.Chronometer -> sb.append(" CHRONO base=").append(v.base)
                .append(" down=").append(v.isCountDown).append(" text='").append(v.text).append("'")
            is android.widget.TextView -> sb.append(" '").append(v.text?.toString()?.take(60))
                .append("' sz=").append("%.0f".format(v.textSize)).append(" col=#")
                .append(Integer.toHexString(v.currentTextColor))
            is android.widget.ImageView -> v.drawable.let { d ->
                sb.append(" img=").append(d?.javaClass?.simpleName)
                    .append(' ').append(d?.intrinsicWidth).append('x').append(d?.intrinsicHeight)
            }
            is android.widget.ProgressBar -> sb.append(" progress=").append(v.progress).append('/').append(v.max)
            else -> {}
        }
        if (v.contentDescription != null) sb.append(" cd='").append(v.contentDescription.toString().take(40)).append("'")
        sb.appendLine()
        if (v is ViewGroup) for (i in 0 until v.childCount) dumpTree(v.getChildAt(i), depth + 1, sb)
    }

    /**
     * [key]'s row, and the stack's own row it is in: itself, or the group it is a child of. The
     * system groups an app's notifications by itself (高德's navigation came as two children of
     * an Aggregate_SilentSection summary), and looked for among the stack's rows alone a child
     * was never found: the media card's morph left its row standing, unfolded (2026-09-25).
     */
    private fun findRow(key: String): Pair<View, View>? {
        if (key == STACK_ISLAND) return findRow(stackLead() ?: return null)
        // Given back early and drawn on as a transient view: no longer among the stack's rows.
        kept[key]?.row?.takeIf { it.isAttachedToWindow }?.let { return it to it }
        val stack = notificationStack() ?: return null
        for (i in 0 until stack.childCount) {
            val child = stack.getChildAt(i)
            if (!child.javaClass.name.contains("ExpandableNotificationRow")) continue
            if (rowKey(child) == key) return child to child
            // One app, one row, as the stack groups them: a notification in a group is found as
            // the group's row, never its own child row. A child is not even drawn with the group
            // folded (the children's container INVISIBLE): three QQ messages grouped, the stack
            // island waited for a child that never came on screen and the tap did nothing, and
            // opened, the rows of one app were piled one by one (2026-09-26, the user's rule).
            for (sub in childRows(child)) if (rowKey(sub) == key) return child to child
        }
        return null
    }

    private fun rowKey(row: View): String? = runCatching {
        (Xp.getObjectField(Xp.callMethod(row, "getEntry"), "mSbn") as? android.service.notification.StatusBarNotification)?.key
    }.getOrNull()

    /** A group's rows for its children; none for a row that is not a group. */
    private fun childRows(row: View): List<View> = runCatching {
        (Xp.callMethod(row, "getAttachedChildren") as? List<*>)?.filterIsInstance<View>()
    }.getOrNull().orEmpty()

    /**
     * What the stack shows of [key] as a whole: its group's row - the group goes with its last
     * child - unless that group also holds [keep], the row an island is morphing with, which
     * would go with it: then the child's row alone.
     */
    private fun wholeRowFor(key: String, keep: View?): View? {
        val (row, top) = findRow(key) ?: return null
        if (row === top) return row
        return if (keep != null && isInside(keep, top)) row else top
    }

    private fun isInside(v: View, ancestor: View): Boolean {
        var p: View? = v
        while (p != null) {
            if (p === ancestor) return true
            p = p.parent as? View
        }
        return false
    }

    /** The first shown view under [root] with one of [names] as its id, breadth first. */
    private fun findNamed(root: View, names: Set<String>, kind: (View) -> Boolean): View? {
        val queue = ArrayDeque<View>()
        queue.add(root)
        while (queue.isNotEmpty()) {
            val v = queue.removeFirst()
            if (v.id != View.NO_ID && v.isShown && kind(v)) {
                val name = runCatching { v.resources.getResourceEntryName(v.id) }.getOrNull()
                if (name in names) return v
            }
            if (v is ViewGroup) for (i in 0 until v.childCount) queue.add(v.getChildAt(i))
        }
        return null
    }

    /** Rows this controller has made invisible (transitionAlpha 0), and what they had. */
    private val hiddenRows = java.util.WeakHashMap<View, Float>()

    private fun hideRow(row: View) {
        if (row in hiddenRows) return
        trace("hide ${shortName(row)}")
        hiddenRows[row] = row.transitionAlpha
        row.transitionAlpha = 0f
    }

    private fun showRow(row: View) {
        val was = hiddenRows.remove(row) ?: return
        trace("show ${shortName(row)} ta=$was")
        row.transitionAlpha = was
    }

    /**
     * A row going back into the row of islands: invisible for as long as the stack takes to
     * animate it away, its alpha given back after that. Not on detach: the stack re-adds a
     * removed row as a transient view for exactly that animation, so the detach comes first
     * and would show it again for it. Given back whatever happens, a row can never be left
     * invisible in a stack that shows it later - the cover's, the unlocked shade's.
     */
    private fun hideRowUntilGone(row: View, key: String) {
        hideRow(row)
        handler.postDelayed({
            // Released again meanwhile and waiting to be morphed: that morph gives it back.
            // Held for the media card's morph meanwhile: that morph's end gives it back.
            if (rowWaitKey != key && !(noteMorphKey == key && morph != null) && !rowsHeld()) showRow(row)
        }, ROW_GONE_MS)
    }

    /** A row's alpha as drawn: its own and every ancestor's up to the window. */
    private fun drawnAlpha(row: View): Float {
        var a = 1f
        var v: View? = row
        while (v != null) {
            a *= v.alpha * v.transitionAlpha
            v = v.parent as? View
        }
        return a
    }

    /**
     * Whether a row is there to be landed on: shown, drawn at least half there, and inside the
     * screen above the row of islands. Not the stack's folded state: it read true with the row
     * plainly drawn (alpha 1, 2026-09-25), and the tap went back into its island - it is only
     * logged now.
     */
    /** Every ancestor of [v] not VISIBLE, with its id, up to the window: what isShown tripped on. */
    private fun hiddenAncestors(v: View): String {
        val out = ArrayList<String>()
        var p: View? = v.parent as? View
        while (p != null) {
            if (p.visibility != View.VISIBLE) {
                val id = runCatching { if (p.id > 0) p.resources.getResourceEntryName(p.id) else null }.getOrNull()
                out += p.javaClass.simpleName + (id?.let { "#$it" } ?: "") + "=" + p.visibility
            }
            p = p.parent as? View
        }
        return if (out.isEmpty()) "none(attached=${v.isAttachedToWindow} win=${v.windowVisibility})" else out.joinToString(">")
    }

    /** Why rowOnScreen said no, for the touch log. */
    private fun offScreenWhy(row: View): String {
        val xy = IntArray(2).also(row::getLocationOnScreen)
        val parent = row.parent as? View
        return "${shortName(row)} v=${row.visibility} shown=${row.isShown} a=${"%.2f".format(row.alpha)} " +
            "ta=${"%.2f".format(row.transitionAlpha)} parentA=${parent?.let { "%.2f".format(drawnAlpha(it)) }} " +
            "y=${xy[1]} h=${row.height} laid=${row.isLaidOut} bottom=${player?.restBoxOnScreen()?.y?.toInt()} " +
            "folded=${stackFolded()} lead=${stackLead()?.let(::shortKey)} hiddenBy=" + hiddenAncestors(row) +
            (findRow(stackLead() ?: "")?.second?.takeIf { it !== row }?.let { top ->
                " group: v=${top.visibility} a=${"%.2f".format(top.alpha)} ta=${"%.2f".format(top.transitionAlpha)} " +
                    "h=${top.height} y=${IntArray(2).also(top::getLocationOnScreen)[1]} " +
                    "expanded=${runCatching { Xp.callMethod(top, "isGroupExpanded") }.getOrNull()}"
            } ?: "")
    }

    private fun rowOnScreen(row: View): Boolean {
        // The row's own alpha is the stack's fade-in (and our hiding): the morph owns it from
        // here. Its ancestors' are whether the stack shows it at all.
        val parent = row.parent as? View ?: return false
        if (!row.isShown || drawnAlpha(parent) < 0.5f) return false
        val xy = IntArray(2).also(row::getLocationOnScreen)
        val bottom = player?.restBoxOnScreen()?.y ?: host.height.toFloat()
        return xy[1] + row.height > 0 && xy[1] < bottom
    }

    /**
     * The stack folded into its "N notifications" count (KeyguardNotificationState.NUMBER),
     * read as Main.readFoldState reads it but from the stack itself: the media card it starts
     * from is not there with a row of islands showing. Null when it cannot be read.
     */
    private fun stackFolded(): Boolean? = runCatching {
        val stack = notificationStack() ?: return null
        val controller = Xp.getObjectField(stack, "mController")
        val injector = Xp.getObjectField(controller, "mNsslControllerInjector")
        val helper = Xp.getObjectField(injector, "numStateTouchHelper")
        val model = Xp.callMethod(Xp.getObjectField(helper, "notifContainerViewModel"), "get")
        Xp.callMethod(Xp.callMethod(model, "isInNumState"), "getValue") == true
    }.getOrNull()

    /** The stack's container model (NotificationContainerViewModel), as stackFolded reads it. */
    private fun containerModel(): Any? = runCatching {
        val stack = notificationStack() ?: return null
        val controller = Xp.getObjectField(stack, "mController")
        val injector = Xp.getObjectField(controller, "mNsslControllerInjector")
        val helper = Xp.getObjectField(injector, "numStateTouchHelper")
        Xp.callMethod(Xp.getObjectField(helper, "notifContainerViewModel"), "get")
    }.getOrNull()

    /** The keyguard stack's state - NUMBER, STACK or LIST (KeyguardNotificationState); null unread. */
    private fun stackState(model: Any? = containerModel()): String? = runCatching {
        (Xp.callMethod(Xp.callMethod(model ?: return null, "getCurrentsStackState"), "getValue") as Enum<*>).name
    }.getOrNull()

    /**
     * The stack island's rows laid out as the lock screen's own list, one row an app: the stack
     * asked to do what a tap on its pile does (NotificationRowViewBinder's click on a stacked row:
     * NotificationContainerViewModel._onClicked, read 2026-09-26). The keyguard then moves its
     * notifications' top up to the list's, the clock pressed down to its smallest for them
     * (KeyguardNotificationClickToListStateStrategy), and every row is laid out whole instead of
     * piled at the bottom. The rows' ends are read from where the stack draws them (pileStack,
     * settleDy), so they go to the list as it opens. Asked again for a while if the stack is not
     * a pile yet to be tapped - the rows only just given back - and never once it is a list.
     */
    private fun showStackAsList(why: String) {
        listAskedAt = android.os.SystemClock.uptimeMillis()
        listWhy = why
        listClicked = false
        handler.removeCallbacks(listAsk)
        listAsk.run()
    }

    /** A card on its way home from the stack that the stack still lays out; null when none. */
    private fun leavingCards(): String? {
        val x = exchange ?: return null
        for (m in x.movers.values) {
            if (!m.headedHome || m.key == STACK_ISLAND || m.key == MUSIC_ISLAND) continue
            // Told to the stack now, if its turn home was waiting: the list waits for it.
            flushTurn(m.key)
            val parent = m.native.parent as? ViewGroup ?: continue
            if (parent.indexOfChild(m.native) >= 0) return shortName(m.native)
        }
        return null
    }

    private var listAskedAt = 0L
    private var listWhy = ""

    /**
     * The stack has been sent its tap for this ask: once, never again. Sent every step while the
     * stack stayed a pile - one notification, which fits whole and has no list to open into - the
     * lock screen took each for a tap of the user's, and buzzed for every one (2026-09-26).
     */
    private var listClicked = false

    /** The stack's own answer to whether a tap on its pile opens the list; null unread. */
    private fun stackWantsList(model: Any): Boolean? = runCatching {
        Xp.callMethod(Xp.callMethod(model, "getShouldNotifClickToList"), "getValue") as? Boolean
    }.getOrNull()

    private val listAsk = object : Runnable {
        override fun run() {
            // Only while the stack island is out, or on its way.
            val out = noteMorphKey == STACK_ISLAND && morph?.toNative != false ||
                exchange?.let { x -> x.expanded == STACK_ISLAND || x.pending == STACK_ISLAND } == true ||
                noteMorphKey == null && exchange == null && expandedKey() == STACK_ISLAND
            if (!out) return
            val model = containerModel() ?: return
            val state = stackState(model)
            val waited = android.os.SystemClock.uptimeMillis() - listAskedAt
            // A card on its way home still laid out in the stack: the list is worked out once,
            // from the rows there as it is asked for (ClickToListStateStrategy), and a stopwatch
            // still among them had the list stop half way up - its card gone, the notifications'
            // top never worked out again (2026-09-26). Asked once that card is out of the layout.
            val leaving = leavingCards()
            when {
                state == "LIST" -> {
                    trace("list is up ($listWhy) after ${waited}ms")
                    return
                }
                leaving != null -> if (waited % 100L < LIST_ASK_STEP_MS) trace("list waits for $leaving")
                listClicked -> {}
                state == "STACK" && stackWantsList(model) == false -> {
                    // One notification, whole where it is: the stack keeps it so.
                    trace("list not wanted ($listWhy)")
                    return
                }
                state == "STACK" -> runCatching {
                    listClicked = true
                    // SystemUI's own Unit, not ours: the module's kotlin is another class loader's,
                    // and whatever collects the click may cast what it is sent. The name put
                    // together here: as a constant in Class.forName, R8 rewrote it to the module's
                    // own obfuscated Unit ("hc2", ClassNotFoundException - 2026-09-26).
                    val unit = Class.forName(listOf("kotlin", "Unit").joinToString("."), false,
                        model.javaClass.classLoader).getField("INSTANCE").get(null)
                    Xp.callMethod(Xp.getObjectField(model, "_onClicked"), "tryEmit", unit)
                    trace("list asked ($listWhy) at ${waited}ms")
                }.onFailure { trace("list ask failed: $it") }
            }
            if (waited < LIST_ASK_MS) handler.postDelayed(this, LIST_ASK_STEP_MS)
            else trace("list not up ($listWhy): state=$state")
        }
    }

    // ------------------------------------------------------------ the shortcut discs

    private val discs = arrayOfNulls<ShortcutDisc>(2)

    /** The lock screen is locked with the mini player on: the discs go behind the buttons. updateVisibility. */
    private var discsWanted = false

    /**
     * There is a row - an island, or one out as its row - and so something for the full-screen
     * AOD to keep the buttons for (holdButtonsThroughDoze). With none, the doze takes the buttons
     * and their discs out as it always has.
     */
    private var rowWanted = false

    private val squeeze = MiniSqueeze(dp(MiniPlayerGeometry.DISC_GAP_DP).toFloat()) { onSqueezeFrame() }
    private val buttonSqueeze = arrayOf(Matrix(), Matrix())
    private val buttonSqueezeSet = BooleanArray(2)
    /** What each button's matrix was last written as: a write invalidates the button, so only a change is written. */
    private val buttonSqueezeLast = arrayOf(FloatArray(9), FloatArray(9))
    private val buttonSqueezeValues = FloatArray(9)
    private val discPoint = FloatArray(2)
    private val discUnit = FloatArray(4)
    private val discRest = FloatArray(2)

    private fun button(side: Int) = if (side == 0) left else right

    /** A disc is a circle as tall as the pill. */
    private fun discDiameter(): Int = (dp(configuredHeightDp) * pillSizeScale()).roundToInt()

    /** The disc's frame: room for its widest swelling and squeeze around the circle. */
    private fun discFrame(d: Int): Int = (d * DISC_FRAME).toInt()

    private fun onSqueezeFrame() {
        if (player?.visibility == View.VISIBLE) followShortcuts()
        updateDiscs()
    }

    /** A finger down on, or off, the pill ([side] PRESS_PILL) or a disc. */
    fun press(side: Int, down: Boolean) {
        when (side) {
            MiniPlayerRuntime.PRESS_PILL -> squeeze.pressPill(down)
            MiniPlayerRuntime.PRESS_SMALL -> squeeze.pressSmall(down)
            else -> squeeze.pressDisc(side, down)
        }
    }

    /**
     * Which disc's button a point is on, if its disc is showing: the icon, or the
     * shortcut_view_*_layout around it, which is what takes the tap.
     */
    fun discAt(x: Float, y: Float): Int? = (0..1).firstOrNull {
        if (discs[it]?.visibility != View.VISIBLE) return@firstOrNull false
        val icon = button(it)
        val frame = (icon.parent as? View)?.takeIf { p ->
            runCatching { p.resources.getResourceEntryName(p.id) }.getOrNull()?.endsWith("_layout") == true
        }
        onButton(icon, x, y) || frame != null && onButton(frame, x, y)
    }

    /**
     * Each disc on its button as the button is drawn - its centre, zoom and fade through
     * everything the OEM animates it with (the swipe away, the doze) - then flattened or swollen
     * by the squeeze. The button takes the same squeeze on top of its own motion through its
     * animation matrix, which the OEM does not write and drawnCentre does not read.
     */
    private fun updateDiscs() {
        // First, so that the discs below see the buttons as they will be drawn.
        holdButtonsThroughDoze()
        // The torch's and the camera's circles: ColorOS's are smaller than the capsule is tall.
        val d = shortcutDiameter()
        val frame = discFrame(d)
        followHost.reset()
        host.transformMatrixToGlobal(followHost)
        val parent = discParent()
        discToScreen.reset()
        parent.transformMatrixToGlobal(discToScreen)
        val placed = followHost.invert(hostInverse) && discToScreen.invert(discInverse)
        for (side in 0..1) {
            val button = button(side)
            val shown = placed && discsWanted && button.isShown && button.width > 0 && button.height > 0
            var disc = discs[side]
            if (!shown) {
                if (disc != null && disc.visibility != View.GONE) disc.visibility = View.GONE
                clearButtonSqueeze(side)
                continue
            }
            if (disc == null) {
                disc = ShortcutDisc(context)
                discs[side] = disc
            }
            if (!discInPlace(disc, parent)) {
                (disc.parent as? ViewGroup)?.removeView(disc)
                parent.addView(disc, layerSlot(parent), ViewGroup.LayoutParams(frame, frame))
            }
            if (disc.layoutParams.width != frame || disc.layoutParams.height != frame) {
                disc.layoutParams = disc.layoutParams.apply { width = frame; height = frame }
            }
            disc.dress(MiniPlayerRuntime.materialGeneration) { MiniPlayerRuntime.material(it, loader) }
            if (disc.visibility != View.VISIBLE) disc.visibility = View.VISIBLE
        }
        // The squeeze from this frame's row, then the discs from the squeeze - in that order, or
        // the discs are a frame behind the pill that is pushing them.
        squeezeScene(d.toFloat())
        for (side in 0..1) {
            val button = button(side)
            val disc = discs[side]?.takeIf { it.visibility == View.VISIBLE } ?: continue
            // In the disc's own parent's pixels: whatever that parent is doing - the doze's zoom
            // on keyguard_root_view - the disc is already drawn with.
            if (!drawnCentre(button, discPoint, discInverse)) continue
            val zoom = drawnZoom(button, discInverse)
            val outward = if (side == 0) -1f else 1f
            val cx = discPoint[0] + outward * squeeze.discShift(side) * d * zoom
            // The doze's "gone" is judged on the fade on screen; what is written is the part
            // below the parent, which applies the rest itself.
            val fade = if (unheldInDoze(chainFade(button)) == 0f) 0f
                else chainFade(button, disc.parent as? View ?: host)
            // Placed and zoomed with the button; its squeeze is its shape, at its own pixels.
            var tx = cx - frame / 2f - disc.left
            var ty = discPoint[1] - frame / 2f - disc.top
            // At rest on whole pixels, as the pill (MiniPlayerView.rest): the glass is drawn on
            // the pixel grid and the outline clip is not, so a disc left on a half pixel had its
            // rim cut into steps on one side - a button centre at x.5 on a 1280px screen
            // (warsaw, 2026-09-30), while the pill beside it on whole pixels was smooth.
            if (kotlin.math.abs(zoom - 1f) < 0.0005f && squeeze.discShift(side) == 0f) {
                tx = kotlin.math.round(tx)
                ty = kotlin.math.round(ty)
                if (disc.translationX != tx) disc.translationX = tx
                if (disc.translationY != ty) disc.translationY = ty
            }
            setIfChanged(disc, tx, ty, zoom, zoom, fade)
            disc.setShape((d * squeeze.discScaleX(side)).roundToInt().coerceIn(1, frame),
                (d * squeeze.discScaleY(side)).roundToInt().coerceIn(1, frame))
            squeezeButton(side, button, d)
        }
    }

    // ---- the torch and the camera through the doze

    /**
     * The doze does not put the torch and the camera away: it leaves them shown and fades
     * their chain out to a hundredth (`op mini` discs trace, 2026-09-25). The row keeps them:
     * every frame of the doze, before it is drawn, each view from a button's image up to the
     * keyguard's root is put back to full alpha over whatever the doze's animation wrote there
     * this frame - so the buttons are the lock screen's own, drawn as ever, and their discs
     * simply stay on them. The first version drew the glyphs itself onto the discs instead:
     * too big, the torch's half clear, and a flash at every hand-over.
     *
     * After the wake it lets go only once the lock screen's own alpha has been back at full
     * for a moment: it can show a button whole for a frame and then start fading it in from
     * nothing, and let go on that frame the buttons would drop with it.
     */
    private var holdButtons = false
    private var holdSince = 0L
    private var backSince = 0L

    private fun holdButtonsThroughDoze() {
        val root = followRoot?.get()
        val now = android.os.SystemClock.uptimeMillis()
        if (MiniPlayerScene.fullScreenAodActive && rowWanted && root != null) {
            holdButtons = true
            holdSince = now
        }
        if (!holdButtons) return
        // Any other AOD is the OEM's: its fade is let through (unheldInDoze).
        if (MiniPlayerScene.customAodActive) {
            holdButtons = false
            backSince = 0L
            return
        }
        // The pad up with the hold still on, put up by something other than a swipe (letGoOnDrag).
        if (!MiniPlayerScene.aodActive && Main.bouncerShown()) {
            letGoOfButtons("bouncer")
            return
        }
        // The lower of the two chains as the doze left it this frame, before it is put back.
        var natural = 1f
        for (side in 0..1) {
            var v: View? = findImage(button(side)) ?: button(side)
            while (v != null && v !== root && v !== host) {
                natural = min(natural, v.alpha * v.transitionAlpha)
                if (v.alpha < 1f) v.alpha = 1f
                if (v.transitionAlpha < 1f) v.transitionAlpha = 1f
                v = v.parent as? View
            }
        }
        if (MiniPlayerScene.aodActive) {
            backSince = 0L
            return
        }
        if (natural < 0.99f) backSince = 0L
        else if (backSince == 0L) backSince = now
        if (backSince != 0L && now - backSince > HOLD_SETTLE_MS || now - holdSince > HOLD_MAX_MS ||
            !discsWanted) {
            holdButtons = false
            backSince = 0L
        }
    }

    /**
     * The swipe up within the wake's hold: it let go only once the buttons had been back at full
     * for a while, or two seconds on - and while the swipe faded them it never was, so every
     * frame it wrote them back to 1 and the pill stayed on the held branch, deaf to the row's
     * fade. The torch, the camera and the pill stood over the PIN pad on the first swipe after
     * the wake, and were gone on the next (reported 2026-10-07). A drag past the slop, not the
     * DOWN: a double tap to wake lands in the wake's fade-in, and letting go there drops the
     * buttons to it. True once past the slop, whether or not there was a hold.
     */
    fun letGoOnDrag(dx: Float, dy: Float): Boolean {
        if (kotlin.math.hypot(dx, dy) <= ViewConfiguration.get(context).scaledTouchSlop) return false
        letGoOfButtons("swipe")
        return true
    }

    /**
     * The lock screen is leaving: the buttons are the OEM's again, and the pill follows the row's
     * fade from this frame rather than waiting for it to come back to full - it will not, until
     * the pad is put away.
     */
    private fun letGoOfButtons(why: String) {
        if (MiniPlayerScene.aodActive || !holdButtons && !rowHeldOff) return
        holdButtons = false
        backSince = 0L
        rowHeldOff = false
        MiniPlayerRuntime.noteTouch("buttons let go: $why")
    }

    /**
     * The row at rest, in host pixels, for the squeeze: the pill's rest frame with its nudge
     * (or a morph's container as drawn) and each showing disc on its button's laid-out centre.
     */
    private fun squeezeScene(d: Float) {
        fun disc(side: Int): CoverMorphMotion.Box? {
            if (discs[side]?.visibility != View.VISIBLE) return null
            restCentre(button(side), discRest)
            return CoverMorphMotion.Box(discRest[0] - d / 2f, discRest[1] - d / 2f, d, d)
        }
        val hostXY = IntArray(2).also(host::getLocationOnScreen)
        // A flight's morph is the flight's, and the small island's view in a group is not the
        // pill's: the row pressing on the discs is still the pill's.
        val running = pillMorph()
        val view = player
        val pill: CoverMorphMotion.Box? = when {
            running != null -> running.containerBox()?.let {
                CoverMorphMotion.Box(it.x - hostXY[0], it.y - hostXY[1], it.w, it.h)
            }
            view != null && view.visibility == View.VISIBLE -> view.restBoxOnScreen()?.let {
                CoverMorphMotion.Box(it.x - hostXY[0] + view.nudgeX, it.y - hostXY[1] + view.nudgeY,
                    it.w, it.h)
            }
            else -> null
        }
        // The small island at rest where the finger has it; the row is worked out from the two.
        // Only one that has settled counts: one still appearing or leaving sits in the place the
        // pill is taking over from it, and by design the two overlap there - read as a press, the
        // pill's give snapped to its 6% cap in a single frame every time a pull reached the row's
        // end (measured 2026-09-29, `op mini` islandDrag: sq 0.999 -> 0.934 in 6ms, five pulls
        // running). The list's own idiom for a small island really there (showing).
        // The pill only meets it while it gives (setScene); a morph in the pill's place does not.
        val small = smallIsland?.takeIf { it.visibility == View.VISIBLE && swap == null &&
            landingBox == null && (!smallGrowing || smallGrow.atRest()) }
            ?.let { CoverMorphMotion.Box(smallRest[0] - d / 2f + smallNudgeX(),
                smallRest[1] - d / 2f + smallNudgeY(), d, d) }
        // Not the pill's, but no less in the way: a notification's island on its way up out of
        // the row or down into it - a flight, the other half of a group, an exchange's movers -
        // swept through the discs, the pill and the small island without touching them (reported
        // 2026-09-30). It pushes each away from the place it leaves or comes home to, and not
        // the one whose place that is: that one is its own.
        squeezePushers.clear()
        fun mover(m: MiniCardMorph?) {
            if (m == null || m === running) return
            val it = m.containerBox() ?: return
            val box = CoverMorphMotion.Box(it.x - hostXY[0], it.y - hostXY[1], it.w, it.h)
            val endX = m.miniEndBox()?.cx()?.minus(hostXY[0]) ?: box.cx()
            fun away(b: CoverMorphMotion.Box?) = b != null && (endX < b.x || endX > b.x + b.w)
            squeezePushers += MiniSqueeze.Pusher(box, endX, away(pill), away(small))
        }
        mover(morph)
        mover(group?.follower)
        exchange?.movers?.values?.forEach { if (it.morph !== morph) mover(it.morph) }
        squeeze.setScene(pill, running == null, disc(0), disc(1), small, squeezePushers)
    }

    private val squeezePushers = ArrayList<MiniSqueeze.Pusher>(4)

    /**
     * The button rides on its disc in its own slot: moved with it, and swollen or shrunk about
     * its drawn centre there. Both count - a disc only pushed aside, not flattened, left its
     * icon behind when only the scale was checked.
     */
    private fun squeezeButton(side: Int, button: View, d: Int) {
        // The glyph shrinks with its circle (shortcutScale).
        val k = squeeze.iconScale(side) * shortcutScale()
        val outward = if (side == 0) -1f else 1f
        // The disc's shift in the button's own pixels: the button's own scale, not its row's.
        val shift = outward * squeeze.discShift(side) * d * button.scaleX
        if (kotlin.math.abs(k - 1f) < 0.0005f && kotlin.math.abs(shift) < 0.25f) {
            clearButtonSqueeze(side)
            return
        }
        val m = buttonSqueeze[side]
        m.setScale(k, k, button.translationX + button.width / 2f,
            button.translationY + button.height / 2f)
        m.postTranslate(shift, 0f)
        // A disc held flattened at rest is the same matrix every frame; written each time, it
        // redrew the lock screen every vsync with nothing moving.
        m.getValues(buttonSqueezeValues)
        if (buttonSqueezeSet[side] && buttonSqueezeValues.contentEquals(buttonSqueezeLast[side])) return
        System.arraycopy(buttonSqueezeValues, 0, buttonSqueezeLast[side], 0, 9)
        button.setAnimationMatrix(m)
        buttonSqueezeSet[side] = true
    }

    private fun clearButtonSqueeze(side: Int) {
        if (!buttonSqueezeSet[side]) return
        buttonSqueezeSet[side] = false
        button(side).setAnimationMatrix(null)
    }

    /** How much a view is scaled on screen, every ancestor's transform included. */
    private fun drawnZoom(v: View, inverse: Matrix = hostInverse): Float {
        scratch.reset()
        v.transformMatrixToGlobal(scratch)
        scratch.postConcat(inverse)
        discUnit[0] = 0f
        discUnit[1] = 0f
        discUnit[2] = 1f
        discUnit[3] = 0f
        scratch.mapPoints(discUnit)
        return kotlin.math.hypot(discUnit[2] - discUnit[0], discUnit[3] - discUnit[1])
    }

    /** A view's fade on screen: its own and every ancestor's, up to the host. */
    /**
     * A doze that does not hold the buttons (holdButtonsThroughDoze) - any AOD but the
     * full-screen one, or that one with no row - takes the pill, the small island and the discs
     * out on the lock screen's own fade, with the buttons. That fade ends near a hundredth, not
     * at nothing; the rest is taken to nothing, so no glass is left on the AOD. Their islands
     * stay as they are - hiding the pill instead let every island's notification back into the
     * stack for the doze and out again at the wake.
     */
    private fun unheldInDoze(fade: Float): Float =
        if (MiniPlayerScene.aodActive && !holdButtons && fade < DOZE_GONE) 0f else fade

    private fun chainFade(v: View, upTo: View = host): Float {
        var fade = 1f
        var cur: View? = v
        while (cur != null && cur !== upTo && cur !== host) {
            fade *= cur.alpha * cur.transitionAlpha
            cur = cur.parent as? View
        }
        return fade
    }

    /** Only real changes: each write invalidates, and a disc at rest must not redraw. */
    private fun setIfChanged(v: View, tx: Float, ty: Float, sx: Float, sy: Float, alpha: Float) {
        if (kotlin.math.abs(v.translationX - tx) > 0.25f) v.translationX = tx
        if (kotlin.math.abs(v.translationY - ty) > 0.25f) v.translationY = ty
        if (kotlin.math.abs(v.scaleX - sx) > 0.0005f) v.scaleX = sx
        if (kotlin.math.abs(v.scaleY - sy) > 0.0005f) v.scaleY = sy
        if (kotlin.math.abs(v.alpha - alpha) > 0.002f) v.alpha = alpha
    }

    private fun removeDiscs() {
        squeeze.reset()
        for (side in 0..1) {
            clearButtonSqueeze(side)
            discs[side]?.let { d -> runCatching { (d.parent as? ViewGroup)?.removeView(d) } }
            discs[side] = null
        }
    }

    /** keyguard_bottom_area above the torch, and keyguard_root_view above that. */
    private fun findRow(): View? {
        var row: View? = null
        var v: View? = left
        while (v != null && v !== host) {
            val name = runCatching { v.resources.getResourceEntryName(v.id) }.getOrNull()
            if (name == "keyguard_bottom_area" && row == null) row = v
            if (name == "keyguard_root_view") followRoot = WeakReference(v)
            v = v.parent as? View
        }
        return row ?: left.parent as? View
    }

    private var recheckPosted = false
    private var recheckAt = 0L

    /**
     * The MIX Flip 2 builds a new pair of buttons each time it is closed or opened and drops the
     * old one: measured off buttons no longer on screen, the pill went to the top. Checked on the
     * first frame the held pair is gone.
     */
    private fun recheckIfDetached() {
        if (recheckPosted || left.isAttachedToWindow && right.isAttachedToWindow) return
        // Folded, the cover screen's pair is never shown and no move comes: a tree walk at most
        // every 100 ms, not every frame.
        val now = android.os.SystemClock.uptimeMillis()
        if (now - recheckAt < 100L) return
        recheckAt = now
        recheckPosted = true
        host.post { recheckPosted = false; if (!destroyed) MiniPlayerRuntime.recheckShortcuts(host) }
    }

    init {
        host.clipChildren = false
        host.clipToPadding = false
        prefs.registerOnSharedPreferenceChangeListener(prefListener)
        host.viewTreeObserver.addOnPreDrawListener(preDraw)
        left.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> schedulePosition() }
        right.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> schedulePosition() }
        runCatching { sessions?.addOnActiveSessionsChangedListener(sessionListener, null, handler) }
        LockIslands.addListener(islandListener)
        // Posted: run here, it came before the properties declared below this block were
        // made, and failed on the first of them (focusLotties) every time SystemUI started.
        scheduleRefresh()
    }

    fun destroy() {
        compactAnimator?.cancel()
        compactAnimator = null
        destroyed = true
        prefs.unregisterOnSharedPreferenceChangeListener(prefListener)
        runCatching { host.viewTreeObserver.removeOnPreDrawListener(preDraw) }
        runCatching { sessions?.removeOnActiveSessionsChangedListener(sessionListener) }
        runCatching { controller?.unregisterCallback(mediaListener) }
        followLive(null)
        morph?.cancel()
        if (piles.isNotEmpty() || pileMoving) finishPile(true)
        // Each of these ends itself once its own state has, but some wait on a frame of a tree
        // this runtime no longer watches: gone with it, not left asking for vsyncs.
        Choreographer.getInstance().let { c ->
            listOf(pulseFrame, smallNudgeFrame, swapFrame, rowFrame, appearFrame, smallGrowFrame,
                pileSettle, spreadFrame, switchWait, rowWait).forEach(c::removeFrameCallback)
        }
        // The waits for a row would otherwise go on to open it, on a controller already gone;
        // and a card still pinned is the stack's again, drawn where the stack has it.
        rowWaitKey = null
        unpinCard()
        if (spread != null) {
            spread?.items?.forEach { it.morph?.cancel() }
            spread?.takeIf { it.leadView != null }?.let { s ->
                s.lead?.cancel()
                s.leadView?.let(::recycleSmallView)
            }
            spread = null
            LockIslands.setSpread(false)
        }
        restoreHeader()
        removeDiscs()
        LockIslands.removeListener(islandListener)
        LockIslands.setActive(false)
        LockIslands.stopFolding()
        removeSmallIsland()
        dropFlight()
        spareViews.forEach { runCatching { host.removeView(it) } }
        spareViews.clear()
        footBlur?.let { runCatching { host.removeView(it) } }
        footBlur = null
        oldContent?.let { runCatching { host.removeView(it) } }
        oldContent = null
        player?.let { runCatching { host.removeView(it) } }
        player = null
        controller = null
        handler.removeCallbacksAndMessages(null)
    }

    /** The pill counts with or without an island in it, so that one coming or going moves nothing. */
    fun rowBoxOnScreen(): android.graphics.RectF? {
        val pill = pillRest(false) ?: return null
        val discs = listOf(left, right).filter(::placesRow).map { restCentre(it) }
        val r = shortcutDiameter() / 2f
        val top = minOf(pill.centerY - pill.height / 2f, discs.minOfOrNull { it[1] - r } ?: Float.MAX_VALUE)
        val box = if (discs.size < 2) android.graphics.RectF(0f, top, 0f, pill.centerY)
            else android.graphics.RectF(discs.minOf { it[0] } - r, top, discs.maxOf { it[0] } + r, pill.centerY)
        val at = IntArray(2).also(host::getLocationOnScreen)
        return box.apply { offset(at[0].toFloat(), at[1].toFloat()) }
    }

    /** On screen: the pill's centre, width and height, the discs' diameter and centres (0 for one switched off), ColorOS. */
    fun rowGeometry(): FloatArray? {
        val pill = pillRest(false) ?: return null
        val at = IntArray(2).also(host::getLocationOnScreen)
        fun x(v: View) = if (placesRow(v)) at[0] + restCentre(v)[0] else 0f
        return floatArrayOf(at[0] + pill.centerX, at[1] + pill.centerY, pill.width.toFloat(), pill.height.toFloat(),
            shortcutDiameter().toFloat(), x(left), x(right), if (colorOs()) 1f else 0f)
    }

    fun shortcutGeometry(): FloatArray? {
        if (host.width <= 0 || left.width <= 0 || right.width <= 0) return null
        val l = restCentre(left)
        val r = restCentre(right)
        val li = iconSize(left)
        val ri = iconSize(right)
        return floatArrayOf(host.width.toFloat(), l[0], l[1], li[0], li[1], r[0], r[1], ri[0], ri[1])
    }

    /**
     * The glyph inside a shortcut button, as drawn: its image fitted into the padded box, then
     * only the part that has ink. The drawable's own box carries a wide transparent margin -
     * taken whole, the preview drew the icons several times too big. 0 if there is none.
     */
    private fun iconSize(v: View): FloatArray {
        val image = findImage(v) ?: return floatArrayOf(0f, 0f)
        val w = (image.width - image.paddingLeft - image.paddingRight).toFloat()
        val h = (image.height - image.paddingTop - image.paddingBottom).toFloat()
        val d = image.drawable
        val iw = d.intrinsicWidth.toFloat()
        val ih = d.intrinsicHeight.toFloat()
        if (w <= 0f || h <= 0f || iw <= 0f || ih <= 0f) return floatArrayOf(0f, 0f)
        val k = min(w / iw, h / ih)
        return runCatching { inkSize(d, (iw * k).toInt(), (ih * k).toInt()) }.getOrNull()
            ?: floatArrayOf(0f, 0f)
    }

    /** The opaque extent of a drawable drawn at this size, in pixels. */
    private fun inkSize(d: android.graphics.drawable.Drawable, w: Int, h: Int): FloatArray? {
        if (w <= 0 || h <= 0) return null
        val copy = d.constantState?.newDrawable(context.resources)?.mutate() ?: return null
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        try {
            copy.setBounds(0, 0, w, h)
            copy.draw(android.graphics.Canvas(bitmap))
            val row = IntArray(w)
            var minX = w
            var maxX = -1
            var minY = h
            var maxY = -1
            for (y in 0 until h) {
                bitmap.getPixels(row, 0, w, 0, y, w, 1)
                for (x in 0 until w) {
                    if ((row[x] ushr 24) < INK_ALPHA) continue
                    if (x < minX) minX = x
                    if (x > maxX) maxX = x
                    if (y < minY) minY = y
                    if (y > maxY) maxY = y
                }
            }
            if (maxX < minX || maxY < minY) return null
            return floatArrayOf((maxX - minX + 1).toFloat(), (maxY - minY + 1).toFloat())
        } finally {
            bitmap.recycle()
        }
    }

    /** A pixel this opaque counts as the glyph's ink. */
    private val INK_ALPHA = 40

    private fun findImage(v: View): ImageView? {
        if (v is ImageView && v.drawable != null && v.visibility == View.VISIBLE) return v
        if (v !is ViewGroup) return null
        for (i in 0 until v.childCount) findImage(v.getChildAt(i))?.let { return it }
        return null
    }

    // ---- the landing, frame by frame, for `op mini`

    private val landTrace = ArrayDeque<String>()

    /** Frames the running notification morph has spent at its island's end. */
    private var restFrames = 0

    private fun trace(what: String) {
        landTrace.addLast("${android.os.SystemClock.uptimeMillis() % 100000} $what")
        while (landTrace.size > 600) landTrace.removeFirst()
    }

    /** The small island and the row as they stand this frame, in host pixels. */
    private fun smallState(): String {
        val v = smallIsland ?: return "no small"
        val pill = player
        return "sk=${smallKey?.takeLast(6)} v=${v.visibility} a=${"%.2f".format(v.alpha)} " +
            "ta=${"%.2f".format(v.transitionAlpha)} tx=${v.translationX.toInt()} l=${v.left} " +
            "w=${v.width}/${v.layoutParams.width} rest=${smallRest[0].toInt()} " +
            "pill=${pill?.left?.plus(pill.translationX)?.toInt()}+${pill?.width}/${pill?.layoutParams?.width} " +
            "row=${rowLeft.value.toInt()}+${rowWidth.value.toInt()}>${rowWidth.target.toInt()} " +
            "grow=$smallGrowing:${"%.2f".format(smallGrow.value)} keys=${islandKeys.size} ret=${returning.size} " +
            "held=${pillHeld()} pta=${"%.2f".format(pill?.transitionAlpha ?: -1f)} " +
            "pca=${"%.2f".format(pill?.contentAlphaNow() ?: -1f)} fca=${"%.2f".format(flight?.contentAlphaNow() ?: -1f)} " +
            "ghost=${ghostPill?.let { "${it.visibility}/${"%.2f".format(it.alpha)}/${it.width}" }} swap=${swap?.smallMode}"
    }

    fun describe(): String {
        val islands = describeSpread() + " rowAnim=$rowAnimating swap=${swap != null} noteMorph=${noteMorphKey != null} " +
            "flight=${flight != null} drag=${noteDrag != null} ${player?.touchState()} " +
            "out=${expandedKey()?.takeLast(12)} xchg=${exchange?.let { x -> "out=${x.expanded?.takeLast(6)} pend=${x.pending?.takeLast(6)} " +
                "seats=${x.seats?.big?.takeLast(6)}/${x.seats?.small?.takeLast(6)} " +
                x.movers.values.joinToString(" ") { moverState(it) } }} " +
            "row=${islandKeys.size} sel=${selectedIsland?.takeLast(24)} " +
            "small=${smallKey?.takeLast(24)} smallShown=${smallIsland?.visibility == View.VISIBLE} " +
            "follow=$followBranch " + describeStackRows()
        val v = player ?: return islands + "no pill"
        val xy = IntArray(2).also(v::getLocationOnScreen)
        val icons = "pillArt=[${v.artworkState()}] smallIcon=[${smallIsland?.iconState()}] " +
            focusLotties.entries.joinToString(" ") { (owner, held) ->
                val d = held.second.drawable
                val shownIn = when (owner) {
                    is MiniPlayerView -> owner.artworkDrawable.let { it === d || it === lottieWatches[d] }
                    else -> d?.callback != null
                }
                "lottie[${if (owner === v) "pill" else owner.javaClass.simpleName} ${held.first} " +
                    "anim=${runCatching { Xp.callMethod(held.second, "isAnimating") }.getOrNull()} " +
                    "p=${runCatching { Xp.callMethod(held.second, "getProgress") }.getOrNull()} " +
                    "vis=${d?.isVisible} cb=${d?.callback?.javaClass?.simpleName} " +
                    "shown=$shownIn]"
            } + liveArts.entries.joinToString(" ", prefix = " ") { (owner, held) ->
                "live[${if (owner === v) "pill" else owner.javaClass.simpleName} ${held.first} " +
                    "attached=${held.second.isAttachedToWindow} shown=${held.second.isShown} " +
                    "${held.second.width}x${held.second.height}]"
            } + " lottieWhy=[$focusLottieWhy] failed=$focusLottieFailed lottieLog=[" +
            synchronized(lottieLog) { lottieLog.joinToString(" ; ") } + "] "
        val h = header?.get()
        return islands + icons + "pill v=${v.visibility} a=${v.alpha} ta=${v.transitionAlpha} at=${xy[0]},${xy[1]} " +
            "${v.width}x${v.height} morph=${morph != null} header=" +
            (if (h == null) "none" else "v=${h.visibility} a=${h.alpha} ta=${h.transitionAlpha}") +
            " last=[$lastPresentationLog] || land: " + landTrace.joinToString(" ; ")
    }
    fun nativeHeaderHidden(): Boolean = nativeSuppressionRequested
    fun visibleHeightDp(): Float = configuredHeightDp

    fun transitionActive(): Boolean = morph != null
    /**
     * Only the media card's own morph lets the OEM show it. [morph] is a notification's too: while
     * one opened or went home, the stack's setVisibility(VISIBLE) on the header went through, and
     * with notifications coming one after another the card flashed up (the user, 2026-09-26).
     * Whose morph it is, is told the same way as cardMoving in updateVisibility.
     */
    fun hardSuppressionActive(): Boolean = nativeSuppressionRequested &&
        (morph == null || noteMorphKey != null && noteMorphKey != MUSIC_ISLAND)

    /** A morph into the cover or the lyrics landed on the card at this uptime, the scene not up yet. */
    private var sceneLandedAt = 0L

    private val morphListener = object : MiniCardMorph.Listener {
        /** A scene exit hands the pill back only once the cover has let go of the lock screen. */
        override fun canSettle(morph: MiniCardMorph, toNative: Boolean) =
            toNative || !morphScene || !Main.coverSceneActive()

        override fun artBridged() = artBridged

        override fun onFrame(morph: MiniCardMorph, progress: Float) = groupFrame(morph)

        override fun onSettled(morph: MiniCardMorph, toNative: Boolean, completed: Boolean) {
            if (this@MiniPlayerController.morph !== morph) return
            this@MiniPlayerController.morph = null
            // Into the cover or the lyrics: landed on the card a moment before the scene has
            // the lock screen, the pill was the lock screen's again for those frames and came
            // up bare between the torch and the camera - its artwork still in the flight
            // (filmed 2026-09-25). It stays down until the scene is up, or not coming.
            if (toNative && morphScene) sceneLandedAt = android.os.SystemClock.uptimeMillis()
            morphScene = false
            Xp.log("MCMini: container morph ${if (completed) "landed" else "cancelled"} " +
                "at ${if (toNative) "native" else "mini"}")
            endGroup(toNative)
            position()
            updateVisibility()
        }
    }

    /**
     * The music on its way up into the cover in a switch, and the cover asked to go: the island
     * that came down into the pill goes back up as its card and the music comes home. The
     * caller is taking the cover away itself, so the music's way home is not the cover's to end
     * again (sendDown turns the scene for a mover whose card is the cover).
     */
    private fun turnSwitchOutOfCover(x: Switch, music: Mover): Boolean {
        val big = x.seats?.big?.takeIf { it != MUSIC_ISLAND } ?: return false
        music.cover = false
        requestUp(x, big, fromPill = true, cover = false)
        MiniPlayerRuntime.noteTouch("cover out turns the switch: ${big.takeLast(6)} up, music home")
        return true
    }

    /**
     * Starts, or turns round, the container morph. A dynamic switch goes wherever the selection
     * now points; a scene route needs the mini player to be the selected presentation.
     */
    fun beginTransition(toNative: Boolean, scene: Boolean): Boolean {
        morph?.let { running ->
            running.aim(toNative)
            morphScene = scene
            // A flight turned round holds its home again, or frees it.
            if (noteMorphKey == MUSIC_ISLAND) setFlightOut(toNative)
            return true
        }
        // The music exchanged into the cover with the island out, or out of it for an island
        // opened there: the exchange is the scene's morph - when it is going the scene's way.
        if (scene) exchange?.takeIf { it.has(MUSIC_ISLAND) }?.let { x ->
            val m = x.movers[MUSIC_ISLAND]
            when {
                toNative || m != null && m.headedHome -> return true
                // Pulled down out of the cover while the switch still had the music on its way
                // up into it: taken as going the scene's way, the switch landed the music as the
                // cover's card, the cover went, and the music was left out as a card nobody
                // showed - in neither the pill nor the card (filmed 2026-09-29 20:54, 460ms after
                // the switch). Turned round now, as a tap on the pill turns a switch.
                m?.morph != null -> return turnSwitchOutOfCover(x, m)
                // Already landed as the cover's card, the rest still moving: they land now, and
                // the music flies home as it does with no switch.
                else -> {
                    x.movers.values.toList().forEach { it.morph?.cancel() }
                    if (exchange != null) return false
                }
            }
        }
        val view = player ?: return false
        val token = controller?.sessionToken ?: return false
        // The card already chosen: nothing to become.
        if (scene && MiniPlayerRuntime.nativeRequested(token)) return false
        if (!view.isAttachedToWindow || !Main.miniPlayerMorphAllowed()) return false
        val native = transitionHeader() ?: return false
        if (scene && othersBesideMusic()) return startSceneFlight(native, toNative)
        // A switch still settling is finished where it was headed: the card morph has the pill.
        val next = prepareGroup(native, toNative) ?: return false
        morph = next
        morphScene = scene
        if (!next.start()) {
            morph = null
            morphScene = false
            endGroup(!toNative)
            Xp.log("MCMini: no geometry for a morph; switching in place")
            updateVisibility()
            return false
        }
        return true
    }

    fun pill(): MiniPlayerView? = player

    /** The music's island - the pill or the small island, whichever holds it - drawn centre. */
    fun musicIslandCentreOnScreen(): FloatArray? {
        val v: View = when (MUSIC_ISLAND) {
            selectedIsland -> player
            smallKey -> smallIsland
            else -> null
        }?.takeIf { it.isShown && it.isAttachedToWindow && it.width > 0 } ?: return null
        val m = Matrix()
        v.transformMatrixToGlobal(m)
        val out = floatArrayOf(v.width / 2f, v.height / 2f)
        m.mapPoints(out)
        val onScreen = IntArray(2)
        val inWindow = IntArray(2)
        v.getLocationOnScreen(onScreen)
        v.getLocationInWindow(inWindow)
        out[0] += (onScreen[0] - inWindow[0]).toFloat()
        out[1] += (onScreen[1] - inWindow[1]).toFloat()
        return out
    }

    /**
     * The music's island at rest: the small island's circle when the music sits there, else the
     * pill's rest box - the music is in its card now, so neither is drawn where it will be.
     */
    fun pillTopOnScreen(): Float? = player?.takeIf { it.visibility == View.VISIBLE }?.restBoxOnScreen()?.y

    fun musicIslandHomeOnScreen(): FloatArray? {
        val box = if (smallKey == MUSIC_ISLAND && smallIsland != null) smallBoxOnScreen()
            else player?.restBoxOnScreen() ?: return null
        return floatArrayOf(box.cx(), box.cy())
    }

    /** The row can be shown and touched: with music, the media card has to be up; without, not. */
    private fun canShow(): Boolean =
        // The music on its way in or out of its card or the cover is not the row's to gate: the
        // row takes taps meanwhile, to turn the switch round (2026-09-25).
        if (islandKeys.firstOrNull() == MUSIC_ISLAND && exchange == null && noteMorphKey != MUSIC_ISLAND)
            Main.miniPlayerCanShow() else Main.miniPlayerIslandsCanShow()

    /** A morph moving on its springs under this point - the switch's, or a scene's. */
    /** A notification's morph is not the music's to catch: its drag engine would drive it wrong. */
    fun catchableAt(x: Float, y: Float): Boolean = noteDrag == null && morph?.catchableAt(x, y) == true

    /** Whether the running morph belongs to a cover or lyrics entry or exit. */
    fun morphIsScene(): Boolean = morph != null && morphScene

    /** Lets go of a caught scene morph toward an end, the scene itself decided by the caller. */
    fun releaseMorph(toNative: Boolean, velocity: Float) {
        morph?.release(toNative, velocity)
        if (noteMorphKey == MUSIC_ISLAND) setFlightOut(toNative)
    }

    fun grabMorph(): MiniCardMorph.Grab? = morph?.grab()

    fun cardAbovePill(): Boolean {
        // A notification's row is always above its island.
        if (noteMorphKey != null) return true
        val pill = player?.restBoxOnScreen() ?: return true
        val card = transitionHeader() ?: return true
        val xy = IntArray(2).also(card::getLocationOnScreen)
        return xy[1] <= pill.y
    }

    /** Where a cover flight starts or lands: the artwork as a running morph draws it, else its slot. */
    fun artworkRestBox(): CoverMorphMotion.Box? = morph?.artworkBox()
        ?: exchange?.movers?.get(MUSIC_ISLAND)?.morph?.artworkBox()
        ?: musicSmallArtBox()
        ?: player?.artworkRestBoxOnScreen()

    /**
     * The music resting as the small island: its picture's place in the circle. The cover pulled
     * down into the small island flew on to the pill's artwork slot once the exchange had ended
     * - the pill holding a notification by then - and faded out over it (filmed 2026-09-25).
     */
    private fun musicSmallArtBox(): CoverMorphMotion.Box? {
        if (smallKey != MUSIC_ISLAND || smallIsland == null || pillShowsMusic) return null
        val b = smallBoxOnScreen()
        val side = b.h * MiniCardMorph.CIRCLE_ICON_SHARE
        return CoverMorphMotion.Box(b.x + (b.w - side) / 2f, b.y + (b.h - side) / 2f, side, side)
    }

    fun artworkRadius(): Float? = musicSmallArtBox()?.let { it.h / 2f } ?: player?.artworkRestRadius()

    fun setArtBridged(bridged: Boolean) {
        artBridged = bridged
        applyArtBridge()
    }

    /**
     * Hides the artwork the cover's copy stands in for, wherever the music is drawn now. Asked
     * again whenever that changes under a running flight: into the cover out of an exchange,
     * the bridge was set once while the exchange still waited for the card - the pill, still the
     * music's, was hidden - and the island that landed in the pill had its icon hidden with it
     * until the flight ended (filmed 2026-09-25, Amap in the pill with no icon).
     */
    private fun applyArtBridge() {
        val bridged = artBridged
        // The music's artwork: the small island's view's while the music is the small island.
        val small = group?.takeIf { it.musicSmall }?.smallView
        small?.setArtworkHidden(bridged)
        // The music as a flight: the flight's artwork is the one the cover's stands in for.
        val flying = flight?.takeIf { noteMorphKey == MUSIC_ISLAND }
            ?: exchange?.movers?.get(MUSIC_ISLAND)?.view
        flying?.setArtworkHidden(bridged)
        // Where the music comes to rest, hidden too till the cover's copy has landed: the pill
        // a flight lands on is shown under it before the end, and the small island takes over
        // from its flight at the same point - both drew the music's picture there while the
        // cover's was still on its way down, two pictures at once (filmed 2026-09-25, 22:44).
        player?.setArtworkHidden(bridged && small == null && pillShowsMusic)
        smallIsland?.setIconHidden(bridged && smallKey == MUSIC_ISLAND)
    }

    private fun transitionHeader(): View? {
        val current = header?.get()?.takeIf { it.isAttachedToWindow }
            ?: Main.miniPlayerMediaHeader()
        if (current != null) header = WeakReference(current)
        return current
    }

    fun wantsNativeArtworkGesture(): Boolean {
        val token = controller?.sessionToken
        return config.getBoolean(MiniPlayerConfig.ENABLED) &&
            MiniPlayerRuntime.nativeRequested(token) &&
            Main.miniPlayerCanShow()
    }

    fun density(): Float = context.resources.displayMetrics.density

    /** The dynamic switch can be pulled from this end right now. */
    fun canDrag(fromNative: Boolean, small: Boolean = false): Boolean {
        if (!config.getBoolean(MiniPlayerConfig.ENABLED) || morph != null || spread != null) return false
        // With other islands in the row the music goes out and back as a flight, as they do.
        if (musicFlies() || exchange != null) return false
        // Only the music island has a card to open into - in the pill, or as the small island.
        if (!fromNative && (if (small) smallKey != MUSIC_ISLAND else !selectedIsMusic())) return false
        val token = controller?.sessionToken ?: return false
        if (!Main.miniPlayerMorphAllowed()) return false
        return MiniPlayerRuntime.nativeRequested(token) == fromNative
    }

    /** How far apart the pill and the card are: what a full pull covers. */
    fun dragSpan(): Float? {
        if (noteMorphKey != null) return noteSpan.takeIf { it > 0f }
        val pill = player?.restBoxOnScreen() ?: return null
        val card = transitionHeader() ?: return null
        val xy = IntArray(2).also(card::getLocationOnScreen)
        return kotlin.math.abs(pill.y - xy[1]).coerceAtLeast(160f * density())
    }

    fun beginDragMorph(fromNative: Boolean): Boolean { android.os.Trace.beginSection("MC beginDragMorph"); try {
        if (player == null) return false
        val native = transitionHeader() ?: return false
        // Starts at the end it was pulled from; release() aims it once the lift decides.
        val next = prepareGroup(native, toNative = !fromNative) ?: return false
        morph = next
        morphScene = false
        if (!next.startDragging()) {
            morph = null
            endGroup(toNative = fromNative)
            updateVisibility()
            return false
        }
        return true
    } finally { android.os.Trace.endSection() } }

    fun dragTo(progress: Float, nudge: Float, nudgeX: Float) {
        morph?.drag(progress, nudge, nudgeX)
    }

    /** The lift: the choice follows where the container is going, then the springs. */
    fun releaseDrag(toNative: Boolean, velocity: Float) {
        if (noteMorphKey != null) {
            releaseNote(toNative, velocity)
            return
        }
        val token = controller?.sessionToken
        // Pulled up with no scene to go back to: the player alone, over the cover's blurred
        // artwork - as the native card it stood on the plain wallpaper (the user, 2026-10-22).
        val backIntoScene = toNative && (MiniPlayerRuntime.takeRestoreScene() ||
            (Main.sLockCover && Main.miniPlayerCanShow()).also { if (it) LockLyrics.setPlayerChosen(true) })
        if (!backIntoScene && token != null) {
            if (toNative) MiniPlayerRuntime.chooseNative(token) else MiniPlayerRuntime.chooseMini(token)
        }
        morph?.release(toNative, velocity)
        if (backIntoScene) {
            // Back into the cover or the lyrics the moment the lift says it is going up - not
            // once the card has landed: the clock, the wallpaper and the artwork start with the
            // card's last stretch. The scene's own entry finds this morph running and takes it
            // over (beginTransition), and its artwork leaves from where the pill's is drawn.
            Main.miniPlayerEnterCover()
        }
    }

    fun takesRows(): Boolean = config.getBoolean(MiniPlayerConfig.ENABLED) && LockIslands.notes.isNotEmpty()

    fun pillOnlyNotifications(): Boolean =
        config.optBoolean(MiniPlayerConfig.ENABLED) && config.optBoolean(MiniPlayerConfig.PILL_ONLY_NOTIFICATIONS)

    fun wantsCardSwipe(): Boolean {
        if (!config.getBoolean(MiniPlayerConfig.ENABLED)) return false
        // Out as the stack's list, a pull down on the media card is the list's to fold, the
        // whole row coming home with it; taken as the card's, it was cancelled out from under
        // the stack and nothing folded.
        if (spread != null) return false
        val current = controller ?: return false
        if (!isUsable(current)) return false
        return Main.coverModeOn() || wantsNativeArtworkGesture()
    }

    fun preferMini() {
        controller?.sessionToken?.let { token ->
            MiniPlayerRuntime.chooseMini(token)
        }
    }

    /**
     * The pill, when it is showing, takes touches and the point is on it - or near it: the
     * pill is a small target, and a swipe up that began just off it went to swipe-to-unlock.
     * The margin stops short of the torch and camera buttons, which keep their own touches.
     */
    fun touchTarget(x: Float, y: Float): MiniPlayerView? {
        val view = player ?: return null
        if (editButtonUp()) return null
        val d = density()
        val xy = IntArray(2).also(view::getLocationOnScreen)
        // From just above the pill to the bottom of the screen - a thumb starts a swipe low -
        // and across to the torch and camera, which keep their own touches.
        val lx = buttonEdge(left, inner = true) ?: (xy[0] - 8f * d)
        val rx = buttonEdge(right, inner = false) ?: (xy[0] + view.width + 8f * d)
        // Down to the bottom of the screen, but not from on the fingerprint sensor, which the
        // row is lifted off where it lies under it (#66): a finger put there is unlocking.
        val inside = x >= minOf(lx, xy[0].toFloat()) && x < maxOf(rx, xy[0] + view.width.toFloat())
            && y >= xy[1] - 36f * d && y < host.height
            && fingerprintInHost()?.contains(x.toInt(), y.toInt()) != true
        // The small island first: the camera's button (its shortcut_view_right_layout above
        // all) reaches well past its disc, over the small island's right half. Asked second, a
        // tap there was the camera's - and opened it (filmed 2026-09-25). Taken here, the whole
        // gesture is the row's and the button never hears of it.
        val onSmall = smallIslandAt(x, y)
        if (!onSmall && (!inside || onButton(left, x, y) || onButton(right, x, y))) return null
        // ColorOS: a finger on the capsule while the list is still folding into it - the fold is
        // done at once and the pull is the capsule's. Refused, it went to the stack itself and
        // the list came up HyperOS's way, the capsule a blurred empty glass (2026-10-21).
        spread?.takeIf { colorOs() && it.phase == SPREAD_CLOSING && it.fold != null }?.let {
            // The stack folded at once too: left to its own folme scroll, HyperOS's pile stood
            // there for up to a second with no island in the pill, and a light pull found nothing
            // to open (filmed 2026-10-22).
            if (NumState.inNumber != true) NumState.goTo("NUMBER", anim = false, why = "touched while folding")
            endSpread(folded = true, why = "touched while folding")
            // The row is not put back till the stack reads folded (~0.3 s on), and refresh left
            // the pill shut till then: the pull went to swipe-to-unlock (filmed 2026-10-22).
            if (canShow() && !MiniPlayerScene.aodActive) view.setInteractionsEnabled(true)
        }
        val refused = when {
            view.visibility != View.VISIBLE -> "hidden"
            !view.isAttachedToWindow -> "detached"
            morph != null -> "morph running"
            !view.acceptsTouch() -> "not interactive (canShow=${canShow()} " +
                "aod=${MiniPlayerScene.aodActive})"
            else -> null
        }
        if (refused != null) {
            // The finger was meant for the pill and went to swipe-to-unlock: say why.
            Xp.log("MCMini: down on the pill not taken: $refused")
            MiniPlayerRuntime.noteTouch("refused: $refused")
            return null
        }
        return view
    }

    /**
     * Right above the lock screen's own layer, not at the top of the window: the shade and the
     * control centre are drawn after it, and their blur covers the pill as it covers the torch
     * and camera. Added last, the pill sat above both, sharp - and was hidden for them instead.
     * A morph lifts it over the card for as long as it runs (MiniPlayerView.beginMorph).
     */
    private fun lockScreenLayerIndex(): Int {
        val at = lockScreenLayerSlot()
        return if (at >= host.childCount) at else at + 1
    }

    /** The lock screen's own layer in the host. */
    private fun lockScreenLayerSlot(): Int = layerSlot(host)

    /** Where in [parent] the child holding the buttons is: the discs go right before it. */
    private fun layerSlot(parent: ViewGroup): Int {
        var v: View = left
        while (true) {
            val up = v.parent as? View ?: return parent.childCount
            if (up === parent) {
                val at = parent.indexOfChild(v)
                return if (at < 0) parent.childCount else at
            }
            v = up
        }
    }

    /**
     * The discs' parent: keyguard_root_view, not the window root, when the buttons are in it.
     *
     * Under the buttons is not enough - the lock screen's depth cut-out (the wallpaper's subject,
     * deducted_image_view in keyguard_panel_view) is drawn in keyguard_root_view too, after
     * everything before that view in the root and before the buttons' keyguard_bottom_area. A disc
     * in the root, right before keyguard_root_view, was drawn under the subject: wherever the
     * subject reached the torch or the camera, that part of the disc was gone and the icon sat on
     * the picture (#18, measured: the disc's pixels over the subject equal the subject's). Right
     * before the buttons' own branch in keyguard_root_view it is over the subject and under the
     * icon, and otherwise stacked exactly as the buttons are, the shade's blur included.
     */
    private fun discParent(): ViewGroup {
        val root = followRoot?.get() as? ViewGroup ?: return host
        var v: View? = left
        while (v != null && v !== host) {
            if (v === root) return root
            v = v.parent as? View
        }
        return host
    }

    /** Right before the buttons' branch in [parent], with nothing but the other disc between. */
    private fun discInPlace(disc: View, parent: ViewGroup): Boolean {
        if (disc.parent !== parent) return false
        val slot = layerSlot(parent)
        val at = parent.indexOfChild(disc)
        if (at < 0 || at >= slot) return false
        for (i in at + 1 until slot) if (parent.getChildAt(i) !is ShortcutDisc) return false
        return true
    }

    /** The torch's right edge or the camera's left edge, where the pill's touch area stops. */
    private fun buttonEdge(button: View, inner: Boolean): Float? {
        if (!button.isShown || button.width <= 0) return null
        val xy = IntArray(2).also(button::getLocationOnScreen)
        return if (inner) (xy[0] + button.width).toFloat() else xy[0].toFloat()
    }

    private fun onButton(button: View, x: Float, y: Float): Boolean {
        if (!button.isShown || button.width <= 0) return false
        val xy = IntArray(2).also(button::getLocationOnScreen)
        return x >= xy[0] && x < xy[0] + button.width && y >= xy[1] && y < xy[1] + button.height
    }

    fun showMiniPlayer() {
        if (!wantsNativeArtworkGesture()) return
        controller?.sessionToken?.let(MiniPlayerRuntime::selectMini)
    }

    fun refresh() {
        if (Looper.myLooper() != Looper.getMainLooper()) { scheduleRefresh(); return }
        runCatching { refreshUnsafe() }.onFailure { Xp.w("MCMini: refresh failed: $it") }
    }

    private fun scheduleRefresh() {
        if (refreshPosted) return
        refreshPosted = true
        handler.post { refreshPosted = false; refresh() }
    }

    private fun refreshUnsafe() { android.os.Trace.beginSection("MC refresh"); try {
        lottiesFollowDoze()
        if (configStale) {
            configStale = false
            config = JSONObject(MiniPlayerConfig.fromPreferences(prefs))
            configuredHeightDp = MiniPlayerConfig.visibleHeightDp(config.toString())
            LockIslands.setNotificationStyle(config.optInt(MiniPlayerConfig.NOTIFICATION_STYLE),
                config.optBoolean(MiniPlayerConfig.ALLOW_BOTTOM_STACK))
        }
        val config = this.config
        forceHeaderRefresh = true
        val enabled = config.getBoolean(MiniPlayerConfig.ENABLED)
        if (!enabled) MiniPlayerRuntime.resetDynamicChoice("feature disabled")
        if (!enabled) {
            islandKeys = emptyList()
            player?.visibility = View.GONE
            hideSmallIsland()
            LockIslands.setActive(false)
            LockIslands.stopFolding()
            restoreHeader()
            return
        }
        // Active-session lists can be momentarily empty while a player advances its queue. Keep a
        // still-usable controller instead of flashing the vendor card during that bookkeeping gap.
        val chosen = traced("MC r.choose") { chooseController() ?: controller?.takeIf(::isUsable) }
        if (chosen?.sessionToken != controller?.sessionToken) {
            val previous = controller
            if (chosen == null && previous != null && !isUsable(previous)) {
                MiniPlayerRuntime.endSession(previous.sessionToken, "playback inactive")
            }
            runCatching { previous?.unregisterCallback(mediaListener) }
            controller = chosen
            runCatching { chosen?.registerCallback(mediaListener, handler) }
            followLive(chosen)
            cachedCover = null
            // Another player: its artwork, not the last one's.
            thumbShown = null
            lastTrack = ""
        }
        // Keep the spread's seats frozen; only the island left in the pill is rebound.
        spread?.let { s ->
            if (s.rowSeats != null) {
                val music = controller?.takeIf(::isUsable)
                val note = selectedIsland?.let(LockIslands::noteFor)
                val showsMusic = selectedIsMusic() && music != null
                if (selectedIsMusic() && music != null) {
                    trackMusic(music)
                    bindMusic(player ?: return, music, config)
                } else if (note != null) bindNote(player ?: return, note, config)
                pillShowsMusic = showsMusic
                pillUnbound = !selectedIsMusic() && note == null
                updateVisibility()
                schedulePosition()
            }
            return
        }
        val musicMoving = group != null || musicComingDown || morph != null && noteMorphKey == null ||
            noteMorphKey == MUSIC_ISLAND || exchange?.has(MUSIC_ISLAND) == true
        // No music island without its card: a session outlives a dismissed card, and the row
        // kept an island for it that no card would ever be there to back.
        val music = traced("MC r.music") {
            controller?.takeIf(::isUsable)?.takeIf { Main.miniPlayerMediaCardPresent() || musicMoving }
        }
        val notes = traced("MC r.notes") { LockIslands.notes }
        // One island out as its card, the rest in the row (the super island's expanded state):
        // the music out as the media card leaves the row to the notifications. Alone, it keeps
        // the row as it always has - the card or the pill, one or the other. Moving between
        // the two it keeps its place until it lands.
        // The cover is the music's card as much as the media card is.
        val carded = music != null &&
            (MiniPlayerRuntime.nativeRequested(music.sessionToken) || Main.coverModeOn())
        val others = notes.isNotEmpty() || returning.isNotEmpty() || exchange != null ||
            noteMorphKey.let { it != null && it != MUSIC_ISLAND }
        val musicInRow = music != null && (!carded || !others || musicMoving)
        // Known before this run, the row's and those out as their cards (islandOrder).
        val keysBefore = islandKeys
        val orderBefore = islandOrder
        // The row: the music first, then the notifications in LockIslands' order.
        islandKeys =(if (musicInRow) listOf(MUSIC_ISLAND) else emptyList()) + notes.map { it.key }
        // Two can be on their way back at once: a tap mid-switch brings one down as another lands.
        val now = android.os.SystemClock.uptimeMillis()
        returning.entries.removeAll { (key, since) ->
            notes.any { it.key == key } || now - since > RETURN_WAIT_MS || !Main.keyguardLocked()
        }
        for (key in returning.keys) islandKeys = keptInPlace(islandKeys, key)
        // A notification on its way out to its row, or in from it, stays in the pill till it lands.
        noteMorphKey?.let { key -> islandKeys = keptInPlace(islandKeys, key) }
        // Every island of a switch holds its place in the row till it is over.
        exchange?.let { x -> for (key in x.keys()) islandKeys = keptInPlace(islandKeys, key) }
        // Islands out as their cards keep their places too, for when they come back.
        var order = islandKeys
        // A new island in the row comes up beside the first, swiped alone or not.
        if (aloneFirst != null && islandKeys.any { it !in islandOrder }) aloneFirst = null
        for (k in islandOrder) {
            if (k !in order && (LockIslands.isReleased(k) || k == MUSIC_ISLAND && carded)) {
                order = keptInPlace(order, k)
            }
        }
        islandOrder = order
        noteMorphKey?.let { key ->
            // The pill itself morphing: it keeps what it is showing. Under a flight it goes on
            // being the row's (the island beside the flight can take it).
            if (flight == null) {
                updateSmallIsland(music, notes)
                applyArtBridge()
                updateVisibility()
                schedulePosition()
                return
            }
        }
        if (islandKeys.isEmpty() || rowGoing(music)) {
            // Not put away here: updateVisibility does it, and on a lock screen that stays it
            // goes back into its circle first. Set GONE here, the torch's island switched off
            // with a double tap was gone in one frame, the way back never started.
            hideSmallIsland()
            restoreHeader()
            updateVisibility()
            return
        }
        val lost = selectedIsland != null && selectedIsland !in islandKeys
        val shown = player?.takeIf { it.visibility == View.VISIBLE }
        // Faded out under the control center or the shade, it just takes the new island.
        val seen = shown?.takeIf { it.alpha * it.transitionAlpha > 0.01f }
        // ColorOS shows the newest capsule: an island that has just come into the row takes it,
        // and the capsule plays its update where it stands (startUpdate).
        val colorOsUpdate = colorOs() && seen != null && keysBefore.isNotEmpty() && !gooActive &&
            (!frameTaken() || updating())
        val arrived = if (colorOsUpdate) islandKeys.firstOrNull { it !in keysBefore && it !in orderBefore } else null
        val previous = selectedIsland
        val selected = arrived ?: selectedIsland?.takeIf { it in islandKeys } ?: islandKeys.first()
        selectedIsland = selected
        // From where a running update has the capsule, else its rest.
        val updateFrom = if (colorOsUpdate && (lost || arrived != null) && selected != previous)
            swap?.takeIf { it.kind == SWAP_UPDATE }?.drawn ?: shown?.restBoxOnScreen() else null
        // Recorded before the new island is bound over it.
        val updateContent = updateFrom?.let { shown?.recordContent() }
        if (updateFrom == null && lost && player?.visibility == View.VISIBLE) {
            // The notification in the pill went (dismissed, answered elsewhere): the next island
            // grows into the pill from its end, as one coming out of the stack does.
            // A pill not on screen - the music hidden by its cover, say - has nothing to switch from:
            // a switch here took the next island's coming-up from its first frame (`op mini`: up done
            // frames=1), and it grows in as a new row instead.
            val oldSmall = smallKey
            handler.post { if (swap == null && morph == null) startSwap(null, oldSmall, popIn = colorOs()) }
        }
        val view = player ?: MiniPlayerView(context).also {
            player = it
            host.addView(it, lockScreenLayerIndex(), ViewGroup.LayoutParams(1, 1))
        }
        if (music != null) trackMusic(music)
        // A notification let out and on its way home to the pill is not among the notes yet - nor
        // for a run of the pipeline after it has landed (returning). Looked up in the notes
        // alone, the pill took the music for those frames: the music flashed in the pill right
        // after the notification had landed there (2026-09-25).
        val note = notes.firstOrNull { it.key == selected }
            ?: selected.takeIf { it != MUSIC_ISLAND }?.let(LockIslands::noteFor)
        // The music only for the music's seat: a notification whose row has not come back yet
        // took the music's picture for those frames, under the flight landing on the pill. It
        // binds nothing now, and the pill stays out of sight until it has (pillUnbound).
        // From TakeKazeX's PR #15.
        val showsMusic = selected == MUSIC_ISLAND && music != null
        traced("MC r.bind") {
            if (showsMusic) bindMusic(view, music, config)
            else if (note != null) bindNote(view, note, config)
        }
        pillShowsMusic = showsMusic
        // The music's own seat with no session for a moment (a stop between two tracks) keeps
        // what it showed, as it always has.
        pillUnbound = selected != MUSIC_ISLAND && note == null
        // After the small island is chosen: whether the music is it decides its picture's bridge.
        updateSmallIsland(music, notes)
        traced("MC r.artBridge") { applyArtBridge() }
        updateVisibility()
        schedulePosition()
        // Started now, before a frame shows the new island at its rest width.
        if (updateFrom != null) startUpdate(updateContent, updateFrom)
        prewarmSpares()
    } finally { android.os.Trace.endSection() } }

    /** The session and track the music island is showing; a new one starts its artwork afresh. */
    private fun trackMusic(current: MediaController) {
        if (MiniPlayerRuntime.observeSession(current.sessionToken, current.packageName)) {
            cachedCover = null
            // Another player: its artwork, not the last one's.
            thumbShown = null
            lastTrack = ""
        }
        val metadata = metadataOf(current)
        // The song, not the title: Salt, 汽水 and QQ sing into TITLE, and every line threw the
        // artwork away as a track change (#47, #56).
        val track = TrackName.songKey(current.packageName, metadata).ifEmpty {
            current.packageName + "|" + metadata?.getString(MediaMetadata.METADATA_KEY_TITLE).orEmpty()
        }
        if (track != lastTrack) {
            if (lastTrack.isNotEmpty()) {
                Xp.log("MCMini: track changed; preserving dynamic choice=" +
                    if (MiniPlayerRuntime.nativeRequested(current.sessionToken)) "native" else "mini")
            }
            lastTrack = track
            cachedCover = null
        }
    }

    /** The music island's artwork, as far as it has been fetched and scaled. */
    private fun musicCover(metadata: MediaMetadata?): Bitmap? {
        val cover = metadata?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
            ?: metadata?.getBitmap(MediaMetadata.METADATA_KEY_ART)
            ?: metadata?.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)
            ?: cachedCover?.takeUnless { it.isRecycled }
            ?: (if (!nativeSuppressionRequested) Main.cardThumbnail() else null)
        if (cover != null && !cover.isRecycled) cachedCover = cover
        return cover
    }

    private fun bindMusic(view: MiniPlayerView, current: MediaController, config: JSONObject) {
        view.setArtworkBare(false)
        view.setToggleFace(null)
        view.setSecondFace(null)
        view.skippable = true
        view.setTextScrolls(true)
        showTimer(view, null)
        showFocusAnim(view, null, null)
        val metadata = metadataOf(current)
        val shown = traced("MC b.thumb") { thumbnailFor(musicCover(metadata), view) }
        view.setToggleShown(true)
        view.bind(
            metadata?.getString(MediaMetadata.METADATA_KEY_TITLE).orEmpty().ifBlank { SystemUiLanguage.text("正在播放", "Now playing", "Đang phát") },
            metadata?.getString(MediaMetadata.METADATA_KEY_ARTIST).orEmpty()
                .ifBlank { metadata?.getString(MediaMetadata.METADATA_KEY_ALBUM).orEmpty() },
            shown,
            stateOf(current)?.state == PlaybackState.STATE_PLAYING,
            config,
            MiniPlayerRuntime.materialStyleKey,
            { target -> MiniPlayerRuntime.material(target, loader) },
            ::togglePlayback,
            { skip(next = false) },
            { skip(next = true) },
            {
                // Up undoes down: out of the cover or lyrics by a swipe, back into it by one.
                if (MiniPlayerRuntime.takeRestoreScene()) Main.miniPlayerEnterCover()
                else MiniPlayerRuntime.selectNative(current.sessionToken)
            },
            { openCover() },
        )
        view.setEdgeLight(colorOs(), shown)
    }

    /**
     * A notification in the pill: its picture, title and newest line, no play button. A tap
     * puts it back in the stack as the OEM's own row for now; the morph into that row is to
     * come.
     */
    private fun bindNote(view: MiniPlayerView, note: LockIslands.Note, config: JSONObject) {
        // A focus notification shown in full is its template: its picture bare, as its row has
        // it, and its main button where the music's play button is.
        val template = note.focus && !note.redacted
        // Every notification's picture at the small island's size, cut to its circle or whole
        // as LockIslands.roundIcon left it (2026-09-26): a plain one was the cover's rounded
        // square, bigger, on a grey plate.
        view.setArtworkBare(true)
        view.skippable = false
        view.setTextScrolls(config.optBoolean(MiniPlayerConfig.NOTE_TEXT_SCROLL, true))
        // Its buttons as its row has them: the last - its main one - in the play button's place,
        // the one before it beside it while the pill is the big island (setSecondShown).
        val buttons = if (template) note.buttons else emptyList()
        val primary = buttons.lastOrNull()
        val second = buttons.getOrNull(buttons.size - 2)
        // The stack island's count where a button would be: "n+", fixed at the right end.
        val countFace = if (primary == null && note.count > 1) ActionFace(
            key = "count|${note.count}",
            icon = { TextFaceDrawable("${note.count}+", android.graphics.Color.WHITE,
                13f * context.resources.displayMetrics.scaledDensity) },
            background = { null },
            label = SystemUiLanguage.text("${note.count} 条通知", "${note.count} notifications", "${note.count} thông báo"),
            onClick = { expandNote(note.key) },
            wide = true,
        ) else null
        view.setToggleShown(primary != null || countFace != null)
        view.setToggleFace(primary?.let { buttonFace(it, note.timer) } ?: countFace)
        view.setSecondFace(second?.let { buttonFace(it, note.timer) })
        // The template's own text, spans and all: a focus protocol writes colour into it and the
        // row shows it coloured, so flattening it here showed the pill the markup instead
        // (the user, 2026-09-28).
        view.bind(
            note.timer?.text() ?: note.title.takeUnless { it.isBlank() } ?: appLabel(note.pkg),
            note.text,
            noteBitmap(note),
            false,
            config,
            MiniPlayerRuntime.materialStyleKey,
            { target -> MiniPlayerRuntime.material(target, loader) },
            {},
            {},
            {},
            {},
            { expandNote(note.key) },
        )
        view.setEdgeLight(colorOs(), null)
        showTimer(view, note.timer)
        showFocusAnim(view, note.anim, note.live)
    }

    /**
     * Each pill's own player of a focus template's Lottie, and which picture it plays. The row's
     * Lottie is the plugin's own copy of the library, obfuscated, its composition out of reach:
     * the same file is loaded again with SystemUI's copy - the plugin names it
     * (LottieResUtils.getLottieRes) and its resources hold it - into a LottieAnimationView of
     * SystemUI's that is never attached, whose drawable the pill's artwork shows and runs.
     */
    private val focusLotties = java.util.WeakHashMap<Any, Pair<String, android.widget.ImageView>>()

    private fun showFocusAnim(view: MiniPlayerView, anim: LockIslands.Anim?, live: LockIslands.Live?) {
        val d = focusLottie(view, anim)
        if (d == null) view.clearArtworkDrawable() else view.showArtworkDrawable(d)
        view.showArtworkView(liveArt(view, live))
    }

    /**
     * Each place's own live picture ([LockIslands.Live]) and which one it is: a view has one
     * parent, so the pill, the small island and a flight each make their own.
     */
    private val liveArts = java.util.WeakHashMap<Any, Pair<String, View>>()
    private val liveFailed = HashSet<String>()

    /**
     * Live pictures no place shows any more, by id, for the next place that asks for the same.
     * Each one made is the plugin's own view, and the torch's inflates three bitmaps on the main
     * thread: made afresh for every place that took the torch - a switch's stand-ins, a flight,
     * a pill that had been the music in between - it was 7-18ms of the first frame of every
     * switch and every pull (perfetto 2026-09-29, `decodeBitmap` under FlashLightView inflate).
     */
    private val liveSpares = HashMap<String, ArrayDeque<View>>()

    private fun spareLive(held: Pair<String, View>) {
        // Not a clip: it is set playing once, when it is made, and put back up after its surface
        // went it is not known to play again.
        if (held.first.startsWith(LockIslands.Live.VIDEO + "#")) return
        val spares = liveSpares.getOrPut(held.first) { ArrayDeque() }
        if (spares.none { it === held.second } && spares.size < LIVE_SPARES) spares.addLast(held.second)
    }

    /** A spare of [id] that has left its last place: one still in it would be taken from under it. */
    private fun takeSpareLive(id: String): View? {
        val spares = liveSpares[id] ?: return null
        val it = spares.iterator()
        while (it.hasNext()) {
            val v = it.next()
            if (v.parent == null) {
                it.remove()
                return v
            }
        }
        return null
    }

    /** [owner]'s view of [live], made on first asking; null for none, or one that would not make. */
    private fun liveArt(owner: Any, live: LockIslands.Live?): View? {
        val held = liveArts[owner]
        if (live == null) {
            liveArts.remove(owner)?.let(::spareLive)
            return null
        }
        if (held != null) {
            if (held.first == live.id) return held.second
            liveArts.remove(owner)
            spareLive(held)
        }
        if (live.id in liveFailed) return null
        takeSpareLive(live.id)?.let { spare ->
            liveArts[owner] = live.id to spare
            return spare
        }
        val view = runCatching { makeLiveArt(live) }.onFailure {
            // Thrown: this build has no way to it, not worth trying on every refresh.
            liveFailed += live.id
            lottieNote("live ${live.id} failed: ${(it as? java.lang.reflect.InvocationTargetException)?.targetException ?: it}", null)
        }.getOrNull() ?: return null
        liveArts[owner] = live.id to view
        lottieNote("live ${live.id} made", null)
        return view
    }

    /**
     * The plugin's own view for [live], set up as the row sets its own
     * (ModuleNewImageTextViewHolder.showEffects, IslandIconViewHolder.setMP4Icon), in a host that
     * draws it at the size the row's layout gives it.
     */
    private fun makeLiveArt(live: LockIslands.Live): View? {
        val plugin = LockIslands.pluginOf(live.row.get()) ?: return null
        val ctx = plugin.ctx
        fun dimen(name: String): Int {
            val id = ctx.resources.getIdentifier(name, "dimen", "miui.systemui.plugin")
            return if (id == 0) 0 else ctx.resources.getDimensionPixelSize(id)
        }
        return when (live.kind) {
            LockIslands.Live.FLASH -> {
                val v = plugin.loader.loadClass("com.mi.widget.view.FlashLightView")
                    .getConstructor(android.content.Context::class.java).newInstance(ctx) as View
                // Its row's layout lets its glow - taller than its square - out (clipChildren
                // false); made in code, a FrameLayout clips it.
                (v as? ViewGroup)?.clipChildren = false
                (Xp.callMethod(v, "getFlashLightOffset") as? FloatArray)?.let { o ->
                    o[0] = 0f; o[1] = 0.14f; o[2] = -50f; o[3] = 0f
                }
                LiveArtHost(context, v, dimen("focus_notify_profile_container_size"))
            }
            LockIslands.Live.VIDEO -> {
                val v = plugin.loader.loadClass("miui.systemui.widget.TextureVideoView")
                    .getConstructor(android.content.Context::class.java).newInstance(ctx) as View
                val uri = plugin.call("miui.systemui.util.VideoResUtils", "getVideoRes", live.src, ctx) as String
                Xp.callMethod(v, "setOnPreparedListener", android.media.MediaPlayer.OnPreparedListener { mp ->
                    // Silent on the lock screen whatever the clip carries.
                    runCatching { mp.setVolume(0f, 0f) }
                    mp.isLooping = live.loop
                    Xp.callMethod(v, "start")
                })
                Xp.callMethod(v, "setOnErrorListener", android.media.MediaPlayer.OnErrorListener { _, what, extra ->
                    lottieNote("live ${live.id} error $what/$extra", null)
                    runCatching { Xp.callMethod(v, "stopPlayback") }
                    true
                })
                Xp.callMethod(v, "setVideoURI", android.net.Uri.parse(uri))
                LiveArtHost(context, v, 0)
            }
            else -> null
        }
    }

    /**
     * [owner]'s player of [anim] - a pill, or the small island - its drawable to show, playing
     * or held as the template says; null, and [owner]'s player stopped, for none.
     */
    private fun focusLottie(owner: Any, anim: LockIslands.Anim?): android.graphics.drawable.Drawable? {
        if (anim == null) {
            focusLotties.remove(owner)?.let(::spareLottie)
            return null
        }
        val id = "${anim.src}#${anim.number}"
        var held = focusLotties[owner]
        if (held?.first != id) {
            held?.let { focusLotties.remove(owner); spareLottie(it) }
            // Another place's, let go: as liveArt's spares, not a player made for every place.
            val lottie = lottieSpares[id]?.removeFirstOrNull() ?: loadFocusLottie(anim)
                ?: return focusLottie(owner, null)
            held = id to lottie
            focusLotties[owner] = held
        }
        val lottie = held.second
        lottieAutoplay[lottie] = anim.autoplay
        runCatching {
            Xp.callMethod(lottie, "setRepeatCount", anim.repeat)
            Xp.callMethod(lottie, "setRepeatMode", 1)
            if (anim.autoplay && !MiniPlayerScene.aodActive) {
                // Held unseen: its place coming back plays it (lottiesFollowSight), not a refresh.
                if (lottie !in lottiesUnseen && Xp.callMethod(lottie, "isAnimating") != true) {
                    lottieNote("asked to resume vis=${lottie.drawable?.isVisible}", lottie)
                    Xp.callMethod(lottie, "resumeAnimation")
                }
            } else Xp.callMethod(lottie, "pauseAnimation")
        }
        return lottie.drawable?.let { d -> lottieWatches.getOrPut(d) { LottieWatch(d, lottie) } }
    }

    /** Which players their template asks to play, for the wake to play them again. */
    private val lottieAutoplay = java.util.WeakHashMap<android.widget.ImageView, Boolean>()

    /**
     * The doze holds every place's Lottie on its frame; the wake plays again those that play.
     * The window stays visible through the AOD, so nothing pauses them on its own, and one that
     * loops redraws the whole NotificationShade every frame: the recorder's voiceWave kept the
     * AOD at ~63fps, RenderThread 57% and main 37% of a core (2026-09-30).
     */
    private fun lottiesFollowDoze() {
        val doze = MiniPlayerScene.aodActive
        for (held in focusLotties.values) runCatching {
            val lottie = held.second
            if (doze) Xp.callMethod(lottie, "pauseAnimation")
            else if (lottieAutoplay[lottie] == true && lottie !in lottiesUnseen &&
                Xp.callMethod(lottie, "isAnimating") != true)
                Xp.callMethod(lottie, "resumeAnimation")
        }
    }

    /** Players held because their place could not be seen, for the place coming back to play. */
    private val lottiesUnseen = java.util.WeakHashMap<android.widget.ImageView, Boolean>()

    /**
     * A lit lock screen holds every place's Lottie that nobody can see; the place coming back
     * plays it again. A Lottie drawable pauses itself when its ImageView goes GONE or its window
     * hides (setVisible), but not when a place is faded out - alpha or transitionAlpha 0 on it
     * or an ancestor, which is how most places here are put away - and one that loops redraws
     * the whole NotificationShade every frame, seen or not: a looping one (the clock's island)
     * kept a still lock screen at ~95fps, main and RenderThread 68% of a core (2026-10-01). Asked
     * before every frame: an unseen player's own tick is what schedules the frame that holds it,
     * and the frame a place comes back in is the one that plays it again.
     */
    private fun lottiesFollowSight() {
        if (focusLotties.isEmpty() || MiniPlayerScene.aodActive) return
        for ((owner, held) in focusLotties) runCatching {
            val lottie = held.second
            if (lottieAutoplay[lottie] != true) return@runCatching
            val seen = (owner as? View)?.let(::onScreen) ?: true
            val playing = Xp.callMethod(lottie, "isAnimating") == true
            if (playing && !seen) {
                Xp.callMethod(lottie, "pauseAnimation")
                lottiesUnseen[lottie] = true
                lottieNote("unseen, held", lottie)
            } else if (seen && lottiesUnseen.remove(lottie) != null && !playing) {
                Xp.callMethod(lottie, "resumeAnimation")
                lottieNote("seen, played", lottie)
            }
        }
    }

    /** Drawn and not faded out: attached to a showing window, shown, and no alpha 0 up the chain. */
    private fun onScreen(v: View): Boolean {
        if (!v.isAttachedToWindow || v.windowVisibility != View.VISIBLE || !v.isShown) return false
        var p: View? = v
        while (p != null) {
            if (p.alpha <= 0f || p.transitionAlpha <= 0f) return false
            p = p.parent as? View
        }
        return true
    }

    /** Players no place shows any more, by picture, for the next place that plays the same. */
    private val lottieSpares = HashMap<String, ArrayDeque<android.widget.ImageView>>()

    private fun spareLottie(held: Pair<String, android.widget.ImageView>) {
        runCatching { Xp.callMethod(held.second, "pauseAnimation") }
        lottiesUnseen.remove(held.second)
        val spares = lottieSpares.getOrPut(held.first) { ArrayDeque() }
        if (spares.none { it === held.second } && spares.size < LIVE_SPARES) spares.addLast(held.second)
    }

    /**
     * Compositions by the plugin's raw resource, shared by every pill that plays one; the
     * pictures that would not load, not tried again on every refresh (a failure was retried
     * twenty times in a minute, 2026-09-25).
     */
    private val focusCompositions = HashMap<Int, Any>()
    private val focusLottieFailed = HashSet<String>()

    private fun loadFocusLottie(anim: LockIslands.Anim): android.widget.ImageView? {
        if (anim.src in focusLottieFailed) return null
        return runCatching { makeFocusLottie(anim) }.onFailure {
            // Thrown: this build has no way to it, not worth trying on every refresh.
            focusLottieFailed += anim.src
            focusLottieWhy = "failed ${anim.src}: ${(it as? java.lang.reflect.InvocationTargetException)?.targetException ?: it}"
            lottieNote(focusLottieWhy, null)
        }.getOrNull()
    }

    /** Why the last try gave nothing, said once until it changes. */
    private var focusLottieWhy = ""

    private fun lottieMiss(why: String): android.widget.ImageView? {
        if (why != focusLottieWhy) {
            focusLottieWhy = why
            lottieNote("none: $why", null)
        }
        return null
    }

    /**
     * The plugin as a package of its own, code and resources: its raw Lottie files are its
     * resources, not SystemUI's, and a view of its in the row may carry SystemUI's.
     */
    private val pluginContext: android.content.Context? by lazy {
        runCatching {
            context.createPackageContext("miui.systemui.plugin",
                android.content.Context.CONTEXT_INCLUDE_CODE or android.content.Context.CONTEXT_IGNORE_SECURITY)
        }.onFailure { MiniPlayerRuntime.noteTouch("focus lottie: no plugin package: $it") }.getOrNull()
    }

    /** The last load's own exception, when it gave no composition. */
    private var lottieLoadError: Any? = null

    /**
     * The plugin's raw Lottie [res] as SystemUI's copy of the library reads it: its
     * fromRawResSync(Context, String cacheKey, int), arguments reordered by R8 and matched by
     * type; its LottieResult's getters gone, its public fields read. One per file, shared.
     */
    private fun compositionFor(res: Int, plugin: android.content.Context): Any? {
        focusCompositions[res]?.let { return it }
        val systemui = host.javaClass.classLoader ?: return null
        val factory = systemui.loadClass("com.airbnb.lottie.LottieCompositionFactory")
        val load = factory.methods.first { m ->
            m.name == "fromRawResSync" && m.parameterTypes.any { it == Int::class.javaPrimitiveType } &&
                m.parameterTypes.any { it == android.content.Context::class.java }
        }
        val args = load.parameterTypes.map { t ->
            when (t) {
                android.content.Context::class.java -> plugin
                Int::class.javaPrimitiveType -> res
                String::class.java -> "musiccover_focus_$res"
                else -> null
            }
        }.toTypedArray()
        val result = load.invoke(null, *args)
        lottieLoadError = runCatching { Xp.getObjectField(result, "exception") }.getOrNull()
        return Xp.getObjectField(result, "value")?.also { focusCompositions[res] = it }
    }

    /** A LottieAnimationView of SystemUI's, never attached, holding [composition]. */
    private fun newLottie(composition: Any, plugin: android.content.Context, systemui: ClassLoader): android.widget.ImageView {
        val view = systemui.loadClass("com.airbnb.lottie.LottieAnimationView")
            .getConstructor(android.content.Context::class.java).newInstance(plugin) as android.widget.ImageView
        Xp.callMethod(view, "setComposition", composition)
        return view
    }

    private fun lottieView(res: Int, plugin: android.content.Context): android.widget.ImageView? {
        val composition = compositionFor(res, plugin) ?: return null
        return newLottie(composition, plugin, host.javaClass.classLoader ?: return null)
    }

    private fun makeFocusLottie(anim: LockIslands.Anim): android.widget.ImageView? {
        // The plugin as the row has it - its view's context and classes, which loaded the file
        // (2026-09-25) - else the plugin's package; its package context alone never did.
        val source = anim.row.get()?.let { LockIslands.focusIconView(it) }
        val plugin = source?.context ?: pluginContext ?: return lottieMiss("no plugin context")
        val loader = source?.javaClass?.classLoader ?: plugin.classLoader
        val utils = loader.loadClass("miui.systemui.util.LottieResUtils")
        val instance = runCatching { utils.getField("INSTANCE").get(null) }.getOrNull()
        val res = utils.methods.first { it.name == "getLottieRes" && it.parameterTypes.size == 2 }
            .invoke(instance, anim.src, anim.number) as Int
        if (res <= 0) return lottieMiss("no res for ${anim.src}")
        val systemui = host.javaClass.classLoader ?: return lottieMiss("no systemui loader")
        val composition = compositionFor(res, plugin)
            ?: return lottieMiss("load ${anim.src}: $lottieLoadError")
        val view = newLottie(composition, plugin, systemui)
        runCatching { utils.getField("IMAGE_ASSETS_FOLDER").get(null) as? String }.getOrNull()
            ?.let { Xp.callMethod(view, "setImageAssetsFolder", it) }
        runCatching {
            Xp.callMethod(view, "addAnimatorListener", object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationStart(a: android.animation.Animator) = lottieNote("start", view)
                override fun onAnimationEnd(a: android.animation.Animator) = lottieNote("end", view)
                override fun onAnimationCancel(a: android.animation.Animator) = lottieNote("cancel", view)
                override fun onAnimationPause(a: android.animation.Animator) = lottieNote("pause", view)
                override fun onAnimationResume(a: android.animation.Animator) = lottieNote("resume", view)
            })
        }
        focusLottieWhy = ""
        lottieNote("loaded ${anim.src} res=$res", view)
        return view
    }

    private val noteBitmaps = HashMap<String, Triple<Long, android.graphics.drawable.Drawable?, Bitmap?>>()

    /** For `op mini`: what the focus Lotties did, and who hid them - kept apart from the touches. */
    private val lottieLog = ArrayDeque<String>()

    private fun lottieNote(what: String, lottie: android.widget.ImageView?) {
        val p = lottie?.let { runCatching { Xp.callMethod(it, "getProgress") }.getOrNull() }
        synchronized(lottieLog) {
            lottieLog.addLast("${android.os.SystemClock.uptimeMillis() % 100000} $what p=$p")
            while (lottieLog.size > 24) lottieLog.removeFirst()
        }
    }

    /**
     * The Lottie drawable as the pill's artwork shows it: passed straight through, but its
     * visibility changes - the only thing that pauses a Lottie drawable on its own - are noted.
     */
    private inner class LottieWatch(inner: android.graphics.drawable.Drawable, val lottie: android.widget.ImageView) :
        android.graphics.drawable.DrawableWrapper(inner) {
        override fun setVisible(visible: Boolean, restart: Boolean): Boolean {
            if (visible != isVisible) lottieNote("visible=$visible", lottie)
            return super.setVisible(visible, restart)
        }
    }

    private val lottieWatches = java.util.WeakHashMap<android.graphics.drawable.Drawable, LottieWatch>()

    /**
     * A focus button as the pill draws it, by the plugin's own rule (ModuleButtonViewHolder
     * .setActionNormalData / setActionTextData), the same for every app: its picture the
     * plugin's own for its name when it has one (ACTIONS_RESOURCE_MAP), or its Lottie held at
     * its first frame (LOTTIE_RES_MAP_NEXT, updateAndPauseAnimation), else the app's picture;
     * its plate the plugin's focus_button_background_n in its colour, a pressed one under it.
     */
    private fun buttonFace(b: LockIslands.Button, timer: LockIslands.Timer?) = ActionFace(
        key = "${b.type}|${b.iconName}|${b.bg}|${b.press}|${b.label}|${b.titleColor}|" +
            "${b.progress?.let { "${it.value}/${it.auto}/${it.ccw}/${it.color}/${it.colorEnd}" }}",
        icon = {
            when (b.type) {
                // setActionTextData: its title, in its title colour, on its plate.
                2 -> TextFaceDrawable(b.label?.toString().orEmpty(), b.titleColor ?: android.graphics.Color.WHITE,
                    13f * context.resources.displayMetrics.scaledDensity)
                // setActionProgressData: its picture inside its ring.
                1 -> progressFace(b, timer)
                else -> buttonIcon(b)
            }
        },
        // A plate only under words: the plugin's pictures carry their own round shell, and
        // only setActionTextData gives its button a background - one under a picture drew a
        // second shell round it (2026-09-25).
        background = { if (b.type == 2) buttonPlate(b) else null },
        label = b.label,
        onClick = { pressButton(b) },
        wide = b.type == 2,
    )

    /**
     * A progress button: its picture inset in its ring - the ring at its value, or at its
     * timer's share of the timer's total for an auto one (NotificationTimeKeeper.getProgresses),
     * redrawn on each tick of the timer.
     */
    private fun progressFace(b: LockIslands.Button, timer: LockIslands.Timer?): android.graphics.drawable.Drawable {
        val spec = b.progress
        val auto = spec?.auto == true && timer != null && timer.totalMs > 0L
        val ring = ProgressRingDrawable(
            stroke = dp(2.5f).toFloat(),
            color = spec?.color ?: android.graphics.Color.WHITE,
            colorEnd = spec?.colorEnd,
            ccw = spec?.ccw == true,
            progress = if (auto) ({ timer.progress() }) else ({ (spec?.value ?: 0).toFloat() }),
        )
        if (auto) autoRings[ring] = true
        val icon = buttonIcon(b)
        val layers = listOfNotNull(icon?.let { android.graphics.drawable.InsetDrawable(it, 0.24f) }, ring)
        return android.graphics.drawable.LayerDrawable(layers.toTypedArray())
    }

    /** The plugin's context and classes as the row has them, else its package's. */
    private fun pluginOf(row: View?): Pair<android.content.Context, ClassLoader>? {
        LockIslands.pluginOf(row)?.let { return it.ctx to it.loader }
        val ctx = pluginContext ?: return null
        return ctx to ctx.classLoader
    }

    /** The plugin's name-to-picture maps for its buttons: its stills and its Lotties. */
    private var buttonMapsCache: Pair<Map<*, *>, Map<*, *>>? = null

    private fun buttonMaps(loader: ClassLoader): Pair<Map<*, *>, Map<*, *>>? = buttonMapsCache ?: runCatching {
        val holder = loader.loadClass("miui.systemui.notification.focus.moduleV3.ModuleButtonViewHolder")
        fun map(name: String) = holder.getDeclaredField(name).apply { isAccessible = true }.get(null) as Map<*, *>
        (map("ACTIONS_RESOURCE_MAP") to map("LOTTIE_RES_MAP_NEXT")).also { buttonMapsCache = it }
    }.onFailure { lottieNote("button maps: $it", null) }.getOrNull()

    private fun buttonIcon(b: LockIslands.Button): android.graphics.drawable.Drawable? {
        val name = b.iconName
        val plugin = pluginOf(b.row.get())
        if (name != null && plugin != null) {
            val maps = buttonMaps(plugin.second)
            // The Lottie first, as the plugin does (shouldAnimLottie, in setActionNormalData and
            // setActionProgressData alike): a name in both maps is drawn as its Lottie's first
            // frame. The still first drew the countdown's action_restart_timer as
            // restart_timer_v3 where the row has pause_island_blue (2026-09-30).
            (maps?.second?.get(name) as? Int)?.takeIf { it > 0 }?.let { res ->
                runCatching { lottieView(res, plugin.first) }.getOrNull()?.let { lottie ->
                    runCatching { Xp.callMethod(lottie, "setProgress", 0f) }
                    lottie.drawable?.let { return it }
                }
            }
            (maps?.first?.get(name) as? Int)?.takeIf { it != 0 }?.let { res ->
                runCatching { plugin.first.getDrawable(res) }.getOrNull()?.let { return it }
            }
        }
        return runCatching { (b.picture ?: b.action?.getIcon())?.loadDrawable(context) }.getOrNull()
    }

    private fun buttonPlate(b: LockIslands.Button): android.graphics.drawable.Drawable {
        val ctx = pluginOf(b.row.get())?.first
        fun plate(name: String, fallback: Int): android.graphics.drawable.Drawable {
            val id = ctx?.resources?.getIdentifier(name, "drawable", "miui.systemui.plugin") ?: 0
            return (if (id != 0) runCatching { ctx!!.getDrawable(id)?.mutate() }.getOrNull() else null)
                ?: android.graphics.drawable.GradientDrawable().apply {
                    shape = android.graphics.drawable.GradientDrawable.OVAL
                    setColor(fallback)
                }
        }
        val normal = plate("focus_button_background_n", 0x33FFFFFF)
        val pressed = plate("focus_button_background_p", 0x55FFFFFF)
        b.bg?.let { (normal as? android.graphics.drawable.GradientDrawable)?.setColor(it) }
        // Pressed: its own colour, else its plate's a little lighter, as the dark template's.
        (b.press ?: b.bg?.let { androidx.core.graphics.ColorUtils.blendARGB(it, android.graphics.Color.WHITE, 0.15f) })
            ?.let { (pressed as? android.graphics.drawable.GradientDrawable)?.setColor(it) }
        return android.graphics.drawable.StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_pressed), pressed)
            addState(IntArray(0), normal)
        }
    }

    /**
     * A tap: the row's own button is pressed - the plugin then does what it does for every app,
     * the keyguard asked to go for an activity, the state flipped, the notification collapsed
     * when asked. With no row to press, its intent is sent as the plugin would build it.
     */
    private fun pressButton(b: LockIslands.Button) {
        MiniPlayerRuntime.noteTouch("focus button ${b.index} '${b.label}' ${b.iconName}")
        val target = b.row.get()?.let { rowButton(it, b.index, b.type, b.textSlot) }
        if (target != null && target.hasOnClickListeners()) {
            target.performClick()
            return
        }
        runCatching {
            val intent = b.action?.actionIntent ?: b.intentUri?.let { uri ->
                val i = android.content.Intent.parseUri(uri, android.content.Intent.URI_INTENT_SCHEME)
                val flags = android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT
                when (b.intentType) {
                    2 -> android.app.PendingIntent.getBroadcast(context, b.postTime.toInt(), i, flags)
                    3 -> android.app.PendingIntent.getService(context, b.postTime.toInt(), i, flags)
                    else -> android.app.PendingIntent.getActivity(context, b.postTime.toInt(), i, flags)
                }
            }
            intent?.send()
        }.onFailure { MiniPlayerRuntime.noteTouch("focus button failed: $it") }
    }

    /**
     * The row's own button: focus_button_icon1, 2, 3 for a picture, focus_button_progress1, 2, 3
     * for one in a ring, focus_button_container_action for the text one (ModuleButtonViewHolder).
     */
    private fun rowButton(row: View, index: Int, type: Int, textSlot: Int): View? {
        val names = when {
            // The textButton views are numbered; the actions array's one word button is not.
            textSlot > 0 -> setOf("focus_button_container_action$textSlot")
            type == 1 -> setOf("focus_button_progress${index + 1}")
            type == 2 -> setOf("focus_button_container_action")
            else -> setOf("focus_button_icon${index + 1}")
        }
        val queue = ArrayDeque<View>()
        queue.add(row)
        while (queue.isNotEmpty()) {
            val v = queue.removeFirst()
            if (v.id != View.NO_ID && v.visibility == View.VISIBLE) {
                val name = runCatching { v.resources.getResourceEntryName(v.id) }.getOrNull()
                if (name in names) return v
            }
            if (v is ViewGroup) for (i in 0 until v.childCount) queue.add(v.getChildAt(i))
        }
        return null
    }

    /**
     * Islands whose title is a focus template's timer - a stopwatch, a countdown - and the timer
     * each shows: the row's chronometer ticks, so the island's line does too, on the second as
     * the chronometer turns it, in tabular figures as HyperChronometer draws them ("tnum").
     */
    private val timerViews = java.util.WeakHashMap<MiniPlayerView, LockIslands.Timer>()

    private fun showTimer(view: MiniPlayerView, timer: LockIslands.Timer?) {
        if (timer == null) {
            rollers.remove(view)?.clear()
            if (timerViews.remove(view) != null) view.titleView.fontFeatureSettings = null
            return
        }
        // Bound again to the timer it already shows (every refresh): the line is set again over
        // what bind wrote, but a tick still coming goes on where it was rather than starting
        // over. One that stopped - every view it had detached - is started again. PR #15.
        val same = timerViews[view] === timer && handler.hasCallbacks(timerTick)
        timerViews[view] = timer
        if (view.titleView.fontFeatureSettings != "tnum") view.titleView.fontFeatureSettings = "tnum"
        timerText(view, timer, timer.text())
        if (same) return
        handler.removeCallbacks(timerTick)
        timerTick.run()
    }

    /** The pills whose timer line turns its digits: a running countdown's (timerType -1). */
    private val rollers = java.util.WeakHashMap<MiniPlayerView, RollingDigits>()

    private fun timerText(view: MiniPlayerView, timer: LockIslands.Timer, text: String) {
        if (timer.type == -1) {
            rollers.getOrPut(view) { RollingDigits(view.titleView) }.set(text)
        } else {
            rollers.remove(view)?.clear()
            if (view.titleView.text?.toString() != text) view.titleView.text = text
        }
    }

    /** Progress buttons run by their template's timer: redrawn on every tick. */
    private val autoRings = java.util.WeakHashMap<ProgressRingDrawable, Boolean>()

    private val timerTick = object : Runnable {
        override fun run() {
            val now = System.currentTimeMillis()
            var next = Long.MAX_VALUE
            for ((view, timer) in timerViews.entries.strongCopy()) {
                if (!view.isAttachedToWindow || !timer.running) continue
                timerText(view, timer, timer.text(now))
                // To the chronometer's next second: up from its start, down to its end.
                val ms = timer.elapsedMs(now)
                val wait = if (timer.type > 0) 1000L - ms % 1000L else (ms % 1000L).takeIf { it > 0L } ?: 1000L
                next = minOf(next, wait)
            }
            autoRings.keys.strongCopy().forEach { it.invalidateSelf() }
            if (next != Long.MAX_VALUE) handler.postDelayed(this, next + 5L)
        }
    }

    /** A note's picture as the pill's artwork wants it: a bitmap, drawn once per update. */
    private fun noteBitmap(note: LockIslands.Note): Bitmap? {
        // The picture too: the stack island's changes with its apps while its newest stays.
        noteBitmaps[note.key]?.let { (time, icon, bitmap) -> if (time == note.time && icon === note.icon) return bitmap }
        val drawable = note.icon
        val side = dp(56f)
        val bitmap = drawable?.let {
            runCatching {
                Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888).also { b ->
                    val canvas = android.graphics.Canvas(b)
                    // Fitted, not stretched: a picture left whole may not be square.
                    val w = it.intrinsicWidth
                    val h = it.intrinsicHeight
                    val old = it.copyBounds()
                    if (w > 0 && h > 0 && w != h) {
                        val k = side.toFloat() / maxOf(w, h)
                        val dw = (w * k).toInt()
                        val dh = (h * k).toInt()
                        it.setBounds((side - dw) / 2, (side - dh) / 2, (side + dw) / 2, (side + dh) / 2)
                    } else {
                        it.setBounds(0, 0, side, side)
                    }
                    it.draw(canvas)
                    it.bounds = old
                }
            }.getOrNull()
        }
        if (noteBitmaps.size > 60) noteBitmaps.clear()
        noteBitmaps[note.key] = Triple(note.time, note.icon, bitmap)
        return bitmap
    }

    private fun appLabel(pkg: String): String = runCatching {
        val pm = context.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
    }.getOrDefault(pkg)

    private var thumb: Bitmap? = null
    /** The artwork last handed to the pill; it stays until a new one is ready to replace it. */
    private var thumbShown: Bitmap? = null

    /**
     * The artwork at the size the pill draws it. A player's album art is often 1000px or more,
     * and handing that straight to the ImageView uploaded the whole thing to the GPU on the
     * frame of every track change. The scaling runs off the main thread; until it lands the
     * pill keeps the artwork it had.
     */
    private fun thumbnailFor(cover: Bitmap?, view: MiniPlayerView): Bitmap? {
        // A skip sends the new title before the new artwork: keep the old one until it comes
        // rather than going blank for those frames - the flash under the spin.
        if (cover == null || cover.isRecycled) return shown(null)
        // By content, not by object: MediaController.getMetadata() is a binder call and hands
        // back a new Bitmap every time. Compared by identity, every refresh was "new artwork",
        // scaled it again, and the scaled one's own refresh fetched another - a loop that never
        // let a scaled one be shown, which left the pill's artwork empty.
        val key = artworkKey(cover)
        if (key == thumbKey) return shown(thumb)
        // One thumbnail for every view the music is bound to, so sized by a laid-out artwork -
        // the pill's, else this one's - never less than the pill's default. A flight or spare
        // bound before its first layout has an artwork 1px wide: the thumbnail came out 2x2,
        // was kept for the track, and the pill drew it as a blurred blob (filmed 2026-09-25).
        val minSide = dp(40f)
        val side = (listOf(player?.artworkView?.width ?: 0, view.artworkView.width)
            .firstOrNull { it >= minSide } ?: dp(48f)) * 2
        thumbKey = key
        if (cover.width <= side && cover.height <= side) {
            thumb = cover
            return shown(cover)
        }
        thumb = null
        MiniPlayerRuntime.artWorker.execute {
            val scaled = runCatching {
                val k = side.toFloat() / minOf(cover.width, cover.height)
                Bitmap.createScaledBitmap(cover, (cover.width * k).toInt().coerceAtLeast(1),
                    (cover.height * k).toInt().coerceAtLeast(1), true)
            }.getOrNull()
            handler.post {
                if (thumbKey != key || scaled == null) return@post
                thumb = scaled
                // Straight onto the pill: a refresh here fetched the metadata again for nothing.
                val ready = shown(scaled)
                if (selectedIsland == MUSIC_ISLAND) player?.showArtwork(ready)
                else if (smallKey == MUSIC_ISLAND) refresh()
                // A pill on its way was bound before it was ready: an empty plate all the way home.
                if (noteMorphKey == MUSIC_ISLAND) flight?.showArtwork(ready)
                exchange?.movers?.get(MUSIC_ISLAND)?.view?.showArtwork(ready)
            }
        }
        return shown(null)
    }

    private var thumbKey: String? = null

    /** Size and an 8x8 sample of the pixels: cheap, and different whenever the picture is. */
    private fun artworkKey(b: Bitmap): String {
        var hash = 17L
        if (b.config != Bitmap.Config.HARDWARE) {
            runCatching {
                for (j in 0 until 8) for (i in 0 until 8) {
                    hash = hash * 31 + b.getPixel(i * (b.width - 1) / 7, j * (b.height - 1) / 7)
                }
            }
        } else hash = b.generationId.toLong()
        return "${b.width}x${b.height}#$hash"
    }

    /**
     * A skip sends several metadata updates, one of them with no artwork, while the new
     * artwork is still being scaled: each of those used to blank the pill's artwork for a
     * frame - the grey flash, twice per skip on film. Nothing replaces the shown artwork but
     * a ready one.
     */
    private fun shown(ready: Bitmap?): Bitmap? {
        if (ready != null && !ready.isRecycled) thumbShown = ready
        return thumbShown?.takeUnless { it.isRecycled }
    }

    private fun chooseController(): MediaController? {
        val platform = Main.miniPlayerSession()
        if (platform != null && isUsable(platform)) return platform
        val active = runCatching { sessions?.getActiveSessions(null).orEmpty() }.getOrDefault(emptyList())
        return active.firstOrNull(::isUsable)
    }

    /**
     * A player between two tracks can say STOPPED or NONE for a moment. Read as the music ending,
     * the music island left the row, the card's suppression let go, and the whole media card
     * came up where the pill was and went again (#26). The session the row is showing stays
     * usable for USABLE_GAP_MS after it last was; a session destroyed gets no such grace.
     */
    private fun isUsable(value: MediaController): Boolean {
        if (playbackUsable(stateOf(value)?.state)) {
            if (value.sessionToken == controller?.sessionToken) usableSeenAt = android.os.SystemClock.uptimeMillis()
            return true
        }
        if (usableSeenAt == 0L || value.sessionToken != controller?.sessionToken ||
            value.sessionToken != liveFor) return false
        val left = usableSeenAt + USABLE_GAP_MS - android.os.SystemClock.uptimeMillis()
        if (left <= 0L) return false
        // Settled either way when the gap runs out: the state back, or the music gone for good.
        handler.removeCallbacks(usableGapEnd)
        handler.postDelayed(usableGapEnd, left + 1L)
        return true
    }

    private fun playbackUsable(state: Int?): Boolean = when (state) {
        PlaybackState.STATE_PLAYING, PlaybackState.STATE_PAUSED, PlaybackState.STATE_BUFFERING,
        PlaybackState.STATE_FAST_FORWARDING, PlaybackState.STATE_REWINDING,
        PlaybackState.STATE_CONNECTING, PlaybackState.STATE_SKIPPING_TO_PREVIOUS,
        PlaybackState.STATE_SKIPPING_TO_NEXT, PlaybackState.STATE_SKIPPING_TO_QUEUE_ITEM -> true
        else -> false
    }

    private fun updateVisibility() { android.os.Trace.beginSection("MC updateVisibility"); try {
        val view = player
        // The spread owns its cards; only the music left in the pill can take touches.
        spread?.let { s ->
            view?.setInteractionsEnabled(s.rowSeats != null && s.phase == SPREAD_OPEN && selectedIsMusic() &&
                canShow() && !MiniPlayerScene.aodActive && !MiniPlayerScene.blocksMiniPlayer &&
                !MiniPlayerScene.controlCenterIsActive && !Main.miniPlayerControlCenterUp())
            return
        }
        val config = this.config
        val enabled = config.getBoolean(MiniPlayerConfig.ENABLED)
        val current = controller
        // Any island at all: the music, or a notification.
        val sessionUsable = islandKeys.isNotEmpty()
        // Unlocking, the keyguard says it is going away on the first frame of its fade-out.
        // Handing the card back then showed the whole OEM card through that fade - the
        // artwork flashing on every unlock. Until the lock screen is actually off the screen,
        // it keeps what it had; the pill fades with it (followShortcuts).
        if (enabled && sessionUsable && MiniPlayerScene.keyguardGoingAway && Main.onKeyguardNow()) {
            player?.setInteractionsEnabled(false)
            return
        }
        val keyguardOwned = enabled && sessionUsable &&
            !MiniPlayerScene.keyguardGoingAway && Main.keyguardLocked() && !Main.flipOuterScreen(context)
        // The lock screen's own choice of pill or card holds through everything that passes over
        // the lock screen - the doze, the PIN pad, the control centre. It used to be dropped
        // for each of them, so the card came back for the doze and for every swipe that raised
        // the pad; the pill now fades and zooms with the shortcut row instead (followShortcuts)
        // and only stops taking touches.
        // With music, the lock screen's media card has to be up; a row of notifications alone
        // needs only the lock screen.
        // The music on its flight out of the cover is not gated by the card either, as canShow():
        // startSceneFlight puts it back first in the row a moment before its morph exists, and
        // for that refresh the cover still up read as "not presentable" - the row went and came
        // back within 2ms, a whole list rebuild each way, on every exit (probed 2026-09-25).
        val presentable = if (islandKeys.firstOrNull() == MUSIC_ISLAND && noteMorphKey != MUSIC_ISLAND)
            Main.miniPlayerPresentable() else Main.miniPlayerIslandsPresentable()
        val sceneVisible = keyguardOwned && presentable && !MiniPlayerScene.blocksMiniPlayer
        // Unlocking or a session ending mid-morph: straight to where it was going.
        if (!keyguardOwned) morph?.cancel()
        // The discs are the lock screen's, not the row's: with no island at all - no music, no
        // notification, or the last one pulled out as its row - the torch and camera kept losing
        // their glass (2026-09-25, and #10/#17 after it). They stay wherever the row could be.
        discsWanted = enabled && !MiniPlayerScene.keyguardGoingAway && Main.keyguardLocked() && !Main.flipOuterScreen(context)
        rowWanted = keyguardOwned || discsWanted && LockIslands.releasedKeys().isNotEmpty()
        if (left.tag == "hmc_tablet_left") tabletStackEnd(if (rowWanted) pillRest(smallKey != null) else null)
        capsuleWanted = rowWanted
        liftedStackEnd()
        // The control centre stands in for the lock screen's scene block, not for the row being
        // presentable at all. Tapped into the cover, the music is still the pill's choice - the
        // scene only borrows the card - so pulling the centre down put the pill up beside the
        // cover's card: two media cards (the user, 2026-09-30). Pulled up into it, the choice
        // was the card and it never showed.
        val controlCenterOpen = keyguardOwned && presentable &&
            (MiniPlayerScene.controlCenterIsActive || Main.miniPlayerControlCenterUp())
        val nativeRequested = MiniPlayerRuntime.nativeRequested(current?.sessionToken)
        // The music's choice of card or pill is the row's only while the music is settled in
        // the row. Out as its card with other islands in the row, the row still shows, and the
        // card with it; on its way out or in, the card is its morph's.
        val musicSettled = MUSIC_ISLAND in islandKeys && noteMorphKey != MUSIC_ISLAND &&
            exchange?.has(MUSIC_ISLAND) != true
        // A notification's morph is not the media card's: the card stays put away. The music's own
        // flight is: the row stays up under it, through a scene too.
        val cardMoving = (morph != null || group != null) &&
            (noteMorphKey == null || noteMorphKey == MUSIC_ISLAND)
        fun presentationWith(transition: Boolean) = MiniPlayerPresentationPolicy.evaluate(
            MiniPlayerPresentationInput(
                enabled = enabled,
                sessionUsable = sessionUsable,
                nativeRequested = nativeRequested && musicSettled,
                keyguardOwned = keyguardOwned,
                sceneVisible = sceneVisible,
                nativeSceneOverride = keyguardOwned && Main.coverSceneActive(),
                transitionActive = transition,
                controlCenterOpen = controlCenterOpen,
            ),
        )
        // An exchange keeps the row up - out of the cover, the row went for its frames and every
        // island's notification stood in the stack with the card - but lets the media card out
        // only when the music is one of its two (musicSettled): two notifications switching, the
        // card came up over them and went again as the switch ended (2026-09-25).
        val presentation = presentationWith(cardMoving || exchange != null)
        val suppressCard = presentationWith(cardMoving).suppressNative
        if (sceneLandedAt != 0L && (Main.coverSceneActive() ||
                android.os.SystemClock.uptimeMillis() - sceneLandedAt > SCENE_WAIT_MS)) sceneLandedAt = 0L
        val shown = presentation.showMini && sceneLandedAt == 0L
        // The stack leaves the notifications out only while the row is there to show them.
        // ...and not while the media card's morph has the rows turning into islands or back.
        // No notification island in the row, but one would show if it came - the empty row, or
        // the music alone out as its card: the stack is kept from it already. Asked only once
        // it had come, the row let it into the stack first, and its row was drawn there, text and
        // icon, for the frames before the island took it (the torch's own notification after a
        // double tap on it, 2026-09-29).
        val noteWouldShow = enabled && !MiniPlayerScene.keyguardGoingAway && Main.keyguardLocked() &&
            sceneLandedAt == 0L && MiniPlayerPresentationPolicy.evaluate(
                MiniPlayerPresentationInput(
                    enabled = true,
                    sessionUsable = true,
                    nativeRequested = false,
                    keyguardOwned = true,
                    sceneVisible = Main.miniPlayerIslandsPresentable() && !MiniPlayerScene.blocksMiniPlayer,
                    controlCenterOpen = MiniPlayerScene.controlCenterIsActive || Main.miniPlayerControlCenterUp(),
                ),
            ).showMini
        val active = (shown && keyguardOwned || noteWouldShow && islandKeys.none { it != MUSIC_ISLAND }) &&
            !rowsHeld()
        if (active != lastActive) {
            // Which input turned the row off or on, and who asked: leaving the cover the row
            // went and came back within 10ms, each a whole list rebuild (2026-09-25).
            lastActive = active
            val by = Throwable().stackTrace.getOrNull(1)?.let { "${it.methodName}:${it.lineNumber}" }
            MiniPlayerRuntime.noteTouch("active=$active by=$by keys=${islandKeys.size} " +
                "ko=$keyguardOwned pres=$presentable blk=${MiniPlayerScene.blocksMiniPlayer} " +
                "nr=$nativeRequested ms=$musicSettled tr=${cardMoving || exchange != null} " +
                "cc=$controlCenterOpen landed=${sceneLandedAt != 0L} morph=${morph != null} " +
                "scene=${Main.coverSceneActive()}")
        }
        LockIslands.setPlayerCard(sessionUsable && nativeRequested)
        LockIslands.setActive(active)
        if (!keyguardOwned) selectedIsland = null
        // While a flight is out and coming back, its end is the small island's place: the small
        // island is the flight, and whatever was there makes way. Once it is out for good the
        // place is the next island's.
        // Coming in (a collapse), from the moment the flight exists: counted only once its morph
        // ran, the small island grew in its place for the frame before and then shrank for it.
        // Going out it waits for the morph, which takes it over in place.
        val held = flight != null && (morph != null || !flightFromSmall) && !flightOut &&
            smallKey == noteMorphKey && !flightLanding
        // Under the media card's morph the group has the small island (groupShowsSmall).
        setSmallShown(shown && smallKey != null && !held && !exchangeHoldsSmall() &&
            (groupShowsSmall() ?: true),
            animate = shown && !snapSmallOnce && group == null && exchange == null)
        snapSmallOnce = false
        if (!keyguardOwned) preferredSmall = null
        if (!Main.keyguardLocked()) {
            releasedFromPill.clear()
            releasedFromSmall.clear()
        }
        if (view != null) {
            val target = if (shown) View.VISIBLE else View.GONE
            if (view.visibility != target) {
                // Up out of nothing on a lock screen already there: it grows in. Coming back
                // under a flight, a card's morph or a switch, or with the row's wake fade, those
                // bring it; and a row going just goes.
                val newRow = lastShownKeys.isEmpty()
                val growIn = target == View.VISIBLE && keyguardOwned && !frameTaken() &&
                    (rowQuiet() && Main.screenOnCached() || newRow)
                // The last island gone from a lock screen that stays: it goes back into nothing.
                // Not for a row put away with the card, the cover, the unlock or the control centre.
                // The pill still has a notification in it and nothing is left for the row: no
                // island, or only the music on its card (rowGoing). Not the pill that was the
                // music and has just gone up into its card - that has already gone, as its morph.
                val rowGone = target == View.GONE && !pillShowsMusic &&
                    islandKeys.none { it != MUSIC_ISLAND } &&
                    (islandKeys.isEmpty() || nativeRequested || Main.coverModeOn()) && enabled &&
                    Main.keyguardLocked() && !coverMoving() && !MiniPlayerScene.blocksMiniPlayer &&
                    !controlCenterOpen && !frameTaken()
                // Only a pill on screen goes back where it can be seen. The power key takes the
                // torch's island in the same moment it starts the screen off - the row faded to
                // nothing, the keyguard flagged as going - and a double press brings the screen
                // back without it: gone there in one frame, it was never seen going (2026-09-29).
                // Such a pill waits, as it is, until it is on screen again - lit, or held into
                // the AOD with the row - and goes back then; waited out, it just goes.
                // Half there is enough: coming back on the wake's fade, it goes back as it fades in.
                val seen = pillSeen()
                val shrinkOut = rowGone && seen
                val now = android.os.SystemClock.uptimeMillis()
                val waitBack = rowGone && !seen && !leaving() &&
                    (backWaitSince == 0L || now - backWaitSince < BACK_WAIT_MS)
                if (waitBack && backWaitSince == 0L) {
                    backWaitSince = now
                    MiniPlayerRuntime.noteGone("wait away=${MiniPlayerScene.keyguardGoingAway} " +
                        "pillFade=${"%.2f".format(followPillFade)} screen=${Main.screenOnCached()} aod=${MiniPlayerScene.aodActive}")
                }
                if (!waitBack) backWaitSince = 0L
                // Also the way back already running and cut here: the else below ends it in a frame.
                if (target == View.VISIBLE) MiniPlayerRuntime.noteGone(
                    "UP grow=$growIn new=$newRow seen=${pillSeen()} sel=${selectedIsland?.takeLast(6)} keys=${islandKeys.joinToString(",") { it.takeLast(6) }} " +
                    "owned=$keyguardOwned screen=${Main.screenOnCached()} aod=${MiniPlayerScene.aodActive} row=${quietWhy()}")
                if (target == View.GONE && !waitBack && (!leaving() || !shrinkOut)) MiniPlayerRuntime.noteGone(
                    (if (shrinkOut) "back" else if (leaving()) "CUT mid-way" else "CUT") + " sel=${selectedIsland?.takeLast(6)} " +
                    "keys=${islandKeys.joinToString(",") { it.takeLast(6) }} pillMusic=$pillShowsMusic " +
                    "native=$nativeRequested on=$enabled away=${MiniPlayerScene.keyguardGoingAway} " +
                    "locked=${Main.keyguardLocked()} cover=${Main.coverSceneActive()} " +
                    "blocks=${MiniPlayerScene.blocksMiniPlayer} cc=$controlCenterOpen " +
                    "screen=${Main.screenOnCached()} row=${quietWhy()}")
                if (shrinkOut) startDisappear()
                else if (waitBack) Unit
                else if (rowGone && leaving()) Unit // on its way back already, seen or not
                else {
                    if (rowGone) lastShownKeys = emptyList()
                    if (target == View.GONE) endAppear()
                    view.visibility = target
                    if (growIn) startAppear()
                }
            } else {
                if (target == View.VISIBLE && leaving()) startAppear()
                backWaitSince = 0L
            }
            view.setInteractionsEnabled(canShow() && !controlCenterOpen && !MiniPlayerScene.aodActive && !leaving() &&
                backWaitSince == 0L)
            if (view.visibility == View.VISIBLE && !leaving() && backWaitSince == 0L && islandKeys.isNotEmpty()) {
                lastShownKeys = islandKeys
            }
        }
        updateNativeSuppression(suppressCard && musicSettled)
        if (morph == null && keyguardOwned &&
            (nativeRequested || Main.coverSceneActive())) ensureNativeHeaderVisible()
        val log = "nativeRequested=$nativeRequested " +
            "showMini=${presentation.showMini} suppressNative=${presentation.suppressNative} " +
            "keyguardOwned=$keyguardOwned sceneVisible=$sceneVisible center=$controlCenterOpen " +
            "sceneOverride=${Main.coverSceneActive()} transition=${morph != null}"
        if (log != lastPresentationLog) {
            lastPresentationLog = log
            Xp.d("MCMini: presentation $log")
        }
        // A focus notification's second button while the pill is the only island: the big one.
        // Out of sight under a switch or a flight, it is set, not grown: it grew in only once the
        // pill was given back, a beat after everything else had landed.
        view?.setSecondShown(shown && smallKey == null, animate = !pillHeld() && !exchangeHoldsPill())
    } finally { android.os.Trace.endSection() } }

    private fun updateNativeSuppression(suppress: Boolean) {
        val wasRequested = nativeSuppressionRequested
        nativeSuppressionRequested = suppress
        if (suppress) updateHeader()
        else if (wasRequested || suppressedHeaders.hasOverrides) restoreHeader()
    }

    private fun ensureNativeHeaderVisible() {
        // A dismissed card is the OEM's to take away, not ours to bring back.
        if (!Main.miniPlayerMediaCardPresent()) return
        val current = transitionHeader() ?: return
        if (current.visibility != View.VISIBLE) current.visibility = View.VISIBLE
        if (current.alpha < 0.99f) current.alpha = 1f
    }

    private fun updateHeader() {
        val current = header?.get()?.takeIf { it.isAttachedToWindow && !forceHeaderRefresh }
            ?: Main.miniPlayerMediaHeader()
        forceHeaderRefresh = false
        val previous = header?.get()
        if (previous !== current) {
            header = current?.let(::WeakReference)
            if (previous != null && current != null) {
                Xp.log("MCMini: native media header replaced while suppression remains active")
            }
        }
        if (current == null) return
        // INVISIBLE keeps the OEM layout measured but prevents its renderer/property animator
        // from winning a frame over an alpha-only suppression during metadata replacement.
        suppressedHeaders.suppress(current,
            if (current.visibility == View.INVISIBLE) View.VISIBLE else current.visibility,
            if (current.alpha <= 0f) 1f else current.alpha) { state ->
            if (current.visibility != state.visibility) current.visibility = state.visibility
            if (current.alpha != state.alpha) current.alpha = state.alpha
        }
    }

    private fun restoreHeader() {
        nativeSuppressionRequested = false
        suppressedHeaders.restore { view, state ->
            view.visibility = state.visibility
            view.alpha = state.alpha
        }
    }

    /** The row laid out again on the next frame, for `op fod`. */
    fun relayout() = schedulePosition()

    private fun schedulePosition() {
        if (positionPosted) return
        positionPosted = true
        host.postOnAnimation { positionPosted = false; position() }
    }

    /** The pill at rest: its size, and the centre of the row it is laid out in. */
    private class PillRest(val width: Int, val height: Int, val centerX: Float, val centerY: Float)

    /** The stack's end as far over the pill as the pill is over the screen's edge. */
    private fun tabletStackEnd(rest: PillRest?) {
        val screenH = host.rootView.height
        if (rest == null || screenH <= 0) return MiniPlayerRuntime.wantStackEnd(-1, 0)
        val y = IntArray(2).also(host::getLocationOnScreen)[1] + rest.centerY
        val below = screenH - (y + rest.height / 2f)
        val res = host.resources
        MiniPlayerRuntime.wantStackEnd((y - rest.height / 2f - below).roundToInt() + MiniPlayerRuntime.stackEndPadding(res), screenH)
    }

    private var capsuleWanted = false

    /** The player ends over a capsule lifted off the sensor, while one stays under it: not for the music alone. */
    private fun liftedStackEnd() {
        val rest = if (capsuleWanted && compactTarget == 0f && islandKeys.any { it != MUSIC_ISLAND })
            pillRest(smallKey != null) else null
        MiniPlayerRuntime.limitStackEndAboveCapsule(if (rest == null || fingerprintLift == 0f) null
            else (IntArray(2).also(host::getLocationOnScreen)[1] + rest.centerY - rest.height / 2f).roundToInt() -
                dp(COLOROS_FINGERPRINT_GAP_DP), host.resources)
    }

    /**
     * Where the pill rests with a small island beside it ([small]) or alone - the row's own
     * layout (position), asked for another row than the one showing: an island landing in the
     * pill is laid out for the row it lands in (fitToPill).
     */
    private fun pillRest(small: Boolean): PillRest? {
        if (host.width <= 0 || host.height <= 0) return null
        // Where the buttons are laid out, not where they are drawn: whatever moves them on top
        // of their layout (the swipe, the doze) reaches the pill through followShortcuts.
        // Taking their drawn place here as well moved the pill twice as far as they went.
        // Only the ones switched on: one switched off takes no disc, and gives no room up.
        // Both had to be laid out before - one switched off since SystemUI started never was,
        // and the row went to the middle of the screen (#13).
        val l = if (placesRow(left)) restCentre(left) else null
        val r = if (placesRow(right)) restCentre(right) else null
        val centerX = if (l != null && r != null) (l[0] + r[0]) / 2f else host.width / 2f
        val config = this.config
        val requestedWidth = dp(config.getDouble(MiniPlayerConfig.WIDTH).toFloat())
        val height = (discDiameter() * rowStyleScale()).roundToInt()
        val centerY = clearOfFingerprint(rowCentreY(l, r, height), height)
        // A tablet: as wide as the media card, like every notification there (the maintainer's
        // call), whatever the style's width; centred, as the card is.
        val card = Main.cardWidth()
        if (left.tag == "hmc_tablet_left" && card in 1..host.width) {
            val pillWidth = if (!small) card else MiniPlayerGeometry.pillBesideIslandPx(card, card,
                height, dp(MiniPlayerGeometry.DISC_GAP_DP), dp(MiniPlayerGeometry.MIN_PILL_DP))
            return compactRest(PillRest(pillWidth, height, host.width / 2f, centerY))
        }
        if ((l == null || r == null) && config.optBoolean(MiniPlayerConfig.ADAPTIVE_WIDTH)) {
            widenedRest(l, r, small, height, centerY)?.let { return compactRest(it) }
        }
        // Clear of the discs, a circle as tall as the pill on each button. Laid out rather than
        // shown: the buttons are put away in the doze, and the pill must not widen for it.
        // ColorOS's capsule takes the room its smaller torch and camera give up.
        val shortcutD = shortcutDiameter().toFloat()
        val width = sizedPillWidth(MiniPlayerGeometry.clearOfDiscsPx(
            MiniPlayerGeometry.widthPx(min(maxOf(requestedWidth, if (colorOs()) host.width else 0),
                (host.width * if (colorOs()) .72f else .64f).toInt()),
                host.width, centerX, dp(12f)),
            centerX, l?.get(0), r?.get(0), shortcutD,
            // ColorOS keeps room either side for its brackets.
            dp(MiniPlayerGeometry.DISC_GAP_DP + if (colorOs()) COLOROS_BRACKET_ROOM_DP else 0f).toFloat(),
            dp(MiniPlayerGeometry.MIN_PILL_DP)))
        // With a small island the pill makes room for it, the two centred as one group - and
        // the group kept clear of both discs: the camera's touch area is wider than its disc,
        // and a group reaching into it lost the small island's taps to the camera.
        val gap = dp(MiniPlayerGeometry.DISC_GAP_DP)
        val pillWidth = if (!small) width else MiniPlayerGeometry.pillBesideIslandPx(width,
            MiniPlayerGeometry.clearOfDiscsPx(
                MiniPlayerGeometry.widthPx(host.width, host.width, centerX, dp(12f)),
                centerX, l?.get(0), r?.get(0), shortcutD, gap.toFloat(), 0),
            height, gap, dp(MiniPlayerGeometry.MIN_PILL_DP))
        return compactRest(PillRest(pillWidth, height, centerX, centerY))
    }

    /**
     * A shortcut switched off in the lock screen's settings: the OEM makes its image and its
     * frame GONE and leaves both in the tree (ShortcutViewLayoutController.updateShortcutView).
     * Put away for the doze or the PIN pad it is still switched on - that is the row's fade,
     * and the row must not widen for it.
     */
    private fun switchedOff(button: View): Boolean = button.visibility == View.GONE

    /** A button the row is laid out by: switched on, and laid out. */
    private fun placesRow(button: View): Boolean =
        !switchedOff(button) && button.width > 0 && button.height > 0

    /**
     * The row's height on the screen: the buttons', or where one switched off was laid out
     * last - GONE is not laid out again, it keeps its place - or, with neither ever laid out,
     * where a row was last seen in this SystemUI, as a share of the screen. Only a SystemUI
     * started with both switched off has none of those, and the row sits above the
     * navigation bar.
     */
    private fun rowCentreY(l: FloatArray?, r: FloatArray?, height: Int): Float {
        val y = when {
            l != null && r != null -> (l[1] + r[1]) / 2f
            l != null -> l[1]
            r != null -> r[1]
            left.height > 0 -> restCentre(left)[1]
            right.height > 0 -> restCentre(right)[1]
            else -> null
        }
        if (y != null) {
            MiniPlayerRuntime.rowCentreShare = y / host.height
            return y
        }
        val share = MiniPlayerRuntime.rowCentreShare
        if (!share.isNaN()) return share * host.height
        val inset = runCatching {
            host.rootWindowInsets?.getInsetsIgnoringVisibility(
                android.view.WindowInsets.Type.systemBars())?.bottom
        }.getOrNull() ?: 0
        return (host.height - inset - dp(12f) - height / 2f).coerceAtLeast(height / 2f)
    }

    /** How far the capsule is lifted off the sensor now, and as last laid out. */
    private var fingerprintLift = 0f
    private var fingerprintLiftShown = 0f

    /**
     * ColorOS 17's capsule over an in-display print (OplusKeyguardBottomAreaColorHelper): its
     * bottom 16dp above the sensor while the print is what unlocks, down again once the lock
     * screen opens without it. A sensor above the capsule leaves it where it is; the torch and
     * camera never move. Only the full-size capsule: at 80% it already sits below the print.
     */
    private fun clearOfFingerprint(centerY: Float, height: Int): Float {
        fingerprintLift = 0f
        // A rect given by `op fod` stands in for a print that is what unlocks.
        if (Main.alwaysSink() || !MiniPlayerConfig.fullSizeButtons(config) ||
            MiniPlayerScene.canDismissLockScreen && MiniPlayerRuntime.fodProbe == null) return centerY
        val fod = fingerprintInHost() ?: return centerY
        if (fod.bottom <= centerY - height / 2f) return centerY
        val lifted = fod.top - dp(COLOROS_FINGERPRINT_GAP_DP) - height / 2f
        if (lifted >= centerY) return centerY
        fingerprintLift = centerY - lifted
        return lifted
    }

    /** The sensor in the host's coordinates, or null. */
    private fun fingerprintInHost(): android.graphics.Rect? {
        val fod = MiniPlayerRuntime.fingerprintArea(context) ?: return null
        val at = IntArray(2).also(host::getLocationOnScreen)
        return android.graphics.Rect(fod).apply { offset(-at[0], -at[1]) }
    }

    /** Compare the physical sensor with the unmodified pill row, independent of enrollment. */
    fun highFingerprint(area: android.graphics.Rect): Boolean? {
        if (host.width <= 0 || host.height <= 0) return null
        val l = if (placesRow(left)) restCentre(left) else null
        val r = if (placesRow(right)) restCentre(right) else null
        val height = dp(MiniPlayerConfig.visibleHeightDp(config.toString()))
        val rowTop = rowCentreY(l, r, height) - height / 2f +
            IntArray(2).also(host::getLocationOnScreen)[1]
        return NotificationPillPolicy.highSensor(area.bottom.toFloat(), rowTop)
    }

    /** For `op fod`: the sensor as the row sees it, and where the row is. */
    fun describeFingerprint(): String {
        val fod = fingerprintInHost()
        val rest = pillRest(smallKey != null)
        return "sensor(host)=${fod ?: "none"} row centre=${rest?.centerY} height=${rest?.height}" +
            " compactAvailable=${MiniPlayerRuntime.notificationCompactingAvailable(context)} compact=$compactProgress" +
            " enabled=${config.optBoolean(MiniPlayerConfig.COMPACT_NOTIFICATIONS)}" +
            " size=${config.optDouble(MiniPlayerConfig.NOTIFICATION_SIZE, 80.0)}" +
            " drop=${config.optDouble(MiniPlayerConfig.NOTIFICATION_DROP, 16.0)}" +
            " expanded=${musicExpanded(includeCover = true)}"
    }

    /**
     * The row across the room a switched-off shortcut leaves (MiniPlayerConfig.ADAPTIVE_WIDTH):
     * from the disc still there, or from where the missing disc's outer edge would be, across
     * to the other side - the pill and its small island centred in it as one group. Null when
     * that room is narrower than the pill's least width.
     */
    private fun widenedRest(l: FloatArray?, r: FloatArray?, small: Boolean, height: Int,
                            centerY: Float): PillRest? {
        val gap = dp(MiniPlayerGeometry.DISC_GAP_DP)
        val shortcutRadius = shortcutDiameter() / 2f
        // The discs' outer margin, from a button still laid out, switched off or not.
        val margin = listOf(left, right).firstOrNull { it.width > 0 && it.height > 0 }
            ?.let { restCentre(it)[0] }
            ?.let { cx -> (min(cx, host.width - cx) - shortcutRadius).coerceAtLeast(dp(12f).toFloat()) }
            ?: dp(12f).toFloat()
        val start = l?.let { it[0] + shortcutRadius + gap } ?: margin
        val end = r?.let { it[0] - shortcutRadius - gap } ?: (host.width - margin)
        val room = (end - start).toInt()
        val least = dp(MiniPlayerGeometry.MIN_PILL_DP)
        if (room < least) return null
        val width = sizedPillWidth(room)
        val pillWidth = if (!small) width
            else MiniPlayerGeometry.pillBesideIslandPx(width, room, height, gap, least)
        return PillRest(pillWidth, height, (start + end) / 2f, centerY)
    }

    private var compactProgress = 0f
    private var compactTarget = 0f
    private var compactAnimator: android.animation.ValueAnimator? = null

    private fun updateNotificationCompacting() {
        val enabled = config.optBoolean(MiniPlayerConfig.COMPACT_NOTIFICATIONS)
        val target = if (NotificationPillPolicy.active(
            enabled,
            enabled && MiniPlayerRuntime.notificationCompactingAvailable(context),
            musicExpanded(includeCover = true),
            selectedIsland != null && selectedIsland != MUSIC_ISLAND,
            MiniPlayerScene.aodActive || !Main.keyguardLocked())) 1f else 0f
        if (target == compactTarget) return
        compactTarget = target
        compactAnimator?.cancel()
        if (player?.visibility != View.VISIBLE) {
            compactProgress = target
            return
        }
        compactAnimator = android.animation.ValueAnimator.ofFloat(compactProgress, target).apply {
            duration = 240L
            interpolator = android.view.animation.PathInterpolator(0.2f, 0f, 0.2f, 1f)
            addUpdateListener {
                compactProgress = it.animatedValue as Float
                schedulePosition()
            }
            start()
        }
    }

    private fun compactScale(): Float = 1f - compactProgress *
        (1f - MiniPlayerConfig.notificationSize(config.optDouble(MiniPlayerConfig.NOTIFICATION_SIZE, 80.0)) / 100f)

    /** The pill alone changes; the shortcut buttons retain their original geometry. */
    private fun compactRest(rest: PillRest): PillRest {
        if (compactProgress == 0f) return rest
        val scale = compactScale()
        val height = (rest.height * scale).roundToInt().coerceAtLeast(1)
        // The overlay can use the navigation inset; reserve only its screen-edge margin.
        val y = NotificationPillPolicy.loweredCenter(rest.centerY, height.toFloat(),
            host.height.toFloat(), dp(4f).toFloat(), dp(MiniPlayerConfig.notificationDrop(
                config.optDouble(MiniPlayerConfig.NOTIFICATION_DROP, 16.0))).toFloat(), compactProgress)
        return PillRest((rest.width * scale).roundToInt().coerceAtLeast(1), height, rest.centerX, y)
    }

    private fun position() {
        updateNotificationCompacting()
        liftedStackEnd()
        val view = player ?: return
        if (view.visibility != View.VISIBLE || spread != null && spread?.rowSeats == null) return
        val small = smallKey != null
        val rest = pillRest(small) ?: return
        stylePillFace(view)
        val pillWidth = rest.width
        val height = rest.height
        val centerY = rest.centerY
        val gap = dp(MiniPlayerGeometry.DISC_GAP_DP)
        val group = pillWidth + if (small) gap + height else 0
        val groupLeft = rest.centerX - group / 2f
        if (small) {
            smallRest[0] = groupLeft + pillWidth + gap + height / 2f
            smallRest[1] = centerY
        }
        // The asked-for size, not view.width: a morph resizes the frame while this still runs.
        // The spring first, then the new size: set the other way round, the pill was drawn at
        // its new width for the frame before its spring set out from the old one.
        val x = groupLeft - view.left
        val y = centerY - height / 2f - view.top
        view.setBaseTranslation(x, y)
        // Lifted or let down: from where it was, on the pill's own spring.
        val liftStep = fingerprintLift - fingerprintLiftShown
        fingerprintLiftShown = fingerprintLift
        if (liftStep != 0f && view.isShown) {
            view.setNudge(view.nudgeX, view.nudgeY + liftStep)
            view.springNudgeBack(0f, 0f)
        }
        rowTarget(groupLeft, pillWidth.toFloat())
        placeHints()
        if (view.layoutParams.width != pillWidth || view.layoutParams.height != height) {
            view.layoutParams = view.layoutParams.apply { this.width = pillWidth; this.height = height }
            schedulePosition()
        }
    }

    private fun togglePlayback() = command(
        PlaybackState.ACTION_PAUSE, PlaybackState.ACTION_PLAY,
        KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
    ) { current, playing ->
        if (playing) current.transportControls.pause() else current.transportControls.play()
    }

    private fun skip(next: Boolean) = command(
        if (next) PlaybackState.ACTION_SKIP_TO_NEXT else PlaybackState.ACTION_SKIP_TO_PREVIOUS,
        if (next) PlaybackState.ACTION_SKIP_TO_NEXT else PlaybackState.ACTION_SKIP_TO_PREVIOUS,
        if (next) KeyEvent.KEYCODE_MEDIA_NEXT else KeyEvent.KEYCODE_MEDIA_PREVIOUS,
    ) { current, _ ->
        if (next) current.transportControls.skipToNext() else current.transportControls.skipToPrevious()
    }

    private fun command(actionWhenPlaying: Long, actionWhenPaused: Long, fallbackKey: Int,
                        transport: (MediaController, Boolean) -> Unit) {
        handler.post {
            runCatching {
                val current = chooseController() ?: controller
                val playing = current?.playbackState?.state == PlaybackState.STATE_PLAYING
                val action = if (playing) actionWhenPlaying else actionWhenPaused
                val supported = current?.playbackState?.actions?.and(action) != 0L
                if (current != null && supported) {
                    runCatching { transport(current, playing) }
                        .onFailure { dispatchFallback(fallbackKey) }
                } else dispatchFallback(fallbackKey)
            }.onFailure { Xp.w("MCMini: media command failed: $it") }
        }
    }

    private fun dispatchFallback(key: Int) {
        val manager = audio ?: return
        val now = android.os.SystemClock.uptimeMillis()
        runCatching {
            manager.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, key, 0))
            manager.dispatchMediaKeyEvent(KeyEvent(now,
                android.os.SystemClock.uptimeMillis(), KeyEvent.ACTION_UP, key, 0))
        }
    }

    private fun dp(value: Float) = (value * context.resources.displayMetrics.density + .5f).toInt()

}

/** The small island's nudge home: MiniPlayerView's OFFSET_RESPONSE, CoverMorphMotion's damping. */
private const val SMALL_NUDGE_RESPONSE = 0.32f
private const val SMALL_NUDGE_DAMPING = 0.8f

/** How long the pill waits, down, for a scene its morph has just landed into. */
private const val SCENE_WAIT_MS = 1000L

/** After the doze, the buttons are the lock screen's again within this long whatever happens. */
private const val HOLD_MAX_MS = 2000L

/** ...and once its own alpha has been back at full for this long. */
private const val HOLD_SETTLE_MS = 300L

/** In a doze that does not hold the buttons, the row faded below this is gone (unheldInDoze). */
private const val DOZE_GONE = 0.05f

/** The full-screen AOD's colour run quiet this long: over, whether or not it said so. */
private const val AOD_DIM_SETTLE_MS = 600L

/** Awake with no colour run at all: back to the recipe after this long. */
private const val AOD_DIM_WAKE_MS = 1500L

/** A disc's frame against its diameter: room for the widest swelling and squeeze. */
private const val DISC_FRAME = 1.6f

/** A flight's home: the small island's circle, or the pill. */
private const val HOME_SMALL = 0
private const val HOME_PILL = 1

/**
 * The row's layout spring: CHANGE_EASE's response with more give, so the pill overshoots its
 * new width and comes back - and squeezes with its speed, [ROW_SQUASH] of its height per
 * width-per-second, at most [ROW_SQUASH_MAX].
 */
private const val ROW_DAMPING = 0.7f
private const val ROW_SQUASH = 0.02f
private const val ROW_SQUASH_MAX = 0.08f

/** What a switch does with the small island: see Swap.smallMode. */
private const val SMALL_KEPT = 0
private const val SMALL_FROM_PILL = 1
private const val SMALL_POP = 2
private const val SMALL_EMERGE = 3
private const val SMALL_FROM_GHOST = 4
/** The small island's pulse (smallIslandScaleAnimation): 1.1, sinInOut 200ms each way after 100ms. */
private const val PULSE_SCALE = 1.1f
private const val PULSE_MS = 200f
private const val PULSE_DELAY_MS = 100f
/** The fastest a switch cut short hands its speed on, in its progress a second. */
private const val SWAP_CARRY_MAX = 8f

/** From here on, a stand-in shrinking into the small island hands over to it. */
private const val GHOST_HANDOFF = 0.85f

/** What kind of switch: see Swap.kind. */
/** Where the card coming down in an expanded switch lands: the big place, the small one, hiding. */
private const val LAND_PILL = 0
private const val LAND_SMALL = 1
private const val LAND_HIDDEN = 2

private const val SWAP_PAIR = 0
private const val SWAP_NEXT = 1
private const val SWAP_PREV = 2
/** ColorOS's capsule taking another island where it stands (startUpdate). */
private const val SWAP_UPDATE = 3

// The ColorOS spread (colorOsSpread), from its ExtStateAnimParams: the cards' blur folded (70 px
// at ColorOS's 560 dpi) and their size behind the capsule.
private const val SPREAD_BLUR_PX = 70f
private const val COLOROS_DENSITY = 3.5f
private const val SPREAD_FIRST_SCALE = 0.85f
private const val SPREAD_SCALE_STEP = 0.1f
private const val SPREAD_SCALE_MIN = 0.1f
// Geometry shares a nearly critical response; a long list must not stretch the delay forever.
private const val SPREAD_ROW_RESPONSE = 0.45f
private const val SPREAD_ROW_DAMPING = 0.999f
// Fold progress runs 1 to 0: hide the cards before their content loses its shape.
private const val SPREAD_FADE_FROM = 0.22f
private const val SPREAD_FADE_END = 0.03f
private const val SPREAD_BLUR_FROM = 0.12f
private const val SPREAD_FOLD_BLUR = 0.2f
/** Rows past the stack's pile shown per frame as the spread takes them (spreadCardsTo). */
private const val SPREAD_SHOW_PER_FRAME = 2
/**
 * The rear cards go over to the stack's own places once grown this far, on this response - from
 * the start, alongside their own springs: after them, the column first stood at our spacing, then
 * gathered into HyperOS's pile as a second motion (the user, 2026-10-26).
 */
private const val SPREAD_HANDOFF_FROM = 0f
private const val SPREAD_HANDOFF_RESPONSE = 0.18f
private const val SPREAD_SMALL_BLUR = 0.6f
// ColorOS ExtStateAnimParams CapsuleToStack dragMaxDistance / dragMaxAction (px at 560 dpi): how
// far the capsule follows the finger.
private const val SPREAD_DRAG_MAX_PX = 200f
private const val SPREAD_NUDGE_BACK_RESPONSE = 0.35f
// ColorOS DraggerParams stack dragMaxAction (dp) and StackToCapsule translationY spring.
private const val SPREAD_LIST_DRAG_ACTION_DP = 60f
private const val SPREAD_FOLD_RESPONSE = 0.35f
private const val SPREAD_FOLD_DAMPING = 0.75f

// ColorOS SystemUI CapsuleSpringAnimParams.SwitchParams ("新增动画_1到多"), (bounce, response)
// as damping 1 - bounce. Width: (0.4, 0.9) with an initial -3500 px/s at 560 dpi (the light
// level; -4800 full) - the kick that makes it dip before it opens to the new width.
private const val UPDATE_WIDTH_RESPONSE = 0.9f
private const val UPDATE_WIDTH_DAMPING = 0.6f
private const val UPDATE_KICK_DP = 1000f
// No bounce; Jelly divides by sqrt(1 - damping^2), so not quite 1.
private const val UPDATE_DAMPING = 0.99f
// OldCard: blur (0, 0.9), fade (0, 0.3), scale (0, 0.15) to Common.minScale 0.2.
private const val UPDATE_OLD_BLUR_RESPONSE = 0.9f
private const val UPDATE_OLD_ALPHA_RESPONSE = 0.3f
private const val UPDATE_OLD_SCALE_RESPONSE = 0.15f
private const val UPDATE_OLD_MIN_SCALE = 0.2f
// NewCard: blur (0, 0.5) out of Common.maxBlur.
private const val UPDATE_NEW_BLUR_RESPONSE = 0.5f
// shortcut: ColorOS's maxBlur is 120 in its own blur units; 12 dp matched by eye to its recording (sharp ~0.2 s in).
private const val UPDATE_BLUR_DP = 12f
/** A capsule centred elsewhere for the new island gets there over this long. */
private const val UPDATE_MOVE_MS = 350f

/**
 * The super island's other springs (FolmeEase.spring(damping, response)): APPEAR 0.7/0.5,
 * SHOW 0.95/0.35, HIDDEN 1.0/0.2 (0.99 here: the spring's closed form divides by
 * sqrt(1 - damping^2)), ALPHA 0.95/0.15.
 */
private const val APPEAR_RESPONSE = 0.5f
private const val APPEAR_DAMPING = 0.7f
/** The pill coming up out of nothing grows from this share of its size, and goes back to it. */
private const val APPEAR_SCALE = 0.6f
/** Its content's blur while it is smallest. */
private const val APPEAR_BLUR_DP = 8f
/** Below this share of the way it is fully faded out. */
private const val APPEAR_FADE_FROM = 0.25f

private const val POP_PATH_HZ = 120

/** popIn's spring from 0 to rest, sampled at [POP_PATH_HZ]: backwards, an island popping out (Swap.popOutAt). */
private val POP_IN_PATH: FloatArray by lazy {
    val j = Jelly(APPEAR_RESPONSE, APPEAR_DAMPING).apply { value = 0f; target = 1f }
    val path = ArrayList<Float>()
    // Up to where it first reaches its size: backwards, the overshoot and the settling held the pill still for 0.2s,
    // and the folding list's capsule landed on it (the user, 2026-11-18).
    while (j.value < 1f && path.size < POP_PATH_HZ * 3) {
        path += j.value
        j.step(1f / POP_PATH_HZ)
    }
    path += 1f
    path.toFloatArray()
}
private const val SHOW_RESPONSE = 0.35f
private const val SHOW_DAMPING = 0.95f
private const val HIDDEN_RESPONSE = 0.2f
private const val HIDDEN_DAMPING = 0.99f
private const val ALPHA_RESPONSE = 0.15f
private const val ALPHA_DAMPING = 0.95f

/** HiddenToBigIsland brings the content in on HIDDEN_EASE with this delay. */
private const val CONTENT_IN_DELAY_MS = 100L

/** A hidden island's size against its own (createHiddenProperties: 20% in on each side). */
private const val HIDDEN_SCALE = 0.6f

/** The cutout's stand-in, as a share of the row's height. */
private const val CUTOUT_SHARE = 0.55f

/** How far an island's content goes out of focus leaving the big island's place. */
/** ColorOS's capsule content blur, 9dp (SystemUIPlugin u4.k / u4.b0: j6.j.a(ctx, 9f)). */
private const val SWAP_BLUR_DP = 9f

/** ColorOS's switch: the waist, the flow and the fold on one spring, without a bounce. */
private const val GOO_RESPONSE = 0.42f
private const val GOO_DAMPING = 0.95f

/** ColorOS's torch and camera against the capsule's height. */
private const val COLOROS_SHORTCUT = 0.8f

/** Room between ColorOS's capsule and its torch and camera, for the brackets, on top of the gap. */
private const val COLOROS_BRACKET_ROOM_DP = 10f

/** ColorOS 17's interval_between_capsule_and_fingerprint. */
private const val COLOROS_FINGERPRINT_GAP_DP = 16f
/** The capsule's lift over which its brackets go, how much they shrink and blur by then. */
private const val BRACKET_LIFT_DP = 40f
private const val BRACKET_LIFT_SHRINK = 0.7f
private const val BRACKET_LIFT_BLUR_DP = 6f

/** Let go past this much of the gesture's way, it runs on to the end; short of it, back. */
private const val GOO_COMMIT_AT = 0.22f

/** A fling either way decides, faster than this, in dp a second. */
private const val GOO_FLING_DP = 900f


/** The music's place in the row of islands, beside the notifications' keys. */
private const val MUSIC_ISLAND = "\u0000music"
/** Every notification but the focus ones, as one island (LockIslands.stackMembers). */
private const val STACK_ISLAND = LockIslands.STACK_KEY

/** An island switch's spring: the super island's CHANGE_EASE. */
private const val SWAP_RESPONSE = 0.4f
private const val SWAP_DAMPING = 0.82f

/** The super island's swipe progress: the pull over half the width, times this. */
private const val SWIPE_SHARE = 0.14f

/**
 * Sideways, tightly: the row is pressing on what is beside it - the torch, the camera, the small
 * island - and a loose follow slid it far too easily (the user, 2026-09-29). It carries the row
 * past the end of its islands too (islandDrag), where the pull presses on a disc instead of
 * switching. Here rather than in the object: the controller's own drag reads it as well.
 */
private fun pillNudgeX(dx: Float, d: Float): Float =
    Math.copySign(MiniCardMorph.rubber(kotlin.math.abs(dx), 24f * d, 0.6f), dx)
/** The stack island's other rows come in over this part of their own way out from under it (pileStack). */
private const val PILE_IN_FROM = 0f
private const val PILE_IN_TO = 0.3f
/** The stack is asked for its list for this long at most, every step, till it is one (showStackAsList). */
private const val LIST_ASK_MS = 900L
private const val LIST_ASK_STEP_MS = 50L
/** An island turned round is told to the stack once it has kept its way this long (turnTo). */
private const val TURN_SETTLE_MS = 200L
/** The stack island's rows are looked for again after this long at the most (pileStack). */
private const val PILE_FIND_MS = 8L
/** Each row's spring: a little softer than the switch's, so the last ones settle with a give. */
private const val PILE_RESPONSE = 0.32f
private const val PILE_DAMPING = 0.74f
/** How much of the lead's way each row starts behind the one before it, and at most. */
private const val PILE_STAGGER = 0.12f
private const val PILE_STAGGER_MAX = 0.48f
/** Live pictures kept per id for the next place to show (liveArt): the pill, the small island, a flight. */
private const val LIVE_SPARES = 3
/** How long a pill whose island went while it was not on screen waits to be seen going back. */
private const val BACK_WAIT_MS = 2500L
/** The rows settle in well under a second; past this the stack is not drawing them (pileSettle). */
private const val PILE_SETTLE_MAX_MS = 2000L

/** A pull under the threshold goes home in this long. */
private const val SPRING_BACK_MS = 320L

/** How long a notification folded back in may take to come back from the stack. */
private const val RETURN_WAIT_MS = 1500L

/** A row hidden on its way out of the stack shows again if it is still there after this. */
private const val ROW_GONE_MS = 1200L

/** How long the row's session may read as stopped between two tracks and still be the music. */
private const val USABLE_GAP_MS = 1000L
/** A row given back early is drawn on for its morph at most this long, whatever happens to it. */
private const val KEPT_MAX_MS = 3000L
/** A row let out again that the stack has not taken back as a row by now is let go. */
private const val REEADD_MAX_MS = 1000L

/** How long a released notification's row may take to be laid out before the pill moves on. */
private const val ROW_WAIT_MS = 800L

/** The whole row out as the stack's list (Spread): where it is, and each island's place. */
private const val SPREAD_WAIT = 0
private const val SPREAD_OPENING = 1
private const val SPREAD_OPEN = 2
private const val SPREAD_CLOSING = 3
private const val SEAT_NONE = -1
private const val SEAT_BIG = 0
private const val SEAT_SMALL = 1
private const val SEAT_HIDDEN = 2

/** The stack's scroll unmoved this many frames, nothing dragging it: it is at rest. */
private const val SPREAD_STILL_FRAMES = 3

/** A spread still between its ends this long after it set out is sent to the nearer one for good. */
private const val SPREAD_GIVE_UP_MS = 3000L

/** A fold landed this long without the stack counting itself folded asks it to finish. */
private const val FOLD_FINISH_MS = 150L

/** A finger pulling the open list this far toward the fold takes the cards home with it. */
private const val SPREAD_PULL_DP = 8f

/** Pulled home past this (from 1, the list), the let-go folds the row home: see spreadFolding. */
private const val SPREAD_FOLD_BELOW = 0.95f

/** A pulled-open spread let go this fast goes the way it was flung, whatever its progress. */
private const val SPREAD_FLING_DP = 800f

/** A pulled-open spread let go slowly opens from this far out, and folds back short of it. */
private const val SPREAD_OPEN_AT = 0.35f
/** ColorOS: let go under this much of the list's way (pulled back down), the capsule goes home. */
private const val SPREAD_HOME_BELOW = 0.02f
/** The tallest a collapsed notification stands in the list, for working out places below it. */
private const val LIST_ROW_MAX_DP = 160f
/**
 * Our pile (spreadCardsTo), HyperOS's own: the second and third cards' scales at rest
 * (NotificationStackingCalculator.calculateScaleFor*StackedCard) and how far each one's foot
 * stands under the card before it (dimen notif_stacking_height_1 and _2).
 */
private const val PILE_SCALE_1 = 0.934f
private const val PILE_SCALE_2 = 0.85f
private const val PILE_HEIGHT_1_DP = 32f
private const val PILE_HEIGHT_2_DP = 12f
/** The opening list's foot (spreadCardsTo): how far above the capsule's foot its cards gather. */
private const val FOOT_SPAN_DP = 27f
/** How much narrower the deepest of them are. */
private const val FOOT_NARROW = 0.18f

/** A row's picture, title and text, by the ids the notification templates give them. */
// A focus notification's row is the plugin's template: its picture (a Lottie view or a still),
// its chronometer or title, and its content line.
private val ICON_NAMES = setOf("right_icon", "icon", "app_icon", "notification_icon", "left_icon",
    "focus_animation", "focus_animation_static", "focus_icon")
private val TITLE_NAMES = setOf("title", "notification_title", "chronometer", "focus_title")
/** A focus template's picture, which the island's picture lands on before any icon. */
private val FOCUS_ART_NAMES = setOf("focus_animation", "focus_animation_static", "focus_icon",
    "focus_large_icon", "focus_small_icon")
private val TEXT_NAMES = setOf("text", "big_text", "notification_text", "focus_content")

/** Below this progress, a flight coming home fades off the small island shown under it. */
private const val FLIGHT_HANDOFF = 0.18f

/** The longest a landed card is held where the stack is settling it, and the least. */
private const val PIN_MS = 1500L
private const val PIN_SETTLE_MS = 150L
/** The held card's spring toward where it is to be; how long a target left stale is believed. */
private const val PIN_RESPONSE = 0.3f
/** Frames the stack's target has to hold, nothing leaving, before a landed card follows it. */
private const val PIN_STEADY_FRAMES = 4

/**
 * The stack's fold, for the rows with no island of their own: pulled, a row follows the finger
 * with friction and goes at most a third of this; let go, it springs back on the stack's
 * release spring (NotificationNumStateAreaAnimator.releaseEase, FolmeEase.spring(1.0, 0.38)).
 */
private const val FOLD_PULL_RANGE_DP = 150f
private const val FOLD_BACK_RESPONSE = 0.38f

/** A row that came after the media card's morph set out comes up to its progress over this long. */
private const val GROUP_JOIN_MS = 160L

/** Views kept for the next switch (prepareSmallView pooled): one going up, one coming down. */
private const val SPARE_VIEWS = 2

/** The shortest a notification pull can be, island to row, in dp. */
private const val NOTE_SPAN_MIN_DP = 160f

/** A named section in a system trace (perfetto, atrace_apps com.android.systemui); free when none is recording. */
internal inline fun <T> traced(name: String, block: () -> T): T {
    android.os.Trace.beginSection(name)
    try {
        return block()
    } finally {
        android.os.Trace.endSection()
    }
}
