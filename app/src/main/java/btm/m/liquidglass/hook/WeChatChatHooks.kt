package btm.m.liquidglass.hook

import android.app.Activity
import android.content.SharedPreferences
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.os.SystemClock
import android.util.Log
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.platform.ComposeView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import btm.m.os4.systemuihook.HookModuleLogger
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import java.util.WeakHashMap
import kotlin.math.roundToInt

/** Styles the native chat controls in their existing action bar and IME layout. */
internal object WeChatChatHooks {
    private const val TAG = "WeChatChat"
    private const val FRAGMENT = "com.tencent.mm.ui.chatting.ChattingUIFragment"
    private const val FOOTER = "com.tencent.mm.pluginsdk.ui.chat.ChatFooter"
    private const val CHAT_LAYOUT = "com.tencent.mm.pluginsdk.ui.chat.ChattingUILayout"
    private const val ACTION_BAR = "androidx.appcompat.widget.ActionBarContainer"
    private const val CHAT_CONTENT = "com.tencent.mm.pluginsdk.ui.chat.ChattingContent"
    private const val EDGE_WRAPPER = "com.tencent.mm.ui.widget.EdgeToEdgeWrapperLayout"
    private val activities = setOf(
        WeChatNavigation.ACTIVITY,
        "com.tencent.mm.ui.chatting.ChattingUI",
        "com.tencent.mm.ui.chatting.variants.ChattingMainUI",
    )
    private val sessions = WeakHashMap<Any, Session>()

    fun install(module: XposedModule, loader: ClassLoader, prefs: SharedPreferences) {
        val title = WeChatChatSettings.enabled(prefs, WeChatChatSettings.Surface.TITLE)
        val composer = WeChatChatSettings.enabled(prefs, WeChatChatSettings.Surface.COMPOSER)
        if (!title && !composer) return
        val material = WeChatChatMaterial(prefs)
        runCatching {
            val fragment = Class.forName(FRAGMENT, false, loader)
            val activityGetter = fragment.getMethod("getActivity")
            val contentGetter = fragment.getMethod("getContentView")
            val enter = fragment.getDeclaredMethod("Z0")
            val exit = fragment.getDeclaredMethod("c1")
            val content = fragment.getDeclaredMethod("dealContentView", View::class.java)

            fun bind(owner: Any, root: View) {
                if (owner.javaClass != fragment) return
                val activity = activityGetter.invoke(owner) as? Activity ?: return
                if (activity.javaClass.name !in activities) return
                if (sessions[owner]?.root === root) return
                val session = Session(root, activity, title, composer, material, module)
                if (!session.isChat) return
                sessions.remove(owner)?.close()
                sessions[owner] = session
                session.start()
            }

            module.hook(content).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                .setId("wechat-chat:content").intercept { chain ->
                    val result = chain.proceed()
                    val owner = chain.thisObject
                    val root = chain.getArg(0) as? View
                    if (owner != null && root != null) bind(owner, root)
                    result
                }
            module.hook(enter).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                .setId("wechat-chat:enter").intercept { chain ->
                    val result = chain.proceed()
                    val owner = chain.thisObject
                    val root = owner?.let { contentGetter.invoke(it) } as? View
                    if (owner != null && root != null) bind(owner, root)
                    result
                }
            module.hook(exit).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                .setId("wechat-chat:exit").intercept { chain ->
                    val result = chain.proceed()
                    chain.thisObject?.let { sessions.remove(it)?.close() }
                    result
                }
            val chatLayout = Class.forName(CHAT_LAYOUT, false, loader)
            val fitSystemWindows = chatLayout.getDeclaredMethod("fitSystemWindows", Rect::class.java)
            module.hook(fitSystemWindows).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                .setId("wechat-chat:legacy-insets").intercept { chain ->
                    val view = chain.thisObject as? View
                    val legacyInsets = chain.getArg(0) as? Rect
                    val insets = view?.let(ViewCompat::getRootWindowInsets)
                    val nav = insets?.getInsets(WindowInsetsCompat.Type.navigationBars())?.bottom ?: 0
                    if (view == null || legacyInsets == null || nav <= 0 || legacyInsets.bottom != nav ||
                        insets?.isVisible(WindowInsetsCompat.Type.ime()) == true ||
                        !ImmersiveNavigationHooks.hasScopedOwnerKeepingInsets(view)
                    ) {
                        chain.proceed()
                    } else {
                        chain.proceed(arrayOf(Rect(legacyInsets).apply { bottom = 0 }))
                    }
                }
            ImmersiveNavigationHooks.install(module)
        }.onFailure { HookModuleLogger.log(module, Log.WARN, TAG, "Chat appearance unavailable", it) }
    }

