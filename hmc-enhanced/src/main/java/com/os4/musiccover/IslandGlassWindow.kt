package com.os4.musiccover

import android.os.Bundle
import android.view.View
import java.lang.reflect.Method
import java.util.WeakHashMap

/** The plugin samples Glass in the Island window, above the individual media views. */
internal object IslandGlassWindow {
    private val windows = WeakHashMap<View, Api>()
    private val apis = WeakHashMap<Class<*>, Api>()
    private val sourceWindows = WeakHashMap<View, Boolean>()

    private class Api(type: Class<*>) {
        val coordinator: Method = type.getMethod("getEventCoordinator")
        val handler = coordinator.returnType.getMethod("getExpandedStateHandler")
        val current = handler.returnType.getMethod("getCurrent")
        val currentData = current.returnType.getMethod("getCurrentIslandData")
        val extras = currentData.returnType.getMethod("getExtras")
        val material = requireNotNull(type.classLoader).loadClass("miui.systemui.util.MiBackgroundStyle")
        val bionics = material.getMethod("isBionicsMode")
        val mode = View::class.java.getMethod("getMiBackgroundBlurMode")
        val source = View::class.java.getMethod("setMiBlurWinType", Int::class.javaPrimitiveType)
        var failed = false

        fun expandedMusic(window: View): Boolean {
            val owner = coordinator.invoke(window) ?: return false
            val expanded = current.invoke(handler.invoke(owner) ?: return false) ?: return false
            val data = currentData.invoke(expanded) ?: return false
            return (extras.invoke(data) as? Bundle)?.getBundle("miui.focus.pics")
                ?.containsKey("miui_media_album_icon") == true
        }
    }

    fun track(window: View) {
        if (windows.containsKey(window)) {
            sync(window)
            return
        }
        runCatching {
            val type = window.javaClass
            val api = apis.getOrPut(type) {
                val installed = Api(type)
                val pass = Xp.hookAll(type, "updatePassWindowBlur") { chain ->
                    val result = chain.proceed()
                    (chain.thisObject as? View)?.let(::sync)
                    result
                }
                try {
                    Xp.hookAll(type, "updateWindowBlur") { chain ->
                        val result = chain.proceed()
                        (chain.thisObject as? View)?.let { root ->
                            // updateWindowBlur has just written the OEM pair, including the OFF case.
                            sync(root)
                        }
                        result
                    }
                } catch (failure: Exception) {
                    pass.forEach { it.unhook() }
                    throw failure
                }
                installed
            }
            windows[window] = api
            sync(window)
        }.onFailure { Xp.w("Expanded Island glass radius unavailable: $it") }
    }

    fun refresh() = windows.keys.strongCopy().forEach(::sync)

    private fun sync(window: View) {
        val api = windows[window] ?: return
        if (api.failed) return
        runCatching { update(window, api) }.onFailure {
            api.failed = true
            Xp.w("Expanded Island glass radius update failed: $it")
        }
    }

    private fun update(window: View, api: Api) {
        if (!window.isAttachedToWindow || api.bionics.invoke(null) != true || api.mode.invoke(window) != 1) {
            if (sourceWindows.remove(window) == true) api.source.invoke(window, 0)
            return
        }
        val media = MediaCardRuntime.colorOs() && api.expandedMusic(window)
        if (media && sourceWindows[window] != true) {
            // Same wallpaper-source selection as Notification Shade's blur container.
            api.source.invoke(window, 1)
            sourceWindows[window] = true
        } else if (!media && sourceWindows.remove(window) == true) {
            api.source.invoke(window, 0)
        }
    }
}
