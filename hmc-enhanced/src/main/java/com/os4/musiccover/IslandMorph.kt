// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 Lewewe (HyperMusicCover-Enhanced, https://github.com/Lewewe/HyperMusicCover-Enhanced)
package com.os4.musiccover

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import java.lang.reflect.Field
import java.util.WeakHashMap

/**
 * iOS 27's island shapes over HyperOS's own transitions. HyperOS still runs every state change; each
 * frame it draws passes through IslandPropertyUpdater.update(), where the shape is replaced by the
 * iPhone's: a card closes past its pill and opens out again, and two islands run together like drops.
 */
internal object IslandMorph {
    private const val UPDATER = "miui.systemui.dynamicisland.anim.ui.animator.IslandPropertyUpdater"
    private const val DELEGATE = "miui.systemui.dynamicisland.anim.DynamicIslandAnimationDelegate"
    private val CALLERS = listOf(DELEGATE,
        "miui.systemui.dynamicisland.anim.ui.animator.IslandTransitionExecutor",
        "miui.systemui.dynamicisland.anim.ui.animator.IslandTransitionExecutor\$createListener\$1",
        "miui.systemui.dynamicisland.anim.DynamicIslandAnimListener")
    private val MOVES = Regex("(bigIsland|smallIsland|expanded|hidden|tempHidden)\\w*To\\w+Anim(ation)?")

    private enum class Kind { CLOSE, OPEN, PULLED, RELEASED, LANDING }

    /** [pill] is HyperOS's own compact shape of [view]; unused for the other island of a pair. */
    private class Morph(val view: View, val delegate: Any, val kind: Kind, val from: RectF, val card: RectF,
        val pill: Frame?, val small: Boolean, val blob: RectF, val run: Run)

    /** One transition: everything moving in it shares a clock. */
    private class Run(val start: Long, val end: Long) {
        var animator: ValueAnimator? = null
        val morphs = ArrayList<Morph>()
    }

    /** How much an island swells as an app lands in it, as the camera does alone, before it springs back. */
// iOS 27, measured: 5% narrower and 45% taller at the peak.
private const val LAND_SWELL_X = -0.05f
private const val LAND_SWELL_Y = 0.45f
private val morphs = WeakHashMap<View, Morph>()
    private val drawn = WeakHashMap<View, RectF>()
    private val fields = HashMap<String, Field>()

    /** IslandAnimProperties, whose fields are final but made afresh for every frame. */
    private class Frame(val o: Any) {
        private fun f(name: String) = fields.getOrPut(name) {
            o.javaClass.getDeclaredField(name).apply { isAccessible = true }
        }
        operator fun get(name: String): Float = f(name).getFloat(o)
        operator fun set(name: String, value: Float) = f(name).setFloat(o, value)
        fun rect() = RectF(this["containerX"] + this["containerClipStart"], this["containerTransY"] + this["containerClipTop"],
            this["containerX"] + this["containerClipEnd"], this["containerTransY"] + this["containerClipBottom"])
    }

    fun install(loader: ClassLoader) {
        val updater = runCatching { Xp.findClass(UPDATER, loader) }.getOrNull() ?: return
        val delegate = runCatching { Xp.findClass(DELEGATE, loader) }.getOrNull() ?: return
        runCatching {
            Xp.hookAll(updater, "update") { chain ->
                val view = IslandIphoneGestures.field(chain.thisObject ?: return@hookAll chain.proceed(), "view") as? View
                val props = chain.args.firstOrNull()
                if (view != null && props != null) runCatching {
                    val frame = Frame(props)
                    morphs[view]?.let { shape(it, frame) }
                    drawn[view] = frame.rect()
                }.onFailure { Xp.w("Island morph failed: $it"); cancel(view) }
                chain.proceed()
            }
            for (name in delegate.declaredMethods.map { it.name }.distinct().filter(MOVES::matches))
                Xp.hookAll(delegate, name) { chain ->
                    val view = chain.args.firstOrNull() as? View ?: return@hookAll chain.proceed()
                    morphs[view]?.takeIf { it.kind == Kind.CLOSE || it.kind == Kind.OPEN }?.let { cancel(view) }
                    val result = chain.proceed()
                    val owner = chain.thisObject
                    if (owner != null && IslandIphoneGestures.iphoneMotion()) runCatching {
                        when (name) {
                            "expandedToBigIslandAnimation" -> close(view, owner, false)
                            "expandedToSmallIslandAnimation" -> close(view, owner, true)
                            "bigIslandToExpandedAnimation" -> open(view, owner, false)
                            "smallIslandToExpandedAnimation" -> open(view, owner, true)
                        }
                    }.onFailure { Xp.w("Island morph start failed: $it") }
                    result
                }
            // ART inlines the updater into whoever asks for a frame, whose frames then kept HyperOS's shape.
            for (name in CALLERS) runCatching { Xp.findClass(name, loader) }.getOrNull()?.let { c ->
                (listOf(c) + c.declaredClasses).flatMap { it.declaredMethods.toList() }
                    .filterNot { java.lang.reflect.Modifier.isAbstract(it.modifiers) }
                    .forEach { runCatching { Xp.api().deoptimize(it) } }
            }
        }.onFailure { Xp.w("Island morph unavailable: $it") }
    }

