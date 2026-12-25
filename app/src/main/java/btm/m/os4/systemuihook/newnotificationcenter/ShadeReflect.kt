// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 btm_m
package btm.m.os4.systemuihook.newnotificationcenter

import android.app.Notification
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import android.view.View
import android.view.ViewGroup
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.util.Locale

/**
 * Lock-free [ClassValue] reflection hub for SystemUI notification views, injectors,
 * ambient state, stack algorithms, hosted clocks, dismiss controllers, and MIUI blur APIs.
 *
 * Eliminates dynamic method/field lookups, temporary wrapper allocations, and primitive boxing
 * on 120 Hz shade gestures and draw passes.
 */
internal object ShadeReflect {

    fun findMethod(type: Class<*>, name: String, vararg params: Class<*>): Method? {
        var cur: Class<*>? = type
        while (cur != null) {
            try {
                return cur.getDeclaredMethod(name, *params).apply { isAccessible = true }
            } catch (_: NoSuchMethodException) {
                cur = cur.superclass
            }
        }
        return null
    }

    fun findField(type: Class<*>, name: String): Field? {
        var cur: Class<*>? = type
        while (cur != null) {
            try {
                return cur.getDeclaredField(name).apply { isAccessible = true }
            } catch (_: NoSuchFieldException) {
                cur = cur.superclass
            }
        }
        return null
    }

    fun hasTypeSuffix(type: Class<*>, suffix: String): Boolean {
        var cur: Class<*>? = type
        while (cur != null) {
            if (cur.name.endsWith(suffix)) return true
            cur = cur.superclass
        }
        return false
    }

    class RowInfo(type: Class<*>) {
        val isExpandableRow: Boolean = hasTypeSuffix(type, ".ExpandableNotificationRow")
        val isMediaHeader: Boolean = hasTypeSuffix(type, ".MiuiMediaHeaderView")
        val isNotificationRow: Boolean = isExpandableRow || isMediaHeader
        val isShelf: Boolean = hasTypeSuffix(type, ".NotificationShelf")
        val isEmptyShade: Boolean = hasTypeSuffix(type, ".EmptyShadeView")
        val isPropertiesFrameLayout: Boolean = hasTypeSuffix(type, ".PropertiesFrameLayout")

        val getInjector: Method? = findMethod(type, "getInjector")
        val getViewState: Method? = findMethod(type, "getViewState")
        val getEntry: Method? = findMethod(type, "getEntry")
        val getAttachedChildren: Method? = findMethod(type, "getAttachedChildren")
        val getIntrinsicHeight: Method? = findMethod(type, "getIntrinsicHeight")
        val getActualHeight: Method? = findMethod(type, "getActualHeight")
        val setActualHeight: Method? = findMethod(type, "setActualHeight", Int::class.javaPrimitiveType!!, Boolean::class.javaPrimitiveType!!)
        val getBgRadius: Method? = findMethod(type, "getBgRadius")

        val getSuperTranslationX: Method? = findMethod(type, "getSuperTranslationX")
        val setSuperTranslationX: Method? = findMethod(type, "setSuperTranslationX", Float::class.javaPrimitiveType!!)
        val getSuperTranslationY: Method? = findMethod(type, "getSuperTranslationY")
        val setSuperTranslationY: Method? = findMethod(type, "setSuperTranslationY", Float::class.javaPrimitiveType!!)
        val getSuperTranslationZ: Method? = findMethod(type, "getSuperTranslationZ")
        val setSuperTranslationZ: Method? = findMethod(type, "setSuperTranslationZ", Float::class.javaPrimitiveType!!)
        val getSuperScaleX: Method? = findMethod(type, "getSuperScaleX")
        val setSuperScaleX: Method? = findMethod(type, "setSuperScaleX", Float::class.javaPrimitiveType!!)
        val getSuperScaleY: Method? = findMethod(type, "getSuperScaleY")
        val setSuperScaleY: Method? = findMethod(type, "setSuperScaleY", Float::class.javaPrimitiveType!!)
        val getSuperAlpha: Method? = findMethod(type, "getSuperAlpha")
        val setSuperAlpha: Method? = findMethod(type, "setSuperAlpha", Float::class.javaPrimitiveType!!)
        val getSuperTransitionAlpha: Method? = findMethod(type, "getSuperTransitionAlpha")
        val setSuperTransitionAlpha: Method? = findMethod(type, "setSuperTransitionAlpha", Float::class.javaPrimitiveType!!)

