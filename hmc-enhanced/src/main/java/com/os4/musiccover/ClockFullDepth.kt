package com.os4.musiccover

import android.view.View
import java.lang.ref.WeakReference
import java.lang.reflect.Method

/**
 * Whole clock behind the depth subject. HyperOS stacks the lock screen layers by elevation
 * with the subject's layer at 0.1, and for some clocks (all_in_one in its middle region,
 * magazine_a) it lifts the main clock to 0.2, so the hour sits in front of the subject while
 * the minute stays behind. This drops whatever clock layer is above the subject back to 0
 * after HyperOS sets them. It runs when the lock screen layout changes, not per frame.
 */
object ClockFullDepth {
    private const val PANEL = "com.android.keyguard.panel.KeyguardPanelViewController"
    private const val LEVEL = "access\$updateKeyguardLayersLevel"

    @Volatile private var enabled = false
    private var panel: WeakReference<Any>? = null
    private var level: Method? = null

    @JvmStatic fun wanted(): Boolean = enabled

    @JvmStatic fun configure(on: Boolean) {
        if (enabled == on) return
        enabled = on
        // Have HyperOS lay the layers out again; the hook below then applies the switch.
        Main.main().post {
            val p = panel?.get() ?: return@post
            runCatching { level?.invoke(null, p) }.onFailure { Xp.log("Clock full depth reapply failed: $it") }
        }
    }

    @JvmStatic fun install(loader: ClassLoader) {
        runCatching {
            val cls = Xp.findClass(PANEL, loader)
            level = cls.getDeclaredMethod(LEVEL, cls).apply { isAccessible = true }
            Xp.hookAll(cls, LEVEL) { chain ->
                val result = chain.proceed()
                val p = chain.args.getOrNull(0)
                if (p != null) {
                    panel = WeakReference(p)
                    if (enabled) runCatching { lower(p) }.onFailure { Xp.log("Clock full depth failed: $it") }
                }
                result
            }
            Xp.log("Clock full depth installed")
        }.onFailure { Xp.log("Clock full depth unavailable: $it") }
    }

    private fun lower(p: Any) {
        val subject = (field(p, "keyguardForegroundLayer") as? View)?.elevation ?: return
        val injector = field(p, "keyguardClockInjector")
        val clocks = listOfNotNull(
            injector?.let { field(it, "keyguardClockView") as? View },
            injector?.let { runCatching { it.javaClass.getMethod("getSecondaryClockLayerView").invoke(it) as? View }.getOrNull() },
            field(p, "keyguardSignatureLayer") as? View,
        )
        for (v in clocks) if (v.elevation > subject) v.elevation = 0f
    }

    private fun field(o: Any, name: String): Any? {
        var c: Class<*>? = o.javaClass
        while (c != null) {
            runCatching { return c.getDeclaredField(name).apply { isAccessible = true }.get(o) }
            c = c.superclass
        }
        return null
    }
}
