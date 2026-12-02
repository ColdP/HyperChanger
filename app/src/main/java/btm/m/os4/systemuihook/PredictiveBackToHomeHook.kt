// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.os4.systemuihook

import android.content.SharedPreferences
import android.graphics.Rect
import android.os.Binder
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.IInterface
import android.os.Parcel
import android.os.Parcelable
import android.os.SystemClock
import android.util.Log
import android.view.SurfaceControl
import io.github.libxposed.api.XposedInterface.ExceptionMode
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.max

/**
 * Restores Android's Predictive Back-to-Home animation (`BackNavigationInfo.TYPE_RETURN_TO_HOME`)
 * inside `system_server`.
 *
 * Static evidence (`launcher-8.01.02.9239/libapp_launcher.so` & `services-17`):
 * - `com.miui.home` (`GestureInputBackHelper::on_back_start` @ 0x74b87c) passes a
 *   `NoOpBackAnimationRunner` (`0x7b1fbc`) to `ActivityTaskManager.startBackNavigation` and never
 *   invokes `startPredictiveBackAnimation()`.
 * - `GestureStubViewWindow::handle_back_gesture` (`0x729584`) already forwards live
 *   `BackMotionEvent` progress, commit, and cancel events to
 *   `BackNavigationInfo.getOnBackInvokedCallback()`.
 *
 * By intercepting `BackNavigationController.startBackNavigation` inside `system_server` when
 * `TYPE_RETURN_TO_HOME` is active (and a non-null `IOnBackInvokedCallback` is returned), this hook:
 * 1. Supplies a real `BackAnimationAdapter` declaring `TYPE_RETURN_TO_HOME` support.
 * 2. Triggers `BackNavigationController.startPredictiveBackAnimation()` so WM prepares the closing
 *    app task leash and reveals Home + wallpaper behind it.
 * 3. Proxies `IOnBackInvokedCallback` to transform the closing task leash in real time with
 *    Android's stock shrink/shift/rounded-corner predictive preview, plus smooth cancel/commit
 *    settlement and transition cleanup.
 */
internal object PredictiveBackToHomeHook {
    private const val TAG = "HyperChangerPredBack"
    private const val TYPE_RETURN_TO_HOME = 1
    private const val MODE_OPENING = 0
    private const val MODE_CLOSING = 1
    private const val DESCRIPTOR_BACK_RUNNER = "android.window.IBackAnimationRunner"
    private const val DESCRIPTOR_BACK_CALLBACK = "android.window.IOnBackInvokedCallback"
    private const val WATCHDOG_TIMEOUT_MS = 12_000L

    private val installed = AtomicBoolean(false)
    @Volatile private var enabled = false
    @Volatile private var prefListener: SharedPreferences.OnSharedPreferenceChangeListener? = null
    private val activeSession = AtomicReference<BackToHomeSession?>(null)

    private val animThread by lazy {
        HandlerThread("HyperChangerPredBackAnim").apply { start() }
    }
    private val animHandler by lazy { Handler(animThread.looper) }

    private class FrameworkApi(loader: ClassLoader) {
        val backNavControllerClass: Class<*> = loader.loadClass("com.android.server.wm.BackNavigationController")
        val backNavInfoClass: Class<*> = loader.loadClass("android.window.BackNavigationInfo")
        val backAdapterClass: Class<*> = loader.loadClass("android.window.BackAnimationAdapter")
        val backRunnerClass: Class<*> = loader.loadClass("android.window.IBackAnimationRunner")
        val backRunnerStubClass: Class<*> = loader.loadClass("android.window.IBackAnimationRunner\$Stub")
        val backCallbackClass: Class<*> = loader.loadClass("android.window.IOnBackInvokedCallback")
        val backCallbackStubClass: Class<*> = loader.loadClass("android.window.IOnBackInvokedCallback\$Stub")
        val backFinishedStubClass: Class<*> = loader.loadClass("android.window.IBackAnimationFinishedCallback\$Stub")
        val backMotionEventClass: Class<*> = loader.loadClass("android.window.BackMotionEvent")
        val remoteTargetClass: Class<*> = loader.loadClass("android.view.RemoteAnimationTarget")

