package btm.m.liquidglass.hook

import android.app.Activity
import android.app.Instrumentation
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.Build
import btm.m.os4.systemuihook.ModuleLog as Log
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.WindowManager
import android.widget.Checkable
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.view.TextureView
import androidx.compose.foundation.Image
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import btm.m.liquidglass.AppColorMode
import btm.m.liquidglass.NavigationStyle
import btm.m.liquidglass.NavigationOffsetSettings
import btm.m.liquidglass.NavigationScaleSettings
import btm.m.liquidglass.NavigationCornerSettings
import btm.m.os4.systemuihook.tr
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Contacts
import top.yukonga.miuix.kmp.icon.symbol.HomeScreen
import top.yukonga.miuix.kmp.icon.symbol.Messages
import top.yukonga.miuix.kmp.icon.symbol.Play
import top.yukonga.miuix.kmp.icon.symbol.Search
import top.yukonga.miuix.kmp.symbol.toImageVector
import java.lang.reflect.Method
import java.util.IdentityHashMap
import java.util.WeakHashMap

object AppBottomNavHooks {
    private const val TAG = "CustomNav-Apps"

    private val xiaohongshu = AppConfig(
        displayName = "Xiaohongshu",
        packageName = "com.xingin.xhs",
        activityName = "com.xingin.xhs.index.v2.IndexActivityV2",
        barResourceName = null,
        anchorResourceName = null,
        requiredTabs = emptySet(),
        targetVersion = "feature detection (9.42.0 reference)"
    )

    private val tim = AppConfig(
        displayName = "TIM",
        packageName = "com.tencent.tim",
        activityName = "com.tencent.mobileqq.activity.SplashActivity",
        barResourceName = null,
        anchorResourceName = null,
        requiredTabs = setOf(TabKey.MESSAGES, TabKey.CONTACTS, TabKey.DISCOVER, TabKey.DYNAMIC),
        targetVersion = "4.1.0 (4050)",
        fallbackTabOrder = listOf(TabKey.MESSAGES, TabKey.CONTACTS, TabKey.DISCOVER, TabKey.DYNAMIC)
    )

    private val qq = AppConfig(
        displayName = "QQ",
        packageName = QQNavigation.PACKAGE,
        activityName = QQNavigation.ACTIVITY,
        barResourceName = null,
        anchorResourceName = null,
        requiredTabs = emptySet(),
        targetVersion = "9.3.75 (16580)",
        // QQ keeps the tab scroller and a full-width background plate as
        // separate siblings; hiding only TabBarView leaves the plate visible.
        navigationLayerResourceNames = setOf("1s8", "37i", "kmr", "adk"),
    )

    private val cloudMusic = AppConfig(
        displayName = "CloudMusic",
        packageName = "com.netease.cloudmusic",
        activityName = "android.app.Activity",
        componentPrefix = "com.netease.cloudmusic.activity.IconChange",
        barResourceName = "bottomNav",
        anchorResourceName = null,
        requiredTabs = setOf(TabKey.HOME, TabKey.FOLLOWING, TabKey.PROFILE),
        targetVersion = "9.5.37 (9005037)",
        navigationLayerResourceNames = setOf(
            "bottomNavDividerLine", "v4ShadowView", "v4ShadowViewMask", "shadowView"
        ),
        miniPlayerResourceName = "minPlayerBarContainer"
    )

    private val qqMusic = AppConfig(
        displayName = "QQMusic",
        packageName = "com.tencent.qqmusic",
        activityName = "com.tencent.qqmusic.activity.AppStarterActivity",
        barResourceName = "fx5",
        anchorResourceName = null,
        requiredTabs = setOf(
            TabKey.HOME, TabKey.VIDEO, TabKey.MUSIC_DISCOVER, TabKey.STARLIGHT, TabKey.PROFILE
        ),
        targetVersion = "20.6.0.8 (7208)",
        navigationLayerResourceNames = setOf("kj1", "h_8"),
        miniPlayerResourceName = "fxq",
        fallbackTabOrder = listOf(
            TabKey.HOME, TabKey.VIDEO, TabKey.MUSIC_DISCOVER, TabKey.STARLIGHT, TabKey.PROFILE
        )
    )

    private val weibo = AppConfig(
        displayName = "Weibo",
        packageName = "com.sina.weibo",
        activityName = "com.sina.weibo.MainTabActivity",
        barResourceName = null,
        anchorResourceName = null,
        requiredTabs = setOf(TabKey.HOME, TabKey.DISCOVER, TabKey.MESSAGES, TabKey.PROFILE),
        targetVersion = "16.10.0 (8202)",
        navigationLayerResourceNames = setOf("iv_bottom_shadow")
    )

    private val appleMusic = AppConfig(
        displayName = "AppleMusic",
        packageName = "com.apple.android.music",
        activityName = "com.apple.android.music.common.MainContentActivity",
        barResourceName = "bottom_navigation",
        anchorResourceName = null,
        requiredTabs = setOf(
            TabKey.LISTEN_NOW, TabKey.BROWSE, TabKey.RADIO, TabKey.LIBRARY, TabKey.MUSIC_SEARCH
        ),
        targetVersion = "6.5.1 (1583)",
        navigationLayerResourceNames = setOf("navigation_tabs_divider", "nav_tabs_top_shadow"),
        miniPlayerResourceName = "mini_player",
        fallbackTabOrder = listOf(
            TabKey.LISTEN_NOW, TabKey.BROWSE, TabKey.RADIO, TabKey.LIBRARY, TabKey.MUSIC_SEARCH
        )
    )

    private val reddit = AppConfig(
        displayName = "Reddit",
        packageName = RedditNavigation.PACKAGE,
        activityName = RedditNavigation.ACTIVITY,
        barResourceName = null,
        anchorResourceName = null,
        requiredTabs = emptySet(),
        targetVersion = "2026.44.0",
    )

    private val xiaomiStore = AppConfig(
        displayName = "XiaomiStore",
        packageName = "com.xiaomi.shop",
        activityName = "com.xiaomi.shop2.activity.MainActivity",
        barResourceName = null,
        anchorResourceName = null,
        requiredTabs = setOf(
            TabKey.HOME, TabKey.CATEGORY, TabKey.SERVICE, TabKey.CART, TabKey.PROFILE
        ),
        targetVersion = "5.52.0.20260423.r1 (20260423)",
        navigationLayerResourceNames = setOf(
            "main_bottom_tab_shadow", "main_bottom_tab_bg"
        ),
        fallbackTabOrder = listOf(
            TabKey.HOME, TabKey.CATEGORY, TabKey.SERVICE, TabKey.CART, TabKey.PROFILE
        )
    )

    private val xiaomiWallet = AppConfig(
        displayName = "XiaomiWallet",
        packageName = "com.mipay.wallet",
        activityName = "com.xiaomi.jr.app.MiFinanceActivity",
        barResourceName = "flutter_container",
        anchorResourceName = null,
        requiredTabs = setOf(
            TabKey.HOME, TabKey.SAVINGS, TabKey.SHORT_DRAMA, TabKey.LOAN, TabKey.PROFILE
        ),
        targetVersion = "6.110.0.5679.2731 (20577679)",
        fallbackTabOrder = listOf(
            TabKey.HOME, TabKey.SAVINGS, TabKey.SHORT_DRAMA, TabKey.LOAN, TabKey.PROFILE
        )
    )

    private val xiaomiHealth = AppConfig(
        displayName = "XiaomiHealth",
        packageName = "com.mi.health",
        activityName = "com.xiaomi.fitness.main.MainActivity",
        barResourceName = "main_fl_bottom_container",
        anchorResourceName = null,
        requiredTabs = setOf(
            TabKey.HEALTH, TabKey.WORKOUT, TabKey.DEVICE, TabKey.PROFILE
        ),
        targetVersion = "3.59.1",
        fallbackTabOrder = listOf(
            TabKey.HEALTH, TabKey.WORKOUT, TabKey.DEVICE, TabKey.PROFILE
        )
    )

    /** The watch-face market is rendered by the app's YRN host activity. */
    private val xiaomiHealthWatchFaceMarket = AppConfig(
        displayName = "XiaomiHealthWatchFaceMarket",
        packageName = "com.mi.health",
        activityName = "com.xiaomi.yrn.controller.ui.YRNCMainActivity",
        intentDataContains = "/dial/DialMarket",
        barResourceName = null,
        anchorResourceName = null,
        requiredTabs = setOf(TabKey.FACE_HOME, TabKey.FACE_CATEGORY, TabKey.FACE_MINE),
        targetVersion = "3.59.1",
        fallbackTabOrder = listOf(TabKey.FACE_HOME, TabKey.FACE_CATEGORY, TabKey.FACE_MINE),
        coordinateTabSurface = true
    )

    private val luckinCoffee = AppConfig(
        displayName = "LuckinCoffee",
        packageName = "com.lucky.luckyclient",
        activityName = "com.lucky.luckincoffee.MainActivity",
        barResourceName = "c_bottom_tab",
        anchorResourceName = null,
        requiredTabs = setOf(
            TabKey.HOME, TabKey.COFFEE_MENU, TabKey.ENJOY, TabKey.MEMBERSHIP, TabKey.PROFILE
        ),
        targetVersion = "5.5.92 (5592)",
        navigationLayerResourceNames = setOf("iv_tab_bg"),
        fallbackTabOrder = listOf(
            TabKey.HOME, TabKey.COFFEE_MENU, TabKey.ENJOY, TabKey.MEMBERSHIP, TabKey.PROFILE
        ),
        pageContentResourceName = "fl_page_container"
    )

    private val tencentMeeting = AppConfig(
        displayName = "Tencent Meeting",
        packageName = "com.tencent.wemeet.app",
        activityName = "com.tencent.wemeet.sdk.meeting.premeeting.home.HomeActivity",
        barResourceName = null,
        anchorResourceName = null,
        requiredTabs = emptySet(),
        targetVersion = "3.47.2.410 (2024081672)"
    )

    private val douShengSheng = AppConfig(
        displayName = "DouShengSheng",
        packageName = DouShengShengNavigation.PACKAGE,
        activityName = DouShengShengNavigation.ACTIVITY,
        barResourceName = null,
        anchorResourceName = null,
        requiredTabs = emptySet(),
        targetVersion = "38.3.6 (380307)"
    )

    private val meituan = AppConfig(
        displayName = "Meituan",
        packageName = MeituanNavigation.MAIN_PACKAGE,
        activityName = MeituanNavigation.MAIN_ACTIVITY,
        barResourceName = null,
        anchorResourceName = null,
        requiredTabs = emptySet(),
        targetVersion = "12.68.202 (1200680202)"
    )

    private val meituanTakeout = AppConfig(
        displayName = "Meituan Takeout",
        packageName = MeituanNavigation.TAKEOUT_PACKAGE,
        activityName = MeituanNavigation.TAKEOUT_ACTIVITY,
        barResourceName = null,
        anchorResourceName = null,
        requiredTabs = emptySet(),
        targetVersion = "8.85.1 (800850001)",
        navigationLayerResourceNames = setOf("indicator_bg_container")
    )

    private val jd = AppConfig(
        displayName = "JD",
        packageName = JdNavigation.PACKAGE,
        activityName = JdNavigation.ACTIVITY,
        barResourceName = null,
        anchorResourceName = null,
        requiredTabs = emptySet(),
        targetVersion = "16.1.50 (102918)"
    )

    private val alipay = AppConfig(
        displayName = "Alipay",
        packageName = AlipayNavigation.PACKAGE,
        activityName = AlipayNavigation.ACTIVITY,
        barResourceName = null,
        anchorResourceName = null,
        requiredTabs = emptySet(),
        targetVersion = "12.12.56.8000 (212470)"
    )

    private val wechat = AppConfig(
        displayName = "WeChat",
        packageName = WeChatNavigation.PACKAGE,
        activityName = WeChatNavigation.ACTIVITY,
        barResourceName = null,
        anchorResourceName = null,
        requiredTabs = emptySet(),
        targetVersion = "8.0.79–8.0.80 (3220)"
    )

    private val pinduoduo = AppConfig(
        displayName = "Pinduoduo",
        packageName = PinduoduoNavigation.PACKAGE,
        activityName = PinduoduoNavigation.ACTIVITY,
        barResourceName = null,
        anchorResourceName = null,
        requiredTabs = emptySet(),
        targetVersion = "8.29.0"
    )

    private val pinduoduoMainFrame = pinduoduo.copy(
        activityName = "com.xunmeng.pinduoduo.ui.activity.MainFrameActivity"
    )

    private val instagram = AppConfig(
        displayName = "Instagram",
        packageName = InstagramNavigation.PACKAGE,
        activityName = InstagramNavigation.ACTIVITY,
        barResourceName = "tab_bar",
        anchorResourceName = null,
        requiredTabs = emptySet(),
        targetVersion = "453.0.0.55.79",
        navigationLayerResourceNames = setOf("tab_bar_shadow", "layout_bottom_searchbar")
    )

    private val twitter = AppConfig(
        displayName = "X",
        packageName = XNavigation.PACKAGE,
        activityName = XNavigation.ACTIVITY,
        barResourceName = null,
        anchorResourceName = null,
        requiredTabs = emptySet(),
        targetVersion = "12.37.2-prod.01 (312372001)"
    )

    private val pinterest = AppConfig(
        displayName = "Pinterest",
        packageName = PinterestNavigation.PACKAGE,
        activityName = PinterestNavigation.ACTIVITY,
        barResourceName = "bottom_nav_bar",
        anchorResourceName = null,
        requiredTabs = emptySet(),
        targetVersion = "14.42.0 (14428030)",
    )

    private val github = AppConfig(
        displayName = "GitHub",
        packageName = GitHubNavigation.PACKAGE,
        activityName = GitHubNavigation.ACTIVITY,
        barResourceName = "navigation_bar",
        anchorResourceName = null,
        requiredTabs = emptySet(),
        targetVersion = "1.282.0 (953)"
    )

    private val sessions = WeakHashMap<Activity, Session>()

    internal fun onRedditNavigationChanged(activity: Activity) {
        synchronized(sessions) { sessions[activity] }?.onRedditNavigationChanged()
    }

    internal fun onGitHubNavigationChanged(activity: Activity) {
        synchronized(sessions) { sessions[activity] }?.onGitHubNavigationChanged()
    }

    private val cmbBank = AppConfig(
        displayName = "CMB Bank",
        packageName = CmbBankNavigation.PACKAGE,
        activityName = CmbBankNavigation.ACTIVITY,
        barResourceName = "tab",
        anchorResourceName = null,
        requiredTabs = emptySet(),
        targetVersion = "14.4.6 (1447)"
    )

    @JvmStatic
    fun installCmbBank(
        module: XposedModule,
        blurRadius: Int,
        labelMode: String,
        navigationStyle: String,
        advancedMaterial: Boolean,
        colorMode: String,
        accentColor: Int = 0
    ) {
        ImmersiveNavigationHooks.install(module)
        // The protected Activity is unavailable in the package callback's ClassLoader.
        // Instrumentation supplies the actual instance after the shield has loaded it.
        for (name in listOf("callActivityOnResume", "callActivityOnPause", "callActivityOnDestroy")) {
            val method = Instrumentation::class.java.getDeclaredMethod(name, Activity::class.java)
            module.hook(method)
                .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                .intercept { chain ->
                    val activity = chain.getArg(0) as? Activity
                    val matches = activity?.packageName == cmbBank.packageName &&
                        activity.javaClass.name == cmbBank.activityName
                    if (matches && name == "callActivityOnDestroy") {
                        synchronized(sessions) { sessions.remove(activity) }?.destroy()
                    }
                    val result = chain.proceed()
                    if (matches) {
                        when (name) {
                            "callActivityOnResume" -> synchronized(sessions) {
                                sessions.getOrPut(activity) {
                                    Session(module, activity, cmbBank, blurRadius.coerceIn(0, 40),
                                        labelMode, navigationStyle, advancedMaterial, colorMode, accentColor, null)
                                }
                            }.resume()
                            "callActivityOnPause" -> synchronized(sessions) { sessions[activity] }?.pause()
                        }
                    }
                    result
                }
        }
        btm.m.os4.systemuihook.HookModuleLogger.log(module, Log.INFO, TAG,
            "Hooks installed for ${cmbBank.displayName} ${cmbBank.targetVersion}")
    }

    @JvmStatic
    @Throws(ReflectiveOperationException::class)
    fun installXiaohongshu(
        module: XposedModule,
        loader: ClassLoader,
        blurRadius: Int,
        labelMode: String,
        navigationStyle: String,
        advancedMaterial: Boolean,
        colorMode: String,
        accentColor: Int = 0
    ) = install(module, loader, xiaohongshu, blurRadius, labelMode, navigationStyle, advancedMaterial, colorMode, accentColor)

    @JvmStatic
    @Throws(ReflectiveOperationException::class)
    fun installTim(
        module: XposedModule,
        loader: ClassLoader,
        blurRadius: Int,
        labelMode: String,
        navigationStyle: String,
        advancedMaterial: Boolean,
        colorMode: String,
        accentColor: Int = 0
    ) = install(module, loader, tim, blurRadius, labelMode, navigationStyle, advancedMaterial, colorMode, accentColor)

    @JvmStatic
    @Throws(ReflectiveOperationException::class)
    fun installQQ(
        module: XposedModule,
        loader: ClassLoader,
        blurRadius: Int,
        labelMode: String,
        navigationStyle: String,
        advancedMaterial: Boolean,
        colorMode: String,
        accentColor: Int = 0,
        showBadges: Boolean = true
    ) {
        // QQ's qfix/alias activity path can bypass the app ClassLoader hook even
        // when SplashActivity resolves successfully. Instrumentation receives the
        // actual resumed Activity instance and is the stable lifecycle boundary.
        for (name in listOf("callActivityOnResume", "callActivityOnPause", "callActivityOnDestroy")) {
            val method = Instrumentation::class.java.getDeclaredMethod(name, Activity::class.java)
            module.hook(method)
                .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                .setId("qq-navigation:instrumentation:$name")
                .intercept { chain ->
                    val activity = chain.getArg(0) as? Activity
                    val matches = activity?.packageName == qq.packageName &&
                        (activity.javaClass.name == qq.activityName ||
                            activity.javaClass.superclass?.name == qq.activityName)
                    if (matches && name == "callActivityOnDestroy") {
                        synchronized(sessions) { sessions.remove(activity) }?.destroy()
                    }
                    val result = chain.proceed()
                    if (matches) {
                        when (name) {
                            "callActivityOnResume" -> synchronized(sessions) {
                                sessions.getOrPut(activity) {
                                    Session(module, activity, qq, blurRadius.coerceIn(0, 40),
                                        labelMode, navigationStyle, advancedMaterial, colorMode, accentColor, null, showBadges)
                                }
                            }.resume()
                            "callActivityOnPause" -> synchronized(sessions) { sessions[activity] }?.pause()
                        }
                    }
                    result
                }
        }
        btm.m.os4.systemuihook.HookModuleLogger.log(module, Log.INFO, TAG, "QQ navigation using instrumentation lifecycle fallback")
    }

    @JvmStatic
    @Throws(ReflectiveOperationException::class)
    fun installCloudMusic(
        module: XposedModule,
        loader: ClassLoader,
        blurRadius: Int,
        labelMode: String,
        navigationStyle: String,
        advancedMaterial: Boolean,
        colorMode: String,
        accentColor: Int = 0
    ) {
        install(module, loader, cloudMusic, blurRadius, labelMode, navigationStyle, advancedMaterial, colorMode, accentColor)
        installCloudMusicMiniPlayerHook(module)
    }

    @JvmStatic
    @Throws(ReflectiveOperationException::class)
    fun installQQMusic(
        module: XposedModule,
        loader: ClassLoader,
        blurRadius: Int,
        labelMode: String,
        navigationStyle: String,
        advancedMaterial: Boolean,
        colorMode: String,
        accentColor: Int = 0
    ) {
        install(module, loader, qqMusic, blurRadius, labelMode, navigationStyle, advancedMaterial, colorMode, accentColor)
        val clipLayout = Class.forName(
            "com.tencent.qqmusic.ui.minibar.ClipBottomConstraintLayout",
            false,
            loader
        )
        val setClipBottom = clipLayout.getDeclaredMethod(
            "setClipBottom",
            Float::class.javaPrimitiveType
        ).apply { isAccessible = true }
        module.hook(setClipBottom)
            .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
            .intercept { chain -> chain.proceed(arrayOf<Any>(0f)) }
        installQQMusicMainDeskLayoutHook(module)
    }

    @JvmStatic
    @Throws(ReflectiveOperationException::class)
    fun installWeibo(
        module: XposedModule,
        loader: ClassLoader,
        blurRadius: Int,
        labelMode: String,
        navigationStyle: String,
        advancedMaterial: Boolean,
        colorMode: String,
        accentColor: Int = 0
    ) = install(module, loader, weibo, blurRadius, labelMode, navigationStyle, advancedMaterial, colorMode, accentColor)

    @JvmStatic
    @Throws(ReflectiveOperationException::class)
    fun installAppleMusic(
        module: XposedModule,
        loader: ClassLoader,
        blurRadius: Int,
        labelMode: String,
        navigationStyle: String,
        advancedMaterial: Boolean,
        colorMode: String,
        accentColor: Int = 0
    ) = install(module, loader, appleMusic, blurRadius, labelMode, navigationStyle, advancedMaterial, colorMode, accentColor)

    @JvmStatic
    @Throws(ReflectiveOperationException::class)
    fun installReddit(
        module: XposedModule,
        loader: ClassLoader,
        blurRadius: Int,
        labelMode: String,
        navigationStyle: String,
        advancedMaterial: Boolean,
        colorMode: String,
        accentColor: Int = 0
    ) {
        RedditNavigation.install(module, loader)
        ImmersiveNavigationHooks.install(module)
        install(module, loader, reddit, blurRadius, labelMode, navigationStyle, advancedMaterial, colorMode, accentColor)
    }

    @JvmStatic
    @Throws(ReflectiveOperationException::class)
    fun installXiaomiStore(
        module: XposedModule,
        loader: ClassLoader,
        blurRadius: Int,
        labelMode: String,
        navigationStyle: String,
        advancedMaterial: Boolean,
        colorMode: String,
        accentColor: Int = 0
    ) = install(module, loader, xiaomiStore, blurRadius, labelMode, navigationStyle, advancedMaterial, colorMode, accentColor)

    @JvmStatic
    @Throws(ReflectiveOperationException::class)
    fun installXiaomiHealth(
        module: XposedModule,
        loader: ClassLoader,
        blurRadius: Int,
        labelMode: String,
        navigationStyle: String,
        advancedMaterial: Boolean,
        colorMode: String,
        accentColor: Int = 0
    ) = install(module, loader, xiaomiHealth, blurRadius, labelMode, navigationStyle, advancedMaterial, colorMode, accentColor)

    @JvmStatic
    @Throws(ReflectiveOperationException::class)
    fun installXiaomiHealthWatchFaceMarket(
        module: XposedModule,
        loader: ClassLoader,
        blurRadius: Int,
        labelMode: String,
        navigationStyle: String,
        advancedMaterial: Boolean,
        colorMode: String,
        accentColor: Int = 0
    ) = install(module, loader, xiaomiHealthWatchFaceMarket, blurRadius, labelMode, navigationStyle, advancedMaterial, colorMode, accentColor)

    @JvmStatic
    @Throws(ReflectiveOperationException::class)
    fun installLuckinCoffee(
        module: XposedModule,
        loader: ClassLoader,
        blurRadius: Int,
        labelMode: String,
        navigationStyle: String,
        advancedMaterial: Boolean,
        colorMode: String,
        accentColor: Int = 0
    ) {
        if (runCatching {
                install(module, loader, luckinCoffee, blurRadius, labelMode, navigationStyle, advancedMaterial, colorMode)
            }.isSuccess
        ) return
        val loadClass = ClassLoader::class.java.getDeclaredMethod(
            "loadClass", String::class.java, Boolean::class.javaPrimitiveType
        ).apply { isAccessible = true }
        var installed = false
        module.hook(loadClass)
            .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
            .intercept { chain ->
                val result = chain.proceed()
                if (!installed && chain.getArg(0) == luckinCoffee.activityName &&
                    result is Class<*>
                ) {
                    synchronized(luckinCoffee) {
                        if (!installed) {
                            runCatching {
                                install(
                                    module, result.classLoader, luckinCoffee,
                                    blurRadius, labelMode, navigationStyle, advancedMaterial, colorMode, accentColor
                                )
                            }.onSuccess { installed = true }
                                .onFailure { error ->
                                    btm.m.os4.systemuihook.HookModuleLogger.log(module, Log.WARN, TAG, "LuckinCoffee class loader not ready", error)
                                }
                        }
                    }
                }
                result
            }
        btm.m.os4.systemuihook.HookModuleLogger.log(module, Log.INFO, TAG, "Waiting for LuckinCoffee protected activity class")
    }

    @JvmStatic
    @Throws(ReflectiveOperationException::class)
    fun installTencentMeeting(
        module: XposedModule,
        loader: ClassLoader,
        blurRadius: Int,
        labelMode: String,
        navigationStyle: String,
        advancedMaterial: Boolean,
        colorMode: String,
        accentColor: Int = 0
    ) = install(module, loader, tencentMeeting, blurRadius, labelMode, navigationStyle, advancedMaterial, colorMode, accentColor)

    @JvmStatic
    fun installDouShengSheng(
        module: XposedModule, loader: ClassLoader, blurRadius: Int, labelMode: String,
        navigationStyle: String, advancedMaterial: Boolean, colorMode: String, accentColor: Int = 0
    ) {
        ImmersiveNavigationHooks.install(module)
        install(module, loader, douShengSheng, blurRadius, labelMode, navigationStyle, advancedMaterial, colorMode, accentColor)
    }

    @JvmStatic
    fun installMeituan(
        module: XposedModule, loader: ClassLoader, blurRadius: Int, labelMode: String,
        navigationStyle: String, advancedMaterial: Boolean, colorMode: String, accentColor: Int = 0
    ) {
        ImmersiveNavigationHooks.install(module)
        install(module, loader, meituan, blurRadius, labelMode, navigationStyle, advancedMaterial, colorMode, accentColor)
    }

    @JvmStatic
    fun installMeituanTakeout(
        module: XposedModule, loader: ClassLoader, blurRadius: Int, labelMode: String,
        navigationStyle: String, advancedMaterial: Boolean, colorMode: String, accentColor: Int = 0
    ) {
        ImmersiveNavigationHooks.install(module)
        install(module, loader, meituanTakeout, blurRadius, labelMode, navigationStyle, advancedMaterial, colorMode, accentColor)
    }

    @JvmStatic
    fun installJd(
        module: XposedModule,
        loader: ClassLoader,
        blurRadius: Int,
        labelMode: String,
        navigationStyle: String,
        advancedMaterial: Boolean,
        colorMode: String,
        accentColor: Int = 0,
        showBadges: Boolean = true
    ) {
        ImmersiveNavigationHooks.install(module)
        for (name in listOf("callActivityOnResume", "callActivityOnPause", "callActivityOnDestroy")) {
            val method = Instrumentation::class.java.getDeclaredMethod(name, Activity::class.java)
            module.hook(method)
                .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                .setId("jd-navigation:instrumentation:$name")
                .intercept { chain ->
                    val activity = chain.getArg(0) as? Activity
                    val matches = activity?.packageName == jd.packageName &&
                        activity.javaClass.name == jd.activityName
                    if (matches && name == "callActivityOnDestroy") {
                        synchronized(sessions) { sessions.remove(activity) }?.destroy()
                    }
                    val result = chain.proceed()
                    if (matches) {
                        when (name) {
                            "callActivityOnResume" -> synchronized(sessions) {
                                sessions.getOrPut(activity) {
                                    Session(
                                        module, activity, jd, blurRadius.coerceIn(0, 40),
                                        labelMode, navigationStyle, advancedMaterial, colorMode,
                                        accentColor, null, showBadges
                                    )
                                }
                            }.resume()
                            "callActivityOnPause" -> synchronized(sessions) { sessions[activity] }?.pause()
                        }
                    }
                    result
                }
        }
        btm.m.os4.systemuihook.HookModuleLogger.log(
            module, Log.INFO, TAG, "Hooks installed for ${jd.displayName} ${jd.targetVersion}"
        )
    }