    private class Session(
        val root: View,
        private val activity: Activity,
        private val titleEnabled: Boolean,
        private val composerEnabled: Boolean,
        private val material: WeChatChatMaterial,
        private val module: XposedModule,
    ) : View.OnAttachStateChangeListener, ViewTreeObserver.OnPreDrawListener {
        private val decor = activity.window.decorView
        private val window = ImmersiveNavigationHooks.WindowLease(activity, false)
        private val embedded = activity.javaClass.name == WeChatNavigation.ACTIVITY
        private val chatId = id("bkb")
        private val titleId = id("cob")
        private val backId = id("actionbar_up_indicator")
        private val titleTextId = id("gp")
        private val footerId = id("k52")
        private val composerId = id("bl9")
        private val footerBodyId = id("bfp")
        private val composerContainerId = id("bl8")
        private val editorBackgroundId = id("d9e")
        private val chatContentId = id("bki")
        private val recyclerId = id("bp0")
        private var edge: ChatEdge? = null
        private var list: ChatListOverlap? = null
        private var footerInset: ChatFooterInset? = null
        private var lifecycle: InjectedLifecycleOwner? = null
        private var observer: ViewTreeObserver? = null
        private var title: BoundSurface? = null
        private var composer: BoundSurface? = null
        private var nextLookupAt = 0L
        private val windowLocation = IntArray(2)
        private val scrollLocation = IntArray(2)

        val isChat: Boolean
            get() = find(root, chatId)?.javaClass?.name == CHAT_LAYOUT &&
                find(root, footerId)?.javaClass?.name == FOOTER

        private fun id(name: String) = root.resources.getIdentifier(name, "id", WeChatNavigation.PACKAGE)

        fun start() {
            root.addOnAttachStateChangeListener(this)
            if (root.isAttachedToWindow) onViewAttachedToWindow(root)
        }

        override fun onViewAttachedToWindow(view: View) {
            if (observer != null) return
            observer = root.viewTreeObserver.also { it.addOnPreDrawListener(this) }
            nextLookupAt = 0L
        }

        override fun onViewDetachedFromWindow(view: View) = stop()

        fun close() {
            root.removeOnAttachStateChangeListener(this)
            stop()
        }

        private fun stop() {
            observer?.takeIf { it.isAlive }?.removeOnPreDrawListener(this)
            observer = null
            restoreSurfaces()
            lifecycle?.destroy()
            lifecycle = null
        }

        private fun restoreSurfaces() {
            title?.restore()
            composer?.restore()
            title = null
            composer = null
            list?.restore()
            list = null
            footerInset?.update(0)
            footerInset = null
            edge?.restore()
            edge = null
            window.release()
        }

        override fun onPreDraw(): Boolean {
            try {
                update()
            } catch (error: Exception) {
                HookModuleLogger.log(module, Log.WARN, TAG, "Restoring native chat appearance", error)
                close()
            }
            return true
        }

        private fun update() {
            if (!root.isShown) {
                restoreSurfaces()
                nextLookupAt = 0L
                return
            }
            val now = SystemClock.uptimeMillis()
            val refresh = now >= nextLookupAt
            if (refresh) {
                nextLookupAt = now + 120L
                val source = find(root, chatContentId)?.takeIf { it.javaClass.name == CHAT_CONTENT }
                if (source == null) {
                    restoreSurfaces()
                    return
                }
                if (titleEnabled) {
                    val titleView = find(root, titleId) ?: if (embedded) null else find(decor, titleId)
                    val target = titleView?.takeIf {
                        find(it, backId) != null && find(it, titleTextId) != null
                    }
                    if (title?.view !== target || title?.source !== source) {
                        title?.restore()
                        title = target?.let {
                            val chrome = generateSequence(it.parent as? View) { view -> view.parent as? View }
                                .take(5).toList()
                            val container = chrome.indexOfFirst { view -> view.javaClass.name == ACTION_BAR }
                            bindSurface(it, source, if (container >= 0) chrome.take(container + 1) else emptyList(), 3)
                        }
                    }
                }
                if (composerEnabled) {
                    val footer = find(root, footerId)?.takeIf { it.javaClass.name == FOOTER }
                    if (footerInset?.view !== footer) {
                        footerInset?.update(0)
                        footerInset = footer?.let(::ChatFooterInset)
                    }
                    val row = footer?.let { find(it, composerId) }
                    if (composer?.view !== row || composer?.source !== source) {
                        composer?.restore()
                        composer = if (footer != null && row != null) {
                            bindSurface(row, source, listOfNotNull(
                                footer, find(footer, composerContainerId), find(footer, footerBodyId),
                                row.parent as? View, find(row, editorBackgroundId),
                            ), 2)
                        } else null
                    }
                }
                val wrapper = generateSequence(root.parent as? View) { it.parent as? View }
                    .firstOrNull { it.javaClass.name == EDGE_WRAPPER }
                if (edge?.view !== wrapper) {
                    edge?.restore()
                    edge = wrapper?.let { runCatching { ChatEdge(it) }.getOrNull() }
                }
                val recycler = find(source, recyclerId)
                if (list?.recycler !== recycler || list?.source !== source) {
                    list?.restore()
                    list = recycler?.let { ChatListOverlap(source, it) }
                }
            }
            title?.update()
            composer?.update()
            if (title?.active == true || composer?.active == true) {
                if (refresh) window.apply()
                val insets = ViewCompat.getRootWindowInsets(decor)
                val navBottom = insets?.getInsets(WindowInsetsCompat.Type.navigationBars())?.bottom ?: 0
                val imeVisible = insets?.isVisible(WindowInsetsCompat.Type.ime()) == true
                edge?.update(navBottom)
                val row = composer?.takeIf { it.active }?.view
                val footer = footerInset
                val scroll = footer?.view?.parent as? View
                var clearance = 0
                if (row != null && scroll != null && navBottom > 0 && !imeVisible) {
                    decor.getLocationInWindow(windowLocation)
                    scroll.getLocationInWindow(scrollLocation)
                    val navTop = windowLocation[1] + decor.height - navBottom
                    clearance = (scrollLocation[1] + scroll.height - navTop).coerceIn(0, navBottom)
                }
                footer?.update(clearance)
                list?.update(row, clearance)
            } else {
                list?.update(null, 0)
                footerInset?.update(0)
                edge?.restore()
                window.release()
            }
        }

        private fun bindSurface(view: View, source: View, chrome: List<View>, inset: Int): BoundSurface? {
            val host = decor as? FrameLayout ?: return null
            val owner = lifecycle ?: InjectedLifecycleOwner.create(activity).also { lifecycle = it }
            return BoundSurface(view, source, chrome, inset, host, owner, material)
        }
    }