        val startBackNavigationMethod: Method = backNavControllerClass.getDeclaredMethod(
            "startBackNavigation",
            Class.forName("android.os.RemoteCallback", false, loader),
            backAdapterClass,
        ).apply { isAccessible = true }

        val startPredictiveBackMethod: Method? = runCatching {
            backNavControllerClass.getDeclaredMethod("startPredictiveBackAnimation").apply { isAccessible = true }
        }.getOrNull()

        val clearBackAnimationsMethod: Method? = runCatching {
            backNavControllerClass.getDeclaredMethod("clearBackAnimations", Boolean::class.javaPrimitiveType)
                .apply { isAccessible = true }
        }.getOrNull()

        val wmsField: Field? = runCatching {
            backNavControllerClass.getDeclaredField("mWindowManagerService").apply { isAccessible = true }
        }.getOrNull()

        val adapterCtor = backAdapterClass.getConstructor(backRunnerClass)
        val adapterGetRunner: Method = backAdapterClass.getMethod("getRunner")
        val adapterUpdateSupported: Method = backAdapterClass.getMethod("updateSupportedAnimators", ArrayList::class.java)
        val adapterSupportedField: Field? = runCatching {
            backAdapterClass.getDeclaredField("mSupportedAnimators").apply { isAccessible = true }
        }.getOrNull()
        val adapterDisplayIdField: Field? = runCatching {
            backAdapterClass.getField("mOriginDisplayId")
        }.getOrNull()

        val infoGetType: Method = backNavInfoClass.getMethod("getType")
        val infoGetCallback: Method = backNavInfoClass.getMethod("getOnBackInvokedCallback")
        val infoIsPrepareRemote: Method = backNavInfoClass.getMethod("isPrepareRemoteAnimation")
        val infoCallbackField: Field = backNavInfoClass.getDeclaredField("mOnBackInvokedCallback").apply {
            isAccessible = true
        }

        val runnerAsInterface: Method = backRunnerStubClass.getMethod("asInterface", IBinder::class.java)
        val callbackAsInterface: Method = backCallbackStubClass.getMethod("asInterface", IBinder::class.java)
        val finishedAsInterface: Method = backFinishedStubClass.getMethod("asInterface", IBinder::class.java)

        val finishedOnAnimationFinished: Method? = runCatching {
            loader.loadClass("android.window.IBackAnimationFinishedCallback")
                .getMethod("onAnimationFinished", Boolean::class.javaPrimitiveType)
        }.getOrNull()

        val txRunnerOnAnimationCancelled: Int = readStaticInt(backRunnerStubClass, "TRANSACTION_onAnimationCancelled", 2)
        val txRunnerOnAnimationStart: Int = readStaticInt(backRunnerStubClass, "TRANSACTION_onAnimationStart", 3)

        val txCbOnBackStarted: Int = readStaticInt(backCallbackStubClass, "TRANSACTION_onBackStarted", 1)
        val txCbOnBackProgressed: Int = readStaticInt(backCallbackStubClass, "TRANSACTION_onBackProgressed", 2)
        val txCbOnBackCancelled: Int = readStaticInt(backCallbackStubClass, "TRANSACTION_onBackCancelled", 3)
        val txCbOnBackInvoked: Int = readStaticInt(backCallbackStubClass, "TRANSACTION_onBackInvoked", 4)
        val txCbSetTriggerBack: Int = readStaticInt(backCallbackStubClass, "TRANSACTION_setTriggerBack", 5)
        val txCbSetHandoffHandler: Int = readStaticInt(backCallbackStubClass, "TRANSACTION_setHandoffHandler", 6)