    /** The other compact island on screen. */
    fun mate(view: View): View? = (IslandIphoneGestures.call(IslandIphoneGestures.windowOf(view), "getContentViews") as? List<*>)
        ?.filterIsInstance<View>()?.firstOrNull {
            it !== view && it.visibility == View.VISIBLE && it.isAttachedToWindow && it.alpha > 0.5f &&
                IslandIphoneGestures.compact(it) && shown(it) != null
        }

    /** Where an island is on screen; one that has not moved since this was installed only has its outline. */
    private fun shown(view: View): RectF? = drawn[view]
        ?: rounded(view)?.apply { offset(view.translationX, view.translationY) }

    private fun native(delegate: Any, state: String): Frame? =
        IslandIphoneGestures.call(IslandIphoneGestures.field(delegate, "stateFactory"), "create${state}Properties")?.let(::Frame)

    private fun close(view: View, delegate: Any, small: Boolean) {
        val pill = native(delegate, if (small) "SmallIsland" else "BigIsland") ?: return
        val card = native(delegate, "Expanded")?.rect() ?: return
        val mate = mate(view)
        // The two run together at the camera; a card below it leaves the other one stretched up to meet it.
        if (mate != null && !IslandIphoneGestures.topEnabled()) return
        val run = Run(now(), IslandGesturePolicy.CLOSE_END_MS)
        val blob = RectF(card)
        run.morphs += Morph(view, delegate, Kind.CLOSE, RectF(drawn[view] ?: card), card, pill, small, blob, run)
        if (mate != null) follow(mate, Kind.RELEASED, blob, run)
        start(run)
    }

    /** Alone, HyperOS's own opening already matches the iPhone's within a frame or two. */
    private fun open(view: View, delegate: Any, small: Boolean) {
        val mate = mate(view)?.takeIf { IslandIphoneGestures.topEnabled() } ?: return
        val pill = native(delegate, if (small) "SmallIsland" else "BigIsland") ?: return
        val card = native(delegate, "Expanded")?.rect() ?: return
        val from = RectF(shown(view) ?: pill.rect())
        // HyperOS already measures the pill as if it stood alone; its content is still laid out as it was.
        pill["containerClipStart"] = from.left - pill["containerX"]
        pill["containerClipEnd"] = from.right - pill["containerX"]
        val wide = maxOf(from.width(), shown(mate)!!.width()) * IslandGesturePolicy.MERGED
        val blob = RectF(from).apply { left = view.width / 2f - wide / 2f; right = left + wide }
        val run = Run(now(), IslandGesturePolicy.OPEN_END_MS)
        run.morphs += Morph(view, delegate, Kind.OPEN, from, card, pill, small, blob, run)
        follow(mate, Kind.PULLED, blob, run)
        start(run)
    }

    /** An app coming down into the camera: the island already there is drawn in and let go again. */
    fun landing(mate: View, cx: Float, at: Long) {
        val home = shown(mate) ?: return
        val run = Run(at, IslandGesturePolicy.LAND_END_MS)
        val r = home.height() / 2f
        follow(mate, Kind.LANDING, RectF(cx - r, home.top, cx + r, home.bottom), run, home)
        start(run)
    }

    private fun follow(mate: View, kind: Kind, blob: RectF, run: Run, from: RectF = RectF()) {
        val delegate = IslandIphoneGestures.call(mate, "getAnimatorDelegate") ?: return
        run.morphs += Morph(mate, delegate, kind, from, RectF(), null, false, blob, run)
    }