        val getExtTranslationY: Method? = findMethod(type, "getExtTranslationY")
        val getExtScaleX: Method? = findMethod(type, "getExtScaleX")
        val getExtScaleY: Method? = findMethod(type, "getExtScaleY")
        val getExtAlpha: Method? = findMethod(type, "getExtAlpha")

        val getClipTopAmount: Method? = findMethod(type, "getClipTopAmount")
        val setClipTopAmount: Method? = findMethod(type, "setClipTopAmount", Int::class.javaPrimitiveType!!)
        val getClipBottomAmount: Method? = findMethod(type, "getClipBottomAmount")
        val setClipBottomAmount: Method? = findMethod(type, "setClipBottomAmount", Int::class.javaPrimitiveType!!)
        val getExtClipBottomAmount: Method? = findMethod(type, "getExtClipBottomAmount")
        val setExtClipBottomAmount: Method? = findMethod(type, "setExtClipBottomAmount", Int::class.javaPrimitiveType!!)

        val isRemoved: Method? = findMethod(type, "isRemoved")
        val isHeadsUpState: Method? = findMethod(type, "isHeadsUpState")
        val isHeadsUp: Method? = findMethod(type, "isHeadsUp")
        val isPinned: Method? = findMethod(type, "isPinned")
        val isHeadsUpAnimatingAway: Method? = findMethod(type, "isHeadsUpAnimatingAway\$1")
        val isGroupParent: Method? = findMethod(type, "isGroupParent")
        val isChildInGroup: Method? = findMethod(type, "isChildInGroup")
        val setSystemExpanded: Method? = findMethod(type, "setSystemExpanded", Boolean::class.javaPrimitiveType!!)
        val scheduleUpdateProperties: Method? = findMethod(type, "scheduleUpdateProperties")
        val getMediaViewHolder: Method? = if (isMediaHeader) findMethod(type, "getMediaViewHolder") else null

        val mDismissed: Field? = findField(type, "mDismissed")
        val mIsSystemExpanded: Field? = findField(type, "mIsSystemExpanded")
        val mBgInjector: Field? = findField(type, "mNotificationBackgroundViewInjector")
        val mEmptyText: Field? = if (isEmptyShade) findField(type, "mEmptyText") else null
    }

    class InjectorInfo(type: Class<*>) {
        val isMediaInjector: Boolean = hasTypeSuffix(type, ".MiuiMediaHeaderViewInjector")
        val isFocusNotification: Method? = findMethod(type, "isFocusNotification")
        val getLegacyEntry: Method? = findMethod(type, "getLegacyEntry")
        val getBackgroundNormal: Method? = findMethod(type, "getBackgroundNormal")
        val ambientState: Field? = findField(type, "ambientState")
        val animator: Field? = findField(type, "animator")
        val stackingProgress: Field? = findField(type, "stackingProgress")
        val shouldHideDueToStacking: Field? = findField(type, "shouldHideDueToStacking")
        val dimForeground: Field? = findField(type, "dimForeground")
        val stackingInfoCalculator: Field? = findField(type, "stackingInfoCalculator")
        val extClipBottomAmount: Field? = findField(type, "extClipBottomAmount")
        val layoutIndex: Field? = findField(type, "layoutIndex")
    }

    class ViewStateInfo(type: Class<*>) {
        val mYTranslation: Field? = findField(type, "mYTranslation")
        val height: Field? = findField(type, "height")
        val gone: Field? = findField(type, "gone")
        val hidden: Field? = findField(type, "hidden")
        val mInjector: Field? = findField(type, "mInjector")
        val abortAnimation: Method? = findMethod(type, "abortAnimation", Int::class.javaPrimitiveType!!, View::class.java)
        val setYTranslation: Method? = findMethod(type, "setYTranslation", String::class.java, Float::class.javaPrimitiveType!!)
    }

