// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 Lewewe (HyperMusicCover-Enhanced, https://github.com/Lewewe/HyperMusicCover-Enhanced)
package com.os4.musiccover.ui.screen.extensions

import android.content.Context
import android.os.Build
import android.os.Bundle
import com.os4.musiccover.R

/**
 * The settings pages extensions had before they sent their own `schema`, for one that is too old to
 * (HyperRear 0.1.0, HyperImmersive 0.2.1, HyperCanvas 0.1.7 and earlier). Same keys as their
 * `query`/`configure` back then; a key an even older build lacks is skipped by the renderer.
 * Frozen: a new setting belongs in the extension's own schema, not here.
 */
internal object LegacySchemas {
    fun hyperRear(c: Context): Bundle {
        val supported = Build.DEVICE in setOf("pandora", "popsicle")
        fun Bundle.lock() = apply { if (!supported) putBoolean("locked", true) }
        return schema(group(null,
            switch(c, "enabled", R.string.hyperrear_title,
                if (supported) R.string.hyperrear_summary else R.string.hyperrear_unsupported).lock()
                .apply { putBoolean("restartHost", true) },
            switch(c, "volumeRing", R.string.hyperrear_volume, R.string.hyperrear_volume_summary, "enabled").lock(),
            switch(c, "progressRing", R.string.hyperrear_progress_ring, R.string.hyperrear_progress_ring_summary,
                "enabled").lock(),
            time(c, "restSeconds", R.string.hyperrear_rest, R.string.hyperrear_rest_summary, 3600,
                R.string.hyperrear_rest_never_warning).lock()))
    }

    fun hyperImmersive(c: Context) = schema(
        group(null,
            switch(c, "enabled", R.string.hyperimmersive_title, R.string.hyperimmersive_summary),
            item(c, "action", null, R.string.hyperimmersive_preview, R.string.hyperimmersive_preview_summary)
                .apply { putString("method", "preview") }),
        group(c.getString(R.string.extension_group_appearance),
            switch(c, "blurBackdrop", R.string.hyperimmersive_blur, R.string.hyperimmersive_blur_summary, "enabled")),
        group(c.getString(R.string.extension_group_lyrics),
            switch(c, "lyricsBeside", R.string.hyperimmersive_lyrics_beside,
                R.string.hyperimmersive_lyrics_beside_summary, "enabled"),
            item(c, "choice", "lyricsStyle", R.string.hyperimmersive_lyrics_style, null, "enabled", "lyricsBeside")
                .apply {
                    putStringArrayList("choices", arrayListOf(c.getString(R.string.hyperimmersive_lyrics_style_thumb),
                        c.getString(R.string.hyperimmersive_lyrics_style_column)))
                }),
        group(c.getString(R.string.extension_group_timing),
            time(c, "idleSeconds", R.string.hyperimmersive_idle, R.string.hyperimmersive_idle_summary, 3600,
                R.string.hyperimmersive_never_warning, "enabled"),
            time(c, "offSeconds", R.string.hyperimmersive_off, R.string.hyperimmersive_off_summary, 86_400,
                R.string.hyperimmersive_never_warning, "enabled")))

    fun hyperCanvas(c: Context): Bundle {
        fun slider(key: String, title: Int, max: Int, detent: Int, unit: String) =
            item(c, "slider", key, title, null, "enabled").apply {
                putInt("min", 0)
                putInt("max", max)
                putInt("detent", detent)
                putString("unit", unit)
            }
        return schema(
            group(null, switch(c, "enabled", R.string.hypercanvas_title, R.string.hypercanvas_summary)),
            group(c.getString(R.string.extension_group_display),
                item(c, "choice", "renderer", R.string.hypercanvas_renderer, R.string.hypercanvas_renderer_summary,
                    "enabled").apply {
                    putStringArrayList("choices", arrayListOf(c.getString(R.string.hypercanvas_renderer_texture),
                        c.getString(R.string.hypercanvas_renderer_gles)))
                },
                switch(c, "showInPill", R.string.hypercanvas_show_in_pill, R.string.hypercanvas_show_in_pill_summary,
                    "enabled"),
                switch(c, "clockGlass", R.string.hypercanvas_clock_glass, R.string.hypercanvas_clock_glass_summary,
                    "enabled", "renderer=0")),
            group(c.getString(R.string.extension_group_effects),
                slider("dim", R.string.hypercanvas_dim, 80, 35, "%"),
                slider("blur", R.string.hypercanvas_cover_blur, 40, 18, ""),
                slider("coverDim", R.string.hypercanvas_cover_dim, 80, 45, "%"),
                text("count", c.getString(R.string.hypercanvas_cache), "enabled")),
            group(null, text(null, c.getString(R.string.hypercanvas_note))))
    }

    private fun schema(vararg groups: Bundle) = Bundle().apply { putParcelableArrayList("groups", arrayListOf(*groups)) }

    private fun group(title: String?, vararg items: Bundle) = Bundle().apply {
        title?.let { putString("title", it) }
        putParcelableArrayList("items", arrayListOf(*items))
    }

    private fun item(c: Context, type: String, key: String?, title: Int, summary: Int?, vararg requires: String) =
        Bundle().apply {
            putString("type", type)
            key?.let { putString("key", it) }
            putString("title", c.getString(title))
            summary?.let { putString("summary", c.getString(it)) }
            if (requires.isNotEmpty()) putStringArray("requires", arrayOf(*requires))
        }

    private fun switch(c: Context, key: String, title: Int, summary: Int, vararg requires: String) =
        item(c, "switch", key, title, summary, *requires)

    private fun time(c: Context, key: String, title: Int, summary: Int, max: Int, warning: Int, vararg requires: String) =
        item(c, "time", key, title, summary, *if (requires.isEmpty()) arrayOf("enabled") else requires).apply {
            putInt("min", 10)
            putInt("max", max)
            putString("warning", c.getString(warning))
        }

    private fun text(key: String?, text: String, vararg requires: String) = Bundle().apply {
        putString("type", "text")
        key?.let { putString("key", it) }
        putString("text", text)
        if (requires.isNotEmpty()) putStringArray("requires", arrayOf(*requires))
    }
}
