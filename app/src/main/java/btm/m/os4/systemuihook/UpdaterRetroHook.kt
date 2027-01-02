// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.os4.systemuihook

import android.content.Intent
import android.content.res.Configuration
import android.graphics.BitmapFactory
import android.graphics.Color
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import io.github.libxposed.api.XposedInterface.ExceptionMode
import io.github.libxposed.api.XposedModule
import java.lang.ref.WeakReference
import java.util.concurrent.Executors
import kotlin.math.roundToInt

internal fun retroMarkId(version: Int) =
    if (version == 13) R.drawable.updater_retro_mark13 else R.drawable.updater_retro_mark14

/** Native 9.7.9 renderers. Keep the OS version seen by services and network requests intact. */
internal class UpdaterRetroHook(
    private val module: XposedModule,
    private val settings: UpdaterRetroSettings,
    private val assets: SystemUpdateUiSettings,
) {
    private val rendering = ThreadLocal<Boolean>()
    private val io by lazy { Executors.newSingleThreadExecutor() }
    private val version = if (settings.style == 1) 13 else 14
    private val requests = java.util.WeakHashMap<ImageView, Any>()
    private var wordmark: android.graphics.Bitmap? = null

    fun install(loader: ClassLoader) {
        val home = loader.loadClass("com.android.updater.S0")
        val versionReader = loader.loadClass("f0.l").getDeclaredMethod("W")
        check(versionReader.returnType == String::class.java)
        check(home.getDeclaredField("h0").type.name == "j0.w")
        home.getDeclaredMethod("x2")
        home.getDeclaredMethod("A0", Bundle::class.java)
        runCatching { module.deoptimize(versionReader) }
        module.hook(versionReader).setExceptionMode(ExceptionMode.PROTECTIVE)
            .setId("updater-retro:version").intercept { chain ->
                // Both phone logos use the 140 layout. The old 130 branch is device-dependent.
                if (rendering.get() == true) "140" else chain.proceed()
            }
        bind(home, "h0", "L", "K", "x2", "A0", "v2")
        if (settings.details) {
            val details = loader.loadClass("com.android.updater.Q0")
            check(details.getDeclaredField("i0").type.name == "j0.g")
            bind(details, "i0", "G", "F", "j3", "Y2", "b3", "c3")
        }
        routeHome(loader)
        if (settings.details) bindDetailBack(loader)
    }

    private fun bindDetailBack(loader: ClassLoader) {
        val activity = loader.loadClass("com.android.updater.MainActivity2")
        val binding = activity.getDeclaredField("p0").apply { isAccessible = true }
        val pagerField = binding.type.getField("J")
        val current = pagerField.type.getMethod("getCurrentItem")
        val select = pagerField.type.getMethod("K", Integer.TYPE, java.lang.Boolean.TYPE)
        val model = loader.loadClass("com.android.updater.N0").getDeclaredField("V").apply { isAccessible = true }
        val status = model.type.getMethod("l")
        val back = activity.getDeclaredMethod("k4")
        runCatching { module.deoptimize(activity.getDeclaredMethod("onBackPressed")) }
        module.hook(back).setExceptionMode(ExceptionMode.PROTECTIVE)
            .setId("updater-retro:detail-back").intercept { chain ->
                // Let the native handler consume special update states before handling a normal page.
                val handled = chain.proceed()
                if (handled == true) return@intercept true
                val views = binding.get(chain.thisObject) ?: return@intercept handled
                val pager = pagerField.get(views) ?: return@intercept handled
                val controller = model.get(chain.thisObject) ?: return@intercept handled
                if (current.invoke(pager) == 1 && (status.invoke(controller) as Int) in 0..1) {
                    select.invoke(pager, 0, true)
                    true
                } else handled
            }
    }

    // MainActivity$b posts this Runnable after the initial status check. Only reroute
    // its ordinary page intent. Leave direct notification, session and recovery intents alone.
    private fun routeHome(loader: ClassLoader) {
        val task = loader.loadClass("com.android.updater.s")
        val legacy = loader.loadClass("com.android.updater.MainActivity2")
        val destination = task.getField("b")
        check(task.getField("a").type.name == "com.android.updater.MainActivity")
        check(destination.type == Intent::class.java && Runnable::class.java.isAssignableFrom(task))
        module.hook(task.getDeclaredMethod("run")).setExceptionMode(ExceptionMode.PROTECTIVE)
            .setId("updater-retro:home").intercept { chain ->
                val intent = destination.get(chain.thisObject) as? Intent
                if (intent != null && intent.component?.className == "com.android.updater.UpdateActivity" &&
                    intent.action == null && intent.data == null && intent.hasExtra("page_label") &&
                    (settings.details || intent.getIntExtra("page_label", -1) == 0)
                ) {
                    intent.setClassName("com.android.updater", legacy.name)
                }
                chain.proceed()
            }
    }

    private fun bind(owner: Class<*>, field: String, icon: String, text: String, render: String, vararg others: String) {
        val binding = owner.getDeclaredField(field).apply { isAccessible = true }
        val head = binding.type.getField(icon)
        val mark = binding.type.getField(text)
        val methods = (listOf(render) + others).map { name ->
            if (name == "A0") owner.getDeclaredMethod(name, Bundle::class.java)
            else owner.getDeclaredMethod(name)
        }
        for (method in methods) {
            runCatching { module.deoptimize(method) }
            module.hook(method).setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("updater-retro:" + owner.simpleName + "-" + method.name).intercept { chain ->
                    // XImageView.a() recycles the backing bitmap, even for shared resources.
                    if (method.name == "v2" || method.name == "b3") {
                        binding.get(chain.thisObject)?.let { views ->
                            val image = head.get(views) as ImageView
                            requests.remove(image)
                            image.setImageDrawable(null)
                            (mark.get(views) as ImageView).setImageDrawable(null)
                        }
                    }
                    val previous = rendering.get()
                    rendering.set(true)
                    val result = try {
                        chain.proceed()
                    } finally {
                        if (previous == null) rendering.remove() else rendering.set(previous)
                    }
                    if (method.name == render) {
                        val views = binding.get(chain.thisObject)
                        if (views != null) decorate(head.get(views) as ImageView, mark.get(views) as ImageView)
                    }
                    result
                }
        }
    }

    private fun decorate(head: ImageView, mark: ImageView) {
        val res = head.resources
        val dark = res.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        val density = res.displayMetrics.density
        fun px(dp: Int) = (dp * density).roundToInt()
        requests.remove(head)
        head.scaleType = ImageView.ScaleType.FIT_CENTER
        if (settings.style == RETRO_HYPER_OS) {
            head.setImageDrawable(HyperOsUpdaterLogo.createDrawable(dark))
            head.layoutParams = head.layoutParams.apply {
                width = (px(settings.size) * 2.1f).roundToInt().coerceAtMost((res.displayMetrics.widthPixels * .84f).roundToInt())
                height = (width / HyperOsUpdaterLogo.ASPECT_RATIO).roundToInt()
            }
            mark.setImageDrawable(null)
            mark.visibility = View.INVISIBLE
            mark.layoutParams = (mark.layoutParams as ViewGroup.MarginLayoutParams).apply {
                height = 1
                topMargin = 0
            }
            return
        }
        val id = res.getIdentifier("v" + version + "_head_image", "drawable", "com.android.updater")
        if (id != 0) head.setImageResource(id)
        val size = px(settings.size).coerceAtMost(res.displayMetrics.heightPixels / 4)
        head.layoutParams = head.layoutParams.apply { width = size; height = size }
        if (wordmark?.isRecycled != false) {
            wordmark = runCatching {
                val app = head.context.createPackageContext(BuildConfig.APPLICATION_ID, 0)
                BitmapFactory.decodeResource(app.resources, retroMarkId(version))
            }.getOrNull()
        }
        wordmark?.let {
            mark.setImageBitmap(it)
            mark.setColorFilter(if (dark) Color.WHITE else Color.BLACK)
            mark.scaleType = ImageView.ScaleType.FIT_CENTER
            mark.layoutParams = (mark.layoutParams as ViewGroup.MarginLayoutParams).apply {
                width = px(128)
                height = (width * it.height.toFloat() / it.width).roundToInt()
                topMargin = if (settings.wordmark) px(settings.gap) else 0
                if (!settings.wordmark) height = 1
            }
        }
        // Keep the constraint anchor below the emblem when its caption is hidden.
        mark.visibility = if (settings.wordmark && wordmark != null) View.VISIBLE else View.INVISIBLE
        if (settings.style != 2) return
        val slot = assets.effectiveSlot(APPEARANCE_SLOT_UPDATER_LOGO, dark)
        if (assets.assetMime(slot).isBlank()) return
        val request = Any()
        requests[head] = request
        val target = WeakReference(head)
        val context = head.context.applicationContext
        io.execute {
            val image = runCatching {
                context.contentResolver.openInputStream(updaterAssetProviderUri(slot))?.use {
                    LogoDrawableLoader.loadBytes(context, it.readBytes())
                }
            }.getOrNull() ?: return@execute
            target.get()?.post {
                val view = target.get() ?: return@post
                if (requests[view] !== request) return@post
                val night = view.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
                if (view.isAttachedToWindow && (night == Configuration.UI_MODE_NIGHT_YES) == dark) {
                    view.setImageDrawable(image)
                }
            }
        }
    }
}