    class StateInjectorInfo(type: Class<*>) {
        val folmeStateMap: Field? = findField(type, "folmeStateMap")
        val springYOffset: Field? = findField(type, "springYOffset")
    }

    class StackInfo(type: Class<*>) {
        val mStackScrollAlgorithm: Field? = findField(type, "mStackScrollAlgorithm")
        val mAmbientState: Field? = findField(type, "mAmbientState")
        val mController: Field? = findField(type, "mController")
        val mContentHeight: Field? = findField(type, "mContentHeight")
        val mBlurEffect: Field? = findField(type, "mBlurEffect")
        val mIsBeingDragged: Field? = findField(type, "mIsBeingDragged")
        val getTopPadding: Method? = findMethod(type, "getTopPadding")
        val getOwnScrollY: Method? = findMethod(type, "getOwnScrollY")
        val requestChildrenUpdate: Method? = findMethod(type, "requestChildrenUpdate")
        val drawChild: Method? = findMethod(
            type,
            "drawChild",
            Canvas::class.java,
            View::class.java,
            Long::class.javaPrimitiveType!!,
        )
        val getChildAtRawPosition: Method? = findMethod(
            type,
            "getChildAtRawPosition",
            Float::class.javaPrimitiveType!!,
            Float::class.javaPrimitiveType!!,
        )
        val clearNotifications: Method? = findMethod(
            type,
            "clearNotifications",
            Int::class.javaPrimitiveType!!,
            Boolean::class.javaPrimitiveType!!,
            Boolean::class.javaPrimitiveType!!,
        )
    }

    class AmbientInfo(type: Class<*>) {
        val isOnKeyguard: Method? = findMethod(type, "isOnKeyguard")
        val panelAppeared: Field? = findField(type, "panelAppeared")
        val panelVisible: Field? = findField(type, "panelVisible")
        val mShadeExpanded: Field? = findField(type, "mShadeExpanded")
        val mExpansionFraction: Field? = findField(type, "mExpansionFraction")
        val mExpansionChanging: Field? = findField(type, "mExpansionChanging")
        val mLayoutHeight: Field? = findField(type, "mLayoutHeight")
        val mStackHeight: Field? = findField(type, "mStackHeight")
        val mStackEndHeight: Field? = findField(type, "mStackEndHeight")
        val mStackY: Field? = findField(type, "mStackY")
        val mScrollY: Field? = findField(type, "mScrollY")
    }

    class StackControllerInfo(type: Class<*>) {
        val mNsslControllerInjector: Field? = findField(type, "mNsslControllerInjector")
    }

    class NsslInjectorInfo(type: Class<*>) {
        val stackingBottom: Field? = findField(type, "stackingBottom")
    }

    class AlgorithmInfo(type: Class<*>) {
        val getScrimTopPaddingOrZero: Method? = type.methods.firstOrNull {
            it.name == "getScrimTopPaddingOrZero" && it.parameterCount == 1
        }?.apply { isAccessible = true }
    }

    class StackingCalcInfo(type: Class<*>) {
        val stackingHeight1: Field? = findField(type, "stackingHeight1")
        val stackingHeight2: Field? = findField(type, "stackingHeight2")
    }

    class ClockContainerInfo(type: Class<*>) {
        val mMiuiClockController: Field? = findField(type, "mMiuiClockController")
        val mAnimationHelper: Field? = findField(type, "mAnimationHelper")
        val getClockBottom: Method? = findMethod(type, "getClockBottom")
        val getNotificationClockTop: Method? = findMethod(type, "getNotificationClockTop")
        val updateTime: Method? = findMethod(type, "updateTime")
        val notifStateChange: Method? = type.methods.firstOrNull {
            it.name == "notifStateChange" && it.parameterCount == 3
        }?.apply { isAccessible = true }
    }

    class ClockControllerInfo(type: Class<*>) {
        val mClockView: Field? = findField(type, "mClockView")
    }

    class ClockAnimHelperInfo(type: Class<*>) {
        val mClockAnima: Field? = findField(type, "mClockAnima")
    }

