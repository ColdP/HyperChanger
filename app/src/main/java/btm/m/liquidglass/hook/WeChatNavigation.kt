package btm.m.liquidglass.hook

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import btm.m.os4.systemuihook.BuildConfig
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.util.WeakHashMap

/** Reads the live LauncherUI bar and delegates navigation to its native click targets. */
internal object WeChatNavigation {
    const val PACKAGE = "com.tencent.mm"
    const val ACTIVITY = "com.tencent.mm.ui.LauncherUI"
    private const val BAR = "com.tencent.mm.ui.LauncherUIBottomTabView"
    private const val ICON = "com.tencent.mm.ui.TabIconView"
    private const val PAGER = "com.tencent.mm.ui.base.CustomViewPager"
    private const val CHAT = "com.tencent.mm.pluginsdk.ui.chat.ChattingUILayout"

    enum class Tab(val fallbackIcon: String) {
        CHATS("chats"), CONTACTS("contacts"), DISCOVER("discover"), ME("me")
    }

    data class Item(val tab: Tab, val view: View, val clickTarget: View, val label: String, val icon: ImageBitmap?, val badge: Boolean)
    data class Bar(val view: ViewGroup, val items: List<Item>, val selectedIndex: Int)

    class Detector(context: Context) {
        private val resources = context.resources
        private val barId = id("huj")
        private val pagerId = id("kod")
        private val titleId = id("icon_tv")
        private val selectedTagId = id("hui")
        private val countId = id("osw")
        private val dotId = id("d2h")
        private val chatId = id("bkb")
        private val moduleResources = runCatching {
            context.createPackageContext(BuildConfig.APPLICATION_ID, 0).resources
        }.getOrNull()
        private val iconCache = WeakHashMap<View, IconEntry>()
        private val fallbackIcons = mutableMapOf<Pair<Tab, Boolean>, ImageBitmap?>()
        private val focusFields = mutableMapOf<Class<*>, Field?>()
        private var selectionClass: Class<*>? = null
        private var selectionMethod: Method? = null
        private var candidate: ViewGroup? = null
        private var root: ViewGroup? = null
        private var nextSearchAt = 0L

        private fun id(name: String) = resources.getIdentifier(name, "id", PACKAGE)

        fun detect(content: ViewGroup): Bar? {
            if (content !== root) {
                root = content
                candidate = null
                nextSearchAt = 0L
            }
            if (chatId != 0 && content.findViewById<View>(chatId)?.let {
                    it.javaClass.name == CHAT && it.isShown
                } == true
            ) return null
            val bound = candidate
            val identified = if (barId != 0) content.findViewById<ViewGroup>(barId) else null
            if (identified != null && identified.javaClass.name == BAR && isHomeBar(identified, content)) {
                candidate = identified
                return readBar(identified)
            }
            if (bound != null && isHomeBar(bound, content)) readBar(bound)?.let { return it }
            candidate = null
            val now = SystemClock.uptimeMillis()
            if (now < nextSearchAt) return null
            nextSearchAt = now + 500L
            val match = descendants(content).filterIsInstance<ViewGroup>()
                .filter { it.javaClass.name == BAR && isHomeBar(it, content) }
                .mapNotNull(::readBar).take(2).toList().singleOrNull() ?: return null
            candidate = match.view
            return match
        }

        fun clear() {
            candidate = null
            root = null
            nextSearchAt = 0L
            iconCache.clear()
        }

        private fun isHomeBar(bar: ViewGroup, content: ViewGroup): Boolean {
            if (!bar.isShown || !bar.isAttachedToWindow || bar.width <= 0 || bar.height <= 0) return false
            if (generateSequence(bar.parent as? View) { it.parent as? View }.none { it === content }) return false
            val parent = bar.parent as? ViewGroup ?: return false
            val pager = if (pagerId != 0) parent.findViewById<View>(pagerId) else null
            if (pager?.parent === parent && pager.javaClass.name == PAGER) return pager.isShown
            // Retain the original class-based path when obfuscated resource names change.
            return (0 until parent.childCount).any {
                val view = parent.getChildAt(it)
                view.javaClass.name == PAGER && view.isShown
            } || (bar.id != barId && bar.top >= parent.height / 2 && bar.width >= parent.width / 2)
        }

