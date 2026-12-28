package com.os4.musiccover

import android.view.View
import java.util.Collections
import java.util.WeakHashMap

/**
 * A longer capsule. HyperOS sizes it as its two sides, the camera and a minimum, capped clear of
 * the clock and the battery; the extra goes into the sides and the minimum, so that cap still
 * holds. Not shorter: the music capsule is already at HyperOS's minimum, 14px over its content.
 * Phones only: a tablet sizes its capsule by other rules.
 */
object IslandLength {
    private const val CONTENT = "miui.systemui.dynamicisland.window.content.DynamicIslandContentView"
    private const val HELPER = "miui.systemui.dynamicisland.window.content.helpers.DynamicIslandContentViewPhoneHelper"

    @Volatile private var extraDp = 0
    private val islands: MutableMap<View, Boolean> = Collections.synchronizedMap(WeakHashMap())

    @JvmStatic fun extraDp(): Int = extraDp

    @JvmStatic fun configure(dp: Int) {
        val next = IslandGesturePolicy.extraLength(dp)
        if (extraDp == next) return
        extraDp = next
        Main.main().post {
            synchronized(islands) { islands.strongCopy() }.forEach { (view, _) ->
                if (view.isAttachedToWindow) runCatching { Xp.callMethod(view, "updateBigIslandViewWidth") }
                    .onFailure { Xp.w("Capsule length not applied: $it") }
            }
        }
    }

    private fun extraPx(): Int = (extraDp * android.content.res.Resources.getSystem().displayMetrics.density).toInt()

    fun install(loader: ClassLoader) {
        runCatching {
            val helper = Xp.findClass(HELPER, loader)
            Xp.hookAll(Xp.findClass(CONTENT, loader), "calculateBigIslandWidth") { chain ->
                (chain.thisObject as? View)?.let { islands[it] = true }
                chain.proceed()
            }
            Xp.hookAll(helper, "calculateBigIslandWidth") { chain ->
                val half = extraPx() / 2
                val params = chain.args.getOrNull(0)
                if (half > 0 && params != null) for (side in arrayOf("bigIslandAreaLeftWidth", "bigIslandAreaRightWidth"))
                    Xp.setObjectField(params, side, Xp.getObjectField(params, side) as Int + half)
                chain.proceed()
            }
            Xp.hookAll(helper, "getBigIslandMinWidth") { chain -> chain.proceed() as Int + extraPx() / 2 * 2 }
            // The minimum is a short getter ART inlines into the sizing.
            for (m in helper.declaredMethods) if (m.name == "calculateBigIslandWidth") Xp.api().deoptimize(m)
        }.onFailure { Xp.w("Capsule length unavailable: $it") }
    }
}