    @JvmStatic
    fun installAlipay(
        module: XposedModule,
        loader: ClassLoader,
        blurRadius: Int,
        labelMode: String,
        navigationStyle: String,
        advancedMaterial: Boolean,
        colorMode: String,
        accentColor: Int = 0,
        showBadges: Boolean = true
    ) {
        ImmersiveNavigationHooks.install(module)
        // Alipay's AlipayLogin delegates through Quinox LauncherActivity & DexAOP stubs;
        // Instrumentation receives the actual resumed Activity instance reliably.
        for (name in listOf("callActivityOnResume", "callActivityOnPause", "callActivityOnDestroy")) {
            val method = Instrumentation::class.java.getDeclaredMethod(name, Activity::class.java)
            module.hook(method)
                .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                .setId("alipay-navigation:instrumentation:$name")
                .intercept { chain ->
                    val activity = chain.getArg(0) as? Activity
                    val matches = activity?.packageName == alipay.packageName &&
                        activity.javaClass.name == alipay.activityName
                    if (matches && name == "callActivityOnDestroy") {
                        synchronized(sessions) { sessions.remove(activity) }?.destroy()
                    }
                    val result = chain.proceed()
                    if (matches) {
                        when (name) {
                            "callActivityOnResume" -> synchronized(sessions) {
                                sessions.getOrPut(activity) {
                                    Session(
                                        module, activity, alipay, blurRadius.coerceIn(0, 40),
                                        labelMode, navigationStyle, advancedMaterial, colorMode,
                                        accentColor, null, showBadges
                                    )
                                }
                            }.resume()
                            "callActivityOnPause" -> synchronized(sessions) { sessions[activity] }?.pause()
                        }
                    }
                    result
                }
        }
        btm.m.os4.systemuihook.HookModuleLogger.log(
            module, Log.INFO, TAG, "Hooks installed for ${alipay.displayName} ${alipay.targetVersion}"
        )
    }

    @JvmStatic
    @Throws(ReflectiveOperationException::class)
    fun installWeChat(
        module: XposedModule,
        loader: ClassLoader,
        blurRadius: Int,
        labelMode: String,
        navigationStyle: String,
        advancedMaterial: Boolean,
        colorMode: String,
        accentColor: Int = 0,
        showBadges: Boolean = true
    ) {
        ImmersiveNavigationHooks.install(module)
        // WeChat's Tinker hotfix replaces LoadedApk.mClassLoader with a DelegateLastClassLoader
        // inside Application.attachBaseContext after onPackageLoaded runs. Hooking Instrumentation
        // receives the live LauncherUI instance regardless of which ClassLoader loaded it.
        for (name in listOf("callActivityOnResume", "callActivityOnPause", "callActivityOnDestroy")) {
            val method = Instrumentation::class.java.getDeclaredMethod(name, Activity::class.java)
            module.hook(method)
                .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                .setId("wechat-navigation:instrumentation:$name")
                .intercept { chain ->
                    val activity = chain.getArg(0) as? Activity
                    val matches = activity?.packageName == wechat.packageName &&
                        activity.javaClass.name == wechat.activityName
                    if (matches && name == "callActivityOnDestroy") {
                        synchronized(sessions) { sessions.remove(activity) }?.destroy()
                    }
                    val result = chain.proceed()
                    if (matches) {
                        when (name) {
                            "callActivityOnResume" -> synchronized(sessions) {
                                sessions.getOrPut(activity) {
                                    Session(
                                        module,
                                        activity,
                                        wechat,
                                        blurRadius.coerceIn(0, 40),
                                        labelMode,
                                        navigationStyle,
                                        advancedMaterial,
                                        colorMode,
                                        accentColor,
                                        null,
                                        showBadges
                                    )
                                }
                            }.resume()
                            "callActivityOnPause" -> synchronized(sessions) { sessions[activity] }?.pause()
                        }
                    }
                    result
                }
        }
        btm.m.os4.systemuihook.HookModuleLogger.log(
            module, Log.INFO, TAG, "Hooks installed for ${wechat.displayName} ${wechat.targetVersion}"
        )
    }

    @JvmStatic
    @Throws(ReflectiveOperationException::class)
    fun installPinduoduo(
        module: XposedModule,
        loader: ClassLoader,
        blurRadius: Int,
        labelMode: String,
        navigationStyle: String,
        advancedMaterial: Boolean,
        colorMode: String,
        accentColor: Int = 0
    ) {
        install(module, loader, pinduoduo, blurRadius, labelMode, navigationStyle, advancedMaterial, colorMode, accentColor)
        runCatching {
            install(module, loader, pinduoduoMainFrame, blurRadius, labelMode, navigationStyle, advancedMaterial, colorMode, accentColor)
        }
    }

    @JvmStatic
    @Throws(ReflectiveOperationException::class)
    fun installInstagram(
        module: XposedModule,
        loader: ClassLoader,
        blurRadius: Int,
        labelMode: String,
        navigationStyle: String,
        advancedMaterial: Boolean,
        colorMode: String,
        accentColor: Int = 0
    ) = install(module, loader, instagram, blurRadius, labelMode, navigationStyle, advancedMaterial, colorMode, accentColor)

    @JvmStatic
    fun installPinterest(
        module: XposedModule,
        loader: ClassLoader,
        blurRadius: Int,
        labelMode: String,
        navigationStyle: String,
        advancedMaterial: Boolean,
        colorMode: String,
        accentColor: Int = 0,
    ) {
        PinterestNavigation.validate(loader)
        ImmersiveNavigationHooks.install(module)
        install(module, loader, pinterest, blurRadius, labelMode, navigationStyle, advancedMaterial, colorMode, accentColor)
    }

    @JvmStatic
    @Throws(ReflectiveOperationException::class)
    fun installX(
        module: XposedModule,
        loader: ClassLoader,
        blurRadius: Int,
        labelMode: String,
        navigationStyle: String,
        advancedMaterial: Boolean,
        colorMode: String,
        accentColor: Int = 0
    ) {
        XNavigation.install(module, loader)
        ImmersiveNavigationHooks.install(module)
        install(module, loader, twitter, blurRadius, labelMode, navigationStyle, advancedMaterial, colorMode, accentColor)
    }

    @JvmStatic
    @Throws(ReflectiveOperationException::class)
    fun installGitHub(
        module: XposedModule,
        loader: ClassLoader,
        blurRadius: Int,
        labelMode: String,
        navigationStyle: String,
        advancedMaterial: Boolean,
        colorMode: String,
        accentColor: Int = 0
    ) {
        GitHubNavigation.install(module, loader)
        ImmersiveNavigationHooks.install(module)
        install(module, loader, github, blurRadius, labelMode, navigationStyle, advancedMaterial, colorMode, accentColor)
    }

    @JvmStatic
    @Throws(ReflectiveOperationException::class)
    fun installXiaomiWallet(
        module: XposedModule,
        loader: ClassLoader,
        blurRadius: Int,
        labelMode: String,
        navigationStyle: String,
        advancedMaterial: Boolean,
        colorMode: String,
        visibleTabs: Set<String>,
        accentColor: Int = 0
    ) {
        installWalletTextureRenderMode(module, loader)
        install(
            module,
            loader,
            xiaomiWallet,
            blurRadius,
            labelMode,
            navigationStyle,
            advancedMaterial,
            colorMode,
            accentColor,
            visibleTabs
        )
    }

    private fun installWalletTextureRenderMode(module: XposedModule, loader: ClassLoader) {
        val renderModeClass = Class.forName(
            "io.flutter.embedding.android.RenderMode",
            false,
            loader
        )
        val textureMode = renderModeClass.enumConstants.first {
            (it as Enum<*>).name == "texture"
        }
        val builderClass = Class.forName(
            "io.flutter.embedding.android.FlutterFragment\$NewEngineInGroupFragmentBuilder",
            false,
            loader
        )
        val renderMode = builderClass.getDeclaredMethod("renderMode", renderModeClass).apply {
            isAccessible = true
        }
        module.hook(renderMode)
            .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
            .intercept { chain -> chain.proceed(arrayOf(textureMode)) }
        btm.m.os4.systemuihook.HookModuleLogger.log(module, Log.INFO, TAG, "XiaomiWallet Flutter TextureView render hook installed")
    }

    private fun installCloudMusicMiniPlayerHook(module: XposedModule) {
        val onLayout = LinearLayout::class.java.declaredMethods.first {
            it.name == "onLayout" && it.parameterCount == 5
        }.apply { isAccessible = true }
        module.hook(onLayout)
            .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
            .intercept { chain ->
                val result = chain.proceed()
                val view = chain.thisObject as? LinearLayout
                if (view != null && isCloudMusicMiniPlayer(view)) {
                    view.post { dispatchCloudMusicMiniPlayerLayout(view) }
                }
                result
            }
        btm.m.os4.systemuihook.HookModuleLogger.log(module, Log.INFO, TAG, "CloudMusic minPlayerBarContainer onLayout hook installed")
    }

    private fun isCloudMusicMiniPlayer(view: View): Boolean {
        if (view.id == View.NO_ID || view.context.packageName != cloudMusic.packageName) return false
        return runCatching { view.resources.getResourceEntryName(view.id) }.getOrNull() ==
            "minPlayerBarContainer"
    }

    private fun isQQMusicMainDeskRoot(view: View): Boolean {
        if (view.id == View.NO_ID || view.context.packageName != qqMusic.packageName) return false
        return runCatching { view.resources.getResourceEntryName(view.id) }.getOrNull() ==
            "fxu"
    }

    private fun installQQMusicMainDeskLayoutHook(module: XposedModule) {
        val onLayout = android.widget.RelativeLayout::class.java.declaredMethods.first {
            it.name == "onLayout" && it.parameterCount == 5
        }.apply { isAccessible = true }
        module.hook(onLayout)
            .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
            .intercept { chain ->
                val result = chain.proceed()
                val root = chain.thisObject as? ViewGroup
                if (root != null && isQQMusicMainDeskRoot(root)) {
                    dispatchQQMusicMainDeskLayout(root)
                }
                result
            }
    }

    private fun dispatchQQMusicMainDeskLayout(root: ViewGroup) {
        val session = synchronized(sessions) {
            sessions.values.firstOrNull { it.ownsQQMusicMainDeskRoot(root) }
        }
        session?.onQQMusicMainDeskRootLayout(root)
    }

    private fun dispatchCloudMusicMiniPlayerLayout(view: View) {
        val session = synchronized(sessions) {
            sessions.values.firstOrNull { it.ownsCloudMusicView(view) }
        }
        session?.onCloudMusicMiniPlayerLayout(view)
    }

    private fun install(
        module: XposedModule,
        loader: ClassLoader,
        config: AppConfig,
        blurRadius: Int,
        labelMode: String,
        navigationStyle: String,
        advancedMaterial: Boolean,
        colorMode: String,
        accentColor: Int = 0,
        visibleTabs: Set<String>? = null,
        showBadges: Boolean = false
    ) {
        val activityClass = Class.forName(config.activityName, false, loader)
        val onResume = findMethod(activityClass, "onResume")
        val onPause = findMethod(activityClass, "onPause")
        val onDestroy = findMethod(activityClass, "onDestroy")

        module.hook(onResume)
            .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
            .intercept { chain ->
                val result = chain.proceed()
                val activity = chain.thisObject as? Activity
                if (activity != null && matchesActivity(activityClass, activity, config)) {
                    synchronized(sessions) {
                        sessions.getOrPut(activity) {
                            Session(
                                module,
                                activity,
                                config,
                                blurRadius.coerceIn(0, 40),
                                labelMode,
                                navigationStyle,
                                advancedMaterial,
                                colorMode,
                                accentColor,
                                visibleTabs,
                                showBadges
                            )
                        }
                    }.resume()
                }
                result
            }

        module.hook(onPause)
            .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
            .intercept { chain ->
                val result = chain.proceed()
                val activity = chain.thisObject as? Activity
                if (activity != null && matchesActivity(activityClass, activity, config)) {
                    synchronized(sessions) { sessions[activity] }?.pause()
                }
                result
            }

        module.hook(onDestroy)
            .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
            .intercept { chain ->
                val activity = chain.thisObject as? Activity
                if (activity != null && matchesActivity(activityClass, activity, config)) {
                    synchronized(sessions) { sessions.remove(activity) }?.destroy()
                }
                chain.proceed()
            }

        btm.m.os4.systemuihook.HookModuleLogger.log(module, Log.INFO, TAG, "Hooks installed for ${config.displayName} ${config.targetVersion}")
    }

    private fun matchesActivity(type: Class<*>, activity: Activity, config: AppConfig): Boolean {
        if (!type.isInstance(activity)) return false
        config.intentDataContains?.let { token ->
            val route = activity.intent?.dataString ?: activity.intent?.getStringExtra("url").orEmpty()
            if (!route.contains(token, ignoreCase = true)) return false
        }
        val prefix = config.componentPrefix ?: return true
        return activity.intent?.component?.className?.startsWith(prefix) == true
    }

    private fun findMethod(type: Class<*>, name: String): Method {
        var current: Class<*>? = type
        while (current != null) {
            current.declaredMethods.firstOrNull { it.name == name && it.parameterCount == 0 }
                ?.let { return it.apply { isAccessible = true } }
            current = current.superclass
        }
        throw NoSuchMethodException("${type.name}#$name/0")
    }

