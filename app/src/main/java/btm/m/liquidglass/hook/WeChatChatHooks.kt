package btm.m.liquidglass.hook

import android.app.Activity
import android.content.SharedPreferences
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Outline
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.SystemClock
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.RelativeLayout
import android.widget.TextView
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.ComposeView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import btm.m.os4.systemuihook.HookModuleLogger
import btm.m.os4.systemuihook.HyperOsBackdropMaterial
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import java.lang.reflect.Method
import java.util.Collections
import java.util.IdentityHashMap
import java.util.WeakHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Styles WeChat's native chat screen:
 * - Full-bleed immersive status bar + HyperOS progressive top blur
 * - Floating Liquid Glass back pill & circular `...` button + optional centered avatar & username pill
 * - Three-part floating Liquid Glass composer ([44dp voice circle] [44dp input+emoji pill] [44dp + circle])
 *   with zero abnormal bottom lifting
 * - Luminous rounded frosted glass long-press message popup menu
 *
 * Uses at most TWO shared ComposeViews (one for header, one for composer) so each bar records
 * ChattingContent at most once per frame, preventing memory spikes, ANRs, and crashes.
 */
internal object WeChatChatHooks {
    private const val TAG = "WeChatChat"
    private const val FRAGMENT = "com.tencent.mm.ui.chatting.ChattingUIFragment"
    private const val FOOTER = "com.tencent.mm.pluginsdk.ui.chat.ChatFooter"
    private const val CHAT_LAYOUT = "com.tencent.mm.pluginsdk.ui.chat.ChattingUILayout"
    private const val ACTION_BAR = "androidx.appcompat.widget.ActionBarContainer"
    private const val CHAT_CONTENT = "com.tencent.mm.pluginsdk.ui.chat.ChattingContent"
    private const val EDGE_WRAPPER = "com.tencent.mm.ui.widget.EdgeToEdgeWrapperLayout"
    private const val AVATAR_HELPER = "com.tencent.mm.pluginsdk.ui.u"
    private val activities = setOf(
        WeChatNavigation.ACTIVITY,
        "com.tencent.mm.ui.chatting.ChattingUI",
        "com.tencent.mm.ui.chatting.variants.ChattingMainUI",
    )
    private val sessions = WeakHashMap<Any, Session>()
    private val hookedFragments = Collections.newSetFromMap(IdentityHashMap<Class<*>, Boolean>())
    private val hookedChatLayouts = Collections.newSetFromMap(IdentityHashMap<Class<*>, Boolean>())
    private val popupHookInstalled = AtomicBoolean(false)

    // Cached HyperOS hardware progressive top blur methods on android.view.View.
    private val miBlurMethods: MiBlurApi? by lazy { MiBlurApi.resolve() }

    private class MiBlurApi(
        val setMode: Method,
        val setViewMode: Method,
        val setType: Method,
        val setGradient: Method?,
    ) {
        fun applyProgressiveTop(view: View, radiusPx: Float, heightPx: Int) {
            val gradient = setGradient ?: return
            runCatching {
                setMode.invoke(view, 1)
                setViewMode.invoke(view, 1)
                setType.invoke(view, 2)
                gradient.invoke(view, floatArrayOf(0f, 0f, radiusPx, 0f, heightPx.toFloat(), 0f), 1)
            }
        }

        fun clear(view: View) {
            runCatching {
                setMode.invoke(view, 0)
                setViewMode.invoke(view, 0)
            }
        }

        companion object {
            fun resolve(): MiBlurApi? = runCatching {
                val cls = View::class.java
                val setMode = cls.getMethod("setMiBackgroundBlurMode", Int::class.javaPrimitiveType)
                val setViewMode = cls.getMethod("setMiViewBlurMode", Int::class.javaPrimitiveType)
                val setType = cls.getMethod("setMiBackgroundBlurType", Int::class.javaPrimitiveType)
                val setGradient = runCatching {
                    cls.getMethod("setBackgroundGradientBlurParams", FloatArray::class.java, Int::class.javaPrimitiveType)
                }.getOrNull()
                MiBlurApi(setMode, setViewMode, setType, setGradient)
            }.getOrNull()
        }
    }

    fun install(module: XposedModule, loader: ClassLoader, prefs: SharedPreferences) {
        val title = WeChatChatSettings.enabled(prefs, WeChatChatSettings.Surface.TITLE)
        val avatar = WeChatChatSettings.enabled(prefs, WeChatChatSettings.Surface.TITLE_AVATAR)
        val composer = WeChatChatSettings.enabled(prefs, WeChatChatSettings.Surface.COMPOSER)
        if (!title && !composer) return
        val material = WeChatChatMaterial(prefs)
        ImmersiveNavigationHooks.install(module)
        installPopupMenuHook(module, material)
        WeChatClassLoader.onActiveClassLoader(module, loader) { activeLoader ->
            installForLoader(module, activeLoader, title, avatar, composer, material)
        }
    }

    private fun installPopupMenuHook(module: XposedModule, material: WeChatChatMaterial) {
        if (!popupHookInstalled.compareAndSet(false, true)) return
        runCatching {
            val showAtLocation = PopupWindow::class.java.getDeclaredMethod(
                "showAtLocation",
                View::class.java,
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
            )
            module.hook(showAtLocation)
                .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                .setId("wechat-chat:popup-menu")
                .intercept { chain ->
                    val popup = chain.thisObject as? PopupWindow
                    val anchor = chain.getArg(0) as? View
                    if (popup != null && anchor != null && anchor.context.packageName == WeChatNavigation.PACKAGE) {
                        runCatching { styleMessageContextPopup(popup, material) }
                    }
                    chain.proceed()
                }
        }.onFailure {
            popupHookInstalled.set(false)
            HookModuleLogger.log(module, Log.WARN, TAG, "Popup menu hook unavailable", it)
        }
    }

