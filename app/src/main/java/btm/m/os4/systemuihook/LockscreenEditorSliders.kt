// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.os4.systemuihook

import android.content.Context
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView

internal fun createLockscreenEditorSlider(
    context: Context,
    template: View? = null,
    templateSeekBar: SeekBar? = null,
    loader: ClassLoader? = null,
): Triple<View, TextView?, SeekBar>? =
    inflateEditorSlider(context, template, templateSeekBar)
        ?: inflateFromHostFontFilterView(context, loader ?: context.classLoader)
        ?: template?.let { cloneEditorSliderStyle(context, it, templateSeekBar) }

internal fun editorSlider(
    context: Context,
    slider: LockscreenEditorSlider,
    value: Int,
    template: View? = null,
    templateSeekBar: SeekBar? = null,
    loader: ClassLoader? = null,
    onStop: ((Int) -> Unit)? = null,
    change: (Int) -> Unit,
): View? {
    val (row, title, seekBar) = createLockscreenEditorSlider(context, template, templateSeekBar, loader) ?: return null
    val label = UnlockIslandRuntime.tr(context, slider.labelKey, slider.label)
    row.tag = slider.key
    row.setOnClickListener {}
    title?.text = label
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        seekBar.min = 0
    }
    seekBar.max = 100
    seekBar.progress = value.coerceIn(0, 100)
    seekBar.contentDescription = label
    seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
        override fun onStartTrackingTouch(bar: SeekBar) = Unit
        override fun onStopTrackingTouch(bar: SeekBar) {
            onStop?.invoke(bar.progress.coerceIn(0, 100))
        }
        override fun onProgressChanged(bar: SeekBar, progress: Int, fromUser: Boolean) {
            if (fromUser) change(progress.coerceIn(0, 100))
        }
    })
    return row
}

internal fun findSliderSeekBar(row: View): SeekBar? =
    (row as? SeekBar) ?: (row as? ViewGroup)?.let(::findFirstSeekBar)

private fun inflateEditorSlider(
    context: Context,
    transparencySlider: View?,
    transparencySeekBar: SeekBar?,
): Triple<View, TextView?, SeekBar>? = runCatching {
    val res = context.resources
    val sourceId = transparencySlider?.id?.takeIf { it != View.NO_ID }
    val resourcePackage = sourceId?.let { res.getResourcePackageName(it) }
    val packages = listOfNotNull(resourcePackage, context.packageName, "com.miui.aod", "com.android.thememanager").distinct()
    val layout = packages.firstNotNullOfOrNull { pkg ->
        res.getIdentifier("kg_font_filter_view", "layout", pkg).takeIf { it != 0 }?.let { pkg to it }
    } ?: return null
    val (pkg, layoutId) = layout
    val rowId = sourceId ?: res.getIdentifier("transparency_slider_view", "id", pkg)
    if (rowId == 0) return null
    val tempRoot = FrameLayout(context)
    LayoutInflater.from(context).inflate(layoutId, tempRoot, true)
    val clonedContainer = tempRoot.findViewById<ViewGroup>(rowId) ?: return null
    val clonedSeekBar = transparencySeekBar?.id?.takeIf { it != View.NO_ID }
        ?.let { clonedContainer.findViewById<SeekBar>(it) }
        ?: findFirstSeekBar(clonedContainer)
        ?: return null
    val clonedTitle = findFirstTextView(clonedContainer)
    (clonedContainer.parent as? ViewGroup)?.removeView(clonedContainer)
    // Clear IDs so FontFilterView.findViewById never resolves to the injected slider.
    clonedContainer.id = View.NO_ID
    clonedTitle?.id = View.NO_ID
    clonedSeekBar.id = View.NO_ID
    Triple(clonedContainer as View, clonedTitle, clonedSeekBar)
}.getOrNull()

// ThemeManager obfuscates layout/view resource names (e.g., kg_font_filter_view -> lv5,
// transparency_slider_view -> ne). Constructing a detached host FontFilterView lets the
// host inflate its own compiled layout and expose transparencySlider/seekBar cleanly.
private fun inflateFromHostFontFilterView(
    context: Context,
    loader: ClassLoader?,
): Triple<View, TextView?, SeekBar>? = runCatching {
    val cls = loader?.loadClass("com.miui.keyguard.editor.view.FontFilterView") ?: return null
    val host = cls.getConstructor(Context::class.java).newInstance(context)
    val slider = (readField(host, "transparencySlider") as? ViewGroup)
        ?: (runCatching { cls.getMethod("getTransparencySlider").invoke(host) as? ViewGroup }.getOrNull())
        ?: return null
    val seekBar = (readField(host, "seekBar") as? SeekBar)
        ?: (runCatching { cls.getMethod("getSeekBar").invoke(host) as? SeekBar }.getOrNull())
        ?: findFirstSeekBar(slider)
        ?: return null
    val title = findFirstTextView(slider)
    (slider.parent as? ViewGroup)?.removeView(slider)
    slider.id = View.NO_ID
    title?.id = View.NO_ID
    seekBar.id = View.NO_ID
    Triple(slider as View, title, seekBar)
}.getOrNull()