        @Suppress("UNCHECKED_CAST")
        val remoteTargetCreator: Parcelable.Creator<Any> =
            remoteTargetClass.getField("CREATOR").get(null) as Parcelable.Creator<Any>

        @Suppress("UNCHECKED_CAST")
        val backMotionEventCreator: Parcelable.Creator<Any> =
            backMotionEventClass.getField("CREATOR").get(null) as Parcelable.Creator<Any>

        val targetModeField: Field = remoteTargetClass.getField("mode")
        val targetLeashField: Field = remoteTargetClass.getField("leash")
        val targetScreenBoundsField: Field? = runCatching { remoteTargetClass.getField("screenSpaceBounds") }.getOrNull()
        val targetLocalBoundsField: Field? = runCatching { remoteTargetClass.getField("localBounds") }.getOrNull()

        val eventGetTouchX: Method = backMotionEventClass.getMethod("getTouchX")
        val eventGetTouchY: Method = backMotionEventClass.getMethod("getTouchY")
        val eventGetProgress: Method = backMotionEventClass.getMethod("getProgress")
        val eventGetSwipeEdge: Method = backMotionEventClass.getMethod("getSwipeEdge")

        val cbOnBackStarted: Method = backCallbackClass.getMethod("onBackStarted", backMotionEventClass)
        val cbOnBackProgressed: Method = backCallbackClass.getMethod("onBackProgressed", backMotionEventClass)
        val cbOnBackCancelled: Method = backCallbackClass.getMethod("onBackCancelled")
        val cbOnBackInvoked: Method = backCallbackClass.getMethod("onBackInvoked")
        val cbSetTriggerBack: Method? = runCatching {
            backCallbackClass.getMethod("setTriggerBack", Boolean::class.javaPrimitiveType)
        }.getOrNull()
        val cbSetHandoffHandler: Method? = runCatching {
            val cls = loader.loadClass("android.window.IBackAnimationHandoffHandler")
            backCallbackClass.getMethod("setHandoffHandler", cls)
        }.getOrNull()

        val runnerOnAnimationCancelled: Method = backRunnerClass.getMethod("onAnimationCancelled")
        val runnerOnAnimationStart: Method? = runCatching {
            backRunnerClass.methods.firstOrNull { it.name == "onAnimationStart" && it.parameterCount == 3 }
        }.getOrNull()

        val txSetMatrixMethod: Method = SurfaceControl.Transaction::class.java.getMethod(
            "setMatrix",
            SurfaceControl::class.java,
            Float::class.javaPrimitiveType,
            Float::class.javaPrimitiveType,
            Float::class.javaPrimitiveType,
            Float::class.javaPrimitiveType,
        )
        val txSetCornerRadiusMethod: Method = SurfaceControl.Transaction::class.java.getMethod(
            "setCornerRadius",
            SurfaceControl::class.java,
            Float::class.javaPrimitiveType,
        )

        private fun readStaticInt(cls: Class<*>, fieldName: String, fallback: Int): Int = runCatching {
            cls.getDeclaredField(fieldName).apply { isAccessible = true }.getInt(null)
        }.getOrDefault(fallback)
    }

