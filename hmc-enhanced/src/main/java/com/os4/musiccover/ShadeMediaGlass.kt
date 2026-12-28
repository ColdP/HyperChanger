package com.os4.musiccover

import android.content.Context
import android.view.View

internal object ShadeMediaGlass {
    private const val SYSTEM_UI = "com.android.systemui"
    // MediaViewGlassEffect on the pinned HyperOS 4.0.5.0 SystemUI.
    private val params = floatArrayOf(
        Float.fromBits(0x3f2b851f.toInt()), Float.fromBits(0x3e23d70a.toInt()), Float.fromBits(0x3db851ec.toInt()), Float.fromBits(0x00000000.toInt()),
        Float.fromBits(0x3e75c28f.toInt()), Float.fromBits(0x3fb33333.toInt()), Float.fromBits(0xbca3d70a.toInt()), Float.fromBits(0x3e99999a.toInt()),
        Float.fromBits(0x3f19999a.toInt()), Float.fromBits(0x3f800000.toInt()), Float.fromBits(0x3cf5c28f.toInt()), Float.fromBits(0x3f800000.toInt()),
        Float.fromBits(0x3f800000.toInt()), Float.fromBits(0x3f800000.toInt()), Float.fromBits(0x3dcccccd.toInt()), Float.fromBits(0x3e4ccccd.toInt()),
        Float.fromBits(0x3e99999a.toInt()), Float.fromBits(0x3f800000.toInt()), Float.fromBits(0x3f800000.toInt()), Float.fromBits(0x42900000.toInt()),
        Float.fromBits(0x40733333.toInt()), Float.fromBits(0x42a00000.toInt()), Float.fromBits(0x44480000.toInt()), Float.fromBits(0x3f99999a.toInt()),
        Float.fromBits(0x3f800000.toInt()), Float.fromBits(0xbecccccd.toInt()), Float.fromBits(0x3f19999a.toInt()), Float.fromBits(0xbf4ccccd.toInt()),
        Float.fromBits(0x3fb33333.toInt()), Float.fromBits(0x3f333333.toInt()), Float.fromBits(0x3f4ccccd.toInt()), Float.fromBits(0x3f933333.toInt()),
        Float.fromBits(0x40800000.toInt()), Float.fromBits(0x40000000.toInt()), Float.fromBits(0x00000000.toInt()), Float.fromBits(0x00000000.toInt()),
        Float.fromBits(0x00000000.toInt()), Float.fromBits(0x00000000.toInt()), Float.fromBits(0x00000000.toInt()), Float.fromBits(0x00000000.toInt()),
        Float.fromBits(0x00000000.toInt()), Float.fromBits(0x00000000.toInt())
    )

    fun apply(view: View, context: Context = view.context, expanded: Boolean = false) {
        val resources = context.resources
        val glass = Class.forName("com.miui.systemui.util.MiGlassCompat", false, context.classLoader)
        val int = Int::class.javaPrimitiveType!!
        fun id(type: String, name: String) =
            resources.getIdentifier(name, type, SYSTEM_UI).also { require(it != 0) { "$type/$name" } }
        val blend = intArrayOf(
            resources.getColor(id("color", "media_notification_element_blend_shade_color_1"), context.theme),
            resources.getInteger(id("integer", "media_notification_blend_mode_linear_light")),
            resources.getColor(id("color", "media_notification_element_blend_shade_color_2"), context.theme),
            resources.getInteger(id("integer", "media_notification_blend_mode_lab")),
            resources.getColor(id("color", "media_notification_element_blend_shade_color_3"), context.theme),
            resources.getInteger(id("integer", "media_notification_blend_mode_pure"))
        )
        val material = glass.getMethod("setMiViewMaterialTypeCompat", int, View::class.java)
        if (expanded) {
            // The plugin already owns the view blur mode and rounded outline. Apply the
            // Shade blend directly, without running the notification view setup on it.
            val blur = Class.forName("com.miui.systemui.util.MiBlurCompat", false, context.classLoader)
            blur.getMethod("setMiBackgroundBlendColors", View::class.java, IntArray::class.java, Float::class.javaPrimitiveType)
                .invoke(null, view, blend, 1f)
        } else {
            val util = Class.forName("com.android.systemui.statusbar.notification.utils.NotificationUtil", false, context.classLoader)
            val bool = Boolean::class.javaPrimitiveType!!
            view.background = context.getDrawable(id("drawable", "notification_heads_up_transparent_bg"))
            (view as? android.widget.ImageView)?.setImageDrawable(null)
            material.invoke(null, 0, view)
            util.getMethod("applyElementViewBlend", Context::class.java, View::class.java, bool, IntArray::class.java, bool)
                .invoke(null, context, view, false, blend, false)
        }
        material.invoke(null, 1, view)
        glass.getMethod("setMiGlassCompat", View::class.java, FloatArray::class.java).invoke(null, view, params.clone())
        if (!expanded) {
            val elementBlur = 0
            View::class.java.getMethod("setMiGlassBlurRadius", int, int).invoke(view, elementBlur, elementBlur)
        }
    }

}
