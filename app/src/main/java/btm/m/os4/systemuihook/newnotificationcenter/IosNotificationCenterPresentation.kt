// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 btm_m
package btm.m.os4.systemuihook.newnotificationcenter

/** Forward the original Java wallpaper callback to the current presentation owner. */
internal object IosNotificationCenterPresentation {
    @JvmStatic
    fun setWallpaperReveal(alpha: Float, blur: Int) = ShadePresentation.setWallpaperReveal(alpha, blur)
}
