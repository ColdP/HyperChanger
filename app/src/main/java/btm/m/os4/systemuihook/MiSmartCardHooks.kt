// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.os4.systemuihook

import android.content.ContentProvider
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Rect
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import org.json.JSONArray
import org.json.JSONObject
import java.lang.reflect.Executable
import java.lang.reflect.Method
import java.util.WeakHashMap
import kotlin.math.roundToInt

internal class MiSmartCardHooks(
    private val module: XposedModule,
    private val hookDeoptimized: (Executable) -> XposedInterface.HookBuilder,
) {
    private var installed = false
    private var walletInstalled = false
    private val images = mutableMapOf<String, Bitmap>()
    private val overlays = WeakHashMap<ImageView, OverlayState>()
    private val customSlideViews = WeakHashMap<View, Boolean>()
    private val originalRadii = WeakHashMap<View, Float>()
    private val walletOriginalRadii = WeakHashMap<View, Int>()

    private data class OverlayState(
        val drawable: BitmapDrawable,
        val bitmap: Bitmap,
        val scaleMode: MiSmartCardScaleMode,
        val brightness: Int,
        val saturation: Int,
        val alpha: Int,
    )

    private val relayout = View.OnLayoutChangeListener { view, _, _, _, _, _, _, _, _ ->
        val state = overlays[view] ?: return@OnLayoutChangeListener
        applyDrawableBounds(state.drawable, state.bitmap, view.width, view.height, state.scaleMode)
        view.invalidate()
    }

    @Synchronized
    fun install(loader: ClassLoader, preferences: SharedPreferences) {
        if (installed) return
        val cardClass = loader.loadClass("com.miui.tsmclient.entity.CardInfo")
        val isDoor = cardClass.getMethod("isMiFareCard")
        val isTransit = cardClass.getMethod("isTransCard")

        installCardQueryHook(loader, cardClass)
        installSlideViewHooks(loader, cardClass, isDoor, isTransit, preferences)
        installCardListHooks(loader, cardClass, isDoor, isTransit, preferences)

        installed = true
    }

    @Synchronized
    fun installWallet(loader: ClassLoader, preferences: SharedPreferences) {
        if (walletInstalled) return
        runCatching {
            val itemClass = loader.loadClass("com.mipay.info.ui.item.NFCCardListItem")
            val infoClass = loader.loadClass("com.mipay.info.data.NFCCardInfo")
            val setData = itemClass.getDeclaredMethod("setData", infoClass)
            val setRadius = runCatching { itemClass.getMethod("setRadius", Int::class.javaPrimitiveType) }.getOrNull()
            hookDeoptimized(setData)
                .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                .intercept { chain ->
                    val result = chain.proceed()
                    runCatching {
                        val itemView = chain.thisObject as? View ?: return@runCatching
                        val info = chain.getArg(0) ?: return@runCatching
                        val nfcType = readStringField(info, "mNfcType")
                        val slot = when (nfcType) {
                            "traffic_card" -> MiSmartCardSlot.TRANSIT
                            "mifare_card" -> MiSmartCardSlot.DOOR
                            else -> null
                        } ?: return@runCatching
                        val config = MiSmartCardSettings.readDisplayConfig(preferences)
                        val pkg = itemView.context.packageName
                        val layoutId = itemView.resources.getIdentifier("mipay_info_nfc_layout", "id", pkg)
                        val bgImgId = itemView.resources.getIdentifier("background_image", "id", pkg)
                        val titleId = itemView.resources.getIdentifier("card_title", "id", pkg)
                        val container = if (layoutId != 0) itemView.findViewById<View>(layoutId) else null
                        val bgImage = if (bgImgId != 0) itemView.findViewById<ImageView>(bgImgId) else null
                        val titleView = if (titleId != 0) itemView.findViewById<View>(titleId) else null

                        val bitmap = if (config.applyToWallet) {
                            loadBitmapFor(slot, null, preferences)
                        } else null

                        if (bitmap != null && container != null) {
                            val drawable = BitmapDrawable(itemView.resources, bitmap).apply {
                                gravity = Gravity.FILL
                                isFilterBitmap = true
                                alpha = (config.cardAlpha * 255 / 100f).roundToInt().coerceIn(0, 255)
                                colorFilter = buildColorFilter(config.cardBrightness, config.cardSaturation)
                            }
                            container.background = drawable
                            bgImage?.visibility = View.GONE
                            if (config.hideCardTitle) {
                                titleView?.visibility = View.INVISIBLE
                            } else {
                                titleView?.visibility = View.VISIBLE
                            }
                            if (setRadius != null) {
                                val defaultPx = walletOriginalRadii.getOrPut(itemView) {
                                    TypedValue.applyDimension(
                                        TypedValue.COMPLEX_UNIT_DIP,
                                        16f,
                                        itemView.resources.displayMetrics,
                                    ).roundToInt()
                                }
                                val targetPx = if (config.customCornerRadius) {
                                    TypedValue.applyDimension(
                                        TypedValue.COMPLEX_UNIT_DIP,
                                        config.cornerRadiusDp.toFloat(),
                                        itemView.resources.displayMetrics,
                                    ).roundToInt()
                                } else {
                                    defaultPx
                                }
                                runCatching { setRadius.invoke(itemView, targetPx) }
                            }
                        } else {
                            bgImage?.visibility = View.VISIBLE
                            titleView?.visibility = View.VISIBLE
                        }
                    }.onFailure {
                        HookModuleLogger.log(module, android.util.Log.WARN, "MiSmartCard", "Could not render custom card in Xiaomi Wallet", it)
                    }
                    result
                }
        }.onFailure {
            HookModuleLogger.log(module, android.util.Log.WARN, "MiSmartCard", "Could not hook Xiaomi Wallet NFCCardListItem", it)
        }
        walletInstalled = true
    }

    private fun installCardQueryHook(loader: ClassLoader, cardClass: Class<*>) {
        runCatching {
            val providerClass = loader.loadClass("com.miui.tsmclient.database.TSMPublicProvider")
            val managerClass = loader.loadClass("com.miui.tsmclient.entity.CardInfoManager")
            val cacheLauncherClass = runCatching {
                loader.loadClass("com.miui.tsmclient.entity.CardInfoManager\$CacheLauncher")
            }.getOrNull()
            val getInstance = managerClass.getMethod("getInstance", Context::class.java)
            val getTransCards = cacheLauncherClass?.let {
                runCatching { managerClass.getMethod("getIssuedTransCards", it) }.getOrNull()
            }
            val getMifareCards = cacheLauncherClass?.let {
                runCatching { managerClass.getMethod("getMifareCards", it) }.getOrNull()
            }
            val callMethod = providerClass.getDeclaredMethod(
                "call",
                String::class.java,
                String::class.java,
                Bundle::class.java,
            )
            hookDeoptimized(callMethod)
                .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                .intercept { chain ->
                    val method = chain.getArg(0) as? String
                    if (method != MI_SMART_CARD_QUERY_METHOD) {
                        return@intercept chain.proceed()
                    }
                    val provider = chain.thisObject as? ContentProvider
                    val context = provider?.context ?: return@intercept Bundle()
                    val result = Bundle()
                    runCatching {
                        val manager = getInstance.invoke(null, context)
                        val arr = JSONArray()
                        val seen = mutableSetOf<String>()

                        fun appendCards(list: Any?, slot: MiSmartCardSlot) {
                            val cards = list as? List<*> ?: return
                            cards.forEach { card ->
                                if (card == null) return@forEach
                                val key = extractCardKey(card)
                                val name = extractCardName(card, slot)
                                if (key.isEmpty() || name.isEmpty() || !seen.add("${slot.key}:$key")) return@forEach
                                val subName = extractCardSubName(card, slot)
                                arr.put(
                                    JSONObject()
                                        .put("key", key)
                                        .put("slot", slot.key)
                                        .put("name", name)
                                        .put("subName", subName),
                                )
                            }
                        }

                        appendCards(getTransCards?.invoke(manager, null), MiSmartCardSlot.TRANSIT)
                        appendCards(getMifareCards?.invoke(manager, null), MiSmartCardSlot.DOOR)
                        result.putString("cards_json", arr.toString())
                    }.onFailure {
                        HookModuleLogger.log(module, android.util.Log.WARN, "MiSmartCard", "Could not query Smart Card list", it)
                    }
                    result
                }
        }.onFailure {
            HookModuleLogger.log(module, android.util.Log.WARN, "MiSmartCard", "Could not hook TSMPublicProvider", it)
        }
    }

    private fun installSlideViewHooks(
        loader: ClassLoader,
        cardClass: Class<*>,
        isDoor: Method,
        isTransit: Method,
        preferences: SharedPreferences,
    ) {
        val slideClass = loader.loadClass("com.miui.tsmclient.ui.widget.SlideView")
        val bindMethod = runCatching { slideClass.getDeclaredMethod("g", cardClass) }.getOrNull()
            ?: slideClass.declaredMethods.firstOrNull {
                it.parameterCount == 1 && it.parameterTypes[0] == cardClass
            }
            ?: return

        hookDeoptimized(bindMethod)
            .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
            .intercept { chain ->
                val result = chain.proceed()
                runCatching {
                    val view = chain.thisObject as View
                    val info = chain.getArg(0)
                    val packageName = view.context.packageName
                    val cardViewId = view.resources.getIdentifier("card_view", "id", packageName)
                    val image = view.findViewById<ImageView>(cardViewId) ?: return@runCatching
                    val slot = when {
                        isDoor.invoke(info) == true -> MiSmartCardSlot.DOOR
                        isTransit.invoke(info) == true -> MiSmartCardSlot.TRANSIT
                        else -> null
                    }
                    val cardKey = info?.let(::extractCardKey)
                    val config = MiSmartCardSettings.readDisplayConfig(preferences)
                    val applied = render(image, slot, cardKey, preferences, config)
                    customSlideViews[view] = applied

                    // Handle card title visibility
                    val titleGroupId = view.resources.getIdentifier("card_title_group", "id", packageName)
                    val titleId = view.resources.getIdentifier("card_title", "id", packageName)
                    val titleGroup = if (titleGroupId != 0) view.findViewById<View>(titleGroupId) else null
                    val titleView = if (titleId != 0) view.findViewById<View>(titleId) else null
                    if (applied && config.hideCardTitle) {
                        titleGroup?.visibility = View.GONE
                        titleView?.visibility = View.GONE
                    }

                    // Handle highlight / foreground
                    if (applied && config.hideCardHighlight) {
                        image.foreground = null
                    }

                    // Handle custom corner radius on SmoothFrameLayout2 container
                    val containerId = view.resources.getIdentifier("card_view_container", "id", packageName)
                    val container = if (containerId != 0) view.findViewById<View>(containerId) else null
                    if (container != null) {
                        applyCornerRadius(container, applied && config.customCornerRadius, config.cornerRadiusDp)
                    }
                }.onFailure {
                    HookModuleLogger.log(module, android.util.Log.WARN, "MiSmartCard", "Could not display custom card face", it)
                }
                result
            }

        // Guard SlideView.setForeground so Glide theme foreground or card_high_light doesn't cover custom artwork
        runCatching {
            val setForegroundMethod = slideClass.getDeclaredMethod("setForeground", Drawable::class.java)
            hookDeoptimized(setForegroundMethod)
                .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                .intercept { chain ->
                    val view = chain.thisObject as? View
                    if (view != null && customSlideViews[view] == true) {
                        val config = MiSmartCardSettings.readDisplayConfig(preferences)
                        if (config.hideCardHighlight) {
                            val packageName = view.context.packageName
                            val cardViewId = view.resources.getIdentifier("card_view", "id", packageName)
                            view.findViewById<ImageView>(cardViewId)?.foreground = null
                            return@intercept null
                        }
                    }
                    chain.proceed()
                }
        }
    }

    private fun installCardListHooks(
        loader: ClassLoader,
        cardClass: Class<*>,
        isDoor: Method,
        isTransit: Method,
        preferences: SharedPreferences,
    ) {
        // 1. MifareCardItemViewHolder (z6.Q(Context, MifareCardInfo))
        runCatching {
            val mifareClass = loader.loadClass("com.miui.tsmclient.entity.MifareCardInfo")
            val holderClass = loader.loadClass("com.miui.tsmclient.ui.z6")
            val bindMethod = holderClass.getDeclaredMethod("Q", Context::class.java, mifareClass)
            val itemViewField = findFieldByType(holderClass, View::class.java, "f4119a")
            hookDeoptimized(bindMethod)
                .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                .intercept { chain ->
                    val result = chain.proceed()
                    runCatching {
                        val config = MiSmartCardSettings.readDisplayConfig(preferences)
                        val holder = chain.thisObject ?: return@runCatching
                        val itemView = itemViewField?.get(holder) as? View ?: return@runCatching
                        val info = chain.getArg(1) ?: return@runCatching
                        val pkg = itemView.context.packageName
                        val bgId = itemView.resources.getIdentifier("background", "id", pkg)
                        val image = itemView.findViewById<ImageView>(bgId) ?: return@runCatching
                        val applied = if (config.applyToCardLists) {
                            render(image, MiSmartCardSlot.DOOR, extractCardKey(info), preferences, config)
                        } else {
                            clearOverlay(image)
                            false
                        }
                        if (applied && config.hideCardTitle) {
                            val nameId = itemView.resources.getIdentifier("card_name", "id", pkg)
                            if (nameId != 0) itemView.findViewById<View>(nameId)?.visibility = View.GONE
                        }
                    }
                    result
                }
        }

        // 2. IssuedTransCardListAdapter ViewHolder (o5$a.Q(Context, CardInfo))
        runCatching {
            val holderClass = loader.loadClass("com.miui.tsmclient.ui.o5\$a")
            val bindMethod = holderClass.getDeclaredMethod("Q", Context::class.java, cardClass)
            val imageField = holderClass.declaredFields.firstOrNull { ImageView::class.java.isAssignableFrom(it.type) }
                ?.apply { isAccessible = true }
            hookDeoptimized(bindMethod)
                .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                .intercept { chain ->
                    val result = chain.proceed()
                    runCatching {
                        val config = MiSmartCardSettings.readDisplayConfig(preferences)
                        val holder = chain.thisObject ?: return@runCatching
                        val image = imageField?.get(holder) as? ImageView ?: return@runCatching
                        val info = chain.getArg(1) ?: return@runCatching
                        val slot = when {
                            isTransit.invoke(info) == true -> MiSmartCardSlot.TRANSIT
                            isDoor.invoke(info) == true -> MiSmartCardSlot.DOOR
                            else -> null
                        }
                        if (config.applyToCardLists) {
                            render(image, slot, extractCardKey(info), preferences, config)
                        } else {
                            clearOverlay(image)
                        }
                    }
                    result
                }
        }

        // 3. IssuedTransCardListAdapter stack preview (o5.H(int))
        runCatching {
            val adapterClass = loader.loadClass("com.miui.tsmclient.ui.o5")
            val stackMethod = adapterClass.getDeclaredMethod("H", Int::class.javaPrimitiveType)
            val listField = adapterClass.declaredFields.firstOrNull { List::class.java.isAssignableFrom(it.type) }
                ?.apply { isAccessible = true }
            hookDeoptimized(stackMethod)
                .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                .intercept { chain ->
                    val result = chain.proceed()
                    runCatching {
                        val view = result as? View ?: return@runCatching
                        val config = MiSmartCardSettings.readDisplayConfig(preferences)
                        val adapter = chain.thisObject ?: return@runCatching
                        val idx = (chain.getArg(0) as? Int) ?: return@runCatching
                        val list = listField?.get(adapter) as? List<*> ?: return@runCatching
                        val info = list.getOrNull(idx) ?: return@runCatching
                        val pkg = view.context.packageName
                        val bgId = view.resources.getIdentifier("background", "id", pkg)
                        val image = view.findViewById<ImageView>(bgId) ?: return@runCatching
                        val slot = when {
                            isTransit.invoke(info) == true -> MiSmartCardSlot.TRANSIT
                            isDoor.invoke(info) == true -> MiSmartCardSlot.DOOR
                            else -> null
                        }
                        if (config.applyToCardLists) {
                            render(image, slot, extractCardKey(info), preferences, config)
                        } else {
                            clearOverlay(image)
                        }
                    }
                    result
                }
        }

        // 4. MifareCardPreferenceActivity (B1())
        runCatching {
            val activityClass = loader.loadClass("com.miui.tsmclient.ui.MifareCardPreferenceActivity")
            val mifareClass = loader.loadClass("com.miui.tsmclient.entity.MifareCardInfo")
            val updateMethod = activityClass.getDeclaredMethod("B1")
            val infoField = activityClass.declaredFields.firstOrNull { mifareClass.isAssignableFrom(it.type) }
                ?.apply { isAccessible = true }
            val imageField = runCatching { activityClass.getDeclaredField("B").apply { isAccessible = true } }.getOrNull()
            hookDeoptimized(updateMethod)
                .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                .intercept { chain ->
                    val result = chain.proceed()
                    runCatching {
                        val config = MiSmartCardSettings.readDisplayConfig(preferences)
                        val activity = chain.thisObject ?: return@runCatching
                        val info = infoField?.get(activity) ?: return@runCatching
                        val image = imageField?.get(activity) as? ImageView ?: return@runCatching
                        if (config.applyToCardLists) {
                            render(image, MiSmartCardSlot.DOOR, extractCardKey(info), preferences, config)
                        } else {
                            clearOverlay(image)
                        }
                    }
                    result
                }
        }
    }

    private fun loadBitmapFor(
        slot: MiSmartCardSlot?,
        cardKey: String?,
        preferences: SharedPreferences,
    ): Bitmap? {
        val activeId = MiSmartCardSettings.resolveActiveId(preferences, slot, cardKey)
        images.keys.retainAll(MiSmartCardSettings.allRemoteActiveIds(preferences))
        return activeId?.let { id ->
            images[id] ?: runCatching {
                ParcelFileDescriptor.AutoCloseInputStream(module.openRemoteFile(MiSmartCardSettings.remoteImage(id))).use {
                    BitmapFactory.decodeStream(it)
                }?.also { images[id] = it }
            }.getOrNull()
        }
    }

    private fun render(
        view: ImageView,
        slot: MiSmartCardSlot?,
        cardKey: String?,
        preferences: SharedPreferences,
        config: MiSmartCardDisplayConfig,
    ): Boolean {
        val bitmap = loadBitmapFor(slot, cardKey, preferences)
        val scaleMode = MiSmartCardScaleMode.fromCode(config.scaleMode)
        val old = overlays[view]
        if (bitmap == null) {
            clearOverlay(view)
            return false
        }
        if (old != null &&
            old.bitmap === bitmap &&
            old.scaleMode == scaleMode &&
            old.brightness == config.cardBrightness &&
            old.saturation == config.cardSaturation &&
            old.alpha == config.cardAlpha
        ) {
            applyDrawableBounds(old.drawable, bitmap, view.width, view.height, scaleMode)
            view.invalidate()
            return true
        }
        clearOverlay(view)
        val drawable = BitmapDrawable(view.resources, bitmap).apply {
            gravity = Gravity.FILL
            isFilterBitmap = true
            alpha = (config.cardAlpha * 255 / 100f).roundToInt().coerceIn(0, 255)
            colorFilter = buildColorFilter(config.cardBrightness, config.cardSaturation)
            applyDrawableBounds(this, bitmap, view.width, view.height, scaleMode)
        }
        overlays[view] = OverlayState(
            drawable = drawable,
            bitmap = bitmap,
            scaleMode = scaleMode,
            brightness = config.cardBrightness,
            saturation = config.cardSaturation,
            alpha = config.cardAlpha,
        )
        view.overlay.add(drawable)
        view.addOnLayoutChangeListener(relayout)
        view.invalidate()
        return true
    }

    private fun clearOverlay(view: ImageView) {
        val old = overlays.remove(view) ?: return
        view.overlay.remove(old.drawable)
        view.removeOnLayoutChangeListener(relayout)
        view.invalidate()
    }

    private fun applyDrawableBounds(
        drawable: BitmapDrawable,
        bitmap: Bitmap,
        viewWidth: Int,
        viewHeight: Int,
        scaleMode: MiSmartCardScaleMode,
    ) {
        if (viewWidth <= 0 || viewHeight <= 0) {
            drawable.setBounds(0, 0, 0, 0)
            return
        }
        val bw = bitmap.width.coerceAtLeast(1).toFloat()
        val bh = bitmap.height.coerceAtLeast(1).toFloat()
        val vw = viewWidth.toFloat()
        val vh = viewHeight.toFloat()
        val rect = when (scaleMode) {
            MiSmartCardScaleMode.STRETCH -> Rect(0, 0, viewWidth, viewHeight)
            MiSmartCardScaleMode.CROP -> {
                val scale = maxOf(vw / bw, vh / bh)
                val dw = (bw * scale).roundToInt()
                val dh = (bh * scale).roundToInt()
                val left = (viewWidth - dw) / 2
                val top = (viewHeight - dh) / 2
                Rect(left, top, left + dw, top + dh)
            }
            MiSmartCardScaleMode.FIT -> {
                val scale = minOf(vw / bw, vh / bh)
                val dw = (bw * scale).roundToInt()
                val dh = (bh * scale).roundToInt()
                val left = (viewWidth - dw) / 2
                val top = (viewHeight - dh) / 2
                Rect(left, top, left + dw, top + dh)
            }
        }
        drawable.bounds = rect
    }

    private fun buildColorFilter(brightness: Int, saturation: Int): ColorMatrixColorFilter? {
        if (brightness == 100 && saturation == 100) return null
        val matrix = ColorMatrix()
        if (saturation != 100) {
            matrix.setSaturation(saturation / 100f)
        }
        if (brightness != 100) {
            val scale = brightness / 100f
            val brightnessMatrix = ColorMatrix(
                floatArrayOf(
                    scale, 0f, 0f, 0f, 0f,
                    0f, scale, 0f, 0f, 0f,
                    0f, 0f, scale, 0f, 0f,
                    0f, 0f, 0f, 1f, 0f,
                ),
            )
            matrix.postConcat(brightnessMatrix)
        }
        return ColorMatrixColorFilter(matrix)
    }

    private fun applyCornerRadius(container: View, custom: Boolean, radiusDp: Int) {
        runCatching {
            val getMethod = container.javaClass.getMethod("getCornerRadius")
            val setMethod = container.javaClass.getMethod("setCornerRadius", Float::class.javaPrimitiveType)
            val saved = originalRadii.getOrPut(container) { (getMethod.invoke(container) as? Float) ?: 0f }
            val target = if (custom) {
                TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, radiusDp.toFloat(), container.resources.displayMetrics)
            } else {
                saved
            }
            setMethod.invoke(container, target)
        }
    }

    private fun extractCardKey(card: Any): String {
        val aid = readStringField(card, "mAid")
        if (aid.isNotEmpty()) return aid
        val type = readStringField(card, "mCardType")
        val name = readStringField(card, "mCardName")
        return listOf(type, name).filter { it.isNotEmpty() }.joinToString(":")
    }

    private fun extractCardName(card: Any, slot: MiSmartCardSlot): String {
        val name = readStringField(card, "mCardName")
        if (name.isNotEmpty()) return name
        val product = runCatching { card.javaClass.getMethod("getProductName").invoke(card) as? String }.getOrNull().orEmpty().trim()
        if (product.isNotEmpty()) return product
        val sub = readStringField(card, "mCardSubName")
        if (sub.isNotEmpty()) return sub
        val type = readStringField(card, "mCardType")
        return type.ifEmpty { slot.title() }
    }

    private fun extractCardSubName(card: Any, slot: MiSmartCardSlot): String {
        val sub = readStringField(card, "mCardSubName")
        if (sub.isNotEmpty()) return sub
        if (slot == MiSmartCardSlot.DOOR) {
            val product = runCatching { card.javaClass.getMethod("getProductName").invoke(card) as? String }.getOrNull().orEmpty().trim()
            val name = readStringField(card, "mCardName")
            if (product.isNotEmpty() && product != name) return product
        }
        return ""
    }

    private fun readStringField(target: Any, name: String): String {
        var cls: Class<*>? = target.javaClass
        while (cls != null) {
            val field = runCatching { cls.getDeclaredField(name) }.getOrNull()
            if (field != null) {
                field.isAccessible = true
                return (field.get(target) as? String)?.trim().orEmpty()
            }
            cls = cls.superclass
        }
        return ""
    }

    private fun findFieldByType(start: Class<*>, type: Class<*>, preferredName: String): java.lang.reflect.Field? {
        var cls: Class<*>? = start
        while (cls != null) {
            val preferred = runCatching { cls.getDeclaredField(preferredName) }.getOrNull()
            if (preferred != null && type.isAssignableFrom(preferred.type)) {
                preferred.isAccessible = true
                return preferred
            }
            cls = cls.superclass
        }
        cls = start
        while (cls != null) {
            val fallback = cls.declaredFields.firstOrNull { type.isAssignableFrom(it.type) }
            if (fallback != null) {
                fallback.isAccessible = true
                return fallback
            }
            cls = cls.superclass
        }
        return null
    }
}
