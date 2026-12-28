// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 Lewewe (HyperMusicCover-Enhanced, https://github.com/Lewewe/HyperMusicCover-Enhanced)
package com.os4.musiccover

import android.content.Context
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings

/**
 * The MIX Flip's outer screen with a backlight of its own while it is the rear screen.
 *
 * Opened in OPENED_PRESENTATION the outer panel is the inner one's brightness follower: every
 * change of the inner screen's brightness is handed to it through
 * DisplayPowerController.setBrightnessToFollow. In system_server (only with the system scope the
 * user granted), that hand-over takes the value RearScreen puts in [KEY] instead, while there is
 * one. Without a value it follows as before.
 *
 * Every failure stays here: a throw out of a hook in system_server is a reboot.
 */
internal object RearBacklight {
    /** Settings.System: the rear backlight wanted, 0..1, or below 0 to follow the inner screen. */
    const val KEY = "hmce_rear_brightness"
    /** Settings.Global: the boot count of the boot this hook is running in, as RearScreen checks. */
    const val HOOKED_KEY = "hmce_rear_hook"
    /** The outer panel's logical display while it is the rear screen (state 5). */
    private const val REAR_DISPLAY = 1
    /** BrightnessMappingStrategy.INVALID_NITS: the brightness is taken as it is, not as nits. */
    private const val INVALID_NITS = -1f
    private const val TAG = "[RearBacklight] "

    @Volatile private var follower: Any? = null
    @Volatile private var last = floatArrayOf(Float.NaN, INVALID_NITS, 0f)
    @Volatile private var context: Context? = null
    @Volatile private var marked = false
    /** Settings.System: 1 while RearScreen wants the outer screen on with the inner one asleep. */
    const val ON_KEY = "hmce_rear_on"
    /** DisplayPowerRequest.POLICY_BRIGHT, and WindowManagerPolicy.ACTION_PASS_TO_USER. */
    private const val POLICY_BRIGHT = 3
    private const val ACTION_PASS_TO_USER = 1
    @Volatile private var powered: Any? = null
    @Volatile private var lastRequest: Any? = null
    @Volatile private var lastWait = false

    fun install(loader: ClassLoader) {
        try {
            val dpc = Xp.findClass("com.android.server.display.DisplayPowerController", loader)
            val m = Xp.findMethodExact(dpc, "setBrightnessToFollow", Float::class.javaPrimitiveType,
                Float::class.javaPrimitiveType, Float::class.javaPrimitiveType, Boolean::class.javaPrimitiveType)
            Xp.hook(m) { chain ->
                val args = chain.args.toTypedArray()
                try {
                    if (displayId(chain.thisObject) == REAR_DISPLAY) {
                        follower = chain.thisObject
                        last = floatArrayOf(args[0] as Float, args[1] as Float, args[2] as Float)
                        ready()
                        val want = wanted()
                        if (want >= 0f) { args[0] = want; args[1] = INVALID_NITS }
                    }
                } catch (t: Throwable) {
                    Xp.w(TAG + "follow: $t")
                }
                chain.proceed(args)
            }
            Xp.log(TAG + "installed")
        } catch (t: Throwable) {
            Xp.w(TAG + "not installed: $t")
        }
        installStayOn(loader)
    }

