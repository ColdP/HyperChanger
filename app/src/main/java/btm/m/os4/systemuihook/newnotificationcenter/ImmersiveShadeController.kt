// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 btm_m
package btm.m.os4.systemuihook.newnotificationcenter

import android.animation.ValueAnimator
import android.content.SharedPreferences
import android.graphics.Color
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import btm.m.os4.systemuihook.hypermusiccover.Xp
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Owns the Immersive Notification Center lifecycle, gesture settle animation, preference
 * synchronization, and wallpaper reveal coordination — cleanly decoupled from hypermusiccover.
 */
object ImmersiveShadeController {

    /** Narrow bridge implemented by ShadeLayer so music-cover code stays free of notification-center logic. */
    interface Host {
        fun root(): ViewGroup?
        fun frame(): FrameLayout?
        fun wallpaperView(): ImageView?
        fun effectActive(): Boolean
        fun keyguardLocked(): Boolean
        fun cornerRadius(): Float
        fun ensurePlacement()
        fun syncShown()
        fun applyCurtain(progress: Float)
        fun setEffectOn(on: Boolean)
        fun resetHostLayer()
        fun invalidateWallpaper()
        fun requestWallpaper()
        fun replayCurrentExpansion()
    }

    private val ui = Handler(Looper.getMainLooper())
    private val state = ShadeGestureState()

    @Volatile private var host: Host? = null
    @Volatile private var enabled = false
    @Volatile private var wallpaperSource = 0
    private var stagedExpansion = false
    private var bottomRefraction = true
    private var wallpaperDimPercent = 0
    private var lastAppliedDimPercent = -1

    private var rawDriver = false
    private var switchDriver = false
    private var settleAnimator: ValueAnimator? = null
    private var settleTarget = 0f
    private var wallpaperReveal: ShadeWallpaperReveal? = null
    private var lastWpBlur = -1
    private var lastCurtainProgress = Float.NaN
    private var lastCurtainWidth = -1
    private var lastCurtainHeight = -1

    private var boundPrefs: SharedPreferences? = null
    private val prefsChanged = SharedPreferences.OnSharedPreferenceChangeListener { prefs, key ->
        if (key == null || isObservedKey(key)) {
            ui.post { readPreferences(prefs) }
        }
    }