    fun install(module: HyperSystemUiModule, loader: ClassLoader, prefs: SharedPreferences) {
        enabled = readHomeLaunchAnimationSettings(prefs).predictiveBackToHome
        if (prefListener == null) {
            val listener = SharedPreferences.OnSharedPreferenceChangeListener { shared, key ->
                if (key == null || key == KEY_HOME_PREDICTIVE_BACK_TO_HOME) {
                    enabled = readHomeLaunchAnimationSettings(shared).predictiveBackToHome
                }
            }
            prefs.registerOnSharedPreferenceChangeListener(listener)
            prefListener = listener
        }
        if (!installed.compareAndSet(false, true)) return

        val api = runCatching { FrameworkApi(loader) }.onFailure { error ->
            installed.set(false)
            HookModuleLogger.log(module, Log.WARN, TAG, "Could not resolve predictive back framework APIs", error)
        }.getOrNull() ?: return

        if (api.startPredictiveBackMethod == null) {
            installed.set(false)
            HookModuleLogger.log(module, Log.WARN, TAG, "BackNavigationController.startPredictiveBackAnimation not found")
            return
        }

        module.installHook(api.startBackNavigationMethod)
            .setExceptionMode(ExceptionMode.PROTECTIVE)
            .setId("hyperchanger:predictive-back-to-home")
            .intercept { chain ->
                if (!enabled || !ModuleSafetyRuntime.allows(SafetySection.FRAMEWORK)) {
                    return@intercept chain.proceed()
                }
                val controller = chain.thisObject ?: return@intercept chain.proceed()
                val observer = chain.getArg(0)
                val origAdapter = chain.getArg(1) ?: return@intercept chain.proceed()

                val origRunner = runCatching { api.adapterGetRunner.invoke(origAdapter) }.getOrNull()
                val session = BackToHomeSession(api, controller, origRunner)
                val wrappedAdapter = runCatching {
                    val runnerInterface = api.runnerAsInterface.invoke(null, session.runnerBinder)
                    val newAdapter = api.adapterCtor.newInstance(runnerInterface)
                    api.adapterDisplayIdField?.let { f ->
                        f.setInt(newAdapter, f.getInt(origAdapter))
                    }
                    val supported = ArrayList<Int>()
                    val origSupported = api.adapterSupportedField?.get(origAdapter) as? IntArray
                    origSupported?.forEach { supported.add(it) }
                    if (!supported.contains(TYPE_RETURN_TO_HOME)) {
                        supported.add(TYPE_RETURN_TO_HOME)
                    }
                    api.adapterUpdateSupported.invoke(newAdapter, supported)
                    newAdapter
                }.getOrNull() ?: return@intercept chain.proceed()

                val info = chain.proceed(arrayOf(observer, wrappedAdapter)) ?: return@intercept null
                val backType = runCatching { api.infoGetType.invoke(info) as? Int }.getOrNull() ?: -1
                val origCb = runCatching { api.infoGetCallback.invoke(info) }.getOrNull()
                val prepareRemote = runCatching { api.infoIsPrepareRemote.invoke(info) as? Boolean }.getOrNull() ?: false

                if (backType != TYPE_RETURN_TO_HOME || origCb == null || !prepareRemote) {
                    session.markPassthrough()
                    return@intercept info
                }

                // Cancel any leftover session cleanly before taking ownership of this gesture.
                activeSession.getAndSet(session)?.abort("superseded")
                session.attachOriginalCallback(origCb)

                val proxyCb = runCatching { api.callbackAsInterface.invoke(null, session.callbackBinder) }.getOrNull()
                if (proxyCb == null) {
                    session.markPassthrough()
                    activeSession.compareAndSet(session, null)
                    return@intercept info
                }

                runCatching { api.infoCallbackField.set(info, proxyCb) }.onFailure {
                    session.markPassthrough()
                    activeSession.compareAndSet(session, null)
                    return@intercept info
                }

                val started = runCatching { api.startPredictiveBackMethod.invoke(controller) as? Boolean }.getOrDefault(false)
                if (started != true) {
                    runCatching { api.infoCallbackField.set(info, origCb) }
                    session.markPassthrough()
                    activeSession.compareAndSet(session, null)
                    return@intercept info
                }

                session.armWatchdog()
                info
            }

        HookModuleLogger.log(module, Log.INFO, TAG, "Installed Android predictive back-to-home framework hook")
    }

