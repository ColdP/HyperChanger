package com.os4.musiccover

import android.content.Context
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.ImageView
import java.lang.ref.WeakReference
import java.util.WeakHashMap

/** Dresses the plugin's own expanded surface with the Shade media effect. */
internal object IslandShadeMaterial {
    private const val BASE = "miui.systemui.dynamicisland.window.content.DynamicIslandBaseContentView"
    private val apis = WeakHashMap<Class<*>, Api>()
    private val surfaces = WeakHashMap<View, Target>()
    private val compactWaves = WeakHashMap<View, WeakReference<CompactWave>>()

    // The compact music meter can keep drawing underneath the expanded player.
    // Lottie's Drawable owns pending play/resume while invisible, including user pauses.
    private class CompactWave(
        val owner: View, val expanded: View, val right: ViewGroup
    ) : ViewTreeObserver.OnPreDrawListener, View.OnAttachStateChangeListener {
        private val animating = owner.javaClass.getMethod("isAnimating")
        private var meter: ImageView? = null
        private var hidden: Drawable? = null
        private var searched = false

        private fun findMeter(view: View): ImageView? {
            if (view is ImageView && view.javaClass.name == "com.mi.widget.view.LottieView") return view
            if (view is ViewGroup) for (i in 0 until view.childCount) {
                findMeter(view.getChildAt(i))?.let { return it }
            }
            return null
        }

        private fun restore() {
            val old = hidden ?: return
            hidden = null
            if (meter?.drawable === old && !old.isVisible && meter?.visibility == View.VISIBLE) {
                old.setVisible(true, false)
            }
        }

        override fun onPreDraw(): Boolean {
            try {
                if (!expanded.isShown || expanded.alpha < .999f || !surfaces.containsKey(expanded) ||
                    !MediaCardRuntime.colorOs()) {
                    restore()
                    meter = null
                    searched = false
                    return true
                }
                if (searched && meter == null) return true
                if (animating.invoke(owner) == true) {
                    restore()
                    return true
                }
                if (meter?.isAttachedToWindow != true) {
                    restore()
                    meter = findMeter(right)
                    searched = true
                }
                val drawable = meter?.drawable
                if (hidden !== drawable) restore()
                if (drawable is android.graphics.drawable.Animatable && drawable.isVisible && drawable.isRunning) {
                    hidden = drawable
                    drawable.setVisible(false, false)
                }
            } catch (failure: Exception) {
                dispose()
                Xp.w("Compact media meter unavailable: ${failure.message}")
            }
            return true
        }

        fun dispose() {
            owner.removeOnAttachStateChangeListener(this)
            owner.viewTreeObserver.takeIf { it.isAlive }?.removeOnPreDrawListener(this)
            compactWaves.remove(owner)
            restore()
        }

        override fun onViewDetachedFromWindow(v: View) = dispose()
        override fun onViewAttachedToWindow(v: View) = Unit
    }

    private fun watchCompactWave(owner: View, expanded: View) {
        val previous = compactWaves[owner]?.get()
        if (previous?.expanded === expanded) return
        previous?.dispose()
        val right = Xp.callMethod(owner, "getBigIslandAreaRight") as? ViewGroup ?: return
        val wave = CompactWave(owner, expanded, right)
        compactWaves[owner] = WeakReference(wave)
        owner.addOnAttachStateChangeListener(wave)
        owner.viewTreeObserver.addOnPreDrawListener(wave)
    }

    private class Api(type: Class<*>, val context: Context) {
        val real = type.getMethod("getExpandedView")
        val fake = type.getMethod("getFakeExpandedView")
        val data = type.getMethod("getCurrentIslandData")
        val extras = data.returnType.getMethod("getExtras")
        val update = type.getMethod("updateBackgroundBg", View::class.java, Boolean::class.javaPrimitiveType)
        private val loader = requireNotNull(type.classLoader)
        val bionics = loader.loadClass("miui.systemui.util.MiBackgroundStyle").getMethod("isBionicsMode")
        val materialOpen = loader.loadClass("miui.systemui.util.MiBlurCompat")
            .getMethod("getBackgroundMaterialOpened", Context::class.java)
        val clearBlend = context.classLoader.loadClass("com.miui.systemui.util.MiBlurCompat")
            .getMethod("clearMiBackgroundBlendColorCompat", View::class.java)
        var unavailable = false

        fun artwork(owner: View): Boolean {
            val current = data.invoke(owner) ?: return false
            return (extras.invoke(current) as? Bundle)?.getBundle("miui.focus.pics")
                ?.containsKey("miui_media_album_icon") == true
        }
    }

    private data class Target(val owner: WeakReference<View>, val api: Api, val promoted: Boolean)

    fun track(background: View): Boolean {
        var root: View? = background
        while (root != null) {
            val owner = root
            val type = generateSequence(owner.javaClass as Class<*>) { it.superclass }.firstOrNull { it.name == BASE }
            if (type != null) {
                val api = apis.getOrPut(type) {
                    val source = background.context.applicationContext ?: background.context
                    val resolved = Api(type, source)
                    Xp.hookAll(type, "updateBackgroundBg") { chain ->
                        val result = chain.proceed()
                        val host = chain.thisObject as? View
                        val target = chain.args[0] as? View
                        if (host != null && target != null) {
                            surfaces.remove(target)
                            apply(host, target, resolved, chain.args[1] == true)
                        }
                        result
                    }
                    resolved
                }
                val surface = (api.real.invoke(owner) ?: api.fake.invoke(owner)) as? View ?: return false
                if (!surfaces.containsKey(surface)) apply(owner, surface, api, false)
                return surfaces.containsKey(surface)
            }
            root = owner.parent as? View
        }
        return false
    }

    private fun apply(owner: View, surface: View, api: Api, promoted: Boolean) {
        if (api.unavailable || !MediaCardRuntime.colorOs()) return
        try {
            if (api.bionics.invoke(null) != true || api.materialOpen.invoke(null, owner.context) != true ||
                !api.artwork(owner)) return
            ShadeMediaGlass.apply(surface, api.context, expanded = true)
            surfaces[surface] = Target(WeakReference(owner), api, promoted)
            if (owner.isAttachedToWindow && api.real.invoke(owner) === surface) {
                runCatching { watchCompactWave(owner, surface) }
                    .onFailure { Xp.w("Compact media meter hook unavailable: $it") }
            }
        } catch (failure: Exception) {
            api.unavailable = true
            runCatching { api.clearBlend.invoke(null, surface) }
            runCatching { api.update.invoke(owner, surface, promoted) }
            Xp.w("Expanded media glass unavailable: ${failure.cause ?: failure}")
        }
    }

    fun refresh() {
        if (!MediaCardRuntime.colorOs()) {
            compactWaves.values.strongCopy().forEach { it.get()?.dispose() }
        }
        surfaces.strongCopy().forEach { (surface, target) ->
            val owner = target.owner.get()
            if (owner == null || !surface.isAttachedToWindow) {
                surfaces.remove(surface)
            } else {
                runCatching {
                    if (MediaCardRuntime.colorOs() && target.api.artwork(owner)) {
                        apply(owner, surface, target.api, target.promoted)
                    } else {
                        surfaces.remove(surface)
                        target.api.clearBlend.invoke(null, surface)
                        target.api.update.invoke(owner, surface, target.promoted)
                    }
                }.onFailure { Xp.w("Expanded media glass refresh failed: $it") }
            }
        }
    }
}