        private fun readBar(bar: ViewGroup): Bar? {
            val row = (0 until bar.childCount).asSequence().map(bar::getChildAt)
                .filterIsInstance<LinearLayout>()
                .filter { it.orientation == LinearLayout.HORIZONTAL && it.isShown && it.childCount == Tab.entries.size }
                .toList().singleOrNull() ?: return null
            val cells = (0 until row.childCount).map(row::getChildAt)
            val nativeIndices = cells.map { it.tag as? Int }
            val hasNativeIndices = nativeIndices.toSet() == Tab.entries.indices.toSet()
            if (!hasNativeIndices && nativeIndices.any { it != null }) return null
            if (selectionClass !== bar.javaClass) {
                selectionClass = bar.javaClass
                selectionMethod = runCatching { bar.javaClass.getMethod("getCurIdx") }.getOrNull()
            }
            val nativeSelected = runCatching { selectionMethod?.invoke(bar) as? Int }.getOrNull()
            val selected = nativeSelected?.takeIf { it in Tab.entries.indices }
                ?.let { if (hasNativeIndices) nativeIndices.indexOf(it) else it }
                ?: cells.indices.filter { index ->
                    val cell = cells[index]
                    (selectedTagId != 0 && cell.getTag(selectedTagId) == true) || cell.isSelected
                }.singleOrNull() ?: return null
            val items = cells.mapIndexed { index, cell ->
                if (!cell.isShown || !cell.isEnabled || !cell.hasOnClickListeners()) return null
                val tab = Tab.entries[if (hasNativeIndices) nativeIndices[index]!! else index]
                val title = (cell.findViewById<View>(titleId) as? TextView) ?: descendants(cell)
                    .filterIsInstance<TextView>().firstOrNull { view ->
                        view.isShown && view.text?.any(Char::isLetter) == true
                    }
                val label = title?.text?.toString()?.trim()?.takeIf(String::isNotEmpty) ?: return null
                val icon = descendants(cell).filterIsInstance<ImageView>().firstOrNull { it.javaClass.name == ICON }
                val selectedIcon = index == selected
                Item(tab, cell, cell, label, icon?.let { snapshot(it, selectedIcon) } ?: fallback(tab, selectedIcon),
                    visibleMarker(cell, countId) || visibleMarker(cell, dotId))
            }
            return Bar(bar, items, selected)
        }

        private fun visibleMarker(cell: View, id: Int): Boolean =
            id != 0 && cell.findViewById<View>(id)?.isShown == true

        private fun snapshot(view: ImageView, selected: Boolean): ImageBitmap? = runCatching {
            val focus = focusFields.getOrPut(view.javaClass) {
                view.javaClass.declaredFields.singleOrNull { it.type == Int::class.javaPrimitiveType }
                    ?.apply { isAccessible = true }
            } ?: return null
            val size = minOf(view.width, view.height, 256)
            if (size <= 0) return null
            val mode = view.resources.configuration.uiMode
            val cached = iconCache[view]
            if (cached != null && cached.size == size && cached.uiMode == mode) {
                return if (selected) cached.selected else cached.normal
            }
            val original = focus.getInt(view)
            fun render(alpha: Int): ImageBitmap {
                focus.setInt(view, alpha)
                val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
                view.draw(Canvas(bitmap))
                check(bitmap.getPixel(size / 2, size / 2) != 0 || bitmapHasContent(bitmap))
                return bitmap.asImageBitmap()
            }
            try {
                val entry = IconEntry(size, mode, render(0), render(255))
                iconCache[view] = entry
                if (selected) entry.selected else entry.normal
            } finally {
                focus.setInt(view, original)
            }
        }.getOrNull()

        private fun fallback(tab: Tab, selected: Boolean): ImageBitmap? = fallbackIcons.getOrPut(tab to selected) {
            runCatching {
                val res = moduleResources ?: return@getOrPut null
                val state = if (selected) "selected" else "normal"
                val id = res.getIdentifier("wechat_nav_${tab.fallbackIcon}_$state", "drawable", BuildConfig.APPLICATION_ID)
                val drawable = res.getDrawable(id, null)
                val bitmap = Bitmap.createBitmap(72, 72, Bitmap.Config.ARGB_8888)
                drawable.setBounds(0, 0, bitmap.width, bitmap.height)
                drawable.draw(Canvas(bitmap))
                bitmap.asImageBitmap()
            }.getOrNull()
        }
    }

    private data class IconEntry(val size: Int, val uiMode: Int, val normal: ImageBitmap, val selected: ImageBitmap)

    private fun bitmapHasContent(bitmap: Bitmap): Boolean {
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        return pixels.any { it ushr 24 != 0 }
    }

    private fun descendants(root: View): Sequence<View> = sequence {
        yield(root)
        if (root is ViewGroup) for (i in 0 until root.childCount) yieldAll(descendants(root.getChildAt(i)))
    }
}