    private class Session(
        private val module: XposedModule,
        private val activity: Activity,
        private val config: AppConfig,
        private val blurRadius: Int,
        private val labelMode: String,
        private val navigationStyle: String,
        private val advancedMaterial: Boolean,
        private val colorMode: String,
        private val accentColor: Int,
        private val visibleTabs: Set<String>?,
        private val showBadges: Boolean = false
    ) {
        private val verticalOffsetDp = NavigationOffsetSettings.effectiveOffset(
            module.getRemotePreferences(btm.m.os4.systemuihook.REMOTE_PREFERENCE_GROUP), config.packageName,
        )
        private val selectedIndex = mutableIntStateOf(0)
        private val isMeituan = config === meituan || config === meituanTakeout
        private val isJd = config === jd
        private val isAlipay = config === alipay
        // These adapters provide authoritative host state and share the existing restore/rebind path.
        private val isNativeViewNavigation = isMeituan || config === douShengSheng ||
            config === reddit || isJd || isAlipay
        private val weChatNavigation = if (config === wechat) WeChatNavigation.Detector(activity) else null
        private val weChatWindow = if (config === wechat) ImmersiveNavigationHooks.WindowLease(activity, true) else null
        private var weChatLastInsetMaintenanceAt = 0L
        private var weChatLastAttachCheckAt = 0L
        private val redditNavigation = if (config === reddit) RedditNavigation.Detector(activity) else null
        private val douShengShengNavigation = if (config === douShengSheng) DouShengShengNavigation() else null
        private val douShengShengIcons = if (config === douShengSheng) DouShengShengNavIcons(activity) else null
        private var douShengShengBackdropSource by mutableStateOf<View?>(null)
        private val meituanNavigation = if (isMeituan) MeituanNavigation(activity, config === meituanTakeout) else null
        private val jdNavigation = if (isJd) JdNavigation(activity) else null
        private val alipayNavigation = if (isAlipay) AlipayNavigation() else null
        private var jdBackdropSource by mutableStateOf<View?>(null)
        private var alipayBackdropSource by mutableStateOf<View?>(null)
        private var jdMainContent: ViewGroup? = null
        private var jdBlurTarget: ViewGroup? = null
        private var jdIsAiMode = false
        private var jdHiddenLayers: List<View> = emptyList()
        private var alipayTabContent: ViewGroup? = null
        private var alipayHiddenLayers: List<View> = emptyList()
        private var nativeViewLastInsetMaintenanceAt = 0L
        private var meituanTakeoutBackdropSource by mutableStateOf<View?>(null)
        private val meituanTakeoutOrderLayout = if (config === meituanTakeout) MeituanTakeoutOrderLayout() else null
        private val originalViews = linkedSetOf<View>()
        private val originalStates = IdentityHashMap<View, OriginalViewState>()
        private val originalContentBottomMargins = IdentityHashMap<View, Int>()
        private val originalContentPaddings = IdentityHashMap<View, IntArray>()
        private val originalContentLayoutWidths = IdentityHashMap<View, Int>()
        private val originalContentLayoutHeights = IdentityHashMap<View, Int>()
        private val originalContentBackgrounds = IdentityHashMap<View, Drawable?>()
        private val originalContentWillNotDraw = IdentityHashMap<ViewGroup, Boolean>()
        private val originalAppleBottomChromeAlphas = IdentityHashMap<View, Float>()
        private val originalClipStates = IdentityHashMap<ViewGroup, ClipState>()
        private val originalRelativeBottomRules = IdentityHashMap<View, RelativeBottomRules>()
        private var resumed = false
        private var attempts = 0
        private var originalBar: ViewGroup? = null
        // QQ's TabBarView is stable while a page is scrolling. Re-discovering it
        // from the whole view tree on every pre-draw makes the host miss frames.
        private var qqCachedDetection: DetectedBar? = null
        private var qqLastDetectionAt = 0L
        private var qqLastLabelCheckAt = 0L
        private var qqLastBadgeCheckAt = 0L
        private var qqDetectionDirty = true
        private var qqLastMaintenanceBar: ViewGroup? = null
        private var qqLastMaintenanceContent: ViewGroup? = null
        private var lastWeiboHierarchySearchAt = 0L
        private var lastXiaohongshuHierarchySearchAt = 0L
        private val xiaohongshuIcons = if (config === xiaohongshu) XiaohongshuNavIcons(activity) else null
        private val navigationMaterial = btm.m.liquidglass.NavigationMaterialSettings.effective(
            module.getRemotePreferences(btm.m.os4.systemuihook.REMOTE_PREFERENCE_GROUP),
            NavigationStyle.fromPreference(navigationStyle), config.packageName)
        private val navigationScale = NavigationScaleSettings.effective(
            module.getRemotePreferences(btm.m.os4.systemuihook.REMOTE_PREFERENCE_GROUP),
            config.packageName, NavigationStyle.fromPreference(navigationStyle))
        private val navigationCorners = NavigationCornerSettings.effective(
            module.getRemotePreferences(btm.m.os4.systemuihook.REMOTE_PREFERENCE_GROUP),
            config.packageName, NavigationStyle.fromPreference(navigationStyle))
        private val navigationLiquidGlassV27 = btm.m.liquidglass.NavigationLiquidGlassVersionSettings.isV27(
            module.getRemotePreferences(btm.m.os4.systemuihook.REMOTE_PREFERENCE_GROUP), config.packageName)
        private val hyperFloatingAccentEnabled = btm.m.liquidglass.HyperFloatingAccentSettings.isEnabled(
            module.getRemotePreferences(btm.m.os4.systemuihook.REMOTE_PREFERENCE_GROUP), config.packageName)
        private val hyperDockedAccentEnabled = btm.m.liquidglass.HyperDockedNavigationSettings.accentEnabled(
            module.getRemotePreferences(btm.m.os4.systemuihook.REMOTE_PREFERENCE_GROUP), config.packageName)
        private val xiaohongshuPublish = if (config === xiaohongshu) XiaohongshuPublishSettings.load(
            module.getRemotePreferences(btm.m.os4.systemuihook.REMOTE_PREFERENCE_GROUP)) else null
        private val redditCreate = if (config === reddit) RedditCreateSettings.load(
            module.getRemotePreferences(btm.m.os4.systemuihook.REMOTE_PREFERENCE_GROUP)) else null
        private var redditVisibilityFraction = 1f
        private var redditActionPosition = -1
        private var detectedTabs = emptyList<DetectedTab>()
        private var navigationTabs by mutableStateOf(emptyList<DetectedTab>())
        private var navigationAction by mutableStateOf<DetectedTab?>(null)
        private val meetingNavigation = if (config === tencentMeeting) TencentMeetingNavigation() else null
        private val cmbBankIcons = if (config === cmbBank) CmbBankNavIcons(activity) else null
        private val miHealthIcons = if (config === xiaomiHealth) MiHealthNavIcons(activity) else null
        private val pinduoduoNavigation = if (config.packageName == PinduoduoNavigation.PACKAGE) {
            PinduoduoNavigation.Detector(activity)
        } else null
        private var pinduoduoLastInsetMaintenanceAt = 0L
        private var pinduoduoSlide: NavigationSlideTransition? = null
        private val instagramNavigation = if (config.packageName == InstagramNavigation.PACKAGE) {
            InstagramNavigation.Detector(activity)
        } else null
        private var instagramLastInsetMaintenanceAt = 0L
        private val pinterestNavigation = if (config === pinterest) PinterestNavigation.Detector(activity) else null
        private var pinterestLastInsetMaintenanceAt = 0L
        private val xNavigation = if (config === twitter) XNavigation.Detector(activity) else null
        private var xLastInsetMaintenanceAt = 0L
        private val githubNavigation = if (config === github) GitHubNavigation.Detector(activity) else null
        private var githubLastInsetMaintenanceAt = 0L
        private var cmbBankPage: ViewGroup? = null
        private var cmbBankBackground: View? = null
        private var cmbRootListener: View.OnAttachStateChangeListener? = null
        private var nav: ComposeView? = null
        private var lifecycleOwner: InjectedLifecycleOwner? = null
        private var guardRoot: ViewGroup? = null
        private var guard: ViewTreeObserver.OnPreDrawListener? = null
        private var originalNavigationBarColor: Int? = null
        private var originalNavigationBarContrastEnforced: Boolean? = null
        private var originalSystemUiVisibility: Int? = null
        private var originallyDrawsSystemBarBackgrounds = false
        private var miniPlayer: View? = null
        private var originalMiniPlayerTranslationY = 0f
        private var originalMiniPlayerAlpha = 1f
        private var miniPlayerTranslationTarget: View? = null
        private var originalMiniPlayerTargetTranslationY = 0f
        private var appliedMiniPlayerOffset = 0f
        private var miniPlayerBackground: ComposeView? = null
        private var miniPlayerBackgroundHost: FrameLayout? = null
        private var lastQQMusicBottomLayers: String? = null
        private var applePlayerSheet: View? = null
        private var applePlayerSheetBehavior: Any? = null
        private var originalApplePlayerSheetState: Int? = null
        private var applePlayerSheetForcedHidden = false
        private var applePlayerExpansionRequested = false
        private var applePlayerExpansionObserved = false
        private var applePlayerCollapsedTop: Int? = null
        private val cloudMiniPlayerState = mutableStateOf(MusicMiniPlayerState())
        private val appleMiniPlayerState = mutableStateOf(MusicMiniPlayerState())
        private val qqMiniPlayerState = mutableStateOf(MusicMiniPlayerState())
        private var appleArtworkSignature: Long? = null
        private var appleArtworkRetryTitle = ""
        private var appleArtworkRetryUntil = 0L
        private var lastAppleArtworkCaptureAt = 0L

        fun ownsCloudMusicView(view: View): Boolean =
            config === cloudMusic && view.rootView === activity.window.decorView

        fun ownsQQMusicMainDeskRoot(view: View): Boolean =
            config === qqMusic && view.rootView === activity.window.decorView

        fun onCloudMusicMiniPlayerLayout(view: View) {
            if (miniPlayer !== view) {
                miniPlayer?.alpha = originalMiniPlayerAlpha
                resetMiniPlayerPosition()
                miniPlayer = view
                originalMiniPlayerTranslationY = view.translationY
                originalMiniPlayerAlpha = view.alpha
                updateMiniPlayerTranslationTarget(view)
                appliedMiniPlayerOffset = 0f
            }
            if (resumed) {
                (activity.findViewById<ViewGroup>(android.R.id.content))?.let {
                    syncCloudMusicMiniPlayer(it)
                }
            }
        }

        fun onQQMusicMainDeskRootLayout(root: ViewGroup) {
            if (!resumed || nav == null) return
            val pager = findResourceView(root, "main_desk_fragment_pager") ?: return
            if (pager.parent !== root) return

            releaseQQMusicPagerReservations(pager)
            forceQQMusicChildToParent(pager, root)
            forceQQMusicVisiblePageChain(pager)
        }

        fun onRedditNavigationChanged() {
            if (config !== reddit || !resumed) return
            activity.window.decorView.post {
                if (!resumed) return@post
                if (nav == null) attachOrRetry() else syncHostState()
            }
        }

        fun onGitHubNavigationChanged() {
            if (config !== github || !resumed) return
            activity.window.decorView.post {
                if (!resumed) return@post
                if (nav == null) attachOrRetry() else syncHostState()
            }
        }

        fun resume() {
            resumed = true
            if (config.packageName == PinduoduoNavigation.PACKAGE) {
                if (nav != null) syncHostState()
            } else if (config === twitter || config === github) {
                // A resumed Activity may still be showing a secondary X surface. Let the
                // Compose page flag and detector decide whether the overlay can be shown;
                // never expose the stale main-Tab overlay during that transition.
                xNavigation?.setActive(false)
                if (config === github) GitHubNavigation.setActive(activity, false)
                nav?.visibility = View.GONE
            } else {
                xNavigation?.setActive(nav != null, navigationOccupiedHeight())
                nav?.visibility = View.VISIBLE
            }
            attempts = 0
            activity.window.decorView.postDelayed(::attachOrRetry, 300L)
        }

        fun pause() {
            resumed = false
            pinduoduoSlide?.hideImmediately()
            xNavigation?.setActive(false)
            if (config === github) GitHubNavigation.setActive(activity, false)
            nav?.visibility = View.GONE
            resetMiniPlayerPosition()
            if (config === cmbBank || config === xiaohongshu || config === wechat || isNativeViewNavigation) destroy()
        }

        fun destroy() {
            pinduoduoSlide?.hideImmediately()
            pinduoduoSlide = null
            cmbRootListener?.let { guardRoot?.removeOnAttachStateChangeListener(it) }
            cmbRootListener = null
            guard?.let { listener ->
                guardRoot?.viewTreeObserver?.takeIf { it.isAlive }?.removeOnPreDrawListener(listener)
            }
            guard = null
            guardRoot = null
            nav?.let {
                it.disposeComposition()
                (it.parent as? ViewGroup)?.removeView(it)
            }
            nav = null
            meituanNavigation?.clear()
            weChatNavigation?.clear()
            weChatLastInsetMaintenanceAt = 0L
            weChatLastAttachCheckAt = 0L
            jdNavigation?.clear()
            alipayNavigation?.clear()
            jdBackdropSource = null
            alipayBackdropSource = null
            jdMainContent = null
            jdBlurTarget = null
            jdIsAiMode = false
            jdHiddenLayers = emptyList()
            alipayTabContent = null
            alipayHiddenLayers = emptyList()
            douShengShengNavigation?.clear()
            douShengShengIcons?.clear()
            douShengShengBackdropSource = null
            nativeViewLastInsetMaintenanceAt = 0L
            meituanTakeoutBackdropSource = null
            xiaohongshuIcons?.clear()
            lastXiaohongshuHierarchySearchAt = 0L
            pinduoduoNavigation?.clear()
            pinduoduoLastInsetMaintenanceAt = 0L
            instagramNavigation?.clear()
            instagramLastInsetMaintenanceAt = 0L
            pinterestNavigation?.clear()
            pinterestLastInsetMaintenanceAt = 0L
            xNavigation?.clear()
            xLastInsetMaintenanceAt = 0L
            githubNavigation?.clear()
            redditNavigation?.clear()
            if (config === github) GitHubNavigation.setActive(activity, false)
            githubLastInsetMaintenanceAt = 0L
            removeMiniPlayerBackground()
            lifecycleOwner?.destroy()
            lifecycleOwner = null
            restoreMiniPlayer()
            restoreHostContentSpace()
            restoreOriginalBar()
            cmbBankPage = null
            cmbBankBackground = null
            ImmersiveNavigationHooks.deactivate(activity)
            restoreSystemNavigationBar()
        }

        private fun attachOrRetry() {
            if (!resumed || activity.isFinishing || activity.isDestroyed || nav != null) return
            val content = activity.findViewById<FrameLayout>(android.R.id.content) ?: return
            val detected = detectBottomBar(content)
            if (detected == null) {
                if (config === wechat) {
                    installGuard(content)
                    return
                }
                if (++attempts < 40) content.postDelayed(::attachOrRetry, 300L)
                else btm.m.os4.systemuihook.HookModuleLogger.log(module, Log.WARN, TAG, "No ${config.displayName} bottom navigation found")
                return
            }

            try {
                originalBar = detected.container
                detectedTabs = detected.tabs
                if (config === xiaohongshu || config === reddit) navigationAction = detected.trailingAction
                if (config === qq) {
                    qqCachedDetection = detected
                    qqLastDetectionAt = android.os.SystemClock.uptimeMillis()
                    qqDetectionDirty = false
                }
                navigationTabs = if (config === xiaomiWallet) {
                    detectedTabs.filter { it.key.name in visibleTabs.orEmpty() }
                        .ifEmpty { detectedTabs }
                } else {
                    detectedTabs
                }
                var sourceView: View = detected.container
                while (sourceView.parent is View && sourceView.parent !== content) {
                    sourceView = sourceView.parent as View
                }
                if (sourceView === detected.container) sourceView = content

                rememberOriginalNavigationLayers(content, detected.container)
                config.navigationLayerResourceNames.forEach { rememberResourceView(content, it) }
                if (isJd) jdHiddenLayers.forEach(::rememberOriginalView)
                if (isAlipay) alipayHiddenLayers.forEach(::rememberOriginalView)
                if (config === meituanTakeout) maintainMeituanTakeoutSurface()
                if (config === cmbBank) cmbBankBackground?.let(::rememberOriginalView)
                config.miniPlayerResourceName?.let { resourceName ->
                    miniPlayer = findResourceView(content, resourceName)?.also {
                        originalMiniPlayerTranslationY = it.translationY
                        originalMiniPlayerAlpha = it.alpha
                        updateMiniPlayerTranslationTarget(it)
                    }
                }
                syncCloudMusicMiniPlayer(content)
                syncAppleMusicMiniPlayer(content)
                syncQQMusicMiniPlayer(content)
                if (config !== twitter && config !== tencentMeeting && config !== cmbBank && config !== wechat && !isNativeViewNavigation) selectedIndex.intValue = navigationTabs.indexOfFirst { tab ->
                    tab.key != TabKey.PUBLISH && (
                        isSelectedRecursively(tab.view) ||
                            (config === xiaomiHealthWatchFaceMarket &&
                                semanticText(tab.view).contains("已选中"))
                        )
                }.takeIf { it >= 0 } ?: 0
                releaseOriginalBarSpace()
                hideOriginalBar()
                configureSystemNavigationBar()

                val owner = InjectedLifecycleOwner.create(activity)
                lifecycleOwner = owner
                val overlayHost = activity.window.decorView as? ViewGroup ?: content
                owner.attachTo(overlayHost)
                val navigationBackdropSource = when (config) {
                    cloudMusic, qqMusic, xiaohongshu -> content
                    qq -> findResourceView(content, "main_desk_fragment_pager") ?: sourceView
                    appleMusic -> content
                    else -> sourceView
                }
                val miniPlayerBackdropSource = when (config) {
                    qqMusic -> findResourceView(content, "main_desk_fragment_pager") ?: navigationBackdropSource
                    cloudMusic -> content
                    appleMusic -> navigationBackdropSource
                    else -> sourceView
                }
                // Publish GitHub's active/root state before the first Compose frame so
                // q4a.i can apply the host FAB offset during initial composition.
                if (config === github) {
                    GitHubNavigation.setActive(
                        activity,
                        true,
                        navigationOccupiedHeight(),
                        githubNavigation?.isRoot() == true,
                    )
                }
                val composeView = ComposeView(activity).apply {
                    // Move the View itself so rendering, backdrop coordinates and touch bounds
                    // move together, including an attached mini-player's spacing above the bar.
                    translationY = -verticalOffsetDp * activity.resources.displayMetrics.density
                    owner.attachTo(this)
                    setBackgroundColor(android.graphics.Color.TRANSPARENT)
                    setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
                    setContent {
                        val currentNavigationTabs = navigationTabs
                        val currentNavigationAction = navigationAction
                        // Publish native labels/order/icons off the UI thread, only when the
                        // topology or availability changes, not while selection animates.
                        androidx.compose.runtime.LaunchedEffect(
                            currentNavigationTabs.map { Triple(it.identity, it.displayLabel,
                                if (config === reddit) it.nativeIcon else it.nativeIcon != null) },
                            currentNavigationAction?.identity,
                        ) {
                            val point = IntArray(2)
                            val actionPosition = currentNavigationAction?.let { action ->
                                if (config === reddit) redditActionPosition else {
                                    action.view.getLocationOnScreen(point)
                                    val actionX = point[0]
                                    currentNavigationTabs.count { tab -> tab.view.getLocationOnScreen(point); point[0] < actionX }
                                }
                            } ?: -1
                            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                runCatching {
                                    btm.m.os4.systemuihook.publishNavigationPreview(activity, config.packageName,
                                        currentNavigationTabs.mapIndexed { index, tab -> btm.m.os4.systemuihook.NavigationPreviewTab(tab.displayLabel, tab.key.name, tab.nativeIcon, index, tab.preserveIconColor) },
                                        currentNavigationAction?.let { action -> btm.m.os4.systemuihook.NavigationPreviewTab(action.displayLabel, action.key.name, action.nativeIcon, actionPosition) })
                                }
                            }
                        }
                        val nativeBackdropSource = if (config === meituanTakeout) {
                            meituanTakeoutBackdropSource ?: originalBar ?: navigationBackdropSource
                        } else if (config === douShengSheng) douShengShengBackdropSource ?: navigationBackdropSource
                        else if (isJd) jdBackdropSource ?: navigationBackdropSource
                        else if (isAlipay) alipayBackdropSource ?: navigationBackdropSource
                        else navigationBackdropSource
                        val bitmapBackdrop = if (config === xiaomiHealthWatchFaceMarket || config === meituanTakeout) {
                            rememberBitmapNativeViewBackdrop(
                                sourceView = nativeBackdropSource,
                                // An upward offset exposes content above the original bottom band.
                                sampleHeightPx = maxOf(navigationOverlayHeight(), navigationOccupiedHeight()),
                                // Takeout already synchronizes through the content guard.
                                onHostPreDraw = if (config === meituanTakeout) ({}) else ::syncHostState
                            )
                        } else {
                            null
                        }
                        Box(Modifier.fillMaxSize()) {
                            CustomNavigation(
                                sourceView = nativeBackdropSource,
                                tabs = currentNavigationTabs.mapIndexed { index, tab ->
                                    HostTab(
                                        label = tab.displayLabel,
                                        className = tab.key.name,
                                        icon = extractedTabIcon(tab.key),
                                        iconBitmap = if (config === xiaomiHealth) {
                                            miHealthIcons?.icon(tab.key.name, selectedIndex.intValue == index)
                                                ?: tab.nativeIcon
                                        } else tab.nativeIcon,
                                        iconOnly = config === xiaohongshu && tab.key == TabKey.PUBLISH,
                                        badge = showBadges && tab.badge
                                    ) {
                                        if (tab.key != TabKey.PUBLISH && config !== cmbBank && config !== xiaohongshu &&
                                            config !== wechat && !isNativeViewNavigation
                                        ) selectedIndex.intValue = index
                                        openTab(tab)
                                    }
                                },
                                trailingAction = currentNavigationAction?.let { action ->
                                    HostTab(
                                        label = action.displayLabel,
                                        className = if (config === xiaohongshu || config === reddit) "publish" else "search",
                                        iconBitmap = action.nativeIcon,
                                        badge = showBadges && action.badge,
                                        actionBackgroundColor = xiaohongshuPublish?.takeIf { it.backgroundMode == "custom" }
                                            ?.let { androidx.compose.ui.graphics.Color(it.background) }
                                            ?: redditCreate?.takeIf { it.backgroundMode == "custom" }
                                                ?.let { androidx.compose.ui.graphics.Color(it.background) },
                                        actionIconColor = xiaohongshuPublish?.takeIf { it.backgroundMode == "custom" || it.iconMode != "auto" }
                                            ?.let { androidx.compose.ui.graphics.Color(it.iconColor()) }
                                            ?: redditCreate?.takeIf { it.backgroundMode == "custom" || it.iconMode != "auto" }
                                                ?.let { androidx.compose.ui.graphics.Color(it.iconColor()) },
                                        actionFollowsNavigationBackground = xiaohongshuPublish?.backgroundMode == "default" ||
                                            redditCreate?.backgroundMode == "default",
                                    ) { if (config === xiaohongshu || config === reddit) openTab(action) else action.clickTarget.performClick() }
                                },
                                selectedIndex = selectedIndex,
                                blurRadius = blurRadius,
                                labelMode = labelMode,
                                navigationStyle = navigationStyle,
                                advancedMaterial = advancedMaterial,
                                colorMode = colorMode,
                                adaptiveFloatingWidth = true,
                                dragWholeFloatingBar = config === xiaomiHealth ||
                                    config === xiaomiHealthWatchFaceMarket || config === appleMusic,
                                adaptiveLiquidWidth = config === xiaomiHealth ||
                                    config === xiaomiHealthWatchFaceMarket || config === appleMusic ||
                                    config === tencentMeeting || config === cmbBank || config === wechat ||
                                    config === qq || config === twitter || config === xiaohongshu ||
                                    config === github || isNativeViewNavigation ||
                                    config.packageName == PinduoduoNavigation.PACKAGE ||
                                    config.packageName == InstagramNavigation.PACKAGE || config === pinterest,
                                softBackdropShadow = config === tencentMeeting,
                                liquidBottomSpacingDp = if (config === xiaomiWallet) -8 else 8,
                                liquidBarWidthFraction = 1f,
                                liquidBarAlignment = androidx.compose.ui.Alignment.BottomCenter,
                                concealHostBottomBar = config.concealHostBottomBar ||
                                    config === xiaomiWallet,
                                accentColorOverride = accentColor.takeIf {
                                    it != 0 && NavigationStyle.fromPreference(navigationStyle) in setOf(
                                        NavigationStyle.LIQUID_GLASS,
                                        NavigationStyle.HARMONY_OS_FLOATING,

                                        NavigationStyle.HYPER_OS_FLOATING,
                                    )
                                }?.let { androidx.compose.ui.graphics.Color(it) },
                                hyperFloatingAccentEnabled = hyperFloatingAccentEnabled,
                                hyperDockedAccentEnabled = hyperDockedAccentEnabled,
                                material = navigationMaterial,
                                dimensionScale = navigationScale,
                                cornerSettings = navigationCorners,
                                useMochiLiquidGlass = navigationLiquidGlassV27,
                                tabImageVector = when (config) {
                                    appleMusic -> ::appleMusicTabIcon
                                    weibo -> { index ->
                                        extractedTabIcon(currentNavigationTabs[index].key)
                                            ?: miuixSearchIcon
                                    }
                                    else -> null
                                },
                                tabIconContent = if (
                                    config === xiaohongshu ||
                                    config === tencentMeeting ||
                                    config === wechat ||
                                    config === qq ||
                                    config === xiaomiHealth ||
                                    config === twitter ||
                                    config === github || isNativeViewNavigation ||
                                    config.packageName == PinduoduoNavigation.PACKAGE ||
                                    config.packageName == InstagramNavigation.PACKAGE || config === pinterest
                                ) {
                                    { index, color ->
                                        val tab = currentNavigationTabs[index]
                                        val bitmap = if (config === xiaomiHealth) {
                                            miHealthIcons?.icon(tab.key.name, selectedIndex.intValue == index)
                                                ?: tab.nativeIcon
                                        } else tab.nativeIcon
                                        if (bitmap != null) {
                                            Image(
                                                bitmap,
                                                null,
                                                Modifier.size(if (config === xiaohongshu && tab.key == TabKey.PUBLISH) 32.dp else if (config === xiaomiHealth) 26.dp else 24.dp),
                                                colorFilter = if (
                                                    (config === xiaohongshu && tab.key == TabKey.PUBLISH) ||
                                                    tab.preserveIconColor ||
                                                    (config === xiaomiHealth && selectedIndex.intValue == index) ||
                                                    ((config.packageName == InstagramNavigation.PACKAGE || config === pinterest) && tab.key == TabKey.PROFILE)
                                                ) null else ColorFilter.tint(color)
                                            )
                                        }
                                    }
                                } else if (config === cmbBank) {
                                    { index, color ->
                                        currentNavigationTabs[index].nativeIcon?.let { bitmap ->
                                            Image(bitmap, null, Modifier.size(25.dp), colorFilter = ColorFilter.tint(color))
                                        }
                                    }
                                } else null,
                                redrawNativeText = config === cloudMusic ||
                                    config === qqMusic || config === appleMusic,
                                onHostPreDraw = ::syncHostState,
                                backdropOverride = bitmapBackdrop,
                                recordBackdropChildren = config === qq || config === twitter || config === reddit
                            )
                            if (config === cloudMusic || config === appleMusic || config === qqMusic) {
                                val playerNavigationStyle =
                                    NavigationStyle.fromPreference(navigationStyle)
                                val miniPlayerBottomPadding = (when (playerNavigationStyle) {
                                    NavigationStyle.HYPER_OS -> 64.dp
                                    NavigationStyle.LIQUID_GLASS,
                                    NavigationStyle.HYPER_OS_FLOATING,
                                    NavigationStyle.HARMONY_OS_FLOATING -> 86.dp
                                }) + navigationHeightAdjustmentDp().dp
                                val miniPlayerHorizontalPadding =
                                    if (playerNavigationStyle == NavigationStyle.HYPER_OS) 0.dp else 14.dp
                                if (config === appleMusic) {
                                    AppleMusicMiniPlayer(
                                        sourceView = miniPlayerBackdropSource,
                                        state = appleMiniPlayerState.value,
                                        blurRadius = blurRadius,
                                        navigationStyle = navigationStyle,
                                        advancedMaterial = advancedMaterial,
                                        colorMode = colorMode,
                                        onOpenPlayer = {
                                            clickAppleMusicPlayerControl(content, "mini_player_touch_panel")
                                        },
                                        onPrevious = {
                                            dispatchMusicMediaKey(
                                                KeyEvent.KEYCODE_MEDIA_PREVIOUS,
                                                "Apple Music"
                                            )
                                        },
                                        onPlayPause = {
                                            clickAppleMusicPlayerControl(content, "mini_player_play_btn")
                                        },
                                        onNext = {
                                            clickAppleMusicPlayerControl(content, "mini_player_next_btn")
                                        },
                                        modifier = Modifier
                                            .align(Alignment.BottomCenter)
                                            .fillMaxWidth()
                                            .navigationBarsPadding()
                                            .padding(
                                                start = miniPlayerHorizontalPadding,
                                                end = miniPlayerHorizontalPadding,
                                                bottom = miniPlayerBottomPadding
                                            )
                                    )
                                } else if (config === qqMusic) {
                                    NativeBackdropMusicMiniPlayer(
                                        sourceView = miniPlayerBackdropSource,
                                        state = qqMiniPlayerState.value,
                                        backdropRefreshKey = selectedIndex.intValue,
                                        useLiquidGlassMaterial = false,
                                        blurRadius = blurRadius,
                                        navigationStyle = navigationStyle,
                                        advancedMaterial = advancedMaterial,
                                        colorMode = colorMode,
                                        onOpenPlayer = {
                                            clickQQMusicPlayerControl(content, "hdc", "hd6", "fxx")
                                        },
                                        onPrevious = {
                                            dispatchMusicMediaKey(KeyEvent.KEYCODE_MEDIA_PREVIOUS, "QQ Music")
                                        },
                                        onPlayPause = {
                                            clickQQMusicPlayerControl(content, "g6_")
                                        },
                                        onNext = {
                                            dispatchMusicMediaKey(KeyEvent.KEYCODE_MEDIA_NEXT, "QQ Music")
                                        },
                                        modifier = Modifier
                                            .align(Alignment.BottomCenter)
                                            .fillMaxWidth()
                                            .navigationBarsPadding()
                                            .padding(
                                                start = miniPlayerHorizontalPadding,
                                                end = miniPlayerHorizontalPadding,
                                                bottom = miniPlayerBottomPadding
                                            )
                                    )
                                } else {
                                    NativeBackdropMusicMiniPlayer(
                                        sourceView = miniPlayerBackdropSource,
                                        state = cloudMiniPlayerState.value,
                                        backdropRefreshKey = selectedIndex.intValue,
                                        useLiquidGlassMaterial = true,
                                        blurRadius = blurRadius,
                                        navigationStyle = navigationStyle,
                                        advancedMaterial = advancedMaterial,
                                        colorMode = colorMode,
                                        onOpenPlayer = {
                                            clickCloudMusicPlayerControl(
                                                content,
                                                true,
                                                "minPlayerBar",
                                                "miniPlayBarReallyRoot"
                                            )
                                        },
                                        onPrevious = {
                                            clickCloudMusicPlayerControl(content, false, "minPrevBtn")
                                        },
                                        onPlayPause = {
                                            clickCloudMusicPlayerControl(content, false, "minPlayBtn")
                                        },
                                        onNext = {
                                            clickCloudMusicPlayerControl(content, false, "minNextBtn")
                                        },
                                        modifier = Modifier
                                            .align(Alignment.BottomCenter)
                                            .fillMaxWidth()
                                            .navigationBarsPadding()
                                            .padding(
                                                start = miniPlayerHorizontalPadding,
                                                end = miniPlayerHorizontalPadding,
                                                bottom = miniPlayerBottomPadding
                                            )
                                    )
                                }
                            }
                        }
                    }
                }
                nav = composeView
                if (config.packageName == PinduoduoNavigation.PACKAGE) {
                    pinduoduoSlide = NavigationSlideTransition(composeView) {
                        -verticalOffsetDp * activity.resources.displayMetrics.density
                    }
                }
                overlayHost.addView(
                    composeView,
                    FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        navigationOverlayHeight(),
                        Gravity.BOTTOM
                    )
                )
                installGuard(content)
                pinduoduoSlide?.setVisible(true)
                if (config === reddit) applyRedditNavigationTransition()
                // Activate only after the overlay has been successfully added. Host snapshot
                // state triggers composition and removes the native row on the next frame.
                xNavigation?.setActive(true, navigationOccupiedHeight())
                if (config === reddit) RedditNavigation.setActive(activity, true)
                if (config === github) GitHubNavigation.setActive(activity, true, navigationOccupiedHeight())
                composeView.post(::syncHostState)
                btm.m.os4.systemuihook.HookModuleLogger.log(module,
                    Log.INFO,
                    TAG,
                    "Custom navigation attached to ${config.displayName} ($navigationStyle): " +
                        navigationTabs.joinToString(" | ") { it.displayLabel }
                )
            } catch (error: Throwable) {
                destroy()
                btm.m.os4.systemuihook.HookModuleLogger.log(module, Log.ERROR, TAG, "Keeping ${config.displayName}'s original navigation", error)
            }
        }

        private fun installGuard(content: ViewGroup) {
            if (guard != null) return
            guardRoot = content
            if (config === cmbBank || config === xiaohongshu || config === wechat || isNativeViewNavigation) {
                cmbRootListener = object : View.OnAttachStateChangeListener {
                    override fun onViewAttachedToWindow(view: View) = Unit
                    override fun onViewDetachedFromWindow(view: View) {
                        destroy()
                        if (resumed) activity.window.decorView.postDelayed(::attachOrRetry, 300L)
                    }
                }.also(content::addOnAttachStateChangeListener)
            }
            guard = ViewTreeObserver.OnPreDrawListener {
                if (config === wechat && nav == null) {
                    val now = android.os.SystemClock.uptimeMillis()
                    if (resumed && now - weChatLastAttachCheckAt >= 300L) {
                        weChatLastAttachCheckAt = now
                        // Let the current host traversal finish before adding the Compose overlay.
                        content.post(::attachOrRetry)
                    }
                    return@OnPreDrawListener true
                }
                if (isNativeViewNavigation || config === xiaohongshu || config === twitter || config === github || config === tencentMeeting || config === cmbBank || config === wechat ||
                    config.packageName == PinduoduoNavigation.PACKAGE
                ) {
                    // Discovery must continue while the host hides or replaces its native bar.
                    syncHostState()
                    return@OnPreDrawListener true
                }
                val bar = when (config) {
                    weibo -> refreshDetectedBar(content)?.container
                    qqMusic -> refreshDetectedBar(content)?.container ?: originalBar
                    qq -> cachedQQDetection(content)?.container
                    else -> originalBar
                }
                val applePlayerExpanded = config === appleMusic &&
                    isAppleMusicPlayerExpandedOrMoving(content)
                val applePlayerConceal = resumed && !applePlayerExpanded &&
                    !applePlayerExpansionRequested
                updateAppleMusicPlayerSheet(content, conceal = applePlayerConceal)
                // Keep the native sheet laid out at its real collapsed position so its
                // BottomSheetBehavior can expand normally. Only its collapsed drawing is
                // hidden; the full player is restored as soon as expansion starts.
                updateAppleMusicBottomChrome(
                    content,
                    showPlayer = applePlayerExpanded || applePlayerExpansionRequested
                )
                val show = resumed && bar != null && isBottomBarVisible(bar)
                    && (config !== xiaomiWallet || isWalletMainSurfaceReady(bar))
                    && !applePlayerExpanded
                    && !applePlayerExpansionRequested
                nav?.visibility = if (show) View.VISIBLE else View.GONE
                if (show) syncHostState() else resetMiniPlayerPosition()
                true
            }
            content.viewTreeObserver.addOnPreDrawListener(guard)
        }

        private fun syncNativeViewHostState() {
            if (!resumed || nav == null) return
            val content = activity.findViewById<ViewGroup>(android.R.id.content) ?: return
            val before = selectedIndex.intValue
            val detected = detectBottomBar(content)
            if (detected == null) {
                if (config === reddit) RedditNavigation.setActive(activity, false)
                meituanTakeoutBackdropSource = null
                douShengShengBackdropSource = null
                jdBackdropSource = null
                alipayBackdropSource = null
                jdMainContent = null
                jdBlurTarget = null
                jdHiddenLayers = emptyList()
                alipayTabContent = null
                alipayHiddenLayers = emptyList()
                nav?.visibility = View.GONE
                detectedTabs = emptyList()
                restoreHostContentSpace()
                restoreOriginalBar()
                ImmersiveNavigationHooks.deactivate(activity)
                restoreSystemNavigationBar()
                return
            }
            val changed = detected.container !== originalBar
            if (changed) {
                restoreHostContentSpace()
                restoreOriginalBar()
                originalBar = detected.container
                rememberOriginalNavigationLayers(content, detected.container)
                if (isMeituan) config.navigationLayerResourceNames.forEach { rememberResourceView(content, it) }
            }
            detectedTabs = detected.tabs
            if (navigationTabs != detected.tabs) navigationTabs = detected.tabs
            if (navigationAction != detected.trailingAction) navigationAction = detected.trailingAction
            if (config === douShengSheng) {
                douShengShengBackdropSource = DouShengShengNavigation.page(detected.container)
                DouShengShengNavigation.divider(detected.container)?.let(::rememberOriginalView)
            }
            if (isJd) jdHiddenLayers.forEach(::rememberOriginalView)
            if (isAlipay) alipayHiddenLayers.forEach(::rememberOriginalView)
            if (config === meituanTakeout) maintainMeituanTakeoutSurface()
            val now = android.os.SystemClock.uptimeMillis()
            if (changed || before != selectedIndex.intValue || now - nativeViewLastInsetMaintenanceAt >= 500L) {
                nativeViewLastInsetMaintenanceAt = now
                configureSystemNavigationBar()
                if (config !== meituanTakeout) ImmersiveNavigationHooks.activate(activity)
                releaseHostContentSpace()
                if (config === meituanTakeout) {
                    meituanTakeoutBackdropSource?.let { it as? ViewGroup }?.let { page ->
                        meituanTakeoutOrderLayout?.maintain(page, detected.container.height)
                    } ?: meituanTakeoutOrderLayout?.restore()
                }
                updateNavigationOverlayHeight()
            }
            hideOriginalBar()
            if (config === reddit) RedditNavigation.setActive(activity, true)
            nav?.visibility = View.VISIBLE
            if (config === reddit) applyRedditNavigationTransition()
        }

        private fun applyRedditNavigationTransition() {
            val overlay = nav ?: return
            val offset = verticalOffsetDp * activity.resources.displayMetrics.density
            // Follow the host Animatable continuously in both directions. Keeping
            // the composition mounted at zero avoids a native flash on scroll return.
            overlay.translationY = -offset + (1f - redditVisibilityFraction) *
                (maxOf(overlay.height, navigationOverlayHeight()) + offset.coerceAtLeast(0f))
            overlay.importantForAccessibility = if (redditVisibilityFraction <= .01f)
                View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS else View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
        }

        private fun syncXiaohongshuHostState() {
            if (!resumed || nav == null) return
            val content = activity.findViewById<ViewGroup>(android.R.id.content)
            val detected = content?.let(::detectBottomBar)
            if (detected == null) {
                nav?.visibility = View.GONE
                restoreHostContentSpace()
                restoreOriginalBar()
                detectedTabs = emptyList()
                ImmersiveNavigationHooks.deactivate(activity)
                restoreSystemNavigationBar()
                return
            }
            if (detected.container !== originalBar) {
                restoreHostContentSpace()
                restoreOriginalBar()
                originalBar = detected.container
                rememberOriginalNavigationLayers(content, detected.container)
            }
            detectedTabs = detected.tabs
            if (navigationTabs != detected.tabs) navigationTabs = detected.tabs
            if (navigationAction != detected.trailingAction) navigationAction = detected.trailingAction
            configureSystemNavigationBar()
            ImmersiveNavigationHooks.activate(activity)
            releaseHostContentSpace()
            hideOriginalBar()
            updateNavigationOverlayHeight()
            nav?.visibility = View.VISIBLE
        }

        private fun syncHostState() {
            if (isNativeViewNavigation) {
                syncNativeViewHostState()
                return
            }
            if (config === xiaohongshu) {
                syncXiaohongshuHostState()
                return
            }
            if (config === twitter) {
                syncXHostState()
                return
            }
            if (config === github) {
                syncGitHubHostState()
                return
            }
            if (config === cmbBank && (!resumed || nav == null)) return
            if (config === wechat && (!resumed || nav == null)) return
            val content = activity.findViewById<ViewGroup>(android.R.id.content)
            if (config === cmbBank) {
                val previousPage = cmbBankPage
                val detected = content?.let(::detectBottomBar)
                if (detected == null) {
                    nav?.visibility = View.GONE
                    restoreHostContentSpace()
                    restoreOriginalBar()
                    cmbBankPage = null
                    cmbBankBackground = null
                    ImmersiveNavigationHooks.deactivate(activity)
                    restoreSystemNavigationBar()
                    return
                }
                if (detected.container !== originalBar || previousPage !== cmbBankPage) {
                    restoreHostContentSpace()
                    restoreOriginalBar()
                    originalBar = detected.container
                    rememberOriginalNavigationLayers(content, detected.container)
                }
                cmbBankBackground?.let(::rememberOriginalView)
                detectedTabs = detected.tabs
                if (navigationTabs != detected.tabs) navigationTabs = detected.tabs
                nav?.visibility = View.VISIBLE
                configureSystemNavigationBar()
            }
            if (config === tencentMeeting || config === wechat || config === qq ||
                config.packageName == PinduoduoNavigation.PACKAGE ||
                config.packageName == InstagramNavigation.PACKAGE || config === pinterest
            ) {
                val previousSelected = selectedIndex.intValue
                val detected = if (config === qq) content?.let(::cachedQQDetection)
                else content?.let(::detectBottomBar)
                if (detected == null) {
                    if (config.packageName == PinduoduoNavigation.PACKAGE) pinduoduoSlide?.setVisible(false)
                    else nav?.visibility = View.GONE
                    // Keep the main-page native bar state while a QQ detail
                    // page is active. Restoring it on every pre-draw causes a
                    // visible full-screen flash during page transitions.
                    if (config === qq) return
                    restoreHostContentSpace()
                    restoreOriginalBar()
                    if (config === wechat) {
                        detectedTabs = emptyList()
                        restoreSystemNavigationBar()
                    }
                    return
                }
                val barChanged = detected.container !== originalBar
                if (barChanged) {
                    if (config === wechat) restoreHostContentSpace()
                    restoreOriginalBar()
                    originalBar = detected.container
                    rememberOriginalNavigationLayers(content, detected.container)
                }
                if (config === qq) {
                    // QQ creates the channel gradient independently of TabBarView
                    // and may recreate it after every tab switch.
                    config.navigationLayerResourceNames.forEach { name ->
                        findResourceView(content, name)?.let(::rememberOriginalView)
                    }
                }
                detectedTabs = detected.tabs
                if (config === qq) {
                    if (!sameNavigationTabs(navigationTabs, detected.tabs) ||
                        previousSelected != selectedIndex.intValue
                    ) navigationTabs = detected.tabs
                } else if (navigationTabs != detected.tabs) navigationTabs = detected.tabs
                if (navigationAction != detected.trailingAction) navigationAction = detected.trailingAction
                if (config.packageName == PinduoduoNavigation.PACKAGE) {
                    if (resumed) pinduoduoSlide?.setVisible(true) else pinduoduoSlide?.hideImmediately()
                } else nav?.visibility = if (resumed) View.VISIBLE else View.GONE
                if (config === wechat) {
                    val now = android.os.SystemClock.uptimeMillis()
                    if (barChanged || previousSelected != selectedIndex.intValue ||
                        now - weChatLastInsetMaintenanceAt >= 500L
                    ) {
                        weChatLastInsetMaintenanceAt = now
                        configureSystemNavigationBar()
                        releaseHostContentSpace()
                    }
                    updateNavigationOverlayHeight()
                    hideOriginalBar()
                    return
                }
                if (config === qq) {
                    val maintenanceChanged = qqLastMaintenanceBar !== detected.container ||
                        qqLastMaintenanceContent !== content || qqDetectionDirty
                    if (maintenanceChanged) {
                        qqLastMaintenanceBar = detected.container
                        qqLastMaintenanceContent = content
                        releaseQQPageNavigationInset(content)
                        ImmersiveNavigationHooks.activate(activity)
                        updateNavigationOverlayHeight()
                        releaseOriginalBarSpace()
                        hideOriginalBar()
                        qqDetectionDirty = false
                    }
                    // QQ may rebind its own chrome during a scroll. Reapply the
                    // cached alpha/background state without traversing the page.
                    hideOriginalBar()
                    // QQ's native page tree is otherwise untouched during a
                    // scroll. Avoid the generic per-frame descendant traversal.
                    return
                }
                if (config.packageName == PinduoduoNavigation.PACKAGE) {
                    val now = android.os.SystemClock.uptimeMillis()
                    // Only the small, verified native row is read per frame. Tab
                    // changes may create page content asynchronously, so retain a
                    // bounded inset check without rescanning the product tree on
                    // every pre-draw (including those caused by our own overlay).
                    if (barChanged || previousSelected != selectedIndex.intValue ||
                        now - pinduoduoLastInsetMaintenanceAt >= 500L
                    ) {
                        pinduoduoLastInsetMaintenanceAt = now
                        ImmersiveNavigationHooks.activate(activity)
                        releaseHostContentSpace()
                    }
                    updateNavigationOverlayHeight()
                    releaseOriginalBarSpace()
                    hideOriginalBar()
                    return
                }
                if (config.packageName == InstagramNavigation.PACKAGE) {
                    val now = android.os.SystemClock.uptimeMillis()
                    if (barChanged || previousSelected != selectedIndex.intValue ||
                        now - instagramLastInsetMaintenanceAt >= 500L
                    ) {
                        instagramLastInsetMaintenanceAt = now
                        ImmersiveNavigationHooks.activate(activity)
                        releaseHostContentSpace()
                    }
                    updateNavigationOverlayHeight()
                    releaseOriginalBarSpace()
                    hideOriginalBar()
                    return
                }
                if (config === pinterest) {
                    val now = android.os.SystemClock.uptimeMillis()
                    if (barChanged || previousSelected != selectedIndex.intValue ||
                        now - pinterestLastInsetMaintenanceAt >= 500L
                    ) {
                        pinterestLastInsetMaintenanceAt = now
                        ImmersiveNavigationHooks.activate(activity)
                        releaseHostContentSpace()
                    }
                    updateNavigationOverlayHeight()
                    hideOriginalBar()
                    return
                }
            }
            if (content != null) {
                syncCloudMusicMiniPlayer(content)
                syncAppleMusicMiniPlayer(content)
                syncQQMusicMiniPlayer(content)
            }
            if (config === qqMusic || config === weibo) {
                val detected = content?.let(::refreshDetectedBar)
                if (config === weibo && detected == null) return
            }
            // Xiaomi Store reapplies its system-bar appearance while the home page refreshes.
            // Reapply the verified edge-to-edge state after that write on every pre-draw.
            ImmersiveNavigationHooks.activate(activity)
            hideXiaomiNavigationLayers()
            updateNavigationOverlayHeight()
            releaseHostContentSpace()
            releaseOriginalBarSpace()
            hideOriginalBar()
            adaptMiniPlayer()
            if (config !== qqMusic && config !== weibo &&
                config !== xiaomiHealthWatchFaceMarket && config !== tencentMeeting && config !== cmbBank && config !== wechat
            ) {
                val hostSelected = navigationTabs.indexOfFirst {
                    it.key != TabKey.PUBLISH && isSelectedRecursively(it.view)
                }.takeIf { it >= 0 }
                hostSelected?.let { selectedIndex.intValue = it }
                if (config === xiaomiHealth) refreshMiHealthTabIcons()
            }
        }

        private fun refreshMiHealthTabIcons() {
            val icons = miHealthIcons ?: return
            val selected = selectedIndex.intValue
            val refreshed = navigationTabs.mapIndexed { index, tab ->
                val icon = icons.icon(tab.key.name, index == selected)
                if (tab.nativeIcon === icon) tab else tab.copy(nativeIcon = icon)
            }
            if (refreshed != navigationTabs) navigationTabs = refreshed
        }

        /**
         * QQ's detector is intentionally expensive because it protects against
         * secondary-page toolbars. Keep its result bound to the primary bar and
         * only run it again when the bound row is detached/replaced or its direct
         * child topology changes. This mirrors WeChat-LiquidGlass' cached row
         * strategy while retaining HyperChanger's adaptive detector.
         */
        private fun cachedQQDetection(content: ViewGroup): DetectedBar? {
            val now = android.os.SystemClock.uptimeMillis()
            val cached = qqCachedDetection
            if (!qqDetectionDirty && cached != null &&
                qqLastMaintenanceContent === content && isQQDetectionStillBound(cached)
            ) {
                if (now - qqLastLabelCheckAt >= 500L) {
                    qqLastLabelCheckAt = now
                    val labelBar = QQNavigation.Bar(cached.container, cached.tabs.map {
                        QQNavigation.Item(it.view, it.clickTarget, it.displayLabel, it.nativeIcon, it.badge)
                    }, selectedIndex.intValue)
                    if (!QQNavigation.labelsMatch(labelBar)) {
                        qqDetectionDirty = true
                        content.post { syncHostState() }
                        return cached
                    }
                }
                val nativeBar = QQNavigation.Bar(cached.container, cached.tabs.map {
                    QQNavigation.Item(it.view, it.clickTarget, it.displayLabel, it.nativeIcon, it.badge)
                }, selectedIndex.intValue)
                val selected = QQNavigation.readSelectedIndex(nativeBar)
                val refreshed = if (now - qqLastBadgeCheckAt >= 250L) {
                    qqLastBadgeCheckAt = now
                    QQNavigation.refreshBadges(nativeBar)
                } else nativeBar
                val current = if (refreshed !== nativeBar) cached.copy(
                    tabs = refreshed.items.mapIndexed { index, item ->
                        cached.tabs[index].copy(badge = item.badge)
                    }
                ) else cached
                if (current !== cached) {
                    qqCachedDetection = current
                    detectedTabs = current.tabs
                    if (navigationTabs.size == current.tabs.size) navigationTabs = current.tabs
                }
                if (selected != selectedIndex.intValue) {
                    selectedIndex.intValue = selected
                    qqDetectionDirty = true
                    content.post { syncHostState() }
                }
                return current
            }
            // A detail page has no primary TabBarView. Do not rediscover the
            // whole activity tree on every scroll frame while it is absent.
            if (qqLastDetectionAt != 0L && now - qqLastDetectionAt < 240L) return cached
            val detected = QQNavigation.detect(activity, content)?.let { native ->
                selectedIndex.intValue = native.selectedIndex
                DetectedBar(native.view, native.items.mapIndexed { index, item ->
                    DetectedTab(
                        TabKey.NATIVE,
                        tr(item.label, item.label),
                        item.view,
                        item.clickTarget,
                        identity = "qq:$index:${item.label}:${item.view.javaClass.name}",
                        nativeIcon = item.icon,
                        badge = item.badge,
                    )
                })
            }
            qqCachedDetection = detected
            qqLastDetectionAt = now
            qqDetectionDirty = detected == null
            return detected
        }

        private fun isQQDetectionStillBound(detected: DetectedBar): Boolean {
            val bar = detected.container
            if (!QQNavigation.isUsable(
                    QQNavigation.Bar(
                        bar,
                        detected.tabs.map { QQNavigation.Item(it.view, it.clickTarget, it.displayLabel, it.nativeIcon, it.badge) },
                        selectedIndex.intValue
                    )
                )) return false
            val container = if (bar.childCount == 1) bar.getChildAt(0) as? ViewGroup else bar
            return container != null && container.childCount == detected.tabs.size &&
                detected.tabs.indices.all { index -> container.getChildAt(index) === detected.tabs[index].view }
        }

        private fun hideXiaomiNavigationLayers() {
            if (config !== xiaomiStore) return
            val content = activity.findViewById<ViewGroup>(android.R.id.content) ?: return
            config.navigationLayerResourceNames.forEach { name ->
                findResourceView(content, name)?.let { layer ->
                    rememberOriginalView(layer)
                    if (layer.alpha != 0f) layer.alpha = 0f
                    (layer as? ViewGroup)?.setWillNotDraw(true)
                }
            }
        }

        private fun openTab(tab: DetectedTab) {
            if (isNativeViewNavigation) {
                val content = activity.findViewById<ViewGroup>(android.R.id.content) ?: return
                val dispatched = when (config) {
                    reddit -> redditNavigation?.open(content, tab.identity) == true
                    douShengSheng -> douShengShengNavigation?.open(content, tab.identity) == true
                    jd -> jdNavigation?.open(content, tab.identity) == true
                    alipay -> alipayNavigation?.open(content, tab.identity) == true
                    else -> meituanNavigation?.open(content, tab.identity) == true
                }
                btm.m.os4.systemuihook.HookModuleLogger.log(module, Log.INFO, TAG,
                    "${config.displayName} click ${tab.identity}: dispatched=$dispatched")
                syncHostState()
                content.postDelayed({ if (resumed) syncHostState() }, 160L)
                return
            }
            if (config === xiaohongshu) {
                openXiaohongshuTab(tab)
                return
            }
            if (config === github) {
                if (githubNavigation?.open(tab.identity) == true) {
                    selectedIndex.intValue = navigationTabs.indexOfFirst { it.identity == tab.identity }
                        .takeIf { it >= 0 } ?: selectedIndex.intValue
                    activity.window.decorView.postDelayed(::syncHostState, 120L)
                }
                return
            }
            if (config === twitter) {
                val content = activity.findViewById<ViewGroup>(android.R.id.content) ?: return
                val current = detectBottomBar(content)?.tabs?.firstOrNull { it.identity == tab.identity } ?: return
                if (xNavigation?.open(current.identity) == true) {
                    activity.window.decorView.postDelayed(::syncHostState, 120L)
                }
                return
            }
            if (config === tencentMeeting || config === cmbBank || config === wechat || config === qq ||
                config.packageName == PinduoduoNavigation.PACKAGE ||
                config.packageName == InstagramNavigation.PACKAGE || config === pinterest
            ) {
                val content = activity.findViewById<ViewGroup>(android.R.id.content) ?: return
                val current = if (config === qq) cachedQQDetection(content)?.tabs
                    ?.firstOrNull { it.identity == tab.identity }
                else detectBottomBar(content)?.tabs?.firstOrNull { it.identity == tab.identity }
                    ?: return
                if (current == null) return
                hideOriginalBar()
                val touched = if (config === qq) dispatchSyntheticTap(current.clickTarget) else false
                if (!touched && !current.clickTarget.callOnClick()) current.clickTarget.performClick()
                current.view.postDelayed(::syncHostState, if (config === wechat) 320L else 120L)
                if (config === qq) {
                    qqDetectionDirty = true
                    current.view.post { syncHostState() }
                }
                return
            }
            if (config === xiaomiHealthWatchFaceMarket) {
                openXiaomiHealthWatchFaceMarketTab(tab)
                return
            }
            if (config === xiaomiHealth) {
                openXiaomiHealthTab(tab)
                return
            }
            if (config.coordinateTabSurface) {
                openCoordinateTab(tab)
                return
            }
            if (config === xiaomiWallet) {
                openWalletTab(tab)
                return
            }
            val content = activity.findViewById<ViewGroup>(android.R.id.content)
            val currentTab = if (config === weibo) {
                content?.let(::refreshDetectedBar)
                    ?.let { it.tabs + listOfNotNull(it.trailingAction) }
                    ?.firstOrNull { it.identity == tab.identity } ?: return
            } else if (content != null && config === qqMusic) {
                refreshDetectedBar(content)?.tabs?.firstOrNull { it.key == tab.key } ?: tab
            } else {
                tab
            }
            hideOriginalBar()
            val touchResult = if (config === qqMusic || config === weibo) {
                dispatchSyntheticTap(currentTab.clickTarget)
            } else {
                false
            }
            val clickResult = if (touchResult) false else currentTab.clickTarget.callOnClick() ||
                currentTab.clickTarget.performClick()
            val viewResult = if (touchResult || clickResult) false else
                currentTab.view.callOnClick() || currentTab.view.performClick()
            if (!touchResult && !clickResult && !viewResult) {
                btm.m.os4.systemuihook.HookModuleLogger.log(module, Log.WARN, TAG, "${config.displayName} rejected click for ${tab.displayLabel}")
            }
            currentTab.view.postDelayed(::syncHostState, 120L)
        }

        private fun openXiaohongshuTab(tab: DetectedTab) {
            val content = activity.findViewById<ViewGroup>(android.R.id.content) ?: return
            // Resolve only the business source here. Rendering icons or sampling
            // selected state must not decide whether the navigation event is sent.
            val bar = XiaohongshuBottomBarDetector.detect(content, originalBar)
            val current = bar?.tabs?.firstOrNull { it.feature.identity == tab.identity }
            if (bar == null || current == null) {
                btm.m.os4.systemuihook.HookModuleLogger.log(module, Log.WARN, TAG,
                    "Xiaohongshu click source missing: ${tab.identity}")
                return
            }
            val clicked = XiaohongshuTabClick.perform(bar.container, current.feature.kind, current.view, current.clickTarget)
            btm.m.os4.systemuihook.HookModuleLogger.log(module, if (clicked) Log.INFO else Log.WARN, TAG,
                "Xiaohongshu click ${tab.identity}: dispatched=$clicked source=${current.view.javaClass.name}")
            if (!clicked) return
            if (tab.key != TabKey.PUBLISH) {
                navigationTabs.indexOfFirst { it.identity == tab.identity }.takeIf { it >= 0 }
                    ?.let { selectedIndex.intValue = it }
            }
            current.view.post(::syncHostState)
            current.view.postDelayed({
                syncHostState()
                val selected = bar.tabs.filter { it.view.isSelected }.joinToString { it.feature.identity }
                btm.m.os4.systemuihook.HookModuleLogger.log(module, Log.INFO, TAG,
                    "Xiaohongshu click ${tab.identity}: native selection=$selected")
            }, 160L)
        }

        private fun openXiaomiHealthWatchFaceMarketTab(tab: DetectedTab) {
            val currentTab = detectedTabs.firstOrNull { it.key == tab.key } ?: return
            val content = activity.findViewById<ViewGroup>(android.R.id.content) ?: return
            val contentLocation = IntArray(2).also(content::getLocationInWindow)
            val targetLocation = IntArray(2).also(currentTab.clickTarget::getLocationInWindow)
            val x = targetLocation[0] - contentLocation[0] + currentTab.clickTarget.width / 2f
            val y = targetLocation[1] - contentLocation[1] + currentTab.clickTarget.height / 2f
            if (!dispatchSyntheticTap(content, x, y)) {
                btm.m.os4.systemuihook.HookModuleLogger.log(module, Log.WARN, TAG, "${config.displayName} rejected click for ${tab.displayLabel}")
                return
            }
            selectedIndex.intValue = navigationTabs.indexOfFirst { it.key == tab.key }
                .takeIf { it >= 0 } ?: selectedIndex.intValue
            currentTab.clickTarget.postDelayed(::syncHostState, 120L)
        }

        private fun openXiaomiHealthTab(tab: DetectedTab) {
            val index = detectedTabs.indexOfFirst { it.key == tab.key }
            if (index < 0) return
            val content = activity.findViewById<ViewGroup>(android.R.id.content) ?: return
            val tabLayout = findResourceView(content, "main_tl_bottom") as? ViewGroup ?: return
            val tabStrip = tabLayout.getChildAt(0) as? ViewGroup
            val nativeTab = tabStrip?.getChildAt(index)
            if (nativeTab?.performClick() != true) {
                btm.m.os4.systemuihook.HookModuleLogger.log(module, Log.WARN, TAG, config.displayName + " rejected click for " + tab.displayLabel)
                return
            }
            selectedIndex.intValue = navigationTabs.indexOfFirst { it.key == tab.key }
                .takeIf { it >= 0 } ?: selectedIndex.intValue
            nativeTab.postDelayed(::syncHostState, 120L)
        }

        private fun openCoordinateTab(tab: DetectedTab) {
            val index = detectedTabs.indexOfFirst { it.key == tab.key }
            val surface = originalBar ?: return
            if (index !in detectedTabs.indices || surface.width <= 0 || surface.height <= 0) return
            val density = activity.resources.displayMetrics.density
            val x = (index + 0.5f) * surface.width / detectedTabs.size
            val y = surface.height - navigationBarInset() - 28f * density
            if (!dispatchSyntheticTap(surface, x, y)) {
                btm.m.os4.systemuihook.HookModuleLogger.log(module, Log.WARN, TAG, "${config.displayName} rejected click for ${tab.displayLabel}")
            } else {
                selectedIndex.intValue = navigationTabs.indexOfFirst { it.key == tab.key }
                    .takeIf { it >= 0 } ?: selectedIndex.intValue
            }
            surface.postDelayed(::syncHostState, 120L)
        }

        private fun openWalletTab(tab: DetectedTab) {
            val index = detectedTabs.indexOfFirst { it.key == tab.key }
            val flutterContainer = originalBar ?: return
            if (index !in detectedTabs.indices || flutterContainer.width <= 0 || flutterContainer.height <= 0) return
            val density = activity.resources.displayMetrics.density
            val navigationInset = navigationBarInset()
            val x = (index + 0.5f) * flutterContainer.width / detectedTabs.size
            val y = flutterContainer.height - navigationInset - 24f * density
            if (!dispatchSyntheticTap(flutterContainer, x, y)) {
                btm.m.os4.systemuihook.HookModuleLogger.log(module, Log.WARN, TAG, "XiaomiWallet rejected click for ${tab.displayLabel}")
            }
            flutterContainer.postDelayed(::syncHostState, 120L)
        }

        private fun dispatchSyntheticTap(target: View): Boolean {
            if (target.width <= 0 || target.height <= 0) return false
            return dispatchSyntheticTap(target, target.width / 2f, target.height / 2f)
        }

        private fun dispatchSyntheticTap(target: View, x: Float, y: Float): Boolean {
            val eventTime = android.os.SystemClock.uptimeMillis()
            val down = android.view.MotionEvent.obtain(
                eventTime,
                eventTime,
                android.view.MotionEvent.ACTION_DOWN,
                x,
                y,
                0
            )
            val up = android.view.MotionEvent.obtain(
                eventTime,
                eventTime + 24L,
                android.view.MotionEvent.ACTION_UP,
                x,
                y,
                0
            )
            return try {
                val downHandled = target.dispatchTouchEvent(down)
                val upHandled = target.dispatchTouchEvent(up)
                downHandled || upHandled
            } finally {
                down.recycle()
                up.recycle()
            }
        }

        private fun hideOriginalBar() {
            // X's host is also the business page. Its own Compose hide flag owns concealment.
            if (config === twitter || config === reddit) return
            if (config === xiaomiWallet ||
                (config.coordinateTabSurface && config !== xiaomiHealthWatchFaceMarket)
            ) return
            originalViews.forEach { view ->
                if (view.alpha != 0f) view.alpha = 0f
                if (config === qq && view.background != null) view.background = null
                if (view is ViewGroup) view.setWillNotDraw(true)
            }
        }

        private fun hideGitHubNavigationBars(content: ViewGroup) {
            if (config !== github) return
            val id = content.resources.getIdentifier("navigation_bar", "id", GitHubNavigation.PACKAGE)
            if (id == 0) return
            descendants(content).filter { it.id == id }.forEach { view ->
                rememberOriginalView(view)
                if (view.alpha != 0f) view.alpha = 0f
                if (view is ViewGroup) view.setWillNotDraw(true)
            }
            hideOriginalBar()
        }

        private fun releaseOriginalBarSpace() {
            // Pinterest's host hide/scroll logic compares translationY with measured height.
            if (config === pinterest || config === xiaohongshu || config === wechat || isNativeViewNavigation) return
            if (config === twitter) return
            if (config === qq || config === qqMusic || config === weibo || config === xiaomiWallet ||
                config.coordinateTabSurface
            ) return
            val bar = originalBar ?: return
            val params = bar.layoutParams ?: return
            val height = meetingNavigation?.collapsedHeight(bar) ?: 0
            if (params.height != height) {
                params.height = height
                bar.layoutParams = params
                bar.requestLayout()
            }
        }

        private fun releaseHostContentSpace() {
            val content = activity.findViewById<ViewGroup>(android.R.id.content) ?: return
            if (config === douShengSheng) {
                releaseDouShengShengPageNavigationInset()
            } else if (isMeituan) {
                releaseMeituanPageNavigationInset(content)
            } else if (isJd) {
                releaseJdPageNavigationInset(content)
            } else if (isAlipay) {
                releaseAlipayPageNavigationInset()
            } else if (config === appleMusic) {
                releaseAppleMusicPageNavigationInset(content)
            } else if (config === reddit) {
                releaseRedditPageNavigationInset(content)
            } else if (config === xiaomiStore) {
                releaseXiaomiStorePageNavigationInset(content)
            } else if (config === luckinCoffee) {
                releaseLuckinCoffeePageNavigationInset(content)
            } else if (config === tencentMeeting) {
                val home = findResourceView(content, "tabView") ?: return
                val pager = findResourceView(home, "viewPager") as? ViewGroup ?: return
                releaseTencentMeetingPageNavigationInset(pager)
            } else if (config === wechat) {
                releaseWeChatPageNavigationInset(content)
            } else if (config === qq) {
                releaseQQPageNavigationInset(content)
            } else if (config.packageName == PinduoduoNavigation.PACKAGE) {
                releasePinduoduoPageNavigationInset(content)
            } else if (config.packageName == InstagramNavigation.PACKAGE) {
                releaseInstagramPageNavigationInset(content)
            } else if (config === pinterest) {
                releasePinterestPageNavigationInset(content)
            } else if (config === cmbBank) {
                cmbBankPage?.let(::releaseCmbBankPageNavigationInset)
            } else if (config === xiaohongshu) {
                releaseXiaohongshuPageNavigationInset(content)
            } else if (config === cloudMusic) {
                val header = descendants(content).firstOrNull {
                    it.javaClass.simpleName == "TopHeaderLayout"
                } ?: return
                originalContentPaddings.putIfAbsent(
                    header,
                    intArrayOf(header.paddingLeft, header.paddingTop, header.paddingRight, header.paddingBottom)
                )
                if (header.paddingBottom != 0) {
                    header.setPadding(header.paddingLeft, header.paddingTop, header.paddingRight, 0)
                }
            } else if (config === qqMusic) {
                clearQQMusicBottomContainerBackground(content, "fya")
                clearQQMusicBottomContainerBackground(content, "fx4")

                releaseQQMusicPageNavigationInset(content)
                releaseQQMusicPager(content)
                if (selectedIndex.intValue == 3) logQQMusicBottomLayers(content)

                val player = findResourceView(content, config.miniPlayerResourceName ?: return) ?: return
                if (miniPlayer !== player) {
                    removeMiniPlayerBackground()
                    resetMiniPlayerPosition()
                    miniPlayer = player
                    originalMiniPlayerTranslationY = player.translationY
                    updateMiniPlayerTranslationTarget(player)
                }
                val params = player.layoutParams ?: return
                originalContentLayoutHeights.putIfAbsent(player, params.height)
                val density = content.resources.displayMetrics.density
                val targetPlayerHeight = (64f * density).toInt()
                if (params.height != targetPlayerHeight) {
                    params.height = targetPlayerHeight
                    player.layoutParams = params
                    player.requestLayout()
                }
                originalContentPaddings.putIfAbsent(
                    player,
                    intArrayOf(
                        player.paddingLeft,
                        player.paddingTop,
                        player.paddingRight,
                        player.paddingBottom
                    )
                )
                if (player.paddingTop != 0 || player.paddingBottom != 0) {
                    player.setPadding(
                        player.paddingLeft,
                        0,
                        player.paddingRight,
                        0
                    )
                }
            } else if (config === weibo) {
                val density = content.resources.displayMetrics.density
                descendants(content).filterIsInstance<ViewGroup>().forEach { tabContent ->
                    if (tabContent.id != android.R.id.tabcontent) return@forEach
                    if (tabContent.paddingBottom != 0) {
                        originalContentPaddings.putIfAbsent(
                            tabContent,
                            intArrayOf(
                                tabContent.paddingLeft,
                                tabContent.paddingTop,
                                tabContent.paddingRight,
                                tabContent.paddingBottom
                            )
                        )
                        tabContent.setPadding(
                            tabContent.paddingLeft,
                            tabContent.paddingTop,
                            tabContent.paddingRight,
                            0
                        )
                    }
                    for (index in 0 until tabContent.childCount) {
                        val pageRoot = tabContent.getChildAt(index)
                        val gap = tabContent.height - pageRoot.height
                        if (!pageRoot.isShown || pageRoot.width < tabContent.width * 3 / 4 ||
                            gap !in (32 * density).toInt()..(80 * density).toInt()
                        ) continue
                        val params = pageRoot.layoutParams ?: continue
                        originalContentLayoutHeights.putIfAbsent(pageRoot, params.height)
                        if (params.height != tabContent.height) {
                            params.height = tabContent.height
                            pageRoot.layoutParams = params
                            pageRoot.requestLayout()
                        }
                    }
                }
            }
        }

        /** Releases only the real system-bar reservation in Apple Music's page host. */
        private fun releaseAppleMusicPageNavigationInset(content: ViewGroup) {
            val navigationInset = navigationBarInset()
            if (navigationInset <= 0) return
            val pageHosts = sequenceOf<View>(content).plus(descendants(content))
                .filterIsInstance<ViewGroup>()
                .filter { resourceEntryName(it) == "navigation_host_group" }
                .toList()
            val pageHost = pageHosts.maxByOrNull { it.width.toLong() * it.height } ?: return
            sequenceOf<View>(pageHost).plus(descendants(pageHost)).forEach { view ->
                if (!view.isShown || view === nav || view === originalBar ||
                    view is ComposeView ||
                    view.height < navigationInset * 4 ||
                    view.width < pageHost.width * 3 / 4
                ) return@forEach

                if (view.paddingBottom == navigationInset) {
                    originalContentPaddings.putIfAbsent(
                        view,
                        intArrayOf(view.paddingLeft, view.paddingTop, view.paddingRight, view.paddingBottom)
                    )
                    view.setPadding(view.paddingLeft, view.paddingTop, view.paddingRight, 0)
                }

                val params = view.layoutParams as? ViewGroup.MarginLayoutParams ?: return@forEach
                if (params.bottomMargin == navigationInset) {
                    originalContentBottomMargins.putIfAbsent(view, params.bottomMargin)
                    params.bottomMargin = 0
                    view.layoutParams = params
                }
            }

            // PlayerScrollingViewBehavior shortens the active fragment host by the full
            // native player/navigation peek height, not merely the system navigation inset.
            // Derive that reservation from the two same-named hosts and release it locally.
            val visiblePage = pageHosts
                .filter { it !== pageHost && it.isShown && isDescendantOf(it, pageHost) }
                .maxByOrNull { it.width.toLong() * it.height }
                ?: return
            val hostLocation = IntArray(2).also(pageHost::getLocationInWindow)
            val pageLocation = IntArray(2).also(visiblePage::getLocationInWindow)
            val reservedBottom = hostLocation[1] + pageHost.height -
                (pageLocation[1] + visiblePage.height)
            if (reservedBottom <= navigationInset || reservedBottom > pageHost.height / 2) return

            if (pageHost.paddingBottom == reservedBottom) {
                originalContentPaddings.putIfAbsent(
                    pageHost,
                    intArrayOf(
                        pageHost.paddingLeft,
                        pageHost.paddingTop,
                        pageHost.paddingRight,
                        pageHost.paddingBottom
                    )
                )
                pageHost.setPadding(
                    pageHost.paddingLeft,
                    pageHost.paddingTop,
                    pageHost.paddingRight,
                    0
                )
            }
            val parent = visiblePage.parent as? ViewGroup ?: return
            if (parent !== pageHost) return
            val params = visiblePage.layoutParams
            originalContentLayoutHeights.putIfAbsent(visiblePage, params.height)
            if (params.height != ViewGroup.LayoutParams.MATCH_PARENT) {
                params.height = ViewGroup.LayoutParams.MATCH_PARENT
                visiblePage.layoutParams = params
            }
            val left = pageHost.paddingLeft
            val top = pageHost.paddingTop
            val right = pageHost.width - pageHost.paddingRight
            val bottom = pageHost.height - pageHost.paddingBottom
            if (right > left && bottom > top &&
                (visiblePage.left != left || visiblePage.top != top ||
                    visiblePage.right != right || visiblePage.bottom != bottom)
            ) {
                visiblePage.measure(
                    View.MeasureSpec.makeMeasureSpec(right - left, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(bottom - top, View.MeasureSpec.EXACTLY)
                )
                visiblePage.layout(left, top, right, bottom)
            }
        }

        private fun updateAppleMusicBottomChrome(content: ViewGroup, showPlayer: Boolean) {
            if (config !== appleMusic) return
            listOf("bottom_navigation_tabs_frame", "player_sheet_container")
                .forEach { resourceName ->
                val view = findResourceView(content, resourceName) ?: return@forEach
                if (!originalContentBackgrounds.containsKey(view)) {
                    originalContentBackgrounds[view] = view.background
                }
                originalAppleBottomChromeAlphas.putIfAbsent(view, view.alpha)
                if (view is ViewGroup) {
                    originalContentWillNotDraw.putIfAbsent(view, view.willNotDraw())
                }
                val conceal = resourceName == "bottom_navigation_tabs_frame" || !showPlayer
                if (conceal) {
                    if (view.background != null) view.background = null
                    view.alpha = 0f
                    (view as? ViewGroup)?.setWillNotDraw(true)
                } else {
                    view.background = originalContentBackgrounds[view]
                    view.alpha = originalAppleBottomChromeAlphas[view] ?: 1f
                    (view as? ViewGroup)?.let { group ->
                        originalContentWillNotDraw[group]?.let(group::setWillNotDraw)
                    }
                }
            }
        }

        private fun releaseRedditPageNavigationInset(content: ViewGroup) {
            val id = content.resources.getIdentifier("main_activity_navhost", "id", RedditNavigation.PACKAGE)
            val page = content.findViewById<ViewGroup>(id) ?: return
            releaseVerifiedPageNavigationInset(page)
        }

        /** Only the verified Reddit business tree uses this inset rule. */
        private fun releaseVerifiedPageNavigationInset(page: ViewGroup) {
            val inset = navigationBarInset()
            if (inset <= 0) return
            sequenceOf<View>(page).plus(descendants(page)).forEach { view ->
                if (!view.isShown || view === nav || (nav != null && isDescendantOf(view, nav!!)) ||
                    view.height < inset * 4 || view.width < page.width * 3 / 4
                ) return@forEach
                if (view.paddingBottom == inset) {
                    originalContentPaddings.putIfAbsent(view, intArrayOf(
                        view.paddingLeft, view.paddingTop, view.paddingRight, view.paddingBottom))
                    view.setPadding(view.paddingLeft, view.paddingTop, view.paddingRight, 0)
                }
                val params = view.layoutParams as? ViewGroup.MarginLayoutParams ?: return@forEach
                if (params.bottomMargin == inset) {
                    originalContentBottomMargins.putIfAbsent(view, params.bottomMargin)
                    params.bottomMargin = 0
                    view.layoutParams = params
                }
            }
        }

        /** Removes only host containers that explicitly reserve the real system navigation inset. */
        private fun releaseXiaomiStorePageNavigationInset(content: ViewGroup) {
            val navigationInset = navigationBarInset()
            if (navigationInset <= 0) return
            val originalBar = originalBar
            val injectedNav = nav
            sequenceOf<View>(content).plus(descendants(content)).forEach { view ->
                if (!view.isShown || view === injectedNav || view === originalBar ||
                    view.height < navigationInset * 4 || view.width < content.width * 3 / 4 ||
                    (originalBar != null && (isDescendantOf(view, originalBar) || isDescendantOf(originalBar, view)))
                ) return@forEach

                if (view.paddingBottom == navigationInset) {
                    originalContentPaddings.putIfAbsent(
                        view,
                        intArrayOf(view.paddingLeft, view.paddingTop, view.paddingRight, view.paddingBottom)
                    )
                    view.setPadding(view.paddingLeft, view.paddingTop, view.paddingRight, 0)
                }

                val params = view.layoutParams as? ViewGroup.MarginLayoutParams ?: return@forEach
                if (params.bottomMargin == navigationInset) {
                    originalContentBottomMargins.putIfAbsent(view, params.bottomMargin)
                    params.bottomMargin = 0
                    view.layoutParams = params
                }
            }
        }

        /** Luckin's platform tab frame reserves its fixed 56dp tab height as a page margin. */
        private fun releaseLuckinCoffeePageNavigationInset(content: ViewGroup) {
            val page = findResourceView(content, config.pageContentResourceName ?: return) ?: return
            val params = page.layoutParams as? ViewGroup.MarginLayoutParams ?: return
            val reservedTabHeight = runCatching {
                page.resources.getDimensionPixelSize(
                    page.resources.getIdentifier("platformTabHeight", "dimen", config.packageName)
                )
            }.getOrDefault(0)
            if (reservedTabHeight > 0 && params.bottomMargin == reservedTabHeight) {
                originalContentBottomMargins.putIfAbsent(page, params.bottomMargin)
                params.bottomMargin = 0
                page.layoutParams = params
                page.requestLayout()
            }
            val navigationInset = navigationBarInset()
            if (navigationInset <= 0) return
            descendants(page).forEach { view ->
                if (!view.isShown || view is ComposeView ||
                    view.height < navigationInset * 4 || view.width < page.width * 3 / 4
                ) return@forEach
                if (view.paddingBottom == navigationInset) {
                    originalContentPaddings.putIfAbsent(
                        view,
                        intArrayOf(view.paddingLeft, view.paddingTop, view.paddingRight, view.paddingBottom)
                    )
                    view.setPadding(view.paddingLeft, view.paddingTop, view.paddingRight, 0)
                }
                val childParams = view.layoutParams as? ViewGroup.MarginLayoutParams ?: return@forEach
                if (childParams.bottomMargin == navigationInset) {
                    originalContentBottomMargins.putIfAbsent(view, childParams.bottomMargin)
                    childParams.bottomMargin = 0
                    view.layoutParams = childParams
                }
            }
        }

        private fun releaseTencentMeetingPageNavigationInset(pager: ViewGroup) {
            val inset = navigationBarInset()
            if (inset <= 0) return
            descendants(pager).forEach { view ->
                if (!view.isShown || view is ComposeView || view.height < inset * 4 ||
                    view.width < pager.width * 3 / 4
                ) return@forEach
                if (view.paddingBottom == inset) {
                    originalContentPaddings.putIfAbsent(view, intArrayOf(
                        view.paddingLeft, view.paddingTop, view.paddingRight, view.paddingBottom
                    ))
                    view.setPadding(view.paddingLeft, view.paddingTop, view.paddingRight, 0)
                }
                val params = view.layoutParams as? ViewGroup.MarginLayoutParams ?: return@forEach
                if (params.bottomMargin == inset) {
                    originalContentBottomMargins.putIfAbsent(view, params.bottomMargin)
                    params.bottomMargin = 0
                    view.layoutParams = params
                }
            }
        }

        private fun releaseCmbBankPageNavigationInset(page: ViewGroup) {
            val inset = navigationBarInset()
            if (inset <= 0) return
            descendants(page).forEach { view ->
                if (!view.isShown || view is ComposeView || view === originalBar ||
                    view === cmbBankBackground || view.height < inset * 4 ||
                    view.width < page.width * 3 / 4
                ) return@forEach
                if (view.paddingBottom == inset) {
                    originalContentPaddings.putIfAbsent(view, intArrayOf(
                        view.paddingLeft, view.paddingTop, view.paddingRight, view.paddingBottom
                    ))
                    view.setPadding(view.paddingLeft, view.paddingTop, view.paddingRight, 0)
                }
                val params = view.layoutParams as? ViewGroup.MarginLayoutParams ?: return@forEach
                if (params.bottomMargin == inset) {
                    originalContentBottomMargins.putIfAbsent(view, params.bottomMargin)
                    params.bottomMargin = 0
                    view.layoutParams = params
                }
            }
        }

        private fun releaseWeChatPageNavigationInset(content: ViewGroup) {
            val inset = navigationBarInset()
            if (inset <= 0) return
            descendants(content).forEach { view ->
                if (!view.isShown || view is ComposeView || view === originalBar ||
                    view.height < inset * 4 || view.width < content.width * 3 / 4
                ) return@forEach
                if (view.paddingBottom == inset) {
                    originalContentPaddings.putIfAbsent(view, intArrayOf(
                        view.paddingLeft, view.paddingTop, view.paddingRight, view.paddingBottom
                    ))
                    view.setPadding(view.paddingLeft, view.paddingTop, view.paddingRight, 0)
                }
                val params = view.layoutParams as? ViewGroup.MarginLayoutParams ?: return@forEach
                if (params.bottomMargin == inset) {
                    originalContentBottomMargins.putIfAbsent(view, params.bottomMargin)
                    params.bottomMargin = 0
                    view.layoutParams = params
                }
            }
        }

        /** Releases only QQ's page-level navigation reservation, keeping the native TabBarView intact. */
        private fun releaseQQPageNavigationInset(content: ViewGroup) {
            val inset = navigationBarInset()
            if (inset <= 0) return
            val injectedNav = nav
            val detectedBar = originalBar
            val qqBarClass = "com.tencent.mobileqq.widget.TabBarView"
            descendants(content).forEach { view ->
                if (!view.isShown || view is ComposeView || view === injectedNav ||
                    view === detectedBar ||
                    (injectedNav != null && (isDescendantOf(view, injectedNav) || isDescendantOf(injectedNav, view))) ||
                    (detectedBar != null && (isDescendantOf(view, detectedBar) || isDescendantOf(detectedBar, view))) ||
                    view.javaClass.name == qqBarClass ||
                    view.height < inset * 4 || view.width < content.width * 3 / 4
                ) return@forEach

                // QQ 9.3.75 uses these page hosts on Contacts/Dynamic; retain the
                // structural guard so a future release cannot clear arbitrary rows.
                val name = view.javaClass.name
                val likelyPageHost = name.contains("CommonRefreshLayout") ||
                    name.contains("PullToZoomHeaderFrameLayout") ||
                    view.parent === content || view.width >= content.width * 0.9f
                if (!likelyPageHost) return@forEach
                if (view.paddingBottom == inset) {
                    originalContentPaddings.putIfAbsent(view, intArrayOf(
                        view.paddingLeft, view.paddingTop, view.paddingRight, view.paddingBottom
                    ))
                    view.setPadding(view.paddingLeft, view.paddingTop, view.paddingRight, 0)
                }
                val params = view.layoutParams as? ViewGroup.MarginLayoutParams ?: return@forEach
                if (params.bottomMargin == inset) {
                    originalContentBottomMargins.putIfAbsent(view, params.bottomMargin)
                    params.bottomMargin = 0
                    view.layoutParams = params
                }
            }
        }

        private fun releaseDouShengShengPageNavigationInset() {
            val page = originalBar?.let(DouShengShengNavigation::page) ?: return
            val inset = navigationBarInset()
            if (inset <= 0) return
            // The verified koc layout already fills its parent. Only remove a real
            // system inset on large live business containers, never guessed tab heights.
            descendants(page).filterIsInstance<ViewGroup>().filter {
                it.isShown && it.width >= page.width * .75f && it.height >= page.height * .5f
            }.forEach { view ->
                if (view.paddingBottom == inset) {
                    originalContentPaddings.putIfAbsent(view, intArrayOf(
                        view.paddingLeft, view.paddingTop, view.paddingRight, view.paddingBottom))
                    view.setPadding(view.paddingLeft, view.paddingTop, view.paddingRight, 0)
                }
                val params = view.layoutParams as? ViewGroup.MarginLayoutParams ?: return@forEach
                if (params.bottomMargin == inset) {
                    originalContentBottomMargins.putIfAbsent(view, params.bottomMargin)
                    params.bottomMargin = 0
                    view.layoutParams = params
                }
            }
        }

        private fun releaseMeituanPageNavigationInset(content: ViewGroup) {
            if (config === meituanTakeout) {
                maintainMeituanTakeoutSurface()
                return
            }
            val bar = originalBar ?: return
            val page = findResourceView(content, "main") as? ViewGroup ?: return
            // Only the verified main page; never clear detail/MSC reservations.
            val parent = bar.parent as? ViewGroup ?: return
            if (page.parent !== parent && page.parent !== parent.parent) return
            val params = page.layoutParams as? ViewGroup.MarginLayoutParams ?: return
            val inset = navigationBarInset()
            val density = page.resources.displayMetrics.density
            val hostHeights = setOf((48 * density + .5f).toInt(), (52 * density + .5f).toInt())
            if (params.bottomMargin > 0 && (params.bottomMargin in hostHeights ||
                    hostHeights.any { params.bottomMargin == it + inset } ||
                    (inset > 0 && params.bottomMargin == inset))) {
                originalContentBottomMargins.putIfAbsent(page, params.bottomMargin)
                params.bottomMargin = 0
                page.layoutParams = params
            }
            if (inset > 0 && page.paddingBottom == inset) {
                originalContentPaddings.putIfAbsent(page, intArrayOf(
                    page.paddingLeft, page.paddingTop, page.paddingRight, page.paddingBottom))
                page.setPadding(page.paddingLeft, page.paddingTop, page.paddingRight, 0)
            }
        }

        private fun releaseJdPageNavigationInset(content: ViewGroup) {
            val inset = navigationBarInset()
            val target = jdBlurTarget ?: jdMainContent ?: return
            if (!jdIsAiMode) {
                (target.layoutParams as? android.widget.RelativeLayout.LayoutParams)?.let { params ->
                    if (!originalRelativeBottomRules.containsKey(target)) {
                        originalRelativeBottomRules[target] = RelativeBottomRules(
                            above = params.rules[android.widget.RelativeLayout.ABOVE],
                            alignParentBottom = params.rules[android.widget.RelativeLayout.ALIGN_PARENT_BOTTOM]
                        )
                    }
                    originalContentBottomMargins.putIfAbsent(target, params.bottomMargin)
                    var changed = false
                    if (params.rules[android.widget.RelativeLayout.ABOVE] != 0) {
                        params.removeRule(android.widget.RelativeLayout.ABOVE)
                        changed = true
                    }
                    if (params.rules[android.widget.RelativeLayout.ALIGN_PARENT_BOTTOM] == 0) {
                        params.addRule(android.widget.RelativeLayout.ALIGN_PARENT_BOTTOM)
                        changed = true
                    }
                    if (params.bottomMargin != 0) {
                        params.bottomMargin = 0
                        changed = true
                    }
                    if (changed) target.layoutParams = params
                }
            } else {
                (target.layoutParams as? ViewGroup.MarginLayoutParams)?.let { params ->
                    if (params.bottomMargin > 0 && (inset <= 0 || params.bottomMargin == inset)) {
                        originalContentBottomMargins.putIfAbsent(target, params.bottomMargin)
                        params.bottomMargin = 0
                        target.layoutParams = params
                    }
                }
            }
            val inner = jdMainContent ?: target
            if (inset > 0 && inner.paddingBottom == inset) {
                originalContentPaddings.putIfAbsent(
                    inner,
                    intArrayOf(inner.paddingLeft, inner.paddingTop, inner.paddingRight, inner.paddingBottom)
                )
                inner.setPadding(inner.paddingLeft, inner.paddingTop, inner.paddingRight, 0)
            }
        }

        private fun releaseAlipayPageNavigationInset() {
            val tabContent = alipayTabContent ?: return
            val inset = navigationBarInset()
            (tabContent.layoutParams as? ViewGroup.MarginLayoutParams)?.let { params ->
                if (params.bottomMargin > 0) {
                    originalContentBottomMargins.putIfAbsent(tabContent, params.bottomMargin)
                    params.bottomMargin = 0
                    tabContent.layoutParams = params
                }
            }
            if (inset > 0 && tabContent.paddingBottom == inset) {
                originalContentPaddings.putIfAbsent(
                    tabContent,
                    intArrayOf(
                        tabContent.paddingLeft,
                        tabContent.paddingTop,
                        tabContent.paddingRight,
                        tabContent.paddingBottom
                    )
                )
                tabContent.setPadding(tabContent.paddingLeft, tabContent.paddingTop, tabContent.paddingRight, 0)
            }
        }

        private fun maintainMeituanTakeoutSurface() {
            val surface = originalBar?.let(MeituanTakeoutLayout::resolve)
            meituanTakeoutBackdropSource = surface?.page
            surface ?: return
            // This sibling owns the white plate, divider and asynchronous skin.
            // Remove its own drawable too, and reapply after host skin/page updates.
            rememberOriginalView(surface.background)
            if (surface.background.background != null) surface.background.background = null
            if (surface.background.alpha != 0f) surface.background.alpha = 0f
            surface.background.setWillNotDraw(true)
            val page = surface.page
            val inset = navigationBarInset()
            val params = page.layoutParams as? ViewGroup.MarginLayoutParams
            if (params != null && params.bottomMargin > 0 &&
                params.bottomMargin in MeituanTakeoutLayout.reservedHeights(surface, inset)) {
                originalContentBottomMargins.putIfAbsent(page, params.bottomMargin)
                params.bottomMargin = 0
                page.layoutParams = params
            }
            if (inset > 0 && page.paddingBottom == inset) {
                originalContentPaddings.putIfAbsent(page, intArrayOf(
                    page.paddingLeft, page.paddingTop, page.paddingRight, page.paddingBottom))
                page.setPadding(page.paddingLeft, page.paddingTop, page.paddingRight, 0)
            }
        }

        private fun releasePinduoduoPageNavigationInset(content: ViewGroup) {
            val inset = navigationBarInset()
            if (inset <= 0) return
            val injectedNav = nav
            val detectedBar = originalBar
            descendants(content).forEach { view ->
                if (!view.isShown || view is ComposeView || view === injectedNav ||
                    view === detectedBar ||
                    (injectedNav != null && isDescendantOf(view, injectedNav)) ||
                    (detectedBar != null && (isDescendantOf(view, detectedBar) || isDescendantOf(detectedBar, view))) ||
                    view.height < inset * 4 || view.width < content.width * 3 / 4
                ) return@forEach
                if (view.paddingBottom == inset) {
                    originalContentPaddings.putIfAbsent(view, intArrayOf(
                        view.paddingLeft, view.paddingTop, view.paddingRight, view.paddingBottom
                    ))
                    view.setPadding(view.paddingLeft, view.paddingTop, view.paddingRight, 0)
                }
                val params = view.layoutParams as? ViewGroup.MarginLayoutParams ?: return@forEach
                if (params.bottomMargin == inset) {
                    originalContentBottomMargins.putIfAbsent(view, params.bottomMargin)
                    params.bottomMargin = 0
                    view.layoutParams = params
                }
            }
        }

        private fun syncXHostState() {
            if (!resumed || nav == null) return
            val content = activity.findViewById<ViewGroup>(android.R.id.content) ?: return
            val before = selectedIndex.intValue
            val detected = detectBottomBar(content)
            if (detected == null) {
                nav?.visibility = View.GONE
            xNavigation?.setActive(false)
                restoreHostContentSpace()
                ImmersiveNavigationHooks.deactivate(activity)
                restoreSystemNavigationBar()
                return
            }
            originalBar = detected.container
            detectedTabs = detected.tabs
            if (navigationTabs != detected.tabs) navigationTabs = detected.tabs
            nav?.visibility = View.VISIBLE
            xNavigation?.setActive(true, navigationOccupiedHeight())
            val now = android.os.SystemClock.uptimeMillis()
            if (before != selectedIndex.intValue || now - xLastInsetMaintenanceAt >= 500L) {
                xLastInsetMaintenanceAt = now
                configureSystemNavigationBar()
                ImmersiveNavigationHooks.activate(activity)
                releaseXPageNavigationInset(content)
                updateNavigationOverlayHeight()
            }
        }

        private fun syncGitHubHostState() {
            if (!resumed || nav == null) return
            val content = activity.findViewById<ViewGroup>(android.R.id.content) ?: return
            val detected = detectBottomBar(content)
            if (detected == null) {
                nav?.visibility = View.GONE
                GitHubNavigation.setActive(activity, false)
                restoreHostContentSpace()
                hideGitHubNavigationBars(content)
                ImmersiveNavigationHooks.deactivate(activity)
                restoreSystemNavigationBar()
                return
            }
            val barChanged = detected.container !== originalBar
            if (barChanged) {
                restoreHostContentSpace()
                restoreOriginalBar()
                originalBar = detected.container
                rememberOriginalNavigationLayers(content, detected.container)
            }
            detectedTabs = detected.tabs
            if (!sameNavigationTabs(navigationTabs, detected.tabs)) {
                navigationTabs = detected.tabs
            }
            nav?.visibility = View.VISIBLE
            GitHubNavigation.setActive(
                activity,
                true,
                navigationOccupiedHeight(),
                githubNavigation?.isRoot() == true,
            )
            val now = android.os.SystemClock.uptimeMillis()
            if (barChanged || now - githubLastInsetMaintenanceAt >= 500L) {
                githubLastInsetMaintenanceAt = now
                configureSystemNavigationBar()
                ImmersiveNavigationHooks.activate(activity)
                releaseGitHubPageNavigationInset(content)
                releaseOriginalBarSpace()
                hideOriginalBar()
                updateNavigationOverlayHeight()
            }
        }

        private fun releaseXPageNavigationInset(content: ViewGroup) {
            val inset = navigationBarInset()
            if (inset <= 0) return
            val injectedNav = nav
            // XNavigation preserves the overlay's business-content avoidance in host Compose.
            // Only release duplicate system-inset reservations on large View containers.
            descendants(content).forEach { view ->
                if (!view.isShown || view is ComposeView || view === injectedNav ||
                    (injectedNav != null && isDescendantOf(view, injectedNav)) ||
                    view.width < content.width * 0.9f || view.height < inset * 4
                ) return@forEach
                if (view.paddingBottom == inset) {
                    originalContentPaddings.putIfAbsent(view, intArrayOf(
                        view.paddingLeft, view.paddingTop, view.paddingRight, view.paddingBottom
                    ))
                    view.setPadding(view.paddingLeft, view.paddingTop, view.paddingRight, 0)
                }
                val params = view.layoutParams as? ViewGroup.MarginLayoutParams
                if (params != null && params.bottomMargin == inset) {
                    originalContentBottomMargins.putIfAbsent(view, params.bottomMargin)
                    params.bottomMargin = 0
                    view.layoutParams = params
                }
            }
        }

        private fun releaseGitHubPageNavigationInset(content: ViewGroup) {
            val inset = navigationBarInset()
            if (inset <= 0) return
            val injectedNav = nav
            val detectedBar = originalBar
            descendants(content).forEach { view ->
                if (!view.isShown || view is ComposeView || view === injectedNav || view === detectedBar ||
                    (injectedNav != null && isDescendantOf(view, injectedNav)) ||
                    (detectedBar != null && (isDescendantOf(view, detectedBar) || isDescendantOf(detectedBar, view))) ||
                    view.width < content.width * 0.9f || view.height < inset * 4
                ) return@forEach
                if (view.paddingBottom == inset) {
                    originalContentPaddings.putIfAbsent(view, intArrayOf(
                        view.paddingLeft, view.paddingTop, view.paddingRight, view.paddingBottom
                    ))
                    view.setPadding(view.paddingLeft, view.paddingTop, view.paddingRight, 0)
                }
                val params = view.layoutParams as? ViewGroup.MarginLayoutParams
                if (params != null && params.bottomMargin == inset) {
                    originalContentBottomMargins.putIfAbsent(view, params.bottomMargin)
                    params.bottomMargin = 0
                    view.layoutParams = params
                }
            }
        }

        private fun releaseInstagramPageNavigationInset(content: ViewGroup) {
            val inset = navigationBarInset()
            if (inset <= 0) return
            val injectedNav = nav
            val detectedBar = originalBar
            val resourceNames = setOf(
                "layout_container_main_wrapper",
                "layout_container_main",
                "swipeable_tab_view_pager"
            )
            descendants(content).forEach { view ->
                if (!view.isShown || view is ComposeView || view === injectedNav || view === detectedBar ||
                    (injectedNav != null && isDescendantOf(view, injectedNav)) ||
                    (detectedBar != null && (isDescendantOf(view, detectedBar) || isDescendantOf(detectedBar, view)))
                ) return@forEach
                val resourceName = view.id.takeIf { it != View.NO_ID }?.let {
                    runCatching { view.resources.getResourceEntryName(it) }.getOrNull()
                }
                val params = view.layoutParams as? ViewGroup.MarginLayoutParams
                val targeted = resourceName in resourceNames
                val widePage = view.width >= content.width * 0.9f && view.height >= inset * 4
                if (!targeted && !widePage) return@forEach
                if (targeted && params != null &&
                    (resourceName == "layout_container_main_wrapper" && params.bottomMargin > 50 ||
                        resourceName != "layout_container_main_wrapper")
                ) {
                    originalContentBottomMargins.putIfAbsent(view, params.bottomMargin)
                    if (params.bottomMargin != 0) {
                        params.bottomMargin = 0
                        view.layoutParams = params
                    }
                }
                if (!targeted && view.paddingBottom == inset) {
                    originalContentPaddings.putIfAbsent(view, intArrayOf(
                        view.paddingLeft, view.paddingTop, view.paddingRight, view.paddingBottom
                    ))
                    view.setPadding(view.paddingLeft, view.paddingTop, view.paddingRight, 0)
                }
                if (!targeted && params != null && params.bottomMargin == inset) {
                    originalContentBottomMargins.putIfAbsent(view, params.bottomMargin)
                    params.bottomMargin = 0
                    view.layoutParams = params
                }
            }
        }

        private fun releasePinterestPageNavigationInset(content: ViewGroup) {
            val page = findResourceView(content, "main_container") as? ViewGroup ?: return
            val inset = navigationBarInset()
            val injectedNav = nav
            val bar = originalBar
            descendants(page).forEach { view ->
                if (!view.isShown || view is ComposeView || view === injectedNav || view === bar ||
                    (injectedNav != null && isDescendantOf(view, injectedNav)) ||
                    (bar != null && (isDescendantOf(view, bar) || isDescendantOf(bar, view)))
                ) return@forEach
                val name = view.id.takeIf { it != View.NO_ID }?.let {
                    runCatching { view.resources.getResourceEntryName(it) }.getOrNull()
                }
                // XML bottom_nav_offset_view is specifically a native-tab spacer.
                if (name == "bottom_nav_offset") {
                    view.layoutParams?.takeIf { it.height != 0 }?.let { params ->
                        originalContentLayoutHeights.putIfAbsent(view, params.height)
                        params.height = 0
                        view.layoutParams = params
                    }
                    return@forEach
                }
                if (inset <= 0 || view.width < page.width * .9f || view.height < inset * 4) return@forEach
                if (view.paddingBottom == inset) {
                    originalContentPaddings.putIfAbsent(view, intArrayOf(view.paddingLeft, view.paddingTop, view.paddingRight, view.paddingBottom))
                    view.setPadding(view.paddingLeft, view.paddingTop, view.paddingRight, 0)
                }
                val params = view.layoutParams as? ViewGroup.MarginLayoutParams
                if (params != null && params.bottomMargin == inset) {
                    originalContentBottomMargins.putIfAbsent(view, params.bottomMargin)
                    params.bottomMargin = 0
                    view.layoutParams = params
                }
            }
        }

        private fun releaseXiaohongshuPageNavigationInset(content: ViewGroup) {
            val bar = originalBar ?: return
            val inset = navigationBarInset()
            val density = content.resources.displayMetrics.density
            fun isPager(view: View): Boolean = generateSequence(view.javaClass as Class<*>?) { it.superclass }
                .any { it.name.endsWith(".ViewPager") || it.name.endsWith(".ViewPager2") ||
                    it.name.endsWith(".ExploreScrollableViewPager") }
            for (view in descendants(content)) {
                if (!view.isShown || view is ComposeView || view === bar ||
                    isDescendantOf(view, bar) || isDescendantOf(bar, view) ||
                    view.width < content.width * 0.75f || view.height < maxOf(inset * 4, (160 * density).toInt())
                ) continue
                val params = view.layoutParams as? ViewGroup.MarginLayoutParams
                val isMainPager = isPager(view) &&
                    generateSequence(view.parent as? View) { it.parent as? View }
                        .takeWhile { it !== content }.none(::isPager)
                // Both decompiled ContentView layouts reserve the native row's height.
                // A renamed pager must still match the measured row before we change it.
                val knownPager = view.javaClass.name == "com.xingin.redview.viewpage.ExploreScrollableViewPager"
                if (params != null && params.bottomMargin > 0 &&
                    ((isMainPager && (knownPager || params.bottomMargin == bar.height)) ||
                        (inset > 0 && params.bottomMargin == inset))
                ) {
                    originalContentBottomMargins.putIfAbsent(view, params.bottomMargin)
                    params.bottomMargin = 0
                    view.layoutParams = params
                }
                if (inset > 0 && view.paddingBottom == inset) {
                    originalContentPaddings.putIfAbsent(view,
                        intArrayOf(view.paddingLeft, view.paddingTop, view.paddingRight, view.paddingBottom))
                    view.setPadding(view.paddingLeft, view.paddingTop, view.paddingRight, 0)
                }
            }
        }

        private fun restoreHostContentSpace() {
            meituanTakeoutOrderLayout?.restore()
            originalContentBottomMargins.forEach { (view, bottomMargin) ->
                (view.layoutParams as? ViewGroup.MarginLayoutParams)?.let { params ->
                    if (params.bottomMargin != bottomMargin) {
                        params.bottomMargin = bottomMargin
                        view.layoutParams = params
                    }
                }
            }
            originalContentBottomMargins.clear()
            originalContentPaddings.forEach { (view, padding) ->
                view.setPadding(padding[0], padding[1], padding[2], padding[3])
            }
            originalContentPaddings.clear()
            originalContentLayoutWidths.forEach { (view, width) ->
                view.layoutParams?.takeIf { it.width != width }?.let { params ->
                    params.width = width
                    view.layoutParams = params
                }
            }
            originalContentLayoutWidths.clear()
            originalContentLayoutHeights.forEach { (view, height) ->
                view.layoutParams?.takeIf { it.height != height }?.let { params ->
                    params.height = height
                    view.layoutParams = params
                }
            }
            originalContentLayoutHeights.clear()
            originalContentBackgrounds.forEach { (view, background) ->
                view.background = background
            }
            originalContentBackgrounds.clear()
            originalAppleBottomChromeAlphas.forEach { (view, alpha) -> view.alpha = alpha }
            originalAppleBottomChromeAlphas.clear()
            originalContentWillNotDraw.forEach { (view, willNotDraw) ->
                view.setWillNotDraw(willNotDraw)
            }
            originalContentWillNotDraw.clear()
            originalClipStates.forEach { (view, state) ->
                view.clipChildren = state.clipChildren
                view.clipToPadding = state.clipToPadding
            }
            originalClipStates.clear()
            originalRelativeBottomRules.forEach { (view, rules) ->
                (view.layoutParams as? android.widget.RelativeLayout.LayoutParams)?.let { params ->
                    params.removeRule(android.widget.RelativeLayout.ABOVE)
                    params.removeRule(android.widget.RelativeLayout.ALIGN_PARENT_BOTTOM)
                    if (rules.above != 0) {
                        params.addRule(android.widget.RelativeLayout.ABOVE, rules.above)
                    }
                    if (rules.alignParentBottom != 0) {
                        params.addRule(android.widget.RelativeLayout.ALIGN_PARENT_BOTTOM)
                    }
                    view.layoutParams = params
                }
            }
            originalRelativeBottomRules.clear()
            restoreAppleMusicPlayerSheet()
        }

        private fun resizeQQMusicMiniPlayerContent(content: ViewGroup, density: Float) {
            val artworkSize = (44f * density).toInt()
            setQQMusicViewSize(content, "hd9", artworkSize, artworkSize)
            setQQMusicViewSize(content, "g6i", artworkSize, artworkSize)
            setQQMusicViewSize(content, "hd4", artworkSize, artworkSize)
            setQQMusicViewSize(content, "hd_", artworkSize, artworkSize)

            listOf("fxm", "fxx", "fxr", "hdc", "hd6").forEach { resourceName ->
                val view = findResourceView(content, resourceName) ?: return@forEach
                val params = view.layoutParams ?: return@forEach
                originalContentLayoutHeights.putIfAbsent(view, params.height)
                if (params.height != ViewGroup.LayoutParams.MATCH_PARENT) {
                    params.height = ViewGroup.LayoutParams.MATCH_PARENT
                    view.layoutParams = params
                    view.requestLayout()
                }
            }
        }

        private fun setQQMusicViewSize(
            content: ViewGroup,
            resourceName: String,
            width: Int,
            height: Int
        ) {
            val view = findResourceView(content, resourceName) ?: return
            val params = view.layoutParams ?: return
            originalContentLayoutWidths.putIfAbsent(view, params.width)
            originalContentLayoutHeights.putIfAbsent(view, params.height)
            if (params.width != width || params.height != height) {
                params.width = width
                params.height = height
                view.layoutParams = params
                view.requestLayout()
            }
        }

        private fun logQQMusicBottomLayers(content: ViewGroup) {
            val density = content.resources.displayMetrics.density
            val contentLocation = IntArray(2).also(content::getLocationInWindow)
            val contentBottom = contentLocation[1] + content.height
            val bottomBandTop = contentBottom - (220f * density).toInt()
            val layers = descendants(content)
                .mapNotNull { view ->
                    if (!view.isShown || view.width < content.width * 3 / 4) return@mapNotNull null
                    val visibleBounds = android.graphics.Rect()
                    if (!view.getGlobalVisibleRect(visibleBounds) ||
                        visibleBounds.bottom < bottomBandTop || visibleBounds.top >= contentBottom
                    ) return@mapNotNull null
                    val isBottomOverlay = view.height <= (240f * density).toInt()
                    if (view.background == null && !isBottomOverlay) return@mapNotNull null
                    view to visibleBounds
                }
                .sortedWith(
                    compareByDescending<Pair<View, android.graphics.Rect>> { it.first.z }
                        .thenByDescending { it.second.top }
                )
                .map { (view, visibleBounds) ->
                    val location = IntArray(2).also(view::getLocationInWindow)
                    val name = if (view.id == View.NO_ID) "-" else runCatching {
                        view.resources.getResourceEntryName(view.id)
                    }.getOrDefault("?")
                    val margin = (view.layoutParams as? ViewGroup.MarginLayoutParams)?.bottomMargin ?: 0
                    val background = when (val drawable = view.background) {
                        is android.graphics.drawable.ColorDrawable ->
                            "Color#${drawable.color.toUInt().toString(16)}"
                        null -> "none"
                        else -> drawable.javaClass.simpleName
                    }
                    "$name:${view.javaClass.simpleName}@${location[1]}+${view.height}" +
                        "/visible=${visibleBounds.top}-${visibleBounds.bottom}/z${view.z}" +
                        "/p${view.paddingBottom}/m$margin/a${view.alpha}/$background"
                }
                .take(64)
                .joinToString(" | ")
            if (layers == lastQQMusicBottomLayers) return
            lastQQMusicBottomLayers = layers
            layers.chunked(3000).forEachIndexed { index, chunk ->
                Log.i(TAG, "QQMusic starlight bottom[$index]: $chunk")
            }
        }

        private fun clearQQMusicBottomContainerBackground(content: ViewGroup, resourceName: String): View? {
            val view = findResourceView(content, resourceName) ?: return null
            if (!originalContentBackgrounds.containsKey(view)) {
                originalContentBackgrounds[view] = view.background
            }
            if (view.background != null) view.background = null
            (view as? ViewGroup)?.let { group ->
                originalContentWillNotDraw.putIfAbsent(group, group.willNotDraw())
                group.setWillNotDraw(true)
            }
            return view
        }

        private fun releaseQQMusicPageNavigationInset(content: ViewGroup) {
            val navigationInset = navigationBarInset()
            if (navigationInset <= 0) return
            val originalBar = originalBar
            val player = miniPlayer
            val background = miniPlayerBackground
            descendants(content).forEach { view ->
                if (!view.isShown || view === nav || view === background ||
                    view.height < navigationInset * 4 || view.width < content.width * 3 / 4 ||
                    isInQQMusicBottomChrome(view, originalBar, player, background)
                ) return@forEach

                if (view.paddingBottom == navigationInset) {
                    originalContentPaddings.putIfAbsent(
                        view,
                        intArrayOf(view.paddingLeft, view.paddingTop, view.paddingRight, view.paddingBottom)
                    )
                    view.setPadding(view.paddingLeft, view.paddingTop, view.paddingRight, 0)
                }

                val params = view.layoutParams as? ViewGroup.MarginLayoutParams ?: return@forEach
                if (params.bottomMargin == navigationInset) {
                    originalContentBottomMargins.putIfAbsent(view, params.bottomMargin)
                    params.bottomMargin = 0
                    view.layoutParams = params
                }
            }
        }

        private fun isInQQMusicBottomChrome(
            view: View,
            originalBar: View?,
            player: View?,
            background: View?
        ): Boolean = listOfNotNull(originalBar, player, background).any { chrome ->
            view === chrome || isDescendantOf(view, chrome) || isDescendantOf(chrome, view)
        }

        private fun isDescendantOf(view: View, ancestor: View): Boolean =
            generateSequence(view.parent as? View) { it.parent as? View }.any { it === ancestor }

        private fun navigationBarInset(): Int {
            val insets = activity.window.decorView.rootWindowInsets ?: return 0
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                insets.getInsets(android.view.WindowInsets.Type.navigationBars()).bottom
            } else {
                @Suppress("DEPRECATION")
                insets.systemWindowInsetBottom
            }
        }

        private fun releaseQQMusicPager(content: ViewGroup) {
            val pager = findResourceView(content, "main_desk_fragment_pager") ?: return
            val params = pager.layoutParams as? android.widget.RelativeLayout.LayoutParams ?: return
            if (!originalRelativeBottomRules.containsKey(pager)) {
                originalRelativeBottomRules[pager] = RelativeBottomRules(
                    above = params.rules[android.widget.RelativeLayout.ABOVE],
                    alignParentBottom = params.rules[android.widget.RelativeLayout.ALIGN_PARENT_BOTTOM]
                )
            }
            originalContentBottomMargins.putIfAbsent(pager, params.bottomMargin)
            var changed = false
            if (params.rules[android.widget.RelativeLayout.ABOVE] != 0) {
                params.removeRule(android.widget.RelativeLayout.ABOVE)
                changed = true
            }
            if (params.rules[android.widget.RelativeLayout.ALIGN_PARENT_BOTTOM] == 0) {
                params.addRule(android.widget.RelativeLayout.ALIGN_PARENT_BOTTOM)
                changed = true
            }
            if (params.bottomMargin != 0) {
                params.bottomMargin = 0
                changed = true
            }
            val parent = pager.parent as? ViewGroup
            if (parent != null && pager.top == 0 && parent.height > pager.height) {
                originalContentLayoutHeights.putIfAbsent(pager, params.height)
                if (params.height != ViewGroup.LayoutParams.MATCH_PARENT) {
                    params.height = ViewGroup.LayoutParams.MATCH_PARENT
                    changed = true
                }
            }
            if (changed) {
                pager.layoutParams = params
                pager.requestLayout()
            }
            releaseQQMusicPagerReservations(pager)
            forceQQMusicChildToParent(pager, pager.parent as? ViewGroup ?: return)
            forceQQMusicVisiblePageChain(pager)
        }

        private fun releaseQQMusicPagerReservations(rootPager: View) {
            val navigationInset = navigationBarInset()
            if (navigationInset <= 0) return
            descendants(rootPager)
                .filter { view ->
                    view === rootPager || view.javaClass.name.contains("ViewPager")
                }
                .forEach { pager ->
                    val parent = pager.parent as? ViewGroup ?: return@forEach
                    if (!pager.isShown || pager.width < parent.width * 3 / 4 ||
                        pager.height < navigationInset * 4 || pager.top !in 0..navigationInset
                    ) return@forEach

                    val bottomGap = parent.height - pager.bottom
                    if (bottomGap !in 1..(navigationInset * 4)) return@forEach

                    var changed = false
                    if (parent.paddingBottom == bottomGap) {
                        originalContentPaddings.putIfAbsent(
                            parent,
                            intArrayOf(
                                parent.paddingLeft,
                                parent.paddingTop,
                                parent.paddingRight,
                                parent.paddingBottom
                            )
                        )
                        parent.setPadding(
                            parent.paddingLeft,
                            parent.paddingTop,
                            parent.paddingRight,
                            0
                        )
                        changed = true
                    }

                    val params = pager.layoutParams as? ViewGroup.MarginLayoutParams
                        ?: return@forEach
                    if (params.bottomMargin == bottomGap) {
                        originalContentBottomMargins.putIfAbsent(pager, params.bottomMargin)
                        params.bottomMargin = 0
                        changed = true
                    }
                    if (pager.height < parent.height &&
                        params.height != ViewGroup.LayoutParams.MATCH_PARENT
                    ) {
                        originalContentLayoutHeights.putIfAbsent(pager, params.height)
                        params.height = ViewGroup.LayoutParams.MATCH_PARENT
                        changed = true
                    }
                    if (changed) {
                        pager.layoutParams = params
                        parent.requestLayout()
                    }
                }
        }

        private fun forceQQMusicVisiblePageChain(rootPager: View) {
            val navigationInset = navigationBarInset()
            if (navigationInset <= 0) return
            var parent = rootPager as? ViewGroup ?: return
            repeat(12) {
                val viewportLeft = parent.scrollX + parent.paddingLeft
                val viewportTop = parent.scrollY + parent.paddingTop
                val viewportRight = parent.scrollX + parent.width - parent.paddingRight
                val viewportBottom = parent.scrollY + parent.height - parent.paddingBottom
                val targetWidth = viewportRight - viewportLeft
                val targetHeight = viewportBottom - viewportTop
                if (targetWidth <= 0 || targetHeight <= 0) return

                val child = (0 until parent.childCount)
                    .map(parent::getChildAt)
                    .filter { view ->
                        view.isShown && view.width >= targetWidth * 3 / 4 &&
                            view.height >= navigationInset * 4 &&
                            kotlin.math.abs(view.left - viewportLeft) <= navigationInset &&
                            kotlin.math.abs(view.top - viewportTop) <= navigationInset
                    }
                    .maxByOrNull { view -> view.width.toLong() * view.height.toLong() }
                    ?: return

                val bottomGap = viewportBottom - child.bottom
                if (bottomGap !in 0..(navigationInset * 4)) return
                if (bottomGap != 0 || child.measuredWidth != targetWidth ||
                    child.measuredHeight != targetHeight
                ) {
                    child.measure(
                        View.MeasureSpec.makeMeasureSpec(targetWidth, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(targetHeight, View.MeasureSpec.EXACTLY)
                    )
                    child.layout(viewportLeft, viewportTop, viewportRight, viewportBottom)
                }
                parent = child as? ViewGroup ?: return
            }
        }

        private fun forceQQMusicChildToParent(child: View, parent: ViewGroup) {
            val left = parent.scrollX + parent.paddingLeft
            val top = parent.scrollY + parent.paddingTop
            val right = parent.scrollX + parent.width - parent.paddingRight
            val bottom = parent.scrollY + parent.height - parent.paddingBottom
            val targetWidth = right - left
            val targetHeight = bottom - top
            if (targetWidth <= 0 || targetHeight <= 0 ||
                (child.left == left && child.top == top && child.right == right &&
                    child.bottom == bottom && child.measuredWidth == targetWidth &&
                    child.measuredHeight == targetHeight)
            ) return

            // QQMusic measures page roots against a stale bottom-bar height before laying parents full-screen.
            child.measure(
                View.MeasureSpec.makeMeasureSpec(targetWidth, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(targetHeight, View.MeasureSpec.EXACTLY)
            )
            child.layout(left, top, right, bottom)
        }

        private fun ensureMiniPlayerBackground(sourceView: View) {
            if (config !== qqMusic || miniPlayerBackground != null) return
            val player = miniPlayer as? ViewGroup ?: return
            val owner = lifecycleOwner ?: return
            val content = activity.findViewById<ViewGroup>(android.R.id.content) ?: return
            val host = findResourceView(
                content,
                "fya"
            ) as? FrameLayout ?: return
            if (!isDescendantOf(player, host)) return
            allowMiniPlayerBackgroundOverflow(host)
            val background = ComposeView(activity).apply {
                owner.attachTo(this)
                isClickable = false
                isFocusable = false
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                setBackgroundColor(android.graphics.Color.TRANSPARENT)
                setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
                setContent {
                    MiniPlayerBackground(
                        sourceView = sourceView,
                        blurRadius = blurRadius,
                        navigationStyle = navigationStyle,
                        advancedMaterial = advancedMaterial,
                        colorMode = colorMode,
                        redrawNativeText = true,
                        onHostPreDraw = ::syncHostState
                    )
                }
            }
            host.addView(
                background,
                0,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.TOP
                )
            )
            miniPlayerBackground = background
            miniPlayerBackgroundHost = host
            layoutMiniPlayerBackground()
        }

        private fun allowMiniPlayerBackgroundOverflow(host: FrameLayout) {
            listOfNotNull(host, host.parent as? ViewGroup).forEach { group ->
                originalClipStates.putIfAbsent(
                    group,
                    ClipState(group.clipChildren, group.clipToPadding)
                )
                group.clipChildren = false
                group.clipToPadding = false
            }
        }

        private fun layoutMiniPlayerBackground() {
            val player = miniPlayer ?: return
            val background = miniPlayerBackground ?: return
            val host = miniPlayerBackgroundHost ?: return
            if (player.height <= 0 || host.height <= 0) return
            val playerLocation = IntArray(2).also(player::getLocationInWindow)
            val hostLocation = IntArray(2).also(host::getLocationInWindow)
            val playerTop = playerLocation[1] - hostLocation[1]
            val extraHeight = (8f * host.resources.displayMetrics.density).toInt()
            val backgroundHeight = maxOf(
                player.height + extraHeight,
                (64f * host.resources.displayMetrics.density).toInt()
            )
            val targetTopMargin = playerTop + (player.height - backgroundHeight) / 2
            val params = background.layoutParams as? FrameLayout.LayoutParams ?: return
            if (params.height != backgroundHeight || params.topMargin != targetTopMargin) {
                params.height = backgroundHeight
                params.topMargin = targetTopMargin
                background.layoutParams = params
            }
        }

        private fun removeMiniPlayerBackground() {
            miniPlayerBackground?.let { background ->
                (background.parent as? ViewGroup)?.removeView(background)
                background.disposeComposition()
            }
            miniPlayerBackground = null
            miniPlayerBackgroundHost = null
        }

        private fun restoreOriginalBar() {
            originalStates.forEach { (view, state) ->
                view.alpha = state.alpha
                view.background = state.background
                if (view is ViewGroup) view.setWillNotDraw(state.willNotDraw)
                view.layoutParams?.takeIf { it.height != state.layoutHeight }?.let { params ->
                    params.height = state.layoutHeight
                    view.layoutParams = params
                }
            }
            originalBar = null
            originalViews.clear()
            originalStates.clear()
        }

        private fun rememberOriginalView(view: View) {
            if (originalViews.add(view)) {
                originalStates[view] = OriginalViewState(
                    alpha = view.alpha,
                    background = view.background,
                    willNotDraw = view is ViewGroup && view.willNotDraw(),
                    layoutHeight = view.layoutParams?.height ?: ViewGroup.LayoutParams.WRAP_CONTENT
                )
            }
        }

        private fun rememberOriginalNavigationLayers(content: ViewGroup, bar: ViewGroup) {
            if (config === twitter || config === reddit || config === xiaomiWallet) return
            if (config === xiaomiHealthWatchFaceMarket) {
                rememberWatchFaceMarketBottomChrome(content, bar)
                return
            }
            if (config.coordinateTabSurface) return
            rememberOriginalView(bar)
        }

        private fun rememberWatchFaceMarketBottomChrome(content: ViewGroup, bar: ViewGroup) {
            rememberOriginalView(bar)
            val density = content.resources.displayMetrics.density
            val contentLocation = IntArray(2).also(content::getLocationInWindow)
            val contentBottom = contentLocation[1] + content.height
            var branch: View = bar
            var parent = bar.parent as? ViewGroup
            repeat(5) {
                val group = parent ?: return
                for (index in 0 until group.childCount) {
                    val sibling = group.getChildAt(index)
                    if (sibling === branch || sibling is ViewGroup || !sibling.isShown ||
                        sibling.width < content.width * 3 / 4 ||
                        sibling.height !in (48 * density).toInt()..(180 * density).toInt()
                    ) continue
                    val location = IntArray(2).also(sibling::getLocationInWindow)
                    val distanceFromBottom = contentBottom - location[1] - sibling.height
                    if (distanceFromBottom in 0..(48 * density).toInt() &&
                        location[1] < IntArray(2).also(bar::getLocationInWindow)[1]
                    ) {
                        rememberOriginalView(sibling)
                    }
                }
                if (group === content) return
                branch = group
                parent = group.parent as? ViewGroup
            }
        }

        private fun rememberResourceView(root: View, entryName: String) {
            findResourceView(root, entryName)?.let(::rememberOriginalView)
        }

        private fun findResourceView(root: View, entryName: String): View? {
            val packageNames = if (config === xiaomiStore) {
                listOf(config.packageName, "com.xiaomi.shop.plugin.homepage")
            } else {
                listOf(config.packageName)
            }
            packageNames.forEach { packageName ->
                val id = root.resources.getIdentifier(entryName, "id", packageName)
                if (id != 0) root.findViewById<View>(id)?.let { return it }
            }
            // Split APK resources may expose the ID under a different package name.
            descendants(root).firstOrNull { view ->
                view.id != View.NO_ID && runCatching {
                    view.resources.getResourceEntryName(view.id) == entryName
                }.getOrDefault(false)
            }?.let { return it }
            return null
        }

        private fun resourceEntryName(view: View): String? =
            if (view.id == View.NO_ID) null else runCatching {
                view.resources.getResourceEntryName(view.id)
            }.getOrNull()

        private fun isBottomBarVisible(bar: View): Boolean {
            if (!bar.isAttachedToWindow || bar.visibility != View.VISIBLE) return false
            var ancestor = bar.parent
            while (ancestor is View) {
                if (ancestor.visibility != View.VISIBLE) return false
                ancestor = ancestor.parent
            }
            return true
        }

        private fun sameNavigationTabs(left: List<DetectedTab>, right: List<DetectedTab>): Boolean =
            left.size == right.size && left.indices.all { index ->
                val a = left[index]
                val b = right[index]
                a.view === b.view && a.clickTarget === b.clickTarget &&
                    a.identity == b.identity && a.displayLabel == b.displayLabel && a.badge == b.badge
            }

        private fun syncCloudMusicMiniPlayer(content: ViewGroup) {
            if (config !== cloudMusic) return
            val player = findResourceView(content, config.miniPlayerResourceName ?: return)
            if (player == null) {
                if (cloudMiniPlayerState.value.visible) {
                    cloudMiniPlayerState.value = MusicMiniPlayerState()
                }
                return
            }
            if (miniPlayer !== player) {
                miniPlayer?.alpha = originalMiniPlayerAlpha
                resetMiniPlayerPosition()
                miniPlayer = player
                originalMiniPlayerTranslationY = player.translationY
                originalMiniPlayerAlpha = player.alpha
                updateMiniPlayerTranslationTarget(player)
            }

            val title = sequenceOf(
                "tv_music", "musicName", "songName", "musicNameTv", "mini_fly_song_name"
            )
                .mapNotNull { findResourceView(player, it) as? TextView }
                .map { it.text?.toString()?.trim().orEmpty() }
                .firstOrNull { it.isNotEmpty() }
                ?: descendants(player)
                    .filterIsInstance<TextView>()
                    .filter { it.isShown }
                    .map { it.text?.toString()?.trim().orEmpty() }
                    .firstOrNull { it.isNotEmpty() }
                    .orEmpty()
            val visible = player.isAttachedToWindow && player.visibility == View.VISIBLE &&
                title.isNotEmpty()
            if (!visible) {
                player.alpha = originalMiniPlayerAlpha
                if (cloudMiniPlayerState.value.visible) {
                    cloudMiniPlayerState.value = MusicMiniPlayerState()
                }
                return
            }
            val previous = cloudMiniPlayerState.value
            val artwork = if (previous.title != title || previous.artwork == null) {
                sequenceOf(
                    "iv_smallAlbumCover", "music_cover", "iv_aidj_cover",
                    "miniCover", "miniDiskContainer", "minibarAvatar"
                )
                    .mapNotNull { findResourceView(player, it) }
                    .mapNotNull(::extractArtworkBitmap)
                    .firstOrNull()
                    ?.asImageBitmap()
                    ?: previous.artwork
            } else {
                previous.artwork
            }
            val playButton = findResourceView(player, "minPlayBtn")
            val description = playButton?.contentDescription?.toString().orEmpty()
            val isPlaying = readBooleanField(playButton, "mIsPlaying")
                ?: (description.contains("pause", ignoreCase = true) ||
                    (description.contains("\u6682\u505c") &&
                        !description.contains("\u64ad\u653e\u6682\u505c")) ||
                    playButton?.isActivated == true || playButton?.isSelected == true)
            val updated = MusicMiniPlayerState(true, title, artwork, isPlaying)
            if (updated != previous) cloudMiniPlayerState.value = updated
            if (player.alpha != 0f) player.alpha = 0f
        }

        private fun readBooleanField(view: View?, fieldName: String): Boolean? {
            view ?: return null
            return generateSequence(view.javaClass as Class<*>?) { it.superclass }
                .mapNotNull { type ->
                    runCatching {
                        type.getDeclaredField(fieldName).apply { isAccessible = true }.getBoolean(view)
                    }.getOrNull()
                }
                .firstOrNull()
        }

        private fun clickCloudMusicPlayerControl(
            content: ViewGroup,
            fallbackToPlayer: Boolean,
            vararg resourceNames: String
        ) {
            val target = resourceNames.firstNotNullOfOrNull { findResourceView(content, it) }
                ?: miniPlayer?.takeIf { fallbackToPlayer }
            val handled = target?.let {
                it.callOnClick() || it.performClick() || dispatchSyntheticTap(it)
            } == true
            if (!handled) {
                val mediaKey = when (resourceNames.firstOrNull()) {
                    "minPrevBtn" -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
                    "minPlayBtn" -> KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
                    "minNextBtn" -> KeyEvent.KEYCODE_MEDIA_NEXT
                    else -> null
                }
                if (mediaKey != null) dispatchMusicMediaKey(mediaKey, "CloudMusic")
                else btm.m.os4.systemuihook.HookModuleLogger.log(module, Log.WARN, TAG, "CloudMusic rejected ${resourceNames.joinToString()}")
            }
            content.postDelayed(::syncHostState, 100L)
        }

        private fun syncQQMusicMiniPlayer(content: ViewGroup) {
            if (config !== qqMusic) return
            val player = findResourceView(content, config.miniPlayerResourceName ?: return)
            if (player == null) {
                if (qqMiniPlayerState.value.visible) {
                    qqMiniPlayerState.value = MusicMiniPlayerState()
                }
                return
            }
            if (miniPlayer !== player) {
                miniPlayer?.alpha = originalMiniPlayerAlpha
                resetMiniPlayerPosition()
                miniPlayer = player
                originalMiniPlayerTranslationY = player.translationY
                originalMiniPlayerAlpha = player.alpha
                updateMiniPlayerTranslationTarget(player)
            }

            val title = (findResourceView(player, "g5y") as? TextView)
                ?.text?.toString()?.trim().orEmpty()
            val visible = player.isAttachedToWindow && player.visibility == View.VISIBLE &&
                title.isNotEmpty()
            if (!visible) {
                player.alpha = originalMiniPlayerAlpha
                if (qqMiniPlayerState.value.visible) {
                    qqMiniPlayerState.value = MusicMiniPlayerState()
                }
                return
            }

            val previous = qqMiniPlayerState.value
            val artwork = if (previous.title != title || previous.artwork == null) {
                sequenceOf("hd4", "g6i", "hd_", "hd9")
                    .mapNotNull { findResourceView(player, it) }
                    .mapNotNull(::extractArtworkBitmap)
                    .firstOrNull()
                    ?.asImageBitmap()
                    ?: previous.artwork
            } else {
                previous.artwork
            }
            val isPlaying = isQQMusicPlaying(player)
            val updated = MusicMiniPlayerState(
                visible = true,
                title = title,
                artwork = artwork,
                isPlaying = isPlaying
            )
            if (updated != previous) qqMiniPlayerState.value = updated
            if (player.alpha != 0f) player.alpha = 0f
        }

        private fun isQQMusicPlaying(player: View): Boolean {
            val playButton = findResourceView(player, "g6_")
            val description = playButton?.contentDescription?.toString().orEmpty()
            if (description.contains("pause", ignoreCase = true) ||
                description.contains("\u6682\u505c")
            ) return true
            if (playButton?.isActivated == true || playButton?.isSelected == true) return true
            return runCatching {
                activity.getSystemService(android.media.AudioManager::class.java)?.isMusicActive == true
            }.getOrDefault(false)
        }

        private fun clickQQMusicPlayerControl(
            content: ViewGroup,
            vararg resourceNames: String
        ) {
            val target = resourceNames.firstNotNullOfOrNull { findResourceView(content, it) }
                ?: return
            val handled = target.callOnClick() || target.performClick() || dispatchSyntheticTap(target)
            if (!handled) {
                btm.m.os4.systemuihook.HookModuleLogger.log(module, Log.WARN, TAG, "QQ Music rejected ${resourceNames.joinToString()}")
            }
            content.postDelayed(::syncHostState, 100L)
        }

        private fun dispatchMusicMediaKey(keyCode: Int, appName: String) {
            val audioManager = activity.getSystemService(android.media.AudioManager::class.java)
                ?: return
            val eventTime = android.os.SystemClock.uptimeMillis()
            runCatching {
                audioManager.dispatchMediaKeyEvent(
                    KeyEvent(eventTime, eventTime, KeyEvent.ACTION_DOWN, keyCode, 0)
                )
                audioManager.dispatchMediaKeyEvent(
                    KeyEvent(eventTime, eventTime, KeyEvent.ACTION_UP, keyCode, 0)
                )
            }.onFailure { error ->
                btm.m.os4.systemuihook.HookModuleLogger.log(module, Log.WARN, TAG, "$appName media key $keyCode failed", error)
            }
            activity.window.decorView.postDelayed(::syncHostState, 150L)
        }

        private fun syncAppleMusicMiniPlayer(content: ViewGroup) {
            if (config !== appleMusic) return
            val player = findResourceView(content, config.miniPlayerResourceName ?: return)
            if (player == null) {
                if (appleMiniPlayerState.value.visible) {
                    appleMiniPlayerState.value = MusicMiniPlayerState()
                }
                return
            }
            if (miniPlayer !== player) {
                miniPlayer?.alpha = originalMiniPlayerAlpha
                miniPlayer = player
                originalMiniPlayerTranslationY = player.translationY
                originalMiniPlayerAlpha = player.alpha
                updateMiniPlayerTranslationTarget(player)
            }

            val title = (findResourceView(player, "mini_player_title") as? TextView)
                ?.text?.toString()?.trim().orEmpty()
            val visible = player.isAttachedToWindow && player.visibility == View.VISIBLE &&
                title.isNotEmpty()
            if (!visible) {
                player.alpha = originalMiniPlayerAlpha
                if (appleMiniPlayerState.value.visible) {
                    appleMiniPlayerState.value = MusicMiniPlayerState()
                }
                return
            }

            val previous = appleMiniPlayerState.value
            val now = android.os.SystemClock.uptimeMillis()
            val titleChanged = previous.title != title
            if (titleChanged) {
                appleArtworkRetryTitle = title
                appleArtworkRetryUntil = now + 2_000L
                lastAppleArtworkCaptureAt = 0L
                sequenceOf(100L, 300L, 700L, 1_300L).forEach { delay ->
                    content.postDelayed(::syncHostState, delay)
                }
            }
            var artwork = previous.artwork
            val retryingArtwork = appleArtworkRetryTitle == title && now <= appleArtworkRetryUntil
            if ((previous.artwork == null || titleChanged || retryingArtwork) &&
                now - lastAppleArtworkCaptureAt >= 80L
            ) {
                lastAppleArtworkCaptureAt = now
                captureAppleMusicArtwork(player)?.let { bitmap ->
                    val signature = artworkSignature(bitmap)
                    if (previous.artwork == null || appleArtworkSignature == null ||
                        signature != appleArtworkSignature
                    ) {
                        artwork = bitmap.asImageBitmap()
                        appleArtworkSignature = signature
                        appleArtworkRetryTitle = ""
                    }
                }
            }
            val playButton = findResourceView(player, "mini_player_play_btn")
            val playDescription = playButton?.contentDescription?.toString().orEmpty()
            val isPlaying = playDescription.contains("pause", ignoreCase = true) ||
                playDescription.contains("\u6682\u505c")
            val updated = MusicMiniPlayerState(
                visible = true,
                title = title,
                artwork = artwork,
                isPlaying = isPlaying
            )
            if (updated != previous) appleMiniPlayerState.value = updated
            if (player.alpha != 0f) player.alpha = 0f
        }

        private fun captureAppleMusicArtwork(player: View): Bitmap? {
            val artworkView = findResourceView(player, "video_surface")
                ?: findResourceView(player, "video_surface_container")
                ?: return null
            if (artworkView.width <= 0 || artworkView.height <= 0) return null
            return extractArtworkBitmap(artworkView)
        }

        private fun artworkSignature(bitmap: Bitmap): Long {
            var signature = 31L * bitmap.width + bitmap.height
            for (yStep in 1..4) {
                val y = (bitmap.height * yStep / 5).coerceIn(0, bitmap.height - 1)
                for (xStep in 1..4) {
                    val x = (bitmap.width * xStep / 5).coerceIn(0, bitmap.width - 1)
                    signature = signature * 31L + bitmap.getPixel(x, y)
                }
            }
            return signature
        }

        private fun extractArtworkBitmap(view: View): Bitmap? {
            if (view is ImageView) {
                drawableToBitmap(
                    view.drawable,
                    view.width.takeIf { it > 1 } ?: 256,
                    view.height.takeIf { it > 1 } ?: 256
                )?.let { return it }
            }
            if (view is ViewGroup) {
                // NowPlayingContentView adds an idle TextureView before its artwork ImageView.
                // Prefer image descendants so a transparent video frame cannot mask the cover.
                for (index in 0 until view.childCount) {
                    val child = view.getChildAt(index)
                    if (child is ImageView) extractArtworkBitmap(child)?.let { return it }
                }
                for (index in 0 until view.childCount) {
                    val child = view.getChildAt(index)
                    if (child !is TextureView) extractArtworkBitmap(child)?.let { return it }
                }
            }
            generateSequence(view.javaClass as Class<*>?) { it.superclass }
                .takeWhile { it != View::class.java }
                .forEach { type ->
                    type.declaredFields.forEach { field ->
                        val value = runCatching {
                            field.isAccessible = true
                            field.get(view)
                        }.getOrNull()
                        when (value) {
                            is Bitmap -> if (!value.isRecycled && value.width > 1 && value.height > 1) {
                                return value.copy(Bitmap.Config.ARGB_8888, false)
                            }
                            is BitmapDrawable -> drawableToBitmap(value)?.let { return it }
                            is Drawable -> if (value.intrinsicWidth > 24 && value.intrinsicHeight > 24) {
                                drawableToBitmap(value)?.let { return it }
                            }
                        }
                    }
                }
            if (view is TextureView && view.isAvailable) {
                view.bitmap?.takeIf { !it.isRecycled }?.let {
                    return it.copy(Bitmap.Config.ARGB_8888, false)
                }
            }
            return null
        }

        private fun drawableToBitmap(
            drawable: Drawable?,
            fallbackWidth: Int = 0,
            fallbackHeight: Int = 0
        ): Bitmap? {
            drawable ?: return null
            if (drawable is BitmapDrawable && !drawable.bitmap.isRecycled) {
                return drawable.bitmap.copy(Bitmap.Config.ARGB_8888, false)
            }
            val width = drawable.intrinsicWidth.takeIf { it > 1 } ?: fallbackWidth
            val height = drawable.intrinsicHeight.takeIf { it > 1 } ?: fallbackHeight
            if (width <= 1 || height <= 1) return null
            return runCatching {
                Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { bitmap ->
                    val oldBounds = android.graphics.Rect(drawable.bounds)
                    drawable.setBounds(0, 0, width, height)
                    drawable.draw(Canvas(bitmap))
                    drawable.bounds = oldBounds
                }
            }.getOrNull()
        }

        private fun clickAppleMusicPlayerControl(content: ViewGroup, resourceName: String) {
            if (resourceName == "mini_player_touch_panel") {
                applePlayerExpansionRequested = true
                // Do not mark the transition complete until the sheet has physically
                // left its collapsed position. Apple Music reports expanded state early.
                applePlayerExpansionObserved = false
                nav?.visibility = View.GONE
                updateAppleMusicBottomChrome(content, showPlayer = true)
            }
            val target = (findResourceView(content, resourceName)
                ?: if (resourceName == "mini_player_touch_panel") miniPlayer else null)
                ?: return
            // Apple Music opens the full player from its touch listener. performClick()
            // reports success first but bypasses that listener, leaving the sheet collapsed.
            val handled = if (resourceName == "mini_player_touch_panel") {
                dispatchSyntheticTap(target)
            } else {
                target.callOnClick() || target.performClick() || dispatchSyntheticTap(target)
            }
            if (!handled) {
                btm.m.os4.systemuihook.HookModuleLogger.log(module, Log.WARN, TAG, "Apple Music rejected $resourceName")
            }
            content.postDelayed(::syncHostState, 100L)
            if (resourceName == "mini_player_touch_panel") {
                content.postDelayed({
                    if (applePlayerExpansionRequested &&
                        !isAppleMusicPlayerPhysicallyExpanded(content)
                    ) {
                        applePlayerExpansionRequested = false
                        applePlayerExpansionObserved = false
                        updateAppleMusicBottomChrome(content, showPlayer = false)
                        syncHostState()
                        btm.m.os4.systemuihook.HookModuleLogger.log(module, Log.WARN, TAG, "Apple Music player expansion timed out")
                    }
                }, 900L)
            }
        }

        private fun isAppleMusicPlayerPhysicallyExpanded(content: ViewGroup): Boolean {
            val sheet = findResourceView(content, "player_sheet_container") ?: return false
            if (!sheet.isAttachedToWindow || sheet.height <= 0) return false
            val collapsedTop = applePlayerCollapsedTop ?: (content.height - sheet.height)
            val movementThreshold = (2f * content.resources.displayMetrics.density).toInt()
            val playerRoot = findResourceView(content, "player_root")
            val playerRootWindowY = playerRoot?.let { root ->
                IntArray(2).also(root::getLocationInWindow)[1]
            }
            return sheet.top < collapsedTop - movementThreshold ||
                (playerRootWindowY != null && playerRootWindowY < content.height / 3)
        }

        private fun isAppleMusicPlayerExpandedOrMoving(content: ViewGroup): Boolean {
            if (config !== appleMusic) return false
            val sheet = findResourceView(content, "player_sheet_container") ?: return false
            if (!sheet.isAttachedToWindow || sheet.height <= 0 || content.height <= 0) return false
            val state = applePlayerSheetState()
            val movementThreshold = (2f * content.resources.displayMetrics.density).toInt()
            val collapsedTop = applePlayerCollapsedTop ?: (content.height - sheet.height).also {
                applePlayerCollapsedTop = it
            }
            if (applePlayerExpansionRequested) {
                val playerRoot = findResourceView(content, "player_root")
                val playerRootWindowY = playerRoot?.let { root ->
                    IntArray(2).also(root::getLocationInWindow)[1]
                }
                val fullPlayerAtTop = playerRootWindowY != null &&
                    playerRootWindowY < content.height / 3
                if (fullPlayerAtTop) {
                    applePlayerExpansionObserved = true
                    return true
                }
                // This is the reliable close signal on Apple Music 6.5.1: the full
                // player root has first reached the top, then returns to the sheet.
                if (applePlayerExpansionObserved && playerRoot != null) {
                    applePlayerExpansionRequested = false
                    applePlayerExpansionObserved = false
                    return false
                }
                // The behavior enters its expanded state before its view moves. Keep the
                // custom layer hidden, but do not treat that transient state as a close.
                if (state == 1 || state == 2 || state == 3 || state == 6) {
                    return true
                }
                // The click handler may post its state transition.  Keep the overlay hidden
                // until that transition is observed or the request timeout releases it.
                return true
            }
            if (sheet.top >= collapsedTop - movementThreshold) {
                applePlayerExpansionRequested = false
                applePlayerExpansionObserved = false
                return false
            }
            if (state != null) return state == 1 || state == 2 || state == 3 || state == 6
            val sheetTop = sheet.top
            return sheetTop < collapsedTop - movementThreshold
        }

        private fun updateAppleMusicPlayerSheet(content: ViewGroup, conceal: Boolean) {
            if (config !== appleMusic) return
            val sheet = findResourceView(content, "player_sheet_container") ?: return
            if (applePlayerSheet !== sheet) {
                // Apple Music replaces this view while promoting the mini player into
                // the full player.  This is not a session teardown: preserving the
                // expansion flags prevents the next guard pass from hiding the new sheet.
                applePlayerSheet = sheet
                applePlayerSheetBehavior = null
                originalApplePlayerSheetState = null
                applePlayerSheetForcedHidden = false
                val params = sheet.layoutParams
                val behaviorFromGetter = runCatching {
                    params.javaClass.methods.firstOrNull {
                        it.name == "getBehavior" && it.parameterCount == 0
                    }?.apply { isAccessible = true }?.invoke(params)
                }.getOrNull()
                val behaviorFromField = runCatching {
                    generateSequence(params.javaClass as Class<*>?) { it.superclass }
                        .flatMap { it.declaredFields.asSequence() }
                        .firstOrNull { field ->
                            field.type.name == "androidx.coordinatorlayout.widget.CoordinatorLayout\$c"
                        }?.let { field ->
                            field.isAccessible = true
                            field.get(params)
                        }
                }.getOrNull()
                val behavior = behaviorFromGetter ?: behaviorFromField ?: return
                applePlayerSheetBehavior = behavior
                originalApplePlayerSheetState = applePlayerSheetState()
                applePlayerCollapsedTop = content.height - sheet.height
            }
            // Keep the native behavior in its normal collapsed state.  Setting it to hidden
            // interrupts Apple Music's own click/animation path and can leave a black sheet.
        }

        private fun applePlayerSheetState(): Int? {
            val behavior = applePlayerSheetBehavior ?: return null
            return runCatching {
                generateSequence(behavior.javaClass as Class<*>?) { it.superclass }
                    .flatMap { it.declaredFields.asSequence() }
                    .first { it.name == "f45337G" }
                    .apply { isAccessible = true }
                    .getInt(behavior)
            }.getOrNull()
        }

        private fun setAppleMusicPlayerState(state: Int) {
            val behavior = applePlayerSheetBehavior ?: return
            runCatching {
                generateSequence(behavior.javaClass as Class<*>?) { it.superclass }
                    .flatMap { it.declaredMethods.asSequence() }
                    .first { it.name == "G" && it.parameterTypes.contentEquals(arrayOf(Int::class.javaPrimitiveType)) }
                    .apply { isAccessible = true }
                    .invoke(behavior, state)
            }
        }

        private fun restoreAppleMusicPlayerSheet() {
            if (applePlayerSheetForcedHidden) {
                originalApplePlayerSheetState?.let(::setAppleMusicPlayerState)
            }
            applePlayerSheet = null
            applePlayerSheetBehavior = null
            originalApplePlayerSheetState = null
            applePlayerSheetForcedHidden = false
            applePlayerExpansionRequested = false
            applePlayerExpansionObserved = false
            applePlayerCollapsedTop = null
            appleArtworkSignature = null
            appleArtworkRetryTitle = ""
            appleArtworkRetryUntil = 0L
            lastAppleArtworkCaptureAt = 0L
        }

        private fun navigationOverlayHeight(): Int {
            val density = activity.resources.displayMetrics.density
            val baseHeightDp = when (NavigationStyle.fromPreference(navigationStyle)) {
                NavigationStyle.LIQUID_GLASS -> 78
                NavigationStyle.HYPER_OS -> 64
                // MIUIX 0.9.2 uses a 52dp minimum plus 26dp bottom spacing.
                NavigationStyle.HYPER_OS_FLOATING -> 78
                NavigationStyle.HARMONY_OS_FLOATING -> 78
            }
            val insets = activity.window.decorView.rootWindowInsets
            val navigationInset = when {
                insets == null -> 0
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.R ->
                    insets.getInsets(android.view.WindowInsets.Type.navigationBars()).bottom
                else -> @Suppress("DEPRECATION") insets.systemWindowInsetBottom
            }
            val miniPlayerVisible = when (config) {
                cloudMusic -> cloudMiniPlayerState.value.visible
                appleMusic -> appleMiniPlayerState.value.visible
                qqMusic -> qqMiniPlayerState.value.visible
                else -> false
            }
            val miniPlayerHeightDp = if (miniPlayerVisible) 72 else 0
            // GitHub's Home and Copilot roots place a floating "new conversation"
            // action in the lower-right content area. Reserve a separate vertical
            // band so the injected navigation surface cannot cover that action.
            val githubActionAvoidanceDp = 0
            return ((baseHeightDp + navigationHeightAdjustmentDp() + miniPlayerHeightDp + githubActionAvoidanceDp) * density).toInt() + navigationInset
        }

        private fun navigationHeightAdjustmentDp(): Float = when (NavigationStyle.fromPreference(navigationStyle)) {
            NavigationStyle.HYPER_OS -> 0f
            NavigationStyle.LIQUID_GLASS -> 64f * (navigationScale.heightFactor - 1f)
            NavigationStyle.HYPER_OS_FLOATING, NavigationStyle.HARMONY_OS_FLOATING ->
                (72f * .82f) * (navigationScale.heightFactor - 1f)
        }

        private fun updateNavigationOverlayHeight() {
            val overlay = nav ?: return
            overlay.translationY = -verticalOffsetDp * activity.resources.displayMetrics.density
            val targetHeight = navigationOverlayHeight()
            val params = overlay.layoutParams ?: return
            if (targetHeight > 0 && params.height != targetHeight) {
                params.height = targetHeight
                overlay.layoutParams = params
            }
            if (config === reddit) applyRedditNavigationTransition()
            pinduoduoSlide?.refresh()
        }

        private fun navigationOccupiedHeight(): Int =
            (navigationOverlayHeight() + verticalOffsetDp * activity.resources.displayMetrics.density).toInt().coerceAtLeast(0)

        private fun adaptMiniPlayer() {
            if (config.miniPlayerResourceName == null) return
            if (config === cloudMusic || config === appleMusic) return
            val player = miniPlayer ?: return
            val translationTarget = miniPlayerTranslationTarget ?: player
            val overlay = nav ?: return
            if (!player.isAttachedToWindow || !overlay.isAttachedToWindow ||
                player.height <= 0 || overlay.height <= 0
            ) return

            val playerLocation = IntArray(2).also(player::getLocationInWindow)
            val overlayLocation = IntArray(2).also(overlay::getLocationInWindow)
            val baseBottom = playerLocation[1] + player.height - appliedMiniPlayerOffset
            val density = activity.resources.displayMetrics.density
            val visualTopAdjustment = when (NavigationStyle.fromPreference(navigationStyle)) {
                NavigationStyle.LIQUID_GLASS,
                NavigationStyle.HYPER_OS_FLOATING,
                NavigationStyle.HARMONY_OS_FLOATING -> -12f * density
                NavigationStyle.HYPER_OS -> -8f * density
            }
            val targetOffset = (overlayLocation[1] + visualTopAdjustment - baseBottom)
                .coerceAtMost(0f)
            val targetTranslation = originalMiniPlayerTargetTranslationY + targetOffset
            if (kotlin.math.abs(translationTarget.translationY - targetTranslation) >= 0.5f) {
                translationTarget.translationY = targetTranslation
            }
            appliedMiniPlayerOffset = targetOffset
        }

        private fun updateMiniPlayerTranslationTarget(player: View) {
            val target = if (config === qqMusic) {
                generateSequence(player.parent as? View) { it.parent as? View }
                    .firstOrNull { view ->
                        view.id != View.NO_ID && runCatching {
                            view.resources.getResourceEntryName(view.id) == "fya"
                        }.getOrDefault(false)
                    }
            } else {
                null
            } ?: player
            miniPlayerTranslationTarget = target
            originalMiniPlayerTargetTranslationY = target.translationY
        }

        private fun restoreMiniPlayer() {
            resetMiniPlayerPosition()
            miniPlayer?.alpha = originalMiniPlayerAlpha
            miniPlayer = null
            miniPlayerTranslationTarget = null
            cloudMiniPlayerState.value = MusicMiniPlayerState()
            appleMiniPlayerState.value = MusicMiniPlayerState()
            qqMiniPlayerState.value = MusicMiniPlayerState()
        }

        private fun resetMiniPlayerPosition() {
            miniPlayer?.translationY = originalMiniPlayerTranslationY
            miniPlayerTranslationTarget?.translationY = originalMiniPlayerTargetTranslationY
            appliedMiniPlayerOffset = 0f
        }

        private fun detectBottomBar(content: ViewGroup): DetectedBar? {
            if (config === reddit) {
                val native = redditNavigation?.detect(content) ?: return null
                redditVisibilityFraction = native.fraction
                val action = native.items.singleOrNull { it.action }?.takeIf { redditCreate?.separate == true }
                redditActionPosition = native.items.indexOf(action)
                val items = native.items.filter { it !== action }
                val selectedIdentity = native.items.getOrNull(native.selected)?.identity
                val selected = items.indexOfFirst { it.identity == selectedIdentity }
                if (selected < 0) return null
                selectedIndex.intValue = selected
                fun tab(item: RedditNavigation.Item) =
                    DetectedTab(if (item.action) TabKey.PUBLISH else if (item.identity.startsWith("Profile:")) TabKey.PROFILE else TabKey.NATIVE,
                        item.label, native.container, native.container,
                        identity = item.identity, nativeIcon = item.icon, preserveIconColor = item.preserveColor)
                return DetectedBar(native.container, items.map(::tab), action?.let(::tab))
            }
            if (config === douShengSheng) {
                val native = douShengShengNavigation?.detect(content) ?: return null
                selectedIndex.intValue = native.selectedIndex
                douShengShengIcons?.retain(native.items)
                return DetectedBar(native.container, native.items.map { item ->
                    DetectedTab(TabKey.NATIVE, tr(item.label, item.label), item.view, item.view,
                        identity = item.identity, nativeIcon = douShengShengIcons?.icon(item))
                })
            }
            if (isMeituan) {
                val native = meituanNavigation?.detect(content) ?: return null
                selectedIndex.intValue = native.selectedIndex
                return DetectedBar(native.container, native.items.map { item ->
                    DetectedTab(TabKey.NATIVE, tr(item.label, item.label), item.view, item.clickTarget,
                        identity = item.identity, nativeIcon = item.icon, preserveIconColor = item.preserveColor)
                })
            }
            if (isJd) {
                val native = jdNavigation?.detect(content) ?: return null
                selectedIndex.intValue = native.selectedIndex
                jdMainContent = native.mainContent
                jdBlurTarget = native.blurTarget
                jdIsAiMode = native.isAiMode
                jdBackdropSource = native.blurTarget ?: native.mainContent
                jdHiddenLayers = native.hiddenLayers
                return DetectedBar(native.container, native.items.map { item ->
                    DetectedTab(
                        TabKey.NATIVE,
                        tr(item.label, item.label),
                        item.view,
                        item.clickTarget,
                        identity = item.identity,
                        nativeIcon = item.icon,
                        preserveIconColor = item.preserveColor,
                        badge = item.badge,
                    )
                })
            }
            if (isAlipay) {
                val native = alipayNavigation?.detect(content) ?: return null
                selectedIndex.intValue = native.selectedIndex
                alipayTabContent = native.tabContent
                alipayBackdropSource = native.tabContent
                alipayHiddenLayers = native.hiddenLayers
                return DetectedBar(native.container, native.items.map { item ->
                    DetectedTab(
                        TabKey.NATIVE,
                        tr(item.label, item.label),
                        item.view,
                        item.clickTarget,
                        identity = item.identity,
                        nativeIcon = item.icon,
                        preserveIconColor = item.preserveColor,
                        badge = item.badge,
                    )
                })
            }
            if (config === github) {
                val native = githubNavigation?.detect(content) ?: return null
                selectedIndex.intValue = native.selectedIndex
                return DetectedBar(native.container, native.items.map { item ->
                    DetectedTab(
                        key = TabKey.NATIVE,
                        displayLabel = item.label,
                        view = native.container,
                        clickTarget = native.container,
                        identity = item.identity,
                        nativeIcon = item.icon,
                    )
                })
            }
            if (config === twitter) {
                val native = xNavigation?.detect(content) ?: return null
                selectedIndex.intValue = native.selectedIndex
                return DetectedBar(native.host, native.items.map { item ->
                    DetectedTab(TabKey.NATIVE, item.label, native.host, native.host,
                        identity = item.identity, nativeIcon = item.icon, badge = item.badge)
                })
            }
            if (config === cmbBank) {
                val native = CmbBankNavigation.detect(content) ?: return null
                val tabs = native.items.mapIndexed { index, item ->
                    val icon = cmbBankIcons?.icon(item) ?: return null
                    DetectedTab(TabKey.NATIVE, tr(item.label, item.label), item.view,
                        item.clickTarget, identity = "cmb:$index:${item.label}", nativeIcon = icon)
                }
                cmbBankPage = native.page
                cmbBankBackground = native.background
                selectedIndex.intValue = native.selectedIndex
                return DetectedBar(native.view, tabs)
            }
            if (config === tencentMeeting) {
                val native = meetingNavigation?.detect(content) ?: return null
                selectedIndex.intValue = native.selectedIndex
                val trailingAction = native.trailingAction?.let { item ->
                    DetectedTab(
                        TabKey.PUBLISH,
                        tr(item.label, item.label),
                        item.view,
                        item.view,
                        identity = "meeting:search",
                        nativeIcon = item.icon
                    )
                }
                navigationAction = trailingAction
                return DetectedBar(native.view, native.items.mapIndexed { index, item ->
                    DetectedTab(
                        TabKey.NATIVE,
                        tr(item.label, item.label), item.view, item.view,
                        identity = "meeting:$index:${item.label}",
                        nativeIcon = item.icon
                    )
                }, trailingAction)
            }
            if (config === wechat) {
                val native = weChatNavigation?.detect(content) ?: return null
                selectedIndex.intValue = native.selectedIndex
                return DetectedBar(native.view, native.items.map { item ->
                    val key = when (item.tab) {
                        WeChatNavigation.Tab.CHATS -> TabKey.HOME
                        WeChatNavigation.Tab.CONTACTS -> TabKey.CONTACTS
                        WeChatNavigation.Tab.DISCOVER -> TabKey.DISCOVER
                        WeChatNavigation.Tab.ME -> TabKey.PROFILE
                    }
                    DetectedTab(key, tr(item.label, item.label), item.view, item.clickTarget,
                        identity = "wechat:${item.tab.name}", nativeIcon = item.icon,
                        badge = item.badge)
                })
            }
            if (config === qq) {
                val native = QQNavigation.detect(activity, content) ?: return null
                selectedIndex.intValue = native.selectedIndex
                return DetectedBar(native.view, native.items.mapIndexed { index, item ->
                    DetectedTab(
                        TabKey.NATIVE,
                        tr(item.label, item.label),
                        item.view,
                        item.clickTarget,
                        identity = "qq:$index:${item.label}:${item.view.javaClass.name}",
                        nativeIcon = item.icon,
                        badge = item.badge,
                    )
                })
            }
            // MainFrameActivity uses a copied AppConfig so it can be hooked alongside
            // HomeActivity. Match Pinduoduo by package rather than object identity.
            if (config.packageName == PinduoduoNavigation.PACKAGE) {
                val native = pinduoduoNavigation?.detect(content) ?: return null
                selectedIndex.intValue = native.selectedIndex
                return DetectedBar(native.container, native.items.mapIndexed { index, item ->
                    val key = TabKey.NATIVE
                    DetectedTab(
                        key,
                        tr(item.label, item.label),
                        item.view,
                        item.clickTarget,
                        identity = "pdd:$index:${item.label}:${item.view.javaClass.name}",
                        nativeIcon = item.icon
                    )
                })
            }
            if (config === pinterest) {
                val native = pinterestNavigation?.detect(content) ?: return null
                selectedIndex.intValue = native.selectedIndex
                return DetectedBar(native.container, native.items.map { item ->
                    DetectedTab(
                        key = if (item.avatar) TabKey.PROFILE else TabKey.NATIVE,
                        displayLabel = item.label,
                        view = item.view,
                        clickTarget = item.view,
                        identity = "pinterest:${item.kind}",
                        nativeIcon = item.icon,
                    )
                })
            }
            if (config.packageName == InstagramNavigation.PACKAGE) {
                val native = instagramNavigation?.detect(content) ?: return null
                selectedIndex.intValue = native.selectedIndex
                return DetectedBar(native.container, native.items.mapIndexed { index, item ->
                    DetectedTab(
                        key = if (item.profile) TabKey.PROFILE else TabKey.NATIVE,
                        displayLabel = item.label,
                        view = item.view,
                        clickTarget = item.clickTarget,
                        identity = "instagram:$index:${item.profile}:${item.label}",
                        nativeIcon = item.icon,
                        badge = item.badge,
                    )
                })
            }
            if (config === xiaohongshu) {
                val cached = XiaohongshuBottomBarDetector.detect(content, originalBar, searchHierarchy = false)
                val bar = cached ?: run {
                    val now = android.os.SystemClock.uptimeMillis()
                    if (lastXiaohongshuHierarchySearchAt != 0L && now - lastXiaohongshuHierarchySearchAt < 500L) return null
                    lastXiaohongshuHierarchySearchAt = now
                    XiaohongshuBottomBarDetector.detect(content, null) ?: return null
                }
                val icons = xiaohongshuIcons ?: return null
                icons.retain(bar.tabs.map { it.view })
                val allTabs = bar.tabs.map { tab ->
                    val key = if (tab.feature.kind == XiaohongshuTabFeatures.Kind.OTHER) TabKey.NATIVE
                        else TabKey.valueOf(tab.feature.kind.name)
                    val icon = icons.icon(tab.view, tab.feature.kind, isSelectedRecursively(tab.view)) ?: return null
                    DetectedTab(key, xiaohongshuDisplayLabel(tab.feature), tab.view, tab.clickTarget,
                        identity = tab.feature.identity, nativeIcon = icon)
                }
                val publish = if (xiaohongshuPublish?.separate == true) allTabs.first { it.key == TabKey.PUBLISH }
                    .copy(nativeIcon = icons.publishActionIcon() ?: return null) else null
                val tabs = if (publish != null) allTabs.filter { it.key != TabKey.PUBLISH } else allTabs
                // TabBarView.set*Selected owns the cell's selected flag. An
                // activated/selected animation, image or badge below it is not
                // evidence that this business page is still the active tab.
                selectedIndex.intValue = tabs.indexOfFirst { it.key != TabKey.PUBLISH && it.view.isSelected }
                    .takeIf { it >= 0 } ?: navigationTabs.getOrNull(selectedIndex.intValue)?.identity?.let { identity ->
                        tabs.indexOfFirst { it.identity == identity }.takeIf { it >= 0 }
                    } ?: tabs.indexOfFirst { it.key == TabKey.HOME }
                return DetectedBar(bar.container, tabs, publish)
            }
            if (config === weibo) {
                val cached = WeiboBottomBarDetector.detect(content, originalBar, searchHierarchy = false)
                val bar = cached ?: run {
                    // Revalidate the small native row every frame; only walk the whole
                    // activity on cache misses, at most twice per second during rebuilds.
                    val now = android.os.SystemClock.uptimeMillis()
                    if (lastWeiboHierarchySearchAt != 0L && now - lastWeiboHierarchySearchAt < 500L) return null
                    lastWeiboHierarchySearchAt = now
                    WeiboBottomBarDetector.detect(content, null) ?: return null
                }
                return DetectedBar(bar.container, bar.tabs.map { tab ->
                    val key = when (tab.feature.kind) {
                        WeiboTabFeatures.Kind.OTHER -> TabKey.NATIVE
                        else -> TabKey.valueOf(tab.feature.kind.name)
                    }
                    DetectedTab(
                        key,
                        if (key == TabKey.NATIVE) {
                            val label = tab.feature.hostLabel ?: return null
                            tr(label, label)
                        } else {
                            weiboDisplayLabel(key)
                        },
                        tab.view,
                        tab.clickTarget,
                        tab.feature.identity
                    )
                })
            }
            if (config === xiaomiWallet) return detectWalletBottomBar(content)
            resolveStableBar(content)?.let { candidate ->
                if (config.coordinateTabSurface) {
                    val order = config.fallbackTabOrder ?: return@let
                    return DetectedBar(
                        candidate,
                        order.map { key -> DetectedTab(key, displayLabel(key), candidate, candidate) }
                    )
                }
                parseTabs(candidate)?.let { return DetectedBar(candidate, it) }
            }

            val density = content.resources.displayMetrics.density
            val contentLocation = IntArray(2).also(content::getLocationInWindow)
            return descendants(content)
                .filterIsInstance<ViewGroup>()
                .mapNotNull { candidate ->
                    if (!candidate.isShown || candidate.width < content.width * 3 / 4 ||
                        candidate.height !in (36 * density).toInt()..(120 * density).toInt()
                    ) return@mapNotNull null
                    val location = IntArray(2).also(candidate::getLocationInWindow)
                    val distanceFromBottom = contentLocation[1] + content.height - location[1] - candidate.height
                    if (distanceFromBottom !in 0..(80 * density).toInt()) return@mapNotNull null
                    parseTabs(candidate)?.let { DetectedBar(candidate, it) }
                }
                .firstOrNull()
        }

        private fun detectWalletBottomBar(content: ViewGroup): DetectedBar? {
            val container = findResourceView(content, "flutter_container") as? ViewGroup ?: return null
            if (!isWalletMainSurfaceReady(container)) return null
            val order = config.fallbackTabOrder ?: return null
            val tabs = order.map { key ->
                DetectedTab(key, displayLabel(key), container, container)
            }
            return DetectedBar(container, tabs)
        }

        private fun isWalletMainSurfaceReady(container: View): Boolean {
            if (!container.isShown || container.width <= 0 || container.height <= 0) return false
            val splash = activity.findViewById<ViewGroup>(
                activity.resources.getIdentifier("splash_container", "id", config.packageName)
            )
            if (splash?.isShown == true) return false
            return descendants(container).any {
                it.javaClass.name == "io.flutter.embedding.android.FlutterView"
            }
        }

        private fun refreshDetectedBar(content: ViewGroup): DetectedBar? {
            val detected = detectBottomBar(content) ?: run {
                // A partial rebuild or an ambiguous match must leave native navigation
                // usable. Retry discovery on the next frame without keeping stale tabs.
                if (config === weibo) {
                    nav?.visibility = View.GONE
                    restoreOriginalBar()
                    detectedTabs = emptyList()
                }
                return null
            }
            if (detected.container !== originalBar) {
                originalBar = detected.container
                rememberOriginalNavigationLayers(content, detected.container)
                config.navigationLayerResourceNames.forEach { rememberResourceView(content, it) }
            }
            detectedTabs = detected.tabs
            if (config === weibo) {
                val selectedIdentity = navigationTabs.getOrNull(selectedIndex.intValue)?.identity
                if (navigationTabs != detected.tabs) navigationTabs = detected.tabs
                selectedIndex.intValue = detected.tabs.indexOfFirst { isSelectedRecursively(it.view) }
                    .takeIf { it >= 0 }
                    ?: detected.tabs.indexOfFirst { it.identity == selectedIdentity }
                        .takeIf { it >= 0 }
                    ?: 0
            }
            return detected
        }

        private fun resolveStableBar(content: ViewGroup): ViewGroup? {
            config.barResourceName?.let { name ->
                val id = content.resources.getIdentifier(name, "id", config.packageName)
                if (id != 0) return content.findViewById(id)
            }
            config.anchorResourceName?.let { name ->
                val id = content.resources.getIdentifier(name, "id", config.packageName)
                val anchor = if (id == 0) null else content.findViewById<View>(id)
                return anchor?.parent as? ViewGroup
            }
            return null
        }

        private fun parseTabs(candidate: ViewGroup): List<DetectedTab>? {
            parseDirectTabs(candidate)?.let { return it }
            return descendants(candidate)
                .filterIsInstance<ViewGroup>()
                .filter { it !== candidate }
                .mapNotNull(::parseDirectTabs)
                .firstOrNull()
        }

        private fun parseDirectTabs(candidate: ViewGroup): List<DetectedTab>? {
            val tabs = (0 until candidate.childCount).mapNotNull { index ->
                val child = candidate.getChildAt(index)
                val key = canonicalTab(semanticText(child)) ?: return@mapNotNull null
                val clickTarget = findClickable(child) ?: return@mapNotNull null
                DetectedTab(
                    key,
                    displayLabel(key, semanticText(child)),
                    child,
                    clickTarget,
                    nativeIcon = miHealthIcons?.icon(key.name, isSelectedRecursively(child))
                )
            }.distinctBy { it.key }
            if (tabs.mapTo(mutableSetOf()) { it.key } == config.requiredTabs) {
                return tabs.sortedBy { IntArray(2).also(it.view::getLocationInWindow)[0] }
            }

            val fallbackOrder = config.fallbackTabOrder ?: return null
            if (candidate.childCount != fallbackOrder.size) return null
            return fallbackOrder.mapIndexed { index, key ->
                val child = candidate.getChildAt(index)
                val clickTarget = findClickable(child) ?: return null
                DetectedTab(
                    key,
                    displayLabel(key, semanticText(child)),
                    child,
                    clickTarget,
                    nativeIcon = miHealthIcons?.icon(key.name, isSelectedRecursively(child))
                )
            }
        }

        private fun xiaohongshuDisplayLabel(tab: XiaohongshuTabFeatures.Tab): String = when (tab.kind) {
            XiaohongshuTabFeatures.Kind.HOME -> tr("首页", "首页")
            XiaohongshuTabFeatures.Kind.MARKET -> tr("市集", "市集")
            XiaohongshuTabFeatures.Kind.PUBLISH -> tr("发布", "发布")
            XiaohongshuTabFeatures.Kind.MESSAGES -> tr("消息", "消息")
            XiaohongshuTabFeatures.Kind.PROFILE -> tr("我的", "我的")
            XiaohongshuTabFeatures.Kind.VIDEO -> tr("视频", "视频")
            XiaohongshuTabFeatures.Kind.OTHER -> tab.caption.orEmpty().let { tr(it, it) }
        }

        private fun weiboDisplayLabel(key: TabKey): String = when (key) {
            TabKey.HOME -> tr("首页", "首页")
            TabKey.VIDEO -> tr("视频", "视频")
            TabKey.SUPERGROUP -> tr("超话", "超话")
            TabKey.FIND -> tr("找人", "找人")
            TabKey.FEATURED -> tr("精选", "精选")
            TabKey.SHORT_DRAMA -> tr("短剧", "短剧")
            TabKey.DISCOVER -> tr("发现", "发现")
            TabKey.MESSAGES -> tr("消息", "消息")
            TabKey.PROFILE -> tr("我的", "我的")
            else -> displayLabel(key)
        }

        private fun semanticText(view: View): String {
            val values = mutableListOf<String>()
            view.contentDescription?.toString()?.trim()?.takeIf(String::isNotEmpty)?.let(values::add)
            if (view.id != View.NO_ID) {
                runCatching { view.resources.getResourceEntryName(view.id) }.getOrNull()?.let(values::add)
            }
            if (view is TextView) {
                view.text?.toString()?.trim()?.takeIf {
                    it.isNotEmpty() && !it.matches(Regex("(?:[1-9]\\d?|99\\+)"))
                }?.let(values::add)
            }
            if (view is ViewGroup) {
                for (index in 0 until view.childCount) values += semanticText(view.getChildAt(index))
            }
            return values.joinToString(" ")
        }

        private fun canonicalTab(value: String): TabKey? = when {
            value.contains("我的表盘") || value.contains("my watch face", ignoreCase = true) -> TabKey.FACE_MINE
            config === xiaomiHealthWatchFaceMarket &&
                (value.contains("首页") || value.contains("home", ignoreCase = true)) -> TabKey.FACE_HOME
            config === xiaomiHealthWatchFaceMarket &&
                (value.contains("分类") || value.contains("category", ignoreCase = true)) -> TabKey.FACE_CATEGORY
            value.contains("\u5065\u5eb7") || value.contains("health", ignoreCase = true) -> TabKey.HEALTH
            value.contains("\u8fd0\u52a8") || value.contains("sport", ignoreCase = true) ||
                value.contains("workout", ignoreCase = true) -> TabKey.WORKOUT
            value.contains("\u8bbe\u5907") || value.contains("device", ignoreCase = true) -> TabKey.DEVICE
            value.contains("\u9996\u9875") || value.contains("home", ignoreCase = true) -> TabKey.HOME
            value.contains("\u83dc\u5355") || value.contains("coffee", ignoreCase = true) -> TabKey.COFFEE_MENU
            value.contains("\u5373\u4eab") || value.contains("enjoy", ignoreCase = true) -> TabKey.ENJOY
            value.contains("\u4f1a\u5458\u5361") || value.contains("membership", ignoreCase = true) ||
                value.contains("card", ignoreCase = true) -> TabKey.MEMBERSHIP
            value.contains("\u5206\u7c7b") || value.contains("category", ignoreCase = true) -> TabKey.CATEGORY
            value.contains("\u5e02\u96c6") || value.contains("store", ignoreCase = true) -> TabKey.MARKET
            value.contains("\u53d1\u5e03") || value.contains("publish", ignoreCase = true) -> TabKey.PUBLISH
            value.contains("\u6d88\u606f") || value.contains("message", ignoreCase = true) -> TabKey.MESSAGES
            value.contains("\u8054\u7cfb\u4eba") || value.contains("contact", ignoreCase = true) -> TabKey.CONTACTS
            value.contains("\u5173\u6ce8") || value.contains("follow", ignoreCase = true) -> TabKey.FOLLOWING
            value.contains("\u7acb\u5373\u8046\u542c") || value.contains("listen_now", ignoreCase = true) ||
                value.contains("listen now", ignoreCase = true) -> TabKey.LISTEN_NOW
            value.contains("\u6d4f\u89c8") || value.contains("browse", ignoreCase = true) -> TabKey.BROWSE
            value.contains("\u5e7f\u64ad") || value.contains("radio", ignoreCase = true) -> TabKey.RADIO
            value.contains("\u8d44\u6599\u5e93") || value.contains("library", ignoreCase = true) -> TabKey.LIBRARY
            value.contains("\u793e\u533a") || value.contains("communities", ignoreCase = true) -> TabKey.COMMUNITIES
            value.contains("\u804a\u5929") || value.contains("chat", ignoreCase = true) -> TabKey.CHAT
            value.contains("\u6536\u4ef6\u7bb1") || value.contains("inbox", ignoreCase = true) -> TabKey.INBOX
            value.contains("\u89c6\u9891") || value.contains("video", ignoreCase = true) -> TabKey.VIDEO
            config === appleMusic && (value.contains("\u641c\u7d22") ||
                value.contains("search", ignoreCase = true)) -> TabKey.MUSIC_SEARCH
            value.contains("\u96f7\u8fbe") || value.contains("\u641c\u7d22") ||
                value.contains("radar", ignoreCase = true) ||
                value.contains("search", ignoreCase = true) -> TabKey.MUSIC_DISCOVER
            value.contains("\u661f\u5149") || value.contains("starlight", ignoreCase = true) -> TabKey.STARLIGHT
            value.contains("\u53d1\u73b0") || value.contains("discover", ignoreCase = true) -> TabKey.DISCOVER
            value.contains("\u52a8\u6001") || value.contains("dynamic", ignoreCase = true) -> TabKey.DYNAMIC
            value.contains("\u670d\u52a1") || value.contains("service", ignoreCase = true) -> TabKey.SERVICE
            value.contains("\u8d2d\u7269\u8f66") || value.contains("cart", ignoreCase = true) -> TabKey.CART
            value.contains("\u7701\u94b1") || value.contains("savings", ignoreCase = true) -> TabKey.SAVINGS
            value.contains("\u77ed\u5267") || value.contains("short drama", ignoreCase = true) -> TabKey.SHORT_DRAMA
            value.contains("\u501f\u94b1") || value.contains("loan", ignoreCase = true) -> TabKey.LOAN
            value.contains("\u6211\u7684") || containsToken(value, "\u6211") ||
                value.contains("profile", ignoreCase = true) || value.contains("mine", ignoreCase = true) -> TabKey.PROFILE
            else -> null
        }

        private fun containsToken(value: String, candidate: String): Boolean =
            value.splitToSequence(' ', '\uFF0C', ',').any { it == candidate }

        private fun displayLabel(key: TabKey, semanticValue: String = ""): String = when (key) {
            TabKey.FACE_HOME -> tr("首页", "首页")
            TabKey.FACE_CATEGORY -> tr("分类", "分类")
            TabKey.FACE_MINE -> tr("我的表盘", "我的表盘")
            TabKey.HEALTH -> "\u5065\u5eb7"
            TabKey.WORKOUT -> "\u8fd0\u52a8"
            TabKey.DEVICE -> "\u8bbe\u5907"
            TabKey.HOME -> "\u9996\u9875"
            TabKey.COFFEE_MENU -> "\u83dc\u5355"
            TabKey.ENJOY -> "\u5373\u4eab"
            TabKey.MEMBERSHIP -> "\u4f1a\u5458\u5361"
            TabKey.CATEGORY -> "\u5206\u7c7b"
            TabKey.MARKET -> "\u5e02\u96c6"
            TabKey.PUBLISH -> "+"
            TabKey.MESSAGES -> "\u6d88\u606f"
            TabKey.CONTACTS -> "\u8054\u7cfb\u4eba"
            TabKey.FOLLOWING -> "\u5173\u6ce8"
            TabKey.LISTEN_NOW -> "\u7acb\u5373\u8046\u542c"
            TabKey.BROWSE -> "\u6d4f\u89c8"
            TabKey.RADIO -> "\u5e7f\u64ad"
            TabKey.LIBRARY -> "\u8d44\u6599\u5e93"
            TabKey.MUSIC_SEARCH -> "\u641c\u7d22"
            TabKey.COMMUNITIES -> "\u793e\u533a"
            TabKey.CHAT -> "\u804a\u5929"
            TabKey.INBOX -> "\u6536\u4ef6\u7bb1"
            TabKey.VIDEO -> "\u89c6\u9891"
            TabKey.MUSIC_DISCOVER -> if (semanticValue.contains("\u96f7\u8fbe")) {
                "\u96f7\u8fbe"
            } else {
                "\u641c\u7d22"
            }
            TabKey.STARLIGHT -> "\u661f\u5149"
            TabKey.DISCOVER -> "\u53d1\u73b0"
            TabKey.DYNAMIC -> "\u52a8\u6001"
            TabKey.SERVICE -> "\u670d\u52a1"
            TabKey.CART -> "\u8d2d\u7269\u8f66"
            TabKey.SAVINGS -> "\u7701\u94b1"
            TabKey.SHORT_DRAMA -> "\u77ed\u5267"
            TabKey.SUPERGROUP -> tr("超话", "超话")
            TabKey.FIND -> tr("找人", "找人")
            TabKey.FEATURED -> tr("精选", "精选")
            TabKey.LOAN -> "\u501f\u94b1"
            TabKey.PROFILE -> "\u6211\u7684"
            TabKey.NATIVE -> tr("更多", "更多")
        }

        private val miuixHomeIcon by lazy { MiuixIcons.Symbol.HomeScreen.toImageVector() }
        private val miuixPlayIcon by lazy { MiuixIcons.Symbol.Play.toImageVector() }
        private val miuixSearchIcon by lazy { MiuixIcons.Symbol.Search.toImageVector() }
        private val miuixMessagesIcon by lazy { MiuixIcons.Symbol.Messages.toImageVector() }
        private val miuixContactsIcon by lazy { MiuixIcons.Symbol.Contacts.toImageVector() }

        private fun extractedTabIcon(key: TabKey) = when (config) {
            qqMusic -> ExtractedNavIcons.forTab("qqmusic", key.name)
            weibo -> when (key) {
                TabKey.HOME -> miuixHomeIcon
                TabKey.VIDEO, TabKey.SHORT_DRAMA -> miuixPlayIcon
                TabKey.DISCOVER, TabKey.FIND, TabKey.FEATURED, TabKey.SUPERGROUP -> miuixSearchIcon
                TabKey.MESSAGES -> miuixMessagesIcon
                TabKey.PROFILE -> miuixContactsIcon
                else -> null
            }
            else -> null
        }

        private fun findClickable(view: View): View? {
            if (view.isClickable) return view
            if (view is ViewGroup) {
                for (index in 0 until view.childCount) {
                    findClickable(view.getChildAt(index))?.let { return it }
                }
            }
            return null
        }

        private fun isSelectedRecursively(view: View): Boolean {
            if (view.isSelected || view.isActivated || (view is Checkable && view.isChecked)) return true
            if (view is ViewGroup) {
                for (index in 0 until view.childCount) {
                    if (isSelectedRecursively(view.getChildAt(index))) return true
                }
            }
            return false
        }

        private fun descendants(root: View): Sequence<View> = sequence {
            yield(root)
            if (root is ViewGroup) {
                for (index in 0 until root.childCount) yieldAll(descendants(root.getChildAt(index)))
            }
        }

        private fun configureSystemNavigationBar() {
            weChatWindow?.let { it.apply(); return }
            if (originalNavigationBarColor != null) return
            val window = activity.window
            originalNavigationBarColor = window.navigationBarColor
            originalSystemUiVisibility = window.decorView.systemUiVisibility
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                originalNavigationBarContrastEnforced = window.isNavigationBarContrastEnforced
            }
            originallyDrawsSystemBarBackgrounds =
                window.attributes.flags and WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS != 0
            ImmersiveNavigationHooks.activate(activity)
            window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
            WindowCompat.setDecorFitsSystemWindows(window, false)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                window.isNavigationBarContrastEnforced = false
            }

            val originalFlags = originalSystemUiVisibility ?: 0
            val edgeToEdgeFlags = View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
            val isLightTheme = activity.resources.configuration.uiMode and
                Configuration.UI_MODE_NIGHT_MASK != Configuration.UI_MODE_NIGHT_YES
            window.navigationBarColor = android.graphics.Color.TRANSPARENT
            window.decorView.systemUiVisibility = if (isLightTheme) {
                originalFlags or edgeToEdgeFlags or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
            } else {
                (originalFlags or edgeToEdgeFlags) and View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR.inv()
            }
        }

        private fun restoreSystemNavigationBar() {
            weChatWindow?.let { it.release(); return }
            val originalColor = originalNavigationBarColor ?: return
            val window = activity.window
            window.navigationBarColor = originalColor
            originalNavigationBarContrastEnforced?.let {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) window.isNavigationBarContrastEnforced = it
            }
            originalSystemUiVisibility?.let { window.decorView.systemUiVisibility = it }
            val originallyEdgeToEdge = originalSystemUiVisibility?.let { flags ->
                flags and View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION != 0 ||
                    flags and View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN != 0
            } == true
            WindowCompat.setDecorFitsSystemWindows(window, !originallyEdgeToEdge)
            if (!originallyDrawsSystemBarBackgrounds) {
                window.clearFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
            }
            originalNavigationBarColor = null
            originalNavigationBarContrastEnforced = null
            originalSystemUiVisibility = null
            originallyDrawsSystemBarBackgrounds = false
        }
    }

    private enum class TabKey {
        FACE_HOME, FACE_CATEGORY, FACE_MINE, HEALTH, WORKOUT, DEVICE, HOME, COFFEE_MENU, ENJOY, MEMBERSHIP, CATEGORY, MARKET, PUBLISH, MESSAGES, CONTACTS, FOLLOWING, VIDEO, MUSIC_DISCOVER, STARLIGHT,
        DISCOVER, DYNAMIC, SERVICE, CART, SAVINGS, SHORT_DRAMA, SUPERGROUP, FIND, FEATURED, LOAN, PROFILE, LISTEN_NOW, BROWSE, RADIO,
        LIBRARY, MUSIC_SEARCH, COMMUNITIES, CHAT, INBOX, NATIVE
    }

    private data class AppConfig(
        val displayName: String,
        val packageName: String,
        val activityName: String,
        val componentPrefix: String? = null,
        val intentDataContains: String? = null,
        val barResourceName: String?,
        val anchorResourceName: String?,
        val requiredTabs: Set<TabKey>,
        val targetVersion: String,
        val navigationLayerResourceNames: Set<String> = emptySet(),
        val miniPlayerResourceName: String? = null,
        val fallbackTabOrder: List<TabKey>? = null,
        val coordinateTabSurface: Boolean = false,
        val concealHostBottomBar: Boolean = false,
        val pageContentResourceName: String? = null
    )

    private data class DetectedBar(
        val container: ViewGroup,
        val tabs: List<DetectedTab>,
        val trailingAction: DetectedTab? = null
    )

    private data class DetectedTab(
        val key: TabKey,
        val displayLabel: String,
        val view: View,
        val clickTarget: View,
        val identity: String = key.name,
        val nativeIcon: ImageBitmap? = null,
        val badge: Boolean = false,
        val preserveIconColor: Boolean = false
    )

    private data class OriginalViewState(
        val alpha: Float,
        val background: Drawable?,
        val willNotDraw: Boolean,
        val layoutHeight: Int
    )

    private data class RelativeBottomRules(
        val above: Int,
        val alignParentBottom: Int
    )

    private data class ClipState(
        val clipChildren: Boolean,
        val clipToPadding: Boolean
    )
}
