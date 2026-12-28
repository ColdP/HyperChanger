// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 Lewewe (HyperMusicCover-Enhanced, https://github.com/Lewewe/HyperMusicCover-Enhanced)
package com.os4.musiccover

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.drawable.Icon
import android.os.Handler
import android.os.Looper
import java.util.WeakHashMap

/**
 * A round cover in the music island at the camera. SystemUI hands the island the player's own
 * artwork (MediaData.artwork, as "miui_media_album_icon") while it builds the island; for that one
 * call the artwork is swapped for a circle cut from it, so the island's rounded clip shows a circle.
 */
object IslandRoundCover {
    private const val CONTROLLER = "com.android.systemui.statusbar.notification.mediaisland.MiuiIslandMediaControllerImpl"
    private val main = Handler(Looper.getMainLooper())
    private val circles = WeakHashMap<Icon, Icon>()
    private val controllers = WeakHashMap<Any, Boolean>()
    @Volatile private var enabled = false
    private var installed = false

    @JvmStatic fun install(loader: ClassLoader) {
        if (installed) return
        val clazz = runCatching { Xp.findClass(CONTROLLER, loader) }.getOrNull() ?: return
        runCatching {
            Xp.hookAll(clazz, "addDynamicIslandView") { chain ->
                val owner = chain.thisObject
                owner?.let { synchronized(controllers) { controllers[it] = true } }
                val media = chain.args.getOrNull(2)
                val art = media?.let { runCatching { Xp.getObjectField(it, "artwork") as? Icon }.getOrNull() }
                val context = owner?.let { runCatching { Xp.getObjectField(it, "context") as? Context }.getOrNull() }
                val round = if (enabled && art != null && context != null) circle(context, art) else null
                if (round == null) return@hookAll chain.proceed()
                Xp.setObjectField(media, "artwork", round)
                try { chain.proceed() } finally { Xp.setObjectField(media, "artwork", art) }
            }
            installed = true
            Xp.log("Island round cover hook installed")
        }.onFailure { Xp.w("Island round cover hook failed: $it") }
    }

    @JvmStatic fun configure(value: Boolean) {
        if (value == enabled) return
        enabled = value
        // Rebuild the island now, as a track change would, so the switch shows without waiting.
        main.post {
            synchronized(controllers) { controllers.keys.strongCopy() }.forEach { owner ->
                val media = runCatching { Xp.getObjectField(owner, "topMediaData") }.getOrNull() ?: return@forEach
                runCatching {
                    Xp.callMethod(owner, "addDynamicIslandView", Xp.getObjectField(owner, "miuiPlayerHolder"),
                        Xp.getObjectField(owner, "miuiDummyPlayerHolder"), media)
                }.onFailure { Xp.w("Island round cover refresh failed: $it") }
            }
        }
    }

    /** The centre square of [art] cut to a circle; cached per artwork, so updates cost nothing. */
    private fun circle(context: Context, art: Icon): Icon? = synchronized(circles) {
        circles[art] ?: runCatching {
            val drawable = art.loadDrawable(context) ?: return@runCatching null
            val w = drawable.intrinsicWidth.takeIf { it > 0 } ?: 256
            val h = drawable.intrinsicHeight.takeIf { it > 0 } ?: 256
            val source = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            drawable.setBounds(0, 0, w, h)
            drawable.draw(Canvas(source))
            val side = minOf(w, h)
            val out = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
            val shader = BitmapShader(source, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
            shader.setLocalMatrix(Matrix().apply { setTranslate(-(w - side) / 2f, -(h - side) / 2f) })
            Canvas(out).drawCircle(side / 2f, side / 2f, side / 2f,
                Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply { this.shader = shader })
            source.recycle()
            Icon.createWithBitmap(out)
        }.getOrNull()?.also { circles[art] = it }
    }
}
