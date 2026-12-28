// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 Lewewe (HyperMusicCover-Enhanced, https://github.com/Lewewe/HyperMusicCover-Enhanced)
// Developed with the assistance of Anthropic Claude.
package com.os4.musiccover

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout

/** Xiaomi's immersive lyric material: what is behind the window, blurred and lifted, cut by the glyphs. */
internal class LyricGlass private constructor(context: Context) : FrameLayout(context) {
    init {
        isClickable = false
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        clipChildren = false
        runCatching {
            Class.forName("miuix.core.util.MiuiBlurUtils", false, context.classLoader)
                .getMethod("setMiBlurWinType", View::class.java).invoke(null, this)
            call("setMiBackgroundBlurMode", 1)
            call("setMiBackgroundBlurRadius", 110)
            View::class.java.getMethod("setPassWindowBlurEnabled", Boolean::class.javaPrimitiveType)
                .invoke(this, true)
        }.onFailure { Xp.w("MCLyrics: lyric glass unavailable: $it") }
    }

    override fun onViewRemoved(child: View) {
        super.onViewRemoved(child)
        wear(child, false)
        if (childCount == 0) (parent as? ViewGroup)?.removeView(this)
    }

    companion object {
        @JvmStatic
        fun over(layer: ViewGroup): ViewGroup {
            for (i in 0 until layer.childCount) (layer.getChildAt(i) as? LyricGlass)?.let { return it }
            return LyricGlass(layer.context).also { layer.addView(it, ViewGroup.LayoutParams(-1, -1)) }
        }


        /** Off, or on a build without the calls, the glyphs draw in their own white. */
        @JvmStatic
        fun wear(view: View, on: Boolean) {
            runCatching {
                View::class.java.getMethod("clearMiBackgroundBlendColor").invoke(view)
                if (on) {
                    // Dodge burns out over our backdrop (~40); bring it to Xiaomi's (~11) first, as HyperRear does.
                    view.call("addMiBackgroundBlendColor", 0xb9000000.toInt(), 3)
                    // lyric_layer in the rear screen's music template: colorModes 18 (dodge), 3 (over).
                    view.call("addMiBackgroundBlendColor", 0xcce3e3e3.toInt(), 18)
                    view.call("addMiBackgroundBlendColor", 0x80ffffff.toInt(), 3)
                }
                view.call("setMiViewBlurMode", if (on) 3 else 0)
            }.onFailure { Xp.w("MCLyrics: lyric material: $it") }
        }

        private fun View.call(name: String, vararg values: Int) {
            View::class.java.getMethod(name, *Array(values.size) { Int::class.javaPrimitiveType })
                .invoke(this, *values.toTypedArray())
        }
    }
}