    private fun styleMessageContextPopup(popup: PopupWindow, material: WeChatChatMaterial) {
        val content = popup.contentView ?: return
        val res = content.resources
        fun resId(name: String) = res.getIdentifier(name, "id", WeChatNavigation.PACKAGE)
        val cardId = resId("kz_")
        val row1Id = resId("jh3")
        if (cardId == 0 || row1Id == 0) return
        val card = content.findViewById<ViewGroup>(cardId) ?: return
        val row1 = card.findViewById<ViewGroup>(row1Id) ?: return
        val row2 = card.findViewById<ViewGroup>(resId("jh5"))
        val row3 = card.findViewById<ViewGroup>(resId("vb5"))

        // Hide dark speech-bubble arrows and horizontal row dividers to match the clean iOS 26 card.
        content.findViewById<View>(resId("co5"))?.visibility = View.GONE
        content.findViewById<View>(resId("co6"))?.visibility = View.GONE
        card.findViewById<View>(resId("jgn"))?.visibility = View.GONE
        card.findViewById<View>(resId("vb4"))?.visibility = View.GONE

        val density = res.displayMetrics.density
        val dark = material.isDark(res.configuration)
        val cornerPx = 26f * density

        // Pad the outer popup wrapper so the card's soft drop shadow and rounded corners never clip.
        val shadowMargin = (14f * density).roundToInt()
        if (content is ViewGroup) {
            content.clipChildren = false
            content.clipToPadding = false
            content.background = ColorDrawable(Color.TRANSPARENT)
            content.setPadding(shadowMargin, shadowMargin, shadowMargin, shadowMargin)
        }

        val bg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = cornerPx
            setColor(if (dark) 0xE026262A.toInt() else 0xECFFFFFF.toInt())
            setStroke((1f * density).roundToInt().coerceAtLeast(1), if (dark) 0x26FFFFFF else 0xD8FFFFFF.toInt())
        }
        card.background = bg
        card.clipToOutline = true
        card.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setRoundRect(0, 0, view.width, view.height, cornerPx)
            }
        }
        card.elevation = 14f * density
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            card.outlineAmbientShadowColor = if (dark) 0x44000000 else 0x1F000000
            card.outlineSpotShadowColor = if (dark) 0x66000000 else 0x2C000000
        }
        val padH = (12f * density).roundToInt()
        val padV = (6f * density).roundToInt()
        card.setPadding(padH, padV, padH, padV)

        // Apply HyperOS pass-window frosted blur (respects clipToOutline rounded rect without square bleed).
        runCatching {
            HyperOsBackdropMaterial.apply(
                view = card,
                opacity = if (dark) 72 else 82,
                blurRadius = 60,
                color = if (dark) 0xFF222226.toInt() else 0xFFFFFFFF.toInt(),
                showHighlight = true,
            )
        }

        val iconId = resId("h5n")
        val labelId = resId("obc")
        val subLabelId = resId("nrk")
        val fgColor = if (dark) 0xF2FFFFFF.toInt() else 0xE61C1C1E.toInt()
        val subColor = if (dark) 0x99FFFFFF.toInt() else 0x801C1C1E.toInt()
        for (row in listOfNotNull(row1, row2, row3)) {
            for (i in 0 until row.childCount) {
                val item = row.getChildAt(i)
                item.background = ColorDrawable(Color.TRANSPARENT)
                if (labelId != 0) {
                    (item.findViewById<View>(labelId) as? TextView)?.setTextColor(fgColor)
                }
                if (subLabelId != 0) {
                    (item.findViewById<View>(subLabelId) as? TextView)?.setTextColor(subColor)
                }
                if (iconId != 0) {
                    val icon = item.findViewById<View>(iconId)
                    if (icon != null) {
                        val setIconColor = runCatching {
                            icon.javaClass.getMethod("setIconColor", Int::class.javaPrimitiveType)
                        }.getOrNull()
                        if (setIconColor != null) {
                            runCatching { setIconColor.invoke(icon, fgColor) }
                        } else if (icon is ImageView) {
                            icon.setColorFilter(fgColor, PorterDuff.Mode.SRC_ATOP)
                        }
                    }
                }
            }
        }
        popup.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        popup.elevation = 0f
    }

    private fun installForLoader(
        module: XposedModule,
        loader: ClassLoader,
        title: Boolean,
        avatar: Boolean,
        composer: Boolean,
        material: WeChatChatMaterial,
    ) {
        runCatching {
            val fragment = Class.forName(FRAGMENT, false, loader)
            val hookFragment = synchronized(hookedFragments) { hookedFragments.add(fragment) }
            if (hookFragment) {
                val idSuffix = if (synchronized(hookedFragments) { hookedFragments.size } == 1) "" else ":${System.identityHashCode(fragment)}"
                val activityGetter = fragment.getMethod("getActivity")
                val contentGetter = fragment.getMethod("getContentView")
                val stringExtraGetter = runCatching {
                    fragment.getMethod("getStringExtra", String::class.java)
                }.getOrNull()
                val content = fragment.getDeclaredMethod("dealContentView", View::class.java)
                val enter = runCatching { fragment.getDeclaredMethod("Z0") }
                    .onFailure { HookModuleLogger.log(module, Log.WARN, TAG, "Chat enter hook Z0 unavailable", it) }
                    .getOrNull()
                val exit = runCatching { fragment.getDeclaredMethod("c1") }
                    .onFailure { HookModuleLogger.log(module, Log.WARN, TAG, "Chat exit hook c1 unavailable", it) }
                    .getOrNull()

                fun bind(owner: Any, root: View) {
                    if (owner.javaClass != fragment) return
                    val activity = activityGetter.invoke(owner) as? Activity ?: return
                    if (activity.javaClass.name !in activities) return
                    val talker = runCatching {
                        stringExtraGetter?.invoke(owner, "Chat_User") as? String
                    }.getOrNull()?.takeIf { it.isNotBlank() }
                        ?: activity.intent?.getStringExtra("Chat_User")?.takeIf { it.isNotBlank() }
                    val existing = sessions[owner]
                    if (existing?.root === root) {
                        existing.updateTalker(talker)
                        return
                    }
                    val session = Session(root, activity, title, avatar, composer, material, module, loader, talker)
                    if (!session.isChat) return
                    sessions.remove(owner)?.close()
                    sessions[owner] = session
                    session.start()
                }

                module.hook(content).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .setId("wechat-chat:content$idSuffix").intercept { chain ->
                        val result = chain.proceed()
                        val owner = chain.thisObject
                        val root = chain.getArg(0) as? View
                        if (owner != null && root != null) bind(owner, root)
                        result
                    }
                enter?.let { method ->
                    module.hook(method).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .setId("wechat-chat:enter$idSuffix").intercept { chain ->
                            val result = chain.proceed()
                            val owner = chain.thisObject
                            val root = owner?.let { contentGetter.invoke(it) } as? View
                            if (owner != null && root != null) bind(owner, root)
                            result
                        }
                }
                exit?.let { method ->
                    module.hook(method).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .setId("wechat-chat:exit$idSuffix").intercept { chain ->
                            val result = chain.proceed()
                            chain.thisObject?.let { sessions.remove(it)?.close() }
                            result
                        }
                }
            }
            val chatLayout = Class.forName(CHAT_LAYOUT, false, loader)
            val hookLayout = synchronized(hookedChatLayouts) { hookedChatLayouts.add(chatLayout) }
            if (hookLayout) {
                val idSuffix = if (synchronized(hookedChatLayouts) { hookedChatLayouts.size } == 1) "" else ":${System.identityHashCode(chatLayout)}"
                val fitSystemWindows = chatLayout.getDeclaredMethod("fitSystemWindows", Rect::class.java)
                module.hook(fitSystemWindows).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .setId("wechat-chat:legacy-insets$idSuffix").intercept { chain ->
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
            }
        }.onFailure { HookModuleLogger.log(module, Log.WARN, TAG, "Chat appearance unavailable", it) }
    }

    private class Session(
        val root: View,
        private val activity: Activity,
        private val titleEnabled: Boolean,
        private val avatarEnabled: Boolean,
        private val composerEnabled: Boolean,
        private val material: WeChatChatMaterial,
        private val module: XposedModule,
        private val loader: ClassLoader,
        private var talker: String?,
    ) : View.OnAttachStateChangeListener, ViewTreeObserver.OnPreDrawListener {
        private val decor = activity.window.decorView
        private val window = ImmersiveNavigationHooks.WindowLease(activity, false)
        private val statusBarLease = ChatStatusBarLease(activity)
        private val embedded = activity.javaClass.name == WeChatNavigation.ACTIVITY
        private val chatId = id("bkb")
        private val bodyFrameId = id("bqh")
        private val titleId = id("cob")
        private val backId = id("actionbar_up_indicator")
        private val backArrowId = id("a4p")
        private val unreadId = id("osp")
        private val titleGroupId = id("gp")
        private val titleRowId = id("obq")
        private val titleTextId = id("obn")
        private val moreGroupId = id("coz")
        private val moreIconId = id("h5n")
        private val footerId = id("k52")
        private val composerId = id("bl9")
        private val composerInnerRowId = id("qhl")
        private val composerInputGroupId = id("uus")
        private val composerInputWrapId = id("o44")
        private val composerEditTextId = id("bkk")
        private val composerVoiceBtnId = id("bpe")
        private val composerEmojiBtnId = id("bqr")
        private val composerPlusWrapId = id("svz")
        private val composerPlusBtnId = id("bjz")
        private val composerSendBtnId = id("bql")
        private val composerVoiceHoldId = id("p6x")
        private val footerBodyId = id("bfp")
        private val composerContainerId = id("bl8")
        private val composerSupId = id("sup")
        private val footerBottomId = id("bkc")
        private val editorBackgroundId = id("d9e")
        private val chatContentId = id("bki")
        private val recyclerId = id("bp0")
        private val listViewId = id("bm6")
        private var edge: ChatEdge? = null
        private var headerOverlap: ChatHeaderOverlap? = null
        private var composerOverlap: ChatComposerOverlap? = null
        private var lifecycle: InjectedLifecycleOwner? = null
        private var observer: ViewTreeObserver? = null
        private var headerController: ChatHeaderController? = null
        private var composerController: ChatComposerController? = null
        private var nextLookupAt = 0L
        private val windowLocation = IntArray(2)

        val isChat: Boolean
            get() = find(root, chatId)?.javaClass?.name == CHAT_LAYOUT &&
                find(root, footerId)?.javaClass?.name == FOOTER

        private fun id(name: String) = root.resources.getIdentifier(name, "id", WeChatNavigation.PACKAGE)

        fun updateTalker(newTalker: String?) {
            if (!newTalker.isNullOrBlank()) {
                talker = newTalker
                headerController?.updateTalker(newTalker)
            }
        }

        fun start() {
            root.addOnAttachStateChangeListener(this)
            if (root.isAttachedToWindow) onViewAttachedToWindow(root)
        }

        override fun onViewAttachedToWindow(view: View) {
            if (observer != null) return
            val vto = root.viewTreeObserver
            if (vto.isAlive) {
                observer = vto.also { it.addOnPreDrawListener(this) }
                nextLookupAt = 0L
            }
        }

        override fun onViewDetachedFromWindow(view: View) = stop()

        fun close() {
            root.removeOnAttachStateChangeListener(this)
            stop()
        }

        private fun stop() {
            runCatching { observer?.takeIf { it.isAlive }?.removeOnPreDrawListener(this) }
            observer = null
            restoreSurfaces()
            runCatching { lifecycle?.destroy() }
            lifecycle = null
        }

        private fun restoreSurfaces() {
            runCatching { headerController?.restore() }
            headerController = null
            runCatching { composerController?.restore() }
            composerController = null
            runCatching { headerOverlap?.restore() }
            headerOverlap = null
            runCatching { composerOverlap?.restore() }
            composerOverlap = null
            runCatching { edge?.restore() }
            edge = null
            runCatching { statusBarLease.restore() }
            runCatching { window.release() }
        }

        override fun onPreDraw(): Boolean {
            try {
                update()
            } catch (error: Throwable) {
                HookModuleLogger.log(module, Log.WARN, TAG, "Restoring native chat appearance", error)
                close()
            }
            return true
        }

        private fun update() {
            if (!root.isShown || !root.isAttachedToWindow) {
                restoreSurfaces()
                nextLookupAt = 0L
                return
            }
            val now = SystemClock.uptimeMillis()
            val refresh = now >= nextLookupAt
            val density = root.resources.displayMetrics.density
            if (refresh) {
                nextLookupAt = now + 120L
                val source = find(root, chatContentId)?.takeIf { it.javaClass.name == CHAT_CONTENT }
                if (source == null) {
                    restoreSurfaces()
                    return
                }
                val chatRoot = find(root, chatId)
                val listTarget = find(source, recyclerId) ?: find(source, listViewId)
                if (titleEnabled) {
                    val titleView = find(root, titleId) ?: if (embedded) null else find(decor, titleId)
                    val target = titleView?.takeIf {
                        find(it, backId) != null && find(it, titleGroupId) != null
                    }
                    if (headerController?.titleView !== target || headerController?.source !== source) {
                        headerController?.restore()
                        headerController = target?.let {
                            val host = decor as? FrameLayout ?: return@let null
                            val owner = lifecycle ?: InjectedLifecycleOwner.create(activity).also { l -> lifecycle = l }
                            ChatHeaderController(
                                titleView = it,
                                source = source,
                                backView = find(it, backId),
                                backArrow = find(it, backArrowId),
                                unreadBadge = find(it, unreadId),
                                titleGroup = find(it, titleGroupId) as? ViewGroup,
                                titleRow = find(it, titleRowId),
                                titleText = find(it, titleTextId) as? TextView,
                                moreView = find(it, moreGroupId),
                                moreIconId = moreIconId,
                                avatarEnabled = avatarEnabled,
                                talker = talker,
                                loader = loader,
                                host = host,
                                owner = owner,
                                material = material,
                            )
                        }
                    }
                    val bodyFrame = find(root, bodyFrameId)
                    val actionBar = headerController?.actionBarContainer
                    if (headerOverlap?.chatRoot !== chatRoot || headerOverlap?.bodyFrame !== bodyFrame ||
                        headerOverlap?.listView !== listTarget || headerOverlap?.actionBar !== actionBar
                    ) {
                        headerOverlap?.restore()
                        headerOverlap = if (chatRoot != null && bodyFrame != null && listTarget != null && actionBar != null) {
                            ChatHeaderOverlap(chatRoot, bodyFrame, listTarget, actionBar)
                        } else null
                    }
                }
                if (composerEnabled) {
                    val footer = find(root, footerId)?.takeIf { it.javaClass.name == FOOTER }
                    val sup = footer?.let { find(it, composerSupId) }
                    val bl8 = footer?.let { find(it, composerContainerId) as? ViewGroup }
                    val footerBottom = footer?.let { find(it, footerBottomId) }
                    val row = footer?.let { find(it, composerId) }
                    if (composerController?.row !== row || composerController?.source !== source) {
                        composerController?.restore()
                        composerController = if (footer != null && row != null) {
                            val host = decor as? FrameLayout ?: return
                            val owner = lifecycle ?: InjectedLifecycleOwner.create(activity).also { l -> lifecycle = l }
                            val chrome = listOfNotNull(
                                footer,
                                bl8,
                                find(footer, footerBodyId),
                                sup,
                                row.parent as? View,
                                find(row, editorBackgroundId),
                                find(row, composerVoiceHoldId),
                            )
                            ChatComposerController(
                                row = row,
                                qhl = find(row, composerInnerRowId) as? LinearLayout,
                                voiceBtn = find(row, composerVoiceBtnId),
                                inputGroup = find(row, composerInputGroupId),
                                inputWrap = find(row, composerInputWrapId),
                                editorBox = find(row, editorBackgroundId),
                                editText = find(row, composerEditTextId),
                                voiceHoldBtn = find(row, composerVoiceHoldId),
                                emojiBtn = find(row, composerEmojiBtnId),
                                plusWrap = find(row, composerPlusWrapId),
                                plusBtn = find(row, composerPlusBtnId),
                                sendButton = find(row, composerSendBtnId),
                                source = source,
                                chrome = chrome,
                                host = host,
                                owner = owner,
                                material = material,
                            )
                        } else null
                    }
                    if (composerOverlap?.footer !== footer || composerOverlap?.recycler !== listTarget) {
                        composerOverlap?.restore()
                        composerOverlap = if (footer != null && sup != null && listTarget != null) {
                            ChatComposerOverlap(footer, bl8, sup, footerBottom, listTarget)
                        } else null
                    }
                }
                val wrapper = generateSequence(root.parent as? View) { it.parent as? View }
                    .firstOrNull { it.javaClass.name == EDGE_WRAPPER }
                if (edge?.view !== wrapper) {
                    edge?.restore()
                    edge = wrapper?.let { runCatching { ChatEdge(it) }.getOrNull() }
                }
            }

            val insets = ViewCompat.getRootWindowInsets(decor)
            val statusTop = insets?.getInsets(WindowInsetsCompat.Type.statusBars())?.top ?: 0
            val navBottom = insets?.getInsets(WindowInsetsCompat.Type.navigationBars())?.bottom ?: 0
            val imeVisible = insets?.isVisible(WindowInsetsCompat.Type.ime()) == true
            val dark = material.isDark(root.resources.configuration)

            headerController?.update(statusTop)
            composerController?.update()

            val headerActive = headerController?.active == true
            val composerActive = composerController?.active == true

            if (headerActive) {
                statusBarLease.apply(dark)
                headerOverlap?.update(statusTop)
            } else {
                statusBarLease.restore()
                headerOverlap?.restore()
            }

            if (headerActive || composerActive) {
                if (refresh) window.apply()
                edge?.update(navBottom)
                val row = composerController?.takeIf { it.active }?.row
                if (row != null) {
                    decor.getLocationInWindow(windowLocation)
                    val decorBottom = windowLocation[1] + decor.height
                    composerOverlap?.update(row, decorBottom, navBottom, imeVisible, density)
                } else {
                    composerOverlap?.restore()
                }
            } else {
                composerOverlap?.restore()
                edge?.restore()
                window.release()
            }
        }
    }

    /** Clears Window statusBarColor and DecorView's opaque statusBarBackground so messages flow under the status bar. */
    private class ChatStatusBarLease(private val activity: Activity) {
        private var acquired = false
        private var oldColor = 0
        private var oldLightStatus = false
        private var statusBgView: View? = null
        private var oldStatusBg: Drawable? = null
        private var oldStatusAlpha = 1f

        @Suppress("DEPRECATION")
        fun apply(dark: Boolean) {
            if (activity.isFinishing || activity.isDestroyed) return
            val w = activity.window
            val decor = w.decorView
            if (!acquired) {
                oldColor = w.statusBarColor
                oldLightStatus = WindowCompat.getInsetsController(w, decor).isAppearanceLightStatusBars
                acquired = true
            }
            if (w.statusBarColor != Color.TRANSPARENT) {
                w.statusBarColor = Color.TRANSPARENT
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                w.isStatusBarContrastEnforced = false
            }
            WindowCompat.getInsetsController(w, decor).isAppearanceLightStatusBars = !dark
            val bgView = decor.findViewById<View>(android.R.id.statusBarBackground)
            if (bgView != null) {
                if (statusBgView !== bgView) {
                    statusBgView = bgView
                    oldStatusBg = bgView.background
                    oldStatusAlpha = bgView.alpha
                }
                if (bgView.alpha != 0f) bgView.alpha = 0f
                if (bgView.background !is ColorDrawable || (bgView.background as ColorDrawable).color != Color.TRANSPARENT) {
                    bgView.setBackgroundColor(Color.TRANSPARENT)
                }
            }
        }

        @Suppress("DEPRECATION")
        fun restore() {
            if (!acquired) return
            acquired = false
            val w = activity.window
            w.statusBarColor = oldColor
            WindowCompat.getInsetsController(w, w.decorView).isAppearanceLightStatusBars = oldLightStatus
            statusBgView?.let { v ->
                v.background = oldStatusBg
                v.alpha = oldStatusAlpha
            }
            statusBgView = null
            oldStatusBg = null
        }
    }

    /**
     * Enables full-bleed scrolling behind BOTH the status bar and ActionBarContainer:
     * - Moves `ChattingUILayout` (`bkb`)'s `paddingTop` (statusBarHeight) onto `ActionBarContainer.topMargin`
     * - Pulls `bqh` upward by `-(statusTop + barHeight)` so `bqh` begins at `y = 0` (top of screen)
     * - Adds matching `paddingTop` to the chat RecyclerView so the top message stays unobstructed.
     */
    private class ChatHeaderOverlap(
        val chatRoot: View,
        val bodyFrame: View,
        val listView: View,
        val actionBar: View,
    ) {
        private var hostRootPaddingTop: Int? = null
        private var hostBarTopMargin: Int? = null
        private var hostBodyTopMargin: Int? = null
        private var appliedBodyTopMargin: Int? = null
        private var hostListPaddingTop: Int? = null
        private var appliedListPaddingTop: Int? = null
        private var originalClipToPadding: Boolean? = null

        fun update(statusTop: Int) {
            if (bodyFrame.parent !== actionBar.parent || bodyFrame.parent !== chatRoot) return
            val barParams = actionBar.layoutParams as? ViewGroup.MarginLayoutParams ?: return
            val bodyParams = bodyFrame.layoutParams as? ViewGroup.MarginLayoutParams ?: return
            val density = actionBar.resources.displayMetrics.density
            val barHeight = actionBar.height
            if (barHeight <= 0 || barHeight > (160f * density).roundToInt()) return

            // Move ChattingUILayout's status bar top padding onto ActionBarContainer's topMargin
            // so `bqh` can start at y = 0 right behind the status bar.
            if (hostRootPaddingTop == null && chatRoot.paddingTop > 0) {
                hostRootPaddingTop = chatRoot.paddingTop
            }
            val effectiveStatus = hostRootPaddingTop ?: statusTop
            if (chatRoot.paddingTop != 0 && hostRootPaddingTop != null) {
                setTopPadding(chatRoot, 0)
            }
            if (hostBarTopMargin == null) hostBarTopMargin = barParams.topMargin
            val targetBarTop = (hostBarTopMargin ?: 0) + effectiveStatus
            if (barParams.topMargin != targetBarTop) {
                barParams.topMargin = targetBarTop
                actionBar.layoutParams = barParams
            }

            val totalOverlap = effectiveStatus + barHeight
            if (bodyParams.topMargin != appliedBodyTopMargin) hostBodyTopMargin = bodyParams.topMargin
            if (listView.paddingTop != appliedListPaddingTop) hostListPaddingTop = listView.paddingTop
            val targetBodyTop = (hostBodyTopMargin ?: 0) - totalOverlap
            val targetListPad = (hostListPaddingTop ?: 0) + totalOverlap
            if (bodyParams.topMargin != targetBodyTop) {
                bodyParams.topMargin = targetBodyTop
                bodyFrame.layoutParams = bodyParams
            }
            if (listView is ViewGroup && originalClipToPadding == null) {
                originalClipToPadding = listView.clipToPadding
                listView.clipToPadding = false
            }
            if (listView.paddingTop != targetListPad) setTopPadding(listView, targetListPad)
            appliedBodyTopMargin = targetBodyTop
            appliedListPaddingTop = targetListPad
        }

        fun restore() {
            hostRootPaddingTop?.let { if (chatRoot.paddingTop == 0) setTopPadding(chatRoot, it) }
            hostBarTopMargin?.let { orig ->
                (actionBar.layoutParams as? ViewGroup.MarginLayoutParams)?.let { lp ->
                    lp.topMargin = orig
                    actionBar.layoutParams = lp
                }
            }
            val bodyParams = bodyFrame.layoutParams as? ViewGroup.MarginLayoutParams
            val origBody = hostBodyTopMargin
            if (origBody != null && bodyParams != null && bodyParams.topMargin == appliedBodyTopMargin) {
                bodyParams.topMargin = origBody
                bodyFrame.layoutParams = bodyParams
            }
            val origPad = hostListPaddingTop
            if (origPad != null && listView.paddingTop == appliedListPaddingTop) {
                setTopPadding(listView, origPad)
            }
            if (listView is ViewGroup) {
                originalClipToPadding?.let { listView.clipToPadding = it }
            }
            hostRootPaddingTop = null
            hostBarTopMargin = null
            hostBodyTopMargin = null
            appliedBodyTopMargin = null
            hostListPaddingTop = null
            appliedListPaddingTop = null
            originalClipToPadding = null
        }
    }

    /**
     * Extends `ChattingContent` behind the floating composer WITHOUT touching `ChatFooter.bottomMargin`
     * (which WeChat owns for its `-400dp` panel animation):
     * - Sets `ChatFooter.topMargin = -rowHeight` so `ChattingContent` fills 100% down to the window bottom
     *   while `ChatFooter` stays pinned at the exact bottom (zero feedback loop, zero abnormal lifting).
     * - Applies a clean, fixed `translationY = -liftPx` on `sup` (~13dp on gesture nav, 0 when IME/panel opens).
     * - Adds `rowHeight + liftPx` to RecyclerView `paddingBottom` so the last message sits cleanly above the composer.
     */
    private class ChatComposerOverlap(
        val footer: View,
        private val bl8: ViewGroup?,
        private val sup: View,
        private val footerBottom: View?,
        val recycler: View,
    ) {
        private var hostFooterTopMargin: Int? = null
        private var appliedFooterTopMargin: Int? = null
        private var hostPaddingBottom: Int? = null
        private var appliedPaddingBottom: Int? = null
        private var originalClipToPadding: Boolean? = null
        private var spacerView: View? = null
        private var originalSpacerHeight: Int? = null
        private val savedClip = mutableListOf<Triple<ViewGroup, Boolean, Boolean>>()
        private val panelLocation = IntArray(2)

        private fun disableClipping(group: ViewGroup?) {
            if (group == null) return
            if (savedClip.none { it.first === group }) {
                savedClip.add(Triple(group, group.clipChildren, group.clipToPadding))
            }
            if (group.clipChildren) group.clipChildren = false
            if (group.clipToPadding) group.clipToPadding = false
        }

        private fun isPanelOpen(decorBottom: Int): Boolean {
            val panel = footerBottom ?: return false
            if (!panel.isShown || panel.height <= 0 || panel.visibility != View.VISIBLE) return false
            panel.getLocationInWindow(panelLocation)
            return panelLocation[1] < decorBottom - 4
        }

        fun update(row: View, decorBottom: Int, navBottom: Int, imeVisible: Boolean, density: Float) {
            val footerParams = footer.layoutParams as? LinearLayout.LayoutParams ?: return
            val rowHeight = row.height.coerceIn(0, (96f * density).roundToInt())
            if (rowHeight <= 0) return

            val open = imeVisible || isPanelOpen(decorBottom)

            // Collapse t8.xml's 8dp spacer View below `sup` when closed.
            val spacer = findSpacer()
            if (spacer != null) {
                val slp = spacer.layoutParams
                if (!open) {
                    if (originalSpacerHeight == null) originalSpacerHeight = slp.height
                    if (slp.height != 0) {
                        slp.height = 0
                        spacer.layoutParams = slp
                    }
                } else {
                    originalSpacerHeight?.let { h ->
                        if (slp.height != h) {
                            slp.height = h
                            spacer.layoutParams = slp
                        }
                    }
                    originalSpacerHeight = null
                }
            }

            // Use topMargin = -rowHeight on ChatFooter (NEVER bottomMargin!) so ChattingContent spans 100%
            // to the screen bottom while ChatFooter stays anchored at the bottom edge.
            if (footerParams.topMargin != appliedFooterTopMargin) hostFooterTopMargin = footerParams.topMargin
            val targetTop = (hostFooterTopMargin ?: 0) - rowHeight
            if (footerParams.topMargin != targetTop) {
                footerParams.topMargin = targetTop
                footer.layoutParams = footerParams
            }
            appliedFooterTopMargin = targetTop

            // Lift ONLY `sup` via translationY (never triggers layout or feedback loops).
            // Disable clipping on ChatFooter / bfp / bl8 so upward translation never clips the top edge of `bl9`.
            disableClipping(footer as? ViewGroup)
            disableClipping(bl8?.parent as? ViewGroup)
            disableClipping(bl8)
            val liftPx = if (open) {
                0
            } else if (navBottom > (32f * density).roundToInt()) {
                navBottom + (4f * density).roundToInt()
            } else {
                maxOf(navBottom - (6f * density).roundToInt(), (10f * density).roundToInt())
            }
            if (sup.translationY != -liftPx.toFloat()) {
                sup.translationY = -liftPx.toFloat()
            }

            if (recycler.paddingBottom != appliedPaddingBottom) hostPaddingBottom = recycler.paddingBottom
            val targetPad = (hostPaddingBottom ?: 0) + rowHeight + liftPx + (6f * density).roundToInt()
            if (recycler is ViewGroup && originalClipToPadding == null) {
                originalClipToPadding = recycler.clipToPadding
                recycler.clipToPadding = false
            }
            if (recycler.paddingBottom != targetPad) setBottomPadding(recycler, targetPad)
            appliedPaddingBottom = targetPad
        }

        fun restore() {
            val footerParams = footer.layoutParams as? LinearLayout.LayoutParams
            val origTop = hostFooterTopMargin
            if (origTop != null && footerParams != null && footerParams.topMargin == appliedFooterTopMargin) {
                footerParams.topMargin = origTop
                footer.layoutParams = footerParams
            }
            if (sup.translationY != 0f) sup.translationY = 0f
            val origPad = hostPaddingBottom
            if (origPad != null && recycler.paddingBottom == appliedPaddingBottom) {
                setBottomPadding(recycler, origPad)
            }
            if (recycler is ViewGroup) {
                originalClipToPadding?.let { recycler.clipToPadding = it }
            }
            spacerView?.let { s ->
                originalSpacerHeight?.let { h ->
                    s.layoutParams?.let { lp -> lp.height = h; s.layoutParams = lp }
                }
            }
            savedClip.forEach { (g, cc, cp) ->
                g.clipChildren = cc
                g.clipToPadding = cp
            }
            savedClip.clear()
            hostFooterTopMargin = null
            appliedFooterTopMargin = null
            hostPaddingBottom = null
            appliedPaddingBottom = null
            originalClipToPadding = null
            originalSpacerHeight = null
        }

        private fun findSpacer(): View? {
            spacerView?.let { return it }
            val container = bl8 ?: return null
            val idx = container.indexOfChild(sup)
            if (idx >= 0 && idx + 1 < container.childCount) {
                val next = container.getChildAt(idx + 1)
                if (next.javaClass == View::class.java && next.id == View.NO_ID) {
                    spacerView = next
                    return next
                }
            }
            return null
        }
    }

    /**
     * Top chat header controller:
     * - Clears ActionBarContainer's primary/stacked/split drawables
     * - Adds HyperOS progressive blur backdrop extending from y=0 (status bar) down past the bar
     * - Renders all header glass buttons (left back pill, optional username pill, right 40dp circle)
     *   in ONE shared ComposeView
     */
    private class ChatHeaderController(
        val titleView: View,
        val source: View,
        private val backView: View?,
        private val backArrow: View?,
        private val unreadBadge: View?,
        private val titleGroup: ViewGroup?,
        private val titleRow: View?,
        private val titleText: TextView?,
        private val moreView: View?,
        private val moreIconId: Int,
        private val avatarEnabled: Boolean,
        private var talker: String?,
        private val loader: ClassLoader,
        host: FrameLayout,
        owner: InjectedLifecycleOwner,
        private val material: WeChatChatMaterial,
    ) {
        private val density = titleView.resources.displayMetrics.density
        private val ancestors = generateSequence(titleView.parent as? View) { it.parent as? View }
            .take(6).toList()
        val actionBarContainer: ViewGroup? = ancestors.firstOrNull { it.javaClass.name == ACTION_BAR } as? ViewGroup
        private val chrome = buildList {
            val idx = ancestors.indexOfFirst { it === actionBarContainer }
            if (idx >= 0) addAll(ancestors.take(idx + 1)) else addAll(ancestors.take(2))
        }.distinct().map(::BackgroundState)
        private val titleBackground = BackgroundState(titleView)
        private val titleRowBackground = titleRow?.let(::BackgroundState)
        private var titleRowSliceRect = Rect()
        private val titleRowDrawable = object : Drawable() {
            override fun draw(canvas: Canvas) {
                glassLayer.drawSlice(canvas, titleRowSliceRect.left, titleRowSliceRect.top)
            }
            override fun setAlpha(alpha: Int) = Unit
            override fun setColorFilter(colorFilter: ColorFilter?) = Unit
            @Suppress("OVERRIDE_DEPRECATION")
            override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
        }

        private val glassLayer = SharedGlassLayer(titleView, source, host, owner, material)

        private val getPrimary = actionBarContainer?.let { runCatching { it.javaClass.getMethod("getPrimaryBackground") }.getOrNull() }
        private val setPrimary = actionBarContainer?.let { runCatching { it.javaClass.getMethod("setPrimaryBackground", Drawable::class.java) }.getOrNull() }
        private val setStacked = actionBarContainer?.let { runCatching { it.javaClass.getMethod("setStackedBackground", Drawable::class.java) }.getOrNull() }
        private val setSplit = actionBarContainer?.let { runCatching { it.javaClass.getMethod("setSplitBackground", Drawable::class.java) }.getOrNull() }
        private var savedPrimary: Drawable? = null
        private var primaryCleared = false
        private var savedElevation: Float? = null
        private var savedTranslationZ: Float? = null
        private var savedClipChildren = mutableListOf<Pair<ViewGroup, Boolean>>()
        private var savedClipToPadding = mutableListOf<Pair<ViewGroup, Boolean>>()
        private var savedTitleHeight: Int? = null
        private var savedToolbarHeight: Int? = null
        private var savedTitleGroupPadding: Padding? = null
        private var savedTitleTextSizePx: Float? = null
        private var savedBackLayout: ViewStateSnapshot? = null
        private var savedBackArrowPadding: Padding? = null
        private var savedUnreadMarginRight: Int? = null
        private var savedMoreLayout: ViewStateSnapshot? = null
        private var savedMoreChildSnapshots = mutableListOf<Pair<View, ViewStateSnapshot>>()
        private var savedTitleRowMarginTop: Int? = null
        private var savedTitleRowPadding: Padding? = null

        private var blurView: View? = null
        private var lastBlurHeight = -1
        private var lastBlurTop = Int.MIN_VALUE
        private var lastBlurDark: Boolean? = null

        private var avatarView: ImageView? = null
        private var loadedTalker: String? = null

        private val barLocation = IntArray(2)
        private val titlePos = IntArray(2)
        private val childPos = IntArray(2)

        var active = false
            private set

        fun updateTalker(newTalker: String?) {
            if (!newTalker.isNullOrBlank()) {
                talker = newTalker
                loadAvatarIfNeeded()
            }
        }

        fun update(statusBarTop: Int) {
            if (!titleView.isShown || !source.isShown || titleView.width <= 0 || titleView.height <= 0) {
                active = false
                titleBackground.restore()
                return
            }
            active = true

            val bar = actionBarContainer
            if (bar != null) {
                if (!primaryCleared) {
                    savedPrimary = runCatching { getPrimary?.invoke(bar) as? Drawable }.getOrNull()
                    primaryCleared = true
                }
                if (runCatching { getPrimary?.invoke(bar) }.getOrNull() != null) {
                    runCatching { setPrimary?.invoke(bar, null) }
                }
                runCatching { setStacked?.invoke(bar, null) }
                runCatching { setSplit?.invoke(bar, null) }
                if (savedElevation == null) savedElevation = bar.elevation
                if (savedTranslationZ == null) savedTranslationZ = bar.translationZ
                bar.elevation = 0f
                val targetZ = 8f * density
                if (bar.translationZ != targetZ) bar.translationZ = targetZ
                disableClipping(bar)
                (bar.parent as? ViewGroup)?.let(::disableClipping)
                (titleView.parent as? ViewGroup)?.let(::disableClipping)
                (titleView as? ViewGroup)?.let(::disableClipping)
                (backView?.parent as? ViewGroup)?.let(::disableClipping)
                (moreView?.parent as? ViewGroup)?.let(::disableClipping)
                updateProgressiveBlur(bar, statusBarTop)
            }
            chrome.forEach(BackgroundState::clearBackground)

            styleBackButton()
            styleMoreButton()

            if (avatarEnabled) {
                applyAvatarHeaderLayout()
            } else {
                applyCleanTitlePadding()
            }

            // Compute all header glass pill/circle rects in titleView coordinates and draw via ONE shared layer.
            titleView.getLocationInWindow(titlePos)
            val regions = ArrayList<GlassRegionSpec>(3)
            val btnSize = (40f * density).roundToInt()

            backView?.takeIf { it.isShown && it.width > 0 && it.height > 0 }?.let { v ->
                v.getLocationInWindow(childPos)
                val cx = (childPos[0] - titlePos[0]) + v.width / 2
                val cy = (childPos[1] - titlePos[1]) + v.height / 2
                val h = btnSize
                val w = max(v.width, btnSize)
                regions.add(GlassRegionSpec(cx - w / 2, cy - h / 2, w, h, cornerRadiusDp = null))
            }

            moreView?.takeIf { it.isShown && it.width > 0 && it.height > 0 }?.let { v ->
                v.getLocationInWindow(childPos)
                val cx = (childPos[0] - titlePos[0]) + v.width / 2
                val cy = (childPos[1] - titlePos[1]) + v.height / 2
                // Strict 1:1 circle (40dp x 40dp) centered on the `...` button.
                regions.add(GlassRegionSpec(cx - btnSize / 2, cy - btnSize / 2, btnSize, btnSize, cornerRadiusDp = null))
            }

            var hasTitlePill = false
            if (avatarEnabled) {
                titleRow?.takeIf { it.isShown && it.width > 0 && it.height > 0 }?.let { v ->
                    v.getLocationInWindow(childPos)
                    val l = childPos[0] - titlePos[0]
                    val t = childPos[1] - titlePos[1]
                    titleRowSliceRect.set(l, t, l + v.width, t + v.height)
                    regions.add(GlassRegionSpec(l, t, v.width, v.height, cornerRadiusDp = null))
                    hasTitlePill = true
                }
            }

            glassLayer.update(titleView.width, titleView.height, regions)
            if (glassLayer.ready) {
                titleBackground.apply(glassLayer.drawable, 0)
                if (hasTitlePill) {
                    titleRowBackground?.apply(titleRowDrawable, 0)
                } else {
                    titleRowBackground?.restore()
                }
                if (source.isDirty) {
                    glassLayer.notifySourceDirty()
                    titleView.invalidate()
                    if (hasTitlePill) titleRow?.invalidate()
                }
            } else {
                titleBackground.clearBackground()
                titleRowBackground?.restore()
            }
        }

        private fun updateProgressiveBlur(bar: ViewGroup, statusBarTop: Int) {
            val view = blurView ?: View(bar.context).apply {
                isClickable = false
                isFocusable = false
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }.also {
                // Height MUST be 0 so wrap_content ActionBarContainer never expands to full screen.
                bar.addView(it, 0, ViewGroup.LayoutParams(0, 0))
                blurView = it
            }
            bar.getLocationInWindow(barLocation)
            val topExtension = if (barLocation[1] > 0) barLocation[1] else statusBarTop
            val barHeight = bar.height
            if (barHeight <= 0 || bar.width <= 0 || barHeight > (160f * density).roundToInt()) return
            val totalHeight = topExtension + (barHeight * 1.28f).roundToInt()
            val dark = material.isDark(bar.resources.configuration)

            if (view.width != bar.width || view.height != totalHeight || lastBlurTop != -topExtension) {
                view.layout(0, -topExtension, bar.width, totalHeight - topExtension)
                lastBlurTop = -topExtension
            }
            if (lastBlurHeight != totalHeight) {
                lastBlurHeight = totalHeight
                val radius = min(14f * density, barHeight * 0.55f)
                miBlurMethods?.applyProgressiveTop(view, radius, totalHeight)
            }
            if (lastBlurDark != dark) {
                lastBlurDark = dark
                val colors = if (dark) {
                    intArrayOf(0xB8111111.toInt(), 0x55111111, 0x00111111)
                } else {
                    intArrayOf(0xB8F5F5F7.toInt(), 0x4DF5F5F7, 0x00F5F5F7)
                }
                view.background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, colors)
            }
        }

        private fun styleBackButton() {
            val view = backView ?: return
            if (!view.isShown) return
            val btnSize = (40f * density).roundToInt()
            val edgeMargin = (12f * density).roundToInt()
            if (savedBackLayout == null) savedBackLayout = ViewStateSnapshot.capture(view)

            val hasUnread = unreadBadge?.isShown == true
            val lp = view.layoutParams
            var changed = false
            if (lp != null && lp.height != btnSize) {
                lp.height = btnSize
                changed = true
            }
            val targetW = if (hasUnread) ViewGroup.LayoutParams.WRAP_CONTENT else btnSize
            if (lp != null && lp.width != targetW) {
                lp.width = targetW
                changed = true
            }
            if (lp is LinearLayout.LayoutParams) {
                if (lp.gravity != Gravity.CENTER_VERTICAL) { lp.gravity = Gravity.CENTER_VERTICAL; changed = true }
                if (lp.leftMargin != edgeMargin) { lp.leftMargin = edgeMargin; changed = true }
            }
            if (view.minimumWidth != btnSize) view.minimumWidth = btnSize
            if (view is LinearLayout && view.gravity != Gravity.CENTER) view.gravity = Gravity.CENTER
            val padH = if (hasUnread) (10f * density).roundToInt() else 0
            if (view.paddingLeft != padH || view.paddingRight != padH || view.paddingTop != 0 || view.paddingBottom != 0) {
                view.setPadding(padH, 0, padH, 0)
            }
            backArrow?.let { arrow ->
                if (savedBackArrowPadding == null) {
                    savedBackArrowPadding = Padding(arrow.paddingLeft, arrow.paddingTop, arrow.paddingRight, arrow.paddingBottom)
                }
                val ap = if (hasUnread) (2f * density).roundToInt() else 0
                if (arrow.paddingLeft != ap || arrow.paddingRight != ap) {
                    arrow.setPadding(ap, arrow.paddingTop, ap, arrow.paddingBottom)
                }
            }
            unreadBadge?.let { badge ->
                val blp = badge.layoutParams as? ViewGroup.MarginLayoutParams
                if (blp != null) {
                    if (savedUnreadMarginRight == null) savedUnreadMarginRight = blp.rightMargin
                    if (blp.rightMargin != 0) {
                        blp.rightMargin = 0
                        badge.layoutParams = blp
                    }
                }
            }
            if (changed) view.layoutParams = lp
        }

        private fun styleMoreButton() {
            val view = moreView ?: return
            if (!view.isShown) return
            val btnSize = (40f * density).roundToInt()
            val edgeMargin = (12f * density).roundToInt()
            val iconSize = (24f * density).roundToInt()
            if (savedMoreLayout == null) savedMoreLayout = ViewStateSnapshot.capture(view)

            val lp = view.layoutParams
            var changed = false
            if (lp != null && (lp.width != btnSize || lp.height != btnSize)) {
                lp.width = btnSize
                lp.height = btnSize
                changed = true
            }
            if (lp is RelativeLayout.LayoutParams) {
                if (lp.rightMargin != edgeMargin) { lp.rightMargin = edgeMargin; changed = true }
            }
            if (view.minimumWidth != btnSize) view.minimumWidth = btnSize
            if (view is LinearLayout && view.gravity != Gravity.CENTER) view.gravity = Gravity.CENTER
            if (view.paddingLeft != 0 || view.paddingRight != 0 || view.paddingTop != 0 || view.paddingBottom != 0) {
                view.setPadding(0, 0, 0, 0)
            }
            if (changed) view.layoutParams = lp

            // Fix WeChat's nested `coy -> jha -> h5n` padding/dimensions so the `...` icon stays full 24dp and centered.
            if (view is ViewGroup) {
                val queue = ArrayDeque<View>()
                for (i in 0 until view.childCount) queue.addLast(view.getChildAt(i))
                while (queue.isNotEmpty()) {
                    val child = queue.removeFirst()
                    if (!child.isShown) continue
                    val isIcon = child.id == moreIconId || (child is ImageView && child !is ViewGroup)
                    if (isIcon) {
                        captureMoreChild(child)
                        val clp = child.layoutParams
                        if (clp != null && (clp.width != iconSize || clp.height != iconSize)) {
                            clp.width = iconSize
                            clp.height = iconSize
                            if (clp is RelativeLayout.LayoutParams) {
                                clp.addRule(RelativeLayout.CENTER_IN_PARENT, RelativeLayout.TRUE)
                                clp.setMargins(0, 0, 0, 0)
                            } else if (clp is LinearLayout.LayoutParams) {
                                clp.gravity = Gravity.CENTER
                                clp.setMargins(0, 0, 0, 0)
                            }
                            child.layoutParams = clp
                        }
                        if (child.paddingLeft != 0 || child.paddingRight != 0 || child.paddingTop != 0 || child.paddingBottom != 0) {
                            child.setPadding(0, 0, 0, 0)
                        }
                        if (child is ImageView && child.scaleType != ImageView.ScaleType.FIT_CENTER) {
                            child.scaleType = ImageView.ScaleType.FIT_CENTER
                        }
                    } else if (child is ViewGroup) {
                        captureMoreChild(child)
                        val clp = child.layoutParams
                        if (clp != null && (clp.width != btnSize || clp.height != btnSize)) {
                            clp.width = btnSize
                            clp.height = btnSize
                            child.layoutParams = clp
                        }
                        if (child is LinearLayout && child.gravity != Gravity.CENTER) child.gravity = Gravity.CENTER
                        if (child is RelativeLayout && child.gravity != Gravity.CENTER) child.gravity = Gravity.CENTER
                        if (child.paddingLeft != 0 || child.paddingRight != 0 || child.paddingTop != 0 || child.paddingBottom != 0) {
                            child.setPadding(0, 0, 0, 0)
                        }
                        for (j in 0 until child.childCount) queue.addLast(child.getChildAt(j))
                    }
                }
            }
        }

        private fun captureMoreChild(v: View) {
            if (savedMoreChildSnapshots.none { it.first === v }) {
                savedMoreChildSnapshots.add(v to ViewStateSnapshot.capture(v))
            }
        }

        private fun applyCleanTitlePadding() {
            val group = titleGroup ?: return
            if (savedTitleGroupPadding == null) {
                savedTitleGroupPadding = Padding(group.paddingLeft, group.paddingTop, group.paddingRight, group.paddingBottom)
            }
            val leftGuard = ((backView?.width ?: 0) + (20f * density).roundToInt()).coerceAtLeast((62f * density).roundToInt())
            val rightGuard = ((moreView?.width ?: 0) + (20f * density).roundToInt()).coerceAtLeast((62f * density).roundToInt())
            val sym = max(leftGuard, rightGuard)
            if (group.paddingLeft != sym || group.paddingRight != sym) {
                group.setPadding(sym, group.paddingTop, sym, group.paddingBottom)
            }
        }

        private fun applyAvatarHeaderLayout() {
            val group = titleGroup ?: return
            val desiredHeaderHeight = (68f * density).roundToInt()
            if (savedTitleHeight == null) savedTitleHeight = titleView.layoutParams?.height
            titleView.layoutParams?.let { lp ->
                if (lp.height != desiredHeaderHeight) {
                    lp.height = desiredHeaderHeight
                    titleView.layoutParams = lp
                }
            }
            (titleView.parent as? View)?.let { toolbar ->
                if (savedToolbarHeight == null) savedToolbarHeight = toolbar.layoutParams?.height
                toolbar.layoutParams?.let { lp ->
                    if (lp.height != desiredHeaderHeight) {
                        lp.height = desiredHeaderHeight
                        toolbar.layoutParams = lp
                    }
                }
            }
            if (savedTitleGroupPadding == null) {
                savedTitleGroupPadding = Padding(group.paddingLeft, group.paddingTop, group.paddingRight, group.paddingBottom)
            }
            val backEdge = (backView?.width ?: 0) + (18f * density).roundToInt()
            val moreEdge = (moreView?.width ?: 0) + (18f * density).roundToInt()
            // Cap symmetric guard so long group names remain readable instead of collapsing to 2 characters.
            val sym = max(backEdge, moreEdge).coerceIn((60f * density).roundToInt(), (92f * density).roundToInt())
            if (group.paddingLeft != sym || group.paddingRight != sym) {
                group.setPadding(sym, 0, sym, 0)
            }
            disableClipping(group)

            if (avatarView == null) {
                val size = (40f * density).roundToInt()
                val iv = ImageView(group.context).apply {
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    clipToOutline = true
                    outlineProvider = object : ViewOutlineProvider() {
                        override fun getOutline(view: View, outline: Outline) {
                            outline.setOval(0, 0, view.width, view.height)
                        }
                    }
                    layoutParams = LinearLayout.LayoutParams(size, size).apply {
                        gravity = Gravity.CENTER_HORIZONTAL
                    }
                }
                group.addView(iv, 0)
                avatarView = iv
                loadAvatarIfNeeded()
            }

            titleText?.let { tv ->
                if (savedTitleTextSizePx == null) savedTitleTextSizePx = tv.textSize
                val targetSp = 13.5f
                if (tv.textSize > targetSp * tv.resources.displayMetrics.scaledDensity + 0.5f) {
                    tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, targetSp)
                }
            }

            val row = titleRow ?: return
            val lp = row.layoutParams as? LinearLayout.LayoutParams
            if (lp != null) {
                if (savedTitleRowMarginTop == null) savedTitleRowMarginTop = lp.topMargin
                val overlap = -(5f * density).roundToInt()
                if (lp.topMargin != overlap) {
                    lp.topMargin = overlap
                    row.layoutParams = lp
                }
            }
            if (savedTitleRowPadding == null) {
                savedTitleRowPadding = Padding(row.paddingLeft, row.paddingTop, row.paddingRight, row.paddingBottom)
            }
            val padH = (10f * density).roundToInt()
            val padV = (3f * density).roundToInt()
            if (row.paddingLeft != padH || row.paddingRight != padH || row.paddingTop != padV || row.paddingBottom != padV) {
                row.setPadding(padH, padV, padH, padV)
            }
            row.translationZ = 2f * density
        }

        private fun loadAvatarIfNeeded() {
            val iv = avatarView ?: return
            val user = talker?.takeIf { it.isNotBlank() } ?: return
            if (loadedTalker == user) return
            loadedTalker = user
            runCatching {
                val helper = Class.forName(AVATAR_HELPER, false, loader)
                val load = helper.declaredMethods.firstOrNull { m ->
                    m.returnType == Void.TYPE && m.parameterTypes.size == 2 &&
                        m.parameterTypes[0].name == "android.widget.ImageView" &&
                        m.parameterTypes[1] == String::class.java
                } ?: return@runCatching
                load.isAccessible = true
                load.invoke(null, iv, user)
            }
        }

        private fun disableClipping(group: ViewGroup) {
            if (savedClipChildren.none { it.first === group }) savedClipChildren.add(group to group.clipChildren)
            if (savedClipToPadding.none { it.first === group }) savedClipToPadding.add(group to group.clipToPadding)
            if (group.clipChildren) group.clipChildren = false
            if (group.clipToPadding) group.clipToPadding = false
        }

        fun restore() {
            active = false
            glassLayer.restore()
            titleRowBackground?.restore()
            titleBackground.restore()

            avatarView?.let { iv -> (iv.parent as? ViewGroup)?.removeView(iv) }
            avatarView = null
            loadedTalker = null

            savedTitleTextSizePx?.let { px -> titleText?.setTextSize(TypedValue.COMPLEX_UNIT_PX, px) }
            savedTitleTextSizePx = null

            savedTitleRowMarginTop?.let { top ->
                (titleRow?.layoutParams as? LinearLayout.LayoutParams)?.let { lp ->
                    lp.topMargin = top
                    titleRow.layoutParams = lp
                }
                titleRow?.translationZ = 0f
            }
            savedTitleRowMarginTop = null
            savedTitleRowPadding?.let { p -> titleRow?.let { p.writeTo(it) } }
            savedTitleRowPadding = null

            savedTitleHeight?.let { h -> titleView.layoutParams?.let { lp -> lp.height = h; titleView.layoutParams = lp } }
            savedTitleHeight = null
            savedToolbarHeight?.let { h ->
                (titleView.parent as? View)?.let { toolbar ->
                    toolbar.layoutParams?.let { lp -> lp.height = h; toolbar.layoutParams = lp }
                }
            }
            savedToolbarHeight = null
            savedTitleGroupPadding?.let { p -> titleGroup?.let { p.writeTo(it) } }
            savedTitleGroupPadding = null

            savedBackLayout?.restore(backView)
            savedBackLayout = null
            savedBackArrowPadding?.let { p -> backArrow?.let { p.writeTo(it) } }
            savedBackArrowPadding = null
            savedUnreadMarginRight?.let { mr ->
                (unreadBadge?.layoutParams as? ViewGroup.MarginLayoutParams)?.let { lp ->
                    lp.rightMargin = mr
                    unreadBadge.layoutParams = lp
                }
            }
            savedUnreadMarginRight = null

            savedMoreChildSnapshots.forEach { (v, s) -> s.restore(v) }
            savedMoreChildSnapshots.clear()
            savedMoreLayout?.restore(moreView)
            savedMoreLayout = null

            blurView?.let { v ->
                miBlurMethods?.clear(v)
                (v.parent as? ViewGroup)?.removeView(v)
            }
            blurView = null
            lastBlurHeight = -1
            lastBlurTop = Int.MIN_VALUE
            lastBlurDark = null

            val bar = actionBarContainer
            if (bar != null) {
                if (primaryCleared) runCatching { setPrimary?.invoke(bar, savedPrimary) }
                savedElevation?.let { bar.elevation = it }
                savedTranslationZ?.let { bar.translationZ = it }
            }
            savedPrimary = null
            primaryCleared = false
            savedElevation = null
            savedTranslationZ = null

            savedClipChildren.forEach { (g, v) -> g.clipChildren = v }
            savedClipChildren.clear()
            savedClipToPadding.forEach { (g, v) -> g.clipToPadding = v }
            savedClipToPadding.clear()

            chrome.forEach(BackgroundState::restore)
        }
    }

    /**
     * Three-part floating Liquid Glass composer matching the iOS 26 / 乱搞三千 reference:
     * [44dp Voice Circle]  [44dp Input + Emoji Pill]  [44dp + Circle]
     * Renders all three regions inside ONE shared ComposeView with pixel-exact centering.
     */
    private class ChatComposerController(
        val row: View,
        private val qhl: LinearLayout?,
        private val voiceBtn: View?,
        private val inputGroup: View?,
        private val inputWrap: View?,
        private val editorBox: View?,
        private val editText: View?,
        private val voiceHoldBtn: View?,
        private val emojiBtn: View?,
        private val plusWrap: View?,
        private val plusBtn: View?,
        private val sendButton: View?,
        val source: View,
        chrome: List<View>,
        host: FrameLayout,
        owner: InjectedLifecycleOwner,
        material: WeChatChatMaterial,
    ) {
        private val density = row.resources.displayMetrics.density
        private val backgrounds = chrome.distinct().filter { it !== row }.map(::BackgroundState)
        private val rowBackground = BackgroundState(row)
        private val glassLayer = SharedGlassLayer(row, source, host, owner, material)

        private val savedSnapshots = mutableListOf<Pair<View, ViewStateSnapshot>>()
        private var savedQhlGravity: Int? = null
        private var savedEditGravity: Int? = null
        private var layoutNormalized = false
        private var lastSending: Boolean? = null

        private val rowPos = IntArray(2)
        private val childPos = IntArray(2)
        private val endPos = IntArray(2)

        var active = false
            private set

        private fun saveOnce(view: View?) {
            if (view != null && savedSnapshots.none { it.first === view }) {
                savedSnapshots.add(view to ViewStateSnapshot.capture(view))
            }
        }

        fun update() {
            if (!row.isShown || !source.isShown || row.width <= 0 || row.height <= 0) {
                active = false
                backgrounds.forEach(BackgroundState::restore)
                rowBackground.restore()
                return
            }
            val inner = qhl
            if (inner == null || inner.childCount < 4) {
                active = false
                return
            }

            val circleD = (44f * density).roundToInt()
            val iconD = (26f * density).roundToInt()
            val gap = (8f * density).roundToInt()
            val padH = (12f * density).roundToInt()
            val padV = (6f * density).roundToInt()

            val voiceContainer = inner.getChildAt(0)
            val inputContainer = inputGroup ?: inner.getChildAt(1)
            val emojiContainer = inner.getChildAt(2)
            val moreContainer = inner.getChildAt(3)
            val sending = sendButton?.isShown == true

            if (!layoutNormalized) {
                layoutNormalized = true
                saveOnce(inner)
                savedQhlGravity = inner.gravity
                inner.gravity = Gravity.CENTER_VERTICAL
                inner.setPadding(padH, padV, padH, padV)

                // 1. Voice circle container (44dp x 44dp, voice icon centered)
                saveOnce(voiceContainer)
                (voiceContainer.layoutParams as? LinearLayout.LayoutParams)?.let { lp ->
                    lp.width = circleD
                    lp.height = circleD
                    lp.gravity = Gravity.CENTER_VERTICAL
                    lp.rightMargin = gap
                    lp.leftMargin = 0
                    voiceContainer.layoutParams = lp
                }
                voiceContainer.setPadding(0, 0, 0, 0)
                voiceBtn?.let { vb ->
                    saveOnce(vb)
                    (vb.parent as? View)?.let { vp ->
                        saveOnce(vp)
                        (vp.layoutParams as? RelativeLayout.LayoutParams)?.let { vplp ->
                            vplp.removeRule(RelativeLayout.ALIGN_PARENT_BOTTOM)
                            vplp.addRule(RelativeLayout.CENTER_IN_PARENT, RelativeLayout.TRUE)
                            vp.layoutParams = vplp
                        }
                    }
                    (vb.layoutParams as? ViewGroup.MarginLayoutParams)?.let { vlp ->
                        vlp.width = iconD
                        vlp.height = iconD
                        vlp.marginStart = 0
                        vlp.leftMargin = 0
                        vlp.rightMargin = 0
                        vlp.topMargin = 0
                        vlp.bottomMargin = 0
                        vb.layoutParams = vlp
                    }
                    vb.setPadding(0, 0, 0, 0)
                }

                // 2. Input container (`uus`) centered vertically with clean padding
                saveOnce(inputContainer)
                (inputContainer.layoutParams as? LinearLayout.LayoutParams)?.let { lp ->
                    lp.gravity = Gravity.CENTER_VERTICAL
                    lp.topMargin = 0
                    lp.bottomMargin = 0
                    inputContainer.layoutParams = lp
                }
                inputContainer.minimumHeight = circleD
                inputWrap?.let { w ->
                    saveOnce(w)
                    (w.layoutParams as? RelativeLayout.LayoutParams)?.let { wlp ->
                        wlp.leftMargin = 0
                        wlp.rightMargin = 0
                        wlp.addRule(RelativeLayout.CENTER_VERTICAL, RelativeLayout.TRUE)
                        w.layoutParams = wlp
                    }
                }
                editorBox?.let { eb ->
                    saveOnce(eb)
                    eb.minimumHeight = circleD
                    if (eb is LinearLayout) eb.gravity = Gravity.CENTER_VERTICAL
                    eb.setPadding((14f * density).roundToInt(), 0, (4f * density).roundToInt(), 0)
                }
                editText?.let { et ->
                    if (et is TextView) {
                        savedEditGravity = et.gravity
                        et.gravity = Gravity.CENTER_VERTICAL
                    }
                    et.minimumHeight = circleD
                }
                voiceHoldBtn?.let { vh ->
                    saveOnce(vh)
                    (vh.layoutParams as? RelativeLayout.LayoutParams)?.let { vhlp ->
                        vhlp.leftMargin = 0
                        vhlp.rightMargin = 0
                        vhlp.height = circleD
                        vhlp.addRule(RelativeLayout.CENTER_VERTICAL, RelativeLayout.TRUE)
                        vh.layoutParams = vhlp
                    }
                    vh.minimumHeight = circleD
                    if (vh is TextView) vh.gravity = Gravity.CENTER
                    vh.setPadding((14f * density).roundToInt(), 0, 0, 0)
                }

                // 3. Emoji container centered vertically inside the right end of the middle pill
                saveOnce(emojiContainer)
                (emojiContainer.layoutParams as? LinearLayout.LayoutParams)?.let { lp ->
                    lp.height = circleD
                    lp.gravity = Gravity.CENTER_VERTICAL
                    lp.leftMargin = 0
                    lp.rightMargin = 0
                    emojiContainer.layoutParams = lp
                }
                emojiContainer.setPadding((4f * density).roundToInt(), 0, (10f * density).roundToInt(), 0)
                emojiBtn?.let { eb ->
                    saveOnce(eb)
                    (eb.layoutParams as? RelativeLayout.LayoutParams)?.let { elp ->
                        elp.width = iconD
                        elp.height = iconD
                        elp.setMargins(0, 0, 0, 0)
                        elp.addRule(RelativeLayout.CENTER_IN_PARENT, RelativeLayout.TRUE)
                        eb.layoutParams = elp
                    }
                    eb.setPadding(0, 0, 0, 0)
                }

                // 4. Right `+` container (`bqn -> svz -> bjz`)
                saveOnce(moreContainer)
                saveOnce(plusWrap)
                saveOnce(plusBtn)
            }

            if (lastSending != sending) {
                lastSending = sending
                (moreContainer.layoutParams as? LinearLayout.LayoutParams)?.let { lp ->
                    lp.width = if (sending) ViewGroup.LayoutParams.WRAP_CONTENT else circleD
                    lp.height = circleD
                    lp.gravity = Gravity.CENTER_VERTICAL
                    lp.leftMargin = gap
                    lp.rightMargin = 0
                    moreContainer.layoutParams = lp
                }
                if (moreContainer is LinearLayout) moreContainer.gravity = Gravity.CENTER
                plusWrap?.let { pw ->
                    pw.layoutParams?.let { plp ->
                        plp.width = if (sending) ViewGroup.LayoutParams.WRAP_CONTENT else circleD
                        plp.height = circleD
                        pw.layoutParams = plp
                    }
                    pw.setPadding(0, 0, 0, 0)
                }
                plusBtn?.let { pb ->
                    (pb.layoutParams as? RelativeLayout.LayoutParams)?.let { pblp ->
                        pblp.width = iconD
                        pblp.height = iconD
                        pblp.setMargins(0, 0, 0, 0)
                        pblp.addRule(RelativeLayout.CENTER_IN_PARENT, RelativeLayout.TRUE)
                        pb.layoutParams = pblp
                    }
                    pb.setPadding(0, 0, 0, 0)
                }
            }

            // Compute exact 1:1 circles & aligned middle pill in `row` coordinates.
            row.getLocationInWindow(rowPos)
            val regions = ArrayList<GlassRegionSpec>(3)
            val rowCy = row.height / 2

            // 1. Voice strict 1:1 circle (44dp x 44dp) centered on `voiceBtn` (or `voiceContainer`).
            val voiceAnchor = voiceBtn?.takeIf { it.isShown && it.width > 0 } ?: voiceContainer.takeIf { it.isShown && it.width > 0 }
            if (voiceAnchor != null) {
                voiceAnchor.getLocationInWindow(childPos)
                val cx = (childPos[0] - rowPos[0]) + voiceAnchor.width / 2
                val cy = (childPos[1] - rowPos[1]) + voiceAnchor.height / 2
                regions.add(GlassRegionSpec(cx - circleD / 2, cy - circleD / 2, circleD, circleD, cornerRadiusDp = null))
            }

            // 2. Middle Input + Emoji pill aligned to the exact same centerline.
            if (inputContainer.isShown && inputContainer.width > 0 && inputContainer.height > 0) {
                inputContainer.getLocationInWindow(childPos)
                val left = childPos[0] - rowPos[0]
                val right = if (emojiContainer.isShown && emojiContainer.width > 0) {
                    emojiContainer.getLocationInWindow(endPos)
                    (endPos[0] - rowPos[0]) + emojiContainer.width
                } else {
                    left + inputContainer.width
                }
                val h = max(circleD, inputContainer.height)
                val cy = (childPos[1] - rowPos[1]) + inputContainer.height / 2
                val top = cy - h / 2
                val w = (right - left).coerceAtLeast(circleD)
                regions.add(GlassRegionSpec(left, top, w, h, cornerRadiusDp = if (h <= circleD + 4) null else 22f))
            }

            // 3. Right `+` strict 1:1 circle (44dp x 44dp) centered on `plusBtn` (hidden when Send button shows).
            if (!sending) {
                val moreAnchor = plusBtn?.takeIf { it.isShown && it.width > 0 } ?: moreContainer.takeIf { it.isShown && it.width > 0 }
                if (moreAnchor != null) {
                    moreAnchor.getLocationInWindow(childPos)
                    val cx = (childPos[0] - rowPos[0]) + moreAnchor.width / 2
                    val cy = if (moreAnchor.height > 0) (childPos[1] - rowPos[1]) + moreAnchor.height / 2 else rowCy
                    regions.add(GlassRegionSpec(cx - circleD / 2, cy - circleD / 2, circleD, circleD, cornerRadiusDp = null))
                }
            }

            glassLayer.update(row.width, row.height, regions)
            active = regions.isNotEmpty()
            if (active) {
                backgrounds.forEach(BackgroundState::clearBackground)
                if (glassLayer.ready) {
                    rowBackground.apply(glassLayer.drawable, 0)
                    if (source.isDirty) {
                        glassLayer.notifySourceDirty()
                        row.invalidate()
                    }
                } else {
                    rowBackground.clearBackground()
                }
            }
        }

        fun restore() {
            active = false
            glassLayer.restore()
            rowBackground.restore()
            backgrounds.forEach(BackgroundState::restore)
            if (layoutNormalized) {
                savedQhlGravity?.let { g -> qhl?.gravity = g }
                savedEditGravity?.let { g -> (editText as? TextView)?.gravity = g }
                savedSnapshots.asReversed().forEach { (view, snap) -> snap.restore(view) }
                savedSnapshots.clear()
                savedQhlGravity = null
                savedEditGravity = null
                lastSending = null
                layoutNormalized = false
            }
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

    /**
     * Single shared ComposeView rendering all glass pills/circles for an entire bar (header or composer),
     * with full exception safety inside Drawable.draw and ViewTreeObserver callbacks.
     */
    private class SharedGlassLayer(
        private val anchor: View,
        private val source: View,
        host: FrameLayout,
        owner: InjectedLifecycleOwner,
        material: WeChatChatMaterial,
    ) {
        private val framePosition = IntArray(2)
        private val anchorPosition = IntArray(2)
        private val refresh = mutableIntStateOf(0)
        private val regionsState = mutableStateOf<List<GlassRegionSpec>>(emptyList())
        private var disposed = false
        private val sourceObserver: ViewTreeObserver? = runCatching {
            source.viewTreeObserver.takeIf { it.isAlive }
        }.getOrNull()
        private val scrollListener = ViewTreeObserver.OnScrollChangedListener {
            runCatching {
                if (!disposed) {
                    refresh.intValue++
                    if (ready) anchor.invalidate()
                }
            }
        }
        private val compose = ComposeView(anchor.context).apply {
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            owner.attachTo(this)
            setContent { material.MultiSurface(source, refresh, regionsState) }
        }
        private val frame = object : FrameLayout(anchor.context) {
            override fun dispatchDraw(canvas: Canvas) = Unit
            override fun dispatchTouchEvent(ev: MotionEvent): Boolean = false
            override fun onDescendantInvalidated(child: View, target: View) {
                super.onDescendantInvalidated(child, target)
                runCatching { if (!disposed && ready) anchor.invalidate() }
            }
        }.apply {
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            addView(compose, FrameLayout.LayoutParams(-1, -1))
            host.addView(this, FrameLayout.LayoutParams(1, 1))
        }

        val drawable: Drawable = object : Drawable() {
            override fun draw(canvas: Canvas) {
                if (disposed || !ready || !compose.isAttachedToWindow || !source.isAttachedToWindow) return
                runCatching { compose.draw(canvas) }
            }
            override fun setAlpha(alpha: Int) = Unit
            override fun setColorFilter(colorFilter: ColorFilter?) = Unit
            @Suppress("OVERRIDE_DEPRECATION")
            override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
        }

        var ready = false
            private set

        init {
            runCatching { sourceObserver?.takeIf { it.isAlive }?.addOnScrollChangedListener(scrollListener) }
        }

        fun update(width: Int, height: Int, regions: List<GlassRegionSpec>) {
            if (disposed || width <= 0 || height <= 0 || regions.isEmpty()) {
                ready = false
                return
            }
            if (regionsState.value != regions) {
                regionsState.value = regions
            }
            anchor.getLocationInWindow(anchorPosition)
            (frame.parent as? View)?.getLocationInWindow(framePosition)
            val x = anchorPosition[0] - framePosition[0]
            val y = anchorPosition[1] - framePosition[1]
            if (frame.translationX != x.toFloat()) frame.translationX = x.toFloat()
            if (frame.translationY != y.toFloat()) frame.translationY = y.toFloat()
            val params = frame.layoutParams
            if (params.width != width || params.height != height) {
                params.width = width
                params.height = height
                frame.layoutParams = params
                ready = false
                return
            }
            ready = compose.isAttachedToWindow && compose.width == width && compose.height == height
        }

        fun drawSlice(canvas: Canvas, offsetX: Int, offsetY: Int) {
            if (disposed || !ready || !compose.isAttachedToWindow || !source.isAttachedToWindow) return
            runCatching {
                val save = canvas.save()
                try {
                    canvas.translate(-offsetX.toFloat(), -offsetY.toFloat())
                    compose.draw(canvas)
                } finally {
                    canvas.restoreToCount(save)
                }
            }
        }

        fun notifySourceDirty() {
            if (!disposed) refresh.intValue++
        }

        fun restore() {
            disposed = true
            ready = false
            runCatching { sourceObserver?.takeIf { it.isAlive }?.removeOnScrollChangedListener(scrollListener) }
            runCatching { compose.disposeComposition() }
            runCatching { (frame.parent as? ViewGroup)?.removeView(frame) }
        }
    }

    private data class ViewStateSnapshot(
        val width: Int,
        val height: Int,
        val minWidth: Int,
        val minHeight: Int,
        val leftMargin: Int,
        val topMargin: Int,
        val rightMargin: Int,
        val bottomMargin: Int,
        val padding: Padding,
    ) {
        fun restore(view: View?) {
            if (view == null) return
            view.minimumWidth = minWidth
            view.minimumHeight = minHeight
            padding.writeTo(view)
            val lp = view.layoutParams ?: return
            lp.width = width
            lp.height = height
            if (lp is ViewGroup.MarginLayoutParams) {
                lp.leftMargin = leftMargin
                lp.topMargin = topMargin
                lp.rightMargin = rightMargin
                lp.bottomMargin = bottomMargin
            }
            view.layoutParams = lp
        }

        companion object {
            fun capture(view: View): ViewStateSnapshot {
                val lp = view.layoutParams
                val mlp = lp as? ViewGroup.MarginLayoutParams
                return ViewStateSnapshot(
                    width = lp?.width ?: ViewGroup.LayoutParams.WRAP_CONTENT,
                    height = lp?.height ?: ViewGroup.LayoutParams.WRAP_CONTENT,
                    minWidth = view.minimumWidth,
                    minHeight = view.minimumHeight,
                    leftMargin = mlp?.leftMargin ?: 0,
                    topMargin = mlp?.topMargin ?: 0,
                    rightMargin = mlp?.rightMargin ?: 0,
                    bottomMargin = mlp?.bottomMargin ?: 0,
                    padding = Padding(view.paddingLeft, view.paddingTop, view.paddingRight, view.paddingBottom),
                )
            }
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
            val next = originalPadding.copy(
                left = originalPadding.left + horizontalInset,
                right = originalPadding.right + horizontalInset,
            )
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

    private fun setTopPadding(view: View, padding: Int) {
        view.setPadding(view.paddingLeft, padding, view.paddingRight, view.paddingBottom)
    }

    private fun setBottomPadding(view: View, padding: Int) {
        view.setPadding(view.paddingLeft, view.paddingTop, view.paddingRight, padding)
    }

    private fun find(root: View, id: Int): View? = if (id == 0) null else root.findViewById(id)
}