    private fun isObservedKey(key: String): Boolean =
        key == KEY_IOS_NOTIFICATION_CENTER ||
            key == KEY_IOS_NOTIFICATION_STAGED_EXPANSION ||
            key == KEY_IOS_NOTIFICATION_BOTTOM_REFRACTION ||
            key == KEY_IOS_NOTIFICATION_WALLPAPER ||
            key == KEY_IOS_NOTIFICATION_HIDE_CLEAR ||
            key == KEY_IOS_NOTIFICATION_HEADER ||
            key == KEY_IOS_NOTIFICATION_CLEAR_STYLE ||
            key == KEY_IOS_NOTIFICATION_CLEAR_MATERIAL ||
            key == KEY_IOS_NOTIFICATION_CLEAR_RADIUS ||
            key == KEY_IOS_NOTIFICATION_CLEAR_PURE_COLOR ||
            key == KEY_IOS_NOTIFICATION_CLEAR_ADVANCED_COLOR ||
            key == KEY_IOS_NOTIFICATION_CLEAR_ADVANCED_OPACITY ||
            key == KEY_IOS_NOTIFICATION_CLEAR_ADVANCED_BLUR ||
            key == KEY_IOS_NOTIFICATION_CLEAR_ADVANCED_HIGHLIGHT ||
            key == KEY_IOS_NOTIFICATION_CLEAR_SOFT_COLOR ||
            key == KEY_IOS_NOTIFICATION_CLEAR_SOFT_OPACITY ||
            key == KEY_IOS_NOTIFICATION_CLEAR_SOFT_BACKDROP_BLUR ||
            key == KEY_IOS_NOTIFICATION_CLEAR_SOFT_BLUR ||
            key == KEY_IOS_NOTIFICATION_CLEAR_SOFT_LUMINANCE ||
            key == KEY_IOS_NOTIFICATION_CLEAR_SOFT_REFRACTION ||
            key == KEY_IOS_NOTIFICATION_HEADER_CONTENT_MODE ||
            key == KEY_IOS_NOTIFICATION_HEADER_CONTENT_TEXT ||
            key == KEY_IOS_NOTIFICATION_HEADER_CONTENT_ICON ||
            key == KEY_IOS_NOTIFICATION_HEADER_BUILTIN_ICON ||
            key == KEY_IOS_NOTIFICATION_HEADER_ICON_SCALE ||
            key == KEY_IOS_NOTIFICATION_HEADER_TEXT_SCALE ||
            key == KEY_IOS_NOTIFICATION_HEADER_ICON_TEXT_SPACING ||
            key == KEY_IOS_NOTIFICATION_SHORTCUTS ||
            key == KEY_IOS_NOTIFICATION_SHORTCUTS_BOTTOM_OFFSET ||
            key == KEY_IOS_NOTIFICATION_BOTTOM_OFFSET ||
            key == KEY_IOS_NOTIFICATION_HEADER_GAP ||
            key == KEY_IMMERSIVE_NOTIFICATION_BLUR_INTENSITY ||
            key == KEY_IMMERSIVE_NOTIFICATION_WALLPAPER_DIM ||
            key == KEY_IMMERSIVE_NOTIFICATION_SETTLE_SPEED ||
            key == KEY_IMMERSIVE_NOTIFICATION_LOW_POWER_MODE ||
            key == KEY_IMMERSIVE_NOTIFICATION_CAPSULE

    /** Single entry point called during SystemUI package load. */
    @JvmStatic
    fun install(loader: ClassLoader, prefs: SharedPreferences?) {
        ShadeMaterialManager.install()
        try {
            val glass = Xp.findClass(
                "com.android.systemui.statusbar.notification.style.vieweffect.MediaViewGlassEffect",
                loader,
            )
            Xp.hookAll(glass, "apply") { chain ->
                val arg0 = chain.args.firstOrNull()
                if (arg0 is View) ShadeMaterialManager.registerMedia(arg0)
                chain.proceed()
            }
        } catch (error: Throwable) {
            Xp.log("[ImmersiveShade] media glass hook unavailable: $error")
        }
        if (prefs != null) bindPreferences(prefs)
        ShadeHooks.install(loader)
    }

    @JvmStatic
    fun bindHost(bridge: Host) {
        host = bridge
    }

    @JvmStatic
    fun onHostViewsCreated(root: ViewGroup, wp: ImageView, glass: ShadeGlassView) {
        wallpaperReveal = ShadeWallpaperReveal(wp, glass)
        lastWpBlur = -1
        lastAppliedDimPercent = -1
        lastCurtainProgress = Float.NaN
        lastCurtainWidth = -1
        lastCurtainHeight = -1
        ShadePresentation.attach(root)
    }

    @JvmStatic
    fun onHostViewsDestroyed() {
        wallpaperReveal?.reset()
        wallpaperReveal = null
        lastWpBlur = -1
        lastAppliedDimPercent = -1
        lastCurtainProgress = Float.NaN
        lastCurtainWidth = -1
        lastCurtainHeight = -1
    }

    @JvmStatic
    fun onHostLayoutChanged() {
        lastCurtainProgress = Float.NaN
        if (enabled && state.progress > 0f) applyProgress()
    }

    @JvmStatic
    fun bindPreferences(prefs: SharedPreferences) {
        boundPrefs = prefs
        readPreferences(prefs)
        prefs.registerOnSharedPreferenceChangeListener(prefsChanged)
    }

    @JvmStatic
    fun isEnabled(): Boolean = enabled