    private class ChatFooterInset(val view: View) {
        private var original = 0
        private var applied: Int? = null

        fun update(clearance: Int) {
            val params = view.layoutParams as? LinearLayout.LayoutParams ?: return
            if (params.bottomMargin != applied) original = params.bottomMargin
            val next = original + clearance
            if (params.bottomMargin != next) {
                params.bottomMargin = next
                view.layoutParams = params
            }
            applied = if (clearance > 0) next else null
        }
    }

    private class ChatEdge(val view: View) {
        private val getter = view.javaClass.getMethod("getNavigationBarBackgroundColor")
        private val setter = view.javaClass.getMethod("setNavigationBarBackgroundColor", Int::class.javaPrimitiveType)
        private var oldColor: Int? = null
        private var oldPadding = 0

        fun update(inset: Int) {
            val color = getter.invoke(view) as Int
            if (color != Color.TRANSPARENT) {
                oldColor = color
                setter.invoke(view, Color.TRANSPARENT)
                view.invalidate()
            }
            if (inset > 0 && view.paddingBottom == inset) {
                oldPadding = inset
                setBottomPadding(view, 0)
            }
        }

        fun restore() {
            oldColor?.let {
                if (getter.invoke(view) == Color.TRANSPARENT) setter.invoke(view, it)
                view.invalidate()
            }
            oldColor = null
            if (oldPadding > 0 && view.paddingBottom == 0) setBottomPadding(view, oldPadding)
            oldPadding = 0
        }
    }