    private fun start(run: Run) {
        // Whatever these islands were still doing, with anything else that was moving along.
        run.morphs.mapNotNull { morphs[it.view]?.run }.distinct().forEach { it.animator?.cancel() }
        run.morphs.forEach { morphs[it.view] = it }
        run.animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = run.end
            addUpdateListener {
                if (run.morphs.any { !it.view.isAttachedToWindow } || now() - run.start >= run.end) {
                    cancel()
                    return@addUpdateListener
                }
                run.morphs.forEach { IslandIphoneGestures.call(it.delegate, "scheduleUpdate") }
                neck(run)
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    for (m in run.morphs) if (morphs[m.view] === m) {
                        morphs.remove(m.view)
                        IslandIphoneGestures.call(m.delegate, "scheduleUpdate")
                    }
                    run.morphs.firstOrNull()?.let { drop(it.view) }
                }
            })
            start()
        }
        run.morphs.forEach { IslandIphoneGestures.call(it.delegate, "scheduleUpdate") }
    }

    fun cancel(view: View) {
        morphs[view]?.run?.animator?.cancel()
    }

    /** The frame's own time, so an island drawn twice in one frame has one shape and the neck fits it. */
    private fun now() = android.view.animation.AnimationUtils.currentAnimationTimeMillis()

    private fun mix(a: Float, b: Float, t: Float) = a + (b - a) * t
    private fun mix(a: RectF, b: RectF, t: Float) = RectF(mix(a.left, b.left, t), mix(a.top, b.top, t),
        mix(a.right, b.right, t), mix(a.bottom, b.bottom, t))

    private fun shape(m: Morph, p: Frame) {
        val ms = now() - m.run.start
        when (m.kind) {
            Kind.CLOSE -> {
                val home = m.pill!!.rect()
                val left = IslandGesturePolicy.closeLeft(ms)
                val to = mix(home, m.from, left)
                val alone = m.run.morphs.size == 1 && !m.small
                if (alone) {
                    // Past the pill to little more than the camera, lifted a touch, then out sideways.
                    val shut = (1f - left).coerceIn(0f, 1f) * (1f - IslandGesturePolicy.reopen(ms))
                    to.inset(home.width() * (1f - IslandGesturePolicy.CLOSE_PAST) / 2f * shut, 0f)
                    to.offset(0f, -m.view.width * IslandGesturePolicy.CLOSE_LIFT * shut)
                }
                m.blob.set(to)
                place(m, p, to, IslandGesturePolicy.pillIn(ms, alone), IslandGesturePolicy.cardOut(ms))
            }
            Kind.OPEN -> {
                val to = mix(m.from, m.blob, IslandGesturePolicy.merge(ms))
                val out = IslandGesturePolicy.burst(ms)
                place(m, p, RectF(mix(to.left, m.card.left, out), mix(to.top, m.card.top, out),
                    mix(to.right, m.card.right, out), mix(to.bottom, m.card.bottom, out)),
                    1f - IslandGesturePolicy.merge(ms * 3 / 2), IslandGesturePolicy.cardIn(ms))
            }
            else -> {
                // A landing app leaves the island where it was until the small one opens out of it.
                val home = if (m.kind == Kind.LANDING && !m.from.isEmpty) mix(m.from, p.rect(), IslandGesturePolicy.landOpen(ms))
                    else p.rect()
                val native = p.rect()
                val away = when (m.kind) {
                    Kind.PULLED -> IslandGesturePolicy.merge(ms)
                    Kind.LANDING -> IslandGesturePolicy.landBounce(ms)
                    else -> IslandGesturePolicy.apart(ms)
                }
                // Inside the shape it joins, so nothing of it shows beside that.
                val half = minOf(home.width(), m.blob.width() * 0.9f) / 2f
                val into = if (m.kind == Kind.LANDING) RectF(home).apply { inset(-width() * LAND_SWELL_X / 2f, -height() * LAND_SWELL_Y / 2f) }
                    else RectF(m.blob.centerX() - half, home.top, m.blob.centerX() + half, home.bottom)
                val to = if (m.kind == Kind.RELEASED) RectF(home).apply { offset((m.blob.centerX() - home.centerX()) * away, 0f) }
                    else mix(home, into, away)
                val seen = when (m.kind) {
                    Kind.PULLED -> 1f - IslandGesturePolicy.merge(ms * 3 / 2)
                    // Only its shape takes the app in: its content blurs away and comes back after.
                    Kind.LANDING -> maxOf(1f - IslandGesturePolicy.landPull(minOf(ms * 3 / 2, 400L)), IslandGesturePolicy.landContent(ms))
                    else -> IslandGesturePolicy.pillIn(ms, false)
                }
                val dx = to.centerX() - native.centerX()
                val left = p["containerClipStart"]
                val right = p["containerClipEnd"]
                p["containerX"] = p["containerX"] + dx
                p["containerClipStart"] = to.left - p["containerX"]
                p["containerClipEnd"] = to.right - p["containerX"]
                p["containerClipTop"] = p["containerClipTop"] + to.top - native.top
                p["containerClipBottom"] = p["containerClipBottom"] + to.bottom - native.bottom
                p["bigIslandAreaLeft"] = p["bigIslandAreaLeft"] + p["containerClipStart"] - left
                p["bigIslandAreaRight"] = p["bigIslandAreaRight"] + p["containerClipEnd"] - right
                for (name in listOf("bigIsland", "smallIsland")) {
                    p[name + "Alpha"] = p[name + "Alpha"] * seen
                    p[name + "Blur"] = maxOf(p[name + "Blur"], 1f - seen)
                }
            }
        }
    }

    /** The opening or closing island at [to] on screen, its compact content and its card in it. */
    private fun place(m: Morph, p: Frame, to: RectF, pillSeen: Float, cardSeen: Float) {
        val pill = m.pill!!
        val home = pill.rect()
        val x = pill["containerX"] + to.centerX() - home.centerX()
        val top = pill["containerClipTop"]
        val down = (to.height() - home.height()) / 2f
        p["containerX"] = x
        p["containerTransY"] = to.top - top
        p["containerAlpha"] = 1f
        p["containerClipStart"] = to.left - x
        p["containerClipEnd"] = to.right - x
        p["containerClipTop"] = top
        p["containerClipBottom"] = top + to.height()
        // The cover and the waveform ride on the two ends, but HyperOS cuts them off beyond the pill's own.
        p["bigIslandAreaLeft"] = pill["bigIslandAreaLeft"] + maxOf(0f, to.left - x - pill["containerClipStart"])
        p["bigIslandAreaRight"] = pill["bigIslandAreaRight"] + minOf(0f, to.right - x - pill["containerClipEnd"])
        p["bigIslandScale"] = 1f
        p["bigIslandTransY"] = down
        p["bigIslandAlpha"] = if (m.small) 0f else pillSeen
        p["bigIslandBlur"] = 1f - pillSeen
        p["smallIslandScale"] = 1f
        p["smallIslandTransX"] = 0f
        p["smallIslandTransY"] = down
        p["smallIslandAlpha"] = if (m.small) pillSeen else 0f
        p["smallIslandBlur"] = 1f - pillSeen
        p["expandedScaleX"] = to.width() / m.card.width()
        p["expandedScaleY"] = to.height() / m.card.height()
        p["expandedTransX"] = to.centerX() - x - m.card.centerX()
        p["expandedTransY"] = (to.height() - m.card.height()) / 2f
        p["expandedAlpha"] = cardSeen
        p["expandedBlur"] = 1f - cardSeen
    }

    // ---- the neck between two islands

    private val necks = WeakHashMap<View, Neck>()

    /**
     * Two round boxes run together by a smooth minimum, drawn outside of both only. Where their
     * sides run the same way there is nothing to fill, so it adds nothing above or below them.
     */
    private const val LIQUID = """
        uniform float4 boxA;
        uniform float4 boxB;
        uniform float2 corners;
        uniform float reach;
        float3 sdBox(float2 p, float4 s, float r) {
            float2 o = p - (s.xy + s.zw) * 0.5;
            float2 q = abs(o) - (s.zw - s.xy) * 0.5 + float2(r);
            float2 c = max(q, float2(0.0));
            float len = length(c);
            return float3(sign(o) * c / max(len, 0.001), len + min(max(q.x, q.y), 0.0) - r);
        }
        half4 main(float2 p) {
            float3 da = sdBox(p, boxA, corners.x);
            float3 db = sdBox(p, boxB, corners.y);
            float w = max(reach * (1.0 - dot(da.xy, db.xy)) * 0.5, 0.001);
            float h = max(w - abs(da.z - db.z), 0.0) / w;
            float near = min(da.z, db.z);
            float fill = h * h * w * 0.25;
            float shown = clamp(0.5 - near + fill, 0.0, 1.0) * clamp(near + 1.5, 0.0, 1.0) * clamp(fill, 0.0, 1.0);
            return half4(0.0, 0.0, 0.0, half(shown));
        }"""

    private class Neck : android.graphics.drawable.Drawable() {
        private val shader = android.graphics.RuntimeShader(LIQUID)
        private val paint = Paint().apply { shader = this@Neck.shader }
        private val area = RectF()
        fun set(a: RectF, b: RectF, most: Float, k: Float, mostB: Float = most) {
            shader.setFloatUniform("boxA", a.left, a.top, a.right, a.bottom)
            shader.setFloatUniform("boxB", b.left, b.top, b.right, b.bottom)
            shader.setFloatUniform("corners", minOf(most, a.height() / 2f), minOf(mostB, b.height() / 2f))
            shader.setFloatUniform("reach", k)
            area.set(a)
            area.union(b)
            invalidateSelf()
        }
        fun clear() {
            if (area.isEmpty) return
            area.setEmpty()
            invalidateSelf()
        }
        override fun draw(canvas: Canvas) { if (!area.isEmpty) canvas.drawRect(area, paint) }
        override fun setAlpha(alpha: Int) = Unit
        override fun setColorFilter(filter: android.graphics.ColorFilter?) = Unit
        @Deprecated("Deprecated in Java")
        override fun getOpacity() = android.graphics.PixelFormat.TRANSLUCENT
    }
    private fun neck(run: Run) {
        val ms = now() - run.start
        val pair = run.morphs.takeIf { it.size == 2 } ?: return
        val pull = when (pair[1].kind) {
            Kind.PULLED -> 1f
            else -> IslandGesturePolicy.neckLeft(ms)
        }
        join(pair[0].view, pair[1].view, pull, null)
    }

    /** Runs two islands together; [shape] is the first one's when it is not HyperOS's own outline. */
    fun join(view: View, other: View, pull: Float, shape: RectF?) {
        if (dry) return
        runCatching { pour(view, other, pull, shape) }.onFailure { dry = true; Xp.w("Islands do not run together: $it") }
    }

    private var dry = false

    private fun pour(view: View, other: View, pull: Float, shape: RectF?) {
        val window = IslandIphoneGestures.windowOf(view) as? android.view.ViewGroup ?: return
        val a = onWindow(view, window, shape ?: rounded(view) ?: return)
        val b = onWindow(other, window, rounded(other) ?: return)
        if (pull < 0.02f || a.height() < 2f || b.height() < 2f) { necks[window]?.clear(); return }
        val low = minOf(a.height(), b.height())
        // A card still closing holds on to the other one with more of itself.
        val k = low * IslandGesturePolicy.NECK * pull * (maxOf(a.height(), b.height()) / low).coerceAtMost(2.5f)
        (necks[window] ?: Neck().also {
            it.setBounds(0, 0, window.width, window.height)
            window.overlay.add(it)
            necks[window] = it
        // shortcut: HyperOS's own 50 dp corner, read the island's when a smaller one shows a gap here.
        }).set(a, b, IslandGesturePolicy.DEFAULT_RADIUS_DP * view.resources.displayMetrics.density, k)
    }
    /** Runs [view] into a window coming up at [drop], in screen pixels, as water does once it gets near. */
    fun joinDrop(view: View, drop: RectF, fade: Float) {
        if (dry) return
        runCatching {
            val window = IslandIphoneGestures.windowOf(view) as? android.view.ViewGroup ?: return
            val a = onWindow(view, window, rounded(view) ?: return)
            val at = IntArray(2).also(window::getLocationOnScreen)
            val b = RectF(drop).apply { offset(-at[0].toFloat(), -at[1].toFloat()) }
            val pull = fade * (1f - (b.top - a.bottom) / (a.height() * 1.5f)).coerceIn(0f, 1f)
            if (pull < 0.02f) { necks[window]?.clear(); return }
            (necks[window] ?: Neck().also {
                it.setBounds(0, 0, window.width, window.height)
                window.overlay.add(it)
                necks[window] = it
            }).set(a, b, IslandGesturePolicy.DEFAULT_RADIUS_DP * view.resources.displayMetrics.density,
                minOf(a.height(), b.width()) * IslandGesturePolicy.NECK * pull, b.width() * 0.4f)
        }.onFailure { dry = true; Xp.w("Islands do not run together: $it") }
    }

    fun drop(view: View) {
        val window = IslandIphoneGestures.windowOf(view) as? android.view.ViewGroup ?: return
        necks.remove(window)?.let { window.overlay.remove(it) }
    }

    /** HyperOS reads its own outline back only once it is drawn, a frame after the shape it is given here. */
    private fun rounded(view: View): RectF? =
        drawn[view]?.let { RectF(it).apply { offset(-view.translationX, -view.translationY) } } ?: (IslandIphoneGestures.call(view, "getRoundedRect") as? RectF)?.takeIf { it.width() > 1f }?.let(::RectF)

    private fun onWindow(view: View, window: View, rect: RectF): RectF {
        val out = RectF(rect)
        var v: View = view
        while (v !== window) {
            v.matrix.mapRect(out)
            out.offset(v.left.toFloat(), v.top.toFloat())
            v = v.parent as? View ?: break
        }
        return out
    }
}