    @JvmStatic
    fun isWallpaperEnabled(): Boolean = enabled && wallpaperSource != 2

    @JvmStatic
    fun isLockWallpaperSelected(): Boolean = enabled && wallpaperSource == 0

    @JvmStatic
    fun isKeyguardLocked(): Boolean = host?.keyguardLocked() == true

    @JvmStatic
    fun isNotificationPanelEnabled(): Boolean =
        enabled && !state.controlCenter && state.progress > 0f && host?.effectActive() == true

    @JvmStatic
    fun isNotificationPanelIntercepting(): Boolean =
        enabled && !state.controlCenter && !state.switching && host?.effectActive() == true

    @JvmStatic
    fun shouldDeferNotificationHide(): Boolean =
        isNotificationPanelEnabled() && !state.switching && state.progress > 0f

    @JvmStatic
    fun onRawControllerAvailable() {
        rawDriver = true
    }

    @JvmStatic
    fun onSwitchDriverAvailable() {
        switchDriver = true
    }

    @JvmStatic
    fun onFallbackExpansion(fraction: Float) {
        if (!enabled || rawDriver) return
        state.move(fraction)
        applyProgress()
    }

    @JvmStatic
    fun onRawExpansion(height: Float, threshold: Float, tracking: Boolean, animate: Boolean) {
        if (!enabled) return
        val panelHeight = host?.root()?.height?.toFloat() ?: 0f
        if (state.controlCenter || state.switching) {
            state.gestureTarget(height, threshold, panelHeight, false)
            return
        }
        val target = state.gestureTarget(height, threshold, panelHeight, tracking)
        ShadePresentation.setGestureActive(tracking)
        if (tracking || !animate) {
            cancelSettle()
            state.move(target)
            applyProgress()
            return
        }
        if (settleAnimator != null && settleTarget == target) return
        cancelSettle()
        if (abs(state.progress - target) < 0.001f) {
            state.move(target)
            applyProgress()
            return
        }
        val durationScale = ShadePresentation.settleDurationScale()
        val settle = ValueAnimator.ofFloat(state.progress, target).apply {
            duration = max(120L, (max(180L, (380L * abs(state.progress - target)).toLong()) * durationScale).toLong())
            interpolator = DecelerateInterpolator(1.5f)
            addUpdateListener { anim ->
                if (settleAnimator !== anim) return@addUpdateListener
                state.move(anim.animatedValue as Float)
                applyProgress()
            }
        }
        settleAnimator = settle
        settleTarget = target
        settle.start()
    }

    @JvmStatic
    fun onControlCenterAppearance(visible: Boolean) {
        if (switchDriver && visible) return
        val wasControlCenter = state.controlCenter
        state.controlCenter(visible)
        if (visible) {
            cancelSettle()
            hideLayer()
            ShadePresentation.finishPresentation()
        } else if (wasControlCenter) {
            cancelSettle()
            state.move(0f)
            hideLayer()
            ShadePresentation.finishPresentation()
        }
    }

    @JvmStatic
    fun onNotificationAppearance(visible: Boolean) {
        if (switchDriver && visible) return
        if (!visible) {
            if (state.switching) return
            cancelSettle()
            state.move(0f)
            hideLayer()
            ShadePresentation.finishPresentation()
            return
        }
        val returning = state.controlCenter
        state.notification()
        if (enabled && returning) {
            cancelSettle()
            state.move(1f)
            applyProgress()
        }
    }

    @JvmStatic
    fun onNotificationHidden() {
        if (state.switching) return
        cancelSettle()
        state.gestureTarget(0f, 0f, 0f, false)
        state.move(0f)
        if (enabled) hideLayer()
        ShadePresentation.finishPresentation()
    }

    @JvmStatic
    fun onSwitchProgress(progress: Float, switching: Boolean) {
        if (!state.switchProgress(progress, switching)) return
        if (!enabled) return
        ShadePresentation.setSwitching(state.switching)
        cancelSettle()
        applyProgress()
    }

