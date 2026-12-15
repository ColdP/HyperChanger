// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 btm_m
package btm.m.os4.systemuihook.newnotificationcenter

/** Gesture state independent of the header's delayed Folme animation and render caches. */
class ShadeGestureState {
    private var dragging = false
    private var nativeHeight = 0f
    private var nativeThreshold = 0f
    private var dragDistance = 0f

    @JvmField var progress = 0f
    @JvmField var controlCenter = false
    @JvmField var switching = false
    @JvmField var switchFraction = 1f

    fun gestureTarget(height: Float, threshold: Float, panelHeight: Float, tracking: Boolean): Float {
        if (threshold.isFinite() && threshold > 0f) nativeThreshold = threshold
        val next = if (height.isFinite()) height else nativeHeight
        if (tracking) {
            if (!dragging) {
                // The OEM uses a 200px threshold even on a full-screen panel. Use the
                // measured sheet height instead: one physical pixel of drag moves its edge
                // by one pixel. Freeze the distance for the duration of this gesture.
                dragDistance = if (panelHeight.isFinite() && panelHeight > 0f) panelHeight else threshold
            }
            dragging = true
            val target = progress + if (dragDistance > 0f) (next - nativeHeight) / dragDistance else 0f
            nativeHeight = next
            // Consume overscroll on every frame so reversing the finger responds immediately.
            return fraction(target, 1f)
        }
        dragging = false
        nativeHeight = next
        return fraction(next, threshold)
    }

    fun switchProgress(value: Float, inSwitch: Boolean): Boolean {
        val next = fraction(value, 1f)
        if (!inSwitch && !switching && next == switchFraction) return false
        switching = inSwitch
        switchFraction = next
        controlCenter(!inSwitch && next <= 0f)
        if (!inSwitch && next >= 1f) nativeHeight = nativeThreshold
        if (inSwitch) {
            dragging = false
            move(1f)
        }
        return true
    }

    fun move(value: Float) {
        progress = if (controlCenter) 0f else fraction(value, 1f)
    }

    fun controlCenter(visible: Boolean) {
        controlCenter = visible
        if (visible) {
            progress = 0f
            dragging = false
            nativeHeight = 0f
        }
    }

    fun notification() {
        controlCenter = false
        nativeHeight = nativeThreshold
    }

    fun clear() {
        progress = 0f
        controlCenter = false
        switching = false
        switchFraction = 1f
        dragging = false
        nativeHeight = 0f
        nativeThreshold = 0f
        dragDistance = 0f
    }

    companion object {
        @JvmStatic
        fun fraction(height: Float, threshold: Float): Float {
            if (!height.isFinite() || !threshold.isFinite() || threshold <= 0f) return 0f
            return (height / threshold).coerceIn(0f, 1f)
        }
    }
}

/** Wallpaper reveal state independent of sheet distance once the sheet is fully open. */
class ShadeRevealState {
    private var visible = false
    private var staged = false

    @JvmField var alpha = 0f
    @JvmField var targetAlpha = 0f

    fun update(enabled: Boolean, progress: Float, fullyOpen: Boolean, horizontalSwitch: Boolean): Boolean {
        if (!enabled) {
            staged = false
            visible = progress > 0f
            alpha = 1f
            targetAlpha = 1f
            return false
        }
        if (!staged || !visible || progress <= 0f) alpha = 0f
        staged = true
        visible = progress > 0f
        if (visible && horizontalSwitch) {
            alpha = 1f
            targetAlpha = 1f
            return false
        }
        targetAlpha = if (visible && fullyOpen && progress >= 1f) 1f else 0f
        return visible && alpha != targetAlpha
    }

    fun advance(value: Float) {
        if (staged && visible && value.isFinite()) {
            alpha = value.coerceIn(0f, 1f)
        }
    }

    fun reset() {
        visible = false
        staged = false
        alpha = 0f
        targetAlpha = 0f
    }
}