    class ClockFaceInfo(type: Class<*>) {
        val getNotificationClockTopView: Method? = findMethod(type, "getNotificationClockTopView")
        val getAnimationContainer: Method? = findMethod(type, "getAnimationContainer")
        val getMClockViewRect: Method? = findMethod(type, "getMClockViewRect")
        val getMHourView: Method? = findMethod(type, "getMHourView")
        val getMMinuteView: Method? = findMethod(type, "getMMinuteView")
        val getIClockView: Method? = type.methods.firstOrNull {
            it.name == "getIClockView" && it.parameterCount == 1
        }?.apply { isAccessible = true }
        val mCurrentDate: Field? = findField(type, "mCurrentDate")
        val mLunarCalendarInfo: Field? = findField(type, "mLunarCalendarInfo")
        val mOwnerInfo: Field? = findField(type, "mOwnerInfo")
    }

    class AllInOneClockAnimInfo(type: Class<*>) {
        val isAllInOne: Boolean = type.name == "com.android.keyguard.clock.animation.allinone.AllInOneClockAnimation"
        val keyguardClockNotifInteractor: Field? = if (isAllInOne) findField(type, "keyguardClockNotifInteractor") else null
        val updateLockScreenStyle: Method? = if (isAllInOne) {
            type.methods.firstOrNull { it.name == "updateLockScreenStyle" && it.parameterCount == 1 }?.apply { isAccessible = true }
        } else null
        val updateElementPosition: Method? = if (isAllInOne) {
            type.methods.firstOrNull { it.name == "updateElementPosition" && it.parameterCount == 1 }?.apply { isAccessible = true }
        } else null
    }

    class ClockNotifInteractorInfo(type: Class<*>) {
        val setNotifY: Method? = findMethod(type, "setNotifY", Float::class.javaPrimitiveType!!)
    }

    class DismissControllerInfo(type: Class<*>) {
        val dismissView: Field? = findField(type, "dismissView")
        val updateShow: Method? = findMethod(type, "updateShow")
        val updateAppearanceWithoutAnimation: Method? = findMethod(type, "updateAppearanceWithoutAnimation")
        val performAnimComplete: Method? = findMethod(type, "performAnimComplete")
    }

    class MediaHolderInfo(type: Class<*>) {
        val mediaBg: Field? = findField(type, "mediaBg")
    }

    class MaterialClassInfo(type: Class<*>) {
        val fullName: String = type.name
        val isPanel: Boolean = fullName == "com.android.systemui.shade.NotificationPanelView"
        val isDismiss: Boolean = fullName == "com.miui.systemui.widget.CircleAndTickAnimView"
        val isNotificationBg: Boolean = fullName.endsWith(".NotificationBackgroundView")
        val isMediaHeader: Boolean = fullName == "com.android.systemui.statusbar.notification.mediacontrol.MiuiMediaHeaderView"
        val isStack: Boolean = fullName.endsWith(".NotificationStackScrollLayout")
        val isGroupControl: Boolean
        val isGroupOwner: Boolean

        init {
            val lower = fullName.lowercase(Locale.ROOT)
            val simple = lower.substring(lower.lastIndexOf('.') + 1)
            isGroupControl = simple.contains("expandbutton") || simple.contains("collapsebutton")
            isGroupOwner = lower.contains("expandablenotificationrow") ||
                lower.contains("notificationchildrencontainer")
        }
    }