    private class BackToHomeSession(
        private val api: FrameworkApi,
        private val controller: Any,
        private val origRunner: Any?,
    ) {
        private val lock = Any()
        @Volatile private var passthrough = false
        @Volatile private var finished = false
        @Volatile private var origCallback: Any? = null

        private var closingLeash: SurfaceControl? = null
        private var openingLeash: SurfaceControl? = null
        private var boundsWidth = 1080f
        private var boundsHeight = 2400f
        private var prepareOpenToken: IBinder? = null
        private var finishedCallback: Any? = null

        private var startY = 0f
        private var startRecorded = false
        private var lastProgress = 0f
        private var lastTouchY = 0f
        private var lastSwipeEdge = 0
        private var lastScale = 1f
        private var lastPosX = 0f
        private var lastPosY = 0f
        private var lastCorner = 0f

        private val watchdog = Runnable { abort("watchdog") }

        fun markPassthrough() {
            passthrough = true
        }

        fun attachOriginalCallback(cb: Any) {
            origCallback = cb
        }

        fun armWatchdog() {
            animHandler.postDelayed(watchdog, WATCHDOG_TIMEOUT_MS)
        }

        val runnerBinder: Binder = object : Binder() {
            override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
                if (code == INTERFACE_TRANSACTION) {
                    reply?.writeString(DESCRIPTOR_BACK_RUNNER)
                    return true
                }
                if (code == api.txRunnerOnAnimationCancelled) {
                    data.enforceInterface(DESCRIPTOR_BACK_RUNNER)
                    if (passthrough) {
                        runCatching { origRunner?.let { api.runnerOnAnimationCancelled.invoke(it) } }
                    } else {
                        abort("runner-cancelled")
                    }
                    return true
                }
                if (code == api.txRunnerOnAnimationStart) {
                    data.enforceInterface(DESCRIPTOR_BACK_RUNNER)
                    val targets = data.createTypedArray(api.remoteTargetCreator)
                    val openToken = data.readStrongBinder()
                    val finishedBinder = data.readStrongBinder()
                    val finishedIface = finishedBinder?.let {
                        runCatching { api.finishedAsInterface.invoke(null, it) }.getOrNull()
                    }
                    if (passthrough) {
                        runCatching {
                            if (origRunner != null && api.runnerOnAnimationStart != null) {
                                val typedArray = java.lang.reflect.Array.newInstance(
                                    api.remoteTargetClass,
                                    targets?.size ?: 0,
                                )
                                targets?.forEachIndexed { i, item ->
                                    java.lang.reflect.Array.set(typedArray, i, item)
                                }
                                api.runnerOnAnimationStart.invoke(origRunner, typedArray, openToken, finishedIface)
                            }
                        }
                    } else {
                        onAnimationStart(targets, openToken, finishedIface)
                    }
                    return true
                }
                return super.onTransact(code, data, reply, flags)
            }
        }

