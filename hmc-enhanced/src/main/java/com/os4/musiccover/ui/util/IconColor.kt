// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 Lewewe (HyperMusicCover-Enhanced, https://github.com/Lewewe/HyperMusicCover-Enhanced)
package com.os4.musiccover.ui.util

import androidx.compose.ui.graphics.Color

/** The icon's average opaque colour, with enough saturation for a card's glow. */
internal fun iconColor(icon: android.graphics.drawable.Drawable): Color = runCatching {
    val bitmap = android.graphics.Bitmap.createBitmap(16, 16, android.graphics.Bitmap.Config.ARGB_8888)
    icon.setBounds(0, 0, 16, 16)
    icon.draw(android.graphics.Canvas(bitmap))
    var r = 0L; var g = 0L; var b = 0L; var n = 0L
    for (x in 0 until 16) for (y in 0 until 16) {
        val p = bitmap.getPixel(x, y)
        if (android.graphics.Color.alpha(p) < 200) continue
        r += android.graphics.Color.red(p); g += android.graphics.Color.green(p); b += android.graphics.Color.blue(p); n++
    }
    bitmap.recycle()
    if (n == 0L) return@runCatching Color.Transparent
    val hsv = FloatArray(3)
    android.graphics.Color.RGBToHSV((r / n).toInt(), (g / n).toInt(), (b / n).toInt(), hsv)
    hsv[1] = (hsv[1] * 1.3f).coerceAtMost(1f)
    hsv[2] = hsv[2].coerceAtLeast(.8f)
    Color(android.graphics.Color.HSVToColor(hsv))
}.getOrDefault(Color.Transparent)