    /**
     * The rear screen on by itself: while RearScreen sets [ON_KEY] (lit or at its AOD light), the
     * outer display keeps a bright power policy with the inner one asleep, and its touches reach it.
     */
    private fun installStayOn(loader: ClassLoader) {
        try {
            val dpc = Xp.findClass("com.android.server.display.DisplayPowerController", loader)
            val req = Xp.findClass("android.hardware.display.DisplayManagerInternal\$DisplayPowerRequest", loader)
            Xp.hook(Xp.findMethodExact(dpc, "requestPowerState", req, Boolean::class.javaPrimitiveType)) { chain ->
                val args = chain.args.toTypedArray()
                try {
                    if (displayId(chain.thisObject) == REAR_DISPLAY) {
                        powered = chain.thisObject
                        lastRequest = args[0]
                        lastWait = args[1] as Boolean
                        if (stayOn() && (Xp.getObjectField(args[0], "policy") as Int) < POLICY_BRIGHT) {
                            // A copy: the power group reuses its request object.
                            args[0] = req.getConstructor(req).newInstance(args[0]).also {
                                Xp.setObjectField(it, "policy", POLICY_BRIGHT)
                            }
                        }
                    }
                } catch (t: Throwable) {
                    Xp.w(TAG + "power: $t")
                }
                chain.proceed(args)
            }
            val ims = Xp.findClass("com.android.server.input.InputManagerService", loader)
            Xp.hook(Xp.findMethodExact(ims, "interceptMotionBeforeQueueingNonInteractive",
                Int::class.javaPrimitiveType, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType,
                Long::class.javaPrimitiveType, Int::class.javaPrimitiveType)) { chain ->
                val pass = try { chain.args[0] as Int == REAR_DISPLAY && stayOn() } catch (t: Throwable) { false }
                if (pass) ACTION_PASS_TO_USER else chain.proceed()
            }
            Xp.log(TAG + "stay-on installed")
        } catch (t: Throwable) {
            Xp.w(TAG + "stay-on not installed: $t")
        }
    }

    // Read off the hooks' paths: requestPowerState holds the power manager's lock, and the touch check runs per event.
    @Volatile private var on = false
    private fun stayOn() = on

    /** The last power request again, through the hook, so [ON_KEY] takes effect now. */
    private fun repower() {
        val p = powered ?: return
        val r = lastRequest ?: return
        try {
            Xp.callMethod(p, "requestPowerState", r, lastWait)
        } catch (t: Throwable) {
            Xp.w(TAG + "repower: $t")
        }
    }

    private fun displayId(dpc: Any?): Int =
        runCatching { (Xp.getObjectField(dpc, "mDisplayId") as Int) }.getOrDefault(-1)

    private fun wanted(): Float {
        val c = context ?: return -1f
        val v = Settings.System.getFloat(c.contentResolver, KEY, -1f)
        return if (v.isNaN() || v < 0f) -1f else v.coerceAtMost(1f)
    }

    /**
     * The first hand-over to the rear display: the system context is up by then. Marks this boot
     * as hooked and listens for RearScreen's value, which is handed over again at once.
     */
    private fun ready() {
        if (marked) return
        marked = true
        Thread {
            try {
                val at = Class.forName("android.app.ActivityThread")
                val c = at.getMethod("getSystemContext").invoke(at.getMethod("currentActivityThread").invoke(null)) as Context
                context = c
                val boot = Settings.Global.getInt(c.contentResolver, Settings.Global.BOOT_COUNT, 0)
                Settings.Global.putInt(c.contentResolver, HOOKED_KEY, boot)
                c.contentResolver.registerContentObserver(Settings.System.getUriFor(KEY), false,
                    object : ContentObserver(Handler(Looper.getMainLooper())) {
                        override fun onChange(self: Boolean) = refollow()
                    })
                c.contentResolver.registerContentObserver(Settings.System.getUriFor(ON_KEY), false,
                    object : ContentObserver(Handler(Looper.getMainLooper())) {
                        override fun onChange(self: Boolean) { on = Settings.System.getInt(c.contentResolver, ON_KEY, 0) == 1; repower() }
                    })
                on = Settings.System.getInt(c.contentResolver, ON_KEY, 0) == 1
                refollow()
                repower()
            } catch (t: Throwable) {
                Xp.w(TAG + "ready: $t")
            }
        }.start()
    }

    /** The last hand-over again, through the hook, so a new value (or none) takes effect now. */
    private fun refollow() {
        val f = follower ?: return
        val l = last
        if (l[0].isNaN()) return
        try {
            Xp.callMethod(f, "setBrightnessToFollow", l[0], l[1], l[2], false)
        } catch (t: Throwable) {
            Xp.w(TAG + "refollow: $t")
        }
    }
}
