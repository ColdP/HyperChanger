// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.os4.systemuihook

import android.app.Activity
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import io.github.libxposed.api.XposedInterface.ExceptionMode
import io.github.libxposed.api.XposedModule

internal class UpdaterRetroLogHook(
    private val module: XposedModule,
    private val blur: SystemUpdateTitleBarBlurHooks,
) {
    fun install(loader: ClassLoader) {
        val log = loader.loadClass("com.android.updater.CurrentLogActivity")
        val create = log.getDeclaredMethod("onCreate", Bundle::class.java)
        module.hook(create).setExceptionMode(ExceptionMode.PROTECTIVE)
            .setId("updater-retro:changelog").intercept { chain ->
                val result = chain.proceed()
                attach(chain.thisObject as Activity)
                result
            }
    }

    private fun attach(activity: Activity) {
        fun group(name: String): ViewGroup? {
            val id = activity.resources.getIdentifier(name, "id", activity.packageName)
            return if (id == 0) null else activity.findViewById<View>(id) as? ViewGroup
        }
        val bar = group("action_bar_container") ?: return
        val spring = group("spring_layout") ?: return
        val list = group("card_list") ?: return
        if (list.parent !== spring || bar.javaClass.name != "miuix.appcompat.internal.app.widget.ActionBarContainer") return
        val collapsed = bar.javaClass.getDeclaredMethod("getCollapsedHeight").apply { isAccessible = true }
        val expanded = bar.javaClass.getDeclaredMethod("getExpandedHeight").apply { isAccessible = true }
        val position = IntArray(2)
        val originalTop = list.paddingTop
        list.clipToPadding = false
        val listener = object : ViewTreeObserver.OnPreDrawListener, View.OnAttachStateChangeListener {
            private var firstLayout = true
            override fun onPreDraw(): Boolean {
                if (bar.height <= 0 || spring.height <= 0) return true
                // CurrentLogActivity.b(Rect) puts the collapsed inset on SpringBackLayout.
                // Use the spring's origin, independent of both its old padding and overscroll.
                bar.getLocationInWindow(position)
                val bottom = position[1] + bar.height
                spring.getLocationInWindow(position)
                val top = originalTop + (bottom - position[1]).coerceAtLeast(0)
                val changed = spring.paddingTop != 0 || list.paddingTop != top
                if (spring.paddingTop != 0) {
                    spring.setPadding(spring.paddingLeft, 0, spring.paddingRight, spring.paddingBottom)
                }
                if (list.paddingTop != top) {
                    list.setPadding(list.paddingLeft, top, list.paddingRight, list.paddingBottom)
                }
                val alpha = if (list.canScrollVertically(-1)) 1f else runCatching {
                    val max = expanded.invoke(bar) as Int
                    val min = collapsed.invoke(bar) as Int
                    ((max - bar.height).toFloat() / (max - min).coerceAtLeast(1)).coerceIn(0f, 1f)
                }.getOrDefault(0f)
                blur.setCustomScrollState(bar, keepTransparent = true, scrollAlpha = alpha, retroLog = true)
                val defer = firstLayout && changed
                firstLayout = false
                return !defer
            }

            override fun onViewAttachedToWindow(v: View) = Unit

            override fun onViewDetachedFromWindow(v: View) {
                v.viewTreeObserver.takeIf { it.isAlive }?.removeOnPreDrawListener(this)
                v.removeOnAttachStateChangeListener(this)
                blur.releaseRetroLog(bar)
            }
        }
        list.addOnAttachStateChangeListener(listener)
        list.viewTreeObserver.addOnPreDrawListener(listener)
    }
}