    private val ROW_CACHE = object : ClassValue<RowInfo>() {
        override fun computeValue(type: Class<*>): RowInfo = RowInfo(type)
    }
    private val INJECTOR_CACHE = object : ClassValue<InjectorInfo>() {
        override fun computeValue(type: Class<*>): InjectorInfo = InjectorInfo(type)
    }
    private val VIEW_STATE_CACHE = object : ClassValue<ViewStateInfo>() {
        override fun computeValue(type: Class<*>): ViewStateInfo = ViewStateInfo(type)
    }
    private val STATE_INJECTOR_CACHE = object : ClassValue<StateInjectorInfo>() {
        override fun computeValue(type: Class<*>): StateInjectorInfo = StateInjectorInfo(type)
    }
    private val STACK_CACHE = object : ClassValue<StackInfo>() {
        override fun computeValue(type: Class<*>): StackInfo = StackInfo(type)
    }
    private val AMBIENT_CACHE = object : ClassValue<AmbientInfo>() {
        override fun computeValue(type: Class<*>): AmbientInfo = AmbientInfo(type)
    }
    private val STACK_CTRL_CACHE = object : ClassValue<StackControllerInfo>() {
        override fun computeValue(type: Class<*>): StackControllerInfo = StackControllerInfo(type)
    }
    private val NSSL_INJ_CACHE = object : ClassValue<NsslInjectorInfo>() {
        override fun computeValue(type: Class<*>): NsslInjectorInfo = NsslInjectorInfo(type)
    }
    private val ALGO_CACHE = object : ClassValue<AlgorithmInfo>() {
        override fun computeValue(type: Class<*>): AlgorithmInfo = AlgorithmInfo(type)
    }
    private val STACKING_CALC_CACHE = object : ClassValue<StackingCalcInfo>() {
        override fun computeValue(type: Class<*>): StackingCalcInfo = StackingCalcInfo(type)
    }
    private val CLOCK_CONTAINER_CACHE = object : ClassValue<ClockContainerInfo>() {
        override fun computeValue(type: Class<*>): ClockContainerInfo = ClockContainerInfo(type)
    }
    private val CLOCK_CTRL_CACHE = object : ClassValue<ClockControllerInfo>() {
        override fun computeValue(type: Class<*>): ClockControllerInfo = ClockControllerInfo(type)
    }
    private val CLOCK_ANIM_HELPER_CACHE = object : ClassValue<ClockAnimHelperInfo>() {
        override fun computeValue(type: Class<*>): ClockAnimHelperInfo = ClockAnimHelperInfo(type)
    }
    private val CLOCK_FACE_CACHE = object : ClassValue<ClockFaceInfo>() {
        override fun computeValue(type: Class<*>): ClockFaceInfo = ClockFaceInfo(type)
    }
    private val ALLINONE_ANIM_CACHE = object : ClassValue<AllInOneClockAnimInfo>() {
        override fun computeValue(type: Class<*>): AllInOneClockAnimInfo = AllInOneClockAnimInfo(type)
    }
    private val CLOCK_NOTIF_INTERACTOR_CACHE = object : ClassValue<ClockNotifInteractorInfo>() {
        override fun computeValue(type: Class<*>): ClockNotifInteractorInfo = ClockNotifInteractorInfo(type)
    }
    private val DISMISS_CTRL_CACHE = object : ClassValue<DismissControllerInfo>() {
        override fun computeValue(type: Class<*>): DismissControllerInfo = DismissControllerInfo(type)
    }
    private val MEDIA_HOLDER_CACHE = object : ClassValue<MediaHolderInfo>() {
        override fun computeValue(type: Class<*>): MediaHolderInfo = MediaHolderInfo(type)
    }
    private val MATERIAL_CACHE = object : ClassValue<MaterialClassInfo>() {
        override fun computeValue(type: Class<*>): MaterialClassInfo = MaterialClassInfo(type)
    }

    val viewListenerInfoField: Field? = findField(View::class.java, "mListenerInfo")
    @Volatile private var listenerOnClickField: Field? = null

    fun viewOnClickListener(view: View): View.OnClickListener? {
        return try {
            val info = viewListenerInfoField?.get(view) ?: return null
            val f = listenerOnClickField ?: findField(info.javaClass, "mOnClickListener").also {
                listenerOnClickField = it
            }
            f?.get(info) as? View.OnClickListener
        } catch (_: Throwable) {
            null
        }
    }

    val disableContainBelowMethod: Method? = findMethod(
        View::class.java,
        "disableMiBackgroundContainBelow",
        Boolean::class.javaPrimitiveType!!,
    )