    @JvmStatic
    fun resetAll() {
        ShadeBackdropBlur.release()
        cancelSettle()
        wallpaperReveal?.reset()
        state.clear()
        ShadePresentation.update(0f, 0f, false, null)
        ShadeHooks.finishDeferredHide()
        ShadeMaterialManager.setActive(false, host?.root())
        lastWpBlur = -1
        lastCurtainProgress = Float.NaN
    }

    @JvmStatic
    fun applyProgress() {
        val h = host ?: return
        val frame = h.frame() ?: return
        if (state.controlCenter || state.progress <= 0f || state.switchFraction <= 0f || !h.effectActive()) {
            hideLayer()
            return
        }
        h.ensurePlacement()
        h.syncShown()
        val showWallpaper = isWallpaperEnabled()
        val staged = stagedExpansion
        val root = h.root()
        ShadeBackdropBlur.update(root, staged && !state.switching, state.progress * state.switchFraction)
        ShadePresentation.setWallpaperEnabled(showWallpaper)

        val visual = state.progress * state.switchFraction
        val opacityProgress = if (staged) state.switchFraction else visual
        val opacity = opacityProgress * opacityProgress * (3f - 2f * opacityProgress)
        if (frame.alpha != opacity) frame.alpha = opacity
        if (frame.visibility != View.VISIBLE) frame.visibility = View.VISIBLE
        h.setEffectOn(showWallpaper)

        val fw = frame.width
        val fh = frame.height
        val landscape = fw > 0 && fh > 0 && fw > fh
        val wp = h.wallpaperView()
        if (wp != null) {
            val scale = if (landscape) 1.12f else 1f
            if (wp.scaleX != scale) wp.scaleX = scale
            if (wp.scaleY != scale) wp.scaleY = scale
            applyWallpaperDim(wp)
        }

        if (lastCurtainProgress != state.progress || lastCurtainWidth != fw || lastCurtainHeight != fh) {
            lastCurtainProgress = state.progress
            lastCurtainWidth = fw
            lastCurtainHeight = fh
            h.applyCurtain(state.progress)
        }
        ShadeMaterialManager.setActive(showWallpaper || staged, root)

        wallpaperReveal?.let { reveal ->
            reveal.setRefractionEnabled(bottomRefraction)
            reveal.update(
                staged,
                showWallpaper,
                state.progress,
                state.switching,
                state.switchFraction,
                landscape,
                root,
                frame.translationY,
                h.cornerRadius(),
            )
        }

        if (!staged && wp != null) {
            val blur = if (!showWallpaper || ShadePresentation.isLowPowerMode() ||
                wp.visibility != View.VISIBLE || wp.alpha <= 0.004f
            ) {
                0
            } else {
                val density = frame.resources.displayMetrics.density
                val blurScale = ShadePresentation.blurIntensityScale()
                val rawBlur = if (landscape) (22f + 14f * (1f - state.progress)) else (28f * (1f - state.progress))
                ShadeBlurCache.quantize(rawBlur * density * blurScale)
            }
            if (lastWpBlur != blur) {
                wp.setRenderEffect(ShadeBlurCache.blur(blur))
                lastWpBlur = blur
            }
        } else if (staged) {
            lastWpBlur = -1
        }
        ShadePresentation.update(visual, state.progress, true, frame)
    }

    private fun applyWallpaperDim(wp: ImageView) {
        val dim = wallpaperDimPercent.coerceIn(0, 60)
        if (dim == lastAppliedDimPercent) return
        lastAppliedDimPercent = dim
        if (dim <= 0) {
            wp.clearColorFilter()
        } else {
            val alpha = (255f * dim / 100f).roundToInt().coerceIn(0, 200)
            wp.colorFilter = PorterDuffColorFilter(Color.argb(alpha, 0, 0, 0), PorterDuff.Mode.SRC_OVER)
        }
    }

