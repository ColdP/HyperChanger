// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 btm_m
package btm.m.os4.systemuihook.newnotificationcenter

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.View
import android.view.ViewGroup

/** A translating, parent-sized sheet using the shade lens without its native blur provider. */
internal class LiquidGlassEdgeView(context: Context) : View(context) {
    private var lens: IosShadeLiquidLens? = null
    private var radius = 0f
    private val border = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x66FFFFFF
        style = Paint.Style.STROKE
        strokeWidth = resources.displayMetrics.density
    }

    fun updateEdge(cornerRadius: Float) {
        if (lens == null) lens = IosShadeLiquidLens(this) {}
        radius = cornerRadius
        // A translation alone reuses the display list, but the sampled strip moves on screen.
        invalidate()
    }

    fun clearEdge() {
        val current = lens ?: return
        lens = null
        current.reset()
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val current = lens ?: return
        val container = parent as? ViewGroup ?: return
        // Parent coordinates stay fixed as the sheet and keyguard move together.
        current.update(container, y - container.scrollY, radius, true)
        current.draw(canvas)
        val inset = border.strokeWidth * .5f
        val r = (radius - inset).coerceAtLeast(0f)
        canvas.drawRoundRect(inset, inset, width - inset, height - inset, r, r, border)
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (!isVisible) clearEdge()
    }

    override fun onDetachedFromWindow() {
        clearEdge()
        super.onDetachedFromWindow()
    }
}