    fun row(view: View): RowInfo = ROW_CACHE.get(view.javaClass)
    fun injector(obj: Any): InjectorInfo = INJECTOR_CACHE.get(obj.javaClass)
    fun viewState(obj: Any): ViewStateInfo = VIEW_STATE_CACHE.get(obj.javaClass)
    fun stateInjector(obj: Any): StateInjectorInfo = STATE_INJECTOR_CACHE.get(obj.javaClass)
    fun stack(view: View): StackInfo = STACK_CACHE.get(view.javaClass)
    fun ambient(obj: Any): AmbientInfo = AMBIENT_CACHE.get(obj.javaClass)
    fun stackController(obj: Any): StackControllerInfo = STACK_CTRL_CACHE.get(obj.javaClass)
    fun nsslInjector(obj: Any): NsslInjectorInfo = NSSL_INJ_CACHE.get(obj.javaClass)
    fun algorithm(obj: Any): AlgorithmInfo = ALGO_CACHE.get(obj.javaClass)
    fun stackingCalc(obj: Any): StackingCalcInfo = STACKING_CALC_CACHE.get(obj.javaClass)
    fun clockContainer(view: View): ClockContainerInfo = CLOCK_CONTAINER_CACHE.get(view.javaClass)
    fun clockController(obj: Any): ClockControllerInfo = CLOCK_CTRL_CACHE.get(obj.javaClass)
    fun clockAnimHelper(obj: Any): ClockAnimHelperInfo = CLOCK_ANIM_HELPER_CACHE.get(obj.javaClass)
    fun clockFace(obj: Any): ClockFaceInfo = CLOCK_FACE_CACHE.get(obj.javaClass)
    fun allInOneClockAnim(obj: Any): AllInOneClockAnimInfo = ALLINONE_ANIM_CACHE.get(obj.javaClass)
    fun clockNotifInteractor(obj: Any): ClockNotifInteractorInfo = CLOCK_NOTIF_INTERACTOR_CACHE.get(obj.javaClass)
    fun dismissController(obj: Any): DismissControllerInfo = DISMISS_CTRL_CACHE.get(obj.javaClass)
    fun mediaHolder(obj: Any): MediaHolderInfo = MEDIA_HOLDER_CACHE.get(obj.javaClass)
    fun material(view: View): MaterialClassInfo = MATERIAL_CACHE.get(view.javaClass)

    fun invokeFloat(method: Method?, target: Any, fallback: Float = 0f): Float {
        if (method == null) return fallback
        return try {
            (method.invoke(target) as? Number)?.toFloat() ?: fallback
        } catch (_: Throwable) {
            fallback
        }
    }

    fun invokeInt(method: Method?, target: Any, fallback: Int = 0): Int {
        if (method == null) return fallback
        return try {
            (method.invoke(target) as? Number)?.toInt() ?: fallback
        } catch (_: Throwable) {
            fallback
        }
    }

    fun invokeBool(method: Method?, target: Any): Boolean {
        if (method == null) return false
        return try {
            method.invoke(target) == true
        } catch (_: Throwable) {
            false
        }
    }

    fun readFloat(field: Field?, target: Any, fallback: Float = 0f): Float {
        if (field == null) return fallback
        return try {
            if (field.type == Float::class.javaPrimitiveType) field.getFloat(target)
            else (field.get(target) as? Number)?.toFloat() ?: fallback
        } catch (_: Throwable) {
            fallback
        }
    }

    fun writeFloat(field: Field?, target: Any, value: Float) {
        if (field == null) return
        try {
            if (field.type == Float::class.javaPrimitiveType) field.setFloat(target, value)
            else field.set(target, value)
        } catch (_: Throwable) {}
    }

    fun readInt(field: Field?, target: Any, fallback: Int = 0): Int {
        if (field == null) return fallback
        return try {
            if (field.type == Int::class.javaPrimitiveType) field.getInt(target)
            else (field.get(target) as? Number)?.toInt() ?: fallback
        } catch (_: Throwable) {
            fallback
        }
    }

    fun writeInt(field: Field?, target: Any, value: Int) {
        if (field == null) return
        try {
            if (field.type == Int::class.javaPrimitiveType) field.setInt(target, value)
            else field.set(target, value)
        } catch (_: Throwable) {}
    }

    fun readBool(field: Field?, target: Any): Boolean {
        if (field == null) return false
        return try {
            if (field.type == Boolean::class.javaPrimitiveType) field.getBoolean(target)
            else field.get(target) == true
        } catch (_: Throwable) {
            false
        }
    }

    fun writeBool(field: Field?, target: Any, value: Boolean) {
        if (field == null) return
        try {
            if (field.type == Boolean::class.javaPrimitiveType) field.setBoolean(target, value)
            else field.set(target, value)
        } catch (_: Throwable) {}
    }