private fun cloneEditorSliderStyle(
    context: Context,
    transparencySlider: View,
    transparencySeekBar: SeekBar?,
): Triple<View, TextView?, SeekBar>? = runCatching {
    val srcContainer = transparencySlider as? ViewGroup
    val srcTitle = srcContainer?.let(::findFirstTextView)
    val res = context.resources
    val theme = context.theme

    val container = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        val srcLp = transparencySlider.layoutParams as? LinearLayout.LayoutParams
        layoutParams = if (srcLp != null) {
            LinearLayout.LayoutParams(srcLp)
        } else {
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                topMargin = TypedValue.applyDimension(
                    TypedValue.COMPLEX_UNIT_DIP, 17f, res.displayMetrics,
                ).toInt()
            }
        }
        setPaddingRelative(
            transparencySlider.paddingStart,
            transparencySlider.paddingTop,
            transparencySlider.paddingEnd,
            transparencySlider.paddingBottom,
        )
    }

    val titleView = TextView(context).apply {
        val srcLp = srcTitle?.layoutParams as? LinearLayout.LayoutParams
        layoutParams = if (srcLp != null) {
            LinearLayout.LayoutParams(srcLp)
        } else {
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
        }
        if (srcTitle != null) {
            setTextSize(TypedValue.COMPLEX_UNIT_PX, srcTitle.textSize)
            setTextColor(srcTitle.textColors)
            typeface = srcTitle.typeface
            gravity = srcTitle.gravity
            setPaddingRelative(
                srcTitle.paddingStart,
                srcTitle.paddingTop,
                srcTitle.paddingEnd,
                srcTitle.paddingBottom,
            )
        }
    }
    container.addView(titleView)

    val seekBar = createStyledFallbackSeekBar(context, transparencySeekBar, res, theme)
    container.addView(seekBar)
    Triple(container as View, titleView, seekBar)
}.getOrNull()

private fun createStyledFallbackSeekBar(
    context: Context,
    src: SeekBar?,
    res: android.content.res.Resources,
    theme: android.content.res.Resources.Theme?,
): SeekBar {
    val progressCopy = src?.progressDrawable?.constantState?.newDrawable(res, theme)?.mutate()
    val thumbCopy = src?.let { findThumbDrawable(it) }?.constantState?.newDrawable(res, theme)?.mutate()
    val instance: SeekBar = if (src != null && src.javaClass.name.startsWith("miuix.")) {
        runCatching {
            val sb = src.javaClass.getConstructor(Context::class.java).newInstance(context) as SeekBar
            // Clear miuix.SeekBar's mOvalDrawable (GradientDrawable) so setThumbScale won't cast a VectorDrawable thumb to LayerDrawable.
            for (field in sb.javaClass.declaredFields) {
                if (!Drawable::class.java.isAssignableFrom(field.type)) continue
                field.isAccessible = true
                val value = runCatching { field.get(sb) as? Drawable }.getOrNull()
                if (value is GradientDrawable && value !== progressCopy) {
                    runCatching { field.set(sb, null) }
                }
            }
            sb
        }.getOrElse { SeekBar(context) }
    } else {
        SeekBar(context)
    }
    val srcLp = src?.layoutParams as? LinearLayout.LayoutParams
    instance.layoutParams = if (srcLp != null) {
        LinearLayout.LayoutParams(srcLp)
    } else {
        LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        )
    }
    if (src != null) {
        instance.setPaddingRelative(src.paddingStart, src.paddingTop, src.paddingEnd, src.paddingBottom)
        instance.thumbOffset = src.thumbOffset
        instance.splitTrack = src.splitTrack
    }
    if (progressCopy != null) {
        instance.progressDrawable = progressCopy
    }
    if (thumbCopy != null) {
        instance.thumb = thumbCopy
        if (instance.javaClass.name.startsWith("miuix.")) {
            // Keep miuix mThumbDrawable populated while preventing AbsSeekBar double-draw.
            instance.thumb = null
        }
    }
    return instance
}

private fun findThumbDrawable(seekBar: SeekBar): Drawable? {
    seekBar.thumb?.let { return it }
    val progress = seekBar.progressDrawable
    var cls: Class<*>? = seekBar.javaClass
    while (cls != null && cls != SeekBar::class.java) {
        for (field in cls.declaredFields) {
            if (!Drawable::class.java.isAssignableFrom(field.type)) continue
            field.isAccessible = true
            val drawable = runCatching { field.get(seekBar) as? Drawable }.getOrNull() ?: continue
            if (drawable !== progress && drawable.javaClass.name.contains("Vector")) {
                return drawable
            }
        }
        cls = cls.superclass
    }
    cls = seekBar.javaClass
    while (cls != null && cls != SeekBar::class.java) {
        for (field in cls.declaredFields) {
            if (!Drawable::class.java.isAssignableFrom(field.type)) continue
            field.isAccessible = true
            val drawable = runCatching { field.get(seekBar) as? Drawable }.getOrNull() ?: continue
            if (drawable !== progress) return drawable
        }
        cls = cls.superclass
    }
    return null
}

private fun findFirstTextView(group: ViewGroup): TextView? {
    for (i in 0 until group.childCount) {
        val child = group.getChildAt(i)
        if (child is TextView) return child
        if (child is ViewGroup) findFirstTextView(child)?.let { return it }
    }
    return null
}

private fun findFirstSeekBar(group: ViewGroup): SeekBar? {
    for (i in 0 until group.childCount) {
        val child = group.getChildAt(i)
        if (child is SeekBar) return child
        if (child is ViewGroup) findFirstSeekBar(child)?.let { return it }
    }
    return null
}

internal fun readField(target: Any, name: String): Any? = runCatching {
    var cls: Class<*>? = target.javaClass
    while (cls != null && cls != Any::class.java) {
        val found = runCatching { cls.getDeclaredField(name).apply { isAccessible = true }.get(target) }.getOrNull()
        if (found != null) return found
        cls = cls.superclass
    }
    null
}.getOrNull()