    private class ChatListOverlap(val source: View, val recycler: View) {
        private var hostMargin: Int? = null
        private var appliedMargin: Int? = null
        private var hostPadding: Int? = null
        private var appliedPadding: Int? = null

        fun update(row: View?, clearance: Int) {
            val params = source.layoutParams as? LinearLayout.LayoutParams
            if (row == null || params == null || params.weight <= 0f ||
                generateSequence(row.parent as? View) { it.parent as? View }.none { it === source.parent }
            ) {
                restore()
                return
            }
            // A negative margin after the weighted list extends it underneath the composer
            // while the footer stays in its native slot. Bottom padding remains scrollable.
            val overlap = row.height + clearance
            if (params.bottomMargin != appliedMargin) hostMargin = params.bottomMargin
            if (recycler.paddingBottom != appliedPadding) hostPadding = recycler.paddingBottom
            val margin = (hostMargin ?: 0) - overlap
            val padding = (hostPadding ?: 0) + overlap
            if (params.bottomMargin != margin) {
                params.bottomMargin = margin
                source.layoutParams = params
            }
            if (recycler.paddingBottom != padding) setBottomPadding(recycler, padding)
            appliedMargin = margin
            appliedPadding = padding
        }

        fun restore() {
            val params = source.layoutParams as? LinearLayout.LayoutParams
            val margin = hostMargin
            if (margin != null && params != null && params.bottomMargin == appliedMargin) {
                params.bottomMargin = margin
                source.layoutParams = params
            }
            val padding = hostPadding
            if (padding != null && recycler.paddingBottom == appliedPadding) setBottomPadding(recycler, padding)
            hostMargin = null
            appliedMargin = null
            hostPadding = null
            appliedPadding = null
        }
    }

    private fun setBottomPadding(view: View, padding: Int) {
        view.setPadding(view.paddingLeft, view.paddingTop, view.paddingRight, padding)
    }