    /** Zero-reflection super translation X for HyperOS PropertiesFrameLayout rows. */
    fun superTranslationX(view: View, info: RowInfo): Float =
        if (info.isPropertiesFrameLayout) view.x - view.left else invokeFloat(info.getSuperTranslationX, view)

    /** Zero-reflection super translation Y for HyperOS PropertiesFrameLayout rows. */
    fun superTranslationY(view: View, info: RowInfo): Float =
        if (info.isPropertiesFrameLayout) view.y - view.top else invokeFloat(info.getSuperTranslationY, view)

    /** Zero-reflection super translation Z for HyperOS PropertiesFrameLayout rows. */
    fun superTranslationZ(view: View, info: RowInfo): Float =
        if (info.isPropertiesFrameLayout) view.z - view.elevation else invokeFloat(info.getSuperTranslationZ, view)

    // Cached entry/SBN field & method lookup for fast focus/media detection.
    private val ENTRY_SBN_FIELD = object : ClassValue<Field?>() {
        override fun computeValue(type: Class<*>): Field? = findField(type, "mSbn")
    }
    private val ENTRY_SBN_METHOD = object : ClassValue<Method?>() {
        override fun computeValue(type: Class<*>): Method? = findMethod(type, "getSbn")
    }
    private val SBN_FOCUS_FIELD = object : ClassValue<Field?>() {
        override fun computeValue(type: Class<*>): Field? = findField(type, "mIsFocusNotification")
    }
    private val SBN_MEDIA_FIELD = object : ClassValue<Field?>() {
        override fun computeValue(type: Class<*>): Field? = findField(type, "isMediaNotification")
    }
    private val SBN_NOTIF_METHOD = object : ClassValue<Method?>() {
        override fun computeValue(type: Class<*>): Method? = findMethod(type, "getNotification")
    }
    private val NOTIF_IS_MEDIA: Method? = findMethod(Notification::class.java, "isMediaNotification")

    fun computeIsFocusOrMedia(view: View?): Boolean {
        if (view == null) return false
        val info = row(view)
        if (info.isMediaHeader) return true
        val inj = try { info.getInjector?.invoke(view) } catch (_: Throwable) { null }
        val injInfo = if (inj != null) injector(inj) else null
        if (injInfo != null) {
            if (injInfo.isMediaInjector) return true
            if (invokeBool(injInfo.isFocusNotification, inj!!)) return true
        }
        var entry: Any? = if (inj != null && injInfo != null) {
            try { injInfo.getLegacyEntry?.invoke(inj) } catch (_: Throwable) { null }
        } else null
        if (entry == null) {
            entry = try { info.getEntry?.invoke(view) } catch (_: Throwable) { null }
        }
        if (entry == null) return false
        val sbn: Any? = try {
            ENTRY_SBN_FIELD.get(entry.javaClass)?.get(entry)
                ?: ENTRY_SBN_METHOD.get(entry.javaClass)?.invoke(entry)
        } catch (_: Throwable) { null }
        if (sbn == null) return false
        if (readBool(SBN_FOCUS_FIELD.get(sbn.javaClass), sbn)) return true
        if (readBool(SBN_MEDIA_FIELD.get(sbn.javaClass), sbn)) return true
        val raw = try { SBN_NOTIF_METHOD.get(sbn.javaClass)?.invoke(sbn) } catch (_: Throwable) { null }
        if (raw is Notification) {
            if (invokeBool(NOTIF_IS_MEDIA, raw)) return true
            return (raw.extras != null && raw.extras.containsKey("android.mediaSession")) ||
                Notification.CATEGORY_TRANSPORT == raw.category
        }
        return false
    }

    fun dimDrawable(injectorObj: Any?): Drawable? {
        if (injectorObj == null) return null
        return try {
            injector(injectorObj).dimForeground?.get(injectorObj) as? Drawable
        } catch (_: Throwable) {
            null
        }
    }

    fun isDirectOrNestedChild(view: View, ancestor: ViewGroup): Boolean {
        if (view.parent === ancestor) return true
        var p = view.parent
        while (p is View) {
            if (p === ancestor) return true
            p = p.parent
        }
        return false
    }
}