    private fun hideLayer() {
        val h = host
        ShadeBackdropBlur.release()
        h?.setEffectOn(false)
        ShadePresentation.update(0f, 0f, false, null)
        ShadeMaterialManager.setActive(false, h?.root())
        h?.frame()?.let { frame ->
            if (frame.alpha != 0f) frame.alpha = 0f
            if (frame.visibility != View.INVISIBLE) frame.visibility = View.INVISIBLE
            if (frame.translationY != 0f) frame.translationY = 0f
            if (frame.clipBounds != null) frame.clipBounds = null
            frame.invalidateOutline()
        }
        wallpaperReveal?.reset()
        h?.wallpaperView()?.let { wp ->
            if (wp.translationY != 0f) wp.translationY = 0f
            if (wp.scaleX != 1f) wp.scaleX = 1f
            if (wp.scaleY != 1f) wp.scaleY = 1f
            wp.setRenderEffect(null)
        }
        lastWpBlur = -1
        lastCurtainProgress = Float.NaN
        ShadeHooks.finishDeferredHide()
    }

    private fun cancelSettle() {
        val old = settleAnimator
        settleAnimator = null
        old?.cancel()
    }

    private fun readPreferences(prefs: SharedPreferences) {
        val nextEnabled = prefs.getBoolean(KEY_IOS_NOTIFICATION_CENTER, false)
        val nextSource = normalizeIosNotificationWallpaper(prefs.getInt(KEY_IOS_NOTIFICATION_WALLPAPER, 0))
        val hideClear = prefs.getBoolean(KEY_IOS_NOTIFICATION_HIDE_CLEAR, false)
        ShadePresentation.setHideClearButton(hideClear)

        val headerConfig = ShadeNotificationHeaderView.Config(
            clearStyle = prefs.getInt(KEY_IOS_NOTIFICATION_CLEAR_STYLE, 0).coerceIn(0, 2),
            clearMaterial = prefs.getInt(KEY_IOS_NOTIFICATION_CLEAR_MATERIAL, 0).coerceIn(0, 2),
            clearRadius = prefs.getFloat(KEY_IOS_NOTIFICATION_CLEAR_RADIUS, 22f).coerceIn(0f, 60f),
            clearPureColor = prefs.getInt(KEY_IOS_NOTIFICATION_CLEAR_PURE_COLOR, 0x66FFFFFF),
            clearAdvancedColor = prefs.getInt(KEY_IOS_NOTIFICATION_CLEAR_ADVANCED_COLOR, Color.WHITE),
            clearAdvancedOpacity = prefs.getInt(KEY_IOS_NOTIFICATION_CLEAR_ADVANCED_OPACITY, 14).coerceIn(0, 100),
            clearAdvancedBlur = prefs.getInt(KEY_IOS_NOTIFICATION_CLEAR_ADVANCED_BLUR, 36).coerceIn(0, 120),
            clearAdvancedHighlight = prefs.getBoolean(KEY_IOS_NOTIFICATION_CLEAR_ADVANCED_HIGHLIGHT, false),
            clearSoftColor = prefs.getInt(KEY_IOS_NOTIFICATION_CLEAR_SOFT_COLOR, Color.WHITE),
            clearSoftOpacity = prefs.getInt(KEY_IOS_NOTIFICATION_CLEAR_SOFT_OPACITY, 10).coerceIn(0, 100),
            clearSoftBackdropBlur = prefs.getInt(KEY_IOS_NOTIFICATION_CLEAR_SOFT_BACKDROP_BLUR, 80).coerceIn(0, 120),
            clearSoftBlur = prefs.getInt(KEY_IOS_NOTIFICATION_CLEAR_SOFT_BLUR, 36).coerceIn(0, 120),
            clearSoftLuminance = prefs.getFloat(KEY_IOS_NOTIFICATION_CLEAR_SOFT_LUMINANCE, 0.14f).coerceIn(0f, 0.4f),
            clearSoftRefraction = prefs.getInt(KEY_IOS_NOTIFICATION_CLEAR_SOFT_REFRACTION, 0).coerceIn(-100, 100),
            contentMode = prefs.getInt(KEY_IOS_NOTIFICATION_HEADER_CONTENT_MODE, 0).coerceIn(0, 6),
            contentText = prefs.getString(KEY_IOS_NOTIFICATION_HEADER_CONTENT_TEXT, "") ?: "",
            contentIcon = prefs.getString(KEY_IOS_NOTIFICATION_HEADER_CONTENT_ICON, "") ?: "",
            builtinIcon = prefs.getString(KEY_IOS_NOTIFICATION_HEADER_BUILTIN_ICON, "") ?: "",
            iconScale = prefs.getInt(KEY_IOS_NOTIFICATION_HEADER_ICON_SCALE, 100).coerceIn(-60, 200),
            textScale = prefs.getInt(KEY_IOS_NOTIFICATION_HEADER_TEXT_SCALE, 100).coerceIn(-60, 200),
            iconTextSpacing = prefs.getInt(KEY_IOS_NOTIFICATION_HEADER_ICON_TEXT_SPACING, 8).coerceIn(0, 48),
        )
        ShadePresentation.setNotificationHeaderSettings(
            prefs.getBoolean(KEY_IOS_NOTIFICATION_HEADER, false),
            headerConfig,
        )
        ShadePresentation.setNotificationShortcuts(
            prefs.getBoolean(KEY_IOS_NOTIFICATION_SHORTCUTS, false),
            readIosNotificationShortcutsBottomOffset(prefs),
        )
        ShadePresentation.setNotificationBottomOffset(readIosNotificationBottomOffset(prefs))
        ShadePresentation.setNotificationHeaderGap(prefs.getInt(KEY_IOS_NOTIFICATION_HEADER_GAP, 0))

        val motion = readImmersiveNotificationMotionSettings(prefs)
        val dimChanged = wallpaperDimPercent != motion.wallpaperDim
        val powerChanged = ShadePresentation.isLowPowerMode() != motion.lowPowerMode
        wallpaperDimPercent = motion.wallpaperDim
        ShadePresentation.setMotionSettings(motion.blurIntensity, motion.settleSpeed, motion.lowPowerMode)
        if (powerChanged) lastWpBlur = -1

        val extensions = readImmersiveNotificationExtensions(prefs)
        ShadePresentation.setCapsuleEnabled(extensions.showCapsule)

        val staged = readIosNotificationStagedExpansion(prefs)
        val expansionChanged = stagedExpansion != staged
        stagedExpansion = staged
        val refraction = readIosNotificationBottomRefraction(prefs)
        val refractionChanged = bottomRefraction != refraction
        bottomRefraction = refraction

        val h = host
        if (nextEnabled == enabled && nextSource == wallpaperSource) {
            if (expansionChanged) {
                wallpaperReveal?.reset()
                if (h?.root() != null && enabled) applyProgress()
            } else if ((refractionChanged || dimChanged || powerChanged) && h?.root() != null && enabled) {
                applyProgress()
            }
            return
        }

        h?.resetHostLayer()
        enabled = nextEnabled
        if (!nextEnabled) ShadePresentation.onFeatureDisabled()
        wallpaperSource = nextSource
        ShadePresentation.setWallpaperEnabled(nextSource != 2)
        h?.invalidateWallpaper()
        if (nextEnabled) {
            if (nextSource != 2) h?.requestWallpaper()
            h?.frame()?.let { frame ->
                h.ensurePlacement()
                frame.visibility = View.INVISIBLE
            }
        }
        if (h?.root() != null) h.replayCurrentExpansion()
    }
}