        val callbackBinder: Binder = object : Binder() {
            override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
                if (code == INTERFACE_TRANSACTION) {
                    reply?.writeString(DESCRIPTOR_BACK_CALLBACK)
                    return true
                }
                when (code) {
                    api.txCbOnBackStarted -> {
                        data.enforceInterface(DESCRIPTOR_BACK_CALLBACK)
                        val event = data.readTypedObject(api.backMotionEventCreator)
                        if (event != null) onBackStarted(event)
                        return true
                    }
                    api.txCbOnBackProgressed -> {
                        data.enforceInterface(DESCRIPTOR_BACK_CALLBACK)
                        val event = data.readTypedObject(api.backMotionEventCreator)
                        if (event != null) onBackProgressed(event)
                        return true
                    }
                    api.txCbOnBackCancelled -> {
                        data.enforceInterface(DESCRIPTOR_BACK_CALLBACK)
                        onBackCancelled()
                        return true
                    }
                    api.txCbOnBackInvoked -> {
                        data.enforceInterface(DESCRIPTOR_BACK_CALLBACK)
                        onBackInvoked()
                        return true
                    }
                    api.txCbSetTriggerBack -> {
                        data.enforceInterface(DESCRIPTOR_BACK_CALLBACK)
                        val trigger = data.readBoolean()
                        runCatching { origCallback?.let { api.cbSetTriggerBack?.invoke(it, trigger) } }
                        return true
                    }
                    api.txCbSetHandoffHandler -> {
                        data.enforceInterface(DESCRIPTOR_BACK_CALLBACK)
                        val binder = data.readStrongBinder()
                        runCatching {
                            val cb = origCallback ?: return@runCatching
                            val method = api.cbSetHandoffHandler ?: return@runCatching
                            val stub = method.parameterTypes[0].classLoader
                                ?.loadClass("android.window.IBackAnimationHandoffHandler\$Stub")
                            val iface = binder?.let { stub?.getMethod("asInterface", IBinder::class.java)?.invoke(null, it) }
                            method.invoke(cb, iface)
                        }
                        return true
                    }
                }
                return super.onTransact(code, data, reply, flags)
            }
        }

        private fun onAnimationStart(targets: Array<Any?>?, openToken: IBinder?, finishedCb: Any?) {
            synchronized(lock) {
                if (finished) {
                    notifyFinishedLocked(false, finishedCb, openToken)
                    return
                }
                prepareOpenToken = openToken
                finishedCallback = finishedCb
                targets?.forEach { target ->
                    if (target == null) return@forEach
                    val mode = runCatching { api.targetModeField.getInt(target) }.getOrDefault(-1)
                    val leash = runCatching { api.targetLeashField.get(target) as? SurfaceControl }.getOrNull()
                    if (mode == MODE_CLOSING && leash != null && leash.isValid) {
                        closingLeash = leash
                        val rect = runCatching {
                            (api.targetScreenBoundsField?.get(target) as? Rect)?.takeIf { !it.isEmpty }
                                ?: (api.targetLocalBoundsField?.get(target) as? Rect)?.takeIf { !it.isEmpty }
                        }.getOrNull()
                        if (rect != null) {
                            boundsWidth = max(1f, rect.width().toFloat())
                            boundsHeight = max(1f, rect.height().toFloat())
                        }
                    } else if (mode == MODE_OPENING && leash != null && leash.isValid) {
                        openingLeash = leash
                        runCatching {
                            SurfaceControl.Transaction().use { tx ->
                                tx.setAlpha(leash, 1f)
                                tx.setVisibility(leash, true)
                                tx.apply()
                            }
                        }
                    }
                }
                if (lastProgress > 0.001f) {
                    applyProgressLocked(lastProgress, lastTouchY, lastSwipeEdge)
                }
            }
        }

        private fun onBackStarted(event: Any) {
            val touchY = runCatching { api.eventGetTouchY.invoke(event) as Float }.getOrDefault(0f)
            val edge = runCatching { api.eventGetSwipeEdge.invoke(event) as Int }.getOrDefault(0)
            synchronized(lock) {
                startY = touchY
                lastTouchY = touchY
                lastSwipeEdge = edge
                startRecorded = true
            }
            runCatching { origCallback?.let { api.cbOnBackStarted.invoke(it, event) } }
        }

        private fun onBackProgressed(event: Any) {
            val progress = (runCatching { api.eventGetProgress.invoke(event) as Float }.getOrDefault(0f)).coerceIn(0f, 1f)
            val touchY = runCatching { api.eventGetTouchY.invoke(event) as Float }.getOrDefault(0f)
            val edge = runCatching { api.eventGetSwipeEdge.invoke(event) as Int }.getOrDefault(0)
            synchronized(lock) {
                if (!finished) {
                    if (!startRecorded) {
                        startY = touchY
                        startRecorded = true
                    }
                    lastProgress = progress
                    lastTouchY = touchY
                    lastSwipeEdge = edge
                    applyProgressLocked(progress, touchY, edge)
                }
            }
            runCatching { origCallback?.let { api.cbOnBackProgressed.invoke(it, event) } }
        }

        private fun onBackCancelled() {
            runCatching { origCallback?.let { api.cbOnBackCancelled.invoke(it) } }
            val startScale: Float
            val startPosX: Float
            val startPosY: Float
            val startCorner: Float
            synchronized(lock) {
                if (finished) return
                startScale = lastScale
                startPosX = lastPosX
                startPosY = lastPosY
                startCorner = lastCorner
            }
            animateSettlement(
                durationMs = 160L,
                triggerBack = false,
                fromScale = startScale,
                toScale = 1f,
                fromX = startPosX,
                toX = 0f,
                fromY = startPosY,
                toY = 0f,
                fromCorner = startCorner,
                toCorner = 0f,
                fromAlpha = 1f,
                toAlpha = 1f,
            )
        }

        private fun onBackInvoked() {
            // Invoke the app's back callback first so WindowManager creates the real close transition.
            runCatching { origCallback?.let { api.cbOnBackInvoked.invoke(it) } }
            val startScale: Float
            val startPosX: Float
            val startPosY: Float
            val startCorner: Float
            val targetX: Float
            val targetY: Float
            synchronized(lock) {
                if (finished) return
                startScale = lastScale
                startPosX = lastPosX
                startPosY = lastPosY
                startCorner = lastCorner
                val endScale = (startScale * 0.88f).coerceAtLeast(0.72f)
                val dir = if (lastSwipeEdge == 0) 1f else -1f
                targetX = (boundsWidth - boundsWidth * endScale) * 0.5f + dir * boundsWidth * 0.06f
                targetY = (boundsHeight - boundsHeight * endScale) * 0.5f + boundsHeight * 0.02f
            }
            animateSettlement(
                durationMs = 140L,
                triggerBack = true,
                fromScale = startScale,
                toScale = (startScale * 0.88f).coerceAtLeast(0.72f),
                fromX = startPosX,
                toX = targetX,
                fromY = startPosY,
                toY = targetY,
                fromCorner = startCorner,
                toCorner = max(startCorner, 110f),
                fromAlpha = 1f,
                toAlpha = 0f,
            )
        }

        private fun applyProgressLocked(rawProgress: Float, touchY: Float, swipeEdge: Int) {
            val leash = closingLeash ?: return
            if (!leash.isValid) return
            val p = 1f - (1f - rawProgress) * (1f - rawProgress) // Decelerate curve
            val scale = 1f - 0.14f * p
            val dir = if (swipeEdge == 0) 1f else -1f
            val baseX = (boundsWidth - boundsWidth * scale) * 0.5f
            val baseY = (boundsHeight - boundsHeight * scale) * 0.5f
            val shiftX = dir * boundsWidth * 0.045f * p
            val shiftY = ((touchY - startY) * 0.12f).coerceIn(-boundsHeight * 0.04f, boundsHeight * 0.04f)
            val posX = baseX + shiftX
            val posY = baseY + shiftY
            val corner = (96f * p) / scale.coerceAtLeast(0.1f)

            lastScale = scale
            lastPosX = posX
            lastPosY = posY
            lastCorner = corner

            applyTransform(leash, scale, posX, posY, corner, 1f)
        }

        private fun applyTransform(
            leash: SurfaceControl,
            scale: Float,
            posX: Float,
            posY: Float,
            corner: Float,
            alpha: Float,
        ) {
            if (!leash.isValid) return
            runCatching {
                SurfaceControl.Transaction().use { tx ->
                    api.txSetMatrixMethod.invoke(tx, leash, scale, 0f, 0f, scale)
                    tx.setPosition(leash, posX, posY)
                    api.txSetCornerRadiusMethod.invoke(tx, leash, corner)
                    tx.setAlpha(leash, alpha.coerceIn(0f, 1f))
                    tx.apply()
                }
            }
        }

        private fun animateSettlement(
            durationMs: Long,
            triggerBack: Boolean,
            fromScale: Float,
            toScale: Float,
            fromX: Float,
            toX: Float,
            fromY: Float,
            toY: Float,
            fromCorner: Float,
            toCorner: Float,
            fromAlpha: Float,
            toAlpha: Float,
        ) {
            val startTime = SystemClock.uptimeMillis()
            val step = object : Runnable {
                override fun run() {
                    val elapsed = SystemClock.uptimeMillis() - startTime
                    val t = (elapsed.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
                    val eased = 1f - (1f - t) * (1f - t) * (1f - t) // Cubic ease-out
                    val leash = synchronized(lock) {
                        if (finished) return
                        closingLeash
                    }
                    if (leash != null && leash.isValid) {
                        val s = fromScale + (toScale - fromScale) * eased
                        val x = fromX + (toX - fromX) * eased
                        val y = fromY + (toY - fromY) * eased
                        val c = fromCorner + (toCorner - fromCorner) * eased
                        val a = fromAlpha + (toAlpha - fromAlpha) * eased
                        applyTransform(leash, s, x, y, c, a)
                    }
                    if (t < 1f) {
                        animHandler.postDelayed(this, 8L)
                    } else {
                        complete(triggerBack)
                    }
                }
            }
            animHandler.post(step)
        }

        private fun complete(triggerBack: Boolean) {
            animHandler.removeCallbacks(watchdog)
            synchronized(lock) {
                if (finished) return
                finished = true
                if (!triggerBack) {
                    closingLeash?.let { if (it.isValid) applyTransform(it, 1f, 0f, 0f, 0f, 1f) }
                }
                val cb = finishedCallback
                val token = prepareOpenToken
                finishedCallback = null
                prepareOpenToken = null
                closingLeash = null
                openingLeash = null
                notifyFinishedLocked(triggerBack, cb, token)
            }
            activeSession.compareAndSet(this, null)
        }

        fun abort(reason: String) {
            animHandler.removeCallbacks(watchdog)
            synchronized(lock) {
                if (finished) return
                finished = true
                closingLeash?.let { if (it.isValid) applyTransform(it, 1f, 0f, 0f, 0f, 1f) }
                val cb = finishedCallback
                val token = prepareOpenToken
                finishedCallback = null
                prepareOpenToken = null
                closingLeash = null
                openingLeash = null
                if (reason != "runner-cancelled") {
                    notifyFinishedLocked(false, cb, token)
                }
            }
            activeSession.compareAndSet(this, null)
        }

        private fun notifyFinishedLocked(triggerBack: Boolean, cb: Any?, openToken: IBinder?) {
            runCatching {
                if (cb != null && api.finishedOnAnimationFinished != null) {
                    api.finishedOnAnimationFinished.invoke(cb, triggerBack)
                }
            }
            if (openToken != null) {
                finishPreparedTransition(openToken, triggerBack)
            }
        }

        private fun finishPreparedTransition(openToken: IBinder, triggerBack: Boolean) {
            runCatching {
                val wms = api.wmsField?.get(controller) ?: return@runCatching
                val atm = wms.javaClass.getField("mAtmService").get(wms)
                val organizer = atm.javaClass.getField("mWindowOrganizerController").get(atm)
                val finishMethod = organizer.javaClass.methods.firstOrNull {
                    it.name == "finishTransition" && it.parameterCount == 2
                }
                if (finishMethod != null) {
                    finishMethod.invoke(organizer, openToken, null)
                    return@runCatching
                }
            }
            if (!triggerBack) {
                runCatching {
                    val wms = api.wmsField?.get(controller) ?: return@runCatching
                    val globalLock = wms.javaClass.getField("mGlobalLock").get(wms)
                    synchronized(globalLock) {
                        api.clearBackAnimationsMethod?.invoke(controller, true)
                    }
                }
            }
        }
    }
}
