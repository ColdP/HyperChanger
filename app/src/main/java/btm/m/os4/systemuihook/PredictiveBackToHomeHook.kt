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
import android.util.SparseIntArray
import java.io.File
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
    @Volatile private var moduleRef: HyperSystemUiModule? = null
    @Volatile private var prefListener: SharedPreferences.OnSharedPreferenceChangeListener? = null
    private val activeSession = AtomicReference<BackToHomeSession?>(null)
    private val disabledLogged = AtomicBoolean(false)
    private val safetyBlockedLogged = AtomicBoolean(false)

    private val traceLock = Any()
    private val traceFile = File("/data/system/hc_predback.log")

    private fun writeTrace(level: String, msg: String, err: Throwable? = null) {
        runCatching {
            synchronized(traceLock) {
                if (traceFile.exists() && traceFile.length() > 65_536L) {
                    traceFile.writeText("")
                }
                val ts = SystemClock.uptimeMillis()
                val suffix = if (err != null) " err=${err.javaClass.simpleName}:${err.message}" else ""
                traceFile.appendText("[$ts][$level] $msg$suffix\n")
            }
        }
    }

    private fun logInfo(msg: String) {
        writeTrace("I", msg)
        val m = moduleRef
        if (m != null) {
            runCatching { HookModuleLogger.log(m, Log.INFO, TAG, msg) }
        } else {
            Log.i(TAG, msg)
        }
    }

    private fun logWarn(msg: String, err: Throwable? = null) {
        writeTrace("W", msg, err)
        val m = moduleRef
        if (m != null) {
            runCatching { HookModuleLogger.log(m, Log.WARN, TAG, msg, err) }
        } else {
            Log.w(TAG, msg, err)
        }
    }

    private val animThread by lazy {
        HandlerThread(
            "HyperChangerPredBackAnim",
            android.os.Process.THREAD_PRIORITY_URGENT_DISPLAY,
        ).apply { start() }
    }
    private val animHandler by lazy { Handler(animThread.looper) }
    private val txApplySyncMethod: Method? by lazy {
        runCatching {
            SurfaceControl.Transaction::class.java.getMethod("apply", Boolean::class.javaPrimitiveType)
        }.getOrNull()
    }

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

        val globalLockField: Field? = runCatching {
            wmsField?.type?.getField("mGlobalLock")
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
        val targetTaskIdField: Field? = runCatching { remoteTargetClass.getField("taskId") }.getOrNull()
        val wmsRootField: Field? = runCatching {
            var cls: Class<*>? = wmsField?.type
            var found: Field? = null
            while (cls != null && found == null) {
                found = runCatching { cls.getDeclaredField("mRoot").apply { isAccessible = true } }.getOrNull()
                cls = cls.superclass
            }
            found
        }.getOrNull()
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
            backRunnerClass.methods.firstOrNull { it.name == "onAnimationStart" && it.parameterCount in 3..4 }
        }.getOrNull()
        val runnerStartParamCount: Int = runnerOnAnimationStart?.parameterCount ?: 3

        val txSetMatrixMethod: Method = SurfaceControl.Transaction::class.java.getMethod(
            "setMatrix",
            SurfaceControl::class.java,
            Float::class.javaPrimitiveType,
            Float::class.javaPrimitiveType,
            Float::class.javaPrimitiveType,
            Float::class.javaPrimitiveType,
        )
        val txSetCornerRadiusMethod: Method? = runCatching {
            SurfaceControl.Transaction::class.java.getMethod(
                "setCornerRadius",
                SurfaceControl::class.java,
                Float::class.javaPrimitiveType,
            )
        }.getOrNull()
        val txSetWindowCropMethod: Method? = runCatching {
            SurfaceControl.Transaction::class.java.getMethod(
                "setWindowCrop",
                SurfaceControl::class.java,
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
            )
        }.getOrNull()
        val txSetLayerMethod: Method? = runCatching {
            SurfaceControl.Transaction::class.java.getMethod(
                "setLayer",
                SurfaceControl::class.java,
                Int::class.javaPrimitiveType,
            )
        }.getOrNull()
        val txSetScaleMethod: Method? = runCatching {
            SurfaceControl.Transaction::class.java.getMethod(
                "setScale",
                SurfaceControl::class.java,
                Float::class.javaPrimitiveType,
                Float::class.javaPrimitiveType,
            )
        }.getOrNull()
        val txSetRelativeLayerMethod: Method? = runCatching {
            SurfaceControl.Transaction::class.java.getMethod(
                "setRelativeLayer",
                SurfaceControl::class.java,
                SurfaceControl::class.java,
                Int::class.javaPrimitiveType,
            )
        }.getOrNull()
        val txSetBackgroundBlurRadiusMethod: Method? = runCatching {
            SurfaceControl.Transaction::class.java.getMethod(
                "setBackgroundBlurRadius",
                SurfaceControl::class.java,
                Int::class.javaPrimitiveType,
            )
        }.getOrNull()

        private fun findFieldInHierarchy(cls: Class<*>?, fieldName: String): Field? {
            var cur: Class<*>? = cls
            while (cur != null) {
                val f = runCatching { cur.getDeclaredField(fieldName).apply { isAccessible = true } }.getOrNull()
                if (f != null) return f
                cur = cur.superclass
            }
            return null
        }

        private fun findMethodInHierarchy(cls: Class<*>?, methodName: String, vararg params: Class<*>): Method? {
            var cur: Class<*>? = cls
            while (cur != null) {
                val m = runCatching { cur.getDeclaredMethod(methodName, *params).apply { isAccessible = true } }.getOrNull()
                if (m != null) return m
                cur = cur.superclass
            }
            return null
        }

        fun findTaskSurfaceControl(controller: Any, taskId: Int): SurfaceControl? {
            if (taskId <= 0) return null
            return try {
                val wms = wmsField?.get(controller)
                if (wms == null) {
                    logWarn("findTaskSc($taskId): wms=null")
                    return null
                }
                val rootField = wmsRootField ?: findFieldInHierarchy(wms.javaClass, "mRoot")
                val root = rootField?.get(wms)
                if (root == null) {
                    logWarn("findTaskSc($taskId): mRoot=null (field=${rootField != null} wmsClass=${wms.javaClass.name})")
                    return null
                }
                val anyTask1 = findMethodInHierarchy(root.javaClass, "anyTaskForId", Int::class.javaPrimitiveType!!)
                val task = if (anyTask1 != null) {
                    anyTask1.invoke(root, taskId)
                } else {
                    val anyTask2 = findMethodInHierarchy(
                        root.javaClass,
                        "anyTaskForId",
                        Int::class.javaPrimitiveType!!,
                        Int::class.javaPrimitiveType!!
                    )
                    anyTask2?.invoke(root, taskId, 0)
                }
                if (task == null) {
                    logWarn("findTaskSc($taskId): task=null (root=${root.javaClass.name})")
                    return null
                }
                val getSc = findMethodInHierarchy(task.javaClass, "getSurfaceControl")
                val sc = (getSc?.invoke(task) as? SurfaceControl)
                    ?: (findFieldInHierarchy(task.javaClass, "mSurfaceControl")?.get(task) as? SurfaceControl)
                if (sc == null || !sc.isValid) {
                    logWarn("findTaskSc($taskId): sc=$sc valid=${sc?.isValid} (task=${task.javaClass.name})")
                    return null
                }
                sc
            } catch (t: Throwable) {
                logWarn("findTaskSc($taskId) error", t)
                null
            }
        }

        data class RevealTargets(
            val home: List<SurfaceControl>,
            val wallpaper: List<SurfaceControl>,
            val info: String,
        )

        fun collectAndRevealHomeAndWallpaper(
            controller: Any,
            openTaskId: Int,
            tx: SurfaceControl.Transaction,
        ): RevealTargets {
            val homeList = ArrayList<SurfaceControl>()
            val wpList = ArrayList<SurfaceControl>()
            val seenSc = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<SurfaceControl, Boolean>())
            var skippedLock = 0
            var errMsg: String? = null
            try {
                val wms = wmsField?.get(controller) ?: return RevealTargets(homeList, wpList, "wms=null")
                val rootField = wmsRootField ?: findFieldInHierarchy(wms.javaClass, "mRoot")
                val root = rootField?.get(wms) ?: return RevealTargets(homeList, wpList, "mRoot=null")
                val anyTask1 = findMethodInHierarchy(root.javaClass, "anyTaskForId", Int::class.javaPrimitiveType!!)
                val task = if (anyTask1 != null && openTaskId > 0) {
                    anyTask1.invoke(root, openTaskId)
                } else null

                val visited = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Any, Boolean>())
                fun isIgnoredOverlay(text: String): Boolean {
                    val lower = text.lowercase()
                    return lower.contains("dim layer") ||
                        lower.contains("dimlayer") ||
                        lower.contains("inputsink") ||
                        lower.contains("input sink")
                }

                fun showContainerTree(node: Any?, depth: Int, targetList: MutableList<SurfaceControl>) {
                    if (node == null || depth > 5 || !visited.add(node)) return
                    if (isIgnoredOverlay(node.toString())) return
                    val getSc = findMethodInHierarchy(node.javaClass, "getSurfaceControl")
                    val sc = (getSc?.invoke(node) as? SurfaceControl)
                        ?: (findFieldInHierarchy(node.javaClass, "mSurfaceControl")?.get(node) as? SurfaceControl)
                    if (sc != null && sc.isValid && !isIgnoredOverlay(sc.toString()) && seenSc.add(sc)) {
                        tx.setVisibility(sc, true)
                        tx.setAlpha(sc, 1f)
                        targetList.add(sc)
                    }
                    val children = findFieldInHierarchy(node.javaClass, "mChildren")?.get(node) as? List<*>
                    if (children != null) {
                        for (child in children) {
                            showContainerTree(child, depth + 1, targetList)
                        }
                    }
                }

                if (task != null) {
                    showContainerTree(task, 0, homeList)
                }

                val dc = task?.let { findMethodInHierarchy(it.javaClass, "getDisplayContent")?.invoke(it) }
                    ?: findMethodInHierarchy(root.javaClass, "getDefaultDisplay")?.invoke(root)
                    ?: findMethodInHierarchy(wms.javaClass, "getDefaultDisplayContentLocked")?.invoke(wms)
                if (dc != null) {
                    val wc = findFieldInHierarchy(dc.javaClass, "mWallpaperController")?.get(dc)
                    if (wc != null) {
                        val tokens = findFieldInHierarchy(wc.javaClass, "mWallpaperTokens")?.get(wc) as? Iterable<*>
                        if (tokens != null) {
                            val allTokens = ArrayList<Any>()
                            for (token in tokens) {
                                if (token == null) continue
                                allTokens.add(token)
                                val childrenPreview = (findFieldInHierarchy(token.javaClass, "mChildren")?.get(token) as? List<*>)
                                    ?.joinToString(" ") { it?.toString()?.lowercase() ?: "" } ?: ""
                                if (childrenPreview.contains("wrapper-lock")) {
                                    skippedLock++
                                    continue
                                }
                                showContainerTree(token, 0, wpList)
                            }
                            if (wpList.isEmpty() && allTokens.isNotEmpty()) {
                                for (token in allTokens) {
                                    showContainerTree(token, 0, wpList)
                                }
                            }
                        }
                    }
                }
            } catch (t: Throwable) {
                errMsg = t.javaClass.simpleName + ":" + (t.message ?: "")
            }
            return RevealTargets(homeList, wpList, "home=${homeList.size} wp=${wpList.size} skippedLock=$skippedLock err=$errMsg")
        }

        data class HomeWakeState(
            val activityRecord: Any? = null,
            val task: Any? = null,
            val prevLaunchBehind: Boolean = false,
            val info: String = "none",
        )

        fun wakeHomeActivityForBack(controller: Any, openTaskId: Int): HomeWakeState {
            var ar: Any? = null
            var task: Any? = null
            var prevBehind = false
            var visOk = false
            var clientVisOk = false
            var ensureOk = false
            var errMsg: String? = null
            try {
                val wms = wmsField?.get(controller) ?: return HomeWakeState(info = "wms=null")
                val globalLock = findFieldInHierarchy(wms.javaClass, "mGlobalLock")?.get(wms)
                val doWake = {
                    val root = (wmsRootField ?: findFieldInHierarchy(wms.javaClass, "mRoot"))?.get(wms)
                    if (root != null && openTaskId > 0) {
                        val anyTask1 = findMethodInHierarchy(root.javaClass, "anyTaskForId", Int::class.javaPrimitiveType!!)
                        task = anyTask1?.invoke(root, openTaskId)
                        val t = task
                        if (t != null) {
                            ar = findMethodInHierarchy(t.javaClass, "topRunningActivity")?.invoke(t)
                                ?: findMethodInHierarchy(t.javaClass, "getTopMostActivity")?.invoke(t)
                            val targetAr = ar
                            if (targetAr != null) {
                                val behindField = findFieldInHierarchy(targetAr.javaClass, "mLaunchTaskBehind")
                                if (behindField != null) {
                                    prevBehind = runCatching { behindField.getBoolean(targetAr) }.getOrDefault(false)
                                    if (!prevBehind) {
                                        runCatching { behindField.setBoolean(targetAr, true) }
                                    }
                                }
                                clientVisOk = runCatching {
                                    val m = findMethodInHierarchy(targetAr.javaClass, "setClientVisible", Boolean::class.javaPrimitiveType!!)
                                    if (m != null) {
                                        m.invoke(targetAr, true)
                                        true
                                    } else false
                                }.getOrDefault(false)
                                visOk = runCatching {
                                    val m1 = findMethodInHierarchy(targetAr.javaClass, "setVisibility", Boolean::class.javaPrimitiveType!!)
                                    if (m1 != null) {
                                        m1.invoke(targetAr, true)
                                        true
                                    } else {
                                        val m2 = findMethodInHierarchy(
                                            targetAr.javaClass,
                                            "setVisibility",
                                            Boolean::class.javaPrimitiveType!!,
                                            Boolean::class.javaPrimitiveType!!
                                        )
                                        if (m2 != null) {
                                            m2.invoke(targetAr, true, false)
                                            true
                                        } else false
                                    }
                                }.getOrDefault(false)
                                fun findAnyDeclaredMethod(cls: Class<*>?, name: String): Method? {
                                    var cur = cls
                                    while (cur != null) {
                                        val m = cur.declaredMethods.firstOrNull { it.name == name }
                                        if (m != null) {
                                            m.isAccessible = true
                                            return m
                                        }
                                        cur = cur.superclass
                                    }
                                    return null
                                }
                                fun tryEnsureOn(target: Any?): Boolean {
                                    if (target == null) return false
                                    val m = findAnyDeclaredMethod(target.javaClass, "ensureActivitiesVisible") ?: return false
                                    return runCatching {
                                        when (m.parameterCount) {
                                            0 -> { m.invoke(target); true }
                                            1 -> { m.invoke(target, null); true }
                                            2 -> { m.invoke(target, null, false); true }
                                            3 -> { m.invoke(target, null, 0, false); true }
                                            else -> false
                                        }
                                    }.getOrDefault(false)
                                }
                                ensureOk = tryEnsureOn(t) || tryEnsureOn(root) ||
                                    tryEnsureOn(findMethodInHierarchy(t.javaClass, "getDisplayContent")?.invoke(t))
                                runCatching {
                                    findMethodInHierarchy(wms.javaClass, "requestTraversal")?.invoke(wms)
                                }
                            }
                        }
                    }
                }
                if (globalLock != null) {
                    synchronized(globalLock) { doWake() }
                } else {
                    doWake()
                }
            } catch (t: Throwable) {
                errMsg = "${t.javaClass.simpleName}:${t.message}"
            }
            return HomeWakeState(
                activityRecord = ar,
                task = task,
                prevLaunchBehind = prevBehind,
                info = "ar=${ar != null} prevB=$prevBehind cVis=$clientVisOk vis=$visOk ensure=$ensureOk err=$errMsg",
            )
        }

        fun restoreHomeActivityAfterBack(controller: Any, state: HomeWakeState?, triggerBack: Boolean) {
            val targetAr = state?.activityRecord ?: return
            runCatching {
                val wms = wmsField?.get(controller) ?: return@runCatching
                val globalLock = findFieldInHierarchy(wms.javaClass, "mGlobalLock")?.get(wms)
                val doRestore = {
                    if (!state.prevLaunchBehind) {
                        runCatching {
                            findFieldInHierarchy(targetAr.javaClass, "mLaunchTaskBehind")
                                ?.setBoolean(targetAr, false)
                        }
                    }
                    if (!triggerBack && !state.prevLaunchBehind) {
                        runCatching {
                            val m1 = findMethodInHierarchy(targetAr.javaClass, "setVisibility", Boolean::class.javaPrimitiveType!!)
                            if (m1 != null) {
                                m1.invoke(targetAr, false)
                            } else {
                                findMethodInHierarchy(
                                    targetAr.javaClass,
                                    "setVisibility",
                                    Boolean::class.javaPrimitiveType!!,
                                    Boolean::class.javaPrimitiveType!!
                                )?.invoke(targetAr, false, false)
                            }
                        }
                    }
                }
                if (globalLock != null) {
                    synchronized(globalLock) { doRestore() }
                } else {
                    doRestore()
                }
            }
        }

        private fun readStaticInt(cls: Class<*>, fieldName: String, fallback: Int): Int = runCatching {
            cls.getDeclaredField(fieldName).apply { isAccessible = true }.getInt(null)
        }.getOrDefault(fallback)
    }

    fun install(module: HyperSystemUiModule, loader: ClassLoader, prefs: SharedPreferences) {
        moduleRef = module
        enabled = readHomeLaunchAnimationSettings(prefs).predictiveBackToHome
        disabledLogged.set(false)
        safetyBlockedLogged.set(false)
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

        logInfo("install() called: enabled=$enabled safetyFramework=${ModuleSafetyRuntime.allows(SafetySection.FRAMEWORK)}")
        val api = runCatching { FrameworkApi(loader) }.onFailure { error ->
            installed.set(false)
            logWarn("Could not resolve predictive back framework APIs", error)
        }.getOrNull() ?: return

        if (api.startPredictiveBackMethod == null) {
            installed.set(false)
            logWarn("BackNavigationController.startPredictiveBackAnimation not found")
            return
        }

        module.installHook(api.startBackNavigationMethod)
            .setExceptionMode(ExceptionMode.PROTECTIVE)
            .setId("hyperchanger:predictive-back-to-home")
            .intercept { chain ->
                if (!enabled) {
                    if (disabledLogged.compareAndSet(false, true)) {
                        logInfo("startBackNavigation skipped: predictiveBackToHome=false")
                    }
                    return@intercept chain.proceed()
                }
                if (!ModuleSafetyRuntime.allows(SafetySection.FRAMEWORK)) {
                    if (safetyBlockedLogged.compareAndSet(false, true)) {
                        logWarn("startBackNavigation skipped: FRAMEWORK safety disabled")
                    }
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
                    when (val origSupported = api.adapterSupportedField?.get(origAdapter)) {
                        is IntArray -> origSupported.forEach { supported.add(it) }
                        is SparseIntArray -> for (i in 0 until origSupported.size()) supported.add(origSupported.keyAt(i))
                        is Collection<*> -> origSupported.forEach { item ->
                            if (item is Int) supported.add(item)
                        }
                    }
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
                    logInfo("startBackNavigation passthrough: type=$backType hasCb=${origCb != null} prepareRemote=$prepareRemote")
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

                val startedResult = runCatching {
                    val wms = api.wmsField?.get(controller)
                    val globalLock = if (wms != null) {
                        api.globalLockField?.get(wms) ?: runCatching { wms.javaClass.getField("mGlobalLock").get(wms) }.getOrNull()
                    } else null
                    if (globalLock != null) {
                        synchronized(globalLock) {
                            api.startPredictiveBackMethod.invoke(controller) as? Boolean
                        }
                    } else {
                        api.startPredictiveBackMethod.invoke(controller) as? Boolean
                    }
                }
                val started = startedResult.getOrNull() == true
                if (!started) {
                    val err = startedResult.exceptionOrNull()
                    logWarn("startPredictiveBackAnimation failed: ret=${startedResult.getOrNull()} err=${err?.javaClass?.simpleName}:${err?.message}")
                    runCatching { api.infoCallbackField.set(info, origCb) }
                    session.markPassthrough()
                    activeSession.compareAndSet(session, null)
                    return@intercept info
                }

                logInfo("startPredictiveBackAnimation started (runnerParams=${api.runnerStartParamCount})")
                session.armWatchdog()
                info
            }

        logInfo("Installed Android predictive back-to-home framework hook (enabled=$enabled, runnerStartArgs=${api.runnerStartParamCount})")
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
        private var homeSurfaces: List<SurfaceControl> = emptyList()
        private var wpSurfaces: List<SurfaceControl> = emptyList()
        private var homeWakeState: FrameworkApi.HomeWakeState? = null
        private var lastHomeScale = 1f
        private var boundsWidth = 1080f
        private var boundsHeight = 2400f
        private var prepareOpenToken: IBinder? = null
        private var finishedCallback: Any? = null

        private var startY = 0f
        private var startRecorded = false
        private var progressLogged = false
        private var transformLogged = false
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
                    val isFourArg = api.runnerStartParamCount == 4
                    val targets = data.createTypedArray(api.remoteTargetCreator)
                    var wallpapers: Array<Any?>? = null
                    var nonApps: Array<Any?>? = null
                    var openToken: IBinder? = null
                    if (isFourArg) {
                        wallpapers = data.createTypedArray(api.remoteTargetCreator)
                        nonApps = data.createTypedArray(api.remoteTargetCreator)
                    } else {
                        openToken = data.readStrongBinder()
                    }
                    val finishedBinder = data.readStrongBinder()
                    val finishedIface = finishedBinder?.let {
                        runCatching { api.finishedAsInterface.invoke(null, it) }.getOrNull()
                    }
                    if (passthrough) {
                        runCatching {
                            if (origRunner != null && api.runnerOnAnimationStart != null) {
                                fun toTyped(srcArr: Array<Any?>?): Any {
                                    val arr = java.lang.reflect.Array.newInstance(api.remoteTargetClass, srcArr?.size ?: 0)
                                    srcArr?.forEachIndexed { i, item -> java.lang.reflect.Array.set(arr, i, item) }
                                    return arr
                                }
                                if (isFourArg) {
                                    api.runnerOnAnimationStart.invoke(origRunner, toTyped(targets), toTyped(wallpapers), toTyped(nonApps), finishedIface)
                                } else {
                                    api.runnerOnAnimationStart.invoke(origRunner, toTyped(targets), openToken, finishedIface)
                                }
                            }
                        }
                    } else {
                        logInfo("onAnimationStart: args=${api.runnerStartParamCount} apps=${targets?.size ?: -1} wallpapers=${wallpapers?.size ?: -1} hasToken=${openToken != null} hasFin=${finishedIface != null}")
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
                    val taskId = runCatching { api.targetTaskIdField?.getInt(target) ?: -1 }.getOrDefault(-1)
                    val realTaskSc = api.findTaskSurfaceControl(controller, taskId)
                    logInfo("target: mode=$mode taskId=$taskId valid=${leash?.isValid == true} leash=$leash taskSc=$realTaskSc")
                    if (mode == MODE_CLOSING && (realTaskSc != null || (leash != null && leash.isValid))) {
                        val activeSc = realTaskSc ?: leash!!
                        closingLeash = activeSc
                        val rect = runCatching {
                            (api.targetScreenBoundsField?.get(target) as? Rect)?.takeIf { !it.isEmpty }
                                ?: (api.targetLocalBoundsField?.get(target) as? Rect)?.takeIf { !it.isEmpty }
                        }.getOrNull()
                        if (rect != null) {
                            boundsWidth = max(1f, rect.width().toFloat())
                            boundsHeight = max(1f, rect.height().toFloat())
                        }
                        runCatching {
                            SurfaceControl.Transaction().use { tx ->
                                tx.setVisibility(activeSc, true)
                                tx.setAlpha(activeSc, 1f)
                                api.txSetWindowCropMethod?.invoke(tx, activeSc, boundsWidth.toInt(), boundsHeight.toInt())
                                tx.apply()
                            }
                        }.onFailure { err ->
                            logWarn("onAnimationStart closing tx failed", err)
                        }
                    } else if (mode == MODE_OPENING && (realTaskSc != null || (leash != null && leash.isValid))) {
                        val activeOpen = realTaskSc ?: leash!!
                        openingLeash = activeOpen
                        runCatching {
                            SurfaceControl.Transaction().use { tx ->
                                tx.setAlpha(activeOpen, 1f)
                                tx.setVisibility(activeOpen, true)
                                val wake = api.wakeHomeActivityForBack(controller, taskId)
                                homeWakeState = wake
                                logInfo("wakeHome(task=$taskId): ${wake.info}")
                                val revealed = api.collectAndRevealHomeAndWallpaper(controller, taskId, tx)
                                homeSurfaces = revealed.home
                                wpSurfaces = revealed.wallpaper
                                // Leave wallpaper/home native Z-order intact so HyperOS 4 does not hide wallpaper.
                                tx.apply()
                                logInfo("revealHome(task=$taskId): ${revealed.info}")
                            }
                        }.onFailure { err ->
                            logWarn("onAnimationStart opening tx failed", err)
                        }
                    }
                }
                val cSc = closingLeash
                val oSc = openingLeash
                if (cSc != null && oSc != null && cSc.isValid && oSc.isValid) {
                    runCatching {
                        SurfaceControl.Transaction().use { tx ->
                            if (api.txSetRelativeLayerMethod != null) {
                                api.txSetRelativeLayerMethod.invoke(tx, cSc, oSc, 1)
                            } else {
                                api.txSetLayerMethod?.invoke(tx, oSc, 0)
                                api.txSetLayerMethod?.invoke(tx, cSc, 100)
                            }
                            tx.apply()
                        }
                    }.onFailure { err -> logWarn("setRelativeLayer failed", err) }
                }
                logInfo("onAnimationStart bound: closing=${closingLeash?.isValid == true} opening=${openingLeash?.isValid == true} size=${boundsWidth.toInt()}x${boundsHeight.toInt()} closingSc=$cSc")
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
            logInfo("onBackStarted: edge=$edge y=${touchY.toInt()} closing=${closingLeash?.isValid == true}")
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
                    if (!progressLogged && progress > 0.001f) {
                        progressLogged = true
                        logInfo("onBackProgressed first: p=$progress closing=${closingLeash?.isValid == true}")
                    }
                    applyProgressLocked(progress, touchY, edge)
                }
            }
            runCatching { origCallback?.let { api.cbOnBackProgressed.invoke(it, event) } }
        }

        private fun onBackCancelled() {
            logInfo("onBackCancelled: lastP=$lastProgress closing=${closingLeash?.isValid == true}")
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

        private fun writeHandoffForHome() {
            val s: Float
            val px: Float
            val py: Float
            val cornerPx: Float
            val bw: Float
            val bh: Float
            synchronized(lock) {
                s = lastScale.coerceIn(0.45f, 1.0f)
                px = lastPosX
                py = lastPosY
                cornerPx = (lastCorner * s).coerceIn(0f, 260f)
                bw = boundsWidth
                bh = boundsHeight
            }
            if (s >= 0.995f) return
            val nowMs = SystemClock.uptimeMillis()
            val payload = "$nowMs $s $px $py $cornerPx $bw $bh"
            val propErr = runCatching {
                val sp = Class.forName("android.os.SystemProperties")
                sp.getMethod("set", String::class.java, String::class.java)
                    .invoke(null, "debug.hc.pb", payload)
            }.exceptionOrNull()
            val paths = arrayOf(
                "/data/system/hc_predback_handoff",
                "/data/user/0/com.miui.home/files/hc_predback_handoff",
            )
            var wrote = ""
            for (p in paths) {
                runCatching {
                    val f = java.io.File(p)
                    f.writeText("$payload\n")
                    f.setReadable(true, false)
                    f.setWritable(true, true)
                    wrote += if (wrote.isEmpty()) p else ",$p"
                }
            }
            logInfo("handoff prop=${if (propErr == null) "ok" else propErr.javaClass.simpleName} wrote=[$wrote] ms=$nowMs s=$s x=${px.toInt()} y=${py.toInt()} c=${cornerPx.toInt()}")
        }

        private fun clearHandoffForHome() {
            runCatching {
                val sp = Class.forName("android.os.SystemProperties")
                sp.getMethod("set", String::class.java, String::class.java)
                    .invoke(null, "debug.hc.pb", "")
            }
            for (path in arrayOf(
                "/data/system/hc_predback_handoff",
                "/data/user/0/com.miui.home/files/hc_predback_handoff",
            )) {
                runCatching { java.io.File(path).delete() }
            }
        }

        private fun onBackInvoked() {
            logInfo("onBackInvoked(handoff-B): lastP=$lastProgress closing=${closingLeash?.isValid == true} scale=$lastScale")
            writeHandoffForHome()
            complete(triggerBack = true)
        }

        private fun applyProgressLocked(rawProgress: Float, touchY: Float, swipeEdge: Int) {
            val leash = closingLeash ?: return
            if (!leash.isValid) return
            val p = 1f - (1f - rawProgress) * (1f - rawProgress) // Decelerate curve
            val scale = 1f - 0.16f * p
            val dir = if (swipeEdge == 0) 1f else -1f
            val baseX = (boundsWidth - boundsWidth * scale) * 0.5f
            val baseY = (boundsHeight - boundsHeight * scale) * 0.5f
            val shiftX = dir * boundsWidth * 0.032f * p
            val shiftY = ((touchY - startY) * 0.12f).coerceIn(-boundsHeight * 0.04f, boundsHeight * 0.04f)
            val posX = baseX + shiftX
            val posY = baseY + shiftY
            val corner = (68f * p) / scale.coerceAtLeast(0.1f)
            val homeScale = 1.04f - 0.04f * p

            lastScale = scale
            lastPosX = posX
            lastPosY = posY
            lastCorner = corner
            lastHomeScale = homeScale

            applyTransform(leash, scale, posX, posY, corner, 1f, homeScale)
        }

        private fun applyTransform(
            leash: SurfaceControl,
            scale: Float,
            posX: Float,
            posY: Float,
            corner: Float,
            alpha: Float,
            homeScale: Float = 1f,
            sync: Boolean = false,
        ) {
            if (!leash.isValid) return
            val logNow = !transformLogged
            if (logNow) transformLogged = true
            runCatching {
                SurfaceControl.Transaction().use { tx ->
                    val oSc = openingLeash
                    val wps = wpSurfaces
                    // Keep wallpaper surfaces visible at alpha=1 every frame so the backdrop behind
                    // the shrinking card never drops to pure black (as seen in v11 at 4.10s-4.65s
                    // and 6.80s-7.00s), without applying per-frame background blur.
                    for (i in wps.indices) {
                        val wSc = wps[i]
                        if (wSc.isValid) {
                            tx.setVisibility(wSc, true)
                            tx.setAlpha(wSc, 1f)
                        }
                    }
                    val homes = homeSurfaces
                    for (i in homes.indices) {
                        val hSc = homes[i]
                        if (hSc.isValid) {
                            tx.setVisibility(hSc, true)
                            tx.setAlpha(hSc, 1f)
                        }
                    }
                    if (oSc != null && oSc.isValid) {
                        tx.setVisibility(oSc, true)
                        tx.setAlpha(oSc, 1f)
                        val hx = (boundsWidth - boundsWidth * homeScale) * 0.5f
                        val hy = (boundsHeight - boundsHeight * homeScale) * 0.5f
                        runCatching {
                            if (api.txSetScaleMethod != null) {
                                api.txSetScaleMethod.invoke(tx, oSc, homeScale, homeScale)
                            } else {
                                api.txSetMatrixMethod.invoke(tx, oSc, homeScale, 0f, 0f, homeScale)
                            }
                            tx.setPosition(oSc, hx, hy)
                        }
                        runCatching { api.txSetRelativeLayerMethod?.invoke(tx, leash, oSc, 1) }
                    }
                    tx.setVisibility(leash, true)
                    api.txSetWindowCropMethod?.invoke(tx, leash, boundsWidth.toInt(), boundsHeight.toInt())
                    val matrixErr = runCatching {
                        if (api.txSetScaleMethod != null) {
                            api.txSetScaleMethod.invoke(tx, leash, scale, scale)
                        } else {
                            api.txSetMatrixMethod.invoke(tx, leash, scale, 0f, 0f, scale)
                        }
                    }.exceptionOrNull()
                    tx.setPosition(leash, posX, posY)
                    val cornerErr = runCatching {
                        api.txSetCornerRadiusMethod?.invoke(tx, leash, corner)
                    }.exceptionOrNull()
                    tx.setAlpha(leash, alpha.coerceIn(0f, 1f))
                    if (sync) {
                        val method = txApplySyncMethod
                        if (method != null) {
                            runCatching { method.invoke(tx, true) }.onFailure { tx.apply() }
                        } else {
                            tx.apply()
                        }
                    } else {
                        tx.apply()
                    }
                    if (logNow) {
                        logInfo("applyTransform ok: s=$scale x=${posX.toInt()} y=${posY.toInt()} c=${corner.toInt()} a=$alpha mErr=${matrixErr?.javaClass?.simpleName} cErr=${cornerErr?.javaClass?.simpleName}")
                    }
                }
            }.onFailure { err ->
                logWarn("applyTransform failed", err)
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
                        val hs = if (triggerBack) (lastHomeScale + (1f - lastHomeScale) * eased) else (lastHomeScale + (1.04f - lastHomeScale) * eased)
                        applyTransform(leash, s, x, y, c, a, hs)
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
                val scToReset = closingLeash
                val holdScale = lastScale
                val holdX = lastPosX
                val holdY = lastPosY
                val holdCorner = lastCorner
                if (scToReset != null && scToReset.isValid) {
                    if (triggerBack) {
                        // Keep the closing Task pinned at its exact handoff pose while com.miui.home
                        // starts its frame-0 locked CLOSE_TO_HOME SurfaceFlinger animation.
                        applyTransform(scToReset, holdScale, holdX, holdY, holdCorner, 1f, sync = true)
                    } else {
                        applyTransform(scToReset, 1f, 0f, 0f, 0f, 1f)
                    }
                }
                val cb = finishedCallback
                val token = prepareOpenToken
                finishedCallback = null
                prepareOpenToken = null
                val oToReset = openingLeash
                if (oToReset != null && oToReset.isValid) {
                    runCatching {
                        SurfaceControl.Transaction().use { tx ->
                            if (api.txSetScaleMethod != null) {
                                api.txSetScaleMethod.invoke(tx, oToReset, 1f, 1f)
                            } else {
                                api.txSetMatrixMethod.invoke(tx, oToReset, 1f, 0f, 0f, 1f)
                            }
                            tx.setPosition(oToReset, 0f, 0f)
                            runCatching { api.txSetBackgroundBlurRadiusMethod?.invoke(tx, oToReset, 0) }
                            for (wSc in wpSurfaces) {
                                if (wSc.isValid) {
                                    runCatching { api.txSetBackgroundBlurRadiusMethod?.invoke(tx, wSc, 0) }
                                }
                            }
                            tx.apply()
                        }
                    }
                }
                closingLeash = null
                openingLeash = null
                val wakeToRestore = homeWakeState
                homeWakeState = null
                homeSurfaces = emptyList()
                wpSurfaces = emptyList()
                lastHomeScale = 1f
                api.restoreHomeActivityAfterBack(controller, wakeToRestore, triggerBack)
                if (triggerBack) {
                    runCatching { origCallback?.let { api.cbOnBackInvoked.invoke(it) } }
                    if (scToReset != null && scToReset.isValid) {
                        // Synchronously re-pin immediately after onBackInvoked() and across the
                        // handoff window so Task never flashes back to 1.0x before frame 0 takeover.
                        applyTransform(scToReset, holdScale, holdX, holdY, holdCorner, 1f, sync = true)
                        val pinActive = java.util.concurrent.atomic.AtomicBoolean(true)
                        // Stop pinning at 40ms so com.miui.home takes full control cleanly once
                        // CLOSE_TO_HOME begins, and defer finishTransition() to 95ms so we never
                        // terminate the animation layer early on slower releases (as in v23 g1-g3).
                        val pinDelays = longArrayOf(2L, 4L, 8L, 12L, 16L, 20L, 24L, 32L, 40L)
                        for (d in pinDelays) {
                            animHandler.postDelayed({
                                if (pinActive.get() && scToReset.isValid) {
                                    applyTransform(scToReset, holdScale, holdX, holdY, holdCorner, 1f, sync = true)
                                }
                            }, d)
                        }
                        animHandler.postDelayed({
                            pinActive.set(false)
                            notifyFinishedLocked(triggerBack, cb, token)
                            if (scToReset.isValid) {
                                applyTransform(scToReset, 1f, 0f, 0f, 0f, 1f)
                            }
                        }, 95L)
                    } else {
                        notifyFinishedLocked(triggerBack, cb, token)
                    }
                } else {
                    notifyFinishedLocked(triggerBack, cb, token)
                }

            }
            activeSession.compareAndSet(this, null)
        }

        fun abort(reason: String) {
            animHandler.removeCallbacks(watchdog)
            synchronized(lock) {
                if (finished) return
                logWarn("abort: reason=$reason progress=$lastProgress closing=${closingLeash?.isValid == true}")
                finished = true
                closingLeash?.let { if (it.isValid) applyTransform(it, 1f, 0f, 0f, 0f, 1f) }
                val cb = finishedCallback
                val token = prepareOpenToken
                finishedCallback = null
                prepareOpenToken = null
                val oToReset = openingLeash
                if (oToReset != null && oToReset.isValid) {
                    runCatching {
                        SurfaceControl.Transaction().use { tx ->
                            if (api.txSetScaleMethod != null) {
                                api.txSetScaleMethod.invoke(tx, oToReset, 1f, 1f)
                            } else {
                                api.txSetMatrixMethod.invoke(tx, oToReset, 1f, 0f, 0f, 1f)
                            }
                            tx.setPosition(oToReset, 0f, 0f)
                            runCatching { api.txSetBackgroundBlurRadiusMethod?.invoke(tx, oToReset, 0) }
                            for (wSc in wpSurfaces) {
                                if (wSc.isValid) {
                                    runCatching { api.txSetBackgroundBlurRadiusMethod?.invoke(tx, wSc, 0) }
                                }
                            }
                            tx.apply()
                        }
                    }
                }
                closingLeash = null
                openingLeash = null
                val wakeToRestore = homeWakeState
                homeWakeState = null
                homeSurfaces = emptyList()
                wpSurfaces = emptyList()
                lastHomeScale = 1f
                api.restoreHomeActivityAfterBack(controller, wakeToRestore, false)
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
