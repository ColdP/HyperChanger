// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 btm_m
package btm.m.os4.systemuihook

import android.content.Context
import android.content.res.Resources
import android.os.Bundle
import android.view.View
import android.widget.FrameLayout
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import java.lang.reflect.Member
import java.lang.reflect.Method
import java.lang.reflect.Modifier

/**
 * Adapts Leica LCC UI (`Pe.b.Y()` + `Lq9/a;->a = LA9/j`) for devices with a physical
 * rear/second screen (`LK2/b;->a0()` / `b0()`), since native Leica LCC models have no rear screen.
 *
 * Strategy:
 * - Preserve Leica LCC visual identity (red accents, shutter ring, typography, Leica icons).
 * - Surgically restore compact rear-screen layout dimensions, circular thumbnail framing,
 *   icon contrast backdrops over the live full-bleed viewfinder, fragment exclusion rules,
 *   and second-menu heights whenever `LK2/b;->a0()` or `b0()` is active.
 */
internal class CameraRearScreenLccHooks(
    private val module: XposedModule,
    private val active: () -> Boolean,
    private val log: (String) -> Unit,
) {
    private val installed = mutableSetOf<Member>()
    private val suppressLccLayoutDepth = ThreadLocal<Int>()

    @Volatile private var displayModeSecondScreen: Method? = null
    @Volatile private var displayModeCompact: Method? = null

    fun isSuppressingLccLayout(): Boolean = (suppressLccLayoutDepth.get() ?: 0) > 0

    fun install(loader: ClassLoader) {
        optional("rear-screen-display-helper") {
            val k2b = Class.forName("K2.b", false, loader)
            displayModeSecondScreen = k2b.getDeclaredMethod("a0").apply { isAccessible = true }
            displayModeCompact = k2b.getDeclaredMethod("b0").apply { isAccessible = true }
        }
        installScopedLccLayoutSuppressions(loader)
        installLccThemeDelegateAdaptations(loader)
        log("Rear-screen Leica LCC layout hooks installed")
    }

    private fun isRearScreen(): Boolean = runCatching {
        (displayModeSecondScreen?.invoke(null) as? Boolean == true) ||
            (displayModeCompact?.invoke(null) as? Boolean == true)
    }.getOrDefault(false)

    private fun shouldAdaptRearScreen(): Boolean = active() && isRearScreen()

    private fun installScopedLccLayoutSuppressions(loader: ClassLoader) {
        val int = Int::class.javaPrimitiveType!!
        val bool = Boolean::class.javaPrimitiveType!!
        val long = Long::class.javaPrimitiveType!!

        // 1. ExtraTopConfigItemView: LCC forces 80dp main-screen width before rear-screen maxWidth.
        optional("rear-lcc-top-item-width") {
            val cls = Class.forName("p5.a0", false, loader)
            suppressLccDuring(cls.getDeclaredConstructor(Context::class.java), "rear-lcc-top-item-width")
        }

        // 2. FragmentBottomAction button LayoutParams: restore compact rear-screen button size.
        optional("rear-lcc-bottom-lp") {
            val cls = Class.forName("z4.N", false, loader)
            suppressLccDuring(cls.getDeclaredMethod("c", Context::class.java, int, bool), "rear-lcc-bottom-lp")
        }

        // 3. FragmentBottomAction thumbnail margins/sizes & translucent viewfinder backdrops.
        optional("rear-lcc-bottom-action") {
            val cls = Class.forName("z4.C", false, loader)
            val thumb = Class.forName("E1.g5", false, loader)
            suppressLccDuring(cls.getDeclaredMethod("Y", thumb, bool, int, bool), "rear-lcc-thumb-update")
            suppressLccDuring(cls.getDeclaredMethod("Q", bool), "rear-lcc-bottom-bg-q")
            suppressLccDuring(cls.getDeclaredMethod("et"), "rear-lcc-bottom-bg-et")
            suppressLccDuring(
                cls.getDeclaredMethod("provideAnimateElement", int, List::class.java, int),
                "rear-lcc-bottom-bg-anim",
            )
        }

        // 4. FragmentTopConfig: restore exclusion rule 1 (0xf1), expand animation, and BlurBackgroundView.
        optional("rear-lcc-top-config") {
            val cls = Class.forName("p5.P", false, loader)
            val exclusion = Class.forName("Y1.b", false, loader)
            suppressLccDuring(cls.getDeclaredMethod("configFragmentData", exclusion), "rear-lcc-top-exclusion")
            suppressLccDuring(cls.getDeclaredMethod("Ts", View::class.java, View::class.java, bool, int), "rear-lcc-top-anim")
            suppressLccDuring(cls.getDeclaredMethod("jt"), "rear-lcc-top-blur")
        }

        // 5. FragmentTopMenu popup BlurBackgroundView adaptation.
        optional("rear-lcc-top-menu-blur") {
            val cls = Class.forName("p5.t", false, loader)
            suppressLccDuring(cls.getDeclaredMethod("initView", View::class.java), "rear-lcc-top-menu-blur")
        }

        // 6. FragmentTopAlert: use compact CommonFunctionTip instead of main-screen LCC alert view.
        optional("rear-lcc-top-alert") {
            val cls = Class.forName("p5.r", false, loader)
            suppressLccDuring(
                cls.getDeclaredMethod("Is", int, String::class.java, bool, int, bool, long),
                "rear-lcc-top-alert",
            )
        }

        // 7. Top second-menus: prevent tall main-screen LCC heights from overflowing rear screen.
        for ((className, id) in listOf(
            "com.android.camera.fragment.top.secondmenu.WatermarkSecondMenu" to "rear-lcc-wm-menu-h",
            "com.android.camera.fragment.top.secondmenu.TimerBurstSecondMenu" to "rear-lcc-timer-menu-h",
            "com.android.camera.fragment.top.secondmenu.CustomShutterSecondMenu" to "rear-lcc-shutter-menu-h",
        )) optional(id) {
            val cls = Class.forName(className, false, loader)
            suppressLccDuring(cls.getDeclaredMethod("getMenuHeight"), id)
        }

        // 8. Fragment base normal-view height adjustment & MenuExpendViewMM collapse transition.
        optional("rear-lcc-b0-height") {
            val cls = Class.forName("com.android.camera.fragment.b0", false, loader)
            suppressLccDuring(
                cls.getDeclaredMethod("updateView4Normal", View::class.java, Bundle::class.java),
                "rear-lcc-b0-height",
            )
        }
        optional("rear-lcc-menu-expend") {
            val cls = Class.forName("com.android.camera2.compat.theme.custom.mm.top.MenuExpendViewMM", false, loader)
            suppressLccDuring(cls.getDeclaredMethod("a", View::class.java, Runnable::class.java), "rear-lcc-menu-expend")
        }
    }

    private fun installLccThemeDelegateAdaptations(loader: ClassLoader) {
        val int = Int::class.javaPrimitiveType!!
        val bool = Boolean::class.javaPrimitiveType!!
        val float = Float::class.javaPrimitiveType!!

        // 1. LA9/l.i(Context, CardView, boolean): return false on rear screen so z4/C.Qs()
        // executes its native K2.b.a0() circular thumbnail radius instead of LCC's 6dp square card.
        // Preserves Leica red shutter button & animations in LA9/l.e/b/f/c.
        optional("rear-lcc-thumb-card") {
            val lccBottom = Class.forName("A9.l", false, loader)
            val cardView = Class.forName("androidx.cardview.widget.CardView", false, loader)
            val target = lccBottom.getDeclaredMethod("i", Context::class.java, cardView, bool)
            interceptMember(target, "rear-lcc-thumb-card") { chain ->
                if (shouldAdaptRearScreen()) false else chain.proceed()
            }
        }

        // 2. LH9/a.c(ColorImageView, LJ8/a): LCC leaves top/manual icon background empty
        // (designed for solid black main-screen bezels). Delegate to standard Lr9/t.c on rear
        // screen so icons get the dark translucent circular backdrop over the live viewfinder.
        optional("rear-lcc-icon-backdrop") {
            val lccManual = Class.forName("H9.a", false, loader)
            val stdManual = Class.forName("r9.t", false, loader)
            val colorImageView = Class.forName("com.android.camera.ui.ColorImageView", false, loader)
            val itemData = Class.forName("J8.a", false, loader)
            delegateOnRearScreen(
                lccManual.getDeclaredMethod("c", colorImageView, itemData),
                stdManual,
                "rear-lcc-icon-backdrop",
            )
        }

        // 3. LA9/O (TopBar/TopMenu theme): keep Leica icons & red accents, but delegate
        // main-screen-only oversized spacing, column count, margins, and label sizes to Lr9/o.
        optional("rear-lcc-topbar-layout") {
            val lccTop = Class.forName("A9.O", false, loader)
            val stdTop = Class.forName("r9.o", false, loader)
            val strokeText = Class.forName("com.android.camera.ui.StrokeAdaptiveTextView", false, loader)
            val imageView = android.widget.ImageView::class.java
            val targets = listOf(
                lccTop.getDeclaredMethod("E", Context::class.java),
                lccTop.getDeclaredMethod("F", Context::class.java),
                lccTop.getDeclaredMethod("M", FrameLayout::class.java),
                lccTop.getDeclaredMethod("N", Context::class.java),
                lccTop.getDeclaredMethod("O", Context::class.java),
                lccTop.getDeclaredMethod(
                    "P",
                    imageView, strokeText, strokeText, float, Context::class.java, View::class.java,
                ),
                lccTop.getDeclaredMethod("T", FrameLayout::class.java),
                lccTop.getDeclaredMethod("f", FrameLayout::class.java),
                lccTop.getDeclaredMethod("i", Context::class.java),
                lccTop.getDeclaredMethod("k", Context::class.java),
                lccTop.getDeclaredMethod("q", View::class.java, int, int, int),
                lccTop.getDeclaredMethod("v", FrameLayout::class.java),
                lccTop.getDeclaredMethod(
                    "x",
                    View::class.java, imageView, strokeText, Context::class.java, bool, int,
                ),
                lccTop.getDeclaredMethod("y", Context::class.java),
                lccTop.getDeclaredMethod("z", FrameLayout::class.java),
            )
            for (method in targets) {
                delegateOnRearScreen(method, stdTop, "rear-lcc-top-${method.name}")
            }
        }

        // 4. LI9/a (TopAlert / SlideSwitch spacing): keep Leica colors/dots, fix 24dp -> 8dp gap
        // and slide-switch corner offsets on rear screen via Lr9/D.
        optional("rear-lcc-alert-spacing") {
            val lccAlert = Class.forName("I9.a", false, loader)
            val stdAlert = Class.forName("r9.D", false, loader)
            for (method in listOf(
                lccAlert.getDeclaredMethod("a", Context::class.java, bool, float),
                lccAlert.getDeclaredMethod("c", Context::class.java, bool, float),
                lccAlert.getDeclaredMethod("d", Context::class.java),
            )) {
                delegateOnRearScreen(method, stdAlert, "rear-lcc-alert-${method.name}")
            }
        }

        // 5. LA9/j0.a(Context) (DisplayLayout vertical bar offset in P2/a.h): 48dp -> 38dp via Lr9/C.
        optional("rear-lcc-display-offset") {
            val lccOffset = Class.forName("A9.j0", false, loader)
            val stdOffset = Class.forName("r9.C", false, loader)
            delegateOnRearScreen(
                lccOffset.getDeclaredMethod("a", Context::class.java),
                stdOffset,
                "rear-lcc-display-offset",
            )
        }

        // 6. LA9/e0 (Bottom panel / filter margins): restore standard rear-screen margins & e31
        // offset via Lr9/q while preserving Leica accent colors.
        optional("rear-lcc-bottom-panel") {
            val lccPanel = Class.forName("A9.e0", false, loader)
            val stdPanel = Class.forName("r9.q", false, loader)
            for (method in listOf(
                lccPanel.getDeclaredMethod("g", Resources::class.java, int),
                lccPanel.getDeclaredMethod("h", View::class.java, Resources::class.java),
                lccPanel.getDeclaredMethod("o", FrameLayout.LayoutParams::class.java, Resources::class.java),
                lccPanel.getDeclaredMethod("p", Resources::class.java),
            )) {
                delegateOnRearScreen(method, stdPanel, "rear-lcc-panel-${method.name}")
            }
        }
    }

    private val stdDelegateInstances = java.util.concurrent.ConcurrentHashMap<Class<*>, Any>()

    private fun stdDelegate(type: Class<*>): Any = stdDelegateInstances.computeIfAbsent(type) { cls ->
        cls.getDeclaredConstructor().apply { isAccessible = true }.newInstance()
    }

    private fun delegateOnRearScreen(lccMethod: Method, stdClass: Class<*>, id: String) {
        val stdMethod = stdClass.getMethod(lccMethod.name, *lccMethod.parameterTypes).apply { isAccessible = true }
        interceptMember(lccMethod, id) { chain ->
            if (!shouldAdaptRearScreen()) return@interceptMember chain.proceed()
            val delegated = runCatching {
                val instance = stdDelegate(stdClass)
                val args = chain.args.toTypedArray()
                stdMethod.invoke(instance, *args)
            }.onFailure { log("$id delegate failed: ${it.javaClass.simpleName}") }
            if (delegated.isSuccess) delegated.getOrNull() else chain.proceed()
        }
    }

    private fun suppressLccDuring(member: Member, id: String) {
        interceptMember(member, id) { chain ->
            if (!shouldAdaptRearScreen()) return@interceptMember chain.proceed()
            val prev = suppressLccLayoutDepth.get() ?: 0
            suppressLccLayoutDepth.set(prev + 1)
            try {
                chain.proceed()
            } finally {
                if (prev == 0) suppressLccLayoutDepth.remove() else suppressLccLayoutDepth.set(prev)
            }
        }
    }

    private fun interceptMember(member: Member, id: String, block: (XposedInterface.Chain) -> Any?) {
        synchronized(installed) {
            if (member in installed) return
            if (member is Method) {
                check(!Modifier.isAbstract(member.modifiers)) { "Abstract rear-screen LCC target: $member" }
                member.isAccessible = true
                module.hook(member)
                    .setPriority(XposedInterface.PRIORITY_HIGHEST)
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .setId("camera2090:$id:${member.declaringClass.name}")
                    .intercept(block)
            } else if (member is java.lang.reflect.Constructor<*>) {
                member.isAccessible = true
                module.hook(member)
                    .setPriority(XposedInterface.PRIORITY_HIGHEST)
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .setId("camera2090:$id:${member.declaringClass.name}")
                    .intercept(block)
            } else {
                error("Unsupported member: $member")
            }
            installed.add(member)
        }
    }

    private inline fun optional(id: String, block: () -> Unit) {
        runCatching(block).onFailure { log("$id unavailable: ${it.javaClass.simpleName}: ${it.message}") }
    }
}