    private class BoundSurface(
        val view: View,
        val source: View,
        chrome: List<View>,
        inset: Int,
        host: FrameLayout,
        owner: InjectedLifecycleOwner,
        material: WeChatChatMaterial,
    ) {
        private val backgrounds = chrome.distinct().filter { it !== view }.map(::BackgroundState)
        private val target = BackgroundState(view)
        private val density = view.resources.displayMetrics.density
        private val gap = (inset * density).roundToInt()
        private val side = (12 * density).roundToInt()
        private val framePosition = IntArray(2)
        private val targetPosition = IntArray(2)
        private val refresh = mutableIntStateOf(0)
        private val sourceObserver = source.viewTreeObserver
        private val scrollListener = ViewTreeObserver.OnScrollChangedListener {
            refresh.intValue++
            if (active) view.invalidate()
        }
        private val compose = ComposeView(view.context).apply {
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            owner.attachTo(this)
            setContent { material.Surface(source, refresh) }
        }
        // Let Compose keep its window coordinates and lifecycle. The native background draws the
        // material before native controls, with no overlay above touch or accessibility targets.
        private val frame = object : FrameLayout(view.context) {
            override fun dispatchDraw(canvas: Canvas) = Unit
            override fun dispatchTouchEvent(ev: MotionEvent): Boolean = false
            override fun onDescendantInvalidated(child: View, target: View) {
                super.onDescendantInvalidated(child, target)
                if (active) view.invalidate()
            }
        }.apply {
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            addView(compose, FrameLayout.LayoutParams(-1, -1))
            host.addView(this, FrameLayout.LayoutParams(1, 1))
        }
        private val drawable = object : Drawable() {
            override fun draw(canvas: Canvas) {
                val count = canvas.save()
                try {
                    canvas.translate(side.toFloat(), gap.toFloat())
                    compose.draw(canvas)
                } finally {
                    canvas.restoreToCount(count)
                }
            }
            override fun setAlpha(alpha: Int) = Unit
            override fun setColorFilter(colorFilter: ColorFilter?) = Unit
            @Suppress("OVERRIDE_DEPRECATION")
            override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
        }
        var active = false
            private set

        init {
            sourceObserver.addOnScrollChangedListener(scrollListener)
        }

        fun update() {
            val width = view.width - side * 2
            val height = view.height - gap * 2
            if (!view.isShown || !source.isShown || width <= 0 || height <= 0) {
                active = false
                backgrounds.forEach(BackgroundState::restore)
                target.restore()
                return
            }
            view.getLocationInWindow(targetPosition)
            (frame.parent as? View)?.getLocationInWindow(framePosition)
            val x = targetPosition[0] - framePosition[0] + side
            val y = targetPosition[1] - framePosition[1] + gap
            if (frame.translationX != x.toFloat()) frame.translationX = x.toFloat()
            if (frame.translationY != y.toFloat()) frame.translationY = y.toFloat()
            val params = frame.layoutParams
            if (params.width != width || params.height != height) {
                params.width = width
                params.height = height
                frame.layoutParams = params
                return
            }
            if (compose.width != width || compose.height != height) return
            active = true
            backgrounds.forEach(BackgroundState::clearBackground)
            target.apply(drawable, side)
            if (source.isDirty) {
                refresh.intValue++
                view.invalidate()
            }
        }

        fun restore() {
            active = false
            target.restore()
            backgrounds.forEach(BackgroundState::restore)
            if (sourceObserver.isAlive) sourceObserver.removeOnScrollChangedListener(scrollListener)
            compose.disposeComposition()
            (frame.parent as? ViewGroup)?.removeView(frame)
        }
    }

    /** Restore only values still owned by the module, including padding changed by setBackground. */
    private class BackgroundState(private val view: View) {
        private val transparent = ColorDrawable(Color.TRANSPARENT)
        private var previous: Drawable? = null
        private var applied: Drawable? = null
        private var originalPadding = padding()
        private var appliedPadding: Padding? = null

        fun clearBackground() = apply(transparent)

        fun apply(background: Drawable, horizontalInset: Int = 0) {
            val current = padding()
            val backgroundChanged = view.background !== applied
            if (applied == null || backgroundChanged) previous = view.background
            if (appliedPadding != current) originalPadding = current
            if (view.background !== background) view.background = background
            applied = background
            val next = originalPadding.copy(left = originalPadding.left + horizontalInset,
                right = originalPadding.right + horizontalInset)
            if (padding() != next) next.writeTo(view)
            appliedPadding = next
        }

        fun restore() {
            val owned = applied ?: return
            val current = padding()
            if (view.background === owned) view.background = previous
            val restored = if (current == appliedPadding) originalPadding else current
            if (padding() != restored) restored.writeTo(view)
            applied = null
            appliedPadding = null
            previous = null
        }

        private fun padding() = Padding(view.paddingLeft, view.paddingTop, view.paddingRight, view.paddingBottom)
    }

    private data class Padding(val left: Int, val top: Int, val right: Int, val bottom: Int) {
        fun writeTo(view: View) = view.setPadding(left, top, right, bottom)
    }

    private fun find(root: View, id: Int): View? = if (id == 0) null else root.findViewById(id)
}
